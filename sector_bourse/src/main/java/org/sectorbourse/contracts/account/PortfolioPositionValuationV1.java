// 单标的持仓的不可变已提交估值，构造时强制数学闭合。
// 不变量：数量为正、成本基础与市值非负、市值精确等于标记价乘数量、未实现盈亏精确等于市值减成本基础，任一不满足即拒绝构造。
// markQuoteHash 必须为小写 SHA-256，将估值绑定到其来源的已提交标记报价证据。

package org.sectorbourse.contracts.account;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

/** 单个标的持仓的不可变已提交估值。 */
public final class PortfolioPositionValuationV1 {
  private final String instrumentId;
  private final Quantity quantity;
  private final Money costBasis;
  private final Price markPrice;
  private final Money marketValue;
  private final Money unrealizedPnl;
  private final String markQuoteHash;

  /**
   * 创建一个精确的持仓估值。
   *
   * @param instrumentId 稳定的可见 ASCII 工具标识
   * @param quantity 正的整单位数量
   * @param costBasis 非负的已提交批次成本
   * @param markPrice 用于估值的已提交干净标记价
   * @param marketValue 精确数量乘以标记价
   * @param unrealizedPnl 精确市值减去成本基础
   * @param markQuoteHash 已提交的标记价-报价证据哈希
   * @throws IllegalArgumentException 如果各字段在数学上不闭合
   */
  public PortfolioPositionValuationV1(
      String instrumentId,
      Quantity quantity,
      Money costBasis,
      Price markPrice,
      Money marketValue,
      Money unrealizedPnl,
      String markQuoteHash) {
    this.instrumentId = AccountContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.quantity = Objects.requireNonNull(quantity, "quantity");
    this.costBasis = Objects.requireNonNull(costBasis, "costBasis");
    this.markPrice = Objects.requireNonNull(markPrice, "markPrice");
    this.marketValue = Objects.requireNonNull(marketValue, "marketValue");
    this.unrealizedPnl = Objects.requireNonNull(unrealizedPnl, "unrealizedPnl");
    this.markQuoteHash = AccountContractText.requireSha256(markQuoteHash, "markQuoteHash");
    if (quantity.units() <= 0L
        || costBasis.isNegative()
        || marketValue.isNegative()
        || !marketValue.equals(CashMath.priceTimesQuantity(markPrice, quantity))
        || !unrealizedPnl.equals(marketValue.minus(costBasis))) {
      throw new IllegalArgumentException("portfolio position valuation is not closed");
    }
  }

  /**
   * 返回工具标识。
   *
   * @return 可见 ASCII 工具 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回已提交的持仓数量。
   *
   * @return 正的数量
   */
  public Quantity quantity() {
    return quantity;
  }

  /**
   * 返回已提交的批次成本基础。
   *
   * @return 非负的成本基础
   */
  public Money costBasis() {
    return costBasis;
  }

  /**
   * 返回用于估值的干净标记价。
   *
   * @return 已提交的干净标记价
   */
  public Price markPrice() {
    return markPrice;
  }

  /**
   * 返回精确的按标记价计算的市值。
   *
   * @return 非负的市值
   */
  public Money marketValue() {
    return marketValue;
  }

  /**
   * 返回精确市值减去成本基础。
   *
   * @return 带符号的未实现盈亏
   */
  public Money unrealizedPnl() {
    return unrealizedPnl;
  }

  /**
   * 返回已提交的标记价-报价证据哈希。
   *
   * @return 小写 SHA-256 报价哈希
   */
  public String markQuoteHash() {
    return markQuoteHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PortfolioPositionValuationV1)) {
      return false;
    }
    PortfolioPositionValuationV1 that = (PortfolioPositionValuationV1) other;
    return instrumentId.equals(that.instrumentId)
        && quantity.equals(that.quantity)
        && costBasis.equals(that.costBasis)
        && markPrice.equals(that.markPrice)
        && marketValue.equals(that.marketValue)
        && unrealizedPnl.equals(that.unrealizedPnl)
        && markQuoteHash.equals(that.markQuoteHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        instrumentId, quantity, costBasis, markPrice, marketValue, unrealizedPnl, markQuoteHash);
  }
}
