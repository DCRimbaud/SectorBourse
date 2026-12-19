/*
 * 测试职责：覆盖现金交易 preview、submit、cancel、tick 与失败传播。
 * 关键不变量：订单与 fill 共享屏障，报价缺失或跨 owner 失败不得发布半成交。
 */
package org.sectorbourse.application.trading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashMarketQuotePort;
import org.sectorbourse.contracts.order.CashMarketQuoteV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** Stage 3A 现金订单切片的端到端应用测试。 */
class CashTradingApplicationServiceTest {
  @Test
  void fullMarketBuyCreatesPositionAndConsumesCashReservation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 100L, "buy-full", 1L))
            .orderView()
            .get()
            .order();

    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 100L, 100L, 1L, "buy-full"));

    assertEquals(OrderCommandStatusV1.UPDATED, result.status());
    OrderV2 completed = result.orderView().get().order();
    assertEquals(OrderStatus.COMPLETED, completed.status());
    assertEquals(0L, completed.remainingQuantity().units());
    assertEquals(
        1,
        result.orderView().get().reservation().get().state() == ReservationState.CONSUMED ? 1 : 0);
    assertEquals(1, fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID).size());
    PositionLotV1 lot = fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID).get(0);
    assertEquals(100L, lot.signedQuantity());
    assertEquals(
        Money.ofCredits(9000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
    assertEquals(
        Money.ofCredits(1000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).positionValue());
    assertEquals(3, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void partialFillWithPartialCancelReleasesUnusedReservationAndCancelsRemainder() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 100L, "buy-partial", 1L))
            .orderView()
            .get()
            .order();

    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 40L, 100L, 1L, "buy-partial"));

    OrderV2 partial = result.orderView().get().order();
    assertEquals(OrderStatus.PARTIALLY_FILLED_CANCELLED, partial.status());
    assertEquals(60L, partial.remainingQuantity().units());
    assertEquals(
        40L,
        fixture
            .accountReadModel
            .positions(CashOrderTestFixture.ACCOUNT_ID)
            .get(0)
            .signedQuantity());
    assertEquals(
        Money.ofCredits(9600L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
    assertEquals(
        Money.zero(),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).orderReserved());
  }

  @Test
  void dayOrderExpiresAtFinalTickWhenNoLiquidityExecutes() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.MARKET,
                    OrderSide.BUY,
                    10L,
                    null,
                    null,
                    null,
                    TimeInForce.DAY,
                    "day-expire",
                    1L))
            .orderView()
            .get()
            .order();

    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order, 2L, ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY, 0L, 100L, 1L, "day-expire"));

    assertEquals(OrderCommandStatusV1.EXPIRED, result.status());
    assertEquals(OrderStatus.EXPIRED, result.orderView().get().order().status());
    assertEquals(
        Money.ofCredits(10000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
    assertEquals(3, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void dayFinalTickExpiresSuspendedAndMissingQuoteOrdersBeforeOtherBranches() {
    CashOrderTestFixture suspendedFixture = new CashOrderTestFixture();
    suspendedFixture.seedCash(10000L);
    OrderV2 suspendedOrder =
        suspendedFixture
            .application
            .submit(
                suspendedFixture.command(
                    OrderType.MARKET,
                    OrderSide.BUY,
                    10L,
                    null,
                    null,
                    null,
                    TimeInForce.DAY,
                    "final-suspend",
                    1L))
            .orderView()
            .get()
            .order();
    suspendedFixture.quotes.set(
        InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 100000L, 100000L);

    OrderResultV1 suspendedExpiry =
        suspendedFixture.application.processTick(
            suspendedFixture.tick(
                suspendedOrder,
                2L,
                ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
                10L,
                10L,
                1L,
                "final-suspend"));
    assertEquals(OrderStatus.EXPIRED, suspendedExpiry.orderView().get().order().status());
    assertEquals(
        ReservationState.RELEASED, suspendedExpiry.orderView().get().reservation().get().state());

    CashOrderTestFixture missingFixture = new CashOrderTestFixture();
    missingFixture.seedCash(10000L);
    OrderV2 missingOrder =
        missingFixture
            .application
            .submit(
                missingFixture.command(
                    OrderType.MARKET,
                    OrderSide.BUY,
                    10L,
                    null,
                    null,
                    null,
                    TimeInForce.DAY,
                    "final-missing",
                    1L))
            .orderView()
            .get()
            .order();
    CashTradingApplicationService missingQuoteApplication =
        new CashTradingApplicationService(
            missingFixture.barrier,
            missingFixture.orders,
            new MissingQuotePort(),
            new org.sectorbourse.modules.execution.ExecutionProjectionPlanner());

    OrderResultV1 missingExpiry =
        missingQuoteApplication.processTick(
            missingFixture.tick(
                missingOrder,
                2L,
                ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
                10L,
                10L,
                1L,
                "final-missing"));
    assertEquals(OrderStatus.EXPIRED, missingExpiry.orderView().get().order().status());
  }

  @Test
  void partialDayFillExpiresRemainderAtFinalTick() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.MARKET,
                    OrderSide.BUY,
                    100L,
                    null,
                    null,
                    null,
                    TimeInForce.DAY,
                    "day-partial",
                    1L))
            .orderView()
            .get()
            .order();

    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order,
                2L,
                ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
                40L,
                100L,
                1L,
                "day-partial"));

    assertEquals(OrderStatus.EXPIRED, result.orderView().get().order().status());
    assertEquals(60L, result.orderView().get().order().remainingQuantity().units());
    assertEquals(ReservationState.RELEASED, result.orderView().get().reservation().get().state());
  }

  @Test
  void gtcOrderWithZeroBudgetRemainsActiveWithinDay() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "gtc-stall", 1L))
            .orderView()
            .get()
            .order();

    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 0L, 100L, 1L, "gtc-stall"));

    assertEquals(OrderStatus.ACTIVE, result.orderView().get().order().status());
    assertEquals(OrderReasonCode.LIQUIDITY_STALL, result.reasonCode().get());
    assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void limitProtectionAndBasicStopPendingTriggerAreSeparateStates() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLot("stop-lot", 10L, 100000L);
    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 100000L, 101000L);
    OrderV2 limit =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.LIMIT,
                    OrderSide.BUY,
                    10L,
                    Price.ofRaw(100000L),
                    null,
                    null,
                    TimeInForce.GTC,
                    "limit-wait",
                    1L))
            .orderView()
            .get()
            .order();
    OrderResultV1 limitResult =
        fixture.application.processTick(
            fixture.tick(
                limit, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "limit-wait"));
    assertEquals(OrderStatus.PENDING_PROTECTION, limitResult.orderView().get().order().status());

    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 100000L, 100000L);
    OrderV2 stop =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.BASIC_STOP,
                    OrderSide.SELL,
                    1L,
                    null,
                    Price.ofRaw(90000L),
                    RateBps.ofMinorUnits(1000000L),
                    TimeInForce.GTC,
                    "stop-wait",
                    1L))
            .orderView()
            .get()
            .order();
    OrderResultV1 stopResult =
        fixture.application.processTick(
            fixture.tick(stop, 3L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "stop-wait"));
    assertEquals(OrderStatus.PENDING_TRIGGER, stopResult.orderView().get().order().status());
  }

  @Test
  void triggeredBasicStopBecomesActiveAndFillsWithoutCollapsingEventHistory() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLot("trigger-lot", 10L, 100000L);
    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 92000L, 92000L);
    OrderV2 stop =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.BASIC_STOP,
                    OrderSide.SELL,
                    5L,
                    null,
                    Price.ofRaw(91000L),
                    RateBps.ofMinorUnits(3000000L),
                    TimeInForce.GTC,
                    "stop-trigger",
                    1L))
            .orderView()
            .get()
            .order();
    assertEquals(OrderStatus.PENDING_TRIGGER, stop.status());

    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 90000L, 90000L);
    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                stop, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "stop-trigger"));

    assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
    assertTrue(
        result.orderView().get().events().stream()
            .anyMatch(event -> event.toStatus() == OrderStatus.ACTIVE));
    assertTrue(
        result.orderView().get().events().stream()
            .anyMatch(event -> event.toStatus() == OrderStatus.COMPLETED));
    assertEquals(
        5L,
        fixture
            .accountReadModel
            .positions(CashOrderTestFixture.ACCOUNT_ID)
            .get(0)
            .signedQuantity());
  }

  @Test
  void previewShowsReservationWithoutLedgerOrOrderMutation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command = fixture.marketCommand(OrderSide.BUY, 10L, "preview", 1L);

    org.sectorbourse.contracts.order.OrderPreviewV1 preview = fixture.application.preview(command);

    assertTrue(preview.available());
    assertTrue(preview.reservation().isPresent());
    assertEquals(1, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertTrue(fixture.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).isEmpty());
  }

  @Test
  void directFillExecutionCannotBypassLimitPriceOrCommittedSnapshot() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLot("limit-sell-lot", 10L, 100000L);
    OrderV2 order =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.LIMIT,
                    OrderSide.SELL,
                    10L,
                    Price.ofRaw(100000L),
                    null,
                    null,
                    TimeInForce.GTC,
                    "limit-abuse",
                    1L))
            .orderView()
            .get()
            .order();
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);
    List<PositionLotV1> lotsBefore =
        fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID);
    fixture.prepareMarketTick(2L);
    org.sectorbourse.contracts.order.CashMarketQuoteV1 quote =
        fixture.quotes.quote(order.instrumentId(), 2L);
    ReservationV1 reservation =
        fixture.orders.read(order.accountId(), order.orderId()).get().reservation().get();
    FillProposalV1 malicious =
        new FillProposalV1(
            "malicious-proposal",
            order.orderId(),
            CashOrderTestFixture.GENERATION_ID,
            2L,
            org.sectorbourse.contracts.market.Quantity.ofUnits(10L),
            Price.ofRaw(100000L),
            Price.ofRaw(50000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            null,
            CashOrderTestFixture.repeat('a'),
            CashOrderTestFixture.repeat('b'));
    CashFillExecutionCommandV1 command =
        new CashFillExecutionCommandV1(
            order.accountId(),
            order.orderId(),
            order.version(),
            CashOrderTestFixture.GENERATION_ID,
            fixture.ledger.snapshot(order.accountId()).transactionCount(),
            malicious,
            2L,
            "malicious-tx",
            "malicious-idem",
            "malicious-fill",
            reservation.riskPolicyId(),
            reservation.riskPolicyHash(),
            CashOrderTestFixture.repeat('b'),
            false);

    org.sectorbourse.contracts.order.CashFillExecutionResultV1 result =
        fixture.orders.executePlannedFill(command, quote);

    assertEquals(
        org.sectorbourse.contracts.order.CashFillExecutionStatusV1.REJECTED, result.status());
    assertEquals(OrderStatus.ACTIVE, fixture.order(order.orderId()).status());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));
    assertEquals(lotsBefore, fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID));
  }

  @Test
  void exactFillReplayRequiresCommittedLedgerOrderAndLotEvidence() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "fill-replay", 1L))
            .orderView()
            .get()
            .order();
    fixture.prepareMarketTick(2L);
    org.sectorbourse.contracts.order.CashMarketQuoteV1 quote =
        fixture.quotes.quote(order.instrumentId(), 2L);
    FillProposalV1 proposal =
        new FillProposalV1(
            "fill-replay-proposal",
            order.orderId(),
            order.generationId(),
            2L,
            org.sectorbourse.contracts.market.Quantity.ofUnits(10L),
            quote.referencePrice(),
            quote.executablePrice(),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            null,
            CashOrderTestFixture.repeat('a'),
            quote.marketBaseSnapshotHash());
    ReservationV1 reservation =
        fixture.orders.read(order.accountId(), order.orderId()).get().reservation().get();
    CashFillExecutionCommandV1 command =
        new CashFillExecutionCommandV1(
            order.accountId(),
            order.orderId(),
            order.version(),
            order.generationId(),
            fixture.ledger.snapshot(order.accountId()).transactionCount(),
            proposal,
            2L,
            "replay-tx",
            "replay-idem",
            "replay-fill",
            reservation.riskPolicyId(),
            reservation.riskPolicyHash(),
            quote.marketBaseSnapshotHash(),
            false);

    org.sectorbourse.contracts.order.CashFillExecutionResultV1 first =
        fixture.orders.executePlannedFill(command, quote);
    int transactionCount =
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount();
    org.sectorbourse.contracts.order.CashFillExecutionResultV1 replay =
        fixture.orders.executePlannedFill(command, quote);

    assertEquals(
        org.sectorbourse.contracts.order.CashFillExecutionStatusV1.COMMITTED, first.status());
    assertEquals(
        org.sectorbourse.contracts.order.CashFillExecutionStatusV1.REPLAYED, replay.status());
    assertEquals(
        transactionCount,
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void suspendedInstrumentMovesToSuspendedWithoutReleasingReservationAndStillAllowsCancel() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "suspended", 1L))
            .orderView()
            .get()
            .order();
    fixture.quotes.set(InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 100000L, 100000L);

    OrderResultV1 rejected =
        fixture.application.processTick(
            fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "suspended"));
    assertEquals(OrderReasonCode.INSTRUMENT_SUSPENDED, rejected.reasonCode().get());
    assertEquals(OrderStatus.SUSPENDED, fixture.order(order.orderId()).status());
    assertEquals(
        order.reservationId().get(),
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
            .get()
            .reservation()
            .get()
            .reservationId());

    OrderV2 suspended = fixture.order(order.orderId());
    OrderResultV1 cancelled =
        fixture.application.cancel(
            fixture.cancel(
                suspended,
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                2L,
                "suspended-cancel"));
    assertEquals(OrderStatus.CANCELLED, cancelled.orderView().get().order().status());
  }

  @Test
  void delistPendingCancelsAllActiveOrdersAndReleasesReservations() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 first =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "delist-1", 1L))
            .orderView()
            .get()
            .order();
    fixture.application.submit(fixture.marketCommand(OrderSide.BUY, 10L, "delist-2", 1L));
    fixture.quotes.set(
        InstrumentStatus.DELIST_PENDING,
        InstrumentAvailability.RISK_REDUCTION_ONLY,
        100000L,
        100000L);

    fixture.application.processTick(
        fixture.tick(first, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "delist"));

    assertTrue(fixture.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).isEmpty());
    assertEquals(
        Money.ofCredits(10000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
  }

  @Test
  void fillRequiresTheNextUnifiedSequenceBeforeLedgerOrOrderMutation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "fill-sequence", 1L))
            .orderView()
            .get()
            .order();
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);

    OrderResultV1 stale =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                order,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "fill-sequence",
                CashOrderTestFixture.GENERATION_ID,
                99L));

    assertEquals(OrderReasonCode.STALE_VERSION, stale.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(order.orderId()).status());
    assertEquals(
        ReservationState.HELD,
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
            .get()
            .reservation()
            .get()
            .state());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));
    assertTrue(fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID).isEmpty());

    OrderResultV1 committed =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                order,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "fill-sequence",
                CashOrderTestFixture.GENERATION_ID,
                2L));

    assertEquals(OrderCommandStatusV1.UPDATED, committed.status());
    assertEquals(OrderStatus.COMPLETED, committed.orderView().get().order().status());
  }

  @Test
  void suspensionRequiresTheNextUnifiedSequenceAndKeepsReservation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "suspend-sequence", 1L))
            .orderView()
            .get()
            .order();
    fixture.quotes.set(InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 100000L, 100000L);
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);

    OrderResultV1 stale =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                order,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "suspend-sequence",
                CashOrderTestFixture.GENERATION_ID,
                99L));

    assertEquals(OrderReasonCode.STALE_VERSION, stale.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(order.orderId()).status());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));

    OrderResultV1 suspended =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                order,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "suspend-sequence",
                CashOrderTestFixture.GENERATION_ID,
                2L));

    assertEquals(OrderCommandStatusV1.UPDATED, suspended.status());
    assertEquals(OrderStatus.SUSPENDED, suspended.orderView().get().order().status());
    assertEquals(ReservationState.HELD, suspended.orderView().get().reservation().get().state());
  }

  @Test
  void dayExpiryRequiresTheNextUnifiedSequenceAndReleasesOnlyOnSuccess() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(
                fixture.command(
                    OrderType.MARKET,
                    OrderSide.BUY,
                    10L,
                    null,
                    null,
                    null,
                    TimeInForce.DAY,
                    "expiry-sequence",
                    1L))
            .orderView()
            .get()
            .order();
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);

    OrderResultV1 stale =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                order,
                2L,
                ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
                0L,
                10L,
                1L,
                "expiry-sequence",
                CashOrderTestFixture.GENERATION_ID,
                99L));

    assertEquals(OrderReasonCode.STALE_VERSION, stale.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(order.orderId()).status());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));

    OrderResultV1 expired =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                order,
                2L,
                ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
                0L,
                10L,
                1L,
                "expiry-sequence",
                CashOrderTestFixture.GENERATION_ID,
                2L));

    assertEquals(OrderCommandStatusV1.EXPIRED, expired.status());
    assertEquals(OrderStatus.EXPIRED, expired.orderView().get().order().status());
    assertEquals(ReservationState.RELEASED, expired.orderView().get().reservation().get().state());
  }

  @Test
  void delistRequiresTheNextUnifiedSequenceAndCancelsAllOnlyOnSuccess() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 first =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "delist-sequence-1", 1L))
            .orderView()
            .get()
            .order();
    OrderV2 second =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "delist-sequence-2", 1L))
            .orderView()
            .get()
            .order();
    fixture.quotes.set(
        InstrumentStatus.DELIST_PENDING,
        InstrumentAvailability.RISK_REDUCTION_ONLY,
        100000L,
        100000L);
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);

    OrderResultV1 stale =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                first,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "delist-sequence",
                CashOrderTestFixture.GENERATION_ID,
                99L));

    assertEquals(OrderReasonCode.STALE_VERSION, stale.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(first.orderId()).status());
    assertEquals(OrderStatus.ACTIVE, fixture.order(second.orderId()).status());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));

    OrderResultV1 cancelled =
        fixture.application.processTick(
            fixture.tickWithGlobalSequence(
                first,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "delist-sequence",
                CashOrderTestFixture.GENERATION_ID,
                3L));

    assertEquals(OrderCommandStatusV1.CANCELLED, cancelled.status());
    assertTrue(fixture.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).isEmpty());
    assertEquals(OrderStatus.CANCELLED, fixture.order(first.orderId()).status());
    assertEquals(OrderStatus.CANCELLED, fixture.order(second.orderId()).status());
    assertEquals(
        Money.ofCredits(10000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
  }

  @Test
  void fillAndCancelRaceReleasesOrConsumesReservationExactlyOnce() throws Exception {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "race", 1L))
            .orderView()
            .get()
            .order();
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<OrderResultV1> fill =
          executor.submit(
              () -> {
                start.await();
                return fixture.application.processTick(
                    fixture.tick(
                        order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "race"));
              });
      Future<OrderResultV1> cancel =
          executor.submit(
              () -> {
                start.await();
                return fixture.application.cancel(
                    fixture.cancel(
                        order,
                        OrderStatus.CANCELLED,
                        OrderReasonCode.USER_CANCELLED,
                        2L,
                        "race-cancel"));
              });
      start.countDown();
      OrderResultV1 fillResult = fill.get(5L, TimeUnit.SECONDS);
      OrderResultV1 cancelResult = cancel.get(5L, TimeUnit.SECONDS);

      OrderV2 current = fixture.order(order.orderId());
      assertTrue(current.status().isTerminal());
      if (current.status() == OrderStatus.COMPLETED) {
        assertEquals(OrderCommandStatusV1.REPLAYED, cancelResult.status());
      } else {
        assertEquals(OrderStatus.CANCELLED, current.status());
        assertEquals(OrderCommandStatusV1.REJECTED, fillResult.status());
        assertEquals(OrderCommandStatusV1.CANCELLED, cancelResult.status());
      }
      assertEquals(
          Money.zero(),
          fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).orderReserved());
      assertEquals(3, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    } finally {
      executor.shutdownNow();
    }
  }

  /** 用于触发缺失已提交报价的命名报价端口。 */
  private static final class MissingQuotePort implements CashMarketQuotePort {
    /** {@inheritDoc} */
    @Override
    public CashMarketQuoteV1 quote(String instrumentId, long tick) {
      return null;
    }
  }
}
