// 不可变公允价值区间值对象，承载有序的正数低点、基准与高点。
// 不变量：low <= base <= high 且三者均为正；构造时违反即抛出 IllegalArgumentException。
// contains 采用闭区间语义，空值入参一律拒绝；equals 与 hashCode 基于三个定点价格字段。

package org.sectorbourse.contracts.valuation;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/** 不可变的正数低点、基准和高点定点公允价值区间。 */
public final class FairValueRangeV1 {
  private final Price low;
  private final Price base;
  private final Price high;

  /**
   * 创建一个有序的公允价值区间。
   *
   * @param low 正的下界
   * @param base 正的中心估值
   * @param high 正的上界
   * @throws IllegalArgumentException 如果各值不是有序的
   */
  public FairValueRangeV1(Price low, Price base, Price high) {
    this.low = Objects.requireNonNull(low, "low");
    this.base = Objects.requireNonNull(base, "base");
    this.high = Objects.requireNonNull(high, "high");
    if (low.compareTo(base) > 0 || base.compareTo(high) > 0) {
      throw new IllegalArgumentException("fair-value range must be ordered low <= base <= high");
    }
  }

  /**
   * 返回公允价值下界。
   *
   * @return 正的下界
   */
  public Price low() {
    return low;
  }

  /**
   * 返回中心公允价值。
   *
   * @return 正的中心值
   */
  public Price base() {
    return base;
  }

  /**
   * 返回公允价值上界。
   *
   * @return 正的上界
   */
  public Price high() {
    return high;
  }

  /**
   * 测试某个价格是否位于闭区间范围内。
   *
   * @param value 要检查的价格
   * @return 当 low 不大于 value 且 high 不小于 value 时为 {@code true}
   */
  public boolean contains(Price value) {
    Objects.requireNonNull(value, "value");
    return low.compareTo(value) <= 0 && high.compareTo(value) >= 0;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FairValueRangeV1)) {
      return false;
    }
    FairValueRangeV1 that = (FairValueRangeV1) other;
    return low.equals(that.low) && base.equals(that.base) && high.equals(that.high);
  }

  @Override
  public int hashCode() {
    return Objects.hash(low, base, high);
  }
}
