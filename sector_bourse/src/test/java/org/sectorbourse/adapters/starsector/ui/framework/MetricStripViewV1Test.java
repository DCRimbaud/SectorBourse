/*
 * 测试职责：验证共享指标卡条按宽度换行、文本可读且卡片互不重叠。
 * 边界：纯 UI 组件测试，不读取游戏、运行时、存档或业务数值。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

final class MetricStripViewV1Test {
  @Test
  void wideMetricsStayOnOneRowAndNarrowMetricsWrap() {
    MetricStripViewV1 wide = view(900, metrics());
    wide.measure(MeasureSpec.exactly(900), MeasureSpec.unspecified());
    // 88px 由共享逻辑字体行盒推导：17px 标签 + 29px 数值 + 16px 说明 + 两处 3px
    // 行距与上下各 10px 内边距；行盒随实际字形带变化，不能再退回固定 68px。
    assertEquals(88, wide.measure(MeasureSpec.exactly(900), MeasureSpec.unspecified()).height());
    assertEquals(4, cards(wide).size());

    MetricStripViewV1 narrow = view(300, metrics());
    MeasureResult narrowMeasure =
        narrow.measure(MeasureSpec.exactly(300), MeasureSpec.unspecified());
    assertTrue(narrowMeasure.height() > 200f, narrowMeasure.toString());
    assertEquals(4, cards(narrow).size());
  }

  @Test
  void paintDrawsEveryMetricValueAndStaysInsideOwnBounds() {
    MetricStripViewV1 strip = view(760, metrics());
    UiRoot root = new UiRoot(strip);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(760f, 100f), context);
    root.paint(context);

    for (String value : Arrays.asList("1.24M", "824.20K", "40", "Healthy")) {
      assertTrue(
          context.texts().stream().anyMatch(text -> text.startsWith(value + ":")),
          "missing painted metric value " + value + " in " + context.texts());
    }
    for (UiNode card : cards(strip)) {
      assertTrue(card.bounds().isPositive(), card.toString());
      assertFalse(card.bounds().width() < 50f, card.toString());
    }
  }

  @Test
  void sparklineDrawsOnlyWhenRealSeriesIsProvided() {
    MetricStripViewV1 withTrend =
        view(
            420,
            java.util.Collections.singletonList(
                new MetricStripViewV1.MetricV1(
                    "Last", "1,367.70", "Session +0.09%", 0xff125d86, series(72, 0.25f))));
    UiRoot trendRoot = new UiRoot(withTrend);
    UiFrameworkTestSupport.RecordingRenderContext trendContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    trendRoot.layout(UiRect.viewport(420f, 90f), trendContext);
    trendRoot.paint(trendContext);
    assertFalse(trendContext.lineSegments().isEmpty());

    MetricStripViewV1 plain =
        view(
            420,
            java.util.Collections.singletonList(
                new MetricStripViewV1.MetricV1("Last", "1,367.70", "", 0xff125d86)));
    UiRoot plainRoot = new UiRoot(plain);
    UiFrameworkTestSupport.RecordingRenderContext plainContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    plainRoot.layout(UiRect.viewport(420f, 90f), plainContext);
    plainRoot.paint(plainContext);
    assertTrue(plainContext.lineSegments().isEmpty());
  }

  @Test
  void shortOrFlatSeriesDoesNotAmplifyNoiseIntoASparklineOrFallbackFacet() {
    for (float[] values : new float[][] {series(19, 0.3f), series(72, 0.0001f)}) {
      MetricStripViewV1 strip =
          view(
              420,
              java.util.Collections.singletonList(
                  new MetricStripViewV1.MetricV1("Last", "1,367.70", "", 0xff125d86, values)));
      UiRoot root = new UiRoot(strip);
      UiFrameworkTestSupport.RecordingRenderContext context =
          new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
      root.layout(UiRect.viewport(420f, 90f), context);
      root.paint(context);
      assertTrue(
          context.lineSegments().isEmpty(),
          "short or effectively flat series must not draw a misleading sparkline");
      // 不绘制真实走势时也不能恢复已否决的右上角切面装饰，卡片保持完整的文字安全区。
      assertTrue(cornerFacetBounds(context).isEmpty());
    }
  }

  @Test
  void cardsUseSinglePanelContourWithoutCornerFacetDecor() {
    MetricStripViewV1 strip = view(900, metrics());
    UiRoot root = new UiRoot(strip);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(900f, 100f), context);
    root.paint(context);

    java.util.List<UiNode> cardNodes = cards(strip);
    java.util.List<UiRect> facets = cornerFacetBounds(context);
    assertTrue(facets.isEmpty(), "指标卡已改用单层描边，不应再绘制双层黄色切角");
    for (UiNode cardNode : cardNodes) {
      UiRect card = cardNode.bounds();
      assertTrue(card.isPositive(), card.toString());
      // 移除装饰占位后，卡片中的所有文字都必须仍在各自卡片内部，不能借删除切面之名溢出。
      for (UiRect text : context.textBounds()) {
        if (text.x() >= card.x() && text.x() < card.right()) {
          assertTrue(
              card.contains(text.x() + 1f, text.y() + 1f),
              text + " must begin inside its metric card " + card);
          assertTrue(
              text.right() <= card.right(), text + " must not overflow its metric card " + card);
        }
      }
    }
  }

  @Test
  void realSparklineReplacesDecorativeCornerFacet() {
    MetricStripViewV1 withTrend =
        view(
            420,
            java.util.Collections.singletonList(
                new MetricStripViewV1.MetricV1(
                    "Last", "1,367.70", "Session +0.09%", 0xff125d86, series(72, 0.25f))));
    UiRoot root = new UiRoot(withTrend);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(420f, 90f), context);
    root.paint(context);
    assertTrue(cornerFacetBounds(context).isEmpty());
    assertFalse(context.lineSegments().isEmpty());
  }

  @Test
  void listSparklineReusesMinimumPointsRangeGateAndChaikinSmoothing() {
    assertTrue(MetricStripViewV1.normalizeSparkline(pointList(series(19, 0.2f))).length == 0);
    assertTrue(MetricStripViewV1.normalizeSparkline(pointList(series(72, 0.0001f))).length == 0);
    float[] normalized = MetricStripViewV1.normalizeSparkline(pointList(series(72, 0.25f)));
    assertTrue(normalized.length > 20);
    for (float value : normalized) {
      assertTrue(value >= 0.05f && value <= 0.95f);
    }
  }

  private static float[] series(int count, float rise) {
    float[] values = new float[count];
    for (int index = 0; index < count; index++) {
      values[index] =
          (float) (100d + index * rise + Math.sin(index * 0.31d) * Math.min(1.2d, rise * 2.5d));
    }
    return values;
  }

  private static java.util.List<Float> pointList(float[] values) {
    java.util.List<Float> points = new java.util.ArrayList<Float>(values.length);
    for (float value : values) {
      points.add(Float.valueOf(value));
    }
    return points;
  }

  private static java.util.List<UiRect> cornerFacetBounds(
      UiFrameworkTestSupport.RecordingRenderContext context) {
    return context.chamferedFillBounds().stream()
        .filter(rect -> rect.width() <= 50f && rect.height() <= 40f)
        .collect(java.util.stream.Collectors.toList());
  }

  private static MetricStripViewV1 view(
      int width, java.util.List<MetricStripViewV1.MetricV1> metrics) {
    return new MetricStripViewV1(width, metrics);
  }

  private static java.util.List<UiNode> cards(MetricStripViewV1 view) {
    return ((UiContainer) view.children().get(0)).children();
  }

  private static java.util.List<MetricStripViewV1.MetricV1> metrics() {
    return Arrays.asList(
        new MetricStripViewV1.MetricV1("Net assets", "1.24M", "", 0xff125d86),
        new MetricStripViewV1.MetricV1("Cash", "824.20K", "", 0xff2f6f9f),
        new MetricStripViewV1.MetricV1("Positions", "40", "", 0xff202a33),
        new MetricStripViewV1.MetricV1("Risk", "Healthy", "", 0xff2f855a));
  }
}
