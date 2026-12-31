//! ABI117 市场会话推进的原子应用协调器。
//!
//! 唯一 committed 市场 owner 与执行运行时在隔离候选上逐 tick 成交、应用冲击、日切并推进
//! 公司日、基金和分红服务时钟；任何领域失败都不发布部分状态。

use crate::market_day_open_derivation::derive_market_day_open_facts_for_clock;
use crate::{
    LiveCashStockRuntimeV1, LiveMarketAdvanceReceiptV1, LiveMarketStateV1, LiveRuntimeError,
    LiveRuntimeErrorCode,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::{
    encode_binary_snapshot, BinarySnapshotKind, BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_corporate::{
    CompanyCatalogV1, CompanyDayDomainV1, CompanyDayMutationStatusV1, CompanyLifecyclePolicyV1,
    CompanyObservationBatchV1, CompanyQuarterlyFinancialObservationV1, DividendRuntimeOwnerV1,
    InstrumentLifecycle, MarketExistence, ShutdownBaselineObservationV1,
};
use sxb_funds::FundRuntimeOwnerV1;
use sxb_market::{
    MarketClockAdvanceStatusV1, MarketClockTargetV1, MarketDayOpenFactsV1,
    MarketDayOpenFrozenLaneV1, MarketDayOpenLaneObservationV1, MarketDayOpenObservationV1,
    MarketDayOpenObservedLaneV1, MarketSessionClockV1,
};

fn failure(code: LiveRuntimeErrorCode, diagnostic: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, diagnostic)
}

fn market_clock_failure(error: sxb_market::MarketClockErrorV1) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

/// 单个已封闭市场日的公司日观察输入。
#[derive(Clone, Debug)]
pub struct LiveCompanyDayObservationV1 {
    /// 与关闭日绑定的游戏日。
    pub game_day: u64,
    /// 公司目录、生命周期和停产基线共同观察批次。
    pub batch: CompanyObservationBatchV1,
    /// 本次观察采用的冻结策略。
    pub policy: CompanyLifecyclePolicyV1,
    /// 停产设施观察；未提供时为未观察。
    pub shutdown_baseline: ShutdownBaselineObservationV1,
    /// 公司日域尚未绑定时用于建立 owner 的目录。
    pub catalog: Option<CompanyCatalogV1>,
    /// 本次由活跃移动市场投影出的独立经营贡献。
    pub mobile_operating_observations: Vec<sxb_corporate::MobileOperatingObservationV1>,
    /// 仅在季末日捕获的公司财务事实；非季末日为空。
    pub quarterly_financial_observations: Vec<CompanyQuarterlyFinancialObservationV1>,
}

/// 与市场推进同事务提交的可选 side-domain 候选状态。
#[derive(Clone)]
pub struct LiveMarketSideDomainStateV1 {
    /// 可选基金 owner。
    pub fund_runtime: Option<FundRuntimeOwnerV1>,
    /// 可选分红 owner。
    pub dividend_runtime: Option<DividendRuntimeOwnerV1>,
    /// 可选公司日组合 owner。
    pub company_day: Option<CompanyDayDomainV1>,
}

/// 一次市场会话推进的领域输入。
#[derive(Clone, Debug)]
pub struct LiveMarketAdvancePlanV1 {
    /// 调用方幂等身份。
    pub request_id: String,
    /// 完整请求规范载荷的 SHA-256。
    pub request_hash: String,
    /// 目标市场时钟位置；localTick 等于 ticksPerDay 时表示闭市游标。
    pub target: MarketClockTargetV1,
    /// 本次跨日需要使用的完整原始日开事实，按目标日索引。
    pub day_open_facts: BTreeMap<u64, MarketDayOpenFactsV1>,
    /// 每个新关闭市场日对应的公司日观察。
    pub company_day_observations: Vec<LiveCompanyDayObservationV1>,
}

/// 原子市场推进返回的完整候选状态和规范结果。
#[derive(Clone)]
pub struct LiveMarketAdvanceOutcomeV1 {
    /// 推进后的执行运行时。
    pub runtime: LiveCashStockRuntimeV1,
    /// 推进后的唯一 committed 市场 owner。
    pub market: LiveMarketStateV1,
    /// 推进后的 side-domain 候选。
    pub side_domains: LiveMarketSideDomainStateV1,
    /// 已持久化回执或新生成回执的版本化二进制结果快照。
    pub result_snapshot: Vec<u8>,
    /// 目标已由 committed 状态满足，未生成新回执或发布候选。
    pub replayed: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 市场推进结果中的时钟位置。
pub struct LiveMarketAdvancePositionV1 {
    /// 市场日。
    pub day_id: u64,
    /// 日内刻度。
    pub local_tick: u32,
    /// 全局账本刻度。
    pub ledger_tick: u64,
    /// 是否处于闭市游标。
    pub closed: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 单次推进的成交与过期事件摘要。
pub struct LiveMarketAdvanceTickV1 {
    /// 市场日。
    pub day_id: u64,
    /// 日内刻度。
    pub local_tick: u32,
    /// 全局账本刻度。
    pub ledger_tick: u64,
    /// 成交身份列表。
    pub fill_ids: Vec<String>,
    /// 过期订单身份列表。
    pub expired_order_ids: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 新开市场日的证据摘要。
pub struct LiveMarketAdvanceOpenDayV1 {
    /// 市场日。
    pub day_id: u64,
    /// 日开事实哈希。
    pub facts_hash: String,
    /// 日开组合哈希。
    pub bundle_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 单个关闭日的公司日观察结果。
pub struct LiveMarketAdvanceCompanyDayV1 {
    /// 游戏日。
    pub game_day: u64,
    /// 公司日变更状态。
    pub status: String,
    /// 公司日原因码。
    pub reason_code: Option<String>,
    /// 生命周期状态。
    pub lifecycle_status: Option<String>,
    /// 生命周期原因码。
    pub lifecycle_reason_code: Option<String>,
    /// 停产基线观察状态。
    pub shutdown_baseline: String,
    /// 公司日状态哈希。
    pub state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 基金服务时钟在推进前后的位置。
pub struct LiveMarketAdvanceFundServiceV1 {
    /// 推进前服务 tick。
    pub before_tick: Option<i64>,
    /// 推进前服务日。
    pub before_day: Option<u64>,
    /// 推进后服务 tick。
    pub after_tick: Option<i64>,
    /// 推进后服务日。
    pub after_day: Option<u64>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 分红服务时钟在推进前后的位置。
pub struct LiveMarketAdvanceDividendServiceV1 {
    /// 推进前服务日。
    pub before_day: Option<u64>,
    /// 推进后服务日。
    pub after_day: Option<u64>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
/// 市场会话推进的版本化强类型结果快照。
pub struct LiveMarketAdvanceResultV1 {
    /// 调用结果状态，由 ABI 在恢复回执时重写。
    pub status: String,
    /// 调用方幂等身份。
    pub request_id: String,
    /// 推进前位置。
    pub from: LiveMarketAdvancePositionV1,
    /// 推进后位置。
    pub to: LiveMarketAdvancePositionV1,
    /// 逐 tick 成交摘要。
    pub ticks: Vec<LiveMarketAdvanceTickV1>,
    /// 本次关闭的市场日。
    pub closed_days: Vec<u64>,
    /// 本次打开的市场日。
    pub opened_days: Vec<LiveMarketAdvanceOpenDayV1>,
    /// 本次关闭日的公司日观察结果。
    pub company_days: Vec<LiveMarketAdvanceCompanyDayV1>,
    /// 基金服务时钟变化。
    pub fund_service: LiveMarketAdvanceFundServiceV1,
    /// 分红服务时钟变化。
    pub dividend_service: LiveMarketAdvanceDividendServiceV1,
    /// 可恢复原因码。
    pub reason_code: Option<String>,
    /// 稳定诊断码。
    pub diagnostic_code: Option<String>,
    /// 稳定诊断文本。
    pub diagnostic: Option<String>,
}

/// 在隔离候选上执行完整市场推进，并在成功时写入唯一幂等回执。
#[allow(clippy::too_many_arguments)]
pub fn advance_live_market_session(
    runtime: LiveCashStockRuntimeV1,
    market: LiveMarketStateV1,
    side_domains: LiveMarketSideDomainStateV1,
    plan: LiveMarketAdvancePlanV1,
) -> Result<LiveMarketAdvanceOutcomeV1, LiveRuntimeError> {
    let LiveMarketAdvancePlanV1 {
        request_id,
        request_hash,
        target,
        day_open_facts,
        company_day_observations,
    } = plan;
    advance_live_market_session_from_source(
        runtime,
        market,
        side_domains,
        request_id,
        request_hash,
        target,
        company_day_observations,
        DayOpenInputSourceV1::Facts(day_open_facts),
    )
}

impl LiveMarketAdvancePlanV1 {
    /// 使用原始日开观察执行市场推进，并在每个真实日边界从候选时钟现场派生 facts。
    #[allow(clippy::too_many_arguments)]
    pub fn execute_raw_day_open(
        runtime: LiveCashStockRuntimeV1,
        market: LiveMarketStateV1,
        side_domains: LiveMarketSideDomainStateV1,
        request_id: String,
        request_hash: String,
        target: MarketClockTargetV1,
        raw_day_open_observations: Vec<MarketDayOpenObservationV1>,
        company_day_observations: Vec<LiveCompanyDayObservationV1>,
    ) -> Result<LiveMarketAdvanceOutcomeV1, LiveRuntimeError> {
        let observations = index_raw_day_open_observations(raw_day_open_observations)?;
        advance_live_market_session_from_source(
            runtime,
            market,
            side_domains,
            request_id,
            request_hash,
            target,
            company_day_observations,
            DayOpenInputSourceV1::Raw(observations),
        )
    }
}

enum DayOpenInputSourceV1 {
    Facts(BTreeMap<u64, MarketDayOpenFactsV1>),
    Raw(BTreeMap<u64, MarketDayOpenObservationV1>),
}

impl DayOpenInputSourceV1 {
    fn is_empty(&self) -> bool {
        match self {
            Self::Facts(values) => values.is_empty(),
            Self::Raw(values) => values.is_empty(),
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn advance_live_market_session_from_source(
    runtime: LiveCashStockRuntimeV1,
    market: LiveMarketStateV1,
    side_domains: LiveMarketSideDomainStateV1,
    request_id: String,
    request_hash: String,
    target: MarketClockTargetV1,
    company_day_observations: Vec<LiveCompanyDayObservationV1>,
    mut open_source: DayOpenInputSourceV1,
) -> Result<LiveMarketAdvanceOutcomeV1, LiveRuntimeError> {
    market.validate_for_advance()?;
    runtime.validate_state_with_market(market.view())?;
    validate_request_hash(&request_hash)?;
    if request_id.is_empty() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "market advance requestId must not be empty",
        ));
    }
    if let Some(existing) = market.receipt(&request_id) {
        if existing.request_hash() != request_hash {
            return Err(failure(
                LiveRuntimeErrorCode::IdempotencyConflict,
                "market advance requestId was reused with another payload",
            ));
        }
        let result_snapshot = existing.result_snapshot().to_vec();
        return Ok(LiveMarketAdvanceOutcomeV1 {
            runtime,
            market,
            side_domains,
            result_snapshot,
            replayed: true,
        });
    }

    validate_target(market.clock(), target)?;
    let required_open_days = required_open_days(market.clock(), target)?;
    validate_day_open_source_keys(&required_open_days, &open_source, market.clock())?;
    let expected_closed_days = expected_closed_days(market.clock(), target)?;
    let company_observations =
        index_company_observations(company_day_observations, &expected_closed_days)?;
    validate_side_domain_clock_state(market.clock(), &side_domains)?;
    let from = market_position_document(&market);
    if target_reached(market.clock(), target) {
        let result_snapshot = encode_result(LiveMarketAdvanceResultV1 {
            status: String::new(),
            request_id,
            from: from.clone(),
            to: from,
            ticks: Vec::new(),
            closed_days: Vec::new(),
            opened_days: Vec::new(),
            company_days: Vec::new(),
            fund_service: fund_service_document(
                &side_domains.fund_runtime,
                &side_domains.fund_runtime,
                market.clock(),
            )?,
            dividend_service: dividend_service_document(
                &side_domains.dividend_runtime,
                &side_domains.dividend_runtime,
            ),
            reason_code: None,
            diagnostic_code: None,
            diagnostic: None,
        })?;
        return Ok(LiveMarketAdvanceOutcomeV1 {
            runtime,
            market,
            side_domains,
            result_snapshot,
            replayed: true,
        });
    }

    let mut runtime_candidate = runtime;
    let mut market_candidate = market;
    let mut side_candidate = side_domains.clone();
    let mut ticks = Vec::new();
    let mut closed_days = Vec::new();
    let mut opened_days = Vec::new();
    let mut company_days = Vec::new();
    let original_fund = side_candidate.fund_runtime.clone();
    let original_dividend = side_candidate.dividend_runtime.clone();
    if market_candidate.price_path().is_none() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "legacy market snapshot is read-only",
        ));
    }

    // 目标是“本次调用返回时”的已提交时钟位置：循环先执行当前可执行 tick，再把时钟推进到
    // 下一个位置。因此 target=(dayN,tick0) 只完成前日闭市与当日开盘，不执行 dayN 的 tick0 交易；
    // 自动单要等下一次推进离开 tick0 时才在开日执行步成交。
    while !target_reached(market_candidate.clock(), target) {
        if market_candidate.clock().is_closed() {
            let current_day = market_candidate.clock().day_id();
            let next_day = current_day.checked_add(1).ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "next market day overflow")
            })?;
            let facts = match &mut open_source {
                DayOpenInputSourceV1::Facts(values) => {
                    values.remove(&next_day).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::InvalidMarketState,
                            format!("day-open facts for day {next_day} are missing"),
                        )
                    })?
                }
                DayOpenInputSourceV1::Raw(values) => {
                    let observation = values.remove(&next_day).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::InvalidMarketState,
                            format!("raw day-open observation for day {next_day} is missing"),
                        )
                    })?;
                    let (observation, admitted_new_instruments) =
                        prepare_raw_day_open_for_new_listings(
                            market_candidate.clock(),
                            observation,
                            &side_candidate,
                        )?;
                    derive_market_day_open_facts_for_clock(
                        market_candidate.clock(),
                        market_candidate.price_history(),
                        observation,
                        &admitted_new_instruments,
                    )?
                }
            };
            let advance = market_candidate.open_next_day_deferred(facts)?;
            if advance.status() != MarketClockAdvanceStatusV1::Advanced {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "next market day open did not advance the clock",
                ));
            }
            opened_days.extend(advance.opened_days().iter().map(|value| {
                LiveMarketAdvanceOpenDayV1 {
                    day_id: value.day_id(),
                    facts_hash: value.facts_hash().to_owned(),
                    bundle_hash: value.bundle_hash().to_owned(),
                }
            }));
            runtime_candidate.observe_committed_market_quotes(market_candidate.view())?;
            advance_service_clocks(&mut side_candidate, market_candidate.view())?;
            continue;
        }

        let day_id = market_candidate.clock().day_id();
        let local_tick = market_candidate.clock().local_tick();
        let ledger_tick = market_candidate.ledger_tick();
        let mut fill_ids = Vec::new();
        let mut expired_order_ids = Vec::new();
        execute_path_step(
            &mut runtime_candidate,
            &mut market_candidate,
            &mut fill_ids,
            &mut expired_order_ids,
        )?;
        let next_local = local_tick
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "market local tick overflow"))?;
        let ticks_per_day = market_candidate.clock().ticks_per_day();
        if next_local < ticks_per_day {
            let next_target = market_candidate.price_path_target_step(next_local)?;
            loop {
                let current_step = market_candidate
                    .price_path()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::InvalidMarketState,
                            "price path disappeared during internal step execution",
                        )
                    })?
                    .common_step_index()?;
                let Some(next_step) = current_step.checked_add(1) else {
                    return Err(failure(
                        LiveRuntimeErrorCode::Overflow,
                        "price path step overflow",
                    ));
                };
                if next_step >= next_target {
                    break;
                }
                if !market_candidate.advance_price_path_execution_step()? {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "price path ended before the external tick target",
                    ));
                }
                execute_path_step(
                    &mut runtime_candidate,
                    &mut market_candidate,
                    &mut fill_ids,
                    &mut expired_order_ids,
                )?;
            }
            market_candidate.observe_official_close_current_deferred()?;
            let advance = market_candidate.advance_next_tick_deferred()?;
            if advance.status() != MarketClockAdvanceStatusV1::Advanced {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "next market tick did not advance the clock",
                ));
            }
            market_candidate.advance_ledger_tick_deferred()?;
            runtime_candidate.observe_committed_market_quotes(market_candidate.view())?;
            advance_service_clocks(&mut side_candidate, market_candidate.view())?;
            fill_ids.sort();
            fill_ids.dedup();
            expired_order_ids.sort();
            expired_order_ids.dedup();
            ticks.push(LiveMarketAdvanceTickV1 {
                day_id,
                local_tick,
                ledger_tick,
                fill_ids,
                expired_order_ids,
            });
        } else {
            while market_candidate.advance_price_path_execution_step()? {
                execute_path_step(
                    &mut runtime_candidate,
                    &mut market_candidate,
                    &mut fill_ids,
                    &mut expired_order_ids,
                )?;
            }
            let advance = market_candidate.close_day_deferred()?;
            // 最后可执行 tick 的成交影响会先把全部 lane 推到闭市游标；此时 close_day 的
            // 幂等 Replayed 与首次 Advanced 都表示闭市完成，仍须以最终时钟状态为准。
            let closed_now = matches!(
                advance.status(),
                MarketClockAdvanceStatusV1::Advanced | MarketClockAdvanceStatusV1::Replayed
            );
            if !closed_now || !market_candidate.clock().is_closed() {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "day close did not reach the closed market cursor",
                ));
            }
            market_candidate.observe_official_close_current_deferred()?;
            expired_order_ids.extend(runtime_candidate.execute_day_end(market_candidate.view())?);
            expired_order_ids.sort();
            expired_order_ids.dedup();
            market_candidate.certify_official_close_day_deferred(day_id)?;
            if let Some(observation) = company_observations.get(&day_id) {
                company_days.push(apply_company_day_observation(
                    &mut side_candidate,
                    observation,
                    &market_candidate,
                )?);
            } else if side_candidate.company_day.is_some() {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    format!("company day observation for closed day {day_id} is missing"),
                ));
            }
            advance_service_clocks(&mut side_candidate, market_candidate.view())?;
            market_candidate.advance_ledger_tick_deferred()?;
            closed_days.push(day_id);
            fill_ids.sort();
            fill_ids.dedup();
            ticks.push(LiveMarketAdvanceTickV1 {
                day_id,
                local_tick,
                ledger_tick,
                fill_ids,
                expired_order_ids,
            });
        }
    }
    if !open_source.is_empty() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "unused day-open facts remain after market advance",
        ));
    }
    if company_observations
        .keys()
        .any(|day| !closed_days.contains(day))
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "company day observation targets a market day that did not close",
        ));
    }
    runtime_candidate.validate_state_with_market(market_candidate.view())?;
    let to = market_position_document(&market_candidate);
    let result_snapshot = encode_result(LiveMarketAdvanceResultV1 {
        status: String::new(),
        request_id: request_id.clone(),
        from: from.clone(),
        to: to.clone(),
        ticks,
        closed_days,
        opened_days,
        company_days,
        fund_service: fund_service_document(
            &original_fund,
            &side_candidate.fund_runtime,
            market_candidate.clock(),
        )?,
        dividend_service: dividend_service_document(
            &original_dividend,
            &side_candidate.dividend_runtime,
        ),
        reason_code: None,
        diagnostic_code: None,
        diagnostic: None,
    })?;
    let receipt = LiveMarketAdvanceReceiptV1::new(
        request_id,
        request_hash,
        from.day_id,
        from.local_tick,
        from.ledger_tick,
        to.day_id,
        to.local_tick,
        to.ledger_tick,
        result_snapshot.clone(),
    )?;
    market_candidate.insert_receipt_deferred(receipt)?;
    market_candidate.refresh_official_close_hash()?;
    market_candidate.validate_for_advance_after_refresh()?;
    Ok(LiveMarketAdvanceOutcomeV1 {
        runtime: runtime_candidate,
        market: market_candidate,
        side_domains: side_candidate,
        result_snapshot,
        replayed: false,
    })
}

fn execute_path_step(
    runtime: &mut LiveCashStockRuntimeV1,
    market: &mut LiveMarketStateV1,
    fill_ids: &mut Vec<String>,
    expired_order_ids: &mut Vec<String>,
) -> Result<(), LiveRuntimeError> {
    let (fills, expired) = runtime.execute_market_tick(market)?;
    fill_ids.extend(fills);
    expired_order_ids.extend(expired);
    Ok(())
}

fn index_raw_day_open_observations(
    observations: Vec<MarketDayOpenObservationV1>,
) -> Result<BTreeMap<u64, MarketDayOpenObservationV1>, LiveRuntimeError> {
    let mut indexed = BTreeMap::new();
    let mut previous_day = None;
    for observation in observations {
        let day_id = observation.day_id();
        if let Some(previous) = previous_day {
            if day_id <= previous {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "raw day-open observations must be strictly ordered by dayId",
                ));
            }
        }
        previous_day = Some(day_id);
        if indexed.insert(day_id, observation).is_some() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("duplicate raw day-open observation for day {day_id}"),
            ));
        }
    }
    Ok(indexed)
}

fn validate_day_open_source_keys(
    required_days: &[u64],
    source: &DayOpenInputSourceV1,
    clock: &MarketSessionClockV1,
) -> Result<(), LiveRuntimeError> {
    match source {
        DayOpenInputSourceV1::Facts(facts) => validate_day_fact_keys(required_days, facts, clock),
        DayOpenInputSourceV1::Raw(observations) => {
            for day in required_days {
                observations.get(day).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("raw day-open observation for day {day} is missing"),
                    )
                })?;
            }
            if observations
                .keys()
                .any(|day| !required_days.iter().any(|required| required == day))
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "raw day-open observations contain a day outside the traversed market path",
                ));
            }
            Ok(())
        }
    }
}

fn prepare_raw_day_open_for_new_listings(
    clock: &MarketSessionClockV1,
    observation: MarketDayOpenObservationV1,
    side_domains: &LiveMarketSideDomainStateV1,
) -> Result<(MarketDayOpenObservationV1, BTreeSet<String>), LiveRuntimeError> {
    let day_id = observation.day_id();
    let current: BTreeSet<&str> = clock.lanes().markets().keys().map(String::as_str).collect();
    let mut known_candidates = BTreeSet::new();
    let mut admitted = BTreeSet::new();
    let mut halted_current = BTreeSet::new();
    if let Some(company_day) = side_domains.company_day.as_ref() {
        for state in company_day.lifecycle().state_values() {
            let instrument_id = crate::economy_company_projection::equity_instrument_id(
                state.identity().company_id(),
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("company instrument identity is invalid: {error}"),
                )
            })?;
            if current.contains(instrument_id.as_str()) {
                if !(state.listed()
                    && state.instrument_lifecycle() == InstrumentLifecycle::Active
                    && state.market_existence() == MarketExistence::Present)
                {
                    halted_current.insert(instrument_id);
                }
                continue;
            }
            known_candidates.insert(instrument_id.clone());
            if state.listed()
                && state.instrument_lifecycle() == InstrumentLifecycle::Active
                && state.market_existence() == MarketExistence::Present
            {
                admitted.insert(instrument_id);
            }
        }
    }

    let mut kept = BTreeMap::new();
    for (instrument_id, mut lane) in observation.into_lanes() {
        if current.contains(instrument_id.as_str()) && halted_current.contains(&instrument_id) {
            lane = freeze_day_open_lane(lane);
        }
        if current.contains(instrument_id.as_str()) || admitted.contains(&instrument_id) {
            kept.insert(instrument_id, lane);
        } else if !known_candidates.contains(&instrument_id) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!(
                    "raw day-open observation for day {day_id} contains unknown extra instrument {instrument_id}"
                ),
            ));
        }
    }
    for instrument_id in clock.lanes().markets().keys() {
        if !kept.contains_key(instrument_id) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!(
                    "raw day-open observation for day {day_id} is missing committed lane {instrument_id}"
                ),
            ));
        }
    }
    for instrument_id in &admitted {
        if !kept.contains_key(instrument_id) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!(
                    "listed company instrument {instrument_id} is missing raw day-open observation for day {day_id}"
                ),
            ));
        }
    }
    let observation = MarketDayOpenObservationV1::new(day_id, kept).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            format!("filtered raw day-open observation is invalid: {error}"),
        )
    })?;
    Ok((observation, admitted))
}

fn freeze_day_open_lane(lane: MarketDayOpenLaneObservationV1) -> MarketDayOpenLaneObservationV1 {
    match lane {
        MarketDayOpenLaneObservationV1::Observed(observed) => {
            let observed: MarketDayOpenObservedLaneV1 = *observed;
            MarketDayOpenLaneObservationV1::Frozen(MarketDayOpenFrozenLaneV1 {
                instrument_id: observed.instrument_id,
                shares_outstanding_units: observed.shares_outstanding_units,
                liquidity_policy: observed.liquidity_policy,
                tick_policy: observed.tick_policy,
            })
        }
        frozen => frozen,
    }
}

fn validate_request_hash(value: &str) -> Result<(), LiveRuntimeError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "market advance requestHash must be lowercase SHA-256",
        ));
    }
    Ok(())
}

fn validate_target(
    clock: &sxb_market::MarketSessionClockV1,
    target: MarketClockTargetV1,
) -> Result<(), LiveRuntimeError> {
    if target.local_tick() > clock.ticks_per_day() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "market advance target localTick exceeds ticksPerDay",
        ));
    }
    let current = clock.position();
    if target.day_id() < current.day_id()
        || (target.day_id() == current.day_id()
            && !(clock.is_closed() && target.local_tick() == clock.ticks_per_day())
            && target.local_tick() < current.local_tick())
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "market advance target precedes the committed clock",
        ));
    }
    if clock.is_closed()
        && target.day_id() == clock.day_id()
        && target.local_tick() != clock.ticks_per_day()
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "closed market day requires the closed cursor sentinel",
        ));
    }
    Ok(())
}

fn target_reached(clock: &sxb_market::MarketSessionClockV1, target: MarketClockTargetV1) -> bool {
    if target.day_id() != clock.day_id() {
        return false;
    }
    if target.local_tick() == clock.ticks_per_day() {
        clock.is_closed()
    } else {
        !clock.is_closed() && clock.local_tick() == target.local_tick()
    }
}

fn required_open_days(
    clock: &sxb_market::MarketSessionClockV1,
    target: MarketClockTargetV1,
) -> Result<Vec<u64>, LiveRuntimeError> {
    if target.day_id() <= clock.day_id() {
        return Ok(Vec::new());
    }
    let mut days = Vec::new();
    let mut day = clock.day_id().checked_add(1).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "next open market day overflow",
        )
    })?;
    loop {
        days.push(day);
        if day == target.day_id() {
            return Ok(days);
        }
        day = day.checked_add(1).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "open market day range overflow",
            )
        })?;
    }
}

fn validate_day_fact_keys(
    required_days: &[u64],
    facts: &BTreeMap<u64, MarketDayOpenFactsV1>,
    clock: &sxb_market::MarketSessionClockV1,
) -> Result<(), LiveRuntimeError> {
    for day in required_days {
        let value = facts.get(day).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("day-open facts for day {day} are missing"),
            )
        })?;
        if value.day_id() != *day
            || value.generation_id() != clock.generation_id()
            || value.ticks_per_day() != clock.ticks_per_day()
            || value.lanes().len() != clock.lanes().markets().len()
            || value
                .lanes()
                .keys()
                .any(|instrument| !clock.lanes().markets().contains_key(instrument))
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("day-open facts for day {day} do not close over the committed market"),
            ));
        }
        if value.recompute_hash().map_err(market_clock_failure)? != value.facts_hash() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("day-open facts hash for day {day} does not re-derive"),
            ));
        }
    }
    if facts
        .keys()
        .any(|day| !required_days.iter().any(|required| required == day))
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "day-open facts contain a day outside the traversed market path",
        ));
    }
    Ok(())
}

fn expected_closed_days(
    clock: &sxb_market::MarketSessionClockV1,
    target: MarketClockTargetV1,
) -> Result<Vec<u64>, LiveRuntimeError> {
    let mut days = Vec::new();
    if !clock.is_closed()
        && (target.day_id() > clock.day_id()
            || (target.day_id() == clock.day_id() && target.local_tick() == clock.ticks_per_day()))
    {
        days.push(clock.day_id());
    }
    if target.day_id() > clock.day_id() {
        let mut day = clock
            .day_id()
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "closed market day overflow"))?;
        while day < target.day_id()
            || (day == target.day_id() && target.local_tick() == clock.ticks_per_day())
        {
            days.push(day);
            if day == target.day_id() {
                break;
            }
            day = day.checked_add(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "closed market day range overflow",
                )
            })?;
        }
    }
    Ok(days)
}

fn index_company_observations(
    observations: Vec<LiveCompanyDayObservationV1>,
    expected_closed_days: &[u64],
) -> Result<BTreeMap<u64, LiveCompanyDayObservationV1>, LiveRuntimeError> {
    let mut indexed = BTreeMap::new();
    for observation in observations {
        let day = observation.game_day;
        if !expected_closed_days.contains(&day) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("company day observation day {day} is outside closed days"),
            ));
        }
        if indexed.insert(day, observation).is_some() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("duplicate company day observation for day {day}"),
            ));
        }
    }
    if indexed.len() != expected_closed_days.len() && !indexed.is_empty() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "company day observations must cover every closed day or none",
        ));
    }
    Ok(indexed)
}

fn validate_side_domain_clock_state(
    clock: &sxb_market::MarketSessionClockV1,
    side: &LiveMarketSideDomainStateV1,
) -> Result<(), LiveRuntimeError> {
    if let Some(fund) = side.fund_runtime.as_ref() {
        let (tick, day) = (fund.service_tick(), fund.service_day());
        if tick.is_none() || day.is_none() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "fund runtime must carry an initialized service clock",
            ));
        }
        if tick.is_some_and(|value| value < 0) || day.is_some_and(|value| value > clock.day_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "fund service clock is outside the committed market clock",
            ));
        }
        let derived_tick = derived_fund_service_tick(clock)?;
        if day == Some(clock.day_id()) && tick.is_some_and(|value| value > derived_tick) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "fund service tick is ahead of the committed market clock",
            ));
        }
    }
    if let Some(dividend) = side.dividend_runtime.as_ref() {
        let day = dividend.service_day();
        if day.is_none() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend runtime must carry an initialized service day",
            ));
        }
        if day.is_some_and(|value| value > clock.day_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "dividend service day is ahead of the committed market day",
            ));
        }
    }
    Ok(())
}

/// 校验基金与分红服务时钟相对已提交市场时钟的位置。
///
/// 恢复入口和会话推进共用同一规则：服务时钟必须已初始化、不得越过当前市场日，
/// 且同一市场日内的基金服务 tick 不得超过市场时钟派生值。
pub fn validate_live_market_side_domain_clock_state(
    clock: &sxb_market::MarketSessionClockV1,
    side: &LiveMarketSideDomainStateV1,
) -> Result<(), LiveRuntimeError> {
    validate_side_domain_clock_state(clock, side)
}

fn apply_company_day_observation(
    side: &mut LiveMarketSideDomainStateV1,
    observation: &LiveCompanyDayObservationV1,
    market: &LiveMarketStateV1,
) -> Result<LiveMarketAdvanceCompanyDayV1, LiveRuntimeError> {
    if side.company_day.is_none() {
        let catalog = observation.catalog.clone().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "initial company day observation requires catalog snapshot",
            )
        })?;
        side.company_day = Some(CompanyDayDomainV1::new(catalog).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("company day domain initialization failed: {error}"),
            )
        })?);
    }
    let domain = side.company_day.as_mut().ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "company day domain is unavailable",
        )
    })?;
    if let Some(catalog) = observation.catalog.as_ref() {
        if domain.lifecycle().catalog() != catalog {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "company catalog differs from the committed company day catalog",
            ));
        }
    }
    // 季末列表通常为空；只有真实跨季日才构造市场视图并逐公司附加收盘参考价。
    let market_view = market.view();
    let result = domain
        .observe_day_with_mobile_and_quarterly_financials(
            &observation.batch,
            &observation.policy,
            observation.game_day,
            observation.shutdown_baseline.clone(),
            observation.mobile_operating_observations.clone(),
            observation
                .quarterly_financial_observations
                .iter()
                .map(|item| {
                    item.clone().with_reference_price(
                        market_view
                            .display_price(item.instrument_id())
                            .map(|price| price.raw()),
                    )
                })
                .collect(),
        )
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("company day observation failed: {error}"),
            )
        })?;
    if !matches!(
        result.status(),
        CompanyDayMutationStatusV1::Applied | CompanyDayMutationStatusV1::Replayed
    ) {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!(
                "company day observation rejected: {:?}",
                result.reason_code()
            ),
        ));
    }
    let state_hash = result.state_hash().to_owned();
    Ok(LiveMarketAdvanceCompanyDayV1 {
        game_day: observation.game_day,
        status: result.status().persisted_name().to_owned(),
        reason_code: result
            .reason_code()
            .map(|value| value.persisted_name().to_owned()),
        lifecycle_status: result
            .lifecycle_status()
            .map(|value| value.persisted_name().to_owned()),
        lifecycle_reason_code: result
            .lifecycle_reason_code()
            .map(|value| value.persisted_name().to_owned()),
        shutdown_baseline: result.shutdown_baseline().persisted_name().to_owned(),
        state_hash,
    })
}

fn advance_service_clocks(
    side: &mut LiveMarketSideDomainStateV1,
    market: crate::LiveMarketViewV1<'_>,
) -> Result<(), LiveRuntimeError> {
    if let Some(fund) = side.fund_runtime.as_mut() {
        let tick = derived_fund_service_tick(market.clock())?;
        let day = market.day_id();
        fund.advance_to(tick, day).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("fund service clock advance failed: {error}"),
            )
        })?;
    }
    if let Some(dividend) = side.dividend_runtime.as_mut() {
        let day = market.day_id();
        dividend.advance_to(day).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("dividend service clock advance failed: {error}"),
            )
        })?;
    }
    Ok(())
}

pub(crate) fn derived_fund_service_tick(
    clock: &sxb_market::MarketSessionClockV1,
) -> Result<i64, LiveRuntimeError> {
    let ticks_per_day = u64::from(clock.ticks_per_day());
    if ticks_per_day == 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "ticksPerDay must be positive",
        ));
    }
    let effective_local = u64::from(clock.local_tick());
    let scaled_local = effective_local.checked_mul(2).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "fund service phase overflow",
        )
    })?;
    let phase = scaled_local.checked_div(ticks_per_day).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "fund service phase division failed",
        )
    })?;
    let day = clock.day_id();
    let raw = day
        .checked_mul(2)
        .and_then(|base| base.checked_add(phase))
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "fund service tick overflow"))?;
    i64::try_from(raw).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "fund service tick exceeds signed long",
        )
    })
}

fn market_position_document(market: &LiveMarketStateV1) -> LiveMarketAdvancePositionV1 {
    LiveMarketAdvancePositionV1 {
        day_id: market.clock().day_id(),
        local_tick: if market.clock().is_closed() {
            market.clock().ticks_per_day()
        } else {
            market.clock().local_tick()
        },
        ledger_tick: market.ledger_tick(),
        closed: market.clock().is_closed(),
    }
}

fn fund_service_document(
    before: &Option<FundRuntimeOwnerV1>,
    after: &Option<FundRuntimeOwnerV1>,
    clock: &sxb_market::MarketSessionClockV1,
) -> Result<LiveMarketAdvanceFundServiceV1, LiveRuntimeError> {
    let derived = after
        .is_none()
        .then(|| derived_fund_service_tick(clock))
        .transpose()?;
    Ok(LiveMarketAdvanceFundServiceV1 {
        before_tick: before.as_ref().and_then(FundRuntimeOwnerV1::service_tick),
        before_day: before.as_ref().and_then(FundRuntimeOwnerV1::service_day),
        after_tick: after
            .as_ref()
            .and_then(FundRuntimeOwnerV1::service_tick)
            .or(derived),
        after_day: after
            .as_ref()
            .and_then(FundRuntimeOwnerV1::service_day)
            .or_else(|| after.is_none().then_some(clock.day_id())),
    })
}

fn dividend_service_document(
    before: &Option<DividendRuntimeOwnerV1>,
    after: &Option<DividendRuntimeOwnerV1>,
) -> LiveMarketAdvanceDividendServiceV1 {
    LiveMarketAdvanceDividendServiceV1 {
        before_day: before
            .as_ref()
            .and_then(DividendRuntimeOwnerV1::service_day),
        after_day: after.as_ref().and_then(DividendRuntimeOwnerV1::service_day),
    }
}

fn encode_result(document: LiveMarketAdvanceResultV1) -> Result<Vec<u8>, LiveRuntimeError> {
    encode_binary_snapshot(
        BinarySnapshotKind::MarketAdvanceResult,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCanonicalJson,
            format!("market advance result encoding failed: {error}"),
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_corporate::{
        CompanyAggregationKindV1, CompanyDaySnapshotV1, CompanyIdentityV1,
        CompanyLifecycleBlockerV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
        CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
        HistoryMaturity, IndustryDisruptionLedgerSnapshotV1, ObservationQuality, OwnershipReview,
    };
    use sxb_market::{
        DataQuality, InstrumentAvailability, InstrumentStatus, MarketDayOpenLaneObservationV1,
        MarketDayOpenLiquidityPolicyV1, MarketDayOpenObservedLaneV1,
        MarketDayOpenParticipantLiquidityV1, MarketDayOpenParticipantObservationV1,
        MarketDayOpenParticipantOpenV1, MarketDayOpenTickPolicyV1,
    };
    use sxb_types::{Price, Quantity, RateBps, RatePpm};

    fn lifecycle_state(
        company_id: &str,
        sector: &str,
        listed: bool,
        lifecycle: InstrumentLifecycle,
    ) -> Result<CompanyLifecycleStateV1, Box<dyn std::error::Error>> {
        let identity = CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            "player".to_owned(),
            sector.to_owned(),
            None,
            0,
            company_id.to_owned(),
        )?;
        let observation = CompanyMarketObservationV1::new(
            format!("market-{sector}"),
            format!("instance-{sector}"),
            "e".repeat(64),
            Some("player".to_owned()),
            CompanyMarketOwnership::Player,
            CompanyMarketVisibility::Visible,
            sector.to_owned(),
            true,
            RatePpm::from_unit_interval(1_000_000)?,
            100,
            200,
            true,
            true,
            0,
            false,
        )?;
        let market_id = observation.market_id().to_owned();
        Ok(CompanyLifecycleStateV1::new(
            identity,
            MarketExistence::Present,
            ObservationQuality::Valid,
            if listed {
                HistoryMaturity::Mature
            } else {
                HistoryMaturity::PartialHistory
            },
            OwnershipReview::None,
            lifecycle,
            listed,
            1,
            2,
            2,
            0,
            0,
            0,
            0,
            1,
            Some("f".repeat(64)),
            "b".repeat(64),
            "c".repeat(64),
            RatePpm::from_unit_interval(1_000_000)?,
            100,
            200,
            vec![market_id],
            vec![observation],
            Vec::new(),
            if listed {
                Vec::new()
            } else if lifecycle == InstrumentLifecycle::Settled {
                vec![CompanyLifecycleBlockerV1::Settled]
            } else {
                vec![CompanyLifecycleBlockerV1::HistoryNotMature]
            },
            "d".repeat(64),
        )?)
    }

    fn company_day_domain(
        listed_company_id: &str,
        listed_sector: &str,
        unlisted_company_id: &str,
        unlisted_sector: &str,
    ) -> Result<CompanyDayDomainV1, Box<dyn std::error::Error>> {
        let lifecycle = CompanyLifecycleSnapshotV1::new(
            vec![
                lifecycle_state(
                    listed_company_id,
                    listed_sector,
                    true,
                    InstrumentLifecycle::Active,
                )?,
                lifecycle_state(
                    unlisted_company_id,
                    unlisted_sector,
                    false,
                    InstrumentLifecycle::Active,
                )?,
            ],
            Vec::new(),
            Vec::new(),
            -1,
        )?;
        let snapshot =
            CompanyDaySnapshotV1::new(lifecycle, IndustryDisruptionLedgerSnapshotV1::empty()?)?;
        Ok(CompanyDayDomainV1::restore(
            snapshot,
            CompanyCatalogV1::empty(),
        )?)
    }

    fn settled_company_day_domain(
        company_id: &str,
        sector: &str,
    ) -> Result<CompanyDayDomainV1, Box<dyn std::error::Error>> {
        let lifecycle = CompanyLifecycleSnapshotV1::new(
            vec![lifecycle_state(
                company_id,
                sector,
                false,
                InstrumentLifecycle::Settled,
            )?],
            Vec::new(),
            Vec::new(),
            -1,
        )?;
        let snapshot =
            CompanyDaySnapshotV1::new(lifecycle, IndustryDisruptionLedgerSnapshotV1::empty()?)?;
        Ok(CompanyDayDomainV1::restore(
            snapshot,
            CompanyCatalogV1::empty(),
        )?)
    }

    fn raw_lane(
        instrument_id: &str,
        day_id: u64,
    ) -> Result<MarketDayOpenLaneObservationV1, Box<dyn std::error::Error>> {
        let zero_ppm = RatePpm::from_unit_interval(0)?;
        Ok(MarketDayOpenLaneObservationV1::Observed(Box::new(
            MarketDayOpenObservedLaneV1 {
                instrument_id: instrument_id.to_owned(),
                external_reference_price: Price::from_raw(100_000)?,
                shares_outstanding_units: 100_000,
                liquidity_policy: MarketDayOpenLiquidityPolicyV1::new(
                    RatePpm::from_unit_interval(10_000)?,
                    RatePpm::from_unit_interval(20_000)?,
                    1_000,
                )?,
                tick_policy: MarketDayOpenTickPolicyV1::new(
                    1,
                    RatePpm::from_unit_interval(1_000_000)?,
                )?,
                company_evidence_hash: "a".repeat(64),
                valuation_evidence_hash: "b".repeat(64),
                participant: MarketDayOpenParticipantObservationV1 {
                    expected_war_risk_bps: RateBps::from_minor_units(0)?,
                    previous_liquidity_snapshot_hash: "0".repeat(64),
                    open: MarketDayOpenParticipantOpenV1 {
                        input_id: format!("open-{instrument_id}-{day_id}"),
                        config_hash: "1".repeat(64),
                        participant_policy_version: 1,
                        instrument_state_version: 1,
                        participant_state_hash: "d".repeat(64),
                        previous_day_summary_hash: None,
                        retail_activity_delta_ppm: zero_ppm,
                        institution_activity_delta_ppm: zero_ppm,
                        faction_activity_delta_ppm: zero_ppm,
                        retail_participation_ppm: zero_ppm,
                        institution_participation_ppm: zero_ppm,
                        faction_participation_ppm: zero_ppm,
                        external_flow_pressure_bps: RateBps::from_minor_units(0)?,
                        attention_ppm: zero_ppm,
                        liquidity_stress_ppm: zero_ppm,
                        borrow_supply_hint_units: Quantity::from_units(100)?,
                        data_quality: DataQuality::Valid,
                    },
                    liquidity: MarketDayOpenParticipantLiquidityV1 {
                        input_id: format!("liquidity-{instrument_id}-{day_id}"),
                        retail_flow_ppm: zero_ppm,
                        institution_flow_ppm: zero_ppm,
                        faction_flow_ppm: zero_ppm,
                        retail_participation_ppm: zero_ppm,
                        institution_participation_ppm: zero_ppm,
                        faction_participation_ppm: zero_ppm,
                        flow_pressure_bps: RateBps::from_minor_units(0)?,
                    },
                    participant_context: None,
                },
            },
        )))
    }

    #[test]
    fn listed_company_admission_filters_unlisted_candidates_and_opens_tradable_lane(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let boot = crate::live_market_session_tests::bootstrap(2)?;
        let listed_company_id = "company-listed";
        let unlisted_company_id = "company-unlisted";
        let side = LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: Some(company_day_domain(
                listed_company_id,
                "mining",
                unlisted_company_id,
                "industry",
            )?),
        };
        let domain = side.company_day.as_ref().ok_or("company day missing")?;
        let lifecycle = domain.lifecycle();
        let listed_state = lifecycle
            .state_values()
            .find(|state| state.identity().normalized_sector() == "mining")
            .ok_or("listed state missing")?;
        let listed_instrument = crate::economy_company_projection::equity_instrument_id(
            listed_state.identity().company_id(),
        )?;
        let listed_company_actual_id = listed_state.identity().company_id().to_owned();
        let unlisted_state = lifecycle
            .state_values()
            .find(|state| state.identity().normalized_sector() == "industry")
            .ok_or("unlisted state missing")?;
        let unlisted_instrument = crate::economy_company_projection::equity_instrument_id(
            unlisted_state.identity().company_id(),
        )?;
        assert!(listed_state.listed());
        assert!(!unlisted_state.listed());

        let mut closed_market = boot.market_state.clone();
        closed_market.close_day()?;
        let raw = MarketDayOpenObservationV1::new(
            2,
            BTreeMap::from([
                ("equity:aaa".to_owned(), raw_lane("equity:aaa", 2)?),
                (listed_instrument.clone(), raw_lane(&listed_instrument, 2)?),
                (
                    unlisted_instrument.clone(),
                    raw_lane(&unlisted_instrument, 2)?,
                ),
            ]),
        )?;
        let (filtered, admitted) =
            prepare_raw_day_open_for_new_listings(closed_market.clock(), raw, &side)?;
        assert_eq!(admitted, BTreeSet::from([listed_instrument.clone()]));
        assert!(filtered.lanes().contains_key("equity:aaa"));
        assert!(filtered.lanes().contains_key(&listed_instrument));
        assert!(!filtered.lanes().contains_key(&unlisted_instrument));

        let facts = derive_market_day_open_facts_for_clock(
            closed_market.clock(),
            closed_market.price_history(),
            filtered,
            &admitted,
        )?;
        closed_market.open_next_day(facts)?;
        assert_eq!(closed_market.clock().day_id(), 2);
        assert_eq!(closed_market.clock().lanes().markets().len(), 2);

        let mut runtime = boot.runtime;
        runtime.observe_committed_market_quotes(closed_market.view())?;
        assert!(runtime
            .circuit_breaker_states()
            .contains_key(&listed_instrument));
        assert!(runtime
            .stock_borrow_pools()
            .values()
            .any(|pool| pool.instrument_id() == listed_instrument));
        runtime.validate_against_market(closed_market.view())?;

        closed_market.close_day()?;
        let next_raw = MarketDayOpenObservationV1::new(
            3,
            BTreeMap::from([
                ("equity:aaa".to_owned(), raw_lane("equity:aaa", 3)?),
                (listed_instrument.clone(), raw_lane(&listed_instrument, 3)?),
                (
                    unlisted_instrument.clone(),
                    raw_lane(&unlisted_instrument, 3)?,
                ),
            ]),
        )?;
        let (next_filtered, next_admitted) =
            prepare_raw_day_open_for_new_listings(closed_market.clock(), next_raw, &side)?;
        assert!(next_admitted.is_empty());
        assert_eq!(next_filtered.lanes().len(), 2);
        assert!(next_filtered.lanes().contains_key(&listed_instrument));
        assert!(!next_filtered.lanes().contains_key(&unlisted_instrument));

        let settled_side = LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: Some(settled_company_day_domain(
                &listed_company_actual_id,
                "mining",
            )?),
        };
        let settled_raw = MarketDayOpenObservationV1::new(
            3,
            BTreeMap::from([
                ("equity:aaa".to_owned(), raw_lane("equity:aaa", 3)?),
                (listed_instrument.clone(), raw_lane(&listed_instrument, 3)?),
            ]),
        )?;
        let (settled_filtered, settled_admitted) = prepare_raw_day_open_for_new_listings(
            closed_market.clock(),
            settled_raw,
            &settled_side,
        )?;
        assert!(settled_admitted.is_empty());
        assert!(matches!(
            settled_filtered.lanes().get(&listed_instrument),
            Some(MarketDayOpenLaneObservationV1::Frozen(_))
        ));
        let settled_facts = derive_market_day_open_facts_for_clock(
            closed_market.clock(),
            closed_market.price_history(),
            settled_filtered,
            &settled_admitted,
        )?;
        closed_market.open_next_day(settled_facts)?;
        let settled_lane = closed_market
            .clock()
            .lanes()
            .current_market_state(&listed_instrument)
            .ok_or("settled lane missing")?;
        assert_eq!(
            settled_lane.instrument_status(),
            InstrumentStatus::Suspended
        );
        assert_eq!(settled_lane.availability(), InstrumentAvailability::Halted);

        closed_market.close_day()?;
        let relisted_lifecycle = CompanyLifecycleSnapshotV1::new(
            vec![lifecycle_state(
                &listed_company_actual_id,
                "mining",
                true,
                InstrumentLifecycle::Active,
            )?],
            Vec::new(),
            Vec::new(),
            -1,
        )?;
        let relisted_snapshot = CompanyDaySnapshotV1::new(
            relisted_lifecycle,
            IndustryDisruptionLedgerSnapshotV1::empty()?,
        )?;
        let relisted_side = LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: Some(CompanyDayDomainV1::restore(
                relisted_snapshot,
                CompanyCatalogV1::empty(),
            )?),
        };
        let relisted_raw = MarketDayOpenObservationV1::new(
            4,
            BTreeMap::from([
                ("equity:aaa".to_owned(), raw_lane("equity:aaa", 4)?),
                (listed_instrument.clone(), raw_lane(&listed_instrument, 4)?),
            ]),
        )?;
        let (relisted_filtered, relisted_admitted) = prepare_raw_day_open_for_new_listings(
            closed_market.clock(),
            relisted_raw,
            &relisted_side,
        )?;
        assert!(relisted_admitted.is_empty());
        assert!(matches!(
            relisted_filtered.lanes().get(&listed_instrument),
            Some(MarketDayOpenLaneObservationV1::Observed(_))
        ));
        let relisted_facts = derive_market_day_open_facts_for_clock(
            closed_market.clock(),
            closed_market.price_history(),
            relisted_filtered,
            &relisted_admitted,
        )?;
        closed_market.open_next_day(relisted_facts)?;
        let reopened_lane = closed_market
            .clock()
            .lanes()
            .current_market_state(&listed_instrument)
            .ok_or("relisted lane missing")?;
        assert_eq!(reopened_lane.instrument_status(), InstrumentStatus::Active);
        assert_eq!(
            reopened_lane.availability(),
            InstrumentAvailability::Tradable
        );
        Ok(())
    }
}
