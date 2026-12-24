//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_price_record_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码终止价格记录及其样本、认证状态、中位数和规范哈希。
//!
//! 边界与不变量：
//!   只处理离线价格证据，不读取实时市场，也不执行结算。
//!
//! 已知风险：
//!   样本排序、窗口边界和哈希字段必须与冻结兼容向量一致。
//!
//! 最近修改：2026-12-22 23:11:17 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::{Price, RatePpm};

use super::{
    SettlementError, TerminationKindV1, TerminationMedianRuleV1, TerminationPriceReasonCodeV1,
    TerminationPriceRecordV1, TerminationPriceSampleStatusV1, TerminationPriceSampleV1,
    TerminationPriceStatusV1, TerminationReferenceBasisV1, TerminationValueKindV1,
};

/// 把终止价格记录编码为 Java 的精确嵌套规范 JSON 对象。
pub fn encode_termination_price_record(
    record: &TerminationPriceRecordV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&PriceRecordDto::from(record))
        .map_err(|failure| SettlementError::new(format!("price-record encoding failed: {failure}")))
}

/// 解码并验证一个精确终止价格记录 JSON 对象。
pub fn decode_termination_price_record(
    source: &str,
) -> Result<TerminationPriceRecordV1, SettlementError> {
    let dto: PriceRecordDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("price-record JSON decoding failed: {failure}"))
    })?;
    let record = decode_price_record_dto(dto)?;
    if encode_termination_price_record(&record)? != source {
        return Err(SettlementError::new(
            "termination price record is not canonical JSON",
        ));
    }
    Ok(record)
}

/// 把终止价格记录编码为版本化二进制快照。
pub fn encode_termination_price_record_binary(
    record: &TerminationPriceRecordV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationPriceRecord,
        &PriceRecordDto::from(record),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("price-record binary encoding failed: {failure}"))
    })
}

/// 严格解码版本化二进制终止价格记录并复核样本、身份与记录哈希。
pub fn decode_termination_price_record_binary(
    source: &[u8],
) -> Result<TerminationPriceRecordV1, SettlementError> {
    let dto: PriceRecordDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationPriceRecord,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("price-record binary decoding failed: {failure}"))
    })?;
    decode_price_record_dto(dto)
}

fn decode_price_record_dto(
    dto: PriceRecordDto,
) -> Result<TerminationPriceRecordV1, SettlementError> {
    if dto.termination_kind != "STOCK_DELIST" {
        return Err(SettlementError::new(
            "unsupported termination kind in price record",
        ));
    }
    let samples = dto
        .samples
        .iter()
        .map(SampleDto::to_value)
        .collect::<Result<Vec<_>, _>>()?;
    let record = TerminationPriceRecordV1::new(
        dto.record_series_id,
        dto.record_version,
        dto.record_id,
        dto.idempotency_key,
        dto.instrument_id,
        dto.termination_event_id,
        TerminationKindV1::StockDelist,
        parse_value_kind(&dto.value_kind)?,
        dto.game_day,
        dto.collection_end_game_day,
        dto.target_window_days,
        dto.minimum_certified_days,
        dto.max_latest_snapshot_age_days,
        dto.max_deferred_collection_days,
        Price::from_raw(dto.price_quantum_raw)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        dto.policy_id,
        dto.policy_version,
        dto.policy_hash,
        dto.algorithm_version,
        parse_median_rule(&dto.median_rule)?,
        samples,
        dto.sample_window_hash,
        dto.certified_median_raw
            .map(Price::from_raw)
            .transpose()
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        dto.reference_basis
            .as_deref()
            .map(parse_reference_basis)
            .transpose()?,
        dto.state_generation,
        parse_price_status(&dto.status)?,
        parse_reason_code(&dto.reason_code)?,
        dto.supersedes_record_id,
        dto.created_tick,
        dto.certified_tick,
    )?;
    if dto.record_hash != record.record_hash() {
        return Err(SettlementError::new(
            "termination price record hash mismatch",
        ));
    }
    Ok(record)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PriceRecordDto {
    record_series_id: String,
    record_version: u32,
    record_id: String,
    idempotency_key: String,
    instrument_id: String,
    termination_event_id: String,
    termination_kind: String,
    value_kind: String,
    game_day: u64,
    collection_end_game_day: u64,
    target_window_days: u32,
    minimum_certified_days: u32,
    max_latest_snapshot_age_days: u32,
    max_deferred_collection_days: u32,
    price_quantum_raw: i64,
    policy_id: String,
    policy_version: u32,
    policy_hash: String,
    algorithm_version: String,
    median_rule: String,
    samples: Vec<SampleDto>,
    sample_window_hash: String,
    certified_median_raw: Option<i64>,
    reference_basis: Option<String>,
    state_generation: u64,
    status: String,
    reason_code: String,
    supersedes_record_id: Option<String>,
    created_tick: u64,
    certified_tick: Option<u64>,
    record_hash: String,
}

impl From<&TerminationPriceRecordV1> for PriceRecordDto {
    fn from(value: &TerminationPriceRecordV1) -> Self {
        Self {
            record_series_id: value.record_series_id().to_owned(),
            record_version: value.record_version(),
            record_id: value.record_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            termination_event_id: value.termination_event_id().to_owned(),
            termination_kind: value.termination_kind().persisted_name().to_owned(),
            value_kind: value.value_kind().persisted_name().to_owned(),
            game_day: value.game_day(),
            collection_end_game_day: value.collection_end_game_day(),
            target_window_days: value.target_window_days(),
            minimum_certified_days: value.minimum_certified_days(),
            max_latest_snapshot_age_days: value.max_latest_snapshot_age_days(),
            max_deferred_collection_days: value.max_deferred_collection_days(),
            price_quantum_raw: value.price_quantum().raw(),
            policy_id: value.policy_id().to_owned(),
            policy_version: value.policy_version(),
            policy_hash: value.policy_hash().to_owned(),
            algorithm_version: value.algorithm_version().to_owned(),
            median_rule: value.median_rule().persisted_name().to_owned(),
            samples: value
                .selected_samples()
                .iter()
                .map(SampleDto::from)
                .collect(),
            sample_window_hash: value.sample_window_hash().to_owned(),
            certified_median_raw: value.certified_median().map(Price::raw),
            reference_basis: value
                .reference_basis()
                .map(|basis| basis.persisted_name().to_owned()),
            state_generation: value.state_generation(),
            status: value.status().persisted_name().to_owned(),
            reason_code: value.reason_code().persisted_name().to_owned(),
            supersedes_record_id: value.supersedes_record_id().map(str::to_owned),
            created_tick: value.created_tick(),
            certified_tick: value.certified_tick(),
            record_hash: value.record_hash().to_owned(),
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct SampleDto {
    snapshot_id: String,
    game_day: u64,
    raw_value: i64,
    adjusted_value: i64,
    effective_weight_ppm: i64,
    source_hash: String,
    certification_status: String,
}

impl From<&TerminationPriceSampleV1> for SampleDto {
    fn from(value: &TerminationPriceSampleV1) -> Self {
        Self {
            snapshot_id: value.snapshot_id().to_owned(),
            game_day: value.game_day(),
            raw_value: value.raw_value().raw(),
            adjusted_value: value.adjusted_value().raw(),
            effective_weight_ppm: value.effective_weight().ppm(),
            source_hash: value.source_hash().to_owned(),
            certification_status: value.certification_status().persisted_name().to_owned(),
        }
    }
}

impl SampleDto {
    fn to_value(&self) -> Result<TerminationPriceSampleV1, SettlementError> {
        if self.certification_status != "CERTIFIED" {
            return Err(SettlementError::new(
                "termination-price sample is not certified",
            ));
        }
        TerminationPriceSampleV1::new(
            self.snapshot_id.clone(),
            self.game_day,
            Price::from_raw(self.raw_value)
                .map_err(|failure| SettlementError::new(failure.to_string()))?,
            Price::from_raw(self.adjusted_value)
                .map_err(|failure| SettlementError::new(failure.to_string()))?,
            RatePpm::from_unit_interval(self.effective_weight_ppm)
                .map_err(|failure| SettlementError::new(failure.to_string()))?,
            self.source_hash.clone(),
            TerminationPriceSampleStatusV1::Certified,
        )
    }
}

fn parse_value_kind(value: &str) -> Result<TerminationValueKindV1, SettlementError> {
    match value {
        "OFFICIAL_CLOSE" => Ok(TerminationValueKindV1::OfficialClose),
        _ => Err(SettlementError::new("unsupported termination value kind")),
    }
}

fn parse_median_rule(value: &str) -> Result<TerminationMedianRuleV1, SettlementError> {
    match value {
        "LOWER_CENTER" => Ok(TerminationMedianRuleV1::LowerCenter),
        "AVERAGE_CENTER" => Ok(TerminationMedianRuleV1::AverageCenter),
        _ => Err(SettlementError::new("unsupported termination median rule")),
    }
}

fn parse_reference_basis(value: &str) -> Result<TerminationReferenceBasisV1, SettlementError> {
    match value {
        "OBSERVED_WINDOW" => Ok(TerminationReferenceBasisV1::ObservedWindow),
        "POST_CUTOFF_DEFERRED_MEDIAN" => Ok(TerminationReferenceBasisV1::PostCutoffDeferredMedian),
        _ => Err(SettlementError::new(
            "unsupported termination reference basis",
        )),
    }
}

fn parse_price_status(value: &str) -> Result<TerminationPriceStatusV1, SettlementError> {
    match value {
        "CERTIFIED" => Ok(TerminationPriceStatusV1::Certified),
        "DEFERRED" => Ok(TerminationPriceStatusV1::Deferred),
        _ => Err(SettlementError::new("unsupported termination price status")),
    }
}

fn parse_reason_code(value: &str) -> Result<TerminationPriceReasonCodeV1, SettlementError> {
    match value {
        "CERTIFIED" => Ok(TerminationPriceReasonCodeV1::Certified),
        "INVALID_REQUEST" => Ok(TerminationPriceReasonCodeV1::InvalidRequest),
        "HISTORY_UNAVAILABLE" => Ok(TerminationPriceReasonCodeV1::HistoryUnavailable),
        "HISTORY_PARTIAL" => Ok(TerminationPriceReasonCodeV1::HistoryPartial),
        "HISTORY_GAPPED" => Ok(TerminationPriceReasonCodeV1::HistoryGapped),
        "HISTORY_STALE" => Ok(TerminationPriceReasonCodeV1::HistoryStale),
        "SAMPLE_INSUFFICIENT" => Ok(TerminationPriceReasonCodeV1::SampleInsufficient),
        "SAMPLE_STALE" => Ok(TerminationPriceReasonCodeV1::SampleStale),
        "CONFLICT" => Ok(TerminationPriceReasonCodeV1::Conflict),
        "HASH_MISMATCH" => Ok(TerminationPriceReasonCodeV1::HashMismatch),
        _ => Err(SettlementError::new("unsupported termination price reason")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settlement_codec_corruption_matrix::{canonical_round_trip, exercise_codec};

    const JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-v1.json");

    #[test]
    fn canonical_json_matches_java_nested_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let source = JSON.trim_end_matches(['\r', '\n']);
        let record = decode_termination_price_record(source)?;
        assert_eq!(encode_termination_price_record(&record)?, source);
        assert_eq!(
            record.record_hash(),
            "48f6486e02f79f0d535136eb42651021622cff15db1bd6bf0399023045353ef9"
        );
        Ok(())
    }

    #[test]
    fn rejects_noncanonical_hash_and_unknown_fields() {
        let source = JSON.trim_end_matches(['\r', '\n']);
        let whitespace = source.replacen("\"record_series_id\"", " \"record_series_id\"", 1);
        assert!(decode_termination_price_record(&whitespace).is_err());

        let bad_hash = source.replacen(
            "48f6486e02f79f0d535136eb42651021622cff15db1bd6bf0399023045353ef9",
            "0000000000000000000000000000000000000000000000000000000000000000",
            1,
        );
        assert!(decode_termination_price_record(&bad_hash).is_err());

        let unknown = source.replacen(
            "\"record_series_id\":\"series-a\"",
            "\"record_series_id\":\"series-a\",\"extra\":1",
            1,
        );
        assert!(decode_termination_price_record(&unknown).is_err());
    }

    #[test]
    fn deferred_price_record_stays_canonical_or_rejects_fixed_seed_corruption(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = JSON.trim_end_matches(['\r', '\n']);
        exercise_codec("price-record/deferred", source, |candidate| {
            canonical_round_trip(
                decode_termination_price_record(candidate),
                encode_termination_price_record,
            )
        })
    }
}
