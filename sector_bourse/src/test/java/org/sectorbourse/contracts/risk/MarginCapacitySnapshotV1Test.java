/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacitySnapshotV1Test.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacitySnapshotV1Test
 *
 * 职责：
 *   验证保证金容量快照的稳定排序、held 总量重算、身份唯一性、终态字段耦合和 long 边界。
 *
 * 边界与不变量：
 *   测试只构造不可变值，不执行订单、账本、JNI 或物理持久化。
 *
 * 最近修改：2026-12-07 20:39:37 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 保证金容量快照的闭合与确定性测试。 */
class MarginCapacitySnapshotV1Test {
  private static final String POLICY_ID = "stock-risk-retail-2x-v1";
  private static final String POLICY_HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

  @Test
  void normalizesEntryOrderAndRecomputesHeldCapacity() {
    MarginCapacityEntryV1 second = held("reservation-b", "order-b", 2_000L, 4L, 7L);
    MarginCapacityEntryV1 first = held("reservation-a", "order-a", 1_000L, 4L, 7L);
    MarginCapacityEntryV1 released = released("reservation-c", "order-c", 1_500L);

    MarginCapacitySnapshotV1 snapshot = snapshot(second, first, released);
    MarginCapacitySnapshotV1 reversed = snapshot(released, first, second);

    assertEquals(3_000L, snapshot.totalHeld().minorUnits());
    assertEquals("reservation-a", snapshot.entries().get(0).reservationId());
    assertEquals("reservation-b", snapshot.entries().get(1).reservationId());
    assertEquals("reservation-c", snapshot.entries().get(2).reservationId());
    assertEquals(snapshot.stateHash(), reversed.stateHash());
  }

  @Test
  void heldEntryCarriesPartialReleasedCapacityWithoutDoubleCounting() {
    MarginCapacityEntryV1 partial =
        entry(
            "reservation-partial",
            "order-partial",
            1_000L,
            MarginCapacityEntryStatusV1.HELD,
            0L,
            400L,
            null,
            0L,
            "reserve-partial",
            null);

    MarginCapacitySnapshotV1 snapshot = snapshot(partial);

    assertEquals(1_000L, snapshot.entries().get(0).amount().minorUnits());
    assertEquals(400L, snapshot.entries().get(0).releasedAmount().minorUnits());
    assertEquals(600L, snapshot.totalHeld().minorUnits());
  }

  @Test
  void rejectsDuplicateReservationOrderAndCommandIdentities() {
    assertThrows(
        IllegalArgumentException.class,
        () -> snapshot(held("same", "order-a", 1L, 1L, 1L), held("same", "order-b", 1L, 1L, 1L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> snapshot(held("a", "same", 1L, 1L, 1L), held("b", "same", 1L, 1L, 1L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                entry(
                    "a",
                    "order-a",
                    1L,
                    MarginCapacityEntryStatusV1.HELD,
                    0L,
                    0L,
                    null,
                    0L,
                    "same-command",
                    null),
                entry(
                    "b",
                    "order-b",
                    1L,
                    MarginCapacityEntryStatusV1.HELD,
                    0L,
                    0L,
                    null,
                    0L,
                    "same-command",
                    null)));
  }

  @Test
  void rejectsInconsistentTerminalFields() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            entry(
                "r",
                "o",
                1_000L,
                MarginCapacityEntryStatusV1.HELD,
                0L,
                0L,
                8L,
                0L,
                "reserve",
                null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            entry(
                "r",
                "o",
                1_000L,
                MarginCapacityEntryStatusV1.RELEASED,
                0L,
                900L,
                8L,
                1L,
                "reserve",
                "settle"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            entry(
                "r",
                "o",
                1_000L,
                MarginCapacityEntryStatusV1.CONSUMED,
                500L,
                400L,
                8L,
                1L,
                "reserve",
                "settle"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            entry(
                "r",
                "o",
                1_000L,
                MarginCapacityEntryStatusV1.RELEASED,
                0L,
                1_000L,
                6L,
                1L,
                "reserve",
                "settle"));
  }

  @Test
  void acceptsJavaLongMaximumWithoutSaturating() {
    MarginCapacitySnapshotV1 snapshot =
        snapshot(held("maximum", "order-maximum", Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE));

    assertEquals(Long.MAX_VALUE, snapshot.totalHeld().minorUnits());
    assertEquals(Long.MAX_VALUE, snapshot.entries().get(0).amount().minorUnits());
    assertEquals(Long.MAX_VALUE, snapshot.entries().get(0).createdTick());
  }

  @Test
  void rejectsHeldCapacityOverflowAsContractFailure() {
    MarginCapacityEntryV1 first = held("maximum-a", "order-maximum-a", Long.MAX_VALUE, 1L, 1L);
    MarginCapacityEntryV1 second = held("maximum-b", "order-maximum-b", Long.MAX_VALUE, 1L, 1L);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new MarginCapacitySnapshotV1(
                "acct-margin",
                new GenerationId("0000000042"),
                POLICY_ID,
                POLICY_HASH,
                Arrays.asList(first, second),
                Money.zero()));
  }

  private static MarginCapacitySnapshotV1 snapshot(MarginCapacityEntryV1... entries) {
    Money total = Money.zero();
    for (MarginCapacityEntryV1 entry : entries) {
      if (entry.isHeld()) {
        total = total.plus(entry.amount().minus(entry.releasedAmount()));
      }
    }
    return new MarginCapacitySnapshotV1(
        "acct-margin",
        new GenerationId("0000000042"),
        POLICY_ID,
        POLICY_HASH,
        Arrays.asList(entries),
        total);
  }

  private static MarginCapacityEntryV1 held(
      String reservationId,
      String orderId,
      long amount,
      long accountLedgerVersion,
      long createdTick) {
    return entry(
        reservationId,
        orderId,
        amount,
        MarginCapacityEntryStatusV1.HELD,
        0L,
        0L,
        null,
        0L,
        "reserve-" + reservationId,
        null,
        accountLedgerVersion,
        createdTick);
  }

  private static MarginCapacityEntryV1 released(String reservationId, String orderId, long amount) {
    return entry(
        reservationId,
        orderId,
        amount,
        MarginCapacityEntryStatusV1.RELEASED,
        0L,
        amount,
        8L,
        1L,
        "reserve-" + reservationId,
        "settle-" + reservationId);
  }

  private static MarginCapacityEntryV1 entry(
      String reservationId,
      String orderId,
      long amount,
      MarginCapacityEntryStatusV1 status,
      long consumedAmount,
      long releasedAmount,
      Long settlementTick,
      long version,
      String reserveCommandId,
      String settleCommandId) {
    return entry(
        reservationId,
        orderId,
        amount,
        status,
        consumedAmount,
        releasedAmount,
        settlementTick,
        version,
        reserveCommandId,
        settleCommandId,
        4L,
        7L);
  }

  private static MarginCapacityEntryV1 entry(
      String reservationId,
      String orderId,
      long amount,
      MarginCapacityEntryStatusV1 status,
      long consumedAmount,
      long releasedAmount,
      Long settlementTick,
      long version,
      String reserveCommandId,
      String settleCommandId,
      long accountLedgerVersion,
      long createdTick) {
    return new MarginCapacityEntryV1(
        reservationId,
        orderId,
        "eq.margin",
        Money.ofMinorUnits(amount),
        accountLedgerVersion,
        createdTick,
        status,
        Money.ofMinorUnits(consumedAmount),
        Money.ofMinorUnits(releasedAmount),
        settlementTick,
        version,
        reserveCommandId,
        settleCommandId);
  }
}
