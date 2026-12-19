/*
 * 职责：把一次图表可见窗口投影为可复用的渲染序列。
 * 输入/输出：不可变 OHLC 蜡烛和副图指标选择输出收盘价、MA5/10/20、可选 MACD/KDJ 与价格范围。
 * 不变量：输入非空；所有派生序列只读取输入；指标未选择时不计算对应序列。
 * 边界：纯计算对象，不读取运行时、不持有 GL 状态，也不缓存市场快照。
 * 最近修改：2026-12-06。
 */
package org.sectorbourse.ui;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.Price;

/** 单次图表可见窗口的可复用渲染投影。 */
public final class PriceChartRenderSeriesV1 {
  /** 收盘价 raw。 */
  private final List<Long> closes;

  /** MA5。 */
  private final List<OptionalLong> movingAverage5;

  /** MA10。 */
  private final List<OptionalLong> movingAverage10;

  /** MA20。 */
  private final List<OptionalLong> movingAverage20;

  /** 可选 MACD；未选择时为 {@code null}。 */
  private final PriceChartTechnicalIndicatorsV1.MacdSeries macd;

  /** 可选 KDJ；未选择时为 {@code null}。 */
  private final PriceChartTechnicalIndicatorsV1.KdjSeries kdj;

  /** 可见窗口最低价 raw。 */
  private final long minimumRaw;

  /** 可见窗口最高价 raw。 */
  private final long maximumRaw;

  /** 带上下留白的绘图最低价 raw。 */
  private final long renderMinimumRaw;

  /** 带上下留白的绘图最高价 raw。 */
  private final long renderMaximumRaw;

  /** 至少一个价格 tick 的绘图跨度。 */
  private final long priceSpanRaw;

  private PriceChartRenderSeriesV1(
      List<Long> closes,
      List<OptionalLong> movingAverage5,
      List<OptionalLong> movingAverage10,
      List<OptionalLong> movingAverage20,
      PriceChartTechnicalIndicatorsV1.MacdSeries macd,
      PriceChartTechnicalIndicatorsV1.KdjSeries kdj,
      long minimumRaw,
      long maximumRaw) {
    this.closes = closes;
    this.movingAverage5 = movingAverage5;
    this.movingAverage10 = movingAverage10;
    this.movingAverage20 = movingAverage20;
    this.macd = macd;
    this.kdj = kdj;
    this.minimumRaw = minimumRaw;
    this.maximumRaw = maximumRaw;
    long actualSpan = maximumRaw >= minimumRaw ? maximumRaw - minimumRaw : Price.SCALE / 100L;
    long minimumRenderSpan = Price.SCALE / 100L;
    long paddedSpan =
        actualSpan > Long.MAX_VALUE - actualSpan / 10L
            ? Long.MAX_VALUE
            : actualSpan + actualSpan / 10L;
    long renderSpan = Math.max(minimumRenderSpan, paddedSpan);
    long center = minimumRaw + actualSpan / 2L;
    long candidateMinimum = Math.max(1L, center - renderSpan / 2L);
    long candidateMaximum = Math.min(Price.MAX_RAW, candidateMinimum + renderSpan);
    if (candidateMaximum - candidateMinimum < renderSpan) {
      candidateMinimum = Math.max(1L, candidateMaximum - renderSpan);
    }
    this.renderMinimumRaw = candidateMinimum;
    this.renderMaximumRaw = candidateMaximum;
    this.priceSpanRaw = Math.max(1L, candidateMaximum - candidateMinimum);
  }

  /**
   * 构建一次可见窗口渲染投影。
   *
   * @param candles 非空可见蜡烛
   * @param indicator 需要计算的副图指标
   * @return 不可变缓存对象
   */
  public static PriceChartRenderSeriesV1 build(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, PriceChartIndicatorV1 indicator) {
    Objects.requireNonNull(candles, "candles");
    Objects.requireNonNull(indicator, "indicator");
    if (candles.isEmpty()) {
      throw new IllegalArgumentException("candles must not be empty");
    }
    List<Long> closes = new ArrayList<Long>(candles.size());
    long minimum = candles.get(0).low();
    long maximum = candles.get(0).high();
    for (PriceChartProjectedSeriesV1.CandleV1 candle : candles) {
      Objects.requireNonNull(candle, "candle");
      closes.add(candle.close());
      minimum = Math.min(minimum, candle.low());
      maximum = Math.max(maximum, candle.high());
    }
    List<Long> immutableCloses = Collections.unmodifiableList(closes);
    PriceChartTechnicalIndicatorsV1.MacdSeries macd = null;
    PriceChartTechnicalIndicatorsV1.KdjSeries kdj = null;
    if (indicator == PriceChartIndicatorV1.MACD) {
      macd = PriceChartTechnicalIndicatorsV1.macd(immutableCloses);
    } else if (indicator == PriceChartIndicatorV1.KDJ) {
      kdj = PriceChartTechnicalIndicatorsV1.kdj(immutableCloses);
    }
    List<OptionalLong> movingAverage5 = PriceChartMovingAverageV1.calculate(immutableCloses, 5);
    List<OptionalLong> movingAverage10 = PriceChartMovingAverageV1.calculate(immutableCloses, 10);
    List<OptionalLong> movingAverage20 = PriceChartMovingAverageV1.calculate(immutableCloses, 20);
    minimum = extendMinimumWithAverages(minimum, movingAverage5, movingAverage10, movingAverage20);
    maximum = extendMaximumWithAverages(maximum, movingAverage5, movingAverage10, movingAverage20);
    return new PriceChartRenderSeriesV1(
        immutableCloses,
        movingAverage5,
        movingAverage10,
        movingAverage20,
        macd,
        kdj,
        minimum,
        maximum);
  }

  /**
   * 用完整蜡烛历史计算指标，再裁出可见渲染窗口。
   *
   * <p>回看历史时，MA5/10/20、MACD 和 KDJ 不会在窗口左边缘重新预热；价格范围只取可见蜡烛和可见均线。
   */
  public static PriceChartRenderSeriesV1 buildVisible(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startInclusive,
      int endExclusive,
      PriceChartIndicatorV1 indicator) {
    Objects.requireNonNull(candles, "candles");
    if (candles.isEmpty()
        || startInclusive < 0
        || endExclusive > candles.size()
        || startInclusive >= endExclusive) {
      throw new IllegalArgumentException("visible range must be a non-empty candle window");
    }
    PriceChartRenderSeriesV1 full = build(candles, indicator);
    if (startInclusive == 0 && endExclusive == candles.size()) {
      return full;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> visible =
        candles.subList(startInclusive, endExclusive);
    List<Long> closes = new ArrayList<Long>(visible.size());
    long minimum = visible.get(0).low();
    long maximum = visible.get(0).high();
    for (PriceChartProjectedSeriesV1.CandleV1 candle : visible) {
      closes.add(candle.close());
      minimum = Math.min(minimum, candle.low());
      maximum = Math.max(maximum, candle.high());
    }
    List<OptionalLong> movingAverage5 = full.movingAverage5.subList(startInclusive, endExclusive);
    List<OptionalLong> movingAverage10 = full.movingAverage10.subList(startInclusive, endExclusive);
    List<OptionalLong> movingAverage20 = full.movingAverage20.subList(startInclusive, endExclusive);
    minimum = extendMinimumWithAverages(minimum, movingAverage5, movingAverage10, movingAverage20);
    maximum = extendMaximumWithAverages(maximum, movingAverage5, movingAverage10, movingAverage20);
    return new PriceChartRenderSeriesV1(
        Collections.unmodifiableList(closes),
        movingAverage5,
        movingAverage10,
        movingAverage20,
        full.macd == null ? null : full.macd.slice(startInclusive, endExclusive),
        full.kdj == null ? null : full.kdj.slice(startInclusive, endExclusive),
        minimum,
        maximum);
  }

  /** 可见 MA 也属于主图数值范围，避免均线在窗口内被裁成不可解释的陡斜线。 */
  private static long extendMinimumWithAverages(
      long minimum,
      List<OptionalLong> movingAverage5,
      List<OptionalLong> movingAverage10,
      List<OptionalLong> movingAverage20) {
    long result = minimum;
    result = extendMinimum(result, movingAverage5);
    result = extendMinimum(result, movingAverage10);
    return extendMinimum(result, movingAverage20);
  }

  private static long extendMaximumWithAverages(
      long maximum,
      List<OptionalLong> movingAverage5,
      List<OptionalLong> movingAverage10,
      List<OptionalLong> movingAverage20) {
    long result = maximum;
    result = extendMaximum(result, movingAverage5);
    result = extendMaximum(result, movingAverage10);
    return extendMaximum(result, movingAverage20);
  }

  private static long extendMinimum(long minimum, List<OptionalLong> values) {
    long result = minimum;
    for (OptionalLong value : values) {
      if (value.isPresent()) {
        result = Math.min(result, value.getAsLong());
      }
    }
    return result;
  }

  private static long extendMaximum(long maximum, List<OptionalLong> values) {
    long result = maximum;
    for (OptionalLong value : values) {
      if (value.isPresent()) {
        result = Math.max(result, value.getAsLong());
      }
    }
    return result;
  }

  /** 返回不可变收盘价序列。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The list is wrapped with Collections.unmodifiableList and its elements are immutable.")
  public List<Long> closes() {
    return closes;
  }

  /** 返回不可变 MA5。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The list is wrapped with Collections.unmodifiableList and its elements are immutable.")
  public List<OptionalLong> movingAverage5() {
    return movingAverage5;
  }

  /** 返回不可变 MA10。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The list is wrapped with Collections.unmodifiableList and its elements are immutable.")
  public List<OptionalLong> movingAverage10() {
    return movingAverage10;
  }

  /** 返回不可变 MA20。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The list is wrapped with Collections.unmodifiableList and its elements are immutable.")
  public List<OptionalLong> movingAverage20() {
    return movingAverage20;
  }

  /** 返回可选 MACD；未选择时为 {@code null}。 */
  public PriceChartTechnicalIndicatorsV1.MacdSeries macd() {
    return macd;
  }

  /** 返回可选 KDJ；未选择时为 {@code null}。 */
  public PriceChartTechnicalIndicatorsV1.KdjSeries kdj() {
    return kdj;
  }

  /** 返回最低价 raw。 */
  public long minimumRaw() {
    return minimumRaw;
  }

  /** 返回最高价 raw。 */
  public long maximumRaw() {
    return maximumRaw;
  }

  /** 返回至少覆盖一个价格 tick 且带上下留白的绘图最低价 raw。 */
  public long renderMinimumRaw() {
    return renderMinimumRaw;
  }

  /** 返回至少覆盖一个价格 tick 且带上下留白的绘图最高价 raw。 */
  public long renderMaximumRaw() {
    return renderMaximumRaw;
  }

  /** 返回首尾方向无关的绘图跨度。 */
  public long priceSpanRaw() {
    return priceSpanRaw;
  }
}
