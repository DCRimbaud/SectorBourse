//! 游戏经济观察来源的规范哈希与停产证据合并。
//!
//! 职责：按固定域与字段顺序计算工业、商品、市场条件、价格更新、公开事件和市场来源哈希，
//! 并在 Rust 内完成结构化停产证据的来源校验、冲突消解与失败关闭。
//! 边界：不读取游戏对象、JNI、文件或存档；只消费不可变原始字段并返回确定性投影。
//! 失败语义：非法来源标识、重复来源、负证据值、非法标识或越界引用整体拒绝，不发布半成品。

use std::cmp::Ordering;
use std::collections::BTreeSet;

use sha2::{Digest, Sha256};

use crate::pending_public_events::{
    PublicEventFactV1, PublicPriceUpdateFactV1, PublicPriceUpdateStateV1,
};

const INDUSTRY_OBSERVATION_HASH_DOMAIN_V1: &str = "SXB_GAME_INDUSTRY_V1";
const COMMODITY_OBSERVATION_HASH_DOMAIN_V1: &str = "SXB_GAME_COMMODITY_V1";
const MARKET_CONDITION_OBSERVATION_HASH_DOMAIN_V1: &str = "SXB_GAME_MARKET_CONDITION_V1";
const PRICE_UPDATE_OBSERVATION_HASH_DOMAIN_V1: &str = "SXB_GAME_PRICE_UPDATE_V1";
const MARKET_OBSERVATION_HASH_DOMAIN_V2: &str = "SXB_GAME_MARKET_V2";
const STRUCTURED_DISRUPTION_COST_MARKER: &str = "structured-disruption-cost-v1";
const MAX_CONDITION_ID_LENGTH: usize = 96;
const MAX_PRICE_ID_LENGTH: usize = 128;
const MAX_STRUCTURED_TEXT_UTF16: usize = 256;
const MAX_EVIDENCE_SOURCE_ID_LENGTH: usize = 128;

/// 游戏观察来源投影的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum GameObservationSourceProjectionErrorV1 {
    /// 输入字段、来源标识、证据值或引用关系不符合规范。
    InvalidInput,
}

impl GameObservationSourceProjectionErrorV1 {
    /// 返回供协议层使用的稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-ECONOMY-OBSERVATION-INPUT",
        }
    }
}

impl std::fmt::Display for GameObservationSourceProjectionErrorV1 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic_code())
    }
}

impl std::error::Error for GameObservationSourceProjectionErrorV1 {}

/// 公开价格更新状态的规范名称集合。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum GamePriceUpdateStateV1 {
    /// 低价状态。
    Cheap,
    /// 高价状态。
    Expensive,
    /// 正常状态。
    Normal,
    /// 接口缺失或不可读。
    Unknown,
}

impl GamePriceUpdateStateV1 {
    /// 返回进入来源哈希的规范枚举文本。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Cheap => "CHEAP",
            Self::Expensive => "EXPENSIVE",
            Self::Normal => "NORMAL",
            Self::Unknown => "UNKNOWN",
        }
    }

    /// 严格解析公开状态名称。
    pub fn parse(value: &str) -> Result<Self, GameObservationSourceProjectionErrorV1> {
        match value {
            "CHEAP" => Ok(Self::Cheap),
            "EXPENSIVE" => Ok(Self::Expensive),
            "NORMAL" => Ok(Self::Normal),
            "UNKNOWN" => Ok(Self::Unknown),
            _ => Err(GameObservationSourceProjectionErrorV1::InvalidInput),
        }
    }
}

/// 单个停产证据提供者对同一工业返回的原始结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionEvidenceSourceV1 {
    /// 注册时使用的稳定提供者标识。
    pub source_id: String,
    /// 提供者返回的值或不可用状态。
    pub outcome: IndustryDisruptionEvidenceSourceOutcomeV1,
}

/// 单个停产证据来源的可用性。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IndustryDisruptionEvidenceSourceOutcomeV1 {
    /// 提供者返回了显式证据；缺失字段保持 `None`。
    Value {
        /// 永久损伤金额，单位万分之一信用点。
        permanent_damage_minor_units: Option<i64>,
        /// 重启成本金额，单位万分之一信用点。
        restart_cost_minor_units: Option<i64>,
    },
    /// 提供者为空、抛错或无法读取；整组证据按缺失处理。
    Unavailable,
}

/// 经 Rust 合并后的单工业停产证据。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionEvidenceProjectionV1 {
    /// 无冲突的永久损伤金额；冲突或不可用时为 `None`。
    pub permanent_damage_minor_units: Option<i64>,
    /// 无冲突的重启成本金额；冲突或不可用时为 `None`。
    pub restart_cost_minor_units: Option<i64>,
}

/// 宿主捕获的工业原始观察字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameIndustryObservationSourceV1 {
    /// 工业稳定标识。
    pub id: String,
    /// 来源模组标识。
    pub source_mod_id: String,
    /// 工业公开标签。
    pub tags: Vec<String>,
    /// 是否为普通工业。
    pub industry: bool,
    /// 是否为结构设施。
    pub structure: bool,
    /// 是否为其他工业类型。
    pub other: bool,
    /// 当前是否运转。
    pub functional: bool,
    /// 当前是否停产。
    pub disrupted: bool,
    /// 当前是否建设中。
    pub building: bool,
    /// 当前是否升级中。
    pub upgrading: bool,
    /// 当前收入，单位万分之一信用点。
    pub income_minor_units: Option<i64>,
    /// 当前维护费，单位万分之一信用点。
    pub upkeep_minor_units: Option<i64>,
    /// 剩余停产时间，单位千分之一游戏日。
    pub disrupted_days_milli: Option<i64>,
    /// 供给商品标识。
    pub supply_commodity_ids: Vec<String>,
    /// 需求商品标识。
    pub demand_commodity_ids: Vec<String>,
    /// 注册提供者针对该工业返回的原始证据。
    pub evidence_sources: Vec<IndustryDisruptionEvidenceSourceV1>,
}

/// 宿主捕获的商品原始观察字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameCommodityObservationSourceV1 {
    /// 商品稳定标识。
    pub id: String,
    /// 来源模组标识。
    pub source_mod_id: String,
    /// 商品公开标签。
    pub tags: Vec<String>,
    /// 当前可用单位数。
    pub available_units: i32,
    /// 最大供给单位数。
    pub max_supply_units: i32,
    /// 最大需求单位数。
    pub max_demand_units: i32,
    /// 库存单位数。
    pub stockpile_units: i64,
    /// 基础价格。
    pub base_price_raw: i64,
    /// 供给价格。
    pub supply_price_raw: i64,
    /// 需求价格。
    pub demand_price_raw: i64,
    /// 出口收入观察值。
    pub export_income: i32,
    /// 需求价值观察值。
    pub demand_value: i32,
    /// 缺口单位数。
    pub deficit_units: i32,
    /// 过剩单位数。
    pub excess_units: i32,
    /// 是否违法。
    pub illegal: bool,
    /// 供给方向是否合法。
    pub supply_legal: bool,
    /// 需求方向是否合法。
    pub demand_legal: bool,
    /// 出口市场份额，单位百万分之一。
    pub export_market_share_ppm: Option<i64>,
    /// 市场价值份额，单位百万分之一。
    pub market_value_share_ppm: Option<i64>,
    /// 全局最大出口。
    pub max_export_global: Option<i64>,
    /// 势力最大出口。
    pub max_export_for_faction: Option<i64>,
    /// 市场总价值。
    pub market_value_raw: Option<i64>,
    /// 势力外市场价值。
    pub market_value_outside_faction_raw: Option<i64>,
}

/// 宿主捕获的市场条件原始观察字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameMarketConditionObservationSourceV1 {
    /// 条件规格标识。
    pub condition_id: String,
    /// 条件实例标识。
    pub instance_id: String,
    /// 来源模组标识。
    pub source_mod_id: String,
    /// 相关商品标识。
    pub related_commodity_ids: Vec<String>,
    /// 条件公开标签。
    pub tags: Vec<String>,
}

/// 宿主捕获的单条公开价格更新字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GamePriceUpdateObservationSourceV1 {
    /// 市场标识。
    pub market_id: String,
    /// 商品标识。
    pub commodity_id: String,
    /// 价格状态。
    pub state: GamePriceUpdateStateV1,
    /// 供给价。
    pub supply_price_raw: Option<i64>,
    /// 需求价。
    pub demand_price_raw: Option<i64>,
    /// 需求量。
    pub demand_raw: Option<i64>,
    /// 可用量。
    pub available_raw: Option<i64>,
    /// 更新时间戳。
    pub timestamp: i64,
}

/// 宿主捕获的公开事件观察字段及其嵌套价格更新。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GamePublicEventObservationSourceV1 {
    /// 公开事件类型。
    pub event_type: String,
    /// 事件实例身份。
    pub event_id: String,
    /// 可选阶段线索。
    pub stage: String,
    /// 可选目标市场身份。
    pub market_id: String,
    /// 可选目标势力身份。
    pub faction_id: String,
    /// 相关商品身份集合。
    pub related_commodity_ids: Vec<String>,
    /// 事件携带的公开价格更新。
    pub price_updates: Vec<GamePriceUpdateObservationSourceV1>,
}

/// 宿主捕获的市场原始字段与顶层子观察引用。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameMarketObservationSourceV1 {
    /// 市场标识。
    pub market_id: String,
    /// 势力标识。
    pub faction_id: String,
    /// 市场规模。
    pub size: i32,
    /// 是否由玩家拥有。
    pub player_owned: bool,
    /// 稳定性，单位千分之一。
    pub stability_milli: Option<i64>,
    /// 净收入，单位万分之一信用点。
    pub net_income_minor_units: Option<i64>,
    /// 总收入，单位万分之一信用点。
    pub gross_income_minor_units: Option<i64>,
    /// 出口收入，单位万分之一信用点。
    pub export_income_minor_units: Option<i64>,
    /// 工业收入，单位万分之一信用点。
    pub industry_income_minor_units: Option<i64>,
    /// 工业维护费，单位万分之一信用点。
    pub industry_upkeep_minor_units: Option<i64>,
    /// 市场公开标签。
    pub tags: Vec<String>,
    /// 市场兼容投影中的工业标识列表。
    pub industry_ids: Vec<String>,
    /// 指向顶层工业观察的索引。
    pub industry_refs: Vec<usize>,
    /// 指向顶层商品观察的索引。
    pub commodity_refs: Vec<usize>,
    /// 指向顶层市场条件观察的索引。
    pub condition_refs: Vec<usize>,
}

/// 一次批量来源投影的完整原始输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameObservationSourcesV1 {
    /// 顶层工业观察。
    pub industries: Vec<GameIndustryObservationSourceV1>,
    /// 顶层商品观察。
    pub commodities: Vec<GameCommodityObservationSourceV1>,
    /// 顶层市场条件观察。
    pub conditions: Vec<GameMarketConditionObservationSourceV1>,
    /// 顶层公开价格更新观察。
    pub price_updates: Vec<GamePriceUpdateObservationSourceV1>,
    /// 顶层公开事件观察。
    pub events: Vec<GamePublicEventObservationSourceV1>,
    /// 通过索引引用上述子观察的市场观察。
    pub markets: Vec<GameMarketObservationSourceV1>,
}

/// 单工业的来源哈希与合并后停产证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProjectedIndustryObservationV1 {
    /// 工业来源哈希。
    pub source_hash: String,
    /// Rust 合并后的停产证据。
    pub evidence: IndustryDisruptionEvidenceProjectionV1,
}

/// 只包含来源哈希的投影项。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProjectedObservationSourceHashV1 {
    /// 规范来源哈希。
    pub source_hash: String,
}

/// 与输入顺序逐项对齐的批量来源投影结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameObservationSourcesProjectionV1 {
    /// 工业来源投影。
    pub industries: Vec<ProjectedIndustryObservationV1>,
    /// 商品来源投影。
    pub commodities: Vec<ProjectedObservationSourceHashV1>,
    /// 市场条件来源投影。
    pub conditions: Vec<ProjectedObservationSourceHashV1>,
    /// 价格更新来源投影。
    pub price_updates: Vec<ProjectedObservationSourceHashV1>,
    /// 公开事件来源投影。
    pub events: Vec<ProjectedObservationSourceHashV1>,
    /// 市场来源投影。
    pub markets: Vec<ProjectedObservationSourceHashV1>,
}

/// 批量计算六类游戏观察来源哈希并合并逐工业停产证据。
pub fn project_game_observation_sources_v1(
    input: &GameObservationSourcesV1,
) -> Result<GameObservationSourcesProjectionV1, GameObservationSourceProjectionErrorV1> {
    let industries = input
        .industries
        .iter()
        .map(project_industry)
        .collect::<Result<Vec<_>, _>>()?;
    let commodities = input
        .commodities
        .iter()
        .map(|commodity| {
            canonical_commodity_source_hash(commodity)
                .map(|source_hash| ProjectedObservationSourceHashV1 { source_hash })
        })
        .collect::<Result<Vec<_>, _>>()?;
    let conditions = input
        .conditions
        .iter()
        .map(|condition| {
            canonical_market_condition_source_hash(condition)
                .map(|source_hash| ProjectedObservationSourceHashV1 { source_hash })
        })
        .collect::<Result<Vec<_>, _>>()?;
    let price_updates = input
        .price_updates
        .iter()
        .map(|price_update| {
            canonical_price_update_source_hash(price_update)
                .map(|source_hash| ProjectedObservationSourceHashV1 { source_hash })
        })
        .collect::<Result<Vec<_>, _>>()?;
    let events = input
        .events
        .iter()
        .map(project_public_event)
        .collect::<Result<Vec<_>, _>>()?;
    let markets = input
        .markets
        .iter()
        .map(|market| {
            project_market(
                market,
                &industries,
                &input.commodities,
                &commodities,
                &conditions,
            )
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(GameObservationSourcesProjectionV1 {
        industries,
        commodities,
        conditions,
        price_updates,
        events,
        markets,
    })
}

fn project_public_event(
    event: &GamePublicEventObservationSourceV1,
) -> Result<ProjectedObservationSourceHashV1, GameObservationSourceProjectionErrorV1> {
    let mut price_updates = Vec::with_capacity(event.price_updates.len());
    for update in &event.price_updates {
        let state = PublicPriceUpdateStateV1::parse(update.state.as_str())
            .map_err(|_| GameObservationSourceProjectionErrorV1::InvalidInput)?;
        let fact = PublicPriceUpdateFactV1::new(
            &update.market_id,
            &update.commodity_id,
            state,
            update.supply_price_raw,
            update.demand_price_raw,
            update.demand_raw,
            update.available_raw,
            update.timestamp,
        )
        .map_err(|_| GameObservationSourceProjectionErrorV1::InvalidInput)?;
        price_updates.push(fact);
    }
    let fact = PublicEventFactV1::new(
        0,
        true,
        &event.event_type,
        &event.event_id,
        &event.stage,
        &event.market_id,
        &event.faction_id,
        &event.related_commodity_ids,
        price_updates,
    )
    .map_err(|_| GameObservationSourceProjectionErrorV1::InvalidInput)?;
    Ok(ProjectedObservationSourceHashV1 {
        source_hash: fact.source_hash().to_owned(),
    })
}

fn project_industry(
    industry: &GameIndustryObservationSourceV1,
) -> Result<ProjectedIndustryObservationV1, GameObservationSourceProjectionErrorV1> {
    let evidence = merge_industry_disruption_evidence(&industry.evidence_sources)?;
    let source_hash = canonical_industry_source_hash(industry, evidence)?;
    Ok(ProjectedIndustryObservationV1 {
        source_hash,
        evidence,
    })
}

fn project_market(
    market: &GameMarketObservationSourceV1,
    industries: &[ProjectedIndustryObservationV1],
    commodity_sources: &[GameCommodityObservationSourceV1],
    commodities: &[ProjectedObservationSourceHashV1],
    conditions: &[ProjectedObservationSourceHashV1],
) -> Result<ProjectedObservationSourceHashV1, GameObservationSourceProjectionErrorV1> {
    let source_hash = canonical_market_source_hash(
        market,
        industries,
        commodity_sources,
        commodities,
        conditions,
    )?;
    Ok(ProjectedObservationSourceHashV1 { source_hash })
}

/// 合并一个工业的全部结构化停产证据。
fn merge_industry_disruption_evidence(
    sources: &[IndustryDisruptionEvidenceSourceV1],
) -> Result<IndustryDisruptionEvidenceProjectionV1, GameObservationSourceProjectionErrorV1> {
    let mut seen = BTreeSet::new();
    for source in sources {
        validate_evidence_source_id(&source.source_id)?;
        if !seen.insert(source.source_id.as_str()) {
            return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
        }
        if let IndustryDisruptionEvidenceSourceOutcomeV1::Value {
            permanent_damage_minor_units,
            restart_cost_minor_units,
        } = source.outcome
        {
            require_non_negative(permanent_damage_minor_units)?;
            require_non_negative(restart_cost_minor_units)?;
        }
    }
    if sources.iter().any(|source| {
        matches!(
            source.outcome,
            IndustryDisruptionEvidenceSourceOutcomeV1::Unavailable
        )
    }) {
        return Ok(IndustryDisruptionEvidenceProjectionV1 {
            permanent_damage_minor_units: None,
            restart_cost_minor_units: None,
        });
    }

    let mut permanent = None;
    let mut permanent_conflict = false;
    let mut restart = None;
    let mut restart_conflict = false;
    for source in sources {
        if let IndustryDisruptionEvidenceSourceOutcomeV1::Value {
            permanent_damage_minor_units,
            restart_cost_minor_units,
        } = source.outcome
        {
            merge_optional_field(
                &mut permanent,
                &mut permanent_conflict,
                permanent_damage_minor_units,
            );
            merge_optional_field(
                &mut restart,
                &mut restart_conflict,
                restart_cost_minor_units,
            );
        }
    }
    Ok(IndustryDisruptionEvidenceProjectionV1 {
        permanent_damage_minor_units: if permanent_conflict { None } else { permanent },
        restart_cost_minor_units: if restart_conflict { None } else { restart },
    })
}

fn merge_optional_field(current: &mut Option<i64>, conflict: &mut bool, incoming: Option<i64>) {
    let Some(incoming) = incoming else {
        return;
    };
    match *current {
        None => *current = Some(incoming),
        Some(existing) if existing != incoming => *conflict = true,
        Some(_) => {}
    }
}

fn canonical_industry_source_hash(
    industry: &GameIndustryObservationSourceV1,
    evidence: IndustryDisruptionEvidenceProjectionV1,
) -> Result<String, GameObservationSourceProjectionErrorV1> {
    let mut writer = ObservationHashWriter::new(INDUSTRY_OBSERVATION_HASH_DOMAIN_V1);
    writer.text(&industry.id);
    writer.text(&industry.source_mod_id);
    writer.text_list(&normalize_token_list(&industry.tags))?;
    writer.boolean(industry.industry);
    writer.boolean(industry.structure);
    writer.boolean(industry.other);
    writer.boolean(industry.functional);
    writer.boolean(industry.disrupted);
    writer.boolean(industry.building);
    writer.boolean(industry.upgrading);
    writer.optional_number(industry.income_minor_units);
    writer.optional_number(industry.upkeep_minor_units);
    writer.optional_number(industry.disrupted_days_milli);
    if evidence.permanent_damage_minor_units.is_some()
        || evidence.restart_cost_minor_units.is_some()
    {
        writer.text(STRUCTURED_DISRUPTION_COST_MARKER);
        writer.optional_number(evidence.permanent_damage_minor_units);
        writer.optional_number(evidence.restart_cost_minor_units);
    }
    writer.text_list(&normalize_token_list(&industry.supply_commodity_ids))?;
    writer.text_list(&normalize_token_list(&industry.demand_commodity_ids))?;
    Ok(writer.finish())
}

fn canonical_commodity_source_hash(
    commodity: &GameCommodityObservationSourceV1,
) -> Result<String, GameObservationSourceProjectionErrorV1> {
    for value in [
        commodity.export_market_share_ppm,
        commodity.market_value_share_ppm,
        commodity.max_export_global,
        commodity.max_export_for_faction,
        commodity.market_value_raw,
        commodity.market_value_outside_faction_raw,
    ] {
        require_non_negative(value)?;
    }
    let mut writer = ObservationHashWriter::new(COMMODITY_OBSERVATION_HASH_DOMAIN_V1);
    writer.text(&commodity.id);
    writer.text(&commodity.source_mod_id);
    writer.text_list(&normalize_token_list(&commodity.tags))?;
    writer.number(i64::from(commodity.available_units));
    writer.number(i64::from(commodity.max_supply_units));
    writer.number(i64::from(commodity.max_demand_units));
    writer.number(commodity.stockpile_units);
    writer.number(commodity.base_price_raw);
    writer.number(commodity.supply_price_raw);
    writer.number(commodity.demand_price_raw);
    writer.number(i64::from(commodity.export_income));
    writer.number(i64::from(commodity.demand_value));
    writer.number(i64::from(commodity.deficit_units));
    writer.number(i64::from(commodity.excess_units));
    writer.boolean(commodity.illegal);
    writer.boolean(commodity.supply_legal);
    writer.boolean(commodity.demand_legal);
    writer.optional_number(commodity.export_market_share_ppm);
    writer.optional_number(commodity.market_value_share_ppm);
    writer.optional_number(commodity.max_export_global);
    writer.optional_number(commodity.max_export_for_faction);
    writer.optional_number(commodity.market_value_raw);
    writer.optional_number(commodity.market_value_outside_faction_raw);
    Ok(writer.finish())
}

fn canonical_market_condition_source_hash(
    condition: &GameMarketConditionObservationSourceV1,
) -> Result<String, GameObservationSourceProjectionErrorV1> {
    let condition_id =
        normalize_stable_identifier(&condition.condition_id, MAX_CONDITION_ID_LENGTH)?;
    let instance_id = require_structured_text(&condition.instance_id)?;
    let source_mod_id = require_structured_text(&condition.source_mod_id)?;
    let mut related = condition
        .related_commodity_ids
        .iter()
        .map(|value| normalize_stable_identifier(value, MAX_CONDITION_ID_LENGTH))
        .collect::<Result<Vec<_>, _>>()?;
    related.sort_by(|left, right| compare_java_text(left, right));
    related.dedup();
    let tags = normalize_token_list(&condition.tags);

    let mut writer = ObservationHashWriter::new(MARKET_CONDITION_OBSERVATION_HASH_DOMAIN_V1);
    writer.text(&condition_id);
    writer.text(instance_id);
    writer.text(source_mod_id);
    writer.text_list(&related)?;
    writer.text_list(&tags)?;
    Ok(writer.finish())
}

fn canonical_price_update_source_hash(
    update: &GamePriceUpdateObservationSourceV1,
) -> Result<String, GameObservationSourceProjectionErrorV1> {
    let market_id = normalize_stable_identifier(&update.market_id, MAX_PRICE_ID_LENGTH)?;
    let commodity_id = normalize_stable_identifier(&update.commodity_id, MAX_PRICE_ID_LENGTH)?;
    for value in [
        update.supply_price_raw,
        update.demand_price_raw,
        update.demand_raw,
        update.available_raw,
    ] {
        require_non_negative(value)?;
    }
    if update.timestamp < 0 {
        return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
    }
    Ok(encode_price_update_source_hash_v1(
        &market_id,
        &commodity_id,
        update.state.as_str(),
        update.supply_price_raw,
        update.demand_price_raw,
        update.demand_raw,
        update.available_raw,
        update.timestamp,
    ))
}

#[allow(clippy::too_many_arguments)]
pub(crate) fn encode_price_update_source_hash_v1(
    market_id: &str,
    commodity_id: &str,
    state: &str,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    demand_raw: Option<i64>,
    available_raw: Option<i64>,
    timestamp: i64,
) -> String {
    let mut writer = ObservationHashWriter::new(PRICE_UPDATE_OBSERVATION_HASH_DOMAIN_V1);
    writer.text(market_id);
    writer.text(commodity_id);
    writer.text(state);
    writer.optional_number(supply_price_raw);
    writer.optional_number(demand_price_raw);
    writer.optional_number(demand_raw);
    writer.optional_number(available_raw);
    writer.number(timestamp);
    writer.finish()
}

fn canonical_market_source_hash(
    market: &GameMarketObservationSourceV1,
    industries: &[ProjectedIndustryObservationV1],
    commodity_sources: &[GameCommodityObservationSourceV1],
    commodities: &[ProjectedObservationSourceHashV1],
    conditions: &[ProjectedObservationSourceHashV1],
) -> Result<String, GameObservationSourceProjectionErrorV1> {
    let mut condition_hashes = Vec::with_capacity(market.condition_refs.len());
    for index in &market.condition_refs {
        let condition = conditions
            .get(*index)
            .ok_or(GameObservationSourceProjectionErrorV1::InvalidInput)?;
        condition_hashes.push(condition.source_hash.as_str());
    }
    let mut commodity_ids = Vec::with_capacity(market.commodity_refs.len());
    let mut commodity_hashes = Vec::with_capacity(market.commodity_refs.len());
    for index in &market.commodity_refs {
        let source = commodity_sources
            .get(*index)
            .ok_or(GameObservationSourceProjectionErrorV1::InvalidInput)?;
        let commodity = commodities
            .get(*index)
            .ok_or(GameObservationSourceProjectionErrorV1::InvalidInput)?;
        commodity_ids.push(source.id.as_str());
        commodity_hashes.push(commodity.source_hash.as_str());
    }
    let mut industry_hashes = Vec::with_capacity(market.industry_refs.len());
    for index in &market.industry_refs {
        let industry = industries
            .get(*index)
            .ok_or(GameObservationSourceProjectionErrorV1::InvalidInput)?;
        industry_hashes.push(industry.source_hash.as_str());
    }

    let mut writer = ObservationHashWriter::new(MARKET_OBSERVATION_HASH_DOMAIN_V2);
    writer.text(&market.market_id);
    writer.text(&market.faction_id);
    writer.number(i64::from(market.size));
    writer.boolean(market.player_owned);
    writer.optional_number(market.stability_milli);
    writer.optional_number(market.net_income_minor_units);
    writer.optional_number(market.gross_income_minor_units);
    writer.optional_number(market.export_income_minor_units);
    writer.optional_number(market.industry_income_minor_units);
    writer.optional_number(market.industry_upkeep_minor_units);
    writer.text_list(&normalize_token_list(&market.tags))?;
    writer.number(count_to_i64(condition_hashes.len())?);
    for hash in &condition_hashes {
        writer.text(hash);
    }
    writer.text_list(&market.industry_ids)?;
    writer.number(count_to_i64(commodity_ids.len())?);
    for hash in &commodity_ids {
        writer.text(hash);
    }
    writer.number(count_to_i64(industry_hashes.len())?);
    for hash in &industry_hashes {
        writer.text(hash);
    }
    writer.number(count_to_i64(commodity_hashes.len())?);
    for hash in &commodity_hashes {
        writer.text(hash);
    }
    Ok(writer.finish())
}

fn count_to_i64(value: usize) -> Result<i64, GameObservationSourceProjectionErrorV1> {
    i64::try_from(value).map_err(|_| GameObservationSourceProjectionErrorV1::InvalidInput)
}

fn require_non_negative(value: Option<i64>) -> Result<(), GameObservationSourceProjectionErrorV1> {
    if value.is_some_and(|number| number < 0) {
        return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
    }
    Ok(())
}

fn normalize_token_list(values: &[String]) -> Vec<String> {
    let mut normalized = values
        .iter()
        .map(|value| trim_java(value))
        .filter(|value| !value.is_empty())
        .map(str::to_owned)
        .collect::<Vec<_>>();
    normalized.sort_by(|left, right| compare_java_text(left, right));
    normalized.dedup();
    normalized
}

fn normalize_stable_identifier(
    value: &str,
    max_length: usize,
) -> Result<String, GameObservationSourceProjectionErrorV1> {
    let trimmed = trim_java(value);
    let mut normalized = String::with_capacity(trimmed.len());
    for character in trimmed.chars() {
        for lowered in character.to_lowercase() {
            normalized.push(lowered);
        }
    }
    let utf16_length = normalized.encode_utf16().count();
    if utf16_length == 0 || utf16_length > max_length || !is_stable_identifier(&normalized) {
        return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
    }
    Ok(normalized)
}

fn require_structured_text(value: &str) -> Result<&str, GameObservationSourceProjectionErrorV1> {
    let trimmed = trim_java(value);
    if trimmed.is_empty()
        || trimmed.encode_utf16().count() > MAX_STRUCTURED_TEXT_UTF16
        || contains_iso_control(trimmed)
    {
        return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
    }
    Ok(trimmed)
}

fn validate_evidence_source_id(value: &str) -> Result<(), GameObservationSourceProjectionErrorV1> {
    let byte_length = value.len();
    if byte_length == 0 || byte_length > MAX_EVIDENCE_SOURCE_ID_LENGTH {
        return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
    }
    if !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte)) {
        return Err(GameObservationSourceProjectionErrorV1::InvalidInput);
    }
    Ok(())
}

fn is_stable_identifier(value: &str) -> bool {
    let mut bytes = value.bytes();
    let Some(first) = bytes.next() else {
        return false;
    };
    if !first.is_ascii_lowercase() {
        return false;
    }
    bytes.all(|byte| {
        byte.is_ascii_lowercase()
            || byte.is_ascii_digit()
            || matches!(byte, b'_' | b'.' | b':' | b'-')
    })
}

fn contains_iso_control(value: &str) -> bool {
    value
        .chars()
        .any(|character| character <= '\u{001f}' || ('\u{007f}'..='\u{009f}').contains(&character))
}

fn trim_java(value: &str) -> &str {
    let start = value
        .char_indices()
        .find(|(_, character)| *character > '\u{0020}')
        .map_or(value.len(), |(index, _)| index);
    let end = value
        .char_indices()
        .rev()
        .find(|(_, character)| *character > '\u{0020}')
        .map_or(start, |(index, character)| {
            index.saturating_add(character.len_utf8())
        });
    if start >= end {
        ""
    } else {
        &value[start..end]
    }
}

fn compare_java_text(left: &str, right: &str) -> Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

struct ObservationHashWriter {
    bytes: Vec<u8>,
}

impl ObservationHashWriter {
    fn new(domain: &str) -> Self {
        Self {
            bytes: domain.as_bytes().to_vec(),
        }
    }

    fn text(&mut self, value: &str) {
        self.bytes.push(b'|');
        self.bytes
            .extend_from_slice(value.len().to_string().as_bytes());
        self.bytes.push(b':');
        const HEX: &[u8; 16] = b"0123456789abcdef";
        for byte in value.as_bytes() {
            self.bytes.push(HEX[usize::from(byte >> 4)]);
            self.bytes.push(HEX[usize::from(byte & 0x0f)]);
        }
    }

    fn number(&mut self, value: i64) {
        self.bytes.push(b'|');
        self.bytes.extend_from_slice(value.to_string().as_bytes());
    }

    fn boolean(&mut self, value: bool) {
        self.bytes
            .extend_from_slice(if value { b"|1" } else { b"|0" });
    }

    fn optional_number(&mut self, value: Option<i64>) {
        match value {
            None => self.bytes.extend_from_slice(b"|n"),
            Some(value) => {
                self.bytes.extend_from_slice(b"|v");
                self.number(value);
            }
        }
    }

    fn text_list(
        &mut self,
        values: &[String],
    ) -> Result<(), GameObservationSourceProjectionErrorV1> {
        self.number(count_to_i64(values.len())?);
        for value in values {
            self.text(value);
        }
        Ok(())
    }

    fn finish(self) -> String {
        lower_hex(Sha256::digest(&self.bytes).as_slice())
    }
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
    use std::collections::BTreeMap;

    use super::{
        project_game_observation_sources_v1, GameCommodityObservationSourceV1,
        GameIndustryObservationSourceV1, GameMarketConditionObservationSourceV1,
        GameMarketObservationSourceV1, GameObservationSourceProjectionErrorV1,
        GameObservationSourcesV1, GamePriceUpdateObservationSourceV1, GamePriceUpdateStateV1,
        IndustryDisruptionEvidenceProjectionV1, IndustryDisruptionEvidenceSourceOutcomeV1,
        IndustryDisruptionEvidenceSourceV1,
    };

    const FIXTURE: &str =
        include_str!("../../../fixtures/market/game-observation-sources-v1.properties");

    fn properties() -> BTreeMap<String, String> {
        FIXTURE
            .lines()
            .filter(|line| !line.is_empty() && !line.starts_with('#'))
            .filter_map(|line| line.split_once('=').map(|(key, value)| (key, value)))
            .map(|(key, value)| (key.to_owned(), value.to_owned()))
            .collect()
    }

    fn text<'a>(values: &'a BTreeMap<String, String>, key: &str) -> &'a str {
        values
            .get(key)
            .map(String::as_str)
            .unwrap_or_else(|| panic!("missing fixture key {key}"))
    }

    fn boolean(values: &BTreeMap<String, String>, key: &str) -> bool {
        text(values, key) == "true"
    }

    fn optional_i64(values: &BTreeMap<String, String>, key: &str) -> Option<i64> {
        let value = text(values, key);
        if value == "none" {
            return None;
        }
        Some(
            value
                .parse()
                .unwrap_or_else(|_| panic!("fixture key {key} is not an integer")),
        )
    }

    fn required_i64(values: &BTreeMap<String, String>, key: &str) -> i64 {
        optional_i64(values, key).unwrap_or_else(|| panic!("fixture key {key} is required"))
    }

    fn required_i32(values: &BTreeMap<String, String>, key: &str) -> i32 {
        i32::try_from(required_i64(values, key))
            .unwrap_or_else(|_| panic!("fixture key {key} is outside i32"))
    }

    fn list(values: &BTreeMap<String, String>, key: &str) -> Vec<String> {
        let value = text(values, key);
        if value == "none" || value.is_empty() {
            return Vec::new();
        }
        value.split(',').map(str::to_owned).collect()
    }

    fn industry_from_fixture(
        values: &BTreeMap<String, String>,
        prefix: &str,
        evidence_sources: Vec<IndustryDisruptionEvidenceSourceV1>,
    ) -> GameIndustryObservationSourceV1 {
        GameIndustryObservationSourceV1 {
            id: text(values, &format!("{prefix}.Id")).to_owned(),
            source_mod_id: text(values, &format!("{prefix}.SourceModId")).to_owned(),
            tags: list(values, &format!("{prefix}.Tags")),
            industry: boolean(values, &format!("{prefix}.Industry")),
            structure: boolean(values, &format!("{prefix}.Structure")),
            other: boolean(values, &format!("{prefix}.Other")),
            functional: boolean(values, &format!("{prefix}.Functional")),
            disrupted: boolean(values, &format!("{prefix}.Disrupted")),
            building: boolean(values, &format!("{prefix}.Building")),
            upgrading: boolean(values, &format!("{prefix}.Upgrading")),
            income_minor_units: optional_i64(values, &format!("{prefix}.IncomeMinorUnits")),
            upkeep_minor_units: optional_i64(values, &format!("{prefix}.UpkeepMinorUnits")),
            disrupted_days_milli: optional_i64(values, &format!("{prefix}.DisruptedDaysMilli")),
            supply_commodity_ids: list(values, &format!("{prefix}.SupplyCommodityIds")),
            demand_commodity_ids: list(values, &format!("{prefix}.DemandCommodityIds")),
            evidence_sources,
        }
    }

    fn commodity_from_fixture(
        values: &BTreeMap<String, String>,
        prefix: &str,
    ) -> GameCommodityObservationSourceV1 {
        GameCommodityObservationSourceV1 {
            id: text(values, &format!("{prefix}.Id")).to_owned(),
            source_mod_id: text(values, &format!("{prefix}.SourceModId")).to_owned(),
            tags: list(values, &format!("{prefix}.Tags")),
            available_units: required_i32(values, &format!("{prefix}.AvailableUnits")),
            max_supply_units: required_i32(values, &format!("{prefix}.MaxSupplyUnits")),
            max_demand_units: required_i32(values, &format!("{prefix}.MaxDemandUnits")),
            stockpile_units: required_i64(values, &format!("{prefix}.StockpileUnits")),
            base_price_raw: required_i64(values, &format!("{prefix}.BasePriceRaw")),
            supply_price_raw: required_i64(values, &format!("{prefix}.SupplyPriceRaw")),
            demand_price_raw: required_i64(values, &format!("{prefix}.DemandPriceRaw")),
            export_income: required_i32(values, &format!("{prefix}.ExportIncome")),
            demand_value: required_i32(values, &format!("{prefix}.DemandValue")),
            deficit_units: required_i32(values, &format!("{prefix}.DeficitUnits")),
            excess_units: required_i32(values, &format!("{prefix}.ExcessUnits")),
            illegal: boolean(values, &format!("{prefix}.Illegal")),
            supply_legal: boolean(values, &format!("{prefix}.SupplyLegal")),
            demand_legal: boolean(values, &format!("{prefix}.DemandLegal")),
            export_market_share_ppm: optional_i64(
                values,
                &format!("{prefix}.ExportMarketSharePpm"),
            ),
            market_value_share_ppm: optional_i64(values, &format!("{prefix}.MarketValueSharePpm")),
            max_export_global: optional_i64(values, &format!("{prefix}.MaxExportGlobal")),
            max_export_for_faction: optional_i64(values, &format!("{prefix}.MaxExportForFaction")),
            market_value_raw: optional_i64(values, &format!("{prefix}.MarketValueRaw")),
            market_value_outside_faction_raw: optional_i64(
                values,
                &format!("{prefix}.MarketValueOutsideFactionRaw"),
            ),
        }
    }

    fn condition_from_fixture(
        values: &BTreeMap<String, String>,
        prefix: &str,
    ) -> GameMarketConditionObservationSourceV1 {
        GameMarketConditionObservationSourceV1 {
            condition_id: text(values, &format!("{prefix}.ConditionId")).to_owned(),
            instance_id: text(values, &format!("{prefix}.InstanceId")).to_owned(),
            source_mod_id: text(values, &format!("{prefix}.SourceModId")).to_owned(),
            related_commodity_ids: list(values, &format!("{prefix}.RelatedCommodityIds")),
            tags: list(values, &format!("{prefix}.Tags")),
        }
    }

    fn fixture_request() -> GameObservationSourcesV1 {
        let values = properties();
        let industry1 = industry_from_fixture(
            &values,
            "Industry1",
            vec![
                IndustryDisruptionEvidenceSourceV1 {
                    source_id: "provider.a".to_owned(),
                    outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                        permanent_damage_minor_units: Some(500),
                        restart_cost_minor_units: Some(300),
                    },
                },
                IndustryDisruptionEvidenceSourceV1 {
                    source_id: "provider.b".to_owned(),
                    outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                        permanent_damage_minor_units: Some(500),
                        restart_cost_minor_units: Some(300),
                    },
                },
            ],
        );
        let industry2 = industry_from_fixture(
            &values,
            "Industry2",
            vec![
                IndustryDisruptionEvidenceSourceV1 {
                    source_id: "provider.a".to_owned(),
                    outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                        permanent_damage_minor_units: None,
                        restart_cost_minor_units: None,
                    },
                },
                IndustryDisruptionEvidenceSourceV1 {
                    source_id: "provider.b".to_owned(),
                    outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                        permanent_damage_minor_units: Some(700),
                        restart_cost_minor_units: Some(100),
                    },
                },
            ],
        );
        let market = GameMarketObservationSourceV1 {
            market_id: text(&values, "Market1.MarketId").to_owned(),
            faction_id: text(&values, "Market1.FactionId").to_owned(),
            size: required_i32(&values, "Market1.Size"),
            player_owned: boolean(&values, "Market1.PlayerOwned"),
            stability_milli: optional_i64(&values, "Market1.StabilityMilli"),
            net_income_minor_units: optional_i64(&values, "Market1.NetIncomeMinorUnits"),
            gross_income_minor_units: optional_i64(&values, "Market1.GrossIncomeMinorUnits"),
            export_income_minor_units: optional_i64(&values, "Market1.ExportIncomeMinorUnits"),
            industry_income_minor_units: optional_i64(&values, "Market1.IndustryIncomeMinorUnits"),
            industry_upkeep_minor_units: optional_i64(&values, "Market1.IndustryUpkeepMinorUnits"),
            tags: list(&values, "Market1.Tags"),
            industry_ids: list(&values, "Market1.IndustryIds"),
            industry_refs: list(&values, "Market1.IndustryRefs")
                .iter()
                .map(|value| value.parse().unwrap_or_default())
                .collect(),
            commodity_refs: list(&values, "Market1.CommodityRefs")
                .iter()
                .map(|value| value.parse().unwrap_or_default())
                .collect(),
            condition_refs: list(&values, "Market1.ConditionRefs")
                .iter()
                .map(|value| value.parse().unwrap_or_default())
                .collect(),
        };
        GameObservationSourcesV1 {
            industries: vec![industry1, industry2],
            commodities: vec![
                commodity_from_fixture(&values, "Commodity1"),
                commodity_from_fixture(&values, "Commodity2"),
            ],
            conditions: vec![
                condition_from_fixture(&values, "Condition1"),
                condition_from_fixture(&values, "Condition2"),
            ],
            price_updates: vec![GamePriceUpdateObservationSourceV1 {
                market_id: text(&values, "PriceUpdate1.MarketId").to_owned(),
                commodity_id: text(&values, "PriceUpdate1.CommodityId").to_owned(),
                state: GamePriceUpdateStateV1::parse(text(&values, "PriceUpdate1.State"))
                    .expect("fixture price state"),
                supply_price_raw: optional_i64(&values, "PriceUpdate1.SupplyPriceRaw"),
                demand_price_raw: optional_i64(&values, "PriceUpdate1.DemandPriceRaw"),
                demand_raw: optional_i64(&values, "PriceUpdate1.DemandRaw"),
                available_raw: optional_i64(&values, "PriceUpdate1.AvailableRaw"),
                timestamp: required_i64(&values, "PriceUpdate1.Timestamp"),
            }],
            events: Vec::new(),
            markets: vec![market],
        }
    }

    #[test]
    fn public_event_projection_reuses_pending_event_canonical_hash() {
        let input = GameObservationSourcesV1 {
            industries: Vec::new(),
            commodities: Vec::new(),
            conditions: Vec::new(),
            price_updates: Vec::new(),
            events: vec![super::GamePublicEventObservationSourceV1 {
                event_type: "listener.player_market_transaction".to_owned(),
                event_id: "event-a".to_owned(),
                stage: "signal_attention".to_owned(),
                market_id: "market-a".to_owned(),
                faction_id: "hegemony".to_owned(),
                related_commodity_ids: vec!["food".to_owned()],
                price_updates: Vec::new(),
            }],
            markets: Vec::new(),
        };
        let projected = project_game_observation_sources_v1(&input).expect("event projection");
        assert_eq!(
            projected.events[0].source_hash,
            "29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6"
        );
    }

    #[test]
    fn frozen_vectors_match_all_five_observation_hashes() {
        let values = properties();
        let projected =
            project_game_observation_sources_v1(&fixture_request()).expect("fixture projection");
        assert_eq!(
            projected.industries[0],
            super::ProjectedIndustryObservationV1 {
                source_hash: text(&values, "Industry1.SourceHash").to_owned(),
                evidence: IndustryDisruptionEvidenceProjectionV1 {
                    permanent_damage_minor_units: Some(500),
                    restart_cost_minor_units: Some(300),
                },
            }
        );
        assert_eq!(
            projected.industries[1],
            super::ProjectedIndustryObservationV1 {
                source_hash: text(&values, "Industry2.SourceHash").to_owned(),
                evidence: IndustryDisruptionEvidenceProjectionV1 {
                    permanent_damage_minor_units: Some(700),
                    restart_cost_minor_units: Some(100),
                },
            }
        );
        assert_eq!(
            projected.commodities[0].source_hash,
            text(&values, "Commodity1.SourceHash")
        );
        assert_eq!(
            projected.commodities[1].source_hash,
            text(&values, "Commodity2.SourceHash")
        );
        assert_eq!(
            projected.conditions[0].source_hash,
            text(&values, "Condition1.SourceHash")
        );
        assert_eq!(
            projected.conditions[1].source_hash,
            text(&values, "Condition2.SourceHash")
        );
        assert_eq!(
            projected.price_updates[0].source_hash,
            text(&values, "PriceUpdate1.SourceHash")
        );
        assert_eq!(
            projected.markets[0].source_hash,
            text(&values, "Market1.SourceHash")
        );
    }

    #[test]
    fn evidence_merge_keeps_independent_fields_and_fails_closed_on_unavailable() {
        let mut request = fixture_request();
        request.industries[0].evidence_sources = vec![
            IndustryDisruptionEvidenceSourceV1 {
                source_id: "provider.a".to_owned(),
                outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                    permanent_damage_minor_units: Some(100),
                    restart_cost_minor_units: Some(200),
                },
            },
            IndustryDisruptionEvidenceSourceV1 {
                source_id: "provider.b".to_owned(),
                outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                    permanent_damage_minor_units: Some(101),
                    restart_cost_minor_units: Some(200),
                },
            },
        ];
        let conflict = project_game_observation_sources_v1(&request).expect("conflict projection");
        assert_eq!(
            conflict.industries[0].evidence,
            IndustryDisruptionEvidenceProjectionV1 {
                permanent_damage_minor_units: None,
                restart_cost_minor_units: Some(200),
            }
        );

        request.industries[0]
            .evidence_sources
            .push(IndustryDisruptionEvidenceSourceV1 {
                source_id: "provider.c".to_owned(),
                outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Unavailable,
            });
        let unavailable =
            project_game_observation_sources_v1(&request).expect("unavailable projection");
        assert_eq!(
            unavailable.industries[0].evidence,
            IndustryDisruptionEvidenceProjectionV1 {
                permanent_damage_minor_units: None,
                restart_cost_minor_units: None,
            }
        );
    }

    #[test]
    fn evidence_merge_rejects_duplicate_invalid_and_negative_sources() {
        let mut duplicate = fixture_request();
        let duplicate_source = duplicate.industries[0].evidence_sources[0].clone();
        duplicate.industries[0]
            .evidence_sources
            .push(duplicate_source);
        assert_eq!(
            project_game_observation_sources_v1(&duplicate),
            Err(GameObservationSourceProjectionErrorV1::InvalidInput)
        );

        let mut invalid = fixture_request();
        invalid.industries[0].evidence_sources[0].source_id = "bad source".to_owned();
        assert_eq!(
            project_game_observation_sources_v1(&invalid),
            Err(GameObservationSourceProjectionErrorV1::InvalidInput)
        );

        let mut negative = fixture_request();
        negative.industries[0].evidence_sources[0].outcome =
            IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                permanent_damage_minor_units: Some(-1),
                restart_cost_minor_units: None,
            };
        assert_eq!(
            project_game_observation_sources_v1(&negative),
            Err(GameObservationSourceProjectionErrorV1::InvalidInput)
        );
    }

    #[test]
    fn market_refs_and_price_values_fail_closed_when_invalid() {
        let mut bad_ref = fixture_request();
        bad_ref.markets[0].condition_refs = vec![99];
        assert_eq!(
            project_game_observation_sources_v1(&bad_ref),
            Err(GameObservationSourceProjectionErrorV1::InvalidInput)
        );

        let mut negative_price = fixture_request();
        negative_price.price_updates[0].supply_price_raw = Some(-1);
        assert_eq!(
            project_game_observation_sources_v1(&negative_price),
            Err(GameObservationSourceProjectionErrorV1::InvalidInput)
        );
    }

    #[test]
    fn commodity_hash_covers_cross_market_evidence_fields() {
        let baseline = project_game_observation_sources_v1(&fixture_request())
            .expect("baseline commodity projection")
            .commodities[0]
            .source_hash
            .clone();
        let mut request = fixture_request();
        request.commodities[0].market_value_raw = Some(1_000_000);
        request.commodities[0].market_value_outside_faction_raw = Some(750_000);
        let enriched = project_game_observation_sources_v1(&request)
            .expect("enriched commodity projection")
            .commodities[0]
            .source_hash
            .clone();
        assert_ne!(baseline, enriched);
    }
}
