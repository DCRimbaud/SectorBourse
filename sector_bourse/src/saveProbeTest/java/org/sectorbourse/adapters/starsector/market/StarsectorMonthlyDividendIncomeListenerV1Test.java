/*
 * 测试职责：验证月报写入只接受 Rust writeReport 结果，并保持节点覆盖写不重复累计。
 * 边界：使用真实 MonthlyReport API 形状和交易会话接口代理，不启动游戏、不读取存档、不修改钱包。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.campaign.econ.MonthlyReport.FDNode;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;

class StarsectorMonthlyDividendIncomeListenerV1Test {
  @Test
  void groupAndLeafNodesNeverDoubleCountDividendAmounts() {
    List<MonthlyReportDividendClaimV1.IncomeLineV1> lines =
        Arrays.asList(
            new MonthlyReportDividendClaimV1.IncomeLineV1(
                "eq.long",
                10_000L,
                Price.ofRaw(10_000_000L),
                Money.ofMinorUnits(100_000_000L),
                false),
            new MonthlyReportDividendClaimV1.IncomeLineV1(
                "eq.short",
                -2_500L,
                Price.ofRaw(8_000_000L),
                Money.ofMinorUnits(20_000_000L),
                true));
    MonthlyReportDividendClaimV1 claim =
        claim(
            30L,
            MonthlyReportDividendClaimV1.OutcomeV1.APPLIED,
            true,
            lines,
            Money.ofMinorUnits(100_000_000L),
            Money.ofMinorUnits(20_000_000L),
            Money.ofMinorUnits(80_000_000L));
    List<StarsectorMonthlyDividendIncomeListenerV1.ChildPresentation> children =
        new ArrayList<StarsectorMonthlyDividendIncomeListenerV1.ChildPresentation>();
    for (MonthlyReportDividendClaimV1.IncomeLineV1 line : claim.lines()) {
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
    float expectedIncome = 50f + claim.totalIncome().minorUnits() / (float) Money.MONEY_SCALE;
    float expectedUpkeep = claim.totalUpkeep().minorUnits() / (float) Money.MONEY_SCALE;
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
  void authoritativeReportClaimOnlyPassesWriteReportAndSendsRawFacts() {
    Map<String, Long> positions = new LinkedHashMap<String, Long>();
    positions.put("equity:aaa", 10_000L);
    Map<String, Price> marks = new LinkedHashMap<String, Price>();
    marks.put("equity:aaa", Price.ofRaw(10_000_000L));

    MonthlyReportDividendClaimV1 applied =
        claim(
            30L,
            MonthlyReportDividendClaimV1.OutcomeV1.APPLIED,
            true,
            Arrays.asList(
                new MonthlyReportDividendClaimV1.IncomeLineV1(
                    "equity:aaa",
                    10_000L,
                    Price.ofRaw(10_000_000L),
                    Money.ofMinorUnits(100_000_000L),
                    false)),
            Money.ofMinorUnits(100_000_000L),
            Money.zero(),
            Money.ofMinorUnits(100_000_000L));
    AtomicReference<Object[]> invocation = new AtomicReference<Object[]>();
    TradingRuntimeSessionV1 runtime = runtimeReturning(Optional.of(applied), invocation);

    Optional<MonthlyReportDividendClaimV1> passed =
        StarsectorMonthlyDividendIncomeListenerV1.authoritativeReportClaim(
            runtime, 30L, true, positions, marks);
    assertTrue(passed.isPresent());
    assertSame(applied, passed.get());
    assertEquals(Long.valueOf(30L), invocation.get()[0]);
    assertEquals(Boolean.TRUE, invocation.get()[1]);
    assertEquals("player", invocation.get()[2]);
    assertSame(positions, invocation.get()[3]);
    assertSame(marks, invocation.get()[4]);

    MonthlyReportDividendClaimV1 deferred =
        claim(
            29L,
            MonthlyReportDividendClaimV1.OutcomeV1.DEFERRED,
            false,
            applied.lines(),
            applied.totalIncome(),
            applied.totalUpkeep(),
            applied.net());
    assertFalse(
        StarsectorMonthlyDividendIncomeListenerV1.authoritativeReportClaim(
                runtimeReturning(Optional.of(deferred), null), 29L, false, positions, marks)
            .isPresent());

    MonthlyReportDividendClaimV1 replayed =
        claim(
            30L,
            MonthlyReportDividendClaimV1.OutcomeV1.REPLAYED,
            true,
            applied.lines(),
            applied.totalIncome(),
            applied.totalUpkeep(),
            applied.net());
    assertTrue(
        StarsectorMonthlyDividendIncomeListenerV1.authoritativeReportClaim(
                runtimeReturning(Optional.of(replayed), null), 30L, true, positions, marks)
            .isPresent());
    assertFalse(
        StarsectorMonthlyDividendIncomeListenerV1.authoritativeReportClaim(
                runtimeReturning(Optional.empty(), null), 30L, true, positions, marks)
            .isPresent());
  }

  @Test
  void authoritativeReportClaimPropagatesRustFailureWithoutFallback() {
    Map<String, Long> positions = new LinkedHashMap<String, Long>();
    Map<String, Price> marks = new LinkedHashMap<String, Price>();
    TradingRuntimeSessionV1 failing =
        (TradingRuntimeSessionV1)
            Proxy.newProxyInstance(
                TradingRuntimeSessionV1.class.getClassLoader(),
                new Class<?>[] {TradingRuntimeSessionV1.class},
                (proxy, method, arguments) -> {
                  if ("claimMonthlyReportDividendIncome".equals(method.getName())) {
                    throw new IllegalStateException("domain conflict");
                  }
                  if ("toString".equals(method.getName())) {
                    return "FailingDividendRuntime";
                  }
                  if ("hashCode".equals(method.getName())) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(method.getName())) {
                    return Boolean.valueOf(proxy == arguments[0]);
                  }
                  throw new UnsupportedOperationException(method.getName());
                });
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMonthlyDividendIncomeListenerV1.authoritativeReportClaim(
                failing, 30L, true, positions, marks));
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

  @Test
  void observedMonthBoundaryTracksCycleAndMonthAcrossYearChanges() {
    StarsectorMonthlyDividendIncomeListenerV1.ObservedMonthBoundaryV1 boundary =
        new StarsectorMonthlyDividendIncomeListenerV1.ObservedMonthBoundaryV1();

    assertFalse(boundary.observe(206, 12));
    assertFalse(boundary.observe(206, 12));
    assertTrue(boundary.observe(207, 1));
    assertFalse(boundary.observe(207, 1));
    assertTrue(boundary.observe(208, 1));
    assertTrue(boundary.observe(208, 3));
  }

  private static TradingRuntimeSessionV1 runtimeReturning(
      Optional<MonthlyReportDividendClaimV1> result, AtomicReference<Object[]> invocation) {
    return (TradingRuntimeSessionV1)
        Proxy.newProxyInstance(
            TradingRuntimeSessionV1.class.getClassLoader(),
            new Class<?>[] {TradingRuntimeSessionV1.class},
            (proxy, method, arguments) -> {
              if ("claimMonthlyReportDividendIncome".equals(method.getName())) {
                if (invocation != null) {
                  invocation.set(arguments);
                }
                return result;
              }
              if ("toString".equals(method.getName())) {
                return "DividendRuntimeProxy";
              }
              if ("hashCode".equals(method.getName())) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(method.getName())) {
                return Boolean.valueOf(proxy == arguments[0]);
              }
              throw new UnsupportedOperationException(method.getName());
            });
  }

  private static MonthlyReportDividendClaimV1 claim(
      long reportingDay,
      MonthlyReportDividendClaimV1.OutcomeV1 outcome,
      boolean writeReport,
      List<MonthlyReportDividendClaimV1.IncomeLineV1> lines,
      Money totalIncome,
      Money totalUpkeep,
      Money net) {
    return new MonthlyReportDividendClaimV1(
        reportingDay,
        reportingDay == 0L ? 0L : (reportingDay - 1L) / 30L,
        outcome,
        writeReport,
        "monthly-dividend-value-yield-v1",
        1_000L,
        lines,
        totalIncome,
        totalUpkeep,
        net);
  }
}
