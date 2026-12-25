/*
 * 职责：承载 Rust ABI154 已校验并计算策略哈希的现金预占策略 DTO。
 * 边界：Java 只保存不可变字段或映射 ABI129 已返回的策略哈希，不重复哈希与费用公式。
 */

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.MarketOrderRiskTransportV1;
import org.sectorbourse.contracts.market.RateBps;
import sxb.protocol.SxbMarketOrderRiskOrderReservationPolicyProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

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

  private OrderReservationPolicyV1(
      String policyId,
      RateBps priceBufferBps,
      RateBps impactBufferBps,
      RateBps feeRateBps,
      Money minimumFee,
      String policyHash) {
    this.policyId = Objects.requireNonNull(policyId, "policyId");
    this.priceBufferBps = Objects.requireNonNull(priceBufferBps, "priceBufferBps");
    this.impactBufferBps = Objects.requireNonNull(impactBufferBps, "impactBufferBps");
    this.feeRateBps = Objects.requireNonNull(feeRateBps, "feeRateBps");
    this.minimumFee = Objects.requireNonNull(minimumFee, "minimumFee");
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
  }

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
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_ORDER_RESERVATION_POLICY");
    SxbMarketOrderRiskOrderReservationPolicyProjectionV1T input =
        new SxbMarketOrderRiskOrderReservationPolicyProjectionV1T();
    input.setPolicyId(Objects.requireNonNull(policyId, "policyId"));
    input.setPriceBufferBps(Objects.requireNonNull(priceBufferBps, "priceBufferBps").minorUnits());
    input.setImpactBufferBps(
        Objects.requireNonNull(impactBufferBps, "impactBufferBps").minorUnits());
    input.setFeeRateBps(Objects.requireNonNull(feeRateBps, "feeRateBps").minorUnits());
    input.setMinimumFee(Objects.requireNonNull(minimumFee, "minimumFee").minorUnits());
    request.setOrderReservationPolicy(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    this.policyId = Objects.requireNonNull(policyId, "policyId");
    this.priceBufferBps = Objects.requireNonNull(priceBufferBps, "priceBufferBps");
    this.impactBufferBps = Objects.requireNonNull(impactBufferBps, "impactBufferBps");
    this.feeRateBps = Objects.requireNonNull(feeRateBps, "feeRateBps");
    this.minimumFee = Objects.requireNonNull(minimumFee, "minimumFee");
    this.policyHash = Objects.requireNonNull(result.getProjectedHash(), "policyHash");
  }

  /** 映射 Rust 已校验并携带规范哈希的策略字段。 */
  public static OrderReservationPolicyV1 fromAuthoritative(
      String policyId,
      RateBps priceBufferBps,
      RateBps impactBufferBps,
      RateBps feeRateBps,
      Money minimumFee,
      String policyHash) {
    return new OrderReservationPolicyV1(
        policyId, priceBufferBps, impactBufferBps, feeRateBps, minimumFee, policyHash);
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
}
