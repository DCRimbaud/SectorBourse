//! 公司当前条件资讯行与公开资讯流投影。
//!
//! 职责：把不可变市场观察、活跃公开信号和公司历史档案筛选、去重、排序为稳定只读行。
//! 边界：不读取游戏 API、不生成模板新闻、不执行 UI 控件动作，也不修改信号或档案。

use crate::company_news_archive::validate_company_news_archive_entry_identity;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};

const PUBLIC_SIGNAL_SOURCE_DOMAIN: &str = "SXB_PUBLIC_SIGNAL_SOURCE_V1";
const CONDITION_SOURCE_PREFIX: &str = "sxb.condition.";

/// 单个市场条件观察输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsConditionInputV1 {
    /// 条件规格稳定标识。
    pub condition_id: String,
    /// 条件实例稳定 token。
    pub instance_id: String,
    /// 条件显示名；空串回退到条件规格 ID。
    pub display_name: String,
    /// 相关商品稳定标识列表。
    pub related_commodity_ids: Vec<String>,
}

/// 单个市场商品观察输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsCommodityInputV1 {
    /// 商品原始稳定标识。
    pub id: String,
    /// 商品显示名。
    pub display_name: String,
    /// 来源 Mod 标识。
    pub source_mod_id: String,
}

/// 单个市场观察输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsMarketInputV1 {
    /// 市场稳定标识。
    pub market_id: String,
    /// 市场显示名。
    pub name: String,
    /// 当前条件实例。
    pub conditions: Vec<CompanyNewsConditionInputV1>,
    /// 当前市场商品。
    pub commodities: Vec<CompanyNewsCommodityInputV1>,
}

/// 活跃公开信号最小输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsSignalInputV1 {
    /// 稳定来源 ID。
    pub source_id: String,
    /// 规范来源哈希，用于把结果回映到原信号对象。
    pub source_hash: String,
    /// 影响市场 ID。
    pub market_id: String,
    /// 来源首次可观察游戏日。
    pub source_day: i64,
    /// 有效天数。
    pub expires_after_days: i64,
}

/// 公司历史档案条目最小输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsArchiveInputV1 {
    /// 稳定档案条目 ID。
    pub entry_id: String,
    /// 档案内保存的来源展示键；公开事件命中时为 `editorial.v1.*`，否则为原始稳定来源 ID。
    pub source_id: String,
    /// 公司稳定 ID。
    pub company_id: String,
    /// 事件游戏日。
    pub game_day: i64,
    /// 条目类型：`PUBLIC_SIGNAL` 或 `LIFECYCLE_EVENT`。
    pub kind: String,
    /// 规范来源哈希。
    pub source_hash: String,
    /// 公开信号类别枚举名；生命周期条目为空。
    pub signal_kind: Option<String>,
    /// 市场 ID；生命周期条目为空。
    pub market_id: Option<String>,
    /// 生命周期原因枚举名；公开信号条目为空。
    pub lifecycle_reason: Option<String>,
}

/// 一行当前条件资讯。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyConditionNewsRowV1 {
    /// 已组合显示名和相关商品文本。
    pub event_text: String,
    /// 市场显示名。
    pub market_name: String,
    /// 匹配到的活跃条件信号哈希。
    pub signal_source_hash: Option<String>,
}

/// 公司资讯流行来源类型。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyNewsRowKindV1 {
    /// 当前市场条件。
    CurrentCondition,
    /// 活跃公开信号。
    PublicSignal,
    /// 已归档公开信号。
    ArchivedSignal,
    /// 公司生命周期事件。
    LifecycleEvent,
}

impl CompanyNewsRowKindV1 {
    /// 返回稳定 ABI 枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::CurrentCondition => "CURRENT_CONDITION",
            Self::PublicSignal => "PUBLIC_SIGNAL",
            Self::ArchivedSignal => "ARCHIVED_SIGNAL",
            Self::LifecycleEvent => "LIFECYCLE_EVENT",
        }
    }
}

/// 一行公司公开资讯流。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyNewsFeedRowV1 {
    /// 行来源类型。
    pub kind: CompanyNewsRowKindV1,
    /// 公开日期。
    pub day: i64,
    /// 事件显示文本。
    pub event_text: String,
    /// 市场显示名；生命周期条目为空串。
    pub market_name: String,
    /// 活跃公开信号哈希。
    pub signal_source_hash: Option<String>,
    /// 历史档案条目 ID。
    pub archive_entry_id: Option<String>,
    /// 稳定排序末级键；通常为来源哈希或空串。
    pub sort_key: String,
}

/// 公司资讯投影拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyNewsProjectionErrorV1 {
    /// 游戏日或档案日期为负。
    InvalidDay,
    /// 可见窗口或行上限非正。
    InvalidLimit,
    /// 稳定标识、哈希或枚举组合非法。
    InvalidInput,
    /// 信号有效天数越界。
    InvalidSignal,
    /// 历史档案类型与字段组合矛盾。
    InvalidArchive,
}

impl CompanyNewsProjectionErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidDay => "SXB-COMPANY-NEWS-DAY",
            Self::InvalidLimit => "SXB-COMPANY-NEWS-LIMIT",
            Self::InvalidInput => "SXB-COMPANY-NEWS-INPUT",
            Self::InvalidSignal => "SXB-COMPANY-NEWS-SIGNAL",
            Self::InvalidArchive => "SXB-COMPANY-NEWS-ARCHIVE",
        }
    }
}

/// 投影当前市场条件行，按输入市场与条件顺序保留首次实例并应用可见上限。
pub fn project_company_condition_news_rows(
    markets: &[CompanyNewsMarketInputV1],
    signals: &[CompanyNewsSignalInputV1],
    game_day: i64,
    filter_by_game_day: bool,
    limit: usize,
) -> Result<Vec<CompanyConditionNewsRowV1>, CompanyNewsProjectionErrorV1> {
    if filter_by_game_day && game_day < 0 {
        return Err(CompanyNewsProjectionErrorV1::InvalidDay);
    }
    if limit == 0 || markets.is_empty() {
        return Ok(Vec::new());
    }
    let active_signals = active_condition_signals(signals, game_day, filter_by_game_day)?;
    let mut seen_instances = BTreeSet::new();
    let mut rows = Vec::new();
    for market in markets {
        for condition in &market.conditions {
            if rows.len() >= limit {
                return Ok(rows);
            }
            if !seen_instances.insert(condition.instance_id.as_str()) {
                continue;
            }
            rows.push(CompanyConditionNewsRowV1 {
                event_text: condition_text(market, condition),
                market_name: market.name.clone(),
                signal_source_hash: matched_condition_signal_hash(
                    market,
                    condition,
                    &active_signals,
                ),
            });
        }
    }
    Ok(rows)
}

/// 投影公司公开资讯流；可选合并已按公司筛选的历史档案并按活跃来源哈希去重。
pub fn project_company_news_feed(
    markets: &[CompanyNewsMarketInputV1],
    signals: &[CompanyNewsSignalInputV1],
    game_day: i64,
    archive: Option<&[CompanyNewsArchiveInputV1]>,
) -> Result<Vec<CompanyNewsFeedRowV1>, CompanyNewsProjectionErrorV1> {
    if game_day < 0 {
        return Err(CompanyNewsProjectionErrorV1::InvalidDay);
    }
    validate_signals(signals)?;
    validate_archive(archive.unwrap_or(&[]))?;
    project_validated_company_news_feed(markets, signals, game_day, archive)
}

/// 投影指定公司的公开资讯流，并在 Rust 内按公司筛选和校验完整档案输入。
pub fn project_company_news_feed_for_company(
    markets: &[CompanyNewsMarketInputV1],
    signals: &[CompanyNewsSignalInputV1],
    game_day: i64,
    company_id: &str,
    archive: &[CompanyNewsArchiveInputV1],
) -> Result<Vec<CompanyNewsFeedRowV1>, CompanyNewsProjectionErrorV1> {
    if game_day < 0 {
        return Err(CompanyNewsProjectionErrorV1::InvalidDay);
    }
    validate_signals(signals)?;
    validate_archive(archive)?;
    let company_entries = archive
        .iter()
        .filter(|entry| entry.company_id == company_id)
        .cloned()
        .collect::<Vec<_>>();
    project_validated_company_news_feed(
        markets,
        signals,
        game_day,
        Some(company_entries.as_slice()),
    )
}

fn project_validated_company_news_feed(
    markets: &[CompanyNewsMarketInputV1],
    signals: &[CompanyNewsSignalInputV1],
    game_day: i64,
    archive: Option<&[CompanyNewsArchiveInputV1]>,
) -> Result<Vec<CompanyNewsFeedRowV1>, CompanyNewsProjectionErrorV1> {
    let conditions =
        project_company_condition_news_rows(markets, signals, game_day, true, usize::MAX)?;
    let active_signal_days = signals
        .iter()
        .filter(|signal| signal_active_on(signal, game_day))
        .map(|signal| (signal.source_hash.as_str(), signal.source_day))
        .collect::<BTreeMap<_, _>>();
    let mut rows = conditions
        .into_iter()
        .map(|condition| {
            let sort_key = condition.signal_source_hash.clone().unwrap_or_default();
            // 当前条件在持续期间每天都会被重新投影，但它的新闻日期应固定在匹配信号的
            // 首次来源日；否则同一事件会每天换一个日期和 rowId，看起来像连续日更新闻。
            let day = condition
                .signal_source_hash
                .as_deref()
                .and_then(|hash| active_signal_days.get(hash).copied())
                .unwrap_or(game_day);
            CompanyNewsFeedRowV1 {
                kind: CompanyNewsRowKindV1::CurrentCondition,
                day,
                event_text: condition.event_text,
                market_name: condition.market_name,
                signal_source_hash: condition.signal_source_hash,
                archive_entry_id: None,
                sort_key,
            }
        })
        .collect::<Vec<_>>();

    let mut market_names = BTreeMap::new();
    for market in markets {
        market_names.insert(market.market_id.as_str(), market.name.as_str());
    }
    let mut active_by_hash = BTreeMap::new();
    let mut active_condition_hashes = BTreeSet::new();
    for signal in signals {
        if !signal_active_on(signal, game_day) {
            continue;
        }
        if is_current_condition_signal(&signal.source_id) {
            active_condition_hashes.insert(signal.source_hash.as_str());
        } else {
            active_by_hash.insert(signal.source_hash.as_str(), signal);
        }
    }
    let mut editorial_by_signal_hash = BTreeMap::new();
    for entry in archive.unwrap_or(&[]) {
        if entry.kind == "PUBLIC_SIGNAL" && is_editorial_source_id(&entry.source_id) {
            editorial_by_signal_hash.insert(entry.source_hash.as_str(), entry.source_id.as_str());
        }
    }
    for signal in active_by_hash.values() {
        let event_text = editorial_by_signal_hash
            .get(signal.source_hash.as_str())
            .map_or_else(|| signal.source_id.clone(), |value| (*value).to_owned());
        rows.push(CompanyNewsFeedRowV1 {
            kind: CompanyNewsRowKindV1::PublicSignal,
            day: signal.source_day,
            event_text,
            market_name: market_names
                .get(signal.market_id.as_str())
                .map_or_else(|| signal.market_id.clone(), |name| (*name).to_owned()),
            signal_source_hash: Some(signal.source_hash.clone()),
            archive_entry_id: None,
            sort_key: signal.source_hash.clone(),
        });
    }

    let mut active_hashes = rows
        .iter()
        .filter_map(|row| row.signal_source_hash.clone())
        .collect::<BTreeSet<_>>();
    active_hashes.extend(active_condition_hashes.into_iter().map(str::to_owned));
    for entry in archive.unwrap_or(&[]) {
        if entry.kind == "PUBLIC_SIGNAL" && active_hashes.contains(&entry.source_hash) {
            continue;
        }
        let (kind, event_text, market_name) = match entry.kind.as_str() {
            "PUBLIC_SIGNAL" => (
                CompanyNewsRowKindV1::ArchivedSignal,
                if is_editorial_source_id(&entry.source_id) {
                    entry.source_id.clone()
                } else {
                    entry
                        .signal_kind
                        .clone()
                        .ok_or(CompanyNewsProjectionErrorV1::InvalidArchive)?
                },
                entry.market_id.clone().unwrap_or_default(),
            ),
            "LIFECYCLE_EVENT" => (
                CompanyNewsRowKindV1::LifecycleEvent,
                entry
                    .lifecycle_reason
                    .clone()
                    .ok_or(CompanyNewsProjectionErrorV1::InvalidArchive)?,
                String::new(),
            ),
            _ => return Err(CompanyNewsProjectionErrorV1::InvalidArchive),
        };
        rows.push(CompanyNewsFeedRowV1 {
            kind,
            day: entry.game_day,
            event_text,
            market_name,
            signal_source_hash: None,
            archive_entry_id: Some(entry.entry_id.clone()),
            sort_key: entry.source_hash.clone(),
        });
    }
    rows.sort_by(|left, right| {
        right
            .day
            .cmp(&left.day)
            .then_with(|| row_kind_order(left.kind).cmp(&row_kind_order(right.kind)))
            .then_with(|| left.market_name.cmp(&right.market_name))
            .then_with(|| left.event_text.cmp(&right.event_text))
            .then_with(|| left.sort_key.cmp(&right.sort_key))
    });
    Ok(rows)
}

fn active_condition_signals(
    signals: &[CompanyNewsSignalInputV1],
    game_day: i64,
    filter_by_game_day: bool,
) -> Result<BTreeMap<&str, &CompanyNewsSignalInputV1>, CompanyNewsProjectionErrorV1> {
    validate_signals(signals)?;
    let mut result = BTreeMap::new();
    for signal in signals {
        if is_current_condition_signal(&signal.source_id)
            && (!filter_by_game_day || signal_active_on(signal, game_day))
        {
            result.entry(signal.source_id.as_str()).or_insert(signal);
        }
    }
    Ok(result)
}

fn matched_condition_signal_hash(
    market: &CompanyNewsMarketInputV1,
    condition: &CompanyNewsConditionInputV1,
    signals: &BTreeMap<&str, &CompanyNewsSignalInputV1>,
) -> Option<String> {
    let direct = condition_signal_source_id(&market.market_id, &condition.instance_id, None);
    if let Some(signal) = signals.get(direct.as_str()) {
        return Some(signal.source_hash.clone());
    }
    for commodity in &market.commodities {
        let namespaced = namespaced_commodity_id(&commodity.id, &commodity.source_mod_id);
        let source_id = condition_signal_source_id(
            &market.market_id,
            &condition.instance_id,
            Some(namespaced.as_str()),
        );
        if let Some(signal) = signals.get(source_id.as_str()) {
            return Some(signal.source_hash.clone());
        }
    }
    None
}

fn condition_text(
    market: &CompanyNewsMarketInputV1,
    condition: &CompanyNewsConditionInputV1,
) -> String {
    let display_name = if condition.display_name.is_empty() {
        condition.condition_id.as_str()
    } else {
        condition.display_name.as_str()
    };
    let mut commodity_names = Vec::new();
    for related in &condition.related_commodity_ids {
        let related_lower = related.to_lowercase();
        for commodity in &market.commodities {
            let id_lower = commodity.id.to_lowercase();
            let namespaced = format!("{}:{}", commodity.source_mod_id, commodity.id).to_lowercase();
            if id_lower == related_lower || namespaced == related_lower {
                commodity_names.push(commodity.display_name.as_str());
                break;
            }
        }
    }
    if commodity_names.is_empty() {
        return display_name.to_owned();
    }
    let shown = commodity_names.len().min(2);
    let mut text = format!("{display_name} [");
    for (index, name) in commodity_names.iter().take(shown).enumerate() {
        if index > 0 {
            text.push_str(", ");
        }
        text.push_str(name);
    }
    if commodity_names.len() > shown {
        text.push_str(&format!(
            " +{}",
            commodity_names.len().saturating_sub(shown)
        ));
    }
    text.push(']');
    text
}

fn validate_signals(
    signals: &[CompanyNewsSignalInputV1],
) -> Result<(), CompanyNewsProjectionErrorV1> {
    for signal in signals {
        if !(0..=ECONOMIC_DAYS_MAX).contains(&signal.expires_after_days) {
            return Err(CompanyNewsProjectionErrorV1::InvalidSignal);
        }
        if signal.source_day < 0
            || signal.source_id.trim().is_empty()
            || signal.market_id.trim().is_empty()
            || !is_lower_hash(&signal.source_hash)
        {
            return Err(CompanyNewsProjectionErrorV1::InvalidSignal);
        }
    }
    Ok(())
}

fn validate_archive(
    entries: &[CompanyNewsArchiveInputV1],
) -> Result<(), CompanyNewsProjectionErrorV1> {
    for entry in entries {
        if entry.entry_id.trim().is_empty()
            || !is_stable_id(&entry.source_id)
            || entry.company_id.trim().is_empty()
            || entry.game_day < 0
            || !is_lower_hash(&entry.source_hash)
        {
            return Err(CompanyNewsProjectionErrorV1::InvalidArchive);
        }
        validate_company_news_archive_entry_identity(
            &entry.entry_id,
            &entry.company_id,
            &entry.kind,
            &entry.source_hash,
        )
        .map_err(|_| CompanyNewsProjectionErrorV1::InvalidArchive)?;
        match entry.kind.as_str() {
            "PUBLIC_SIGNAL" => {
                if entry.signal_kind.as_deref().unwrap_or("").trim().is_empty()
                    || entry.market_id.as_deref().unwrap_or("").trim().is_empty()
                    || entry.lifecycle_reason.is_some()
                {
                    return Err(CompanyNewsProjectionErrorV1::InvalidArchive);
                }
            }
            "LIFECYCLE_EVENT" => {
                if entry.signal_kind.is_some()
                    || entry.market_id.is_some()
                    || entry
                        .lifecycle_reason
                        .as_deref()
                        .unwrap_or("")
                        .trim()
                        .is_empty()
                {
                    return Err(CompanyNewsProjectionErrorV1::InvalidArchive);
                }
            }
            _ => return Err(CompanyNewsProjectionErrorV1::InvalidArchive),
        }
    }
    Ok(())
}

fn is_current_condition_signal(source_id: &str) -> bool {
    source_id.starts_with(CONDITION_SOURCE_PREFIX) && !source_id.ends_with(".recovery")
}

fn signal_active_on(signal: &CompanyNewsSignalInputV1, game_day: i64) -> bool {
    game_day >= signal.source_day
        && game_day
            .checked_sub(signal.source_day)
            .is_some_and(|elapsed| elapsed <= signal.expires_after_days)
}

fn row_kind_order(kind: CompanyNewsRowKindV1) -> u8 {
    match kind {
        CompanyNewsRowKindV1::CurrentCondition => 0,
        CompanyNewsRowKindV1::PublicSignal => 1,
        CompanyNewsRowKindV1::ArchivedSignal => 2,
        CompanyNewsRowKindV1::LifecycleEvent => 3,
    }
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

fn namespaced_commodity_id(id: &str, source_mod_id: &str) -> String {
    let commodity_id = normalize_stable_id(id);
    let source_mod_id = normalize_stable_id(source_mod_id);
    if commodity_id.is_empty() || source_mod_id.is_empty() || source_mod_id == "unknown" {
        return commodity_id;
    }
    let joined = format!("{source_mod_id}:{commodity_id}");
    if joined.len() <= 96 {
        return joined;
    }
    stable_source_id(
        "commodity-namespace",
        &source_mod_id,
        &commodity_id,
        Some(&commodity_id),
    )
}

fn stable_source_id(
    domain: &str,
    evidence_hash: &str,
    market_id: &str,
    commodity_id: Option<&str>,
) -> String {
    let mut digest = Sha256::new();
    for value in [
        PUBLIC_SIGNAL_SOURCE_DOMAIN,
        domain,
        evidence_hash,
        market_id,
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

fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        output.push(char::from(HEX[usize::from(byte >> 4)]));
        output.push(char::from(HEX[usize::from(byte & 0x0f)]));
    }
    output
}

fn normalize_stable_id(value: &str) -> String {
    let normalized = value.trim().to_lowercase();
    if normalized.is_empty() || normalized.len() > 96 {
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

fn is_lower_hash(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn is_stable_id(value: &str) -> bool {
    // 与 CompanyNewsArchiveEntryV1::new 的稳定 ID 契约保持一致；投影层不能重新收紧
    // 归档层已经接受的字符集，否则合法持久条目会在只读投影时被误拒。
    value.len() <= 160
        && !value.is_empty()
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b':' | b'-'))
}

fn is_editorial_source_id(value: &str) -> bool {
    let mut parts = value.split('.');
    parts.next() == Some("editorial")
        && parts.next() == Some("v1")
        && parts.next().is_some_and(|token| !token.is_empty())
        && parts.next().is_some_and(|token| !token.is_empty())
        && parts.next().is_some_and(|token| !token.is_empty())
        && parts.next().is_none()
}

const ECONOMIC_DAYS_MAX: i64 = 30;

#[cfg(test)]
mod tests {
    use super::{
        project_company_condition_news_rows, project_company_news_feed,
        project_company_news_feed_for_company, CompanyNewsArchiveInputV1,
        CompanyNewsCommodityInputV1, CompanyNewsConditionInputV1, CompanyNewsMarketInputV1,
        CompanyNewsSignalInputV1,
    };

    fn market(
        conditions: Vec<CompanyNewsConditionInputV1>,
        commodities: Vec<CompanyNewsCommodityInputV1>,
    ) -> CompanyNewsMarketInputV1 {
        CompanyNewsMarketInputV1 {
            market_id: "market-a".to_owned(),
            name: "Market A".to_owned(),
            conditions,
            commodities,
        }
    }

    fn condition(id: &str, display: &str) -> CompanyNewsConditionInputV1 {
        CompanyNewsConditionInputV1 {
            condition_id: id.to_owned(),
            instance_id: format!("instance-{id}"),
            display_name: display.to_owned(),
            related_commodity_ids: Vec::new(),
        }
    }

    #[test]
    fn projects_display_name_commodity_dedup_and_limit() {
        let conditions = vec![
            CompanyNewsConditionInputV1 {
                condition_id: "event_food_shortage".to_owned(),
                instance_id: "instance-a".to_owned(),
                display_name: "Food shortage".to_owned(),
                related_commodity_ids: vec!["food".to_owned()],
            },
            CompanyNewsConditionInputV1 {
                condition_id: "event_food_shortage".to_owned(),
                instance_id: "instance-a".to_owned(),
                display_name: "Duplicate".to_owned(),
                related_commodity_ids: Vec::new(),
            },
        ];
        let commodities = vec![CompanyNewsCommodityInputV1 {
            id: "food".to_owned(),
            display_name: "Food".to_owned(),
            source_mod_id: "vanilla".to_owned(),
        }];
        let rows = project_company_condition_news_rows(
            &[market(conditions, commodities)],
            &[],
            40,
            false,
            4,
        )
        .expect("rows");
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].event_text, "Food shortage [Food]");
        assert_eq!(rows[0].market_name, "Market A");
    }

    #[test]
    fn skips_condition_signals_expired_signals_and_keeps_recovery() {
        let conditions = vec![condition("food", "Food shortage")];
        let signals = vec![
            signal("sxb.condition.food", 40, 5, 1),
            signal("sxb.condition.food.recovery", 39, 5, 2),
            signal("event.expired", 31, 2, 3),
        ];
        let rows = project_company_news_feed(&[market(conditions, Vec::new())], &signals, 40, None)
            .expect("feed");
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].kind.as_str(), "CURRENT_CONDITION");
        assert_eq!(rows[1].event_text, "sxb.condition.food.recovery");
    }

    #[test]
    fn caps_rows_at_requested_limit() {
        let conditions = vec![
            condition("a", "A"),
            condition("b", "B"),
            condition("c", "C"),
        ];
        let rows = project_company_condition_news_rows(
            &[market(conditions, Vec::new())],
            &[],
            40,
            true,
            2,
        )
        .expect("rows");
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].event_text, "A");
        assert_eq!(rows[1].event_text, "B");
    }

    #[test]
    fn condition_source_id_matches_java_contract_vector() {
        assert_eq!(
            super::condition_signal_source_id("market-a", "instance-food", Some("vanilla:food")),
            "sxb.condition.aef5a404389a8bb22ba252c473605780830f0b5a2c06ed9080071aaf9ac03540"
        );
    }

    #[test]
    fn attaches_exact_active_condition_signal_and_expires_it() {
        let condition = CompanyNewsConditionInputV1 {
            condition_id: "event_food_shortage".to_owned(),
            instance_id: "instance-food".to_owned(),
            display_name: "Food shortage".to_owned(),
            related_commodity_ids: vec!["food".to_owned()],
        };
        let commodity = CompanyNewsCommodityInputV1 {
            id: "food".to_owned(),
            display_name: "Food".to_owned(),
            source_mod_id: "vanilla".to_owned(),
        };
        let source_id =
            super::condition_signal_source_id("market-a", "instance-food", Some("vanilla:food"));
        let signal = signal(&source_id, 40, 5, 1);
        let active = project_company_condition_news_rows(
            &[market(vec![condition.clone()], vec![commodity.clone()])],
            std::slice::from_ref(&signal),
            40,
            true,
            4,
        )
        .expect("active");
        let expired = project_company_condition_news_rows(
            &[market(vec![condition], vec![commodity])],
            &[signal],
            46,
            true,
            4,
        )
        .expect("expired");
        assert!(active[0].signal_source_hash.is_some());
        assert_eq!(expired[0].signal_source_hash, None);
    }

    #[test]
    fn cross_day_current_condition_archive_is_deduped_while_resolved_stays() {
        let current = signal("sxb.condition.food", 38, 5, 1);
        let archive = vec![
            archive(
                "current",
                "PUBLIC_SIGNAL",
                Some("MARKET_STRESS"),
                Some("market-a"),
                None,
                1,
            ),
            archive(
                "resolved",
                "PUBLIC_SIGNAL",
                Some("MARKET_STRESS"),
                Some("market-a"),
                None,
                2,
            ),
        ];
        let rows = project_company_news_feed(
            &[market(vec![condition("food", "Food shortage")], Vec::new())],
            &[current],
            40,
            Some(&archive),
        )
        .expect("feed");
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].kind.as_str(), "CURRENT_CONDITION");
        assert_eq!(rows[1].kind.as_str(), "ARCHIVED_SIGNAL");
        let expected_id = format!("company-a:PUBLIC_SIGNAL:{:064x}", 2);
        assert_eq!(
            rows[1].archive_entry_id.as_deref(),
            Some(expected_id.as_str())
        );
    }

    #[test]
    fn merges_history_dedups_active_sources_and_keeps_lifecycle() {
        let conditions = vec![condition("food", "Food shortage")];
        let signals = vec![
            signal("sxb.condition.food", 40, 5, 1),
            signal("event.active", 39, 5, 2),
            signal("event.expired", 28, 2, 3),
        ];
        let archive = vec![
            archive(
                "a",
                "PUBLIC_SIGNAL",
                Some("MARKET_STRESS"),
                Some("market-a"),
                None,
                1,
            ),
            archive(
                "b",
                "PUBLIC_SIGNAL",
                Some("MARKET_STRESS"),
                Some("market-a"),
                None,
                2,
            ),
            archive(
                "c",
                "PUBLIC_SIGNAL",
                Some("MARKET_STRESS"),
                Some("market-a"),
                None,
                3,
            ),
            archive(
                "d",
                "PUBLIC_SIGNAL",
                Some("MARKET_STRESS"),
                Some("market-a"),
                None,
                4,
            ),
            archive(
                "e",
                "LIFECYCLE_EVENT",
                None,
                None,
                Some("COMPANY_LISTED"),
                5,
            ),
        ];
        let rows = project_company_news_feed(
            &[market(conditions, Vec::new())],
            &signals,
            40,
            Some(&archive),
        )
        .expect("feed");
        assert_eq!(rows.len(), 5);
        assert!(rows
            .iter()
            .any(|row| row.kind.as_str() == "ARCHIVED_SIGNAL"));
        assert!(rows
            .iter()
            .any(|row| row.kind.as_str() == "LIFECYCLE_EVENT"));
    }

    #[test]
    fn filters_complete_archive_by_requested_company_in_rust() {
        let company_a = archive(
            "a",
            "PUBLIC_SIGNAL",
            Some("MARKET_STRESS"),
            Some("market-a"),
            None,
            1,
        );
        let mut company_b = archive(
            "b",
            "PUBLIC_SIGNAL",
            Some("MARKET_STRESS"),
            Some("market-a"),
            None,
            2,
        );
        company_b.company_id = "company-b".to_owned();
        company_b.entry_id = format!("company-b:PUBLIC_SIGNAL:{:064x}", 2);
        let archive = vec![company_a.clone(), company_b.clone()];

        let rows_a = project_company_news_feed_for_company(&[], &[], 40, "company-a", &archive)
            .expect("company a feed");
        assert_eq!(rows_a.len(), 1);
        assert_eq!(
            rows_a[0].archive_entry_id.as_deref(),
            Some(company_a.entry_id.as_str())
        );

        let rows_b = project_company_news_feed_for_company(&[], &[], 40, "company-b", &archive)
            .expect("company b feed");
        assert_eq!(rows_b.len(), 1);
        assert_eq!(
            rows_b[0].archive_entry_id.as_deref(),
            Some(company_b.entry_id.as_str())
        );
    }

    #[test]
    fn editorial_archive_key_enriches_active_and_archived_signal_rows() {
        let signal = signal("event-source", 40, 5, 7);
        let mut archived = archive(
            "a",
            "PUBLIC_SIGNAL",
            Some("CAMPAIGN_EVENT"),
            Some("market-a"),
            None,
            7,
        );
        archived.source_id = "editorial.v1.intel_invasion_takeover.stage_1.pirates".to_owned();
        let active = project_company_news_feed(
            &[],
            std::slice::from_ref(&signal),
            40,
            Some(std::slice::from_ref(&archived)),
        )
        .expect("active feed");
        assert_eq!(active.len(), 1);
        assert_eq!(active[0].kind.as_str(), "PUBLIC_SIGNAL");
        assert_eq!(
            active[0].event_text,
            "editorial.v1.intel_invasion_takeover.stage_1.pirates"
        );

        let expired =
            project_company_news_feed(&[], &[signal], 60, Some(std::slice::from_ref(&archived)))
                .expect("archived feed");
        assert_eq!(expired.len(), 1);
        assert_eq!(expired[0].kind.as_str(), "ARCHIVED_SIGNAL");
        assert_eq!(
            expired[0].event_text,
            "editorial.v1.intel_invasion_takeover.stage_1.pirates"
        );
    }

    fn signal(
        source_id: &str,
        source_day: i64,
        expires: i64,
        hash_seed: u8,
    ) -> CompanyNewsSignalInputV1 {
        CompanyNewsSignalInputV1 {
            source_id: source_id.to_owned(),
            source_hash: format!("{:064x}", hash_seed),
            market_id: "market-a".to_owned(),
            source_day,
            expires_after_days: expires,
        }
    }

    fn archive(
        _entry_id: &str,
        kind: &str,
        signal_kind: Option<&str>,
        market_id: Option<&str>,
        lifecycle_reason: Option<&str>,
        hash_seed: u8,
    ) -> CompanyNewsArchiveInputV1 {
        let source_hash = format!("{:064x}", hash_seed);
        CompanyNewsArchiveInputV1 {
            entry_id: format!("company-a:{kind}:{source_hash}"),
            source_id: format!("source-{hash_seed}"),
            company_id: "company-a".to_owned(),
            game_day: 40,
            kind: kind.to_owned(),
            source_hash,
            signal_kind: signal_kind.map(str::to_owned),
            market_id: market_id.map(str::to_owned),
            lifecycle_reason: lifecycle_reason.map(str::to_owned),
        }
    }
}
