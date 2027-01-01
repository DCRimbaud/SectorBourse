//! 公司生命周期策略、目录别名与确定性状态机。
//!
//! 本模块负责目录身份解析、观察批次幂等处理、环境重置、市场缺失/墓碑/重生/替换、所有权
//! 复核、停牌/退市/结算与暂存发布。所有状态均先用候选副本计算，再整体替换当前 owner；
//! 失败不留下半状态。
//!
//! 最近修改：2026-12-28。

use super::{
    category_for_sector, hash_text, require_identifier, require_java_int, require_java_long,
    writer, CompanyAggregationKindV1, CompanyCatalogOriginV1, CompanyError, CompanyIdentityV1,
    CompanyLifecycleBatchRecordV1, CompanyLifecycleBlockerV1, CompanyLifecycleEventV1,
    CompanyLifecycleReasonCodeV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
    CompanyObservationBatchV1, CompanyScanStatus, HistoryMaturity, InstrumentLifecycle,
    MarketExistence, MobileOperatingLedgerV1, ObservationQuality, OwnershipReview,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::RatePpm;

static NEXT_ENGINE_ID: AtomicU64 = AtomicU64::new(1);

fn required_text(value: String, field: &str, maximum: usize) -> Result<String, CompanyError> {
    let checked = value.trim().to_owned();
    if checked.is_empty()
        || checked.encode_utf16().count() > maximum
        || checked.chars().any(char::is_control)
    {
        return Err(CompanyError::new(format!(
            "{field} must contain 1 to {maximum} non-control characters"
        )));
    }
    Ok(checked)
}

fn required_name(value: String, field: &str, maximum: usize) -> Result<String, CompanyError> {
    let checked = value.trim().to_owned();
    let count = checked.chars().count();
    if count == 0 || count > maximum || checked.chars().any(char::is_control) {
        return Err(CompanyError::new(format!(
            "{field} must contain 1 to {maximum} non-control code points"
        )));
    }
    Ok(checked)
}

/// 不可变运行时公司目录条目。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogEntryV1 {
    company_id: String,
    profile_id: String,
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    chinese_name: String,
    english_name: String,
    ticker: String,
    catalog_source: String,
    runtime_state: String,
    display_name_override: Option<String>,
}

impl CompanyCatalogEntryV1 {
    /// 创建并校验一条目录记录。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        company_id: String,
        profile_id: String,
        source_mod_id: String,
        faction_id: String,
        category_id: String,
        chinese_name: String,
        english_name: String,
        ticker: String,
        catalog_source: String,
        runtime_state: String,
    ) -> Result<Self, CompanyError> {
        let company_id = required_text(company_id, "companyId", 192)?;
        let profile_id = required_text(profile_id, "profileId", 192)?;
        let source_mod_id = required_text(source_mod_id, "sourceModId", 128)?;
        let faction_id = required_text(faction_id, "factionId", 128)?;
        let category_id = required_text(category_id, "categoryId", 64)?;
        let chinese_name = required_name(chinese_name, "chineseName", 10)?;
        let english_name = required_name(english_name, "englishName", 64)?;
        let ticker = required_text(ticker, "ticker", 5)?;
        if !(2..=5).contains(&ticker.len())
            || !ticker
                .bytes()
                .all(|byte| byte.is_ascii_uppercase() || byte.is_ascii_digit())
        {
            return Err(CompanyError::new(
                "ticker must contain 2 to 5 uppercase ASCII letters or digits",
            ));
        }
        let catalog_source = required_text(catalog_source, "catalogSource", 64)?;
        let runtime_state = required_text(runtime_state, "runtimeState", 64)?;
        Ok(Self {
            company_id,
            profile_id,
            source_mod_id,
            faction_id,
            category_id,
            chinese_name,
            english_name,
            ticker,
            catalog_source,
            runtime_state,
            display_name_override: None,
        })
    }

    /// 返回稳定公司编号。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回画像身份。
    #[must_use]
    pub fn profile_id(&self) -> &str {
        &self.profile_id
    }

    /// 返回来源 Mod。
    #[must_use]
    pub fn source_mod_id(&self) -> &str {
        &self.source_mod_id
    }

    /// 返回势力身份。
    #[must_use]
    pub fn faction_id(&self) -> &str {
        &self.faction_id
    }

    /// 返回宽口径商品类别。
    #[must_use]
    pub fn category_id(&self) -> &str {
        &self.category_id
    }

    /// 返回中文名称。
    #[must_use]
    pub fn chinese_name(&self) -> &str {
        &self.chinese_name
    }

    /// 返回英文名称。
    #[must_use]
    pub fn english_name(&self) -> &str {
        &self.english_name
    }

    /// 返回预留 Ticker。
    #[must_use]
    pub fn ticker(&self) -> &str {
        &self.ticker
    }

    /// 返回目录来源类别。
    #[must_use]
    pub fn catalog_source(&self) -> &str {
        &self.catalog_source
    }

    /// 返回运行时状态。
    #[must_use]
    pub fn runtime_state(&self) -> &str {
        &self.runtime_state
    }

    /// 返回玩家覆盖显示名。
    #[must_use]
    pub fn display_name_override(&self) -> Option<&str> {
        self.display_name_override.as_deref()
    }

    /// 返回仅替换可见显示名、不改写稳定身份的副本。
    pub fn with_display_name_override(&self, value: Option<String>) -> Result<Self, CompanyError> {
        let normalized = match value {
            Some(value) if !value.trim().is_empty() => {
                Some(required_name(value, "displayNameOverride", 64)?)
            }
            _ => None,
        };
        let mut copied = self.clone();
        copied.display_name_override = normalized;
        Ok(copied)
    }
}

/// 不可变运行时公司目录索引。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogV1 {
    entries: Vec<CompanyCatalogEntryV1>,
    by_company_id: BTreeMap<String, usize>,
    by_faction_category: BTreeMap<String, usize>,
    by_faction_category_static: BTreeMap<String, usize>,
    by_faction_profile: BTreeMap<String, usize>,
}

impl CompanyCatalogV1 {
    /// 从完整条目集合创建唯一索引。
    pub fn of(entries: Vec<CompanyCatalogEntryV1>) -> Result<Self, CompanyError> {
        let mut by_company_id = BTreeMap::new();
        let mut by_faction_category = BTreeMap::new();
        let mut by_faction_category_static = BTreeMap::new();
        let mut by_faction_profile = BTreeMap::new();
        for (index, entry) in entries.iter().enumerate() {
            if by_company_id
                .insert(entry.company_id.clone(), index)
                .is_some()
            {
                return Err(CompanyError::new(format!(
                    "duplicate company catalog companyId: {}",
                    entry.company_id
                )));
            }
            let key = format!(
                "{}|{}",
                entry.faction_id.trim().to_lowercase(),
                entry.category_id.trim().to_lowercase()
            );
            // 同一宽口径类别下允许存在多个语义行业公司；旧查询仍返回首个静态/手工条目作为
            // 兼容回退，新身份解析则按稳定的 sector profile 精确匹配。
            by_faction_category.entry(key.clone()).or_insert(index);
            if !entry.profile_id().starts_with("company.sector.") {
                by_faction_category_static.entry(key).or_insert(index);
            }
            let profile_key = format!(
                "{}|{}",
                entry.faction_id.trim().to_lowercase(),
                entry.profile_id().trim().to_lowercase()
            );
            if by_faction_profile
                .insert(profile_key.clone(), index)
                .is_some()
            {
                return Err(CompanyError::new(format!(
                    "duplicate company catalog faction/profile: {profile_key}"
                )));
            }
        }
        Ok(Self {
            entries,
            by_company_id,
            by_faction_category,
            by_faction_category_static,
            by_faction_profile,
        })
    }

    /// 创建空目录。
    #[must_use]
    pub fn empty() -> Self {
        Self {
            entries: Vec::new(),
            by_company_id: BTreeMap::new(),
            by_faction_category: BTreeMap::new(),
            by_faction_category_static: BTreeMap::new(),
            by_faction_profile: BTreeMap::new(),
        }
    }

    /// 返回按输入顺序保存的条目。
    #[must_use]
    pub fn entries(&self) -> &[CompanyCatalogEntryV1] {
        &self.entries
    }

    /// 按公司编号查询。
    #[must_use]
    pub fn find_by_company_id(&self, company_id: &str) -> Option<&CompanyCatalogEntryV1> {
        self.by_company_id
            .get(company_id)
            .and_then(|index| self.entries.get(*index))
    }

    /// 按势力和宽口径类别查询。
    #[must_use]
    pub fn find_by_faction_category(
        &self,
        faction_id: &str,
        category_id: &str,
    ) -> Option<&CompanyCatalogEntryV1> {
        let key = format!(
            "{}|{}",
            faction_id.trim().to_lowercase(),
            category_id.trim().to_lowercase()
        );
        self.by_faction_category_static
            .get(&key)
            .or_else(|| self.by_faction_category.get(&key))
            .and_then(|index| self.entries.get(*index))
    }

    /// 按势力和语义行业优先返回 sector 专属目录条目，缺失时回退到该宽类别的静态条目。
    #[must_use]
    pub fn find_for_faction_sector(
        &self,
        faction_id: &str,
        category_id: &str,
        sector_id: &str,
    ) -> Option<&CompanyCatalogEntryV1> {
        let profile_id = company_catalog_sector_profile_id(faction_id, sector_id);
        let key = format!(
            "{}|{}",
            faction_id.trim().to_lowercase(),
            profile_id.trim().to_lowercase()
        );
        if let Some(entry) = self
            .by_faction_profile
            .get(&key)
            .and_then(|index| self.entries.get(*index))
            .filter(|entry| entry.category_id().eq_ignore_ascii_case(category_id.trim()))
        {
            return Some(entry);
        }
        let key = format!(
            "{}|{}",
            faction_id.trim().to_lowercase(),
            category_id.trim().to_lowercase()
        );
        self.by_faction_category_static
            .get(&key)
            .and_then(|index| self.entries.get(*index))
    }

    /// 返回目录中玩家可见的默认名称；未覆盖时按语言选择中英文名称。
    #[must_use]
    pub fn display_name(
        &self,
        faction_id: &str,
        category_id: &str,
        locale: Option<&str>,
        fallback: &str,
    ) -> String {
        self.find_by_faction_category(faction_id, category_id)
            .map_or_else(|| fallback.to_owned(), |entry| entry.display_name(locale))
    }
}

/// 生成按语义行业区分目录条目的稳定 profile 身份。
///
/// 目录仍保留五个宽口径类别，但同一势力在同一宽类别下可以存在多个具体行业公司；
/// profile 只由规范化势力标识和稳定行业标识组成，不包含每日变化的经营数据。
#[must_use]
pub fn company_catalog_sector_profile_id(faction_id: &str, sector_id: &str) -> String {
    format!(
        "company.sector.{}.{}",
        sanitize_profile_component(faction_id),
        sanitize_profile_component(sector_id)
    )
}

fn sanitize_profile_component(value: &str) -> String {
    let mut output = String::new();
    for ch in value.trim().chars() {
        if ch.is_ascii_alphanumeric() {
            output.push(ch.to_ascii_lowercase());
        } else if matches!(ch, '_' | '-' | ':' | '.') {
            output.push(ch);
        } else {
            output.push('_');
        }
    }
    if output.is_empty() {
        "unknown".to_owned()
    } else {
        output
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyCatalogEntryJsonV1 {
    company_id: String,
    profile_id: String,
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    chinese_name: String,
    english_name: String,
    ticker: String,
    catalog_source: String,
    runtime_state: String,
    #[serde(default)]
    display_name_override: Option<String>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyCatalogJsonV1 {
    entries: Vec<CompanyCatalogEntryJsonV1>,
}

impl CompanyCatalogEntryV1 {
    /// 返回当前语言的目录显示名。
    #[must_use]
    pub fn display_name(&self, locale: Option<&str>) -> String {
        if let Some(value) = self.display_name_override() {
            return value.to_owned();
        }
        if locale.is_some_and(|value| value.to_ascii_lowercase().starts_with("zh")) {
            self.chinese_name().to_owned()
        } else {
            self.english_name().to_owned()
        }
    }
}

/// 编码运行时公司目录，供跨进程事务恢复身份解析配置。
pub fn encode_company_catalog(catalog: &CompanyCatalogV1) -> Result<String, CompanyError> {
    let document = CompanyCatalogJsonV1 {
        entries: catalog
            .entries()
            .iter()
            .map(|entry| CompanyCatalogEntryJsonV1 {
                company_id: entry.company_id().to_owned(),
                profile_id: entry.profile_id().to_owned(),
                source_mod_id: entry.source_mod_id().to_owned(),
                faction_id: entry.faction_id().to_owned(),
                category_id: entry.category_id().to_owned(),
                chinese_name: entry.chinese_name().to_owned(),
                english_name: entry.english_name().to_owned(),
                ticker: entry.ticker().to_owned(),
                catalog_source: entry.catalog_source().to_owned(),
                runtime_state: entry.runtime_state().to_owned(),
                display_name_override: entry.display_name_override().map(str::to_owned),
            })
            .collect(),
    };
    serde_json::to_string(&document)
        .map_err(|failure| CompanyError::new(format!("company catalog encoding failed: {failure}")))
}

/// 解码并逐项重建运行时公司目录索引。
pub fn decode_company_catalog(source: &str) -> Result<CompanyCatalogV1, CompanyError> {
    let raw: CompanyCatalogJsonV1 = serde_json::from_str(source).map_err(|failure| {
        CompanyError::new(format!("company catalog decoding failed: {failure}"))
    })?;
    let mut entries = Vec::with_capacity(raw.entries.len());
    for item in raw.entries {
        let entry = CompanyCatalogEntryV1::new(
            item.company_id,
            item.profile_id,
            item.source_mod_id,
            item.faction_id,
            item.category_id,
            item.chinese_name,
            item.english_name,
            item.ticker,
            item.catalog_source,
            item.runtime_state,
        )?;
        entries.push(entry.with_display_name_override(item.display_name_override)?);
    }
    CompanyCatalogV1::of(entries)
}

/// 把运行时公司目录编码为版本化二进制快照。
pub fn encode_company_catalog_binary(catalog: &CompanyCatalogV1) -> Result<Vec<u8>, CompanyError> {
    let document = CompanyCatalogJsonV1 {
        entries: catalog
            .entries()
            .iter()
            .map(|entry| CompanyCatalogEntryJsonV1 {
                company_id: entry.company_id().to_owned(),
                profile_id: entry.profile_id().to_owned(),
                source_mod_id: entry.source_mod_id().to_owned(),
                faction_id: entry.faction_id().to_owned(),
                category_id: entry.category_id().to_owned(),
                chinese_name: entry.chinese_name().to_owned(),
                english_name: entry.english_name().to_owned(),
                ticker: entry.ticker().to_owned(),
                catalog_source: entry.catalog_source().to_owned(),
                runtime_state: entry.runtime_state().to_owned(),
                display_name_override: entry.display_name_override().map(str::to_owned),
            })
            .collect(),
    };
    encode_binary_snapshot(
        BinarySnapshotKind::CompanyCatalog,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        CompanyError::new(format!("company catalog binary encoding failed: {failure}"))
    })
}

/// 严格解码版本化二进制运行时公司目录并逐项重建索引。
pub fn decode_company_catalog_binary(source: &[u8]) -> Result<CompanyCatalogV1, CompanyError> {
    let raw: CompanyCatalogJsonV1 = decode_binary_snapshot(
        BinarySnapshotKind::CompanyCatalog,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        CompanyError::new(format!("company catalog binary decoding failed: {failure}"))
    })?;
    let mut entries = Vec::with_capacity(raw.entries.len());
    for item in raw.entries {
        let entry = CompanyCatalogEntryV1::new(
            item.company_id,
            item.profile_id,
            item.source_mod_id,
            item.faction_id,
            item.category_id,
            item.chinese_name,
            item.english_name,
            item.ticker,
            item.catalog_source,
            item.runtime_state,
        )?;
        entries.push(entry.with_display_name_override(item.display_name_override)?);
    }
    CompanyCatalogV1::of(entries)
}

/// 公司生命周期策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecyclePolicyV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    policy_version: String,
    company_listing_min_complete_scans: u32,
    company_listing_min_economic_flow_proxy: u64,
    company_listing_min_asset_proxy: u64,
    company_listing_min_sector_coverage: RatePpm,
    independent_market_split_enabled: bool,
    independent_market_split_min_market_count: u32,
    independent_market_split_min_coverage: RatePpm,
    independent_market_split_min_economic_flow_proxy: u64,
    independent_market_split_min_asset_proxy: u64,
    tombstone_consecutive_complete_missing_scans: u32,
    ownership_resolution_stable_scans: u32,
    rebirth_consecutive_complete_scans: u32,
    partial_history_min_valid_scans: u32,
    mature_history_min_valid_scans: u32,
    stale_after_game_days: u32,
    suspension_coverage_threshold: RatePpm,
    delist_review_coverage_threshold: RatePpm,
    delist_review_consecutive_complete_scans: u32,
    policy_hash: String,
}

impl CompanyLifecyclePolicyV1 {
    /// 创建并校验完整策略，同时派生规范策略哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        canonical_encoding_version: u32,
        policy_version: String,
        company_listing_min_complete_scans: u32,
        company_listing_min_economic_flow_proxy: u64,
        company_listing_min_asset_proxy: u64,
        company_listing_min_sector_coverage: RatePpm,
        independent_market_split_enabled: bool,
        independent_market_split_min_market_count: u32,
        independent_market_split_min_coverage: RatePpm,
        independent_market_split_min_economic_flow_proxy: u64,
        independent_market_split_min_asset_proxy: u64,
        tombstone_consecutive_complete_missing_scans: u32,
        ownership_resolution_stable_scans: u32,
        rebirth_consecutive_complete_scans: u32,
        partial_history_min_valid_scans: u32,
        mature_history_min_valid_scans: u32,
        stale_after_game_days: u32,
        suspension_coverage_threshold: RatePpm,
        delist_review_coverage_threshold: RatePpm,
        delist_review_consecutive_complete_scans: u32,
    ) -> Result<Self, CompanyError> {
        if schema_version == 0 || canonical_encoding_version == 0 {
            return Err(CompanyError::new(
                "policy schema and canonical versions must be positive",
            ));
        }
        require_java_int(schema_version, "schemaVersion")?;
        require_java_int(canonical_encoding_version, "canonicalEncodingVersion")?;
        let policy_version = require_identifier(policy_version, "policyVersion", 64)?;
        for value in [
            company_listing_min_complete_scans,
            independent_market_split_min_market_count,
            tombstone_consecutive_complete_missing_scans,
            ownership_resolution_stable_scans,
            rebirth_consecutive_complete_scans,
            partial_history_min_valid_scans,
            mature_history_min_valid_scans,
            stale_after_game_days,
            delist_review_consecutive_complete_scans,
        ] {
            if value == 0 {
                return Err(CompanyError::new(
                    "lifecycle policy windows must be positive",
                ));
            }
        }
        for value in [
            company_listing_min_complete_scans,
            independent_market_split_min_market_count,
            tombstone_consecutive_complete_missing_scans,
            ownership_resolution_stable_scans,
            rebirth_consecutive_complete_scans,
            partial_history_min_valid_scans,
            mature_history_min_valid_scans,
            stale_after_game_days,
            delist_review_consecutive_complete_scans,
        ] {
            require_java_int(value, "policyWindow")?;
        }
        for value in [
            company_listing_min_economic_flow_proxy,
            company_listing_min_asset_proxy,
            independent_market_split_min_economic_flow_proxy,
            independent_market_split_min_asset_proxy,
        ] {
            require_java_long(value, "policyProxy")?;
        }
        for (label, value) in [
            (
                "companyListingMinSectorCoverage",
                company_listing_min_sector_coverage,
            ),
            (
                "independentMarketSplitMinCoverage",
                independent_market_split_min_coverage,
            ),
            ("suspensionCoverageThreshold", suspension_coverage_threshold),
            (
                "delistReviewCoverageThreshold",
                delist_review_coverage_threshold,
            ),
        ] {
            if !(0..=1_000_000).contains(&value.ppm()) {
                return Err(CompanyError::new(format!(
                    "{label} must be in [0, 1000000]"
                )));
            }
        }
        if partial_history_min_valid_scans >= mature_history_min_valid_scans {
            return Err(CompanyError::new(
                "partial history threshold must be below mature threshold",
            ));
        }
        if delist_review_coverage_threshold.ppm() > suspension_coverage_threshold.ppm()
            || suspension_coverage_threshold.ppm() > company_listing_min_sector_coverage.ppm()
        {
            return Err(CompanyError::new(
                "coverage thresholds must satisfy delist <= suspension <= listing",
            ));
        }
        let mut policy = Self {
            schema_version,
            canonical_encoding_version,
            policy_version,
            company_listing_min_complete_scans,
            company_listing_min_economic_flow_proxy,
            company_listing_min_asset_proxy,
            company_listing_min_sector_coverage,
            independent_market_split_enabled,
            independent_market_split_min_market_count,
            independent_market_split_min_coverage,
            independent_market_split_min_economic_flow_proxy,
            independent_market_split_min_asset_proxy,
            tombstone_consecutive_complete_missing_scans,
            ownership_resolution_stable_scans,
            rebirth_consecutive_complete_scans,
            partial_history_min_valid_scans,
            mature_history_min_valid_scans,
            stale_after_game_days,
            suspension_coverage_threshold,
            delist_review_coverage_threshold,
            delist_review_consecutive_complete_scans,
            policy_hash: String::new(),
        };
        policy.policy_hash = policy.compute_policy_hash()?;
        Ok(policy)
    }

    /// 返回策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回策略版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回用于公司上市的完整扫描窗口。
    #[must_use]
    pub const fn company_listing_min_complete_scans(&self) -> u32 {
        self.company_listing_min_complete_scans
    }

    /// 返回用于公司上市的经济流代理阈值。
    #[must_use]
    pub const fn company_listing_min_economic_flow_proxy(&self) -> u64 {
        self.company_listing_min_economic_flow_proxy
    }

    /// 返回用于公司上市的资产代理阈值。
    #[must_use]
    pub const fn company_listing_min_asset_proxy(&self) -> u64 {
        self.company_listing_min_asset_proxy
    }

    /// 返回用于公司上市的行业覆盖阈值。
    #[must_use]
    pub const fn company_listing_min_sector_coverage(&self) -> RatePpm {
        self.company_listing_min_sector_coverage
    }

    /// 返回是否允许单市场拆分为独立公司。
    #[must_use]
    pub const fn independent_market_split_enabled(&self) -> bool {
        self.independent_market_split_enabled
    }

    /// 返回拆分独立公司所需最小市场数。
    #[must_use]
    pub const fn independent_market_split_min_market_count(&self) -> u32 {
        self.independent_market_split_min_market_count
    }

    /// 返回拆分独立公司的覆盖阈值。
    #[must_use]
    pub const fn independent_market_split_min_coverage(&self) -> RatePpm {
        self.independent_market_split_min_coverage
    }

    /// 返回拆分独立公司的经济流代理阈值。
    #[must_use]
    pub const fn independent_market_split_min_economic_flow_proxy(&self) -> u64 {
        self.independent_market_split_min_economic_flow_proxy
    }

    /// 返回拆分独立公司的资产代理阈值。
    #[must_use]
    pub const fn independent_market_split_min_asset_proxy(&self) -> u64 {
        self.independent_market_split_min_asset_proxy
    }

    /// 返回确认连续完整缺失墓碑的扫描窗口。
    #[must_use]
    pub const fn tombstone_consecutive_complete_missing_scans(&self) -> u32 {
        self.tombstone_consecutive_complete_missing_scans
    }

    /// 返回所有权裁决所需稳定扫描窗口。
    #[must_use]
    pub const fn ownership_resolution_stable_scans(&self) -> u32 {
        self.ownership_resolution_stable_scans
    }

    /// 返回确认重生的连续完整扫描窗口。
    #[must_use]
    pub const fn rebirth_consecutive_complete_scans(&self) -> u32 {
        self.rebirth_consecutive_complete_scans
    }

    /// 返回历史进入部分窗口所需有效扫描数。
    #[must_use]
    pub const fn partial_history_min_valid_scans(&self) -> u32 {
        self.partial_history_min_valid_scans
    }

    /// 返回历史成熟所需有效扫描数。
    #[must_use]
    pub const fn mature_history_min_valid_scans(&self) -> u32 {
        self.mature_history_min_valid_scans
    }

    /// 返回观察过期前允许的游戏日数。
    #[must_use]
    pub const fn stale_after_game_days(&self) -> u32 {
        self.stale_after_game_days
    }

    /// 返回停牌判定覆盖阈值。
    #[must_use]
    pub const fn suspension_coverage_threshold(&self) -> RatePpm {
        self.suspension_coverage_threshold
    }

    /// 返回退市审查覆盖阈值。
    #[must_use]
    pub const fn delist_review_coverage_threshold(&self) -> RatePpm {
        self.delist_review_coverage_threshold
    }

    /// 返回退市审查所需的连续完整扫描窗口。
    #[must_use]
    pub const fn delist_review_consecutive_complete_scans(&self) -> u32 {
        self.delist_review_consecutive_complete_scans
    }

    fn compute_policy_hash(&self) -> Result<String, CompanyError> {
        let mut writer = writer("COMPANY_LIFECYCLE_POLICY_V1")?;
        for value in [
            self.schema_version.to_string(),
            self.canonical_encoding_version.to_string(),
            self.policy_version.clone(),
            self.company_listing_min_complete_scans.to_string(),
            self.company_listing_min_economic_flow_proxy.to_string(),
            self.company_listing_min_asset_proxy.to_string(),
            self.company_listing_min_sector_coverage.ppm().to_string(),
            self.independent_market_split_enabled.to_string(),
            self.independent_market_split_min_market_count.to_string(),
            self.independent_market_split_min_coverage.ppm().to_string(),
            self.independent_market_split_min_economic_flow_proxy
                .to_string(),
            self.independent_market_split_min_asset_proxy.to_string(),
            self.tombstone_consecutive_complete_missing_scans
                .to_string(),
            self.ownership_resolution_stable_scans.to_string(),
            self.rebirth_consecutive_complete_scans.to_string(),
            self.partial_history_min_valid_scans.to_string(),
            self.mature_history_min_valid_scans.to_string(),
            self.stale_after_game_days.to_string(),
            self.suspension_coverage_threshold.ppm().to_string(),
            self.delist_review_coverage_threshold.ppm().to_string(),
            self.delist_review_consecutive_complete_scans.to_string(),
        ] {
            hash_text(&mut writer, &value)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 生命周期变更结果状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyLifecycleMutationStatusV1 {
    /// 新状态已经应用。
    Applied,
    /// 相同幂等请求已经提交。
    Replayed,
    /// 幂等键被不同载荷复用。
    Conflict,
    /// 请求未通过领域校验。
    Rejected,
}

impl CompanyLifecycleMutationStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
            Self::Conflict => "CONFLICT",
            Self::Rejected => "REJECTED",
        }
    }
}

/// 生命周期观察或直接命令结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecycleMutationResultV1 {
    status: CompanyLifecycleMutationStatusV1,
    reason_code: Option<CompanyLifecycleReasonCodeV1>,
    events: Vec<CompanyLifecycleEventV1>,
}

impl CompanyLifecycleMutationResultV1 {
    fn applied(events: Vec<CompanyLifecycleEventV1>) -> Self {
        Self {
            status: CompanyLifecycleMutationStatusV1::Applied,
            reason_code: None,
            events,
        }
    }

    fn replayed(events: Vec<CompanyLifecycleEventV1>) -> Self {
        Self {
            status: CompanyLifecycleMutationStatusV1::Replayed,
            reason_code: None,
            events,
        }
    }

    fn conflict() -> Self {
        Self {
            status: CompanyLifecycleMutationStatusV1::Conflict,
            reason_code: Some(CompanyLifecycleReasonCodeV1::IdempotencyConflict),
            events: Vec::new(),
        }
    }

    fn rejected(reason_code: CompanyLifecycleReasonCodeV1) -> Self {
        Self {
            status: CompanyLifecycleMutationStatusV1::Rejected,
            reason_code: Some(reason_code),
            events: Vec::new(),
        }
    }

    /// 返回变更状态。
    #[must_use]
    pub const fn status(&self) -> CompanyLifecycleMutationStatusV1 {
        self.status
    }

    /// 返回拒绝/冲突原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<CompanyLifecycleReasonCodeV1> {
        self.reason_code
    }

    /// 返回本次产生或重放的事件。
    #[must_use]
    pub fn events(&self) -> &[CompanyLifecycleEventV1] {
        &self.events
    }
}

/// 结算候选值，只能在原 owner 上发布或回滚。
#[derive(Clone, Debug)]
pub struct CompanySettlementCandidateV1 {
    owner_id: u64,
    company_id: String,
    after: CompanyLifecycleStateV1,
    event: CompanyLifecycleEventV1,
    idempotent: bool,
    published: bool,
    base_snapshot: Option<CompanyLifecycleSnapshotV1>,
}

impl CompanySettlementCandidateV1 {
    /// 判断候选当前是否处于已发布状态。
    #[must_use]
    pub const fn is_published(&self) -> bool {
        self.published
    }
}

/// 从批次键与公司身份派生事件标识。
pub fn company_lifecycle_event_id(
    batch_idempotency_key: String,
    company_id: String,
) -> Result<String, CompanyError> {
    derived_key(
        "COMPANY_EVENT_ID_V1",
        &require_identifier(batch_idempotency_key, "batchIdempotencyKey", 128)?,
        &require_identifier(company_id, "companyId", 128)?,
    )
}

/// 从批次键与公司身份派生事件幂等键。
pub fn company_lifecycle_event_key(
    batch_idempotency_key: String,
    company_id: String,
) -> Result<String, CompanyError> {
    derived_key(
        "COMPANY_EVENT_KEY_V1",
        &require_identifier(batch_idempotency_key, "batchIdempotencyKey", 128)?,
        &require_identifier(company_id, "companyId", 128)?,
    )
}

/// 派生覆盖市场指纹集哈希。
pub fn company_market_fingerprint_set_hash(
    observations: &[CompanyMarketObservationV1],
) -> Result<String, CompanyError> {
    let mut values = Vec::with_capacity(observations.len());
    for observation in observations {
        values.push(format!(
            "{}:{}:{}:{}",
            observation.market_id(),
            observation.market_instance_id(),
            observation.market_fingerprint_hash(),
            observation.market_generation()
        ));
    }
    values.sort();
    let mut payload = String::new();
    for value in values {
        payload.push_str(&value);
        payload.push('|');
    }
    derived_key("COMPANY_MARKET_FINGERPRINT_SET_V1", "", &payload)
}

/// 派生所有权证据哈希。
pub fn company_ownership_evidence_hash(
    observations: &[CompanyMarketObservationV1],
) -> Result<String, CompanyError> {
    let mut values = Vec::with_capacity(observations.len());
    for observation in observations {
        values.push(format!(
            "{}:{}:{}",
            observation.market_id(),
            ownership_name(observation.ownership()),
            observation.owner_faction_id().unwrap_or("")
        ));
    }
    values.sort();
    let mut payload = String::new();
    for value in values {
        payload.push_str(&value);
        payload.push('|');
    }
    derived_key("COMPANY_OWNERSHIP_EVIDENCE_V1", "", &payload)
}

fn derived_key(domain: &str, first: &str, second: &str) -> Result<String, CompanyError> {
    let mut writer = writer(domain)?;
    hash_text(&mut writer, first)?;
    hash_text(&mut writer, second)?;
    Ok(writer.finish_hex())
}

fn ownership_name(value: CompanyMarketOwnership) -> &'static str {
    match value {
        CompanyMarketOwnership::Npc => "NPC",
        CompanyMarketOwnership::Player => "PLAYER",
        CompanyMarketOwnership::Unknown => "UNKNOWN",
    }
}

fn display_token(value: &str) -> String {
    value
        .chars()
        .map(|character| {
            if character.is_ascii_alphanumeric() || matches!(character, '_' | '.' | '-') {
                character
            } else {
                '_'
            }
        })
        .collect()
}

fn display_key(
    kind: CompanyAggregationKindV1,
    faction_id: &str,
    sector: &str,
    market_id: &str,
) -> String {
    if kind == CompanyAggregationKindV1::IndependentMarketCompany {
        format!(
            "company.independent.{}.{}",
            display_token(market_id),
            display_token(sector)
        )
    } else {
        format!(
            "company.consortium.{}.{}",
            display_token(faction_id),
            display_token(sector)
        )
    }
}

fn catalog_continuation_enabled(snapshot: &CompanyLifecycleSnapshotV1) -> bool {
    !snapshot.states().iter().any(|state| {
        state.identity().aggregation_kind() == CompanyAggregationKindV1::FactionSectorConsortium
            && state.identity().independent_market_id().is_none()
    })
}

fn portable_identity(
    identity: &CompanyIdentityV1,
    catalog: &CompanyCatalogV1,
) -> Result<Option<CompanyIdentityV1>, CompanyError> {
    if identity.aggregation_kind() == CompanyAggregationKindV1::CatalogPortableCompany {
        let entry = match catalog.find_by_company_id(identity.company_id()) {
            Some(entry) => entry,
            None => return Ok(None),
        };
        let origin = identity.catalog_origin().ok_or_else(|| {
            CompanyError::new("catalog-backed company identity requires catalog origin")
        })?;
        let rebuilt = CompanyIdentityV1::from_catalog(
            origin.clone(),
            identity.normalized_sector().to_owned(),
            identity.generation(),
            identity.display_name_key().to_owned(),
        )?;
        if entry.source_mod_id() != origin.source_mod_id()
            || entry.faction_id() != origin.faction_id()
            || entry.category_id() != origin.category_id()
            || entry.profile_id() != origin.profile_id()
            || entry.company_id() != rebuilt.company_id()
            || !category_for_sector(identity.normalized_sector())
                .eq_ignore_ascii_case(entry.category_id())
        {
            return Err(CompanyError::new(
                "catalog-backed company identity disagrees with loaded catalog entry",
            ));
        }
        return Ok(Some(identity.clone()));
    }
    if identity.aggregation_kind() != CompanyAggregationKindV1::FactionSectorConsortium
        || identity.independent_market_id().is_some()
    {
        return Ok(None);
    }
    let category = category_for_sector(identity.normalized_sector());
    let entry = match catalog.find_for_faction_sector(
        identity.faction_id(),
        category,
        identity.normalized_sector(),
    ) {
        Some(entry) => entry,
        None => return Ok(None),
    };
    if !identity
        .faction_id()
        .eq_ignore_ascii_case(entry.faction_id())
        || !category.eq_ignore_ascii_case(entry.category_id())
    {
        return Err(CompanyError::new(
            "legacy company and catalog entry disagree",
        ));
    }
    let origin = CompanyCatalogOriginV1::new(
        entry.source_mod_id().to_owned(),
        entry.faction_id().to_owned(),
        entry.category_id().to_owned(),
        entry.profile_id().to_owned(),
    )?;
    let rebuilt = CompanyIdentityV1::from_catalog(
        origin,
        identity.normalized_sector().to_owned(),
        identity.generation(),
        identity.display_name_key().to_owned(),
    )?;
    if rebuilt.company_id() != entry.company_id() {
        return Err(CompanyError::new(
            "catalog portable company id does not recompute",
        ));
    }
    Ok(Some(rebuilt))
}

fn portable_company_id(
    identity: &CompanyIdentityV1,
    catalog: &CompanyCatalogV1,
) -> Result<Option<String>, CompanyError> {
    Ok(portable_identity(identity, catalog)?.map(|value| value.company_id().to_owned()))
}

#[derive(Clone)]
struct EventChunk {
    events: Vec<CompanyLifecycleEventV1>,
    by_key: BTreeMap<String, usize>,
}

impl EventChunk {
    fn new() -> Self {
        Self {
            events: Vec::new(),
            by_key: BTreeMap::new(),
        }
    }

    fn push(&mut self, event: CompanyLifecycleEventV1, global_index: usize) {
        self.by_key
            .insert(event.idempotency_key().to_owned(), global_index);
        self.events.push(event);
    }
}

#[derive(Clone)]
struct EventChunkNode {
    chunk: EventChunk,
    previous: Option<Arc<EventChunkNode>>,
}

#[derive(Clone)]
struct EventStore {
    completed: Option<Arc<EventChunkNode>>,
    tail: EventChunk,
    len: usize,
}

impl EventStore {
    const CHUNK_EVENTS: usize = 256;

    fn new() -> Self {
        Self {
            completed: None,
            tail: EventChunk::new(),
            len: 0,
        }
    }

    fn from_vec(events: Vec<CompanyLifecycleEventV1>) -> Self {
        let mut store = Self::new();
        for event in events {
            store.push(event);
        }
        store
    }

    fn len(&self) -> usize {
        self.len
    }

    fn iter(&self) -> impl Iterator<Item = &CompanyLifecycleEventV1> {
        let mut chunks = Vec::new();
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            chunks.push(&node.chunk);
            cursor = node.previous.as_deref();
        }
        chunks.reverse();
        if !self.tail.events.is_empty() {
            chunks.push(&self.tail);
        }
        chunks.into_iter().flat_map(|chunk| chunk.events.iter())
    }

    fn get(&self, index: usize) -> Option<&CompanyLifecycleEventV1> {
        if index >= self.len {
            return None;
        }
        let tail_start = self.len.checked_sub(self.tail.events.len())?;
        if index >= tail_start {
            return self.tail.events.get(index.checked_sub(tail_start)?);
        }
        let mut chunk_end = tail_start;
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            let chunk_start = chunk_end.checked_sub(node.chunk.events.len())?;
            if index >= chunk_start {
                return node.chunk.events.get(index.checked_sub(chunk_start)?);
            }
            chunk_end = chunk_start;
            cursor = node.previous.as_deref();
        }
        None
    }

    fn push(&mut self, event: CompanyLifecycleEventV1) {
        if self.tail.events.len() >= Self::CHUNK_EVENTS {
            let chunk = std::mem::replace(&mut self.tail, EventChunk::new());
            self.completed = Some(Arc::new(EventChunkNode {
                chunk,
                previous: self.completed.take(),
            }));
        }
        self.tail.push(event, self.len);
        self.len = self.len.saturating_add(1);
    }

    fn find_by_idempotency_key(&self, key: &str) -> Option<&CompanyLifecycleEventV1> {
        if let Some(index) = self.tail.by_key.get(key) {
            let tail_start = self.len.saturating_sub(self.tail.events.len());
            return self.tail.events.get(index.checked_sub(tail_start)?);
        }
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            if let Some(index) = node.chunk.by_key.get(key) {
                return self
                    .get(*index)
                    .or_else(|| node.chunk.events.get(*index % Self::CHUNK_EVENTS));
            }
            cursor = node.previous.as_deref();
        }
        None
    }

    fn contains(&self, candidate: &CompanyLifecycleEventV1) -> bool {
        self.iter().any(|event| event == candidate)
    }

    fn to_vec(&self) -> Vec<CompanyLifecycleEventV1> {
        self.iter().cloned().collect()
    }
}

// 批次只追加且按幂等键查询。持久 Treap 让每日候选克隆只复制根指针，插入通过路径复制完成，
// 不再随已积累批次数量整表复制 BTreeMap。
#[derive(Clone)]
struct BatchTreeNode {
    record: Arc<BatchRecord>,
    priority: u64,
    left: Option<Arc<BatchTreeNode>>,
    right: Option<Arc<BatchTreeNode>>,
}

impl BatchTreeNode {
    fn key(&self) -> &str {
        self.record.batch.idempotency_key()
    }

    fn with_children(
        &self,
        left: Option<Arc<BatchTreeNode>>,
        right: Option<Arc<BatchTreeNode>>,
    ) -> Arc<Self> {
        Arc::new(Self {
            record: Arc::clone(&self.record),
            priority: self.priority,
            left,
            right,
        })
    }
}

#[derive(Clone, Default)]
struct BatchStore {
    root: Option<Arc<BatchTreeNode>>,
    len: usize,
}

impl BatchStore {
    fn len(&self) -> usize {
        self.len
    }

    fn is_empty(&self) -> bool {
        self.len == 0
    }

    fn get(&self, key: &str) -> Option<&Arc<BatchRecord>> {
        let mut cursor = self.root.as_deref();
        while let Some(node) = cursor {
            match key.cmp(node.key()) {
                std::cmp::Ordering::Less => cursor = node.left.as_deref(),
                std::cmp::Ordering::Greater => cursor = node.right.as_deref(),
                std::cmp::Ordering::Equal => return Some(&node.record),
            }
        }
        None
    }

    fn insert(&mut self, record: Arc<BatchRecord>) -> Result<(), CompanyError> {
        let key = record.batch.idempotency_key().to_owned();
        let priority = batch_priority(&key)?;
        let existed = self.get(&key).is_some();
        let node = Arc::new(BatchTreeNode {
            record,
            priority,
            left: None,
            right: None,
        });
        self.root = Some(insert_batch_node(self.root.take(), node));
        if !existed {
            self.len = self
                .len
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("company lifecycle batch count overflow"))?;
        }
        Ok(())
    }

    fn records(&self) -> Vec<&BatchRecord> {
        let mut result = Vec::with_capacity(self.len);
        let mut stack = Vec::new();
        let mut cursor = self.root.as_deref();
        while cursor.is_some() || !stack.is_empty() {
            while let Some(node) = cursor {
                stack.push(node);
                cursor = node.left.as_deref();
            }
            if let Some(node) = stack.pop() {
                result.push(node.record.as_ref());
                cursor = node.right.as_deref();
            }
        }
        result
    }
}

fn batch_priority(key: &str) -> Result<u64, CompanyError> {
    let mut writer = super::writer("COMPANY_LIFECYCLE_BATCH_TREAP_PRIORITY_V1")?;
    super::hash_text(&mut writer, key)?;
    let encoded = writer.finish_hex();
    let prefix = encoded
        .get(..16)
        .ok_or_else(|| CompanyError::new("company batch priority hash is incomplete"))?;
    u64::from_str_radix(prefix, 16)
        .map_err(|_| CompanyError::new("company batch priority hash is invalid"))
}

fn insert_batch_node(
    root: Option<Arc<BatchTreeNode>>,
    node: Arc<BatchTreeNode>,
) -> Arc<BatchTreeNode> {
    let Some(current) = root else {
        return node;
    };
    match node.key().cmp(current.key()) {
        std::cmp::Ordering::Equal => Arc::new(BatchTreeNode {
            record: Arc::clone(&node.record),
            priority: node.priority,
            left: current.left.clone(),
            right: current.right.clone(),
        }),
        std::cmp::Ordering::Less => {
            let wins = node.priority < current.priority
                || (node.priority == current.priority && node.key() < current.key());
            if wins {
                let (left, right) = split_batch_node(Some(Arc::clone(&current)), node.key());
                return Arc::new(BatchTreeNode {
                    record: Arc::clone(&node.record),
                    priority: node.priority,
                    left,
                    right,
                });
            }
            let left = Some(insert_batch_node(current.left.clone(), node));
            current.with_children(left, current.right.clone())
        }
        std::cmp::Ordering::Greater => {
            let wins = node.priority < current.priority;
            if wins {
                let (left, right) = split_batch_node(Some(Arc::clone(&current)), node.key());
                return Arc::new(BatchTreeNode {
                    record: Arc::clone(&node.record),
                    priority: node.priority,
                    left,
                    right,
                });
            }
            let right = Some(insert_batch_node(current.right.clone(), node));
            current.with_children(current.left.clone(), right)
        }
    }
}

fn split_batch_node(
    root: Option<Arc<BatchTreeNode>>,
    key: &str,
) -> (Option<Arc<BatchTreeNode>>, Option<Arc<BatchTreeNode>>) {
    let Some(node) = root else {
        return (None, None);
    };
    if node.key() < key {
        let (left, right) = split_batch_node(node.right.clone(), key);
        (Some(node.with_children(node.left.clone(), left)), right)
    } else {
        let (left, right) = split_batch_node(node.left.clone(), key);
        (left, Some(node.with_children(right, node.right.clone())))
    }
}

#[derive(Clone)]
struct BatchRecord {
    batch: CompanyObservationBatchV1,
    policy_hash: String,
    event_indices: Vec<usize>,
    record_hash: String,
}

impl BatchRecord {
    fn new(
        batch: CompanyObservationBatchV1,
        policy_hash: String,
        event_indices: Vec<usize>,
        events: &EventStore,
    ) -> Result<Self, CompanyError> {
        let mut record = Self {
            batch,
            policy_hash,
            event_indices,
            record_hash: String::new(),
        };
        record.record_hash = record.compute_record_hash(events)?;
        Ok(record)
    }

    fn new_for_pending(
        batch: CompanyObservationBatchV1,
        policy_hash: String,
        event_indices: Vec<usize>,
        pending: &[CompanyLifecycleEventV1],
    ) -> Result<Self, CompanyError> {
        let mut writer = super::writer("COMPANY_LIFECYCLE_BATCH_RECORD_V1")?;
        super::hash_text(&mut writer, batch.batch_hash())?;
        super::hash_text(&mut writer, &policy_hash)?;
        super::hash_text(&mut writer, &pending.len().to_string())?;
        for event in pending {
            super::hash_text(&mut writer, event.event_hash())?;
        }
        Ok(Self {
            batch,
            policy_hash,
            event_indices,
            record_hash: writer.finish_hex(),
        })
    }

    fn resolved_events(
        &self,
        events: &EventStore,
    ) -> Result<Vec<CompanyLifecycleEventV1>, CompanyError> {
        self.event_indices
            .iter()
            .map(|index| {
                events
                    .get(*index)
                    .cloned()
                    .ok_or_else(|| CompanyError::new("batch event index is out of range"))
            })
            .collect()
    }

    fn as_contract(
        &self,
        events: &EventStore,
    ) -> Result<CompanyLifecycleBatchRecordV1, CompanyError> {
        let resolved = self.resolved_events(events)?;
        Ok(CompanyLifecycleBatchRecordV1::from_prevalidated_parts(
            self.batch.clone(),
            self.policy_hash.clone(),
            resolved,
            self.record_hash.clone(),
        ))
    }

    fn compute_record_hash(&self, events: &EventStore) -> Result<String, CompanyError> {
        let mut writer = super::writer("COMPANY_LIFECYCLE_BATCH_RECORD_V1")?;
        super::hash_text(&mut writer, self.batch.batch_hash())?;
        super::hash_text(&mut writer, &self.policy_hash)?;
        super::hash_text(&mut writer, &self.event_indices.len().to_string())?;
        for index in &self.event_indices {
            let event = events
                .get(*index)
                .ok_or_else(|| CompanyError::new("batch event index is out of range"))?;
            super::hash_text(&mut writer, event.event_hash())?;
        }
        Ok(writer.finish_hex())
    }

    fn record_hash(&self) -> &str {
        &self.record_hash
    }
}

struct Aggregate {
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
}

struct Transition {
    after: CompanyLifecycleStateV1,
    reason_code: CompanyLifecycleReasonCodeV1,
}

type LifecycleWatermark = (Option<u64>, Option<u64>);

fn merge_lifecycle_watermark(
    current: LifecycleWatermark,
    day: u64,
    sequence: u64,
) -> LifecycleWatermark {
    match current {
        (Some(current_day), Some(current_sequence))
            if current_day > day || (current_day == day && current_sequence >= sequence) =>
        {
            current
        }
        _ => (Some(day), Some(sequence)),
    }
}

/// 公司生命周期唯一内存状态机。
#[derive(Clone)]
pub struct CompanyLifecycleEngineV1 {
    owner_id: u64,
    catalog: CompanyCatalogV1,
    states: BTreeMap<String, Arc<CompanyLifecycleStateV1>>,
    batches: BatchStore,
    events: EventStore,
    events_log_hash: String,
    batches_log_hash: String,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    environment_generation: i64,
}

impl CompanyLifecycleEngineV1 {
    /// 创建空状态机。
    #[must_use]
    pub fn new(catalog: CompanyCatalogV1) -> Self {
        Self {
            owner_id: NEXT_ENGINE_ID.fetch_add(1, Ordering::Relaxed),
            catalog,
            states: BTreeMap::new(),
            batches: BatchStore::default(),
            events: EventStore::new(),
            events_log_hash: super::EMPTY_COMPANY_LIFECYCLE_LOG_HASH.to_owned(),
            batches_log_hash: super::EMPTY_COMPANY_LIFECYCLE_LOG_HASH.to_owned(),
            last_lifecycle_game_day: None,
            last_capture_sequence: None,
            environment_generation: -1,
        }
    }

    /// 返回当前身份解析使用的公司目录。
    #[must_use]
    pub const fn catalog(&self) -> &CompanyCatalogV1 {
        &self.catalog
    }

    /// 当前已提交生命周期是否允许挂载可移植目录并继续追加条目。
    ///
    /// 只要仍存在无 `catalog_origin` 的旧式 `FactionSectorConsortium` 状态，
    /// 恢复时就必须保留空目录语义，不能让新目录改写旧身份解析；调用方在追加目录前
    /// 必须先检查本条件并显式拒绝，而不是恢复后再静默得到空目录。
    #[must_use]
    pub(crate) fn supports_catalog_continuation(&self) -> bool {
        !self.states.values().any(|state| {
            state.identity().aggregation_kind() == CompanyAggregationKindV1::FactionSectorConsortium
                && state.identity().independent_market_id().is_none()
        })
    }

    /// 从完整规范快照恢复状态机。
    pub fn restore(
        snapshot: CompanyLifecycleSnapshotV1,
        catalog: CompanyCatalogV1,
    ) -> Result<Self, CompanyError> {
        Self::restore_with_owner(
            snapshot,
            catalog,
            NEXT_ENGINE_ID.fetch_add(1, Ordering::Relaxed),
        )
    }

    fn restore_with_owner(
        snapshot: CompanyLifecycleSnapshotV1,
        catalog: CompanyCatalogV1,
        owner_id: u64,
    ) -> Result<Self, CompanyError> {
        let effective_catalog = if catalog_continuation_enabled(&snapshot) {
            catalog
        } else {
            CompanyCatalogV1::empty()
        };
        let mut restored_watermark: LifecycleWatermark = (None, None);
        for record in snapshot.batches() {
            restored_watermark = merge_lifecycle_watermark(
                restored_watermark,
                record.batch().game_day(),
                record.batch().capture_sequence(),
            );
        }
        let mut shared_states = BTreeMap::new();
        for event in snapshot.events() {
            event.collect_shared_states(&mut shared_states);
        }
        for state in snapshot.states() {
            shared_states
                .entry(state.state_hash.clone())
                .or_insert_with(|| Arc::new(state.clone()));
        }
        let mut events = snapshot.events().to_vec();
        for event in &mut events {
            event.rebind_shared_states(&shared_states)?;
        }
        let mut engine = Self {
            owner_id,
            catalog: effective_catalog,
            states: BTreeMap::new(),
            batches: BatchStore::default(),
            events: EventStore::from_vec(events),
            events_log_hash: super::fold_company_lifecycle_log(
                super::COMPANY_LIFECYCLE_EVENT_LOG_DOMAIN,
                snapshot
                    .events()
                    .iter()
                    .map(CompanyLifecycleEventV1::event_hash),
            )?,
            batches_log_hash: super::fold_company_lifecycle_batch_log(
                snapshot
                    .batches()
                    .iter()
                    .map(CompanyLifecycleBatchRecordV1::record_hash),
            )?,
            last_lifecycle_game_day: restored_watermark.0,
            last_capture_sequence: restored_watermark.1,
            environment_generation: snapshot.environment_generation(),
        };
        for state in snapshot.states() {
            let state_arc = Arc::clone(
                shared_states
                    .get(&state.state_hash)
                    .ok_or_else(|| CompanyError::new("restored company state disappeared"))?,
            );
            engine
                .states
                .insert(state.identity().company_id().to_owned(), state_arc);
        }
        let event_indices_by_id = engine
            .events
            .iter()
            .enumerate()
            .map(|(index, event)| (event.event_id().to_owned(), index))
            .collect::<BTreeMap<_, _>>();
        for record in snapshot.batches() {
            let event_indices = record
                .events()
                .iter()
                .map(|event| {
                    event_indices_by_id
                        .get(event.event_id())
                        .copied()
                        .ok_or_else(|| {
                            CompanyError::new(
                                "restored batch references an unknown lifecycle event",
                            )
                        })
                })
                .collect::<Result<Vec<_>, _>>()?;
            let batch_record = BatchRecord::new(
                record.batch().clone(),
                record.policy_hash().to_owned(),
                event_indices,
                &engine.events,
            )?;
            if batch_record.record_hash() != record.record_hash() {
                return Err(CompanyError::new(
                    "restored batch record hash does not re-derive",
                ));
            }
            engine.batches.insert(Arc::new(batch_record))?;
        }
        if engine.capture_snapshot()? != snapshot {
            return Err(CompanyError::new(
                "restored company lifecycle snapshot does not match",
            ));
        }
        Ok(engine)
    }

    /// 捕获当前不可变快照。
    pub fn capture_snapshot(&self) -> Result<CompanyLifecycleSnapshotV1, CompanyError> {
        let batches = self
            .batches
            .records()
            .into_iter()
            .map(|record| record.as_contract(&self.events))
            .collect::<Result<Vec<_>, _>>()?;
        let state_hash = self.lifecycle_state_hash()?;
        Ok(CompanyLifecycleSnapshotV1::from_prevalidated_parts(
            self.states
                .values()
                .map(|state| state.as_ref().clone())
                .collect(),
            self.events.to_vec(),
            batches,
            self.environment_generation,
            state_hash,
        ))
    }

    pub(crate) fn lifecycle_state_hash(&self) -> Result<String, CompanyError> {
        Ok(self.lifecycle_state_hash_and_watermark()?.0)
    }

    pub(crate) fn lifecycle_state_hash_and_watermark(
        &self,
    ) -> Result<(String, LifecycleWatermark), CompanyError> {
        let mut writer = super::writer("COMPANY_LIFECYCLE_SNAPSHOT_V2")?;
        super::hash_text(&mut writer, &self.environment_generation.to_string())?;
        super::hash_text(&mut writer, &self.states.len().to_string())?;
        for state in self.states.values() {
            super::hash_text(&mut writer, state.state_hash())?;
        }
        super::hash_text(&mut writer, &self.events.len().to_string())?;
        super::hash_text(&mut writer, &self.events_log_hash)?;
        super::hash_text(&mut writer, &self.batches.len().to_string())?;
        super::hash_text(&mut writer, &self.batches_log_hash)?;
        let watermark = (self.last_lifecycle_game_day, self.last_capture_sequence);
        Ok((writer.finish_hex(), watermark))
    }

    pub(crate) fn lifecycle_watermark(&self) -> LifecycleWatermark {
        (self.last_lifecycle_game_day, self.last_capture_sequence)
    }

    pub(crate) fn batch_record(
        &self,
        idempotency_key: &str,
    ) -> Result<Option<CompanyLifecycleBatchRecordV1>, CompanyError> {
        self.batches
            .get(idempotency_key)
            .map(|record| record.as_contract(&self.events))
            .transpose()
    }

    /// 按公司编号查询。
    #[must_use]
    pub fn find(&self, company_id: &str) -> Option<&CompanyLifecycleStateV1> {
        self.states.get(company_id).map(Arc::as_ref)
    }

    /// 返回全部状态。
    #[must_use]
    pub fn all(&self) -> Vec<CompanyLifecycleStateV1> {
        self.states
            .values()
            .map(|state| state.as_ref().clone())
            .collect()
    }

    /// 返回当前公司状态的只读迭代器，不复制完整历史。
    pub fn state_values(&self) -> impl Iterator<Item = &CompanyLifecycleStateV1> {
        self.states.values().map(Arc::as_ref)
    }

    /// 返回全部生命周期事件的只读迭代器，不复制历史载荷。
    pub fn event_values(&self) -> impl Iterator<Item = &CompanyLifecycleEventV1> {
        self.events.iter()
    }

    /// 判断当前是否没有任何公司状态、事件或观察批次。
    #[must_use]
    pub fn has_no_history(&self) -> bool {
        self.states.is_empty() && self.events.len() == 0 && self.batches.is_empty()
    }

    /// 返回某势力状态。
    #[must_use]
    pub fn by_faction(&self, faction_id: &str) -> Vec<CompanyLifecycleStateV1> {
        self.states
            .values()
            .filter(|state| state.identity().faction_id() == faction_id)
            .map(|state| state.as_ref().clone())
            .collect()
    }

    /// 返回某星区状态。
    #[must_use]
    pub fn by_sector(&self, normalized_sector: &str) -> Vec<CompanyLifecycleStateV1> {
        self.states
            .values()
            .filter(|state| state.identity().normalized_sector() == normalized_sector)
            .map(|state| state.as_ref().clone())
            .collect()
    }

    /// 返回覆盖某市场的状态。
    #[must_use]
    pub fn by_market(&self, market_id: &str) -> Vec<CompanyLifecycleStateV1> {
        self.states
            .values()
            .filter(|state| {
                state
                    .covered_market_ids()
                    .iter()
                    .any(|value| value == market_id)
            })
            .map(|state| state.as_ref().clone())
            .collect()
    }

    /// 返回某公司有序事件。
    #[must_use]
    pub fn events(&self, company_id: &str) -> Vec<CompanyLifecycleEventV1> {
        self.events
            .iter()
            .filter(|event| event.company_id() == company_id)
            .cloned()
            .collect()
    }

    /// 应用一个观察批次。
    pub fn observe(
        &mut self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
    ) -> CompanyLifecycleMutationResultV1 {
        self.observe_with_mobile(batch, policy, &MobileOperatingLedgerV1::empty())
    }

    /// 应用一个观察批次，并把已平滑的移动经营贡献并入已上市公司总额。
    ///
    /// 固定市场观察仍是覆盖率、缺失证据、上市资格、所有权和公司代次的唯一依据；移动经营
    /// 只影响 `economic_flow_proxy` 与 `asset_proxy` 的对外总额，且仅在观察前后都处于上市
    /// 状态时生效，不能帮助新公司满足上市门槛。
    pub fn observe_with_mobile(
        &mut self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        mobile_ledger: &MobileOperatingLedgerV1,
    ) -> CompanyLifecycleMutationResultV1 {
        match self.observe_inner(batch, policy, mobile_ledger) {
            Ok(result) => result,
            Err(_) => CompanyLifecycleMutationResultV1::rejected(
                CompanyLifecycleReasonCodeV1::InvalidObservation,
            ),
        }
    }

    fn observe_inner(
        &mut self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        mobile_ledger: &MobileOperatingLedgerV1,
    ) -> Result<CompanyLifecycleMutationResultV1, CompanyError> {
        if let Some(previous) = self.batches.get(batch.idempotency_key()) {
            if previous.batch == *batch && previous.policy_hash == policy.policy_hash() {
                return Ok(CompanyLifecycleMutationResultV1::replayed(
                    previous.resolved_events(&self.events)?,
                ));
            }
            return Ok(CompanyLifecycleMutationResultV1::conflict());
        }
        if batch.scan_status() != CompanyScanStatus::Complete || !batch.adapter_enabled() {
            let record = Arc::new(BatchRecord::new(
                batch.clone(),
                policy.policy_hash().to_owned(),
                Vec::new(),
                &self.events,
            )?);
            self.batches_log_hash = super::xor_company_lifecycle_batch_log(
                &self.batches_log_hash,
                record.record_hash(),
            )?;
            let watermark = merge_lifecycle_watermark(
                (self.last_lifecycle_game_day, self.last_capture_sequence),
                batch.game_day(),
                batch.capture_sequence(),
            );
            self.last_lifecycle_game_day = watermark.0;
            self.last_capture_sequence = watermark.1;
            self.batches.insert(record)?;
            return Ok(CompanyLifecycleMutationResultV1::applied(Vec::new()));
        }

        let mut candidate_states: BTreeMap<String, Arc<CompanyLifecycleStateV1>> =
            self.states.clone();
        let company_by_market = index_company_by_market(&candidate_states);
        let mut observations_by_company: BTreeMap<String, Vec<CompanyMarketObservationV1>> =
            BTreeMap::new();
        let mut new_observations = Vec::new();
        for observation in batch.observations() {
            if let Some(company_id) = company_by_market.get(&market_instance_key(observation)) {
                observations_by_company
                    .entry(company_id.clone())
                    .or_default()
                    .push(observation.clone());
            } else if matches!(
                observation.ownership(),
                CompanyMarketOwnership::Npc | CompanyMarketOwnership::Player
            ) && observation.visibility() == CompanyMarketVisibility::Visible
            {
                new_observations.push(observation.clone());
            }
        }

        let mut new_groups = Vec::new();
        for group in self
            .group_new_observations(&new_observations)?
            .into_values()
        {
            let first = &group[0];
            let aggregate = aggregate(&group)?;
            let independent = should_split_independent(&group, &aggregate, policy);
            let kind = if independent {
                CompanyAggregationKindV1::IndependentMarketCompany
            } else {
                CompanyAggregationKindV1::FactionSectorConsortium
            };
            let independent_market_id = if independent {
                Some(first.market_id().to_owned())
            } else {
                None
            };
            if let Some(existing) = self.find_identity_match(
                &candidate_states,
                kind,
                first,
                independent_market_id.as_deref(),
            )? {
                let existing_id = existing.identity().company_id().to_owned();
                for observation in &group {
                    observations_by_company
                        .entry(existing_id.clone())
                        .or_default()
                        .push(observation.clone());
                }
            } else {
                new_groups.push(group);
            }
        }

        let environment_changed = self.environment_generation >= 0
            && self.environment_generation
                != i64::try_from(batch.environment_generation())
                    .map_err(|_| CompanyError::new("environment generation exceeds i64"))?;
        let mut pending = Vec::new();
        for before in self.states.values() {
            let company_id = before.identity().company_id();
            let observed = observations_by_company.get(company_id);
            let transition = if observed.is_some_and(|values| !values.is_empty()) {
                self.update_present(
                    before.as_ref(),
                    observed.map_or(&[][..], Vec::as_slice),
                    batch,
                    policy,
                    environment_changed,
                    mobile_ledger,
                )?
            } else if environment_changed {
                Some(self.reset_environment(before.as_ref(), policy)?)
            } else if batch.baseline_ready() {
                self.update_missing(before.as_ref(), batch, policy)?
            } else {
                None
            };
            if let Some(transition) = transition {
                if transition.after != **before {
                    let after = Arc::new(transition.after);
                    let event = lifecycle_event(
                        batch,
                        policy,
                        Some(Arc::clone(before)),
                        Arc::clone(&after),
                        transition.reason_code,
                    )?;
                    candidate_states.insert(company_id.to_owned(), after);
                    pending.push(event);
                }
            }
        }

        for group in new_groups {
            let first = &group[0];
            let aggregate = aggregate(&group)?;
            let independent = should_split_independent(&group, &aggregate, policy);
            let kind = if independent {
                CompanyAggregationKindV1::IndependentMarketCompany
            } else {
                CompanyAggregationKindV1::FactionSectorConsortium
            };
            let independent_market_id = if independent {
                Some(first.market_id().to_owned())
            } else {
                None
            };
            let identity = self.create_identity(kind, first, independent_market_id.as_deref())?;
            let created = self.new_state(
                identity,
                &group,
                batch,
                policy,
                &aggregate,
                environment_changed,
            )?;
            let reason_code = if created.listed() {
                CompanyLifecycleReasonCodeV1::CompanyListed
            } else {
                CompanyLifecycleReasonCodeV1::CompanyRegistered
            };
            let created = Arc::new(created);
            let event = lifecycle_event(batch, policy, None, Arc::clone(&created), reason_code)?;
            candidate_states.insert(created.identity().company_id().to_owned(), created);
            pending.push(event);
        }

        let mut pending_by_key: BTreeMap<&str, &CompanyLifecycleEventV1> = BTreeMap::new();
        for event in &pending {
            // 新批次的事件键由 (batchIdempotencyKey, companyId) 派生；批次键刚通过幂等检查，
            // 因此只需检查本批内部冲突，不能为每个公司线性扫描全部历史事件。
            if let Some(existing) = pending_by_key.get(event.idempotency_key()) {
                if *existing != event {
                    return Ok(CompanyLifecycleMutationResultV1::conflict());
                }
            } else {
                pending_by_key.insert(event.idempotency_key(), event);
            }
        }
        let environment_generation = i64::try_from(batch.environment_generation())
            .map_err(|_| CompanyError::new("environment generation exceeds i64"))?;

        let mut event_indices = Vec::with_capacity(pending.len());
        let mut next_index = self.events.len();
        for _ in &pending {
            event_indices.push(next_index);
            next_index = next_index
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("lifecycle event index overflow"))?;
        }
        let batch_record = BatchRecord::new_for_pending(
            batch.clone(),
            policy.policy_hash().to_owned(),
            event_indices,
            &pending,
        )?;
        self.batches_log_hash = super::xor_company_lifecycle_batch_log(
            &self.batches_log_hash,
            batch_record.record_hash(),
        )?;
        for event in &pending {
            self.events_log_hash = super::extend_company_lifecycle_log(
                super::COMPANY_LIFECYCLE_EVENT_LOG_DOMAIN,
                &self.events_log_hash,
                event.event_hash(),
            )?;
            self.events.push(event.clone());
        }
        let watermark = merge_lifecycle_watermark(
            (self.last_lifecycle_game_day, self.last_capture_sequence),
            batch.game_day(),
            batch.capture_sequence(),
        );
        self.last_lifecycle_game_day = watermark.0;
        self.last_capture_sequence = watermark.1;
        self.states = candidate_states;
        self.batches.insert(Arc::new(batch_record))?;
        self.environment_generation = environment_generation;
        Ok(CompanyLifecycleMutationResultV1::applied(pending))
    }

    /// 标记工具已结算；不产生现金或债务副作用。
    pub fn mark_settled(
        &mut self,
        company_id: &str,
        game_day: u64,
        source_observation_hash: &str,
        idempotency_key: &str,
        policy: &CompanyLifecyclePolicyV1,
    ) -> CompanyLifecycleMutationResultV1 {
        match self.mark_settled_inner(
            company_id,
            game_day,
            source_observation_hash,
            idempotency_key,
            policy,
        ) {
            Ok(result) => result,
            Err(_) => CompanyLifecycleMutationResultV1::rejected(
                CompanyLifecycleReasonCodeV1::InvalidObservation,
            ),
        }
    }

    fn mark_settled_inner(
        &mut self,
        company_id: &str,
        game_day: u64,
        source_observation_hash: &str,
        idempotency_key: &str,
        policy: &CompanyLifecyclePolicyV1,
    ) -> Result<CompanyLifecycleMutationResultV1, CompanyError> {
        let before = self.require_state(company_id)?.clone();
        if let Some(existing) = self.events.find_by_idempotency_key(idempotency_key) {
            return Ok(
                if direct_request_matches(
                    existing,
                    company_id,
                    game_day,
                    source_observation_hash,
                    policy,
                    CompanyLifecycleReasonCodeV1::InstrumentSettled,
                ) {
                    CompanyLifecycleMutationResultV1::replayed(vec![existing.clone()])
                } else {
                    CompanyLifecycleMutationResultV1::conflict()
                },
            );
        }
        if before.instrument_lifecycle() == InstrumentLifecycle::Settled {
            return Ok(CompanyLifecycleMutationResultV1::rejected(
                CompanyLifecycleReasonCodeV1::InvalidObservation,
            ));
        }
        let after = settled_state(&before, policy.policy_hash())?;
        let event = direct_lifecycle_event(
            &before,
            after.clone(),
            game_day,
            source_observation_hash.to_owned(),
            idempotency_key.to_owned(),
            policy.policy_hash().to_owned(),
            CompanyLifecycleReasonCodeV1::InstrumentSettled,
        )?;
        self.commit_direct(after, event.clone())?;
        Ok(CompanyLifecycleMutationResultV1::applied(vec![event]))
    }

    /// 为终止结算准备不可变候选；尚不发布状态。
    pub fn prepare_settled(
        &self,
        company_id: &str,
        expected_state_hash: &str,
        settlement_id: &str,
        settlement_evidence_hash: &str,
        game_day: u64,
    ) -> Result<CompanySettlementCandidateV1, CompanyError> {
        let before = self.require_state(company_id)?.clone();
        if let Some(existing) = self.events.find_by_idempotency_key(settlement_id) {
            if existing.company_id() != company_id
                || existing.game_day() != game_day
                || existing.source_observation_hash() != settlement_evidence_hash
                || existing.policy_hash() != before.policy_hash()
                || existing.reason_code() != CompanyLifecycleReasonCodeV1::InstrumentSettled
            {
                return Err(CompanyError::new("company settlement idempotency conflict"));
            }
            return Ok(CompanySettlementCandidateV1 {
                owner_id: self.owner_id,
                company_id: company_id.to_owned(),
                after: before.clone(),
                event: existing.clone(),
                idempotent: true,
                published: false,
                base_snapshot: None,
            });
        }
        if before.state_hash() != expected_state_hash {
            return Err(CompanyError::new("company settlement state hash mismatch"));
        }
        if before.instrument_lifecycle() != InstrumentLifecycle::DelistPending || before.listed() {
            return Err(CompanyError::new(
                "company is not pending final delisting settlement",
            ));
        }
        let after = settled_state(&before, before.policy_hash())?;
        let event = direct_lifecycle_event(
            &before,
            after.clone(),
            game_day,
            settlement_evidence_hash.to_owned(),
            settlement_id.to_owned(),
            before.policy_hash().to_owned(),
            CompanyLifecycleReasonCodeV1::InstrumentSettled,
        )?;
        Ok(CompanySettlementCandidateV1 {
            owner_id: self.owner_id,
            company_id: company_id.to_owned(),
            after,
            event,
            idempotent: false,
            published: false,
            base_snapshot: Some(self.capture_snapshot()?),
        })
    }

    /// 发布此前准备的结算候选；候选过期时拒绝。
    pub fn publish_prepared(
        &mut self,
        candidate: &mut CompanySettlementCandidateV1,
    ) -> Result<(), CompanyError> {
        if candidate.owner_id != self.owner_id {
            return Err(CompanyError::new(
                "company settlement candidate belongs to another owner",
            ));
        }
        if candidate.idempotent {
            return Ok(());
        }
        if candidate.published {
            return Err(CompanyError::new(
                "company settlement candidate was already published",
            ));
        }
        let base = candidate.base_snapshot.as_ref().ok_or_else(|| {
            CompanyError::new("company settlement candidate has no base snapshot")
        })?;
        if self.capture_snapshot()? != *base {
            return Err(CompanyError::new(
                "company settlement candidate became stale",
            ));
        }
        let mut states = self.states.clone();
        states.insert(
            candidate.company_id.clone(),
            Arc::new(candidate.after.clone()),
        );
        self.states = states;
        self.events_log_hash = super::extend_company_lifecycle_log(
            super::COMPANY_LIFECYCLE_EVENT_LOG_DOMAIN,
            &self.events_log_hash,
            candidate.event.event_hash(),
        )?;
        self.events.push(candidate.event.clone());
        candidate.published = true;
        Ok(())
    }

    /// 回滚已经发布的结算候选；观察到后续状态时拒绝。
    pub fn rollback_prepared(
        &mut self,
        candidate: &mut CompanySettlementCandidateV1,
    ) -> Result<(), CompanyError> {
        if candidate.owner_id != self.owner_id {
            return Err(CompanyError::new(
                "company settlement candidate belongs to another owner",
            ));
        }
        if !candidate.published {
            return Ok(());
        }
        if self
            .states
            .get(&candidate.company_id)
            .is_none_or(|state| state.as_ref() != &candidate.after)
            || !self.events.contains(&candidate.event)
        {
            return Err(CompanyError::new(
                "company settlement rollback observed later state",
            ));
        }
        let base = candidate.base_snapshot.clone().ok_or_else(|| {
            CompanyError::new("company settlement candidate has no base snapshot")
        })?;
        let restored = Self::restore_with_owner(base, self.catalog.clone(), self.owner_id)?;
        *self = restored;
        candidate.published = false;
        Ok(())
    }

    /// 在稳定窗口后显式解决所有权审查。
    pub fn resolve_ownership(
        &mut self,
        company_id: &str,
        game_day: u64,
        source_observation_hash: &str,
        idempotency_key: &str,
        policy: &CompanyLifecyclePolicyV1,
    ) -> CompanyLifecycleMutationResultV1 {
        match self.resolve_ownership_inner(
            company_id,
            game_day,
            source_observation_hash,
            idempotency_key,
            policy,
        ) {
            Ok(result) => result,
            Err(_) => CompanyLifecycleMutationResultV1::rejected(
                CompanyLifecycleReasonCodeV1::InvalidObservation,
            ),
        }
    }

    fn resolve_ownership_inner(
        &mut self,
        company_id: &str,
        game_day: u64,
        source_observation_hash: &str,
        idempotency_key: &str,
        policy: &CompanyLifecyclePolicyV1,
    ) -> Result<CompanyLifecycleMutationResultV1, CompanyError> {
        let before = self.require_state(company_id)?.clone();
        let candidate = ownership_resolved_state(&before, policy)?;
        if let Some(existing) = self.events.find_by_idempotency_key(idempotency_key) {
            return Ok(
                if direct_request_matches(
                    existing,
                    company_id,
                    game_day,
                    source_observation_hash,
                    policy,
                    CompanyLifecycleReasonCodeV1::OwnershipReviewResolved,
                ) {
                    CompanyLifecycleMutationResultV1::replayed(vec![existing.clone()])
                } else {
                    CompanyLifecycleMutationResultV1::conflict()
                },
            );
        }
        if before.ownership_review() != OwnershipReview::Review
            || before.consecutive_ownership_stable_scans()
                < policy.ownership_resolution_stable_scans
        {
            return Ok(CompanyLifecycleMutationResultV1::rejected(
                CompanyLifecycleReasonCodeV1::InvalidObservation,
            ));
        }
        let event = direct_lifecycle_event(
            &before,
            candidate.clone(),
            game_day,
            source_observation_hash.to_owned(),
            idempotency_key.to_owned(),
            policy.policy_hash().to_owned(),
            CompanyLifecycleReasonCodeV1::OwnershipReviewResolved,
        )?;
        self.commit_direct(candidate, event.clone())?;
        Ok(CompanyLifecycleMutationResultV1::applied(vec![event]))
    }

    fn require_state(&self, company_id: &str) -> Result<&CompanyLifecycleStateV1, CompanyError> {
        self.states
            .get(company_id)
            .map(Arc::as_ref)
            .ok_or_else(|| CompanyError::new("unknown company identity"))
    }

    fn commit_direct(
        &mut self,
        after: CompanyLifecycleStateV1,
        event: CompanyLifecycleEventV1,
    ) -> Result<(), CompanyError> {
        let mut states = self.states.clone();
        states.insert(after.identity().company_id().to_owned(), Arc::new(after));
        self.states = states;
        self.events_log_hash = super::extend_company_lifecycle_log(
            super::COMPANY_LIFECYCLE_EVENT_LOG_DOMAIN,
            &self.events_log_hash,
            event.event_hash(),
        )?;
        self.events.push(event);
        Ok(())
    }

    fn group_new_observations(
        &self,
        observations: &[CompanyMarketObservationV1],
    ) -> Result<BTreeMap<String, Vec<CompanyMarketObservationV1>>, CompanyError> {
        let mut grouped: BTreeMap<String, Vec<CompanyMarketObservationV1>> = BTreeMap::new();
        for observation in observations {
            let faction = observation.owner_faction_id().unwrap_or("unknown");
            let mut key = format!("{faction}|{}", observation.normalized_sector());
            if let Some(portable_id) = self.portable_id(faction, observation.normalized_sector())? {
                key = format!("catalog|{portable_id}");
            }
            grouped.entry(key).or_default().push(observation.clone());
        }
        Ok(grouped)
    }

    fn portable_id(
        &self,
        faction_id: &str,
        normalized_sector: &str,
    ) -> Result<Option<String>, CompanyError> {
        if self.catalog.entries().is_empty() {
            return Ok(None);
        }
        let legacy = CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            faction_id.to_owned(),
            normalized_sector.to_owned(),
            None,
            0,
            display_key(
                CompanyAggregationKindV1::FactionSectorConsortium,
                faction_id,
                normalized_sector,
                "catalog",
            ),
        )?;
        portable_company_id(&legacy, &self.catalog)
    }

    fn find_identity_match<'a>(
        &self,
        states: &'a BTreeMap<String, Arc<CompanyLifecycleStateV1>>,
        kind: CompanyAggregationKindV1,
        observation: &CompanyMarketObservationV1,
        independent_market_id: Option<&str>,
    ) -> Result<Option<&'a CompanyLifecycleStateV1>, CompanyError> {
        let observed_portable_id = if kind == CompanyAggregationKindV1::FactionSectorConsortium {
            self.portable_id(
                observation.owner_faction_id().unwrap_or("unknown"),
                observation.normalized_sector(),
            )?
        } else {
            None
        };
        for state in states.values() {
            let identity = state.identity();
            if let Some(observed_portable_id) = observed_portable_id.as_deref() {
                if identity.independent_market_id().is_none()
                    && portable_company_id(identity, &self.catalog)?.as_deref()
                        == Some(observed_portable_id)
                {
                    return Ok(Some(state));
                }
            }
            let compatible_kind = if kind == CompanyAggregationKindV1::IndependentMarketCompany {
                identity.aggregation_kind() == CompanyAggregationKindV1::IndependentMarketCompany
            } else {
                is_consortium(identity)
            };
            if compatible_kind
                && identity
                    .faction_id()
                    .eq_ignore_ascii_case(observation.owner_faction_id().unwrap_or(""))
                && identity
                    .normalized_sector()
                    .eq_ignore_ascii_case(observation.normalized_sector())
                && identity.independent_market_id() == independent_market_id
            {
                return Ok(Some(state));
            }
        }
        Ok(None)
    }

    fn create_identity(
        &self,
        kind: CompanyAggregationKindV1,
        observation: &CompanyMarketObservationV1,
        independent_market_id: Option<&str>,
    ) -> Result<CompanyIdentityV1, CompanyError> {
        let faction_id = observation
            .owner_faction_id()
            .ok_or_else(|| CompanyError::new("NPC observation requires owner faction"))?;
        let legacy = CompanyIdentityV1::new(
            kind,
            faction_id.to_owned(),
            observation.normalized_sector().to_owned(),
            independent_market_id.map(str::to_owned),
            0,
            display_key(
                kind,
                faction_id,
                observation.normalized_sector(),
                observation.market_id(),
            ),
        )?;
        if kind == CompanyAggregationKindV1::IndependentMarketCompany {
            return Ok(legacy);
        }
        Ok(portable_identity(&legacy, &self.catalog)?.unwrap_or(legacy))
    }

    fn reset_environment(
        &self,
        before: &CompanyLifecycleStateV1,
        policy: &CompanyLifecyclePolicyV1,
    ) -> Result<Transition, CompanyError> {
        let after = CompanyLifecycleStateV1::new(
            before.identity().clone(),
            before.market_existence(),
            before.observation_quality(),
            HistoryMaturity::ColdStart,
            before.ownership_review(),
            before.instrument_lifecycle(),
            false,
            before
                .lifecycle_version()
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
            0,
            0,
            0,
            0,
            0,
            0,
            before.last_valid_observation_game_day(),
            before.last_source_observation_hash().map(str::to_owned),
            before.market_fingerprint_set_hash().to_owned(),
            before.ownership_evidence_hash().to_owned(),
            before.coverage(),
            before.economic_flow_proxy(),
            before.asset_proxy(),
            before.covered_market_ids().to_vec(),
            before.market_observations().to_vec(),
            before.missing_market_ids().to_vec(),
            before.blockers().to_vec(),
            policy.policy_hash().to_owned(),
        )?;
        Ok(Transition {
            after,
            reason_code: CompanyLifecycleReasonCodeV1::EnvironmentReset,
        })
    }

    fn update_present(
        &self,
        before: &CompanyLifecycleStateV1,
        observed: &[CompanyMarketObservationV1],
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        environment_reset: bool,
        mobile_ledger: &MobileOperatingLedgerV1,
    ) -> Result<Option<Transition>, CompanyError> {
        if before.instrument_lifecycle() == InstrumentLifecycle::Settled {
            return self.reactivate_settled(before, observed, batch, policy);
        }
        let present = ordered_observations(observed);
        let present_ids: BTreeSet<String> = present
            .iter()
            .map(|value| value.market_id().to_owned())
            .collect();
        let replacement_evidence = present
            .iter()
            .any(CompanyMarketObservationV1::replacement_evidence);
        let identity_mismatch =
            is_rebirth_like(before.market_existence()) && has_identity_mismatch(before, &present);
        let replaced = !environment_reset
            && (replacement_evidence
                || identity_mismatch
                || before.market_existence() == MarketExistence::Replaced);

        let mut merged_by_id = observations_by_id(before.market_observations());
        let mut consecutive_complete_missing_scans = 0u32;
        if !replaced {
            // 本分支只处理“本公司仍有其它市场在观察”的缩围场景。删除证据代表市场已经
            // 从整个星区消失，必须保留到墓碑窗口确认；而某个历史市场没有出现在本公司
            // observations、也没有删除证据，说明它仍存在于宿主星区，只是被其它势力/公司
            // 接手、行业转移、停业升级或暂时不符合公开公司投影资格。
            //
            // 数据流不变量：先把这类仍存在但不再归属本公司的市场从 merged_by_id 移除，再重算
            // coverage、aggregate 和所有权证据哈希，随后进入所有权复核。绝不能把它们塞进
            // missing_market_ids 永久累积，否则旧档会一直带着 MarketMissing blocker 无法
            // 重新上市。真正删除的市场走下方连续缺失计数与墓碑分支，两条语义不能混用。
            let deletion_evidence: BTreeSet<&str> = batch
                .deletion_evidence_market_ids()
                .iter()
                .map(String::as_str)
                .collect();
            merged_by_id.retain(|market_id, _| {
                present_ids.contains(market_id) || deletion_evidence.contains(market_id.as_str())
            });
            let pending_missing: BTreeSet<String> = merged_by_id
                .keys()
                .filter(|market_id| !present_ids.contains(*market_id))
                .cloned()
                .collect();
            if !pending_missing.is_empty() {
                let previous_missing: BTreeSet<String> =
                    before.missing_market_ids().iter().cloned().collect();
                let missing_streak = if environment_reset || pending_missing != previous_missing {
                    1
                } else {
                    checked_add_window(
                        before.consecutive_complete_missing_scans(),
                        1,
                        "consecutiveCompleteMissingScans",
                    )?
                };
                if !environment_reset
                    && missing_streak >= policy.tombstone_consecutive_complete_missing_scans
                {
                    // 单个市场持续消失并带有删除证据后，只移除该市场；
                    // 剩余市场重新聚合，再由覆盖率阈值决定停牌或退市。
                    for market_id in &pending_missing {
                        merged_by_id.remove(market_id);
                    }
                } else if !environment_reset {
                    consecutive_complete_missing_scans = missing_streak;
                }
            }
        }
        for observation in &present {
            merged_by_id.insert(observation.market_id().to_owned(), observation.clone());
        }
        let merged = ordered_observations(
            merged_by_id
                .values()
                .cloned()
                .collect::<Vec<_>>()
                .as_slice(),
        );
        let covered: BTreeSet<String> = merged_by_id.keys().cloned().collect();
        let missing: BTreeSet<String> = covered.difference(&present_ids).cloned().collect();
        let exact_rebirth = !environment_reset
            && is_rebirth_like(before.market_existence())
            && missing.is_empty()
            && !identity_mismatch
            && company_market_fingerprint_set_hash(&present)?
                == before.market_fingerprint_set_hash();

        let retained = if replaced {
            before.market_observations().to_vec()
        } else {
            merged.clone()
        };
        let retained_covered: Vec<String> = if replaced {
            before.covered_market_ids().to_vec()
        } else {
            covered.into_iter().collect()
        };
        let retained_missing: Vec<String> = if replaced {
            before.missing_market_ids().to_vec()
        } else {
            missing.iter().cloned().collect()
        };
        let fingerprint = if replaced {
            before.market_fingerprint_set_hash().to_owned()
        } else {
            company_market_fingerprint_set_hash(&merged)?
        };
        let aggregate = if replaced {
            let fixed = aggregate(before.market_observations())?;
            Aggregate {
                coverage: before.coverage(),
                economic_flow_proxy: fixed.economic_flow_proxy,
                asset_proxy: fixed.asset_proxy,
            }
        } else {
            aggregate(&merged)?
        };
        let has_eligible_public = merged
            .iter()
            .any(CompanyMarketObservationV1::eligible_for_default_company_aggregation);
        let has_non_public = present
            .iter()
            .any(|value| value.visibility() != CompanyMarketVisibility::Visible);
        let has_unclassified = present.iter().any(|value| !value.sector_classified());

        let ownership_evidence_hash = company_ownership_evidence_hash(&retained)?;
        let ownership_evidence_changed =
            ownership_evidence_hash != before.ownership_evidence_hash();
        let ownership_review_started =
            before.ownership_review() != OwnershipReview::Review && ownership_evidence_changed;
        let quality = observation_quality(
            &present,
            batch.game_day(),
            before.last_valid_observation_game_day(),
            true,
            policy,
        )?;
        let initial_ownership = if ownership_review_started {
            OwnershipReview::Review
        } else {
            before.ownership_review()
        };
        let ownership_evidence_complete = missing.is_empty()
            && quality != ObservationQuality::Invalid
            && quality != ObservationQuality::Stale;
        let initial_stable_scans = if environment_reset {
            u32::from(initial_ownership == OwnershipReview::Review && ownership_evidence_changed)
        } else {
            ownership_stable_scans(
                before,
                initial_ownership,
                ownership_review_started,
                &ownership_evidence_hash,
                ownership_evidence_complete,
            )?
        };
        // 稳定窗口达标后自动解除审查；否则旧状态会永久保留 OWNERSHIP_REVIEW，
        // 即使所有权证据已连续多个完整日观察保持不变，也无法重新上市。
        let ownership_resolved_now = initial_ownership == OwnershipReview::Review
            && !environment_reset
            && !ownership_evidence_changed
            && ownership_evidence_complete
            && initial_stable_scans >= policy.ownership_resolution_stable_scans;
        let (ownership, ownership_stable_scans) = if ownership_resolved_now {
            (
                OwnershipReview::Resolved,
                policy.ownership_resolution_stable_scans,
            )
        } else {
            (initial_ownership, initial_stable_scans)
        };
        let valid_windows = if environment_reset {
            0
        } else {
            checked_add_window(
                before.valid_observation_windows(),
                u32::from(
                    batch.scan_status() == CompanyScanStatus::Complete
                        && missing.is_empty()
                        && quality != ObservationQuality::Invalid
                        && quality != ObservationQuality::Stale,
                ),
                "validObservationWindows",
            )?
        };
        let complete_present_scans = if environment_reset {
            0
        } else if missing.is_empty() {
            checked_add_window(
                before.consecutive_complete_present_scans(),
                1,
                "consecutiveCompletePresentScans",
            )?
        } else {
            0
        };
        let maturity = history_maturity(valid_windows, policy);
        let existence = if environment_reset {
            before.market_existence()
        } else if replaced {
            MarketExistence::Replaced
        } else if exact_rebirth {
            if checked_add_window(
                before.consecutive_rebirth_scans(),
                1,
                "consecutiveRebirthScans",
            )? >= policy.rebirth_consecutive_complete_scans
            {
                MarketExistence::Present
            } else {
                MarketExistence::RebirthCandidate
            }
        } else if !missing.is_empty() {
            MarketExistence::MissingCandidate
        } else {
            MarketExistence::Present
        };
        let mut generation = before.identity().generation();
        if !environment_reset
            && exact_rebirth
            && existence == MarketExistence::Present
            && matches!(
                before.market_existence(),
                MarketExistence::TombstoneConfirmed | MarketExistence::RebirthCandidate
            )
            && checked_add_window(
                before.consecutive_rebirth_scans(),
                1,
                "consecutiveRebirthScans",
            )? >= policy.rebirth_consecutive_complete_scans
        {
            generation = generation
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("company generation overflow"))?;
        }
        let lifecycle = if replaced {
            InstrumentLifecycle::DelistPending
        } else if environment_reset || !has_eligible_public {
            before.instrument_lifecycle()
        } else {
            lifecycle_after(before, existence, aggregate.coverage, policy)?
        };
        let mut blockers = lifecycle_blockers(
            existence,
            quality,
            maturity,
            ownership,
            lifecycle,
            &aggregate,
            complete_present_scans,
            has_unclassified,
            has_non_public,
            !missing.is_empty(),
            policy,
        );
        if !missing.is_empty() {
            blockers.extend(before.blockers().iter().copied());
        }
        let blockers: Vec<_> = blockers.into_iter().collect();
        let listed = listed_after(&blockers, complete_present_scans, &aggregate, policy);
        let (mobile_flow, mobile_asset) = if before.listed() && listed {
            mobile_ledger.applied_for(
                before.identity().company_id(),
                aggregate.economic_flow_proxy,
                aggregate.asset_proxy,
            )
        } else {
            (0, 0)
        };
        let published_economic_flow_proxy = aggregate
            .economic_flow_proxy
            .checked_add(mobile_flow)
            .ok_or_else(|| CompanyError::new("published economic flow proxy overflow"))?;
        require_java_long(published_economic_flow_proxy, "economicFlowProxy")?;
        let published_asset_proxy = aggregate
            .asset_proxy
            .checked_add(mobile_asset)
            .ok_or_else(|| CompanyError::new("published asset proxy overflow"))?;
        require_java_long(published_asset_proxy, "assetProxy")?;
        let last_valid = if matches!(
            quality,
            ObservationQuality::Invalid | ObservationQuality::Stale
        ) {
            before.last_valid_observation_game_day()
        } else {
            i64::try_from(batch.game_day()).map_err(|_| CompanyError::new("gameDay exceeds i64"))?
        };
        let last_source = if matches!(
            quality,
            ObservationQuality::Invalid | ObservationQuality::Stale
        ) {
            before.last_source_observation_hash().map(str::to_owned)
        } else {
            Some(batch.source_observation_hash().to_owned())
        };
        let after = CompanyLifecycleStateV1::new(
            before.identity().with_generation(generation)?,
            existence,
            quality,
            maturity,
            ownership,
            lifecycle,
            listed,
            before
                .lifecycle_version()
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
            valid_windows,
            complete_present_scans,
            consecutive_complete_missing_scans,
            if environment_reset {
                0
            } else if existence == MarketExistence::RebirthCandidate {
                checked_add_window(
                    before.consecutive_rebirth_scans(),
                    1,
                    "consecutiveRebirthScans",
                )?
            } else {
                0
            },
            ownership_stable_scans,
            if environment_reset {
                0
            } else if has_eligible_public
                && aggregate.coverage.ppm() < policy.delist_review_coverage_threshold.ppm()
            {
                checked_add_window(
                    before.consecutive_below_delist_scans(),
                    1,
                    "consecutiveBelowDelistScans",
                )?
            } else {
                0
            },
            last_valid,
            last_source,
            fingerprint,
            ownership_evidence_hash,
            aggregate.coverage,
            published_economic_flow_proxy,
            published_asset_proxy,
            retained_covered,
            retained,
            retained_missing,
            blockers,
            policy.policy_hash().to_owned(),
        )?;
        let reason_code = transition_reason(
            before,
            &after,
            ownership_review_started,
            has_unclassified,
            environment_reset,
        );
        Ok(Some(Transition { after, reason_code }))
    }

    fn reactivate_settled(
        &self,
        before: &CompanyLifecycleStateV1,
        observed: &[CompanyMarketObservationV1],
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
    ) -> Result<Option<Transition>, CompanyError> {
        if batch.scan_status() != CompanyScanStatus::Complete {
            return Ok(None);
        }
        let present = ordered_observations(observed);
        let quality = observation_quality(&present, batch.game_day(), -1, false, policy)?;
        // 已结算工具只接受新的完整健康观察作为重新上市候选；残缺或降级扫描保持终态，
        // 防止旧市场消失后短暂脏数据把已结算标的复活并放行新订单。
        if quality != ObservationQuality::Valid {
            return Ok(None);
        }
        let aggregate = aggregate(&present)?;
        let generation = before
            .identity()
            .generation()
            .checked_add(1)
            .ok_or_else(|| CompanyError::new("company generation overflow"))?;
        let identity = before.identity().with_generation(generation)?;
        let lifecycle =
            lifecycle_after(before, MarketExistence::Present, aggregate.coverage, policy)?;
        let valid_windows = 1;
        let complete_present_scans = 1;
        let maturity = history_maturity(valid_windows, policy);
        let has_unclassified = present.iter().any(|value| !value.sector_classified());
        let has_non_public = present
            .iter()
            .any(|value| value.visibility() != CompanyMarketVisibility::Visible);
        let blockers = lifecycle_blockers(
            MarketExistence::Present,
            quality,
            maturity,
            OwnershipReview::None,
            lifecycle,
            &aggregate,
            complete_present_scans,
            has_unclassified,
            has_non_public,
            false,
            policy,
        );
        let blockers: Vec<_> = blockers.into_iter().collect();
        let listed = listed_after(&blockers, complete_present_scans, &aggregate, policy);
        let covered_market_ids = present
            .iter()
            .map(|value| value.market_id().to_owned())
            .collect::<Vec<_>>();
        let after = CompanyLifecycleStateV1::new(
            identity,
            MarketExistence::Present,
            quality,
            maturity,
            OwnershipReview::None,
            lifecycle,
            listed,
            before
                .lifecycle_version()
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
            valid_windows,
            complete_present_scans,
            0,
            0,
            0,
            if aggregate.coverage.ppm() < policy.delist_review_coverage_threshold.ppm() {
                1
            } else {
                0
            },
            i64::try_from(batch.game_day())
                .map_err(|_| CompanyError::new("gameDay exceeds i64"))?,
            Some(batch.source_observation_hash().to_owned()),
            company_market_fingerprint_set_hash(&present)?,
            company_ownership_evidence_hash(&present)?,
            aggregate.coverage,
            aggregate.economic_flow_proxy,
            aggregate.asset_proxy,
            covered_market_ids,
            present,
            Vec::new(),
            blockers,
            policy.policy_hash().to_owned(),
        )?;
        let reason_code = transition_reason(before, &after, false, has_unclassified, false);
        Ok(Some(Transition { after, reason_code }))
    }

    fn update_missing(
        &self,
        before: &CompanyLifecycleStateV1,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
    ) -> Result<Option<Transition>, CompanyError> {
        if before.instrument_lifecycle() == InstrumentLifecycle::Settled
            || matches!(
                before.market_existence(),
                MarketExistence::TombstoneConfirmed | MarketExistence::Replaced
            )
        {
            return Ok(None);
        }
        // 不变量：本公司本批没有任何 observation。只有旧覆盖市场全部能在本批被其它公司
        // 明确观察到时，才能无歧义判定为“全量接手”；此时进入替换退市，不等待墓碑窗口。
        // 若本批既缺本公司观察又缺其它公司观察，即使没有 deletion evidence，也无法区分
        // 暂时未投影、数据缺口与转移动，必须保守进入下方连续缺失/墓碑确认分支，不能把
        // “未观察到”直接包装成“已接手”。删除证据只决定后续是否确认墓碑，不替代接手证据。
        let observed_market_ids: BTreeSet<&str> = batch
            .observations()
            .iter()
            .map(CompanyMarketObservationV1::market_id)
            .collect();
        let full_transfer = batch.scan_status() == CompanyScanStatus::Complete
            && !before.covered_market_ids().is_empty()
            && before
                .covered_market_ids()
                .iter()
                .all(|market_id| observed_market_ids.contains(market_id.as_str()));
        if full_transfer {
            // 本公司已经没有任何市场观察，而旧覆盖市场仍全部出现在其它公司的观察中：
            // 这不是市场消失，而是全部覆盖被接手，应进入替换退市流程而不是永久停牌。
            let aggregate = Aggregate {
                coverage: before.coverage(),
                economic_flow_proxy: before.economic_flow_proxy(),
                asset_proxy: before.asset_proxy(),
            };
            let mut blockers = lifecycle_blockers(
                MarketExistence::Replaced,
                ObservationQuality::Stale,
                before.history_maturity(),
                before.ownership_review(),
                InstrumentLifecycle::DelistPending,
                &aggregate,
                0,
                false,
                false,
                true,
                policy,
            );
            blockers.extend(before.blockers().iter().copied());
            let after = CompanyLifecycleStateV1::new(
                before.identity().clone(),
                MarketExistence::Replaced,
                ObservationQuality::Stale,
                before.history_maturity(),
                before.ownership_review(),
                InstrumentLifecycle::DelistPending,
                false,
                before
                    .lifecycle_version()
                    .checked_add(1)
                    .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
                before.valid_observation_windows(),
                0,
                0,
                0,
                0,
                before.consecutive_below_delist_scans(),
                before.last_valid_observation_game_day(),
                before.last_source_observation_hash().map(str::to_owned),
                before.market_fingerprint_set_hash().to_owned(),
                before.ownership_evidence_hash().to_owned(),
                before.coverage(),
                before.economic_flow_proxy(),
                before.asset_proxy(),
                before.covered_market_ids().to_vec(),
                before.market_observations().to_vec(),
                before.missing_market_ids().to_vec(),
                blockers.into_iter().collect(),
                policy.policy_hash().to_owned(),
            )?;
            return Ok(Some(Transition {
                after,
                reason_code: CompanyLifecycleReasonCodeV1::MarketReplaced,
            }));
        }
        let missing = checked_add_window(
            before.consecutive_complete_missing_scans(),
            1,
            "consecutiveCompleteMissingScans",
        )?;
        let deletion_evidence = before
            .covered_market_ids()
            .iter()
            .any(|market_id| batch.deletion_evidence_market_ids().contains(market_id));
        let tombstone =
            deletion_evidence && missing >= policy.tombstone_consecutive_complete_missing_scans;
        let existence = if tombstone {
            MarketExistence::TombstoneConfirmed
        } else {
            MarketExistence::MissingCandidate
        };
        let lifecycle = if tombstone {
            InstrumentLifecycle::DelistPending
        } else {
            before.instrument_lifecycle()
        };
        let aggregate = Aggregate {
            coverage: before.coverage(),
            economic_flow_proxy: before.economic_flow_proxy(),
            asset_proxy: before.asset_proxy(),
        };
        let mut blockers = lifecycle_blockers(
            existence,
            ObservationQuality::Stale,
            before.history_maturity(),
            before.ownership_review(),
            lifecycle,
            &aggregate,
            0,
            false,
            false,
            true,
            policy,
        );
        blockers.extend(before.blockers().iter().copied());
        let after = CompanyLifecycleStateV1::new(
            before.identity().clone(),
            existence,
            ObservationQuality::Stale,
            before.history_maturity(),
            before.ownership_review(),
            lifecycle,
            false,
            before
                .lifecycle_version()
                .checked_add(1)
                .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
            before.valid_observation_windows(),
            0,
            missing,
            0,
            0,
            before.consecutive_below_delist_scans(),
            before.last_valid_observation_game_day(),
            before.last_source_observation_hash().map(str::to_owned),
            before.market_fingerprint_set_hash().to_owned(),
            before.ownership_evidence_hash().to_owned(),
            before.coverage(),
            before.economic_flow_proxy(),
            before.asset_proxy(),
            before.covered_market_ids().to_vec(),
            before.market_observations().to_vec(),
            before.covered_market_ids().to_vec(),
            blockers.into_iter().collect(),
            policy.policy_hash().to_owned(),
        )?;
        Ok(Some(Transition {
            after,
            reason_code: if tombstone {
                CompanyLifecycleReasonCodeV1::MarketTombstoneConfirmed
            } else {
                CompanyLifecycleReasonCodeV1::MarketMissingCandidate
            },
        }))
    }

    fn new_state(
        &self,
        identity: CompanyIdentityV1,
        observations: &[CompanyMarketObservationV1],
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        aggregate: &Aggregate,
        environment_reset: bool,
    ) -> Result<CompanyLifecycleStateV1, CompanyError> {
        let quality = observation_quality(observations, batch.game_day(), -1, false, policy)?;
        let valid_windows = u32::from(
            !environment_reset
                && batch.scan_status() == CompanyScanStatus::Complete
                && quality != ObservationQuality::Invalid
                && quality != ObservationQuality::Stale,
        );
        let complete_present_scans = u32::from(valid_windows > 0);
        let maturity = history_maturity(valid_windows, policy);
        let blockers = lifecycle_blockers(
            MarketExistence::Present,
            quality,
            maturity,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            aggregate,
            complete_present_scans,
            observations.iter().any(|value| !value.sector_classified()),
            observations
                .iter()
                .any(|value| value.visibility() != CompanyMarketVisibility::Visible),
            false,
            policy,
        );
        let blockers: Vec<_> = blockers.into_iter().collect();
        let listed = listed_after(&blockers, complete_present_scans, aggregate, policy);
        CompanyLifecycleStateV1::new(
            identity,
            MarketExistence::Present,
            quality,
            maturity,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            listed,
            1,
            valid_windows,
            1,
            0,
            0,
            0,
            0,
            if matches!(
                quality,
                ObservationQuality::Invalid | ObservationQuality::Stale
            ) {
                -1
            } else {
                i64::try_from(batch.game_day())
                    .map_err(|_| CompanyError::new("gameDay exceeds i64"))?
            },
            if matches!(
                quality,
                ObservationQuality::Invalid | ObservationQuality::Stale
            ) {
                None
            } else {
                Some(batch.source_observation_hash().to_owned())
            },
            company_market_fingerprint_set_hash(observations)?,
            company_ownership_evidence_hash(observations)?,
            aggregate.coverage,
            aggregate.economic_flow_proxy,
            aggregate.asset_proxy,
            observations
                .iter()
                .map(|value| value.market_id().to_owned())
                .collect(),
            ordered_observations(observations),
            Vec::new(),
            blockers,
            policy.policy_hash().to_owned(),
        )
    }
}

fn index_company_by_market(
    states: &BTreeMap<String, Arc<CompanyLifecycleStateV1>>,
) -> BTreeMap<String, String> {
    let mut result = BTreeMap::new();
    for state in states.values() {
        for observation in state.market_observations() {
            result.insert(
                market_instance_key(observation),
                state.identity().company_id().to_owned(),
            );
        }
    }
    result
}

fn market_instance_key(observation: &CompanyMarketObservationV1) -> String {
    format!(
        "{}\0{}",
        observation.market_id(),
        observation.market_instance_id()
    )
}

fn ordered_observations(
    observations: &[CompanyMarketObservationV1],
) -> Vec<CompanyMarketObservationV1> {
    let mut by_market = BTreeMap::new();
    for observation in observations {
        by_market.insert(observation.market_id().to_owned(), observation.clone());
    }
    by_market.into_values().collect()
}

fn observations_by_id(
    observations: &[CompanyMarketObservationV1],
) -> BTreeMap<String, CompanyMarketObservationV1> {
    let mut result = BTreeMap::new();
    for observation in observations {
        result.insert(observation.market_id().to_owned(), observation.clone());
    }
    result
}

fn is_rebirth_like(existence: MarketExistence) -> bool {
    matches!(
        existence,
        MarketExistence::TombstoneConfirmed | MarketExistence::RebirthCandidate
    )
}

fn has_identity_mismatch(
    before: &CompanyLifecycleStateV1,
    present: &[CompanyMarketObservationV1],
) -> bool {
    let previous = observations_by_id(before.market_observations());
    present.iter().any(|observation| {
        previous.get(observation.market_id()).is_none_or(|prior| {
            prior.market_instance_id() != observation.market_instance_id()
                || prior.market_fingerprint_hash() != observation.market_fingerprint_hash()
                || prior.market_generation() != observation.market_generation()
        })
    })
}

fn should_split_independent(
    group: &[CompanyMarketObservationV1],
    aggregate: &Aggregate,
    policy: &CompanyLifecyclePolicyV1,
) -> bool {
    policy.independent_market_split_enabled
        && group.len() == 1
        && group.len() as u32 >= policy.independent_market_split_min_market_count
        && aggregate.coverage.ppm() >= policy.independent_market_split_min_coverage.ppm()
        && aggregate.economic_flow_proxy >= policy.independent_market_split_min_economic_flow_proxy
        && aggregate.asset_proxy >= policy.independent_market_split_min_asset_proxy
}

fn is_consortium(identity: &CompanyIdentityV1) -> bool {
    identity.independent_market_id().is_none()
        && matches!(
            identity.aggregation_kind(),
            CompanyAggregationKindV1::FactionSectorConsortium
                | CompanyAggregationKindV1::CatalogPortableCompany
        )
}

fn aggregate(observations: &[CompanyMarketObservationV1]) -> Result<Aggregate, CompanyError> {
    let mut flow = 0u64;
    let mut assets = 0u64;
    let mut coverage: Option<RatePpm> = None;
    for observation in observations {
        if !observation.eligible_for_default_company_aggregation() {
            continue;
        }
        flow = flow
            .checked_add(observation.economic_flow_proxy())
            .ok_or_else(|| CompanyError::new("economic flow proxy overflow"))?;
        assets = assets
            .checked_add(observation.asset_proxy())
            .ok_or_else(|| CompanyError::new("asset proxy overflow"))?;
        coverage = match coverage {
            Some(current) if current.ppm() <= observation.coverage().ppm() => Some(current),
            _ => Some(observation.coverage()),
        };
    }
    let coverage = coverage.unwrap_or_default();
    Ok(Aggregate {
        coverage,
        economic_flow_proxy: flow,
        asset_proxy: assets,
    })
}

fn observation_quality(
    observations: &[CompanyMarketObservationV1],
    game_day: u64,
    last_valid_day: i64,
    has_prior: bool,
    policy: &CompanyLifecyclePolicyV1,
) -> Result<ObservationQuality, CompanyError> {
    let game_day = i64::try_from(game_day).map_err(|_| CompanyError::new("gameDay exceeds i64"))?;
    let stale = last_valid_day < 0
        || game_day
            .checked_sub(last_valid_day)
            .is_none_or(|elapsed| elapsed > i64::from(policy.stale_after_game_days));
    if has_prior && stale {
        return Ok(ObservationQuality::Stale);
    }
    let mut degraded = false;
    let mut minimum: Option<RatePpm> = None;
    for observation in observations {
        if !observation.readable() || !observation.active_economy() {
            return Ok(ObservationQuality::Invalid);
        }
        if !observation.sector_classified() {
            degraded = true;
        }
        minimum = match minimum {
            Some(current) if current.ppm() <= observation.coverage().ppm() => Some(current),
            _ => Some(observation.coverage()),
        };
    }
    if minimum.is_none_or(|value| value.ppm() < policy.company_listing_min_sector_coverage.ppm()) {
        return Ok(ObservationQuality::Degraded);
    }
    Ok(if degraded {
        ObservationQuality::Degraded
    } else {
        ObservationQuality::Valid
    })
}

fn history_maturity(valid_windows: u32, policy: &CompanyLifecyclePolicyV1) -> HistoryMaturity {
    if valid_windows >= policy.mature_history_min_valid_scans {
        HistoryMaturity::Mature
    } else if valid_windows >= policy.partial_history_min_valid_scans {
        HistoryMaturity::PartialHistory
    } else {
        HistoryMaturity::ColdStart
    }
}

fn ownership_stable_scans(
    before: &CompanyLifecycleStateV1,
    ownership: OwnershipReview,
    ownership_review_started: bool,
    ownership_evidence_hash: &str,
    complete: bool,
) -> Result<u32, CompanyError> {
    if ownership != OwnershipReview::Review {
        return Ok(before.consecutive_ownership_stable_scans());
    }
    if !complete {
        return Ok(0);
    }
    if ownership_review_started {
        return Ok(1);
    }
    if ownership_evidence_hash != before.ownership_evidence_hash() {
        return Ok(0);
    }
    checked_add_window(
        before.consecutive_ownership_stable_scans(),
        1,
        "consecutiveOwnershipStableScans",
    )
}

fn lifecycle_after(
    before: &CompanyLifecycleStateV1,
    existence: MarketExistence,
    coverage: RatePpm,
    policy: &CompanyLifecyclePolicyV1,
) -> Result<InstrumentLifecycle, CompanyError> {
    if existence == MarketExistence::Replaced {
        return Ok(InstrumentLifecycle::DelistPending);
    }
    if coverage.ppm() < policy.delist_review_coverage_threshold.ppm() {
        return if checked_add_window(
            before.consecutive_below_delist_scans(),
            1,
            "consecutiveBelowDelistScans",
        )? >= policy.delist_review_consecutive_complete_scans
        {
            Ok(InstrumentLifecycle::DelistPending)
        } else {
            Ok(InstrumentLifecycle::Suspended)
        };
    }
    if coverage.ppm() < policy.suspension_coverage_threshold.ppm() {
        return Ok(InstrumentLifecycle::Suspended);
    }
    Ok(InstrumentLifecycle::Active)
}

fn listed_after(
    blockers: &[CompanyLifecycleBlockerV1],
    consecutive_complete_present_scans: u32,
    aggregate: &Aggregate,
    policy: &CompanyLifecyclePolicyV1,
) -> bool {
    blockers.is_empty()
        && consecutive_complete_present_scans >= policy.company_listing_min_complete_scans
        && aggregate.coverage.ppm() >= policy.company_listing_min_sector_coverage.ppm()
        && aggregate.economic_flow_proxy >= policy.company_listing_min_economic_flow_proxy
        && aggregate.asset_proxy >= policy.company_listing_min_asset_proxy
}

#[allow(clippy::too_many_arguments)]
fn lifecycle_blockers(
    existence: MarketExistence,
    quality: ObservationQuality,
    maturity: HistoryMaturity,
    ownership: OwnershipReview,
    lifecycle: InstrumentLifecycle,
    aggregate: &Aggregate,
    consecutive_complete_present_scans: u32,
    has_unclassified: bool,
    has_non_public: bool,
    has_missing_markets: bool,
    policy: &CompanyLifecyclePolicyV1,
) -> BTreeSet<CompanyLifecycleBlockerV1> {
    let mut blockers = BTreeSet::new();
    if has_non_public {
        blockers.insert(CompanyLifecycleBlockerV1::NonPublicMarket);
    }
    if has_unclassified {
        blockers.insert(CompanyLifecycleBlockerV1::UnclassifiedIndustry);
    }
    if consecutive_complete_present_scans < policy.company_listing_min_complete_scans {
        blockers.insert(CompanyLifecycleBlockerV1::InsufficientCompleteWindow);
    }
    if aggregate.economic_flow_proxy < policy.company_listing_min_economic_flow_proxy {
        blockers.insert(CompanyLifecycleBlockerV1::InsufficientEconomicFlow);
    }
    if aggregate.asset_proxy < policy.company_listing_min_asset_proxy {
        blockers.insert(CompanyLifecycleBlockerV1::InsufficientAssetProxy);
    }
    if aggregate.coverage.ppm() < policy.company_listing_min_sector_coverage.ppm() {
        blockers.insert(CompanyLifecycleBlockerV1::InsufficientSectorCoverage);
    }
    if quality != ObservationQuality::Valid {
        blockers.insert(CompanyLifecycleBlockerV1::QualityNotValid);
    }
    if maturity != HistoryMaturity::Mature {
        blockers.insert(CompanyLifecycleBlockerV1::HistoryNotMature);
    }
    if ownership == OwnershipReview::Review {
        blockers.insert(CompanyLifecycleBlockerV1::OwnershipReview);
    }
    if existence != MarketExistence::Present || has_missing_markets {
        blockers.insert(CompanyLifecycleBlockerV1::MarketMissing);
    }
    if lifecycle == InstrumentLifecycle::Suspended {
        blockers.insert(CompanyLifecycleBlockerV1::InstrumentSuspended);
    }
    if lifecycle == InstrumentLifecycle::DelistPending {
        blockers.insert(CompanyLifecycleBlockerV1::DelistPending);
    }
    if lifecycle == InstrumentLifecycle::Settled {
        blockers.insert(CompanyLifecycleBlockerV1::Settled);
    }
    blockers
}

fn transition_reason(
    before: &CompanyLifecycleStateV1,
    after: &CompanyLifecycleStateV1,
    ownership_review_started: bool,
    has_unclassified: bool,
    environment_reset: bool,
) -> CompanyLifecycleReasonCodeV1 {
    if environment_reset {
        return CompanyLifecycleReasonCodeV1::EnvironmentReset;
    }
    if after.market_existence() == MarketExistence::TombstoneConfirmed {
        return CompanyLifecycleReasonCodeV1::MarketTombstoneConfirmed;
    }
    if after.market_existence() == MarketExistence::Replaced
        && before.market_existence() != MarketExistence::Replaced
    {
        return CompanyLifecycleReasonCodeV1::MarketReplaced;
    }
    if after.market_existence() == MarketExistence::RebirthCandidate {
        return CompanyLifecycleReasonCodeV1::MarketRebirthCandidate;
    }
    if after.identity().generation() > before.identity().generation() {
        return CompanyLifecycleReasonCodeV1::MarketRebirthConfirmed;
    }
    if after.ownership_review() == OwnershipReview::Review && ownership_review_started {
        return CompanyLifecycleReasonCodeV1::OwnershipReviewStarted;
    }
    if after.ownership_review() == OwnershipReview::Resolved
        && before.ownership_review() != OwnershipReview::Resolved
    {
        return CompanyLifecycleReasonCodeV1::OwnershipReviewResolved;
    }
    if after.instrument_lifecycle() == InstrumentLifecycle::Suspended
        && before.instrument_lifecycle() != InstrumentLifecycle::Suspended
    {
        return CompanyLifecycleReasonCodeV1::InstrumentSuspended;
    }
    if after.instrument_lifecycle() == InstrumentLifecycle::DelistPending
        && before.instrument_lifecycle() != InstrumentLifecycle::DelistPending
    {
        return CompanyLifecycleReasonCodeV1::DelistReviewStarted;
    }
    if after.listed() && !before.listed() {
        return CompanyLifecycleReasonCodeV1::CompanyListed;
    }
    if after.observation_quality() != before.observation_quality() && has_unclassified {
        return CompanyLifecycleReasonCodeV1::QualityDegraded;
    }
    if after.history_maturity() != before.history_maturity() {
        return CompanyLifecycleReasonCodeV1::HistoryAdvanced;
    }
    if after.policy_hash() != before.policy_hash() {
        return CompanyLifecycleReasonCodeV1::PolicyChanged;
    }
    CompanyLifecycleReasonCodeV1::ObservationUpdated
}

fn lifecycle_event(
    batch: &CompanyObservationBatchV1,
    policy: &CompanyLifecyclePolicyV1,
    before: Option<Arc<CompanyLifecycleStateV1>>,
    after: Arc<CompanyLifecycleStateV1>,
    reason_code: CompanyLifecycleReasonCodeV1,
) -> Result<CompanyLifecycleEventV1, CompanyError> {
    let company_id = after.identity().company_id().to_owned();
    let event_id =
        company_lifecycle_event_id(batch.idempotency_key().to_owned(), company_id.clone())?;
    let event_key =
        company_lifecycle_event_key(batch.idempotency_key().to_owned(), company_id.clone())?;
    CompanyLifecycleEventV1::new_shared(
        event_id,
        event_key,
        company_id,
        before,
        after,
        batch.game_day(),
        batch.source_observation_hash().to_owned(),
        reason_code,
        policy.policy_hash().to_owned(),
    )
}

fn direct_lifecycle_event(
    before: &CompanyLifecycleStateV1,
    after: CompanyLifecycleStateV1,
    game_day: u64,
    source_observation_hash: String,
    idempotency_key: String,
    policy_hash: String,
    reason_code: CompanyLifecycleReasonCodeV1,
) -> Result<CompanyLifecycleEventV1, CompanyError> {
    let company_id = after.identity().company_id().to_owned();
    let event_id = company_lifecycle_event_id(idempotency_key.clone(), company_id.clone())?;
    CompanyLifecycleEventV1::new(
        event_id,
        idempotency_key,
        company_id,
        Some(before.clone()),
        after,
        game_day,
        source_observation_hash,
        reason_code,
        policy_hash,
    )
}

fn direct_request_matches(
    event: &CompanyLifecycleEventV1,
    company_id: &str,
    game_day: u64,
    source_observation_hash: &str,
    policy: &CompanyLifecyclePolicyV1,
    reason_code: CompanyLifecycleReasonCodeV1,
) -> bool {
    event.company_id() == company_id
        && event.game_day() == game_day
        && event.source_observation_hash() == source_observation_hash
        && event.policy_hash() == policy.policy_hash()
        && event.reason_code() == reason_code
}

fn settled_state(
    before: &CompanyLifecycleStateV1,
    policy_hash: &str,
) -> Result<CompanyLifecycleStateV1, CompanyError> {
    let mut blockers: BTreeSet<_> = before.blockers().iter().copied().collect();
    blockers.insert(CompanyLifecycleBlockerV1::Settled);
    CompanyLifecycleStateV1::new(
        before.identity().clone(),
        before.market_existence(),
        before.observation_quality(),
        before.history_maturity(),
        before.ownership_review(),
        InstrumentLifecycle::Settled,
        false,
        before
            .lifecycle_version()
            .checked_add(1)
            .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
        before.valid_observation_windows(),
        before.consecutive_complete_present_scans(),
        before.consecutive_complete_missing_scans(),
        before.consecutive_rebirth_scans(),
        before.consecutive_ownership_stable_scans(),
        before.consecutive_below_delist_scans(),
        before.last_valid_observation_game_day(),
        before.last_source_observation_hash().map(str::to_owned),
        before.market_fingerprint_set_hash().to_owned(),
        before.ownership_evidence_hash().to_owned(),
        before.coverage(),
        before.economic_flow_proxy(),
        before.asset_proxy(),
        before.covered_market_ids().to_vec(),
        before.market_observations().to_vec(),
        before.missing_market_ids().to_vec(),
        blockers.into_iter().collect(),
        policy_hash.to_owned(),
    )
}

fn ownership_resolved_state(
    before: &CompanyLifecycleStateV1,
    policy: &CompanyLifecyclePolicyV1,
) -> Result<CompanyLifecycleStateV1, CompanyError> {
    let blockers = before
        .blockers()
        .iter()
        .copied()
        .filter(|value| *value != CompanyLifecycleBlockerV1::OwnershipReview)
        .collect();
    CompanyLifecycleStateV1::new(
        before.identity().clone(),
        before.market_existence(),
        before.observation_quality(),
        before.history_maturity(),
        OwnershipReview::Resolved,
        before.instrument_lifecycle(),
        before.listed(),
        before
            .lifecycle_version()
            .checked_add(1)
            .ok_or_else(|| CompanyError::new("lifecycleVersion overflow"))?,
        before.valid_observation_windows(),
        before.consecutive_complete_present_scans(),
        before.consecutive_complete_missing_scans(),
        before.consecutive_rebirth_scans(),
        policy.ownership_resolution_stable_scans,
        before.consecutive_below_delist_scans(),
        before.last_valid_observation_game_day(),
        before.last_source_observation_hash().map(str::to_owned),
        before.market_fingerprint_set_hash().to_owned(),
        before.ownership_evidence_hash().to_owned(),
        before.coverage(),
        before.economic_flow_proxy(),
        before.asset_proxy(),
        before.covered_market_ids().to_vec(),
        before.market_observations().to_vec(),
        before.missing_market_ids().to_vec(),
        blockers,
        policy.policy_hash().to_owned(),
    )
}

fn checked_add_window(value: u32, amount: u32, label: &str) -> Result<u32, CompanyError> {
    let result = value
        .checked_add(amount)
        .ok_or_else(|| CompanyError::new(format!("{label} overflow")))?;
    require_java_int(result, label)?;
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::MobileOperatingObservationV1;

    fn policy() -> Result<CompanyLifecyclePolicyV1, Box<dyn std::error::Error>> {
        policy_with_split(true)
    }

    fn policy_with_split(
        independent_market_split_enabled: bool,
    ) -> Result<CompanyLifecyclePolicyV1, Box<dyn std::error::Error>> {
        Ok(CompanyLifecyclePolicyV1::new(
            1,
            1,
            "company-lifecycle-test-v1".to_owned(),
            2,
            100,
            200,
            RatePpm::from_unit_interval(500_000)?,
            independent_market_split_enabled,
            1,
            RatePpm::from_unit_interval(600_000)?,
            200,
            300,
            2,
            2,
            2,
            1,
            2,
            3,
            RatePpm::from_unit_interval(400_000)?,
            RatePpm::from_unit_interval(250_000)?,
            2,
        )?)
    }

    fn observation(
        market_id: &str,
    ) -> Result<CompanyMarketObservationV1, Box<dyn std::error::Error>> {
        observation_with_replacement(market_id, false)
    }

    fn observation_with_replacement(
        market_id: &str,
        replacement_evidence: bool,
    ) -> Result<CompanyMarketObservationV1, Box<dyn std::error::Error>> {
        market_observation(
            market_id,
            "hegemony",
            CompanyMarketOwnership::Npc,
            CompanyMarketVisibility::Visible,
            "heavy_industry",
            800_000,
            1_000,
            2_000,
            "a".repeat(64),
            replacement_evidence,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn market_observation(
        market_id: &str,
        faction_id: &str,
        ownership: CompanyMarketOwnership,
        visibility: CompanyMarketVisibility,
        sector: &str,
        coverage_ppm: i64,
        economic_flow_proxy: u64,
        asset_proxy: u64,
        fingerprint: String,
        replacement_evidence: bool,
    ) -> Result<CompanyMarketObservationV1, Box<dyn std::error::Error>> {
        Ok(CompanyMarketObservationV1::new(
            market_id.to_owned(),
            format!("instance-{market_id}"),
            fingerprint,
            Some(faction_id.to_owned()),
            ownership,
            visibility,
            sector.to_owned(),
            true,
            RatePpm::from_unit_interval(coverage_ppm)?,
            economic_flow_proxy,
            asset_proxy,
            true,
            true,
            1,
            replacement_evidence,
        )?)
    }

    fn batch(
        id: &str,
        day: u64,
        observations: Vec<CompanyMarketObservationV1>,
    ) -> Result<CompanyObservationBatchV1, Box<dyn std::error::Error>> {
        batch_with_deletion(id, day, observations, Vec::new())
    }

    fn batch_with_deletion(
        id: &str,
        day: u64,
        observations: Vec<CompanyMarketObservationV1>,
        deletion_evidence_market_ids: Vec<String>,
    ) -> Result<CompanyObservationBatchV1, Box<dyn std::error::Error>> {
        batch_with_status(
            id,
            day,
            CompanyScanStatus::Complete,
            observations,
            deletion_evidence_market_ids,
        )
    }

    fn batch_with_status(
        id: &str,
        day: u64,
        scan_status: CompanyScanStatus,
        observations: Vec<CompanyMarketObservationV1>,
        deletion_evidence_market_ids: Vec<String>,
    ) -> Result<CompanyObservationBatchV1, Box<dyn std::error::Error>> {
        Ok(CompanyObservationBatchV1::new(
            format!("scan-{id}"),
            id.to_owned(),
            1,
            day,
            scan_status,
            true,
            true,
            1,
            "b".repeat(64),
            observations,
            deletion_evidence_market_ids,
        )?)
    }

    #[test]
    fn policy_and_event_hashes_are_deterministic() -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        assert_eq!(policy.policy_hash().len(), 64);
        assert_eq!(
            company_lifecycle_event_id("batch-a".to_owned(), "company-a".to_owned())?,
            company_lifecycle_event_id("batch-a".to_owned(), "company-a".to_owned())?
        );
        Ok(())
    }

    #[test]
    fn observation_lifecycle_lists_after_two_complete_scans_and_round_trips(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let catalog = CompanyCatalogV1::empty();
        let mut engine = CompanyLifecycleEngineV1::new(catalog.clone());
        let first = engine.observe(&batch("day-1", 1, vec![observation("market-a")?])?, &policy);
        assert_eq!(first.status(), CompanyLifecycleMutationStatusV1::Applied);
        assert_eq!(first.events().len(), 1);
        assert!(!first.events()[0].after_state().listed());
        let replay = engine.observe(&batch("day-1", 1, vec![observation("market-a")?])?, &policy);
        assert_eq!(replay.status(), CompanyLifecycleMutationStatusV1::Replayed);
        let second = engine.observe(&batch("day-2", 2, vec![observation("market-a")?])?, &policy);
        assert_eq!(second.status(), CompanyLifecycleMutationStatusV1::Applied);
        assert!(second.events()[0].after_state().listed());
        let snapshot = engine.capture_snapshot()?;
        let restored = CompanyLifecycleEngineV1::restore(snapshot.clone(), catalog)?;
        assert_eq!(restored.capture_snapshot()?, snapshot);
        Ok(())
    }

    #[test]
    fn mobile_contribution_cannot_list_a_company_and_only_applies_after_listing(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        let first = engine.observe(
            &batch("mobile-day-1", 1, vec![observation("market-a")?])?,
            &policy,
        );
        assert!(!first.events()[0].after_state().listed());
        let identity = first.events()[0].after_state().identity().clone();
        let eligible = BTreeMap::from([(
            identity.company_id().to_owned(),
            identity.normalized_sector().to_owned(),
        )]);
        let ledger = MobileOperatingLedgerV1::empty().advance(
            2,
            &eligible,
            &[MobileOperatingObservationV1::new(
                identity.company_id().to_owned(),
                "mobile-source".to_owned(),
                identity.normalized_sector().to_owned(),
                "c".repeat(64),
                100_000,
                200_000,
            )?],
        )?;

        let listed = engine.observe_with_mobile(
            &batch("mobile-day-2", 2, vec![observation("market-a")?])?,
            &policy,
            &ledger,
        );
        let listed_state = listed.events()[0].after_state();
        assert!(listed_state.listed());
        assert_eq!(0, listed_state.mobile_economic_flow_proxy());
        assert_eq!(1_000, listed_state.economic_flow_proxy());
        assert_eq!(
            vec!["market-a".to_owned()],
            listed_state.covered_market_ids()
        );

        let with_mobile = engine.observe_with_mobile(
            &batch("mobile-day-3", 3, vec![observation("market-a")?])?,
            &policy,
            &ledger,
        );
        let state = with_mobile.events()[0].after_state();
        assert!(state.listed());
        assert_eq!(350, state.mobile_economic_flow_proxy());
        assert_eq!(1_350, state.economic_flow_proxy());
        assert_eq!(1_000, state.fixed_economic_flow_proxy());
        assert_eq!(vec!["market-a".to_owned()], state.covered_market_ids());
        assert!(state.missing_market_ids().is_empty());
        Ok(())
    }

    #[test]
    fn captured_market_is_removed_without_market_missing_blocker(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy_with_split(false)?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        let market_a = observation("market-a")?;
        let market_b = observation("market-b")?;
        let market_c = observation("market-c")?;
        engine.observe(
            &batch(
                "capture-day-1",
                1,
                vec![market_a.clone(), market_b.clone(), market_c.clone()],
            )?,
            &policy,
        );
        let listed = engine.observe(
            &batch(
                "capture-day-2",
                2,
                vec![market_a.clone(), market_b.clone(), market_c.clone()],
            )?,
            &policy,
        );
        assert!(listed.events()[0].after_state().listed());

        // 被其他势力接手但未全网消失的市场不会出现在删除证据中，应从本公司覆盖中移除。
        let captured = engine.observe(
            &batch("capture-day-3", 3, vec![market_a.clone(), market_c.clone()])?,
            &policy,
        );
        let state = captured.events()[0].after_state();
        assert_eq!(
            vec!["market-a".to_owned(), "market-c".to_owned()],
            state.covered_market_ids().to_vec()
        );
        assert!(state.missing_market_ids().is_empty());
        assert!(!state
            .blockers()
            .contains(&CompanyLifecycleBlockerV1::MarketMissing));
        assert_eq!(0, state.consecutive_complete_missing_scans());
        assert_eq!(OwnershipReview::Review, state.ownership_review());
        assert!(!state.listed());

        let relisted = engine.observe(
            &batch("capture-day-4", 4, vec![market_a, market_c])?,
            &policy,
        );
        let state = relisted.events()[0].after_state();
        assert_eq!(OwnershipReview::Resolved, state.ownership_review());
        assert!(state.blockers().is_empty());
        assert!(state.listed());
        Ok(())
    }

    #[test]
    fn deleted_market_is_pruned_after_tombstone_window_and_company_can_relist(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy_with_split(false)?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        let market_a = observation("market-a")?;
        let market_b = observation("market-b")?;
        engine.observe(
            &batch("delete-day-1", 1, vec![market_a.clone(), market_b.clone()])?,
            &policy,
        );
        engine.observe(
            &batch("delete-day-2", 2, vec![market_a.clone(), market_b.clone()])?,
            &policy,
        );

        let first_missing = engine.observe(
            &batch_with_deletion(
                "delete-day-3",
                3,
                vec![market_a.clone()],
                vec!["market-b".to_owned()],
            )?,
            &policy,
        );
        let state = first_missing.events()[0].after_state();
        assert_eq!(MarketExistence::MissingCandidate, state.market_existence());
        assert_eq!(1, state.consecutive_complete_missing_scans());
        assert_eq!(2, state.covered_market_ids().len());
        assert!(!state.listed());

        let confirmed = engine.observe(
            &batch_with_deletion(
                "delete-day-4",
                4,
                vec![market_a.clone()],
                vec!["market-b".to_owned()],
            )?,
            &policy,
        );
        let state = confirmed.events()[0].after_state();
        assert_eq!(
            vec!["market-a".to_owned()],
            state.covered_market_ids().to_vec()
        );
        assert!(state.missing_market_ids().is_empty());
        assert_eq!(MarketExistence::Present, state.market_existence());
        assert_eq!(0, state.consecutive_complete_missing_scans());
        assert_eq!(OwnershipReview::Review, state.ownership_review());
        assert!(!state.listed());

        let relisted = engine.observe(&batch("delete-day-5", 5, vec![market_a])?, &policy);
        let state = relisted.events()[0].after_state();
        assert_eq!(OwnershipReview::Resolved, state.ownership_review());
        assert!(state.listed());
        Ok(())
    }

    #[test]
    fn full_market_transfer_marks_company_replaced_instead_of_missing_forever(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy_with_split(false)?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(
            &batch("transfer-day-1", 1, vec![observation("market-a")?])?,
            &policy,
        );
        engine.observe(
            &batch("transfer-day-2", 2, vec![observation("market-a")?])?,
            &policy,
        );
        let old_company_id = engine
            .all()
            .into_iter()
            .next()
            .ok_or("old company missing")?
            .identity()
            .company_id()
            .to_owned();
        let new_owner = CompanyMarketObservationV1::new(
            "market-a".to_owned(),
            "instance-persean-market-a".to_owned(),
            "d".repeat(64),
            Some("persean_league".to_owned()),
            CompanyMarketOwnership::Npc,
            CompanyMarketVisibility::Visible,
            "heavy_industry".to_owned(),
            true,
            RatePpm::from_unit_interval(800_000)?,
            1_000,
            2_000,
            true,
            true,
            1,
            false,
        )?;
        let transferred = engine.observe(
            &batch("transfer-day-3", 3, vec![new_owner.clone()])?,
            &policy,
        );
        let event = transferred
            .events()
            .iter()
            .find(|event| event.company_id() == old_company_id)
            .ok_or("old company transfer event missing")?;
        assert_eq!(
            CompanyLifecycleReasonCodeV1::MarketReplaced,
            event.reason_code()
        );
        assert_eq!(
            MarketExistence::Replaced,
            event.after_state().market_existence()
        );
        assert_eq!(
            InstrumentLifecycle::DelistPending,
            event.after_state().instrument_lifecycle()
        );
        assert!(!event.after_state().listed());

        engine.observe(&batch("transfer-day-4", 4, vec![new_owner])?, &policy);
        let old = engine
            .find(&old_company_id)
            .ok_or("old company missing after transfer")?;
        assert_eq!(MarketExistence::Replaced, old.market_existence());
        assert_eq!(
            InstrumentLifecycle::DelistPending,
            old.instrument_lifecycle()
        );
        Ok(())
    }

    #[test]
    fn partial_scan_is_recorded_without_mutating_company_lifecycle(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(
            &batch("partial-day-1", 1, vec![observation("market-a")?])?,
            &policy,
        );
        engine.observe(
            &batch("partial-day-2", 2, vec![observation("market-a")?])?,
            &policy,
        );
        let before = engine.all().into_iter().next().ok_or("company missing")?;
        let partial = engine.observe(
            &batch_with_status(
                "partial-day-3",
                3,
                CompanyScanStatus::Partial,
                Vec::new(),
                vec!["market-a".to_owned()],
            )?,
            &policy,
        );
        assert_eq!(partial.status(), CompanyLifecycleMutationStatusV1::Applied);
        assert!(partial.events().is_empty());
        assert_eq!(
            before,
            engine.all().into_iter().next().ok_or("company missing")?
        );
        Ok(())
    }

    #[test]
    fn prepared_settlement_publishes_and_rolls_back_atomically(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let catalog = CompanyCatalogV1::empty();
        let mut engine = CompanyLifecycleEngineV1::new(catalog);
        engine.observe(&batch("day-1", 1, vec![observation("market-a")?])?, &policy);
        engine.observe(&batch("day-2", 2, vec![observation("market-a")?])?, &policy);
        let replacement = engine.observe(
            &batch(
                "day-3",
                3,
                vec![observation_with_replacement("market-a", true)?],
            )?,
            &policy,
        );
        assert_eq!(
            replacement.status(),
            CompanyLifecycleMutationStatusV1::Applied
        );
        assert_eq!(
            replacement.events()[0].after_state().instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        let state = engine.all().into_iter().next().ok_or("company missing")?;
        let mut candidate = engine.prepare_settled(
            state.identity().company_id(),
            state.state_hash(),
            "settlement-a",
            &"c".repeat(64),
            3,
        )?;
        let before = engine.capture_snapshot()?;
        engine.publish_prepared(&mut candidate)?;
        assert_ne!(engine.capture_snapshot()?, before);
        engine.rollback_prepared(&mut candidate)?;
        assert_eq!(engine.capture_snapshot()?, before);
        Ok(())
    }

    #[test]
    fn direct_mark_settled_is_idempotent_and_conflict_checked(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(&batch("day-1", 1, vec![observation("market-a")?])?, &policy);
        let state = engine.all().into_iter().next().ok_or("company missing")?;
        let applied = engine.mark_settled(
            state.identity().company_id(),
            2,
            &"d".repeat(64),
            "settle-direct",
            &policy,
        );
        assert_eq!(applied.status(), CompanyLifecycleMutationStatusV1::Applied);
        let replayed = engine.mark_settled(
            state.identity().company_id(),
            2,
            &"d".repeat(64),
            "settle-direct",
            &policy,
        );
        assert_eq!(
            replayed.status(),
            CompanyLifecycleMutationStatusV1::Replayed
        );
        let conflict = engine.mark_settled(
            state.identity().company_id(),
            3,
            &"e".repeat(64),
            "settle-direct",
            &policy,
        );
        assert_eq!(
            conflict.status(),
            CompanyLifecycleMutationStatusV1::Conflict
        );
        Ok(())
    }

    #[test]
    fn player_owned_company_lists_and_delists_like_npc() -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        let player_observation = market_observation(
            "player-market",
            "player",
            CompanyMarketOwnership::Player,
            CompanyMarketVisibility::Visible,
            "mining",
            1_000_000,
            1_000,
            2_000,
            "a".repeat(64),
            false,
        )?;
        engine.observe(
            &batch("player-day-1", 1, vec![player_observation.clone()])?,
            &policy,
        );
        let first = engine.all().into_iter().next().ok_or("company missing")?;
        assert_eq!(first.identity().faction_id(), "player");
        assert_eq!(first.identity().normalized_sector(), "mining");
        assert!(!first.listed());
        assert!(!first
            .blockers()
            .contains(&CompanyLifecycleBlockerV1::PlayerOwnedMarket));

        engine.observe(
            &batch("player-day-2", 2, vec![player_observation])?,
            &policy,
        );
        let listed = engine.all().into_iter().next().ok_or("company missing")?;
        assert!(listed.listed());

        let first_missing = engine.observe(&batch("player-missing-1", 3, Vec::new())?, &policy);
        assert_eq!(
            first_missing.events()[0].after_state().market_existence(),
            MarketExistence::MissingCandidate
        );
        let deletion_batch = CompanyObservationBatchV1::new(
            "scan-player-delete-1".to_owned(),
            "player-delete-1".to_owned(),
            1,
            4,
            CompanyScanStatus::Complete,
            true,
            true,
            1,
            "b".repeat(64),
            Vec::new(),
            vec!["player-market".to_owned()],
        )?;
        let delisted = engine.observe(&deletion_batch, &policy);
        let state = delisted.events()[0].after_state();
        assert_eq!(
            state.market_existence(),
            MarketExistence::TombstoneConfirmed
        );
        assert_eq!(
            state.instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        assert!(!state.listed());
        Ok(())
    }

    #[test]
    fn excludes_non_public_markets_and_resolves_ownership_after_stable_scans(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        let excluded = batch(
            "excluded",
            1,
            vec![
                market_observation(
                    "hidden-market",
                    "hegemony",
                    CompanyMarketOwnership::Npc,
                    CompanyMarketVisibility::Hidden,
                    "heavy_industry",
                    800_000,
                    1_000,
                    2_000,
                    "b".repeat(64),
                    false,
                )?,
                market_observation(
                    "story-market",
                    "hegemony",
                    CompanyMarketOwnership::Npc,
                    CompanyMarketVisibility::Story,
                    "heavy_industry",
                    800_000,
                    1_000,
                    2_000,
                    "c".repeat(64),
                    false,
                )?,
            ],
        )?;
        let excluded_result = engine.observe(&excluded, &policy);
        assert_eq!(
            excluded_result.status(),
            CompanyLifecycleMutationStatusV1::Applied
        );
        assert!(engine.all().is_empty());

        engine.observe(&batch("day-1", 2, vec![observation("market-a")?])?, &policy);
        engine.observe(&batch("day-2", 3, vec![observation("market-a")?])?, &policy);
        let listed = engine.all().into_iter().next().ok_or("company missing")?;
        assert!(listed.listed());
        let review = engine.observe(
            &batch(
                "day-3",
                4,
                vec![market_observation(
                    "market-a",
                    "pirates",
                    CompanyMarketOwnership::Npc,
                    CompanyMarketVisibility::Visible,
                    "heavy_industry",
                    800_000,
                    1_000,
                    2_000,
                    "a".repeat(64),
                    false,
                )?],
            )?,
            &policy,
        );
        assert_eq!(review.events().len(), 1);
        assert_eq!(
            review.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::OwnershipReviewStarted
        );
        let review_state = review.events()[0].after_state().clone();
        assert_eq!(review_state.ownership_review(), OwnershipReview::Review);
        assert!(!review_state.listed());
        assert_eq!(review_state.consecutive_ownership_stable_scans(), 1);
        let company_id = review_state.identity().company_id().to_owned();
        let pending = engine.resolve_ownership(
            &company_id,
            4,
            &"d".repeat(64),
            "resolve-too-early",
            &policy,
        );
        assert_eq!(pending.status(), CompanyLifecycleMutationStatusV1::Rejected);
        let stable = engine.observe(
            &batch(
                "day-4",
                5,
                vec![market_observation(
                    "market-a",
                    "pirates",
                    CompanyMarketOwnership::Npc,
                    CompanyMarketVisibility::Visible,
                    "heavy_industry",
                    800_000,
                    1_000,
                    2_000,
                    "a".repeat(64),
                    false,
                )?],
            )?,
            &policy,
        );
        assert_eq!(
            stable.events()[0]
                .after_state()
                .consecutive_ownership_stable_scans(),
            2
        );
        let resolved = stable.events()[0].after_state();
        assert_eq!(resolved.ownership_review(), OwnershipReview::Resolved);
        assert!(resolved.listed());
        assert_eq!(
            stable.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::OwnershipReviewResolved
        );
        assert_eq!(resolved.identity().company_id(), company_id);
        assert!(!resolved
            .blockers()
            .contains(&CompanyLifecycleBlockerV1::OwnershipReview));
        Ok(())
    }

    #[test]
    fn legacy_player_review_state_relists_on_next_complete_scan(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let player_observation = market_observation(
            "player-market",
            "player",
            CompanyMarketOwnership::Player,
            CompanyMarketVisibility::Visible,
            "mining",
            1_000_000,
            500_000,
            500_000,
            "d".repeat(64),
            false,
        )?;
        let mut bootstrap = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        bootstrap.observe(
            &batch("legacy-player-seed", 120, vec![player_observation.clone()])?,
            &policy,
        );
        let seed = bootstrap
            .all()
            .into_iter()
            .next()
            .ok_or("company missing")?;
        let legacy = CompanyLifecycleStateV1::new(
            seed.identity().clone(),
            MarketExistence::Present,
            ObservationQuality::Valid,
            HistoryMaturity::Mature,
            OwnershipReview::Review,
            InstrumentLifecycle::Active,
            false,
            seed.lifecycle_version(),
            policy.mature_history_min_valid_scans,
            50,
            0,
            50,
            50,
            0,
            120,
            seed.last_source_observation_hash().map(str::to_owned),
            seed.market_fingerprint_set_hash().to_owned(),
            seed.ownership_evidence_hash().to_owned(),
            seed.coverage(),
            seed.economic_flow_proxy(),
            seed.asset_proxy(),
            seed.covered_market_ids().to_vec(),
            seed.market_observations().to_vec(),
            Vec::new(),
            vec![
                CompanyLifecycleBlockerV1::PlayerOwnedMarket,
                CompanyLifecycleBlockerV1::OwnershipReview,
                CompanyLifecycleBlockerV1::HistoryNotMature,
            ],
            seed.policy_hash().to_owned(),
        )?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![legacy], Vec::new(), Vec::new(), 1)?;
        let mut engine = CompanyLifecycleEngineV1::restore(snapshot, CompanyCatalogV1::empty())?;
        let result = engine.observe(
            &batch("legacy-player-next", 121, vec![player_observation])?,
            &policy,
        );
        assert_eq!(result.status(), CompanyLifecycleMutationStatusV1::Applied);
        let state = result.events()[0].after_state();
        assert_eq!(state.ownership_review(), OwnershipReview::Resolved);
        assert!(state.listed());
        assert!(state.blockers().is_empty());
        assert_eq!(
            result.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::OwnershipReviewResolved
        );
        Ok(())
    }

    #[test]
    fn legacy_player_owner_faction_upgrade_resolves_after_two_stable_scans(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let old_observation = CompanyMarketObservationV1::new(
            "player-market".to_owned(),
            "instance-player-market".to_owned(),
            "d".repeat(64),
            None,
            CompanyMarketOwnership::Player,
            CompanyMarketVisibility::Visible,
            "mining".to_owned(),
            true,
            RatePpm::from_unit_interval(1_000_000)?,
            500_000,
            500_000,
            true,
            true,
            1,
            false,
        )?;
        let identity = CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            "player".to_owned(),
            "mining".to_owned(),
            None,
            0,
            display_key(
                CompanyAggregationKindV1::FactionSectorConsortium,
                "player",
                "mining",
                "player-market",
            ),
        )?;
        let old_fingerprint =
            company_market_fingerprint_set_hash(std::slice::from_ref(&old_observation))?;
        let old_ownership =
            company_ownership_evidence_hash(std::slice::from_ref(&old_observation))?;
        let legacy = CompanyLifecycleStateV1::new(
            identity,
            MarketExistence::Present,
            ObservationQuality::Valid,
            HistoryMaturity::ColdStart,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            false,
            1,
            1,
            1,
            0,
            0,
            0,
            0,
            120,
            Some("b".repeat(64)),
            old_fingerprint,
            old_ownership,
            RatePpm::from_unit_interval(1_000_000)?,
            500_000,
            500_000,
            vec!["player-market".to_owned()],
            vec![old_observation],
            Vec::new(),
            vec![
                CompanyLifecycleBlockerV1::PlayerOwnedMarket,
                CompanyLifecycleBlockerV1::InsufficientCompleteWindow,
                CompanyLifecycleBlockerV1::HistoryNotMature,
            ],
            policy.policy_hash().to_owned(),
        )?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![legacy], Vec::new(), Vec::new(), 1)?;
        let mut engine = CompanyLifecycleEngineV1::restore(snapshot, CompanyCatalogV1::empty())?;
        let updated_observation = market_observation(
            "player-market",
            "player",
            CompanyMarketOwnership::Player,
            CompanyMarketVisibility::Visible,
            "mining",
            1_000_000,
            500_000,
            500_000,
            "d".repeat(64),
            false,
        )?;
        let review = engine.observe(
            &batch(
                "legacy-owner-faction-day-1",
                121,
                vec![updated_observation.clone()],
            )?,
            &policy,
        );
        let review_state = review.events()[0].after_state();
        assert_eq!(
            review.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::OwnershipReviewStarted
        );
        assert_eq!(review_state.ownership_review(), OwnershipReview::Review);
        assert!(!review_state.listed());
        assert_eq!(review_state.consecutive_ownership_stable_scans(), 1);
        let resolved = engine.observe(
            &batch("legacy-owner-faction-day-2", 122, vec![updated_observation])?,
            &policy,
        );
        let resolved_state = resolved.events()[0].after_state();
        assert_eq!(resolved_state.ownership_review(), OwnershipReview::Resolved);
        assert!(resolved_state.listed());
        assert!(resolved_state.blockers().is_empty());
        assert_eq!(
            resolved.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::OwnershipReviewResolved
        );
        Ok(())
    }

    #[test]
    fn environment_switch_resets_windows_and_batch_idempotency_is_exact(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        let first_batch = batch("day-1", 1, vec![observation("market-a")?])?;
        let first = engine.observe(&first_batch, &policy);
        let after_first = engine.all().into_iter().next().ok_or("company missing")?;
        assert_eq!(after_first.valid_observation_windows(), 1);
        let replay = engine.observe(&first_batch, &policy);
        assert_eq!(replay.status(), CompanyLifecycleMutationStatusV1::Replayed);
        assert_eq!(first.events(), replay.events());
        let mut conflicting = first_batch.clone();
        conflicting = CompanyObservationBatchV1::new(
            conflicting.scan_id().to_owned(),
            conflicting.idempotency_key().to_owned(),
            conflicting.capture_sequence(),
            conflicting.game_day(),
            conflicting.scan_status(),
            conflicting.adapter_enabled(),
            conflicting.baseline_ready(),
            conflicting.environment_generation() + 1,
            conflicting.source_observation_hash().to_owned(),
            conflicting.observations().to_vec(),
            conflicting.deletion_evidence_market_ids().to_vec(),
        )?;
        let conflict = engine.observe(&conflicting, &policy);
        assert_eq!(
            conflict.status(),
            CompanyLifecycleMutationStatusV1::Conflict
        );
        assert_eq!(engine.all(), vec![after_first.clone()]);
        let reset = engine.observe(
            &batch_with_environment("day-2", 2, 2, vec![observation("market-a")?])?,
            &policy,
        );
        assert_eq!(reset.status(), CompanyLifecycleMutationStatusV1::Applied);
        assert_eq!(
            reset.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::EnvironmentReset
        );
        assert_eq!(
            reset.events()[0].after_state().valid_observation_windows(),
            0
        );
        assert!(!reset.events()[0].after_state().listed());
        Ok(())
    }

    #[test]
    fn restored_incremental_lifecycle_hash_matches_future_snapshot(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(
            &batch_with_environment("hash-day-2", 2, 1, vec![observation("market-a")?])?,
            &policy,
        );
        let base = engine.capture_snapshot()?;
        assert_eq!(engine.lifecycle_state_hash()?, base.state_hash());

        let mut restored = CompanyLifecycleEngineV1::restore(base, CompanyCatalogV1::empty())?;
        restored.observe(
            &batch_with_environment("hash-day-10", 10, 1, vec![observation("market-a")?])?,
            &policy,
        );
        let after = restored.capture_snapshot()?;
        assert_eq!(restored.lifecycle_state_hash()?, after.state_hash());
        Ok(())
    }

    #[test]
    fn lifecycle_clone_shares_append_only_batch_root_and_event_history(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(
            &batch_with_environment("share-day-1", 1, 1, vec![observation("market-a")?])?,
            &policy,
        );
        let sample = engine
            .events
            .get(0)
            .cloned()
            .ok_or("first lifecycle event is missing")?;
        let mut events = EventStore::new();
        for _ in 0..300 {
            events.push(sample.clone());
        }
        let cloned_events = events.clone();
        let completed = events
            .completed
            .as_ref()
            .ok_or("event store did not complete a chunk")?;
        let cloned_completed = cloned_events
            .completed
            .as_ref()
            .ok_or("cloned event store lost its completed chunk")?;
        assert!(Arc::ptr_eq(completed, cloned_completed));
        assert!(events.tail.events.len() <= EventStore::CHUNK_EVENTS);
        assert_eq!(cloned_events.get(0), events.get(0));
        assert_eq!(cloned_events.get(299), events.get(299));

        for day in 2_u64..70_u64 {
            let batch = batch_with_environment(
                &format!("share-day-{day}"),
                day,
                1,
                vec![observation("market-a")?],
            )?;
            engine.observe(&batch, &policy);
        }
        let cloned = engine.clone();
        let last_event = engine.events.get(68).ok_or("last event is missing")?;
        let current_state = engine
            .states
            .values()
            .next()
            .ok_or("current state is missing")?;
        assert!(Arc::ptr_eq(&last_event.after_state, current_state));
        let cloned_event = cloned.events.get(68).ok_or("cloned event is missing")?;
        assert!(Arc::ptr_eq(
            &last_event.after_state,
            &cloned_event.after_state
        ));
        let root = engine
            .batches
            .root
            .as_ref()
            .ok_or("batch root is missing")?;
        let cloned_root = cloned
            .batches
            .root
            .as_ref()
            .ok_or("cloned batch root is missing")?;
        assert!(Arc::ptr_eq(root, cloned_root));
        let mut advanced = cloned;
        advanced.observe(
            &batch_with_environment("share-day-70", 70, 1, vec![observation("market-a")?])?,
            &policy,
        );
        assert_eq!(engine.batches.len(), 69);
        assert_eq!(advanced.batches.len(), 70);
        Ok(())
    }

    fn batch_with_environment(
        id: &str,
        day: u64,
        environment_generation: u64,
        observations: Vec<CompanyMarketObservationV1>,
    ) -> Result<CompanyObservationBatchV1, Box<dyn std::error::Error>> {
        Ok(CompanyObservationBatchV1::new(
            format!("scan-{id}"),
            id.to_owned(),
            1,
            day,
            CompanyScanStatus::Complete,
            true,
            true,
            environment_generation,
            "b".repeat(64),
            observations,
            Vec::new(),
        )?)
    }

    #[test]
    fn missing_tombstone_and_rebirth_advance_generation_once(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(&batch("day-1", 1, vec![observation("market-a")?])?, &policy);
        engine.observe(&batch("day-2", 2, vec![observation("market-a")?])?, &policy);
        let missing = batch("missing-1", 3, Vec::new())?;
        let deletion_batch = CompanyObservationBatchV1::new(
            "scan-delete-1".to_owned(),
            "delete-1".to_owned(),
            1,
            4,
            CompanyScanStatus::Complete,
            true,
            true,
            1,
            "b".repeat(64),
            Vec::new(),
            vec!["market-a".to_owned()],
        )?;
        let first_missing = engine.observe(&missing, &policy);
        assert_eq!(
            first_missing.events()[0].after_state().market_existence(),
            MarketExistence::MissingCandidate
        );
        let tombstone = engine.observe(&deletion_batch, &policy);
        assert_eq!(
            tombstone.events()[0].after_state().market_existence(),
            MarketExistence::TombstoneConfirmed
        );
        assert_eq!(
            tombstone.events()[0].after_state().instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        let rebirth_candidate = engine.observe(
            &batch("rebirth-1", 5, vec![observation("market-a")?])?,
            &policy,
        );
        assert_eq!(
            rebirth_candidate.events()[0]
                .after_state()
                .market_existence(),
            MarketExistence::RebirthCandidate
        );
        assert_eq!(
            rebirth_candidate.events()[0]
                .after_state()
                .identity()
                .generation(),
            0
        );
        let reborn = engine.observe(
            &batch("rebirth-2", 6, vec![observation("market-a")?])?,
            &policy,
        );
        assert_eq!(
            reborn.events()[0].after_state().market_existence(),
            MarketExistence::Present
        );
        assert_eq!(reborn.events()[0].after_state().identity().generation(), 1);
        Ok(())
    }

    #[test]
    fn settled_company_can_relist_as_a_new_generation_after_two_complete_scans(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        engine.observe(&batch("day-1", 1, vec![observation("market-a")?])?, &policy);
        engine.observe(&batch("day-2", 2, vec![observation("market-a")?])?, &policy);
        engine.observe(&batch("missing-1", 3, Vec::new())?, &policy);
        let deletion_batch = CompanyObservationBatchV1::new(
            "scan-delete-1".to_owned(),
            "delete-1".to_owned(),
            1,
            4,
            CompanyScanStatus::Complete,
            true,
            true,
            1,
            "b".repeat(64),
            Vec::new(),
            vec!["market-a".to_owned()],
        )?;
        engine.observe(&deletion_batch, &policy);
        let tombstone = engine.all().into_iter().next().ok_or("company missing")?;
        assert_eq!(
            tombstone.instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        let company_id = tombstone.identity().company_id().to_owned();
        let settled = engine.mark_settled(&company_id, 5, &"f".repeat(64), "settle-1", &policy);
        assert_eq!(settled.status(), CompanyLifecycleMutationStatusV1::Applied);
        assert_eq!(
            engine
                .find(&company_id)
                .ok_or("settled company missing")?
                .instrument_lifecycle(),
            InstrumentLifecycle::Settled
        );

        let revival = engine.observe(
            &batch("relist-1", 6, vec![observation("market-a")?])?,
            &policy,
        );
        let revival_state = revival.events()[0].after_state();
        assert_eq!(
            revival_state.instrument_lifecycle(),
            InstrumentLifecycle::Active
        );
        assert_eq!(revival_state.identity().generation(), 1);
        assert_eq!(revival_state.market_existence(), MarketExistence::Present);
        assert!(!revival_state.listed());
        assert!(revival_state
            .blockers()
            .contains(&CompanyLifecycleBlockerV1::HistoryNotMature));
        assert_eq!(revival_state.valid_observation_windows(), 1);
        assert_eq!(
            revival.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::MarketRebirthConfirmed
        );

        let relisted = engine.observe(
            &batch("relist-2", 7, vec![observation("market-a")?])?,
            &policy,
        );
        let relisted_state = relisted.events()[0].after_state();
        assert_eq!(
            relisted_state.instrument_lifecycle(),
            InstrumentLifecycle::Active
        );
        assert_eq!(relisted_state.identity().generation(), 1);
        assert!(relisted_state.listed());
        assert!(relisted_state.blockers().is_empty());
        assert_eq!(
            relisted.events()[0].reason_code(),
            CompanyLifecycleReasonCodeV1::CompanyListed
        );
        Ok(())
    }

    #[test]
    fn replacement_and_independent_split_policy_are_enforced(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let mut split_engine = CompanyLifecycleEngineV1::new(CompanyCatalogV1::empty());
        split_engine.observe(
            &batch("split-1", 1, vec![observation("market-a")?])?,
            &policy,
        );
        let split_state = split_engine
            .all()
            .into_iter()
            .next()
            .ok_or("company missing")?;
        assert_eq!(
            split_state.identity().aggregation_kind(),
            CompanyAggregationKindV1::IndependentMarketCompany
        );
        let replaced = split_engine.observe(
            &batch(
                "split-replaced",
                2,
                vec![observation_with_replacement("market-a", true)?],
            )?,
            &policy,
        );
        assert_eq!(
            replaced.events()[0].after_state().market_existence(),
            MarketExistence::Replaced
        );
        assert_eq!(
            replaced.events()[0].after_state().instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        Ok(())
    }

    #[test]
    fn catalog_identity_requires_exact_portable_derivation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let origin = CompanyCatalogOriginV1::new(
            "source".to_owned(),
            "hegemony".to_owned(),
            "industry".to_owned(),
            "profile-a".to_owned(),
        )?;
        let identity = CompanyIdentityV1::from_catalog(
            origin,
            "heavy_industry".to_owned(),
            0,
            "company.catalog".to_owned(),
        )?;
        let catalog = CompanyCatalogV1::of(vec![CompanyCatalogEntryV1::new(
            identity.company_id().to_owned(),
            "profile-a".to_owned(),
            "source".to_owned(),
            "hegemony".to_owned(),
            "industry".to_owned(),
            "天工集团".to_owned(),
            "Tiangong".to_owned(),
            "TG01".to_owned(),
            "builtin".to_owned(),
            "active".to_owned(),
        )?])?;
        let encoded = encode_company_catalog(&catalog)?;
        assert_eq!(decode_company_catalog(&encoded)?, catalog);
        let non_split_policy = policy_with_split(false)?;
        let mut engine = CompanyLifecycleEngineV1::new(catalog);
        engine.observe(
            &batch("catalog-day-1", 1, vec![observation("market-a")?])?,
            &non_split_policy,
        );
        let state = engine.all().into_iter().next().ok_or("company missing")?;
        assert_eq!(
            state.identity().aggregation_kind(),
            CompanyAggregationKindV1::CatalogPortableCompany
        );
        assert_eq!(state.identity().company_id(), identity.company_id());
        Ok(())
    }
}
