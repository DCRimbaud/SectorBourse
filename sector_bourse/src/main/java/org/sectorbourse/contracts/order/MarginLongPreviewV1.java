/*
 * 职责：承载 Rust 已提交保证金多头订单的只读经济预览 DTO。
 * 边界：Java 只保存 Rust 返回的杠杆、保证金、最大可买与强平价，不重复校验。
 */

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
   * 承载 Rust 已投影的保证金多头预览字段。
   *
   * @param leverage 逐单杠杆
   * @param estimatedInitialMargin 非负初始保证金
   * @param estimatedMaintenanceMargin 非负且不超过初始保证金的维持保证金
   * @param maxBuyQuantity 非负最大可买数量
   * @param estimatedLiquidationPrice 可选的正强平价格
   */
  public MarginLongPreviewV1(
      MarginLeverageV1 leverage,
      Money estimatedInitialMargin,
      Money estimatedMaintenanceMargin,
      Quantity maxBuyQuantity,
      Price estimatedLiquidationPrice) {
    this.leverage = Objects.requireNonNull(leverage, "leverage");
    this.estimatedInitialMargin =
        Objects.requireNonNull(estimatedInitialMargin, "estimatedInitialMargin");
    this.estimatedMaintenanceMargin =
        Objects.requireNonNull(estimatedMaintenanceMargin, "estimatedMaintenanceMargin");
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
}
