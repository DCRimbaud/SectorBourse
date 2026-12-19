// 保证金多头订单的只读经济预览，绑定逐单杠杆、保证金要求、最大可买和隔离估算强平价。
// 所有金额来自已提交运行时预览，UI 不得自行推算杠杆率或风险价格。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

/** 不可变的保证金多头经济预览。 */
public final class MarginLongPreviewV1 {
  private final MarginLeverageV1 leverage;
  private final Money estimatedInitialMargin;
  private final Money estimatedMaintenanceMargin;
  private final Quantity maxBuyQuantity;
  private final Price estimatedLiquidationPrice;

  /**
   * 创建一个已校验的保证金多头预览。
   *
   * @param leverage 逐单杠杆
   * @param estimatedInitialMargin 非负初始保证金
   * @param estimatedMaintenanceMargin 非负且不超过初始保证金的维持保证金
   * @param maxBuyQuantity 非负最大可买数量
   * @param estimatedLiquidationPrice 可选的正强平价格
   * @throws IllegalArgumentException 如果金额或数量无效
   */
  public MarginLongPreviewV1(
      MarginLeverageV1 leverage,
      Money estimatedInitialMargin,
      Money estimatedMaintenanceMargin,
      Quantity maxBuyQuantity,
      Price estimatedLiquidationPrice) {
    this.leverage = Objects.requireNonNull(leverage, "leverage");
    this.estimatedInitialMargin = nonNegative(estimatedInitialMargin, "estimatedInitialMargin");
    this.estimatedMaintenanceMargin =
        nonNegative(estimatedMaintenanceMargin, "estimatedMaintenanceMargin");
    if (estimatedMaintenanceMargin.compareTo(estimatedInitialMargin) > 0) {
      throw new IllegalArgumentException("maintenance margin exceeds initial margin");
    }
    this.maxBuyQuantity = Objects.requireNonNull(maxBuyQuantity, "maxBuyQuantity");
    this.estimatedLiquidationPrice = estimatedLiquidationPrice;
  }

  /** 返回逐单杠杆。 */
  public MarginLeverageV1 leverage() {
    return leverage;
  }

  /** 返回估算初始保证金。 */
  public Money estimatedInitialMargin() {
    return estimatedInitialMargin;
  }

  /** 返回估算维持保证金。 */
  public Money estimatedMaintenanceMargin() {
    return estimatedMaintenanceMargin;
  }

  /** 返回最大可买数量。 */
  public Quantity maxBuyQuantity() {
    return maxBuyQuantity;
  }

  /** 返回隔离估算强平价格。 */
  public Optional<Price> estimatedLiquidationPrice() {
    return Optional.ofNullable(estimatedLiquidationPrice);
  }

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
