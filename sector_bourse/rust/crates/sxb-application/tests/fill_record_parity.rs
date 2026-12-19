//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/fill_record_parity.rs
//! Crate：sxb-application
//!
//! 职责：
//!   重建冻结成交记录和运行时成交快照，验证完整经济闭包、阶段 3 FIFO 结算、市场历史和篡改拒绝。
//!
//! 边界与不变量：
//!   测试只使用离线不可变值，不发布、不持久化，也不访问游戏 API。
//!
//! 已知风险：
//!   fixture 或闭包公式变化必须同步更新冻结兼容向量，否则测试可能失去权威性。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use std::collections::BTreeMap;
use sxb_application::{
    decode_runtime_fill_market_part, decode_runtime_fill_portfolio_snapshot,
    decode_runtime_fill_snapshot, encode_runtime_fill_market_part,
    encode_runtime_fill_portfolio_snapshot, encode_runtime_fill_snapshot, FillStagedCommitRecordV1,
    FillStagedCommitStage3EvidenceV1, RuntimeFillPortfolioSnapshotV1, RuntimeFillSnapshotV1,
    RuntimeMarketPartV1,
};
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::{
    FillImpactTransitionPolicyV1, FillJournalEntryV1, FillParticipantImpactRecordV1,
    FillStagedCommitMarketStateV1, ImpactState, LiquidityDayState, LiquiditySnapshot,
};
use sxb_orders::{
    ExecutionIntentV1, FillProposalV1, OrderFillPolicy, OrderRiskPriority, OrderSide,
    OrderSortKeyV1, OrderType, PositionLotV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm};

const FIXTURE: &str = include_str!("../../../fixtures/fill/fill-record-envelope-v1.properties");
const SNAPSHOT_JSON: &str = include_str!("../../../fixtures/fill/runtime-fill-snapshot-v1.json");
const PORTFOLIO_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const ACCOUNT_ID: &str = "account-fill";
const INSTRUMENT_ID: &str = "instrument-fill";
const FILL_ID: &str = "fill-1";
const LEDGER_TRANSACTION_ID: &str = "fill-ledger-1";
const IMPACT_RECORD_ID: &str = "impact-fill-1";
const PARTICIPANT_HASH: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const BASE_HASH: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
const LIQUIDITY_POLICY_HASH: &str =
    "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
const TICK_POLICY_HASH: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
const CURVE_HASH: &str = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
const OPEN_INPUT_HASH: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";
const OPEN_INPUT_ID: &str = "open-input-1";
const JOURNAL_KEY: &str = "fill-journal/0000000001/fill-1/fill-ledger-1/impact-fill-1";

struct Fixture {
    before_market: FillStagedCommitMarketStateV1,
    after_market: FillStagedCommitMarketStateV1,
    intent: ExecutionIntentV1,
    proposal: FillProposalV1,
    ledger: LedgerTransaction,
    attribution: FillParticipantImpactRecordV1,
    journal: FillJournalEntryV1,
    policy: FillImpactTransitionPolicyV1,
}

struct Stage3Fixture {
    before_market: FillStagedCommitMarketStateV1,
    after_market: FillStagedCommitMarketStateV1,
    intent: ExecutionIntentV1,
    proposal: FillProposalV1,
    ledger: LedgerTransaction,
    attribution: FillParticipantImpactRecordV1,
    journal: FillJournalEntryV1,
    policy: FillImpactTransitionPolicyV1,
    evidence: FillStagedCommitStage3EvidenceV1,
}

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::from_numeric(1)?)
}

fn before_impact() -> Result<ImpactState, Box<dyn std::error::Error>> {
    Ok(ImpactState::new(
        1,
        1,
        INSTRUMENT_ID.to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(100)?,
        None,
        None,
        0,
        0,
        "market-math-v1".to_owned(),
        1,
    )?)
}

fn day_state(
    daily_consumed: i64,
    tick_consumed: [i64; 2],
    tick_cursor: u64,
    last_fill_sequence: u64,
    state_version: u64,
) -> Result<LiquidityDayState, Box<dyn std::error::Error>> {
    Ok(LiquidityDayState::new(
        1,
        1,
        INSTRUMENT_ID.to_owned(),
        1,
        generation()?.to_string(),
        1,
        LIQUIDITY_POLICY_HASH.to_owned(),
        OPEN_INPUT_ID.to_owned(),
        OPEN_INPUT_HASH.to_owned(),
        Quantity::from_units(100)?,
        2,
        1,
        TICK_POLICY_HASH.to_owned(),
        vec![Quantity::from_units(10)?, Quantity::from_units(20)?],
        vec![Quantity::from_units(10)?, Quantity::from_units(10)?],
        CURVE_HASH.to_owned(),
        RatePpm::from_unit_interval(1_000_000)?,
        Quantity::from_units(20)?,
        Quantity::from_units(daily_consumed)?,
        vec![
            Quantity::from_units(tick_consumed[0])?,
            Quantity::from_units(tick_consumed[1])?,
        ],
        tick_cursor,
        last_fill_sequence,
        state_version,
    )?)
}

fn snapshot(
    impact: &ImpactState,
    daily_consumed: i64,
    state_version: u64,
) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    Ok(LiquiditySnapshot::new(
        1,
        1,
        INSTRUMENT_ID.to_owned(),
        0,
        1,
        generation()?.to_string(),
        Price::from_raw(10_000)?,
        Price::from_raw(9_900)?,
        Price::from_raw(10_100)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Quantity::from_units(1)?,
        Quantity::from_units(100)?,
        Quantity::from_units(10)?,
        Quantity::from_units(20)?,
        Quantity::from_units(daily_consumed)?,
        impact.permanent_impact(),
        RateBps::from_minor_units(20)?,
        impact.permanent_impact_cap_bps(),
        impact.inventory_pressure_bps(),
        impact.inventory_pressure_cap_bps(),
        impact.state_version(),
        impact.impact_state_hash().to_owned(),
        1,
        LIQUIDITY_POLICY_HASH.to_owned(),
        BASE_HASH.to_owned(),
        OPEN_INPUT_ID.to_owned(),
        OPEN_INPUT_HASH.to_owned(),
        "liquidity-input-1".to_owned(),
        PARTICIPANT_HASH.to_owned(),
        state_version,
    )?)
}

fn fixture() -> Result<Fixture, Box<dyn std::error::Error>> {
    let generation = generation()?;
    let policy = FillImpactTransitionPolicyV1::create(
        RatePpm::from_unit_interval(1_000_000)?,
        RateBps::from_minor_units(20)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(0)?,
        "market-math-v1".to_owned(),
    )?;
    let impact = before_impact()?;
    let before_market = FillStagedCommitMarketStateV1::new(
        snapshot(&impact, 0, 1)?,
        day_state(0, [0, 0], 0, 0, 1)?,
        impact.clone(),
    )?;
    let after_impact = policy.transition(
        &impact,
        OrderSide::Buy,
        Quantity::from_units(10)?,
        Quantity::from_units(100)?,
        PARTICIPANT_HASH.to_owned(),
        FILL_ID.to_owned(),
        0,
        1,
        RateBps::from_minor_units(5)?,
        2,
    )?;
    let after_market = FillStagedCommitMarketStateV1::new(
        snapshot(&after_impact, 10, 2)?,
        day_state(10, [10, 0], 1, 1, 2)?,
        after_impact,
    )?;
    let sort_key = OrderSortKeyV1::new(
        OrderRiskPriority::Normal,
        Price::from_raw(10_000)?,
        0,
        1,
        "order-fill-1".to_owned(),
    )?;
    let intent = ExecutionIntentV1::new(
        "intent-fill-1".to_owned(),
        "client-fill-1".to_owned(),
        generation,
        INSTRUMENT_ID.to_owned(),
        OrderSide::Buy,
        Quantity::from_units(10)?,
        OrderType::Market,
        OrderFillPolicy::RemainingActive,
        None,
        None,
        None,
        sort_key,
    )?;
    let proposal = FillProposalV1::new(
        "proposal-fill-1".to_owned(),
        intent.intent_id().to_owned(),
        generation,
        0,
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        Price::from_raw(10_000)?,
        RateBps::from_minor_units(1)?,
        RateBps::from_minor_units(2)?,
        RateBps::from_minor_units(5)?,
        None,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
    )?;
    let attribution = FillParticipantImpactRecordV1::new(
        IMPACT_RECORD_ID.to_owned(),
        FILL_ID.to_owned(),
        generation,
        INSTRUMENT_ID.to_owned(),
        0,
        1,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        Quantity::from_units(0)?,
        Quantity::from_units(10)?,
        Quantity::from_units(0)?,
        Quantity::from_units(10)?,
        before_market.impact_state().permanent_impact(),
        after_market.impact_state().permanent_impact(),
        before_market.impact_state().inventory_pressure_bps(),
        after_market.impact_state().inventory_pressure_bps(),
        before_market.snapshot().snapshot_hash().to_owned(),
        after_market.snapshot().snapshot_hash().to_owned(),
        before_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        after_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        before_market.impact_state().impact_state_hash().to_owned(),
        after_market.impact_state().impact_state_hash().to_owned(),
        LEDGER_TRANSACTION_ID.to_owned(),
    )?;
    let journal = FillJournalEntryV1::new(
        JOURNAL_KEY.to_owned(),
        FILL_ID.to_owned(),
        generation,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
        LEDGER_TRANSACTION_ID.to_owned(),
        1,
        IMPACT_RECORD_ID.to_owned(),
        "proposal-fill-1".to_owned(),
        None,
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        before_market.snapshot().snapshot_hash().to_owned(),
        after_market.snapshot().snapshot_hash().to_owned(),
        before_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        after_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        before_market.impact_state().impact_state_hash().to_owned(),
        after_market.impact_state().impact_state_hash().to_owned(),
        policy.policy_hash().to_owned(),
        None,
    )?;
    let ledger = LedgerTransaction::new(
        LEDGER_TRANSACTION_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        "idem/fill-1".to_owned(),
        0,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(FILL_ID.to_owned()),
        Some("sector_bourse.fill/fill-1".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(
                AccountCode::LongPosition,
                Money::from_minor_units(100_000),
            )?,
            LedgerPosting::credit_posting(AccountCode::CashFree, Money::from_minor_units(100_000))?,
        ],
    )?;
    Ok(Fixture {
        before_market,
        after_market,
        intent,
        proposal,
        ledger,
        attribution,
        journal,
        policy,
    })
}

fn stage3_sell_fixture() -> Result<Stage3Fixture, Box<dyn std::error::Error>> {
    let generation = generation()?;
    let policy = FillImpactTransitionPolicyV1::create(
        RatePpm::from_unit_interval(1_000_000)?,
        RateBps::from_minor_units(20)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(0)?,
        "market-math-v1".to_owned(),
    )?;
    let impact = before_impact()?;
    let before_market = FillStagedCommitMarketStateV1::new(
        snapshot(&impact, 0, 1)?,
        day_state(0, [0, 0], 0, 0, 1)?,
        impact.clone(),
    )?;
    let after_impact = policy.transition(
        &impact,
        OrderSide::Sell,
        Quantity::from_units(10)?,
        Quantity::from_units(100)?,
        PARTICIPANT_HASH.to_owned(),
        FILL_ID.to_owned(),
        0,
        1,
        RateBps::from_minor_units(5)?,
        2,
    )?;
    let after_market = FillStagedCommitMarketStateV1::new(
        snapshot(&after_impact, 10, 2)?,
        day_state(10, [10, 0], 1, 1, 2)?,
        after_impact,
    )?;
    let sort_key = OrderSortKeyV1::new(
        OrderRiskPriority::Normal,
        Price::from_raw(10_000)?,
        0,
        1,
        "order-fill-1".to_owned(),
    )?;
    let intent = ExecutionIntentV1::new(
        "intent-fill-1".to_owned(),
        "client-fill-1".to_owned(),
        generation,
        INSTRUMENT_ID.to_owned(),
        OrderSide::Sell,
        Quantity::from_units(10)?,
        OrderType::Market,
        OrderFillPolicy::RemainingActive,
        None,
        None,
        None,
        sort_key,
    )?;
    let proposal = FillProposalV1::new(
        "proposal-fill-1".to_owned(),
        intent.intent_id().to_owned(),
        generation,
        0,
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        Price::from_raw(10_000)?,
        RateBps::from_minor_units(1)?,
        RateBps::from_minor_units(2)?,
        RateBps::from_minor_units(5)?,
        None,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
    )?;
    let lots = vec![PositionLotV1::new(
        "lot-1".to_owned(),
        INSTRUMENT_ID.to_owned(),
        10,
        0,
        Money::from_minor_units(10_000),
        "fill-0".to_owned(),
    )?];
    let evidence = FillStagedCommitStage3EvidenceV1::new(
        ACCOUNT_ID.to_owned(),
        1,
        "9".repeat(64),
        lots.clone(),
        lots,
        Money::from_minor_units(100_000),
        INSTRUMENT_ID.to_owned(),
    )?;
    let attribution = FillParticipantImpactRecordV1::new(
        IMPACT_RECORD_ID.to_owned(),
        FILL_ID.to_owned(),
        generation,
        INSTRUMENT_ID.to_owned(),
        0,
        1,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        Quantity::from_units(0)?,
        Quantity::from_units(10)?,
        Quantity::from_units(0)?,
        Quantity::from_units(10)?,
        before_market.impact_state().permanent_impact(),
        after_market.impact_state().permanent_impact(),
        before_market.impact_state().inventory_pressure_bps(),
        after_market.impact_state().inventory_pressure_bps(),
        before_market.snapshot().snapshot_hash().to_owned(),
        after_market.snapshot().snapshot_hash().to_owned(),
        before_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        after_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        before_market.impact_state().impact_state_hash().to_owned(),
        after_market.impact_state().impact_state_hash().to_owned(),
        LEDGER_TRANSACTION_ID.to_owned(),
    )?;
    let journal = FillJournalEntryV1::new(
        JOURNAL_KEY.to_owned(),
        FILL_ID.to_owned(),
        generation,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
        LEDGER_TRANSACTION_ID.to_owned(),
        1,
        IMPACT_RECORD_ID.to_owned(),
        "proposal-fill-1".to_owned(),
        None,
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        before_market.snapshot().snapshot_hash().to_owned(),
        after_market.snapshot().snapshot_hash().to_owned(),
        before_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        after_market
            .day_state()
            .liquidity_day_state_hash()
            .to_owned(),
        before_market.impact_state().impact_state_hash().to_owned(),
        after_market.impact_state().impact_state_hash().to_owned(),
        policy.policy_hash().to_owned(),
        Some(evidence.evidence_hash().to_owned()),
    )?;
    let ledger = LedgerTransaction::new(
        LEDGER_TRANSACTION_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        "idem/fill-1".to_owned(),
        0,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(FILL_ID.to_owned()),
        Some("sector_bourse.fill/fill-1".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(100_000))?,
            LedgerPosting::new(
                AccountCode::LongPosition,
                Money::zero(),
                Money::from_minor_units(100_000),
                Some(INSTRUMENT_ID.to_owned()),
                Some(10),
                None,
                None,
                None,
            )?,
        ],
    )?;
    Ok(Stage3Fixture {
        before_market,
        after_market,
        intent,
        proposal,
        ledger,
        attribution,
        journal,
        policy,
        evidence,
    })
}

#[test]
fn java_issued_fill_record_envelope_matches_shared_fixture(
) -> Result<(), Box<dyn std::error::Error>> {
    let fixture = fixture()?;
    let record = FillStagedCommitRecordV1::new_envelope(
        FILL_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        generation()?,
        fixture.before_market,
        fixture.after_market,
        fixture.intent,
        fixture.proposal,
        None,
        fixture.ledger,
        Money::from_minor_units(0),
        value("LedgerStagingTokenId")?.to_owned(),
        fixture.attribution,
        fixture.journal,
        fixture.policy,
        None,
    )?;
    record.validate_closure()?;
    let snapshot = RuntimeFillSnapshotV1::new(
        vec![
            record.before_market_state().clone(),
            record.after_market_state().clone(),
        ],
        vec![record.clone()],
        record.impact_transition_policy().clone(),
    )?;
    assert_eq!(
        encode_runtime_fill_snapshot(&snapshot)?,
        SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        decode_runtime_fill_snapshot(SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?,
        snapshot
    );
    let portfolio = RuntimeFillPortfolioSnapshotV1::new(
        INSTRUMENT_ID.to_owned(),
        BTreeMap::from([(INSTRUMENT_ID.to_owned(), snapshot.clone())]),
    )?;
    let market_part = RuntimeMarketPartV1::new(generation()?, portfolio.clone())?;
    assert_eq!(
        market_part.part_key(),
        "sector_bourse.gen.0000000001.market"
    );
    assert_eq!(
        market_part.encode()?,
        PORTFOLIO_JSON.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        RuntimeMarketPartV1::decode(generation()?, PORTFOLIO_JSON.trim_end_matches(['\r', '\n']))?,
        market_part
    );
    assert_eq!(
        RuntimeMarketPartV1::decode(generation()?, SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?,
        market_part
    );
    assert!(RuntimeMarketPartV1::new(GenerationId::from_numeric(2)?, portfolio.clone()).is_err());
    assert_eq!(
        encode_runtime_fill_portfolio_snapshot(&portfolio)?,
        PORTFOLIO_JSON.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        encode_runtime_fill_market_part(&portfolio)?,
        PORTFOLIO_JSON.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        decode_runtime_fill_portfolio_snapshot(PORTFOLIO_JSON.trim_end_matches(['\r', '\n']))?,
        portfolio
    );
    assert_eq!(
        decode_runtime_fill_market_part(PORTFOLIO_JSON.trim_end_matches(['\r', '\n']))?,
        portfolio
    );
    assert_eq!(
        decode_runtime_fill_market_part(SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?,
        portfolio
    );
    assert_eq!(portfolio.generation_id(), "0000000001");
    assert_eq!(portfolio.part_key(), "sector_bourse.gen.0000000001.market");
    assert_eq!(value("FillId")?, record.fill_id());
    assert_eq!(value("AccountId")?, record.account_id());
    assert_eq!(value("GenerationId")?, record.generation_id().to_string());
    assert_eq!(
        value("BeforeSnapshotHash")?,
        record.before_market_state().snapshot().snapshot_hash()
    );
    assert_eq!(
        value("AfterSnapshotHash")?,
        record.after_market_state().snapshot().snapshot_hash()
    );
    assert_eq!(
        value("BeforeDayStateHash")?,
        record
            .before_market_state()
            .day_state()
            .liquidity_day_state_hash()
    );
    assert_eq!(
        value("AfterDayStateHash")?,
        record
            .after_market_state()
            .day_state()
            .liquidity_day_state_hash()
    );
    assert_eq!(
        value("BeforeImpactStateHash")?,
        record
            .before_market_state()
            .impact_state()
            .impact_state_hash()
    );
    assert_eq!(
        value("AfterImpactStateHash")?,
        record
            .after_market_state()
            .impact_state()
            .impact_state_hash()
    );
    assert_eq!(value("IntentId")?, record.intent().intent_id());
    assert_eq!(value("ProposalId")?, record.proposal().proposal_id());
    assert_eq!(
        value("LedgerTransactionId")?,
        record.ledger_transaction().transaction_id()
    );
    assert_eq!(
        value("AttributionId")?,
        record.attribution_record().participant_impact_record_id()
    );
    assert_eq!(
        value("JournalIdempotencyKey")?,
        record.journal_entry().journal_idempotency_key()
    );
    assert_eq!(
        value("LedgerStagingTokenId")?,
        record.ledger_staging_token_id()
    );
    assert_eq!(
        value("ImpactPolicyHash")?,
        record.impact_transition_policy_hash()
    );
    assert_eq!(value("Stage3EvidencePresent")?, "false");
    assert_eq!(value("SnapshotStateHash")?, snapshot.state_hash());
    assert_eq!(value("PortfolioStateHash")?, portfolio.state_hash());
    Ok(())
}

#[test]
fn closure_rejects_wrong_ledger_notional() -> Result<(), Box<dyn std::error::Error>> {
    let mut fixture = fixture()?;
    fixture.ledger = LedgerTransaction::new(
        LEDGER_TRANSACTION_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        "idem/fill-1".to_owned(),
        0,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(FILL_ID.to_owned()),
        Some("sector_bourse.fill/fill-1".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(
                AccountCode::LongPosition,
                Money::from_minor_units(99_999),
            )?,
            LedgerPosting::credit_posting(AccountCode::CashFree, Money::from_minor_units(99_999))?,
        ],
    )?;
    let record = FillStagedCommitRecordV1::new_envelope(
        FILL_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        generation()?,
        fixture.before_market,
        fixture.after_market,
        fixture.intent,
        fixture.proposal,
        None,
        fixture.ledger,
        Money::from_minor_units(0),
        "ledger-token-fill-1".to_owned(),
        fixture.attribution,
        fixture.journal,
        fixture.policy,
        None,
    )?;
    let failure = match record.validate_closure() {
        Ok(()) => return Err("wrong ledger notional unexpectedly passed closure".into()),
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), sxb_application::ApplicationErrorCode::Fill);
    Ok(())
}

#[test]
fn closure_rejects_tampered_impact_proof() -> Result<(), Box<dyn std::error::Error>> {
    let mut fixture = fixture()?;
    fixture.proposal = FillProposalV1::new(
        "proposal-fill-1".to_owned(),
        fixture.intent.intent_id().to_owned(),
        generation()?,
        0,
        Quantity::from_units(10)?,
        Price::from_raw(10_000)?,
        Price::from_raw(10_000)?,
        RateBps::from_minor_units(1)?,
        RateBps::from_minor_units(2)?,
        RateBps::from_minor_units(6)?,
        None,
        PARTICIPANT_HASH.to_owned(),
        BASE_HASH.to_owned(),
    )?;
    let record = FillStagedCommitRecordV1::new_envelope(
        FILL_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        generation()?,
        fixture.before_market,
        fixture.after_market,
        fixture.intent,
        fixture.proposal,
        None,
        fixture.ledger,
        Money::from_minor_units(0),
        "ledger-token-fill-1".to_owned(),
        fixture.attribution,
        fixture.journal,
        fixture.policy,
        None,
    )?;
    let failure = match record.validate_closure() {
        Ok(()) => return Err("tampered impact proof unexpectedly passed closure".into()),
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), sxb_application::ApplicationErrorCode::Fill);
    Ok(())
}

#[test]
fn stage3_sell_closure_validates_fifo_and_reservation_settlement(
) -> Result<(), Box<dyn std::error::Error>> {
    let fixture = stage3_sell_fixture()?;
    let record = FillStagedCommitRecordV1::new_envelope(
        FILL_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        generation()?,
        fixture.before_market,
        fixture.after_market,
        fixture.intent,
        fixture.proposal,
        None,
        fixture.ledger,
        Money::from_minor_units(0),
        "ledger-token-fill-1".to_owned(),
        fixture.attribution,
        fixture.journal,
        fixture.policy,
        Some(fixture.evidence),
    )?;
    record.validate_closure()?;
    Ok(())
}

#[test]
fn runtime_fill_snapshot_rejects_duplicate_history_state() -> Result<(), Box<dyn std::error::Error>>
{
    let fixture = fixture()?;
    let failure = match RuntimeFillSnapshotV1::new(
        vec![fixture.before_market.clone(), fixture.before_market],
        Vec::new(),
        fixture.policy,
    ) {
        Ok(_) => return Err("duplicate history state unexpectedly passed".into()),
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), sxb_application::ApplicationErrorCode::Fill);
    Ok(())
}

#[test]
fn runtime_fill_snapshot_rejects_record_edge_missing_from_history(
) -> Result<(), Box<dyn std::error::Error>> {
    let fixture = fixture()?;
    let record = FillStagedCommitRecordV1::new_envelope(
        FILL_ID.to_owned(),
        ACCOUNT_ID.to_owned(),
        generation()?,
        fixture.before_market.clone(),
        fixture.after_market,
        fixture.intent,
        fixture.proposal,
        None,
        fixture.ledger,
        Money::from_minor_units(0),
        value("LedgerStagingTokenId")?.to_owned(),
        fixture.attribution,
        fixture.journal,
        fixture.policy.clone(),
        None,
    )?;
    let failure =
        match RuntimeFillSnapshotV1::new(vec![fixture.before_market], vec![record], fixture.policy)
        {
            Ok(_) => return Err("record edge missing from history unexpectedly passed".into()),
            Err(failure) => failure,
        };
    assert_eq!(failure.code(), sxb_application::ApplicationErrorCode::Fill);
    Ok(())
}

#[test]
fn runtime_fill_snapshot_decode_rejects_noncanonical_source(
) -> Result<(), Box<dyn std::error::Error>> {
    let source = format!(" {}", SNAPSHOT_JSON.trim_end_matches(['\r', '\n']));
    let failure = match decode_runtime_fill_snapshot(&source) {
        Ok(_) => return Err("noncanonical snapshot unexpectedly decoded".into()),
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), sxb_application::ApplicationErrorCode::Fill);
    Ok(())
}

#[test]
fn runtime_fill_portfolio_rejects_empty_market_map() -> Result<(), Box<dyn std::error::Error>> {
    let failure =
        match RuntimeFillPortfolioSnapshotV1::new(INSTRUMENT_ID.to_owned(), BTreeMap::new()) {
            Ok(_) => return Err("empty fill portfolio unexpectedly passed".into()),
            Err(failure) => failure,
        };
    assert_eq!(failure.code(), sxb_application::ApplicationErrorCode::Fill);
    Ok(())
}

fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
    FIXTURE
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}
