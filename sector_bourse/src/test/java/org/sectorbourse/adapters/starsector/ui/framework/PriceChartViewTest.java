/*
 * 测试职责：验证共享 retained K 线的布局、裁剪、整档轴、吸附光标、覆盖标签、交易卡、视口操作与空状态。
 * 边界：只使用确定性样本和记录绘制上下文，不启动游戏、不读取真实字体、运行时或存档。
 * 失败诊断：先检查共享视图 bounds 和 clip 配对，再检查视口回调、文本和覆盖层/价格轴碰撞。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class PriceChartViewTest {
  @BeforeAll
  static void installChartCalculationTransport() {
    PriceChartFrameworkTestTransportV1.install();
  }

  @Test
  void shortHistoryCandlesStayRightAlignedAndHoverUsesTheirCenters() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    for (int index = 0; index < 11; index++) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              7200L + index, 0L, (92L + index) * Price.SCALE, 80L + index));
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, 11);
    PriceChartContentV1 content =
        PriceChartContentV1.builder(new TestCopy())
            .mode(PriceChartContentV1.ModeV1.CANDLE)
            .indicator(PriceChartIndicatorV1.NONE)
            .candles(candles)
            .initialViewport(PriceChartViewportV1.initial(candles.size()))
            .build();
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    float firstCenter =
        PriceChartBarGeometryV1.centerX(
            plot.x(), plot.width(), canvas.viewport().visiblePointCount(), 0);

    assertTrue(firstCenter > plot.x() + plot.width() * 0.5f);
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerMove(plot.x() + 12f, plot.y() + plot.height() * 0.4f, 0)));
    assertEquals(0, canvas.hoveredIndex());
    assertEquals(firstCenter, canvas.cursorX(), 0.01f);
  }

  @Test
  void englishAxisAndOhlcLabelsRemainCompleteWithoutEllipsis() {
    PriceChartContentV1 content =
        sampleContent(
            false,
            new TestListener(),
            PriceChartViewportV1.DEFAULT_VISIBLE_POINTS,
            0,
            new TestCopy(true));
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());

    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);

    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("Open:")));
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("Close:")));
    assertFalse(
        context.texts().stream().anyMatch(value -> value.contains("...:")),
        context.texts().toString());
  }

  @Test
  void sharedTreePaintsNiceAxisMetricsNonOverlappingOverlaysAndBalancedClips() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);

    assertNotNull(view.canvas());
    assertTrue(view.canvas().plotBounds().isPositive());
    assertTrue(view.canvas().axisTickCount() >= 3);
    assertTrue(view.canvas().axisTickCount() <= 5);
    assertEquals(view.canvas().axisTickCount(), view.canvas().priceAxisLabelBounds().size());
    assertEquals(5, view.canvas().headerMetricBounds().size());
    assertFalse(view.canvas().overlayLabelBounds().isEmpty());
    assertNoOverlap(view.canvas().overlayLabelBounds());
    assertNoOverlap(view.canvas().headerMetricBounds());
    assertDisjoint(view.canvas().priceAxisLabelBounds(), view.canvas().overlayLabelBounds());
    assertDisjoint(view.canvas().markerBounds(), view.canvas().overlayLabelBounds());
    assertInside(view.canvas().bounds(), view.canvas().plotBounds());
    assertTrue(view.canvas().previousCloseTagBounds().isPositive());
    assertInside(view.canvas().bounds(), view.canvas().previousCloseTagBounds());
    assertTrue(view.canvas().quoteValueBounds().isPositive());
    assertTrue(view.canvas().quoteChangeBounds().isPositive());
    assertFalse(
        overlaps(view.canvas().quoteValueBounds(), view.canvas().quoteChangeBounds()),
        "latest price overlaps change pill");
    assertInside(view.canvas().bounds(), view.canvas().quoteValueBounds());
    assertInside(view.canvas().bounds(), view.canvas().quoteChangeBounds());
    for (UiRect label : view.canvas().overlayLabelBounds()) {
      assertInside(view.canvas().bounds(), label);
    }
    for (UiRect metric : view.canvas().headerMetricBounds()) {
      assertInside(view.canvas().bounds(), metric);
    }
    for (UiRect label : view.canvas().priceAxisLabelBounds()) {
      assertInside(view.canvas().bounds(), label);
    }
    assertEquals(context.pushedClips().size(), context.popCount());
    assertFalse(context.fills().isEmpty());
    assertFalse(context.lines().isEmpty());
    assertFalse(context.texts().isEmpty());
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("MACD legend")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("VOL ")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("MA5 ")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("MA10 ")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("x2")));
    assertFalse(context.texts().stream().anyMatch(value -> value.contains("模拟量")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("K线周期")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("指标 / 显示范围")));
    assertToolbarGroupGeometry(view);
    for (Button button : view.toolbarButtons()) {
      assertTrue(button.bounds().height() >= 24f);
      assertTrue(button.bounds().width() >= 48f);
    }
  }

  @Test
  void wheelAndDragChangeLocalViewportsWithoutRebuildingToolbar() {
    TestListener listener = new TestListener();
    PriceChartContentV1 content = sampleContent(true, listener);
    PriceChartViewV1 view = new PriceChartViewV1(960, 640, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(960f, 640f), context);
    root.paint(context);
    Button dayButton = view.action("period-day");
    UiRect dayBounds = dayButton.bounds();
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    float centerX = plot.x() + plot.width() * 0.52f;
    float centerY = plot.y() + plot.height() * 0.46f;
    PriceChartViewportV1 initialX = canvas.viewport();
    PriceChartPriceViewportV1 initialY = canvas.priceViewport();

    assertTrue(root.dispatchInput(UiInputEventV1.wheel(centerX, centerY, 1f, 0)));
    assertEquals(initialX, canvas.viewport());
    assertNotEquals(initialY, canvas.priceViewport());

    PriceChartPriceViewportV1 afterY = canvas.priceViewport();
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.wheel(centerX, centerY, -1f, UiInputEventV1.MODIFIER_SHIFT)));
    assertNotEquals(initialX, canvas.viewport());
    assertEquals(afterY, canvas.priceViewport());

    PriceChartViewportV1 afterX = canvas.viewport();
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.wheel(centerX, centerY, 1f, UiInputEventV1.MODIFIER_CONTROL)));
    assertNotEquals(afterX, canvas.viewport());
    assertNotEquals(afterY, canvas.priceViewport());

    PriceChartViewportV1 beforeDrag = canvas.viewport();
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(canvas.isDragging());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(centerX + 120f, centerY, 0)));
    assertNotEquals(beforeDrag, canvas.viewport());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(centerX + 120f, centerY, 0)));
    assertFalse(canvas.isDragging());

    assertSame(dayButton, view.action("period-day"));
    assertEquals(dayBounds, dayButton.bounds());
    assertTrue(listener.committedCount() >= 2);
    assertEquals(initialX.totalPoints(), canvas.viewport().totalPoints());
  }

  @Test
  void hardwareReleaseDuringMoveStopsChartDragAndAllowsANewDrag() {
    TestListener listener = new TestListener();
    PriceChartContentV1 content = sampleContent(true, listener);
    PriceChartViewV1 view = new PriceChartViewV1(960, 640, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(960f, 640f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    float centerX = plot.x() + plot.width() * 0.52f;
    float centerY = plot.y() + plot.height() * 0.46f;

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(canvas.isDragging());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(centerX + 40f, centerY, 0, false)));
    assertFalse(canvas.isDragging());
    assertTrue(root.hasPointerCapture());
    PriceChartViewportV1 stopped = canvas.viewport();
    assertEquals(1, listener.committedCount());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(centerX + 120f, centerY, 0)));
    assertEquals(stopped, canvas.viewport());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(canvas.isDragging());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(centerX + 80f, centerY, 0)));
    assertNotEquals(stopped, canvas.viewport());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(centerX + 80f, centerY, 0)));
    assertFalse(canvas.isDragging());
    assertEquals(2, listener.committedCount());
  }

  @Test
  void pointerHoverUpdatesCrosshairReadoutAndClearsOutsidePlot() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(960, 640, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(960f, 640f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    float x = plot.x() + plot.width() * 0.4f;
    float y = plot.y() + plot.height() * 0.35f;

    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(x, y, 0)));
    assertTrue(canvas.hoveredIndex() >= 0);
    assertTrue(canvas.frame().cursorActive());
    assertTrue(canvas.cursorPriceRaw() > 0L);
    float snappedCenter =
        PriceChartBarGeometryV1.centerX(
            plot.x(), plot.width(), canvas.frame().visibleCandles().size(), canvas.hoveredIndex());
    assertEquals(snappedCenter, canvas.cursorX(), 0.01f);
    UiFrameworkTestSupport.RecordingRenderContext hoverContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(hoverContext);
    assertTrue(hoverContext.texts().stream().anyMatch(value -> value.contains("CURSOR")));

    assertFalse(root.dispatchInput(UiInputEventV1.pointerMove(4f, 4f, 0)));
    assertEquals(-1, canvas.hoveredIndex());
    assertFalse(canvas.frame().cursorActive());
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  @Test
  void narrowViewWrapsControlGroupsAndEmptyContentStaysReadable() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(420, 480, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(420f, 480f), context);
    root.paint(context);

    Button left = view.action("period-day");
    Button right = view.action("mode");
    assertTrue(right.bounds().y() > left.bounds().y());
    UiRect leftPlate = view.leftToolbarPlateBounds();
    UiRect rightPlate = view.rightToolbarPlateBounds();
    assertTrue(
        rightPlate.y() >= leftPlate.bottom() + 8f,
        "wrapped toolbar rows must not share a plate edge");
    assertToolbarGroupGeometry(view);
    assertInside(view.bounds(), left.bounds());
    assertInside(view.bounds(), right.bounds());
    assertInside(view.bounds(), view.canvas().bounds());
    assertEquals(context.pushedClips().size(), context.popCount());
    assertFalse(
        overlaps(view.canvas().quoteValueBounds(), view.canvas().quoteChangeBounds()),
        "narrow latest price overlaps change pill");

    PriceChartContentV1 empty =
        PriceChartContentV1.builder(new TestCopy())
            .actions(
                Collections.singletonList(
                    action("day", "日K", PriceChartContentV1.AlignmentV1.LEFT)))
            .emptyMessage("暂无可提交行情数据")
            .build();
    PriceChartViewV1 emptyView = new PriceChartViewV1(480, 260, empty);
    UiRoot emptyRoot = new UiRoot(emptyView);
    UiFrameworkTestSupport.RecordingRenderContext emptyContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    emptyRoot.layout(UiRect.viewport(480f, 260f), emptyContext);
    emptyRoot.paint(emptyContext);
    assertEquals(null, emptyView.canvas());
    assertTrue(emptyContext.texts().stream().anyMatch(value -> value.startsWith("暂无可提交行情数据")));
  }

  @Test
  void lineModeMacdKdjAndVolumePaintAcrossSupportedViewports() {
    int[][] viewports = {{760, 500}, {1000, 680}, {1200, 900}};
    for (int[] viewport : viewports) {
      PriceChartContentV1 content = sampleContent(true);
      PriceChartViewV1 view = new PriceChartViewV1(viewport[0], viewport[1], content);
      UiRoot root = new UiRoot(view);
      UiFrameworkTestSupport.RecordingRenderContext context =
          new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
      root.layout(UiRect.viewport(viewport[0], viewport[1]), context);
      root.paint(context);

      assertTrue(view.canvas().plotBounds().isPositive());
      assertTrue(view.canvas().priceAxisLabelBounds().size() >= 3);
      assertTrue(view.canvas().priceAxisLabelBounds().size() <= 5);
      assertNoOverlap(view.canvas().overlayLabelBounds());
      assertFalse(context.lines().isEmpty());
      assertFalse(context.fills().isEmpty());
      assertEquals(context.pushedClips().size(), context.popCount());
      for (UiNode child : view.children()) {
        assertInside(view.bounds(), child.bounds());
      }
    }
  }

  @Test
  void rightAxisLatestAndCursorPriceTagsAvoidTicksAndStayInsideAxis() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    UiRect latest = canvas.latestPriceTagBounds();
    assertTrue(latest.isPositive());
    assertTrue(latest.x() >= plot.right() - 0.01f, "latest price tag must sit on right axis");
    assertInside(canvas.bounds(), latest);
    assertTrue(canvas.priceAxisLabelBounds().size() >= 3);
    assertTrue(canvas.priceAxisLabelBounds().size() <= 5);
    UiRect previous = canvas.previousCloseTagBounds();
    assertTrue(previous.isPositive());
    assertFalse(overlaps(previous, latest));
    for (UiRect tick : canvas.priceAxisLabelBounds()) {
      assertFalse(overlaps(latest, tick), "latest tag overlaps axis tick");
      assertFalse(overlaps(previous, tick), "previous close tag overlaps axis tick");
    }

    float px = plot.x() + plot.width() * 0.55f;
    float py = plot.y() + plot.height() * 0.22f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(px, py, 0)));
    assertEquals(0, canvas.hoverPane());
    assertTrue(canvas.frame().cursorActive());
    root.paint(context);
    UiRect cursor = canvas.cursorPriceTagBounds();
    assertTrue(cursor.isPositive());
    assertTrue(cursor.x() >= plot.right() - 0.01f, "cursor price tag must sit on right axis");
    assertInside(canvas.bounds(), cursor);
    assertFalse(overlaps(cursor, canvas.latestPriceTagBounds()));
    assertFalse(overlaps(cursor, canvas.previousCloseTagBounds()));
    for (UiRect tick : canvas.priceAxisLabelBounds()) {
      assertFalse(overlaps(cursor, tick), "cursor tag overlaps axis tick");
    }
  }

  @Test
  void pointerHoverInVolumeAndIndicatorPanesKeepsCrosshair() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect volume = canvas.volumePaneBounds();
    UiRect indicator = canvas.indicatorPaneBounds();
    assertTrue(volume.isPositive());
    assertTrue(indicator.isPositive());

    int linesBefore = context.lines().size();
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerMove(
                volume.x() + volume.width() * 0.35f, volume.y() + volume.height() * 0.45f, 0)));
    assertEquals(1, canvas.hoverPane());
    assertTrue(canvas.frame().cursorActive());
    assertEquals(0L, canvas.cursorPriceRaw());
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerMove(
                indicator.x() + indicator.width() * 0.6f,
                indicator.y() + indicator.height() * 0.5f,
                0)));
    assertEquals(2, canvas.hoverPane());
    assertTrue(canvas.frame().cursorActive());
    assertFalse(canvas.cursorPriceTagBounds().isPositive());
    UiFrameworkTestSupport.RecordingRenderContext hoverContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(hoverContext);
    assertTrue(hoverContext.lines().size() > linesBefore);
    assertTrue(
        hoverContext.texts().stream().anyMatch(value -> value.startsWith("MACD legend")),
        "indicator legend must stay inside the indicator pane");
  }

  @Test
  void tradeCardShowsCompletedPairInsidePlotAndAvoidsLabels() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    int closeIndex = -1;
    List<PriceChartProjectedSeriesV1.CandleV1> visible = canvas.frame().visibleCandles();
    for (int index = 0; index < visible.size(); index++) {
      if (visible.get(index).endDayId() == 7200L + 110L) {
        closeIndex = index;
        break;
      }
    }
    assertTrue(closeIndex >= 0);
    float closeX =
        PriceChartBarGeometryV1.centerX(plot.x(), plot.width(), visible.size(), closeIndex);
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerMove(closeX, plot.y() + plot.height() * 0.35f, 0)));
    assertEquals(closeIndex, canvas.hoveredIndex());
    UiFrameworkTestSupport.RecordingRenderContext hoverContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(hoverContext);
    UiRect card = canvas.tradeCardBounds();
    assertTrue(card.isPositive());
    assertInside(plot, card);
    for (UiRect label : canvas.overlayLabelBounds()) {
      assertFalse(overlaps(card, label), "trade card overlaps overlay label");
    }
    for (UiRect marker : canvas.markerBounds()) {
      assertFalse(overlaps(card, marker), "trade card overlaps trade marker");
    }
    assertTrue(hoverContext.texts().stream().anyMatch(value -> value.contains("ROUND TRIP")));
    assertEquals(3, canvas.tradePnlTagBounds().size());
    assertNoOverlap(canvas.tradePnlTagBounds());
    assertTrue(hoverContext.texts().stream().anyMatch(value -> value.startsWith("LANE:")));
    assertTrue(hoverContext.texts().stream().anyMatch(value -> value.startsWith("3 trades:")));
    for (UiRect tag : canvas.tradePnlTagBounds()) {
      assertInside(canvas.bounds(), tag);
    }
    UiRect pnlTag = canvas.tradePnlTagBounds().get(0);
    assertTrue(pnlTag.isPositive());
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerMove(
                pnlTag.x() + pnlTag.width() * 0.5f, pnlTag.y() + pnlTag.height() * 0.5f, 0)));
    assertEquals(3, canvas.hoverPane());
    UiFrameworkTestSupport.RecordingRenderContext shelfContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(shelfContext);
    assertTrue(canvas.tradeCardBounds().isPositive());
    assertInside(plot, canvas.tradeCardBounds());
  }

  @Test
  void roundTripLaneCountsOnlyCompletedTradesInsideTheCurrentViewport() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();

    assertEquals(3, canvas.tradePnlTagBounds().size());
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("3 trades:")));
    int zoomAnchorIndex = -1;
    for (int index = 0; index < canvas.frame().visibleCandles().size(); index++) {
      if (canvas.frame().visibleCandles().get(index).endDayId() == 7200L + 112L) {
        zoomAnchorIndex = index;
        break;
      }
    }
    assertTrue(zoomAnchorIndex >= 0);
    float zoomAnchorX =
        PriceChartBarGeometryV1.centerX(
            plot.x(), plot.width(), canvas.frame().visibleCandles().size(), zoomAnchorIndex);
    while (canvas.viewport().canZoomIn()) {
      assertTrue(
          root.dispatchInput(
              UiInputEventV1.wheel(
                  zoomAnchorX,
                  plot.y() + plot.height() * 0.5f,
                  1f,
                  UiInputEventV1.MODIFIER_SHIFT)));
    }
    assertEquals(PriceChartViewportV1.MIN_VISIBLE_POINTS, canvas.viewport().visiblePointCount());

    UiFrameworkTestSupport.RecordingRenderContext zoomedContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(zoomedContext);
    assertEquals(3, canvas.tradePnlTagBounds().size());

    float centerX = plot.x() + plot.width() * 0.5f;
    float centerY = plot.y() + plot.height() * 0.5f;
    float pixelsPerPoint = plot.width() / Math.max(1f, canvas.viewport().visiblePointCount() - 1f);
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(
        root.dispatchInput(UiInputEventV1.pointerMove(centerX + pixelsPerPoint * 12f, centerY, 0)));
    assertTrue(
        root.dispatchInput(UiInputEventV1.pointerUp(centerX + pixelsPerPoint * 12f, centerY, 0)));
    UiFrameworkTestSupport.RecordingRenderContext pannedContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(pannedContext);
    assertEquals(0, canvas.tradePnlTagBounds().size());
    assertFalse(pannedContext.texts().stream().anyMatch(value -> value.startsWith("3 trades:")));
    assertTrue(pannedContext.texts().stream().anyMatch(value -> value.startsWith("LANE:")));
    assertTrue(pannedContext.texts().stream().anyMatch(value -> value.startsWith("0 trades:")));
    assertTrue(
        pannedContext.texts().stream().anyMatch(value -> value.startsWith("NO CLOSED TRIPS:")));
  }

  @Test
  void emptyRoundTripLaneStaysVisibleWithExplicitZeroState() {
    PriceChartContentV1 content =
        sampleContent(false, new TestListener(), PriceChartViewportV1.DEFAULT_VISIBLE_POINTS, 0);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();

    assertTrue(canvas.tradePnlTagBounds().isEmpty());
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("LANE:")));
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("0 trades:")));
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("NO CLOSED TRIPS:")));
    assertTrue(
        canvas.volumePaneBounds().y() - canvas.plotBounds().bottom() >= 28f,
        "empty round-trip lane must keep a stable shelf instead of collapsing layout");
  }

  @Test
  void denseRoundTripLaneAggregatesOverflowWithoutOverlappingTags() {
    PriceChartContentV1 content =
        sampleContent(false, new TestListener(), PriceChartViewportV1.DEFAULT_VISIBLE_POINTS, 20);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 680f), context);
    root.paint(context);
    PriceChartCanvasV1 canvas = view.canvas();

    List<UiRect> tags = canvas.tradePnlTagBounds();
    assertTrue(tags.size() >= 2);
    assertTrue(tags.size() < 20);
    assertNoOverlap(tags);
    for (UiRect tag : tags) {
      assertInside(canvas.bounds(), tag);
    }
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("20 trades:")));
    int omitted = 20 - (tags.size() - 1);
    String aggregate = "+" + omitted;
    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith(aggregate + ":")));
  }

  @Test
  void buySellAndRiskMarkerColorsFollowTheActiveDirectionPalette() {
    PriceChartContentV1.PaletteV1 chinese =
        new PriceChartContentV1.PaletteV1(
            0xffc0261c,
            0xff0a6b48,
            0xff2e6bff,
            0xff2563eb,
            0xffd6dbe4,
            0xff111827,
            0xff64748b,
            0xffb45309,
            0xffb45309,
            0xff2563eb,
            0xff7c3aed);
    PriceChartContentV1.PaletteV1 international =
        new PriceChartContentV1.PaletteV1(
            chinese.down(),
            chinese.up(),
            chinese.accent(),
            chinese.info(),
            chinese.grid(),
            chinese.text(),
            chinese.muted(),
            chinese.warm(),
            chinese.ma5(),
            chinese.ma10(),
            chinese.ma20());

    assertEquals(
        chinese.up(),
        PriceChartCanvasV1.overlayColor(chinese, PriceChartOverlayProjectionV1.Kind.BUY_FILL));
    assertEquals(
        chinese.down(),
        PriceChartCanvasV1.overlayColor(chinese, PriceChartOverlayProjectionV1.Kind.SELL_FILL));
    assertEquals(
        chinese.warm(),
        PriceChartCanvasV1.overlayColor(chinese, PriceChartOverlayProjectionV1.Kind.RISK_FILL));
    assertEquals(
        chinese.accent(),
        PriceChartCanvasV1.overlayColor(chinese, PriceChartOverlayProjectionV1.Kind.DO_T));
    assertEquals(
        "B", PriceChartCanvasV1.tradeMarkerCode(PriceChartOverlayProjectionV1.Kind.BUY_FILL));
    assertEquals(
        "S", PriceChartCanvasV1.tradeMarkerCode(PriceChartOverlayProjectionV1.Kind.SELL_FILL));
    assertEquals(
        "R", PriceChartCanvasV1.tradeMarkerCode(PriceChartOverlayProjectionV1.Kind.RISK_FILL));
    assertEquals("T", PriceChartCanvasV1.tradeMarkerCode(PriceChartOverlayProjectionV1.Kind.DO_T));
    assertEquals(
        international.up(),
        PriceChartCanvasV1.overlayColor(
            international, PriceChartOverlayProjectionV1.Kind.BUY_FILL));
    assertEquals(
        international.down(),
        PriceChartCanvasV1.overlayColor(
            international, PriceChartOverlayProjectionV1.Kind.SELL_FILL));
    assertNotEquals(
        PriceChartCanvasV1.overlayColor(chinese, PriceChartOverlayProjectionV1.Kind.BUY_FILL),
        PriceChartCanvasV1.overlayColor(
            international, PriceChartOverlayProjectionV1.Kind.BUY_FILL));
  }

  @Test
  void steadyRepaintReusesOneCurrentLayoutWithoutTextRemeasurement() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiTheme theme = UiTheme.defaults();
    CountingRenderContext first = new CountingRenderContext(theme);
    root.layout(UiRect.viewport(1000f, 680f), first);
    view.canvas().paint(first);

    PriceChartCanvasV1 canvas = view.canvas();
    assertEquals(1, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(1, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(1, canvas.hoverPaintLayoutBuildCountForTests());
    assertTrue(first.textWidthCalls() > 0);
    PriceChartContentV1.FrameV1 frame = canvas.frame();
    List<UiRect> overlay = canvas.overlayLabelBounds();
    List<UiRect> markers = canvas.markerBounds();
    List<UiRect> pnlTags = canvas.tradePnlTagBounds();
    List<UiRect> axisTicks = canvas.priceAxisLabelBounds();
    List<UiRect> metrics = canvas.headerMetricBounds();

    CountingRenderContext second = new CountingRenderContext(theme);
    canvas.paint(second);

    assertEquals(1, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(1, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(1, canvas.hoverPaintLayoutBuildCountForTests());
    assertEquals(0, second.textWidthCalls());
    assertSame(frame, canvas.frame());
    assertSame(overlay, canvas.overlayLabelBounds());
    assertSame(markers, canvas.markerBounds());
    assertSame(pnlTags, canvas.tradePnlTagBounds());
    assertSame(axisTicks, canvas.priceAxisLabelBounds());
    assertSame(metrics, canvas.headerMetricBounds());
    assertPaintCommandsEqual(first.delegate(), second.delegate());
  }

  @Test
  void unchangedPointerMoveKeepsFrameAndLocalVolumeHoverOnlyUpdatesHoverLayout() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiTheme theme = UiTheme.defaults();
    UiFrameworkTestSupport.RecordingRenderContext layoutContext =
        new UiFrameworkTestSupport.RecordingRenderContext(theme);
    root.layout(UiRect.viewport(1000f, 680f), layoutContext);
    root.paint(layoutContext);
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect volume = canvas.volumePaneBounds();
    assertTrue(volume.isPositive());
    float x = volume.x() + volume.width() * 0.45f;
    float y = volume.y() + volume.height() * 0.35f;

    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(x, y, 0)));
    canvas.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    int staticBuilds = canvas.staticPaintLayoutBuildCountForTests();
    int frameBuilds = canvas.framePaintLayoutBuildCountForTests();
    int hoverBuilds = canvas.hoverPaintLayoutBuildCountForTests();
    PriceChartContentV1.FrameV1 frame = canvas.frame();
    assertTrue(frameBuilds >= 2);

    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(x, y, 0)));
    assertSame(frame, canvas.frame());
    CountingRenderContext unchanged = new CountingRenderContext(theme);
    canvas.paint(unchanged);
    assertEquals(staticBuilds, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds, canvas.hoverPaintLayoutBuildCountForTests());
    assertEquals(0, unchanged.textWidthCalls());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(x, y + 1f, 0)));
    assertSame(frame, canvas.frame());
    CountingRenderContext vertical = new CountingRenderContext(theme);
    canvas.paint(vertical);
    assertEquals(staticBuilds, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds + 1, canvas.hoverPaintLayoutBuildCountForTests());
    assertEquals(0, vertical.textWidthCalls());

    float spacing =
        PriceChartBarGeometryV1.spacing(volume.width(), canvas.frame().visibleCandles().size());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(x - spacing * 2f, y + 1f, 0)));
    assertNotSame(frame, canvas.frame());
    CountingRenderContext horizontal = new CountingRenderContext(theme);
    canvas.paint(horizontal);
    assertEquals(staticBuilds, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds + 1, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds + 2, canvas.hoverPaintLayoutBuildCountForTests());
  }

  @Test
  void cachesInvalidateOnHoverGeometryBoundsThemeAndContentChange() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiTheme theme = UiTheme.defaults();
    root.layout(
        UiRect.viewport(1000f, 680f), new UiFrameworkTestSupport.RecordingRenderContext(theme));
    root.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    int staticBuilds = canvas.staticPaintLayoutBuildCountForTests();
    int frameBuilds = canvas.framePaintLayoutBuildCountForTests();
    int hoverBuilds = canvas.hoverPaintLayoutBuildCountForTests();
    List<UiRect> overlay = canvas.overlayLabelBounds();
    List<UiRect> markers = canvas.markerBounds();
    List<UiRect> pnlTags = canvas.tradePnlTagBounds();

    float x = plot.x() + plot.width() * 0.55f;
    float y = plot.y() + plot.height() * 0.3f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(x, y, 0)));
    CountingRenderContext hoveredContext = new CountingRenderContext(theme);
    root.paint(hoveredContext);
    assertEquals(staticBuilds, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds + 1, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds + 1, canvas.hoverPaintLayoutBuildCountForTests());
    assertTrue(canvas.cursorPriceTagBounds().isPositive());
    assertSame(overlay, canvas.overlayLabelBounds());
    assertSame(markers, canvas.markerBounds());
    assertSame(pnlTags, canvas.tradePnlTagBounds());
    assertFalse(overlaps(canvas.cursorPriceTagBounds(), canvas.latestPriceTagBounds()));
    assertFalse(overlaps(canvas.cursorPriceTagBounds(), canvas.previousCloseTagBounds()));
    for (UiRect tick : canvas.priceAxisLabelBounds()) {
      assertFalse(overlaps(canvas.cursorPriceTagBounds(), tick));
    }

    assertFalse(root.dispatchInput(UiInputEventV1.pointerMove(4f, 4f, 0)));
    root.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    assertEquals(staticBuilds, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds + 2, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds + 2, canvas.hoverPaintLayoutBuildCountForTests());
    assertFalse(canvas.cursorPriceTagBounds().isPositive());
    assertSame(overlay, canvas.overlayLabelBounds());
    assertSame(markers, canvas.markerBounds());
    assertSame(pnlTags, canvas.tradePnlTagBounds());

    PriceChartPriceViewportV1 beforeZoom = canvas.priceViewport();
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.wheel(
                plot.x() + plot.width() * 0.5f, plot.y() + plot.height() * 0.5f, 1f, 0)));
    assertNotEquals(beforeZoom, canvas.priceViewport());
    root.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    assertEquals(staticBuilds + 1, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds + 3, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds + 3, canvas.hoverPaintLayoutBuildCountForTests());
    assertNotSame(overlay, canvas.overlayLabelBounds());
    assertNotSame(markers, canvas.markerBounds());
    assertNotSame(pnlTags, canvas.tradePnlTagBounds());
    assertNoOverlap(canvas.overlayLabelBounds());
    assertNoOverlap(canvas.priceAxisLabelBounds());

    UiRect beforeBounds = canvas.bounds();
    root.layout(
        UiRect.viewport(920f, 620f), new UiFrameworkTestSupport.RecordingRenderContext(theme));
    assertNotEquals(beforeBounds, canvas.bounds());
    int staticBeforeBounds = canvas.staticPaintLayoutBuildCountForTests();
    int frameBeforeBounds = canvas.framePaintLayoutBuildCountForTests();
    int hoverBeforeBounds = canvas.hoverPaintLayoutBuildCountForTests();
    root.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    assertEquals(staticBeforeBounds + 1, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBeforeBounds + 1, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBeforeBounds + 1, canvas.hoverPaintLayoutBuildCountForTests());

    UiTheme alternateTheme =
        UiTheme.forDirectionConvention(PriceDirectionColorConvention.CHINESE, "zh-CN");
    assertNotSame(theme, alternateTheme);
    int staticBeforeTheme = canvas.staticPaintLayoutBuildCountForTests();
    int frameBeforeTheme = canvas.framePaintLayoutBuildCountForTests();
    int hoverBeforeTheme = canvas.hoverPaintLayoutBuildCountForTests();
    List<UiRect> overlayBeforeTheme = canvas.overlayLabelBounds();
    UiFrameworkTestSupport.RecordingRenderContext alternatePaint =
        new UiFrameworkTestSupport.RecordingRenderContext(alternateTheme);
    root.paint(alternatePaint);
    assertEquals(staticBeforeTheme + 1, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBeforeTheme + 1, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBeforeTheme + 1, canvas.hoverPaintLayoutBuildCountForTests());
    assertNotSame(overlayBeforeTheme, canvas.overlayLabelBounds());
    String alternateRail = Integer.toHexString(alternateTheme.colors().rail());
    assertTrue(
        alternatePaint.fills().stream()
            .anyMatch(value -> value.contains(":" + alternateRail + ":")));
    assertInside(canvas.bounds(), canvas.plotBounds());
    assertInside(canvas.bounds(), canvas.latestPriceTagBounds());

    PriceChartViewV1 alternateView = new PriceChartViewV1(1000, 680, sampleContent(true));
    UiRoot alternateRoot = new UiRoot(alternateView);
    CountingRenderContext alternateContext = new CountingRenderContext(theme);
    alternateRoot.layout(UiRect.viewport(1000f, 680f), alternateContext);
    alternateRoot.paint(alternateContext);
    assertEquals(1, alternateView.canvas().staticPaintLayoutBuildCountForTests());
    assertEquals(1, alternateView.canvas().framePaintLayoutBuildCountForTests());
    assertEquals(1, alternateView.canvas().hoverPaintLayoutBuildCountForTests());
    assertTrue(
        alternateContext.delegate().texts().stream()
            .anyMatch(value -> value.startsWith("MACD legend")));
  }

  @Test
  void cachedHoverAndTradeCardRepaintPreserveAxisOverlayAndPnlBounds() {
    PriceChartContentV1 content = sampleContent(false);
    PriceChartViewV1 view = new PriceChartViewV1(1000, 680, content);
    UiRoot root = new UiRoot(view);
    UiTheme theme = UiTheme.defaults();
    root.layout(
        UiRect.viewport(1000f, 680f), new UiFrameworkTestSupport.RecordingRenderContext(theme));
    root.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    PriceChartCanvasV1 canvas = view.canvas();
    UiRect plot = canvas.plotBounds();
    List<PriceChartProjectedSeriesV1.CandleV1> visible = canvas.frame().visibleCandles();
    int closeIndex = -1;
    for (int index = 0; index < visible.size(); index++) {
      if (visible.get(index).endDayId() == 7200L + 110L) {
        closeIndex = index;
        break;
      }
    }
    assertTrue(closeIndex >= 0);
    float closeX =
        PriceChartBarGeometryV1.centerX(plot.x(), plot.width(), visible.size(), closeIndex);
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerMove(closeX, plot.y() + plot.height() * 0.35f, 0)));
    CountingRenderContext firstHover = new CountingRenderContext(theme);
    canvas.paint(firstHover);
    int staticBuilds = canvas.staticPaintLayoutBuildCountForTests();
    int frameBuilds = canvas.framePaintLayoutBuildCountForTests();
    int hoverBuilds = canvas.hoverPaintLayoutBuildCountForTests();
    UiRect card = canvas.tradeCardBounds();
    List<UiRect> overlay = canvas.overlayLabelBounds();
    List<UiRect> markers = canvas.markerBounds();
    List<UiRect> pnlTags = canvas.tradePnlTagBounds();
    UiRect cursorTag = canvas.cursorPriceTagBounds();
    assertTrue(card.isPositive());
    assertTrue(cursorTag.isPositive());
    assertInside(plot, card);
    for (UiRect label : overlay) {
      assertFalse(overlaps(card, label));
    }
    for (UiRect marker : markers) {
      assertFalse(overlaps(card, marker));
    }

    CountingRenderContext secondHover = new CountingRenderContext(theme);
    canvas.paint(secondHover);
    assertEquals(staticBuilds, canvas.staticPaintLayoutBuildCountForTests());
    assertEquals(frameBuilds, canvas.framePaintLayoutBuildCountForTests());
    assertEquals(hoverBuilds, canvas.hoverPaintLayoutBuildCountForTests());
    assertEquals(0, secondHover.textWidthCalls());
    assertEquals(card, canvas.tradeCardBounds());
    assertEquals(cursorTag, canvas.cursorPriceTagBounds());
    assertSame(overlay, canvas.overlayLabelBounds());
    assertSame(markers, canvas.markerBounds());
    assertSame(pnlTags, canvas.tradePnlTagBounds());
    assertPaintCommandsEqual(firstHover.delegate(), secondHover.delegate());

    assertFalse(root.dispatchInput(UiInputEventV1.pointerMove(4f, 4f, 0)));
    root.paint(new UiFrameworkTestSupport.RecordingRenderContext(theme));
    assertFalse(canvas.tradeCardBounds().isPositive());
    assertFalse(canvas.cursorPriceTagBounds().isPositive());
    assertSame(pnlTags, canvas.tradePnlTagBounds());
  }

  private static void assertPaintCommandsEqual(
      UiFrameworkTestSupport.RecordingRenderContext expected,
      UiFrameworkTestSupport.RecordingRenderContext actual) {
    assertEquals(expected.fills(), actual.fills());
    assertEquals(expected.fillBounds(), actual.fillBounds());
    assertEquals(expected.roundedFills(), actual.roundedFills());
    assertEquals(expected.roundedStrokes(), actual.roundedStrokes());
    assertEquals(expected.lines(), actual.lines());
    assertEquals(expected.strokes(), actual.strokes());
    assertEquals(expected.texts(), actual.texts());
    assertEquals(expected.pushedClips(), actual.pushedClips());
    assertEquals(expected.popCount(), actual.popCount());
  }

  private static PriceChartContentV1 sampleContent(boolean lineMode) {
    return sampleContent(lineMode, new TestListener());
  }

  private static PriceChartContentV1 sampleContent(boolean lineMode, TestListener listener) {
    return sampleContent(lineMode, listener, PriceChartViewportV1.DEFAULT_VISIBLE_POINTS);
  }

  private static PriceChartContentV1 sampleContent(
      boolean lineMode, TestListener listener, int preferredVisiblePoints) {
    return sampleContent(lineMode, listener, preferredVisiblePoints, 3);
  }

  private static PriceChartContentV1 sampleContent(
      boolean lineMode, TestListener listener, int preferredVisiblePoints, int tradeCount) {
    return sampleContent(
        lineMode, listener, preferredVisiblePoints, tradeCount, new TestCopy(false));
  }

  private static PriceChartContentV1 sampleContent(
      boolean lineMode,
      TestListener listener,
      int preferredVisiblePoints,
      int tradeCount,
      PriceChartContentV1.CopyV1 copy) {
    if (tradeCount < 0 || tradeCount > 20) {
      throw new IllegalArgumentException("tradeCount must be between 0 and 20");
    }
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    int sampleCount = 160;
    for (int index = 0; index < sampleCount; index++) {
      double wave = Math.sin(index * 0.23d) * 12d;
      long raw =
          Math.round(Math.max(55d, Math.min(125d, 92d + wave + (index % 7) * 0.35d)) * Price.SCALE);
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              7200L + index, 0L, raw, 90L + (index * 13L) % 110L));
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, sampleCount);
    long currentDay = 7200L + sampleCount - 1L;
    long last = candles.get(candles.size() - 1).close();
    List<PriceChartOverlayProjectionV1.InputV1> overlayInputs =
        Arrays.asList(
            overlay(PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE, last, -1L, -1L, "current"),
            overlay(PriceChartOverlayProjectionV1.Kind.POSITION_COST, 884_000L, -1L, -1L, "cost"),
            overlay(PriceChartOverlayProjectionV1.Kind.LIMIT_BUY, 840_000L, -1L, -1L, "buy"),
            overlay(PriceChartOverlayProjectionV1.Kind.LIMIT_SELL, 1_020_000L, -1L, -1L, "sell"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.LIMIT_SELL, 1_020_000L, -1L, -1L, "sell-second"),
            overlay(PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER, 820_000L, -1L, -1L, "stop"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.BUY_FILL,
                candles.get(24).close(),
                candles.get(24).endDayId(),
                0L,
                "fill-buy"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.SELL_FILL,
                candles.get(43).close(),
                candles.get(43).endDayId(),
                0L,
                "fill-sell"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.RISK_FILL,
                candles.get(55).close(),
                candles.get(55).endDayId(),
                0L,
                "fill-risk"));
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project("test-instrument", currentDay, 0L, overlayInputs);
    List<PriceChartTradeSummaryV1.SummaryV1> tradeSummaries =
        new ArrayList<PriceChartTradeSummaryV1.SummaryV1>();
    int closeStart = 113 - tradeCount;
    int openStart = closeStart - tradeCount;
    for (int index = 0; index < tradeCount; index++) {
      long quantity = 100L + index * 25L;
      int openIndex = openStart + index;
      int closeIndex = closeStart + index;
      long openPrice = candles.get(openIndex).close();
      long closePrice = candles.get(closeIndex).close();
      long realizedPnl = Math.multiplyExact(closePrice - openPrice, quantity);
      long cost = Math.multiplyExact(openPrice, quantity);
      tradeSummaries.add(
          new PriceChartTradeSummaryV1.SummaryV1(
              "test-instrument",
              "test-close-" + index,
              "test-open-" + index,
              false,
              quantity,
              openPrice,
              closePrice,
              candles.get(openIndex).endDayId(),
              0L,
              candles.get(closeIndex).endDayId(),
              0L,
              realizedPnl,
              OptionalLong.of(cost)));
    }
    return PriceChartContentV1.builder(copy)
        .mode(lineMode ? PriceChartContentV1.ModeV1.LINE : PriceChartContentV1.ModeV1.CANDLE)
        .indicator(lineMode ? PriceChartIndicatorV1.MACD : PriceChartIndicatorV1.KDJ)
        .volumeVisible(true)
        .candles(candles)
        .overlays(overlays)
        .tradeSummaries(tradeSummaries)
        .eventInputs(
            Arrays.asList(
                new PriceChartEventMarkerProjectionV1.InputV1(
                    candles.get(12).endDayId(), 140L, "event-up"),
                new PriceChartEventMarkerProjectionV1.InputV1(
                    candles.get(31).endDayId(), -90L, "event-down")))
        .actions(
            Arrays.asList(
                action("period-day", "日K", PriceChartContentV1.AlignmentV1.LEFT),
                action("period-week", "周K", PriceChartContentV1.AlignmentV1.LEFT),
                action("period-month", "月K", PriceChartContentV1.AlignmentV1.LEFT),
                action("period-year", "年K", PriceChartContentV1.AlignmentV1.LEFT),
                action("mode", "K线", PriceChartContentV1.AlignmentV1.RIGHT),
                action("follow", "最新", PriceChartContentV1.AlignmentV1.RIGHT),
                action("reset", "复位", PriceChartContentV1.AlignmentV1.RIGHT),
                action("kdj", "KDJ", PriceChartContentV1.AlignmentV1.RIGHT),
                action("macd", "MACD", PriceChartContentV1.AlignmentV1.RIGHT),
                action("volume", "量", PriceChartContentV1.AlignmentV1.RIGHT)))
        .watchlistAction(action("watchlist", "移除自选", PriceChartContentV1.AlignmentV1.RIGHT))
        .leftToolbarCaption("K线周期")
        .rightToolbarCaption("指标 / 显示范围")
        .helpText("日K | Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动")
        .flatHistoryMessage("当前只有单一或平坦的已提交样本；K 线保持中性显示。")
        .initialViewport(PriceChartViewportV1.create(candles.size(), preferredVisiblePoints))
        .listener(listener)
        .build();
  }

  private static PriceChartContentV1.ActionV1 action(
      String id, String label, PriceChartContentV1.AlignmentV1 alignment) {
    return new PriceChartContentV1.ActionV1(
        id,
        label,
        true,
        "period-day".equals(id),
        "period-day".equals(id)
            ? PriceChartContentV1.ToneV1.ACCENT
            : PriceChartContentV1.ToneV1.INFO,
        alignment,
        new Runnable() {
          @Override
          public void run() {
            return;
          }
        });
  }

  private static PriceChartOverlayProjectionV1.InputV1 overlay(
      PriceChartOverlayProjectionV1.Kind kind,
      long priceRaw,
      long dayId,
      long tick,
      String sourceId) {
    return new PriceChartOverlayProjectionV1.InputV1(
        "test-instrument", kind, priceRaw, dayId, tick, sourceId);
  }

  private static void assertNoOverlap(List<UiRect> bounds) {
    for (int left = 0; left < bounds.size(); left++) {
      for (int right = left + 1; right < bounds.size(); right++) {
        assertFalse(
            overlaps(bounds.get(left), bounds.get(right)),
            "overlay labels overlap: " + bounds.get(left) + " / " + bounds.get(right));
      }
    }
  }

  private static void assertToolbarGroupGeometry(PriceChartViewV1 view) {
    UiRect leftPlate = view.leftToolbarPlateBounds();
    UiRect rightPlate = view.rightToolbarPlateBounds();
    UiRect leftCaption = view.leftToolbarCaptionBounds();
    UiRect rightCaption = view.rightToolbarCaptionBounds();
    assertTrue(leftPlate.isPositive(), "left toolbar plate missing");
    assertTrue(rightPlate.isPositive(), "right toolbar plate missing");
    assertTrue(leftCaption.isPositive(), "left toolbar caption missing");
    assertTrue(rightCaption.isPositive(), "right toolbar caption missing");
    assertTrue(leftPlate.y() >= 12f, "left toolbar plate presses the chart panel border");
    assertTrue(rightPlate.y() >= 12f, "right toolbar plate presses the chart panel border");
    for (int index = 0; index < 2; index++) {
      UiRect plate = index == 0 ? leftPlate : rightPlate;
      UiRect caption = index == 0 ? leftCaption : rightCaption;
      assertTrue(caption.x() >= plate.x() + 6f, "caption lacks left inner padding");
      assertTrue(caption.right() <= plate.right() - 6f, "caption lacks right inner padding");
      assertTrue(caption.y() >= plate.y() + 6f, "caption presses the plate top edge");
      assertTrue(caption.bottom() <= plate.bottom() - 6f, "caption exceeds plate inner area");
      assertInside(view.bounds(), plate);
      assertInside(plate, caption);
    }
    for (Button button : view.toolbarButtons()) {
      boolean inLeft = inside(leftPlate, button.bounds());
      boolean inRight = inside(rightPlate, button.bounds());
      assertTrue(inLeft || inRight, "toolbar button outside both group plates");
      UiRect caption = inLeft ? leftCaption : rightCaption;
      assertTrue(
          button.bounds().y() >= caption.bottom() + 4f,
          "toolbar button crowds or overlaps group caption");
    }
  }

  private static void assertDisjoint(List<UiRect> first, List<UiRect> second) {
    for (UiRect left : first) {
      for (UiRect right : second) {
        assertFalse(overlaps(left, right), "price axis overlaps overlay label");
      }
    }
  }

  private static boolean overlaps(UiRect left, UiRect right) {
    return left.x() < right.right()
        && right.x() < left.right()
        && left.y() < right.bottom()
        && right.y() < left.bottom();
  }

  private static boolean inside(UiRect outer, UiRect inner) {
    return inner.x() >= outer.x() - 0.01f
        && inner.y() >= outer.y() - 0.01f
        && inner.right() <= outer.right() + 0.01f
        && inner.bottom() <= outer.bottom() + 0.01f;
  }

  private static void assertInside(UiRect outer, UiRect inner) {
    assertTrue(inside(outer, inner));
  }

  private static final class TestCopy implements PriceChartContentV1.CopyV1 {
    private final boolean longEnglish;

    private TestCopy() {
      this(false);
    }

    private TestCopy(boolean longEnglish) {
      this.longEnglish = longEnglish;
    }

    @Override
    public String instrumentName() {
      return "Test Works";
    }

    @Override
    public String periodLabel() {
      return "Day";
    }

    @Override
    public String openLabel() {
      return longEnglish ? "Open" : "O";
    }

    @Override
    public String highLabel() {
      return longEnglish ? "High" : "H";
    }

    @Override
    public String lowLabel() {
      return longEnglish ? "Low" : "L";
    }

    @Override
    public String closeLabel() {
      return longEnglish ? "Close" : "C";
    }

    @Override
    public String volumeLabel() {
      return longEnglish ? "Vol" : "VOL";
    }

    @Override
    public String previousCloseLabel() {
      return longEnglish ? "Prev" : "PREV";
    }

    @Override
    public String tradeProfitLabel() {
      return "PnL";
    }

    @Override
    public String tradeHoldingLabel() {
      return "QTY";
    }

    @Override
    public String axisPercentLabel(long referenceRaw, long priceRaw) {
      return BigDecimalPercent.format(referenceRaw, priceRaw);
    }

    @Override
    public String tradePnlLabel(long realizedPnlMinorUnits) {
      return "ROUND TRIP " + realizedPnlMinorUnits;
    }

    @Override
    public String tradeReturnLabel(long realizedPnlMinorUnits, long costMinorUnits) {
      return "+12.50%";
    }

    @Override
    public String tradeQuantityLabel(long quantityUnits) {
      return quantityUnits + " shares";
    }

    @Override
    public String tradeMoreLabel(int count) {
      return "+" + count;
    }

    @Override
    public String tradeLaneLabel() {
      return "LANE";
    }

    @Override
    public String tradeLaneCountLabel(int count) {
      return count + " trades";
    }

    @Override
    public String tradeLaneEmptyLabel() {
      return "NO CLOSED TRIPS";
    }

    @Override
    public String volumeValueLabel(long volumeUnits) {
      return volumeUnits > 0L ? Long.toString(volumeUnits) : "-";
    }

    @Override
    public List<PriceChartContentV1.LabelPartV1> volumeLegendParts(
        PriceChartContentV1.FrameV1 frame) {
      List<PriceChartContentV1.LabelPartV1> parts =
          new ArrayList<PriceChartContentV1.LabelPartV1>();
      parts.add(new PriceChartContentV1.LabelPartV1("VOL ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              volumeValueLabel(frame.headerCandle().volumeUnits()),
              PriceChartContentV1.ToneV1.TEXT));
      parts.add(new PriceChartContentV1.LabelPartV1("   MA5 ", PriceChartContentV1.ToneV1.MA5));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              frame.volumeMovingAverage5Units().isPresent()
                  ? Long.toString(frame.volumeMovingAverage5Units().getAsLong())
                  : "-",
              PriceChartContentV1.ToneV1.MA5));
      parts.add(new PriceChartContentV1.LabelPartV1("   MA10 ", PriceChartContentV1.ToneV1.MA10));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              frame.volumeMovingAverage10Units().isPresent()
                  ? Long.toString(frame.volumeMovingAverage10Units().getAsLong())
                  : "-",
              PriceChartContentV1.ToneV1.MA10));
      return parts;
    }

    @Override
    public String ohlcHeader(PriceChartContentV1.FrameV1 frame) {
      return "OHLC " + frame.headerOpen() + "/" + frame.headerClose();
    }

    @Override
    public String readout(PriceChartContentV1.FrameV1 frame) {
      return "VIEW "
          + (frame.visibleStart() + 1)
          + "-"
          + frame.viewport().endExclusive()
          + "/"
          + frame.totalPoints()
          + (frame.cursorActive() ? " CURSOR " + frame.cursorPriceRaw() : "");
    }

    @Override
    public String indicatorLegend(PriceChartContentV1.FrameV1 frame) {
      return "MACD legend " + frame.indicator();
    }

    @Override
    public String priceLabel(long raw) {
      return longEnglish
          ? java.math.BigDecimal.valueOf(raw, 4)
              .setScale(2, java.math.RoundingMode.HALF_UP)
              .toPlainString()
          : "P" + raw;
    }

    @Override
    public String dateLabel(long dayId, long tick) {
      return "D" + dayId;
    }

    @Override
    public String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw) {
      return kind.name().replace('_', ' ') + " " + priceRaw;
    }

    @Override
    public String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw, int count) {
      String base = overlayLabel(kind, priceRaw);
      return count > 1 ? base + " x" + count : base;
    }
  }

  private static final class BigDecimalPercent {
    private static String format(long referenceRaw, long priceRaw) {
      if (referenceRaw <= 0L) {
        return "-";
      }
      double value = (priceRaw - referenceRaw) * 100d / referenceRaw;
      return String.format(java.util.Locale.ROOT, "%+.2f%%", value);
    }
  }

  private static final class CountingRenderContext implements UiRenderContext {
    private final UiFrameworkTestSupport.RecordingRenderContext delegate;
    private int textWidthCalls;

    private CountingRenderContext(UiTheme theme) {
      delegate = new UiFrameworkTestSupport.RecordingRenderContext(theme);
    }

    private UiFrameworkTestSupport.RecordingRenderContext delegate() {
      return delegate;
    }

    private int textWidthCalls() {
      return textWidthCalls;
    }

    @Override
    public UiTheme theme() {
      return delegate.theme();
    }

    @Override
    public long animationTimeNanos() {
      return delegate.animationTimeNanos();
    }

    @Override
    public void fill(UiRect bounds, int argb, float opacity) {
      delegate.fill(bounds, argb, opacity);
    }

    @Override
    public void fillBatch(List<UiRect> bounds, int argb, float opacity) {
      delegate.fillBatch(bounds, argb, opacity);
    }

    @Override
    public void fillRounded(UiRect bounds, float radius, int argb, float opacity) {
      delegate.fillRounded(bounds, radius, argb, opacity);
    }

    @Override
    public void drawLine(
        float x1, float y1, float x2, float y2, int argb, float width, float opacity) {
      delegate.drawLine(x1, y1, x2, y2, argb, width, opacity);
    }

    @Override
    public void drawLines(List<LineSegment> lines, int argb, float width, float opacity) {
      delegate.drawLines(lines, argb, width, opacity);
    }

    @Override
    public void stroke(UiRect bounds, int argb, float borderWidth, float opacity) {
      delegate.stroke(bounds, argb, borderWidth, opacity);
    }

    @Override
    public void strokeRounded(
        UiRect bounds, float radius, int argb, float borderWidth, float opacity) {
      delegate.strokeRounded(bounds, radius, argb, borderWidth, opacity);
    }

    @Override
    public float textWidth(String text, String fontKey) {
      textWidthCalls++;
      return delegate.textWidth(text, fontKey);
    }

    @Override
    public void drawText(
        String text,
        UiRect bounds,
        String fontKey,
        int argb,
        float opacity,
        UiTextAlignment alignment) {
      delegate.drawText(text, bounds, fontKey, argb, opacity, alignment);
    }

    @Override
    public void drawSprite(
        String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
      delegate.drawSprite(resourceKey, bounds, tintArgb, opacity, fitMode);
    }

    @Override
    public void drawNinePatch(
        String resourceKey, UiRect bounds, UiInsets slices, int tintArgb, float opacity) {
      delegate.drawNinePatch(resourceKey, bounds, slices, tintArgb, opacity);
    }

    @Override
    public void drawNinePatch(
        String resourceKey,
        UiRect bounds,
        UiInsets slices,
        int tintArgb,
        float opacity,
        UiBlendMode blendMode) {
      delegate.drawNinePatch(resourceKey, bounds, slices, tintArgb, opacity, blendMode);
    }

    @Override
    public void pushClip(UiRect clip) {
      delegate.pushClip(clip);
    }

    @Override
    public void popClip() {
      delegate.popClip();
    }
  }

  private static final class TestListener implements PriceChartContentV1.ViewportListenerV1 {
    private int changes;
    private int committed;

    @Override
    public void changed(
        PriceChartViewportV1 horizontal, PriceChartPriceViewportV1 vertical, boolean isCommitted) {
      changes++;
      if (isCommitted) {
        committed++;
      }
    }

    private int committedCount() {
      return committed;
    }
  }
}
