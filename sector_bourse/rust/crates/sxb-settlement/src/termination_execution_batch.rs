//! 已提交现金终止执行批次及其报价、计划、队列和数量守恒证据。
//!
//! 批次绑定稳定批次身份、账户、标的、报价引用、执行价格、数量、费用和终态；构造与解码要求
//! 父报价/计划状态有效、batch sequence 唯一、数量不超过队列余量，并重新推导规范哈希。
//!
//! 本模块只保存不可变批次，不发布队列、不生成现金流、不修改账本，也不访问持久化。批次必须由
//! termination-store 快照和图闭包再次计数，防止悬空或重复引用。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, Price, Quantity};

use super::termination_identity::{
    termination_batch_identity_hash as compute_batch_identity, TerminationBatchIdentityPartsV1,
};
use super::{
    SettlementError, TerminationExecutionPlanRefV1, TerminationExecutionPlanStatusV1,
    TerminationLiquidityQuoteStatusV1, TerminationLiquidityQuoteV1,
};

/// 窄已认证报价投影已消耗由 一个执行批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationBatchQuoteRefV1 {
    quote_id: String,
    quote_hash: String,
    plan_id: String,
    plan_hash: String,
    account_id: String,
    instrument_id: String,
    termination_event_id: String,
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
}

impl TerminationBatchQuoteRefV1 {
    /// 创建一个已认证报价投影。
    ///
    /// # 错误
    ///
    /// 出错时返回错误用于无效 identifiers 或哈希。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        quote_id: String,
        quote_hash: String,
        plan_id: String,
        plan_hash: String,
        account_id: String,
        instrument_id: String,
        termination_event_id: String,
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
    ) -> Result<Self, SettlementError> {
        if record_version == 0
            || record_version > i32::MAX as u32
            || game_day > i64::MAX as u64
            || collection_end_game_day > i64::MAX as u64
            || record_state_generation > i64::MAX as u64
            || settlement_game_day > i64::MAX as u64
            || state_generation > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "batch quote versions or days exceed Java-compatible ranges",
            ));
        }
        Ok(Self {
            quote_id: require_identifier(quote_id, "quote_id", 160)?,
            quote_hash: require_hash(quote_hash, "quote_hash")?,
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            plan_hash: require_hash(plan_hash, "plan_hash")?,
            account_id: require_identifier(account_id, "account_id", 64)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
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
        })
    }

    /// 从已认证流动性报价构造窄化批次报价引用。
    pub fn from_quote(quote: &TerminationLiquidityQuoteV1) -> Result<Self, SettlementError> {
        if quote.status() != TerminationLiquidityQuoteStatusV1::Certified {
            return Err(SettlementError::new(
                "execution batch requires a certified quote",
            ));
        }
        Self::new(
            quote.quote_id().to_owned(),
            quote.quote_hash().to_owned(),
            quote.plan_id().to_owned(),
            quote.plan_hash().to_owned(),
            quote.account_id().to_owned(),
            quote.instrument_id().to_owned(),
            quote.termination_event_id().to_owned(),
            quote.termination_price_record_id().to_owned(),
            quote.record_series_id().to_owned(),
            quote.record_version(),
            quote.record_hash().to_owned(),
            quote.game_day(),
            quote.collection_end_game_day(),
            quote.sample_window_hash().to_owned(),
            quote.record_state_generation(),
            quote.settlement_game_day(),
            quote.state_generation(),
            quote.market_evidence_hash().to_owned(),
        )
    }

    /// 返回报价身份。
    #[must_use]
    pub fn quote_id(&self) -> &str {
        &self.quote_id
    }

    /// 返回报价哈希。
    #[must_use]
    pub fn quote_hash(&self) -> &str {
        &self.quote_hash
    }

    /// 返回计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回终止事件身份。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回 price-record 身份。
    #[must_use]
    pub fn termination_price_record_id(&self) -> &str {
        &self.termination_price_record_id
    }

    pub(crate) fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    pub(crate) const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回价格-记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回报价定价截止日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    pub(crate) const fn collection_end_game_day(&self) -> u64 {
        self.collection_end_game_day
    }

    pub(crate) fn sample_window_hash(&self) -> &str {
        &self.sample_window_hash
    }

    pub(crate) const fn record_state_generation(&self) -> u64 {
        self.record_state_generation
    }

    /// 返回报价结算日。
    #[must_use]
    pub const fn settlement_game_day(&self) -> u64 {
        self.settlement_game_day
    }

    /// 返回报价执行代。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回报价市场-证据哈希。
    #[must_use]
    pub fn market_evidence_hash(&self) -> &str {
        &self.market_evidence_hash
    }
}

/// 终止执行批次的稳定状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationExecutionBatchStatusV1 {
    /// 批次与结算现金流都已且仅已提交一次。
    Committed,
}

impl TerminationExecutionBatchStatusV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Committed => "COMMITTED",
        }
    }
}

/// 不可变已提交执行批次用于一个终止队列。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationExecutionBatchV1 {
    batch_id: String,
    plan: TerminationExecutionPlanRefV1,
    quote: TerminationBatchQuoteRefV1,
    account_id: String,
    batch_sequence: u32,
    settlement_game_day: u64,
    state_generation: u64,
    market_evidence_hash: String,
    termination_batch_identity_hash: String,
    batch_quantity: Quantity,
    batch_notional: Money,
    reference_price: Price,
    cashflow_version: u32,
    cashflow_payload_hash: String,
    settlement_cashflow_id: String,
    ledger_transaction_id: String,
    idempotency_key: String,
    status: TerminationExecutionBatchStatusV1,
    batch_hash: String,
}

impl TerminationExecutionBatchV1 {
    /// 创建一个已提交执行批次。
    ///
    /// # 错误
    ///
    /// 计划、报价或账户身份，算术、哈希或状态无法闭合时返回错误。
    /// 关闭。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        batch_id: String,
        plan: TerminationExecutionPlanRefV1,
        quote: TerminationBatchQuoteRefV1,
        account_id: String,
        batch_sequence: u32,
        settlement_game_day: u64,
        state_generation: u64,
        market_evidence_hash: String,
        termination_batch_identity_hash: String,
        batch_quantity: Quantity,
        batch_notional: Money,
        reference_price: Price,
        cashflow_version: u32,
        cashflow_payload_hash: String,
        settlement_cashflow_id: String,
        ledger_transaction_id: String,
        idempotency_key: String,
        status: TerminationExecutionBatchStatusV1,
    ) -> Result<Self, SettlementError> {
        if plan.status() != TerminationExecutionPlanStatusV1::Issued
            || quote.plan_id() != plan.plan_id()
            || quote.plan_hash() != plan.plan_hash()
            || quote.account_id() != account_id
            || quote.instrument_id() != plan.instrument_id()
            || quote.termination_event_id() != plan.termination_event_id()
            || quote.termination_price_record_id() != plan.termination_price_record_id()
            || quote.record_hash() != plan.record_hash()
            || quote.game_day() != plan.game_day()
            || quote.settlement_game_day() != settlement_game_day
            || quote.state_generation() != state_generation
            || quote.market_evidence_hash() != market_evidence_hash
        {
            return Err(SettlementError::new("execution batch quote does not close"));
        }
        if batch_sequence == 0
            || batch_sequence > i32::MAX as u32
            || cashflow_version == 0
            || cashflow_version > i32::MAX as u32
            || settlement_game_day > i64::MAX as u64
            || state_generation > i64::MAX as u64
            || batch_quantity.units() <= 0
            || batch_notional.minor_units() <= 0
            || batch_quantity.units().checked_mul(reference_price.raw())
                != Some(batch_notional.minor_units())
        {
            return Err(SettlementError::new(
                "batch sequence, quantity, notional, or version is invalid",
            ));
        }
        if status != TerminationExecutionBatchStatusV1::Committed {
            return Err(SettlementError::new("execution batch must be committed"));
        }
        let expected_identity = compute_batch_identity(&TerminationBatchIdentityPartsV1 {
            plan_id: plan.plan_id(),
            plan_hash: plan.plan_hash(),
            account_id: &account_id,
            batch_sequence,
            record_id: quote.termination_price_record_id(),
            record_series_id: quote.record_series_id(),
            record_version: quote.record_version(),
            record_hash: quote.record_hash(),
            game_day: quote.game_day(),
            collection_end_game_day: quote.collection_end_game_day(),
            sample_window_hash: quote.sample_window_hash(),
            record_state_generation: quote.record_state_generation(),
            state_generation,
            market_evidence_hash: quote.market_evidence_hash(),
        })?;
        if expected_identity != termination_batch_identity_hash {
            return Err(SettlementError::new(
                "execution batch termination identity hash mismatch",
            ));
        }
        let mut batch = Self {
            batch_id: require_identifier(batch_id, "batch_id", 160)?,
            plan,
            quote,
            account_id: require_identifier(account_id, "account_id", 64)?,
            batch_sequence,
            settlement_game_day,
            state_generation,
            market_evidence_hash: require_hash(market_evidence_hash, "market_evidence_hash")?,
            termination_batch_identity_hash: require_hash(
                termination_batch_identity_hash,
                "termination_batch_identity_hash",
            )?,
            batch_quantity,
            batch_notional,
            reference_price,
            cashflow_version,
            cashflow_payload_hash: require_hash(cashflow_payload_hash, "cashflow_payload_hash")?,
            settlement_cashflow_id: require_identifier(
                settlement_cashflow_id,
                "settlement_cashflow_id",
                160,
            )?,
            ledger_transaction_id: require_identifier(
                ledger_transaction_id,
                "ledger_transaction_id",
                128,
            )?,
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            status,
            batch_hash: String::new(),
        };
        batch.batch_hash = batch.compute_hash()?;
        Ok(batch)
    }

    /// 返回批次身份。
    #[must_use]
    pub fn batch_id(&self) -> &str {
        &self.batch_id
    }

    /// 返回已签发计划引用。
    #[must_use]
    pub const fn plan(&self) -> &TerminationExecutionPlanRefV1 {
        &self.plan
    }

    /// 返回报价身份。
    #[must_use]
    pub fn quote_id(&self) -> &str {
        self.quote.quote_id()
    }

    /// 返回报价哈希。
    #[must_use]
    pub fn quote_hash(&self) -> &str {
        self.quote.quote_hash()
    }

    /// 返回所属账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回 queue-local 批次序列。
    #[must_use]
    pub const fn batch_sequence(&self) -> u32 {
        self.batch_sequence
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

    /// 返回市场-证据哈希。
    #[must_use]
    pub fn market_evidence_hash(&self) -> &str {
        &self.market_evidence_hash
    }

    /// 返回完整 termination-batch 身份哈希。
    #[must_use]
    pub fn termination_batch_identity_hash(&self) -> &str {
        &self.termination_batch_identity_hash
    }

    /// 返回已结算批次数量。
    #[must_use]
    pub const fn batch_quantity(&self) -> Quantity {
        self.batch_quantity
    }

    /// 返回 gross 批次名义金额。
    #[must_use]
    pub const fn batch_notional(&self) -> Money {
        self.batch_notional
    }

    /// 返回已认证引用价格。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回现金流版本。
    #[must_use]
    pub const fn cashflow_version(&self) -> u32 {
        self.cashflow_version
    }

    /// 返回现金流载荷哈希。
    #[must_use]
    pub fn cashflow_payload_hash(&self) -> &str {
        &self.cashflow_payload_hash
    }

    /// 返回结算现金流身份。
    #[must_use]
    pub fn settlement_cashflow_id(&self) -> &str {
        &self.settlement_cashflow_id
    }

    /// 返回账本交易身份。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> &str {
        &self.ledger_transaction_id
    }

    /// 返回稳定批次幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回已提交状态。
    #[must_use]
    pub const fn status(&self) -> TerminationExecutionBatchStatusV1 {
        self.status
    }

    /// 返回规范批次哈希。
    #[must_use]
    pub fn batch_hash(&self) -> &str {
        &self.batch_hash
    }

    /// 重新计算规范批次哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    /// 从已持久化字段重新计算批次哈希，并在计算前校验标识和数量范围。
    #[allow(clippy::too_many_arguments)]
    pub fn recompute_hash_from_fields(
        batch_id: String,
        plan_id: String,
        plan_hash: String,
        quote_id: String,
        quote_hash: String,
        account_id: String,
        batch_sequence: u32,
        settlement_game_day: u64,
        state_generation: u64,
        market_evidence_hash: String,
        termination_batch_identity_hash: String,
        batch_quantity_units: i64,
        batch_notional_minor_units: i64,
        reference_price_raw: i64,
        cashflow_version: u32,
        cashflow_payload_hash: String,
        settlement_cashflow_id: String,
        ledger_transaction_id: String,
        idempotency_key: String,
        status: TerminationExecutionBatchStatusV1,
    ) -> Result<String, SettlementError> {
        if batch_sequence == 0
            || batch_sequence > i32::MAX as u32
            || settlement_game_day > i64::MAX as u64
            || state_generation > i64::MAX as u64
            || cashflow_version == 0
            || cashflow_version > i32::MAX as u32
            || batch_quantity_units <= 0
            || batch_notional_minor_units <= 0
            || reference_price_raw <= 0
            || batch_quantity_units.checked_mul(reference_price_raw)
                != Some(batch_notional_minor_units)
        {
            return Err(SettlementError::new(
                "execution batch hash fields are outside their valid ranges",
            ));
        }
        let batch_id = require_identifier(batch_id, "batch_id", 160)?;
        let plan_id = require_identifier(plan_id, "plan_id", 160)?;
        let plan_hash = require_hash(plan_hash, "plan_hash")?;
        let quote_id = require_identifier(quote_id, "quote_id", 160)?;
        let quote_hash = require_hash(quote_hash, "quote_hash")?;
        let account_id = require_identifier(account_id, "account_id", 64)?;
        let market_evidence_hash = require_hash(market_evidence_hash, "market_evidence_hash")?;
        let termination_batch_identity_hash = require_hash(
            termination_batch_identity_hash,
            "termination_batch_identity_hash",
        )?;
        let cashflow_payload_hash = require_hash(cashflow_payload_hash, "cashflow_payload_hash")?;
        let settlement_cashflow_id =
            require_identifier(settlement_cashflow_id, "settlement_cashflow_id", 160)?;
        let ledger_transaction_id =
            require_identifier(ledger_transaction_id, "ledger_transaction_id", 128)?;
        let idempotency_key = require_identifier(idempotency_key, "idempotency_key", 256)?;
        batch_hash_from_parts(
            &batch_id,
            &plan_id,
            &plan_hash,
            &quote_id,
            &quote_hash,
            &account_id,
            batch_sequence,
            settlement_game_day,
            state_generation,
            &market_evidence_hash,
            &termination_batch_identity_hash,
            batch_quantity_units,
            batch_notional_minor_units,
            reference_price_raw,
            cashflow_version,
            &cashflow_payload_hash,
            &settlement_cashflow_id,
            &ledger_transaction_id,
            &idempotency_key,
            status,
        )
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        batch_hash_from_parts(
            &self.batch_id,
            self.plan.plan_id(),
            self.plan.plan_hash(),
            self.quote.quote_id(),
            self.quote.quote_hash(),
            &self.account_id,
            self.batch_sequence,
            self.settlement_game_day,
            self.state_generation,
            &self.market_evidence_hash,
            &self.termination_batch_identity_hash,
            self.batch_quantity.units(),
            self.batch_notional.minor_units(),
            self.reference_price.raw(),
            self.cashflow_version,
            &self.cashflow_payload_hash,
            &self.settlement_cashflow_id,
            &self.ledger_transaction_id,
            &self.idempotency_key,
            self.status,
        )
    }
}

#[allow(clippy::too_many_arguments)]
fn batch_hash_from_parts(
    batch_id: &str,
    plan_id: &str,
    plan_hash: &str,
    quote_id: &str,
    quote_hash: &str,
    account_id: &str,
    batch_sequence: u32,
    settlement_game_day: u64,
    state_generation: u64,
    market_evidence_hash: &str,
    termination_batch_identity_hash: &str,
    batch_quantity_units: i64,
    batch_notional_minor_units: i64,
    reference_price_raw: i64,
    cashflow_version: u32,
    cashflow_payload_hash: &str,
    settlement_cashflow_id: &str,
    ledger_transaction_id: &str,
    idempotency_key: &str,
    status: TerminationExecutionBatchStatusV1,
) -> Result<String, SettlementError> {
    let mut writer = writer("TERMINATION_EXECUTION_BATCH_V1")?;
    text(&mut writer, batch_id)?;
    text(&mut writer, plan_id)?;
    text(&mut writer, plan_hash)?;
    text(&mut writer, quote_id)?;
    text(&mut writer, quote_hash)?;
    text(&mut writer, account_id)?;
    text(&mut writer, &batch_sequence.to_string())?;
    text(&mut writer, &settlement_game_day.to_string())?;
    text(&mut writer, &state_generation.to_string())?;
    text(&mut writer, market_evidence_hash)?;
    text(&mut writer, termination_batch_identity_hash)?;
    text(&mut writer, &batch_quantity_units.to_string())?;
    text(&mut writer, &batch_notional_minor_units.to_string())?;
    text(&mut writer, &reference_price_raw.to_string())?;
    text(&mut writer, &cashflow_version.to_string())?;
    text(&mut writer, cashflow_payload_hash)?;
    text(&mut writer, settlement_cashflow_id)?;
    text(&mut writer, ledger_transaction_id)?;
    text(&mut writer, idempotency_key)?;
    text(&mut writer, status.persisted_name())?;
    Ok(writer.finish_hex())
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
            "{label} must be visible ASCII without spaces and within length limits"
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
