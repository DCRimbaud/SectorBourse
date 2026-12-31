//! 文件：rust/crates/sxb-application/src/live_market_price_path.rs
//! 模块：sxb-application::live_market_price_path
//!
//! 职责：把一日内部价格路径核接入已提交市场所有者，保存版本化路径参数、执行策略、
//! 每标的当日计划与可恢复日状态，并在外部 tick 边界同步真实报价、冲击与自动切片约束。
//! 边界：只处理 Rust 领域值与规范编解码，不访问游戏 API、不推进公司经营或宏观模拟，
//! 也不为旧快照补造盘中路径。
//! 失败语义：参数、计划、状态、哈希、身份、外部 tick 映射或价差恢复任一失败都拒绝转换，
//! 不发布部分路径状态。
//! 线程与生命周期：值由 `LiveMarketStateV1` 独占，全部转换在调用方候选状态上完成。
//! 最近修改：2026-12-26。

use crate::{ApplicationError, ApplicationErrorCode, LiveRuntimeError, LiveRuntimeErrorCode};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_market::{
    advance_step, apply_fill_on_path, finish_day, preview_fill_on_path, DailyPricePathPlanInputV1,
    DailyPricePathPlanV1, FillImpactTransitionPolicyV1, ImpactState, MarketSessionClockV1,
    PricePathDayStateInputV1, PricePathDayStateV1, PricePathFillProjectionV1,
    PricePathParametersV1, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_math::mul_div_ceiling;
use sxb_types::{
    OrderSide, Price, Quantity, RateBps, RatePpm, MAX_PRICE_RAW, RATE_BPS_RATIO_DENOMINATOR,
};

const LIVE_PRICE_PATH_DOCUMENT_VERSION: u32 = 1;
const LIVE_PRICE_PATH_STATE_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_PRICE_PATH_STATE_V1";
const LIVE_PRICE_PATH_POLICY_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_PRICE_PATH_POLICY_V1";
const EXECUTION_POLICY_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_PRICE_PATH_EXECUTION_POLICY_V1";
const EXECUTION_POLICY_VERSION: &str = "price-path-auto-slice-v2";
const CANDIDATE_SLICE_PARTICIPATION_BPS: i64 = 1_000;
const CANDIDATE_MAX_SLIPPAGE_BPS: i64 = 75;
const PATH_HALF_SPREAD_DENOMINATOR: i128 = (RATE_BPS_RATIO_DENOMINATOR as i128) * 2;
const MAX_PATH_RATE_BPS_MINOR_UNITS: i64 = 100_000_000;

fn failure(code: LiveRuntimeErrorCode, message: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, message)
}

fn codec_error(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}

fn path_failure(error: sxb_market::PricePathErrorV1) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

fn canonical_failure(error: sxb_canonical::CanonicalError) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

/// 智能切片开平仓的版本化执行策略。
///
/// `sliceParticipationBps` 限制单次切片相对开日期初基础活动量的比例，
/// `maxSlippageBps` 限制预计成交价相对当前执行侧盘口的额外偏离。策略字段参与规范哈希并随
/// 市场状态持久化，恢复后不会重新解释为新的默认值。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LivePricePathExecutionPolicyV1 {
    policy_version: String,
    slice_participation_bps: RateBps,
    max_slippage_bps: RateBps,
    policy_hash: String,
}

impl LivePricePathExecutionPolicyV1 {
    /// 创建当前候选执行策略。
    pub fn candidate_v1() -> Result<Self, LiveRuntimeError> {
        Self::create(
            EXECUTION_POLICY_VERSION.to_owned(),
            RateBps::from_bps(CANDIDATE_SLICE_PARTICIPATION_BPS).map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?,
            RateBps::from_bps(CANDIDATE_MAX_SLIPPAGE_BPS).map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?,
        )
    }

    /// 创建并计算规范策略哈希。
    pub fn create(
        policy_version: String,
        slice_participation_bps: RateBps,
        max_slippage_bps: RateBps,
    ) -> Result<Self, LiveRuntimeError> {
        if policy_version.is_empty()
            || policy_version.len() > 96
            || !policy_version
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-'))
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path execution policy version is invalid",
            ));
        }
        if slice_participation_bps.minor_units() < 0
            || max_slippage_bps.minor_units() < 0
            || slice_participation_bps.minor_units() > RATE_BPS_RATIO_DENOMINATOR
            || max_slippage_bps.minor_units() > RATE_BPS_RATIO_DENOMINATOR
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path execution policy rates must lie in [0, 10000 bps]",
            ));
        }
        let mut policy = Self {
            policy_version,
            slice_participation_bps,
            max_slippage_bps,
            policy_hash: String::new(),
        };
        policy.policy_hash = policy.compute_hash()?;
        Ok(policy)
    }

    /// 从声明哈希恢复策略并拒绝字段篡改。
    pub fn restore(
        policy_version: String,
        slice_participation_bps: RateBps,
        max_slippage_bps: RateBps,
        declared_policy_hash: String,
    ) -> Result<Self, ApplicationError> {
        if declared_policy_hash.len() != 64
            || !declared_policy_hash
                .bytes()
                .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            return Err(codec_error("price path execution policy hash is invalid"));
        }
        let policy = Self::create(policy_version, slice_participation_bps, max_slippage_bps)
            .map_err(|error| codec_error(error.to_string()))?;
        if policy.policy_hash != declared_policy_hash {
            return Err(codec_error(
                "price path execution policy hash does not re-derive",
            ));
        }
        Ok(policy)
    }

    /// 返回策略版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回单次切片参与率上限。
    #[must_use]
    pub const fn slice_participation_bps(&self) -> RateBps {
        self.slice_participation_bps
    }

    /// 返回显式滑点预算。
    #[must_use]
    pub const fn max_slippage_bps(&self) -> RateBps {
        self.max_slippage_bps
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回方向对应的最差可接受成交价。
    pub fn worst_fill_price(
        &self,
        baseline_side_price: Price,
        side: OrderSide,
    ) -> Result<Price, LiveRuntimeError> {
        let delta = mul_div_ceiling(
            baseline_side_price.raw(),
            self.max_slippage_bps.minor_units(),
            RATE_BPS_RATIO_DENOMINATOR,
        )
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                format!("price path slippage budget failed: {error}"),
            )
        })?;
        let raw = match side {
            OrderSide::Buy => baseline_side_price
                .raw()
                .checked_add(delta)
                .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "worst buy price overflow"))?
                .min(MAX_PRICE_RAW),
            OrderSide::Sell => baseline_side_price
                .raw()
                .checked_sub(delta)
                .ok_or_else(|| {
                    failure(LiveRuntimeErrorCode::Overflow, "worst sell price overflow")
                })?
                .max(1),
        };
        Price::from_raw(raw)
            .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
    }

    fn compute_hash(&self) -> Result<String, LiveRuntimeError> {
        let mut writer =
            CanonicalWriter::new(EXECUTION_POLICY_HASH_DOMAIN).map_err(canonical_failure)?;
        writer
            .unsigned_int("version", LIVE_PRICE_PATH_DOCUMENT_VERSION)
            .map_err(canonical_failure)?;
        writer.text("policyVersion").map_err(canonical_failure)?;
        writer
            .text(&self.policy_version)
            .map_err(canonical_failure)?;
        writer
            .signed_long(
                "sliceParticipationBps",
                self.slice_participation_bps.minor_units(),
            )
            .map_err(canonical_failure)?;
        writer
            .signed_long("maxSlippageBps", self.max_slippage_bps.minor_units())
            .map_err(canonical_failure)?;
        Ok(writer.finish_hex())
    }
}

/// 单标的的当日路径计划与可恢复日状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveInstrumentPricePathV1 {
    plan: DailyPricePathPlanV1,
    state: PricePathDayStateV1,
}

impl LiveInstrumentPricePathV1 {
    /// 返回当日计划。
    #[must_use]
    pub const fn plan(&self) -> &DailyPricePathPlanV1 {
        &self.plan
    }

    /// 返回当前日状态。
    #[must_use]
    pub const fn state(&self) -> &PricePathDayStateV1 {
        &self.state
    }
}

/// 随市场所有者提交的完整价格路径状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveMarketPricePathStateV1 {
    parameters: PricePathParametersV1,
    execution_policy: LivePricePathExecutionPolicyV1,
    instruments: BTreeMap<String, LiveInstrumentPricePathV1>,
    state_hash: String,
}

impl LiveMarketPricePathStateV1 {
    /// 在当前外部市场日的开盘点为全部 lane 创建路径计划与初始状态。
    ///
    /// 已有路径策略时沿用同一参数与执行策略；旧快照首次迁移时使用当前候选参数。路径 Plan
    /// 的有效价差会反向匹配 lane 的开盘双边报价，因此接入路径不会凭空改变已有开盘价差。
    pub(crate) fn start_for_open_day(
        clock: &MarketSessionClockV1,
        prior: Option<&Self>,
    ) -> Result<Self, LiveRuntimeError> {
        if clock.is_closed() || clock.local_tick() != 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path can only start at an open market day tick zero",
            ));
        }
        let parameters = match prior {
            Some(value) => value.parameters.clone(),
            None => PricePathParametersV1::calibration_candidate_v1().map_err(path_failure)?,
        };
        let execution_policy = match prior {
            Some(value) => value.execution_policy.clone(),
            None => LivePricePathExecutionPolicyV1::candidate_v1()?,
        };
        let mut instruments = BTreeMap::new();
        for (instrument_id, lane) in clock.lanes().markets() {
            let entry = LiveInstrumentPricePathV1::start(lane, parameters.clone())?;
            if entry.state.last() != lane.snapshot().clean_mark()
                || entry.state.bid() != lane.snapshot().bid()
                || entry.state.ask() != lane.snapshot().ask()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("path start quote differs from committed lane {instrument_id}"),
                ));
            }
            instruments.insert(instrument_id.clone(), entry);
        }
        let mut state = Self {
            parameters,
            execution_policy,
            instruments,
            state_hash: String::new(),
        };
        state.state_hash = state.compute_state_hash()?;
        Ok(state)
    }

    /// 把当前价格路径的报价字段同步到候选市场时钟中的同 tick 干净标记。
    ///
    /// <p>只更新每个标的的 `cleanMark/bid/ask/last` 与高低区间并重算路径哈希；内部步号、
    /// 成交量和冲击状态保持不变。这样外部报价刷新不会伪造一次路径推进，也不会把旧报价
    /// 在后续时钟重建时写回 lane。
    pub(crate) fn synchronize_quotes_to_clock(
        &self,
        clock: &MarketSessionClockV1,
    ) -> Result<Self, LiveRuntimeError> {
        if self.instruments.is_empty()
            || clock.lanes().markets().len() != self.instruments.len()
            || clock.lanes().markets().keys().ne(self.instruments.keys())
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path instruments differ from candidate market clock while refreshing quotes",
            ));
        }
        let mut instruments = BTreeMap::new();
        for (instrument_id, entry) in &self.instruments {
            let lane = clock
                .lanes()
                .current_market_state(instrument_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!(
                            "candidate market clock is missing lane {instrument_id} during quote refresh"
                        ),
                    )
                })?;
            let state = entry
                .state
                .with_external_clean_mark(&entry.plan, lane.snapshot().clean_mark())
                .map_err(path_failure)?;
            instruments.insert(
                instrument_id.clone(),
                LiveInstrumentPricePathV1 {
                    plan: entry.plan.clone(),
                    state,
                },
            );
        }
        let mut synchronized = Self {
            parameters: self.parameters.clone(),
            execution_policy: self.execution_policy.clone(),
            instruments,
            state_hash: String::new(),
        };
        synchronized.state_hash = synchronized.compute_state_hash()?;
        Ok(synchronized)
    }

    /// 从已校验文档恢复路径状态。
    pub(crate) fn restore(
        parameters: PricePathParametersV1,
        execution_policy: LivePricePathExecutionPolicyV1,
        instruments: BTreeMap<String, LiveInstrumentPricePathV1>,
        declared_state_hash: String,
    ) -> Result<Self, ApplicationError> {
        if declared_state_hash.len() != 64
            || !declared_state_hash
                .bytes()
                .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            return Err(codec_error("price path state hash is invalid"));
        }
        let mut state = Self {
            parameters,
            execution_policy,
            instruments,
            state_hash: declared_state_hash,
        };
        let computed = state
            .compute_state_hash()
            .map_err(|error| codec_error(error.to_string()))?;
        if computed != state.state_hash {
            return Err(codec_error("price path state hash does not re-derive"));
        }
        state
            .refresh_hash()
            .map_err(|error| codec_error(error.to_string()))?;
        Ok(state)
    }

    /// 返回版本化路径参数。
    #[must_use]
    pub const fn parameters(&self) -> &PricePathParametersV1 {
        &self.parameters
    }

    /// 返回版本化执行策略。
    #[must_use]
    pub const fn execution_policy(&self) -> &LivePricePathExecutionPolicyV1 {
        &self.execution_policy
    }

    /// 返回按标的字典序排列的路径条目。
    #[must_use]
    pub const fn instruments(&self) -> &BTreeMap<String, LiveInstrumentPricePathV1> {
        &self.instruments
    }

    /// 返回指定标的的路径条目。
    #[must_use]
    pub fn instrument(&self, instrument_id: &str) -> Option<&LiveInstrumentPricePathV1> {
        self.instruments.get(instrument_id)
    }

    /// 返回规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 验证参数、每个日计划/日状态、外部 tick 映射与已提交 lane 报价闭合。
    pub(crate) fn validate_against_clock(
        &self,
        clock: &MarketSessionClockV1,
    ) -> Result<(), LiveRuntimeError> {
        self.parameters
            .recompute_hash()
            .map_err(path_failure)
            .and_then(|hash| {
                if hash == self.parameters.policy_hash() {
                    Ok(())
                } else {
                    Err(failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "price path parameter hash does not re-derive",
                    ))
                }
            })?;
        self.execution_policy.compute_hash().and_then(|hash| {
            if hash == self.execution_policy.policy_hash() {
                Ok(())
            } else {
                Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "price path execution policy hash does not re-derive",
                ))
            }
        })?;
        if self.instruments.len() != clock.lanes().markets().len()
            || self.instruments.keys().ne(clock.lanes().markets().keys())
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path instrument set differs from committed market lanes",
            ));
        }
        if self.compute_state_hash()? != self.state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "price path state hash does not re-derive",
            ));
        }
        for (instrument_id, entry) in &self.instruments {
            let lane = clock
                .lanes()
                .current_market_state(instrument_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("price path lane {instrument_id} is absent from the clock"),
                    )
                })?;
            if entry.plan.parameters() != &self.parameters
                || entry.plan.instrument_id() != instrument_id
                || entry.plan.generation_id() != lane.snapshot().generation_id()
                || entry.plan.day_id() != clock.day_id()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("price path plan identity differs for lane {instrument_id}"),
                ));
            }
            entry.state.validate(&entry.plan).map_err(path_failure)?;
            let price_steps_per_day = entry.plan.parameters().price_steps_per_day();
            let expected_step = if clock.is_closed() {
                price_steps_per_day
            } else {
                target_step_for_external_tick(
                    price_steps_per_day,
                    clock.ticks_per_day(),
                    clock.local_tick(),
                )?
            };
            if entry.state.step_index() != expected_step {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!(
                        "price path step {} differs from expected {} for lane {instrument_id}",
                        entry.state.step_index(),
                        expected_step
                    ),
                ));
            }
            let snapshot = lane.snapshot();
            if snapshot.day_id() != entry.state.day_id()
                || snapshot.generation_id() != entry.state.generation_id()
                || snapshot.tick() != u64::from(clock.local_tick())
                || snapshot.clean_mark() != entry.state.last()
                || snapshot.bid() != entry.state.bid()
                || snapshot.ask() != entry.state.ask()
                || snapshot.impact_state_hash() != entry.state.impact_state().impact_state_hash()
                || snapshot.impact_state_version() != entry.state.impact_state().state_version()
                || lane.day_state().last_committed_fill_seq()
                    != entry.state.impact_state().last_fill_seq()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!(
                        "price path quote or impact differs from committed lane {instrument_id}"
                    ),
                ));
            }
        }
        Ok(())
    }

    /// 仅推进一个内部执行步，保留每个标的一致步号。
    ///
    /// 返回 `false` 表示已到达最后可交易日步 `priceStepsPerDay - 1`，随后只允许由
    /// `finish_current_day` 完成收盘步。调用方每个执行步只为活动订单、触发条件和风险
    /// 账户运行运行时检查，不把经营或宏观系统按细步重算。
    pub(crate) fn advance_one_execution_step(&mut self) -> Result<bool, LiveRuntimeError> {
        let current = self.common_step_index()?;
        let last_executable = self
            .parameters
            .price_steps_per_day()
            .checked_sub(1)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "price path day has no executable step",
                )
            })?;
        if current >= last_executable {
            return Ok(false);
        }
        for entry in self.instruments.values_mut() {
            advance_step(&entry.plan, &mut entry.state).map_err(path_failure)?;
        }
        self.refresh_hash()?;
        Ok(true)
    }

    /// 返回全部标的共同的当前内部步号。
    pub(crate) fn common_step_index(&self) -> Result<u32, LiveRuntimeError> {
        let mut common = None;
        for (instrument_id, entry) in &self.instruments {
            let step = entry.state.step_index();
            if let Some(expected) = common {
                if step != expected {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("price path step diverged for lane {instrument_id}"),
                    ));
                }
            } else {
                common = Some(step);
            }
        }
        common.ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path contains no instruments",
            )
        })
    }

    /// 计算外部 `ticksPerDay` 刻度对应的路径步，并要求全部标的参数一致。
    pub(crate) fn external_tick_target(
        &self,
        ticks_per_day: u32,
        local_tick: u32,
    ) -> Result<u32, LiveRuntimeError> {
        let mut expected = None;
        for entry in self.instruments.values() {
            let target = target_step_for_external_tick(
                entry.plan.parameters().price_steps_per_day(),
                ticks_per_day,
                local_tick,
            )?;
            if expected.is_some_and(|value| value != target) {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "price path instruments disagree on external tick mapping",
                ));
            }
            expected = Some(target);
        }
        expected.ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path contains no instruments",
            )
        })
    }

    /// 把全部标的运行到当日最后一步，并验证每个日终聚合。
    pub(crate) fn finish_current_day(&mut self) -> Result<(), LiveRuntimeError> {
        for entry in self.instruments.values_mut() {
            let final_step = entry.plan.parameters().price_steps_per_day();
            while entry.state.step_index() < final_step {
                advance_step(&entry.plan, &mut entry.state).map_err(path_failure)?;
            }
            finish_day(&entry.plan, &entry.state).map_err(path_failure)?;
        }
        self.refresh_hash()
    }

    /// 只读计算一笔成交在当前路径上的完整投影。
    pub fn preview_fill(
        &self,
        instrument_id: &str,
        side: OrderSide,
        quantity: Quantity,
        impact_policy: &FillImpactTransitionPolicyV1,
    ) -> Result<PricePathFillProjectionV1, LiveRuntimeError> {
        let entry = self.instruments.get(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                format!("price path instrument {instrument_id} is missing"),
            )
        })?;
        preview_fill_on_path(&entry.plan, &entry.state, side, quantity, impact_policy)
            .map_err(path_failure)
    }

    /// 提交一笔路径成交并返回与只读预览完全一致的投影。
    pub(crate) fn apply_fill(
        &mut self,
        instrument_id: &str,
        side: OrderSide,
        quantity: Quantity,
        impact_policy: &FillImpactTransitionPolicyV1,
    ) -> Result<PricePathFillProjectionV1, LiveRuntimeError> {
        let entry = self.instruments.get_mut(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                format!("price path instrument {instrument_id} is missing"),
            )
        })?;
        let projection =
            apply_fill_on_path(&entry.plan, &mut entry.state, side, quantity, impact_policy)
                .map_err(path_failure)?;
        self.refresh_hash()?;
        Ok(projection)
    }

    /// 在参与率、当日可用流动性、lot 与显式滑点预算内求最大可执行切片。
    ///
    /// 先按基础活动量比例与 tick/日剩余量确定上限，再按 lot 数量二分求最大满足最差成交价的
    /// 切片。自动单每个市场日只在开日执行步成交一次，其余内部步让市场参与者消化冲击；当日
    /// 未满足滑点或容量时返回零，调用方保留活动订单等待下一市场日重新评估。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn auto_batch_quantity(
        &self,
        instrument_id: &str,
        side: OrderSide,
        requested_units: i64,
        float_tick_units: i64,
        float_day_units: i64,
        lot_size_units: i64,
        limit_price: Option<Price>,
        impact_policy: &FillImpactTransitionPolicyV1,
    ) -> Result<i64, LiveRuntimeError> {
        if requested_units <= 0
            || float_tick_units <= 0
            || float_day_units <= 0
            || lot_size_units <= 0
        {
            return Ok(0);
        }
        let entry = self.instruments.get(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                format!("price path instrument {instrument_id} is missing"),
            )
        })?;
        // 自动分批仅在开日第 0 个内部步评估一次；后续内部步必须留给市场参与者消化冲击，
        // 否则同一订单会在一天内反复成交，重新形成单日“擎天柱”价格路径。
        if entry.state.step_index() != 0 {
            return Ok(0);
        }
        let base_volume = i128::from(entry.plan.base_volume_at_open().units());
        let participation = i128::from(
            self.execution_policy
                .slice_participation_bps()
                .minor_units(),
        );
        let participation_cap = base_volume
            .checked_mul(participation)
            .and_then(|value| value.checked_div(i128::from(RATE_BPS_RATIO_DENOMINATOR)))
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "price path slice participation cap overflow",
                )
            })?;
        let participation_cap = i64::try_from(participation_cap.max(0)).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "price path slice participation cap exceeds i64",
            )
        })?;
        let cap = requested_units
            .min(float_tick_units)
            .min(float_day_units)
            .min(participation_cap);
        let cap_lots = cap.checked_div(lot_size_units).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path slice lot size is invalid",
            )
        })?;
        if cap_lots <= 0 {
            return Ok(0);
        }
        let baseline_side = match side {
            OrderSide::Buy => entry.state.ask(),
            OrderSide::Sell => entry.state.bid(),
        };
        let worst = self
            .execution_policy
            .worst_fill_price(baseline_side, side)?;
        let within_budget = |lots: i64| -> Result<bool, LiveRuntimeError> {
            let units = lots.checked_mul(lot_size_units).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "price path slice quantity overflow",
                )
            })?;
            let quantity = Quantity::from_units(units).map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
            let projection =
                preview_fill_on_path(&entry.plan, &entry.state, side, quantity, impact_policy)
                    .map_err(path_failure)?;
            let budget_ok = match side {
                OrderSide::Buy => projection.fill_price() <= worst,
                OrderSide::Sell => projection.fill_price() >= worst,
            };
            let limit_ok = match (limit_price, side) {
                (Some(limit), OrderSide::Buy) => projection.fill_price() <= limit,
                (Some(limit), OrderSide::Sell) => projection.fill_price() >= limit,
                (None, _) => true,
            };
            Ok(budget_ok && limit_ok)
        };
        if within_budget(cap_lots)? {
            return Ok(cap);
        }
        let mut low = 1_i64;
        let mut high = cap_lots.saturating_sub(1);
        let mut best = 0_i64;
        while low <= high {
            let half = high
                .checked_sub(low)
                .and_then(|span| span.checked_div(2))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "price path slice search midpoint overflow",
                    )
                })?;
            let middle = low.checked_add(half).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "price path slice search midpoint overflow",
                )
            })?;
            if within_budget(middle)? {
                best = middle;
                low = middle.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "price path slice search overflow",
                    )
                })?;
            } else {
                high = middle.checked_sub(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "price path slice search underflow",
                    )
                })?;
            }
        }
        best.checked_mul(lot_size_units).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "price path slice quantity overflow",
            )
        })
    }

    fn refresh_hash(&mut self) -> Result<(), LiveRuntimeError> {
        self.state_hash = self.compute_state_hash()?;
        Ok(())
    }

    fn compute_state_hash(&self) -> Result<String, LiveRuntimeError> {
        let mut writer =
            CanonicalWriter::new(LIVE_PRICE_PATH_STATE_HASH_DOMAIN).map_err(canonical_failure)?;
        writer
            .unsigned_int("version", LIVE_PRICE_PATH_DOCUMENT_VERSION)
            .map_err(canonical_failure)?;
        writer
            .hash_reference("parameters", self.parameters.policy_hash())
            .map_err(canonical_failure)?;
        writer
            .hash_reference("executionPolicy", self.execution_policy.policy_hash())
            .map_err(canonical_failure)?;
        let count = u32::try_from(self.instruments.len()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "price path instrument count exceeds u32",
            )
        })?;
        writer
            .unsigned_int("instrumentCount", count)
            .map_err(canonical_failure)?;
        for (instrument_id, entry) in &self.instruments {
            writer
                .text("instrumentId")
                .and_then(|()| writer.text(instrument_id))
                .and_then(|()| writer.hash_reference("planHash", entry.plan.plan_hash()))
                .and_then(|()| writer.hash_reference("stateHash", entry.state.state_hash()))
                .map_err(canonical_failure)?;
        }
        Ok(writer.finish_hex())
    }

    pub(crate) fn policy_hash(&self) -> Result<String, LiveRuntimeError> {
        let mut writer =
            CanonicalWriter::new(LIVE_PRICE_PATH_POLICY_HASH_DOMAIN).map_err(canonical_failure)?;
        writer
            .unsigned_int("version", LIVE_PRICE_PATH_DOCUMENT_VERSION)
            .map_err(canonical_failure)?;
        writer
            .hash_reference("parameters", self.parameters.policy_hash())
            .and_then(|()| {
                writer.hash_reference("executionPolicy", self.execution_policy.policy_hash())
            })
            .map_err(canonical_failure)?;
        Ok(writer.finish_hex())
    }
}

impl LiveInstrumentPricePathV1 {
    fn start(
        lane: &sxb_market::FillStagedCommitMarketStateV1,
        parameters: PricePathParametersV1,
    ) -> Result<Self, LiveRuntimeError> {
        let snapshot = lane.snapshot();
        let path_spread =
            derive_path_spread(snapshot.clean_mark(), snapshot.bid(), snapshot.ask())?;
        let input = DailyPricePathPlanInputV1 {
            instrument_id: snapshot.instrument_id().to_owned(),
            generation_id: snapshot.generation_id().to_owned(),
            day_id: snapshot.day_id(),
            intraday_anchor: snapshot.clean_mark(),
            opening_reference_price: snapshot.clean_mark(),
            spread_bps: path_spread,
            effective_spread_bps: path_spread,
            base_volume_at_open: snapshot.base_volume_at_open(),
        };
        let plan = DailyPricePathPlanV1::new(input, parameters).map_err(path_failure)?;
        let state = PricePathDayStateV1::start_day(&plan, lane.impact_state().clone())
            .map_err(path_failure)?;
        Ok(Self { plan, state })
    }
}

/// 外部 `ticksPerDay` 仍是唯一经营、账本与股息时钟；内部价格步只按比例映射到外部 tick
/// 边界，不把公司经营、宏观、股息或全游戏模拟乘以内部步数。
fn target_step_for_external_tick(
    price_steps_per_day: u32,
    ticks_per_day: u32,
    local_tick: u32,
) -> Result<u32, LiveRuntimeError> {
    if price_steps_per_day == 0 || ticks_per_day == 0 || local_tick >= ticks_per_day {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "price path tick mapping input is outside the open market day",
        ));
    }
    let numerator = u128::from(local_tick)
        .checked_mul(u128::from(price_steps_per_day))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "price path tick mapping overflow",
            )
        })?;
    let mapped = numerator
        .checked_div(u128::from(ticks_per_day))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "price path tick mapping division overflow",
            )
        })?;
    let capped = mapped.min(u128::from(price_steps_per_day.saturating_sub(1)));
    u32::try_from(capped).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "price path mapped step exceeds u32",
        )
    })
}

fn derive_path_spread(clean: Price, bid: Price, ask: Price) -> Result<RateBps, LiveRuntimeError> {
    if bid > clean || clean > ask {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "lane quote is not ordered when deriving path spread",
        ));
    }
    let high_half = ask.raw().saturating_sub(clean.raw()).max(0);
    let low_half = clean.raw().saturating_sub(bid.raw()).max(0);
    let desired_half = high_half.max(low_half);
    if desired_half == 0 {
        return RateBps::from_minor_units(0)
            .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()));
    }
    let denominator = PATH_HALF_SPREAD_DENOMINATOR;
    let half_denominator = denominator / 2;
    let lower_numerator = i128::from(desired_half)
        .checked_mul(denominator)
        .and_then(|value| value.checked_sub(half_denominator))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "path spread derivation overflow",
            )
        })?;
    let clean_raw = i128::from(clean.raw());
    let approximate = if lower_numerator <= 0 {
        1
    } else {
        lower_numerator
            .checked_add(clean_raw.checked_sub(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "path spread rounding overflow",
                )
            })?)
            .and_then(|value| value.checked_div(clean_raw))
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "path spread division overflow",
                )
            })?
    };
    let center = i64::try_from(approximate.clamp(1, i128::from(MAX_PATH_RATE_BPS_MINOR_UNITS)))
        .map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "path spread exceeds signed long",
            )
        })?;
    for delta in -4_i64..=4 {
        let candidate = center.saturating_add(delta);
        if !(1..=MAX_PATH_RATE_BPS_MINOR_UNITS).contains(&candidate) {
            continue;
        }
        if quote_for_rate(clean, candidate)? == (bid, ask) {
            return RateBps::from_minor_units(candidate).map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            });
        }
    }
    let mut low = 1_i64;
    let mut high = MAX_PATH_RATE_BPS_MINOR_UNITS;
    while low <= high {
        let half = high
            .checked_sub(low)
            .and_then(|span| span.checked_div(2))
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "path spread search midpoint overflow",
                )
            })?;
        let middle = low.checked_add(half).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "path spread search midpoint overflow",
            )
        })?;
        let quote = quote_for_rate(clean, middle)?;
        if quote == (bid, ask) {
            return RateBps::from_minor_units(middle).map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            });
        }
        if quote.0 > bid || quote.1 < ask {
            low = middle.checked_add(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "path spread search overflow",
                )
            })?;
        } else {
            high = middle.checked_sub(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "path spread search underflow",
                )
            })?;
        }
    }
    Err(failure(
        LiveRuntimeErrorCode::InvalidMarketState,
        "cannot represent committed lane spread in the price path rate domain",
    ))
}

fn quote_for_rate(clean: Price, rate_minor_units: i64) -> Result<(Price, Price), LiveRuntimeError> {
    let numerator = i128::from(clean.raw())
        .checked_mul(i128::from(rate_minor_units))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "path quote half-spread numerator overflow",
            )
        })?;
    let half = numerator
        .checked_add(PATH_HALF_SPREAD_DENOMINATOR / 2)
        .and_then(|value| value.checked_div(PATH_HALF_SPREAD_DENOMINATOR))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "path quote half-spread division overflow",
            )
        })?
        .max(1);
    let bid = i128::from(clean.raw())
        .checked_sub(half)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "path quote bid overflow"))?
        .max(1);
    let ask = i128::from(clean.raw())
        .checked_add(half)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "path quote ask overflow"))?
        .min(i128::from(MAX_PRICE_RAW));
    let bid = i64::try_from(bid)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "path quote bid exceeds i64"))?;
    let ask = i64::try_from(ask)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "path quote ask exceeds i64"))?;
    Ok((
        Price::from_raw(bid).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?,
        Price::from_raw(ask).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?,
    ))
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct LivePricePathDocument {
    codec_version: u32,
    parameters: PricePathParametersDocument,
    execution_policy: ExecutionPolicyDocument,
    instruments: Vec<PricePathInstrumentDocument>,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PricePathParametersDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    model_version: String,
    price_steps_per_day: u32,
    drift_per_step_ppm: i64,
    volatility_per_step_ppm: i64,
    jump_probability_per_step_ppm: i64,
    jump_min_ppm: i64,
    jump_max_ppm: i64,
    anchor_reversion_per_step_ppm: i64,
    pressure_decay_per_step_ppm: i64,
    permanent_impact_decay_per_step_ppm: i64,
    impact_pass_through_per_step_ppm: i64,
    permanent_impact_per_turnover_bps: i64,
    policy_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ExecutionPolicyDocument {
    policy_version: String,
    slice_participation_bps: i64,
    max_slippage_bps: i64,
    policy_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PricePathInstrumentDocument {
    instrument_id: String,
    plan: PricePathPlanDocument,
    state: PricePathDayStateDocument,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PricePathPlanDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    intraday_anchor_raw: i64,
    opening_reference_price_raw: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    base_volume_at_open_units: i64,
    parameter_hash: String,
    seed: u64,
    plan_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PricePathDayStateDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    plan_hash: String,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    step_index: u32,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    open_raw: i64,
    high_raw: i64,
    low_raw: i64,
    last_raw: i64,
    volume_units: i64,
    fill_count: u64,
    impact_state: PricePathImpactStateDocument,
    state_version: u64,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PricePathImpactStateDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
    impact_state_hash: String,
}

impl LiveMarketPricePathStateV1 {
    pub(crate) fn encode_canonical(&self) -> Result<String, ApplicationError> {
        let document = LivePricePathDocument {
            codec_version: LIVE_PRICE_PATH_DOCUMENT_VERSION,
            parameters: PricePathParametersDocument::from(&self.parameters),
            execution_policy: ExecutionPolicyDocument::from(&self.execution_policy),
            instruments: self
                .instruments
                .iter()
                .map(|(instrument_id, entry)| PricePathInstrumentDocument {
                    instrument_id: instrument_id.clone(),
                    plan: PricePathPlanDocument::from(&entry.plan),
                    state: PricePathDayStateDocument::from(&entry.state),
                })
                .collect(),
            state_hash: self.state_hash.clone(),
        };
        serde_json::to_string(&document)
            .map_err(|error| codec_error(format!("price path encoding failed: {error}")))
    }

    pub(crate) fn decode_canonical(source: &str) -> Result<Self, ApplicationError> {
        let document: LivePricePathDocument = serde_json::from_str(source)
            .map_err(|error| codec_error(format!("price path decoding failed: {error}")))?;
        let state = Self::decode_document(document)?;
        if state.encode_canonical()? != source {
            return Err(codec_error("price path JSON is not canonical"));
        }
        Ok(state)
    }

    fn decode_document(document: LivePricePathDocument) -> Result<Self, ApplicationError> {
        if document.codec_version != LIVE_PRICE_PATH_DOCUMENT_VERSION {
            return Err(codec_error("price path codec version is unsupported"));
        }
        let parameters = document.parameters.into_domain()?;
        let execution_policy = document.execution_policy.into_domain()?;
        let mut instruments = BTreeMap::new();
        for entry in document.instruments {
            if entry.instrument_id != entry.plan.instrument_id
                || entry.instrument_id != entry.state.instrument_id
                || entry.plan.day_id != entry.state.day_id
                || entry.plan.generation_id != entry.state.generation_id
                || entry.plan.plan_hash != entry.state.plan_hash
            {
                return Err(codec_error(
                    "price path instrument identity is inconsistent",
                ));
            }
            let plan = entry.plan.into_domain(&parameters)?;
            let state = entry.state.into_domain(&plan)?;
            if instruments
                .insert(
                    entry.instrument_id,
                    LiveInstrumentPricePathV1 { plan, state },
                )
                .is_some()
            {
                return Err(codec_error("price path contains a duplicate instrument"));
            }
        }
        Self::restore(
            parameters,
            execution_policy,
            instruments,
            document.state_hash,
        )
    }
}

impl From<&PricePathParametersV1> for PricePathParametersDocument {
    fn from(value: &PricePathParametersV1) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            model_version: value.model_version().to_owned(),
            price_steps_per_day: value.price_steps_per_day(),
            drift_per_step_ppm: value.drift_per_step_ppm().ppm(),
            volatility_per_step_ppm: value.volatility_per_step_ppm().ppm(),
            jump_probability_per_step_ppm: value.jump_probability_per_step_ppm().ppm(),
            jump_min_ppm: value.jump_min_ppm().ppm(),
            jump_max_ppm: value.jump_max_ppm().ppm(),
            anchor_reversion_per_step_ppm: value.anchor_reversion_per_step_ppm().ppm(),
            pressure_decay_per_step_ppm: value.pressure_decay_per_step_ppm().ppm(),
            permanent_impact_decay_per_step_ppm: value.permanent_impact_decay_per_step_ppm().ppm(),
            impact_pass_through_per_step_ppm: value.impact_pass_through_per_step_ppm().ppm(),
            permanent_impact_per_turnover_bps: value
                .permanent_impact_per_turnover_bps()
                .minor_units(),
            policy_hash: value.policy_hash().to_owned(),
        }
    }
}

impl PricePathParametersDocument {
    fn into_domain(self) -> Result<PricePathParametersV1, ApplicationError> {
        let policy_hash = self.policy_hash;
        let parameters = PricePathParametersV1::with_declared_hash(
            sxb_market::PricePathParametersInputV1 {
                model_version: self.model_version,
                price_steps_per_day: self.price_steps_per_day,
                drift_per_step_ppm: RatePpm::from_ppm(self.drift_per_step_ppm)
                    .map_err(|error| codec_error(error.to_string()))?,
                volatility_per_step_ppm: RatePpm::from_unit_interval(self.volatility_per_step_ppm)
                    .map_err(|error| codec_error(error.to_string()))?,
                jump_probability_per_step_ppm: RatePpm::from_unit_interval(
                    self.jump_probability_per_step_ppm,
                )
                .map_err(|error| codec_error(error.to_string()))?,
                jump_min_ppm: RatePpm::from_unit_interval(self.jump_min_ppm)
                    .map_err(|error| codec_error(error.to_string()))?,
                jump_max_ppm: RatePpm::from_unit_interval(self.jump_max_ppm)
                    .map_err(|error| codec_error(error.to_string()))?,
                anchor_reversion_per_step_ppm: RatePpm::from_unit_interval(
                    self.anchor_reversion_per_step_ppm,
                )
                .map_err(|error| codec_error(error.to_string()))?,
                pressure_decay_per_step_ppm: RatePpm::from_unit_interval(
                    self.pressure_decay_per_step_ppm,
                )
                .map_err(|error| codec_error(error.to_string()))?,
                permanent_impact_decay_per_step_ppm: RatePpm::from_unit_interval(
                    self.permanent_impact_decay_per_step_ppm,
                )
                .map_err(|error| codec_error(error.to_string()))?,
                impact_pass_through_per_step_ppm: RatePpm::from_unit_interval(
                    self.impact_pass_through_per_step_ppm,
                )
                .map_err(|error| codec_error(error.to_string()))?,
                permanent_impact_per_turnover_bps: RateBps::from_minor_units(
                    self.permanent_impact_per_turnover_bps,
                )
                .map_err(|error| codec_error(error.to_string()))?,
            },
            policy_hash,
        )
        .map_err(|error| codec_error(error.to_string()))?;
        if parameters.schema_version() != self.schema_version
            || parameters.canonical_encoding_version() != self.canonical_encoding_version
        {
            return Err(codec_error("price path parameter domain version mismatch"));
        }
        Ok(parameters)
    }
}

impl From<&LivePricePathExecutionPolicyV1> for ExecutionPolicyDocument {
    fn from(value: &LivePricePathExecutionPolicyV1) -> Self {
        Self {
            policy_version: value.policy_version.clone(),
            slice_participation_bps: value.slice_participation_bps.minor_units(),
            max_slippage_bps: value.max_slippage_bps.minor_units(),
            policy_hash: value.policy_hash.clone(),
        }
    }
}

impl ExecutionPolicyDocument {
    fn into_domain(self) -> Result<LivePricePathExecutionPolicyV1, ApplicationError> {
        LivePricePathExecutionPolicyV1::restore(
            self.policy_version,
            RateBps::from_minor_units(self.slice_participation_bps)
                .map_err(|error| codec_error(error.to_string()))?,
            RateBps::from_minor_units(self.max_slippage_bps)
                .map_err(|error| codec_error(error.to_string()))?,
            self.policy_hash,
        )
    }
}

impl From<&DailyPricePathPlanV1> for PricePathPlanDocument {
    fn from(value: &DailyPricePathPlanV1) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            generation_id: value.generation_id().to_owned(),
            day_id: value.day_id(),
            intraday_anchor_raw: value.intraday_anchor().raw(),
            opening_reference_price_raw: value.opening_reference_price().raw(),
            spread_bps: value.spread_bps().minor_units(),
            effective_spread_bps: value.effective_spread_bps().minor_units(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            parameter_hash: value.parameter_hash().to_owned(),
            seed: value.seed(),
            plan_hash: value.plan_hash().to_owned(),
        }
    }
}

impl PricePathPlanDocument {
    fn into_domain(
        self,
        parameters: &PricePathParametersV1,
    ) -> Result<DailyPricePathPlanV1, ApplicationError> {
        if self.parameter_hash != parameters.policy_hash() {
            return Err(codec_error(
                "price path plan parameter hash differs from parameters",
            ));
        }
        let plan = DailyPricePathPlanV1::restore(
            DailyPricePathPlanInputV1 {
                instrument_id: self.instrument_id,
                generation_id: self.generation_id,
                day_id: self.day_id,
                intraday_anchor: Price::from_raw(self.intraday_anchor_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                opening_reference_price: Price::from_raw(self.opening_reference_price_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                spread_bps: RateBps::from_minor_units(self.spread_bps)
                    .map_err(|error| codec_error(error.to_string()))?,
                effective_spread_bps: RateBps::from_minor_units(self.effective_spread_bps)
                    .map_err(|error| codec_error(error.to_string()))?,
                base_volume_at_open: Quantity::from_units(self.base_volume_at_open_units)
                    .map_err(|error| codec_error(error.to_string()))?,
            },
            parameters.clone(),
            self.seed,
            self.plan_hash,
        )
        .map_err(|error| codec_error(error.to_string()))?;
        if plan.schema_version() != self.schema_version
            || plan.canonical_encoding_version() != self.canonical_encoding_version
        {
            return Err(codec_error("price path plan domain version mismatch"));
        }
        Ok(plan)
    }
}

impl From<&PricePathDayStateV1> for PricePathDayStateDocument {
    fn from(value: &PricePathDayStateV1) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            plan_hash: value.plan_hash().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            generation_id: value.generation_id().to_owned(),
            day_id: value.day_id(),
            step_index: value.step_index(),
            clean_mark_raw: value.clean_mark().raw(),
            bid_raw: value.bid().raw(),
            ask_raw: value.ask().raw(),
            open_raw: value.open().raw(),
            high_raw: value.high().raw(),
            low_raw: value.low().raw(),
            last_raw: value.last().raw(),
            volume_units: value.volume().units(),
            fill_count: value.fill_count(),
            impact_state: PricePathImpactStateDocument::from(value.impact_state()),
            state_version: value.state_version(),
            state_hash: value.state_hash().to_owned(),
        }
    }
}

impl PricePathDayStateDocument {
    fn into_domain(
        self,
        plan: &DailyPricePathPlanV1,
    ) -> Result<PricePathDayStateV1, ApplicationError> {
        let state = PricePathDayStateV1::restore(
            plan,
            PricePathDayStateInputV1 {
                instrument_id: self.instrument_id,
                generation_id: self.generation_id,
                day_id: self.day_id,
                step_index: self.step_index,
                clean_mark: Price::from_raw(self.clean_mark_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                bid: Price::from_raw(self.bid_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                ask: Price::from_raw(self.ask_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                open: Price::from_raw(self.open_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                high: Price::from_raw(self.high_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                low: Price::from_raw(self.low_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                last: Price::from_raw(self.last_raw)
                    .map_err(|error| codec_error(error.to_string()))?,
                volume: Quantity::from_units(self.volume_units)
                    .map_err(|error| codec_error(error.to_string()))?,
                fill_count: self.fill_count,
                impact_state: self.impact_state.into_domain()?,
                state_version: self.state_version,
            },
            self.state_hash,
        )
        .map_err(|error| codec_error(error.to_string()))?;
        if state.schema_version() != self.schema_version
            || state.canonical_encoding_version() != self.canonical_encoding_version
        {
            return Err(codec_error("price path state domain version mismatch"));
        }
        Ok(state)
    }
}

impl From<&ImpactState> for PricePathImpactStateDocument {
    fn from(value: &ImpactState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            permanent_impact: value.permanent_impact().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            last_pressure_input_hash: value.last_pressure_input_hash().map(str::to_owned),
            last_pressure_fill_id: value.last_pressure_fill_id().map(str::to_owned),
            last_decay_tick: value.last_decay_tick(),
            last_fill_seq: value.last_fill_seq(),
            math_algorithm_version: value.math_algorithm_version().to_owned(),
            state_version: value.state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
        }
    }
}

impl PricePathImpactStateDocument {
    fn into_domain(self) -> Result<ImpactState, ApplicationError> {
        if self.schema_version != MARKET_SCHEMA_VERSION
            || self.canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(codec_error(
                "price path impact state domain version mismatch",
            ));
        }
        let state_hash = self.impact_state_hash;
        let state = ImpactState::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            RateBps::from_minor_units(self.permanent_impact)
                .map_err(|error| codec_error(error.to_string()))?,
            RateBps::from_minor_units(self.permanent_impact_cap_bps)
                .map_err(|error| codec_error(error.to_string()))?,
            RateBps::from_minor_units(self.inventory_pressure_bps)
                .map_err(|error| codec_error(error.to_string()))?,
            RateBps::from_minor_units(self.inventory_pressure_cap_bps)
                .map_err(|error| codec_error(error.to_string()))?,
            self.last_pressure_input_hash,
            self.last_pressure_fill_id,
            self.last_decay_tick,
            self.last_fill_seq,
            self.math_algorithm_version,
            self.state_version,
        )
        .map_err(|error| codec_error(error.to_string()))?;
        if state.impact_state_hash() != state_hash {
            return Err(codec_error(
                "price path impact state hash does not re-derive",
            ));
        }
        Ok(state)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn execution_policy_candidate_is_bounded_and_hash_stable(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let first = LivePricePathExecutionPolicyV1::candidate_v1()?;
        let second = LivePricePathExecutionPolicyV1::candidate_v1()?;
        assert_eq!(first, second);
        assert_eq!(first.slice_participation_bps().minor_units(), 10_000_000);
        assert_eq!(first.max_slippage_bps().minor_units(), 750_000);
        assert_eq!(first.policy_version(), "price-path-auto-slice-v2");
        assert!(first.policy_hash().len() == 64);
        Ok(())
    }

    #[test]
    fn path_spread_round_trips_committed_half_spread() -> Result<(), Box<dyn std::error::Error>> {
        let clean = Price::from_raw(100_000)?;
        let bid = Price::from_raw(99_500)?;
        let ask = Price::from_raw(100_500)?;
        let rate = derive_path_spread(clean, bid, ask)?;
        assert_eq!(quote_for_rate(clean, rate.minor_units())?, (bid, ask));
        Ok(())
    }
}
