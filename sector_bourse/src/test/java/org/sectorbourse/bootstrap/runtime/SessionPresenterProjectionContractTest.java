/*
 * 测试职责：锁定 ABI150 交易 Presenter 聚合投影的默认值、单 handle 接线与宿主只读映射。
 * 边界：只读取 DTO 与源码契约，不启动游戏、不加载原生库，也不修改正式存档。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/** ABI150 会话交易 Presenter 投影的离线契约测试。 */
class SessionPresenterProjectionContractTest {
  @Test
  void requestAndProjectionDefaultsAreClosed() {
    TradingRuntimeSessionV1.SessionPresenterRequestV1 request =
        new TradingRuntimeSessionV1.SessionPresenterRequestV1();
    assertFalse(request.hasTicketQuantity);
    assertFalse(request.hasConditionalPrice);
    assertFalse(request.hasDisplayCompanySupply);
    assertTrue(request.displayCompanySectorId.isEmpty());
    assertTrue(request.displayCompanyMarkets.isEmpty());
    assertTrue(request.displayCompanyClassifications.isEmpty());
    assertTrue(request.ticketSide.isEmpty());

    TradingRuntimeSessionV1.SessionPresenterProjectionV1 projection =
        new TradingRuntimeSessionV1.SessionPresenterProjectionV1();
    assertTrue(projection.positionAggregates.isEmpty());
    assertTrue(projection.positionAggregatesById.isEmpty());
    assertEquals(100_000_000L, projection.selectedEffectiveLeverageScaled8);
    assertFalse(projection.hasSelectedCleanMark);
    assertFalse(projection.hasExitPlanDefaultPrice);
    assertFalse(projection.hasTicketMarginPreview);
    assertTrue(projection.orderFacts.isEmpty());
    assertTrue(projection.orderFactsById.isEmpty());
    assertTrue(projection.activeAutoBatchOrderIds.isEmpty());
    assertEquals(0L, projection.ticketCashReservationShortfallMinorUnits);
    assertEquals(0L, projection.activeAutoBatchFilledUnits);
    assertFalse(projection.hasDisplayCompanySupply);
    assertTrue(projection.displayCompanySupplyLabels.isEmpty());
    assertEquals(0, projection.displayCompanySupplyOmittedCount);
  }

  @Test
  void rustSessionUsesSingleAbi150CallAndPresenterDropsLegacyCalculations() throws Exception {
    String nativeSession =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingRuntimeSessionV1.java");
    assertTrue(nativeSession.contains("PROJECT_SESSION_PRESENTER"));
    assertTrue(nativeSession.contains("invokeWithHandle("));
    assertTrue(nativeSession.contains("requireResultOp150("));
    assertTrue(nativeSession.contains("SxbOp150ProjectSessionPresenterRequestV1T"));

    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionPresenterV1.java");
    assertTrue(presenter.contains("sessionPresenterProjection(current)"));
    assertTrue(presenter.contains("sessionPresenterProjection(snapshot)"));
    assertTrue(presenter.contains("PROJECT_SESSION_PRESENTER"));
    assertFalse(presenter.contains("Math.min(Math.max(0L, cashFree), available)"));
    assertFalse(presenter.contains("position.costMinor / units"));
    assertFalse(presenter.contains("BigDecimal totalCost = BigDecimal.ZERO"));
    assertFalse(presenter.contains("priceMoveBps"));
    assertFalse(presenter.contains("ticketMarginPreview.maxBuyQuantity"));
    assertFalse(presenter.contains("Math.multiplyExact(price.raw(), quantity)"));
    assertFalse(presenter.contains("commodity.illegal() || !commodity.supplyLegal()"));
    assertFalse(presenter.contains("saturatedAdd("));
    assertFalse(presenter.contains("Collections.sort("));
    assertTrue(presenter.contains("request.hasDisplayCompanySupply = true"));
    assertTrue(presenter.contains("projected.displayCompanySupplyLabels"));
    assertTrue(presenter.contains("previewMonthlyDividendForAccountDisplay()"));
    assertTrue(presenter.contains("previewMonthlyReportDividendIncome("));
    assertTrue(presenter.contains("projected.positionAggregatesById.entrySet()"));
    assertFalse(
        presenter.contains("monthlyYield"),
        "account dividend preview must come from Rust projection rather than Java yield math");

    String workstation =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPresenterV1.java");
    String layout =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationLayoutV1.java");
    assertTrue(workstation.contains("presenter.selectedPositionHasPosition"));
    assertTrue(workstation.contains("presenter.activeAutoBatchFilledUnits"));
    assertTrue(workstation.contains("presenter.hasSelectedTakeProfit"));
    assertTrue(workstation.contains("previewMonthlyDividendForAccountDisplay()"));
    assertTrue(
        workstation.contains("dividendPreview.get().net().minorUnits()"),
        "calendar notice must display the Rust-projected net dividend, including short payables");
    assertFalse(workstation.contains("aggregatePositions("));
    assertFalse(workstation.contains("activeAutoBatchOrders("));
    assertFalse(workstation.contains("HOLDING_PRICE_DISPLAY_PROJECTION"));
    assertFalse(workstation.contains("LIQUIDATION_PRICE_ESTIMATOR"));
    assertFalse(workstation.contains("Math.multiplyExact(mark, units)"));
    assertTrue(layout.contains("presenter.ticketCashReservationShortfallMinorUnits"));
    assertTrue(layout.contains("presenter.ticketMarginPreviewBoundedMaxBuyUnits"));
    assertTrue(layout.contains("presenter.orderFactsById"));
    assertFalse(layout.contains("aggregatePositions("));
    assertFalse(layout.contains("activeAutoBatchOrders("));
    assertFalse(layout.contains("bidAskSpreadText("));
    assertFalse(layout.contains("Math.addExact(units, lot.signedQuantityUnits())"));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
