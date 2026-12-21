/*
 * 文件职责：把移动平均输入序列化为无状态 ABI135 请求并返回 Rust 计算的不可变等长序列。
 * 边界与不变量：窗口校验、整数舍入、滚动和溢出语义全部由 Rust 持有；本类不保留回退公式。
 * 失败语义：空列表、非法窗口、空元素、负值或滚动和溢出由原生结果显式映射为对应运行时异常。
 * 线程与生命周期：无状态静态入口，不缓存任何输入或结果。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.ui;

import java.util.List;
import java.util.OptionalLong;

/** 图表简单移动平均的 Rust ABI135 协议入口。 */
public final class PriceChartMovingAverageV1 {
  private PriceChartMovingAverageV1() {}

  /**
   * 计算完整窗口移动平均。
   *
   * @param values 从旧到新的非负价格 raw
   * @param period 正窗口长度
   * @return 与输入等长的不可变序列；窗口不足时为空
   */
  public static List<OptionalLong> calculate(List<Long> values, int period) {
    return PriceChartCalculationNativeAdapterV1.movingAverage(values, period);
  }
}
