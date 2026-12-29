//! 运行时、结算与账本契约的无状态 ABI156 聚合校验和投影。
//!
//! 职责：统一完成宿主值对象的范围校验、规范排序、金额算术、配置哈希和开盘包摘要，
//! 让所有调用方共用同一套 Rust 权威规则；不读取 live handle、游戏 API、存档或 UI 状态。
//! 边界：每个请求只返回对应操作已校验字段或派生值，宿主层仅做不可变 DTO 映射。

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_application::{
    terminal_trading_settings_configuration_hash_v1, MarketRuntimeConfigurationV1,
};
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::{hash_market_day_open_bundle_lanes_v1, MarketDayOpenBundleLaneEvidenceV1};
use sxb_settlement::{
    derived_id, exact_candidate_key_v1, postings_hash_v1, sample_window_hash_v1,
    termination_batch_identity_hash_fields_v1, CompanyTerminationEventV1,
    TerminationClosingPriceHistoryStatusV1, TerminationClosingPriceHistoryV1,
    TerminationClosingPriceSnapshotV1, TerminationExecutionBatchStatusV1,
    TerminationExecutionBatchV1, TerminationExecutionPlanRefV1, TerminationExecutionPlanStatusV1,
    TerminationExecutionPlanV1, TerminationExecutionQueueV1, TerminationFeePolicyV1,
    TerminationKindV1, TerminationLiquidityQuoteStatusV1, TerminationLiquidityQuoteV1,
    TerminationMedianRuleV1, TerminationPlanScopeKindV1, TerminationPriceFallbackV1,
    TerminationPriceReasonCodeV1, TerminationPriceRecordV1, TerminationPriceSampleStatusV1,
    TerminationPriceSampleV1, TerminationPriceStatusV1, TerminationQueueStatusV1,
    TerminationReferenceBasisV1, TerminationReferencePricePolicyV1,
    TerminationSettlementCashflowV1, TerminationSettlementCommandV1, TerminationSettlementModeV1,
    TerminationSettlementReasonCodeV1, TerminationSettlementResultV1,
    TerminationSettlementStatusV1, TerminationValueKindV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm, MAX_PRICE_RAW};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_SCHEMA: &str = "SXB-CONTRACT-CLOSURE-SCHEMA";
const DIAGNOSTIC_INVALID: &str = "SXB-CONTRACT-CLOSURE-INVALID";
const DIAGNOSTIC_MONEY_OVERFLOW: &str = "SXB-CONTRACT-MONEY-OVERFLOW";

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct Request {
    pub(super) schema_version: u32,
    pub(super) action: RequestBody,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(tag = "tag")]
#[allow(clippy::large_enum_variant)] // 单次请求只构造一个变体，内联字段保持生成式闭包协议形状。
pub(super) enum RequestBody {
    Money {
        request: MoneyRequest,
    },
    LedgerPosting {
        request: LedgerPostingRequest,
    },
    LedgerPostingCompare {
        request: LedgerPostingCompareRequest,
    },
    LedgerTransaction {
        request: LedgerTransactionRequest,
    },
    MarketRuntimeConfiguration {
        request: MarketRuntimeConfigurationRequest,
    },
    TerminalTradingSettings {
        request: TerminalTradingSettingsRequest,
    },
    MarketDayOpenBundle {
        request: MarketDayOpenBundleRequest,
    },
    ComparePriceSample {
        request: ComparePriceSampleRequest,
    },
    SortIdentifiers {
        request: SortIdentifiersRequest,
    },
    ClosingPriceHistory {
        request: ClosingPriceHistoryRequest,
    },
    ReferencePricePolicy {
        request: ReferencePricePolicyRequest,
    },
    SampleWindowHash {
        request: SampleWindowHashRequest,
    },
    ExactCandidateKey {
        request: ExactCandidateKeyRequest,
    },
    PriceRecord {
        request: PriceRecordRequest,
    },
    PriceSample {
        request: PriceSampleData,
    },
    FeePolicy {
        request: FeePolicyRequest,
    },
    ExecutionPlan {
        request: ExecutionPlanRequest,
    },
    ExecutionPlanHash {
        request: ExecutionPlanHashRequest,
    },
    ExecutionQueue {
        request: ExecutionQueueRequest,
    },
    ExecutionQueueHash {
        request: ExecutionQueueHashRequest,
    },
    ExecutionBatch {
        request: ExecutionBatchRequest,
    },
    ExecutionBatchHash {
        request: ExecutionBatchHashRequest,
    },
    PostingsHash {
        request: PostingsHashRequest,
    },
    Cashflow {
        request: CashflowRequest,
    },
    CashflowHash {
        request: CashflowHashRequest,
    },
    SettlementCommand {
        request: SettlementCommandRequest,
    },
    SettlementResultHash {
        request: SettlementResultHashRequest,
    },
    LiquidityQuote {
        request: LiquidityQuoteRequest,
    },
    QuoteUsable {
        request: QuoteUsableRequest,
    },
    BatchIdentityHash {
        request: BatchIdentityHashRequest,
    },
    DerivedId {
        request: DerivedIdRequest,
    },
    TerminationEvent {
        request: TerminationEventRequest,
    },
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Response {
    pub(super) schema_version: u32,
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) result: ResponseBody,
}

#[derive(Clone, Debug, Serialize)]
#[serde(tag = "tag")]
pub(super) enum ResponseBody {
    Money {
        response: MoneyResponse,
    },
    LedgerPosting {
        response: LedgerPostingResponse,
    },
    Scalar {
        response: ScalarResponse,
    },
    Hash {
        response: HashResponse,
    },
    LedgerTransaction {
        response: LedgerTransactionResponse,
    },
    MarketDayOpenBundle {
        response: MarketDayOpenBundleResponse,
    },
    StringList {
        response: StringListResponse,
    },
    ClosingPriceHistory {
        response: ClosingPriceHistoryResponse,
    },
    PriceRecord {
        response: PriceRecordResponse,
    },
    PriceSample {
        response: PriceSampleData,
    },
    Cashflow {
        response: CashflowResponse,
    },
    Error {},
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct MoneyRequest {
    pub(super) operation: String,
    pub(super) left_minor_units: i64,
    pub(super) right_minor_units: i64,
    pub(super) credits: i64,
    pub(super) factor: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct MoneyResponse {
    pub(super) minor_units: i64,
    pub(super) text: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LedgerPostingRequest {
    pub(super) account_code: String,
    pub(super) debit_minor_units: i64,
    pub(super) credit_minor_units: i64,
    pub(super) instrument_id: Option<String>,
    pub(super) quantity: Option<i64>,
    pub(super) termination_batch_identity_hash: Option<String>,
    pub(super) settlement_cashflow_version: Option<i32>,
    pub(super) memo_key: Option<String>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct LedgerPostingResponse {
    pub(super) account_code: String,
    pub(super) debit_minor_units: i64,
    pub(super) credit_minor_units: i64,
    pub(super) instrument_id: Option<String>,
    pub(super) quantity: Option<i64>,
    pub(super) termination_batch_identity_hash: Option<String>,
    pub(super) settlement_cashflow_version: Option<i32>,
    pub(super) memo_key: Option<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LedgerPostingCompareRequest {
    pub(super) left: LedgerPostingRequest,
    pub(super) right: LedgerPostingRequest,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LedgerTransactionRequest {
    pub(super) transaction_id: String,
    pub(super) account_id: String,
    pub(super) idempotency_key: String,
    pub(super) tick: i64,
    pub(super) kind: String,
    pub(super) status: String,
    pub(super) source_event_id: Option<String>,
    pub(super) source_business_key: Option<String>,
    pub(super) termination_batch_identity_hash: Option<String>,
    pub(super) settlement_cashflow_version: Option<i32>,
    pub(super) postings: Vec<LedgerPostingRequest>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct LedgerTransactionResponse {
    pub(super) postings: Vec<LedgerPostingResponse>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct MarketRuntimeConfigurationRequest {
    pub(super) primary_instrument_id: String,
    pub(super) multi_instrument_enabled: bool,
    pub(super) maximum_instrument_count: i64,
    pub(super) synchronized_clock_required: bool,
    pub(super) dynamic_instrument_registration_enabled: bool,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminalTradingSettingsRequest {
    pub(super) wallet_deposit_credits: i64,
    pub(super) wallet_withdrawal_credits: i64,
    pub(super) primary_order_quantity: i64,
    pub(super) secondary_order_quantity: i64,
    pub(super) margin_long_enabled: bool,
    pub(super) short_selling_enabled: bool,
    pub(super) maximum_margin_leverage_half_units: i64,
    pub(super) default_time_in_force: String,
    pub(super) stop_trigger_discount_minor_units: i64,
    pub(super) stop_protection_minor_units: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct MarketDayOpenBundleRequest {
    pub(super) day_id: i64,
    pub(super) lanes: Vec<MarketDayOpenBundleLaneRequest>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct MarketDayOpenBundleLaneRequest {
    pub(super) instrument_id: String,
    pub(super) generation_id: String,
    pub(super) snapshot_instrument_id: String,
    pub(super) snapshot_day_id: i64,
    pub(super) snapshot_tick: i64,
    pub(super) snapshot_daily_player_consumed_units: i64,
    pub(super) day_state_instrument_id: String,
    pub(super) day_state_day_id: i64,
    pub(super) day_state_tick_cursor: i64,
    pub(super) day_state_daily_player_consumed_units: i64,
    pub(super) day_state_tick_consumed_units: Vec<i64>,
    pub(super) snapshot_hash: String,
    pub(super) day_state_hash: String,
    pub(super) impact_state_hash: String,
    pub(super) instrument_status: String,
    pub(super) availability: String,
    pub(super) executable_price_raw: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct MarketDayOpenBundleResponse {
    pub(super) instrument_ids: Vec<String>,
    pub(super) bundle_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ComparePriceSampleRequest {
    pub(super) left_day_id: i64,
    pub(super) left_tick: i64,
    pub(super) right_day_id: i64,
    pub(super) right_tick: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SortIdentifiersRequest {
    pub(super) identifiers: Vec<String>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ScalarResponse {
    pub(super) value: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HashResponse {
    pub(super) value: String,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct StringListResponse {
    pub(super) values: Vec<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ClosingPriceSampleData {
    pub(super) snapshot_id: String,
    pub(super) instrument_id: String,
    pub(super) game_day: i64,
    pub(super) official_close_raw: i64,
    pub(super) committed_tick: i64,
    pub(super) state_version: i64,
    pub(super) source_hash: String,
    pub(super) certified: bool,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ClosingPriceHistoryRequest {
    pub(super) instrument_id: String,
    pub(super) through_game_day: i64,
    pub(super) status: String,
    pub(super) samples: Vec<ClosingPriceSampleData>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ClosingPriceHistoryResponse {
    pub(super) history_hash: String,
    pub(super) samples: Vec<ClosingPriceSampleData>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ReferencePricePolicyRequest {
    pub(super) policy_id: String,
    pub(super) policy_version: i32,
    pub(super) termination_kind: String,
    pub(super) value_kind: String,
    pub(super) target_window_days: i32,
    pub(super) minimum_certified_days: i32,
    pub(super) max_latest_snapshot_age_days: i32,
    pub(super) max_deferred_collection_days: i32,
    pub(super) median_rule: String,
    pub(super) price_quantum_raw: i64,
    pub(super) fallback: String,
    pub(super) algorithm_version: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct PriceSampleData {
    pub(super) snapshot_id: String,
    pub(super) game_day: i64,
    pub(super) raw_value_raw: i64,
    pub(super) adjusted_value_raw: i64,
    pub(super) effective_weight_ppm: i64,
    pub(super) source_hash: String,
    pub(super) certification_status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SampleWindowHashRequest {
    pub(super) samples: Vec<PriceSampleData>,
    pub(super) collection_end_game_day: i64,
    pub(super) policy: ReferencePricePolicyRequest,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExactCandidateKeyRequest {
    pub(super) record_series_id: String,
    pub(super) collection_end_game_day: i64,
    pub(super) sample_window_hash: String,
    pub(super) policy_hash: String,
    pub(super) policy_version: i32,
    pub(super) algorithm_version: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct PriceRecordRequest {
    pub(super) record_series_id: String,
    pub(super) record_version: i32,
    pub(super) record_id: String,
    pub(super) idempotency_key: String,
    pub(super) instrument_id: String,
    pub(super) termination_event_id: String,
    pub(super) termination_kind: String,
    pub(super) value_kind: String,
    pub(super) game_day: i64,
    pub(super) collection_end_game_day: i64,
    pub(super) target_window_days: i32,
    pub(super) minimum_certified_days: i32,
    pub(super) max_latest_snapshot_age_days: i32,
    pub(super) max_deferred_collection_days: i32,
    pub(super) price_quantum_raw: i64,
    pub(super) policy_id: String,
    pub(super) policy_version: i32,
    pub(super) policy_hash: String,
    pub(super) algorithm_version: String,
    pub(super) median_rule: String,
    pub(super) selected_samples: Vec<PriceSampleData>,
    pub(super) sample_window_hash: String,
    pub(super) certified_median_raw: Option<i64>,
    pub(super) reference_basis: Option<String>,
    pub(super) state_generation: i64,
    pub(super) status: String,
    pub(super) reason_code: String,
    pub(super) supersedes_record_id: Option<String>,
    pub(super) created_tick: i64,
    pub(super) certified_tick: Option<i64>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PriceRecordResponse {
    pub(super) record_hash: String,
    pub(super) selected_samples: Vec<PriceSampleData>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct FeePolicyRequest {
    pub(super) fee_policy_id: String,
    pub(super) fee_policy_version: i32,
    pub(super) settlement_fee_rate_ppm: i64,
    pub(super) fixed_fee_minor_units: i64,
    pub(super) explicit_termination_haircut_minor_units: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct PlanRefRequest {
    pub(super) plan_id: String,
    pub(super) plan_hash: String,
    pub(super) termination_event_id: String,
    pub(super) termination_price_record_id: String,
    pub(super) record_hash: String,
    pub(super) instrument_id: String,
    pub(super) termination_kind: String,
    pub(super) game_day: i64,
    pub(super) state_generation: i64,
    pub(super) settlement_mode: String,
    pub(super) fee_policy_version: i32,
    pub(super) status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExecutionPlanRequest {
    pub(super) plan_id: String,
    pub(super) idempotency_key: String,
    pub(super) plan_policy_version: i32,
    pub(super) record: PriceRecordRequest,
    pub(super) fee_policy: FeePolicyRequest,
    pub(super) settlement_budget_policy_id: String,
    pub(super) settlement_queue_policy_version: i32,
    pub(super) settlement_budget_policy_hash: String,
    pub(super) issued_tick: i64,
    pub(super) state_generation: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExecutionPlanHashRequest {
    pub(super) plan_schema_version: i32,
    pub(super) canonical_encoding_version: i32,
    pub(super) plan_id: String,
    pub(super) idempotency_key: String,
    pub(super) plan_policy_version: i32,
    pub(super) termination_event_id: String,
    pub(super) termination_price_record_id: String,
    pub(super) record_series_id: String,
    pub(super) record_version: i32,
    pub(super) record_hash: String,
    pub(super) instrument_id: String,
    pub(super) scope_kind: String,
    pub(super) scope_id: String,
    pub(super) termination_kind: String,
    pub(super) game_day: i64,
    pub(super) settlement_mode: String,
    pub(super) fee_policy_id: String,
    pub(super) fee_policy_version: i32,
    pub(super) fee_policy_hash: String,
    pub(super) settlement_fee_rate_ppm: i64,
    pub(super) fixed_fee_minor_units: i64,
    pub(super) explicit_termination_haircut_minor_units: i64,
    pub(super) settlement_budget_policy_id: String,
    pub(super) settlement_queue_policy_version: i32,
    pub(super) settlement_budget_policy_hash: String,
    pub(super) issued_tick: i64,
    pub(super) state_generation: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExecutionQueueRequest {
    pub(super) queue_id: String,
    pub(super) plan: PlanRefRequest,
    pub(super) account_id: String,
    pub(super) record: PriceRecordRequest,
    pub(super) last_quote_state_generation: i64,
    pub(super) last_committed_state_generation: i64,
    pub(super) pre_settlement_remaining_units: i64,
    pub(super) settled_quantity_units: i64,
    pub(super) remaining_quantity_units: i64,
    pub(super) next_batch_sequence: i32,
    pub(super) last_committed_batch_sequence: i32,
    pub(super) last_quote_id: Option<String>,
    pub(super) status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExecutionQueueHashRequest {
    pub(super) queue_id: String,
    pub(super) plan_id: String,
    pub(super) plan_hash: String,
    pub(super) account_id: String,
    pub(super) price_record_id: String,
    pub(super) record_series_id: String,
    pub(super) record_version: i32,
    pub(super) record_hash: String,
    pub(super) game_day: i64,
    pub(super) collection_end_game_day: i64,
    pub(super) sample_window_hash: String,
    pub(super) record_state_generation: i64,
    pub(super) last_quote_state_generation: i64,
    pub(super) last_committed_state_generation: i64,
    pub(super) pre_settlement_remaining_units: i64,
    pub(super) settled_quantity_units: i64,
    pub(super) remaining_quantity_units: i64,
    pub(super) next_batch_sequence: i32,
    pub(super) last_committed_batch_sequence: i32,
    pub(super) last_quote_id: Option<String>,
    pub(super) status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LiquidityQuoteRequest {
    pub(super) quote_id: String,
    pub(super) idempotency_key: String,
    pub(super) plan_id: String,
    pub(super) plan_hash: String,
    pub(super) account_id: String,
    pub(super) instrument_id: String,
    pub(super) termination_event_id: String,
    pub(super) termination_event_hash: String,
    pub(super) termination_price_record_id: String,
    pub(super) record_series_id: String,
    pub(super) record_version: i32,
    pub(super) record_hash: String,
    pub(super) game_day: i64,
    pub(super) collection_end_game_day: i64,
    pub(super) sample_window_hash: String,
    pub(super) record_state_generation: i64,
    pub(super) settlement_game_day: i64,
    pub(super) state_generation: i64,
    pub(super) market_evidence_hash: String,
    pub(super) notional_budget_minor_units: i64,
    pub(super) remaining_daily_notional_minor_units: i64,
    pub(super) fee_policy_hash: String,
    pub(super) fee_policy_version: i32,
    pub(super) settlement_fee_rate_ppm: i64,
    pub(super) fixed_fee_minor_units: i64,
    pub(super) explicit_termination_haircut_minor_units: i64,
    pub(super) settlement_mode: String,
    pub(super) budget_policy_version: i32,
    pub(super) budget_policy_hash: String,
    pub(super) liquidity_policy_version: i32,
    pub(super) liquidity_policy_hash: String,
    pub(super) expires_at_tick: i64,
    pub(super) status: String,
    pub(super) reason_code: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct QuoteUsableRequest {
    pub(super) status: String,
    pub(super) expires_at_tick: i64,
    pub(super) tick: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExecutionBatchRequest {
    pub(super) batch_id: String,
    pub(super) plan: PlanRefRequest,
    pub(super) quote: LiquidityQuoteRequest,
    pub(super) account_id: String,
    pub(super) batch_sequence: i32,
    pub(super) settlement_game_day: i64,
    pub(super) state_generation: i64,
    pub(super) market_evidence_hash: String,
    pub(super) termination_batch_identity_hash: String,
    pub(super) batch_quantity_units: i64,
    pub(super) batch_notional_minor_units: i64,
    pub(super) reference_price_raw: i64,
    pub(super) cashflow_version: i32,
    pub(super) cashflow_payload_hash: String,
    pub(super) settlement_cashflow_id: String,
    pub(super) ledger_transaction_id: String,
    pub(super) idempotency_key: String,
    pub(super) status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ExecutionBatchHashRequest {
    pub(super) batch_id: String,
    pub(super) plan_id: String,
    pub(super) plan_hash: String,
    pub(super) quote_id: String,
    pub(super) quote_hash: String,
    pub(super) account_id: String,
    pub(super) batch_sequence: i32,
    pub(super) settlement_game_day: i64,
    pub(super) state_generation: i64,
    pub(super) market_evidence_hash: String,
    pub(super) termination_batch_identity_hash: String,
    pub(super) batch_quantity_units: i64,
    pub(super) batch_notional_minor_units: i64,
    pub(super) reference_price_raw: i64,
    pub(super) cashflow_version: i32,
    pub(super) cashflow_payload_hash: String,
    pub(super) settlement_cashflow_id: String,
    pub(super) ledger_transaction_id: String,
    pub(super) idempotency_key: String,
    pub(super) status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct PostingsHashRequest {
    pub(super) postings: Vec<LedgerPostingRequest>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CashflowRequest {
    pub(super) cashflow_id: String,
    pub(super) idempotency_key: String,
    pub(super) termination_batch_identity_hash: String,
    pub(super) plan: PlanRefRequest,
    pub(super) record: PriceRecordRequest,
    pub(super) quote: LiquidityQuoteRequest,
    pub(super) account_id: String,
    pub(super) batch_sequence: i32,
    pub(super) cashflow_version: i32,
    pub(super) settlement_game_day: i64,
    pub(super) state_generation: i64,
    pub(super) settled_quantity_units: i64,
    pub(super) reference_price_raw: i64,
    pub(super) gross_notional_minor_units: i64,
    pub(super) explicit_haircut_minor_units: i64,
    pub(super) gross_cashflow_minor_units: i64,
    pub(super) carrying_amount_minor_units: i64,
    pub(super) termination_fee_minor_units: i64,
    pub(super) cash_decrease_minor_units: i64,
    pub(super) debt_increase_minor_units: i64,
    pub(super) before_position_version: i64,
    pub(super) before_position_hash: String,
    pub(super) after_position_version: i64,
    pub(super) after_position_hash: String,
    pub(super) ledger_transaction: LedgerTransactionRequest,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CashflowResponse {
    pub(super) net_cashflow_minor_units: i64,
    pub(super) cash_increase_minor_units: i64,
    pub(super) realized_pnl_minor_units: i64,
    pub(super) postings_hash: String,
    pub(super) cashflow_payload_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CashflowHashRequest {
    pub(super) cashflow_schema_version: i32,
    pub(super) identity_schema_version: i32,
    pub(super) cashflow_id: String,
    pub(super) idempotency_key: String,
    pub(super) termination_batch_identity_hash: String,
    pub(super) plan_id: String,
    pub(super) plan_hash: String,
    pub(super) quote_id: String,
    pub(super) quote_hash: String,
    pub(super) account_id: String,
    pub(super) batch_sequence: i32,
    pub(super) cashflow_version: i32,
    pub(super) termination_price_record_id: String,
    pub(super) record_series_id: String,
    pub(super) record_version: i32,
    pub(super) record_hash: String,
    pub(super) game_day: i64,
    pub(super) collection_end_game_day: i64,
    pub(super) sample_window_hash: String,
    pub(super) record_state_generation: i64,
    pub(super) settlement_game_day: i64,
    pub(super) state_generation: i64,
    pub(super) instrument_id: String,
    pub(super) settled_quantity_units: i64,
    pub(super) reference_price_raw: i64,
    pub(super) gross_notional_minor_units: i64,
    pub(super) explicit_haircut_minor_units: i64,
    pub(super) gross_cashflow_minor_units: i64,
    pub(super) carrying_amount_minor_units: i64,
    pub(super) termination_fee_minor_units: i64,
    pub(super) net_cashflow_minor_units: i64,
    pub(super) cash_increase_minor_units: i64,
    pub(super) cash_decrease_minor_units: i64,
    pub(super) debt_increase_minor_units: i64,
    pub(super) realized_pnl_minor_units: i64,
    pub(super) before_position_version: i64,
    pub(super) before_position_hash: String,
    pub(super) after_position_version: i64,
    pub(super) after_position_hash: String,
    pub(super) ledger_transaction_id: String,
    pub(super) postings_hash: String,
    pub(super) status: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SettlementCommandRequest {
    pub(super) idempotency_key: String,
    pub(super) account_id: String,
    pub(super) company_id: String,
    pub(super) instrument_id: String,
    pub(super) plan_id: String,
    pub(super) quote_id: String,
    pub(super) quote_hash: String,
    pub(super) expected_company_state_hash: String,
    pub(super) expected_market_evidence_hash: String,
    pub(super) expected_generation_id: String,
    pub(super) settlement_game_day: i64,
    pub(super) state_generation: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SettlementResultHashRequest {
    pub(super) status: String,
    pub(super) batch_id: Option<String>,
    pub(super) cashflow_id: Option<String>,
    pub(super) queue_id: Option<String>,
    pub(super) reason_code: Option<String>,
    pub(super) recovery_evidence: Option<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct BatchIdentityHashRequest {
    pub(super) plan: PlanRefRequest,
    pub(super) record_id: String,
    pub(super) record_series_id: String,
    pub(super) record_version: i32,
    pub(super) record_hash: String,
    pub(super) game_day: i64,
    pub(super) collection_end_game_day: i64,
    pub(super) sample_window_hash: String,
    pub(super) record_state_generation: i64,
    pub(super) account_id: String,
    pub(super) batch_sequence: i32,
    pub(super) market_evidence_hash: String,
    pub(super) state_generation: i64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct DerivedIdRequest {
    pub(super) domain: String,
    pub(super) canonical_input: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct TerminationEventRequest {
    pub(super) event_id: String,
    pub(super) idempotency_key: String,
    pub(super) company_id: String,
    pub(super) instrument_id: String,
    pub(super) kind: String,
    pub(super) game_day: i64,
    pub(super) company_state_hash: String,
    pub(super) source_evidence_hash: String,
    pub(super) fee_policy_hash: String,
    pub(super) termination_fee_minor_units: i64,
    pub(super) event_hash: String,
}

pub(crate) fn project_typed(request: Request) -> Response {
    if request.schema_version != SCHEMA_VERSION {
        return Response::invalid(DIAGNOSTIC_SCHEMA);
    }
    match apply(request.action) {
        Ok(result) => Response::projected(result),
        Err(CloseFailure::MoneyOverflow) => Response::invalid(DIAGNOSTIC_MONEY_OVERFLOW),
        Err(CloseFailure::Invalid) => Response::invalid(DIAGNOSTIC_INVALID),
    }
}

impl Response {
    fn projected(result: ResponseBody) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            result,
        }
    }

    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            result: ResponseBody::Error {},
        }
    }
}

enum CloseFailure {
    Invalid,
    MoneyOverflow,
}

fn apply(action: RequestBody) -> Result<ResponseBody, CloseFailure> {
    match action {
        RequestBody::Money { request } => Ok(ResponseBody::Money {
            response: apply_money(request)?,
        }),
        RequestBody::LedgerPosting { request } => {
            let posting = decode_posting(&request)?;
            Ok(ResponseBody::LedgerPosting {
                response: encode_posting(&posting),
            })
        }
        RequestBody::LedgerPostingCompare { request } => {
            let left = decode_posting(&request.left)?;
            let right = decode_posting(&request.right)?;
            Ok(ResponseBody::Scalar {
                response: ScalarResponse {
                    value: i64::from(ordering_value(left.cmp(&right))),
                },
            })
        }
        RequestBody::LedgerTransaction { request } => {
            let transaction = decode_transaction(request)?;
            Ok(ResponseBody::LedgerTransaction {
                response: LedgerTransactionResponse {
                    postings: transaction.postings().iter().map(encode_posting).collect(),
                },
            })
        }
        RequestBody::MarketRuntimeConfiguration { request } => {
            let maximum = u32::try_from(request.maximum_instrument_count)
                .map_err(|_| CloseFailure::Invalid)?;
            let configuration = MarketRuntimeConfigurationV1::new(
                request.primary_instrument_id,
                request.multi_instrument_enabled,
                maximum,
                request.synchronized_clock_required,
                request.dynamic_instrument_registration_enabled,
            )
            .map_err(|_| CloseFailure::Invalid)?;
            Ok(ResponseBody::Hash {
                response: HashResponse {
                    value: configuration.configuration_hash().to_owned(),
                },
            })
        }
        RequestBody::TerminalTradingSettings { request } => {
            let hash = terminal_trading_settings_configuration_hash_v1(
                request.wallet_deposit_credits,
                request.wallet_withdrawal_credits,
                request.primary_order_quantity,
                request.secondary_order_quantity,
                request.margin_long_enabled,
                request.short_selling_enabled,
                request.maximum_margin_leverage_half_units,
                &request.default_time_in_force,
                request.stop_trigger_discount_minor_units,
                request.stop_protection_minor_units,
            )
            .map_err(|_| CloseFailure::Invalid)?;
            Ok(ResponseBody::Hash {
                response: HashResponse { value: hash },
            })
        }
        RequestBody::MarketDayOpenBundle { request } => Ok(ResponseBody::MarketDayOpenBundle {
            response: apply_day_open_bundle(request)?,
        }),
        RequestBody::ComparePriceSample { request } => {
            let order = ordering_value(
                request
                    .left_day_id
                    .cmp(&request.right_day_id)
                    .then_with(|| request.left_tick.cmp(&request.right_tick)),
            );
            Ok(ResponseBody::Scalar {
                response: ScalarResponse {
                    value: i64::from(order),
                },
            })
        }
        RequestBody::SortIdentifiers { request } => {
            let mut values = request.identifiers;
            for value in &values {
                require_identifier(value, 128)?;
            }
            values.sort();
            if values.windows(2).any(|pair| pair[0] == pair[1]) {
                return Err(CloseFailure::Invalid);
            }
            Ok(ResponseBody::StringList {
                response: StringListResponse { values },
            })
        }
        RequestBody::ClosingPriceHistory { request } => {
            let history = decode_closing_price_history(request)?;
            Ok(ResponseBody::ClosingPriceHistory {
                response: ClosingPriceHistoryResponse {
                    history_hash: history.history_hash().to_owned(),
                    samples: history
                        .samples()
                        .iter()
                        .map(encode_closing_price_sample)
                        .collect(),
                },
            })
        }
        RequestBody::ReferencePricePolicy { request } => {
            let policy = decode_reference_price_policy(request)?;
            Ok(hash_response(
                policy.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::SampleWindowHash { request } => {
            let samples = request
                .samples
                .iter()
                .map(decode_price_sample)
                .collect::<Result<Vec<_>, _>>()?;
            let end_day = non_negative_u64(request.collection_end_game_day)?;
            let policy = decode_reference_price_policy(request.policy)?;
            Ok(hash_response(
                sample_window_hash_v1(&samples, end_day, &policy).map_err(map_settlement)?,
            ))
        }
        RequestBody::ExactCandidateKey { request } => {
            let version = positive_u32(request.policy_version)?;
            let day = non_negative_u64(request.collection_end_game_day)?;
            Ok(hash_response(
                exact_candidate_key_v1(
                    &request.record_series_id,
                    day,
                    &request.sample_window_hash,
                    &request.policy_hash,
                    version,
                    &request.algorithm_version,
                )
                .map_err(map_settlement)?,
            ))
        }
        RequestBody::PriceRecord { request } => {
            let record = decode_price_record(request)?;
            Ok(ResponseBody::PriceRecord {
                response: PriceRecordResponse {
                    record_hash: record.recompute_hash().map_err(map_settlement)?,
                    selected_samples: record
                        .selected_samples()
                        .iter()
                        .map(encode_price_sample)
                        .collect(),
                },
            })
        }
        RequestBody::PriceSample { request } => {
            let sample = decode_price_sample(&request)?;
            Ok(ResponseBody::PriceSample {
                response: encode_price_sample(&sample),
            })
        }
        RequestBody::FeePolicy { request } => {
            let policy = decode_fee_policy(request)?;
            Ok(hash_response(
                policy.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::ExecutionPlan { request } => {
            let record = decode_price_record(request.record)?;
            let fee_policy = decode_fee_policy(request.fee_policy)?;
            let policy_version = positive_u32(request.plan_policy_version)?;
            let queue_version = positive_u32(request.settlement_queue_policy_version)?;
            let plan = TerminationExecutionPlanV1::new(
                request.plan_id,
                request.idempotency_key,
                policy_version,
                &record,
                &fee_policy,
                request.settlement_budget_policy_id,
                queue_version,
                request.settlement_budget_policy_hash,
                non_negative_u64(request.issued_tick)?,
                non_negative_u64(request.state_generation)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(
                plan.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::ExecutionPlanHash { request } => {
            let hash = TerminationExecutionPlanV1::recompute_hash_from_fields(
                positive_u32(request.plan_schema_version)?,
                positive_u32(request.canonical_encoding_version)?,
                request.plan_id,
                request.idempotency_key,
                positive_u32(request.plan_policy_version)?,
                request.termination_event_id,
                request.termination_price_record_id,
                request.record_series_id,
                positive_u32(request.record_version)?,
                request.record_hash,
                request.instrument_id,
                parse_plan_scope(&request.scope_kind)?,
                request.scope_id,
                parse_termination_kind(&request.termination_kind)?,
                non_negative_u64(request.game_day)?,
                parse_settlement_mode(&request.settlement_mode)?,
                request.fee_policy_id,
                positive_u32(request.fee_policy_version)?,
                request.fee_policy_hash,
                RatePpm::from_ppm(request.settlement_fee_rate_ppm)
                    .map_err(|_| CloseFailure::Invalid)?,
                Money::from_minor_units(request.fixed_fee_minor_units),
                RateBps::from_minor_units(request.explicit_termination_haircut_minor_units)
                    .map_err(|_| CloseFailure::Invalid)?,
                request.settlement_budget_policy_id,
                positive_u32(request.settlement_queue_policy_version)?,
                request.settlement_budget_policy_hash,
                non_negative_u64(request.issued_tick)?,
                non_negative_u64(request.state_generation)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(hash))
        }
        RequestBody::ExecutionQueue { request } => {
            let plan = decode_plan_ref(request.plan)?;
            let record = decode_price_record(request.record)?;
            let queue = TerminationExecutionQueueV1::new(
                request.queue_id,
                plan,
                request.account_id,
                &record,
                non_negative_u64(request.last_quote_state_generation)?,
                non_negative_u64(request.last_committed_state_generation)?,
                decode_quantity(request.pre_settlement_remaining_units)?,
                decode_quantity(request.settled_quantity_units)?,
                decode_quantity(request.remaining_quantity_units)?,
                positive_u32(request.next_batch_sequence)?,
                non_negative_u32(request.last_committed_batch_sequence)?,
                request.last_quote_id,
                parse_queue_status(&request.status)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(
                queue.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::ExecutionQueueHash { request } => {
            let hash = TerminationExecutionQueueV1::recompute_hash_from_fields(
                request.queue_id,
                request.plan_id,
                request.plan_hash,
                request.account_id,
                request.price_record_id,
                request.record_series_id,
                positive_u32(request.record_version)?,
                request.record_hash,
                non_negative_u64(request.game_day)?,
                non_negative_u64(request.collection_end_game_day)?,
                request.sample_window_hash,
                non_negative_u64(request.record_state_generation)?,
                non_negative_u64(request.last_quote_state_generation)?,
                non_negative_u64(request.last_committed_state_generation)?,
                request.pre_settlement_remaining_units,
                request.settled_quantity_units,
                request.remaining_quantity_units,
                positive_u32(request.next_batch_sequence)?,
                non_negative_u32(request.last_committed_batch_sequence)?,
                request.last_quote_id,
                parse_queue_status(&request.status)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(hash))
        }
        RequestBody::ExecutionBatch { request } => {
            let plan = decode_plan_ref(request.plan)?;
            let quote = decode_liquidity_quote(request.quote)?;
            let quote_ref = sxb_settlement::TerminationBatchQuoteRefV1::from_quote(&quote)
                .map_err(map_settlement)?;
            let batch = TerminationExecutionBatchV1::new(
                request.batch_id,
                plan,
                quote_ref,
                request.account_id,
                positive_u32(request.batch_sequence)?,
                non_negative_u64(request.settlement_game_day)?,
                non_negative_u64(request.state_generation)?,
                request.market_evidence_hash,
                request.termination_batch_identity_hash,
                decode_quantity(request.batch_quantity_units)?,
                Money::from_minor_units(request.batch_notional_minor_units),
                decode_price(request.reference_price_raw)?,
                positive_u32(request.cashflow_version)?,
                request.cashflow_payload_hash,
                request.settlement_cashflow_id,
                request.ledger_transaction_id,
                request.idempotency_key,
                parse_batch_status(&request.status)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(
                batch.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::ExecutionBatchHash { request } => {
            let hash = TerminationExecutionBatchV1::recompute_hash_from_fields(
                request.batch_id,
                request.plan_id,
                request.plan_hash,
                request.quote_id,
                request.quote_hash,
                request.account_id,
                positive_u32(request.batch_sequence)?,
                non_negative_u64(request.settlement_game_day)?,
                non_negative_u64(request.state_generation)?,
                request.market_evidence_hash,
                request.termination_batch_identity_hash,
                request.batch_quantity_units,
                request.batch_notional_minor_units,
                request.reference_price_raw,
                positive_u32(request.cashflow_version)?,
                request.cashflow_payload_hash,
                request.settlement_cashflow_id,
                request.ledger_transaction_id,
                request.idempotency_key,
                parse_batch_status(&request.status)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(hash))
        }
        RequestBody::PostingsHash { request } => {
            let postings = request
                .postings
                .iter()
                .map(decode_posting)
                .collect::<Result<Vec<_>, _>>()?;
            Ok(hash_response(
                postings_hash_v1(&postings).map_err(map_settlement)?,
            ))
        }
        RequestBody::Cashflow { request } => {
            let plan = decode_plan_ref(request.plan)?;
            let record = decode_price_record(request.record)?;
            let quote = decode_liquidity_quote(request.quote)?;
            let quote_ref = sxb_settlement::TerminationCashflowQuoteRefV1::from_quote(&quote)
                .map_err(map_settlement)?;
            let ledger_transaction = decode_transaction(request.ledger_transaction)?;
            let cashflow = TerminationSettlementCashflowV1::new(
                request.cashflow_id,
                request.idempotency_key,
                request.termination_batch_identity_hash,
                &plan,
                &record,
                &quote_ref,
                request.account_id,
                positive_u32(request.batch_sequence)?,
                positive_u32(request.cashflow_version)?,
                non_negative_u64(request.settlement_game_day)?,
                non_negative_u64(request.state_generation)?,
                decode_quantity(request.settled_quantity_units)?,
                decode_price(request.reference_price_raw)?,
                Money::from_minor_units(request.gross_notional_minor_units),
                Money::from_minor_units(request.explicit_haircut_minor_units),
                Money::from_minor_units(request.gross_cashflow_minor_units),
                Money::from_minor_units(request.carrying_amount_minor_units),
                Money::from_minor_units(request.termination_fee_minor_units),
                Money::from_minor_units(request.cash_decrease_minor_units),
                Money::from_minor_units(request.debt_increase_minor_units),
                non_negative_u64(request.before_position_version)?,
                request.before_position_hash,
                non_negative_u64(request.after_position_version)?,
                request.after_position_hash,
                ledger_transaction,
            )
            .map_err(map_settlement)?;
            Ok(ResponseBody::Cashflow {
                response: CashflowResponse {
                    net_cashflow_minor_units: cashflow.net_cashflow().minor_units(),
                    cash_increase_minor_units: cashflow.cash_increase().minor_units(),
                    realized_pnl_minor_units: cashflow.realized_pnl().minor_units(),
                    postings_hash: cashflow.postings_hash().to_owned(),
                    cashflow_payload_hash: cashflow.cashflow_payload_hash().to_owned(),
                },
            })
        }
        RequestBody::CashflowHash { request } => {
            if request.status != "COMMITTED" {
                return Err(CloseFailure::Invalid);
            }
            let hash = TerminationSettlementCashflowV1::recompute_payload_hash_from_fields(
                positive_u32(request.cashflow_schema_version)?,
                positive_u32(request.identity_schema_version)?,
                request.cashflow_id,
                request.idempotency_key,
                request.termination_batch_identity_hash,
                request.plan_id,
                request.plan_hash,
                request.quote_id,
                request.quote_hash,
                request.account_id,
                positive_u32(request.batch_sequence)?,
                positive_u32(request.cashflow_version)?,
                request.termination_price_record_id,
                request.record_series_id,
                positive_u32(request.record_version)?,
                request.record_hash,
                non_negative_u64(request.game_day)?,
                non_negative_u64(request.collection_end_game_day)?,
                request.sample_window_hash,
                non_negative_u64(request.record_state_generation)?,
                non_negative_u64(request.settlement_game_day)?,
                non_negative_u64(request.state_generation)?,
                request.instrument_id,
                request.settled_quantity_units,
                request.reference_price_raw,
                request.gross_notional_minor_units,
                request.explicit_haircut_minor_units,
                request.gross_cashflow_minor_units,
                request.carrying_amount_minor_units,
                request.termination_fee_minor_units,
                request.net_cashflow_minor_units,
                request.cash_increase_minor_units,
                request.cash_decrease_minor_units,
                request.debt_increase_minor_units,
                request.realized_pnl_minor_units,
                non_negative_u64(request.before_position_version)?,
                request.before_position_hash,
                non_negative_u64(request.after_position_version)?,
                request.after_position_hash,
                request.ledger_transaction_id,
                request.postings_hash,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(hash))
        }
        RequestBody::SettlementCommand { request } => {
            let generation = GenerationId::parse(&request.expected_generation_id)
                .map_err(|_| CloseFailure::Invalid)?;
            let command = TerminationSettlementCommandV1::new(
                request.idempotency_key,
                request.account_id,
                request.company_id,
                request.instrument_id,
                request.plan_id,
                request.quote_id,
                request.quote_hash,
                request.expected_company_state_hash,
                request.expected_market_evidence_hash,
                generation,
                non_negative_u64(request.settlement_game_day)?,
                non_negative_u64(request.state_generation)?,
            )
            .map_err(map_settlement)?;
            Ok(hash_response(
                command.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::SettlementResultHash { request } => {
            let result = decode_settlement_result(request)?;
            Ok(hash_response(
                result.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::LiquidityQuote { request } => {
            let quote = decode_liquidity_quote(request)?;
            Ok(hash_response(
                quote.recompute_hash().map_err(map_settlement)?,
            ))
        }
        RequestBody::QuoteUsable { request } => {
            let status = parse_quote_status(&request.status)?;
            let expires = non_negative_u64(request.expires_at_tick)?;
            let tick = non_negative_u64(request.tick)?;
            Ok(ResponseBody::Scalar {
                response: ScalarResponse {
                    value: i64::from(
                        status == TerminationLiquidityQuoteStatusV1::Certified && tick <= expires,
                    ),
                },
            })
        }
        RequestBody::BatchIdentityHash { request } => {
            let plan = decode_plan_ref(request.plan)?;
            let sequence = positive_u32(request.batch_sequence)?;
            let generation = non_negative_u64(request.state_generation)?;
            Ok(hash_response(
                termination_batch_identity_hash_fields_v1(
                    plan.plan_id(),
                    plan.plan_hash(),
                    &request.account_id,
                    sequence,
                    &request.record_id,
                    &request.record_series_id,
                    positive_u32(request.record_version)?,
                    &request.record_hash,
                    non_negative_u64(request.game_day)?,
                    non_negative_u64(request.collection_end_game_day)?,
                    &request.sample_window_hash,
                    non_negative_u64(request.record_state_generation)?,
                    generation,
                    &request.market_evidence_hash,
                )
                .map_err(map_settlement)?,
            ))
        }
        RequestBody::DerivedId { request } => Ok(hash_response(
            derived_id(&request.domain, &request.canonical_input).map_err(map_settlement)?,
        )),
        RequestBody::TerminationEvent { request } => {
            let event = decode_termination_event(request)?;
            Ok(hash_response(
                event.recompute_event_hash().map_err(map_settlement)?,
            ))
        }
    }
}

fn apply_money(request: MoneyRequest) -> Result<MoneyResponse, CloseFailure> {
    let left = Money::from_minor_units(request.left_minor_units);
    let right = Money::from_minor_units(request.right_minor_units);
    let value = match request.operation.as_str() {
        "FROM_CREDITS" => {
            Money::from_whole_credits(request.credits).map_err(|_| CloseFailure::MoneyOverflow)?
        }
        "ADD" => left
            .checked_add(right)
            .map_err(|_| CloseFailure::MoneyOverflow)?,
        "SUBTRACT" => left
            .checked_sub(right)
            .map_err(|_| CloseFailure::MoneyOverflow)?,
        "NEGATE" => left
            .checked_neg()
            .map_err(|_| CloseFailure::MoneyOverflow)?,
        "ABSOLUTE" => left
            .checked_abs()
            .map_err(|_| CloseFailure::MoneyOverflow)?,
        "MULTIPLY" => left
            .checked_mul(request.factor)
            .map_err(|_| CloseFailure::MoneyOverflow)?,
        "FORMAT" => left,
        _ => return Err(CloseFailure::Invalid),
    };
    Ok(MoneyResponse {
        minor_units: value.minor_units(),
        text: value.canonical_text(),
    })
}

fn decode_posting(request: &LedgerPostingRequest) -> Result<LedgerPosting, CloseFailure> {
    let account_code =
        AccountCode::from_persisted_name(&request.account_code).ok_or(CloseFailure::Invalid)?;
    let settlement_version = request
        .settlement_cashflow_version
        .map(u32::try_from)
        .transpose()
        .map_err(|_| CloseFailure::Invalid)?;
    LedgerPosting::new(
        account_code,
        Money::from_minor_units(request.debit_minor_units),
        Money::from_minor_units(request.credit_minor_units),
        request.instrument_id.clone(),
        request.quantity,
        request.termination_batch_identity_hash.clone(),
        settlement_version,
        request.memo_key.clone(),
    )
    .map_err(|_| CloseFailure::Invalid)
}

fn encode_posting(posting: &LedgerPosting) -> LedgerPostingResponse {
    LedgerPostingResponse {
        account_code: posting.account_code().persisted_name().to_owned(),
        debit_minor_units: posting.debit_amount().minor_units(),
        credit_minor_units: posting.credit_amount().minor_units(),
        instrument_id: posting.instrument_id().map(str::to_owned),
        quantity: posting.quantity(),
        termination_batch_identity_hash: posting
            .termination_batch_identity_hash()
            .map(str::to_owned),
        settlement_cashflow_version: posting
            .settlement_cashflow_version()
            .map(|value| i32::try_from(value).unwrap_or(i32::MAX)),
        memo_key: posting.memo_key().map(str::to_owned),
    }
}

fn decode_transaction(
    request: LedgerTransactionRequest,
) -> Result<LedgerTransaction, CloseFailure> {
    let tick = u64::try_from(request.tick).map_err(|_| CloseFailure::Invalid)?;
    let kind =
        LedgerTransactionKind::from_persisted_name(&request.kind).ok_or(CloseFailure::Invalid)?;
    let status = LedgerStatus::from_persisted_name(&request.status).ok_or(CloseFailure::Invalid)?;
    let settlement_version = request
        .settlement_cashflow_version
        .map(u32::try_from)
        .transpose()
        .map_err(|_| CloseFailure::Invalid)?;
    let postings = request
        .postings
        .iter()
        .map(decode_posting)
        .collect::<Result<Vec<_>, _>>()?;
    LedgerTransaction::new(
        request.transaction_id,
        request.account_id,
        request.idempotency_key,
        tick,
        kind,
        status,
        request.source_event_id,
        request.source_business_key,
        request.termination_batch_identity_hash,
        settlement_version,
        postings,
    )
    .map_err(|_| CloseFailure::Invalid)
}

fn apply_day_open_bundle(
    request: MarketDayOpenBundleRequest,
) -> Result<MarketDayOpenBundleResponse, CloseFailure> {
    if request.day_id < 0 || request.lanes.is_empty() {
        return Err(CloseFailure::Invalid);
    }
    let mut ordered = BTreeMap::new();
    let mut generation_id: Option<String> = None;
    for lane in request.lanes {
        require_identifier(&lane.instrument_id, 128)?;
        require_identifier(&lane.generation_id, 64)?;
        if lane.instrument_id != lane.snapshot_instrument_id
            || lane.instrument_id != lane.day_state_instrument_id
            || lane.snapshot_day_id != request.day_id
            || lane.day_state_day_id != request.day_id
            || lane.snapshot_tick != 0
            || lane.day_state_tick_cursor != 0
            || lane.snapshot_daily_player_consumed_units != 0
            || lane.day_state_daily_player_consumed_units != 0
            || lane
                .day_state_tick_consumed_units
                .iter()
                .any(|units| *units != 0)
            || !(1..=MAX_PRICE_RAW).contains(&lane.executable_price_raw)
        {
            return Err(CloseFailure::Invalid);
        }
        require_sha256(&lane.snapshot_hash)?;
        require_sha256(&lane.day_state_hash)?;
        require_sha256(&lane.impact_state_hash)?;
        require_identifier(&lane.instrument_status, 64)?;
        require_identifier(&lane.availability, 64)?;
        match &generation_id {
            Some(expected) if expected != &lane.generation_id => return Err(CloseFailure::Invalid),
            None => generation_id = Some(lane.generation_id.clone()),
            Some(_) => {}
        }
        if ordered
            .insert(
                lane.instrument_id.clone(),
                MarketDayOpenBundleLaneEvidenceV1 {
                    instrument_id: lane.instrument_id,
                    snapshot_hash: lane.snapshot_hash,
                    day_state_hash: lane.day_state_hash,
                    impact_state_hash: lane.impact_state_hash,
                    instrument_status: lane.instrument_status,
                    availability: lane.availability,
                    executable_price_raw: lane.executable_price_raw,
                },
            )
            .is_some()
        {
            return Err(CloseFailure::Invalid);
        }
    }
    let instrument_ids = ordered.keys().cloned().collect::<Vec<_>>();
    let lanes = ordered.into_values().collect::<Vec<_>>();
    let bundle_hash = hash_market_day_open_bundle_lanes_v1(
        u64::try_from(request.day_id).map_err(|_| CloseFailure::Invalid)?,
        &lanes,
    )
    .map_err(|_| CloseFailure::Invalid)?;
    Ok(MarketDayOpenBundleResponse {
        instrument_ids,
        bundle_hash,
    })
}

fn hash_response(value: String) -> ResponseBody {
    ResponseBody::Hash {
        response: HashResponse { value },
    }
}

fn map_settlement<T>(_: T) -> CloseFailure {
    CloseFailure::Invalid
}

fn non_negative_u64(value: i64) -> Result<u64, CloseFailure> {
    u64::try_from(value).map_err(|_| CloseFailure::Invalid)
}

fn non_negative_u32(value: i32) -> Result<u32, CloseFailure> {
    u32::try_from(value).map_err(|_| CloseFailure::Invalid)
}

fn positive_u32(value: i32) -> Result<u32, CloseFailure> {
    if value <= 0 {
        return Err(CloseFailure::Invalid);
    }
    u32::try_from(value).map_err(|_| CloseFailure::Invalid)
}

fn decode_price(raw: i64) -> Result<Price, CloseFailure> {
    Price::from_raw(raw).map_err(|_| CloseFailure::Invalid)
}

fn decode_quantity(units: i64) -> Result<Quantity, CloseFailure> {
    Quantity::from_units(units).map_err(|_| CloseFailure::Invalid)
}

fn parse_termination_kind(value: &str) -> Result<TerminationKindV1, CloseFailure> {
    match value {
        "STOCK_DELIST" => Ok(TerminationKindV1::StockDelist),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_value_kind(value: &str) -> Result<TerminationValueKindV1, CloseFailure> {
    match value {
        "OFFICIAL_CLOSE" => Ok(TerminationValueKindV1::OfficialClose),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_median_rule(value: &str) -> Result<TerminationMedianRuleV1, CloseFailure> {
    match value {
        "LOWER_CENTER" => Ok(TerminationMedianRuleV1::LowerCenter),
        "AVERAGE_CENTER" => Ok(TerminationMedianRuleV1::AverageCenter),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_price_fallback(value: &str) -> Result<TerminationPriceFallbackV1, CloseFailure> {
    match value {
        "DEFER" => Ok(TerminationPriceFallbackV1::Defer),
        "FORBID" => Ok(TerminationPriceFallbackV1::Forbid),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_history_status(
    value: &str,
) -> Result<TerminationClosingPriceHistoryStatusV1, CloseFailure> {
    match value {
        "COMPLETE" => Ok(TerminationClosingPriceHistoryStatusV1::Complete),
        "PARTIAL" => Ok(TerminationClosingPriceHistoryStatusV1::Partial),
        "GAPPED" => Ok(TerminationClosingPriceHistoryStatusV1::Gapped),
        "STALE" => Ok(TerminationClosingPriceHistoryStatusV1::Stale),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_price_status(value: &str) -> Result<TerminationPriceStatusV1, CloseFailure> {
    match value {
        "CERTIFIED" => Ok(TerminationPriceStatusV1::Certified),
        "DEFERRED" => Ok(TerminationPriceStatusV1::Deferred),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_reference_basis(value: &str) -> Result<TerminationReferenceBasisV1, CloseFailure> {
    match value {
        "OBSERVED_WINDOW" => Ok(TerminationReferenceBasisV1::ObservedWindow),
        "POST_CUTOFF_DEFERRED_MEDIAN" => Ok(TerminationReferenceBasisV1::PostCutoffDeferredMedian),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_price_reason(value: &str) -> Result<TerminationPriceReasonCodeV1, CloseFailure> {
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
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_plan_scope(value: &str) -> Result<TerminationPlanScopeKindV1, CloseFailure> {
    match value {
        "INSTRUMENT" => Ok(TerminationPlanScopeKindV1::Instrument),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_settlement_mode(value: &str) -> Result<TerminationSettlementModeV1, CloseFailure> {
    match value {
        "CASH_ONLY" => Ok(TerminationSettlementModeV1::CashOnly),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_plan_status(value: &str) -> Result<TerminationExecutionPlanStatusV1, CloseFailure> {
    match value {
        "ISSUED" => Ok(TerminationExecutionPlanStatusV1::Issued),
        "CANCELLED_BY_AUDIT" => Ok(TerminationExecutionPlanStatusV1::CancelledByAudit),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_queue_status(value: &str) -> Result<TerminationQueueStatusV1, CloseFailure> {
    match value {
        "QUEUED" => Ok(TerminationQueueStatusV1::Queued),
        "PARTIALLY_SETTLED" => Ok(TerminationQueueStatusV1::PartiallySettled),
        "SETTLED" => Ok(TerminationQueueStatusV1::Settled),
        "DEFERRED" => Ok(TerminationQueueStatusV1::Deferred),
        "FENCED" => Ok(TerminationQueueStatusV1::Fenced),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_batch_status(value: &str) -> Result<TerminationExecutionBatchStatusV1, CloseFailure> {
    match value {
        "COMMITTED" => Ok(TerminationExecutionBatchStatusV1::Committed),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_quote_status(value: &str) -> Result<TerminationLiquidityQuoteStatusV1, CloseFailure> {
    match value {
        "CERTIFIED" => Ok(TerminationLiquidityQuoteStatusV1::Certified),
        "DEFERRED" => Ok(TerminationLiquidityQuoteStatusV1::Deferred),
        "STALE" => Ok(TerminationLiquidityQuoteStatusV1::Stale),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_result_status(value: &str) -> Result<TerminationSettlementStatusV1, CloseFailure> {
    match value {
        "APPLIED" => Ok(TerminationSettlementStatusV1::Applied),
        "REPLAYED" => Ok(TerminationSettlementStatusV1::Replayed),
        "DEFERRED" => Ok(TerminationSettlementStatusV1::Deferred),
        "REJECTED" => Ok(TerminationSettlementStatusV1::Rejected),
        "CONFLICT" => Ok(TerminationSettlementStatusV1::Conflict),
        "RECOVERY_REQUIRED" => Ok(TerminationSettlementStatusV1::RecoveryRequired),
        _ => Err(CloseFailure::Invalid),
    }
}

fn parse_result_reason(value: &str) -> Result<TerminationSettlementReasonCodeV1, CloseFailure> {
    let reason = match value {
        "INVALID_COMMAND" => TerminationSettlementReasonCodeV1::InvalidCommand,
        "STALE_GENERATION" => TerminationSettlementReasonCodeV1::StaleGeneration,
        "COMPANY_UNAVAILABLE" => TerminationSettlementReasonCodeV1::CompanyUnavailable,
        "ILLEGAL_LIFECYCLE" => TerminationSettlementReasonCodeV1::IllegalLifecycle,
        "COMPANY_STATE_MISMATCH" => TerminationSettlementReasonCodeV1::CompanyStateMismatch,
        "TERMINATION_EVENT_UNAVAILABLE" => {
            TerminationSettlementReasonCodeV1::TerminationEventUnavailable
        }
        "TERMINATION_EVENT_MISMATCH" => TerminationSettlementReasonCodeV1::TerminationEventMismatch,
        "PLAN_UNAVAILABLE" => TerminationSettlementReasonCodeV1::PlanUnavailable,
        "PLAN_NOT_ISSUED" => TerminationSettlementReasonCodeV1::PlanNotIssued,
        "PRICE_RECORD_MISMATCH" => TerminationSettlementReasonCodeV1::PriceRecordMismatch,
        "STALE_MARKET_CLOCK" => TerminationSettlementReasonCodeV1::StaleMarketClock,
        "TERMINATION_QUOTE_MISMATCH" => TerminationSettlementReasonCodeV1::TerminationQuoteMismatch,
        "STALE_TERMINATION_QUOTE" => TerminationSettlementReasonCodeV1::StaleTerminationQuote,
        "SETTLEMENT_DAY_MISMATCH" => TerminationSettlementReasonCodeV1::SettlementDayMismatch,
        "ACTIVE_ORDERS" => TerminationSettlementReasonCodeV1::ActiveOrders,
        "NO_POSITION" => TerminationSettlementReasonCodeV1::NoPosition,
        "POSITION_EVIDENCE_MISMATCH" => TerminationSettlementReasonCodeV1::PositionEvidenceMismatch,
        "CASH_EVIDENCE_MISMATCH" => TerminationSettlementReasonCodeV1::CashEvidenceMismatch,
        "QUEUE_MISMATCH" => TerminationSettlementReasonCodeV1::QueueMismatch,
        "NO_LIQUIDITY" => TerminationSettlementReasonCodeV1::NoLiquidity,
        "OVERFLOW" => TerminationSettlementReasonCodeV1::Overflow,
        "IDEMPOTENCY_CONFLICT" => TerminationSettlementReasonCodeV1::IdempotencyConflict,
        "LEDGER_REJECTED" => TerminationSettlementReasonCodeV1::LedgerRejected,
        "RECOVERY_REQUIRED" => TerminationSettlementReasonCodeV1::RecoveryRequired,
        _ => return Err(CloseFailure::Invalid),
    };
    Ok(reason)
}

fn decode_closing_price_sample(
    request: ClosingPriceSampleData,
) -> Result<TerminationClosingPriceSnapshotV1, CloseFailure> {
    TerminationClosingPriceSnapshotV1::new(
        request.snapshot_id,
        request.instrument_id,
        non_negative_u64(request.game_day)?,
        decode_price(request.official_close_raw)?,
        non_negative_u64(request.committed_tick)?,
        non_negative_u64(request.state_version)?,
        request.source_hash,
        request.certified,
    )
    .map_err(map_settlement)
}

fn encode_closing_price_sample(
    sample: &TerminationClosingPriceSnapshotV1,
) -> ClosingPriceSampleData {
    ClosingPriceSampleData {
        snapshot_id: sample.snapshot_id().to_owned(),
        instrument_id: sample.instrument_id().to_owned(),
        game_day: sample.game_day() as i64,
        official_close_raw: sample.official_close().raw(),
        committed_tick: sample.committed_tick() as i64,
        state_version: sample.state_version() as i64,
        source_hash: sample.source_hash().to_owned(),
        certified: sample.certified(),
    }
}

fn decode_closing_price_history(
    request: ClosingPriceHistoryRequest,
) -> Result<TerminationClosingPriceHistoryV1, CloseFailure> {
    let samples = request
        .samples
        .into_iter()
        .map(decode_closing_price_sample)
        .collect::<Result<Vec<_>, _>>()?;
    TerminationClosingPriceHistoryV1::new(
        request.instrument_id,
        non_negative_u64(request.through_game_day)?,
        parse_history_status(&request.status)?,
        samples,
    )
    .map_err(map_settlement)
}

fn decode_price_sample(
    request: &PriceSampleData,
) -> Result<TerminationPriceSampleV1, CloseFailure> {
    if request.certification_status != "CERTIFIED" {
        return Err(CloseFailure::Invalid);
    }
    TerminationPriceSampleV1::new(
        request.snapshot_id.clone(),
        non_negative_u64(request.game_day)?,
        decode_price(request.raw_value_raw)?,
        decode_price(request.adjusted_value_raw)?,
        RatePpm::from_ppm(request.effective_weight_ppm).map_err(|_| CloseFailure::Invalid)?,
        request.source_hash.clone(),
        TerminationPriceSampleStatusV1::Certified,
    )
    .map_err(map_settlement)
}

fn encode_price_sample(sample: &TerminationPriceSampleV1) -> PriceSampleData {
    let certification_status = match sample.certification_status() {
        TerminationPriceSampleStatusV1::Certified => "CERTIFIED",
    };
    PriceSampleData {
        snapshot_id: sample.snapshot_id().to_owned(),
        game_day: sample.game_day() as i64,
        raw_value_raw: sample.raw_value().raw(),
        adjusted_value_raw: sample.adjusted_value().raw(),
        effective_weight_ppm: sample.effective_weight().ppm(),
        source_hash: sample.source_hash().to_owned(),
        certification_status: certification_status.to_owned(),
    }
}

fn decode_reference_price_policy(
    request: ReferencePricePolicyRequest,
) -> Result<TerminationReferencePricePolicyV1, CloseFailure> {
    TerminationReferencePricePolicyV1::new(
        request.policy_id,
        positive_u32(request.policy_version)?,
        parse_termination_kind(&request.termination_kind)?,
        parse_value_kind(&request.value_kind)?,
        positive_u32(request.target_window_days)?,
        positive_u32(request.minimum_certified_days)?,
        non_negative_u32(request.max_latest_snapshot_age_days)?,
        non_negative_u32(request.max_deferred_collection_days)?,
        parse_median_rule(&request.median_rule)?,
        decode_price(request.price_quantum_raw)?,
        parse_price_fallback(&request.fallback)?,
        request.algorithm_version,
    )
    .map_err(map_settlement)
}

fn decode_price_record(
    request: PriceRecordRequest,
) -> Result<TerminationPriceRecordV1, CloseFailure> {
    let selected_samples = request
        .selected_samples
        .iter()
        .map(decode_price_sample)
        .collect::<Result<Vec<_>, _>>()?;
    let certified_median = request.certified_median_raw.map(decode_price).transpose()?;
    let reference_basis = request
        .reference_basis
        .as_deref()
        .map(parse_reference_basis)
        .transpose()?;
    let certified_tick = request.certified_tick.map(non_negative_u64).transpose()?;
    TerminationPriceRecordV1::new(
        request.record_series_id,
        positive_u32(request.record_version)?,
        request.record_id,
        request.idempotency_key,
        request.instrument_id,
        request.termination_event_id,
        parse_termination_kind(&request.termination_kind)?,
        parse_value_kind(&request.value_kind)?,
        non_negative_u64(request.game_day)?,
        non_negative_u64(request.collection_end_game_day)?,
        positive_u32(request.target_window_days)?,
        positive_u32(request.minimum_certified_days)?,
        non_negative_u32(request.max_latest_snapshot_age_days)?,
        non_negative_u32(request.max_deferred_collection_days)?,
        decode_price(request.price_quantum_raw)?,
        request.policy_id,
        positive_u32(request.policy_version)?,
        request.policy_hash,
        request.algorithm_version,
        parse_median_rule(&request.median_rule)?,
        selected_samples,
        request.sample_window_hash,
        certified_median,
        reference_basis,
        non_negative_u64(request.state_generation)?,
        parse_price_status(&request.status)?,
        parse_price_reason(&request.reason_code)?,
        request.supersedes_record_id,
        non_negative_u64(request.created_tick)?,
        certified_tick,
    )
    .map_err(map_settlement)
}

fn decode_fee_policy(request: FeePolicyRequest) -> Result<TerminationFeePolicyV1, CloseFailure> {
    TerminationFeePolicyV1::new(
        request.fee_policy_id,
        positive_u32(request.fee_policy_version)?,
        RatePpm::from_ppm(request.settlement_fee_rate_ppm).map_err(|_| CloseFailure::Invalid)?,
        Money::from_minor_units(request.fixed_fee_minor_units),
        RateBps::from_minor_units(request.explicit_termination_haircut_minor_units)
            .map_err(|_| CloseFailure::Invalid)?,
    )
    .map_err(map_settlement)
}

fn decode_plan_ref(request: PlanRefRequest) -> Result<TerminationExecutionPlanRefV1, CloseFailure> {
    TerminationExecutionPlanRefV1::new(
        request.plan_id,
        request.plan_hash,
        request.termination_event_id,
        request.termination_price_record_id,
        request.record_hash,
        request.instrument_id,
        parse_termination_kind(&request.termination_kind)?,
        non_negative_u64(request.game_day)?,
        non_negative_u64(request.state_generation)?,
        parse_settlement_mode(&request.settlement_mode)?,
        positive_u32(request.fee_policy_version)?,
        parse_plan_status(&request.status)?,
    )
    .map_err(map_settlement)
}

fn decode_liquidity_quote(
    request: LiquidityQuoteRequest,
) -> Result<TerminationLiquidityQuoteV1, CloseFailure> {
    TerminationLiquidityQuoteV1::new(
        request.quote_id,
        request.idempotency_key,
        request.plan_id,
        request.plan_hash,
        request.account_id,
        request.instrument_id,
        request.termination_event_id,
        request.termination_event_hash,
        request.termination_price_record_id,
        request.record_series_id,
        positive_u32(request.record_version)?,
        request.record_hash,
        non_negative_u64(request.game_day)?,
        non_negative_u64(request.collection_end_game_day)?,
        request.sample_window_hash,
        non_negative_u64(request.record_state_generation)?,
        non_negative_u64(request.settlement_game_day)?,
        non_negative_u64(request.state_generation)?,
        request.market_evidence_hash,
        Money::from_minor_units(request.notional_budget_minor_units),
        Money::from_minor_units(request.remaining_daily_notional_minor_units),
        request.fee_policy_hash,
        positive_u32(request.fee_policy_version)?,
        RatePpm::from_ppm(request.settlement_fee_rate_ppm).map_err(|_| CloseFailure::Invalid)?,
        Money::from_minor_units(request.fixed_fee_minor_units),
        RateBps::from_minor_units(request.explicit_termination_haircut_minor_units)
            .map_err(|_| CloseFailure::Invalid)?,
        parse_settlement_mode(&request.settlement_mode)?,
        positive_u32(request.budget_policy_version)?,
        request.budget_policy_hash,
        positive_u32(request.liquidity_policy_version)?,
        request.liquidity_policy_hash,
        non_negative_u64(request.expires_at_tick)?,
        parse_quote_status(&request.status)?,
        request.reason_code,
    )
    .map_err(map_settlement)
}

fn decode_settlement_result(
    request: SettlementResultHashRequest,
) -> Result<TerminationSettlementResultV1, CloseFailure> {
    match parse_result_status(&request.status)? {
        TerminationSettlementStatusV1::Applied | TerminationSettlementStatusV1::Replayed => {
            if request.batch_id.is_none()
                || request.cashflow_id.is_none()
                || request.queue_id.is_none()
                || request.reason_code.is_some()
                || request.recovery_evidence.is_some()
            {
                return Err(CloseFailure::Invalid);
            }
            let batch_id = request.batch_id.ok_or(CloseFailure::Invalid)?;
            let cashflow_id = request.cashflow_id.ok_or(CloseFailure::Invalid)?;
            let queue_id = request.queue_id.ok_or(CloseFailure::Invalid)?;
            Ok(
                if parse_result_status(&request.status)? == TerminationSettlementStatusV1::Applied {
                    TerminationSettlementResultV1::applied(batch_id, cashflow_id, queue_id)
                } else {
                    TerminationSettlementResultV1::replayed(batch_id, cashflow_id, queue_id)
                },
            )
        }
        TerminationSettlementStatusV1::Deferred | TerminationSettlementStatusV1::Rejected => {
            if request.batch_id.is_some()
                || request.cashflow_id.is_some()
                || request.queue_id.is_some()
                || request.recovery_evidence.is_some()
            {
                return Err(CloseFailure::Invalid);
            }
            let reason = request.reason_code.ok_or(CloseFailure::Invalid)?;
            let reason = parse_result_reason(&reason)?;
            Ok(
                if parse_result_status(&request.status)? == TerminationSettlementStatusV1::Deferred
                {
                    TerminationSettlementResultV1::deferred(reason)
                } else {
                    TerminationSettlementResultV1::rejected(reason)
                },
            )
        }
        TerminationSettlementStatusV1::Conflict => {
            if request.batch_id.is_some()
                || request.cashflow_id.is_some()
                || request.queue_id.is_some()
                || request.recovery_evidence.is_some()
                || request.reason_code.as_deref() != Some("IDEMPOTENCY_CONFLICT")
            {
                return Err(CloseFailure::Invalid);
            }
            Ok(TerminationSettlementResultV1::conflict())
        }
        TerminationSettlementStatusV1::RecoveryRequired => {
            if request.batch_id.is_some()
                || request.cashflow_id.is_some()
                || request.queue_id.is_some()
                || request.reason_code.as_deref() != Some("RECOVERY_REQUIRED")
            {
                return Err(CloseFailure::Invalid);
            }
            let evidence = request.recovery_evidence.ok_or(CloseFailure::Invalid)?;
            TerminationSettlementResultV1::recovery_required(evidence).map_err(map_settlement)
        }
    }
}

fn decode_termination_event(
    request: TerminationEventRequest,
) -> Result<CompanyTerminationEventV1, CloseFailure> {
    CompanyTerminationEventV1::new(
        request.event_id,
        request.idempotency_key,
        request.company_id,
        request.instrument_id,
        parse_termination_kind(&request.kind)?,
        non_negative_u64(request.game_day)?,
        request.company_state_hash,
        request.source_evidence_hash,
        request.fee_policy_hash,
        Money::from_minor_units(request.termination_fee_minor_units),
        request.event_hash,
    )
    .map_err(map_settlement)
}

fn require_identifier(value: &str, maximum: usize) -> Result<(), CloseFailure> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(CloseFailure::Invalid);
    }
    Ok(())
}

fn require_sha256(value: &str) -> Result<(), CloseFailure> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(CloseFailure::Invalid);
    }
    Ok(())
}

fn ordering_value(value: std::cmp::Ordering) -> i8 {
    match value {
        std::cmp::Ordering::Less => -1,
        std::cmp::Ordering::Equal => 0,
        std::cmp::Ordering::Greater => 1,
    }
}

// @sxb-wire-bindings-begin live_runtime_contract_closure.rs
#[path = "wire_generated/live_runtime_contract_closure.rs"]
mod _sxb_wire_generated_live_runtime_contract_closure;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_contract_closure::*;
// @sxb-wire-bindings-end live_runtime_contract_closure.rs

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_protocol::generated::sxb::protocol as wire;

    fn sample_hash() -> String {
        "a".repeat(64)
    }

    fn price_sample_data(snapshot_id: &str, game_day: i64, raw: i64) -> PriceSampleData {
        PriceSampleData {
            snapshot_id: snapshot_id.to_owned(),
            game_day,
            raw_value_raw: raw,
            adjusted_value_raw: raw,
            effective_weight_ppm: 1_000_000,
            source_hash: sample_hash(),
            certification_status: "CERTIFIED".to_owned(),
        }
    }

    fn closing_sample(
        snapshot_id: &str,
        instrument_id: &str,
        game_day: i64,
        official_close_raw: i64,
    ) -> ClosingPriceSampleData {
        ClosingPriceSampleData {
            snapshot_id: snapshot_id.to_owned(),
            instrument_id: instrument_id.to_owned(),
            game_day,
            official_close_raw,
            committed_tick: game_day,
            state_version: game_day,
            source_hash: sample_hash(),
            certified: true,
        }
    }

    fn wire_request(
        action: wire::SxbContractClosureRequestBodyV1T,
    ) -> wire::SxbOp156ProjectContractClosureRequestV1T {
        let mut request = wire::SxbOp156ProjectContractClosureRequestV1T::default();
        request.schema_version = SCHEMA_VERSION;
        request.action = Some(Box::new(action));
        request
    }

    #[test]
    fn money_operations_use_shared_fixed_point_owner() {
        let response = apply_money(MoneyRequest {
            operation: "FROM_CREDITS".to_owned(),
            left_minor_units: 0,
            right_minor_units: 0,
            credits: 3,
            factor: 0,
        })
        .ok()
        .expect("credit conversion");
        assert_eq!(response.minor_units, 3 * sxb_types::MONEY_SCALE);
        assert_eq!(response.text, "3.0000");
    }

    #[test]
    fn ledger_transaction_returns_canonical_posting_order() {
        let response = project_typed(Request {
            schema_version: SCHEMA_VERSION,
            action: RequestBody::LedgerTransaction {
                request: LedgerTransactionRequest {
                    transaction_id: "tx-1".to_owned(),
                    account_id: "account-a".to_owned(),
                    idempotency_key: "idem-1".to_owned(),
                    tick: 0,
                    kind: "OPENING_BALANCE".to_owned(),
                    status: "COMMITTED".to_owned(),
                    source_event_id: None,
                    source_business_key: None,
                    termination_batch_identity_hash: None,
                    settlement_cashflow_version: None,
                    postings: vec![
                        LedgerPostingRequest {
                            account_code: "CASH_FREE".to_owned(),
                            debit_minor_units: 10_000,
                            credit_minor_units: 0,
                            instrument_id: None,
                            quantity: None,
                            termination_batch_identity_hash: None,
                            settlement_cashflow_version: None,
                            memo_key: None,
                        },
                        LedgerPostingRequest {
                            account_code: "EXTERNAL_FLEET".to_owned(),
                            debit_minor_units: 0,
                            credit_minor_units: 10_000,
                            instrument_id: None,
                            quantity: None,
                            termination_batch_identity_hash: None,
                            settlement_cashflow_version: None,
                            memo_key: None,
                        },
                    ],
                },
            },
        });
        assert_eq!(response.status, "PROJECTED");
        match response.result {
            ResponseBody::LedgerTransaction { response } => {
                assert_eq!(response.postings[0].account_code, "EXTERNAL_FLEET");
                assert_eq!(response.postings[1].account_code, "CASH_FREE");
            }
            _ => panic!("unexpected response"),
        }
    }

    #[test]
    fn reference_price_policy_hash_matches_settlement_owner() {
        let policy = TerminationReferencePricePolicyV1::new(
            "policy-1".to_owned(),
            1,
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            2,
            1,
            2,
            2,
            TerminationMedianRuleV1::LowerCenter,
            Price::from_raw(100).ok().expect("price quantum"),
            TerminationPriceFallbackV1::Defer,
            "official-close-v1".to_owned(),
        )
        .ok()
        .expect("owner policy");
        let response = project_typed(Request {
            schema_version: SCHEMA_VERSION,
            action: RequestBody::ReferencePricePolicy {
                request: ReferencePricePolicyRequest {
                    policy_id: "policy-1".to_owned(),
                    policy_version: 1,
                    termination_kind: "STOCK_DELIST".to_owned(),
                    value_kind: "OFFICIAL_CLOSE".to_owned(),
                    target_window_days: 2,
                    minimum_certified_days: 1,
                    max_latest_snapshot_age_days: 2,
                    max_deferred_collection_days: 2,
                    median_rule: "LOWER_CENTER".to_owned(),
                    price_quantum_raw: 100,
                    fallback: "DEFER".to_owned(),
                    algorithm_version: "official-close-v1".to_owned(),
                },
            },
        });
        assert_eq!(response.status, "PROJECTED");
        match response.result {
            ResponseBody::Hash { response } => {
                assert_eq!(
                    response.value,
                    policy.recompute_hash().ok().expect("owner hash")
                );
            }
            _ => panic!("unexpected response"),
        }
    }

    #[test]
    fn price_record_projects_sorted_samples_with_owner_hash() {
        let request = PriceRecordRequest {
            record_series_id: "series-1".to_owned(),
            record_version: 1,
            record_id: "record-1".to_owned(),
            idempotency_key: "idem-1".to_owned(),
            instrument_id: "SYM".to_owned(),
            termination_event_id: "event-1".to_owned(),
            termination_kind: "STOCK_DELIST".to_owned(),
            value_kind: "OFFICIAL_CLOSE".to_owned(),
            game_day: 10,
            collection_end_game_day: 10,
            target_window_days: 2,
            minimum_certified_days: 1,
            max_latest_snapshot_age_days: 2,
            max_deferred_collection_days: 2,
            price_quantum_raw: 100,
            policy_id: "policy-1".to_owned(),
            policy_version: 1,
            policy_hash: sample_hash(),
            algorithm_version: "official-close-v1".to_owned(),
            median_rule: "LOWER_CENTER".to_owned(),
            selected_samples: vec![
                price_sample_data("snapshot-10", 10, 10_000),
                price_sample_data("snapshot-9", 9, 9_000),
            ],
            sample_window_hash: sample_hash(),
            certified_median_raw: Some(9_000),
            reference_basis: Some("OBSERVED_WINDOW".to_owned()),
            state_generation: 1,
            status: "CERTIFIED".to_owned(),
            reason_code: "CERTIFIED".to_owned(),
            supersedes_record_id: None,
            created_tick: 10,
            certified_tick: Some(10),
        };
        let response = project_typed(Request {
            schema_version: SCHEMA_VERSION,
            action: RequestBody::PriceRecord { request },
        });
        let price = |raw| Price::from_raw(raw).ok().expect("sample price");
        let weight = RatePpm::from_ppm(1_000_000).ok().expect("sample weight");
        let owner = TerminationPriceRecordV1::new(
            "series-1".to_owned(),
            1,
            "record-1".to_owned(),
            "idem-1".to_owned(),
            "SYM".to_owned(),
            "event-1".to_owned(),
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            10,
            10,
            2,
            1,
            2,
            2,
            price(100),
            "policy-1".to_owned(),
            1,
            sample_hash(),
            "official-close-v1".to_owned(),
            TerminationMedianRuleV1::LowerCenter,
            vec![
                TerminationPriceSampleV1::new(
                    "snapshot-10".to_owned(),
                    10,
                    price(10_000),
                    price(10_000),
                    weight,
                    sample_hash(),
                    TerminationPriceSampleStatusV1::Certified,
                )
                .ok()
                .expect("owner sample 10"),
                TerminationPriceSampleV1::new(
                    "snapshot-9".to_owned(),
                    9,
                    price(9_000),
                    price(9_000),
                    weight,
                    sample_hash(),
                    TerminationPriceSampleStatusV1::Certified,
                )
                .ok()
                .expect("owner sample 9"),
            ],
            sample_hash(),
            Some(price(9_000)),
            Some(TerminationReferenceBasisV1::ObservedWindow),
            1,
            TerminationPriceStatusV1::Certified,
            TerminationPriceReasonCodeV1::Certified,
            None,
            10,
            Some(10),
        )
        .ok()
        .expect("owner price record");
        assert_eq!(response.status, "PROJECTED");
        match response.result {
            ResponseBody::PriceRecord { response } => {
                assert_eq!(response.record_hash, owner.record_hash());
                assert_eq!(response.selected_samples[0].game_day, 9);
                assert_eq!(response.selected_samples[1].game_day, 10);
            }
            _ => panic!("unexpected response"),
        }
    }

    #[test]
    fn closing_price_history_projects_sorted_samples_with_owner_hash() {
        let response = project_typed(Request {
            schema_version: SCHEMA_VERSION,
            action: RequestBody::ClosingPriceHistory {
                request: ClosingPriceHistoryRequest {
                    instrument_id: "SYM".to_owned(),
                    through_game_day: 10,
                    status: "COMPLETE".to_owned(),
                    samples: vec![
                        closing_sample("snapshot-10", "SYM", 10, 10_000),
                        closing_sample("snapshot-9", "SYM", 9, 9_000),
                    ],
                },
            },
        });
        let price = |raw| Price::from_raw(raw).ok().expect("closing price");
        let owner = TerminationClosingPriceHistoryV1::new(
            "SYM".to_owned(),
            10,
            TerminationClosingPriceHistoryStatusV1::Complete,
            vec![
                TerminationClosingPriceSnapshotV1::new(
                    "snapshot-10".to_owned(),
                    "SYM".to_owned(),
                    10,
                    price(10_000),
                    10,
                    10,
                    sample_hash(),
                    true,
                )
                .ok()
                .expect("owner sample 10"),
                TerminationClosingPriceSnapshotV1::new(
                    "snapshot-9".to_owned(),
                    "SYM".to_owned(),
                    9,
                    price(9_000),
                    9,
                    9,
                    sample_hash(),
                    true,
                )
                .ok()
                .expect("owner sample 9"),
            ],
        )
        .ok()
        .expect("owner closing history");
        assert_eq!(response.status, "PROJECTED");
        match response.result {
            ResponseBody::ClosingPriceHistory { response } => {
                assert_eq!(response.history_hash, owner.history_hash());
                assert_eq!(response.samples[0].game_day, 9);
                assert_eq!(response.samples[1].game_day, 10);
            }
            _ => panic!("unexpected response"),
        }
    }

    #[test]
    fn typed_wire_op_156_dispatches_quote_usability_and_sorted_identifiers() {
        let mut quote = wire::SxbContractClosureQuoteUsableRequestV1T::default();
        quote.status = Some("CERTIFIED".to_owned());
        quote.expires_at_tick = 12;
        quote.tick = 12;
        let mut quote_action = wire::SxbContractClosureRequestBodyV1T::default();
        quote_action.kind = wire::SxbContractClosureRequestBodyV1KindV1::QuoteUsable;
        quote_action.quote_usable_request = Some(Box::new(quote));
        let quote_request = wire_request(quote_action);

        let (status, diagnostic_code, diagnostic, result) = invoke_op_156(0, &quote_request)
            .ok()
            .expect("quote wire result");
        assert_eq!(status, wire::LiveStatus::PROJECTED);
        assert_eq!(diagnostic_code, None);
        assert_eq!(diagnostic, None);
        let body = result.result.expect("quote response body");
        assert_eq!(
            body.kind,
            wire::SxbContractClosureResponseBodyV1KindV1::Scalar
        );
        assert_eq!(body.scalar_response.expect("scalar response").value, 1);
        assert!(invoke_op_156(1, &quote_request).is_err());

        let mut sort = wire::SxbContractClosureSortIdentifiersRequestV1T::default();
        sort.identifiers = Some(vec!["SYM-Z".to_owned(), "SYM-A".to_owned()]);
        let mut sort_action = wire::SxbContractClosureRequestBodyV1T::default();
        sort_action.kind = wire::SxbContractClosureRequestBodyV1KindV1::SortIdentifiers;
        sort_action.sort_identifiers_request = Some(Box::new(sort));
        let sort_request = wire_request(sort_action);

        let (status, diagnostic_code, diagnostic, result) = invoke_op_156(0, &sort_request)
            .ok()
            .expect("sort wire result");
        assert_eq!(status, wire::LiveStatus::PROJECTED);
        assert_eq!(diagnostic_code, None);
        assert_eq!(diagnostic, None);
        let body = result.result.expect("sort response body");
        assert_eq!(
            body.kind,
            wire::SxbContractClosureResponseBodyV1KindV1::StringList
        );
        assert_eq!(
            body.string_list_response
                .expect("string list response")
                .values,
            Some(vec!["SYM-A".to_owned(), "SYM-Z".to_owned()])
        );
    }
}
