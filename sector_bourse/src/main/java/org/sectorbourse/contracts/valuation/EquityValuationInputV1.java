// 股权估值输入：组合相对估值、基本面证据、质量状态和来源时效。
// 缺失、负值或跨标的错配必须显式失败；估值不得填造默认财务数据。
package org.sectorbourse.contracts.valuation;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.InstrumentKind;

/**
 * 一次与游戏无关的基本面股权估值的不可变输入。
 *
 * <p>收益与维护覆盖保持在预测范围内。可选的资产/负债对是 原子的，且股份数量是显式的。缺失的可选证据保持为空而不是 变为零。
 */
public final class EquityValuationInputV1 {
  private final EconomyCompanyProjectionV1 projection;
  private final CompanyLifecycleStateV1 lifecycle;
  private final long sharesOutstandingUnits;
  private final OptionalLong totalAssetsMinorUnits;
  private final OptionalLong totalLiabilitiesMinorUnits;
  private final Optional<RelativeValuationInputV1> relativeContext;
  private final String inputHash;

  /**
   * 创建一个完整的估值输入。
   *
   * @param projection 已分类的实体经济公司预测
   * @param lifecycle 同一身份的已提交公司生命周期状态
   * @param sharesOutstandingUnits 正的流通股份数量
   * @param totalAssetsMinorUnits 可选的非负总资产
   * @param totalLiabilitiesMinorUnits 可选的非负总负债
   * @param relativeContext 可选的行业与宽基指数市盈率证据
   * @throws IllegalArgumentException 如果身份不同、该工具不是股票，或 资产负债表对不完整
   */
  public EquityValuationInputV1(
      EconomyCompanyProjectionV1 projection,
      CompanyLifecycleStateV1 lifecycle,
      long sharesOutstandingUnits,
      OptionalLong totalAssetsMinorUnits,
      OptionalLong totalLiabilitiesMinorUnits,
      Optional<RelativeValuationInputV1> relativeContext) {
    this.projection = Objects.requireNonNull(projection, "projection");
    this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    this.sharesOutstandingUnits =
        ValuationContractText.requirePositive(sharesOutstandingUnits, "sharesOutstandingUnits");
    this.totalAssetsMinorUnits =
        Objects.requireNonNull(totalAssetsMinorUnits, "totalAssetsMinorUnits");
    this.totalLiabilitiesMinorUnits =
        Objects.requireNonNull(totalLiabilitiesMinorUnits, "totalLiabilitiesMinorUnits");
    this.relativeContext = Objects.requireNonNull(relativeContext, "relativeContext");
    if (projection.instrument().instrumentSpec().kind() != InstrumentKind.STOCK) {
      throw new IllegalArgumentException("valuation input requires a stock instrument");
    }
    if (!projection.company().equals(lifecycle.identity())) {
      throw new IllegalArgumentException("projection and lifecycle company identities must match");
    }
    if (totalAssetsMinorUnits.isPresent() != totalLiabilitiesMinorUnits.isPresent()) {
      throw new IllegalArgumentException("assets and liabilities must be supplied as one pair");
    }
    requireNonNegativeOptional(totalAssetsMinorUnits, "totalAssetsMinorUnits");
    requireNonNegativeOptional(totalLiabilitiesMinorUnits, "totalLiabilitiesMinorUnits");
    this.inputHash = ValuationCanonicalHash.input(this);
  }

  /**
   * 返回已分类的实体经济预测。
   *
   * @return 不可变预测
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "EconomyCompanyProjectionV1 and all nested evidence are immutable.")
  public EconomyCompanyProjectionV1 projection() {
    return projection;
  }

  /**
   * 返回已提交的生命周期状态。
   *
   * @return 不可变生命周期状态
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "CompanyLifecycleStateV1 and all nested evidence are immutable.")
  public CompanyLifecycleStateV1 lifecycle() {
    return lifecycle;
  }

  /**
   * 返回正的流通股份数量。
   *
   * @return 正的股份数量
   */
  public long sharesOutstandingUnits() {
    return sharesOutstandingUnits;
  }

  /**
   * 返回以现金最小单位表示的可选总资产。
   *
   * @return 可选的非负资产
   */
  public OptionalLong totalAssetsMinorUnits() {
    return totalAssetsMinorUnits;
  }

  /**
   * 返回以现金最小单位表示的可选总负债。
   *
   * @return 可选的非负负债
   */
  public OptionalLong totalLiabilitiesMinorUnits() {
    return totalLiabilitiesMinorUnits;
  }

  /**
   * 返回可选的相对估值证据。
   *
   * @return 可选的相对上下文
   */
  public Optional<RelativeValuationInputV1> relativeContext() {
    return relativeContext;
  }

  /**
   * 返回规范化的输入哈希。
   *
   * @return 小写 SHA-256 输入哈希
   */
  public String inputHash() {
    return inputHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EquityValuationInputV1)) {
      return false;
    }
    EquityValuationInputV1 that = (EquityValuationInputV1) other;
    return sharesOutstandingUnits == that.sharesOutstandingUnits
        && projection.equals(that.projection)
        && lifecycle.equals(that.lifecycle)
        && totalAssetsMinorUnits.equals(that.totalAssetsMinorUnits)
        && totalLiabilitiesMinorUnits.equals(that.totalLiabilitiesMinorUnits)
        && relativeContext.equals(that.relativeContext);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        projection,
        lifecycle,
        sharesOutstandingUnits,
        totalAssetsMinorUnits,
        totalLiabilitiesMinorUnits,
        relativeContext);
  }

  private static void requireNonNegativeOptional(OptionalLong value, String field) {
    if (value.isPresent() && value.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
  }
}
