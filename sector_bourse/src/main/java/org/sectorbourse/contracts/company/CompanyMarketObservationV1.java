// 供公司生命周期内核消费的单市场不可变观测 DTO。
// 标识、哈希、范围、所有权闭包与默认聚合准入由 Rust ABI155 单源校验和计算，Java 只保存权威字段。

package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 供公司生命周期内核使用的单个市场不可变规范化观测；玩家与 NPC 市场同权。 */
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
    this(
        project(
            candidate(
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
                replacementEvidence)));
  }

  private CompanyMarketObservationV1(
      SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T source) {
    this(
        source.getMarketId(),
        source.getMarketInstanceId(),
        source.getMarketFingerprintHash(),
        Optional.ofNullable(source.getOwnerFactionId()),
        CompanyMarketOwnership.valueOf(source.getOwnership()),
        CompanyMarketVisibility.valueOf(source.getVisibility()),
        source.getNormalizedSector(),
        source.getSectorClassified(),
        RatePpm.fromAuthoritativePpm(source.getCoveragePpm()),
        source.getEconomicFlowProxy(),
        source.getAssetProxy(),
        source.getReadable(),
        source.getActiveEconomy(),
        source.getMarketGeneration(),
        source.getReplacementEvidence(),
        true);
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
    return project(
            candidate(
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
                replacementEvidence))
        .getEligibleForDefaultNpcAggregation();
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

  private static SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T candidate(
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
    SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T();
    target.setMarketId(Objects.requireNonNull(marketId, "marketId"));
    target.setMarketInstanceId(Objects.requireNonNull(marketInstanceId, "marketInstanceId"));
    target.setMarketFingerprintHash(
        Objects.requireNonNull(marketFingerprintHash, "marketFingerprintHash"));
    target.setOwnerFactionId(Objects.requireNonNull(ownerFactionId, "ownerFactionId").orElse(null));
    target.setOwnership(Objects.requireNonNull(ownership, "ownership").name());
    target.setVisibility(Objects.requireNonNull(visibility, "visibility").name());
    target.setNormalizedSector(Objects.requireNonNull(normalizedSector, "normalizedSector"));
    target.setSectorClassified(sectorClassified);
    target.setCoveragePpm(Objects.requireNonNull(coverage, "coverage").ppm());
    target.setEconomicFlowProxy(economicFlowProxy);
    target.setAssetProxy(assetProxy);
    target.setReadable(readable);
    target.setActiveEconomy(activeEconomy);
    target.setMarketGeneration(marketGeneration);
    target.setReplacementEvidence(replacementEvidence);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T project(
      SxbCompanyEconomyEquityClosureContractCompanyMarketObservationV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_MARKET_OBSERVATION");
    request.setCompanyMarketObservation(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getMarketObservation() == null) {
      throw new IllegalStateException("company market observation projection is missing");
    }
    return result.getMarketObservation();
  }
}
