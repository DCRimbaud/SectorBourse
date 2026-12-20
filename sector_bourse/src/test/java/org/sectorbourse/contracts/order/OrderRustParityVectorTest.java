/*
 * 测试职责：用共享 Rust fixture 验证订单策略、订单转换、预留和命令构造的当前契约。
 * 边界：只读取确定性 fixture 与不可变契约值，不访问游戏或正式存档。
 */
package org.sectorbourse.contracts.order;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

class OrderRustParityVectorTest {
  @Test
  void sharedPolicyOrderAndReservationMatchRustValues() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/order/order-v1.properties");
    GenerationId generation = new GenerationId(fixture.getProperty("generation"));
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            fixture.getProperty("policyId"),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("priceBufferBpsMinor"))),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("impactBufferBpsMinor"))),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("feeRateBpsMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("minimumFeeMinor"))));
    assertEquals(fixture.getProperty("expectedPolicyHash"), policy.policyHash());
    OrderReservationPolicyV1 nonZeroPolicy =
        new OrderReservationPolicyV1(
            fixture.getProperty("policyId"),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("nonZeroPriceBufferBpsMinor"))),
            RateBps.ofMinorUnits(
                Long.parseLong(fixture.getProperty("nonZeroImpactBufferBpsMinor"))),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("nonZeroFeeRateBpsMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("nonZeroMinimumFeeMinor"))));
    assertEquals(fixture.getProperty("expectedNonZeroPolicyHash"), nonZeroPolicy.policyHash());

    OrderV2 order =
        new OrderV2(
            fixture.getProperty("accountId"),
            generation,
            fixture.getProperty("orderId"),
            fixture.getProperty("instrumentId"),
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("remainingQuantity"))),
            null,
            null,
            null,
            TimeInForce.DAY,
            OrderStatus.ACTIVE,
            fixture.getProperty("reservationId"),
            OrderFillPolicy.PARTIAL_CANCEL,
            Long.parseLong(fixture.getProperty("version")),
            fixture.getProperty("idempotencyKey"),
            Long.parseLong(fixture.getProperty("createdMoment")),
            Long.parseLong(fixture.getProperty("sequenceNo")),
            Long.parseLong(fixture.getProperty("globalSequenceNo")),
            OrderReasonCode.ACCEPTED);
    OrderV2 observed = order.observe(OrderReasonCode.LIQUIDITY_STALL);
    OrderV2 partial =
        observed.transition(
            Quantity.ofUnits(1L),
            OrderStatus.PARTIALLY_FILLED,
            order.reservationId().orElse(null),
            OrderReasonCode.ACCEPTED);
    OrderV2 completed =
        partial.transition(
            Quantity.ofUnits(0L), OrderStatus.COMPLETED, null, OrderReasonCode.COMPLETED);
    assertEquals(order.version() + 3L, completed.version());

    ReservationV1 reservation =
        new ReservationV1(
            fixture.getProperty("reservationId"),
            fixture.getProperty("accountId"),
            generation,
            fixture.getProperty("orderId"),
            fixture.getProperty("instrumentId"),
            ReservationKind.OPEN_CASH_BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("reservationQuantity"))),
            Price.ofRaw(Long.parseLong(fixture.getProperty("referencePriceRaw"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("marginMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("feeBufferMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("impactBufferMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("cashBufferMinor"))),
            policy.policyId(),
            policy.policyHash(),
            Long.parseLong(fixture.getProperty("version")),
            Long.parseLong(fixture.getProperty("createdMoment")),
            ReservationState.HELD);
    assertEquals(
        Long.parseLong(fixture.getProperty("expectedReservationTotalMinor")),
        reservation.totalCashReservation().minorUnits());
    assertEquals(2L, reservation.withState(ReservationState.RELEASED).reservationVersion());

    new OrderSubmissionCommandV1(
        fixture.getProperty("accountId"),
        fixture.getProperty("instrumentId"),
        OrderType.MARKET,
        OrderSide.BUY,
        Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
        null,
        null,
        null,
        TimeInForce.DAY,
        generation,
        fixture.getProperty("idempotencyKey"),
        Long.parseLong(fixture.getProperty("createdMoment")),
        Long.parseLong(fixture.getProperty("globalSequenceNo")));
    new OrderEventV1(
        fixture.getProperty("eventId"),
        fixture.getProperty("orderId"),
        Long.parseLong(fixture.getProperty("eventSequence")),
        null,
        OrderStatus.ACTIVE,
        Long.parseLong(fixture.getProperty("createdMoment")),
        fixture.getProperty("attemptId"),
        Money.ofMinorUnits(Long.parseLong(fixture.getProperty("reservationDeltaMinor"))),
        null,
        OrderReasonCode.ACCEPTED,
        fixture.getProperty("correlationId"),
        fixture.getProperty("snapshotHash"));
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }
}
