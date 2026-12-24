//! ABI149 会话工作台上下文批量投影。
//!
//! 职责：在同一已提交 handle 内一次性计算账户净资产、冻结资金、风险 tone 与订单上下文计数。
//! 边界：只读取 committed runtime、market 与 risk；不执行写入，不把业务汇总留给 Java。

use serde::{Deserialize, Serialize};
use sxb_application::LiveMarketViewV1;
use sxb_orders::{OrderSide, OrderStatus};
use sxb_risk::{StockRiskResultV1, StockRiskStatusV1};

use super::{fence, run_handle, LiveFailure, Observation};

const SCHEMA_VERSION: u32 = 1;
const STATUS_PROJECTED: &str = "PROJECTED";
const TONE_SUCCESS: &str = "SUCCESS";
const TONE_MUTED: &str = "MUTED";
const TONE_WARNING: &str = "WARNING";
const TONE_CRITICAL: &str = "CRITICAL";

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct WorkstationContextRequest {
    pub(super) schema_version: u32,
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
    pub(super) account_id: String,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WorkstationContextResult {
    pub(super) has_net_assets: bool,
    pub(super) net_assets_minor_units: i64,
    pub(super) has_frozen_minor_units: bool,
    pub(super) frozen_minor_units: i64,
    pub(super) risk_tone: &'static str,
    pub(super) completed_order_count: u32,
    pub(super) cancelled_order_count: u32,
    pub(super) expired_order_count: u32,
    pub(super) rejected_order_count: u32,
    pub(super) active_buy_order_count: u32,
    pub(super) active_sell_order_count: u32,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
struct OrderContextCounts {
    completed: u32,
    cancelled: u32,
    expired: u32,
    rejected: u32,
    active_buy: u32,
    active_sell: u32,
}

pub(crate) fn op_149_project_session_workstation_context_live_typed(
    handle_id: u64,
    request: WorkstationContextRequest,
) -> Result<(Observation, &'static str, WorkstationContextResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        if request.schema_version != SCHEMA_VERSION {
            return Err(request_failure(&observation, "schemaVersion must be 1"));
        }
        if request.account_id.trim().is_empty() || request.expected_generation.trim().is_empty() {
            return Err(request_failure(
                &observation,
                "required workstation context request fields are empty",
            ));
        }
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        if !entry
            .committed
            .runtime
            .account_ids()
            .contains(&request.account_id)
        {
            return Err(request_failure(
                &observation,
                "accountId is absent from the committed runtime",
            ));
        }
        let result = project(entry, &request.account_id, &observation)?;
        Ok((observation, STATUS_PROJECTED, result))
    })
}

fn project(
    entry: &super::HandleEntry,
    account_id: &str,
    observation: &Observation,
) -> Result<WorkstationContextResult, LiveFailure> {
    let runtime = &entry.committed.runtime;
    let market = entry.committed.market.view();
    let cash_buckets = runtime.cash_buckets(account_id).map_err(|error| {
        failure(
            "SXB-LIVE-ACCOUNT-LEDGER",
            observation,
            format!("cash buckets failed: {error}"),
        )
    })?;
    let mut cash_total = 0_i64;
    for bucket in &cash_buckets {
        cash_total = cash_total
            .checked_add(bucket.minor_units())
            .ok_or_else(|| {
                failure(
                    "SXB-LIVE-OVERFLOW",
                    observation,
                    "account cash total overflows signed long",
                )
            })?;
    }
    let cash_free = cash_buckets[0].minor_units();
    let frozen = account_frozen_minor_units(cash_total, cash_free);
    let risk = runtime
        .stock_risk_result(account_id, market)
        .map_err(|error| {
            failure(
                "SXB-LIVE-RISK",
                observation,
                format!("stock risk projection failed: {error}"),
            )
        })?;
    let risk_margin_equity = risk
        .snapshot()
        .map(|snapshot| snapshot.margin_equity().minor_units());
    let net_assets = if risk_margin_equity.is_some() {
        risk_margin_equity
    } else {
        let position_value = account_position_value(runtime, market, account_id, observation)?;
        account_net_assets_minor_units(None, cash_total, position_value)
    };
    let counts = order_context_counts(
        account_id,
        runtime
            .orders()
            .snapshot()
            .orders()
            .iter()
            .map(|order| (order.account_id(), order.status(), order.side())),
    );
    Ok(WorkstationContextResult {
        has_net_assets: net_assets.is_some(),
        net_assets_minor_units: net_assets.unwrap_or(0),
        has_frozen_minor_units: frozen.is_some(),
        frozen_minor_units: frozen.unwrap_or(0),
        risk_tone: risk_tone(&risk),
        completed_order_count: counts.completed,
        cancelled_order_count: counts.cancelled,
        expired_order_count: counts.expired,
        rejected_order_count: counts.rejected,
        active_buy_order_count: counts.active_buy,
        active_sell_order_count: counts.active_sell,
    })
}

fn account_position_value(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    observation: &Observation,
) -> Result<i64, LiveFailure> {
    let mut position_value = 0_i64;
    for lot in runtime.positions().lots(account_id) {
        let mark = market
            .quote(lot.instrument_id())
            .ok_or_else(|| {
                failure(
                    "SXB-LIVE-MARKET",
                    observation,
                    "position clean mark is missing",
                )
            })?
            .clean_mark()
            .raw();
        let quantity = i64::try_from(lot.signed_quantity()).map_err(|_| {
            failure(
                "SXB-LIVE-OVERFLOW",
                observation,
                "position quantity exceeds signed long",
            )
        })?;
        let market_value = mark.checked_mul(quantity).ok_or_else(|| {
            failure(
                "SXB-LIVE-OVERFLOW",
                observation,
                "position market value overflows signed long",
            )
        })?;
        if market_value < 0 {
            return Err(failure(
                "SXB-LIVE-MARKET",
                observation,
                "cash position market value is negative",
            ));
        }
        position_value = position_value.checked_add(market_value).ok_or_else(|| {
            failure(
                "SXB-LIVE-OVERFLOW",
                observation,
                "account position value overflows signed long",
            )
        })?;
    }
    Ok(position_value)
}

fn account_net_assets_minor_units(
    risk_margin_equity: Option<i64>,
    cash_total: i64,
    position_value: i64,
) -> Option<i64> {
    risk_margin_equity.or_else(|| cash_total.checked_add(position_value))
}

fn account_frozen_minor_units(cash_total: i64, cash_free: i64) -> Option<i64> {
    cash_total
        .checked_sub(cash_free)
        .filter(|value| *value >= 0)
}

fn risk_tone(result: &StockRiskResultV1) -> &'static str {
    risk_tone_for_status(result.snapshot().map(|snapshot| snapshot.status()))
}

fn risk_tone_for_status(status: Option<StockRiskStatusV1>) -> &'static str {
    match status {
        Some(StockRiskStatusV1::Healthy) => TONE_SUCCESS,
        Some(StockRiskStatusV1::NoExposure) => TONE_MUTED,
        Some(StockRiskStatusV1::Warning | StockRiskStatusV1::MarginCall) | None => TONE_WARNING,
        Some(StockRiskStatusV1::LiquidationRequired) => TONE_CRITICAL,
    }
}

fn order_context_counts<'a>(
    account_id: &str,
    orders: impl IntoIterator<Item = (&'a str, OrderStatus, OrderSide)>,
) -> OrderContextCounts {
    let mut counts = OrderContextCounts::default();
    for (order_account, status, side) in orders {
        if order_account != account_id {
            continue;
        }
        if status.is_terminal() {
            match status {
                OrderStatus::Completed => {
                    counts.completed = counts.completed.saturating_add(1);
                }
                OrderStatus::Cancelled | OrderStatus::PartiallyFilledCancelled => {
                    counts.cancelled = counts.cancelled.saturating_add(1);
                }
                OrderStatus::Expired => {
                    counts.expired = counts.expired.saturating_add(1);
                }
                OrderStatus::Rejected => {
                    counts.rejected = counts.rejected.saturating_add(1);
                }
                _ => {}
            }
        } else {
            match side {
                OrderSide::Buy => {
                    counts.active_buy = counts.active_buy.saturating_add(1);
                }
                OrderSide::Sell => {
                    counts.active_sell = counts.active_sell.saturating_add(1);
                }
            }
        }
    }
    counts
}

fn request_failure(observation: &Observation, message: impl Into<String>) -> LiveFailure {
    failure("SXB-LIVE-REQUEST", observation, message)
}

fn failure(
    code: &'static str,
    observation: &Observation,
    message: impl Into<String>,
) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone()).diagnostic_with(message)
}

// @sxb-wire-bindings-begin live_runtime_session_workstation.rs
#[path = "wire_generated/live_runtime_session_workstation.rs"]
mod _sxb_wire_generated_live_runtime_session_workstation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_session_workstation::*;
// @sxb-wire-bindings-end live_runtime_session_workstation.rs

#[cfg(test)]
mod tests {
    use super::{
        account_frozen_minor_units, account_net_assets_minor_units, order_context_counts,
        risk_tone_for_status, OrderContextCounts, WorkstationContextRequest,
    };
    use sxb_orders::{OrderSide, OrderStatus};
    use sxb_risk::StockRiskStatusV1;

    #[test]
    fn account_context_preserves_risk_priority_overflow_and_frozen_semantics() {
        assert_eq!(
            account_net_assets_minor_units(Some(-25), 100, 50),
            Some(-25)
        );
        assert_eq!(account_net_assets_minor_units(None, 100, 50), Some(150));
        assert_eq!(account_net_assets_minor_units(None, i64::MAX, 1), None);
        assert_eq!(account_frozen_minor_units(120, 100), Some(20));
        assert_eq!(account_frozen_minor_units(100, 120), None);
        assert_eq!(account_frozen_minor_units(i64::MIN, 1), None);
        assert_eq!(risk_tone_for_status(None), "WARNING");
        assert_eq!(
            risk_tone_for_status(Some(StockRiskStatusV1::Healthy)),
            "SUCCESS"
        );
        assert_eq!(
            risk_tone_for_status(Some(StockRiskStatusV1::NoExposure)),
            "MUTED"
        );
        assert_eq!(
            risk_tone_for_status(Some(StockRiskStatusV1::MarginCall)),
            "WARNING"
        );
        assert_eq!(
            risk_tone_for_status(Some(StockRiskStatusV1::LiquidationRequired)),
            "CRITICAL"
        );
    }

    #[test]
    fn order_context_counts_match_terminal_and_active_sides() {
        let counts = order_context_counts(
            "acct-a",
            [
                ("acct-a", OrderStatus::Completed, OrderSide::Buy),
                ("acct-a", OrderStatus::Cancelled, OrderSide::Sell),
                (
                    "acct-a",
                    OrderStatus::PartiallyFilledCancelled,
                    OrderSide::Sell,
                ),
                ("acct-a", OrderStatus::Expired, OrderSide::Buy),
                ("acct-a", OrderStatus::Rejected, OrderSide::Buy),
                ("acct-a", OrderStatus::Active, OrderSide::Buy),
                ("acct-a", OrderStatus::PartiallyFilled, OrderSide::Sell),
                ("acct-b", OrderStatus::Active, OrderSide::Buy),
            ],
        );
        assert_eq!(
            counts,
            OrderContextCounts {
                completed: 1,
                cancelled: 2,
                expired: 1,
                rejected: 1,
                active_buy: 1,
                active_sell: 1,
            }
        );
    }

    #[test]
    fn abi_149_empty_account_context_is_closed_and_fenced() {
        let initialized: serde_json::Value =
            serde_json::from_str(&super::super::initialize_test_fixture()).expect("fixture JSON");
        let handle_id = initialized["handleId"].as_u64().expect("fixture handle");
        let request = WorkstationContextRequest {
            schema_version: 1,
            expected_generation: "0000000001".to_owned(),
            expected_sequence: 0,
            account_id: "acct-alpha".to_owned(),
        };
        let (_, status, result) = match super::op_149_project_session_workstation_context_live_typed(
            handle_id,
            request.clone(),
        ) {
            Ok(value) => value,
            Err(_) => panic!("ABI149 empty account context must succeed"),
        };
        assert_eq!(status, "PROJECTED");
        assert_eq!(result.completed_order_count, 0);
        assert_eq!(result.cancelled_order_count, 0);
        assert_eq!(result.expired_order_count, 0);
        assert_eq!(result.rejected_order_count, 0);
        assert_eq!(result.active_buy_order_count, 0);
        assert_eq!(result.active_sell_order_count, 0);
        assert!(matches!(
            result.risk_tone,
            "SUCCESS" | "MUTED" | "WARNING" | "CRITICAL"
        ));
        if result.has_frozen_minor_units {
            assert!(result.frozen_minor_units >= 0);
        } else {
            assert_eq!(result.frozen_minor_units, 0);
        }
        if !result.has_net_assets {
            assert_eq!(result.net_assets_minor_units, 0);
        }

        let fenced = WorkstationContextRequest {
            expected_sequence: 99,
            ..request.clone()
        };
        assert!(
            super::op_149_project_session_workstation_context_live_typed(handle_id, fenced)
                .is_err()
        );
        let unknown_account = WorkstationContextRequest {
            account_id: "acct-missing".to_owned(),
            ..request
        };
        assert!(
            super::op_149_project_session_workstation_context_live_typed(
                handle_id,
                unknown_account
            )
            .is_err()
        );
        let _ = super::super::close(handle_id);
    }
}
