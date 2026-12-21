//! 持久公开事件事实的确定性领域存储。
//!
//! 职责：规范化影响市场信号的公开事件与价格更新，按来源哈希幂等合并、维护短读取窗口并生成规范状态哈希。
//! 边界：不读取 Starsector API、不拥有市场或参与者状态；存储只负责公开事实的去重、日窗口和快照闭合。
//! 失败语义：字段越界、哈希冲突、重复冲突、损坏快照或非规范编码全部拒绝，不发布半更新状态。

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use sxb_canonical::CanonicalWriter;

/// 公开事件事实快照 schema 版本。
pub const PUBLIC_EVENT_STORE_SCHEMA_VERSION: u32 = 1;
const PUBLIC_EVENT_STORE_HASH_DOMAIN_V1: &str = "SXB_PUBLIC_EVENT_STORE_V1";
const PUBLIC_EVENT_HASH_DOMAIN_V2: &str = "SXB_GAME_PUBLIC_EVENT_V2";
const PRICE_UPDATE_HASH_DOMAIN_V1: &str = "SXB_GAME_PRICE_UPDATE_V1";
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
        let source_hash = price_update_source_hash(
            &market_id,
            &commodity_id,
            state,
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

/// 一个战役内的持久公开事件事实集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicEventStoreV1 {
    facts: BTreeMap<String, PublicEventFactV1>,
    state_hash: String,
}

impl PublicEventStoreV1 {
    /// 创建空事实集合。
    pub fn empty() -> Result<Self, PublicEventStoreErrorV1> {
        let facts = BTreeMap::new();
        let state_hash = compute_state_hash(&facts)?;
        Ok(Self { facts, state_hash })
    }

    /// 从一组事实重建集合；重复同源事实按幂等规则合并。
    pub fn from_facts(
        facts: impl IntoIterator<Item = PublicEventFactV1>,
    ) -> Result<Self, PublicEventStoreErrorV1> {
        let mut merged = BTreeMap::new();
        for fact in facts {
            merge_fact(&mut merged, fact)?;
        }
        let state_hash = compute_state_hash(&merged)?;
        Ok(Self {
            facts: merged,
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
        let state_hash = compute_state_hash(&next)?;
        self.facts = next;
        self.state_hash = state_hash;
        Ok(outcome)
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
        if removed == 0 {
            return Ok(0);
        }
        let state_hash = compute_state_hash(&next)?;
        self.facts = next;
        self.state_hash = state_hash;
        Ok(removed)
    }

    /// 把当前集合编码为严格规范快照。
    pub fn encode_snapshot(&self) -> Result<String, PublicEventStoreErrorV1> {
        let document = StoreDocument {
            schema_version: PUBLIC_EVENT_STORE_SCHEMA_VERSION,
            events: self
                .facts
                .values()
                .cloned()
                .map(EventDocument::from)
                .collect(),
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
        let document = serde_json::from_str::<StoreDocument>(source).map_err(|failure| {
            error(
                PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                format!("public event snapshot JSON decoding failed: {failure}"),
            )
        })?;
        if document.schema_version != PUBLIC_EVENT_STORE_SCHEMA_VERSION {
            return Err(error(
                PublicEventStoreErrorCodeV1::UnsupportedSchemaVersion,
                format!(
                    "public event snapshot schemaVersion {} is unsupported",
                    document.schema_version
                ),
            ));
        }
        let mut facts = Vec::with_capacity(document.events.len());
        for row in document.events {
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
        let store = Self::from_facts(facts)?;
        if store.state_hash != document.state_hash {
            return Err(error(
                PublicEventStoreErrorCodeV1::StateHashMismatch,
                "public event snapshot stateHash does not match payload",
            ));
        }
        let canonical = store.encode_snapshot()?;
        if canonical != source {
            return Err(error(
                PublicEventStoreErrorCodeV1::NonCanonicalSnapshot,
                "public event snapshot is not canonical",
            ));
        }
        Ok(store)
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
) -> Result<String, PublicEventStoreErrorV1> {
    let mut writer = CanonicalWriter::new(PUBLIC_EVENT_STORE_HASH_DOMAIN_V1).map_err(canonical)?;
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
    Ok(writer.finish_hex())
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

#[allow(clippy::too_many_arguments)]
fn price_update_source_hash(
    market_id: &str,
    commodity_id: &str,
    state: PublicPriceUpdateStateV1,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    demand_raw: Option<i64>,
    available_raw: Option<i64>,
    timestamp: i64,
) -> String {
    let mut canonical = Vec::new();
    canonical.extend_from_slice(PRICE_UPDATE_HASH_DOMAIN_V1.as_bytes());
    append_hash_text(&mut canonical, market_id);
    append_hash_text(&mut canonical, commodity_id);
    append_hash_text(&mut canonical, state.as_str());
    append_hash_optional(&mut canonical, supply_price_raw);
    append_hash_optional(&mut canonical, demand_price_raw);
    append_hash_optional(&mut canonical, demand_raw);
    append_hash_optional(&mut canonical, available_raw);
    append_hash_number(&mut canonical, timestamp);
    lower_hex(Sha256::digest(&canonical).as_slice())
}

fn append_hash_text(output: &mut Vec<u8>, value: &str) {
    output.push(b'|');
    for byte in value.len().to_string().bytes() {
        output.push(byte);
    }
    output.push(b':');
    const HEX: &[u8; 16] = b"0123456789abcdef";
    for byte in value.as_bytes() {
        output.push(HEX[usize::from(byte >> 4)]);
        output.push(HEX[usize::from(byte & 0x0f)]);
    }
}

fn append_hash_number(output: &mut Vec<u8>, value: i64) {
    output.push(b'|');
    for byte in value.to_string().bytes() {
        output.push(byte);
    }
}

fn append_hash_optional(output: &mut Vec<u8>, value: Option<i64>) {
    match value {
        None => output.extend_from_slice(b"|n"),
        Some(number) => {
            output.extend_from_slice(b"|v");
            append_hash_number(output, number);
        }
    }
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
        PublicEventFactV1, PublicEventRecordOutcomeV1, PublicEventStoreErrorCodeV1,
        PublicEventStoreV1, PublicPriceUpdateFactV1, PublicPriceUpdateStateV1,
    };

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
}
