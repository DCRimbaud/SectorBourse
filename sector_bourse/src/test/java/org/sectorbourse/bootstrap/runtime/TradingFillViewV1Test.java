/*
 * 测试职责：验证终端成交展示视图的正数、代际和可选费用/PnL 边界。
 * 失败不变量：非法 tick、数量、价格或空身份必须拒绝，缺失费用与盈亏只能表达为空。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.persistence.GenerationId;

class TradingFillViewV1Test {
  @Test
  void preservesRequiredFillFieldsAndOptionalAccounting() {
    TradingFillViewV1 view =
        new TradingFillViewV1(
            "fill-1",
            "account-1",
            new GenerationId("0000000001"),
            "order-1",
            "equity:test",
            OrderSide.BUY,
            2L,
            7L,
            Quantity.ofUnits(10L),
            Price.ofRaw(100_000L),
            Long.valueOf(2L),
            null,
            "TEST");

    assertEquals("fill-1", view.fillId());
    assertEquals("order-1", view.orderId().orElseThrow(AssertionError::new));
    assertEquals(2L, view.gameDay());
    assertEquals(7L, view.transactionTick());
    assertEquals(10L, view.quantity().units());
    assertEquals(100_000L, view.fillPrice().raw());
    assertEquals(2L, view.feeMinorUnits().getAsLong());
    assertFalse(view.realizedPnlMinorUnits().isPresent());
  }

  @Test
  void invalidPositiveFieldsAndIdentityFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TradingFillViewV1(
                "",
                "account-1",
                new GenerationId("0000000001"),
                null,
                "equity:test",
                OrderSide.BUY,
                1L,
                0L,
                Quantity.ofUnits(1L),
                Price.ofRaw(100_000L),
                null,
                null,
                "TEST"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TradingFillViewV1(
                "fill-1",
                "account-1",
                new GenerationId("0000000001"),
                null,
                "equity:test",
                OrderSide.BUY,
                1L,
                -1L,
                Quantity.ofUnits(1L),
                Price.ofRaw(100_000L),
                null,
                null,
                "TEST"));
  }

  @Test
  void equalityIncludesOptionalAccountingEvidence() {
    TradingFillViewV1 first = fill(null);
    TradingFillViewV1 second = fill(Long.valueOf(5L));

    assertEquals(
        first,
        new TradingFillViewV1(
            "fill-1",
            "account-1",
            new GenerationId("0000000001"),
            null,
            "equity:test",
            OrderSide.BUY,
            1L,
            1L,
            Quantity.ofUnits(2L),
            Price.ofRaw(100_000L),
            null,
            null,
            "TEST"));
    assertFalse(first.equals(second));
  }

  private static TradingFillViewV1 fill(Long realizedPnl) {
    return new TradingFillViewV1(
        "fill-1",
        "account-1",
        new GenerationId("0000000001"),
        null,
        "equity:test",
        OrderSide.BUY,
        1L,
        1L,
        Quantity.ofUnits(2L),
        Price.ofRaw(100_000L),
        null,
        realizedPnl,
        "TEST");
  }
}
