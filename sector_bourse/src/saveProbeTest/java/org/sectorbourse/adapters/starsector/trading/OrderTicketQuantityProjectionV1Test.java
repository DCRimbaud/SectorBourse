/*
 * 测试职责：验证订单数量与现金预占投影的请求序列化、严格响应解析和失败关闭。
 * 边界：纯协议值测试，不启动游戏、不读取账户或存档，也不在 Java 重算业务规则。
 */
package org.sectorbourse.adapters.starsector.trading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;

class OrderTicketQuantityProjectionV1Test {
  @Test
  void serializesQuantityAndCashInputsAndParsesProjectedResponse() {
    AtomicReference<String> captured = new AtomicReference<String>();
    OrderTicketQuantityProjectionV1 projection =
        new OrderTicketQuantityProjectionV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            "cash-reservation-v1",
            RateBps.ofBps(50L),
            RateBps.ofBps(100L),
            RateBps.ofBps(10L),
            Money.ofCredits(1L));
    OrderTicketQuantityProjectionV1.CashReservationInputV1 financing =
        new OrderTicketQuantityProjectionV1.CashReservationInputV1(
            Price.ofRaw(100_000L),
            10_000L,
            RateBps.ofBps(20L),
            policy,
            RateBps.ofBps(800L),
            Long.valueOf(100_000_000L));

    OrderTicketQuantityProjectionV1.ProjectionV1 result =
        projection.project(OrderSide.BUY, 100L, 250L, Long.valueOf(44_444L), financing);

    String request = captured.get();
    assertTrue(request.contains("\"side\":\"BUY\""));
    assertTrue(request.contains("\"lotSizeUnits\":100"));
    assertTrue(request.contains("\"quantityUnits\":250"));
    assertTrue(request.contains("\"rawMaximumUnits\":44444"));
    assertTrue(request.contains("\"policyId\":\"cash-reservation-v1\""));
    assertTrue(request.contains("\"priceBufferBpsMinorUnits\":500000"));
    assertTrue(request.contains("\"spendableCashMinorUnits\":100000000"));

    assertEquals(100L, result.minimumQuantityUnits());
    assertEquals(100L, result.quantityStepUnits());
    assertFalse(result.requestedQuantityValid());
    assertEquals(300L, result.normalizedQuantityUnits());
    assertEquals(Long.valueOf(44_400L), result.boundedMaximumBuyQuantityUnits());
    assertEquals(Long.valueOf(500L), result.maximumAffordableCashBuyQuantityUnits());
    assertEquals(101_000L, result.cashReservation().principalMinorUnits());
    assertEquals(10_000L, result.cashReservation().feeMinorUnits());
    assertEquals(1_000L, result.cashReservation().impactMinorUnits());
    assertEquals(112_000L, result.cashReservation().totalMinorUnits());
  }

  @Test
  void nullOptionalInputsSerializeAsExplicitNull() {
    String request =
        OrderTicketQuantityProjectionV1.requestJson(OrderSide.SELL, 100L, 1L, null, null);
    assertTrue(request.contains("\"side\":\"SELL\""));
    assertTrue(request.contains("\"rawMaximumUnits\":null"));
    assertTrue(request.contains("\"cashReservation\":null"));
  }

  @Test
  void sellProjectionLeavesCashFieldsAbsent() {
    OrderTicketQuantityProjectionV1.ProjectionV1 result =
        OrderTicketQuantityProjectionV1.parseResponse(
            "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                + "\"minimumQuantityUnits\":1,\"quantityStepUnits\":1,"
                + "\"requestedQuantityValid\":true,\"normalizedQuantityUnits\":1,"
                + "\"boundedMaximumBuyQuantityUnits\":null,\"cashReservation\":null,"
                + "\"maximumAffordableCashBuyQuantityUnits\":null,\"diagnosticCode\":null}");
    assertNull(result.boundedMaximumBuyQuantityUnits());
    assertNull(result.cashReservation());
    assertNull(result.maximumAffordableCashBuyQuantityUnits());
  }

  @Test
  void rejectedAndMalformedResponsesFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OrderTicketQuantityProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"minimumQuantityUnits\":null,\"quantityStepUnits\":null,"
                    + "\"requestedQuantityValid\":null,\"normalizedQuantityUnits\":null,"
                    + "\"boundedMaximumBuyQuantityUnits\":null,\"cashReservation\":null,"
                    + "\"maximumAffordableCashBuyQuantityUnits\":null,"
                    + "\"diagnosticCode\":\"SXB-ORDER-TICKET-LOT\"}"));
    assertThrows(
        IllegalStateException.class, () -> OrderTicketQuantityProjectionV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            OrderTicketQuantityProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"minimumQuantityUnits\":100,\"quantityStepUnits\":100,"
                    + "\"requestedQuantityValid\":true,\"normalizedQuantityUnits\":100,"
                    + "\"boundedMaximumBuyQuantityUnits\":null,"
                    + "\"cashReservation\":{\"principalMinorUnits\":100,"
                    + "\"feeMinorUnits\":1,\"impactMinorUnits\":2,"
                    + "\"totalMinorUnits\":999},"
                    + "\"maximumAffordableCashBuyQuantityUnits\":null,"
                    + "\"diagnosticCode\":null}"));
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
        + "\"minimumQuantityUnits\":100,\"quantityStepUnits\":100,"
        + "\"requestedQuantityValid\":false,\"normalizedQuantityUnits\":300,"
        + "\"boundedMaximumBuyQuantityUnits\":44400,"
        + "\"cashReservation\":{\"principalMinorUnits\":101000,"
        + "\"feeMinorUnits\":10000,\"impactMinorUnits\":1000,"
        + "\"totalMinorUnits\":112000},"
        + "\"maximumAffordableCashBuyQuantityUnits\":500,\"diagnosticCode\":null}";
  }
}
