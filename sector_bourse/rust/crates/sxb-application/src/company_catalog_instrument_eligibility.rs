//! 公司目录公开主体资格与稳定分组键投影。
//!
//! 职责：把同一势力下多个语义行业映射到唯一目录主体键，并在空目录旧存档中保留独立 legacy 键。
//! 边界：只读取不可变目录条目与公司身份，不修改公司、市场、持仓或价格。

use crate::company_category::resolve_company_category;
use sxb_corporate::company_catalog_sector_profile_id;

/// 用于公开主体资格投影的最小目录条目。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogEligibilityEntryV1 {
    /// 目录条目所属势力。
    pub faction_id: String,
    /// 目录宽口径商品类别。
    pub category_id: String,
    /// 目录画像身份；用于区分同一势力/宽类别下的具体语义行业公司。
    pub profile_id: String,
    /// 目录稳定公司编号。
    pub company_id: String,
}

/// 用于公开主体资格投影的最小公司身份。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogEligibilityIdentityV1 {
    /// 公司稳定编号。
    pub company_id: String,
    /// 公司所属势力。
    pub faction_id: String,
    /// 公司规范化语义行业。
    pub normalized_sector: String,
}

/// 公开主体资格投影的稳定拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyCatalogInstrumentEligibilityErrorV1 {
    /// 公司身份缺少必要标识或包含控制字符。
    InvalidIdentity,
    /// 目录条目缺少标识、包含控制字符或产生歧义。
    InvalidCatalogEntry,
    /// 公司语义行业为空。
    InvalidSector,
}

impl CompanyCatalogInstrumentEligibilityErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidIdentity => "SXB-CATALOG-ELIGIBILITY-IDENTITY",
            Self::InvalidCatalogEntry => "SXB-CATALOG-ELIGIBILITY-ENTRY",
            Self::InvalidSector => "SXB-CATALOG-ELIGIBILITY-SECTOR",
        }
    }
}

/// 计算同一公开公司主体键；非空目录缺少对应条目时返回 `None`。
pub fn company_catalog_public_group_key(
    catalog: &[CompanyCatalogEligibilityEntryV1],
    identity: &CompanyCatalogEligibilityIdentityV1,
) -> Result<Option<String>, CompanyCatalogInstrumentEligibilityErrorV1> {
    if !valid_identity_field(&identity.company_id)
        || !valid_identity_field(&identity.faction_id)
        || identity.normalized_sector.trim().is_empty()
        || identity.normalized_sector.chars().any(char::is_control)
    {
        return Err(CompanyCatalogInstrumentEligibilityErrorV1::InvalidIdentity);
    }
    for entry in catalog {
        if !valid_identity_field(&entry.faction_id)
            || !valid_identity_field(&entry.category_id)
            || !valid_identity_field(&entry.profile_id)
            || !valid_identity_field(&entry.company_id)
        {
            return Err(CompanyCatalogInstrumentEligibilityErrorV1::InvalidCatalogEntry);
        }
    }
    if catalog.is_empty() {
        return Ok(Some(format!("legacy:{}", identity.company_id)));
    }
    let category = resolve_company_category(&identity.normalized_sector)
        .map_err(|_| CompanyCatalogInstrumentEligibilityErrorV1::InvalidSector)?;
    let faction = identity.faction_id.trim().to_lowercase();
    let expected_profile =
        company_catalog_sector_profile_id(&identity.faction_id, &identity.normalized_sector);
    let exact = catalog.iter().find(|entry| {
        entry.faction_id.trim().to_lowercase() == faction
            && entry.category_id.trim().to_lowercase() == category
            && entry
                .profile_id
                .trim()
                .eq_ignore_ascii_case(&expected_profile)
    });
    let entry = if let Some(entry) = exact {
        entry
    } else {
        let mut fallback = catalog.iter().filter(|entry| {
            entry.faction_id.trim().to_lowercase() == faction
                && entry.category_id.trim().to_lowercase() == category
                && !entry.profile_id.starts_with("company.sector.")
        });
        let Some(entry) = fallback.next() else {
            return Ok(None);
        };
        if fallback.next().is_some() {
            return Err(CompanyCatalogInstrumentEligibilityErrorV1::InvalidCatalogEntry);
        }
        entry
    };
    Ok(Some(format!(
        "catalog:{}|{}|{}",
        faction, category, entry.company_id
    )))
}

fn valid_identity_field(value: &str) -> bool {
    !value.trim().is_empty() && !value.chars().any(char::is_control)
}

#[cfg(test)]
mod tests {
    use super::{
        company_catalog_public_group_key, CompanyCatalogEligibilityEntryV1,
        CompanyCatalogEligibilityIdentityV1, CompanyCatalogInstrumentEligibilityErrorV1,
    };

    fn identity(
        faction: &str,
        sector: &str,
        company_id: &str,
    ) -> CompanyCatalogEligibilityIdentityV1 {
        CompanyCatalogEligibilityIdentityV1 {
            company_id: company_id.to_owned(),
            faction_id: faction.to_owned(),
            normalized_sector: sector.to_owned(),
        }
    }

    fn entry(
        faction: &str,
        category: &str,
        profile_id: &str,
        company_id: &str,
    ) -> CompanyCatalogEligibilityEntryV1 {
        CompanyCatalogEligibilityEntryV1 {
            faction_id: faction.to_owned(),
            category_id: category.to_owned(),
            profile_id: profile_id.to_owned(),
            company_id: company_id.to_owned(),
        }
    }

    #[test]
    fn semantic_industries_share_one_catalog_group_and_missing_faction_is_absent() {
        let catalog = vec![entry(
            "CFU",
            "industry",
            "company.sector.cfu.heavy_industry",
            "company.v1.abc",
        )];
        let manufacturing = company_catalog_public_group_key(
            &catalog,
            &identity("CFU", "heavy_industry", "legacy-a"),
        )
        .expect("manufacturing");
        let defense =
            company_catalog_public_group_key(&catalog, &identity("CFU", "defense", "legacy-b"))
                .expect("defense");
        let outsider =
            company_catalog_public_group_key(&catalog, &identity("pirates", "defense", "legacy-c"))
                .expect("outsider");

        assert_ne!(manufacturing, defense);
        assert_eq!(
            manufacturing.as_deref(),
            Some("catalog:cfu|industry|company.v1.abc")
        );
        assert_eq!(outsider, None);
    }

    #[test]
    fn empty_catalog_keeps_legacy_companies_visible_and_distinct() {
        let manufacturing =
            company_catalog_public_group_key(&[], &identity("CFU", "heavy_industry", "legacy-a"))
                .expect("manufacturing");
        let defense =
            company_catalog_public_group_key(&[], &identity("CFU", "defense", "legacy-b"))
                .expect("defense");

        assert_eq!(manufacturing.as_deref(), Some("legacy:legacy-a"));
        assert_eq!(defense.as_deref(), Some("legacy:legacy-b"));
        assert_ne!(manufacturing, defense);
    }

    #[test]
    fn blank_identity_and_ambiguous_catalog_entries_fail_closed() {
        assert_eq!(
            company_catalog_public_group_key(&[], &identity(" ", "defense", "legacy-a")),
            Err(CompanyCatalogInstrumentEligibilityErrorV1::InvalidIdentity)
        );
        assert_eq!(
            company_catalog_public_group_key(&[], &identity("CFU", " ", "legacy-a")),
            Err(CompanyCatalogInstrumentEligibilityErrorV1::InvalidIdentity)
        );
        let duplicate = vec![
            entry("CFU", "industry", "company.legacy.a", "company.v1.a"),
            entry("cfu", "industry", "company.legacy.b", "company.v1.b"),
        ];
        assert_eq!(
            company_catalog_public_group_key(
                &duplicate,
                &identity("CFU", "heavy_industry", "legacy-a")
            ),
            Err(CompanyCatalogInstrumentEligibilityErrorV1::InvalidCatalogEntry)
        );
    }
}
