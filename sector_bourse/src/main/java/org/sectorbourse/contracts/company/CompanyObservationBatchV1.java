// 公司市场观察批次：保留扫描来源、市场指纹、覆盖率和删除证据。
// 正常运行时按规范顺序排序并计算哈希；仅解码旧存档时保留序列化顺序以兼容旧事件引用。
// 权威映射：fromAuthoritativeFields 保留 Rust wire 的持久化观测顺序与显式字段，
// 并维持访问器的规范排序，不重算哈希或重复业务校验。
// 最近修改：2026-12-21。
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 由公司生命周期内核消费的不可变规范化扫描批次。 */
public final class CompanyObservationBatchV1 {
  private static final Comparator<CompanyMarketObservationV1> MARKET_ORDER =
      new Comparator<CompanyMarketObservationV1>() {
        @Override
        public int compare(CompanyMarketObservationV1 left, CompanyMarketObservationV1 right) {
          int marketComparison = left.marketId().compareTo(right.marketId());
          return marketComparison != 0
              ? marketComparison
              : left.marketInstanceId().compareTo(right.marketInstanceId());
        }
      };

  private final String scanId;
  private final String idempotencyKey;
  private final long captureSequence;
  private final long gameDay;
  private final CompanyScanStatus scanStatus;
  private final boolean adapterEnabled;
  private final boolean baselineReady;
  private final long environmentGeneration;
  private final String sourceObservationHash;
  private final List<CompanyMarketObservationV1> observations;
  private final List<CompanyMarketObservationV1> hashObservations;
  private final Set<String> deletionEvidenceMarketIds;

  /**
   * 创建一个完整的规范化观测批次。
   *
   * @param scanId 稳定的扫描标识
   * @param idempotencyKey 稳定的批次幂等键
   * @param captureSequence 非负的当日采集序列
   * @param gameDay 非负的游戏日
   * @param scanStatus 扫描完整性
   * @param adapterEnabled 源适配器是否已启用
   * @param baselineReady 是否已存在首个稳定基线
   * @param environmentGeneration 非负的环境代数
   * @param sourceObservationHash 规范化的原始观测证据哈希
   * @param observations 规范化的市场观测
   * @param deletionEvidenceMarketIds 具有显式删除证据的市场 ID
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、哈希、计数器或市场唯一性校验失败
   */
  public CompanyObservationBatchV1(
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds) {
    this(
        scanId,
        idempotencyKey,
        captureSequence,
        gameDay,
        scanStatus,
        adapterEnabled,
        baselineReady,
        environmentGeneration,
        sourceObservationHash,
        observations,
        deletionEvidenceMarketIds,
        false);
  }

  /**
   * 创建批次，同时可选地保留序列化观测顺序以便哈希 校验。
   *
   * <p>正常运行时构造使用规范排序顺序。存档解码器使用保留的 顺序，以便在规范排序顺序澄清之前写入的批次仍可校验。
   *
   * @param scanId 稳定的扫描标识
   * @param idempotencyKey 稳定的批次幂等键
   * @param captureSequence 非负的当日采集序列
   * @param gameDay 非负的游戏日
   * @param scanStatus 扫描完整性
   * @param adapterEnabled 源适配器是否已启用
   * @param baselineReady 是否已存在首个稳定基线
   * @param environmentGeneration 非负的环境代数
   * @param sourceObservationHash 规范化的原始观测证据哈希
   * @param observations 规范化的市场观测
   * @param deletionEvidenceMarketIds 具有显式删除证据的市场 ID
   * @param preserveInputOrderForHash 所提供的观测顺序是否属于源 哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、哈希、计数器或市场唯一性校验失败
   */
  public CompanyObservationBatchV1(
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds,
      boolean preserveInputOrderForHash) {
    this.scanId = CompanyContractText.requireIdentifier(scanId, "scanId", 128);
    this.idempotencyKey =
        CompanyContractText.requireIdentifier(idempotencyKey, "idempotencyKey", 128);
    CompanyContractText.requireNonNegative(captureSequence, "captureSequence");
    CompanyContractText.requireNonNegative(gameDay, "gameDay");
    CompanyContractText.requireNonNegative(environmentGeneration, "environmentGeneration");
    this.captureSequence = captureSequence;
    this.gameDay = gameDay;
    this.scanStatus = Objects.requireNonNull(scanStatus, "scanStatus");
    this.adapterEnabled = adapterEnabled;
    this.baselineReady = baselineReady;
    this.environmentGeneration = environmentGeneration;
    this.sourceObservationHash =
        CompanyContractText.requireSha256(sourceObservationHash, "sourceObservationHash");
    Objects.requireNonNull(observations, "observations");
    List<CompanyMarketObservationV1> copied =
        new ArrayList<CompanyMarketObservationV1>(observations.size());
    Set<String> marketInstanceIds = new HashSet<String>();
    for (CompanyMarketObservationV1 observation : observations) {
      CompanyMarketObservationV1 checked = Objects.requireNonNull(observation, "observation");
      if (!marketInstanceIds.add(checked.marketInstanceId())) {
        throw new IllegalArgumentException(
            "company observation batch has duplicate market instance IDs");
      }
      copied.add(checked);
    }
    // SXB-RISK：仅解码批次保留序列化顺序，因为较旧的存档早于
    // 市场实例次级排序。正常运行时批次使用规范排序顺序。
    this.hashObservations =
        preserveInputOrderForHash
            ? Collections.unmodifiableList(new ArrayList<CompanyMarketObservationV1>(copied))
            : null;
    Collections.sort(copied, MARKET_ORDER);
    this.observations = Collections.unmodifiableList(copied);
    Objects.requireNonNull(deletionEvidenceMarketIds, "deletionEvidenceMarketIds");
    Set<String> deletionIds = new TreeSet<String>();
    for (String marketId : deletionEvidenceMarketIds) {
      deletionIds.add(CompanyContractText.requireIdentifier(marketId, "deletionMarketId", 128));
    }
    this.deletionEvidenceMarketIds = Collections.unmodifiableSet(deletionIds);
  }

  private CompanyObservationBatchV1(
      boolean authoritativeWireMarker,
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds) {
    this.scanId = scanId;
    this.idempotencyKey = idempotencyKey;
    this.captureSequence = captureSequence;
    this.gameDay = gameDay;
    this.scanStatus = scanStatus;
    this.adapterEnabled = adapterEnabled;
    this.baselineReady = baselineReady;
    this.environmentGeneration = environmentGeneration;
    this.sourceObservationHash = sourceObservationHash;
    this.hashObservations =
        Collections.unmodifiableList(new ArrayList<CompanyMarketObservationV1>(observations));
    List<CompanyMarketObservationV1> canonical =
        new ArrayList<CompanyMarketObservationV1>(observations);
    Collections.sort(canonical, MARKET_ORDER);
    this.observations = Collections.unmodifiableList(canonical);
    this.deletionEvidenceMarketIds =
        Collections.unmodifiableSet(new LinkedHashSet<String>(deletionEvidenceMarketIds));
  }

  /**
   * 按 Rust 权威 wire 原样重建观察批次。
   *
   * <p>本工厂把观测和删除证据的输入顺序保留为哈希与持久化源顺序，同时维持 {@code observations()} 的规范排序访问；不校验哈希、幂等性或业务闭包。
   */
  public static CompanyObservationBatchV1 fromAuthoritativeFields(
      String scanId,
      String idempotencyKey,
      long captureSequence,
      long gameDay,
      CompanyScanStatus scanStatus,
      boolean adapterEnabled,
      boolean baselineReady,
      long environmentGeneration,
      String sourceObservationHash,
      List<CompanyMarketObservationV1> observations,
      Set<String> deletionEvidenceMarketIds) {
    return new CompanyObservationBatchV1(
        true,
        scanId,
        idempotencyKey,
        captureSequence,
        gameDay,
        scanStatus,
        adapterEnabled,
        baselineReady,
        environmentGeneration,
        sourceObservationHash,
        observations,
        deletionEvidenceMarketIds);
  }

  /**
   * 返回稳定的扫描标识。
   *
   * @return 稳定的扫描标识
   */
  public String scanId() {
    return scanId;
  }

  /**
   * 返回稳定的批次幂等键。
   *
   * @return 稳定的批次幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回当日采集序列。
   *
   * @return 当日采集序列
   */
  public long captureSequence() {
    return captureSequence;
  }

  /**
   * 返回游戏日。
   *
   * @return 游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回扫描完整性。
   *
   * @return 扫描完整性
   */
  public CompanyScanStatus scanStatus() {
    return scanStatus;
  }

  /**
   * 返回源适配器是否已启用。
   *
   * @return 源适配器是否已启用
   */
  public boolean adapterEnabled() {
    return adapterEnabled;
  }

  /**
   * 返回是否已存在稳定基线。
   *
   * @return 是否已存在稳定基线
   */
  public boolean baselineReady() {
    return baselineReady;
  }

  /**
   * 返回环境代数。
   *
   * @return 环境代数
   */
  public long environmentGeneration() {
    return environmentGeneration;
  }

  /**
   * 返回规范化的原始观测证据哈希。
   *
   * @return 规范化的原始观测证据哈希
   */
  public String sourceObservationHash() {
    return sourceObservationHash;
  }

  /**
   * 返回按市场标识排序的不可变观测。
   *
   * @return 按市场标识排序的不可变观测
   */
  public List<CompanyMarketObservationV1> observations() {
    return Collections.unmodifiableList(new ArrayList<CompanyMarketObservationV1>(observations));
  }

  /**
   * 返回要持久化的观测顺序，同时保持旧版批次哈希兼容性。
   *
   * <p>运行时批次返回规范排序顺序。仅解码的旧版批次返回其 序列化源顺序，以便成功加载后可再次写入而不改变其存储的 批次哈希。
   *
   * @return 用于哈希和规范持久化的不可变源顺序
   */
  public List<CompanyMarketObservationV1> sourceObservationsForPersistence() {
    return Collections.unmodifiableList(
        new ArrayList<CompanyMarketObservationV1>(rawHashObservations()));
  }

  List<CompanyMarketObservationV1> rawHashObservations() {
    return hashObservations == null ? observations : hashObservations;
  }

  /**
   * 返回不可变的删除证据市场 ID。
   *
   * @return 不可变的删除证据市场 ID
   */
  public Set<String> deletionEvidenceMarketIds() {
    return Collections.unmodifiableSet(new TreeSet<String>(deletionEvidenceMarketIds));
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyObservationBatchV1)) {
      return false;
    }
    CompanyObservationBatchV1 that = (CompanyObservationBatchV1) other;
    return captureSequence == that.captureSequence
        && gameDay == that.gameDay
        && adapterEnabled == that.adapterEnabled
        && baselineReady == that.baselineReady
        && environmentGeneration == that.environmentGeneration
        && scanId.equals(that.scanId)
        && idempotencyKey.equals(that.idempotencyKey)
        && scanStatus == that.scanStatus
        && sourceObservationHash.equals(that.sourceObservationHash)
        && observations.equals(that.observations)
        && deletionEvidenceMarketIds.equals(that.deletionEvidenceMarketIds);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        scanId,
        idempotencyKey,
        captureSequence,
        gameDay,
        scanStatus,
        adapterEnabled,
        baselineReady,
        environmentGeneration,
        sourceObservationHash,
        observations,
        deletionEvidenceMarketIds);
  }
}
