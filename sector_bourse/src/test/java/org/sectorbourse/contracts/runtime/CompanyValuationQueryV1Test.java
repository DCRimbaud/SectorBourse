/*
 * 测试职责：验证公司估值查询与只读结果载体只复制 Rust 输出并拒绝不一致字段。
 * 边界：不计算财务、参考价、估值缺口或收敛，不读取游戏、存档或 UI。
 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.market.Price;

class CompanyValuationQueryV1Test {
  @Test
  void copiesRawInputsAndCombinedRustReadViews() {
    CompanyValuationQueryV1 query =
        new CompanyValuationQueryV1(
            "equity:aaa",
            EconomySectorRoleV1.MANUFACTURING,
            new CompanyValuationQueryV1.MetricV1(3_600_000_000L, 2, 2),
            new CompanyValuationQueryV1.MetricV1(1_200_000_000L, 2, 1),
            40L,
            Collections.singletonList(
                new CompanyValuationQueryV1.SignalV1("event.test", 40L, 2, 25_000L, 800_000L)),
            10_000_000L,
            6_300_000_000L,
            20_000_000_000L,
            Price.ofRaw(100L),
            Price.ofRaw(19_000_000L),
            CompanyValuationQueryV1.DisruptionV1.empty());

    assertEquals("equity:aaa", query.instrumentId());
    assertEquals(EconomySectorRoleV1.MANUFACTURING, query.role());
    assertEquals(3_600_000_000L, query.income().knownSumMinorUnits());
    assertEquals(1, query.upkeep().presentSourceCount());
    assertFalse(query.disruption().fullyComplete());
    assertFalse(query.disruption().knownTotalExposureMinorUnits().isPresent());
    assertEquals(40L, query.gameDay());
    assertEquals(1, query.signals().size());
    assertEquals("event.test", query.signals().get(0).sourceId());

    CompanyFinancialProjectionReadViewV1 financial =
        new CompanyFinancialProjectionReadViewV1(
            new CompanyFinancialProjectionReadViewV1.MetricV1(
                3_750_000_000_000L, 2, 2, Long.valueOf(3_750_000_000_000L)),
            new CompanyFinancialProjectionReadViewV1.MetricV1(5_625_000_000_000L, 2, 1, null),
            null,
            Long.valueOf(100_000_000_000_000L),
            Long.valueOf(60_000_000_000_000L),
            Long.valueOf(10_000_000L),
            false,
            null,
            null,
            null,
            null,
            null,
            null);
    CompanyValuationGapReadViewV1 gap =
        new CompanyValuationGapReadViewV1(Price.ofRaw(20_000_000L), 52_632L, 2_632L);
    CompanyValuationReadViewV1 combined =
        new CompanyValuationReadViewV1(
            financial,
            Optional.of(gap),
            new CompanyValuationReadViewV1.SignalBalanceV1(
                520_000L, 40_000L, 1, 1, 1, 3, true, 500_000L));

    assertEquals(financial, combined.financial());
    assertEquals(Optional.of(gap), combined.valuationGap());
    assertEquals(520_000L, combined.signalBalance().bullishWeightRaw());
    assertEquals(40_000L, combined.signalBalance().bearishWeightRaw());
    assertEquals(
        3_750_000_000_000L, combined.financial().income().completeSumMinorUnits().getAsLong());
    assertTrue(combined.financial().assetBaseMinorUnits().isPresent());
  }

  @Test
  void rejectsInconsistentQueryAndReadViewFields() {
    assertThrows(
        IllegalArgumentException.class, () -> new CompanyValuationQueryV1.MetricV1(1L, 1, 2));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CompanyFinancialProjectionReadViewV1.MetricV1(100L, 1, 1, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CompanyFinancialProjectionReadViewV1.MetricV1(100L, 1, 1, 90L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CompanyFinancialProjectionReadViewV1(
                new CompanyFinancialProjectionReadViewV1.MetricV1(100L, 1, 1, 100L),
                new CompanyFinancialProjectionReadViewV1.MetricV1(50L, 1, 1, 50L),
                null,
                null,
                null,
                Long.valueOf(1_000L),
                true,
                null,
                null,
                null,
                null,
                null,
                null));
  }
}
