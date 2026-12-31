/*
 * 测试职责：验证 ABI57 typed 响应中的季度财务柱被完整映射到只读视图。
 * 边界：只使用内存生成 DTO 与查询值对象，不加载 DLL、不启动游戏或读写存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import sxb.protocol.SxbCompanyValuationFinancialMetricViewV1T;
import sxb.protocol.SxbCompanyValuationFinancialProjectionViewV1T;
import sxb.protocol.SxbCompanyValuationQuarterFinancialBarViewV1T;
import sxb.protocol.SxbCompanyValuationSignalBalanceViewV1T;
import sxb.protocol.SxbCompanyValuationValuationGapViewV1T;
import sxb.protocol.SxbOp057ReadCompanyValuationResultV1T;

class LiveRuntimeDomainTypedMappingCompanyValuationTest {
  @Test
  void mapsQuarterlyBarsWithoutRecomputingFinancialValues() {
    CompanyValuationQueryV1 query =
        new CompanyValuationQueryV1(
            "equity:a",
            EconomySectorRoleV1.MANUFACTURING,
            new CompanyValuationQueryV1.MetricV1(400, 2, 2),
            new CompanyValuationQueryV1.MetricV1(200, 2, 2),
            359L,
            Collections.emptyList(),
            10_000_000L,
            1_000L,
            100_000_000L,
            Price.ofRaw(1L),
            Price.ofRaw(100L),
            CompanyValuationQueryV1.DisruptionV1.empty());

    SxbCompanyValuationFinancialMetricViewV1T income =
        new SxbCompanyValuationFinancialMetricViewV1T();
    income.setKnownSumMinorUnits(400L);
    income.setSourceCount(2L);
    income.setPresentSourceCount(2L);
    income.setHasCompleteSumMinorUnits(true);
    income.setCompleteSumMinorUnits(400L);
    SxbCompanyValuationFinancialMetricViewV1T upkeep =
        new SxbCompanyValuationFinancialMetricViewV1T();
    upkeep.setKnownSumMinorUnits(200L);
    upkeep.setSourceCount(2L);
    upkeep.setPresentSourceCount(2L);
    upkeep.setHasCompleteSumMinorUnits(true);
    upkeep.setCompleteSumMinorUnits(200L);
    SxbCompanyValuationQuarterFinancialBarViewV1T q4 =
        new SxbCompanyValuationQuarterFinancialBarViewV1T();
    q4.setQuarterIndex(3L);
    q4.setAsOfGameDay(359L);
    q4.setIncomeCompleteSumMinorUnits(500L);
    q4.setUpkeepCompleteSumMinorUnits(250L);
    q4.setOperatingResultMinorUnits(250L);
    SxbCompanyValuationFinancialProjectionViewV1T financial =
        new SxbCompanyValuationFinancialProjectionViewV1T();
    financial.setIncome(income);
    financial.setUpkeep(upkeep);
    financial.setQuarterlyBars(new SxbCompanyValuationQuarterFinancialBarViewV1T[] {q4});
    SxbCompanyValuationValuationGapViewV1T gap = new SxbCompanyValuationValuationGapViewV1T();
    gap.setAvailable(false);
    gap.setUnavailableReason("INSUFFICIENT_COVERAGE");
    SxbCompanyValuationSignalBalanceViewV1T signals = new SxbCompanyValuationSignalBalanceViewV1T();
    SxbOp057ReadCompanyValuationResultV1T response = new SxbOp057ReadCompanyValuationResultV1T();
    response.setInstrumentId("equity:a");
    response.setFinancial(financial);
    response.setValuationGap(gap);
    response.setSignalBalance(signals);

    CompanyValuationReadViewV1 mapped =
        LiveRuntimeDomainTypedMappingV1.typedCompanyValuation(response, query);

    assertFalse(mapped.valuationGap().isPresent());
    assertEquals(1, mapped.financial().quarterlyBars().size());
    CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar =
        mapped.financial().quarterlyBars().get(0);
    assertEquals(3L, bar.quarterIndex());
    assertEquals(359L, bar.asOfGameDay());
    assertEquals(500L, bar.incomeCompleteSumMinorUnits());
    assertEquals(250L, bar.upkeepCompleteSumMinorUnits());
    assertEquals(250L, bar.operatingResultMinorUnits());
    assertEquals(4, bar.calendarQuarterNumber());
    assertTrue(mapped.financial().quarterlyBars() != null);
  }
}
