// 股票风险持仓：以带符号数量、成本和相关现金义务描述单一标的敞口。
// 多空数量与金额范围在构造时校验；风险聚合不得重复计算同一标的。
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;

/**
 * 一个带符号的股票持仓，与用于潜在强制退出的标记配对。
 *
 * <p>正数单位表示多头，负数单位表示空头。零会被拒绝，因为没有敞口的持仓行 会占用一个唯一的标的槽位，并使风险总额更难审计。
 */
public final class StockRiskPositionV1 {
  private final String instrumentId;
  private final long signedUnits;
  private final StockRiskMarkV1 mark;

  /**
   * 创建一个带符号的风险持仓。
   *
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param signedUnits 正数多头或负数空头数量
   * @param mark 已提交的风险退出标记证据
   * @throws IllegalArgumentException 如果数量为零或超出 Quantity.MAX_UNITS
   */
  public StockRiskPositionV1(String instrumentId, long signedUnits, StockRiskMarkV1 mark) {
    this.instrumentId = StockRiskContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (signedUnits == 0L
        || signedUnits < -Quantity.MAX_UNITS
        || signedUnits > Quantity.MAX_UNITS) {
      throw new IllegalArgumentException("signedUnits must be non-zero and within quantity range");
    }
    this.signedUnits = signedUnits;
    this.mark = Objects.requireNonNull(mark, "mark");
  }

  /**
   * 返回标的标识。
   *
   * @return 稳定的标的 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回带符号的单位。
   *
   * @return 正数多头或负数空头数量
   */
  public long signedUnits() {
    return signedUnits;
  }

  /**
   * 返回风险标记证据。
   *
   * @return 已提交的标记
   */
  public StockRiskMarkV1 mark() {
    return mark;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockRiskPositionV1)) {
      return false;
    }
    StockRiskPositionV1 that = (StockRiskPositionV1) other;
    return signedUnits == that.signedUnits
        && instrumentId.equals(that.instrumentId)
        && mark.equals(that.mark);
  }

  @Override
  public int hashCode() {
    return Objects.hash(instrumentId, Long.valueOf(signedUnits), mark);
  }
}
