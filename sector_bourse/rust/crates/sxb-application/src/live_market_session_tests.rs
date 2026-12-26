//! 单一市场 owner 与执行 runtime 拆离后的定向应用测试，覆盖大账户集合的保证金容量快照往返。

use crate::{
    advance_live_market_session, decode_host_runtime_bootstrap_json,
    decode_live_cash_stock_snapshot, decode_live_market_state, encode_live_cash_stock_snapshot,
    encode_live_market_state, live_committed_state_hash_v3, project_market_activity_tick_units_v1,
    LiveMarketAdvancePlanV1, LiveMarketAdvanceResultV1, LiveMarketPriceHistoryV1,
    LiveMarketPriceSampleV1, LiveMarketSideDomainStateV1, LiveRuntimeErrorCode,
};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use sxb_canonical::{
    decode_binary_snapshot, BinarySnapshotKind, BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_corporate::DividendRuntimeOwnerV1;
use sxb_funds::{
    FundCalendarPolicyV1, FundDefinitionV1, FundFeePolicyV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
};
use sxb_market::{
    MarketClockTargetV1, MarketDayOpenFactsV1, MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1,
};
use sxb_orders::{OrderSide, OrderSubmissionCommandV1, OrderType, TimeInForce};
use sxb_risk::{MarginCapacityReserveStatusV1, ReserveRequestV1};
use sxb_types::Price;
use sxb_types::{GenerationId, Money, Quantity};

pub(crate) fn decode_advance_result(
    source: &[u8],
) -> Result<LiveMarketAdvanceResultV1, Box<dyn std::error::Error>> {
    Ok(decode_binary_snapshot(
        BinarySnapshotKind::MarketAdvanceResult,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )?)
}

pub(crate) fn bootstrap(
    ticks_per_day: u32,
) -> Result<crate::HostRuntimeBootstrapResultV1, Box<dyn std::error::Error>> {
    bootstrap_with_account_count(ticks_per_day, 1)
}

fn bootstrap_with_account_count(
    ticks_per_day: u32,
    account_count: usize,
) -> Result<crate::HostRuntimeBootstrapResultV1, Box<dyn std::error::Error>> {
    let accounts = (0..account_count)
        .map(|index| {
            let account_id = if account_count == 1 {
                "acct-alpha".to_owned()
            } else {
                format!("acct-{index:05}")
            };
            json!({
                "accountId": account_id,
                "cashMinorUnits": 20000000,
                "positions": []
            })
        })
        .collect::<Vec<_>>();
    let request = json!({
        "schemaVersion": 1,
        "runtimeId": "runtime-market-cutover-test",
        "generation": "0000000001",
        "dayId": 1,
        "tick": 0,
        "ticksPerDay": ticks_per_day,
        "maxActiveOrders": 16,
        "primaryInstrumentId": "equity:aaa",
        "reservationPolicy": {
            "policyId": "cash-standard",
            "priceBufferBps": 0,
            "impactBufferBps": 0,
            "feeRateBps": 0,
            "minimumFeeMinorUnits": 0
        },
        "impactPolicy": {
            "pressureRetentionPpm": 1000000,
            "pressurePerTurnoverBps": 20,
            "playerPressureCapBps": 100,
            "regimePressureTargetBps": 0,
            "mathAlgorithmVersion": "market-math-liquidity-v2"
        },
        "marketConfiguration": {
            "multiInstrumentEnabled": false,
            "maximumInstrumentCount": 1,
            "synchronizedClockRequired": true,
            "dynamicInstrumentRegistrationEnabled": false
        },
        "markets": [{
            "instrumentId": "equity:aaa",
            "instrumentKind": "STOCK",
            "code": "AAA",
            "lotSizeUnits": 1,
            "tickSizeRaw": 1,
            "marginPolicyId": "margin-default-v1",
            "liquidityPolicyId": "liquidity-default-v1",
            "displayNameKey": "sxb.company.equity.aaa",
            "status": "ACTIVE",
            "terminationPolicyId": null,
            "referencePriceRaw": 100000,
            "volatilityState": "NORMAL",
            "eventTags": [],
            "instrumentAvailability": "TRADABLE",
            "sharesOutstandingUnits": 100000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10000,
                "totalSpreadRatePpm": 20000,
                "maximumDailyVolumeUnits": 1000
            },
            "playerParticipationPpm": 1000000,
            "tickAllocation": {
                "policyVersion": 1,
                "seed": 42,
                "tickShareFactorPpm": 1000000
            }
        }],
        "accounts": accounts
    });
    Ok(decode_host_runtime_bootstrap_json(&request.to_string())?)
}

fn buy_command(
    key: &str,
    quantity: i64,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new(
        "acct-alpha".to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(quantity)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        GenerationId::parse("0000000001")?,
        key.to_owned(),
        0,
        0,
    )?)
}

pub(crate) fn day_facts(
    market: &crate::LiveMarketStateV1,
    day_id: u64,
) -> Result<MarketDayOpenFactsV1, Box<dyn std::error::Error>> {
    let clock = market.clock();
    let mut lanes = BTreeMap::new();
    for (instrument_id, lane) in clock.lanes().markets() {
        let snapshot = lane.snapshot();
        let day_state = lane.day_state();
        let facts = MarketDayOpenLaneFactsV1::new(MarketDayOpenLaneInputV1 {
            instrument_id: instrument_id.clone(),
            reference_price: snapshot.clean_mark(),
            spread_bps: snapshot.spread_bps(),
            effective_spread_bps: snapshot.effective_spread_bps(),
            base_volume_at_open: snapshot.base_volume_at_open(),
            tick_budgets: day_state.tick_budget().to_vec(),
            liquidity_policy_version: snapshot.liquidity_policy_version(),
            liquidity_policy_hash: snapshot.liquidity_policy_hash().to_owned(),
            tick_allocation_policy_version: day_state.tick_allocation_policy_version(),
            tick_allocation_policy_hash: day_state.tick_allocation_policy_hash().to_owned(),
            tick_allocation_curve_hash: day_state.tick_allocation_curve_hash().to_owned(),
            participant_open_input_id: snapshot.participant_open_input_id().to_owned(),
            participant_open_input_hash: snapshot.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: snapshot.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: snapshot
                .participant_liquidity_input_hash()
                .to_owned(),
            market_base_snapshot_hash: snapshot.market_base_snapshot_hash().to_owned(),
            instrument_status: lane.instrument_status(),
            instrument_availability: lane.availability(),
            participant_context: None,
        })?;
        lanes.insert(instrument_id.clone(), facts);
    }
    Ok(MarketDayOpenFactsV1::new(
        day_id,
        clock.generation_id().to_string(),
        clock.ticks_per_day(),
        lanes,
    )?)
}

#[test]
fn execution_snapshot_and_market_codec_round_trip_and_bind_v3_hash(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let market_json = encode_live_market_state(&result.market_state)?;
    let decoded_market = decode_live_market_state(&market_json)?;
    assert_eq!(decoded_market, result.market_state);
    assert_eq!(encode_live_market_state(&decoded_market)?, market_json);

    let execution = result.runtime.capture_snapshot()?;
    let execution_json = encode_live_cash_stock_snapshot(&execution)?;
    let value: Value = serde_json::from_str(&execution_json)?;
    assert!(value.get("quotes").is_none());
    assert!(value.get("day_id").is_none());
    assert!(value.get("tick").is_none());
    let decoded_execution = decode_live_cash_stock_snapshot(&execution_json)?;
    assert_eq!(decoded_execution, execution);
    let restored =
        crate::LiveCashStockRuntimeV1::restore(decoded_execution, decoded_market.view())?;
    assert_eq!(
        restored.capture_snapshot()?.state_hash(),
        execution.state_hash()
    );

    let hash_a = live_committed_state_hash_v3(
        execution.state_hash(),
        result.market_state.state_hash(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
    )?;
    let hash_b = live_committed_state_hash_v3(
        execution.state_hash(),
        "0".repeat(64).as_str(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
    )?;
    assert_ne!(hash_a, hash_b);

    let tampered = market_json.replacen(result.market_state.state_hash(), &"0".repeat(64), 1);
    assert!(decode_live_market_state(&tampered).is_err());
    Ok(())
}

#[test]
fn snapshot_round_trip_preserves_margin_capacity_beyond_1024_accounts(
) -> Result<(), Box<dyn std::error::Error>> {
    const ACCOUNT_COUNT: usize = 1_025;
    let mut result = bootstrap_with_account_count(2, ACCOUNT_COUNT)?;

    // 固定覆盖四位数账户规模，确保每个账户的容量 journal 与状态哈希都完整往返。
    for index in 0..ACCOUNT_COUNT {
        let account_id = format!("acct-{index:05}");
        let request = ReserveRequestV1::new(
            format!("res-{index:05}"),
            format!("order-{index:05}"),
            "equity:aaa".to_owned(),
            Money::from_minor_units(1_000),
            0,
            0,
            format!("reserve-{index:05}"),
        )?;
        let reserved = result.runtime.reserve_margin_capacity(
            &account_id,
            &request,
            result.market_state.view(),
        )?;
        assert_eq!(reserved.status(), MarginCapacityReserveStatusV1::Reserved);
    }
    assert_eq!(
        result.runtime.margin_capacity().journals().len(),
        ACCOUNT_COUNT
    );

    let before = result.runtime.capture_snapshot()?;
    let encoded = encode_live_cash_stock_snapshot(&before)?;
    let decoded = decode_live_cash_stock_snapshot(&encoded)?;
    assert_eq!(decoded, before);

    let restored = crate::LiveCashStockRuntimeV1::restore(decoded, result.market_state.view())?;
    assert_eq!(restored.margin_capacity().journals().len(), ACCOUNT_COUNT);
    for (account_id, journal) in before.margin_capacity().journals() {
        assert_eq!(
            restored
                .margin_capacity()
                .journal(account_id)
                .map(|value| value.state_hash()),
            Some(journal.state_hash())
        );
    }
    let restored_snapshot = restored.capture_snapshot()?;
    assert_eq!(restored_snapshot, before);
    assert_eq!(
        encode_live_cash_stock_snapshot(&restored_snapshot)?,
        encoded
    );
    Ok(())
}

#[test]
fn consumption_projection_fails_closed_for_unknown_instrument(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let market = result.market_state.view();
    assert_eq!(market.tick_consumed("equity:aaa")?, 0);
    assert_eq!(market.day_consumed("equity:aaa")?, 0);

    let tick_error = match market.tick_consumed("equity:missing") {
        Ok(_) => return Err("unknown instrument must not project zero tick consumption".into()),
        Err(error) => error,
    };
    assert_eq!(tick_error.code(), LiveRuntimeErrorCode::UnknownInstrument);
    let day_error = match market.day_consumed("equity:missing") {
        Ok(_) => return Err("unknown instrument must not project zero day consumption".into()),
        Err(error) => error,
    };
    assert_eq!(day_error.code(), LiveRuntimeErrorCode::UnknownInstrument);
    Ok(())
}

#[test]
fn market_codec_preserves_history_longer_than_one_read_page(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let mut history = LiveMarketPriceHistoryV1::empty()?;
    for tick in 0..5_005_u64 {
        let price = Price::from_raw(100_000 + i64::try_from(tick)?)?;
        let sample = LiveMarketPriceSampleV1::new(0, tick, price, tick + 1)?;
        crate::live_market_price_history::append_sample_for_test(
            &mut history,
            "equity:aaa",
            sample,
        )?;
    }
    let view = result.market_state.view();
    let snapshot = view
        .quote("equity:aaa")
        .ok_or("committed quote is missing")?;
    let activity = project_market_activity_tick_units_v1(snapshot, view.ticks_per_day())
        .ok_or("market activity projection failed")?;
    let current = LiveMarketPriceSampleV1::new(
        snapshot.day_id(),
        snapshot.tick(),
        snapshot.clean_mark(),
        activity,
    )?;
    crate::live_market_price_history::append_sample_for_test(&mut history, "equity:aaa", current)?;
    crate::live_market_price_history::refresh_hash_for_test(&mut history)?;

    let base = result.market_state;
    let state = crate::LiveMarketStateV1::new_with_price_history(
        base.clock().clone(),
        base.impact_policy().clone(),
        base.ledger_tick(),
        base.receipts().clone(),
        base.official_close_history().clone(),
        history,
    )?;
    let original_hash = state.state_hash().to_owned();
    let encoded = encode_live_market_state(&state)?;
    let decoded = decode_live_market_state(&encoded)?;
    assert_eq!(decoded.state_hash(), original_hash);
    assert_eq!(decoded.price_history().samples("equity:aaa").len(), 5_006);

    let latest = decoded
        .price_history()
        .read_samples_before("equity:aaa", None, 5_000)?;
    assert_eq!(latest.len(), 5_000);
    assert_eq!(latest[0].tick(), 6);
    let cursor = (latest[0].day_id(), latest[0].tick());
    let older = decoded
        .price_history()
        .read_samples_before("equity:aaa", Some(cursor), 5_000)?;
    assert_eq!(older.len(), 6);
    assert_eq!(older[0].tick(), 0);
    assert_eq!(older[5].tick(), 5);
    assert_eq!(encode_live_market_state(&decoded)?, encoded);
    Ok(())
}

#[test]
fn market_rebuild_preserving_price_history_matches_normal_tick_advance(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let mut advanced = result.market_state.clone();
    advanced.advance_next_tick()?;
    let rebuilt = result.market_state.rebuild_preserving_price_history(
        advanced.clock().clone(),
        advanced.impact_policy().clone(),
        advanced.ledger_tick(),
        advanced.receipts().clone(),
        advanced.official_close_history().clone(),
    )?;
    assert_eq!(rebuilt, advanced);
    assert_eq!(
        rebuilt.price_history().samples("equity:aaa").len(),
        2,
        "clock rebuild must append rather than reset committed price history"
    );
    Ok(())
}

#[test]
fn market_advance_closes_day_after_last_executable_tick_fill(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut result = bootstrap(1)?;
    result.runtime.submit(
        &buy_command("last-tick-fill", 2)?,
        result.market_state.view(),
    )?;
    let plan = LiveMarketAdvancePlanV1 {
        request_id: "app-last-tick-fill".to_owned(),
        request_hash: "c".repeat(64),
        target: MarketClockTargetV1::new(1, 1)?,
        day_open_facts: BTreeMap::new(),
        company_day_observations: Vec::new(),
    };
    let applied = advance_live_market_session(
        result.runtime,
        result.market_state,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan,
    )?;
    assert!(applied.market.clock().is_closed());
    assert_eq!(applied.market.clock().local_tick(), 0);
    let result = decode_advance_result(&applied.result_snapshot)?;
    assert_eq!(result.ticks[0].fill_ids.len(), 1);
    assert_eq!(result.closed_days, vec![1]);
    Ok(())
}

#[test]
fn market_advance_executes_same_tick_fills_once_and_replays_after_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut result = bootstrap(2)?;
    result
        .runtime
        .submit(&buy_command("multi-fill-a", 2)?, result.market_state.view())?;
    result
        .runtime
        .submit(&buy_command("multi-fill-b", 3)?, result.market_state.view())?;
    let before_runtime = result.runtime.clone();
    let before_market = result.market_state.clone();
    let plan = LiveMarketAdvancePlanV1 {
        request_id: "app-multi-fill".to_owned(),
        request_hash: "a".repeat(64),
        target: MarketClockTargetV1::new(1, 1)?,
        day_open_facts: BTreeMap::new(),
        company_day_observations: Vec::new(),
    };
    let applied = advance_live_market_session(
        before_runtime.clone(),
        before_market.clone(),
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan.clone(),
    )?;
    assert!(!applied.replayed);
    assert_eq!(applied.market.receipts().len(), 1);
    assert_eq!(applied.market.ledger_tick(), 1);
    let result = decode_advance_result(&applied.result_snapshot)?;
    assert_eq!(result.ticks[0].fill_ids.len(), 2);
    let receipt = applied
        .market
        .receipt("app-multi-fill")
        .ok_or("receipt missing")?;
    assert_eq!(receipt.result_snapshot(), applied.result_snapshot);

    let replayed = advance_live_market_session(
        applied.runtime.clone(),
        applied.market.clone(),
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan.clone(),
    )?;
    assert!(replayed.replayed);
    assert_eq!(replayed.result_snapshot, applied.result_snapshot);
    assert_eq!(replayed.market.receipts().len(), 1);

    let mut conflicting = plan.clone();
    conflicting.request_hash = "b".repeat(64);
    let error = advance_live_market_session(
        applied.runtime.clone(),
        applied.market.clone(),
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        conflicting,
    )
    .err()
    .ok_or("requestId reuse must conflict")?;
    assert_eq!(error.code(), LiveRuntimeErrorCode::IdempotencyConflict);

    let market_json = encode_live_market_state(&applied.market)?;
    let runtime_snapshot = applied.runtime.capture_snapshot()?;
    let runtime_json = encode_live_cash_stock_snapshot(&runtime_snapshot)?;
    let restored_market = decode_live_market_state(&market_json)?;
    let restored_runtime = crate::LiveCashStockRuntimeV1::restore_canonical_snapshot(
        &runtime_json,
        restored_market.view(),
    )?;
    let restored_replay = advance_live_market_session(
        restored_runtime,
        restored_market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan,
    )?;
    assert!(restored_replay.replayed);
    assert_eq!(restored_replay.result_snapshot, applied.result_snapshot);
    Ok(())
}

#[test]
fn failed_advance_publishes_nothing_and_closed_market_rejects_impact(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let before_runtime = result.runtime.clone();
    let before_market = result.market_state.clone();
    let failed = advance_live_market_session(
        result.runtime.clone(),
        result.market_state.clone(),
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: "missing-day-open".to_owned(),
            request_hash: "c".repeat(64),
            target: MarketClockTargetV1::new(2, 0)?,
            day_open_facts: BTreeMap::new(),
            company_day_observations: Vec::new(),
        },
    );
    assert!(failed.is_err());
    assert_eq!(
        before_runtime.capture_snapshot()?,
        result.runtime.capture_snapshot()?
    );
    assert_eq!(before_market, result.market_state);

    let closed = advance_live_market_session(
        before_runtime,
        before_market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: "close-day".to_owned(),
            request_hash: "d".repeat(64),
            target: MarketClockTargetV1::new(1, 2)?,
            day_open_facts: BTreeMap::new(),
            company_day_observations: Vec::new(),
        },
    )?;
    assert!(closed.market.clock().is_closed());
    let error = closed
        .market
        .project_fill_impact(
            "equity:aaa",
            "acct-alpha",
            "closed-order",
            "closed-fill",
            OrderSide::Buy,
            Quantity::from_units(1)?,
        )
        .err()
        .ok_or("closed market must reject impact")?;
    assert_eq!(error.code(), LiveRuntimeErrorCode::InvalidMarketState);
    Ok(())
}

#[test]
fn multi_day_advance_uses_ordered_open_facts_and_certifies_each_close(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(1)?;
    let mut facts = BTreeMap::new();
    facts.insert(2, day_facts(&result.market_state, 2)?);
    facts.insert(3, day_facts(&result.market_state, 3)?);
    let outcome = advance_live_market_session(
        result.runtime,
        result.market_state,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: "multi-day-catch-up".to_owned(),
            request_hash: "e".repeat(64),
            target: MarketClockTargetV1::new(3, 0)?,
            day_open_facts: facts,
            company_day_observations: Vec::new(),
        },
    )?;
    assert_eq!(outcome.market.clock().day_id(), 3);
    assert_eq!(outcome.market.clock().local_tick(), 0);
    assert_eq!(outcome.market.ledger_tick(), 2);
    let payload = decode_advance_result(&outcome.result_snapshot)?;
    assert_eq!(payload.closed_days, vec![1, 2]);
    assert_eq!(payload.opened_days.len(), 2);
    assert_eq!(payload.fund_service.after_tick, Some(6));
    assert_eq!(payload.fund_service.after_day, Some(3));
    assert_eq!(
        outcome
            .market
            .official_close_history()
            .history("equity:aaa", 2, 8)?
            .len(),
        2
    );
    Ok(())
}

#[test]
fn multi_day_advance_closes_real_fund_and_dividend_service_clocks(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(1)?;
    let quota = FundQuotaPolicyV1::new(Money::from_minor_units(1_000_000), 1_000_000)?;
    let calendar = FundCalendarPolicyV1::stage5_default()?;
    let fees = FundFeePolicyV1::new(0, 0, 0)?;
    let mut fund = FundRuntimeOwnerV1::new(
        "market-cutover-fund".to_owned(),
        FundDefinitionV1::stage5_composite_index(
            "market-cutover-index".to_owned(),
            fees,
            calendar,
            quota,
        )?,
        FundDefinitionV1::stage5_money_market(
            "market-cutover-money".to_owned(),
            fees,
            calendar,
            quota,
        )?,
    )?;
    fund.advance_to(2, 1)?;
    let mut dividend = DividendRuntimeOwnerV1::new("market-cutover-dividend".to_owned())?;
    dividend.advance_to(1)?;

    let mut facts = BTreeMap::new();
    facts.insert(2, day_facts(&result.market_state, 2)?);
    facts.insert(3, day_facts(&result.market_state, 3)?);
    let outcome = advance_live_market_session(
        result.runtime,
        result.market_state,
        LiveMarketSideDomainStateV1 {
            fund_runtime: Some(fund),
            dividend_runtime: Some(dividend),
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: "real-service-clock-catch-up".to_owned(),
            request_hash: "f".repeat(64),
            target: MarketClockTargetV1::new(3, 0)?,
            day_open_facts: facts,
            company_day_observations: Vec::new(),
        },
    )?;
    let payload = decode_advance_result(&outcome.result_snapshot)?;
    assert_eq!(payload.fund_service.before_tick, Some(2));
    assert_eq!(payload.fund_service.before_day, Some(1));
    assert_eq!(payload.fund_service.after_tick, Some(6));
    assert_eq!(payload.fund_service.after_day, Some(3));
    assert_eq!(payload.dividend_service.before_day, Some(1));
    assert_eq!(payload.dividend_service.after_day, Some(3));
    let fund_after = outcome
        .side_domains
        .fund_runtime
        .as_ref()
        .ok_or("fund runtime is missing")?;
    let dividend_after = outcome
        .side_domains
        .dividend_runtime
        .as_ref()
        .ok_or("dividend runtime is missing")?;
    assert_eq!(
        (fund_after.service_tick(), fund_after.service_day()),
        (Some(6), Some(3))
    );
    assert_eq!(dividend_after.service_day(), Some(3));
    Ok(())
}
