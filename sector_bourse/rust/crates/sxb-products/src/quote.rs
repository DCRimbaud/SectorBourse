//! 商品市场公开报价的聚合、日线与规范化持久化状态。
//!
//! 职责：接收主线程从游戏公共经济 API 读取的逐市场供需价格和数量，按商品聚合成
//! 可交易的 bid/ask/mid，维护由真实提交观测派生的日线 OHLC，并提供严格 canonical
//! JSON 编解码与状态哈希。
//!
//! 边界与不变量：本模块不访问游戏对象，不读取基础价，不生成随机价格，不伪造成交量。
//! 同一商品在相同游戏日与 tick 的重放必须完全相同；时间回归、同 tick 冲突、未知商品、
//! 重复市场身份或非规范持久化输入全部拒绝。日线只来自已提交市场观测，价格精度固定为
//! `sxb-types::Price` 的四位小数原始单位。
//!
//! 持久化语义：报价状态与挂牌目录分离编码，避免稳定目录因每次价格变化重写。状态哈希覆盖
//! 最新报价、全部保留日线和来源观测摘要；解码必须重建每个值、重算哈希并要求逐字节规范重编码
//! 一致。
//!
//! SXB-RISK：Starsector 的供需价格是引擎参考价，不是可无限成交的盘口，也不是实际成交量；
//! 后续执行层只能把它作为报价输入并继续施加流动性、冲击和风险限制。
//!
//! 最近修改：2026-12-08 22:05:00 +08:00

use crate::commodity::CommodityKeyV1;
use crate::{error, map_canonical, ProductCatalogV1, ProductErrorCode, ProductResult};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};
use sxb_types::{Price, Quantity, MAX_QUANTITY_UNITS};

const QUOTE_REGISTRY_JSON_SCHEMA_VERSION: u32 = 1;
const QUOTE_REGISTRY_HASH_DOMAIN: &str = "SXB_COMMODITY_QUOTE_REGISTRY_V1";
const QUOTE_SOURCE_HASH_DOMAIN: &str = "SXB_COMMODITY_MARKET_QUOTE_SOURCE_V1";
const MAX_QUOTE_REGISTRY_BYTES: usize = 64 * 1024 * 1024;

/// 一个游戏市场对一种商品提供的公开供需事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityMarketQuoteV1 {
    market_id: String,
    commodity: CommodityKeyV1,
    game_day: u64,
    tick: u64,
    supply_price: Option<Price>,
    demand_price: Option<Price>,
    supply_units: Quantity,
    demand_units: Quantity,
}

impl CommodityMarketQuoteV1 {
    /// 创建一个逐市场商品报价。
    ///
    /// `supply_price` 表示市场供货价，也就是玩家买入参考 ask；`demand_price` 表示市场
    /// 需求价，也就是玩家卖出参考 bid。任一价格或数量可以为零/缺失，但整行不能完全无事实。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        market_id: String,
        commodity: CommodityKeyV1,
        game_day: u64,
        tick: u64,
        supply_price: Option<Price>,
        demand_price: Option<Price>,
        supply_units: Quantity,
        demand_units: Quantity,
    ) -> ProductResult<Self> {
        if game_day > 9_223_372_036_854_775_807 || tick > 9_223_372_036_854_775_807 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "market quote time exceeds Java long",
            ));
        }
        let market_id = require_market_identifier(market_id)?;
        if supply_price.is_none()
            && demand_price.is_none()
            && supply_units.units() == 0
            && demand_units.units() == 0
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "market quote contains no price or economic quantity",
            ));
        }
        let quote = Self {
            market_id,
            commodity,
            game_day,
            tick,
            supply_price,
            demand_price,
            supply_units,
            demand_units,
        };
        quote.validate()?;
        Ok(quote)
    }

    /// 返回游戏市场稳定身份。
    #[must_use]
    pub fn market_id(&self) -> &str {
        &self.market_id
    }

    /// 返回商品身份。
    #[must_use]
    pub const fn commodity(&self) -> &CommodityKeyV1 {
        &self.commodity
    }

    /// 返回观测游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回观测 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回市场供货价。
    #[must_use]
    pub const fn supply_price(&self) -> Option<Price> {
        self.supply_price
    }

    /// 返回市场需求价。
    #[must_use]
    pub const fn demand_price(&self) -> Option<Price> {
        self.demand_price
    }

    /// 返回市场可见供给单位。
    #[must_use]
    pub const fn supply_units(&self) -> Quantity {
        self.supply_units
    }

    /// 返回市场可见需求单位。
    #[must_use]
    pub const fn demand_units(&self) -> Quantity {
        self.demand_units
    }

    fn validate(&self) -> ProductResult<()> {
        require_market_identifier(self.market_id.clone())?;
        if self.game_day > 9_223_372_036_854_775_807 || self.tick > 9_223_372_036_854_775_807 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "market quote time exceeds Java long",
            ));
        }
        if self.supply_units.units() > MAX_QUANTITY_UNITS
            || self.demand_units.units() > MAX_QUANTITY_UNITS
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "market quote quantity exceeds the domain limit",
            ));
        }
        Ok(())
    }
}

/// 单个商品在一时刻由全部有效市场观测聚合出的公开报价。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityQuoteV1 {
    commodity: CommodityKeyV1,
    game_day: u64,
    tick: u64,
    bid: Option<Price>,
    ask: Option<Price>,
    mid: Price,
    supply_units: Quantity,
    demand_units: Quantity,
    market_count: u32,
    source_hash: String,
}

impl CommodityQuoteV1 {
    /// 返回商品身份。
    #[must_use]
    pub const fn commodity(&self) -> &CommodityKeyV1 {
        &self.commodity
    }

    /// 返回观测游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回观测 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回市场需求价聚合出的 bid。
    #[must_use]
    pub const fn bid(&self) -> Option<Price> {
        self.bid
    }

    /// 返回市场供货价聚合出的 ask。
    #[must_use]
    pub const fn ask(&self) -> Option<Price> {
        self.ask
    }

    /// 返回用于图表和风险标记的中间参考价。
    #[must_use]
    pub const fn mid(&self) -> Price {
        self.mid
    }

    /// 返回聚合可见供给单位。
    #[must_use]
    pub const fn supply_units(&self) -> Quantity {
        self.supply_units
    }

    /// 返回聚合可见需求单位。
    #[must_use]
    pub const fn demand_units(&self) -> Quantity {
        self.demand_units
    }

    /// 返回参与聚合的市场数量。
    #[must_use]
    pub const fn market_count(&self) -> u32 {
        self.market_count
    }

    /// 返回逐市场原始观测的规范摘要。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }
}

/// 由一个游戏中真实提交的报价时点派生出的日线。
///
/// 该日线不是成交量图；`observation_count` 只表示当天更新报价的次数。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityDailyBarV1 {
    game_day: u64,
    open: Price,
    high: Price,
    low: Price,
    close: Price,
    first_tick: u64,
    last_tick: u64,
    observation_count: u32,
}

impl CommodityDailyBarV1 {
    /// 返回游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回当日首个 mid。
    #[must_use]
    pub const fn open(&self) -> Price {
        self.open
    }

    /// 返回当日最高 mid。
    #[must_use]
    pub const fn high(&self) -> Price {
        self.high
    }

    /// 返回当日最低 mid。
    #[must_use]
    pub const fn low(&self) -> Price {
        self.low
    }

    /// 返回当日最新 mid。
    #[must_use]
    pub const fn close(&self) -> Price {
        self.close
    }

    /// 返回当日首个报价 tick。
    #[must_use]
    pub const fn first_tick(&self) -> u64 {
        self.first_tick
    }

    /// 返回当日最新报价 tick。
    #[must_use]
    pub const fn last_tick(&self) -> u64 {
        self.last_tick
    }

    /// 返回当日报价更新次数。
    #[must_use]
    pub const fn observation_count(&self) -> u32 {
        self.observation_count
    }

    fn from_first(quote: &CommodityQuoteV1) -> ProductResult<Self> {
        Ok(Self {
            game_day: quote.game_day,
            open: quote.mid,
            high: quote.mid,
            low: quote.mid,
            close: quote.mid,
            first_tick: quote.tick,
            last_tick: quote.tick,
            observation_count: 1,
        })
    }

    fn apply(&mut self, quote: &CommodityQuoteV1) -> ProductResult<()> {
        if quote.game_day != self.game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "daily bar quote day mismatch",
            ));
        }
        if quote.tick <= self.last_tick {
            return Err(error(
                ProductErrorCode::InvalidState,
                "daily bar quote tick did not advance",
            ));
        }
        self.high = self.high.max(quote.mid);
        self.low = self.low.min(quote.mid);
        self.close = quote.mid;
        self.last_tick = quote.tick;
        self.observation_count = self.observation_count.checked_add(1).ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "daily quote count overflow",
            )
        })?;
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    fn from_parts(
        game_day: u64,
        open: Price,
        high: Price,
        low: Price,
        close: Price,
        first_tick: u64,
        last_tick: u64,
        observation_count: u32,
    ) -> ProductResult<Self> {
        if high < open
            || high < close
            || low > open
            || low > close
            || high < low
            || first_tick > last_tick
            || observation_count == 0
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "daily quote bar is internally inconsistent",
            ));
        }
        Ok(Self {
            game_day,
            open,
            high,
            low,
            close,
            first_tick,
            last_tick,
            observation_count,
        })
    }
}

/// 单个商品的最新报价和可重建日线序列。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityQuoteSeriesV1 {
    latest: CommodityQuoteV1,
    daily_bars: Vec<CommodityDailyBarV1>,
}

impl CommodityQuoteSeriesV1 {
    /// 返回最新报价。
    #[must_use]
    pub const fn latest(&self) -> &CommodityQuoteV1 {
        &self.latest
    }

    /// 返回按游戏日严格递增的日线。
    #[must_use]
    pub fn daily_bars(&self) -> &[CommodityDailyBarV1] {
        &self.daily_bars
    }

    fn from_parts(
        latest: CommodityQuoteV1,
        daily_bars: Vec<CommodityDailyBarV1>,
    ) -> ProductResult<Self> {
        if daily_bars.is_empty() {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "quote history has no daily bars",
            ));
        }
        for pair in daily_bars.windows(2) {
            if pair[0].game_day() >= pair[1].game_day() {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "quote history days are not strictly increasing",
                ));
            }
        }
        let last = daily_bars.last().ok_or_else(|| {
            error(
                ProductErrorCode::InvalidState,
                "quote history has no final daily bar",
            )
        })?;
        if last.game_day != latest.game_day
            || last.close != latest.mid
            || last.last_tick != latest.tick
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "latest quote disagrees with the final daily bar",
            ));
        }
        Ok(Self { latest, daily_bars })
    }

    fn observe(&mut self, quote: CommodityQuoteV1) -> ProductResult<bool> {
        if quote.commodity != self.latest.commodity {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "quote series commodity changed",
            ));
        }
        if quote.game_day < self.latest.game_day
            || (quote.game_day == self.latest.game_day && quote.tick < self.latest.tick)
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity quote time regressed",
            ));
        }
        if quote.game_day == self.latest.game_day && quote.tick == self.latest.tick {
            if quote == self.latest {
                return Ok(false);
            }
            return Err(error(
                ProductErrorCode::InvalidState,
                "same commodity quote tick contains conflicting facts",
            ));
        }

        if quote.game_day == self.latest.game_day {
            let bar = self.daily_bars.last_mut().ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidState,
                    "same-day quote has no existing daily bar",
                )
            })?;
            bar.apply(&quote)?;
        } else {
            let bar = CommodityDailyBarV1::from_first(&quote)?;
            self.daily_bars.push(bar);
        }
        self.latest = quote;
        Ok(true)
    }
}

/// 全部商品最新报价与日线的不可变应用结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityQuoteApplyResultV1 {
    changed_count: u32,
    matched_count: u32,
    quotes: Vec<CommodityQuoteV1>,
}

impl CommodityQuoteApplyResultV1 {
    /// 返回实际推进状态的商品数量。
    #[must_use]
    pub const fn changed_count(&self) -> u32 {
        self.changed_count
    }

    /// 返回本批匹配的商品数量。
    #[must_use]
    pub const fn matched_count(&self) -> u32 {
        self.matched_count
    }

    /// 返回本批匹配商品的最新聚合报价。
    #[must_use]
    pub fn quotes(&self) -> &[CommodityQuoteV1] {
        &self.quotes
    }
}

/// 与挂牌目录分离的商品报价状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityQuoteRegistryV1 {
    series: BTreeMap<CommodityKeyV1, CommodityQuoteSeriesV1>,
    state_hash: String,
}

impl CommodityQuoteRegistryV1 {
    /// 创建一个空的规范化报价状态。
    pub fn empty() -> ProductResult<Self> {
        let mut value = Self {
            series: BTreeMap::new(),
            state_hash: String::new(),
        };
        value.state_hash = value.compute_hash()?;
        Ok(value)
    }

    /// 返回只读商品报价序列。
    #[must_use]
    pub const fn series(&self) -> &BTreeMap<CommodityKeyV1, CommodityQuoteSeriesV1> {
        &self.series
    }

    /// 返回报价状态规范哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 查询单个商品的最新报价。
    #[must_use]
    pub fn quote(&self, key: &CommodityKeyV1) -> Option<&CommodityQuoteV1> {
        self.series.get(key).map(CommodityQuoteSeriesV1::latest)
    }

    /// 查询单个商品的日线。
    #[must_use]
    pub fn history(&self, key: &CommodityKeyV1) -> Option<&[CommodityDailyBarV1]> {
        self.series
            .get(key)
            .map(|value| value.daily_bars.as_slice())
    }

    /// 原子应用一批逐市场公开报价。
    ///
    /// 只有已经存在于产品目录中的商品可以进入报价状态。批内任一重复、时间冲突、
    /// 未知商品、数量越界或聚合失败都不会发布任何部分结果。
    pub fn observe(
        &mut self,
        catalog: &ProductCatalogV1,
        observations: &[CommodityMarketQuoteV1],
    ) -> ProductResult<CommodityQuoteApplyResultV1> {
        let mut candidate = self.clone();
        let mut grouped = BTreeMap::<CommodityKeyV1, Vec<&CommodityMarketQuoteV1>>::new();
        let mut source_identities = BTreeSet::<(String, String, String)>::new();
        for observation in observations {
            observation.validate()?;
            if catalog.registry().record(observation.commodity()).is_none() {
                return Err(error(
                    ProductErrorCode::UnknownComponent,
                    "market quote commodity is absent from the product catalog",
                ));
            }
            let identity = (
                observation.market_id.clone(),
                observation.commodity.source_mod_id().to_owned(),
                observation.commodity.commodity_id().to_owned(),
            );
            if !source_identities.insert(identity) {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "market quote contains a duplicate market and commodity",
                ));
            }
            grouped
                .entry(observation.commodity().clone())
                .or_default()
                .push(observation);
        }
        let mut changed_count = 0_u32;
        let mut quotes = Vec::with_capacity(grouped.len());
        for (key, mut values) in grouped {
            values.sort_by(|left, right| left.market_id.cmp(&right.market_id));
            let quote = aggregate_market_quotes(&key, &values)?;
            let changed = match candidate.series.get_mut(&key) {
                Some(series) => series.observe(quote.clone())?,
                None => {
                    let bar = CommodityDailyBarV1::from_first(&quote)?;
                    candidate.series.insert(
                        key,
                        CommodityQuoteSeriesV1::from_parts(quote.clone(), vec![bar])?,
                    );
                    true
                }
            };
            if changed {
                changed_count = changed_count.checked_add(1).ok_or_else(|| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "changed quote count overflow",
                    )
                })?;
            }
            quotes.push(quote);
        }
        let matched_count = u32::try_from(quotes.len()).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "matched quote count exceeds u32",
            )
        })?;
        candidate.state_hash = candidate.compute_hash()?;
        *self = candidate;
        Ok(CommodityQuoteApplyResultV1 {
            changed_count,
            matched_count,
            quotes,
        })
    }

    pub(crate) fn from_parts(
        series: Vec<CommodityQuoteSeriesV1>,
        expected_state_hash: String,
    ) -> ProductResult<Self> {
        let mut by_key = BTreeMap::new();
        for value in series {
            let key = value.latest.commodity.clone();
            if by_key.insert(key, value).is_some() {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "quote registry contains duplicate commodity series",
                ));
            }
        }
        let mut registry = Self {
            series: by_key,
            state_hash: expected_state_hash,
        };
        let actual = registry.compute_hash()?;
        if actual != registry.state_hash {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity quote registry state hash mismatch",
            ));
        }
        registry.state_hash = actual;
        Ok(registry)
    }

    fn compute_hash(&self) -> ProductResult<String> {
        let mut writer = CanonicalWriter::new(QUOTE_REGISTRY_HASH_DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", crate::COMMODITY_QUOTE_SCHEMA_VERSION)
            .map_err(map_canonical)?;
        writer
            .unsigned_int(
                "commodityCount",
                u32::try_from(self.series.len()).map_err(|_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "quote commodity count exceeds u32",
                    )
                })?,
            )
            .map_err(map_canonical)?;
        for (key, series) in &self.series {
            write_key(&mut writer, key)?;
            write_quote(&mut writer, series.latest())?;
            writer
                .unsigned_int(
                    "dailyBarCount",
                    u32::try_from(series.daily_bars.len()).map_err(|_| {
                        error(
                            ProductErrorCode::InvalidQuantity,
                            "daily bar count exceeds u32",
                        )
                    })?,
                )
                .map_err(map_canonical)?;
            for bar in &series.daily_bars {
                write_bar(&mut writer, bar)?;
            }
        }
        Ok(writer.finish_hex())
    }
}

/// 带独立 schema 和状态哈希的报价快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityQuoteSnapshotV1 {
    schema_version: u32,
    registry: CommodityQuoteRegistryV1,
}

impl CommodityQuoteSnapshotV1 {
    /// 创建一个已验证的外层报价快照。
    #[must_use]
    pub const fn new(registry: CommodityQuoteRegistryV1) -> Self {
        Self {
            schema_version: crate::COMMODITY_QUOTE_SCHEMA_VERSION,
            registry,
        }
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回报价状态。
    #[must_use]
    pub const fn registry(&self) -> &CommodityQuoteRegistryV1 {
        &self.registry
    }
}

/// 把报价状态编码为严格 canonical JSON。
pub fn encode_commodity_quotes(snapshot: &CommodityQuoteSnapshotV1) -> ProductResult<String> {
    if snapshot.schema_version != crate::COMMODITY_QUOTE_SCHEMA_VERSION {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity quote snapshot schema mismatch",
        ));
    }
    let document = QuoteRegistryJson {
        schema_version: snapshot.schema_version,
        json_schema_version: QUOTE_REGISTRY_JSON_SCHEMA_VERSION,
        series: snapshot
            .registry
            .series
            .values()
            .map(QuoteSeriesJson::from_domain)
            .collect(),
        state_hash: snapshot.registry.state_hash.clone(),
    };
    let source = serde_json::to_string(&document)
        .map_err(|failure| error(ProductErrorCode::HashEncoding, failure.to_string()))?;
    if source.len() > MAX_QUOTE_REGISTRY_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity quote registry exceeds the canonical size limit",
        ));
    }
    Ok(source)
}

/// 从严格 canonical JSON 解码并重算报价状态哈希。
pub fn decode_commodity_quotes(source: &str) -> ProductResult<CommodityQuoteSnapshotV1> {
    if source.len() > MAX_QUOTE_REGISTRY_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity quote registry exceeds the canonical size limit",
        ));
    }
    let document: QuoteRegistryJson = serde_json::from_str(source)
        .map_err(|failure| error(ProductErrorCode::InvalidState, failure.to_string()))?;
    if document.schema_version != crate::COMMODITY_QUOTE_SCHEMA_VERSION
        || document.json_schema_version != QUOTE_REGISTRY_JSON_SCHEMA_VERSION
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity quote registry schema mismatch",
        ));
    }
    let series = document
        .series
        .into_iter()
        .map(QuoteSeriesJson::into_domain)
        .collect::<Result<Vec<_>, _>>()?;
    let registry = CommodityQuoteRegistryV1::from_parts(series, document.state_hash)?;
    let snapshot = CommodityQuoteSnapshotV1::new(registry);
    if encode_commodity_quotes(&snapshot)? != source {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity quote registry source is not canonical JSON",
        ));
    }
    Ok(snapshot)
}

/// 把商品报价状态编码为版本化二进制快照。
pub fn encode_commodity_quotes_binary(
    snapshot: &CommodityQuoteSnapshotV1,
) -> ProductResult<Vec<u8>> {
    if snapshot.schema_version != crate::COMMODITY_QUOTE_SCHEMA_VERSION {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity quote snapshot schema mismatch",
        ));
    }
    let document = QuoteRegistryJson {
        schema_version: snapshot.schema_version,
        json_schema_version: QUOTE_REGISTRY_JSON_SCHEMA_VERSION,
        series: snapshot
            .registry
            .series
            .values()
            .map(QuoteSeriesJson::from_domain)
            .collect(),
        state_hash: snapshot.registry.state_hash.clone(),
    };
    encode_binary_snapshot(
        BinarySnapshotKind::CommodityQuotes,
        &document,
        MAX_QUOTE_REGISTRY_BYTES,
    )
    .map_err(|failure| {
        error(
            ProductErrorCode::HashEncoding,
            format!("commodity quotes binary encoding failed: {failure}"),
        )
    })
}

/// 严格解码版本化二进制商品报价快照并重算报价状态哈希。
pub fn decode_commodity_quotes_binary(source: &[u8]) -> ProductResult<CommodityQuoteSnapshotV1> {
    let document: QuoteRegistryJson = decode_binary_snapshot(
        BinarySnapshotKind::CommodityQuotes,
        source,
        MAX_QUOTE_REGISTRY_BYTES,
    )
    .map_err(|failure| {
        error(
            ProductErrorCode::InvalidState,
            format!("commodity quotes binary decoding failed: {failure}"),
        )
    })?;
    if document.schema_version != crate::COMMODITY_QUOTE_SCHEMA_VERSION
        || document.json_schema_version != QUOTE_REGISTRY_JSON_SCHEMA_VERSION
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity quote registry binary schema mismatch",
        ));
    }
    let series = document
        .series
        .into_iter()
        .map(QuoteSeriesJson::into_domain)
        .collect::<Result<Vec<_>, _>>()?;
    let registry = CommodityQuoteRegistryV1::from_parts(series, document.state_hash)?;
    Ok(CommodityQuoteSnapshotV1::new(registry))
}

fn aggregate_market_quotes(
    key: &CommodityKeyV1,
    values: &[&CommodityMarketQuoteV1],
) -> ProductResult<CommodityQuoteV1> {
    let first = values.first().ok_or_else(|| {
        error(
            ProductErrorCode::InvalidState,
            "commodity quote group is empty",
        )
    })?;
    let game_day = first.game_day();
    let tick = first.tick();
    if values
        .iter()
        .any(|value| value.game_day() != game_day || value.tick() != tick)
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "one commodity quote batch mixes game days or ticks",
        ));
    }
    let mut ask_values = Vec::new();
    let mut bid_values = Vec::new();
    let mut supply_units = 0_i64;
    let mut demand_units = 0_i64;
    for value in values {
        if let Some(price) = value.supply_price() {
            ask_values.push((price, weight(value.supply_units())));
        }
        if let Some(price) = value.demand_price() {
            bid_values.push((price, weight(value.demand_units())));
        }
        supply_units = supply_units
            .checked_add(value.supply_units().units())
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "quote supply sum overflow",
                )
            })?;
        demand_units = demand_units
            .checked_add(value.demand_units().units())
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "quote demand sum overflow",
                )
            })?;
    }
    let ask = weighted_price(&ask_values)?;
    let bid = weighted_price(&bid_values)?;
    let mid = match (bid, ask) {
        (Some(bid), Some(ask)) => midpoint(bid, ask)?,
        (Some(value), None) | (None, Some(value)) => value,
        (None, None) => {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity quote group has no positive market price",
            ));
        }
    };
    let market_count = u32::try_from(values.len()).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "market count exceeds u32",
        )
    })?;
    Ok(CommodityQuoteV1 {
        commodity: key.clone(),
        game_day,
        tick,
        bid,
        ask,
        mid,
        supply_units: Quantity::from_units(supply_units).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "quote supply total invalid",
            )
        })?,
        demand_units: Quantity::from_units(demand_units).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "quote demand total invalid",
            )
        })?,
        market_count,
        source_hash: source_hash(key, values)?,
    })
}

fn weight(quantity: Quantity) -> i64 {
    if quantity.units() == 0 {
        1
    } else {
        quantity.units()
    }
}

fn weighted_price(values: &[(Price, i64)]) -> ProductResult<Option<Price>> {
    if values.is_empty() {
        return Ok(None);
    }
    let mut weighted_sum = 0_i128;
    let mut total_weight = 0_i128;
    for (price, weight) in values {
        if *weight <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "quote price weight must be positive",
            ));
        }
        let weighted = i128::from(price.raw())
            .checked_mul(i128::from(*weight))
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "weighted quote price overflow",
                )
            })?;
        weighted_sum = weighted_sum.checked_add(weighted).ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "weighted quote sum overflow",
            )
        })?;
        total_weight = total_weight
            .checked_add(i128::from(*weight))
            .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "quote weight overflow"))?;
    }
    if total_weight <= 0 {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "quote total weight must be positive",
        ));
    }
    let half = total_weight / 2;
    let rounded = weighted_sum
        .checked_add(half)
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "quote rounding overflow"))?
        .checked_div(total_weight)
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "quote rounding divisor"))?;
    let raw = i64::try_from(rounded).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "aggregated quote price exceeds Java long",
        )
    })?;
    Price::from_raw(raw).map(Some).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "aggregated quote price invalid",
        )
    })
}

fn midpoint(bid: Price, ask: Price) -> ProductResult<Price> {
    let sum = i128::from(bid.raw())
        .checked_add(i128::from(ask.raw()))
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "quote midpoint overflow"))?;
    let rounded = sum
        .checked_add(1)
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "quote midpoint rounding"))?
        .checked_div(2)
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "quote midpoint divisor"))?;
    let raw = i64::try_from(rounded).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "quote midpoint exceeds Java long",
        )
    })?;
    Price::from_raw(raw)
        .map_err(|_| error(ProductErrorCode::InvalidQuantity, "quote midpoint invalid"))
}

fn source_hash(key: &CommodityKeyV1, values: &[&CommodityMarketQuoteV1]) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(QUOTE_SOURCE_HASH_DOMAIN).map_err(map_canonical)?;
    write_key(&mut writer, key)?;
    writer
        .unsigned_int(
            "marketCount",
            u32::try_from(values.len()).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "source market count exceeds u32",
                )
            })?,
        )
        .map_err(map_canonical)?;
    for value in values {
        write_market_id(&mut writer, value.market_id())?;
        writer
            .signed_long(
                "gameDay",
                i64::try_from(value.game_day()).map_err(|_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "source game day exceeds Java long",
                    )
                })?,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "tick",
                i64::try_from(value.tick()).map_err(|_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "source tick exceeds Java long",
                    )
                })?,
            )
            .map_err(map_canonical)?;
        writer
            .optional_signed_long("supplyPriceRaw", value.supply_price().map(Price::raw))
            .map_err(map_canonical)?;
        writer
            .optional_signed_long("demandPriceRaw", value.demand_price().map(Price::raw))
            .map_err(map_canonical)?;
        writer
            .signed_long("supplyUnits", value.supply_units().units())
            .map_err(map_canonical)?;
        writer
            .signed_long("demandUnits", value.demand_units().units())
            .map_err(map_canonical)?;
    }
    Ok(writer.finish_hex())
}

fn write_key(writer: &mut CanonicalWriter, key: &CommodityKeyV1) -> ProductResult<()> {
    writer.text("sourceModId").map_err(map_canonical)?;
    writer.text(key.source_mod_id()).map_err(map_canonical)?;
    writer.text("commodityId").map_err(map_canonical)?;
    writer.text(key.commodity_id()).map_err(map_canonical)?;
    Ok(())
}

fn write_market_id(writer: &mut CanonicalWriter, value: &str) -> ProductResult<()> {
    writer.text("marketId").map_err(map_canonical)?;
    writer.text(value).map_err(map_canonical)?;
    Ok(())
}

fn write_quote(writer: &mut CanonicalWriter, quote: &CommodityQuoteV1) -> ProductResult<()> {
    writer
        .signed_long(
            "gameDay",
            i64::try_from(quote.game_day).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "quote game day exceeds Java long",
                )
            })?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "tick",
            i64::try_from(quote.tick).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "quote tick exceeds Java long",
                )
            })?,
        )
        .map_err(map_canonical)?;
    writer
        .optional_signed_long("bidRaw", quote.bid.map(Price::raw))
        .map_err(map_canonical)?;
    writer
        .optional_signed_long("askRaw", quote.ask.map(Price::raw))
        .map_err(map_canonical)?;
    writer
        .signed_long("midRaw", quote.mid.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("supplyUnits", quote.supply_units.units())
        .map_err(map_canonical)?;
    writer
        .signed_long("demandUnits", quote.demand_units.units())
        .map_err(map_canonical)?;
    writer
        .unsigned_int("marketCount", quote.market_count)
        .map_err(map_canonical)?;
    writer
        .hash_reference("sourceHash", &quote.source_hash)
        .map_err(map_canonical)?;
    Ok(())
}

fn write_bar(writer: &mut CanonicalWriter, bar: &CommodityDailyBarV1) -> ProductResult<()> {
    writer
        .signed_long(
            "gameDay",
            i64::try_from(bar.game_day).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "bar game day exceeds Java long",
                )
            })?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long("openRaw", bar.open.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("highRaw", bar.high.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("lowRaw", bar.low.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("closeRaw", bar.close.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "firstTick",
            i64::try_from(bar.first_tick).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "bar first tick exceeds Java long",
                )
            })?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "lastTick",
            i64::try_from(bar.last_tick).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "bar last tick exceeds Java long",
                )
            })?,
        )
        .map_err(map_canonical)?;
    writer
        .unsigned_int("observationCount", bar.observation_count)
        .map_err(map_canonical)?;
    Ok(())
}

fn require_market_identifier(value: String) -> ProductResult<String> {
    if value.is_empty()
        || value.len() > 160
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            ProductErrorCode::InvalidIdentifier,
            "marketId must be bounded visible ASCII without spaces",
        ));
    }
    Ok(value)
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuoteRegistryJson {
    schema_version: u32,
    json_schema_version: u32,
    series: Vec<QuoteSeriesJson>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuoteSeriesJson {
    commodity: CommodityKeyJson,
    latest: CommodityQuoteJson,
    daily_bars: Vec<CommodityDailyBarJson>,
}

impl QuoteSeriesJson {
    fn from_domain(value: &CommodityQuoteSeriesV1) -> Self {
        Self {
            commodity: CommodityKeyJson::from_domain(value.latest.commodity()),
            latest: CommodityQuoteJson::from_domain(value.latest()),
            daily_bars: value
                .daily_bars()
                .iter()
                .map(CommodityDailyBarJson::from_domain)
                .collect(),
        }
    }

    fn into_domain(self) -> ProductResult<CommodityQuoteSeriesV1> {
        let key = self.commodity.into_domain()?;
        let latest = self.latest.into_domain(key.clone())?;
        let bars = self
            .daily_bars
            .into_iter()
            .map(CommodityDailyBarJson::into_domain)
            .collect::<Result<Vec<_>, _>>()?;
        CommodityQuoteSeriesV1::from_parts(latest, bars)
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityKeyJson {
    source_mod_id: String,
    commodity_id: String,
}

impl CommodityKeyJson {
    fn from_domain(value: &CommodityKeyV1) -> Self {
        Self {
            source_mod_id: value.source_mod_id().to_owned(),
            commodity_id: value.commodity_id().to_owned(),
        }
    }

    fn into_domain(self) -> ProductResult<CommodityKeyV1> {
        CommodityKeyV1::new(self.source_mod_id, self.commodity_id)
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityQuoteJson {
    game_day: u64,
    tick: u64,
    bid_raw: Option<i64>,
    ask_raw: Option<i64>,
    mid_raw: i64,
    supply_units: i64,
    demand_units: i64,
    market_count: u32,
    source_hash: String,
}

impl CommodityQuoteJson {
    fn from_domain(value: &CommodityQuoteV1) -> Self {
        Self {
            game_day: value.game_day(),
            tick: value.tick(),
            bid_raw: value.bid().map(Price::raw),
            ask_raw: value.ask().map(Price::raw),
            mid_raw: value.mid().raw(),
            supply_units: value.supply_units().units(),
            demand_units: value.demand_units().units(),
            market_count: value.market_count(),
            source_hash: value.source_hash().to_owned(),
        }
    }

    fn into_domain(self, commodity: CommodityKeyV1) -> ProductResult<CommodityQuoteV1> {
        let bid = optional_price(self.bid_raw)?;
        let ask = optional_price(self.ask_raw)?;
        let mid = Price::from_raw(self.mid_raw).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "stored quote midpoint invalid",
            )
        })?;
        let expected_mid = match (bid, ask) {
            (Some(bid), Some(ask)) => midpoint(bid, ask)?,
            (Some(value), None) | (None, Some(value)) => value,
            (None, None) => {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "stored quote has no bid or ask",
                ));
            }
        };
        if expected_mid != mid {
            return Err(error(
                ProductErrorCode::InvalidState,
                "stored quote midpoint disagrees with bid and ask",
            ));
        }
        if self.market_count == 0 {
            return Err(error(
                ProductErrorCode::InvalidState,
                "stored quote market count must be positive",
            ));
        }
        let mut canonical =
            CanonicalWriter::new("SXB_COMMODITY_QUOTE_HASH_VALIDATION").map_err(map_canonical)?;
        canonical
            .hash_reference("sourceHash", &self.source_hash)
            .map_err(map_canonical)?;
        Ok(CommodityQuoteV1 {
            commodity,
            game_day: self.game_day,
            tick: self.tick,
            bid,
            ask,
            mid,
            supply_units: Quantity::from_units(self.supply_units).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "stored quote supply units invalid",
                )
            })?,
            demand_units: Quantity::from_units(self.demand_units).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "stored quote demand units invalid",
                )
            })?,
            market_count: self.market_count,
            source_hash: self.source_hash,
        })
    }
}

fn optional_price(raw: Option<i64>) -> ProductResult<Option<Price>> {
    match raw {
        Some(value) => Price::from_raw(value).map(Some).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "stored quote price invalid",
            )
        }),
        None => Ok(None),
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityDailyBarJson {
    game_day: u64,
    open_raw: i64,
    high_raw: i64,
    low_raw: i64,
    close_raw: i64,
    first_tick: u64,
    last_tick: u64,
    observation_count: u32,
}

impl CommodityDailyBarJson {
    fn from_domain(value: &CommodityDailyBarV1) -> Self {
        Self {
            game_day: value.game_day(),
            open_raw: value.open().raw(),
            high_raw: value.high().raw(),
            low_raw: value.low().raw(),
            close_raw: value.close().raw(),
            first_tick: value.first_tick(),
            last_tick: value.last_tick(),
            observation_count: value.observation_count(),
        }
    }

    fn into_domain(self) -> ProductResult<CommodityDailyBarV1> {
        CommodityDailyBarV1::from_parts(
            self.game_day,
            price(self.open_raw, "stored bar open")?,
            price(self.high_raw, "stored bar high")?,
            price(self.low_raw, "stored bar low")?,
            price(self.close_raw, "stored bar close")?,
            self.first_tick,
            self.last_tick,
            self.observation_count,
        )
    }
}

fn price(raw: i64, label: &'static str) -> ProductResult<Price> {
    Price::from_raw(raw).map_err(|_| error(ProductErrorCode::InvalidQuantity, label))
}

#[cfg(test)]
mod tests {
    use super::{
        decode_commodity_quotes, encode_commodity_quotes, CommodityMarketQuoteV1,
        CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1,
    };
    use crate::commodity::{
        CommodityKeyV1, CommodityListingPolicyV1, CommodityObservationV1, CommodityRegistryV1,
    };
    use crate::venue::ExchangeVenuePolicyV1;
    use crate::{ProductCatalogV1, ProductErrorCode};
    use sxb_types::{Price, Quantity};

    fn listed_catalog(
        keys: &[CommodityKeyV1],
    ) -> Result<ProductCatalogV1, Box<dyn std::error::Error>> {
        let policy =
            CommodityListingPolicyV1::new("commodity-listing-test".to_owned(), 1, 1, 1, 1, 1)?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let mut registry = CommodityRegistryV1::new(policy, venue);
        for key in keys {
            registry.observe(CommodityObservationV1::new(
                key.clone(),
                0,
                0,
                1,
                1,
                1,
                1,
                1,
                true,
                true,
                false,
                false,
                false,
                false,
            )?)?;
        }
        Ok(ProductCatalogV1::new(registry, Vec::new())?)
    }

    fn key(id: &str) -> Result<CommodityKeyV1, Box<dyn std::error::Error>> {
        Ok(CommodityKeyV1::new("vanilla".to_owned(), id.to_owned())?)
    }

    fn price(raw: i64) -> Result<Price, Box<dyn std::error::Error>> {
        Ok(Price::from_raw(raw)?)
    }

    fn quantity(units: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
        Ok(Quantity::from_units(units)?)
    }

    #[allow(clippy::too_many_arguments)]
    fn market_quote(
        market: &str,
        commodity: CommodityKeyV1,
        day: u64,
        tick: u64,
        supply: i64,
        demand: i64,
        supply_units: i64,
        demand_units: i64,
    ) -> Result<CommodityMarketQuoteV1, Box<dyn std::error::Error>> {
        Ok(CommodityMarketQuoteV1::new(
            market.to_owned(),
            commodity,
            day,
            tick,
            Some(price(supply)?),
            Some(price(demand)?),
            quantity(supply_units)?,
            quantity(demand_units)?,
        )?)
    }

    #[test]
    fn aggregates_weighted_market_prices_and_quantities() -> Result<(), Box<dyn std::error::Error>>
    {
        let ore = key("ore")?;
        let catalog = listed_catalog(std::slice::from_ref(&ore))?;
        let observations = vec![
            market_quote("market-b", ore.clone(), 2, 3, 2_0000, 1_0000, 3, 2)?,
            market_quote("market-a", ore.clone(), 2, 3, 1_0000, 2_0000, 1, 2)?,
        ];
        let mut registry = CommodityQuoteRegistryV1::empty()?;
        let result = registry.observe(&catalog, &observations)?;
        let quote = result.quotes().first().ok_or("quote missing")?;
        assert_eq!(quote.ask().map(Price::raw), Some(1_7500));
        assert_eq!(quote.bid().map(Price::raw), Some(1_5000));
        assert_eq!(quote.mid().raw(), 1_6250);
        assert_eq!(quote.supply_units().units(), 4);
        assert_eq!(quote.demand_units().units(), 4);
        assert_eq!(quote.market_count(), 2);
        assert_eq!(result.changed_count(), 1);
        Ok(())
    }

    #[test]
    fn same_day_updates_ohlc_and_new_day_appends_bar() -> Result<(), Box<dyn std::error::Error>> {
        let ore = key("ore")?;
        let catalog = listed_catalog(std::slice::from_ref(&ore))?;
        let mut registry = CommodityQuoteRegistryV1::empty()?;
        registry.observe(
            &catalog,
            &[market_quote("a", ore.clone(), 4, 1, 100, 100, 1, 1)?],
        )?;
        registry.observe(
            &catalog,
            &[market_quote("a", ore.clone(), 4, 2, 130, 130, 1, 1)?],
        )?;
        registry.observe(
            &catalog,
            &[market_quote("a", ore.clone(), 4, 3, 90, 90, 1, 1)?],
        )?;
        registry.observe(
            &catalog,
            &[market_quote("a", ore.clone(), 5, 1, 120, 120, 1, 1)?],
        )?;
        let bars = registry.history(&ore).ok_or("history missing")?;
        assert_eq!(bars.len(), 2);
        assert_eq!(bars[0].open().raw(), 100);
        assert_eq!(bars[0].high().raw(), 130);
        assert_eq!(bars[0].low().raw(), 90);
        assert_eq!(bars[0].close().raw(), 90);
        assert_eq!(bars[0].observation_count(), 3);
        assert_eq!(bars[1].open().raw(), 120);
        assert_eq!(bars[1].close().raw(), 120);
        Ok(())
    }

    #[test]
    fn identical_tick_is_idempotent_and_conflict_or_regression_is_rejected(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ore = key("ore")?;
        let catalog = listed_catalog(std::slice::from_ref(&ore))?;
        let first = market_quote("a", ore.clone(), 4, 2, 100, 100, 1, 1)?;
        let mut registry = CommodityQuoteRegistryV1::empty()?;
        registry.observe(&catalog, std::slice::from_ref(&first))?;
        let unchanged = registry.observe(&catalog, &[first])?;
        assert_eq!(unchanged.changed_count(), 0);
        let conflict = market_quote("a", ore.clone(), 4, 2, 110, 110, 1, 1)?;
        let failure = match registry.observe(&catalog, &[conflict]) {
            Ok(_) => return Err("conflicting quote tick was accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), ProductErrorCode::InvalidState);
        Ok(())
    }

    #[test]
    fn rejects_unknown_commodity_and_duplicate_market_identity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ore = key("ore")?;
        let other = key("other")?;
        let catalog = listed_catalog(std::slice::from_ref(&ore))?;
        let mut registry = CommodityQuoteRegistryV1::empty()?;
        assert!(registry
            .observe(&catalog, &[market_quote("a", other, 1, 1, 100, 100, 1, 1)?])
            .is_err());
        let duplicate = market_quote("a", ore.clone(), 1, 1, 100, 100, 1, 1)?;
        assert!(registry
            .observe(&catalog, &[duplicate.clone(), duplicate])
            .is_err());
        Ok(())
    }

    #[test]
    fn canonical_round_trip_and_hash_corruption_are_detected(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ore = key("ore")?;
        let catalog = listed_catalog(std::slice::from_ref(&ore))?;
        let mut registry = CommodityQuoteRegistryV1::empty()?;
        registry.observe(&catalog, &[market_quote("a", ore, 1, 1, 100, 90, 5, 7)?])?;
        let snapshot = CommodityQuoteSnapshotV1::new(registry);
        let encoded = encode_commodity_quotes(&snapshot)?;
        let decoded = decode_commodity_quotes(&encoded)?;
        assert_eq!(decoded, snapshot);
        let corrupted = encoded.replacen("\"midRaw\":95", "\"midRaw\":96", 1);
        assert_ne!(corrupted, encoded);
        assert!(decode_commodity_quotes(&corrupted).is_err());
        Ok(())
    }

    #[test]
    fn quote_history_retains_more_than_legacy_day_limit() -> Result<(), Box<dyn std::error::Error>>
    {
        let ore = key("ore")?;
        let catalog = listed_catalog(std::slice::from_ref(&ore))?;
        let history_days = 8_193usize;
        let bars = (0..history_days)
            .map(|day| -> Result<_, Box<dyn std::error::Error>> {
                let day = u64::try_from(day)?;
                Ok(super::CommodityDailyBarV1::from_parts(
                    day,
                    price(100)?,
                    price(100)?,
                    price(100)?,
                    price(100)?,
                    1,
                    1,
                    1,
                )?)
            })
            .collect::<Result<Vec<_>, Box<dyn std::error::Error>>>()?;
        let latest_day = u64::try_from(history_days - 1)?;
        let latest = super::CommodityQuoteV1 {
            commodity: ore.clone(),
            game_day: latest_day,
            tick: 1,
            bid: Some(price(100)?),
            ask: Some(price(100)?),
            mid: price(100)?,
            supply_units: quantity(1)?,
            demand_units: quantity(1)?,
            market_count: 1,
            source_hash: "0".repeat(64),
        };
        let series = super::CommodityQuoteSeriesV1::from_parts(latest, bars)?;
        let mut registry = super::CommodityQuoteRegistryV1 {
            series: [(ore.clone(), series)].into_iter().collect(),
            state_hash: String::new(),
        };
        registry.state_hash = registry.compute_hash()?;
        registry.observe(
            &catalog,
            &[market_quote(
                "a",
                ore.clone(),
                u64::try_from(history_days)?,
                1,
                100,
                100,
                1,
                1,
            )?],
        )?;
        let bars = registry.history(&ore).ok_or("history missing")?;
        assert_eq!(bars.len(), history_days + 1);
        assert_eq!(bars[0].game_day(), 0);
        Ok(())
    }
}
