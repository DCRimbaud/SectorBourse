// 公司生命周期状态：聚合市场存在性、观察质量、历史成熟度、上市状态和退市审查证据。
// 跨字段规则覆盖计数器、覆盖率、缺失市场、阻塞项、策略哈希和状态哈希；缺失数据不得当作零值。
// 权威映射：fromAuthoritativeFields 保留 Rust wire 的列表顺序、集合顺序和显式 stateHash，不重排或重算。
// 最近修改：2026-12-21。
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 不可变的公司生命周期状态，包含五个独立维度。
 *
 * <p>该对象还携带确定性计数器、覆盖证据、阻塞项和上市 资格证据。它不包含玩家发行、股份、索赔、股息、债务或 游戏/UI 对象。
 */
public final class CompanyLifecycleStateV1 {
  private static final Comparator<CompanyMarketObservationV1> MARKET_OBSERVATION_ORDER =
      Comparator.comparing(CompanyMarketObservationV1::marketId);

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
   * @throws IllegalArgumentException 如果计数器、哈希、金额或集合不变量无效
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
    this.identity = Objects.requireNonNull(identity, "identity");
    this.marketExistence = Objects.requireNonNull(marketExistence, "marketExistence");
    this.observationQuality = Objects.requireNonNull(observationQuality, "observationQuality");
    this.historyMaturity = Objects.requireNonNull(historyMaturity, "historyMaturity");
    this.ownershipReview = Objects.requireNonNull(ownershipReview, "ownershipReview");
    this.instrumentLifecycle = Objects.requireNonNull(instrumentLifecycle, "instrumentLifecycle");
    CompanyContractText.requireNonNegative(lifecycleVersion, "lifecycleVersion");
    CompanyContractText.requireNonNegative(validObservationWindows, "validObservationWindows");
    CompanyContractText.requireNonNegative(
        consecutiveCompletePresentScans, "consecutiveCompletePresentScans");
    CompanyContractText.requireNonNegative(
        consecutiveCompleteMissingScans, "consecutiveCompleteMissingScans");
    CompanyContractText.requireNonNegative(consecutiveRebirthScans, "consecutiveRebirthScans");
    CompanyContractText.requireNonNegative(
        consecutiveOwnershipStableScans, "consecutiveOwnershipStableScans");
    CompanyContractText.requireNonNegative(
        consecutiveBelowDelistScans, "consecutiveBelowDelistScans");
    if (lastValidObservationGameDay < -1L) {
      throw new IllegalArgumentException("lastValidObservationGameDay must be at least -1");
    }
    CompanyContractText.requireNonNegative(economicFlowProxy, "economicFlowProxy");
    CompanyContractText.requireNonNegative(assetProxy, "assetProxy");
    this.listed = listed;
    this.lifecycleVersion = lifecycleVersion;
    this.validObservationWindows = validObservationWindows;
    this.consecutiveCompletePresentScans = consecutiveCompletePresentScans;
    this.consecutiveCompleteMissingScans = consecutiveCompleteMissingScans;
    this.consecutiveRebirthScans = consecutiveRebirthScans;
    this.consecutiveOwnershipStableScans = consecutiveOwnershipStableScans;
    this.consecutiveBelowDelistScans = consecutiveBelowDelistScans;
    this.lastValidObservationGameDay = lastValidObservationGameDay;
    this.lastSourceObservationHash =
        Objects.requireNonNull(lastSourceObservationHash, "lastSourceObservationHash");
    this.ownershipEvidenceHash =
        CompanyContractText.requireSha256(ownershipEvidenceHash, "ownershipEvidenceHash");
    if (lastSourceObservationHash.isPresent()) {
      CompanyContractText.requireSha256(
          lastSourceObservationHash.get(), "lastSourceObservationHash");
    }
    this.marketFingerprintSetHash =
        CompanyContractText.requireSha256(marketFingerprintSetHash, "marketFingerprintSetHash");
    this.coverage = Objects.requireNonNull(coverage, "coverage");
    this.economicFlowProxy = economicFlowProxy;
    this.assetProxy = assetProxy;
    Objects.requireNonNull(coveredMarketIds, "coveredMarketIds");
    if (coveredMarketIds.isEmpty()) {
      throw new IllegalArgumentException("company lifecycle state requires covered markets");
    }
    Set<String> orderedMarkets = new TreeSet<String>();
    for (String marketId : coveredMarketIds) {
      orderedMarkets.add(CompanyContractText.requireIdentifier(marketId, "marketId", 128));
    }
    this.coveredMarketIds = Collections.unmodifiableList(new ArrayList<String>(orderedMarkets));
    Objects.requireNonNull(marketObservations, "marketObservations");
    List<CompanyMarketObservationV1> orderedObservations =
        new ArrayList<CompanyMarketObservationV1>(marketObservations.size());
    Set<String> observedMarketIds = new TreeSet<String>();
    for (CompanyMarketObservationV1 observation : marketObservations) {
      CompanyMarketObservationV1 checked = Objects.requireNonNull(observation, "marketObservation");
      if (!observedMarketIds.add(checked.marketId())) {
        throw new IllegalArgumentException("company lifecycle state has duplicate market evidence");
      }
      orderedObservations.add(checked);
    }
    Collections.sort(orderedObservations, MARKET_OBSERVATION_ORDER);
    if (!observedMarketIds.equals(orderedMarkets)) {
      throw new IllegalArgumentException(
          "company lifecycle covered markets must match market observations");
    }
    this.marketObservations = Collections.unmodifiableList(orderedObservations);
    Objects.requireNonNull(missingMarketIds, "missingMarketIds");
    Set<String> orderedMissingMarkets = new TreeSet<String>();
    for (String marketId : missingMarketIds) {
      orderedMissingMarkets.add(
          CompanyContractText.requireIdentifier(marketId, "missingMarketId", 128));
    }
    if (!orderedMarkets.containsAll(orderedMissingMarkets)) {
      throw new IllegalArgumentException("missing market evidence must be covered");
    }
    this.missingMarketIds = Collections.unmodifiableSet(orderedMissingMarkets);
    Objects.requireNonNull(blockers, "blockers");
    List<CompanyLifecycleBlockerV1> orderedBlockers =
        new ArrayList<CompanyLifecycleBlockerV1>(blockers);
    Collections.sort(
        orderedBlockers,
        new Comparator<CompanyLifecycleBlockerV1>() {
          @Override
          public int compare(CompanyLifecycleBlockerV1 left, CompanyLifecycleBlockerV1 right) {
            return left.name().compareTo(right.name());
          }
        });
    this.blockers =
        Collections.unmodifiableSet(new LinkedHashSet<CompanyLifecycleBlockerV1>(orderedBlockers));
    if (listed && !this.blockers.isEmpty()) {
      throw new IllegalArgumentException("listed company cannot carry lifecycle blockers");
    }
    this.policyHash = CompanyContractText.requireSha256(policyHash, "policyHash");
    this.stateHash = CompanyCanonicalHash.stateHash(this);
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
}
