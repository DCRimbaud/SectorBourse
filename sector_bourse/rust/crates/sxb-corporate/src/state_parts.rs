//! COMPANIES 与 CORPORATE 的 StateStore owner part、物理键和 generation 栅栏。
//!
//! COMPANIES 持久化既有公司生命周期快照；CORPORATE 原子包装 termination-event 与 termination-
//! store owner 快照。两个 settlement child 必须由 `sxb-settlement` 解码器重建，再由本模块执行
//! 公司、标的、命令、结果、队列、批次、现金流和 generation 的跨 owner 引用校验。
//!
//! 本模块绝不自行解释 settlement child schema 或伪造其哈希。键必须精确为
//! `sector_bourse.gen.<generation>.companies|corporate`，缺失、重复、外来域、跨代和超限输入均
//! 失败关闭；本模块只产出 part 值，不执行物理发布或根选择。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use crate::{
    decode_company_lifecycle_snapshot, encode_company_lifecycle_snapshot, CompanyError,
    CompanyLifecycleSnapshotV1,
};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_settlement::{
    decode_termination_event_snapshot, decode_termination_store_snapshot,
    encode_termination_event_snapshot, encode_termination_store_snapshot,
    TerminationEventSnapshotV1, TerminationStoreSnapshotV1,
};
use sxb_types::GenerationId;

const STATE_KEY_PREFIX: &str = "sector_bourse.gen.";
const COMPANIES_KEY_SUFFIX: &str = "companies";
const CORPORATE_KEY_SUFFIX: &str = "corporate";
const CORPORATE_PART_SCHEMA_VERSION: u32 = 1;
const CORPORATE_PART_ENCODING_VERSION: u32 = 1;
const MAX_CORPORATE_PART_BYTES: usize = 96 * 1024 * 1024;
const CORPORATE_HASH_DOMAIN: &str = "NPC_TERMINATION_DERIVED_ID_V1";
const CORPORATE_HASH_INPUT: &str = "termination-corporate-part-v1";

/// 单个 COMPANIES owner part 可接受的最大公司状态数。
pub const MAX_COMPANY_STATES_V1: usize = 10_000;
/// 单个 COMPANIES owner part 可接受的最大生命周期事件数。
pub const MAX_COMPANY_LIFECYCLE_EVENTS_V1: usize = 100_000;
/// 单个 COMPANIES owner part 可接受的最大观察批次记录数。
pub const MAX_COMPANY_OBSERVATION_BATCHES_V1: usize = 100_000;
/// 单个 COMPANIES owner part 可接受的最大聚合公司对象数。
pub const MAX_COMPANY_OBJECTS_V1: usize = 210_000;
/// 单个 CORPORATE owner part 可接受的最大终止事件数。
pub const MAX_TERMINATION_EVENTS_V1: usize = 50_000;
/// 单个 CORPORATE owner part 可接受的最大终止价格记录数。
pub const MAX_TERMINATION_PRICE_RECORDS_V1: usize = 100_000;
/// 单个 CORPORATE owner part 可接受的最大终止执行计划数。
pub const MAX_TERMINATION_PLANS_V1: usize = 100_000;
/// 单个 CORPORATE owner part 可接受的最大流动性报价数。
pub const MAX_TERMINATION_QUOTES_V1: usize = 100_000;
/// 单个 CORPORATE owner part 可接受的最大执行队列数。
pub const MAX_TERMINATION_QUEUES_V1: usize = 100_000;
/// 单个 CORPORATE owner part 可接受的最大执行批次数。
pub const MAX_TERMINATION_BATCHES_V1: usize = 100_000;
/// 单个 CORPORATE owner part 可接受的最大结算现金流数。
pub const MAX_TERMINATION_CASHFLOWS_V1: usize = 100_000;
/// 单个 CORPORATE owner part 可接受的最大结算命令/结果条目数。
pub const MAX_TERMINATION_SETTLEMENT_ENTRIES_V1: usize = 200_000;
/// 单个 CORPORATE owner part 可接受的最大聚合结算对象数。
pub const MAX_TERMINATION_SETTLEMENT_OBJECTS_V1: usize = 500_000;

/// 由 `sxb-corporate` 持有的 StateStore generation 域。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CorporateStateDomainV1 {
    /// 公司生命周期快照域。
    Companies,
    /// termination-event 与 termination-store 的原子包装域。
    Corporate,
}

impl CorporateStateDomainV1 {
    /// 返回规范小写 StateStore 键后缀。
    #[must_use]
    pub const fn key_suffix(self) -> &'static str {
        match self {
            Self::Companies => COMPANIES_KEY_SUFFIX,
            Self::Corporate => CORPORATE_KEY_SUFFIX,
        }
    }

    /// 判断六域运行时集合是否要求此域。
    #[must_use]
    pub const fn required(self) -> bool {
        true
    }

    /// 构建某一 generation 的规范物理键。
    #[must_use]
    pub fn part_key(self, generation_id: GenerationId) -> String {
        format!("{STATE_KEY_PREFIX}{generation_id}.{}", self.key_suffix())
    }
}

/// 解析后的 corporate-owned generation part 规范 StateStore 键。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CorporateStatePartKeyV1 {
    generation_id: GenerationId,
    domain: CorporateStateDomainV1,
    source: String,
}

impl CorporateStatePartKeyV1 {
    /// 解析一个精确 `sector_bourse.gen.<10 digits>.<domain>` 键。
    pub fn parse(source: &str) -> Result<Self, CompanyError> {
        let remainder = source.strip_prefix(STATE_KEY_PREFIX).ok_or_else(|| {
            CompanyError::new("StateStore corporate part key has an invalid prefix")
        })?;
        let (generation_text, suffix) = remainder.rsplit_once('.').ok_or_else(|| {
            CompanyError::new("StateStore corporate part key is missing its domain")
        })?;
        let generation_id = GenerationId::parse(generation_text).map_err(|_| {
            CompanyError::new(
                "StateStore corporate part generation must be exactly ten ASCII digits",
            )
        })?;
        let domain = match suffix {
            COMPANIES_KEY_SUFFIX => CorporateStateDomainV1::Companies,
            CORPORATE_KEY_SUFFIX => CorporateStateDomainV1::Corporate,
            _ => {
                return Err(CompanyError::new(
                    "StateStore corporate part key has an unknown domain",
                ));
            }
        };
        let parsed = Self {
            generation_id,
            domain,
            source: source.to_owned(),
        };
        if parsed.source != parsed.domain.part_key(parsed.generation_id) {
            return Err(CompanyError::new(
                "StateStore corporate part key is not canonical",
            ));
        }
        Ok(parsed)
    }

    /// 返回键中携带的 generation 栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回 corporate-owned 域。
    #[must_use]
    pub const fn domain(&self) -> CorporateStateDomainV1 {
        self.domain
    }

    /// 返回精确的规范键文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.source
    }

    /// 判断此键是否携带请求的 generation 和域。
    #[must_use]
    pub fn matches(&self, generation_id: GenerationId, domain: CorporateStateDomainV1) -> bool {
        self.generation_id == generation_id && self.domain == domain
    }
}

impl Display for CorporateStatePartKeyV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.source)
    }
}

/// 使用既有生命周期快照载荷的 COMPANIES generation part。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompaniesStatePartV1 {
    generation_id: GenerationId,
    payload: String,
    state_hash: String,
}

impl CompaniesStatePartV1 {
    /// 编码一个生命周期快照为精确 COMPANIES 载荷。
    pub fn new(
        generation_id: GenerationId,
        snapshot: &CompanyLifecycleSnapshotV1,
    ) -> Result<Self, CompanyError> {
        validate_companies_capacity(snapshot)?;
        let payload = encode_company_lifecycle_snapshot(snapshot)?;
        Ok(Self {
            generation_id,
            payload,
            state_hash: snapshot.state_hash().to_owned(),
        })
    }

    /// 解码一个 COMPANIES 载荷已加载在下其精确物理键。
    pub fn from_state_store(key: &str, payload: &str) -> Result<Self, CompanyError> {
        let key = CorporateStatePartKeyV1::parse(key)?;
        if key.domain() != CorporateStateDomainV1::Companies {
            return Err(CompanyError::new(
                "COMPANIES payload was loaded under a non-COMPANIES key",
            ));
        }
        let snapshot = decode_company_lifecycle_snapshot(payload)?;
        validate_companies_capacity(&snapshot)?;
        Ok(Self {
            generation_id: key.generation_id(),
            payload: payload.to_owned(),
            state_hash: snapshot.state_hash().to_owned(),
        })
    }

    /// 返回保存 generation 栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回规范 COMPANIES 键。
    #[must_use]
    pub fn part_key(&self) -> String {
        CorporateStateDomainV1::Companies.part_key(self.generation_id)
    }

    /// 返回精确生命周期快照 JSON 载荷。
    #[must_use]
    pub fn payload(&self) -> &str {
        &self.payload
    }

    /// 返回生命周期快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 解码并验证持有的生命周期快照。
    pub fn decoded_snapshot(&self) -> Result<CompanyLifecycleSnapshotV1, CompanyError> {
        decode_company_lifecycle_snapshot(&self.payload)
    }
}

/// 原子携带两个 settlement owner 强类型值的 CORPORATE generation part。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CorporateStatePartV1 {
    generation_id: GenerationId,
    payload: String,
    termination_events: String,
    termination_store: String,
    termination_events_state_hash: String,
    termination_store_state_hash: String,
    state_hash: String,
}

impl CorporateStatePartV1 {
    /// 从 settlement owner 强类型值构建 CORPORATE part。
    pub fn new(
        generation_id: GenerationId,
        termination_events: &TerminationEventSnapshotV1,
        termination_store: &TerminationStoreSnapshotV1,
        companies: &CompanyLifecycleSnapshotV1,
    ) -> Result<Self, CompanyError> {
        validate_companies_capacity(companies)?;
        validate_corporate_capacity(termination_events, termination_store)?;
        validate_cross_references(
            generation_id,
            termination_events,
            termination_store,
            companies,
        )?;
        let events_payload =
            encode_termination_event_snapshot(termination_events).map_err(|failure| {
                settlement_error("termination-event snapshot encoding", failure.to_string())
            })?;
        let store_payload =
            encode_termination_store_snapshot(termination_store).map_err(|failure| {
                settlement_error("termination-store snapshot encoding", failure.to_string())
            })?;
        let state_hash = compute_corporate_state_hash(
            termination_events.state_hash(),
            termination_store.state_hash(),
        )?;
        let payload = encode_wrapper(&events_payload, &store_payload, &state_hash)?;
        Ok(Self {
            generation_id,
            payload,
            termination_events: events_payload,
            termination_store: store_payload,
            termination_events_state_hash: termination_events.state_hash().to_owned(),
            termination_store_state_hash: termination_store.state_hash().to_owned(),
            state_hash,
        })
    }

    /// 解码指定物理键下的 CORPORATE 载荷，并校验跨 owner 引用、容量和状态哈希。
    ///
    /// 缺少 termination_events 的旧版仅事件载荷按空终止存储路径严格解码。
    pub fn from_state_store(
        key: &str,
        payload: &str,
        companies: &CompanyLifecycleSnapshotV1,
    ) -> Result<Self, CompanyError> {
        let key = CorporateStatePartKeyV1::parse(key)?;
        if key.domain() != CorporateStateDomainV1::Corporate {
            return Err(CompanyError::new(
                "CORPORATE payload was loaded under a non-CORPORATE key",
            ));
        }
        check_size(payload, MAX_CORPORATE_PART_BYTES, "CORPORATE part")?;
        let root: Value = serde_json::from_str(payload).map_err(|failure| {
            CompanyError::new(format!("CORPORATE part decoding failed: {failure}"))
        })?;
        let root = root
            .as_object()
            .ok_or_else(|| CompanyError::new("CORPORATE part must be a JSON object"))?;
        if !root.contains_key("termination_events") {
            return decode_legacy_event_only_part(key.generation_id(), payload, companies);
        }
        let document: CorporatePartJson = decode_exact_json(payload, "CORPORATE part")?;
        if document.schema_version != CORPORATE_PART_SCHEMA_VERSION
            || document.canonical_encoding_version != CORPORATE_PART_ENCODING_VERSION
        {
            return Err(CompanyError::new("CORPORATE part schema version mismatch"));
        }
        let termination_events = decode_termination_event_snapshot(&document.termination_events)
            .map_err(|failure| {
                settlement_error("termination-event snapshot decoding", failure.to_string())
            })?;
        let termination_store = decode_termination_store_snapshot(&document.termination_store)
            .map_err(|failure| {
                settlement_error("termination-store snapshot decoding", failure.to_string())
            })?;
        validate_companies_capacity(companies)?;
        validate_corporate_capacity(&termination_events, &termination_store)?;
        validate_cross_references(
            key.generation_id(),
            &termination_events,
            &termination_store,
            companies,
        )?;
        let state_hash = compute_corporate_state_hash(
            termination_events.state_hash(),
            termination_store.state_hash(),
        )?;
        if state_hash != document.state_hash {
            return Err(CompanyError::new("CORPORATE part state hash mismatch"));
        }
        Ok(Self {
            generation_id: key.generation_id(),
            payload: payload.to_owned(),
            termination_events: document.termination_events,
            termination_store: document.termination_store,
            termination_events_state_hash: termination_events.state_hash().to_owned(),
            termination_store_state_hash: termination_store.state_hash().to_owned(),
            state_hash,
        })
    }

    /// 返回保存 generation 栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回规范 CORPORATE 键。
    #[must_use]
    pub fn part_key(&self) -> String {
        CorporateStateDomainV1::Corporate.part_key(self.generation_id)
    }

    /// 返回精确规范 CORPORATE 包装 JSON。
    #[must_use]
    pub fn payload(&self) -> &str {
        &self.payload
    }

    /// 返回精确规范 termination-event 快照 JSON。
    #[must_use]
    pub fn termination_events_payload(&self) -> &str {
        &self.termination_events
    }

    /// 返回精确规范 termination-store 快照 JSON。
    #[must_use]
    pub fn termination_store_payload(&self) -> &str {
        &self.termination_store
    }

    /// 返回 termination-event 快照状态哈希。
    #[must_use]
    pub fn termination_events_state_hash(&self) -> &str {
        &self.termination_events_state_hash
    }

    /// 返回 termination-store 快照状态哈希。
    #[must_use]
    pub fn termination_store_state_hash(&self) -> &str {
        &self.termination_store_state_hash
    }

    /// 返回规范 CORPORATE 包装状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// `sxb-corporate` 持有的完整 StateStore 域集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CorporateOwnerPartSetV1 {
    generation_id: GenerationId,
    companies: CompaniesStatePartV1,
    corporate: CorporateStatePartV1,
}

impl CorporateOwnerPartSetV1 {
    /// 为一个 generation 创建 COMPANIES 和 CORPORATE owner part。
    pub fn new(
        generation_id: GenerationId,
        companies: &CompanyLifecycleSnapshotV1,
        termination_events: &TerminationEventSnapshotV1,
        termination_store: &TerminationStoreSnapshotV1,
    ) -> Result<Self, CompanyError> {
        Ok(Self {
            generation_id,
            companies: CompaniesStatePartV1::new(generation_id, companies)?,
            corporate: CorporateStatePartV1::new(
                generation_id,
                termination_events,
                termination_store,
                companies,
            )?,
        })
    }

    /// 从一个 StateStore generation 加载精确两个 corporate-owned part。
    ///
    /// 完整六域运行时集合仍由 `sxb-statestore` 负责。此窄 loader 拒绝缺失的
    /// corporate-owned 域、未知或外来键，以及指向其他 generation 的键。
    pub fn from_state_store(
        generation_id: GenerationId,
        parts: &BTreeMap<String, String>,
    ) -> Result<Self, CompanyError> {
        let mut decoded = BTreeMap::new();
        for (key_text, payload) in parts {
            let key = CorporateStatePartKeyV1::parse(key_text)?;
            if key.generation_id() != generation_id {
                return Err(CompanyError::new(format!(
                    "StateStore part generation fence mismatch: {}",
                    key.as_str()
                )));
            }
            if decoded.insert(key.domain(), payload.as_str()).is_some() {
                return Err(CompanyError::new(
                    "StateStore contains duplicate corporate-owned domains",
                ));
            }
        }
        if parts.len() != 2 {
            return Err(CompanyError::new(
                "corporate owner part set must contain exactly COMPANIES and CORPORATE",
            ));
        }
        let companies_payload =
            decoded
                .get(&CorporateStateDomainV1::Companies)
                .ok_or_else(|| {
                    CompanyError::new("StateStore corporate owner part is missing: companies")
                })?;
        let corporate_payload =
            decoded
                .get(&CorporateStateDomainV1::Corporate)
                .ok_or_else(|| {
                    CompanyError::new("StateStore corporate owner part is missing: corporate")
                })?;
        let companies_key = CorporateStateDomainV1::Companies.part_key(generation_id);
        let corporate_key = CorporateStateDomainV1::Corporate.part_key(generation_id);
        let companies_part =
            CompaniesStatePartV1::from_state_store(&companies_key, companies_payload)?;
        let companies_snapshot = companies_part.decoded_snapshot()?;
        let corporate_part = CorporateStatePartV1::from_state_store(
            &corporate_key,
            corporate_payload,
            &companies_snapshot,
        )?;
        Ok(Self {
            generation_id,
            companies: companies_part,
            corporate: corporate_part,
        })
    }

    /// 返回两个 part 共同绑定的保存 generation 栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回 COMPANIES owner part。
    #[must_use]
    pub const fn companies(&self) -> &CompaniesStatePartV1 {
        &self.companies
    }

    /// 返回 CORPORATE owner part。
    #[must_use]
    pub const fn corporate(&self) -> &CorporateStatePartV1 {
        &self.corporate
    }

    /// 返回物理键到精确载荷的映射，供后续 StateStore 写入器使用。
    #[must_use]
    pub fn to_state_store_parts(&self) -> BTreeMap<String, String> {
        BTreeMap::from([
            (
                self.companies.part_key(),
                self.companies.payload().to_owned(),
            ),
            (
                self.corporate.part_key(),
                self.corporate.payload().to_owned(),
            ),
        ])
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CorporatePartJson {
    schema_version: u32,
    canonical_encoding_version: u32,
    termination_events: String,
    termination_store: String,
    state_hash: String,
}

fn encode_wrapper(
    termination_events: &str,
    termination_store: &str,
    state_hash: &str,
) -> Result<String, CompanyError> {
    let payload = serde_json::to_string(&CorporatePartJson {
        schema_version: CORPORATE_PART_SCHEMA_VERSION,
        canonical_encoding_version: CORPORATE_PART_ENCODING_VERSION,
        termination_events: termination_events.to_owned(),
        termination_store: termination_store.to_owned(),
        state_hash: state_hash.to_owned(),
    })
    .map_err(|failure| CompanyError::new(format!("CORPORATE encoding failed: {failure}")))?;
    check_size(&payload, MAX_CORPORATE_PART_BYTES, "CORPORATE part")?;
    Ok(payload)
}

fn decode_legacy_event_only_part(
    generation_id: GenerationId,
    payload: &str,
    companies: &CompanyLifecycleSnapshotV1,
) -> Result<CorporateStatePartV1, CompanyError> {
    let termination_events = decode_termination_event_snapshot(payload).map_err(|failure| {
        settlement_error("termination-event snapshot decoding", failure.to_string())
    })?;
    let termination_store = TerminationStoreSnapshotV1::empty().map_err(|failure| {
        settlement_error("empty termination-store construction", failure.to_string())
    })?;
    validate_companies_capacity(companies)?;
    validate_corporate_capacity(&termination_events, &termination_store)?;
    validate_cross_references(
        generation_id,
        &termination_events,
        &termination_store,
        companies,
    )?;
    let store_payload =
        encode_termination_store_snapshot(&termination_store).map_err(|failure| {
            settlement_error("termination-store snapshot encoding", failure.to_string())
        })?;
    let state_hash = compute_corporate_state_hash(
        termination_events.state_hash(),
        termination_store.state_hash(),
    )?;
    Ok(CorporateStatePartV1 {
        generation_id,
        payload: payload.to_owned(),
        termination_events: payload.to_owned(),
        termination_store: store_payload,
        termination_events_state_hash: termination_events.state_hash().to_owned(),
        termination_store_state_hash: termination_store.state_hash().to_owned(),
        state_hash,
    })
}

fn validate_companies_capacity(companies: &CompanyLifecycleSnapshotV1) -> Result<(), CompanyError> {
    enforce_limit(
        "company states",
        companies.states().len(),
        MAX_COMPANY_STATES_V1,
    )?;
    enforce_limit(
        "company lifecycle events",
        companies.events().len(),
        MAX_COMPANY_LIFECYCLE_EVENTS_V1,
    )?;
    enforce_limit(
        "company observation batches",
        companies.batches().len(),
        MAX_COMPANY_OBSERVATION_BATCHES_V1,
    )?;
    let total = companies
        .states()
        .len()
        .saturating_add(companies.events().len())
        .saturating_add(companies.batches().len());
    enforce_limit("aggregate company objects", total, MAX_COMPANY_OBJECTS_V1)
}

fn validate_corporate_capacity(
    events: &TerminationEventSnapshotV1,
    store: &TerminationStoreSnapshotV1,
) -> Result<(), CompanyError> {
    enforce_limit(
        "termination events",
        events.events().len(),
        MAX_TERMINATION_EVENTS_V1,
    )?;
    enforce_limit(
        "termination quotes",
        store.quotes().len(),
        MAX_TERMINATION_QUOTES_V1,
    )?;
    enforce_limit(
        "termination price records",
        store.price_records().len(),
        MAX_TERMINATION_PRICE_RECORDS_V1,
    )?;
    enforce_limit(
        "termination execution plans",
        store.plans().len(),
        MAX_TERMINATION_PLANS_V1,
    )?;
    enforce_limit(
        "termination queues",
        store.queues().len(),
        MAX_TERMINATION_QUEUES_V1,
    )?;
    enforce_limit(
        "termination batches",
        store.batches().len(),
        MAX_TERMINATION_BATCHES_V1,
    )?;
    enforce_limit(
        "termination cashflows",
        store.cashflows().len(),
        MAX_TERMINATION_CASHFLOWS_V1,
    )?;
    enforce_limit(
        "termination settlement entries",
        store.settlement_entries().len(),
        MAX_TERMINATION_SETTLEMENT_ENTRIES_V1,
    )?;
    let stored_objects = store
        .price_records()
        .len()
        .saturating_add(store.plans().len())
        .saturating_add(store.quotes().len())
        .saturating_add(store.queues().len())
        .saturating_add(store.batches().len())
        .saturating_add(store.cashflows().len())
        .saturating_add(store.settlement_entries().len());
    let total = aggregate_settlement_objects(events.events().len(), stored_objects);
    enforce_limit(
        "aggregate termination settlement objects",
        total,
        MAX_TERMINATION_SETTLEMENT_OBJECTS_V1,
    )
}

fn aggregate_settlement_objects(termination_events: usize, stored_objects: usize) -> usize {
    termination_events.saturating_add(stored_objects)
}

fn enforce_limit(label: &str, actual: usize, maximum: usize) -> Result<(), CompanyError> {
    if actual > maximum {
        return Err(CompanyError::new(format!(
            "{label} exceeds owner-part capacity: {actual} > {maximum}"
        )));
    }
    Ok(())
}

fn validate_cross_references(
    generation_id: GenerationId,
    events: &TerminationEventSnapshotV1,
    store: &TerminationStoreSnapshotV1,
    companies: &CompanyLifecycleSnapshotV1,
) -> Result<(), CompanyError> {
    let company_states = company_state_closure(companies)?;
    let mut events_by_id = BTreeMap::new();
    for event in events.events() {
        let states = company_states.get(event.company_id()).ok_or_else(|| {
            CompanyError::new(format!(
                "termination event references an unknown company: {}",
                event.event_id()
            ))
        })?;
        if !states.contains(event.company_state_hash()) {
            return Err(CompanyError::new(format!(
                "termination event company-state reference is missing: {}",
                event.event_id()
            )));
        }
        events_by_id.insert(event.event_id(), event);
    }

    for record in store.price_records() {
        let event = events_by_id
            .get(record.termination_event_id())
            .ok_or_else(|| {
                CompanyError::new(format!(
                    "termination price record references a missing event: {}",
                    record.record_id()
                ))
            })?;
        if record.instrument_id() != event.instrument_id()
            || record.termination_kind() != event.kind()
        {
            return Err(CompanyError::new(format!(
                "termination price record does not close over its event: {}",
                record.record_id()
            )));
        }
    }

    let mut quotes_by_id = BTreeMap::new();
    for quote in store.quotes() {
        let event = events_by_id
            .get(quote.termination_event_id())
            .ok_or_else(|| {
                CompanyError::new(format!(
                    "termination quote references a missing event: {}",
                    quote.quote_id()
                ))
            })?;
        if quote.termination_event_hash() != event.event_hash()
            || quote.instrument_id() != event.instrument_id()
        {
            return Err(CompanyError::new(format!(
                "termination quote does not close over its event: {}",
                quote.quote_id()
            )));
        }
        quotes_by_id.insert(quote.quote_id(), quote);
    }

    let mut command_keys = BTreeSet::new();
    for entry in store.settlement_entries() {
        let command = entry.command();
        if !command_keys.insert(command.idempotency_key()) {
            return Err(CompanyError::new(
                "termination settlement commands contain duplicate idempotency keys",
            ));
        }
        if command.expected_generation_id() != generation_id {
            return Err(CompanyError::new(format!(
                "termination settlement command generation fence mismatch: {}",
                command.idempotency_key()
            )));
        }
        let states = company_states.get(command.company_id()).ok_or_else(|| {
            CompanyError::new(format!(
                "termination settlement command references an unknown company: {}",
                command.idempotency_key()
            ))
        })?;
        if !states.contains(command.expected_company_state_hash()) {
            return Err(CompanyError::new(format!(
                "termination settlement command company-state fence is missing: {}",
                command.idempotency_key()
            )));
        }
        let quote = quotes_by_id.get(command.quote_id()).ok_or_else(|| {
            CompanyError::new(format!(
                "termination settlement command references a missing quote: {}",
                command.idempotency_key()
            ))
        })?;
        let event = events_by_id
            .get(quote.termination_event_id())
            .ok_or_else(|| {
                CompanyError::new(format!(
                    "termination settlement command quote references a missing event: {}",
                    command.idempotency_key()
                ))
            })?;
        if quote.quote_hash() != command.quote_hash()
            || event.company_id() != command.company_id()
            || event.instrument_id() != command.instrument_id()
        {
            return Err(CompanyError::new(format!(
                "termination settlement command quote/event fence mismatch: {}",
                command.idempotency_key()
            )));
        }
    }
    Ok(())
}

fn company_state_closure(
    companies: &CompanyLifecycleSnapshotV1,
) -> Result<BTreeMap<String, BTreeSet<String>>, CompanyError> {
    let mut closure: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
    for state in companies.states() {
        closure
            .entry(state.identity().company_id().to_owned())
            .or_default()
            .insert(state.state_hash().to_owned());
    }
    for event in companies.events() {
        let states = closure.entry(event.company_id().to_owned()).or_default();
        if let Some(before) = event.before_state() {
            states.insert(before.state_hash().to_owned());
        }
        states.insert(event.after_state().state_hash().to_owned());
    }
    if closure.is_empty() {
        return Err(CompanyError::new(
            "COMPANIES projection has no company state closure",
        ));
    }
    Ok(closure)
}

fn compute_corporate_state_hash(
    events_state_hash: &str,
    store_state_hash: &str,
) -> Result<String, CompanyError> {
    let canonical_input = format!("{events_state_hash}|{store_state_hash}");
    let mut writer = CanonicalWriter::new(CORPORATE_HASH_DOMAIN)
        .map_err(|failure| CompanyError::new(format!("CORPORATE state hash failed: {failure}")))?;
    writer
        .text(CORPORATE_HASH_INPUT)
        .and_then(|()| writer.text(&canonical_input))
        .map_err(|failure| CompanyError::new(format!("CORPORATE state hash failed: {failure}")))?;
    Ok(writer.finish_hex())
}

fn decode_exact_json<T>(source: &str, label: &str) -> Result<T, CompanyError>
where
    T: serde::de::DeserializeOwned + Serialize,
{
    let value: T = serde_json::from_str(source)
        .map_err(|failure| CompanyError::new(format!("{label} decoding failed: {failure}")))?;
    let canonical = serde_json::to_string(&value)
        .map_err(|failure| CompanyError::new(format!("{label} encoding failed: {failure}")))?;
    if canonical != source {
        return Err(CompanyError::new(format!(
            "{label} is not exact canonical JSON"
        )));
    }
    Ok(value)
}

fn check_size(source: &str, maximum: usize, label: &str) -> Result<(), CompanyError> {
    if source.len() > maximum {
        return Err(CompanyError::new(format!(
            "{label} exceeds the {maximum}-byte canonical limit"
        )));
    }
    Ok(())
}

fn settlement_error(label: &str, diagnostic: String) -> CompanyError {
    CompanyError::new(format!("{label} failed: {diagnostic}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn explicit_owner_part_limits_accept_boundary_and_reject_one_over() {
        for (label, maximum) in [
            ("company states", MAX_COMPANY_STATES_V1),
            ("company lifecycle events", MAX_COMPANY_LIFECYCLE_EVENTS_V1),
            (
                "company observation batches",
                MAX_COMPANY_OBSERVATION_BATCHES_V1,
            ),
            ("aggregate company objects", MAX_COMPANY_OBJECTS_V1),
            ("termination events", MAX_TERMINATION_EVENTS_V1),
            (
                "termination price records",
                MAX_TERMINATION_PRICE_RECORDS_V1,
            ),
            ("termination execution plans", MAX_TERMINATION_PLANS_V1),
            ("termination quotes", MAX_TERMINATION_QUOTES_V1),
            ("termination queues", MAX_TERMINATION_QUEUES_V1),
            ("termination batches", MAX_TERMINATION_BATCHES_V1),
            ("termination cashflows", MAX_TERMINATION_CASHFLOWS_V1),
            (
                "termination settlement entries",
                MAX_TERMINATION_SETTLEMENT_ENTRIES_V1,
            ),
            (
                "aggregate termination settlement objects",
                MAX_TERMINATION_SETTLEMENT_OBJECTS_V1,
            ),
        ] {
            assert!(enforce_limit(label, maximum, maximum).is_ok(), "{label}");
            let failure = enforce_limit(label, maximum.saturating_add(1), maximum)
                .err()
                .unwrap_or_else(|| CompanyError::new("limit did not fail"));
            assert!(failure.message().contains("exceeds owner-part capacity"));
        }
        assert_eq!(aggregate_settlement_objects(1, 2), 3);
        assert!(enforce_limit(
            "aggregate termination settlement objects",
            aggregate_settlement_objects(1, MAX_TERMINATION_SETTLEMENT_OBJECTS_V1),
            MAX_TERMINATION_SETTLEMENT_OBJECTS_V1,
        )
        .is_err());
    }
}
