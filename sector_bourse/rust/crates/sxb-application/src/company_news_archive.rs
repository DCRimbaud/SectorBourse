//! 公司历史新闻档案的规范条目、排序、重复身份校验、分页与哈希单源。
//!
//! 职责：生产、旧档导入与 ABI 投影共用同一套条目身份、稳定排序、按公司分页和
//! `stateHash` 规范编码。
//! 边界：只处理不可变结构化事实，不读取游戏 API、持久化文件、UI 本地化或 JNI。

use std::cmp::Ordering;
use std::collections::BTreeSet;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::CompanyLifecycleReasonCodeV1;

use crate::PublicMarketSignalKindV1;

const HASH_DOMAIN: &str = "SXB_COMPANY_NEWS_ARCHIVE_V1";
const MAX_STABLE_ID_BYTES: usize = 160;

/// 历史新闻条目来源类型。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum CompanyNewsArchiveEntryKindV1 {
    /// 来自公开市场信号。
    PublicSignal,
    /// 来自公司生命周期事件。
    LifecycleEvent,
}

impl CompanyNewsArchiveEntryKindV1 {
    /// 返回跨语言协议与规范哈希使用的稳定名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::PublicSignal => "PUBLIC_SIGNAL",
            Self::LifecycleEvent => "LIFECYCLE_EVENT",
        }
    }

    fn parse(value: &str) -> Result<Self, CompanyNewsArchiveErrorV1> {
        match value {
            "PUBLIC_SIGNAL" => Ok(Self::PublicSignal),
            "LIFECYCLE_EVENT" => Ok(Self::LifecycleEvent),
            _ => Err(CompanyNewsArchiveErrorV1::InvalidEntry),
        }
    }
}

/// 一条通过字段闭合校验的公司历史新闻事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsArchiveEntryV1 {
    entry_id: String,
    company_id: String,
    market_id: Option<String>,
    game_day: i64,
    tick: i64,
    kind: CompanyNewsArchiveEntryKindV1,
    source_id: String,
    source_hash: String,
    signal_kind: Option<String>,
    effective_pressure_delta_bps: Option<i64>,
    lifecycle_reason: Option<String>,
}

impl CompanyNewsArchiveEntryV1 {
    /// 校验字段闭合后创建一条不可变档案事实，并派生稳定 `entryId`。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        company_id: String,
        market_id: Option<String>,
        game_day: i64,
        tick: i64,
        kind: &str,
        source_id: String,
        source_hash: String,
        signal_kind: Option<String>,
        effective_pressure_delta_bps: Option<i64>,
        lifecycle_reason: Option<String>,
    ) -> Result<Self, CompanyNewsArchiveErrorV1> {
        require_stable_id(&company_id)?;
        if let Some(value) = market_id.as_deref() {
            require_stable_id(value)?;
        }
        if game_day < 0 || tick < 0 {
            return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
        }
        let kind = CompanyNewsArchiveEntryKindV1::parse(kind)?;
        require_stable_id(&source_id)?;
        if !is_lower_sha256(&source_hash) {
            return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
        }
        match kind {
            CompanyNewsArchiveEntryKindV1::PublicSignal => {
                if market_id.is_none()
                    || signal_kind
                        .as_deref()
                        .and_then(PublicMarketSignalKindV1::from_name)
                        .is_none()
                    || effective_pressure_delta_bps.is_none()
                    || lifecycle_reason.is_some()
                {
                    return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
                }
            }
            CompanyNewsArchiveEntryKindV1::LifecycleEvent => {
                if market_id.is_some()
                    || signal_kind.is_some()
                    || effective_pressure_delta_bps.is_some()
                    || lifecycle_reason
                        .as_deref()
                        .is_none_or(|value| !is_lifecycle_reason(value))
                {
                    return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
                }
            }
        }
        let entry_id = format!("{company_id}:{}:{source_hash}", kind.as_str());
        Ok(Self {
            entry_id,
            company_id,
            market_id,
            game_day,
            tick,
            kind,
            source_id,
            source_hash,
            signal_kind,
            effective_pressure_delta_bps,
            lifecycle_reason,
        })
    }

    /// 返回由公司、条目类型和来源哈希派生的稳定身份。
    #[must_use]
    pub fn entry_id(&self) -> &str {
        &self.entry_id
    }

    /// 返回公司稳定 ID。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回关联市场稳定 ID；生命周期条目为空。
    #[must_use]
    pub fn market_id(&self) -> Option<&str> {
        self.market_id.as_deref()
    }

    /// 返回事件发生的非负游戏日。
    #[must_use]
    pub const fn game_day(&self) -> i64 {
        self.game_day
    }

    /// 返回事件发生日的非负 tick；跨日观察或生命周期事件为 0。
    #[must_use]
    pub const fn tick(&self) -> i64 {
        self.tick
    }

    /// 返回历史条目来源类型。
    #[must_use]
    pub const fn kind(&self) -> CompanyNewsArchiveEntryKindV1 {
        self.kind
    }

    /// 返回来源稳定 ID。
    #[must_use]
    pub fn source_id(&self) -> &str {
        &self.source_id
    }

    /// 返回来源规范 SHA-256。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }

    /// 返回公开市场信号类别；生命周期条目为空。
    #[must_use]
    pub fn signal_kind(&self) -> Option<&str> {
        self.signal_kind.as_deref()
    }

    /// 返回加权有效压力变化基点；生命周期条目为空。
    #[must_use]
    pub const fn effective_pressure_delta_bps(&self) -> Option<i64> {
        self.effective_pressure_delta_bps
    }

    /// 返回公司生命周期原因；公开信号条目为空。
    #[must_use]
    pub fn lifecycle_reason(&self) -> Option<&str> {
        self.lifecycle_reason.as_deref()
    }
}

/// 按公司、日期、tick、类型和来源稳定排序后的完整档案。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsArchiveSnapshotV1 {
    entries: Vec<CompanyNewsArchiveEntryV1>,
    state_hash: String,
}

impl CompanyNewsArchiveSnapshotV1 {
    /// 校验全量重复身份、按旧档案比较键排序并计算规范 `stateHash`。
    pub fn new(
        mut entries: Vec<CompanyNewsArchiveEntryV1>,
    ) -> Result<Self, CompanyNewsArchiveErrorV1> {
        let mut identities = BTreeSet::new();
        for entry in &entries {
            if !identities.insert(entry.entry_id.as_str()) {
                return Err(CompanyNewsArchiveErrorV1::DuplicateIdentity);
            }
        }
        entries.sort_by(compare_company_news_archive_entries);
        let state_hash = archive_state_hash(&entries)?;
        Ok(Self {
            entries,
            state_hash,
        })
    }

    /// 接收已严格排序的旧持久化条目并校验顺序、重复身份与规范哈希。
    pub fn from_ordered(
        entries: Vec<CompanyNewsArchiveEntryV1>,
    ) -> Result<Self, CompanyNewsArchiveErrorV1> {
        let mut identities = BTreeSet::new();
        for (index, entry) in entries.iter().enumerate() {
            if !identities.insert(entry.entry_id.as_str()) {
                return Err(CompanyNewsArchiveErrorV1::DuplicateIdentity);
            }
            if let Some(previous) = index
                .checked_sub(1)
                .and_then(|previous_index| entries.get(previous_index))
            {
                if compare_company_news_archive_entries(previous, entry) != Ordering::Less {
                    return Err(CompanyNewsArchiveErrorV1::InvalidOrder);
                }
            }
        }
        let state_hash = archive_state_hash(&entries)?;
        Ok(Self {
            entries,
            state_hash,
        })
    }

    /// 返回按稳定顺序保存的全部条目。
    #[must_use]
    pub fn entries(&self) -> &[CompanyNewsArchiveEntryV1] {
        &self.entries
    }

    /// 返回规范 SHA-256。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回指定公司的新到旧有序条目。
    #[must_use]
    pub fn entries_for_company(&self, company_id: &str) -> Vec<CompanyNewsArchiveEntryV1> {
        self.entries
            .iter()
            .filter(|entry| entry.company_id == company_id)
            .cloned()
            .collect()
    }

    /// 返回指定公司的一页；页码越界夹紧，空档案固定为第 0 页共 1 页。
    pub fn page_for_company(
        &self,
        company_id: &str,
        requested_page: i32,
        page_size: i32,
    ) -> Result<CompanyNewsArchivePageV1, CompanyNewsArchiveErrorV1> {
        if page_size <= 0 {
            return Err(CompanyNewsArchiveErrorV1::InvalidPage);
        }
        let company_entries = self.entries_for_company(company_id);
        let total_rows = i32::try_from(company_entries.len())
            .map_err(|_| CompanyNewsArchiveErrorV1::InvalidPage)?;
        let page_size_i64 = i64::from(page_size);
        let page_count_i64 = if total_rows == 0 {
            1
        } else {
            i64::from(total_rows)
                .checked_add(page_size_i64)
                .and_then(|value| value.checked_sub(1))
                .and_then(|value| value.checked_div(page_size_i64))
                .ok_or(CompanyNewsArchiveErrorV1::InvalidPage)?
        };
        let page_count = i32::try_from(page_count_i64.min(i64::from(i32::MAX)))
            .map_err(|_| CompanyNewsArchiveErrorV1::InvalidPage)?;
        let page_index = requested_page.clamp(0, page_count.saturating_sub(1));
        let start = i64::from(page_index)
            .checked_mul(page_size_i64)
            .ok_or(CompanyNewsArchiveErrorV1::InvalidPage)?;
        let end = start
            .checked_add(page_size_i64)
            .ok_or(CompanyNewsArchiveErrorV1::InvalidPage)?
            .min(i64::from(total_rows));
        let rows = if start >= i64::from(total_rows) {
            Vec::new()
        } else {
            let start =
                usize::try_from(start).map_err(|_| CompanyNewsArchiveErrorV1::InvalidPage)?;
            let end = usize::try_from(end).map_err(|_| CompanyNewsArchiveErrorV1::InvalidPage)?;
            company_entries[start..end].to_vec()
        };
        Ok(CompanyNewsArchivePageV1 {
            rows,
            page_index,
            page_count,
            total_rows,
        })
    }
}

/// 指定公司的一页历史新闻。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsArchivePageV1 {
    rows: Vec<CompanyNewsArchiveEntryV1>,
    page_index: i32,
    page_count: i32,
    total_rows: i32,
}

impl CompanyNewsArchivePageV1 {
    /// 返回本页条目。
    #[must_use]
    pub fn rows(&self) -> &[CompanyNewsArchiveEntryV1] {
        &self.rows
    }

    /// 返回夹紧后的零基页码。
    #[must_use]
    pub const fn page_index(&self) -> i32 {
        self.page_index
    }

    /// 返回最少为一的页数。
    #[must_use]
    pub const fn page_count(&self) -> i32 {
        self.page_count
    }

    /// 返回该公司全部条目数。
    #[must_use]
    pub const fn total_rows(&self) -> i32 {
        self.total_rows
    }
}

/// 公司历史新闻档案校验或分页失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyNewsArchiveErrorV1 {
    /// 条目字段或组合不闭合。
    InvalidEntry,
    /// 全档案出现重复 `entryId`。
    DuplicateIdentity,
    /// 旧持久化条目未按规范比较键严格递增。
    InvalidOrder,
    /// 页大小非正或页码规模溢出。
    InvalidPage,
    /// 规范哈希写入失败。
    CanonicalEncoding,
}

impl CompanyNewsArchiveErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidEntry => "SXB-COMPANY-NEWS-ARCHIVE-INPUT",
            Self::DuplicateIdentity => "SXB-COMPANY-NEWS-ARCHIVE-DUPLICATE",
            Self::InvalidOrder => "SXB-COMPANY-NEWS-ARCHIVE-ORDER",
            Self::InvalidPage => "SXB-COMPANY-NEWS-ARCHIVE-PAGE",
            Self::CanonicalEncoding => "SXB-COMPANY-NEWS-ARCHIVE-HASH",
        }
    }
}

impl Display for CompanyNewsArchiveErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::InvalidEntry => "company news archive entry is invalid",
            Self::DuplicateIdentity => "company news archive contains duplicate entry identity",
            Self::InvalidOrder => "company news archive entries are not strictly sorted",
            Self::InvalidPage => "company news archive page is invalid",
            Self::CanonicalEncoding => "company news archive canonical hash failed",
        })
    }
}

impl Error for CompanyNewsArchiveErrorV1 {}

/// 按稳定比较键排序两条档案事实：公司升序、游戏日降序、日内 tick 降序。
#[must_use]
pub fn compare_company_news_archive_entries(
    left: &CompanyNewsArchiveEntryV1,
    right: &CompanyNewsArchiveEntryV1,
) -> Ordering {
    left.company_id
        .cmp(&right.company_id)
        .then_with(|| right.game_day.cmp(&left.game_day))
        .then_with(|| right.tick.cmp(&left.tick))
        .then_with(|| left.kind.cmp(&right.kind))
        .then_with(|| left.source_hash.cmp(&right.source_hash))
        .then_with(|| left.source_id.cmp(&right.source_id))
}

/// 校验公开精简输入的公司、类型、来源哈希与 `entryId` 一致。
pub fn validate_company_news_archive_entry_identity(
    entry_id: &str,
    company_id: &str,
    kind: &str,
    source_hash: &str,
) -> Result<(), CompanyNewsArchiveErrorV1> {
    require_stable_id(company_id)?;
    let kind = CompanyNewsArchiveEntryKindV1::parse(kind)?;
    if !is_lower_sha256(source_hash) {
        return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
    }
    let expected = format!("{company_id}:{}:{source_hash}", kind.as_str());
    if entry_id != expected {
        return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
    }
    Ok(())
}

fn archive_state_hash(
    entries: &[CompanyNewsArchiveEntryV1],
) -> Result<String, CompanyNewsArchiveErrorV1> {
    let mut writer = CanonicalWriter::new(HASH_DOMAIN)
        .map_err(|_| CompanyNewsArchiveErrorV1::CanonicalEncoding)?;
    write_text(&mut writer, &entries.len().to_string())?;
    for entry in entries {
        write_text(&mut writer, &entry.company_id)?;
        write_text(&mut writer, entry.market_id.as_deref().unwrap_or(""))?;
        write_text(&mut writer, &entry.game_day.to_string())?;
        write_text(&mut writer, &entry.tick.to_string())?;
        write_text(&mut writer, entry.kind.as_str())?;
        write_text(&mut writer, &entry.source_id)?;
        write_text(&mut writer, &entry.source_hash)?;
        write_text(&mut writer, entry.signal_kind.as_deref().unwrap_or(""))?;
        let pressure = entry
            .effective_pressure_delta_bps
            .map(|value| value.to_string())
            .unwrap_or_default();
        write_text(&mut writer, &pressure)?;
        write_text(&mut writer, entry.lifecycle_reason.as_deref().unwrap_or(""))?;
    }
    Ok(writer.finish_hex())
}

fn write_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CompanyNewsArchiveErrorV1> {
    writer
        .text(value)
        .map_err(|_| CompanyNewsArchiveErrorV1::CanonicalEncoding)
}

fn require_stable_id(value: &str) -> Result<(), CompanyNewsArchiveErrorV1> {
    let bytes = value.as_bytes();
    if bytes.is_empty()
        || bytes.len() > MAX_STABLE_ID_BYTES
        || !bytes
            .iter()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(*byte, b'.' | b'_' | b':' | b'-'))
    {
        return Err(CompanyNewsArchiveErrorV1::InvalidEntry);
    }
    Ok(())
}

fn is_lower_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn is_lifecycle_reason(value: &str) -> bool {
    [
        CompanyLifecycleReasonCodeV1::CompanyRegistered,
        CompanyLifecycleReasonCodeV1::CompanyListed,
        CompanyLifecycleReasonCodeV1::ObservationUpdated,
        CompanyLifecycleReasonCodeV1::QualityDegraded,
        CompanyLifecycleReasonCodeV1::HistoryAdvanced,
        CompanyLifecycleReasonCodeV1::OwnershipReviewStarted,
        CompanyLifecycleReasonCodeV1::OwnershipReviewResolved,
        CompanyLifecycleReasonCodeV1::MarketMissingCandidate,
        CompanyLifecycleReasonCodeV1::MarketTombstoneConfirmed,
        CompanyLifecycleReasonCodeV1::MarketRebirthCandidate,
        CompanyLifecycleReasonCodeV1::MarketRebirthConfirmed,
        CompanyLifecycleReasonCodeV1::MarketReplaced,
        CompanyLifecycleReasonCodeV1::EnvironmentReset,
        CompanyLifecycleReasonCodeV1::InstrumentSuspended,
        CompanyLifecycleReasonCodeV1::DelistReviewStarted,
        CompanyLifecycleReasonCodeV1::InstrumentSettled,
        CompanyLifecycleReasonCodeV1::PolicyChanged,
        CompanyLifecycleReasonCodeV1::SettledMarketIgnored,
        CompanyLifecycleReasonCodeV1::IdempotencyConflict,
        CompanyLifecycleReasonCodeV1::InvalidObservation,
    ]
    .iter()
    .any(|reason| reason.persisted_name() == value)
}

#[cfg(test)]
mod tests {
    use super::{
        CompanyNewsArchiveEntryKindV1, CompanyNewsArchiveEntryV1, CompanyNewsArchiveErrorV1,
        CompanyNewsArchiveSnapshotV1,
    };

    fn hash(value: usize) -> String {
        format!("{value:064x}")
    }

    fn signal(company: &str, day: i64, tick: i64, index: usize) -> CompanyNewsArchiveEntryV1 {
        CompanyNewsArchiveEntryV1::new(
            company.to_owned(),
            Some("market-a".to_owned()),
            day,
            tick,
            "PUBLIC_SIGNAL",
            format!("signal-{index}"),
            hash(index + 1),
            Some("COMMODITY_DEFICIT".to_owned()),
            Some(-100 + index as i64),
            None,
        )
        .expect("valid archive signal")
    }

    fn lifecycle(company: &str, day: i64, index: usize) -> CompanyNewsArchiveEntryV1 {
        CompanyNewsArchiveEntryV1::new(
            company.to_owned(),
            None,
            day,
            0,
            "LIFECYCLE_EVENT",
            format!("event-{index}"),
            hash(index + 5000),
            None,
            None,
            Some("COMPANY_LISTED".to_owned()),
        )
        .expect("valid lifecycle archive entry")
    }

    #[test]
    fn freezes_empty_and_legacy_single_entry_hashes() {
        let empty = CompanyNewsArchiveSnapshotV1::new(Vec::new()).expect("empty snapshot");
        assert_eq!(
            empty.state_hash(),
            "277d340c333298b6b14b70e41abbcf732e0c5092c558b271b6d612546a029037"
        );

        let single = CompanyNewsArchiveSnapshotV1::new(vec![CompanyNewsArchiveEntryV1::new(
            "company-a".to_owned(),
            None,
            7,
            0,
            "LIFECYCLE_EVENT",
            "event-a".to_owned(),
            "a".repeat(64),
            None,
            None,
            Some("COMPANY_LISTED".to_owned()),
        )
        .expect("valid legacy archive entry")])
        .expect("single snapshot");
        assert_eq!(
            single.state_hash(),
            "71cc53361b81de8fb5d08ee43912feca36a41d2e821650f31db04e27aa26470c"
        );
        assert_eq!(
            single.entries()[0].entry_id(),
            format!("company-a:LIFECYCLE_EVENT:{}", "a".repeat(64))
        );
    }

    #[test]
    fn sorts_newest_first_by_company_day_tick_kind_and_source() {
        let archive = CompanyNewsArchiveSnapshotV1::new(vec![
            signal("company-a", 10, 1, 3),
            lifecycle("company-a", 10, 4),
            signal("company-b", 20, 0, 2),
            signal("company-a", 11, 0, 1),
        ])
        .expect("sorted snapshot");
        let company_a = archive.entries_for_company("company-a");
        assert_eq!(company_a.len(), 3);
        assert_eq!(company_a[0].game_day(), 11);
        assert_eq!(company_a[1].game_day(), 10);
        assert_eq!(
            company_a[1].kind(),
            CompanyNewsArchiveEntryKindV1::PublicSignal
        );
        assert_eq!(
            company_a[2].kind(),
            CompanyNewsArchiveEntryKindV1::LifecycleEvent
        );
        assert_eq!(archive.entries_for_company("company-b").len(), 1);
        assert!(archive.entries_for_company("company-missing").is_empty());
        assert_eq!(
            archive.state_hash(),
            "74fc7bf4cba8396229c36aa5a95a2352277c161386fb5f59f0360d3851708cb4"
        );
    }

    #[test]
    fn kind_ordinal_breaks_same_company_day_and_tick_ties() {
        let archive = CompanyNewsArchiveSnapshotV1::new(vec![
            lifecycle("company-a", 10, 4),
            signal("company-a", 10, 0, 1),
        ])
        .expect("kind tie snapshot");
        assert_eq!(
            archive.entries()[0].kind(),
            CompanyNewsArchiveEntryKindV1::PublicSignal
        );
        assert_eq!(
            archive.entries()[1].kind(),
            CompanyNewsArchiveEntryKindV1::LifecycleEvent
        );
    }

    #[test]
    fn rejects_duplicate_identity_even_when_payload_and_sort_are_non_adjacent() {
        let first = signal("company-a", 10, 0, 1);
        let middle = signal("company-a", 8, 0, 2);
        let duplicate = CompanyNewsArchiveEntryV1::new(
            "company-a".to_owned(),
            Some("market-a".to_owned()),
            5,
            1,
            "PUBLIC_SIGNAL",
            "signal-1".to_owned(),
            hash(2),
            Some("COMMODITY_DEFICIT".to_owned()),
            Some(-99),
            None,
        )
        .expect("valid duplicate candidate");
        assert_eq!(
            CompanyNewsArchiveSnapshotV1::new(vec![first, middle, duplicate]),
            Err(CompanyNewsArchiveErrorV1::DuplicateIdentity)
        );
    }

    #[test]
    fn preserves_empty_and_clamped_page_semantics_across_many_rows() {
        let empty = CompanyNewsArchiveSnapshotV1::new(Vec::new()).expect("empty snapshot");
        let empty_page = empty
            .page_for_company("company-a", 99, 10)
            .expect("empty page");
        assert!(empty_page.rows().is_empty());
        assert_eq!(empty_page.page_index(), 0);
        assert_eq!(empty_page.page_count(), 1);
        assert_eq!(empty_page.total_rows(), 0);

        for total in [1_usize, 5, 100, 1000] {
            let entries = (0..total)
                .map(|index| signal("company-a", index as i64, 0, index))
                .collect();
            let archive = CompanyNewsArchiveSnapshotV1::new(entries).expect("page archive");
            let page_size = if total == 1000 {
                100
            } else {
                total.max(1) as i32
            };
            let page_count = ((total as i32) + page_size - 1) / page_size;
            let clamped = archive
                .page_for_company("company-a", i32::MAX, page_size)
                .expect("clamped page");
            assert_eq!(clamped.page_count(), page_count);
            assert_eq!(clamped.page_index(), page_count - 1);
            assert_eq!(clamped.total_rows(), total as i32);
            assert_eq!(
                clamped.rows().len(),
                (total as i32 - (page_count - 1) * page_size) as usize
            );
        }
        let archive =
            CompanyNewsArchiveSnapshotV1::new(vec![signal("company-a", 1, 0, 0)]).expect("archive");
        assert_eq!(
            archive.page_for_company("company-a", 0, 0),
            Err(CompanyNewsArchiveErrorV1::InvalidPage)
        );
        assert_eq!(
            archive.page_for_company("company-a", 0, -1),
            Err(CompanyNewsArchiveErrorV1::InvalidPage)
        );
    }
}
