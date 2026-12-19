//! 由实时游戏经济观测增量更新产品目录。
//! 本模块只把调用方提供的当前事实与已有注册历史合并，不读取游戏对象，也不把价格猜测成稳定来源。
//! 首次发现日由目录保持；有效交易日只在新的游戏日出现有效经济样本时累计一次。

use crate::commodity::{CommodityKeyV1, CommodityObservationV1, CommodityRegistryV1};
use crate::{error, ProductErrorCode, ProductResult};

/// 单个商品在一个游戏日的实时环境观测。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityCatalogObservationV1 {
    key: CommodityKeyV1,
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

impl CommodityCatalogObservationV1 {
    /// 创建一条当前环境观测。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        key: CommodityKeyV1,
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
    ) -> ProductResult<Self> {
        if as_of_game_day > 9_223_372_036_854_775_807 || economic_scale > 9_223_372_036_854_775_807
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "catalog observation exceeds Java long",
            ));
        }
        if has_economic_sample
            && production_market_count == 0
            && demand_market_count == 0
            && economic_scale == 0
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "economic sample requires production, demand or scale",
            ));
        }
        Ok(Self {
            key,
            as_of_game_day,
            production_market_count,
            demand_market_count,
            economic_scale,
            has_economic_sample,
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

    /// 返回观测游戏日。
    #[must_use]
    pub const fn as_of_game_day(&self) -> u64 {
        self.as_of_game_day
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

    /// 返回是否存在有效经济样本。
    #[must_use]
    pub const fn has_economic_sample(&self) -> bool {
        self.has_economic_sample
    }

    /// 返回是否存在正参考价格。
    #[must_use]
    pub const fn has_positive_reference_price(&self) -> bool {
        self.positive_reference_price
    }

    /// 返回来源身份是否稳定。
    #[must_use]
    pub const fn has_stable_identity(&self) -> bool {
        self.stable_identity
    }

    /// 返回公共 API 是否标记为非经济。
    #[must_use]
    pub const fn is_non_economic(&self) -> bool {
        self.non_economic
    }

    /// 返回公共 API 是否标记为元数据。
    #[must_use]
    pub const fn is_meta(&self) -> bool {
        self.meta
    }

    /// 返回是否为纯人员商品。
    #[must_use]
    pub const fn is_personnel(&self) -> bool {
        self.personnel
    }

    /// 返回是否只在故事、隐藏或临时市场出现。
    #[must_use]
    pub const fn is_story_only_market(&self) -> bool {
        self.story_only_market
    }
}

/// 把实时观测合并进现有注册表。
pub(crate) fn apply_observations(
    registry: &mut CommodityRegistryV1,
    observations: &[CommodityCatalogObservationV1],
) -> ProductResult<()> {
    let mut seen = std::collections::BTreeSet::new();
    for observation in observations {
        if !seen.insert(observation.key().clone()) {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "catalog observation batch contains a duplicate commodity",
            ));
        }
        let previous = registry.record(observation.key());
        if previous
            .is_some_and(|record| observation.as_of_game_day() < record.last_evaluated_game_day())
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "catalog observation day regressed",
            ));
        }
        let first_seen_game_day = previous.map_or(observation.as_of_game_day(), |record| {
            record.first_seen_game_day()
        });
        let stable_days = observation
            .as_of_game_day()
            .checked_sub(first_seen_game_day)
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "catalog stable history day range overflow",
                )
            })?;
        let stable_history_game_days = u32::try_from(stable_days).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "catalog stable history exceeds u32",
            )
        })?;
        let active_trade_days = previous.map_or(0, |record| record.active_trade_game_days());
        let counts_today = observation.has_economic_sample()
            && observation.has_positive_reference_price()
            && previous.is_none_or(|record| {
                observation.as_of_game_day() > record.last_evaluated_game_day()
            });
        let active_trade_days = if counts_today {
            active_trade_days.checked_add(1).ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "catalog active trade days overflow",
                )
            })?
        } else {
            active_trade_days
        };
        let domain_observation = CommodityObservationV1::new(
            observation.key().clone(),
            first_seen_game_day,
            observation.as_of_game_day(),
            stable_history_game_days,
            active_trade_days,
            observation.production_market_count(),
            observation.demand_market_count(),
            observation.economic_scale(),
            observation.has_positive_reference_price(),
            observation.has_stable_identity(),
            observation.is_non_economic(),
            observation.is_meta(),
            observation.is_personnel(),
            observation.is_story_only_market(),
        )?;
        registry.observe(domain_observation)?;
    }
    Ok(())
}
