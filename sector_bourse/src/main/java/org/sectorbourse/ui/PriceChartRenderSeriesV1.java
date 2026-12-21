/*
 * 文件职责：承载 Rust ABI136 计算的不可变图表渲染序列 DTO 及其协议入口。
 * 边界与不变量：收盘价提取、MA/MACD/KDJ、可见窗口预热、均线范围扩展与绘图留白全部由 Rust 计算；
 * 本类只保存闭合结果并返回不可变集合。
 * 失败语义：空输入、非法可见窗口、空蜡烛或原生/协议失败立即抛出异常，不返回部分序列。
 * 线程与生命周期：静态入口无状态；实例构造后不可变，可跨线程安全读取。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.OptionalLong;

/** 单次图表可见窗口的可复用渲染投影。 */
public final class PriceChartRenderSeriesV1 {
  private final List<Long> closes;
  private final List<OptionalLong> movingAverage5;
  private final List<OptionalLong> movingAverage10;
  private final List<OptionalLong> movingAverage20;
  private final PriceChartTechnicalIndicatorsV1.MacdSeries macd;
  private final PriceChartTechnicalIndicatorsV1.KdjSeries kdj;
  private final long minimumRaw;
  private final long maximumRaw;
  private final long renderMinimumRaw;
  private final long renderMaximumRaw;
  private final long priceSpanRaw;

  PriceChartRenderSeriesV1(
      List<Long> closes,
      List<OptionalLong> movingAverage5,
      List<OptionalLong> movingAverage10,
      List<OptionalLong> movingAverage20,
      PriceChartTechnicalIndicatorsV1.MacdSeries macd,
      PriceChartTechnicalIndicatorsV1.KdjSeries kdj,
      long minimumRaw,
      long maximumRaw,
      long renderMinimumRaw,
      long renderMaximumRaw,
      long priceSpanRaw) {
    this.closes = closes;
    this.movingAverage5 = movingAverage5;
    this.movingAverage10 = movingAverage10;
    this.movingAverage20 = movingAverage20;
    this.macd = macd;
    this.kdj = kdj;
    this.minimumRaw = minimumRaw;
    this.maximumRaw = maximumRaw;
    this.renderMinimumRaw = renderMinimumRaw;
    this.renderMaximumRaw = renderMaximumRaw;
    this.priceSpanRaw = priceSpanRaw;
  }

  /** 构建一次可见窗口渲染投影。 */
  public static PriceChartRenderSeriesV1 build(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, PriceChartIndicatorV1 indicator) {
    return PriceChartProjectionNativeAdapterV1.renderSeriesBuild(candles, indicator);
  }

  /** 用完整蜡烛历史计算指标，再裁出可见渲染窗口。 */
  public static PriceChartRenderSeriesV1 buildVisible(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startInclusive,
      int endExclusive,
      PriceChartIndicatorV1 indicator) {
    return PriceChartProjectionNativeAdapterV1.renderSeriesBuildVisible(
        candles, startInclusive, endExclusive, indicator);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and its elements are immutable value objects.")
  public List<Long> closes() {
    return closes;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and its elements are immutable value objects.")
  public List<OptionalLong> movingAverage5() {
    return movingAverage5;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and its elements are immutable value objects.")
  public List<OptionalLong> movingAverage10() {
    return movingAverage10;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and its elements are immutable value objects.")
  public List<OptionalLong> movingAverage20() {
    return movingAverage20;
  }

  public PriceChartTechnicalIndicatorsV1.MacdSeries macd() {
    return macd;
  }

  public PriceChartTechnicalIndicatorsV1.KdjSeries kdj() {
    return kdj;
  }

  public long minimumRaw() {
    return minimumRaw;
  }

  public long maximumRaw() {
    return maximumRaw;
  }

  public long renderMinimumRaw() {
    return renderMinimumRaw;
  }

  public long renderMaximumRaw() {
    return renderMaximumRaw;
  }

  public long priceSpanRaw() {
    return priceSpanRaw;
  }
}
