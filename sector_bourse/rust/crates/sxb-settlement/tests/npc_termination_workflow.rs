//! NPC 终止工作流定向集成测试。

use std::collections::BTreeMap;
use std::error::Error;
use sxb_ledger::{AccountCode, LedgerTransaction};
use sxb_settlement::{
    decode_termination_store_snapshot, encode_termination_store_snapshot,
    termination_market_evidence_hash, termination_position_payload_hash, CompanyTerminationEventV1,
    NpcTerminationWorkflowV1, SettlementError, TerminationCashAccountEvidenceV1,
    TerminationCashEvidenceStatusV1, TerminationClosingPriceHistoryStatusV1,
    TerminationClosingPriceHistoryV1, TerminationClosingPriceSnapshotV1, TerminationCompanyStateV1,
    TerminationExecutionPlanOutcomeV1, TerminationExecutionPlanRequestV1,
    TerminationInstrumentLifecycleV1, TerminationLiquidityQuoteStatusV1,
    TerminationLiquidityQuoteV1, TerminationMarketClockV1, TerminationMarketMarkV1,
    TerminationPositionAccountV1, TerminationPositionLotV1, TerminationPriceFallbackV1,
    TerminationPriceReasonCodeV1, TerminationPriceRecordOutcomeV1, TerminationPriceRequestV1,
    TerminationQueueStatusV1, TerminationReferencePricePolicyV1, TerminationSettlementCommandV1,
    TerminationSettlementInputV1, TerminationSettlementReasonCodeV1, TerminationSettlementStatusV1,
};
use sxb_types::{GenerationId, Money, Price, RateBps, RatePpm};

const ACCOUNT: &str = "account-a";
const COMPANY: &str = "company-dynamic";
const INSTRUMENT: &str = "equity:a";
const EVENT: &str = "termination-a";
const GENERATION_ID: u64 = 1;
const SETTLEMENT_DAY: u64 = 10;
const STATE_GENERATION: u64 = 7;
const SETTLEMENT_TICK: u64 = 70;

fn sha(byte: char) -> String {
    std::iter::repeat_n(byte, 64).collect()
}

fn sha_day(day: u64) -> String {
    format!("{day:064x}")
}

fn whole_credits(credits: i64) -> Result<Money, SettlementError> {
    Money::from_whole_credits(credits).map_err(|failure| SettlementError::new(failure.to_string()))
}

fn price_credits(credits: i64) -> Result<Price, SettlementError> {
    let raw = credits
        .checked_mul(10_000)
        .ok_or_else(|| SettlementError::new("price fixture overflow"))?;
    Price::from_raw(raw).map_err(|failure| SettlementError::new(failure.to_string()))
}

fn fee_policy(
    fixed_credits: i64,
) -> Result<sxb_settlement::TerminationFeePolicyV1, SettlementError> {
    sxb_settlement::TerminationFeePolicyV1::new(
        "fee-default".to_owned(),
        1,
        RatePpm::from_unit_interval(0)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        whole_credits(fixed_credits)?,
        RateBps::from_minor_units(0)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
    )
}

fn event(
    fee: &sxb_settlement::TerminationFeePolicyV1,
) -> Result<CompanyTerminationEventV1, SettlementError> {
    let unsigned = CompanyTerminationEventV1::new(
        EVENT.to_owned(),
        "termination-a-key".to_owned(),
        COMPANY.to_owned(),
        INSTRUMENT.to_owned(),
        sxb_settlement::TerminationKindV1::StockDelist,
        10,
        sha('b'),
        sha('1'),
        fee.fee_policy_hash().to_owned(),
        fee.fixed_fee(),
        sha('0'),
    )?;
    let event_hash = unsigned.recompute_event_hash()?;
    CompanyTerminationEventV1::new(
        unsigned.event_id().to_owned(),
        unsigned.idempotency_key().to_owned(),
        unsigned.company_id().to_owned(),
        unsigned.instrument_id().to_owned(),
        unsigned.kind(),
        unsigned.game_day(),
        unsigned.company_state_hash().to_owned(),
        unsigned.source_evidence_hash().to_owned(),
        unsigned.fee_policy_hash().to_owned(),
        unsigned.termination_fee(),
        event_hash,
    )
}

fn policy() -> Result<TerminationReferencePricePolicyV1, SettlementError> {
    TerminationReferencePricePolicyV1::stock_default_v1(
        "stock-default".to_owned(),
        1,
        Price::from_raw(1).map_err(|failure| SettlementError::new(failure.to_string()))?,
    )
}

fn histories() -> Result<Vec<(u64, u64, TerminationClosingPriceHistoryV1)>, SettlementError> {
    let build = |first: u64, last: u64, end: u64, uncertified_tail: bool| {
        let mut samples = Vec::new();
        for day in first..=last {
            let credits = i64::try_from(day)
                .map_err(|_| SettlementError::new("fixture day exceeds i64"))?
                .checked_add(99)
                .ok_or_else(|| SettlementError::new("fixture credit overflow"))?;
            samples.push(TerminationClosingPriceSnapshotV1::new(
                format!("close-{day}"),
                INSTRUMENT.to_owned(),
                day,
                price_credits(credits)?,
                day.checked_mul(10)
                    .ok_or_else(|| SettlementError::new("fixture tick overflow"))?,
                day,
                sha_day(day),
                true,
            )?);
        }
        if uncertified_tail {
            samples.push(TerminationClosingPriceSnapshotV1::new(
                "close-11-unverified".to_owned(),
                INSTRUMENT.to_owned(),
                11,
                price_credits(999)?,
                110,
                11,
                sha_day(11),
                false,
            )?);
        }
        TerminationClosingPriceHistoryV1::new(
            INSTRUMENT.to_owned(),
            end,
            TerminationClosingPriceHistoryStatusV1::Complete,
            samples,
        )
    };
    Ok(vec![
        (1, 9, build(1, 9, 10, false)?),
        (1, 10, build(1, 10, 11, true)?),
    ])
}

fn sample_lots() -> Result<Vec<TerminationPositionLotV1>, SettlementError> {
    Ok(vec![
        TerminationPositionLotV1::new(
            "lot-a".to_owned(),
            INSTRUMENT.to_owned(),
            4,
            1,
            whole_credits(80)?,
            "fill-a".to_owned(),
        )?,
        TerminationPositionLotV1::new(
            "lot-b".to_owned(),
            INSTRUMENT.to_owned(),
            3,
            2,
            whole_credits(100)?,
            "fill-b".to_owned(),
        )?,
        TerminationPositionLotV1::new(
            "lot-c".to_owned(),
            INSTRUMENT.to_owned(),
            3,
            3,
            whole_credits(120)?,
            "fill-c".to_owned(),
        )?,
    ])
}

fn position(
    version: u64,
    lots: Vec<TerminationPositionLotV1>,
) -> Result<TerminationPositionAccountV1, SettlementError> {
    let payload_hash = termination_position_payload_hash(ACCOUNT, version, &lots)?;
    TerminationPositionAccountV1::new(ACCOUNT.to_owned(), version, payload_hash, lots)
}

struct Fixture {
    workflow: NpcTerminationWorkflowV1,
    event: CompanyTerminationEventV1,
    record: sxb_settlement::TerminationPriceRecordV1,
    plan: sxb_settlement::TerminationExecutionPlanV1,
    quote: TerminationLiquidityQuoteV1,
    market_hash: String,
    mark_hash: String,
    initial_position: TerminationPositionAccountV1,
}

impl Fixture {
    fn new(
        fixed_fee_credits: i64,
        budget_minor_units: i64,
        daily_minor_units: i64,
        cash_free: Money,
    ) -> Result<Self, Box<dyn Error>> {
        let mut workflow = NpcTerminationWorkflowV1::new()?;
        let fee = fee_policy(fixed_fee_credits)?;
        let event = event(&fee)?;
        let request =
            TerminationPriceRequestV1::new(EVENT.to_owned(), INSTRUMENT.to_owned(), 10, 11, 2, 10)?;
        let histories = histories()?;
        let price = workflow.evaluate_price(&request, &policy()?, &histories[1].2, &event);
        if price.outcome() != TerminationPriceRecordOutcomeV1::Created {
            return Err("termination price was not certified".into());
        }
        let record = price
            .record()
            .cloned()
            .ok_or("certified price record is missing")?;
        let plan_request = TerminationExecutionPlanRequestV1::new(
            EVENT.to_owned(),
            record.record_id().to_owned(),
            1,
            fee,
            "budget-policy".to_owned(),
            1,
            sha('f'),
            100,
            2,
        )?;
        let plan_result = workflow.issue_plan(&plan_request, &event);
        if plan_result.outcome() != TerminationExecutionPlanOutcomeV1::Created {
            return Err("termination plan was not created".into());
        }
        let plan = plan_result
            .plan()
            .cloned()
            .ok_or("termination plan is missing")?;
        let mark_hash = sha('d');
        let market_hash = market_hash(SETTLEMENT_TICK, SETTLEMENT_DAY, &mark_hash)?;
        let quote = quote(
            "quote-1",
            &plan,
            &record,
            &event,
            &market_hash,
            Money::from_minor_units(budget_minor_units),
            Money::from_minor_units(daily_minor_units),
            SETTLEMENT_DAY,
            SETTLEMENT_TICK,
        )?;
        if workflow.register_quote(quote.clone())
            != Ok(sxb_settlement::TerminationQuoteRegistrationOutcomeV1::Created)
        {
            return Err("termination quote was not registered".into());
        }
        let initial_position = position(1, sample_lots()?)?;
        let _ = cash_free;
        Ok(Self {
            workflow,
            event,
            record,
            plan,
            quote,
            market_hash,
            mark_hash,
            initial_position,
        })
    }

    fn command(
        &self,
        key: &str,
        quote: &TerminationLiquidityQuoteV1,
        market_hash: &str,
        settlement_day: u64,
    ) -> Result<TerminationSettlementCommandV1, SettlementError> {
        TerminationSettlementCommandV1::new(
            key.to_owned(),
            ACCOUNT.to_owned(),
            COMPANY.to_owned(),
            INSTRUMENT.to_owned(),
            self.plan.plan_id().to_owned(),
            quote.quote_id().to_owned(),
            quote.quote_hash().to_owned(),
            sha('b'),
            market_hash.to_owned(),
            GenerationId::from_numeric(GENERATION_ID)
                .map_err(|failure| SettlementError::new(failure.to_string()))?,
            settlement_day,
            STATE_GENERATION,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn input(
        &self,
        positions: TerminationPositionAccountV1,
        cash_free: Money,
        ledger_version: u64,
        day: u64,
        tick: u64,
        market_hash: &str,
        mark_hash: &str,
        ledger_transaction: Option<LedgerTransaction>,
    ) -> Result<TerminationSettlementInputV1, SettlementError> {
        let company = TerminationCompanyStateV1::new(
            TerminationInstrumentLifecycleV1::DelistPending,
            false,
            sha('b'),
        )?;
        let clock = TerminationMarketClockV1::new(
            tick,
            day,
            market_hash.to_owned(),
            BTreeMap::from([(INSTRUMENT.to_owned(), mark_hash.to_owned())]),
        )?;
        let mark = TerminationMarketMarkV1::new(
            INSTRUMENT.to_owned(),
            mark_hash.to_owned(),
            STATE_GENERATION,
        )?;
        let cash = TerminationCashAccountEvidenceV1::new(
            cash_free,
            ledger_version,
            ledger_version,
            TerminationCashEvidenceStatusV1::Match,
        )?;
        Ok(TerminationSettlementInputV1::new(
            GenerationId::from_numeric(GENERATION_ID)
                .map_err(|failure| SettlementError::new(failure.to_string()))?,
            Some(company),
            Some(clock),
            Some(mark),
            positions,
            cash,
            false,
            false,
            ledger_transaction,
        ))
    }
}

#[allow(clippy::too_many_arguments)]
fn quote(
    quote_id: &str,
    plan: &sxb_settlement::TerminationExecutionPlanV1,
    record: &sxb_settlement::TerminationPriceRecordV1,
    event: &CompanyTerminationEventV1,
    market_hash: &str,
    notional_budget: Money,
    remaining_daily_notional: Money,
    settlement_day: u64,
    tick: u64,
) -> Result<TerminationLiquidityQuoteV1, SettlementError> {
    TerminationLiquidityQuoteV1::new(
        quote_id.to_owned(),
        format!("{quote_id}-idempotency"),
        plan.plan_id().to_owned(),
        plan.plan_hash().to_owned(),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        event.event_id().to_owned(),
        event.event_hash().to_owned(),
        record.record_id().to_owned(),
        record.record_series_id().to_owned(),
        record.record_version(),
        record.record_hash().to_owned(),
        record.game_day(),
        record.collection_end_game_day(),
        record.sample_window_hash().to_owned(),
        record.state_generation(),
        settlement_day,
        STATE_GENERATION,
        market_hash.to_owned(),
        notional_budget,
        remaining_daily_notional,
        plan.fee_policy_hash().to_owned(),
        plan.fee_policy_version(),
        plan.settlement_fee_rate(),
        plan.fixed_fee(),
        plan.explicit_termination_haircut(),
        plan.settlement_mode(),
        plan.settlement_queue_policy_version(),
        plan.settlement_budget_policy_hash().to_owned(),
        1,
        sha('7'),
        tick.checked_add(100)
            .ok_or_else(|| SettlementError::new("quote expiry overflow"))?,
        TerminationLiquidityQuoteStatusV1::Certified,
        "NONE".to_owned(),
    )
}

fn market_hash(tick: u64, day: u64, mark_hash: &str) -> Result<String, SettlementError> {
    termination_market_evidence_hash(
        tick,
        day,
        &BTreeMap::from([(INSTRUMENT.to_owned(), mark_hash.to_owned())]),
    )
}

#[test]
fn price_filters_unverified_samples_quantizes_median_and_reuses_after_restore(
) -> Result<(), Box<dyn Error>> {
    let mut workflow = NpcTerminationWorkflowV1::new()?;
    let fee = fee_policy(10)?;
    let event = event(&fee)?;
    let request =
        TerminationPriceRequestV1::new(EVENT.to_owned(), INSTRUMENT.to_owned(), 10, 11, 2, 10)?;
    let history = &histories()?[1].2;
    let created = workflow.evaluate_price(&request, &policy()?, history, &event);
    assert_eq!(created.outcome(), TerminationPriceRecordOutcomeV1::Created);
    let record = created.record().ok_or("created record missing")?;
    assert_eq!(record.certified_median().map(Price::raw), Some(1_045_000));
    assert_eq!(record.selected_samples().len(), 10);
    assert_eq!(record.selected_samples()[0].game_day(), 1);
    assert_eq!(record.selected_samples()[9].game_day(), 10);
    assert!(record
        .selected_samples()
        .iter()
        .all(|sample| sample.effective_weight().ppm() == 100_000));
    assert_eq!(record.record_version(), 1);

    let existing = workflow.evaluate_price(&request, &policy()?, history, &event);
    assert_eq!(
        existing.outcome(),
        TerminationPriceRecordOutcomeV1::Existing
    );
    assert_eq!(
        existing.record().map(|value| value.record_id()),
        Some(record.record_id())
    );

    let plan_request = TerminationExecutionPlanRequestV1::new(
        EVENT.to_owned(),
        record.record_id().to_owned(),
        1,
        fee,
        "budget-policy".to_owned(),
        1,
        sha('f'),
        100,
        2,
    )?;
    assert_eq!(
        workflow.issue_plan(&plan_request, &event).outcome(),
        TerminationExecutionPlanOutcomeV1::Created
    );
    assert_eq!(
        workflow.issue_plan(&plan_request, &event).outcome(),
        TerminationExecutionPlanOutcomeV1::Existing
    );

    let encoded = encode_termination_store_snapshot(workflow.store_snapshot())?;
    let decoded = decode_termination_store_snapshot(&encoded)?;
    let mut restored = NpcTerminationWorkflowV1::restore(decoded)?;
    let replayed_price = restored.evaluate_price(&request, &policy()?, history, &event);
    assert_eq!(
        replayed_price.outcome(),
        TerminationPriceRecordOutcomeV1::Existing
    );
    assert_eq!(
        replayed_price.record().map(|value| value.record_id()),
        Some(record.record_id())
    );
    assert_eq!(
        restored.issue_plan(&plan_request, &event).outcome(),
        TerminationExecutionPlanOutcomeV1::Existing
    );
    Ok(())
}

#[test]
fn deferred_price_appends_superseding_certified_version() -> Result<(), Box<dyn Error>> {
    let mut workflow = NpcTerminationWorkflowV1::new()?;
    let fee = fee_policy(10)?;
    let event = event(&fee)?;
    let history_fixtures = histories()?;
    let request_day_10 =
        TerminationPriceRequestV1::new(EVENT.to_owned(), INSTRUMENT.to_owned(), 10, 10, 2, 10)?;
    let first =
        workflow.evaluate_price(&request_day_10, &policy()?, &history_fixtures[0].2, &event);
    assert_eq!(first.outcome(), TerminationPriceRecordOutcomeV1::Deferred);
    assert_eq!(
        first.reason_code(),
        Some(TerminationPriceReasonCodeV1::SampleInsufficient)
    );
    let first_id = first.record().map(|record| record.record_id().to_owned());
    assert!(first_id.is_some());

    let certified_history = TerminationClosingPriceHistoryV1::new(
        INSTRUMENT.to_owned(),
        10,
        TerminationClosingPriceHistoryStatusV1::Complete,
        history_fixtures[1].2.samples()[..10].to_vec(),
    )?;
    let second = workflow.evaluate_price(&request_day_10, &policy()?, &certified_history, &event);
    assert_eq!(second.outcome(), TerminationPriceRecordOutcomeV1::Created);
    let second_record = second.record().ok_or("certified record missing")?;
    assert_eq!(second_record.record_version(), 2);
    assert_eq!(second_record.supersedes_record_id(), first_id.as_deref());
    assert_eq!(
        workflow
            .price_record_versions(second_record.record_series_id())
            .len(),
        2
    );
    Ok(())
}

#[test]
fn multi_batch_fifo_fee_cashflow_and_replay_survive_store_restore() -> Result<(), Box<dyn Error>> {
    let initial_cash = whole_credits(1000)?;
    let mut fixture = Fixture::new(10, 6_000_000, 20_000_000, initial_cash)?;
    let command_one = fixture.command("batch-1", &fixture.quote, &fixture.market_hash, 10)?;
    let input_one = fixture.input(
        fixture.initial_position.clone(),
        initial_cash,
        1,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        None,
    )?;
    let proposal_one =
        fixture
            .workflow
            .prepare_settlement(&command_one, Some(&fixture.event), &input_one);
    assert_eq!(
        proposal_one.result().status(),
        TerminationSettlementStatusV1::Applied
    );
    let batch_one = proposal_one.batch().ok_or("batch one missing")?;
    let batch_one_id = batch_one.batch_id().to_owned();
    let cashflow_one = proposal_one.cashflow().ok_or("cashflow one missing")?;
    let queue_one = proposal_one.queue().ok_or("queue one missing")?;
    assert_eq!(batch_one.batch_quantity().units(), 5);
    assert_eq!(cashflow_one.carrying_amount().minor_units(), 4_200_000);
    assert_eq!(cashflow_one.termination_fee().minor_units(), 100_000);
    assert_eq!(cashflow_one.net_cashflow().minor_units(), 5_125_000);
    assert_eq!(cashflow_one.cash_increase().minor_units(), 5_125_000);
    assert_eq!(
        queue_one.status(),
        TerminationQueueStatusV1::PartiallySettled
    );
    assert_eq!(queue_one.remaining_quantity().units(), 5);
    assert_eq!(queue_one.next_batch_sequence(), 2);
    let next_position_one = proposal_one
        .host_effects()
        .ok_or("host effects one missing")?
        .next_position_account()
        .clone();
    let ledger_one = proposal_one
        .host_effects()
        .ok_or("host effects one missing")?
        .ledger_transaction()
        .clone();
    assert!(ledger_one
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::LongPosition));
    let applied_one = fixture.workflow.commit_prepared_settlement(proposal_one)?;
    assert_eq!(applied_one.status(), TerminationSettlementStatusV1::Applied);
    assert_eq!(
        next_position_one
            .lots()
            .iter()
            .map(TerminationPositionLotV1::signed_quantity)
            .collect::<Vec<_>>(),
        vec![2, 3]
    );

    let replay_input = fixture.input(
        next_position_one.clone(),
        whole_credits(487)?,
        2,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        Some(ledger_one.clone()),
    )?;
    let replay =
        fixture
            .workflow
            .prepare_settlement(&command_one, Some(&fixture.event), &replay_input);
    assert_eq!(
        replay.result().status(),
        TerminationSettlementStatusV1::Replayed
    );
    assert!(replay.host_effects().is_none());
    assert_eq!(
        replay.batch().map(|batch| batch.batch_id()),
        Some(batch_one_id.as_str())
    );

    let conflicting = fixture.command("batch-1", &fixture.quote, &fixture.market_hash, 11)?;
    let conflict =
        fixture
            .workflow
            .prepare_settlement(&conflicting, Some(&fixture.event), &replay_input);
    assert_eq!(
        conflict.result().status(),
        TerminationSettlementStatusV1::Conflict
    );
    assert_eq!(
        conflict.result().reason_code(),
        Some(TerminationSettlementReasonCodeV1::IdempotencyConflict)
    );
    assert_eq!(
        fixture.workflow.store_snapshot().batches().len(),
        1,
        "conflict must not mutate committed state"
    );

    let command_two = fixture.command("batch-2", &fixture.quote, &fixture.market_hash, 10)?;
    let input_two = fixture.input(
        next_position_one,
        whole_credits(487)?,
        2,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        Some(ledger_one),
    )?;
    let proposal_two =
        fixture
            .workflow
            .prepare_settlement(&command_two, Some(&fixture.event), &input_two);
    assert_eq!(
        proposal_two.result().status(),
        TerminationSettlementStatusV1::Applied
    );
    assert_eq!(
        proposal_two
            .cashflow()
            .map(|cashflow| cashflow.carrying_amount().minor_units()),
        Some(5_600_000)
    );
    assert_eq!(
        proposal_two.queue().map(|queue| queue.status()),
        Some(TerminationQueueStatusV1::Settled)
    );
    assert!(proposal_two
        .host_effects()
        .and_then(|effects| effects.company_settlement())
        .is_some());
    let final_position = proposal_two
        .host_effects()
        .ok_or("host effects two missing")?
        .next_position_account()
        .clone();
    let ledger_two = proposal_two
        .host_effects()
        .ok_or("host effects two missing")?
        .ledger_transaction()
        .clone();
    assert!(final_position.lots().is_empty());
    assert_eq!(final_position.version(), 3);
    fixture.workflow.commit_prepared_settlement(proposal_two)?;

    let snapshot = fixture.workflow.store_snapshot();
    assert_eq!(snapshot.settlement_entries().len(), 2);
    assert_eq!(snapshot.batches().len(), 2);
    assert_eq!(snapshot.cashflows().len(), 2);
    assert_eq!(snapshot.queues().len(), 1);
    let encoded = encode_termination_store_snapshot(snapshot)?;
    let decoded = decode_termination_store_snapshot(&encoded)?;
    let restored = NpcTerminationWorkflowV1::restore(decoded)?;
    let replay_input_two = fixture.input(
        final_position,
        whole_credits(975)?,
        3,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        Some(ledger_two),
    )?;
    let replayed =
        restored.prepare_settlement(&command_two, Some(&fixture.event), &replay_input_two);
    assert_eq!(
        replayed.result().status(),
        TerminationSettlementStatusV1::Replayed
    );
    assert_eq!(
        replayed.batch().map(|batch| batch.batch_sequence()),
        Some(2)
    );
    Ok(())
}

#[test]
fn cross_day_quote_resets_daily_budget_but_preserves_queue_sequence() -> Result<(), Box<dyn Error>>
{
    let daily = 5 * 1_045_000;
    let initial_cash = whole_credits(1000)?;
    let mut fixture = Fixture::new(10, 6_000_000, daily, initial_cash)?;
    let command_one = fixture.command("day-10-1", &fixture.quote, &fixture.market_hash, 10)?;
    let input_one = fixture.input(
        fixture.initial_position.clone(),
        initial_cash,
        1,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        None,
    )?;
    let proposal_one =
        fixture
            .workflow
            .prepare_settlement(&command_one, Some(&fixture.event), &input_one);
    assert_eq!(
        proposal_one.result().status(),
        TerminationSettlementStatusV1::Applied
    );
    let position_after_one = proposal_one
        .host_effects()
        .ok_or("host effects missing")?
        .next_position_account()
        .clone();
    fixture.workflow.commit_prepared_settlement(proposal_one)?;

    let command_same_day = fixture.command("day-10-2", &fixture.quote, &fixture.market_hash, 10)?;
    let same_day_input = fixture.input(
        position_after_one.clone(),
        whole_credits(487)?,
        2,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        None,
    )?;
    let same_day = fixture.workflow.prepare_settlement(
        &command_same_day,
        Some(&fixture.event),
        &same_day_input,
    );
    assert_eq!(
        same_day.result().status(),
        TerminationSettlementStatusV1::Deferred
    );
    assert_eq!(
        same_day.result().reason_code(),
        Some(TerminationSettlementReasonCodeV1::NoLiquidity)
    );
    let hash_before_defer = fixture.workflow.store_snapshot().state_hash().to_owned();
    assert_eq!(
        hash_before_defer,
        fixture.workflow.store_snapshot().state_hash()
    );

    let next_day_market = market_hash(71, 11, &fixture.mark_hash)?;
    let next_quote = quote(
        "quote-2",
        &fixture.plan,
        &fixture.record,
        &fixture.event,
        &next_day_market,
        Money::from_minor_units(6_000_000),
        Money::from_minor_units(daily),
        11,
        71,
    )?;
    assert_eq!(
        fixture.workflow.register_quote(next_quote.clone()),
        Ok(sxb_settlement::TerminationQuoteRegistrationOutcomeV1::Created)
    );
    let command_next_day = fixture.command("day-11-2", &next_quote, &next_day_market, 11)?;
    let next_day_input = fixture.input(
        position_after_one,
        whole_credits(487)?,
        2,
        11,
        71,
        &next_day_market,
        &fixture.mark_hash,
        None,
    )?;
    let next_day = fixture.workflow.prepare_settlement(
        &command_next_day,
        Some(&fixture.event),
        &next_day_input,
    );
    assert_eq!(
        next_day.result().status(),
        TerminationSettlementStatusV1::Applied
    );
    assert_eq!(
        next_day.batch().map(|batch| batch.batch_sequence()),
        Some(2)
    );
    assert_eq!(
        next_day.queue().map(|queue| queue.status()),
        Some(TerminationQueueStatusV1::Settled)
    );
    Ok(())
}

#[test]
fn fee_above_gross_consumes_cash_then_creates_debt() -> Result<(), Box<dyn Error>> {
    let cash = whole_credits(500)?;
    let fixture = Fixture::new(2000, 0, 0, cash)?;
    let command = fixture.command("debt", &fixture.quote, &fixture.market_hash, 10)?;
    let input = fixture.input(
        fixture.initial_position.clone(),
        cash,
        1,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        None,
    )?;
    let proposal = fixture
        .workflow
        .prepare_settlement(&command, Some(&fixture.event), &input);
    assert_eq!(
        proposal.result().status(),
        TerminationSettlementStatusV1::Applied
    );
    let cashflow = proposal.cashflow().ok_or("cashflow missing")?;
    assert_eq!(cashflow.net_cashflow().minor_units(), -9_550_000);
    assert_eq!(cashflow.cash_increase(), Money::zero());
    assert_eq!(cashflow.cash_decrease().minor_units(), 5_000_000);
    assert_eq!(cashflow.debt_increase().minor_units(), 4_550_000);
    let transaction = proposal
        .host_effects()
        .ok_or("host effects missing")?
        .ledger_transaction();
    assert!(transaction
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::CashFree));
    assert!(transaction
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::Debt));
    Ok(())
}

#[test]
fn zero_budget_and_too_large_fixed_fee_defer_without_mutation() -> Result<(), Box<dyn Error>> {
    let fixture = Fixture::new(10, 0, 0, whole_credits(1000)?)?;
    let before = fixture.workflow.store_snapshot().state_hash().to_owned();
    let command = fixture.command("zero", &fixture.quote, &fixture.market_hash, 10)?;
    let input = fixture.input(
        fixture.initial_position.clone(),
        whole_credits(1000)?,
        1,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        None,
    )?;
    let deferred = fixture
        .workflow
        .prepare_settlement(&command, Some(&fixture.event), &input);
    assert_eq!(
        deferred.result().status(),
        TerminationSettlementStatusV1::Deferred
    );
    assert_eq!(
        deferred.result().reason_code(),
        Some(TerminationSettlementReasonCodeV1::NoLiquidity)
    );
    assert!(deferred.host_effects().is_none());
    assert_eq!(before, fixture.workflow.store_snapshot().state_hash());

    let one_share = fixture
        .record
        .certified_median()
        .ok_or("median missing")?
        .raw();
    let expensive = Fixture::new(200, one_share, one_share, whole_credits(1000)?)?;
    let command = expensive.command("too-large", &expensive.quote, &expensive.market_hash, 10)?;
    let input = expensive.input(
        expensive.initial_position.clone(),
        whole_credits(1000)?,
        1,
        10,
        70,
        &expensive.market_hash,
        &expensive.mark_hash,
        None,
    )?;
    let result = expensive
        .workflow
        .prepare_settlement(&command, Some(&expensive.event), &input);
    assert_eq!(
        result.result().status(),
        TerminationSettlementStatusV1::Deferred
    );
    assert_eq!(
        result.result().reason_code(),
        Some(TerminationSettlementReasonCodeV1::NoLiquidity)
    );
    Ok(())
}

#[test]
fn empty_position_overflow_and_negative_quote_are_explicit_failures() -> Result<(), Box<dyn Error>>
{
    let fixture = Fixture::new(10, 6_000_000, 20_000_000, whole_credits(1000)?)?;
    assert!(TerminationMarketClockV1::new(
        70,
        10,
        sha('e'),
        BTreeMap::from([(INSTRUMENT.to_owned(), fixture.mark_hash.clone())]),
    )
    .is_err());
    let empty = position(1, Vec::new())?;
    let command = fixture.command("empty", &fixture.quote, &fixture.market_hash, 10)?;
    let input = fixture.input(
        empty,
        whole_credits(1000)?,
        1,
        10,
        70,
        &fixture.market_hash,
        &fixture.mark_hash,
        None,
    )?;
    let empty_result = fixture
        .workflow
        .prepare_settlement(&command, Some(&fixture.event), &input);
    assert_eq!(
        empty_result.result().status(),
        TerminationSettlementStatusV1::Rejected
    );
    assert_eq!(
        empty_result.result().reason_code(),
        Some(TerminationSettlementReasonCodeV1::NoPosition)
    );

    assert!(TerminationLiquidityQuoteV1::new(
        "negative".to_owned(),
        "negative-idem".to_owned(),
        fixture.plan.plan_id().to_owned(),
        fixture.plan.plan_hash().to_owned(),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        fixture.event.event_id().to_owned(),
        fixture.event.event_hash().to_owned(),
        fixture.record.record_id().to_owned(),
        fixture.record.record_series_id().to_owned(),
        fixture.record.record_version(),
        fixture.record.record_hash().to_owned(),
        fixture.record.game_day(),
        fixture.record.collection_end_game_day(),
        fixture.record.sample_window_hash().to_owned(),
        fixture.record.state_generation(),
        10,
        STATE_GENERATION,
        fixture.market_hash.clone(),
        Money::from_minor_units(-1),
        Money::zero(),
        fixture.plan.fee_policy_hash().to_owned(),
        fixture.plan.fee_policy_version(),
        fixture.plan.settlement_fee_rate(),
        fixture.plan.fixed_fee(),
        fixture.plan.explicit_termination_haircut(),
        fixture.plan.settlement_mode(),
        fixture.plan.settlement_queue_policy_version(),
        fixture.plan.settlement_budget_policy_hash().to_owned(),
        1,
        sha('7'),
        170,
        TerminationLiquidityQuoteStatusV1::Certified,
        "NONE".to_owned(),
    )
    .is_err());

    let max_price = Price::from_raw(1_000_000_000_000)
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    let mut samples = Vec::new();
    for day in 1..=10_u64 {
        samples.push(TerminationClosingPriceSnapshotV1::new(
            format!("max-close-{day}"),
            INSTRUMENT.to_owned(),
            day,
            max_price,
            day,
            day,
            sha_day(day),
            true,
        )?);
    }
    let max_history = TerminationClosingPriceHistoryV1::new(
        INSTRUMENT.to_owned(),
        10,
        TerminationClosingPriceHistoryStatusV1::Complete,
        samples,
    )?;
    let max_policy = TerminationReferencePricePolicyV1::new(
        "max-policy".to_owned(),
        1,
        sxb_settlement::TerminationKindV1::StockDelist,
        sxb_settlement::TerminationValueKindV1::OfficialClose,
        10,
        10,
        3,
        10,
        sxb_settlement::TerminationMedianRuleV1::AverageCenter,
        Price::from_raw(1).map_err(|failure| SettlementError::new(failure.to_string()))?,
        TerminationPriceFallbackV1::Defer,
        "official-close-median-v1".to_owned(),
    )?;
    let max_fee = fee_policy(0)?;
    let max_event = event(&max_fee)?;
    let mut overflow_workflow = NpcTerminationWorkflowV1::new()?;
    let max_request =
        TerminationPriceRequestV1::new(EVENT.to_owned(), INSTRUMENT.to_owned(), 10, 10, 2, 10)?;
    let max_record = overflow_workflow
        .evaluate_price(&max_request, &max_policy, &max_history, &max_event)
        .record()
        .cloned()
        .ok_or("max price record missing")?;
    let max_plan_request = TerminationExecutionPlanRequestV1::new(
        EVENT.to_owned(),
        max_record.record_id().to_owned(),
        1,
        max_fee,
        "budget-policy".to_owned(),
        1,
        sha('f'),
        100,
        2,
    )?;
    let max_plan = overflow_workflow
        .issue_plan(&max_plan_request, &max_event)
        .plan()
        .cloned()
        .ok_or("max plan missing")?;
    let mark_hash = sha('d');
    let market_hash = market_hash(70, 10, &mark_hash)?;
    let max_quote = quote(
        "max-quote",
        &max_plan,
        &max_record,
        &max_event,
        &market_hash,
        Money::zero(),
        Money::zero(),
        10,
        70,
    )?;
    overflow_workflow.register_quote(max_quote.clone())?;
    let huge_lot = TerminationPositionLotV1::new(
        "huge".to_owned(),
        INSTRUMENT.to_owned(),
        1_000_000_000_000,
        1,
        Money::from_minor_units(1),
        "fill-huge".to_owned(),
    )?;
    let huge_position = position(1, vec![huge_lot])?;
    let company = TerminationCompanyStateV1::new(
        TerminationInstrumentLifecycleV1::DelistPending,
        false,
        sha('b'),
    )?;
    let clock = TerminationMarketClockV1::new(
        70,
        10,
        market_hash.clone(),
        BTreeMap::from([(INSTRUMENT.to_owned(), mark_hash.clone())]),
    )?;
    let mark = TerminationMarketMarkV1::new(INSTRUMENT.to_owned(), mark_hash, STATE_GENERATION)?;
    let cash = TerminationCashAccountEvidenceV1::new(
        whole_credits(1000)?,
        1,
        1,
        TerminationCashEvidenceStatusV1::Match,
    )?;
    let overflow_command = TerminationSettlementCommandV1::new(
        "overflow".to_owned(),
        ACCOUNT.to_owned(),
        COMPANY.to_owned(),
        INSTRUMENT.to_owned(),
        max_plan.plan_id().to_owned(),
        max_quote.quote_id().to_owned(),
        max_quote.quote_hash().to_owned(),
        sha('b'),
        market_hash,
        GenerationId::from_numeric(GENERATION_ID)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        10,
        STATE_GENERATION,
    )?;
    let overflow_input = TerminationSettlementInputV1::new(
        GenerationId::from_numeric(GENERATION_ID)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Some(company),
        Some(clock),
        Some(mark),
        huge_position,
        cash,
        false,
        false,
        None,
    );
    let overflow =
        overflow_workflow.prepare_settlement(&overflow_command, Some(&max_event), &overflow_input);
    assert_eq!(
        overflow.result().status(),
        TerminationSettlementStatusV1::Rejected
    );
    assert_eq!(
        overflow.result().reason_code(),
        Some(TerminationSettlementReasonCodeV1::Overflow)
    );
    Ok(())
}
