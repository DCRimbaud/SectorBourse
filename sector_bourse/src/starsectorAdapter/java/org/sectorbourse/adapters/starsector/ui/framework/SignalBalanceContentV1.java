/*
 * 职责：保存多空 PK 条的最小不可变内容：两侧非负权重。
 * 输入/输出：权重输出可供公司研究页、交易票据和预览共同消费的内容对象。
 * 不变量：权重非负；不保存颜色、百分比文案或布局坐标，颜色由主题约定在绘制时解析。
 * 边界：不读取市场、公司、配置或本地化资源；不执行命令或选择方向。
 * 失败语义：负权重立即拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 工作台内共享的多空 PK 条内容。 */
public final class SignalBalanceContentV1 {
  private final long bullishWeight;
  private final long bearishWeight;

  private SignalBalanceContentV1(long bullishWeight, long bearishWeight) {
    if (bullishWeight < 0L || bearishWeight < 0L) {
      throw new IllegalArgumentException("signal balance weights must be non-negative");
    }
    this.bullishWeight = bullishWeight;
    this.bearishWeight = bearishWeight;
  }

  /** 创建一段只保留真实权重比例的 PK 条。 */
  public static SignalBalanceContentV1 of(long bullishWeight, long bearishWeight) {
    return new SignalBalanceContentV1(bullishWeight, bearishWeight);
  }

  public long bullishWeight() {
    return bullishWeight;
  }

  public long bearishWeight() {
    return bearishWeight;
  }
}
