// 单个多头或空头仓位的精确估值契约：名义价值必须等于可用标记的保守退出价乘以数量绝对值，方向仅由带符号数量表达。
// 五项货币值（名义价值、初始、维持、预警、强平保证金）恒为非负，由计算器预先舍入后提交，本类只做一致性校验。
// 标记状态必须为 AVAILABLE 且带退出价，否则拒绝构造；equals 与 hashCode 覆盖全部字段以支持账户级聚合比较。

package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

/**
 * 单个多头或空头仓位的精确绝对名义价值和保证金数字。
 *
 * <p>该类验证名义价值等于保守标记乘以绝对数量。 保证金数字由计算器提供，因为其舍入后的值是 账户级风险契约的一部分。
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
   * 创建一个已平仓的单仓位估值。
   *
   * @param instrumentId 稳定的合约标识
   * @param signedUnits 正数为多头或负数为空头的数量
   * @param mark 可用的风险标记
   * @param riskNotional 精确的绝对标记名义价值
   * @param initialMargin 精确的初始保证金
   * @param maintenanceMargin 精确的维持保证金
   * @param warningMargin 精确的预警保证金
   * @param liquidationMargin 精确的强平保证金
   * @throws IllegalArgumentException 如果货币值为负或名义价值不一致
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
    this.instrumentId = StockRiskContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (signedUnits == 0L) {
      throw new IllegalArgumentException("signedUnits must be non-zero");
    }
    this.signedUnits = signedUnits;
    this.mark = Objects.requireNonNull(mark, "mark");
    if (mark.status() != StockRiskMarkV1.Status.AVAILABLE) {
      throw new IllegalArgumentException("position valuation requires an available mark");
    }
    this.riskNotional = nonNegative(riskNotional, "riskNotional");
    this.initialMargin = nonNegative(initialMargin, "initialMargin");
    this.maintenanceMargin = nonNegative(maintenanceMargin, "maintenanceMargin");
    this.warningMargin = nonNegative(warningMargin, "warningMargin");
    this.liquidationMargin = nonNegative(liquidationMargin, "liquidationMargin");
    if (liquidationMargin.compareTo(maintenanceMargin) > 0
        || maintenanceMargin.compareTo(warningMargin) > 0
        || warningMargin.compareTo(initialMargin) > 0) {
      throw new IllegalArgumentException("position margin threshold ordering is invalid");
    }
    Price price =
        mark.riskExitPrice()
            .orElseThrow(() -> new IllegalArgumentException("available mark requires price"));
    // 带符号的方向单独保留；名义价值和保证金始终为非负。
    long magnitude = Math.abs(signedUnits);
    Money expected = CashMath.priceTimesQuantity(price, Quantity.ofUnits(magnitude));
    if (!expected.equals(this.riskNotional)) {
      throw new IllegalArgumentException("riskNotional does not match price times quantity");
    }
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

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
