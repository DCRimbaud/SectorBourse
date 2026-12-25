/*
 * 职责：承载 Rust 风险评估输出的单个多头或空头仓位估值 DTO。
 * 边界：Java 只保存 P&L 与保证金字段，不重新计算名义价值、阈值顺序或方向。
 */

package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 单个多头或空头仓位的精确绝对名义价值和保证金数字。
 *
 * <p>名义价值、保证金数字与方向均由 Rust 风险计算提供；Java 只保存字段，不重新验证或推导。
 */
public final class StockRiskPositionValuationV1 {
  private final String instrumentId;
  private final long signedUnits;
  private final StockRiskMarkV1 mark;
  private final Money riskNotional;
  private final Money initialMargin;
  private final Money maintenanceMargin;
  private final Money warningMargin;
  private final Money liquidationMargin;

  /**
   * 承载 Rust 已投影的单仓位估值字段。
   *
   * @param instrumentId 稳定的合约标识
   * @param signedUnits 正数为多头或负数为空头的数量
   * @param mark 可用的风险标记
   * @param riskNotional 精确的绝对标记名义价值
   * @param initialMargin 精确的初始保证金
   * @param maintenanceMargin 精确的维持保证金
   * @param warningMargin 精确的预警保证金
   * @param liquidationMargin 精确的强平保证金
   */
  public StockRiskPositionValuationV1(
      String instrumentId,
      long signedUnits,
      StockRiskMarkV1 mark,
      Money riskNotional,
      Money initialMargin,
      Money maintenanceMargin,
      Money warningMargin,
      Money liquidationMargin) {
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.signedUnits = signedUnits;
    this.mark = Objects.requireNonNull(mark, "mark");
    this.riskNotional = Objects.requireNonNull(riskNotional, "riskNotional");
    this.initialMargin = Objects.requireNonNull(initialMargin, "initialMargin");
    this.maintenanceMargin = Objects.requireNonNull(maintenanceMargin, "maintenanceMargin");
    this.warningMargin = Objects.requireNonNull(warningMargin, "warningMargin");
    this.liquidationMargin = Objects.requireNonNull(liquidationMargin, "liquidationMargin");
  }

  /**
   * 返回合约标识。
   *
   * @return 稳定的合约 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回带符号的数量。
   *
   * @return 正数为多头或负数为空头的数量
   */
  public long signedUnits() {
    return signedUnits;
  }

  /**
   * 返回已提交的标记。
   *
   * @return 可用的标记
   */
  public StockRiskMarkV1 mark() {
    return mark;
  }

  /**
   * 返回绝对标记名义价值。
   *
   * @return 非负的风险名义价值
   */
  public Money riskNotional() {
    return riskNotional;
  }

  /**
   * 返回初始保证金。
   *
   * @return 非负的初始保证金
   */
  public Money initialMargin() {
    return initialMargin;
  }

  /**
   * 返回维持保证金。
   *
   * @return 非负的维持保证金
   */
  public Money maintenanceMargin() {
    return maintenanceMargin;
  }

  /**
   * 返回预警保证金。
   *
   * @return 非负的预警保证金
   */
  public Money warningMargin() {
    return warningMargin;
  }

  /**
   * 返回强平保证金。
   *
   * @return 非负的强平保证金
   */
  public Money liquidationMargin() {
    return liquidationMargin;
  }

  /**
   * 返回这是否为多头仓位。
   *
   * @return 带符号数量为正时返回 {@code true}
   */
  public boolean isLong() {
    return signedUnits > 0L;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockRiskPositionValuationV1)) {
      return false;
    }
    StockRiskPositionValuationV1 that = (StockRiskPositionValuationV1) other;
    return signedUnits == that.signedUnits
        && instrumentId.equals(that.instrumentId)
        && mark.equals(that.mark)
        && riskNotional.equals(that.riskNotional)
        && initialMargin.equals(that.initialMargin)
        && maintenanceMargin.equals(that.maintenanceMargin)
        && warningMargin.equals(that.warningMargin)
        && liquidationMargin.equals(that.liquidationMargin);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        instrumentId,
        Long.valueOf(signedUnits),
        mark,
        riskNotional,
        initialMargin,
        maintenanceMargin,
        warningMargin,
        liquidationMargin);
  }
}
