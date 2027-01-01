/*
 * 测试职责：验证共享指标卡条按宽度换行、文本可读且卡片互不重叠。
 * 边界：纯 UI 组件测试，不读取游戏、运行时、存档或业务数值。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
  void sparklineReusesMinimumPointsRangeGateAndChaikinSmoothing() {
    assertTrue(MetricStripViewV1.normalizeSparkline(series(19, 0.2f)).length == 0);
    assertTrue(MetricStripViewV1.normalizeSparkline(series(72, 0.0001f)).length == 0);
    float[] normalized = MetricStripViewV1.normalizeSparkline(series(720, 0.25f));
    // 24 控制点经两次 Chaikin 精确扩展为 1 + 2×2×(24-1) + 1 = 96 点，即 95 条线段；
    // 锁定精确预算，防止以后顺手提高控制点数量却把每帧顶点提交量悄悄翻倍。
    assertEquals(96, normalized.length, normalized.length + " points");
    for (float value : normalized) {
      assertTrue(value >= 0.05f && value <= 0.95f);
    }

    // 有限输入并不保证 float 极差在 float 运算里有限；大值序列仍须产出有限归一化点，
    // 不能把 Infinity/NaN 传进线段坐标和 OpenGL 顶点。
    float[] extreme = new float[720];
    for (int index = 0; index < extreme.length; index++) {
      extreme[index] = index % 2 == 0 ? -Float.MAX_VALUE : Float.MAX_VALUE;
    }
    float[] normalizedExtreme = MetricStripViewV1.normalizeSparkline(extreme);
    assertEquals(96, normalizedExtreme.length);
    for (float value : normalizedExtreme) {
      assertTrue(Float.isFinite(value), "extreme finite input produced " + value);
      assertTrue(value >= 0.05f && value <= 0.95f, "extreme normalized value " + value);
    }
  }

  @Test
  void twoYearSparklineUsesSingleCrispDirectionalStrokeAndArrow() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    float[] rising = series(720, 0.20f);
    // 卡片 tone 故意使用 warning，证明折线方向来自真实序列首尾涨跌，而不是沿用文字语义色。
    MetricStripViewV1 strip =
        view(
            420,
            java.util.Collections.singletonList(
                new MetricStripViewV1.MetricV1(
                    "Last", "1,367.70", "Two-year trend", colors.warning(), rising)));
    UiRoot root = new UiRoot(strip);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(420f, 90f), context);
    root.paint(context);

    int expectedRising = colors.directionalText(UiSemanticToneV1.POSITIVE, colors.surface());
    assertEquals(expectedRising, MetricStripViewV1.sparklineSeriesColor(rising, colors));
    assertTrue(
        context.lines().stream()
            .anyMatch(line -> line.contains(":" + Integer.toHexString(expectedRising) + ":")),
        "rising two-year trend must follow configured positive color");
    assertFalse(
        context.lines().stream().anyMatch(line -> line.contains(":5.2:") || line.contains(":3.2:")),
        "miniature trend must not stack wide translucent glow strokes");
    java.util.List<UiRenderContext.LineSegment> drawn = context.lineSegments();
    assertTrue(drawn.size() >= 3);
    UiRenderContext.LineSegment leftArrowWing = drawn.get(drawn.size() - 2);
    UiRenderContext.LineSegment rightArrowWing = drawn.get(drawn.size() - 1);
    assertEquals(leftArrowWing.x2(), rightArrowWing.x2(), 0.001f);
    assertEquals(leftArrowWing.y2(), rightArrowWing.y2(), 0.001f);
    assertTrue(
        Math.abs(leftArrowWing.x1() - rightArrowWing.x1()) > 0.5f
            || Math.abs(leftArrowWing.y1() - rightArrowWing.y1()) > 0.5f,
        "two distinct arrow wings must converge on the trend endpoint");

    // 最后两个控制桶完全横盘时，末端线段长度为零；箭头必须回溯最近的非零走势，
    // 仍以真实末点收尾，不能因为最后一天价格没变就整个消失。
    float[] flatTail = series(720, 0.20f);
    float settled = flatTail[659];
    for (int index = 660; index < flatTail.length; index++) {
      flatTail[index] = settled;
    }
    MetricStripViewV1 flatTailStrip =
        view(
            420,
            java.util.Collections.singletonList(
                new MetricStripViewV1.MetricV1(
                    "Last", "1,367.70", "Flat endpoint", colors.warning(), flatTail)));
    UiRoot flatTailRoot = new UiRoot(flatTailStrip);
    UiFrameworkTestSupport.RecordingRenderContext flatTailContext =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    flatTailRoot.layout(UiRect.viewport(420f, 90f), flatTailContext);
    flatTailRoot.paint(flatTailContext);
    java.util.List<UiRenderContext.LineSegment> flatTailLines = flatTailContext.lineSegments();
    assertTrue(flatTailLines.size() >= 3);
    UiRenderContext.LineSegment flatLeftWing = flatTailLines.get(flatTailLines.size() - 2);
    UiRenderContext.LineSegment flatRightWing = flatTailLines.get(flatTailLines.size() - 1);
    assertEquals(flatLeftWing.x2(), flatRightWing.x2(), 0.001f);
    assertEquals(flatLeftWing.y2(), flatRightWing.y2(), 0.001f);
    assertTrue(
        Math.abs(flatLeftWing.x1() - flatRightWing.x1()) > 0.5f
            || Math.abs(flatLeftWing.y1() - flatRightWing.y1()) > 0.5f,
        "flat tail must reuse the last nonzero tangent for both arrow wings");

    // 下跌序列必须切换到当前主题的 negative token；同时验证 721 点会被共享输入门禁拒绝，
    // 避免未来为追求更长历史而无上限复制数组。
    float[] falling = series(720, -0.20f);
    assertEquals(
        colors.directionalText(UiSemanticToneV1.NEGATIVE, colors.surface()),
        MetricStripViewV1.sparklineSeriesColor(falling, colors));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new MetricStripViewV1.MetricV1("Too long", "1", "", colors.focus(), series(721, 0.1f)));
  }

  private static float[] series(int count, float rise) {
    float[] values = new float[count];
    for (int index = 0; index < count; index++) {
      values[index] =
          (float) (100d + index * rise + Math.sin(index * 0.31d) * Math.min(1.2d, rise * 2.5d));
    }
    return values;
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
