//! 公开市场信号到参与者事件输入的确定性解释器。
//!
//! 职责：按有效期筛选来源、缩放来源增量、聚合带符号压力并生成规范分配 ID。
//! 边界：只消费不可变信号批次；不拥有市场预算、不修改状态、不从方向反推来源。

use crate::source_pressure::scale_signed_by_ppm;
use sha2::{Digest, Sha256};
use std::fmt::Write as _;
use sxb_types::{
    RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_MIN_MINOR_UNITS, RATE_PPM_MAX, RATE_PPM_MIN,
    RATE_PPM_UNIT_DENOMINATOR,
};

const MAX_ECONOMIC_DAYS: i64 = 30;

/// 单个公开信号中参与参与者解释的不可变字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketSignalInputV1 {
    /// 来源首次可观察的游戏日。
    pub source_day: i64,
    /// 来源在来源日之后仍有效的天数。
    pub expires_after_days: i64,
    /// 未缩放注意力增量 ppm。
    pub attention_delta_ppm: i64,
    /// 未缩放方向压力原始基点单位。
    pub pressure_delta_bps: i64,
    /// 未缩放派系激活值 ppm。
    pub faction_activation_ppm: i64,
    /// 未缩放流动性削减值 ppm。
    pub liquidity_reduction_ppm: i64,
    /// 来源贡献权重 ppm，只缩放增量，不改变来源身份。
    pub source_weight_ppm: i64,
}

/// 同一标的的公开信号批次输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketSignalBatchInputV1 {
    /// 批次共同标的身份。
    pub instrument_id: String,
    /// 已提交批次的规范 SHA-256。
    pub batch_hash: String,
    /// 批次内公开来源；必须非空。
    pub signals: Vec<PublicMarketSignalInputV1>,
}

/// 聚合后的参与者事件输入字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketSignalEventV1 {
    /// 由批次哈希、标的、日与 tick 派生的公开分配 ID。
    pub event_id: String,
    /// 事件标的身份。
    pub instrument_id: String,
    /// 游戏日。
    pub day_id: i64,
    /// 市场 tick。
    pub tick: i64,
    /// 夹紧后的带符号注意力增量 ppm。
    pub attention_delta_ppm: i64,
    /// 夹紧后的带符号压力增量原始基点单位。
    pub pressure_delta_bps: i64,
    /// 单位区间内的派系激活值 ppm。
    pub faction_activation_ppm: i64,
    /// 单位区间内的流动性削减值 ppm。
    pub liquidity_reduction_ppm: i64,
}

/// 公开信号解释的稳定输入错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicMarketSignalInterpreterErrorV1 {
    /// 标的身份不符合参与者合同。
    InvalidInstrumentId,
    /// 解释标的与批次标的不同。
    BatchInstrumentMismatch,
    /// 批次哈希不是小写 SHA-256。
    InvalidBatchHash,
    /// 游戏日或 tick 为负。
    InvalidDayOrTick,
    /// 信号批次为空。
    EmptyBatch,
    /// 单个信号字段越界。
    InvalidSignal,
    /// 聚合或缩放结果超出有符号 64 位范围。
    ArithmeticOverflow,
}

impl PublicMarketSignalInterpreterErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInstrumentId => "SXB-PUBLIC-SIGNAL-INSTRUMENT",
            Self::BatchInstrumentMismatch => "SXB-PUBLIC-SIGNAL-BATCH-INSTRUMENT",
            Self::InvalidBatchHash => "SXB-PUBLIC-SIGNAL-BATCH-HASH",
            Self::InvalidDayOrTick => "SXB-PUBLIC-SIGNAL-DAY-TICK",
            Self::EmptyBatch => "SXB-PUBLIC-SIGNAL-EMPTY-BATCH",
            Self::InvalidSignal => "SXB-PUBLIC-SIGNAL-FIELD",
            Self::ArithmeticOverflow => "SXB-PUBLIC-SIGNAL-OVERFLOW",
        }
    }
}

/// 把有效公开信号聚合为一个参与者事件；没有任何有效来源时返回 `None`。
pub fn interpret_public_market_signal(
    instrument_id: &str,
    day_id: i64,
    tick: i64,
    batch: &PublicMarketSignalBatchInputV1,
) -> Result<Option<PublicMarketSignalEventV1>, PublicMarketSignalInterpreterErrorV1> {
    if !is_canonical_identifier(instrument_id, 64) {
        return Err(PublicMarketSignalInterpreterErrorV1::InvalidInstrumentId);
    }
    if day_id < 0 || tick < 0 {
        return Err(PublicMarketSignalInterpreterErrorV1::InvalidDayOrTick);
    }
    if batch.instrument_id != instrument_id {
        return Err(PublicMarketSignalInterpreterErrorV1::BatchInstrumentMismatch);
    }
    if !is_lower_sha256(&batch.batch_hash) {
        return Err(PublicMarketSignalInterpreterErrorV1::InvalidBatchHash);
    }
    if batch.signals.is_empty() {
        return Err(PublicMarketSignalInterpreterErrorV1::EmptyBatch);
    }
    for signal in &batch.signals {
        validate_signal(signal)?;
    }

    let mut attention = 0_i64;
    let mut pressure = 0_i64;
    let mut faction = 0_i64;
    let mut liquidity_reduction = 0_i64;
    let mut active_count = 0_usize;
    for signal in &batch.signals {
        if !active_on(signal, day_id)? {
            continue;
        }
        attention = attention
            .checked_add(
                scale_signed_by_ppm(signal.attention_delta_ppm, signal.source_weight_ppm)
                    .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?,
            )
            .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?;
        pressure = pressure
            .checked_add(
                scale_signed_by_ppm(signal.pressure_delta_bps, signal.source_weight_ppm)
                    .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?,
            )
            .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?;
        faction = faction
            .checked_add(
                scale_signed_by_ppm(signal.faction_activation_ppm, signal.source_weight_ppm)
                    .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?,
            )
            .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?;
        liquidity_reduction = liquidity_reduction
            .checked_add(
                scale_signed_by_ppm(signal.liquidity_reduction_ppm, signal.source_weight_ppm)
                    .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?,
            )
            .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?;
        active_count = active_count
            .checked_add(1)
            .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?;
    }
    if active_count == 0 {
        return Ok(None);
    }

    Ok(Some(PublicMarketSignalEventV1 {
        event_id: public_assignment_id(&batch.batch_hash, instrument_id, day_id, tick)
            .ok_or(PublicMarketSignalInterpreterErrorV1::InvalidBatchHash)?,
        instrument_id: instrument_id.to_owned(),
        day_id,
        tick,
        attention_delta_ppm: attention.clamp(RATE_PPM_MIN, RATE_PPM_MAX),
        pressure_delta_bps: pressure.clamp(RATE_BPS_MIN_MINOR_UNITS, RATE_BPS_MAX_MINOR_UNITS),
        faction_activation_ppm: faction.clamp(0, RATE_PPM_UNIT_DENOMINATOR),
        liquidity_reduction_ppm: liquidity_reduction.clamp(0, RATE_PPM_UNIT_DENOMINATOR),
    }))
}

fn validate_signal(
    signal: &PublicMarketSignalInputV1,
) -> Result<(), PublicMarketSignalInterpreterErrorV1> {
    if signal.source_day < 0
        || !(0..=MAX_ECONOMIC_DAYS).contains(&signal.expires_after_days)
        || !(RATE_PPM_MIN..=RATE_PPM_MAX).contains(&signal.attention_delta_ppm)
        || !(RATE_BPS_MIN_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS)
            .contains(&signal.pressure_delta_bps)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.faction_activation_ppm)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.liquidity_reduction_ppm)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.source_weight_ppm)
    {
        return Err(PublicMarketSignalInterpreterErrorV1::InvalidSignal);
    }
    Ok(())
}

fn active_on(
    signal: &PublicMarketSignalInputV1,
    game_day: i64,
) -> Result<bool, PublicMarketSignalInterpreterErrorV1> {
    if game_day < signal.source_day {
        return Ok(false);
    }
    let elapsed = game_day
        .checked_sub(signal.source_day)
        .ok_or(PublicMarketSignalInterpreterErrorV1::ArithmeticOverflow)?;
    Ok(elapsed <= signal.expires_after_days)
}

fn is_canonical_identifier(value: &str, maximum_length: usize) -> bool {
    let bytes = value.as_bytes();
    if bytes.is_empty() || bytes.len() > maximum_length || !bytes[0].is_ascii_lowercase() {
        return false;
    }
    bytes[1..].iter().all(|byte| {
        byte.is_ascii_lowercase()
            || byte.is_ascii_digit()
            || matches!(*byte, b'_' | b'.' | b':' | b'-')
    })
}

fn is_lower_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn public_assignment_id(
    batch_hash: &str,
    instrument_id: &str,
    day_id: i64,
    tick: i64,
) -> Option<String> {
    let mut bytes = Vec::with_capacity(128);
    write_ascii_text(&mut bytes, "PUBLIC_MARKET_SIGNAL_ASSIGNMENT_V1");
    write_ascii_text(&mut bytes, "batchHash");
    write_hash_reference(&mut bytes, batch_hash)?;
    write_ascii_text(&mut bytes, "instrumentId");
    write_text(&mut bytes, instrument_id);
    write_ascii_text(&mut bytes, "dayId");
    bytes.extend_from_slice(&day_id.to_be_bytes());
    write_ascii_text(&mut bytes, "tick");
    bytes.extend_from_slice(&tick.to_be_bytes());

    let digest = Sha256::digest(&bytes);
    let mut hex = String::with_capacity(64);
    for byte in digest {
        write!(&mut hex, "{byte:02x}").ok()?;
    }
    Some(format!("public-{}", &hex[..32]))
}

fn write_ascii_text(output: &mut Vec<u8>, value: &str) {
    output.extend_from_slice(&(value.len() as u32).to_be_bytes());
    output.extend_from_slice(value.as_bytes());
}

fn write_text(output: &mut Vec<u8>, value: &str) {
    output.extend_from_slice(&(value.len() as u32).to_be_bytes());
    output.extend_from_slice(value.as_bytes());
}

fn write_hash_reference(output: &mut Vec<u8>, value: &str) -> Option<()> {
    if !is_lower_sha256(value) {
        return None;
    }
    for pair in value.as_bytes().chunks_exact(2) {
        let high = lower_hex_nibble(pair[0])?;
        let low = lower_hex_nibble(pair[1])?;
        output.push((high << 4) | low);
    }
    Some(())
}

fn lower_hex_nibble(value: u8) -> Option<u8> {
    match value {
        b'0'..=b'9' => value.checked_sub(b'0'),
        b'a'..=b'f' => value.checked_sub(b'a')?.checked_add(10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::{
        interpret_public_market_signal, PublicMarketSignalBatchInputV1, PublicMarketSignalInputV1,
    };

    fn signal(
        source_day: i64,
        expires_after_days: i64,
        attention_delta_ppm: i64,
        pressure_delta_bps: i64,
        source_weight_ppm: i64,
    ) -> PublicMarketSignalInputV1 {
        PublicMarketSignalInputV1 {
            source_day,
            expires_after_days,
            attention_delta_ppm,
            pressure_delta_bps,
            faction_activation_ppm: 250_000,
            liquidity_reduction_ppm: 50_000,
            source_weight_ppm,
        }
    }

    #[test]
    fn interprets_active_signals_and_preserves_java_assignment_vector() {
        let batch = PublicMarketSignalBatchInputV1 {
            instrument_id: "equity:a".to_owned(),
            batch_hash: "a".repeat(64),
            signals: vec![
                signal(0, 5, -5_000, -20_000, 250_000),
                signal(0, 0, 100_000, 500_000, 250_000),
            ],
        };

        let event = interpret_public_market_signal("equity:a", 5, 0, &batch)
            .expect("interpretation")
            .expect("active event");

        assert_eq!(event.event_id, "public-26a433baceb1afbc14bb73aedf0b35fe");
        assert_eq!(event.attention_delta_ppm, -1_250);
        assert_eq!(event.pressure_delta_bps, -5_000);
        assert_eq!(event.faction_activation_ppm, 62_500);
        assert_eq!(event.liquidity_reduction_ppm, 12_500);
    }

    #[test]
    fn inactive_batch_returns_no_event() {
        let batch = PublicMarketSignalBatchInputV1 {
            instrument_id: "equity:a".to_owned(),
            batch_hash: "b".repeat(64),
            signals: vec![signal(0, 0, 1_000, 1_000, 1_000_000)],
        };
        assert_eq!(
            interpret_public_market_signal("equity:a", 2, 0, &batch),
            Ok(None)
        );
    }

    #[test]
    fn aggregates_clamps_and_rounds_half_away_from_zero() {
        let mut saturated = signal(4, 1, 100_000_000, 100_000_000, 1_000_000);
        saturated.faction_activation_ppm = 1_000_000;
        saturated.liquidity_reduction_ppm = 1_000_000;
        let batch = PublicMarketSignalBatchInputV1 {
            instrument_id: "equity:a".to_owned(),
            batch_hash: "c".repeat(64),
            signals: vec![
                signal(4, 1, 3, 3, 500_000),
                signal(4, 1, 3, -3, 500_000),
                saturated,
            ],
        };

        let event = interpret_public_market_signal("equity:a", 5, 7, &batch)
            .expect("interpretation")
            .expect("event");
        assert_eq!(event.attention_delta_ppm, 100_000_000);
        assert_eq!(event.pressure_delta_bps, 100_000_000);
        assert_eq!(event.faction_activation_ppm, 1_000_000);
        assert_eq!(event.liquidity_reduction_ppm, 1_000_000);
    }

    #[test]
    fn rejects_mismatch_invalid_fields_and_empty_batch() {
        let mut batch = PublicMarketSignalBatchInputV1 {
            instrument_id: "equity:a".to_owned(),
            batch_hash: "d".repeat(64),
            signals: vec![signal(0, 1, 0, 0, 1_000_000)],
        };
        assert_eq!(
            interpret_public_market_signal("equity:b", 0, 0, &batch)
                .expect_err("mismatch")
                .diagnostic_code(),
            "SXB-PUBLIC-SIGNAL-BATCH-INSTRUMENT"
        );
        batch.signals.clear();
        assert_eq!(
            interpret_public_market_signal("equity:a", 0, 0, &batch)
                .expect_err("empty")
                .diagnostic_code(),
            "SXB-PUBLIC-SIGNAL-EMPTY-BATCH"
        );
    }
}
