//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_order_snapshot.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   按账户和可选标的/订单过滤返回完整订单、reservation 和追加事件历史。
//!
//! 边界与不变量：
//!   过滤值必须受校验，结果排序稳定，generation/sequence 必须匹配，读取不得推进运行时。
//!   订单、预占和事件的内部全局 tick 在序列化前转换为当前日 local tick。
//!
//! 已知风险：
//!   长期订单的事件历史可能很大，响应仍受 ABI 字节上限限制。
//!
//! 最近修改：2026-12-11
//! SXB-RUST-FILE-HEADER:END
use super::{
    attach_observation, event_view, fence, guarded, order_view, parse_request, reservation_view,
    run_handle, LiveFailure, LiveHandleResponse, Observation, OrderEventView, OrderView,
    ReservationView,
};
use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OrderSnapshotRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    instrument_id: Option<String>,
    order_id: Option<String>,
    scope: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OrderSnapshotResult {
    account_id: String,
    instrument_id: Option<String>,
    order_id: Option<String>,
    scope: &'static str,
    orders: Vec<OrderSnapshotItem>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OrderSnapshotItem {
    order: OrderView,
    reservation: Option<ReservationView>,
    events: Vec<OrderEventView>,
}

#[derive(Clone, Copy)]
enum OrderScope {
    All,
    Active,
    Terminal,
}

impl OrderScope {
    fn parse(value: Option<&str>) -> Result<Self, LiveFailure> {
        match value.unwrap_or("ALL") {
            "ALL" => Ok(Self::All),
            "ACTIVE" => Ok(Self::Active),
            "TERMINAL" => Ok(Self::Terminal),
            _ => Err(LiveFailure::new("SXB-LIVE-ORDER-FILTER")),
        }
    }

    const fn persisted_name(self) -> &'static str {
        match self {
            Self::All => "ALL",
            Self::Active => "ACTIVE",
            Self::Terminal => "TERMINAL",
        }
    }

    fn includes(self, order: &sxb_orders::OrderV2) -> bool {
        match self {
            Self::All => true,
            Self::Active => !order.status().is_terminal(),
            Self::Terminal => order.status().is_terminal(),
        }
    }
}

pub(super) fn order_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: OrderSnapshotRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let scope = OrderScope::parse(request.scope.as_deref())
                .map_err(|failure| attach_observation(failure, &observation))?;
            if !entry
                .committed
                .runtime
                .account_ids()
                .contains(&request.account_id)
            {
                return Err(read_failure("SXB-LIVE-ORDER-ACCOUNT", &observation));
            }
            if request.instrument_id.as_ref().is_some_and(|instrument| {
                !entry.committed.runtime.quotes().contains_key(instrument)
            }) {
                return Err(read_failure("SXB-LIVE-ORDER-INSTRUMENT", &observation));
            }
            if request.order_id.as_ref().is_some_and(|order_id| {
                !entry
                    .committed
                    .runtime
                    .orders()
                    .snapshot()
                    .orders()
                    .iter()
                    .any(|order| {
                        order.account_id() == request.account_id && order.order_id() == order_id
                    })
            }) {
                return Err(read_failure("SXB-LIVE-ORDER-UNKNOWN", &observation));
            }
            let result = build_result(entry, request, scope, &observation)?;
            let value = serde_json::to_value(result).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-ORDER-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, value))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "ORDER_SNAPSHOT",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn build_result(
    entry: &super::HandleEntry,
    request: OrderSnapshotRequest,
    scope: OrderScope,
    observation: &Observation,
) -> Result<OrderSnapshotResult, LiveFailure> {
    let runtime = &entry.committed.runtime;
    let mut orders = Vec::new();
    for order in runtime.orders().snapshot().orders() {
        if order.account_id() != request.account_id
            || request
                .instrument_id
                .as_ref()
                .is_some_and(|instrument| instrument != order.instrument_id())
            || request
                .order_id
                .as_ref()
                .is_some_and(|order_id| order_id != order.order_id())
            || !scope.includes(order)
        {
            continue;
        }
        let reservation = order
            .reservation_id()
            .map(|reservation_id| {
                runtime.orders().reservation(reservation_id).ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-ORDER-RESERVATION", observation.clone())
                })
            })
            .transpose()?
            .map(|reservation| reservation_view(reservation, observation, runtime.ticks_per_day()))
            .transpose()?;
        let mut events = runtime
            .orders()
            .events(order.account_id(), order.order_id())
            .iter()
            .map(|event| event_view(event, observation, runtime.ticks_per_day()))
            .collect::<Result<Vec<_>, _>>()?;
        events.sort_by_key(|event| event.order_sequence);
        orders.push(OrderSnapshotItem {
            order: order_view(order, observation, runtime.ticks_per_day())?,
            reservation,
            events,
        });
    }
    orders.sort_by(|left, right| {
        left.order
            .instrument_id
            .cmp(&right.order.instrument_id)
            .then_with(|| left.order.order_id.cmp(&right.order.order_id))
    });
    Ok(OrderSnapshotResult {
        account_id: request.account_id,
        instrument_id: request.instrument_id,
        order_id: request.order_id,
        scope: scope.persisted_name(),
        orders,
    })
}

fn read_failure(code: &'static str, observation: &Observation) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone())
}
