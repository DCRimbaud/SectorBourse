/*
 * 职责：承载 Rust 已计算的基本面参考价、估值缺口和方向性单日收敛只读结果。
 * 边界：只保存并校验 Rust 输出，不在 Java 中推导估值、缺口或方向。
 * 失败语义：非正参考价或空对象拒绝构造；不可用结果由调用方以 Optional.empty 表达。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/** Rust 已计算公司估值缺口的不可变 Java 只读载体。 */
public final class CompanyValuationGapReadViewV1 {
  private final Price fundamentalReferencePrice;
  private final long valuationGapPpm;
  private final long oneDayConvergenceMovePpm;

  /**
   * 创建 Rust 已计算的可用估值结果。
   *
   * @param fundamentalReferencePrice 经 tick 量化的基本面参考价
   * @param valuationGapPpm （参考价 - 当前价）/ 当前价，单位为 ppm
   * @param oneDayConvergenceMovePpm 按方向性日收敛（高估 3.5%、低估 7.5%）得到的一日变化，单位为 ppm
   */
  public CompanyValuationGapReadViewV1(
      Price fundamentalReferencePrice, long valuationGapPpm, long oneDayConvergenceMovePpm) {
    this.fundamentalReferencePrice =
        Objects.requireNonNull(fundamentalReferencePrice, "fundamentalReferencePrice");
    this.valuationGapPpm = valuationGapPpm;
    this.oneDayConvergenceMovePpm = oneDayConvergenceMovePpm;
  }

  public Price fundamentalReferencePrice() {
    return fundamentalReferencePrice;
  }

  public long valuationGapPpm() {
    return valuationGapPpm;
  }

  public long oneDayConvergenceMovePpm() {
    return oneDayConvergenceMovePpm;
  }
}
