//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/official_close.rs
//! Crate：sxb-application
//!
//! 职责：
//!   收集每个交易日内已提交的股票 tick 报价，并在日切时生成不可变官方收盘认证快照。
//!   只有当日全部 tick 都存在、连续且唯一时才认证；收盘值使用版本化低中位数规则，而不是
//!   直接复制最后 tick、clean mark 或盘口价。认证快照和未完成日内观测进入 live runtime 快照。
//!
//! 边界与不变量：
//!   本模块不访问游戏、Java、JNI、UI 或文件；输入只能来自同一 runtime 已提交的
//!   `LiquiditySnapshot`。每个 `instrumentId + gameDay + policyVersion` 最多一个认证快照，
//!   同一日内相同 tick 不得被不同报价替换。认证历史完整保留，旧快照不得原地改写。
//!
//! 失败语义：
//!   缺失 tick、tick 不连续、重复冲突、非法价格或哈希不闭合均拒绝整次日切认证；对应标的
//!   当日不产生认证快照，调用方必须把终止结算视为样本不足，不得使用 fallback 价格。
//!
//! 线程/生命周期：
//!   值对象无内部同步，只能由持有 live runtime 写锁的主线程或 ABI owner 线程调用。
//!
//! 已知风险：
//!   当前策略只覆盖单 runtime 内每标的一日一报价序列；多市场加权认证仍需独立输入域。
//!   认证历史随运行时长增长，内存与单份快照字节预算由持久化层和实机大档验收负责；本模块
//!   不按业务日数或条数静默淘汰已认证快照。
//!   历史按标的共享写时复制快照页，每个认证快照只编码一次状态哈希记录；批量报价只在整批
//!   校验通过后通过流式 SHA-256 刷新一次状态哈希，逐条公共入口仍保留单条幂等语义。
//!
//! 最近修改：2026-12-22 07:04:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::CompanyCatalogRustRekeyV1;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::fmt::{Display, Formatter};
use std::sync::Arc;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_market::LiquiditySnapshot;

/// 当前官方收盘策略身份。
pub const OFFICIAL_CLOSE_POLICY_ID: &str = "sxb-official-close-tick-median-v1";
/// 当前官方收盘策略版本。
pub const OFFICIAL_CLOSE_POLICY_VERSION: u64 = 1;
/// 单个游戏日允许配置的官方收盘 tick 数上限。
pub const MAX_OFFICIAL_CLOSE_TICKS_PER_DAY: usize = 4_096;

const OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION_V1: u32 = 1;
const OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION: u32 = 2;
const OFFICIAL_CLOSE_HISTORY_HASH_DOMAIN: &str = "SXB_OFFICIAL_CLOSE_HISTORY_V1";
// V2 按标的维护追加链摘要并组合总哈希，V1 只用于旧快照校验与读时迁移。
const OFFICIAL_CLOSE_HISTORY_HASH_DOMAIN_V2: &str = "SXB_OFFICIAL_CLOSE_HISTORY_V2";
const OFFICIAL_CLOSE_INSTRUMENT_CHAIN_DOMAIN: &[u8] = b"SXB_OFFICIAL_CLOSE_INSTRUMENT_CHAIN_V1";
const OFFICIAL_CLOSE_SOURCE_HASH_DOMAIN: &str = "SXB_OFFICIAL_CLOSE_DAY_V1";
const CLOSE_PHASE: &str = "DAY_CLOSE";
const WEIGHT_RULE: &str = "EQUAL_COMMITTED_TICK";
const MEDIAN_RULE: &str = "LOWER_CENTER";
// 仅控制已完成块共享与尾部复制的粒度，不限制认证历史容量。
const SNAPSHOT_ENTRY_CHUNK_RECORDS: usize = 64;
// 空标的链摘要与零值 256 位摘要保持一致。
const EMPTY_INSTRUMENT_CHAIN_HASH: &str =
    "0000000000000000000000000000000000000000000000000000000000000000";

type OfficialCloseObservationsV1 =
    BTreeMap<String, BTreeMap<u64, BTreeMap<u64, OfficialCloseTickV1>>>;
type OfficialCloseSnapshotsV1 = BTreeMap<String, Arc<InstrumentOfficialCloseSnapshotsV1>>;

/// 官方收盘认证的稳定错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OfficialCloseErrorV1 {
    diagnostic: String,
}

impl OfficialCloseErrorV1 {
    fn new(diagnostic: impl Into<String>) -> Self {
        Self {
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for OfficialCloseErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for OfficialCloseErrorV1 {}

/// 单个已提交 tick 的官方收盘输入。
#[derive(Clone, Debug, Eq, PartialEq, Ord, PartialOrd)]
pub struct OfficialCloseTickV1 {
    tick: u64,
    clean_mark_raw: i64,
    quote_state_version: u64,
    quote_snapshot_hash: String,
}

impl OfficialCloseTickV1 {
    /// 创建一个可审计 tick 观测。
    pub fn new(
        tick: u64,
        clean_mark_raw: i64,
        quote_state_version: u64,
        quote_snapshot_hash: String,
    ) -> Result<Self, OfficialCloseErrorV1> {
        if tick > i64::MAX as u64 || quote_state_version > i64::MAX as u64 || clean_mark_raw <= 0 {
            return Err(OfficialCloseErrorV1::new(
                "official close tick, state version or price is outside the Java long range",
            ));
        }
        require_sha256(&quote_snapshot_hash, "quoteSnapshotHash")?;
        Ok(Self {
            tick,
            clean_mark_raw,
            quote_state_version,
            quote_snapshot_hash,
        })
    }

    /// 返回全局 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回已提交 clean mark raw。
    #[must_use]
    pub const fn clean_mark_raw(&self) -> i64 {
        self.clean_mark_raw
    }

    /// 返回来源报价状态版本。
    #[must_use]
    pub const fn quote_state_version(&self) -> u64 {
        self.quote_state_version
    }

    /// 返回报价快照哈希。
    #[must_use]
    pub fn quote_snapshot_hash(&self) -> &str {
        &self.quote_snapshot_hash
    }
}

/// 一个标的、一个游戏日的不可变官方收盘认证。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OfficialCloseSnapshotV1 {
    snapshot_id: String,
    instrument_id: String,
    game_day: u64,
    close_phase: String,
    raw_observation_count: u32,
    eligible_observation_count: u32,
    weight_rule: String,
    median_rule: String,
    official_close_raw: i64,
    policy_id: String,
    policy_version: u64,
    source_hash: String,
    source_state_version: u64,
    captured_tick: u64,
    selected_ticks: Vec<OfficialCloseTickV1>,
}

impl OfficialCloseSnapshotV1 {
    /// 从完整、连续且已排序的日内 tick 生成认证快照。
    pub fn certify(
        instrument_id: String,
        game_day: u64,
        ticks: Vec<OfficialCloseTickV1>,
        ticks_per_day: u32,
    ) -> Result<Self, OfficialCloseErrorV1> {
        let instrument_id = require_visible_identifier(instrument_id, "instrumentId", 128)?;
        let ticks_per_day = usize::try_from(ticks_per_day)
            .map_err(|_| OfficialCloseErrorV1::new("ticksPerDay exceeds usize"))?;
        if ticks_per_day == 0
            || ticks_per_day > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY
            || ticks.len() != ticks_per_day
        {
            return Err(OfficialCloseErrorV1::new(
                "official close requires exactly one observation per configured tick",
            ));
        }
        let mut ordered = ticks;
        ordered.sort_by_key(OfficialCloseTickV1::tick);
        if ordered.first().map(OfficialCloseTickV1::tick) != Some(0)
            || ordered.last().map(OfficialCloseTickV1::tick)
                != Some(u64::try_from(ticks_per_day.saturating_sub(1)).unwrap_or(u64::MAX))
        {
            return Err(OfficialCloseErrorV1::new(
                "official close observations must cover the complete day-local tick range",
            ));
        }
        for pair in ordered.windows(2) {
            if pair[0].tick.checked_add(1) != Some(pair[1].tick) {
                return Err(OfficialCloseErrorV1::new(
                    "official close observations must cover consecutive ticks",
                ));
            }
        }
        let mut prices = ordered
            .iter()
            .map(OfficialCloseTickV1::clean_mark_raw)
            .collect::<Vec<_>>();
        prices.sort_unstable();
        let middle = prices
            .len()
            .checked_sub(1)
            .ok_or_else(|| OfficialCloseErrorV1::new("official close has no observations"))?
            / 2;
        let official_close_raw = prices[middle];
        let captured_tick = ordered
            .last()
            .map(OfficialCloseTickV1::tick)
            .ok_or_else(|| OfficialCloseErrorV1::new("official close has no captured tick"))?;
        let source_hash = source_hash(&instrument_id, game_day, &ordered)?;
        let snapshot_id = stable_id("official-close", &[&instrument_id, &game_day.to_string()]);
        Ok(Self {
            snapshot_id,
            instrument_id,
            game_day,
            close_phase: CLOSE_PHASE.to_owned(),
            raw_observation_count: u32::try_from(ticks_per_day)
                .map_err(|_| OfficialCloseErrorV1::new("official close tick count exceeds u32"))?,
            eligible_observation_count: u32::try_from(ticks_per_day)
                .map_err(|_| OfficialCloseErrorV1::new("official close tick count exceeds u32"))?,
            weight_rule: WEIGHT_RULE.to_owned(),
            median_rule: MEDIAN_RULE.to_owned(),
            official_close_raw,
            policy_id: OFFICIAL_CLOSE_POLICY_ID.to_owned(),
            policy_version: OFFICIAL_CLOSE_POLICY_VERSION,
            source_hash,
            source_state_version: ordered
                .last()
                .map(OfficialCloseTickV1::quote_state_version)
                .ok_or_else(|| {
                    OfficialCloseErrorV1::new("official close has no source state version")
                })?,
            captured_tick,
            selected_ticks: ordered,
        })
    }

    /// 返回稳定快照身份。
    #[must_use]
    pub fn snapshot_id(&self) -> &str {
        &self.snapshot_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回收盘阶段。
    #[must_use]
    pub fn close_phase(&self) -> &str {
        &self.close_phase
    }

    /// 返回原始观测数。
    #[must_use]
    pub const fn raw_observation_count(&self) -> u32 {
        self.raw_observation_count
    }

    /// 返回合格观测数。
    #[must_use]
    pub const fn eligible_observation_count(&self) -> u32 {
        self.eligible_observation_count
    }

    /// 返回官方收盘 raw。
    #[must_use]
    pub const fn official_close_raw(&self) -> i64 {
        self.official_close_raw
    }

    /// 返回策略身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回策略版本。
    #[must_use]
    pub const fn policy_version(&self) -> u64 {
        self.policy_version
    }

    /// 返回来源证据哈希。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }

    /// 返回来源报价状态版本。
    #[must_use]
    pub const fn source_state_version(&self) -> u64 {
        self.source_state_version
    }

    /// 返回最后入选 tick。
    #[must_use]
    pub const fn captured_tick(&self) -> u64 {
        self.captured_tick
    }

    /// 返回按 tick 升序的完整来源观测。
    #[must_use]
    pub fn selected_ticks(&self) -> &[OfficialCloseTickV1] {
        &self.selected_ticks
    }

    fn validate(&self) -> Result<(), OfficialCloseErrorV1> {
        require_visible_identifier(self.instrument_id.clone(), "instrumentId", 128)?;
        if self.game_day > i64::MAX as u64 {
            return Err(OfficialCloseErrorV1::new(
                "official close game day exceeds Java long",
            ));
        }
        if self.close_phase != CLOSE_PHASE
            || self.weight_rule != WEIGHT_RULE
            || self.median_rule != MEDIAN_RULE
            || self.policy_id != OFFICIAL_CLOSE_POLICY_ID
            || self.policy_version != OFFICIAL_CLOSE_POLICY_VERSION
        {
            return Err(OfficialCloseErrorV1::new(
                "official close policy or phase is unsupported",
            ));
        }
        if self.raw_observation_count == 0
            || self.raw_observation_count != self.eligible_observation_count
            || self.raw_observation_count as usize != self.selected_ticks.len()
            || self.selected_ticks.len() > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY
            || self.selected_ticks.first().map(OfficialCloseTickV1::tick) != Some(0)
            || self.selected_ticks.last().map(OfficialCloseTickV1::tick)
                != Some(u64::try_from(self.selected_ticks.len().saturating_sub(1)).unwrap_or(0))
            || self.official_close_raw <= 0
            || self.source_state_version > i64::MAX as u64
        {
            return Err(OfficialCloseErrorV1::new(
                "official close observation counts or price are invalid",
            ));
        }
        for pair in self.selected_ticks.windows(2) {
            if pair[0].tick.checked_add(1) != Some(pair[1].tick) {
                return Err(OfficialCloseErrorV1::new(
                    "official close stored ticks are not consecutive",
                ));
            }
        }
        if self.selected_ticks.last().map(OfficialCloseTickV1::tick) != Some(self.captured_tick) {
            return Err(OfficialCloseErrorV1::new(
                "official close captured tick does not match stored evidence",
            ));
        }
        let expected_source =
            source_hash(&self.instrument_id, self.game_day, &self.selected_ticks)?;
        if self.source_hash != expected_source {
            return Err(OfficialCloseErrorV1::new(
                "official close source hash does not re-derive",
            ));
        }
        if self
            .selected_ticks
            .last()
            .map(OfficialCloseTickV1::quote_state_version)
            != Some(self.source_state_version)
        {
            return Err(OfficialCloseErrorV1::new(
                "official close source state version differs from its evidence",
            ));
        }
        let expected_id = stable_id(
            "official-close",
            &[&self.instrument_id, &self.game_day.to_string()],
        );
        if self.snapshot_id != expected_id {
            return Err(OfficialCloseErrorV1::new(
                "official close snapshot id does not re-derive",
            ));
        }
        let mut prices = self
            .selected_ticks
            .iter()
            .map(OfficialCloseTickV1::clean_mark_raw)
            .collect::<Vec<_>>();
        prices.sort_unstable();
        let expected_close = prices[prices.len().saturating_sub(1) / 2];
        if self.official_close_raw != expected_close {
            return Err(OfficialCloseErrorV1::new(
                "official close median does not re-derive",
            ));
        }
        Ok(())
    }
}

#[derive(Clone, Debug)]
struct OfficialCloseSnapshotEntryV1 {
    snapshot: OfficialCloseSnapshotV1,
    state_hash_record: Box<[u8]>,
}

impl OfficialCloseSnapshotEntryV1 {
    fn new(snapshot: OfficialCloseSnapshotV1) -> Result<Self, OfficialCloseErrorV1> {
        let state_hash_record = encode_snapshot_state_hash_record(&snapshot)?;
        Ok(Self {
            snapshot,
            state_hash_record,
        })
    }
}

impl PartialEq for OfficialCloseSnapshotEntryV1 {
    fn eq(&self, other: &Self) -> bool {
        self.snapshot == other.snapshot
    }
}

impl Eq for OfficialCloseSnapshotEntryV1 {}

#[derive(Clone, Debug, Eq, PartialEq)]
struct OfficialCloseEntryChunkNode {
    entries: Vec<Arc<OfficialCloseSnapshotEntryV1>>,
    previous: Option<Arc<OfficialCloseEntryChunkNode>>,
}

// 已完成块通过 Arc 共享，尾部最多 64 条；每日认证克隆只复制尾块与链指针，
// 每个标的同时维护追加式条目链摘要，历史总摘要不再每日重扫全部快照字节。
#[derive(Clone, Debug, Eq, PartialEq)]
struct InstrumentOfficialCloseSnapshotsV1 {
    completed: Option<Arc<OfficialCloseEntryChunkNode>>,
    tail: Vec<Arc<OfficialCloseSnapshotEntryV1>>,
    len: usize,
    chain_hash: String,
}

impl InstrumentOfficialCloseSnapshotsV1 {
    fn empty() -> Self {
        Self {
            completed: None,
            tail: Vec::new(),
            len: 0,
            chain_hash: EMPTY_INSTRUMENT_CHAIN_HASH.to_owned(),
        }
    }

    fn from_entries(
        mut entries: Vec<Arc<OfficialCloseSnapshotEntryV1>>,
    ) -> Result<Self, OfficialCloseErrorV1> {
        entries.sort_by_key(|entry| entry.snapshot.game_day());
        for pair in entries.windows(2) {
            if pair.first().map(|entry| entry.snapshot.game_day())
                == pair.get(1).map(|entry| entry.snapshot.game_day())
            {
                return Err(OfficialCloseErrorV1::new(
                    "official close history has a duplicate daily snapshot",
                ));
            }
        }
        let mut value = Self::empty();
        for entry in entries {
            value.append_ordered(entry)?;
        }
        Ok(value)
    }

    fn len(&self) -> usize {
        self.len
    }

    fn is_empty(&self) -> bool {
        self.len == 0
    }

    fn chain_hash(&self) -> &str {
        &self.chain_hash
    }

    fn last_entry(&self) -> Option<&Arc<OfficialCloseSnapshotEntryV1>> {
        self.tail
            .last()
            .or_else(|| self.completed.as_deref()?.entries.last())
    }

    fn last_game_day(&self) -> Option<u64> {
        self.last_entry().map(|entry| entry.snapshot.game_day())
    }

    fn snapshot(&self, game_day: u64) -> Option<&OfficialCloseSnapshotV1> {
        for entry in self.tail.iter().rev() {
            let current = entry.snapshot.game_day();
            if current == game_day {
                return Some(&entry.snapshot);
            }
            if current < game_day {
                return None;
            }
        }
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            for entry in node.entries.iter().rev() {
                let current = entry.snapshot.game_day();
                if current == game_day {
                    return Some(&entry.snapshot);
                }
                if current < game_day {
                    return None;
                }
            }
            cursor = node.previous.as_deref();
        }
        None
    }

    fn history_through(
        &self,
        through_day: u64,
        target_window_days: usize,
    ) -> Vec<OfficialCloseSnapshotV1> {
        let mut result = Vec::with_capacity(target_window_days.min(self.len));
        for entry in self.tail.iter().rev() {
            if entry.snapshot.game_day() <= through_day {
                result.push(entry.snapshot.clone());
                if result.len() >= target_window_days {
                    result.reverse();
                    return result;
                }
            }
        }
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            for entry in node.entries.iter().rev() {
                if entry.snapshot.game_day() <= through_day {
                    result.push(entry.snapshot.clone());
                    if result.len() >= target_window_days {
                        result.reverse();
                        return result;
                    }
                }
            }
            cursor = node.previous.as_deref();
        }
        result.reverse();
        result
    }

    fn iter(&self) -> impl Iterator<Item = &Arc<OfficialCloseSnapshotEntryV1>> {
        let mut chunks = Vec::new();
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            chunks.push(node.entries.as_slice());
            cursor = node.previous.as_deref();
        }
        chunks.reverse();
        if !self.tail.is_empty() {
            chunks.push(self.tail.as_slice());
        }
        chunks.into_iter().flat_map(|chunk| chunk.iter())
    }

    fn insert(
        &mut self,
        entry: Arc<OfficialCloseSnapshotEntryV1>,
    ) -> Result<bool, OfficialCloseErrorV1> {
        let game_day = entry.snapshot.game_day();
        match self.last_game_day() {
            Some(last) if last == game_day => return Ok(false),
            Some(last) if last > game_day => {
                let mut entries = self.iter().cloned().collect::<Vec<_>>();
                entries.push(entry);
                *self = Self::from_entries(entries)?;
                return Ok(true);
            }
            _ => {}
        }
        self.append_ordered(entry)?;
        Ok(true)
    }

    fn append_ordered(
        &mut self,
        entry: Arc<OfficialCloseSnapshotEntryV1>,
    ) -> Result<(), OfficialCloseErrorV1> {
        if self.tail.len() >= SNAPSHOT_ENTRY_CHUNK_RECORDS {
            let entries = std::mem::take(&mut self.tail);
            self.completed = Some(Arc::new(OfficialCloseEntryChunkNode {
                entries,
                previous: self.completed.take(),
            }));
        }
        self.chain_hash = extend_instrument_chain_hash(&self.chain_hash, &entry.state_hash_record)?;
        self.tail.push(entry);
        self.len = self
            .len
            .checked_add(1)
            .ok_or_else(|| OfficialCloseErrorV1::new("official close snapshot count overflow"))?;
        Ok(())
    }

    fn recompute_chain_hash(&self) -> Result<String, OfficialCloseErrorV1> {
        let mut chain = EMPTY_INSTRUMENT_CHAIN_HASH.to_owned();
        for entry in self.iter() {
            chain = extend_instrument_chain_hash(&chain, &entry.state_hash_record)?;
        }
        Ok(chain)
    }
}

fn extend_instrument_chain_hash(
    previous: &str,
    record: &[u8],
) -> Result<String, OfficialCloseErrorV1> {
    let mut hasher = Sha256::new();
    hasher.update(OFFICIAL_CLOSE_INSTRUMENT_CHAIN_DOMAIN);
    hasher.update(previous.as_bytes());
    hasher.update(
        u64::try_from(record.len())
            .map_err(|_| OfficialCloseErrorV1::new("official close hash record too large"))?
            .to_be_bytes(),
    );
    hasher.update(record);
    Ok(digest_to_hex(&hasher.finalize()))
}

/// 官方收盘观测与认证历史 owner。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OfficialCloseHistoryV1 {
    observations: Arc<OfficialCloseObservationsV1>,
    snapshots: Arc<OfficialCloseSnapshotsV1>,
    state_hash: String,
}

impl OfficialCloseHistoryV1 {
    /// 创建空历史。
    pub fn empty() -> Result<Self, OfficialCloseErrorV1> {
        let mut value = Self {
            observations: Arc::new(BTreeMap::new()),
            snapshots: Arc::new(BTreeMap::new()),
            state_hash: String::new(),
        };
        value.refresh_hash()?;
        Ok(value)
    }

    /// 记录一个已提交当前 tick 报价；相同报价幂等，不同报价冲突。
    pub fn observe(&mut self, quote: &LiquiditySnapshot) -> Result<bool, OfficialCloseErrorV1> {
        Ok(self.observe_committed_quotes(std::iter::once(quote))? == 1)
    }

    /// 原子记录同一提交时点的一批报价，并只在整批校验通过后刷新一次历史哈希。
    ///
    /// 全市场 tick 一次包含大量标的。逐条调用 [`Self::observe`] 会对同一份历史重复做
    /// 全量哈希，因此生产运行时应使用本方法；输入冲突或容量不足时不会插入任何一条报价。
    pub fn observe_committed_quotes<'a>(
        &mut self,
        quotes: impl IntoIterator<Item = &'a LiquiditySnapshot>,
    ) -> Result<usize, OfficialCloseErrorV1> {
        let inserted = self.observe_committed_quotes_deferred(quotes)?;
        if inserted > 0 {
            self.refresh_hash()?;
        }
        Ok(inserted)
    }

    /// 在同一事务内只追加当前报价并延后历史哈希，由调用方在最终提交边界统一刷新。
    pub(crate) fn observe_committed_quotes_deferred<'a>(
        &mut self,
        quotes: impl IntoIterator<Item = &'a LiquiditySnapshot>,
    ) -> Result<usize, OfficialCloseErrorV1> {
        let mut pending = BTreeMap::<(String, u64, u64), OfficialCloseTickV1>::new();
        for quote in quotes {
            let instrument_id =
                require_visible_identifier(quote.instrument_id().to_owned(), "instrumentId", 128)?;
            let tick = OfficialCloseTickV1::new(
                quote.tick(),
                quote.clean_mark().raw(),
                quote.state_version(),
                quote.snapshot_hash().to_owned(),
            )?;
            if tick.tick() >= MAX_OFFICIAL_CLOSE_TICKS_PER_DAY as u64 {
                return Err(OfficialCloseErrorV1::new(
                    "official close tick exceeds the supported day-local range",
                ));
            }
            if let Some(existing) = self
                .observations
                .get(&instrument_id)
                .and_then(|days| days.get(&quote.day_id()))
                .and_then(|day| day.get(&tick.tick()))
            {
                if existing != &tick {
                    return Err(OfficialCloseErrorV1::new(
                        "same official close tick cannot change its committed quote",
                    ));
                }
                continue;
            }
            let key = (instrument_id, quote.day_id(), tick.tick());
            if let Some(existing) = pending.get(&key) {
                if existing != &tick {
                    return Err(OfficialCloseErrorV1::new(
                        "same official close tick occurs twice with different quotes",
                    ));
                }
                continue;
            }
            pending.insert(key, tick);
        }
        let inserted = pending.len();
        let observations = Arc::make_mut(&mut self.observations);
        for ((instrument_id, game_day, _), tick) in pending {
            observations
                .entry(instrument_id)
                .or_default()
                .entry(game_day)
                .or_default()
                .insert(tick.tick(), tick);
        }
        Ok(inserted)
    }

    /// 对指定游戏日封存所有完整标的；不完整标的不会产生认证记录。
    pub fn certify_day(
        &mut self,
        game_day: u64,
        ticks_per_day: u32,
    ) -> Result<usize, OfficialCloseErrorV1> {
        let certified = self.certify_day_deferred(game_day, ticks_per_day)?;
        self.refresh_hash()?;
        Ok(certified)
    }

    /// 在同一事务内认证指定日并延后历史哈希，由调用方在最终提交边界统一刷新。
    pub(crate) fn certify_day_deferred(
        &mut self,
        game_day: u64,
        ticks_per_day: u32,
    ) -> Result<usize, OfficialCloseErrorV1> {
        if ticks_per_day == 0 || ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY {
            return Err(OfficialCloseErrorV1::new("ticksPerDay must be positive"));
        }
        let mut certified = 0usize;
        let instruments = self.observations.keys().cloned().collect::<Vec<String>>();
        let observations = Arc::make_mut(&mut self.observations);
        let snapshots = Arc::make_mut(&mut self.snapshots);
        for instrument_id in instruments {
            let Some(days) = observations.get_mut(&instrument_id) else {
                continue;
            };
            let Some(day) = days.remove(&game_day) else {
                continue;
            };
            let ticks = day.into_values().collect::<Vec<_>>();
            if ticks.len() != usize::try_from(ticks_per_day).unwrap_or(usize::MAX) {
                continue;
            }
            let snapshot = OfficialCloseSnapshotV1::certify(
                instrument_id.clone(),
                game_day,
                ticks,
                ticks_per_day,
            )?;
            if let Some(existing) = snapshots
                .get(&instrument_id)
                .and_then(|instrument| instrument.snapshot(game_day))
            {
                if existing != &snapshot {
                    return Err(OfficialCloseErrorV1::new(
                        "official close day already has a different snapshot",
                    ));
                }
                continue;
            }
            let entry = Arc::new(OfficialCloseSnapshotEntryV1::new(snapshot)?);
            let instrument = snapshots
                .entry(instrument_id)
                .or_insert_with(|| Arc::new(InstrumentOfficialCloseSnapshotsV1::empty()));
            if !Arc::make_mut(instrument).insert(entry)? {
                return Err(OfficialCloseErrorV1::new(
                    "official close day already has a different snapshot",
                ));
            }
            certified = certified.saturating_add(1);
        }
        observations.retain(|_, days| !days.is_empty());
        Ok(certified)
    }

    /// 返回至多 `target_window_days` 个最新认证日，按游戏日升序。
    pub fn history(
        &self,
        instrument_id: &str,
        through_game_day: u64,
        target_window_days: usize,
    ) -> Result<Vec<OfficialCloseSnapshotV1>, OfficialCloseErrorV1> {
        if target_window_days == 0 {
            return Err(OfficialCloseErrorV1::new(
                "official close target window must be positive",
            ));
        }
        let Some(values) = self.snapshots.get(instrument_id) else {
            return Ok(Vec::new());
        };
        Ok(values.history_through(through_game_day, target_window_days))
    }

    /// 返回所有认证快照数量。
    #[must_use]
    pub fn snapshot_count(&self) -> usize {
        self.snapshots
            .values()
            .map(|instrument| instrument.len())
            .sum()
    }

    /// 判断当前是否没有任何待封存观测或认证快照。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.observations.is_empty() && self.snapshots.is_empty()
    }

    /// 按公司目录股票主键映射重建未完成观测和已认证收盘历史，并重算来源/状态哈希。
    pub fn rekey_company_catalog(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
    ) -> Result<Self, OfficialCloseErrorV1> {
        rekey
            .validate()
            .map_err(|error| OfficialCloseErrorV1::new(error.to_string()))?;
        let mut observations = BTreeMap::new();
        for (legacy_instrument, days) in self.observations.iter() {
            let instrument = rekey
                .rekey_instrument_id(legacy_instrument)
                .map_err(|error| OfficialCloseErrorV1::new(error.to_string()))?;
            if observations
                .insert(instrument.clone(), days.clone())
                .is_some()
            {
                return Err(OfficialCloseErrorV1::new(format!(
                    "company catalog migration collides official close instrument {instrument}"
                )));
            }
        }
        let mut mapped_entries = BTreeMap::<String, Vec<Arc<OfficialCloseSnapshotEntryV1>>>::new();
        for (legacy_instrument, days) in self.snapshots.iter() {
            let instrument = rekey
                .rekey_instrument_id(legacy_instrument)
                .map_err(|error| OfficialCloseErrorV1::new(error.to_string()))?;
            if mapped_entries.contains_key(&instrument) {
                return Err(OfficialCloseErrorV1::new(format!(
                    "company catalog migration collides official close instrument {instrument}"
                )));
            }
            let mut entries = Vec::with_capacity(days.len());
            for entry in days.iter() {
                let snapshot = &entry.snapshot;
                let game_day = snapshot.game_day();
                let ticks_per_day = u32::try_from(snapshot.selected_ticks().len())
                    .map_err(|_| OfficialCloseErrorV1::new("official close tick count overflow"))?;
                let mapped = OfficialCloseSnapshotV1::certify(
                    instrument.clone(),
                    game_day,
                    snapshot.selected_ticks().to_vec(),
                    ticks_per_day,
                )?;
                if mapped.official_close_raw() != snapshot.official_close_raw() {
                    return Err(OfficialCloseErrorV1::new(
                        "official close certification changed under company migration",
                    ));
                }
                entries.push(Arc::new(OfficialCloseSnapshotEntryV1::new(mapped)?));
            }
            mapped_entries.insert(instrument, entries);
        }
        let mut snapshots = BTreeMap::new();
        for (instrument, entries) in mapped_entries {
            let snapshots_for_instrument =
                InstrumentOfficialCloseSnapshotsV1::from_entries(entries).map_err(|_| {
                    OfficialCloseErrorV1::new(
                        "company catalog migration duplicated an official close day",
                    )
                })?;
            snapshots.insert(instrument, Arc::new(snapshots_for_instrument));
        }
        let mut mapped = Self {
            observations: Arc::new(observations),
            snapshots: Arc::new(snapshots),
            state_hash: String::new(),
        };
        mapped.refresh_hash()?;
        mapped.validate()?;
        Ok(mapped)
    }

    /// 返回观测或认证历史涉及的标的集合。
    #[must_use]
    pub fn instrument_ids(&self) -> std::collections::BTreeSet<String> {
        self.observations
            .keys()
            .chain(self.snapshots.keys())
            .cloned()
            .collect()
    }

    /// 返回规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    #[cfg(test)]
    pub(crate) fn compute_legacy_v1_state_hash(&self) -> Result<String, OfficialCloseErrorV1> {
        compute_state_hash_uncached(&self.observations, &self.snapshots)
    }

    /// 校验所有观测、快照、裁剪边界与状态哈希。
    pub fn validate(&self) -> Result<(), OfficialCloseErrorV1> {
        self.validate_shape()?;
        for days in self.snapshots.values() {
            for entry in days.iter() {
                entry.snapshot.validate()?;
            }
            if days.recompute_chain_hash()? != days.chain_hash() {
                return Err(OfficialCloseErrorV1::new(
                    "official close instrument chain hash does not re-derive",
                ));
            }
        }
        if compute_state_hash_v2_uncached(self.observations.as_ref(), self.snapshots.as_ref())?
            != self.state_hash
        {
            return Err(OfficialCloseErrorV1::new(
                "official close history state hash does not re-derive",
            ));
        }
        Ok(())
    }

    fn validate_shape(&self) -> Result<(), OfficialCloseErrorV1> {
        for (instrument_id, days) in self.observations.iter() {
            require_visible_identifier(instrument_id.clone(), "instrumentId", 128)?;
            for (day, ticks) in days {
                if *day > i64::MAX as u64
                    || ticks.is_empty()
                    || ticks.len() > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY
                {
                    return Err(OfficialCloseErrorV1::new(
                        "official close observation day or tick set is invalid",
                    ));
                }
                for (tick, value) in ticks {
                    if *tick != value.tick() || *tick >= MAX_OFFICIAL_CLOSE_TICKS_PER_DAY as u64 {
                        return Err(OfficialCloseErrorV1::new(
                            "official close observation key differs from its tick",
                        ));
                    }
                }
            }
        }
        for (instrument_id, days) in self.snapshots.iter() {
            if days.is_empty() {
                return Err(OfficialCloseErrorV1::new(
                    "official close snapshot day map must not be empty",
                ));
            }
            let mut previous = None;
            for entry in days.iter() {
                let snapshot = &entry.snapshot;
                let day = snapshot.game_day();
                if previous.is_some_and(|previous_day| previous_day >= day) {
                    return Err(OfficialCloseErrorV1::new(
                        "official close snapshot days are not strictly increasing",
                    ));
                }
                previous = Some(day);
                if snapshot.instrument_id() != instrument_id {
                    return Err(OfficialCloseErrorV1::new(
                        "official close snapshot key differs from its payload",
                    ));
                }
            }
            if let Some(latest) = days.last_game_day() {
                if self
                    .observations
                    .get(instrument_id)
                    .is_some_and(|pending| pending.keys().any(|day| *day <= latest))
                {
                    return Err(OfficialCloseErrorV1::new(
                        "official close has pending observations at or before a certified day",
                    ));
                }
            }
        }
        Ok(())
    }

    /// 校验历史没有超过当前 runtime 的游戏日、局部 tick 或配置范围。
    pub fn validate_against_runtime(
        &self,
        current_day: u64,
        current_local_tick: u64,
        ticks_per_day: u32,
    ) -> Result<(), OfficialCloseErrorV1> {
        if ticks_per_day == 0 || ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY {
            return Err(OfficialCloseErrorV1::new(
                "runtime ticksPerDay is outside the official close range",
            ));
        }
        self.validate_shape()?;
        for (instrument_id, days) in self.observations.iter() {
            for (day, ticks) in days {
                if *day > current_day {
                    return Err(OfficialCloseErrorV1::new(format!(
                        "official close observation {instrument_id} is in a future day"
                    )));
                }
                if *day == current_day {
                    for tick in ticks.keys() {
                        if *tick > current_local_tick {
                            return Err(OfficialCloseErrorV1::new(format!(
                                "official close observation {instrument_id} is in a future tick"
                            )));
                        }
                    }
                }
            }
        }
        for (instrument_id, days) in self.snapshots.iter() {
            for entry in days.iter() {
                let snapshot = &entry.snapshot;
                if snapshot.game_day() >= current_day
                    || snapshot.captured_tick() != u64::from(ticks_per_day.saturating_sub(1))
                {
                    return Err(OfficialCloseErrorV1::new(format!(
                        "official close snapshot {instrument_id} is not a prior completed day"
                    )));
                }
            }
        }
        Ok(())
    }

    /// 校验历史与唯一市场时钟一致；当前日认证仅允许在闭市游标上存在。
    pub fn validate_against_market_clock(
        &self,
        current_day: u64,
        current_local_tick: u64,
        ticks_per_day: u32,
        closed: bool,
    ) -> Result<(), OfficialCloseErrorV1> {
        if ticks_per_day == 0 || ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY {
            return Err(OfficialCloseErrorV1::new(
                "market clock ticksPerDay is outside the official close range",
            ));
        }
        self.validate_shape()?;
        for (instrument_id, days) in self.observations.iter() {
            for (day, ticks) in days {
                if *day > current_day {
                    return Err(OfficialCloseErrorV1::new(format!(
                        "official close observation {instrument_id} is in a future day"
                    )));
                }
                if *day == current_day {
                    for tick in ticks.keys() {
                        if *tick > current_local_tick {
                            return Err(OfficialCloseErrorV1::new(format!(
                                "official close observation {instrument_id} is in a future tick"
                            )));
                        }
                    }
                }
            }
        }
        for (instrument_id, days) in self.snapshots.iter() {
            for entry in days.iter() {
                let snapshot = &entry.snapshot;
                if snapshot.game_day() > current_day
                    || (snapshot.game_day() == current_day && !closed)
                    || snapshot.captured_tick() != u64::from(ticks_per_day.saturating_sub(1))
                {
                    return Err(OfficialCloseErrorV1::new(format!(
                        "official close snapshot {instrument_id} is ahead of the committed market clock"
                    )));
                }
            }
        }
        Ok(())
    }

    pub(crate) fn validate_latest_against_market_clock(
        &self,
        current_day: u64,
        current_local_tick: u64,
        ticks_per_day: u32,
        closed: bool,
    ) -> Result<(), OfficialCloseErrorV1> {
        if ticks_per_day == 0 || ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY {
            return Err(OfficialCloseErrorV1::new(
                "market clock ticksPerDay is outside the official close range",
            ));
        }
        for (instrument_id, days) in self.observations.iter() {
            for (day, ticks) in days {
                if *day > current_day {
                    return Err(OfficialCloseErrorV1::new(format!(
                        "official close observation {instrument_id} is in a future day"
                    )));
                }
                if *day == current_day {
                    for tick in ticks.keys() {
                        if *tick > current_local_tick {
                            return Err(OfficialCloseErrorV1::new(format!(
                                "official close observation {instrument_id} is in a future tick"
                            )));
                        }
                    }
                }
            }
        }
        for (instrument_id, days) in self.snapshots.iter() {
            let Some(entry) = days.last_entry() else {
                continue;
            };
            let snapshot = &entry.snapshot;
            if snapshot.game_day() > current_day
                || (snapshot.game_day() == current_day && !closed)
                || snapshot.captured_tick() != u64::from(ticks_per_day.saturating_sub(1))
            {
                return Err(OfficialCloseErrorV1::new(format!(
                    "official close snapshot {instrument_id} is ahead of the committed market clock"
                )));
            }
        }
        Ok(())
    }

    /// 编码为严格 canonical JSON。
    pub fn encode_canonical(&self) -> Result<String, OfficialCloseErrorV1> {
        self.validate()?;
        let document = OfficialCloseHistoryDocumentV1::from(self);
        let encoded = serde_json::to_string(&document).map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close encode failed: {error}"))
        })?;
        if decode_canonical_inner(&encoded)?.0 != *self {
            return Err(OfficialCloseErrorV1::new(
                "official close canonical round trip changed the value",
            ));
        }
        Ok(encoded)
    }

    /// 从严格 canonical JSON 解码。
    pub fn decode_canonical(source: &str) -> Result<Self, OfficialCloseErrorV1> {
        Ok(Self::decode_canonical_with_legacy_state_hash(source)?.0)
    }

    pub(crate) fn decode_canonical_with_legacy_state_hash(
        source: &str,
    ) -> Result<(Self, Option<String>), OfficialCloseErrorV1> {
        let (decoded, legacy_state_hash) = decode_canonical_inner(source)?;
        let canonical = if let Some(legacy_hash) = legacy_state_hash.as_deref() {
            decoded.encode_canonical_legacy_v1(legacy_hash)?
        } else {
            decoded.encode_canonical()?
        };
        if canonical != source {
            return Err(OfficialCloseErrorV1::new(
                "official close JSON is not exact canonical text",
            ));
        }
        Ok((decoded, legacy_state_hash))
    }

    /// 将官方收盘历史编码为版本化强类型二进制快照。
    pub fn encode_binary(&self) -> Result<Vec<u8>, OfficialCloseErrorV1> {
        self.validate()?;
        encode_binary_snapshot(
            BinarySnapshotKind::OfficialCloseHistory,
            &OfficialCloseHistoryDocumentV1::from(self),
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close binary encode failed: {error}"))
        })
    }

    /// 从版本化强类型二进制快照恢复官方收盘历史。
    pub fn decode_binary(source: &[u8]) -> Result<Self, OfficialCloseErrorV1> {
        Ok(Self::decode_binary_with_legacy_state_hash(source)?.0)
    }

    pub(crate) fn decode_binary_with_legacy_state_hash(
        source: &[u8],
    ) -> Result<(Self, Option<String>), OfficialCloseErrorV1> {
        let document: OfficialCloseHistoryDocumentV1 = decode_binary_snapshot(
            BinarySnapshotKind::OfficialCloseHistory,
            source,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close binary decode failed: {error}"))
        })?;
        decode_history_document(document)
    }

    pub(crate) fn encode_canonical_legacy_v1(
        &self,
        legacy_state_hash: &str,
    ) -> Result<String, OfficialCloseErrorV1> {
        self.validate_entries_for_encoding()?;
        let document = document_with_hash(
            self,
            OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION_V1,
            legacy_state_hash,
        );
        serde_json::to_string(&document).map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close legacy encode failed: {error}"))
        })
    }

    pub(crate) fn encode_binary_legacy_v1(
        &self,
        legacy_state_hash: &str,
    ) -> Result<Vec<u8>, OfficialCloseErrorV1> {
        self.validate_entries_for_encoding()?;
        encode_binary_snapshot(
            BinarySnapshotKind::OfficialCloseHistory,
            &document_with_hash(
                self,
                OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION_V1,
                legacy_state_hash,
            ),
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!(
                "official close legacy binary encode failed: {error}"
            ))
        })
    }

    fn validate_entries_for_encoding(&self) -> Result<(), OfficialCloseErrorV1> {
        self.validate_shape()?;
        for days in self.snapshots.values() {
            for entry in days.iter() {
                entry.snapshot.validate()?;
            }
        }
        Ok(())
    }

    /// 重算完整官方收盘历史的规范哈希。
    pub(crate) fn refresh_hash(&mut self) -> Result<(), OfficialCloseErrorV1> {
        self.state_hash = compute_state_hash_v2_cached(&self.observations, &self.snapshots)?;
        Ok(())
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OfficialCloseHistoryDocumentV1 {
    schema_version: u32,
    policy_id: String,
    policy_version: u64,
    observations: Vec<OfficialCloseObservationDocumentV1>,
    snapshots: Vec<OfficialCloseSnapshotDocumentV1>,
    state_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OfficialCloseObservationDocumentV1 {
    instrument_id: String,
    game_day: u64,
    tick: u64,
    clean_mark_raw: i64,
    quote_state_version: u64,
    quote_snapshot_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OfficialCloseSnapshotDocumentV1 {
    snapshot_id: String,
    instrument_id: String,
    game_day: u64,
    close_phase: String,
    raw_observation_count: u32,
    eligible_observation_count: u32,
    weight_rule: String,
    median_rule: String,
    official_close_raw: i64,
    policy_id: String,
    policy_version: u64,
    source_hash: String,
    source_state_version: u64,
    captured_tick: u64,
    selected_ticks: Vec<OfficialCloseTickDocumentV1>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OfficialCloseTickDocumentV1 {
    tick: u64,
    clean_mark_raw: i64,
    quote_state_version: u64,
    quote_snapshot_hash: String,
}

impl From<&OfficialCloseHistoryV1> for OfficialCloseHistoryDocumentV1 {
    fn from(value: &OfficialCloseHistoryV1) -> Self {
        document_with_hash(
            value,
            OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION,
            &value.state_hash,
        )
    }
}

fn document_with_hash(
    value: &OfficialCloseHistoryV1,
    schema_version: u32,
    state_hash: &str,
) -> OfficialCloseHistoryDocumentV1 {
    let mut observations = Vec::new();
    for (instrument_id, days) in value.observations.iter() {
        for (game_day, ticks) in days {
            for tick in ticks.values() {
                observations.push(OfficialCloseObservationDocumentV1 {
                    instrument_id: instrument_id.clone(),
                    game_day: *game_day,
                    tick: tick.tick,
                    clean_mark_raw: tick.clean_mark_raw,
                    quote_state_version: tick.quote_state_version,
                    quote_snapshot_hash: tick.quote_snapshot_hash.clone(),
                });
            }
        }
    }
    let mut snapshots = Vec::new();
    for instrument in value.snapshots.values() {
        for entry in instrument.iter() {
            snapshots.push((&entry.snapshot).into());
        }
    }
    OfficialCloseHistoryDocumentV1 {
        schema_version,
        policy_id: OFFICIAL_CLOSE_POLICY_ID.to_owned(),
        policy_version: OFFICIAL_CLOSE_POLICY_VERSION,
        observations,
        snapshots,
        state_hash: state_hash.to_owned(),
    }
}

impl From<&OfficialCloseSnapshotV1> for OfficialCloseSnapshotDocumentV1 {
    fn from(value: &OfficialCloseSnapshotV1) -> Self {
        Self {
            snapshot_id: value.snapshot_id.clone(),
            instrument_id: value.instrument_id.clone(),
            game_day: value.game_day,
            close_phase: value.close_phase.clone(),
            raw_observation_count: value.raw_observation_count,
            eligible_observation_count: value.eligible_observation_count,
            weight_rule: value.weight_rule.clone(),
            median_rule: value.median_rule.clone(),
            official_close_raw: value.official_close_raw,
            policy_id: value.policy_id.clone(),
            policy_version: value.policy_version,
            source_hash: value.source_hash.clone(),
            source_state_version: value.source_state_version,
            captured_tick: value.captured_tick,
            selected_ticks: value
                .selected_ticks
                .iter()
                .map(|tick| OfficialCloseTickDocumentV1 {
                    tick: tick.tick,
                    clean_mark_raw: tick.clean_mark_raw,
                    quote_state_version: tick.quote_state_version,
                    quote_snapshot_hash: tick.quote_snapshot_hash.clone(),
                })
                .collect(),
        }
    }
}

fn decode_canonical_inner(
    source: &str,
) -> Result<(OfficialCloseHistoryV1, Option<String>), OfficialCloseErrorV1> {
    let document: OfficialCloseHistoryDocumentV1 =
        serde_json::from_str(source).map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close decode failed: {error}"))
        })?;
    decode_history_document(document)
}

fn decode_history_document(
    document: OfficialCloseHistoryDocumentV1,
) -> Result<(OfficialCloseHistoryV1, Option<String>), OfficialCloseErrorV1> {
    if (document.schema_version != OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION_V1
        && document.schema_version != OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION)
        || document.policy_id != OFFICIAL_CLOSE_POLICY_ID
        || document.policy_version != OFFICIAL_CLOSE_POLICY_VERSION
    {
        return Err(OfficialCloseErrorV1::new(
            "official close history policy or schema is unsupported",
        ));
    }
    let mut observations = OfficialCloseObservationsV1::new();
    for value in document.observations {
        let instrument_id = require_visible_identifier(value.instrument_id, "instrumentId", 128)?;
        let tick = OfficialCloseTickV1::new(
            value.tick,
            value.clean_mark_raw,
            value.quote_state_version,
            value.quote_snapshot_hash,
        )?;
        if observations
            .entry(instrument_id)
            .or_default()
            .entry(value.game_day)
            .or_default()
            .insert(tick.tick, tick)
            .is_some()
        {
            return Err(OfficialCloseErrorV1::new(
                "official close history has a duplicate observation",
            ));
        }
    }
    let mut raw_snapshots = BTreeMap::<String, BTreeMap<u64, OfficialCloseSnapshotV1>>::new();
    for value in document.snapshots {
        let snapshot = OfficialCloseSnapshotV1 {
            snapshot_id: value.snapshot_id,
            instrument_id: value.instrument_id,
            game_day: value.game_day,
            close_phase: value.close_phase,
            raw_observation_count: value.raw_observation_count,
            eligible_observation_count: value.eligible_observation_count,
            weight_rule: value.weight_rule,
            median_rule: value.median_rule,
            official_close_raw: value.official_close_raw,
            policy_id: value.policy_id,
            policy_version: value.policy_version,
            source_hash: value.source_hash,
            source_state_version: value.source_state_version,
            captured_tick: value.captured_tick,
            selected_ticks: value
                .selected_ticks
                .into_iter()
                .map(|tick| {
                    OfficialCloseTickV1::new(
                        tick.tick,
                        tick.clean_mark_raw,
                        tick.quote_state_version,
                        tick.quote_snapshot_hash,
                    )
                })
                .collect::<Result<Vec<_>, _>>()?,
        };
        let instrument_id = snapshot.instrument_id.clone();
        let game_day = snapshot.game_day;
        if raw_snapshots
            .entry(instrument_id)
            .or_default()
            .insert(game_day, snapshot)
            .is_some()
        {
            return Err(OfficialCloseErrorV1::new(
                "official close history has a duplicate daily snapshot",
            ));
        }
    }
    let mut snapshots = BTreeMap::new();
    for (instrument_id, days) in raw_snapshots {
        let mut entries = Vec::with_capacity(days.len());
        for snapshot in days.into_values() {
            snapshot.validate()?;
            entries.push(Arc::new(OfficialCloseSnapshotEntryV1::new(snapshot)?));
        }
        snapshots.insert(
            instrument_id,
            Arc::new(InstrumentOfficialCloseSnapshotsV1::from_entries(entries)?),
        );
    }
    let mut value = OfficialCloseHistoryV1 {
        observations: Arc::new(observations),
        snapshots: Arc::new(snapshots),
        state_hash: String::new(),
    };
    let legacy_state_hash = if document.schema_version == OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION_V1 {
        let computed = compute_state_hash_uncached(&value.observations, &value.snapshots)?;
        if computed != document.state_hash {
            return Err(OfficialCloseErrorV1::new(
                "legacy official close history state hash does not re-derive",
            ));
        }
        value.refresh_hash()?;
        Some(document.state_hash)
    } else {
        let computed = compute_state_hash_v2_uncached(&value.observations, &value.snapshots)?;
        if computed != document.state_hash {
            return Err(OfficialCloseErrorV1::new(
                "official close history state hash does not re-derive",
            ));
        }
        value.state_hash = document.state_hash;
        None
    };
    value.validate()?;
    Ok((value, legacy_state_hash))
}

fn source_hash(
    instrument_id: &str,
    game_day: u64,
    ticks: &[OfficialCloseTickV1],
) -> Result<String, OfficialCloseErrorV1> {
    let mut writer = CanonicalWriter::new(OFFICIAL_CLOSE_SOURCE_HASH_DOMAIN).map_err(|error| {
        OfficialCloseErrorV1::new(format!("official close domain failed: {error}"))
    })?;
    writer
        .text("policyId")
        .and_then(|()| writer.text(OFFICIAL_CLOSE_POLICY_ID))
        .and_then(|()| writer.text("policyVersion"))
        .and_then(|()| writer.signed_long("policyVersion", OFFICIAL_CLOSE_POLICY_VERSION as i64))
        .and_then(|()| writer.text("instrumentId"))
        .and_then(|()| writer.text(instrument_id))
        .and_then(|()| writer.signed_long("gameDay", game_day as i64))
        .and_then(|()| writer.signed_long("tickCount", ticks.len() as i64))
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close hash failed: {error}"))
        })?;
    for tick in ticks {
        writer
            .signed_long("tick", tick.tick as i64)
            .and_then(|()| writer.signed_long("cleanMarkRaw", tick.clean_mark_raw))
            .and_then(|()| writer.signed_long("quoteStateVersion", tick.quote_state_version as i64))
            .and_then(|()| writer.hash_reference("quoteSnapshotHash", &tick.quote_snapshot_hash))
            .map_err(|error| {
                OfficialCloseErrorV1::new(format!("official close tick hash failed: {error}"))
            })?;
    }
    Ok(writer.finish_hex())
}

fn history_hash_writer() -> Result<CanonicalWriter, OfficialCloseErrorV1> {
    CanonicalWriter::new(OFFICIAL_CLOSE_HISTORY_HASH_DOMAIN).map_err(|error| {
        OfficialCloseErrorV1::new(format!("official close domain failed: {error}"))
    })
}

fn history_hash_writer_v2() -> Result<CanonicalWriter, OfficialCloseErrorV1> {
    CanonicalWriter::new(OFFICIAL_CLOSE_HISTORY_HASH_DOMAIN_V2).map_err(|error| {
        OfficialCloseErrorV1::new(format!("official close domain failed: {error}"))
    })
}

fn write_history_state_hash_prefix(
    writer: &mut CanonicalWriter,
    observations: &OfficialCloseObservationsV1,
    snapshot_count: usize,
    schema_version: u32,
) -> Result<(), OfficialCloseErrorV1> {
    writer
        .signed_long("schemaVersion", i64::from(schema_version))
        .and_then(|()| writer.text("policyId"))
        .and_then(|()| writer.text(OFFICIAL_CLOSE_POLICY_ID))
        .and_then(|()| writer.signed_long("policyVersion", OFFICIAL_CLOSE_POLICY_VERSION as i64))
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close hash failed: {error}"))
        })?;
    let observation_count = observations
        .values()
        .flat_map(|days| days.values())
        .map(BTreeMap::len)
        .sum::<usize>();
    writer
        .signed_long("observationCount", observation_count as i64)
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close hash failed: {error}"))
        })?;
    for (instrument_id, days) in observations {
        for (game_day, ticks) in days {
            for tick in ticks.values() {
                writer
                    .text(instrument_id)
                    .and_then(|()| writer.signed_long("gameDay", *game_day as i64))
                    .and_then(|()| writer.signed_long("tick", tick.tick as i64))
                    .and_then(|()| writer.signed_long("cleanMarkRaw", tick.clean_mark_raw))
                    .and_then(|()| {
                        writer.signed_long("quoteStateVersion", tick.quote_state_version as i64)
                    })
                    .and_then(|()| {
                        writer.hash_reference("quoteSnapshotHash", &tick.quote_snapshot_hash)
                    })
                    .map_err(|error| {
                        OfficialCloseErrorV1::new(format!(
                            "official close observation hash failed: {error}"
                        ))
                    })?;
            }
        }
    }
    writer
        .signed_long("snapshotCount", snapshot_count as i64)
        .map_err(|error| OfficialCloseErrorV1::new(format!("official close hash failed: {error}")))
}

fn write_snapshot_state_hash_fields(
    writer: &mut CanonicalWriter,
    snapshot: &OfficialCloseSnapshotV1,
) -> Result<(), OfficialCloseErrorV1> {
    writer
        .text(snapshot.instrument_id())
        .and_then(|()| writer.signed_long("gameDay", snapshot.game_day() as i64))
        .and_then(|()| writer.signed_long("officialCloseRaw", snapshot.official_close_raw()))
        .and_then(|()| {
            writer.signed_long("sourceStateVersion", snapshot.source_state_version as i64)
        })
        .and_then(|()| writer.hash_reference("sourceHash", snapshot.source_hash()))
        .and_then(|()| {
            writer.signed_long(
                "eligibleObservationCount",
                i64::from(snapshot.eligible_observation_count()),
            )
        })
        .and_then(|()| writer.signed_long("capturedTick", snapshot.captured_tick() as i64))
        .map_err(|error| {
            OfficialCloseErrorV1::new(format!("official close snapshot hash failed: {error}"))
        })
}

fn encode_snapshot_state_hash_record(
    snapshot: &OfficialCloseSnapshotV1,
) -> Result<Box<[u8]>, OfficialCloseErrorV1> {
    let mut writer = history_hash_writer()?;
    write_snapshot_state_hash_fields(&mut writer, snapshot)?;
    let encoded = writer.into_bytes();
    let domain_prefix_len = 4usize
        .checked_add(OFFICIAL_CLOSE_HISTORY_HASH_DOMAIN.len())
        .ok_or_else(|| {
            OfficialCloseErrorV1::new("official close snapshot record prefix overflowed")
        })?;
    let record = encoded
        .get(domain_prefix_len..)
        .ok_or_else(|| OfficialCloseErrorV1::new("official close snapshot record is incomplete"))?;
    Ok(record.to_vec().into_boxed_slice())
}

fn compute_state_hash_v2_cached(
    observations: &OfficialCloseObservationsV1,
    snapshots: &OfficialCloseSnapshotsV1,
) -> Result<String, OfficialCloseErrorV1> {
    let snapshot_count = snapshots
        .values()
        .map(|instrument| instrument.len())
        .sum::<usize>();
    let mut writer = history_hash_writer_v2()?;
    write_history_state_hash_prefix(
        &mut writer,
        observations,
        snapshot_count,
        OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION,
    )?;
    for (instrument_id, instrument) in snapshots {
        let instrument_count = i64::try_from(instrument.len())
            .map_err(|_| OfficialCloseErrorV1::new("official close count exceeds i64"))?;
        writer
            .text("instrumentId")
            .and_then(|()| writer.text(instrument_id))
            .and_then(|()| writer.signed_long("snapshotCount", instrument_count))
            .and_then(|()| writer.hash_reference("chainHash", instrument.chain_hash()))
            .map_err(|error| {
                OfficialCloseErrorV1::new(format!("official close instrument hash failed: {error}"))
            })?;
    }
    Ok(writer.finish_hex())
}

fn compute_state_hash_v2_uncached(
    observations: &OfficialCloseObservationsV1,
    snapshots: &OfficialCloseSnapshotsV1,
) -> Result<String, OfficialCloseErrorV1> {
    let snapshot_count = snapshots
        .values()
        .map(|instrument| instrument.len())
        .sum::<usize>();
    let mut writer = history_hash_writer_v2()?;
    write_history_state_hash_prefix(
        &mut writer,
        observations,
        snapshot_count,
        OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION,
    )?;
    for (instrument_id, instrument) in snapshots {
        let chain = instrument.recompute_chain_hash()?;
        if chain != instrument.chain_hash() {
            return Err(OfficialCloseErrorV1::new(
                "official close instrument chain hash does not re-derive",
            ));
        }
        let instrument_count = i64::try_from(instrument.len())
            .map_err(|_| OfficialCloseErrorV1::new("official close count exceeds i64"))?;
        writer
            .text("instrumentId")
            .and_then(|()| writer.text(instrument_id))
            .and_then(|()| writer.signed_long("snapshotCount", instrument_count))
            .and_then(|()| writer.hash_reference("chainHash", &chain))
            .map_err(|error| {
                OfficialCloseErrorV1::new(format!("official close instrument hash failed: {error}"))
            })?;
    }
    Ok(writer.finish_hex())
}

fn compute_state_hash_uncached(
    observations: &OfficialCloseObservationsV1,
    snapshots: &OfficialCloseSnapshotsV1,
) -> Result<String, OfficialCloseErrorV1> {
    let snapshot_count = snapshots
        .values()
        .map(|instrument| instrument.len())
        .sum::<usize>();
    let mut writer = history_hash_writer()?;
    write_history_state_hash_prefix(
        &mut writer,
        observations,
        snapshot_count,
        OFFICIAL_CLOSE_HISTORY_SCHEMA_VERSION_V1,
    )?;
    for instrument in snapshots.values() {
        for entry in instrument.iter() {
            write_snapshot_state_hash_fields(&mut writer, &entry.snapshot)?;
        }
    }
    Ok(writer.finish_hex())
}

fn digest_to_hex(digest: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(digest.len().saturating_mul(2));
    for byte in digest {
        if let Some(high) = HEX.get(usize::from(byte >> 4)) {
            output.push(char::from(*high));
        }
        if let Some(low) = HEX.get(usize::from(byte & 0x0f)) {
            output.push(char::from(*low));
        }
    }
    output
}

fn stable_id(prefix: &str, parts: &[&str]) -> String {
    let Ok(mut writer) = CanonicalWriter::new("SXB_OFFICIAL_CLOSE_ID_V1") else {
        return prefix.to_owned();
    };
    for part in parts {
        if writer.text(part).is_err() {
            return prefix.to_owned();
        }
    }
    let hash = writer.finish_hex();
    format!("{prefix}-{}", hash.get(..40).unwrap_or(&hash))
}

fn require_visible_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, OfficialCloseErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(OfficialCloseErrorV1::new(format!(
            "{label} must be visible ASCII without spaces"
        )));
    }
    Ok(value)
}

fn require_sha256(value: &str, label: &str) -> Result<(), OfficialCloseErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(OfficialCloseErrorV1::new(format!(
            "{label} must be a lower-case SHA-256 value"
        )));
    }
    Ok(())
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{
        compute_state_hash_uncached, compute_state_hash_v2_cached, compute_state_hash_v2_uncached,
        OfficialCloseHistoryV1, OfficialCloseSnapshotV1,
    };
    use sha2::{Digest, Sha256};
    use sxb_market::LiquiditySnapshot;
    use sxb_types::{GenerationId, Price, Quantity, RateBps};

    #[test]
    fn daily_close_uses_tick_median_not_final_clean_mark() {
        let mut history = OfficialCloseHistoryV1::empty().expect("empty history");
        for (tick, raw) in [(0, 100), (1, 120), (2, 140)] {
            history
                .observe(&quote(raw, 3, tick).expect("quote"))
                .expect("observe");
        }
        assert_eq!(history.certify_day(3, 3).expect("certify"), 1);
        let values = history.history("equity:a", 3, 1).expect("history");
        assert_eq!(values[0].official_close_raw(), 120);
        assert_eq!(values[0].captured_tick(), 2);
    }

    #[test]
    fn batch_observation_is_atomic_and_refreshes_complete_history() {
        let mut history = OfficialCloseHistoryV1::empty().expect("empty history");
        let first = quote(100, 3, 0).expect("first quote");
        let second = quote(120, 3, 1).expect("second quote");
        assert_eq!(
            history
                .observe_committed_quotes([&first, &second])
                .expect("batch observe"),
            2
        );
        let committed = history.clone();
        let conflicting = quote(121, 3, 1).expect("conflicting quote");
        assert!(history.observe_committed_quotes([&conflicting]).is_err());
        assert_eq!(history, committed);
        assert_eq!(history.certify_day(3, 2).expect("certify"), 1);
        assert!(history.validate().is_ok());
    }

    #[test]
    fn incomplete_day_never_certifies_or_falls_back() {
        let mut history = OfficialCloseHistoryV1::empty().expect("empty history");
        history
            .observe(&quote(100, 4, 12).expect("quote"))
            .expect("observe");
        history
            .observe(&quote(140, 4, 14).expect("quote"))
            .expect("observe");
        assert_eq!(history.certify_day(4, 3).expect("certify"), 0);
        assert!(history
            .history("equity:a", 4, 1)
            .expect("history")
            .is_empty());
    }

    #[test]
    fn nonzero_start_tick_is_not_a_complete_day() {
        let mut history = OfficialCloseHistoryV1::empty().expect("empty history");
        for tick in 1..=2 {
            history
                .observe(&quote(100, 4, tick).expect("quote"))
                .expect("observe");
        }
        assert!(history.certify_day(4, 2).is_err());
        assert!(history
            .history("equity:a", 4, 1)
            .expect("history")
            .is_empty());
    }

    #[test]
    fn history_round_trips_and_retains_days_beyond_the_old_bound() {
        let mut history = OfficialCloseHistoryV1::empty().expect("empty history");
        for day in 0..130u64 {
            history
                .observe(&quote(100 + day as i64, day, 0).expect("quote"))
                .expect("observe");
            history.certify_day(day, 1).expect("certify");
        }
        assert_eq!(history.snapshot_count(), 130);
        let complete = history
            .history("equity:a", 129, 1_000)
            .expect("full history");
        assert_eq!(complete.len(), 130);
        assert_eq!(complete.first().map(|value| value.game_day()), Some(0));
        assert_eq!(complete.last().map(|value| value.game_day()), Some(129));
        let tail = history.history("equity:a", 129, 70).expect("large window");
        assert_eq!(tail.len(), 70);
        assert_eq!(tail.first().map(|value| value.game_day()), Some(60));
        assert_eq!(tail.last().map(|value| value.game_day()), Some(129));
        let encoded = history.encode_canonical().expect("encode");
        assert_eq!(
            OfficialCloseHistoryV1::decode_canonical(&encoded).expect("decode"),
            history
        );
    }

    #[test]
    fn legacy_v1_history_migrates_to_incremental_v2_hash() -> Result<(), Box<dyn std::error::Error>>
    {
        let mut history = OfficialCloseHistoryV1::empty()?;
        for day in 0_u64..3_u64 {
            history.observe(&quote(100 + day as i64, day, 0)?)?;
            assert_eq!(history.certify_day(day, 1)?, 1);
        }
        let legacy_hash =
            compute_state_hash_uncached(history.observations.as_ref(), history.snapshots.as_ref())?;
        assert_ne!(history.state_hash(), legacy_hash);
        let legacy_json = history.encode_canonical_legacy_v1(&legacy_hash)?;
        let decoded = OfficialCloseHistoryV1::decode_canonical(&legacy_json)?;
        assert_eq!(decoded, history);
        assert_eq!(decoded.encode_canonical()?, history.encode_canonical()?);
        let legacy_binary = history.encode_binary_legacy_v1(&legacy_hash)?;
        let decoded_binary = OfficialCloseHistoryV1::decode_binary(&legacy_binary)?;
        assert_eq!(decoded_binary, history);
        assert_eq!(decoded_binary.encode_binary()?, history.encode_binary()?);
        Ok(())
    }

    #[test]
    fn streaming_hash_and_incremental_records_match_full_reference_after_every_mutation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut history = OfficialCloseHistoryV1::empty()?;
        assert_hashes_match_reference(&history)?;
        for day in 0_u64..4_u64 {
            for tick in 0_u64..2_u64 {
                for (index, instrument) in ["equity:a", "equity:b", "equity:c"].iter().enumerate() {
                    let price = fixture_price(10_000, day, tick, index)?;
                    let hash_byte = fixture_hash_byte(day, tick, index)?;
                    history.observe(&quote_for(instrument, price, day, tick, hash_byte)?)?;
                    assert_hashes_match_reference(&history)?;
                }
            }
            assert_eq!(history.certify_day(day, 2)?, 3);
            assert_hashes_match_reference(&history)?;
        }
        let encoded = history.encode_canonical()?;
        let decoded = OfficialCloseHistoryV1::decode_canonical(&encoded)?;
        assert_eq!(decoded, history);
        assert_hashes_match_reference(&decoded)?;

        history.observe(&quote_for("equity:a", 30_000, 4, 0, b'a')?)?;
        assert_hashes_match_reference(&history)?;
        let conflict = quote_for("equity:a", 99_999, 4, 0, b'f')?;
        let before = history.clone();
        assert!(history.observe(&conflict).is_err());
        assert_eq!(history, before);
        assert_hashes_match_reference(&history)?;

        let branch_base = history.clone();
        let branch_base_json = branch_base.encode_canonical()?;
        let mut branch = history.clone();
        branch.observe(&quote_for("equity:a", 30_010, 4, 1, b'b')?)?;
        assert_hashes_match_reference(&branch)?;
        assert_eq!(branch.certify_day(4, 2)?, 1);
        assert_hashes_match_reference(&branch)?;
        assert_eq!(history, branch_base);
        assert_eq!(history.encode_canonical()?, branch_base_json);
        assert_ne!(branch.state_hash(), history.state_hash());
        Ok(())
    }

    #[test]
    fn out_of_order_day_certification_rebuilds_sorted_hash_records_exactly(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut history = OfficialCloseHistoryV1::empty()?;
        history.observe(&quote_for("equity:a", 50_000, 5, 0, b'a')?)?;
        history.observe(&quote_for("equity:a", 10_000, 1, 0, b'b')?)?;
        assert_eq!(history.certify_day(5, 1)?, 1);
        assert_hashes_match_reference(&history)?;
        assert_eq!(history.certify_day(1, 1)?, 1);
        assert_hashes_match_reference(&history)?;
        let values = history.history("equity:a", 10, 10)?;
        assert_eq!(
            values
                .iter()
                .map(OfficialCloseSnapshotV1::game_day)
                .collect::<Vec<_>>(),
            vec![1, 5]
        );
        let encoded = history.encode_canonical()?;
        assert_eq!(OfficialCloseHistoryV1::decode_canonical(&encoded)?, history);
        Ok(())
    }

    #[test]
    fn cached_hash_and_canonical_json_match_pinned_fixture(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut history = OfficialCloseHistoryV1::empty()?;
        for day in 0_u64..3_u64 {
            for tick in 0_u64..2_u64 {
                for (index, instrument) in ["equity:a", "equity:b", "equity:c"].iter().enumerate() {
                    let price = fixture_price(20_000, day, tick, index)?;
                    let hash_byte = fixture_hash_byte(day, tick, index)?;
                    history.observe(&quote_for(instrument, price, day, tick, hash_byte)?)?;
                }
            }
            assert_eq!(history.certify_day(day, 2)?, 3);
        }
        let encoded = history.encode_canonical()?;
        let encoded_digest = Sha256::digest(encoded.as_bytes());
        let encoded_hash = hex_digest(&encoded_digest);
        assert_eq!(
            history.state_hash(),
            "1e404a4696701f809596dcd7d90cd0a403a807d16d640a0b99ee360ba620e1f5"
        );
        assert_eq!(encoded.len(), 7_062);
        assert_eq!(
            encoded_hash,
            "4099edf07a2ca4830e7a3754265ac005194648b28f7b39e06f47c41a7b9e2afd"
        );
        assert_eq!(OfficialCloseHistoryV1::decode_canonical(&encoded)?, history);
        Ok(())
    }

    fn assert_hashes_match_reference(
        history: &OfficialCloseHistoryV1,
    ) -> Result<(), Box<dyn std::error::Error>> {
        let reference = compute_state_hash_v2_uncached(
            history.observations.as_ref(),
            history.snapshots.as_ref(),
        )?;
        let cached = compute_state_hash_v2_cached(
            history.observations.as_ref(),
            history.snapshots.as_ref(),
        )?;
        assert_eq!(cached, reference);
        assert_eq!(history.state_hash(), reference);
        for instrument in history.snapshots.values() {
            assert_eq!(instrument.recompute_chain_hash()?, instrument.chain_hash());
        }
        Ok(())
    }

    fn hex_digest(digest: &[u8]) -> String {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let mut output = String::with_capacity(digest.len().saturating_mul(2));
        for byte in digest {
            if let Some(high) = HEX.get(usize::from(byte >> 4)) {
                output.push(char::from(*high));
            }
            if let Some(low) = HEX.get(usize::from(byte & 0x0f)) {
                output.push(char::from(*low));
            }
        }
        output
    }

    fn fixture_price(
        base: i64,
        day: u64,
        tick: u64,
        instrument: usize,
    ) -> Result<i64, Box<dyn std::error::Error>> {
        let day_offset = i64::try_from(day)?
            .checked_mul(100)
            .ok_or("fixture day offset overflow")?;
        let tick_offset = i64::try_from(tick)?
            .checked_mul(10)
            .ok_or("fixture tick offset overflow")?;
        let instrument_offset = i64::try_from(instrument)?;
        base.checked_add(day_offset)
            .and_then(|value| value.checked_add(tick_offset))
            .and_then(|value| value.checked_add(instrument_offset))
            .ok_or_else(|| "fixture price overflow".into())
    }

    fn fixture_hash_byte(
        day: u64,
        tick: u64,
        instrument: usize,
    ) -> Result<u8, Box<dyn std::error::Error>> {
        let combined = day
            .checked_add(tick)
            .and_then(|value| value.checked_add(u64::try_from(instrument).ok()?))
            .ok_or("fixture hash index overflow")?;
        let offset = u8::try_from(combined % 6)?;
        b'a'.checked_add(offset)
            .ok_or_else(|| "fixture hash byte overflow".into())
    }

    fn quote(
        price: i64,
        day: u64,
        tick: u64,
    ) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
        quote_for("equity:a", price, day, tick, b'a')
    }

    fn quote_for(
        instrument_id: &str,
        price: i64,
        day: u64,
        tick: u64,
        hash_byte: u8,
    ) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
        let quote_hash = char::from(hash_byte).to_string().repeat(64);
        Ok(LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            tick,
            day,
            GenerationId::parse("0000000001")?.to_string(),
            Price::from_raw(price)?,
            Price::from_raw(price.saturating_sub(1))?,
            Price::from_raw(price.saturating_add(1))?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(10)?,
            Quantity::from_units(1)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(0)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(100)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            1,
            quote_hash,
            1,
            "b".repeat(64),
            "c".repeat(64),
            "participant-open".to_owned(),
            "d".repeat(64),
            "participant-liquidity".to_owned(),
            "e".repeat(64),
            1,
        )?)
    }
}
