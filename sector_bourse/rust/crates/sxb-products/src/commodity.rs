//! 动态商品身份、上市政策、观测和状态注册表。
//! 本模块不发现游戏商品；调用方必须提供带来源命名空间、经济覆盖和合法性的认证观测。
//! 任何不满足门槛或来源消失的商品都保留记录并停止新增交易资格，不能静默删除。
//!
//! 最近修改：2026-12-08 13:42:04 +08:00

use crate::venue::ExchangeVenuePolicyV1;
use crate::{
    error, require_lower_identifier, require_non_negative_u64, require_visible_identifier,
    ProductErrorCode, ProductResult, PRODUCTS_SCHEMA_VERSION,
};
use std::collections::BTreeMap;
use sxb_types::Quantity;

/// 商品来源 Mod 与商品 ID 的复合身份。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct CommodityKeyV1 {
    source_mod_id: String,
    commodity_id: String,
}

impl CommodityKeyV1 {
    /// 创建一个带来源命名空间的商品身份。
    pub fn new(source_mod_id: String, commodity_id: String) -> ProductResult<Self> {
        Ok(Self {
            source_mod_id: require_visible_identifier(source_mod_id, "sourceModId", 128)?,
            commodity_id: require_visible_identifier(commodity_id, "commodityId", 160)?,
        })
    }

    /// 返回来源 Mod 身份。
    #[must_use]
    pub fn source_mod_id(&self) -> &str {
        &self.source_mod_id
    }

    /// 返回来源内商品身份。
    #[must_use]
    pub fn commodity_id(&self) -> &str {
        &self.commodity_id
    }

    /// 返回不会因冒号或下划线产生拼接碰撞的规范排序键。
    #[must_use]
    pub fn canonical_key(&self) -> String {
        format!(
            "{}:{}:{}:{}",
            self.source_mod_id.len(),
            self.source_mod_id,
            self.commodity_id.len(),
            self.commodity_id
        )
    }
}

/// 一种商品当前挂牌的现金结算合约定义。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityContractV1 {
    series_id: String,
    commodity: CommodityKeyV1,
    contract_instrument_id: String,
    last_trade_game_day: u64,
    expiry_game_day: u64,
    multiplier_units: Quantity,
    margin_policy_id: String,
}

impl CommodityContractV1 {
    /// 创建当前主力合约定义。
    pub fn new(
        series_id: String,
        commodity: CommodityKeyV1,
        contract_instrument_id: String,
        last_trade_game_day: u64,
        expiry_game_day: u64,
        multiplier_units: Quantity,
        margin_policy_id: String,
    ) -> ProductResult<Self> {
        require_non_negative_u64(last_trade_game_day, "lastTradeGameDay")?;
        require_non_negative_u64(expiry_game_day, "expiryGameDay")?;
        if last_trade_game_day >= expiry_game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "contract last-trade day must precede expiry day",
            ));
        }
        if multiplier_units.units() <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "contract multiplier must be positive",
            ));
        }
        Ok(Self {
            series_id: require_lower_identifier(series_id, "seriesId", 96)?,
            commodity,
            contract_instrument_id: require_visible_identifier(
                contract_instrument_id,
                "contractInstrumentId",
                160,
            )?,
            last_trade_game_day,
            expiry_game_day,
            multiplier_units,
            margin_policy_id: require_lower_identifier(margin_policy_id, "marginPolicyId", 96)?,
        })
    }

    /// 返回合约系列身份。
    #[must_use]
    pub fn series_id(&self) -> &str {
        &self.series_id
    }

    /// 返回商品身份。
    #[must_use]
    pub const fn commodity(&self) -> &CommodityKeyV1 {
        &self.commodity
    }

    /// 返回运行时标的身份。
    #[must_use]
    pub fn contract_instrument_id(&self) -> &str {
        &self.contract_instrument_id
    }

    /// 返回最后交易日。
    #[must_use]
    pub const fn last_trade_game_day(&self) -> u64 {
        self.last_trade_game_day
    }

    /// 返回到期游戏日。
    #[must_use]
    pub const fn expiry_game_day(&self) -> u64 {
        self.expiry_game_day
    }

    /// 返回数量乘数。
    #[must_use]
    pub const fn multiplier_units(&self) -> Quantity {
        self.multiplier_units
    }

    /// 返回保证金策略身份。
    #[must_use]
    pub fn margin_policy_id(&self) -> &str {
        &self.margin_policy_id
    }

    /// 判断指定游戏日是否允许创建新仓。
    #[must_use]
    pub fn allows_new_position(&self, game_day: u64) -> bool {
        game_day <= self.last_trade_game_day
    }

    /// 判断指定游戏日是否为最后交易日。
    #[must_use]
    pub fn is_last_trade_day(&self, game_day: u64) -> bool {
        game_day == self.last_trade_game_day
    }

    /// 判断指定游戏日是否已经到期。
    #[must_use]
    pub fn is_expired(&self, game_day: u64) -> bool {
        game_day >= self.expiry_game_day
    }
}

/// 版本化商品上市政策。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityListingPolicyV1 {
    policy_id: String,
    minimum_history_game_days: u32,
    minimum_active_trade_days: u32,
    minimum_production_markets: u32,
    minimum_demand_markets: u32,
    minimum_economic_scale: u64,
}

impl CommodityListingPolicyV1 {
    /// 创建商品上市政策。
    pub fn new(
        policy_id: String,
        minimum_history_game_days: u32,
        minimum_active_trade_days: u32,
        minimum_production_markets: u32,
        minimum_demand_markets: u32,
        minimum_economic_scale: u64,
    ) -> ProductResult<Self> {
        if minimum_history_game_days == 0
            || minimum_active_trade_days == 0
            || minimum_active_trade_days > minimum_history_game_days
            || minimum_production_markets == 0
            || minimum_demand_markets == 0
            || minimum_economic_scale == 0
        {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "commodity listing thresholds must be positive and internally ordered",
            ));
        }
        Ok(Self {
            policy_id: require_lower_identifier(policy_id, "policyId", 96)?,
            minimum_history_game_days,
            minimum_active_trade_days,
            minimum_production_markets,
            minimum_demand_markets,
            minimum_economic_scale: require_non_negative_u64(
                minimum_economic_scale,
                "minimumEconomicScale",
            )?,
        })
    }

    /// 返回产品范围冻结的默认上市政策。
    pub fn current_default() -> ProductResult<Self> {
        Self::new("commodity-listing-v1".to_owned(), 30, 20, 1, 1, 1)
    }

    /// 返回政策身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回最短稳定历史游戏日。
    #[must_use]
    pub const fn minimum_history_game_days(&self) -> u32 {
        self.minimum_history_game_days
    }

    /// 返回最短有效交易日。
    #[must_use]
    pub const fn minimum_active_trade_days(&self) -> u32 {
        self.minimum_active_trade_days
    }

    /// 返回最少生产市场数。
    #[must_use]
    pub const fn minimum_production_markets(&self) -> u32 {
        self.minimum_production_markets
    }

    /// 返回最少需求市场数。
    #[must_use]
    pub const fn minimum_demand_markets(&self) -> u32 {
        self.minimum_demand_markets
    }

    /// 返回最低经济规模。
    #[must_use]
    pub const fn minimum_economic_scale(&self) -> u64 {
        self.minimum_economic_scale
    }
}

/// 商品注册和交易资格的稳定状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityListingStateV1 {
    /// 已发现，但没有足够的经济样本。
    Discovered,
    /// 只能作为价格样本，不能挂牌。
    SampleOnly,
    /// 接近挂牌，等待剩余覆盖门槛。
    Candidate,
    /// 已满足经济和法域门槛。
    Listed,
    /// 暂停新增仓位，但仍保留持仓和结算语义。
    Suspended,
    /// 已退市，只允许结算。
    Delisted,
}

impl CommodityListingStateV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Discovered => "DISCOVERED",
            Self::SampleOnly => "SAMPLE_ONLY",
            Self::Candidate => "CANDIDATE",
            Self::Listed => "LISTED",
            Self::Suspended => "SUSPENDED",
            Self::Delisted => "DELISTED",
        }
    }

    /// 返回是否允许创建新仓。
    #[must_use]
    pub const fn allows_new_position(self) -> bool {
        matches!(self, Self::Listed)
    }

    /// 从严格持久化名称恢复状态。
    pub fn from_persisted_name(value: &str) -> ProductResult<Self> {
        match value {
            "DISCOVERED" => Ok(Self::Discovered),
            "SAMPLE_ONLY" => Ok(Self::SampleOnly),
            "CANDIDATE" => Ok(Self::Candidate),
            "LISTED" => Ok(Self::Listed),
            "SUSPENDED" => Ok(Self::Suspended),
            "DELISTED" => Ok(Self::Delisted),
            _ => Err(error(
                ProductErrorCode::InvalidState,
                "unknown commodity listing state",
            )),
        }
    }
}

/// 商品上市判定原因。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityListingReasonV1 {
    /// 所有经济和法域门槛通过。
    Qualified,
    /// 来源身份无法证明稳定。
    UnstableIdentity,
    /// 公共 API 标记为非经济商品。
    NonEconomic,
    /// 公共 API 标记为元数据商品。
    Meta,
    /// 商品只代表人员。
    Personnel,
    /// 只在故事、隐藏或临时市场出现。
    StoryOnlyMarket,
    /// 没有正参考价格。
    MissingPositiveReferencePrice,
    /// 没有可验证的供需样本。
    MissingEconomicSample,
    /// 稳定历史不足。
    HistoryPending,
    /// 有效交易日不足。
    ActiveTradeDaysPending,
    /// 生产市场覆盖不足。
    ProductionCoveragePending,
    /// 需求市场覆盖不足。
    DemandCoveragePending,
    /// 聚合经济规模不足。
    EconomicScalePending,
    /// 交易所法域禁止挂牌。
    VenueProhibited,
    /// 观测来源暂时消失。
    SourceMissing,
}

impl CommodityListingReasonV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Qualified => "QUALIFIED",
            Self::UnstableIdentity => "UNSTABLE_IDENTITY",
            Self::NonEconomic => "NON_ECONOMIC",
            Self::Meta => "META",
            Self::Personnel => "PERSONNEL",
            Self::StoryOnlyMarket => "STORY_ONLY_MARKET",
            Self::MissingPositiveReferencePrice => "MISSING_POSITIVE_REFERENCE_PRICE",
            Self::MissingEconomicSample => "MISSING_ECONOMIC_SAMPLE",
            Self::HistoryPending => "HISTORY_PENDING",
            Self::ActiveTradeDaysPending => "ACTIVE_TRADE_DAYS_PENDING",
            Self::ProductionCoveragePending => "PRODUCTION_COVERAGE_PENDING",
            Self::DemandCoveragePending => "DEMAND_COVERAGE_PENDING",
            Self::EconomicScalePending => "ECONOMIC_SCALE_PENDING",
            Self::VenueProhibited => "VENUE_PROHIBITED",
            Self::SourceMissing => "SOURCE_MISSING",
        }
    }

    /// 从严格持久化名称恢复原因。
    pub fn from_persisted_name(value: &str) -> ProductResult<Self> {
        match value {
            "QUALIFIED" => Ok(Self::Qualified),
            "UNSTABLE_IDENTITY" => Ok(Self::UnstableIdentity),
            "NON_ECONOMIC" => Ok(Self::NonEconomic),
            "META" => Ok(Self::Meta),
            "PERSONNEL" => Ok(Self::Personnel),
            "STORY_ONLY_MARKET" => Ok(Self::StoryOnlyMarket),
            "MISSING_POSITIVE_REFERENCE_PRICE" => Ok(Self::MissingPositiveReferencePrice),
            "MISSING_ECONOMIC_SAMPLE" => Ok(Self::MissingEconomicSample),
            "HISTORY_PENDING" => Ok(Self::HistoryPending),
            "ACTIVE_TRADE_DAYS_PENDING" => Ok(Self::ActiveTradeDaysPending),
            "PRODUCTION_COVERAGE_PENDING" => Ok(Self::ProductionCoveragePending),
            "DEMAND_COVERAGE_PENDING" => Ok(Self::DemandCoveragePending),
            "ECONOMIC_SCALE_PENDING" => Ok(Self::EconomicScalePending),
            "VENUE_PROHIBITED" => Ok(Self::VenueProhibited),
            "SOURCE_MISSING" => Ok(Self::SourceMissing),
            _ => Err(error(
                ProductErrorCode::InvalidState,
                "unknown commodity listing reason",
            )),
        }
    }
}

/// 一次已认证的商品经济与来源观测。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityObservationV1 {
    key: CommodityKeyV1,
    first_seen_game_day: u64,
    as_of_game_day: u64,
    stable_history_game_days: u32,
    active_trade_days: u32,
    production_market_count: u32,
    demand_market_count: u32,
    economic_scale: u64,
    positive_reference_price: bool,
    stable_identity: bool,
    non_economic: bool,
    meta: bool,
    personnel: bool,
    story_only_market: bool,
}

impl CommodityObservationV1 {
    /// 创建一次商品观测。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        key: CommodityKeyV1,
        first_seen_game_day: u64,
        as_of_game_day: u64,
        stable_history_game_days: u32,
        active_trade_days: u32,
        production_market_count: u32,
        demand_market_count: u32,
        economic_scale: u64,
        positive_reference_price: bool,
        stable_identity: bool,
        non_economic: bool,
        meta: bool,
        personnel: bool,
        story_only_market: bool,
    ) -> ProductResult<Self> {
        require_non_negative_u64(first_seen_game_day, "firstSeenGameDay")?;
        require_non_negative_u64(as_of_game_day, "asOfGameDay")?;
        require_non_negative_u64(economic_scale, "economicScale")?;
        if as_of_game_day < first_seen_game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "asOfGameDay must not precede firstSeenGameDay",
            ));
        }
        let elapsed_days = as_of_game_day
            .checked_sub(first_seen_game_day)
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "observation day range"))?;
        if u64::from(stable_history_game_days) > elapsed_days
            || active_trade_days > stable_history_game_days
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "observation history is inconsistent with its day range",
            ));
        }
        Ok(Self {
            key,
            first_seen_game_day,
            as_of_game_day,
            stable_history_game_days,
            active_trade_days,
            production_market_count,
            demand_market_count,
            economic_scale,
            positive_reference_price,
            stable_identity,
            non_economic,
            meta,
            personnel,
            story_only_market,
        })
    }

    /// 返回商品身份。
    #[must_use]
    pub const fn key(&self) -> &CommodityKeyV1 {
        &self.key
    }

    /// 返回首次发现游戏日。
    #[must_use]
    pub const fn first_seen_game_day(&self) -> u64 {
        self.first_seen_game_day
    }

    /// 返回观测游戏日。
    #[must_use]
    pub const fn as_of_game_day(&self) -> u64 {
        self.as_of_game_day
    }

    /// 返回稳定历史游戏日。
    #[must_use]
    pub const fn stable_history_game_days(&self) -> u32 {
        self.stable_history_game_days
    }

    /// 返回有效交易日数。
    #[must_use]
    pub const fn active_trade_days(&self) -> u32 {
        self.active_trade_days
    }

    /// 返回生产市场数。
    #[must_use]
    pub const fn production_market_count(&self) -> u32 {
        self.production_market_count
    }

    /// 返回需求市场数。
    #[must_use]
    pub const fn demand_market_count(&self) -> u32 {
        self.demand_market_count
    }

    /// 返回聚合经济规模。
    #[must_use]
    pub const fn economic_scale(&self) -> u64 {
        self.economic_scale
    }

    /// 返回是否存在正参考价格。
    #[must_use]
    pub const fn has_positive_reference_price(&self) -> bool {
        self.positive_reference_price
    }

    /// 返回来源是否证明稳定身份。
    #[must_use]
    pub const fn has_stable_identity(&self) -> bool {
        self.stable_identity
    }

    /// 返回是否被公共 API 标记为非经济。
    #[must_use]
    pub const fn is_non_economic(&self) -> bool {
        self.non_economic
    }

    /// 返回是否被公共 API 标记为元数据。
    #[must_use]
    pub const fn is_meta(&self) -> bool {
        self.meta
    }

    /// 返回是否为纯人员商品。
    #[must_use]
    pub const fn is_personnel(&self) -> bool {
        self.personnel
    }

    /// 返回是否只出现在故事、隐藏或临时市场。
    #[must_use]
    pub const fn is_story_only_market(&self) -> bool {
        self.story_only_market
    }
}

/// 当前商品注册记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityListingRecordV1 {
    schema_version: u32,
    key: CommodityKeyV1,
    state: CommodityListingStateV1,
    first_seen_game_day: u64,
    last_evaluated_game_day: u64,
    active_trade_game_days: u32,
    reasons: Vec<CommodityListingReasonV1>,
}

impl CommodityListingRecordV1 {
    pub(crate) fn from_parts(
        schema_version: u32,
        key: CommodityKeyV1,
        state: CommodityListingStateV1,
        first_seen_game_day: u64,
        last_evaluated_game_day: u64,
        active_trade_game_days: u32,
        reasons: Vec<CommodityListingReasonV1>,
    ) -> ProductResult<Self> {
        let elapsed_days = last_evaluated_game_day
            .checked_sub(first_seen_game_day)
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidState,
                    "commodity listing day range is invalid",
                )
            })?;
        if schema_version != PRODUCTS_SCHEMA_VERSION
            || u64::from(active_trade_game_days) > elapsed_days
            || reasons.is_empty()
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity listing record parts are invalid",
            ));
        }
        let mut reasons = reasons;
        reasons.sort_by_key(|reason| reason.persisted_name());
        reasons.dedup();
        Ok(Self {
            schema_version,
            key,
            state,
            first_seen_game_day,
            last_evaluated_game_day,
            active_trade_game_days,
            reasons,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回商品身份。
    #[must_use]
    pub const fn key(&self) -> &CommodityKeyV1 {
        &self.key
    }

    /// 返回当前状态。
    #[must_use]
    pub const fn state(&self) -> CommodityListingStateV1 {
        self.state
    }

    /// 返回首次发现游戏日。
    #[must_use]
    pub const fn first_seen_game_day(&self) -> u64 {
        self.first_seen_game_day
    }

    /// 返回最近评估游戏日。
    #[must_use]
    pub const fn last_evaluated_game_day(&self) -> u64 {
        self.last_evaluated_game_day
    }

    /// 返回至少存在一个有效经济样本的不同游戏日数。
    #[must_use]
    pub const fn active_trade_game_days(&self) -> u32 {
        self.active_trade_game_days
    }

    /// 返回排序去重后的判定原因。
    #[must_use]
    pub fn reasons(&self) -> &[CommodityListingReasonV1] {
        &self.reasons
    }
}

/// 带单一上市政策和交易所法域的商品注册表。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityRegistryV1 {
    policy: CommodityListingPolicyV1,
    venue: ExchangeVenuePolicyV1,
    records: BTreeMap<CommodityKeyV1, CommodityListingRecordV1>,
}

impl CommodityRegistryV1 {
    /// 创建空商品注册表。
    #[must_use]
    pub fn new(policy: CommodityListingPolicyV1, venue: ExchangeVenuePolicyV1) -> Self {
        Self {
            policy,
            venue,
            records: BTreeMap::new(),
        }
    }

    pub(crate) fn from_parts(
        policy: CommodityListingPolicyV1,
        venue: ExchangeVenuePolicyV1,
        records: Vec<CommodityListingRecordV1>,
    ) -> ProductResult<Self> {
        let mut by_key = BTreeMap::new();
        for record in records {
            let key = record.key().clone();
            if by_key.insert(key, record).is_some() {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity record identity is duplicated",
                ));
            }
        }
        Ok(Self {
            policy,
            venue,
            records: by_key,
        })
    }

    /// 返回上市政策。
    #[must_use]
    pub const fn policy(&self) -> &CommodityListingPolicyV1 {
        &self.policy
    }

    /// 返回交易所法域。
    #[must_use]
    pub const fn venue(&self) -> &ExchangeVenuePolicyV1 {
        &self.venue
    }

    /// 返回只读商品记录映射。
    #[must_use]
    pub const fn records(&self) -> &BTreeMap<CommodityKeyV1, CommodityListingRecordV1> {
        &self.records
    }

    /// 应用一次完整商品观测并返回最新记录。
    pub fn observe(
        &mut self,
        observation: CommodityObservationV1,
    ) -> ProductResult<CommodityListingRecordV1> {
        let key = observation.key().clone();
        let previous = self.records.get(&key).cloned();
        if previous
            .as_ref()
            .is_some_and(|record| observation.as_of_game_day() < record.last_evaluated_game_day())
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity observation day regressed",
            ));
        }
        let first_seen_game_day = previous.as_ref().map_or_else(
            || observation.first_seen_game_day(),
            |record| record.first_seen_game_day(),
        );
        let (state, mut reasons) = self.evaluate(&observation);
        reasons.sort_by_key(|reason| reason.persisted_name());
        reasons.dedup();
        let record = CommodityListingRecordV1 {
            schema_version: PRODUCTS_SCHEMA_VERSION,
            key: key.clone(),
            state,
            first_seen_game_day,
            last_evaluated_game_day: observation.as_of_game_day(),
            active_trade_game_days: observation.active_trade_days(),
            reasons,
        };
        self.records.insert(key, record.clone());
        Ok(record)
    }

    /// 把暂时消失的注册商品转为停牌，保留首次发现和历史结算身份。
    pub fn mark_source_missing(
        &mut self,
        key: &CommodityKeyV1,
        as_of_game_day: u64,
    ) -> ProductResult<CommodityListingRecordV1> {
        require_non_negative_u64(as_of_game_day, "asOfGameDay")?;
        let previous = self.records.get(key).cloned().ok_or_else(|| {
            error(
                ProductErrorCode::UnknownComponent,
                "source-missing commodity is not registered",
            )
        })?;
        if as_of_game_day < previous.last_evaluated_game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity source-missing day regressed",
            ));
        }
        let record = CommodityListingRecordV1 {
            schema_version: PRODUCTS_SCHEMA_VERSION,
            key: key.clone(),
            state: CommodityListingStateV1::Suspended,
            first_seen_game_day: previous.first_seen_game_day,
            last_evaluated_game_day: as_of_game_day,
            active_trade_game_days: previous.active_trade_game_days,
            reasons: vec![CommodityListingReasonV1::SourceMissing],
        };
        self.records.insert(key.clone(), record.clone());
        Ok(record)
    }

    /// 返回指定商品的当前记录。
    #[must_use]
    pub fn record(&self, key: &CommodityKeyV1) -> Option<&CommodityListingRecordV1> {
        self.records.get(key)
    }

    /// 返回所有允许创建新仓的商品。
    #[must_use]
    pub fn listed_keys(&self) -> Vec<&CommodityKeyV1> {
        self.records
            .values()
            .filter(|record| record.state().allows_new_position())
            .map(CommodityListingRecordV1::key)
            .collect()
    }

    fn evaluate(
        &self,
        observation: &CommodityObservationV1,
    ) -> (CommodityListingStateV1, Vec<CommodityListingReasonV1>) {
        if !observation.has_stable_identity() {
            return (
                CommodityListingStateV1::SampleOnly,
                vec![CommodityListingReasonV1::UnstableIdentity],
            );
        }
        let hard_rejections = [
            (
                observation.is_non_economic(),
                CommodityListingReasonV1::NonEconomic,
            ),
            (observation.is_meta(), CommodityListingReasonV1::Meta),
            (
                observation.is_personnel(),
                CommodityListingReasonV1::Personnel,
            ),
            (
                observation.is_story_only_market(),
                CommodityListingReasonV1::StoryOnlyMarket,
            ),
        ]
        .into_iter()
        .filter_map(|(active, reason)| active.then_some(reason))
        .collect::<Vec<_>>();
        if !hard_rejections.is_empty() {
            return (CommodityListingStateV1::SampleOnly, hard_rejections);
        }
        if !observation.has_positive_reference_price() {
            return (
                CommodityListingStateV1::SampleOnly,
                vec![CommodityListingReasonV1::MissingPositiveReferencePrice],
            );
        }
        if observation.economic_scale() == 0
            || observation.production_market_count() == 0
            || observation.demand_market_count() == 0
        {
            return (
                CommodityListingStateV1::Discovered,
                vec![CommodityListingReasonV1::MissingEconomicSample],
            );
        }
        if !self.venue.allows_global_listing(observation.key()) {
            return (
                CommodityListingStateV1::Suspended,
                vec![CommodityListingReasonV1::VenueProhibited],
            );
        }

        let mut pending = Vec::new();
        if observation.stable_history_game_days() < self.policy.minimum_history_game_days() {
            pending.push(CommodityListingReasonV1::HistoryPending);
        }
        if observation.active_trade_days() < self.policy.minimum_active_trade_days() {
            pending.push(CommodityListingReasonV1::ActiveTradeDaysPending);
        }
        if observation.production_market_count() < self.policy.minimum_production_markets() {
            pending.push(CommodityListingReasonV1::ProductionCoveragePending);
        }
        if observation.demand_market_count() < self.policy.minimum_demand_markets() {
            pending.push(CommodityListingReasonV1::DemandCoveragePending);
        }
        if observation.economic_scale() < self.policy.minimum_economic_scale() {
            pending.push(CommodityListingReasonV1::EconomicScalePending);
        }
        if pending.is_empty() {
            (
                CommodityListingStateV1::Listed,
                vec![CommodityListingReasonV1::Qualified],
            )
        } else {
            let history_ready = observation.stable_history_game_days()
                >= self.policy.minimum_history_game_days()
                && observation.active_trade_days() >= self.policy.minimum_active_trade_days();
            (
                if history_ready {
                    CommodityListingStateV1::Candidate
                } else {
                    CommodityListingStateV1::SampleOnly
                },
                pending,
            )
        }
    }
}
