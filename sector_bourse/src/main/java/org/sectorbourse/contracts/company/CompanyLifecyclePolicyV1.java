// 公司生命周期策略：冻结观察窗口、退市门槛、重生规则和策略哈希。
// 阈值、算法版本和证据要求必须跨字段闭合；策略改变不得沿用旧生命周期结论。
package org.sectorbourse.contracts.company;

import java.util.Objects;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 与游戏无关的 NPC 公司生命周期的带版本、不可变策略。
 *
 * <p>所有业务窗口和阈值均为显式字段。策略哈希绑定完整的 规范阈值集，并由每个生命周期事件携带。
 */
public final class CompanyLifecyclePolicyV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String policyVersion;
  private final int companyListingMinCompleteScans;
  private final long companyListingMinEconomicFlowProxy;
  private final long companyListingMinAssetProxy;
  private final RatePpm companyListingMinSectorCoverage;
  private final boolean independentMarketSplitEnabled;
  private final int independentMarketSplitMinMarketCount;
  private final RatePpm independentMarketSplitMinCoverage;
  private final long independentMarketSplitMinEconomicFlowProxy;
  private final long independentMarketSplitMinAssetProxy;
  private final int tombstoneConsecutiveCompleteMissingScans;
  private final int ownershipResolutionStableScans;
  private final int rebirthConsecutiveCompleteScans;
  private final int partialHistoryMinValidScans;
  private final int matureHistoryMinValidScans;
  private final int staleAfterGameDays;
  private final RatePpm suspensionCoverageThreshold;
  private final RatePpm delistReviewCoverageThreshold;
  private final int delistReviewConsecutiveCompleteScans;
  private final String policyHash;

  /**
   * 创建一个完整的生命周期策略。
   *
   * @param schemaVersion 正数模式版本
   * @param canonicalEncodingVersion 正数规范编码版本
   * @param policyVersion 稳定的可见策略标识符
   * @param companyListingMinCompleteScans 用于上市的正数完整窗口阈值
   * @param companyListingMinEconomicFlowProxy 非负经济流代理阈值
   * @param companyListingMinAssetProxy 非负资产代理阈值
   * @param companyListingMinSectorCoverage 用于上市的单位区间行业覆盖阈值
   * @param independentMarketSplitEnabled 符合条件的单一市场是否允许拆分
   * @param independentMarketSplitMinMarketCount 拆分所需的正数最小市场数量
   * @param independentMarketSplitMinCoverage 拆分所需的单位区间覆盖阈值
   * @param independentMarketSplitMinEconomicFlowProxy 非负拆分流阈值
   * @param independentMarketSplitMinAssetProxy 非负拆分资产阈值
   * @param tombstoneConsecutiveCompleteMissingScans 正数完整缺失墓碑窗口
   * @param ownershipResolutionStableScans 正数稳定所有权窗口
   * @param rebirthConsecutiveCompleteScans 正数完整重生窗口
   * @param partialHistoryMinValidScans 正数部分历史阈值
   * @param matureHistoryMinValidScans 正数成熟历史阈值
   * @param staleAfterGameDays 以游戏日计的正数新鲜度窗口
   * @param suspensionCoverageThreshold 单位区间停牌阈值
   * @param delistReviewCoverageThreshold 单位区间退市审查阈值
   * @param delistReviewConsecutiveCompleteScans 正数退市审查窗口
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、窗口、阈值或顺序无效
   */
  public CompanyLifecyclePolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String policyVersion,
      int companyListingMinCompleteScans,
      long companyListingMinEconomicFlowProxy,
      long companyListingMinAssetProxy,
      RatePpm companyListingMinSectorCoverage,
      boolean independentMarketSplitEnabled,
      int independentMarketSplitMinMarketCount,
      RatePpm independentMarketSplitMinCoverage,
      long independentMarketSplitMinEconomicFlowProxy,
      long independentMarketSplitMinAssetProxy,
      int tombstoneConsecutiveCompleteMissingScans,
      int ownershipResolutionStableScans,
      int rebirthConsecutiveCompleteScans,
      int partialHistoryMinValidScans,
      int matureHistoryMinValidScans,
      int staleAfterGameDays,
      RatePpm suspensionCoverageThreshold,
      RatePpm delistReviewCoverageThreshold,
      int delistReviewConsecutiveCompleteScans) {
    if (schemaVersion <= 0 || canonicalEncodingVersion <= 0) {
      throw new IllegalArgumentException("policy schema and canonical versions must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.policyVersion = CompanyContractText.requireIdentifier(policyVersion, "policyVersion", 64);
    CompanyContractText.requirePositive(
        companyListingMinCompleteScans, "companyListingMinCompleteScans");
    CompanyContractText.requireNonNegative(
        companyListingMinEconomicFlowProxy, "companyListingMinEconomicFlowProxy");
    CompanyContractText.requireNonNegative(
        companyListingMinAssetProxy, "companyListingMinAssetProxy");
    this.companyListingMinCompleteScans = companyListingMinCompleteScans;
    this.companyListingMinEconomicFlowProxy = companyListingMinEconomicFlowProxy;
    this.companyListingMinAssetProxy = companyListingMinAssetProxy;
    this.companyListingMinSectorCoverage =
        Objects.requireNonNull(companyListingMinSectorCoverage, "companyListingMinSectorCoverage");
    requireUnitInterval(companyListingMinSectorCoverage, "companyListingMinSectorCoverage");
    this.independentMarketSplitEnabled = independentMarketSplitEnabled;
    CompanyContractText.requirePositive(
        independentMarketSplitMinMarketCount, "independentMarketSplitMinMarketCount");
    this.independentMarketSplitMinMarketCount = independentMarketSplitMinMarketCount;
    this.independentMarketSplitMinCoverage =
        Objects.requireNonNull(
            independentMarketSplitMinCoverage, "independentMarketSplitMinCoverage");
    requireUnitInterval(independentMarketSplitMinCoverage, "independentMarketSplitMinCoverage");
    CompanyContractText.requireNonNegative(
        independentMarketSplitMinEconomicFlowProxy, "independentMarketSplitMinEconomicFlowProxy");
    CompanyContractText.requireNonNegative(
        independentMarketSplitMinAssetProxy, "independentMarketSplitMinAssetProxy");
    this.independentMarketSplitMinEconomicFlowProxy = independentMarketSplitMinEconomicFlowProxy;
    this.independentMarketSplitMinAssetProxy = independentMarketSplitMinAssetProxy;
    CompanyContractText.requirePositive(
        tombstoneConsecutiveCompleteMissingScans, "tombstoneConsecutiveCompleteMissingScans");
    CompanyContractText.requirePositive(
        ownershipResolutionStableScans, "ownershipResolutionStableScans");
    CompanyContractText.requirePositive(
        rebirthConsecutiveCompleteScans, "rebirthConsecutiveCompleteScans");
    CompanyContractText.requirePositive(partialHistoryMinValidScans, "partialHistoryMinValidScans");
    CompanyContractText.requirePositive(matureHistoryMinValidScans, "matureHistoryMinValidScans");
    CompanyContractText.requirePositive(staleAfterGameDays, "staleAfterGameDays");
    if (partialHistoryMinValidScans >= matureHistoryMinValidScans) {
      throw new IllegalArgumentException(
          "partial history threshold must be below mature threshold");
    }
    this.tombstoneConsecutiveCompleteMissingScans = tombstoneConsecutiveCompleteMissingScans;
    this.ownershipResolutionStableScans = ownershipResolutionStableScans;
    this.rebirthConsecutiveCompleteScans = rebirthConsecutiveCompleteScans;
    this.partialHistoryMinValidScans = partialHistoryMinValidScans;
    this.matureHistoryMinValidScans = matureHistoryMinValidScans;
    this.staleAfterGameDays = staleAfterGameDays;
    this.suspensionCoverageThreshold =
        Objects.requireNonNull(suspensionCoverageThreshold, "suspensionCoverageThreshold");
    this.delistReviewCoverageThreshold =
        Objects.requireNonNull(delistReviewCoverageThreshold, "delistReviewCoverageThreshold");
    requireUnitInterval(suspensionCoverageThreshold, "suspensionCoverageThreshold");
    requireUnitInterval(delistReviewCoverageThreshold, "delistReviewCoverageThreshold");
    if (delistReviewCoverageThreshold.compareTo(suspensionCoverageThreshold) > 0
        || suspensionCoverageThreshold.compareTo(companyListingMinSectorCoverage) > 0) {
      throw new IllegalArgumentException(
          "coverage thresholds must satisfy delist <= suspension <= listing");
    }
    CompanyContractText.requirePositive(
        delistReviewConsecutiveCompleteScans, "delistReviewConsecutiveCompleteScans");
    this.delistReviewConsecutiveCompleteScans = delistReviewConsecutiveCompleteScans;
    this.policyHash = CompanyCanonicalHash.policyHash(this);
  }

  /**
   * 返回正数模式版本。
   *
   * @return 正数模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回正数规范编码版本。
   *
   * @return 正数规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定的可见策略标识符。
   *
   * @return 稳定的可见策略标识符
   */
  public String policyVersion() {
    return policyVersion;
  }

  /**
   * 返回用于上市的完整窗口阈值。
   *
   * @return 用于上市的完整窗口阈值
   */
  public int companyListingMinCompleteScans() {
    return companyListingMinCompleteScans;
  }

  /**
   * 返回用于上市的经济流代理阈值。
   *
   * @return 用于上市的经济流代理阈值
   */
  public long companyListingMinEconomicFlowProxy() {
    return companyListingMinEconomicFlowProxy;
  }

  /**
   * 返回用于上市的资产代理阈值。
   *
   * @return 用于上市的资产代理阈值
   */
  public long companyListingMinAssetProxy() {
    return companyListingMinAssetProxy;
  }

  /**
   * 返回用于上市的行业覆盖阈值。
   *
   * @return 用于上市的行业覆盖阈值
   */
  public RatePpm companyListingMinSectorCoverage() {
    return companyListingMinSectorCoverage;
  }

  /**
   * 返回是否启用独立市场拆分。
   *
   * @return 是否启用独立市场拆分
   */
  public boolean independentMarketSplitEnabled() {
    return independentMarketSplitEnabled;
  }

  /**
   * 返回独立拆分的最小市场数量。
   *
   * @return 独立拆分的最小市场数量
   */
  public int independentMarketSplitMinMarketCount() {
    return independentMarketSplitMinMarketCount;
  }

  /**
   * 返回独立拆分的覆盖阈值。
   *
   * @return 独立拆分的覆盖阈值
   */
  public RatePpm independentMarketSplitMinCoverage() {
    return independentMarketSplitMinCoverage;
  }

  /**
   * 返回独立拆分的经济流代理阈值。
   *
   * @return 独立拆分的经济流代理阈值
   */
  public long independentMarketSplitMinEconomicFlowProxy() {
    return independentMarketSplitMinEconomicFlowProxy;
  }

  /**
   * 返回独立拆分的资产代理阈值。
   *
   * @return 独立拆分的资产代理阈值
   */
  public long independentMarketSplitMinAssetProxy() {
    return independentMarketSplitMinAssetProxy;
  }

  /**
   * 返回墓碑确认所需的完整缺失窗口。
   *
   * @return 墓碑确认所需的完整缺失窗口
   */
  public int tombstoneConsecutiveCompleteMissingScans() {
    return tombstoneConsecutiveCompleteMissingScans;
  }

  /**
   * 返回裁决所需的稳定所有权窗口。
   *
   * @return 裁决所需的稳定所有权窗口
   */
  public int ownershipResolutionStableScans() {
    return ownershipResolutionStableScans;
  }

  /**
   * 返回完整重生窗口。
   *
   * @return 完整重生窗口
   */
  public int rebirthConsecutiveCompleteScans() {
    return rebirthConsecutiveCompleteScans;
  }

  /**
   * 返回部分历史的有效窗口阈值。
   *
   * @return 部分历史的有效窗口阈值
   */
  public int partialHistoryMinValidScans() {
    return partialHistoryMinValidScans;
  }

  /**
   * 返回成熟历史的有效窗口阈值。
   *
   * @return 成熟历史的有效窗口阈值
   */
  public int matureHistoryMinValidScans() {
    return matureHistoryMinValidScans;
  }

  /**
   * 返回以游戏日计的新鲜度窗口。
   *
   * @return 以游戏日计的新鲜度窗口
   */
  public int staleAfterGameDays() {
    return staleAfterGameDays;
  }

  /**
   * 返回停牌覆盖阈值。
   *
   * @return 停牌覆盖阈值
   */
  public RatePpm suspensionCoverageThreshold() {
    return suspensionCoverageThreshold;
  }

  /**
   * 返回退市审查覆盖阈值。
   *
   * @return 退市审查覆盖阈值
   */
  public RatePpm delistReviewCoverageThreshold() {
    return delistReviewCoverageThreshold;
  }

  /**
   * 返回退市审查的完整窗口阈值。
   *
   * @return 退市审查的完整窗口阈值
   */
  public int delistReviewConsecutiveCompleteScans() {
    return delistReviewConsecutiveCompleteScans;
  }

  /**
   * 返回规范策略哈希。
   *
   * @return 规范策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  private static void requireUnitInterval(RatePpm value, String name) {
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(name + " must be in [0, 1000000]");
    }
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyLifecyclePolicyV1)) {
      return false;
    }
    CompanyLifecyclePolicyV1 that = (CompanyLifecyclePolicyV1) other;
    return policyHash.equals(that.policyHash);
  }

  @Override
  public int hashCode() {
    return policyHash.hashCode();
  }
}
