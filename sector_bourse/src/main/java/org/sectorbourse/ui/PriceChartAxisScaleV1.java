/*
 * 文件职责：承载价格右轴 1/2/5 整档步长与刻度的 ABI135 协议入口及不可变刻度 DTO。
 * 边界与不变量：步长枚举、刻度范围、32 条保护、f32 比例和 64 位算术全部由 Rust 计算；
 * Java 只把 ratioBits 解释为与 Rust 位模式完全一致的 float。
 * 失败语义：范围非正/倒置或刻度预算非正时映射为 IllegalArgumentException，畸形响应立即失败。
 * 线程与生命周期：无状态静态入口；TickV1 构造后不可变。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.ui;

import java.util.List;

/** 固定点价格轴的整档刻度协议入口与值对象。 */
public final class PriceChartAxisScaleV1 {
  public static final int DEFAULT_MAX_TICKS = 7;

  private PriceChartAxisScaleV1() {}

  /** 返回不小于跨度的最小整档步长。 */
  public static long niceStep(long minimumRaw, long maximumRaw, int maximumTicks) {
    return PriceChartCalculationNativeAdapterV1.niceStep(minimumRaw, maximumRaw, maximumTicks);
  }

  /** 生成落在 [minimumRaw, maximumRaw] 内的整档价格刻度。 */
  public static List<TickV1> ticks(long minimumRaw, long maximumRaw, int maximumTicks) {
    return PriceChartCalculationNativeAdapterV1.ticks(minimumRaw, maximumRaw, maximumTicks);
  }

  /** 一条整档价格刻度。 */
  public static final class TickV1 {
    private final long priceRaw;
    private final float ratio;

    TickV1(long priceRaw, float ratio) {
      this.priceRaw = priceRaw;
      this.ratio = ratio;
    }

    public long priceRaw() {
      return priceRaw;
    }

    public float ratio() {
      return ratio;
    }
  }
}
