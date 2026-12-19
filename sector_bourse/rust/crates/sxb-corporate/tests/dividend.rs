//! NPC 分红公告、权益方向、记录日幂等和支付状态测试。

use sxb_corporate::{
    DividendActionV1, DividendClaimStatusV1, DividendEntitlementDirectionV1, DividendRegistryV1,
};
use sxb_types::Money;

fn action() -> Result<DividendActionV1, Box<dyn std::error::Error>> {
    Ok(DividendActionV1::new(
        "dividend-core-2026".to_owned(),
        "company-core".to_owned(),
        "equity:core".to_owned(),
        10,
        12,
        13,
        15,
        Money::from_minor_units(10),
    )?)
}

#[test]
fn long_and_short_claims_use_distinct_directions_and_amounts(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut registry = DividendRegistryV1::empty();
    registry.announce(action()?)?;
    let (long, long_status) = registry
        .record_claim("dividend-core-2026", "acct-long", "equity:core", 100, 12)?
        .ok_or("long claim was not created")?;
    assert_eq!(long_status, DividendClaimStatusV1::Applied);
    assert_eq!(long.direction(), DividendEntitlementDirectionV1::Receivable);
    assert_eq!(long.amount(), Money::from_minor_units(1_000));

    let (short, short_status) = registry
        .record_claim("dividend-core-2026", "acct-short", "equity:core", -40, 12)?
        .ok_or("short claim was not created")?;
    assert_eq!(short_status, DividendClaimStatusV1::Applied);
    assert_eq!(short.direction(), DividendEntitlementDirectionV1::Payable);
    assert_eq!(short.amount(), Money::from_minor_units(400));
    assert_ne!(long.claim_id(), short.claim_id());
    Ok(())
}

#[test]
fn claim_requires_record_day_and_replays_without_duplicate_amount(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut registry = DividendRegistryV1::empty();
    registry.announce(action()?)?;
    assert!(registry
        .record_claim("dividend-core-2026", "acct-long", "equity:core", 100, 11,)
        .is_err());
    let first = registry
        .record_claim("dividend-core-2026", "acct-long", "equity:core", 100, 12)?
        .ok_or("initial claim was not created")?;
    let replay = registry
        .record_claim("dividend-core-2026", "acct-long", "equity:core", 100, 12)?
        .ok_or("replayed claim was not returned")?;
    assert_eq!(replay.1, DividendClaimStatusV1::Replayed);
    assert_eq!(first.0.claim_id(), replay.0.claim_id());
    assert_eq!(first.0.amount(), replay.0.amount());
    assert_eq!(registry.claims().len(), 1);
    assert!(registry
        .record_claim("dividend-core-2026", "acct-long", "equity:core", 101, 12,)
        .is_err());
    Ok(())
}

#[test]
fn action_transitions_are_ordered_and_idempotent() -> Result<(), Box<dyn std::error::Error>> {
    let mut action = action()?;
    action.mark_recorded(12)?;
    action.mark_recorded(12)?;
    action.mark_payable(15)?;
    action.mark_payable(15)?;
    action.mark_paid()?;
    action.mark_paid()?;
    assert_eq!(action.status().persisted_name(), "PAID");
    assert!(action.mark_recorded(12).is_err());
    Ok(())
}
