//! 单一已提交市场所有者：时钟、策略、全局刻度、推进回执与官方收盘历史。

use crate::live_market_price_history::LiveMarketPriceHistoryV1;
use crate::live_market_price_path::{LiveInstrumentPricePathV1, LiveMarketPricePathStateV1};
use crate::official_close::{OfficialCloseErrorV1, OfficialCloseHistoryV1};
use crate::{LiveRuntimeError, LiveRuntimeErrorCode};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::sync::Arc;
use sxb_canonical::CanonicalWriter;
use sxb_market::{
    preview_fill_on_path, FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1,
    LiquiditySnapshot, MarketClockAdvanceV1, MarketClockTargetV1, MarketDayOpenFactsV1,
    MarketLaneSetV1, MarketPathLaneQuoteV1, MarketSessionClockV1, PricePathFillProjectionV1,
};
use sxb_types::{GenerationId, OrderSide, Price, Quantity, RateBps};

const MARKET_STATE_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_COMMIT_V1";
const MARKET_STATE_HASH_VERSION: u32 = 3;
const LEGACY_MARKET_STATE_HASH_VERSION_V2: u32 = 2;
const LEGACY_MARKET_STATE_HASH_VERSION_V1: u32 = 1;

fn failure(code: LiveRuntimeErrorCode, message: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, message)
}

fn checked_i64(value: u64, label: &str) -> Result<i64, LiveRuntimeError> {
    i64::try_from(value).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            format!("{label} exceeds signed long"),
        )
    })
}

/// 一次市场推进请求的已提交幂等回执。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct LiveMarketAdvanceReceiptV1 {
    request_id: String,
    request_hash: String,
    from_day_id: u64,
    from_local_tick: u32,
    from_ledger_tick: u64,
    to_day_id: u64,
    to_local_tick: u32,
    to_ledger_tick: u64,
    result_snapshot: Arc<Vec<u8>>,
    result_hash: String,
}

impl LiveMarketAdvanceReceiptV1 {
    /// 创建并校验一份推进回执。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        request_id: String,
        request_hash: String,
        from_day_id: u64,
        from_local_tick: u32,
        from_ledger_tick: u64,
        to_day_id: u64,
        to_local_tick: u32,
        to_ledger_tick: u64,
        result_snapshot: Vec<u8>,
    ) -> Result<Self, LiveRuntimeError> {
        if request_id.is_empty() || !is_lower_hex_64(&request_hash) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "market advance receipt request identity is invalid",
            ));
        }
        let result_hash = sha256_hex(&result_snapshot);
        let value = Self {
            request_id,
            request_hash,
            from_day_id,
            from_local_tick,
            from_ledger_tick,
            to_day_id,
            to_local_tick,
            to_ledger_tick,
            result_snapshot: Arc::new(result_snapshot),
            result_hash,
        };
        value.validate()?;
        Ok(value)
    }

    /// 返回请求幂等身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回规范请求哈希。
    #[must_use]
    pub fn request_hash(&self) -> &str {
        &self.request_hash
    }

    /// 返回推进前观察。
    #[must_use]
    pub const fn from_position(&self) -> (u64, u32, u64) {
        (
            self.from_day_id,
            self.from_local_tick,
            self.from_ledger_tick,
        )
    }

    /// 返回推进后观察。
    #[must_use]
    pub const fn to_position(&self) -> (u64, u32, u64) {
        (self.to_day_id, self.to_local_tick, self.to_ledger_tick)
    }

    /// 返回已提交结果二进制快照。
    #[must_use]
    pub fn result_snapshot(&self) -> &[u8] {
        self.result_snapshot.as_slice()
    }

    /// 返回结果载荷哈希。
    #[must_use]
    pub fn result_hash(&self) -> &str {
        &self.result_hash
    }

    /// 复核回执内部哈希。
    pub fn validate(&self) -> Result<(), LiveRuntimeError> {
        if !is_lower_hex_64(&self.request_hash)
            || !is_lower_hex_64(&self.result_hash)
            || self.result_snapshot.len() < 44
            || !self.result_snapshot.starts_with(b"SXBS")
            || self.result_hash != sha256_hex(self.result_snapshot.as_slice())
            || (self.to_day_id, self.to_local_tick, self.to_ledger_tick)
                < (
                    self.from_day_id,
                    self.from_local_tick,
                    self.from_ledger_tick,
                )
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "market advance receipt hash does not re-derive",
            ));
        }
        Ok(())
    }
}

/// 从已提交市场派生的只读执行视图。
#[derive(Clone, Copy, Debug)]
pub struct LiveMarketViewV1<'a> {
    clock: &'a MarketSessionClockV1,
    impact_policy: &'a FillImpactTransitionPolicyV1,
    ledger_tick: u64,
    official_close_history: &'a OfficialCloseHistoryV1,
    price_path: Option<&'a LiveMarketPricePathStateV1>,
}

impl<'a> LiveMarketViewV1<'a> {
    /// 返回只读已提交时钟。
    #[must_use]
    pub const fn clock(&self) -> &'a MarketSessionClockV1 {
        self.clock
    }

    /// 返回当前保存代。
    #[must_use]
    pub fn generation_id(&self) -> GenerationId {
        self.clock.generation_id()
    }

    /// 返回当前市场日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.clock.day_id()
    }

    /// 返回当前全局账本刻度。
    #[must_use]
    pub const fn ledger_tick(&self) -> u64 {
        self.ledger_tick
    }

    /// 返回当前日内刻度。
    #[must_use]
    pub fn local_tick(&self) -> u64 {
        u64::from(self.clock.local_tick())
    }

    /// 返回单调递增的运行时执行子步时刻。
    ///
    /// 外部账本 tick 仍用于账本交易、订单预占与熔断刻度；同一外部 tick 内多个内部路径步
    /// 通过路径步号得到严格递增的执行时刻，供调度触发、确认状态和强平计划使用。
    pub fn execution_tick(&self) -> Result<u64, LiveRuntimeError> {
        let Some(path) = self.price_path else {
            // 旧快照只读恢复不携带路径；返回外部账本刻度仅用于恢复闭包校验。
            return Ok(self.ledger_tick);
        };
        let steps = u64::from(path.parameters().price_steps_per_day());
        if steps == 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path day has no executable steps",
            ));
        }
        let step = u64::from(path.common_step_index()?);
        self.ledger_tick
            .checked_mul(steps)
            .and_then(|base| base.checked_add(step))
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "market execution tick overflow",
                )
            })
    }

    /// 返回每个交易日的刻度数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.clock.ticks_per_day()
    }

    /// 返回当前是否闭市。
    #[must_use]
    pub const fn is_closed(&self) -> bool {
        self.clock.is_closed()
    }

    /// 返回当前市场通道报价。
    #[must_use]
    pub fn quote(&self, instrument_id: &str) -> Option<&'a LiquiditySnapshot> {
        self.clock
            .lanes()
            .current_market_state(instrument_id)
            .map(|state| state.snapshot())
    }

    /// 返回已提交的官方收盘历史。
    #[must_use]
    pub const fn official_close_history(&self) -> &'a OfficialCloseHistoryV1 {
        self.official_close_history
    }

    /// 返回当前已提交的版本化价格路径；旧日快照可能没有路径状态。
    #[must_use]
    pub const fn price_path_state(&self) -> Option<&'a LiveMarketPricePathStateV1> {
        self.price_path
    }

    /// 返回指定标的的路径计划与日状态。
    #[must_use]
    pub fn price_path_instrument(
        &self,
        instrument_id: &str,
    ) -> Option<&'a LiveInstrumentPricePathV1> {
        self.price_path
            .and_then(|path| path.instrument(instrument_id))
    }

    /// 返回当前显示价；路径激活时使用真实最新成交价，否则沿用 clean mark。
    #[must_use]
    pub fn display_price(&self, instrument_id: &str) -> Option<Price> {
        self.price_path_instrument(instrument_id)
            .map(|entry| entry.state().last())
            .or_else(|| self.quote(instrument_id).map(LiquiditySnapshot::clean_mark))
    }

    /// 返回全部已提交报价；迭代顺序由标的身份稳定决定。
    pub fn quotes(&self) -> impl Iterator<Item = (&'a str, &'a LiquiditySnapshot)> {
        self.clock
            .lanes()
            .markets()
            .iter()
            .map(|(instrument_id, state)| (instrument_id.as_str(), state.snapshot()))
    }

    /// 返回已提交标的数量。
    #[must_use]
    pub fn instrument_count(&self) -> usize {
        self.clock.lanes().markets().len()
    }

    /// 判断标的是否存在于已提交市场所有者。
    #[must_use]
    pub fn contains_instrument(&self, instrument_id: &str) -> bool {
        self.clock
            .lanes()
            .current_market_state(instrument_id)
            .is_some()
    }

    /// 返回当前刻度已用预算；未知标的、游标或数量越界时显式失败。
    pub fn tick_consumed(&self, instrument_id: &str) -> Result<u64, LiveRuntimeError> {
        let state = self
            .clock
            .lanes()
            .current_market_state(instrument_id)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, instrument_id))?;
        let index = usize::try_from(self.clock.local_tick()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "market local tick exceeds addressable range",
            )
        })?;
        let quantity = state
            .day_state()
            .tick_consumed()
            .get(index)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("tick consumption is missing for instrument {instrument_id}"),
                )
            })?;
        u64::try_from(quantity.units()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("tick consumption is negative for instrument {instrument_id}"),
            )
        })
    }

    /// 返回当前日已用预算；未知标的或负数量时显式失败。
    pub fn day_consumed(&self, instrument_id: &str) -> Result<u64, LiveRuntimeError> {
        let state = self
            .clock
            .lanes()
            .current_market_state(instrument_id)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, instrument_id))?;
        u64::try_from(state.day_state().daily_player_consumed().units()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("day consumption is negative for instrument {instrument_id}"),
            )
        })
    }

    /// 用唯一已提交策略投影一笔假设成交的成交价格冲击。
    pub fn project_execution_impact(
        &self,
        instrument_id: &str,
        side: OrderSide,
        quantity: Quantity,
    ) -> Result<RateBps, LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot project an impact on a closed market day",
            ));
        }
        let entry = self.price_path_instrument(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("price path instrument {instrument_id} is missing"),
            )
        })?;
        preview_fill_on_path(
            entry.plan(),
            entry.state(),
            side,
            quantity,
            self.impact_policy,
        )
        .map(|projection| projection.execution_impact())
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
    }

    /// 计算票据与成交共用的路径成交预览。
    pub fn preview_order_fill(
        &self,
        instrument_id: &str,
        side: OrderSide,
        quantity: Quantity,
    ) -> Result<LiveOrderFillPreviewV1, LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot preview a fill on a closed market day",
            ));
        }
        let entry = self.price_path_instrument(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("price path instrument {instrument_id} is missing"),
            )
        })?;
        let projection = preview_fill_on_path(
            entry.plan(),
            entry.state(),
            side,
            quantity,
            self.impact_policy,
        )
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        let baseline_side = match side {
            OrderSide::Buy => projection.baseline_ask(),
            OrderSide::Sell => projection.baseline_bid(),
        };
        let worst_fill_price = self
            .price_path
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "price path disappeared during fill preview",
                )
            })?
            .execution_policy()
            .worst_fill_price(baseline_side, side)?;
        Ok(LiveOrderFillPreviewV1 {
            reference_price: projection.baseline_clean_mark(),
            bid_price: projection.baseline_bid(),
            ask_price: projection.baseline_ask(),
            expected_fill_price: projection.fill_price(),
            execution_impact_bps: projection.execution_impact(),
            realized_permanent_impact_bps: projection.realized_permanent_impact(),
            worst_fill_price,
        })
    }

    /// 返回显式自动切片滑点预算；旧快照没有路径执行策略。
    #[must_use]
    pub fn max_slippage_bps(&self) -> Option<RateBps> {
        self.price_path
            .map(|path| path.execution_policy().max_slippage_bps())
    }

    /// 在路径参与率、可用流动性与滑点预算内计算自动切片数量。
    pub(crate) fn auto_batch_quantity(
        &self,
        instrument_id: &str,
        side: OrderSide,
        requested_units: i64,
        tick_remaining_units: i64,
        day_remaining_units: i64,
        lot_size_units: i64,
        limit_price: Option<Price>,
    ) -> Result<i64, LiveRuntimeError> {
        let requested = requested_units
            .min(tick_remaining_units)
            .min(day_remaining_units);
        if requested <= 0 {
            return Ok(0);
        }
        let path = self.price_path.ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "legacy market snapshot cannot execute price-path slicing",
            )
        })?;
        path.auto_batch_quantity(
            instrument_id,
            side,
            requested,
            tick_remaining_units,
            day_remaining_units,
            lot_size_units,
            limit_price,
            self.impact_policy,
        )
    }
}

/// 票据与成交共用的只读成交预览。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveOrderFillPreviewV1 {
    reference_price: Price,
    bid_price: Price,
    ask_price: Price,
    expected_fill_price: Price,
    execution_impact_bps: RateBps,
    realized_permanent_impact_bps: RateBps,
    worst_fill_price: Price,
}

impl LiveOrderFillPreviewV1 {
    /// 返回基准 clean mark。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回当前 bid。
    #[must_use]
    pub const fn bid_price(&self) -> Price {
        self.bid_price
    }

    /// 返回当前 ask。
    #[must_use]
    pub const fn ask_price(&self) -> Price {
        self.ask_price
    }

    /// 返回与生产成交同源的预计成交价。
    #[must_use]
    pub const fn expected_fill_price(&self) -> Price {
        self.expected_fill_price
    }

    /// 返回预计执行冲击。
    #[must_use]
    pub const fn execution_impact_bps(&self) -> RateBps {
        self.execution_impact_bps
    }

    /// 返回本笔成交锁定的永久冲击。
    #[must_use]
    pub const fn realized_permanent_impact_bps(&self) -> RateBps {
        self.realized_permanent_impact_bps
    }

    /// 返回显式滑点预算对应的最差可接受成交价。
    #[must_use]
    pub const fn worst_fill_price(&self) -> Price {
        self.worst_fill_price
    }
}

/// 一笔成交对应的策略投影和待提交影响输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveFillImpactProjectionV1 {
    reference_price: Price,
    execution_impact: RateBps,
    realized_permanent_impact: RateBps,
    instrument_id: String,
    side: OrderSide,
    quantity: Quantity,
    pre_state_hash: String,
    projection: PricePathFillProjectionV1,
}

impl LiveFillImpactProjectionV1 {
    /// 返回成交价格使用的有效临时冲击。
    #[must_use]
    pub const fn execution_impact(&self) -> RateBps {
        self.execution_impact
    }

    /// 返回成交前基准 clean mark。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回本笔成交锁定的永久冲击。
    #[must_use]
    pub const fn realized_permanent_impact(&self) -> RateBps {
        self.realized_permanent_impact
    }

    /// 返回当前投影对应的真实成交价。
    pub const fn fill_price(&self) -> Price {
        self.projection.fill_price()
    }
}

/// 单一已提交市场所有者。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveMarketStateV1 {
    clock: MarketSessionClockV1,
    impact_policy: FillImpactTransitionPolicyV1,
    ledger_tick: u64,
    receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
    official_close_history: OfficialCloseHistoryV1,
    price_history: LiveMarketPriceHistoryV1,
    price_path: Option<LiveMarketPricePathStateV1>,
    state_hash: String,
}

impl LiveMarketStateV1 {
    /// 构造市场所有者，在开盘时同步创建版本化价格路径并记录初始样本。
    pub fn new(
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
        receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
        official_close_history: OfficialCloseHistoryV1,
    ) -> Result<Self, LiveRuntimeError> {
        let price_history = LiveMarketPriceHistoryV1::empty().map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        Self::build(
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            None,
            true,
            true,
        )
    }

    /// 构造不携带路径状态的旧日所有者，仅供旧快照解码使用。
    pub(crate) fn new_legacy_without_price_path(
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
        receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
        official_close_history: OfficialCloseHistoryV1,
    ) -> Result<Self, LiveRuntimeError> {
        let price_history = LiveMarketPriceHistoryV1::empty().map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        Self::build(
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            None,
            false,
            true,
        )
    }

    /// 使用已校验的完整价格历史恢复不携带路径状态的旧日所有者。
    ///
    /// 历史必须与当前已提交市场通道的尾样本闭合，否则恢复失败且不产生新状态。
    pub fn new_with_price_history(
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
        receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
        official_close_history: OfficialCloseHistoryV1,
        price_history: LiveMarketPriceHistoryV1,
    ) -> Result<Self, LiveRuntimeError> {
        Self::build(
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            None,
            false,
            false,
        )
    }

    /// 使用完整历史与已校验路径状态恢复市场所有者。
    pub(crate) fn new_with_price_history_and_path(
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
        receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
        official_close_history: OfficialCloseHistoryV1,
        price_history: LiveMarketPriceHistoryV1,
        price_path: Option<LiveMarketPricePathStateV1>,
    ) -> Result<Self, LiveRuntimeError> {
        Self::build(
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            price_path,
            false,
            false,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn build(
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
        receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
        official_close_history: OfficialCloseHistoryV1,
        price_history: LiveMarketPriceHistoryV1,
        mut price_path: Option<LiveMarketPricePathStateV1>,
        initialize_open_path: bool,
        record_history: bool,
    ) -> Result<Self, LiveRuntimeError> {
        if initialize_open_path
            && price_path.is_none()
            && !clock.is_closed()
            && clock.local_tick() == 0
        {
            price_path = Some(LiveMarketPricePathStateV1::start_for_open_day(
                &clock, None,
            )?);
        }
        let mut value = Self {
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            price_path,
            state_hash: String::new(),
        };
        value.validate_domain_inputs()?;
        value.validate_price_path()?;
        if record_history {
            value.record_current_price_history()?;
        } else {
            value
                .price_history
                .validate_against_market(value.view())
                .map_err(|error| {
                    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
                })?;
        }
        value.refresh_hash_without_recording()?;
        Ok(value)
    }

    /// 用同一组市场 lane 的新时钟重建候选，并保留、延续当前 owner 的完整价格历史。
    ///
    /// 入口先证明当前 owner 与价格历史闭合，再要求候选保持相同代际、tick 配置和 lane 身份；
    /// 新时钟的当前报价会按 tick 语义追加或替换历史末样本，随后重算市场状态哈希。
    pub fn rebuild_preserving_price_history(
        &self,
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
        receipts: BTreeMap<String, LiveMarketAdvanceReceiptV1>,
        official_close_history: OfficialCloseHistoryV1,
    ) -> Result<Self, LiveRuntimeError> {
        self.validate()?;
        if clock.generation_id() != self.clock.generation_id()
            || clock.ticks_per_day() != self.clock.ticks_per_day()
            || clock
                .lanes()
                .markets()
                .keys()
                .ne(self.clock.lanes().markets().keys())
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "rebuilt market clock must preserve generation, ticksPerDay, and lane identities",
            ));
        }
        let price_path = match self.price_path.as_ref() {
            None => {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "legacy market snapshot is read-only",
                ));
            }
            Some(path)
                if clock.generation_id() == self.clock.generation_id()
                    && clock.day_id() == self.clock.day_id() =>
            {
                let mut candidate = path.clone();
                if clock.is_closed() {
                    candidate.finish_current_day()?;
                } else {
                    candidate
                        .advance_to_external_tick(clock.ticks_per_day(), clock.local_tick())?;
                }
                candidate
            }
            Some(path) if clock.local_tick() == 0 && !clock.is_closed() => {
                LiveMarketPricePathStateV1::start_for_open_day(&clock, Some(path))?
            }
            Some(_) => {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "rebuilt market clock cannot switch to a partial day with an existing price path",
                ));
            }
        };
        let clock = rebase_clock_to_path_quotes(&clock, &price_path, None)?;
        Self::build(
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            self.price_history.clone(),
            Some(price_path),
            false,
            true,
        )
    }

    fn validate_domain_inputs(&self) -> Result<(), LiveRuntimeError> {
        for (request_id, receipt) in &self.receipts {
            if request_id != receipt.request_id() {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "market advance receipt key differs from requestId",
                ));
            }
            receipt.validate()?;
        }
        validate_receipt_chain(&self.receipts, &self.clock, self.ledger_tick)?;
        apply_official_close_history_bounds(&self.official_close_history, &self.clock)?;
        Ok(())
    }

    /// 从已提交市场通道时钟创建空回执和空历史的市场所有者。
    pub fn from_clock(
        clock: MarketSessionClockV1,
        impact_policy: FillImpactTransitionPolicyV1,
        ledger_tick: u64,
    ) -> Result<Self, LiveRuntimeError> {
        let history = OfficialCloseHistoryV1::empty().map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        Self::new(clock, impact_policy, ledger_tick, BTreeMap::new(), history)
    }

    /// 返回唯一时钟所有者。
    #[must_use]
    pub const fn clock(&self) -> &MarketSessionClockV1 {
        &self.clock
    }

    /// 返回唯一成交冲击策略。
    #[must_use]
    pub const fn impact_policy(&self) -> &FillImpactTransitionPolicyV1 {
        &self.impact_policy
    }

    /// 返回全局账本刻度。
    #[must_use]
    pub const fn ledger_tick(&self) -> u64 {
        self.ledger_tick
    }

    /// 返回推进回执。
    #[must_use]
    pub const fn receipts(&self) -> &BTreeMap<String, LiveMarketAdvanceReceiptV1> {
        &self.receipts
    }

    /// 返回官方收盘历史。
    #[must_use]
    pub const fn official_close_history(&self) -> &OfficialCloseHistoryV1 {
        &self.official_close_history
    }

    /// 返回随市场状态提交的完整图表价格历史。
    #[must_use]
    pub const fn price_history(&self) -> &LiveMarketPriceHistoryV1 {
        &self.price_history
    }

    /// 返回随市场提交的版本化价格路径状态。
    #[must_use]
    pub const fn price_path(&self) -> Option<&LiveMarketPricePathStateV1> {
        self.price_path.as_ref()
    }

    /// 返回已提交市场状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回只读执行视图。
    #[must_use]
    pub fn view(&self) -> LiveMarketViewV1<'_> {
        LiveMarketViewV1 {
            clock: &self.clock,
            impact_policy: &self.impact_policy,
            ledger_tick: self.ledger_tick,
            official_close_history: &self.official_close_history,
            price_path: self.price_path.as_ref(),
        }
    }

    /// 返回当前时钟目标。
    #[must_use]
    pub fn position(&self) -> MarketClockTargetV1 {
        self.clock.position()
    }

    fn record_current_price_history(&mut self) -> Result<(), LiveRuntimeError> {
        let view = LiveMarketViewV1 {
            clock: &self.clock,
            impact_policy: &self.impact_policy,
            ledger_tick: self.ledger_tick,
            official_close_history: &self.official_close_history,
            price_path: self.price_path.as_ref(),
        };
        self.price_history.record_market(view)?;
        Ok(())
    }

    /// 复核已提交状态哈希。
    pub fn refresh_hash(&mut self) -> Result<(), LiveRuntimeError> {
        self.record_current_price_history()?;
        self.refresh_hash_without_recording()
    }

    fn refresh_hash_without_recording(&mut self) -> Result<(), LiveRuntimeError> {
        if self
            .clock
            .recompute_hash()
            .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?
            != self.clock.state_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "market clock state hash does not re-derive",
            ));
        }
        let version = if self.price_path.is_some() {
            MARKET_STATE_HASH_VERSION
        } else {
            LEGACY_MARKET_STATE_HASH_VERSION_V2
        };
        self.state_hash = self.compute_state_hash(version)?;
        Ok(())
    }

    /// 复核当前哈希与重算结果一致。
    pub fn validate(&self) -> Result<(), LiveRuntimeError> {
        let version = if self.price_path.is_some() {
            MARKET_STATE_HASH_VERSION
        } else {
            LEGACY_MARKET_STATE_HASH_VERSION_V2
        };
        if self.compute_state_hash(version)? != self.state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "live market committed hash does not re-derive",
            ));
        }
        self.validate_price_path()?;
        self.price_history
            .validate_against_market(self.view())
            .map_err(|error| failure(LiveRuntimeErrorCode::SnapshotMismatch, error.to_string()))?;
        for receipt in self.receipts.values() {
            receipt.validate()?;
        }
        validate_receipt_chain(&self.receipts, &self.clock, self.ledger_tick)?;
        apply_official_close_history_bounds(&self.official_close_history, &self.clock)?;
        Ok(())
    }

    /// 复核运行中由已提交 owner 派生的候选状态。
    ///
    /// 历史回执在提交或恢复时已完成二进制载荷哈希校验；热路径只检查引用键与链关系，
    /// 避免每个游戏日重复对所有历史回执做全量 SHA-256。读档和外部恢复仍走 `validate`。
    pub(crate) fn validate_for_advance(&self) -> Result<(), LiveRuntimeError> {
        let version = if self.price_path.is_some() {
            MARKET_STATE_HASH_VERSION
        } else {
            LEGACY_MARKET_STATE_HASH_VERSION_V2
        };
        if self.compute_state_hash(version)? != self.state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "live market committed hash does not re-derive",
            ));
        }
        self.validate_for_advance_structure()
    }

    /// 在事务边界刚刷新完整哈希后只复核结构不变量，避免连续两次重算同一哈希。
    pub(crate) fn validate_for_advance_after_refresh(&self) -> Result<(), LiveRuntimeError> {
        self.validate_for_advance_structure()
    }

    fn validate_for_advance_structure(&self) -> Result<(), LiveRuntimeError> {
        self.validate_price_path()?;
        self.price_history
            .validate_against_market(self.view())
            .map_err(|error| failure(LiveRuntimeErrorCode::SnapshotMismatch, error.to_string()))?;
        for (request_id, receipt) in &self.receipts {
            if request_id != receipt.request_id() {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "market advance receipt key differs from requestId",
                ));
            }
        }
        validate_receipt_chain(&self.receipts, &self.clock, self.ledger_tick)?;
        apply_official_close_history_bounds(&self.official_close_history, &self.clock)?;
        Ok(())
    }

    fn validate_price_path(&self) -> Result<(), LiveRuntimeError> {
        match self.price_path.as_ref() {
            Some(path) => path.validate_against_clock(&self.clock),
            None => Ok(()),
        }
    }

    pub(crate) fn compute_legacy_v1_hash(&self) -> Result<String, LiveRuntimeError> {
        self.compute_state_hash(LEGACY_MARKET_STATE_HASH_VERSION_V1)
    }

    pub(crate) fn compute_legacy_v2_hash(&self) -> Result<String, LiveRuntimeError> {
        self.compute_state_hash(LEGACY_MARKET_STATE_HASH_VERSION_V2)
    }

    /// 记录当前刻度的基础报价进入官方收盘历史。
    pub fn observe_official_close_current(&mut self) -> Result<(), LiveRuntimeError> {
        self.official_close_history
            .observe_committed_quotes(
                self.clock
                    .lanes()
                    .markets()
                    .values()
                    .map(|state| state.snapshot()),
            )
            .map_err(official_close_failure)?;
        self.refresh_hash()
    }

    /// 在批量事务内记录当前刻度报价但延后完整官方收盘哈希。
    pub(crate) fn observe_official_close_current_deferred(
        &mut self,
    ) -> Result<(), LiveRuntimeError> {
        self.official_close_history
            .observe_committed_quotes_deferred(
                self.clock
                    .lanes()
                    .markets()
                    .values()
                    .map(|state| state.snapshot()),
            )
            .map_err(official_close_failure)?;
        Ok(())
    }

    /// 认证指定完整交易日的官方收盘。
    pub fn certify_official_close_day(&mut self, day_id: u64) -> Result<usize, LiveRuntimeError> {
        let certified = self
            .official_close_history
            .certify_day(day_id, self.clock.ticks_per_day())
            .map_err(official_close_failure)?;
        self.refresh_hash()?;
        Ok(certified)
    }

    /// 在批量事务内认证指定完整交易日但延后历史与市场哈希。
    pub(crate) fn certify_official_close_day_deferred(
        &mut self,
        day_id: u64,
    ) -> Result<usize, LiveRuntimeError> {
        self.official_close_history
            .certify_day_deferred(day_id, self.clock.ticks_per_day())
            .map_err(official_close_failure)
    }

    /// 在已提交候选的最终边界统一刷新官方收盘历史哈希与市场状态哈希。
    pub(crate) fn refresh_official_close_hash(&mut self) -> Result<(), LiveRuntimeError> {
        self.official_close_history
            .refresh_hash()
            .map_err(official_close_failure)?;
        self.refresh_hash_without_recording()
    }

    /// 按唯一策略投影一笔已决定成交的影响。
    pub fn project_fill_impact(
        &self,
        instrument_id: &str,
        side: OrderSide,
        quantity: Quantity,
    ) -> Result<LiveFillImpactProjectionV1, LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot project a fill on a closed market day",
            ));
        }
        let entry = self
            .view()
            .price_path_instrument(instrument_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("price path instrument {instrument_id} is missing"),
                )
            })?;
        let projection = preview_fill_on_path(
            entry.plan(),
            entry.state(),
            side,
            quantity,
            &self.impact_policy,
        )
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        Ok(LiveFillImpactProjectionV1 {
            reference_price: projection.baseline_clean_mark(),
            execution_impact: projection.execution_impact(),
            realized_permanent_impact: projection.realized_permanent_impact(),
            instrument_id: instrument_id.to_owned(),
            side,
            quantity,
            pre_state_hash: entry.state().state_hash().to_owned(),
            projection,
        })
    }

    /// 在当前可执行位置提交一笔与预览同源的成交影响，不推进外部时钟。
    pub fn apply_fill_impact(
        &mut self,
        projection: &LiveFillImpactProjectionV1,
    ) -> Result<(), LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot apply impacts to a closed market day",
            ));
        }
        let path = self.price_path.as_mut().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "price path projection has no committed path state",
            )
        })?;
        let current = path.instrument(&projection.instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                &projection.instrument_id,
            )
        })?;
        if current.state().state_hash() != projection.pre_state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "price path changed between fill preview and commit",
            ));
        }
        let applied = path.apply_fill(
            &projection.instrument_id,
            projection.side,
            projection.quantity,
            &self.impact_policy,
        )?;
        if applied.fill_price() != projection.projection.fill_price()
            || applied.after_impact().impact_state_hash()
                != projection.projection.after_impact().impact_state_hash()
            || applied.after_clean_mark() != projection.projection.after_clean_mark()
            || applied.after_bid() != projection.projection.after_bid()
            || applied.after_ask() != projection.projection.after_ask()
            || applied.real_low() != projection.projection.real_low()
            || applied.real_high() != projection.projection.real_high()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "price path fill projection differs from its preview",
            ));
        }
        let clock = rebase_clock_to_path_quotes(
            &self.clock,
            path,
            Some((
                projection.instrument_id.as_str(),
                projection.quantity.units(),
            )),
        )?;
        self.clock = clock;
        self.refresh_hash()
    }

    /// 推进一个内部路径执行步并同步只读市场通道报价。
    ///
    /// 该方法不刷新完整市场状态哈希，也不写价格历史；调用方在批次边界或真实成交后统一
    /// 提交状态，从而避免每个内部步都重算回执链和持久化样本。
    pub(crate) fn advance_price_path_execution_step(&mut self) -> Result<bool, LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot advance a price path step after close",
            ));
        }
        let mut path_candidate = self
            .price_path
            .as_ref()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "legacy market snapshot is read-only",
                )
            })?
            .clone();
        if !path_candidate.advance_one_execution_step()? {
            return Ok(false);
        }
        let clock = rebase_clock_to_path_quotes(&self.clock, &path_candidate, None)?;
        self.price_path = Some(path_candidate);
        self.clock = clock;
        Ok(true)
    }

    /// 返回指定外部本地刻度的路径目标步。
    pub(crate) fn price_path_target_step(&self, local_tick: u32) -> Result<u32, LiveRuntimeError> {
        self.price_path
            .as_ref()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "legacy market snapshot is read-only",
                )
            })?
            .external_tick_target(self.clock.ticks_per_day(), local_tick)
    }

    /// 在同一日内推进下一个刻度。
    pub fn advance_next_tick(&mut self) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.advance_next_tick_deferred()?;
        candidate.refresh_hash_without_recording()?;
        *self = candidate;
        Ok(result)
    }

    /// 批量推进内部使用的无完整状态哈希版本，调用方在事务边界统一刷新。
    pub(crate) fn advance_next_tick_deferred(
        &mut self,
    ) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let next_tick =
            self.clock.local_tick().checked_add(1).ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "market local tick overflow")
            })?;
        let path = self.price_path.as_ref().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "legacy market snapshot is read-only",
            )
        })?;
        let mut path_candidate = path.clone();
        path_candidate.advance_to_external_tick(self.clock.ticks_per_day(), next_tick)?;
        let quotes = path_lane_quotes(&path_candidate)?;
        let result = self
            .clock
            .advance_to_next_tick_with_path_quotes(&quotes)
            .map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
        self.price_path = Some(path_candidate);
        self.clock = result.state().clone();
        self.record_current_price_history()?;
        Ok(result)
    }

    /// 显式闭市，不自动打开下一日。
    pub fn close_day(&mut self) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.close_day_deferred()?;
        candidate.refresh_hash_without_recording()?;
        *self = candidate;
        Ok(result)
    }

    /// 批量推进内部使用的无完整状态哈希闭市版本。
    pub(crate) fn close_day_deferred(&mut self) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let path = self.price_path.as_ref().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "legacy market snapshot is read-only",
            )
        })?;
        let mut path_candidate = path.clone();
        path_candidate.finish_current_day()?;
        let clock = rebase_clock_to_path_quotes(&self.clock, &path_candidate, None)?;
        let result = clock.close_day().map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        self.price_path = Some(path_candidate);
        self.clock = result.state().clone();
        self.record_current_price_history()?;
        Ok(result)
    }

    /// 使用完整原始日开事实打开下一交易日。
    pub fn open_next_day(
        &mut self,
        facts: MarketDayOpenFactsV1,
    ) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.open_next_day_deferred(facts)?;
        candidate.refresh_hash_without_recording()?;
        *self = candidate;
        Ok(result)
    }

    /// 批量推进内部使用的无完整状态哈希开市版本。
    pub(crate) fn open_next_day_deferred(
        &mut self,
        facts: MarketDayOpenFactsV1,
    ) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        if self.price_path.is_none() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "legacy market snapshot is read-only",
            ));
        }
        let result = self.clock.open_next_day(facts).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        let next_clock = result.state().clone();
        let next_path =
            LiveMarketPricePathStateV1::start_for_open_day(&next_clock, self.price_path.as_ref())?;
        self.clock = next_clock;
        self.price_path = Some(next_path);
        self.record_current_price_history()?;
        Ok(result)
    }

    /// 进入新的可执行刻度后递增全局账本刻度。
    pub fn advance_ledger_tick(&mut self) -> Result<u64, LiveRuntimeError> {
        let value = self.advance_ledger_tick_deferred()?;
        self.refresh_hash()?;
        Ok(value)
    }

    /// 批量推进内部使用的账本刻度递增版本，不逐次重算完整市场哈希。
    pub(crate) fn advance_ledger_tick_deferred(&mut self) -> Result<u64, LiveRuntimeError> {
        self.ledger_tick = self
            .ledger_tick
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "ledger tick overflow"))?;
        Ok(self.ledger_tick)
    }

    /// 查询指定 `requestId` 的回执。
    #[must_use]
    pub fn receipt(&self, request_id: &str) -> Option<&LiveMarketAdvanceReceiptV1> {
        self.receipts.get(request_id)
    }

    /// 在最终哈希前插入推进回执。
    pub fn insert_receipt(
        &mut self,
        receipt: LiveMarketAdvanceReceiptV1,
    ) -> Result<(), LiveRuntimeError> {
        if !self.insert_receipt_deferred(receipt)? {
            return Ok(());
        }
        self.refresh_hash()
    }

    /// 在事务边界统一刷新哈希前插入回执，返回到本次是否新增。
    pub(crate) fn insert_receipt_deferred(
        &mut self,
        receipt: LiveMarketAdvanceReceiptV1,
    ) -> Result<bool, LiveRuntimeError> {
        receipt.validate()?;
        if let Some(existing) = self.receipts.get(receipt.request_id()) {
            if existing.request_hash() != receipt.request_hash() {
                return Err(failure(
                    LiveRuntimeErrorCode::IdempotencyConflict,
                    "market advance requestId was reused with another payload",
                ));
            }
            return Ok(false);
        }
        self.receipts
            .insert(receipt.request_id().to_owned(), receipt);
        Ok(true)
    }

    fn compute_state_hash(&self, version: u32) -> Result<String, LiveRuntimeError> {
        let mut writer = CanonicalWriter::new(MARKET_STATE_HASH_DOMAIN).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        writer
            .unsigned_int("version", version)
            .map_err(canonical_failure)?;
        writer
            .hash_reference("clock", self.clock.state_hash())
            .map_err(canonical_failure)?;
        writer
            .hash_reference("impactPolicy", self.impact_policy.policy_hash())
            .map_err(canonical_failure)?;
        writer
            .signed_long("ledgerTick", checked_i64(self.ledger_tick, "ledgerTick")?)
            .map_err(canonical_failure)?;
        writer
            .hash_reference("officialClose", self.official_close_history.state_hash())
            .map_err(canonical_failure)?;
        if version >= LEGACY_MARKET_STATE_HASH_VERSION_V2 {
            writer
                .hash_reference("priceHistory", self.price_history.state_hash())
                .map_err(canonical_failure)?;
        }
        if version >= MARKET_STATE_HASH_VERSION {
            if let Some(path) = self.price_path.as_ref() {
                writer
                    .hash_reference("pricePath", path.state_hash())
                    .map_err(canonical_failure)?;
                writer
                    .hash_reference("pricePathPolicy", &path.policy_hash()?)
                    .map_err(canonical_failure)?;
            }
        }
        writer
            .signed_long(
                "receiptCount",
                checked_i64(self.receipts.len() as u64, "receiptCount")?,
            )
            .map_err(canonical_failure)?;
        for (request_id, receipt) in &self.receipts {
            writer.text("requestId").map_err(canonical_failure)?;
            writer.text(request_id).map_err(canonical_failure)?;
            writer
                .hash_reference("requestHash", receipt.request_hash())
                .map_err(canonical_failure)?;
            writer
                .signed_long("fromDay", checked_i64(receipt.from_day_id, "fromDay")?)
                .map_err(canonical_failure)?;
            writer
                .unsigned_int("fromTick", receipt.from_local_tick)
                .map_err(canonical_failure)?;
            writer
                .signed_long(
                    "fromLedger",
                    checked_i64(receipt.from_ledger_tick, "fromLedger")?,
                )
                .map_err(canonical_failure)?;
            writer
                .signed_long("toDay", checked_i64(receipt.to_day_id, "toDay")?)
                .map_err(canonical_failure)?;
            writer
                .unsigned_int("toTick", receipt.to_local_tick)
                .map_err(canonical_failure)?;
            writer
                .signed_long("toLedger", checked_i64(receipt.to_ledger_tick, "toLedger")?)
                .map_err(canonical_failure)?;
            writer
                .hash_reference("resultHash", receipt.result_hash())
                .map_err(canonical_failure)?;
        }
        Ok(writer.finish_hex())
    }
}

fn path_lane_quotes(
    path: &LiveMarketPricePathStateV1,
) -> Result<BTreeMap<String, MarketPathLaneQuoteV1>, LiveRuntimeError> {
    let mut quotes = BTreeMap::new();
    for (instrument_id, entry) in path.instruments() {
        let state = entry.state();
        let quote = MarketPathLaneQuoteV1::new(
            state.last(),
            state.bid(),
            state.ask(),
            state.impact_state().clone(),
        )
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        quotes.insert(instrument_id.clone(), quote);
    }
    Ok(quotes)
}

fn rebase_clock_to_path_quotes(
    clock: &MarketSessionClockV1,
    path: &LiveMarketPricePathStateV1,
    fill: Option<(&str, i64)>,
) -> Result<MarketSessionClockV1, LiveRuntimeError> {
    if clock.lanes().markets().len() != path.instruments().len()
        || clock.lanes().markets().keys().ne(path.instruments().keys())
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "price path instrument set differs while rebasing market lanes",
        ));
    }
    let mut lanes = BTreeMap::new();
    for (instrument_id, before) in clock.lanes().markets() {
        let entry = path.instrument(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("price path lane {instrument_id} disappeared during clock rebase"),
            )
        })?;
        let path_state = entry.state();
        let before_snapshot = before.snapshot();
        let mut next_day = before.day_state().clone();
        let mut next_snapshot_version = before_snapshot.state_version();
        let mut fill_changed = false;
        if let Some((fill_instrument, quantity_units)) = fill {
            if fill_instrument == instrument_id {
                if quantity_units <= 0 {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "price path fill quantity must be positive",
                    ));
                }
                let tick_index = usize::try_from(clock.local_tick()).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "path fill local tick exceeds addressable range",
                    )
                })?;
                let before_tick = next_day
                    .tick_consumed()
                    .get(tick_index)
                    .copied()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::InvalidMarketState,
                            "path fill tick consumption slot is missing",
                        )
                    })?;
                let after_tick_raw =
                    before_tick
                        .units()
                        .checked_add(quantity_units)
                        .ok_or_else(|| {
                            failure(
                                LiveRuntimeErrorCode::Overflow,
                                "path fill tick consumption overflow",
                            )
                        })?;
                let after_day_raw = next_day
                    .daily_player_consumed()
                    .units()
                    .checked_add(quantity_units)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "path fill daily consumption overflow",
                        )
                    })?;
                let after_tick = Quantity::from_units(after_tick_raw).map_err(|error| {
                    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
                })?;
                let after_day = Quantity::from_units(after_day_raw).map_err(|error| {
                    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
                })?;
                if after_tick.units() > before_snapshot.tick_budget().units()
                    || after_day.units() > before_snapshot.daily_player_budget().units()
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "price path fill exceeds committed liquidity budgets",
                    ));
                }
                let mut consumed = next_day.tick_consumed().to_vec();
                consumed[tick_index] = after_tick;
                let next_cursor = next_day.tick_cursor().max(
                    u64::from(clock.local_tick())
                        .checked_add(1)
                        .ok_or_else(|| {
                            failure(LiveRuntimeErrorCode::Overflow, "path fill cursor overflow")
                        })?,
                );
                let next_day_version =
                    next_day.state_version().checked_add(1).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "path fill day-state version overflow",
                        )
                    })?;
                if i64::try_from(next_day_version).is_err() {
                    return Err(failure(
                        LiveRuntimeErrorCode::Overflow,
                        "path fill day-state version exceeds signed long",
                    ));
                }
                next_day = next_day
                    .with_progress(
                        after_day,
                        consumed,
                        next_cursor,
                        path_state.impact_state().last_fill_seq(),
                        next_day_version,
                    )
                    .map_err(|error| {
                        failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
                    })?;
                next_snapshot_version = next_snapshot_version.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "path fill snapshot version overflow",
                    )
                })?;
                fill_changed = true;
            }
        }
        let quote_changed = before_snapshot.clean_mark() != path_state.last()
            || before_snapshot.bid() != path_state.bid()
            || before_snapshot.ask() != path_state.ask()
            || before_snapshot.impact_state_hash() != path_state.impact_state().impact_state_hash()
            || before_snapshot.impact_state_version() != path_state.impact_state().state_version();
        if !fill_changed && quote_changed {
            next_snapshot_version = next_snapshot_version.checked_add(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "path snapshot version overflow",
                )
            })?;
        }
        if i64::try_from(next_snapshot_version).is_err() {
            return Err(failure(
                LiveRuntimeErrorCode::Overflow,
                "path snapshot version exceeds signed long",
            ));
        }
        let next_snapshot = LiquiditySnapshot::new(
            before_snapshot.schema_version(),
            before_snapshot.canonical_encoding_version(),
            before_snapshot.instrument_id().to_owned(),
            before_snapshot.tick(),
            before_snapshot.day_id(),
            before_snapshot.generation_id().to_owned(),
            path_state.last(),
            path_state.bid(),
            path_state.ask(),
            before_snapshot.spread_bps(),
            before_snapshot.effective_spread_bps(),
            before_snapshot.lot_size_units(),
            before_snapshot.base_volume_at_open(),
            before_snapshot.tick_budget(),
            before_snapshot.daily_player_budget(),
            next_day.daily_player_consumed(),
            path_state.impact_state().permanent_impact(),
            before_snapshot.temporary_impact_cap_bps(),
            path_state.impact_state().permanent_impact_cap_bps(),
            path_state.impact_state().inventory_pressure_bps(),
            path_state.impact_state().inventory_pressure_cap_bps(),
            path_state.impact_state().state_version(),
            path_state.impact_state().impact_state_hash().to_owned(),
            before_snapshot.liquidity_policy_version(),
            before_snapshot.liquidity_policy_hash().to_owned(),
            before_snapshot.market_base_snapshot_hash().to_owned(),
            before_snapshot.participant_open_input_id().to_owned(),
            before_snapshot.participant_open_input_hash().to_owned(),
            before_snapshot.participant_liquidity_input_id().to_owned(),
            before_snapshot
                .participant_liquidity_input_hash()
                .to_owned(),
            next_snapshot_version,
        )
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        let next = FillStagedCommitMarketStateV1::with_execution(
            next_snapshot,
            next_day,
            path_state.impact_state().clone(),
            before.instrument_status(),
            before.availability(),
            path_state.last(),
        )
        .and_then(|state| state.with_participant_context(before.participant_context().cloned()))
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        sxb_market::validate_market_lane_state_v1(&next).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        lanes.insert(instrument_id.clone(), next);
    }
    if let Some((fill_instrument, _)) = fill {
        if !lanes.contains_key(fill_instrument) {
            return Err(failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                fill_instrument,
            ));
        }
    }
    let lane_set = MarketLaneSetV1::new(lanes)
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
    MarketSessionClockV1::from_lanes_with_closed(lane_set, clock.is_closed())
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
}

fn official_close_failure(error: OfficialCloseErrorV1) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

fn canonical_failure(error: sxb_canonical::CanonicalError) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut value = String::with_capacity(64);
    for byte in digest {
        value.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        value.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    value
}

fn is_lower_hex_64(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn validate_receipt_chain(
    receipts: &BTreeMap<String, LiveMarketAdvanceReceiptV1>,
    clock: &MarketSessionClockV1,
    ledger_tick: u64,
) -> Result<(), LiveRuntimeError> {
    let mut ordered = receipts.values().collect::<Vec<_>>();
    ordered.sort_by_key(|receipt| {
        (
            receipt.from_ledger_tick,
            receipt.from_day_id,
            receipt.from_local_tick,
            receipt.request_id.as_str(),
        )
    });
    let mut previous: Option<&LiveMarketAdvanceReceiptV1> = None;
    for receipt in &ordered {
        let from = (
            receipt.from_ledger_tick,
            receipt.from_day_id,
            receipt.from_local_tick,
        );
        let to = (
            receipt.to_ledger_tick,
            receipt.to_day_id,
            receipt.to_local_tick,
        );
        if from >= to {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "market advance receipt does not move forward",
            ));
        }
        if let Some(previous) = previous {
            let previous_to = (
                previous.to_ledger_tick,
                previous.to_day_id,
                previous.to_local_tick,
            );
            if from < previous_to {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "market advance receipts overlap or are out of order",
                ));
            }
        }
        previous = Some(receipt);
    }
    if let Some(last) = previous {
        let current_local = if clock.is_closed() {
            clock.ticks_per_day()
        } else {
            clock.local_tick()
        };
        let last_to = (last.to_ledger_tick, last.to_day_id, last.to_local_tick);
        if last_to.0 > ledger_tick
            || (last_to.0 == ledger_tick
                && (last_to.1, last_to.2) > (clock.day_id(), current_local))
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "latest market advance receipt is ahead of the committed clock",
            ));
        }
    }
    Ok(())
}

fn apply_official_close_history_bounds(
    history: &OfficialCloseHistoryV1,
    clock: &MarketSessionClockV1,
) -> Result<(), LiveRuntimeError> {
    history
        .validate_against_market_clock(
            clock.day_id(),
            u64::from(clock.local_tick()),
            clock.ticks_per_day(),
            clock.is_closed(),
        )
        .map_err(official_close_failure)
}
