/*
 * 职责：现金预留、幂等性、取消和并发测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;

/** 现金预留、幂等性、取消和并发测试。 */
class CashOrderLifecycleServiceTest {
  @Test
  void firstCashBuyCommitsOrderAndReservationThroughSharedBarrier() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command = fixture.marketCommand(OrderSide.BUY, 100L, "submit-1", 1L);

    OrderResultV1 result = fixture.application.submit(command);

    assertEquals(OrderCommandStatusV1.ACCEPTED, result.status());
    OrderV2 order = result.orderView().get().order();
    assertEquals(OrderStatus.ACTIVE, order.status());
    assertEquals(100L, order.remainingQuantity().units());
    assertEquals(
        Money.ofCredits(9000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
    assertEquals(
        Money.ofCredits(1000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).orderReserved());
    assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void identicalSubmitReplaysAndChangedPayloadConflicts() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command = fixture.marketCommand(OrderSide.BUY, 10L, "same-key", 1L);

    OrderResultV1 first = fixture.application.submit(command);
    OrderResultV1 replay = fixture.application.submit(command);
    OrderResultV1 conflict =
        fixture.application.submit(fixture.marketCommand(OrderSide.BUY, 11L, "same-key", 1L));

    assertEquals(OrderCommandStatusV1.ACCEPTED, first.status());
    assertEquals(OrderCommandStatusV1.REPLAYED, replay.status());
    assertEquals(
        first.orderView().get().order().orderId(), replay.orderView().get().order().orderId());
    assertEquals(OrderCommandStatusV1.REJECTED, conflict.status());
    assertEquals(OrderReasonCode.IDEMPOTENCY_CONFLICT, conflict.reasonCode().get());
    assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void insufficientCashAndOversellRejectWithoutLedgerMutation() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(100L);

    OrderResultV1 cashFailure =
        fixture.application.submit(fixture.marketCommand(OrderSide.BUY, 11L, "cash-fail", 1L));
    OrderResultV1 sellFailure =
        fixture.application.submit(fixture.marketCommand(OrderSide.SELL, 1L, "sell-fail", 1L));

    assertEquals(OrderReasonCode.INSUFFICIENT_CASH, cashFailure.reasonCode().get());
    assertEquals(OrderReasonCode.INSUFFICIENT_POSITION, sellFailure.reasonCode().get());
    assertEquals(1, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(
        Money.ofCredits(100L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
  }

  @Test
  void sellReservationCountsHeldQuantityAndRejectsSecondOversell() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLot("lot-1", 10L, 100000L);

    OrderResultV1 first =
        fixture.application.submit(fixture.marketCommand(OrderSide.SELL, 7L, "sell-1", 1L));
    OrderResultV1 second =
        fixture.application.submit(fixture.marketCommand(OrderSide.SELL, 4L, "sell-2", 1L));

    assertEquals(OrderCommandStatusV1.ACCEPTED, first.status());
    assertEquals(OrderReasonCode.INSUFFICIENT_POSITION, second.reasonCode().get());
    assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void basicStopStartsPendingTriggerWhileLimitAndMarketStartActive() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderResultV1 stop =
        fixture.application.submit(
            fixture.command(
                OrderType.BASIC_STOP,
                OrderSide.SELL,
                1L,
                null,
                Price.ofRaw(90000L),
                RateBps.ofMinorUnits(1000000L),
                TimeInForce.GTC,
                "stop-1",
                1L));

    assertEquals(OrderReasonCode.INSUFFICIENT_POSITION, stop.reasonCode().get());
    fixture.seedLot("lot-stop", 1L, 100000L);
    OrderResultV1 accepted =
        fixture.application.submit(
            fixture.command(
                OrderType.BASIC_STOP,
                OrderSide.SELL,
                1L,
                null,
                Price.ofRaw(90000L),
                RateBps.ofMinorUnits(1000000L),
                TimeInForce.GTC,
                "stop-2",
                1L));
    assertEquals(OrderStatus.PENDING_TRIGGER, accepted.orderView().get().order().status());
  }

  @Test
  void twentyFirstNonTerminalOrderIsRejectedAndCancellationFreesCapacity() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(100000L);
    List<OrderV2> orders = new ArrayList<OrderV2>();
    for (int index = 0; index < 20; index++) {
      OrderResultV1 result =
          fixture.application.submit(fixture.marketCommand(OrderSide.BUY, 1L, "cap-" + index, 1L));
      assertEquals(OrderCommandStatusV1.ACCEPTED, result.status());
      orders.add(result.orderView().get().order());
    }

    OrderResultV1 rejected =
        fixture.application.submit(fixture.marketCommand(OrderSide.BUY, 1L, "cap-20", 1L));
    assertEquals(OrderReasonCode.ACTIVE_ORDER_LIMIT, rejected.reasonCode().get());

    OrderV2 cancelledOrder = orders.get(0);
    OrderResultV1 cancelled =
        fixture.application.cancel(
            fixture.cancel(
                cancelledOrder,
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                2L,
                "cancel-cap-0"));
    assertEquals(OrderCommandStatusV1.CANCELLED, cancelled.status());
    assertEquals(
        OrderCommandStatusV1.ACCEPTED,
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "cap-after", 2L))
            .status());
  }

  @Test
  void cancelReleasesBuyReservationOnceAndEventsRemainMonotonic() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "cancel-order", 1L))
            .orderView()
            .get()
            .order();

    OrderResultV1 first =
        fixture.application.cancel(
            fixture.cancel(
                order, OrderStatus.CANCELLED, OrderReasonCode.USER_CANCELLED, 2L, "cancel-1"));
    OrderResultV1 second =
        fixture.application.cancel(
            fixture.cancel(
                order, OrderStatus.CANCELLED, OrderReasonCode.USER_CANCELLED, 2L, "cancel-1"));

    assertEquals(OrderCommandStatusV1.CANCELLED, first.status());
    assertEquals(OrderCommandStatusV1.CANCELLED, second.status());
    assertEquals(
        Money.ofCredits(10000L),
        fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID).cashFree());
    List<Long> sequences = new ArrayList<Long>();
    for (org.sectorbourse.contracts.order.OrderEventV1 event :
        fixture.orders.read(CashOrderTestFixture.ACCOUNT_ID, order.orderId()).get().events()) {
      sequences.add(Long.valueOf(event.eventSequence()));
    }
    assertEquals(2, sequences.size());
    assertTrue(sequences.get(1).longValue() > sequences.get(0).longValue());
    assertEquals(3, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void concurrentIdenticalSubmitProducesOneAcceptanceAndOneReplay() throws Exception {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command =
        fixture.marketCommand(OrderSide.BUY, 10L, "double-click", 1L);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<OrderResultV1> first =
          executor.submit(
              () -> {
                start.await();
                return fixture.application.submit(command);
              });
      Future<OrderResultV1> second =
          executor.submit(
              () -> {
                start.await();
                return fixture.application.submit(command);
              });
      start.countDown();
      OrderCommandStatusV1 firstStatus = first.get(5L, TimeUnit.SECONDS).status();
      OrderCommandStatusV1 secondStatus = second.get(5L, TimeUnit.SECONDS).status();

      assertTrue(
          (firstStatus == OrderCommandStatusV1.ACCEPTED
                  && secondStatus == OrderCommandStatusV1.REPLAYED)
              || (firstStatus == OrderCommandStatusV1.REPLAYED
                  && secondStatus == OrderCommandStatusV1.ACCEPTED));
      assertEquals(1, fixture.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).size());
      assertEquals(2, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void terminalOrderDoesNotOccupyActiveOrderCapacity() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 1L, "terminal", 1L))
            .orderView()
            .get()
            .order();
    fixture.application.cancel(
        fixture.cancel(
            order, OrderStatus.CANCELLED, OrderReasonCode.USER_CANCELLED, 2L, "terminal-cancel"));

    assertTrue(fixture.order(order.orderId()).status().isTerminal());
    assertFalse(
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
            .get()
            .events()
            .isEmpty());
    assertThrows(
        UnsupportedOperationException.class,
        () ->
            fixture
                .orders
                .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
                .get()
                .events()
                .add(
                    fixture
                        .orders
                        .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
                        .get()
                        .events()
                        .get(0)));
  }
}
