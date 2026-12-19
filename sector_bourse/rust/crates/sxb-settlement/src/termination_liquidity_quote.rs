//! 终止结算流动性报价及其认证、时效和状态证据。
//!
//! 报价绑定公司、标的、账户侧、数量、价格、来源、tick 和父价格/计划哈希。DELAYED、STALE、
//! 不完整或代过期报价只能作为证据存在，不能授权结算；状态和哈希必须由规范字段重新推导。
//!
//! 本模块只保存报价值，不撮合、不执行批次、不写 StateStore，也不调用游戏市场。报价是否可用
//! 仍由执行计划和 termination-store 图闭包联合决定。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, RateBps, RatePpm};

use super::{SettlementError, TerminationSettlementModeV1};

/// 已提交终止流动性报价的稳定状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationLiquidityQuoteStatusV1 {
    /// 报价可能授权结算批次直到其 expiry tick。
    Certified,
    /// 报价存在，但尚不能授权结算。
    Deferred,
    /// 报价证据或执行 generation 已不再当前。
    Stale,
}

impl TerminationLiquidityQuoteStatusV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Certified => "CERTIFIED",
            Self::Deferred => "DEFERRED",
            Self::Stale => "STALE",
        }
    }
}

/// 不可变已提交 permit 用于 post-stop 终止现金结算。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationLiquidityQuoteV1 {
    quote_schema_version: u32,
    quote_id: String,
    idempotency_key: String,
    plan_id: String,
    plan_hash: String,
    account_id: String,
    instrument_id: String,
    termination_event_id: String,
    termination_event_hash: String,
    termination_price_record_id: String,
    record_series_id: String,
    record_version: u32,
    record_hash: String,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: String,
    record_state_generation: u64,
    settlement_game_day: u64,
    state_generation: u64,
    market_evidence_hash: String,
    notional_budget: Money,
    remaining_daily_notional: Money,
    fee_policy_hash: String,
    fee_policy_version: u32,
    settlement_fee_rate: RatePpm,
    fixed_fee: Money,
    explicit_termination_haircut: RateBps,
    settlement_mode: TerminationSettlementModeV1,
    budget_policy_version: u32,
    budget_policy_hash: String,
    liquidity_policy_version: u32,
    liquidity_policy_hash: String,
    expires_at_tick: u64,
    status: TerminationLiquidityQuoteStatusV1,
    reason_code: String,
    quote_hash: String,
}

impl TerminationLiquidityQuoteV1 {
    /// 创建一个完整地已校验 termination-liquidity 报价。
    ///
    /// # 错误
    ///
    /// 无效身份、有符号 64 位整数范围溢出、负 money 值或策略版本违规时返回错误。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        quote_id: String,
        idempotency_key: String,
        plan_id: String,
        plan_hash: String,
        account_id: String,
        instrument_id: String,
        termination_event_id: String,
        termination_event_hash: String,
        termination_price_record_id: String,
        record_series_id: String,
        record_version: u32,
        record_hash: String,
        game_day: u64,
        collection_end_game_day: u64,
        sample_window_hash: String,
        record_state_generation: u64,
        settlement_game_day: u64,
        state_generation: u64,
        market_evidence_hash: String,
        notional_budget: Money,
        remaining_daily_notional: Money,
        fee_policy_hash: String,
        fee_policy_version: u32,
        settlement_fee_rate: RatePpm,
        fixed_fee: Money,
        explicit_termination_haircut: RateBps,
        settlement_mode: TerminationSettlementModeV1,
        budget_policy_version: u32,
        budget_policy_hash: String,
        liquidity_policy_version: u32,
        liquidity_policy_hash: String,
        expires_at_tick: u64,
        status: TerminationLiquidityQuoteStatusV1,
        reason_code: String,
    ) -> Result<Self, SettlementError> {
        if record_version == 0
            || record_version > i32::MAX as u32
            || game_day > i64::MAX as u64
            || collection_end_game_day < game_day
            || collection_end_game_day > i64::MAX as u64
            || record_state_generation > i64::MAX as u64
            || settlement_game_day > i64::MAX as u64
            || state_generation > i64::MAX as u64
            || expires_at_tick > i64::MAX as u64
            || fee_policy_version == 0
            || fee_policy_version > i32::MAX as u32
            || budget_policy_version == 0
            || budget_policy_version > i32::MAX as u32
            || liquidity_policy_version == 0
            || liquidity_policy_version > i32::MAX as u32
            || notional_budget.is_negative()
            || remaining_daily_notional.is_negative()
            || fixed_fee.is_negative()
        {
            return Err(SettlementError::new(
                "termination quote versions, days, boundaries, or money values are invalid",
            ));
        }
        let mut quote = Self {
            quote_schema_version: 1,
            quote_id: require_identifier(quote_id, "quote_id", 160)?,
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            plan_hash: require_hash(plan_hash, "plan_hash")?,
            account_id: require_identifier(account_id, "account_id", 64)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            termination_event_hash: require_hash(termination_event_hash, "termination_event_hash")?,
            termination_price_record_id: require_identifier(
                termination_price_record_id,
                "termination_price_record_id",
                160,
            )?,
            record_series_id: require_identifier(record_series_id, "record_series_id", 160)?,
            record_version,
            record_hash: require_hash(record_hash, "record_hash")?,
            game_day,
            collection_end_game_day,
            sample_window_hash: require_hash(sample_window_hash, "sample_window_hash")?,
            record_state_generation,
            settlement_game_day,
            state_generation,
            market_evidence_hash: require_hash(market_evidence_hash, "market_evidence_hash")?,
            notional_budget,
            remaining_daily_notional,
            fee_policy_hash: require_hash(fee_policy_hash, "fee_policy_hash")?,
            fee_policy_version,
            settlement_fee_rate,
            fixed_fee,
            explicit_termination_haircut,
            settlement_mode,
            budget_policy_version,
            budget_policy_hash: require_hash(budget_policy_hash, "budget_policy_hash")?,
            liquidity_policy_version,
            liquidity_policy_hash: require_hash(liquidity_policy_hash, "liquidity_policy_hash")?,
            expires_at_tick,
            status,
            reason_code: require_identifier(reason_code, "reason_code", 64)?,
            quote_hash: String::new(),
        };
        quote.quote_hash = quote.compute_hash()?;
        Ok(quote)
    }

    /// 重新计算规范完整报价哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    /// 返回报价 schema 版本。
    #[must_use]
    pub const fn quote_schema_version(&self) -> u32 {
        self.quote_schema_version
    }

    /// 返回稳定报价身份。
    #[must_use]
    pub fn quote_id(&self) -> &str {
        &self.quote_id
    }

    /// 返回稳定报价幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回绑定计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回绑定计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 返回所属账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回股票标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回绑定终止事件身份。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回绑定终止事件哈希。
    #[must_use]
    pub fn termination_event_hash(&self) -> &str {
        &self.termination_event_hash
    }

    /// 返回绑定 price-record 身份。
    #[must_use]
    pub fn termination_price_record_id(&self) -> &str {
        &self.termination_price_record_id
    }

    /// 返回绑定 price-record series 身份。
    #[must_use]
    pub fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    /// 返回绑定 price-record 版本。
    #[must_use]
    pub const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回绑定价格-记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回定价截止游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回最终 sample-collection 游戏日。
    #[must_use]
    pub const fn collection_end_game_day(&self) -> u64 {
        self.collection_end_game_day
    }

    /// 返回绑定 sample-window 哈希。
    #[must_use]
    pub fn sample_window_hash(&self) -> &str {
        &self.sample_window_hash
    }

    /// 返回 historical price-record 代。
    #[must_use]
    pub const fn record_state_generation(&self) -> u64 {
        self.record_state_generation
    }

    /// 返回结算游戏日。
    #[must_use]
    pub const fn settlement_game_day(&self) -> u64 {
        self.settlement_game_day
    }

    /// 返回执行代。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回已提交市场-证据哈希。
    #[must_use]
    pub fn market_evidence_hash(&self) -> &str {
        &self.market_evidence_hash
    }

    /// 返回 per-batch 名义金额预算。
    #[must_use]
    pub const fn notional_budget(&self) -> Money {
        self.notional_budget
    }

    /// 返回剩余每日名义金额预算。
    #[must_use]
    pub const fn remaining_daily_notional(&self) -> Money {
        self.remaining_daily_notional
    }

    /// 返回绑定费用-策略哈希。
    #[must_use]
    pub fn fee_policy_hash(&self) -> &str {
        &self.fee_policy_hash
    }

    /// 返回绑定 fee-policy 版本。
    #[must_use]
    pub const fn fee_policy_version(&self) -> u32 {
        self.fee_policy_version
    }

    /// 返回 proportional 结算费用利率。
    #[must_use]
    pub const fn settlement_fee_rate(&self) -> RatePpm {
        self.settlement_fee_rate
    }

    /// 返回 per-batch 固定费用。
    #[must_use]
    pub const fn fixed_fee(&self) -> Money {
        self.fixed_fee
    }

    /// 返回显式终止 haircut。
    #[must_use]
    pub const fn explicit_termination_haircut(&self) -> RateBps {
        self.explicit_termination_haircut
    }

    /// 返回结算模式。
    #[must_use]
    pub const fn settlement_mode(&self) -> TerminationSettlementModeV1 {
        self.settlement_mode
    }

    /// 返回 budget-policy 版本。
    #[must_use]
    pub const fn budget_policy_version(&self) -> u32 {
        self.budget_policy_version
    }

    /// 返回预算-策略哈希。
    #[must_use]
    pub fn budget_policy_hash(&self) -> &str {
        &self.budget_policy_hash
    }

    /// 返回 liquidity-policy 版本。
    #[must_use]
    pub const fn liquidity_policy_version(&self) -> u32 {
        self.liquidity_policy_version
    }

    /// 返回流动性-策略哈希。
    #[must_use]
    pub fn liquidity_policy_hash(&self) -> &str {
        &self.liquidity_policy_hash
    }

    /// 返回 inclusive 执行 expiry tick。
    #[must_use]
    pub const fn expires_at_tick(&self) -> u64 {
        self.expires_at_tick
    }

    /// 返回结构化报价状态。
    #[must_use]
    pub const fn status(&self) -> TerminationLiquidityQuoteStatusV1 {
        self.status
    }

    /// 返回稳定报价原因代码。
    #[must_use]
    pub fn reason_code(&self) -> &str {
        &self.reason_code
    }

    /// 返回规范完整报价哈希。
    #[must_use]
    pub fn quote_hash(&self) -> &str {
        &self.quote_hash
    }

    /// 判断此报价 authorizes 执行在提供 tick。
    #[must_use]
    pub const fn usable_at(&self, tick: u64) -> bool {
        matches!(self.status, TerminationLiquidityQuoteStatusV1::Certified)
            && tick <= self.expires_at_tick
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer("sector_bourse.termination-liquidity-quote/v1")?;
        text(&mut writer, &self.quote_schema_version.to_string())?;
        text(&mut writer, &self.quote_id)?;
        text(&mut writer, &self.idempotency_key)?;
        text(&mut writer, &self.plan_id)?;
        text(&mut writer, &self.plan_hash)?;
        text(&mut writer, &self.account_id)?;
        text(&mut writer, &self.instrument_id)?;
        text(&mut writer, &self.termination_event_id)?;
        text(&mut writer, &self.termination_event_hash)?;
        text(&mut writer, &self.termination_price_record_id)?;
        text(&mut writer, &self.record_series_id)?;
        text(&mut writer, &self.record_version.to_string())?;
        text(&mut writer, &self.record_hash)?;
        text(&mut writer, &self.game_day.to_string())?;
        text(&mut writer, &self.collection_end_game_day.to_string())?;
        text(&mut writer, &self.sample_window_hash)?;
        text(&mut writer, &self.record_state_generation.to_string())?;
        text(&mut writer, &self.settlement_game_day.to_string())?;
        text(&mut writer, &self.state_generation.to_string())?;
        text(&mut writer, &self.market_evidence_hash)?;
        text(&mut writer, &self.notional_budget.minor_units().to_string())?;
        text(
            &mut writer,
            &self.remaining_daily_notional.minor_units().to_string(),
        )?;
        text(&mut writer, &self.fee_policy_hash)?;
        text(&mut writer, &self.fee_policy_version.to_string())?;
        text(&mut writer, &self.settlement_fee_rate.ppm().to_string())?;
        text(&mut writer, &self.fixed_fee.minor_units().to_string())?;
        text(
            &mut writer,
            &self.explicit_termination_haircut.minor_units().to_string(),
        )?;
        text(&mut writer, self.settlement_mode.persisted_name())?;
        text(&mut writer, &self.budget_policy_version.to_string())?;
        text(&mut writer, &self.budget_policy_hash)?;
        text(&mut writer, &self.liquidity_policy_version.to_string())?;
        text(&mut writer, &self.liquidity_policy_hash)?;
        text(&mut writer, &self.expires_at_tick.to_string())?;
        text(&mut writer, self.status.persisted_name())?;
        text(&mut writer, &self.reason_code)?;
        Ok(writer.finish_hex())
    }
}

fn writer(domain: &str) -> Result<CanonicalWriter, SettlementError> {
    CanonicalWriter::new(domain).map_err(|failure| SettlementError::new(failure.to_string()))
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(failure.to_string()))
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, SettlementError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        )));
    }
    Ok(value)
}
