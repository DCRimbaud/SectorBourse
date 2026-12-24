//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_official_close.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   通过 ABI33 的 fenced 只读操作返回 Rust live runtime 已认证官方日收盘历史。
//!
//! 边界与不变量：
//!   请求只包含 generation、sequence、instrument、截止日和窗口大小；响应只暴露已提交认证
//!   快照的公开证据，不暴露内部历史哈希、未完成 tick 观测或可写 owner。读取不得推进 sequence
//!   或改变 state hash。
//!
//! 失败语义：
//!   generation/sequence 漂移、未知标的、非法窗口或超出有符号 64 位整数范围失败关闭；没有认证样本时
//!   返回显式空数组，不回退 clean mark、最后 tick 或商品报价历史。
//!
//! 线程/生命周期：
//!   只能由 live handle owner 线程调用，关闭后的句柄由单调高水位识别并拒绝访问。
//!
//! 已知风险：
//!   读取结果按请求窗口完整返回当前已认证历史；响应大小由现有 ABI 缓冲边界约束。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END

#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{fence, run_handle, LiveFailure, Observation};
use serde::{Deserialize, Serialize};
use sxb_application::{
    LiveMarketViewV1, OfficialCloseSnapshotV1, OFFICIAL_CLOSE_POLICY_ID,
    OFFICIAL_CLOSE_POLICY_VERSION,
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OfficialCloseHistoryReadRequest {
    expected_generation: String,
    expected_sequence: u64,
    instrument_id: String,
    through_game_day: u64,
    target_window_days: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OfficialCloseHistoryReadResult {
    policy_id: &'static str,
    policy_version: u64,
    instrument_id: String,
    through_game_day: u64,
    target_window_days: u32,
    availability: &'static str,
    available_count: u32,
    snapshots: Vec<OfficialCloseSnapshotView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OfficialCloseSnapshotView {
    snapshot_id: String,
    game_day: u64,
    official_close_raw: i64,
    raw_observation_count: u32,
    eligible_observation_count: u32,
    source_state_version: u64,
    captured_tick: u64,
    source_hash: String,
}

#[cfg(test)]
pub(super) fn read_official_close_history(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: OfficialCloseHistoryReadRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let result = build_result(entry.committed.market.view(), request, &observation)?;
            let value = serde_json::to_value(&result).map_err(|error| {
                let mut failure = LiveFailure::with_observation(
                    "SXB-LIVE-OFFICIAL-CLOSE-SERIALIZE",
                    observation.clone(),
                );
                failure.diagnostic = Some(error.to_string());
                failure
            })?;
            Ok((observation, value))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "OFFICIAL_CLOSE_HISTORY",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn read_official_close_history_live_typed(
    handle_id: u64,
    request: OfficialCloseHistoryReadRequest,
) -> Result<(Observation, &'static str, OfficialCloseHistoryReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let result = build_result(entry.committed.market.view(), request, &observation)?;
        Ok((observation, "OFFICIAL_CLOSE_HISTORY", result))
    })
}

fn build_result(
    market: LiveMarketViewV1<'_>,
    request: OfficialCloseHistoryReadRequest,
    observation: &Observation,
) -> Result<OfficialCloseHistoryReadResult, LiveFailure> {
    let instrument_id = request.instrument_id.trim();
    if instrument_id.is_empty()
        || instrument_id.len() > 128
        || instrument_id
            .bytes()
            .any(|byte| !(0x21..=0x7e).contains(&byte))
    {
        return Err(read_failure(
            "SXB-LIVE-OFFICIAL-CLOSE-INSTRUMENT",
            observation,
            "instrumentId must be bounded visible ASCII without spaces",
        ));
    }
    if !market.contains_instrument(instrument_id) {
        return Err(read_failure(
            "SXB-LIVE-OFFICIAL-CLOSE-INSTRUMENT",
            observation,
            "instrumentId is not present in the committed runtime quote set",
        ));
    }
    if request.through_game_day > i64::MAX as u64 {
        return Err(read_failure(
            "SXB-LIVE-OFFICIAL-CLOSE-WINDOW",
            observation,
            "throughGameDay exceeds Java long",
        ));
    }
    let target_window_days = usize::try_from(request.target_window_days).map_err(|_| {
        read_failure(
            "SXB-LIVE-OFFICIAL-CLOSE-WINDOW",
            observation,
            "targetWindowDays is invalid",
        )
    })?;
    if target_window_days == 0 {
        return Err(read_failure(
            "SXB-LIVE-OFFICIAL-CLOSE-WINDOW",
            observation,
            "targetWindowDays must be positive",
        ));
    }
    let snapshots = market
        .official_close_history()
        .history(instrument_id, request.through_game_day, target_window_days)
        .map_err(|error| {
            read_failure(
                "SXB-LIVE-OFFICIAL-CLOSE-HISTORY",
                observation,
                error.to_string(),
            )
        })?;
    let available_count = u32::try_from(snapshots.len()).map_err(|_| {
        read_failure(
            "SXB-LIVE-OFFICIAL-CLOSE-WINDOW",
            observation,
            "official close result count exceeds u32",
        )
    })?;
    Ok(OfficialCloseHistoryReadResult {
        policy_id: OFFICIAL_CLOSE_POLICY_ID,
        policy_version: OFFICIAL_CLOSE_POLICY_VERSION,
        instrument_id: instrument_id.to_owned(),
        through_game_day: request.through_game_day,
        target_window_days: request.target_window_days,
        availability: if snapshots.is_empty() {
            "NO_CERTIFIED_SAMPLES"
        } else {
            "CERTIFIED_SAMPLES"
        },
        available_count,
        snapshots: snapshots.iter().map(snapshot_view).collect(),
    })
}

fn snapshot_view(value: &OfficialCloseSnapshotV1) -> OfficialCloseSnapshotView {
    OfficialCloseSnapshotView {
        snapshot_id: value.snapshot_id().to_owned(),
        game_day: value.game_day(),
        official_close_raw: value.official_close_raw(),
        raw_observation_count: value.raw_observation_count(),
        eligible_observation_count: value.eligible_observation_count(),
        source_state_version: value.source_state_version(),
        captured_tick: value.captured_tick(),
        source_hash: value.source_hash().to_owned(),
    }
}

fn read_failure(
    code: &'static str,
    observation: &Observation,
    diagnostic: impl Into<String>,
) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone()).diagnostic_with(diagnostic)
}

// @sxb-wire-bindings-begin live_runtime_official_close.rs
#[path = "wire_generated/live_runtime_official_close.rs"]
mod _sxb_wire_generated_live_runtime_official_close;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_official_close::*;
// @sxb-wire-bindings-end live_runtime_official_close.rs
