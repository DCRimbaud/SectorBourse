/*
 * 职责：第 3A 阶段账户和订单合约的公共边界测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.CashFillExecutionResultV1;
import org.sectorbourse.contracts.order.CashFillExecutionStatusV1;
import org.sectorbourse.contracts.order.OrderObservationCommandV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 第 3A 阶段账户和订单合约的公共边界测试。 */
class Stage3AContractTest {
  private static final GenerationId GENERATION_ID = new GenerationId("0000000001");

  @Test
  void cashSnapshotRequiresReconciledFreeAndReservedCash() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CashAccountSnapshotV1(
                "account",
                LedgerPartitionVersion.of(2L),
                repeat('a'),
                Money.ofCredits(10L),
                Money.ofCredits(9L),
                Money.ofCredits(0L),
                Money.zero(),
                Money.ofCredits(9L)));
    assertEquals(
        Money.ofCredits(10L),
        new CashAccountSnapshotV1(
                "account",
                LedgerPartitionVersion.of(2L),
                repeat('a'),
                Money.ofCredits(10L),
                Money.ofCredits(9L),
                Money.ofCredits(1L),
                Money.zero(),
                Money.ofCredits(9L))
            .cash());
  }

  @Test
  void mvpPositionLotRejectsNonPositiveQuantityAndCost() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new PositionLotV1("lot", "equity:A", 0L, 1L, Money.ofCredits(1L), "fill"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PositionLotV1("lot", "equity:A", 1L, 1L, Money.zero(), "fill"));
  }

  @Test
  void orderRejectsUnsupportedFillPolicyAndPriceShape() {
    assertThrows(
        IllegalArgumentException.class,
        () -> order(OrderFillPolicy.REMAINING_ACTIVE, null, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> order(OrderFillPolicy.PARTIAL_CANCEL, Price.ofRaw(100L), null, null));
  }

  @Test
  void fillResultCannotExposeSuccessWithoutOrder() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CashFillExecutionResultV1(
                CashFillExecutionStatusV1.COMMITTED,
                (OrderReadViewV1) null,
                OrderReasonCode.COMPLETED));
  }

  @Test
  void observationCannotForgePartialFillOrTerminalStatuses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OrderObservationCommandV1(
                "account",
                "order",
                1L,
                GENERATION_ID,
                OrderStatus.PARTIALLY_FILLED,
                OrderReasonCode.FILL_REPLAYED,
                1L,
                "attempt",
                repeat('b')));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OrderObservationCommandV1(
                "account",
                "order",
                1L,
                GENERATION_ID,
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                1L,
                "attempt",
                repeat('b')));
  }

  @Test
  void orderTransitionMatrixRejectsIllegalAndTerminalEdges() {
    OrderV2 active = order(OrderFillPolicy.PARTIAL_CANCEL, null, null, null);
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          OrderV2 ignored =
              active.transition(
                  active.remainingQuantity(),
                  OrderStatus.PENDING_TRIGGER,
                  active.reservationId().orElse(null),
                  OrderReasonCode.PENDING_TRIGGER);
          assertEquals(active, ignored);
        });
    assertEquals(2L, active.observe(OrderReasonCode.LIQUIDITY_STALL).version());

    OrderV2 completed =
        active.transition(
            Quantity.ofUnits(0L),
            OrderStatus.COMPLETED,
            active.reservationId().orElse(null),
            OrderReasonCode.COMPLETED);
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          OrderV2 ignored =
              completed.transition(
                  Quantity.ofUnits(0L),
                  OrderStatus.CANCELLED,
                  completed.reservationId().orElse(null),
                  OrderReasonCode.USER_CANCELLED);
          assertEquals(completed, ignored);
        });
  }

  @Test
  void reservationTransitionMatrixRejectsTerminalReuse() {
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            "cash-reservation-v1",
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            Money.zero());
    ReservationV1 held =
        new ReservationV1(
            "reservation",
            "account",
            GENERATION_ID,
            "order",
            "equity:A",
            ReservationKind.CLOSE_LONG,
            Quantity.ofUnits(1L),
            Price.ofRaw(10000L),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            policy.policyId(),
            policy.policyHash(),
            1L,
            1L,
            ReservationState.HELD);
    ReservationV1 released = held.withState(ReservationState.RELEASED);
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          ReservationV1 ignored = released.withState(ReservationState.CONSUMED);
          assertEquals(released, ignored);
        });
  }

  @Test
  void reservationPolicyRejectsNegativeFeeAndBuffers() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OrderReservationPolicyV1(
                "invalid-policy",
                RateBps.ofMinorUnits(0L),
                RateBps.ofMinorUnits(0L),
                RateBps.ofMinorUnits(-1L),
                Money.zero()));
  }

  private static OrderV2 order(
      OrderFillPolicy fillPolicy, Price limit, Price trigger, RateBps protection) {
    return new OrderV2(
        "account",
        GENERATION_ID,
        "order",
        "equity:A",
        OrderType.MARKET,
        OrderSide.BUY,
        Quantity.ofUnits(2L),
        Quantity.ofUnits(2L),
        limit,
        trigger,
        protection,
        TimeInForce.DAY,
        OrderStatus.ACTIVE,
        "res",
        fillPolicy,
        1L,
        "idem",
        1L,
        1L,
        1L,
        OrderReasonCode.ACCEPTED);
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
