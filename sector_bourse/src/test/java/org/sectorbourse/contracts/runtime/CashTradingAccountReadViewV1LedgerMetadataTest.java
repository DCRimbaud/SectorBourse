/*
 * 测试职责：验证 Rust 账户读视图可显式携带账本版本和哈希，并拒绝不完整元数据。
 * 失败不变量：版本与哈希必须同时存在；缺失时保持 NOT_MATERIALIZED。
 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;

class CashTradingAccountReadViewV1LedgerMetadataTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void materializesLedgerVersionAndHashTogether() {
    CashTradingAccountReadViewV1 view = view(Long.valueOf(7L), HASH);

    assertEquals(7L, view.ledgerVersion().getAsLong());
    assertEquals(HASH, view.ledgerHash().get());
    assertEquals(CashTradingMaterializationV1.MATERIALIZED, view.ledgerVersionStatus());
    assertEquals(CashTradingMaterializationV1.MATERIALIZED, view.ledgerHashStatus());
  }

  @Test
  void absentLedgerMetadataStaysExplicitlyUnavailable() {
    CashTradingAccountReadViewV1 view = view(null, null);

    assertFalse(view.ledgerVersion().isPresent());
    assertFalse(view.ledgerHash().isPresent());
    assertEquals(CashTradingMaterializationV1.NOT_MATERIALIZED, view.ledgerVersionStatus());
    assertEquals(CashTradingMaterializationV1.NOT_MATERIALIZED, view.ledgerHashStatus());
  }

  @Test
  void incompleteLedgerMetadataFailsClosed() {
    assertThrows(IllegalArgumentException.class, () -> view(Long.valueOf(7L), null));
    assertThrows(IllegalArgumentException.class, () -> view(null, HASH));
    assertThrows(IllegalArgumentException.class, () -> view(Long.valueOf(-1L), HASH));
  }

  private static CashTradingAccountReadViewV1 view(Long ledgerVersion, String ledgerHash) {
    return new CashTradingAccountReadViewV1(
        new CashTradingObservationV1(GenerationId.of(1L), 0L, 0L, 0L, HASH),
        "account-1",
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Collections.<CashTradingAccountReadViewV1.PositionV1>emptyList(),
        Collections.<org.sectorbourse.contracts.order.ReservationV1>emptyList(),
        Collections.<CashTradingAccountReadViewV1.FillV1>emptyList(),
        CashTradingAccountReadViewV1.RealizedPnlV1.unavailable("TEST", "not-available"),
        null,
        ledgerVersion,
        ledgerHash);
  }
}
