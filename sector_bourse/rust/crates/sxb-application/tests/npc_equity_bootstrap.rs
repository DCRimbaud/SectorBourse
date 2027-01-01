//! NPC 股票 bootstrap 计划、停产重定价、fallback 证据与确定性排序回归。
//!
//! 测试只构造显式领域事实，不访问游戏、JNI、文件或正式存档。
//!
//! 最近修改：2026-12-21。

use std::collections::BTreeMap;
use sxb_application::{
    bootstrap_npc_equity_lifecycle_policy_v1, fallback_npc_equity_bootstrap_v1,
    plan_npc_equity_bootstrap_v1, project_economy_company_batch,
    project_industry_disruption_from_observations_v1, select_npc_equity_bootstrap_fallback_v1,
    select_npc_equity_bootstrap_host_markets_v1, EconomyAggregationKindV1,
    EconomyClassificationStatusV1, EconomyCompanyProjectionAggregationKeyFactV1,
    EconomyCompanyProjectionClassificationBatchFactV1,
    EconomyCompanyProjectionClassificationFactV1, EconomyCompanyProjectionObservationFactV1,
    EconomyCompanyProjectionOperationalEvidenceFactV1, EconomyCompanyProjectionPolicyFactV1,
    EconomyIndustryKindV1, EconomySectorRoleV1, IndustryDisruptionObservationV1,
    NpcEquityBootstrapDisruptionEvidenceV1, NpcEquityBootstrapErrorCodeV1,
    NpcEquityBootstrapFallbackMarketFactV1, NpcEquityBootstrapLiquidityPolicyV1,
    NpcEquityBootstrapPlanV1, NpcEquityBootstrapSelectionV1, NpcEquityBootstrapValuationPolicyV1,
    BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1, DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
    DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
};
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyCatalogEntryV1, CompanyCatalogOriginV1, CompanyIdentityV1,
};
use sxb_types::{Price, MAX_PRICE_RAW};

const LISTING_DAY: i64 = 12;
const FALLBACK_RAW: i64 = 10_000;
const CLASSIFICATION_HASH: &str =
    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

fn fixed(ch: char) -> String {
    std::iter::repeat_n(ch, 64).collect()
}

fn price(raw: i64) -> Price {
    Price::from_raw(raw).expect("valid price")
}

fn valuation_policy() -> NpcEquityBootstrapValuationPolicyV1 {
    NpcEquityBootstrapValuationPolicyV1::new(
        DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
        DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
    )
    .expect("default bootstrap policy")
}

fn policy_fact() -> EconomyCompanyProjectionPolicyFactV1 {
    EconomyCompanyProjectionPolicyFactV1 {
        policy_version: "npc-equity-operating-company-v2".to_owned(),
        eligible_roles: vec![
            EconomySectorRoleV1::Productive,
            EconomySectorRoleV1::Processing,
            EconomySectorRoleV1::Manufacturing,
            EconomySectorRoleV1::Logistics,
            EconomySectorRoleV1::Services,
            EconomySectorRoleV1::Research,
            EconomySectorRoleV1::Finance,
        ],
        eligible_kinds: vec![EconomyIndustryKindV1::Industry],
        allow_player_owned: true,
        allow_non_functional: false,
        allow_building: false,
        allow_upgrading: false,
    }
}

#[allow(clippy::too_many_arguments)]
fn classified(
    market_id: &str,
    faction_id: &str,
    sector: &str,
    role: EconomySectorRoleV1,
    income: Option<i64>,
    upkeep: Option<i64>,
    disrupted_days: Option<i64>,
    hash_char: char,
    key_char: char,
) -> EconomyCompanyProjectionClassificationFactV1 {
    classified_with_hashes(
        market_id,
        faction_id,
        sector,
        role,
        income,
        upkeep,
        disrupted_days,
        fixed(hash_char),
        fixed(key_char),
    )
}

#[allow(clippy::too_many_arguments)]
fn classified_with_hashes(
    market_id: &str,
    faction_id: &str,
    sector: &str,
    role: EconomySectorRoleV1,
    income: Option<i64>,
    upkeep: Option<i64>,
    disrupted_days: Option<i64>,
    classification_hash: String,
    key_hash: String,
) -> EconomyCompanyProjectionClassificationFactV1 {
    let disrupted = disrupted_days.is_some();
    EconomyCompanyProjectionClassificationFactV1 {
        classification_hash: classification_hash.clone(),
        status: EconomyClassificationStatusV1::Classified,
        role,
        aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1 {
            kind: EconomyAggregationKindV1::FactionSector,
            faction_id: faction_id.to_owned(),
            normalized_faction_id: faction_id.to_lowercase(),
            aggregation_identity: sector.to_owned(),
            key_hash,
        },
        observation: EconomyCompanyProjectionObservationFactV1 {
            market_id: market_id.to_owned(),
            faction_id: faction_id.to_owned(),
            normalized_faction_id: faction_id.to_lowercase(),
            industry_id: sector.to_owned(),
            normalized_industry_id: sector.to_owned(),
            source_quantity: None,
            kind: EconomyIndustryKindV1::Industry,
            operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1 {
                player_owned: false,
                functional: true,
                disrupted,
                building: false,
                upgrading: false,
            },
            income_minor_units: income,
            upkeep_minor_units: upkeep,
            disrupted_days_milli: disrupted_days,
            has_commodity_anchor: true,
            observation_hash: classification_hash,
        },
    }
}

fn project(
    results: Vec<EconomyCompanyProjectionClassificationFactV1>,
    catalog: &[CompanyCatalogEntryV1],
) -> sxb_application::EconomyCompanyProjectionBatchV1 {
    project_economy_company_batch(
        &EconomyCompanyProjectionClassificationBatchFactV1 {
            classification_hash: CLASSIFICATION_HASH.to_owned(),
            results,
        },
        &policy_fact(),
        catalog,
        LISTING_DAY,
        1,
    )
    .expect("projection batch")
}

#[test]
fn eligible_companies_plan_in_fundamental_first_deterministic_order() {
    let classifications = vec![
        classified(
            "market-a",
            "persean",
            "fleet_services",
            EconomySectorRoleV1::Services,
            None,
            None,
            None,
            '1',
            'a',
        ),
        classified(
            "market-b",
            "hegemony",
            "heavy_industry",
            EconomySectorRoleV1::Manufacturing,
            Some(3_600_000_000),
            Some(1_200_000_000),
            None,
            '2',
            'b',
        ),
    ];
    let batch = project(classifications, &[]);
    let plan = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &BTreeMap::new(),
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("bootstrap plan");
    let repeat = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &BTreeMap::new(),
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("repeat plan");

    assert_eq!(plan.selections().len(), 2);
    assert!(plan
        .primary()
        .expect("primary")
        .fundamental_price_available());
    assert!(!plan.selections()[1].fundamental_price_available());
    assert_eq!(plan.selections()[1].reference_price(), price(FALLBACK_RAW));
    let primary_reference_raw = plan.primary().expect("primary").reference_price().raw();
    assert!(primary_reference_raw >= 6_300_000);
    assert!(
        primary_reference_raw > 63_000_000,
        "new default policy must not keep the retired 20B market-cap ceiling"
    );
    assert!(primary_reference_raw <= MAX_PRICE_RAW);
    assert_eq!(plan.plan_hash(), repeat.plan_hash());
    assert_eq!(plan, repeat);
}

#[test]
fn host_bootstrap_selection_uses_plan_priority_and_host_instrument_order() {
    let classifications = vec![
        classified(
            "market-a",
            "persean",
            "fleet_services",
            EconomySectorRoleV1::Services,
            None,
            None,
            None,
            '1',
            'a',
        ),
        classified(
            "market-b",
            "hegemony",
            "heavy_industry",
            EconomySectorRoleV1::Manufacturing,
            Some(3_600_000_000),
            Some(1_200_000_000),
            None,
            '2',
            'b',
        ),
    ];
    let batch = project(classifications, &[]);
    let plan = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &BTreeMap::new(),
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("bootstrap plan");
    let primary = plan.primary().expect("primary");

    let single = select_npc_equity_bootstrap_host_markets_v1(&plan, false, 2, 100)
        .expect("single host market");
    assert_eq!(single.len(), 1);
    assert_eq!(single[0].instrument_id(), primary.instrument_id());
    assert_eq!(
        single[0]
            .instrument()
            .instrument_spec
            .lot_size_units()
            .units(),
        100
    );
    assert_eq!(single[0].selection_hash(), primary.selection_hash());

    let multiple = select_npc_equity_bootstrap_host_markets_v1(&plan, true, 2, 100)
        .expect("multiple host markets");
    assert_eq!(multiple.len(), 2);
    let mut expected_order = plan
        .selections()
        .iter()
        .map(|selection| selection.instrument_id().to_owned())
        .collect::<Vec<_>>();
    expected_order.sort();
    assert_eq!(
        multiple
            .iter()
            .map(|selection| selection.instrument_id())
            .collect::<Vec<_>>(),
        expected_order
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>()
    );
    for market in &multiple {
        assert_eq!(
            market.instrument().instrument_spec.lot_size_units().units(),
            100
        );
        let original = plan
            .selections()
            .iter()
            .find(|selection| selection.instrument_id() == market.instrument_id())
            .expect("host market exists in plan");
        assert_eq!(market.selection_hash(), original.selection_hash());
    }

    let all = select_npc_equity_bootstrap_host_markets_v1(&plan, true, 0, 100)
        .expect("zero maximum returns all eligible companies");
    assert_eq!(all.len(), plan.selections().len());
    assert_eq!(
        select_npc_equity_bootstrap_host_markets_v1(&plan, true, 2, 0)
            .expect_err("zero lot")
            .diagnostic_code(),
        "SXB-NPC-BOOTSTRAP-LOT-SIZE"
    );
}

#[test]
fn host_bootstrap_selection_has_no_256_company_cap_and_zero_returns_all() {
    let classifications = (0..300)
        .map(|index| {
            classified_with_hashes(
                &format!("market-{index:03}"),
                &format!("faction-{index:03}"),
                "heavy_industry",
                EconomySectorRoleV1::Manufacturing,
                Some(1_000_000 + index as i64),
                Some(250_000 + index as i64),
                None,
                format!("{:064x}", index + 1),
                format!("{:064x}", index + 10_000),
            )
        })
        .collect::<Vec<_>>();
    let batch = project(classifications, &[]);
    let plan = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &BTreeMap::new(),
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("large bootstrap plan");
    assert_eq!(plan.selections().len(), 300);

    assert_eq!(
        select_npc_equity_bootstrap_host_markets_v1(&plan, true, 0, 100)
            .expect("zero returns all")
            .len(),
        300
    );
    assert_eq!(
        select_npc_equity_bootstrap_host_markets_v1(&plan, true, 257, 100)
            .expect("positive limit above 256")
            .len(),
        257
    );
    assert_eq!(
        select_npc_equity_bootstrap_host_markets_v1(&plan, true, 300, 100)
            .expect("configured horizon above 256")
            .len(),
        300
    );
}

#[test]
fn catalog_selection_keeps_one_best_compatible_company() {
    let classifications = vec![
        classified(
            "market-a",
            "hegemony",
            "heavy_industry",
            EconomySectorRoleV1::Manufacturing,
            Some(3_600_000_000),
            Some(1_200_000_000),
            None,
            '3',
            'c',
        ),
        classified(
            "market-b",
            "hegemony",
            "defense",
            EconomySectorRoleV1::Manufacturing,
            Some(4_800_000_000),
            Some(1_600_000_000),
            None,
            '4',
            'd',
        ),
    ];
    let batch = project(classifications, &[]);
    let origin = CompanyCatalogOriginV1::new(
        "vanilla".to_owned(),
        "hegemony".to_owned(),
        "industry".to_owned(),
        "industry-group".to_owned(),
    )
    .expect("catalog origin");
    let portable = CompanyIdentityV1::from_catalog(
        origin,
        "heavy_industry".to_owned(),
        0,
        "company.hegemony.industry".to_owned(),
    )
    .expect("portable company");
    let catalog_entry = CompanyCatalogEntryV1::new(
        portable.company_id().to_owned(),
        "industry-group".to_owned(),
        "vanilla".to_owned(),
        "hegemony".to_owned(),
        "industry".to_owned(),
        "测试工业集团".to_owned(),
        "Test Industry Group".to_owned(),
        "TEST".to_owned(),
        "MANUAL".to_owned(),
        "PUBLIC".to_owned(),
    )
    .expect("catalog entry");
    let plan = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &BTreeMap::new(),
        &[catalog_entry],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("catalog plan");

    assert_eq!(plan.selections().len(), 1);
    let selected = plan.primary().expect("primary");
    assert_eq!(selected.instrument().company.normalized_sector(), "defense");
    assert!(selected.fundamental_price_available());
}

#[test]
fn complete_disruption_exposure_reprices_and_changes_valuation_evidence() {
    let classifications = vec![classified(
        "market-a",
        "hegemony",
        "heavy_industry",
        EconomySectorRoleV1::Manufacturing,
        Some(3_600_000_000),
        Some(1_200_000_000),
        Some(60_000),
        '5',
        'e',
    )];
    let batch = project(classifications.clone(), &[]);
    let base = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &BTreeMap::new(),
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("base plan");
    let instrument_id = batch.companies[0]
        .instrument
        .instrument_spec
        .instrument_id()
        .to_owned();
    let disruption =
        project_industry_disruption_from_observations_v1(vec![IndustryDisruptionObservationV1 {
            market_id: "market-a".to_owned(),
            industry_id: "heavy_industry".to_owned(),
            monthly_income_minor_units: Some(3_600_000_000),
            remaining_disrupted_days_milli: Some(60_000),
            permanent_damage_minor_units: Some(1_000_000_000_000),
            restart_cost_minor_units: Some(500_000_000_000),
            functional: false,
            disrupted: true,
        }])
        .expect("complete disruption");
    let mut disruptions = BTreeMap::new();
    disruptions.insert(instrument_id, disruption);
    let repriced = plan_npc_equity_bootstrap_v1(
        &batch.companies,
        &disruptions,
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        valuation_policy(),
    )
    .expect("repriced plan");

    let base_selection = base.primary().expect("base primary");
    let repriced_selection = repriced.primary().expect("repriced primary");
    assert!(repriced_selection.fundamental_price_available());
    assert!(repriced_selection.reference_price().raw() < base_selection.reference_price().raw());
    assert_ne!(
        base_selection.valuation_evidence_hash(),
        repriced_selection.valuation_evidence_hash()
    );
    let evidence = NpcEquityBootstrapDisruptionEvidenceV1::from_projection(
        disruptions.values().next().expect("disruption"),
    );
    assert_eq!(evidence.facilities.len(), 1);
    assert_eq!(
        evidence.facilities[0].facility_id(),
        "market-a:heavy_industry"
    );
}

#[test]
fn fallback_company_and_valuation_evidence_match_frozen_vectors() {
    let company = CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        "hegemony".to_owned(),
        "manufacturing".to_owned(),
        None,
        0,
        "sxb.company.equity.fallback".to_owned(),
    )
    .expect("fallback company");
    let source_hash = fixed('a');
    let plan = fallback_npc_equity_bootstrap_v1(
        &company,
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        1,
        &source_hash,
    )
    .expect("fallback plan");
    let selection = plan.primary().expect("fallback primary");

    assert!(!selection.fundamental_price_available());
    assert_eq!(selection.reference_price(), price(FALLBACK_RAW));
    assert_eq!(
        selection.liquidity_policy(),
        NpcEquityBootstrapLiquidityPolicyV1::defaults()
    );
    assert_eq!(
        selection.company_id(),
        "5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f"
    );
    assert_eq!(
        selection.company_evidence_hash(),
        "14cfdb451e7a6845acad3e4c8f3d6b98bd7ea324b257ad435175b3afce59d471"
    );
    assert_eq!(
        selection.valuation_evidence_hash(),
        "6300ee3476a59bec172c49775c398a7a363f289084acd37079d92d8e34b7d699"
    );
    assert_eq!(
        selection.selection_hash(),
        "cd2310ac35545742dd02ba8671ddda713cf993ac0a75a9d0ae3f206cfd162ca8"
    );
    assert_eq!(
        plan.plan_hash(),
        "27dc0d6ec32c481227c4b363a05e087cc472c66e86477fd3963e4088b116cc33"
    );
}

#[test]
fn fallback_market_selection_is_stable_and_rejects_empty_collections() {
    let markets = vec![
        NpcEquityBootstrapFallbackMarketFactV1 {
            market_id: "market-b".to_owned(),
            faction_id: "Hegemony Prime".to_owned(),
            source_evidence_hash: fixed('b'),
            player_owned: false,
            observed_industry_ids: vec!["Heavy Industry".to_owned()],
            declared_industry_ids: Vec::new(),
        },
        NpcEquityBootstrapFallbackMarketFactV1 {
            market_id: "market-a".to_owned(),
            faction_id: "Hegemony Prime".to_owned(),
            source_evidence_hash: fixed('c'),
            player_owned: false,
            observed_industry_ids: vec!["Heavy--Industry".to_owned()],
            declared_industry_ids: Vec::new(),
        },
        NpcEquityBootstrapFallbackMarketFactV1 {
            market_id: "player-market".to_owned(),
            faction_id: "player".to_owned(),
            source_evidence_hash: fixed('d'),
            player_owned: true,
            observed_industry_ids: vec!["industry".to_owned()],
            declared_industry_ids: Vec::new(),
        },
    ];
    let selected = select_npc_equity_bootstrap_fallback_v1(&markets).expect("fallback");
    assert_eq!(selected.market_id, "market-a");
    assert_eq!(selected.company.normalized_sector(), "heavy-industry");
    assert_eq!(
        selected.company.display_name_key(),
        "sxb.company.equity.6840c6e72d2d336e31898fc7"
    );
    assert_eq!(selected.source_evidence_hash, fixed('c'));

    let empty = select_npc_equity_bootstrap_fallback_v1(&[]).expect_err("empty fallback");
    assert_eq!(
        empty.diagnostic_code(),
        "SXB-NPC-BOOTSTRAP-FALLBACK-MARKETS"
    );
}

#[test]
fn empty_plan_and_duplicate_instruments_fail_closed() {
    let empty = NpcEquityBootstrapPlanV1::new(Vec::new()).expect("empty plan");
    assert!(!empty.has_selection());
    assert_eq!(
        empty.plan_hash(),
        "9341756f95c032af6ab1f0da2c5d6d2a6576353203157dd4c71ce69b5ffef668"
    );
    assert_eq!(
        empty.primary().expect_err("empty primary").code(),
        NpcEquityBootstrapErrorCodeV1::EmptyPlan
    );

    let company = CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        "hegemony".to_owned(),
        "manufacturing".to_owned(),
        None,
        0,
        "sxb.company.equity.fallback".to_owned(),
    )
    .expect("company");
    let fallback = fallback_npc_equity_bootstrap_v1(
        &company,
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1,
        1,
        &fixed('a'),
    )
    .expect("fallback")
    .primary()
    .expect("selection")
    .clone();
    let duplicate = NpcEquityBootstrapSelectionV1::new(
        fallback.instrument().clone(),
        fallback.reference_price(),
        fallback.shares_outstanding_units(),
        fallback.liquidity_policy(),
        !fallback.fundamental_price_available(),
        fixed('b'),
        fixed('c'),
    )
    .expect("duplicate selection");
    assert_eq!(
        NpcEquityBootstrapPlanV1::new(vec![fallback, duplicate])
            .expect_err("duplicate instrument")
            .code(),
        NpcEquityBootstrapErrorCodeV1::DuplicateInstrument
    );
}

#[test]
fn invalid_day_shares_lot_price_and_hash_fail_closed() {
    let company = CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        "hegemony".to_owned(),
        "manufacturing".to_owned(),
        None,
        0,
        "sxb.company.equity.fallback".to_owned(),
    )
    .expect("company");
    let day = fallback_npc_equity_bootstrap_v1(
        &company,
        &[],
        -1,
        price(FALLBACK_RAW),
        10,
        1,
        &fixed('a'),
    )
    .expect_err("negative day");
    assert_eq!(day.code(), NpcEquityBootstrapErrorCodeV1::InvalidInput);
    let shares = fallback_npc_equity_bootstrap_v1(
        &company,
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        0,
        1,
        &fixed('a'),
    )
    .expect_err("zero shares");
    assert_eq!(shares.diagnostic_code(), "SXB-NPC-BOOTSTRAP-SHARES");
    let lot = fallback_npc_equity_bootstrap_v1(
        &company,
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        10,
        0,
        &fixed('a'),
    )
    .expect_err("zero lot");
    assert_eq!(lot.diagnostic_code(), "SXB-NPC-BOOTSTRAP-LOT-SIZE");
    let hash = fallback_npc_equity_bootstrap_v1(
        &company,
        &[],
        LISTING_DAY,
        price(FALLBACK_RAW),
        10,
        1,
        "not-a-hash",
    )
    .expect_err("bad hash");
    assert_eq!(hash.diagnostic_code(), "SXB-NPC-BOOTSTRAP-HASH");
    assert!(Price::from_raw(0).is_err());
}

#[test]
fn bootstrap_lifecycle_policy_matches_frozen_hash_and_values() {
    let policy = bootstrap_npc_equity_lifecycle_policy_v1().expect("lifecycle policy");
    assert_eq!(
        policy.policy_hash(),
        "ec5422d6b696971233fa09b9b5594bc9b3bcc79359031310b0f933b3355c179d"
    );
    assert_eq!(policy.policy_version(), "equity-bootstrap-v1");
    assert_eq!(policy.stale_after_game_days(), 365);
    assert_eq!(policy.suspension_coverage_threshold().ppm(), 500_000);
    assert_eq!(policy.delist_review_coverage_threshold().ppm(), 200_000);
}
