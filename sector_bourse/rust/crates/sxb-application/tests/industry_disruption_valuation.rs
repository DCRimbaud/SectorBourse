//! 停产现金流暴露、覆盖缺失与差分重估的确定性行为向量。

use sxb_application::{
    lost_income_minor_units_v1, project_industry_disruption_for_companies_v1,
    project_industry_disruption_for_company_v1, project_industry_disruption_from_observations_v1,
    project_industry_disruption_v1, revalue_industry_disruption_v1,
    IndustryDisruptionClassificationV1, IndustryDisruptionCompanyProjectionV1,
    IndustryDisruptionDeltaKindV1, IndustryDisruptionDeltaReasonV1, IndustryDisruptionErrorCodeV1,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionObservationV1,
    IndustryDisruptionProjectionV1, IndustryDisruptionReasonV1,
    INDUSTRY_DISRUPTION_POLICY_VERSION_V1,
};

const FACILITY: &str = "market-a:industry-a";

fn evidence(
    income: i64,
    remaining_milli: i64,
    permanent_damage: i64,
    restart_cost: i64,
    functional: bool,
    disrupted: bool,
) -> IndustryDisruptionFacilityEvidenceV1 {
    IndustryDisruptionFacilityEvidenceV1::new(
        FACILITY.to_owned(),
        Some(income),
        Some(remaining_milli),
        Some(permanent_damage),
        Some(restart_cost),
        functional,
        disrupted,
    )
    .expect("evidence")
}

fn project_one(evidence: IndustryDisruptionFacilityEvidenceV1) -> IndustryDisruptionProjectionV1 {
    project_industry_disruption_v1(&[evidence]).expect("projection")
}

#[test]
fn prices_one_sixty_and_one_hundred_twenty_day_interruptions() {
    let projection = project_one(evidence(30_000, 60_000, 0, 0, false, true));
    assert_eq!(
        projection.policy_version(),
        INDUSTRY_DISRUPTION_POLICY_VERSION_V1
    );
    assert!(projection.fully_complete());
    assert_eq!(
        projection.known_one_day_income_loss_minor_units(),
        Some(1_000)
    );
    assert_eq!(
        projection.known_sixty_day_income_loss_minor_units(),
        Some(60_000)
    );
    assert_eq!(
        projection.known_one_hundred_twenty_day_income_loss_minor_units(),
        Some(120_000)
    );
    assert_eq!(
        projection.known_current_remaining_loss_minor_units(),
        Some(60_000)
    );
    assert_eq!(projection.known_total_exposure_minor_units(), Some(60_000));
}

#[test]
fn observations_keep_missing_damage_and_restart_unavailable() {
    let projection =
        project_industry_disruption_from_observations_v1(vec![IndustryDisruptionObservationV1 {
            market_id: "market-a".to_owned(),
            industry_id: "industry-a".to_owned(),
            monthly_income_minor_units: Some(30_000),
            remaining_disrupted_days_milli: Some(60_000),
            permanent_damage_minor_units: None,
            restart_cost_minor_units: None,
            functional: false,
            disrupted: true,
        }])
        .expect("projection");
    let facility = projection.facility(FACILITY).expect("facility");
    assert_eq!(
        facility.current_remaining_lost_income_minor_units(),
        Some(60_000)
    );
    assert_eq!(facility.permanent_damage_minor_units(), None);
    assert_eq!(facility.restart_cost_minor_units(), None);
    assert!(!facility.complete());
    assert!(facility
        .reasons()
        .contains(&IndustryDisruptionReasonV1::PermanentDamageMissing));
    assert!(facility
        .reasons()
        .contains(&IndustryDisruptionReasonV1::RestartCostMissing));
    assert!(!projection.fully_complete());
    assert_eq!(projection.complete_facility_count(), 0);
}

#[test]
fn observations_carry_structured_costs_into_complete_projection() {
    let projection =
        project_industry_disruption_from_observations_v1(vec![IndustryDisruptionObservationV1 {
            market_id: "market-a".to_owned(),
            industry_id: "industry-a".to_owned(),
            monthly_income_minor_units: Some(30_000),
            remaining_disrupted_days_milli: Some(60_000),
            permanent_damage_minor_units: Some(200),
            restart_cost_minor_units: Some(300),
            functional: false,
            disrupted: true,
        }])
        .expect("projection");
    assert!(projection.fully_complete());
    let facility = projection.facility(FACILITY).expect("facility");
    assert_eq!(facility.permanent_damage_minor_units(), Some(200));
    assert_eq!(facility.restart_cost_minor_units(), Some(300));
    assert_eq!(projection.known_total_exposure_minor_units(), Some(60_500));
}

#[test]
fn ordinary_passage_and_duplicate_observation_do_not_reprice_twice() {
    let first = project_one(evidence(30_000, 60_000, 0, 0, false, true));
    let next_day = project_one(evidence(30_000, 59_000, 0, 0, false, true));
    let passage = revalue_industry_disruption_v1(&first, &next_day, 1).expect("revaluation");
    let passage_facility = passage.facility(FACILITY).expect("delta");
    assert_eq!(
        passage_facility.expected_remaining_disrupted_days_milli(),
        Some(59_000)
    );
    assert_eq!(
        passage_facility.remaining_disrupted_days_delta_milli(),
        Some(0)
    );
    assert_eq!(passage_facility.remaining_loss_delta_minor_units(), Some(0));
    assert_eq!(passage_facility.total_delta_minor_units(), Some(0));
    assert!(!passage.duplicate_stable());
    let duplicate = revalue_industry_disruption_v1(&next_day, &next_day, 0).expect("duplicate");
    assert!(duplicate.fully_complete());
    assert!(duplicate.duplicate_stable());
    assert_eq!(duplicate.known_total_delta_minor_units(), Some(0));
}

#[test]
fn early_recovery_and_extension_only_count_difference_from_expected_remaining() {
    let first = project_one(evidence(30_000, 60_000, 100, 200, false, true));
    let recovered = project_one(evidence(30_000, 50_000, 100, 200, false, true));
    let extended = project_one(evidence(30_000, 70_000, 100, 200, false, true));
    let recovery =
        revalue_industry_disruption_v1(&first, &recovered, 1).expect("recovery revaluation");
    let recovery_facility = recovery.facility(FACILITY).expect("recovery delta");
    assert_eq!(
        recovery_facility.remaining_disrupted_days_delta_milli(),
        Some(-9_000)
    );
    assert_eq!(
        recovery_facility.remaining_loss_delta_minor_units(),
        Some(-9_000)
    );
    assert_eq!(recovery_facility.total_delta_minor_units(), Some(-9_000));
    let extension =
        revalue_industry_disruption_v1(&first, &extended, 1).expect("extension revaluation");
    let extension_facility = extension.facility(FACILITY).expect("extension delta");
    assert_eq!(
        extension_facility.remaining_disrupted_days_delta_milli(),
        Some(11_000)
    );
    assert_eq!(
        extension_facility.remaining_loss_delta_minor_units(),
        Some(11_000)
    );
    assert_eq!(extension_facility.total_delta_minor_units(), Some(11_000));
}

#[test]
fn permanent_damage_and_restart_cost_only_count_observed_deltas() {
    let before = project_one(evidence(30_000, 60_000, 100, 200, false, true));
    let after = project_one(evidence(30_000, 60_000, 150, 500, false, true));
    let delta = revalue_industry_disruption_v1(&before, &after, 0).expect("revaluation");
    let facility = delta.facility(FACILITY).expect("delta");
    assert_eq!(facility.remaining_loss_delta_minor_units(), Some(0));
    assert_eq!(facility.permanent_damage_delta_minor_units(), Some(50));
    assert_eq!(facility.restart_cost_delta_minor_units(), Some(300));
    assert_eq!(facility.total_delta_minor_units(), Some(350));
    assert_eq!(delta.known_total_delta_minor_units(), Some(350));
    assert!(delta.fully_complete());
}

#[test]
fn income_basis_change_is_not_mixed_into_disruption_repricing() {
    let before = project_one(evidence(30_000, 60_000, 0, 0, false, true));
    let changed = project_one(evidence(60_000, 60_000, 0, 0, false, true));
    let delta = revalue_industry_disruption_v1(&before, &changed, 0).expect("revaluation");
    let facility = delta.facility(FACILITY).expect("delta");
    assert!(facility.income_basis_changed());
    assert!(facility
        .reasons()
        .contains(&IndustryDisruptionDeltaReasonV1::IncomeBasisChanged));
    assert_eq!(facility.total_delta_minor_units(), None);
    assert!(!facility.complete());
    assert!(!delta.fully_complete());
}

#[test]
fn missing_evidence_and_conflicting_duration_stay_unavailable() {
    let missing = project_one(
        IndustryDisruptionFacilityEvidenceV1::new(
            FACILITY.to_owned(),
            None,
            None,
            None,
            None,
            false,
            true,
        )
        .expect("evidence"),
    );
    let missing_facility = missing.facility(FACILITY).expect("facility");
    assert!(missing_facility
        .reasons()
        .contains(&IndustryDisruptionReasonV1::IncomeMissing));
    assert!(missing_facility
        .reasons()
        .contains(&IndustryDisruptionReasonV1::DurationMissing));
    assert_eq!(missing.known_one_day_income_loss_minor_units(), None);
    assert_eq!(missing.known_current_remaining_loss_minor_units(), None);
    let inconsistent = project_one(evidence(30_000, 5_000, 0, 0, true, false));
    let facility = inconsistent.facility(FACILITY).expect("facility");
    assert!(facility
        .reasons()
        .contains(&IndustryDisruptionReasonV1::DurationInconsistent));
    assert_eq!(facility.current_remaining_lost_income_minor_units(), None);
}

#[test]
fn removed_facility_fails_closed_while_added_uses_current_exposure() {
    let empty = project_industry_disruption_v1(&[]).expect("empty projection");
    let one = project_one(evidence(30_000, 60_000, 100, 200, false, true));
    let removed = revalue_industry_disruption_v1(&one, &empty, 1).expect("removed");
    let removed_facility = removed.facility(FACILITY).expect("removed delta");
    assert_eq!(
        removed_facility.kind(),
        IndustryDisruptionDeltaKindV1::Removed
    );
    assert!(removed_facility
        .reasons()
        .contains(&IndustryDisruptionDeltaReasonV1::RemovedFacility));
    assert!(!removed_facility.complete());
    assert_eq!(removed.known_total_delta_minor_units(), None);
    assert!(!removed.fully_complete());
    assert_eq!(removed.removed_facility_count(), 1);
    let added = revalue_industry_disruption_v1(&empty, &one, 0).expect("added");
    let added_facility = added.facility(FACILITY).expect("added delta");
    assert_eq!(added_facility.kind(), IndustryDisruptionDeltaKindV1::Added);
    assert_eq!(added_facility.total_delta_minor_units(), Some(60_300));
    assert_eq!(added.added_facility_count(), 1);
    assert!(added.fully_complete());
}

#[test]
fn proportional_loss_uses_half_up_fixed_point_and_rejects_invalid_input() {
    assert_eq!(lost_income_minor_units_v1(1, 14_999), Ok(0));
    assert_eq!(lost_income_minor_units_v1(1, 15_000), Ok(1));
    assert_eq!(
        lost_income_minor_units_v1(-1, 1)
            .expect_err("negative income")
            .code(),
        IndustryDisruptionErrorCodeV1::NegativeValue
    );
    assert_eq!(
        lost_income_minor_units_v1(1, -1)
            .expect_err("negative duration")
            .code(),
        IndustryDisruptionErrorCodeV1::NegativeValue
    );
    assert_eq!(
        lost_income_minor_units_v1(i64::MAX, i64::MAX)
            .expect_err("overflow")
            .code(),
        IndustryDisruptionErrorCodeV1::ArithmeticOverflow
    );
}

#[test]
fn mixed_coverage_keeps_known_totals_and_counts_incomplete_facilities() {
    let complete = evidence(30_000, 60_000, 0, 0, false, true);
    let missing_income = IndustryDisruptionFacilityEvidenceV1::new(
        "market-b:industry-b".to_owned(),
        None,
        Some(60_000),
        Some(0),
        Some(0),
        false,
        true,
    )
    .expect("evidence");
    let projection =
        project_industry_disruption_v1(&[complete, missing_income]).expect("projection");
    assert_eq!(projection.facility_count(), 2);
    assert_eq!(projection.complete_facility_count(), 1);
    assert_eq!(
        projection.known_current_remaining_loss_minor_units(),
        Some(60_000)
    );
    assert!(!projection.fully_complete());
}

#[test]
fn company_selection_requires_exact_source_coverage() {
    let classifications = vec![
        IndustryDisruptionClassificationV1 {
            classification_hash: "class-a".to_owned(),
            observation: IndustryDisruptionObservationV1 {
                market_id: "market-a".to_owned(),
                industry_id: "industry-a".to_owned(),
                monthly_income_minor_units: Some(30_000),
                remaining_disrupted_days_milli: Some(60_000),
                permanent_damage_minor_units: Some(0),
                restart_cost_minor_units: Some(0),
                functional: false,
                disrupted: true,
            },
        },
        IndustryDisruptionClassificationV1 {
            classification_hash: "class-b".to_owned(),
            observation: IndustryDisruptionObservationV1 {
                market_id: "market-b".to_owned(),
                industry_id: "industry-b".to_owned(),
                monthly_income_minor_units: Some(3_000),
                remaining_disrupted_days_milli: Some(30_000),
                permanent_damage_minor_units: Some(10),
                restart_cost_minor_units: Some(20),
                functional: false,
                disrupted: true,
            },
        },
    ];
    let selected =
        project_industry_disruption_for_company_v1(&["class-b".to_owned()], &classifications)
            .expect("company projection");
    assert_eq!(selected.facility_count(), 1);
    assert!(selected.facility("market-b:industry-b").is_some());
    let missing =
        project_industry_disruption_for_company_v1(&["class-missing".to_owned()], &classifications)
            .expect_err("missing coverage");
    assert_eq!(
        missing.code(),
        IndustryDisruptionErrorCodeV1::CoverageMissing
    );

    let companies = vec![
        IndustryDisruptionCompanyProjectionV1 {
            instrument_id: "instrument-b".to_owned(),
            source_classification_hashes: vec!["class-b".to_owned()],
        },
        IndustryDisruptionCompanyProjectionV1 {
            instrument_id: "instrument-a".to_owned(),
            source_classification_hashes: vec!["class-a".to_owned()],
        },
    ];
    let by_instrument = project_industry_disruption_for_companies_v1(&companies, &classifications)
        .expect("batch projections");
    assert_eq!(
        by_instrument.keys().map(String::as_str).collect::<Vec<_>>(),
        vec!["instrument-a", "instrument-b"]
    );
}

#[test]
fn duplicate_facilities_classifications_and_instruments_fail_closed() {
    let duplicate = project_industry_disruption_v1(&[
        evidence(30_000, 60_000, 0, 0, false, true),
        evidence(30_000, 60_000, 0, 0, false, true),
    ])
    .expect_err("duplicate facility");
    assert_eq!(
        duplicate.code(),
        IndustryDisruptionErrorCodeV1::DuplicateFacility
    );
    let classifications = vec![
        IndustryDisruptionClassificationV1 {
            classification_hash: "class-a".to_owned(),
            observation: IndustryDisruptionObservationV1 {
                market_id: "market-a".to_owned(),
                industry_id: "industry-a".to_owned(),
                monthly_income_minor_units: Some(1),
                remaining_disrupted_days_milli: Some(1),
                permanent_damage_minor_units: None,
                restart_cost_minor_units: None,
                functional: false,
                disrupted: true,
            },
        },
        IndustryDisruptionClassificationV1 {
            classification_hash: "class-a".to_owned(),
            observation: IndustryDisruptionObservationV1 {
                market_id: "market-b".to_owned(),
                industry_id: "industry-b".to_owned(),
                monthly_income_minor_units: Some(1),
                remaining_disrupted_days_milli: Some(1),
                permanent_damage_minor_units: None,
                restart_cost_minor_units: None,
                functional: false,
                disrupted: true,
            },
        },
    ];
    let error = project_industry_disruption_for_companies_v1(&[], &classifications)
        .expect_err("duplicate classification");
    assert_eq!(
        error.code(),
        IndustryDisruptionErrorCodeV1::DuplicateClassification
    );
}
