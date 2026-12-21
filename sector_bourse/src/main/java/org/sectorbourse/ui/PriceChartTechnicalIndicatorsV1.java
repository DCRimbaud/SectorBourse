/*
 * 文件职责：承载 Rust ABI135 计算的 MACD/KDJ 不可变序列 DTO 与严格的协议入口。
 * 边界与不变量：EMA 整数除法、二倍柱、KDJ 窗口与 5000 基准全部由 Rust 计算；Java 只重建不可变集合，
 * 保留窗口不足位置的空值以及 slice 的边界异常和独立副本语义。
 * 失败语义：原生拒绝、畸形响应或非正/空收盘价立即失败，不返回部分序列。
 * 线程与生命周期：静态入口无状态；DTO 构造后不可变，可跨线程安全读取。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;

/** 图表 MACD/KDJ 的确定性协议入口与不可变结果 DTO。 */
public final class PriceChartTechnicalIndicatorsV1 {
  private PriceChartTechnicalIndicatorsV1() {}

  /**
   * 计算标准 12/26/9 MACD。
   *
   * @param closes 从旧到新的正收盘价 raw
   * @return 与输入等长的 DIF/DEA/HIST 不可变序列
   */
  public static MacdSeries macd(List<Long> closes) {
    return PriceChartCalculationNativeAdapterV1.macd(closes);
  }

  /**
   * 计算标准 9/3/3 KDJ，K/D 使用 10000 表示 100。
   *
   * @param closes 从旧到新的正收盘价 raw
   * @return 与输入等长的 K/D/J 不可变序列
   */
  public static KdjSeries kdj(List<Long> closes) {
    return PriceChartCalculationNativeAdapterV1.kdj(closes);
  }

  /** MACD 三线序列。 */
  public static final class MacdSeries {
    private final List<OptionalLong> dif;
    private final List<OptionalLong> dea;
    private final List<OptionalLong> histogram;

    MacdSeries(List<OptionalLong> dif, List<OptionalLong> dea, List<OptionalLong> histogram) {
      this.dif = Collections.unmodifiableList(new ArrayList<OptionalLong>(dif));
      this.dea = Collections.unmodifiableList(new ArrayList<OptionalLong>(dea));
      this.histogram = Collections.unmodifiableList(new ArrayList<OptionalLong>(histogram));
    }

    /** 返回 DIF。 */
    public List<OptionalLong> dif() {
      return dif;
    }

    /** 返回 DEA。 */
    public List<OptionalLong> dea() {
      return dea;
    }

    /** 返回双倍柱值。 */
    public List<OptionalLong> histogram() {
      return histogram;
    }

    /** 裁出渲染窗口；指标数值仍保留完整历史计算上下文。 */
    MacdSeries slice(int fromInclusive, int toExclusive) {
      return new MacdSeries(
          dif.subList(fromInclusive, toExclusive),
          dea.subList(fromInclusive, toExclusive),
          histogram.subList(fromInclusive, toExclusive));
    }
  }

  /** KDJ 三线序列。 */
  public static final class KdjSeries {
    private final List<OptionalLong> k;
    private final List<OptionalLong> d;
    private final List<OptionalLong> j;

    KdjSeries(List<OptionalLong> k, List<OptionalLong> d, List<OptionalLong> j) {
      this.k = Collections.unmodifiableList(new ArrayList<OptionalLong>(k));
      this.d = Collections.unmodifiableList(new ArrayList<OptionalLong>(d));
      this.j = Collections.unmodifiableList(new ArrayList<OptionalLong>(j));
    }

    /** 返回 K。 */
    public List<OptionalLong> k() {
      return k;
    }

    /** 返回 D。 */
    public List<OptionalLong> d() {
      return d;
    }

    /** 返回 J。 */
    public List<OptionalLong> j() {
      return j;
    }

    /** 裁出渲染窗口；指标数值仍保留完整历史计算上下文。 */
    KdjSeries slice(int fromInclusive, int toExclusive) {
      return new KdjSeries(
          k.subList(fromInclusive, toExclusive),
          d.subList(fromInclusive, toExclusive),
          j.subList(fromInclusive, toExclusive));
    }
  }
}
