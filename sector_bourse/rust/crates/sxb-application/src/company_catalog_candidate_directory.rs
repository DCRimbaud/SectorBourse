//! 公开公司目录候选投影。
//!
//! 职责：从目录条目与当前生命周期身份计算尚未被代表的公开候选，并保持稳定可见性、
//! 可移植身份校验和排序。边界：不创建市场、工具、订单、持仓或存档状态。

use sha2::{Digest, Sha256};
use std::collections::BTreeSet;

use crate::company_category::resolve_company_category;

const PORTABLE_ID_DOMAIN: &str = "sxb.company.identity.v1";
const VISIBLE_RUNTIME_STATES: [&str; 7] = [
    "PUBLIC",
    "ELIGIBLE_UNLISTED",
    "DORMANT",
    "CANDIDATE",
    "LISTING_REVIEW",
    "LISTING_APPROVED",
    "PENDING_LISTING",
];

/// 公司身份聚合形式。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyIdentityAggregationKindV1 {
    /// 势力-行业财团。
    FactionSectorConsortium,
    /// 独立市场公司。
    IndependentMarketCompany,
    /// 可移植目录公司。
    CatalogPortableCompany,
}

/// 目录公司来源字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogOriginV1 {
    /// 来源 Mod 稳定标识。
    pub source_mod_id: String,
    /// 目录条目所属势力。
    pub faction_id: String,
    /// 目录宽口径商品类别。
    pub category_id: String,
    /// 公司画像稳定标识。
    pub profile_id: String,
}

/// 用于候选过滤的公司身份投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCandidateIdentityV1 {
    /// 公司规范编号。
    pub company_id: String,
    /// 公司身份聚合形式。
    pub aggregation_kind: CompanyIdentityAggregationKindV1,
    /// 公司所属势力。
    pub faction_id: String,
    /// 规范化行业板块。
    pub normalized_sector: String,
    /// 可选独立市场绑定。
    pub independent_market_id: Option<String>,
    /// 可移植目录公司来源。
    pub catalog_origin: Option<CompanyCatalogOriginV1>,
}

/// 用于候选过滤的目录条目投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCandidateCatalogEntryV1 {
    /// 目录公司规范编号。
    pub company_id: String,
    /// 公司画像标识。
    pub profile_id: String,
    /// 来源 Mod 标识。
    pub source_mod_id: String,
    /// 所属势力标识。
    pub faction_id: String,
    /// 宽口径商品类别。
    pub category_id: String,
    /// 目录建议的运行时状态。
    pub runtime_state: String,
}

/// 候选投影输入错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyCatalogCandidateErrorV1 {
    /// 公司身份或目录映射不一致。
    InvalidIdentity,
    /// 板块无法解析为空。
    InvalidSector,
    /// 目录标识无效。
    InvalidCatalogEntry,
}

impl CompanyCatalogCandidateErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidIdentity => "SXB-CATALOG-CANDIDATE-IDENTITY",
            Self::InvalidSector => "SXB-CATALOG-CANDIDATE-SECTOR",
            Self::InvalidCatalogEntry => "SXB-CATALOG-CANDIDATE-ENTRY",
        }
    }
}

/// 返回尚未被当前生命周期身份代表的公开目录公司编号。
pub fn company_catalog_candidates(
    catalog: &[CompanyCandidateCatalogEntryV1],
    identities: &[CompanyCandidateIdentityV1],
) -> Result<Vec<String>, CompanyCatalogCandidateErrorV1> {
    if catalog.is_empty() {
        return Ok(Vec::new());
    }
    for entry in catalog {
        if entry.company_id.trim().is_empty()
            || entry.profile_id.trim().is_empty()
            || entry.source_mod_id.trim().is_empty()
            || entry.faction_id.trim().is_empty()
            || entry.category_id.trim().is_empty()
            || entry.runtime_state.trim().is_empty()
        {
            return Err(CompanyCatalogCandidateErrorV1::InvalidCatalogEntry);
        }
    }
    let mut represented = BTreeSet::new();
    for identity in identities {
        if let Some(company_id) = portable_company_id(identity, catalog)? {
            represented.insert(company_id);
        }
    }
    let mut selected = catalog
        .iter()
        .filter(|entry| {
            VISIBLE_RUNTIME_STATES.contains(&entry.runtime_state.to_uppercase().as_str())
                && !represented.contains(&entry.company_id)
        })
        .collect::<Vec<_>>();
    selected.sort_by(|left, right| {
        left.faction_id
            .to_lowercase()
            .cmp(&right.faction_id.to_lowercase())
            .then_with(|| {
                left.category_id
                    .to_lowercase()
                    .cmp(&right.category_id.to_lowercase())
            })
            .then_with(|| left.company_id.cmp(&right.company_id))
    });
    Ok(selected
        .into_iter()
        .map(|entry| entry.company_id.clone())
        .collect())
}

fn portable_company_id(
    identity: &CompanyCandidateIdentityV1,
    catalog: &[CompanyCandidateCatalogEntryV1],
) -> Result<Option<String>, CompanyCatalogCandidateErrorV1> {
    if identity.company_id.trim().is_empty()
        || identity.faction_id.trim().is_empty()
        || identity.normalized_sector.trim().is_empty()
    {
        return Err(CompanyCatalogCandidateErrorV1::InvalidIdentity);
    }
    if identity.aggregation_kind == CompanyIdentityAggregationKindV1::CatalogPortableCompany {
        let origin = identity
            .catalog_origin
            .as_ref()
            .ok_or(CompanyCatalogCandidateErrorV1::InvalidIdentity)?;
        if identity.independent_market_id.is_some() {
            return Err(CompanyCatalogCandidateErrorV1::InvalidIdentity);
        }
        let entry = catalog
            .iter()
            .find(|entry| entry.company_id == identity.company_id)
            .ok_or(CompanyCatalogCandidateErrorV1::InvalidIdentity)?;
        let derived = portable_company_id_derive(
            &entry.source_mod_id,
            &entry.faction_id,
            &entry.category_id,
            &entry.profile_id,
        )?;
        if entry.source_mod_id != origin.source_mod_id
            || entry.faction_id != origin.faction_id
            || entry.category_id != origin.category_id
            || entry.profile_id != origin.profile_id
            || derived != entry.company_id
            || !identity.faction_id.eq_ignore_ascii_case(&origin.faction_id)
            || !resolve_company_category(&identity.normalized_sector)
                .map_err(|_| CompanyCatalogCandidateErrorV1::InvalidSector)?
                .eq_ignore_ascii_case(&entry.category_id)
        {
            return Err(CompanyCatalogCandidateErrorV1::InvalidIdentity);
        }
        return Ok(Some(identity.company_id.clone()));
    }
    if identity.aggregation_kind != CompanyIdentityAggregationKindV1::FactionSectorConsortium
        || identity.independent_market_id.is_some()
    {
        return Ok(None);
    }
    let category = resolve_company_category(&identity.normalized_sector)
        .map_err(|_| CompanyCatalogCandidateErrorV1::InvalidSector)?;
    let entry = catalog.iter().find(|entry| {
        entry.faction_id.eq_ignore_ascii_case(&identity.faction_id)
            && entry.category_id.eq_ignore_ascii_case(&category)
    });
    let Some(entry) = entry else {
        return Ok(None);
    };
    let derived = portable_company_id_derive(
        &entry.source_mod_id,
        &entry.faction_id,
        &entry.category_id,
        &entry.profile_id,
    )?;
    if derived != entry.company_id {
        return Err(CompanyCatalogCandidateErrorV1::InvalidCatalogEntry);
    }
    Ok(Some(entry.company_id.clone()))
}

fn portable_company_id_derive(
    source_mod_id: &str,
    faction_id: &str,
    category_id: &str,
    profile_id: &str,
) -> Result<String, CompanyCatalogCandidateErrorV1> {
    let mut digest = Sha256::new();
    update_digest(&mut digest, PORTABLE_ID_DOMAIN);
    for value in [source_mod_id, faction_id, category_id, profile_id] {
        let checked = value.trim();
        if checked.is_empty()
            || checked.chars().count() > 256
            || checked.chars().any(char::is_control)
        {
            return Err(CompanyCatalogCandidateErrorV1::InvalidCatalogEntry);
        }
        update_digest(&mut digest, checked);
    }
    Ok(format!("company.v1.{}", lower_hex(&digest.finalize())))
}

fn update_digest(digest: &mut Sha256, value: &str) {
    let bytes = value.as_bytes();
    let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
    digest.update(length.to_be_bytes());
    digest.update(bytes);
}

fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut result = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        result.push(char::from(HEX[usize::from(byte >> 4)]));
        result.push(char::from(HEX[usize::from(byte & 0x0f)]));
    }
    result
}

#[cfg(test)]
mod tests {
    use super::{
        company_catalog_candidates, CompanyCandidateCatalogEntryV1, CompanyCandidateIdentityV1,
        CompanyCatalogOriginV1, CompanyIdentityAggregationKindV1,
    };

    fn entry(
        faction: &str,
        category: &str,
        profile: &str,
        state: &str,
    ) -> CompanyCandidateCatalogEntryV1 {
        let source = "vanilla";
        let company_id = super::portable_company_id_derive(source, faction, category, profile)
            .expect("portable id");
        CompanyCandidateCatalogEntryV1 {
            company_id,
            profile_id: profile.to_owned(),
            source_mod_id: source.to_owned(),
            faction_id: faction.to_owned(),
            category_id: category.to_owned(),
            runtime_state: state.to_owned(),
        }
    }

    #[test]
    fn filters_represented_entries_and_sorts_by_faction_category_company() {
        let represented = entry("hegemony", "industry", "represented", "PUBLIC");
        let eligible = entry("persean", "civil", "eligible", "ELIGIBLE_UNLISTED");
        let public = entry("hegemony", "frontier", "public", "PUBLIC");
        let dormant = entry("hegemony", "resources", "dormant", "DORMANT");
        let catalog = vec![
            represented.clone(),
            eligible.clone(),
            public.clone(),
            dormant.clone(),
        ];
        let identity = CompanyCandidateIdentityV1 {
            company_id: "legacy-represented".to_owned(),
            aggregation_kind: CompanyIdentityAggregationKindV1::FactionSectorConsortium,
            faction_id: "hegemony".to_owned(),
            normalized_sector: "heavy_industry".to_owned(),
            independent_market_id: None,
            catalog_origin: None,
        };
        let result = company_catalog_candidates(&catalog, &[identity]).expect("candidates");
        assert_eq!(
            result,
            vec![public.company_id, dormant.company_id, eligible.company_id]
        );
    }

    #[test]
    fn catalog_backed_identity_excludes_its_entry_and_empty_catalog_returns_empty() {
        let industry = entry("hegemony", "industry", "industry_group", "PUBLIC");
        let catalog = vec![industry.clone()];
        let identity = CompanyCandidateIdentityV1 {
            company_id: industry.company_id.clone(),
            aggregation_kind: CompanyIdentityAggregationKindV1::CatalogPortableCompany,
            faction_id: "hegemony".to_owned(),
            normalized_sector: "heavy_industry".to_owned(),
            independent_market_id: None,
            catalog_origin: Some(CompanyCatalogOriginV1 {
                source_mod_id: "vanilla".to_owned(),
                faction_id: "hegemony".to_owned(),
                category_id: "industry".to_owned(),
                profile_id: "industry_group".to_owned(),
            }),
        };
        assert!(company_catalog_candidates(&catalog, &[identity])
            .expect("candidate projection")
            .is_empty());
        assert!(company_catalog_candidates(&[], &[])
            .expect("empty")
            .is_empty());
    }
}
