//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/public_market_signal_sources.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把一次经济快照、公司投影和公开事件观察合成为按标的聚合的公开市场信号批次，并计算来源 ID、
//!   单个信号规范哈希与批次规范哈希。
//!
//! 边界与不变量：
//!   纯值计算，不读取游戏对象、live handle、文件或持久化；输入顺序只用于既定索引的首项覆盖规则，
//!   事件先按类型、实例 ID、来源哈希排序，条件与事件再按优先级和来源哈希稳定决胜。同一来源 ID
//!   首批胜出，同一标的只发布非空信号批次，最终批次按 instrumentId 排序。
//!   来源权重是贡献系数，不是概率；方向与压力只在结构化商品暴露成立时产生。
//!
//! 失败语义：
//!   负游戏日、非法标的身份、重复信号哈希或规范哈希写入失败均显式返回稳定诊断，不发布半批次。
//!   缺失市场、缺失分类、缺失商品暴露或无法解析的稳定 ID 只跳过对应候选。
//!
//! 最近修改：2026-12-28
//! SXB-RUST-FILE-HEADER:END

use crate::economy_sector_classifier::EconomySectorRoleV1;
use crate::participant_contract_hashes::{
    public_signal_batch_hash as shared_public_signal_batch_hash,
    public_signal_hash as shared_public_signal_hash, PublicSignalHashFieldsV1,
};
use sha2::{Digest, Sha256};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet};

const STABILITY_STRESS_THRESHOLD_MILLI: i64 = 5_000;
// 这些常量是来源贡献权重，不是统计置信度或发生概率。
const MARKET_STRESS_ATTENTION_PPM: i64 = 200_000;
const MARKET_STRESS_LIQUIDITY_PPM: i64 = 150_000;
const MARKET_STRESS_SOURCE_WEIGHT_PPM: i64 = 800_000;
const INDUSTRY_ATTENTION_PPM: i64 = 300_000;
const INDUSTRY_LIQUIDITY_PPM: i64 = 180_000;
const INDUSTRY_SOURCE_WEIGHT_PPM: i64 = 900_000;
const COMMODITY_ATTENTION_PPM: i64 = 180_000;
const COMMODITY_LIQUIDITY_PPM: i64 = 80_000;
const COMMODITY_SOURCE_WEIGHT_PPM: i64 = 780_000;
const EVENT_ATTENTION_PPM: i64 = 280_000;
const EVENT_LIQUIDITY_PPM: i64 = 120_000;
const EVENT_SOURCE_WEIGHT_PPM: i64 = 720_000;
const EVENT_ACTIVATION_PPM: i64 = 240_000;
const CONDITION_ATTENTION_PPM: i64 = 320_000;
const CONDITION_LIQUIDITY_PPM: i64 = 160_000;
const CONDITION_SOURCE_WEIGHT_PPM: i64 = 850_000;
const CONDITION_SOURCE_PREFIX: &str = "sxb.condition.";
// 市场稳定键保留前缀；与 Java 观测适配器共享同一转义契约。
const STABLE_MARKET_PREFIX: &str = "sxbx1-";
// 跨语言域分离前缀，确保同一原始市场 ID 在 Java 与 Rust 得到相同稳定键。
const STABLE_MARKET_HASH_DOMAIN: &[u8] = b"SXB_STARSECTOR_MARKET_ID_V1";
// 与公开事件和商品报价 ABI 对齐的市场稳定键长度边界。
const STABLE_MARKET_MAX_LENGTH: usize = 128;
const MARKET_STRESS_PRESSURE_BPS: i64 = -20_000;
const INDUSTRY_DISRUPTION_PRESSURE_BPS: i64 = -45_000;
const COMMODITY_PRESSURE_BPS: i64 = 25_000;
const EVENT_PRESSURE_BPS: i64 = -35_000;
const CONDITION_MARKET_PRESSURE_BPS: i64 = 20_000;
const RATE_PPM_MIN: i64 = -100_000_000;
const RATE_PPM_MAX: i64 = 100_000_000;
const RATE_UNIT_MAX: i64 = 1_000_000;

/// 公开市场信号类别，与参与者批次 DTO 的稳定枚举名一致。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicMarketSignalKindV1 {
    /// 市场稳定性、收入或经营状态出现可观察压力。
    MarketStress,
    /// 市场稳定性或经营状态从异常恢复。
    MarketRecovery,
    /// 工业停产、破坏或长期不可运转。
    IndustryDisruption,
    /// 新建或升级后的工业开始稳定运转。
    IndustryOnline,
    /// 工业升级完成或有效产能等级上升。
    IndustryUpgraded,
    /// 工业被移除、关闭或长期退出生产。
    IndustryOffline,
    /// 商品供给缺口上升。
    CommodityDeficit,
    /// 商品过剩或库存压力上升。
    CommodityExcess,
    /// Campaign 事件明确指向该市场或相关商品。
    CampaignEvent,
    /// 势力敌对或关系变化提高当地风险。
    FactionHostility,
    /// 新殖民地或新经济市场进入可观察状态。
    ColonyEstablished,
    /// 殖民地或经济市场退出、被摧毁或失去可交易存在。
    ColonyLost,
    /// 市场规模或综合承载能力上升。
    MarketUpgraded,
    /// 市场规模或综合承载能力下降。
    MarketDowngraded,
    /// 新增或启用了空间站、港口等关键设施。
    StationAdded,
    /// 关键空间站、港口或类似设施被移除或失效。
    StationRemoved,
    /// 星门达到可用状态或相关网络连通性提升。
    GatewayOpened,
    /// 地貌改造、环境条件改善或行星承载能力提高。
    TerraformingCompleted,
}

impl PublicMarketSignalKindV1 {
    /// 返回跨语言协议使用的稳定枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::MarketStress => "MARKET_STRESS",
            Self::MarketRecovery => "MARKET_RECOVERY",
            Self::IndustryDisruption => "INDUSTRY_DISRUPTION",
            Self::IndustryOnline => "INDUSTRY_ONLINE",
            Self::IndustryUpgraded => "INDUSTRY_UPGRADED",
            Self::IndustryOffline => "INDUSTRY_OFFLINE",
            Self::CommodityDeficit => "COMMODITY_DEFICIT",
            Self::CommodityExcess => "COMMODITY_EXCESS",
            Self::CampaignEvent => "CAMPAIGN_EVENT",
            Self::FactionHostility => "FACTION_HOSTILITY",
            Self::ColonyEstablished => "COLONY_ESTABLISHED",
            Self::ColonyLost => "COLONY_LOST",
            Self::MarketUpgraded => "MARKET_UPGRADED",
            Self::MarketDowngraded => "MARKET_DOWNGRADED",
            Self::StationAdded => "STATION_ADDED",
            Self::StationRemoved => "STATION_REMOVED",
            Self::GatewayOpened => "GATEWAY_OPENED",
            Self::TerraformingCompleted => "TERRAFORMING_COMPLETED",
        }
    }

    /// 从稳定协议名称解析公开信号类别。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "MARKET_STRESS" => Some(Self::MarketStress),
            "MARKET_RECOVERY" => Some(Self::MarketRecovery),
            "INDUSTRY_DISRUPTION" => Some(Self::IndustryDisruption),
            "INDUSTRY_ONLINE" => Some(Self::IndustryOnline),
            "INDUSTRY_UPGRADED" => Some(Self::IndustryUpgraded),
            "INDUSTRY_OFFLINE" => Some(Self::IndustryOffline),
            "COMMODITY_DEFICIT" => Some(Self::CommodityDeficit),
            "COMMODITY_EXCESS" => Some(Self::CommodityExcess),
            "CAMPAIGN_EVENT" => Some(Self::CampaignEvent),
            "FACTION_HOSTILITY" => Some(Self::FactionHostility),
            "COLONY_ESTABLISHED" => Some(Self::ColonyEstablished),
            "COLONY_LOST" => Some(Self::ColonyLost),
            "MARKET_UPGRADED" => Some(Self::MarketUpgraded),
            "MARKET_DOWNGRADED" => Some(Self::MarketDowngraded),
            "STATION_ADDED" => Some(Self::StationAdded),
            "STATION_REMOVED" => Some(Self::StationRemoved),
            "GATEWAY_OPENED" => Some(Self::GatewayOpened),
            "TERRAFORMING_COMPLETED" => Some(Self::TerraformingCompleted),
            _ => None,
        }
    }
}

/// 公开事件携带的实际价格更新状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicPriceUpdateStateV1 {
    /// 价格便宜。
    Cheap,
    /// 价格昂贵。
    Expensive,
    /// 价格正常。
    Normal,
    /// 状态不可读。
    Unknown,
}

/// 单个市场商品观察的最小输入字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketCommodityInputV1 {
    /// 商品原始稳定标识。
    pub id: String,
    /// 商品来源模组标识。
    pub source_mod_id: String,
    /// 当前缺口单位数。
    pub deficit_units: i32,
    /// 当前过剩单位数。
    pub excess_units: i32,
}

/// 单个市场工业实例的最小输入字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketIndustryInputV1 {
    /// 工业稳定标识。
    pub id: String,
    /// 当前是否运转。
    pub functional: bool,
    /// 当前是否被破坏。
    pub disrupted: bool,
    /// 当前是否在建设中。
    pub building: bool,
    /// 当前是否在升级中。
    pub upgrading: bool,
    /// 剩余停产时间，单位为千分之一游戏日。
    pub disrupted_days_milli: Option<i64>,
    /// 供给商品原始标识列表。
    pub supply_commodity_ids: Vec<String>,
    /// 需求商品原始标识列表。
    pub demand_commodity_ids: Vec<String>,
}

/// 单个市场条件实例的最小输入字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketConditionInputV1 {
    /// 条件规格稳定标识。
    pub condition_id: String,
    /// 条件实例稳定 token。
    pub instance_id: String,
    /// 条件观察来源哈希，用于同优先级稳定决胜。
    pub source_hash: String,
    /// 条件公开关联的商品标识列表。
    pub related_commodity_ids: Vec<String>,
}

/// 单个经济市场的公开信号输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketObservationInputV1 {
    /// 市场稳定标识。
    pub market_id: String,
    /// 市场所属势力标识。
    pub faction_id: String,
    /// 稳定性，单位为千分之一。
    pub stability_milli: Option<i64>,
    /// 净收入，单位为万分之一信用点。
    pub net_income_minor_units: Option<i64>,
    /// 市场工业实例列表。
    pub industries: Vec<Option<PublicMarketIndustryInputV1>>,
    /// 市场商品观察列表。
    pub commodities: Vec<PublicMarketCommodityInputV1>,
    /// 市场条件实例列表。
    pub conditions: Vec<PublicMarketConditionInputV1>,
}

/// 语义行业分类到市场工业实例的索引输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketClassificationInputV1 {
    /// 分类结果哈希，也是公司投影来源的查询键。
    pub classification_hash: String,
    /// 来源观察市场标识。
    pub market_id: String,
    /// 来源观察工业标识。
    pub industry_id: String,
}

/// 公司投影保留的单个市场分类来源。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketCompanySourceInputV1 {
    /// 来源市场稳定标识。
    pub market_id: String,
    /// 来源分类哈希。
    pub classification_hash: String,
}

/// 单个公司的公开信号输入投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketCompanyInputV1 {
    /// 公司稳定标识。
    pub company_id: String,
    /// 公司所属势力标识。
    pub faction_id: String,
    /// 公司股票的稳定 instrumentId。
    pub instrument_id: String,
    /// 公司语义行业角色；当前暴露方向由具体供需商品决定，不以角色猜测。
    pub role: EconomySectorRoleV1,
    /// 收入聚合中已存在来源的受检总和，单位为万分之一信用点。
    pub income_known_sum_minor_units: i64,
    /// 收入聚合覆盖的来源总数。
    pub income_source_count: i32,
    /// 收入聚合中实际提供数值的来源数。
    pub income_present_source_count: i32,
    /// 公司投影保留的市场分类来源列表。
    pub sources: Vec<PublicMarketCompanySourceInputV1>,
}

/// 事件携带的实际商品价格更新。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketPriceUpdateInputV1 {
    /// 价格更新指向的商品标识。
    pub commodity_id: String,
    /// 公开价格状态。
    pub state: PublicPriceUpdateStateV1,
}

/// 单个结构化公开事件观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketEventInputV1 {
    /// 已归一为小写的事件类型。
    pub event_type: String,
    /// 事件实例标识。
    pub event_id: String,
    /// 事件观察来源哈希。
    pub source_hash: String,
    /// 可选目标市场标识，空串表示无市场目标。
    pub market_id: String,
    /// 可选目标势力标识，空串表示无势力目标。
    pub faction_id: String,
    /// 事件公开关联的商品标识列表。
    pub related_commodity_ids: Vec<String>,
    /// 事件携带的价格更新列表。
    pub price_updates: Vec<PublicMarketPriceUpdateInputV1>,
}

/// 公开市场信号批次的完整无状态请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketSignalSourcesRequestV1 {
    /// 当前非负游戏日。
    pub current_day: i64,
    /// 经济快照市场列表；空项按既有观察语义跳过。
    pub markets: Vec<Option<PublicMarketObservationInputV1>>,
    /// 行业分类索引列表；空项按既有观察语义跳过。
    pub classifications: Vec<Option<PublicMarketClassificationInputV1>>,
    /// 公司投影列表。
    pub companies: Vec<PublicMarketCompanyInputV1>,
    /// 公开事件观察列表。
    pub events: Vec<PublicMarketEventInputV1>,
}

/// 生产公开信号组合所覆盖的来源完整性。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProductionPublicSignalSourceCoverageV1 {
    /// 管理事件、已持久化事件与经济事实均已进入组合。
    Complete,
    /// 已持久化事件读取失败，仅使用管理事件与经济事实。
    ManagedAndEconomyOnly,
}

/// 生产公开信号组合请求：经济投影事实与两类事件来源保持分离，由 Rust 合并。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductionPublicMarketSignalSourcesRequestV1 {
    /// 当前非负游戏日。
    pub current_day: i64,
    /// 经济快照市场列表。
    pub markets: Vec<Option<PublicMarketObservationInputV1>>,
    /// 行业分类索引列表。
    pub classifications: Vec<Option<PublicMarketClassificationInputV1>>,
    /// 公司公开市场覆盖投影。
    pub companies: Vec<PublicMarketCompanyInputV1>,
    /// 当前战役事件管理器观察到的结构化事件。
    pub managed_events: Vec<PublicMarketEventInputV1>,
    /// 已持久化事件事实；`None` 表示该来源读取失败，而不是空窗口。
    pub persisted_events: Option<Vec<PublicMarketEventInputV1>>,
}

/// 生产公开信号组合结果及来源覆盖状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductionPublicMarketSignalProjectionV1 {
    /// 按标的稳定排序的闭合公开信号批次。
    pub batches: Vec<PublicMarketSignalBatchOutputV1>,
    /// 本次组合实际覆盖的来源完整性。
    pub source_coverage: ProductionPublicSignalSourceCoverageV1,
}

/// 一条已闭合的公开市场信号。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketSignalOutputV1 {
    /// 信号类别。
    pub kind: PublicMarketSignalKindV1,
    /// 稳定来源 ID。
    pub source_id: String,
    /// 信号首次可观察游戏日。
    pub source_day: i64,
    /// 影响市场标识。
    pub market_id: String,
    /// 市场所属势力标识。
    pub faction_id: String,
    /// 可选关联商品稳定 ID。
    pub related_commodity_id: Option<String>,
    /// 注意力增量 ppm。
    pub attention_delta_ppm: i64,
    /// 方向压力原始基点单位。
    pub pressure_delta_bps: i64,
    /// 派系资金激活 ppm。
    pub faction_activation_ppm: i64,
    /// 流动性削减 ppm。
    pub liquidity_reduction_ppm: i64,
    /// 来源贡献权重 ppm。
    pub source_weight_ppm: i64,
    /// 信号有效天数。
    pub expires_after_days: i32,
    /// 规范信号哈希。
    pub source_hash: String,
    /// Rust 计算的有效加权压力（bps 原始单位）。
    pub effective_pressure_delta_bps: i64,
}

/// 同一标的的不可变公开信号批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicMarketSignalBatchOutputV1 {
    /// 共同标的身份。
    pub instrument_id: String,
    /// 按来源哈希升序排列的信号。
    pub signals: Vec<PublicMarketSignalOutputV1>,
    /// 规范批次哈希。
    pub batch_hash: String,
}

/// 公开市场信号来源投影的稳定失败原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicMarketSignalSourcesErrorV1 {
    /// 当前游戏日为负。
    InvalidCurrentDay,
    /// 公司投影携带非法 instrumentId。
    InvalidInstrumentId,
    /// 收入聚合的来源计数不满足覆盖区间。
    InvalidIncomeCoverage,
    /// 单条信号或批次规范哈希无法闭合。
    OutputHash,
}

impl PublicMarketSignalSourcesErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidCurrentDay => "SXB-PUBLIC-SIGNAL-SOURCE-DAY",
            Self::InvalidInstrumentId => "SXB-PUBLIC-SIGNAL-SOURCE-INSTRUMENT",
            Self::InvalidIncomeCoverage => "SXB-PUBLIC-SIGNAL-SOURCE-INCOME",
            Self::OutputHash => "SXB-PUBLIC-SIGNAL-SOURCE-HASH",
        }
    }
}

/// 按既有公开信号规则生成确定性批次；没有任何真实证据的标的不出现在结果中。
pub fn adapt_public_market_signal_sources(
    request: &PublicMarketSignalSourcesRequestV1,
) -> Result<Vec<PublicMarketSignalBatchOutputV1>, PublicMarketSignalSourcesErrorV1> {
    adapt_public_market_signal_sources_parts(
        request.current_day,
        &request.markets,
        &request.classifications,
        &request.companies,
        &request.events,
    )
}

/// 合并管理事件与已持久化事件后，复用同一公开信号算法生成规范批次。
///
/// 合并顺序保持“管理来源在前、持久化来源在后”，同一 `sourceHash` 后写覆盖且保留首次出现位置；
/// 持久化来源为 `None` 时只跳过该来源并显式返回降级覆盖状态。
pub fn assemble_production_public_market_signals(
    request: &ProductionPublicMarketSignalSourcesRequestV1,
) -> Result<ProductionPublicMarketSignalProjectionV1, PublicMarketSignalSourcesErrorV1> {
    let merged_events =
        merge_public_event_sources(&request.managed_events, request.persisted_events.as_deref());
    let batches = adapt_public_market_signal_sources_parts(
        request.current_day,
        &request.markets,
        &request.classifications,
        &request.companies,
        &merged_events,
    )?;
    let source_coverage = if request.persisted_events.is_some() {
        ProductionPublicSignalSourceCoverageV1::Complete
    } else {
        ProductionPublicSignalSourceCoverageV1::ManagedAndEconomyOnly
    };
    Ok(ProductionPublicMarketSignalProjectionV1 {
        batches,
        source_coverage,
    })
}

fn merge_public_event_sources(
    managed_events: &[PublicMarketEventInputV1],
    persisted_events: Option<&[PublicMarketEventInputV1]>,
) -> Vec<PublicMarketEventInputV1> {
    let mut merged = Vec::new();
    let mut positions = BTreeMap::new();
    for event in managed_events
        .iter()
        .chain(persisted_events.into_iter().flatten())
    {
        if let Some(index) = positions.get(&event.source_hash).copied() {
            merged[index] = event.clone();
        } else {
            let index = merged.len();
            positions.insert(event.source_hash.clone(), index);
            merged.push(event.clone());
        }
    }
    merged
}

fn adapt_public_market_signal_sources_parts(
    current_day: i64,
    markets: &[Option<PublicMarketObservationInputV1>],
    classifications: &[Option<PublicMarketClassificationInputV1>],
    companies: &[PublicMarketCompanyInputV1],
    events: &[PublicMarketEventInputV1],
) -> Result<Vec<PublicMarketSignalBatchOutputV1>, PublicMarketSignalSourcesErrorV1> {
    if current_day < 0 {
        return Err(PublicMarketSignalSourcesErrorV1::InvalidCurrentDay);
    }

    let mut markets_by_id: BTreeMap<String, &PublicMarketObservationInputV1> = BTreeMap::new();
    for market in markets.iter().flatten() {
        let market_id = canonical_market_identity(&market.market_id);
        if market_id.is_empty() {
            continue;
        }
        markets_by_id.entry(market_id).or_insert(market);
    }

    let mut industries_by_key = BTreeMap::new();
    for market in markets.iter().flatten() {
        let market_id = canonical_market_identity(&market.market_id);
        if market_id.is_empty() {
            continue;
        }
        for industry in market.industries.iter().flatten() {
            let key = format!("{market_id}\u{0}{}", industry.id);
            industries_by_key.entry(key).or_insert(industry);
        }
    }

    let mut classifications_by_hash = BTreeMap::new();
    for classification in classifications.iter().flatten() {
        classifications_by_hash
            .entry(classification.classification_hash.as_str())
            .or_insert(classification);
    }

    let mut ordered_events: Vec<&PublicMarketEventInputV1> = events.iter().collect();
    ordered_events.sort_by(|left, right| {
        java_string_cmp(&left.event_type, &right.event_type)
            .then_with(|| java_string_cmp(&left.event_id, &right.event_id))
            .then_with(|| java_string_cmp(&left.source_hash, &right.source_hash))
    });

    let mut batches_by_instrument = BTreeMap::new();
    for company in companies {
        if !is_canonical_identifier(&company.instrument_id, 64) {
            return Err(PublicMarketSignalSourcesErrorV1::InvalidInstrumentId);
        }
        if company.income_source_count < 0
            || company.income_present_source_count < 0
            || company.income_present_source_count > company.income_source_count
        {
            return Err(PublicMarketSignalSourcesErrorV1::InvalidIncomeCoverage);
        }
        let mut signals = Vec::new();
        add_per_source_signals(
            &mut signals,
            company,
            &markets_by_id,
            &industries_by_key,
            &classifications_by_hash,
            &ordered_events,
            current_day,
        );
        if signals.is_empty() {
            add_company_income_signal(&mut signals, company, &markets_by_id, current_day);
        }
        if signals.is_empty() {
            continue;
        }

        let mut output_signals = Vec::with_capacity(signals.len());
        for signal in signals {
            let source_hash = public_signal_hash(&signal)?;
            let effective_pressure_delta_bps =
                crate::source_pressure::effective_pressure_delta_bps(
                    signal.pressure_delta_bps,
                    signal.source_weight_ppm,
                )
                .ok_or(PublicMarketSignalSourcesErrorV1::OutputHash)?;
            output_signals.push(PublicMarketSignalOutputV1 {
                kind: signal.kind,
                source_id: signal.source_id,
                source_day: signal.source_day,
                market_id: signal.market_id,
                faction_id: signal.faction_id,
                related_commodity_id: signal.related_commodity_id,
                attention_delta_ppm: signal.attention_delta_ppm,
                pressure_delta_bps: signal.pressure_delta_bps,
                faction_activation_ppm: signal.faction_activation_ppm,
                liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
                source_weight_ppm: signal.source_weight_ppm,
                expires_after_days: signal.expires_after_days,
                source_hash,
                effective_pressure_delta_bps,
            });
        }
        output_signals
            .sort_by(|left, right| java_string_cmp(&left.source_hash, &right.source_hash));
        if output_signals
            .windows(2)
            .any(|pair| pair[0].source_hash == pair[1].source_hash)
        {
            return Err(PublicMarketSignalSourcesErrorV1::OutputHash);
        }
        let batch_hash = public_signal_batch_hash(&company.instrument_id, &output_signals)?;
        batches_by_instrument.insert(
            company.instrument_id.clone(),
            PublicMarketSignalBatchOutputV1 {
                instrument_id: company.instrument_id.clone(),
                signals: output_signals,
                batch_hash,
            },
        );
    }

    let mut batches: Vec<PublicMarketSignalBatchOutputV1> =
        batches_by_instrument.into_values().collect();
    batches.sort_by(|left, right| java_string_cmp(&left.instrument_id, &right.instrument_id));
    Ok(batches)
}

#[derive(Clone, Debug)]
struct SignalDraft {
    kind: PublicMarketSignalKindV1,
    source_id: String,
    source_day: i64,
    market_id: String,
    faction_id: String,
    related_commodity_id: Option<String>,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    source_weight_ppm: i64,
    expires_after_days: i32,
}

#[derive(Clone, Copy)]
struct MarketIndustryContext<'a> {
    market: &'a PublicMarketObservationInputV1,
    market_id: &'a str,
    industry: Option<&'a PublicMarketIndustryInputV1>,
}

#[derive(Clone)]
struct ResolvedCommodity<'a> {
    raw_id: String,
    namespaced_id: String,
    commodity: &'a PublicMarketCommodityInputV1,
}

struct CommodityAccumulator<'a> {
    market: &'a PublicMarketObservationInputV1,
    market_id: &'a str,
    commodity: &'a PublicMarketCommodityInputV1,
    commodity_id: String,
    direction: i32,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum ConditionSemantic {
    MarketNegative,
    MarketPositive,
    Shortage,
    Attention,
    Unknown,
}

struct ConditionMatch<'a> {
    condition: &'a PublicMarketConditionInputV1,
    commodity_id: Option<String>,
    direction: i32,
    kind: PublicMarketSignalKindV1,
    primary_impact: bool,
    priority: i32,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum EventSemantic {
    Negative,
    Positive,
    Hostility,
    AttentionOnly,
}

struct EventMatch<'a> {
    event: &'a PublicMarketEventInputV1,
    semantic: EventSemantic,
    commodity_id: Option<String>,
    price_update: Option<&'a PublicMarketPriceUpdateInputV1>,
    direction: i32,
    primary_impact: bool,
    priority: i32,
}

fn add_per_source_signals(
    signals: &mut Vec<SignalDraft>,
    company: &PublicMarketCompanyInputV1,
    markets: &BTreeMap<String, &PublicMarketObservationInputV1>,
    industries: &BTreeMap<String, &PublicMarketIndustryInputV1>,
    classifications: &BTreeMap<&str, &PublicMarketClassificationInputV1>,
    events: &[&PublicMarketEventInputV1],
    current_day: i64,
) {
    let mut primary_markets = BTreeSet::new();

    // 第一阶段先确定每个市场是否已有更强的停产、条件或事件证据；第二阶段才允许商品与压力补充。
    for source in &company.sources {
        let Some(context) = market_context(source, markets, industries, classifications) else {
            continue;
        };
        let condition = best_matching_condition(context, company);
        let event = best_matching_event(context, company, events);
        let mut primary_evidence = false;
        if condition
            .as_ref()
            .is_some_and(|candidate| candidate.primary_impact)
        {
            if let Some(candidate) = condition.as_ref() {
                add_condition_signal(signals, context, candidate, current_day);
            }
            primary_evidence = true;
        } else if context.industry.is_some_and(is_industry_disrupted) {
            add_industry_signal(signals, context, current_day);
            primary_evidence = true;
        } else if condition.is_some()
            && event
                .as_ref()
                .is_none_or(|candidate| !candidate.primary_impact)
        {
            if let Some(candidate) = condition.as_ref() {
                add_condition_signal(signals, context, candidate, current_day);
            }
        } else if let Some(candidate) = event.as_ref() {
            add_event_signal(signals, context, candidate, current_day);
            primary_evidence = candidate.primary_impact;
        }
        if primary_evidence {
            primary_markets.insert(context.market_id.to_owned());
        }
    }

    let mut commodity_signals: BTreeMap<String, CommodityAccumulator<'_>> = BTreeMap::new();
    for source in &company.sources {
        let Some(context) = market_context(source, markets, industries, classifications) else {
            continue;
        };
        if primary_markets.contains(context.market_id) {
            continue;
        }
        if is_market_stressed(context.market) {
            add_market_stress_signal(signals, context.market_id, context.market, current_day);
            primary_markets.insert(context.market_id.to_owned());
            continue;
        }
        let Some(industry) = context.industry else {
            continue;
        };
        for commodity in &context.market.commodities {
            if commodity.deficit_units <= 0 && commodity.excess_units <= 0 {
                continue;
            }
            let commodity_id = normalize_stable_id(&commodity.id);
            if commodity_id.is_empty() {
                continue;
            }
            let deficit = commodity.deficit_units > 0;
            let direction = exposure_direction(company.role, industry, &commodity_id, deficit);
            if direction == 0 {
                continue;
            }
            let namespaced_id = namespaced_commodity_id(commodity);
            let key = format!("{}\u{0}{}", context.market_id, namespaced_id);
            let accumulator =
                commodity_signals
                    .entry(key)
                    .or_insert_with(|| CommodityAccumulator {
                        market: context.market,
                        market_id: context.market_id,
                        commodity,
                        commodity_id: namespaced_id,
                        direction: 0,
                    });
            accumulator.direction = accumulator.direction.wrapping_add(direction);
        }
    }

    for accumulator in commodity_signals.values() {
        if accumulator.direction == 0 {
            continue;
        }
        let kind = if accumulator.commodity.deficit_units > 0 {
            PublicMarketSignalKindV1::CommodityDeficit
        } else {
            PublicMarketSignalKindV1::CommodityExcess
        };
        let pressure = if accumulator.direction > 0 {
            COMMODITY_PRESSURE_BPS
        } else {
            -COMMODITY_PRESSURE_BPS
        };
        let evidence = format!(
            "{}:{}",
            accumulator.commodity.source_mod_id, accumulator.commodity.id
        );
        let source_id = stable_source_id(
            kind.as_str(),
            &evidence,
            accumulator.market_id,
            Some(&accumulator.commodity_id),
        );
        let signal = create_signal(
            kind,
            source_id,
            current_day,
            accumulator.market_id,
            &accumulator.market.faction_id,
            Some(&accumulator.commodity_id),
            pressure,
            COMMODITY_ATTENTION_PPM,
            0,
            COMMODITY_LIQUIDITY_PPM,
            COMMODITY_SOURCE_WEIGHT_PPM,
            2,
        );
        add_signal(signals, signal);
    }
}

fn add_company_income_signal(
    signals: &mut Vec<SignalDraft>,
    company: &PublicMarketCompanyInputV1,
    markets: &BTreeMap<String, &PublicMarketObservationInputV1>,
    current_day: i64,
) {
    if company.income_present_source_count != company.income_source_count
        || company.income_known_sum_minor_units >= 0
    {
        return;
    }
    let Some((market_id, first)) = first_company_market(company, markets) else {
        return;
    };
    let source_id = stable_source_id("company-income", &company.company_id, market_id, None);
    let signal = create_signal(
        PublicMarketSignalKindV1::MarketStress,
        source_id,
        current_day,
        market_id,
        &first.faction_id,
        None,
        MARKET_STRESS_PRESSURE_BPS,
        MARKET_STRESS_ATTENTION_PPM,
        0,
        MARKET_STRESS_LIQUIDITY_PPM,
        MARKET_STRESS_SOURCE_WEIGHT_PPM,
        3,
    );
    add_signal(signals, signal);
}

fn best_matching_condition<'a>(
    context: MarketIndustryContext<'a>,
    company: &PublicMarketCompanyInputV1,
) -> Option<ConditionMatch<'a>> {
    let mut best: Option<ConditionMatch<'a>> = None;
    for condition in &context.market.conditions {
        let Some(candidate) = match_condition(context, company, condition) else {
            continue;
        };
        if best.as_ref().is_none_or(|current| {
            candidate.priority > current.priority
                || (candidate.priority == current.priority
                    && java_string_cmp(
                        &candidate.condition.source_hash,
                        &current.condition.source_hash,
                    ) == Ordering::Less)
        }) {
            best = Some(candidate);
        }
    }
    best
}

fn match_condition<'a>(
    context: MarketIndustryContext<'a>,
    company: &PublicMarketCompanyInputV1,
    condition: &'a PublicMarketConditionInputV1,
) -> Option<ConditionMatch<'a>> {
    let semantic = condition_semantic(&condition.condition_id);
    if matches!(
        semantic,
        ConditionSemantic::MarketNegative | ConditionSemantic::MarketPositive
    ) {
        let direction = if semantic == ConditionSemantic::MarketPositive {
            1
        } else {
            -1
        };
        let kind = if direction > 0 {
            PublicMarketSignalKindV1::MarketRecovery
        } else {
            PublicMarketSignalKindV1::MarketStress
        };
        return Some(ConditionMatch {
            condition,
            commodity_id: None,
            direction,
            kind,
            primary_impact: true,
            priority: 500,
        });
    }

    let Some(industry) = context.industry else {
        return if matches!(
            semantic,
            ConditionSemantic::Unknown | ConditionSemantic::Attention
        ) {
            Some(attention_condition(condition, None))
        } else {
            None
        };
    };

    let mut attention = None;
    for raw_commodity in &condition.related_commodity_ids {
        let commodity_id = normalize_stable_id(raw_commodity);
        if commodity_id.is_empty() {
            continue;
        }
        let Some(commodity) = resolve_commodity(context.market, &commodity_id) else {
            continue;
        };
        let exposed = contains_normalized(&industry.supply_commodity_ids, &commodity.raw_id)
            || contains_normalized(&industry.supply_commodity_ids, &commodity.namespaced_id)
            || contains_normalized(&industry.demand_commodity_ids, &commodity.raw_id)
            || contains_normalized(&industry.demand_commodity_ids, &commodity.namespaced_id);
        if !exposed {
            continue;
        }
        if attention.is_none() {
            attention = Some(attention_condition(
                condition,
                Some(commodity.namespaced_id.clone()),
            ));
        }
        let shortage =
            if semantic == ConditionSemantic::Shortage || commodity.commodity.deficit_units > 0 {
                true
            } else if commodity.commodity.excess_units > 0 {
                false
            } else {
                continue;
            };
        let direction = exposure_direction(company.role, industry, &commodity.raw_id, shortage);
        if direction == 0 {
            continue;
        }
        return Some(ConditionMatch {
            condition,
            commodity_id: Some(commodity.namespaced_id),
            direction,
            kind: if shortage {
                PublicMarketSignalKindV1::CommodityDeficit
            } else {
                PublicMarketSignalKindV1::CommodityExcess
            },
            primary_impact: true,
            priority: 450,
        });
    }
    attention
}

fn attention_condition<'a>(
    condition: &'a PublicMarketConditionInputV1,
    commodity_id: Option<String>,
) -> ConditionMatch<'a> {
    let priority = if commodity_id.is_some() { 180 } else { 120 };
    ConditionMatch {
        condition,
        commodity_id,
        direction: 0,
        kind: PublicMarketSignalKindV1::CampaignEvent,
        primary_impact: false,
        priority,
    }
}

fn best_matching_event<'a>(
    context: MarketIndustryContext<'a>,
    company: &PublicMarketCompanyInputV1,
    events: &[&'a PublicMarketEventInputV1],
) -> Option<EventMatch<'a>> {
    let mut best: Option<EventMatch<'a>> = None;
    for event in events {
        let Some(candidate) = match_event(context, company, event) else {
            continue;
        };
        if best.as_ref().is_none_or(|current| {
            candidate.priority > current.priority
                || (candidate.priority == current.priority
                    && java_string_cmp(&candidate.event.source_hash, &current.event.source_hash)
                        == Ordering::Less)
        }) {
            best = Some(candidate);
        }
    }
    best
}

fn match_event<'a>(
    context: MarketIndustryContext<'a>,
    company: &PublicMarketCompanyInputV1,
    event: &'a PublicMarketEventInputV1,
) -> Option<EventMatch<'a>> {
    let event_market = canonical_market_identity(&event.market_id);
    if !event_market.is_empty() && event_market != context.market_id {
        return None;
    }
    let event_faction = normalize_stable_id(&event.faction_id);
    if !event_faction.is_empty()
        && event_faction != company.faction_id
        && !(event_market.is_empty() && event_faction == context.market.faction_id)
    {
        return None;
    }
    if event_market.is_empty() && event_faction.is_empty() && event.related_commodity_ids.is_empty()
    {
        return None;
    }
    if event.related_commodity_ids.is_empty() {
        let structural = structural_kind(&event.event_type);
        let semantic = if structural.is_some() {
            EventSemantic::Negative
        } else {
            market_wide_event_semantic(&event.event_type)
        };
        let direction = structural
            .map(structural_direction)
            .unwrap_or_else(|| event_direction(semantic));
        let primary_impact = structural.is_some() || semantic != EventSemantic::AttentionOnly;
        let priority = event_priority(semantic, false, direction, false);
        return Some(EventMatch {
            event,
            semantic,
            commodity_id: None,
            price_update: None,
            direction,
            primary_impact,
            priority,
        });
    }

    for raw_commodity in &event.related_commodity_ids {
        let commodity_id = normalize_stable_id(raw_commodity);
        let Some(industry) = context.industry else {
            continue;
        };
        if commodity_id.is_empty() {
            continue;
        }
        let semantic = classify_event(&event.event_type);
        let Some(commodity) = resolve_commodity(context.market, &commodity_id) else {
            // 多个 Mod 重名时无法证明命中哪一个商品，必须拒绝计价。
            continue;
        };
        let supplies = contains_normalized(&industry.supply_commodity_ids, &commodity.raw_id)
            || contains_normalized(&industry.supply_commodity_ids, &commodity.namespaced_id);
        let demands = contains_normalized(&industry.demand_commodity_ids, &commodity.raw_id)
            || contains_normalized(&industry.demand_commodity_ids, &commodity.namespaced_id);
        if !supplies && !demands {
            continue;
        }
        let price_update =
            matching_price_update(event, &commodity.raw_id, &commodity.namespaced_id);
        let direction = if let Some(update) =
            price_update.filter(|update| update.state != PublicPriceUpdateStateV1::Unknown)
        {
            price_update_direction(company.role, industry, &commodity.raw_id, update.state)
        } else if semantic == EventSemantic::AttentionOnly {
            0
        } else {
            exposure_direction(
                company.role,
                industry,
                &commodity.raw_id,
                matches!(semantic, EventSemantic::Negative | EventSemantic::Hostility),
            )
        };
        let primary_impact = direction != 0;
        let priority = event_priority(semantic, true, direction, price_update.is_some());
        return Some(EventMatch {
            event,
            semantic,
            commodity_id: Some(commodity.namespaced_id),
            price_update,
            direction,
            primary_impact,
            priority,
        });
    }
    None
}

fn add_event_signal(
    signals: &mut Vec<SignalDraft>,
    context: MarketIndustryContext<'_>,
    matched: &EventMatch<'_>,
    current_day: i64,
) {
    let kind = event_kind(matched);
    let pressure = event_pressure(matched);
    let attention = if matched.semantic == EventSemantic::AttentionOnly {
        COMMODITY_ATTENTION_PPM
    } else {
        EVENT_ATTENTION_PPM
    };
    let liquidity = if kind == PublicMarketSignalKindV1::FactionHostility {
        EVENT_LIQUIDITY_PPM
    } else if matched.price_update.is_some() && matched.primary_impact {
        COMMODITY_LIQUIDITY_PPM
    } else {
        0
    };
    let activation = if kind == PublicMarketSignalKindV1::FactionHostility {
        EVENT_ACTIVATION_PPM
    } else {
        0
    };
    let expires = event_expiry(kind);
    let source_id = public_event_signal_source_id(
        &matched.event.event_id,
        context.market_id,
        matched.commodity_id.as_deref(),
    );
    let source_weight = if matched.price_update.is_some() {
        COMMODITY_SOURCE_WEIGHT_PPM
    } else {
        EVENT_SOURCE_WEIGHT_PPM
    };
    let signal = create_signal(
        kind,
        source_id,
        current_day,
        context.market_id,
        &context.market.faction_id,
        matched.commodity_id.as_deref(),
        pressure,
        attention,
        activation,
        liquidity,
        source_weight,
        expires,
    );
    add_signal(signals, signal);
}

fn condition_signal_source_id(
    market_id: &str,
    instance_id: &str,
    commodity_id: Option<&str>,
) -> String {
    format!(
        "{CONDITION_SOURCE_PREFIX}{}",
        stable_source_id("market-condition", instance_id, market_id, commodity_id)
    )
}

fn add_condition_signal(
    signals: &mut Vec<SignalDraft>,
    context: MarketIndustryContext<'_>,
    matched: &ConditionMatch<'_>,
    current_day: i64,
) {
    let pressure = if matched.direction == 0 {
        0
    } else if matches!(
        matched.kind,
        PublicMarketSignalKindV1::MarketStress | PublicMarketSignalKindV1::MarketRecovery
    ) {
        i64::from(matched.direction).saturating_mul(CONDITION_MARKET_PRESSURE_BPS)
    } else {
        i64::from(matched.direction).saturating_mul(COMMODITY_PRESSURE_BPS)
    };
    let source_id = condition_signal_source_id(
        context.market_id,
        &matched.condition.instance_id,
        matched.commodity_id.as_deref(),
    );
    let liquidity = if matched.primary_impact {
        CONDITION_LIQUIDITY_PPM
    } else {
        0
    };
    let signal = create_signal(
        matched.kind,
        source_id,
        current_day,
        context.market_id,
        &context.market.faction_id,
        matched.commodity_id.as_deref(),
        pressure,
        CONDITION_ATTENTION_PPM,
        0,
        liquidity,
        CONDITION_SOURCE_WEIGHT_PPM,
        5,
    );
    add_signal(signals, signal);
}

fn add_industry_signal(
    signals: &mut Vec<SignalDraft>,
    context: MarketIndustryContext<'_>,
    current_day: i64,
) {
    let Some(industry) = context.industry else {
        return;
    };
    let source_id = stable_source_id("industry", &industry.id, context.market_id, None);
    let signal = create_signal(
        PublicMarketSignalKindV1::IndustryDisruption,
        source_id,
        current_day,
        context.market_id,
        &context.market.faction_id,
        None,
        INDUSTRY_DISRUPTION_PRESSURE_BPS,
        INDUSTRY_ATTENTION_PPM,
        0,
        INDUSTRY_LIQUIDITY_PPM,
        INDUSTRY_SOURCE_WEIGHT_PPM,
        5,
    );
    add_signal(signals, signal);
}

fn add_market_stress_signal(
    signals: &mut Vec<SignalDraft>,
    market_id: &str,
    market: &PublicMarketObservationInputV1,
    current_day: i64,
) {
    let source_id = stable_source_id("market-stress", market_id, market_id, None);
    let signal = create_signal(
        PublicMarketSignalKindV1::MarketStress,
        source_id,
        current_day,
        market_id,
        &market.faction_id,
        None,
        MARKET_STRESS_PRESSURE_BPS,
        MARKET_STRESS_ATTENTION_PPM,
        0,
        MARKET_STRESS_LIQUIDITY_PPM,
        MARKET_STRESS_SOURCE_WEIGHT_PPM,
        3,
    );
    add_signal(signals, signal);
}

#[allow(clippy::too_many_arguments)]
fn create_signal(
    kind: PublicMarketSignalKindV1,
    source_id: String,
    current_day: i64,
    market_id: &str,
    faction_id: &str,
    commodity_id: Option<&str>,
    pressure_bps: i64,
    attention_ppm: i64,
    activation_ppm: i64,
    liquidity_ppm: i64,
    source_weight_ppm: i64,
    expires_after_days: i32,
) -> Option<SignalDraft> {
    let checked_market = canonical_market_identity(market_id);
    let checked_faction = normalize_stable_id(faction_id);
    if checked_market.is_empty() || checked_faction.is_empty() {
        return None;
    }
    Some(SignalDraft {
        kind,
        source_id,
        source_day: current_day,
        market_id: checked_market,
        faction_id: checked_faction,
        related_commodity_id: normalize_commodity(commodity_id),
        attention_delta_ppm: clamp_ppm(attention_ppm),
        pressure_delta_bps: clamp_bps(pressure_bps),
        faction_activation_ppm: clamp_unit(activation_ppm),
        liquidity_reduction_ppm: clamp_unit(liquidity_ppm),
        source_weight_ppm: clamp_unit(source_weight_ppm),
        expires_after_days,
    })
}

fn add_signal(signals: &mut Vec<SignalDraft>, signal: Option<SignalDraft>) {
    let Some(signal) = signal else {
        return;
    };
    if signals
        .iter()
        .any(|existing| existing.source_id == signal.source_id)
    {
        return;
    }
    signals.push(signal);
}

fn exposure_direction(
    _role: EconomySectorRoleV1,
    industry: &PublicMarketIndustryInputV1,
    commodity_id: &str,
    shortage: bool,
) -> i32 {
    let supplies = contains_normalized(&industry.supply_commodity_ids, commodity_id);
    let demands = contains_normalized(&industry.demand_commodity_ids, commodity_id);
    if supplies == demands {
        // 同时供给和需求意味着净方向不可证明，只保留注意力而不提交方向压力。
        return 0;
    }
    match (supplies, shortage) {
        (true, true) | (false, false) => 1,
        (true, false) | (false, true) => -1,
    }
}

fn contains_normalized(values: &[String], expected: &str) -> bool {
    values
        .iter()
        .any(|value| normalize_stable_id(value) == expected)
}

fn is_industry_disrupted(industry: &PublicMarketIndustryInputV1) -> bool {
    if industry.building || industry.upgrading {
        return false;
    }
    if !industry.functional || industry.disrupted {
        return true;
    }
    industry.disrupted_days_milli.is_some_and(|days| days > 0)
}

fn is_market_stressed(market: &PublicMarketObservationInputV1) -> bool {
    if market
        .stability_milli
        .is_some_and(|stability| stability < STABILITY_STRESS_THRESHOLD_MILLI)
    {
        return true;
    }
    market
        .net_income_minor_units
        .is_some_and(|income| income < 0)
}

fn market_context<'a>(
    source: &PublicMarketCompanySourceInputV1,
    markets: &'a BTreeMap<String, &'a PublicMarketObservationInputV1>,
    industries: &BTreeMap<String, &'a PublicMarketIndustryInputV1>,
    classifications: &BTreeMap<&str, &'a PublicMarketClassificationInputV1>,
) -> Option<MarketIndustryContext<'a>> {
    let source_market_id = canonical_market_identity(&source.market_id);
    let (market_id, market) = markets.get_key_value(source_market_id.as_str())?;
    let market = *market;
    let Some(classification) = classifications.get(source.classification_hash.as_str()) else {
        return Some(MarketIndustryContext {
            market,
            market_id: market_id.as_str(),
            industry: None,
        });
    };
    let classification_market_id = canonical_market_identity(&classification.market_id);
    let key = format!(
        "{classification_market_id}\u{0}{}",
        classification.industry_id
    );
    Some(MarketIndustryContext {
        market,
        market_id: market_id.as_str(),
        industry: industries.get(&key).copied(),
    })
}

fn first_company_market<'a>(
    company: &PublicMarketCompanyInputV1,
    markets: &'a BTreeMap<String, &'a PublicMarketObservationInputV1>,
) -> Option<(&'a str, &'a PublicMarketObservationInputV1)> {
    for source in &company.sources {
        let source_market_id = canonical_market_identity(&source.market_id);
        if let Some((market_id, market)) = markets.get_key_value(source_market_id.as_str()) {
            return Some((market_id.as_str(), *market));
        }
    }
    None
}

fn event_kind(matched: &EventMatch<'_>) -> PublicMarketSignalKindV1 {
    if let Some(update) = matched.price_update {
        if update.state == PublicPriceUpdateStateV1::Expensive {
            return PublicMarketSignalKindV1::CommodityDeficit;
        }
        if update.state == PublicPriceUpdateStateV1::Cheap {
            return PublicMarketSignalKindV1::CommodityExcess;
        }
    }
    if let Some(structural) = structural_kind(&matched.event.event_type) {
        return structural;
    }
    if matched.semantic == EventSemantic::Hostility {
        return PublicMarketSignalKindV1::FactionHostility;
    }
    PublicMarketSignalKindV1::CampaignEvent
}

fn event_pressure(matched: &EventMatch<'_>) -> i64 {
    if matched.direction == 0 {
        return 0;
    }
    if matched.price_update.is_some() {
        return if matched.direction > 0 {
            COMMODITY_PRESSURE_BPS
        } else {
            -COMMODITY_PRESSURE_BPS
        };
    }
    if matched.direction > 0 {
        EVENT_PRESSURE_BPS
    } else {
        -EVENT_PRESSURE_BPS
    }
}

fn event_priority(
    semantic: EventSemantic,
    commodity_present: bool,
    direction: i32,
    price_evidence: bool,
) -> i32 {
    if price_evidence && direction != 0 {
        return 430;
    }
    if semantic == EventSemantic::Hostility {
        return 400;
    }
    if matches!(semantic, EventSemantic::Negative | EventSemantic::Positive) {
        return if commodity_present && direction != 0 {
            350
        } else {
            250
        };
    }
    if commodity_present {
        100
    } else {
        50
    }
}

fn event_direction(semantic: EventSemantic) -> i32 {
    if semantic == EventSemantic::Positive {
        return 1;
    }
    if matches!(semantic, EventSemantic::Negative | EventSemantic::Hostility) {
        return -1;
    }
    0
}

fn structural_direction(kind: PublicMarketSignalKindV1) -> i32 {
    if matches!(
        kind,
        PublicMarketSignalKindV1::ColonyEstablished
            | PublicMarketSignalKindV1::MarketUpgraded
            | PublicMarketSignalKindV1::IndustryOnline
            | PublicMarketSignalKindV1::IndustryUpgraded
            | PublicMarketSignalKindV1::StationAdded
            | PublicMarketSignalKindV1::GatewayOpened
            | PublicMarketSignalKindV1::TerraformingCompleted
    ) {
        return 1;
    }
    if matches!(
        kind,
        PublicMarketSignalKindV1::ColonyLost
            | PublicMarketSignalKindV1::MarketDowngraded
            | PublicMarketSignalKindV1::IndustryDisruption
            | PublicMarketSignalKindV1::IndustryOffline
            | PublicMarketSignalKindV1::StationRemoved
    ) {
        return -1;
    }
    0
}

fn event_expiry(kind: PublicMarketSignalKindV1) -> i32 {
    if matches!(
        kind,
        PublicMarketSignalKindV1::CampaignEvent | PublicMarketSignalKindV1::FactionHostility
    ) {
        4
    } else {
        10
    }
}

fn structural_kind(event_type: &str) -> Option<PublicMarketSignalKindV1> {
    let value = event_type.to_ascii_lowercase();
    if contains_any(
        &value,
        &["colony_established", "colony_founded", "market_founded"],
    ) {
        return Some(PublicMarketSignalKindV1::ColonyEstablished);
    }
    if contains_any(&value, &["colony_lost", "colony_abandoned", "market_lost"]) {
        return Some(PublicMarketSignalKindV1::ColonyLost);
    }
    if contains_any(&value, &["market_upgraded", "market_upgrade"]) {
        return Some(PublicMarketSignalKindV1::MarketUpgraded);
    }
    if contains_any(&value, &["market_downgraded", "market_downgrade"]) {
        return Some(PublicMarketSignalKindV1::MarketDowngraded);
    }
    if contains_any(&value, &["industry_online", "industry_started"]) {
        return Some(PublicMarketSignalKindV1::IndustryOnline);
    }
    if contains_any(&value, &["industry_disruption", "industry_disrupted"]) {
        return Some(PublicMarketSignalKindV1::IndustryDisruption);
    }
    if contains_any(&value, &["industry_offline", "industry_removed"]) {
        return Some(PublicMarketSignalKindV1::IndustryOffline);
    }
    if contains_any(&value, &["station_added", "station_opened"]) {
        return Some(PublicMarketSignalKindV1::StationAdded);
    }
    if contains_any(&value, &["station_removed", "station_lost"]) {
        return Some(PublicMarketSignalKindV1::StationRemoved);
    }
    if contains_any(&value, &["gateway_opened", "gateway_open"]) {
        return Some(PublicMarketSignalKindV1::GatewayOpened);
    }
    if contains_any(&value, &["terraforming_completed", "terraform_complete"]) {
        return Some(PublicMarketSignalKindV1::TerraformingCompleted);
    }
    None
}

fn classify_event(event_type: &str) -> EventSemantic {
    let value = event_type.to_ascii_lowercase();
    if contains_any(
        &value,
        &[
            "hostility",
            "war",
            "blockade",
            "attack",
            "bombard",
            "raid",
            "interdiction",
            "conflict",
            "invasion",
        ],
    ) {
        return EventSemantic::Hostility;
    }
    if contains_any(
        &value,
        &[
            "shortage",
            "famine",
            "disrupt",
            "unrest",
            "crisis",
            "collapse",
            "failure",
            "disaster",
            "revolt",
            "emergency",
            "lost",
            "loss",
            "suspend",
            "shutdown",
            "strike",
        ],
    ) {
        return EventSemantic::Negative;
    }
    if contains_any(
        &value,
        &[
            "relief",
            "recover",
            "recovery",
            "restore",
            "peace",
            "ceasefire",
            "aid",
            "boom",
            "upgrade",
            "open",
            "established",
            "stabilized",
            "repair",
        ],
    ) {
        return EventSemantic::Positive;
    }
    EventSemantic::AttentionOnly
}

fn market_wide_event_semantic(event_type: &str) -> EventSemantic {
    if event_type.eq_ignore_ascii_case("faction_hostility") {
        EventSemantic::Hostility
    } else {
        EventSemantic::AttentionOnly
    }
}

fn condition_semantic(condition_id: &str) -> ConditionSemantic {
    let value = condition_id.to_ascii_lowercase();
    if matches!(
        value.as_str(),
        "recent_unrest"
            | "blockaded"
            | "shipping_disruption"
            | "event_trade_disruption"
            | "hostile_activity"
    ) {
        return ConditionSemantic::MarketNegative;
    }
    if value == "event_food_shortage" {
        return ConditionSemantic::Shortage;
    }
    if value == "piracy_respite" {
        return ConditionSemantic::MarketPositive;
    }
    if matches!(
        value.as_str(),
        "event_smuggling" | "organized_crime" | "event_bounty"
    ) {
        return ConditionSemantic::Attention;
    }
    ConditionSemantic::Unknown
}

fn matching_price_update<'a>(
    event: &'a PublicMarketEventInputV1,
    raw_commodity_id: &str,
    namespaced_commodity_id: &str,
) -> Option<&'a PublicMarketPriceUpdateInputV1> {
    event.price_updates.iter().find(|update| {
        let update_id = normalize_stable_id(&update.commodity_id);
        update_id == raw_commodity_id || update_id == namespaced_commodity_id
    })
}

fn price_update_direction(
    _role: EconomySectorRoleV1,
    industry: &PublicMarketIndustryInputV1,
    commodity_id: &str,
    state: PublicPriceUpdateStateV1,
) -> i32 {
    match state {
        PublicPriceUpdateStateV1::Expensive => {
            exposure_direction(_role, industry, commodity_id, true)
        }
        PublicPriceUpdateStateV1::Cheap => exposure_direction(_role, industry, commodity_id, false),
        PublicPriceUpdateStateV1::Normal | PublicPriceUpdateStateV1::Unknown => 0,
    }
}

fn namespaced_commodity_id(commodity: &PublicMarketCommodityInputV1) -> String {
    let commodity_id = normalize_stable_id(&commodity.id);
    let source_mod_id = normalize_stable_id(&commodity.source_mod_id);
    if commodity_id.is_empty() || source_mod_id.is_empty() || source_mod_id == "unknown" {
        return commodity_id;
    }
    let joined = format!("{source_mod_id}:{commodity_id}");
    if joined.encode_utf16().count() <= 96 {
        return joined;
    }
    stable_source_id(
        "commodity-namespace",
        &source_mod_id,
        &commodity_id,
        Some(&commodity_id),
    )
}

fn resolve_commodity<'a>(
    market: &'a PublicMarketObservationInputV1,
    normalized_commodity_id: &str,
) -> Option<ResolvedCommodity<'a>> {
    let mut candidates = BTreeMap::new();
    for commodity in &market.commodities {
        let raw_id = normalize_stable_id(&commodity.id);
        let namespaced_id = namespaced_commodity_id(commodity);
        if raw_id == normalized_commodity_id || namespaced_id == normalized_commodity_id {
            candidates.insert(
                namespaced_id.clone(),
                ResolvedCommodity {
                    raw_id,
                    namespaced_id,
                    commodity,
                },
            );
        }
    }
    if candidates.len() == 1 {
        candidates.into_values().next()
    } else {
        None
    }
}

fn normalize_commodity(value: Option<&str>) -> Option<String> {
    let value = value?;
    let normalized = normalize_stable_id(value);
    if normalized.is_empty() {
        None
    } else {
        Some(normalized)
    }
}

fn normalize_stable_id(value: &str) -> String {
    let normalized = java_trim(value).to_lowercase();
    if normalized.is_empty() || normalized.encode_utf16().count() > 96 {
        return String::new();
    }
    let mut bytes = normalized.bytes();
    let Some(first) = bytes.next() else {
        return String::new();
    };
    if !first.is_ascii_lowercase()
        || !bytes.all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'_' | b'.' | b':' | b'-')
        })
    {
        return String::new();
    }
    normalized
}

fn canonical_market_identity(value: &str) -> String {
    let trimmed = java_trim(value);
    if trimmed.is_empty() {
        return String::new();
    }
    let normalized = trimmed.to_ascii_lowercase();
    // 已规范化的市场身份再次进入信号链路时必须保持幂等；大写稳定键仅统一为小写。
    if is_encoded_market_identity(&normalized) {
        return normalized;
    }
    if !normalized.starts_with(STABLE_MARKET_PREFIX) && is_stable_market_identifier(&normalized) {
        return normalized;
    }
    let mut hasher = Sha256::new();
    hasher.update(STABLE_MARKET_HASH_DOMAIN);
    hasher.update([0_u8]);
    hasher.update(trimmed.as_bytes());
    format!("{STABLE_MARKET_PREFIX}{}", lower_hex(&hasher.finalize()))
}

fn is_encoded_market_identity(value: &str) -> bool {
    value.len() == STABLE_MARKET_PREFIX.len().saturating_add(64)
        && value.starts_with(STABLE_MARKET_PREFIX)
        && value.as_bytes()[STABLE_MARKET_PREFIX.len()..]
            .iter()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(byte))
}

fn is_stable_market_identifier(value: &str) -> bool {
    let bytes = value.as_bytes();
    if bytes.is_empty() || bytes.len() > STABLE_MARKET_MAX_LENGTH {
        return false;
    }
    let first = bytes[0];
    first.is_ascii_lowercase()
        && bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'_' | b'.' | b':' | b'-')
        })
}

fn java_trim(value: &str) -> &str {
    let mut start = 0;
    for (index, character) in value.char_indices() {
        if u32::from(character) <= 0x20 {
            start = index.saturating_add(character.len_utf8());
        } else {
            break;
        }
    }
    let mut end = value.len();
    while end > start {
        let Some(character) = value[start..end].chars().next_back() else {
            break;
        };
        if u32::from(character) <= 0x20 {
            end = end.saturating_sub(character.len_utf8());
        } else {
            break;
        }
    }
    &value[start..end]
}

fn contains_any(value: &str, needles: &[&str]) -> bool {
    needles.iter().any(|needle| value.contains(needle))
}

fn clamp_bps(value: i64) -> i64 {
    value.clamp(RATE_PPM_MIN, RATE_PPM_MAX)
}

fn clamp_ppm(value: i64) -> i64 {
    value.clamp(RATE_PPM_MIN, RATE_PPM_MAX)
}

fn clamp_unit(value: i64) -> i64 {
    value.clamp(0, RATE_UNIT_MAX)
}

/// 返回结构化公开事件在给定市场与商品作用域下生成的规范信号来源 ID。
///
/// <p>历史新闻归档拿到的是信号层的 `sourceId`，而原始事件事实只保存事件实例、市场和商品。
/// 该函数供信号生成与新闻归档共用同一稳定 ID 公式，避免在两个模块各复制一份哈希域或字段顺序。
pub fn public_event_signal_source_id(
    event_id: &str,
    market_id: &str,
    related_commodity_id: Option<&str>,
) -> String {
    stable_source_id("event", event_id, market_id, related_commodity_id)
}

fn stable_source_id(
    domain: &str,
    evidence_hash: &str,
    market_id: &str,
    commodity_id: Option<&str>,
) -> String {
    let canonical_market_id = canonical_market_identity(market_id);
    let mut digest = Sha256::new();
    for value in [
        "SXB_PUBLIC_SIGNAL_SOURCE_V1",
        domain,
        evidence_hash,
        canonical_market_id.as_str(),
        commodity_id.unwrap_or(""),
    ] {
        let bytes = value.as_bytes();
        let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
        digest.update(length.to_be_bytes());
        digest.update(bytes);
    }
    let hash = lower_hex(&digest.finalize());
    if hash
        .as_bytes()
        .first()
        .is_some_and(|byte| (b'a'..=b'f').contains(byte))
    {
        hash
    } else {
        format!("sxb.{hash}")
    }
}

fn public_signal_hash(signal: &SignalDraft) -> Result<String, PublicMarketSignalSourcesErrorV1> {
    let expires = u32::try_from(signal.expires_after_days)
        .map_err(|_| PublicMarketSignalSourcesErrorV1::OutputHash)?;
    shared_public_signal_hash(&PublicSignalHashFieldsV1 {
        kind: signal.kind.as_str(),
        source_id: &signal.source_id,
        source_day: signal.source_day,
        market_id: &signal.market_id,
        faction_id: &signal.faction_id,
        related_commodity_id: signal.related_commodity_id.as_deref(),
        attention_delta_ppm: signal.attention_delta_ppm,
        pressure_delta_bps: signal.pressure_delta_bps,
        faction_activation_ppm: signal.faction_activation_ppm,
        liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
        source_weight_ppm: signal.source_weight_ppm,
        capacity_loss_ppm: None,
        output_loss_ppm: None,
        route_disruption_ppm: None,
        market_access_loss_ppm: None,
        expected_damage_bps: None,
        war_intensity_ppm: None,
        expires_after_days: expires,
    })
    .map_err(|_| PublicMarketSignalSourcesErrorV1::OutputHash)
}

fn public_signal_batch_hash(
    instrument_id: &str,
    signals: &[PublicMarketSignalOutputV1],
) -> Result<String, PublicMarketSignalSourcesErrorV1> {
    let source_hashes = signals
        .iter()
        .map(|signal| signal.source_hash.as_str())
        .collect::<Vec<_>>();
    shared_public_signal_batch_hash(instrument_id, &source_hashes)
        .map_err(|_| PublicMarketSignalSourcesErrorV1::OutputHash)
}

fn java_string_cmp(left: &str, right: &str) -> Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

fn is_canonical_identifier(value: &str, maximum_length: usize) -> bool {
    let bytes = value.as_bytes();
    if bytes.is_empty() || value.encode_utf16().count() > maximum_length {
        return false;
    }
    let Some(first) = bytes.first() else {
        return false;
    };
    first.is_ascii_lowercase()
        && bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'_' | b'.' | b':' | b'-')
        })
}

fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        output.push(char::from(HEX[usize::from(byte >> 4)]));
        output.push(char::from(HEX[usize::from(byte & 0x0f)]));
    }
    output
}

#[cfg(test)]
mod tests {
    use super::*;

    const FACTION: &str = "hegemony";
    const DAY: i64 = 10;

    #[derive(Clone)]
    struct CommodityFixture {
        id: &'static str,
        source_mod_id: &'static str,
        deficit: i32,
        excess: i32,
    }

    #[derive(Clone)]
    struct MarketFixture {
        market_id: &'static str,
        commodities: Vec<CommodityFixture>,
        conditions: Vec<PublicMarketConditionInputV1>,
        stability_milli: Option<i64>,
        net_income_minor_units: Option<i64>,
    }

    fn market(market_id: &'static str, commodities: Vec<CommodityFixture>) -> MarketFixture {
        MarketFixture {
            market_id,
            commodities,
            conditions: Vec::new(),
            stability_milli: Some(8_000),
            net_income_minor_units: Some(1_000),
        }
    }

    fn commodity(
        id: &'static str,
        source_mod_id: &'static str,
        deficit: i32,
        excess: i32,
    ) -> CommodityFixture {
        CommodityFixture {
            id,
            source_mod_id,
            deficit,
            excess,
        }
    }

    fn condition(
        condition_id: &str,
        instance_id: &str,
        related: &[&str],
    ) -> PublicMarketConditionInputV1 {
        PublicMarketConditionInputV1 {
            condition_id: condition_id.to_owned(),
            instance_id: instance_id.to_owned(),
            source_hash: "a".repeat(64),
            related_commodity_ids: related.iter().map(|value| (*value).to_owned()).collect(),
        }
    }

    fn fixture(markets: Vec<MarketFixture>, disrupted: bool) -> PublicMarketSignalSourcesRequestV1 {
        fixture_with_options(markets, disrupted, Some(100), None)
    }

    fn fixture_with_options(
        markets: Vec<MarketFixture>,
        disrupted: bool,
        income: Option<i64>,
        instrument_id: Option<&str>,
    ) -> PublicMarketSignalSourcesRequestV1 {
        let mut observations = Vec::new();
        let mut classifications = Vec::new();
        let mut sources = Vec::new();
        for (index, market) in markets.into_iter().enumerate() {
            let classification_hash = format!("{index:064x}");
            classifications.push(Some(PublicMarketClassificationInputV1 {
                classification_hash: classification_hash.clone(),
                market_id: market.market_id.to_owned(),
                industry_id: "heavy-industry".to_owned(),
            }));
            sources.push(PublicMarketCompanySourceInputV1 {
                market_id: market.market_id.to_owned(),
                classification_hash,
            });
            observations.push(Some(PublicMarketObservationInputV1 {
                market_id: market.market_id.to_owned(),
                faction_id: FACTION.to_owned(),
                stability_milli: market.stability_milli,
                net_income_minor_units: market.net_income_minor_units,
                industries: vec![Some(PublicMarketIndustryInputV1 {
                    id: "heavy-industry".to_owned(),
                    functional: !disrupted,
                    disrupted,
                    building: false,
                    upgrading: false,
                    disrupted_days_milli: Some(if disrupted { 1_000 } else { 0 }),
                    supply_commodity_ids: vec!["ore".to_owned()],
                    demand_commodity_ids: Vec::new(),
                })],
                commodities: market
                    .commodities
                    .into_iter()
                    .map(|commodity| PublicMarketCommodityInputV1 {
                        id: commodity.id.to_owned(),
                        source_mod_id: commodity.source_mod_id.to_owned(),
                        deficit_units: commodity.deficit,
                        excess_units: commodity.excess,
                    })
                    .collect(),
                conditions: market.conditions,
            }));
        }
        let (income_known_sum_minor_units, income_present_source_count) = match income {
            Some(value) => (value, 1),
            None => (0, 0),
        };
        PublicMarketSignalSourcesRequestV1 {
            current_day: DAY,
            markets: observations,
            classifications,
            companies: vec![PublicMarketCompanyInputV1 {
                company_id: if instrument_id.is_some() {
                    "5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f".to_owned()
                } else {
                    "company-a".to_owned()
                },
                faction_id: FACTION.to_owned(),
                instrument_id: instrument_id.unwrap_or("equity:a").to_owned(),
                role: EconomySectorRoleV1::Manufacturing,
                income_known_sum_minor_units,
                income_source_count: 1,
                income_present_source_count,
                sources,
            }],
            events: Vec::new(),
        }
    }

    fn event(
        event_type: &str,
        event_id: &str,
        market_id: &str,
        commodity_id: &str,
    ) -> PublicMarketEventInputV1 {
        PublicMarketEventInputV1 {
            event_type: event_type.to_owned(),
            event_id: event_id.to_owned(),
            source_hash: "1".repeat(64),
            market_id: market_id.to_owned(),
            faction_id: FACTION.to_owned(),
            related_commodity_ids: if commodity_id.is_empty() {
                Vec::new()
            } else {
                vec![commodity_id.to_owned()]
            },
            price_updates: Vec::new(),
        }
    }

    fn priced_event(
        event_type: &str,
        event_id: &str,
        commodity_id: &str,
        state: PublicPriceUpdateStateV1,
    ) -> PublicMarketEventInputV1 {
        let mut value = event(event_type, event_id, "market-a", commodity_id);
        value.price_updates = vec![PublicMarketPriceUpdateInputV1 {
            commodity_id: commodity_id.to_owned(),
            state,
        }];
        value
    }

    fn exposure_aggregation_request(
        supplier_count: usize,
        demander_count: usize,
    ) -> PublicMarketSignalSourcesRequestV1 {
        let industry = |id: &str, supply: &[&str], demand: &[&str]| PublicMarketIndustryInputV1 {
            id: id.to_owned(),
            functional: true,
            disrupted: false,
            building: false,
            upgrading: false,
            disrupted_days_milli: Some(0),
            supply_commodity_ids: supply.iter().map(|value| (*value).to_owned()).collect(),
            demand_commodity_ids: demand.iter().map(|value| (*value).to_owned()).collect(),
        };
        let mut sources = Vec::new();
        for _ in 0..supplier_count {
            sources.push(PublicMarketCompanySourceInputV1 {
                market_id: "market-a".to_owned(),
                classification_hash: "1".repeat(64),
            });
        }
        for _ in 0..demander_count {
            sources.push(PublicMarketCompanySourceInputV1 {
                market_id: "market-a".to_owned(),
                classification_hash: "2".repeat(64),
            });
        }
        PublicMarketSignalSourcesRequestV1 {
            current_day: DAY,
            markets: vec![Some(PublicMarketObservationInputV1 {
                market_id: "market-a".to_owned(),
                faction_id: FACTION.to_owned(),
                stability_milli: Some(8_000),
                net_income_minor_units: Some(1_000),
                industries: vec![
                    Some(industry("industry-supplier", &["ore"], &[])),
                    Some(industry("industry-demander", &[], &["ore"])),
                ],
                commodities: vec![PublicMarketCommodityInputV1 {
                    id: "ore".to_owned(),
                    source_mod_id: "mod-a".to_owned(),
                    deficit_units: 2,
                    excess_units: 0,
                }],
                conditions: Vec::new(),
            })],
            classifications: vec![
                Some(PublicMarketClassificationInputV1 {
                    classification_hash: "1".repeat(64),
                    market_id: "market-a".to_owned(),
                    industry_id: "industry-supplier".to_owned(),
                }),
                Some(PublicMarketClassificationInputV1 {
                    classification_hash: "2".repeat(64),
                    market_id: "market-a".to_owned(),
                    industry_id: "industry-demander".to_owned(),
                }),
            ],
            companies: vec![PublicMarketCompanyInputV1 {
                company_id: "company-a".to_owned(),
                faction_id: FACTION.to_owned(),
                instrument_id: "equity:a".to_owned(),
                role: EconomySectorRoleV1::Manufacturing,
                income_known_sum_minor_units: 0,
                income_source_count: 1,
                income_present_source_count: 1,
                sources,
            }],
            events: Vec::new(),
        }
    }

    fn adapt_for_test(
        request: &PublicMarketSignalSourcesRequestV1,
    ) -> Vec<PublicMarketSignalBatchOutputV1> {
        let result = adapt_public_market_signal_sources(request);
        assert!(
            result.is_ok(),
            "public signal adaptation failed: {result:?}"
        );
        result.unwrap_or_default()
    }

    fn only_batch(request: &PublicMarketSignalSourcesRequestV1) -> PublicMarketSignalBatchOutputV1 {
        let mut batches = adapt_for_test(request);
        assert_eq!(batches.len(), 1);
        batches.remove(0)
    }

    #[test]
    fn matches_frozen_cross_language_source_and_batch_vectors() {
        let instrument = "eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410";
        let commodity_request = fixture_with_options(
            vec![market("market-a", vec![commodity("ore", "mod-a", 2, 0)])],
            false,
            Some(100),
            Some(instrument),
        );
        let commodity_batch = only_batch(&commodity_request);
        let commodity_signal = &commodity_batch.signals[0];
        assert_eq!(
            commodity_signal.source_id,
            "sxb.27779765889c78b6e5ac8c7e58291d7d776c60506540801f25c85d3d2aa33c50"
        );
        assert_eq!(
            commodity_signal.source_hash,
            "6e58aa112343bd99385ef1aae19837f36269449780a7b512462ba3db18a3e4bb"
        );
        assert_eq!(
            commodity_batch.batch_hash,
            "660c4ae46cfce882b8be15b8dffe7cadb05278678d0c447efda7f699ccdba549"
        );

        let industry_request = fixture_with_options(
            vec![market("market-a", vec![commodity("ore", "mod-a", 2, 0)])],
            true,
            Some(100),
            Some(instrument),
        );
        let industry_batch = only_batch(&industry_request);
        assert_eq!(
            industry_batch.signals[0].source_id,
            "ed44fe6394e693a2f6593d2bced846276d463cab50748f6179d152d1889a0ec5"
        );
        assert_eq!(
            industry_batch.signals[0].source_hash,
            "0e9253a903af13d6b71bb05ea87be8da9b3516e59b44f667a7dbb349789ff432"
        );
        assert_eq!(industry_batch.signals[0].pressure_delta_bps, -45_000);
        assert_eq!(industry_batch.signals[0].attention_delta_ppm, 300_000);
        assert_eq!(industry_batch.signals[0].liquidity_reduction_ppm, 180_000);
        assert_eq!(industry_batch.signals[0].source_weight_ppm, 900_000);
        assert_eq!(industry_batch.signals[0].expires_after_days, 5);
        assert_eq!(
            industry_batch.batch_hash,
            "be8dd35e9cf6670f32f4db45b6f9e5ebd724a2b08448f3590f8149fed0a73c55"
        );

        let mut condition_market = market("market-a", vec![commodity("ore", "mod-a", 0, 0)]);
        condition_market.conditions = vec![condition("recent_unrest", "unrest-a", &[])];
        let condition_request =
            fixture_with_options(vec![condition_market], false, Some(100), Some(instrument));
        let condition_signal = &only_batch(&condition_request).signals[0];
        assert_eq!(
            condition_signal.source_id,
            "sxb.condition.sxb.94ec8ae00391000423794a02452c2d52068ab6744c1939f31e9a322e4b0efdc5"
        );
        assert_eq!(
            condition_signal.source_hash,
            "5d5b8d74dc48d4fa9d964d0ba3b8ef8b40d3fa641e5bde5ec317d4bf6bbb13d9"
        );

        let mut event_request = fixture_with_options(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
            Some(100),
            Some(instrument),
        );
        let mut event = event("catastrophic_failure", "event-price", "market-a", "ore");
        event.price_updates = vec![PublicMarketPriceUpdateInputV1 {
            commodity_id: "ore".to_owned(),
            state: PublicPriceUpdateStateV1::Expensive,
        }];
        event_request.events = vec![event];
        let event_batch = only_batch(&event_request);
        assert_eq!(
            event_batch.signals[0].source_id,
            "b9a91accf15ca12de183c695da743b055758528bb17656086b1dd26789b40a03"
        );
        assert_eq!(
            event_batch.signals[0].source_hash,
            "e6de4c2a62075c0a21f2ff6107a04d386e627a736184c2eaada851f63d62fc34"
        );
        assert_eq!(
            event_batch.batch_hash,
            "a7642d2cfbdb4a37c1fe16a6a02b3cacf5a42c34bae3984752132748c4bd6daa"
        );
    }

    #[test]
    fn one_event_across_two_markets_produces_distinct_per_market_signals() {
        let mut request = fixture(
            vec![
                market("market-a", vec![commodity("ore", "vanilla", 2, 0)]),
                market("market-b", vec![commodity("ore", "vanilla", 2, 0)]),
            ],
            false,
        );
        request.events = vec![
            event("industry_disruption", "event-a", "market-a", "ore"),
            event("industry_disruption", "event-a", "market-b", "ore"),
        ];
        let batch = only_batch(&request);
        assert_eq!(batch.signals.len(), 2);
        let markets: BTreeSet<&str> = batch
            .signals
            .iter()
            .map(|signal| signal.market_id.as_str())
            .collect();
        assert_eq!(markets, BTreeSet::from(["market-a", "market-b"]));
        assert_ne!(batch.signals[0].source_id, batch.signals[1].source_id);
        assert!(batch
            .signals
            .iter()
            .all(|signal| signal.kind == PublicMarketSignalKindV1::IndustryDisruption));
    }

    #[test]
    fn disrupted_industry_suppresses_duplicate_event_and_commodity_gap() {
        let mut request = fixture(
            vec![market("market-a", vec![commodity("ore", "vanilla", 2, 0)])],
            true,
        );
        request.events = vec![event("industry_disruption", "event-a", "market-a", "ore")];
        let batch = only_batch(&request);
        assert_eq!(batch.signals.len(), 1);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::IndustryDisruption
        );

        request.events.clear();
        let industry_only = only_batch(&request);
        assert_eq!(
            industry_only.signals[0].source_id,
            batch.signals[0].source_id
        );
    }

    #[test]
    fn conditions_and_events_follow_priority_and_source_hash_tie_breaks() {
        let mut market_fixture = market("market-a", vec![commodity("ore", "vanilla", 0, 0)]);
        let mut first = condition("recent_unrest", "unrest-b", &[]);
        first.source_hash = "b".repeat(64);
        let mut second = condition("recent_unrest", "unrest-a", &[]);
        second.source_hash = "a".repeat(64);
        market_fixture.conditions = vec![first, second];
        let request = fixture(vec![market_fixture], false);
        let batch = only_batch(&request);
        assert_eq!(batch.signals.len(), 1);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::MarketStress
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, -20_000);
        assert_eq!(batch.signals[0].attention_delta_ppm, 320_000);
        assert_eq!(batch.signals[0].liquidity_reduction_ppm, 160_000);
        assert_eq!(batch.signals[0].source_weight_ppm, 850_000);
        assert_eq!(batch.signals[0].expires_after_days, 5);
        assert_eq!(
            batch.signals[0].source_id,
            condition_signal_source_id("market-a", "unrest-a", None)
        );

        let mut attention_market = market("market-a", vec![commodity("ore", "vanilla", 0, 0)]);
        attention_market.conditions =
            vec![condition("unknown_mod_condition", "attention-a", &["ore"])];
        let mut attention_request = fixture(vec![attention_market], false);
        let mut negative_event = event("catastrophic_failure", "event-negative", "market-a", "ore");
        negative_event.price_updates = vec![PublicMarketPriceUpdateInputV1 {
            commodity_id: "ore".to_owned(),
            state: PublicPriceUpdateStateV1::Expensive,
        }];
        attention_request.events = vec![negative_event];
        let batch = only_batch(&attention_request);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::CommodityDeficit
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, 25_000);
        assert_eq!(batch.signals[0].liquidity_reduction_ppm, 80_000);
        assert_eq!(batch.signals[0].source_weight_ppm, 780_000);
    }

    #[test]
    fn price_update_and_event_keywords_preserve_direction_rules() {
        let mut request = fixture(
            vec![market("market-a", vec![commodity("ore", "vanilla", 0, 0)])],
            false,
        );
        request.events = vec![event(
            "catastrophic_failure",
            "event-no-target",
            "market-a",
            "",
        )];
        let batch = only_batch(&request);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::CampaignEvent
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, 0);
        assert_eq!(batch.signals[0].attention_delta_ppm, 180_000);
        assert_eq!(batch.signals[0].expires_after_days, 4);

        let mut normal_request = fixture(
            vec![market("market-a", vec![commodity("ore", "vanilla", 0, 0)])],
            false,
        );
        let mut normal_event = event("catastrophic_failure", "event-normal", "market-a", "ore");
        normal_event.price_updates = vec![PublicMarketPriceUpdateInputV1 {
            commodity_id: "ore".to_owned(),
            state: PublicPriceUpdateStateV1::Normal,
        }];
        normal_request.events = vec![normal_event];
        let normal_batch = only_batch(&normal_request);
        assert_eq!(
            normal_batch.signals[0].kind,
            PublicMarketSignalKindV1::CampaignEvent
        );
        assert_eq!(normal_batch.signals[0].pressure_delta_bps, 0);
        assert_eq!(normal_batch.signals[0].source_weight_ppm, 780_000);

        let mut hostility_request = fixture(
            vec![market("market-a", vec![commodity("ore", "vanilla", 0, 0)])],
            false,
        );
        let mut hostility = event("faction_hostility", "event-war", "", "");
        hostility.faction_id = FACTION.to_owned();
        hostility_request.events = vec![hostility];
        let hostility_batch = only_batch(&hostility_request);
        assert_eq!(
            hostility_batch.signals[0].kind,
            PublicMarketSignalKindV1::FactionHostility
        );
        assert_eq!(hostility_batch.signals[0].pressure_delta_bps, 35_000);
        assert_eq!(hostility_batch.signals[0].faction_activation_ppm, 240_000);
        assert_eq!(hostility_batch.signals[0].liquidity_reduction_ppm, 120_000);
        assert_eq!(hostility_batch.signals[0].expires_after_days, 4);
    }

    #[test]
    fn commodity_namespaces_ambiguous_events_and_source_identity_are_stable() {
        let request = fixture(
            vec![market(
                "market-a",
                vec![
                    commodity("ore", "mod-a", 2, 0),
                    commodity("ore", "mod-b", 3, 0),
                ],
            )],
            false,
        );
        let batch = only_batch(&request);
        let commodity_ids: BTreeSet<String> = batch
            .signals
            .iter()
            .filter_map(|signal| signal.related_commodity_id.clone())
            .collect();
        assert_eq!(
            commodity_ids,
            BTreeSet::from(["mod-a:ore".to_owned(), "mod-b:ore".to_owned()])
        );
        assert_ne!(batch.signals[0].source_id, batch.signals[1].source_id);

        let first_request = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 1, 0)])],
            false,
        );
        let second_request = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 7, 0)])],
            false,
        );
        let first = only_batch(&first_request);
        let second = only_batch(&second_request);
        assert_eq!(first.signals[0].source_id, second.signals[0].source_id);
        assert_eq!(first.signals[0].source_hash, second.signals[0].source_hash);

        let mut ambiguous = fixture(
            vec![market(
                "market-a",
                vec![
                    commodity("ore", "mod-a", 0, 0),
                    commodity("ore", "mod-b", 0, 0),
                ],
            )],
            false,
        );
        ambiguous.events = vec![event("industry_disruption", "event-a", "market-a", "ore")];
        assert!(adapt_for_test(&ambiguous).is_empty());

        let mut namespaced = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        namespaced.events = vec![event(
            "industry_disruption",
            "event-a",
            "market-a",
            "mod-a:ore",
        )];
        let batch = only_batch(&namespaced);
        assert_eq!(
            batch.signals[0].related_commodity_id.as_deref(),
            Some("mod-a:ore")
        );
    }

    #[test]
    fn market_stress_and_commodity_pressure_use_documented_thresholds() {
        let mut stressed_market = market("market-a", vec![commodity("ore", "vanilla", 2, 0)]);
        stressed_market.stability_milli = Some(4_999);
        let batch = only_batch(&fixture(vec![stressed_market], false));
        assert_eq!(batch.signals.len(), 1);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::MarketStress
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, -20_000);
        assert_eq!(batch.signals[0].liquidity_reduction_ppm, 150_000);
        assert_eq!(batch.signals[0].expires_after_days, 3);

        let mut income_stressed = market("market-a", Vec::new());
        income_stressed.net_income_minor_units = Some(-1);
        let batch = only_batch(&fixture(vec![income_stressed], false));
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::MarketStress
        );

        let excess = only_batch(&fixture(
            vec![market("market-a", vec![commodity("ore", "vanilla", 0, 2)])],
            false,
        ));
        assert_eq!(
            excess.signals[0].kind,
            PublicMarketSignalKindV1::CommodityExcess
        );
        assert_eq!(excess.signals[0].pressure_delta_bps, -25_000);
        assert_eq!(excess.signals[0].attention_delta_ppm, 180_000);
        assert_eq!(excess.signals[0].source_weight_ppm, 780_000);
        assert_eq!(excess.signals[0].expires_after_days, 2);
    }

    #[test]
    fn company_income_fallback_requires_complete_negative_income_and_first_market() {
        let empty_projection = fixture_with_options(
            vec![
                market("market-missing", Vec::new()),
                market("market-b", Vec::new()),
            ],
            false,
            None,
            None,
        );
        assert!(adapt_for_test(&empty_projection).is_empty());

        let mut missing_first =
            fixture_with_options(vec![market("market-b", Vec::new())], false, Some(-1), None);
        missing_first.companies[0].sources.insert(
            0,
            PublicMarketCompanySourceInputV1 {
                market_id: "market-missing".to_owned(),
                classification_hash: "f".repeat(64),
            },
        );
        let batch = only_batch(&missing_first);
        assert_eq!(batch.signals.len(), 1);
        assert_eq!(batch.signals[0].market_id, "market-b");
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::MarketStress
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, -20_000);
        assert_eq!(batch.signals[0].attention_delta_ppm, 200_000);
        assert_eq!(batch.signals[0].expires_after_days, 3);

        let positive =
            fixture_with_options(vec![market("market-b", Vec::new())], false, Some(0), None);
        assert!(adapt_for_test(&positive).is_empty());
    }

    #[test]
    fn shortfall_and_recovery_conditions_keep_policy_constants() {
        let mut shortage_market = market("market-a", vec![commodity("ore", "vanilla", 0, 0)]);
        shortage_market.conditions = vec![condition("event_food_shortage", "food-a", &["ore"])];
        let shortage = only_batch(&fixture(vec![shortage_market], false));
        assert_eq!(
            shortage.signals[0].kind,
            PublicMarketSignalKindV1::CommodityDeficit
        );
        assert_eq!(shortage.signals[0].pressure_delta_bps, 25_000);
        assert_eq!(shortage.signals[0].liquidity_reduction_ppm, 160_000);

        let mut recovery_market = market("market-a", Vec::new());
        recovery_market.conditions = vec![condition("piracy_respite", "relief-a", &[])];
        let recovery = only_batch(&fixture(vec![recovery_market], false));
        assert_eq!(
            recovery.signals[0].kind,
            PublicMarketSignalKindV1::MarketRecovery
        );
        assert_eq!(recovery.signals[0].pressure_delta_bps, 20_000);
    }

    #[test]
    fn primary_condition_outranks_priced_event_and_event_tie_uses_source_hash() {
        let mut condition_market = market("market-a", vec![commodity("ore", "mod-a", 0, 0)]);
        condition_market.conditions = vec![condition("recent_unrest", "unrest-a", &[])];
        let mut condition_request = fixture(vec![condition_market], false);
        condition_request.events = vec![priced_event(
            "catastrophic_failure",
            "event-price",
            "ore",
            PublicPriceUpdateStateV1::Expensive,
        )];
        let condition_batch = only_batch(&condition_request);
        assert_eq!(
            condition_batch.signals[0].kind,
            PublicMarketSignalKindV1::MarketStress
        );
        assert_eq!(
            condition_batch.signals[0].source_id,
            condition_signal_source_id("market-a", "unrest-a", None)
        );

        let mut event_request = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        let mut high = priced_event(
            "catastrophic_failure",
            "event-high",
            "ore",
            PublicPriceUpdateStateV1::Expensive,
        );
        high.source_hash = "f".repeat(64);
        let mut low = priced_event(
            "catastrophic_failure",
            "event-low",
            "ore",
            PublicPriceUpdateStateV1::Expensive,
        );
        low.source_hash = "0".repeat(64);
        event_request.events = vec![high, low];
        let event_batch = only_batch(&event_request);
        assert_eq!(
            event_batch.signals[0].source_id,
            stable_source_id("event", "event-low", "market-a", Some("mod-a:ore"))
        );
    }

    #[test]
    fn structural_and_price_events_keep_kind_pressure_and_window_constants() {
        let mut request = fixture(vec![market("market-a", Vec::new())], false);
        request.events = vec![event("industry_online", "event-online", "market-a", "")];
        let batch = only_batch(&request);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::IndustryOnline
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, -35_000);
        assert_eq!(batch.signals[0].attention_delta_ppm, 280_000);
        assert_eq!(batch.signals[0].liquidity_reduction_ppm, 0);
        assert_eq!(batch.signals[0].source_weight_ppm, 720_000);
        assert_eq!(batch.signals[0].expires_after_days, 10);

        let mut cheap_request = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        cheap_request.events = vec![priced_event(
            "catastrophic_failure",
            "event-cheap",
            "ore",
            PublicPriceUpdateStateV1::Cheap,
        )];
        let cheap = only_batch(&cheap_request);
        assert_eq!(
            cheap.signals[0].kind,
            PublicMarketSignalKindV1::CommodityExcess
        );
        assert_eq!(cheap.signals[0].pressure_delta_bps, -25_000);
        assert_eq!(cheap.signals[0].attention_delta_ppm, 280_000);
        assert_eq!(cheap.signals[0].liquidity_reduction_ppm, 80_000);
        assert_eq!(cheap.signals[0].source_weight_ppm, 780_000);
        assert_eq!(cheap.signals[0].expires_after_days, 10);
    }

    #[test]
    fn industry_disruption_respects_building_upgrading_and_recovery_flags() {
        let mut request = fixture(vec![market("market-a", Vec::new())], true);
        {
            assert!(request.markets[0].is_some());
            if let Some(market) = request.markets[0].as_mut() {
                assert!(market.industries[0].is_some());
                if let Some(industry) = market.industries[0].as_mut() {
                    industry.functional = true;
                    industry.disrupted = false;
                    industry.disrupted_days_milli = Some(0);
                    industry.building = true;
                }
            }
        }
        assert!(adapt_for_test(&request).is_empty());
        {
            if let Some(market) = request.markets[0].as_mut() {
                if let Some(industry) = market.industries[0].as_mut() {
                    industry.building = false;
                    industry.upgrading = true;
                }
            }
        }
        assert!(adapt_for_test(&request).is_empty());
        {
            if let Some(market) = request.markets[0].as_mut() {
                if let Some(industry) = market.industries[0].as_mut() {
                    industry.upgrading = false;
                    industry.disrupted_days_milli = Some(1);
                }
            }
        }
        let batch = only_batch(&request);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::IndustryDisruption
        );
    }

    #[test]
    fn attention_condition_missing_classification_and_blank_ids_follow_skip_rules() {
        let mut attention_market = market("market-a", vec![commodity("ore", "vanilla", 0, 0)]);
        attention_market.conditions = vec![condition("event_smuggling", "smuggle-a", &["ore"])];
        let attention = only_batch(&fixture(vec![attention_market], false));
        assert_eq!(
            attention.signals[0].kind,
            PublicMarketSignalKindV1::CampaignEvent
        );
        assert_eq!(attention.signals[0].pressure_delta_bps, 0);
        assert_eq!(attention.signals[0].attention_delta_ppm, 320_000);
        assert_eq!(attention.signals[0].liquidity_reduction_ppm, 0);
        assert_eq!(attention.signals[0].source_weight_ppm, 850_000);
        assert_eq!(attention.signals[0].expires_after_days, 5);
        assert_eq!(
            attention.signals[0].related_commodity_id.as_deref(),
            Some("vanilla:ore")
        );

        let mut missing_classification = fixture(vec![market("market-a", Vec::new())], false);
        assert!(missing_classification.markets[0].is_some());
        if let Some(market) = missing_classification.markets[0].as_mut() {
            market.stability_milli = Some(1_000);
        }
        missing_classification.companies[0].sources[0].classification_hash = "missing".to_owned();
        let stressed = only_batch(&missing_classification);
        assert_eq!(
            stressed.signals[0].kind,
            PublicMarketSignalKindV1::MarketStress
        );
        assert_eq!(
            stressed.signals[0].source_id,
            stable_source_id("market-stress", "market-a", "market-a", None)
        );

        let mut blank_market = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 2, 0)])],
            false,
        );
        assert!(blank_market.markets[0].is_some());
        if let Some(market) = blank_market.markets[0].as_mut() {
            market.market_id = "   ".to_owned();
        }
        assert!(blank_market.classifications[0].is_some());
        if let Some(classification) = blank_market.classifications[0].as_mut() {
            classification.market_id = "   ".to_owned();
        }
        blank_market.companies[0].sources[0].market_id = "   ".to_owned();
        assert!(adapt_for_test(&blank_market).is_empty());
    }

    #[test]
    fn event_filters_market_faction_and_company_scope() {
        let mut request = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        request.events = vec![event(
            "catastrophic_failure",
            "wrong-market",
            "market-b",
            "ore",
        )];
        assert!(adapt_for_test(&request).is_empty());
        let mut wrong_faction = event("catastrophic_failure", "wrong-faction", "", "ore");
        wrong_faction.faction_id = "pirates".to_owned();
        request.events = vec![wrong_faction];
        assert!(adapt_for_test(&request).is_empty());
        let mut faction_wide = event("catastrophic_failure", "faction-wide", "", "ore");
        faction_wide.faction_id = FACTION.to_owned();
        request.events = vec![faction_wide];
        let batch = only_batch(&request);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::CampaignEvent
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, -35_000);
    }

    #[test]
    fn event_matching_uses_shared_stable_market_identity() {
        const RAW_MARKET: &str = "market_星系 2182_moon_system_2182_system_2182:planet_0_0";
        const CANONICAL_MARKET: &str =
            "sxbx1-5ac77bb3b3a8d77e1eb23d1e9486c977f300defc9fe55e5d0b611630ef5792e4";

        assert_eq!(canonical_market_identity(RAW_MARKET), CANONICAL_MARKET);
        assert_eq!(
            canonical_market_identity(CANONICAL_MARKET),
            CANONICAL_MARKET
        );
        assert_eq!(
            canonical_market_identity(&CANONICAL_MARKET.to_ascii_uppercase()),
            CANONICAL_MARKET
        );
        let mut request = fixture(
            vec![market(RAW_MARKET, vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        request.events = vec![event(
            "catastrophic_failure",
            "event-mod-market",
            CANONICAL_MARKET,
            "ore",
        )];
        let batch = only_batch(&request);
        assert_eq!(batch.signals.len(), 1);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::CampaignEvent
        );
        assert_eq!(batch.signals[0].market_id, CANONICAL_MARKET);
        assert_eq!(
            batch.signals[0].related_commodity_id.as_deref(),
            Some("mod-a:ore")
        );
    }

    #[test]
    fn raw_mod_market_ids_are_canonicalized_across_non_event_signal_paths() {
        const RAW_MARKET: &str = "market_星系 2182_moon_system_2182_system_2182:planet_0_0";
        const CANONICAL_MARKET: &str =
            "sxbx1-5ac77bb3b3a8d77e1eb23d1e9486c977f300defc9fe55e5d0b611630ef5792e4";

        let disrupted = only_batch(&fixture(
            vec![market(RAW_MARKET, vec![commodity("ore", "mod-a", 1, 0)])],
            true,
        ));
        assert!(disrupted.signals.iter().any(|signal| {
            signal.kind == PublicMarketSignalKindV1::IndustryDisruption
                && signal.market_id == CANONICAL_MARKET
        }));
        assert!(disrupted
            .signals
            .iter()
            .all(|signal| signal.market_id == CANONICAL_MARKET));

        let mut stressed_request = fixture(
            vec![market(RAW_MARKET, vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        stressed_request.markets[0]
            .as_mut()
            .expect("market")
            .stability_milli = Some(1_000);
        let stressed = only_batch(&stressed_request);
        assert!(stressed.signals.iter().any(|signal| {
            signal.kind == PublicMarketSignalKindV1::MarketStress
                && signal.market_id == CANONICAL_MARKET
        }));
        assert!(stressed
            .signals
            .iter()
            .all(|signal| signal.market_id == CANONICAL_MARKET));

        let commodity_batch = only_batch(&fixture(
            vec![market(RAW_MARKET, vec![commodity("ore", "mod-a", 1, 0)])],
            false,
        ));
        assert!(commodity_batch.signals.iter().any(|signal| {
            signal.kind == PublicMarketSignalKindV1::CommodityDeficit
                && signal.market_id == CANONICAL_MARKET
        }));
        assert!(commodity_batch
            .signals
            .iter()
            .all(|signal| signal.market_id == CANONICAL_MARKET));
    }

    #[test]
    fn commodity_exposure_directions_accumulate_before_signal_creation() {
        let request = exposure_aggregation_request(1, 1);
        assert!(adapt_for_test(&request).is_empty());
        let request = exposure_aggregation_request(2, 1);
        let batch = only_batch(&request);
        assert_eq!(
            batch.signals[0].kind,
            PublicMarketSignalKindV1::CommodityDeficit
        );
        assert_eq!(batch.signals[0].pressure_delta_bps, 25_000);
    }

    #[test]
    fn long_commodity_namespace_uses_stable_source_hash_fallback() {
        let id = "a".repeat(70);
        let source_mod_id = "b".repeat(40);
        let commodity = PublicMarketCommodityInputV1 {
            id: id.clone(),
            source_mod_id: source_mod_id.clone(),
            deficit_units: 1,
            excess_units: 0,
        };
        let namespaced = namespaced_commodity_id(&commodity);
        assert_ne!(namespaced, format!("{source_mod_id}:{id}"));
        assert!(
            (namespaced.len() == 64 && namespaced.bytes().all(|byte| byte.is_ascii_hexdigit()))
                || (namespaced.len() == 68 && namespaced.starts_with("sxb."))
        );
        assert_eq!(
            namespaced,
            stable_source_id("commodity-namespace", &source_mod_id, &id, Some(&id))
        );
    }

    #[test]
    fn rejects_negative_day_and_invalid_instrument_with_stable_diagnostics() {
        let mut request = fixture(vec![market("market-a", Vec::new())], false);
        request.current_day = -1;
        assert_eq!(
            adapt_public_market_signal_sources(&request),
            Err(PublicMarketSignalSourcesErrorV1::InvalidCurrentDay)
        );
        assert_eq!(
            PublicMarketSignalSourcesErrorV1::InvalidCurrentDay.diagnostic_code(),
            "SXB-PUBLIC-SIGNAL-SOURCE-DAY"
        );

        request.current_day = 0;
        request.companies[0].instrument_id = "Equity:A".to_owned();
        assert_eq!(
            adapt_public_market_signal_sources(&request),
            Err(PublicMarketSignalSourcesErrorV1::InvalidInstrumentId)
        );

        request.companies[0].instrument_id = "equity:a".to_owned();
        request.companies[0].income_present_source_count = 2;
        assert_eq!(
            adapt_public_market_signal_sources(&request),
            Err(PublicMarketSignalSourcesErrorV1::InvalidIncomeCoverage)
        );
    }

    fn production_request(
        base: PublicMarketSignalSourcesRequestV1,
        managed_events: Vec<PublicMarketEventInputV1>,
        persisted_events: Option<Vec<PublicMarketEventInputV1>>,
    ) -> ProductionPublicMarketSignalSourcesRequestV1 {
        ProductionPublicMarketSignalSourcesRequestV1 {
            current_day: base.current_day,
            markets: base.markets,
            classifications: base.classifications,
            companies: base.companies,
            managed_events,
            persisted_events,
        }
    }

    #[test]
    fn production_assembly_matches_frozen_event_batch_and_hash_vector() -> Result<(), String> {
        let instrument = "eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410";
        let base = fixture_with_options(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
            Some(100),
            Some(instrument),
        );
        let mut managed = event("catastrophic_failure", "event-price", "market-a", "ore");
        managed.price_updates = vec![PublicMarketPriceUpdateInputV1 {
            commodity_id: "ore".to_owned(),
            state: PublicPriceUpdateStateV1::Expensive,
        }];

        let complete = assemble_production_public_market_signals(&production_request(
            base.clone(),
            vec![managed.clone()],
            Some(Vec::new()),
        ))
        .map_err(|error| error.diagnostic_code().to_owned())?;
        assert_eq!(
            complete.source_coverage,
            ProductionPublicSignalSourceCoverageV1::Complete
        );
        let complete_batch = &complete.batches[0];
        let signal = &complete_batch.signals[0];
        assert_eq!(
            signal.source_id,
            "b9a91accf15ca12de183c695da743b055758528bb17656086b1dd26789b40a03"
        );
        assert_eq!(
            signal.source_hash,
            "e6de4c2a62075c0a21f2ff6107a04d386e627a736184c2eaada851f63d62fc34"
        );
        assert_eq!(
            complete_batch.batch_hash,
            "a7642d2cfbdb4a37c1fe16a6a02b3cacf5a42c34bae3984752132748c4bd6daa"
        );

        let degraded = assemble_production_public_market_signals(&production_request(
            base,
            vec![managed],
            None,
        ))
        .map_err(|error| error.diagnostic_code().to_owned())?;
        assert_eq!(
            degraded.source_coverage,
            ProductionPublicSignalSourceCoverageV1::ManagedAndEconomyOnly
        );
        assert_eq!(degraded.batches, complete.batches);
        Ok(())
    }

    #[test]
    fn production_assembly_keeps_merge_order_and_last_write_override() -> Result<(), String> {
        let mut managed_first = event("industry_online", "managed-first", "market-a", "");
        managed_first.source_hash = "1".repeat(64);
        let mut managed_second = event("industry_offline", "managed-second", "market-a", "");
        managed_second.source_hash = "2".repeat(64);
        let mut managed_replacement =
            event("industry_upgraded", "managed-replacement", "market-a", "");
        managed_replacement.source_hash = managed_first.source_hash.clone();
        let mut persisted_replacement = event(
            "catastrophic_failure",
            "persisted-replacement",
            "market-a",
            "ore",
        );
        persisted_replacement.source_hash = managed_second.source_hash.clone();

        let merged = merge_public_event_sources(
            &[managed_first, managed_second, managed_replacement.clone()],
            Some(std::slice::from_ref(&persisted_replacement)),
        );
        assert_eq!(
            merged,
            vec![managed_replacement, persisted_replacement.clone()]
        );

        let base = fixture(
            vec![market("market-a", vec![commodity("ore", "mod-a", 0, 0)])],
            false,
        );
        let mut managed_same_source = event("industry_online", "ignored", "market-a", "");
        managed_same_source.source_hash = persisted_replacement.source_hash.clone();
        let projection = assemble_production_public_market_signals(&production_request(
            base.clone(),
            vec![managed_same_source],
            Some(vec![persisted_replacement.clone()]),
        ))
        .map_err(|error| error.diagnostic_code().to_owned())?;
        let expected = adapt_for_test(&PublicMarketSignalSourcesRequestV1 {
            events: vec![persisted_replacement],
            ..base
        });
        assert_eq!(projection.batches, expected);
        Ok(())
    }

    #[test]
    fn production_assembly_keeps_empty_batches_and_propagates_day_failure() -> Result<(), String> {
        let empty = ProductionPublicMarketSignalSourcesRequestV1 {
            current_day: DAY,
            markets: Vec::new(),
            classifications: Vec::new(),
            companies: Vec::new(),
            managed_events: Vec::new(),
            persisted_events: None,
        };
        let projection = assemble_production_public_market_signals(&empty)
            .map_err(|error| error.diagnostic_code().to_owned())?;
        assert!(projection.batches.is_empty());
        assert_eq!(
            projection.source_coverage,
            ProductionPublicSignalSourceCoverageV1::ManagedAndEconomyOnly
        );

        let invalid_day = ProductionPublicMarketSignalSourcesRequestV1 {
            current_day: -1,
            ..empty
        };
        assert_eq!(
            assemble_production_public_market_signals(&invalid_day),
            Err(PublicMarketSignalSourcesErrorV1::InvalidCurrentDay)
        );
        Ok(())
    }
}
