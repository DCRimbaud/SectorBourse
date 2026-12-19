//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/equity_valuation.rs
//! Crate：sxb-application
//!
//! 职责：
//!   以确定性内存输入验证股权估值组件、覆盖率估算、相对混合、生命周期门控、置信度、状态、规范哈希和冻结关键向量。
//!
//! 边界与不变量：
//!   测试不读取游戏、存档、JNI 或 ABI，不修改输入；所有余额与价格断言均为整数定点值。
//!
//! 失败语义：
//!   任何冻结向量偏差、缺失原因、错误状态、非法舍入或哈希漂移都会使测试失败。
//!
//! 已知风险：
//!   这些向量覆盖当前契约边界，但不替代后续 ABI 接线和提交快照集成测试。
//!
//! 最近修改：2026-12-19 21:48:53 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(
    clippy::arithmetic_side_effects,
    clippy::expect_used,
    clippy::too_many_arguments,
    clippy::unwrap_used
)]

use sxb_application::{
    EquityValuationCandidateV1, EquityValuationConfidencePolicyV1, EquityValuationEarningsPolicyV1,
    EquityValuationErrorV1, EquityValuationInputV1, EquityValuationLifecycleGateV1,
    EquityValuationLifecycleV1, EquityValuationMetricV1, EquityValuationPolicyV1,
    EquityValuationProjectionV1, EquityValuationRelativePolicyV1, EquityValuationRevenuePolicyV1,
    EquityValuationServiceV1, FairValueRangeV1, RelativeValuationInputV1, ValuationArithmeticV1,
    ValuationCandidateStatusV1, ValuationMethodKindV1, ValuationQualityV1, ValuationReasonCodeV1,
};
use sxb_corporate::{
    HistoryMaturity, InstrumentLifecycle, MarketExistence, ObservationQuality, OwnershipReview,
};
use sxb_market::{InstrumentKind, InstrumentStatus};
use sxb_types::{Price, RatePpm};

const DEFAULT_POLICY_HASH: &str =
    "e75d91272bd7df407f3f00463eff3b7c790d1bb3dd9b624500e1a17ac73d60ed";
const ALTERNATE_POLICY_HASH: &str =
    "3bc15547d856184333c6a3de93758ceec1cd5d990f1d4376cafb860f179b52c5";

fn rate(ppm: i64) -> RatePpm {
    RatePpm::from_ppm(ppm).expect("general rate")
}

fn unit_rate(ppm: i64) -> RatePpm {
    RatePpm::from_unit_interval(ppm).expect("unit rate")
}

fn price(raw: i64) -> Price {
    Price::from_raw(raw).expect("price")
}

fn metric(
    (known_sum, source_count, present_source_count): (i64, i32, i32),
) -> EquityValuationMetricV1 {
    EquityValuationMetricV1::new(known_sum, source_count, present_source_count).expect("metric")
}

fn default_policy() -> EquityValuationPolicyV1 {
    EquityValuationPolicyV1::default_policy().expect("default policy")
}

fn alternate_policy() -> EquityValuationPolicyV1 {
    let standard = default_policy();
    let earnings = EquityValuationEarningsPolicyV1::new(
        rate(20_000_000),
        rate(8_000_000),
        rate(40_000_000),
        unit_rate(200_000),
        unit_rate(600_000),
        12,
    )
    .expect("alternate earnings");
    EquityValuationPolicyV1::new(
        "equity-fundamental-v1-alt",
        Some(earnings),
        standard.revenue().copied(),
        standard.book_value().copied(),
        standard.relative(),
        standard.lifecycle(),
        standard.confidence(),
    )
    .expect("alternate policy")
}

fn healthy_lifecycle(company_id: &str, state_hash: &str) -> EquityValuationLifecycleV1 {
    EquityValuationLifecycleV1::new(
        company_id.to_owned(),
        0,
        state_hash.to_owned(),
        true,
        MarketExistence::Present,
        ObservationQuality::Valid,
        HistoryMaturity::Mature,
        OwnershipReview::None,
        InstrumentLifecycle::Active,
        false,
    )
    .expect("healthy lifecycle")
}

fn projection(
    company_id: &str,
    instrument_id: &str,
    projection_hash: &str,
    status: InstrumentStatus,
    income: (i64, i32, i32),
    upkeep: (i64, i32, i32),
    disruption: (i64, i32, i32),
) -> EquityValuationProjectionV1 {
    EquityValuationProjectionV1::new(
        company_id.to_owned(),
        0,
        projection_hash.to_owned(),
        instrument_id.to_owned(),
        InstrumentKind::Stock,
        status,
        price(100),
        metric(income),
        metric(upkeep),
        metric(disruption),
    )
    .expect("projection")
}

fn valuation_input(
    company_id: &str,
    instrument_id: &str,
    projection_hash: &str,
    lifecycle_hash: &str,
    income: (i64, i32, i32),
    upkeep: (i64, i32, i32),
    disruption: (i64, i32, i32),
    shares: i64,
    assets: Option<i64>,
    liabilities: Option<i64>,
    relative: Option<RelativeValuationInputV1>,
) -> EquityValuationInputV1 {
    EquityValuationInputV1::new(
        projection(
            company_id,
            instrument_id,
            projection_hash,
            InstrumentStatus::Active,
            income,
            upkeep,
            disruption,
        ),
        healthy_lifecycle(company_id, lifecycle_hash),
        shares,
        assets,
        liabilities,
        relative,
    )
    .expect("valuation input")
}

fn relative(
    sector_pe: Option<i64>,
    sector_samples: i32,
    index_pe: Option<i64>,
    index_samples: i32,
) -> RelativeValuationInputV1 {
    RelativeValuationInputV1::new(
        sector_pe.map(rate),
        sector_samples,
        index_pe.map(rate),
        index_samples,
    )
    .expect("relative input")
}

fn assert_component(
    candidate: &EquityValuationCandidateV1,
    kind: ValuationMethodKindV1,
    configured_weight: i64,
    normalized_weight: i64,
    applied_multiple: i64,
    range: (i64, i64, i64),
    component_hash: &str,
) {
    let component = candidate
        .components()
        .iter()
        .find(|component| component.kind() == kind)
        .expect("component");
    assert_eq!(component.configured_weight().ppm(), configured_weight);
    assert_eq!(component.normalized_weight().ppm(), normalized_weight);
    assert_eq!(component.applied_multiple().ppm(), applied_multiple);
    assert_eq!(
        component.value_range(),
        FairValueRangeV1::new(price(range.0), price(range.1), price(range.2))
            .expect("expected range")
    );
    assert_eq!(component.component_hash(), component_hash);
}

fn assert_reasons(candidate: &EquityValuationCandidateV1, expected: &[ValuationReasonCodeV1]) {
    assert_eq!(candidate.reason_codes(), expected);
}

#[test]
fn equity_valuation_default_alternate_and_relative_hashes_match_frozen_contract_vectors() {
    let policy = default_policy();
    assert_eq!(policy.policy_hash(), DEFAULT_POLICY_HASH);
    assert_eq!(policy.total_configured_weight_ppm(), 1_000_000);
    assert_eq!(
        policy.earnings().expect("earnings").base_multiple().ppm(),
        18_000_000
    );

    let relative = relative(Some(18_000_000), 8, None, 0);
    assert_eq!(
        relative.relative_input_hash(),
        "a12a24d3f3acf0888ee98657bcfb077d08975b2007465e832b82d054ecc76f7c"
    );
    assert_eq!(alternate_policy().policy_hash(), ALTERNATE_POLICY_HASH);
}

#[test]
fn equity_valuation_profitable_company_matches_frozen_candidate_vector() {
    let policy = default_policy();
    let service = EquityValuationServiceV1::new(policy.clone());
    let input = valuation_input(
        "5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f",
        "eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410",
        "3b6edfc88999704e91536744d10b045e40b9506221e7b9a6b45ee073c5ca7c4d",
        "ca2afd2f328592584f72b690586128b743c8b7dc6dd62fdfe8d378959ab249a9",
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (0, 1, 1),
        1_000,
        Some(10_000_000),
        Some(2_000_000),
        Some(relative(Some(20_000_000), 10, Some(16_000_000), 20)),
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(
        input.input_hash(),
        "4c1a26b6801dead69575ea23143f4aa91d10b31721814e0cfa8911d1d7f7adbe"
    );
    assert_eq!(
        candidate.candidate_hash(),
        "417412a638c7de6ed0de234aad674c1d1bb113288aa4d385775f7624c58e246c"
    );
    assert_eq!(candidate.policy_hash(), DEFAULT_POLICY_HASH);
    assert_eq!(
        candidate.status(),
        ValuationCandidateStatusV1::QuoteCandidate
    );
    assert_eq!(candidate.quality(), ValuationQualityV1::High);
    assert_eq!(candidate.confidence().ppm(), 900_000);
    assert!(candidate.quote_eligible());
    assert_eq!(
        candidate.fair_value_range(),
        Some(FairValueRangeV1::new(price(87_800), price(110_300), price(132_900)).expect("range"))
    );
    assert_eq!(candidate.mark_price(), Some(price(110_300)));
    assert_eq!(candidate.components().len(), 3);
    assert_component(
        &candidate,
        ValuationMethodKindV1::OperatingCashFlow,
        600_000,
        600_000,
        18_200_000,
        (139_800, 174_700, 209_700),
        "024cec5d09c8501078c56f2c8fa4c8d7743cbaa990b296d2331b1befed995c05",
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::Revenue,
        250_000,
        250_000,
        1_500_000,
        (12_600, 18_000, 23_400),
        "03d420b909544fab700636190f7902985e584b8a9a8e2256527b727d270d087c",
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::BookValue,
        150_000,
        150_000,
        800_000,
        (4_800, 6_400, 8_000),
        "a590d3d6f30b3419c378dd64da14ef6a0e13e6766e612419771eea9c23bd2774",
    );
    assert_reasons(
        &candidate,
        &[
            ValuationReasonCodeV1::OperatingCashFlowAvailable,
            ValuationReasonCodeV1::RevenueAvailable,
            ValuationReasonCodeV1::BookValueAvailable,
            ValuationReasonCodeV1::RelativeSectorApplied,
            ValuationReasonCodeV1::RelativeIndexApplied,
        ],
    );

    let mut reversed_components = candidate.components().to_vec();
    reversed_components.reverse();
    let mut reversed_reasons = candidate.reason_codes().to_vec();
    reversed_reasons.reverse();
    reversed_reasons.push(ValuationReasonCodeV1::RevenueAvailable);
    let rebuilt = EquityValuationCandidateV1::new(
        &input,
        &policy,
        candidate.status(),
        candidate.quality(),
        candidate.confidence(),
        candidate.fair_value_range(),
        candidate.mark_price(),
        reversed_components,
        reversed_reasons,
    )
    .expect("rebuilt candidate");
    assert_eq!(rebuilt.candidate_hash(), candidate.candidate_hash());
}

#[test]
fn equity_valuation_negative_cash_flow_falls_back_to_revenue_and_book_value() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let input = valuation_input(
        "3195a4ff0e0b419539cf23d37af7dc7693567c3ad436f73c7bbc3a5fd4693844",
        "eq.3195a4ff0e0b419539cf23d37af7dc7693567c3ad436f73c7bbc3a5fd4693",
        "f3d38ab7a3ce1c5d71d8ec294c1ee12737e04826c5ef14f40645e83775af406d",
        "f4bb143c3e26e5c7361df90d2049d10ac8067861e2ef9f9e504ff5c1a9e60d90",
        (100_000, 1, 1),
        (250_000, 1, 1),
        (0, 1, 1),
        1_000,
        Some(5_000_000),
        Some(1_000_000),
        None,
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(
        candidate.candidate_hash(),
        "ed7014b6b1845a77d6d3c3bd975ad53acdb4d82f746f3d189523aec621b2d072"
    );
    assert_eq!(
        candidate.status(),
        ValuationCandidateStatusV1::QuoteCandidate
    );
    assert_eq!(candidate.quality(), ValuationQualityV1::Low);
    assert_eq!(candidate.confidence().ppm(), 360_000);
    assert_eq!(
        candidate.fair_value_range(),
        Some(FairValueRangeV1::new(price(1_700), price(2_300), price(2_900)).expect("range"))
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::Revenue,
        250_000,
        625_000,
        1_500_000,
        (1_300, 1_800, 2_300),
        "3a28ce7f696622ad6e95643d7dc89f7eea22c38b49cb25a3c571b20dfe80df21",
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::BookValue,
        150_000,
        375_000,
        800_000,
        (2_400, 3_200, 4_000),
        "1f0003c8c011288732b6176792f9f64081959bc71e093f436a5e56b3cd91abc2",
    );
    assert_reasons(
        &candidate,
        &[
            ValuationReasonCodeV1::OperatingCashFlowNonPositive,
            ValuationReasonCodeV1::RevenueAvailable,
            ValuationReasonCodeV1::BookValueAvailable,
        ],
    );
}

#[test]
fn equity_valuation_partial_coverage_preserves_reasons_and_normalized_weights() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let input = valuation_input(
        "58f78a89709a5412e95135ee90db82088ca71f749f70fba07f30d97cb525e126",
        "eq.58f78a89709a5412e95135ee90db82088ca71f749f70fba07f30d97cb525e",
        "2873b2722e54ce23feda00f816673144a15eb5577f644c082ca34d39fdfc0fe2",
        "99cd38138c2f0115c4b53564cea413962106f20f5a2448aca9a34ecec40ef314",
        (900_000, 2, 1),
        (100_000, 2, 1),
        (0, 2, 2),
        1_000,
        None,
        None,
        None,
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(
        input.input_hash(),
        "5b4fa5c70be316688db9f756180dbff8cb0064d7a3707d1d63b84c97e4a41033"
    );
    assert_eq!(
        candidate.candidate_hash(),
        "b13ac6c84767cb18dc65bc258058534b3d3c2c140dd92465e9b3b004aa8c57d7"
    );
    assert_eq!(
        candidate.status(),
        ValuationCandidateStatusV1::QuoteCandidate
    );
    assert_eq!(candidate.quality(), ValuationQualityV1::Medium);
    assert_eq!(candidate.confidence().ppm(), 665_000);
    assert_eq!(
        candidate.fair_value_range(),
        Some(FairValueRangeV1::new(price(201_900), price(253_500), price(305_100)).expect("range"))
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::OperatingCashFlow,
        600_000,
        705_882,
        18_000_000,
        (276_500, 345_600, 414_700),
        "a79c5cc5adc5e1d5e81950424b790a5e4a3f61c2fd48f374932636da3a42b2cf",
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::Revenue,
        250_000,
        294_118,
        1_500_000,
        (22_700, 32_400, 42_100),
        "812963568b1beb834206441986c4788a4fd9e613d70a733b51afbde393196ddb",
    );
    assert_reasons(
        &candidate,
        &[
            ValuationReasonCodeV1::OperatingCashFlowAvailable,
            ValuationReasonCodeV1::IncomeCoveragePartial,
            ValuationReasonCodeV1::UpkeepCoveragePartial,
            ValuationReasonCodeV1::RevenueAvailable,
            ValuationReasonCodeV1::BalanceSheetUnavailable,
        ],
    );
}

#[test]
fn equity_valuation_extreme_relative_pe_is_clamped_and_matches_frozen_vector() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let input = valuation_input(
        "7d1229ccf994d3cd7d18c1429479fdd86226ba2ada03535b22a95e7762fa8e1f",
        "eq.7d1229ccf994d3cd7d18c1429479fdd86226ba2ada03535b22a95e7762fa8",
        "104f23ffe8b80d90e9ff10938184072ca258f5c5c98b070dedc455b203b0201c",
        "3a1234d569a0c4765cea4822108bfb4d6359ebcc0d88b687a6eed74804eba3c3",
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (0, 1, 1),
        1_000,
        None,
        None,
        Some(relative(Some(100_000_000), 10, Some(100_000_000), 20)),
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(candidate.confidence().ppm(), 765_000);
    assert_eq!(candidate.quality(), ValuationQualityV1::High);
    assert_eq!(
        candidate.candidate_hash(),
        "847f5877f70837c98c786f89e93817f225a4d683dd8dff12fee14e9d572dc438"
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::OperatingCashFlow,
        600_000,
        705_882,
        40_000_000,
        (307_200, 384_000, 460_800),
        "f8e66acf789196cecfcc0b971806e69dce676defab8dc7941c1ecf964efdaf93",
    );
    assert!(candidate
        .reason_codes()
        .contains(&ValuationReasonCodeV1::RelativeMultipleClamped));
}

#[test]
fn equity_valuation_fixed_point_overflow_drops_only_affected_method() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let input = valuation_input(
        "5fb8a7cd029da551b63d079a89584684582ccef01b340ae771ddfecf78767d91",
        "eq.5fb8a7cd029da551b63d079a89584684582ccef01b340ae771ddfecf78767",
        "24142d4913fcd216ed6be50aa6cbcbf67056de8d1c39e47c63dc28e5b5046f10",
        "fd0a1e749ccca358ceb7d835db5e475f0df9ed343ab024d33cb0337fabf52373",
        (i64::MAX, 1, 1),
        (i64::MIN, 1, 1),
        (0, 1, 1),
        i64::MAX,
        None,
        None,
        None,
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(
        input.input_hash(),
        "f1e00dabf37f584b61e29b8fe07b8fb886aaeb3d8c36762db82e1ce5bc3a4d49"
    );
    assert_eq!(candidate.status(), ValuationCandidateStatusV1::MarkOnly);
    assert_eq!(candidate.quality(), ValuationQualityV1::Low);
    assert_eq!(candidate.confidence().ppm(), 125_000);
    assert_eq!(
        candidate.fair_value_range(),
        Some(FairValueRangeV1::new(price(100), price(100), price(100)).expect("range"))
    );
    assert_eq!(candidate.mark_price(), Some(price(100)));
    assert_eq!(candidate.components().len(), 1);
    assert_component(
        &candidate,
        ValuationMethodKindV1::Revenue,
        250_000,
        1_000_000,
        1_500_000,
        (100, 100, 100),
        "5182a5da4f78909bb845681f263488567856f9f62711ddc280c66de29f5fab72",
    );
    assert_reasons(
        &candidate,
        &[
            ValuationReasonCodeV1::RevenueAvailable,
            ValuationReasonCodeV1::BalanceSheetUnavailable,
            ValuationReasonCodeV1::FixedPointOverflow,
        ],
    );
    assert_eq!(
        candidate.candidate_hash(),
        "e73f6e845a4271db9039bec78b278b440434a5aa73d07486c946a85cd5a05be5"
    );
}

#[test]
fn equity_valuation_lifecycle_block_retains_mark_and_matches_frozen_vector() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let company_id = "2b5e3243bc050742287d5e2c9713d429e4f718c25c3c8469ed829dd692805237";
    let input = EquityValuationInputV1::new(
        projection(
            company_id,
            "eq.2b5e3243bc050742287d5e2c9713d429e4f718c25c3c8469ed829dd692805",
            "436e484306411cb528a97b0d933eef068cdc0d3ac18b185cca4e3bbecd6a950e",
            InstrumentStatus::Active,
            (1_000_000, 1, 1),
            (200_000, 1, 1),
            (0, 1, 1),
        ),
        EquityValuationLifecycleV1::new(
            company_id.to_owned(),
            0,
            "87c80740174a006c3ffff5e6bfe0a6d6886f7f890d197a95e0d3c518b83c6156".to_owned(),
            false,
            MarketExistence::Present,
            ObservationQuality::Valid,
            HistoryMaturity::ColdStart,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            true,
        )
        .expect("lifecycle"),
        1_000,
        Some(10_000_000),
        Some(2_000_000),
        None,
    )
    .expect("input");
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(
        candidate.candidate_hash(),
        "2c39c9ee9160d3847cc49990e9c72c641cdc4d3985a1743c5bd23f15cf508329"
    );
    assert_eq!(candidate.status(), ValuationCandidateStatusV1::MarkOnly);
    assert_eq!(candidate.quality(), ValuationQualityV1::Medium);
    assert_eq!(candidate.confidence().ppm(), 650_000);
    assert_eq!(candidate.mark_price(), Some(price(109_100)));
    assert!(!candidate.quote_eligible());
    assert_reasons(
        &candidate,
        &[
            ValuationReasonCodeV1::OperatingCashFlowAvailable,
            ValuationReasonCodeV1::RevenueAvailable,
            ValuationReasonCodeV1::BookValueAvailable,
            ValuationReasonCodeV1::LifecycleNotListed,
            ValuationReasonCodeV1::LifecycleHistoryNotMature,
            ValuationReasonCodeV1::LifecycleBlockersPresent,
        ],
    );
}

#[test]
fn equity_valuation_zero_and_negative_net_assets_are_excluded_without_hiding_other_methods() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let company_id = "34217632f7e6a1e8811bc644c0730aa81cf970a3ccc99f8e56345b1bbc16c31f";
    let instrument_id = "eq.34217632f7e6a1e8811bc644c0730aa81cf970a3ccc99f8e56345b1bbc16c";
    let projection_hash = "eb9c95919d56acc816aa8da4d405ee620de9100f82ed898d3f9d469917728eaf";
    let lifecycle_hash = "bd5fd9ec063733a54e6999d259862da2976aa9d36b2d7ae51dde47ff2c94cf2f";

    for (assets, liabilities, input_hash, candidate_hash) in [
        (
            1_000_000,
            1_000_000,
            "6c379690ce0667cc85a5abef5e51f96ba52ce2aff03aa53744baa45ebd092ad0",
            "9efaf2bb80875db870ab442119557710363bc5acd70ba0822ce935a993688ce2",
        ),
        (
            1_000_000,
            2_000_000,
            "0f1920332dfa6d46896156a855e250b3e8d806d37dbacacc7556b752565d19f1",
            "27307eb4c6e6901263f5744c4af4952728fa61012835d76ec874149524a9f958",
        ),
    ] {
        let input = valuation_input(
            company_id,
            instrument_id,
            projection_hash,
            lifecycle_hash,
            (400_000, 1, 1),
            (100_000, 1, 1),
            (0, 1, 1),
            1_000,
            Some(assets),
            Some(liabilities),
            None,
        );
        let candidate = service.evaluate(&input).expect("candidate");
        assert_eq!(input.input_hash(), input_hash);
        assert_eq!(candidate.candidate_hash(), candidate_hash);
        assert!(!candidate
            .components()
            .iter()
            .any(|component| component.kind() == ValuationMethodKindV1::BookValue));
        assert_eq!(candidate.components().len(), 2);
        assert!(candidate
            .reason_codes()
            .contains(&ValuationReasonCodeV1::BookValueNonPositive));
    }
}

#[test]
fn equity_valuation_no_usable_method_returns_insufficient_data_vector() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let input = valuation_input(
        "c8e2b3a3a049c6467786e1c7baafc635c456e4ed09b0503746b229c621da4c2c",
        "eq.c8e2b3a3a049c6467786e1c7baafc635c456e4ed09b0503746b229c621da4",
        "c0b73fce12c1412c76b66a37b759df5c27ce43bea2a0af9ae2123840cc3f11bf",
        "70c64b31af7f689bc0828dc068812989ec673a40f83fe4aaefdbf7a3d25fd7d3",
        (0, 1, 1),
        (100_000, 1, 1),
        (0, 1, 1),
        1_000,
        None,
        None,
        None,
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(
        candidate.candidate_hash(),
        "f4a9790f8146e6d7197899ec209de0077db75a0f9b2a0fc9ba74266f45290a69"
    );
    assert_eq!(
        candidate.status(),
        ValuationCandidateStatusV1::InsufficientData
    );
    assert_eq!(candidate.quality(), ValuationQualityV1::Insufficient);
    assert_eq!(candidate.confidence().ppm(), 0);
    assert_eq!(candidate.fair_value_range(), None);
    assert_eq!(candidate.mark_price(), None);
    assert!(candidate.components().is_empty());
    assert_reasons(
        &candidate,
        &[
            ValuationReasonCodeV1::OperatingCashFlowNonPositive,
            ValuationReasonCodeV1::RevenueNonPositive,
            ValuationReasonCodeV1::BalanceSheetUnavailable,
            ValuationReasonCodeV1::NoUsableValuationMethod,
        ],
    );
}

#[test]
fn equity_valuation_alternate_policy_changes_hashes_and_matches_frozen_vector() {
    let service = EquityValuationServiceV1::new(alternate_policy());
    let input = valuation_input(
        "f372afe922c91fd12c8d5ae78457caab3f9ed28cd2990805517ca3b1c2882308",
        "eq.f372afe922c91fd12c8d5ae78457caab3f9ed28cd2990805517ca3b1c2882",
        "c32fa9284dc7ddbfb4a7b97493e6ab71c047089a0a4ff890b97418981ea87bf8",
        "94f4cc182c61e95730feb1e8ac99295a7d4fdf0d046b8128e53c574aef522c5a",
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (0, 1, 1),
        1_000,
        Some(10_000_000),
        Some(2_000_000),
        None,
    );
    let candidate = service.evaluate(&input).expect("candidate");

    assert_eq!(candidate.policy_hash(), ALTERNATE_POLICY_HASH);
    assert_eq!(
        input.input_hash(),
        "38f1e26c13857f9a1ba86c9b9bf4e7bfe19a0f5190aa543a892397dbbd5df740"
    );
    assert_eq!(
        candidate.candidate_hash(),
        "2db29782978d0c6e3fc6a2e8d760d82491b1714e1717a808b2fdb732464aa92e"
    );
    assert_eq!(
        candidate.fair_value_range(),
        Some(FairValueRangeV1::new(price(96_000), price(120_700), price(145_300)).expect("range"))
    );
    assert_component(
        &candidate,
        ValuationMethodKindV1::OperatingCashFlow,
        600_000,
        600_000,
        20_000_000,
        (153_600, 192_000, 230_400),
        "17fbb7bb502748fb8440da7ae5b0d61aa3061b0b216532e509213174a7797215",
    );
}

#[test]
fn equity_valuation_batch_order_is_stable_and_matches_frozen_hash_vector() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let first = valuation_input(
        "381236ad38e7d9079b0e2aa594abd4d0f7a4b0e4bfd4448f617fc9278cd3fb03",
        "eq.381236ad38e7d9079b0e2aa594abd4d0f7a4b0e4bfd4448f617fc9278cd3f",
        "ee4196ec2ef014a6ff7f2b56a5224b8b56ca087837749be62dc2fa18ee7e1f87",
        "f96724225b3179dec00c5a38d4970c1b8c13ddba3f412d73207c31ab9059dba1",
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (0, 1, 1),
        1_000,
        Some(10_000_000),
        Some(2_000_000),
        None,
    );
    let second = valuation_input(
        "55dadb698b7908a3500d7948490ccc94ab7c7eafc34cd6618f676288618f28a2",
        "eq.55dadb698b7908a3500d7948490ccc94ab7c7eafc34cd6618f676288618f2",
        "ed4c59e712028fbd7d764b32e2cdbcf037a01388f5c876ad681c0e0fd3235a68",
        "584011c7cf7e025bddc1968ff869fd08474b1a36f117adbc9c7b911c60d11b1d",
        (500_000, 1, 1),
        (100_000, 1, 1),
        (0, 1, 1),
        2_000,
        Some(8_000_000),
        Some(3_000_000),
        None,
    );
    let forward = service
        .evaluate_batch(&[first.clone(), second.clone()])
        .expect("forward batch");
    let reverse = service
        .evaluate_batch(&[second, first])
        .expect("reverse batch");

    assert_eq!(
        forward.batch_hash(),
        "fcf3d17e993618214540224a67f652d1062eb3c91d2021436d76719c4830af37"
    );
    assert_eq!(forward.batch_hash(), reverse.batch_hash());
    assert_eq!(forward.size(), 2);
    assert_eq!(
        forward.candidates()[0].candidate_hash(),
        "dcd034402c45f4b44cdd9bedd2853ea4faa3d042ee6ad900c09429efbf34a61a"
    );
    assert_eq!(
        forward.candidates()[1].candidate_hash(),
        "4e7163e0c3e6d4ee86b57f4d3fb47ae36fa7fe252bcdabd125f395ac64171929"
    );
    assert_eq!(
        forward.candidates()[0].input_hash(),
        "a6d88c8ea23ca3611348bee76a0cd53c3615bc33fe7754e729234005fd09e765"
    );
    assert_eq!(
        forward.candidates()[1].input_hash(),
        "6d743338477b517a21240b0293ab2f01689cc94875bd24d7b1cd34989e6e3f4b"
    );
}

#[test]
fn equity_valuation_arithmetic_uses_half_away_rounding_and_weighted_normalization() {
    assert_eq!(
        ValuationArithmeticV1::half_away_from_zero_divide(5, 2),
        Some(3)
    );
    assert_eq!(
        ValuationArithmeticV1::half_away_from_zero_divide(-5, 2),
        Some(-3)
    );
    assert_eq!(
        ValuationArithmeticV1::half_away_from_zero_divide(1, 3),
        Some(0)
    );
    assert_eq!(
        ValuationArithmeticV1::half_away_from_zero_divide(-1, 3),
        Some(0)
    );
    assert_eq!(
        ValuationArithmeticV1::half_away_from_zero_divide(1, 0),
        None
    );

    let partial_negative = EquityValuationMetricV1::new(-1, 5, 2).expect("metric");
    assert_eq!(
        ValuationArithmeticV1::coverage_adjusted_sum(partial_negative),
        Some(-3)
    );
    let no_sources = EquityValuationMetricV1::new(0, 0, 0).expect("metric");
    assert_eq!(
        ValuationArithmeticV1::coverage_adjusted_sum(no_sources),
        None
    );
    assert_eq!(
        ValuationArithmeticV1::normalize_weights(&[1, 1, 1]).expect("weights"),
        vec![333_333, 333_333, 333_334]
    );
    assert_eq!(
        ValuationArithmeticV1::normalize_weights(&[600_000, 250_000]).expect("weights"),
        vec![705_882, 294_118]
    );

    let raw_tick =
        ValuationArithmeticV1::capitalize_range(5, 1, rate(500_000), unit_rate(0), 1, price(1))
            .expect("range");
    assert_eq!(
        (
            raw_tick.low().raw(),
            raw_tick.base().raw(),
            raw_tick.high().raw()
        ),
        (3, 3, 3)
    );
    let tick_two =
        ValuationArithmeticV1::capitalize_range(5, 1, rate(500_000), unit_rate(0), 1, price(2))
            .expect("range");
    assert_eq!(
        (
            tick_two.low().raw(),
            tick_two.base().raw(),
            tick_two.high().raw()
        ),
        (4, 4, 4)
    );
    assert_eq!(
        ValuationArithmeticV1::capitalize_range(
            i64::MAX,
            1,
            rate(100_000_000),
            unit_rate(0),
            1,
            price(1),
        ),
        None
    );

    let inverted = ValuationArithmeticV1::weighted_range(
        &[
            FairValueRangeV1::new(price(900), price(1_000), price(1_100)).expect("range"),
            FairValueRangeV1::new(price(1_000), price(1_000), price(1_000)).expect("range"),
        ],
        &[-1_000_000, 2_000_000],
        price(1),
    );
    assert_eq!(
        inverted,
        Some(FairValueRangeV1::new(price(1_000), price(1_000), price(1_000)).expect("clamped"))
    );
}

#[test]
fn equity_valuation_all_lifecycle_gates_and_unconditional_instrument_status_are_enforced() {
    let strict = EquityValuationServiceV1::standard().expect("service");
    let company_id = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    let lifecycle_hash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    let projection_hash = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    let blocked_input = EquityValuationInputV1::new(
        projection(
            company_id,
            "eq.stock.gates",
            projection_hash,
            InstrumentStatus::Suspended,
            (1_000_000, 1, 1),
            (200_000, 1, 1),
            (0, 1, 1),
        ),
        EquityValuationLifecycleV1::new(
            company_id.to_owned(),
            0,
            lifecycle_hash.to_owned(),
            false,
            MarketExistence::MissingCandidate,
            ObservationQuality::Stale,
            HistoryMaturity::ColdStart,
            OwnershipReview::Review,
            InstrumentLifecycle::Suspended,
            true,
        )
        .expect("lifecycle"),
        1_000,
        None,
        None,
        None,
    )
    .expect("blocked input");
    let candidate = strict.evaluate(&blocked_input).expect("candidate");
    assert_eq!(candidate.status(), ValuationCandidateStatusV1::MarkOnly);
    for expected in [
        ValuationReasonCodeV1::LifecycleNotListed,
        ValuationReasonCodeV1::LifecycleInstrumentNotActive,
        ValuationReasonCodeV1::InstrumentSpecNotActive,
        ValuationReasonCodeV1::LifecycleMarketNotPresent,
        ValuationReasonCodeV1::LifecycleObservationNotValid,
        ValuationReasonCodeV1::LifecycleHistoryNotMature,
        ValuationReasonCodeV1::LifecycleOwnershipReview,
        ValuationReasonCodeV1::LifecycleBlockersPresent,
    ] {
        assert!(candidate.reason_codes().contains(&expected));
    }

    let relaxed_policy = EquityValuationPolicyV1::new(
        "equity-fundamental-v1-relaxed",
        default_policy().earnings().copied(),
        default_policy().revenue().copied(),
        default_policy().book_value().copied(),
        default_policy().relative(),
        EquityValuationLifecycleGateV1::new(false, false, false, false, false, false, false),
        EquityValuationConfidencePolicyV1::new(
            unit_rate(1_000_000),
            unit_rate(0),
            unit_rate(0),
            unit_rate(0),
            unit_rate(0),
            unit_rate(700_000),
            unit_rate(400_000),
        )
        .expect("confidence"),
    )
    .expect("relaxed policy");
    let relaxed_input = EquityValuationInputV1::new(
        projection(
            company_id,
            "eq.stock.relaxed",
            projection_hash,
            InstrumentStatus::Active,
            (1_000_000, 1, 1),
            (200_000, 1, 1),
            (0, 1, 1),
        ),
        EquityValuationLifecycleV1::new(
            company_id.to_owned(),
            0,
            lifecycle_hash.to_owned(),
            false,
            MarketExistence::MissingCandidate,
            ObservationQuality::Stale,
            HistoryMaturity::ColdStart,
            OwnershipReview::Review,
            InstrumentLifecycle::Suspended,
            true,
        )
        .expect("lifecycle"),
        1_000,
        None,
        None,
        None,
    )
    .expect("relaxed input");
    let relaxed = EquityValuationServiceV1::new(relaxed_policy)
        .evaluate(&relaxed_input)
        .expect("relaxed candidate");
    assert_eq!(relaxed.status(), ValuationCandidateStatusV1::QuoteCandidate);
    assert_eq!(relaxed.quality(), ValuationQualityV1::High);
}

#[test]
fn equity_valuation_disruption_and_relative_sample_degradation_are_explicit_and_penalized() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let company_id = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    let projection_hash = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
    let lifecycle_hash = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";
    let partial = valuation_input(
        company_id,
        "eq.stock.disruption.partial",
        projection_hash,
        lifecycle_hash,
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (500, 2, 1),
        1_000,
        None,
        None,
        Some(relative(Some(20_000_000), 1, Some(16_000_000), 2)),
    );
    let partial_candidate = service.evaluate(&partial).expect("partial candidate");
    assert_eq!(partial_candidate.confidence().ppm(), 665_000);
    assert!(partial_candidate
        .reason_codes()
        .contains(&ValuationReasonCodeV1::DisruptionCoveragePartial));
    assert!(partial_candidate
        .reason_codes()
        .contains(&ValuationReasonCodeV1::RelativeSampleInsufficient));
    assert!(!partial_candidate
        .reason_codes()
        .contains(&ValuationReasonCodeV1::RelativeSectorApplied));
    assert!(!partial_candidate
        .reason_codes()
        .contains(&ValuationReasonCodeV1::RelativeIndexApplied));

    let positive = valuation_input(
        company_id,
        "eq.stock.disruption.positive",
        projection_hash,
        lifecycle_hash,
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (1_000, 1, 1),
        1_000,
        None,
        None,
        None,
    );
    let positive_candidate = service.evaluate(&positive).expect("positive candidate");
    assert_eq!(positive_candidate.confidence().ppm(), 715_000);
    assert!(positive_candidate
        .reason_codes()
        .contains(&ValuationReasonCodeV1::DisruptionPresent));
}

#[test]
fn equity_valuation_invalid_inputs_candidates_and_batches_fail_closed() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let company_id = "1111111111111111111111111111111111111111111111111111111111111111";
    let other_company_id = "2222222222222222222222222222222222222222222222222222222222222222";
    let projection_hash = "3333333333333333333333333333333333333333333333333333333333333333";
    let lifecycle_hash = "4444444444444444444444444444444444444444444444444444444444444444";
    let base_projection = projection(
        company_id,
        "eq.stock.valid",
        projection_hash,
        InstrumentStatus::Active,
        (1_000_000, 1, 1),
        (200_000, 1, 1),
        (0, 1, 1),
    );
    assert_eq!(
        EquityValuationInputV1::new(
            base_projection.clone(),
            healthy_lifecycle(other_company_id, lifecycle_hash),
            1_000,
            None,
            None,
            None,
        ),
        Err(EquityValuationErrorV1::InvalidInput("companyIdentity"))
    );
    assert_eq!(
        EquityValuationInputV1::new(
            base_projection.clone(),
            healthy_lifecycle(company_id, lifecycle_hash),
            1_000,
            Some(1),
            None,
            None,
        ),
        Err(EquityValuationErrorV1::InvalidInput("balanceSheetPair"))
    );
    let non_stock = EquityValuationProjectionV1::new(
        company_id.to_owned(),
        0,
        projection_hash.to_owned(),
        "ix.valid".to_owned(),
        InstrumentKind::Index,
        InstrumentStatus::Active,
        price(100),
        metric((1, 1, 1)),
        metric((0, 1, 1)),
        metric((0, 1, 1)),
    )
    .expect("non-stock projection");
    assert_eq!(
        EquityValuationInputV1::new(
            non_stock,
            healthy_lifecycle(company_id, lifecycle_hash),
            1_000,
            None,
            None,
            None,
        ),
        Err(EquityValuationErrorV1::InvalidInput("instrumentKind"))
    );
    assert_eq!(
        RelativeValuationInputV1::new(Some(rate(18_000_000)), 0, None, 0),
        Err(EquityValuationErrorV1::InvalidInput("relativeSampleCount"))
    );
    assert_eq!(
        EquityValuationRevenuePolicyV1::new(rate(1_500_000), rate(1_000_001), unit_rate(250_000),),
        Err(EquityValuationErrorV1::InvalidInput("rangeHalfWidth"))
    );
    assert_eq!(
        EquityValuationRelativePolicyV1::new(unit_rate(700_000), unit_rate(400_000), 5, 10,),
        Err(EquityValuationErrorV1::InvalidInput("relativeWeights"))
    );
    assert_eq!(
        EquityValuationConfidencePolicyV1::new(
            unit_rate(900_000),
            rate(-1),
            unit_rate(150_000),
            unit_rate(50_000),
            unit_rate(250_000),
            unit_rate(700_000),
            unit_rate(400_000),
        ),
        Err(EquityValuationErrorV1::InvalidInput("degradedDataPenalty"))
    );
    assert_eq!(
        EquityValuationPolicyV1::new(
            "empty-policy",
            None,
            None,
            None,
            EquityValuationRelativePolicyV1::new(unit_rate(200_000), unit_rate(100_000), 5, 10,)
                .expect("relative policy"),
            EquityValuationLifecycleGateV1::strict(),
            EquityValuationConfidencePolicyV1::standard().expect("confidence"),
        ),
        Err(EquityValuationErrorV1::InvalidInput("componentWeights"))
    );

    let valid_input = EquityValuationInputV1::new(
        base_projection,
        healthy_lifecycle(company_id, lifecycle_hash),
        1_000,
        None,
        None,
        None,
    )
    .expect("input");
    let candidate = service.evaluate(&valid_input).expect("candidate");
    let duplicate_component = vec![
        candidate.components()[0].clone(),
        candidate.components()[0].clone(),
    ];
    assert_eq!(
        EquityValuationCandidateV1::new(
            &valid_input,
            service.policy(),
            candidate.status(),
            candidate.quality(),
            candidate.confidence(),
            candidate.fair_value_range(),
            candidate.mark_price(),
            duplicate_component,
            candidate.reason_codes().to_vec(),
        ),
        Err(EquityValuationErrorV1::DuplicateValuationMethod)
    );
    assert_eq!(
        service.evaluate_batch(&[valid_input.clone(), valid_input]),
        Err(EquityValuationErrorV1::DuplicateInstrumentIdentity)
    );
}

#[test]
fn equity_valuation_hundred_company_batch_is_deterministic_without_business_capacity_limit() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let mut inputs = Vec::new();
    for index in 0..100_i64 {
        let company_id = format!("{:064x}", index + 1);
        let instrument_id = format!("eq.{:061x}", index + 1);
        let projection_hash = format!("{:064x}", index + 1_000);
        let lifecycle_hash = format!("{:064x}", index + 2_000);
        inputs.push(valuation_input(
            &company_id,
            &instrument_id,
            &projection_hash,
            &lifecycle_hash,
            (200_000 + index, 1, 1),
            (50_000 + index, 1, 1),
            (0, 1, 1),
            1_000 + index,
            Some(2_000_000 + index),
            Some(500_000),
            None,
        ));
    }
    let reversed: Vec<EquityValuationInputV1> = inputs.iter().cloned().rev().collect();
    let forward = service.evaluate_batch(&inputs).expect("forward batch");
    let reverse = service.evaluate_batch(&reversed).expect("reverse batch");

    assert_eq!(forward.size(), 100);
    assert_eq!(forward.batch_hash(), reverse.batch_hash());
    assert_eq!(forward.candidates(), reverse.candidates());
    assert!(forward
        .candidates()
        .windows(2)
        .all(|pair| { pair[0].instrument_id() < pair[1].instrument_id() }));
}

#[test]
fn equity_valuation_empty_batch_is_valid_and_stable() {
    let service = EquityValuationServiceV1::standard().expect("service");
    let batch = service.evaluate_batch(&[]).expect("empty batch");
    assert_eq!(batch.size(), 0);
    assert_eq!(batch.policy_hash(), DEFAULT_POLICY_HASH);
    assert_eq!(batch.batch_hash().len(), 64);
}
