/*
 * 文件职责：冻结一个来自游戏公开事实、可被参与者模型消费的市场信号。
 * 不变量：来源身份、日期、影响方向和四类参与者增量均由构造期校验并生成规范哈希。
 * 失败语义：越界、空标识或无来源日期直接拒绝；构造后不可修改，禁止静默夹紧。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 一个带来源和有效期、可重放的公开市场信号。 */
public final class PublicMarketSignalV1 {
  private static final int MAX_ECONOMIC_DAYS = 30;

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final PublicMarketSignalKindV1 kind;
  private final String sourceId;
  private final long sourceDay;
  private final String marketId;
  private final String factionId;
  private final Optional<String> relatedCommodityId;
  private final RatePpm attentionDeltaPpm;
  private final RateBps pressureDeltaBps;
  private final RatePpm factionActivationPpm;
  private final RatePpm liquidityReductionPpm;

  /**
   * 历史 schema 字段名保存的来源贡献权重，不是统计概率；仅缩放该信号对参与者事件的增量。
   *
   * <p>规范字段名暂时保持不变以保证旧存档和哈希兼容，第一方逻辑应通过 {@link #sourceWeightPpm()} 读取。
   */
  private final RatePpm confidencePpm;

  private final Optional<RatePpm> capacityLossPpm;
  private final Optional<RatePpm> outputLossPpm;
  private final Optional<RatePpm> routeDisruptionPpm;
  private final Optional<RatePpm> marketAccessLossPpm;
  private final Optional<RateBps> expectedDamageBps;
  private final Optional<RatePpm> warIntensityPpm;
  private final int expiresAfterDays;
  private final String sourceHash;

  private PublicMarketSignalV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      PublicMarketSignalKindV1 kind,
      String sourceId,
      long sourceDay,
      String marketId,
      String factionId,
      Optional<String> relatedCommodityId,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      RatePpm confidencePpm,
      Optional<RatePpm> capacityLossPpm,
      Optional<RatePpm> outputLossPpm,
      Optional<RatePpm> routeDisruptionPpm,
      Optional<RatePpm> marketAccessLossPpm,
      Optional<RateBps> expectedDamageBps,
      Optional<RatePpm> warIntensityPpm,
      int expiresAfterDays) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(sourceDay, "sourceDay");
    if (expiresAfterDays < 0 || expiresAfterDays > MAX_ECONOMIC_DAYS) {
      throw new IllegalArgumentException(
          "expiresAfterDays must be between zero and " + MAX_ECONOMIC_DAYS);
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.sourceId = ParticipantContractText.requireStableId(sourceId, "sourceId");
    this.sourceDay = sourceDay;
    this.marketId = ParticipantContractText.requireStableId(marketId, "marketId");
    this.factionId = ParticipantContractText.requireStableId(factionId, "factionId");
    this.relatedCommodityId = requireOptionalStableId(relatedCommodityId, "relatedCommodityId");
    this.attentionDeltaPpm = Objects.requireNonNull(attentionDeltaPpm, "attentionDeltaPpm");
    this.pressureDeltaBps = Objects.requireNonNull(pressureDeltaBps, "pressureDeltaBps");
    this.factionActivationPpm =
        ParticipantContractText.requireUnitInterval(factionActivationPpm, "factionActivationPpm");
    this.liquidityReductionPpm =
        ParticipantContractText.requireUnitInterval(liquidityReductionPpm, "liquidityReductionPpm");
    this.confidencePpm =
        ParticipantContractText.requireUnitInterval(confidencePpm, "confidencePpm");
    this.capacityLossPpm = requireOptionalUnitInterval(capacityLossPpm, "capacityLossPpm");
    this.outputLossPpm = requireOptionalUnitInterval(outputLossPpm, "outputLossPpm");
    this.routeDisruptionPpm = requireOptionalUnitInterval(routeDisruptionPpm, "routeDisruptionPpm");
    this.marketAccessLossPpm =
        requireOptionalUnitInterval(marketAccessLossPpm, "marketAccessLossPpm");
    this.expectedDamageBps = requireOptionalNonNegativeBps(expectedDamageBps, "expectedDamageBps");
    this.warIntensityPpm = requireOptionalUnitInterval(warIntensityPpm, "warIntensityPpm");
    this.expiresAfterDays = expiresAfterDays;
    this.sourceHash = CanonicalParticipantHash.publicSignal(this);
  }

  /**
   * 创建一个已校验的公开市场信号。
   *
   * @param schemaVersion 固定 schema 版本
   * @param canonicalEncodingVersion 固定规范编码版本
   * @param kind 信号类别
   * @param sourceId 来自游戏稳定 ID 的来源身份
   * @param sourceDay 来源首次可观察的游戏日
   * @param marketId 影响市场
   * @param factionId 市场所属势力
   * @param relatedCommodityId 可选相关商品
   * @param attentionDeltaPpm 注意力增量
   * @param pressureDeltaBps 方向压力增量
   * @param factionActivationPpm 派系资金激活度
   * @param liquidityReductionPpm 流动性削减
   * @param confidencePpm 历史 schema 字段名；实际语义为来源贡献权重，不是统计概率
   * @param expiresAfterDays 有效天数
   * @return 带规范来源哈希的不可变信号
   */
  public static PublicMarketSignalV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      PublicMarketSignalKindV1 kind,
      String sourceId,
      long sourceDay,
      String marketId,
      String factionId,
      Optional<String> relatedCommodityId,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      RatePpm confidencePpm,
      int expiresAfterDays) {
    return create(
        schemaVersion,
        canonicalEncodingVersion,
        kind,
        sourceId,
        sourceDay,
        marketId,
        factionId,
        relatedCommodityId,
        attentionDeltaPpm,
        pressureDeltaBps,
        factionActivationPpm,
        liquidityReductionPpm,
        confidencePpm,
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        Optional.<RateBps>empty(),
        Optional.<RatePpm>empty(),
        expiresAfterDays);
  }

  /**
   * 创建一个带物理损伤和战争背景的公开市场信号。
   *
   * @param capacityLossPpm 可选产能损失
   * @param outputLossPpm 可选产出损失
   * @param routeDisruptionPpm 可选航路中断
   * @param marketAccessLossPpm 可选市场可达性损失
   * @param expectedDamageBps 可选预期经济损失
   * @param warIntensityPpm 可选战争强度
   * @return 带规范来源哈希的不可变信号
   */
  public static PublicMarketSignalV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      PublicMarketSignalKindV1 kind,
      String sourceId,
      long sourceDay,
      String marketId,
      String factionId,
      Optional<String> relatedCommodityId,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      RatePpm confidencePpm,
      Optional<RatePpm> capacityLossPpm,
      Optional<RatePpm> outputLossPpm,
      Optional<RatePpm> routeDisruptionPpm,
      Optional<RatePpm> marketAccessLossPpm,
      Optional<RateBps> expectedDamageBps,
      Optional<RatePpm> warIntensityPpm,
      int expiresAfterDays) {
    return new PublicMarketSignalV1(
        schemaVersion,
        canonicalEncodingVersion,
        kind,
        sourceId,
        sourceDay,
        marketId,
        factionId,
        relatedCommodityId,
        attentionDeltaPpm,
        pressureDeltaBps,
        factionActivationPpm,
        liquidityReductionPpm,
        confidencePpm,
        capacityLossPpm,
        outputLossPpm,
        routeDisruptionPpm,
        marketAccessLossPpm,
        expectedDamageBps,
        warIntensityPpm,
        expiresAfterDays);
  }

  /** 返回是否在指定游戏日仍有效。 */
  public boolean activeOn(long gameDay) {
    ParticipantContractText.requireNonNegative(gameDay, "gameDay");
    if (gameDay < sourceDay) {
      return false;
    }
    return gameDay - sourceDay <= expiresAfterDays;
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public PublicMarketSignalKindV1 kind() {
    return kind;
  }

  public String sourceId() {
    return sourceId;
  }

  public long sourceDay() {
    return sourceDay;
  }

  public String marketId() {
    return marketId;
  }

  public String factionId() {
    return factionId;
  }

  public Optional<String> relatedCommodityId() {
    return relatedCommodityId;
  }

  public RatePpm attentionDeltaPpm() {
    return attentionDeltaPpm;
  }

  public RateBps pressureDeltaBps() {
    return pressureDeltaBps;
  }

  public RatePpm factionActivationPpm() {
    return factionActivationPpm;
  }

  public RatePpm liquidityReductionPpm() {
    return liquidityReductionPpm;
  }

  /**
   * 返回来源贡献权重，不是发生概率或统计置信度。
   *
   * <p>该权重只缩放公开事实对参与者事件的增量。公司资讯和归因界面不得把它格式化成 “置信度百分比”。
   *
   * @return 单位区间来源贡献权重
   */
  public RatePpm sourceWeightPpm() {
    return confidencePpm;
  }

  /**
   * 返回加权后的来源压力，使用与参与者信号聚合相同的半远离零取整。
   *
   * <p>该值是市场模型消费的事件来源压力，不包含参与者自身流量、战争风险扣除、市场日限幅 或基本面收敛，因此仍不能宣称为最终价格影响。
   *
   * @return 加权后的可重放来源压力
   */
  public RateBps effectivePressureDeltaBps() {
    long pressure = pressureDeltaBps.minorUnits();
    boolean negative = pressure < 0L;
    long magnitude = negative ? -pressure : pressure;
    long product = Math.multiplyExact(magnitude, sourceWeightPpm().ppm());
    long scaled = (product + RatePpm.RATIO_DENOMINATOR / 2L) / RatePpm.RATIO_DENOMINATOR;
    return RateBps.ofMinorUnits(negative ? -scaled : scaled);
  }

  /** 兼容旧规范字段的只读访问器；第一方业务代码使用 {@link #sourceWeightPpm()}。 */
  public RatePpm confidencePpm() {
    return confidencePpm;
  }

  public Optional<RatePpm> capacityLossPpm() {
    return capacityLossPpm;
  }

  public Optional<RatePpm> outputLossPpm() {
    return outputLossPpm;
  }

  public Optional<RatePpm> routeDisruptionPpm() {
    return routeDisruptionPpm;
  }

  public Optional<RatePpm> marketAccessLossPpm() {
    return marketAccessLossPpm;
  }

  public Optional<RateBps> expectedDamageBps() {
    return expectedDamageBps;
  }

  public Optional<RatePpm> warIntensityPpm() {
    return warIntensityPpm;
  }

  public int expiresAfterDays() {
    return expiresAfterDays;
  }

  public String sourceHash() {
    return sourceHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PublicMarketSignalV1)) {
      return false;
    }
    return sourceHash.equals(((PublicMarketSignalV1) other).sourceHash);
  }

  @Override
  public int hashCode() {
    return sourceHash.hashCode();
  }

  private static Optional<String> requireOptionalStableId(Optional<String> value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPresent()) {
      return Optional.empty();
    }
    return Optional.of(ParticipantContractText.requireStableId(value.get(), label));
  }

  private static Optional<RatePpm> requireOptionalUnitInterval(
      Optional<RatePpm> value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPresent()) {
      return Optional.empty();
    }
    return Optional.of(ParticipantContractText.requireUnitInterval(value.get(), label));
  }

  private static Optional<RateBps> requireOptionalNonNegativeBps(
      Optional<RateBps> value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPresent()) {
      return Optional.empty();
    }
    ParticipantContractText.requireNonNegative(value.get().minorUnits(), label);
    return value;
  }
}
