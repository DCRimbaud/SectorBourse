//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/runtime_fill_snapshot_codec.rs
//! Crate：sxb-application
//!
//! 职责：
//!   按冻结字段顺序和可空字段规则严格编解码成交 owner 快照及独立市场状态，并验证规范源文本与状态哈希。
//!
//! 边界与不变量：
//!   不访问文件、存档、UI、JNI 或发布路径。
//!
//! 已知风险：
//!   字段顺序、枚举名称和数组顺序任一处漂移都会破坏冻结跨语言兼容向量。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END
use crate::{
    ApplicationError, ApplicationErrorCode, FillStagedCommitRecordV1,
    FillStagedCommitStage3EvidenceV1, RuntimeFillSnapshotV1,
};
use serde::{Deserialize, Serialize};
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::{
    FillImpactTransitionPolicyV1, FillJournalEntryV1, FillParticipantImpactRecordV1,
    FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
    LiquidityDayState, LiquiditySnapshot,
};
use sxb_orders::{
    ExecutionIntentV1, ExecutionProjectionReasonCode, FillProposalV1, OrderFillPolicy,
    OrderRiskPriority, OrderSide, OrderSortKeyV1, OrderType, PositionLotV1, RemainderAction,
    RemainderInstructionV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm};

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;
const MAX_CANONICAL_CHARS: usize = 64 * 1024 * 1024;

/// 把一个完整成交快照编码为规范 JSON。
pub fn encode(snapshot: &RuntimeFillSnapshotV1) -> Result<String, ApplicationError> {
    let root = SnapshotDto {
        schema_version: SCHEMA_VERSION,
        canonical_encoding_version: CANONICAL_ENCODING_VERSION,
        initial_market_state_hash: snapshot
            .market_history()
            .first()
            .ok_or_else(|| failure("marketHistory must not be empty"))?
            .snapshot()
            .snapshot_hash()
            .to_owned(),
        impact_policy: PolicyDto::from(snapshot.impact_transition_policy()),
        market_history: snapshot
            .market_history()
            .iter()
            .map(MarketDto::from)
            .collect(),
        journal_records: snapshot
            .records()
            .iter()
            .map(|record| record_dto(record, snapshot.market_history()))
            .collect::<Result<Vec<_>, _>>()?,
        state_hash: snapshot.state_hash().to_owned(),
    };
    let encoded = serde_json::to_string(&root)
        .map_err(|error| failure(format!("fill snapshot JSON encoding failed: {error}")))?;
    if encoded.len() > MAX_CANONICAL_CHARS {
        return Err(failure("fill snapshot exceeds the character limit"));
    }
    Ok(encoded)
}

/// 解码一份精确规范成交快照，并重建全部域值。
pub fn decode(source: &str) -> Result<RuntimeFillSnapshotV1, ApplicationError> {
    if source.len() > MAX_CANONICAL_CHARS {
        return Err(failure("fill snapshot exceeds the character limit"));
    }
    let root: SnapshotDto = serde_json::from_str(source)
        .map_err(|error| failure(format!("fill snapshot JSON decoding failed: {error}")))?;
    if root.schema_version != SCHEMA_VERSION {
        return Err(failure("schema_version mismatch"));
    }
    if root.canonical_encoding_version != CANONICAL_ENCODING_VERSION {
        return Err(failure("canonical_encoding_version mismatch"));
    }
    let policy = policy_from_dto(&root.impact_policy)?;
    let history = root
        .market_history
        .iter()
        .map(market_from_dto)
        .collect::<Result<Vec<_>, _>>()?;
    let records = root
        .journal_records
        .iter()
        .map(|record| record_from_dto(record, &history))
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = RuntimeFillSnapshotV1::new(history, records, policy)?;
    if root.initial_market_state_hash
        != snapshot
            .market_history()
            .first()
            .ok_or_else(|| failure("marketHistory must not be empty"))?
            .snapshot()
            .snapshot_hash()
    {
        return Err(failure("initial_market_state_hash mismatch"));
    }
    if root.state_hash != snapshot.state_hash() {
        return Err(failure("state_hash mismatch"));
    }
    if encode(&snapshot)? != source {
        return Err(failure("fill snapshot is not canonical"));
    }
    Ok(snapshot)
}

pub(crate) fn decode_market_state(
    source: &str,
) -> Result<FillStagedCommitMarketStateV1, ApplicationError> {
    if source.len() > MAX_CANONICAL_CHARS {
        return Err(failure("market state exceeds the character limit"));
    }
    let dto: MarketDto = serde_json::from_str(source)
        .map_err(|error| failure(format!("market state JSON decoding failed: {error}")))?;
    let state = market_from_dto(&dto)?;
    if encode_market_state(&state)? != source {
        return Err(failure("market state is not canonical"));
    }
    Ok(state)
}

pub(crate) fn encode_market_state(
    state: &FillStagedCommitMarketStateV1,
) -> Result<String, ApplicationError> {
    let encoded = serde_json::to_string(&MarketDto::from(state))
        .map_err(|error| failure(format!("market state JSON encoding failed: {error}")))?;
    if encoded.len() > MAX_CANONICAL_CHARS {
        return Err(failure("market state exceeds the character limit"));
    }
    Ok(encoded)
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    initial_market_state_hash: String,
    impact_policy: PolicyDto,
    market_history: Vec<MarketDto>,
    journal_records: Vec<RecordDto>,
    state_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PolicyDto {
    pressure_retention_ppm: i64,
    pressure_per_turnover_bps: i64,
    player_pressure_cap_bps: i64,
    regime_pressure_target_bps: i64,
    math_algorithm_version: String,
    policy_hash: String,
}

impl From<&FillImpactTransitionPolicyV1> for PolicyDto {
    fn from(value: &FillImpactTransitionPolicyV1) -> Self {
        Self {
            pressure_retention_ppm: value.pressure_retention_ppm().ppm(),
            pressure_per_turnover_bps: value.pressure_per_turnover_bps().minor_units(),
            player_pressure_cap_bps: value.player_pressure_cap_bps().minor_units(),
            regime_pressure_target_bps: value.regime_pressure_target_bps().minor_units(),
            math_algorithm_version: value.math_algorithm_version().to_owned(),
            policy_hash: value.policy_hash().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct MarketDto {
    snapshot: SnapshotStateDto,
    day_state: DayStateDto,
    impact_state: ImpactStateDto,
    instrument_status: String,
    availability: String,
    executable_price_raw: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    participant_context_payload: Option<String>,
}

impl From<&FillStagedCommitMarketStateV1> for MarketDto {
    fn from(value: &FillStagedCommitMarketStateV1) -> Self {
        Self {
            snapshot: SnapshotStateDto::from(value.snapshot()),
            day_state: DayStateDto::from(value.day_state()),
            impact_state: ImpactStateDto::from(value.impact_state()),
            instrument_status: value.instrument_status().persisted_name().to_owned(),
            availability: value.availability().persisted_name().to_owned(),
            executable_price_raw: value.executable_price().raw(),
            participant_context_payload: value
                .participant_context()
                .map(|context| context.canonical_payload().to_owned()),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SnapshotStateDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    lot_size_units: i64,
    base_volume_at_open_units: i64,
    tick_budget_units: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    permanent_impact_bps: i64,
    temporary_impact_cap_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
}

impl From<&sxb_market::LiquiditySnapshot> for SnapshotStateDto {
    fn from(value: &sxb_market::LiquiditySnapshot) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            tick: value.tick(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            clean_mark_raw: value.clean_mark().raw(),
            bid_raw: value.bid().raw(),
            ask_raw: value.ask().raw(),
            spread_bps: value.spread_bps().minor_units(),
            effective_spread_bps: value.effective_spread_bps().minor_units(),
            lot_size_units: value.lot_size_units().units(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            tick_budget_units: value.tick_budget().units(),
            daily_player_budget_units: value.daily_player_budget().units(),
            daily_player_consumed_units: value.daily_player_consumed().units(),
            permanent_impact_bps: value.permanent_impact().minor_units(),
            temporary_impact_cap_bps: value.temporary_impact_cap_bps().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            impact_state_version: value.impact_state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: value.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            state_version: value.state_version(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct DayStateDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    day_id: u64,
    generation_id: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    base_volume_at_open_units: i64,
    ticks_per_day: u32,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_cumulative_budget_units: Vec<i64>,
    tick_budget_units: Vec<i64>,
    tick_allocation_curve_hash: String,
    effective_player_participation_ppm: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    tick_consumed_units: Vec<i64>,
    tick_cursor: u64,
    last_committed_fill_seq: u64,
    state_version: u64,
}

impl From<&sxb_market::LiquidityDayState> for DayStateDto {
    fn from(value: &sxb_market::LiquidityDayState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            ticks_per_day: value.ticks_per_day(),
            tick_allocation_policy_version: value.tick_allocation_policy_version(),
            tick_allocation_policy_hash: value.tick_allocation_policy_hash().to_owned(),
            tick_cumulative_budget_units: value
                .tick_cumulative_budget()
                .iter()
                .map(|quantity| quantity.units())
                .collect(),
            tick_budget_units: value
                .tick_budget()
                .iter()
                .map(|quantity| quantity.units())
                .collect(),
            tick_allocation_curve_hash: value.tick_allocation_curve_hash().to_owned(),
            effective_player_participation_ppm: value.effective_player_participation_ppm().ppm(),
            daily_player_budget_units: value.daily_player_budget().units(),
            daily_player_consumed_units: value.daily_player_consumed().units(),
            tick_consumed_units: value
                .tick_consumed()
                .iter()
                .map(|quantity| quantity.units())
                .collect(),
            tick_cursor: value.tick_cursor(),
            last_committed_fill_seq: value.last_committed_fill_seq(),
            state_version: value.state_version(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ImpactStateDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
}

impl From<&sxb_market::ImpactState> for ImpactStateDto {
    fn from(value: &sxb_market::ImpactState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            permanent_impact_bps: value.permanent_impact().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            last_pressure_input_hash: value.last_pressure_input_hash().map(str::to_owned),
            last_pressure_fill_id: value.last_pressure_fill_id().map(str::to_owned),
            last_decay_tick: value.last_decay_tick(),
            last_fill_seq: value.last_fill_seq(),
            math_algorithm_version: value.math_algorithm_version().to_owned(),
            state_version: value.state_version(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct RecordDto {
    fill_id: String,
    account_id: String,
    generation_id: String,
    before_market_index: usize,
    after_market_index: usize,
    intent: IntentDto,
    proposal: ProposalDto,
    remainder_instruction: Option<RemainderDto>,
    transaction: TransactionDto,
    fee_minor_units: i64,
    ledger_staging_token_id: String,
    attribution: AttributionDto,
    journal: JournalDto,
    impact_policy: PolicyDto,
    stage3_evidence: Option<Stage3Dto>,
}

fn record_dto(
    value: &FillStagedCommitRecordV1,
    history: &[FillStagedCommitMarketStateV1],
) -> Result<RecordDto, ApplicationError> {
    let before = index_of(history, value.before_market_state())
        .ok_or_else(|| failure("record before market state is absent from history"))?;
    let after = index_of(history, value.after_market_state())
        .ok_or_else(|| failure("record after market state is absent from history"))?;
    Ok(RecordDto {
        fill_id: value.fill_id().to_owned(),
        account_id: value.account_id().to_owned(),
        generation_id: value.generation_id().to_string(),
        before_market_index: before,
        after_market_index: after,
        intent: IntentDto::from(value.intent()),
        proposal: ProposalDto::from(value.proposal()),
        remainder_instruction: value.remainder_instruction().map(RemainderDto::from),
        transaction: TransactionDto::from(value.ledger_transaction()),
        fee_minor_units: value.fee().minor_units(),
        ledger_staging_token_id: value.ledger_staging_token_id().to_owned(),
        attribution: AttributionDto::from(value.attribution_record()),
        journal: JournalDto::from(value.journal_entry()),
        impact_policy: PolicyDto::from(value.impact_transition_policy()),
        stage3_evidence: value.stage3_evidence().map(Stage3Dto::from),
    })
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct IntentDto {
    intent_id: String,
    client_request_id: String,
    generation_id: String,
    instrument_id: String,
    side: String,
    quantity_units: i64,
    order_type: String,
    fill_policy: String,
    limit_price_raw: Option<i64>,
    trigger_price_raw: Option<i64>,
    protection_bps: Option<i64>,
    sort_risk_priority: String,
    sort_price_priority_raw: i64,
    sort_created_moment: u64,
    sort_sequence_no: u64,
    sort_order_id: String,
}

impl From<&ExecutionIntentV1> for IntentDto {
    fn from(value: &ExecutionIntentV1) -> Self {
        Self {
            intent_id: value.intent_id().to_owned(),
            client_request_id: value.client_request_id().to_owned(),
            generation_id: value.generation_id().to_string(),
            instrument_id: value.instrument_id().to_owned(),
            side: value.side().persisted_name().to_owned(),
            quantity_units: value.quantity().units(),
            order_type: value.order_type().persisted_name().to_owned(),
            fill_policy: value.fill_policy().persisted_name().to_owned(),
            limit_price_raw: value.limit_price().map(|price| price.raw()),
            trigger_price_raw: value.trigger_price().map(|price| price.raw()),
            protection_bps: value.protection_bps().map(|rate| rate.minor_units()),
            sort_risk_priority: risk_priority_name(value.sort_key().risk_priority()).to_owned(),
            sort_price_priority_raw: value.sort_key().price_priority().raw(),
            sort_created_moment: value.sort_key().created_moment(),
            sort_sequence_no: value.sort_key().sequence_no(),
            sort_order_id: value.sort_key().order_id().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ProposalDto {
    proposal_id: String,
    intent_id: String,
    generation_id: String,
    tick: u64,
    executable_quantity_units: i64,
    reference_price_raw: i64,
    fill_price_raw: i64,
    temporary_impact_bps: i64,
    requested_permanent_impact_bps: i64,
    realized_permanent_impact_bps: i64,
    remainder_instruction_id: Option<String>,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
}

impl From<&FillProposalV1> for ProposalDto {
    fn from(value: &FillProposalV1) -> Self {
        Self {
            proposal_id: value.proposal_id().to_owned(),
            intent_id: value.intent_id().to_owned(),
            generation_id: value.generation_id().to_string(),
            tick: value.tick(),
            executable_quantity_units: value.executable_quantity().units(),
            reference_price_raw: value.reference_price().raw(),
            fill_price_raw: value.fill_price().raw(),
            temporary_impact_bps: value.temporary_impact_bps().minor_units(),
            requested_permanent_impact_bps: value.requested_permanent_impact_bps().minor_units(),
            realized_permanent_impact_bps: value.realized_permanent_impact_bps().minor_units(),
            remainder_instruction_id: value.remainder_instruction_id().map(str::to_owned),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct RemainderDto {
    remainder_instruction_id: String,
    intent_id: String,
    remaining_quantity_units: i64,
    action: String,
    reason_code: String,
}

impl From<&RemainderInstructionV1> for RemainderDto {
    fn from(value: &RemainderInstructionV1) -> Self {
        Self {
            remainder_instruction_id: value.remainder_instruction_id().to_owned(),
            intent_id: value.intent_id().to_owned(),
            remaining_quantity_units: value.remaining_quantity().units(),
            action: value.action().persisted_name().to_owned(),
            reason_code: value.reason_code().persisted_name().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TransactionDto {
    transaction_id: String,
    account_id: String,
    idempotency_key: String,
    tick: u64,
    kind: String,
    status: String,
    source_event_id: Option<String>,
    source_business_key: Option<String>,
    termination_batch_identity_hash: Option<String>,
    settlement_cashflow_version: Option<u32>,
    postings: Vec<PostingDto>,
}

impl From<&LedgerTransaction> for TransactionDto {
    fn from(value: &LedgerTransaction) -> Self {
        Self {
            transaction_id: value.transaction_id().to_owned(),
            account_id: value.account_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            tick: value.tick(),
            kind: value.kind().persisted_name().to_owned(),
            status: value.status().persisted_name().to_owned(),
            source_event_id: value.source_event_id().map(str::to_owned),
            source_business_key: value.source_business_key().map(str::to_owned),
            termination_batch_identity_hash: value
                .termination_batch_identity_hash()
                .map(str::to_owned),
            settlement_cashflow_version: value.settlement_cashflow_version(),
            postings: value.postings().iter().map(PostingDto::from).collect(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PostingDto {
    account_code: String,
    debit_minor_units: i64,
    credit_minor_units: i64,
    instrument_id: Option<String>,
    quantity_units: Option<i64>,
    termination_batch_identity_hash: Option<String>,
    settlement_cashflow_version: Option<u32>,
    memo_key: Option<String>,
}

impl From<&sxb_ledger::LedgerPosting> for PostingDto {
    fn from(value: &sxb_ledger::LedgerPosting) -> Self {
        Self {
            account_code: value.account_code().persisted_name().to_owned(),
            debit_minor_units: value.debit_amount().minor_units(),
            credit_minor_units: value.credit_amount().minor_units(),
            instrument_id: value.instrument_id().map(str::to_owned),
            quantity_units: value.quantity(),
            termination_batch_identity_hash: value
                .termination_batch_identity_hash()
                .map(str::to_owned),
            settlement_cashflow_version: value.settlement_cashflow_version(),
            memo_key: value.memo_key().map(str::to_owned),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AttributionDto {
    participant_impact_record_id: String,
    fill_id: String,
    generation_id: String,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    fill_quantity_units: i64,
    fill_price_raw: i64,
    tick_consumed_before_units: i64,
    tick_consumed_after_units: i64,
    day_consumed_before_units: i64,
    day_consumed_after_units: i64,
    permanent_impact_before_bps: i64,
    permanent_impact_after_bps: i64,
    inventory_pressure_before_bps: i64,
    inventory_pressure_after_bps: i64,
    snapshot_before_hash: String,
    snapshot_after_hash: String,
    day_state_before_hash: String,
    day_state_after_hash: String,
    impact_state_before_hash: String,
    impact_state_after_hash: String,
    ledger_transaction_id: String,
}

impl From<&FillParticipantImpactRecordV1> for AttributionDto {
    fn from(value: &FillParticipantImpactRecordV1) -> Self {
        Self {
            participant_impact_record_id: value.participant_impact_record_id().to_owned(),
            fill_id: value.fill_id().to_owned(),
            generation_id: value.generation_id().to_string(),
            instrument_id: value.instrument_id().to_owned(),
            tick: value.tick(),
            day_id: value.day_id(),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
            fill_quantity_units: value.fill_quantity().units(),
            fill_price_raw: value.fill_price().raw(),
            tick_consumed_before_units: value.tick_consumed_before().units(),
            tick_consumed_after_units: value.tick_consumed_after().units(),
            day_consumed_before_units: value.day_consumed_before().units(),
            day_consumed_after_units: value.day_consumed_after().units(),
            permanent_impact_before_bps: value.permanent_impact_before().minor_units(),
            permanent_impact_after_bps: value.permanent_impact_after().minor_units(),
            inventory_pressure_before_bps: value.inventory_pressure_before().minor_units(),
            inventory_pressure_after_bps: value.inventory_pressure_after().minor_units(),
            snapshot_before_hash: value.snapshot_before_hash().to_owned(),
            snapshot_after_hash: value.snapshot_after_hash().to_owned(),
            day_state_before_hash: value.day_state_before_hash().to_owned(),
            day_state_after_hash: value.day_state_after_hash().to_owned(),
            impact_state_before_hash: value.impact_state_before_hash().to_owned(),
            impact_state_after_hash: value.impact_state_after_hash().to_owned(),
            ledger_transaction_id: value.ledger_transaction_id().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct JournalDto {
    journal_idempotency_key: String,
    fill_id: String,
    generation_id: String,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    ledger_transaction_id: String,
    expected_ledger_version: u64,
    participant_impact_record_id: String,
    proposal_id: String,
    remainder_instruction_id: Option<String>,
    fill_quantity_units: i64,
    fill_price_raw: i64,
    snapshot_before_hash: String,
    snapshot_after_hash: String,
    day_state_before_hash: String,
    day_state_after_hash: String,
    impact_state_before_hash: String,
    impact_state_after_hash: String,
    impact_transition_policy_hash: String,
    stage3_evidence_hash: Option<String>,
}

impl From<&FillJournalEntryV1> for JournalDto {
    fn from(value: &FillJournalEntryV1) -> Self {
        Self {
            journal_idempotency_key: value.journal_idempotency_key().to_owned(),
            fill_id: value.fill_id().to_owned(),
            generation_id: value.generation_id().to_string(),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
            ledger_transaction_id: value.ledger_transaction_id().to_owned(),
            expected_ledger_version: value.expected_ledger_version(),
            participant_impact_record_id: value.participant_impact_record_id().to_owned(),
            proposal_id: value.proposal_id().to_owned(),
            remainder_instruction_id: value.remainder_instruction_id().map(str::to_owned),
            fill_quantity_units: value.fill_quantity().units(),
            fill_price_raw: value.fill_price().raw(),
            snapshot_before_hash: value.snapshot_before_hash().to_owned(),
            snapshot_after_hash: value.snapshot_after_hash().to_owned(),
            day_state_before_hash: value.day_state_before_hash().to_owned(),
            day_state_after_hash: value.day_state_after_hash().to_owned(),
            impact_state_before_hash: value.impact_state_before_hash().to_owned(),
            impact_state_after_hash: value.impact_state_after_hash().to_owned(),
            impact_transition_policy_hash: value.impact_transition_policy_hash().to_owned(),
            stage3_evidence_hash: value.stage3_evidence_hash().map(str::to_owned),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Stage3Dto {
    account_id: String,
    committed_lot_version: u64,
    committed_lot_payload_hash: String,
    committed_lots: Vec<LotDto>,
    consumed_lots: Vec<LotDto>,
    carrying_amount_minor_units: i64,
    instrument_id: String,
}

impl From<&crate::FillStagedCommitStage3EvidenceV1> for Stage3Dto {
    fn from(value: &crate::FillStagedCommitStage3EvidenceV1) -> Self {
        Self {
            account_id: value.account_id().to_owned(),
            committed_lot_version: value.committed_lot_version(),
            committed_lot_payload_hash: value.committed_lot_payload_hash().to_owned(),
            committed_lots: value.committed_lots().iter().map(LotDto::from).collect(),
            consumed_lots: value.consumed_lots().iter().map(LotDto::from).collect(),
            carrying_amount_minor_units: value.carrying_amount().minor_units(),
            instrument_id: value.instrument_id().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LotDto {
    lot_id: String,
    instrument_id: String,
    signed_quantity: u64,
    opened_tick: u64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}

impl From<&PositionLotV1> for LotDto {
    fn from(value: &PositionLotV1) -> Self {
        Self {
            lot_id: value.lot_id().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            signed_quantity: value.signed_quantity(),
            opened_tick: value.opened_tick(),
            cost_per_unit_minor_units: value.cost_per_unit().minor_units(),
            source_fill_id: value.source_fill_id().to_owned(),
        }
    }
}

fn policy_from_dto(value: &PolicyDto) -> Result<FillImpactTransitionPolicyV1, ApplicationError> {
    FillImpactTransitionPolicyV1::with_declared_hash(
        RatePpm::from_unit_interval(value.pressure_retention_ppm)
            .map_err(|error| failure(format!("pressure_retention_ppm invalid: {error}")))?,
        RateBps::from_minor_units(value.pressure_per_turnover_bps)
            .map_err(|error| failure(format!("pressure_per_turnover_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.player_pressure_cap_bps)
            .map_err(|error| failure(format!("player_pressure_cap_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.regime_pressure_target_bps)
            .map_err(|error| failure(format!("regime_pressure_target_bps invalid: {error}")))?,
        value.math_algorithm_version.clone(),
        value.policy_hash.clone(),
    )
    .map_err(|error| failure(format!("impact policy invalid: {error}")))
}

fn market_from_dto(value: &MarketDto) -> Result<FillStagedCommitMarketStateV1, ApplicationError> {
    let state = FillStagedCommitMarketStateV1::with_execution(
        snapshot_from_dto(&value.snapshot)?,
        day_state_from_dto(&value.day_state)?,
        impact_state_from_dto(&value.impact_state)?,
        InstrumentStatus::from_persisted_name(&value.instrument_status)
            .ok_or_else(|| failure("instrument_status is invalid"))?,
        InstrumentAvailability::from_persisted_name(&value.availability)
            .ok_or_else(|| failure("availability is invalid"))?,
        Price::from_raw(value.executable_price_raw)
            .map_err(|error| failure(format!("executable_price_raw invalid: {error}")))?,
    )
    .map_err(|error| failure(format!("market state invalid: {error}")))?;
    let context = value
        .participant_context_payload
        .as_deref()
        .map(sxb_market::decode_participant_market_context_v1)
        .transpose()
        .map_err(|error| failure(format!("participant context payload invalid: {error}")))?;
    state
        .with_participant_context(context)
        .map_err(|error| failure(format!("market state invalid: {error}")))
}

fn snapshot_from_dto(value: &SnapshotStateDto) -> Result<LiquiditySnapshot, ApplicationError> {
    LiquiditySnapshot::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id.clone(),
        value.tick,
        value.day_id,
        value.generation_id.clone(),
        Price::from_raw(value.clean_mark_raw)
            .map_err(|error| failure(format!("clean_mark_raw invalid: {error}")))?,
        Price::from_raw(value.bid_raw)
            .map_err(|error| failure(format!("bid_raw invalid: {error}")))?,
        Price::from_raw(value.ask_raw)
            .map_err(|error| failure(format!("ask_raw invalid: {error}")))?,
        RateBps::from_minor_units(value.spread_bps)
            .map_err(|error| failure(format!("spread_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.effective_spread_bps)
            .map_err(|error| failure(format!("effective_spread_bps invalid: {error}")))?,
        Quantity::from_units(value.lot_size_units)
            .map_err(|error| failure(format!("lot_size_units invalid: {error}")))?,
        Quantity::from_units(value.base_volume_at_open_units)
            .map_err(|error| failure(format!("base_volume_at_open_units invalid: {error}")))?,
        Quantity::from_units(value.tick_budget_units)
            .map_err(|error| failure(format!("tick_budget_units invalid: {error}")))?,
        Quantity::from_units(value.daily_player_budget_units)
            .map_err(|error| failure(format!("daily_player_budget_units invalid: {error}")))?,
        Quantity::from_units(value.daily_player_consumed_units)
            .map_err(|error| failure(format!("daily_player_consumed_units invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact_bps)
            .map_err(|error| failure(format!("permanent_impact_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.temporary_impact_cap_bps)
            .map_err(|error| failure(format!("temporary_impact_cap_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact_cap_bps)
            .map_err(|error| failure(format!("permanent_impact_cap_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_bps)
            .map_err(|error| failure(format!("inventory_pressure_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_cap_bps)
            .map_err(|error| failure(format!("inventory_pressure_cap_bps invalid: {error}")))?,
        value.impact_state_version,
        value.impact_state_hash.clone(),
        value.liquidity_policy_version,
        value.liquidity_policy_hash.clone(),
        value.market_base_snapshot_hash.clone(),
        value.participant_open_input_id.clone(),
        value.participant_open_input_hash.clone(),
        value.participant_liquidity_input_id.clone(),
        value.participant_liquidity_input_hash.clone(),
        value.state_version,
    )
    .map_err(|error| failure(format!("liquidity snapshot invalid: {error}")))
}

fn day_state_from_dto(value: &DayStateDto) -> Result<LiquidityDayState, ApplicationError> {
    LiquidityDayState::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id.clone(),
        value.day_id,
        value.generation_id.clone(),
        value.liquidity_policy_version,
        value.liquidity_policy_hash.clone(),
        value.participant_open_input_id.clone(),
        value.participant_open_input_hash.clone(),
        Quantity::from_units(value.base_volume_at_open_units)
            .map_err(|error| failure(format!("base_volume_at_open_units invalid: {error}")))?,
        value.ticks_per_day,
        value.tick_allocation_policy_version,
        value.tick_allocation_policy_hash.clone(),
        quantity_list(&value.tick_cumulative_budget_units)?,
        quantity_list(&value.tick_budget_units)?,
        value.tick_allocation_curve_hash.clone(),
        RatePpm::from_unit_interval(value.effective_player_participation_ppm)
            .map_err(|error| failure(format!("participation ppm invalid: {error}")))?,
        Quantity::from_units(value.daily_player_budget_units)
            .map_err(|error| failure(format!("daily_player_budget_units invalid: {error}")))?,
        Quantity::from_units(value.daily_player_consumed_units)
            .map_err(|error| failure(format!("daily_player_consumed_units invalid: {error}")))?,
        quantity_list(&value.tick_consumed_units)?,
        value.tick_cursor,
        value.last_committed_fill_seq,
        value.state_version,
    )
    .map_err(|error| failure(format!("liquidity day-state invalid: {error}")))
}

fn impact_state_from_dto(value: &ImpactStateDto) -> Result<ImpactState, ApplicationError> {
    ImpactState::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id.clone(),
        RateBps::from_minor_units(value.permanent_impact_bps)
            .map_err(|error| failure(format!("permanent_impact_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact_cap_bps)
            .map_err(|error| failure(format!("permanent_impact_cap_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_bps)
            .map_err(|error| failure(format!("inventory_pressure_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_cap_bps)
            .map_err(|error| failure(format!("inventory_pressure_cap_bps invalid: {error}")))?,
        value.last_pressure_input_hash.clone(),
        value.last_pressure_fill_id.clone(),
        value.last_decay_tick,
        value.last_fill_seq,
        value.math_algorithm_version.clone(),
        value.state_version,
    )
    .map_err(|error| failure(format!("impact state invalid: {error}")))
}

fn record_from_dto(
    value: &RecordDto,
    history: &[FillStagedCommitMarketStateV1],
) -> Result<FillStagedCommitRecordV1, ApplicationError> {
    let before = history
        .get(value.before_market_index)
        .ok_or_else(|| failure("before_market_index is outside history"))?;
    let after = history
        .get(value.after_market_index)
        .ok_or_else(|| failure("after_market_index is outside history"))?;
    FillStagedCommitRecordV1::new_envelope(
        value.fill_id.clone(),
        value.account_id.clone(),
        GenerationId::parse(&value.generation_id)
            .map_err(|error| failure(format!("record generation invalid: {error}")))?,
        before.clone(),
        after.clone(),
        intent_from_dto(&value.intent)?,
        proposal_from_dto(&value.proposal)?,
        value
            .remainder_instruction
            .as_ref()
            .map(remainder_from_dto)
            .transpose()?,
        transaction_from_dto(&value.transaction)?,
        Money::from_minor_units(value.fee_minor_units),
        value.ledger_staging_token_id.clone(),
        attribution_from_dto(&value.attribution)?,
        journal_from_dto(&value.journal)?,
        policy_from_dto(&value.impact_policy)?,
        value
            .stage3_evidence
            .as_ref()
            .map(stage3_from_dto)
            .transpose()?,
    )
}

fn intent_from_dto(value: &IntentDto) -> Result<ExecutionIntentV1, ApplicationError> {
    ExecutionIntentV1::new(
        value.intent_id.clone(),
        value.client_request_id.clone(),
        GenerationId::parse(&value.generation_id)
            .map_err(|error| failure(format!("intent generation invalid: {error}")))?,
        value.instrument_id.clone(),
        parse_side(&value.side)?,
        Quantity::from_units(value.quantity_units)
            .map_err(|error| failure(format!("quantity_units invalid: {error}")))?,
        parse_order_type(&value.order_type)?,
        parse_fill_policy(&value.fill_policy)?,
        optional_price(value.limit_price_raw)?,
        optional_price(value.trigger_price_raw)?,
        optional_rate(value.protection_bps)?,
        OrderSortKeyV1::new(
            parse_risk_priority(&value.sort_risk_priority)?,
            Price::from_raw(value.sort_price_priority_raw)
                .map_err(|error| failure(format!("sort_price_priority_raw invalid: {error}")))?,
            value.sort_created_moment,
            value.sort_sequence_no,
            value.sort_order_id.clone(),
        )
        .map_err(|error| failure(format!("sort key invalid: {error}")))?,
    )
    .map_err(|error| failure(format!("intent invalid: {error}")))
}

fn proposal_from_dto(value: &ProposalDto) -> Result<FillProposalV1, ApplicationError> {
    FillProposalV1::new(
        value.proposal_id.clone(),
        value.intent_id.clone(),
        GenerationId::parse(&value.generation_id)
            .map_err(|error| failure(format!("proposal generation invalid: {error}")))?,
        value.tick,
        Quantity::from_units(value.executable_quantity_units)
            .map_err(|error| failure(format!("executable_quantity_units invalid: {error}")))?,
        Price::from_raw(value.reference_price_raw)
            .map_err(|error| failure(format!("reference_price_raw invalid: {error}")))?,
        Price::from_raw(value.fill_price_raw)
            .map_err(|error| failure(format!("fill_price_raw invalid: {error}")))?,
        RateBps::from_minor_units(value.temporary_impact_bps)
            .map_err(|error| failure(format!("temporary_impact_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.requested_permanent_impact_bps)
            .map_err(|error| failure(format!("requested_permanent_impact_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.realized_permanent_impact_bps)
            .map_err(|error| failure(format!("realized_permanent_impact_bps invalid: {error}")))?,
        value.remainder_instruction_id.clone(),
        value.participant_liquidity_input_hash.clone(),
        value.market_base_snapshot_hash.clone(),
    )
    .map_err(|error| failure(format!("proposal invalid: {error}")))
}

fn remainder_from_dto(value: &RemainderDto) -> Result<RemainderInstructionV1, ApplicationError> {
    RemainderInstructionV1::new(
        value.remainder_instruction_id.clone(),
        value.intent_id.clone(),
        Quantity::from_units(value.remaining_quantity_units)
            .map_err(|error| failure(format!("remaining_quantity_units invalid: {error}")))?,
        parse_remainder_action(&value.action)?,
        parse_projection_reason(&value.reason_code)?,
    )
    .map_err(|error| failure(format!("remainder invalid: {error}")))
}

fn transaction_from_dto(value: &TransactionDto) -> Result<LedgerTransaction, ApplicationError> {
    let postings = value
        .postings
        .iter()
        .map(posting_from_dto)
        .collect::<Result<Vec<_>, _>>()?;
    LedgerTransaction::new(
        value.transaction_id.clone(),
        value.account_id.clone(),
        value.idempotency_key.clone(),
        value.tick,
        LedgerTransactionKind::from_persisted_name(&value.kind)
            .ok_or_else(|| failure("transaction kind is invalid"))?,
        LedgerStatus::from_persisted_name(&value.status)
            .ok_or_else(|| failure("transaction status is invalid"))?,
        value.source_event_id.clone(),
        value.source_business_key.clone(),
        value.termination_batch_identity_hash.clone(),
        value.settlement_cashflow_version,
        postings,
    )
    .map_err(|error| failure(format!("ledger transaction invalid: {error}")))
}

fn posting_from_dto(value: &PostingDto) -> Result<LedgerPosting, ApplicationError> {
    LedgerPosting::new(
        AccountCode::from_persisted_name(&value.account_code)
            .ok_or_else(|| failure("posting account_code is invalid"))?,
        Money::from_minor_units(value.debit_minor_units),
        Money::from_minor_units(value.credit_minor_units),
        value.instrument_id.clone(),
        value.quantity_units,
        value.termination_batch_identity_hash.clone(),
        value.settlement_cashflow_version,
        value.memo_key.clone(),
    )
    .map_err(|error| failure(format!("ledger posting invalid: {error}")))
}

fn attribution_from_dto(
    value: &AttributionDto,
) -> Result<FillParticipantImpactRecordV1, ApplicationError> {
    FillParticipantImpactRecordV1::new(
        value.participant_impact_record_id.clone(),
        value.fill_id.clone(),
        GenerationId::parse(&value.generation_id)
            .map_err(|error| failure(format!("attribution generation invalid: {error}")))?,
        value.instrument_id.clone(),
        value.tick,
        value.day_id,
        value.participant_liquidity_input_hash.clone(),
        value.market_base_snapshot_hash.clone(),
        Quantity::from_units(value.fill_quantity_units)
            .map_err(|error| failure(format!("fill_quantity_units invalid: {error}")))?,
        Price::from_raw(value.fill_price_raw)
            .map_err(|error| failure(format!("fill_price_raw invalid: {error}")))?,
        Quantity::from_units(value.tick_consumed_before_units)
            .map_err(|error| failure(format!("tick_consumed_before_units invalid: {error}")))?,
        Quantity::from_units(value.tick_consumed_after_units)
            .map_err(|error| failure(format!("tick_consumed_after_units invalid: {error}")))?,
        Quantity::from_units(value.day_consumed_before_units)
            .map_err(|error| failure(format!("day_consumed_before_units invalid: {error}")))?,
        Quantity::from_units(value.day_consumed_after_units)
            .map_err(|error| failure(format!("day_consumed_after_units invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact_before_bps)
            .map_err(|error| failure(format!("permanent_impact_before_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact_after_bps)
            .map_err(|error| failure(format!("permanent_impact_after_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_before_bps)
            .map_err(|error| failure(format!("inventory_pressure_before_bps invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_after_bps)
            .map_err(|error| failure(format!("inventory_pressure_after_bps invalid: {error}")))?,
        value.snapshot_before_hash.clone(),
        value.snapshot_after_hash.clone(),
        value.day_state_before_hash.clone(),
        value.day_state_after_hash.clone(),
        value.impact_state_before_hash.clone(),
        value.impact_state_after_hash.clone(),
        value.ledger_transaction_id.clone(),
    )
    .map_err(|error| failure(format!("attribution invalid: {error}")))
}

fn journal_from_dto(value: &JournalDto) -> Result<FillJournalEntryV1, ApplicationError> {
    FillJournalEntryV1::new(
        value.journal_idempotency_key.clone(),
        value.fill_id.clone(),
        GenerationId::parse(&value.generation_id)
            .map_err(|error| failure(format!("journal generation invalid: {error}")))?,
        value.participant_liquidity_input_hash.clone(),
        value.market_base_snapshot_hash.clone(),
        value.ledger_transaction_id.clone(),
        value.expected_ledger_version,
        value.participant_impact_record_id.clone(),
        value.proposal_id.clone(),
        value.remainder_instruction_id.clone(),
        Quantity::from_units(value.fill_quantity_units)
            .map_err(|error| failure(format!("fill_quantity_units invalid: {error}")))?,
        Price::from_raw(value.fill_price_raw)
            .map_err(|error| failure(format!("fill_price_raw invalid: {error}")))?,
        value.snapshot_before_hash.clone(),
        value.snapshot_after_hash.clone(),
        value.day_state_before_hash.clone(),
        value.day_state_after_hash.clone(),
        value.impact_state_before_hash.clone(),
        value.impact_state_after_hash.clone(),
        value.impact_transition_policy_hash.clone(),
        value.stage3_evidence_hash.clone(),
    )
    .map_err(|error| failure(format!("journal invalid: {error}")))
}

fn stage3_from_dto(
    value: &Stage3Dto,
) -> Result<FillStagedCommitStage3EvidenceV1, ApplicationError> {
    FillStagedCommitStage3EvidenceV1::new(
        value.account_id.clone(),
        value.committed_lot_version,
        value.committed_lot_payload_hash.clone(),
        value
            .committed_lots
            .iter()
            .map(lot_from_dto)
            .collect::<Result<Vec<_>, _>>()?,
        value
            .consumed_lots
            .iter()
            .map(lot_from_dto)
            .collect::<Result<Vec<_>, _>>()?,
        Money::from_minor_units(value.carrying_amount_minor_units),
        value.instrument_id.clone(),
    )
    .map_err(|error| failure(format!("Stage 3 evidence invalid: {error}")))
}

fn lot_from_dto(value: &LotDto) -> Result<PositionLotV1, ApplicationError> {
    PositionLotV1::new(
        value.lot_id.clone(),
        value.instrument_id.clone(),
        value.signed_quantity,
        value.opened_tick,
        Money::from_minor_units(value.cost_per_unit_minor_units),
        value.source_fill_id.clone(),
    )
    .map_err(|error| failure(format!("position lot invalid: {error}")))
}

fn quantity_list(values: &[i64]) -> Result<Vec<Quantity>, ApplicationError> {
    values
        .iter()
        .map(|value| {
            Quantity::from_units(*value)
                .map_err(|error| failure(format!("quantity list invalid: {error}")))
        })
        .collect()
}

fn optional_price(value: Option<i64>) -> Result<Option<Price>, ApplicationError> {
    value
        .map(|value| {
            Price::from_raw(value).map_err(|error| failure(format!("price invalid: {error}")))
        })
        .transpose()
}

fn optional_rate(value: Option<i64>) -> Result<Option<RateBps>, ApplicationError> {
    value
        .map(|value| {
            RateBps::from_minor_units(value)
                .map_err(|error| failure(format!("rate invalid: {error}")))
        })
        .transpose()
}

fn parse_side(value: &str) -> Result<OrderSide, ApplicationError> {
    OrderSide::from_persisted_name(value).ok_or_else(|| failure("order side is invalid"))
}

fn parse_order_type(value: &str) -> Result<OrderType, ApplicationError> {
    match value {
        "MARKET" => Ok(OrderType::Market),
        "LIMIT" => Ok(OrderType::Limit),
        "BASIC_STOP" => Ok(OrderType::BasicStop),
        _ => Err(failure("order type is invalid")),
    }
}

fn parse_fill_policy(value: &str) -> Result<OrderFillPolicy, ApplicationError> {
    match value {
        "PARTIAL_CANCEL" => Ok(OrderFillPolicy::PartialCancel),
        "REMAINING_ACTIVE" => Ok(OrderFillPolicy::RemainingActive),
        "DAY" => Ok(OrderFillPolicy::Day),
        _ => Err(failure("fill policy is invalid")),
    }
}

fn parse_risk_priority(value: &str) -> Result<OrderRiskPriority, ApplicationError> {
    match value {
        "RISK_REDUCTION" => Ok(OrderRiskPriority::RiskReduction),
        "TERMINATION_ELIGIBLE" => Ok(OrderRiskPriority::TerminationEligible),
        "NORMAL" => Ok(OrderRiskPriority::Normal),
        _ => Err(failure("risk priority is invalid")),
    }
}

fn parse_remainder_action(value: &str) -> Result<RemainderAction, ApplicationError> {
    match value {
        "CANCEL_REMAINDER" => Ok(RemainderAction::CancelRemainder),
        "REMAIN_ACTIVE" => Ok(RemainderAction::RemainActive),
        "EXPIRE" => Ok(RemainderAction::Expire),
        "WAIT" => Ok(RemainderAction::Wait),
        _ => Err(failure("remainder action is invalid")),
    }
}

fn parse_projection_reason(value: &str) -> Result<ExecutionProjectionReasonCode, ApplicationError> {
    match value {
        "FILLED" => Ok(ExecutionProjectionReasonCode::Filled),
        "LIQUIDITY_STALL" => Ok(ExecutionProjectionReasonCode::LiquidityStall),
        "PENDING_TRIGGER" => Ok(ExecutionProjectionReasonCode::PendingTrigger),
        "PENDING_PROTECTION" => Ok(ExecutionProjectionReasonCode::PendingProtection),
        "REMAINDER_ACTIVE" => Ok(ExecutionProjectionReasonCode::RemainderActive),
        "REMAINDER_CANCELLED" => Ok(ExecutionProjectionReasonCode::RemainderCancelled),
        "DAY_EXPIRED" => Ok(ExecutionProjectionReasonCode::DayExpired),
        _ => Err(failure("projection reason is invalid")),
    }
}

fn risk_priority_name(value: OrderRiskPriority) -> &'static str {
    match value {
        OrderRiskPriority::RiskReduction => "RISK_REDUCTION",
        OrderRiskPriority::TerminationEligible => "TERMINATION_ELIGIBLE",
        OrderRiskPriority::Normal => "NORMAL",
    }
}

fn index_of(
    history: &[FillStagedCommitMarketStateV1],
    target: &FillStagedCommitMarketStateV1,
) -> Option<usize> {
    history.iter().position(|state| state == target)
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}
