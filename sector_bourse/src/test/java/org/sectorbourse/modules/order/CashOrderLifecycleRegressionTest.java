/*
 * 职责：审查结果 P2 和 P3 的回归测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.sectorbourse.application.trading.CashTradingApplicationService;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderObservationCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.modules.execution.ExecutionProjectionPlanner;

/** 审查结果 P2 和 P3 的回归测试。 */
class CashOrderLifecycleRegressionTest {
  @Test
  void configurableActiveOrderCapacityRejectsPreviewAndSubmitAtTheBoundary() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    OrderCapacityPolicyV1 capacity = new OrderCapacityPolicyV1("capacity-test-v1", 1);
    CashOrderLifecycleService limitedOrders =
        new CashOrderLifecycleService(
            fixture.barrier,
            fixture.staging,
            fixture.accountReadModel,
            fixture.lotStore,
            fixture.fillRuntime,
            fixture.stage3Authority,
            CashOrderTestFixture.GENERATION_ID,
            CashOrderTestFixture.defaultPolicy(),
            capacity);
    CashTradingApplicationService application =
        new CashTradingApplicationService(
            fixture.barrier, limitedOrders, fixture.quotes, new ExecutionProjectionPlanner());
    fixture.seedCash(10_000L);

    assertEquals(
        OrderCommandStatusV1.ACCEPTED,
        application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "capacity-first", 1L))
            .status());
    OrderSubmissionCommandV1 second =
        fixture.marketCommand(OrderSide.BUY, 1L, "capacity-second", 2L);

    assertEquals(
        OrderReasonCode.ACTIVE_ORDER_LIMIT, application.preview(second).reasonCode().get());
    assertEquals(OrderReasonCode.ACTIVE_ORDER_LIMIT, application.submit(second).reasonCode().get());
    assertEquals(1, limitedOrders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).size());
  }

  @Test
  void rejectedSubmissionsDoNotConsumeOrderSequenceOrGlobalSequence() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(100L);

    OrderResultV1 rejected =
        fixture.application.submit(
            fixture.marketCommand(OrderSide.BUY, 1000L, "pre-counter-fail", 1L));
    OrderV2 firstSuccess =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "first-success", 1L))
            .orderView()
            .get()
            .order();

    assertEquals(OrderReasonCode.INSUFFICIENT_CASH, rejected.reasonCode().get());
    assertEquals("ord-" + CashOrderTestFixture.ACCOUNT_ID + "-1", firstSuccess.orderId());
    assertEquals(1L, firstSuccess.sequenceNo());
    assertEquals(1L, firstSuccess.globalSequenceNo());
    assertEquals(CashOrderTestFixture.GENERATION_ID, firstSuccess.generationId());
  }

  @Test
  void staleGenerationIsRejectedOnSubmitSellCancelObserveDelistAndTickFill() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderResultV1 staleSubmit =
        fixture.application.submit(
            fixture.commandWithGeneration(
                OrderType.MARKET,
                OrderSide.BUY,
                1L,
                null,
                null,
                null,
                TimeInForce.GTC,
                CashOrderTestFixture.ALT_GENERATION_ID,
                "stale-submit",
                1L));
    assertEquals(OrderReasonCode.STALE_VERSION, staleSubmit.reasonCode().get());
    assertTrue(fixture.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).isEmpty());

    fixture.seedLot("sell-lot", 10L, 100000L);
    OrderV2 sell =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 1L, "sell-generation", 1L))
            .orderView()
            .get()
            .order();
    assertEquals(CashOrderTestFixture.GENERATION_ID, sell.generationId());
    assertEquals(
        CashOrderTestFixture.GENERATION_ID,
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, sell.orderId())
            .get()
            .reservation()
            .get()
            .generationId());
    String hashBefore = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);
    OrderResultV1 staleCancel =
        fixture.application.cancel(
            new OrderCancelCommandV1(
                CashOrderTestFixture.ACCOUNT_ID,
                sell.orderId(),
                sell.version(),
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                2L,
                CashOrderTestFixture.ALT_GENERATION_ID,
                "stale-cancel"));
    assertEquals(OrderReasonCode.STALE_VERSION, staleCancel.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(sell.orderId()).status());
    assertEquals(hashBefore, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));

    OrderResultV1 staleObserve =
        fixture.orders.observe(
            observation(
                sell,
                CashOrderTestFixture.ALT_GENERATION_ID,
                OrderStatus.SUSPENDED,
                OrderReasonCode.INSTRUMENT_SUSPENDED,
                2L,
                "stale-observe"));
    assertEquals(OrderReasonCode.STALE_VERSION, staleObserve.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(sell.orderId()).status());

    List<org.sectorbourse.contracts.order.OrderCancellationResultV1> staleDelist =
        fixture.orders.cancelAllForInstrument(
            CashOrderTestFixture.INSTRUMENT_ID, CashOrderTestFixture.ALT_GENERATION_ID, 2L, 0L);
    assertEquals(1, staleDelist.size());
    assertEquals(OrderReasonCode.STALE_VERSION, staleDelist.get(0).result().reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(sell.orderId()).status());

    OrderResultV1 staleTick =
        fixture.application.processTick(
            fixture.tickWithGeneration(
                sell,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                1L,
                1L,
                1L,
                "stale-tick",
                CashOrderTestFixture.ALT_GENERATION_ID));
    assertEquals(OrderReasonCode.STALE_VERSION, staleTick.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, fixture.order(sell.orderId()).status());
  }

  @Test
  void delistReleaseFaultReturnsRejectedWithoutFalseCancellation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    MutableFaultInjector injector = new MutableFaultInjector();
    CashOrderLifecycleService faultOrders =
        new CashOrderLifecycleService(
            fixture.barrier,
            fixture.staging,
            fixture.accountReadModel,
            fixture.lotStore,
            fixture.fillRuntime,
            fixture.stage3Authority,
            CashOrderTestFixture.GENERATION_ID,
            CashOrderTestFixture.defaultPolicy(),
            injector);
    CashTradingApplicationService faultApplication =
        new CashTradingApplicationService(
            fixture.barrier, faultOrders, fixture.quotes, new ExecutionProjectionPlanner());
    fixture.seedCash(10000L);
    OrderV2 order =
        faultApplication
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "delist-fault", 1L))
            .orderView()
            .get()
            .order();
    fixture.quotes.set(
        InstrumentStatus.DELIST_PENDING,
        InstrumentAvailability.RISK_REDUCTION_ONLY,
        100000L,
        100000L);
    injector.arm(CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT);

    OrderResultV1 result =
        faultApplication.processTick(
            fixture.tick(
                order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "delist-fault"));

    assertEquals(OrderCommandStatusV1.REJECTED, result.status());
    assertFalse(result.recoveryEvidence().isPresent());
    assertFalse(result.orderView().isPresent());
    assertEquals(
        OrderStatus.ACTIVE,
        faultOrders.read(CashOrderTestFixture.ACCOUNT_ID, order.orderId()).get().order().status());
    assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void twoOrderDelistPublicationFailureLeavesBothOrdersAndReservationsUnchanged() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    MutableFaultInjector injector = new MutableFaultInjector();
    CashOrderLifecycleService faultOrders =
        new CashOrderLifecycleService(
            fixture.barrier,
            fixture.staging,
            fixture.accountReadModel,
            fixture.lotStore,
            fixture.fillRuntime,
            fixture.stage3Authority,
            CashOrderTestFixture.GENERATION_ID,
            CashOrderTestFixture.defaultPolicy(),
            injector);
    CashTradingApplicationService application =
        new CashTradingApplicationService(
            fixture.barrier, faultOrders, fixture.quotes, new ExecutionProjectionPlanner());
    fixture.seedCash(10000L);
    OrderV2 first =
        application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "delist-batch-1", 1L))
            .orderView()
            .get()
            .order();
    OrderV2 second =
        application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "delist-batch-2", 1L))
            .orderView()
            .get()
            .order();
    String hash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);
    fixture.quotes.set(
        InstrumentStatus.DELIST_PENDING,
        InstrumentAvailability.RISK_REDUCTION_ONLY,
        100000L,
        100000L);
    injector.arm(CashOrderPublicationFaultPointV1.AFTER_ORDER_PUBLISH);

    OrderResultV1 result =
        application.processTick(
            fixture.tick(
                first, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 1L, 1L, 1L, "delist-batch"));

    assertEquals(OrderCommandStatusV1.REJECTED, result.status());
    assertFalse(result.recoveryEvidence().isPresent());
    assertEquals(
        OrderStatus.ACTIVE,
        faultOrders.read(first.accountId(), first.orderId()).get().order().status());
    assertEquals(
        OrderStatus.ACTIVE,
        faultOrders.read(second.accountId(), second.orderId()).get().order().status());
    assertEquals(hash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));
    assertEquals(
        ReservationState.HELD,
        faultOrders.read(first.accountId(), first.orderId()).get().reservation().get().state());
    assertEquals(
        ReservationState.HELD,
        faultOrders.read(second.accountId(), second.orderId()).get().reservation().get().state());
  }

  @Test
  void completedOrderCannotBeMisreportedAsDelistCancellation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "delist-complete", 1L))
            .orderView()
            .get()
            .order();
    fixture.application.processTick(
        fixture.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "delist-complete"));
    OrderV2 completed = fixture.order(order.orderId());
    fixture.quotes.set(
        InstrumentStatus.DELIST_PENDING,
        InstrumentAvailability.RISK_REDUCTION_ONLY,
        100000L,
        100000L);

    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                completed,
                3L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "delist-complete-late"));

    assertEquals(OrderReasonCode.TERMINAL_ORDER, result.reasonCode().get());
    assertEquals(OrderStatus.COMPLETED, fixture.order(order.orderId()).status());
  }

  @Test
  void suspensionIsPersistentDeduplicatedAndResumesWithTheSameReservation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "suspend-resume", 1L))
            .orderView()
            .get()
            .order();
    String reservationId = order.reservationId().get();
    fixture.quotes.set(InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 100000L, 100000L);

    OrderResultV1 suspended =
        fixture.application.processTick(
            fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "suspend"));
    assertEquals(OrderStatus.SUSPENDED, suspended.orderView().get().order().status());
    assertEquals(2, suspended.orderView().get().events().size());
    assertEquals(
        suspended.orderView().get().events().get(1).snapshotHash().get(),
        CashOrderTestFixture.repeat('b'));

    OrderV2 suspendedOrder = suspended.orderView().get().order();
    OrderResultV1 duplicate =
        fixture.application.processTick(
            fixture.tick(
                suspendedOrder, 3L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "suspend"));
    assertEquals(OrderCommandStatusV1.REPLAYED, duplicate.status());
    assertEquals(2, duplicate.orderView().get().events().size());

    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 100000L, 100000L);
    OrderResultV1 resumed =
        fixture.application.processTick(
            fixture.tick(
                suspendedOrder, 3L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "resume"));
    assertEquals(OrderStatus.COMPLETED, resumed.orderView().get().order().status());
    assertEquals(reservationId, resumed.orderView().get().reservation().get().reservationId());
    assertEquals(3, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void suspensionResumeRevalidatesOwnedQuantityWithoutSecondReservation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLot("sell-capacity", 10L, 100000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 7L, "suspend-capacity", 1L))
            .orderView()
            .get()
            .order();
    fixture.quotes.set(InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 100000L, 100000L);
    OrderV2 suspended =
        fixture
            .application
            .processTick(
                fixture.tick(
                    order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 7L, 7L, 1L, "suspend-capacity"))
            .orderView()
            .get()
            .order();
    fixture.lotStore.commitLots(
        CashOrderTestFixture.ACCOUNT_ID,
        fixture.lotStore.committedVersion(CashOrderTestFixture.ACCOUNT_ID) + 1L,
        Arrays.asList(
            new PositionLotV1(
                "sell-capacity",
                CashOrderTestFixture.INSTRUMENT_ID,
                5L,
                1L,
                Money.ofCredits(10L),
                "seed-sell-capacity")));
    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 100000L, 100000L);

    OrderResultV1 rejected =
        fixture.application.processTick(
            fixture.tick(
                suspended, 3L, ExecutionDayTickFenceV1.WITHIN_DAY, 7L, 7L, 1L, "resume-capacity"));

    assertEquals(OrderReasonCode.INSUFFICIENT_POSITION, rejected.reasonCode().get());
    assertEquals(OrderStatus.SUSPENDED, fixture.order(order.orderId()).status());
    assertEquals(1, fixture.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).size());
  }

  @Test
  void buyReservationDoesNotDoubleCountImpactBuffer() {
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            "buffer-policy",
            RateBps.ofMinorUnits(100000L),
            RateBps.ofMinorUnits(200000L),
            RateBps.ofMinorUnits(300000L),
            Money.zero());
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy);
    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 10000L, 10000L);
    fixture.quotes.setImpactContext(9L, 0L);
    fundMinor(fixture, 10062L);

    OrderPreviewV1 preview =
        fixture.application.preview(fixture.marketCommand(OrderSide.BUY, 1L, "buffer-preview", 1L));
    ReservationV1 reservation = preview.reservation().get();

    assertEquals(Money.ofMinorUnits(10010L), reservation.marginAmount());
    assertEquals(Money.ofMinorUnits(31L), reservation.feeBuffer());
    assertEquals(Money.ofMinorUnits(21L), reservation.impactBuffer());
    assertEquals(Money.ofMinorUnits(10062L), reservation.totalCashReservation());
    assertEquals(
        OrderCommandStatusV1.ACCEPTED,
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "buffer-exact", 1L))
            .status());

    CashOrderTestFixture insufficient = new CashOrderTestFixture(policy);
    insufficient.quotes.set(
        InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 10000L, 10000L);
    insufficient.quotes.setImpactContext(9L, 0L);
    fundMinor(insufficient, 10061L);
    assertEquals(
        OrderReasonCode.INSUFFICIENT_CASH,
        insufficient
            .application
            .submit(insufficient.marketCommand(OrderSide.BUY, 1L, "buffer-short", 1L))
            .reasonCode()
            .get());
  }

  @Test
  void previewUsesCreatedMomentAndBoundsMaximumLengthIdempotencyKey() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    StringBuilder key = new StringBuilder();
    for (int index = 0; index < 200; index++) {
      key.append('k');
    }

    OrderPreviewV1 preview =
        fixture.application.preview(fixture.marketCommand(OrderSide.BUY, 1L, key.toString(), 5L));

    assertTrue(preview.available());
    assertEquals(5L, preview.reservation().get().createdMoment());
    OrderV2 submitted =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, key.toString(), 5L))
            .orderView()
            .get()
            .order();
    assertEquals(5L, submitted.createdMoment());
    assertEquals(
        5L,
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, submitted.orderId())
            .get()
            .reservation()
            .get()
            .createdMoment());
  }

  @Test
  void basicStopBuyReservationIncludesTheProtectionCeiling() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.quotes.set(InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 95000L, 95000L);

    OrderPreviewV1 preview =
        fixture.application.preview(
            fixture.command(
                OrderType.BASIC_STOP,
                OrderSide.BUY,
                1L,
                null,
                Price.ofRaw(90000L),
                RateBps.ofMinorUnits(10000000L),
                TimeInForce.GTC,
                "stop-buy-buffer",
                1L));

    assertTrue(preview.available());
    assertEquals(Price.ofRaw(99000L), preview.reservation().get().referencePrice());
    assertEquals(Money.ofMinorUnits(99000L), preview.reservation().get().marginAmount());
  }

  @Test
  void suspendedStopResumesToTriggerOrProtectionBeforeTheNextAction() {
    CashOrderTestFixture triggerFixture = new CashOrderTestFixture();
    triggerFixture.seedCash(10000L);
    triggerFixture.seedLot("trigger-resume-lot", 10L, 100000L);
    OrderV2 trigger =
        triggerFixture
            .application
            .submit(
                triggerFixture.command(
                    OrderType.BASIC_STOP,
                    OrderSide.SELL,
                    1L,
                    null,
                    Price.ofRaw(90000L),
                    RateBps.ofMinorUnits(100000L),
                    TimeInForce.GTC,
                    "trigger-resume",
                    1L))
            .orderView()
            .get()
            .order();
    triggerFixture.quotes.set(
        InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 100000L, 100000L);
    OrderV2 suspendedTrigger =
        triggerFixture
            .application
            .processTick(
                triggerFixture.tick(
                    trigger, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 1L, 1L, 1L, "suspend-trigger"))
            .orderView()
            .get()
            .order();
    triggerFixture.quotes.set(
        InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 100000L, 100000L);

    OrderResultV1 triggerResult =
        triggerFixture.application.processTick(
            triggerFixture.tick(
                suspendedTrigger,
                3L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                1L,
                1L,
                1L,
                "resume-trigger"));
    assertEquals(OrderStatus.PENDING_TRIGGER, triggerResult.orderView().get().order().status());
    assertTrue(
        triggerResult.orderView().get().events().stream()
            .anyMatch(
                event ->
                    event.fromStatus().isPresent()
                        && event.fromStatus().get() == OrderStatus.SUSPENDED
                        && event.toStatus() == OrderStatus.PENDING_TRIGGER));

    CashOrderTestFixture protectionFixture = new CashOrderTestFixture();
    protectionFixture.seedCash(10000L);
    protectionFixture.seedLot("protection-resume-lot", 10L, 100000L);
    protectionFixture.quotes.set(
        InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 90000L, 90000L);
    OrderV2 protection =
        protectionFixture
            .application
            .submit(
                protectionFixture.command(
                    OrderType.BASIC_STOP,
                    OrderSide.SELL,
                    1L,
                    null,
                    Price.ofRaw(100000L),
                    RateBps.ofMinorUnits(50000L),
                    TimeInForce.GTC,
                    "protection-resume",
                    1L))
            .orderView()
            .get()
            .order();
    OrderV2 pendingProtection =
        protectionFixture
            .application
            .processTick(
                protectionFixture.tick(
                    protection,
                    2L,
                    ExecutionDayTickFenceV1.WITHIN_DAY,
                    1L,
                    1L,
                    1L,
                    "protection-wait"))
            .orderView()
            .get()
            .order();
    assertEquals(OrderStatus.PENDING_PROTECTION, pendingProtection.status());
    protectionFixture.quotes.set(
        InstrumentStatus.SUSPENDED, InstrumentAvailability.HALTED, 90000L, 90000L);
    OrderV2 suspendedProtection =
        protectionFixture
            .application
            .processTick(
                protectionFixture.tick(
                    pendingProtection,
                    3L,
                    ExecutionDayTickFenceV1.WITHIN_DAY,
                    1L,
                    1L,
                    1L,
                    "protection-suspend"))
            .orderView()
            .get()
            .order();
    protectionFixture.quotes.set(
        InstrumentStatus.ACTIVE, InstrumentAvailability.TRADABLE, 101000L, 101000L);

    OrderResultV1 rebound =
        protectionFixture.application.processTick(
            protectionFixture.tick(
                suspendedProtection,
                4L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                1L,
                1L,
                1L,
                "protection-rebound"));
    assertEquals(OrderStatus.PENDING_TRIGGER, rebound.orderView().get().order().status());
  }

  @Test
  void observationStatusesMustMatchThePersistedOrderType() {
    CashOrderTestFixture marketFixture = new CashOrderTestFixture();
    marketFixture.seedCash(10000L);
    OrderV2 market =
        marketFixture
            .application
            .submit(marketFixture.marketCommand(OrderSide.BUY, 1L, "observe-market", 1L))
            .orderView()
            .get()
            .order();
    OrderResultV1 marketRejected =
        marketFixture.orders.observe(
            new OrderObservationCommandV1(
                market.accountId(),
                market.orderId(),
                market.version(),
                market.generationId(),
                OrderStatus.PENDING_PROTECTION,
                OrderReasonCode.PENDING_PROTECTION,
                2L,
                "observe-market-invalid",
                CashOrderTestFixture.repeat('b')));
    assertEquals(OrderReasonCode.INVALID_COMMAND, marketRejected.reasonCode().get());
    assertEquals(OrderStatus.ACTIVE, marketFixture.order(market.orderId()).status());

    CashOrderTestFixture limitFixture = new CashOrderTestFixture();
    limitFixture.seedCash(10000L);
    OrderV2 limit =
        limitFixture
            .application
            .submit(
                limitFixture.command(
                    OrderType.LIMIT,
                    OrderSide.BUY,
                    1L,
                    Price.ofRaw(100000L),
                    null,
                    null,
                    TimeInForce.GTC,
                    "observe-limit",
                    1L))
            .orderView()
            .get()
            .order();
    assertEquals(
        OrderReasonCode.INVALID_COMMAND,
        limitFixture
            .orders
            .observe(
                new OrderObservationCommandV1(
                    limit.accountId(),
                    limit.orderId(),
                    limit.version(),
                    limit.generationId(),
                    OrderStatus.PENDING_TRIGGER,
                    OrderReasonCode.PENDING_TRIGGER,
                    2L,
                    "observe-limit-invalid",
                    CashOrderTestFixture.repeat('b')))
            .reasonCode()
            .get());
  }

  @Test
  void submitCancelAndObserveShareOneGlobalSequenceFence() throws Exception {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 left =
        new OrderSubmissionCommandV1(
            CashOrderTestFixture.ACCOUNT_ID,
            CashOrderTestFixture.INSTRUMENT_ID,
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(1L),
            null,
            null,
            null,
            TimeInForce.GTC,
            CashOrderTestFixture.GENERATION_ID,
            "global-left",
            1L,
            1L);
    OrderSubmissionCommandV1 right =
        new OrderSubmissionCommandV1(
            CashOrderTestFixture.ACCOUNT_ID,
            CashOrderTestFixture.INSTRUMENT_ID,
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(1L),
            null,
            null,
            null,
            TimeInForce.GTC,
            CashOrderTestFixture.GENERATION_ID,
            "global-right",
            1L,
            1L);
    org.sectorbourse.contracts.order.CashMarketQuoteV1 quote =
        fixture.quotes.quote(CashOrderTestFixture.INSTRUMENT_ID, 1L);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      Future<OrderResultV1> leftResult =
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                return fixture.orders.submit(left, quote);
              });
      Future<OrderResultV1> rightResult =
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                return fixture.orders.submit(right, quote);
              });
      assertTrue(ready.await(5L, TimeUnit.SECONDS));
      start.countDown();
      List<OrderResultV1> results =
          Arrays.asList(
              leftResult.get(5L, TimeUnit.SECONDS), rightResult.get(5L, TimeUnit.SECONDS));
      long accepted =
          results.stream()
              .filter(result -> result.status() == OrderCommandStatusV1.ACCEPTED)
              .count();
      long stale =
          results.stream()
              .filter(
                  result ->
                      result.status() == OrderCommandStatusV1.REJECTED
                          && result.reasonCode().get() == OrderReasonCode.STALE_VERSION)
              .count();
      assertEquals(1L, accepted);
      assertEquals(1L, stale);
      OrderV2 order =
          results.stream()
              .filter(result -> result.status() == OrderCommandStatusV1.ACCEPTED)
              .findFirst()
              .get()
              .orderView()
              .get()
              .order();

      OrderResultV1 cancelled =
          fixture.orders.cancel(
              new OrderCancelCommandV1(
                  order.accountId(),
                  order.orderId(),
                  order.version(),
                  OrderStatus.CANCELLED,
                  OrderReasonCode.USER_CANCELLED,
                  2L,
                  order.generationId(),
                  "global-cancel",
                  2L));
      assertEquals(OrderCommandStatusV1.CANCELLED, cancelled.status());

      OrderResultV1 staleObserve =
          fixture.orders.observe(
              new OrderObservationCommandV1(
                  order.accountId(),
                  order.orderId(),
                  cancelled.orderView().get().order().version(),
                  order.generationId(),
                  OrderStatus.ACTIVE,
                  OrderReasonCode.ACCEPTED,
                  2L,
                  "global-observe-stale",
                  CashOrderTestFixture.repeat('b'),
                  2L));
      assertEquals(OrderReasonCode.STALE_VERSION, staleObserve.reasonCode().get());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void consecutiveLiquidityStallsAppendSnapshotBoundEventsWithoutReleasingReservation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "stall-order", 1L))
            .orderView()
            .get()
            .order();
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);

    OrderResultV1 first =
        fixture.application.processTick(
            fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 0L, 10L, 1L, "stall-1"));
    OrderV2 afterFirst = first.orderView().get().order();
    OrderResultV1 second =
        fixture.application.processTick(
            fixture.tick(
                afterFirst, 3L, ExecutionDayTickFenceV1.WITHIN_DAY, 0L, 10L, 1L, "stall-2"));

    assertEquals(3, second.orderView().get().events().size());
    assertEquals(
        CashOrderTestFixture.repeat('b'),
        second.orderView().get().events().get(1).snapshotHash().get());
    assertEquals(
        CashOrderTestFixture.repeat('b'),
        second.orderView().get().events().get(2).snapshotHash().get());
    assertEquals(ReservationState.HELD, second.orderView().get().reservation().get().state());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));
    assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  private static OrderObservationCommandV1 observation(
      OrderV2 order,
      org.sectorbourse.contracts.persistence.GenerationId generationId,
      OrderStatus status,
      OrderReasonCode reason,
      long tick,
      String attempt) {
    return new OrderObservationCommandV1(
        order.accountId(),
        order.orderId(),
        order.version(),
        generationId,
        status,
        reason,
        tick,
        attempt,
        CashOrderTestFixture.repeat('b'));
  }

  private static void fundMinor(CashOrderTestFixture fixture, long minorUnits) {
    fixture.ledger.commit(
        new LedgerTransaction(
            "fund-minor-" + minorUnits,
            CashOrderTestFixture.ACCOUNT_ID,
            "fund-minor-idem-" + minorUnits,
            0L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            "cash-order-test/minor-funding",
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofMinorUnits(minorUnits)),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofMinorUnits(minorUnits)))));
  }

  /** 用于除名失败的可变故障注入器。 */
  private static final class MutableFaultInjector implements CashOrderPublicationFaultInjectorV1 {
    /** 武装点。 */
    private CashOrderPublicationFaultPointV1 point;

    /** 手臂一点。 */
    private void arm(CashOrderPublicationFaultPointV1 next) {
      point = next;
    }

    /** {@inheritDoc} */
    @Override
    public void check(CashOrderPublicationFaultPointV1 reached) {
      if (reached == point) {
        throw new IllegalStateException("injected failure");
      }
    }
  }
}
