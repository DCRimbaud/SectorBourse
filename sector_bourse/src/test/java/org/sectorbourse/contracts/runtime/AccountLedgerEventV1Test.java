/*
 * 测试职责：验证账户账本流水投影的字段校验、稳定倒序和重复身份拒绝。
 * 失败不变量：非法 tick、空白身份、零数量、重复事件和错误排序均不得进入账户读视图。
 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;

class AccountLedgerEventV1Test {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void accountViewCopiesStableReverseOrderedLedgerEvents() {
    AccountLedgerEventV1 newer = event("event-b", 2L, 1L, "equity:test", 3L);
    AccountLedgerEventV1 older = event("event-a", 1L, 1L, null, null);
    CashTradingAccountReadViewV1 view = view(Arrays.asList(newer, older));

    assertEquals(Arrays.asList(newer, older), view.recentLedgerEvents());
    assertEquals(125L, view.recentLedgerEvents().get(0).cashFreeMinorDelta());
  }

  @Test
  void invalidLedgerEventsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AccountLedgerEventV1(
                "event",
                LedgerTransactionKind.DEPOSIT,
                -1L,
                0L,
                null,
                null,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AccountLedgerEventV1(
                "event",
                LedgerTransactionKind.DEPOSIT,
                1L,
                -1L,
                null,
                null,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L));
    assertThrows(IllegalArgumentException.class, () -> event("event", 1L, 1L, "equity:test", 0L));
    AccountLedgerEventV1 first = event("event-a", 1L, 1L, null, null);
    assertThrows(IllegalArgumentException.class, () -> view(Arrays.asList(first, first)));
    AccountLedgerEventV1 newer = event("event-b", 2L, 1L, null, null);
    assertThrows(IllegalArgumentException.class, () -> view(Arrays.asList(first, newer)));
  }

  private static CashTradingAccountReadViewV1 view(
      java.util.List<AccountLedgerEventV1> ledgerEvents) {
    return new CashTradingAccountReadViewV1(
        new CashTradingObservationV1(GenerationId.of(1L), 1L, 2L, 0L, HASH),
        "account-1",
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Collections.<CashTradingAccountReadViewV1.PositionV1>emptyList(),
        Collections.emptyList(),
        Collections.<CashTradingAccountReadViewV1.FillV1>emptyList(),
        CashTradingAccountReadViewV1.RealizedPnlV1.unavailable("TEST", "not-available"),
        null,
        null,
        null,
        ledgerEvents);
  }

  private static AccountLedgerEventV1 event(
      String eventId, long gameDay, long tick, String instrumentId, Long quantity) {
    return new AccountLedgerEventV1(
        eventId,
        LedgerTransactionKind.DEPOSIT,
        gameDay,
        tick,
        instrumentId,
        quantity,
        125L,
        125L,
        0L,
        0L,
        0L,
        0L,
        0L);
  }
}
