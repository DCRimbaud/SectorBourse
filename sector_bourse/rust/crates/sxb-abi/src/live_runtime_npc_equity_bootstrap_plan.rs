//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_npc_equity_bootstrap_plan.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   提供无状态 ABI126 的 NPC 股票 bootstrap 计划、公开市场 fallback、估值政策与生命周期策略入口，
//!   严格解析原始分类/目录/市场事实并返回闭合计划、host 市场顺序及只读策略 DTO。
//!
//! 边界与不变量：
//!   不访问 live handle、游戏 API、UI 或持久化。普通计划按冻结的投影每手 1 单位契约构建，
//!   host 市场视图按请求显式范围截取、排序并应用 board lot，fallback 使用请求显式每手单位；
//!   策略和所有规范哈希只来自 `sxb-application`。
//!
//! 失败语义：
//!   未知/重复/缺失字段、非法价格/股数/哈希、空 fallback 市场、重复工具或领域失败均返回 INVALID_INPUT，
//!   不返回半份计划。序列化失败只返回稳定诊断，不泄露内部载荷。
//!
//! 最近修改：2026-12-21
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use sxb_application::{
    bootstrap_npc_equity_lifecycle_policy_v1, exclude_mobile_market_classifications,
    fallback_npc_equity_bootstrap_v1, normalize_mobile_market_ids, plan_npc_equity_bootstrap_v1,
    project_economy_company_batch_with_mobile_adjustments,
    project_industry_disruption_for_companies_v1, select_npc_equity_bootstrap_fallback_v1,
    select_npc_equity_bootstrap_host_markets_v1, EconomyCompanyMobileIncomeAdjustmentFactV1,
    IndustryDisruptionCompanyProjectionV1, NpcEquityBootstrapFallbackMarketFactV1,
    NpcEquityBootstrapPlanV1, NpcEquityBootstrapValuationPolicyV1,
    BOOTSTRAP_PLAN_PROJECTION_LOT_SIZE_UNITS_V1,
};
use sxb_corporate::CompanyLifecyclePolicyV1;
use sxb_types::Price;

use crate::live_runtime_handle::economy_company_projection::{
    prepare_catalog, prepare_classification_batch_with_disruptions, prepare_policy, BatchView,
    CatalogEntryRequest, ClassificationBatchRequest, InstrumentLinkView,
    MobileIncomeAdjustmentRequest, PolicyRequest,
};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-NPC-EQUITY-BOOTSTRAP-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-NPC-EQUITY-BOOTSTRAP-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-NPC-EQUITY-BOOTSTRAP-SERIALIZE";
const PRICE_DIAGNOSTIC: &str = "SXB-NPC-BOOTSTRAP-PRICE";

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    Plan {
        classifications: ClassificationBatchRequest,
        policy: PolicyRequest,
        catalog: Vec<CatalogEntryRequest>,
        listing_game_day: i64,
        minimum_market_cap_credits: i64,
        maximum_market_cap_credits: i64,
        fallback_price_raw: i64,
        shares_outstanding_units: i64,
        multi_instrument_enabled: bool,
        maximum_instrument_count: u32,
        lot_size_units: i64,
        #[serde(default)]
        mobile_income_adjustments: Vec<MobileIncomeAdjustmentRequest>,
        #[serde(default)]
        mobile_market_ids: Vec<String>,
    },
    Fallback {
        catalog: Vec<CatalogEntryRequest>,
        markets: Vec<FallbackMarketRequest>,
        listing_game_day: i64,
        fallback_price_raw: i64,
        shares_outstanding_units: i64,
        lot_size_units: i64,
        #[serde(default)]
        mobile_market_ids: Vec<String>,
    },
    ValuationPolicy {
        minimum_market_cap_credits: i64,
        maximum_market_cap_credits: i64,
    },
    LifecyclePolicy {},
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FallbackMarketRequest {
    market_id: String,
    faction_id: String,
    source_evidence_hash: String,
    player_owned: bool,
    observed_industry_ids: Vec<String>,
    declared_industry_ids: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    lifecycle_policy: Option<LifecyclePolicyView>,
    valuation_policy: Option<ValuationPolicyView>,
    fallback_source: Option<FallbackSourceView>,
    bootstrap_markets: Option<Vec<SelectionView>>,
    plan: Option<PlanView>,
    projection_batch: Option<BatchView>,
}

impl Response {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            lifecycle_policy: None,
            valuation_policy: None,
            fallback_source: None,
            bootstrap_markets: None,
            plan: None,
            projection_batch: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LifecyclePolicyView {
    schema_version: u32,
    canonical_encoding_version: u32,
    policy_version: String,
    company_listing_min_complete_scans: u32,
    company_listing_min_economic_flow_proxy: u64,
    company_listing_min_asset_proxy: u64,
    company_listing_min_sector_coverage_ppm: i64,
    independent_market_split_enabled: bool,
    independent_market_split_min_market_count: u32,
    independent_market_split_min_coverage_ppm: i64,
    independent_market_split_min_economic_flow_proxy: u64,
    independent_market_split_min_asset_proxy: u64,
    tombstone_consecutive_complete_missing_scans: u32,
    ownership_resolution_stable_scans: u32,
    rebirth_consecutive_complete_scans: u32,
    partial_history_min_valid_scans: u32,
    mature_history_min_valid_scans: u32,
    stale_after_game_days: u32,
    suspension_coverage_threshold_ppm: i64,
    delist_review_coverage_threshold_ppm: i64,
    delist_review_consecutive_complete_scans: u32,
    policy_hash: String,
}

impl LifecyclePolicyView {
    fn from_policy(policy: &CompanyLifecyclePolicyV1) -> Self {
        Self {
            schema_version: policy.schema_version(),
            canonical_encoding_version: policy.canonical_encoding_version(),
            policy_version: policy.policy_version().to_owned(),
            company_listing_min_complete_scans: policy.company_listing_min_complete_scans(),
            company_listing_min_economic_flow_proxy: policy
                .company_listing_min_economic_flow_proxy(),
            company_listing_min_asset_proxy: policy.company_listing_min_asset_proxy(),
            company_listing_min_sector_coverage_ppm: policy
                .company_listing_min_sector_coverage()
                .ppm(),
            independent_market_split_enabled: policy.independent_market_split_enabled(),
            independent_market_split_min_market_count: policy
                .independent_market_split_min_market_count(),
            independent_market_split_min_coverage_ppm: policy
                .independent_market_split_min_coverage()
                .ppm(),
            independent_market_split_min_economic_flow_proxy: policy
                .independent_market_split_min_economic_flow_proxy(),
            independent_market_split_min_asset_proxy: policy
                .independent_market_split_min_asset_proxy(),
            tombstone_consecutive_complete_missing_scans: policy
                .tombstone_consecutive_complete_missing_scans(),
            ownership_resolution_stable_scans: policy.ownership_resolution_stable_scans(),
            rebirth_consecutive_complete_scans: policy.rebirth_consecutive_complete_scans(),
            partial_history_min_valid_scans: policy.partial_history_min_valid_scans(),
            mature_history_min_valid_scans: policy.mature_history_min_valid_scans(),
            stale_after_game_days: policy.stale_after_game_days(),
            suspension_coverage_threshold_ppm: policy.suspension_coverage_threshold().ppm(),
            delist_review_coverage_threshold_ppm: policy.delist_review_coverage_threshold().ppm(),
            delist_review_consecutive_complete_scans: policy
                .delist_review_consecutive_complete_scans(),
            policy_hash: policy.policy_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ValuationPolicyView {
    policy_version: &'static str,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    policy_hash: String,
}

impl ValuationPolicyView {
    fn from_policy(policy: NpcEquityBootstrapValuationPolicyV1) -> Self {
        Self {
            policy_version: policy.policy_version(),
            minimum_market_cap_credits: policy.minimum_market_cap_credits(),
            maximum_market_cap_credits: policy.maximum_market_cap_credits(),
            policy_hash: policy.policy_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FallbackSourceView {
    market_id: String,
    source_evidence_hash: String,
    player_owned: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PlanView {
    selections: Vec<SelectionView>,
    plan_hash: String,
}

impl PlanView {
    fn try_from_plan(plan: &NpcEquityBootstrapPlanV1) -> Result<Self, &'static str> {
        let mut selections = Vec::with_capacity(plan.selections().len());
        for selection in plan.selections() {
            selections.push(SelectionView::try_from_selection(selection)?);
        }
        Ok(Self {
            selections,
            plan_hash: plan.plan_hash().to_owned(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SelectionView {
    instrument: InstrumentLinkView,
    reference_price_raw: i64,
    shares_outstanding_units: i64,
    liquidity_policy: LiquidityPolicyView,
    fundamental_price_available: bool,
    company_evidence_hash: String,
    valuation_evidence_hash: String,
    selection_hash: String,
}

impl SelectionView {
    fn try_from_selection(
        selection: &sxb_application::NpcEquityBootstrapSelectionV1,
    ) -> Result<Self, &'static str> {
        Ok(Self {
            instrument: InstrumentLinkView::try_from_link(selection.instrument())
                .map_err(|error| error.diagnostic_code())?,
            reference_price_raw: selection.reference_price().raw(),
            shares_outstanding_units: selection.shares_outstanding_units(),
            liquidity_policy: LiquidityPolicyView {
                daily_liquidity_rate_ppm: selection.liquidity_policy().daily_liquidity_rate_ppm(),
                total_spread_rate_ppm: selection.liquidity_policy().total_spread_rate_ppm(),
                maximum_daily_volume_units: selection
                    .liquidity_policy()
                    .maximum_daily_volume_units(),
            },
            fundamental_price_available: selection.fundamental_price_available(),
            company_evidence_hash: selection.company_evidence_hash().to_owned(),
            valuation_evidence_hash: selection.valuation_evidence_hash().to_owned(),
            selection_hash: selection.selection_hash().to_owned(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LiquidityPolicyView {
    daily_liquidity_rate_ppm: i64,
    total_spread_rate_ppm: i64,
    maximum_daily_volume_units: i64,
}

/// 执行一个 ABI126 无状态操作并返回严格 JSON。
fn evaluate_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: Request) -> Result<Response, &'static str> {
    match request {
        Request::Plan {
            classifications,
            policy,
            catalog,
            listing_game_day,
            minimum_market_cap_credits,
            maximum_market_cap_credits,
            fallback_price_raw,
            shares_outstanding_units,
            multi_instrument_enabled,
            maximum_instrument_count,
            lot_size_units,
            mobile_income_adjustments,
            mobile_market_ids,
        } => {
            let (classification_facts, disruption_classifications) =
                prepare_classification_batch_with_disruptions(classifications)
                    .map_err(|error| error.diagnostic_code())?;
            let mobile_market_id_set = normalize_mobile_market_ids(&mobile_market_ids)
                .map_err(|error| error.diagnostic_code())?;
            let mobile_market_ids = mobile_market_id_set.into_iter().collect::<Vec<_>>();
            let classification_facts =
                exclude_mobile_market_classifications(&classification_facts, &mobile_market_ids)
                    .map_err(|error| error.diagnostic_code())?;
            let fixed_classification_hashes = classification_facts
                .results
                .iter()
                .map(|result| result.classification_hash.as_str())
                .collect::<BTreeSet<_>>();
            let disruption_classifications = disruption_classifications
                .into_iter()
                .filter(|disruption| {
                    fixed_classification_hashes.contains(disruption.classification_hash.as_str())
                })
                .collect::<Vec<_>>();
            let policy_fact = prepare_policy(policy).map_err(|error| error.diagnostic_code())?;
            let catalog = prepare_catalog(catalog).map_err(|error| error.diagnostic_code())?;
            let mobile_income_adjustments = mobile_income_adjustments
                .into_iter()
                .map(|adjustment| EconomyCompanyMobileIncomeAdjustmentFactV1 {
                    company_id: adjustment.company_id,
                    extra_income_minor_units: adjustment.extra_income_minor_units,
                })
                .collect::<Vec<_>>();
            let projection_batch = project_economy_company_batch_with_mobile_adjustments(
                &classification_facts,
                &policy_fact,
                &catalog,
                listing_game_day,
                BOOTSTRAP_PLAN_PROJECTION_LOT_SIZE_UNITS_V1,
                &mobile_income_adjustments,
            )
            .map_err(|error| error.diagnostic_code())?;
            let disruption_companies = projection_batch
                .companies
                .iter()
                .map(|projection| IndustryDisruptionCompanyProjectionV1 {
                    instrument_id: projection
                        .instrument
                        .instrument_spec
                        .instrument_id()
                        .to_owned(),
                    source_classification_hashes: projection
                        .sources
                        .iter()
                        .map(|source| source.classification_hash.clone())
                        .collect(),
                })
                .collect::<Vec<_>>();
            let disruptions = project_industry_disruption_for_companies_v1(
                &disruption_companies,
                &disruption_classifications,
            )
            .map_err(|error| error.diagnostic_code())?;
            let valuation_policy = NpcEquityBootstrapValuationPolicyV1::new(
                minimum_market_cap_credits,
                maximum_market_cap_credits,
            )
            .map_err(|error| error.diagnostic_code())?;
            let fallback_price =
                Price::from_raw(fallback_price_raw).map_err(|_| PRICE_DIAGNOSTIC)?;
            let plan = plan_npc_equity_bootstrap_v1(
                &projection_batch.companies,
                &disruptions,
                &catalog,
                listing_game_day,
                fallback_price,
                shares_outstanding_units,
                valuation_policy,
            )
            .map_err(|error| error.diagnostic_code())?;
            let lifecycle_policy = bootstrap_npc_equity_lifecycle_policy_v1()
                .map_err(|error| error.diagnostic_code())?;
            let bootstrap_markets = select_npc_equity_bootstrap_host_markets_v1(
                &plan,
                multi_instrument_enabled,
                maximum_instrument_count,
                lot_size_units,
            )
            .map_err(|error| error.diagnostic_code())?
            .iter()
            .map(SelectionView::try_from_selection)
            .collect::<Result<Vec<_>, _>>()?;
            let projection_batch_view = BatchView::from_batch(&projection_batch)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response {
                schema_version: SCHEMA_VERSION,
                status: "PLANNED",
                diagnostic_code: None,
                lifecycle_policy: Some(LifecyclePolicyView::from_policy(&lifecycle_policy)),
                valuation_policy: Some(ValuationPolicyView::from_policy(valuation_policy)),
                fallback_source: None,
                bootstrap_markets: Some(bootstrap_markets),
                plan: Some(PlanView::try_from_plan(&plan)?),
                projection_batch: Some(projection_batch_view),
            })
        }
        Request::Fallback {
            catalog,
            markets,
            listing_game_day,
            fallback_price_raw,
            shares_outstanding_units,
            lot_size_units,
            mobile_market_ids,
        } => {
            let catalog = prepare_catalog(catalog).map_err(|error| error.diagnostic_code())?;
            let mobile_market_ids = normalize_mobile_market_ids(&mobile_market_ids)
                .map_err(|error| error.diagnostic_code())?;
            let facts = markets
                .into_iter()
                .filter(|market| !mobile_market_ids.contains(&market.market_id))
                .map(|market| NpcEquityBootstrapFallbackMarketFactV1 {
                    market_id: market.market_id,
                    faction_id: market.faction_id,
                    source_evidence_hash: market.source_evidence_hash,
                    player_owned: market.player_owned,
                    observed_industry_ids: market.observed_industry_ids,
                    declared_industry_ids: market.declared_industry_ids,
                })
                .collect::<Vec<_>>();
            let selected = select_npc_equity_bootstrap_fallback_v1(&facts)
                .map_err(|error| error.diagnostic_code())?;
            let fallback_price =
                Price::from_raw(fallback_price_raw).map_err(|_| PRICE_DIAGNOSTIC)?;
            let plan = fallback_npc_equity_bootstrap_v1(
                &selected.company,
                &catalog,
                listing_game_day,
                fallback_price,
                shares_outstanding_units,
                lot_size_units,
                &selected.source_evidence_hash,
            )
            .map_err(|error| error.diagnostic_code())?;
            let lifecycle_policy = bootstrap_npc_equity_lifecycle_policy_v1()
                .map_err(|error| error.diagnostic_code())?;
            let bootstrap_markets =
                select_npc_equity_bootstrap_host_markets_v1(&plan, true, 1, lot_size_units)
                    .map_err(|error| error.diagnostic_code())?
                    .iter()
                    .map(SelectionView::try_from_selection)
                    .collect::<Result<Vec<_>, _>>()?;
            Ok(Response {
                schema_version: SCHEMA_VERSION,
                status: "FALLBACK_PLANNED",
                diagnostic_code: None,
                lifecycle_policy: Some(LifecyclePolicyView::from_policy(&lifecycle_policy)),
                valuation_policy: None,
                fallback_source: Some(FallbackSourceView {
                    market_id: selected.market_id,
                    source_evidence_hash: selected.source_evidence_hash,
                    player_owned: selected.player_owned,
                }),
                bootstrap_markets: Some(bootstrap_markets),
                plan: Some(PlanView::try_from_plan(&plan)?),
                projection_batch: None,
            })
        }
        Request::ValuationPolicy {
            minimum_market_cap_credits,
            maximum_market_cap_credits,
        } => {
            let policy = NpcEquityBootstrapValuationPolicyV1::new(
                minimum_market_cap_credits,
                maximum_market_cap_credits,
            )
            .map_err(|error| error.diagnostic_code())?;
            Ok(Response {
                schema_version: SCHEMA_VERSION,
                status: "VALUATION_POLICY_READY",
                diagnostic_code: None,
                lifecycle_policy: None,
                valuation_policy: Some(ValuationPolicyView::from_policy(policy)),
                fallback_source: None,
                bootstrap_markets: None,
                plan: None,
                projection_batch: None,
            })
        }
        Request::LifecyclePolicy {} => {
            let policy = bootstrap_npc_equity_lifecycle_policy_v1()
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response {
                schema_version: SCHEMA_VERSION,
                status: "LIFECYCLE_POLICY_READY",
                diagnostic_code: None,
                lifecycle_policy: Some(LifecyclePolicyView::from_policy(&policy)),
                valuation_policy: None,
                fallback_source: None,
                bootstrap_markets: None,
                plan: None,
                projection_batch: None,
            })
        }
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"lifecyclePolicy\":null,\"valuationPolicy\":null,\"fallbackSource\":null,\"bootstrapMarkets\":null,\"plan\":null}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_npc_equity_bootstrap_plan.rs
#[path = "wire_generated/live_runtime_npc_equity_bootstrap_plan.rs"]
mod _sxb_wire_generated_live_runtime_npc_equity_bootstrap_plan;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_npc_equity_bootstrap_plan::*;
// @sxb-wire-bindings-end live_runtime_npc_equity_bootstrap_plan.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    #[test]
    fn valuation_and_lifecycle_policy_are_strict_stateless_reads() {
        let valuation = parse(&evaluate_json(
            r#"{"operation":"VALUATION_POLICY","minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000}"#,
        ));
        assert_eq!(valuation["status"], "VALUATION_POLICY_READY");
        assert_eq!(
            valuation["valuationPolicy"]["policyVersion"],
            "npc-equity-market-cap-anchor-v5"
        );
        assert_eq!(
            valuation["valuationPolicy"]["policyHash"],
            "16eb9382872dba5b63da60a93d698ba829caffab660f34bfa4dde410fe162f5d"
        );
        assert!(valuation["valuationPolicy"]["maximumMarketCapCredits"]
            .as_i64()
            .is_some());
        assert!(valuation["lifecyclePolicy"].is_null());
        assert!(valuation["plan"].is_null());

        let lifecycle = parse(&evaluate_json(r#"{"operation":"LIFECYCLE_POLICY"}"#));
        assert_eq!(lifecycle["status"], "LIFECYCLE_POLICY_READY");
        assert_eq!(
            lifecycle["lifecyclePolicy"]["policyVersion"],
            "equity-bootstrap-v1"
        );
        assert_eq!(
            lifecycle["lifecyclePolicy"]["companyListingMinSectorCoveragePpm"],
            1_000_000
        );
        assert_eq!(
            lifecycle["lifecyclePolicy"]["suspensionCoverageThresholdPpm"],
            500_000
        );
        assert_eq!(
            lifecycle["lifecyclePolicy"]["delistReviewCoverageThresholdPpm"],
            200_000
        );
        assert_eq!(
            lifecycle["lifecyclePolicy"]["policyHash"]
                .as_str()
                .map(str::len),
            Some(64)
        );
    }

    #[test]
    fn duplicate_required_fields_and_unknown_fields_fail_closed() {
        let duplicate = parse(&evaluate_json(
            r#"{"operation":"PLAN","operation":"PLAN","classifications":{"classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","results":[]},"policy":{"policyVersion":"p","eligibleRoles":["PRODUCTIVE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false},"catalog":[],"listingGameDay":0,"minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"multiInstrumentEnabled":true,"maximumInstrumentCount":4,"lotSizeUnits":100}"#,
        ));
        assert_eq!(duplicate["status"], "INVALID_INPUT");
        assert_eq!(
            duplicate["diagnosticCode"],
            "SXB-NPC-EQUITY-BOOTSTRAP-REQUEST"
        );
        assert!(duplicate["plan"].is_null());

        let missing = parse(&evaluate_json(
            r#"{"operation":"PLAN","classifications":{"classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","results":[]},"policy":{"policyVersion":"p","eligibleRoles":["PRODUCTIVE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false},"catalog":[],"listingGameDay":0,"minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000,"fallbackPriceRaw":10000,"multiInstrumentEnabled":true,"maximumInstrumentCount":4,"lotSizeUnits":100}"#,
        ));
        assert_eq!(
            missing["diagnosticCode"],
            "SXB-NPC-EQUITY-BOOTSTRAP-REQUEST"
        );

        let nested_duplicate = parse(&evaluate_json(&plan_request().replace(
            r#""marketId":"market-a""#,
            r#""marketId":"market-a","marketId":"market-b""#,
        )));
        assert_eq!(
            nested_duplicate["diagnosticCode"],
            "SXB-NPC-EQUITY-BOOTSTRAP-REQUEST"
        );
        assert!(nested_duplicate["plan"].is_null());

        let unknown = parse(&evaluate_json(
            r#"{"operation":"LIFECYCLE_POLICY","extra":true}"#,
        ));
        assert_eq!(
            unknown["diagnosticCode"],
            "SXB-NPC-EQUITY-BOOTSTRAP-REQUEST"
        );
    }

    #[test]
    fn invalid_prices_shares_hashes_and_empty_fallback_fail_closed() {
        let plan_with_zero_shares = parse(&evaluate_json(
            r#"{"operation":"PLAN","classifications":{"classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","results":[]},"policy":{"policyVersion":"p","eligibleRoles":["PRODUCTIVE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false},"catalog":[],"listingGameDay":0,"minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000,"fallbackPriceRaw":10000,"sharesOutstandingUnits":0,"multiInstrumentEnabled":true,"maximumInstrumentCount":4,"lotSizeUnits":100}"#,
        ));
        assert_eq!(
            plan_with_zero_shares["diagnosticCode"],
            "SXB-NPC-BOOTSTRAP-SHARES"
        );

        let plan_with_zero_price = parse(&evaluate_json(
            r#"{"operation":"PLAN","classifications":{"classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","results":[]},"policy":{"policyVersion":"p","eligibleRoles":["PRODUCTIVE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false},"catalog":[],"listingGameDay":0,"minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000,"fallbackPriceRaw":0,"sharesOutstandingUnits":10000000,"multiInstrumentEnabled":true,"maximumInstrumentCount":4,"lotSizeUnits":100}"#,
        ));
        assert_eq!(
            plan_with_zero_price["diagnosticCode"],
            "SXB-NPC-BOOTSTRAP-PRICE"
        );

        let empty_fallback = parse(&evaluate_json(
            r#"{"operation":"FALLBACK","catalog":[],"markets":[],"listingGameDay":0,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"lotSizeUnits":100}"#,
        ));
        assert_eq!(
            empty_fallback["diagnosticCode"],
            "SXB-NPC-BOOTSTRAP-FALLBACK-MARKETS"
        );

        let bad_hash = parse(&evaluate_json(
            r#"{"operation":"FALLBACK","catalog":[],"markets":[{"marketId":"market-a","factionId":"hegemony","sourceEvidenceHash":"bad","playerOwned":false,"observedIndustryIds":["heavy-industry"],"declaredIndustryIds":[]}],"listingGameDay":0,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"lotSizeUnits":100}"#,
        ));
        assert_eq!(bad_hash["diagnosticCode"], "SXB-NPC-BOOTSTRAP-HASH");
    }

    #[test]
    fn empty_company_projection_returns_closed_empty_plan() {
        let response = parse(&evaluate_json(
            r#"{"operation":"PLAN","classifications":{"classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","results":[]},"policy":{"policyVersion":"p","eligibleRoles":["PRODUCTIVE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false},"catalog":[],"listingGameDay":0,"minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"multiInstrumentEnabled":true,"maximumInstrumentCount":4,"lotSizeUnits":100}"#,
        ));
        assert_eq!(response["status"], "PLANNED");
        assert_eq!(
            response["plan"]["selections"].as_array().map(Vec::len),
            Some(0)
        );
        assert_eq!(
            response["plan"]["planHash"].as_str().map(str::len),
            Some(64)
        );
        assert_eq!(
            response["bootstrapMarkets"].as_array().map(Vec::len),
            Some(0)
        );
    }

    #[test]
    fn plan_chain_returns_strict_order_and_repriced_evidence() {
        let response = parse(&evaluate_json(&plan_request()));
        assert_eq!(response["status"], "PLANNED");
        assert_eq!(response["diagnosticCode"], Value::Null);
        assert_eq!(
            response["plan"]["selections"].as_array().map(Vec::len),
            Some(1)
        );
        let selection = &response["plan"]["selections"][0];
        assert_eq!(selection["fundamentalPriceAvailable"], true);
        assert!(selection["referencePriceRaw"].as_i64().is_some());
        assert_eq!(selection["selectionHash"].as_str().map(str::len), Some(64));
        assert_eq!(
            response["plan"]["planHash"].as_str().map(str::len),
            Some(64)
        );
        assert_eq!(
            response["valuationPolicy"]["policyVersion"],
            "npc-equity-market-cap-anchor-v5"
        );
        assert_eq!(
            response["lifecyclePolicy"]["policyVersion"],
            "equity-bootstrap-v1"
        );
        assert_eq!(response["fallbackSource"], Value::Null);
        assert_eq!(selection["instrument"]["instrumentSpec"]["lotSizeUnits"], 1);
        assert_eq!(
            response["bootstrapMarkets"][0]["instrument"]["instrumentSpec"]["lotSizeUnits"],
            100
        );
        assert_eq!(
            response["bootstrapMarkets"][0]["selectionHash"],
            selection["selectionHash"]
        );
        assert_eq!(
            response["projectionBatch"]["inputClassificationHash"],
            "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
        );
        assert_eq!(response["projectionBatch"]["inputClassificationCount"], 1);
        assert_eq!(
            response["projectionBatch"]["projectionBatchHash"]
                .as_str()
                .map(str::len),
            Some(64)
        );
    }

    #[test]
    fn fallback_chain_selects_market_and_preserves_evidence_hashes() {
        let response = parse(&evaluate_json(
            r#"{"operation":"FALLBACK","catalog":[],"markets":[{"marketId":"market-b","factionId":"persean","sourceEvidenceHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","playerOwned":false,"observedIndustryIds":["logistics"],"declaredIndustryIds":[]},{"marketId":"market-a","factionId":"hegemony","sourceEvidenceHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","playerOwned":false,"observedIndustryIds":["manufacturing"],"declaredIndustryIds":[]}],"listingGameDay":12,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"lotSizeUnits":100}"#,
        ));
        assert_eq!(response["status"], "FALLBACK_PLANNED");
        assert_eq!(response["projectionBatch"], Value::Null);
        assert_eq!(response["fallbackSource"]["marketId"], "market-a");
        assert_eq!(
            response["fallbackSource"]["sourceEvidenceHash"],
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        );
        let selection = &response["plan"]["selections"][0];
        assert_eq!(selection["fundamentalPriceAvailable"], false);
        assert_eq!(selection["referencePriceRaw"], 10_000);
        assert_eq!(selection["sharesOutstandingUnits"], 10_000_000);
        assert_eq!(
            selection["companyEvidenceHash"],
            "14cfdb451e7a6845acad3e4c8f3d6b98bd7ea324b257ad435175b3afce59d471"
        );
        assert_eq!(
            selection["valuationEvidenceHash"],
            "6300ee3476a59bec172c49775c398a7a363f289084acd37079d92d8e34b7d699"
        );
        assert_eq!(
            selection["selectionHash"],
            "cd2310ac35545742dd02ba8671ddda713cf993ac0a75a9d0ae3f206cfd162ca8"
        );
        assert_eq!(
            response["plan"]["planHash"],
            "27dc0d6ec32c481227c4b363a05e087cc472c66e86477fd3963e4088b116cc33"
        );
        assert_eq!(
            selection["instrument"]["instrumentSpec"]["lotSizeUnits"],
            100
        );
        assert_eq!(
            response["bootstrapMarkets"][0]["instrument"]["instrumentSpec"]["lotSizeUnits"],
            100
        );
        assert_eq!(
            response["bootstrapMarkets"][0]["selectionHash"],
            selection["selectionHash"]
        );
    }

    #[test]
    fn mobile_markets_are_excluded_from_fixed_plan_and_fallback_selection() {
        let excluded = plan_request().replace(
            "\"operation\":\"PLAN\",",
            "\"operation\":\"PLAN\",\"mobileMarketIds\":[\"market-a\"],",
        );
        let response = parse(&evaluate_json(&excluded));
        assert_eq!(response["status"], "PLANNED");
        assert_eq!(
            response["plan"]["selections"].as_array().map(Vec::len),
            Some(0)
        );
        assert_eq!(response["projectionBatch"]["inputClassificationCount"], 0);

        let fallback = r#"{"operation":"FALLBACK","catalog":[],"markets":[{"marketId":"market-b","factionId":"persean","sourceEvidenceHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","playerOwned":false,"observedIndustryIds":["logistics"],"declaredIndustryIds":[]},{"marketId":"market-a","factionId":"hegemony","sourceEvidenceHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","playerOwned":false,"observedIndustryIds":["manufacturing"],"declaredIndustryIds":[]}],"listingGameDay":12,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"lotSizeUnits":100}"#
            .replace(
                "\"listingGameDay\":12",
                "\"mobileMarketIds\":[\"market-a\"],\"listingGameDay\":12",
            );
        let response = parse(&evaluate_json(&fallback));
        assert_eq!(response["status"], "FALLBACK_PLANNED");
        assert_eq!(response["fallbackSource"]["marketId"], "market-b");
    }

    fn plan_request() -> String {
        let classification = "1111111111111111111111111111111111111111111111111111111111111111";
        let key = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        let observation = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        r#"{"operation":"PLAN","classifications":{"classificationHash":"ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff","results":[{"classificationHash":"__CLASS__","status":"CLASSIFIED","role":"MANUFACTURING","aggregationKey":{"kind":"FACTION_SECTOR","factionId":"hegemony","normalizedFactionId":"hegemony","aggregationIdentity":"heavy_industry","keyHash":"__KEY__"},"observation":{"marketId":"market-a","factionId":"hegemony","normalizedFactionId":"hegemony","industryId":"heavy_industry","normalizedIndustryId":"heavy_industry","sourceQuantity":null,"kind":"INDUSTRY","playerOwned":false,"functional":true,"disrupted":true,"building":false,"upgrading":false,"incomeMinorUnits":3600000000,"upkeepMinorUnits":1200000000,"disruptedDaysMilli":60000,"permanentDamageMinorUnits":1000000000000,"restartCostMinorUnits":500000000000,"observationHash":"__OBSERVATION__"}}]},"policy":{"policyVersion":"npc-equity-operating-company-v2","eligibleRoles":["PRODUCTIVE","PROCESSING","MANUFACTURING","LOGISTICS","SERVICES","RESEARCH","FINANCE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false},"catalog":[],"listingGameDay":12,"minimumMarketCapCredits":6300000000,"maximumMarketCapCredits":20000000000,"fallbackPriceRaw":10000,"sharesOutstandingUnits":10000000,"multiInstrumentEnabled":true,"maximumInstrumentCount":4,"lotSizeUnits":100}"#
            .replace("__CLASS__", classification)
            .replace("__KEY__", key)
            .replace("__OBSERVATION__", observation)
    }
}
