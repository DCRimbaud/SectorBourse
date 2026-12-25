//! 公司目录类别与身份模式的不可变契约规则。
//!
//! 职责：把语义板块映射为公开目录类别，并裁决旧身份继续、目录身份启用及股票 lane 身份模式。
//! 边界：只消费显式值型输入，不读取目录文件、游戏对象、UI 或持久化状态。

use crate::company_category::{resolve_company_category, CompanyCategoryErrorV1};
use sxb_corporate::CompanyAggregationKindV1;

const LEGACY_STOCK_PREFIX: &str = "eq.";
const PORTABLE_STOCK_PREFIX: &str = "eq.company.v1.";

/// 公司契约规则失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyContractRuleErrorV1 {
    /// 板块标识为空。
    EmptySector,
    /// 同一批股票 lane 混用了旧身份与目录身份。
    MixedCatalogIdentityMode,
}

impl CompanyContractRuleErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::EmptySector => "SXB-COMPANY-CATEGORY-EMPTY",
            Self::MixedCatalogIdentityMode => "SXB-COMPANY-CATALOG-IDENTITY-MIXED",
        }
    }
}

impl From<CompanyCategoryErrorV1> for CompanyContractRuleErrorV1 {
    fn from(value: CompanyCategoryErrorV1) -> Self {
        match value {
            CompanyCategoryErrorV1::EmptySector => Self::EmptySector,
        }
    }
}

/// 把语义板块映射为公开目录类别。
pub fn resolve_company_category_v1(sector_id: &str) -> Result<String, CompanyContractRuleErrorV1> {
    Ok(resolve_company_category(sector_id)?)
}

/// 判断单个公司身份是否仍要求继续旧财团路径。
#[must_use]
pub fn company_identity_requires_legacy_continuation(
    aggregation_kind: CompanyAggregationKindV1,
    independent_market_present: bool,
) -> bool {
    aggregation_kind == CompanyAggregationKindV1::FactionSectorConsortium
        && !independent_market_present
}

/// 判断一组公司身份是否允许启用目录化新公司。
#[must_use]
pub fn company_catalog_continuation_enabled(states: &[(CompanyAggregationKindV1, bool)]) -> bool {
    !states.iter().any(|(kind, independent_market_present)| {
        company_identity_requires_legacy_continuation(*kind, *independent_market_present)
    })
}

/// 判断一组股票 lane 是否全部采用目录身份。
pub fn company_catalog_market_set(
    instrument_ids: &[String],
) -> Result<bool, CompanyContractRuleErrorV1> {
    let mut legacy = false;
    let mut catalog = false;
    for instrument_id in instrument_ids {
        if !instrument_id.starts_with(LEGACY_STOCK_PREFIX) {
            continue;
        }
        if instrument_id.starts_with(PORTABLE_STOCK_PREFIX) {
            catalog = true;
        } else {
            legacy = true;
        }
    }
    if legacy && catalog {
        return Err(CompanyContractRuleErrorV1::MixedCatalogIdentityMode);
    }
    Ok(catalog)
}

#[cfg(test)]
mod tests {
    use super::{
        company_catalog_continuation_enabled, company_catalog_market_set,
        resolve_company_category_v1, CompanyContractRuleErrorV1,
    };
    use sxb_corporate::CompanyAggregationKindV1;

    #[test]
    fn resolves_known_and_unknown_categories() {
        assert_eq!(
            resolve_company_category_v1(" Heavy_Industry ").as_deref(),
            Ok("industry")
        );
        assert_eq!(
            resolve_company_category_v1("mod_sector").as_deref(),
            Ok("frontier")
        );
    }

    #[test]
    fn catalog_mode_preserves_legacy_and_rejects_mixed_lanes() {
        assert!(!company_catalog_continuation_enabled(&[(
            CompanyAggregationKindV1::FactionSectorConsortium,
            false,
        )]));
        assert!(company_catalog_continuation_enabled(&[
            (CompanyAggregationKindV1::IndependentMarketCompany, true,),
            (CompanyAggregationKindV1::CatalogPortableCompany, false,),
        ]));
        assert!(company_catalog_market_set(&[
            "eq.company.v1.abc".to_owned(),
            "bond.ignored".to_owned(),
        ])
        .unwrap_or(false));
        assert_eq!(
            company_catalog_market_set(&["eq.legacy".to_owned(), "eq.company.v1.abc".to_owned()]),
            Err(CompanyContractRuleErrorV1::MixedCatalogIdentityMode)
        );
    }
}
