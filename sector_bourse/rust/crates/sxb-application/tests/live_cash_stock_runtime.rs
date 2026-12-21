//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/live_cash_stock_runtime.rs
//! Crate：sxb-application
//!
//! 职责：
//!   覆盖 live 现金股票运行时的预览、预占、成交、撤单、部分成交、跨日、幂等、空头生命周期、
//!   借券费日计提及自动召回/强制回补调度、长空头风险聚合、混合持仓、强平确认、熔断门禁、
//!   股票多空强平订单成交、持久强平计划在成交前后恢复、成交身份去重、强制买券优先和快照恢复。
//!
//! 边界与不变量：
//!   成功命令必须闭合成交、预占、持仓、FIFO 成本与账本；失败或重放必须保持预期权威状态。
//!
//! 已知风险：
//!   报价仍是外部已提交快照，测试不证明生产价格演进或价格时间优先执行。365 天双回放是显式
//!   迁移性能门禁，默认跳过以免拖慢普通构建。
//!
//! 最近修改：2026-12-09 21:12:00 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 最小 live 现金股票运行时的端到端行为测试。

// 旧测试直接操作已删除的 runtime quote/tick 状态；单一市场 owner 的覆盖由 ABI117 与 live_market_session_tests 提供。
#![cfg(any())]

use std::collections::{BTreeMap, BTreeSet};
use sxb_application::{
    decode_live_cash_stock_initialize_json, decode_live_cash_stock_snapshot,
    decode_live_quotes_array_json, dividend_accrual_transaction, dividend_payment_item_transaction,
    dividend_payment_transaction, encode_live_cash_stock_snapshot, DebtRepaymentStatusV1,
    DividendLedgerErrorCodeV1, LiveAccountBootstrapV1, LiveCashStockConfigV1,
    LiveCashStockRuntimeV1, LiveCashStockSnapshotV1, LiveRuntimeErrorCode,
    LiveTerminationSettlementCommandV1, LiveTickAdvanceCommandV1, RustAuthorityHistoryOwnerV1,
};
use sxb_corporate::{
    DividendActionV1, DividendClaimV1, DividendPaymentItemV1, DividendPaymentStatusV1,
    DividendPositionSnapshotV1, DividendRegistryV1, DividendRuntimeOwnerV1,
};
use sxb_ledger::{
    AccountCode, CommitResult, LedgerPosting, LedgerStatus, LedgerTransaction,
    LedgerTransactionKind,
};
use sxb_market::LiquiditySnapshot;
use sxb_orders::{
    OrderCancelCommandV1, OrderCommandStatus, OrderFillPolicy, OrderReasonCode,
    OrderReservationPolicyV1, OrderSide, OrderStatus, OrderSubmissionCommandV1, OrderType,
    PositionLotV1, ReservationKind, ReservationState, TimeInForce,
};
use sxb_positions::RuntimePositionSnapshotV1;
use sxb_risk::{
    LiquidationPlanStatusV1, MarginCapacityReserveStatusV1, ReserveRequestV1, SettleCommandV1,
    StockBorrowAccrualStatusV1, StockBorrowContractStatusV1, StockRiskReasonCodeV1,
    StockRiskResultV1, StockRiskSnapshotV1, StockRiskStatusV1,
};
use sxb_settlement::TerminationSettlementCommandV1;
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps, RatePpm};

const LIVE_SNAPSHOT_FIXTURE: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");
const LIVE_CONFIG_FIXTURE: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-config-v1.json");
const LIVE_QUOTES_FIXTURE: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-quotes-v1.json");

fn generation() -> Result<GenerationId, sxb_types::DomainError> {
    GenerationId::parse("0000000001")
}

fn policy() -> Result<OrderReservationPolicyV1, sxb_orders::OrderError> {
    OrderReservationPolicyV1::new(
        "cash-standard".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )
}

#[allow(clippy::too_many_arguments)]
fn quote(
    instrument_id: &str,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    day_id: u64,
    tick: u64,
    lot_size: i64,
    tick_budget: i64,
    daily_budget: i64,
) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    quote_with_consumed(
        instrument_id,
        clean_mark,
        bid,
        ask,
        day_id,
        tick,
        lot_size,
        tick_budget,
        daily_budget,
        0,
    )
}

#[allow(clippy::too_many_arguments)]
fn quote_with_consumed(
    instrument_id: &str,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    day_id: u64,
    tick: u64,
    lot_size: i64,
    tick_budget: i64,
    daily_budget: i64,
    daily_consumed: i64,
) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    Ok(LiquiditySnapshot::new(
        1,
        1,
        instrument_id.to_owned(),
        tick,
        day_id,
        generation()?.to_string(),
        Price::from_raw(clean_mark)?,
        Price::from_raw(bid)?,
        Price::from_raw(ask)?,
        RateBps::from_minor_units(10)?,
        RateBps::from_minor_units(10)?,
        Quantity::from_units(lot_size)?,
        Quantity::from_units(daily_budget)?,
        Quantity::from_units(tick_budget)?,
        Quantity::from_units(daily_budget)?,
        Quantity::from_units(daily_consumed)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(100)?,
        1,
        "b".repeat(64),
        1,
        "c".repeat(64),
        "d".repeat(64),
        "participant-open".to_owned(),
        "e".repeat(64),
        "participant-liquidity".to_owned(),
        "f".repeat(64),
        1,
    )?)
}

#[allow(clippy::too_many_arguments)]
fn production_impact_quote(
    instrument_id: &str,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    day_id: u64,
    tick: u64,
    lot_size: i64,
    tick_budget: i64,
    daily_budget: i64,
) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    Ok(LiquiditySnapshot::new(
        1,
        1,
        instrument_id.to_owned(),
        tick,
        day_id,
        generation()?.to_string(),
        Price::from_raw(clean_mark)?,
        Price::from_raw(bid)?,
        Price::from_raw(ask)?,
        RateBps::from_minor_units(10)?,
        RateBps::from_minor_units(10)?,
        Quantity::from_units(lot_size)?,
        Quantity::from_units(daily_budget)?,
        Quantity::from_units(tick_budget)?,
        Quantity::from_units(daily_budget)?,
        Quantity::from_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(1_000_000)?,
        RateBps::from_minor_units(1_000_000)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(1_000_000)?,
        1,
        "b".repeat(64),
        1,
        "c".repeat(64),
        "d".repeat(64),
        "participant-open".to_owned(),
        "e".repeat(64),
        "participant-liquidity".to_owned(),
        "f".repeat(64),
        1,
    )?)
}

fn lot(
    lot_id: &str,
    instrument_id: &str,
    quantity: i64,
    cost: i64,
) -> Result<PositionLotV1, Box<dyn std::error::Error>> {
    Ok(PositionLotV1::new(
        lot_id.to_owned(),
        instrument_id.to_owned(),
        u64::try_from(quantity).map_err(|error| error.to_string())?,
        0,
        Money::from_minor_units(cost),
        format!("seed-{lot_id}"),
    )?)
}

fn runtime_with(
    quotes: Vec<LiquiditySnapshot>,
    accounts: Vec<LiveAccountBootstrapV1>,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    Ok(LiveCashStockRuntimeV1::initialize(
        LiveCashStockConfigV1::new(
            generation()?,
            day_id,
            tick,
            ticks_per_day,
            16,
            policy()?,
            quotes,
            accounts,
        )?,
    )?)
}

fn termination_command(
    runtime: &LiveCashStockRuntimeV1,
    idempotency_key: &str,
) -> Result<LiveTerminationSettlementCommandV1, Box<dyn std::error::Error>> {
    termination_command_with_optional_audit(runtime, idempotency_key, None)
}

fn termination_command_with_optional_audit(
    runtime: &LiveCashStockRuntimeV1,
    idempotency_key: &str,
    audit_batch_identity_hash: Option<String>,
) -> Result<LiveTerminationSettlementCommandV1, Box<dyn std::error::Error>> {
    termination_command_for_instrument(
        runtime,
        idempotency_key,
        "equity:aaa",
        audit_batch_identity_hash,
    )
}

fn termination_command_for_instrument(
    runtime: &LiveCashStockRuntimeV1,
    idempotency_key: &str,
    instrument_id: &str,
    audit_batch_identity_hash: Option<String>,
) -> Result<LiveTerminationSettlementCommandV1, Box<dyn std::error::Error>> {
    let settlement = TerminationSettlementCommandV1::new(
        idempotency_key.to_owned(),
        "acct-alpha".to_owned(),
        "company-alpha".to_owned(),
        instrument_id.to_owned(),
        "plan-termination-alpha".to_owned(),
        "quote-termination-alpha".to_owned(),
        "a".repeat(64),
        "b".repeat(64),
        "c".repeat(64),
        runtime.generation_id(),
        runtime.day_id(),
        runtime.tick(),
    )?;
    match audit_batch_identity_hash {
        Some(value) => Ok(
            LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
                settlement,
                Price::from_raw(100_000)?,
                RatePpm::from_ppm(100)?,
                Money::from_minor_units(100),
                RateBps::from_minor_units(0)?,
                value,
            )?,
        ),
        None => Ok(LiveTerminationSettlementCommandV1::new(
            settlement,
            Price::from_raw(100_000)?,
            RatePpm::from_ppm(100)?,
            Money::from_minor_units(100),
            RateBps::from_minor_units(0)?,
        )?),
    }
}

#[test]
fn initializes_stock_borrow_pool_and_round_trips_live_snapshot_v5(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-alpha".to_owned(),
            Money::from_minor_units(2_000_000),
            Vec::new(),
        )?],
        1,
        0,
        2,
    )?;
    assert_eq!(runtime.stock_borrow_pools().len(), 1);
    let pool = runtime
        .stock_borrow_pools()
        .values()
        .next()
        .ok_or("stock borrow pool is missing")?;
    assert_eq!(pool.instrument_id(), "equity:aaa");
    assert_eq!(pool.total_supply_quantity().units(), 100);
    assert!(pool.pool_id().starts_with("borrow-pool-"));

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":8"));
    assert!(encoded.contains("\"stock_borrow_pools\":["));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.stock_borrow_pools(), runtime.stock_borrow_pools());
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn short_open_preview_reports_borrow_cash_and_risk_economics_without_mutation(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-alpha".to_owned(),
            Money::from_minor_units(2_000_000),
            Vec::new(),
        )?],
        1,
        0,
        2,
    )?;
    let before = runtime.capture_snapshot()?;
    let preview = runtime.preview_open_short(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "short-preview",
    )?)?;
    assert!(preview.can_open());
    assert_eq!(preview.reason_code(), None);
    assert_eq!(preview.expected_fill_price().raw(), 99_000);
    assert_eq!(preview.gross_proceeds().minor_units(), 990_000);
    assert_eq!(preview.available_borrow_units(), 100);
    assert_eq!(preview.estimated_order_fee(), Money::zero());
    assert!(preview.estimated_initial_margin().minor_units() > 0);
    assert!(preview.estimated_maintenance_margin().minor_units() > 0);
    assert_eq!(runtime.capture_snapshot()?, before);

    let too_large = runtime.preview_open_short(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        101,
        0,
        "short-preview-too-large",
    )?)?;
    assert!(!too_large.can_open());
    assert_eq!(too_large.reason_code(), Some("INSUFFICIENT_BORROW"));
    Ok(())
}

#[test]
fn short_open_submit_and_cancel_release_borrow_and_risk_capacity(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-alpha".to_owned(),
            Money::from_minor_units(2_000_000),
            Vec::new(),
        )?],
        1,
        0,
        2,
    )?;
    let mut runtime = runtime;
    let command = market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "short-submit-cancel",
    )?;
    let preview = runtime.preview_open_short(&command)?;
    assert!(preview.can_open());
    let before_rejected = runtime.capture_snapshot()?;
    let rejected = runtime.submit_open_short(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        101,
        0,
        "short-submit-too-large",
    )?)?;
    assert_eq!(rejected.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::ReservationRejected)
    );
    assert_eq!(runtime.capture_snapshot()?, before_rejected);
    let result = runtime.submit_open_short(&command)?;
    assert_eq!(result.status(), OrderCommandStatus::Accepted);
    let order = result.order().ok_or("short order is missing")?;
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("short borrow pool is missing")?
            .unencumbered_quantity(),
        Quantity::from_units(90)?
    );
    assert!(
        runtime
            .margin_capacity()
            .total_held("acct-alpha")
            .minor_units()
            > 0
    );
    let encoded = runtime.encode_canonical_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    let restored_order = restored
        .orders()
        .order("acct-alpha", order.order_id())
        .ok_or("restored short order is missing")?;
    let restored_reservation = restored
        .orders()
        .reservation(
            restored_order
                .reservation_id()
                .ok_or("restored short reservation id is missing")?,
        )
        .ok_or("restored short reservation is missing")?;
    assert_eq!(restored_reservation.kind(), ReservationKind::OpenShort);
    assert_eq!(
        restored
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("restored short borrow pool is missing")?
            .unencumbered_quantity(),
        Quantity::from_units(90)?
    );
    let cancel = OrderCancelCommandV1::new(
        order.account_id().to_owned(),
        order.order_id().to_owned(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        0,
        runtime.generation_id(),
        "cancel-short-open".to_owned(),
        0,
    )?;
    runtime.cancel(&cancel)?;
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("short borrow pool is missing")?
            .unencumbered_quantity(),
        Quantity::from_units(100)?
    );
    assert_eq!(
        runtime.margin_capacity().total_held("acct-alpha"),
        Money::zero()
    );
    Ok(())
}

#[test]
fn short_open_fill_settles_borrow_risk_ledger_and_book_together(
) -> Result<(), Box<dyn std::error::Error>> {
    let fee_policy = OrderReservationPolicyV1::new(
        "short-fee-policy".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(20)?,
        RateBps::from_minor_units(10)?,
        Money::zero(),
    )?;
    let expected_fee = fee_policy.fee_for(Money::from_minor_units(990_000))?;
    let mut runtime = LiveCashStockRuntimeV1::initialize(LiveCashStockConfigV1::new(
        generation()?,
        1,
        0,
        2,
        16,
        fee_policy,
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-alpha".to_owned(),
            Money::from_minor_units(2_000_000),
            Vec::new(),
        )?],
    )?)?;
    let submitted = runtime.submit_open_short(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "short-fill-submit",
    )?)?;
    let order = submitted.order().ok_or("short fill order is missing")?;
    let order_id = order.order_id().to_owned();
    let before = runtime.capture_snapshot()?;
    let receipt = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "short-fill-tick".to_owned(),
    )?)?;
    assert_eq!(receipt.receipt().fill_ids().len(), 1);
    assert_eq!(
        runtime
            .orders()
            .order("acct-alpha", &order_id)
            .ok_or("short fill order disappeared")?
            .status(),
        OrderStatus::Completed
    );
    let book = runtime
        .short_position_books()
        .get("acct-alpha")
        .ok_or("short fill book is missing")?;
    let lot = book
        .lots()
        .values()
        .next()
        .ok_or("short fill lot is missing")?;
    assert_eq!(lot.quantity().units(), 10);
    assert_eq!(lot.collateral().minor_units(), 989_990);
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("short fill borrow pool is missing")?
            .borrowed_quantity(),
        Quantity::from_units(10)?
    );
    let buckets = runtime.cash_buckets("acct-alpha")?;
    assert_eq!(
        buckets[0],
        Money::from_minor_units(2_000_000 - expected_fee.minor_units())
    );
    assert_eq!(buckets[1], Money::zero());
    assert_eq!(buckets[2], Money::from_minor_units(989_990));
    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":11"));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    assert_ne!(before, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn short_cover_buy_fill_releases_reservation_and_closes_book(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-cover".to_owned(),
            Money::from_minor_units(2_000_000),
            Vec::new(),
        )?],
        1,
        0,
        3,
    )?;
    let opened = runtime
        .submit_open_short(&market_order(
            "acct-cover",
            "equity:aaa",
            OrderSide::Sell,
            10,
            0,
            "cover-open-short",
        )?)
        .map_err(|error| format!("cover open submission failed: {error}"))?;
    assert_eq!(opened.status(), OrderCommandStatus::Accepted);
    runtime
        .advance_tick(&LiveTickAdvanceCommandV1::new(
            "cover-open-tick".to_owned(),
        )?)
        .map_err(|error| format!("cover open tick failed: {error}"))?;
    runtime
        .set_quotes(vec![quote_with_consumed(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            1,
            1,
            100,
            1_000,
            10,
        )?])
        .map_err(|error| format!("cover quote update failed: {error}"))?;
    let covered = runtime
        .submit_close_short(&market_order(
            "acct-cover",
            "equity:aaa",
            OrderSide::Buy,
            10,
            1,
            "cover-close-short",
        )?)
        .map_err(|error| format!("cover submission failed: {error}"))?;
    let covered_order = covered.order().ok_or("cover order is missing")?;
    assert_eq!(
        runtime
            .orders()
            .reservation(
                covered_order
                    .reservation_id()
                    .ok_or("cover reservation is missing")?
            )
            .ok_or("cover reservation is missing")?
            .kind(),
        ReservationKind::CloseShort
    );
    let receipt = runtime
        .advance_tick(&LiveTickAdvanceCommandV1::new(
            "cover-fill-tick".to_owned(),
        )?)
        .map_err(|error| format!("cover tick failed: {error}"))?;
    assert_eq!(receipt.receipt().fill_ids().len(), 1);
    assert_eq!(
        runtime
            .orders()
            .order("acct-cover", covered_order.order_id())
            .ok_or("cover order disappeared")?
            .status(),
        OrderStatus::Completed
    );
    assert!(runtime
        .short_position_books()
        .get("acct-cover")
        .is_none_or(|book| book.lots().is_empty()));
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("cover borrow pool is missing")?
            .borrowed_quantity(),
        Quantity::from_units(0)?
    );
    assert_eq!(runtime.cash_buckets("acct-cover")?[1], Money::zero());
    assert_eq!(runtime.cash_buckets("acct-cover")?[2], Money::zero());
    assert_eq!(
        runtime.cash_buckets("acct-cover")?[0],
        Money::from_minor_units(1_979_980)
    );
    let encoded = runtime.encode_canonical_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn short_recall_and_buy_in_close_the_borrow_contract_atomically(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-buy-in".to_owned(),
            Money::from_minor_units(3_000_000),
            Vec::new(),
        )?],
        1,
        0,
        4,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-buy-in",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "buy-in-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-open-tick".to_owned(),
    )?)?;
    let borrow_id = runtime
        .short_position_books()
        .get("acct-buy-in")
        .and_then(|book| book.lots().values().next())
        .ok_or("buy-in short lot is missing")?
        .borrow_id()
        .to_owned();
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
        10,
    )?])?;
    let recall = runtime.recall_borrow("acct-buy-in", &borrow_id, 1, 1)?;
    assert_eq!(recall.buy_in_deadline_tick(), 2);
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-recall-tick".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        2,
        1,
        100,
        1_000,
        10,
    )?])?;
    let transaction_id = runtime.execute_buy_in("acct-buy-in", &borrow_id, "a".repeat(64), 2)?;
    assert!(runtime
        .short_position_books()
        .get("acct-buy-in")
        .is_none_or(|book| book.lots().is_empty()));
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("buy-in borrow pool is missing")?
            .borrowed_quantity(),
        Quantity::from_units(0)?
    );
    assert!(runtime
        .ledger()
        .find_committed_transaction("acct-buy-in", &transaction_id)
        .is_some());
    assert_eq!(
        runtime.execute_buy_in("acct-buy-in", &borrow_id, "a".repeat(64), 2)?,
        transaction_id
    );
    let encoded = runtime.encode_canonical_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn buy_in_deadline_cancels_all_short_cover_orders_and_closes_one_contract(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-buy-in-priority";
    let instrument_id = "equity:aaa";
    let mut runtime = runtime_with(
        vec![quote(
            instrument_id,
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_minor_units(3_000_000),
            Vec::new(),
        )?],
        1,
        0,
        4,
    )?;
    runtime.submit_open_short(&market_order(
        account_id,
        instrument_id,
        OrderSide::Sell,
        5,
        0,
        "buy-in-priority-open-first",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-priority-open-first-fill".to_owned(),
    )?)?;
    let first_borrow_id = runtime
        .short_position_books()
        .get(account_id)
        .and_then(|book| book.lots().values().next())
        .ok_or("buy-in priority short lot is missing")?
        .borrow_id()
        .to_owned();
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
        5,
    )?])?;
    runtime.submit_open_short(&market_order(
        account_id,
        instrument_id,
        OrderSide::Sell,
        5,
        1,
        "buy-in-priority-open-second",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-priority-open-second-fill".to_owned(),
    )?)?;
    let second_borrow_id = runtime
        .short_position_books()
        .get(account_id)
        .and_then(|book| {
            book.lots()
                .values()
                .find(|lot| lot.borrow_id() != first_borrow_id)
        })
        .ok_or("second buy-in priority short lot is missing")?
        .borrow_id()
        .to_owned();
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        100_000,
        99_000,
        101_000,
        1,
        2,
        1,
        100,
        1_000,
        10,
    )?])?;
    runtime.recall_borrow(account_id, &first_borrow_id, 2, 1)?;
    let cover = runtime.submit_close_short(&limit_order(
        account_id,
        instrument_id,
        OrderSide::Buy,
        5,
        50_000,
        TimeInForce::Gtc,
        2,
        "buy-in-priority-cover",
    )?)?;
    let cover_order_id = cover
        .order()
        .ok_or("buy-in priority cover order is missing")?
        .order_id()
        .to_owned();
    let second_cover = runtime.submit_close_short(&limit_order(
        account_id,
        instrument_id,
        OrderSide::Buy,
        5,
        50_000,
        TimeInForce::Gtc,
        2,
        "buy-in-priority-cover-second",
    )?)?;
    let second_cover_order_id = second_cover
        .order()
        .ok_or("second buy-in priority cover order is missing")?
        .order_id()
        .to_owned();
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-priority-deadline".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        100_000,
        99_000,
        101_000,
        1,
        3,
        1,
        100,
        1_000,
        10,
    )?])?;
    let transaction_id = runtime.execute_buy_in(account_id, &first_borrow_id, "a".repeat(64), 3)?;

    assert_eq!(
        runtime
            .orders()
            .order(account_id, &cover_order_id)
            .ok_or("buy-in priority cover order disappeared")?
            .status(),
        OrderStatus::Cancelled
    );
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &second_cover_order_id)
            .ok_or("second buy-in priority cover order disappeared")?
            .status(),
        OrderStatus::Cancelled
    );
    let remaining_lots = runtime
        .short_position_books()
        .get(account_id)
        .ok_or("remaining short position book is missing")?
        .lots()
        .values()
        .collect::<Vec<_>>();
    assert_eq!(remaining_lots.len(), 1);
    assert_eq!(remaining_lots[0].borrow_id(), second_borrow_id);
    assert_eq!(runtime.cash_buckets(account_id)?[1], Money::zero());
    assert!(runtime
        .ledger()
        .find_committed_transaction(account_id, &transaction_id)
        .is_some());
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    Ok(())
}

#[test]
fn close_short_cancel_replay_validates_cash_release() -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-cover-cancel-replay";
    let instrument_id = "equity:aaa";
    let mut runtime = runtime_with(
        vec![quote(
            instrument_id,
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_minor_units(3_000_000),
            Vec::new(),
        )?],
        1,
        0,
        4,
    )?;
    runtime.submit_open_short(&market_order(
        account_id,
        instrument_id,
        OrderSide::Sell,
        10,
        0,
        "cover-cancel-replay-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "cover-cancel-replay-open-fill".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
        10,
    )?])?;
    let free_before_cover = runtime.cash_buckets(account_id)?[0];
    let cover = runtime.submit_close_short(&limit_order(
        account_id,
        instrument_id,
        OrderSide::Buy,
        5,
        50_000,
        TimeInForce::Gtc,
        1,
        "cover-cancel-replay-order",
    )?)?;
    let order = cover
        .order()
        .ok_or("cover cancel replay order is missing")?;
    assert!(runtime.cash_buckets(account_id)?[1].minor_units() > 0);
    let cancel = OrderCancelCommandV1::new(
        account_id.to_owned(),
        order.order_id().to_owned(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        1,
        runtime.generation_id(),
        "cover-cancel-replay-command".to_owned(),
        0,
    )?;
    assert_eq!(
        runtime.cancel(&cancel)?.status(),
        OrderCommandStatus::Cancelled
    );
    assert_eq!(runtime.cash_buckets(account_id)?[1], Money::zero());
    assert_eq!(runtime.cash_buckets(account_id)?[0], free_before_cover);

    let encoded = runtime.encode_canonical_snapshot()?;
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(
        restored.cancel(&cancel)?.status(),
        OrderCommandStatus::Replayed
    );
    assert_eq!(restored.cash_buckets(account_id)?[1], Money::zero());
    assert_eq!(restored.cash_buckets(account_id)?[0], free_before_cover);
    Ok(())
}

#[test]
fn borrow_fee_accrual_replays_same_day_and_round_trips_snapshot(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-borrow-fee".to_owned(),
            Money::from_minor_units(3_000_000),
            Vec::new(),
        )?],
        1,
        0,
        4,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-borrow-fee",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "borrow-fee-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "borrow-fee-fill".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
        10,
    )?])?;
    let borrow_id = runtime
        .short_position_books()
        .get("acct-borrow-fee")
        .and_then(|book| book.lots().values().next())
        .ok_or("borrow-fee short lot is missing")?
        .borrow_id()
        .to_owned();
    let cash_before = runtime.cash_buckets("acct-borrow-fee")?;

    let applied = runtime.accrue_borrow_fee("acct-borrow-fee", &borrow_id, 1)?;
    assert_eq!(applied.status(), StockBorrowAccrualStatusV1::Applied);
    assert_eq!(applied.accrual().quantity(), Quantity::from_units(10)?);
    assert!(applied.accrual().fee().minor_units() > 0);
    assert_eq!(applied.accrual().fee(), applied.total_accrued_fee());
    assert_eq!(runtime.cash_buckets("acct-borrow-fee")?, cash_before);
    let projection = runtime.ledger().account_projection("acct-borrow-fee");
    assert_eq!(
        projection.balance_of(AccountCode::BorrowFeeExpense).debit(),
        applied.accrual().fee()
    );
    assert_eq!(
        projection
            .balance_of(AccountCode::BorrowFeePayable)
            .credit(),
        applied.accrual().fee()
    );
    let fee_transaction_count = runtime
        .ledger()
        .capture_snapshot()?
        .transactions_by_account()
        .get("acct-borrow-fee")
        .map_or(0, |transactions| {
            transactions
                .iter()
                .filter(|transaction| transaction.kind() == LedgerTransactionKind::BorrowFeeAccrual)
                .count()
        });
    assert_eq!(fee_transaction_count, 1);

    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "borrow-fee-same-day-tick".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        2,
        1,
        100,
        1_000,
        10,
    )?])?;
    let replayed = runtime.accrue_borrow_fee("acct-borrow-fee", &borrow_id, 1)?;
    assert_eq!(replayed.status(), StockBorrowAccrualStatusV1::Replayed);
    assert_eq!(replayed.accrual(), applied.accrual());
    assert_eq!(
        runtime
            .ledger()
            .account_projection("acct-borrow-fee")
            .balance_of(AccountCode::BorrowFeePayable)
            .credit(),
        applied.accrual().fee()
    );

    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "borrow-fee-day1-last-tick".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        3,
        1,
        100,
        1_000,
        10,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "borrow-fee-day2-rollover".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        2,
        0,
        1,
        100,
        1_000,
        0,
    )?])?;
    let next_day = runtime.accrue_borrow_fee("acct-borrow-fee", &borrow_id, 2)?;
    assert_eq!(next_day.status(), StockBorrowAccrualStatusV1::Applied);
    assert_eq!(
        next_day.total_accrued_fee(),
        applied
            .accrual()
            .fee()
            .checked_add(next_day.accrual().fee())?
    );

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":11"));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn day_end_automatically_accrues_recalls_and_buys_in_borrow_contract(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-auto-borrow".to_owned(),
            Money::from_minor_units(3_000_000),
            Vec::new(),
        )?],
        1,
        0,
        1,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-auto-borrow",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "auto-borrow-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "auto-borrow-fill".to_owned(),
    )?)?;
    let borrow_id = runtime
        .short_position_books()
        .get("acct-auto-borrow")
        .and_then(|book| book.lots().values().next())
        .ok_or("auto-borrow short lot is missing")?
        .borrow_id()
        .to_owned();
    let contract = runtime
        .stock_borrow_pools()
        .values()
        .flat_map(|pool| pool.contracts())
        .find(|contract| contract.borrow_id() == borrow_id)
        .ok_or("auto-borrow contract is missing")?;
    assert_eq!(contract.status(), StockBorrowContractStatusV1::Active);
    assert_eq!(contract.accrual_count(), 1);
    assert!(contract.total_accrued_fee().minor_units() > 0);

    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        2,
        0,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "auto-borrow-recall".to_owned(),
    )?)?;
    let contract = runtime
        .stock_borrow_pools()
        .values()
        .flat_map(|pool| pool.contracts())
        .find(|contract| contract.borrow_id() == borrow_id)
        .ok_or("recalled borrow contract is missing")?;
    assert_eq!(contract.status(), StockBorrowContractStatusV1::Recalled);
    assert_eq!(contract.recall_tick(), Some(1));
    assert_eq!(contract.buy_in_deadline_tick(), Some(3));
    assert_eq!(contract.accrual_count(), 2);

    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        3,
        0,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "auto-borrow-grace".to_owned(),
    )?)?;
    let contract = runtime
        .stock_borrow_pools()
        .values()
        .flat_map(|pool| pool.contracts())
        .find(|contract| contract.borrow_id() == borrow_id)
        .ok_or("borrow contract disappeared during grace")?;
    assert_eq!(contract.status(), StockBorrowContractStatusV1::Recalled);
    assert_eq!(contract.accrual_count(), 3);

    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        4,
        0,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "auto-borrow-buy-in".to_owned(),
    )?)?;
    let contract = runtime
        .stock_borrow_pools()
        .values()
        .flat_map(|pool| pool.contracts())
        .find(|contract| contract.borrow_id() == borrow_id)
        .ok_or("bought-in borrow contract is missing")?;
    assert_eq!(contract.status(), StockBorrowContractStatusV1::Closed);
    assert_eq!(contract.buy_in_tick(), Some(3));
    assert_eq!(contract.accrual_count(), 4);
    assert!(runtime
        .short_position_books()
        .get("acct-auto-borrow")
        .is_none_or(|book| book.lots().is_empty()));
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .next()
            .ok_or("auto-buy-in borrow pool is missing")?
            .borrowed_quantity(),
        Quantity::from_units(0)?
    );
    let projection = runtime.ledger().account_projection("acct-auto-borrow");
    let payable = projection.balance_of(AccountCode::BorrowFeePayable);
    assert_eq!(
        payable.credit().checked_sub(payable.debit())?,
        Money::zero()
    );
    assert!(contract.total_accrued_fee().minor_units() > 0);
    assert_eq!(
        projection.balance_of(AccountCode::Debt).credit(),
        Money::zero()
    );

    let encoded = runtime.encode_canonical_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn borrow_fee_settlement_rolls_unpaid_amount_into_debt() -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-fee-debt".to_owned(),
            Money::from_minor_units(3_000_000),
            Vec::new(),
        )?],
        1,
        0,
        1,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-fee-debt",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "fee-debt-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("fee-debt-fill".to_owned())?)?;
    let cash_free = runtime.cash_balance("acct-fee-debt")?;
    let withdrawal = LedgerTransaction::new(
        "fee-debt-drain".to_owned(),
        "acct-fee-debt".to_owned(),
        "fee-debt-drain-key".to_owned(),
        1,
        LedgerTransactionKind::Withdrawal,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::ExternalFleet, cash_free)?,
            LedgerPosting::credit_posting(AccountCode::CashFree, cash_free)?,
        ],
    )?;
    runtime.commit_ledger_transaction(withdrawal)?;
    assert_eq!(runtime.cash_balance("acct-fee-debt")?, Money::zero());
    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        2,
        0,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("fee-debt-roll".to_owned())?)?;
    let projection = runtime.ledger().account_projection("acct-fee-debt");
    assert!(
        projection
            .balance_of(AccountCode::Debt)
            .credit()
            .minor_units()
            > 0
    );
    let payable = projection.balance_of(AccountCode::BorrowFeePayable);
    assert_eq!(
        payable.credit().checked_sub(payable.debit())?,
        Money::zero()
    );
    assert_eq!(runtime.cash_balance("acct-fee-debt")?, Money::zero());
    let encoded = runtime.encode_canonical_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn borrow_fee_uses_certified_loan_before_unsecured_debt() -> Result<(), Box<dyn std::error::Error>>
{
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-fee-loan".to_owned(),
            Money::from_minor_units(5_000_000),
            vec![lot("lot-fee-loan", "equity:aaa", 100, 90_000)?],
        )?],
        1,
        0,
        1,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-fee-loan",
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "fee-loan-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("fee-loan-fill".to_owned())?)?;
    let cash_free = runtime.cash_balance("acct-fee-loan")?;
    let withdrawal = LedgerTransaction::new(
        "fee-loan-drain".to_owned(),
        "acct-fee-loan".to_owned(),
        "fee-loan-drain-key".to_owned(),
        1,
        LedgerTransactionKind::Withdrawal,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::ExternalFleet, cash_free)?,
            LedgerPosting::credit_posting(AccountCode::CashFree, cash_free)?,
        ],
    )?;
    runtime.commit_ledger_transaction(withdrawal)?;
    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        2,
        0,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("fee-loan-roll".to_owned())?)?;

    let projection = runtime.ledger().account_projection("acct-fee-loan");
    assert!(
        projection
            .balance_of(AccountCode::MarginLoan)
            .credit()
            .minor_units()
            > 0
    );
    assert_eq!(
        projection.balance_of(AccountCode::Debt).credit(),
        Money::zero()
    );
    let payable = projection.balance_of(AccountCode::BorrowFeePayable);
    assert_eq!(
        payable.credit().checked_sub(payable.debit())?,
        Money::zero()
    );
    Ok(())
}

#[test]
fn insufficient_cash_for_buy_in_uses_debt_without_blocking_day(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-buy-in-cash".to_owned(),
            Money::from_minor_units(1_200_000),
            Vec::new(),
        )?],
        1,
        0,
        1,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-buy-in-cash",
        "equity:aaa",
        OrderSide::Sell,
        20,
        0,
        "buy-in-cash-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-cash-fill".to_owned(),
    )?)?;
    let borrow_id = runtime
        .short_position_books()
        .get("acct-buy-in-cash")
        .and_then(|book| book.lots().values().next())
        .ok_or("buy-in-cash short lot is missing")?
        .borrow_id()
        .to_owned();
    for (request_id, day, tick, ask) in [
        ("buy-in-cash-recall", 2, 0, 101_000),
        ("buy-in-cash-grace", 3, 0, 101_000),
        ("buy-in-cash-due", 4, 0, 200_000),
    ] {
        runtime.set_quotes(vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            ask,
            day,
            tick,
            1,
            100,
            1_000,
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(request_id.to_owned())?)?;
    }
    let contract = runtime
        .stock_borrow_pools()
        .values()
        .flat_map(|pool| pool.contracts())
        .find(|contract| contract.borrow_id() == borrow_id)
        .ok_or("insufficient-cash borrow contract is missing")?;
    assert_eq!(contract.status(), StockBorrowContractStatusV1::Closed);
    assert!(contract.buy_in_evidence_hash().is_some());
    assert_eq!(runtime.day_id(), 5);
    assert!(runtime
        .short_position_books()
        .get("acct-buy-in-cash")
        .is_none_or(|book| book.lots().is_empty()));
    let debt_before_interest = runtime
        .ledger()
        .account_projection("acct-buy-in-cash")
        .balance_of(AccountCode::Debt)
        .credit();
    assert!(debt_before_interest.minor_units() > 0);
    let payable = runtime
        .ledger()
        .account_projection("acct-buy-in-cash")
        .balance_of(AccountCode::BorrowFeePayable);
    assert_eq!(
        payable.credit().checked_sub(payable.debit())?,
        Money::zero()
    );
    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        5,
        0,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-cash-interest".to_owned(),
    )?)?;
    let debt = runtime
        .ledger()
        .account_projection("acct-buy-in-cash")
        .balance_of(AccountCode::Debt)
        .credit();
    assert!(debt > debt_before_interest);
    let interest = runtime.ledger().account_projection("acct-buy-in-cash");
    assert!(
        interest
            .balance_of(AccountCode::InterestExpense)
            .debit()
            .minor_units()
            > 0
    );
    let interest_payable = interest.balance_of(AccountCode::InterestPayable);
    assert_eq!(
        interest_payable
            .credit()
            .checked_sub(interest_payable.debit())?,
        Money::zero()
    );
    let deposit = LedgerTransaction::new(
        "buy-in-cash-debt-funding".to_owned(),
        "acct-buy-in-cash".to_owned(),
        "buy-in-cash-debt-funding-key".to_owned(),
        runtime.tick(),
        LedgerTransactionKind::Deposit,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, debt)?,
            LedgerPosting::credit_posting(AccountCode::ExternalFleet, debt)?,
        ],
    )?;
    runtime.commit_ledger_transaction(deposit)?;
    let repayment = runtime.repay_debt("acct-buy-in-cash", debt, "buy-in-cash-debt-repayment")?;
    assert_eq!(repayment.status(), DebtRepaymentStatusV1::Applied);
    assert_eq!(repayment.outstanding_debt(), Money::zero());
    assert_eq!(repayment.cash_free(), Money::zero());
    let replay = runtime.repay_debt("acct-buy-in-cash", debt, "buy-in-cash-debt-repayment")?;
    assert_eq!(replay.status(), DebtRepaymentStatusV1::Replayed);
    assert_eq!(replay.transaction_id(), repayment.transaction_id());
    let projection = runtime.ledger().account_projection("acct-buy-in-cash");
    let debt_balance = projection.balance_of(AccountCode::Debt);
    assert_eq!(
        debt_balance.credit().checked_sub(debt_balance.debit())?,
        Money::zero()
    );
    assert_eq!(runtime.cash_balance("acct-buy-in-cash")?, Money::zero());

    let encoded = runtime.encode_canonical_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn buy_in_prefers_certified_loan_capacity_before_unsecured_debt(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-buy-in-loan".to_owned(),
            Money::from_minor_units(5_000_000),
            vec![lot("lot-buy-in-loan", "equity:aaa", 100, 90_000)?],
        )?],
        1,
        0,
        1,
    )?;
    runtime.submit_open_short(&market_order(
        "acct-buy-in-loan",
        "equity:aaa",
        OrderSide::Sell,
        20,
        0,
        "buy-in-loan-open",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "buy-in-loan-fill".to_owned(),
    )?)?;
    let cash_free = runtime.cash_balance("acct-buy-in-loan")?;
    let withdrawal = LedgerTransaction::new(
        "buy-in-loan-drain".to_owned(),
        "acct-buy-in-loan".to_owned(),
        "buy-in-loan-drain-key".to_owned(),
        1,
        LedgerTransactionKind::Withdrawal,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::ExternalFleet, cash_free)?,
            LedgerPosting::credit_posting(AccountCode::CashFree, cash_free)?,
        ],
    )?;
    runtime.commit_ledger_transaction(withdrawal)?;
    let borrow_id = runtime
        .short_position_books()
        .get("acct-buy-in-loan")
        .and_then(|book| book.lots().values().next())
        .ok_or("buy-in-loan short lot is missing")?
        .borrow_id()
        .to_owned();
    let loan_before = runtime
        .ledger()
        .account_projection("acct-buy-in-loan")
        .balance_of(AccountCode::MarginLoan)
        .credit();
    for (request_id, day, tick, ask) in [
        ("buy-in-loan-recall", 2, 0, 101_000),
        ("buy-in-loan-grace", 3, 0, 101_000),
        ("buy-in-loan-due", 4, 0, 200_000),
    ] {
        runtime.set_quotes(vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            ask,
            day,
            tick,
            1,
            100,
            1_000,
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(request_id.to_owned())?)?;
    }
    let projection = runtime.ledger().account_projection("acct-buy-in-loan");
    assert!(
        projection.balance_of(AccountCode::MarginLoan).credit() > loan_before,
        "forced buy-in should use certified loan capacity"
    );
    assert_eq!(
        projection.balance_of(AccountCode::Debt).credit(),
        Money::zero()
    );
    assert_eq!(
        runtime
            .stock_borrow_pools()
            .values()
            .flat_map(|pool| pool.contracts())
            .find(|contract| contract.borrow_id() == borrow_id)
            .ok_or("buy-in-loan contract is missing")?
            .status(),
        StockBorrowContractStatusV1::Closed
    );
    Ok(())
}

#[test]
fn external_wallet_ledger_transaction_commits_and_replays_without_second_side_effect(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = decode_live_cash_stock_initialize_json(LIVE_CONFIG_FIXTURE)?;
    let before = runtime.cash_buckets("acct-alpha")?[0];
    let transaction = LedgerTransaction::new(
        "wallet-probe-deposit".to_owned(),
        "acct-alpha".to_owned(),
        "wallet-probe-deposit-key".to_owned(),
        0,
        LedgerTransactionKind::Deposit,
        LedgerStatus::Committed,
        Some("wallet-probe".to_owned()),
        Some("wallet-probe/source".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(25_000))?,
            LedgerPosting::credit_posting(
                AccountCode::ExternalFleet,
                Money::from_minor_units(25_000),
            )?,
        ],
    )?;

    assert_eq!(
        runtime.commit_ledger_transaction(transaction.clone())?,
        CommitResult::Committed
    );
    let after = runtime.cash_buckets("acct-alpha")?[0];
    assert_eq!(after.minor_units(), before.minor_units() + 25_000);
    assert_eq!(
        runtime.commit_ledger_transaction(transaction)?,
        CommitResult::Replayed
    );
    assert_eq!(runtime.cash_buckets("acct-alpha")?[0], after);
    let invalid_kind = LedgerTransaction::new(
        "wallet-probe-invalid-kind".to_owned(),
        "acct-alpha".to_owned(),
        "wallet-probe-invalid-kind-key".to_owned(),
        0,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(1))?,
            LedgerPosting::credit_posting(AccountCode::ExternalFleet, Money::from_minor_units(1))?,
        ],
    )?;
    assert_eq!(
        runtime
            .commit_ledger_transaction(invalid_kind)
            .map_err(|error| error.code()),
        Err(LiveRuntimeErrorCode::LedgerRejected)
    );
    Ok(())
}

#[test]
fn margin_capacity_journal_survives_live_snapshot_v5_round_trip(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(2_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let request = ReserveRequestV1::new(
        "res-live-margin".to_owned(),
        "order-live-margin".to_owned(),
        "equity:aaa".to_owned(),
        Money::from_minor_units(1_000),
        0,
        0,
        "cmd-live-margin".to_owned(),
    )?;
    runtime.reserve_margin_capacity("acct-alpha", &request)?;
    assert_eq!(
        runtime.margin_capacity().total_held("acct-alpha"),
        Money::from_minor_units(1_000)
    );

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":8"));
    assert!(encoded.contains("\"margin_capacity\":["));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(
        restored.margin_capacity().total_held("acct-alpha"),
        Money::from_minor_units(1_000)
    );
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn runtime_risk_and_margin_reserve_share_authoritative_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(2_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let before = match runtime.stock_risk_result("acct-alpha")? {
        StockRiskResultV1::Available(snapshot) => *snapshot,
        StockRiskResultV1::Unavailable(reason) => {
            return Err(format!("unexpected unavailable risk: {}", reason.as_str()).into());
        }
    };
    assert_eq!(before.status(), StockRiskStatusV1::NoExposure);
    assert_eq!(before.reserved_margin_capacity(), Money::zero());

    let request = ReserveRequestV1::new(
        "reservation-runtime-risk".to_owned(),
        "order-runtime-risk".to_owned(),
        "equity:aaa".to_owned(),
        Money::from_minor_units(1_000),
        0,
        0,
        "reserve-command-runtime-risk".to_owned(),
    )?;
    runtime.reserve_margin_capacity("acct-alpha", &request)?;

    let after = match runtime.stock_risk_result("acct-alpha")? {
        StockRiskResultV1::Available(snapshot) => *snapshot,
        StockRiskResultV1::Unavailable(reason) => {
            return Err(format!("unexpected unavailable risk: {}", reason.as_str()).into());
        }
    };
    assert_eq!(
        after.reserved_margin_capacity(),
        Money::from_minor_units(1_000)
    );
    assert_eq!(
        before
            .available_margin()
            .checked_sub(after.available_margin())?,
        Money::from_minor_units(1_000)
    );

    let before_failure = runtime.capture_snapshot()?;
    let future_ledger_request = ReserveRequestV1::new(
        "reservation-future-ledger".to_owned(),
        "order-future-ledger".to_owned(),
        "equity:aaa".to_owned(),
        Money::from_minor_units(500),
        i64::try_from(runtime.ledger().current_version("acct-alpha").value())? + 1,
        0,
        "reserve-command-future-ledger".to_owned(),
    )?;
    assert_eq!(
        runtime
            .reserve_margin_capacity("acct-alpha", &future_ledger_request)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCommand)
    );
    assert_eq!(runtime.capture_snapshot()?, before_failure);

    let settle = SettleCommandV1::new(
        "reservation-runtime-risk".to_owned(),
        Money::zero(),
        0,
        "settle-command-runtime-risk".to_owned(),
    )?;
    runtime.settle_margin_capacity("acct-alpha", &settle)?;
    let released = match runtime.stock_risk_result("acct-alpha")? {
        StockRiskResultV1::Available(snapshot) => *snapshot,
        StockRiskResultV1::Unavailable(reason) => {
            return Err(format!("unexpected unavailable risk: {}", reason.as_str()).into());
        }
    };
    assert_eq!(released.reserved_margin_capacity(), Money::zero());
    Ok(())
}

#[test]
fn stale_mark_still_replays_an_already_committed_margin_reservation(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("lot-margin-replay", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            0,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        0,
        0,
        2,
    )?;
    let request = ReserveRequestV1::new(
        "reservation-stale-replay".to_owned(),
        "order-stale-replay".to_owned(),
        "equity:aaa".to_owned(),
        Money::from_minor_units(1_000),
        0,
        0,
        "reserve-command-stale-replay".to_owned(),
    )?;
    assert_eq!(
        runtime
            .reserve_margin_capacity("acct-alpha", &request)?
            .status(),
        MarginCapacityReserveStatusV1::Reserved
    );
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "stale-replay-tick-0".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        0,
        1,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "stale-replay-tick-1".to_owned(),
    )?)?;
    assert_eq!(runtime.day_id(), 1);
    assert_eq!(
        runtime.stock_risk_result("acct-alpha")?.reason_code(),
        Some(StockRiskReasonCodeV1::StaleMark)
    );
    let before_replay = runtime.capture_snapshot()?;
    let replay = runtime.reserve_margin_capacity("acct-alpha", &request)?;
    assert_eq!(replay.status(), MarginCapacityReserveStatusV1::Replayed);
    assert_eq!(
        runtime.margin_capacity().total_held("acct-alpha"),
        Money::from_minor_units(1_000)
    );
    assert_eq!(runtime.capture_snapshot()?, before_replay);
    Ok(())
}

#[test]
fn termination_receipt_survives_canonical_snapshot_and_exact_replay(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("lot-termination", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let command = termination_command(&runtime, "termination-persisted-1")?;
    let first = runtime.settle_termination(&command)?;
    assert!(!first.replayed());
    assert_eq!(runtime.termination_receipt_count(), 1);
    assert_eq!(first.settled_quantity().units(), 10);
    assert_eq!(first.before_position_version(), Some(1));
    assert_eq!(first.after_position_version(), Some(2));

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":8"));
    assert!(encoded.contains("\"termination_receipts\":["));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.termination_receipt_count(), 1);
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    let history =
        RustAuthorityHistoryOwnerV1::new(generation()?, restored.capture_snapshot()?, None)?;
    let decoded_history = RustAuthorityHistoryOwnerV1::decode(&history.encode()?, generation()?)?;
    let mut restored = LiveCashStockRuntimeV1::restore(decoded_history.live_runtime().clone())?;

    let replay = restored.settle_termination(&command)?;
    assert!(replay.replayed());
    assert_eq!(replay.transaction_id(), first.transaction_id());
    assert_eq!(
        replay.before_position_version(),
        first.before_position_version()
    );
    assert_eq!(replay.before_position_hash(), first.before_position_hash());
    assert_eq!(
        replay.after_position_version(),
        first.after_position_version()
    );
    assert_eq!(replay.after_position_hash(), first.after_position_hash());
    assert_eq!(restored.termination_receipt_count(), 1);
    Ok(())
}

#[test]
fn termination_receipt_audit_identity_survives_live_snapshot_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("lot-termination-audit", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let audit_hash = "d".repeat(64);
    let command = termination_command_with_optional_audit(
        &runtime,
        "termination-audit-identity",
        Some(audit_hash.clone()),
    )?;
    let first = runtime.settle_termination(&command)?;
    assert_eq!(first.audit_batch_identity_hash()?, audit_hash);
    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":8"));
    assert!(encoded.contains("\"audit_batch_identity_hash\""));
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    let replay = restored.settle_termination(&command)?;
    assert!(replay.replayed());
    assert_eq!(replay.audit_batch_identity_hash()?, audit_hash);
    assert_eq!(replay.transaction_id(), first.transaction_id());
    Ok(())
}

#[test]
fn v5_snapshot_preserves_audit_termination_receipt_and_margin_capacity(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("lot-v4-audit", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let audit_hash = "d".repeat(64);
    let termination = termination_command_with_optional_audit(
        &runtime,
        "termination-v4-audit",
        Some(audit_hash.clone()),
    )?;
    runtime.settle_termination(&termination)?;
    let reserve = ReserveRequestV1::new(
        "reservation-v4-audit".to_owned(),
        "order-v4-audit".to_owned(),
        "equity:aaa".to_owned(),
        Money::from_minor_units(1_000),
        0,
        0,
        "reserve-command-v4-audit".to_owned(),
    )?;
    runtime.reserve_margin_capacity("acct-alpha", &reserve)?;

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":8"));
    assert!(encoded.contains("\"audit_batch_identity_hash\""));
    assert!(encoded.contains("\"margin_capacity\":["));
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(
        restored.margin_capacity().total_held("acct-alpha"),
        Money::from_minor_units(1_000)
    );
    let replay = restored.settle_termination(&termination)?;
    assert!(replay.replayed());
    assert_eq!(replay.audit_batch_identity_hash()?, audit_hash);
    assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
    Ok(())
}

#[test]
fn v5_snapshot_preserves_mixed_abi7_and_abi8_termination_receipts(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(20_000_000),
        vec![
            lot("lot-termination-aaa", "equity:aaa", 10, 90_000)?,
            lot("lot-termination-bbb", "equity:bbb", 10, 190_000)?,
        ],
    )?;
    let mut runtime = runtime_with(
        vec![
            quote("equity:aaa", 100_000, 99_000, 101_000, 1, 0, 1, 100, 1_000)?,
            quote("equity:bbb", 200_000, 199_000, 201_000, 1, 0, 1, 100, 1_000)?,
        ],
        vec![account],
        1,
        0,
        2,
    )?;
    let legacy_command =
        termination_command_for_instrument(&runtime, "termination-v2-legacy", "equity:aaa", None)?;
    let audit_command = termination_command_for_instrument(
        &runtime,
        "termination-v3-audit",
        "equity:bbb",
        Some("d".repeat(64)),
    )?;
    runtime.settle_termination(&legacy_command)?;
    runtime.settle_termination(&audit_command)?;

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":8"));
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.termination_receipt_count(), 2);
    assert!(restored.settle_termination(&legacy_command)?.replayed());
    assert!(restored.settle_termination(&audit_command)?.replayed());
    Ok(())
}

#[test]
fn abi6_termination_snapshot_loads_as_read_only_legacy() -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("lot-termination-legacy", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let command = termination_command(&runtime, "termination-abi6-legacy")?;
    let mut legacy_ledger_owner = runtime.ledger().clone();
    let receipt = runtime.settle_termination(&command)?;
    let current = runtime.capture_snapshot()?;
    let transaction = runtime
        .ledger()
        .find_committed_transaction("acct-alpha", receipt.transaction_id())
        .ok_or("new termination transaction is missing")?;
    let terms_hash = transaction
        .source_event_id()
        .and_then(|value| value.strip_prefix("term-receipt-"))
        .ok_or("new termination source event prefix is missing")?;
    let legacy_transaction = LedgerTransaction::new(
        transaction.transaction_id().to_owned(),
        transaction.account_id().to_owned(),
        transaction.idempotency_key().to_owned(),
        transaction.tick(),
        transaction.kind(),
        transaction.status(),
        Some(format!("term-event-{terms_hash}")),
        transaction.source_business_key().map(str::to_owned),
        transaction
            .termination_batch_identity_hash()
            .map(str::to_owned),
        transaction.settlement_cashflow_version(),
        transaction.postings().to_vec(),
    )?;
    legacy_ledger_owner.commit_direct(legacy_transaction)?;
    let legacy_ledger = legacy_ledger_owner.capture_snapshot()?;
    let legacy = LiveCashStockSnapshotV1::new(
        1,
        current.generation_id(),
        current.day_id(),
        current.tick(),
        current.ticks_per_day(),
        current.max_active_orders(),
        current.reservation_policy().clone(),
        current.quotes().values().cloned().collect(),
        current.account_ids().iter().cloned().collect(),
        legacy_ledger,
        current.positions().clone(),
        current.orders().clone(),
        current.tick_consumed().clone(),
        current.day_consumed().clone(),
        current.tick_receipts().values().cloned().collect(),
    )?;
    assert_eq!(legacy.termination_receipt_count(), 0);
    let legacy_json = encode_live_cash_stock_snapshot(&legacy)?;
    assert!(legacy_json.contains("\"canonical_encoding_version\":1"));
    assert!(!legacy_json.contains("\"termination_receipts\""));
    let decoded_legacy = decode_live_cash_stock_snapshot(&legacy_json)?;
    let mut restored = LiveCashStockRuntimeV1::restore(decoded_legacy)?;
    let recovery = restored
        .settle_termination(&command)
        .err()
        .ok_or("ABI6 legacy termination unexpectedly replayed")?;
    assert_eq!(recovery.code(), LiveRuntimeErrorCode::RecoveryRequired);
    Ok(())
}

fn market_order(
    account_id: &str,
    instrument_id: &str,
    side: OrderSide,
    quantity: i64,
    tick: u64,
    idempotency_key: &str,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::Market,
        side,
        Quantity::from_units(quantity)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        generation()?,
        idempotency_key.to_owned(),
        tick,
        0,
    )?)
}

fn day_fill_market_order(
    account_id: &str,
    instrument_id: &str,
    side: OrderSide,
    quantity: i64,
    tick: u64,
    leverage: MarginLeverageV1,
    idempotency_key: &str,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(
        OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            instrument_id.to_owned(),
            OrderType::Market,
            side,
            Quantity::from_units(quantity)?,
            None,
            None,
            None,
            TimeInForce::Day,
            generation()?,
            idempotency_key.to_owned(),
            tick,
            0,
            None,
            leverage,
            OrderFillPolicy::Day,
        )?,
    )
}

#[allow(clippy::too_many_arguments)]
fn limit_order(
    account_id: &str,
    instrument_id: &str,
    side: OrderSide,
    quantity: i64,
    limit: i64,
    time_in_force: TimeInForce,
    tick: u64,
    idempotency_key: &str,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::Limit,
        side,
        Quantity::from_units(quantity)?,
        Some(Price::from_raw(limit)?),
        None,
        None,
        time_in_force,
        generation()?,
        idempotency_key.to_owned(),
        tick,
        0,
    )?)
}

fn rich_runtime() -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    let alpha = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(20_000_000),
        vec![
            lot("lot-a", "equity:aaa", 4, 90_000)?,
            lot("lot-b", "equity:aaa", 3, 95_000)?,
            lot("lot-c", "equity:bbb", 2, 200_000)?,
        ],
    )?;
    let beta = LiveAccountBootstrapV1::new(
        "acct-beta".to_owned(),
        Money::from_minor_units(5_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![
            quote("equity:bbb", 200_000, 199_000, 201_000, 1, 0, 1, 100, 1_000)?,
            quote("equity:aaa", 100_000, 99_000, 101_000, 1, 0, 1, 100, 1_000)?,
        ],
        vec![beta, alpha],
        1,
        0,
        2,
    )?;
    let active = runtime.submit(&limit_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        1,
        50_000,
        TimeInForce::Gtc,
        0,
        "rich-active-before-cancel",
    )?)?;
    let active_id = active
        .order()
        .ok_or("rich active order is missing")?
        .order_id()
        .to_owned();
    runtime.submit(&limit_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        6,
        90_000,
        TimeInForce::Day,
        0,
        "rich-fifo-sell",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("rich-tick-0".to_owned())?)?;

    runtime.set_quotes(vec![
        quote_with_consumed(
            "equity:bbb",
            200_000,
            199_000,
            201_000,
            1,
            1,
            1,
            100,
            1_000,
            0,
        )?,
        quote_with_consumed("equity:aaa", 100_000, 99_000, 101_000, 1, 1, 1, 2, 1_000, 6)?,
    ])?;
    runtime.submit(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        3,
        1,
        "rich-partial-buy",
    )?)?;
    runtime.submit(&limit_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        1,
        50_000,
        TimeInForce::Day,
        1,
        "rich-day-expiry",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("rich-tick-1".to_owned())?)?;

    runtime.set_quotes(vec![
        quote_with_consumed(
            "equity:bbb",
            200_000,
            199_000,
            201_000,
            2,
            0,
            1,
            100,
            1_000,
            0,
        )?,
        quote_with_consumed(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            2,
            0,
            1,
            100,
            1_000,
            0,
        )?,
    ])?;
    let active_order = runtime
        .orders()
        .order("acct-alpha", &active_id)
        .ok_or("rich active order disappeared")?
        .clone();
    runtime.cancel(&OrderCancelCommandV1::new(
        active_order.account_id().to_owned(),
        active_order.order_id().to_owned(),
        active_order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        2,
        generation()?,
        "rich-cancel-release".to_owned(),
        0,
    )?)?;
    runtime.submit(&limit_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        2,
        50_000,
        TimeInForce::Gtc,
        2,
        "rich-final-active",
    )?)?;
    runtime.submit(&market_order(
        "acct-beta",
        "equity:bbb",
        OrderSide::Buy,
        2,
        2,
        "rich-beta-buy",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("rich-tick-2".to_owned())?)?;
    Ok(runtime)
}

struct SmallRng(u64);

impl SmallRng {
    fn next(&mut self) -> u64 {
        self.0 = self
            .0
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        self.0
    }

    fn index(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        self.next()
            .checked_rem(u64::try_from(upper).unwrap_or(1))
            .and_then(|value| usize::try_from(value).ok())
            .unwrap_or(0)
    }

    fn boolean(&mut self) -> bool {
        self.next() & 1 == 1
    }
}

fn randomized_runtime() -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    let alpha = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(30_000_000),
        vec![
            lot("lot-alpha-1", "equity:aaa", 8, 90_000)?,
            lot("lot-alpha-2", "equity:aaa", 4, 95_000)?,
            lot("lot-alpha-3", "equity:bbb", 5, 200_000)?,
        ],
    )?;
    let beta = LiveAccountBootstrapV1::new(
        "acct-beta".to_owned(),
        Money::from_minor_units(20_000_000),
        vec![
            lot("lot-beta-1", "equity:aaa", 6, 100_000)?,
            lot("lot-beta-2", "equity:bbb", 4, 205_000)?,
        ],
    )?;
    runtime_with(
        vec![
            quote("equity:aaa", 100_000, 99_000, 101_000, 1, 0, 1, 100, 1_000)?,
            quote("equity:bbb", 200_000, 199_000, 201_000, 1, 0, 1, 100, 1_000)?,
        ],
        vec![beta, alpha],
        1,
        0,
        3,
    )
}

fn install_current_quotes(
    runtime: &mut LiveCashStockRuntimeV1,
    rng: &mut SmallRng,
    _step: usize,
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = runtime.capture_snapshot()?;
    let day_id = runtime.day_id();
    let tick = runtime.local_tick();
    let mut quotes = Vec::new();
    for (instrument_id, base) in
        [("equity:aaa", 100_000_i64), ("equity:bbb", 200_000_i64)].into_iter()
    {
        let variation = i64::try_from(rng.index(2_001))?;
        let clean = base
            .checked_add(variation)
            .and_then(|value| value.checked_sub(1_000))
            .ok_or("random quote overflow")?;
        let consumed = snapshot
            .day_consumed()
            .get(instrument_id)
            .copied()
            .unwrap_or(0);
        quotes.push(quote_with_consumed(
            instrument_id,
            clean,
            clean.checked_sub(1_000).ok_or("random bid underflow")?,
            clean.checked_add(1_000).ok_or("random ask overflow")?,
            day_id,
            tick,
            1,
            i64::try_from(
                5_usize
                    .checked_add(rng.index(16))
                    .ok_or("budget overflow")?,
            )?,
            10_000,
            i64::try_from(consumed)?,
        )?);
    }
    runtime.set_quotes(quotes)?;
    Ok(())
}

fn random_order_command(
    runtime: &LiveCashStockRuntimeV1,
    rng: &mut SmallRng,
    seed: u64,
    step: usize,
    label: &str,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    let account_id = ["acct-alpha", "acct-beta"][rng.index(2)];
    let instrument_id = ["equity:aaa", "equity:bbb"][rng.index(2)];
    let side = if rng.boolean() {
        OrderSide::Buy
    } else {
        OrderSide::Sell
    };
    let order_type = if rng.boolean() {
        OrderType::Market
    } else {
        OrderType::Limit
    };
    let time_in_force = if rng.boolean() {
        TimeInForce::Day
    } else {
        TimeInForce::Gtc
    };
    let quantity = Quantity::from_units(i64::try_from(
        1_usize
            .checked_add(rng.index(4))
            .ok_or("quantity overflow")?,
    )?)?;
    let quote = runtime
        .quotes()
        .get(instrument_id)
        .ok_or("random instrument quote is missing")?;
    let limit_price = if order_type == OrderType::Limit {
        let cross = rng.boolean();
        let raw = match (side, cross) {
            (OrderSide::Buy, true) => quote
                .ask()
                .raw()
                .checked_add(1_000)
                .ok_or("buy limit overflow")?,
            (OrderSide::Buy, false) => quote
                .bid()
                .raw()
                .checked_sub(10_000)
                .ok_or("buy limit underflow")?,
            (OrderSide::Sell, true) => quote
                .bid()
                .raw()
                .checked_sub(1_000)
                .ok_or("sell limit underflow")?,
            (OrderSide::Sell, false) => quote
                .ask()
                .raw()
                .checked_add(10_000)
                .ok_or("sell limit overflow")?,
        };
        Some(Price::from_raw(raw)?)
    } else {
        None
    };
    Ok(OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        order_type,
        side,
        quantity,
        limit_price,
        None,
        None,
        time_in_force,
        runtime.generation_id(),
        format!("rnd-{seed}-{step}-{label}"),
        runtime.tick(),
        0,
    )?)
}

fn random_cancel_command(
    runtime: &LiveCashStockRuntimeV1,
    rng: &mut SmallRng,
    seed: u64,
    step: usize,
) -> Result<Option<OrderCancelCommandV1>, Box<dyn std::error::Error>> {
    let active = runtime
        .orders()
        .snapshot()
        .orders()
        .iter()
        .filter(|order| !order.status().is_terminal())
        .collect::<Vec<_>>();
    let Some(order) = active.get(rng.index(active.len())) else {
        return Ok(None);
    };
    Ok(Some(OrderCancelCommandV1::new(
        order.account_id().to_owned(),
        order.order_id().to_owned(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        runtime.tick(),
        runtime.generation_id(),
        format!("rnd-cancel-{seed}-{step}"),
        0,
    )?))
}

fn net_cash(
    snapshot: &LiveCashStockSnapshotV1,
    account_id: &str,
    code: AccountCode,
) -> Result<i64, Box<dyn std::error::Error>> {
    let mut total = 0_i64;
    if let Some(transactions) = snapshot.ledger().transactions_by_account().get(account_id) {
        for transaction in transactions {
            for posting in transaction.postings() {
                if posting.account_code() == code {
                    let net = posting
                        .debit_amount()
                        .minor_units()
                        .checked_sub(posting.credit_amount().minor_units())
                        .ok_or("cash posting overflow")?;
                    total = total.checked_add(net).ok_or("cash total overflow")?;
                }
            }
        }
    }
    Ok(total)
}

fn assert_runtime_invariants(
    runtime: &LiveCashStockRuntimeV1,
    rng: &mut SmallRng,
    seed: u64,
    step: usize,
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(snapshot.state_hash().len(), 64);
    let encoded = encode_live_cash_stock_snapshot(&snapshot)?;
    let decoded = decode_live_cash_stock_snapshot(&encoded)?;
    assert_eq!(decoded, snapshot);
    assert_eq!(encode_live_cash_stock_snapshot(&decoded)?, encoded);
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    assert_eq!(
        LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?.capture_snapshot()?,
        snapshot
    );

    let mut evidence_fill_ids = BTreeSet::new();
    for fill in snapshot.orders().fills() {
        assert!(evidence_fill_ids.insert(fill.command().fill_id().to_owned()));
    }
    let mut ledger_fill_ids = BTreeSet::new();
    for transactions in snapshot.ledger().transactions_by_account().values() {
        for transaction in transactions {
            if transaction.kind() == LedgerTransactionKind::TradeSettlement {
                let fill_id = transaction
                    .source_event_id()
                    .ok_or("ledger trade settlement fill id is missing")?;
                assert!(ledger_fill_ids.insert(fill_id.to_owned()));
            }
        }
    }
    assert_eq!(evidence_fill_ids, ledger_fill_ids);

    let order_ids = snapshot
        .orders()
        .orders()
        .iter()
        .map(|order| order.order_id().to_owned())
        .collect::<BTreeSet<_>>();
    assert_eq!(order_ids.len(), snapshot.orders().orders().len());
    let lot_ids = snapshot
        .positions()
        .accounts()
        .values()
        .flat_map(|account| account.lots())
        .map(|lot| lot.lot_id().to_owned())
        .collect::<BTreeSet<_>>();
    assert_eq!(
        lot_ids.len(),
        snapshot
            .positions()
            .accounts()
            .values()
            .map(|account| account.lots().len())
            .sum::<usize>()
    );
    for account_id in snapshot.account_ids() {
        let free = net_cash(&snapshot, account_id, AccountCode::CashFree)?;
        let reserved = net_cash(&snapshot, account_id, AccountCode::CashReservedOrder)?;
        assert!(free >= 0);
        assert!(reserved >= 0);
        let mut expected_reserved = 0_i64;
        for reservation in snapshot.orders().reservations() {
            if reservation.account_id() == account_id
                && reservation.kind() == ReservationKind::OpenCashBuy
                && reservation.state() == ReservationState::Held
            {
                expected_reserved = expected_reserved
                    .checked_add(reservation.total_cash_reservation()?.minor_units())
                    .ok_or("reserved cash sum overflow")?;
            }
        }
        assert_eq!(reserved, expected_reserved);
    }

    let mut direct = LiveCashStockRuntimeV1::restore(snapshot.clone())?;
    let mut canonical = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    let probe = random_order_command(&direct, rng, seed, step, "restore-probe")?;
    let direct_preview = direct.preview(&probe).map_err(|error| error.code());
    let canonical_preview = canonical.preview(&probe).map_err(|error| error.code());
    assert_eq!(direct_preview, canonical_preview);
    let direct_submit = direct.submit(&probe);
    let canonical_submit = canonical.submit(&probe);
    match (direct_submit, canonical_submit) {
        (Ok(left), Ok(right)) => {
            assert_eq!(left.status(), right.status());
            assert_eq!(left.reason_code(), right.reason_code());
        }
        (Err(left), Err(right)) => assert_eq!(left.code(), right.code()),
        _ => return Err("restored runtime command outcome differs".into()),
    }
    assert_eq!(direct.capture_snapshot()?, canonical.capture_snapshot()?);
    Ok(())
}

#[test]
fn initializes_multiple_instruments_in_deterministic_order(
) -> Result<(), Box<dyn std::error::Error>> {
    let accounts = vec![
        LiveAccountBootstrapV1::new(
            "acct-z".to_owned(),
            Money::from_minor_units(5_000_000),
            Vec::new(),
        )?,
        LiveAccountBootstrapV1::new(
            "acct-a".to_owned(),
            Money::from_minor_units(5_000_000),
            vec![lot("lot-a", "equity:aaa", 10, 100_000)?],
        )?,
    ];
    let runtime = runtime_with(
        vec![
            quote(
                "equity:bbb",
                200_000,
                199_000,
                201_000,
                5,
                0,
                1,
                1_000,
                5_000,
            )?,
            quote(
                "equity:aaa",
                100_000,
                99_000,
                101_000,
                5,
                0,
                1,
                1_000,
                5_000,
            )?,
        ],
        accounts,
        5,
        0,
        4,
    )?;

    assert_eq!(
        runtime.quotes().keys().cloned().collect::<Vec<_>>(),
        vec!["equity:aaa".to_owned(), "equity:bbb".to_owned()]
    );
    assert_eq!(
        runtime.account_ids().iter().cloned().collect::<Vec<_>>(),
        vec!["acct-a".to_owned(), "acct-z".to_owned()]
    );
    assert_eq!(runtime.position_quantity("acct-a", "equity:aaa")?, 10);
    assert_eq!(runtime.position_quantity("acct-z", "equity:aaa")?, 0);
    Ok(())
}

#[test]
fn market_buy_fill_restores_and_replays_without_half_state(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        1_000,
        10_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 4)?;
    let command = market_order("acct-player", "equity:aaa", OrderSide::Buy, 10, 0, "buy-1")?;
    let preview = runtime.preview(&command)?;
    assert_eq!(preview.expected_fill_price().raw(), 101_000);
    assert_eq!(preview.reserved_cash(), Money::from_minor_units(1_010_000));
    assert!(preview.limit_satisfied());

    let submitted = runtime.submit(&command)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    let order_id = submitted
        .order()
        .ok_or("accepted order is missing")?
        .order_id()
        .to_owned();
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(8_990_000)
    );

    let replay_submit = runtime.submit(&command)?;
    assert_eq!(replay_submit.status(), OrderCommandStatus::Replayed);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(8_990_000)
    );

    let tick = LiveTickAdvanceCommandV1::new("tick-1".to_owned())?;
    let first = runtime.advance_tick(&tick)?;
    assert!(!first.replayed());
    assert_eq!(first.receipt().fill_ids().len(), 1);
    assert_eq!(
        runtime
            .orders()
            .order("acct-player", &order_id)
            .ok_or("filled order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 10);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(8_990_000)
    );

    let before_replay = runtime.capture_snapshot()?;
    let replay_tick = runtime.advance_tick(&tick)?;
    assert!(replay_tick.replayed());
    assert_eq!(replay_tick.receipt(), first.receipt());
    assert_eq!(runtime.capture_snapshot()?, before_replay);

    let restored = LiveCashStockRuntimeV1::restore(before_replay.clone())?;
    assert_eq!(restored.capture_snapshot()?, before_replay);
    assert_eq!(restored.position_quantity("acct-player", "equity:aaa")?, 10);
    Ok(())
}

#[test]
fn player_buy_fill_records_quote_pressure_and_survives_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![production_impact_quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        10_000,
        100_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(1_000_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 1)?;
    let before = runtime
        .quotes()
        .get("equity:aaa")
        .ok_or("initial quote is missing")?
        .clone();

    let command = market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        5_000,
        0,
        "impact-buy",
    )?;
    let submitted = runtime.submit(&command)?;
    let receipt =
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new("impact-tick".to_owned())?)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    assert_eq!(receipt.receipt().fill_ids().len(), 1);

    let after = runtime
        .quotes()
        .get("equity:aaa")
        .ok_or("post-fill quote is missing")?;
    assert_eq!(after.clean_mark(), before.clean_mark());
    assert!(after.inventory_pressure_bps().minor_units() > 0);
    assert_ne!(after.impact_state_hash(), before.impact_state_hash());
    assert_eq!(after.daily_player_consumed().units(), 5_000);

    let snapshot = runtime.capture_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore(snapshot.clone())?;
    assert_eq!(restored.capture_snapshot()?, snapshot);
    assert_eq!(
        restored
            .quotes()
            .get("equity:aaa")
            .ok_or("restored quote is missing")?,
        after
    );
    Ok(())
}

#[test]
fn sell_limit_fill_closes_fifo_position_pnl_and_cash() -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        115_000,
        120_000,
        121_000,
        1,
        0,
        1,
        1_000,
        10_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::zero(),
        vec![lot("lot-seed", "equity:aaa", 100, 100_000)?],
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 4)?;
    let command = limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Sell,
        10,
        118_000,
        TimeInForce::Gtc,
        0,
        "sell-1",
    )?;
    let preview = runtime.preview(&command)?;
    assert!(preview.limit_satisfied());
    assert_eq!(preview.expected_fill_price().raw(), 120_000);
    assert_eq!(preview.reserved_cash(), Money::zero());
    let submitted = runtime.submit(&command)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 100);

    let result = runtime.advance_tick(&LiveTickAdvanceCommandV1::new("tick-sell".to_owned())?)?;
    assert_eq!(result.receipt().fill_ids().len(), 1);
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 90);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(1_200_000)
    );
    let snapshot = runtime.capture_snapshot()?;
    let restored = LiveCashStockRuntimeV1::restore(snapshot.clone())?;
    assert_eq!(restored.capture_snapshot()?, snapshot);
    assert_eq!(restored.position_quantity("acct-player", "equity:aaa")?, 90);
    Ok(())
}

#[test]
fn limit_buy_then_market_sell_uses_both_sides_and_order_types(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        1_000,
        10_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(5_000_000),
        vec![lot("lot-seed", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 4)?;
    let buy = runtime.submit(&limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        3,
        102_000,
        TimeInForce::Gtc,
        0,
        "limit-buy",
    )?)?;
    let buy_id = buy
        .order()
        .ok_or("limit buy is missing")?
        .order_id()
        .to_owned();
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("cross-buy".to_owned())?)?;
    assert_eq!(
        runtime
            .orders()
            .order("acct-player", &buy_id)
            .ok_or("limit buy order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 13);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(4_697_000)
    );

    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        1_000,
        10_000,
        3,
    )?])?;
    let sell = runtime.submit(&market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Sell,
        3,
        1,
        "market-sell",
    )?)?;
    let sell_id = sell
        .order()
        .ok_or("market sell is missing")?
        .order_id()
        .to_owned();
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("cross-sell".to_owned())?)?;
    assert_eq!(
        runtime
            .orders()
            .order("acct-player", &sell_id)
            .ok_or("market sell order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 10);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(4_994_000)
    );
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    Ok(())
}

#[test]
fn day_order_expires_on_rollover_and_releases_reserved_cash(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        7,
        0,
        1,
        100,
        1_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 7, 0, 2)?;
    let command = limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        50_000,
        TimeInForce::Day,
        0,
        "day-buy",
    )?;
    let submitted = runtime.submit(&command)?;
    let order_id = submitted
        .order()
        .ok_or("day order is missing")?
        .order_id()
        .to_owned();
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(9_950_000)
    );

    let tick_zero =
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new("day-tick-0".to_owned())?)?;
    assert!(tick_zero.receipt().fill_ids().is_empty());
    assert_eq!(runtime.day_id(), 7);
    assert_eq!(runtime.tick(), 1);

    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        7,
        1,
        1,
        100,
        1_000,
    )?])?;
    let tick_one =
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new("day-tick-1".to_owned())?)?;
    assert_eq!(runtime.day_id(), 8);
    assert_eq!(runtime.tick(), 2);
    assert_eq!(
        tick_one.receipt().expired_order_ids(),
        std::slice::from_ref(&order_id)
    );
    assert_eq!(
        runtime
            .orders()
            .order("acct-player", &order_id)
            .ok_or("expired order is missing")?
            .status(),
        OrderStatus::Expired
    );
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(10_000_000)
    );

    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        8,
        0,
        1,
        100,
        1_000,
    )?])?;
    let next_day_buy = runtime.submit(&market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        2,
        "next-day-buy",
    )?)?;
    assert_eq!(next_day_buy.status(), OrderCommandStatus::Accepted);
    let next_day_fill =
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new("next-day-fill".to_owned())?)?;
    assert_eq!(next_day_fill.receipt().fill_ids().len(), 1);
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 1);
    Ok(())
}

#[test]
fn partial_day_fill_expires_remainder_and_returns_unused_cash(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        3,
        10,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 1)?;
    let submitted = runtime.submit(&limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        5,
        102_000,
        TimeInForce::Day,
        0,
        "partial-day-buy",
    )?)?;
    let order_id = submitted
        .order()
        .ok_or("partial day order is missing")?
        .order_id()
        .to_owned();
    let result = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "partial-day-tick".to_owned(),
    )?)?;
    assert_eq!(result.receipt().fill_ids().len(), 1);
    assert_eq!(
        runtime
            .orders()
            .order("acct-player", &order_id)
            .ok_or("partial day order is missing after fill")?
            .status(),
        OrderStatus::Expired
    );
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 3);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(9_696_997)
    );
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    Ok(())
}

#[test]
fn day_fill_policy_partial_fill_stays_held_and_cancel_releases_once(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        3,
        0,
        1,
        5,
        100,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 3, 0, 3)?;
    let submitted = runtime.submit(&day_fill_market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        10,
        0,
        MarginLeverageV1::defaults(),
        "day-fill-cash-submit",
    )?)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    let order = submitted.order().ok_or("day fill order is missing")?;
    let order_id = order.order_id().to_owned();
    let reservation_id = order
        .reservation_id()
        .ok_or("day fill reservation id is missing")?
        .to_owned();
    assert!(runtime.cash_buckets("acct-player")?[1].minor_units() > 0);

    let first_fill = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "day-fill-cash-tick0".to_owned(),
    )?)?;
    assert_eq!(first_fill.receipt().fill_ids().len(), 1);
    let active = runtime
        .orders()
        .order("acct-player", &order_id)
        .ok_or("active DAY fill order is missing")?;
    assert_eq!(active.status(), OrderStatus::PartiallyFilled);
    assert_eq!(active.remaining_quantity().units(), 5);
    let held = runtime
        .orders()
        .reservation(&reservation_id)
        .ok_or("DAY fill reservation is missing")?;
    assert_eq!(held.state(), ReservationState::Held);
    assert_eq!(runtime.cash_buckets("acct-player")?[1], Money::zero());
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 5);
    let before_cancel = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(before_cancel.clone())?.capture_snapshot()?,
        before_cancel
    );
    let cash_before_cancel = runtime.cash_balance("acct-player")?;
    let cancel = OrderCancelCommandV1::new(
        "acct-player".to_owned(),
        order_id.clone(),
        active.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        runtime.tick(),
        runtime.generation_id(),
        "cancel-day-fill-after-partial".to_owned(),
        0,
    )?;
    let cancelled = runtime.cancel(&cancel)?;
    assert_eq!(cancelled.status(), OrderCommandStatus::Cancelled);
    assert_eq!(
        runtime
            .orders()
            .order("acct-player", &order_id)
            .ok_or("cancelled DAY fill order is missing")?
            .status(),
        OrderStatus::Cancelled
    );
    assert_eq!(
        runtime
            .orders()
            .reservation(&reservation_id)
            .ok_or("released DAY fill reservation is missing")?
            .state(),
        ReservationState::Released
    );
    assert_eq!(runtime.cash_balance("acct-player")?, cash_before_cancel);
    let after_cancel = runtime.capture_snapshot()?;
    let replay = runtime.cancel(&cancel)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(runtime.capture_snapshot()?, after_cancel);
    assert_eq!(
        LiveCashStockRuntimeV1::restore(after_cancel.clone())?.capture_snapshot()?,
        after_cancel
    );
    Ok(())
}

#[test]
fn day_fill_policy_final_tick_partial_fill_expires_remainder(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        7,
        0,
        1,
        5,
        100,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 7, 0, 2)?;
    let submitted = runtime.submit(&day_fill_market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        10,
        0,
        MarginLeverageV1::defaults(),
        "day-fill-final-submit",
    )?)?;
    let order_id = submitted
        .order()
        .ok_or("DAY fill order is missing")?
        .order_id()
        .to_owned();
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "day-fill-final-tick0".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        7,
        1,
        1,
        3,
        100,
        5,
    )?])?;
    let final_fill = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "day-fill-final-tick1".to_owned(),
    )?)?;
    assert_eq!(final_fill.receipt().fill_ids().len(), 1);
    let expired = runtime
        .orders()
        .order("acct-player", &order_id)
        .ok_or("expired DAY fill order is missing")?;
    assert_eq!(expired.status(), OrderStatus::Expired);
    assert_eq!(expired.reason_code(), Some(OrderReasonCode::DayExpired));
    assert_eq!(expired.remaining_quantity().units(), 2);
    assert_eq!(
        runtime
            .orders()
            .reservation(
                expired
                    .reservation_id()
                    .ok_or("expired DAY fill reservation id is missing")?
            )
            .ok_or("expired DAY fill reservation is missing")?
            .state(),
        ReservationState::Released
    );
    assert_eq!(runtime.day_id(), 8);
    assert_eq!(runtime.tick(), 2);
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 8);
    assert_eq!(runtime.cash_buckets("acct-player")?[1], Money::zero());
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    Ok(())
}

#[test]
fn day_fill_policy_margin_partial_releases_capacity_and_expiry_closes(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        5,
        100,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 2)?;
    let submitted = runtime.submit_margin_long(&day_fill_market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        10,
        0,
        MarginLeverageV1::defaults(),
        "day-fill-margin-submit",
    )?)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    let order_id = submitted
        .order()
        .ok_or("margin DAY fill order is missing")?
        .order_id()
        .to_owned();
    let held_before = runtime.margin_capacity().total_held("acct-player");
    assert!(held_before.minor_units() > 0);

    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "day-fill-margin-tick0".to_owned(),
    )?)?;
    let partial = runtime
        .orders()
        .order("acct-player", &order_id)
        .ok_or("partially filled margin DAY order is missing")?;
    assert_eq!(partial.status(), OrderStatus::PartiallyFilled);
    assert_eq!(partial.remaining_quantity().units(), 5);
    let held_after_partial = runtime.margin_capacity().total_held("acct-player");
    assert!(held_after_partial.minor_units() > 0);
    assert!(held_after_partial.minor_units() < held_before.minor_units());

    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        3,
        100,
        5,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "day-fill-margin-tick1".to_owned(),
    )?)?;
    let expired = runtime
        .orders()
        .order("acct-player", &order_id)
        .ok_or("expired margin DAY order is missing")?;
    assert_eq!(expired.status(), OrderStatus::Expired);
    assert_eq!(expired.reason_code(), Some(OrderReasonCode::DayExpired));
    assert_eq!(expired.remaining_quantity().units(), 2);
    assert_eq!(
        runtime.margin_capacity().total_held("acct-player"),
        Money::zero()
    );
    assert_eq!(runtime.position_quantity("acct-player", "equity:aaa")?, 8);
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    Ok(())
}

#[test]
fn restore_rejects_expired_order_without_its_tick_receipt() -> Result<(), Box<dyn std::error::Error>>
{
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-player".to_owned(),
            Money::from_minor_units(10_000_000),
            Vec::new(),
        )?],
        1,
        0,
        1,
    )?;
    let submitted = runtime.submit(&limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        50_000,
        TimeInForce::Day,
        0,
        "expire-without-receipt",
    )?)?;
    let order_id = submitted
        .order()
        .ok_or("day order is missing")?
        .order_id()
        .to_owned();
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("expire-receipt".to_owned())?)?;
    let snapshot = runtime.capture_snapshot()?;
    assert!(snapshot
        .tick_receipts()
        .values()
        .any(|receipt| receipt.expired_order_ids().contains(&order_id)));

    let tampered = LiveCashStockSnapshotV1::new(
        snapshot.schema_version(),
        snapshot.generation_id(),
        snapshot.day_id(),
        snapshot.tick(),
        snapshot.ticks_per_day(),
        snapshot.max_active_orders(),
        snapshot.reservation_policy().clone(),
        snapshot.quotes().values().cloned().collect(),
        snapshot.account_ids().iter().cloned().collect(),
        snapshot.ledger().clone(),
        snapshot.positions().clone(),
        snapshot.orders().clone(),
        snapshot.tick_consumed().clone(),
        snapshot.day_consumed().clone(),
        Vec::new(),
    )?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(tampered)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::SnapshotMismatch)
    );
    Ok(())
}

#[test]
fn cancel_is_idempotent_and_restores_buy_cash_atomically() -> Result<(), Box<dyn std::error::Error>>
{
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        100,
        1_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 4)?;
    let submitted = runtime.submit(&limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        2,
        50_000,
        TimeInForce::Gtc,
        0,
        "cancel-buy",
    )?)?;
    let order = submitted
        .order()
        .ok_or("submitted order is missing")?
        .clone();
    let cancel = OrderCancelCommandV1::new(
        order.account_id().to_owned(),
        order.order_id().to_owned(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        0,
        generation()?,
        "cancel-command".to_owned(),
        0,
    )?;
    let cancelled = runtime.cancel(&cancel)?;
    assert_eq!(cancelled.status(), OrderCommandStatus::Cancelled);
    assert_eq!(
        runtime.cash_balance("acct-player")?,
        Money::from_minor_units(10_000_000)
    );
    let after_cancel = runtime.capture_snapshot()?;
    let replay = runtime.cancel(&cancel)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(runtime.capture_snapshot()?, after_cancel);
    Ok(())
}

#[test]
fn stale_quote_is_rejected_until_exact_tick_quote_is_installed(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "advance-to-stale".to_owned(),
    )?)?;
    let command = market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        1,
        "stale-command",
    )?;

    assert_eq!(
        runtime.preview(&command).err().map(|error| error.code()),
        Some(LiveRuntimeErrorCode::QuoteNotAdvanced)
    );
    assert_eq!(
        runtime.submit(&command).err().map(|error| error.code()),
        Some(LiveRuntimeErrorCode::QuoteNotAdvanced)
    );
    assert_eq!(
        runtime
            .advance_tick(&LiveTickAdvanceCommandV1::new("stale-advance".to_owned())?)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::QuoteNotAdvanced)
    );

    runtime.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
    )?])?;
    let old_tick = market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "old-tick-preview",
    )?;
    assert_eq!(
        runtime.preview(&old_tick).err().map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCommand)
    );
    assert_eq!(
        runtime.preview(&command)?.order_id(),
        runtime
            .submit(&command)?
            .order()
            .ok_or("accepted order is missing")?
            .order_id()
    );
    Ok(())
}

#[test]
fn preview_replay_keeps_the_original_order_identity() -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        4,
    )?;
    let command = market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "preview-replay",
    )?;
    let first_preview = runtime.preview(&command)?;
    let submitted = runtime.submit(&command)?;
    assert_eq!(
        submitted
            .order()
            .ok_or("submitted order is missing")?
            .order_id(),
        first_preview.order_id()
    );
    let replay_preview = runtime.preview(&command)?;
    assert_eq!(replay_preview.order_id(), first_preview.order_id());
    assert_eq!(
        runtime.submit(&command)?.status(),
        OrderCommandStatus::Replayed
    );
    Ok(())
}

#[test]
fn sell_reservation_larger_than_half_position_restores() -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("lot-seed", "equity:aaa", 10, 90_000)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        4,
    )?;
    runtime.submit(&limit_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Sell,
        8,
        200_000,
        TimeInForce::Gtc,
        0,
        "large-sell-reservation",
    )?)?;
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore(snapshot.clone())?.capture_snapshot()?,
        snapshot
    );
    Ok(())
}

#[test]
fn failed_submissions_do_not_change_state() -> Result<(), Box<dyn std::error::Error>> {
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        100,
        1_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(100),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 4)?;
    let before = runtime.capture_snapshot()?;
    let buy = runtime.submit(&market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "failed-buy",
    )?)?;
    assert_eq!(buy.status(), OrderCommandStatus::Rejected);
    assert_eq!(buy.reason_code(), Some(OrderReasonCode::InsufficientCash));
    assert_eq!(runtime.capture_snapshot()?, before);

    let sell = runtime.submit(&market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Sell,
        1,
        0,
        "failed-sell",
    )?)?;
    assert_eq!(sell.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        sell.reason_code(),
        Some(OrderReasonCode::InsufficientPosition)
    );
    assert_eq!(runtime.capture_snapshot()?, before);
    Ok(())
}

#[test]
fn margin_long_submit_and_cancel_release_shadow_capacity() -> Result<(), Box<dyn std::error::Error>>
{
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(2_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    let command = market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        10,
        0,
        "margin-long-cancel",
    )?;
    let sell_command = market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        1,
        0,
        "margin-long-preview-sell",
    )?;
    assert_eq!(
        runtime
            .preview_margin_long(&sell_command)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::UnsupportedOrderType)
    );
    let (_, reservation) = runtime.preview_margin_long(&command)?;
    assert_eq!(reservation.kind(), ReservationKind::OpenMarginLong);
    assert_eq!(
        reservation.total_cash_reservation()?,
        reservation
            .fee_buffer()
            .checked_add(reservation.impact_buffer())?
    );
    assert!(reservation.margin_capacity_amount() >= Money::from_minor_units(500_000));
    let result = runtime.submit_margin_long(&command)?;
    assert_eq!(result.status(), OrderCommandStatus::Accepted);
    let order = result.order().ok_or("margin order is missing")?;
    assert_eq!(
        runtime.margin_capacity().total_held("acct-alpha"),
        reservation.margin_capacity_amount()
    );
    let cancel = OrderCancelCommandV1::new(
        order.account_id().to_owned(),
        order.order_id().to_owned(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        0,
        runtime.generation_id(),
        "cancel-margin-long".to_owned(),
        0,
    )?;
    runtime.cancel(&cancel)?;
    assert_eq!(
        runtime.margin_capacity().total_held("acct-alpha"),
        Money::zero()
    );
    Ok(())
}

#[test]
fn margin_long_fill_borrows_then_sell_repays_loan() -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(2_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        3,
    )?;
    let command = market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        10,
        0,
        "margin-long-fill",
    )?;
    let submitted = runtime.submit_margin_long(&command)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    let advance = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "margin-long-fill-tick".to_owned(),
    )?)?;
    assert_eq!(advance.receipt().fill_ids().len(), 1);
    assert_eq!(runtime.position_quantity("acct-alpha", "equity:aaa")?, 10);
    assert_eq!(
        runtime.margin_capacity().total_held("acct-alpha"),
        Money::zero()
    );
    let loan_after_buy = runtime
        .ledger()
        .account_projection("acct-alpha")
        .balance_of(AccountCode::MarginLoan);
    assert_eq!(
        loan_after_buy
            .credit()
            .checked_sub(loan_after_buy.debit())?,
        Money::from_minor_units(1_010_010)
    );

    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        110_000,
        110_000,
        111_000,
        1,
        1,
        1,
        100,
        1_000,
        10,
    )?])?;
    let sell = market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Sell,
        10,
        1,
        "margin-long-sell",
    )?;
    runtime.submit(&sell)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "margin-long-sell-tick".to_owned(),
    )?)?;
    assert_eq!(runtime.position_quantity("acct-alpha", "equity:aaa")?, 0);
    let loan_after_sell = runtime
        .ledger()
        .account_projection("acct-alpha")
        .balance_of(AccountCode::MarginLoan);
    assert_eq!(
        loan_after_sell
            .credit()
            .checked_sub(loan_after_sell.debit())?,
        Money::zero()
    );
    Ok(())
}

#[test]
fn custom_margin_leverage_controls_reservation_risk_and_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-leverage".to_owned(),
        Money::from_minor_units(3_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:lev",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        3,
    )?;
    let leverage = MarginLeverageV1::from_half_units(10)?;
    let command = OrderSubmissionCommandV1::new_with_advanced_spec_and_leverage(
        "acct-leverage".to_owned(),
        "equity:lev".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(10)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        runtime.generation_id(),
        "margin-leverage-5x".to_owned(),
        0,
        0,
        None,
        leverage,
    )?;
    let (preview, reservation) = runtime.preview_margin_long(&command)?;
    let margin_preview = preview.margin_long().ok_or("margin preview is missing")?;
    assert_eq!(margin_preview.leverage(), leverage);
    assert_eq!(
        margin_preview.estimated_initial_margin(),
        reservation.margin_capacity_amount()
    );
    assert_eq!(
        margin_preview.estimated_maintenance_margin(),
        Money::from_minor_units(sxb_math::mul_div_ceiling(
            preview.estimated_notional().minor_units(),
            leverage.maintenance_margin_ppm(),
            1_000_000,
        )?)
    );
    assert!(margin_preview.max_buy_quantity().units() >= 10);
    assert!(margin_preview.estimated_liquidation_price().is_some());
    assert_eq!(
        runtime.submit_margin_long(&command)?.status(),
        OrderCommandStatus::Accepted
    );
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "margin-leverage-fill".to_owned(),
    )?)?;
    let consumed = runtime
        .day_consumed()
        .get("equity:lev")
        .copied()
        .unwrap_or(0);
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:lev",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
        i64::try_from(consumed)?,
    )?])?;

    let risk = runtime.stock_risk_result("acct-leverage")?;
    let snapshot = risk.snapshot().ok_or("risk snapshot is unavailable")?;
    assert_eq!(snapshot.initial_margin(), Money::from_minor_units(198_000));
    assert_eq!(
        snapshot.maintenance_margin(),
        Money::from_minor_units(118_800)
    );

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":4"));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    let restored_risk = restored.stock_risk_result("acct-leverage")?;
    let restored_snapshot = restored_risk
        .snapshot()
        .ok_or("restored risk is unavailable")?;
    assert_eq!(
        restored_snapshot.initial_margin(),
        snapshot.initial_margin()
    );
    assert_eq!(
        restored_snapshot.maintenance_margin(),
        snapshot.maintenance_margin()
    );
    Ok(())
}

#[test]
fn cash_buy_cannot_reuse_cash_pledged_to_margin_capacity() -> Result<(), Box<dyn std::error::Error>>
{
    let account = LiveAccountBootstrapV1::new(
        "acct-collateral".to_owned(),
        Money::from_minor_units(2_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:col",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            1_000,
            1_000,
        )?],
        vec![account],
        1,
        0,
        3,
    )?;
    let leverage = MarginLeverageV1::from_half_units(10)?;
    let margin_buy = OrderSubmissionCommandV1::new_with_advanced_spec_and_leverage(
        "acct-collateral".to_owned(),
        "equity:col".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(10)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        runtime.generation_id(),
        "collateral-margin-buy".to_owned(),
        0,
        0,
        None,
        leverage,
    )?;
    assert_eq!(
        runtime.submit_margin_long(&margin_buy)?.status(),
        OrderCommandStatus::Accepted
    );
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "collateral-margin-fill".to_owned(),
    )?)?;
    let consumed = runtime
        .day_consumed()
        .get("equity:col")
        .copied()
        .unwrap_or(0);
    let tick = runtime.tick();
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:col",
        100_000,
        99_000,
        101_000,
        1,
        tick,
        1,
        100,
        1_000,
        i64::try_from(consumed)?,
    )?])?;
    let risk = runtime.stock_risk_result("acct-collateral")?;
    let snapshot = risk.snapshot().ok_or("risk snapshot is unavailable")?;
    let cash_free = runtime.cash_balance("acct-collateral")?;
    assert!(cash_free > snapshot.available_margin());

    let too_large_cash_buy = market_order(
        "acct-collateral",
        "equity:col",
        OrderSide::Buy,
        19,
        tick,
        "collateral-cash-buy-too-large",
    )?;
    assert_eq!(
        runtime
            .preview(&too_large_cash_buy)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InsufficientCash)
    );
    assert_eq!(
        runtime.submit(&too_large_cash_buy)?.reason_code(),
        Some(OrderReasonCode::InsufficientCash)
    );

    let affordable_cash_buy = market_order(
        "acct-collateral",
        "equity:col",
        OrderSide::Buy,
        10,
        tick,
        "collateral-cash-buy-affordable",
    )?;
    assert_eq!(
        runtime.submit(&affordable_cash_buy)?.status(),
        OrderCommandStatus::Accepted
    );
    Ok(())
}

#[test]
fn risk_confirmation_survives_snapshot_and_requires_two_valid_ticks(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-liquidation".to_owned(),
            Money::from_minor_units(6_000_000),
            Vec::new(),
        )?],
        1,
        0,
        3,
    )?;
    let submitted = runtime.submit_margin_long(&market_order(
        "acct-liquidation",
        "equity:aaa",
        OrderSide::Buy,
        100,
        0,
        "liquidation-margin-buy",
    )?)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    let conflicting_open_order = limit_order(
        "acct-liquidation",
        "equity:aaa",
        OrderSide::Buy,
        1,
        1_000,
        TimeInForce::Gtc,
        runtime.tick(),
        "liquidation-conflicting-open-order",
    )?;
    assert_eq!(
        runtime.submit(&conflicting_open_order)?.status(),
        OrderCommandStatus::Accepted
    );
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "liquidation-margin-fill".to_owned(),
    )?)?;

    let mut first_breach_tick = None;
    for tick in 1_u64..=15 {
        let price = 100_000 - i64::try_from(tick)? * 5_000;
        let day_id = 1 + tick / 3;
        let local_tick = tick % 3;
        let consumed = runtime
            .day_consumed()
            .get("equity:aaa")
            .copied()
            .unwrap_or(0);
        runtime.set_quotes(vec![quote_with_consumed(
            "equity:aaa",
            price,
            price - 1_000,
            price + 1_000,
            day_id,
            local_tick,
            1,
            100,
            1_000,
            i64::try_from(consumed)?,
        )?])?;
        let risk = runtime.stock_risk_result("acct-liquidation")?;
        if risk
            .snapshot()
            .is_some_and(StockRiskSnapshotV1::requires_liquidation)
        {
            let blocked_open = runtime.submit(&market_order(
                "acct-liquidation",
                "equity:aaa",
                OrderSide::Buy,
                1,
                tick,
                &format!("liquidation-risk-blocked-open-{tick}"),
            )?)?;
            assert_eq!(blocked_open.status(), OrderCommandStatus::Rejected);
            assert_eq!(
                blocked_open.reason_code(),
                Some(OrderReasonCode::InstrumentSuspended)
            );
            first_breach_tick = Some(tick);
            runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
                "liquidation-first-breach-{tick}"
            ))?)?;
            break;
        }
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
            "liquidation-decline-{tick}"
        ))?)?;
    }
    let first_breach_tick = first_breach_tick.ok_or("risk never reached liquidation")?;
    let first = runtime.capture_snapshot()?;
    let state = first
        .risk_confirmation_states()
        .get("acct-liquidation")
        .ok_or_else(|| {
            format!(
                "pending risk confirmation state is missing: {:?}",
                first.risk_confirmation_states()
            )
        })?;
    assert_eq!(state.valid_breach_ticks(), 1);
    assert_eq!(state.first_breach_tick(), Some(first_breach_tick as i64));
    assert_eq!(state.confirmed_tick(), None);
    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":11"));
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;

    let next_tick = first_breach_tick + 1;
    let next_price = 100_000 - i64::try_from(next_tick)? * 5_000;
    let next_day = 1 + next_tick / 3;
    let next_local_tick = next_tick % 3;
    let next_consumed = restored
        .day_consumed()
        .get("equity:aaa")
        .copied()
        .unwrap_or(0);
    restored.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        next_price,
        next_price - 1_000,
        next_price + 1_000,
        next_day,
        next_local_tick,
        1,
        100,
        1_000,
        i64::try_from(next_consumed)?,
    )?])?;
    restored.advance_tick(&LiveTickAdvanceCommandV1::new(
        "liquidation-second-breach".to_owned(),
    )?)?;
    let second = restored.capture_snapshot()?;
    let state = second
        .risk_confirmation_states()
        .get("acct-liquidation")
        .ok_or("confirmed risk state is missing")?;
    assert_eq!(state.valid_breach_ticks(), 2);
    assert_eq!(state.confirmed_tick(), Some(next_tick as i64));
    assert!(state.is_confirmed());
    assert_eq!(
        second
            .orders()
            .orders()
            .iter()
            .find(|order| {
                second.orders().submissions().iter().any(|submission| {
                    submission.order_id() == order.order_id()
                        && submission.command().idempotency_key()
                            == "liquidation-conflicting-open-order"
                })
            })
            .map(|order| order.status()),
        Some(OrderStatus::Cancelled)
    );
    let liquidation_submission = second
        .orders()
        .submissions()
        .iter()
        .find(|submission| {
            submission
                .command()
                .idempotency_key()
                .starts_with("liquidation-order-")
                && submission.command().instrument_id() == "equity:aaa"
        })
        .ok_or("confirmed liquidation order was not submitted")?;
    let liquidation_order = second
        .orders()
        .orders()
        .iter()
        .find(|order| order.order_id() == liquidation_submission.order_id())
        .ok_or("liquidation submission is missing its order")?;
    assert_eq!(liquidation_order.side(), OrderSide::Sell);
    assert!(!liquidation_order.status().is_terminal());
    let pending_snapshot = second.clone();
    let pending_plan = pending_snapshot
        .liquidation_plans()
        .get("acct-liquidation")
        .ok_or("persistent liquidation plan is missing")?;
    let pending_sequence = pending_plan
        .pending_batch()
        .ok_or("persistent liquidation plan has no pending batch")?
        .batch_sequence();
    assert_eq!(pending_plan.status(), LiquidationPlanStatusV1::Executing);
    let pending_order_key = second
        .orders()
        .submissions()
        .iter()
        .find(|submission| submission.order_id() == liquidation_order.order_id())
        .ok_or("liquidation submission evidence is missing")?
        .command()
        .idempotency_key()
        .to_owned();
    restored = LiveCashStockRuntimeV1::restore(pending_snapshot.clone())?;
    assert_eq!(restored.capture_snapshot()?, pending_snapshot);
    let restored_pending_plan = restored
        .liquidation_plans()
        .get("acct-liquidation")
        .ok_or("restored liquidation plan is missing")?;
    assert_eq!(restored_pending_plan.plan_id(), pending_plan.plan_id());
    assert_eq!(
        restored_pending_plan
            .pending_batch()
            .ok_or("restored liquidation pending batch is missing")?
            .batch_sequence(),
        pending_sequence
    );
    assert_eq!(
        restored
            .orders()
            .submission("acct-liquidation", &pending_order_key)
            .ok_or("restored liquidation submission is missing")?
            .order_id(),
        liquidation_order.order_id()
    );
    let position_before = restored.position_quantity("acct-liquidation", "equity:aaa")?;

    let mut invalid_tick = restored.clone();
    let invalid_day = invalid_tick.day_id();
    let invalid_consumed = invalid_tick
        .day_consumed()
        .get("equity:aaa")
        .copied()
        .unwrap_or(0);
    invalid_tick.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        60_000,
        59_000,
        61_000,
        invalid_day,
        invalid_tick.local_tick(),
        1,
        100,
        1_000,
        i64::try_from(invalid_consumed)?,
    )?])?;
    let invalid_result = invalid_tick.advance_tick(&LiveTickAdvanceCommandV1::new(
        "liquidation-invalid-tick".to_owned(),
    )?)?;
    assert!(invalid_result.receipt().fill_ids().is_empty());
    assert_eq!(
        invalid_tick.position_quantity("acct-liquidation", "equity:aaa")?,
        position_before
    );
    let cancelled = invalid_tick
        .orders()
        .snapshot()
        .orders()
        .iter()
        .find(|order| order.order_id() == liquidation_order.order_id())
        .ok_or("cancelled liquidation order is missing")?;
    assert_eq!(cancelled.status(), OrderStatus::Cancelled);
    let invalid_plan = invalid_tick
        .liquidation_plans()
        .get("acct-liquidation")
        .ok_or("risk-gated liquidation plan is missing")?;
    assert!(invalid_plan.status().is_active());
    assert!(invalid_plan.pending_batch().is_none());

    let fill_day = restored.day_id();
    let fill_consumed = restored
        .day_consumed()
        .get("equity:aaa")
        .copied()
        .unwrap_or(0);
    restored.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        next_price,
        next_price - 1_000,
        next_price + 1_000,
        fill_day,
        restored.local_tick(),
        1,
        100,
        1_000,
        i64::try_from(fill_consumed)?,
    )?])?;
    let fill = restored.advance_tick(&LiveTickAdvanceCommandV1::new(
        "liquidation-order-fill".to_owned(),
    )?)?;
    assert!(!fill.receipt().fill_ids().is_empty());
    let position_after = restored.position_quantity("acct-liquidation", "equity:aaa")?;
    assert!(position_after < position_before);
    assert!(
        position_after >= position_before.saturating_sub(position_before / 4),
        "liquidation batch sold more than the 25% cap"
    );
    let fill_id = fill
        .receipt()
        .fill_ids()
        .first()
        .ok_or("liquidation fill did not produce a fill id")?
        .clone();
    let after_fill_snapshot = restored.capture_snapshot()?;
    let after_fill_plan = after_fill_snapshot
        .liquidation_plans()
        .get("acct-liquidation")
        .ok_or("completed liquidation batch plan is missing")?;
    assert!(after_fill_plan.has_applied_fill(&fill_id));
    assert!(after_fill_plan.pending_batch().is_none());
    assert_eq!(after_fill_plan.next_batch_sequence(), pending_sequence + 1);
    let mut restored_after_fill = LiveCashStockRuntimeV1::restore(after_fill_snapshot.clone())?;
    assert_eq!(restored_after_fill.capture_snapshot()?, after_fill_snapshot);
    let replay = restored_after_fill.advance_tick(&LiveTickAdvanceCommandV1::new(
        "liquidation-order-fill".to_owned(),
    )?)?;
    assert!(replay.replayed());
    assert_eq!(restored_after_fill.capture_snapshot()?, after_fill_snapshot);
    Ok(())
}

#[test]
fn dividend_ledger_transactions_commit_through_the_atomic_runtime_owner(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-dividend";
    let mut runtime = runtime_with(
        vec![quote(
            "equity:core",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_minor_units(1_000_000),
            Vec::new(),
        )?],
        1,
        0,
        8,
    )?;
    let action = DividendActionV1::new(
        "dividend-runtime".to_owned(),
        "company-core".to_owned(),
        "equity:core".to_owned(),
        1,
        2,
        3,
        4,
        Money::from_minor_units(10),
    )?;
    let mut registry = DividendRegistryV1::empty();
    registry.announce(action)?;
    let (claim, _) = registry
        .record_claim("dividend-runtime", account_id, "equity:core", 100, 2)?
        .ok_or("runtime dividend claim was not created")?;
    let accrual = dividend_accrual_transaction(&claim, 2)?;
    assert_eq!(
        runtime.commit_dividend_transaction(accrual)?,
        CommitResult::Committed
    );
    let accrual_projection = runtime.ledger().account_projection(account_id);
    assert_eq!(
        accrual_projection
            .balance_of(AccountCode::DividendReceivable)
            .net_debit()?,
        Money::from_minor_units(1_000)
    );
    assert_eq!(
        accrual_projection
            .balance_of(AccountCode::DividendIncome)
            .credit(),
        Money::from_minor_units(1_000)
    );

    let payment = dividend_payment_transaction(&claim, Money::zero(), 4)?;
    assert_eq!(
        runtime.commit_dividend_transaction(payment.transaction().clone())?,
        CommitResult::Committed
    );
    assert_eq!(
        runtime
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::CashFree)
            .net_debit()?,
        Money::from_minor_units(1_000_000 + 1_000)
    );
    Ok(())
}

#[test]
fn dividend_payment_item_settlement_is_atomic_and_replay_safe(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-dividend-item-long";
    let mut runtime = dividend_runtime(account_id, 1_000_000)?;
    let (mut dividends, item, claim) = dividend_owner_and_item(account_id, 100, "long")?;
    let accrual = dividend_accrual_transaction(&claim, 4)?;
    runtime.commit_dividend_transaction(accrual)?;

    assert_eq!(
        runtime.settle_dividend_payment(&mut dividends, &item)?,
        CommitResult::Committed
    );
    assert_eq!(
        runtime.cash_balance(account_id)?,
        Money::from_minor_units(1_001_000)
    );
    let projection = runtime.ledger().account_projection(account_id);
    assert_eq!(
        projection
            .balance_of(AccountCode::DividendReceivable)
            .net_debit()?,
        Money::zero()
    );
    assert_eq!(
        dividends
            .payment_receipt(item.claim_id())
            .ok_or("long dividend receipt is missing")?
            .status(),
        DividendPaymentStatusV1::Paid
    );

    let runtime_hash = runtime.capture_snapshot()?.state_hash().to_owned();
    let dividend_hash = dividends.state_hash().to_owned();
    assert_eq!(
        runtime.settle_dividend_payment(&mut dividends, &item)?,
        CommitResult::Replayed
    );
    assert_eq!(runtime.capture_snapshot()?.state_hash(), runtime_hash);
    assert_eq!(dividends.state_hash(), dividend_hash);
    Ok(())
}

#[test]
fn short_dividend_payment_item_uses_cash_then_debt_and_closes_payable(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-dividend-item-short";
    let mut runtime = dividend_runtime(account_id, 250)?;
    let (mut dividends, item, claim) = dividend_owner_and_item(account_id, -40, "short")?;
    runtime.commit_dividend_transaction(dividend_accrual_transaction(&claim, 4)?)?;

    let result = runtime.settle_dividend_payment(&mut dividends, &item)?;
    assert_eq!(result, CommitResult::Committed);
    assert_eq!(runtime.cash_balance(account_id)?, Money::zero());
    let projection = runtime.ledger().account_projection(account_id);
    assert_eq!(
        projection
            .balance_of(AccountCode::DividendPayable)
            .credit()
            .checked_sub(projection.balance_of(AccountCode::DividendPayable).debit())?,
        Money::zero()
    );
    assert_eq!(
        projection.balance_of(AccountCode::Debt).credit(),
        Money::from_minor_units(150)
    );
    assert_eq!(
        dividends
            .payment_receipt(item.claim_id())
            .ok_or("short dividend receipt is missing")?
            .payment_amount(),
        item.remaining_amount()
    );
    Ok(())
}

#[test]
fn stale_or_partial_dividend_item_fails_without_mutating_either_owner(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-dividend-item-stale";
    let mut runtime = dividend_runtime(account_id, 1_000_000)?;
    let (mut dividends, stale_item, claim) = dividend_owner_and_item(account_id, 100, "stale")?;
    runtime.commit_dividend_transaction(dividend_accrual_transaction(&claim, 4)?)?;
    dividends.record_payment_result(
        stale_item.claim_id(),
        Some("partial-ledger-before-stale".to_owned()),
        DividendPaymentStatusV1::PartiallyPaid,
        Money::from_minor_units(100),
        4,
    )?;
    let runtime_before = runtime.capture_snapshot()?;
    let dividend_hash_before = dividends.state_hash().to_owned();

    assert!(runtime
        .settle_dividend_payment(&mut dividends, &stale_item)
        .is_err());
    assert_eq!(runtime.capture_snapshot()?, runtime_before);
    assert_eq!(dividends.state_hash(), dividend_hash_before);

    let current_item = dividends
        .prepare_payment_batch(stale_item.action_id())?
        .items()
        .first()
        .cloned()
        .ok_or("remaining partial item is missing")?;
    let plan =
        dividend_payment_item_transaction(&current_item, Money::from_minor_units(1_000_000), 15)?;
    let replay_plan =
        dividend_payment_item_transaction(&current_item, Money::from_minor_units(1_000_000), 15)?;
    assert_eq!(
        plan.transaction().transaction_id(),
        replay_plan.transaction().transaction_id()
    );
    assert_eq!(
        plan.transaction().idempotency_key(),
        replay_plan.transaction().idempotency_key()
    );
    let stale_plan =
        dividend_payment_item_transaction(&stale_item, Money::from_minor_units(1_000_000), 15)?;
    assert_ne!(
        plan.transaction().transaction_id(),
        stale_plan.transaction().transaction_id()
    );
    assert_eq!(plan.cash_paid(), current_item.remaining_amount());
    let debit = plan
        .transaction()
        .postings()
        .iter()
        .try_fold(Money::zero(), |sum, posting| {
            sum.checked_add(posting.debit_amount())
        })?;
    let credit = plan
        .transaction()
        .postings()
        .iter()
        .try_fold(Money::zero(), |sum, posting| {
            sum.checked_add(posting.credit_amount())
        })?;
    assert_eq!(debit, credit);
    assert!(plan.transaction().postings().iter().all(|posting| {
        posting.debit_amount().minor_units() > 0 || posting.credit_amount().minor_units() > 0
    }));
    assert_eq!(
        dividend_payment_item_transaction(&current_item, Money::from_minor_units(-1), 15,)
            .map_err(|error| error.code()),
        Err(DividendLedgerErrorCodeV1::InvalidItem)
    );
    Ok(())
}

#[test]
fn short_liquidation_submits_buy_to_cover_and_reduces_position(
) -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-short-liquidation";
    let instrument_id = "equity:aaa";
    let mut runtime = runtime_with(
        vec![quote(
            instrument_id,
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_minor_units(8_000_000),
            Vec::new(),
        )?],
        1,
        0,
        64,
    )?;
    let opened = runtime.submit_open_short(&market_order(
        account_id,
        instrument_id,
        OrderSide::Sell,
        50,
        0,
        "short-liquidation-open",
    )?)?;
    assert_eq!(opened.status(), OrderCommandStatus::Accepted);
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "short-liquidation-open-fill".to_owned(),
    )?)?;
    assert_eq!(
        runtime
            .short_position_books()
            .get(account_id)
            .ok_or("short liquidation book is missing")?
            .lots()
            .values()
            .map(|lot| lot.quantity().units())
            .sum::<i64>(),
        50
    );
    let second_open_tick = runtime.local_tick();
    let second_open_day = runtime.day_id();
    let second_open_consumed = runtime
        .day_consumed()
        .get(instrument_id)
        .copied()
        .unwrap_or(0);
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        100_000,
        99_000,
        101_000,
        second_open_day,
        second_open_tick,
        1,
        100,
        1_000,
        i64::try_from(second_open_consumed)?,
    )?])?;
    let second_open = runtime.submit_open_short(&market_order(
        account_id,
        instrument_id,
        OrderSide::Sell,
        50,
        second_open_tick,
        "short-liquidation-open-second-lot",
    )?)?;
    assert_eq!(
        second_open.status(),
        OrderCommandStatus::Accepted,
        "second short-open reason={:?}",
        second_open.reason_code()
    );
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "short-liquidation-open-second-lot-fill".to_owned(),
    )?)?;
    assert_eq!(
        runtime
            .short_position_books()
            .get(account_id)
            .ok_or("short liquidation book is missing")?
            .lots()
            .values()
            .map(|lot| lot.quantity().units())
            .sum::<i64>(),
        100
    );
    let mut liquidation_submission = None;
    let mut paused_probe_checked = false;
    for _ in 0_i64..32 {
        let current_tick = i64::try_from(runtime.tick())?;
        let price = 100_000 + current_tick * 3_000;
        let current_day = i64::try_from(runtime.day_id())?;
        let consumed = runtime
            .day_consumed()
            .get(instrument_id)
            .copied()
            .unwrap_or(0);
        runtime.set_quotes(vec![quote_with_consumed(
            instrument_id,
            price,
            price - 1_000,
            price + 1_000,
            u64::try_from(current_day)?,
            runtime.local_tick(),
            1,
            100,
            1_000,
            i64::try_from(consumed)?,
        )?])?;
        if current_tick == 2 {
            let risk = runtime.stock_risk_result(account_id)?;
            let snapshot = risk
                .snapshot()
                .ok_or("short risk snapshot is unavailable")?;
            assert_ne!(snapshot.status(), StockRiskStatusV1::NoExposure);
            assert_eq!(snapshot.positions().len(), 1);
            assert_eq!(snapshot.positions()[0].signed_units(), -100);
        }
        runtime
            .advance_tick(&LiveTickAdvanceCommandV1::new(format!(
                "short-liquidation-observe-{current_tick}"
            ))?)
            .map_err(|error| {
                format!("short liquidation observe tick {current_tick} failed: {error}")
            })?;
        if !paused_probe_checked {
            let pending = runtime
                .capture_snapshot()?
                .risk_confirmation_states()
                .get(account_id)
                .is_some_and(|state| state.valid_breach_ticks() == 1);
            if pending {
                let mut paused_probe = runtime.clone();
                let paused_tick = paused_probe.tick();
                let paused_day = paused_probe.day_id();
                let paused_consumed = paused_probe
                    .day_consumed()
                    .get(instrument_id)
                    .copied()
                    .unwrap_or(0);
                paused_probe.set_quotes(vec![quote_with_consumed(
                    instrument_id,
                    price * 2,
                    price * 2 - 1_000,
                    price * 2 + 1_000,
                    paused_day,
                    paused_tick,
                    1,
                    100,
                    1_000,
                    i64::try_from(paused_consumed)?,
                )?])?;
                paused_probe.advance_tick(&LiveTickAdvanceCommandV1::new(
                    "short-liquidation-paused-probe".to_owned(),
                )?)?;
                let paused_state = paused_probe
                    .capture_snapshot()?
                    .risk_confirmation_states()
                    .get(account_id)
                    .cloned();
                assert!(
                    paused_state.as_ref().is_none_or(|state| {
                        state.valid_breach_ticks() == 1 && !state.is_confirmed()
                    }),
                    "paused short quote advanced liquidation confirmation"
                );
                assert!(
                    paused_probe
                        .orders()
                        .snapshot()
                        .submissions()
                        .iter()
                        .all(|submission| {
                            !submission
                                .command()
                                .idempotency_key()
                                .starts_with("liquidation-order-")
                        }),
                    "paused short quote generated a liquidation order"
                );
                paused_probe_checked = true;
            }
        }
        liquidation_submission = runtime
            .orders()
            .snapshot()
            .submissions()
            .iter()
            .find(|submission| {
                submission.account_id() == account_id
                    && submission
                        .command()
                        .idempotency_key()
                        .starts_with("liquidation-order-")
            })
            .cloned();
        if liquidation_submission.is_some() {
            break;
        }
    }
    let submission = liquidation_submission.ok_or("short liquidation order was not submitted")?;
    let order = runtime
        .orders()
        .order(account_id, submission.order_id())
        .ok_or("short liquidation order is missing")?;
    assert_eq!(order.side(), OrderSide::Buy);
    let liquidation_order_id = order.order_id().to_owned();
    assert_eq!(
        runtime
            .orders()
            .reservation(
                order
                    .reservation_id()
                    .ok_or("short liquidation reservation is missing")?
            )
            .ok_or("short liquidation reservation is missing")?
            .kind(),
        ReservationKind::CloseShort
    );
    let pending_snapshot = runtime.capture_snapshot()?;
    let pending_plan = pending_snapshot
        .liquidation_plans()
        .get(account_id)
        .ok_or("persistent short liquidation plan is missing")?;
    let pending_sequence = pending_plan
        .pending_batch()
        .ok_or("persistent short liquidation pending batch is missing")?
        .batch_sequence();
    let pending_key = submission.command().idempotency_key().to_owned();
    let restored_pending = LiveCashStockRuntimeV1::restore(pending_snapshot.clone())?;
    assert_eq!(restored_pending.capture_snapshot()?, pending_snapshot);
    let restored_pending_plan = restored_pending
        .liquidation_plans()
        .get(account_id)
        .ok_or("restored short liquidation plan is missing")?;
    assert_eq!(restored_pending_plan.plan_id(), pending_plan.plan_id());
    assert_eq!(
        restored_pending_plan
            .pending_batch()
            .ok_or("restored short liquidation pending batch is missing")?
            .batch_sequence(),
        pending_sequence
    );
    assert_eq!(
        restored_pending
            .orders()
            .submission(account_id, &pending_key)
            .ok_or("restored short liquidation submission is missing")?
            .order_id(),
        liquidation_order_id
    );
    runtime = restored_pending;
    let before = runtime
        .short_position_books()
        .get(account_id)
        .ok_or("short position book is missing")?
        .lots()
        .values()
        .map(|lot| lot.quantity().units())
        .sum::<i64>();

    let current_tick = i64::try_from(runtime.tick())?;
    let price = 100_000 + current_tick * 3_000;
    let current_day = runtime.day_id();
    let consumed = runtime
        .day_consumed()
        .get(instrument_id)
        .copied()
        .unwrap_or(0);
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        price,
        price - 1_000,
        price + 1_000,
        current_day,
        runtime.local_tick(),
        1,
        100,
        1_000,
        i64::try_from(consumed)?,
    )?])?;
    let fill = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "short-liquidation-cover-fill".to_owned(),
    )?)?;
    assert!(!fill.receipt().fill_ids().is_empty());
    let after = runtime
        .short_position_books()
        .get(account_id)
        .map_or(0, |book| {
            book.lots().values().map(|lot| lot.quantity().units()).sum()
        });
    assert!(after < before);
    assert!(after >= before.saturating_sub(before / 4));
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &liquidation_order_id)
            .ok_or("filled short liquidation order is missing")?
            .status(),
        OrderStatus::Completed
    );
    let fill_id = fill
        .receipt()
        .fill_ids()
        .first()
        .ok_or("short liquidation fill did not produce a fill id")?
        .clone();
    let snapshot = runtime.capture_snapshot()?;
    let plan_after_fill = snapshot
        .liquidation_plans()
        .get(account_id)
        .ok_or("completed short liquidation batch plan is missing")?;
    assert!(plan_after_fill.has_applied_fill(&fill_id));
    assert!(plan_after_fill.pending_batch().is_none());
    assert_eq!(plan_after_fill.next_batch_sequence(), pending_sequence + 1);
    let mut restored = LiveCashStockRuntimeV1::restore(snapshot.clone())?;
    assert_eq!(restored.capture_snapshot()?, snapshot);
    assert_eq!(
        restored
            .short_position_books()
            .get(account_id)
            .map_or(0, |book| {
                book.lots().values().map(|lot| lot.quantity().units()).sum()
            }),
        after
    );
    let replay = restored.advance_tick(&LiveTickAdvanceCommandV1::new(
        "short-liquidation-cover-fill".to_owned(),
    )?)?;
    assert!(replay.replayed());
    assert_eq!(restored.capture_snapshot()?, snapshot);

    let mut second_submission = None;
    for offset in 0_u64..16 {
        let current_tick = runtime.tick();
        let current_local_tick = runtime.local_tick();
        let current_day = runtime.day_id();
        let price = 100_000 + i64::try_from(current_tick)? * 3_000;
        let consumed = runtime
            .day_consumed()
            .get(instrument_id)
            .copied()
            .unwrap_or(0);
        runtime.set_quotes(vec![quote_with_consumed(
            instrument_id,
            price,
            price - 1_000,
            price + 1_000,
            current_day,
            current_local_tick,
            1,
            100,
            1_000,
            i64::try_from(consumed)?,
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
            "short-liquidation-next-order-{offset}"
        ))?)?;
        second_submission = runtime
            .orders()
            .snapshot()
            .submissions()
            .iter()
            .find(|submission| {
                submission.account_id() == account_id
                    && submission
                        .command()
                        .idempotency_key()
                        .starts_with("liquidation-order-")
                    && submission.order_id() != liquidation_order_id
            })
            .cloned();
        if second_submission.is_some() {
            break;
        }
    }
    let second_submission =
        second_submission.ok_or("second short liquidation order was not submitted")?;
    assert_ne!(second_submission.order_id(), liquidation_order_id);
    let second_order_id = second_submission.order_id().to_owned();
    let second_current_tick = runtime.tick();
    let second_current_local_tick = runtime.local_tick();
    let second_current_day = runtime.day_id();
    let second_price = 100_000 + i64::try_from(second_current_tick)? * 3_000;
    let second_consumed = runtime
        .day_consumed()
        .get(instrument_id)
        .copied()
        .unwrap_or(0);
    runtime.set_quotes(vec![quote_with_consumed(
        instrument_id,
        second_price,
        second_price - 1_000,
        second_price + 1_000,
        second_current_day,
        second_current_local_tick,
        1,
        100,
        1_000,
        i64::try_from(second_consumed)?,
    )?])?;
    let second_fill = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "short-liquidation-second-order-fill".to_owned(),
    )?)?;
    assert!(!second_fill.receipt().fill_ids().is_empty());
    assert_eq!(
        runtime
            .orders()
            .order(account_id, &second_order_id)
            .ok_or("second short liquidation order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert!(
        runtime
            .short_position_books()
            .get(account_id)
            .map_or(0, |book| {
                book.lots().values().map(|lot| lot.quantity().units()).sum()
            })
            < after
    );
    Ok(())
}

#[test]
fn stock_risk_net_aggregates_long_and_short_positions() -> Result<(), Box<dyn std::error::Error>> {
    let account_id = "acct-mixed-risk";
    let mut runtime = runtime_with(
        vec![
            quote("equity:aaa", 100_000, 99_000, 101_000, 1, 0, 1, 100, 1_000)?,
            quote("equity:bbb", 100_000, 99_000, 101_000, 1, 0, 1, 100, 1_000)?,
        ],
        vec![LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_minor_units(6_000_000),
            vec![lot("mixed-long", "equity:bbb", 10, 100_000)?],
        )?],
        1,
        0,
        8,
    )?;
    runtime.submit_open_short(&market_order(
        account_id,
        "equity:aaa",
        OrderSide::Sell,
        10,
        0,
        "mixed-risk-open-short",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "mixed-risk-open-fill".to_owned(),
    )?)?;
    runtime.set_quotes(vec![
        quote_with_consumed(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            1,
            1,
            100,
            1_000,
            10,
        )?,
        quote_with_consumed(
            "equity:bbb",
            100_000,
            99_000,
            101_000,
            1,
            1,
            1,
            100,
            1_000,
            0,
        )?,
    ])?;
    let risk = runtime.stock_risk_result(account_id)?;
    let snapshot = risk
        .snapshot()
        .ok_or("mixed risk snapshot is unavailable")?;
    assert_eq!(snapshot.positions().len(), 2);
    assert_eq!(snapshot.positions()[0].instrument_id(), "equity:aaa");
    assert_eq!(snapshot.positions()[0].signed_units(), -10);
    assert_eq!(snapshot.positions()[1].instrument_id(), "equity:bbb");
    assert_eq!(snapshot.positions()[1].signed_units(), 10);
    assert!(snapshot.long_risk_value().minor_units() > 0);
    assert!(snapshot.short_risk_value().minor_units() > 0);
    Ok(())
}

#[test]
fn circuit_breaker_blocks_new_risk_allows_reduction_and_survives_restore(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-circuit".to_owned(),
            Money::from_minor_units(1_000_000),
            vec![lot("circuit-long", "equity:aaa", 10, 100_000)?],
        )?],
        1,
        0,
        3,
    )?;
    let replay_command = market_order(
        "acct-circuit",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "circuit-replay-before-pause",
    )?;
    assert_eq!(
        runtime.submit(&replay_command)?.status(),
        OrderCommandStatus::Accepted
    );
    let wrong_intent = runtime.submit_margin_long(&replay_command)?;
    assert_eq!(wrong_intent.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        wrong_intent.reason_code(),
        Some(OrderReasonCode::IdempotencyConflict)
    );
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "circuit-clock-1".to_owned(),
    )?)?;
    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        107_000,
        106_000,
        108_000,
        1,
        1,
        1,
        100,
        1_000,
        1,
    )?])?;
    assert_eq!(
        runtime
            .circuit_breaker_states()
            .get("equity:aaa")
            .and_then(|state| state.paused_until_tick()),
        Some(4)
    );
    let same_tick_error = runtime
        .set_quotes(vec![quote_with_consumed(
            "equity:aaa",
            108_000,
            107_000,
            109_000,
            1,
            1,
            1,
            100,
            1_000,
            1,
        )?])
        .err()
        .ok_or("same-tick changed quote unexpectedly succeeded")?;
    assert_eq!(
        same_tick_error.code(),
        LiveRuntimeErrorCode::InvalidMarketState
    );

    let buy = runtime.submit(&market_order(
        "acct-circuit",
        "equity:aaa",
        OrderSide::Buy,
        1,
        1,
        "circuit-blocked-buy",
    )?)?;
    assert_eq!(buy.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        buy.reason_code(),
        Some(OrderReasonCode::InstrumentSuspended)
    );
    let preview_error = runtime
        .preview(&market_order(
            "acct-circuit",
            "equity:aaa",
            OrderSide::Buy,
            1,
            1,
            "circuit-blocked-preview",
        )?)
        .err()
        .ok_or("blocked preview unexpectedly succeeded")?;
    assert_eq!(
        preview_error.code(),
        LiveRuntimeErrorCode::CircuitBreakerBlocked
    );
    assert_eq!(
        runtime.submit(&replay_command)?.status(),
        OrderCommandStatus::Replayed
    );
    let risk = runtime.stock_risk_result("acct-circuit")?;
    let snapshot = risk.snapshot().ok_or("risk snapshot is unavailable")?;
    assert_eq!(
        snapshot.positions()[0]
            .mark()
            .risk_exit_price()
            .map(Price::raw),
        Some(99_000)
    );

    let sell = runtime.submit(&market_order(
        "acct-circuit",
        "equity:aaa",
        OrderSide::Sell,
        11,
        1,
        "circuit-reduction-sell",
    )?)?;
    assert_eq!(sell.status(), OrderCommandStatus::Accepted);
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "circuit-reduction-fill".to_owned(),
    )?)?;
    assert_eq!(runtime.position_quantity("acct-circuit", "equity:aaa")?, 0);

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":11"));
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    let restored_consumed = restored
        .day_consumed()
        .get("equity:aaa")
        .copied()
        .unwrap_or(0);
    restored.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        107_000,
        106_000,
        108_000,
        1,
        restored.tick(),
        1,
        100,
        1_000,
        i64::try_from(restored_consumed)?,
    )?])?;
    let restored_buy = restored.submit(&market_order(
        "acct-circuit",
        "equity:aaa",
        OrderSide::Buy,
        1,
        restored.tick(),
        "circuit-restored-buy",
    )?)?;
    assert_eq!(
        restored_buy.reason_code(),
        Some(OrderReasonCode::InstrumentSuspended)
    );
    Ok(())
}

#[test]
fn paused_broken_quote_does_not_accumulate_liquidation_confirmation(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut runtime = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            "acct-broken-confirmation".to_owned(),
            Money::from_minor_units(6_000_000),
            Vec::new(),
        )?],
        1,
        0,
        3,
    )?;
    let submitted = runtime.submit_margin_long(&market_order(
        "acct-broken-confirmation",
        "equity:aaa",
        OrderSide::Buy,
        100,
        0,
        "broken-confirmation-buy",
    )?)?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "broken-confirmation-fill".to_owned(),
    )?)?;

    for tick in 1_u64..=3 {
        let day = 1 + tick / 3;
        let local_tick = tick % 3;
        runtime.set_quotes(vec![quote_with_consumed(
            "equity:aaa",
            30_000,
            29_000,
            31_000,
            day,
            local_tick,
            1,
            100,
            1_000,
            if tick <= 2 { 100 } else { 0 },
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
            "broken-confirmation-tick-{tick}"
        ))?)?;
        let state = runtime
            .capture_snapshot()?
            .risk_confirmation_states()
            .get("acct-broken-confirmation")
            .cloned();
        assert!(
            state.as_ref().is_none_or(|value| {
                value.valid_breach_ticks() == 0 && value.confirmed_tick().is_none()
            }),
            "paused tick {tick} accumulated confirmation"
        );
    }

    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        30_000,
        29_000,
        31_000,
        2,
        1,
        1,
        100,
        1_000,
        0,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "broken-confirmation-first-valid-tick".to_owned(),
    )?)?;
    let first = runtime.capture_snapshot()?;
    let state = first
        .risk_confirmation_states()
        .get("acct-broken-confirmation")
        .ok_or("first valid liquidation confirmation is missing")?;
    assert_eq!(state.valid_breach_ticks(), 1);
    assert_eq!(state.confirmed_tick(), None);

    runtime.set_quotes(vec![quote_with_consumed(
        "equity:aaa",
        30_000,
        29_000,
        31_000,
        2,
        2,
        1,
        100,
        1_000,
        0,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "broken-confirmation-second-valid-tick".to_owned(),
    )?)?;
    let second = runtime.capture_snapshot()?;
    let state = second
        .risk_confirmation_states()
        .get("acct-broken-confirmation")
        .ok_or("second valid liquidation confirmation is missing")?;
    assert_eq!(state.valid_breach_ticks(), 2);
    assert!(state.is_confirmed());
    Ok(())
}

#[test]
fn tampered_snapshot_is_rejected_by_cross_owner_closure() -> Result<(), Box<dyn std::error::Error>>
{
    let runtime_quotes = vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        0,
        1,
        100,
        1_000,
    )?];
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(runtime_quotes, vec![account], 1, 0, 4)?;
    runtime.submit(&market_order(
        "acct-player",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "tamper-buy",
    )?)?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new("tamper-tick".to_owned())?)?;
    let snapshot = runtime.capture_snapshot()?;
    let tampered = LiveCashStockSnapshotV1::new(
        snapshot.schema_version(),
        snapshot.generation_id(),
        snapshot.day_id(),
        snapshot.tick(),
        snapshot.ticks_per_day(),
        snapshot.max_active_orders(),
        snapshot.reservation_policy().clone(),
        snapshot.quotes().values().cloned().collect(),
        snapshot.account_ids().iter().cloned().collect(),
        snapshot.ledger().clone(),
        RuntimePositionSnapshotV1::new(BTreeMap::new())?,
        snapshot.orders().clone(),
        snapshot.tick_consumed().clone(),
        snapshot.day_consumed().clone(),
        snapshot.tick_receipts().values().cloned().collect(),
    )?;
    let failure = match LiveCashStockRuntimeV1::restore(tampered) {
        Ok(_) => return Err("tampered snapshot unexpectedly restored".into()),
        Err(failure) => failure,
    };
    assert!(matches!(
        failure.code(),
        LiveRuntimeErrorCode::SnapshotMismatch
            | LiveRuntimeErrorCode::OrderRejected
            | LiveRuntimeErrorCode::PositionRejected
    ));
    Ok(())
}

#[test]
fn tick_receipts_cannot_be_spliced_from_a_longer_runtime_history(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-player".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut short = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account.clone()],
        1,
        0,
        4,
    )?;
    short.advance_tick(&LiveTickAdvanceCommandV1::new("short-0".to_owned())?)?;

    let mut long = runtime_with(
        vec![quote(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        4,
    )?;
    long.advance_tick(&LiveTickAdvanceCommandV1::new("long-0".to_owned())?)?;
    long.set_quotes(vec![quote(
        "equity:aaa",
        100_000,
        99_000,
        101_000,
        1,
        1,
        1,
        100,
        1_000,
    )?])?;
    long.advance_tick(&LiveTickAdvanceCommandV1::new("long-1".to_owned())?)?;

    let short_snapshot = short.capture_snapshot()?;
    let long_snapshot = long.capture_snapshot()?;
    let tampered = LiveCashStockSnapshotV1::new(
        short_snapshot.schema_version(),
        short_snapshot.generation_id(),
        short_snapshot.day_id(),
        short_snapshot.tick(),
        short_snapshot.ticks_per_day(),
        short_snapshot.max_active_orders(),
        short_snapshot.reservation_policy().clone(),
        short_snapshot.quotes().values().cloned().collect(),
        short_snapshot.account_ids().iter().cloned().collect(),
        short_snapshot.ledger().clone(),
        short_snapshot.positions().clone(),
        short_snapshot.orders().clone(),
        short_snapshot.tick_consumed().clone(),
        short_snapshot.day_consumed().clone(),
        long_snapshot.tick_receipts().values().cloned().collect(),
    )?;
    let canonical_tampered = encode_live_cash_stock_snapshot(&tampered)?;
    assert_eq!(
        decode_live_cash_stock_snapshot(&canonical_tampered)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCanonicalJson)
    );
    assert_eq!(
        LiveCashStockRuntimeV1::restore(tampered)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::SnapshotMismatch)
    );
    Ok(())
}

#[test]
fn strict_initialize_config_builds_fresh_runtime_and_first_snapshot(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime = decode_live_cash_stock_initialize_json(LIVE_CONFIG_FIXTURE)?;
    assert_eq!(runtime.generation_id(), generation()?);
    assert_eq!(runtime.day_id(), 1);
    assert_eq!(runtime.tick(), 0);
    assert_eq!(runtime.quotes().len(), 2);
    assert_eq!(
        runtime.cash_balance("acct-alpha")?,
        Money::from_minor_units(20_000_000)
    );
    assert_eq!(runtime.position_quantity("acct-alpha", "equity:aaa")?, 7);
    let snapshot = runtime.capture_snapshot()?;
    let encoded = encode_live_cash_stock_snapshot(&snapshot)?;
    assert_eq!(
        LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?.capture_snapshot()?,
        snapshot
    );

    let unknown = LIVE_CONFIG_FIXTURE.replacen(
        "\"generation\":\"0000000001\"",
        "\"generation\":\"0000000001\",\"unknown\":1",
        1,
    );
    assert!(decode_live_cash_stock_initialize_json(&unknown).is_err());
    let bad_lot =
        LIVE_CONFIG_FIXTURE.replacen("\"signedQuantityUnits\":4", "\"signedQuantityUnits\":0", 1);
    assert!(decode_live_cash_stock_initialize_json(&bad_lot).is_err());
    let quotes = decode_live_quotes_array_json(LIVE_QUOTES_FIXTURE)?;
    assert_eq!(quotes.len(), 2);
    assert_eq!(
        quotes[0].snapshot_hash(),
        "83428ce20443608a2e70eb4bf8df70de1305477dcd0fef275e0369d77cef0db2"
    );
    runtime.preview(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "config-preview",
    )?)?;
    Ok(())
}

#[test]
fn complete_day_certifies_tick_median_and_round_trips_snapshot_v11(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-official-close".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(
        vec![quote(
            "equity:close",
            100_000,
            99_000,
            101_000,
            1,
            0,
            1,
            100,
            1_000,
        )?],
        vec![account],
        1,
        0,
        2,
    )?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "official-close-tick-0".to_owned(),
    )?)?;
    assert!(runtime
        .official_close_history()
        .history("equity:close", 1, 1)?
        .is_empty());

    runtime.set_quotes(vec![quote(
        "equity:close",
        140_000,
        139_000,
        141_000,
        1,
        1,
        1,
        100,
        1_000,
    )?])?;
    runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
        "official-close-tick-1".to_owned(),
    )?)?;

    let history = runtime
        .official_close_history()
        .history("equity:close", 1, 1)?;
    assert_eq!(history.len(), 1);
    assert_eq!(history[0].game_day(), 1);
    assert_eq!(history[0].official_close_raw(), 100_000);
    assert_eq!(history[0].eligible_observation_count(), 2);
    assert_eq!(history[0].captured_tick(), 1);

    let encoded = runtime.encode_canonical_snapshot()?;
    assert!(encoded.contains("\"canonical_encoding_version\":11"));
    assert!(encoded.contains("\"official_close_history\":{"));
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(
        restored
            .official_close_history()
            .history("equity:close", 1, 1)?,
        history
    );
    Ok(())
}

#[test]
fn canonical_snapshot_codec_round_trips_rich_runtime_and_golden(
) -> Result<(), Box<dyn std::error::Error>> {
    let runtime = rich_runtime()?;
    let snapshot = runtime.capture_snapshot()?;
    assert_eq!(snapshot.state_hash().len(), 64);
    let encoded = encode_live_cash_stock_snapshot(&snapshot)?;
    assert!(encoded.contains("\"canonical_encoding_version\":11"));
    assert!(encoded.contains("\"official_close_history\":{"));

    let decoded = decode_live_cash_stock_snapshot(&encoded)?;
    assert_eq!(decoded, snapshot);
    assert_eq!(encode_live_cash_stock_snapshot(&decoded)?, encoded);
    assert_eq!(
        LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?.capture_snapshot()?,
        snapshot
    );
    let restored_direct = LiveCashStockRuntimeV1::restore(decoded)?;
    assert_eq!(restored_direct.capture_snapshot()?, snapshot);
    let legacy_source = LIVE_SNAPSHOT_FIXTURE.trim_end_matches(['\r', '\n']);
    let legacy = decode_live_cash_stock_snapshot(legacy_source)?;
    let migrated = encode_live_cash_stock_snapshot(&legacy)?;
    assert_ne!(migrated, legacy_source);
    let migrated_round_trip = decode_live_cash_stock_snapshot(&migrated)?;
    assert_eq!(migrated_round_trip, legacy);
    Ok(())
}

#[test]
fn canonical_snapshot_codec_rejects_noncanonical_and_field_tampering(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = rich_runtime()?.capture_snapshot()?;
    let encoded = encode_live_cash_stock_snapshot(&snapshot)?;
    let cases = [
        format!(" {encoded}"),
        encoded.replacen('{', "{\"unknown\":1,", 1),
        encoded.replacen('{', "{\"schema_version\":1,", 1),
        encoded.replacen(
            "\"schema_version\":1,\"canonical_encoding_version\":1",
            "\"schema_version\":2,\"canonical_encoding_version\":1",
            1,
        ),
        encoded.replacen(
            "\"schema_version\":1,\"canonical_encoding_version\":1",
            "\"schema_version\":1,\"canonical_encoding_version\":2",
            1,
        ),
        encoded.replace("\"ticks_per_day\":2,", ""),
        encoded.replace("\"day_id\":2,", "\"day_id\":18446744073709551616,"),
    ];
    for source in cases {
        let failure = match decode_live_cash_stock_snapshot(&source) {
            Ok(_) => return Err("tampered canonical snapshot unexpectedly decoded".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), LiveRuntimeErrorCode::InvalidCanonicalJson);
    }

    let mut value: serde_json::Value = serde_json::from_str(&encoded)?;
    let hash = value
        .get("state_hash")
        .and_then(serde_json::Value::as_str)
        .ok_or("state_hash is missing")?;
    let mut changed = hash.to_owned();
    let replacement = if changed.starts_with('0') { "1" } else { "0" };
    changed.replace_range(0..1, replacement);
    value["state_hash"] = serde_json::Value::String(changed);
    let hash_tampered = serde_json::to_string(&value)?;
    assert_eq!(
        decode_live_cash_stock_snapshot(&hash_tampered)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCanonicalJson)
    );

    let v4_empty = encoded.replacen(
        "\"canonical_encoding_version\":1",
        "\"canonical_encoding_version\":4",
        1,
    );
    assert_eq!(
        decode_live_cash_stock_snapshot(&v4_empty)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCanonicalJson)
    );

    let closure_tampered = LiveCashStockSnapshotV1::new(
        snapshot.schema_version(),
        snapshot.generation_id(),
        snapshot.day_id(),
        snapshot.tick(),
        snapshot.ticks_per_day(),
        snapshot.max_active_orders(),
        snapshot.reservation_policy().clone(),
        snapshot.quotes().values().cloned().collect(),
        snapshot.account_ids().iter().cloned().collect(),
        snapshot.ledger().clone(),
        RuntimePositionSnapshotV1::new(BTreeMap::new())?,
        snapshot.orders().clone(),
        snapshot.tick_consumed().clone(),
        snapshot.day_consumed().clone(),
        snapshot.tick_receipts().values().cloned().collect(),
    )?;
    let closure_source = encode_live_cash_stock_snapshot(&closure_tampered)?;
    assert_eq!(
        decode_live_cash_stock_snapshot(&closure_source)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCanonicalJson)
    );
    Ok(())
}

#[test]
fn canonical_snapshot_codec_rejects_more_than_96_mib() {
    let oversized = " ".repeat(96 * 1024 * 1024 + 1);
    assert_eq!(
        decode_live_cash_stock_snapshot(&oversized)
            .err()
            .map(|error| error.code()),
        Some(LiveRuntimeErrorCode::InvalidCanonicalJson)
    );
}

#[test]
#[allow(clippy::vec_init_then_push)]
fn canonical_snapshot_codec_rejects_cross_domain_splices_with_recomputed_root_hash(
) -> Result<(), Box<dyn std::error::Error>> {
    let left = rich_runtime()?.capture_snapshot()?;
    let mut right_runtime = randomized_runtime()?;
    right_runtime.submit(&market_order(
        "acct-alpha",
        "equity:aaa",
        OrderSide::Buy,
        1,
        0,
        "splice-right-buy",
    )?)?;
    let right = right_runtime.capture_snapshot()?;
    let mut future_quotes = left.quotes().clone();
    future_quotes.insert(
        "equity:aaa".to_owned(),
        quote_with_consumed(
            "equity:aaa",
            100_000,
            99_000,
            101_000,
            left.day_id().checked_add(1).ok_or("future day overflow")?,
            0,
            1,
            100,
            1_000,
            0,
        )?,
    );
    let mut variants = Vec::new();
    variants.push(LiveCashStockSnapshotV1::new(
        left.schema_version(),
        left.generation_id(),
        left.day_id(),
        left.tick(),
        left.ticks_per_day(),
        left.max_active_orders(),
        left.reservation_policy().clone(),
        left.quotes().values().cloned().collect(),
        left.account_ids().iter().cloned().collect(),
        right.ledger().clone(),
        left.positions().clone(),
        left.orders().clone(),
        left.tick_consumed().clone(),
        left.day_consumed().clone(),
        left.tick_receipts().values().cloned().collect(),
    )?);
    variants.push(LiveCashStockSnapshotV1::new(
        left.schema_version(),
        left.generation_id(),
        left.day_id(),
        left.tick(),
        left.ticks_per_day(),
        left.max_active_orders(),
        left.reservation_policy().clone(),
        left.quotes().values().cloned().collect(),
        left.account_ids().iter().cloned().collect(),
        left.ledger().clone(),
        right.positions().clone(),
        left.orders().clone(),
        left.tick_consumed().clone(),
        left.day_consumed().clone(),
        left.tick_receipts().values().cloned().collect(),
    )?);
    variants.push(LiveCashStockSnapshotV1::new(
        left.schema_version(),
        left.generation_id(),
        left.day_id(),
        left.tick(),
        left.ticks_per_day(),
        left.max_active_orders(),
        left.reservation_policy().clone(),
        left.quotes().values().cloned().collect(),
        left.account_ids().iter().cloned().collect(),
        left.ledger().clone(),
        left.positions().clone(),
        right.orders().clone(),
        left.tick_consumed().clone(),
        left.day_consumed().clone(),
        left.tick_receipts().values().cloned().collect(),
    )?);
    variants.push(LiveCashStockSnapshotV1::new(
        left.schema_version(),
        left.generation_id(),
        left.day_id(),
        left.tick(),
        left.ticks_per_day(),
        left.max_active_orders(),
        left.reservation_policy().clone(),
        future_quotes.values().cloned().collect(),
        left.account_ids().iter().cloned().collect(),
        left.ledger().clone(),
        left.positions().clone(),
        left.orders().clone(),
        left.tick_consumed().clone(),
        left.day_consumed().clone(),
        left.tick_receipts().values().cloned().collect(),
    )?);
    for (index, variant) in variants.into_iter().enumerate() {
        let source = encode_live_cash_stock_snapshot(&variant)?;
        let failure = decode_live_cash_stock_snapshot(&source)
            .err()
            .map(|error| error.code());
        assert_eq!(
            failure,
            Some(LiveRuntimeErrorCode::InvalidCanonicalJson),
            "splice variant {index} unexpectedly decoded"
        );
    }
    Ok(())
}

#[test]
fn deterministic_random_live_command_replay_preserves_all_invariants(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut preview_actions = 0_usize;
    let mut submit_actions = 0_usize;
    let mut cancel_actions = 0_usize;
    let mut quote_actions = 0_usize;
    let mut advance_actions = 0_usize;
    let mut observed_fill_ids = BTreeSet::new();
    for seed in [3_u64, 17, 41, 97] {
        let mut rng = SmallRng(seed);
        let mut runtime = randomized_runtime()?;
        let mut quotes_current = true;
        let mut last_submit = None;
        let mut last_cancel = None;
        let mut last_tick = None;
        for step in 0..60 {
            if !quotes_current {
                install_current_quotes(&mut runtime, &mut rng, step)?;
                quote_actions = quote_actions.checked_add(1).ok_or("quote count overflow")?;
                quotes_current = true;
            }
            let before = runtime.capture_snapshot()?;
            match rng.index(7) {
                0 => {
                    preview_actions = preview_actions
                        .checked_add(1)
                        .ok_or("preview count overflow")?;
                    let command = random_order_command(&runtime, &mut rng, seed, step, "preview")?;
                    let _ = runtime.preview(&command).map_err(|error| error.code());
                }
                1 => {
                    submit_actions = submit_actions
                        .checked_add(1)
                        .ok_or("submit count overflow")?;
                    let command = random_order_command(&runtime, &mut rng, seed, step, "submit")?;
                    let result = runtime.submit(&command);
                    if result.is_err()
                        || result
                            .as_ref()
                            .is_ok_and(|value| value.status() == OrderCommandStatus::Rejected)
                    {
                        assert_eq!(runtime.capture_snapshot()?, before);
                    }
                    last_submit = Some(command);
                }
                2 => {
                    let command = random_cancel_command(&runtime, &mut rng, seed, step)?;
                    if let Some(command) = command {
                        cancel_actions = cancel_actions
                            .checked_add(1)
                            .ok_or("cancel count overflow")?;
                        let result = runtime.cancel(&command);
                        if result.is_err()
                            || result
                                .as_ref()
                                .is_ok_and(|value| value.status() == OrderCommandStatus::Rejected)
                        {
                            assert_eq!(runtime.capture_snapshot()?, before);
                        }
                        last_cancel = Some(command);
                    }
                }
                3 => {
                    if !quotes_current {
                        install_current_quotes(&mut runtime, &mut rng, step)?;
                        quote_actions =
                            quote_actions.checked_add(1).ok_or("quote count overflow")?;
                        quotes_current = true;
                    }
                }
                4 => {
                    advance_actions = advance_actions
                        .checked_add(1)
                        .ok_or("advance count overflow")?;
                    let command =
                        LiveTickAdvanceCommandV1::new(format!("rnd-advance-{seed}-{step}"))?;
                    if runtime.advance_tick(&command).is_ok() {
                        quotes_current = false;
                    } else {
                        assert_eq!(runtime.capture_snapshot()?, before);
                    }
                    last_tick = Some(command);
                }
                5 => {
                    if let Some(command) = last_submit.as_ref() {
                        let _ = runtime.submit(command).map_err(|error| error.code());
                    }
                }
                6 => {
                    if let Some(command) = last_cancel.as_ref() {
                        let _ = runtime.cancel(command).map_err(|error| error.code());
                    } else if let Some(command) = last_tick.as_ref() {
                        let _ = runtime.advance_tick(command).map_err(|error| error.code());
                    }
                }
                _ => return Err("random action index is invalid".into()),
            }
            let observed = runtime.capture_snapshot()?;
            observed_fill_ids.extend(
                observed
                    .orders()
                    .fills()
                    .iter()
                    .map(|fill| fill.command().fill_id().to_owned()),
            );
            assert_runtime_invariants(&runtime, &mut rng, seed, step)?;
        }
    }
    assert!(preview_actions > 0);
    assert!(submit_actions > 0);
    assert!(cancel_actions > 0);
    assert!(quote_actions > 0);
    assert!(advance_actions > 0);
    assert!(!observed_fill_ids.is_empty());
    Ok(())
}

fn year_instruments() -> Vec<String> {
    (0..100)
        .map(|index| format!("equity:year-{index:03}"))
        .chain(std::iter::once("index:pxci".to_owned()))
        .collect()
}

fn year_quotes(
    instruments: &[String],
    day_id: u64,
    tick: u64,
) -> Result<Vec<LiquiditySnapshot>, Box<dyn std::error::Error>> {
    instruments
        .iter()
        .enumerate()
        .map(|(index, instrument_id)| {
            let index = u64::try_from(index).map_err(|error| error.to_string())?;
            let day_component = day_id.checked_mul(13).ok_or("year day price overflow")?;
            let tick_component = tick.checked_mul(7).ok_or("year tick price overflow")?;
            let index_component = index.checked_mul(11).ok_or("year index price overflow")?;
            let variation = day_component
                .checked_add(tick_component)
                .and_then(|value| value.checked_add(index_component))
                .and_then(|value| value.checked_rem(1_000))
                .ok_or("year variation overflow")?;
            let base = 100_000_u64
                .checked_add(
                    index_component
                        .checked_mul(100)
                        .ok_or("year base overflow")?,
                )
                .ok_or("year base overflow")?;
            let clean = base.checked_add(variation).ok_or("year clean overflow")?;
            let bid = clean.checked_sub(100).ok_or("year bid underflow")?;
            let ask = clean.checked_add(100).ok_or("year ask overflow")?;
            quote(
                instrument_id,
                i64::try_from(clean)?,
                i64::try_from(bid)?,
                i64::try_from(ask)?,
                day_id,
                tick,
                1,
                1_000,
                12_000,
            )
        })
        .collect()
}

fn replay_year() -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    let instruments = year_instruments();
    let account = LiveAccountBootstrapV1::new(
        "acct-year".to_owned(),
        Money::from_minor_units(10_000_000),
        Vec::new(),
    )?;
    let mut runtime = runtime_with(year_quotes(&instruments, 1, 0)?, vec![account], 1, 0, 12)?;
    for global_tick in 0_u64..(365 * 12) {
        let day = global_tick
            .checked_div(12)
            .and_then(|value| value.checked_add(1))
            .ok_or("year day overflow")?;
        // 报价 fence 使用每个游戏日内从零开始的局部 tick，不能直接写入全局 tick。
        let local_tick = global_tick
            .checked_rem(12)
            .ok_or("year local tick overflow")?;
        runtime.set_quotes(year_quotes(&instruments, day, local_tick)?)?;
        let result = runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
            "year-{global_tick}"
        ))?)?;
        assert!(result.receipt().fill_ids().is_empty());
        let expected_tick = global_tick.checked_add(1).ok_or("year tick overflow")?;
        let expected_day = expected_tick
            .checked_div(12)
            .and_then(|value| value.checked_add(1))
            .ok_or("year day overflow")?;
        assert_eq!(runtime.tick(), expected_tick);
        assert_eq!(runtime.day_id(), expected_day);
    }
    assert_eq!(runtime.day_id(), 366);
    assert_eq!(runtime.tick(), 365 * 12);
    let snapshot = runtime.capture_snapshot()?;
    let encoded = encode_live_cash_stock_snapshot(&snapshot)?;
    let restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    assert_eq!(restored.capture_snapshot()?, snapshot);
    Ok(runtime)
}

#[test]
#[ignore = "365-day Rust authority performance gate; run explicitly for migration acceptance"]
fn rust_authority_replays_hundred_stocks_and_index_for_365_days_deterministically(
) -> Result<(), Box<dyn std::error::Error>> {
    let first = replay_year()?;
    let second = replay_year()?;
    assert_eq!(
        first.capture_snapshot()?.state_hash(),
        second.capture_snapshot()?.state_hash()
    );
    Ok(())
}

fn dividend_runtime(
    account_id: &str,
    cash: i64,
) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    runtime_with(
        vec![quote(
            "equity:core",
            100_000,
            99_000,
            101_000,
            1,
            4,
            1,
            100,
            1_000,
        )?],
        vec![LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_minor_units(cash),
            Vec::new(),
        )?],
        1,
        4,
        8,
    )
}

fn dividend_owner_and_item(
    account_id: &str,
    signed_units: i64,
    suffix: &str,
) -> Result<
    (
        DividendRuntimeOwnerV1,
        DividendPaymentItemV1,
        DividendClaimV1,
    ),
    Box<dyn std::error::Error>,
> {
    let action_id = format!("dividend-item-{suffix}");
    let action = DividendActionV1::new(
        action_id.clone(),
        "company-dividend-item".to_owned(),
        "equity:core".to_owned(),
        1,
        2,
        3,
        4,
        Money::from_minor_units(10),
    )?;
    let mut owner = DividendRuntimeOwnerV1::new(format!("dividend-runtime-{suffix}"))?;
    owner.register_action(action)?;
    owner.advance_to(2)?;
    let mut positions: DividendPositionSnapshotV1 = BTreeMap::new();
    let mut accounts = BTreeMap::new();
    accounts.insert(account_id.to_owned(), signed_units);
    positions.insert("equity:core".to_owned(), accounts);
    let frozen = owner.freeze_record_day(&action_id, 2, &positions)?;
    owner.advance_to(4)?;
    let item = owner
        .prepare_payment_batch(&action_id)?
        .items()
        .first()
        .cloned()
        .ok_or("dividend payment item is missing")?;
    let claim = frozen
        .claims()
        .first()
        .cloned()
        .ok_or("dividend claim is missing")?;
    Ok((owner, item, claim))
}
