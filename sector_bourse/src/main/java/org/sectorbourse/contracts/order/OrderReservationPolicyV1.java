// 不可变的保守现金预占策略，为买入提供价格缓冲、冲击缓冲与费用预留。
// 构造时校验各基点费率与最低费用非负，并计算确定性的 SHA-256 策略哈希。
// feeFor 按已执行名义金额向上取整计算比例费用，取其与最低费用的较大值。
// 不含保证金或借贷策略；所有字段一经创建不可修改。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.RateBps;

/**
 * 不可变的保守现金预占策略。
 *
 * <p>该策略为现金买入增加确定性的价格缓冲、冲击缓冲和费用预留。 取值为小的非负基点利率和一个固定最低费用。它不包含保证金或 借贷策略。
 */
public final class OrderReservationPolicyV1 {
  /** 稳定的策略标识。 */
  private final String policyId;

  /** 非负价格缓冲。 */
  private final RateBps priceBufferBps;

  /** 非负冲击缓冲。 */
  private final RateBps impactBufferBps;

  /** 非负比例费率。 */
  private final RateBps feeRateBps;

  /** 非负最低费用。 */
  private final Money minimumFee;

  /** 确定性的策略哈希。 */
  private final String policyHash;

  /**
   * 创建一个经过校验的预占策略。
   *
   * @param policyId 稳定的可见 ASCII 策略标识
   * @param priceBufferBps 非负价格缓冲
   * @param impactBufferBps 非负冲击缓冲
   * @param feeRateBps 非负比例费用
   * @param minimumFee 非负最低费用
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个费率或费用为负，或策略 id 无效
   */
  public OrderReservationPolicyV1(
      String policyId,
      RateBps priceBufferBps,
      RateBps impactBufferBps,
      RateBps feeRateBps,
      Money minimumFee) {
    this.policyId = OrderContractText.requireIdentifier(policyId, "policyId", 128);
    this.priceBufferBps = nonNegative(priceBufferBps, "priceBufferBps");
    this.impactBufferBps = nonNegative(impactBufferBps, "impactBufferBps");
    this.feeRateBps = nonNegative(feeRateBps, "feeRateBps");
    this.minimumFee = Objects.requireNonNull(minimumFee, "minimumFee");
    if (minimumFee.isNegative()) {
      throw new IllegalArgumentException("minimumFee must be non-negative");
    }
    this.policyHash =
        OrderPolicyHash.compute(policyId, priceBufferBps, impactBufferBps, feeRateBps, minimumFee);
  }

  /**
   * 返回策略标识。
   *
   * @return 可见 ASCII 策略 id
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回价格缓冲。
   *
   * @return 非负利率
   */
  public RateBps priceBufferBps() {
    return priceBufferBps;
  }

  /**
   * 返回冲击缓冲。
   *
   * @return 非负利率
   */
  public RateBps impactBufferBps() {
    return impactBufferBps;
  }

  /**
   * 返回比例费率。
   *
   * @return 非负利率
   */
  public RateBps feeRateBps() {
    return feeRateBps;
  }

  /**
   * 返回最低费用。
   *
   * @return 非负金额
   */
  public Money minimumFee() {
    return minimumFee;
  }

  /**
   * 返回确定性的策略哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 为一次已执行的名义金额计算可信的实际费用。
   *
   * @param notional 非负已执行名义金额
   * @return 最低费用与向上取整的比例费用中的最大值
   * @throws NullPointerException 如果 {@code notional} 为 {@code null}
   * @throws IllegalArgumentException 如果 {@code notional} 为负
   */
  public Money feeFor(Money notional) {
    Objects.requireNonNull(notional, "notional");
    if (notional.isNegative()) {
      throw new IllegalArgumentException("notional must be non-negative");
    }
    Money proportional = CashMath.applyRateBps(notional, feeRateBps, CashMath.RoundingMode.CEILING);
    return proportional.compareTo(minimumFee) < 0 ? minimumFee : proportional;
  }

  /** 比较每个策略字段及其规范哈希。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderReservationPolicyV1)) {
      return false;
    }
    OrderReservationPolicyV1 that = (OrderReservationPolicyV1) other;
    return policyId.equals(that.policyId)
        && priceBufferBps.equals(that.priceBufferBps)
        && impactBufferBps.equals(that.impactBufferBps)
        && feeRateBps.equals(that.feeRateBps)
        && minimumFee.equals(that.minimumFee)
        && policyHash.equals(that.policyHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        policyId, priceBufferBps, impactBufferBps, feeRateBps, minimumFee, policyHash);
  }

  /** 要求一个非负利率。 */
  private static RateBps nonNegative(RateBps value, String label) {
    Objects.requireNonNull(value, label);
    if (value.minorUnits() < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
