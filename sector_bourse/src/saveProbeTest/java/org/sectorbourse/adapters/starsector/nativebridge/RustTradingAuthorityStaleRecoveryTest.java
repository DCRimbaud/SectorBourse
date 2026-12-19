/*
 * 测试职责：验证陈旧但无交易活动的 Rust 快照可以安全按当前 Java 市场时钟重建。
 * 边界：只使用不可变值对象，不加载原生 DLL、不读取存档或游戏进程。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;

class RustTradingAuthorityStaleRecoveryTest {
  private static final String ACCOUNT = "player";
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final CashTradingObservationV1 OBSERVATION =
      new CashTradingObservationV1(GenerationId.of(1L), 4L, 74_160L, 0L, 2L, HASH);

  @Test
  void emptyMatchingAccountCanRebootstrapAtCurrentJavaClock() {
    assertTrue(
        RustTradingAuthorityV1.canSafelyRebootstrap(
            rustAccount(Money.ofMinorUnits(1_000L), Money.zero()),
            emptyOrders(),
            javaAccount(Money.ofMinorUnits(1_000L)),
            true));
  }

  @Test
  void javaActivityOrCashDifferenceBlocksStaleRebootstrap() {
    assertFalse(
        RustTradingAuthorityV1.canSafelyRebootstrap(
            rustAccount(Money.ofMinorUnits(1_000L), Money.zero()),
            emptyOrders(),
            javaAccount(Money.ofMinorUnits(1_000L)),
            false));
    assertFalse(
        RustTradingAuthorityV1.canSafelyRebootstrap(
            rustAccount(Money.ofMinorUnits(900L), Money.zero()),
            emptyOrders(),
            javaAccount(Money.ofMinorUnits(1_000L)),
            true));
  }

  @Test
  void reservedRustCashBlocksStaleRebootstrap() {
    assertFalse(
        RustTradingAuthorityV1.canSafelyRebootstrap(
            rustAccount(Money.ofMinorUnits(1_000L), Money.ofMinorUnits(100L)),
            emptyOrders(),
            javaAccount(Money.ofMinorUnits(1_000L)),
            true));
  }

  private static CashTradingAccountReadViewV1 rustAccount(Money cashFree, Money reserved) {
    return new CashTradingAccountReadViewV1(
        OBSERVATION,
        ACCOUNT,
        cashFree,
        reserved,
        Money.zero(),
        Money.zero(),
        Money.zero(),
        cashFree.plus(reserved),
        Collections.<CashTradingAccountReadViewV1.PositionV1>emptyList(),
        Collections.<org.sectorbourse.contracts.order.ReservationV1>emptyList(),
        Collections.<CashTradingAccountReadViewV1.FillV1>emptyList(),
        CashTradingAccountReadViewV1.RealizedPnlV1.unavailable("TEST", "UNAVAILABLE"),
        null,
        Long.valueOf(1L),
        HASH);
  }

  private static CashTradingOrderReadViewV1 emptyOrders() {
    return new CashTradingOrderReadViewV1(
        OBSERVATION,
        ACCOUNT,
        null,
        null,
        Collections.<CashTradingOrderReadViewV1.SummaryV1>emptyList(),
        Collections.<CashTradingOrderReadViewV1.SummaryV1>emptyList());
  }

  private static CashAccountSnapshotV1 javaAccount(Money cash) {
    return new CashAccountSnapshotV1(
        ACCOUNT, LedgerPartitionVersion.of(1L), HASH, cash, cash, Money.zero(), Money.zero(), cash);
  }
}
