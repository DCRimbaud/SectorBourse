//! Stage 5 一次性玩家 IPO 纯领域行为测试。
//!
//! 本测试只验证候选、披露、定价、托管意图、幂等和恢复；钱包、账本、ABI 和真实存档仍由后续
//! 集成门禁负责。
//!
//! 最近修改：2026-12-08 23:45:00 +08:00

use std::error::Error;
use std::io;
use sxb_corporate::{
    decode_ipo_application_book_snapshot, encode_ipo_application_book_snapshot,
    IpoApplicationBookSnapshotV1, IpoApplicationBookV1, IpoApplicationStatusV1,
    IpoApplicationSubmissionInputV1, IpoApplicationSubmissionV1, IpoCancellationReasonV1,
    IpoCashIntentV1, IpoDisclosureInputV1, IpoDisclosureV1, IpoError, IpoErrorCodeV1,
    IpoListingPlanV1, IpoPolicyV1, IpoPricingInputV1, IpoReleaseRequestResultV1, IpoTrancheKindV1,
    IpoTrancheStatusV1, IpoTransitionStatusV1, IpoUnlockBlockerV1, IpoUnlockEvidenceV1,
    PlayerIpoApplicationV1,
};
use sxb_types::{Money, RatePpm};

const COMPANY_ID: &str = "company-player-mining";
const PLAYER_ID: &str = "player-one";
const INSTRUMENT_ID: &str = "equity-player-mining";
const ASSET_BASIS_HASH: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

fn test_error(message: &str) -> Box<dyn Error> {
    Box::new(io::Error::other(message))
}

fn disclosure(
    company_id: &str,
    asset_count: u32,
    coverage_ppm: i64,
    material_events_open: bool,
    obligations_clear: bool,
) -> Result<IpoDisclosureV1, IpoError> {
    IpoDisclosureV1::new(IpoDisclosureInputV1 {
        disclosure_id: format!("disclosure-{company_id}"),
        company_id: company_id.to_owned(),
        disclosure_version: 1,
        as_of_day: 90,
        asset_basis_id: "asset-basis-player-mining".to_owned(),
        asset_basis_hash: ASSET_BASIS_HASH.to_owned(),
        asset_count,
        operating_history_days: 90,
        base_revenue: Money::from_minor_units(1_000_000),
        base_profit: Money::from_minor_units(100_000),
        asset_coverage: RatePpm::from_unit_interval(coverage_ppm).unwrap_or_default(),
        material_events_open,
        obligations_clear,
    })
}

fn submission(
    application_id: &str,
    submitted_day: u64,
    disclosure: IpoDisclosureV1,
) -> Result<IpoApplicationSubmissionV1, IpoError> {
    IpoApplicationSubmissionV1::new(IpoApplicationSubmissionInputV1 {
        application_id: application_id.to_owned(),
        player_id: PLAYER_ID.to_owned(),
        company_id: COMPANY_ID.to_owned(),
        instrument_id: INSTRUMENT_ID.to_owned(),
        policy_id: IpoPolicyV1::stage5_v1().policy_id().to_owned(),
        policy_version: IpoPolicyV1::stage5_v1().version(),
        submitted_day,
        disclosure,
    })
}

fn default_application(application_id: &str) -> Result<PlayerIpoApplicationV1, IpoError> {
    Ok(PlayerIpoApplicationV1::new(submission(
        application_id,
        100,
        disclosure(COMPANY_ID, 3, 1_000_000, false, true)?,
    )?))
}

fn pricing_input(
    request_id: &str,
    price_day: u64,
    float_ppm: i64,
    disclosure: &IpoDisclosureV1,
) -> Result<IpoPricingInputV1, IpoError> {
    Ok(IpoPricingInputV1 {
        request_id: request_id.to_owned(),
        price_day,
        disclosure_id: disclosure.disclosure_id().to_owned(),
        disclosure_hash: disclosure.disclosure_hash().to_owned(),
        approved_fair_price_per_share: Money::from_minor_units(1_000_000),
        total_shares: 1_000_000,
        float_ppm: RatePpm::from_unit_interval(float_ppm).unwrap_or_default(),
    })
}

fn prepare_listing(
    application: &mut PlayerIpoApplicationV1,
    price_day: u64,
    float_ppm: i64,
) -> Result<IpoListingPlanV1, IpoError> {
    application.begin_roadshow("roadshow-request".to_owned(), 100)?;
    let disclosure = application.submission().disclosure().clone();
    let result = application.price_and_prepare_listing(pricing_input(
        "pricing-request",
        price_day,
        float_ppm,
        &disclosure,
    )?)?;
    Ok(result.plan().clone())
}

fn listed_application() -> Result<PlayerIpoApplicationV1, IpoError> {
    let mut application = default_application("application-main")?;
    let plan = prepare_listing(&mut application, 130, 300_000)?;
    application.acknowledge_listing(
        plan.plan_id(),
        130,
        plan.founder_immediate_intent().amount(),
    )?;
    Ok(application)
}

#[allow(clippy::too_many_arguments)]
fn unlock_evidence(
    application: &PlayerIpoApplicationV1,
    request_id: &str,
    game_day: u64,
    coverage_ppm: i64,
    obligations_clear: bool,
    open_claim_count: u32,
    buyback_reserved: bool,
    material_events_open: bool,
) -> Result<IpoUnlockEvidenceV1, IpoError> {
    let disclosure = application.submission().disclosure().clone();
    IpoUnlockEvidenceV1::new(
        request_id.to_owned(),
        game_day,
        disclosure.disclosure_id().to_owned(),
        disclosure.disclosure_hash().to_owned(),
        disclosure.asset_basis_hash().to_owned(),
        RatePpm::from_unit_interval(coverage_ppm).unwrap_or_default(),
        material_events_open,
        obligations_clear,
        open_claim_count,
        buyback_reserved,
    )
}

fn prepared_release(
    application: &mut PlayerIpoApplicationV1,
    kind: IpoTrancheKindV1,
    game_day: u64,
) -> Result<IpoCashIntentV1, Box<dyn Error>> {
    let evidence = unlock_evidence(
        application,
        &format!("release-{game_day}"),
        game_day,
        900_000,
        true,
        0,
        false,
        false,
    )?;
    match application.request_tranche_release(kind, evidence)? {
        IpoReleaseRequestResultV1::Prepared { intent } => Ok(intent),
        _ => Err(test_error("expected prepared release")),
    }
}

#[test]
fn policy_terms_are_frozen_and_net_proceeds_are_conserved() -> Result<(), Box<dyn Error>> {
    let policy = IpoPolicyV1::stage5_v1();
    assert_eq!(policy.policy_id(), "ipo-backing-v1");
    assert_eq!(policy.version(), 1);
    assert_eq!(policy.discount_ppm(), 300_000);
    assert_eq!(policy.underwriting_fee_ppm(), 30_000);
    assert_eq!(policy.minimum_float_ppm(), 100_000);
    assert_eq!(policy.maximum_float_ppm(), 490_000);
    assert_eq!(policy.founder_immediate_ppm(), 400_000);
    assert_eq!(policy.tranche_90_ppm(), 300_000);
    assert_eq!(policy.tranche_180_ppm(), 300_000);

    let mut application = default_application("application-ratio")?;
    let plan = prepare_listing(&mut application, 130, 300_000)?;
    let pricing = plan.pricing();
    assert_eq!(
        pricing.issue_price_per_share(),
        Money::from_whole_credits(70)?
    );
    assert_eq!(pricing.public_float_shares(), 300_000);
    assert_eq!(
        pricing.gross_proceeds(),
        Money::from_whole_credits(21_000_000)?
    );
    assert_eq!(
        pricing.underwriting_fee(),
        Money::from_whole_credits(630_000)?
    );
    assert_eq!(
        pricing.net_proceeds(),
        Money::from_whole_credits(20_370_000)?
    );
    assert_eq!(
        pricing.founder_immediate(),
        Money::from_whole_credits(8_148_000)?
    );
    assert_eq!(
        pricing.tranche_90_amount(),
        Money::from_whole_credits(6_111_000)?
    );
    assert_eq!(
        pricing.tranche_180_amount(),
        Money::from_whole_credits(6_111_000)?
    );
    assert_eq!(
        pricing
            .founder_immediate()
            .checked_add(pricing.tranche_90_amount())?
            .checked_add(pricing.tranche_180_amount())?,
        pricing.net_proceeds()
    );
    Ok(())
}

#[test]
fn insufficient_assets_and_short_history_are_rejected() -> Result<(), Box<dyn Error>> {
    let no_assets = match disclosure(COMPANY_ID, 0, 1_000_000, false, true) {
        Ok(_) => return Err(test_error("zero-asset disclosure unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(no_assets.code(), IpoErrorCodeV1::InsufficientAssets);

    let low_coverage = match disclosure(COMPANY_ID, 1, 749_999, false, true) {
        Ok(_) => return Err(test_error("low-coverage disclosure unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(low_coverage.code(), IpoErrorCodeV1::InsufficientAssets);

    let short_history = IpoDisclosureV1::new(IpoDisclosureInputV1 {
        disclosure_id: "short-history".to_owned(),
        company_id: COMPANY_ID.to_owned(),
        disclosure_version: 1,
        as_of_day: 90,
        asset_basis_id: "asset-basis-short".to_owned(),
        asset_basis_hash: ASSET_BASIS_HASH.to_owned(),
        asset_count: 1,
        operating_history_days: 89,
        base_revenue: Money::from_minor_units(1_000_000),
        base_profit: Money::from_minor_units(100_000),
        asset_coverage: RatePpm::from_unit_interval(1_000_000)?,
        material_events_open: false,
        obligations_clear: true,
    });
    let short_history = match short_history {
        Ok(_) => return Err(test_error("89-day disclosure unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(short_history.code(), IpoErrorCodeV1::InsufficientAssets);
    Ok(())
}

#[test]
fn float_ratio_bounds_and_control_bound_are_enforced() -> Result<(), Box<dyn Error>> {
    let mut application = default_application("application-float")?;
    application.begin_roadshow("roadshow-float".to_owned(), 100)?;
    let disclosure = application.submission().disclosure().clone();
    for ratio in [99_999_i64, 490_001_i64] {
        let result = application.price_and_prepare_listing(pricing_input(
            "pricing-float",
            130,
            ratio,
            &disclosure,
        )?);
        let error = match result {
            Ok(_) => return Err(test_error("invalid float ratio unexpectedly succeeded")),
            Err(error) => error,
        };
        assert_eq!(error.code(), IpoErrorCodeV1::InvalidFloatRatio);
    }

    let rounded_control = application.price_and_prepare_listing(IpoPricingInputV1 {
        request_id: "pricing-small-share-count".to_owned(),
        price_day: 130,
        disclosure_id: disclosure.disclosure_id().to_owned(),
        disclosure_hash: disclosure.disclosure_hash().to_owned(),
        approved_fair_price_per_share: Money::from_whole_credits(100)?,
        total_shares: 2,
        float_ppm: RatePpm::from_unit_interval(490_000)?,
    });
    let rounded_control = match rounded_control {
        Ok(_) => {
            return Err(test_error(
                "rounded 50 percent float unexpectedly succeeded",
            ))
        }
        Err(error) => error,
    };
    assert_eq!(rounded_control.code(), IpoErrorCodeV1::InvalidFloatRatio);
    Ok(())
}

#[test]
fn duplicate_submission_replays_and_active_issuer_is_rejected() -> Result<(), Box<dyn Error>> {
    let first = submission(
        "application-one",
        100,
        disclosure(COMPANY_ID, 2, 900_000, false, true)?,
    )?;
    let mut book = IpoApplicationBookV1::empty();
    let applied = book.submit(first.clone())?;
    assert_eq!(applied.status(), IpoTransitionStatusV1::Applied);
    let replayed = book.submit(first)?;
    assert_eq!(replayed.status(), IpoTransitionStatusV1::Replayed);

    let second = submission(
        "application-two",
        101,
        disclosure(COMPANY_ID, 2, 900_000, false, true)?,
    )?;
    let second = match book.submit(second) {
        Ok(_) => {
            return Err(test_error(
                "second active application unexpectedly succeeded",
            ))
        }
        Err(error) => error,
    };
    assert_eq!(second.code(), IpoErrorCodeV1::ActiveApplicationExists);
    Ok(())
}

#[test]
fn date_regression_and_early_pricing_are_rejected() -> Result<(), Box<dyn Error>> {
    let mut application = default_application("application-dates")?;
    application.begin_roadshow("roadshow-dates".to_owned(), 100)?;
    let regression = match application.advance_to_day(99) {
        Ok(_) => return Err(test_error("date regression unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(regression.code(), IpoErrorCodeV1::DateRegression);

    let disclosure = application.submission().disclosure().clone();
    let early = match application.price_and_prepare_listing(pricing_input(
        "pricing-early",
        129,
        300_000,
        &disclosure,
    )?) {
        Ok(_) => return Err(test_error("early pricing unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(early.code(), IpoErrorCodeV1::RoadshowNotComplete);
    Ok(())
}

#[test]
fn candidate_and_roadshow_expire_after_their_exact_deadline() -> Result<(), Box<dyn Error>> {
    let mut candidate = default_application("application-candidate-expiry")?;
    assert!(!candidate.advance_to_day(130)?.expired());
    let expired = candidate.advance_to_day(131)?;
    assert!(expired.expired());
    assert_eq!(expired.status(), IpoApplicationStatusV1::Expired);

    let mut roadshow = default_application("application-roadshow-expiry")?;
    roadshow.begin_roadshow("roadshow-expiry".to_owned(), 100)?;
    assert!(!roadshow.advance_to_day(130)?.expired());
    let expired = roadshow.advance_to_day(131)?;
    assert!(expired.expired());
    assert_eq!(expired.status(), IpoApplicationStatusV1::Expired);
    Ok(())
}

#[test]
fn listing_plan_replays_and_creates_two_locked_tranches() -> Result<(), Box<dyn Error>> {
    let mut application = default_application("application-listing")?;
    let plan = prepare_listing(&mut application, 130, 300_000)?;
    let duplicate = application.price_and_prepare_listing(pricing_input(
        "pricing-retry-with-new-client-id",
        130,
        300_000,
        &application.submission().disclosure().clone(),
    )?)?;
    assert_eq!(duplicate.status(), IpoTransitionStatusV1::Replayed);
    assert_eq!(duplicate.plan().plan_id(), plan.plan_id());

    let wrong_amount = match application.acknowledge_listing(
        plan.plan_id(),
        130,
        Money::from_minor_units(plan.founder_immediate_intent().amount().minor_units() + 1),
    ) {
        Ok(_) => return Err(test_error("wrong listing amount unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(wrong_amount.code(), IpoErrorCodeV1::RequestConflict);

    let applied = application.acknowledge_listing(
        plan.plan_id(),
        130,
        plan.founder_immediate_intent().amount(),
    )?;
    assert_eq!(applied.status(), IpoTransitionStatusV1::Applied);
    let replayed = application.acknowledge_listing(
        plan.plan_id(),
        131,
        plan.founder_immediate_intent().amount(),
    )?;
    assert_eq!(replayed.status(), IpoTransitionStatusV1::Replayed);
    let escrow = application
        .escrow()
        .ok_or_else(|| test_error("missing escrow"))?;
    assert_eq!(escrow.tranche_90_status(), IpoTrancheStatusV1::Locked);
    assert_eq!(escrow.tranche_180_status(), IpoTrancheStatusV1::Locked);
    assert_eq!(
        escrow.initial_balance(),
        plan.pricing()
            .tranche_90_amount()
            .checked_add(plan.pricing().tranche_180_amount())?
    );
    Ok(())
}

#[test]
fn unlock_boundaries_and_all_blockers_are_reported() -> Result<(), Box<dyn Error>> {
    let mut application = listed_application()?;
    let before_due = unlock_evidence(
        &application,
        "release-before-due",
        219,
        900_000,
        true,
        0,
        false,
        false,
    )?;
    match application.request_tranche_release(IpoTrancheKindV1::Day90, before_due)? {
        IpoReleaseRequestResultV1::NotDue { due_day } => assert_eq!(due_day, 220),
        _ => return Err(test_error("pre-due release was not reported as not due")),
    }

    let blocked = unlock_evidence(
        &application,
        "release-blocked",
        220,
        749_999,
        false,
        2,
        true,
        true,
    )?;
    let blockers = match application.request_tranche_release(IpoTrancheKindV1::Day90, blocked)? {
        IpoReleaseRequestResultV1::Blocked { blockers } => blockers,
        _ => return Err(test_error("invalid unlock evidence was not blocked")),
    };
    for expected in [
        IpoUnlockBlockerV1::MaterialEventsOpen,
        IpoUnlockBlockerV1::AssetCoverageBelowThreshold,
        IpoUnlockBlockerV1::OutstandingObligations,
        IpoUnlockBlockerV1::OpenClaims,
        IpoUnlockBlockerV1::BuybackReserved,
    ] {
        assert!(blockers.contains(&expected));
    }
    assert_eq!(
        application
            .escrow()
            .ok_or_else(|| test_error("missing escrow"))?
            .tranche_90_status(),
        IpoTrancheStatusV1::Locked
    );
    Ok(())
}

#[test]
fn duplicate_release_replays_and_release_acknowledgement_is_idempotent(
) -> Result<(), Box<dyn Error>> {
    let mut application = listed_application()?;
    let evidence = unlock_evidence(
        &application,
        "release-t90",
        220,
        900_000,
        true,
        0,
        false,
        false,
    )?;
    let intent =
        match application.request_tranche_release(IpoTrancheKindV1::Day90, evidence.clone())? {
            IpoReleaseRequestResultV1::Prepared { intent } => intent,
            _ => return Err(test_error("expected first prepared release")),
        };
    let replay = match application.request_tranche_release(IpoTrancheKindV1::Day90, evidence)? {
        IpoReleaseRequestResultV1::Replayed { intent } => intent,
        _ => return Err(test_error("expected replay of frozen release evidence")),
    };
    assert_eq!(replay.intent_id(), intent.intent_id());

    let wrong_amount = match application.acknowledge_tranche_release(
        IpoTrancheKindV1::Day90,
        intent.intent_id(),
        220,
        Money::from_minor_units(intent.amount().minor_units() - 1),
    ) {
        Ok(_) => return Err(test_error("wrong release amount unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(wrong_amount.code(), IpoErrorCodeV1::RequestConflict);

    let applied = application.acknowledge_tranche_release(
        IpoTrancheKindV1::Day90,
        intent.intent_id(),
        220,
        intent.amount(),
    )?;
    assert_eq!(applied.status(), IpoTransitionStatusV1::Applied);
    let replayed = application.acknowledge_tranche_release(
        IpoTrancheKindV1::Day90,
        intent.intent_id(),
        221,
        intent.amount(),
    )?;
    assert_eq!(replayed.status(), IpoTransitionStatusV1::Replayed);
    match application.request_tranche_release(
        IpoTrancheKindV1::Day90,
        unlock_evidence(
            &application,
            "release-t90-retry",
            222,
            900_000,
            true,
            0,
            false,
            false,
        )?,
    )? {
        IpoReleaseRequestResultV1::AlreadyReleased {
            intent: released_intent,
            applied_day,
        } => {
            assert_eq!(released_intent.intent_id(), intent.intent_id());
            assert_eq!(applied_day, 220);
        }
        _ => {
            return Err(test_error(
                "released tranche did not return original result",
            ))
        }
    }
    Ok(())
}

#[test]
fn cancellation_is_idempotent_and_prevents_release() -> Result<(), Box<dyn Error>> {
    let mut application = default_application("application-cancel")?;
    application.begin_roadshow("roadshow-cancel".to_owned(), 100)?;
    let applied = application.cancel(
        "cancel-request".to_owned(),
        101,
        IpoCancellationReasonV1::PlayerRequested,
    )?;
    assert_eq!(applied.status(), IpoTransitionStatusV1::Applied);
    let replayed = application.cancel(
        "cancel-request".to_owned(),
        102,
        IpoCancellationReasonV1::PlayerRequested,
    )?;
    assert_eq!(replayed.status(), IpoTransitionStatusV1::Replayed);
    let conflict = match application.cancel(
        "cancel-other".to_owned(),
        103,
        IpoCancellationReasonV1::PricingRejected,
    ) {
        Ok(_) => return Err(test_error("different cancellation unexpectedly succeeded")),
        Err(error) => error,
    };
    assert_eq!(conflict.code(), IpoErrorCodeV1::RequestConflict);
    let outcome = application.request_tranche_release(
        IpoTrancheKindV1::Day90,
        unlock_evidence(
            &application,
            "cancelled-release",
            220,
            900_000,
            true,
            0,
            false,
            false,
        )?,
    )?;
    assert_eq!(outcome, IpoReleaseRequestResultV1::Cancelled);
    Ok(())
}

#[test]
fn snapshot_recovery_preserves_prepared_intent_and_remaining_transitions(
) -> Result<(), Box<dyn Error>> {
    let mut application = listed_application()?;
    let intent = prepared_release(&mut application, IpoTrancheKindV1::Day90, 220)?;
    let application_snapshot = application.snapshot()?;
    let mut restored = PlayerIpoApplicationV1::restore(application_snapshot)?;
    assert_eq!(restored.status(), IpoApplicationStatusV1::Listed);
    assert_eq!(
        restored
            .escrow()
            .ok_or_else(|| test_error("restored escrow missing"))?
            .tranche_90_status(),
        IpoTrancheStatusV1::ReleasePrepared
    );
    let replay_evidence = unlock_evidence(
        &restored,
        "release-220",
        220,
        900_000,
        true,
        0,
        false,
        false,
    )?;
    match restored.request_tranche_release(IpoTrancheKindV1::Day90, replay_evidence)? {
        IpoReleaseRequestResultV1::Replayed { intent: replay } => {
            assert_eq!(replay.intent_id(), intent.intent_id());
        }
        _ => return Err(test_error("prepared intent did not replay after recovery")),
    }
    restored.acknowledge_tranche_release(
        IpoTrancheKindV1::Day90,
        intent.intent_id(),
        220,
        intent.amount(),
    )?;
    let t180 = prepared_release(&mut restored, IpoTrancheKindV1::Day180, 310)?;
    restored.acknowledge_tranche_release(
        IpoTrancheKindV1::Day180,
        t180.intent_id(),
        310,
        t180.amount(),
    )?;
    let escrow = restored
        .escrow()
        .ok_or_else(|| test_error("final escrow missing"))?;
    assert_eq!(escrow.released_total(), escrow.initial_balance());
    assert_eq!(escrow.available_balance()?, Money::zero());
    Ok(())
}

#[test]
fn book_snapshot_recovery_preserves_one_time_constraint() -> Result<(), Box<dyn Error>> {
    let mut book = IpoApplicationBookV1::empty();
    book.submit(submission(
        "book-application",
        100,
        disclosure(COMPANY_ID, 2, 900_000, false, true)?,
    )?)?;
    let book_snapshot = book.snapshot()?;
    let restored_book = IpoApplicationBookV1::restore(book_snapshot)?;
    assert_eq!(restored_book.applications().len(), 1);
    let duplicate = restored_book
        .application("book-application")
        .ok_or_else(|| test_error("restored application missing"))?
        .submission()
        .submission_hash()
        .to_owned();
    assert_eq!(duplicate.len(), 64);
    Ok(())
}

fn codec_book_snapshot_for_state(
    application_id: &str,
    state: &str,
) -> Result<IpoApplicationBookSnapshotV1, Box<dyn Error>> {
    let mut book = IpoApplicationBookV1::empty();
    book.submit(submission(
        application_id,
        100,
        disclosure(COMPANY_ID, 3, 1_000_000, false, true)?,
    )?)?;
    let application = book
        .application_mut(application_id)
        .ok_or_else(|| test_error("codec application is missing"))?;
    match state {
        "candidate" => {}
        "roadshow" => {
            application.begin_roadshow("codec-roadshow".to_owned(), 100)?;
        }
        "listing-prepared" => {
            prepare_listing(application, 130, 300_000)?;
        }
        "listed" => {
            let plan = prepare_listing(application, 130, 300_000)?;
            application.acknowledge_listing(
                plan.plan_id(),
                130,
                plan.founder_immediate_intent().amount(),
            )?;
        }
        "tranche-prepared" => {
            let plan = prepare_listing(application, 130, 300_000)?;
            application.acknowledge_listing(
                plan.plan_id(),
                130,
                plan.founder_immediate_intent().amount(),
            )?;
            prepared_release(application, IpoTrancheKindV1::Day90, 220)?;
        }
        "released" => {
            let plan = prepare_listing(application, 130, 300_000)?;
            application.acknowledge_listing(
                plan.plan_id(),
                130,
                plan.founder_immediate_intent().amount(),
            )?;
            let intent = prepared_release(application, IpoTrancheKindV1::Day90, 220)?;
            application.acknowledge_tranche_release(
                IpoTrancheKindV1::Day90,
                intent.intent_id(),
                220,
                intent.amount(),
            )?;
        }
        "cancelled" => {
            application.begin_roadshow("codec-cancel-roadshow".to_owned(), 100)?;
            application.cancel(
                "codec-cancel".to_owned(),
                101,
                IpoCancellationReasonV1::PlayerRequested,
            )?;
        }
        "expired" => {
            application.advance_to_day(131)?;
        }
        _ => return Err(test_error("unknown codec test state")),
    }
    Ok(book.snapshot()?)
}

fn codec_encode_state(
    application_id: &str,
    state: &str,
) -> Result<(IpoApplicationBookSnapshotV1, String), Box<dyn Error>> {
    let snapshot = codec_book_snapshot_for_state(application_id, state)?;
    let encoded = encode_ipo_application_book_snapshot(&snapshot)
        .map_err(|error| test_error(&format!("{state} encode failed: {error}")))?;
    Ok((snapshot, encoded))
}

#[test]
fn ipo_book_codec_roundtrips_all_lifecycle_states() -> Result<(), Box<dyn Error>> {
    for state in [
        "candidate",
        "roadshow",
        "listing-prepared",
        "listed",
        "tranche-prepared",
        "released",
        "cancelled",
        "expired",
    ] {
        let (snapshot, encoded) = codec_encode_state(&format!("codec-state-{state}"), state)?;
        let decoded = decode_ipo_application_book_snapshot(&encoded)?;
        assert_eq!(decoded, snapshot, "state {state} did not roundtrip");
        assert_eq!(
            encode_ipo_application_book_snapshot(&decoded)?,
            encoded,
            "state {state} did not re-encode byte-stably"
        );
        assert!(!encoded.contains('\n'), "state {state} contains whitespace");
    }
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_noncanonical_and_tampered_documents() -> Result<(), Box<dyn Error>> {
    let (_, encoded) = codec_encode_state("codec-tamper", "candidate")?;
    assert!(decode_ipo_application_book_snapshot(&encoded).is_ok());
    assert!(decode_ipo_application_book_snapshot(&format!(" {encoded}")).is_err());
    assert!(decode_ipo_application_book_snapshot(&encoded[..encoded.len() - 1]).is_err());

    let duplicate = encoded.replacen(
        "\"schemaVersion\":1",
        "\"schemaVersion\":1,\"schemaVersion\":1",
        1,
    );
    assert_ne!(duplicate, encoded);
    assert!(decode_ipo_application_book_snapshot(&duplicate).is_err());

    let mut unknown: serde_json::Value = serde_json::from_str(&encoded)?;
    unknown
        .as_object_mut()
        .ok_or_else(|| test_error("codec root is not an object"))?
        .insert("unexpected".to_owned(), serde_json::Value::Bool(true));
    assert!(decode_ipo_application_book_snapshot(&serde_json::to_string(&unknown)?).is_err());

    let mut missing: serde_json::Value = serde_json::from_str(&encoded)?;
    missing["applications"][0]
        .as_object_mut()
        .ok_or_else(|| test_error("application is not an object"))?
        .remove("lastGameDay");
    assert!(decode_ipo_application_book_snapshot(&serde_json::to_string(&missing)?).is_err());

    let mut bad_hash: serde_json::Value = serde_json::from_str(&encoded)?;
    bad_hash["stateHash"] = serde_json::Value::String("0".repeat(64));
    assert!(decode_ipo_application_book_snapshot(&serde_json::to_string(&bad_hash)?).is_err());

    let mut bad_policy: serde_json::Value = serde_json::from_str(&encoded)?;
    bad_policy["policyId"] = serde_json::Value::String("other-policy".to_owned());
    assert!(decode_ipo_application_book_snapshot(&serde_json::to_string(&bad_policy)?).is_err());

    let mut bad_status: serde_json::Value = serde_json::from_str(&encoded)?;
    bad_status["applications"][0]["status"] = serde_json::Value::String("UNKNOWN".to_owned());
    assert!(decode_ipo_application_book_snapshot(&serde_json::to_string(&bad_status)?).is_err());

    let mut bad_nested_hash: serde_json::Value = serde_json::from_str(&encoded)?;
    bad_nested_hash["applications"][0]["submission"]["submissionHash"] =
        serde_json::Value::String("0".repeat(64));
    assert!(
        decode_ipo_application_book_snapshot(&serde_json::to_string(&bad_nested_hash)?).is_err()
    );
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_duplicate_and_issuer_conflicting_applications(
) -> Result<(), Box<dyn Error>> {
    let (_, listed_a) = codec_encode_state("codec-listed-a", "listed")?;
    let (_, listed_b) = codec_encode_state("codec-listed-b", "listed")?;
    let mut duplicate_listed: serde_json::Value = serde_json::from_str(&listed_a)?;
    let second_listed: serde_json::Value = serde_json::from_str(&listed_b)?;
    duplicate_listed["applications"]
        .as_array_mut()
        .ok_or_else(|| test_error("listed applications are not an array"))?
        .push(second_listed["applications"][0].clone());
    assert!(
        decode_ipo_application_book_snapshot(&serde_json::to_string(&duplicate_listed)?).is_err()
    );

    let (_, candidate) = codec_encode_state("codec-active", "candidate")?;
    let mut active_after_listed: serde_json::Value = serde_json::from_str(&listed_a)?;
    active_after_listed["applications"]
        .as_array_mut()
        .ok_or_else(|| test_error("listed applications are not an array"))?
        .push(serde_json::from_str::<serde_json::Value>(&candidate)?["applications"][0].clone());
    assert!(
        decode_ipo_application_book_snapshot(&serde_json::to_string(&active_after_listed)?)
            .is_err()
    );

    let mut duplicate_id: serde_json::Value = serde_json::from_str(&listed_a)?;
    let duplicate_application = duplicate_id["applications"][0].clone();
    duplicate_id["applications"]
        .as_array_mut()
        .ok_or_else(|| test_error("listed applications are not an array"))?
        .push(duplicate_application);
    assert!(decode_ipo_application_book_snapshot(&serde_json::to_string(&duplicate_id)?).is_err());
    Ok(())
}
