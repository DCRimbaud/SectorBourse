// 不可变的带版本现金结算费用策略，含比例费率、固定费用与显式终止折扣
// 不变量：策略版本为正，费率、固定费用、折扣均非负；比例费用结算时向上取整到货币最小单位
// 显式折扣是已公布的终止成本，绝不取自当前报价；构造时计算规范 feePolicyHash，equals/hashCode 基于该哈希

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 不可变的带版本现金结算费用策略。
 *
 * <p>比例费用向上取整到一个货币最小单位。显式折扣（haircut）是一个 已公布的终止成本，绝不来自当前报价。
 */
public final class TerminationFeePolicyV1 {
  private final String feePolicyId;
  private final int feePolicyVersion;
  private final RatePpm settlementFeeRate;
  private final Money fixedFee;
  private final RateBps explicitTerminationHaircut;
  private final String feePolicyHash;

  /**
   * 创建一个终止费用策略。
   *
   * @param feePolicyId 稳定的策略标识
   * @param feePolicyVersion 正的策略版本
   * @param settlementFeeRate 非负的单位区间比例费用
   * @param fixedFee 非负的固定费用
   * @param explicitTerminationHaircut 非负的已公布折扣
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、费率、费用或折扣为负数
   */
  public TerminationFeePolicyV1(
      String feePolicyId,
      int feePolicyVersion,
      RatePpm settlementFeeRate,
      Money fixedFee,
      RateBps explicitTerminationHaircut) {
    this.feePolicyId = SettlementText.requireIdentifier(feePolicyId, "feePolicyId", 128);
    if (feePolicyVersion <= 0) {
      throw new IllegalArgumentException("feePolicyVersion must be positive");
    }
    this.feePolicyVersion = feePolicyVersion;
    this.settlementFeeRate = Objects.requireNonNull(settlementFeeRate, "settlementFeeRate");
    if (settlementFeeRate.ppm() < 0L) {
      throw new IllegalArgumentException("settlementFeeRate must be non-negative");
    }
    this.fixedFee = Objects.requireNonNull(fixedFee, "fixedFee");
    if (fixedFee.isNegative()) {
      throw new IllegalArgumentException("fixedFee must be non-negative");
    }
    this.explicitTerminationHaircut =
        Objects.requireNonNull(explicitTerminationHaircut, "explicitTerminationHaircut");
    if (explicitTerminationHaircut.minorUnits() < 0L) {
      throw new IllegalArgumentException("explicitTerminationHaircut must be non-negative");
    }
    this.feePolicyHash = SettlementHashV1.recomputeFeePolicyHash(this);
  }

  /**
   * 返回稳定的费用策略标识。
   *
   * @return 稳定的费用策略标识
   */
  public String feePolicyId() {
    return feePolicyId;
  }

  /**
   * 返回正的费用策略版本。
   *
   * @return 费用策略版本
   */
  public int feePolicyVersion() {
    return feePolicyVersion;
  }

  /**
   * 返回非负的比例费率。
   *
   * @return 比例费率
   */
  public RatePpm settlementFeeRate() {
    return settlementFeeRate;
  }

  /**
   * 返回非负的固定费用。
   *
   * @return 固定费用
   */
  public Money fixedFee() {
    return fixedFee;
  }

  /**
   * 返回非负的已公布终止折扣。
   *
   * @return 显式终止折扣
   */
  public RateBps explicitTerminationHaircut() {
    return explicitTerminationHaircut;
  }

  /**
   * 返回规范化的费用策略哈希。
   *
   * @return 规范化的费用策略哈希
   */
  public String feePolicyHash() {
    return feePolicyHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationFeePolicyV1
            && feePolicyHash.equals(((TerminationFeePolicyV1) other).feePolicyHash));
  }

  @Override
  public int hashCode() {
    return feePolicyHash.hashCode();
  }
}
