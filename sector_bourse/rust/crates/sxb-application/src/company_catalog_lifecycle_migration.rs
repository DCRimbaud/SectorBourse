//! 公司目录身份迁移的 Rust 单源生命周期重写。
//!
//! 职责：按显式迁移计划重写公司身份，重建顶层及事件嵌入状态，重新计算事件、批次和快照，
//! 并返回旧/新公司、状态哈希和事件哈希的完整映射。
//! 边界：只处理不可变生命周期快照和迁移计划，不访问运行时、存档、游戏 API 或 UI。
//! 失败语义：计划缺项/多项、重复项、目录缺项、身份闭包失败、哈希链或容量越界均拒绝，不返回部分结果。

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_corporate::{
    CompanyCatalogOriginV1, CompanyIdentityV1, CompanyLifecycleBatchRecordV1,
    CompanyLifecycleEventV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
};

use crate::company_category::resolve_company_category;

const MAX_COMPANY_ID_LENGTH: usize = 128;
const MAX_EQUITY_COMPANY_ID_CHARACTERS: usize = 61;

/// 单个旧公司身份的目录迁移判定。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyCatalogLifecycleMigrationStatusV1 {
    /// 旧财团公司映射到目录可移植公司。
    Mapped,
    /// 独立市场公司保持原身份。
    IndependentMarketUnchanged,
    /// 已是目录公司并保持原身份。
    AlreadyCatalogBacked,
    /// 目录缺少可用条目，迁移必须拒绝。
    CatalogEntryMissing,
}

/// 目录迁移计划中的目标来源与可移植公司编号。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogLifecycleAliasV1 {
    /// 目录派生并验证后的可移植公司编号。
    pub portable_company_id: String,
    /// 来源 Mod 稳定标识。
    pub source_mod_id: String,
    /// 目录条目所属势力。
    pub faction_id: String,
    /// 目录宽口径商品类别。
    pub category_id: String,
    /// 公司画像稳定标识。
    pub profile_id: String,
}

/// 单个旧公司身份的迁移计划项。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogLifecyclePlanItemV1 {
    /// 迁移前的公司稳定编号。
    pub legacy_company_id: String,
    /// 迁移判定。
    pub status: CompanyCatalogLifecycleMigrationStatusV1,
    /// 仅 `Mapped` 状态携带的目录别名来源。
    pub alias: Option<CompanyCatalogLifecycleAliasV1>,
    /// 旧公司对应的股票工具编号。
    pub legacy_instrument_id: String,
    /// 目标公司对应的股票工具编号。
    pub target_instrument_id: String,
}

/// 公司生命周期目录迁移的完整计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogLifecyclePlanV1 {
    /// 全部待处理公司；顺序不参与语义，但重复编号必须拒绝。
    pub items: Vec<CompanyCatalogLifecyclePlanItemV1>,
}

/// 公司生命周期迁移失败的稳定原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyCatalogLifecycleMigrationErrorCodeV1 {
    /// 计数超过 Java 有符号整数范围。
    Capacity,
    /// 迁移计划缺失、重复或与快照不闭合。
    Plan,
    /// 目录别名、公司身份或股票工具编号不闭合。
    Identity,
    /// 重建状态、事件、批次或快照失败。
    Snapshot,
    /// 生成的旧/新映射违反唯一性或链式规则。
    Mapping,
}

impl CompanyCatalogLifecycleMigrationErrorCodeV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::Capacity => "SXB-COMPANY-MIGRATION-CAPACITY",
            Self::Plan => "SXB-COMPANY-MIGRATION-PLAN",
            Self::Identity => "SXB-COMPANY-MIGRATION-IDENTITY",
            Self::Snapshot => "SXB-COMPANY-MIGRATION-SNAPSHOT",
            Self::Mapping => "SXB-COMPANY-MIGRATION-MAPPING",
        }
    }
}

/// 公司生命周期迁移失败及诊断。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogLifecycleMigrationErrorV1 {
    code: CompanyCatalogLifecycleMigrationErrorCodeV1,
    diagnostic: String,
}

impl CompanyCatalogLifecycleMigrationErrorV1 {
    fn new(
        code: CompanyCatalogLifecycleMigrationErrorCodeV1,
        diagnostic: impl Into<String>,
    ) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回失败分类。
    #[must_use]
    pub const fn code(&self) -> CompanyCatalogLifecycleMigrationErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for CompanyCatalogLifecycleMigrationErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl Error for CompanyCatalogLifecycleMigrationErrorV1 {}

/// 公司生命周期迁移后的新快照与跨 owner 重绑定索引。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogLifecycleMigrationResultV1 {
    snapshot: CompanyLifecycleSnapshotV1,
    state_hashes_by_legacy_hash: BTreeMap<String, String>,
    company_ids_by_legacy_id: BTreeMap<String, String>,
    event_hashes_by_legacy_hash: BTreeMap<String, String>,
    changed_companies: u32,
    changed_states: u32,
}

impl CompanyCatalogLifecycleMigrationResultV1 {
    /// 返回重建后的完整不可变生命周期快照。
    #[must_use]
    pub const fn snapshot(&self) -> &CompanyLifecycleSnapshotV1 {
        &self.snapshot
    }

    /// 返回旧状态哈希到新状态哈希的完整映射。
    #[must_use]
    pub const fn state_hashes_by_legacy_hash(&self) -> &BTreeMap<String, String> {
        &self.state_hashes_by_legacy_hash
    }

    /// 返回旧公司编号到新公司编号的完整映射。
    #[must_use]
    pub const fn company_ids_by_legacy_id(&self) -> &BTreeMap<String, String> {
        &self.company_ids_by_legacy_id
    }

    /// 返回旧事件哈希到新事件哈希的完整映射。
    #[must_use]
    pub const fn event_hashes_by_legacy_hash(&self) -> &BTreeMap<String, String> {
        &self.event_hashes_by_legacy_hash
    }

    /// 返回公司编号实际发生变化的顶层状态数。
    #[must_use]
    pub const fn changed_companies(&self) -> u32 {
        self.changed_companies
    }

    /// 返回顶层状态发生重写的数量。
    #[must_use]
    pub const fn changed_states(&self) -> u32 {
        self.changed_states
    }
}

/// 按迁移计划重写公司生命周期快照、嵌入状态和派生哈希。
pub fn migrate_company_catalog_lifecycle(
    source: &CompanyLifecycleSnapshotV1,
    plan: &CompanyCatalogLifecyclePlanV1,
) -> Result<CompanyCatalogLifecycleMigrationResultV1, CompanyCatalogLifecycleMigrationErrorV1> {
    if plan
        .items
        .iter()
        .any(|item| item.status == CompanyCatalogLifecycleMigrationStatusV1::CatalogEntryMissing)
    {
        return Err(plan_error(
            "company migration plan contains a missing catalog entry",
        ));
    }
    let items = validate_exact_plan(source, plan)?;
    let mut state_hashes = BTreeMap::new();
    let mut states_by_old_hash = BTreeMap::new();
    let mut company_ids = BTreeMap::new();
    let mut states = Vec::with_capacity(source.states().len());
    let mut changed_companies = 0_u32;
    let mut changed_states = 0_u32;

    for state in source.states() {
        let item = items
            .get(state.identity().company_id())
            .copied()
            .ok_or_else(|| plan_error("company state is missing from migration plan"))?;
        let (migrated, reused_source) =
            migrate_state(state, item, &mut state_hashes, &mut states_by_old_hash)?;
        let legacy_company_id = state.identity().company_id().to_owned();
        let migrated_company_id = migrated.identity().company_id().to_owned();
        if migrated_company_id != legacy_company_id {
            changed_companies = checked_increment(changed_companies, "changedCompanies")?;
        }
        if !reused_source {
            changed_states = checked_increment(changed_states, "changedStates")?;
        }
        if company_ids
            .insert(legacy_company_id, migrated_company_id)
            .is_some()
        {
            return Err(plan_error("migration plan contains a duplicate company"));
        }
        states.push(migrated);
    }

    let mut events = Vec::with_capacity(source.events().len());
    let mut events_by_id = BTreeMap::new();
    let mut event_hashes = BTreeMap::new();
    for event in source.events() {
        let item = items
            .get(event.company_id())
            .copied()
            .ok_or_else(|| plan_error("lifecycle event company is missing from migration plan"))?;
        let before_state = event
            .before_state()
            .map(|state| migrate_state(state, item, &mut state_hashes, &mut states_by_old_hash))
            .transpose()?
            .map(|(state, _)| state);
        let (after_state, _) = migrate_state(
            event.after_state(),
            item,
            &mut state_hashes,
            &mut states_by_old_hash,
        )?;
        let migrated_company_id = company_ids
            .get(event.company_id())
            .cloned()
            .ok_or_else(|| plan_error("lifecycle event company has no migrated state"))?;
        let migrated = CompanyLifecycleEventV1::new(
            event.event_id().to_owned(),
            event.idempotency_key().to_owned(),
            migrated_company_id,
            before_state,
            after_state,
            event.game_day(),
            event.source_observation_hash().to_owned(),
            event.reason_code(),
            event.policy_hash().to_owned(),
        )
        .map_err(snapshot_error)?;
        event_hashes.insert(
            event.event_hash().to_owned(),
            migrated.event_hash().to_owned(),
        );
        if events_by_id
            .insert(migrated.event_id().to_owned(), migrated.clone())
            .is_some()
        {
            return Err(plan_error("duplicate migrated lifecycle event identity"));
        }
        events.push(migrated);
    }

    let mut batches = Vec::with_capacity(source.batches().len());
    for record in source.batches() {
        let mut record_events = Vec::with_capacity(record.events().len());
        for event in record.events() {
            let migrated = events_by_id
                .get(event.event_id())
                .cloned()
                .ok_or_else(|| plan_error("lifecycle batch record references an unknown event"))?;
            record_events.push(migrated);
        }
        batches.push(
            CompanyLifecycleBatchRecordV1::new(
                record.batch().clone(),
                record.policy_hash().to_owned(),
                record_events,
            )
            .map_err(snapshot_error)?,
        );
    }

    let migrated_snapshot =
        CompanyLifecycleSnapshotV1::new(states, events, batches, source.environment_generation())
            .map_err(snapshot_error)?;
    validate_identifier_map(&company_ids, "companyIdsByLegacyId")?;
    validate_sha256_map(&state_hashes, "stateHashesByLegacyHash")?;
    validate_sha256_map(&event_hashes, "eventHashesByLegacyHash")?;

    Ok(CompanyCatalogLifecycleMigrationResultV1 {
        snapshot: migrated_snapshot,
        state_hashes_by_legacy_hash: state_hashes,
        company_ids_by_legacy_id: company_ids,
        event_hashes_by_legacy_hash: event_hashes,
        changed_companies,
        changed_states,
    })
}

fn validate_exact_plan<'a>(
    source: &CompanyLifecycleSnapshotV1,
    plan: &'a CompanyCatalogLifecyclePlanV1,
) -> Result<
    BTreeMap<&'a str, &'a CompanyCatalogLifecyclePlanItemV1>,
    CompanyCatalogLifecycleMigrationErrorV1,
> {
    let mut by_company = BTreeMap::new();
    for item in &plan.items {
        if by_company
            .insert(item.legacy_company_id.as_str(), item)
            .is_some()
        {
            return Err(plan_error("migration plan contains a duplicate company"));
        }
    }
    if by_company.len() != source.states().len() {
        return Err(plan_error(
            "migration plan company set differs from snapshot",
        ));
    }
    for state in source.states() {
        let item = by_company
            .get(state.identity().company_id())
            .copied()
            .ok_or_else(|| plan_error("migration plan is missing a snapshot company"))?;
        validate_item(state.identity(), item)?;
    }
    Ok(by_company)
}

fn validate_item(
    identity: &CompanyIdentityV1,
    item: &CompanyCatalogLifecyclePlanItemV1,
) -> Result<(), CompanyCatalogLifecycleMigrationErrorV1> {
    let legacy_instrument = equity_instrument_id(identity.company_id())?;
    if legacy_instrument != item.legacy_instrument_id {
        return Err(plan_error(
            "migration plan legacy instrument does not match company",
        ));
    }
    if item.status == CompanyCatalogLifecycleMigrationStatusV1::Mapped {
        let alias = item
            .alias
            .as_ref()
            .ok_or_else(|| plan_error("mapped migration item must carry a catalog alias"))?;
        if !identity
            .faction_id()
            .eq_ignore_ascii_case(&alias.faction_id)
        {
            return Err(identity_error(
                "migration plan catalog alias faction does not match company",
            ));
        }
        let category = resolve_company_category(identity.normalized_sector())
            .map_err(|_| identity_error("migration plan company sector is empty"))?;
        if !category.eq_ignore_ascii_case(&alias.category_id) {
            return Err(identity_error(
                "migration plan catalog alias category does not match company",
            ));
        }
        let migrated = migrate_identity(identity, item)?;
        if migrated.company_id() != alias.portable_company_id {
            return Err(identity_error(
                "migration plan portable target does not close",
            ));
        }
        if equity_instrument_id(migrated.company_id())? != item.target_instrument_id {
            return Err(identity_error(
                "migration plan portable target does not close",
            ));
        }
    } else {
        if item.alias.is_some() {
            return Err(plan_error(
                "unchanged migration item cannot carry a catalog alias",
            ));
        }
        if item.legacy_instrument_id != item.target_instrument_id {
            return Err(plan_error(
                "unchanged migration item cannot remap instrument",
            ));
        }
    }
    Ok(())
}

fn migrate_state(
    state: &CompanyLifecycleStateV1,
    item: &CompanyCatalogLifecyclePlanItemV1,
    state_hashes: &mut BTreeMap<String, String>,
    states_by_old_hash: &mut BTreeMap<String, CompanyLifecycleStateV1>,
) -> Result<(CompanyLifecycleStateV1, bool), CompanyCatalogLifecycleMigrationErrorV1> {
    if let Some(cached) = states_by_old_hash.get(state.state_hash()) {
        return Ok((cached.clone(), false));
    }
    let (migrated, reused_source) = if item.alias.is_none() {
        (state.clone(), true)
    } else {
        let identity = migrate_identity(state.identity(), item)?;
        (rekey_state(state, identity)?, false)
    };
    states_by_old_hash.insert(state.state_hash().to_owned(), migrated.clone());
    state_hashes.insert(
        state.state_hash().to_owned(),
        migrated.state_hash().to_owned(),
    );
    Ok((migrated, reused_source))
}

fn migrate_identity(
    identity: &CompanyIdentityV1,
    item: &CompanyCatalogLifecyclePlanItemV1,
) -> Result<CompanyIdentityV1, CompanyCatalogLifecycleMigrationErrorV1> {
    let Some(alias) = item.alias.as_ref() else {
        return Ok(identity.clone());
    };
    let origin = CompanyCatalogOriginV1::new(
        alias.source_mod_id.clone(),
        alias.faction_id.clone(),
        alias.category_id.clone(),
        alias.profile_id.clone(),
    )
    .map_err(|error| identity_error(error.to_string()))?;
    CompanyIdentityV1::from_catalog(
        origin,
        identity.normalized_sector().to_owned(),
        identity.generation(),
        identity.display_name_key().to_owned(),
    )
    .map_err(|error| identity_error(error.to_string()))
}

fn rekey_state(
    state: &CompanyLifecycleStateV1,
    identity: CompanyIdentityV1,
) -> Result<CompanyLifecycleStateV1, CompanyCatalogLifecycleMigrationErrorV1> {
    CompanyLifecycleStateV1::new(
        identity,
        state.market_existence(),
        state.observation_quality(),
        state.history_maturity(),
        state.ownership_review(),
        state.instrument_lifecycle(),
        state.listed(),
        state.lifecycle_version(),
        state.valid_observation_windows(),
        state.consecutive_complete_present_scans(),
        state.consecutive_complete_missing_scans(),
        state.consecutive_rebirth_scans(),
        state.consecutive_ownership_stable_scans(),
        state.consecutive_below_delist_scans(),
        state.last_valid_observation_game_day(),
        state.last_source_observation_hash().map(str::to_owned),
        state.market_fingerprint_set_hash().to_owned(),
        state.ownership_evidence_hash().to_owned(),
        state.coverage(),
        state.economic_flow_proxy(),
        state.asset_proxy(),
        state.covered_market_ids().to_vec(),
        state.market_observations().to_vec(),
        state.missing_market_ids().to_vec(),
        state.blockers().to_vec(),
        state.policy_hash().to_owned(),
    )
    .map_err(snapshot_error)
}

fn equity_instrument_id(
    company_id: &str,
) -> Result<String, CompanyCatalogLifecycleMigrationErrorV1> {
    if company_id.is_empty() || !company_id.bytes().all(|byte| (0x21..=0x7e).contains(&byte)) {
        return Err(identity_error(
            "companyId must be visible ASCII without spaces",
        ));
    }
    let end = company_id.len().min(MAX_EQUITY_COMPANY_ID_CHARACTERS);
    Ok(format!("eq.{}", &company_id[..end]))
}

fn validate_identifier_map(
    values: &BTreeMap<String, String>,
    field: &'static str,
) -> Result<(), CompanyCatalogLifecycleMigrationErrorV1> {
    validate_map(values, field, false)
}

fn validate_sha256_map(
    values: &BTreeMap<String, String>,
    field: &'static str,
) -> Result<(), CompanyCatalogLifecycleMigrationErrorV1> {
    validate_map(values, field, true)
}

fn validate_map(
    values: &BTreeMap<String, String>,
    field: &'static str,
    sha256: bool,
) -> Result<(), CompanyCatalogLifecycleMigrationErrorV1> {
    let mut targets = BTreeMap::new();
    for (legacy, target) in values {
        if sha256 {
            require_sha256(legacy, field)?;
            require_sha256(target, field)?;
        } else {
            require_identifier(legacy, field)?;
            require_identifier(target, field)?;
        }
        if targets.insert(target.as_str(), legacy.as_str()).is_some() {
            return Err(mapping_error(format!(
                "{field} contains duplicate migration targets"
            )));
        }
        if let Some(next) = values.get(target) {
            if next != target {
                return Err(mapping_error(format!(
                    "{field} contains a chained migration mapping"
                )));
            }
        }
    }
    Ok(())
}

fn require_identifier(
    value: &str,
    field: &'static str,
) -> Result<(), CompanyCatalogLifecycleMigrationErrorV1> {
    if value.is_empty()
        || value.len() > MAX_COMPANY_ID_LENGTH
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(mapping_error(format!(
            "{field} contains an invalid identifier"
        )));
    }
    Ok(())
}

fn require_sha256(
    value: &str,
    field: &'static str,
) -> Result<(), CompanyCatalogLifecycleMigrationErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(mapping_error(format!(
            "{field} contains an invalid SHA-256"
        )));
    }
    Ok(())
}

fn checked_increment(
    value: u32,
    field: &'static str,
) -> Result<u32, CompanyCatalogLifecycleMigrationErrorV1> {
    value
        .checked_add(1)
        .filter(|next| *next <= i32::MAX as u32)
        .ok_or_else(|| {
            CompanyCatalogLifecycleMigrationErrorV1::new(
                CompanyCatalogLifecycleMigrationErrorCodeV1::Capacity,
                format!("{field} exceeds the Java signed-int range"),
            )
        })
}

fn plan_error(diagnostic: impl Into<String>) -> CompanyCatalogLifecycleMigrationErrorV1 {
    CompanyCatalogLifecycleMigrationErrorV1::new(
        CompanyCatalogLifecycleMigrationErrorCodeV1::Plan,
        diagnostic,
    )
}

fn identity_error(diagnostic: impl Into<String>) -> CompanyCatalogLifecycleMigrationErrorV1 {
    CompanyCatalogLifecycleMigrationErrorV1::new(
        CompanyCatalogLifecycleMigrationErrorCodeV1::Identity,
        diagnostic,
    )
}

fn snapshot_error(failure: impl Display) -> CompanyCatalogLifecycleMigrationErrorV1 {
    CompanyCatalogLifecycleMigrationErrorV1::new(
        CompanyCatalogLifecycleMigrationErrorCodeV1::Snapshot,
        failure.to_string(),
    )
}

fn mapping_error(diagnostic: impl Into<String>) -> CompanyCatalogLifecycleMigrationErrorV1 {
    CompanyCatalogLifecycleMigrationErrorV1::new(
        CompanyCatalogLifecycleMigrationErrorCodeV1::Mapping,
        diagnostic,
    )
}

#[cfg(test)]
mod tests {
    use super::{
        migrate_company_catalog_lifecycle, CompanyCatalogLifecycleAliasV1,
        CompanyCatalogLifecycleMigrationErrorCodeV1, CompanyCatalogLifecycleMigrationStatusV1,
        CompanyCatalogLifecyclePlanItemV1, CompanyCatalogLifecyclePlanV1,
    };
    use sxb_corporate::{
        decode_company_lifecycle_snapshot, encode_company_lifecycle_snapshot, CompanyError,
        CompanyLifecycleEventV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
    };

    const SOURCE_JSON: &str =
        include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
    const LEGACY_COMPANY_ID: &str =
        "00ec0ff6d6cf8a13a85a14bdd0b39721c309deec66dd48cfc11d08a237057668";
    const LEGACY_STATE_HASH: &str =
        "ba936d1910d711c345d74e2267eb0f4543c0119a41d3eb2b83c2ec8ea9e3188b";
    const LEGACY_EVENT_HASH: &str =
        "62d444129fd8d3c6dc1cc528952d6b4f9a32530c09f513369579b09b69d1ceb0";
    const PORTABLE_COMPANY_ID: &str =
        "company.v1.e69c9ecf676f5f9d3570b647b22f60264472b85628cc0b7c9d6adf5b6734d26d";
    const PORTABLE_STATE_HASH: &str =
        "5c9c9c386fa599dd85c09b5605cfd4d833be92fd8a98ce4d594ee41612a52844";
    const PORTABLE_EVENT_HASH: &str =
        "ff5f3dcbde375295e30b1779f348c1979c78d6225830b7a5744657239f1fc51f";
    const PORTABLE_RECORD_HASH: &str =
        "13a34a3901e36f9976a551ddf8b509925e34b435a95bf82aeb48dc85d0e31ee6";
    // V2 快照哈希使用事件链/批次集合摘要；迁移仍保持逐状态和逐事件哈希不变。
    const PORTABLE_SNAPSHOT_HASH: &str =
        "7860af2a2082f729dc2cc72ebaa3119f47f54e94272cf98bf21b3145b31896cf";
    const LEGACY_INSTRUMENT_ID: &str =
        "eq.00ec0ff6d6cf8a13a85a14bdd0b39721c309deec66dd48cfc11d08a237057";
    const PORTABLE_INSTRUMENT_ID: &str =
        "eq.company.v1.e69c9ecf676f5f9d3570b647b22f60264472b85628cc0b7c9d";

    fn source() -> Result<CompanyLifecycleSnapshotV1, CompanyError> {
        decode_company_lifecycle_snapshot(SOURCE_JSON.trim_end_matches(['\r', '\n']))
    }

    fn mapped_plan() -> CompanyCatalogLifecyclePlanV1 {
        CompanyCatalogLifecyclePlanV1 {
            items: vec![CompanyCatalogLifecyclePlanItemV1 {
                legacy_company_id: LEGACY_COMPANY_ID.to_owned(),
                status: CompanyCatalogLifecycleMigrationStatusV1::Mapped,
                alias: Some(CompanyCatalogLifecycleAliasV1 {
                    portable_company_id: PORTABLE_COMPANY_ID.to_owned(),
                    source_mod_id: "vanilla".to_owned(),
                    faction_id: "hegemony".to_owned(),
                    category_id: "frontier".to_owned(),
                    profile_id: "company.hegemony.core_catalog".to_owned(),
                }),
                legacy_instrument_id: LEGACY_INSTRUMENT_ID.to_owned(),
                target_instrument_id: PORTABLE_INSTRUMENT_ID.to_owned(),
            }],
        }
    }

    #[test]
    fn mapped_migration_preserves_component_hashes_and_recomputes_v2_snapshot_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = source()?;
        let result = migrate_company_catalog_lifecycle(&source, &mapped_plan())?;
        let snapshot = result.snapshot();

        assert_eq!(result.changed_companies(), 1);
        assert_eq!(result.changed_states(), 1);
        assert_eq!(
            result.state_hashes_by_legacy_hash().get(LEGACY_STATE_HASH),
            Some(&PORTABLE_STATE_HASH.to_owned())
        );
        assert_eq!(
            result.company_ids_by_legacy_id().get(LEGACY_COMPANY_ID),
            Some(&PORTABLE_COMPANY_ID.to_owned())
        );
        assert_eq!(
            result.event_hashes_by_legacy_hash().get(LEGACY_EVENT_HASH),
            Some(&PORTABLE_EVENT_HASH.to_owned())
        );
        assert_eq!(snapshot.state_hash(), PORTABLE_SNAPSHOT_HASH);
        assert_eq!(
            snapshot.states()[0].identity().company_id(),
            PORTABLE_COMPANY_ID
        );
        assert_eq!(snapshot.states()[0].state_hash(), PORTABLE_STATE_HASH);
        assert_eq!(
            snapshot.states()[0]
                .identity()
                .catalog_origin()
                .map(|origin| origin.profile_id()),
            Some("company.hegemony.core_catalog")
        );
        assert_eq!(snapshot.events()[0].company_id(), PORTABLE_COMPANY_ID);
        assert_eq!(
            snapshot.events()[0].after_state().identity().company_id(),
            PORTABLE_COMPANY_ID
        );
        assert_eq!(snapshot.events()[0].event_hash(), PORTABLE_EVENT_HASH);
        assert_eq!(snapshot.batches()[0].record_hash(), PORTABLE_RECORD_HASH);
        assert_eq!(
            snapshot.batches()[0].events()[0].event_hash(),
            PORTABLE_EVENT_HASH
        );
        let encoded = encode_company_lifecycle_snapshot(snapshot)?;
        assert_eq!(decode_company_lifecycle_snapshot(&encoded)?, *snapshot);
        assert_eq!(source.states()[0].state_hash(), LEGACY_STATE_HASH);
        Ok(())
    }

    #[test]
    fn embedded_state_migration_adds_distinct_hash_mapping_without_counting_it(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let base = source()?;
        let after = base.states()[0].clone();
        let before = CompanyLifecycleStateV1::new(
            after.identity().clone(),
            after.market_existence(),
            after.observation_quality(),
            after.history_maturity(),
            after.ownership_review(),
            after.instrument_lifecycle(),
            after.listed(),
            after.lifecycle_version() + 1,
            after.valid_observation_windows(),
            after.consecutive_complete_present_scans(),
            after.consecutive_complete_missing_scans(),
            after.consecutive_rebirth_scans(),
            after.consecutive_ownership_stable_scans(),
            after.consecutive_below_delist_scans(),
            after.last_valid_observation_game_day(),
            after.last_source_observation_hash().map(str::to_owned),
            after.market_fingerprint_set_hash().to_owned(),
            after.ownership_evidence_hash().to_owned(),
            after.coverage(),
            after.economic_flow_proxy(),
            after.asset_proxy(),
            after.covered_market_ids().to_vec(),
            after.market_observations().to_vec(),
            after.missing_market_ids().to_vec(),
            after.blockers().to_vec(),
            after.policy_hash().to_owned(),
        )?;
        let event = CompanyLifecycleEventV1::new(
            "embedded-event".to_owned(),
            "embedded-event-key".to_owned(),
            LEGACY_COMPANY_ID.to_owned(),
            Some(before.clone()),
            after.clone(),
            7,
            "e".repeat(64),
            sxb_corporate::CompanyLifecycleReasonCodeV1::ObservationUpdated,
            after.policy_hash().to_owned(),
        )?;
        let snapshot =
            CompanyLifecycleSnapshotV1::new(vec![after], vec![event.clone()], Vec::new(), 1)?;
        let result = migrate_company_catalog_lifecycle(&snapshot, &mapped_plan())?;

        assert_eq!(result.changed_companies(), 1);
        assert_eq!(result.changed_states(), 1);
        assert_eq!(result.state_hashes_by_legacy_hash().len(), 2);
        assert_ne!(before.state_hash(), snapshot.states()[0].state_hash());
        assert_eq!(
            result
                .state_hashes_by_legacy_hash()
                .get(before.state_hash())
                .map(String::as_str),
            result.snapshot().events()[0]
                .before_state()
                .map(|state| state.state_hash())
        );
        assert_eq!(
            result.snapshot().events()[0]
                .after_state()
                .identity()
                .company_id(),
            PORTABLE_COMPANY_ID
        );
        assert_eq!(
            result.snapshot().events()[0]
                .before_state()
                .map(|state| state.lifecycle_version()),
            Some(2)
        );
        assert_eq!(
            result
                .event_hashes_by_legacy_hash()
                .get(event.event_hash())
                .map(String::as_str),
            Some(result.snapshot().events()[0].event_hash())
        );
        Ok(())
    }

    #[test]
    fn unchanged_migration_preserves_hashes_and_records_identity_maps(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let first = migrate_company_catalog_lifecycle(&source()?, &mapped_plan())?;
        let repeated_plan = CompanyCatalogLifecyclePlanV1 {
            items: vec![CompanyCatalogLifecyclePlanItemV1 {
                legacy_company_id: PORTABLE_COMPANY_ID.to_owned(),
                status: CompanyCatalogLifecycleMigrationStatusV1::AlreadyCatalogBacked,
                alias: None,
                legacy_instrument_id: PORTABLE_INSTRUMENT_ID.to_owned(),
                target_instrument_id: PORTABLE_INSTRUMENT_ID.to_owned(),
            }],
        };
        let repeated = migrate_company_catalog_lifecycle(first.snapshot(), &repeated_plan)?;

        assert!(std::ptr::eq(repeated.snapshot(), first.snapshot()) == false);
        assert_eq!(repeated.snapshot(), first.snapshot());
        assert_eq!(repeated.changed_companies(), 0);
        assert_eq!(repeated.changed_states(), 0);
        assert_eq!(
            repeated
                .company_ids_by_legacy_id()
                .get(PORTABLE_COMPANY_ID)
                .map(String::as_str),
            Some(PORTABLE_COMPANY_ID)
        );
        assert_eq!(
            repeated
                .state_hashes_by_legacy_hash()
                .get(PORTABLE_STATE_HASH)
                .map(String::as_str),
            Some(PORTABLE_STATE_HASH)
        );
        assert_eq!(
            repeated
                .event_hashes_by_legacy_hash()
                .get(PORTABLE_EVENT_HASH)
                .map(String::as_str),
            Some(PORTABLE_EVENT_HASH)
        );
        Ok(())
    }

    #[test]
    fn rejects_missing_duplicate_mismatched_and_unclosed_plans(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = source()?;

        let mut missing = mapped_plan();
        missing.items[0].status = CompanyCatalogLifecycleMigrationStatusV1::CatalogEntryMissing;
        missing.items[0].alias = None;
        assert_eq!(
            migrate_company_catalog_lifecycle(&source, &missing)
                .err()
                .map(|error| error.code()),
            Some(CompanyCatalogLifecycleMigrationErrorCodeV1::Plan)
        );

        let mut duplicate = mapped_plan();
        duplicate.items.push(duplicate.items[0].clone());
        assert_eq!(
            migrate_company_catalog_lifecycle(&source, &duplicate)
                .err()
                .map(|error| error.code()),
            Some(CompanyCatalogLifecycleMigrationErrorCodeV1::Plan)
        );

        let mut wrong_faction = mapped_plan();
        wrong_faction.items[0]
            .alias
            .as_mut()
            .expect("alias")
            .faction_id = "persean".to_owned();
        assert_eq!(
            migrate_company_catalog_lifecycle(&source, &wrong_faction)
                .err()
                .map(|error| error.code()),
            Some(CompanyCatalogLifecycleMigrationErrorCodeV1::Identity)
        );

        let mut wrong_target = mapped_plan();
        wrong_target.items[0].target_instrument_id = "eq.wrong".to_owned();
        assert_eq!(
            migrate_company_catalog_lifecycle(&source, &wrong_target)
                .err()
                .map(|error| error.code()),
            Some(CompanyCatalogLifecycleMigrationErrorCodeV1::Identity)
        );

        let empty = CompanyCatalogLifecyclePlanV1 { items: Vec::new() };
        assert_eq!(
            migrate_company_catalog_lifecycle(&source, &empty)
                .err()
                .map(|error| error.code()),
            Some(CompanyCatalogLifecycleMigrationErrorCodeV1::Plan)
        );
        Ok(())
    }
}
