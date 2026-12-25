/* 测试职责：验证 Rust 风险账户投影 DTO 精确保留计数、风险结果和借券集合。 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;

class RiskAccountProjectionReadViewV1Test {
  @Test
  void preservesRustCountsAndBorrowProjectionFields() {
    RiskAccountProjectionReadViewV1 projection =
        new RiskAccountProjectionReadViewV1(
            StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            false,
            2L,
            0L,
            0L);

    assertFalse(projection.riskSnapshot().isPresent());
    assertEquals(
        java.util.Optional.of(StockRiskReasonCodeV1.MISSING_MARK), projection.unavailableReason());
    assertTrue(projection.riskPositions().isEmpty());
    assertTrue(projection.borrowPools().isEmpty());
    assertTrue(projection.borrowContracts().isEmpty());
    assertFalse(projection.borrowDataUnavailable());
    assertEquals(2L, projection.activeRiskOrderCount());
    assertEquals(0L, projection.recalledContractCount());
    assertEquals(0L, projection.buyInRequiredContractCount());
  }
}
