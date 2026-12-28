//! 从纯不可变宿主输入构造完整 stock live runtime。
//!
//! 职责：
//!   校验静态工具元数据、首日原始市场观察、策略、账户期初与可选 side domain 快照，
//!   在 Rust 内派生市场组件、预算、参与者输入、tick 分配和状态哈希，并初始化
//!   `LiveCashStockRuntimeV1`。
//!
//! 边界与不变量：
//!   生产请求只接受静态工具元数据和 ABI117 同形的原始日开观察；最终报价、策略/曲线/参与者
//!   哈希、预算、day/impact 状态和快照哈希全部由 Rust 构造。任何未知字段、身份分歧或
//!   side domain 闭合失败都在运行时与 handle 发布前拒绝。
//!
//! 已知风险：
//!   停产账（industry disruption ledger）owner 仍由并行模块负责，本模块不创建伪空状态。
//!
//! 最近修改：2026-12-20

use crate::campaign_start_configuration::CampaignStartConfigurationV1;
use crate::live_market_advance::{
    derived_fund_service_tick, validate_live_market_side_domain_clock_state,
};
use crate::live_runtime::{
    LiveAccountBootstrapV1, LiveCashStockConfigV1, LiveCashStockRuntimeV1, LiveRuntimeError,
};
use crate::market_day_open_derivation::{
    derive_first_day_market_open_facts, FirstDayFrozenLaneContextV1,
};
use crate::runtime_composition_identity::{
    derive_runtime_identity_v1, MarketRuntimeConfigurationV1, RuntimeCompositionMarketV1,
};
use crate::{LiveMarketSideDomainStateV1, LiveMarketStateV1};
use serde::Deserialize;
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    decode_company_catalog_binary, decode_company_day_snapshot_binary,
    decode_company_lifecycle_snapshot_binary, decode_dividend_runtime_snapshot_binary,
    CompanyDayDomainV1, CompanyDayMutationStatusV1, CompanyDaySnapshotV1, CompanyLifecyclePolicyV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
    CompanyObservationBatchV1, CompanyScanStatus, DividendRuntimeOwnerV1,
    IndustryDisruptionFacilityEvidenceV1, ShutdownBaselineObservationV1,
};
use sxb_funds::{
    decode_fund_runtime_snapshot_binary, FundCalendarPolicyV1, FundDefinitionV1, FundFeePolicyV1,
    FundQuotaPolicyV1, FundRuntimeOwnerV1,
};
use sxb_market::{
    advance_all_snapshots_to_next_tick_v1, build_market_day_open_lane_v1, DataQuality,
    FillImpactTransitionPolicyV1, InstrumentAvailability, InstrumentSpec, InstrumentStatus,
    MarketBaseSnapshot, MarketDayOpenFrozenLaneV1, MarketDayOpenLaneContextV1,
    MarketDayOpenLaneObservationV1, MarketDayOpenLiquidityPolicyV1, MarketDayOpenObservationV1,
    MarketDayOpenObservedLaneV1, MarketDayOpenParticipantLiquidityV1,
    MarketDayOpenParticipantObservationV1, MarketDayOpenParticipantOpenV1,
    MarketDayOpenTickPolicyV1, MarketLaneSetV1, MarketSessionClockV1, SettlementMode,
    VolatilityState, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_orders::{OrderReservationPolicyV1, PositionLotV1};
use sxb_products::{
    decode_commodity_quotes_binary, decode_product_catalog_binary, CommodityKeyV1,
    CommodityListingPolicyV1, CommodityMarketQuoteV1, CommodityQuoteRegistryV1,
    CommodityQuoteSnapshotV1, ExchangeVenuePolicyV1, IndexComponentV1, IndexDefinitionV1,
    IndexKindV1, ProductCatalogSnapshotV1, ProductCatalogV1,
};
use sxb_settlement::{
    decode_termination_event_snapshot_binary, decode_termination_store_snapshot_binary,
    TerminationEventSnapshotV1, TerminationStoreSnapshotV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm};

const BOOTSTRAP_SCHEMA_VERSION: u32 = 1;
const MAX_BOOTSTRAP_BYTES: usize = 96 * 1024 * 1024;
const GENESIS_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";
const LIVE_MARKET_MATH_VERSION: &str = "market-math-liquidity-v2";

/// host bootstrap 的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum HostRuntimeBootstrapErrorCodeV1 {
    /// 请求 JSON 结构、版本或未知字段无效。
    InvalidRequest,
    /// 请求超过单次 ABI 输入边界。
    Capacity,
    /// 静态工具元数据、首日原始观察、策略或 tick 分配无效。
    Market,
    /// 账户期初或持仓无效。
    Account,
    /// 可选 catalog 或 side domain 快照格式无效。
    SideDomain,
    /// 可选 side domain 之间的配对或引用闭包无效。
    SideDomainClosure,
    /// 宿主组合或已构造运行时未通过闭合校验。
    Runtime,
}

impl HostRuntimeBootstrapErrorCodeV1 {
    /// 返回跨调用稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidRequest => "SXB-HOST-BOOTSTRAP-REQUEST",
            Self::Capacity => "SXB-HOST-BOOTSTRAP-CAPACITY",
            Self::Market => "SXB-HOST-BOOTSTRAP-MARKET",
            Self::Account => "SXB-HOST-BOOTSTRAP-ACCOUNT",
            Self::SideDomain => "SXB-HOST-BOOTSTRAP-SIDE-DOMAIN",
            Self::SideDomainClosure => "SXB-HOST-BOOTSTRAP-SIDE-CLOSURE",
            Self::Runtime => "SXB-HOST-BOOTSTRAP-RUNTIME",
        }
    }
}

/// host bootstrap 失败值。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct HostRuntimeBootstrapErrorV1 {
    code: HostRuntimeBootstrapErrorCodeV1,
    diagnostic: String,
}

impl HostRuntimeBootstrapErrorV1 {
    fn new(code: HostRuntimeBootstrapErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> HostRuntimeBootstrapErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for HostRuntimeBootstrapErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl std::error::Error for HostRuntimeBootstrapErrorV1 {}

/// 已校验并构造的 host bootstrap 结果。
pub struct HostRuntimeBootstrapResultV1 {
    /// 完成全部闭包校验的 stock live runtime。
    pub runtime: LiveCashStockRuntimeV1,
    /// 唯一 committed 市场 owner。
    pub market_state: LiveMarketStateV1,
    /// 主市场工具身份。
    pub primary_instrument_id: String,
    /// 可选 product catalog 快照。
    pub product_catalog: Option<ProductCatalogSnapshotV1>,
    /// 可选 commodity quote 快照。
    pub product_quotes: Option<CommodityQuoteSnapshotV1>,
    /// 可选基金 runtime owner。
    pub fund_runtime: Option<FundRuntimeOwnerV1>,
    /// 可选分红 runtime owner。
    pub dividend_runtime: Option<DividendRuntimeOwnerV1>,
    /// 可选公司日域，原子持有公司生命周期与停产基线。
    pub company_day: Option<CompanyDayDomainV1>,
    /// 可选且随存档冻结的战役开局配置。
    pub campaign_start_configuration: Option<CampaignStartConfigurationV1>,
    /// 可选已提交终止事件快照。
    pub termination_events: Option<TerminationEventSnapshotV1>,
    /// 可选已提交终止执行存储快照。
    pub termination_store: Option<TerminationStoreSnapshotV1>,
    /// Rust 派生的市场运行配置哈希。
    pub configuration_hash: String,
    /// Rust 派生的初始组件组合哈希。
    pub composition_hash: String,
    /// 绑定静态工具元数据、首日原始观察与策略的 bootstrap 摘要。
    pub bootstrap_hash: String,
    /// 已构造市场数。
    pub market_count: usize,
    /// 已构造账户数。
    pub account_count: usize,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BootstrapRequestDto {
    schema_version: u32,
    runtime_id: String,
    generation: String,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    primary_instrument_id: String,
    reservation_policy: ReservationPolicyDto,
    impact_policy: ImpactPolicyDto,
    market_configuration: MarketConfigurationDto,
    markets: Vec<MarketMetadataDto>,
    first_day_observation: FirstDayObservationDto,
    accounts: Vec<AccountSeedDto>,
    #[serde(default)]
    side_domains: SideDomainsDto,
    #[serde(default)]
    campaign_start_configuration_snapshot: Option<Vec<u8>>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReservationPolicyDto {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee_minor_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ImpactPolicyDto {
    pressure_retention_ppm: i64,
    pressure_per_turnover_bps: i64,
    player_pressure_cap_bps: i64,
    regime_pressure_target_bps: i64,
    math_algorithm_version: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketConfigurationDto {
    multi_instrument_enabled: bool,
    maximum_instrument_count: u32,
    synchronized_clock_required: bool,
    dynamic_instrument_registration_enabled: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketMetadataDto {
    instrument_id: String,
    instrument_kind: String,
    code: String,
    lot_size_units: i64,
    tick_size_raw: i64,
    margin_policy_id: String,
    liquidity_policy_id: String,
    display_name_key: String,
    status: String,
    #[serde(default, deserialize_with = "deserialize_required_nullable")]
    termination_policy_id: RequiredNullable<String>,
    #[serde(default, deserialize_with = "deserialize_required_nullable")]
    frozen_fallback_reference_price_raw: RequiredNullable<i64>,
    volatility_state: String,
    event_tags: Vec<String>,
    instrument_availability: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FirstDayObservationDto {
    day_id: u64,
    lanes: Vec<RawDayOpenLaneDto>,
}

#[derive(Deserialize)]
#[serde(
    tag = "kind",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum RawDayOpenLaneDto {
    Observed {
        instrument_id: String,
        external_reference_price_raw: i64,
        shares_outstanding_units: i64,
        liquidity_policy: LiquidityPolicyDto,
        tick_allocation_policy_version: u64,
        tick_share_factor_ppm: i64,
        company_evidence_hash: String,
        valuation_evidence_hash: String,
        participant: Box<ParticipantObservationDto>,
    },
    Frozen {
        instrument_id: String,
        shares_outstanding_units: i64,
        liquidity_policy: LiquidityPolicyDto,
        tick_allocation_policy_version: u64,
        tick_share_factor_ppm: i64,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidityPolicyDto {
    daily_liquidity_rate_ppm: i64,
    total_spread_rate_ppm: i64,
    maximum_daily_volume_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ParticipantObservationDto {
    expected_war_risk_bps_minor_units: i64,
    previous_liquidity_snapshot_hash: String,
    open: ParticipantOpenObservationDto,
    liquidity: ParticipantLiquidityObservationDto,
    #[serde(default)]
    context_payload: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ParticipantOpenObservationDto {
    input_id: String,
    config_hash: String,
    participant_policy_version: u64,
    instrument_state_version: u64,
    participant_state_hash: String,
    #[serde(default, deserialize_with = "deserialize_required_nullable")]
    previous_day_summary_hash: RequiredNullable<String>,
    retail_activity_delta_ppm: i64,
    institution_activity_delta_ppm: i64,
    faction_activity_delta_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    external_flow_pressure_bps_minor_units: i64,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    borrow_supply_hint_units: i64,
    data_quality: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ParticipantLiquidityObservationDto {
    input_id: String,
    retail_flow_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    flow_pressure_bps_minor_units: i64,
}

#[derive(Default)]
enum RequiredNullable<T> {
    #[default]
    Missing,
    Present(Option<T>),
}

impl<T> RequiredNullable<T> {
    fn into_required(self, field: &str) -> Result<Option<T>, HostRuntimeBootstrapErrorV1> {
        match self {
            Self::Present(value) => Ok(value),
            Self::Missing => Err(error(
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                format!("{field} is required; use null for an absent value"),
            )),
        }
    }
}

fn deserialize_required_nullable<'de, D, T>(
    deserializer: D,
) -> Result<RequiredNullable<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(RequiredNullable::Present)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AccountSeedDto {
    account_id: String,
    cash_minor_units: i64,
    #[serde(default)]
    positions: Vec<PositionSeedDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PositionSeedDto {
    lot_id: String,
    instrument_id: String,
    signed_quantity_units: u64,
    opened_tick: u64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SideDomainsDto {
    #[serde(default)]
    product_catalog_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    product_quote_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    fund_runtime_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    dividend_runtime_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    company_catalog_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    company_day_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    company_lifecycle_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    termination_events_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    termination_store_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    industry_disruption_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    company_day_initialization: Option<CompanyDayInitializationDto>,
    #[serde(default)]
    product_catalog_initialization: Option<ProductCatalogInitializationDto>,
    #[serde(default)]
    product_quotes_initialization: Option<ProductQuotesInitializationDto>,
    #[serde(default)]
    fund_runtime_initialization: Option<FundRuntimeInitializationDto>,
    #[serde(default)]
    dividend_runtime_initialization: Option<DividendRuntimeInitializationDto>,
}

/// 首次构造公司日域所需的原始目录、观察批次、策略和完整停产证据。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyDayInitializationDto {
    catalog_snapshot: Vec<u8>,
    batch: CompanyObservationBatchDto,
    policy: CompanyLifecyclePolicyDto,
    game_day: u64,
    shutdown_evidence: Vec<ShutdownFacilityEvidenceDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyObservationBatchDto {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: CompanyScanStatus,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observations: Vec<CompanyMarketObservationDto>,
    deletion_evidence_market_ids: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyMarketObservationDto {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
    ownership: CompanyMarketOwnership,
    visibility: CompanyMarketVisibility,
    normalized_sector: String,
    sector_classified: bool,
    coverage_ppm: i64,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    readable: bool,
    active_economy: bool,
    market_generation: u64,
    replacement_evidence: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyLifecyclePolicyDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    policy_version: String,
    company_listing_min_complete_scans: u32,
    company_listing_min_economic_flow_proxy: u64,
    company_listing_min_asset_proxy: u64,
    company_listing_min_sector_coverage_ppm: i64,
    independent_market_split_enabled: bool,
    independent_market_split_min_market_count: u32,
    independent_market_split_min_coverage_ppm: i64,
    independent_market_split_min_economic_flow_proxy: u64,
    independent_market_split_min_asset_proxy: u64,
    tombstone_consecutive_complete_missing_scans: u32,
    ownership_resolution_stable_scans: u32,
    rebirth_consecutive_complete_scans: u32,
    partial_history_min_valid_scans: u32,
    mature_history_min_valid_scans: u32,
    stale_after_game_days: u32,
    suspension_coverage_threshold_ppm: i64,
    delist_review_coverage_threshold_ppm: i64,
    delist_review_consecutive_complete_scans: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ShutdownFacilityEvidenceDto {
    facility_id: String,
    #[serde(default)]
    monthly_income_minor_units: Option<i64>,
    #[serde(default)]
    remaining_disrupted_days_milli: Option<i64>,
    #[serde(default)]
    permanent_damage_minor_units: Option<i64>,
    #[serde(default)]
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

/// 首次构造产品目录所需的原始经济观察和可由 Rust 生成的定义。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductCatalogInitializationDto {
    policy: ProductListingPolicyDto,
    venue: ProductVenuePolicyDto,
    observations: Vec<ProductCatalogObservationDto>,
    #[serde(default)]
    source_missing_commodity_keys: Vec<CommodityKeyDto>,
    #[serde(default)]
    source_missing_as_of_game_day: Option<u64>,
    #[serde(default)]
    indices: Vec<ProductIndexDefinitionDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductListingPolicyDto {
    policy_id: String,
    minimum_history_game_days: u32,
    minimum_active_trade_days: u32,
    minimum_production_markets: u32,
    minimum_demand_markets: u32,
    minimum_economic_scale: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductVenuePolicyDto {
    venue_id: String,
    jurisdiction_id: String,
    prohibited_commodities: Vec<CommodityKeyDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityKeyDto {
    source_mod_id: String,
    commodity_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductCatalogObservationDto {
    key: CommodityKeyDto,
    as_of_game_day: u64,
    production_market_count: u32,
    demand_market_count: u32,
    economic_scale: u64,
    has_economic_sample: bool,
    positive_reference_price: bool,
    stable_identity: bool,
    non_economic: bool,
    meta: bool,
    personnel: bool,
    story_only_market: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductIndexDefinitionDto {
    index_id: String,
    display_name_key: String,
    kind: String,
    components: Vec<ProductIndexComponentDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductIndexComponentDto {
    instrument_id: String,
    weight_ppm: u32,
}

/// 首次构造商品报价所需的逐市场公开供需观察。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductQuotesInitializationDto {
    observations: Vec<ProductMarketQuoteDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductMarketQuoteDto {
    market_id: String,
    key: CommodityKeyDto,
    game_day: u64,
    tick: u64,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    supply_units: i64,
    demand_units: i64,
}

/// 首次构造 Stage 5 基金运行时；服务时钟由市场时钟派生，不接受调用方注入。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FundRuntimeInitializationDto {
    runtime_id: String,
    #[serde(default)]
    index_id: Option<String>,
    #[serde(default)]
    money_market_policy_id: Option<String>,
}

/// 首次构造分红运行时；服务日由市场日派生，不接受调用方注入。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DividendRuntimeInitializationDto {
    runtime_id: String,
}

struct DecodedSideDomains {
    product_catalog: Option<ProductCatalogSnapshotV1>,
    product_quotes: Option<CommodityQuoteSnapshotV1>,
    fund_runtime: Option<FundRuntimeOwnerV1>,
    dividend_runtime: Option<DividendRuntimeOwnerV1>,
    company_day: Option<CompanyDayDomainV1>,
    termination_events: Option<TerminationEventSnapshotV1>,
    termination_store: Option<TerminationStoreSnapshotV1>,
}

/// 解码严格 host bootstrap JSON，并构造可发布的完整 stock live runtime。
pub fn decode_host_runtime_bootstrap_json(
    source: &str,
) -> Result<HostRuntimeBootstrapResultV1, HostRuntimeBootstrapErrorV1> {
    if source.len() > MAX_BOOTSTRAP_BYTES {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Capacity,
            "host bootstrap request exceeds 96 MiB",
        ));
    }
    match serde_json::from_str::<BootstrapRequestDto>(source) {
        Ok(request) => evaluate(request),
        Err(strict_failure) => {
            #[cfg(any(test, debug_assertions))]
            if let Some(converted) = decode_legacy_test_bootstrap(source) {
                return converted.and_then(evaluate);
            }
            Err(error(
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                format!("host bootstrap request JSON: {strict_failure}"),
            ))
        }
    }
}

/// 解码生成 FlatBuffers 请求并构造可发布的完整 stock live runtime。
pub fn decode_host_runtime_bootstrap_protocol(
    source: &sxb_protocol::generated::sxb::protocol::SxbOp114BootstrapHostRuntimeRequestV1T,
) -> Result<HostRuntimeBootstrapResultV1, HostRuntimeBootstrapErrorV1> {
    let mut dto =
        sxb_protocol::generated::sxb::protocol::SxbHostRuntimeBootstrapBootstrapRequestDtoV1T::default();
    dto.schema_version = source.schema_version;
    dto.runtime_id = source.runtime_id.clone();
    dto.generation = source.generation.clone();
    dto.day_id = source.day_id;
    dto.tick = source.tick;
    dto.ticks_per_day = source.ticks_per_day;
    dto.max_active_orders = source.max_active_orders;
    dto.primary_instrument_id = source.primary_instrument_id.clone();
    dto.reservation_policy = source.reservation_policy.clone();
    dto.impact_policy = source.impact_policy.clone();
    dto.market_configuration = source.market_configuration.clone();
    dto.markets = source.markets.clone();
    dto.first_day_observation = source.first_day_observation.clone();
    dto.accounts = source.accounts.clone();
    dto.side_domains = source.side_domains.clone();
    dto.campaign_start_configuration_snapshot =
        source.campaign_start_configuration_snapshot.clone();
    let request = decode_sxb_host_runtime_bootstrap_bootstrap_request_dto(&dto)
        .map_err(|detail| error(HostRuntimeBootstrapErrorCodeV1::InvalidRequest, detail))?;
    evaluate(request)
}

fn evaluate(
    request: BootstrapRequestDto,
) -> Result<HostRuntimeBootstrapResultV1, HostRuntimeBootstrapErrorV1> {
    let BootstrapRequestDto {
        schema_version,
        runtime_id,
        generation,
        day_id,
        tick,
        ticks_per_day,
        max_active_orders,
        primary_instrument_id,
        reservation_policy: reservation_input,
        impact_policy: impact_input,
        market_configuration: configuration_input,
        markets: market_inputs,
        first_day_observation,
        accounts: account_inputs,
        side_domains: side_domain_input,
        campaign_start_configuration_snapshot: campaign_start_configuration_input,
    } = request;
    if schema_version != BOOTSTRAP_SCHEMA_VERSION {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
            "schemaVersion must be 1",
        ));
    }
    let generation_id = GenerationId::parse(&generation).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
            format!("generation: {failure}"),
        )
    })?;
    if ticks_per_day == 0 || ticks_per_day > 4096 {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "ticksPerDay must be between 1 and 4096",
        ));
    }
    if tick >= u64::from(ticks_per_day) {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "initial tick must be below ticksPerDay",
        ));
    }
    if market_inputs.is_empty() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "at least one market metadata entry is required",
        ));
    }
    if market_inputs
        .windows(2)
        .any(|pair| pair[0].instrument_id >= pair[1].instrument_id)
    {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "market metadata must be strictly sorted by instrumentId",
        ));
    }
    if first_day_observation.day_id != day_id {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "firstDayObservation.dayId must equal bootstrap dayId",
        ));
    }
    let campaign_start_configuration = campaign_start_configuration_input
        .map(|source| {
            CampaignStartConfigurationV1::decode_binary(&source).map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                    format!("campaignStartConfiguration: {failure}"),
                )
            })
        })
        .transpose()?;
    if let Some(configuration) = campaign_start_configuration.as_ref() {
        if configuration.ticks_per_day() != ticks_per_day {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "campaignStartConfiguration.ticksPerDay differs from request ticksPerDay",
            ));
        }
        if configuration.multi_instrument_enabled() != configuration_input.multi_instrument_enabled
            || configuration.maximum_instrument_count()
                != configuration_input.maximum_instrument_count
        {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "campaignStartConfiguration market scope differs from marketConfiguration",
            ));
        }
        if market_inputs
            .iter()
            .any(|market| market.lot_size_units != configuration.board_lot_size())
        {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "campaignStartConfiguration.boardLotSize differs from market metadata",
            ));
        }
    }
    let decoded_observation = decode_first_day_observation(first_day_observation)?;
    if decoded_observation.ordered_lanes.len() != market_inputs.len()
        || decoded_observation
            .ordered_lanes
            .iter()
            .zip(&market_inputs)
            .any(|((instrument_id, _), metadata)| instrument_id != &metadata.instrument_id)
    {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "firstDayObservation lanes must match markets exactly by instrumentId",
        ));
    }

    let reservation_policy = reservation_policy(reservation_input)?;
    let impact_policy = impact_policy(impact_input)?;
    if impact_policy.math_algorithm_version() != LIVE_MARKET_MATH_VERSION {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("mathAlgorithmVersion must be {LIVE_MARKET_MATH_VERSION}"),
        ));
    }

    let mut prepared_markets = Vec::with_capacity(market_inputs.len());
    let mut frozen_contexts = BTreeMap::new();
    for (metadata, (_, frozen_lane)) in market_inputs
        .into_iter()
        .zip(decoded_observation.ordered_lanes)
    {
        let MarketMetadataDto {
            instrument_id,
            instrument_kind,
            code,
            lot_size_units,
            tick_size_raw,
            margin_policy_id,
            liquidity_policy_id,
            display_name_key,
            status,
            termination_policy_id,
            frozen_fallback_reference_price_raw,
            volatility_state,
            event_tags,
            instrument_availability,
        } = metadata;
        if instrument_kind != "STOCK" {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                "host bootstrap currently supports STOCK instruments only",
            ));
        }
        let status = InstrumentStatus::from_persisted_name(&status).ok_or_else(|| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("unknown instrument status {status}"),
            )
        })?;
        let availability = InstrumentAvailability::from_persisted_name(&instrument_availability)
            .ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("unknown instrument availability {instrument_availability}"),
                )
            })?;
        let volatility_state = parse_volatility_state(&volatility_state)?;
        let tick_size = Price::from_raw(tick_size_raw).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("tickSizeRaw: {failure}"),
            )
        })?;
        let lot_size = Quantity::from_units(lot_size_units).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("lotSizeUnits: {failure}"),
            )
        })?;
        let frozen_fallback_reference_price_raw =
            frozen_fallback_reference_price_raw.into_required("frozenFallbackReferencePriceRaw")?;
        let frozen_fallback_reference_price = match (
            frozen_lane,
            frozen_fallback_reference_price_raw,
        ) {
            (true, Some(raw)) => Some(Price::from_raw(raw).map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("frozenFallbackReferencePriceRaw: {failure}"),
                )
            })?),
            (true, None) => {
                return Err(error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("FROZEN lane {instrument_id} requires frozenFallbackReferencePriceRaw"),
                ));
            }
            (false, Some(_)) => {
                return Err(error(
                        HostRuntimeBootstrapErrorCodeV1::Market,
                        format!(
                            "frozenFallbackReferencePriceRaw is only valid for FROZEN lane {instrument_id}"
                        ),
                    ));
            }
            (false, None) => None,
        };
        let spec = InstrumentSpec::new(
            MARKET_SCHEMA_VERSION,
            MARKET_CANONICAL_ENCODING_VERSION,
            instrument_id.clone(),
            sxb_market::InstrumentKind::Stock,
            code,
            lot_size,
            tick_size,
            None,
            SettlementMode::None,
            margin_policy_id,
            liquidity_policy_id,
            display_name_key,
            status,
            termination_policy_id.into_required("terminationPolicyId")?,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("instrument spec: {failure}"),
            )
        })?;
        if let Some(reference_price) = frozen_fallback_reference_price {
            frozen_contexts.insert(
                instrument_id.clone(),
                FirstDayFrozenLaneContextV1 {
                    reference_price,
                    instrument_status: status,
                },
            );
        }
        prepared_markets.push(PreparedMarketMetadata {
            instrument_id,
            spec,
            volatility_state,
            event_tags,
            availability,
        });
    }

    let day_open_facts = derive_first_day_market_open_facts(
        &generation,
        day_id,
        ticks_per_day,
        decoded_observation.observation,
        &frozen_contexts,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("first-day market derivation: {failure}"),
        )
    })?;

    let mut market_states = BTreeMap::new();
    for metadata in &prepared_markets {
        let impact_cap = impact_policy.player_pressure_cap_bps();
        let state = build_market_day_open_lane_v1(
            &day_open_facts,
            &metadata.instrument_id,
            MarketDayOpenLaneContextV1::NoPriorCommittedLane {
                generation_id: &generation,
                lot_size_units: metadata.spec.lot_size_units(),
                temporary_impact_cap_bps: impact_cap,
                permanent_impact_cap_bps: impact_cap,
                inventory_pressure_cap_bps: impact_cap,
                math_algorithm_version: impact_policy.math_algorithm_version(),
            },
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("market lane {}: {failure}", metadata.instrument_id),
            )
        })?;
        market_states.insert(metadata.instrument_id.clone(), state);
    }
    for _ in 0..tick {
        market_states = advance_all_snapshots_to_next_tick_v1(&market_states)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("derive initial tick {tick}: {failure}"),
                )
            })?
            .ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("initial tick {tick} exceeds derived market day"),
                )
            })?;
    }

    let mut market_hashes = Vec::with_capacity(prepared_markets.len());
    for metadata in &prepared_markets {
        let state = market_states.get(&metadata.instrument_id).ok_or_else(|| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("market state is missing {}", metadata.instrument_id),
            )
        })?;
        let lane_facts = day_open_facts
            .lanes()
            .get(&metadata.instrument_id)
            .ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("day-open lane fact is missing {}", metadata.instrument_id),
                )
            })?;
        let market_base = MarketBaseSnapshot::new(
            metadata.instrument_id.clone(),
            metadata.spec.instrument_spec_hash().to_owned(),
            day_id,
            tick,
            generation.clone(),
            state.snapshot().clean_mark(),
            metadata.volatility_state,
            metadata.event_tags.clone(),
            metadata.availability,
            GENESIS_HASH.to_owned(),
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("market base snapshot: {failure}"),
            )
        })?;
        market_hashes.push(MarketSeedHashes {
            instrument_spec_hash: metadata.spec.instrument_spec_hash().to_owned(),
            market_base_hash: state.snapshot().market_base_snapshot_hash().to_owned(),
            static_market_base_hash: market_base.market_base_snapshot_hash().to_owned(),
            day_open_lane_fact_hash: lane_facts.fact_hash().to_owned(),
            participant_open_hash: state.snapshot().participant_open_input_hash().to_owned(),
            participant_liquidity_hash: state
                .snapshot()
                .participant_liquidity_input_hash()
                .to_owned(),
            tick_allocation_policy_hash: state.day_state().tick_allocation_policy_hash().to_owned(),
            tick_allocation_curve_hash: state.day_state().tick_allocation_curve_hash().to_owned(),
            quote_hash: state.snapshot().snapshot_hash().to_owned(),
        });
    }
    if !market_states.contains_key(&primary_instrument_id) {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            "primaryInstrumentId is not present in markets",
        ));
    }
    let instruments = market_states.keys().cloned().collect::<BTreeSet<_>>();
    let lane_set = MarketLaneSetV1::new(market_states.clone()).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("market lane set: {failure}"),
        )
    })?;
    let clock = MarketSessionClockV1::from_lanes(lane_set).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("market session clock: {failure}"),
        )
    })?;
    let market_state = LiveMarketStateV1::from_clock(clock, impact_policy.clone(), tick)
        .map_err(map_runtime_error)?;
    let configuration = MarketRuntimeConfigurationV1::new(
        primary_instrument_id.clone(),
        configuration_input.multi_instrument_enabled,
        configuration_input.maximum_instrument_count,
        configuration_input.synchronized_clock_required,
        configuration_input.dynamic_instrument_registration_enabled,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("market configuration: {failure:?}"),
        )
    })?;
    let composition_markets = market_states
        .iter()
        .map(|(instrument_id, state)| {
            RuntimeCompositionMarketV1::new(state.clone(), None)
                .map(|market| (instrument_id.clone(), market))
        })
        .collect::<Result<BTreeMap<_, _>, _>>()
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("market composition: {failure:?}"),
            )
        })?;
    let composition = derive_runtime_identity_v1(
        &runtime_id,
        &generation,
        &composition_markets,
        &impact_policy,
        &reservation_policy,
        &configuration,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Runtime,
            format!("runtime composition: {failure:?}"),
        )
    })?;
    let accounts = account_inputs
        .into_iter()
        .map(account_bootstrap)
        .collect::<Result<Vec<_>, _>>()?;
    if accounts.is_empty() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::Account,
            "at least one account is required",
        ));
    }
    let account_count = accounts.len();
    let config = LiveCashStockConfigV1::new(
        generation_id,
        max_active_orders,
        reservation_policy.clone(),
        accounts,
    )
    .map_err(map_runtime_error)?;
    let runtime = LiveCashStockRuntimeV1::initialize(config, market_state.view())
        .map_err(map_runtime_error)?;
    runtime
        .encode_binary_snapshot()
        .map_err(map_runtime_error)?;
    let runtime_state_hash = runtime
        .capture_snapshot()
        .map_err(map_runtime_error)?
        .state_hash()
        .to_owned();
    let side_domains = decode_side_domains(
        side_domain_input,
        generation_id,
        &instruments,
        market_state.clock(),
    )?;
    let bootstrap_hash = compute_bootstrap_hash(
        &runtime_state_hash,
        &primary_instrument_id,
        &impact_policy,
        &reservation_policy,
        &configuration,
        campaign_start_configuration.as_ref(),
        &composition.composition_hash,
        day_open_facts.facts_hash(),
        &market_hashes,
    )?;
    Ok(HostRuntimeBootstrapResultV1 {
        runtime,
        market_state,
        primary_instrument_id,
        product_catalog: side_domains.product_catalog,
        product_quotes: side_domains.product_quotes,
        fund_runtime: side_domains.fund_runtime,
        dividend_runtime: side_domains.dividend_runtime,
        company_day: side_domains.company_day,
        campaign_start_configuration,
        termination_events: side_domains.termination_events,
        termination_store: side_domains.termination_store,
        configuration_hash: configuration.configuration_hash().to_owned(),
        composition_hash: composition.composition_hash,
        bootstrap_hash,
        market_count: market_states.len(),
        account_count,
    })
}

struct DecodedFirstDayObservation {
    observation: MarketDayOpenObservationV1,
    ordered_lanes: Vec<(String, bool)>,
}

fn decode_first_day_observation(
    value: FirstDayObservationDto,
) -> Result<DecodedFirstDayObservation, HostRuntimeBootstrapErrorV1> {
    let FirstDayObservationDto { day_id, lanes } = value;
    let mut ordered_lanes = Vec::with_capacity(lanes.len());
    let mut decoded_lanes = BTreeMap::new();
    let mut previous_instrument: Option<String> = None;
    for lane in lanes {
        let (instrument_id, decoded, frozen) = decode_first_day_lane(lane)?;
        if let Some(previous) = previous_instrument.as_deref() {
            if instrument_id.as_str() <= previous {
                return Err(error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    "firstDayObservation lanes must be strictly sorted by instrumentId",
                ));
            }
        }
        previous_instrument = Some(instrument_id.clone());
        if decoded_lanes
            .insert(instrument_id.clone(), decoded)
            .is_some()
        {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("duplicate first-day lane {instrument_id}"),
            ));
        }
        ordered_lanes.push((instrument_id, frozen));
    }
    let observation =
        MarketDayOpenObservationV1::new(day_id, decoded_lanes).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("first-day observation: {failure}"),
            )
        })?;
    Ok(DecodedFirstDayObservation {
        observation,
        ordered_lanes,
    })
}

fn decode_first_day_lane(
    lane: RawDayOpenLaneDto,
) -> Result<(String, MarketDayOpenLaneObservationV1, bool), HostRuntimeBootstrapErrorV1> {
    match lane {
        RawDayOpenLaneDto::Observed {
            instrument_id,
            external_reference_price_raw,
            shares_outstanding_units,
            liquidity_policy,
            tick_allocation_policy_version,
            tick_share_factor_ppm,
            company_evidence_hash,
            valuation_evidence_hash,
            participant,
        } => {
            let decoded =
                MarketDayOpenLaneObservationV1::Observed(Box::new(MarketDayOpenObservedLaneV1 {
                    instrument_id: instrument_id.clone(),
                    external_reference_price: Price::from_raw(external_reference_price_raw)
                        .map_err(|failure| {
                            error(
                                HostRuntimeBootstrapErrorCodeV1::Market,
                                format!("externalReferencePriceRaw: {failure}"),
                            )
                        })?,
                    shares_outstanding_units,
                    liquidity_policy: decode_liquidity_policy(liquidity_policy)?,
                    tick_policy: decode_tick_policy(
                        tick_allocation_policy_version,
                        tick_share_factor_ppm,
                    )?,
                    company_evidence_hash,
                    valuation_evidence_hash,
                    participant: decode_participant_observation(*participant)?,
                }));
            Ok((instrument_id, decoded, false))
        }
        RawDayOpenLaneDto::Frozen {
            instrument_id,
            shares_outstanding_units,
            liquidity_policy,
            tick_allocation_policy_version,
            tick_share_factor_ppm,
        } => {
            let decoded = MarketDayOpenLaneObservationV1::Frozen(MarketDayOpenFrozenLaneV1 {
                instrument_id: instrument_id.clone(),
                shares_outstanding_units,
                liquidity_policy: decode_liquidity_policy(liquidity_policy)?,
                tick_policy: decode_tick_policy(
                    tick_allocation_policy_version,
                    tick_share_factor_ppm,
                )?,
            });
            Ok((instrument_id, decoded, true))
        }
    }
}

fn decode_liquidity_policy(
    policy: LiquidityPolicyDto,
) -> Result<MarketDayOpenLiquidityPolicyV1, HostRuntimeBootstrapErrorV1> {
    MarketDayOpenLiquidityPolicyV1::new(
        RatePpm::from_unit_interval(policy.daily_liquidity_rate_ppm).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("dailyLiquidityRatePpm: {failure}"),
            )
        })?,
        RatePpm::from_unit_interval(policy.total_spread_rate_ppm).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("totalSpreadRatePpm: {failure}"),
            )
        })?,
        policy.maximum_daily_volume_units,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("liquidity policy: {failure}"),
        )
    })
}

fn decode_tick_policy(
    policy_version: u64,
    tick_share_factor_ppm: i64,
) -> Result<MarketDayOpenTickPolicyV1, HostRuntimeBootstrapErrorV1> {
    MarketDayOpenTickPolicyV1::new(
        policy_version,
        RatePpm::from_unit_interval(tick_share_factor_ppm).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("tickShareFactorPpm: {failure}"),
            )
        })?,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("tick allocation policy: {failure}"),
        )
    })
}

fn decode_participant_observation(
    participant: ParticipantObservationDto,
) -> Result<MarketDayOpenParticipantObservationV1, HostRuntimeBootstrapErrorV1> {
    let participant_context = participant
        .context_payload
        .as_deref()
        .map(sxb_market::decode_participant_market_context_v1)
        .transpose()
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("participant context payload is invalid: {failure}"),
            )
        })?;
    let data_quality = parse_data_quality(&participant.open.data_quality)?;
    let open = MarketDayOpenParticipantOpenV1 {
        input_id: participant.open.input_id,
        config_hash: participant.open.config_hash,
        participant_policy_version: participant.open.participant_policy_version,
        instrument_state_version: participant.open.instrument_state_version,
        participant_state_hash: participant.open.participant_state_hash,
        previous_day_summary_hash: participant
            .open
            .previous_day_summary_hash
            .into_required("previousDaySummaryHash")?,
        retail_activity_delta_ppm: RatePpm::from_ppm(participant.open.retail_activity_delta_ppm)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("retailActivityDeltaPpm: {failure}"),
                )
            })?,
        institution_activity_delta_ppm: RatePpm::from_ppm(
            participant.open.institution_activity_delta_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("institutionActivityDeltaPpm: {failure}"),
            )
        })?,
        faction_activity_delta_ppm: RatePpm::from_ppm(participant.open.faction_activity_delta_ppm)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("factionActivityDeltaPpm: {failure}"),
                )
            })?,
        retail_participation_ppm: RatePpm::from_unit_interval(
            participant.open.retail_participation_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("retailParticipationPpm: {failure}"),
            )
        })?,
        institution_participation_ppm: RatePpm::from_unit_interval(
            participant.open.institution_participation_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("institutionParticipationPpm: {failure}"),
            )
        })?,
        faction_participation_ppm: RatePpm::from_unit_interval(
            participant.open.faction_participation_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("factionParticipationPpm: {failure}"),
            )
        })?,
        external_flow_pressure_bps: RateBps::from_minor_units(
            participant.open.external_flow_pressure_bps_minor_units,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("externalFlowPressureBpsMinorUnits: {failure}"),
            )
        })?,
        attention_ppm: RatePpm::from_unit_interval(participant.open.attention_ppm).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("attentionPpm: {failure}"),
                )
            },
        )?,
        liquidity_stress_ppm: RatePpm::from_unit_interval(participant.open.liquidity_stress_ppm)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("liquidityStressPpm: {failure}"),
                )
            })?,
        borrow_supply_hint_units: Quantity::from_units(participant.open.borrow_supply_hint_units)
            .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("borrowSupplyHintUnits: {failure}"),
            )
        })?,
        data_quality,
    };
    let liquidity = MarketDayOpenParticipantLiquidityV1 {
        input_id: participant.liquidity.input_id,
        retail_flow_ppm: RatePpm::from_ppm(participant.liquidity.retail_flow_ppm).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("retailFlowPpm: {failure}"),
                )
            },
        )?,
        institution_flow_ppm: RatePpm::from_ppm(participant.liquidity.institution_flow_ppm)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("institutionFlowPpm: {failure}"),
                )
            })?,
        faction_flow_ppm: RatePpm::from_ppm(participant.liquidity.faction_flow_ppm).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    format!("factionFlowPpm: {failure}"),
                )
            },
        )?,
        retail_participation_ppm: RatePpm::from_unit_interval(
            participant.liquidity.retail_participation_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("liquidity retailParticipationPpm: {failure}"),
            )
        })?,
        institution_participation_ppm: RatePpm::from_unit_interval(
            participant.liquidity.institution_participation_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("liquidity institutionParticipationPpm: {failure}"),
            )
        })?,
        faction_participation_ppm: RatePpm::from_unit_interval(
            participant.liquidity.faction_participation_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("liquidity factionParticipationPpm: {failure}"),
            )
        })?,
        flow_pressure_bps: RateBps::from_minor_units(
            participant.liquidity.flow_pressure_bps_minor_units,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("flowPressureBpsMinorUnits: {failure}"),
            )
        })?,
    };
    Ok(MarketDayOpenParticipantObservationV1 {
        expected_war_risk_bps: RateBps::from_minor_units(
            participant.expected_war_risk_bps_minor_units,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("expectedWarRiskBpsMinorUnits: {failure}"),
            )
        })?,
        previous_liquidity_snapshot_hash: participant.previous_liquidity_snapshot_hash,
        open,
        liquidity,
        participant_context,
    })
}

struct PreparedMarketMetadata {
    instrument_id: String,
    spec: InstrumentSpec,
    volatility_state: VolatilityState,
    event_tags: Vec<String>,
    availability: InstrumentAvailability,
}

struct MarketSeedHashes {
    instrument_spec_hash: String,
    market_base_hash: String,
    static_market_base_hash: String,
    day_open_lane_fact_hash: String,
    participant_open_hash: String,
    participant_liquidity_hash: String,
    tick_allocation_policy_hash: String,
    tick_allocation_curve_hash: String,
    quote_hash: String,
}

#[cfg(any(test, debug_assertions))]
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyTestBootstrapRequestDto {
    schema_version: u32,
    runtime_id: String,
    generation: String,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    primary_instrument_id: String,
    reservation_policy: ReservationPolicyDto,
    impact_policy: ImpactPolicyDto,
    market_configuration: MarketConfigurationDto,
    markets: Vec<LegacyTestMarketSeedDto>,
    accounts: Vec<AccountSeedDto>,
}

#[cfg(any(test, debug_assertions))]
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyTestMarketSeedDto {
    instrument_id: String,
    instrument_kind: String,
    code: String,
    lot_size_units: i64,
    tick_size_raw: i64,
    margin_policy_id: String,
    liquidity_policy_id: String,
    display_name_key: String,
    status: String,
    termination_policy_id: Option<String>,
    reference_price_raw: i64,
    volatility_state: String,
    event_tags: Vec<String>,
    instrument_availability: String,
    shares_outstanding_units: i64,
    liquidity_policy: LiquidityPolicyDto,
    player_participation_ppm: i64,
    tick_allocation: LegacyTestTickAllocationDto,
}

#[cfg(any(test, debug_assertions))]
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyTestTickAllocationDto {
    policy_version: u64,
    seed: i64,
    tick_share_factor_ppm: i64,
}

/// 调试测试构建仅启用固定测试 runtimeId 的兼容解码；发布构建只接受当前原始观察结构。
#[cfg(any(test, debug_assertions))]
fn decode_legacy_test_bootstrap(
    source: &str,
) -> Option<Result<BootstrapRequestDto, HostRuntimeBootstrapErrorV1>> {
    let value: serde_json::Value = serde_json::from_str(source).ok()?;
    let runtime_id = value.get("runtimeId")?.as_str()?;
    let allowed = if cfg!(test) {
        runtime_id == "runtime-market-cutover-test"
    } else {
        runtime_id == "runtime-live-test"
    };
    if !allowed {
        return None;
    }
    Some(
        serde_json::from_value::<LegacyTestBootstrapRequestDto>(value)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                    format!("host bootstrap test fixture JSON: {failure}"),
                )
            })
            .map(LegacyTestBootstrapRequestDto::into_raw_request),
    )
}

#[cfg(any(test, debug_assertions))]
impl LegacyTestBootstrapRequestDto {
    fn into_raw_request(self) -> BootstrapRequestDto {
        let LegacyTestBootstrapRequestDto {
            schema_version,
            runtime_id,
            generation,
            day_id,
            tick,
            ticks_per_day,
            max_active_orders,
            primary_instrument_id,
            reservation_policy,
            impact_policy,
            market_configuration,
            markets,
            accounts,
        } = self;
        let mut metadata = Vec::with_capacity(markets.len());
        let mut lanes = Vec::with_capacity(markets.len());
        for (index, market) in markets.into_iter().enumerate() {
            let LegacyTestMarketSeedDto {
                instrument_id,
                instrument_kind,
                code,
                lot_size_units,
                tick_size_raw,
                margin_policy_id,
                liquidity_policy_id,
                display_name_key,
                status,
                termination_policy_id,
                reference_price_raw,
                volatility_state,
                event_tags,
                instrument_availability,
                shares_outstanding_units,
                liquidity_policy,
                player_participation_ppm,
                tick_allocation:
                    LegacyTestTickAllocationDto {
                        policy_version,
                        seed,
                        tick_share_factor_ppm,
                    },
            } = market;
            debug_assert_eq!(
                player_participation_ppm, 1_000_000,
                "legacy test fixture participation"
            );
            debug_assert!(seed >= 0, "legacy test fixture tick seed");
            metadata.push(MarketMetadataDto {
                instrument_id: instrument_id.clone(),
                instrument_kind,
                code,
                lot_size_units,
                tick_size_raw,
                margin_policy_id,
                liquidity_policy_id,
                display_name_key,
                status,
                termination_policy_id: RequiredNullable::Present(termination_policy_id),
                frozen_fallback_reference_price_raw: RequiredNullable::Present(None),
                volatility_state,
                event_tags,
                instrument_availability,
            });
            lanes.push(RawDayOpenLaneDto::Observed {
                instrument_id,
                external_reference_price_raw: reference_price_raw,
                shares_outstanding_units,
                liquidity_policy,
                tick_allocation_policy_version: policy_version,
                tick_share_factor_ppm,
                company_evidence_hash: "a".repeat(64),
                valuation_evidence_hash: "b".repeat(64),
                participant: Box::new(ParticipantObservationDto {
                    expected_war_risk_bps_minor_units: 0,
                    previous_liquidity_snapshot_hash: GENESIS_HASH.to_owned(),
                    open: ParticipantOpenObservationDto {
                        input_id: format!("participant-open-{generation}-{day_id}-{index}"),
                        config_hash: "c".repeat(64),
                        participant_policy_version: 1,
                        instrument_state_version: 1,
                        participant_state_hash: "d".repeat(64),
                        previous_day_summary_hash: RequiredNullable::Present(None),
                        retail_activity_delta_ppm: 0,
                        institution_activity_delta_ppm: 0,
                        faction_activity_delta_ppm: 0,
                        retail_participation_ppm: 0,
                        institution_participation_ppm: 0,
                        faction_participation_ppm: 0,
                        external_flow_pressure_bps_minor_units: 0,
                        attention_ppm: 0,
                        liquidity_stress_ppm: 0,
                        borrow_supply_hint_units: 0,
                        data_quality: "VALID".to_owned(),
                    },
                    liquidity: ParticipantLiquidityObservationDto {
                        input_id: format!("participant-liquidity-{generation}-{day_id}-{index}"),
                        retail_flow_ppm: 0,
                        institution_flow_ppm: 0,
                        faction_flow_ppm: 0,
                        retail_participation_ppm: 0,
                        institution_participation_ppm: 0,
                        faction_participation_ppm: 0,
                        flow_pressure_bps_minor_units: 0,
                    },
                    context_payload: None,
                }),
            });
        }
        BootstrapRequestDto {
            schema_version,
            runtime_id,
            generation,
            day_id,
            tick,
            ticks_per_day,
            max_active_orders,
            primary_instrument_id,
            reservation_policy,
            impact_policy,
            market_configuration,
            markets: metadata,
            first_day_observation: FirstDayObservationDto { day_id, lanes },
            accounts,
            side_domains: SideDomainsDto::default(),
            campaign_start_configuration_snapshot: None,
        }
    }
}

fn decode_side_domains(
    domains: SideDomainsDto,
    generation_id: GenerationId,
    market_instrument_ids: &BTreeSet<String>,
    market_clock: &MarketSessionClockV1,
) -> Result<DecodedSideDomains, HostRuntimeBootstrapErrorV1> {
    let SideDomainsDto {
        product_catalog_snapshot,
        product_quote_snapshot,
        fund_runtime_snapshot,
        dividend_runtime_snapshot,
        company_catalog_snapshot,
        company_day_snapshot,
        company_lifecycle_snapshot,
        termination_events_snapshot,
        termination_store_snapshot,
        industry_disruption_snapshot,
        company_day_initialization,
        product_catalog_initialization,
        product_quotes_initialization,
        fund_runtime_initialization,
        dividend_runtime_initialization,
    } = domains;

    if industry_disruption_snapshot.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            "standalone industryDisruptionSnapshot is unsupported; submit it inside companyDaySnapshot",
        ));
    }
    let has_company_snapshot =
        company_day_snapshot.is_some() || company_lifecycle_snapshot.is_some();
    let has_company_initialization = company_day_initialization.is_some();
    if has_company_snapshot && has_company_initialization {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "companyDayInitialization cannot be combined with companyDaySnapshot or companyLifecycleSnapshot",
        ));
    }
    if has_company_initialization && company_catalog_snapshot.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "companyDayInitialization carries its own catalog and cannot be paired with companyCatalogSnapshot",
        ));
    }
    if !has_company_initialization && company_catalog_snapshot.is_some() != has_company_snapshot {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "companyCatalogSnapshot must be paired with companyDaySnapshot or companyLifecycleSnapshot",
        ));
    }
    let has_company_input = has_company_snapshot || has_company_initialization;
    if termination_events_snapshot.is_some() != termination_store_snapshot.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "terminationEventsSnapshot and terminationStoreSnapshot must be paired",
        ));
    }
    if termination_events_snapshot.is_some() && !has_company_input {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "termination side domains require company day or legacy lifecycle and company catalog",
        ));
    }
    if product_catalog_snapshot.is_some() && product_catalog_initialization.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "productCatalogSnapshot and productCatalogInitialization must be mutually exclusive",
        ));
    }
    if product_quote_snapshot.is_some() && product_quotes_initialization.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "productQuoteSnapshot and productQuotesInitialization must be mutually exclusive",
        ));
    }
    if fund_runtime_snapshot.is_some() && fund_runtime_initialization.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "fundRuntimeSnapshot and fundRuntimeInitialization must be mutually exclusive",
        ));
    }
    if dividend_runtime_snapshot.is_some() && dividend_runtime_initialization.is_some() {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "dividendRuntimeSnapshot and dividendRuntimeInitialization must be mutually exclusive",
        ));
    }
    let has_product_catalog =
        product_catalog_snapshot.is_some() || product_catalog_initialization.is_some();
    let has_product_quotes =
        product_quote_snapshot.is_some() || product_quotes_initialization.is_some();
    let has_fund = fund_runtime_snapshot.is_some() || fund_runtime_initialization.is_some();
    if (has_product_quotes || has_fund) && !has_product_catalog {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "product quote and fund side domains require a product catalog",
        ));
    }
    if has_fund && !has_product_quotes {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "fund side domain requires product quotes",
        ));
    }

    let product_catalog = match (product_catalog_snapshot, product_catalog_initialization) {
        (Some(source), None) => {
            Some(decode_product_catalog_binary(&source).map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productCatalogSnapshot: {failure}"),
                )
            })?)
        }
        (None, Some(initialization)) => {
            Some(build_initial_product_catalog(initialization, market_clock)?)
        }
        (None, None) => None,
        (Some(_), Some(_)) => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "product catalog snapshot and initialization cannot coexist",
            ));
        }
    };
    if let Some(catalog) = product_catalog.as_ref() {
        validate_product_index_market_closure(catalog.catalog(), market_instrument_ids)?;
    }

    let product_quotes = match (product_quote_snapshot, product_quotes_initialization) {
        (Some(source), None) => {
            Some(decode_commodity_quotes_binary(&source).map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productQuoteSnapshot: {failure}"),
                )
            })?)
        }
        (None, Some(initialization)) => {
            let catalog = product_catalog.as_ref().ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    "productQuotesInitialization requires a product catalog",
                )
            })?;
            Some(build_initial_product_quotes(
                initialization,
                catalog,
                market_clock,
            )?)
        }
        (None, None) => None,
        (Some(_), Some(_)) => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "product quote snapshot and initialization cannot coexist",
            ));
        }
    };
    if let (Some(catalog), Some(quotes)) = (product_catalog.as_ref(), product_quotes.as_ref()) {
        for key in quotes.registry().series().keys() {
            if catalog.catalog().registry().record(key).is_none() {
                return Err(error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    "product quotes reference a commodity outside the product catalog",
                ));
            }
        }
    }

    let fund_runtime = match (fund_runtime_snapshot, fund_runtime_initialization) {
        (Some(source), None) => Some(decode_fund_runtime_snapshot_binary(&source).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("fundRuntimeSnapshot: {failure}"),
                )
            },
        )?),
        (None, Some(initialization)) => {
            let catalog = product_catalog.as_ref().ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    "fundRuntimeInitialization requires a product catalog",
                )
            })?;
            Some(build_initial_fund_runtime(
                initialization,
                catalog,
                market_clock,
            )?)
        }
        (None, None) => None,
        (Some(_), Some(_)) => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "fund runtime snapshot and initialization cannot coexist",
            ));
        }
    };
    if fund_runtime
        .as_ref()
        .is_some_and(|value| value.service_tick().is_none() || value.service_day().is_none())
    {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "fund runtime snapshot must contain its service clock",
        ));
    }

    let dividend_runtime = match (dividend_runtime_snapshot, dividend_runtime_initialization) {
        (Some(source), None) => Some(decode_dividend_runtime_snapshot_binary(&source).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("dividendRuntimeSnapshot: {failure}"),
                )
            },
        )?),
        (None, Some(initialization)) => Some(build_initial_dividend_runtime(
            initialization,
            market_clock,
        )?),
        (None, None) => None,
        (Some(_), Some(_)) => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "dividend runtime snapshot and initialization cannot coexist",
            ));
        }
    };
    if dividend_runtime
        .as_ref()
        .is_some_and(|value| value.service_day().is_none())
    {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            "dividend runtime snapshot must contain its service day",
        ));
    }

    validate_live_market_side_domain_clock_state(
        market_clock,
        &LiveMarketSideDomainStateV1 {
            fund_runtime: fund_runtime.clone(),
            dividend_runtime: dividend_runtime.clone(),
            company_day: None,
        },
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            format!("side-domain clock closure: {failure}"),
        )
    })?;

    let company_day = if let Some(initialization) = company_day_initialization {
        Some(build_initial_company_day(initialization, market_clock)?)
    } else {
        match company_catalog_snapshot.as_deref() {
            Some(catalog_source) => {
                let catalog = decode_company_catalog_binary(catalog_source).map_err(|failure| {
                    error(
                        HostRuntimeBootstrapErrorCodeV1::SideDomain,
                        format!("companyCatalogSnapshot: {failure}"),
                    )
                })?;
                let snapshot = match (
                    company_day_snapshot.as_deref(),
                    company_lifecycle_snapshot.as_deref(),
                ) {
                    (Some(day_source), legacy_source) => {
                        let day =
                            decode_company_day_snapshot_binary(day_source).map_err(|failure| {
                                error(
                                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                                    format!("companyDaySnapshot: {failure}"),
                                )
                            })?;
                        if let Some(legacy_source) = legacy_source {
                            let legacy = decode_company_lifecycle_snapshot_binary(legacy_source)
                                .map_err(|failure| {
                                    error(
                                        HostRuntimeBootstrapErrorCodeV1::SideDomain,
                                        format!("companyLifecycleSnapshot: {failure}"),
                                    )
                                })?;
                            if &legacy != day.lifecycle() {
                                return Err(error(
                                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                                    "companyDaySnapshot and companyLifecycleSnapshot disagree on lifecycle state",
                                ));
                            }
                        }
                        day
                    }
                    (None, Some(legacy_source)) => {
                        let legacy = decode_company_lifecycle_snapshot_binary(legacy_source)
                            .map_err(|failure| {
                                error(
                                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                                    format!("companyLifecycleSnapshot: {failure}"),
                                )
                            })?;
                        CompanyDaySnapshotV1::from_legacy_lifecycle_snapshot(legacy).map_err(
                            |failure| {
                                error(
                                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                                    format!("legacy company lifecycle wrap: {failure}"),
                                )
                            },
                        )?
                    }
                    (None, None) => {
                        return Err(error(
                            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                            "company catalog requires companyDaySnapshot or companyLifecycleSnapshot",
                        ));
                    }
                };
                let domain = CompanyDayDomainV1::restore(snapshot, catalog).map_err(|failure| {
                    error(
                        HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                        format!("company day restore: {failure}"),
                    )
                })?;
                Some(domain)
            }
            None => None,
        }
    };

    let (termination_events, termination_store) = match (
        termination_events_snapshot.as_deref(),
        termination_store_snapshot.as_deref(),
    ) {
        (Some(events_source), Some(store_source)) => {
            let events =
                decode_termination_event_snapshot_binary(events_source).map_err(|failure| {
                    error(
                        HostRuntimeBootstrapErrorCodeV1::SideDomain,
                        format!("terminationEventsSnapshot: {failure}"),
                    )
                })?;
            let store =
                decode_termination_store_snapshot_binary(store_source).map_err(|failure| {
                    error(
                        HostRuntimeBootstrapErrorCodeV1::SideDomain,
                        format!("terminationStoreSnapshot: {failure}"),
                    )
                })?;
            let domain = company_day.as_ref().ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    "termination side domains require company day",
                )
            })?;
            let snapshot = domain.lifecycle().capture_snapshot().map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    format!("company lifecycle capture for termination closure: {failure}"),
                )
            })?;
            let all_empty = snapshot.states().is_empty()
                && events.events().is_empty()
                && store.price_records().is_empty()
                && store.plans().is_empty()
                && store.settlement_entries().is_empty()
                && store.queues().is_empty()
                && store.batches().is_empty()
                && store.cashflows().is_empty()
                && store.quotes().is_empty();
            if !all_empty {
                sxb_corporate::CorporateStatePartV1::new(generation_id, &events, &store, &snapshot)
                    .map_err(|failure| {
                        error(
                            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                            format!("termination side-domain closure: {failure}"),
                        )
                    })?;
            }
            (Some(events), Some(store))
        }
        (None, None) => (None, None),
        _ => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "terminationEventsSnapshot and terminationStoreSnapshot must be paired",
            ));
        }
    };
    Ok(DecodedSideDomains {
        product_catalog,
        product_quotes,
        fund_runtime,
        dividend_runtime,
        company_day,
        termination_events,
        termination_store,
    })
}

fn build_initial_product_catalog(
    initialization: ProductCatalogInitializationDto,
    market_clock: &MarketSessionClockV1,
) -> Result<ProductCatalogSnapshotV1, HostRuntimeBootstrapErrorV1> {
    let current_day = market_clock.day_id();
    let policy = CommodityListingPolicyV1::new(
        initialization.policy.policy_id,
        initialization.policy.minimum_history_game_days,
        initialization.policy.minimum_active_trade_days,
        initialization.policy.minimum_production_markets,
        initialization.policy.minimum_demand_markets,
        initialization.policy.minimum_economic_scale,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("productCatalogInitialization.policy: {failure}"),
        )
    })?;
    let prohibited = initialization
        .venue
        .prohibited_commodities
        .iter()
        .map(CommodityKeyDto::to_domain)
        .collect::<Result<Vec<_>, _>>()?;
    let venue = ExchangeVenuePolicyV1::new(
        initialization.venue.venue_id,
        initialization.venue.jurisdiction_id,
        prohibited,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("productCatalogInitialization.venue: {failure}"),
        )
    })?;
    let mut observations = Vec::with_capacity(initialization.observations.len());
    for observation in initialization.observations {
        if observation.as_of_game_day != current_day {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                format!(
                    "product catalog observation day {} differs from bootstrap day {current_day}",
                    observation.as_of_game_day
                ),
            ));
        }
        let key = observation.key.to_domain()?;
        observations.push(
            sxb_products::CommodityCatalogObservationV1::new(
                key,
                observation.as_of_game_day,
                observation.production_market_count,
                observation.demand_market_count,
                observation.economic_scale,
                observation.has_economic_sample,
                observation.positive_reference_price,
                observation.stable_identity,
                observation.non_economic,
                observation.meta,
                observation.personnel,
                observation.story_only_market,
            )
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productCatalogInitialization.observations: {failure}"),
                )
            })?,
        );
    }
    let mut catalog = ProductCatalogV1::from_catalog_observations(policy, venue, &observations)
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("productCatalogInitialization: {failure}"),
            )
        })?;

    let missing_keys = initialization
        .source_missing_commodity_keys
        .iter()
        .map(CommodityKeyDto::to_domain)
        .collect::<Result<Vec<_>, _>>()?;
    match (
        missing_keys.is_empty(),
        initialization.source_missing_as_of_game_day,
    ) {
        (true, Some(_)) => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "sourceMissingAsOfGameDay requires nonempty sourceMissingCommodityKeys",
            ));
        }
        (false, None) => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "sourceMissingCommodityKeys require sourceMissingAsOfGameDay",
            ));
        }
        (false, Some(day)) if day != current_day => {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                format!("sourceMissingAsOfGameDay {day} differs from bootstrap day {current_day}"),
            ));
        }
        _ => {}
    }
    if !missing_keys.is_empty() {
        let day = initialization
            .source_missing_as_of_game_day
            .ok_or_else(|| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    "sourceMissingAsOfGameDay is required",
                )
            })?;
        catalog = catalog
            .with_source_missing(&missing_keys, day)
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productCatalogInitialization.sourceMissing: {failure}"),
                )
            })?;
    }
    let indices = initialization
        .indices
        .into_iter()
        .map(ProductIndexDefinitionDto::into_domain)
        .collect::<Result<Vec<_>, _>>()?;
    let catalog =
        ProductCatalogV1::new(catalog.registry().clone(), indices).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("productCatalogInitialization.indices: {failure}"),
            )
        })?;
    ProductCatalogSnapshotV1::new(catalog).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("productCatalogInitialization snapshot: {failure}"),
        )
    })
}

fn build_initial_product_quotes(
    initialization: ProductQuotesInitializationDto,
    catalog: &ProductCatalogSnapshotV1,
    market_clock: &MarketSessionClockV1,
) -> Result<CommodityQuoteSnapshotV1, HostRuntimeBootstrapErrorV1> {
    let current_day = market_clock.day_id();
    let current_tick = u64::from(market_clock.local_tick());
    let mut observations = Vec::with_capacity(initialization.observations.len());
    let mut seen = BTreeSet::new();
    let mut previous: Option<(String, String, String)> = None;
    for observation in initialization.observations {
        if observation.game_day != current_day || observation.tick != current_tick {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                format!(
                    "product quote observation day/tick {}/{} differs from bootstrap {}/{}",
                    observation.game_day, observation.tick, current_day, current_tick
                ),
            ));
        }
        let converted = observation.into_domain()?;
        let identity = (
            converted.commodity().source_mod_id().to_owned(),
            converted.commodity().commodity_id().to_owned(),
            converted.market_id().to_owned(),
        );
        if !seen.insert(identity.clone()) {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "product quote market observation identity is duplicated",
            ));
        }
        if previous.as_ref().is_some_and(|value| value >= &identity) {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "product quote observations must be sorted by commodity and market",
            ));
        }
        previous = Some(identity);
        if catalog
            .catalog()
            .registry()
            .record(converted.commodity())
            .is_none()
        {
            return Err(error(
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "product quote observation references a commodity outside the product catalog",
            ));
        }
        observations.push(converted);
    }
    let mut registry = CommodityQuoteRegistryV1::empty().map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("productQuotesInitialization registry: {failure}"),
        )
    })?;
    registry
        .observe(catalog.catalog(), &observations)
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("productQuotesInitialization: {failure}"),
            )
        })?;
    Ok(CommodityQuoteSnapshotV1::new(registry))
}

fn build_initial_fund_runtime(
    initialization: FundRuntimeInitializationDto,
    catalog: &ProductCatalogSnapshotV1,
    market_clock: &MarketSessionClockV1,
) -> Result<FundRuntimeOwnerV1, HostRuntimeBootstrapErrorV1> {
    let index_id = initialization
        .index_id
        .unwrap_or_else(|| "sxb-composite".to_owned());
    if !catalog.catalog().indices().contains_key(&index_id) {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            format!(
                "fundRuntimeInitialization.indexId {index_id} is absent from the product catalog"
            ),
        ));
    }
    let calendar = FundCalendarPolicyV1::stage5_default().map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("fundRuntimeInitialization.calendar: {failure}"),
        )
    })?;
    let fee = FundFeePolicyV1::new(100, 0, 0).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("fundRuntimeInitialization.fee: {failure}"),
        )
    })?;
    let quota = FundQuotaPolicyV1::new(
        Money::from_whole_credits(1_000_000).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("fundRuntimeInitialization.quota: {failure}"),
            )
        })?,
        1_000_000,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("fundRuntimeInitialization.quota: {failure}"),
        )
    })?;
    let composite = FundDefinitionV1::stage5_composite_index(index_id, fee, calendar, quota)
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("fundRuntimeInitialization.composite: {failure}"),
            )
        })?;
    let money_market = FundDefinitionV1::stage5_money_market(
        initialization
            .money_market_policy_id
            .unwrap_or_else(|| "money-market-v1".to_owned()),
        fee,
        calendar,
        quota,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("fundRuntimeInitialization.moneyMarket: {failure}"),
        )
    })?;
    let mut runtime = FundRuntimeOwnerV1::new(initialization.runtime_id, composite, money_market)
        .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("fundRuntimeInitialization: {failure}"),
        )
    })?;
    let service_tick = derived_fund_service_tick(market_clock).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            format!("fund runtime derived service tick: {failure}"),
        )
    })?;
    runtime
        .advance_to(service_tick, market_clock.day_id())
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("fundRuntimeInitialization service clock: {failure}"),
            )
        })?;
    Ok(runtime)
}

fn build_initial_dividend_runtime(
    initialization: DividendRuntimeInitializationDto,
    market_clock: &MarketSessionClockV1,
) -> Result<DividendRuntimeOwnerV1, HostRuntimeBootstrapErrorV1> {
    let mut runtime =
        DividendRuntimeOwnerV1::new(initialization.runtime_id).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("dividendRuntimeInitialization: {failure}"),
            )
        })?;
    runtime
        .advance_to(market_clock.day_id())
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("dividendRuntimeInitialization service day: {failure}"),
            )
        })?;
    Ok(runtime)
}

fn build_initial_company_day(
    initialization: CompanyDayInitializationDto,
    market_clock: &MarketSessionClockV1,
) -> Result<CompanyDayDomainV1, HostRuntimeBootstrapErrorV1> {
    let current_day = market_clock.day_id();
    if initialization.game_day != current_day {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            format!(
                "company day observation {} differs from bootstrap day {current_day}",
                initialization.game_day
            ),
        ));
    }
    let catalog =
        decode_company_catalog_binary(&initialization.catalog_snapshot).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.catalogSnapshot: {failure}"),
            )
        })?;
    let batch = initialization.batch.into_domain()?;
    let policy = initialization.policy.into_domain()?;
    if batch.game_day() != initialization.game_day {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
            format!(
                "company observation batch day {} differs from observation day {}",
                batch.game_day(),
                initialization.game_day
            ),
        ));
    }
    let evidence = initialization
        .shutdown_evidence
        .into_iter()
        .map(ShutdownFacilityEvidenceDto::into_domain)
        .collect::<Result<Vec<_>, _>>()?;
    let mut domain = CompanyDayDomainV1::new(catalog).map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("companyDayInitialization domain: {failure}"),
        )
    })?;
    let mutation = domain
        .observe_day(
            &batch,
            &policy,
            initialization.game_day,
            ShutdownBaselineObservationV1::Complete(evidence),
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization observe: {failure}"),
            )
        })?;
    if mutation.status() != CompanyDayMutationStatusV1::Applied {
        return Err(error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!(
                "companyDayInitialization was not applied: {:?}",
                mutation.reason_code()
            ),
        ));
    }
    domain.capture_snapshot().map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::SideDomain,
            format!("companyDayInitialization snapshot: {failure}"),
        )
    })?;
    Ok(domain)
}

fn validate_product_index_market_closure(
    catalog: &ProductCatalogV1,
    market_instrument_ids: &BTreeSet<String>,
) -> Result<(), HostRuntimeBootstrapErrorV1> {
    for definition in catalog.indices().values() {
        for component in definition.components() {
            if !market_instrument_ids.contains(component.instrument_id()) {
                return Err(error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                    format!(
                        "product catalog index {} references instrument {} outside bootstrap markets",
                        definition.index_id(),
                        component.instrument_id()
                    ),
                ));
            }
        }
    }
    Ok(())
}

impl CompanyObservationBatchDto {
    fn into_domain(self) -> Result<CompanyObservationBatchV1, HostRuntimeBootstrapErrorV1> {
        let mut observations = Vec::with_capacity(self.observations.len());
        for observation in self.observations {
            let coverage =
                RatePpm::from_unit_interval(observation.coverage_ppm).map_err(|failure| {
                    error(
                        HostRuntimeBootstrapErrorCodeV1::SideDomain,
                        format!("companyDayInitialization.batch.coveragePpm: {failure}"),
                    )
                })?;
            observations.push(
                CompanyMarketObservationV1::new(
                    observation.market_id,
                    observation.market_instance_id,
                    observation.market_fingerprint_hash,
                    observation.owner_faction_id,
                    observation.ownership,
                    observation.visibility,
                    observation.normalized_sector,
                    observation.sector_classified,
                    coverage,
                    observation.economic_flow_proxy,
                    observation.asset_proxy,
                    observation.readable,
                    observation.active_economy,
                    observation.market_generation,
                    observation.replacement_evidence,
                )
                .map_err(|failure| {
                    error(
                        HostRuntimeBootstrapErrorCodeV1::SideDomain,
                        format!("companyDayInitialization.batch.observations: {failure}"),
                    )
                })?,
            );
        }
        CompanyObservationBatchV1::new(
            self.scan_id,
            self.idempotency_key,
            self.capture_sequence,
            self.game_day,
            self.scan_status,
            self.adapter_enabled,
            self.baseline_ready,
            self.environment_generation,
            self.source_observation_hash,
            observations,
            self.deletion_evidence_market_ids,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.batch: {failure}"),
            )
        })
    }
}

impl CompanyLifecyclePolicyDto {
    fn into_domain(self) -> Result<CompanyLifecyclePolicyV1, HostRuntimeBootstrapErrorV1> {
        let company_listing_min_sector_coverage = RatePpm::from_unit_interval(
            self.company_listing_min_sector_coverage_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.policy: {failure}"),
            )
        })?;
        let independent_market_split_min_coverage = RatePpm::from_unit_interval(
            self.independent_market_split_min_coverage_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.policy: {failure}"),
            )
        })?;
        let suspension_coverage_threshold = RatePpm::from_unit_interval(
            self.suspension_coverage_threshold_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.policy: {failure}"),
            )
        })?;
        let delist_review_coverage_threshold = RatePpm::from_unit_interval(
            self.delist_review_coverage_threshold_ppm,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.policy: {failure}"),
            )
        })?;
        CompanyLifecyclePolicyV1::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.policy_version,
            self.company_listing_min_complete_scans,
            self.company_listing_min_economic_flow_proxy,
            self.company_listing_min_asset_proxy,
            company_listing_min_sector_coverage,
            self.independent_market_split_enabled,
            self.independent_market_split_min_market_count,
            independent_market_split_min_coverage,
            self.independent_market_split_min_economic_flow_proxy,
            self.independent_market_split_min_asset_proxy,
            self.tombstone_consecutive_complete_missing_scans,
            self.ownership_resolution_stable_scans,
            self.rebirth_consecutive_complete_scans,
            self.partial_history_min_valid_scans,
            self.mature_history_min_valid_scans,
            self.stale_after_game_days,
            suspension_coverage_threshold,
            delist_review_coverage_threshold,
            self.delist_review_consecutive_complete_scans,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.policy: {failure}"),
            )
        })
    }
}

impl ShutdownFacilityEvidenceDto {
    fn into_domain(
        self,
    ) -> Result<IndustryDisruptionFacilityEvidenceV1, HostRuntimeBootstrapErrorV1> {
        IndustryDisruptionFacilityEvidenceV1::new(
            self.facility_id,
            self.monthly_income_minor_units,
            self.remaining_disrupted_days_milli,
            self.permanent_damage_minor_units,
            self.restart_cost_minor_units,
            self.functional,
            self.disrupted,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("companyDayInitialization.shutdownEvidence: {failure}"),
            )
        })
    }
}

impl CommodityKeyDto {
    fn to_domain(&self) -> Result<CommodityKeyV1, HostRuntimeBootstrapErrorV1> {
        CommodityKeyV1::new(self.source_mod_id.clone(), self.commodity_id.clone()).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("product catalog commodity key: {failure}"),
                )
            },
        )
    }
}

impl ProductIndexDefinitionDto {
    fn into_domain(self) -> Result<IndexDefinitionV1, HostRuntimeBootstrapErrorV1> {
        let kind = IndexKindV1::from_persisted_name(&self.kind).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("productCatalogInitialization.indices: {failure}"),
            )
        })?;
        let components = self
            .components
            .into_iter()
            .map(|component| {
                IndexComponentV1::new(component.instrument_id, component.weight_ppm).map_err(
                    |failure| {
                        error(
                            HostRuntimeBootstrapErrorCodeV1::SideDomain,
                            format!("productCatalogInitialization.indices: {failure}"),
                        )
                    },
                )
            })
            .collect::<Result<Vec<_>, _>>()?;
        IndexDefinitionV1::new(self.index_id, self.display_name_key, kind, components).map_err(
            |failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productCatalogInitialization.indices: {failure}"),
                )
            },
        )
    }
}

impl ProductMarketQuoteDto {
    fn into_domain(self) -> Result<CommodityMarketQuoteV1, HostRuntimeBootstrapErrorV1> {
        let supply_price = self
            .supply_price_raw
            .map(Price::from_raw)
            .transpose()
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productQuotesInitialization.supplyPriceRaw: {failure}"),
                )
            })?;
        let demand_price = self
            .demand_price_raw
            .map(Price::from_raw)
            .transpose()
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productQuotesInitialization.demandPriceRaw: {failure}"),
                )
            })?;
        CommodityMarketQuoteV1::new(
            self.market_id,
            self.key.to_domain()?,
            self.game_day,
            self.tick,
            supply_price,
            demand_price,
            Quantity::from_units(self.supply_units).map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productQuotesInitialization.supplyUnits: {failure}"),
                )
            })?,
            Quantity::from_units(self.demand_units).map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::SideDomain,
                    format!("productQuotesInitialization.demandUnits: {failure}"),
                )
            })?,
        )
        .map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::SideDomain,
                format!("productQuotesInitialization: {failure}"),
            )
        })
    }
}

fn account_bootstrap(
    account: AccountSeedDto,
) -> Result<LiveAccountBootstrapV1, HostRuntimeBootstrapErrorV1> {
    let positions = account
        .positions
        .into_iter()
        .map(|position| {
            PositionLotV1::new(
                position.lot_id,
                position.instrument_id,
                position.signed_quantity_units,
                position.opened_tick,
                Money::from_minor_units(position.cost_per_unit_minor_units),
                position.source_fill_id,
            )
            .map_err(|failure| {
                error(
                    HostRuntimeBootstrapErrorCodeV1::Account,
                    format!("account position: {failure}"),
                )
            })
        })
        .collect::<Result<Vec<_>, _>>()?;
    LiveAccountBootstrapV1::new(
        account.account_id,
        Money::from_minor_units(account.cash_minor_units),
        positions,
    )
    .map_err(map_runtime_error)
}

fn reservation_policy(
    value: ReservationPolicyDto,
) -> Result<OrderReservationPolicyV1, HostRuntimeBootstrapErrorV1> {
    OrderReservationPolicyV1::new(
        value.policy_id,
        RateBps::from_minor_units(value.price_buffer_bps).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("priceBufferBps: {failure}"),
            )
        })?,
        RateBps::from_minor_units(value.impact_buffer_bps).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("impactBufferBps: {failure}"),
            )
        })?,
        RateBps::from_minor_units(value.fee_rate_bps).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("feeRateBps: {failure}"),
            )
        })?,
        Money::from_minor_units(value.minimum_fee_minor_units),
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("reservation policy: {failure}"),
        )
    })
}

fn impact_policy(
    value: ImpactPolicyDto,
) -> Result<FillImpactTransitionPolicyV1, HostRuntimeBootstrapErrorV1> {
    FillImpactTransitionPolicyV1::create(
        RatePpm::from_unit_interval(value.pressure_retention_ppm).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("pressureRetentionPpm: {failure}"),
            )
        })?,
        RateBps::from_minor_units(value.pressure_per_turnover_bps).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("pressurePerTurnoverBps: {failure}"),
            )
        })?,
        RateBps::from_minor_units(value.player_pressure_cap_bps).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("playerPressureCapBps: {failure}"),
            )
        })?,
        RateBps::from_minor_units(value.regime_pressure_target_bps).map_err(|failure| {
            error(
                HostRuntimeBootstrapErrorCodeV1::Market,
                format!("regimePressureTargetBps: {failure}"),
            )
        })?,
        value.math_algorithm_version,
    )
    .map_err(|failure| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("impact policy: {failure}"),
        )
    })
}

fn parse_volatility_state(value: &str) -> Result<VolatilityState, HostRuntimeBootstrapErrorV1> {
    match value {
        "LOW" => Ok(VolatilityState::Low),
        "NORMAL" => Ok(VolatilityState::Normal),
        "HIGH" => Ok(VolatilityState::High),
        "EXTREME" => Ok(VolatilityState::Extreme),
        _ => Err(error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("unknown volatilityState {value}"),
        )),
    }
}

fn parse_data_quality(value: &str) -> Result<DataQuality, HostRuntimeBootstrapErrorV1> {
    DataQuality::from_persisted_name(value).ok_or_else(|| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Market,
            format!("unknown dataQuality {value}"),
        )
    })
}

#[allow(clippy::too_many_arguments)]
fn compute_bootstrap_hash(
    runtime_state_hash: &str,
    primary_instrument_id: &str,
    impact_policy: &FillImpactTransitionPolicyV1,
    reservation_policy: &OrderReservationPolicyV1,
    configuration: &MarketRuntimeConfigurationV1,
    campaign_start_configuration: Option<&CampaignStartConfigurationV1>,
    composition_hash: &str,
    day_open_facts_hash: &str,
    markets: &[MarketSeedHashes],
) -> Result<String, HostRuntimeBootstrapErrorV1> {
    let mut writer = CanonicalWriter::new("SECTOR_BOURSE_HOST_RUNTIME_BOOTSTRAP_V1")
        .map_err(canonical_runtime_error)?;
    writer
        .unsigned_int("version", 1)
        .and_then(|()| writer.hash_reference("runtimeStateHash", runtime_state_hash))
        .and_then(|()| writer.text("primaryInstrumentId"))
        .and_then(|()| writer.text(primary_instrument_id))
        .and_then(|()| writer.hash_reference("impactPolicyHash", impact_policy.policy_hash()))
        .and_then(|()| {
            writer.hash_reference("reservationPolicyHash", reservation_policy.policy_hash())
        })
        .and_then(|()| {
            writer.hash_reference(
                "marketConfigurationHash",
                configuration.configuration_hash(),
            )
        })
        .and_then(|()| {
            if let Some(configuration) = campaign_start_configuration {
                writer.hash_reference("campaignStartConfigurationHash", configuration.state_hash())
            } else {
                Ok(())
            }
        })
        .and_then(|()| writer.hash_reference("compositionHash", composition_hash))
        .and_then(|()| writer.hash_reference("dayOpenFactsHash", day_open_facts_hash))
        .map_err(canonical_runtime_error)?;
    let count = u32::try_from(markets.len()).map_err(|_| {
        error(
            HostRuntimeBootstrapErrorCodeV1::Capacity,
            "market count exceeds u32",
        )
    })?;
    writer
        .unsigned_int("marketCount", count)
        .map_err(canonical_runtime_error)?;
    for market in markets {
        writer
            .hash_reference("instrumentSpecHash", &market.instrument_spec_hash)
            .and_then(|()| writer.hash_reference("marketBaseHash", &market.market_base_hash))
            .and_then(|()| {
                writer.hash_reference("participantOpenHash", &market.participant_open_hash)
            })
            .and_then(|()| {
                writer.hash_reference(
                    "participantLiquidityHash",
                    &market.participant_liquidity_hash,
                )
            })
            .and_then(|()| {
                writer.hash_reference(
                    "tickAllocationPolicyHash",
                    &market.tick_allocation_policy_hash,
                )
            })
            .and_then(|()| {
                writer.hash_reference(
                    "tickAllocationCurveHash",
                    &market.tick_allocation_curve_hash,
                )
            })
            .and_then(|()| writer.hash_reference("quoteHash", &market.quote_hash))
            .and_then(|()| {
                writer.hash_reference("staticMarketBaseHash", &market.static_market_base_hash)
            })
            .and_then(|()| {
                writer.hash_reference("dayOpenLaneFactHash", &market.day_open_lane_fact_hash)
            })
            .map_err(canonical_runtime_error)?;
    }
    Ok(writer.finish_hex())
}

fn map_runtime_error(failure: LiveRuntimeError) -> HostRuntimeBootstrapErrorV1 {
    error(
        HostRuntimeBootstrapErrorCodeV1::Runtime,
        format!("{:?}: {}", failure.code(), failure),
    )
}

fn canonical_runtime_error(failure: sxb_canonical::CanonicalError) -> HostRuntimeBootstrapErrorV1 {
    error(
        HostRuntimeBootstrapErrorCodeV1::Runtime,
        format!("canonical encoding: {failure}"),
    )
}

fn error(
    code: HostRuntimeBootstrapErrorCodeV1,
    diagnostic: impl Into<String>,
) -> HostRuntimeBootstrapErrorV1 {
    HostRuntimeBootstrapErrorV1::new(code, diagnostic)
}

// @sxb-wire-bindings-begin host_runtime_bootstrap.rs
#[path = "wire_generated/host_runtime_bootstrap.rs"]
mod _sxb_wire_generated_host_runtime_bootstrap;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_host_runtime_bootstrap::*;
// @sxb-wire-bindings-end host_runtime_bootstrap.rs

#[cfg(test)]
mod tests {
    use super::{
        decode_first_day_observation, decode_host_runtime_bootstrap_json, BootstrapRequestDto,
        FirstDayObservationDto, HostRuntimeBootstrapErrorCodeV1,
    };
    use crate::market_day_open_derivation::{
        derive_first_day_market_open_facts, derive_market_day_open_facts_for_clock,
        FirstDayFrozenLaneContextV1,
    };
    use serde_json::{json, Value};
    use std::collections::BTreeMap;
    use sxb_corporate::{
        decode_company_lifecycle_snapshot, encode_company_catalog_binary,
        encode_company_day_snapshot_binary, encode_company_lifecycle_snapshot_binary,
        encode_dividend_runtime_snapshot_binary, encode_industry_disruption_ledger_binary,
        CompanyCatalogV1, CompanyDaySnapshotV1, CompanyLifecycleSnapshotV1,
        IndustryDisruptionLedgerSnapshotV1,
    };
    use sxb_funds::encode_fund_runtime_snapshot_binary;
    use sxb_market::{
        advance_all_snapshots_to_next_tick_v1, build_market_day_open_lane_v1,
        calculate_market_day_open_quote_v1, InstrumentAvailability, InstrumentStatus,
        MarketDayOpenLaneContextV1,
    };
    use sxb_market::{derive_market_tick_allocation_v1, MarketTickAllocationInputV1};
    use sxb_products::{encode_commodity_quotes_binary, encode_product_catalog_binary};
    use sxb_settlement::{
        decode_termination_event_snapshot, decode_termination_store_snapshot,
        encode_termination_event_snapshot_binary, encode_termination_store_snapshot_binary,
        TerminationEventSnapshotV1, TerminationStoreSnapshotV1,
    };
    use sxb_types::{Price, RatePpm};

    fn observed_lane(instrument_id: &str, reference_price_raw: i64) -> Value {
        json!({
            "kind": "OBSERVED",
            "instrumentId": instrument_id,
            "externalReferencePriceRaw": reference_price_raw,
            "sharesOutstandingUnits": 1_000_000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10_000,
                "totalSpreadRatePpm": 10_000,
                "maximumDailyVolumeUnits": 1_000_000_000_i64
            },
            "tickAllocationPolicyVersion": 1,
            "tickShareFactorPpm": 1_000_000,
            "companyEvidenceHash": "a".repeat(64),
            "valuationEvidenceHash": "b".repeat(64),
            "participant": {
                "expectedWarRiskBpsMinorUnits": 0,
                "previousLiquiditySnapshotHash": "0".repeat(64),
                "open": {
                    "inputId": format!("participant-open-{instrument_id}"),
                    "configHash": "c".repeat(64),
                    "participantPolicyVersion": 1,
                    "instrumentStateVersion": 1,
                    "participantStateHash": "d".repeat(64),
                    "previousDaySummaryHash": null,
                    "retailActivityDeltaPpm": 0,
                    "institutionActivityDeltaPpm": 0,
                    "factionActivityDeltaPpm": 0,
                    "retailParticipationPpm": 250_000,
                    "institutionParticipationPpm": 250_000,
                    "factionParticipationPpm": 250_000,
                    "externalFlowPressureBpsMinorUnits": 0,
                    "attentionPpm": 0,
                    "liquidityStressPpm": 0,
                    "borrowSupplyHintUnits": 0,
                    "dataQuality": "VALID"
                },
                "liquidity": {
                    "inputId": format!("participant-liquidity-{instrument_id}"),
                    "retailFlowPpm": 0,
                    "institutionFlowPpm": 0,
                    "factionFlowPpm": 0,
                    "retailParticipationPpm": 250_000,
                    "institutionParticipationPpm": 250_000,
                    "factionParticipationPpm": 250_000,
                    "flowPressureBpsMinorUnits": 0
                }
            }
        })
    }

    fn frozen_lane(instrument_id: &str) -> Value {
        json!({
            "kind": "FROZEN",
            "instrumentId": instrument_id,
            "sharesOutstandingUnits": 1_000_000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10_000,
                "totalSpreadRatePpm": 10_000,
                "maximumDailyVolumeUnits": 1_000_000_000_i64
            },
            "tickAllocationPolicyVersion": 1,
            "tickShareFactorPpm": 1_000_000
        })
    }

    fn market_metadata(
        instrument_id: &str,
        code: &str,
        display_name_key: &str,
        frozen_fallback_reference_price_raw: Option<i64>,
    ) -> Value {
        json!({
            "instrumentId": instrument_id,
            "instrumentKind": "STOCK",
            "code": code,
            "lotSizeUnits": 1,
            "tickSizeRaw": 1,
            "marginPolicyId": "margin-default-v1",
            "liquidityPolicyId": "liquidity-default-v1",
            "displayNameKey": display_name_key,
            "status": "ACTIVE",
            "terminationPolicyId": null,
            "frozenFallbackReferencePriceRaw": frozen_fallback_reference_price_raw,
            "volatilityState": "NORMAL",
            "eventTags": [],
            "instrumentAvailability": "TRADABLE"
        })
    }

    fn minimal_request() -> Value {
        json!({
            "schemaVersion": 1,
            "runtimeId": "runtime-host-bootstrap",
            "generation": "0000000001",
            "dayId": 1,
            "tick": 0,
            "ticksPerDay": 1,
            "maxActiveOrders": 64,
            "primaryInstrumentId": "equity:aaa",
            "reservationPolicy": {
                "policyId": "runtime-reservation-v1",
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
                "multiInstrumentEnabled": true,
                "maximumInstrumentCount": 4,
                "synchronizedClockRequired": true,
                "dynamicInstrumentRegistrationEnabled": false
            },
            "markets": [
                market_metadata(
                    "equity:aaa",
                    "AAA",
                    "sxb.company.equity.aaa",
                    None
                )
            ],
            "firstDayObservation": {
                "dayId": 1,
                "lanes": [observed_lane("equity:aaa", 10_000)]
            },
            "accounts": [{
                "accountId": "acct-player",
                "cashMinorUnits": 100000000,
                "positions": []
            }]
        })
    }

    fn side_domain_request(with_termination: bool) -> Value {
        let mut value = minimal_request();
        let mut sides = json!({
            "companyCatalogSnapshot": encode_company_catalog_binary(&CompanyCatalogV1::empty()).expect("catalog"),
            "companyLifecycleSnapshot": encode_company_lifecycle_snapshot_binary(
                &CompanyLifecycleSnapshotV1::empty().expect("lifecycle")
            ).expect("lifecycle encoding")
        });
        if with_termination {
            sides["terminationEventsSnapshot"] = json!(encode_termination_event_snapshot_binary(
                &TerminationEventSnapshotV1::empty().expect("events"),
            )
            .expect("events encoding"));
            sides["terminationStoreSnapshot"] = json!(encode_termination_store_snapshot_binary(
                &TerminationStoreSnapshotV1::empty().expect("store"),
            )
            .expect("store encoding"));
        }
        value["sideDomains"] = sides;
        value
    }

    fn company_day_initialization(day: u64, facilities: Vec<Value>) -> Value {
        json!({
            "catalogSnapshot": encode_company_catalog_binary(&CompanyCatalogV1::empty()).expect("catalog"),
            "batch": {
                "scanId": format!("scan-{day}"),
                "idempotencyKey": format!("batch-{day}"),
                "captureSequence": 0,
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
                    "replacementEvidence": false
                }],
                "deletionEvidenceMarketIds": []
            },
            "policy": {
                "schemaVersion": 1,
                "canonicalEncodingVersion": 1,
                "policyVersion": "bootstrap-company-day-v1",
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
            },
            "gameDay": day,
            "shutdownEvidence": facilities
        })
    }

    fn default_shutdown_facilities() -> Vec<Value> {
        vec![json!({
            "facilityId": "market-a:industry-a",
            "monthlyIncomeMinorUnits": 30000,
            "remainingDisruptedDaysMilli": 60000,
            "permanentDamageMinorUnits": null,
            "restartCostMinorUnits": null,
            "functional": false,
            "disrupted": true
        })]
    }

    fn product_catalog_initialization(day: u64) -> Value {
        json!({
            "policy": {
                "policyId": "commodity-listing-v1",
                "minimumHistoryGameDays": 1,
                "minimumActiveTradeDays": 1,
                "minimumProductionMarkets": 1,
                "minimumDemandMarkets": 1,
                "minimumEconomicScale": 1
            },
            "venue": {
                "venueId": "sector-bourse",
                "jurisdictionId": "core",
                "prohibitedCommodities": []
            },
            "observations": [{
                "key": {"sourceModId": "vanilla", "commodityId": "ore"},
                "asOfGameDay": day,
                "productionMarketCount": 1,
                "demandMarketCount": 1,
                "economicScale": 100,
                "hasEconomicSample": true,
                "positiveReferencePrice": true,
                "stableIdentity": true,
                "nonEconomic": false,
                "meta": false,
                "personnel": false,
                "storyOnlyMarket": false
            }, {
                "key": {"sourceModId": "vanilla", "commodityId": "food"},
                "asOfGameDay": day,
                "productionMarketCount": 1,
                "demandMarketCount": 1,
                "economicScale": 50,
                "hasEconomicSample": true,
                "positiveReferencePrice": false,
                "stableIdentity": true,
                "nonEconomic": false,
                "meta": false,
                "personnel": false,
                "storyOnlyMarket": false
            }],
            "sourceMissingCommodityKeys": [],
            "sourceMissingAsOfGameDay": null,
            "indices": [{
                "indexId": "sxb-composite",
                "displayNameKey": "index.composite",
                "kind": "COMPOSITE",
                "components": [{
                    "instrumentId": "equity:aaa",
                    "weightPpm": 1000000
                }]
            }]
        })
    }

    fn product_quotes_initialization(day: u64, tick: u64) -> Value {
        json!({
            "observations": [{
                "marketId": "market-a",
                "key": {"sourceModId": "vanilla", "commodityId": "ore"},
                "gameDay": day,
                "tick": tick,
                "supplyPriceRaw": 12000,
                "demandPriceRaw": 10000,
                "supplyUnits": 5,
                "demandUnits": 7
            }]
        })
    }

    fn fund_runtime_initialization() -> Value {
        json!({
            "runtimeId": "runtime-fund-bootstrap",
            "indexId": "sxb-composite",
            "moneyMarketPolicyId": "money-market-v1"
        })
    }

    fn dividend_runtime_initialization() -> Value {
        json!({
            "runtimeId": "runtime-dividend-bootstrap"
        })
    }

    fn initial_side_domains_request(include_termination: bool) -> Value {
        let mut value = minimal_request();
        let mut sides = json!({
            "companyDayInitialization": company_day_initialization(1, default_shutdown_facilities()),
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": product_quotes_initialization(1, 0),
            "fundRuntimeInitialization": fund_runtime_initialization(),
            "dividendRuntimeInitialization": dividend_runtime_initialization()
        });
        if include_termination {
            sides["terminationEventsSnapshot"] = json!(encode_termination_event_snapshot_binary(
                &TerminationEventSnapshotV1::empty().expect("events"),
            )
            .expect("events encoding"));
            sides["terminationStoreSnapshot"] = json!(encode_termination_store_snapshot_binary(
                &TerminationStoreSnapshotV1::empty().expect("store"),
            )
            .expect("store encoding"));
        }
        value["sideDomains"] = sides;
        value
    }

    #[test]
    fn bootstrap_constructs_complete_runtime_and_derived_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let result = decode_host_runtime_bootstrap_json(&minimal_request().to_string())?;
        assert_eq!(result.primary_instrument_id, "equity:aaa");
        assert_eq!(result.market_count, 1);
        assert_eq!(result.account_count, 1);
        assert_eq!(result.bootstrap_hash.len(), 64);
        assert_eq!(result.configuration_hash.len(), 64);
        assert_eq!(result.composition_hash.len(), 64);
        let snapshot = result.runtime.capture_snapshot()?;
        let price_path = result
            .market_state
            .price_path()
            .ok_or("bootstrap price path missing")?;
        let path_instrument = price_path
            .instrument("equity:aaa")
            .ok_or("bootstrap price path instrument missing")?;
        assert_eq!(
            path_instrument.plan().parameters().price_steps_per_day(),
            12
        );
        assert_eq!(path_instrument.state().step_index(), 0);
        let quote = result
            .market_state
            .view()
            .quote("equity:aaa")
            .ok_or("quote missing")?
            .clone();
        assert_eq!(quote.recompute_hash()?, quote.snapshot_hash());
        assert_eq!(snapshot.account_ids().len(), 1);
        Ok(())
    }

    #[test]
    fn bootstrap_derives_raw_observed_market_and_initial_executable_price(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["firstDayObservation"]["lanes"][0]["externalReferencePriceRaw"] = json!(10_001);
        request["firstDayObservation"]["lanes"][0]["participant"]["open"]["liquidityStressPpm"] =
            json!(500_000);
        request["firstDayObservation"]["lanes"][0]["participant"]["liquidity"]
            ["flowPressureBpsMinorUnits"] = json!(5_000);
        request["firstDayObservation"]["lanes"][0]["participant"]["expectedWarRiskBpsMinorUnits"] =
            json!(1_000);

        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        let lane = result
            .market_state
            .clock()
            .lanes()
            .current_market_state("equity:aaa")
            .ok_or("derived lane missing")?;
        let snapshot = lane.snapshot();
        assert_ne!(snapshot.clean_mark(), Price::from_raw(10_001)?);
        assert_eq!(snapshot.effective_spread_bps().minor_units(), 150);
        assert_eq!(lane.executable_price(), snapshot.ask());
        let expected_quote = calculate_market_day_open_quote_v1(snapshot.clean_mark().raw(), 150)
            .map_err(|failure| failure.diagnostic_code().to_owned())?;
        assert_eq!(snapshot.bid(), expected_quote.bid());
        assert_eq!(snapshot.ask(), expected_quote.ask());
        assert_eq!(
            lane.day_state()
                .tick_budget()
                .iter()
                .map(|value| value.units())
                .sum::<i64>(),
            lane.day_state().daily_player_budget().units()
        );
        assert_eq!(snapshot.recompute_hash()?, snapshot.snapshot_hash());
        assert_eq!(
            lane.day_state().recompute_hash()?,
            lane.day_state().liquidity_day_state_hash()
        );
        assert_eq!(
            lane.impact_state().recompute_hash()?,
            lane.impact_state().impact_state_hash()
        );
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_unsorted_market_metadata_and_lanes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["markets"]
            .as_array_mut()
            .ok_or("markets must be an array")?
            .push(market_metadata(
                "equity:zzz",
                "ZZZ",
                "sxb.company.equity.zzz",
                None,
            ));
        request["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .push(observed_lane("equity:zzz", 20_000));
        decode_host_runtime_bootstrap_json(&request.to_string())?;
        request["markets"]
            .as_array_mut()
            .ok_or("markets must be an array")?
            .reverse();
        request["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .reverse();
        let failure = decode_host_runtime_bootstrap_json(&request.to_string())
            .err()
            .ok_or("unsorted market metadata unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);

        request["markets"]
            .as_array_mut()
            .ok_or("markets must be an array")?
            .reverse();
        request["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .reverse();
        request["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .reverse();
        let failure = decode_host_runtime_bootstrap_json(&request.to_string())
            .err()
            .ok_or("unsorted first-day lanes unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);
        Ok(())
    }

    #[test]
    fn bootstrap_derives_multi_lane_observed_and_frozen_states(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["markets"]
            .as_array_mut()
            .ok_or("markets must be an array")?
            .push(market_metadata(
                "equity:zzz",
                "ZZZ",
                "sxb.company.equity.zzz",
                Some(20_000),
            ));
        request["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .push(frozen_lane("equity:zzz"));

        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        assert_eq!(result.market_count, 2);
        let lanes = result.market_state.clock().lanes();
        let observed = lanes
            .current_market_state("equity:aaa")
            .ok_or("observed lane missing")?;
        assert_eq!(observed.instrument_status(), InstrumentStatus::Active);
        assert_eq!(observed.availability(), InstrumentAvailability::Tradable);
        assert_eq!(observed.snapshot().clean_mark(), Price::from_raw(10_000)?);
        assert_eq!(observed.executable_price(), observed.snapshot().ask());

        let frozen = lanes
            .current_market_state("equity:zzz")
            .ok_or("frozen lane missing")?;
        assert_eq!(frozen.instrument_status(), InstrumentStatus::Suspended);
        assert_eq!(frozen.availability(), InstrumentAvailability::Halted);
        assert_eq!(frozen.snapshot().clean_mark(), Price::from_raw(20_000)?);
        assert!(frozen.snapshot().bid() < frozen.snapshot().clean_mark());
        assert!(frozen.snapshot().clean_mark() < frozen.snapshot().ask());
        assert_eq!(
            frozen
                .day_state()
                .tick_budget()
                .iter()
                .map(|value| value.units())
                .sum::<i64>(),
            frozen.day_state().daily_player_budget().units()
        );
        Ok(())
    }

    #[test]
    fn bootstrap_requires_frozen_fallback_only_for_frozen_lanes_and_no_prior_participant_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut observed_fallback = minimal_request();
        observed_fallback["markets"][0]["frozenFallbackReferencePriceRaw"] = json!(10_000);
        let failure = decode_host_runtime_bootstrap_json(&observed_fallback.to_string())
            .err()
            .ok_or("observed fallback unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);
        assert!(failure.diagnostic().contains("only valid for FROZEN"));

        let mut frozen_without_fallback = minimal_request();
        frozen_without_fallback["firstDayObservation"]["lanes"] =
            json!([frozen_lane("equity:aaa")]);
        let failure = decode_host_runtime_bootstrap_json(&frozen_without_fallback.to_string())
            .err()
            .ok_or("frozen lane without fallback unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);
        assert!(failure.diagnostic().contains("requires frozenFallback"));

        let mut prior_snapshot = minimal_request();
        prior_snapshot["firstDayObservation"]["lanes"][0]["participant"]
            ["previousLiquiditySnapshotHash"] = json!("1".repeat(64));
        let failure = decode_host_runtime_bootstrap_json(&prior_snapshot.to_string())
            .err()
            .ok_or("non-genesis first-day previous liquidity hash unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);
        assert!(failure.diagnostic().contains("genesis"));

        let mut prior_summary = minimal_request();
        prior_summary["firstDayObservation"]["lanes"][0]["participant"]["open"]
            ["previousDaySummaryHash"] = json!("2".repeat(64));
        let failure = decode_host_runtime_bootstrap_json(&prior_summary.to_string())
            .err()
            .ok_or("first-day previous day summary unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);
        assert!(failure.diagnostic().contains("previousDaySummaryHash"));
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_missing_extra_duplicate_and_mismatched_raw_fields(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let expect_invalid =
            |request: &Value, label: &str| -> Result<(), Box<dyn std::error::Error>> {
                let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                    .err()
                    .ok_or_else(|| format!("{label} unexpectedly accepted"))?;
                assert_eq!(
                    failure.code(),
                    HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                    "{label}: {}",
                    failure.diagnostic()
                );
                Ok(())
            };
        let expect_market =
            |request: &Value, label: &str| -> Result<(), Box<dyn std::error::Error>> {
                let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                    .err()
                    .ok_or_else(|| format!("{label} unexpectedly accepted"))?;
                assert_eq!(
                    failure.code(),
                    HostRuntimeBootstrapErrorCodeV1::Market,
                    "{label}: {}",
                    failure.diagnostic()
                );
                Ok(())
            };

        let mut missing_static_fallback = minimal_request();
        missing_static_fallback["markets"][0]
            .as_object_mut()
            .ok_or("market object missing")?
            .remove("frozenFallbackReferencePriceRaw");
        expect_invalid(&missing_static_fallback, "missing static fallback key")?;

        let mut missing_termination = minimal_request();
        missing_termination["markets"][0]
            .as_object_mut()
            .ok_or("market object missing")?
            .remove("terminationPolicyId");
        expect_invalid(&missing_termination, "missing static termination key")?;

        let mut missing_share = minimal_request();
        missing_share["firstDayObservation"]["lanes"][0]
            .as_object_mut()
            .ok_or("lane object missing")?
            .remove("sharesOutstandingUnits");
        expect_invalid(&missing_share, "missing lane shares")?;

        let mut missing_summary = minimal_request();
        missing_summary["firstDayObservation"]["lanes"][0]["participant"]["open"]
            .as_object_mut()
            .ok_or("participant open object missing")?
            .remove("previousDaySummaryHash");
        expect_invalid(&missing_summary, "missing nullable summary key")?;

        let mut extra_lane = minimal_request();
        extra_lane["firstDayObservation"]["lanes"][0]["bidRaw"] = json!(9_999);
        expect_invalid(&extra_lane, "extra lane field")?;

        let mut extra_open = minimal_request();
        extra_open["firstDayObservation"]["lanes"][0]["participant"]["open"]
            ["participantOpenInputHash"] = json!("e".repeat(64));
        expect_invalid(&extra_open, "extra participant open field")?;

        let duplicate_field =
            minimal_request()
                .to_string()
                .replacen("\"dayId\":1", "\"dayId\":1,\"dayId\":1", 1);
        let failure = decode_host_runtime_bootstrap_json(&duplicate_field)
            .err()
            .ok_or("duplicate JSON field unexpectedly accepted")?;
        assert_eq!(
            failure.code(),
            HostRuntimeBootstrapErrorCodeV1::InvalidRequest
        );

        let mut mismatched_lane = minimal_request();
        mismatched_lane["firstDayObservation"]["lanes"][0]["instrumentId"] = json!("equity:zzz");
        expect_market(&mismatched_lane, "mismatched static and raw lane")?;

        let mut mismatched_day = minimal_request();
        mismatched_day["firstDayObservation"]["dayId"] = json!(2);
        expect_market(&mismatched_day, "mismatched first-day observation day")?;

        let mut duplicate_market = minimal_request();
        let duplicate_metadata = duplicate_market["markets"][0].clone();
        duplicate_market["markets"]
            .as_array_mut()
            .ok_or("markets must be an array")?
            .push(duplicate_metadata);
        let duplicate_lane = minimal_request()["firstDayObservation"]["lanes"][0].clone();
        duplicate_market["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .push(duplicate_lane);
        expect_market(&duplicate_market, "duplicate static and raw lane")?;
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_old_derived_fields_in_static_and_raw_shapes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut strict_request = minimal_request();
        strict_request["markets"][0]["referencePriceRaw"] = json!(10_000);
        assert!(serde_json::from_value::<BootstrapRequestDto>(strict_request).is_err());
        for field in [
            "referencePriceRaw",
            "sharesOutstandingUnits",
            "liquidityPolicy",
            "playerParticipationPpm",
            "tickAllocation",
            "previousMarketBaseSnapshotHash",
            "bidRaw",
            "cleanMarkRaw",
        ] {
            let mut request = minimal_request();
            request["markets"][0][field] = json!(true);
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or_else(|| format!("static field {field} unexpectedly accepted"))?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "{field}: {}",
                failure.diagnostic()
            );
        }
        for field in [
            "referencePriceRaw",
            "tickAllocation",
            "participantOpen",
            "bidRaw",
            "askRaw",
            "cleanMarkRaw",
            "liquidityPolicyHash",
            "tickAllocationPolicyHash",
            "tickAllocationCurveHash",
            "participantOpenInputHash",
            "participantLiquidityInputHash",
            "tickBudgetUnits",
            "baseVolumeAtOpenUnits",
            "spreadBps",
            "effectiveSpreadBps",
            "impactState",
            "dayState",
        ] {
            let mut request = minimal_request();
            request["firstDayObservation"]["lanes"][0][field] = json!(true);
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or_else(|| format!("raw lane field {field} unexpectedly accepted"))?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "{field}: {}",
                failure.diagnostic()
            );
        }
        for field in ["seed", "participantOpenInputHash", "inputHash"] {
            let mut request = minimal_request();
            request["firstDayObservation"]["lanes"][0]["participant"]["open"][field] = json!(true);
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or_else(|| format!("participant open field {field} unexpectedly accepted"))?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "{field}: {}",
                failure.diagnostic()
            );
        }
        for field in ["seed", "taskSetHash", "participantLiquidityInputHash"] {
            let mut request = minimal_request();
            request["firstDayObservation"]["lanes"][0]["participant"]["liquidity"][field] =
                json!(true);
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or_else(|| {
                    format!("participant liquidity field {field} unexpectedly accepted")
                })?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "{field}: {}",
                failure.diagnostic()
            );
        }
        for field in [
            "participant",
            "externalReferencePriceRaw",
            "liquidityPolicyHash",
            "tickBudgetUnits",
        ] {
            let mut request = minimal_request();
            request["markets"][0]["frozenFallbackReferencePriceRaw"] = json!(10_000);
            request["firstDayObservation"]["lanes"] = json!([frozen_lane("equity:aaa")]);
            request["firstDayObservation"]["lanes"][0][field] = json!(true);
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or_else(|| format!("frozen lane field {field} unexpectedly accepted"))?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::InvalidRequest,
                "{field}: {}",
                failure.diagnostic()
            );
        }
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_invalid_rates_prices_and_ticks() -> Result<(), Box<dyn std::error::Error>>
    {
        let mutations: Vec<(&str, Value)> = vec![
            ("tickSizeRaw", json!(0)),
            ("lotSizeUnits", json!(0)),
            ("externalReferencePriceRaw", json!(0)),
            ("sharesOutstandingUnits", json!(0)),
            ("dailyLiquidityRatePpm", json!(0)),
            ("totalSpreadRatePpm", json!(1_000_001)),
            (
                "tickAllocationPolicyVersion",
                json!(9_223_372_036_854_775_808_u64),
            ),
            ("tickShareFactorPpm", json!(1_000_001)),
            ("expectedWarRiskBpsMinorUnits", json!(-1)),
            ("liquidityStressPpm", json!(1_000_001)),
        ];
        let set_field = |request: &mut Value, field: &str, value: Value| -> bool {
            if let Some(object) = request["markets"][0].as_object_mut() {
                if object.contains_key(field) {
                    object.insert(field.to_owned(), value);
                    return true;
                }
            }
            if let Some(object) = request["firstDayObservation"]["lanes"][0].as_object_mut() {
                if object.contains_key(field) {
                    object.insert(field.to_owned(), value);
                    return true;
                }
            }
            if let Some(object) =
                request["firstDayObservation"]["lanes"][0]["liquidityPolicy"].as_object_mut()
            {
                if object.contains_key(field) {
                    object.insert(field.to_owned(), value);
                    return true;
                }
            }
            if let Some(object) =
                request["firstDayObservation"]["lanes"][0]["participant"].as_object_mut()
            {
                if object.contains_key(field) {
                    object.insert(field.to_owned(), value);
                    return true;
                }
            }
            if let Some(object) =
                request["firstDayObservation"]["lanes"][0]["participant"]["open"].as_object_mut()
            {
                if object.contains_key(field) {
                    object.insert(field.to_owned(), value);
                    return true;
                }
            }
            false
        };
        for (field, value) in mutations {
            let mut request = minimal_request();
            let applied = set_field(&mut request, field, value);
            assert!(applied, "mutation target {field} is missing");
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or_else(|| format!("invalid {field} unexpectedly accepted"))?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::Market,
                "{field}: {}",
                failure.diagnostic()
            );
        }

        let mut zero_ticks = minimal_request();
        zero_ticks["ticksPerDay"] = json!(0);
        assert_eq!(
            decode_host_runtime_bootstrap_json(&zero_ticks.to_string())
                .err()
                .ok_or("ticksPerDay=0 unexpectedly accepted")?
                .code(),
            HostRuntimeBootstrapErrorCodeV1::Market
        );
        let mut invalid_tick = minimal_request();
        invalid_tick["tick"] = json!(1);
        assert_eq!(
            decode_host_runtime_bootstrap_json(&invalid_tick.to_string())
                .err()
                .ok_or("tick outside day unexpectedly accepted")?
                .code(),
            HostRuntimeBootstrapErrorCodeV1::Market
        );
        Ok(())
    }

    #[test]
    fn bootstrap_hash_binds_static_metadata_and_raw_observation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let baseline = decode_host_runtime_bootstrap_json(&minimal_request().to_string())?;
        let baseline_state_hash = baseline.market_state.state_hash().to_owned();

        let mut tagged = minimal_request();
        tagged["markets"][0]["eventTags"] = json!(["DIVIDEND"]);
        let tagged = decode_host_runtime_bootstrap_json(&tagged.to_string())?;
        assert_ne!(tagged.bootstrap_hash, baseline.bootstrap_hash);
        assert_eq!(tagged.market_state.state_hash(), baseline_state_hash);

        let mut volatile = minimal_request();
        volatile["markets"][0]["volatilityState"] = json!("HIGH");
        let volatile = decode_host_runtime_bootstrap_json(&volatile.to_string())?;
        assert_ne!(volatile.bootstrap_hash, baseline.bootstrap_hash);

        let mut raw_changed = minimal_request();
        raw_changed["firstDayObservation"]["lanes"][0]["valuationEvidenceHash"] =
            json!("e".repeat(64));
        let raw_changed = decode_host_runtime_bootstrap_json(&raw_changed.to_string())?;
        assert_ne!(raw_changed.bootstrap_hash, baseline.bootstrap_hash);
        assert_ne!(raw_changed.market_state.state_hash(), baseline_state_hash);
        Ok(())
    }

    #[test]
    fn bootstrap_binds_initial_tick_to_derived_day_open_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut tick_two_request = minimal_request();
        tick_two_request["ticksPerDay"] = json!(3);
        tick_two_request["tick"] = json!(2);
        let tick_two = decode_host_runtime_bootstrap_json(&tick_two_request.to_string())?;
        assert_eq!(tick_two.market_state.clock().local_tick(), 2);
        assert_eq!(tick_two.market_state.ledger_tick(), 2);
        let tick_two_lane = tick_two
            .market_state
            .clock()
            .lanes()
            .current_market_state("equity:aaa")
            .ok_or("tick-two lane missing")?
            .clone();
        assert_eq!(tick_two_lane.snapshot().tick(), 2);
        assert_eq!(tick_two_lane.day_state().tick_cursor(), 2);
        assert_eq!(tick_two_lane.snapshot().state_version(), 3);

        let mut tick_zero_request = tick_two_request;
        tick_zero_request["tick"] = json!(0);
        let tick_zero = decode_host_runtime_bootstrap_json(&tick_zero_request.to_string())?;
        let tick_zero_lane = tick_zero
            .market_state
            .clock()
            .lanes()
            .current_market_state("equity:aaa")
            .ok_or("tick-zero lane missing")?
            .clone();
        let mut advanced = BTreeMap::from([("equity:aaa".to_owned(), tick_zero_lane)]);
        for _ in 0..2 {
            advanced = advance_all_snapshots_to_next_tick_v1(&advanced)
                .map_err(|failure| failure.to_string())?
                .ok_or("derived day ended before tick two")?;
        }
        assert_eq!(
            advanced.get("equity:aaa").ok_or("advanced lane missing")?,
            &tick_two_lane
        );
        Ok(())
    }

    #[test]
    fn bootstrap_first_day_facts_and_state_match_abi117_for_same_raw_observation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut day1_request = minimal_request();
        day1_request["markets"]
            .as_array_mut()
            .ok_or("markets must be an array")?
            .push(market_metadata(
                "equity:zzz",
                "ZZZ",
                "sxb.company.equity.zzz",
                Some(20_000),
            ));
        day1_request["firstDayObservation"]["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .push(frozen_lane("equity:zzz"));
        let day1 = decode_host_runtime_bootstrap_json(&day1_request.to_string())?;

        let mut day2_request = day1_request.clone();
        day2_request["dayId"] = json!(2);
        day2_request["firstDayObservation"]["dayId"] = json!(2);
        day2_request["firstDayObservation"]["lanes"][0]["externalReferencePriceRaw"] = json!(day1
            .market_state
            .clock()
            .lanes()
            .current_market_state("equity:aaa")
            .ok_or("day1 observed lane missing")?
            .snapshot()
            .clean_mark()
            .raw());
        day2_request["markets"][1]["frozenFallbackReferencePriceRaw"] = json!(day1
            .market_state
            .clock()
            .lanes()
            .current_market_state("equity:zzz")
            .ok_or("day1 frozen lane missing")?
            .snapshot()
            .clean_mark()
            .raw());
        let first_day_dto: FirstDayObservationDto =
            serde_json::from_value(day2_request["firstDayObservation"].clone())?;
        let decoded = decode_first_day_observation(first_day_dto)?;
        let raw_observation = decoded.observation;
        let prior_facts = derive_market_day_open_facts_for_clock(
            day1.market_state.clock(),
            day1.market_state.price_history(),
            raw_observation.clone(),
            &std::collections::BTreeSet::new(),
        )?;
        let frozen_contexts = BTreeMap::from([(
            "equity:zzz".to_owned(),
            FirstDayFrozenLaneContextV1 {
                reference_price: Price::from_raw(20_000)?,
                instrument_status: InstrumentStatus::Active,
            },
        )]);
        let first_day_facts = derive_first_day_market_open_facts(
            "0000000001",
            2,
            1,
            raw_observation,
            &frozen_contexts,
        )?;
        assert_eq!(first_day_facts, prior_facts);

        let impact_policy = day1.market_state.impact_policy();
        let observed_before = day1
            .market_state
            .clock()
            .lanes()
            .current_market_state("equity:aaa")
            .ok_or("day1 observed lane missing")?;
        assert!(build_market_day_open_lane_v1(
            &first_day_facts,
            "equity:aaa",
            MarketDayOpenLaneContextV1::NoPriorCommittedLane {
                generation_id: "0000000002",
                lot_size_units: observed_before.snapshot().lot_size_units(),
                temporary_impact_cap_bps: impact_policy.player_pressure_cap_bps(),
                permanent_impact_cap_bps: impact_policy.player_pressure_cap_bps(),
                inventory_pressure_cap_bps: impact_policy.player_pressure_cap_bps(),
                math_algorithm_version: impact_policy.math_algorithm_version(),
            },
        )
        .is_err());
        for (instrument_id, before) in day1.market_state.clock().lanes().markets() {
            let prior_lane = prior_facts
                .lanes()
                .get(instrument_id)
                .ok_or("prior day-open lane fact missing")?;
            let first_lane = first_day_facts
                .lanes()
                .get(instrument_id)
                .ok_or("first-day lane fact missing")?;
            assert_eq!(first_lane, prior_lane);
            let prior_state = build_market_day_open_lane_v1(
                &prior_facts,
                instrument_id,
                MarketDayOpenLaneContextV1::PriorCommitted(before),
            )
            .map_err(|failure| failure.to_string())?;
            let first_state = build_market_day_open_lane_v1(
                &first_day_facts,
                instrument_id,
                MarketDayOpenLaneContextV1::NoPriorCommittedLane {
                    generation_id: "0000000001",
                    lot_size_units: before.snapshot().lot_size_units(),
                    temporary_impact_cap_bps: impact_policy.player_pressure_cap_bps(),
                    permanent_impact_cap_bps: impact_policy.player_pressure_cap_bps(),
                    inventory_pressure_cap_bps: impact_policy.player_pressure_cap_bps(),
                    math_algorithm_version: impact_policy.math_algorithm_version(),
                },
            )
            .map_err(|failure| failure.to_string())?;
            assert_eq!(first_state, prior_state);
        }
        Ok(())
    }

    #[test]
    fn tick_allocation_matches_frozen_contract_hashes() -> Result<(), Box<dyn std::error::Error>> {
        let allocation = derive_market_tick_allocation_v1(MarketTickAllocationInputV1 {
            instrument_id: "stock-001".to_owned(),
            day_id: 0,
            generation_id: "0000000001".to_owned(),
            ticks_per_day: 12,
            policy_version: 1,
            seed: 42,
            daily_player_budget_units: 100_000,
            tick_share_factor: RatePpm::from_unit_interval(250_000)?,
        })?;
        assert_eq!(
            allocation.policy_hash(),
            "2e55974e53fd21d717216b0bb0910b1e88fe5d34f5299ebb497aceede004e0ed"
        );
        assert_eq!(
            allocation.curve_hash(),
            "3f25a1bf84daafdc2e630f0c0dd341db00931eb24e13e04ddb48954a32bf4352"
        );
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_unknown_fields_and_tampered_inputs(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut unknown = minimal_request();
        unknown["unexpected"] = json!(true);
        let failure = decode_host_runtime_bootstrap_json(&unknown.to_string())
            .err()
            .ok_or("unknown field unexpectedly accepted")?;
        assert_eq!(
            failure.code(),
            HostRuntimeBootstrapErrorCodeV1::InvalidRequest
        );

        let mut bad_tick = minimal_request();
        bad_tick["tick"] = json!(1);
        let failure = decode_host_runtime_bootstrap_json(&bad_tick.to_string())
            .err()
            .ok_or("tick outside day unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::Market);
        Ok(())
    }

    #[test]
    fn bootstrap_accepts_paired_empty_side_domains() -> Result<(), Box<dyn std::error::Error>> {
        let result = decode_host_runtime_bootstrap_json(&side_domain_request(true).to_string())?;
        assert!(result.company_day.is_some());
        assert!(result.termination_events.is_some());
        assert!(result.termination_store.is_some());
        assert_eq!(
            result
                .termination_events
                .as_ref()
                .ok_or("events missing")?
                .events()
                .len(),
            0
        );
        Ok(())
    }

    #[test]
    fn bootstrap_accepts_company_day_and_rejects_legacy_lifecycle_mismatch(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        let catalog = encode_company_catalog_binary(&CompanyCatalogV1::empty())?;
        let empty_lifecycle = CompanyLifecycleSnapshotV1::empty()?;
        let day = CompanyDaySnapshotV1::from_legacy_lifecycle_snapshot(empty_lifecycle.clone())?;
        request["sideDomains"] = json!({
            "companyCatalogSnapshot": catalog,
            "companyDaySnapshot": encode_company_day_snapshot_binary(&day)?,
            "companyLifecycleSnapshot": encode_company_lifecycle_snapshot_binary(&empty_lifecycle)?
        });
        let decoded = decode_host_runtime_bootstrap_json(&request.to_string())?;
        assert!(decoded.company_day.is_some());

        const NONEMPTY_LIFECYCLE: &str =
            include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
        let nonempty_lifecycle =
            decode_company_lifecycle_snapshot(NONEMPTY_LIFECYCLE.trim_end_matches(['\r', '\n']))?;
        request["sideDomains"]["companyLifecycleSnapshot"] = json!(
            encode_company_lifecycle_snapshot_binary(&nonempty_lifecycle)?
        );
        let failure = decode_host_runtime_bootstrap_json(&request.to_string())
            .err()
            .ok_or("mismatched legacy lifecycle unexpectedly accepted")?;
        assert_eq!(
            failure.code(),
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure
        );
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_unpaired_and_unowned_side_domains(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut missing_pair = minimal_request();
        missing_pair["sideDomains"] = json!({
            "terminationEventsSnapshot": encode_termination_event_snapshot_binary(
                &TerminationEventSnapshotV1::empty()?
            )?
        });
        let failure = decode_host_runtime_bootstrap_json(&missing_pair.to_string())
            .err()
            .ok_or("unpaired termination unexpectedly accepted")?;
        assert_eq!(
            failure.code(),
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure
        );

        let mut disruption = minimal_request();
        let disruption_snapshot = IndustryDisruptionLedgerSnapshotV1::empty()?;
        disruption["sideDomains"] = json!({
            "industryDisruptionSnapshot": encode_industry_disruption_ledger_binary(&disruption_snapshot)?
        });
        let failure = decode_host_runtime_bootstrap_json(&disruption.to_string())
            .err()
            .ok_or("unowned disruption unexpectedly accepted")?;
        assert_eq!(failure.code(), HostRuntimeBootstrapErrorCodeV1::SideDomain);
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_nonempty_termination_outside_company_closure(
    ) -> Result<(), Box<dyn std::error::Error>> {
        const EVENTS: &str =
            include_str!("../../../fixtures/settlement/termination-event-snapshot-v1.json");
        const STORE: &str =
            include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
        let mut request = side_domain_request(false);
        let events = decode_termination_event_snapshot(EVENTS.trim_end_matches(['\r', '\n']))?;
        let store = decode_termination_store_snapshot(STORE.trim_end_matches(['\r', '\n']))?;
        request["sideDomains"]["terminationEventsSnapshot"] =
            json!(encode_termination_event_snapshot_binary(&events)?);
        request["sideDomains"]["terminationStoreSnapshot"] =
            json!(encode_termination_store_snapshot_binary(&store)?);
        let failure = decode_host_runtime_bootstrap_json(&request.to_string())
            .err()
            .ok_or("nonempty termination outside company closure unexpectedly accepted")?;
        assert_eq!(
            failure.code(),
            HostRuntimeBootstrapErrorCodeV1::SideDomainClosure
        );
        assert!(failure
            .diagnostic()
            .contains("termination side-domain closure"));
        Ok(())
    }

    #[test]
    fn bootstrap_market_accounts_only_leaves_optional_domains_unbound(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let result = decode_host_runtime_bootstrap_json(&minimal_request().to_string())?;
        assert!(result.company_day.is_none());
        assert!(result.product_catalog.is_none());
        assert!(result.product_quotes.is_none());
        assert!(result.fund_runtime.is_none());
        assert!(result.dividend_runtime.is_none());
        assert!(result.termination_events.is_none());
        assert!(result.termination_store.is_none());
        Ok(())
    }

    #[test]
    fn bootstrap_initial_company_day_builds_lifecycle_and_shutdown_baseline(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["sideDomains"] = json!({
            "companyDayInitialization": company_day_initialization(1, default_shutdown_facilities())
        });
        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        let domain = result.company_day.ok_or("company day missing")?;
        let snapshot = domain.capture_snapshot()?;
        assert_eq!(snapshot.last_lifecycle_game_day(), Some(1));
        assert_eq!(snapshot.shutdown_baseline().last_game_day(), 1);
        assert_eq!(snapshot.shutdown_baseline().facilities().len(), 1);
        assert_eq!(snapshot.lifecycle().states().len(), 1);
        let encoded = encode_company_day_snapshot_binary(&snapshot)?;
        assert_eq!(
            sxb_corporate::decode_company_day_snapshot_binary(&encoded)?,
            snapshot
        );
        Ok(())
    }

    #[test]
    fn bootstrap_initial_product_catalog_and_quotes_close_and_round_trip(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": product_quotes_initialization(1, 0)
        });
        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        let catalog = result.product_catalog.ok_or("product catalog missing")?;
        let quotes = result.product_quotes.ok_or("product quotes missing")?;
        let ore = sxb_products::CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        assert!(catalog.catalog().registry().record(&ore).is_some());
        assert!(catalog.catalog().indices().contains_key("sxb-composite"));
        assert_eq!(quotes.registry().series().len(), 1);
        let encoded_catalog = encode_product_catalog_binary(catalog.catalog())?;
        assert_eq!(
            sxb_products::decode_product_catalog_binary(&encoded_catalog)?,
            catalog
        );
        let encoded_quotes = encode_commodity_quotes_binary(&quotes)?;
        assert_eq!(
            sxb_products::decode_commodity_quotes_binary(&encoded_quotes)?,
            quotes
        );
        Ok(())
    }

    #[test]
    fn bootstrap_initial_fund_and_dividend_derive_clocks_from_market(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": product_quotes_initialization(1, 0),
            "fundRuntimeInitialization": fund_runtime_initialization(),
            "dividendRuntimeInitialization": dividend_runtime_initialization()
        });
        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        let fund = result.fund_runtime.ok_or("fund runtime missing")?;
        let dividend = result.dividend_runtime.ok_or("dividend runtime missing")?;
        assert_eq!(fund.service_tick(), Some(2));
        assert_eq!(fund.service_day(), Some(1));
        assert_eq!(dividend.service_day(), Some(1));
        let fund_snapshot = encode_fund_runtime_snapshot_binary(&fund)?;
        assert_eq!(
            sxb_funds::decode_fund_runtime_snapshot_binary(&fund_snapshot)?,
            fund
        );
        let dividend_snapshot = encode_dividend_runtime_snapshot_binary(&dividend)?;
        assert_eq!(
            sxb_corporate::decode_dividend_runtime_snapshot_binary(&dividend_snapshot)?,
            dividend
        );
        Ok(())
    }

    #[test]
    fn bootstrap_initial_dividend_runtime_does_not_require_optional_product_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut request = minimal_request();
        request["sideDomains"] = json!({
            "dividendRuntimeInitialization": dividend_runtime_initialization()
        });
        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        assert!(result.product_catalog.is_none());
        assert!(result.product_quotes.is_none());
        assert!(result.fund_runtime.is_none());
        let dividend = result.dividend_runtime.ok_or("dividend runtime missing")?;
        assert_eq!(dividend.service_day(), Some(1));
        let encoded = encode_dividend_runtime_snapshot_binary(&dividend)?;
        assert_eq!(
            sxb_corporate::decode_dividend_runtime_snapshot_binary(&encoded)?,
            dividend
        );
        Ok(())
    }

    #[test]
    fn bootstrap_initial_all_side_domains_commits_one_complete_result(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let request = initial_side_domains_request(true);
        let result = decode_host_runtime_bootstrap_json(&request.to_string())?;
        assert!(result.company_day.is_some());
        assert!(result.product_catalog.is_some());
        assert!(result.product_quotes.is_some());
        assert!(result.fund_runtime.is_some());
        assert!(result.dividend_runtime.is_some());
        assert!(result.termination_events.is_some());
        assert!(result.termination_store.is_some());
        let company = result.company_day.as_ref().ok_or("company day missing")?;
        let snapshot = company.capture_snapshot()?;
        assert_eq!(snapshot.shutdown_baseline().facilities().len(), 1);
        assert_eq!(
            result
                .fund_runtime
                .as_ref()
                .and_then(sxb_funds::FundRuntimeOwnerV1::service_tick),
            Some(2)
        );
        assert_eq!(
            result
                .dividend_runtime
                .as_ref()
                .and_then(sxb_corporate::DividendRuntimeOwnerV1::service_day),
            Some(1)
        );
        Ok(())
    }

    #[test]
    fn bootstrap_initial_domains_canonical_encoding_is_stable(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let second_facility = json!({
            "facilityId": "market-b:industry-b",
            "monthlyIncomeMinorUnits": 10000,
            "remainingDisruptedDaysMilli": 30000,
            "permanentDamageMinorUnits": null,
            "restartCostMinorUnits": null,
            "functional": true,
            "disrupted": false
        });
        let mut first_request = initial_side_domains_request(true);
        first_request["sideDomains"]["companyDayInitialization"]["shutdownEvidence"]
            .as_array_mut()
            .ok_or("first shutdown evidence missing")?
            .push(second_facility.clone());
        let mut second_request = first_request.clone();
        let facilities = second_request["sideDomains"]["companyDayInitialization"]
            ["shutdownEvidence"]
            .as_array_mut()
            .ok_or("shutdown evidence missing")?;
        facilities.reverse();
        let observations = second_request["sideDomains"]["productCatalogInitialization"]
            ["observations"]
            .as_array_mut()
            .ok_or("product observations missing")?;
        observations.reverse();

        let first = decode_host_runtime_bootstrap_json(&first_request.to_string())?;
        let second =
            decode_host_runtime_bootstrap_json(&serde_json::to_string_pretty(&second_request)?)?;
        let first_runtime_hash = first.runtime.capture_snapshot()?.state_hash().to_owned();
        let second_runtime_hash = second.runtime.capture_snapshot()?.state_hash().to_owned();
        assert_eq!(first_runtime_hash, second_runtime_hash);
        assert_eq!(
            first.market_state.state_hash(),
            second.market_state.state_hash()
        );
        assert_eq!(first.bootstrap_hash, second.bootstrap_hash);
        assert_eq!(first.composition_hash, second.composition_hash);

        let first_company = encode_company_day_snapshot_binary(
            &first
                .company_day
                .as_ref()
                .ok_or("first company day missing")?
                .capture_snapshot()?,
        )?;
        let second_company = encode_company_day_snapshot_binary(
            &second
                .company_day
                .as_ref()
                .ok_or("second company day missing")?
                .capture_snapshot()?,
        )?;
        assert_eq!(first_company, second_company);
        assert_eq!(
            encode_product_catalog_binary(
                first
                    .product_catalog
                    .as_ref()
                    .ok_or("first product catalog missing")?
                    .catalog()
            )?,
            encode_product_catalog_binary(
                second
                    .product_catalog
                    .as_ref()
                    .ok_or("second product catalog missing")?
                    .catalog()
            )?
        );
        assert_eq!(
            encode_commodity_quotes_binary(
                first
                    .product_quotes
                    .as_ref()
                    .ok_or("first product quotes missing")?
            )?,
            encode_commodity_quotes_binary(
                second
                    .product_quotes
                    .as_ref()
                    .ok_or("second product quotes missing")?
            )?
        );
        assert_eq!(
            encode_fund_runtime_snapshot_binary(
                first
                    .fund_runtime
                    .as_ref()
                    .ok_or("first fund runtime missing")?
            )?,
            encode_fund_runtime_snapshot_binary(
                second
                    .fund_runtime
                    .as_ref()
                    .ok_or("second fund runtime missing")?
            )?
        );
        assert_eq!(
            encode_dividend_runtime_snapshot_binary(
                first
                    .dividend_runtime
                    .as_ref()
                    .ok_or("first dividend runtime missing")?
            )?,
            encode_dividend_runtime_snapshot_binary(
                second
                    .dividend_runtime
                    .as_ref()
                    .ok_or("second dividend runtime missing")?
            )?
        );
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_unpaired_and_mixed_initial_domains(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let expect_closure = |request: Value| -> Result<(), Box<dyn std::error::Error>> {
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or("invalid bootstrap unexpectedly accepted")?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "{}",
                failure.diagnostic()
            );
            Ok(())
        };

        let mut missing_catalog = minimal_request();
        missing_catalog["sideDomains"] = json!({
            "productQuotesInitialization": product_quotes_initialization(1, 0)
        });
        expect_closure(missing_catalog)?;

        let mut missing_quotes = minimal_request();
        missing_quotes["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "fundRuntimeInitialization": fund_runtime_initialization()
        });
        expect_closure(missing_quotes)?;

        let initial =
            decode_host_runtime_bootstrap_json(&initial_side_domains_request(false).to_string())?;
        let company_snapshot_binary = encode_company_day_snapshot_binary(
            &initial
                .company_day
                .as_ref()
                .ok_or("company day missing")?
                .capture_snapshot()?,
        )?;
        let company_catalog_binary = encode_company_catalog_binary(
            initial
                .company_day
                .as_ref()
                .ok_or("company day missing")?
                .lifecycle()
                .catalog(),
        )?;
        let product_catalog_binary = encode_product_catalog_binary(
            initial
                .product_catalog
                .as_ref()
                .ok_or("product catalog missing")?
                .catalog(),
        )?;
        let product_quote_binary = encode_commodity_quotes_binary(
            initial
                .product_quotes
                .as_ref()
                .ok_or("product quotes missing")?,
        )?;
        let fund_runtime_binary = encode_fund_runtime_snapshot_binary(
            initial
                .fund_runtime
                .as_ref()
                .ok_or("fund runtime missing")?,
        )?;
        let dividend_runtime_binary = encode_dividend_runtime_snapshot_binary(
            initial
                .dividend_runtime
                .as_ref()
                .ok_or("dividend runtime missing")?,
        )?;

        let mutations: Vec<(&str, Value)> = vec![
            ("companyDaySnapshot", json!(company_snapshot_binary)),
            ("companyCatalogSnapshot", json!(company_catalog_binary)),
            ("productCatalogSnapshot", json!(product_catalog_binary)),
            ("productQuoteSnapshot", json!(product_quote_binary)),
            ("fundRuntimeSnapshot", json!(fund_runtime_binary)),
            ("dividendRuntimeSnapshot", json!(dividend_runtime_binary)),
        ];
        for (field, value) in mutations {
            let mut mixed = initial_side_domains_request(false);
            mixed["sideDomains"][field] = value;
            expect_closure(mixed)?;
        }
        Ok(())
    }

    #[test]
    fn bootstrap_rejects_stale_or_drifted_initial_domains() -> Result<(), Box<dyn std::error::Error>>
    {
        let expect_closure = |request: Value| -> Result<(), Box<dyn std::error::Error>> {
            let failure = decode_host_runtime_bootstrap_json(&request.to_string())
                .err()
                .ok_or("invalid bootstrap unexpectedly accepted")?;
            assert_eq!(
                failure.code(),
                HostRuntimeBootstrapErrorCodeV1::SideDomainClosure,
                "{}",
                failure.diagnostic()
            );
            Ok(())
        };

        let mut stale_company = minimal_request();
        stale_company["sideDomains"] = json!({
            "companyDayInitialization": company_day_initialization(0, default_shutdown_facilities())
        });
        expect_closure(stale_company)?;

        let mut stale_catalog = minimal_request();
        let mut catalog = product_catalog_initialization(1);
        catalog["observations"][0]["asOfGameDay"] = json!(0);
        stale_catalog["sideDomains"] = json!({
            "productCatalogInitialization": catalog
        });
        expect_closure(stale_catalog)?;

        let mut stale_quotes = minimal_request();
        stale_quotes["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": product_quotes_initialization(1, 1)
        });
        expect_closure(stale_quotes)?;

        let mut drifted_index = minimal_request();
        let mut catalog = product_catalog_initialization(1);
        catalog["indices"][0]["components"][0]["instrumentId"] = json!("equity:missing");
        drifted_index["sideDomains"] = json!({
            "productCatalogInitialization": catalog
        });
        expect_closure(drifted_index)?;

        let mut duplicate_quotes = minimal_request();
        let quotes = product_quotes_initialization(1, 0);
        duplicate_quotes["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": {
                "observations": [quotes["observations"][0].clone(), quotes["observations"][0].clone()]
            }
        });
        expect_closure(duplicate_quotes)?;

        let mut unknown_quote = minimal_request();
        let mut quotes = product_quotes_initialization(1, 0);
        quotes["observations"][0]["key"]["commodityId"] = json!("unknown");
        unknown_quote["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": quotes
        });
        expect_closure(unknown_quote)?;

        let mut missing_fund_index = minimal_request();
        let mut catalog = product_catalog_initialization(1);
        catalog["indices"] = json!([]);
        missing_fund_index["sideDomains"] = json!({
            "productCatalogInitialization": catalog,
            "productQuotesInitialization": product_quotes_initialization(1, 0),
            "fundRuntimeInitialization": fund_runtime_initialization()
        });
        expect_closure(missing_fund_index)?;

        let mut unpaired_missing_day = minimal_request();
        let mut catalog = product_catalog_initialization(1);
        catalog["sourceMissingCommodityKeys"] = json!([{
            "sourceModId": "vanilla",
            "commodityId": "ore"
        }]);
        unpaired_missing_day["sideDomains"] = json!({
            "productCatalogInitialization": catalog
        });
        expect_closure(unpaired_missing_day)?;

        let mut injected_clock = minimal_request();
        injected_clock["sideDomains"] = json!({
            "productCatalogInitialization": product_catalog_initialization(1),
            "productQuotesInitialization": product_quotes_initialization(1, 0),
            "fundRuntimeInitialization": {
                "runtimeId": "runtime-fund-bootstrap",
                "serviceDay": 99
            }
        });
        let failure = decode_host_runtime_bootstrap_json(&injected_clock.to_string())
            .err()
            .ok_or("injected fund service clock unexpectedly accepted")?;
        assert_eq!(
            failure.code(),
            HostRuntimeBootstrapErrorCodeV1::InvalidRequest
        );
        Ok(())
    }
}
