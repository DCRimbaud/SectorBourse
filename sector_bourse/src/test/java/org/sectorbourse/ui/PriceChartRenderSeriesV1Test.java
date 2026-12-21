/*
 * 测试职责：验证图表渲染缓存的范围、均线和按需指标投影。
 * 失败不变量：空输入拒绝，价格范围覆盖全部可见蜡烛，未选择的副图不得被计算成可用序列。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;

class PriceChartRenderSeriesV1Test {
  @BeforeAll
  static void installDeterministicChartTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void buildsMovingAveragesAndPriceRangeWithoutMutatingSource() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(25);

    PriceChartRenderSeriesV1 series =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.NONE);

    assertEquals(25, series.closes().size());
    assertEquals(25, series.movingAverage5().size());
    assertEquals(25, series.movingAverage10().size());
    assertEquals(25, series.movingAverage20().size());
    assertEquals(100L, series.minimumRaw());
    assertEquals(124L, series.maximumRaw());
    assertEquals(Price.SCALE / 100L, series.priceSpanRaw());
    assertEquals(62L, series.renderMinimumRaw());
    assertEquals(162L, series.renderMaximumRaw());
    assertNull(series.macd());
    assertNull(series.kdj());
    assertThrows(UnsupportedOperationException.class, () -> series.closes().add(1L));
  }

  @Test
  void calculatesOnlyTheRequestedIndicator() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(30);

    PriceChartRenderSeriesV1 macd =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.MACD);
    PriceChartRenderSeriesV1 kdj =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.KDJ);

    assertNotNull(macd.macd());
    assertNull(macd.kdj());
    assertNull(kdj.macd());
    assertNotNull(kdj.kdj());
  }

  @Test
  void flatSeriesStillHasPositiveRenderSpan() {
    PriceChartProjectedSeriesV1.CandleV1 candle = candle(100L);

    PriceChartRenderSeriesV1 series =
        PriceChartRenderSeriesV1.build(
            Collections.singletonList(candle), PriceChartIndicatorV1.NONE);

    assertEquals(100L, series.minimumRaw());
    assertEquals(100L, series.maximumRaw());
    assertEquals(Price.SCALE / 100L, series.priceSpanRaw());
    assertEquals(50L, series.renderMinimumRaw());
    assertEquals(150L, series.renderMaximumRaw());
  }

  @Test
  void flatRealPriceIsCenteredInsteadOfPinnedToChartBottom() {
    PriceChartRenderSeriesV1 series =
        PriceChartRenderSeriesV1.build(
            Collections.singletonList(candle(31_597L)), PriceChartIndicatorV1.NONE);

    assertTrue(series.renderMinimumRaw() < 31_597L);
    assertTrue(series.renderMaximumRaw() > 31_597L);
    assertEquals(Price.SCALE / 100L, series.renderMaximumRaw() - series.renderMinimumRaw());
    assertEquals(31_597L, series.minimumRaw());
    assertEquals(31_597L, series.maximumRaw());
  }

  @Test
  void visibleWindowKeepsIndicatorHistoryFromBeforeTheViewport() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(40);
    PriceChartRenderSeriesV1 visible =
        PriceChartRenderSeriesV1.buildVisible(candles, 20, 30, PriceChartIndicatorV1.NONE);

    assertEquals(10, visible.closes().size());
    assertTrue(visible.movingAverage5().get(0).isPresent());
    assertTrue(visible.movingAverage10().get(0).isPresent());
    assertTrue(visible.movingAverage20().get(0).isPresent());
  }

  @Test
  void emptyInputFailsClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartRenderSeriesV1.build(
                Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList(),
                PriceChartIndicatorV1.NONE));
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> candles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    for (int index = 0; index < count; index++) {
      samples.add(new PriceChartProjectedSeriesV1.SampleV1(index, 0L, 100L + index));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
  }

  private static PriceChartProjectedSeriesV1.CandleV1 candle(long raw) {
    return PriceChartProjectedSeriesV1.project(
            Collections.singletonList(new PriceChartProjectedSeriesV1.SampleV1(0L, 0L, raw)),
            PriceChartPeriodV1.DAY,
            1)
        .get(0);
  }
}
