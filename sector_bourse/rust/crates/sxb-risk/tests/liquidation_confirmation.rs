//! 硬强平确认门的离线行为测试。
//!
//! 测试覆盖两个有效 tick、异常报价忽略、已确认状态保持、风险恢复重置、重复观察幂等、同 tick
//! 身份冲突以及 tick/保存代倒退。测试不访问游戏、账本、订单、UI 或持久化。
//!
//! 最近修改：2026-12-07 13:13:00 +08:00

use sxb_risk::{
    decode_liquidation_confirmation_state, encode_liquidation_confirmation_state,
    LiquidationConfirmationErrorCode, LiquidationConfirmationInputV1,
    LiquidationConfirmationPolicyV1, LiquidationConfirmationStateV1,
    LiquidationConfirmationStatusV1, LiquidationRiskEvidenceV1, StockRiskStatusV1,
};
use sxb_types::GenerationId;

const ACCOUNT: &str = "acct-confirmation";
const POLICY: &str = "stock-risk-retail-2x-v1";

fn evidence(
    tick: i64,
    generation: u64,
    hash_byte: char,
) -> Result<LiquidationRiskEvidenceV1, Box<dyn std::error::Error>> {
    Ok(LiquidationRiskEvidenceV1::new(
        tick,
        GenerationId::from_numeric(generation)?,
        hash_byte.to_string().repeat(64),
    )?)
}

fn input(
    status: StockRiskStatusV1,
    evidence: LiquidationRiskEvidenceV1,
    risk_price_valid: bool,
) -> Result<LiquidationConfirmationInputV1, Box<dyn std::error::Error>> {
    Ok(LiquidationConfirmationInputV1::new(
        ACCOUNT.to_owned(),
        POLICY.to_owned(),
        status,
        evidence,
        risk_price_valid,
    )?)
}

fn new_state() -> Result<LiquidationConfirmationStateV1, Box<dyn std::error::Error>> {
    Ok(LiquidationConfirmationStateV1::new(
        ACCOUNT.to_owned(),
        POLICY.to_owned(),
        LiquidationConfirmationPolicyV1::current_default(),
    )?)
}

#[test]
fn two_distinct_valid_ticks_are_required_and_confirmation_persists(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    let first = state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?)?;
    assert_eq!(
        first.status(),
        LiquidationConfirmationStatusV1::PendingNextTick
    );
    assert_eq!(first.valid_breach_ticks(), 1);
    assert_eq!(first.first_breach_tick(), Some(10));
    assert!(!first.can_create_or_reuse_plan());

    let second = state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(11, 1, 'b')?,
        true,
    )?)?;
    assert_eq!(second.status(), LiquidationConfirmationStatusV1::Confirmed);
    assert_eq!(second.valid_breach_ticks(), 2);
    assert_eq!(second.confirmed_tick(), Some(11));
    assert!(second.can_create_or_reuse_plan());

    let still = state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(12, 2, 'c')?,
        true,
    )?)?;
    assert_eq!(
        still.status(),
        LiquidationConfirmationStatusV1::StillConfirmed
    );
    assert_eq!(still.valid_breach_ticks(), 2);
    assert_eq!(still.confirmed_tick(), Some(11));
    assert!(still.can_create_or_reuse_plan());
    Ok(())
}

#[test]
fn confirmation_state_round_trips_canonical_snapshot_and_rejects_tamper(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?)?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(11, 1, 'b')?,
        true,
    )?)?;
    let encoded = encode_liquidation_confirmation_state(&state)?;
    let decoded = decode_liquidation_confirmation_state(&encoded)?;
    assert_eq!(decoded, state);
    assert_eq!(encode_liquidation_confirmation_state(&decoded)?, encoded);

    let tampered = encoded.replacen("\"validBreachTicks\":2", "\"validBreachTicks\":1", 1);
    assert_ne!(tampered, encoded);
    assert_eq!(
        decode_liquidation_confirmation_state(&tampered)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::InvalidSnapshot)
    );
    Ok(())
}

#[test]
fn repeated_observation_replays_without_double_counting() -> Result<(), Box<dyn std::error::Error>>
{
    let mut state = new_state()?;
    let observation = input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?;
    let first = state.observe(&observation)?;
    assert_eq!(
        first.status(),
        LiquidationConfirmationStatusV1::PendingNextTick
    );
    let replay = state.observe(&observation)?;
    assert_eq!(replay.status(), LiquidationConfirmationStatusV1::Replayed);
    assert_eq!(replay.valid_breach_ticks(), 1);
    assert_eq!(state.valid_breach_ticks(), 1);
    Ok(())
}

#[test]
fn same_tick_with_changed_evidence_or_status_is_rejected() -> Result<(), Box<dyn std::error::Error>>
{
    let mut state = new_state()?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?)?;
    assert_eq!(
        state
            .observe(&input(
                StockRiskStatusV1::LiquidationRequired,
                evidence(10, 1, 'b')?,
                true,
            )?)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::ObservationIdentityConflict)
    );

    let mut second_state = new_state()?;
    let observation = input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?;
    second_state.observe(&observation)?;
    let changed_status = LiquidationConfirmationInputV1::new(
        ACCOUNT.to_owned(),
        POLICY.to_owned(),
        StockRiskStatusV1::MarginCall,
        observation.risk_evidence().clone(),
        true,
    )?;
    assert_eq!(
        second_state
            .observe(&changed_status)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::ObservationIdentityConflict)
    );
    Ok(())
}

#[test]
fn invalid_price_tick_does_not_count_or_clear_breach_progress(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?)?;
    let invalid = state.observe(&input(
        StockRiskStatusV1::Healthy,
        evidence(11, 1, 'b')?,
        false,
    )?)?;
    assert_eq!(
        invalid.status(),
        LiquidationConfirmationStatusV1::InvalidPriceIgnored
    );
    assert_eq!(invalid.valid_breach_ticks(), 1);
    assert!(!invalid.can_create_or_reuse_plan());

    let confirmed = state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(12, 1, 'c')?,
        true,
    )?)?;
    assert_eq!(
        confirmed.status(),
        LiquidationConfirmationStatusV1::Confirmed
    );
    assert_eq!(confirmed.confirmed_tick(), Some(12));
    Ok(())
}

#[test]
fn invalid_price_after_confirmation_does_not_reauthorize_same_tick_trigger(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?)?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(11, 1, 'b')?,
        true,
    )?)?;
    let invalid = state.observe(&input(
        StockRiskStatusV1::MarginCall,
        evidence(12, 2, 'c')?,
        false,
    )?)?;
    assert_eq!(
        invalid.status(),
        LiquidationConfirmationStatusV1::InvalidPriceIgnored
    );
    assert!(!invalid.can_create_or_reuse_plan());
    assert!(state.is_confirmed());
    Ok(())
}

#[test]
fn recovery_resets_pending_and_confirmed_state() -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?)?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(11, 1, 'b')?,
        true,
    )?)?;
    let reset = state.observe(&input(
        StockRiskStatusV1::Healthy,
        evidence(12, 2, 'c')?,
        true,
    )?)?;
    assert_eq!(
        reset.status(),
        LiquidationConfirmationStatusV1::ResetByRecovery
    );
    assert_eq!(reset.valid_breach_ticks(), 0);
    assert_eq!(reset.first_breach_tick(), None);
    assert_eq!(reset.confirmed_tick(), None);
    assert!(!reset.can_create_or_reuse_plan());
    assert!(!state.is_confirmed());
    Ok(())
}

#[test]
fn tick_and_generation_regression_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    state.observe(&input(
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 2, 'a')?,
        true,
    )?)?;
    assert_eq!(
        state
            .observe(&input(
                StockRiskStatusV1::LiquidationRequired,
                evidence(9, 3, 'b')?,
                true,
            )?)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::InvalidObservation)
    );
    assert_eq!(
        state
            .observe(&input(
                StockRiskStatusV1::LiquidationRequired,
                evidence(11, 1, 'c')?,
                true,
            )?)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::InvalidObservation)
    );
    Ok(())
}

#[test]
fn identity_mismatch_and_invalid_policy_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let mut state = new_state()?;
    let wrong_account = LiquidationConfirmationInputV1::new(
        "other-account".to_owned(),
        POLICY.to_owned(),
        StockRiskStatusV1::LiquidationRequired,
        evidence(10, 1, 'a')?,
        true,
    )?;
    assert_eq!(
        state
            .observe(&wrong_account)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::IdentityMismatch)
    );
    assert_eq!(
        LiquidationConfirmationPolicyV1::new(1)
            .err()
            .map(|error| error.code()),
        Some(LiquidationConfirmationErrorCode::InvalidPolicy)
    );
    Ok(())
}
