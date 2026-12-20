//! 单一已提交市场所有者：时钟、策略、全局刻度、推进回执与官方收盘历史。

use crate::live_market_price_history::LiveMarketPriceHistoryV1;
use crate::official_close::{OfficialCloseErrorV1, OfficialCloseHistoryV1};
use crate::{LiveRuntimeError, LiveRuntimeErrorCode};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_market::{
    FillImpactTransitionPolicyV1, LiquiditySnapshot, MarketClockAdvanceRequestV1,
    MarketClockAdvanceStatusV1, MarketClockAdvanceV1, MarketClockBackwardPolicyV1,
    MarketClockMultiDayPolicyV1, MarketClockPolicyV1, MarketClockTargetV1, MarketDayOpenFactsV1,
    MarketLaneImpactInputV1, MarketSessionClockV1,
};
use sxb_types::{GenerationId, OrderSide, Quantity, RateBps};

const MARKET_STATE_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_COMMIT_V1";
const MARKET_STATE_HASH_VERSION: u32 = 2;
const LEGACY_MARKET_STATE_HASH_VERSION: u32 = 1;
const PARTICIPANT_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_FILL_PARTICIPANT_V1";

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
    result_json: String,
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
        result_json: String,
    ) -> Result<Self, LiveRuntimeError> {
        if request_id.is_empty() || !is_lower_hex_64(&request_hash) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "market advance receipt request identity is invalid",
            ));
        }
        let result_hash = sha256_hex(result_json.as_bytes());
        let value = Self {
            request_id,
            request_hash,
            from_day_id,
            from_local_tick,
            from_ledger_tick,
            to_day_id,
            to_local_tick,
            to_ledger_tick,
            result_json,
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

    /// 返回已提交结果 JSON。
    #[must_use]
    pub fn result_json(&self) -> &str {
        &self.result_json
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
            || self.result_hash != sha256_hex(self.result_json.as_bytes())
            || serde_json::from_str::<serde_json::Value>(&self.result_json)
                .ok()
                .and_then(|value| value.as_object().cloned())
                .is_none()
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
        let lane = self
            .clock
            .lanes()
            .current_market_state(instrument_id)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, instrument_id))?;
        let sequence = lane
            .day_state()
            .last_committed_fill_seq()
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact sequence overflow"))?;
        let version = lane
            .impact_state()
            .state_version()
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact version overflow"))?;
        let hash = derive_fill_participant_hash(
            self.clock.generation_id(),
            instrument_id,
            "preview",
            "preview",
            "preview",
            side,
            quantity,
            self.clock.day_id(),
            u64::from(self.clock.local_tick()),
            self.ledger_tick,
        )?;
        self.impact_policy
            .project(
                lane.impact_state(),
                side,
                quantity,
                lane.snapshot().base_volume_at_open(),
                hash,
                "preview".to_owned(),
                u64::from(self.clock.local_tick()),
                sequence,
                RateBps::default(),
                version,
            )
            .map(|projection| projection.execution_impact())
            .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
    }
}

/// 一笔成交对应的策略投影和待提交影响输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveFillImpactProjectionV1 {
    execution_impact: RateBps,
    input: MarketLaneImpactInputV1,
}

impl LiveFillImpactProjectionV1 {
    /// 返回成交价格使用的有效临时冲击。
    #[must_use]
    pub const fn execution_impact(&self) -> RateBps {
        self.execution_impact
    }

    /// 返回待应用到同持仓时钟的完整影响输入。
    #[must_use]
    pub const fn input(&self) -> &MarketLaneImpactInputV1 {
        &self.input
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
    state_hash: String,
}

impl LiveMarketStateV1 {
    /// 构造市场所有者并记录初始已提交市场通道样本。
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
        let mut value = Self {
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            state_hash: String::new(),
        };
        value.validate_domain_inputs()?;
        value.record_current_price_history()?;
        value.refresh_hash_without_recording()?;
        Ok(value)
    }

    /// 使用已校验的完整价格历史恢复市场所有者。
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
        let mut value = Self {
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history,
            state_hash: String::new(),
        };
        value.validate_domain_inputs()?;
        value
            .price_history
            .validate_against_market(value.view())
            .map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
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
        let mut value = Self {
            clock,
            impact_policy,
            ledger_tick,
            receipts,
            official_close_history,
            price_history: self.price_history.clone(),
            state_hash: String::new(),
        };
        value.validate_domain_inputs()?;
        value.record_current_price_history()?;
        value.refresh_hash_without_recording()?;
        Ok(value)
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
        self.state_hash = self.compute_state_hash(MARKET_STATE_HASH_VERSION)?;
        Ok(())
    }

    /// 复核当前哈希与重算结果一致。
    pub fn validate(&self) -> Result<(), LiveRuntimeError> {
        if self.compute_state_hash(MARKET_STATE_HASH_VERSION)? != self.state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "live market committed hash does not re-derive",
            ));
        }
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

    pub(crate) fn compute_legacy_v1_hash(&self) -> Result<String, LiveRuntimeError> {
        self.compute_state_hash(LEGACY_MARKET_STATE_HASH_VERSION)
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

    /// 认证指定完整交易日的官方收盘。
    pub fn certify_official_close_day(&mut self, day_id: u64) -> Result<usize, LiveRuntimeError> {
        let certified = self
            .official_close_history
            .certify_day(day_id, self.clock.ticks_per_day())
            .map_err(official_close_failure)?;
        self.refresh_hash()?;
        Ok(certified)
    }

    /// 按唯一策略投影一笔已决定成交的影响。
    #[allow(clippy::too_many_arguments)]
    pub fn project_fill_impact(
        &self,
        instrument_id: &str,
        account_id: &str,
        order_id: &str,
        fill_id: &str,
        side: OrderSide,
        quantity: Quantity,
    ) -> Result<LiveFillImpactProjectionV1, LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot project a fill on a closed market day",
            ));
        }
        let lane = self
            .clock
            .lanes()
            .current_market_state(instrument_id)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, instrument_id))?;
        let fill_sequence = lane
            .day_state()
            .last_committed_fill_seq()
            .checked_add(1)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "lane fill sequence overflow",
                )
            })?;
        let participant_hash = derive_fill_participant_hash(
            self.clock.generation_id(),
            instrument_id,
            account_id,
            order_id,
            fill_id,
            side,
            quantity,
            self.clock.day_id(),
            u64::from(self.clock.local_tick()),
            self.ledger_tick,
        )?;
        let next_version = lane
            .impact_state()
            .state_version()
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact version overflow"))?;
        let projection = self
            .impact_policy
            .project(
                lane.impact_state(),
                side,
                quantity,
                lane.snapshot().base_volume_at_open(),
                participant_hash.clone(),
                fill_id.to_owned(),
                u64::from(self.clock.local_tick()),
                fill_sequence,
                RateBps::default(),
                next_version,
            )
            .map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
        let input = MarketLaneImpactInputV1::new(
            instrument_id.to_owned(),
            fill_id.to_owned(),
            fill_sequence,
            participant_hash,
            side,
            quantity,
            RateBps::default(),
            self.impact_policy.clone(),
        )
        .map_err(|error| failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        Ok(LiveFillImpactProjectionV1 {
            execution_impact: projection.execution_impact(),
            input,
        })
    }

    /// 在当前可执行位置应用一笔成交影响，不推进时钟。
    pub fn apply_fill_impact(
        &mut self,
        input: MarketLaneImpactInputV1,
    ) -> Result<(), LiveRuntimeError> {
        if self.clock.is_closed() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "cannot apply impacts to a closed market day",
            ));
        }
        let target = self.clock.position();
        let mut request = MarketClockAdvanceRequestV1::new(
            target,
            MarketClockPolicyV1::new(
                MarketClockBackwardPolicyV1::Reject,
                MarketClockMultiDayPolicyV1::Reject,
            ),
        );
        request.push_impacts(target, std::iter::once(input));
        let result = self.clock.advance(&request).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        if result.status() != MarketClockAdvanceStatusV1::Advanced {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "fill impact did not advance the market lane state",
            ));
        }
        self.clock = result.into_state();
        self.refresh_hash()
    }

    /// 在同一日内推进下一个刻度。
    pub fn advance_next_tick(&mut self) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let next_tick =
            self.clock.local_tick().checked_add(1).ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "market local tick overflow")
            })?;
        let target = MarketClockTargetV1::new(self.clock.day_id(), next_tick).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        let result = self
            .clock
            .advance(&MarketClockAdvanceRequestV1::new(
                target,
                MarketClockPolicyV1::strict(),
            ))
            .map_err(|error| {
                failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
        self.clock = result.state().clone();
        self.refresh_hash()?;
        Ok(result)
    }

    /// 显式闭市，不自动打开下一日。
    pub fn close_day(&mut self) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let result = self.clock.close_day().map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        self.clock = result.state().clone();
        self.refresh_hash()?;
        Ok(result)
    }

    /// 使用完整原始日开事实打开下一交易日。
    pub fn open_next_day(
        &mut self,
        facts: MarketDayOpenFactsV1,
    ) -> Result<MarketClockAdvanceV1, LiveRuntimeError> {
        let result = self.clock.open_next_day(facts).map_err(|error| {
            failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
        })?;
        self.clock = result.state().clone();
        self.refresh_hash()?;
        Ok(result)
    }

    /// 进入新的可执行刻度后递增全局账本刻度。
    pub fn advance_ledger_tick(&mut self) -> Result<u64, LiveRuntimeError> {
        self.ledger_tick = self
            .ledger_tick
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "ledger tick overflow"))?;
        self.refresh_hash()?;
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
        receipt.validate()?;
        if let Some(existing) = self.receipts.get(receipt.request_id()) {
            if existing.request_hash() != receipt.request_hash() {
                return Err(failure(
                    LiveRuntimeErrorCode::IdempotencyConflict,
                    "market advance requestId was reused with another payload",
                ));
            }
            return Ok(());
        }
        self.receipts
            .insert(receipt.request_id().to_owned(), receipt);
        self.refresh_hash()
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
        if version >= MARKET_STATE_HASH_VERSION {
            writer
                .hash_reference("priceHistory", self.price_history.state_hash())
                .map_err(canonical_failure)?;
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

fn official_close_failure(error: OfficialCloseErrorV1) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

#[allow(clippy::too_many_arguments)]
fn derive_fill_participant_hash(
    generation_id: GenerationId,
    instrument_id: &str,
    account_id: &str,
    order_id: &str,
    fill_id: &str,
    side: OrderSide,
    quantity: Quantity,
    day_id: u64,
    local_tick: u64,
    ledger_tick: u64,
) -> Result<String, LiveRuntimeError> {
    let day_id = checked_i64(day_id, "dayId")?;
    let local_tick = checked_i64(local_tick, "localTick")?;
    let ledger_tick = checked_i64(ledger_tick, "ledgerTick")?;
    let mut writer = CanonicalWriter::new(PARTICIPANT_HASH_DOMAIN)
        .map_err(|e| failure(LiveRuntimeErrorCode::InvalidMarketState, e.to_string()))?;
    writer.text("generationId").map_err(canonical_failure)?;
    writer
        .text(&generation_id.to_string())
        .map_err(canonical_failure)?;
    writer.text("instrumentId").map_err(canonical_failure)?;
    writer.text(instrument_id).map_err(canonical_failure)?;
    writer.text("accountId").map_err(canonical_failure)?;
    writer.text(account_id).map_err(canonical_failure)?;
    writer.text("orderId").map_err(canonical_failure)?;
    writer.text(order_id).map_err(canonical_failure)?;
    writer.text("fillId").map_err(canonical_failure)?;
    writer.text(fill_id).map_err(canonical_failure)?;
    writer.text("side").map_err(canonical_failure)?;
    writer
        .text(side.persisted_name())
        .map_err(canonical_failure)?;
    writer
        .signed_long("quantity", quantity.units())
        .map_err(canonical_failure)?;
    writer
        .signed_long("dayId", day_id)
        .map_err(canonical_failure)?;
    writer
        .signed_long("localTick", local_tick)
        .map_err(canonical_failure)?;
    writer
        .signed_long("ledgerTick", ledger_tick)
        .map_err(canonical_failure)?;
    Ok(writer.finish_hex())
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
