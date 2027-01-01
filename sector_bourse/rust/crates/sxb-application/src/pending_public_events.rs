//! 持久公开事件事实的确定性领域存储。
//!
//! 职责：规范化影响市场信号的公开事件与价格更新，按来源哈希幂等合并、维护短读取窗口并生成规范状态哈希。
//! 边界：不读取 Starsector API、不拥有市场或参与者状态；存储只负责公开事实的去重、日窗口和快照闭合。
//! 失败语义：字段越界、哈希冲突、重复冲突、损坏快照或非规范编码全部拒绝，不发布半更新状态。

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};

use crate::company_news_archive::CompanyNewsArchiveEntryV1;
use crate::game_observation_source_projection::encode_price_update_source_hash_v1;
use crate::public_market_signal_sources::public_event_signal_source_id;

/// 旧版公开事件事实快照 schema 版本；空历史新闻档案继续使用该版本，保持旧档哈希与字节稳定。
pub const PUBLIC_EVENT_STORE_SCHEMA_VERSION: u32 = 1;
const PUBLIC_EVENT_STORE_SCHEMA_VERSION_V2: u32 = 2;
const PUBLIC_EVENT_STORE_HASH_DOMAIN_V1: &str = "SXB_PUBLIC_EVENT_STORE_V1";
const PUBLIC_EVENT_HASH_DOMAIN_V2: &str = "SXB_GAME_PUBLIC_EVENT_V2";
const HISTORICAL_NEWS_ENTRY_HASH_DOMAIN: &str = "SXB_PUBLIC_EVENT_COMPANY_NEWS_ENTRY_V1";
const HISTORICAL_NEWS_LOG_DOMAIN: &str = "SXB_PUBLIC_EVENT_COMPANY_NEWS_LOG_V1";
const EMPTY_HISTORICAL_NEWS_LOG_HASH: &str =
    "0000000000000000000000000000000000000000000000000000000000000000";
/// 同一持续状态发生方向反转或明显幅度变化后，仍需间隔 90 天才能再次进入新闻档案。
const HISTORICAL_NEWS_MATERIAL_CHANGE_MIN_DAYS: i64 = 90;
/// 状态完全未变的持续信号至少间隔一年才允许重复提醒，避免按月循环刷出同一条新闻。
const HISTORICAL_NEWS_UNCHANGED_REPEAT_DAYS: i64 = 360;
/// 压力变化达到 5,000 基点（典型压力常量的四分之一）才视为明显恶化/改善。
const HISTORICAL_NEWS_MATERIAL_PRESSURE_CHANGE_BPS: i64 = 5_000;
/// 公司新闻档案最多保留当前游戏日往前两年的条目，防止长期存档无限膨胀。
const HISTORICAL_NEWS_RETENTION_DAYS: i64 = 720;
const MAX_EVENT_TEXT_UTF16_UNITS: usize = 256;
const MAX_STABLE_ID_LENGTH: usize = 128;
const MAX_COMMODITY_ID_LENGTH: usize = 96;

/// 公开事件存储的稳定错误码。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicEventStoreErrorCodeV1 {
    /// 调用方提供的事件日、文本、标识或数值非法。
    InvalidInput,
    /// 同一来源哈希对应了不同事实载荷。
    HashConflict,
    /// 解码后的状态哈希与内容不一致。
    StateHashMismatch,
    /// 快照版本不受支持。
    UnsupportedSchemaVersion,
    /// JSON、规范字节或字段顺序不符合快照契约。
    NonCanonicalSnapshot,
    /// 规范哈希或编码失败。
    CanonicalHash,
}

/// 公开事件存储错误，保留稳定诊断码与具体字段说明。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicEventStoreErrorV1 {
    code: PublicEventStoreErrorCodeV1,
    detail: String,
}

impl PublicEventStoreErrorV1 {
    /// 返回稳定错误码。
    #[must_use]
    pub const fn code(&self) -> PublicEventStoreErrorCodeV1 {
        self.code
    }

    /// 返回便于日志定位的具体错误说明。
    #[must_use]
    pub fn detail(&self) -> &str {
        &self.detail
    }
}

impl std::fmt::Display for PublicEventStoreErrorV1 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?}: {}", self.code, self.detail)
    }
}

impl std::error::Error for PublicEventStoreErrorV1 {}

/// 事件公开价格状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicPriceUpdateStateV1 {
    /// 游戏公开接口报告便宜。
    Cheap,
    /// 游戏公开接口报告昂贵。
    Expensive,
    /// 游戏公开接口报告正常。
    Normal,
    /// 游戏公开接口缺失或不可读。
    Unknown,
}

impl PublicPriceUpdateStateV1 {
    /// 返回与现有公开事件哈希一致的规范枚举文本。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Cheap => "CHEAP",
            Self::Expensive => "EXPENSIVE",
            Self::Normal => "NORMAL",
            Self::Unknown => "UNKNOWN",
        }
    }

    /// 把 ABI 枚举文本解析为公开价格状态。
    pub fn parse(value: &str) -> Result<Self, PublicEventStoreErrorV1> {
        match value {
            "CHEAP" => Ok(Self::Cheap),
            "EXPENSIVE" => Ok(Self::Expensive),
            "NORMAL" => Ok(Self::Normal),
            "UNKNOWN" => Ok(Self::Unknown),
            _ => Err(invalid(format!("unsupported price update state: {value}"))),
        }
    }
}

/// 一条不可变的公开价格更新事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicPriceUpdateFactV1 {
    market_id: String,
    commodity_id: String,
    state: PublicPriceUpdateStateV1,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    demand_raw: Option<i64>,
    available_raw: Option<i64>,
    timestamp: i64,
    source_hash: String,
}

impl PublicPriceUpdateFactV1 {
    /// 规范化一条公开价格更新并计算稳定来源哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        market_id: &str,
        commodity_id: &str,
        state: PublicPriceUpdateStateV1,
        supply_price_raw: Option<i64>,
        demand_price_raw: Option<i64>,
        demand_raw: Option<i64>,
        available_raw: Option<i64>,
        timestamp: i64,
    ) -> Result<Self, PublicEventStoreErrorV1> {
        let market_id = normalize_required_stable_id(market_id, MAX_STABLE_ID_LENGTH, "marketId")?;
        let commodity_id =
            normalize_required_stable_id(commodity_id, MAX_STABLE_ID_LENGTH, "commodityId")?;
        for (label, value) in [
            ("supplyPriceRaw", supply_price_raw),
            ("demandPriceRaw", demand_price_raw),
            ("demandRaw", demand_raw),
            ("availableRaw", available_raw),
        ] {
            if value.is_some_and(|number| number < 0) {
                return Err(invalid(format!("{label} must be non-negative")));
            }
        }
        if timestamp < 0 {
            return Err(invalid("timestamp must be non-negative"));
        }
        let source_hash = encode_price_update_source_hash_v1(
            &market_id,
            &commodity_id,
            state.as_str(),
            supply_price_raw,
            demand_price_raw,
            demand_raw,
            available_raw,
            timestamp,
        );
        Ok(Self {
            market_id,
            commodity_id,
            state,
            supply_price_raw,
            demand_price_raw,
            demand_raw,
            available_raw,
            timestamp,
            source_hash,
        })
    }

    /// 返回目标市场身份。
    #[must_use]
    pub fn market_id(&self) -> &str {
        &self.market_id
    }

    /// 返回商品身份。
    #[must_use]
    pub fn commodity_id(&self) -> &str {
        &self.commodity_id
    }

    /// 返回公开价格状态。
    #[must_use]
    pub const fn state(&self) -> PublicPriceUpdateStateV1 {
        self.state
    }

    /// 返回可选的供给价格原始值。
    #[must_use]
    pub const fn supply_price_raw(&self) -> Option<i64> {
        self.supply_price_raw
    }

    /// 返回可选的需求价格原始值。
    #[must_use]
    pub const fn demand_price_raw(&self) -> Option<i64> {
        self.demand_price_raw
    }

    /// 返回可选的需求数量原始值。
    #[must_use]
    pub const fn demand_raw(&self) -> Option<i64> {
        self.demand_raw
    }

    /// 返回可用的供给数量原始值。
    #[must_use]
    pub const fn available_raw(&self) -> Option<i64> {
        self.available_raw
    }

    /// 返回事件公开时间戳。
    #[must_use]
    pub const fn timestamp(&self) -> i64 {
        self.timestamp
    }

    /// 返回价格更新来源哈希。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }
}

/// 一条不可变的公开事件事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicEventFactV1 {
    game_day: i64,
    signal_eligible: bool,
    event_type: String,
    event_id: String,
    stage: String,
    market_id: String,
    faction_id: String,
    related_commodity_ids: Vec<String>,
    price_updates: Vec<PublicPriceUpdateFactV1>,
    source_hash: String,
}

impl PublicEventFactV1 {
    /// 规范化公开事件字段、排序价格更新并计算来源哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        game_day: i64,
        signal_eligible: bool,
        event_type: &str,
        event_id: &str,
        stage: &str,
        market_id: &str,
        faction_id: &str,
        related_commodity_ids: &[String],
        mut price_updates: Vec<PublicPriceUpdateFactV1>,
    ) -> Result<Self, PublicEventStoreErrorV1> {
        if game_day < 0 {
            return Err(invalid("gameDay must be non-negative"));
        }
        let event_type = normalize_event_type(event_type)?;
        let event_id = normalize_event_text(event_id, "eventId")?;
        let stage = normalize_stage(stage)?;
        let market_id = normalize_optional_stable_id(market_id, MAX_STABLE_ID_LENGTH, "marketId")?;
        let faction_id =
            normalize_optional_stable_id(faction_id, MAX_STABLE_ID_LENGTH, "factionId")?;
        let related_commodity_ids = normalize_related_commodity_ids(related_commodity_ids)?;
        price_updates.sort_by(|left, right| {
            left.commodity_id
                .cmp(&right.commodity_id)
                .then_with(|| left.timestamp.cmp(&right.timestamp))
                .then_with(|| left.source_hash.cmp(&right.source_hash))
        });
        let source_hash = event_source_hash(
            &event_type,
            &event_id,
            &stage,
            &market_id,
            &faction_id,
            &related_commodity_ids,
            &price_updates,
        );
        Ok(Self {
            game_day,
            signal_eligible,
            event_type,
            event_id,
            stage,
            market_id,
            faction_id,
            related_commodity_ids,
            price_updates,
            source_hash,
        })
    }

    /// 返回首次可观察游戏日。
    #[must_use]
    pub const fn game_day(&self) -> i64 {
        self.game_day
    }

    /// 返回该事实是否可进入市场信号解释。
    #[must_use]
    pub const fn signal_eligible(&self) -> bool {
        self.signal_eligible
    }

    /// 返回规范化事件类型。
    #[must_use]
    pub fn event_type(&self) -> &str {
        &self.event_type
    }

    /// 返回公开事件实例身份。
    #[must_use]
    pub fn event_id(&self) -> &str {
        &self.event_id
    }

    /// 返回可选阶段线索。
    #[must_use]
    pub fn stage(&self) -> &str {
        &self.stage
    }

    /// 返回可选目标市场身份。
    #[must_use]
    pub fn market_id(&self) -> &str {
        &self.market_id
    }

    /// 返回可选目标势力身份。
    #[must_use]
    pub fn faction_id(&self) -> &str {
        &self.faction_id
    }

    /// 返回按稳定顺序排列的相关商品身份。
    #[must_use]
    pub fn related_commodity_ids(&self) -> &[String] {
        &self.related_commodity_ids
    }

    /// 返回按商品、时间和来源哈希排序的价格更新。
    #[must_use]
    pub fn price_updates(&self) -> &[PublicPriceUpdateFactV1] {
        &self.price_updates
    }

    /// 返回事件来源哈希。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }

    fn same_observation_payload(&self, other: &Self) -> bool {
        self.event_type == other.event_type
            && self.event_id == other.event_id
            && self.stage == other.stage
            && self.market_id == other.market_id
            && self.faction_id == other.faction_id
            && self.related_commodity_ids == other.related_commodity_ids
            && self.price_updates == other.price_updates
    }
}

/// 记录公开事件后的结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicEventRecordOutcomeV1 {
    /// 非信号事件只进入诊断路径，不写入持久存储。
    IgnoredDiagnostic,
    /// 新增了一条来源事实。
    Added,
    /// 同一来源事实更早被观察到，已把首次观察日前移。
    UpdatedFirstObservedDay,
    /// 同一来源事实已存在且无需变更。
    Duplicate,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct HistoricalNewsStoryCursorV1 {
    latest_day: i64,
    effective_pressure_delta_bps: i64,
}

/// 一个战役内的持久公开事件事实集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicEventStoreV1 {
    facts: BTreeMap<String, PublicEventFactV1>,
    // 公开事件事实只保留两日信号窗口；公司新闻历史必须跨月保留，因此单独存一份
    // 经结构校验的公开信号档案。索引 map 不进入规范哈希，只由档案条目确定性重建。
    historical_company_news: BTreeMap<String, CompanyNewsArchiveEntryV1>,
    historical_company_news_story_cursors: BTreeMap<String, HistoricalNewsStoryCursorV1>,
    historical_company_news_log_hash: String,
    state_hash: String,
}

impl PublicEventStoreV1 {
    /// 创建空事实集合。
    pub fn empty() -> Result<Self, PublicEventStoreErrorV1> {
        let facts = BTreeMap::new();
        let state_hash = compute_state_hash(&facts, None)?;
        Ok(Self {
            facts,
            historical_company_news: BTreeMap::new(),
            historical_company_news_story_cursors: BTreeMap::new(),
            historical_company_news_log_hash: EMPTY_HISTORICAL_NEWS_LOG_HASH.to_owned(),
            state_hash,
        })
    }

    /// 从一组事实重建集合；重复同源事实按幂等规则合并。
    pub fn from_facts(
        facts: impl IntoIterator<Item = PublicEventFactV1>,
    ) -> Result<Self, PublicEventStoreErrorV1> {
        let mut merged = BTreeMap::new();
        for fact in facts {
            merge_fact(&mut merged, fact)?;
        }
        let state_hash = compute_state_hash(&merged, None)?;
        Ok(Self {
            facts: merged,
            historical_company_news: BTreeMap::new(),
            historical_company_news_story_cursors: BTreeMap::new(),
            historical_company_news_log_hash: EMPTY_HISTORICAL_NEWS_LOG_HASH.to_owned(),
            state_hash,
        })
    }

    /// 记录一条公开事件；诊断专用事件不进入持久集合。
    pub fn record_fact(
        &mut self,
        fact: PublicEventFactV1,
    ) -> Result<PublicEventRecordOutcomeV1, PublicEventStoreErrorV1> {
        if !fact.signal_eligible {
            return Ok(PublicEventRecordOutcomeV1::IgnoredDiagnostic);
        }
        let mut next = self.facts.clone();
        let outcome = merge_fact(&mut next, fact)?;
        if outcome == PublicEventRecordOutcomeV1::Duplicate {
            return Ok(outcome);
        }
        let state_hash = compute_state_hash(&next, self.historical_log_binding())?;
        self.facts = next;
        self.state_hash = state_hash;
        Ok(outcome)
    }

    /// 记录一条可进入公司新闻档案的公开市场信号。
    ///
    /// <p>调用方负责把标的映射到稳定公司身份，并传入原始信号事实；这里重新通过
    /// `CompanyNewsArchiveEntryV1::new` 校验枚举、日期、哈希与字段闭合。同一公司同一
    /// 稳定来源不会因时间流逝机械重复：持续状态未变化时至少一年才允许再次提醒，
    /// 方向反转或压力幅度显著变化后仍需跨过 90 天编辑冷却；Intel 行动按粗粒度重大阶段分组，
    /// 细粒度 `stage_n` 前进不会在同一战役里连续刷稿。
    #[allow(clippy::too_many_arguments)]
    pub fn record_historical_company_news_signal(
        &mut self,
        company_id: &str,
        market_id: &str,
        related_commodity_id: Option<&str>,
        game_day: i64,
        signal_kind: &str,
        source_id: &str,
        source_hash: &str,
        effective_pressure_delta_bps: i64,
    ) -> Result<bool, PublicEventStoreErrorV1> {
        // 原始公开事件在信号层只留下由 eventId、市场和商品派生的 sourceId。这里用共享公式
        // 反查两日事实窗口中的结构化事件；只有带行动阶段与发起势力的 Intel 行动才把事件类型、
        // 阶段和发起势力编成演示层稳定的 editorial key。经营类事件继续保留原始 sourceId，避免
        // 展示层把 industry_online 等字段误当成军事行动。entryId 所用的 sourceHash 保持不变。
        let origin_fact = self.facts.values().find(|fact| {
            public_event_signal_source_id(fact.event_id(), market_id, related_commodity_id)
                == source_id
        });
        // 玩家开市、买卖、跳跃等个人 attention 事件不是公司新闻；继续允许其进入参与者压力模型，
        // 但不写入长期新闻档案，避免公司页被大量无经营意义的日志式短讯淹没。
        if origin_fact.is_some_and(|fact| fact.event_type().starts_with("listener.player_")) {
            return Ok(false);
        }
        let archive_source_id = origin_fact
            .filter(|fact| historical_news_is_intel_event(fact.event_type()))
            .map(historical_news_editorial_source_id)
            .unwrap_or_else(|| source_id.to_owned());
        let entry = CompanyNewsArchiveEntryV1::new(
            company_id.to_owned(),
            Some(market_id.to_owned()),
            game_day,
            0,
            "PUBLIC_SIGNAL",
            archive_source_id,
            source_hash.to_owned(),
            Some(signal_kind.to_owned()),
            Some(effective_pressure_delta_bps),
            None,
        )
        .map_err(|failure| {
            invalid(format!(
                "historical company news signal is invalid: {failure}"
            ))
        })?;
        let entry_id = entry.entry_id().to_owned();
        if let Some(existing) = self.historical_company_news.get(&entry_id) {
            if existing == &entry {
                return Ok(false);
            }
            return Err(error(
                PublicEventStoreErrorCodeV1::HashConflict,
                format!("historical company news entry conflicts with stored payload: {entry_id}"),
            ));
        }
        let story_key = historical_news_story_key(&entry);
        if let Some(previous) = self
            .historical_company_news_story_cursors
            .get(&story_key)
            .copied()
        {
            let distance = game_day
                .max(previous.latest_day)
                .saturating_sub(game_day.min(previous.latest_day));
            let materially_changed = historical_news_pressure_changed_materially(
                previous.effective_pressure_delta_bps,
                effective_pressure_delta_bps,
            );
            let minimum_days = if materially_changed {
                HISTORICAL_NEWS_MATERIAL_CHANGE_MIN_DAYS
            } else {
                HISTORICAL_NEWS_UNCHANGED_REPEAT_DAYS
            };
            if distance < minimum_days {
                return Ok(false);
            }
        }
        let entry_hash = historical_news_entry_hash(&entry)?;
        let next_log_hash =
            xor_historical_news_log(&self.historical_company_news_log_hash, &entry_hash)?;
        let next_state_hash = compute_state_hash(&self.facts, Some(&next_log_hash))?;
        let inserted_entry = entry.clone();
        self.historical_company_news.insert(entry_id, entry);
        self.historical_company_news_log_hash = next_log_hash;
        update_historical_news_story_cursor(
            &mut self.historical_company_news_story_cursors,
            story_key,
            &inserted_entry,
        );
        self.state_hash = next_state_hash;
        Ok(true)
    }

    /// 返回全部已持久化公司历史公开信号，顺序与 `entryId` 规范排序一致。
    #[must_use]
    pub fn historical_company_news_entries(&self) -> Vec<CompanyNewsArchiveEntryV1> {
        self.historical_company_news.values().cloned().collect()
    }

    /// 返回公司历史公开信号条数，供 ABI 与定向测试区分“空档案”和“被裁剪后的空窗口”。
    #[must_use]
    pub fn historical_company_news_len(&self) -> usize {
        self.historical_company_news.len()
    }

    /// 返回当前已持久化事实数量。
    #[must_use]
    pub fn len(&self) -> usize {
        self.facts.len()
    }

    /// 判断集合是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.facts.is_empty()
    }

    /// 返回当前状态规范哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回当前日和前一日的信号事实，按稳定事件顺序排列。
    pub fn observations_for_signal(
        &self,
        current_day: i64,
    ) -> Result<Vec<PublicEventFactV1>, PublicEventStoreErrorV1> {
        if current_day < 0 {
            return Err(invalid("currentDay must be non-negative"));
        }
        let earliest = current_day.saturating_sub(1);
        let mut events = self
            .facts
            .values()
            .filter(|fact| fact.game_day >= earliest && fact.game_day <= current_day)
            .cloned()
            .collect::<Vec<_>>();
        events.sort_by(|left, right| {
            left.event_type
                .cmp(&right.event_type)
                .then_with(|| left.event_id.cmp(&right.event_id))
                .then_with(|| left.source_hash.cmp(&right.source_hash))
        });
        Ok(events)
    }

    /// 丢弃早于当前日与前一日的已消费事实。
    pub fn advance_to_day(&mut self, current_day: i64) -> Result<usize, PublicEventStoreErrorV1> {
        if current_day < 0 {
            return Err(invalid("currentDay must be non-negative"));
        }
        let earliest = current_day.saturating_sub(1);
        let before = self.facts.len();
        let next = self
            .facts
            .iter()
            .filter(|(_, fact)| fact.game_day >= earliest)
            .map(|(key, value)| (key.clone(), value.clone()))
            .collect::<BTreeMap<_, _>>();
        let removed = before.saturating_sub(next.len());
        if removed > 0 {
            // 两日信号窗口先收敛，再裁剪两年新闻档案；两步都基于同一 committed 候选。
            self.facts = next;
        }
        let history_pruned = self.prune_historical_company_news(current_day)?;
        if removed > 0 && !history_pruned {
            self.state_hash = compute_state_hash(&self.facts, self.historical_log_binding())?;
        }
        Ok(removed)
    }

    fn prune_historical_company_news(
        &mut self,
        current_day: i64,
    ) -> Result<bool, PublicEventStoreErrorV1> {
        let cutoff = current_day.saturating_sub(HISTORICAL_NEWS_RETENTION_DAYS);
        if !self
            .historical_company_news
            .values()
            .any(|entry| entry.game_day() < cutoff)
        {
            return Ok(false);
        }
        let mut kept = BTreeMap::new();
        let mut story_cursors = BTreeMap::new();
        let mut log_hash = EMPTY_HISTORICAL_NEWS_LOG_HASH.to_owned();
        for (entry_id, entry) in &self.historical_company_news {
            if entry.game_day() < cutoff {
                continue;
            }
            let entry_hash = historical_news_entry_hash(entry)?;
            log_hash = xor_historical_news_log(&log_hash, &entry_hash)?;
            let story_key = historical_news_story_key(entry);
            update_historical_news_story_cursor(&mut story_cursors, story_key, entry);
            kept.insert(entry_id.clone(), entry.clone());
        }
        let state_hash =
            compute_state_hash(&self.facts, (!kept.is_empty()).then_some(log_hash.as_str()))?;
        self.historical_company_news = kept;
        self.historical_company_news_story_cursors = story_cursors;
        self.historical_company_news_log_hash = log_hash;
        self.state_hash = state_hash;
        Ok(true)
    }

    fn historical_log_binding(&self) -> Option<&str> {
        if self.historical_company_news.is_empty() {
            None
        } else {
            Some(&self.historical_company_news_log_hash)
        }
    }

    /// 把当前集合编码为严格规范快照。
    pub fn encode_snapshot(&self) -> Result<String, PublicEventStoreErrorV1> {
        if self.historical_company_news.is_empty() {
            let document = StoreDocument {
                schema_version: PUBLIC_EVENT_STORE_SCHEMA_VERSION,
                events: event_documents(&self.facts),
                state_hash: self.state_hash.clone(),
            };
            return serde_json::to_string(&document).map_err(|failure| {
                error(
                    PublicEventStoreErrorCodeV1::CanonicalHash,
                    format!("public event snapshot encoding failed: {failure}"),
                )
            });
        }
        let document = StoreDocumentV2 {
            schema_version: PUBLIC_EVENT_STORE_SCHEMA_VERSION_V2,
            events: event_documents(&self.facts),
            historical_company_news: self
                .historical_company_news
                .values()
                .map(HistoricalNewsDocument::from)
                .collect(),
            historical_company_news_log_hash: self.historical_company_news_log_hash.clone(),
            state_hash: self.state_hash.clone(),
        };
        serde_json::to_string(&document).map_err(|failure| {
            error(
                PublicEventStoreErrorCodeV1::CanonicalHash,
                format!("public event snapshot encoding failed: {failure}"),
            )
        })
    }

    /// 严格解码并校验规范快照。
    pub fn decode_snapshot(source: &str) -> Result<Self, PublicEventStoreErrorV1> {
        if source.is_empty() {
            return Err(error(
                PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                "public event snapshot is empty",
            ));
        }
        let value = serde_json::from_str::<serde_json::Value>(source).map_err(|failure| {
            error(
                PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                format!("public event snapshot JSON decoding failed: {failure}"),
            )
        })?;
        let schema_version = value
            .get("schemaVersion")
            .and_then(serde_json::Value::as_u64)
            .and_then(|version| u32::try_from(version).ok())
            .ok_or_else(|| {
                error(
                    PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                    "public event snapshot schemaVersion is missing",
                )
            })?;
        let store = match schema_version {
            PUBLIC_EVENT_STORE_SCHEMA_VERSION => {
                let document =
                    serde_json::from_value::<StoreDocument>(value).map_err(|failure| {
                        error(
                            PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                            format!("public event snapshot JSON decoding failed: {failure}"),
                        )
                    })?;
                Self::decode_document(document)?
            }
            PUBLIC_EVENT_STORE_SCHEMA_VERSION_V2 => {
                let document =
                    serde_json::from_value::<StoreDocumentV2>(value).map_err(|failure| {
                        error(
                            PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                            format!("public event snapshot JSON decoding failed: {failure}"),
                        )
                    })?;
                Self::decode_document_v2(document)?
            }
            version => {
                return Err(error(
                    PublicEventStoreErrorCodeV1::UnsupportedSchemaVersion,
                    format!("public event snapshot schemaVersion {version} is unsupported"),
                ))
            }
        };
        let canonical = store.encode_snapshot()?;
        if canonical != source {
            return Err(error(
                PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                "public event snapshot is not canonical",
            ));
        }
        Ok(store)
    }

    /// 将公开事件集合编码为版本化强类型二进制快照。
    pub fn encode_binary(&self) -> Result<Vec<u8>, PublicEventStoreErrorV1> {
        if self.historical_company_news.is_empty() {
            let document = StoreDocument {
                schema_version: PUBLIC_EVENT_STORE_SCHEMA_VERSION,
                events: event_documents(&self.facts),
                state_hash: self.state_hash.clone(),
            };
            return encode_binary_snapshot(
                BinarySnapshotKind::PublicEvents,
                &document,
                BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
            )
            .map_err(|failure| {
                error(
                    PublicEventStoreErrorCodeV1::CanonicalHash,
                    format!("public event binary snapshot encoding failed: {failure}"),
                )
            });
        }
        let document = StoreDocumentV2 {
            schema_version: PUBLIC_EVENT_STORE_SCHEMA_VERSION_V2,
            events: event_documents(&self.facts),
            historical_company_news: self
                .historical_company_news
                .values()
                .map(HistoricalNewsDocument::from)
                .collect(),
            historical_company_news_log_hash: self.historical_company_news_log_hash.clone(),
            state_hash: self.state_hash.clone(),
        };
        encode_binary_snapshot(
            BinarySnapshotKind::PublicEvents,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|failure| {
            error(
                PublicEventStoreErrorCodeV1::CanonicalHash,
                format!("public event binary snapshot encoding failed: {failure}"),
            )
        })
    }

    /// 严格解码并校验版本化强类型二进制公开事件快照。
    pub fn decode_binary(source: &[u8]) -> Result<Self, PublicEventStoreErrorV1> {
        // v2 在 v1 字段后追加历史新闻数组；先按 v2 解码，旧档缺少尾部字段时回退到 v1。
        // 两种结构都关闭尾随字节，因此不会把带 v2 字段的新快照误读成旧结构。
        match decode_binary_snapshot::<StoreDocumentV2>(
            BinarySnapshotKind::PublicEvents,
            source,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        ) {
            Ok(document) => Self::decode_document_v2(document),
            Err(v2_failure) => {
                let document = decode_binary_snapshot::<StoreDocument>(
                    BinarySnapshotKind::PublicEvents,
                    source,
                    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
                )
                .map_err(|_| {
                    error(
                        PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                        format!("public event binary snapshot decoding failed: {v2_failure}"),
                    )
                })?;
                Self::decode_document(document)
            }
        }
    }

    fn decode_document(document: StoreDocument) -> Result<Self, PublicEventStoreErrorV1> {
        if document.schema_version != PUBLIC_EVENT_STORE_SCHEMA_VERSION {
            return Err(error(
                PublicEventStoreErrorCodeV1::UnsupportedSchemaVersion,
                format!(
                    "public event snapshot schemaVersion {} is unsupported",
                    document.schema_version
                ),
            ));
        }
        let facts = decode_event_facts(document.events)?;
        let store = Self::from_facts(facts)?;
        if store.state_hash != document.state_hash {
            return Err(error(
                PublicEventStoreErrorCodeV1::StateHashMismatch,
                "public event snapshot stateHash does not match payload",
            ));
        }
        Ok(store)
    }

    fn decode_document_v2(document: StoreDocumentV2) -> Result<Self, PublicEventStoreErrorV1> {
        if document.schema_version != PUBLIC_EVENT_STORE_SCHEMA_VERSION_V2 {
            return Err(error(
                PublicEventStoreErrorCodeV1::UnsupportedSchemaVersion,
                format!(
                    "public event snapshot schemaVersion {} is unsupported",
                    document.schema_version
                ),
            ));
        }
        if document.historical_company_news.is_empty() {
            return Err(error(
                PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                "v2 public event snapshot must not persist an empty historical company news archive",
            ));
        }
        let facts = decode_event_facts(document.events)?;
        let mut fact_map = BTreeMap::new();
        for row in facts {
            merge_fact(&mut fact_map, row)?;
        }
        let mut historical = BTreeMap::new();
        let mut story_cursors = BTreeMap::new();
        let mut log_hash = EMPTY_HISTORICAL_NEWS_LOG_HASH.to_owned();
        let mut previous_entry_id: Option<String> = None;
        for row in document.historical_company_news {
            let entry = row.into_entry()?;
            let entry_id = entry.entry_id().to_owned();
            if let Some(previous) = previous_entry_id.as_deref() {
                if previous >= entry_id.as_str() {
                    return Err(error(
                        PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                        "historical company news entries are not strictly sorted",
                    ));
                }
            }
            previous_entry_id = Some(entry_id.clone());
            if historical.insert(entry_id, entry.clone()).is_some() {
                return Err(error(
                    PublicEventStoreErrorCodeV1::HashConflict,
                    "historical company news archive contains duplicate entry identity",
                ));
            }
            let entry_hash = historical_news_entry_hash(&entry)?;
            log_hash = xor_historical_news_log(&log_hash, &entry_hash)?;
            let story_key = historical_news_story_key(&entry);
            update_historical_news_story_cursor(&mut story_cursors, story_key, &entry);
        }
        if log_hash != document.historical_company_news_log_hash {
            return Err(error(
                PublicEventStoreErrorCodeV1::StateHashMismatch,
                "historical company news log hash does not match payload",
            ));
        }
        let state_hash = compute_state_hash(&fact_map, Some(&log_hash))?;
        if state_hash != document.state_hash {
            return Err(error(
                PublicEventStoreErrorCodeV1::StateHashMismatch,
                "public event snapshot stateHash does not match payload",
            ));
        }
        Ok(Self {
            facts: fact_map,
            historical_company_news: historical,
            historical_company_news_story_cursors: story_cursors,
            historical_company_news_log_hash: log_hash,
            state_hash,
        })
    }
}

fn merge_fact(
    facts: &mut BTreeMap<String, PublicEventFactV1>,
    fact: PublicEventFactV1,
) -> Result<PublicEventRecordOutcomeV1, PublicEventStoreErrorV1> {
    if !fact.signal_eligible {
        return Ok(PublicEventRecordOutcomeV1::IgnoredDiagnostic);
    }
    let source_hash = fact.source_hash.clone();
    let Some(existing) = facts.get(&source_hash) else {
        facts.insert(source_hash, fact);
        return Ok(PublicEventRecordOutcomeV1::Added);
    };
    if !existing.same_observation_payload(&fact) {
        return Err(error(
            PublicEventStoreErrorCodeV1::HashConflict,
            format!("public event source hash conflicts with stored payload: {source_hash}"),
        ));
    }
    let earliest = existing.game_day.min(fact.game_day);
    if earliest == existing.game_day && existing.signal_eligible {
        return Ok(PublicEventRecordOutcomeV1::Duplicate);
    }
    let mut merged = existing.clone();
    merged.game_day = earliest;
    merged.signal_eligible = true;
    facts.insert(source_hash, merged);
    Ok(PublicEventRecordOutcomeV1::UpdatedFirstObservedDay)
}

fn compute_state_hash(
    facts: &BTreeMap<String, PublicEventFactV1>,
    historical_company_news_log_hash: Option<&str>,
) -> Result<String, PublicEventStoreErrorV1> {
    let mut writer = CanonicalWriter::new(PUBLIC_EVENT_STORE_HASH_DOMAIN_V1).map_err(canonical)?;
    // 哈希域与 schemaVersion 常量保持 v1 不变：历史档案为空时旧快照的 stateHash
    // 必须逐位一致；只有历史档案非空时才在末尾追加新的绑定字段。
    writer
        .unsigned_int("schemaVersion", PUBLIC_EVENT_STORE_SCHEMA_VERSION)
        .map_err(canonical)?;
    let count = u32::try_from(facts.len()).map_err(|_| {
        error(
            PublicEventStoreErrorCodeV1::CanonicalHash,
            "public event count exceeds canonical range",
        )
    })?;
    writer
        .unsigned_int("eventCount", count)
        .map_err(canonical)?;
    for fact in facts.values() {
        writer
            .hash_reference("sourceHash", &fact.source_hash)
            .map_err(canonical)?;
        writer
            .signed_long("gameDay", fact.game_day)
            .map_err(canonical)?;
        writer.text("eventType").map_err(canonical)?;
        writer.text(&fact.event_type).map_err(canonical)?;
        writer.text("eventId").map_err(canonical)?;
        writer.text(&fact.event_id).map_err(canonical)?;
        writer.text("stage").map_err(canonical)?;
        writer.text(&fact.stage).map_err(canonical)?;
        writer.text("marketId").map_err(canonical)?;
        writer.text(&fact.market_id).map_err(canonical)?;
        writer.text("factionId").map_err(canonical)?;
        writer.text(&fact.faction_id).map_err(canonical)?;
        let related = fact
            .related_commodity_ids
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        writer
            .text_list("relatedCommodityIds", &related)
            .map_err(canonical)?;
        let update_count = u32::try_from(fact.price_updates.len()).map_err(|_| {
            error(
                PublicEventStoreErrorCodeV1::CanonicalHash,
                "public event price update count exceeds canonical range",
            )
        })?;
        writer
            .unsigned_int("priceUpdateCount", update_count)
            .map_err(canonical)?;
        for update in &fact.price_updates {
            writer
                .hash_reference("sourceHash", &update.source_hash)
                .map_err(canonical)?;
            writer.text("marketId").map_err(canonical)?;
            writer.text(&update.market_id).map_err(canonical)?;
            writer.text("commodityId").map_err(canonical)?;
            writer.text(&update.commodity_id).map_err(canonical)?;
            writer.text("state").map_err(canonical)?;
            writer.text(update.state.as_str()).map_err(canonical)?;
            writer
                .optional_signed_long("supplyPriceRaw", update.supply_price_raw)
                .map_err(canonical)?;
            writer
                .optional_signed_long("demandPriceRaw", update.demand_price_raw)
                .map_err(canonical)?;
            writer
                .optional_signed_long("demandRaw", update.demand_raw)
                .map_err(canonical)?;
            writer
                .optional_signed_long("availableRaw", update.available_raw)
                .map_err(canonical)?;
            writer
                .signed_long("timestamp", update.timestamp)
                .map_err(canonical)?;
        }
    }
    if let Some(historical_log_hash) = historical_company_news_log_hash {
        writer
            .hash_reference("historicalCompanyNewsLogHash", historical_log_hash)
            .map_err(canonical)?;
    }
    Ok(writer.finish_hex())
}

fn event_documents(facts: &BTreeMap<String, PublicEventFactV1>) -> Vec<EventDocument> {
    facts.values().cloned().map(EventDocument::from).collect()
}

fn decode_event_facts(
    rows: Vec<EventDocument>,
) -> Result<Vec<PublicEventFactV1>, PublicEventStoreErrorV1> {
    let mut facts = Vec::with_capacity(rows.len());
    for row in rows {
        let expected_source_hash = row.source_hash.clone();
        let fact = row.into_fact()?;
        if fact.source_hash != expected_source_hash {
            return Err(error(
                PublicEventStoreErrorCodeV1::HashConflict,
                format!(
                    "public event source hash does not match payload: {}",
                    expected_source_hash
                ),
            ));
        }
        facts.push(fact);
    }
    Ok(facts)
}

fn historical_news_story_key(entry: &CompanyNewsArchiveEntryV1) -> String {
    // 普通信号按原 sourceId 分组；Intel 演示键去掉细粒度阶段号，只按“集结/进行/控制/结束”
    // 这类重大阶段分组，防止同一场远征因内部 stage 前进而在几天内连发多篇。
    let source_key = historical_news_cooldown_source_id(entry.source_id());
    format!(
        "{}|{}|{}|{}",
        entry.company_id(),
        source_key,
        entry.signal_kind().unwrap_or(""),
        entry.market_id().unwrap_or("")
    )
}

fn historical_news_cooldown_source_id(source_id: &str) -> String {
    let Some(rest) = source_id.strip_prefix("editorial.v1.") else {
        return source_id.to_owned();
    };
    let mut parts = rest.split('.');
    let (Some(event_type), Some(stage), Some(faction), None) =
        (parts.next(), parts.next(), parts.next(), parts.next())
    else {
        return source_id.to_owned();
    };
    format!(
        "editorial.v1.{}.{}.{}",
        event_type,
        historical_news_editorial_cooldown_phase(stage),
        faction
    )
}

fn historical_news_editorial_cooldown_phase(stage: &str) -> &'static str {
    let value = stage.to_ascii_lowercase();
    if value.contains("sleeper") || value.contains("dormant") || value.contains("latent") {
        return "dormant";
    }
    if value.contains("prepare")
        || value.contains("spawn")
        || value.contains("assemble")
        || value.contains("travel")
        || value.contains("approach")
        || value.contains("enroute")
        || value.contains("inbound")
        || value.contains("outbound")
        || matches!(value.as_str(), "stage_0" | "stage_1")
    {
        return "approach";
    }
    if value.contains("large") || value.contains("tier") || value.contains("fortified") {
        return "established";
    }
    if value.contains("occupy")
        || value.contains("capture")
        || value.contains("secure")
        || value == "stage_6"
    {
        return "securing";
    }
    if value.contains("return")
        || value.contains("withdraw")
        || value.contains("complete")
        || value.contains("succeed")
        || matches!(value.as_str(), "stage_7" | "stage_8")
    {
        return "resolved";
    }
    "active"
}

fn historical_news_pressure_changed_materially(previous: i64, next: i64) -> bool {
    if previous == next {
        return false;
    }
    previous.signum() != next.signum()
        || previous.unsigned_abs().abs_diff(next.unsigned_abs())
            >= HISTORICAL_NEWS_MATERIAL_PRESSURE_CHANGE_BPS as u64
}

fn update_historical_news_story_cursor(
    cursors: &mut BTreeMap<String, HistoricalNewsStoryCursorV1>,
    story_key: String,
    entry: &CompanyNewsArchiveEntryV1,
) {
    let next = HistoricalNewsStoryCursorV1 {
        latest_day: entry.game_day(),
        effective_pressure_delta_bps: entry.effective_pressure_delta_bps().unwrap_or(0),
    };
    if cursors
        .get(&story_key)
        .is_none_or(|current| next.latest_day > current.latest_day)
    {
        cursors.insert(story_key, next);
    }
}

/**
 * 把结构化公开事件压缩成稳定、可持久化的新闻演示键。
 *
 * <p>现有档案只保留 `sourceId` 作为开放稳定标识，因此把事件类型、行动阶段和发起势力编码为
 * `editorial.v1.<eventType>.<stage>.<faction>`。三段都限制为小写 ASCII 字母数字、下划线和连字符，
 * 避免不同语言或任意事件文本污染选槽哈希；总长度受各段上限约束，始终不超过档案 160 字节上限。
 * 该键只用于展示与冷却分组，不承担身份：归档身份仍由公司、`PUBLIC_SIGNAL` 与 `sourceHash` 决定。
 */
fn historical_news_editorial_source_id(fact: &PublicEventFactV1) -> String {
    format!(
        "editorial.v1.{}.{}.{}",
        historical_news_token(fact.event_type(), 56, "event"),
        historical_news_token(fact.stage(), 28, "stage"),
        historical_news_token(fact.faction_id(), 32, "unknown")
    )
}

fn historical_news_is_intel_event(event_type: &str) -> bool {
    event_type.trim().to_ascii_lowercase().starts_with("intel_")
}

fn historical_news_token(value: &str, max_length: usize, fallback: &str) -> String {
    let mut output = String::new();
    for character in value.chars() {
        let lower = character.to_ascii_lowercase();
        if lower.is_ascii_alphanumeric() || lower == '_' || lower == '-' {
            // 用饱和减法表达剩余容量，避免 usize 相加溢出且保持原有截断位置。
            if lower.len_utf8() <= max_length.saturating_sub(output.len()) {
                output.push(lower);
            }
        } else if !output.ends_with('_') && output.len() < max_length {
            output.push('_');
        }
    }
    let trimmed = output.trim_matches('_');
    if trimmed.is_empty() {
        fallback.to_owned()
    } else {
        trimmed.to_owned()
    }
}

fn historical_news_entry_hash(
    entry: &CompanyNewsArchiveEntryV1,
) -> Result<String, PublicEventStoreErrorV1> {
    let mut writer = CanonicalWriter::new(HISTORICAL_NEWS_ENTRY_HASH_DOMAIN).map_err(canonical)?;
    writer.text(entry.company_id()).map_err(canonical)?;
    writer
        .optional_text("marketId", entry.market_id())
        .map_err(canonical)?;
    writer
        .signed_long("gameDay", entry.game_day())
        .map_err(canonical)?;
    writer
        .signed_long("tick", entry.tick())
        .map_err(canonical)?;
    writer.text(entry.kind().as_str()).map_err(canonical)?;
    writer.text(entry.source_id()).map_err(canonical)?;
    writer
        .hash_reference("sourceHash", entry.source_hash())
        .map_err(canonical)?;
    writer
        .optional_text("signalKind", entry.signal_kind())
        .map_err(canonical)?;
    writer
        .optional_signed_long(
            "effectivePressureDeltaBps",
            entry.effective_pressure_delta_bps(),
        )
        .map_err(canonical)?;
    writer
        .optional_text("lifecycleReason", entry.lifecycle_reason())
        .map_err(canonical)?;
    Ok(writer.finish_hex())
}

fn xor_historical_news_log(
    current: &str,
    entry_hash: &str,
) -> Result<String, PublicEventStoreErrorV1> {
    if current.len() != 64 || entry_hash.len() != 64 {
        return Err(error(
            PublicEventStoreErrorCodeV1::CanonicalHash,
            "historical company news hash length is invalid",
        ));
    }
    let mut writer = CanonicalWriter::new(HISTORICAL_NEWS_LOG_DOMAIN).map_err(canonical)?;
    writer
        .hash_reference("entryHash", entry_hash)
        .map_err(canonical)?;
    let item = writer.finish_hex();
    let mut output = String::with_capacity(64);
    const HEX_DIGITS: &[u8; 16] = b"0123456789abcdef";
    for (left, right) in current.bytes().zip(item.bytes()) {
        let value = hex_nibble(left)? ^ hex_nibble(right)?;
        output.push(char::from(
            HEX_DIGITS.get(usize::from(value)).copied().unwrap_or(b'0'),
        ));
    }
    Ok(output)
}

fn hex_nibble(value: u8) -> Result<u8, PublicEventStoreErrorV1> {
    b"0123456789abcdef"
        .iter()
        .position(|digit| *digit == value)
        .and_then(|index| u8::try_from(index).ok())
        .ok_or_else(|| {
            error(
                PublicEventStoreErrorCodeV1::CanonicalHash,
                "historical company news hash is not lower-case hexadecimal",
            )
        })
}

fn event_source_hash(
    event_type: &str,
    event_id: &str,
    stage: &str,
    market_id: &str,
    faction_id: &str,
    related_commodity_ids: &[String],
    price_updates: &[PublicPriceUpdateFactV1],
) -> String {
    let mut digest = Sha256::new();
    for value in [
        PUBLIC_EVENT_HASH_DOMAIN_V2,
        event_type,
        event_id,
        stage,
        market_id,
        faction_id,
    ] {
        update_length_prefixed_text(&mut digest, value);
    }
    update_length_prefixed_text(&mut digest, &related_commodity_ids.len().to_string());
    for commodity_id in related_commodity_ids {
        update_length_prefixed_text(&mut digest, commodity_id);
    }
    update_length_prefixed_text(&mut digest, &price_updates.len().to_string());
    for update in price_updates {
        update_length_prefixed_text(&mut digest, &update.source_hash);
    }
    lower_hex(digest.finalize().as_slice())
}

fn update_length_prefixed_text(digest: &mut Sha256, value: &str) {
    let bytes = value.as_bytes();
    let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
    digest.update(length.to_be_bytes());
    digest.update(bytes);
}

fn lower_hex(bytes: &[u8]) -> String {
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}

fn normalize_event_type(value: &str) -> Result<String, PublicEventStoreErrorV1> {
    Ok(normalize_event_text(value, "eventType")?.to_lowercase())
}

fn normalize_event_text(value: &str, label: &str) -> Result<String, PublicEventStoreErrorV1> {
    let trimmed = trim_ascii_whitespace(value);
    if trimmed.is_empty()
        || trimmed.encode_utf16().count() > MAX_EVENT_TEXT_UTF16_UNITS
        || trimmed.chars().any(char::is_control)
    {
        return Err(invalid(format!(
            "{label} must be non-empty structured text"
        )));
    }
    Ok(trimmed.to_owned())
}

fn normalize_stage(value: &str) -> Result<String, PublicEventStoreErrorV1> {
    let trimmed = trim_ascii_whitespace(value);
    if trimmed.chars().any(char::is_control) {
        return Err(invalid("stage must not contain control characters"));
    }
    Ok(trimmed.to_lowercase())
}

fn normalize_required_stable_id(
    value: &str,
    maximum_length: usize,
    label: &str,
) -> Result<String, PublicEventStoreErrorV1> {
    let normalized = normalize_optional_stable_id(value, maximum_length, label)?;
    if normalized.is_empty() {
        return Err(invalid(format!(
            "{label} must be a stable lower-case identifier"
        )));
    }
    Ok(normalized)
}

fn normalize_optional_stable_id(
    value: &str,
    maximum_length: usize,
    label: &str,
) -> Result<String, PublicEventStoreErrorV1> {
    let normalized = trim_ascii_whitespace(value).to_lowercase();
    if normalized.is_empty() {
        return Ok(normalized);
    }
    if normalized.len() > maximum_length || !is_stable_id(&normalized) {
        return Err(invalid(format!(
            "{label} must be a stable lower-case identifier"
        )));
    }
    Ok(normalized)
}

fn normalize_related_commodity_ids(
    values: &[String],
) -> Result<Vec<String>, PublicEventStoreErrorV1> {
    let mut ordered = BTreeSet::new();
    for value in values {
        let normalized = trim_ascii_whitespace(value).to_lowercase();
        if normalized.is_empty() {
            continue;
        }
        if normalized.len() > MAX_COMMODITY_ID_LENGTH || !is_stable_id(&normalized) {
            return Err(invalid(
                "relatedCommodityIds contains an unstable identifier",
            ));
        }
        ordered.insert(normalized);
    }
    Ok(ordered.into_iter().collect())
}

fn trim_ascii_whitespace(value: &str) -> &str {
    value.trim_matches(|character: char| u32::from(character) <= 0x20)
}

fn is_stable_id(value: &str) -> bool {
    let Some(first) = value.bytes().next() else {
        return false;
    };
    if !first.is_ascii_lowercase() {
        return false;
    }
    value.bytes().skip(1).all(|byte| {
        byte.is_ascii_lowercase()
            || byte.is_ascii_digit()
            || matches!(byte, b'_' | b'.' | b':' | b'-')
    })
}

fn invalid(detail: impl Into<String>) -> PublicEventStoreErrorV1 {
    error(PublicEventStoreErrorCodeV1::InvalidInput, detail)
}

fn canonical(failure: sxb_canonical::CanonicalError) -> PublicEventStoreErrorV1 {
    error(
        PublicEventStoreErrorCodeV1::CanonicalHash,
        format!("public event canonical hash failed: {failure}"),
    )
}

fn error(code: PublicEventStoreErrorCodeV1, detail: impl Into<String>) -> PublicEventStoreErrorV1 {
    PublicEventStoreErrorV1 {
        code,
        detail: detail.into(),
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct StoreDocument {
    schema_version: u32,
    events: Vec<EventDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct StoreDocumentV2 {
    schema_version: u32,
    events: Vec<EventDocument>,
    historical_company_news: Vec<HistoricalNewsDocument>,
    historical_company_news_log_hash: String,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct HistoricalNewsDocument {
    company_id: String,
    market_id: String,
    game_day: i64,
    tick: i64,
    source_id: String,
    signal_kind: String,
    source_hash: String,
    effective_pressure_delta_bps: i64,
}

impl From<&CompanyNewsArchiveEntryV1> for HistoricalNewsDocument {
    fn from(entry: &CompanyNewsArchiveEntryV1) -> Self {
        Self {
            company_id: entry.company_id().to_owned(),
            market_id: entry.market_id().unwrap_or("").to_owned(),
            game_day: entry.game_day(),
            tick: entry.tick(),
            source_id: entry.source_id().to_owned(),
            signal_kind: entry.signal_kind().unwrap_or("").to_owned(),
            source_hash: entry.source_hash().to_owned(),
            effective_pressure_delta_bps: entry.effective_pressure_delta_bps().unwrap_or(0),
        }
    }
}

impl HistoricalNewsDocument {
    fn into_entry(self) -> Result<CompanyNewsArchiveEntryV1, PublicEventStoreErrorV1> {
        CompanyNewsArchiveEntryV1::new(
            self.company_id,
            (!self.market_id.is_empty()).then_some(self.market_id),
            self.game_day,
            self.tick,
            "PUBLIC_SIGNAL",
            self.source_id,
            self.source_hash,
            (!self.signal_kind.is_empty()).then_some(self.signal_kind),
            Some(self.effective_pressure_delta_bps),
            None,
        )
        .map_err(|failure| {
            invalid(format!(
                "historical company news entry is invalid: {failure}"
            ))
        })
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EventDocument {
    source_hash: String,
    game_day: i64,
    signal_eligible: bool,
    event_type: String,
    event_id: String,
    stage: String,
    market_id: String,
    faction_id: String,
    related_commodity_ids: Vec<String>,
    price_updates: Vec<PriceUpdateDocument>,
}

impl From<PublicEventFactV1> for EventDocument {
    fn from(value: PublicEventFactV1) -> Self {
        Self {
            source_hash: value.source_hash,
            game_day: value.game_day,
            signal_eligible: value.signal_eligible,
            event_type: value.event_type,
            event_id: value.event_id,
            stage: value.stage,
            market_id: value.market_id,
            faction_id: value.faction_id,
            related_commodity_ids: value.related_commodity_ids,
            price_updates: value
                .price_updates
                .into_iter()
                .map(PriceUpdateDocument::from)
                .collect(),
        }
    }
}

impl EventDocument {
    fn into_fact(self) -> Result<PublicEventFactV1, PublicEventStoreErrorV1> {
        let mut price_updates = Vec::with_capacity(self.price_updates.len());
        for row in self.price_updates {
            price_updates.push(row.into_fact()?);
        }
        PublicEventFactV1::new(
            self.game_day,
            self.signal_eligible,
            &self.event_type,
            &self.event_id,
            &self.stage,
            &self.market_id,
            &self.faction_id,
            &self.related_commodity_ids,
            price_updates,
        )
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PriceUpdateDocument {
    source_hash: String,
    market_id: String,
    commodity_id: String,
    state: String,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    demand_raw: Option<i64>,
    available_raw: Option<i64>,
    timestamp: i64,
}

impl From<PublicPriceUpdateFactV1> for PriceUpdateDocument {
    fn from(value: PublicPriceUpdateFactV1) -> Self {
        Self {
            source_hash: value.source_hash,
            market_id: value.market_id,
            commodity_id: value.commodity_id,
            state: value.state.as_str().to_owned(),
            supply_price_raw: value.supply_price_raw,
            demand_price_raw: value.demand_price_raw,
            demand_raw: value.demand_raw,
            available_raw: value.available_raw,
            timestamp: value.timestamp,
        }
    }
}

impl PriceUpdateDocument {
    fn into_fact(self) -> Result<PublicPriceUpdateFactV1, PublicEventStoreErrorV1> {
        let state = PublicPriceUpdateStateV1::parse(&self.state)?;
        let fact = PublicPriceUpdateFactV1::new(
            &self.market_id,
            &self.commodity_id,
            state,
            self.supply_price_raw,
            self.demand_price_raw,
            self.demand_raw,
            self.available_raw,
            self.timestamp,
        )?;
        if fact.source_hash != self.source_hash {
            return Err(error(
                PublicEventStoreErrorCodeV1::HashConflict,
                format!(
                    "price update source hash does not match payload: {}",
                    self.source_hash
                ),
            ));
        }
        Ok(fact)
    }
}

#[cfg(test)]
mod tests {
    use super::{
        historical_news_cooldown_source_id, historical_news_pressure_changed_materially,
        PublicEventFactV1, PublicEventRecordOutcomeV1, PublicEventStoreErrorCodeV1,
        PublicEventStoreV1, PublicPriceUpdateFactV1, PublicPriceUpdateStateV1,
    };
    use sha2::{Digest, Sha256};

    const LONG_RUN_DAYS: usize = 1_000;
    const DAILY_EVENTS: usize = 10;
    const LONG_RUN_SEED: u64 = 0x5eed_a11c_e001_2026;
    const RESTORE_CHECK_DAYS: [usize; 10] = [99, 199, 299, 399, 499, 599, 699, 799, 899, 999];
    const WINDOW_STABLE_FROM_DAY: usize = 101;
    const EXPECTED_FINAL_STATE_HASH: &str =
        "4546654f02be9af42758ce0f4321002f1bd699b82c94887f90e62e654d6619bf";
    const EXPECTED_TRAJECTORY_HASH: &str =
        "64ba069b94551c2cb8df3b1f34b47401061c1423bfc10416a7a0322d91df71ed";
    const EXPECTED_STABLE_SNAPSHOT_LEN: usize = 12_363;

    #[derive(Clone, Copy)]
    struct LongRunRng {
        state: u64,
    }

    impl LongRunRng {
        const fn new(seed: u64) -> Self {
            Self { state: seed }
        }

        fn next_u64(&mut self) -> u64 {
            self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
            let mut value = self.state;
            value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
            value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
            value ^ (value >> 31)
        }

        fn bounded(&mut self, upper: usize) -> usize {
            let modulus = u64::try_from(upper).unwrap_or(u64::MAX).max(1);
            let remainder = self.next_u64().checked_rem(modulus).unwrap_or_default();
            usize::try_from(remainder).unwrap_or(0)
        }
    }

    #[derive(Default)]
    struct LongRunCounters {
        added: usize,
        updated_first_observed_day: usize,
        duplicate: usize,
        ignored_diagnostic: usize,
        evicted: usize,
    }

    fn long_run_event(
        payload_day: i64,
        observed_day: i64,
        slot: usize,
        signal_eligible: bool,
    ) -> Result<PublicEventFactV1, Box<dyn std::error::Error>> {
        let day_seed = u64::try_from(payload_day)?;
        let slot_seed = u64::try_from(slot)?;
        let mut rng = LongRunRng::new(
            LONG_RUN_SEED
                ^ day_seed.wrapping_mul(0x517c_c1b7_2722_0a95)
                ^ slot_seed.wrapping_mul(0x9e37_79b9_7f4a_7c15),
        );
        let event_types = [
            "market.transaction",
            "facility.status",
            "convoy.arrival",
            "price.signal",
        ];
        let event_type = event_types
            .get(slot.checked_rem(event_types.len()).unwrap_or_default())
            .copied()
            .unwrap_or(event_types[0]);
        let event_id = format!("event-{payload_day:04}-{slot:02}-{:02x}", rng.bounded(256));
        let stage = if slot % 2 == 0 {
            "signal-attention"
        } else {
            "capital-cycle"
        };
        let market_id = format!("market-{:02}", rng.bounded(16));
        let faction_id = format!("faction-{:02}", rng.bounded(16));
        let commodity_base = rng.bounded(62);
        let related_commodity_ids = vec![
            format!("commodity-{:02}", commodity_base.saturating_add(2)),
            format!("commodity-{:02}", commodity_base),
            format!("commodity-{:02}", commodity_base.saturating_add(1)),
        ];
        let update_count = match slot % 4 {
            0 => 2,
            1 | 2 => 1,
            _ => 0,
        };
        let mut price_updates = Vec::with_capacity(update_count);
        for update_index in 0..update_count {
            let state = match slot
                .saturating_add(update_index)
                .checked_rem(4)
                .unwrap_or_default()
            {
                0 => PublicPriceUpdateStateV1::Cheap,
                1 => PublicPriceUpdateStateV1::Expensive,
                2 => PublicPriceUpdateStateV1::Normal,
                _ => PublicPriceUpdateStateV1::Unknown,
            };
            let mut next_value =
                || 100_i64.saturating_add(i64::try_from(rng.bounded(900)).unwrap_or_default());
            let (supply_price_raw, demand_price_raw, demand_raw, available_raw) = match slot
                .saturating_add(update_index)
                .checked_rem(5)
                .unwrap_or_default()
            {
                0 => (
                    Some(next_value()),
                    Some(next_value()),
                    Some(next_value()),
                    Some(next_value()),
                ),
                1 => (Some(next_value()), None, Some(next_value()), None),
                2 => (None, Some(next_value()), None, Some(next_value())),
                3 => (Some(next_value()), Some(next_value()), None, None),
                _ => (None, None, Some(next_value()), Some(next_value())),
            };
            let timestamp = 1_000_000_i64
                .checked_add(payload_day.saturating_mul(100))
                .and_then(|base| {
                    base.checked_add(
                        i64::try_from(slot.saturating_mul(10).saturating_add(update_index)).ok()?,
                    )
                })
                .ok_or("long-run timestamp overflow")?;
            price_updates.push(PublicPriceUpdateFactV1::new(
                &format!("market-{:02}", rng.bounded(16)),
                &format!("commodity-{:02}", rng.bounded(64)),
                state,
                supply_price_raw,
                demand_price_raw,
                demand_raw,
                available_raw,
                timestamp,
            )?);
        }
        Ok(PublicEventFactV1::new(
            observed_day,
            signal_eligible,
            event_type,
            &event_id,
            stage,
            &market_id,
            &faction_id,
            &related_commodity_ids,
            price_updates,
        )?)
    }

    fn count_outcome(outcome: PublicEventRecordOutcomeV1, counters: &mut LongRunCounters) {
        match outcome {
            PublicEventRecordOutcomeV1::Added => {
                counters.added = counters.added.saturating_add(1);
            }
            PublicEventRecordOutcomeV1::UpdatedFirstObservedDay => {
                counters.updated_first_observed_day =
                    counters.updated_first_observed_day.saturating_add(1);
            }
            PublicEventRecordOutcomeV1::Duplicate => {
                counters.duplicate = counters.duplicate.saturating_add(1);
            }
            PublicEventRecordOutcomeV1::IgnoredDiagnostic => {
                counters.ignored_diagnostic = counters.ignored_diagnostic.saturating_add(1);
            }
        }
    }

    fn apply_long_run_day(
        store: &mut PublicEventStoreV1,
        day: usize,
        permuted: bool,
        counters: &mut LongRunCounters,
    ) -> Result<(), Box<dyn std::error::Error>> {
        let day_value = i64::try_from(day)?;
        let state_before_diagnostic = store.state_hash().to_owned();
        let diagnostic = long_run_event(day_value, day_value, 9, false)?;
        let diagnostic_outcome = store.record_fact(diagnostic)?;
        assert_eq!(
            diagnostic_outcome,
            PublicEventRecordOutcomeV1::IgnoredDiagnostic
        );
        count_outcome(diagnostic_outcome, counters);
        assert_eq!(store.state_hash(), state_before_diagnostic);

        let normal_events = (0..DAILY_EVENTS - 1)
            .map(|slot| long_run_event(day_value, day_value, slot, true))
            .collect::<Result<Vec<_>, _>>()?;
        let future_observation = long_run_event(day_value, day_value.saturating_add(1), 9, true)?;
        let earlier_observation = long_run_event(day_value, day_value, 9, true)?;

        let mut merged_facts = if day == 0 {
            Vec::new()
        } else {
            store.observations_for_signal(day_value.saturating_sub(1))?
        };
        if permuted {
            merged_facts.reverse();
            merged_facts.extend(normal_events.iter().rev().cloned());
            merged_facts.push(earlier_observation);
            *store = PublicEventStoreV1::from_facts(merged_facts)?;
            counters.added = counters.added.saturating_add(DAILY_EVENTS);
            let outcome = store.record_fact(future_observation)?;
            assert_eq!(outcome, PublicEventRecordOutcomeV1::Duplicate);
            count_outcome(outcome, counters);
        } else {
            merged_facts.extend(normal_events.iter().cloned());
            merged_facts.push(future_observation);
            *store = PublicEventStoreV1::from_facts(merged_facts)?;
            counters.added = counters.added.saturating_add(DAILY_EVENTS);
            let outcome = store.record_fact(earlier_observation)?;
            assert_eq!(outcome, PublicEventRecordOutcomeV1::UpdatedFirstObservedDay);
            count_outcome(outcome, counters);
        }

        let duplicate = store.record_fact(normal_events[0].clone())?;
        assert_eq!(duplicate, PublicEventRecordOutcomeV1::Duplicate);
        count_outcome(duplicate, counters);
        if day > 0 {
            let previous_day = i64::try_from(day.saturating_sub(1))?;
            let previous_duplicate =
                store.record_fact(long_run_event(previous_day, previous_day, 0, true)?)?;
            assert_eq!(previous_duplicate, PublicEventRecordOutcomeV1::Duplicate);
            count_outcome(previous_duplicate, counters);
        }

        let expected_removed = if day >= 2 { DAILY_EVENTS } else { 0 };
        let removed = store.advance_to_day(day_value)?;
        assert_eq!(removed, expected_removed);
        counters.evicted = counters.evicted.saturating_add(removed);
        let window = store.observations_for_signal(day_value)?;
        assert_eq!(store.len(), window.len());
        assert_eq!(store.len(), if day == 0 { 10 } else { 20 });
        let earliest = day_value.saturating_sub(1);
        let mut previous_key: Option<(&str, &str, &str)> = None;
        for event in &window {
            assert!(event.game_day() >= earliest);
            assert!(event.game_day() <= day_value);
            let key = (event.event_type(), event.event_id(), event.source_hash());
            if let Some(previous) = previous_key {
                assert!(previous <= key);
            }
            previous_key = Some(key);
        }
        Ok(())
    }

    fn flip_marker_character(
        source: &str,
        marker: &str,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let offset = source
            .find(marker)
            .ok_or("marker is missing")?
            .saturating_add(marker.len());
        let original = source[offset..]
            .chars()
            .next()
            .ok_or("marker has no value")?;
        let replacement = if original == '0' { '1' } else { '0' };
        let mut changed = String::with_capacity(source.len());
        changed.push_str(&source[..offset]);
        changed.push(replacement);
        changed.push_str(&source[offset.saturating_add(original.len_utf8())..]);
        Ok(changed)
    }

    fn verify_fail_closed_during_long_run(
        store: &mut PublicEventStoreV1,
        day: i64,
    ) -> Result<(), Box<dyn std::error::Error>> {
        let encoded = store.encode_snapshot()?;
        let state_hash = store.state_hash().to_owned();

        let invalid_date = PublicEventFactV1::new(
            -1,
            true,
            "market.transaction",
            "negative-date",
            "signal-attention",
            "",
            "",
            &[],
            Vec::new(),
        )
        .err()
        .ok_or("negative public event day was accepted")?;
        assert_eq!(
            invalid_date.code(),
            PublicEventStoreErrorCodeV1::InvalidInput
        );
        assert_eq!(
            store
                .observations_for_signal(-1)
                .err()
                .ok_or("negative current day was accepted")?
                .code(),
            PublicEventStoreErrorCodeV1::InvalidInput
        );
        assert_eq!(
            store
                .advance_to_day(-1)
                .err()
                .ok_or("negative advance day was accepted")?
                .code(),
            PublicEventStoreErrorCodeV1::InvalidInput
        );

        let mut conflicting = store
            .observations_for_signal(day)?
            .into_iter()
            .next()
            .ok_or("long-run window is unexpectedly empty")?;
        conflicting.event_id = format!("{}-conflict", conflicting.event_id);
        let conflict = store
            .record_fact(conflicting)
            .err()
            .ok_or("same source hash with changed payload was accepted")?;
        assert_eq!(conflict.code(), PublicEventStoreErrorCodeV1::HashConflict);
        assert_eq!(store.encode_snapshot()?, encoded);
        assert_eq!(store.state_hash(), state_hash);

        let state_hash_marker = "\"stateHash\":\"";
        let tampered_state_hash = flip_marker_character(&encoded, state_hash_marker)?;
        let error = PublicEventStoreV1::decode_snapshot(&tampered_state_hash)
            .err()
            .ok_or("tampered state hash was accepted")?;
        assert_eq!(error.code(), PublicEventStoreErrorCodeV1::StateHashMismatch);

        let source_hash_marker = "\"sourceHash\":\"";
        let tampered_source_hash = flip_marker_character(&encoded, source_hash_marker)?;
        let error = PublicEventStoreV1::decode_snapshot(&tampered_source_hash)
            .err()
            .ok_or("tampered source hash was accepted")?;
        assert_eq!(error.code(), PublicEventStoreErrorCodeV1::HashConflict);

        let game_day_marker = "\"gameDay\":";
        let game_day_start = encoded
            .find(game_day_marker)
            .ok_or("gameDay marker is missing")?
            .saturating_add(game_day_marker.len());
        let digit_count = encoded[game_day_start..]
            .find(|character: char| !character.is_ascii_digit())
            .ok_or("gameDay digits are missing")?;
        let damaged_date = format!(
            "{}-1{}",
            &encoded[..game_day_start],
            &encoded[game_day_start.saturating_add(digit_count)..]
        );
        let error = PublicEventStoreV1::decode_snapshot(&damaged_date)
            .err()
            .ok_or("negative snapshot date was accepted")?;
        assert_eq!(error.code(), PublicEventStoreErrorCodeV1::InvalidInput);

        let error = PublicEventStoreV1::decode_snapshot(&format!(" {encoded}"))
            .err()
            .ok_or("noncanonical snapshot was accepted")?;
        assert_eq!(
            error.code(),
            PublicEventStoreErrorCodeV1::NonCanonicalSnapshot
        );
        assert_eq!(store.encode_snapshot()?, encoded);
        assert_eq!(store.state_hash(), state_hash);
        Ok(())
    }

    fn update_trajectory(digest: &mut Sha256, store: &PublicEventStoreV1) {
        digest.update(store.state_hash().as_bytes());
        digest.update(store.len().to_le_bytes());
    }

    fn lower_hex(bytes: &[u8]) -> String {
        let mut output = String::with_capacity(bytes.len().saturating_mul(2));
        for byte in bytes {
            output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
            output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
        }
        output
    }

    fn fact(
        day: i64,
        eligible: bool,
        event_id: &str,
    ) -> Result<PublicEventFactV1, super::PublicEventStoreErrorV1> {
        PublicEventFactV1::new(
            day,
            eligible,
            "listener.player_market_transaction",
            event_id,
            "signal_attention",
            "market-a",
            "hegemony",
            &["food".to_owned()],
            Vec::new(),
        )
    }

    #[test]
    fn facts_are_idempotent_and_keep_earliest_observation_day(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let first = fact(12, true, "event-a")?;
        let hash = first.source_hash().to_owned();
        assert_eq!(
            hash,
            "29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6"
        );
        assert_eq!(store.record_fact(first)?, PublicEventRecordOutcomeV1::Added);
        let after_added = store.state_hash().to_owned();
        assert_eq!(
            store.record_fact(fact(12, true, "event-a")?)?,
            PublicEventRecordOutcomeV1::Duplicate
        );
        assert_eq!(store.state_hash(), after_added);
        assert_eq!(
            store.record_fact(fact(11, true, "event-a")?)?,
            PublicEventRecordOutcomeV1::UpdatedFirstObservedDay
        );
        assert_ne!(store.state_hash(), after_added);
        assert_eq!(store.len(), 1);
        assert_eq!(
            store
                .observations_for_signal(12)?
                .first()
                .map(PublicEventFactV1::source_hash),
            Some(hash.as_str())
        );
        Ok(())
    }

    #[test]
    fn diagnostic_events_are_not_persisted() -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let before = store.state_hash().to_owned();
        assert_eq!(
            store.record_fact(fact(1, false, "diagnostic")?)?,
            PublicEventRecordOutcomeV1::IgnoredDiagnostic
        );
        assert!(store.is_empty());
        assert_eq!(store.state_hash(), before);
        Ok(())
    }

    #[test]
    fn signal_window_and_day_advance_are_bounded_by_contract_not_capacity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::from_facts(vec![
            fact(9, true, "event-old")?,
            fact(10, true, "event-prev")?,
            fact(11, true, "event-current")?,
        ])?;
        assert_eq!(store.len(), 3);
        assert_eq!(store.observations_for_signal(11)?.len(), 2);
        assert_eq!(store.advance_to_day(11)?, 1);
        assert_eq!(store.len(), 2);
        assert_eq!(store.advance_to_day(11)?, 0);
        Ok(())
    }

    #[test]
    fn snapshot_state_is_independent_of_insertion_order() -> Result<(), Box<dyn std::error::Error>>
    {
        let left = fact(10, true, "event-left")?;
        let right = fact(11, true, "event-right")?;
        let first = PublicEventStoreV1::from_facts(vec![left.clone(), right.clone()])?;
        let second = PublicEventStoreV1::from_facts(vec![right, left])?;
        assert_eq!(first, second);
        assert_eq!(first.encode_snapshot()?, second.encode_snapshot()?);
        Ok(())
    }

    #[test]
    fn snapshot_round_trip_and_corruption_rejection() -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let event = PublicEventFactV1::new(
            4,
            true,
            "listener.player_battle_finished",
            "event-battle",
            "signal_attention",
            "",
            "pirates",
            &[],
            vec![PublicPriceUpdateFactV1::new(
                "market-a",
                "food",
                PublicPriceUpdateStateV1::Expensive,
                Some(100),
                None,
                Some(50),
                Some(10),
                44,
            )?],
        )?;
        assert_eq!(
            event.source_hash(),
            "7d065760f276c51403d07cb178f67b950c046f7c913412144c4c93f15ecc7f68"
        );
        store.record_fact(event)?;
        let encoded = store.encode_snapshot()?;
        let decoded = PublicEventStoreV1::decode_snapshot(&encoded)?;
        assert_eq!(decoded, store);
        let damaged = encoded.replacen("\"gameDay\":4", "\"gameDay\":5", 1);
        let failure = PublicEventStoreV1::decode_snapshot(&damaged)
            .err()
            .ok_or("damaged snapshot was accepted")?;
        assert_eq!(
            failure.code(),
            PublicEventStoreErrorCodeV1::StateHashMismatch
        );
        let noncanonical = format!(" {encoded}");
        let failure = PublicEventStoreV1::decode_snapshot(&noncanonical)
            .err()
            .ok_or("noncanonical snapshot was accepted")?;
        assert_eq!(
            failure.code(),
            PublicEventStoreErrorCodeV1::NonCanonicalSnapshot
        );
        Ok(())
    }

    #[test]
    fn historical_company_news_dedups_daily_stories_and_round_trips_v2(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let empty_state_hash = store.state_hash().to_owned();
        // 同一市场压力连续两天刷新时，来源哈希会随 sourceDay 改变，但稳定 sourceId
        // 与公司/类别组合相同；新闻档案必须按冷却窗口压成一条，而不是日更。
        assert!(store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            10,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"1".repeat(64),
            -2_500,
        )?);
        assert!(!store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            11,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"2".repeat(64),
            -2_500,
        )?);
        assert!(!store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            20,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"3".repeat(64),
            -2_500,
        )?);
        assert!(!store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            40,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"4".repeat(64),
            -2_500,
        )?);
        assert!(store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            100,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"5".repeat(64),
            -9_000,
        )?);
        assert!(!store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            150,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"6".repeat(64),
            -9_000,
        )?);
        assert!(store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            460,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"7".repeat(64),
            -9_000,
        )?);
        assert!(store.record_historical_company_news_signal(
            "company-b",
            "market-b",
            None,
            10,
            "MARKET_STRESS",
            "market-stress-market-a",
            &"8".repeat(64),
            -2_500,
        )?);
        assert_eq!(store.historical_company_news_len(), 4);
        assert_ne!(store.state_hash(), empty_state_hash);
        let json = store.encode_snapshot()?;
        assert!(json.contains("\"schemaVersion\":2"));
        assert_eq!(PublicEventStoreV1::decode_snapshot(&json)?, store);
        let binary = store.encode_binary()?;
        assert_eq!(PublicEventStoreV1::decode_binary(&binary)?, store);
        let mut retention = PublicEventStoreV1::empty()?;
        assert!(retention.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            0,
            "MARKET_STRESS",
            "market-stress-old",
            &"6".repeat(64),
            -100,
        )?);
        assert!(retention.record_historical_company_news_signal(
            "company-a",
            "market-b",
            None,
            720,
            "COMMODITY_DEFICIT",
            "commodity-deficit-new",
            &"7".repeat(64),
            -200,
        )?);
        assert_eq!(retention.historical_company_news_len(), 2);
        retention.advance_to_day(721)?;
        assert_eq!(retention.historical_company_news_len(), 1);
        assert_eq!(
            retention.historical_company_news_entries()[0].game_day(),
            720
        );
        Ok(())
    }

    #[test]
    fn historical_news_archives_editorial_key_for_structured_public_event(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let fact = PublicEventFactV1::new(
            12,
            true,
            "intel_invasion_takeover",
            "intel_fleet_group:test:market-a",
            "stage_1",
            "market-a",
            "pirates",
            &["food".to_owned()],
            Vec::new(),
        )?;
        let source_id = crate::public_market_signal_sources::public_event_signal_source_id(
            fact.event_id(),
            "market-a",
            Some("vanilla:food"),
        );
        store.record_fact(fact)?;
        assert!(store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            Some("vanilla:food"),
            12,
            "CAMPAIGN_EVENT",
            &source_id,
            &"a".repeat(64),
            -25_000,
        )?);
        let entries = store.historical_company_news_entries();
        assert_eq!(entries.len(), 1);
        assert_eq!(
            entries[0].source_id(),
            "editorial.v1.intel_invasion_takeover.stage_1.pirates"
        );
        // 同一原始事件的另一商品信号共享编辑冷却键，不会在同一天为同公司重复生成第二条。
        let second_source = crate::public_market_signal_sources::public_event_signal_source_id(
            "intel_fleet_group:test:market-a",
            "market-a",
            Some("vanilla:fuel"),
        );
        assert!(!store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            Some("vanilla:fuel"),
            12,
            "CAMPAIGN_EVENT",
            &second_source,
            &"b".repeat(64),
            -25_000,
        )?);
        Ok(())
    }

    #[test]
    fn historical_news_skips_player_attention_events() -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let fact = PublicEventFactV1::new(
            12,
            true,
            "listener.player_market_transaction",
            "listener.player_market_transaction:12:market-a",
            "signal_attention",
            "market-a",
            "hegemony",
            &[],
            Vec::new(),
        )?;
        let source_id = crate::public_market_signal_sources::public_event_signal_source_id(
            fact.event_id(),
            "market-a",
            None,
        );
        store.record_fact(fact)?;
        assert!(!store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            12,
            "CAMPAIGN_EVENT",
            &source_id,
            &"c".repeat(64),
            0,
        )?);
        assert!(store.historical_company_news_entries().is_empty());
        Ok(())
    }

    #[test]
    fn historical_news_preserves_source_id_for_economic_fact(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut store = PublicEventStoreV1::empty()?;
        let fact = PublicEventFactV1::new(
            12,
            true,
            "industry_online",
            "industry_online:test:market-a:heavy_industry",
            "online",
            "market-a",
            "hegemony",
            &[],
            Vec::new(),
        )?;
        let source_id = crate::public_market_signal_sources::public_event_signal_source_id(
            fact.event_id(),
            "market-a",
            None,
        );
        store.record_fact(fact)?;
        assert!(store.record_historical_company_news_signal(
            "company-a",
            "market-a",
            None,
            12,
            "INDUSTRY_ONLINE",
            &source_id,
            &"d".repeat(64),
            12_500,
        )?);
        let entries = store.historical_company_news_entries();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].source_id(), source_id.as_str());
        Ok(())
    }

    #[test]
    fn historical_news_collapses_fine_intel_stages_into_major_phases() {
        assert_eq!(
            historical_news_cooldown_source_id(
                "editorial.v1.intel_invasion_takeover.stage_0.pirates"
            ),
            "editorial.v1.intel_invasion_takeover.approach.pirates"
        );
        assert_eq!(
            historical_news_cooldown_source_id(
                "editorial.v1.intel_invasion_takeover.stage_1.pirates"
            ),
            "editorial.v1.intel_invasion_takeover.approach.pirates"
        );
        assert_eq!(
            historical_news_cooldown_source_id(
                "editorial.v1.intel_invasion_takeover.stage_4.pirates"
            ),
            "editorial.v1.intel_invasion_takeover.active.pirates"
        );
        assert_eq!(
            historical_news_cooldown_source_id(
                "editorial.v1.intel_invasion_takeover.stage_6.pirates"
            ),
            "editorial.v1.intel_invasion_takeover.securing.pirates"
        );
        assert_eq!(
            historical_news_cooldown_source_id(
                "editorial.v1.intel_invasion_takeover.stage_8.pirates"
            ),
            "editorial.v1.intel_invasion_takeover.resolved.pirates"
        );
        assert!(!historical_news_pressure_changed_materially(
            -20_000, -20_000
        ));
        assert!(!historical_news_pressure_changed_materially(
            -20_000, -22_000
        ));
        assert!(historical_news_pressure_changed_materially(
            -20_000, -30_000
        ));
        assert!(historical_news_pressure_changed_materially(-20_000, 20_000));
    }

    #[test]
    fn price_update_hash_matches_legacy_canonical_vector() -> Result<(), Box<dyn std::error::Error>>
    {
        let update = PublicPriceUpdateFactV1::new(
            "market-a",
            "food",
            PublicPriceUpdateStateV1::Expensive,
            Some(100),
            None,
            Some(50),
            Some(10),
            44,
        )?;
        assert_eq!(
            update.source_hash(),
            "0c7f09eabaf57cba771a9f51257545259365e5988080dac5d3bf39a8900c428c"
        );
        Ok(())
    }

    #[test]
    fn thousand_day_long_run_restores_and_bounds_public_event_window(
    ) -> Result<(), Box<dyn std::error::Error>> {
        // 连续轨迹不恢复，另一条轨迹采用逆序写入并在固定间隔解码替换；
        // 只有逐日状态哈希与最终轨迹摘要一致，才能证明恢复后的后续行为可重复。
        let mut continuous = PublicEventStoreV1::empty()?;
        let mut reloaded = PublicEventStoreV1::empty()?;
        let mut continuous_counters = LongRunCounters::default();
        let mut reloaded_counters = LongRunCounters::default();
        let mut continuous_trajectory = Sha256::new();
        let mut reloaded_trajectory = Sha256::new();
        let mut stable_snapshot_len = None;
        let mut restore_rounds = 0_usize;

        for day in 0..LONG_RUN_DAYS {
            apply_long_run_day(&mut continuous, day, false, &mut continuous_counters)?;
            apply_long_run_day(&mut reloaded, day, true, &mut reloaded_counters)?;
            assert_eq!(reloaded, continuous);
            assert_eq!(reloaded.state_hash(), continuous.state_hash());

            let day_value = i64::try_from(day)?;
            if day % 199 == 0 {
                verify_fail_closed_during_long_run(&mut continuous, day_value)?;
            }
            if day >= WINDOW_STABLE_FROM_DAY
                && ((day - WINDOW_STABLE_FROM_DAY) % 25 == 0 || day == LONG_RUN_DAYS - 1)
            {
                let snapshot_len = continuous.encode_snapshot()?.len();
                match stable_snapshot_len {
                    Some(expected) => assert_eq!(
                        snapshot_len, expected,
                        "canonical snapshot grew after history expiry on day {day}"
                    ),
                    None => stable_snapshot_len = Some(snapshot_len),
                }
            }
            if RESTORE_CHECK_DAYS.contains(&day) {
                let continuous_snapshot = continuous.encode_snapshot()?;
                let continuous_round_trip =
                    PublicEventStoreV1::decode_snapshot(&continuous_snapshot)?;
                assert_eq!(continuous_round_trip, continuous);
                assert_eq!(
                    continuous_round_trip.encode_snapshot()?,
                    continuous_snapshot
                );
                let reloaded_snapshot = reloaded.encode_snapshot()?;
                assert_eq!(reloaded_snapshot, continuous_snapshot);
                assert_eq!(
                    reloaded.observations_for_signal(day_value)?,
                    continuous.observations_for_signal(day_value)?
                );
                reloaded = PublicEventStoreV1::decode_snapshot(&reloaded_snapshot)?;
                assert_eq!(reloaded.encode_snapshot()?, reloaded_snapshot);
                restore_rounds += 1;
            }

            update_trajectory(&mut continuous_trajectory, &continuous);
            update_trajectory(&mut reloaded_trajectory, &reloaded);
        }

        assert_eq!(continuous_counters.added, 10_000);
        assert_eq!(continuous_counters.updated_first_observed_day, 1_000);
        assert_eq!(continuous_counters.duplicate, 1_999);
        assert_eq!(continuous_counters.ignored_diagnostic, 1_000);
        assert_eq!(continuous_counters.evicted, 9_980);
        assert_eq!(reloaded_counters.added, 10_000);
        assert_eq!(reloaded_counters.updated_first_observed_day, 0);
        assert_eq!(reloaded_counters.duplicate, 2_999);
        assert_eq!(reloaded_counters.ignored_diagnostic, 1_000);
        assert_eq!(reloaded_counters.evicted, 9_980);
        assert_eq!(restore_rounds, RESTORE_CHECK_DAYS.len());
        assert_eq!(continuous.len(), 20);
        assert_eq!(continuous.observations_for_signal(999)?.len(), 20);
        assert_eq!(reloaded, continuous);
        assert_eq!(reloaded.state_hash(), continuous.state_hash());
        let continuous_trajectory = lower_hex(&continuous_trajectory.finalize());
        let reloaded_trajectory = lower_hex(&reloaded_trajectory.finalize());
        assert_eq!(reloaded_trajectory, continuous_trajectory);
        assert_eq!(continuous.state_hash(), EXPECTED_FINAL_STATE_HASH);
        assert_eq!(continuous_trajectory, EXPECTED_TRAJECTORY_HASH);
        assert_eq!(stable_snapshot_len, Some(EXPECTED_STABLE_SNAPSHOT_LEN));
        println!(
            "public-event long-run: days={} events_per_day={} snapshots_restored={} final_window={} evicted={} final_state_hash={} trajectory_hash={} stable_snapshot_len={}",
            LONG_RUN_DAYS,
            DAILY_EVENTS,
            restore_rounds,
            continuous.len(),
            continuous_counters.evicted,
            continuous.state_hash(),
            continuous_trajectory,
            stable_snapshot_len.unwrap_or(0)
        );
        Ok(())
    }
}
