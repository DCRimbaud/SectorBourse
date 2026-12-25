//! NPC 终止事件和完整 termination-store 值图的唯一 owner。
//!
//! 本 crate 负责终止价格记录、执行计划、流动性报价、队列、批次、现金流、命令/结果和 store
//! 快照的稳定身份、规范排序、去重、引用闭包、状态哈希及规范 JSON 编解码器。
//!
//! 本模块只提供值和编解码，不执行结算、不写 StateStore、不访问游戏 API、不修改公司生命周期，
//! 也不选择活动 generation。物理发布、JNI 接线和崩溃恢复由外层组合根与适配器负责。
//!
//! 最近修改：2026-12-22 23:11:17 +08:00

#![deny(missing_docs)]

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::Money;

const EVENT_HASH_DOMAIN: &str = "NPC_TERMINATION_EVENT_V1";
const SNAPSHOT_HASH_DOMAIN: &str = "NPC_TERMINATION_DERIVED_ID_V1";
const SNAPSHOT_DOMAIN: &str = "termination-event-snapshot-v1";
const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;

#[cfg(test)]
mod settlement_codec_corruption_matrix;
mod termination_batch_cashflow_binding;
mod termination_execution_batch;
mod termination_execution_batch_codec;
mod termination_execution_plan;
mod termination_execution_plan_codec;
mod termination_execution_queue;
mod termination_execution_queue_codec;
mod termination_identity;
mod termination_liquidity_quote;
mod termination_liquidity_quote_codec;
mod termination_price_record;
mod termination_price_record_codec;
mod termination_pricing;
mod termination_settlement_cashflow;
mod termination_settlement_cashflow_codec;
mod termination_settlement_command;
mod termination_settlement_command_codec;
mod termination_settlement_result;
mod termination_settlement_result_codec;
mod termination_store_snapshot;
mod termination_store_snapshot_codec;
mod termination_workflow;

pub use termination_batch_cashflow_binding::validate_termination_batch_cashflow_closure;
pub use termination_execution_batch::{
    TerminationBatchQuoteRefV1, TerminationExecutionBatchStatusV1, TerminationExecutionBatchV1,
};
pub use termination_execution_batch_codec::{
    decode_termination_execution_batch, decode_termination_execution_batch_binary,
    encode_termination_execution_batch, encode_termination_execution_batch_binary,
};
pub use termination_execution_plan::{
    TerminationExecutionPlanRefV1, TerminationExecutionPlanStatusV1, TerminationExecutionPlanV1,
    TerminationFeePolicyV1, TerminationPlanScopeKindV1, TerminationSettlementModeV1,
};
pub use termination_execution_plan_codec::{
    decode_termination_execution_plan, decode_termination_execution_plan_binary,
    encode_termination_execution_plan, encode_termination_execution_plan_binary,
};
pub use termination_execution_queue::{TerminationExecutionQueueV1, TerminationQueueStatusV1};
pub use termination_execution_queue_codec::{
    decode_termination_execution_queue, decode_termination_execution_queue_binary,
    encode_termination_execution_queue, encode_termination_execution_queue_binary,
};
pub use termination_identity::{
    termination_batch_identity_hash_fields_v1, termination_batch_identity_hash_v1,
};
pub use termination_liquidity_quote::{
    TerminationLiquidityQuoteStatusV1, TerminationLiquidityQuoteV1,
};
pub use termination_liquidity_quote_codec::{
    decode_termination_liquidity_quote, decode_termination_liquidity_quote_binary,
    encode_termination_liquidity_quote, encode_termination_liquidity_quote_binary,
    validate_termination_liquidity_quote_references,
};
pub use termination_price_record::{
    TerminationMedianRuleV1, TerminationPriceReasonCodeV1, TerminationPriceRecordV1,
    TerminationPriceSampleStatusV1, TerminationPriceSampleV1, TerminationPriceStatusV1,
    TerminationReferenceBasisV1, TerminationValueKindV1, TERMINATION_PRICE_RECORD_ENCODING_VERSION,
};
pub use termination_price_record_codec::{
    decode_termination_price_record, decode_termination_price_record_binary,
    encode_termination_price_record, encode_termination_price_record_binary,
};
pub use termination_pricing::{
    derived_id, exact_candidate_key_v1, sample_window_hash_v1,
    TerminationClosingPriceHistoryStatusV1, TerminationClosingPriceHistoryV1,
    TerminationClosingPriceSnapshotV1, TerminationPriceFallbackV1, TerminationPriceRecordOutcomeV1,
    TerminationPriceRecordResultV1, TerminationPriceRequestV1, TerminationReferencePricePolicyV1,
};
pub use termination_settlement_cashflow::{
    postings_hash_v1, SettlementCashflowStatusV1, TerminationCashflowQuoteRefV1,
    TerminationCashflowQuoteStatusV1, TerminationSettlementCashflowV1,
};
pub use termination_settlement_cashflow_codec::{
    decode_termination_settlement_cashflow, decode_termination_settlement_cashflow_binary,
    encode_termination_settlement_cashflow, encode_termination_settlement_cashflow_binary,
};
pub use termination_settlement_command::TerminationSettlementCommandV1;
pub use termination_settlement_command_codec::{
    decode_termination_settlement_command, decode_termination_settlement_command_binary,
    encode_termination_settlement_command, encode_termination_settlement_command_binary,
};
pub use termination_settlement_result::{
    TerminationSettlementReasonCodeV1, TerminationSettlementResultV1, TerminationSettlementStatusV1,
};
pub use termination_settlement_result_codec::{
    decode_termination_settlement_result, decode_termination_settlement_result_binary,
    encode_termination_settlement_result, encode_termination_settlement_result_binary,
};
pub use termination_store_snapshot::{
    TerminationStoreSettlementEntryV1, TerminationStoreSnapshotV1,
};
pub use termination_store_snapshot_codec::{
    decode_termination_store_snapshot, decode_termination_store_snapshot_binary,
    encode_termination_store_snapshot, encode_termination_store_snapshot_binary,
};
pub use termination_workflow::{
    termination_market_evidence_hash, termination_position_payload_hash, NpcTerminationWorkflowV1,
    TerminationCashAccountEvidenceV1, TerminationCashEvidenceStatusV1,
    TerminationCompanySettlementV1, TerminationCompanyStateV1, TerminationExecutionPlanOutcomeV1,
    TerminationExecutionPlanRequestV1, TerminationExecutionPlanResultV1,
    TerminationInstrumentLifecycleV1, TerminationMarketClockV1, TerminationMarketMarkV1,
    TerminationPositionAccountV1, TerminationPositionLotV1, TerminationQuoteRegistrationOutcomeV1,
    TerminationSettlementHostEffectsV1, TerminationSettlementInputV1,
    TerminationSettlementProposalV1,
};

/// 稳定 MVP 公司终止种类。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationKindV1 {
    /// listed NPC 股票是 retired 通过现金-仅退市结算。
    StockDelist,
}

impl TerminationKindV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::StockDelist => "STOCK_DELIST",
        }
    }
}

/// 不可变已提交 NPC 公司终止事件。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyTerminationEventV1 {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    instrument_id: String,
    kind: TerminationKindV1,
    game_day: u64,
    company_state_hash: String,
    source_evidence_hash: String,
    fee_policy_hash: String,
    termination_fee: Money,
    event_hash: String,
}

impl CompanyTerminationEventV1 {
    /// 创建一个已校验终止事件。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        event_id: String,
        idempotency_key: String,
        company_id: String,
        instrument_id: String,
        kind: TerminationKindV1,
        game_day: u64,
        company_state_hash: String,
        source_evidence_hash: String,
        fee_policy_hash: String,
        termination_fee: Money,
        event_hash: String,
    ) -> Result<Self, SettlementError> {
        Ok(Self {
            event_id: require_identifier(event_id, "eventId", 160)?,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 160)?,
            company_id: require_identifier(company_id, "companyId", 128)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            kind,
            game_day,
            company_state_hash: require_hash(company_state_hash, "companyStateHash")?,
            source_evidence_hash: require_hash(source_evidence_hash, "sourceEvidenceHash")?,
            fee_policy_hash: require_hash(fee_policy_hash, "feePolicyHash")?,
            termination_fee: require_non_negative(termination_fee)?,
            event_hash: require_hash(event_hash, "eventHash")?,
        })
    }

    /// 重新计算规范事件哈希从 全部事件字段。
    pub fn recompute_event_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer(EVENT_HASH_DOMAIN)?;
        text(&mut writer, &self.event_id)?;
        text(&mut writer, &self.idempotency_key)?;
        text(&mut writer, &self.company_id)?;
        text(&mut writer, &self.instrument_id)?;
        text(&mut writer, self.kind.persisted_name())?;
        text(&mut writer, &self.game_day.to_string())?;
        text(&mut writer, &self.company_state_hash)?;
        text(&mut writer, &self.source_evidence_hash)?;
        text(&mut writer, &self.fee_policy_hash)?;
        text(&mut writer, &self.termination_fee.minor_units().to_string())?;
        Ok(writer.finish_hex())
    }

    /// 返回稳定事件身份。
    #[must_use]
    pub fn event_id(&self) -> &str {
        &self.event_id
    }

    /// 返回稳定幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回终止种类。
    #[must_use]
    pub const fn kind(&self) -> TerminationKindV1 {
        self.kind
    }

    /// 返回终止游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回生命周期状态哈希。
    #[must_use]
    pub fn company_state_hash(&self) -> &str {
        &self.company_state_hash
    }

    /// 返回来源证据哈希。
    #[must_use]
    pub fn source_evidence_hash(&self) -> &str {
        &self.source_evidence_hash
    }

    /// 返回费用策略哈希。
    #[must_use]
    pub fn fee_policy_hash(&self) -> &str {
        &self.fee_policy_hash
    }

    /// 返回终止费用。
    #[must_use]
    pub const fn termination_fee(&self) -> Money {
        self.termination_fee
    }

    /// 返回已保存规范事件哈希。
    #[must_use]
    pub fn event_hash(&self) -> &str {
        &self.event_hash
    }
}

/// 不可变规范快照的 已提交终止事件。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationEventSnapshotV1 {
    events: Vec<CompanyTerminationEventV1>,
    state_hash: String,
}

impl TerminationEventSnapshotV1 {
    /// 创建已排序、身份唯一且哈希已验证的快照。
    pub fn new(mut events: Vec<CompanyTerminationEventV1>) -> Result<Self, SettlementError> {
        events.sort_by(|left, right| left.event_id.cmp(&right.event_id));
        let mut event_ids = BTreeSet::new();
        let mut idempotency_keys = BTreeSet::new();
        for event in &events {
            if !event_ids.insert(event.event_id.as_str()) {
                return Err(SettlementError::new("duplicate termination event identity"));
            }
            if !idempotency_keys.insert(event.idempotency_key.as_str()) {
                return Err(SettlementError::new(
                    "duplicate termination idempotency key",
                ));
            }
            if event.recompute_event_hash()? != event.event_hash {
                return Err(SettlementError::new("termination event hash mismatch"));
            }
        }
        let mut snapshot = Self {
            events,
            state_hash: String::new(),
        };
        snapshot.state_hash = snapshot.compute_state_hash()?;
        Ok(snapshot)
    }

    /// 返回空 快照。
    pub fn empty() -> Result<Self, SettlementError> {
        Self::new(Vec::new())
    }

    /// 返回事件在稳定 event-id 订单。
    #[must_use]
    pub fn events(&self) -> &[CompanyTerminationEventV1] {
        &self.events
    }

    /// 返回规范快照哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    fn compute_state_hash(&self) -> Result<String, SettlementError> {
        let mut payload = self.events.len().to_string();
        for event in &self.events {
            payload.push('|');
            payload.push_str(&event.event_hash);
        }
        let mut writer = writer(SNAPSHOT_HASH_DOMAIN)?;
        text(&mut writer, SNAPSHOT_DOMAIN)?;
        text(&mut writer, &payload)?;
        Ok(writer.finish_hex())
    }
}

/// 编码一个精确规范 termination-event 快照。
pub fn encode_termination_event_snapshot(
    snapshot: &TerminationEventSnapshotV1,
) -> Result<String, SettlementError> {
    let dto = SnapshotDto::from(snapshot);
    serde_json::to_string(&dto).map_err(|failure| {
        SettlementError::new(format!("event snapshot encoding failed: {failure}"))
    })
}

/// 解码且验证一个精确规范 termination-event 快照。
pub fn decode_termination_event_snapshot(
    source: &str,
) -> Result<TerminationEventSnapshotV1, SettlementError> {
    let dto: SnapshotDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("event snapshot decoding failed: {failure}"))
    })?;
    let snapshot = decode_termination_event_snapshot_dto(dto)?;
    if encode_termination_event_snapshot(&snapshot)? != source {
        return Err(SettlementError::new("event snapshot is not canonical JSON"));
    }
    Ok(snapshot)
}

/// 把已提交终止事件快照编码为版本化二进制快照。
pub fn encode_termination_event_snapshot_binary(
    snapshot: &TerminationEventSnapshotV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationEvents,
        &SnapshotDto::from(snapshot),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("event snapshot binary encoding failed: {failure}"))
    })
}

/// 严格解码版本化二进制已提交终止事件快照并重算事件与根哈希。
pub fn decode_termination_event_snapshot_binary(
    source: &[u8],
) -> Result<TerminationEventSnapshotV1, SettlementError> {
    let dto: SnapshotDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationEvents,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("event snapshot binary decoding failed: {failure}"))
    })?;
    decode_termination_event_snapshot_dto(dto)
}

fn decode_termination_event_snapshot_dto(
    dto: SnapshotDto,
) -> Result<TerminationEventSnapshotV1, SettlementError> {
    if dto.schema_version != SCHEMA_VERSION
        || dto.canonical_encoding_version != CANONICAL_ENCODING_VERSION
    {
        return Err(SettlementError::new(
            "event snapshot schema version mismatch",
        ));
    }
    let events = dto
        .events
        .into_iter()
        .map(EventDto::into_value)
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = TerminationEventSnapshotV1::new(events)?;
    if dto.state_hash != snapshot.state_hash {
        return Err(SettlementError::new("event snapshot hash mismatch"));
    }
    Ok(snapshot)
}

/// 稳定 settlement-domain 错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SettlementError {
    message: String,
}

impl SettlementError {
    /// 创建一个带稳定诊断文本的结算域错误。
    pub fn new(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
        }
    }

    /// 返回稳定诊断消息。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.message
    }
}

impl Display for SettlementError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.message)
    }
}

impl std::error::Error for SettlementError {}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct SnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    events: Vec<EventDto>,
    state_hash: String,
}

impl From<&TerminationEventSnapshotV1> for SnapshotDto {
    fn from(value: &TerminationEventSnapshotV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            canonical_encoding_version: CANONICAL_ENCODING_VERSION,
            events: value.events.iter().map(EventDto::from).collect(),
            state_hash: value.state_hash.clone(),
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct EventDto {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    instrument_id: String,
    kind: String,
    game_day: u64,
    company_state_hash: String,
    source_evidence_hash: String,
    fee_policy_hash: String,
    termination_fee_minor_units: i64,
    event_hash: String,
}

impl From<&CompanyTerminationEventV1> for EventDto {
    fn from(value: &CompanyTerminationEventV1) -> Self {
        Self {
            event_id: value.event_id.clone(),
            idempotency_key: value.idempotency_key.clone(),
            company_id: value.company_id.clone(),
            instrument_id: value.instrument_id.clone(),
            kind: value.kind.persisted_name().to_owned(),
            game_day: value.game_day,
            company_state_hash: value.company_state_hash.clone(),
            source_evidence_hash: value.source_evidence_hash.clone(),
            fee_policy_hash: value.fee_policy_hash.clone(),
            termination_fee_minor_units: value.termination_fee.minor_units(),
            event_hash: value.event_hash.clone(),
        }
    }
}

impl EventDto {
    fn into_value(self) -> Result<CompanyTerminationEventV1, SettlementError> {
        let kind = parse_kind(&self.kind)?;
        CompanyTerminationEventV1::new(
            self.event_id,
            self.idempotency_key,
            self.company_id,
            self.instrument_id,
            kind,
            self.game_day,
            self.company_state_hash,
            self.source_evidence_hash,
            self.fee_policy_hash,
            Money::from_minor_units(self.termination_fee_minor_units),
            self.event_hash,
        )
    }
}

fn parse_kind(value: &str) -> Result<TerminationKindV1, SettlementError> {
    if value == "STOCK_DELIST" {
        Ok(TerminationKindV1::StockDelist)
    } else {
        Err(SettlementError::new("unknown termination kind"))
    }
}

fn writer(domain: &str) -> Result<CanonicalWriter, SettlementError> {
    CanonicalWriter::new(domain)
        .map_err(|failure| SettlementError::new(format!("settlement hash failed: {failure}")))
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(format!("settlement hash failed: {failure}")))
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
            "{label} must contain visible ASCII without spaces"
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
            "{label} must contain 64 lower-case hex characters"
        )));
    }
    Ok(value)
}

fn require_non_negative(value: Money) -> Result<Money, SettlementError> {
    if value.is_negative() {
        return Err(SettlementError::new("termination fee must be non-negative"));
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settlement_codec_corruption_matrix::{canonical_round_trip, exercise_codec};

    const FIXTURE: &str =
        include_str!("../../../fixtures/settlement/termination-event-snapshot-v1.properties");
    const JSON: &str =
        include_str!("../../../fixtures/settlement/termination-event-snapshot-v1.json");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    #[test]
    fn event_snapshot_matches_java_hashes_and_json() -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = decode_termination_event_snapshot(JSON.trim_end_matches(['\r', '\n']))?;
        assert_eq!(snapshot.state_hash(), value("SnapshotStateHash")?);
        assert_eq!(snapshot.events()[0].event_hash(), value("EventHash")?);
        let expected_fee: i64 = value("TerminationFeeMinorUnits")?.parse()?;
        assert_eq!(
            snapshot.events()[0].termination_fee().minor_units(),
            expected_fee
        );
        assert_eq!(
            encode_termination_event_snapshot(&snapshot)?,
            JSON.trim_end_matches(['\r', '\n'])
        );
        Ok(())
    }

    #[test]
    fn event_snapshot_rejects_tampering() {
        let changed = JSON.replace(
            "\"termination_fee_minor_units\":250000",
            "\"termination_fee_minor_units\":250001",
        );
        assert!(decode_termination_event_snapshot(&changed).is_err());
    }

    #[test]
    fn event_snapshot_stays_canonical_or_rejects_fixed_seed_corruption(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = JSON.trim_end_matches(['\r', '\n']);
        exercise_codec("event-snapshot", source, |candidate| {
            canonical_round_trip(
                decode_termination_event_snapshot(candidate),
                encode_termination_event_snapshot,
            )
        })?;

        let empty = TerminationEventSnapshotV1::empty()?;
        let encoded = encode_termination_event_snapshot(&empty)?;
        exercise_codec("event-snapshot/empty", &encoded, |candidate| {
            canonical_round_trip(
                decode_termination_event_snapshot(candidate),
                encode_termination_event_snapshot,
            )
        })
    }
}
