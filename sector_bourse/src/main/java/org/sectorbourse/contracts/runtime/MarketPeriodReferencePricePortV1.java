/*
 * 职责：声明由 committed 价格样本选择市场周期参考价的 Rust 端口。
 * 边界：只接收样本和回看参数；实现不得在端口内计算目标窗口或历史回退。
 */
package org.sectorbourse.contracts.runtime;

import java.util.List;
import java.util.OptionalLong;

/** 市场周期收益参考价的只读端口。 */
public interface MarketPeriodReferencePricePortV1 {
  /**
   * 选择指定回看周期的参考价。
   *
   * @param samples 已提交价格样本
   * @param currentDayId 非负当前市场日
   * @param lookbackDays 正回看天数
   * @return 可用的参考价原始值；无可用样本时为空
   */
  OptionalLong referencePriceRaw(
      List<CommittedPriceSampleV1> samples, long currentDayId, int lookbackDays);
}
