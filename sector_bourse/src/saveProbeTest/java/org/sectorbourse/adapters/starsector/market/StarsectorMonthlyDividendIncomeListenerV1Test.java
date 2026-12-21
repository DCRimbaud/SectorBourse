/*
 * 测试职责：验证月度股息写入原版月报后只计入一次，并校验月初索引学习和月末刷新判定。
 * 边界：使用真实 MonthlyReport API 形状但不启动游戏、不读取存档、不修改钱包。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.campaign.econ.MonthlyReport.FDNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;

class StarsectorMonthlyDividendIncomeListenerV1Test {
  @Test
  void groupAndLeafNodesNeverDoubleCountDividendAmounts() {
    Map<String, Long> positions = new LinkedHashMap<String, Long>();
    positions.put("eq.long", 10_000L);
    positions.put("eq.short", -2_500L);
    Map<String, Price> marks = new LinkedHashMap<String, Price>();
    marks.put("eq.long", Price.ofRaw(10_000_000L));
    marks.put("eq.short", Price.ofRaw(8_000_000L));
    StarsectorMonthlyDividendIncomeProjectionV1.ProjectionV1 projection =
        new StarsectorMonthlyDividendIncomeProjectionV1(request -> projectedResponse())
            .project(positions, marks);
    List<StarsectorMonthlyDividendIncomeListenerV1.ChildPresentation> children =
        new ArrayList<StarsectorMonthlyDividendIncomeListenerV1.ChildPresentation>();
    for (StarsectorMonthlyDividendIncomeProjectionV1.IncomeLineV1 line : projection.lines()) {
      children.add(
          new StarsectorMonthlyDividendIncomeListenerV1.ChildPresentation(
              line, line.instrumentId()));
    }

    MonthlyReport report = new MonthlyReport();
    report.getNode("existing-income").income = 50f;
    report.computeTotals();

    FDNode group =
        StarsectorMonthlyDividendIncomeListenerV1.replaceDividendAmounts(report, children);

    assertNotNull(group);
    assertEquals(0f, group.income, 0.0001f);
    assertEquals(0f, group.upkeep, 0.0001f);
    float expectedIncome = 50f + projection.totalIncome().minorUnits() / (float) Money.MONEY_SCALE;
    float expectedUpkeep = projection.totalUpkeep().minorUnits() / (float) Money.MONEY_SCALE;
    assertEquals(expectedIncome, report.getRoot().totalIncome, 0.0001f);
    assertEquals(expectedUpkeep, report.getRoot().totalUpkeep, 0.0001f);

    StarsectorMonthlyDividendIncomeListenerV1.replaceDividendAmounts(report, children);
    assertEquals(expectedIncome, report.getRoot().totalIncome, 0.0001f);
    assertEquals(expectedUpkeep, report.getRoot().totalUpkeep, 0.0001f);

    StarsectorMonthlyDividendIncomeListenerV1.replaceDividendAmounts(
        report, new ArrayList<StarsectorMonthlyDividendIncomeListenerV1.ChildPresentation>());
    assertEquals(50f, report.getRoot().totalIncome, 0.0001f);
    assertEquals(0f, report.getRoot().totalUpkeep, 0.0001f);
    assertFalse(
        report
            .getRoot()
            .getChildren()
            .containsKey(StarsectorMonthlyDividendIncomeListenerV1.GROUP_KEY));
  }

  @Test
  void refreshScheduleLearnsActualMonthBoundaryFromPublicTickIndex() {
    StarsectorMonthlyDividendIncomeListenerV1.RefreshScheduleV1 schedule =
        new StarsectorMonthlyDividendIncomeListenerV1.RefreshScheduleV1();

    assertTrue(schedule.shouldRefresh(7));
    assertTrue(schedule.shouldRefresh(8));
    assertTrue(schedule.shouldRefresh(9));
    assertTrue(schedule.shouldRefresh(0));
    for (int iterIndex = 1; iterIndex < 9; iterIndex++) {
      assertFalse(schedule.shouldRefresh(iterIndex));
    }
    assertTrue(schedule.shouldRefresh(9));
    assertFalse(schedule.shouldRefresh(0));
    assertFalse(schedule.shouldRefresh(-1));
    assertTrue(schedule.shouldRefresh(9));
  }

  @Test
  void refreshScheduleUsesObservedMaximumUntilMonthBoundaryIsConfirmed() {
    StarsectorMonthlyDividendIncomeListenerV1.RefreshScheduleV1 schedule =
        new StarsectorMonthlyDividendIncomeListenerV1.RefreshScheduleV1();

    assertTrue(schedule.shouldRefresh(4));
    assertTrue(schedule.shouldRefresh(4));
    assertTrue(schedule.shouldRefresh(3));
    assertTrue(schedule.shouldRefresh(9));
    assertTrue(schedule.shouldRefresh(0));
    assertFalse(schedule.shouldRefresh(3));
    assertTrue(schedule.shouldRefresh(9));
  }

  @Test
  void refreshScheduleSupportsOneIterationMonths() {
    StarsectorMonthlyDividendIncomeListenerV1.RefreshScheduleV1 schedule =
        new StarsectorMonthlyDividendIncomeListenerV1.RefreshScheduleV1();

    assertTrue(schedule.shouldRefresh(0));
    assertTrue(schedule.shouldRefresh(0));
    assertTrue(schedule.shouldRefresh(0));
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
        + "\"policyVersion\":\"monthly-dividend-value-yield-v1\","
        + "\"monthlyYieldPpm\":1000,\"lines\":["
        + "{\"instrumentId\":\"eq.long\",\"signedUnits\":10000,"
        + "\"cleanMarkRaw\":10000000,\"amountMinorUnits\":100000000,"
        + "\"payable\":false},"
        + "{\"instrumentId\":\"eq.short\",\"signedUnits\":-2500,"
        + "\"cleanMarkRaw\":8000000,\"amountMinorUnits\":20000000,"
        + "\"payable\":true}],"
        + "\"totalIncomeMinorUnits\":100000000,"
        + "\"totalUpkeepMinorUnits\":20000000,"
        + "\"netMinorUnits\":80000000,\"diagnosticCode\":null}";
  }
}
