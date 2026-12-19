// 不可变的已成交仓位批次值对象，作为持仓载荷哈希与估值计算的基本单元。
// MVP 边界：带符号数量字段为未来保证金与空头保留，但当前构造仅接受严格为正的多头数量、非负开仓 tick 与严格为正的每单位成本。
// 各标识字段经可见 ASCII 校验，长度上限为 128；实例创建后不可变，可安全跨线程共享。

package org.sectorbourse.contracts.account;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 不可变的已成交仓位批次。
 *
 * <p>带符号数量字段为未来保证金和空头合约保留，但此 MVP 工厂仅接受严格为正的多头仓位批次。每单位成本使用经过检查的账本 货币精度。
 */
public final class PositionLotV1 {
  private final String lotId;

  private final String instrumentId;

  private final long signedQuantity;

  private final long openedTick;

  private final Money costPerUnit;

  private final String sourceFillId;

  /**
   * 创建一个不可变的 MVP 多头仓位批次。
   *
   * @param lotId 稳定的可见 ASCII 批次标识
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param signedQuantity 严格为正的整单位数量
   * @param openedTick 非负的开仓 tick
   * @param costPerUnit 严格为正的每单位成本
   * @param sourceFillId 稳定的可见 ASCII 来源成交标识
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果值超出 MVP 契约范围
   */
  public PositionLotV1(
      String lotId,
      String instrumentId,
      long signedQuantity,
      long openedTick,
      Money costPerUnit,
      String sourceFillId) {
    this.lotId = AccountContractText.requireIdentifier(lotId, "lotId", 128);
    this.instrumentId = AccountContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (signedQuantity <= 0L) {
      throw new IllegalArgumentException("MVP position lots require positive quantity");
    }
    if (openedTick < 0L) {
      throw new IllegalArgumentException("openedTick must be non-negative");
    }
    this.openedTick = openedTick;
    this.signedQuantity = signedQuantity;
    this.costPerUnit = Objects.requireNonNull(costPerUnit, "costPerUnit");
    if (!costPerUnit.isPositive()) {
      throw new IllegalArgumentException("costPerUnit must be strictly positive");
    }
    this.sourceFillId = AccountContractText.requireIdentifier(sourceFillId, "sourceFillId", 128);
  }

  /**
   * 返回稳定的批次标识。
   *
   * @return 可见 ASCII 批次 id
   */
  public String lotId() {
    return lotId;
  }

  /**
   * 返回标的标识。
   *
   * @return 可见 ASCII 标的 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回带符号的数量。
   *
   * @return 严格为正的 MVP 数量
   */
  public long signedQuantity() {
    return signedQuantity;
  }

  /**
   * 返回开仓 tick。
   *
   * @return 非负 tick
   */
  public long openedTick() {
    return openedTick;
  }

  /**
   * 返回每单位成本。
   *
   * @return 严格为正的成本
   */
  public Money costPerUnit() {
    return costPerUnit;
  }

  /**
   * 返回来源成交标识。
   *
   * @return 可见 ASCII 成交 id
   */
  public String sourceFillId() {
    return sourceFillId;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PositionLotV1)) {
      return false;
    }
    PositionLotV1 that = (PositionLotV1) other;
    return signedQuantity == that.signedQuantity
        && openedTick == that.openedTick
        && lotId.equals(that.lotId)
        && instrumentId.equals(that.instrumentId)
        && costPerUnit.equals(that.costPerUnit)
        && sourceFillId.equals(that.sourceFillId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(lotId, instrumentId, signedQuantity, openedTick, costPerUnit, sourceFillId);
  }
}
