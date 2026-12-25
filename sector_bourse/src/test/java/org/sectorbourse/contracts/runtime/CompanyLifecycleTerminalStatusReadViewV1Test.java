/* 测试职责：验证生命周期终止就绪只读 DTO 原样保留 Rust 计算结果。 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;

class CompanyLifecycleTerminalStatusReadViewV1Test {
  @Test
  void preservesRustProjectionFields() {
    CompanyLifecycleTerminalStatusReadViewV1 blocked =
        new CompanyLifecycleTerminalStatusReadViewV1(
            " equity:test ",
            InstrumentStatus.DELIST_PENDING,
            InstrumentAvailability.HALTED,
            Long.valueOf(100L),
            2L,
            false,
            true,
            Boolean.TRUE,
            Boolean.TRUE,
            Boolean.FALSE,
            Boolean.FALSE,
            false);

    assertEquals(" equity:test ", blocked.instrumentId());
    assertEquals(OptionalLong.of(100L), blocked.positionUnits());
    assertEquals(2L, blocked.activeOrderCount());
    assertTrue(blocked.hasResidualPosition());
    assertTrue(blocked.blockedByActiveOrders());
    assertFalse(blocked.cashSettlementReady());
    assertFalse(blocked.noResidualPosition());
  }
}
