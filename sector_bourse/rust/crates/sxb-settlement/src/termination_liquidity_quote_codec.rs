//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_liquidity_quote_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码终止流动性报价，并验证报价对已签发计划和认证价格的闭合引用。
//!
//! 边界与不变量：
//!   只转换不可变值，不撮合、不执行批次或持久化。
//!
//! 已知风险：
//!   认证状态、tick、费用和父哈希必须同时匹配。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};
use sxb_types::{Money, RateBps, RatePpm};

use super::{
    SettlementError, TerminationExecutionPlanStatusV1, TerminationExecutionPlanV1,
    TerminationLiquidityQuoteStatusV1, TerminationLiquidityQuoteV1, TerminationPriceRecordV1,
    TerminationPriceStatusV1, TerminationSettlementModeV1,
};

const MAX_CANONICAL_BYTES: usize = 1024 * 1024;

/// 把完整终止流动性报价编码为精确规范 JSON。
pub fn encode_termination_liquidity_quote(
    quote: &TerminationLiquidityQuoteV1,
) -> Result<String, SettlementError> {
    let encoded = serde_json::to_string(&LiquidityQuoteDto::from(quote)).map_err(|failure| {
        SettlementError::new(format!(
            "termination-liquidity quote encoding failed: {failure}"
        ))
    })?;
    if encoded.len() > MAX_CANONICAL_BYTES {
        return Err(SettlementError::new(
            "termination-liquidity quote exceeds the canonical size limit",
        ));
    }
    Ok(encoded)
}

/// 解码并验证一份精确规范终止流动性报价。
pub fn decode_termination_liquidity_quote(
    source: &str,
) -> Result<TerminationLiquidityQuoteV1, SettlementError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(SettlementError::new(
            "termination-liquidity quote exceeds the canonical size limit",
        ));
    }
    let dto: LiquidityQuoteDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "termination-liquidity quote JSON decoding failed: {failure}"
        ))
    })?;
    let quote = decode_liquidity_quote_dto(dto)?;
    if encode_termination_liquidity_quote(&quote)? != source {
        return Err(SettlementError::new(
            "termination liquidity quote is not canonical JSON",
        ));
    }
    Ok(quote)
}

/// 把终止流动性报价编码为版本化二进制快照。
pub fn encode_termination_liquidity_quote_binary(
    quote: &TerminationLiquidityQuoteV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationLiquidityQuote,
        &LiquidityQuoteDto::from(quote),
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "termination-liquidity quote binary encoding failed: {failure}"
        ))
    })
}

/// 严格解码版本化二进制终止流动性报价并复核报价哈希。
pub fn decode_termination_liquidity_quote_binary(
    source: &[u8],
) -> Result<TerminationLiquidityQuoteV1, SettlementError> {
    let dto: LiquidityQuoteDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationLiquidityQuote,
        source,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "termination-liquidity quote binary decoding failed: {failure}"
        ))
    })?;
    decode_liquidity_quote_dto(dto)
}

fn decode_liquidity_quote_dto(
    dto: LiquidityQuoteDto,
) -> Result<TerminationLiquidityQuoteV1, SettlementError> {
    let quote = TerminationLiquidityQuoteV1::new(
        dto.quote_id,
        dto.idempotency_key,
        dto.plan_id,
        dto.plan_hash,
        dto.account_id,
        dto.instrument_id,
        dto.termination_event_id,
        dto.termination_event_hash,
        dto.termination_price_record_id,
        dto.record_series_id,
        u32::try_from(dto.record_version)
            .map_err(|_| SettlementError::new("quote record_version is invalid"))?,
        dto.record_hash,
        to_u64(dto.game_day, "game_day")?,
        to_u64(dto.collection_end_game_day, "collection_end_game_day")?,
        dto.sample_window_hash,
        to_u64(dto.record_state_generation, "record_state_generation")?,
        to_u64(dto.settlement_game_day, "settlement_game_day")?,
        to_u64(dto.state_generation, "state_generation")?,
        dto.market_evidence_hash,
        Money::from_minor_units(dto.notional_budget_minor_units),
        Money::from_minor_units(dto.remaining_daily_notional_minor_units),
        dto.fee_policy_hash,
        u32::try_from(dto.fee_policy_version)
            .map_err(|_| SettlementError::new("quote fee_policy_version is invalid"))?,
        RatePpm::from_unit_interval(dto.settlement_fee_rate_ppm)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Money::from_minor_units(dto.fixed_fee_minor_units),
        RateBps::from_minor_units(dto.explicit_haircut_minor_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        parse_settlement_mode(&dto.settlement_mode)?,
        u32::try_from(dto.budget_policy_version)
            .map_err(|_| SettlementError::new("quote budget_policy_version is invalid"))?,
        dto.budget_policy_hash,
        u32::try_from(dto.liquidity_policy_version)
            .map_err(|_| SettlementError::new("quote liquidity_policy_version is invalid"))?,
        dto.liquidity_policy_hash,
        to_u64(dto.expires_at_tick, "expires_at_tick")?,
        parse_status(&dto.status)?,
        dto.reason_code,
    )?;
    if quote.quote_hash() != dto.quote_hash {
        return Err(SettlementError::new(
            "termination liquidity quote hash mismatch",
        ));
    }
    Ok(quote)
}

/// 验证完整报价与已签发计划和已认证价格记录闭合。
pub fn validate_termination_liquidity_quote_references(
    quote: &TerminationLiquidityQuoteV1,
    plan: &TerminationExecutionPlanV1,
    record: &TerminationPriceRecordV1,
) -> Result<(), SettlementError> {
    if quote.recompute_hash()? != quote.quote_hash()
        || plan.status() != TerminationExecutionPlanStatusV1::Issued
        || record.status() != TerminationPriceStatusV1::Certified
        || quote.plan_id() != plan.plan_id()
        || quote.plan_hash() != plan.plan_hash()
        || quote.instrument_id() != plan.instrument_id()
        || quote.termination_event_id() != plan.termination_event_id()
        || quote.termination_price_record_id() != plan.termination_price_record_id()
        || quote.record_hash() != plan.record_hash()
        || quote.record_series_id() != record.record_series_id()
        || quote.record_version() != record.record_version()
        || quote.record_hash() != record.record_hash()
        || quote.termination_event_id() != record.termination_event_id()
        || quote.instrument_id() != record.instrument_id()
        || quote.game_day() != record.game_day()
        || quote.collection_end_game_day() != record.collection_end_game_day()
        || quote.sample_window_hash() != record.sample_window_hash()
        || quote.record_state_generation() != record.state_generation()
        || quote.fee_policy_hash() != plan.fee_policy_hash()
        || quote.fee_policy_version() != plan.fee_policy_version()
        || quote.settlement_fee_rate() != plan.settlement_fee_rate()
        || quote.fixed_fee() != plan.fixed_fee()
        || quote.explicit_termination_haircut() != plan.explicit_termination_haircut()
        || quote.settlement_mode() != plan.settlement_mode()
        || quote.budget_policy_version() != plan.settlement_queue_policy_version()
        || quote.budget_policy_hash() != plan.settlement_budget_policy_hash()
    {
        return Err(SettlementError::new(
            "termination quote references do not close",
        ));
    }
    Ok(())
}

fn to_u64(value: i64, label: &str) -> Result<u64, SettlementError> {
    u64::try_from(value).map_err(|_| SettlementError::new(format!("{label} must be non-negative")))
}

fn parse_settlement_mode(value: &str) -> Result<TerminationSettlementModeV1, SettlementError> {
    match value {
        "CASH_ONLY" => Ok(TerminationSettlementModeV1::CashOnly),
        _ => Err(SettlementError::new(
            "unsupported termination settlement mode",
        )),
    }
}

fn parse_status(value: &str) -> Result<TerminationLiquidityQuoteStatusV1, SettlementError> {
    match value {
        "CERTIFIED" => Ok(TerminationLiquidityQuoteStatusV1::Certified),
        "DEFERRED" => Ok(TerminationLiquidityQuoteStatusV1::Deferred),
        "STALE" => Ok(TerminationLiquidityQuoteStatusV1::Stale),
        _ => Err(SettlementError::new(
            "unsupported termination-liquidity quote status",
        )),
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LiquidityQuoteDto {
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
    record_version: i32,
    record_hash: String,
    game_day: i64,
    collection_end_game_day: i64,
    sample_window_hash: String,
    record_state_generation: i64,
    settlement_game_day: i64,
    state_generation: i64,
    market_evidence_hash: String,
    notional_budget_minor_units: i64,
    remaining_daily_notional_minor_units: i64,
    fee_policy_hash: String,
    fee_policy_version: i32,
    settlement_fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_haircut_minor_units: i64,
    settlement_mode: String,
    budget_policy_version: i32,
    budget_policy_hash: String,
    liquidity_policy_version: i32,
    liquidity_policy_hash: String,
    expires_at_tick: i64,
    status: String,
    reason_code: String,
    quote_hash: String,
}

impl From<&TerminationLiquidityQuoteV1> for LiquidityQuoteDto {
    fn from(value: &TerminationLiquidityQuoteV1) -> Self {
        let to_i64 = |number: u64| i64::try_from(number).unwrap_or(i64::MAX);
        Self {
            quote_id: value.quote_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            plan_id: value.plan_id().to_owned(),
            plan_hash: value.plan_hash().to_owned(),
            account_id: value.account_id().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            termination_event_id: value.termination_event_id().to_owned(),
            termination_event_hash: value.termination_event_hash().to_owned(),
            termination_price_record_id: value.termination_price_record_id().to_owned(),
            record_series_id: value.record_series_id().to_owned(),
            record_version: i32::try_from(value.record_version()).unwrap_or(i32::MAX),
            record_hash: value.record_hash().to_owned(),
            game_day: to_i64(value.game_day()),
            collection_end_game_day: to_i64(value.collection_end_game_day()),
            sample_window_hash: value.sample_window_hash().to_owned(),
            record_state_generation: to_i64(value.record_state_generation()),
            settlement_game_day: to_i64(value.settlement_game_day()),
            state_generation: to_i64(value.state_generation()),
            market_evidence_hash: value.market_evidence_hash().to_owned(),
            notional_budget_minor_units: value.notional_budget().minor_units(),
            remaining_daily_notional_minor_units: value.remaining_daily_notional().minor_units(),
            fee_policy_hash: value.fee_policy_hash().to_owned(),
            fee_policy_version: i32::try_from(value.fee_policy_version()).unwrap_or(i32::MAX),
            settlement_fee_rate_ppm: value.settlement_fee_rate().ppm(),
            fixed_fee_minor_units: value.fixed_fee().minor_units(),
            explicit_haircut_minor_units: value.explicit_termination_haircut().minor_units(),
            settlement_mode: value.settlement_mode().persisted_name().to_owned(),
            budget_policy_version: i32::try_from(value.budget_policy_version()).unwrap_or(i32::MAX),
            budget_policy_hash: value.budget_policy_hash().to_owned(),
            liquidity_policy_version: i32::try_from(value.liquidity_policy_version())
                .unwrap_or(i32::MAX),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            expires_at_tick: to_i64(value.expires_at_tick()),
            status: value.status().persisted_name().to_owned(),
            reason_code: value.reason_code().to_owned(),
            quote_hash: value.quote_hash().to_owned(),
        }
    }
}
