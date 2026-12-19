/*
 * 职责：从已提交价格序列计算固定窗口简单移动平均。
 * 边界：只处理整数价格 raw；窗口不足的位置使用空值，不插值或伪造历史。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/** 图表简单移动平均的纯整数计算。 */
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
    Objects.requireNonNull(values, "values");
    if (period < 1) {
      throw new IllegalArgumentException("period must be positive");
    }
    List<OptionalLong> result = new ArrayList<OptionalLong>(values.size());
    long sum = 0L;
    for (int index = 0; index < values.size(); index++) {
      long value = Objects.requireNonNull(values.get(index), "value");
      if (value < 0L) {
        throw new IllegalArgumentException("values must be non-negative");
      }
      sum = Math.addExact(sum, value);
      if (index >= period) {
        sum -= values.get(index - period);
      }
      result.add(index + 1 >= period ? OptionalLong.of(sum / period) : OptionalLong.empty());
    }
    return Collections.unmodifiableList(result);
  }
}
