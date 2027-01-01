//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/lib.rs
//! Crate：sxb-application
//!
//! 职责：
//!   在账本、现金订单 owner 和持仓批次 owner 之间协调一次 ACCOUNTS 写入，并承载成交记录、阶段 3 证据、账本和六域保存组合值。
//!
//! 边界与不变量：
//!   只做进程内应用协调，不直接访问游戏、UI、JNI 或存档回调；文件系统仅经注入端口访问，
//!   物理 StateStore 写入和多线程锁由外层负责。
//!
//! 已知风险：
//!   回调内会替换经过校验的 owner 克隆，分配量可能偏高；聚合锁、物理代发布和崩溃恢复尚未覆盖。
//!
//! 最近修改：2026-12-30
//! SXB-RUST-FILE-HEADER:END
#![deny(missing_docs)]

use std::error::Error;
use std::fmt::{Display, Formatter};
use std::sync::Arc;
use sxb_ledger::{
    AtomicPublication, AtomicPublicationError, AtomicPublicationStatus, AtomicTransactionRequest,
    CommitResult, InMemoryStagedLedger, LedgerError, LedgerPartitionVersion, LedgerSnapshot,
    LedgerTransaction,
};
use sxb_orders::{
    CashFillExecutionCommandV1, CashTradingTickCommandV1, InMemoryOrderOwner, OrderReasonCode,
    OrderResultV1, PositionLotV1, RuntimeCashOrderSnapshotV1,
};
use sxb_positions::{InMemoryPositionLotStore, PositionLotCandidate, RuntimePositionSnapshotV1};
use sxb_statestore::AccountsPartV1;
use sxb_types::GenerationId;

mod account_valuation;
mod automatic_monthly_report_effect;
mod campaign_start_configuration;
mod cash_buy_reservation_estimator;
mod cash_order_ticket_factory;
mod cash_sellable_quantity;
mod committed_stock_risk_projection;
mod commodity_cashflow_ledger;
mod company_catalog_candidate_directory;
mod company_catalog_instrument_eligibility;
mod company_catalog_lifecycle_migration;
mod company_catalog_runtime_rekey;
mod company_category;
mod company_contract_rules;
mod company_financial_projection;
mod company_lifecycle_terminal_status;
mod company_news_archive;
mod company_news_projection;
mod company_runtime_naming;
mod company_signal_balance;
mod company_valuation_gap;
mod conflict_adaptation;
mod contract_text;
mod credit_amount_formatter;
mod diagnostic_report;
mod director_training_label_projector;
mod dividend_ledger;
mod dividend_ui_projection;
mod dividend_ui_view_projection;
mod economy_commodity_policy;
mod economy_company_observation_factory;
mod economy_company_projection;
mod economy_metric_allocation;
mod economy_observation_assembly;
mod economy_sector_classifier;
mod equity_market_liquidity_policy;
mod equity_valuation;
mod fill_closure;
mod fill_ledger_economics;
mod fill_record;
mod fill_stage3;
mod fund_ledger;
mod fundamental_price_anchor;
mod game_observation_source_projection;
mod generation_assembly;
mod holding_price_display;
mod host_runtime_bootstrap;
mod industry_disruption_valuation;
mod ledger_tick;
mod live_committed_transaction;
mod live_market_advance;
mod live_market_intraday_history;
mod live_market_price_history;
mod live_market_price_path;
#[cfg(test)]
mod live_market_session_tests;
mod live_market_state;
mod live_runtime;
#[path = "live_runtime_codec_v2.rs"]
mod live_runtime_codec;
mod live_runtime_risk;
mod live_termination;
mod market_activity_projection;
mod market_day_open_derivation;
mod market_performance_period;
mod market_period_return;
mod market_return_presentation;
mod market_session_codec;
mod market_wave_dynamics;
mod merged_settings_json;
mod monthly_dividend_income_projection;
mod monthly_dividend_wallet_candidates;
mod npc_equity_bootstrap;
mod npc_equity_bootstrap_valuation;
mod official_close;
mod opening_balance_bootstrap;
mod opening_balance_journal;
mod participant_attribution_projection;
mod participant_contract_hashes;
mod participant_day_accumulator;
mod participant_derived_tick_projection;
mod participant_deterministic_signal;
mod participant_flow_engine;
mod participant_flow_policy;
mod participant_market_bootstrap;
mod participant_market_day_plan;
mod participant_signal_selection;
pub mod pending_public_events;
mod player_numeric_input;
mod player_settings_policy;
mod price_chart_calculations;
mod price_chart_overlays;
mod price_chart_projected_series;
mod price_chart_render_series;
mod price_chart_trade_summary_projection;
mod price_chart_viewports;
mod price_direction_color_convention;
mod product_index_definition_planner;
pub mod production_diagnostics;
mod public_market_signal_interpreter;
mod public_market_signal_sources;
mod risk_event_timeline_projection;
mod runtime_composition_identity;
mod runtime_fill_portfolio_snapshot;
mod runtime_fill_portfolio_snapshot_codec;
mod runtime_fill_snapshot;
mod runtime_fill_snapshot_codec;
mod runtime_market_part;
mod rust_authority_history_owner;
mod rust_authority_journal_owner;
mod rust_authority_save_snapshot;
mod rust_authority_save_snapshot_codec;
mod save_reload;
mod sector_bourse_journal;
mod source_pressure;
mod terminal_acceptance_report_projection;
mod terminal_display_settings_policy;
mod ui_data_chain_validator;
mod wallet_credit_limit_policy;
mod wallet_effect_spine;
mod wallet_journal;
mod wallet_short_transaction;

pub use account_valuation::{
    account_unrealized_pnl_summary, AccountPnlPositionV1, AccountPnlSummaryV1,
    UnrealizedPnlDirectionV1,
};
pub use automatic_monthly_report_effect::{
    AutomaticMonthlyReportClaimViewV1, AutomaticMonthlyReportEffectErrorCodeV1,
    AutomaticMonthlyReportEffectErrorV1, AutomaticMonthlyReportEffectOwnerV1,
    AutomaticMonthlyReportHostPlanV1, AutomaticMonthlyReportOutcomeV1,
};
pub use campaign_start_configuration::{
    CampaignStartConfigurationErrorV1, CampaignStartConfigurationV1,
};
pub use cash_buy_reservation_estimator::{
    estimate_cash_buy_reservation, maximum_affordable_cash_buy_quantity,
    CashBuyReservationEstimateV1,
};
pub use cash_order_ticket_factory::{
    create_cash_order_ticket, CashOrderTicketAdvancedSpecInputV1, CashOrderTicketFactoryErrorV1,
    CashOrderTicketFactoryInputV1, CashOrderTicketQuoteInputV1, CashOrderTicketTrailingStopInputV1,
};
pub use cash_sellable_quantity::{cash_sellable_long_units, CashSellableQuantityErrorV1};
pub use committed_stock_risk_projection::{
    evaluate_committed_stock_risk, CommittedStockRiskLotV1, CommittedStockRiskMarketV1,
};
pub use commodity_cashflow_ledger::{
    commodity_cashflow_transaction, validate_commodity_cashflow_transaction,
    CommodityCashflowLedgerErrorCodeV1, CommodityCashflowLedgerErrorV1,
    CommodityCashflowLedgerPlanV1,
};
pub use company_catalog_candidate_directory::{
    company_catalog_candidates, CompanyCandidateCatalogEntryV1, CompanyCandidateIdentityV1,
    CompanyCatalogCandidateErrorV1, CompanyCatalogOriginV1, CompanyIdentityAggregationKindV1,
};
pub use company_catalog_instrument_eligibility::{
    company_catalog_public_group_key, CompanyCatalogEligibilityEntryV1,
    CompanyCatalogEligibilityIdentityV1, CompanyCatalogInstrumentEligibilityErrorV1,
};
pub use company_catalog_lifecycle_migration::{
    migrate_company_catalog_lifecycle, CompanyCatalogLifecycleAliasV1,
    CompanyCatalogLifecycleMigrationErrorCodeV1, CompanyCatalogLifecycleMigrationErrorV1,
    CompanyCatalogLifecycleMigrationResultV1, CompanyCatalogLifecycleMigrationStatusV1,
    CompanyCatalogLifecyclePlanItemV1, CompanyCatalogLifecyclePlanV1,
};
pub use company_catalog_runtime_rekey::CompanyCatalogRustRekeyV1;
pub use company_contract_rules::{
    company_catalog_continuation_enabled, company_catalog_market_set,
    company_identity_requires_legacy_continuation, resolve_company_category_v1,
    CompanyContractRuleErrorV1,
};
pub use company_financial_projection::{
    company_financial_projection, company_financial_quarter_bars, model_monthly_income_minor_units,
    CompanyFinancialMetricV1, CompanyFinancialProjectionV1, CompanyFinancialQuarterBarV1,
};
pub use company_lifecycle_terminal_status::{
    company_lifecycle_terminal_status, CompanyLifecycleTerminalStatusErrorV1,
    CompanyLifecycleTerminalStatusV1,
};
pub use company_news_archive::{
    compare_company_news_archive_entries, validate_company_news_archive_entry_identity,
    CompanyNewsArchiveEntryKindV1, CompanyNewsArchiveEntryV1, CompanyNewsArchiveErrorV1,
    CompanyNewsArchivePageV1, CompanyNewsArchiveSnapshotV1,
};
pub use company_news_projection::{
    project_company_condition_news_rows, project_company_news_feed,
    project_company_news_feed_for_company, CompanyConditionNewsRowV1, CompanyNewsArchiveInputV1,
    CompanyNewsCommodityInputV1, CompanyNewsConditionInputV1, CompanyNewsFeedRowV1,
    CompanyNewsMarketInputV1, CompanyNewsProjectionErrorV1, CompanyNewsRowKindV1,
    CompanyNewsSignalInputV1,
};
pub use company_runtime_naming::{
    generate_company_runtime_catalog_v1, CompanyRuntimeNamingErrorV1,
    CompanyRuntimeNamingRequestV1, CompanyRuntimeNamingResultV1, FactionCompanyPolicyEntryV1,
    FactionCompanyPolicyV1, FactionIndustryEvidenceV1, FactionNamingDiagnosticV1,
    FactionNamingObservationV1, COMPANY_RUNTIME_GENERATED_CATALOG_SOURCE_V1,
    COMPANY_RUNTIME_GENERATED_RUNTIME_STATE_V1, COMPANY_RUNTIME_NAMING_POLICY_VERSION_V1,
};
pub use company_signal_balance::{
    company_signal_balance, CompanySignalBalanceErrorV1, CompanySignalBalanceV1,
    CompanySignalInputV1,
};
pub use company_valuation_gap::{
    company_valuation_gap, CompanyValuationDisruptionV1, CompanyValuationGapErrorV1,
    CompanyValuationGapInputV1, CompanyValuationGapOutcomeV1, CompanyValuationMetricV1,
    CompanyValuationSectorRoleV1,
};
pub use conflict_adaptation::{
    advance_conflict_adaptation, default_conflict_adaptation_policy,
    initialize_conflict_adaptation, ConflictAdaptationErrorV1, ConflictAdaptationPolicyFactV1,
    ConflictAdaptationPolicyProjectionV1, ConflictAdaptationProjectionV1,
    ConflictAdaptationStateFactV1, ConflictPublicSignalFactV1,
};
pub use credit_amount_formatter::{format_credit_amount, CreditAmountFormatModeV1};
pub use diagnostic_report::{
    render_compact_failure_diagnostic, render_diagnostic_report, CompactFailureChainErrorV1,
    CompactFailureDiagnosticTextV1, DiagnosticCommandParseErrorV1, DiagnosticCommandV1,
    DiagnosticPersistenceStatusV1, DiagnosticSaveEventV1, FailureTypeChainV1,
};
pub use director_training_label_projector::{
    project_director_training_labels, project_standard_director_training_labels,
    DirectorTrainingLabelErrorV1, DirectorTrainingLabelV1, DirectorTrainingPricePointV1,
    MAX_HORIZON_DAYS, STANDARD_HORIZONS,
};
pub use dividend_ledger::{
    dividend_accrual_transaction, dividend_payment_item_transaction, dividend_payment_transaction,
    DividendLedgerErrorCodeV1, DividendLedgerErrorV1, DividendPaymentPlanV1,
};
pub use dividend_ui_projection::{
    project_dividend_ui, DividendUiActionInputV1, DividendUiClaimInputV1,
    DividendUiPaymentItemInputV1, DividendUiPaymentProjectionV1, DividendUiProjectionErrorV1,
    DividendUiProjectionInputV1, DividendUiProjectionV1, DividendUiReceiptInputV1,
    DividendUiStateV1,
};
pub use dividend_ui_view_projection::{
    project_dividend_ui_view, DividendUiProjectedActionV1, DividendUiSourceActionV1,
    DividendUiSourceClaimV1, DividendUiSourcePaymentItemV1, DividendUiSourceReceiptV1,
    DividendUiSourceViewV1, DividendUiViewProjectionErrorV1, DividendUiViewProjectionV1,
};
pub use economy_commodity_policy::{
    classify_commodity_for_company, commodity_categories, has_commodity_supply_evidence,
    is_approved_company_sector, is_eligible_company_commodity, is_excluded_company_commodity,
    is_new_company_sector, CommodityPolicyInputV1, CommoditySectorAssignmentV1,
    APPROVED_COMPANY_SECTORS_V1, COMMODITY_ANCHOR_CATEGORY_V1, NEW_COMPANY_SECTORS_V1,
    ORIGINAL_COMPANY_SECTORS_V1,
};
pub use economy_company_observation_factory::{
    create_economy_company_observation_batch, create_fallback_company_observation_batch,
    project_economy_company_observations, EconomyCompanyObservationErrorV1,
    EconomyCompanyObservationProjectionFactV1, EconomyCompanyObservationSourceFactV1,
    EconomyCompanyObservationSourceKindV1, FallbackCompanyObservationIdentityFactV1,
};
pub use economy_company_projection::{
    canonicalize_economy_company_projection_policy, create_catalog_equity_instrument_link,
    create_equity_instrument_link, default_economy_company_projection_policy_fact_v1,
    project_economy_company_batch, project_economy_company_batch_with_mobile_adjustments,
    select_unique_catalog_company_indices, EconomyCompanyCatalogSelectionFactV1,
    EconomyCompanyExclusionReasonV1, EconomyCompanyExclusionV1,
    EconomyCompanyMobileIncomeAdjustmentFactV1, EconomyCompanyProjectionAggregationKeyFactV1,
    EconomyCompanyProjectionBatchV1, EconomyCompanyProjectionClassificationBatchFactV1,
    EconomyCompanyProjectionClassificationFactV1, EconomyCompanyProjectionErrorV1,
    EconomyCompanyProjectionObservationFactV1, EconomyCompanyProjectionOperationalEvidenceFactV1,
    EconomyCompanyProjectionPolicyFactV1, EconomyCompanyProjectionPolicyV1,
    EconomyCompanyProjectionSourceV1, EconomyCompanyProjectionV1, EconomyIndustryKindV1,
    EconomyMetricAggregateV1, EquityInstrumentLinkV1,
};
pub use economy_metric_allocation::{allocate_economy_metric, EconomyMetricAllocationErrorV1};
pub use economy_observation_assembly::{
    assemble_economy_company_day_initialization,
    assemble_economy_company_day_initialization_with_mobile_markets,
    assemble_economy_company_day_observation,
    assemble_economy_company_day_observation_from_classification,
    assemble_economy_company_day_observation_from_classification_with_mobile_markets,
    assemble_economy_company_day_observation_with_mobile_markets,
    canonicalize_economy_aggregation_key_v1, canonicalize_economy_classification_batch_v1,
    canonicalize_economy_commodity_observation_v1, canonicalize_economy_industry_observation_v1,
    canonicalize_economy_sector_classification_v1, canonicalize_economy_sector_definition_v1,
    canonicalize_economy_source_mod_ids_v1, classify_economy_market_observations,
    exclude_mobile_market_classifications, normalize_mobile_market_ids, operating_npc_industry_v1,
    EconomyCommodityObservationProjectionV1, EconomyCompanyBootstrapFallbackFactV1,
    EconomyCompanyCoverageFactV1, EconomyCompanyDayObservationAssemblyV1,
    EconomyHostCommodityObservationV1, EconomyHostIndustryObservationV1,
    EconomyHostMarketObservationV1, EconomyIndustryObservationProjectionV1,
    EconomyObservationAssemblyErrorV1, EconomyObservationCompletenessFactV1,
    EconomySectorClassificationBatchProjectionV1, EconomySectorClassificationResultProjectionV1,
};
pub use economy_sector_classifier::{
    classify_economy_sectors, EconomyAggregationKindV1, EconomyClassificationStatusV1,
    EconomyClassifierErrorV1, EconomyCommodityObservationFactV1, EconomyIndustryObservationFactV1,
    EconomyRuleCriteriaV1, EconomySectorClassificationDecisionV1, EconomySectorDefinitionV1,
    EconomySectorRoleV1, EconomySectorRuleFactV1, EconomySectorRuleProviderFactV1,
};
pub use equity_market_liquidity_policy::{
    project_equity_market_liquidity_policy, EquityMarketLiquidityPolicyErrorV1,
    EquityMarketLiquidityPolicyProjectionV1, EQUITY_DAILY_LIQUIDITY_MODEL_ID,
    MAXIMUM_DAILY_VOLUME_UNITS,
};
pub use equity_valuation::{
    compute_bootstrap_disruption_evidence_hash_v1, compute_bootstrap_valuation_evidence_hash_v1,
    EquityValuationBatchV1, EquityValuationBookValuePolicyV1, EquityValuationCandidateV1,
    EquityValuationConfidencePolicyV1, EquityValuationEarningsPolicyV1, EquityValuationErrorV1,
    EquityValuationInputV1, EquityValuationLifecycleGateV1, EquityValuationLifecycleV1,
    EquityValuationMetricV1, EquityValuationPolicyV1, EquityValuationProjectionV1,
    EquityValuationRelativePolicyV1, EquityValuationRevenuePolicyV1, EquityValuationServiceV1,
    FairValueRangeV1, RelativeValuationInputV1, ValuationArithmeticV1, ValuationCandidateStatusV1,
    ValuationComponentV1, ValuationMethodKindV1, ValuationQualityV1, ValuationReasonCodeV1,
    EQUITY_VALUATION_CANONICAL_ENCODING_VERSION, EQUITY_VALUATION_SCHEMA_VERSION,
};
pub use fill_record::FillStagedCommitRecordV1;
pub use fill_stage3::FillStagedCommitStage3EvidenceV1;
pub use fund_ledger::{
    fund_settlement_transaction, FundLedgerErrorCodeV1, FundLedgerErrorV1,
    FundSettlementLedgerPlanV1,
};
pub use fundamental_price_anchor::{
    converge_fundamental_price, FundamentalPriceAnchorErrorV1,
    DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM, DOWNSIDE_ANCHOR_CONVERGENCE_PPM,
    UPSIDE_ANCHOR_CONVERGENCE_PPM,
};
pub use game_observation_source_projection::{
    project_game_observation_sources_v1, GameCommodityObservationSourceV1,
    GameIndustryObservationSourceV1, GameMarketConditionObservationSourceV1,
    GameMarketObservationSourceV1, GameObservationSourceProjectionErrorV1,
    GameObservationSourcesProjectionV1, GameObservationSourcesV1,
    GamePriceUpdateObservationSourceV1, GamePriceUpdateStateV1, GamePublicEventObservationSourceV1,
    IndustryDisruptionEvidenceProjectionV1, IndustryDisruptionEvidenceSourceOutcomeV1,
    IndustryDisruptionEvidenceSourceV1, ProjectedIndustryObservationV1,
    ProjectedObservationSourceHashV1,
};
pub use generation_assembly::{
    decode_history_part, DecodedGenerationOwnersV1, GenerationAssemblyRequestV1,
    GenerationAssemblyServiceV1, GenerationAssemblyV1, GenerationOwnerPayloadsV1,
    GenerationPublicationAssemblyV1, HistoryPartV1, LegacyHistoryPartV1,
};
pub use holding_price_display::holding_average_cost_price_text;
pub use host_runtime_bootstrap::{
    decode_host_runtime_bootstrap_json, decode_host_runtime_bootstrap_protocol,
    HostRuntimeBootstrapErrorCodeV1, HostRuntimeBootstrapErrorV1, HostRuntimeBootstrapResultV1,
};
pub use industry_disruption_valuation::{
    lost_income_minor_units_v1, project_industry_disruption_for_companies_v1,
    project_industry_disruption_for_company_v1, project_industry_disruption_from_observations_v1,
    project_industry_disruption_v1, revalue_industry_disruption_v1,
    IndustryDisruptionClassificationV1, IndustryDisruptionCompanyProjectionV1,
    IndustryDisruptionDeltaKindV1, IndustryDisruptionDeltaReasonV1, IndustryDisruptionErrorCodeV1,
    IndustryDisruptionErrorV1, IndustryDisruptionFacilityDeltaV1,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionFacilityValuationV1,
    IndustryDisruptionObservationV1, IndustryDisruptionProjectionV1, IndustryDisruptionReasonV1,
    IndustryDisruptionRevaluationV1, DAYS_PER_MONTH_V1, INDUSTRY_DISRUPTION_POLICY_VERSION_V1,
    MILLI_DAYS_PER_DAY_V1, ONE_DAY_MILLI_V1, ONE_HUNDRED_TWENTY_DAY_MILLI_V1, SIXTY_DAY_MILLI_V1,
};
pub use ledger_tick::{market_ledger_tick, LedgerTickError};
pub use live_committed_transaction::{
    live_committed_state_hash, live_committed_state_hash_v2, live_committed_state_hash_v3,
    live_committed_state_hash_v4, live_committed_state_hash_v5,
};
pub use live_market_advance::{
    advance_live_market_session, validate_live_market_side_domain_clock_state,
    LiveCompanyDayObservationV1, LiveMarketAdvanceCompanyDayV1, LiveMarketAdvanceDividendServiceV1,
    LiveMarketAdvanceFundServiceV1, LiveMarketAdvanceOpenDayV1, LiveMarketAdvanceOutcomeV1,
    LiveMarketAdvancePlanV1, LiveMarketAdvancePositionV1, LiveMarketAdvanceResultV1,
    LiveMarketAdvanceTickV1, LiveMarketSideDomainStateV1,
};
pub use live_market_intraday_history::{LiveMarketIntradayHistoryV1, LiveMarketIntradaySampleV1};
pub use live_market_price_history::{
    LiveMarketPriceHistoryV1, LiveMarketPriceSampleV1, MAX_PRICE_HISTORY_READ_SAMPLES,
};
pub use live_market_price_path::{
    LiveInstrumentPricePathV1, LiveMarketPricePathStateV1, LivePricePathExecutionPolicyV1,
};
pub use live_market_state::{
    LiveFillImpactProjectionV1, LiveMarketAdvanceReceiptStoreV1, LiveMarketAdvanceReceiptV1,
    LiveMarketStateV1, LiveMarketViewV1, LiveOrderFillPreviewV1,
};
pub use live_runtime::{
    CommodityMarketEvidenceV1, CommodityTradePreviewV1, DebtRepaymentResultV1,
    DebtRepaymentStatusV1, LiveAccountBootstrapV1, LiveCashStockConfigV1, LiveCashStockRuntimeV1,
    LiveCashStockSnapshotV1, LiveCommodityExpiryOutcomeV1, LiveOrderPreviewV1, LiveRuntimeError,
    LiveRuntimeErrorCode, LiveTickAdvanceCommandV1, LiveTickAdvanceResultV1, LiveTickReceiptV1,
};
pub use live_runtime_codec::{
    decode_live_cash_stock_initialize_json, decode_live_cash_stock_snapshot,
    decode_live_cash_stock_snapshot_binary, decode_live_external_quotes_array_json,
    decode_live_quotes_array_json, encode_live_cash_stock_snapshot,
    encode_live_cash_stock_snapshot_binary,
};
pub use live_termination::{
    LiveTerminationSettlementCommandV1, LiveTerminationSettlementReceiptV1,
};
pub use market_activity_projection::project_market_activity_tick_units_v1;
pub use market_day_open_derivation::{
    apply_market_reference_move, apply_participant_flow_pressure,
};
pub use market_performance_period::{parse_market_performance_period, MarketPerformancePeriodV1};
pub use market_period_return::{
    market_period_reference_price_raw, MarketPeriodPriceSampleV1, MarketPeriodReturnErrorV1,
    MARKET_PERIOD_MAX_REFERENCE_STALENESS_DAYS,
};
pub use market_return_presentation::{
    project_market_return_presentation, MarketReturnPresentationV1, MarketReturnStatusV1,
};
pub use market_session_codec::{
    decode_live_market_state, decode_live_market_state_binary,
    decode_live_market_state_binary_with_state_hash_candidates, decode_market_impact_policy,
    decode_market_impact_policy_binary, decode_market_session_clock,
    decode_market_session_clock_binary, encode_live_market_state, encode_live_market_state_binary,
    encode_market_impact_policy, encode_market_impact_policy_binary, encode_market_session_clock,
    encode_market_session_clock_binary, market_advance_request_hash,
};
pub use market_wave_dynamics::{
    market_session_range_v1, market_wave_move_bps_v1, MARKET_WAVE_MODEL_VERSION,
};
pub use merged_settings_json::{
    parse_merged_settings_json, MergedCommodityContractSettingsV1, MergedCompanyNamesSettingsV1,
    MergedCompanySettingsV1, MergedMarketSettingsV1, MergedOrderSettingsV1,
    MergedPlayerSettingsSnapshotV1, MergedProductIndexSettingsV1, MergedProductsSettingsV1,
    MergedSettingsJsonErrorV1, MergedSettingsJsonSnapshotV1, MergedTerminalDisplaySettingsV1,
    MergedTerminalTradingSettingsV1,
};
pub use monthly_dividend_income_projection::{
    default_monthly_dividend_income_projection, project_monthly_dividend_income,
    project_monthly_operating_dividend_income, MonthlyDividendCompanyInputV1,
    MonthlyDividendIncomeLineV1, MonthlyDividendIncomeProjectionErrorV1,
    MonthlyDividendIncomeProjectionV1, MonthlyDividendMarkInputV1, MonthlyDividendPositionInputV1,
    DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM, MONTHLY_DIVIDEND_INCOME_POLICY_VERSION,
    MONTHLY_DIVIDEND_OPERATING_INCOME_POLICY_VERSION, MONTHLY_DIVIDEND_PAYOUT_RATIO_PPM,
};
pub use monthly_dividend_wallet_candidates::{
    freeze_monthly_dividend_wallet_candidates, MonthlyDividendWalletCandidateErrorV1,
};
pub use npc_equity_bootstrap::{
    bootstrap_npc_equity_lifecycle_policy_v1,
    compute_npc_equity_bootstrap_valuation_evidence_hash_v1, fallback_npc_equity_bootstrap_v1,
    plan_npc_equity_bootstrap_v1, select_npc_equity_bootstrap_fallback_v1,
    select_npc_equity_bootstrap_host_markets_v1, NpcEquityBootstrapDisruptionEvidenceV1,
    NpcEquityBootstrapDisruptionFacilityEvidenceV1, NpcEquityBootstrapErrorCodeV1,
    NpcEquityBootstrapErrorV1, NpcEquityBootstrapFallbackMarketFactV1,
    NpcEquityBootstrapFallbackSelectionV1, NpcEquityBootstrapLiquidityPolicyV1,
    NpcEquityBootstrapPlanV1, NpcEquityBootstrapSelectionV1, NpcEquityBootstrapValuationEvidenceV1,
    BOOTSTRAP_PLAN_PROJECTION_LOT_SIZE_UNITS_V1, BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
};
pub use npc_equity_bootstrap_valuation::{
    evaluate_npc_equity_bootstrap_valuation_v1, market_cap_credits, reference_price,
    reprice_disruption, NpcEquityBootstrapValuationErrorV1,
    NpcEquityBootstrapValuationEvaluationV1, NpcEquityBootstrapValuationPolicyV1,
    NpcEquityDisruptionRepricingV1, DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
    DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS, INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION,
    NPC_EQUITY_BOOTSTRAP_POLICY_VERSION,
};
pub use official_close::{
    OfficialCloseErrorV1, OfficialCloseHistoryV1, OfficialCloseSnapshotV1, OfficialCloseTickV1,
    MAX_OFFICIAL_CLOSE_TICKS_PER_DAY, OFFICIAL_CLOSE_POLICY_ID, OFFICIAL_CLOSE_POLICY_VERSION,
};
pub use opening_balance_bootstrap::{
    prepare_opening_balance_bootstrap, OpeningBalanceBootstrapErrorV1,
    OpeningBalanceBootstrapFactV1, OpeningBalanceBootstrapProjectionV1,
    OpeningBalanceBootstrapTransactionV1,
};
pub use opening_balance_journal::{
    decode_opening_journal, encode_opening_journal, OpeningBalanceClaimRequestV1,
    OpeningBalanceClaimStatusV1, OpeningBalanceClaimV1, OpeningBalanceIntentJournalSnapshotV1,
    OpeningBalanceIntentStatusV1, OpeningBalanceIntentV1,
};
pub use participant_attribution_projection::{
    participant_attribution_projection, ParticipantAttributionErrorV1,
    ParticipantAttributionInputV1, ParticipantAttributionProjectionV1,
    ParticipantAttributionSignalV1, ParticipantAttributionSourceV1, MAX_VISIBLE_SOURCES,
};
pub use participant_contract_hashes::public_market_signal_event_hash;
pub use participant_day_accumulator::{
    accumulate_participant_day, ParticipantDayAccumulatedStateV1,
    ParticipantDayAccumulationEntryFactV1, ParticipantDayAccumulationErrorV1,
    ParticipantDayAccumulationOpeningStateFactV1, ParticipantDayAccumulationPolicyFactV1,
};
pub use participant_derived_tick_projection::{
    project_participant_derived_tick, ParticipantDerivedTickContextFactV1,
    ParticipantDerivedTickProjectionErrorV1, ParticipantDerivedTickProjectionV1,
};
pub use participant_deterministic_signal::{
    participant_channel_signals, ParticipantChannelSignalsV1,
};
pub use participant_flow_engine::{
    project_participant_flow, ParticipantFlowEventFactV1, ParticipantFlowMetricsV1,
    ParticipantFlowOpenFactV1, ParticipantFlowPolicyFactV1, ParticipantFlowProjectionErrorV1,
    ParticipantFlowProjectionFactV1, ParticipantFlowStateFactV1,
};
pub use participant_flow_policy::{
    default_participant_flow_policy, ParticipantFlowPolicyErrorV1,
    ParticipantFlowPolicyProjectionV1,
};
pub use participant_market_bootstrap::{
    bootstrap_participant_market_day, ParticipantConflictStateSnapshotV1,
    ParticipantMarketBootstrapErrorV1, ParticipantMarketBootstrapFactV1,
    ParticipantMarketBootstrapPreviousContextFactV1, ParticipantMarketBootstrapProjectionV1,
    ParticipantPublicSignalBatchFactV1, ParticipantPublicSignalFactV1,
};
pub use participant_market_day_plan::{
    prepare_participant_market_day_plan, ParticipantMarketDayPlanErrorV1,
    ParticipantMarketDayPlanFactV1, ParticipantMarketDayPlanProjectionV1,
    ParticipantMarketEventFactV1, ParticipantPreviousFlowStateFactV1,
    ParticipantPreviousMarketContextFactV1,
};
pub use participant_signal_selection::{
    select_participant_market_signals, ParticipantSignalPayloadFactV1,
    ParticipantSignalSelectionErrorV1, ParticipantSignalSelectionFactV1,
};
pub use player_numeric_input::{
    parse_player_credits, parse_player_percent_bps, parse_player_price_raw, parse_player_quantity,
    PlayerNumericInputErrorV1,
};
pub use player_settings_policy::{
    resolve_commodity_contract_settings, resolve_company_catalog_name_overrides,
    resolve_company_display_name_overrides, resolve_company_settings,
    resolve_market_runtime_settings, resolve_order_settings, resolve_product_index_settings,
    resolve_stock_only_product_scope, resolve_terminal_trading_settings,
    terminal_trading_settings_configuration_hash_v1, CommodityContractSettingsInputV1,
    CommodityContractSettingsPolicyV1, CompanyCatalogNameSettingsInputV1,
    CompanyCatalogNameSettingsPolicyV1, CompanyDisplayNameSettingsInputV1,
    CompanyDisplayNameSettingsPolicyV1, CompanySettingsInputV1, CompanySettingsPolicyV1,
    MarketRuntimeSettingsInputV1, MarketRuntimeSettingsPolicyV1, MarketRuntimeSettingsResolutionV1,
    OrderSettingsInputV1, OrderSettingsPolicyV1, ProductIndexSettingsInputV1,
    ProductIndexSettingsPolicyV1, TerminalTimeInForceV1, TerminalTradingSettingsInputV1,
    TerminalTradingSettingsPolicyV1,
};
pub use price_chart_calculations::{
    calculate_price_chart_axis_ticks, calculate_price_chart_kdj, calculate_price_chart_macd,
    calculate_price_chart_moving_average, price_chart_nice_step, project_price_chart_axis_model,
    PriceChartAxisModelCandleV1, PriceChartAxisModelTickV1, PriceChartAxisTickV1,
    PriceChartCalculationErrorV1, PriceChartKdjSeriesV1, PriceChartMacdSeriesV1,
};
pub use price_chart_overlays::{
    project_price_chart_event_markers, project_price_chart_overlays, PriceChartEventMarkerCandleV1,
    PriceChartEventMarkerErrorV1, PriceChartEventMarkerInputV1, PriceChartEventMarkerV1,
    PriceChartOverlayInputV1, PriceChartOverlayKindV1, PriceChartOverlayProjectionErrorV1,
    PriceChartOverlayV1,
};
pub use price_chart_projected_series::{
    project_price_chart_series, PriceChartCandleV1, PriceChartExtremumV1, PriceChartPeriodV1,
    PriceChartProjectedSeriesErrorV1, PriceChartSampleV1,
};
pub use price_chart_render_series::{
    build_price_chart_render_series, build_visible_price_chart_render_series,
    PriceChartIndicatorV1, PriceChartRenderCandleV1, PriceChartRenderSeriesErrorV1,
    PriceChartRenderSeriesV1,
};
pub use price_chart_trade_summary_projection::{
    price_chart_trade_summaries, PriceChartTradeEffectV1, PriceChartTradeInputV1,
    PriceChartTradeSideV1, PriceChartTradeSummaryErrorV1, PriceChartTradeSummaryV1,
};
pub use price_chart_viewports::{
    price_chart_price_viewport_apply, price_chart_price_viewport_from_state,
    price_chart_price_viewport_initial, price_chart_price_viewport_zoom_at,
    price_chart_viewport_create, price_chart_viewport_follow_latest, price_chart_viewport_initial,
    price_chart_viewport_pan_newer, price_chart_viewport_pan_older, price_chart_viewport_preset,
    price_chart_viewport_reset, price_chart_viewport_with_total_points,
    price_chart_viewport_zoom_at, price_chart_viewport_zoom_in, price_chart_viewport_zoom_out,
    PriceChartPriceRangeV1, PriceChartPriceViewportV1, PriceChartViewportErrorV1,
    PriceChartViewportRangeV1, PriceChartViewportV1, PRICE_CHART_PRICE_VIEWPORT_MAX_ZOOM,
    PRICE_CHART_PRICE_VIEWPORT_MIN_ZOOM, PRICE_CHART_VIEWPORT_DEFAULT_VISIBLE_POINTS,
    PRICE_CHART_VIEWPORT_MIN_VISIBLE_POINTS,
};
pub use price_direction_color_convention::PriceDirectionColorConventionV1;
pub use product_index_definition_planner::{
    plan_product_index_definitions, ProductIndexCompanyFactV1, ProductIndexComponentV1,
    ProductIndexDefinitionV1, ProductIndexInstrumentLifecycleV1, ProductIndexKindV1,
    ProductIndexMarketExistenceV1, ProductIndexObservationQualityV1, ProductIndexPlanErrorV1,
    ProductIndexPolicyV1,
};
pub use public_market_signal_interpreter::{
    interpret_public_market_signal, PublicMarketSignalBatchInputV1, PublicMarketSignalEventV1,
    PublicMarketSignalInputV1, PublicMarketSignalInterpreterErrorV1,
};
pub use public_market_signal_sources::{
    adapt_public_market_signal_sources, assemble_production_public_market_signals,
    ProductionPublicMarketSignalProjectionV1, ProductionPublicMarketSignalSourcesRequestV1,
    ProductionPublicSignalSourceCoverageV1, PublicMarketClassificationInputV1,
    PublicMarketCommodityInputV1, PublicMarketCompanyInputV1, PublicMarketCompanySourceInputV1,
    PublicMarketConditionInputV1, PublicMarketEventInputV1, PublicMarketIndustryInputV1,
    PublicMarketObservationInputV1, PublicMarketPriceUpdateInputV1,
    PublicMarketSignalBatchOutputV1, PublicMarketSignalKindV1, PublicMarketSignalOutputV1,
    PublicMarketSignalSourcesErrorV1, PublicMarketSignalSourcesRequestV1, PublicPriceUpdateStateV1,
};
pub use risk_event_timeline_projection::{
    project_risk_event_timeline, RiskEventKindV1, RiskEventMarketInputV1,
    RiskEventOrderEventInputV1, RiskEventRiskResultInputV1, RiskEventSeverityV1,
    RiskEventTimelineErrorV1, RiskEventTimelineEventV1,
};
pub use runtime_composition_identity::{
    derive_runtime_identity_v1, recovered_portfolio_composition_hash_v1,
    MarketRuntimeConfigurationV1, RuntimeComponentIdentityV1, RuntimeCompositionErrorV1,
    RuntimeCompositionIdentityV1, RuntimeCompositionMarketV1, RUNTIME_COMPONENT_NAMES_V1,
};
pub use runtime_fill_portfolio_snapshot::RuntimeFillPortfolioSnapshotV1;
pub use runtime_fill_portfolio_snapshot_codec::{
    decode as decode_runtime_fill_portfolio_snapshot,
    decode_market_part as decode_runtime_fill_market_part,
    encode as encode_runtime_fill_portfolio_snapshot,
    encode_market_part as encode_runtime_fill_market_part,
};
pub use runtime_fill_snapshot::RuntimeFillSnapshotV1;
pub use runtime_fill_snapshot_codec::{
    decode as decode_runtime_fill_snapshot, encode as encode_runtime_fill_snapshot,
};
pub use runtime_market_part::RuntimeMarketPartV1;
pub use rust_authority_history_owner::RustAuthorityHistoryOwnerV1;
pub use rust_authority_journal_owner::RustAuthorityJournalOwnerV1;
pub use rust_authority_save_snapshot::{
    RustAuthorityDomainReadinessV1, RustAuthorityDomainRouteV1, RustAuthorityDomainStatusV1,
    RustAuthorityGenerationAssemblyV1, RustAuthorityOwnerV1, RustAuthorityPublicationAssemblyV1,
    RustAuthorityRootBindingV1, RustAuthoritySaveBlockerV1, RustAuthoritySaveErrorCodeV1,
    RustAuthoritySaveErrorV1, RustAuthoritySaveSnapshotV1, RUST_AUTHORITY_DOMAIN_ROUTES_V1,
};
pub use rust_authority_save_snapshot_codec::{
    decode_rust_authority_save_snapshot, encode_rust_authority_save_snapshot,
    MAX_RUST_AUTHORITY_SAVE_SNAPSHOT_BYTES_V1,
};
pub use save_reload::{
    SaveReloadErrorCodeV1, SaveReloadErrorV1, SaveReloadOutcomeV1, SaveReloadRequestV1,
    SaveReloadServiceV1,
};
pub use sector_bourse_journal::{
    decode_sector_bourse_journal, encode_sector_bourse_journal, CompanyCatalogBindingV1,
    SectorBourseJournalSnapshotV1,
};
pub use source_pressure::effective_pressure_delta_bps;
pub use terminal_acceptance_report_projection::{
    normalize_acceptance_check, project_acceptance_report, AcceptanceCheckInputV1,
    AcceptanceCheckStatusV1, AcceptanceCheckV1, AcceptanceReportErrorV1,
    AcceptanceReportProjectionV1,
};
pub use terminal_display_settings_policy::{
    resolve_terminal_display_settings, PlayerFactionColorPresetV1, TerminalDisplaySettingsInputV1,
    TerminalDisplaySettingsResolutionV1, TerminalDisplaySettingsV1,
    TerminalDisplaySettingsWarningV1, TerminalWorkspaceV1,
};
pub use ui_data_chain_validator::{
    parse_ui_data_chain_manifest_json, validate_ui_data_chain, validate_ui_data_chain_json,
    UiActionContractV1, UiActionPostconditionV1, UiDataChainEntryKindV1, UiDataChainEntryV1,
    UiDataChainErrorCodeV1, UiDataChainHandlersV1, UiDataChainInventoryItemV1,
    UiDataChainInventoryV1, UiDataChainManifestV1, UiDataChainSourceOwnerV1, UiDataChainSourceV1,
    UiDataChainStateV1, UiDataChainValidationReportV1, UiDataChainValidationSummaryV1,
    UiDataChainViolationV1, UiDecorationConstantV1, UiReadOnlyViewModelV1, UiStrictParserV1,
    UiViewportContractV1, UiViewportOverflowPolicyV1, UI_DATA_CHAIN_MANIFEST_SCHEMA_VERSION_V1,
};
pub use wallet_credit_limit_policy::{
    resolve_wallet_credit_limit_policy, wallet_credit_limit_allows, WalletCreditLimitPolicyV1,
    EXTENDED_MAX_BALANCE_MINOR_UNITS, ORIGINAL_MAX_BALANCE_MINOR_UNITS, ORIGINAL_MAX_WHOLE_CREDITS,
    WALLET_CREDIT_LIMIT_POLICY_VERSION_V1,
};
pub use wallet_effect_spine::{
    WalletEffectCallbackDispositionV1, WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1,
    WalletEffectCandidateSourceV1, WalletEffectCandidateV1, WalletEffectCommitErrorV1,
    WalletEffectCompensationDispatchV1, WalletEffectDirectionV1, WalletEffectDispatchV1,
    WalletEffectErrorCodeV1, WalletEffectErrorV1, WalletEffectKindV1, WalletEffectRequestV1,
    WalletEffectSpineV1, WalletEffectStateV1, WALLET_EFFECT_POSTING_DOMAIN_V1,
};
pub use wallet_journal::{
    decode_wallet_journal, encode_wallet_journal, SagaState, WalletIntent,
    WalletSagaJournalSnapshotV1, WalletSagaMode, WalletSnapshot,
};
pub use wallet_short_transaction::{
    WalletShortTransactionCandidateV1, WalletShortTransactionCommitErrorV1,
    WalletShortTransactionCompensationOutcomeV1, WalletShortTransactionCompensationV1,
    WalletShortTransactionCompleteOutcomeV1, WalletShortTransactionErrorV1,
    WalletShortTransactionFenceV1, WalletShortTransactionModeV1, WalletShortTransactionOutcomeV1,
    WalletShortTransactionOwnerV1, WalletShortTransactionPlanViewV1,
    WalletShortTransactionPreparationV1, WalletShortTransactionRequestV1,
    WalletShortTransactionResultV1, WalletShortTransactionStatusKindV1,
    WalletShortTransactionStatusV1,
};

/// 应用协调层的稳定错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ApplicationError {
    code: ApplicationErrorCode,
    diagnostic: Option<String>,
}

impl ApplicationError {
    pub(crate) fn new(code: ApplicationErrorCode, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: Some(diagnostic.into()),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> ApplicationErrorCode {
        self.code
    }

    /// 返回可选诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> Option<&str> {
        self.diagnostic.as_deref()
    }
}

impl Display for ApplicationError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self.code {
            ApplicationErrorCode::Ledger => "ledger operation failed",
            ApplicationErrorCode::Order => "order operation failed",
            ApplicationErrorCode::Position => "position operation failed",
            ApplicationErrorCode::Fill => "fill contract operation failed",
            ApplicationErrorCode::StateStore => "StateStore operation failed",
            ApplicationErrorCode::OrderRejected => "order command was rejected",
            ApplicationErrorCode::AtomicPublication => "cross-owner publication failed",
            ApplicationErrorCode::RecoveryRequired => "cross-owner recovery is required",
        })?;
        if let Some(diagnostic) = &self.diagnostic {
            write!(formatter, ": {diagnostic}")?;
        }
        Ok(())
    }
}

impl Error for ApplicationError {}

/// 应用错误的稳定类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ApplicationErrorCode {
    /// 账本校验或发布失败。
    Ledger,
    /// 订单 owner 校验或发布失败。
    Order,
    /// 持仓 owner 校验或发布失败。
    Position,
    /// 成交记录、证据或闭包校验失败。
    Fill,
    /// ACCOUNTS 载荷校验失败。
    StateStore,
    /// 语义订单结果携带拒绝。
    OrderRejected,
    /// 账本或回调发布失败，聚合状态已经恢复。
    AtomicPublication,
    /// 跨 owner 发布可能留下部分修改的 owner。
    RecoveryRequired,
}

/// 由一个协调写者管理的内存 ACCOUNTS 运行时。
#[derive(Clone, Debug)]
pub struct AccountsRuntimeV1 {
    // 三个账户子 owner 按需写时复制；跨日候选克隆只共享只读历史，首次真实写入才复制单域。
    ledger: Arc<InMemoryStagedLedger>,
    positions: Arc<InMemoryPositionLotStore>,
    orders: Arc<InMemoryOrderOwner>,
}

impl AccountsRuntimeV1 {
    /// 从三个不可变 owner 快照恢复完整 ACCOUNTS 运行时。
    pub fn restore(
        ledger: &LedgerSnapshot,
        positions: &RuntimePositionSnapshotV1,
        orders: &RuntimeCashOrderSnapshotV1,
    ) -> Result<Self, ApplicationError> {
        Ok(Self {
            ledger: Arc::new(
                InMemoryStagedLedger::restore_snapshot(ledger)
                    .map_err(|failure| child_error(ApplicationErrorCode::Ledger, failure))?,
            ),
            positions: Arc::new(
                InMemoryPositionLotStore::restore_snapshot(positions)
                    .map_err(|failure| child_error(ApplicationErrorCode::Position, failure))?,
            ),
            orders: Arc::new(
                InMemoryOrderOwner::restore_snapshot(orders.clone())
                    .map_err(|failure| child_error(ApplicationErrorCode::Order, failure))?,
            ),
        })
    }

    /// 返回已提交账本 owner。
    #[must_use]
    pub fn ledger(&self) -> &InMemoryStagedLedger {
        self.ledger.as_ref()
    }

    /// 直接提交一笔经过完整校验的账本交易，不改变订单或持仓 owner。
    pub(crate) fn commit_ledger_transaction(
        &mut self,
        transaction: LedgerTransaction,
    ) -> Result<CommitResult, LedgerError> {
        Arc::make_mut(&mut self.ledger).commit_direct(transaction)
    }

    /// 返回已提交持仓 owner。
    #[must_use]
    pub fn positions(&self) -> &InMemoryPositionLotStore {
        self.positions.as_ref()
    }

    /// 返回已提交订单 owner。
    #[must_use]
    pub fn orders(&self) -> &InMemoryOrderOwner {
        self.orders.as_ref()
    }

    pub(crate) fn orders_mut(&mut self) -> &mut InMemoryOrderOwner {
        Arc::make_mut(&mut self.orders)
    }

    /// 用已验证的账本 owner 和持仓快照一次性替换 ACCOUNTS 内的两个持久化投影。
    ///
    /// 调用方必须先在同一私有候选上完成账本与持仓校验；本方法不执行额外业务判断，
    /// 但会拒绝无法恢复的持仓快照，确保不会发布半恢复的 holder。
    pub(crate) fn replace_ledger_and_positions(
        &mut self,
        ledger: InMemoryStagedLedger,
        positions: &RuntimePositionSnapshotV1,
    ) -> Result<(), ApplicationError> {
        let restored = InMemoryPositionLotStore::restore_snapshot(positions)
            .map_err(|failure| child_error(ApplicationErrorCode::Position, failure))?;
        self.ledger = Arc::new(ledger);
        self.positions = Arc::new(restored);
        Ok(())
    }

    pub(crate) fn publish_order_owner_atomically(
        &mut self,
        request: AtomicTransactionRequest,
        generation_id: GenerationId,
        candidate: InMemoryOrderOwner,
    ) -> sxb_ledger::AtomicPublicationResult {
        let mut publication =
            OrderOwnerPublication::new(Arc::clone(&self.orders), candidate, &mut self.orders);
        Arc::make_mut(&mut self.ledger).execute_atomic_batch_with_publication(
            &[request],
            generation_id,
            &mut publication,
        )
    }

    /// 捕获完整 ACCOUNTS 域载荷。
    pub fn capture_accounts_part(
        &self,
        runtime_id: String,
        generation_id: GenerationId,
        component_ids: Vec<String>,
        composition_hash: String,
        reservation_policy: sxb_orders::OrderReservationPolicyV1,
    ) -> Result<AccountsPartV1, ApplicationError> {
        let ledger = self
            .ledger
            .capture_snapshot()
            .map_err(|failure| child_error(ApplicationErrorCode::Ledger, failure))?;
        let positions = self
            .positions
            .capture_snapshot()
            .map_err(|failure| child_error(ApplicationErrorCode::Position, failure))?;
        let orders = self.orders.capture_snapshot();
        AccountsPartV1::new(
            runtime_id,
            generation_id,
            component_ids,
            composition_hash,
            reservation_policy,
            positions,
            orders,
            ledger,
        )
        .map_err(|failure| child_error(ApplicationErrorCode::StateStore, failure))
    }

    /// 通过账本回调在所有三个 owner 上应用一笔成交。
    #[allow(clippy::too_many_arguments)]
    pub fn apply_fill(
        &mut self,
        command: &CashFillExecutionCommandV1,
        tick_command: Option<CashTradingTickCommandV1>,
        transaction: LedgerTransaction,
        resulting_lot_version: u64,
        resulting_lots: Vec<PositionLotV1>,
    ) -> Result<OrderResultV1, ApplicationError> {
        let current_ledger_version = self.current_ledger_version(command.account_id())?;
        let existing_ledger = self
            .ledger
            .find_committed_transaction(command.account_id(), command.transaction_id());
        if existing_ledger.is_some_and(|existing| existing != &transaction) {
            return Err(error(
                ApplicationErrorCode::RecoveryRequired,
                "existing ledger fill payload differs from the requested fill",
            ));
        }
        let existing_order_fill = self
            .orders
            .fill(command.account_id(), command.transaction_idempotency_key());
        if existing_order_fill.is_some_and(|existing| {
            existing.command() != command
                || existing.tick_command() != tick_command.as_ref()
                || existing.transaction() != &transaction
                || existing.resulting_lot_version() != resulting_lot_version
                || existing.resulting_lots() != resulting_lots.as_slice()
        }) {
            return Err(error(
                ApplicationErrorCode::RecoveryRequired,
                "existing order fill payload differs from the requested fill",
            ));
        }
        let ledger_replayed = existing_ledger.is_some();
        let order_replayed = existing_order_fill.is_some();
        if ledger_replayed != order_replayed {
            return Err(error(
                ApplicationErrorCode::RecoveryRequired,
                format!(
                    "cross-owner replay mismatch: ledger={ledger_replayed},order={order_replayed}"
                ),
            ));
        }
        let mut candidate_orders = self.orders.as_ref().clone();
        let order_result = candidate_orders
            .apply_fill(
                command,
                tick_command.clone(),
                transaction.clone(),
                current_ledger_version,
                resulting_lot_version,
                resulting_lots.clone(),
            )
            .map_err(|failure| child_error(ApplicationErrorCode::Order, failure))?;
        if matches!(
            order_result.status(),
            sxb_orders::OrderCommandStatus::Rejected
        ) {
            return Err(error(
                ApplicationErrorCode::OrderRejected,
                order_result
                    .reason_code()
                    .map(OrderReasonCode::persisted_name)
                    .unwrap_or("UNKNOWN"),
            ));
        }
        let position_candidate = self
            .positions
            .prepare_lots(command.account_id(), resulting_lot_version, resulting_lots)
            .map_err(|failure| {
                if ledger_replayed {
                    error(
                        ApplicationErrorCode::RecoveryRequired,
                        format!("position replay evidence mismatch: {failure}"),
                    )
                } else {
                    child_error(ApplicationErrorCode::Position, failure)
                }
            })?;
        let position_replayed = position_candidate.idempotent();
        if ledger_replayed != position_replayed || order_replayed != position_replayed {
            return Err(error(
                ApplicationErrorCode::RecoveryRequired,
                format!(
                    "cross-owner replay mismatch: ledger={ledger_replayed},order={order_replayed},position={position_replayed}"
                ),
            ));
        }
        let request = AtomicTransactionRequest::new(
            transaction,
            command.generation_id(),
            LedgerPartitionVersion::from_count(current_ledger_version),
        );
        let mut publication = AccountsPublication::new(
            Arc::clone(&self.orders),
            candidate_orders,
            &mut self.orders,
            &mut self.positions,
            position_candidate,
        );
        let result = Arc::make_mut(&mut self.ledger).execute_atomic_batch_with_publication(
            &[request],
            command.generation_id(),
            &mut publication,
        );
        match result.status() {
            AtomicPublicationStatus::Committed if !ledger_replayed => Ok(order_result),
            AtomicPublicationStatus::Replayed if ledger_replayed => Ok(order_result),
            AtomicPublicationStatus::Committed | AtomicPublicationStatus::Replayed => Err(error(
                ApplicationErrorCode::RecoveryRequired,
                "atomic outcome disagrees with cross-owner replay preflight",
            )),
            AtomicPublicationStatus::Rejected => Err(error(
                ApplicationErrorCode::AtomicPublication,
                result
                    .error()
                    .map(ToString::to_string)
                    .unwrap_or_else(|| "atomic publication rejected".to_owned()),
            )),
            AtomicPublicationStatus::RecoveryRequired => Err(error(
                ApplicationErrorCode::RecoveryRequired,
                result
                    .recovery_evidence()
                    .unwrap_or("cross-owner rollback evidence unavailable"),
            )),
        }
    }

    fn current_ledger_version(&self, account_id: &str) -> Result<u64, ApplicationError> {
        Ok(self.ledger.current_version(account_id).value())
    }
}

/// 在账本原子回调中执行的一次预构造订单、持仓发布。
struct AccountsPublication<'a> {
    previous_orders: Option<Arc<InMemoryOrderOwner>>,
    candidate_orders: Option<InMemoryOrderOwner>,
    current_orders: &'a mut Arc<InMemoryOrderOwner>,
    current_positions: &'a mut Arc<InMemoryPositionLotStore>,
    position_candidate: PositionLotCandidate,
}

impl<'a> AccountsPublication<'a> {
    fn new(
        previous_orders: Arc<InMemoryOrderOwner>,
        candidate_orders: InMemoryOrderOwner,
        current_orders: &'a mut Arc<InMemoryOrderOwner>,
        current_positions: &'a mut Arc<InMemoryPositionLotStore>,
        position_candidate: PositionLotCandidate,
    ) -> Self {
        Self {
            previous_orders: Some(previous_orders),
            candidate_orders: Some(candidate_orders),
            current_orders,
            current_positions,
            position_candidate,
        }
    }
}

impl AtomicPublication for AccountsPublication<'_> {
    fn publish(&mut self) -> Result<(), AtomicPublicationError> {
        Arc::make_mut(self.current_positions)
            .publish_prepared(&mut self.position_candidate)
            .map_err(|failure| {
                AtomicPublicationError::new(format!("position publication failed: {failure}"))
            })?;
        let candidate = self
            .candidate_orders
            .take()
            .ok_or_else(|| AtomicPublicationError::new("order publication candidate is missing"))?;
        *self.current_orders = Arc::new(candidate);
        Ok(())
    }

    fn rollback(&mut self) -> Result<(), AtomicPublicationError> {
        let previous = self.previous_orders.take().ok_or_else(|| {
            AtomicPublicationError::new("previous order owner is missing during rollback")
        })?;
        *self.current_orders = previous;
        Arc::make_mut(self.current_positions).rollback_prepared(&mut self.position_candidate);
        Ok(())
    }
}

struct OrderOwnerPublication<'a> {
    previous: Option<Arc<InMemoryOrderOwner>>,
    candidate: Option<InMemoryOrderOwner>,
    current: &'a mut Arc<InMemoryOrderOwner>,
}

impl<'a> OrderOwnerPublication<'a> {
    fn new(
        previous: Arc<InMemoryOrderOwner>,
        candidate: InMemoryOrderOwner,
        current: &'a mut Arc<InMemoryOrderOwner>,
    ) -> Self {
        Self {
            previous: Some(previous),
            candidate: Some(candidate),
            current,
        }
    }
}

impl AtomicPublication for OrderOwnerPublication<'_> {
    fn publish(&mut self) -> Result<(), AtomicPublicationError> {
        let candidate = self
            .candidate
            .take()
            .ok_or_else(|| AtomicPublicationError::new("order owner candidate is missing"))?;
        *self.current = Arc::new(candidate);
        Ok(())
    }

    fn rollback(&mut self) -> Result<(), AtomicPublicationError> {
        let previous = self.previous.take().ok_or_else(|| {
            AtomicPublicationError::new("previous order owner is missing during rollback")
        })?;
        *self.current = previous;
        Ok(())
    }
}

fn child_error(code: ApplicationErrorCode, failure: impl Display) -> ApplicationError {
    error(code, failure.to_string())
}

fn error(code: ApplicationErrorCode, diagnostic: impl Into<String>) -> ApplicationError {
    ApplicationError::new(code, diagnostic)
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_ledger::decode_snapshot;
    use sxb_ledger::encode_snapshot;
    use sxb_ledger::InMemoryLedger;
    use sxb_orders::{
        decode_order_snapshot, encode_order_snapshot, InMemoryOrderOwner, OrderCommandStatus,
        OrderReservationPolicyV1,
    };
    use sxb_positions::{decode_position_snapshot, encode_position_snapshot};
    use sxb_types::{Money, RateBps};

    const FILL: &str = include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
    const BASE_LEDGER: &str =
        include_str!("../../../fixtures/ledger/ledger-fill-base-snapshot-v1.json");
    const AFTER_LEDGER: &str =
        include_str!("../../../fixtures/ledger/ledger-fill-after-snapshot-v1.json");
    const BASE_POSITIONS: &str =
        include_str!("../../../fixtures/position/position-fill-base-snapshot-v1.json");
    const AFTER_POSITIONS: &str =
        include_str!("../../../fixtures/position/position-fill-after-snapshot-v1.json");
    const BASE_ORDERS: &str =
        include_str!("../../../fixtures/order/order-fill-base-snapshot-v1.json");

    fn canonical_json(source: &str) -> &str {
        source.trim_end_matches(['\r', '\n'])
    }

    #[test]
    fn accounts_clone_shares_history_until_a_subowner_is_written(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger = decode_snapshot(canonical_json(BASE_LEDGER))?;
        let positions = decode_position_snapshot(canonical_json(BASE_POSITIONS))?;
        let orders = decode_order_snapshot(canonical_json(BASE_ORDERS))?;
        let runtime = AccountsRuntimeV1::restore(&ledger, &positions, &orders)?;
        let mut clone = runtime.clone();

        assert!(Arc::ptr_eq(&runtime.ledger, &clone.ledger));
        assert!(Arc::ptr_eq(&runtime.positions, &clone.positions));
        assert!(Arc::ptr_eq(&runtime.orders, &clone.orders));
        assert_eq!(runtime.ledger().state_hash()?, clone.ledger().state_hash()?);
        assert_eq!(
            runtime.positions().state_hash()?,
            clone.positions().state_hash()?
        );
        assert_eq!(
            runtime.orders().snapshot().state_hash(),
            clone.orders().snapshot().state_hash()
        );

        let before_orders = runtime.orders().capture_snapshot();
        let _ = clone.orders_mut();
        let _ = Arc::make_mut(&mut clone.ledger);
        let _ = Arc::make_mut(&mut clone.positions);
        assert!(!Arc::ptr_eq(&runtime.ledger, &clone.ledger));
        assert!(!Arc::ptr_eq(&runtime.positions, &clone.positions));
        assert!(!Arc::ptr_eq(&runtime.orders, &clone.orders));
        assert_eq!(runtime.orders().capture_snapshot(), before_orders);
        assert_eq!(clone.orders().capture_snapshot(), before_orders);
        Ok(())
    }

    #[test]
    fn successful_cross_owner_fill_matches_java_canonical_owners(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let before_ledger = decode_snapshot(canonical_json(BASE_LEDGER))?;
        let before_positions = decode_position_snapshot(canonical_json(BASE_POSITIONS))?;
        let before_orders = decode_order_snapshot(canonical_json(BASE_ORDERS))?;
        let mut runtime =
            AccountsRuntimeV1::restore(&before_ledger, &before_positions, &before_orders)?;

        let fill = decode_order_snapshot(canonical_json(FILL))?;
        let evidence = fill.fills().first().ok_or("missing fill evidence")?;
        let first = runtime.apply_fill(
            evidence.command(),
            evidence.tick_command().cloned(),
            evidence.transaction().clone(),
            evidence.resulting_lot_version(),
            evidence.resulting_lots().to_vec(),
        )?;
        assert_eq!(first.status(), OrderCommandStatus::Updated);

        let after_orders = runtime.orders().capture_snapshot();
        let after_positions = runtime.positions().capture_snapshot()?;
        let after_ledger = runtime.ledger().capture_snapshot()?;

        assert_eq!(encode_order_snapshot(&after_orders)?, canonical_json(FILL));
        assert_eq!(
            encode_position_snapshot(&after_positions)?,
            canonical_json(AFTER_POSITIONS)
        );
        assert_eq!(
            encode_snapshot(&after_ledger)?,
            canonical_json(AFTER_LEDGER)
        );

        let replay = runtime.apply_fill(
            evidence.command(),
            evidence.tick_command().cloned(),
            evidence.transaction().clone(),
            evidence.resulting_lot_version(),
            evidence.resulting_lots().to_vec(),
        )?;
        assert_eq!(replay.status(), OrderCommandStatus::Replayed);
        assert_eq!(runtime.orders().capture_snapshot(), after_orders);
        assert_eq!(runtime.positions().capture_snapshot()?, after_positions);
        assert_eq!(runtime.ledger().capture_snapshot()?, after_ledger);
        Ok(())
    }

    #[test]
    fn stale_position_publication_restores_order_owner_without_undoing_intervening_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let base_orders = decode_order_snapshot(canonical_json(BASE_ORDERS))?;
        let after_positions = decode_position_snapshot(canonical_json(AFTER_POSITIONS))?;
        let lots = after_positions
            .accounts()
            .get("acct-cash-1")
            .ok_or("missing position account")?
            .lots()
            .to_vec();
        let mut current_positions = Arc::new(InMemoryPositionLotStore::empty());
        let position_candidate =
            Arc::make_mut(&mut current_positions).prepare_lots("acct-cash-1", 1, lots.clone())?;
        Arc::make_mut(&mut current_positions).commit("acct-cash-1", 1, lots)?;
        let mut current_orders = Arc::new(InMemoryOrderOwner::restore_snapshot(base_orders)?);
        let expected_orders = current_orders.capture_snapshot();
        let mut publication = AccountsPublication::new(
            Arc::clone(&current_orders),
            current_orders.as_ref().clone(),
            &mut current_orders,
            &mut current_positions,
            position_candidate,
        );

        let failure = match publication.publish() {
            Ok(()) => return Err("stale position candidate unexpectedly published".into()),
            Err(failure) => failure,
        };
        assert!(failure.diagnostic().contains("position publication failed"));
        publication.rollback()?;
        assert_eq!(current_orders.capture_snapshot(), expected_orders);
        assert_eq!(current_positions.committed_version("acct-cash-1"), 1);
        Ok(())
    }

    #[test]
    fn ledger_only_fill_requires_recovery_without_publishing_owners(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger = decode_snapshot(canonical_json(AFTER_LEDGER))?;
        let positions = decode_position_snapshot(canonical_json(BASE_POSITIONS))?;
        let orders = decode_order_snapshot(canonical_json(BASE_ORDERS))?;
        let mut runtime = AccountsRuntimeV1::restore(&ledger, &positions, &orders)?;
        let before_orders = runtime.orders().capture_snapshot();
        let before_positions = runtime.positions().capture_snapshot()?;
        let before_ledger = runtime.ledger().capture_snapshot()?;
        let fill = decode_order_snapshot(canonical_json(FILL))?;
        let evidence = fill.fills().first().ok_or("missing fill evidence")?;

        let failure = match runtime.apply_fill(
            evidence.command(),
            evidence.tick_command().cloned(),
            evidence.transaction().clone(),
            evidence.resulting_lot_version(),
            evidence.resulting_lots().to_vec(),
        ) {
            Ok(_) => return Err("partial ledger-only fill unexpectedly succeeded".into()),
            Err(failure) => failure,
        };

        assert_eq!(failure.code(), ApplicationErrorCode::RecoveryRequired);
        assert!(failure
            .diagnostic()
            .is_some_and(|value| value.contains("ledger=true,order=false")));
        assert_eq!(runtime.orders().capture_snapshot(), before_orders);
        assert_eq!(runtime.positions().capture_snapshot()?, before_positions);
        assert_eq!(runtime.ledger().capture_snapshot()?, before_ledger);
        Ok(())
    }

    #[test]
    fn owner_only_fill_requires_recovery_without_publishing_ledger(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger = decode_snapshot(canonical_json(BASE_LEDGER))?;
        let positions = decode_position_snapshot(canonical_json(AFTER_POSITIONS))?;
        let orders = decode_order_snapshot(canonical_json(FILL))?;
        let mut runtime = AccountsRuntimeV1::restore(&ledger, &positions, &orders)?;
        let before_orders = runtime.orders().capture_snapshot();
        let before_positions = runtime.positions().capture_snapshot()?;
        let before_ledger = runtime.ledger().capture_snapshot()?;
        let fill = decode_order_snapshot(canonical_json(FILL))?;
        let evidence = fill.fills().first().ok_or("missing fill evidence")?;

        let failure = match runtime.apply_fill(
            evidence.command(),
            evidence.tick_command().cloned(),
            evidence.transaction().clone(),
            evidence.resulting_lot_version(),
            evidence.resulting_lots().to_vec(),
        ) {
            Ok(_) => return Err("partial owner-only fill unexpectedly succeeded".into()),
            Err(failure) => failure,
        };

        assert_eq!(failure.code(), ApplicationErrorCode::RecoveryRequired);
        assert!(failure
            .diagnostic()
            .is_some_and(|value| value.contains("ledger=false,order=true")));
        assert_eq!(runtime.orders().capture_snapshot(), before_orders);
        assert_eq!(runtime.positions().capture_snapshot()?, before_positions);
        assert_eq!(runtime.ledger().capture_snapshot()?, before_ledger);
        Ok(())
    }

    #[test]
    fn missing_position_fill_requires_recovery_without_duplicate_owner_commit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger = decode_snapshot(canonical_json(AFTER_LEDGER))?;
        let positions = decode_position_snapshot(canonical_json(BASE_POSITIONS))?;
        let orders = decode_order_snapshot(canonical_json(FILL))?;
        let mut runtime = AccountsRuntimeV1::restore(&ledger, &positions, &orders)?;
        let before_orders = runtime.orders().capture_snapshot();
        let before_positions = runtime.positions().capture_snapshot()?;
        let before_ledger = runtime.ledger().capture_snapshot()?;
        let fill = decode_order_snapshot(canonical_json(FILL))?;
        let evidence = fill.fills().first().ok_or("missing fill evidence")?;

        let failure = match runtime.apply_fill(
            evidence.command(),
            evidence.tick_command().cloned(),
            evidence.transaction().clone(),
            evidence.resulting_lot_version(),
            evidence.resulting_lots().to_vec(),
        ) {
            Ok(_) => return Err("missing position fill unexpectedly succeeded".into()),
            Err(failure) => failure,
        };

        assert_eq!(failure.code(), ApplicationErrorCode::RecoveryRequired);
        assert!(failure
            .diagnostic()
            .is_some_and(|value| value.contains("ledger=true,order=true,position=false")));
        assert_eq!(runtime.orders().capture_snapshot(), before_orders);
        assert_eq!(runtime.positions().capture_snapshot()?, before_positions);
        assert_eq!(runtime.ledger().capture_snapshot()?, before_ledger);
        Ok(())
    }

    #[test]
    fn failed_cross_owner_fill_does_not_publish_any_owner() -> Result<(), Box<dyn std::error::Error>>
    {
        let ledger = InMemoryLedger::new().capture_snapshot()?;
        let positions = InMemoryPositionLotStore::empty().capture_snapshot()?;
        let orders = InMemoryOrderOwner::empty()?.capture_snapshot();
        let mut runtime = AccountsRuntimeV1::restore(&ledger, &positions, &orders)?;
        let fill = decode_order_snapshot(FILL.trim_end_matches(['\r', '\n']))?;
        let evidence = fill.fills().first().ok_or("missing fill evidence")?;
        let before = runtime.capture_accounts_part(
            "runtime-test".to_owned(),
            GenerationId::parse("0000000001")?,
            vec![
                "orders".to_owned(),
                "positions".to_owned(),
                "ledger".to_owned(),
            ],
            "a".repeat(64),
            OrderReservationPolicyV1::new(
                "cash-reservation-v1".to_owned(),
                RateBps::from_minor_units(0)?,
                RateBps::from_minor_units(0)?,
                RateBps::from_minor_units(0)?,
                Money::zero(),
            )?,
        )?;
        let result = runtime.apply_fill(
            evidence.command(),
            evidence.tick_command().cloned(),
            evidence.transaction().clone(),
            evidence.resulting_lot_version(),
            evidence.resulting_lots().to_vec(),
        );
        assert!(result.is_err());
        let after = runtime.capture_accounts_part(
            "runtime-test".to_owned(),
            GenerationId::parse("0000000001")?,
            vec![
                "orders".to_owned(),
                "positions".to_owned(),
                "ledger".to_owned(),
            ],
            "a".repeat(64),
            OrderReservationPolicyV1::new(
                "cash-reservation-v1".to_owned(),
                RateBps::from_minor_units(0)?,
                RateBps::from_minor_units(0)?,
                RateBps::from_minor_units(0)?,
                Money::zero(),
            )?,
        )?;
        assert_eq!(before, after);
        Ok(())
    }
}
