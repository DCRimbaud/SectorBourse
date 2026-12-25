/*
 * 测试职责：验证 ABI143 生成 typed 请求、订单数量投影和失败关闭。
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
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp143ProjectOrderTicketQuantityRequestV1T;
import sxb.protocol.SxbOp143ProjectOrderTicketQuantityResultV1T;
import sxb.protocol.SxbOrderTicketQuantityCashReservationOutputV1T;

class OrderTicketQuantityProjectionV1Test {
  @Test
  void encodesTypedQuantityAndCashInputsAndProjectsResult() {
    AtomicReference<SxbOp143ProjectOrderTicketQuantityRequestV1T> captured =
        new AtomicReference<SxbOp143ProjectOrderTicketQuantityRequestV1T>();
    OrderTicketQuantityProjectionV1 projection =
        new OrderTicketQuantityProjectionV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });
    OrderReservationPolicyV1 policy =
        OrderReservationPolicyV1.fromAuthoritative(
            "cash-reservation-v1",
            RateBps.ofMinorUnits(500_000L),
            RateBps.ofMinorUnits(1_000_000L),
            RateBps.ofMinorUnits(100_000L),
            Money.ofCredits(1L),
            repeat('a'));
    OrderTicketQuantityProjectionV1.CashReservationInputV1 financing =
        new OrderTicketQuantityProjectionV1.CashReservationInputV1(
            Price.ofRaw(100_000L),
            10_000L,
            RateBps.ofMinorUnits(200_000L),
            policy,
            RateBps.ofMinorUnits(8_000_000L),
            Long.valueOf(100_000_000L));

    OrderTicketQuantityProjectionV1.ProjectionV1 result =
        projection.project(OrderSide.BUY, 100L, 250L, Long.valueOf(44_444L), financing);

    SxbOp143ProjectOrderTicketQuantityRequestV1T request = captured.get();
    assertEquals(143, LiveOperation.PROJECT_ORDER_TICKET_QUANTITY);
    assertEquals("BUY", request.getSide());
    assertEquals(100L, request.getLotSizeUnits());
    assertEquals(250L, request.getQuantityUnits());
    assertTrue(request.getHasRawMaximumUnits());
    assertEquals(44_444L, request.getRawMaximumUnits());
    assertEquals("cash-reservation-v1", request.getCashReservation().getPolicyId());
    assertEquals(500_000L, request.getCashReservation().getPriceBufferBpsMinorUnits());
    assertEquals(100_000_000L, request.getCashReservation().getSpendableCashMinorUnits());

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
  void absentOptionalInputsStayExplicitlyAbsentInTypedRequest() {
    SxbOp143ProjectOrderTicketQuantityRequestV1T request =
        OrderTicketQuantityProjectionV1.encodeRequest(OrderSide.SELL, 100L, 1L, null, null);
    assertEquals("SELL", request.getSide());
    assertFalse(request.getHasRawMaximumUnits());
    assertNull(request.getCashReservation());
  }

  @Test
  void sellProjectionLeavesCashFieldsAbsent() {
    SxbOp143ProjectOrderTicketQuantityResultV1T result =
        new SxbOp143ProjectOrderTicketQuantityResultV1T();
    result.setHasMinimumQuantityUnits(true);
    result.setMinimumQuantityUnits(1L);
    result.setHasQuantityStepUnits(true);
    result.setQuantityStepUnits(1L);
    result.setHasRequestedQuantityValid(true);
    result.setRequestedQuantityValid(true);
    result.setHasNormalizedQuantityUnits(true);
    result.setNormalizedQuantityUnits(1L);
    OrderTicketQuantityProjectionV1.ProjectionV1 projection =
        OrderTicketQuantityProjectionV1.parseResponse(response(LiveStatus.PROJECTED, result));
    assertNull(projection.boundedMaximumBuyQuantityUnits());
    assertNull(projection.cashReservation());
    assertNull(projection.maximumAffordableCashBuyQuantityUnits());
  }

  @Test
  void rejectedAndInconsistentResponsesFailClosed() {
    ResponseEnvelopeV1T rejected =
        response(LiveStatus.INVALID_INPUT, new SxbOp143ProjectOrderTicketQuantityResultV1T());
    rejected.setDiagnosticCode("SXB-ORDER-TICKET-LOT");
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () -> OrderTicketQuantityProjectionV1.parseResponse(rejected));
    assertEquals("SXB-ORDER-TICKET-LOT", diagnostic.getMessage());

    assertThrows(
        IllegalStateException.class,
        () ->
            OrderTicketQuantityProjectionV1.parseResponse(
                response(LiveStatus.PROJECTED, new SxbOp143ProjectOrderTicketQuantityResultV1T())));

    ResponseEnvelopeV1T inconsistent = projectedResponse();
    inconsistent
        .getHighResult()
        .asSxbOp143ProjectOrderTicketQuantityResultV1()
        .getCashReservation()
        .setTotalMinorUnits(999L);
    assertThrows(
        IllegalStateException.class,
        () -> OrderTicketQuantityProjectionV1.parseResponse(inconsistent));
  }

  private static ResponseEnvelopeV1T projectedResponse() {
    SxbOp143ProjectOrderTicketQuantityResultV1T result =
        new SxbOp143ProjectOrderTicketQuantityResultV1T();
    result.setHasMinimumQuantityUnits(true);
    result.setMinimumQuantityUnits(100L);
    result.setHasQuantityStepUnits(true);
    result.setQuantityStepUnits(100L);
    result.setHasRequestedQuantityValid(true);
    result.setRequestedQuantityValid(false);
    result.setHasNormalizedQuantityUnits(true);
    result.setNormalizedQuantityUnits(300L);
    result.setHasBoundedMaximumBuyQuantityUnits(true);
    result.setBoundedMaximumBuyQuantityUnits(44_400L);
    SxbOrderTicketQuantityCashReservationOutputV1T cash =
        new SxbOrderTicketQuantityCashReservationOutputV1T();
    cash.setPrincipalMinorUnits(101_000L);
    cash.setFeeMinorUnits(10_000L);
    cash.setImpactMinorUnits(1_000L);
    cash.setTotalMinorUnits(112_000L);
    result.setCashReservation(cash);
    result.setHasMaximumAffordableCashBuyQuantityUnits(true);
    result.setMaximumAffordableCashBuyQuantityUnits(500L);
    return response(LiveStatus.PROJECTED, result);
  }

  private static ResponseEnvelopeV1T response(
      int status, SxbOp143ProjectOrderTicketQuantityResultV1T result) {
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_ORDER_TICKET_QUANTITY, status, null, result);
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
