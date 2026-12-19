/*
 * 测试职责：验证 Rust 权威账户 view 到 Java 终端快照组件的映射闭包。
 * 失败不变量：账本元数据必须进入账户快照，lot 成本必须闭合，成交摘要不得伪造费用或 PnL。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.RustTradingRuntimeMappingV1;
import org.sectorbourse.bootstrap.runtime.TradingFillViewV1;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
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

class RustTradingRuntimeSessionV1MappingTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void mapsAccountLotsFillsAndLedgerMetadata() {
    CashTradingAccountReadViewV1 account = account();

    List<PositionLotV1> positions = RustTradingRuntimeMappingV1.mapPositions(account);
    CashAccountSnapshotV1 cash =
        RustTradingRuntimeMappingV1.mapAccount(
            account, positions, Collections.singletonMap("equity:test", Price.ofRaw(75L)));
    List<TradingFillViewV1> fills = RustTradingRuntimeMappingV1.mapFills(account);

    assertEquals(2, positions.size());
    assertEquals(300L, cash.cash().minorUnits());
    assertEquals(100L, cash.cashFree().minorUnits());
    assertEquals(200L, cash.orderReserved().minorUnits());
    assertEquals(225L, cash.positionValue().minorUnits());
    assertEquals(7L, cash.ledgerVersion().value());
    assertEquals(HASH, cash.ledgerHash());
    assertEquals(1, fills.size());
    assertEquals("order-1", fills.get(0).orderId().get());
    assertFalse(fills.get(0).feeMinorUnits().isPresent());
    assertFalse(fills.get(0).realizedPnlMinorUnits().isPresent());
  }

  @Test
  void excludesTerminalOrdersFromActiveSnapshot() {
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

    List<OrderReadViewV1> mapped = RustTradingRuntimeMappingV1.mapActiveOrders(orders);
    List<OrderReadViewV1> terminalMapped = RustTradingRuntimeMappingV1.mapTerminalOrders(orders);

    assertEquals(1, mapped.size());
    assertEquals("active-order", mapped.get(0).order().orderId());
    assertFalse(mapped.get(0).order().status().isTerminal());
    assertEquals(1, terminalMapped.size());
    assertEquals("terminal-order", terminalMapped.get(0).order().orderId());
    assertTrue(terminalMapped.get(0).order().status().isTerminal());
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
