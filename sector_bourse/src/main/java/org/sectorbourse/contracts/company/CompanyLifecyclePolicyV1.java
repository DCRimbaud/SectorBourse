/*
 * 职责：承载 Rust ABI155 已校验并计算 policyHash 的公司生命周期策略 DTO。
 * 边界：阈值顺序、范围、版本与哈希均由 Rust 单源完成；Java 只保存不可变字段。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 与游戏无关的 NPC 公司生命周期策略。 */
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

  /** 通过 ABI155 校验往返并派生策略哈希。 */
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
    this(
        project(
            candidate(
                schemaVersion,
                canonicalEncodingVersion,
                policyVersion,
                companyListingMinCompleteScans,
                companyListingMinEconomicFlowProxy,
                companyListingMinAssetProxy,
                companyListingMinSectorCoverage,
                independentMarketSplitEnabled,
                independentMarketSplitMinMarketCount,
                independentMarketSplitMinCoverage,
                independentMarketSplitMinEconomicFlowProxy,
                independentMarketSplitMinAssetProxy,
                tombstoneConsecutiveCompleteMissingScans,
                ownershipResolutionStableScans,
                rebirthConsecutiveCompleteScans,
                partialHistoryMinValidScans,
                matureHistoryMinValidScans,
                staleAfterGameDays,
                suspensionCoverageThreshold,
                delistReviewCoverageThreshold,
                delistReviewConsecutiveCompleteScans)));
  }

  private CompanyLifecyclePolicyV1(
      SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T source) {
    this.schemaVersion = Math.toIntExact(source.getSchemaVersion());
    this.canonicalEncodingVersion = Math.toIntExact(source.getCanonicalEncodingVersion());
    this.policyVersion = Objects.requireNonNull(source.getPolicyVersion(), "policyVersion");
    this.companyListingMinCompleteScans =
        Math.toIntExact(source.getCompanyListingMinCompleteScans());
    this.companyListingMinEconomicFlowProxy = source.getCompanyListingMinEconomicFlowProxy();
    this.companyListingMinAssetProxy = source.getCompanyListingMinAssetProxy();
    this.companyListingMinSectorCoverage =
        RatePpm.fromAuthoritativePpm(source.getCompanyListingMinSectorCoveragePpm());
    this.independentMarketSplitEnabled = source.getIndependentMarketSplitEnabled();
    this.independentMarketSplitMinMarketCount =
        Math.toIntExact(source.getIndependentMarketSplitMinMarketCount());
    this.independentMarketSplitMinCoverage =
        RatePpm.fromAuthoritativePpm(source.getIndependentMarketSplitMinCoveragePpm());
    this.independentMarketSplitMinEconomicFlowProxy =
        source.getIndependentMarketSplitMinEconomicFlowProxy();
    this.independentMarketSplitMinAssetProxy = source.getIndependentMarketSplitMinAssetProxy();
    this.tombstoneConsecutiveCompleteMissingScans =
        Math.toIntExact(source.getTombstoneConsecutiveCompleteMissingScans());
    this.ownershipResolutionStableScans =
        Math.toIntExact(source.getOwnershipResolutionStableScans());
    this.rebirthConsecutiveCompleteScans =
        Math.toIntExact(source.getRebirthConsecutiveCompleteScans());
    this.partialHistoryMinValidScans = Math.toIntExact(source.getPartialHistoryMinValidScans());
    this.matureHistoryMinValidScans = Math.toIntExact(source.getMatureHistoryMinValidScans());
    this.staleAfterGameDays = Math.toIntExact(source.getStaleAfterGameDays());
    this.suspensionCoverageThreshold =
        RatePpm.fromAuthoritativePpm(source.getSuspensionCoverageThresholdPpm());
    this.delistReviewCoverageThreshold =
        RatePpm.fromAuthoritativePpm(source.getDelistReviewCoverageThresholdPpm());
    this.delistReviewConsecutiveCompleteScans =
        Math.toIntExact(source.getDelistReviewConsecutiveCompleteScans());
    this.policyHash = Objects.requireNonNull(source.getPolicyHash(), "policyHash");
  }

  private CompanyLifecyclePolicyV1(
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
      int delistReviewConsecutiveCompleteScans,
      String policyHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.policyVersion = policyVersion;
    this.companyListingMinCompleteScans = companyListingMinCompleteScans;
    this.companyListingMinEconomicFlowProxy = companyListingMinEconomicFlowProxy;
    this.companyListingMinAssetProxy = companyListingMinAssetProxy;
    this.companyListingMinSectorCoverage = companyListingMinSectorCoverage;
    this.independentMarketSplitEnabled = independentMarketSplitEnabled;
    this.independentMarketSplitMinMarketCount = independentMarketSplitMinMarketCount;
    this.independentMarketSplitMinCoverage = independentMarketSplitMinCoverage;
    this.independentMarketSplitMinEconomicFlowProxy = independentMarketSplitMinEconomicFlowProxy;
    this.independentMarketSplitMinAssetProxy = independentMarketSplitMinAssetProxy;
    this.tombstoneConsecutiveCompleteMissingScans = tombstoneConsecutiveCompleteMissingScans;
    this.ownershipResolutionStableScans = ownershipResolutionStableScans;
    this.rebirthConsecutiveCompleteScans = rebirthConsecutiveCompleteScans;
    this.partialHistoryMinValidScans = partialHistoryMinValidScans;
    this.matureHistoryMinValidScans = matureHistoryMinValidScans;
    this.staleAfterGameDays = staleAfterGameDays;
    this.suspensionCoverageThreshold = suspensionCoverageThreshold;
    this.delistReviewCoverageThreshold = delistReviewCoverageThreshold;
    this.delistReviewConsecutiveCompleteScans = delistReviewConsecutiveCompleteScans;
    this.policyHash = policyHash;
  }

  /** 原样映射 Rust 已校验的策略字段与哈希。 */
  public static CompanyLifecyclePolicyV1 fromAuthoritativeFields(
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
      int delistReviewConsecutiveCompleteScans,
      String policyHash) {
    return new CompanyLifecyclePolicyV1(
        schemaVersion,
        canonicalEncodingVersion,
        policyVersion,
        companyListingMinCompleteScans,
        companyListingMinEconomicFlowProxy,
        companyListingMinAssetProxy,
        companyListingMinSectorCoverage,
        independentMarketSplitEnabled,
        independentMarketSplitMinMarketCount,
        independentMarketSplitMinCoverage,
        independentMarketSplitMinEconomicFlowProxy,
        independentMarketSplitMinAssetProxy,
        tombstoneConsecutiveCompleteMissingScans,
        ownershipResolutionStableScans,
        rebirthConsecutiveCompleteScans,
        partialHistoryMinValidScans,
        matureHistoryMinValidScans,
        staleAfterGameDays,
        suspensionCoverageThreshold,
        delistReviewCoverageThreshold,
        delistReviewConsecutiveCompleteScans,
        policyHash);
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

  public RatePpm companyListingMinSectorCoverage() {
    return companyListingMinSectorCoverage;
  }

  public boolean independentMarketSplitEnabled() {
    return independentMarketSplitEnabled;
  }

  public int independentMarketSplitMinMarketCount() {
    return independentMarketSplitMinMarketCount;
  }

  public RatePpm independentMarketSplitMinCoverage() {
    return independentMarketSplitMinCoverage;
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

  public RatePpm suspensionCoverageThreshold() {
    return suspensionCoverageThreshold;
  }

  public RatePpm delistReviewCoverageThreshold() {
    return delistReviewCoverageThreshold;
  }

  public int delistReviewConsecutiveCompleteScans() {
    return delistReviewConsecutiveCompleteScans;
  }

  public String policyHash() {
    return policyHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof CompanyLifecyclePolicyV1
            && policyHash.equals(((CompanyLifecyclePolicyV1) other).policyHash);
  }

  @Override
  public int hashCode() {
    return policyHash.hashCode();
  }

  @SuppressWarnings("checkstyle:ParameterNumber")
  private static SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T candidate(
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
    SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T();
    target.setSchemaVersion(schemaVersion);
    target.setCanonicalEncodingVersion(canonicalEncodingVersion);
    target.setPolicyVersion(Objects.requireNonNull(policyVersion, "policyVersion"));
    target.setCompanyListingMinCompleteScans(companyListingMinCompleteScans);
    target.setCompanyListingMinEconomicFlowProxy(companyListingMinEconomicFlowProxy);
    target.setCompanyListingMinAssetProxy(companyListingMinAssetProxy);
    target.setCompanyListingMinSectorCoveragePpm(
        Objects.requireNonNull(companyListingMinSectorCoverage, "companyListingMinSectorCoverage")
            .ppm());
    target.setIndependentMarketSplitEnabled(independentMarketSplitEnabled);
    target.setIndependentMarketSplitMinMarketCount(independentMarketSplitMinMarketCount);
    target.setIndependentMarketSplitMinCoveragePpm(
        Objects.requireNonNull(
                independentMarketSplitMinCoverage, "independentMarketSplitMinCoverage")
            .ppm());
    target.setIndependentMarketSplitMinEconomicFlowProxy(
        independentMarketSplitMinEconomicFlowProxy);
    target.setIndependentMarketSplitMinAssetProxy(independentMarketSplitMinAssetProxy);
    target.setTombstoneConsecutiveCompleteMissingScans(tombstoneConsecutiveCompleteMissingScans);
    target.setOwnershipResolutionStableScans(ownershipResolutionStableScans);
    target.setRebirthConsecutiveCompleteScans(rebirthConsecutiveCompleteScans);
    target.setPartialHistoryMinValidScans(partialHistoryMinValidScans);
    target.setMatureHistoryMinValidScans(matureHistoryMinValidScans);
    target.setStaleAfterGameDays(staleAfterGameDays);
    target.setSuspensionCoverageThresholdPpm(
        Objects.requireNonNull(suspensionCoverageThreshold, "suspensionCoverageThreshold").ppm());
    target.setDelistReviewCoverageThresholdPpm(
        Objects.requireNonNull(delistReviewCoverageThreshold, "delistReviewCoverageThreshold")
            .ppm());
    target.setDelistReviewConsecutiveCompleteScans(delistReviewConsecutiveCompleteScans);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyLifecyclePolicyV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_LIFECYCLE_POLICY");
    request.setCompanyLifecyclePolicy(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getLifecyclePolicy() == null) {
      throw new IllegalStateException("company lifecycle policy projection is missing");
    }
    return result.getLifecyclePolicy();
  }
}
