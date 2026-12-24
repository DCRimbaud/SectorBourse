//! NPC 终止工作流的 live handle 原子命令与 committed 查询入口。
//!
//! 本模块把终止事件、参考价记录、执行计划、流动性报价、结算批次和公司最终结算迁移
//! 收进同一个 `LiveCommittedStateV1` 候选。每条写命令都先通过 generation/sequence 围栏，
//! 再在克隆候选上完成全部领域与宿主 owner 校验；只有账本、持仓、公司日域和终止存储
//! 全部成功后才调用一次 committed 提交。失败、冲突、拒绝或恢复需求都不会推进 sequence。
//! ABI 回执只以 Rust 权威值输出 camelCase `ledgerTransaction`/`ledgerTransactions`，金额使用
//! minor units、数量使用 units、可选字段显式为 null；集合字段与 `cashflowJson` 保持同序等长。

use super::attach_observation;
use super::{
    commit_committed_candidate_typed, fence, run_handle, runtime_failure, share_company_day_domain,
    share_termination_workflow, HandleEntry, LiveCommittedStateV1, LiveFailure, Observation,
    SharedTerminationEvents,
};
#[cfg(test)]
use super::{guarded, LiveHandleResponse};
use crate::live_runtime_ledger_wire::LedgerTransactionWireV1;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::Arc;
use sxb_application::LiveCashStockRuntimeV1;
use sxb_corporate::{CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1, InstrumentLifecycle};
use sxb_ledger::{encode_transaction_binary, LedgerTransaction};
use sxb_settlement::{
    decode_termination_liquidity_quote_binary, decode_termination_settlement_command_binary,
    derived_id, encode_termination_event_snapshot_binary,
    encode_termination_execution_batch_binary, encode_termination_execution_plan_binary,
    encode_termination_execution_queue_binary, encode_termination_liquidity_quote_binary,
    encode_termination_price_record_binary, encode_termination_settlement_cashflow_binary,
    encode_termination_settlement_command_binary, encode_termination_settlement_result_binary,
    encode_termination_store_snapshot_binary, termination_market_evidence_hash,
    CompanyTerminationEventV1, NpcTerminationWorkflowV1, SettlementError,
    TerminationCashAccountEvidenceV1, TerminationCashEvidenceStatusV1,
    TerminationClosingPriceHistoryStatusV1, TerminationClosingPriceHistoryV1,
    TerminationClosingPriceSnapshotV1, TerminationCompanySettlementV1, TerminationCompanyStateV1,
    TerminationEventSnapshotV1, TerminationExecutionBatchStatusV1, TerminationExecutionBatchV1,
    TerminationExecutionPlanOutcomeV1, TerminationExecutionPlanRequestV1,
    TerminationExecutionPlanResultV1, TerminationExecutionPlanV1, TerminationExecutionQueueV1,
    TerminationFeePolicyV1, TerminationInstrumentLifecycleV1, TerminationKindV1,
    TerminationLiquidityQuoteStatusV1, TerminationLiquidityQuoteV1, TerminationMarketClockV1,
    TerminationMarketMarkV1, TerminationMedianRuleV1, TerminationPositionAccountV1,
    TerminationPositionLotV1, TerminationPriceFallbackV1, TerminationPriceReasonCodeV1,
    TerminationPriceRecordOutcomeV1, TerminationPriceRecordResultV1, TerminationPriceRecordV1,
    TerminationPriceRequestV1, TerminationPriceSampleStatusV1, TerminationPriceSampleV1,
    TerminationPriceStatusV1, TerminationQueueStatusV1, TerminationQuoteRegistrationOutcomeV1,
    TerminationReferenceBasisV1, TerminationReferencePricePolicyV1,
    TerminationSettlementCashflowV1, TerminationSettlementCommandV1, TerminationSettlementInputV1,
    TerminationSettlementModeV1, TerminationSettlementReasonCodeV1, TerminationSettlementResultV1,
    TerminationSettlementStatusV1, TerminationValueKindV1,
};
use sxb_types::{Money, Price, RateBps, RatePpm};

const TERMINATION_SCHEMA_VERSION: u32 = 1;
const AUTOMATED_EVENT_ID_DOMAIN: &str = "npc-termination-event";
const AUTOMATED_BUDGET_POLICY_ID: &str = "sxb-termination-budget-v1";
const AUTOMATED_BUDGET_POLICY_VERSION: u32 = 1;
const AUTOMATED_LIQUIDITY_POLICY_DOMAIN: &str = "sxb-termination-liquidity-v1";
const AUTOMATED_LIQUIDITY_POLICY_VERSION: u32 = 1;
const AUTOMATED_QUOTE_ID_DOMAIN: &str = "termination-liquidity-quote";
const AUTOMATED_QUOTE_IDEMPOTENCY_DOMAIN: &str = "termination-liquidity-quote-idem";
const AUTOMATED_FEE_POLICY_ID: &str = "sxb-termination-fee-v1";
const AUTOMATED_PRICE_POLICY_ID: &str = "sxb-stock-termination-v1";
const AUTOMATED_POLICY_VERSION: u32 = 1;
const AUTOMATED_PRICE_WINDOW_DAYS: usize = 10;
const AUTOMATED_QUOTE_LIFETIME_TICKS: u64 = 100;
const MAX_ACCOUNT_IDENTIFIER_LENGTH: usize = 64;
const MAX_INSTRUMENT_IDENTIFIER_LENGTH: usize = 128;
const MAX_IDEMPOTENCY_KEY_LENGTH: usize = 96;
const DIAG_REQUEST: &str = "SXB-LIVE-REQUEST";
const DIAG_COMMAND: &str = "SXB-LIVE-COMMAND";
const DIAG_CONFLICT: &str = "SXB-LIVE-REPLAY-CONFLICT";
const DIAG_RECOVERY: &str = "SXB-LIVE-RECOVERY-REQUIRED";
const DIAG_SNAPSHOT: &str = "SXB-LIVE-SNAPSHOT";

#[derive(Clone)]
struct CommandFence {
    expected_generation: String,
    expected_sequence: u64,
}

enum ParsedTerminationCommand {
    RecordEvent(RecordEventRequest),
    EvaluatePrice(EvaluatePriceRequest),
    IssuePlan(IssuePlanRequest),
    RegisterQuote(RegisterQuoteRequest),
    Settle(SettleRequest),
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RecordEventRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    action: String,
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
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EvaluatePriceRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    action: String,
    request: TerminationPriceRequestDto,
    policy: TerminationPricePolicyDto,
    history: TerminationClosingPriceHistoryDto,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IssuePlanRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    action: String,
    request: TerminationExecutionPlanRequestDto,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RegisterQuoteRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    action: String,
    quote_snapshot: Vec<u8>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SettleRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    action: String,
    command_snapshot: Vec<u8>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminationPriceRequestDto {
    termination_event_id: String,
    instrument_id: String,
    game_day: u64,
    collection_end_game_day: u64,
    record_state_generation: u64,
    created_tick: u64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminationPricePolicyDto {
    policy_id: String,
    policy_version: u32,
    termination_kind: String,
    value_kind: String,
    target_window_days: u32,
    minimum_certified_days: u32,
    max_latest_snapshot_age_days: u32,
    max_deferred_collection_days: u32,
    median_rule: String,
    price_quantum_raw: i64,
    fallback: String,
    algorithm_version: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminationClosingPriceHistoryDto {
    instrument_id: String,
    through_game_day: u64,
    status: String,
    samples: Vec<TerminationClosingPriceSnapshotDto>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TerminationClosingPriceSnapshotDto {
    snapshot_id: String,
    game_day: u64,
    official_close_raw: i64,
    committed_tick: u64,
    state_version: u64,
    source_hash: String,
    certified: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminationExecutionPlanRequestDto {
    termination_event_id: String,
    price_record_id: String,
    plan_policy_version: u32,
    fee_policy: TerminationFeePolicyDto,
    budget_policy_id: String,
    budget_policy_version: u32,
    budget_policy_hash: String,
    issued_tick: u64,
    state_generation: u64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TerminationFeePolicyDto {
    fee_policy_id: String,
    fee_policy_version: u32,
    settlement_fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_termination_haircut_minor_units: i64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReadTerminationStateRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    #[serde(default)]
    event_id: Option<String>,
    #[serde(default)]
    price_record_id: Option<String>,
    #[serde(default)]
    plan_id: Option<String>,
    #[serde(default)]
    quote_id: Option<String>,
    #[serde(default)]
    account_id: Option<String>,
    #[serde(default)]
    settlement_idempotency_key: Option<String>,
    #[serde(default)]
    include_snapshots: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ExecuteNpcTerminationRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    instrument_id: String,
    idempotency_key: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminationCommandRequest {
    pub(super) schema_version: u32,
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
    pub(super) action: String,
    pub(super) event_id: Option<String>,
    pub(super) idempotency_key: Option<String>,
    pub(super) company_id: Option<String>,
    pub(super) instrument_id: Option<String>,
    pub(super) kind: Option<String>,
    pub(super) game_day: Option<u64>,
    pub(super) company_state_hash: Option<String>,
    pub(super) source_evidence_hash: Option<String>,
    pub(super) fee_policy_hash: Option<String>,
    pub(super) termination_fee_minor_units: Option<i64>,
    pub(super) price_request: Option<TerminationPriceRequestDto>,
    pub(super) policy: Option<TerminationPricePolicyDto>,
    pub(super) history: Option<TerminationClosingPriceHistoryDto>,
    pub(super) plan_request: Option<TerminationExecutionPlanRequestDto>,
    pub(super) quote_snapshot: Option<Vec<u8>>,
    pub(super) command_snapshot: Option<Vec<u8>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationEventView {
    pub(super) event_id: String,
    pub(super) idempotency_key: String,
    pub(super) company_id: String,
    pub(super) instrument_id: String,
    pub(super) kind: String,
    pub(super) game_day: u64,
    pub(super) company_state_hash: String,
    pub(super) source_evidence_hash: String,
    pub(super) fee_policy_hash: String,
    pub(super) termination_fee_minor_units: i64,
    pub(super) event_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationCompanySettlementView {
    pub(super) company_id: String,
    pub(super) expected_company_state_hash: String,
    pub(super) cashflow_id: String,
    pub(super) cashflow_payload_hash: String,
    pub(super) settlement_game_day: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationBinarySnapshot {
    pub(super) snapshot: Vec<u8>,
}

/// 单个已认证终止参考价样本的 typed 投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
struct PriceSampleSnapshot {
    snapshot_id: String,
    game_day: u64,
    raw_value_raw: i64,
    adjusted_value_raw: i64,
    effective_weight_ppm: i64,
    source_hash: String,
    certification_status: String,
}

/// 终止参考价记录的完整 typed 投影，保留全部可选字段与样本顺序。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PriceRecordSnapshot {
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
    samples: Vec<PriceSampleSnapshot>,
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

/// 执行计划内嵌的费用策略投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
struct FeePolicySnapshot {
    fee_policy_id: String,
    fee_policy_version: u32,
    settlement_fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_haircut_minor_units: i64,
    fee_policy_hash: String,
}

/// 终止执行计划的 typed 投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ExecutionPlanSnapshot {
    plan_id: String,
    idempotency_key: String,
    plan_policy_version: u32,
    termination_price_record_id: String,
    fee_policy: FeePolicySnapshot,
    settlement_budget_policy_id: String,
    settlement_queue_policy_version: u32,
    settlement_budget_policy_hash: String,
    issued_tick: u64,
    state_generation: u64,
    plan_hash: String,
}

/// 终止流动性报价的 typed 投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct LiquidityQuoteSnapshot {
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
    notional_budget_minor_units: i64,
    remaining_daily_notional_minor_units: i64,
    fee_policy_hash: String,
    fee_policy_version: u32,
    settlement_fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_haircut_minor_units: i64,
    settlement_mode: String,
    budget_policy_version: u32,
    budget_policy_hash: String,
    liquidity_policy_version: u32,
    liquidity_policy_hash: String,
    expires_at_tick: u64,
    status: String,
    reason_code: String,
    quote_hash: String,
}

/// 终止执行批次的 typed 投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ExecutionBatchSnapshot {
    batch_id: String,
    plan_id: String,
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
    status: String,
    batch_hash: String,
}

/// 终止结算现金流的 typed 投影，账本交易直接复用生成式账本表。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct SettlementCashflowSnapshot {
    cashflow_id: String,
    idempotency_key: String,
    plan_id: String,
    quote_id: String,
    account_id: String,
    termination_price_record_id: String,
    plan_hash: String,
    quote_hash: String,
    termination_batch_identity_hash: String,
    batch_sequence: u32,
    cashflow_version: u32,
    settlement_game_day: u64,
    state_generation: u64,
    settled_quantity_units: i64,
    reference_price_raw: i64,
    gross_notional_minor_units: i64,
    explicit_haircut_minor_units: i64,
    gross_cashflow_minor_units: i64,
    carrying_amount_minor_units: i64,
    termination_fee_minor_units: i64,
    cash_decrease_minor_units: i64,
    debt_increase_minor_units: i64,
    before_position_version: u64,
    before_position_hash: String,
    after_position_version: u64,
    after_position_hash: String,
    ledger_transaction: LedgerTransactionWireV1,
    cashflow_payload_hash: String,
}

/// 终止执行队列的 typed 投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ExecutionQueueSnapshot {
    queue_id: String,
    plan_id: String,
    account_id: String,
    price_record_id: String,
    last_quote_state_generation: u64,
    last_committed_state_generation: u64,
    pre_settlement_remaining_units: i64,
    settled_quantity_units: i64,
    remaining_quantity_units: i64,
    next_batch_sequence: u32,
    last_committed_batch_sequence: u32,
    last_quote_id: Option<String>,
    status: String,
    queue_hash: String,
}

impl PriceRecordSnapshot {
    fn from_domain(record: &TerminationPriceRecordV1) -> Result<Self, String> {
        if record.recompute_hash().map_err(|error| error.to_string())? != record.record_hash() {
            return Err("termination price record hash is inconsistent".to_owned());
        }
        let samples = record.selected_samples();
        if samples.windows(2).any(|pair| {
            pair[0]
                .game_day()
                .cmp(&pair[1].game_day())
                .then_with(|| pair[0].snapshot_id().cmp(pair[1].snapshot_id()))
                != std::cmp::Ordering::Less
        }) {
            return Err("termination price samples are not strictly sorted and unique".to_owned());
        }
        Ok(Self {
            record_series_id: record.record_series_id().to_owned(),
            record_version: record.record_version(),
            record_id: record.record_id().to_owned(),
            idempotency_key: record.idempotency_key().to_owned(),
            instrument_id: record.instrument_id().to_owned(),
            termination_event_id: record.termination_event_id().to_owned(),
            termination_kind: termination_kind_name(record.termination_kind()).to_owned(),
            value_kind: termination_value_kind_name(record.value_kind()).to_owned(),
            game_day: record.game_day(),
            collection_end_game_day: record.collection_end_game_day(),
            target_window_days: record.target_window_days(),
            minimum_certified_days: record.minimum_certified_days(),
            max_latest_snapshot_age_days: record.max_latest_snapshot_age_days(),
            max_deferred_collection_days: record.max_deferred_collection_days(),
            price_quantum_raw: record.price_quantum().raw(),
            policy_id: record.policy_id().to_owned(),
            policy_version: record.policy_version(),
            policy_hash: record.policy_hash().to_owned(),
            algorithm_version: record.algorithm_version().to_owned(),
            median_rule: termination_median_rule_name(record.median_rule()).to_owned(),
            samples: samples.iter().map(price_sample_snapshot).collect(),
            sample_window_hash: record.sample_window_hash().to_owned(),
            certified_median_raw: record.certified_median().map(|value| value.raw()),
            reference_basis: record
                .reference_basis()
                .map(termination_reference_basis_name)
                .map(str::to_owned),
            state_generation: record.state_generation(),
            status: termination_price_status_name(record.status()).to_owned(),
            reason_code: termination_price_reason_code_name(record.reason_code()).to_owned(),
            supersedes_record_id: record.supersedes_record_id().map(str::to_owned),
            created_tick: record.created_tick(),
            certified_tick: record.certified_tick(),
            record_hash: record.record_hash().to_owned(),
        })
    }
}

impl ExecutionPlanSnapshot {
    fn from_domain(
        plan: &TerminationExecutionPlanV1,
        record: &TerminationPriceRecordV1,
    ) -> Result<Self, String> {
        if plan.recompute_hash().map_err(|error| error.to_string())? != plan.plan_hash() {
            return Err("termination execution plan hash is inconsistent".to_owned());
        }
        if record.status() != TerminationPriceStatusV1::Certified
            || plan.termination_price_record_id() != record.record_id()
            || plan.record_hash() != record.record_hash()
            || plan.termination_event_id() != record.termination_event_id()
            || plan.instrument_id() != record.instrument_id()
            || plan.game_day() != record.game_day()
            || plan.termination_kind() != record.termination_kind()
        {
            return Err(
                "termination execution plan does not close against price record".to_owned(),
            );
        }
        let fee_policy = TerminationFeePolicyV1::new(
            plan.fee_policy_id().to_owned(),
            plan.fee_policy_version(),
            plan.settlement_fee_rate(),
            plan.fixed_fee(),
            plan.explicit_termination_haircut(),
        )
        .map_err(|error| error.to_string())?;
        if fee_policy.fee_policy_hash() != plan.fee_policy_hash() {
            return Err("termination execution plan fee policy hash is inconsistent".to_owned());
        }
        Ok(Self {
            plan_id: plan.plan_id().to_owned(),
            idempotency_key: plan.idempotency_key().to_owned(),
            plan_policy_version: plan.plan_policy_version(),
            termination_price_record_id: plan.termination_price_record_id().to_owned(),
            fee_policy: FeePolicySnapshot {
                fee_policy_id: fee_policy.fee_policy_id().to_owned(),
                fee_policy_version: fee_policy.fee_policy_version(),
                settlement_fee_rate_ppm: fee_policy.settlement_fee_rate().ppm(),
                fixed_fee_minor_units: fee_policy.fixed_fee().minor_units(),
                explicit_haircut_minor_units: fee_policy
                    .explicit_termination_haircut()
                    .minor_units(),
                fee_policy_hash: fee_policy.fee_policy_hash().to_owned(),
            },
            settlement_budget_policy_id: plan.settlement_budget_policy_id().to_owned(),
            settlement_queue_policy_version: plan.settlement_queue_policy_version(),
            settlement_budget_policy_hash: plan.settlement_budget_policy_hash().to_owned(),
            issued_tick: plan.issued_tick(),
            state_generation: plan.state_generation(),
            plan_hash: plan.plan_hash().to_owned(),
        })
    }
}

impl LiquidityQuoteSnapshot {
    fn from_domain(
        quote: &TerminationLiquidityQuoteV1,
        plan: &TerminationExecutionPlanV1,
        record: &TerminationPriceRecordV1,
    ) -> Result<Self, String> {
        if quote.recompute_hash().map_err(|error| error.to_string())? != quote.quote_hash() {
            return Err("termination liquidity quote hash is inconsistent".to_owned());
        }
        if quote.plan_id() != plan.plan_id()
            || quote.plan_hash() != plan.plan_hash()
            || quote.instrument_id() != plan.instrument_id()
            || quote.termination_event_id() != plan.termination_event_id()
            || quote.termination_price_record_id() != record.record_id()
            || quote.record_series_id() != record.record_series_id()
            || quote.record_version() != record.record_version()
            || quote.record_hash() != record.record_hash()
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
            return Err("termination liquidity quote references do not close".to_owned());
        }
        Ok(Self {
            quote_id: quote.quote_id().to_owned(),
            idempotency_key: quote.idempotency_key().to_owned(),
            plan_id: quote.plan_id().to_owned(),
            plan_hash: quote.plan_hash().to_owned(),
            account_id: quote.account_id().to_owned(),
            instrument_id: quote.instrument_id().to_owned(),
            termination_event_id: quote.termination_event_id().to_owned(),
            termination_event_hash: quote.termination_event_hash().to_owned(),
            termination_price_record_id: quote.termination_price_record_id().to_owned(),
            record_series_id: quote.record_series_id().to_owned(),
            record_version: quote.record_version(),
            record_hash: quote.record_hash().to_owned(),
            game_day: quote.game_day(),
            collection_end_game_day: quote.collection_end_game_day(),
            sample_window_hash: quote.sample_window_hash().to_owned(),
            record_state_generation: quote.record_state_generation(),
            settlement_game_day: quote.settlement_game_day(),
            state_generation: quote.state_generation(),
            market_evidence_hash: quote.market_evidence_hash().to_owned(),
            notional_budget_minor_units: quote.notional_budget().minor_units(),
            remaining_daily_notional_minor_units: quote.remaining_daily_notional().minor_units(),
            fee_policy_hash: quote.fee_policy_hash().to_owned(),
            fee_policy_version: quote.fee_policy_version(),
            settlement_fee_rate_ppm: quote.settlement_fee_rate().ppm(),
            fixed_fee_minor_units: quote.fixed_fee().minor_units(),
            explicit_haircut_minor_units: quote.explicit_termination_haircut().minor_units(),
            settlement_mode: termination_settlement_mode_name(quote.settlement_mode()).to_owned(),
            budget_policy_version: quote.budget_policy_version(),
            budget_policy_hash: quote.budget_policy_hash().to_owned(),
            liquidity_policy_version: quote.liquidity_policy_version(),
            liquidity_policy_hash: quote.liquidity_policy_hash().to_owned(),
            expires_at_tick: quote.expires_at_tick(),
            status: termination_quote_status_name(quote.status()).to_owned(),
            reason_code: quote.reason_code().to_owned(),
            quote_hash: quote.quote_hash().to_owned(),
        })
    }
}

impl ExecutionBatchSnapshot {
    fn from_domain(
        batch: &TerminationExecutionBatchV1,
        plan: &TerminationExecutionPlanV1,
        quote: &TerminationLiquidityQuoteV1,
    ) -> Result<Self, String> {
        let plan_ref = plan.reference().map_err(|error| error.to_string())?;
        if batch.plan() != &plan_ref
            || batch.quote_id() != quote.quote_id()
            || batch.quote_hash() != quote.quote_hash()
            || batch.account_id() != quote.account_id()
            || batch.settlement_game_day() != quote.settlement_game_day()
            || batch.state_generation() != quote.state_generation()
            || batch.market_evidence_hash() != quote.market_evidence_hash()
        {
            return Err("termination execution batch references do not close".to_owned());
        }
        Ok(Self {
            batch_id: batch.batch_id().to_owned(),
            plan_id: batch.plan().plan_id().to_owned(),
            quote_id: batch.quote_id().to_owned(),
            quote_hash: batch.quote_hash().to_owned(),
            account_id: batch.account_id().to_owned(),
            batch_sequence: batch.batch_sequence(),
            settlement_game_day: batch.settlement_game_day(),
            state_generation: batch.state_generation(),
            market_evidence_hash: batch.market_evidence_hash().to_owned(),
            termination_batch_identity_hash: batch.termination_batch_identity_hash().to_owned(),
            batch_quantity_units: batch.batch_quantity().units(),
            batch_notional_minor_units: batch.batch_notional().minor_units(),
            reference_price_raw: batch.reference_price().raw(),
            cashflow_version: batch.cashflow_version(),
            cashflow_payload_hash: batch.cashflow_payload_hash().to_owned(),
            settlement_cashflow_id: batch.settlement_cashflow_id().to_owned(),
            ledger_transaction_id: batch.ledger_transaction_id().to_owned(),
            idempotency_key: batch.idempotency_key().to_owned(),
            status: termination_batch_status_name(batch.status()).to_owned(),
            batch_hash: batch.batch_hash().to_owned(),
        })
    }
}

impl SettlementCashflowSnapshot {
    fn from_domain(
        cashflow: &TerminationSettlementCashflowV1,
        plan: &TerminationExecutionPlanV1,
        record: &TerminationPriceRecordV1,
        quote: &TerminationLiquidityQuoteV1,
    ) -> Result<Self, String> {
        if cashflow.plan_id() != plan.plan_id()
            || cashflow.plan_hash() != plan.plan_hash()
            || cashflow.quote_id() != quote.quote_id()
            || cashflow.quote_hash() != quote.quote_hash()
            || cashflow.account_id() != quote.account_id()
            || cashflow.termination_price_record_id() != record.record_id()
            || quote.plan_id() != plan.plan_id()
            || quote.plan_hash() != plan.plan_hash()
            || quote.instrument_id() != plan.instrument_id()
            || quote.termination_event_id() != record.termination_event_id()
            || quote.termination_price_record_id() != record.record_id()
            || quote.record_series_id() != record.record_series_id()
            || quote.record_version() != record.record_version()
            || quote.record_hash() != record.record_hash()
            || quote.game_day() != record.game_day()
            || quote.collection_end_game_day() != record.collection_end_game_day()
            || quote.sample_window_hash() != record.sample_window_hash()
            || quote.record_state_generation() != record.state_generation()
            || quote.settlement_game_day() != cashflow.settlement_game_day()
            || quote.state_generation() != cashflow.state_generation()
            || quote.status() != TerminationLiquidityQuoteStatusV1::Certified
            || cashflow.ledger_transaction().account_id() != cashflow.account_id()
        {
            return Err("termination settlement cashflow references do not close".to_owned());
        }
        Ok(Self {
            cashflow_id: cashflow.cashflow_id().to_owned(),
            idempotency_key: cashflow.idempotency_key().to_owned(),
            plan_id: cashflow.plan_id().to_owned(),
            quote_id: cashflow.quote_id().to_owned(),
            account_id: cashflow.account_id().to_owned(),
            termination_price_record_id: cashflow.termination_price_record_id().to_owned(),
            plan_hash: cashflow.plan_hash().to_owned(),
            quote_hash: cashflow.quote_hash().to_owned(),
            termination_batch_identity_hash: cashflow.termination_batch_identity_hash().to_owned(),
            batch_sequence: cashflow.batch_sequence(),
            cashflow_version: cashflow.cashflow_version(),
            settlement_game_day: cashflow.settlement_game_day(),
            state_generation: cashflow.state_generation(),
            settled_quantity_units: cashflow.settled_quantity().units(),
            reference_price_raw: cashflow.reference_price().raw(),
            gross_notional_minor_units: cashflow.gross_notional().minor_units(),
            explicit_haircut_minor_units: cashflow.explicit_haircut().minor_units(),
            gross_cashflow_minor_units: cashflow.gross_cashflow().minor_units(),
            carrying_amount_minor_units: cashflow.carrying_amount().minor_units(),
            termination_fee_minor_units: cashflow.termination_fee().minor_units(),
            cash_decrease_minor_units: cashflow.cash_decrease().minor_units(),
            debt_increase_minor_units: cashflow.debt_increase().minor_units(),
            before_position_version: cashflow.before_position_version(),
            before_position_hash: cashflow.before_position_hash().to_owned(),
            after_position_version: cashflow.after_position_version(),
            after_position_hash: cashflow.after_position_hash().to_owned(),
            ledger_transaction: LedgerTransactionWireV1::from(cashflow.ledger_transaction()),
            cashflow_payload_hash: cashflow.cashflow_payload_hash().to_owned(),
        })
    }
}

impl ExecutionQueueSnapshot {
    fn from_domain(
        queue: &TerminationExecutionQueueV1,
        plan: &TerminationExecutionPlanV1,
        record: &TerminationPriceRecordV1,
    ) -> Result<Self, String> {
        let plan_ref = plan.reference().map_err(|error| error.to_string())?;
        if queue.plan() != &plan_ref
            || queue.price_record_id() != record.record_id()
            || queue.record_series_id() != record.record_series_id()
            || queue.record_version() != record.record_version()
            || queue.record_hash() != record.record_hash()
            || queue.game_day() != record.game_day()
            || queue.collection_end_game_day() != record.collection_end_game_day()
            || queue.sample_window_hash() != record.sample_window_hash()
            || queue.record_state_generation() != record.state_generation()
        {
            return Err("termination execution queue references do not close".to_owned());
        }
        Ok(Self {
            queue_id: queue.queue_id().to_owned(),
            plan_id: queue.plan().plan_id().to_owned(),
            account_id: queue.account_id().to_owned(),
            price_record_id: queue.price_record_id().to_owned(),
            last_quote_state_generation: queue.last_quote_state_generation(),
            last_committed_state_generation: queue.last_committed_state_generation(),
            pre_settlement_remaining_units: queue.pre_settlement_remaining().units(),
            settled_quantity_units: queue.settled_quantity().units(),
            remaining_quantity_units: queue.remaining_quantity().units(),
            next_batch_sequence: queue.next_batch_sequence(),
            last_committed_batch_sequence: queue.last_committed_batch_sequence(),
            last_quote_id: queue.last_quote_id().map(str::to_owned),
            status: termination_queue_status_name(queue.status()).to_owned(),
            queue_hash: queue.queue_hash().to_owned(),
        })
    }
}

fn price_sample_snapshot(value: &TerminationPriceSampleV1) -> PriceSampleSnapshot {
    PriceSampleSnapshot {
        snapshot_id: value.snapshot_id().to_owned(),
        game_day: value.game_day(),
        raw_value_raw: value.raw_value().raw(),
        adjusted_value_raw: value.adjusted_value().raw(),
        effective_weight_ppm: value.effective_weight().ppm(),
        source_hash: value.source_hash().to_owned(),
        certification_status: termination_price_sample_status_name(value.certification_status())
            .to_owned(),
    }
}

fn termination_kind_name(value: TerminationKindV1) -> &'static str {
    match value {
        TerminationKindV1::StockDelist => "STOCK_DELIST",
    }
}

fn termination_value_kind_name(value: TerminationValueKindV1) -> &'static str {
    match value {
        TerminationValueKindV1::OfficialClose => "OFFICIAL_CLOSE",
    }
}

fn termination_median_rule_name(value: TerminationMedianRuleV1) -> &'static str {
    match value {
        TerminationMedianRuleV1::LowerCenter => "LOWER_CENTER",
        TerminationMedianRuleV1::AverageCenter => "AVERAGE_CENTER",
    }
}

fn termination_reference_basis_name(value: TerminationReferenceBasisV1) -> &'static str {
    match value {
        TerminationReferenceBasisV1::ObservedWindow => "OBSERVED_WINDOW",
        TerminationReferenceBasisV1::PostCutoffDeferredMedian => "POST_CUTOFF_DEFERRED_MEDIAN",
    }
}

fn termination_price_status_name(value: TerminationPriceStatusV1) -> &'static str {
    match value {
        TerminationPriceStatusV1::Certified => "CERTIFIED",
        TerminationPriceStatusV1::Deferred => "DEFERRED",
    }
}

fn termination_price_sample_status_name(value: TerminationPriceSampleStatusV1) -> &'static str {
    match value {
        TerminationPriceSampleStatusV1::Certified => "CERTIFIED",
    }
}

fn termination_price_reason_code_name(value: TerminationPriceReasonCodeV1) -> &'static str {
    match value {
        TerminationPriceReasonCodeV1::Certified => "CERTIFIED",
        TerminationPriceReasonCodeV1::InvalidRequest => "INVALID_REQUEST",
        TerminationPriceReasonCodeV1::HistoryUnavailable => "HISTORY_UNAVAILABLE",
        TerminationPriceReasonCodeV1::HistoryPartial => "HISTORY_PARTIAL",
        TerminationPriceReasonCodeV1::HistoryGapped => "HISTORY_GAPPED",
        TerminationPriceReasonCodeV1::HistoryStale => "HISTORY_STALE",
        TerminationPriceReasonCodeV1::SampleInsufficient => "SAMPLE_INSUFFICIENT",
        TerminationPriceReasonCodeV1::SampleStale => "SAMPLE_STALE",
        TerminationPriceReasonCodeV1::Conflict => "CONFLICT",
        TerminationPriceReasonCodeV1::HashMismatch => "HASH_MISMATCH",
    }
}

fn termination_quote_status_name(value: TerminationLiquidityQuoteStatusV1) -> &'static str {
    match value {
        TerminationLiquidityQuoteStatusV1::Certified => "CERTIFIED",
        TerminationLiquidityQuoteStatusV1::Deferred => "DEFERRED",
        TerminationLiquidityQuoteStatusV1::Stale => "STALE",
    }
}

fn termination_settlement_mode_name(value: TerminationSettlementModeV1) -> &'static str {
    match value {
        TerminationSettlementModeV1::CashOnly => "CASH_ONLY",
    }
}

fn termination_batch_status_name(value: TerminationExecutionBatchStatusV1) -> &'static str {
    match value {
        TerminationExecutionBatchStatusV1::Committed => "COMMITTED",
    }
}

fn termination_queue_status_name(value: TerminationQueueStatusV1) -> &'static str {
    match value {
        TerminationQueueStatusV1::Queued => "QUEUED",
        TerminationQueueStatusV1::PartiallySettled => "PARTIALLY_SETTLED",
        TerminationQueueStatusV1::Settled => "SETTLED",
        TerminationQueueStatusV1::Deferred => "DEFERRED",
        TerminationQueueStatusV1::Fenced => "FENCED",
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationCommandResult {
    pub(super) action: String,
    pub(super) outcome: Option<String>,
    pub(super) status: Option<String>,
    pub(super) reason_code: Option<String>,
    pub(super) recovery_evidence: Option<String>,
    pub(super) event: Option<TerminationEventView>,
    pub(super) record_id: Option<String>,
    pub(super) record_hash: Option<String>,
    pub(super) record_version: Option<i64>,
    pub(super) record_status: Option<String>,
    pub(super) exact_candidate_key: Option<String>,
    pub(super) price_record_snapshot: Option<Vec<u8>>,
    pub(super) plan_id: Option<String>,
    pub(super) plan_hash: Option<String>,
    pub(super) plan_snapshot: Option<Vec<u8>>,
    pub(super) quote_id: Option<String>,
    pub(super) quote_hash: Option<String>,
    pub(super) quote_snapshot: Option<Vec<u8>>,
    pub(super) command_idempotency_key: Option<String>,
    pub(super) settlement_command_snapshot: Option<Vec<u8>>,
    pub(super) settlement_result_snapshot: Option<Vec<u8>>,
    pub(super) batch_id: Option<String>,
    pub(super) cashflow_id: Option<String>,
    pub(super) queue_id: Option<String>,
    pub(super) ledger_transaction_id: Option<String>,
    pub(super) ledger_transaction_snapshot: Option<Vec<u8>>,
    pub(super) batch_snapshot: Option<Vec<u8>>,
    pub(super) cashflow_snapshot: Option<Vec<u8>>,
    pub(super) queue_snapshot: Option<Vec<u8>>,
    pub(super) company_settlement: Option<TerminationCompanySettlementView>,
    pub(super) termination_events_state_hash: Option<String>,
    pub(super) termination_store_state_hash: Option<String>,
    pub(super) company_day_state_hash: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationEventsStateView {
    pub(super) status: String,
    pub(super) state_hash: Option<String>,
    pub(super) count: u64,
    pub(super) snapshot: Option<Vec<u8>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationStoreCountsView {
    pub(super) price_records: u64,
    pub(super) plans: u64,
    pub(super) settlement_entries: u64,
    pub(super) queues: u64,
    pub(super) batches: u64,
    pub(super) cashflows: u64,
    pub(super) quotes: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationStoreStateView {
    pub(super) status: String,
    pub(super) state_hash: Option<String>,
    pub(super) counts: TerminationStoreCountsView,
    pub(super) snapshot: Option<Vec<u8>>,
    pub(super) ledger_transactions: Option<Vec<TerminationBinarySnapshot>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationSettlementQueryView {
    pub(super) found: bool,
    pub(super) command_snapshot: Option<Vec<u8>>,
    pub(super) result_snapshot: Option<Vec<u8>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationStateQueryView {
    pub(super) event: Option<TerminationEventView>,
    pub(super) price_record_snapshot: Option<Vec<u8>>,
    pub(super) plan_snapshot: Option<Vec<u8>>,
    pub(super) quote_snapshot: Option<Vec<u8>>,
    pub(super) settlement: Option<TerminationSettlementQueryView>,
    pub(super) queues: Option<Vec<TerminationBinarySnapshot>>,
    pub(super) batches: Option<Vec<TerminationBinarySnapshot>>,
    pub(super) cashflows: Option<Vec<TerminationBinarySnapshot>>,
    pub(super) ledger_transactions: Option<Vec<TerminationBinarySnapshot>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct TerminationStateResult {
    pub(super) schema_version: u32,
    pub(super) termination_events: TerminationEventsStateView,
    pub(super) termination_store: TerminationStoreStateView,
    pub(super) company_day_state_hash: Option<String>,
    pub(super) query: TerminationStateQueryView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ExecuteNpcTerminationResult {
    pub(super) schema_version: u32,
    pub(super) status: String,
    pub(super) reason_code: Option<String>,
    pub(super) recovery_evidence: Option<String>,
    pub(super) account_id: String,
    pub(super) instrument_id: String,
    pub(super) idempotency_key: String,
    pub(super) settlement_result_snapshot: Option<Vec<u8>>,
    pub(super) price_record_snapshot: Option<PriceRecordSnapshot>,
    pub(super) plan_snapshot: Option<ExecutionPlanSnapshot>,
    pub(super) quote_snapshot: Option<LiquidityQuoteSnapshot>,
    pub(super) batch_snapshot: Option<ExecutionBatchSnapshot>,
    pub(super) cashflow_snapshot: Option<SettlementCashflowSnapshot>,
    pub(super) ledger_transaction_snapshot: Option<LedgerTransactionWireV1>,
    pub(super) queue_snapshot: Option<ExecutionQueueSnapshot>,
    pub(super) company_settlement: Option<TerminationCompanySettlementView>,
    pub(super) termination_events_state_hash: Option<String>,
    pub(super) termination_store_state_hash: Option<String>,
    pub(super) company_day_state_hash: Option<String>,
}

#[derive(Clone, Copy)]
struct NpcTerminationArtifacts<'a> {
    record: &'a TerminationPriceRecordV1,
    plan: &'a TerminationExecutionPlanV1,
    quote: &'a TerminationLiquidityQuoteV1,
    batch: &'a TerminationExecutionBatchV1,
    cashflow: &'a TerminationSettlementCashflowV1,
    queue: &'a TerminationExecutionQueueV1,
    company_settlement: Option<&'a TerminationCompanySettlementV1>,
}

#[allow(clippy::large_enum_variant)]
enum NpcTerminationLockedOutcome<T> {
    Respond {
        observation: Observation,
        status: &'static str,
        result: T,
    },
    Commit {
        candidate: LiveCommittedStateV1,
        before: Observation,
        status: &'static str,
        result: T,
    },
}

trait NpcTerminationReceiptBuilder {
    type Output;

    fn build(
        request: &ExecuteNpcTerminationRequest,
        result: &TerminationSettlementResultV1,
        artifacts: Option<NpcTerminationArtifacts<'_>>,
        events_state_hash: Option<&str>,
        store_state_hash: Option<&str>,
        company_day_state_hash: Option<&str>,
        before: &Observation,
    ) -> Result<Self::Output, LiveFailure>;
}

struct TypedNpcTerminationReceipt;

impl NpcTerminationReceiptBuilder for TypedNpcTerminationReceipt {
    type Output = ExecuteNpcTerminationResult;

    fn build(
        request: &ExecuteNpcTerminationRequest,
        result: &TerminationSettlementResultV1,
        artifacts: Option<NpcTerminationArtifacts<'_>>,
        events_state_hash: Option<&str>,
        store_state_hash: Option<&str>,
        company_day_state_hash: Option<&str>,
        before: &Observation,
    ) -> Result<Self::Output, LiveFailure> {
        npc_termination_receipt_model(
            request,
            result,
            artifacts,
            events_state_hash,
            store_state_hash,
            company_day_state_hash,
            before,
        )
    }
}

enum TerminationCommandReceipt<'a> {
    RecordEvent {
        outcome: &'a str,
        event: &'a CompanyTerminationEventV1,
        events_state_hash: &'a str,
        store_state_hash: Option<&'a str>,
    },
    Price {
        workflow: &'a NpcTerminationWorkflowV1,
        result: &'a TerminationPriceRecordResultV1,
    },
    Plan {
        workflow: &'a NpcTerminationWorkflowV1,
        result: &'a TerminationExecutionPlanResultV1,
    },
    Quote {
        workflow: &'a NpcTerminationWorkflowV1,
        quote: &'a TerminationLiquidityQuoteV1,
        outcome: TerminationQuoteRegistrationOutcomeV1,
    },
    Settlement {
        command: &'a TerminationSettlementCommandV1,
        result: &'a TerminationSettlementResultV1,
        batch: Option<&'a TerminationExecutionBatchV1>,
        cashflow: Option<&'a TerminationSettlementCashflowV1>,
        queue: Option<&'a TerminationExecutionQueueV1>,
        ledger_transaction: Option<&'a LedgerTransaction>,
        company_settlement: Option<&'a TerminationCompanySettlementV1>,
        store_state_hash: &'a str,
        company_day_state_hash: Option<&'a str>,
    },
}

#[allow(clippy::large_enum_variant)]
enum TerminationCommandLockedOutcome<T> {
    Respond {
        observation: Observation,
        status: &'static str,
        result: T,
    },
    Commit {
        candidate: LiveCommittedStateV1,
        before: Observation,
        status: &'static str,
        result: T,
    },
}

trait TerminationCommandReceiptBuilder {
    type Output;

    fn build(
        receipt: TerminationCommandReceipt<'_>,
        before: &Observation,
    ) -> Result<Self::Output, LiveFailure>;
}

struct TypedTerminationCommandReceipt;

impl TerminationCommandReceiptBuilder for TypedTerminationCommandReceipt {
    type Output = TerminationCommandResult;

    fn build(
        receipt: TerminationCommandReceipt<'_>,
        before: &Observation,
    ) -> Result<Self::Output, LiveFailure> {
        termination_command_receipt_model(receipt, before)
    }
}

#[cfg(test)]
pub(crate) fn execute_npc_termination(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        let request: ExecuteNpcTerminationRequest = match serde_json::from_str(source) {
            Ok(request) => request,
            Err(error) => {
                return typed_test_failure(
                    handle_id,
                    termination_typed_request_error(format!(
                        "executeNpcTermination request JSON: {error}"
                    )),
                );
            }
        };
        match op_123_execute_npc_termination_live_typed(handle_id, request) {
            Ok((observation, status, result)) => {
                typed_test_response(handle_id, observation, status, result)
            }
            Err(failure) => typed_test_failure(handle_id, failure),
        }
    })
}

fn op_123_execute_npc_termination_live_typed(
    handle_id: u64,
    request: ExecuteNpcTerminationRequest,
) -> Result<(Observation, &'static str, ExecuteNpcTerminationResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        if request.schema_version != TERMINATION_SCHEMA_VERSION {
            return Err(request_failure(
                &before,
                "executeNpcTermination schemaVersion must be 1",
            ));
        }
        validate_request_identifier(&request.account_id, MAX_ACCOUNT_IDENTIFIER_LENGTH, &before)?;
        validate_request_identifier(
            &request.instrument_id,
            MAX_INSTRUMENT_IDENTIFIER_LENGTH,
            &before,
        )?;
        validate_request_identifier(
            &request.idempotency_key,
            MAX_IDEMPOTENCY_KEY_LENGTH,
            &before,
        )?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let outcome = execute_npc_termination_locked::<TypedNpcTerminationReceipt>(
            handle_id, entry, &request, before,
        )?;
        match outcome {
            NpcTerminationLockedOutcome::Respond {
                observation,
                status,
                result,
            } => Ok((observation, status, result)),
            NpcTerminationLockedOutcome::Commit {
                candidate,
                before,
                status,
                result,
            } => commit_committed_candidate_typed(entry, candidate, before, status, result),
        }
    })
}

fn execute_npc_termination_locked<T: NpcTerminationReceiptBuilder>(
    handle_id: u64,
    entry: &mut HandleEntry,
    request: &ExecuteNpcTerminationRequest,
    before: Observation,
) -> Result<NpcTerminationLockedOutcome<T::Output>, LiveFailure> {
    let (existing_events, existing_workflow) = paired_termination_domains(entry, &before)?;

    if let Some(workflow) = existing_workflow {
        if let Some(stored_command) = workflow.settlement_command(&request.idempotency_key) {
            if stored_command.account_id() != request.account_id
                || stored_command.instrument_id() != request.instrument_id
            {
                return failure_handle::<T>(
                    handle_id,
                    before,
                    request,
                    TerminationSettlementResultV1::conflict(),
                    None,
                    None,
                    None,
                    None,
                    None,
                );
            }
            let replay = replay_committed_npc_termination::<T>(
                handle_id,
                entry,
                workflow,
                request,
                before.clone(),
            )?;
            return Ok(replay);
        }
    }

    if !entry
        .committed
        .runtime
        .account_ids()
        .contains(&request.account_id)
    {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::InvalidCommand,
            ),
            None,
            None,
            None,
            None,
            None,
        );
    }
    let market = entry.committed.market.view();
    if !market.contains_instrument(&request.instrument_id) {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::StaleMarketClock,
            ),
            None,
            None,
            None,
            None,
            None,
        );
    }
    let Some(company_day) = entry.committed.company_day.as_deref() else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::CompanyUnavailable,
            ),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let company_snapshot = company_day
        .domain
        .lifecycle()
        .capture_snapshot()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("company lifecycle snapshot failed: {error}"),
            )
        })?;
    let mut company_matches = company_snapshot.states().iter().filter(|state| {
        super::host_view::company_instrument_id(state.identity().company_id())
            == request.instrument_id
    });
    let Some(company_state) = company_matches.next() else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::CompanyUnavailable,
            ),
            None,
            None,
            None,
            None,
            None,
        );
    };
    if company_matches.next().is_some() {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::CompanyUnavailable,
            ),
            None,
            None,
            None,
            None,
            None,
        );
    }
    if company_state.instrument_lifecycle() != InstrumentLifecycle::DelistPending
        || company_state.listed()
    {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::IllegalLifecycle,
            ),
            None,
            None,
            None,
            None,
            None,
        );
    }

    let clock = committed_market_clock(market, &before)?;
    let day_id = clock.day_id();
    let ledger_tick = market.ledger_tick();
    let company_id = company_state.identity().company_id().to_owned();
    let company_state_hash = company_state.state_hash().to_owned();

    let fee_policy = TerminationFeePolicyV1::new(
        AUTOMATED_FEE_POLICY_ID.to_owned(),
        AUTOMATED_POLICY_VERSION,
        RatePpm::from_unit_interval(0).map_err(|error| {
            domain_input_failure(SettlementError::new(error.to_string()), &before)
        })?,
        Money::from_minor_units(0),
        RateBps::from_minor_units(0).map_err(|error| {
            domain_input_failure(SettlementError::new(error.to_string()), &before)
        })?,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let price_policy = TerminationReferencePricePolicyV1::stock_default_v1(
        AUTOMATED_PRICE_POLICY_ID.to_owned(),
        AUTOMATED_POLICY_VERSION,
        Price::from_raw(1).map_err(|error| {
            domain_input_failure(SettlementError::new(error.to_string()), &before)
        })?,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let budget_policy_hash = derived_id(
        AUTOMATED_BUDGET_POLICY_ID,
        &AUTOMATED_BUDGET_POLICY_VERSION.to_string(),
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let liquidity_policy_hash = derived_id(
        AUTOMATED_LIQUIDITY_POLICY_DOMAIN,
        &AUTOMATED_LIQUIDITY_POLICY_VERSION.to_string(),
    )
    .map_err(|error| domain_input_failure(error, &before))?;

    let event_key = format!(
        "{}-event-{}-{}",
        request.idempotency_key, day_id, ledger_tick
    );
    let event_id = derived_id(
        AUTOMATED_EVENT_ID_DOMAIN,
        &format!("{event_key}|{company_id}|{}", request.instrument_id),
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let zero_hash = "0".repeat(64);
    let event_draft = CompanyTerminationEventV1::new(
        event_id.clone(),
        event_key.clone(),
        company_id.clone(),
        request.instrument_id.clone(),
        TerminationKindV1::StockDelist,
        day_id,
        company_state_hash.clone(),
        company_state_hash.clone(),
        fee_policy.fee_policy_hash().to_owned(),
        fee_policy.fixed_fee(),
        zero_hash,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let event_hash = event_draft
        .recompute_event_hash()
        .map_err(|error| domain_input_failure(error, &before))?;
    let event = CompanyTerminationEventV1::new(
        event_id,
        event_key,
        company_id.clone(),
        request.instrument_id.clone(),
        TerminationKindV1::StockDelist,
        day_id,
        company_state_hash.clone(),
        company_state_hash.clone(),
        fee_policy.fee_policy_hash().to_owned(),
        fee_policy.fixed_fee(),
        event_hash,
    )
    .map_err(|error| domain_input_failure(error, &before))?;

    let mut event_added = true;
    if let Some(events) = existing_events {
        if let Some(existing) = events
            .events()
            .iter()
            .find(|candidate| candidate.event_id() == event.event_id())
        {
            if existing != &event {
                return failure_handle::<T>(
                    handle_id,
                    before,
                    request,
                    TerminationSettlementResultV1::conflict(),
                    None,
                    None,
                    None,
                    None,
                    None,
                );
            }
            event_added = false;
        } else if events
            .events()
            .iter()
            .any(|candidate| candidate.idempotency_key() == event.idempotency_key())
        {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::conflict(),
                None,
                None,
                None,
                None,
                None,
            );
        }
    }
    let mut next_events = existing_events
        .map(|snapshot| snapshot.events().to_vec())
        .unwrap_or_default();
    if event_added {
        next_events.push(event.clone());
    }
    let next_event_snapshot = TerminationEventSnapshotV1::new(next_events)
        .map_err(|error| domain_input_failure(error, &before))?;

    let mut workflow_candidate = match existing_workflow {
        Some(workflow) => workflow.clone(),
        None => {
            NpcTerminationWorkflowV1::new().map_err(|error| domain_input_failure(error, &before))?
        }
    };

    let closing_snapshots = market
        .official_close_history()
        .history(&request.instrument_id, day_id, AUTOMATED_PRICE_WINDOW_DAYS)
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("official close history lookup failed: {error}"),
            )
        })?;
    let mut closing_samples = Vec::with_capacity(closing_snapshots.len());
    for snapshot in closing_snapshots {
        let official_close = Price::from_raw(snapshot.official_close_raw()).map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("official close sample price is invalid: {error}"),
            )
        })?;
        closing_samples.push(
            TerminationClosingPriceSnapshotV1::new(
                snapshot.snapshot_id().to_owned(),
                request.instrument_id.clone(),
                snapshot.game_day(),
                official_close,
                snapshot.captured_tick(),
                snapshot.source_state_version(),
                snapshot.source_hash().to_owned(),
                true,
            )
            .map_err(|error| domain_input_failure(error, &before))?,
        );
    }
    let history_status = if closing_samples
        .windows(2)
        .any(|pair| pair[1].game_day().saturating_sub(pair[0].game_day()) != 1)
    {
        TerminationClosingPriceHistoryStatusV1::Gapped
    } else if closing_samples.len() < AUTOMATED_PRICE_WINDOW_DAYS {
        TerminationClosingPriceHistoryStatusV1::Partial
    } else {
        TerminationClosingPriceHistoryStatusV1::Complete
    };
    let closing_history = TerminationClosingPriceHistoryV1::new(
        request.instrument_id.clone(),
        day_id,
        history_status,
        closing_samples,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let price_request = TerminationPriceRequestV1::new(
        event.event_id().to_owned(),
        request.instrument_id.clone(),
        day_id,
        day_id,
        ledger_tick,
        ledger_tick,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let price_result =
        workflow_candidate.evaluate_price(&price_request, &price_policy, &closing_history, &event);
    match price_result.outcome() {
        TerminationPriceRecordOutcomeV1::Rejected => {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::PriceRecordMismatch,
                ),
                None,
                None,
                None,
                None,
                None,
            );
        }
        TerminationPriceRecordOutcomeV1::Conflict => {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::conflict(),
                None,
                None,
                None,
                None,
                None,
            );
        }
        TerminationPriceRecordOutcomeV1::Deferred => {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::deferred(
                    TerminationSettlementReasonCodeV1::NoLiquidity,
                ),
                None,
                None,
                None,
                None,
                None,
            );
        }
        TerminationPriceRecordOutcomeV1::Created | TerminationPriceRecordOutcomeV1::Existing => {}
    };
    let Some(record) = price_result.record().cloned() else {
        return Err(snapshot_failure(
            before,
            "termination price evaluation returned no committed record",
        ));
    };
    if record.status() != TerminationPriceStatusV1::Certified {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::deferred(TerminationSettlementReasonCodeV1::NoLiquidity),
            None,
            None,
            None,
            None,
            None,
        );
    }

    let plan_request = TerminationExecutionPlanRequestV1::new(
        event.event_id().to_owned(),
        record.record_id().to_owned(),
        AUTOMATED_POLICY_VERSION,
        fee_policy.clone(),
        AUTOMATED_BUDGET_POLICY_ID.to_owned(),
        AUTOMATED_BUDGET_POLICY_VERSION,
        budget_policy_hash.clone(),
        ledger_tick,
        ledger_tick,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let plan_result = workflow_candidate.issue_plan(&plan_request, &event);
    let plan = match plan_result.outcome() {
        TerminationExecutionPlanOutcomeV1::Rejected => {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::PlanUnavailable,
                ),
                None,
                None,
                None,
                None,
                None,
            );
        }
        TerminationExecutionPlanOutcomeV1::Conflict => {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::conflict(),
                None,
                None,
                None,
                None,
                None,
            );
        }
        TerminationExecutionPlanOutcomeV1::Created
        | TerminationExecutionPlanOutcomeV1::Existing => {
            plan_result.plan().cloned().ok_or_else(|| {
                snapshot_failure(before.clone(), "termination plan issuance returned no plan")
            })?
        }
    };
    if plan.termination_price_record_id() != record.record_id()
        || plan.record_hash() != record.record_hash()
    {
        return Err(snapshot_failure(
            before,
            "termination plan does not bind the selected price record",
        ));
    }

    let quote_identity = format!(
        "{}|{}|{}|{}|{}",
        plan.plan_id(),
        plan.plan_hash(),
        request.account_id,
        day_id,
        ledger_tick
    );
    let quote_id = derived_id(AUTOMATED_QUOTE_ID_DOMAIN, &quote_identity)
        .map_err(|error| domain_input_failure(error, &before))?;
    let quote_idempotency = derived_id(AUTOMATED_QUOTE_IDEMPOTENCY_DOMAIN, &quote_identity)
        .map_err(|error| domain_input_failure(error, &before))?;
    let Some(expires_at_tick) = ledger_tick
        .checked_add(AUTOMATED_QUOTE_LIFETIME_TICKS)
        .filter(|value| *value <= i64::MAX as u64)
    else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            TerminationSettlementResultV1::rejected(TerminationSettlementReasonCodeV1::Overflow),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let quote = TerminationLiquidityQuoteV1::new(
        quote_id,
        quote_idempotency,
        plan.plan_id().to_owned(),
        plan.plan_hash().to_owned(),
        request.account_id.clone(),
        request.instrument_id.clone(),
        event.event_id().to_owned(),
        event.event_hash().to_owned(),
        record.record_id().to_owned(),
        record.record_series_id().to_owned(),
        record.record_version(),
        record.record_hash().to_owned(),
        record.game_day(),
        record.collection_end_game_day(),
        record.sample_window_hash().to_owned(),
        record.state_generation(),
        day_id,
        ledger_tick,
        clock.market_evidence_hash().to_owned(),
        Money::from_minor_units(i64::MAX),
        Money::from_minor_units(i64::MAX),
        plan.fee_policy_hash().to_owned(),
        plan.fee_policy_version(),
        plan.settlement_fee_rate(),
        plan.fixed_fee(),
        plan.explicit_termination_haircut(),
        plan.settlement_mode(),
        plan.settlement_queue_policy_version(),
        plan.settlement_budget_policy_hash().to_owned(),
        AUTOMATED_LIQUIDITY_POLICY_VERSION,
        liquidity_policy_hash,
        expires_at_tick,
        sxb_settlement::TerminationLiquidityQuoteStatusV1::Certified,
        "NONE".to_owned(),
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    match workflow_candidate
        .register_quote(quote.clone())
        .map_err(|error| domain_input_failure(error, &before))?
    {
        TerminationQuoteRegistrationOutcomeV1::Created
        | TerminationQuoteRegistrationOutcomeV1::Existing => {}
        TerminationQuoteRegistrationOutcomeV1::Conflict => {
            return failure_handle::<T>(
                handle_id,
                before,
                request,
                TerminationSettlementResultV1::conflict(),
                None,
                None,
                None,
                None,
                None,
            );
        }
    }

    let command = TerminationSettlementCommandV1::new(
        request.idempotency_key.clone(),
        request.account_id.clone(),
        company_id,
        request.instrument_id.clone(),
        plan.plan_id().to_owned(),
        quote.quote_id().to_owned(),
        quote.quote_hash().to_owned(),
        company_state_hash,
        clock.market_evidence_hash().to_owned(),
        entry.committed.runtime.generation_id(),
        day_id,
        ledger_tick,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let input = build_settlement_input(entry, &command, &before)?;
    let proposal = workflow_candidate.prepare_settlement(&command, Some(&event), &input);
    let proposal_result = proposal.result().clone();

    match proposal_result.status() {
        TerminationSettlementStatusV1::Applied => {
            let batch = proposal
                .batch()
                .cloned()
                .ok_or_else(|| snapshot_failure(before.clone(), "applied proposal lacks batch"))?;
            let cashflow = proposal.cashflow().cloned().ok_or_else(|| {
                snapshot_failure(before.clone(), "applied proposal lacks cashflow")
            })?;
            let queue = proposal
                .queue()
                .cloned()
                .ok_or_else(|| snapshot_failure(before.clone(), "applied proposal lacks queue"))?;
            let effects = proposal.host_effects().ok_or_else(|| {
                snapshot_failure(before.clone(), "applied proposal lacks host effects")
            })?;
            let effects_command = effects.command().clone();
            let company_settlement = effects.company_settlement().cloned();
            let ledger_transaction = effects.ledger_transaction().clone();
            let next_position_account = effects.next_position_account().clone();

            let mut runtime_candidate = entry.committed.runtime.clone();
            if let Err(error) = runtime_candidate.apply_termination_settlement_host_effects(
                effects_command.account_id(),
                effects_command.instrument_id(),
                &ledger_transaction,
                &next_position_account,
                entry.committed.market.view(),
            ) {
                let evidence = format!(
                    "termination host effect application failed: {}",
                    error
                        .diagnostic()
                        .unwrap_or("runtime rejected prepared host effects")
                );
                let result = recovery_required_result(evidence);
                return failure_handle::<T>(
                    handle_id, before, request, result, None, None, None, None, None,
                );
            }
            let company_day_candidate = match company_settlement.as_ref() {
                Some(settlement) => match apply_company_settlement(entry, settlement, &before) {
                    Ok(value) => Some(value),
                    Err(failure) => {
                        let evidence = format!(
                            "termination company settlement failed: {}",
                            failure
                                .diagnostic
                                .unwrap_or_else(|| failure.code.to_owned())
                        );
                        let result = recovery_required_result(evidence);
                        return failure_handle::<T>(
                            handle_id, before, request, result, None, None, None, None, None,
                        );
                    }
                },
                None => entry.committed.company_day.clone(),
            };
            let committed_result = match workflow_candidate.commit_prepared_settlement(proposal) {
                Ok(value) => value,
                Err(error) => {
                    let result = recovery_required_result(format!(
                        "termination store candidate commit failed: {error}"
                    ));
                    return failure_handle::<T>(
                        handle_id, before, request, result, None, None, None, None, None,
                    );
                }
            };
            if let Err(failure) =
                validate_runtime_workflow_closure(&runtime_candidate, &workflow_candidate)
            {
                let evidence = format!(
                    "termination runtime workflow closure failed: {}",
                    failure
                        .diagnostic
                        .unwrap_or_else(|| failure.code.to_owned())
                );
                let result = recovery_required_result(evidence);
                return failure_handle::<T>(
                    handle_id, before, request, result, None, None, None, None, None,
                );
            }
            let shared_workflow =
                match share_termination_workflow(workflow_candidate.store_snapshot().clone()) {
                    Ok(value) => value,
                    Err(failure) => {
                        let evidence = format!(
                            "termination owner snapshot failed: {}",
                            failure
                                .diagnostic
                                .unwrap_or_else(|| failure.code.to_owned())
                        );
                        let result = recovery_required_result(evidence);
                        return failure_handle::<T>(
                            handle_id, before, request, result, None, None, None, None, None,
                        );
                    }
                };
            let company_day_state_hash = match company_day_candidate.as_deref() {
                Some(shared) => match shared.domain.capture_snapshot() {
                    Ok(snapshot) => Some(snapshot.state_hash().to_owned()),
                    Err(error) => {
                        let result = recovery_required_result(format!(
                            "company day capture failed after termination settlement: {error}"
                        ));
                        return failure_handle::<T>(
                            handle_id, before, request, result, None, None, None, None, None,
                        );
                    }
                },
                None => None,
            };
            let store_state_hash = shared_workflow
                .workflow
                .store_snapshot()
                .state_hash()
                .to_owned();
            let events_state_hash = next_event_snapshot.state_hash().to_owned();
            let receipt = T::build(
                request,
                &committed_result,
                Some(NpcTerminationArtifacts {
                    record: &record,
                    plan: &plan,
                    quote: &quote,
                    batch: &batch,
                    cashflow: &cashflow,
                    queue: &queue,
                    company_settlement: company_settlement.as_ref(),
                }),
                Some(&events_state_hash),
                Some(&store_state_hash),
                company_day_state_hash.as_deref(),
                &before,
            )?;

            let mut committed = entry.committed.clone();
            committed.runtime = runtime_candidate;
            committed.company_day = company_day_candidate;
            if event_added {
                committed.termination_events = Some(Arc::new(SharedTerminationEvents {
                    snapshot: next_event_snapshot,
                }));
            }
            committed.termination_store = Some(shared_workflow);
            let next_state_hash = committed
                .state_hash()
                .map_err(|failure| attach_observation(failure, &before))?;
            if next_state_hash == before.state_hash {
                let result = recovery_required_result(
                    "termination settlement produced no committed state change",
                );
                return failure_handle::<T>(
                    handle_id, before, request, result, None, None, None, None, None,
                );
            }
            Ok(NpcTerminationLockedOutcome::Commit {
                candidate: committed,
                before,
                status: "APPLIED",
                result: receipt,
            })
        }
        TerminationSettlementStatusV1::Replayed => {
            let batch = proposal
                .batch()
                .ok_or_else(|| snapshot_failure(before.clone(), "replayed proposal lacks batch"))?;
            let cashflow = proposal.cashflow().ok_or_else(|| {
                snapshot_failure(before.clone(), "replayed proposal lacks cashflow")
            })?;
            let queue = proposal
                .queue()
                .ok_or_else(|| snapshot_failure(before.clone(), "replayed proposal lacks queue"))?;
            let replay = TerminationSettlementResultV1::replayed(
                batch.batch_id().to_owned(),
                cashflow.cashflow_id().to_owned(),
                queue.queue_id().to_owned(),
            );
            let events_hash = entry
                .committed
                .termination_events
                .as_deref()
                .map(|value| value.snapshot.state_hash());
            let store_hash = entry
                .committed
                .termination_store
                .as_deref()
                .map(|value| value.workflow.store_snapshot().state_hash());
            let company_day_hash = entry
                .committed
                .company_day
                .as_deref()
                .map(|value| value.domain.state_hash())
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("company day state hash failed during replay: {error}"),
                    )
                })?;
            failure_handle::<T>(
                handle_id,
                before,
                request,
                replay,
                Some(NpcTerminationArtifacts {
                    record: &record,
                    plan: &plan,
                    quote: &quote,
                    batch,
                    cashflow,
                    queue,
                    company_settlement: None,
                }),
                events_hash,
                store_hash,
                company_day_hash.as_deref(),
                None,
            )
        }
        TerminationSettlementStatusV1::Deferred
        | TerminationSettlementStatusV1::Rejected
        | TerminationSettlementStatusV1::Conflict => failure_handle::<T>(
            handle_id,
            before,
            request,
            proposal_result,
            None,
            None,
            None,
            None,
            None,
        ),
        TerminationSettlementStatusV1::RecoveryRequired => {
            let evidence = proposal_result
                .recovery_evidence()
                .filter(|value| !value.trim().is_empty())
                .unwrap_or("termination settlement requires recovery")
                .to_owned();
            failure_handle::<T>(
                handle_id,
                before,
                request,
                recovery_required_result(evidence),
                None,
                None,
                None,
                None,
                None,
            )
        }
    }
}

fn replay_committed_npc_termination<T: NpcTerminationReceiptBuilder>(
    handle_id: u64,
    entry: &HandleEntry,
    workflow: &NpcTerminationWorkflowV1,
    request: &ExecuteNpcTerminationRequest,
    before: Observation,
) -> Result<NpcTerminationLockedOutcome<T::Output>, LiveFailure> {
    let Some(result) = workflow.settlement_by_idempotency_key(&request.idempotency_key) else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination settlement result is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    if result.status() != TerminationSettlementStatusV1::Applied {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination settlement result is not applied"),
            None,
            None,
            None,
            None,
            None,
        );
    }
    let (Some(batch_id), Some(cashflow_id), Some(queue_id)) =
        (result.batch_id(), result.cashflow_id(), result.queue_id())
    else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination settlement references are incomplete"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let snapshot = workflow.store_snapshot();
    let Some(batch) = snapshot
        .batches()
        .iter()
        .find(|batch| batch.batch_id() == batch_id)
    else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination batch is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let Some(cashflow) = snapshot
        .cashflows()
        .iter()
        .find(|cashflow| cashflow.cashflow_id() == cashflow_id)
    else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination cashflow is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let Some(queue) = snapshot
        .queues()
        .iter()
        .find(|queue| queue.queue_id() == queue_id)
    else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination queue is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let Some(plan) = workflow.execution_plan(batch.plan().plan_id()) else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination plan is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let Some(record) = workflow.price_record(plan.termination_price_record_id()) else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination price record is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let Some(quote) = workflow.liquidity_quote(batch.quote_id()) else {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result("committed termination quote is missing"),
            None,
            None,
            None,
            None,
            None,
        );
    };
    let ledger_transaction = cashflow.ledger_transaction();
    if entry.committed.runtime.ledger().find_committed_transaction(
        ledger_transaction.account_id(),
        ledger_transaction.transaction_id(),
    ) != Some(ledger_transaction)
    {
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result(
                "committed termination ledger transaction is missing or differs",
            ),
            None,
            None,
            None,
            None,
            None,
        );
    }
    if let Err(failure) = validate_runtime_workflow_closure(&entry.committed.runtime, workflow) {
        let evidence = format!(
            "committed termination closure failed: {}",
            failure
                .diagnostic
                .unwrap_or_else(|| failure.code.to_owned())
        );
        return failure_handle::<T>(
            handle_id,
            before,
            request,
            recovery_required_result(evidence),
            None,
            None,
            None,
            None,
            None,
        );
    }
    let replayed = TerminationSettlementResultV1::replayed(
        batch_id.to_owned(),
        cashflow_id.to_owned(),
        queue_id.to_owned(),
    );
    let events_hash = entry
        .committed
        .termination_events
        .as_deref()
        .map(|value| value.snapshot.state_hash());
    let store_hash = Some(snapshot.state_hash());
    let company_day_hash = entry
        .committed
        .company_day
        .as_deref()
        .map(|value| value.domain.state_hash())
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("company day state hash failed during replay: {error}"),
            )
        })?;
    failure_handle::<T>(
        handle_id,
        before,
        request,
        replayed,
        Some(NpcTerminationArtifacts {
            record,
            plan,
            quote,
            batch,
            cashflow,
            queue,
            company_settlement: None,
        }),
        events_hash,
        store_hash,
        company_day_hash.as_deref(),
        None,
    )
}

#[allow(clippy::too_many_arguments)]
fn failure_handle<T: NpcTerminationReceiptBuilder>(
    handle_id: u64,
    before: Observation,
    request: &ExecuteNpcTerminationRequest,
    result: TerminationSettlementResultV1,
    artifacts: Option<NpcTerminationArtifacts<'_>>,
    events_state_hash: Option<&str>,
    store_state_hash: Option<&str>,
    company_day_state_hash: Option<&str>,
    observation_for_diagnostic: Option<&Observation>,
) -> Result<NpcTerminationLockedOutcome<T::Output>, LiveFailure> {
    let _ = handle_id;
    let diagnostic_observation = observation_for_diagnostic.unwrap_or(&before);
    let receipt = T::build(
        request,
        &result,
        artifacts,
        events_state_hash,
        store_state_hash,
        company_day_state_hash,
        diagnostic_observation,
    )?;
    Ok(NpcTerminationLockedOutcome::Respond {
        observation: before,
        status: settlement_status_name(result.status()),
        result: receipt,
    })
}

fn npc_termination_receipt_model(
    request: &ExecuteNpcTerminationRequest,
    result: &TerminationSettlementResultV1,
    artifacts: Option<NpcTerminationArtifacts<'_>>,
    events_state_hash: Option<&str>,
    store_state_hash: Option<&str>,
    company_day_state_hash: Option<&str>,
    before: &Observation,
) -> Result<ExecuteNpcTerminationResult, LiveFailure> {
    let settlement_result_snapshot =
        encode_termination_settlement_result_binary(result).map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination result encoding failed: {error}"),
            )
        })?;
    let (
        price_record_snapshot,
        plan_snapshot,
        quote_snapshot,
        batch_snapshot,
        cashflow_snapshot,
        queue_snapshot,
        ledger_transaction_snapshot,
        company_settlement,
    ) = match artifacts {
        Some(value) => (
            Some(
                PriceRecordSnapshot::from_domain(value.record).map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination price record projection failed: {error}"),
                    )
                })?,
            ),
            Some(
                ExecutionPlanSnapshot::from_domain(value.plan, value.record).map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination plan projection failed: {error}"),
                    )
                })?,
            ),
            Some(
                LiquidityQuoteSnapshot::from_domain(value.quote, value.plan, value.record)
                    .map_err(|error| {
                        snapshot_failure(
                            before.clone(),
                            format!("termination quote projection failed: {error}"),
                        )
                    })?,
            ),
            Some(
                ExecutionBatchSnapshot::from_domain(value.batch, value.plan, value.quote).map_err(
                    |error| {
                        snapshot_failure(
                            before.clone(),
                            format!("termination batch projection failed: {error}"),
                        )
                    },
                )?,
            ),
            Some(
                SettlementCashflowSnapshot::from_domain(
                    value.cashflow,
                    value.plan,
                    value.record,
                    value.quote,
                )
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination cashflow projection failed: {error}"),
                    )
                })?,
            ),
            Some(
                ExecutionQueueSnapshot::from_domain(value.queue, value.plan, value.record)
                    .map_err(|error| {
                        snapshot_failure(
                            before.clone(),
                            format!("termination queue projection failed: {error}"),
                        )
                    })?,
            ),
            Some(LedgerTransactionWireV1::from(
                value.cashflow.ledger_transaction(),
            )),
            value
                .company_settlement
                .map(|settlement| TerminationCompanySettlementView {
                    company_id: settlement.company_id().to_owned(),
                    expected_company_state_hash: settlement
                        .expected_company_state_hash()
                        .to_owned(),
                    cashflow_id: settlement.cashflow_id().to_owned(),
                    cashflow_payload_hash: settlement.cashflow_payload_hash().to_owned(),
                    settlement_game_day: settlement.settlement_game_day(),
                }),
        ),
        None => (None, None, None, None, None, None, None, None),
    };
    Ok(ExecuteNpcTerminationResult {
        schema_version: TERMINATION_SCHEMA_VERSION,
        status: settlement_status_name(result.status()).to_owned(),
        reason_code: result
            .reason_code()
            .map(settlement_reason_name)
            .map(str::to_owned),
        recovery_evidence: result.recovery_evidence().map(str::to_owned),
        account_id: request.account_id.clone(),
        instrument_id: request.instrument_id.clone(),
        idempotency_key: request.idempotency_key.clone(),
        settlement_result_snapshot: Some(settlement_result_snapshot),
        price_record_snapshot,
        plan_snapshot,
        quote_snapshot,
        batch_snapshot,
        cashflow_snapshot,
        ledger_transaction_snapshot,
        queue_snapshot,
        company_settlement,
        termination_events_state_hash: events_state_hash.map(str::to_owned),
        termination_store_state_hash: store_state_hash.map(str::to_owned),
        company_day_state_hash: company_day_state_hash.map(str::to_owned),
    })
}

fn recovery_required_result(evidence: impl Into<String>) -> TerminationSettlementResultV1 {
    let mut evidence = evidence.into();
    if evidence.trim().is_empty() {
        evidence = "termination recovery required".to_owned();
    }
    TerminationSettlementResultV1::recovery_required(evidence)
        .unwrap_or_else(|_| TerminationSettlementResultV1::conflict())
}

fn validate_request_identifier(
    value: &str,
    maximum_length: usize,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    if value.is_empty()
        || value.len() > maximum_length
        || value.bytes().any(|byte| !(0x21..=0x7e).contains(&byte))
    {
        return Err(request_failure(
            observation,
            "termination request identifier is invalid",
        ));
    }
    Ok(())
}

fn request_failure(observation: &Observation, message: &str) -> LiveFailure {
    LiveFailure::with_observation(DIAG_REQUEST, observation.clone()).diagnostic_with(message)
}

fn parse_typed_command(
    request: TerminationCommandRequest,
) -> Result<(CommandFence, ParsedTerminationCommand), LiveFailure> {
    let TerminationCommandRequest {
        schema_version,
        expected_generation,
        expected_sequence,
        action,
        event_id,
        idempotency_key,
        company_id,
        instrument_id,
        kind,
        game_day,
        company_state_hash,
        source_evidence_hash,
        fee_policy_hash,
        termination_fee_minor_units,
        price_request,
        policy,
        history,
        plan_request,
        quote_snapshot,
        command_snapshot,
    } = request;
    match action.as_str() {
        "RECORD_EVENT" => {
            if price_request.is_some()
                || policy.is_some()
                || history.is_some()
                || plan_request.is_some()
                || quote_snapshot.is_some()
                || command_snapshot.is_some()
            {
                return Err(termination_typed_request_error(
                    "RECORD_EVENT contains fields belonging to another action",
                ));
            }
            let fence = validate_action_fields(
                schema_version,
                &action,
                "RECORD_EVENT",
                &expected_generation,
                expected_sequence,
            )?;
            Ok((
                fence,
                ParsedTerminationCommand::RecordEvent(RecordEventRequest {
                    schema_version,
                    expected_generation,
                    expected_sequence,
                    action,
                    event_id: typed_required(event_id, "eventId")?,
                    idempotency_key: typed_required(idempotency_key, "idempotencyKey")?,
                    company_id: typed_required(company_id, "companyId")?,
                    instrument_id: typed_required(instrument_id, "instrumentId")?,
                    kind: typed_required(kind, "kind")?,
                    game_day: typed_required(game_day, "gameDay")?,
                    company_state_hash: typed_required(company_state_hash, "companyStateHash")?,
                    source_evidence_hash: typed_required(
                        source_evidence_hash,
                        "sourceEvidenceHash",
                    )?,
                    fee_policy_hash: typed_required(fee_policy_hash, "feePolicyHash")?,
                    termination_fee_minor_units: typed_required(
                        termination_fee_minor_units,
                        "terminationFeeMinorUnits",
                    )?,
                }),
            ))
        }
        "EVALUATE_PRICE" => {
            if event_id.is_some()
                || idempotency_key.is_some()
                || company_id.is_some()
                || instrument_id.is_some()
                || kind.is_some()
                || game_day.is_some()
                || company_state_hash.is_some()
                || source_evidence_hash.is_some()
                || fee_policy_hash.is_some()
                || termination_fee_minor_units.is_some()
                || plan_request.is_some()
                || quote_snapshot.is_some()
                || command_snapshot.is_some()
            {
                return Err(termination_typed_request_error(
                    "EVALUATE_PRICE contains fields belonging to another action",
                ));
            }
            let fence = validate_action_fields(
                schema_version,
                &action,
                "EVALUATE_PRICE",
                &expected_generation,
                expected_sequence,
            )?;
            Ok((
                fence,
                ParsedTerminationCommand::EvaluatePrice(EvaluatePriceRequest {
                    schema_version,
                    expected_generation,
                    expected_sequence,
                    action,
                    request: typed_required(price_request, "priceRequest")?,
                    policy: typed_required(policy, "policy")?,
                    history: typed_required(history, "history")?,
                }),
            ))
        }
        "ISSUE_PLAN" => {
            if event_id.is_some()
                || idempotency_key.is_some()
                || company_id.is_some()
                || instrument_id.is_some()
                || kind.is_some()
                || game_day.is_some()
                || company_state_hash.is_some()
                || source_evidence_hash.is_some()
                || fee_policy_hash.is_some()
                || termination_fee_minor_units.is_some()
                || price_request.is_some()
                || policy.is_some()
                || history.is_some()
                || quote_snapshot.is_some()
                || command_snapshot.is_some()
            {
                return Err(termination_typed_request_error(
                    "ISSUE_PLAN contains fields belonging to another action",
                ));
            }
            let fence = validate_action_fields(
                schema_version,
                &action,
                "ISSUE_PLAN",
                &expected_generation,
                expected_sequence,
            )?;
            Ok((
                fence,
                ParsedTerminationCommand::IssuePlan(IssuePlanRequest {
                    schema_version,
                    expected_generation,
                    expected_sequence,
                    action,
                    request: typed_required(plan_request, "planRequest")?,
                }),
            ))
        }
        "REGISTER_QUOTE" => {
            if event_id.is_some()
                || idempotency_key.is_some()
                || company_id.is_some()
                || instrument_id.is_some()
                || kind.is_some()
                || game_day.is_some()
                || company_state_hash.is_some()
                || source_evidence_hash.is_some()
                || fee_policy_hash.is_some()
                || termination_fee_minor_units.is_some()
                || price_request.is_some()
                || policy.is_some()
                || history.is_some()
                || plan_request.is_some()
                || command_snapshot.is_some()
            {
                return Err(termination_typed_request_error(
                    "REGISTER_QUOTE contains fields belonging to another action",
                ));
            }
            let fence = validate_action_fields(
                schema_version,
                &action,
                "REGISTER_QUOTE",
                &expected_generation,
                expected_sequence,
            )?;
            Ok((
                fence,
                ParsedTerminationCommand::RegisterQuote(RegisterQuoteRequest {
                    schema_version,
                    expected_generation,
                    expected_sequence,
                    action,
                    quote_snapshot: typed_required(quote_snapshot, "quoteSnapshot")?,
                }),
            ))
        }
        "SETTLE" => {
            if event_id.is_some()
                || idempotency_key.is_some()
                || company_id.is_some()
                || instrument_id.is_some()
                || kind.is_some()
                || game_day.is_some()
                || company_state_hash.is_some()
                || source_evidence_hash.is_some()
                || fee_policy_hash.is_some()
                || termination_fee_minor_units.is_some()
                || price_request.is_some()
                || policy.is_some()
                || history.is_some()
                || plan_request.is_some()
                || quote_snapshot.is_some()
            {
                return Err(termination_typed_request_error(
                    "SETTLE contains fields belonging to another action",
                ));
            }
            let fence = validate_action_fields(
                schema_version,
                &action,
                "SETTLE",
                &expected_generation,
                expected_sequence,
            )?;
            Ok((
                fence,
                ParsedTerminationCommand::Settle(SettleRequest {
                    schema_version,
                    expected_generation,
                    expected_sequence,
                    action,
                    command_snapshot: typed_required(command_snapshot, "commandSnapshot")?,
                }),
            ))
        }
        _ => Err(termination_typed_request_error(format!(
            "unknown termination action: {action}"
        ))),
    }
}

fn termination_typed_request_error(message: impl Into<String>) -> LiveFailure {
    LiveFailure::diagnostic(DIAG_REQUEST, message)
}

fn typed_required<T>(value: Option<T>, field: &str) -> Result<T, LiveFailure> {
    value.ok_or_else(|| {
        termination_typed_request_error(format!("termination request field {field} is required"))
    })
}

fn validate_action_fields(
    schema_version: u32,
    action: &str,
    expected_action: &str,
    expected_generation: &str,
    expected_sequence: u64,
) -> Result<CommandFence, LiveFailure> {
    if schema_version != TERMINATION_SCHEMA_VERSION || action != expected_action {
        return Err(LiveFailure::new(DIAG_REQUEST));
    }
    Ok(CommandFence {
        expected_generation: expected_generation.to_owned(),
        expected_sequence,
    })
}

/// 执行一条终止工作流写命令。
#[cfg(test)]
pub(crate) fn termination_command(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        let request: TerminationCommandRequest = match serde_json::from_str(source) {
            Ok(request) => request,
            Err(error) => {
                return typed_test_failure(
                    handle_id,
                    termination_typed_request_error(format!("termination request JSON: {error}")),
                );
            }
        };
        match op_118_termination_command_live_typed(handle_id, request) {
            Ok((observation, status, result)) => {
                typed_test_response(handle_id, observation, status, result)
            }
            Err(failure) => typed_test_failure(handle_id, failure),
        }
    })
}

pub(crate) fn op_118_termination_command_live_typed(
    handle_id: u64,
    request: TerminationCommandRequest,
) -> Result<(Observation, &'static str, TerminationCommandResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let (fence_request, command) =
            parse_typed_command(request).map_err(|failure| attach_observation(failure, &before))?;
        let outcome = execute_termination_command::<TypedTerminationCommandReceipt>(
            entry,
            fence_request,
            command,
            before,
        )?;
        match outcome {
            TerminationCommandLockedOutcome::Respond {
                observation,
                status,
                result,
            } => Ok((observation, status, result)),
            TerminationCommandLockedOutcome::Commit {
                candidate,
                before,
                status,
                result,
            } => commit_committed_candidate_typed(entry, candidate, before, status, result),
        }
    })
}

fn execute_termination_command<T: TerminationCommandReceiptBuilder>(
    entry: &mut HandleEntry,
    fence_request: CommandFence,
    command: ParsedTerminationCommand,
    before: Observation,
) -> Result<TerminationCommandLockedOutcome<T::Output>, LiveFailure> {
    fence(
        entry,
        &fence_request.expected_generation,
        fence_request.expected_sequence,
        &before,
    )?;
    match command {
        ParsedTerminationCommand::RecordEvent(request) => record_event::<T>(entry, request, before),
        ParsedTerminationCommand::EvaluatePrice(request) => {
            evaluate_price::<T>(entry, request, before)
        }
        ParsedTerminationCommand::IssuePlan(request) => issue_plan::<T>(entry, request, before),
        ParsedTerminationCommand::RegisterQuote(request) => {
            register_quote::<T>(entry, request, before)
        }
        ParsedTerminationCommand::Settle(request) => settle::<T>(entry, request, before),
    }
}

/// 读取 committed 终止域摘要、快照或按身份查询的回执。
#[cfg(test)]
pub(crate) fn read_termination_state(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        let request: ReadTerminationStateRequest = match serde_json::from_str(source) {
            Ok(request) => request,
            Err(error) => {
                return typed_test_failure(
                    handle_id,
                    termination_typed_request_error(format!(
                        "termination read request JSON: {error}"
                    )),
                );
            }
        };
        match op_119_read_termination_state_live_typed(handle_id, request) {
            Ok((observation, status, result)) => {
                typed_test_response(handle_id, observation, status, result)
            }
            Err(failure) => typed_test_failure(handle_id, failure),
        }
    })
}

#[cfg(test)]
fn typed_test_failure(handle_id: u64, mut failure: LiveFailure) -> LiveHandleResponse {
    if failure.observation.is_none() && handle_id != 0 {
        failure.observation = run_handle(handle_id, |entry| entry.observation()).ok();
    }
    LiveHandleResponse::failure(Some(handle_id), failure)
}

#[cfg(test)]
fn typed_test_response<T: Serialize>(
    handle_id: u64,
    observation: Observation,
    status: &'static str,
    result: T,
) -> LiveHandleResponse {
    match serde_json::to_value(result) {
        Ok(value) if status == "REJECTED" => {
            LiveHandleResponse::rejected(handle_id, observation, value)
        }
        Ok(value) => LiveHandleResponse::success(status, handle_id, observation, Some(value), None),
        Err(error) => LiveHandleResponse::failure(
            Some(handle_id),
            snapshot_failure(
                observation,
                format!("typed termination result serialization: {error}"),
            ),
        ),
    }
}

fn op_119_read_termination_state_live_typed(
    handle_id: u64,
    request: ReadTerminationStateRequest,
) -> Result<(Observation, &'static str, TerminationStateResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        if request.schema_version != TERMINATION_SCHEMA_VERSION {
            return Err(command_failure(
                before,
                "termination read schemaVersion must be 1",
            ));
        }
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let result = read_state_result_model(entry, &request, &before)?;
        Ok((before, "TERMINATION_STATE", result))
    })
}

fn record_event<T: TerminationCommandReceiptBuilder>(
    entry: &mut HandleEntry,
    request: RecordEventRequest,
    before: Observation,
) -> Result<TerminationCommandLockedOutcome<T::Output>, LiveFailure> {
    if request.kind != "STOCK_DELIST" {
        return Err(command_failure(
            before,
            "termination kind must be STOCK_DELIST",
        ));
    }
    let fee = Money::from_minor_units(request.termination_fee_minor_units);
    let zero_hash = "0".repeat(64);
    let draft = CompanyTerminationEventV1::new(
        request.event_id.clone(),
        request.idempotency_key.clone(),
        request.company_id.clone(),
        request.instrument_id.clone(),
        TerminationKindV1::StockDelist,
        request.game_day,
        request.company_state_hash.clone(),
        request.source_evidence_hash.clone(),
        request.fee_policy_hash.clone(),
        fee,
        zero_hash,
    )
    .map_err(|error| domain_input_failure(error, &before))?;
    let event_hash = draft
        .recompute_event_hash()
        .map_err(|error| domain_input_failure(error, &before))?;
    let event = CompanyTerminationEventV1::new(
        request.event_id.clone(),
        request.idempotency_key.clone(),
        request.company_id.clone(),
        request.instrument_id.clone(),
        TerminationKindV1::StockDelist,
        request.game_day,
        request.company_state_hash.clone(),
        request.source_evidence_hash.clone(),
        request.fee_policy_hash.clone(),
        fee,
        event_hash,
    )
    .map_err(|error| domain_input_failure(error, &before))?;

    let (events, workflow) = paired_termination_domains(entry, &before)?;
    if let Some(snapshot) = events {
        if let Some(existing) = snapshot
            .events()
            .iter()
            .find(|candidate| candidate.event_id() == request.event_id)
        {
            if existing == &event {
                let result = T::build(
                    TerminationCommandReceipt::RecordEvent {
                        outcome: "EXISTING",
                        event: &event,
                        events_state_hash: snapshot.state_hash(),
                        store_state_hash: workflow.map(|value| value.store_snapshot().state_hash()),
                    },
                    &before,
                )?;
                return Ok(TerminationCommandLockedOutcome::Respond {
                    observation: before,
                    status: "REPLAYED",
                    result,
                });
            }
            return Err(conflict_failure(
                before,
                "termination event identity was reused with a different payload",
            ));
        }
        if snapshot
            .events()
            .iter()
            .any(|existing| existing.idempotency_key() == request.idempotency_key)
        {
            return Err(conflict_failure(
                before,
                "termination event idempotency key was reused with a different identity",
            ));
        }
    }

    let market = entry.committed.market.view();
    if request.game_day != market.day_id() {
        return Err(command_failure(
            before,
            "termination event gameDay differs from the committed market day",
        ));
    }
    if !market.contains_instrument(&request.instrument_id) {
        return Err(command_failure(
            before,
            "termination event instrument is absent from committed market quotes",
        ));
    }
    let company_day = entry
        .committed
        .company_day
        .as_deref()
        .ok_or_else(|| command_failure(before.clone(), "company day domain is unavailable"))?;
    let state = company_day
        .domain
        .lifecycle()
        .find(&request.company_id)
        .ok_or_else(|| {
            command_failure(
                before.clone(),
                "termination event company is absent from committed company lifecycle",
            )
        })?;
    if state.state_hash() != request.company_state_hash
        || state.instrument_lifecycle() != InstrumentLifecycle::DelistPending
        || state.listed()
    {
        return Err(command_failure(
            before,
            "termination event must bind the current unlisted DELIST_PENDING company state",
        ));
    }

    let mut next_events = events.map_or_else(Vec::new, |snapshot| snapshot.events().to_vec());
    next_events.push(event.clone());
    let snapshot = TerminationEventSnapshotV1::new(next_events)
        .map_err(|error| domain_input_failure(error, &before))?;
    let next_workflow = match workflow {
        Some(value) => value.clone(),
        None => {
            NpcTerminationWorkflowV1::new().map_err(|error| domain_input_failure(error, &before))?
        }
    };
    let shared_workflow = share_termination_workflow(next_workflow.store_snapshot().clone())
        .map_err(|failure| owner_share_failure(failure, &before))?;
    let result = T::build(
        TerminationCommandReceipt::RecordEvent {
            outcome: "CREATED",
            event: &event,
            events_state_hash: snapshot.state_hash(),
            store_state_hash: Some(shared_workflow.workflow.store_snapshot().state_hash()),
        },
        &before,
    )?;
    let mut committed = entry.committed.clone();
    committed.termination_events = Some(Arc::new(SharedTerminationEvents { snapshot }));
    committed.termination_store = Some(shared_workflow);
    Ok(TerminationCommandLockedOutcome::Commit {
        candidate: committed,
        before,
        status: "APPLIED",
        result,
    })
}

fn evaluate_price<T: TerminationCommandReceiptBuilder>(
    entry: &mut HandleEntry,
    request: EvaluatePriceRequest,
    before: Observation,
) -> Result<TerminationCommandLockedOutcome<T::Output>, LiveFailure> {
    let (events, workflow) = paired_termination_domains(entry, &before)?;
    let events = events
        .ok_or_else(|| command_failure(before.clone(), "termination events are unavailable"))?;
    let workflow = workflow
        .ok_or_else(|| command_failure(before.clone(), "termination store is unavailable"))?
        .clone();
    let price_request = request.request.into_domain(&before)?;
    let policy = request.policy.into_domain(&before)?;
    let history = request.history.into_domain(&before)?;
    let event = events
        .events()
        .iter()
        .find(|candidate| candidate.event_id() == price_request.termination_event_id())
        .cloned()
        .ok_or_else(|| command_failure(before.clone(), "termination event is unavailable"))?;
    validate_event_closure(entry, &event, &before)?;
    let market = entry.committed.market.view();
    if price_request.instrument_id() != event.instrument_id()
        || price_request.game_day() != event.game_day()
    {
        return Err(command_failure(
            before,
            "price request does not bind the committed termination event",
        ));
    }

    let before_store_hash = workflow.store_snapshot().state_hash().to_owned();
    let mut workflow_candidate = workflow.clone();
    let result = workflow_candidate.evaluate_price(&price_request, &policy, &history, &event);
    let result_output = T::build(
        TerminationCommandReceipt::Price {
            workflow: &workflow_candidate,
            result: &result,
        },
        &before,
    )?;
    match result.outcome() {
        TerminationPriceRecordOutcomeV1::Created | TerminationPriceRecordOutcomeV1::Deferred => {
            if price_request.created_tick() != market.ledger_tick()
                || price_request.record_state_generation() != market.ledger_tick()
            {
                return Err(command_failure(
                    before,
                    "new price evidence does not bind the committed runtime tick",
                ));
            }
            let shared = share_termination_workflow(workflow_candidate.store_snapshot().clone())
                .map_err(|failure| owner_share_failure(failure, &before))?;
            let mut committed = entry.committed.clone();
            committed.termination_store = Some(shared);
            Ok(TerminationCommandLockedOutcome::Commit {
                candidate: committed,
                before,
                status: "APPLIED",
                result: result_output,
            })
        }
        TerminationPriceRecordOutcomeV1::Existing => {
            if workflow_candidate.store_snapshot().state_hash() != before_store_hash {
                return Err(snapshot_failure(
                    before,
                    "termination price replay changed the candidate store",
                ));
            }
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REPLAYED",
                result: result_output,
            })
        }
        TerminationPriceRecordOutcomeV1::Conflict => Err(conflict_failure(
            before,
            "termination price candidate conflicts with committed evidence",
        )),
        TerminationPriceRecordOutcomeV1::Rejected => Ok(TerminationCommandLockedOutcome::Respond {
            observation: before,
            status: "REJECTED",
            result: result_output,
        }),
    }
}

fn read_state_result_model(
    entry: &HandleEntry,
    request: &ReadTerminationStateRequest,
    before: &Observation,
) -> Result<TerminationStateResult, LiveFailure> {
    let (events, workflow) = paired_termination_domains(entry, before)?;
    let company_day_state_hash = entry
        .committed
        .company_day
        .as_deref()
        .map(|shared| shared.domain.state_hash())
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("company day state hash failed: {error}"),
            )
        })?;
    let events_snapshot = if request.include_snapshots {
        events
            .map(encode_termination_event_snapshot_binary)
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination events encoding failed: {error}"),
                )
            })?
    } else {
        None
    };
    let store_snapshot = if request.include_snapshots {
        workflow
            .map(|value| encode_termination_store_snapshot_binary(value.store_snapshot()))
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination store encoding failed: {error}"),
                )
            })?
    } else {
        None
    };
    let store = workflow.map(NpcTerminationWorkflowV1::store_snapshot);
    let store_ledger_transactions = if request.include_snapshots {
        store
            .map(|snapshot| {
                snapshot
                    .cashflows()
                    .iter()
                    .map(|cashflow| {
                        encode_transaction_binary(cashflow.ledger_transaction())
                            .map(|snapshot| TerminationBinarySnapshot { snapshot })
                            .map_err(|error| {
                                snapshot_failure(
                                    before.clone(),
                                    format!(
                                        "termination ledger transaction encoding failed: {error}"
                                    ),
                                )
                            })
                    })
                    .collect::<Result<Vec<_>, _>>()
            })
            .transpose()?
    } else {
        None
    };

    let event = request.event_id.as_deref().and_then(|event_id| {
        events.and_then(|snapshot| {
            snapshot
                .events()
                .iter()
                .find(|event| event.event_id() == event_id)
                .map(termination_event_view)
        })
    });
    let price_record_snapshot = match request.price_record_id.as_deref() {
        Some(record_id) => store
            .and_then(|snapshot| {
                snapshot
                    .price_records()
                    .iter()
                    .find(|record| record.record_id() == record_id)
            })
            .map(encode_termination_price_record_binary)
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination price record encoding failed: {error}"),
                )
            })?,
        None => None,
    };
    let plan_snapshot = match request.plan_id.as_deref() {
        Some(plan_id) => store
            .and_then(|snapshot| {
                snapshot
                    .plans()
                    .iter()
                    .find(|plan| plan.plan_id() == plan_id)
            })
            .map(encode_termination_execution_plan_binary)
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination plan encoding failed: {error}"),
                )
            })?,
        None => None,
    };
    let quote_snapshot = match request.quote_id.as_deref() {
        Some(quote_id) => store
            .and_then(|snapshot| {
                snapshot
                    .quotes()
                    .iter()
                    .find(|quote| quote.quote_id() == quote_id)
            })
            .map(encode_termination_liquidity_quote_binary)
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination quote encoding failed: {error}"),
                )
            })?,
        None => None,
    };
    let settlement_entry = request
        .settlement_idempotency_key
        .as_deref()
        .and_then(|key| {
            store.and_then(|snapshot| {
                snapshot
                    .settlement_entries()
                    .iter()
                    .find(|entry_value| entry_value.command().idempotency_key() == key)
            })
        });
    let settlement = if request.settlement_idempotency_key.is_some() {
        let command_snapshot = settlement_entry
            .map(|entry_value| encode_termination_settlement_command_binary(entry_value.command()))
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination command encoding failed: {error}"),
                )
            })?;
        let result_snapshot = settlement_entry
            .map(|entry_value| encode_termination_settlement_result_binary(entry_value.result()))
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination result encoding failed: {error}"),
                )
            })?;
        Some(TerminationSettlementQueryView {
            found: settlement_entry.is_some(),
            command_snapshot,
            result_snapshot,
        })
    } else {
        None
    };

    let account_filter = request
        .account_id
        .as_deref()
        .or_else(|| settlement_entry.map(|entry_value| entry_value.command().account_id()));
    let plan_filter = request
        .plan_id
        .as_deref()
        .or_else(|| settlement_entry.map(|entry_value| entry_value.command().plan_id()));
    let query_arrays = if account_filter.is_some() || plan_filter.is_some() {
        let queues = store
            .map(|snapshot| {
                snapshot
                    .queues()
                    .iter()
                    .filter(|queue| {
                        account_filter.is_none_or(|account| queue.account_id() == account)
                            && plan_filter.is_none_or(|plan| queue.plan().plan_id() == plan)
                    })
                    .map(|queue| {
                        encode_termination_execution_queue_binary(queue)
                            .map(|snapshot| TerminationBinarySnapshot { snapshot })
                    })
                    .collect::<Result<Vec<_>, _>>()
            })
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination queue encoding failed: {error}"),
                )
            })?;
        let batches = store
            .map(|snapshot| {
                snapshot
                    .batches()
                    .iter()
                    .filter(|batch| {
                        account_filter.is_none_or(|account| batch.account_id() == account)
                            && plan_filter.is_none_or(|plan| batch.plan().plan_id() == plan)
                    })
                    .map(|batch| {
                        encode_termination_execution_batch_binary(batch)
                            .map(|snapshot| TerminationBinarySnapshot { snapshot })
                    })
                    .collect::<Result<Vec<_>, _>>()
            })
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination batch encoding failed: {error}"),
                )
            })?;
        let selected_cashflows = store
            .map(|snapshot| {
                snapshot
                    .cashflows()
                    .iter()
                    .filter(|cashflow| {
                        account_filter.is_none_or(|account| cashflow.account_id() == account)
                            && plan_filter.is_none_or(|plan| cashflow.plan_id() == plan)
                    })
                    .collect::<Vec<_>>()
            })
            .unwrap_or_default();
        let cashflows = selected_cashflows
            .iter()
            .copied()
            .map(|cashflow| {
                encode_termination_settlement_cashflow_binary(cashflow)
                    .map(|snapshot| TerminationBinarySnapshot { snapshot })
            })
            .collect::<Result<Vec<_>, _>>()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination cashflow encoding failed: {error}"),
                )
            })?;
        let ledger_transactions = selected_cashflows
            .iter()
            .copied()
            .map(|cashflow| {
                encode_transaction_binary(cashflow.ledger_transaction())
                    .map(|snapshot| TerminationBinarySnapshot { snapshot })
                    .map_err(|error| {
                        snapshot_failure(
                            before.clone(),
                            format!("termination ledger transaction encoding failed: {error}"),
                        )
                    })
            })
            .collect::<Result<Vec<_>, _>>()?;
        (
            store.map(|_| queues.unwrap_or_default()),
            store.map(|_| batches.unwrap_or_default()),
            store.map(|_| cashflows),
            store.map(|_| ledger_transactions),
        )
    } else {
        (None, None, None, None)
    };
    let counts = store.map_or(
        TerminationStoreCountsView {
            price_records: 0,
            plans: 0,
            settlement_entries: 0,
            queues: 0,
            batches: 0,
            cashflows: 0,
            quotes: 0,
        },
        |snapshot| TerminationStoreCountsView {
            price_records: u64::try_from(snapshot.price_records().len()).unwrap_or(u64::MAX),
            plans: u64::try_from(snapshot.plans().len()).unwrap_or(u64::MAX),
            settlement_entries: u64::try_from(snapshot.settlement_entries().len())
                .unwrap_or(u64::MAX),
            queues: u64::try_from(snapshot.queues().len()).unwrap_or(u64::MAX),
            batches: u64::try_from(snapshot.batches().len()).unwrap_or(u64::MAX),
            cashflows: u64::try_from(snapshot.cashflows().len()).unwrap_or(u64::MAX),
            quotes: u64::try_from(snapshot.quotes().len()).unwrap_or(u64::MAX),
        },
    );
    Ok(TerminationStateResult {
        schema_version: TERMINATION_SCHEMA_VERSION,
        termination_events: TerminationEventsStateView {
            status: if events.is_some() {
                "AVAILABLE".to_owned()
            } else {
                "EMPTY".to_owned()
            },
            state_hash: events.map(|snapshot| snapshot.state_hash().to_owned()),
            count: events
                .map(|snapshot| u64::try_from(snapshot.events().len()).unwrap_or(u64::MAX))
                .unwrap_or(0),
            snapshot: events_snapshot,
        },
        termination_store: TerminationStoreStateView {
            status: if workflow.is_some() {
                "AVAILABLE".to_owned()
            } else {
                "EMPTY".to_owned()
            },
            state_hash: store.map(|snapshot| snapshot.state_hash().to_owned()),
            counts,
            snapshot: store_snapshot,
            ledger_transactions: store_ledger_transactions,
        },
        company_day_state_hash,
        query: TerminationStateQueryView {
            event,
            price_record_snapshot,
            plan_snapshot,
            quote_snapshot,
            settlement,
            queues: query_arrays.0,
            batches: query_arrays.1,
            cashflows: query_arrays.2,
            ledger_transactions: query_arrays.3,
        },
    })
}

fn termination_event_view(event: &CompanyTerminationEventV1) -> TerminationEventView {
    TerminationEventView {
        event_id: event.event_id().to_owned(),
        idempotency_key: event.idempotency_key().to_owned(),
        company_id: event.company_id().to_owned(),
        instrument_id: event.instrument_id().to_owned(),
        kind: "STOCK_DELIST".to_owned(),
        game_day: event.game_day(),
        company_state_hash: event.company_state_hash().to_owned(),
        source_evidence_hash: event.source_evidence_hash().to_owned(),
        fee_policy_hash: event.fee_policy_hash().to_owned(),
        termination_fee_minor_units: event.termination_fee().minor_units(),
        event_hash: event.event_hash().to_owned(),
    }
}

fn issue_plan<T: TerminationCommandReceiptBuilder>(
    entry: &mut HandleEntry,
    request: IssuePlanRequest,
    before: Observation,
) -> Result<TerminationCommandLockedOutcome<T::Output>, LiveFailure> {
    let (events, workflow) = paired_termination_domains(entry, &before)?;
    let events = events
        .ok_or_else(|| command_failure(before.clone(), "termination events are unavailable"))?;
    let workflow = workflow
        .ok_or_else(|| command_failure(before.clone(), "termination store is unavailable"))?
        .clone();
    let plan_request = request.request.into_domain(&before)?;
    let market = entry.committed.market.view();
    let event = events
        .events()
        .iter()
        .find(|candidate| candidate.event_id() == plan_request.termination_event_id())
        .cloned()
        .ok_or_else(|| command_failure(before.clone(), "termination event is unavailable"))?;
    validate_event_closure(entry, &event, &before)?;

    let before_store_hash = workflow.store_snapshot().state_hash().to_owned();
    let mut workflow_candidate = workflow.clone();
    let result = workflow_candidate.issue_plan(&plan_request, &event);
    let result_output = T::build(
        TerminationCommandReceipt::Plan {
            workflow: &workflow_candidate,
            result: &result,
        },
        &before,
    )?;
    match result.outcome() {
        TerminationExecutionPlanOutcomeV1::Created => {
            if plan_request.issued_tick() != market.ledger_tick()
                || plan_request.state_generation() != market.ledger_tick()
            {
                return Err(command_failure(
                    before,
                    "new termination plan does not bind the committed runtime tick",
                ));
            }
            let shared = share_termination_workflow(workflow_candidate.store_snapshot().clone())
                .map_err(|failure| owner_share_failure(failure, &before))?;
            let mut committed = entry.committed.clone();
            committed.termination_store = Some(shared);
            Ok(TerminationCommandLockedOutcome::Commit {
                candidate: committed,
                before,
                status: "APPLIED",
                result: result_output,
            })
        }
        TerminationExecutionPlanOutcomeV1::Existing => {
            if workflow_candidate.store_snapshot().state_hash() != before_store_hash {
                return Err(snapshot_failure(
                    before,
                    "termination plan replay changed the candidate store",
                ));
            }
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REPLAYED",
                result: result_output,
            })
        }
        TerminationExecutionPlanOutcomeV1::Conflict => Err(conflict_failure(
            before,
            "termination plan identity conflicts with committed evidence",
        )),
        TerminationExecutionPlanOutcomeV1::Rejected => {
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REJECTED",
                result: result_output,
            })
        }
    }
}

fn register_quote<T: TerminationCommandReceiptBuilder>(
    entry: &mut HandleEntry,
    request: RegisterQuoteRequest,
    before: Observation,
) -> Result<TerminationCommandLockedOutcome<T::Output>, LiveFailure> {
    let quote = decode_termination_liquidity_quote_binary(&request.quote_snapshot)
        .map_err(|error| domain_input_failure(error, &before))?;
    let (events, workflow) = paired_termination_domains(entry, &before)?;
    let events = events
        .ok_or_else(|| command_failure(before.clone(), "termination events are unavailable"))?;
    let workflow = workflow
        .ok_or_else(|| command_failure(before.clone(), "termination store is unavailable"))?
        .clone();
    if let Some(existing) = workflow.liquidity_quote(quote.quote_id()) {
        if existing == &quote {
            let result_output = T::build(
                TerminationCommandReceipt::Quote {
                    workflow: &workflow,
                    quote: &quote,
                    outcome: TerminationQuoteRegistrationOutcomeV1::Existing,
                },
                &before,
            )?;
            return Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REPLAYED",
                result: result_output,
            });
        }
        return Err(conflict_failure(
            before,
            "termination quote identity conflicts with committed evidence",
        ));
    }
    if workflow.store_snapshot().quotes().iter().any(|existing| {
        existing.idempotency_key() == quote.idempotency_key()
            || (existing.plan_id() == quote.plan_id()
                && existing.plan_hash() == quote.plan_hash()
                && existing.account_id() == quote.account_id()
                && existing.settlement_game_day() == quote.settlement_game_day()
                && existing.state_generation() == quote.state_generation())
    }) {
        return Err(conflict_failure(
            before,
            "termination quote identity conflicts with committed evidence",
        ));
    }
    let event = events
        .events()
        .iter()
        .find(|candidate| candidate.event_id() == quote.termination_event_id())
        .cloned()
        .ok_or_else(|| command_failure(before.clone(), "termination event is unavailable"))?;
    validate_event_closure(entry, &event, &before)?;
    if quote.termination_event_hash() != event.event_hash()
        || quote.instrument_id() != event.instrument_id()
    {
        return Err(command_failure(
            before,
            "termination quote does not bind the committed event",
        ));
    }
    let runtime = &entry.committed.runtime;
    let market = entry.committed.market.view();
    if !runtime.account_ids().contains(quote.account_id())
        || !market.contains_instrument(quote.instrument_id())
    {
        return Err(command_failure(
            before,
            "termination quote account or instrument is absent from the committed runtime",
        ));
    }
    let clock = committed_market_clock(market, &before)?;
    if quote.market_evidence_hash() != clock.market_evidence_hash()
        || quote.state_generation() != market.ledger_tick()
        || quote.settlement_game_day() != market.day_id()
    {
        return Err(command_failure(
            before,
            "termination quote does not bind the committed market clock",
        ));
    }

    let before_store_hash = workflow.store_snapshot().state_hash().to_owned();
    let mut workflow_candidate = workflow.clone();
    let outcome = workflow_candidate
        .register_quote(quote.clone())
        .map_err(|error| domain_input_failure(error, &before))?;
    let result_output = T::build(
        TerminationCommandReceipt::Quote {
            workflow: &workflow_candidate,
            quote: &quote,
            outcome,
        },
        &before,
    )?;
    match outcome {
        TerminationQuoteRegistrationOutcomeV1::Created => {
            let shared = share_termination_workflow(workflow_candidate.store_snapshot().clone())
                .map_err(|failure| owner_share_failure(failure, &before))?;
            let mut committed = entry.committed.clone();
            committed.termination_store = Some(shared);
            Ok(TerminationCommandLockedOutcome::Commit {
                candidate: committed,
                before,
                status: "APPLIED",
                result: result_output,
            })
        }
        TerminationQuoteRegistrationOutcomeV1::Existing => {
            if workflow_candidate.store_snapshot().state_hash() != before_store_hash {
                return Err(snapshot_failure(
                    before,
                    "termination quote replay changed the candidate store",
                ));
            }
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REPLAYED",
                result: result_output,
            })
        }
        TerminationQuoteRegistrationOutcomeV1::Conflict => Err(conflict_failure(
            before,
            "termination quote identity conflicts with committed evidence",
        )),
    }
}

fn settle<T: TerminationCommandReceiptBuilder>(
    entry: &mut HandleEntry,
    request: SettleRequest,
    before: Observation,
) -> Result<TerminationCommandLockedOutcome<T::Output>, LiveFailure> {
    if entry.committed.runtime.termination_receipt_count() != 0 {
        return Err(command_failure(
            before,
            "legacy termination receipts exist; the workflow command cannot share one runtime",
        ));
    }
    let command = decode_termination_settlement_command_binary(&request.command_snapshot)
        .map_err(|error| domain_input_failure(error, &before))?;
    let (events, workflow) = paired_termination_domains(entry, &before)?;
    let events = events
        .ok_or_else(|| command_failure(before.clone(), "termination events are unavailable"))?;
    let workflow = workflow
        .ok_or_else(|| command_failure(before.clone(), "termination store is unavailable"))?
        .clone();
    if entry.committed.company_day.is_none() {
        return Err(command_failure(
            before,
            "company day domain is unavailable for termination settlement",
        ));
    }
    if let Some(stored_command) = workflow.settlement_command(command.idempotency_key()) {
        if stored_command != &command {
            return Err(conflict_failure(
                before,
                "termination settlement identity conflicts with committed evidence",
            ));
        }
        let stored_result = workflow
            .settlement_by_idempotency_key(command.idempotency_key())
            .ok_or_else(|| {
                snapshot_failure(
                    before.clone(),
                    "committed termination settlement result is missing",
                )
            })?;
        if stored_result.status() != TerminationSettlementStatusV1::Applied {
            return Err(recovery_failure(
                before,
                "committed termination settlement result is not applied",
            ));
        }
        let batch_id = stored_result.batch_id().ok_or_else(|| {
            snapshot_failure(
                before.clone(),
                "committed termination settlement batch is missing",
            )
        })?;
        let cashflow_id = stored_result.cashflow_id().ok_or_else(|| {
            snapshot_failure(
                before.clone(),
                "committed termination settlement cashflow is missing",
            )
        })?;
        let queue_id = stored_result.queue_id().ok_or_else(|| {
            snapshot_failure(
                before.clone(),
                "committed termination settlement queue is missing",
            )
        })?;
        let snapshot = workflow.store_snapshot();
        let batch = snapshot
            .batches()
            .iter()
            .find(|batch| batch.batch_id() == batch_id)
            .ok_or_else(|| {
                snapshot_failure(
                    before.clone(),
                    "committed termination settlement batch evidence is missing",
                )
            })?;
        let cashflow = snapshot
            .cashflows()
            .iter()
            .find(|cashflow| cashflow.cashflow_id() == cashflow_id)
            .ok_or_else(|| {
                snapshot_failure(
                    before.clone(),
                    "committed termination settlement cashflow evidence is missing",
                )
            })?;
        let queue = snapshot
            .queues()
            .iter()
            .find(|queue| queue.queue_id() == queue_id)
            .ok_or_else(|| {
                snapshot_failure(
                    before.clone(),
                    "committed termination settlement queue evidence is missing",
                )
            })?;
        let ledger_transaction = cashflow.ledger_transaction();
        let observed = entry.committed.runtime.ledger().find_committed_transaction(
            ledger_transaction.account_id(),
            ledger_transaction.transaction_id(),
        );
        if observed != Some(ledger_transaction) {
            return Err(recovery_failure(
                before,
                "committed termination settlement ledger transaction is missing or differs",
            ));
        }
        let replayed = TerminationSettlementResultV1::replayed(
            batch_id.to_owned(),
            cashflow_id.to_owned(),
            queue_id.to_owned(),
        );
        let company_day_state_hash = entry
            .committed
            .company_day
            .as_deref()
            .map(|shared| shared.domain.state_hash())
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("company day state hash failed during replay: {error}"),
                )
            })?;
        let result = T::build(
            TerminationCommandReceipt::Settlement {
                command: &command,
                result: &replayed,
                batch: Some(batch),
                cashflow: Some(cashflow),
                queue: Some(queue),
                ledger_transaction: Some(ledger_transaction),
                company_settlement: None,
                store_state_hash: snapshot.state_hash(),
                company_day_state_hash: company_day_state_hash.as_deref(),
            },
            &before,
        )?;
        return Ok(TerminationCommandLockedOutcome::Respond {
            observation: before,
            status: "REPLAYED",
            result,
        });
    }

    let event = workflow
        .execution_plan(command.plan_id())
        .and_then(|plan| {
            events
                .events()
                .iter()
                .find(|event| event.event_id() == plan.termination_event_id())
        })
        .cloned();
    if let Some(event) = event.as_ref() {
        validate_event_closure(entry, event, &before)?;
    }
    let input = build_settlement_input(entry, &command, &before)?;
    let before_store_hash = workflow.store_snapshot().state_hash().to_owned();
    let mut workflow_candidate = workflow.clone();
    let proposal = workflow_candidate.prepare_settlement(&command, event.as_ref(), &input);
    let proposal_result = proposal.result().clone();

    match proposal_result.status() {
        TerminationSettlementStatusV1::Applied => {
            let batch = proposal
                .batch()
                .cloned()
                .ok_or_else(|| snapshot_failure(before.clone(), "applied proposal lacks batch"))?;
            let cashflow = proposal.cashflow().cloned().ok_or_else(|| {
                snapshot_failure(before.clone(), "applied proposal lacks cashflow")
            })?;
            let queue = proposal
                .queue()
                .cloned()
                .ok_or_else(|| snapshot_failure(before.clone(), "applied proposal lacks queue"))?;
            let effects = proposal.host_effects().ok_or_else(|| {
                snapshot_failure(before.clone(), "applied proposal lacks host effects")
            })?;
            let effects_command = effects.command().clone();
            let company_settlement = effects.company_settlement().cloned();
            let ledger_transaction = effects.ledger_transaction().clone();
            let next_position_account = effects.next_position_account().clone();

            let mut runtime_candidate = entry.committed.runtime.clone();
            runtime_candidate
                .apply_termination_settlement_host_effects(
                    effects_command.account_id(),
                    effects_command.instrument_id(),
                    &ledger_transaction,
                    &next_position_account,
                    entry.committed.market.view(),
                )
                .map_err(|error| {
                    recovery_failure(
                        before.clone(),
                        format!(
                            "termination host effect application failed: {}",
                            error
                                .diagnostic()
                                .unwrap_or("runtime rejected the prepared host effects")
                        ),
                    )
                })?;

            let mut company_day_candidate = entry.committed.company_day.clone();
            if let Some(company_settlement) = company_settlement.as_ref() {
                company_day_candidate = Some(apply_company_settlement(
                    entry,
                    company_settlement,
                    &before,
                )?);
            }

            let committed_result = workflow_candidate
                .commit_prepared_settlement(proposal)
                .map_err(|error| {
                    recovery_failure(
                        before.clone(),
                        format!("termination store candidate commit failed: {error}"),
                    )
                })?;
            validate_runtime_workflow_closure(&runtime_candidate, &workflow_candidate)
                .map_err(|failure| attach_observation(failure, &before))?;
            let shared_workflow =
                share_termination_workflow(workflow_candidate.store_snapshot().clone())
                    .map_err(|failure| owner_share_failure(failure, &before))?;
            let company_day_state_hash = company_day_candidate
                .as_deref()
                .map(|shared| {
                    shared
                        .domain
                        .capture_snapshot()
                        .map(|snapshot| snapshot.state_hash().to_owned())
                })
                .transpose()
                .map_err(|error| {
                    recovery_failure(
                        before.clone(),
                        format!("company day capture failed after settlement: {error}"),
                    )
                })?;
            let result = T::build(
                TerminationCommandReceipt::Settlement {
                    command: &effects_command,
                    result: &committed_result,
                    batch: Some(&batch),
                    cashflow: Some(&cashflow),
                    queue: Some(&queue),
                    ledger_transaction: Some(&ledger_transaction),
                    company_settlement: company_settlement.as_ref(),
                    store_state_hash: shared_workflow.workflow.store_snapshot().state_hash(),
                    company_day_state_hash: company_day_state_hash.as_deref(),
                },
                &before,
            )?;

            let mut committed = entry.committed.clone();
            committed.runtime = runtime_candidate;
            committed.company_day = company_day_candidate;
            committed.termination_store = Some(shared_workflow);
            let next_state_hash = committed
                .state_hash()
                .map_err(|failure| attach_observation(failure, &before))?;
            if next_state_hash == before.state_hash {
                return Err(snapshot_failure(
                    before,
                    "termination settlement produced no committed state change",
                ));
            }
            Ok(TerminationCommandLockedOutcome::Commit {
                candidate: committed,
                before,
                status: "APPLIED",
                result,
            })
        }
        TerminationSettlementStatusV1::Replayed => {
            if workflow_candidate.store_snapshot().state_hash() != before_store_hash
                || proposal.host_effects().is_some()
            {
                return Err(snapshot_failure(
                    before,
                    "termination settlement replay changed candidate state",
                ));
            }
            let company_day_state_hash = entry
                .committed
                .company_day
                .as_deref()
                .map(|shared| shared.domain.state_hash())
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("company day state hash failed during replay: {error}"),
                    )
                })?;
            let result = T::build(
                TerminationCommandReceipt::Settlement {
                    command: &command,
                    result: &proposal_result,
                    batch: proposal.batch(),
                    cashflow: proposal.cashflow(),
                    queue: proposal.queue(),
                    ledger_transaction: None,
                    company_settlement: None,
                    store_state_hash: before_store_hash.as_str(),
                    company_day_state_hash: company_day_state_hash.as_deref(),
                },
                &before,
            )?;
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REPLAYED",
                result,
            })
        }
        TerminationSettlementStatusV1::Deferred => {
            if workflow_candidate.store_snapshot().state_hash() != before_store_hash {
                return Err(snapshot_failure(
                    before,
                    "deferred termination settlement changed candidate state",
                ));
            }
            let company_day_state_hash = entry
                .committed
                .company_day
                .as_deref()
                .map(|shared| shared.domain.state_hash())
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("company day state hash failed: {error}"),
                    )
                })?;
            let result = T::build(
                TerminationCommandReceipt::Settlement {
                    command: &command,
                    result: &proposal_result,
                    batch: None,
                    cashflow: None,
                    queue: None,
                    ledger_transaction: None,
                    company_settlement: None,
                    store_state_hash: before_store_hash.as_str(),
                    company_day_state_hash: company_day_state_hash.as_deref(),
                },
                &before,
            )?;
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "DEFERRED",
                result,
            })
        }
        TerminationSettlementStatusV1::Rejected => {
            let result = T::build(
                TerminationCommandReceipt::Settlement {
                    command: &command,
                    result: &proposal_result,
                    batch: None,
                    cashflow: None,
                    queue: None,
                    ledger_transaction: None,
                    company_settlement: None,
                    store_state_hash: before_store_hash.as_str(),
                    company_day_state_hash: None,
                },
                &before,
            )?;
            Ok(TerminationCommandLockedOutcome::Respond {
                observation: before,
                status: "REJECTED",
                result,
            })
        }
        TerminationSettlementStatusV1::Conflict => Err(conflict_failure(
            before,
            "termination settlement identity conflicts with committed evidence",
        )),
        TerminationSettlementStatusV1::RecoveryRequired => Err(recovery_failure(
            before,
            proposal_result
                .recovery_evidence()
                .unwrap_or("termination settlement requires recovery")
                .to_owned(),
        )),
    }
}

fn build_settlement_input(
    entry: &HandleEntry,
    command: &TerminationSettlementCommandV1,
    before: &Observation,
) -> Result<TerminationSettlementInputV1, LiveFailure> {
    let runtime = &entry.committed.runtime;
    let market = entry.committed.market.view();
    if !runtime.account_ids().contains(command.account_id()) {
        return Err(command_failure(
            before.clone(),
            "termination settlement account is absent from the committed runtime",
        ));
    }
    let company = entry
        .committed
        .company_day
        .as_deref()
        .and_then(|shared| {
            shared
                .domain
                .lifecycle()
                .find(command.company_id())
                .map(termination_company_state)
        })
        .transpose()?;
    let clock = committed_market_clock(market, before)?;
    let mark = market
        .quote(command.instrument_id())
        .map(|quote| {
            TerminationMarketMarkV1::new(
                command.instrument_id().to_owned(),
                quote.snapshot_hash().to_owned(),
                market.ledger_tick(),
            )
        })
        .transpose()
        .map_err(|error| domain_input_failure(error, before))?;
    let positions = build_position_account(runtime, command.account_id(), before)?;
    let cash_free = runtime
        .cash_balance(command.account_id())
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
    if cash_free.is_negative() {
        return Err(command_failure(
            before.clone(),
            "termination settlement cash account is negative",
        ));
    }
    let ledger_version = runtime
        .ledger_partition_version(command.account_id())
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
    let cash_account = TerminationCashAccountEvidenceV1::new(
        cash_free,
        ledger_version,
        ledger_version,
        TerminationCashEvidenceStatusV1::Match,
    )
    .map_err(|error| domain_input_failure(error, before))?;
    let active_orders = runtime
        .orders()
        .has_active_order(command.account_id(), command.instrument_id());
    let other_accounts_have_long_position = runtime
        .account_ids()
        .iter()
        .filter(|account| account.as_str() != command.account_id())
        .any(|account| {
            runtime.positions().lots(account).iter().any(|lot| {
                lot.instrument_id() == command.instrument_id() && lot.signed_quantity() > 0
            })
        });
    Ok(TerminationSettlementInputV1::new(
        runtime.generation_id(),
        company,
        Some(clock),
        mark,
        positions,
        cash_account,
        active_orders,
        other_accounts_have_long_position,
        None,
    ))
}

fn build_position_account(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    before: &Observation,
) -> Result<TerminationPositionAccountV1, LiveFailure> {
    let version = runtime.positions().committed_version(account_id);
    let payload_hash = runtime
        .positions()
        .committed_payload_hash(account_id)
        .map_err(|error| domain_input_failure(SettlementError::new(error.to_string()), before))?;
    let mut lots = Vec::with_capacity(runtime.positions().lots(account_id).len());
    for lot in runtime.positions().lots(account_id) {
        lots.push(
            TerminationPositionLotV1::new(
                lot.lot_id().to_owned(),
                lot.instrument_id().to_owned(),
                lot.signed_quantity(),
                lot.opened_tick(),
                lot.cost_per_unit(),
                lot.source_fill_id().to_owned(),
            )
            .map_err(|error| domain_input_failure(error, before))?,
        );
    }
    TerminationPositionAccountV1::new(account_id.to_owned(), version, payload_hash, lots)
        .map_err(|error| domain_input_failure(error, before))
}

fn committed_market_clock(
    market: sxb_application::LiveMarketViewV1<'_>,
    before: &Observation,
) -> Result<TerminationMarketClockV1, LiveFailure> {
    let mut mark_hashes = BTreeMap::new();
    for (instrument_id, quote) in market.quotes() {
        mark_hashes.insert(instrument_id.to_owned(), quote.snapshot_hash().to_owned());
    }
    let market_evidence_hash =
        termination_market_evidence_hash(market.ledger_tick(), market.day_id(), &mark_hashes)
            .map_err(|error| domain_input_failure(error, before))?;
    TerminationMarketClockV1::new(
        market.ledger_tick(),
        market.day_id(),
        market_evidence_hash,
        mark_hashes,
    )
    .map_err(|error| domain_input_failure(error, before))
}

fn termination_company_state(
    state: &CompanyLifecycleStateV1,
) -> Result<TerminationCompanyStateV1, LiveFailure> {
    let lifecycle = match state.instrument_lifecycle() {
        InstrumentLifecycle::Active => TerminationInstrumentLifecycleV1::Active,
        InstrumentLifecycle::Suspended => TerminationInstrumentLifecycleV1::Suspended,
        InstrumentLifecycle::DelistPending => TerminationInstrumentLifecycleV1::DelistPending,
        InstrumentLifecycle::Settled => TerminationInstrumentLifecycleV1::Settled,
    };
    TerminationCompanyStateV1::new(lifecycle, state.listed(), state.state_hash().to_owned())
        .map_err(|error| LiveFailure::diagnostic(DIAG_SNAPSHOT, error.to_string()))
}

fn apply_company_settlement(
    entry: &HandleEntry,
    settlement: &TerminationCompanySettlementV1,
    before: &Observation,
) -> Result<Arc<super::SharedCompanyDayDomain>, LiveFailure> {
    let shared = entry
        .committed
        .company_day
        .as_deref()
        .ok_or_else(|| recovery_failure(before.clone(), "company day domain is unavailable"))?;
    let mut domain = shared.domain.clone();
    let mut candidate = domain
        .lifecycle()
        .prepare_settled(
            settlement.company_id(),
            settlement.expected_company_state_hash(),
            settlement.cashflow_id(),
            settlement.cashflow_payload_hash(),
            settlement.settlement_game_day(),
        )
        .map_err(|error| {
            recovery_failure(
                before.clone(),
                format!("company settlement candidate failed: {error}"),
            )
        })?;
    domain
        .lifecycle_mut()
        .publish_prepared(&mut candidate)
        .map_err(|error| {
            recovery_failure(
                before.clone(),
                format!("company settlement publication failed: {error}"),
            )
        })?;
    let snapshot = domain.lifecycle().capture_snapshot().map_err(|error| {
        recovery_failure(
            before.clone(),
            format!("company settlement snapshot failed: {error}"),
        )
    })?;
    let state = snapshot
        .states()
        .iter()
        .find(|state| state.identity().company_id() == settlement.company_id())
        .ok_or_else(|| {
            recovery_failure(
                before.clone(),
                "company settlement removed the target company state",
            )
        })?;
    if state.instrument_lifecycle() != InstrumentLifecycle::Settled || state.listed() {
        return Err(recovery_failure(
            before.clone(),
            "company settlement did not publish the settled unlisted lifecycle",
        ));
    }
    share_company_day_domain(domain).map_err(|failure| {
        recovery_failure(
            before.clone(),
            format!("company day owner snapshot failed: {}", failure.code),
        )
    })
}

fn paired_termination_domains<'a>(
    entry: &'a HandleEntry,
    before: &Observation,
) -> Result<
    (
        Option<&'a TerminationEventSnapshotV1>,
        Option<&'a NpcTerminationWorkflowV1>,
    ),
    LiveFailure,
> {
    match (
        entry.committed.termination_events.as_deref(),
        entry.committed.termination_store.as_deref(),
    ) {
        (None, None) => Ok((None, None)),
        (Some(events), Some(store)) => Ok((Some(&events.snapshot), Some(&store.workflow))),
        _ => Err(snapshot_failure(
            before.clone(),
            "termination events and store side domains must be paired",
        )),
    }
}

pub(super) fn has_committed_state(entry: &HandleEntry) -> bool {
    if entry
        .committed
        .termination_events
        .as_deref()
        .is_some_and(|events| !events.snapshot.events().is_empty())
    {
        return true;
    }
    entry
        .committed
        .termination_store
        .as_deref()
        .is_some_and(|store| {
            let snapshot = store.workflow.store_snapshot();
            !snapshot.price_records().is_empty()
                || !snapshot.plans().is_empty()
                || !snapshot.settlement_entries().is_empty()
                || !snapshot.queues().is_empty()
                || !snapshot.batches().is_empty()
                || !snapshot.cashflows().is_empty()
                || !snapshot.quotes().is_empty()
        })
}

/// 核对终止 store 的现金流账本交易与 runtime 已提交账本/持仓证据双向闭合。
///
/// 恢复和结算发布前都调用该检查：store 中的每笔现金流交易必须逐字存在于 runtime 账本，
/// 已到达现金流后持仓版本的账户必须持有同版本同哈希持仓；runtime 中任何工作流格式的终止
/// 交易也必须在 store 中有对应现金流，防止“账本已写、store 缺失”的拼接快照被接受。
pub(super) fn validate_runtime_workflow_closure(
    runtime: &LiveCashStockRuntimeV1,
    workflow: &NpcTerminationWorkflowV1,
) -> Result<(), LiveFailure> {
    let store = workflow.store_snapshot();
    let ledger_snapshot = runtime.ledger().capture_snapshot().map_err(|error| {
        LiveFailure::diagnostic(
            DIAG_SNAPSHOT,
            format!("termination runtime ledger snapshot failed: {error}"),
        )
    })?;
    let mut store_transactions = BTreeMap::new();
    for cashflow in store.cashflows() {
        let transaction = cashflow.ledger_transaction();
        let account_id = transaction.account_id();
        let key = (
            account_id.to_owned(),
            transaction.transaction_id().to_owned(),
        );
        if store_transactions.insert(key, transaction).is_some() {
            return Err(LiveFailure::diagnostic(
                DIAG_SNAPSHOT,
                "termination store contains duplicate cashflow ledger identities",
            ));
        }
        let observed = runtime
            .ledger()
            .find_committed_transaction(account_id, transaction.transaction_id())
            .ok_or_else(|| {
                LiveFailure::diagnostic(
                    DIAG_SNAPSHOT,
                    format!(
                        "termination cashflow ledger transaction {} is absent from runtime ledger",
                        transaction.transaction_id()
                    ),
                )
            })?;
        if observed != transaction {
            return Err(LiveFailure::diagnostic(
                DIAG_SNAPSHOT,
                format!(
                    "termination cashflow ledger transaction {} differs from runtime ledger",
                    transaction.transaction_id()
                ),
            ));
        }
        let current_version = runtime.positions().committed_version(account_id);
        if current_version < cashflow.after_position_version() {
            return Err(LiveFailure::diagnostic(
                DIAG_SNAPSHOT,
                format!(
                    "termination cashflow position version {} is ahead of runtime version {current_version}",
                    cashflow.after_position_version()
                ),
            ));
        }
        if current_version == cashflow.after_position_version() {
            let current_hash = runtime
                .positions()
                .committed_payload_hash(account_id)
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        DIAG_SNAPSHOT,
                        format!("termination runtime position hash failed: {error}"),
                    )
                })?;
            if current_hash != cashflow.after_position_hash() {
                return Err(LiveFailure::diagnostic(
                    DIAG_SNAPSHOT,
                    format!(
                        "termination cashflow after-position hash differs for account {account_id}"
                    ),
                ));
            }
        }
    }
    for (account_id, transactions) in ledger_snapshot.transactions_by_account() {
        for transaction in transactions.iter().filter(|transaction| {
            LiveCashStockRuntimeV1::is_workflow_termination_ledger_transaction(transaction)
        }) {
            let key = (account_id.clone(), transaction.transaction_id().to_owned());
            if !store_transactions.contains_key(&key) {
                return Err(LiveFailure::diagnostic(
                    DIAG_SNAPSHOT,
                    format!(
                        "workflow termination ledger transaction {} is absent from termination store",
                        transaction.transaction_id()
                    ),
                ));
            }
        }
    }
    Ok(())
}

fn validate_event_closure(
    entry: &HandleEntry,
    event: &CompanyTerminationEventV1,
    before: &Observation,
) -> Result<(), LiveFailure> {
    if !entry
        .committed
        .market
        .view()
        .contains_instrument(event.instrument_id())
    {
        return Err(command_failure(
            before.clone(),
            "termination event instrument is absent from committed runtime quotes",
        ));
    }
    let company_day = entry
        .committed
        .company_day
        .as_deref()
        .ok_or_else(|| command_failure(before.clone(), "company day domain is unavailable"))?;
    let snapshot = company_day
        .domain
        .lifecycle()
        .capture_snapshot()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("company lifecycle snapshot failed: {error}"),
            )
        })?;
    if !company_state_hash_exists(&snapshot, event.company_id(), event.company_state_hash()) {
        return Err(command_failure(
            before.clone(),
            "termination event company-state reference is absent from company lifecycle closure",
        ));
    }
    Ok(())
}

fn company_state_hash_exists(
    snapshot: &CompanyLifecycleSnapshotV1,
    company_id: &str,
    state_hash: &str,
) -> bool {
    snapshot.states().iter().any(|state| {
        state.identity().company_id() == company_id && state.state_hash() == state_hash
    }) || snapshot.events().iter().any(|event| {
        event.company_id() == company_id
            && (event
                .before_state()
                .is_some_and(|state| state.state_hash() == state_hash)
                || event.after_state().state_hash() == state_hash)
    })
}

#[cfg(any())]
fn record_event_result_json(
    outcome: &str,
    event: &CompanyTerminationEventV1,
    events_state_hash: &str,
    store_state_hash: Option<&str>,
) -> Value {
    json!({
        "action": "RECORD_EVENT",
        "outcome": outcome,
        "event": event_json(event),
        "terminationEventsStateHash": events_state_hash,
        "terminationStoreStateHash": store_state_hash,
    })
}

#[cfg(any())]
fn event_json(event: &CompanyTerminationEventV1) -> Value {
    json!({
        "eventId": event.event_id(),
        "idempotencyKey": event.idempotency_key(),
        "companyId": event.company_id(),
        "instrumentId": event.instrument_id(),
        "kind": "STOCK_DELIST",
        "gameDay": event.game_day(),
        "companyStateHash": event.company_state_hash(),
        "sourceEvidenceHash": event.source_evidence_hash(),
        "feePolicyHash": event.fee_policy_hash(),
        "terminationFeeMinorUnits": event.termination_fee().minor_units(),
        "eventHash": event.event_hash(),
    })
}

#[cfg(any())]
fn price_result_json(
    workflow: &NpcTerminationWorkflowV1,
    result: &TerminationPriceRecordResultV1,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    let record = result.record();
    let record_json = record
        .map(encode_termination_price_record)
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination price record encoding failed: {error}"),
            )
        })?;
    Ok(json!({
        "action": "EVALUATE_PRICE",
        "outcome": price_outcome_name(result.outcome()),
        "reasonCode": result.reason_code().map(price_reason_name),
        "recordId": record.map(TerminationPriceRecordV1::record_id),
        "recordHash": record.map(TerminationPriceRecordV1::record_hash),
        "recordVersion": record.map(TerminationPriceRecordV1::record_version),
        "recordStatus": record.map(|value| price_status_name(value.status())),
        "exactCandidateKey": result.exact_candidate_key(),
        "priceRecordJson": record_json,
        "terminationStoreStateHash": workflow.store_snapshot().state_hash(),
    }))
}

#[cfg(any())]
fn plan_result_json(
    workflow: &NpcTerminationWorkflowV1,
    result: &TerminationExecutionPlanResultV1,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    let plan_json = result
        .plan()
        .map(encode_termination_execution_plan)
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination plan encoding failed: {error}"),
            )
        })?;
    let record_json = result
        .price_record()
        .map(encode_termination_price_record)
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination price record encoding failed: {error}"),
            )
        })?;
    Ok(json!({
        "action": "ISSUE_PLAN",
        "outcome": plan_outcome_name(result.outcome()),
        "planId": result.plan().map(TerminationExecutionPlanV1::plan_id),
        "planHash": result.plan().map(TerminationExecutionPlanV1::plan_hash),
        "planJson": plan_json,
        "priceRecordJson": record_json,
        "terminationStoreStateHash": workflow.store_snapshot().state_hash(),
    }))
}

#[cfg(any())]
fn quote_result_json(
    workflow: &NpcTerminationWorkflowV1,
    quote: &TerminationLiquidityQuoteV1,
    outcome: TerminationQuoteRegistrationOutcomeV1,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    let quote_snapshot = encode_termination_liquidity_quote_binary(quote).map_err(|error| {
        snapshot_failure(
            before.clone(),
            format!("termination quote encoding failed: {error}"),
        )
    })?;
    Ok(json!({
        "action": "REGISTER_QUOTE",
        "outcome": quote_outcome_name(outcome),
        "quoteId": quote.quote_id(),
        "quoteHash": quote.quote_hash(),
        "planId": quote.plan_id(),
        "quoteSnapshot": quote_snapshot,
        "terminationStoreStateHash": workflow.store_snapshot().state_hash(),
    }))
}

#[allow(clippy::too_many_arguments)]
/// 组装终止结算命令回执；`ledgerTransaction` 与 cashflow/ledgerTransactionId 同源，序列化失败整体失败。
#[cfg(any())]
fn settlement_result_json(
    command: &TerminationSettlementCommandV1,
    result: &TerminationSettlementResultV1,
    batch: Option<&TerminationExecutionBatchV1>,
    cashflow: Option<&TerminationSettlementCashflowV1>,
    queue: Option<&TerminationExecutionQueueV1>,
    ledger_transaction: Option<&LedgerTransaction>,
    company_settlement: Option<&TerminationCompanySettlementV1>,
    store_state_hash: &str,
    company_day_state_hash: Option<&str>,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    let command_snapshot =
        encode_termination_settlement_command_binary(command).map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination command encoding failed: {error}"),
            )
        })?;
    let result_json = encode_termination_settlement_result(result).map_err(|error| {
        snapshot_failure(
            before.clone(),
            format!("termination result encoding failed: {error}"),
        )
    })?;
    let batch_json = batch
        .map(encode_termination_execution_batch)
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination batch encoding failed: {error}"),
            )
        })?;
    let cashflow_json = cashflow
        .map(encode_termination_settlement_cashflow)
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination cashflow encoding failed: {error}"),
            )
        })?;
    let queue_json = queue
        .map(encode_termination_execution_queue)
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination queue encoding failed: {error}"),
            )
        })?;
    let ledger_transaction =
        ledger_transaction.or_else(|| cashflow.map(|value| value.ledger_transaction()));
    let ledger_transaction_json = ledger_transaction
        .map(|value| ledger_transaction_wire_json(value, before))
        .transpose()?
        .unwrap_or(Value::Null);
    let company_settlement_json = company_settlement.map(|settlement| {
        json!({
            "companyId": settlement.company_id(),
            "expectedCompanyStateHash": settlement.expected_company_state_hash(),
            "cashflowId": settlement.cashflow_id(),
            "cashflowPayloadHash": settlement.cashflow_payload_hash(),
            "settlementGameDay": settlement.settlement_game_day(),
        })
    });
    Ok(json!({
        "action": "SETTLE",
        "status": settlement_status_name(result.status()),
        "reasonCode": result.reason_code().map(settlement_reason_name),
        "recoveryEvidence": result.recovery_evidence(),
        "commandIdempotencyKey": command.idempotency_key(),
        "settlementCommandSnapshot": command_snapshot,
        "settlementResultJson": result_json,
        "batchId": batch.map(TerminationExecutionBatchV1::batch_id),
        "cashflowId": cashflow.map(TerminationSettlementCashflowV1::cashflow_id),
        "queueId": queue.map(TerminationExecutionQueueV1::queue_id),
        "ledgerTransactionId": ledger_transaction.map(LedgerTransaction::transaction_id),
        "ledgerTransaction": ledger_transaction_json,
        "batchJson": batch_json,
        "cashflowJson": cashflow_json,
        "queueJson": queue_json,
        "companySettlement": company_settlement_json,
        "companyDayStateHash": company_day_state_hash,
        "terminationStoreStateHash": store_state_hash,
    }))
}

fn termination_command_receipt_model(
    receipt: TerminationCommandReceipt<'_>,
    before: &Observation,
) -> Result<TerminationCommandResult, LiveFailure> {
    let (action, mut output) = match receipt {
        TerminationCommandReceipt::RecordEvent {
            outcome,
            event,
            events_state_hash,
            store_state_hash,
        } => {
            let mut output = termination_command_result_skeleton("RECORD_EVENT");
            output.outcome = Some(outcome.to_owned());
            output.event = Some(termination_event_view(event));
            output.termination_events_state_hash = Some(events_state_hash.to_owned());
            output.termination_store_state_hash = store_state_hash.map(str::to_owned);
            ("RECORD_EVENT", output)
        }
        TerminationCommandReceipt::Price { workflow, result } => {
            let mut output = termination_command_result_skeleton("EVALUATE_PRICE");
            output.outcome = Some(price_outcome_name(result.outcome()).to_owned());
            output.reason_code = result
                .reason_code()
                .map(price_reason_name)
                .map(str::to_owned);
            output.record_id = result.record().map(|record| record.record_id().to_owned());
            output.record_hash = result
                .record()
                .map(|record| record.record_hash().to_owned());
            output.record_version = result
                .record()
                .map(|record| i64::from(record.record_version()));
            output.record_status = result
                .record()
                .map(|record| price_status_name(record.status()).to_owned());
            output.exact_candidate_key = result.exact_candidate_key().map(str::to_owned);
            output.price_record_snapshot = result
                .record()
                .map(encode_termination_price_record_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination price record encoding failed: {error}"),
                    )
                })?;
            output.termination_store_state_hash =
                Some(workflow.store_snapshot().state_hash().to_owned());
            ("EVALUATE_PRICE", output)
        }
        TerminationCommandReceipt::Plan { workflow, result } => {
            let mut output = termination_command_result_skeleton("ISSUE_PLAN");
            output.outcome = Some(plan_outcome_name(result.outcome()).to_owned());
            output.plan_id = result.plan().map(|plan| plan.plan_id().to_owned());
            output.plan_hash = result.plan().map(|plan| plan.plan_hash().to_owned());
            output.plan_snapshot = result
                .plan()
                .map(encode_termination_execution_plan_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination plan encoding failed: {error}"),
                    )
                })?;
            output.price_record_snapshot = result
                .price_record()
                .map(encode_termination_price_record_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination price record encoding failed: {error}"),
                    )
                })?;
            output.termination_store_state_hash =
                Some(workflow.store_snapshot().state_hash().to_owned());
            ("ISSUE_PLAN", output)
        }
        TerminationCommandReceipt::Quote {
            workflow,
            quote,
            outcome,
        } => {
            let mut output = termination_command_result_skeleton("REGISTER_QUOTE");
            output.outcome = Some(quote_outcome_name(outcome).to_owned());
            output.quote_id = Some(quote.quote_id().to_owned());
            output.quote_hash = Some(quote.quote_hash().to_owned());
            output.plan_id = Some(quote.plan_id().to_owned());
            output.quote_snapshot = Some(
                encode_termination_liquidity_quote_binary(quote).map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination quote encoding failed: {error}"),
                    )
                })?,
            );
            output.termination_store_state_hash =
                Some(workflow.store_snapshot().state_hash().to_owned());
            ("REGISTER_QUOTE", output)
        }
        TerminationCommandReceipt::Settlement {
            command,
            result,
            batch,
            cashflow,
            queue,
            ledger_transaction,
            company_settlement,
            store_state_hash,
            company_day_state_hash,
        } => {
            let mut output = termination_command_result_skeleton("SETTLE");
            output.status = Some(settlement_status_name(result.status()).to_owned());
            output.reason_code = result
                .reason_code()
                .map(settlement_reason_name)
                .map(str::to_owned);
            output.recovery_evidence = result.recovery_evidence().map(str::to_owned);
            output.command_idempotency_key = Some(command.idempotency_key().to_owned());
            output.settlement_command_snapshot = Some(
                encode_termination_settlement_command_binary(command).map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination command encoding failed: {error}"),
                    )
                })?,
            );
            output.settlement_result_snapshot = Some(
                encode_termination_settlement_result_binary(result).map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination result encoding failed: {error}"),
                    )
                })?,
            );
            output.batch_id = batch.map(|value| value.batch_id().to_owned());
            output.cashflow_id = cashflow.map(|value| value.cashflow_id().to_owned());
            output.queue_id = queue.map(|value| value.queue_id().to_owned());
            let ledger_transaction = ledger_transaction
                .or_else(|| cashflow.map(TerminationSettlementCashflowV1::ledger_transaction));
            output.ledger_transaction_id =
                ledger_transaction.map(|value| value.transaction_id().to_owned());
            output.ledger_transaction_snapshot = ledger_transaction
                .map(encode_transaction_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination ledger transaction encoding failed: {error}"),
                    )
                })?;
            output.batch_snapshot = batch
                .map(encode_termination_execution_batch_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination batch encoding failed: {error}"),
                    )
                })?;
            output.cashflow_snapshot = cashflow
                .map(encode_termination_settlement_cashflow_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination cashflow encoding failed: {error}"),
                    )
                })?;
            output.queue_snapshot = queue
                .map(encode_termination_execution_queue_binary)
                .transpose()
                .map_err(|error| {
                    snapshot_failure(
                        before.clone(),
                        format!("termination queue encoding failed: {error}"),
                    )
                })?;
            output.company_settlement =
                company_settlement.map(|settlement| TerminationCompanySettlementView {
                    company_id: settlement.company_id().to_owned(),
                    expected_company_state_hash: settlement
                        .expected_company_state_hash()
                        .to_owned(),
                    cashflow_id: settlement.cashflow_id().to_owned(),
                    cashflow_payload_hash: settlement.cashflow_payload_hash().to_owned(),
                    settlement_game_day: settlement.settlement_game_day(),
                });
            output.termination_store_state_hash = Some(store_state_hash.to_owned());
            output.company_day_state_hash = company_day_state_hash.map(str::to_owned);
            ("SETTLE", output)
        }
    };
    output.action = action.to_owned();
    Ok(output)
}

fn termination_command_result_skeleton(action: &str) -> TerminationCommandResult {
    TerminationCommandResult {
        action: action.to_owned(),
        outcome: None,
        status: None,
        reason_code: None,
        recovery_evidence: None,
        event: None,
        record_id: None,
        record_hash: None,
        record_version: None,
        record_status: None,
        exact_candidate_key: None,
        price_record_snapshot: None,
        plan_id: None,
        plan_hash: None,
        plan_snapshot: None,
        quote_id: None,
        quote_hash: None,
        quote_snapshot: None,
        command_idempotency_key: None,
        settlement_command_snapshot: None,
        settlement_result_snapshot: None,
        batch_id: None,
        cashflow_id: None,
        queue_id: None,
        ledger_transaction_id: None,
        ledger_transaction_snapshot: None,
        batch_snapshot: None,
        cashflow_snapshot: None,
        queue_snapshot: None,
        company_settlement: None,
        termination_events_state_hash: None,
        termination_store_state_hash: None,
        company_day_state_hash: None,
    }
}

/// 读取终止域状态与查询投影；store 快照和 execution 查询分别携带同序等长的 `ledgerTransactions`。
#[cfg(any())]
fn read_state_result(
    entry: &HandleEntry,
    request: &ReadTerminationStateRequest,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    let (events, workflow) = paired_termination_domains(entry, before)?;
    let company_day_state_hash = entry
        .committed
        .company_day
        .as_deref()
        .map(|shared| shared.domain.state_hash())
        .transpose()
        .map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("company day state hash failed: {error}"),
            )
        })?;
    let events_status = if events.is_some() {
        "AVAILABLE"
    } else {
        "EMPTY"
    };
    let store_status = if workflow.is_some() {
        "AVAILABLE"
    } else {
        "EMPTY"
    };
    let events_snapshot_json = if request.include_snapshots {
        events
            .map(encode_termination_event_snapshot)
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination events encoding failed: {error}"),
                )
            })?
    } else {
        None
    };
    let store_snapshot_json = if request.include_snapshots {
        workflow
            .map(|value| encode_termination_store_snapshot(value.store_snapshot()))
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination store encoding failed: {error}"),
                )
            })?
    } else {
        None
    };
    let store = workflow.map(NpcTerminationWorkflowV1::store_snapshot);
    let store_ledger_transactions = if request.include_snapshots {
        store
            .map(|snapshot| {
                snapshot
                    .cashflows()
                    .iter()
                    .map(|cashflow| {
                        ledger_transaction_wire_json(cashflow.ledger_transaction(), before)
                    })
                    .collect::<Result<Vec<_>, _>>()
            })
            .transpose()?
    } else {
        None
    };
    let mut query = serde_json::Map::new();
    if let Some(event_id) = request.event_id.as_deref() {
        query.insert(
            "event".to_owned(),
            events
                .and_then(|snapshot| {
                    snapshot
                        .events()
                        .iter()
                        .find(|event| event.event_id() == event_id)
                })
                .map(event_json)
                .unwrap_or(Value::Null),
        );
    }
    if let Some(record_id) = request.price_record_id.as_deref() {
        query.insert(
            "priceRecordJson".to_owned(),
            optional_encoded(
                store.and_then(|snapshot| {
                    snapshot
                        .price_records()
                        .iter()
                        .find(|record| record.record_id() == record_id)
                }),
                encode_termination_price_record,
                before,
            )?,
        );
    }
    if let Some(plan_id) = request.plan_id.as_deref() {
        query.insert(
            "planJson".to_owned(),
            optional_encoded(
                store.and_then(|snapshot| {
                    snapshot
                        .plans()
                        .iter()
                        .find(|plan| plan.plan_id() == plan_id)
                }),
                encode_termination_execution_plan,
                before,
            )?,
        );
    }
    if let Some(quote_id) = request.quote_id.as_deref() {
        query.insert(
            "quoteJson".to_owned(),
            optional_binary(
                store.and_then(|snapshot| {
                    snapshot
                        .quotes()
                        .iter()
                        .find(|quote| quote.quote_id() == quote_id)
                }),
                encode_termination_liquidity_quote_binary,
                before,
            )?,
        );
    }
    let settlement_entry = request
        .settlement_idempotency_key
        .as_deref()
        .and_then(|key| {
            store.and_then(|snapshot| {
                snapshot
                    .settlement_entries()
                    .iter()
                    .find(|entry_value| entry_value.command().idempotency_key() == key)
            })
        });
    if request.settlement_idempotency_key.is_some() {
        let (command_snapshot, result_json) = if let Some(entry_value) = settlement_entry {
            (
                Some(
                    encode_termination_settlement_command_binary(entry_value.command()).map_err(
                        |error| {
                            snapshot_failure(
                                before.clone(),
                                format!("termination command encoding failed: {error}"),
                            )
                        },
                    )?,
                ),
                Some(
                    encode_termination_settlement_result(entry_value.result()).map_err(
                        |error| {
                            snapshot_failure(
                                before.clone(),
                                format!("termination result encoding failed: {error}"),
                            )
                        },
                    )?,
                ),
            )
        } else {
            (None, None)
        };
        query.insert(
            "settlement".to_owned(),
            json!({
                "found": settlement_entry.is_some(),
                "commandSnapshot": command_snapshot,
                "resultJson": result_json,
            }),
        );
    }

    let account_filter = request
        .account_id
        .as_deref()
        .or_else(|| settlement_entry.map(|entry_value| entry_value.command().account_id()));
    let plan_filter = request
        .plan_id
        .as_deref()
        .or_else(|| settlement_entry.map(|entry_value| entry_value.command().plan_id()));
    if account_filter.is_some() || plan_filter.is_some() {
        let queues = store
            .map(|snapshot| {
                snapshot
                    .queues()
                    .iter()
                    .filter(|queue| {
                        account_filter.is_none_or(|account| queue.account_id() == account)
                            && plan_filter.is_none_or(|plan| queue.plan().plan_id() == plan)
                    })
                    .map(encode_termination_execution_queue)
                    .collect::<Result<Vec<_>, _>>()
            })
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination queue encoding failed: {error}"),
                )
            })?
            .unwrap_or_default();
        let batches = store
            .map(|snapshot| {
                snapshot
                    .batches()
                    .iter()
                    .filter(|batch| {
                        account_filter.is_none_or(|account| batch.account_id() == account)
                            && plan_filter.is_none_or(|plan| batch.plan().plan_id() == plan)
                    })
                    .map(encode_termination_execution_batch)
                    .collect::<Result<Vec<_>, _>>()
            })
            .transpose()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination batch encoding failed: {error}"),
                )
            })?
            .unwrap_or_default();
        let selected_cashflows = store
            .map(|snapshot| {
                snapshot
                    .cashflows()
                    .iter()
                    .filter(|cashflow| {
                        account_filter.is_none_or(|account| cashflow.account_id() == account)
                            && plan_filter.is_none_or(|plan| cashflow.plan_id() == plan)
                    })
                    .collect::<Vec<_>>()
            })
            .unwrap_or_default();
        let cashflows = selected_cashflows
            .iter()
            .copied()
            .map(encode_termination_settlement_cashflow)
            .collect::<Result<Vec<_>, _>>()
            .map_err(|error| {
                snapshot_failure(
                    before.clone(),
                    format!("termination cashflow encoding failed: {error}"),
                )
            })?;
        let ledger_transactions = selected_cashflows
            .iter()
            .copied()
            .map(|cashflow| ledger_transaction_wire_json(cashflow.ledger_transaction(), before))
            .collect::<Result<Vec<_>, _>>()?;
        query.insert("queueJson".to_owned(), json!(queues));
        query.insert("batchJson".to_owned(), json!(batches));
        query.insert("cashflowJson".to_owned(), json!(cashflows));
        query.insert("ledgerTransactions".to_owned(), json!(ledger_transactions));
    }

    let counts = store.map_or_else(
        || {
            json!({
                "priceRecords": 0,
                "plans": 0,
                "settlementEntries": 0,
                "queues": 0,
                "batches": 0,
                "cashflows": 0,
                "quotes": 0,
            })
        },
        |snapshot| {
            json!({
                "priceRecords": snapshot.price_records().len(),
                "plans": snapshot.plans().len(),
                "settlementEntries": snapshot.settlement_entries().len(),
                "queues": snapshot.queues().len(),
                "batches": snapshot.batches().len(),
                "cashflows": snapshot.cashflows().len(),
                "quotes": snapshot.quotes().len(),
            })
        },
    );
    Ok(json!({
        "schemaVersion": TERMINATION_SCHEMA_VERSION,
        "terminationEvents": {
            "status": events_status,
            "stateHash": events.map(TerminationEventSnapshotV1::state_hash),
            "count": events.map_or(0, |snapshot| snapshot.events().len()),
            "snapshotJson": events_snapshot_json,
        },
        "terminationStore": {
            "status": store_status,
            "stateHash": store.map(|snapshot| snapshot.state_hash()),
            "counts": counts,
            "snapshotJson": store_snapshot_json,
            "ledgerTransactions": store_ledger_transactions,
        },
        "companyDayStateHash": company_day_state_hash,
        "query": Value::Object(query),
    }))
}

/// 将权威账本交易投影为 typed ABI 对象；不重算业务规则或哈希，失败时返回带 observation 的错误。
#[cfg(any())]
fn ledger_transaction_wire_json(
    transaction: &LedgerTransaction,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    crate::live_runtime_ledger_wire::to_json_value(transaction).map_err(|error| {
        snapshot_failure(
            before.clone(),
            format!("ledger transaction wire encoding failed: {error}"),
        )
    })
}

#[cfg(any())]
fn optional_encoded<T>(
    value: Option<&T>,
    encoder: fn(&T) -> Result<String, SettlementError>,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    match value {
        Some(value) => encoder(value).map(Value::String).map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination query encoding failed: {error}"),
            )
        }),
        None => Ok(Value::Null),
    }
}

#[cfg(any())]
fn optional_binary<T>(
    value: Option<&T>,
    encoder: fn(&T) -> Result<Vec<u8>, SettlementError>,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    match value {
        Some(value) => encoder(value).map(|bytes| json!(bytes)).map_err(|error| {
            snapshot_failure(
                before.clone(),
                format!("termination query encoding failed: {error}"),
            )
        }),
        None => Ok(Value::Null),
    }
}

impl TerminationPriceRequestDto {
    fn into_domain(self, before: &Observation) -> Result<TerminationPriceRequestV1, LiveFailure> {
        TerminationPriceRequestV1::new(
            self.termination_event_id,
            self.instrument_id,
            self.game_day,
            self.collection_end_game_day,
            self.record_state_generation,
            self.created_tick,
        )
        .map_err(|error| domain_input_failure(error, before))
    }
}

impl TerminationPricePolicyDto {
    fn into_domain(
        self,
        before: &Observation,
    ) -> Result<TerminationReferencePricePolicyV1, LiveFailure> {
        if self.termination_kind != "STOCK_DELIST" || self.value_kind != "OFFICIAL_CLOSE" {
            return Err(command_failure(
                before.clone(),
                "termination pricing policy kind is unsupported",
            ));
        }
        let median_rule = match self.median_rule.as_str() {
            "LOWER_CENTER" => TerminationMedianRuleV1::LowerCenter,
            "AVERAGE_CENTER" => TerminationMedianRuleV1::AverageCenter,
            _ => {
                return Err(command_failure(
                    before.clone(),
                    "termination median rule is unsupported",
                ));
            }
        };
        let fallback = match self.fallback.as_str() {
            "DEFER" => TerminationPriceFallbackV1::Defer,
            "FORBID" => TerminationPriceFallbackV1::Forbid,
            _ => {
                return Err(command_failure(
                    before.clone(),
                    "termination price fallback is unsupported",
                ));
            }
        };
        let price_quantum = Price::from_raw(self.price_quantum_raw).map_err(|error| {
            command_failure(
                before.clone(),
                format!("termination price quantum is invalid: {error}"),
            )
        })?;
        TerminationReferencePricePolicyV1::new(
            self.policy_id,
            self.policy_version,
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            self.target_window_days,
            self.minimum_certified_days,
            self.max_latest_snapshot_age_days,
            self.max_deferred_collection_days,
            median_rule,
            price_quantum,
            fallback,
            self.algorithm_version,
        )
        .map_err(|error| domain_input_failure(error, before))
    }
}

impl TerminationClosingPriceHistoryDto {
    fn into_domain(
        self,
        before: &Observation,
    ) -> Result<TerminationClosingPriceHistoryV1, LiveFailure> {
        let status = match self.status.as_str() {
            "COMPLETE" => TerminationClosingPriceHistoryStatusV1::Complete,
            "PARTIAL" => TerminationClosingPriceHistoryStatusV1::Partial,
            "GAPPED" => TerminationClosingPriceHistoryStatusV1::Gapped,
            "STALE" => TerminationClosingPriceHistoryStatusV1::Stale,
            _ => {
                return Err(command_failure(
                    before.clone(),
                    "termination closing history status is unsupported",
                ));
            }
        };
        let instrument_id = self.instrument_id;
        let mut samples = Vec::with_capacity(self.samples.len());
        for sample in self.samples {
            let official_close = Price::from_raw(sample.official_close_raw).map_err(|error| {
                command_failure(
                    before.clone(),
                    format!("termination closing price is invalid: {error}"),
                )
            })?;
            samples.push(
                TerminationClosingPriceSnapshotV1::new(
                    sample.snapshot_id,
                    instrument_id.clone(),
                    sample.game_day,
                    official_close,
                    sample.committed_tick,
                    sample.state_version,
                    sample.source_hash,
                    sample.certified,
                )
                .map_err(|error| domain_input_failure(error, before))?,
            );
        }
        TerminationClosingPriceHistoryV1::new(instrument_id, self.through_game_day, status, samples)
            .map_err(|error| domain_input_failure(error, before))
    }
}

impl TerminationExecutionPlanRequestDto {
    fn into_domain(
        self,
        before: &Observation,
    ) -> Result<TerminationExecutionPlanRequestV1, LiveFailure> {
        let fee_policy = self.fee_policy.into_domain(before)?;
        TerminationExecutionPlanRequestV1::new(
            self.termination_event_id,
            self.price_record_id,
            self.plan_policy_version,
            fee_policy,
            self.budget_policy_id,
            self.budget_policy_version,
            self.budget_policy_hash,
            self.issued_tick,
            self.state_generation,
        )
        .map_err(|error| domain_input_failure(error, before))
    }
}

impl TerminationFeePolicyDto {
    fn into_domain(self, before: &Observation) -> Result<TerminationFeePolicyV1, LiveFailure> {
        let rate = RatePpm::from_unit_interval(self.settlement_fee_rate_ppm).map_err(|error| {
            command_failure(
                before.clone(),
                format!("termination fee rate is invalid: {error}"),
            )
        })?;
        let haircut = RateBps::from_minor_units(self.explicit_termination_haircut_minor_units)
            .map_err(|error| {
                command_failure(
                    before.clone(),
                    format!("termination haircut is invalid: {error}"),
                )
            })?;
        TerminationFeePolicyV1::new(
            self.fee_policy_id,
            self.fee_policy_version,
            rate,
            Money::from_minor_units(self.fixed_fee_minor_units),
            haircut,
        )
        .map_err(|error| domain_input_failure(error, before))
    }
}

fn price_outcome_name(value: TerminationPriceRecordOutcomeV1) -> &'static str {
    match value {
        TerminationPriceRecordOutcomeV1::Created => "CREATED",
        TerminationPriceRecordOutcomeV1::Existing => "EXISTING",
        TerminationPriceRecordOutcomeV1::Deferred => "DEFERRED",
        TerminationPriceRecordOutcomeV1::Conflict => "CONFLICT",
        TerminationPriceRecordOutcomeV1::Rejected => "REJECTED",
    }
}

fn price_reason_name(value: TerminationPriceReasonCodeV1) -> &'static str {
    match value {
        TerminationPriceReasonCodeV1::Certified => "CERTIFIED",
        TerminationPriceReasonCodeV1::InvalidRequest => "INVALID_REQUEST",
        TerminationPriceReasonCodeV1::HistoryUnavailable => "HISTORY_UNAVAILABLE",
        TerminationPriceReasonCodeV1::HistoryPartial => "HISTORY_PARTIAL",
        TerminationPriceReasonCodeV1::HistoryGapped => "HISTORY_GAPPED",
        TerminationPriceReasonCodeV1::HistoryStale => "HISTORY_STALE",
        TerminationPriceReasonCodeV1::SampleInsufficient => "SAMPLE_INSUFFICIENT",
        TerminationPriceReasonCodeV1::SampleStale => "SAMPLE_STALE",
        TerminationPriceReasonCodeV1::Conflict => "CONFLICT",
        TerminationPriceReasonCodeV1::HashMismatch => "HASH_MISMATCH",
    }
}

fn price_status_name(value: TerminationPriceStatusV1) -> &'static str {
    match value {
        TerminationPriceStatusV1::Certified => "CERTIFIED",
        TerminationPriceStatusV1::Deferred => "DEFERRED",
    }
}

fn plan_outcome_name(value: TerminationExecutionPlanOutcomeV1) -> &'static str {
    match value {
        TerminationExecutionPlanOutcomeV1::Created => "CREATED",
        TerminationExecutionPlanOutcomeV1::Existing => "EXISTING",
        TerminationExecutionPlanOutcomeV1::Conflict => "CONFLICT",
        TerminationExecutionPlanOutcomeV1::Rejected => "REJECTED",
    }
}

fn quote_outcome_name(value: TerminationQuoteRegistrationOutcomeV1) -> &'static str {
    match value {
        TerminationQuoteRegistrationOutcomeV1::Created => "CREATED",
        TerminationQuoteRegistrationOutcomeV1::Existing => "EXISTING",
        TerminationQuoteRegistrationOutcomeV1::Conflict => "CONFLICT",
    }
}

fn settlement_status_name(value: TerminationSettlementStatusV1) -> &'static str {
    match value {
        TerminationSettlementStatusV1::Applied => "APPLIED",
        TerminationSettlementStatusV1::Replayed => "REPLAYED",
        TerminationSettlementStatusV1::Deferred => "DEFERRED",
        TerminationSettlementStatusV1::Rejected => "REJECTED",
        TerminationSettlementStatusV1::Conflict => "CONFLICT",
        TerminationSettlementStatusV1::RecoveryRequired => "RECOVERY_REQUIRED",
    }
}

fn settlement_reason_name(value: TerminationSettlementReasonCodeV1) -> &'static str {
    match value {
        TerminationSettlementReasonCodeV1::InvalidCommand => "INVALID_COMMAND",
        TerminationSettlementReasonCodeV1::StaleGeneration => "STALE_GENERATION",
        TerminationSettlementReasonCodeV1::CompanyUnavailable => "COMPANY_UNAVAILABLE",
        TerminationSettlementReasonCodeV1::IllegalLifecycle => "ILLEGAL_LIFECYCLE",
        TerminationSettlementReasonCodeV1::CompanyStateMismatch => "COMPANY_STATE_MISMATCH",
        TerminationSettlementReasonCodeV1::TerminationEventUnavailable => {
            "TERMINATION_EVENT_UNAVAILABLE"
        }
        TerminationSettlementReasonCodeV1::TerminationEventMismatch => "TERMINATION_EVENT_MISMATCH",
        TerminationSettlementReasonCodeV1::PlanUnavailable => "PLAN_UNAVAILABLE",
        TerminationSettlementReasonCodeV1::PlanNotIssued => "PLAN_NOT_ISSUED",
        TerminationSettlementReasonCodeV1::PriceRecordMismatch => "PRICE_RECORD_MISMATCH",
        TerminationSettlementReasonCodeV1::StaleMarketClock => "STALE_MARKET_CLOCK",
        TerminationSettlementReasonCodeV1::TerminationQuoteMismatch => "TERMINATION_QUOTE_MISMATCH",
        TerminationSettlementReasonCodeV1::StaleTerminationQuote => "STALE_TERMINATION_QUOTE",
        TerminationSettlementReasonCodeV1::SettlementDayMismatch => "SETTLEMENT_DAY_MISMATCH",
        TerminationSettlementReasonCodeV1::ActiveOrders => "ACTIVE_ORDERS",
        TerminationSettlementReasonCodeV1::NoPosition => "NO_POSITION",
        TerminationSettlementReasonCodeV1::PositionEvidenceMismatch => "POSITION_EVIDENCE_MISMATCH",
        TerminationSettlementReasonCodeV1::CashEvidenceMismatch => "CASH_EVIDENCE_MISMATCH",
        TerminationSettlementReasonCodeV1::QueueMismatch => "QUEUE_MISMATCH",
        TerminationSettlementReasonCodeV1::NoLiquidity => "NO_LIQUIDITY",
        TerminationSettlementReasonCodeV1::Overflow => "OVERFLOW",
        TerminationSettlementReasonCodeV1::IdempotencyConflict => "IDEMPOTENCY_CONFLICT",
        TerminationSettlementReasonCodeV1::LedgerRejected => "LEDGER_REJECTED",
        TerminationSettlementReasonCodeV1::RecoveryRequired => "RECOVERY_REQUIRED",
    }
}

fn domain_input_failure(error: SettlementError, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation(DIAG_REQUEST, before.clone()).diagnostic_with(error.to_string())
}

fn command_failure(before: Observation, message: impl Into<String>) -> LiveFailure {
    LiveFailure::with_observation(DIAG_COMMAND, before).diagnostic_with(message)
}

fn conflict_failure(before: Observation, message: impl Into<String>) -> LiveFailure {
    LiveFailure::with_observation(DIAG_CONFLICT, before).diagnostic_with(message)
}

fn recovery_failure(before: Observation, message: impl Into<String>) -> LiveFailure {
    LiveFailure::with_observation(DIAG_RECOVERY, before).diagnostic_with(message)
}

fn snapshot_failure(before: Observation, message: impl Into<String>) -> LiveFailure {
    LiveFailure::with_observation(DIAG_SNAPSHOT, before).diagnostic_with(message)
}

fn owner_share_failure(failure: LiveFailure, before: &Observation) -> LiveFailure {
    let code = failure.code;
    let detail = failure
        .diagnostic
        .unwrap_or_else(|| "termination owner snapshot failed".to_owned());
    snapshot_failure(before.clone(), format!("{code}: {detail}"))
}

// @sxb-wire-bindings-begin live_runtime_termination.rs
#[path = "wire_generated/live_runtime_termination.rs"]
mod _sxb_wire_generated_live_runtime_termination;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_termination::*;
// @sxb-wire-bindings-end live_runtime_termination.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::{json, Value};
    use std::error::Error;
    use sxb_application::LiveCashStockRuntimeV1;
    use sxb_corporate::{
        decode_company_day_snapshot, decode_company_day_snapshot_binary,
        encode_company_catalog_binary, CompanyAggregationKindV1, CompanyCatalogEntryV1,
        CompanyCatalogOriginV1, CompanyCatalogV1, CompanyIdentityV1,
    };
    use sxb_ledger::decode_transaction_binary;
    use sxb_products::{
        encode_commodity_quotes_binary, encode_product_catalog_binary, CommodityKeyV1,
        CommodityListingPolicyV1, CommodityObservationV1, CommodityQuoteRegistryV1,
        CommodityQuoteSnapshotV1, CommodityRegistryV1, ExchangeVenuePolicyV1, ProductCatalogV1,
    };
    use sxb_settlement::{
        decode_termination_event_snapshot, decode_termination_execution_plan_binary,
        decode_termination_price_record_binary, decode_termination_settlement_result_binary,
        decode_termination_store_snapshot, encode_termination_store_snapshot,
        TerminationLiquidityQuoteStatusV1, TerminationStoreSnapshotV1,
    };
    use sxb_types::GenerationId;

    const GENERATION: &str = "0000000001";
    const ACCOUNT: &str = "acct-alpha";
    const INSTRUMENT: &str = "equity:aaa";

    fn response(source: &str) -> Result<Value, Box<dyn Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle_id(value: &Value) -> Result<u64, Box<dyn Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn dispatch(handle: u64, operation: i32, request: &str) -> Result<Value, Box<dyn Error>> {
        let encoded = dispatch_live_runtime_buffer_operation(handle, operation, request)
            .map_err(|status| format!("dispatch failed with status {status}"))?;
        response(&encoded)
    }

    fn product_catalog_snapshot() -> Result<Vec<u8>, Box<dyn Error>> {
        let policy = CommodityListingPolicyV1::current_default()?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let mut registry = CommodityRegistryV1::new(policy, venue);
        registry.observe(CommodityObservationV1::new(
            CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?,
            0,
            30,
            30,
            20,
            1,
            1,
            100,
            true,
            true,
            false,
            false,
            false,
            false,
        )?)?;
        Ok(encode_product_catalog_binary(&ProductCatalogV1::new(
            registry,
            Vec::new(),
        )?)?)
    }

    fn install_core_side_domains(handle: u64) -> Result<(), Box<dyn Error>> {
        let mut sequence = observation(handle)?.0;
        let catalog_snapshot = product_catalog_snapshot()?;
        let installed_catalog = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG,
            &json!({
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence,
                "catalogSnapshot": catalog_snapshot
            })
            .to_string(),
        )?;
        assert_eq!(
            installed_catalog["status"], "PRODUCT_CATALOG_INSTALLED",
            "{installed_catalog}"
        );
        sequence += 1;
        let catalog_hash = installed_catalog["result"]["catalogStateHash"]
            .as_str()
            .ok_or("catalogStateHash is missing")?;
        let empty_quotes = CommodityQuoteSnapshotV1::new(
            CommodityQuoteRegistryV1::empty().map_err(|error| error.to_string())?,
        );
        let quote_snapshot = encode_commodity_quotes_binary(&empty_quotes)?;
        let installed_quotes = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_QUOTES,
            &json!({
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence,
                "catalogStateHash": catalog_hash,
                "quoteSnapshot": quote_snapshot
            })
            .to_string(),
        )?;
        assert_eq!(
            installed_quotes["status"], "PRODUCT_QUOTES_INSTALLED",
            "{installed_quotes}"
        );
        sequence += 1;
        let fund = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_FUND_COMMAND,
            &json!({
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence,
                "kind": "INITIALIZE_STAGE5_RUNTIME",
                "runtimeId": "termination-single-key-fund",
                "serviceTick": 1,
                "serviceDay": 0,
                "indexId": "sxb-composite",
                "moneyMarketPolicyId": "money-market-v1"
            })
            .to_string(),
        )?;
        assert_eq!(fund["status"], "FUND_RUNTIME_INITIALIZED", "{fund}");
        sequence += 1;
        let dividend = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_DIVIDEND_COMMAND,
            &json!({
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence,
                "kind": "INITIALIZE_RUNTIME",
                "runtimeId": "termination-single-key-dividend",
                "serviceDay": 0
            })
            .to_string(),
        )?;
        assert_eq!(
            dividend["status"], "DIVIDEND_RUNTIME_INITIALIZED",
            "{dividend}"
        );
        Ok(())
    }

    fn observation(handle: u64) -> Result<(u64, String), Box<dyn Error>> {
        let snapshot = response(&super::super::snapshot(handle))?;
        let sequence = snapshot["sequence"]
            .as_u64()
            .ok_or("snapshot sequence is missing")?;
        let state_hash = snapshot["stateHash"]
            .as_str()
            .ok_or("snapshot stateHash is missing")?
            .to_owned();
        Ok((sequence, state_hash))
    }

    fn assert_preserved(
        handle: u64,
        expected_sequence: u64,
        expected_hash: &str,
    ) -> Result<(), Box<dyn Error>> {
        let (sequence, state_hash) = observation(handle)?;
        assert_eq!(sequence, expected_sequence);
        assert_eq!(state_hash, expected_hash);
        Ok(())
    }

    fn dispatch_preserving_failure(
        handle: u64,
        request: &Value,
        expected_code: &str,
    ) -> Result<Value, Box<dyn Error>> {
        let (sequence, state_hash) = observation(handle)?;
        let result = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &request.to_string(),
        )?;
        assert_eq!(result["status"], "ERROR", "{result}");
        assert_eq!(result["diagnosticCode"], expected_code, "{result}");
        assert_eq!(result["sequence"], sequence, "{result}");
        assert_eq!(result["stateHash"], state_hash, "{result}");
        assert_preserved(handle, sequence, &state_hash)?;
        Ok(result)
    }

    fn catalog_snapshot() -> Result<Vec<u8>, Box<dyn Error>> {
        let (catalog, _) = catalog_document()?;
        Ok(encode_company_catalog_binary(&catalog)?)
    }

    fn catalog_document() -> Result<(CompanyCatalogV1, CompanyIdentityV1), Box<dyn Error>> {
        let identity = CompanyIdentityV1::from_catalog(
            CompanyCatalogOriginV1::new(
                "source".to_owned(),
                "hegemony".to_owned(),
                "industry".to_owned(),
                "profile-a".to_owned(),
            )?,
            "heavy_industry".to_owned(),
            0,
            "company.catalog".to_owned(),
        )?;
        let catalog = CompanyCatalogV1::of(vec![CompanyCatalogEntryV1::new(
            identity.company_id().to_owned(),
            "profile-a".to_owned(),
            "source".to_owned(),
            "hegemony".to_owned(),
            "industry".to_owned(),
            "天工集团".to_owned(),
            "Tiangong".to_owned(),
            "TG01".to_owned(),
            "builtin".to_owned(),
            "active".to_owned(),
        )?])?;
        Ok((catalog, identity))
    }

    fn policy_json() -> Value {
        json!({
            "schemaVersion": 1,
            "canonicalEncodingVersion": 1,
            "policyVersion": "company-day-abi-v1",
            "companyListingMinCompleteScans": 2,
            "companyListingMinEconomicFlowProxy": 100,
            "companyListingMinAssetProxy": 200,
            "companyListingMinSectorCoveragePpm": 500000,
            "independentMarketSplitEnabled": true,
            "independentMarketSplitMinMarketCount": 1,
            "independentMarketSplitMinCoveragePpm": 600000,
            "independentMarketSplitMinEconomicFlowProxy": 200,
            "independentMarketSplitMinAssetProxy": 300,
            "tombstoneConsecutiveCompleteMissingScans": 2,
            "ownershipResolutionStableScans": 2,
            "rebirthConsecutiveCompleteScans": 2,
            "partialHistoryMinValidScans": 1,
            "matureHistoryMinValidScans": 2,
            "staleAfterGameDays": 3,
            "suspensionCoverageThresholdPpm": 400000,
            "delistReviewCoverageThresholdPpm": 250000,
            "delistReviewConsecutiveCompleteScans": 2
        })
    }

    fn batch_json(day: u64, replacement_evidence: bool) -> Value {
        json!({
            "scanId": format!("scan-{day}"),
            "idempotencyKey": format!("batch-{day}"),
            "captureSequence": day,
            "gameDay": day,
            "scanStatus": "COMPLETE",
            "adapterEnabled": true,
            "baselineReady": true,
            "environmentGeneration": 1,
            "sourceObservationHash": "b".repeat(64),
            "observations": [{
                "marketId": "market-a",
                "marketInstanceId": "instance-a",
                "marketFingerprintHash": "a".repeat(64),
                "ownerFactionId": "hegemony",
                "ownership": "NPC",
                "visibility": "VISIBLE",
                "normalizedSector": "heavy_industry",
                "sectorClassified": true,
                "coveragePpm": 800000,
                "economicFlowProxy": 1000,
                "assetProxy": 2000,
                "readable": true,
                "activeEconomy": true,
                "marketGeneration": 1,
                "replacementEvidence": replacement_evidence
            }],
            "deletionEvidenceMarketIds": []
        })
    }

    fn setup_delist_pending(handle: u64) -> Result<(String, String), Box<dyn Error>> {
        let catalog = catalog_snapshot()?;
        let mut sequence = observation(handle)?.0;
        let mut final_snapshot = None;
        for day in 1..=3_u64 {
            let request = json!({
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence,
                "catalogSnapshot": catalog,
                "batch": batch_json(day, day == 3),
                "policy": policy_json(),
                "gameDay": day
            });
            let applied = dispatch(
                handle,
                crate::LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY,
                &request.to_string(),
            )?;
            assert_eq!(applied["status"], "COMPANY_DAY_RESULT", "{applied}");
            assert_eq!(applied["result"]["status"], "APPLIED", "{applied}");
            sequence = applied["sequence"]
                .as_u64()
                .ok_or("company day sequence is missing")?;
            let snapshot_bytes: Vec<u8> =
                serde_json::from_value(applied["result"]["snapshot"].clone())?;
            final_snapshot = Some(decode_company_day_snapshot_binary(&snapshot_bytes)?);
        }
        let snapshot = final_snapshot.ok_or("company day final snapshot is missing")?;
        let state = snapshot
            .lifecycle()
            .states()
            .first()
            .ok_or("company state is missing")?;
        assert_eq!(
            state.instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        assert!(!state.listed());
        Ok((
            state.identity().company_id().to_owned(),
            state.state_hash().to_owned(),
        ))
    }

    fn bootstrap_company_market_handle() -> Result<(u64, String, u64), Box<dyn Error>> {
        let identity = CompanyIdentityV1::new(
            CompanyAggregationKindV1::IndependentMarketCompany,
            "hegemony".to_owned(),
            "heavy_industry".to_owned(),
            Some("market-a".to_owned()),
            0,
            "sxb.company.equity.test".to_owned(),
        )?;
        let instrument_id = super::super::host_view::company_instrument_id(identity.company_id());
        let request = json!({
            "schemaVersion": 1,
            "runtimeId": "runtime-live-test",
            "generation": "0000000001",
            "dayId": 1,
            "tick": 0,
            "ticksPerDay": 2,
            "maxActiveOrders": 16,
            "primaryInstrumentId": instrument_id,
            "reservationPolicy": {
                "policyId": "cash-standard",
                "priceBufferBps": 0,
                "impactBufferBps": 0,
                "feeRateBps": 0,
                "minimumFeeMinorUnits": 0
            },
            "impactPolicy": {
                "pressureRetentionPpm": 1000000,
                "pressurePerTurnoverBps": 20,
                "playerPressureCapBps": 100,
                "regimePressureTargetBps": 0,
                "mathAlgorithmVersion": "market-math-liquidity-v2"
            },
            "marketConfiguration": {
                "multiInstrumentEnabled": false,
                "maximumInstrumentCount": 1,
                "synchronizedClockRequired": true,
                "dynamicInstrumentRegistrationEnabled": false
            },
            "markets": [{
                "instrumentId": instrument_id,
                "instrumentKind": "STOCK",
                "code": "AUT",
                "lotSizeUnits": 1,
                "tickSizeRaw": 1,
                "marginPolicyId": "margin-default-v1",
                "liquidityPolicyId": "liquidity-default-v1",
                "displayNameKey": "sxb.company.equity.aut",
                "status": "ACTIVE",
                "terminationPolicyId": null,
                "referencePriceRaw": 100000,
                "volatilityState": "NORMAL",
                "eventTags": [],
                "instrumentAvailability": "TRADABLE",
                "sharesOutstandingUnits": 100000,
                "liquidityPolicy": {
                    "dailyLiquidityRatePpm": 10000,
                    "totalSpreadRatePpm": 20000,
                    "maximumDailyVolumeUnits": 1000
                },
                "playerParticipationPpm": 1000000,
                "tickAllocation": {
                    "policyVersion": 1,
                    "seed": 42,
                    "tickShareFactorPpm": 1000000
                }
            }],
            "accounts": [{
                "accountId": ACCOUNT,
                "cashMinorUnits": 20000000,
                "positions": [{
                    "lotId": "lot-auto",
                    "instrumentId": instrument_id,
                    "signedQuantityUnits": 4,
                    "openedTick": 0,
                    "costPerUnitMinorUnits": 90000,
                    "sourceFillId": "seed-lot-auto"
                }]
            }, {
                "accountId": "acct-beta",
                "cashMinorUnits": 5000000,
                "positions": []
            }]
        });
        let encoded = super::super::bootstrap_host_runtime(&request.to_string());
        let bootstrapped = response(&encoded)?;
        let handle = bootstrapped["handleId"]
            .as_u64()
            .ok_or_else(|| format!("custom bootstrap failed: {bootstrapped}"))?;
        let sequence = bootstrapped["sequence"]
            .as_u64()
            .ok_or("bootstrap sequence is missing")?;
        Ok((handle, instrument_id, sequence))
    }

    fn fee_policy() -> Result<TerminationFeePolicyV1, Box<dyn Error>> {
        Ok(TerminationFeePolicyV1::new(
            "fee-default".to_owned(),
            1,
            RatePpm::from_unit_interval(0)?,
            Money::from_minor_units(1_000),
            RateBps::from_minor_units(0)?,
        )?)
    }

    fn market_hash(handle: u64) -> Result<String, Box<dyn Error>> {
        super::super::run_handle(handle, |entry| {
            let market = entry.committed.market.view();
            let hashes = market
                .quotes()
                .map(|(instrument_id, quote)| {
                    (instrument_id.to_owned(), quote.snapshot_hash().to_owned())
                })
                .collect::<BTreeMap<_, _>>();
            termination_market_evidence_hash(market.ledger_tick(), market.day_id(), &hashes)
                .map_err(|error| LiveFailure::diagnostic(DIAG_SNAPSHOT, error.to_string()))
        })
        .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic).into())
    }

    fn command_value(sequence: u64, action: &str, body: Value) -> Value {
        let mut request = json!({
            "schemaVersion": 1,
            "expectedGeneration": GENERATION,
            "expectedSequence": sequence,
            "action": action
        });
        if let (Some(target), Some(source)) = (request.as_object_mut(), body.as_object()) {
            for (key, value) in source {
                target.insert(key.clone(), value.clone());
            }
        }
        request
    }

    fn assert_invalid_input_preserves(handle: u64, request: &Value) -> Result<(), Box<dyn Error>> {
        let mut invalid = request.clone();
        invalid
            .as_object_mut()
            .ok_or("request must be an object")?
            .insert("unexpectedField".to_owned(), Value::Bool(true));
        dispatch_preserving_failure(handle, &invalid, DIAG_REQUEST)?;
        Ok(())
    }

    fn price_request(
        sequence: u64,
        event_id: &str,
        official_close_raw: i64,
        minimum_days: u32,
        ledger_tick: u64,
    ) -> Value {
        command_value(
            sequence,
            "EVALUATE_PRICE",
            json!({
                "priceRequest": {
                    "terminationEventId": event_id,
                    "instrumentId": INSTRUMENT,
                    "gameDay": 1,
                    "collectionEndGameDay": 1,
                    "recordStateGeneration": ledger_tick,
                    "createdTick": ledger_tick
                },
                "policy": {
                    "policyId": "test-policy",
                    "policyVersion": 1,
                    "terminationKind": "STOCK_DELIST",
                    "valueKind": "OFFICIAL_CLOSE",
                    "targetWindowDays": 1,
                    "minimumCertifiedDays": minimum_days,
                    "maxLatestSnapshotAgeDays": 3,
                    "maxDeferredCollectionDays": 10,
                    "medianRule": "AVERAGE_CENTER",
                    "priceQuantumRaw": 1,
                    "fallback": "DEFER",
                    "algorithmVersion": "official-close-median-v1"
                },
                "history": {
                    "instrumentId": INSTRUMENT,
                    "throughGameDay": 1,
                    "status": "COMPLETE",
                    "samples": [{
                        "snapshotId": "close-1",
                        "gameDay": 1,
                        "officialCloseRaw": official_close_raw,
                        "committedTick": 0,
                        "stateVersion": 0,
                        "sourceHash": "c".repeat(64),
                        "certified": true
                    }]
                }
            }),
        )
    }

    fn plan_request(
        sequence: u64,
        event_id: &str,
        record_id: &str,
        fee: &TerminationFeePolicyV1,
        budget_hash: String,
        ledger_tick: u64,
    ) -> Value {
        command_value(
            sequence,
            "ISSUE_PLAN",
            json!({
                "planRequest": {
                    "terminationEventId": event_id,
                    "priceRecordId": record_id,
                    "planPolicyVersion": 1,
                    "feePolicy": {
                        "feePolicyId": fee.fee_policy_id(),
                        "feePolicyVersion": fee.fee_policy_version(),
                        "settlementFeeRatePpm": fee.settlement_fee_rate().ppm(),
                        "fixedFeeMinorUnits": fee.fixed_fee().minor_units(),
                        "explicitTerminationHaircutMinorUnits":
                            fee.explicit_termination_haircut().minor_units()
                    },
                    "budgetPolicyId": "budget-policy",
                    "budgetPolicyVersion": 1,
                    "budgetPolicyHash": budget_hash,
                    "issuedTick": ledger_tick,
                    "stateGeneration": ledger_tick
                }
            }),
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn quote(
        plan: &TerminationExecutionPlanV1,
        record: &TerminationPriceRecordV1,
        event: &CompanyTerminationEventV1,
        market_evidence_hash: &str,
        quote_id: &str,
        quote_key: &str,
        expires_at_tick: u64,
        state_generation: u64,
    ) -> Result<TerminationLiquidityQuoteV1, Box<dyn Error>> {
        Ok(TerminationLiquidityQuoteV1::new(
            quote_id.to_owned(),
            quote_key.to_owned(),
            plan.plan_id().to_owned(),
            plan.plan_hash().to_owned(),
            ACCOUNT.to_owned(),
            INSTRUMENT.to_owned(),
            event.event_id().to_owned(),
            event.event_hash().to_owned(),
            record.record_id().to_owned(),
            record.record_series_id().to_owned(),
            record.record_version(),
            record.record_hash().to_owned(),
            record.game_day(),
            record.collection_end_game_day(),
            record.sample_window_hash().to_owned(),
            record.state_generation(),
            1,
            state_generation,
            market_evidence_hash.to_owned(),
            Money::from_minor_units(1_000_000),
            Money::from_minor_units(1_000_000),
            plan.fee_policy_hash().to_owned(),
            plan.fee_policy_version(),
            plan.settlement_fee_rate(),
            plan.fixed_fee(),
            plan.explicit_termination_haircut(),
            plan.settlement_mode(),
            plan.settlement_queue_policy_version(),
            plan.settlement_budget_policy_hash().to_owned(),
            1,
            "7".repeat(64),
            expires_at_tick,
            TerminationLiquidityQuoteStatusV1::Certified,
            "NONE".to_owned(),
        )?)
    }

    fn settlement_command(
        company_id: &str,
        plan: &TerminationExecutionPlanV1,
        quote: &TerminationLiquidityQuoteV1,
        company_state_hash: &str,
        market_evidence_hash: &str,
        idempotency_key: &str,
        settlement_day: u64,
        state_generation: u64,
    ) -> Result<TerminationSettlementCommandV1, Box<dyn Error>> {
        Ok(TerminationSettlementCommandV1::new(
            idempotency_key.to_owned(),
            ACCOUNT.to_owned(),
            company_id.to_owned(),
            INSTRUMENT.to_owned(),
            plan.plan_id().to_owned(),
            quote.quote_id().to_owned(),
            quote.quote_hash().to_owned(),
            company_state_hash.to_owned(),
            market_evidence_hash.to_owned(),
            GenerationId::parse(GENERATION)?,
            settlement_day,
            state_generation,
        )?)
    }

    #[test]
    fn full_atomic_chain_replays_conflicts_and_restores() -> Result<(), Box<dyn Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle = handle_id(&initialized)?;
        install_core_side_domains(handle)?;
        let core_sequence = observation(handle)?.0;
        assert_eq!(core_sequence, 4);
        let advanced = response(&super::super::advance_market_request(
            handle,
            core_sequence,
            "termination-single-key-market-advance",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "{advanced}");
        assert_eq!(advanced["sequence"], 5);
        let ledger_tick = advanced["ledgerTick"]
            .as_u64()
            .ok_or("advanced ledgerTick is missing")?;
        assert_eq!(ledger_tick, 1);
        let (company_id, company_state_hash) = setup_delist_pending(handle)?;
        let fee = fee_policy()?;
        let event_id = "termination-1";
        let mut sequence = observation(handle)?.0;
        assert_eq!(sequence, 8);

        let malformed = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            "{",
        )?;
        assert_eq!(malformed["status"], "ERROR");
        assert_eq!(malformed["diagnosticCode"], DIAG_REQUEST);
        let current_hash = observation(handle)?.1;
        assert_preserved(handle, sequence, &current_hash)?;

        let record_event = command_value(
            sequence,
            "RECORD_EVENT",
            json!({
                "eventId": event_id,
                "idempotencyKey": "termination-key-1",
                "companyId": company_id,
                "instrumentId": INSTRUMENT,
                "kind": "STOCK_DELIST",
                "gameDay": 1,
                "companyStateHash": company_state_hash,
                "sourceEvidenceHash": "1".repeat(64),
                "feePolicyHash": fee.fee_policy_hash(),
                "terminationFeeMinorUnits": fee.fixed_fee().minor_units()
            }),
        );
        assert_invalid_input_preserves(handle, &record_event)?;
        let mut stale = record_event.clone();
        stale["expectedSequence"] = json!(sequence + 1);
        dispatch_preserving_failure(handle, &stale, "SXB-LIVE-HANDLE-SEQUENCE")?;
        let mut wrong_generation = record_event.clone();
        wrong_generation["expectedGeneration"] = json!("0000000002");
        dispatch_preserving_failure(handle, &wrong_generation, "SXB-LIVE-HANDLE-GENERATION")?;

        let recorded = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &record_event.to_string(),
        )?;
        assert_eq!(recorded["status"], "APPLIED", "{recorded}");
        sequence += 1;
        assert_eq!(recorded["sequence"], sequence);
        let event_hash = recorded["result"]["event"]["eventHash"]
            .as_str()
            .ok_or("event hash is missing")?
            .to_owned();
        assert_preserved(
            handle,
            sequence,
            recorded["stateHash"].as_str().ok_or("state hash")?,
        )?;

        let mut replay_request = record_event.clone();
        replay_request["expectedSequence"] = json!(sequence);
        let replay = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &replay_request.to_string(),
        )?;
        assert_eq!(replay["status"], "REPLAYED", "{replay}");
        assert_eq!(replay["sequence"], sequence);
        assert_eq!(replay["stateHash"], recorded["stateHash"]);
        let mut conflicting_event = record_event.clone();
        conflicting_event["expectedSequence"] = json!(sequence);
        conflicting_event["terminationFeeMinorUnits"] = json!(2_000);
        dispatch_preserving_failure(handle, &conflicting_event, DIAG_CONFLICT)?;

        let price_command = price_request(sequence, event_id, 100_000, 1, ledger_tick);
        assert_invalid_input_preserves(handle, &price_command)?;
        let priced = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &price_command.to_string(),
        )?;
        assert_eq!(priced["status"], "APPLIED", "{priced}");
        sequence += 1;
        let price_record_snapshot: Vec<u8> =
            serde_json::from_value(priced["result"]["priceRecordSnapshot"].clone())?;
        let record = decode_termination_price_record_binary(&price_record_snapshot)?;
        let mut replay_request = price_command.clone();
        replay_request["expectedSequence"] = json!(sequence);
        let replay = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &replay_request.to_string(),
        )?;
        assert_eq!(replay["status"], "REPLAYED", "{replay}");
        let invalid_policy = price_request(sequence, event_id, 100_000, 2, ledger_tick);
        dispatch_preserving_failure(handle, &invalid_policy, DIAG_REQUEST)?;

        let plan_command = plan_request(
            sequence,
            event_id,
            record.record_id(),
            &fee,
            "f".repeat(64),
            ledger_tick,
        );
        assert_invalid_input_preserves(handle, &plan_command)?;
        let planned = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &plan_command.to_string(),
        )?;
        assert_eq!(planned["status"], "APPLIED", "{planned}");
        sequence += 1;
        let plan_snapshot: Vec<u8> =
            serde_json::from_value(planned["result"]["planSnapshot"].clone())?;
        let plan = decode_termination_execution_plan_binary(&plan_snapshot, &record)?;
        let mut replay_request = plan_command.clone();
        replay_request["expectedSequence"] = json!(sequence);
        let replay = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &replay_request.to_string(),
        )?;
        assert_eq!(replay["status"], "REPLAYED", "{replay}");
        let conflicting_plan = plan_request(
            sequence,
            event_id,
            record.record_id(),
            &fee,
            "e".repeat(64),
            ledger_tick,
        );
        dispatch_preserving_failure(handle, &conflicting_plan, DIAG_CONFLICT)?;

        let market_hash = market_hash(handle)?;
        let event = CompanyTerminationEventV1::new(
            event_id.to_owned(),
            "termination-key-1".to_owned(),
            company_id.clone(),
            INSTRUMENT.to_owned(),
            TerminationKindV1::StockDelist,
            1,
            company_state_hash.clone(),
            "1".repeat(64),
            fee.fee_policy_hash().to_owned(),
            fee.fixed_fee(),
            event_hash,
        )?;
        let quote_value = quote(
            &plan,
            &record,
            &event,
            &market_hash,
            "quote-1",
            "quote-key-1",
            4,
            ledger_tick,
        )?;
        let quote_request = command_value(
            sequence,
            "REGISTER_QUOTE",
            json!({
                "quoteSnapshot": encode_termination_liquidity_quote_binary(&quote_value)?
            }),
        );
        assert_invalid_input_preserves(handle, &quote_request)?;
        let quoted = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &quote_request.to_string(),
        )?;
        assert_eq!(quoted["status"], "APPLIED", "{quoted}");
        sequence += 1;
        let mut replay_request = quote_request.clone();
        replay_request["expectedSequence"] = json!(sequence);
        let replay = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &replay_request.to_string(),
        )?;
        assert_eq!(replay["status"], "REPLAYED", "{replay}");
        let conflicting_quote_value = quote(
            &plan,
            &record,
            &event,
            &market_hash,
            "quote-1",
            "quote-key-1",
            5,
            ledger_tick,
        )?;
        let conflicting_quote_request = command_value(
            sequence,
            "REGISTER_QUOTE",
            json!({
                "quoteSnapshot": encode_termination_liquidity_quote_binary(
                    &conflicting_quote_value
                )?
            }),
        );
        dispatch_preserving_failure(handle, &conflicting_quote_request, DIAG_CONFLICT)?;

        let command = settlement_command(
            &company_id,
            &plan,
            &quote_value,
            &company_state_hash,
            &market_hash,
            "settle-key-1",
            1,
            ledger_tick,
        )?;
        let settle_request = command_value(
            sequence,
            "SETTLE",
            json!({
                "commandSnapshot": encode_termination_settlement_command_binary(&command)?
            }),
        );
        assert_invalid_input_preserves(handle, &settle_request)?;
        let mut stale_settlement = settle_request.clone();
        stale_settlement["expectedSequence"] = json!(sequence - 1);
        dispatch_preserving_failure(handle, &stale_settlement, "SXB-LIVE-HANDLE-SEQUENCE")?;

        let settled = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &settle_request.to_string(),
        )?;
        assert_eq!(settled["status"], "APPLIED", "{settled}");
        sequence += 1;
        assert_eq!(settled["sequence"], sequence);
        assert_eq!(settled["result"]["status"], "APPLIED", "{settled}");
        let ledger_transaction_id = settled["result"]["ledgerTransactionId"]
            .as_str()
            .ok_or("ledger transaction id is missing")?
            .to_owned();
        let ledger_transaction_snapshot: Vec<u8> =
            serde_json::from_value(settled["result"]["ledgerTransactionSnapshot"].clone())?;
        let ledger_transaction = decode_transaction_binary(&ledger_transaction_snapshot)?;
        assert_eq!(ledger_transaction.transaction_id(), ledger_transaction_id);
        assert_eq!(
            ledger_transaction.kind().persisted_name(),
            "TERMINATION_SETTLEMENT"
        );
        assert!(settled["result"].get("ledgerTransactionJson").is_none());
        let committed_state_hash = settled["stateHash"]
            .as_str()
            .ok_or("settled state hash is missing")?
            .to_owned();

        let mut replay_request = settle_request.clone();
        replay_request["expectedSequence"] = json!(sequence);
        let replay = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &replay_request.to_string(),
        )?;
        assert_eq!(replay["status"], "REPLAYED", "{replay}");
        assert_eq!(replay["sequence"], sequence);
        assert_eq!(replay["stateHash"], committed_state_hash);
        let conflicting_command = settlement_command(
            &company_id,
            &plan,
            &quote_value,
            &company_state_hash,
            &market_hash,
            "settle-key-1",
            2,
            ledger_tick,
        )?;
        let conflicting_settlement = command_value(
            sequence,
            "SETTLE",
            json!({
                "commandSnapshot": encode_termination_settlement_command_binary(
                    &conflicting_command
                )?
            }),
        );
        dispatch_preserving_failure(handle, &conflicting_settlement, DIAG_CONFLICT)?;

        let snapshot = response(&super::super::snapshot(handle))?;
        let metadata = &snapshot["result"];
        let company_day = decode_company_day_snapshot(
            metadata["companyDayJson"]
                .as_str()
                .ok_or("company day JSON is missing")?,
        )?;
        let company_state = company_day
            .lifecycle()
            .states()
            .first()
            .ok_or("settled company state is missing")?;
        assert_eq!(
            company_state.instrument_lifecycle(),
            InstrumentLifecycle::Settled
        );
        assert!(!company_state.listed());
        let events = decode_termination_event_snapshot(
            metadata["terminationEventsJson"]
                .as_str()
                .ok_or("termination events JSON is missing")?,
        )?;
        assert_eq!(events.events().len(), 1);
        let store = decode_termination_store_snapshot(
            metadata["terminationStoreJson"]
                .as_str()
                .ok_or("termination store JSON is missing")?,
        )?;
        assert_eq!(store.price_records().len(), 1);
        assert_eq!(store.plans().len(), 1);
        assert_eq!(store.quotes().len(), 1);
        assert_eq!(store.settlement_entries().len(), 1);
        assert_eq!(store.batches().len(), 1);
        assert_eq!(store.cashflows().len(), 1);
        assert_eq!(store.queues().len(), 1);
        let market = sxb_application::decode_live_market_state(
            metadata["marketStateJson"]
                .as_str()
                .ok_or("market state JSON is missing")?,
        )?;
        let runtime = LiveCashStockRuntimeV1::restore_canonical_snapshot(
            snapshot["snapshotJson"]
                .as_str()
                .ok_or("runtime snapshot JSON is missing")?,
            market.view(),
        )?;
        assert_eq!(runtime.positions().lots(ACCOUNT).len(), 1);
        assert_eq!(
            runtime.positions().lots(ACCOUNT)[0].instrument_id(),
            "equity:bbb"
        );
        assert_eq!(runtime.positions().lots(ACCOUNT)[0].signed_quantity(), 2);
        assert!(runtime
            .ledger()
            .find_committed_transaction(ACCOUNT, &ledger_transaction_id)
            .is_some());

        let settlement_result_snapshot: Vec<u8> =
            serde_json::from_value(settled["result"]["settlementResultSnapshot"].clone())?;
        let result = decode_termination_settlement_result_binary(&settlement_result_snapshot)?;
        assert_eq!(result.status(), TerminationSettlementStatusV1::Applied);

        let host_view = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &json!({
                "schemaVersion": 1,
                "accountId": ACCOUNT,
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence
            })
            .to_string(),
        )?;
        assert_eq!(host_view["status"], "COMMITTED_HOST_VIEW", "{host_view}");
        assert_eq!(
            host_view["result"]["sideDomains"]["terminationEvents"]["status"],
            "AVAILABLE"
        );
        assert_eq!(
            host_view["result"]["sideDomains"]["terminationStore"]["status"],
            "AVAILABLE"
        );
        assert_eq!(
            host_view["result"]["sideDomains"]["companyDay"]["status"],
            "AVAILABLE"
        );

        let read_request = json!({
            "schemaVersion": 1,
            "expectedGeneration": GENERATION,
            "expectedSequence": sequence,
            "accountId": ACCOUNT,
            "settlementIdempotencyKey": "settle-key-1"
        });
        let read = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE,
            &read_request.to_string(),
        )?;
        assert_eq!(read["status"], "TERMINATION_STATE", "{read}");
        assert_eq!(read["sequence"], sequence);
        assert_eq!(read["stateHash"], committed_state_hash);
        assert_eq!(read["result"]["query"]["settlement"]["found"], true);
        assert!(read["result"]["companyDayStateHash"].is_string());
        assert_eq!(
            read["result"]["terminationStore"]["counts"]["settlementEntries"],
            1
        );
        assert_eq!(
            read["result"]["query"]["batches"]
                .as_array()
                .map_or(0, Vec::len),
            1
        );
        assert_eq!(
            read["result"]["query"]["cashflows"]
                .as_array()
                .map_or(0, Vec::len),
            1
        );
        assert_eq!(
            read["result"]["query"]["ledgerTransactions"]
                .as_array()
                .map_or(0, Vec::len),
            1
        );
        let ledger_snapshot: Vec<u8> = serde_json::from_value(
            read["result"]["query"]["ledgerTransactions"][0]["snapshot"].clone(),
        )?;
        assert_eq!(
            decode_transaction_binary(&ledger_snapshot)?.transaction_id(),
            ledger_transaction_id
        );
        assert!(read["result"]["terminationStore"]["ledgerTransactions"].is_null());
        let mut snapshot_read_request = read_request.clone();
        snapshot_read_request["includeSnapshots"] = json!(true);
        let snapshot_read = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE,
            &snapshot_read_request.to_string(),
        )?;
        assert_eq!(
            snapshot_read["result"]["terminationStore"]["ledgerTransactions"]
                .as_array()
                .map_or(0, Vec::len),
            1
        );
        let store_ledger_snapshot: Vec<u8> = serde_json::from_value(
            snapshot_read["result"]["terminationStore"]["ledgerTransactions"][0]["snapshot"]
                .clone(),
        )?;
        assert_eq!(
            decode_transaction_binary(&store_ledger_snapshot)?.transaction_id(),
            ledger_transaction_id
        );

        let exported = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        assert_eq!(exported["status"], "COMMITTED_SNAPSHOT", "{exported}");
        assert_eq!(exported["sequence"], sequence);
        assert_eq!(exported["stateHash"], committed_state_hash);
        assert_eq!(exported["result"]["snapshotKey"], "sector_bourse.save");
        assert_eq!(exported["result"]["sequence"], sequence);
        assert_eq!(
            exported["result"]["committedStateHash"],
            committed_state_hash
        );
        let single_key = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?
            .to_owned();
        assert!(single_key.starts_with("SXB1:"));
        let repeated_export = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        assert_eq!(repeated_export["result"]["singleKeySnapshot"], single_key);

        let single_restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            &single_key,
        )?;
        assert_eq!(single_restored["status"], "RESTORED", "{single_restored}");
        assert_eq!(single_restored["sequence"], sequence);
        assert_eq!(single_restored["stateHash"], committed_state_hash);
        assert_eq!(single_restored["generation"], GENERATION);
        assert_eq!(single_restored["dayId"], exported["dayId"]);
        assert_eq!(single_restored["tick"], exported["tick"]);
        assert_eq!(single_restored["ledgerTick"], exported["ledgerTick"]);
        let single_handle = handle_id(&single_restored)?;
        let single_snapshot = response(&super::super::snapshot(single_handle))?;
        assert_eq!(single_snapshot["sequence"], sequence);
        assert_eq!(single_snapshot["stateHash"], committed_state_hash);
        assert_eq!(single_snapshot["result"], snapshot["result"]);
        assert!(metadata["productCatalogJson"].is_string());
        assert!(metadata["productQuoteJson"].is_string());
        assert!(metadata["fundRuntimeJson"].is_string());
        assert!(metadata["dividendRuntimeJson"].is_string());
        assert!(metadata["companyDayJson"].is_string());
        assert!(metadata["companyCatalogJson"].is_string());
        assert!(metadata["terminationEventsJson"].is_string());
        assert!(metadata["terminationStoreJson"].is_string());
        let restored_export = dispatch(
            single_handle,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        assert_eq!(restored_export["result"]["singleKeySnapshot"], single_key);

        let single_host_view = dispatch(
            single_handle,
            crate::LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &json!({
                "schemaVersion": 1,
                "accountId": ACCOUNT,
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence
            })
            .to_string(),
        )?;
        assert_eq!(
            single_host_view["status"], "COMMITTED_HOST_VIEW",
            "{single_host_view}"
        );
        for domain in [
            "productCatalog",
            "productQuotes",
            "fundRuntime",
            "dividendRuntime",
            "companyLifecycle",
            "companyDay",
            "industryDisruption",
            "terminationEvents",
            "terminationStore",
        ] {
            assert!(
                matches!(
                    single_host_view["result"]["sideDomains"][domain]["status"].as_str(),
                    Some("AVAILABLE" | "EMPTY")
                ),
                "domain {domain}: {single_host_view}"
            );
        }
        for domain in [
            "productCatalog",
            "companyLifecycle",
            "companyDay",
            "terminationEvents",
            "terminationStore",
        ] {
            assert_eq!(
                single_host_view["result"]["sideDomains"][domain]["status"], "AVAILABLE",
                "domain {domain}: {single_host_view}"
            );
        }

        let single_read = dispatch(
            single_handle,
            crate::LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": GENERATION,
                "expectedSequence": sequence,
                "accountId": ACCOUNT,
                "settlementIdempotencyKey": "settle-key-1"
            })
            .to_string(),
        )?;
        assert_eq!(single_read["status"], "TERMINATION_STATE", "{single_read}");
        assert_eq!(single_read["sequence"], sequence);
        assert_eq!(single_read["stateHash"], committed_state_hash);
        assert_eq!(
            single_read["result"]["terminationStore"]["stateHash"],
            read["result"]["terminationStore"]["stateHash"]
        );
        assert_eq!(
            dispatch(single_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );

        let restore_request = super::super::committed_restore_request_from_snapshot(&snapshot)
            .map_err(|error| error.to_string())?;
        let restored = response(&super::super::restore(&restore_request))?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["stateHash"], committed_state_hash);
        assert_eq!(restored["sequence"], 0);
        let restored_handle = handle_id(&restored)?;
        let restored_read = dispatch(
            restored_handle,
            crate::LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": GENERATION,
                "expectedSequence": 0,
                "settlementIdempotencyKey": "settle-key-1"
            })
            .to_string(),
        )?;
        assert_eq!(restored_read["status"], "TERMINATION_STATE");
        assert_eq!(restored_read["stateHash"], committed_state_hash);
        assert_eq!(
            restored_read["result"]["terminationStore"]["stateHash"],
            read["result"]["terminationStore"]["stateHash"]
        );
        let restored_replay = dispatch(
            restored_handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &command_value(
                0,
                "SETTLE",
                json!({
                    "commandSnapshot": encode_termination_settlement_command_binary(&command)?
                }),
            )
            .to_string(),
        )?;
        assert_eq!(restored_replay["status"], "REPLAYED", "{restored_replay}");
        assert_eq!(restored_replay["sequence"], 0);
        assert_eq!(restored_replay["stateHash"], committed_state_hash);

        let empty_store_json =
            encode_termination_store_snapshot(&TerminationStoreSnapshotV1::empty()?)?;
        let mut orphan_restore: Value = serde_json::from_str(&restore_request)?;
        orphan_restore["committedStateHash"] = Value::Null;
        orphan_restore["terminationStoreJson"] = Value::String(empty_store_json);
        let orphan_rejected = response(&super::super::restore(&orphan_restore.to_string()))?;
        assert_eq!(orphan_rejected["status"], "ERROR", "{orphan_rejected}");
        assert_eq!(orphan_rejected["diagnosticCode"], "SXB-LIVE-CANONICAL");
        Ok(())
    }

    #[test]
    fn deferred_price_record_is_committed_and_cannot_issue_a_plan() -> Result<(), Box<dyn Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle = handle_id(&initialized)?;
        let (company_id, company_state_hash) = setup_delist_pending(handle)?;
        let fee = fee_policy()?;
        let mut sequence = observation(handle)?.0;
        let record_event = command_value(
            sequence,
            "RECORD_EVENT",
            json!({
                "eventId": "termination-deferred",
                "idempotencyKey": "termination-deferred-key",
                "companyId": company_id,
                "instrumentId": INSTRUMENT,
                "kind": "STOCK_DELIST",
                "gameDay": 1,
                "companyStateHash": company_state_hash,
                "sourceEvidenceHash": "2".repeat(64),
                "feePolicyHash": fee.fee_policy_hash(),
                "terminationFeeMinorUnits": fee.fixed_fee().minor_units()
            }),
        );
        let recorded = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &record_event.to_string(),
        )?;
        assert_eq!(recorded["status"], "APPLIED", "{recorded}");
        sequence += 1;

        let mut price_command = price_request(sequence, "termination-deferred", 100_000, 1, 0);
        price_command["history"]["status"] = json!("PARTIAL");
        price_command["history"]["samples"] = json!([]);
        let priced = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &price_command.to_string(),
        )?;
        assert_eq!(priced["status"], "APPLIED", "{priced}");
        assert_eq!(priced["result"]["outcome"], "DEFERRED", "{priced}");
        sequence += 1;
        let deferred_price_snapshot: Vec<u8> =
            serde_json::from_value(priced["result"]["priceRecordSnapshot"].clone())?;
        let deferred_record = decode_termination_price_record_binary(&deferred_price_snapshot)?;
        assert_eq!(deferred_record.status(), TerminationPriceStatusV1::Deferred);

        let (sequence_before, hash_before) = observation(handle)?;
        assert_eq!(sequence_before, sequence);
        let plan = plan_request(
            sequence,
            "termination-deferred",
            deferred_record.record_id(),
            &fee,
            "d".repeat(64),
            0,
        );
        let rejected = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
            &plan.to_string(),
        )?;
        assert_eq!(rejected["status"], "REJECTED", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-COMMAND-REJECTED");
        assert_eq!(rejected["sequence"], sequence_before);
        assert_eq!(rejected["stateHash"], hash_before);
        assert_preserved(handle, sequence_before, &hash_before)?;
        Ok(())
    }

    #[test]
    fn automated_npc_termination_applies_replays_and_conflicts_as_one_command(
    ) -> Result<(), Box<dyn Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (handle, instrument_id, _) = bootstrap_company_market_handle()?;
        install_core_side_domains(handle)?;
        let mut facts = Vec::new();
        for day in 2..=11_u64 {
            facts.extend(super::super::market_day_open_facts_json(handle, day)?);
        }
        let sequence = observation(handle)?.0;
        let advanced = response(&super::super::advance_market_request(
            handle,
            sequence,
            "automated-termination-history",
            11,
            0,
            facts,
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "{advanced}");
        let (_, _) = setup_delist_pending(handle)?;
        let sequence = observation(handle)?.0;
        let request = json!({
            "schemaVersion": 1,
            "expectedGeneration": GENERATION,
            "expectedSequence": sequence,
            "accountId": ACCOUNT,
            "instrumentId": instrument_id,
            "idempotencyKey": "automated-termination-key"
        });
        let applied = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
            &request.to_string(),
        )?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(applied["sequence"], sequence + 1, "{applied}");
        for field in [
            "priceRecordSnapshot",
            "planSnapshot",
            "quoteSnapshot",
            "batchSnapshot",
            "cashflowSnapshot",
            "ledgerTransactionSnapshot",
            "queueSnapshot",
        ] {
            assert!(
                applied["result"][field].is_object(),
                "typed termination snapshot {field} is missing: {applied}"
            );
        }
        let ledger_snapshot = applied["result"]["ledgerTransactionSnapshot"]
            .as_object()
            .ok_or("typed ledger transaction snapshot is missing")?;
        assert_eq!(ledger_snapshot["accountId"], ACCOUNT);
        assert_eq!(ledger_snapshot["kind"], "TERMINATION_SETTLEMENT");
        assert_eq!(ledger_snapshot["status"], "COMMITTED");
        assert!(ledger_snapshot["postings"]
            .as_array()
            .is_some_and(|postings| !postings.is_empty()));
        assert!(applied["result"].get("ledgerTransactionJson").is_none());
        let applied_result_snapshot: Vec<u8> =
            serde_json::from_value(applied["result"]["settlementResultSnapshot"].clone())?;
        let result = decode_termination_settlement_result_binary(&applied_result_snapshot)?;
        assert_eq!(result.status(), TerminationSettlementStatusV1::Applied);
        let applied_hash = applied["stateHash"]
            .as_str()
            .ok_or("applied state hash is missing")?
            .to_owned();

        let mut replay = request.clone();
        replay["expectedSequence"] = json!(sequence + 1);
        let replayed = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
            &replay.to_string(),
        )?;
        assert_eq!(replayed["status"], "REPLAYED", "{replayed}");
        assert_eq!(replayed["sequence"], sequence + 1, "{replayed}");
        assert_eq!(replayed["stateHash"], applied_hash, "{replayed}");
        assert_eq!(
            replayed["result"]["ledgerTransactionSnapshot"],
            applied["result"]["ledgerTransactionSnapshot"]
        );
        let replayed_result_snapshot: Vec<u8> =
            serde_json::from_value(replayed["result"]["settlementResultSnapshot"].clone())?;
        let replayed_result =
            decode_termination_settlement_result_binary(&replayed_result_snapshot)?;
        assert_eq!(
            replayed_result.status(),
            TerminationSettlementStatusV1::Replayed
        );

        let mut conflict = request.clone();
        conflict["expectedSequence"] = json!(sequence + 1);
        conflict["instrumentId"] = json!("eq.conflict");
        let conflicted = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
            &conflict.to_string(),
        )?;
        assert_eq!(conflicted["status"], "CONFLICT", "{conflicted}");
        assert_eq!(conflicted["sequence"], sequence + 1, "{conflicted}");
        assert_eq!(conflicted["stateHash"], applied_hash, "{conflicted}");
        assert_preserved(handle, sequence + 1, &applied_hash)?;
        Ok(())
    }

    #[test]
    fn automated_npc_termination_defers_without_advancing_and_rejects_stale_fences(
    ) -> Result<(), Box<dyn Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (handle, instrument_id, _) = bootstrap_company_market_handle()?;
        setup_delist_pending(handle)?;
        let (sequence, hash) = observation(handle)?;
        let request = json!({
            "schemaVersion": 1,
            "expectedGeneration": GENERATION,
            "expectedSequence": sequence,
            "accountId": ACCOUNT,
            "instrumentId": instrument_id,
            "idempotencyKey": "automated-termination-deferred"
        });
        let deferred = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
            &request.to_string(),
        )?;
        assert_eq!(deferred["status"], "DEFERRED", "{deferred}");
        assert_eq!(deferred["result"]["reasonCode"], "NO_LIQUIDITY");
        assert_eq!(deferred["sequence"], sequence, "{deferred}");
        assert_eq!(deferred["stateHash"], hash, "{deferred}");

        let mut stale_sequence = request.clone();
        stale_sequence["expectedSequence"] = json!(sequence + 1);
        let stale = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
            &stale_sequence.to_string(),
        )?;
        assert_eq!(stale["status"], "ERROR", "{stale}");
        assert_eq!(stale["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");
        assert_preserved(handle, sequence, &hash)?;

        let invalid = json!({
            "schemaVersion": 1,
            "expectedGeneration": GENERATION,
            "expectedSequence": sequence,
            "accountId": ACCOUNT,
            "instrumentId": instrument_id,
            "idempotencyKey": "automated termination with space"
        });
        let rejected = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
            &invalid.to_string(),
        )?;
        assert_eq!(rejected["status"], "ERROR", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], DIAG_REQUEST);
        assert_preserved(handle, sequence, &hash)?;
        Ok(())
    }
}
