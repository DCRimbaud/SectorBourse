//! 商品现金结算合约持仓、保证金、mark、到期和快照回归。

use sxb_products::{
    decode_commodity_contract_book, encode_commodity_contract_book, CommodityCloseCommandV1,
    CommodityContractBookSnapshotV1, CommodityContractBookV1, CommodityContractPolicyV1,
    CommodityContractV1, CommodityExpireToCashCommandV1, CommodityKeyV1, CommodityMarginPolicyV1,
    CommodityMarkToMarketCommandV1, CommodityMutationStatusV1, CommodityOpenCommandV1,
    CommodityPositionSideV1, CommoditySettlementMarkV1, ProductErrorCode,
};
use sxb_types::{Money, Price, Quantity, RatePpm};

fn commodity() -> Result<CommodityKeyV1, Box<dyn std::error::Error>> {
    Ok(CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?)
}

fn contract_policy() -> Result<CommodityContractPolicyV1, Box<dyn std::error::Error>> {
    Ok(CommodityContractPolicyV1::current_default()?)
}

fn contract() -> Result<CommodityContractV1, Box<dyn std::error::Error>> {
    Ok(contract_policy()?.current_contract(&commodity()?, 0)?)
}

fn margin_policy() -> Result<CommodityMarginPolicyV1, Box<dyn std::error::Error>> {
    Ok(CommodityMarginPolicyV1::current_default()?)
}

fn open_command(
    request: &str,
    account: &str,
    side: CommodityPositionSideV1,
    quantity: i64,
    price: i64,
    game_day: u64,
    fee: i64,
) -> Result<CommodityOpenCommandV1, Box<dyn std::error::Error>> {
    Ok(CommodityOpenCommandV1::new(
        request.to_owned(),
        account.to_owned(),
        contract()?,
        side,
        Quantity::from_units(quantity)?,
        Price::from_raw(price)?,
        game_day,
        Money::from_minor_units(fee),
        format!("margin-{request}"),
    )?)
}

fn close_command(
    request: &str,
    account: &str,
    side: CommodityPositionSideV1,
    quantity: i64,
    price: i64,
    game_day: u64,
    fee: i64,
) -> Result<CommodityCloseCommandV1, Box<dyn std::error::Error>> {
    Ok(CommodityCloseCommandV1::new(
        request.to_owned(),
        account.to_owned(),
        contract()?,
        side,
        Quantity::from_units(quantity)?,
        Price::from_raw(price)?,
        game_day,
        Money::from_minor_units(fee),
    )?)
}

fn mark(
    id: &str,
    contract: CommodityContractV1,
    day: u64,
    price: i64,
    certified_tick: u64,
    valid_until_tick: u64,
    hash_byte: char,
) -> Result<CommoditySettlementMarkV1, Box<dyn std::error::Error>> {
    Ok(CommoditySettlementMarkV1::new(
        id.to_owned(),
        contract,
        day,
        Price::from_raw(price)?,
        certified_tick,
        valid_until_tick,
        format!("source-{id}"),
        hash_byte.to_string().repeat(64),
    )?)
}

fn open_current(
    book: &mut CommodityContractBookV1,
    command: &CommodityOpenCommandV1,
    margin_policy: &CommodityMarginPolicyV1,
) -> Result<sxb_products::CommodityTradeOutcomeV1, sxb_products::ProductError> {
    book.open(
        command,
        &CommodityContractPolicyV1::current_default()?,
        margin_policy,
    )
}

#[test]
fn margin_policy_enforces_two_times_max_and_default_hash() -> Result<(), Box<dyn std::error::Error>>
{
    let policy = margin_policy()?;
    assert_eq!(policy.initial_margin_ppm().ppm(), 500_000);
    assert_eq!(policy.maintenance_margin_ppm().ppm(), 300_000);
    assert_eq!(policy.policy_hash().len(), 64);
    let notional = Money::from_minor_units(1_000_001);
    assert_eq!(policy.initial_margin(notional)?.minor_units(), 500_001);
    assert_eq!(policy.maintenance_margin(notional)?.minor_units(), 300_000);
    assert!(CommodityMarginPolicyV1::new(
        "too-much-leverage".to_owned(),
        RatePpm::from_unit_interval(499_999)?,
        RatePpm::from_unit_interval(300_000)?,
    )
    .is_err());
    let no_leverage = CommodityMarginPolicyV1::new(
        "cash-only".to_owned(),
        RatePpm::from_unit_interval(1_000_000)?,
        RatePpm::from_unit_interval(1_000_000)?,
    )?;
    assert_eq!(no_leverage.initial_margin(notional)?, notional);
    Ok(())
}

#[test]
fn long_and_short_open_freeze_contract_and_margin() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let expected_contract = contract()?;
    let mut book = CommodityContractBookV1::empty()?;
    let long = open_current(
        &mut book,
        &open_command(
            "long-open",
            "acct-alpha",
            CommodityPositionSideV1::Long,
            10,
            100_000,
            1,
            100,
        )?,
        &policy,
    )?;
    let short = open_current(
        &mut book,
        &open_command(
            "short-open",
            "acct-alpha",
            CommodityPositionSideV1::Short,
            8,
            110_000,
            2,
            50,
        )?,
        &policy,
    )?;
    assert_eq!(long.status(), CommodityMutationStatusV1::Applied);
    assert_eq!(short.status(), CommodityMutationStatusV1::Applied);
    assert_eq!(book.positions().len(), 2);
    assert!(book
        .positions()
        .values()
        .all(|position| position.contract() == &expected_contract));
    assert!(book
        .positions()
        .values()
        .all(|position| position.initial_margin() > Money::zero()));
    assert!(book
        .positions()
        .values()
        .all(|position| position.maintenance_margin() < position.initial_margin()));

    let next = contract_policy()?.current_contract(&commodity()?, 30)?;
    assert_ne!(
        next.contract_instrument_id(),
        expected_contract.contract_instrument_id()
    );
    assert!(book
        .positions()
        .values()
        .all(|position| position.contract() == &expected_contract));
    Ok(())
}

#[test]
fn fifo_partial_close_realizes_oldest_lot_and_replays() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    let first = open_current(
        &mut book,
        &open_command(
            "fifo-open-1",
            "acct-fifo",
            CommodityPositionSideV1::Long,
            4,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let second = open_current(
        &mut book,
        &open_command(
            "fifo-open-2",
            "acct-fifo",
            CommodityPositionSideV1::Long,
            6,
            110_000,
            2,
            0,
        )?,
        &policy,
    )?;
    let close = close_command(
        "fifo-close",
        "acct-fifo",
        CommodityPositionSideV1::Long,
        5,
        130_000,
        3,
        100,
    )?;
    let result = book.close(&close)?;
    assert_eq!(result.status(), CommodityMutationStatusV1::Applied);
    assert_eq!(
        result.affected_position_ids(),
        &[
            first.affected_position_ids()[0].clone(),
            second.affected_position_ids()[0].clone(),
        ]
    );
    assert_eq!(result.intent().realized_pnl().minor_units(), 14_000_000);
    assert_eq!(result.intent().cash_delta().minor_units(), 13_999_900);
    assert!(result.intent().margin_delta().is_negative());
    assert!(!book
        .positions()
        .contains_key(&first.affected_position_ids()[0]));
    assert_eq!(
        book.positions()[&second.affected_position_ids()[0]]
            .quantity()
            .units(),
        5
    );

    let before = book.state_hash().to_owned();
    let replay = book.close(&close)?;
    assert_eq!(replay.status(), CommodityMutationStatusV1::Replayed);
    assert_eq!(book.state_hash(), before);
    Ok(())
}

#[test]
fn short_partial_close_uses_opposite_price_direction() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "short-close-open",
            "acct-short",
            CommodityPositionSideV1::Short,
            3,
            120_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let result = book.close(&close_command(
        "short-close",
        "acct-short",
        CommodityPositionSideV1::Short,
        2,
        100_000,
        2,
        0,
    )?)?;
    assert_eq!(result.intent().realized_pnl().minor_units(), 4_000_000);
    assert_eq!(book.positions().len(), 1);
    assert_eq!(
        book.positions()
            .values()
            .next()
            .ok_or("remaining short position is missing")?
            .quantity()
            .units(),
        1
    );
    Ok(())
}

#[test]
fn failed_open_or_close_keeps_the_book_unchanged() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    let before = book.state_hash().to_owned();
    let wrong_policy = CommodityMarginPolicyV1::new(
        "commodity-margin-other".to_owned(),
        RatePpm::from_unit_interval(500_000)?,
        RatePpm::from_unit_interval(300_000)?,
    )?;
    let rejected = open_current(
        &mut book,
        &open_command(
            "wrong-policy-open",
            "acct-rollback",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            1,
            0,
        )?,
        &wrong_policy,
    );
    assert_eq!(
        rejected.map_err(|failure| failure.code()),
        Err(ProductErrorCode::ComponentMismatch)
    );
    assert_eq!(book.state_hash(), before);
    assert!(book.positions().is_empty());

    open_current(
        &mut book,
        &open_command(
            "valid-rollback-open",
            "acct-rollback",
            CommodityPositionSideV1::Long,
            2,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let valid_hash = book.state_hash().to_owned();
    let over_close = book.close(&close_command(
        "over-close",
        "acct-rollback",
        CommodityPositionSideV1::Long,
        3,
        110_000,
        2,
        0,
    )?);
    assert_eq!(
        over_close.map_err(|failure| failure.code()),
        Err(ProductErrorCode::InvalidState)
    );
    assert_eq!(book.state_hash(), valid_hash);
    Ok(())
}

#[test]
fn certified_mark_updates_risk_only_and_rejects_conflicts() -> Result<(), Box<dyn std::error::Error>>
{
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "mark-open",
            "acct-mark",
            CommodityPositionSideV1::Long,
            10,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let intent_count = book.intents().len();
    let first_mark = mark("mark-day-2", contract()?, 2, 120_000, 10, 20, 'a')?;
    let mark_command = CommodityMarkToMarketCommandV1::new(2, 10, first_mark.clone())?;
    let outcome = book.mark_to_market(&mark_command)?;
    assert_eq!(outcome.status(), CommodityMutationStatusV1::Applied);
    assert_eq!(book.intents().len(), intent_count);
    let marked_position = book
        .positions()
        .values()
        .next()
        .ok_or("marked position is missing")?;
    assert_eq!(
        marked_position
            .last_mark()
            .ok_or("position mark is missing")?
            .unrealized_pnl()
            .minor_units(),
        20_000_000
    );
    let before = book.state_hash().to_owned();
    assert_eq!(
        book.mark_to_market(&mark_command)?.status(),
        CommodityMutationStatusV1::Replayed
    );
    assert_eq!(book.state_hash(), before);

    let later_open = open_current(
        &mut book,
        &open_command(
            "mark-open-later",
            "acct-mark",
            CommodityPositionSideV1::Long,
            1,
            105_000,
            2,
            0,
        )?,
        &policy,
    )?;
    let reapplied = book.mark_to_market(&mark_command)?;
    assert_eq!(reapplied.status(), CommodityMutationStatusV1::Applied);
    assert_eq!(
        reapplied.marked_position_ids(),
        later_open.affected_position_ids()
    );
    let before = book.state_hash().to_owned();
    let intent_count = book.intents().len();

    let same_day_conflict = CommodityMarkToMarketCommandV1::new(
        2,
        11,
        mark("mark-day-2-conflict", contract()?, 2, 121_000, 10, 20, 'b')?,
    )?;
    assert!(book.mark_to_market(&same_day_conflict).is_err());
    assert_eq!(book.state_hash(), before);
    assert_eq!(book.intents().len(), intent_count);
    Ok(())
}

#[test]
fn mark_rejects_future_expired_and_contract_mismatch() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "mark-fail-open",
            "acct-mark-fail",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let future = CommodityMarkToMarketCommandV1::new(
        1,
        5,
        mark("future-mark", contract()?, 2, 110_000, 1, 10, 'c')?,
    )?;
    assert!(book.mark_to_market(&future).is_err());
    let expired = CommodityMarkToMarketCommandV1::new(
        2,
        11,
        mark("expired-mark", contract()?, 2, 110_000, 1, 10, 'd')?,
    )?;
    assert!(book.mark_to_market(&expired).is_err());
    let other_contract = contract_policy()?.current_contract(&commodity()?, 30)?;
    let mismatch = CommodityMarkToMarketCommandV1::new(
        2,
        5,
        mark(
            "wrong-contract-mark",
            other_contract,
            2,
            110_000,
            1,
            10,
            'e',
        )?,
    )?;
    assert!(book.mark_to_market(&mismatch).is_err());
    Ok(())
}

#[test]
fn mark_rejects_dates_before_open_and_expiry_day_boundaries(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    let opened = open_current(
        &mut book,
        &open_command(
            "mark-time-open",
            "acct-mark-time",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            2,
            0,
        )?,
        &policy,
    )?;
    assert_eq!(opened.status(), CommodityMutationStatusV1::Applied);
    let before_open_mark = CommodityMarkToMarketCommandV1::new(
        2,
        5,
        mark("mark-before-open", contract()?, 1, 110_000, 1, 10, '6')?,
    )?;
    assert!(book.mark_to_market(&before_open_mark).is_err());

    book.mark_to_market(&CommodityMarkToMarketCommandV1::new(
        30,
        6,
        mark("mark-before-expiry", contract()?, 29, 110_000, 1, 20, '7')?,
    )?)?;
    let expiry_day_mark = CommodityMarkToMarketCommandV1::new(
        30,
        21,
        mark("mark-on-expiry-day", contract()?, 30, 110_000, 21, 30, '8')?,
    )?;
    assert!(book.mark_to_market(&expiry_day_mark).is_err());
    Ok(())
}

#[test]
fn expiry_rejects_final_mark_before_last_trade_day() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let old_contract = contract()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "early-final-open",
            "acct-early-final",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let before = book.state_hash().to_owned();
    let command = CommodityExpireToCashCommandV1::new(
        "early-final".to_owned(),
        "acct-early-final".to_owned(),
        old_contract.clone(),
        30,
        100,
        mark("early-final-mark", old_contract, 27, 110_000, 90, 110, 'a')?,
    )?;
    assert!(book.expire_to_cash(&command).is_err());
    assert_eq!(book.state_hash(), before);
    Ok(())
}

#[test]
fn expiry_settles_long_and_short_once_without_auto_roll() -> Result<(), Box<dyn std::error::Error>>
{
    let policy = margin_policy()?;
    let old_contract = contract()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "expiry-long",
            "acct-expiry",
            CommodityPositionSideV1::Long,
            2,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    open_current(
        &mut book,
        &open_command(
            "expiry-short",
            "acct-expiry",
            CommodityPositionSideV1::Short,
            3,
            120_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let final_mark = mark(
        "expiry-final",
        old_contract.clone(),
        30,
        110_000,
        100,
        110,
        'f',
    )?;
    let command = CommodityExpireToCashCommandV1::new(
        "expiry-command".to_owned(),
        "acct-expiry".to_owned(),
        old_contract.clone(),
        30,
        100,
        final_mark.clone(),
    )?;
    let outcome = book.expire_to_cash(&command)?;
    assert_eq!(outcome.status(), CommodityMutationStatusV1::Applied);
    assert_eq!(outcome.settlement().intents().len(), 2);
    assert_eq!(outcome.settlement().long_quantity().units(), 2);
    assert_eq!(outcome.settlement().short_quantity().units(), 3);
    assert!(outcome.settlement().cash_delta().minor_units() > 0);
    assert!(outcome.settlement().margin_release().minor_units() > 0);
    assert!(book.positions().is_empty());
    let next_contract = contract_policy()?.current_contract(&commodity()?, 30)?;
    assert!(!book.positions().values().any(|position| {
        position.contract().contract_instrument_id() == next_contract.contract_instrument_id()
    }));
    let before = book.state_hash().to_owned();
    assert_eq!(
        book.expire_to_cash(&command)?.status(),
        CommodityMutationStatusV1::Replayed
    );
    assert_eq!(book.state_hash(), before);

    let conflicting_mark = mark(
        "expiry-final-conflict",
        old_contract.clone(),
        30,
        111_000,
        100,
        110,
        '9',
    )?;
    let conflicting = CommodityExpireToCashCommandV1::new(
        "expiry-command".to_owned(),
        "acct-expiry".to_owned(),
        old_contract,
        30,
        100,
        conflicting_mark,
    )?;
    assert!(book.expire_to_cash(&conflicting).is_err());
    assert_eq!(book.state_hash(), before);
    Ok(())
}

#[test]
fn expired_contract_cannot_open_and_current_contract_does_not_rewrite_book(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    let old_contract = contract()?;
    open_current(
        &mut book,
        &open_command(
            "frozen-open",
            "acct-frozen",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    let before = book.state_hash().to_owned();
    let expired_open = CommodityOpenCommandV1::new(
        "expired-open".to_owned(),
        "acct-frozen".to_owned(),
        old_contract.clone(),
        CommodityPositionSideV1::Long,
        Quantity::from_units(1)?,
        Price::from_raw(100_000)?,
        30,
        Money::zero(),
        "margin-expired".to_owned(),
    )?;
    assert_eq!(
        open_current(&mut book, &expired_open, &policy).map_err(|failure| failure.code()),
        Err(ProductErrorCode::InvalidState)
    );
    assert_eq!(book.state_hash(), before);
    assert!(book
        .positions()
        .values()
        .all(|position| position.contract() == &old_contract));
    Ok(())
}

#[test]
fn open_rejects_a_contract_that_is_not_the_policy_selected_current_contract(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let canonical = contract()?;
    let forged = CommodityContractV1::new(
        "commodity-forged-series".to_owned(),
        commodity()?,
        "commodity-contract:forged".to_owned(),
        canonical.last_trade_game_day(),
        canonical.expiry_game_day(),
        canonical.multiplier_units(),
        canonical.margin_policy_id().to_owned(),
    )?;
    let command = CommodityOpenCommandV1::new(
        "forged-contract-open".to_owned(),
        "acct-forged".to_owned(),
        forged,
        CommodityPositionSideV1::Long,
        Quantity::from_units(1)?,
        Price::from_raw(100_000)?,
        1,
        Money::zero(),
        "margin-forged".to_owned(),
    )?;
    let mut book = CommodityContractBookV1::empty()?;
    let before = book.state_hash().to_owned();
    assert_eq!(
        open_current(&mut book, &command, &policy).map_err(|failure| failure.code()),
        Err(ProductErrorCode::ComponentMismatch)
    );
    assert_eq!(book.state_hash(), before);
    assert!(book.positions().is_empty());
    Ok(())
}

#[test]
fn snapshot_roundtrip_and_fail_closed_tampering() -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "snapshot-open",
            "acct-snapshot",
            CommodityPositionSideV1::Long,
            2,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    book.mark_to_market(&CommodityMarkToMarketCommandV1::new(
        2,
        10,
        mark("snapshot-mark", contract()?, 2, 110_000, 5, 20, '1')?,
    )?)?;
    let snapshot = CommodityContractBookSnapshotV1::new(book.clone());
    let encoded = encode_commodity_contract_book(&snapshot)?;
    let decoded = decode_commodity_contract_book(&encoded)?;
    assert_eq!(decoded.book(), &book);
    assert_eq!(encode_commodity_contract_book(&decoded)?, encoded);

    let unknown = encoded.replacen('{', "{\"unknown\":0,", 1);
    assert!(decode_commodity_contract_book(&unknown).is_err());
    let tampered_hash = encoded.replacen(book.state_hash(), &"0".repeat(64), 1);
    assert!(decode_commodity_contract_book(&tampered_hash).is_err());

    let mut value: serde_json::Value = serde_json::from_str(&encoded)?;
    let duplicate = value["positions"][0].clone();
    value["positions"]
        .as_array_mut()
        .ok_or("positions is not an array")?
        .push(duplicate);
    assert!(decode_commodity_contract_book(&serde_json::to_string(&value)?).is_err());

    let old_contract = contract()?;
    let mut expired = CommodityContractBookV1::empty()?;
    open_current(
        &mut expired,
        &open_command(
            "snapshot-expiry-open",
            "acct-snapshot-expiry",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    expired.expire_to_cash(&CommodityExpireToCashCommandV1::new(
        "snapshot-expiry".to_owned(),
        "acct-snapshot-expiry".to_owned(),
        old_contract.clone(),
        30,
        100,
        mark(
            "snapshot-expiry-mark",
            old_contract,
            30,
            110_000,
            100,
            110,
            '5',
        )?,
    )?)?;
    let expired_snapshot = CommodityContractBookSnapshotV1::new(expired.clone());
    let expired_encoded = encode_commodity_contract_book(&expired_snapshot)?;
    assert_eq!(
        decode_commodity_contract_book(&expired_encoded)?.book(),
        &expired
    );
    Ok(())
}

#[test]
fn same_day_mark_advancement_and_next_day_are_deterministic(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "mark-days-open",
            "acct-mark-days",
            CommodityPositionSideV1::Long,
            1,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    book.mark_to_market(&CommodityMarkToMarketCommandV1::new(
        2,
        5,
        mark("mark-a", contract()?, 2, 110_000, 1, 10, '2')?,
    )?)?;
    let before_regression = book.state_hash().to_owned();
    assert!(book
        .mark_to_market(&CommodityMarkToMarketCommandV1::new(
            2,
            6,
            mark("mark-lower-day", contract()?, 1, 120_000, 1, 10, '3',)?,
        )?)
        .is_err());
    assert_eq!(book.state_hash(), before_regression);
    assert_eq!(
        book.mark_to_market(&CommodityMarkToMarketCommandV1::new(
            3,
            11,
            mark("mark-next-day", contract()?, 3, 115_000, 11, 20, '4',)?,
        )?)?
        .status(),
        CommodityMutationStatusV1::Applied
    );
    Ok(())
}

struct FixedSeedRng {
    state: u64,
}

impl FixedSeedRng {
    const fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let Ok(divisor) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(divisor) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

fn corruption_snapshot() -> Result<String, Box<dyn std::error::Error>> {
    let policy = margin_policy()?;
    let mut book = CommodityContractBookV1::empty()?;
    open_current(
        &mut book,
        &open_command(
            "corruption-open",
            "acct-corruption",
            CommodityPositionSideV1::Long,
            2,
            100_000,
            1,
            0,
        )?,
        &policy,
    )?;
    book.mark_to_market(&CommodityMarkToMarketCommandV1::new(
        2,
        10,
        mark("corruption-mark", contract()?, 2, 110_000, 5, 20, '7')?,
    )?)?;
    let snapshot = CommodityContractBookSnapshotV1::new(book);
    encode_commodity_contract_book(&snapshot).map_err(Into::into)
}

fn assert_corruption_rejected(label: &str, source: &str) -> Result<(), Box<dyn std::error::Error>> {
    use std::panic::{catch_unwind, AssertUnwindSafe};

    match catch_unwind(AssertUnwindSafe(|| decode_commodity_contract_book(source))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(decoded)) => Err(format!(
            "{label}: corrupted commodity contract book was accepted; canonical={}",
            encode_commodity_contract_book(&decoded)?
        )
        .into()),
        Err(_) => Err(format!("{label}: commodity codec panicked on corrupted input").into()),
    }
}

#[test]
fn fixed_seed_commodity_book_corruption_fails_closed_without_panicking(
) -> Result<(), Box<dyn std::error::Error>> {
    let encoded = corruption_snapshot()?;
    let snapshot = decode_commodity_contract_book(&encoded)?;
    assert_eq!(encode_commodity_contract_book(&snapshot)?, encoded);

    for end in 0..encoded.len() {
        let prefix = encoded
            .get(..end)
            .ok_or("truncation boundary escaped encoded book")?;
        assert_corruption_rejected(&format!("truncate/end={end}"), prefix)?;
    }

    const FIXED_SEED: u64 = 0x5342_5052_4f44_5543;
    const CASES_PER_OPERATION: usize = 128;
    let operations = [
        (FIXED_SEED ^ 0x4249_545f_464c_4950, "bit-flip"),
        (FIXED_SEED ^ 0x5245_504c_4143_4531, "replace"),
        (FIXED_SEED ^ 0x494e_5345_5254_3031, "insert"),
        (FIXED_SEED ^ 0x4445_4c45_5445_3031, "delete"),
    ];
    for (seed, operation) in operations {
        let mut rng = FixedSeedRng::new(seed);
        for case_index in 0..CASES_PER_OPERATION {
            let mut bytes = encoded.as_bytes().to_vec();
            let detail = match operation {
                "bit-flip" => {
                    let offset = rng.bounded(bytes.len());
                    let bit = u8::try_from(rng.bounded(7))?;
                    let target = bytes.get_mut(offset).ok_or("bit-flip offset escaped")?;
                    *target ^= 1u8 << bit;
                    format!("offset={offset}/bit={bit}")
                }
                "replace" => {
                    let offset = rng.bounded(bytes.len());
                    let target = bytes.get_mut(offset).ok_or("replace offset escaped")?;
                    let mut replacement = 0x21 + u8::try_from(rng.bounded(94))?;
                    if replacement == *target {
                        replacement = if replacement == 0x7e {
                            0x21
                        } else {
                            replacement + 1
                        };
                    }
                    *target = replacement;
                    format!("offset={offset}/byte={replacement:#04x}")
                }
                "insert" => {
                    let offset = rng.bounded(bytes.len().saturating_add(1));
                    let inserted = 0x21 + u8::try_from(rng.bounded(94))?;
                    bytes.insert(offset, inserted);
                    format!("offset={offset}/byte={inserted:#04x}")
                }
                "delete" => {
                    if bytes.is_empty() {
                        return Err("corruption fixture unexpectedly empty".into());
                    }
                    let offset = rng.bounded(bytes.len());
                    let removed = bytes.remove(offset);
                    format!("offset={offset}/byte={removed:#04x}")
                }
                _ => return Err("unknown corruption operation".into()),
            };
            let mutated = String::from_utf8(bytes)?;
            assert_corruption_rejected(
                &format!(
                    "fixed-seed/seed={seed:#018x}/case={case_index}/operation={operation}/{detail}"
                ),
                &mutated,
            )?;
        }
    }
    Ok(())
}
