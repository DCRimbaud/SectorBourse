/*
 * 测试职责：验证账户账本流水只读 DTO 精确保留 Rust 投影顺序与字段。
 * 边界：字段校验已由 Rust committed 投影负责，Java 不再复制第二套状态机。
 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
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
  void accountViewCopiesRustDailyHistoryAndEntryRejectsInvalidFields() {
    AccountDailyHistoryEntryV1 first = new AccountDailyHistoryEntryV1(4L, -30L, 0L, 5L, -35L, 1L);
    AccountDailyHistoryEntryV1 second =
        new AccountDailyHistoryEntryV1(5L, 150L, 60L, 12L, 198L, 2L);
    ArrayList<AccountDailyHistoryEntryV1> source =
        new ArrayList<AccountDailyHistoryEntryV1>(Arrays.asList(first, second));
    CashTradingAccountReadViewV1 view = viewWithHistory(source);

    assertEquals(Arrays.asList(first, second), view.dailyHistory());
    assertEquals(198L, view.dailyHistory().get(1).netPnlMinorDelta());
    source.clear();
    assertEquals(2, view.dailyHistory().size());
    assertThrows(
        IllegalArgumentException.class,
        () -> new AccountDailyHistoryEntryV1(-1L, 0L, 0L, 0L, 0L, 0L));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AccountDailyHistoryEntryV1(1L, 0L, 0L, 0L, 0L, -1L));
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

  private static CashTradingAccountReadViewV1 viewWithHistory(
      java.util.List<AccountDailyHistoryEntryV1> dailyHistory) {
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
        Collections.<AccountLedgerEventV1>emptyList(),
        AccountUnrealizedPnlReadViewV1.unavailable(),
        Collections.<CompanyLifecycleTerminalStatusReadViewV1>emptyList(),
        dailyHistory);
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
