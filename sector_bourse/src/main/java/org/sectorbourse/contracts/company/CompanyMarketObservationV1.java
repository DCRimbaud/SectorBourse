// 供公司生命周期内核消费的单市场不可变规范化观测，携带市场标识、指纹哈希、所有权、可见性、扇区、覆盖率与经济/资产代理值。
// 不变量：标识与扇区经长度校验，指纹哈希必须为 SHA-256 格式，代理值与市场代数非负；NPC 所有权必须提供所有者派系标识，否则构造失败。
// equals/hashCode 覆盖全部十五个字段，观测值相等即视为同一证据，可安全用于幂等比较与哈希派生。
// eligibleForDefaultNpcAggregation 定义默认聚合准入：NPC 所有、可见、可读且经济活跃，四条件缺一不可。
// 权威映射：fromAuthoritativeFields 原样保留 Rust 已校验字段，不重复标识、范围或所有权校验。
// 最近修改：2026-12-21。

package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.RatePpm;

/** 供 NPC 公司生命周期内核使用的单个市场的不可变规范化观测。 */
public final class CompanyMarketObservationV1 {
  private final String marketId;
  private final String marketInstanceId;
  private final String marketFingerprintHash;
  private final Optional<String> ownerFactionId;
  private final CompanyMarketOwnership ownership;
  private final CompanyMarketVisibility visibility;
  private final String normalizedSector;
  private final boolean sectorClassified;
  private final RatePpm coverage;
  private final long economicFlowProxy;
  private final long assetProxy;
  private final boolean readable;
  private final boolean activeEconomy;
  private final long marketGeneration;
  private final boolean replacementEvidence;

  /**
   * 创建一个规范化市场观测。
   *
   * @param marketId 稳定的外部市场标识
   * @param marketInstanceId 稳定的 SXB 市场实例标识
   * @param marketFingerprintHash 规范标识指纹
   * @param ownerFactionId 可选的稳定所有者派系标识
   * @param ownership 所有权类别
   * @param visibility 可见性与叙事类别
   * @param normalizedSector 规范化的源扇区标识
   * @param sectorClassified 扇区映射是否已知
   * @param coverage 单位区间内的源覆盖率
   * @param economicFlowProxy 非负的经济流代理单位
   * @param assetProxy 非负的资产代理单位
   * @param readable 必需的源字段是否可读
   * @param activeEconomy 市场是否处于经济活跃状态
   * @param marketGeneration 非负的源市场代数
   * @param replacementEvidence 是否存在明确的替换证据
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、哈希、比率或代理无效
   */
  public CompanyMarketObservationV1(
      String marketId,
      String marketInstanceId,
      String marketFingerprintHash,
      Optional<String> ownerFactionId,
      CompanyMarketOwnership ownership,
      CompanyMarketVisibility visibility,
      String normalizedSector,
      boolean sectorClassified,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      boolean readable,
      boolean activeEconomy,
      long marketGeneration,
      boolean replacementEvidence) {
    this.marketId = CompanyContractText.requireIdentifier(marketId, "marketId", 128);
    this.marketInstanceId =
        CompanyContractText.requireIdentifier(marketInstanceId, "marketInstanceId", 128);
    this.marketFingerprintHash =
        CompanyContractText.requireSha256(marketFingerprintHash, "marketFingerprintHash");
    this.ownerFactionId = Objects.requireNonNull(ownerFactionId, "ownerFactionId");
    if (ownerFactionId.isPresent()) {
      CompanyContractText.requireIdentifier(ownerFactionId.get(), "ownerFactionId", 128);
    }
    this.ownership = Objects.requireNonNull(ownership, "ownership");
    this.visibility = Objects.requireNonNull(visibility, "visibility");
    this.normalizedSector =
        CompanyContractText.requireIdentifier(normalizedSector, "normalizedSector", 128);
    this.sectorClassified = sectorClassified;
    this.coverage = Objects.requireNonNull(coverage, "coverage");
    CompanyContractText.requireNonNegative(economicFlowProxy, "economicFlowProxy");
    CompanyContractText.requireNonNegative(assetProxy, "assetProxy");
    CompanyContractText.requireNonNegative(marketGeneration, "marketGeneration");
    this.economicFlowProxy = economicFlowProxy;
    this.assetProxy = assetProxy;
    this.readable = readable;
    this.activeEconomy = activeEconomy;
    this.marketGeneration = marketGeneration;
    this.replacementEvidence = replacementEvidence;
    if (ownership == CompanyMarketOwnership.NPC && !ownerFactionId.isPresent()) {
      throw new IllegalArgumentException("NPC market observations require an owner faction");
    }
  }

  private CompanyMarketObservationV1(
      String marketId,
      String marketInstanceId,
      String marketFingerprintHash,
      Optional<String> ownerFactionId,
      CompanyMarketOwnership ownership,
      CompanyMarketVisibility visibility,
      String normalizedSector,
      boolean sectorClassified,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      boolean readable,
      boolean activeEconomy,
      long marketGeneration,
      boolean replacementEvidence,
      boolean authoritative) {
    this.marketId = marketId;
    this.marketInstanceId = marketInstanceId;
    this.marketFingerprintHash = marketFingerprintHash;
    this.ownerFactionId = ownerFactionId;
    this.ownership = ownership;
    this.visibility = visibility;
    this.normalizedSector = normalizedSector;
    this.sectorClassified = sectorClassified;
    this.coverage = coverage;
    this.economicFlowProxy = economicFlowProxy;
    this.assetProxy = assetProxy;
    this.readable = readable;
    this.activeEconomy = activeEconomy;
    this.marketGeneration = marketGeneration;
    this.replacementEvidence = replacementEvidence;
  }

  /** 原样映射 Rust 已校验的市场观察字段，不重复标识、哈希、范围或所有权校验。 */
  public static CompanyMarketObservationV1 fromAuthoritativeFields(
      String marketId,
      String marketInstanceId,
      String marketFingerprintHash,
      Optional<String> ownerFactionId,
      CompanyMarketOwnership ownership,
      CompanyMarketVisibility visibility,
      String normalizedSector,
      boolean sectorClassified,
      RatePpm coverage,
      long economicFlowProxy,
      long assetProxy,
      boolean readable,
      boolean activeEconomy,
      long marketGeneration,
      boolean replacementEvidence) {
    return new CompanyMarketObservationV1(
        marketId,
        marketInstanceId,
        marketFingerprintHash,
        ownerFactionId,
        ownership,
        visibility,
        normalizedSector,
        sectorClassified,
        coverage,
        economicFlowProxy,
        assetProxy,
        readable,
        activeEconomy,
        marketGeneration,
        replacementEvidence,
        true);
  }

  /**
   * 返回稳定的外部市场标识。
   *
   * @return 稳定的外部市场标识
   */
  public String marketId() {
    return marketId;
  }

  /**
   * 返回稳定的 SXB 市场实例标识。
   *
   * @return 稳定的 SXB 市场实例标识
   */
  public String marketInstanceId() {
    return marketInstanceId;
  }

  /**
   * 返回规范的市场标识指纹。
   *
   * @return 规范的市场标识指纹
   */
  public String marketFingerprintHash() {
    return marketFingerprintHash;
  }

  /**
   * 返回可选的所有者派系标识。
   *
   * @return 可选的所有者派系标识
   */
  public Optional<String> ownerFactionId() {
    return ownerFactionId;
  }

  /**
   * 返回所有权类别。
   *
   * @return 所有权类别
   */
  public CompanyMarketOwnership ownership() {
    return ownership;
  }

  /**
   * 返回可见性与叙事类别。
   *
   * @return 可见性与叙事类别
   */
  public CompanyMarketVisibility visibility() {
    return visibility;
  }

  /**
   * 返回规范化的源扇区标识。
   *
   * @return 规范化的源扇区标识
   */
  public String normalizedSector() {
    return normalizedSector;
  }

  /**
   * 返回扇区映射是否已知。
   *
   * @return 扇区映射是否已知
   */
  public boolean sectorClassified() {
    return sectorClassified;
  }

  /**
   * 返回单位区间内的源覆盖率。
   *
   * @return 单位区间内的源覆盖率
   */
  public RatePpm coverage() {
    return coverage;
  }

  /**
   * 返回经济流代理单位。
   *
   * @return 经济流代理单位
   */
  public long economicFlowProxy() {
    return economicFlowProxy;
  }

  /**
   * 返回资产代理单位。
   *
   * @return 资产代理单位
   */
  public long assetProxy() {
    return assetProxy;
  }

  /**
   * 返回必需的源字段是否可读。
   *
   * @return 必需的源字段是否可读
   */
  public boolean readable() {
    return readable;
  }

  /**
   * 返回市场是否处于经济活跃状态。
   *
   * @return 市场是否处于经济活跃状态
   */
  public boolean activeEconomy() {
    return activeEconomy;
  }

  /**
   * 返回源市场代数。
   *
   * @return 源市场代数
   */
  public long marketGeneration() {
    return marketGeneration;
  }

  /**
   * 返回是否存在明确的替换证据。
   *
   * @return 是否存在明确的替换证据
   */
  public boolean replacementEvidence() {
    return replacementEvidence;
  }

  /**
   * 返回此观测是否有资格进行默认 NPC 聚合。
   *
   * @return 此观测是否有资格进行默认 NPC 聚合
   */
  public boolean eligibleForDefaultNpcAggregation() {
    return ownership == CompanyMarketOwnership.NPC
        && visibility == CompanyMarketVisibility.VISIBLE
        && readable
        && activeEconomy;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyMarketObservationV1)) {
      return false;
    }
    CompanyMarketObservationV1 that = (CompanyMarketObservationV1) other;
    return economicFlowProxy == that.economicFlowProxy
        && assetProxy == that.assetProxy
        && readable == that.readable
        && activeEconomy == that.activeEconomy
        && marketGeneration == that.marketGeneration
        && replacementEvidence == that.replacementEvidence
        && sectorClassified == that.sectorClassified
        && marketId.equals(that.marketId)
        && marketInstanceId.equals(that.marketInstanceId)
        && marketFingerprintHash.equals(that.marketFingerprintHash)
        && ownerFactionId.equals(that.ownerFactionId)
        && ownership == that.ownership
        && visibility == that.visibility
        && normalizedSector.equals(that.normalizedSector)
        && coverage.equals(that.coverage);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        marketId,
        marketInstanceId,
        marketFingerprintHash,
        ownerFactionId,
        ownership,
        visibility,
        normalizedSector,
        sectorClassified,
        coverage,
        economicFlowProxy,
        assetProxy,
        readable,
        activeEconomy,
        marketGeneration,
        replacementEvidence);
  }
}
