//! 单一市场 owner 与执行 runtime 拆离后的定向应用测试，覆盖大账户集合的保证金容量快照往返。

use crate::{
    advance_live_market_session, decode_host_runtime_bootstrap_json,
    decode_live_cash_stock_snapshot, decode_live_market_state, decode_live_market_state_binary,
    encode_live_cash_stock_snapshot, encode_live_market_state, encode_live_market_state_binary,
    live_committed_state_hash_v3, project_market_activity_tick_units_v1, LiveCashStockRuntimeV1,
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
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::{
    MarketClockTargetV1, MarketDayOpenFactsV1, MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1,
};
use sxb_orders::{
    OrderCancelCommandV1, OrderCommandStatus, OrderFillPolicy, OrderReasonCode, OrderSide,
    OrderStatus, OrderSubmissionCommandV1, OrderType, ReservationState, TimeInForce,
};
use sxb_risk::{MarginCapacityReserveStatusV1, ReserveRequestV1, StockRiskResultV1};
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps};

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

pub(crate) fn bootstrap_with_cash(
    ticks_per_day: u32,
    cash_minor_units: i64,
) -> Result<crate::HostRuntimeBootstrapResultV1, Box<dyn std::error::Error>> {
    bootstrap_with_cash_and_account_count(ticks_per_day, 1, cash_minor_units)
}

fn bootstrap_with_account_count(
    ticks_per_day: u32,
    account_count: usize,
) -> Result<crate::HostRuntimeBootstrapResultV1, Box<dyn std::error::Error>> {
    bootstrap_with_cash_and_account_count(ticks_per_day, account_count, 20_000_000)
}

fn bootstrap_with_cash_and_account_count(
    ticks_per_day: u32,
    account_count: usize,
    cash_minor_units: i64,
) -> Result<crate::HostRuntimeBootstrapResultV1, Box<dyn std::error::Error>> {
    bootstrap_with_cash_account_count_and_fee(ticks_per_day, account_count, cash_minor_units, 0, 0)
}

fn bootstrap_with_cash_and_fee(
    ticks_per_day: u32,
    cash_minor_units: i64,
    fee_rate_bps_minor_units: i64,
    minimum_fee_minor_units: i64,
) -> Result<crate::HostRuntimeBootstrapResultV1, Box<dyn std::error::Error>> {
    bootstrap_with_cash_account_count_and_fee(
        ticks_per_day,
        1,
        cash_minor_units,
        fee_rate_bps_minor_units,
        minimum_fee_minor_units,
    )
}

fn bootstrap_with_cash_account_count_and_fee(
    ticks_per_day: u32,
    account_count: usize,
    cash_minor_units: i64,
    fee_rate_bps_minor_units: i64,
    minimum_fee_minor_units: i64,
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
                "cashMinorUnits": cash_minor_units,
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
            "feeRateBps": fee_rate_bps_minor_units,
            "minimumFeeMinorUnits": minimum_fee_minor_units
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

fn withdraw_free_cash_to(
    runtime: &mut LiveCashStockRuntimeV1,
    market: &crate::LiveMarketStateV1,
    account_id: &str,
    target_minor_units: i64,
    key: &str,
) -> Result<(), Box<dyn std::error::Error>> {
    let free = runtime.cash_balance(account_id)?.minor_units();
    let amount = free
        .checked_sub(target_minor_units)
        .ok_or("withdraw target exceeds free cash")?;
    if amount <= 0 {
        return Ok(());
    }
    let amount = Money::from_minor_units(amount);
    let transaction = LedgerTransaction::new(
        format!("withdraw-{key}"),
        account_id.to_owned(),
        format!("withdraw-key-{key}"),
        market.ledger_tick(),
        LedgerTransactionKind::Withdrawal,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::ExternalFleet, amount)?,
            LedgerPosting::credit_posting(AccountCode::CashFree, amount)?,
        ],
    )?;
    runtime.commit_ledger_transaction(transaction, market.view())?;
    Ok(())
}

pub(crate) fn day_facts(
    market: &crate::LiveMarketStateV1,
    day_id: u64,
) -> Result<MarketDayOpenFactsV1, Box<dyn std::error::Error>> {
    day_facts_with_reference_price(market, day_id, None)
}

/// 构造指定开日基准价的市场日开事实；回归测试用它模拟连续上涨的行情。
fn day_facts_with_reference_price(
    market: &crate::LiveMarketStateV1,
    day_id: u64,
    reference_price_override: Option<Price>,
) -> Result<MarketDayOpenFactsV1, Box<dyn std::error::Error>> {
    let clock = market.clock();
    let mut lanes = BTreeMap::new();
    for (instrument_id, lane) in clock.lanes().markets() {
        let snapshot = lane.snapshot();
        let day_state = lane.day_state();
        let facts = MarketDayOpenLaneFactsV1::new(MarketDayOpenLaneInputV1 {
            instrument_id: instrument_id.clone(),
            reference_price: reference_price_override.unwrap_or_else(|| snapshot.clean_mark()),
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
    assert_eq!(result.runtime.state_hash()?, execution.state_hash());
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
        base.receipts()
            .values()
            .cloned()
            .map(|receipt| (receipt.request_id().to_owned(), receipt))
            .collect(),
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
        advanced
            .receipts()
            .values()
            .cloned()
            .map(|receipt| (receipt.request_id().to_owned(), receipt))
            .collect(),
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
fn market_rebuild_preserving_price_history_matches_normal_close(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let mut closed = result.market_state.clone();
    closed.close_day()?;
    let rebuilt_closed = result.market_state.rebuild_preserving_price_history(
        closed.clock().clone(),
        closed.impact_policy().clone(),
        closed.ledger_tick(),
        closed
            .receipts()
            .values()
            .cloned()
            .map(|receipt| (receipt.request_id().to_owned(), receipt))
            .collect(),
        closed.official_close_history().clone(),
    )?;
    assert_eq!(rebuilt_closed, closed);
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
        .project_fill_impact("equity:aaa", OrderSide::Buy, Quantity::from_units(1)?)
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

#[test]
fn price_path_drives_quotes_history_close_and_restore() -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(2)?;
    let initial_path = result
        .market_state
        .price_path()
        .ok_or("bootstrap price path is missing")?;
    let initial = initial_path
        .instrument("equity:aaa")
        .ok_or("bootstrap path instrument is missing")?;
    assert_eq!(initial.plan().parameters().price_steps_per_day(), 12);
    assert_eq!(initial.state().step_index(), 0);
    let initial_sample = *result
        .market_state
        .price_history()
        .samples("equity:aaa")
        .last()
        .ok_or("initial price sample is missing")?;
    assert_eq!(
        initial_sample.session_open_raw(),
        Some(initial.state().open().raw())
    );

    let mut advanced = result.market_state.clone();
    advanced.advance_next_tick()?;
    let advanced_path = advanced
        .price_path()
        .and_then(|path| path.instrument("equity:aaa"))
        .ok_or("advanced path is missing")?;
    assert_eq!(advanced_path.state().step_index(), 6);
    let advanced_quote = advanced
        .view()
        .quote("equity:aaa")
        .ok_or("advanced quote is missing")?;
    assert_eq!(advanced_quote.clean_mark(), advanced_path.state().last());
    assert_eq!(advanced_quote.bid(), advanced_path.state().bid());
    assert_eq!(advanced_quote.ask(), advanced_path.state().ask());
    let advanced_sample = *advanced
        .price_history()
        .samples("equity:aaa")
        .last()
        .ok_or("advanced price sample is missing")?;
    assert_eq!(
        advanced_sample.session_high_raw(),
        Some(advanced_path.state().high().raw())
    );
    assert_eq!(
        advanced_sample.session_low_raw(),
        Some(advanced_path.state().low().raw())
    );

    let json = encode_live_market_state(&advanced)?;
    let decoded_json = decode_live_market_state(&json)?;
    assert_eq!(decoded_json, advanced);
    let binary = encode_live_market_state_binary(&advanced)?;
    let decoded_binary = decode_live_market_state_binary(&binary)?;
    assert_eq!(decoded_binary, advanced);

    let mut tampered: Value = serde_json::from_str(&json)?;
    let path_source = tampered["pricePathJson"]
        .as_str()
        .ok_or("pricePathJson is missing")?;
    let mut path_value: Value = serde_json::from_str(path_source)?;
    path_value["instruments"][0]["state"]["stepIndex"] = json!(1);
    tampered["pricePathJson"] = json!(serde_json::to_string(&path_value)?);
    assert!(decode_live_market_state(&serde_json::to_string(&tampered)?).is_err());

    let mut closed = advanced.clone();
    closed.close_day()?;
    let closed_path = closed
        .price_path()
        .and_then(|path| path.instrument("equity:aaa"))
        .ok_or("closed path is missing")?;
    assert_eq!(closed_path.state().step_index(), 12);
    let final_sample = *closed
        .price_history()
        .samples("equity:aaa")
        .last()
        .ok_or("closed price sample is missing")?;
    assert_eq!(
        final_sample.session_open_raw(),
        Some(closed_path.state().open().raw())
    );
    assert_eq!(
        final_sample.session_high_raw(),
        Some(closed_path.state().high().raw())
    );
    assert_eq!(
        final_sample.session_low_raw(),
        Some(closed_path.state().low().raw())
    );

    let history_before_next_day = closed.price_history().samples("equity:aaa").to_vec();
    let facts = day_facts(&closed, 2)?;
    closed.open_next_day(facts)?;
    let next_day_path = closed
        .price_path()
        .and_then(|path| path.instrument("equity:aaa"))
        .ok_or("next-day path is missing")?;
    assert_eq!(next_day_path.plan().day_id(), 2);
    assert_eq!(next_day_path.state().step_index(), 0);
    let history = closed.price_history().samples("equity:aaa");
    assert_eq!(
        &history[..history_before_next_day.len()],
        history_before_next_day.as_slice()
    );
    let next_day_sample = *history.last().ok_or("next-day sample is missing")?;
    assert_eq!(next_day_sample.day_id(), 2);
    assert_eq!(
        next_day_sample.session_open_raw(),
        Some(next_day_path.state().open().raw())
    );
    Ok(())
}

#[test]
fn remaining_active_auto_batch_spans_days_and_survives_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap_with_cash(2, 100_000_000)?;
    let account_id = "acct-alpha";
    let (mut runtime, market) = advance_to_local_tick(
        result.runtime,
        result.market_state,
        1,
        "path-auto-batch-late-submit",
    )?;
    let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        account_id.to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(600)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        GenerationId::parse("0000000001")?,
        "path-auto-batch-cross-day".to_owned(),
        market.ledger_tick(),
        0,
        None,
        MarginLeverageV1::defaults(),
        OrderFillPolicy::RemainingActive,
    )?;
    let _ = runtime.submit(&command, market.view())?;
    let order_id = runtime
        .orders()
        .snapshot()
        .orders()
        .iter()
        .find(|order| {
            order.instrument_id() == "equity:aaa"
                && order.idempotency_key() == "path-auto-batch-cross-day"
        })
        .ok_or("submitted order is missing")?
        .order_id()
        .to_owned();

    let mut facts = BTreeMap::new();
    facts.insert(2, day_facts(&market, 2)?);
    let first = advance_live_market_session(
        runtime,
        market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: "path-auto-batch-day-one".to_owned(),
            request_hash: "1".repeat(64),
            target: MarketClockTargetV1::new(2, 0)?,
            day_open_facts: facts,
            company_day_observations: Vec::new(),
        },
    )?;
    let first_payload = decode_advance_result(&first.result_snapshot)?;
    let first_day_fills: usize = first_payload
        .ticks
        .iter()
        .map(|tick| tick.fill_ids.len())
        .sum();
    assert_eq!(first_day_fills, 0);
    let first_day_filled_units: i64 = first
        .runtime
        .orders()
        .snapshot()
        .fills()
        .iter()
        .filter(|fill| fill.command().order_id() == order_id)
        .map(|fill| fill.command().proposal().executable_quantity().units())
        .sum();
    assert_eq!(first_day_filled_units, 0);
    let partial = first
        .runtime
        .orders()
        .order(account_id, &order_id)
        .ok_or("partial auto-batch order is missing")?
        .clone();
    assert_ne!(partial.status(), OrderStatus::Completed);
    assert_eq!(partial.remaining_quantity().units(), 600);

    let market_json = encode_live_market_state(&first.market)?;
    let restored_market = decode_live_market_state(&market_json)?;
    let runtime_json = encode_live_cash_stock_snapshot(&first.runtime.capture_snapshot()?)?;
    let restored_runtime = LiveCashStockRuntimeV1::restore(
        decode_live_cash_stock_snapshot(&runtime_json)?,
        restored_market.view(),
    )?;
    let mut continued_runtime = restored_runtime;
    let mut continued_market = restored_market;
    let mut previous_fill_count = continued_runtime.orders().snapshot().fills().len();
    for day in 3..=20_u64 {
        let mut next_facts = BTreeMap::new();
        next_facts.insert(day, day_facts(&continued_market, day)?);
        let next = advance_live_market_session(
            continued_runtime,
            continued_market,
            LiveMarketSideDomainStateV1 {
                fund_runtime: None,
                dividend_runtime: None,
                company_day: None,
            },
            LiveMarketAdvancePlanV1 {
                request_id: format!("path-auto-batch-day-{day}"),
                request_hash: format!("{day:064x}"),
                target: MarketClockTargetV1::new(day, 0)?,
                day_open_facts: next_facts,
                company_day_observations: Vec::new(),
            },
        )?;
        let fill_count = next.runtime.orders().snapshot().fills().len();
        assert!(
            fill_count - previous_fill_count <= 1,
            "auto-batch may execute at most one slice per market day"
        );
        previous_fill_count = fill_count;
        continued_runtime = next.runtime;
        continued_market = next.market;
        if continued_runtime
            .orders()
            .order(account_id, &order_id)
            .is_some_and(|order| order.status() == OrderStatus::Completed)
        {
            break;
        }
    }
    let completed = continued_runtime
        .orders()
        .order(account_id, &order_id)
        .ok_or("completed auto-batch order is missing")?;
    assert_eq!(completed.status(), OrderStatus::Completed);
    assert_eq!(completed.remaining_quantity().units(), 0);
    let filled_units: i64 = continued_runtime
        .orders()
        .snapshot()
        .fills()
        .iter()
        .filter(|fill| fill.command().order_id() == order_id)
        .map(|fill| fill.command().proposal().executable_quantity().units())
        .sum();
    assert_eq!(filled_units, 600);
    let held_units: i128 = continued_runtime
        .positions()
        .lots(account_id)
        .iter()
        .filter(|lot| lot.instrument_id() == "equity:aaa")
        .map(|lot| i128::from(lot.signed_quantity()))
        .sum();
    assert_eq!(held_units, 600);
    Ok(())
}

/// 每次抬高 5% 的测试行情，涨幅低于熔断阈值，确保订单仍能进入成交执行器。
fn raised_reference_price(price: Price) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = i128::from(price.raw())
        .checked_mul(105)
        .ok_or("reference price overflow")?
        / 100;
    Ok(Price::from_raw(i64::try_from(raw)?)?)
}

#[test]
fn remaining_active_cash_buy_never_overdraws_cash_when_price_rises(
) -> Result<(), Box<dyn std::error::Error>> {
    // 复现实机故障链：全额现金预占的自动买单首笔成交后，价格逐日上涨，
    // 旧实现仍按原始预占总额计算每个切片，最终把 CashFree 扣成负数并使市场时钟失败。
    // 修复后必须满足：每个切片不超当前可动用现金、现金桶不允许为负、余单在资金耗尽时取消，
    // 中途保存恢复后仍保持同一约束。
    let account_id = "acct-alpha";
    let probe = bootstrap_with_cash(2, 1_000_000_000)?;
    let (probe_runtime, probe_market) = advance_to_local_tick(
        probe.runtime,
        probe.market_state,
        1,
        "cash-budget-overdraw-probe",
    )?;
    let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        account_id.to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(600)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        GenerationId::parse("0000000001")?,
        "cash-budget-overdraw".to_owned(),
        probe_market.ledger_tick(),
        0,
        None,
        MarginLeverageV1::defaults(),
        OrderFillPolicy::RemainingActive,
    )?;
    let (_, reservation) = probe_runtime.preview_with_reservation(&command, probe_market.view())?;
    let reserved_cash = reservation.total_cash_reservation()?;
    assert!(reserved_cash.minor_units() > 0);

    let exact = bootstrap_with_cash(2, reserved_cash.minor_units())?;
    let (mut runtime, mut market) = advance_to_local_tick(
        exact.runtime,
        exact.market_state,
        1,
        "cash-budget-overdraw-exact",
    )?;
    let accepted = runtime.submit(&command, market.view())?;
    assert_eq!(accepted.status(), OrderCommandStatus::Accepted);
    let order_id = runtime
        .orders()
        .snapshot()
        .orders()
        .iter()
        .find(|order| order.idempotency_key() == "cash-budget-overdraw")
        .ok_or("submitted cash auto-batch order is missing")?
        .order_id()
        .to_owned();
    assert_eq!(
        runtime.cash_balance(account_id)?,
        Money::zero(),
        "the test must start with the entire reservation locked"
    );

    let initial_reference = market
        .view()
        .quote("equity:aaa")
        .ok_or("initial quote is missing")?
        .clean_mark();
    let mut next_reference = raised_reference_price(initial_reference)?;
    let day_two = 2_u64;
    let mut day_two_facts = BTreeMap::new();
    day_two_facts.insert(
        day_two,
        day_facts_with_reference_price(&market, day_two, Some(next_reference))?,
    );
    let day_two_outcome = advance_live_market_session(
        runtime,
        market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: "cash-budget-overdraw-open-day-two".to_owned(),
            request_hash: format!("{:064x}", 0x3000_u64 + day_two),
            target: MarketClockTargetV1::new(day_two, 0)?,
            day_open_facts: day_two_facts,
            company_day_observations: Vec::new(),
        },
    )?;
    runtime = day_two_outcome.runtime;
    market = day_two_outcome.market;
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("cash auto-batch order disappeared at day two open")?
            .remaining_quantity()
            .units(),
        600
    );

    let mut final_status = OrderStatus::Active;
    let mut restored_after_partial = false;
    for day in 3_u64..=24 {
        next_reference = raised_reference_price(next_reference)?;
        let mut facts = BTreeMap::new();
        facts.insert(
            day,
            day_facts_with_reference_price(&market, day, Some(next_reference))?,
        );
        let outcome = advance_live_market_session(
            runtime,
            market,
            LiveMarketSideDomainStateV1 {
                fund_runtime: None,
                dividend_runtime: None,
                company_day: None,
            },
            LiveMarketAdvancePlanV1 {
                request_id: format!("cash-budget-overdraw-day-{day}"),
                request_hash: format!("{:064x}", 0x3000_u64 + day),
                target: MarketClockTargetV1::new(day, 0)?,
                day_open_facts: facts,
                company_day_observations: Vec::new(),
            },
        )?;
        runtime = outcome.runtime;
        market = outcome.market;
        final_status = runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("cash auto-batch order disappeared")?
            .status();
        let buckets = runtime.cash_buckets(account_id)?;
        assert!(
            buckets.iter().all(|bucket| bucket.minor_units() >= 0),
            "cash bucket became negative on day {day}: {buckets:?}"
        );
        if !restored_after_partial && final_status == OrderStatus::PartiallyFilled {
            let (restored_runtime, restored_market) =
                restore_runtime_and_market(&runtime, &market)?;
            runtime = restored_runtime;
            market = restored_market;
            restored_after_partial = true;
        }
        if final_status.is_terminal() {
            break;
        }
    }
    assert!(
        restored_after_partial,
        "the test must cover restore after a partial cash-buy fill"
    );
    assert!(
        final_status.is_terminal(),
        "rising prices must consume at most the reserved budget and terminate the remainder"
    );
    assert_eq!(final_status, OrderStatus::Cancelled);
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("terminal cash auto-batch order is missing")?
            .reason_code(),
        Some(OrderReasonCode::InsufficientCash)
    );
    let buckets = runtime.cash_buckets(account_id)?;
    assert_eq!(
        buckets[1],
        Money::zero(),
        "terminal order must not leave stale cash reserved"
    );
    let spent_minor_units = reserved_cash
        .minor_units()
        .checked_sub(buckets[0].minor_units())
        .ok_or("cash spend underflow")?;
    assert!(spent_minor_units >= 0);
    assert!(
        spent_minor_units <= reserved_cash.minor_units(),
        "auto-batch spent {spent_minor_units} above reserved {}",
        reserved_cash.minor_units()
    );
    let _ = restore_runtime_and_market(&runtime, &market)?;
    Ok(())
}

#[test]
fn remaining_active_margin_long_cancels_when_cash_fee_is_exhausted(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-alpha";
    let minimum_fee = Money::from_whole_credits(2_000)?;
    let result = bootstrap_with_cash_and_fee(2, 100_000_000, 0, minimum_fee.minor_units())?;
    let (mut runtime, mut market) = advance_to_local_tick(
        result.runtime,
        result.market_state,
        1,
        "margin-fee-budget-prep",
    )?;
    let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        account_id.to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(600)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        GenerationId::parse("0000000001")?,
        "margin-fee-budget".to_owned(),
        market.ledger_tick(),
        0,
        None,
        MarginLeverageV1::from_half_units(10)?,
        OrderFillPolicy::RemainingActive,
    )?;
    assert_eq!(
        runtime
            .submit_margin_long(&command, market.view())?
            .status(),
        OrderCommandStatus::Accepted
    );
    let order_id = find_order_id_by_key(&runtime, account_id, "margin-fee-budget")?;

    let mut partial_seen = false;
    for attempt in 0..4_u64 {
        let (next_runtime, next_market) =
            advance_one_open_day(runtime, market, &format!("margin-fee-budget-day-{attempt}"))?;
        runtime = next_runtime;
        market = next_market;
        if runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("margin fee order disappeared")?
            .status()
            == OrderStatus::PartiallyFilled
        {
            partial_seen = true;
            break;
        }
    }
    assert!(
        partial_seen,
        "margin order must partially fill before fee test"
    );

    let current_cash = runtime.cash_balance(account_id)?;
    let StockRiskResultV1::Available(risk_before) =
        runtime.stock_risk_result(account_id, market.view())?
    else {
        return Err("margin risk snapshot is unavailable before withdrawal".into());
    };
    let required = current_cash
        .minor_units()
        .checked_sub(risk_before.available_margin().minor_units())
        .ok_or("margin required amount overflow")?
        .max(0);
    let target_minor = required
        .checked_add(Money::from_whole_credits(500)?.minor_units())
        .ok_or("margin target overflow")?;
    assert!(
        target_minor < minimum_fee.minor_units(),
        "test setup needs free cash below the next minimum fee"
    );
    withdraw_free_cash_to(
        &mut runtime,
        &market,
        account_id,
        target_minor,
        "margin-fee-budget",
    )?;
    let StockRiskResultV1::Available(risk_after) =
        runtime.stock_risk_result(account_id, market.view())?
    else {
        return Err("margin risk snapshot is unavailable after withdrawal".into());
    };
    assert!(risk_after.can_open_risk());

    let mut final_status = OrderStatus::PartiallyFilled;
    for attempt in 0..3_u64 {
        if final_status.is_terminal() {
            break;
        }
        let (next_runtime, next_market) = advance_one_open_day(
            runtime,
            market,
            &format!("margin-fee-budget-trigger-{attempt}"),
        )?;
        runtime = next_runtime;
        market = next_market;
        final_status = runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("margin fee order disappeared after trigger")?
            .status();
    }
    assert_eq!(final_status, OrderStatus::Cancelled);
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("cancelled margin fee order disappeared")?
            .reason_code(),
        Some(OrderReasonCode::InsufficientCash)
    );
    assert_eq!(
        runtime.margin_capacity().total_held(account_id),
        Money::zero()
    );
    let buckets = runtime.cash_buckets(account_id)?;
    assert!(buckets.iter().all(|bucket| bucket.minor_units() >= 0));
    let _ = restore_runtime_and_market(&runtime, &market)?;
    Ok(())
}

#[test]
fn remaining_active_short_open_cancels_when_cash_fee_is_exhausted(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-alpha";
    let minimum_fee = Money::from_whole_credits(2_000)?;
    let result = bootstrap_with_cash_and_fee(12, 100_000_000, 0, minimum_fee.minor_units())?;
    let (mut runtime, mut market) = advance_to_local_tick(
        result.runtime,
        result.market_state,
        11,
        "short-fee-budget-prep",
    )?;
    let order_id = remaining_active_short_order(
        &mut runtime,
        &market,
        OrderSide::Sell,
        100,
        "short-fee-budget",
    )?;
    let (next_runtime, next_market) =
        advance_one_open_day(runtime, market, "short-fee-budget-day-open")?;
    runtime = next_runtime;
    market = next_market;
    let (next_runtime, next_market) =
        advance_to_local_tick(runtime, market, 1, "short-fee-budget-first-slice")?;
    runtime = next_runtime;
    market = next_market;
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("short fee order disappeared")?
            .status(),
        OrderStatus::PartiallyFilled
    );

    let current_cash = runtime.cash_balance(account_id)?;
    let StockRiskResultV1::Available(risk_before) =
        runtime.stock_risk_result(account_id, market.view())?
    else {
        return Err("short risk snapshot is unavailable before withdrawal".into());
    };
    let required = current_cash
        .minor_units()
        .checked_sub(risk_before.available_margin().minor_units())
        .ok_or("short required amount overflow")?
        .max(0);
    let target_minor = required
        .checked_add(Money::from_whole_credits(500)?.minor_units())
        .ok_or("short target overflow")?;
    assert!(
        target_minor < minimum_fee.minor_units(),
        "test setup needs free cash below the next minimum fee"
    );
    withdraw_free_cash_to(
        &mut runtime,
        &market,
        account_id,
        target_minor,
        "short-fee-budget",
    )?;
    let StockRiskResultV1::Available(risk_after) =
        runtime.stock_risk_result(account_id, market.view())?
    else {
        return Err("short risk snapshot is unavailable after withdrawal".into());
    };
    assert!(risk_after.can_open_risk());

    let (next_runtime, next_market) =
        advance_one_open_day(runtime, market, "short-fee-budget-trigger-open")?;
    runtime = next_runtime;
    market = next_market;
    let (next_runtime, next_market) =
        advance_to_local_tick(runtime, market, 1, "short-fee-budget-trigger-fill")?;
    runtime = next_runtime;
    market = next_market;
    let order = runtime
        .orders()
        .order(account_id, &order_id)
        .ok_or("short fee order disappeared after trigger")?;
    assert_eq!(order.status(), OrderStatus::Cancelled);
    assert_eq!(order.reason_code(), Some(OrderReasonCode::InsufficientCash));
    let reservation_id = order
        .reservation_id()
        .ok_or("cancelled short order has no reservation id")?
        .to_owned();
    let pool = runtime
        .stock_borrow_pools()
        .values()
        .next()
        .ok_or("short borrow pool is missing")?;
    assert_eq!(pool.active_reservation_quantity(&reservation_id), None);
    assert!(pool.has_released_request(&reservation_id));
    assert_eq!(
        runtime.margin_capacity().total_held(account_id),
        Money::zero()
    );
    let buckets = runtime.cash_buckets(account_id)?;
    assert!(buckets.iter().all(|bucket| bucket.minor_units() >= 0));
    let _ = restore_runtime_and_market(&runtime, &market)?;
    Ok(())
}

fn advance_one_open_day(
    runtime: LiveCashStockRuntimeV1,
    market: crate::LiveMarketStateV1,
    request_id: &str,
) -> Result<(LiveCashStockRuntimeV1, crate::LiveMarketStateV1), Box<dyn std::error::Error>> {
    let next_day = market
        .clock()
        .day_id()
        .checked_add(1)
        .ok_or("market day overflow")?;
    let mut facts = BTreeMap::new();
    facts.insert(next_day, day_facts(&market, next_day)?);
    let outcome = advance_live_market_session(
        runtime,
        market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: request_id.to_owned(),
            request_hash: format!("{:064x}", next_day),
            target: MarketClockTargetV1::new(next_day, 0)?,
            day_open_facts: facts,
            company_day_observations: Vec::new(),
        },
    )?;
    Ok((outcome.runtime, outcome.market))
}

fn advance_to_local_tick(
    runtime: LiveCashStockRuntimeV1,
    market: crate::LiveMarketStateV1,
    local_tick: u32,
    request_id: &str,
) -> Result<(LiveCashStockRuntimeV1, crate::LiveMarketStateV1), Box<dyn std::error::Error>> {
    let day_id = market.clock().day_id();
    let outcome = advance_live_market_session(
        runtime,
        market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        LiveMarketAdvancePlanV1 {
            request_id: request_id.to_owned(),
            request_hash: format!("{:064x}", 0x1000_u64 + u64::from(local_tick)),
            target: MarketClockTargetV1::new(day_id, local_tick)?,
            day_open_facts: BTreeMap::new(),
            company_day_observations: Vec::new(),
        },
    )?;
    Ok((outcome.runtime, outcome.market))
}

fn restore_runtime_and_market(
    runtime: &LiveCashStockRuntimeV1,
    market: &crate::LiveMarketStateV1,
) -> Result<(LiveCashStockRuntimeV1, crate::LiveMarketStateV1), Box<dyn std::error::Error>> {
    let market_source = encode_live_market_state(market)?;
    let restored_market = decode_live_market_state(&market_source)?;
    let runtime_source = encode_live_cash_stock_snapshot(&runtime.capture_snapshot()?)?;
    let runtime_snapshot = decode_live_cash_stock_snapshot(&runtime_source)?;
    let restored_runtime =
        LiveCashStockRuntimeV1::restore(runtime_snapshot, restored_market.view())?;
    Ok((restored_runtime, restored_market))
}

#[test]
fn intraday_history_records_every_path_step_and_persists_across_days(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(1)?;
    let day = result.market_state.clock().day_id();
    let (_, advanced) = advance_one_open_day(
        result.runtime,
        result.market_state,
        "intraday-history-next-day",
    )?;
    let samples = advanced
        .intraday_history()
        .read_samples_before("equity:aaa", None, 100)?;
    let closed_day = samples
        .iter()
        .copied()
        .filter(|sample| sample.day_id() == day)
        .collect::<Vec<_>>();
    assert_eq!(closed_day.len(), 13);
    assert_eq!(
        closed_day
            .iter()
            .map(|sample| sample.tick())
            .collect::<Vec<_>>(),
        (0..=12).collect::<Vec<_>>()
    );
    let close = advanced
        .price_history()
        .samples("equity:aaa")
        .into_iter()
        .find(|sample| sample.day_id() == day)
        .ok_or("closed day price sample is missing")?;
    assert_eq!(closed_day[12].price_raw(), close.price_raw());
    let next_day = samples
        .iter()
        .copied()
        .filter(|sample| sample.day_id() == day + 1)
        .collect::<Vec<_>>();
    assert_eq!(next_day.len(), 1);
    assert_eq!(next_day[0].tick(), 0);

    let encoded = encode_live_market_state_binary(&advanced)?;
    let decoded = decode_live_market_state_binary(&encoded)?;
    assert_eq!(decoded, advanced);
    let restored = decode_live_market_state(&encode_live_market_state(&advanced)?)?;
    assert_eq!(
        restored
            .intraday_history()
            .read_samples_before("equity:aaa", Some((day + 1, 0)), 100)?,
        closed_day
    );
    Ok(())
}

fn find_order_id_by_key(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    idempotency_key: &str,
) -> Result<String, Box<dyn std::error::Error>> {
    runtime
        .orders()
        .snapshot()
        .orders()
        .iter()
        .find(|order| {
            order.account_id() == account_id && order.idempotency_key() == idempotency_key
        })
        .map(|order| order.order_id().to_owned())
        .ok_or_else(|| format!("order {idempotency_key} is missing").into())
}

#[test]
fn sub_tick_scheduler_drives_plain_basic_stop_without_oco_terms(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap(1)?;
    let account_id = "acct-alpha";
    let instrument_id = "equity:aaa";
    let initial_ask = result
        .market_state
        .view()
        .quote(instrument_id)
        .ok_or("initial quote is missing")?
        .ask();
    let mut probe = result.market_state.clone();
    let mut maximum_ask = initial_ask;
    for _ in 0..12 {
        if !probe.advance_price_path_execution_step()? {
            break;
        }
        maximum_ask = maximum_ask.max(
            probe
                .view()
                .quote(instrument_id)
                .ok_or("probe quote is missing")?
                .ask(),
        );
    }
    assert!(
        maximum_ask > initial_ask,
        "path must move enough to exercise an intraday stop"
    );
    let far_trigger = Price::from_raw(maximum_ask.raw().checked_add(100_000).ok_or("overflow")?)?;
    let generation = GenerationId::parse("0000000001")?;
    let crossing_command = OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::BasicStop,
        OrderSide::Buy,
        Quantity::from_units(1)?,
        None,
        Some(maximum_ask),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation,
        "sub-tick-basic-stop-cross".to_owned(),
        result.market_state.ledger_tick(),
        0,
    )?;
    let far_command = OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::BasicStop,
        OrderSide::Buy,
        Quantity::from_units(1)?,
        None,
        Some(far_trigger),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation,
        "sub-tick-basic-stop-observe".to_owned(),
        result.market_state.ledger_tick(),
        0,
    )?;
    let mut runtime = result.runtime;
    let market = result.market_state;
    assert_eq!(
        runtime.submit(&crossing_command, market.view())?.status(),
        OrderCommandStatus::Accepted
    );
    assert_eq!(
        runtime.submit(&far_command, market.view())?.status(),
        OrderCommandStatus::Accepted
    );
    let crossing_order_id =
        find_order_id_by_key(&runtime, account_id, "sub-tick-basic-stop-cross")?;
    let far_order_id = find_order_id_by_key(&runtime, account_id, "sub-tick-basic-stop-observe")?;
    let crossing_before = runtime
        .orders()
        .order(account_id, &crossing_order_id)
        .ok_or("crossing stop is missing")?;
    assert_eq!(crossing_before.status(), OrderStatus::PendingTrigger);
    assert!(crossing_before.advanced_terms().is_none());
    assert!(crossing_before.oco_group_id().is_none());

    let (runtime, _market) = advance_one_open_day(runtime, market, "sub-tick-basic-stop-day")?;
    let crossing_after = runtime
        .orders()
        .order(account_id, &crossing_order_id)
        .ok_or("crossing stop disappeared")?;
    assert_eq!(crossing_after.status(), OrderStatus::Completed);
    assert_eq!(crossing_after.remaining_quantity().units(), 0);
    assert!(crossing_after.advanced_terms().is_none());
    assert!(crossing_after.oco_group_id().is_none());
    let crossing_fills = runtime
        .orders()
        .snapshot()
        .fills()
        .iter()
        .filter(|fill| fill.command().order_id() == crossing_order_id)
        .count();
    assert_eq!(crossing_fills, 1);

    let far_after = runtime
        .orders()
        .order(account_id, &far_order_id)
        .ok_or("far stop disappeared")?;
    assert_eq!(far_after.status(), OrderStatus::PendingTrigger);
    assert!(far_after.advanced_terms().is_none());
    let far_events = runtime.orders().events(account_id, &far_order_id).len();
    assert!(
        far_events >= 13,
        "single external tick must observe the stop at all 12 internal path steps, got {far_events} events"
    );
    Ok(())
}

fn remaining_active_short_order(
    runtime: &mut LiveCashStockRuntimeV1,
    market: &crate::LiveMarketStateV1,
    side: OrderSide,
    quantity: i64,
    key: &str,
) -> Result<String, Box<dyn std::error::Error>> {
    let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        "acct-alpha".to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        side,
        Quantity::from_units(quantity)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        GenerationId::parse("0000000001")?,
        key.to_owned(),
        market.ledger_tick(),
        0,
        None,
        MarginLeverageV1::defaults(),
        OrderFillPolicy::RemainingActive,
    )?;
    let result = if side == OrderSide::Sell {
        runtime.submit_open_short(&command, market.view())?
    } else {
        runtime.submit_close_short(&command, market.view())?
    };
    assert_eq!(result.status(), OrderCommandStatus::Accepted);
    find_order_id_by_key(runtime, "acct-alpha", key)
}

#[test]
fn remaining_active_short_open_and_cover_slice_across_days_and_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap_with_cash(12, 100_000_000)?;
    let account_id = "acct-alpha";
    let mut runtime = result.runtime;
    let mut market = result.market_state;
    let (runtime_at_last_tick, market_at_last_tick) =
        advance_to_local_tick(runtime, market, 11, "short-open-ra-late-submit")?;
    runtime = runtime_at_last_tick;
    market = market_at_last_tick;
    let open_order_id = remaining_active_short_order(
        &mut runtime,
        &market,
        OrderSide::Sell,
        100,
        "short-open-ra-cross-day",
    )?;

    let (runtime_after_day1, market_after_day1) =
        advance_one_open_day(runtime, market, "short-open-ra-day1")?;
    runtime = runtime_after_day1;
    market = market_after_day1;
    let open_order_at_open = runtime
        .orders()
        .order(account_id, &open_order_id)
        .ok_or("open-short order is missing at the next-day open")?
        .clone();
    assert_eq!(open_order_at_open.status(), OrderStatus::Active);
    assert_eq!(open_order_at_open.remaining_quantity().units(), 100);
    let (runtime_after_open_execution, market_after_open_execution) =
        advance_to_local_tick(runtime, market, 1, "short-open-ra-day2-open-execution")?;
    runtime = runtime_after_open_execution;
    market = market_after_open_execution;
    let open_order = runtime
        .orders()
        .order(account_id, &open_order_id)
        .ok_or("open-short order is missing")?
        .clone();
    assert_eq!(open_order.status(), OrderStatus::PartiallyFilled);
    let remaining = open_order.remaining_quantity().units();
    assert!(remaining > 0 && remaining < 100);
    let reservation_id = open_order
        .reservation_id()
        .ok_or("open-short reservation is missing")?
        .to_owned();
    let pool = runtime
        .stock_borrow_pools()
        .values()
        .next()
        .ok_or("borrow pool is missing")?;
    assert_eq!(
        pool.active_reservation_quantity(&reservation_id)
            .map(Quantity::units),
        Some(remaining)
    );
    assert_eq!(pool.borrowed_quantity().units(), 100 - remaining);
    assert_eq!(pool.reserved_quantity().units(), remaining);
    assert_eq!(pool.unencumbered_quantity().units(), 0);

    let (mut runtime, mut market) = restore_runtime_and_market(&runtime, &market)?;
    let mut day = market.clock().day_id();
    while runtime
        .orders()
        .order(account_id, &open_order_id)
        .ok_or("open-short order disappeared")?
        .status()
        != OrderStatus::Completed
    {
        day = day.checked_add(1).ok_or("day overflow")?;
        assert!(day < 20, "open-short auto slice did not converge");
        let (next_runtime, next_market) =
            advance_one_open_day(runtime, market, &format!("short-open-ra-{day}"))?;
        runtime = next_runtime;
        market = next_market;
        let (next_runtime, next_market) =
            advance_to_local_tick(runtime, market, 1, &format!("short-open-ra-{day}-execute"))?;
        runtime = next_runtime;
        market = next_market;
    }
    let short_units = runtime
        .short_position_books()
        .get(account_id)
        .ok_or("short book is missing")?
        .lots()
        .values()
        .map(|lot| lot.quantity().units())
        .sum::<i64>();
    assert_eq!(short_units, 100);
    let pool = runtime
        .stock_borrow_pools()
        .values()
        .next()
        .ok_or("borrow pool is missing")?;
    assert_eq!(pool.borrowed_quantity().units(), 100);
    assert_eq!(pool.reserved_quantity().units(), 0);

    let (runtime_at_last_tick, market_at_last_tick) =
        advance_to_local_tick(runtime, market, 11, "short-cover-ra-late-submit")?;
    runtime = runtime_at_last_tick;
    market = market_at_last_tick;
    let cover_order_id = remaining_active_short_order(
        &mut runtime,
        &market,
        OrderSide::Buy,
        100,
        "short-cover-ra-cross-day",
    )?;
    let (runtime_after_cover_day1, market_after_cover_day1) =
        advance_one_open_day(runtime, market, "short-cover-ra-day1")?;
    runtime = runtime_after_cover_day1;
    market = market_after_cover_day1;
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &cover_order_id)
            .ok_or("cover order is missing at the next-day open")?
            .status(),
        OrderStatus::Active
    );
    let (runtime_after_cover_open, market_after_cover_open) =
        advance_to_local_tick(runtime, market, 1, "short-cover-ra-next-open-execution")?;
    runtime = runtime_after_cover_open;
    market = market_after_cover_open;
    let cover_order = runtime
        .orders()
        .order(account_id, &cover_order_id)
        .ok_or("cover order is missing")?
        .clone();
    assert_eq!(cover_order.status(), OrderStatus::PartiallyFilled);
    let (mut runtime, mut market) = restore_runtime_and_market(&runtime, &market)?;
    let (next_runtime, next_market) =
        advance_one_open_day(runtime, market, "short-cover-ra-next-open-boundary")?;
    runtime = next_runtime;
    market = next_market;
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &cover_order_id)
            .ok_or("cover order disappeared before its final slice")?
            .status(),
        OrderStatus::PartiallyFilled
    );
    let (next_runtime, next_market) =
        advance_to_local_tick(runtime, market, 1, "short-cover-ra-complete")?;
    runtime = next_runtime;
    market = next_market;
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &cover_order_id)
            .ok_or("cover order disappeared")?
            .status(),
        OrderStatus::Completed
    );
    let remaining_short_units = runtime
        .short_position_books()
        .get(account_id)
        .map_or(0, |book| {
            book.lots()
                .values()
                .map(|lot| lot.quantity().units())
                .sum::<i64>()
        });
    let cover_filled_units: i64 = runtime
        .orders()
        .snapshot()
        .fills()
        .iter()
        .filter(|fill| fill.command().order_id() == cover_order_id)
        .map(|fill| fill.command().proposal().executable_quantity().units())
        .sum();
    assert_eq!(cover_filled_units, 100);
    assert_eq!(remaining_short_units, 0);
    let pool = runtime
        .stock_borrow_pools()
        .values()
        .next()
        .ok_or("borrow pool is missing")?;
    assert_eq!(pool.borrowed_quantity().units(), 0);
    assert_eq!(pool.reserved_quantity().units(), 0);
    assert_eq!(pool.unencumbered_quantity().units(), 100);
    assert!(pool.contracts().count() >= 2);
    assert!(pool
        .contracts()
        .all(|contract| contract.status() == sxb_risk::StockBorrowContractStatusV1::Closed));
    let cover_reservation_id = cover_order
        .reservation_id()
        .ok_or("cover reservation is missing")?;
    assert_eq!(
        runtime
            .orders()
            .reservation(cover_reservation_id)
            .ok_or("cover reservation disappeared")?
            .state(),
        ReservationState::Consumed
    );
    assert_eq!(
        runtime.margin_capacity().total_held(account_id),
        Money::zero()
    );
    let _ = restore_runtime_and_market(&runtime, &market)?;
    Ok(())
}

#[test]
fn remaining_active_short_open_cancel_releases_remaining_borrow_and_margin(
) -> Result<(), Box<dyn std::error::Error>> {
    let result = bootstrap_with_cash(12, 100_000_000)?;
    let account_id = "acct-alpha";
    let mut runtime = result.runtime;
    let mut market = result.market_state;
    let (runtime_at_last_tick, market_at_last_tick) =
        advance_to_local_tick(runtime, market, 11, "short-open-cancel-late-submit")?;
    runtime = runtime_at_last_tick;
    market = market_at_last_tick;
    let order_id = remaining_active_short_order(
        &mut runtime,
        &market,
        OrderSide::Sell,
        100,
        "short-open-ra-cancel",
    )?;
    let (mut runtime, market) = advance_one_open_day(runtime, market, "short-open-ra-cancel-day1")?;
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &order_id)
            .ok_or("short order is missing at the next-day open")?
            .status(),
        OrderStatus::Active
    );
    let (runtime_after_open_execution, market_after_open_execution) =
        advance_to_local_tick(runtime, market, 1, "short-open-ra-cancel-open-execution")?;
    runtime = runtime_after_open_execution;
    let market = market_after_open_execution;
    let order = runtime
        .orders()
        .order(account_id, &order_id)
        .ok_or("partial short order is missing")?
        .clone();
    assert_eq!(order.status(), OrderStatus::PartiallyFilled);
    let filled_units = 100 - order.remaining_quantity().units();
    assert!(filled_units > 0 && filled_units < 100);
    let reservation_id = order
        .reservation_id()
        .ok_or("short reservation is missing")?
        .to_owned();
    let cancel = OrderCancelCommandV1::new(
        account_id.to_owned(),
        order_id.clone(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        market.ledger_tick(),
        runtime.generation_id(),
        "short-open-ra-cancel-command".to_owned(),
        0,
    )?;
    let cancelled = runtime.cancel(&cancel, market.view())?;
    assert_eq!(cancelled.status(), OrderCommandStatus::Cancelled);
    let pool = runtime
        .stock_borrow_pools()
        .values()
        .next()
        .ok_or("borrow pool is missing")?;
    assert_eq!(pool.active_reservation_quantity(&reservation_id), None);
    assert!(pool.has_released_request(&reservation_id));
    assert_eq!(pool.reserved_quantity().units(), 0);
    assert_eq!(pool.borrowed_quantity().units(), filled_units);
    assert_eq!(pool.unencumbered_quantity().units(), 100 - filled_units);
    assert_eq!(
        runtime.margin_capacity().total_held(account_id),
        Money::zero()
    );
    let _ = restore_runtime_and_market(&runtime, &market)?;
    Ok(())
}
