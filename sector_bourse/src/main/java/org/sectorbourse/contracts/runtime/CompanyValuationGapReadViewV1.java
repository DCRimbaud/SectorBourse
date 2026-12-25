/*
 * 职责：承载 Rust 与 ABI156 投影的基本面参考价、估值缺口和方向性单日收敛只读结果。
 * 边界：Java 仅映射不可变输出字段，不推导估值、缺口、方向或收敛。
 * 失败语义：参考价与派生范围由 Rust 投影校验；不可用结果由调用方以 Optional.empty 表达。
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
   * 保存 Rust 已计算的可用估值字段。
   *
   * @param fundamentalReferencePrice 经 tick 量化的基本面参考价
   * @param valuationGapPpm （参考价 - 当前价）/ 当前价，单位为 ppm
   * @param oneDayConvergenceMovePpm Rust 按方向性日收敛规则计算的一日变化，单位为 ppm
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
