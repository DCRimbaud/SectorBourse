/*
 * 测试职责：验证 ABI122 Rust 读视图到终端 committed snapshot 的薄容器契约。
 * 失败不变量：订单按终态分桶，账户批次与成交字段保持 Rust 已物化结果，不重算费用或盈亏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;

class TradingRuntimeSessionSnapshotContractTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void partitionsCompleteOrderViewsByTerminalStatus() {
    CashTradingObservationV1 observation =
        new CashTradingObservationV1(GenerationId.of(1L), 2L, 9L, 4L, HASH);
    OrderReadViewV1 active = orderView("active-order", OrderStatus.PARTIALLY_FILLED, observation);
    OrderReadViewV1 terminal = orderView("terminal-order", OrderStatus.COMPLETED, observation);
    CashTradingOrderReadViewV1 orders =
        new CashTradingOrderReadViewV1(
            observation,
            "account-1",
            null,
            null,
            CashTradingOrderScopeV1.ALL,
            Arrays.asList(active, terminal));

    List<OrderReadViewV1> activeViews = orders.activeOrderViews();
    List<OrderReadViewV1> terminalViews = orders.terminalOrderViews();

    assertEquals(1, activeViews.size());
    assertEquals("active-order", activeViews.get(0).order().orderId());
    assertFalse(activeViews.get(0).order().status().isTerminal());
    assertEquals(1, terminalViews.size());
    assertEquals("terminal-order", terminalViews.get(0).order().orderId());
    assertTrue(terminalViews.get(0).order().status().isTerminal());
  }

  @Test
  void preservesMaterializedLotsAndFillsWithoutRecomputingFinancialFields() {
    CashTradingAccountReadViewV1 account = account();

    assertEquals(1, account.positions().size());
    assertEquals("equity:test", account.positions().get(0).instrumentId());
    assertEquals(3L, account.positions().get(0).signedQuantityUnits());
    assertEquals(2, account.positions().get(0).lots().size());
    assertEquals(1, account.recentFills().size());
    CashTradingAccountReadViewV1.FillV1 fill = account.recentFills().get(0);
    assertEquals("fill-1", fill.fillId());
    assertEquals("order-1", fill.orderId());
    assertFalse(fill.feeMinorUnits().isPresent());
    assertFalse(fill.realizedPnlMinorUnits().isPresent());
    assertEquals(7L, account.ledgerVersion().getAsLong());
    assertEquals(HASH, account.ledgerHash().get());
  }

  @Test
  void carriesOperationIdentityOnlyAsAPairedValue() {
    CashTradingObservationV1 observation =
        new CashTradingObservationV1(GenerationId.of(1L), 2L, 9L, 4L, HASH);
    CashTradingAccountReadViewV1 account = account();
    CashTradingOrderReadViewV1 orders =
        new CashTradingOrderReadViewV1(
            observation,
            "account-1",
            null,
            null,
            CashTradingOrderScopeV1.ALL,
            Collections.emptyList());
    TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot =
        new TradingRuntimeSessionV1.CommittedSnapshotV1(
            observation,
            "rev:0:" + HASH,
            account,
            orders,
            Collections.emptyMap(),
            null,
            Collections.emptyMap(),
            Collections.emptyMap(),
            java.util.Optional.empty(),
            Collections.emptyList(),
            0L,
            0L,
            operationId(),
            attemptId());

    assertEquals(operationId(), snapshot.operationId().orElseThrow(AssertionError::new));
    assertEquals(attemptId(), snapshot.attemptId().orElseThrow(AssertionError::new));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TradingRuntimeSessionV1.CommittedSnapshotV1(
                observation,
                "rev:0:" + HASH,
                account,
                orders,
                Collections.emptyMap(),
                null,
                Collections.emptyMap(),
                Collections.emptyMap(),
                java.util.Optional.empty(),
                Collections.emptyList(),
                0L,
                0L,
                operationId(),
                null));
  }

  private static String operationId() {
    return "sxb-op-v1-" + repeated('a', 64);
  }

  private static String attemptId() {
    return "sxb-attempt-v1-" + repeated('b', 64);
  }

  private static String repeated(char value, int count) {
    StringBuilder output = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      output.append(value);
    }
    return output.toString();
  }

  private static OrderReadViewV1 orderView(
      String orderId, OrderStatus status, CashTradingObservationV1 observation) {
    return new OrderReadViewV1(
        new org.sectorbourse.contracts.order.OrderV2(
            "account-1",
            observation.generationId(),
            orderId,
            "equity:test",
            OrderType.LIMIT,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            status.isTerminal() ? Quantity.ofUnits(0L) : Quantity.ofUnits(3L),
            Price.ofRaw(100_000L),
            null,
            null,
            TimeInForce.GTC,
            status,
            "reservation-1",
            OrderFillPolicy.PARTIAL_CANCEL,
            2L,
            "idem-" + orderId,
            300L,
            1L,
            11L,
            org.sectorbourse.contracts.order.OrderReasonCode.ACCEPTED),
        null,
        Collections.emptyList());
  }

  private static CashTradingAccountReadViewV1 account() {
    CashTradingAccountReadViewV1.LotV1 first =
        new CashTradingAccountReadViewV1.LotV1(
            "lot-a", "equity:test", 1L, 3L, Money.ofMinorUnits(100L), "fill-1");
    CashTradingAccountReadViewV1.LotV1 second =
        new CashTradingAccountReadViewV1.LotV1(
            "lot-b", "equity:test", 2L, 4L, Money.ofMinorUnits(50L), "fill-2");
    CashTradingAccountReadViewV1.PositionV1 position =
        new CashTradingAccountReadViewV1.PositionV1(
            "equity:test", 3L, Money.ofMinorUnits(200L), 2L, Arrays.asList(first, second));
    CashTradingAccountReadViewV1.FillV1 fill =
        new CashTradingAccountReadViewV1.FillV1(
            "fill-1",
            "order-1",
            "equity:test",
            OrderSide.BUY,
            1L,
            3L,
            Quantity.ofUnits(1L),
            Price.ofRaw(100_000L));
    return new CashTradingAccountReadViewV1(
        new CashTradingObservationV1(GenerationId.of(1L), 2L, 9L, 4L, HASH),
        "account-1",
        Money.ofMinorUnits(100L),
        Money.ofMinorUnits(200L),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.ofMinorUnits(300L),
        Collections.singletonList(position),
        Collections.emptyList(),
        Collections.singletonList(fill),
        CashTradingAccountReadViewV1.RealizedPnlV1.available(42L, "TEST"),
        null,
        Long.valueOf(7L),
        HASH);
  }
}
