/*
 * 测试职责：验证商品图表稳态缓存复用、ABI136 调用收敛、失效边界与离线绘制命令一致性。
 * 边界：使用纯进程内传输和记录目标，不启动游戏、不读取真实存档或 OpenGL 设备。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.ChartFrameGeometryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.WorkstationCandleGeometryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.WorkstationChartCursorPlanV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.WorkstationChartDrawCacheV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.WorkstationChartPaintTargetV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.WorkstationChartPlanV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalDialogPlugin.WorkstationMovingAverageGeometryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ChartAxisTickMemoV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ChartPriceRangeMemoV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ChartTextMemoV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ChartWindowMemoV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartCalculationTransportV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartProjectionTransportV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;

class TradingTerminalWorkstationChartHotpathTest {
  @Test
  void steadyPlanReusesGeometryAndRecordedCommandsWithoutDerivedRebuilds() {
    ProjectionTransport transport = new ProjectionTransport();
    transport.install();
    List<PriceChartProjectedSeriesV1.CandleV1> candles = projectedCandles(160, false);
    PriceChartViewportV1 viewport = PriceChartViewportV1.initial(candles.size());
    PlanFixture fixture =
        fixture(
            transport,
            candles,
            viewport,
            PriceChartPriceViewportV1.initial(),
            PriceChartIndicatorV1.MACD);
    WorkstationChartDrawCacheV1 cache = new WorkstationChartDrawCacheV1();
    ChartFrameGeometryV1 geometry = geometry(cache, 1500f);
    assertNotNull(geometry);
    ChartFrameGeometryV1 repeatedGeometry = geometry(cache, 1500f);
    assertSame(geometry, repeatedGeometry);
    assertEquals(1, cache.frameGeometryBuildCountForTests());

    WorkstationChartPlanV1 first = fixture.plan(cache, geometry);
    assertNotNull(first);
    assertEquals(1, cache.planBuildCountForTests());
    RecordingTarget firstPaint = new RecordingTarget();
    first.paint(firstPaint, 1f);
    assertTrue(firstPaint.vertexCount() > 0);
    assertFalse(firstPaint.commands().isEmpty());

    WorkstationChartPlanV1 second = fixture.plan(cache, geometry);
    assertSame(first, second);
    assertEquals(1, cache.planBuildCountForTests());
    RecordingTarget secondPaint = new RecordingTarget();
    second.paint(secondPaint, 1f);
    assertEquals(firstPaint.commands(), secondPaint.commands());
    assertEquals(firstPaint.vertexCount(), secondPaint.vertexCount());
    assertSame(first.visibleCandles, fixture.visibleCandles);

    WorkstationChartCursorPlanV1 cursor = cache.cursor(first, true, 640f, 480f);
    assertNotNull(cursor);
    WorkstationChartCursorPlanV1 repeatedCursor = cache.cursor(first, true, 640f, 480f);
    assertSame(cursor, repeatedCursor);
    assertEquals(1, cache.cursorBuildCountForTests());
    RecordingTarget cursorPaint = new RecordingTarget();
    cursor.paint(cursorPaint, 1f);
    assertEquals(4, cursorPaint.vertexCount());
  }

  @Test
  void chartMemosReuseCurrentWindowRangeAxisAndReadoutText() {
    ProjectionTransport transport = new ProjectionTransport();
    transport.install();
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = projectedCandles(160, false);
    PriceChartViewportV1 initial = PriceChartViewportV1.initial(allCandles.size());
    ChartWindowMemoV1 windowMemo = new ChartWindowMemoV1();
    List<PriceChartProjectedSeriesV1.CandleV1> firstWindow =
        windowMemo.resolve(allCandles, initial.startIndex(), initial.endExclusive());
    List<PriceChartProjectedSeriesV1.CandleV1> repeatedWindow =
        windowMemo.resolve(allCandles, initial.startIndex(), initial.endExclusive());
    assertSame(firstWindow, repeatedWindow);
    assertEquals(1, windowMemo.buildCountForTests());

    PriceChartViewportV1 panned = initial.panOlder(20);
    List<PriceChartProjectedSeriesV1.CandleV1> pannedWindow =
        windowMemo.resolve(allCandles, panned.startIndex(), panned.endExclusive());
    assertNotSame(firstWindow, pannedWindow);
    assertEquals(2, windowMemo.buildCountForTests());
    List<PriceChartProjectedSeriesV1.CandleV1> replacement = projectedCandles(160, false);
    windowMemo.resolve(replacement, panned.startIndex(), panned.endExclusive());
    assertEquals(3, windowMemo.buildCountForTests());

    int viewportInitialCalls = transport.calls("VIEWPORT_INITIAL");
    PriceChartViewportV1 syncedViewport =
        TradingTerminalSessionController.synchronizeChartViewport(null, allCandles.size());
    assertEquals(viewportInitialCalls + 1, transport.calls("VIEWPORT_INITIAL"));
    PriceChartViewportV1 synchronizedAgain =
        TradingTerminalSessionController.synchronizeChartViewport(
            syncedViewport, allCandles.size());
    assertSame(syncedViewport, synchronizedAgain);
    assertEquals(viewportInitialCalls + 1, transport.calls("VIEWPORT_INITIAL"));
    int totalPointsCalls = transport.calls("VIEWPORT_WITH_TOTAL_POINTS");
    PriceChartViewportV1 resized =
        TradingTerminalSessionController.synchronizeChartViewport(
            syncedViewport, allCandles.size() + 20);
    assertNotSame(syncedViewport, resized);
    assertEquals(totalPointsCalls + 1, transport.calls("VIEWPORT_WITH_TOTAL_POINTS"));
    assertSame(
        resized,
        TradingTerminalSessionController.synchronizeChartViewport(resized, allCandles.size() + 20));
    assertEquals(totalPointsCalls + 1, transport.calls("VIEWPORT_WITH_TOTAL_POINTS"));

    PriceChartRenderSeriesV1 series =
        PriceChartRenderSeriesV1.buildVisible(
            allCandles, initial.startIndex(), initial.endExclusive(), PriceChartIndicatorV1.MACD);
    PriceChartPriceViewportV1 priceViewport = PriceChartPriceViewportV1.initial();
    ChartPriceRangeMemoV1 rangeMemo = new ChartPriceRangeMemoV1();
    int applyCalls = transport.calls("PRICE_VIEWPORT_APPLY");
    PriceChartPriceViewportV1.RangeV1 range = rangeMemo.resolve(priceViewport, series);
    assertSame(range, rangeMemo.resolve(priceViewport, series));
    assertEquals(applyCalls + 1, transport.calls("PRICE_VIEWPORT_APPLY"));
    assertEquals(1, rangeMemo.buildCountForTests());

    PriceChartPriceViewportV1 zoomed =
        priceViewport.zoomAt(0.5f, true, series.renderMinimumRaw(), series.renderMaximumRaw());
    PriceChartPriceViewportV1.RangeV1 zoomedRange = rangeMemo.resolve(zoomed, series);
    assertNotSame(range, zoomedRange);
    assertEquals(applyCalls + 2, transport.calls("PRICE_VIEWPORT_APPLY"));
    PriceChartRenderSeriesV1 kdjSeries =
        PriceChartRenderSeriesV1.buildVisible(
            allCandles, initial.startIndex(), initial.endExclusive(), PriceChartIndicatorV1.KDJ);
    rangeMemo.resolve(zoomLoad(priceViewport, series), kdjSeries);
    assertEquals(applyCalls + 3, transport.calls("PRICE_VIEWPORT_APPLY"));

    ChartAxisTickMemoV1 axisMemo = new ChartAxisTickMemoV1();
    int axisCalls = transport.calls("AXIS_MODEL");
    List<PriceChartAxisModelV1.AxisTickV1> ticks = axisMemo.resolve(firstWindow);
    assertSame(ticks, axisMemo.resolve(firstWindow));
    assertEquals(axisCalls + 1, transport.calls("AXIS_MODEL"));
    assertEquals(1, axisMemo.buildCountForTests());
    assertNotSame(ticks, axisMemo.resolve(pannedWindow));
    assertEquals(axisCalls + 2, transport.calls("AXIS_MODEL"));

    ChartTextMemoV1 textMemo = new ChartTextMemoV1();
    int textBuilds = 0;
    if (!textMemo.matches(series)) {
      textBuilds++;
      textMemo.store(series, "   MA5 1.0000   MA10 1.0000   MA20 1.0000");
    }
    if (!textMemo.matches(series)) {
      textBuilds++;
      textMemo.store(series, "unreachable");
    }
    assertEquals(1, textBuilds);
    assertEquals(1, textMemo.buildCountForTests());
    assertFalse(textMemo.matches(kdjSeries));
  }

  @Test
  void commodityProjectionKeyIncludesViewInstrumentAndPeriod() {
    ProductQuoteUiProvider.ProductQuoteKeyV1 first =
        new ProductQuoteUiProvider.ProductQuoteKeyV1("mod", "alpha");
    ProductQuoteUiProvider.ProductQuoteKeyV1 second =
        new ProductQuoteUiProvider.ProductQuoteKeyV1("mod", "beta");
    ProductQuoteUiProvider.ProductQuoteUiViewV1 view =
        new ProductQuoteUiProvider.ProductQuoteUiViewV1(
            7L,
            Collections.<ProductQuoteUiProvider.ProductQuoteV1>emptyList(),
            Collections.<ProductQuoteUiProvider.ProductDailyBarV1>emptyList());
    ProductQuoteUiProvider.ProductQuoteUiViewV1 replacement =
        new ProductQuoteUiProvider.ProductQuoteUiViewV1(
            7L,
            Collections.<ProductQuoteUiProvider.ProductQuoteV1>emptyList(),
            Collections.<ProductQuoteUiProvider.ProductDailyBarV1>emptyList());

    assertTrue(
        TradingTerminalSessionController.commodityProjectionCacheMatches(
            view, first, PriceChartPeriodV1.DAY, view, first, PriceChartPeriodV1.DAY));
    assertFalse(
        TradingTerminalSessionController.commodityProjectionCacheMatches(
            view, second, PriceChartPeriodV1.DAY, view, first, PriceChartPeriodV1.DAY));
    assertFalse(
        TradingTerminalSessionController.commodityProjectionCacheMatches(
            view, first, PriceChartPeriodV1.WEEK, view, first, PriceChartPeriodV1.DAY));
    assertFalse(
        TradingTerminalSessionController.commodityProjectionCacheMatches(
            replacement, first, PriceChartPeriodV1.DAY, view, first, PriceChartPeriodV1.DAY));
  }

  @Test
  void planCacheInvalidatesOnGeometryContentInstrumentThemeViewportAndCursor() {
    ProjectionTransport transport = new ProjectionTransport();
    transport.install();
    List<PriceChartProjectedSeriesV1.CandleV1> candles = projectedCandles(160, false);
    PriceChartViewportV1 viewport = PriceChartViewportV1.initial(candles.size());
    PlanFixture base =
        fixture(
            transport,
            candles,
            viewport,
            PriceChartPriceViewportV1.initial(),
            PriceChartIndicatorV1.MACD);
    WorkstationChartDrawCacheV1 cache = new WorkstationChartDrawCacheV1();
    ChartFrameGeometryV1 geometry = geometry(cache, 1500f);
    WorkstationChartPlanV1 original = base.plan(cache, geometry);
    assertNotNull(original);
    assertEquals(1, cache.planBuildCountForTests());
    assertEquals(1, cache.retainedPlanCountForTests());

    WorkstationChartCursorPlanV1 cursor = cache.cursor(original, true, 300f, 240f);
    assertNotNull(cursor);
    assertSame(cursor, cache.cursor(original, true, 300f, 240f));
    WorkstationChartCursorPlanV1 moved = cache.cursor(original, true, 301f, 240f);
    assertNotSame(cursor, moved);
    assertNull(cache.cursor(original, false, 301f, 240f));
    assertEquals(2, cache.cursorBuildCountForTests());
    assertEquals(1, cache.planBuildCountForTests());

    ChartFrameGeometryV1 resizedGeometry = geometry(cache, 1460f);
    assertNotSame(geometry, resizedGeometry);
    WorkstationChartPlanV1 resized = base.plan(cache, resizedGeometry);
    assertNotSame(original, resized);
    assertEquals(2, cache.planBuildCountForTests());
    assertEquals(0, cache.retainedCursorCountForTests());
    WorkstationChartPlanV1 themed =
        cache.plan(
            base.allCandles,
            base.visibleCandles,
            base.viewport,
            base.renderSeries,
            base.priceViewport,
            base.range,
            base.instrumentId,
            base.chartMode,
            base.chartIndicator,
            resizedGeometry,
            base.upRgb ^ 0x001020,
            base.downRgb);
    assertNotSame(resized, themed);
    assertEquals(3, cache.planBuildCountForTests());

    WorkstationChartPlanV1 renamed =
        cache.plan(
            base.allCandles,
            base.visibleCandles,
            base.viewport,
            base.renderSeries,
            base.priceViewport,
            base.range,
            "commodity:other",
            base.chartMode,
            base.chartIndicator,
            resizedGeometry,
            base.upRgb,
            base.downRgb);
    assertNotSame(themed, renamed);
    WorkstationChartPlanV1 lineMode =
        cache.plan(
            base.allCandles,
            base.visibleCandles,
            base.viewport,
            base.renderSeries,
            base.priceViewport,
            base.range,
            base.instrumentId,
            TradingTerminalSessionController.ChartMode.LINE,
            base.chartIndicator,
            resizedGeometry,
            base.upRgb,
            base.downRgb);
    assertNotSame(renamed, lineMode);

    PriceChartViewportV1 panned = viewport.panOlder(24);
    List<PriceChartProjectedSeriesV1.CandleV1> pannedVisible =
        candles.subList(panned.startIndex(), panned.endExclusive());
    PriceChartRenderSeriesV1 pannedSeries =
        PriceChartRenderSeriesV1.buildVisible(
            candles, panned.startIndex(), panned.endExclusive(), PriceChartIndicatorV1.MACD);
    PriceChartPriceViewportV1 zoomed =
        base.priceViewport.zoomAt(
            0.4f, true, base.renderSeries.renderMinimumRaw(), base.renderSeries.renderMaximumRaw());
    PriceChartPriceViewportV1.RangeV1 zoomedRange =
        zoomed.apply(pannedSeries.renderMinimumRaw(), pannedSeries.renderMaximumRaw());
    WorkstationChartPlanV1 pannedPlan =
        cache.plan(
            candles,
            pannedVisible,
            panned,
            pannedSeries,
            zoomed,
            zoomedRange,
            base.instrumentId,
            base.chartMode,
            base.chartIndicator,
            resizedGeometry,
            base.upRgb,
            base.downRgb);
    assertNotSame(lineMode, pannedPlan);
    assertNotSame(base.visibleCandles, pannedPlan.visibleCandles);
    assertEquals(1, cache.retainedPlanCountForTests());

    WorkstationChartPlanV1 indicatorPlan =
        cache.plan(
            candles,
            pannedVisible,
            panned,
            PriceChartRenderSeriesV1.buildVisible(
                candles, panned.startIndex(), panned.endExclusive(), PriceChartIndicatorV1.KDJ),
            zoomed,
            zoomedRange,
            base.instrumentId,
            base.chartMode,
            PriceChartIndicatorV1.KDJ,
            resizedGeometry,
            base.upRgb,
            base.downRgb);
    assertNotSame(pannedPlan, indicatorPlan);
    assertEquals(1, cache.retainedPlanCountForTests());
    assertEquals(0, cache.retainedCursorCountForTests());
    List<PriceChartProjectedSeriesV1.CandleV1> replacementCandles = projectedCandles(160, false);
    PlanFixture replacement =
        fixture(transport, replacementCandles, panned, zoomed, PriceChartIndicatorV1.KDJ);
    WorkstationChartPlanV1 replacedContent = replacement.plan(cache, resizedGeometry);
    assertNotSame(indicatorPlan, replacedContent);
    assertNotNull(cache.cursor(replacedContent, true, 410f, 320f));
    assertEquals(1, cache.retainedCursorCountForTests());
  }

  @Test
  void cachedAndFreshRecordedCommandsMatchAcrossEmptyInsufficientNormalAndZoomPanStates() {
    ProjectionTransport transport = new ProjectionTransport();
    transport.install();
    WorkstationChartDrawCacheV1 cache = new WorkstationChartDrawCacheV1();
    ChartFrameGeometryV1 geometry = geometry(cache, 1500f);

    List<PriceChartProjectedSeriesV1.CandleV1> normalCandles = projectedCandles(40, false);
    PriceChartViewportV1 normalViewport = PriceChartViewportV1.initial(normalCandles.size());
    PlanFixture normal =
        fixture(
            transport,
            normalCandles,
            normalViewport,
            PriceChartPriceViewportV1.initial(),
            PriceChartIndicatorV1.MACD);
    WorkstationChartPlanV1 normalPlan = normal.plan(cache, geometry);
    assertNotNull(normalPlan);
    assertRecordingMatchesCachedAndFresh(cache, normal, geometry, normalPlan, "normal");
    assertTrue(normalPlan.positiveCandles.wicks.length > 0);
    assertTrue(normalPlan.movingAverage5.vertices.length > 0);
    assertTrue(normalPlan.movingAverage5.runLengths.length >= 1);
    assertCandleGeometryMatchesLegacyFormula(normal, normalPlan);

    List<PriceChartProjectedSeriesV1.CandleV1> insufficient = projectedCandles(3, false);
    PlanFixture shortHistory =
        fixture(
            transport,
            insufficient,
            PriceChartViewportV1.initial(insufficient.size()),
            PriceChartPriceViewportV1.initial(),
            PriceChartIndicatorV1.MACD);
    WorkstationChartPlanV1 shortPlan = shortHistory.plan(cache, geometry);
    assertNotNull(shortPlan);
    assertRecordingMatchesCachedAndFresh(cache, shortHistory, geometry, shortPlan, "short");
    assertEquals(0, shortPlan.movingAverage5.vertices.length);
    assertEquals(0, shortPlan.movingAverage10.vertices.length);
    assertEquals(0, shortPlan.movingAverage20.vertices.length);
    assertTrue(shortPlan.positiveCandles.wicks.length > 0);

    PlanFixture empty =
        new PlanFixture(
            Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList(),
            Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList(),
            PriceChartViewportV1.initial(0),
            normal.renderSeries,
            normal.priceViewport,
            normal.range,
            normal.instrumentId,
            normal.chartMode,
            normal.chartIndicator,
            normal.upRgb,
            normal.downRgb);
    assertNull(empty.plan(cache, geometry));
    assertEquals(0, cache.retainedPlanCountForTests());
    assertEquals(0, cache.retainedCursorCountForTests());

    List<PriceChartProjectedSeriesV1.CandleV1> deep = projectedCandles(180, false);
    PriceChartViewportV1 initial = PriceChartViewportV1.initial(deep.size());
    PriceChartViewportV1 panned = initial.panOlder(30);
    PriceChartPriceViewportV1 initialPrice = PriceChartPriceViewportV1.initial();
    PlanFixture zoomPan =
        fixture(transport, deep, panned, initialPrice, PriceChartIndicatorV1.MACD);
    PriceChartPriceViewportV1 zoomedPrice =
        initialPrice.zoomAt(
            0.35f,
            true,
            zoomPan.renderSeries.renderMinimumRaw(),
            zoomPan.renderSeries.renderMaximumRaw());
    PlanFixture zoomed = fixture(transport, deep, panned, zoomedPrice, PriceChartIndicatorV1.MACD);
    WorkstationChartPlanV1 zoomPanPlan = zoomed.plan(cache, geometry);
    assertNotNull(zoomPanPlan);
    RecordingTarget recordedZoom =
        assertRecordingMatchesCachedAndFresh(cache, zoomed, geometry, zoomPanPlan, "zoom-pan");
    assertTrue(recordedZoom.vertexCount() > 0);
    assertNotEquals(zoomPan.range.span(), zoomed.range.span());

    PlanFixture line =
        new PlanFixture(
            shortHistory.allCandles,
            shortHistory.visibleCandles,
            shortHistory.viewport,
            shortHistory.renderSeries,
            shortHistory.priceViewport,
            shortHistory.range,
            shortHistory.instrumentId,
            TradingTerminalSessionController.ChartMode.LINE,
            shortHistory.chartIndicator,
            shortHistory.upRgb,
            shortHistory.downRgb);
    WorkstationChartPlanV1 linePlan = line.plan(cache, geometry);
    assertNotNull(linePlan);
    assertRecordingMatchesCachedAndFresh(cache, line, geometry, linePlan, "line");
    assertTrue(linePlan.priceLineVertices.length > 0);
  }

  private static PriceChartPriceViewportV1 zoomLoad(
      PriceChartPriceViewportV1 viewport, PriceChartRenderSeriesV1 series) {
    return viewport.zoomAt(0.5f, true, series.renderMinimumRaw(), series.renderMaximumRaw());
  }

  private static RecordingTarget assertRecordingMatchesCachedAndFresh(
      WorkstationChartDrawCacheV1 cache,
      PlanFixture fixture,
      ChartFrameGeometryV1 geometry,
      WorkstationChartPlanV1 cachedPlan,
      String label) {
    RecordingTarget first = new RecordingTarget();
    cachedPlan.paint(first, 0.83f);
    WorkstationChartPlanV1 samePlan = fixture.plan(cache, geometry);
    assertSame(cachedPlan, samePlan, label);
    RecordingTarget second = new RecordingTarget();
    samePlan.paint(second, 0.83f);
    assertEquals(first.commands(), second.commands(), label);

    WorkstationChartDrawCacheV1 freshCache = new WorkstationChartDrawCacheV1();
    WorkstationChartPlanV1 freshPlan = fixture.plan(freshCache, geometry);
    assertNotNull(freshPlan, label);
    assertNotSame(cachedPlan, freshPlan, label);
    RecordingTarget fresh = new RecordingTarget();
    freshPlan.paint(fresh, 0.83f);
    assertEquals(first.commands(), fresh.commands(), label);
    return first;
  }

  private static void assertCandleGeometryMatchesLegacyFormula(
      PlanFixture fixture, WorkstationChartPlanV1 plan) {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = fixture.visibleCandles;
    ChartFrameGeometryV1 frame = plan.geometry;
    float chartHeight = frame.chartTop - frame.chartPlotBottom;
    float spacing = PriceChartBarGeometryV1.spacing(frame.chartWidth, candles.size());
    float bodyWidth = PriceChartBarGeometryV1.candleBodyWidth(spacing);
    for (int direction : new int[] {1, -1, 0}) {
      int count = 0;
      for (int index = 0; index < candles.size(); index++) {
        if (legacyCandleDirection(candles, index) == direction) {
          count++;
        }
      }
      float[] expectedWicks = new float[count * 4];
      float[] expectedBodies = new float[count * 16];
      int wickOffset = 0;
      int bodyOffset = 0;
      for (int index = 0; index < candles.size(); index++) {
        if (legacyCandleDirection(candles, index) != direction) {
          continue;
        }
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        float x =
            PriceChartBarGeometryV1.centerX(
                frame.absoluteX, frame.chartWidth, candles.size(), index);
        float highY =
            legacyChartY(
                candle.high(),
                frame.chartPlotBottom,
                chartHeight,
                plan.rangeMinimum,
                plan.rangeSpan);
        float lowY =
            legacyChartY(
                candle.low(),
                frame.chartPlotBottom,
                chartHeight,
                plan.rangeMinimum,
                plan.rangeSpan);
        expectedWicks[wickOffset++] = x;
        expectedWicks[wickOffset++] = lowY;
        expectedWicks[wickOffset++] = x;
        expectedWicks[wickOffset++] = highY;
        float openY =
            legacyChartY(
                candle.open(),
                frame.chartPlotBottom,
                chartHeight,
                plan.rangeMinimum,
                plan.rangeSpan);
        float closeY =
            legacyChartY(
                candle.close(),
                frame.chartPlotBottom,
                chartHeight,
                plan.rangeMinimum,
                plan.rangeSpan);
        float actualBottom = Math.min(openY, closeY);
        float actualHeight = Math.abs(openY - closeY);
        float bodyHeight = Math.max(3f, actualHeight);
        float bodyBottom =
            actualHeight >= 3f
                ? actualBottom
                : Math.max(frame.chartPlotBottom, (openY + closeY) * 0.5f - bodyHeight * 0.5f);
        bodyBottom =
            Math.max(
                frame.chartPlotBottom,
                Math.min(frame.chartPlotBottom + chartHeight - bodyHeight, bodyBottom));
        float left = x - bodyWidth / 2f;
        float right = left + bodyWidth;
        expectedBodies[bodyOffset++] = left;
        expectedBodies[bodyOffset++] = bodyBottom;
        expectedBodies[bodyOffset++] = right;
        expectedBodies[bodyOffset++] = bodyBottom;
        expectedBodies[bodyOffset++] = right;
        expectedBodies[bodyOffset++] = bodyBottom + bodyHeight;
        expectedBodies[bodyOffset++] = left;
        expectedBodies[bodyOffset++] = bodyBottom + bodyHeight;
      }
      WorkstationCandleGeometryV1 actual =
          direction > 0
              ? plan.positiveCandles
              : direction < 0 ? plan.negativeCandles : plan.neutralCandles;
      assertArrayEquals(expectedWicks, actual.wicks);
      assertArrayEquals(expectedBodies, actual.bodies);
    }
  }

  private static int legacyCandleDirection(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, int index) {
    PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
    int direct = Long.compare(candle.close(), candle.open());
    if (direct != 0 || index <= 0) {
      return direct;
    }
    return Long.compare(candle.close(), candles.get(index - 1).close());
  }

  private static float legacyChartY(
      long value, float chartBottom, float chartHeight, long minimum, long span) {
    float normalized = span == 0L ? 0.5f : (value - minimum) / (float) span;
    return chartBottom + chartHeight * normalized;
  }

  private static ChartFrameGeometryV1 geometry(
      WorkstationChartDrawCacheV1 cache, float chartWidth) {
    return cache.frameGeometry(18f, 12f, 1920f, 1080f, 210f, 170f, chartWidth, 600f, false, false);
  }

  private static PlanFixture fixture(
      ProjectionTransport transport,
      List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
      PriceChartViewportV1 viewport,
      PriceChartPriceViewportV1 priceViewport,
      PriceChartIndicatorV1 indicator) {
    List<PriceChartProjectedSeriesV1.CandleV1> visible =
        allCandles.subList(viewport.startIndex(), viewport.endExclusive());
    PriceChartRenderSeriesV1 series =
        PriceChartRenderSeriesV1.buildVisible(
            allCandles, viewport.startIndex(), viewport.endExclusive(), indicator);
    PriceChartPriceViewportV1.RangeV1 range =
        priceViewport.apply(series.renderMinimumRaw(), series.renderMaximumRaw());
    return new PlanFixture(
        allCandles,
        visible,
        viewport,
        series,
        priceViewport,
        range,
        "commodity:test",
        TradingTerminalSessionController.ChartMode.CANDLE,
        indicator,
        0xff0f8060,
        0xffb02020);
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> projectedCandles(
      int count, boolean flat) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(count);
    for (int index = 0; index < count; index++) {
      long price = flat ? 10_000L : 10_000L + (index % 9) * 70L + (index % 2 == 0 ? 55L : -35L);
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              7_000L + index, index % 3, price, (index % 5) * 12L));
    }
    return PriceChartProjectedSeriesV1.project(
        samples, PriceChartPeriodV1.DAY, Math.max(1, count + 10));
  }

  private static final class PlanFixture {
    final List<PriceChartProjectedSeriesV1.CandleV1> allCandles;
    final List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles;
    final PriceChartViewportV1 viewport;
    final PriceChartRenderSeriesV1 renderSeries;
    final PriceChartPriceViewportV1 priceViewport;
    final PriceChartPriceViewportV1.RangeV1 range;
    final String instrumentId;
    final TradingTerminalSessionController.ChartMode chartMode;
    final PriceChartIndicatorV1 chartIndicator;
    final int upRgb;
    final int downRgb;

    PlanFixture(
        List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
        List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
        PriceChartViewportV1 viewport,
        PriceChartRenderSeriesV1 renderSeries,
        PriceChartPriceViewportV1 priceViewport,
        PriceChartPriceViewportV1.RangeV1 range,
        String instrumentId,
        TradingTerminalSessionController.ChartMode chartMode,
        PriceChartIndicatorV1 chartIndicator,
        int upRgb,
        int downRgb) {
      this.allCandles = allCandles;
      this.visibleCandles = visibleCandles;
      this.viewport = viewport;
      this.renderSeries = renderSeries;
      this.priceViewport = priceViewport;
      this.range = range;
      this.instrumentId = instrumentId;
      this.chartMode = chartMode;
      this.chartIndicator = chartIndicator;
      this.upRgb = upRgb;
      this.downRgb = downRgb;
    }

    WorkstationChartPlanV1 plan(WorkstationChartDrawCacheV1 cache, ChartFrameGeometryV1 geometry) {
      return cache.plan(
          allCandles,
          visibleCandles,
          viewport,
          renderSeries,
          priceViewport,
          range,
          instrumentId,
          chartMode,
          chartIndicator,
          geometry,
          upRgb,
          downRgb);
    }
  }

  private static final class RecordingTarget implements WorkstationChartPaintTargetV1 {
    private final List<String> commands = new ArrayList<String>();
    private int vertexCount;

    List<String> commands() {
      return Collections.unmodifiableList(commands);
    }

    int vertexCount() {
      return vertexCount;
    }

    @Override
    public void drawChartGrid(WorkstationChartPlanV1 plan, float alphaMult) {
      commands.add("grid:color=" + hex(plan.gridRgb) + ":alpha=" + bits(alphaMult * 0.38f));
      appendVertices(plan.gridHorizontalVertices);
      commands.add("grid:color=" + hex(plan.gridRgb) + ":alpha=" + bits(alphaMult * 0.24f));
      appendVertices(plan.gridVerticalVertices);
    }

    @Override
    public void drawChartCandles(WorkstationChartPlanV1 plan, float alphaMult) {
      commands.add("wicks:begin");
      appendCandleWicks(plan.positiveCandles, plan.directionUpRgb, alphaMult);
      appendCandleWicks(plan.negativeCandles, plan.directionDownRgb, alphaMult);
      appendCandleWicks(plan.neutralCandles, plan.directionNeutralRgb, alphaMult);
      commands.add("wicks:end");
      commands.add("bodies:begin");
      appendCandleBodies(plan.positiveCandles, plan.directionUpRgb, alphaMult);
      appendCandleBodies(plan.negativeCandles, plan.directionDownRgb, alphaMult);
      appendCandleBodies(plan.neutralCandles, plan.directionNeutralRgb, alphaMult);
      commands.add("bodies:end");
    }

    @Override
    public void drawChartSinglePriceLine(WorkstationChartPlanV1 plan, float alphaMult) {
      commands.add(
          "single:"
              + bits(plan.geometry.absoluteX)
              + ":"
              + bits(plan.singleLineY)
              + ":"
              + bits(plan.geometry.absoluteX + plan.geometry.chartWidth)
              + ":"
              + bits(plan.singleLineY)
              + ":"
              + hex(plan.accentRgb)
              + ":"
              + bits(alphaMult));
      vertexCount += 2;
    }

    @Override
    public void drawChartLineSeries(WorkstationChartPlanV1 plan, float alphaMult) {
      commands.add("line-series:color=" + hex(plan.accentRgb) + ":alpha=" + bits(alphaMult));
      appendVertices(plan.priceLineVertices);
    }

    @Override
    public void drawChartMovingAverage(
        WorkstationMovingAverageGeometryV1 average, float alphaMult) {
      commands.add("ma:begin:color=" + hex(average.rgb) + ":alpha=" + bits(alphaMult * 0.92f));
      int offset = 0;
      for (int runLength : average.runLengths) {
        commands.add("ma:strip:" + runLength);
        for (int index = 0; index < runLength; index++) {
          commands.add(bits(average.vertices[offset++]) + ":" + bits(average.vertices[offset++]));
          vertexCount++;
        }
        commands.add("ma:end-strip");
      }
      commands.add("ma:end");
    }

    @Override
    public void drawChartCrosshair(
        WorkstationChartPlanV1 plan, float cursorX, float cursorY, float alphaMult) {
      commands.add(
          "cross-v:"
              + bits(cursorX)
              + ":"
              + bits(plan.geometry.chartPlotBottom)
              + ":"
              + bits(cursorX)
              + ":"
              + bits(plan.geometry.chartTop)
              + ":"
              + bits(alphaMult * 0.9f));
      commands.add(
          "cross-h:"
              + bits(plan.geometry.absoluteX)
              + ":"
              + bits(cursorY)
              + ":"
              + bits(plan.geometry.absoluteX + plan.geometry.chartWidth)
              + ":"
              + bits(cursorY)
              + ":"
              + bits(alphaMult * 0.9f));
      vertexCount += 4;
    }

    private void appendCandleWicks(WorkstationCandleGeometryV1 geometry, int rgb, float alphaMult) {
      commands.add("wick:color=" + hex(rgb) + ":alpha=" + bits(alphaMult));
      appendVertices(geometry.wicks);
    }

    private void appendCandleBodies(
        WorkstationCandleGeometryV1 geometry, int rgb, float alphaMult) {
      commands.add("body:color=" + hex(rgb) + ":alpha=" + bits(alphaMult));
      appendVertices(geometry.bodies);
    }

    private void appendVertices(float[] vertices) {
      for (int offset = 0; offset < vertices.length; offset += 2) {
        commands.add(bits(vertices[offset]) + ":" + bits(vertices[offset + 1]));
        vertexCount++;
      }
    }

    private static String bits(float value) {
      return Integer.toHexString(Float.floatToRawIntBits(value));
    }

    private static String hex(int value) {
      return Integer.toHexString(value);
    }
  }

  /**
   * 严格 ABI136 离线响应器。
   *
   * <p>只生成测试所需的合法结构；所有缓存断言依据实际调用次数和请求内容，不复制业务算法到生产代码。
   */
  private static final class ProjectionTransport {
    private final Map<String, Integer> callCounts = new LinkedHashMap<String, Integer>();

    void install() {
      try {
        // 先完成控制器静态初始化，避免其测试替身绑定覆盖本类的离线传输。
        Class.forName(TradingTerminalSessionController.class.getName());
      } catch (ClassNotFoundException failure) {
        throw new AssertionError(failure);
      }
      PriceChartCalculationTransportV1.bind(this::respond);
      PriceChartProjectionTransportV1.bind(this::respond);
    }

    int calls(String operation) {
      Integer count = callCounts.get(operation);
      return count == null ? 0 : count.intValue();
    }

    private String respond(String request) {
      Map<String, Object> root = StrictJson.parseObject(request);
      String operation = (String) root.get("operation");
      Integer previous = callCounts.get(operation);
      callCounts.put(operation, Integer.valueOf(previous == null ? 1 : previous.intValue() + 1));
      if ("VIEWPORT_INITIAL".equals(operation)) {
        return success(
            operation,
            viewportJson(
                intValue(root.get("totalPoints")), 120, intValue(root.get("totalPoints"))));
      }
      if ("VIEWPORT_WITH_TOTAL_POINTS".equals(operation)) {
        int total = intValue(root.get("totalPoints"));
        int configured = intValue(root.get("configuredVisiblePoints"));
        int oldEnd = intValue(root.get("endExclusive"));
        int nextTotal = intValue(root.get("nextTotalPoints"));
        boolean atLatest = oldEnd == total;
        int nextEnd = atLatest ? nextTotal : Math.min(oldEnd, nextTotal);
        return success(operation, viewportJson(nextTotal, configured, nextEnd));
      }
      if ("VIEWPORT_ZOOM_AT".equals(operation)) {
        int total = intValue(root.get("totalPoints"));
        int configured = intValue(root.get("configuredVisiblePoints"));
        boolean zoomIn = Boolean.TRUE.equals(root.get("zoomIn"));
        int nextConfigured =
            zoomIn
                ? Math.max(20, (int) Math.round(configured * 0.75d))
                : Math.min(Math.max(20, total), Math.max(20, (int) Math.round(configured * 1.25d)));
        return success(operation, viewportJson(total, nextConfigured, total));
      }
      if ("VIEWPORT_PAN_OLDER".equals(operation) || "VIEWPORT_PAN_NEWER".equals(operation)) {
        int total = intValue(root.get("totalPoints"));
        int configured = intValue(root.get("configuredVisiblePoints"));
        int end = intValue(root.get("endExclusive"));
        int points = intValue(root.get("points"));
        int visible = Math.min(configured, total);
        int nextEnd =
            "VIEWPORT_PAN_OLDER".equals(operation)
                ? Math.max(visible, end - points)
                : Math.min(total, Math.max(visible, end + points));
        return success(operation, viewportJson(total, configured, nextEnd));
      }
      if ("PRICE_VIEWPORT_INITIAL".equals(operation)) {
        return success(operation, priceViewportJson(1d, 0d));
      }
      if ("PRICE_VIEWPORT_ZOOM_AT".equals(operation)) {
        double zoom = Double.longBitsToDouble(longValue(root.get("zoomBits")));
        double center = Double.longBitsToDouble(longValue(root.get("centerOffsetBits")));
        float anchor = Float.intBitsToFloat(intValue(root.get("anchorRatioBits")));
        boolean zoomIn = Boolean.TRUE.equals(root.get("zoomIn"));
        double nextZoom = clamp(zoom * (zoomIn ? 1.25d : 0.8d), 0.5d, 8d);
        double nextCenter = clamp(center + (anchor - 0.5d) * (zoomIn ? 0.12d : -0.08d), -1d, 1d);
        return success(operation, priceViewportJson(nextZoom, nextCenter));
      }
      if ("PRICE_VIEWPORT_APPLY".equals(operation)) {
        double zoom = Double.longBitsToDouble(longValue(root.get("zoomBits")));
        double centerOffset = Double.longBitsToDouble(longValue(root.get("centerOffsetBits")));
        long baseMinimum = longValue(root.get("baseMinimum"));
        long baseMaximum = longValue(root.get("baseMaximum"));
        long baseSpan = Math.max(1L, baseMaximum - baseMinimum);
        double center = (baseMinimum + baseMaximum) * 0.5d + centerOffset * baseSpan;
        double width = baseSpan / zoom;
        long minimum = Math.max(1L, Math.round(center - width * 0.5d));
        long maximum =
            Math.min(Price.MAX_RAW, Math.max(minimum + 1L, Math.round(center + width * 0.5d)));
        if (maximum <= minimum) {
          maximum = Math.min(Price.MAX_RAW, minimum + 1L);
        }
        return success(operation, priceRangeJson(minimum, maximum));
      }
      if ("PROJECTED_SERIES".equals(operation)) {
        return success(operation, projectedSeriesJson(root));
      }
      if ("RENDER_SERIES_BUILD_VISIBLE".equals(operation)) {
        return success(operation, renderSeriesJson(root));
      }
      if ("AXIS_MODEL".equals(operation)) {
        return success(operation, axisModelJson(root));
      }
      throw new IllegalArgumentException("unsupported test chart operation: " + operation);
    }

    private static String viewportJson(int total, int configured, int end) {
      int visible = Math.min(configured, total);
      int boundedEnd = Math.max(visible, Math.min(total, end));
      int start = boundedEnd - visible;
      boolean atLatest = boundedEnd == total;
      boolean canPanOlder = start > 0;
      boolean canPanNewer = boundedEnd < total;
      boolean canZoomIn = visible > 20;
      boolean canZoomOut = visible < total;
      return "{"
          + "\"kind\":\"VIEWPORT\""
          + ",\"totalPoints\":"
          + total
          + ",\"configuredVisiblePoints\":"
          + configured
          + ",\"visiblePointCount\":"
          + visible
          + ",\"startIndex\":"
          + start
          + ",\"endExclusive\":"
          + boundedEnd
          + ",\"atLatest\":"
          + atLatest
          + ",\"canPanOlder\":"
          + canPanOlder
          + ",\"canPanNewer\":"
          + canPanNewer
          + ",\"canZoomIn\":"
          + canZoomIn
          + ",\"canZoomOut\":"
          + canZoomOut
          + '}';
    }

    private static String priceViewportJson(double zoom, double centerOffset) {
      boolean automatic = Math.abs(zoom - 1d) < 1.0e-9d && Math.abs(centerOffset) < 1.0e-9d;
      return "{"
          + "\"kind\":\"PRICE_VIEWPORT\""
          + ",\"zoomBits\":"
          + Double.doubleToRawLongBits(zoom)
          + ",\"centerOffsetBits\":"
          + Double.doubleToRawLongBits(centerOffset)
          + ",\"automatic\":"
          + automatic
          + '}';
    }

    private static String priceRangeJson(long minimum, long maximum) {
      return "{"
          + "\"kind\":\"PRICE_RANGE\""
          + ",\"minimum\":"
          + minimum
          + ",\"maximum\":"
          + maximum
          + ",\"span\":"
          + (maximum - minimum)
          + '}';
    }

    private static String projectedSeriesJson(Map<String, Object> root) {
      List<?> samples = (List<?>) root.get("samples");
      int maximumPoints = intValue(root.get("maximumPoints"));
      int from = Math.max(0, samples.size() - maximumPoints);
      StringBuilder json = new StringBuilder("{\"kind\":\"PROJECTED_SERIES\",\"candles\":[");
      boolean first = true;
      for (int index = from; index < samples.size(); index++) {
        Map<?, ?> sample = (Map<?, ?>) samples.get(index);
        long day = longValue(sample.get("dayId"));
        long tick = longValue(sample.get("tick"));
        long price = longValue(sample.get("priceRaw"));
        long volume = longValue(sample.get("marketActivityVolumeUnits"));
        if (!first) {
          json.append(',');
        }
        first = false;
        json.append('{')
            .append("\"startDayId\":")
            .append(day)
            .append(",\"startTick\":")
            .append(tick)
            .append(",\"endDayId\":")
            .append(day)
            .append(",\"endTick\":")
            .append(tick)
            .append(",\"open\":")
            .append(price)
            .append(",\"high\":")
            .append(price)
            .append(",\"low\":")
            .append(price)
            .append(",\"close\":")
            .append(price)
            .append(",\"volumeUnits\":")
            .append(volume)
            .append('}');
      }
      return json.append("]}").toString();
    }

    private static String renderSeriesJson(Map<String, Object> root) {
      List<?> candles = (List<?>) root.get("candles");
      int start = intValue(root.get("startInclusive"));
      int end = intValue(root.get("endExclusive"));
      String indicator = (String) root.get("indicator");
      List<Long> closes = new ArrayList<Long>(end - start);
      long minimum = Long.MAX_VALUE;
      long maximum = Long.MIN_VALUE;
      for (int index = start; index < end; index++) {
        Map<?, ?> candle = (Map<?, ?>) candles.get(index);
        long close = longValue(candle.get("close"));
        closes.add(Long.valueOf(close));
        minimum = Math.min(minimum, close);
        maximum = Math.max(maximum, close);
      }
      long renderMinimum = Math.max(1L, minimum - 2L);
      long renderMaximum = Math.min(Price.MAX_RAW, Math.max(renderMinimum + 2L, maximum + 2L));
      StringBuilder json = new StringBuilder("{\"kind\":\"RENDER_SERIES\",\"closes\":[");
      appendLongs(json, closes);
      json.append("],\"movingAverage5\":");
      appendMovingAverage(json, candles, start, end, 5);
      json.append(",\"movingAverage10\":");
      appendMovingAverage(json, candles, start, end, 10);
      json.append(",\"movingAverage20\":");
      appendMovingAverage(json, candles, start, end, 20);
      if ("MACD".equals(indicator)) {
        json.append(",\"macd\":{\"dif\":");
        appendNullableLast(json, closes, closes.get(closes.size() - 1).longValue());
        json.append(",\"dea\":");
        appendNullableLast(json, closes, closes.get(closes.size() - 1).longValue());
        json.append(",\"histogram\":");
        appendNullableLast(json, closes, 0L);
        json.append('}');
      } else {
        json.append(",\"macd\":null");
      }
      if ("KDJ".equals(indicator)) {
        json.append(",\"kdj\":{\"k\":");
        appendNullableLast(json, closes, 50L);
        json.append(",\"d\":");
        appendNullableLast(json, closes, 50L);
        json.append(",\"j\":");
        appendNullableLast(json, closes, 50L);
        json.append('}');
      } else {
        json.append(",\"kdj\":null");
      }
      json.append(",\"minimumRaw\":")
          .append(minimum)
          .append(",\"maximumRaw\":")
          .append(maximum)
          .append(",\"renderMinimumRaw\":")
          .append(renderMinimum)
          .append(",\"renderMaximumRaw\":")
          .append(renderMaximum)
          .append(",\"priceSpanRaw\":")
          .append(renderMaximum - renderMinimum)
          .append('}');
      return json.toString();
    }

    private static String axisModelJson(Map<String, Object> root) {
      List<?> candles = (List<?>) root.get("candles");
      int start = intValue(root.get("startIndex"));
      int end = intValue(root.get("endExclusive"));
      int maximumTicks = intValue(root.get("maximumTicks"));
      int length = Math.max(0, end - start);
      int count = Math.min(Math.max(0, maximumTicks), length);
      StringBuilder json = new StringBuilder("{\"kind\":\"AXIS_MODEL\",\"ticks\":[");
      for (int tick = 0; tick < count; tick++) {
        int candleIndex =
            start
                + (count == 1 ? 0 : (int) (((long) tick * (length - 1L)) / Math.max(1, count - 1)));
        Map<?, ?> candle = (Map<?, ?>) candles.get(candleIndex);
        if (tick > 0) {
          json.append(',');
        }
        json.append('{')
            .append("\"candleIndex\":")
            .append(candleIndex)
            .append(",\"dayId\":")
            .append(longValue(candle.get("dayId")))
            .append(",\"tick\":")
            .append(longValue(candle.get("tick")))
            .append('}');
      }
      return json.append("]}").toString();
    }

    private static void appendMovingAverage(
        StringBuilder json, List<?> candles, int start, int end, int period) {
      json.append('[');
      for (int index = start; index < end; index++) {
        if (index > start) {
          json.append(',');
        }
        if (index + 1 < period) {
          json.append("null");
          continue;
        }
        long sum = 0L;
        for (int sample = index - period + 1; sample <= index; sample++) {
          Map<?, ?> candle = (Map<?, ?>) candles.get(sample);
          sum += longValue(candle.get("close"));
        }
        json.append(sum / period);
      }
      json.append(']');
    }

    private static void appendNullableLast(StringBuilder json, List<Long> values, long last) {
      json.append('[');
      for (int index = 0; index < values.size(); index++) {
        if (index > 0) {
          json.append(',');
        }
        if (index == values.size() - 1) {
          json.append(last);
        } else {
          json.append("null");
        }
      }
      json.append(']');
    }

    private static void appendLongs(StringBuilder json, List<Long> values) {
      for (int index = 0; index < values.size(); index++) {
        if (index > 0) {
          json.append(',');
        }
        json.append(values.get(index).longValue());
      }
    }

    private static String success(String operation, String resultJson) {
      return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\""
          + operation
          + "\",\"diagnosticCode\":null,\"result\":"
          + resultJson
          + '}';
    }

    private static int intValue(Object value) {
      return ((Long) value).intValue();
    }

    private static long longValue(Object value) {
      return ((Long) value).longValue();
    }

    private static double clamp(double value, double minimum, double maximum) {
      return Math.max(minimum, Math.min(maximum, value));
    }
  }
}
