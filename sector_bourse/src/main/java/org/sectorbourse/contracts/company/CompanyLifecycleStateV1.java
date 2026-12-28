// 公司生命周期状态不可变 DTO。
// 跨字段规则、列表顺序、阻塞项与 stateHash 由 Rust ABI155 单源校验和计算，Java 只映射权威字段。
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/**
 * 不可变的公司生命周期状态，包含五个独立维度。
 *
 * <p>该对象还携带确定性计数器、覆盖证据、阻塞项和上市 资格证据。它不包含玩家发行、股份、索赔、股息、债务或 游戏/UI 对象。
 */
public final class CompanyLifecycleStateV1 {
  private final CompanyIdentityV1 identity;
  private final MarketExistence marketExistence;
  private final ObservationQuality observationQuality;
  private final HistoryMaturity historyMaturity;
  private final OwnershipReview ownershipReview;
  private final InstrumentLifecycle instrumentLifecycle;
  private final boolean listed;
  private final long lifecycleVersion;
  private final int validObservationWindows;
  private final int consecutiveCompletePresentScans;
  private final int consecutiveCompleteMissingScans;
  private final int consecutiveRebirthScans;
  private final int consecutiveOwnershipStableScans;
  private final int consecutiveBelowDelistScans;
  private final long lastValidObservationGameDay;
  private final Optional<String> lastSourceObservationHash;
  private final String marketFingerprintSetHash;
  private final String ownershipEvidenceHash;
  private final RatePpm coverage;
  private final long economicFlowProxy;
  private final long assetProxy;
  private final long mobileEconomicFlowProxy;
  private final long mobileAssetProxy;
  private final List<String> coveredMarketIds;
  private final List<CompanyMarketObservationV1> marketObservations;
  private final Set<String> missingMarketIds;
  private final Set<CompanyLifecycleBlockerV1> blockers;
  private final String policyHash;
  private final String stateHash;

  /**
   * 创建一个完整的生命周期状态。
   *
   * @param identity 稳定的公司标识
   * @param marketExistence 市场存在维度
   * @param observationQuality 观察质量维度
   * @param historyMaturity 历史成熟度维度
   * @param ownershipReview 所有权审查维度
   * @param instrumentLifecycle 工具生命周期维度
   * @param listed 该证券当前是否上市
   * @param lifecycleVersion 非负单调生命周期版本
   * @param validObservationWindows 非负有效观察计数
   * @param consecutiveCompletePresentScans 非负完整存在计数
   * @param consecutiveCompleteMissingScans 非负完整缺失计数
   * @param consecutiveRebirthScans 非负完整重生计数
   * @param consecutiveOwnershipStableScans 非负所有权稳定计数
   * @param consecutiveBelowDelistScans 非负低于阈值计数
   * @param lastValidObservationGameDay 最后一个有效游戏日，或在首个样本之前为 {@code -1}
   * @param lastSourceObservationHash 可选的最后一个有效来源哈希
   * @param marketFingerprintSetHash 规范化的已覆盖市场指纹集哈希
   * @param ownershipEvidenceHash 规范化的所有权证据哈希
   * @param coverage 聚合的单位区间覆盖率
   * @param economicFlowProxy 聚合的非负流量代理
   * @param assetProxy 聚合的非负资产代理
   * @param coveredMarketIds 已覆盖的市场标识
   * @param marketObservations 每个已覆盖市场的最后规范化观察
   * @param missingMarketIds 最近一次完整扫描中缺失的已覆盖市场
   * @param blockers 稳定的阻塞原因
   * @param policyHash 生命周期策略哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   */
  public CompanyLifecycleStateV1(
      CompanyIdentityV1 identity,
      MarketExistence marketExistence,
      ObservationQuality observationQuality,
      HistoryMaturity historyMaturity,
      OwnershipReview ownershipReview,
      InstrumentLifecycle instrumentLifecycle,
      boolean listed,
      long lifecycleVersion,
      int validObservationWindows,
      int consecutiveCompletePresentScans,
      int consecutiveCompleteMissingScans,
      int consecutiveRebirthScans,
      int consecutiveOwnershipStableScans,
      int consecutiveBelowDelistScans,
      long lastValidObservationGameDay,
      Optional<String> lastSourceObservationHash,
      String marketFingerprintSetHash,
      String ownershipEvidenceHash,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      List<String> coveredMarketIds,
      List<CompanyMarketObservationV1> marketObservations,
      Set<String> missingMarketIds,
      Set<CompanyLifecycleBlockerV1> blockers,
      String policyHash) {
    this(
        project(
            candidate(
                identity,
                marketExistence,
                observationQuality,
                historyMaturity,
                ownershipReview,
                instrumentLifecycle,
                listed,
                lifecycleVersion,
                validObservationWindows,
                consecutiveCompletePresentScans,
                consecutiveCompleteMissingScans,
                consecutiveRebirthScans,
                consecutiveOwnershipStableScans,
                consecutiveBelowDelistScans,
                lastValidObservationGameDay,
                lastSourceObservationHash,
                marketFingerprintSetHash,
                ownershipEvidenceHash,
                coverage,
                economicFlowProxy,
                assetProxy,
                coveredMarketIds,
                marketObservations,
                missingMarketIds,
                blockers,
                policyHash)));
  }

  private CompanyLifecycleStateV1(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T source) {
    this(
        identityFromWire(source.getIdentity()),
        MarketExistence.valueOf(source.getMarketExistence()),
        ObservationQuality.valueOf(source.getObservationQuality()),
        HistoryMaturity.valueOf(source.getHistoryMaturity()),
        OwnershipReview.valueOf(source.getOwnershipReview()),
        InstrumentLifecycle.valueOf(source.getInstrumentLifecycle()),
        source.getListed(),
        source.getLifecycleVersion(),
        Math.toIntExact(source.getValidObservationWindows()),
        Math.toIntExact(source.getConsecutiveCompletePresentScans()),
        Math.toIntExact(source.getConsecutiveCompleteMissingScans()),
        Math.toIntExact(source.getConsecutiveRebirthScans()),
        Math.toIntExact(source.getConsecutiveOwnershipStableScans()),
        Math.toIntExact(source.getConsecutiveBelowDelistScans()),
        source.getLastValidObservationGameDay(),
        Optional.ofNullable(source.getLastSourceObservationHash()),
        source.getMarketFingerprintSetHash(),
        source.getOwnershipEvidenceHash(),
        RatePpm.fromAuthoritativePpm(source.getCoveragePpm()),
        source.getEconomicFlowProxy(),
        source.getAssetProxy(),
        source.getMobileEconomicFlowProxy(),
        source.getMobileAssetProxy(),
        stringList(source.getCoveredMarketIds(), "coveredMarketIds"),
        observationList(source.getMarketObservations()),
        new LinkedHashSet<String>(stringList(source.getMissingMarketIds(), "missingMarketIds")),
        blockerSet(source.getBlockers()),
        source.getPolicyHash(),
        source.getStateHash());
  }

  private CompanyLifecycleStateV1(
      CompanyIdentityV1 identity,
      MarketExistence marketExistence,
      ObservationQuality observationQuality,
      HistoryMaturity historyMaturity,
      OwnershipReview ownershipReview,
      InstrumentLifecycle instrumentLifecycle,
      boolean listed,
      long lifecycleVersion,
      int validObservationWindows,
      int consecutiveCompletePresentScans,
      int consecutiveCompleteMissingScans,
      int consecutiveRebirthScans,
      int consecutiveOwnershipStableScans,
      int consecutiveBelowDelistScans,
      long lastValidObservationGameDay,
      Optional<String> lastSourceObservationHash,
      String marketFingerprintSetHash,
      String ownershipEvidenceHash,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      long mobileEconomicFlowProxy,
      long mobileAssetProxy,
      List<String> coveredMarketIds,
      List<CompanyMarketObservationV1> marketObservations,
      Set<String> missingMarketIds,
      Set<CompanyLifecycleBlockerV1> blockers,
      String policyHash,
      String stateHash) {
    this.identity = identity;
    this.marketExistence = marketExistence;
    this.observationQuality = observationQuality;
    this.historyMaturity = historyMaturity;
    this.ownershipReview = ownershipReview;
    this.instrumentLifecycle = instrumentLifecycle;
    this.listed = listed;
    this.lifecycleVersion = lifecycleVersion;
    this.validObservationWindows = validObservationWindows;
    this.consecutiveCompletePresentScans = consecutiveCompletePresentScans;
    this.consecutiveCompleteMissingScans = consecutiveCompleteMissingScans;
    this.consecutiveRebirthScans = consecutiveRebirthScans;
    this.consecutiveOwnershipStableScans = consecutiveOwnershipStableScans;
    this.consecutiveBelowDelistScans = consecutiveBelowDelistScans;
    this.lastValidObservationGameDay = lastValidObservationGameDay;
    this.lastSourceObservationHash = lastSourceObservationHash;
    this.marketFingerprintSetHash = marketFingerprintSetHash;
    this.ownershipEvidenceHash = ownershipEvidenceHash;
    this.coverage = coverage;
    this.economicFlowProxy = economicFlowProxy;
    this.assetProxy = assetProxy;
    this.mobileEconomicFlowProxy = mobileEconomicFlowProxy;
    this.mobileAssetProxy = mobileAssetProxy;
    this.coveredMarketIds = Collections.unmodifiableList(new ArrayList<String>(coveredMarketIds));
    this.marketObservations =
        Collections.unmodifiableList(new ArrayList<CompanyMarketObservationV1>(marketObservations));
    this.missingMarketIds =
        Collections.unmodifiableSet(new LinkedHashSet<String>(missingMarketIds));
    this.blockers =
        Collections.unmodifiableSet(new LinkedHashSet<CompanyLifecycleBlockerV1>(blockers));
    this.policyHash = policyHash;
    this.stateHash = stateHash;
  }

  /**
   * 按 Rust 权威 wire 原样重建生命周期状态。
   *
   * <p>本工厂保留输入列表与集合顺序、原样使用 stateHash，不排序、不重算哈希、不重复业务闭包校验。
   */
  public static CompanyLifecycleStateV1 fromAuthoritativeFields(
      CompanyIdentityV1 identity,
      MarketExistence marketExistence,
      ObservationQuality observationQuality,
      HistoryMaturity historyMaturity,
      OwnershipReview ownershipReview,
      InstrumentLifecycle instrumentLifecycle,
      boolean listed,
      long lifecycleVersion,
      int validObservationWindows,
      int consecutiveCompletePresentScans,
      int consecutiveCompleteMissingScans,
      int consecutiveRebirthScans,
      int consecutiveOwnershipStableScans,
      int consecutiveBelowDelistScans,
      long lastValidObservationGameDay,
      Optional<String> lastSourceObservationHash,
      String marketFingerprintSetHash,
      String ownershipEvidenceHash,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      List<String> coveredMarketIds,
      List<CompanyMarketObservationV1> marketObservations,
      Set<String> missingMarketIds,
      Set<CompanyLifecycleBlockerV1> blockers,
      String policyHash,
      String stateHash) {
    return new CompanyLifecycleStateV1(
        identity,
        marketExistence,
        observationQuality,
        historyMaturity,
        ownershipReview,
        instrumentLifecycle,
        listed,
        lifecycleVersion,
        validObservationWindows,
        consecutiveCompletePresentScans,
        consecutiveCompleteMissingScans,
        consecutiveRebirthScans,
        consecutiveOwnershipStableScans,
        consecutiveBelowDelistScans,
        lastValidObservationGameDay,
        lastSourceObservationHash,
        marketFingerprintSetHash,
        ownershipEvidenceHash,
        coverage,
        economicFlowProxy,
        assetProxy,
        0L,
        0L,
        coveredMarketIds,
        marketObservations,
        missingMarketIds,
        blockers,
        policyHash,
        stateHash);
  }

  /** 按 Rust 权威 wire 原样重建带移动经营贡献的生命周期状态。 */
  public static CompanyLifecycleStateV1 fromAuthoritativeFieldsWithMobile(
      CompanyIdentityV1 identity,
      MarketExistence marketExistence,
      ObservationQuality observationQuality,
      HistoryMaturity historyMaturity,
      OwnershipReview ownershipReview,
      InstrumentLifecycle instrumentLifecycle,
      boolean listed,
      long lifecycleVersion,
      int validObservationWindows,
      int consecutiveCompletePresentScans,
      int consecutiveCompleteMissingScans,
      int consecutiveRebirthScans,
      int consecutiveOwnershipStableScans,
      int consecutiveBelowDelistScans,
      long lastValidObservationGameDay,
      Optional<String> lastSourceObservationHash,
      String marketFingerprintSetHash,
      String ownershipEvidenceHash,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      long mobileEconomicFlowProxy,
      long mobileAssetProxy,
      List<String> coveredMarketIds,
      List<CompanyMarketObservationV1> marketObservations,
      Set<String> missingMarketIds,
      Set<CompanyLifecycleBlockerV1> blockers,
      String policyHash,
      String stateHash) {
    return new CompanyLifecycleStateV1(
        identity,
        marketExistence,
        observationQuality,
        historyMaturity,
        ownershipReview,
        instrumentLifecycle,
        listed,
        lifecycleVersion,
        validObservationWindows,
        consecutiveCompletePresentScans,
        consecutiveCompleteMissingScans,
        consecutiveRebirthScans,
        consecutiveOwnershipStableScans,
        consecutiveBelowDelistScans,
        lastValidObservationGameDay,
        lastSourceObservationHash,
        marketFingerprintSetHash,
        ownershipEvidenceHash,
        coverage,
        economicFlowProxy,
        assetProxy,
        mobileEconomicFlowProxy,
        mobileAssetProxy,
        coveredMarketIds,
        marketObservations,
        missingMarketIds,
        blockers,
        policyHash,
        stateHash);
  }

  /**
   * 返回稳定的公司标识。
   *
   * @return 稳定的公司标识
   */
  public CompanyIdentityV1 identity() {
    return identity;
  }

  /**
   * 返回市场存在维度。
   *
   * @return 市场存在维度
   */
  public MarketExistence marketExistence() {
    return marketExistence;
  }

  /**
   * 返回观察质量维度。
   *
   * @return 观察质量维度
   */
  public ObservationQuality observationQuality() {
    return observationQuality;
  }

  /**
   * 返回历史成熟度维度。
   *
   * @return 历史成熟度维度
   */
  public HistoryMaturity historyMaturity() {
    return historyMaturity;
  }

  /**
   * 返回所有权审查维度。
   *
   * @return 所有权审查维度
   */
  public OwnershipReview ownershipReview() {
    return ownershipReview;
  }

  /**
   * 返回工具生命周期维度。
   *
   * @return 工具生命周期维度
   */
  public InstrumentLifecycle instrumentLifecycle() {
    return instrumentLifecycle;
  }

  /**
   * 返回该证券当前是否上市。
   *
   * @return 该证券当前是否上市
   */
  public boolean listed() {
    return listed;
  }

  /**
   * 返回单调生命周期版本。
   *
   * @return 单调生命周期版本
   */
  public long lifecycleVersion() {
    return lifecycleVersion;
  }

  /**
   * 返回有效观察窗口计数。
   *
   * @return 有效观察窗口计数
   */
  public int validObservationWindows() {
    return validObservationWindows;
  }

  /**
   * 返回连续完整存在扫描次数。
   *
   * @return 连续完整存在扫描次数
   */
  public int consecutiveCompletePresentScans() {
    return consecutiveCompletePresentScans;
  }

  /**
   * 返回连续完整缺失扫描次数。
   *
   * @return 连续完整缺失扫描次数
   */
  public int consecutiveCompleteMissingScans() {
    return consecutiveCompleteMissingScans;
  }

  /**
   * 返回连续完整重生扫描次数。
   *
   * @return 连续完整重生扫描次数
   */
  public int consecutiveRebirthScans() {
    return consecutiveRebirthScans;
  }

  /**
   * 返回连续所有权稳定扫描次数。
   *
   * @return 连续所有权稳定扫描次数
   */
  public int consecutiveOwnershipStableScans() {
    return consecutiveOwnershipStableScans;
  }

  /**
   * 返回连续低于退市阈值扫描次数。
   *
   * @return 连续低于退市阈值扫描次数
   */
  public int consecutiveBelowDelistScans() {
    return consecutiveBelowDelistScans;
  }

  /**
   * 返回最后一个有效观察游戏日，或 {@code -1}。
   *
   * @return 最后一个有效观察游戏日，或 {@code -1}
   */
  public long lastValidObservationGameDay() {
    return lastValidObservationGameDay;
  }

  /**
   * 返回可选的最后一个有效来源观察哈希。
   *
   * @return 可选的最后一个有效来源观察哈希
   */
  public Optional<String> lastSourceObservationHash() {
    return lastSourceObservationHash;
  }

  /**
   * 返回已覆盖市场指纹集哈希。
   *
   * @return 已覆盖市场指纹集哈希
   */
  public String marketFingerprintSetHash() {
    return marketFingerprintSetHash;
  }

  /**
   * 返回规范化的所有权证据哈希。
   *
   * @return 规范化的所有权证据哈希
   */
  public String ownershipEvidenceHash() {
    return ownershipEvidenceHash;
  }

  /**
   * 返回聚合的单位区间覆盖率。
   *
   * @return 聚合的单位区间覆盖率
   */
  public RatePpm coverage() {
    return coverage;
  }

  /**
   * 返回聚合的经济流量代理。
   *
   * @return 聚合的经济流量代理
   */
  public long economicFlowProxy() {
    return economicFlowProxy;
  }

  /**
   * 返回聚合的资产代理。
   *
   * @return 聚合的资产代理
   */
  public long assetProxy() {
    return assetProxy;
  }

  /** 返回总额中由平滑移动经营贡献的经济流量。 */
  public long mobileEconomicFlowProxy() {
    return mobileEconomicFlowProxy;
  }

  /** 返回总额中由平滑移动经营贡献的资产代理。 */
  public long mobileAssetProxy() {
    return mobileAssetProxy;
  }

  /**
   * 返回不可变的有序已覆盖市场标识。
   *
   * @return 不可变的有序已覆盖市场标识
   */
  public List<String> coveredMarketIds() {
    return Collections.unmodifiableList(new ArrayList<String>(coveredMarketIds));
  }

  /**
   * 返回按市场标识排序的不可变最后规范化观察。
   *
   * @return 不可变的最后规范化观察
   */
  public List<CompanyMarketObservationV1> marketObservations() {
    return Collections.unmodifiableList(
        new ArrayList<CompanyMarketObservationV1>(marketObservations));
  }

  /**
   * 返回最近一次完整扫描中缺失的已覆盖市场。
   *
   * @return 不可变的缺失市场标识
   */
  public Set<String> missingMarketIds() {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(missingMarketIds));
  }

  /**
   * 返回不可变的稳定阻塞项。
   *
   * @return 不可变的稳定阻塞项
   */
  public Set<CompanyLifecycleBlockerV1> blockers() {
    return Collections.unmodifiableSet(new LinkedHashSet<CompanyLifecycleBlockerV1>(blockers));
  }

  /**
   * 返回生命周期策略哈希。
   *
   * @return 生命周期策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回规范化的完整状态哈希。
   *
   * @return 规范化的完整状态哈希
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyLifecycleStateV1)) {
      return false;
    }
    CompanyLifecycleStateV1 that = (CompanyLifecycleStateV1) other;
    return stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }

  static SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T encodeWire(
      CompanyLifecycleStateV1 value) {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T target =
        candidate(
            value.identity(),
            value.marketExistence(),
            value.observationQuality(),
            value.historyMaturity(),
            value.ownershipReview(),
            value.instrumentLifecycle(),
            value.listed(),
            value.lifecycleVersion(),
            value.validObservationWindows(),
            value.consecutiveCompletePresentScans(),
            value.consecutiveCompleteMissingScans(),
            value.consecutiveRebirthScans(),
            value.consecutiveOwnershipStableScans(),
            value.consecutiveBelowDelistScans(),
            value.lastValidObservationGameDay(),
            value.lastSourceObservationHash(),
            value.marketFingerprintSetHash(),
            value.ownershipEvidenceHash(),
            value.coverage(),
            value.economicFlowProxy(),
            value.assetProxy(),
            value.coveredMarketIds(),
            value.marketObservations(),
            value.missingMarketIds(),
            value.blockers(),
            value.policyHash());
    target.setMobileEconomicFlowProxy(value.mobileEconomicFlowProxy());
    target.setMobileAssetProxy(value.mobileAssetProxy());
    return target;
  }

  static CompanyLifecycleStateV1 fromWire(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T source) {
    return new CompanyLifecycleStateV1(source);
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T candidate(
      CompanyIdentityV1 identity,
      MarketExistence marketExistence,
      ObservationQuality observationQuality,
      HistoryMaturity historyMaturity,
      OwnershipReview ownershipReview,
      InstrumentLifecycle instrumentLifecycle,
      boolean listed,
      long lifecycleVersion,
      int validObservationWindows,
      int consecutiveCompletePresentScans,
      int consecutiveCompleteMissingScans,
      int consecutiveRebirthScans,
      int consecutiveOwnershipStableScans,
      int consecutiveBelowDelistScans,
      long lastValidObservationGameDay,
      Optional<String> lastSourceObservationHash,
      String marketFingerprintSetHash,
      String ownershipEvidenceHash,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      List<String> coveredMarketIds,
      List<CompanyMarketObservationV1> marketObservations,
      Set<String> missingMarketIds,
      Set<CompanyLifecycleBlockerV1> blockers,
      String policyHash) {
    SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T();
    target.setIdentity(encodeIdentity(identity));
    target.setMarketExistence(marketExistence.name());
    target.setObservationQuality(observationQuality.name());
    target.setHistoryMaturity(historyMaturity.name());
    target.setOwnershipReview(ownershipReview.name());
    target.setInstrumentLifecycle(instrumentLifecycle.name());
    target.setListed(listed);
    target.setLifecycleVersion(lifecycleVersion);
    target.setValidObservationWindows(validObservationWindows);
    target.setConsecutiveCompletePresentScans(consecutiveCompletePresentScans);
    target.setConsecutiveCompleteMissingScans(consecutiveCompleteMissingScans);
    target.setConsecutiveRebirthScans(consecutiveRebirthScans);
    target.setConsecutiveOwnershipStableScans(consecutiveOwnershipStableScans);
    target.setConsecutiveBelowDelistScans(consecutiveBelowDelistScans);
    target.setLastValidObservationGameDay(lastValidObservationGameDay);
    target.setLastSourceObservationHash(
        Objects.requireNonNull(lastSourceObservationHash, "lastSourceObservationHash")
            .orElse(null));
    target.setMarketFingerprintSetHash(
        Objects.requireNonNull(marketFingerprintSetHash, "marketFingerprintSetHash"));
    target.setOwnershipEvidenceHash(
        Objects.requireNonNull(ownershipEvidenceHash, "ownershipEvidenceHash"));
    target.setCoveragePpm(Objects.requireNonNull(coverage, "coverage").ppm());
    target.setEconomicFlowProxy(economicFlowProxy);
    target.setAssetProxy(assetProxy);
    target.setMobileEconomicFlowProxy(0L);
    target.setMobileAssetProxy(0L);
    target.setCoveredMarketIds(
        Objects.requireNonNull(coveredMarketIds, "coveredMarketIds").toArray(new String[0]));
    SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T[] encodedObservations =
        new SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T
            [marketObservations.size()];
    for (int index = 0; index < encodedObservations.length; index++) {
      encodedObservations[index] =
          encodeObservation(
              Objects.requireNonNull(marketObservations.get(index), "marketObservation"));
    }
    target.setMarketObservations(encodedObservations);
    target.setMissingMarketIds(
        Objects.requireNonNull(missingMarketIds, "missingMarketIds").toArray(new String[0]));
    CompanyLifecycleBlockerV1[] encodedBlockers =
        Objects.requireNonNull(blockers, "blockers").toArray(new CompanyLifecycleBlockerV1[0]);
    String[] blockerNames = new String[encodedBlockers.length];
    for (int index = 0; index < encodedBlockers.length; index++) {
      blockerNames[index] = encodedBlockers[index].name();
    }
    target.setBlockers(blockerNames);
    target.setPolicyHash(Objects.requireNonNull(policyHash, "policyHash"));
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyLifecycleStateV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_LIFECYCLE_STATE");
    request.setCompanyLifecycleState(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getLifecycleState() == null) {
      throw new IllegalStateException("company lifecycle state projection is missing");
    }
    return result.getLifecycleState();
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T encodeIdentity(
      CompanyIdentityV1 identity) {
    SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T();
    target.setCompanyId(identity.companyId());
    target.setAggregationKind(identity.aggregationKind().name());
    target.setFactionId(identity.factionId());
    target.setNormalizedSector(identity.normalizedSector());
    target.setIndependentMarketId(identity.independentMarketId().orElse(null));
    target.setGeneration(identity.generation());
    target.setDisplayNameKey(identity.displayNameKey());
    identity
        .catalogOrigin()
        .ifPresent(
            origin -> {
              sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T wire =
                  new sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T();
              wire.setSourceModId(origin.sourceModId());
              wire.setFactionId(origin.factionId());
              wire.setCategoryId(origin.categoryId());
              wire.setProfileId(origin.profileId());
              target.setCatalogOrigin(wire);
            });
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T
      encodeObservation(CompanyMarketObservationV1 source) {
    SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T();
    target.setMarketId(source.marketId());
    target.setMarketInstanceId(source.marketInstanceId());
    target.setMarketFingerprintHash(source.marketFingerprintHash());
    target.setOwnerFactionId(source.ownerFactionId().orElse(null));
    target.setOwnership(source.ownership().name());
    target.setVisibility(source.visibility().name());
    target.setNormalizedSector(source.normalizedSector());
    target.setSectorClassified(source.sectorClassified());
    target.setCoveragePpm(source.coverage().ppm());
    target.setEconomicFlowProxy(source.economicFlowProxy());
    target.setAssetProxy(source.assetProxy());
    target.setReadable(source.readable());
    target.setActiveEconomy(source.activeEconomy());
    target.setMarketGeneration(source.marketGeneration());
    target.setReplacementEvidence(source.replacementEvidence());
    return target;
  }

  private static CompanyIdentityV1 identityFromWire(
      SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T source) {
    if (source == null) {
      throw new IllegalStateException("company lifecycle state identity is missing");
    }
    sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T origin =
        source.getCatalogOrigin();
    Optional<CompanyCatalogOriginV1> catalogOrigin =
        origin == null
            ? Optional.<CompanyCatalogOriginV1>empty()
            : Optional.of(
                CompanyCatalogOriginV1.fromAuthoritativeFields(
                    origin.getSourceModId(),
                    origin.getFactionId(),
                    origin.getCategoryId(),
                    origin.getProfileId()));
    return CompanyIdentityV1.fromAuthoritativeFields(
        source.getCompanyId(),
        CompanyAggregationKindV1.valueOf(source.getAggregationKind()),
        source.getFactionId(),
        source.getNormalizedSector(),
        Optional.ofNullable(source.getIndependentMarketId()),
        source.getGeneration(),
        source.getDisplayNameKey(),
        catalogOrigin);
  }

  private static List<CompanyMarketObservationV1> observationList(
      SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T[] source) {
    if (source == null) {
      throw new IllegalStateException("marketObservations is missing");
    }
    List<CompanyMarketObservationV1> output =
        new ArrayList<CompanyMarketObservationV1>(source.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T item : source) {
      if (item == null) {
        throw new IllegalStateException("marketObservation is missing");
      }
      output.add(
          CompanyMarketObservationV1.fromAuthoritativeFields(
              item.getMarketId(),
              item.getMarketInstanceId(),
              item.getMarketFingerprintHash(),
              Optional.ofNullable(item.getOwnerFactionId()),
              CompanyMarketOwnership.valueOf(item.getOwnership()),
              CompanyMarketVisibility.valueOf(item.getVisibility()),
              item.getNormalizedSector(),
              item.getSectorClassified(),
              RatePpm.fromAuthoritativePpm(item.getCoveragePpm()),
              item.getEconomicFlowProxy(),
              item.getAssetProxy(),
              item.getReadable(),
              item.getActiveEconomy(),
              item.getMarketGeneration(),
              item.getReplacementEvidence()));
    }
    return output;
  }

  private static List<String> stringList(String[] source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is missing");
    }
    List<String> output = new ArrayList<String>(source.length);
    for (String value : source) {
      output.add(Objects.requireNonNull(value, label + " item"));
    }
    return output;
  }

  private static Set<CompanyLifecycleBlockerV1> blockerSet(String[] source) {
    if (source == null) {
      throw new IllegalStateException("blockers is missing");
    }
    Set<CompanyLifecycleBlockerV1> output = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    for (String value : source) {
      output.add(CompanyLifecycleBlockerV1.valueOf(value));
    }
    return output;
  }
}
