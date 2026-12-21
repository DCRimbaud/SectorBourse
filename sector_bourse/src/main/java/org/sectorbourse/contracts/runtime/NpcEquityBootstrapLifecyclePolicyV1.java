/*
 * 职责：保存 Rust 产出的 NPC bootstrap 生命周期策略字段与规范哈希。
 * 边界：只做不可变字段映射，不校验策略关系、不计算策略哈希，也不保存第二套默认值。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;

/** NPC bootstrap 公司生命周期策略的只读 wire DTO。 */
public final class NpcEquityBootstrapLifecyclePolicyV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String policyVersion;
  private final int companyListingMinCompleteScans;
  private final long companyListingMinEconomicFlowProxy;
  private final long companyListingMinAssetProxy;
  private final long companyListingMinSectorCoveragePpm;
  private final boolean independentMarketSplitEnabled;
  private final int independentMarketSplitMinMarketCount;
  private final long independentMarketSplitMinCoveragePpm;
  private final long independentMarketSplitMinEconomicFlowProxy;
  private final long independentMarketSplitMinAssetProxy;
  private final int tombstoneConsecutiveCompleteMissingScans;
  private final int ownershipResolutionStableScans;
  private final int rebirthConsecutiveCompleteScans;
  private final int partialHistoryMinValidScans;
  private final int matureHistoryMinValidScans;
  private final int staleAfterGameDays;
  private final long suspensionCoverageThresholdPpm;
  private final long delistReviewCoverageThresholdPpm;
  private final int delistReviewConsecutiveCompleteScans;
  private final String policyHash;

  /** 原样保存 Rust 已校验的策略字段与哈希。 */
  public NpcEquityBootstrapLifecyclePolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String policyVersion,
      int companyListingMinCompleteScans,
      long companyListingMinEconomicFlowProxy,
      long companyListingMinAssetProxy,
      long companyListingMinSectorCoveragePpm,
      boolean independentMarketSplitEnabled,
      int independentMarketSplitMinMarketCount,
      long independentMarketSplitMinCoveragePpm,
      long independentMarketSplitMinEconomicFlowProxy,
      long independentMarketSplitMinAssetProxy,
      int tombstoneConsecutiveCompleteMissingScans,
      int ownershipResolutionStableScans,
      int rebirthConsecutiveCompleteScans,
      int partialHistoryMinValidScans,
      int matureHistoryMinValidScans,
      int staleAfterGameDays,
      long suspensionCoverageThresholdPpm,
      long delistReviewCoverageThresholdPpm,
      int delistReviewConsecutiveCompleteScans,
      String policyHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion");
    this.companyListingMinCompleteScans = companyListingMinCompleteScans;
    this.companyListingMinEconomicFlowProxy = companyListingMinEconomicFlowProxy;
    this.companyListingMinAssetProxy = companyListingMinAssetProxy;
    this.companyListingMinSectorCoveragePpm = companyListingMinSectorCoveragePpm;
    this.independentMarketSplitEnabled = independentMarketSplitEnabled;
    this.independentMarketSplitMinMarketCount = independentMarketSplitMinMarketCount;
    this.independentMarketSplitMinCoveragePpm = independentMarketSplitMinCoveragePpm;
    this.independentMarketSplitMinEconomicFlowProxy = independentMarketSplitMinEconomicFlowProxy;
    this.independentMarketSplitMinAssetProxy = independentMarketSplitMinAssetProxy;
    this.tombstoneConsecutiveCompleteMissingScans = tombstoneConsecutiveCompleteMissingScans;
    this.ownershipResolutionStableScans = ownershipResolutionStableScans;
    this.rebirthConsecutiveCompleteScans = rebirthConsecutiveCompleteScans;
    this.partialHistoryMinValidScans = partialHistoryMinValidScans;
    this.matureHistoryMinValidScans = matureHistoryMinValidScans;
    this.staleAfterGameDays = staleAfterGameDays;
    this.suspensionCoverageThresholdPpm = suspensionCoverageThresholdPpm;
    this.delistReviewCoverageThresholdPpm = delistReviewCoverageThresholdPpm;
    this.delistReviewConsecutiveCompleteScans = delistReviewConsecutiveCompleteScans;
    this.policyHash = requireSha256(policyHash, "policyHash");
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public String policyVersion() {
    return policyVersion;
  }

  public int companyListingMinCompleteScans() {
    return companyListingMinCompleteScans;
  }

  public long companyListingMinEconomicFlowProxy() {
    return companyListingMinEconomicFlowProxy;
  }

  public long companyListingMinAssetProxy() {
    return companyListingMinAssetProxy;
  }

  public long companyListingMinSectorCoveragePpm() {
    return companyListingMinSectorCoveragePpm;
  }

  public boolean independentMarketSplitEnabled() {
    return independentMarketSplitEnabled;
  }

  public int independentMarketSplitMinMarketCount() {
    return independentMarketSplitMinMarketCount;
  }

  public long independentMarketSplitMinCoveragePpm() {
    return independentMarketSplitMinCoveragePpm;
  }

  public long independentMarketSplitMinEconomicFlowProxy() {
    return independentMarketSplitMinEconomicFlowProxy;
  }

  public long independentMarketSplitMinAssetProxy() {
    return independentMarketSplitMinAssetProxy;
  }

  public int tombstoneConsecutiveCompleteMissingScans() {
    return tombstoneConsecutiveCompleteMissingScans;
  }

  public int ownershipResolutionStableScans() {
    return ownershipResolutionStableScans;
  }

  public int rebirthConsecutiveCompleteScans() {
    return rebirthConsecutiveCompleteScans;
  }

  public int partialHistoryMinValidScans() {
    return partialHistoryMinValidScans;
  }

  public int matureHistoryMinValidScans() {
    return matureHistoryMinValidScans;
  }

  public int staleAfterGameDays() {
    return staleAfterGameDays;
  }

  public long suspensionCoverageThresholdPpm() {
    return suspensionCoverageThresholdPpm;
  }

  public long delistReviewCoverageThresholdPpm() {
    return delistReviewCoverageThresholdPpm;
  }

  public int delistReviewConsecutiveCompleteScans() {
    return delistReviewConsecutiveCompleteScans;
  }

  public String policyHash() {
    return policyHash;
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
