/*
 * 职责：承载 Rust ABI154 已校验并派生哈希的参与者开盘输入 DTO。
 * 边界：Java 只编码输入字段并保存不可变结果，不重复范围、哈希或文本校验。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;
import java.util.Optional;
import sxb.protocol.SxbMarketOrderRiskParticipantOpenInputProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 在市场开盘时冻结的不可变参与者输入。 */
public final class ParticipantOpenInput {
  private final int schemaVersion;
  private final String inputId;
  private final String instrumentId;
  private final String instrumentSpecHash;
  private final long dayId;
  private final String generationId;
  private final long seed;
  private final String configHash;
  private final long participantPolicyVersion;
  private final long instrumentStateVersion;
  private final String participantStateHash;
  private final Optional<String> previousDaySummaryHash;
  private final String marketOpenBaseSnapshotHash;
  private final int canonicalEncodingVersion;
  private final RatePpm retailActivityDeltaPpm;
  private final RatePpm institutionActivityDeltaPpm;
  private final RatePpm factionActivityDeltaPpm;
  private final RatePpm retailParticipationPpm;
  private final RatePpm institutionParticipationPpm;
  private final RatePpm factionParticipationPpm;
  private final RateBps externalFlowPressureBps;
  private final RatePpm attentionPpm;
  private final RatePpm liquidityStressPpm;
  private final Quantity borrowSupplyHintUnits;
  private final DataQuality dataQuality;
  private final String inputHash;

  private ParticipantOpenInput(
      int schemaVersion,
      String inputId,
      String instrumentId,
      String instrumentSpecHash,
      long dayId,
      String generationId,
      long seed,
      String configHash,
      long participantPolicyVersion,
      long instrumentStateVersion,
      String participantStateHash,
      Optional<String> previousDaySummaryHash,
      String marketOpenBaseSnapshotHash,
      int canonicalEncodingVersion,
      RatePpm retailActivityDeltaPpm,
      RatePpm institutionActivityDeltaPpm,
      RatePpm factionActivityDeltaPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      RateBps externalFlowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      Quantity borrowSupplyHintUnits,
      DataQuality dataQuality,
      String inputHash) {
    this.schemaVersion = schemaVersion;
    this.inputId = Objects.requireNonNull(inputId, "inputId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.instrumentSpecHash = Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash");
    this.dayId = dayId;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.seed = seed;
    this.configHash = Objects.requireNonNull(configHash, "configHash");
    this.participantPolicyVersion = participantPolicyVersion;
    this.instrumentStateVersion = instrumentStateVersion;
    this.participantStateHash =
        Objects.requireNonNull(participantStateHash, "participantStateHash");
    this.previousDaySummaryHash =
        Objects.requireNonNull(previousDaySummaryHash, "previousDaySummaryHash");
    this.marketOpenBaseSnapshotHash =
        Objects.requireNonNull(marketOpenBaseSnapshotHash, "marketOpenBaseSnapshotHash");
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.retailActivityDeltaPpm =
        Objects.requireNonNull(retailActivityDeltaPpm, "retailActivityDeltaPpm");
    this.institutionActivityDeltaPpm =
        Objects.requireNonNull(institutionActivityDeltaPpm, "institutionActivityDeltaPpm");
    this.factionActivityDeltaPpm =
        Objects.requireNonNull(factionActivityDeltaPpm, "factionActivityDeltaPpm");
    this.retailParticipationPpm =
        Objects.requireNonNull(retailParticipationPpm, "retailParticipationPpm");
    this.institutionParticipationPpm =
        Objects.requireNonNull(institutionParticipationPpm, "institutionParticipationPpm");
    this.factionParticipationPpm =
        Objects.requireNonNull(factionParticipationPpm, "factionParticipationPpm");
    this.externalFlowPressureBps =
        Objects.requireNonNull(externalFlowPressureBps, "externalFlowPressureBps");
    this.attentionPpm = Objects.requireNonNull(attentionPpm, "attentionPpm");
    this.liquidityStressPpm = Objects.requireNonNull(liquidityStressPpm, "liquidityStressPpm");
    this.borrowSupplyHintUnits =
        Objects.requireNonNull(borrowSupplyHintUnits, "borrowSupplyHintUnits");
    this.dataQuality = Objects.requireNonNull(dataQuality, "dataQuality");
    this.inputHash = Objects.requireNonNull(inputHash, "inputHash");
  }

  /**
   * 创建一个经过校验的参与者开盘输入。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param inputId 调用方提供的稳定输入标识
   * @param instrumentId 规范化标的标识
   * @param instrumentSpecHash 非创世 specification 哈希
   * @param dayId 非负日标识
   * @param generationId 十位数字的 generation 标识
   * @param seed 完整的有符号确定性种子
   * @param configHash 非创世 configuration 哈希
   * @param participantPolicyVersion 非负参与者策略版本
   * @param instrumentStateVersion 非负标的状态版本
   * @param participantStateHash 非创世参与者状态哈希
   * @param previousDaySummaryHash 可选的非创世前一日汇总哈希
   * @param marketOpenBaseSnapshotHash 非创世市场开盘基准哈希
   * @param canonicalEncodingVersion 规范化编码版本，固定为 1
   * @param retailActivityDeltaPpm 有符号的散户活动增量
   * @param institutionActivityDeltaPpm 有符号的机构活动增量
   * @param factionActivityDeltaPpm 有符号的派系活动增量
   * @param retailParticipationPpm 单位区间内的散户参与度
   * @param institutionParticipationPpm 单位区间内的机构参与度
   * @param factionParticipationPpm 单位区间内的派系参与度
   * @param externalFlowPressureBps 有符号的外部资金流压力
   * @param attentionPpm 单位区间内的关注度
   * @param liquidityStressPpm 单位区间内的流动性压力
   * @param borrowSupplyHintUnits 非负的借券供给提示
   * @param dataQuality 输入质量
   * @return 带有派生哈希的不可变输入
   * @throws NullPointerException 当必需参数或可选容器为 {@code null} 时
   * @throws IllegalArgumentException 当某个字段违反 schema 时
   */
  public static ParticipantOpenInput create(
      int schemaVersion,
      String inputId,
      String instrumentId,
      String instrumentSpecHash,
      long dayId,
      String generationId,
      long seed,
      String configHash,
      long participantPolicyVersion,
      long instrumentStateVersion,
      String participantStateHash,
      Optional<String> previousDaySummaryHash,
      String marketOpenBaseSnapshotHash,
      int canonicalEncodingVersion,
      RatePpm retailActivityDeltaPpm,
      RatePpm institutionActivityDeltaPpm,
      RatePpm factionActivityDeltaPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      RateBps externalFlowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      Quantity borrowSupplyHintUnits,
      DataQuality dataQuality) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_PARTICIPANT_OPEN_INPUT");
    SxbMarketOrderRiskParticipantOpenInputProjectionV1T input =
        new SxbMarketOrderRiskParticipantOpenInputProjectionV1T();
    input.setSchemaVersion(schemaVersion);
    input.setInputId(Objects.requireNonNull(inputId, "inputId"));
    input.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    input.setInstrumentSpecHash(Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash"));
    input.setDayId(dayId);
    input.setGenerationId(Objects.requireNonNull(generationId, "generationId"));
    input.setSeed(seed);
    input.setConfigHash(Objects.requireNonNull(configHash, "configHash"));
    input.setParticipantPolicyVersion(participantPolicyVersion);
    input.setInstrumentStateVersion(instrumentStateVersion);
    input.setParticipantStateHash(
        Objects.requireNonNull(participantStateHash, "participantStateHash"));
    Objects.requireNonNull(previousDaySummaryHash, "previousDaySummaryHash");
    input.setPreviousDaySummaryHash(previousDaySummaryHash.orElse(null));
    input.setMarketOpenBaseSnapshotHash(
        Objects.requireNonNull(marketOpenBaseSnapshotHash, "marketOpenBaseSnapshotHash"));
    input.setCanonicalEncodingVersion(canonicalEncodingVersion);
    input.setRetailActivityDeltaPpm(
        Objects.requireNonNull(retailActivityDeltaPpm, "retailActivityDeltaPpm").ppm());
    input.setInstitutionActivityDeltaPpm(
        Objects.requireNonNull(institutionActivityDeltaPpm, "institutionActivityDeltaPpm").ppm());
    input.setFactionActivityDeltaPpm(
        Objects.requireNonNull(factionActivityDeltaPpm, "factionActivityDeltaPpm").ppm());
    input.setRetailParticipationPpm(
        Objects.requireNonNull(retailParticipationPpm, "retailParticipationPpm").ppm());
    input.setInstitutionParticipationPpm(
        Objects.requireNonNull(institutionParticipationPpm, "institutionParticipationPpm").ppm());
    input.setFactionParticipationPpm(
        Objects.requireNonNull(factionParticipationPpm, "factionParticipationPpm").ppm());
    input.setExternalFlowPressureBps(
        Objects.requireNonNull(externalFlowPressureBps, "externalFlowPressureBps").minorUnits());
    input.setAttentionPpm(Objects.requireNonNull(attentionPpm, "attentionPpm").ppm());
    input.setLiquidityStressPpm(
        Objects.requireNonNull(liquidityStressPpm, "liquidityStressPpm").ppm());
    input.setBorrowSupplyHintUnits(
        Objects.requireNonNull(borrowSupplyHintUnits, "borrowSupplyHintUnits").units());
    input.setDataQuality(Objects.requireNonNull(dataQuality, "dataQuality").name());
    request.setParticipantOpenInput(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    return new ParticipantOpenInput(
        schemaVersion,
        inputId,
        instrumentId,
        instrumentSpecHash,
        dayId,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        previousDaySummaryHash,
        marketOpenBaseSnapshotHash,
        canonicalEncodingVersion,
        retailActivityDeltaPpm,
        institutionActivityDeltaPpm,
        factionActivityDeltaPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        externalFlowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        borrowSupplyHintUnits,
        dataQuality,
        Objects.requireNonNull(result.getProjectedHash(), "inputHash"));
  }

  /** 映射 Rust 已校验并携带规范哈希的参与者开盘输入字段。 */
  public static ParticipantOpenInput fromAuthoritativeFields(
      int schemaVersion,
      String inputId,
      String instrumentId,
      String instrumentSpecHash,
      long dayId,
      String generationId,
      long seed,
      String configHash,
      long participantPolicyVersion,
      long instrumentStateVersion,
      String participantStateHash,
      Optional<String> previousDaySummaryHash,
      String marketOpenBaseSnapshotHash,
      int canonicalEncodingVersion,
      RatePpm retailActivityDeltaPpm,
      RatePpm institutionActivityDeltaPpm,
      RatePpm factionActivityDeltaPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      RateBps externalFlowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      Quantity borrowSupplyHintUnits,
      DataQuality dataQuality,
      String inputHash) {
    return new ParticipantOpenInput(
        schemaVersion,
        inputId,
        instrumentId,
        instrumentSpecHash,
        dayId,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        previousDaySummaryHash,
        marketOpenBaseSnapshotHash,
        canonicalEncodingVersion,
        retailActivityDeltaPpm,
        institutionActivityDeltaPpm,
        factionActivityDeltaPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        externalFlowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        borrowSupplyHintUnits,
        dataQuality,
        inputHash);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 固定的 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回调用方提供的输入标识。
   *
   * @return 稳定的输入 ID
   */
  public String inputId() {
    return inputId;
  }

  /**
   * 返回规范化标的标识。
   *
   * @return 标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回源 specification 哈希。
   *
   * @return 非创世 specification 哈希
   */
  public String instrumentSpecHash() {
    return instrumentSpecHash;
  }

  /**
   * 返回日标识。
   *
   * @return 非负日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回 generation 标识。
   *
   * @return 十位数字的 generation ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回完整的有符号种子。
   *
   * @return 确定性种子
   */
  public long seed() {
    return seed;
  }

  /**
   * 返回 configuration 哈希。
   *
   * @return 非创世 configuration 哈希
   */
  public String configHash() {
    return configHash;
  }

  /**
   * 返回参与者策略版本。
   *
   * @return 非负策略版本
   */
  public long participantPolicyVersion() {
    return participantPolicyVersion;
  }

  /**
   * 返回标的状态版本。
   *
   * @return 非负状态版本
   */
  public long instrumentStateVersion() {
    return instrumentStateVersion;
  }

  /**
   * 返回参与者状态哈希。
   *
   * @return 非创世参与者状态哈希
   */
  public String participantStateHash() {
    return participantStateHash;
  }

  /**
   * 返回可选的前一日汇总哈希。
   *
   * @return 可选的非创世汇总哈希
   */
  public Optional<String> previousDaySummaryHash() {
    return previousDaySummaryHash;
  }

  /**
   * 返回市场开盘基准快照哈希。
   *
   * @return 非创世基准哈希
   */
  public String marketOpenBaseSnapshotHash() {
    return marketOpenBaseSnapshotHash;
  }

  /**
   * 返回规范化编码版本。
   *
   * @return 固定的规范化编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回散户活动增量。
   *
   * @return 有符号的活动增量
   */
  public RatePpm retailActivityDeltaPpm() {
    return retailActivityDeltaPpm;
  }

  /**
   * 返回机构活动增量。
   *
   * @return 有符号的活动增量
   */
  public RatePpm institutionActivityDeltaPpm() {
    return institutionActivityDeltaPpm;
  }

  /**
   * 返回派系活动增量。
   *
   * @return 有符号的活动增量
   */
  public RatePpm factionActivityDeltaPpm() {
    return factionActivityDeltaPpm;
  }

  /**
   * 返回散户参与度。
   *
   * @return 单位区间内的参与度
   */
  public RatePpm retailParticipationPpm() {
    return retailParticipationPpm;
  }

  /**
   * 返回机构参与度。
   *
   * @return 单位区间内的参与度
   */
  public RatePpm institutionParticipationPpm() {
    return institutionParticipationPpm;
  }

  /**
   * 返回派系参与度。
   *
   * @return 单位区间内的参与度
   */
  public RatePpm factionParticipationPpm() {
    return factionParticipationPpm;
  }

  /**
   * 返回外部资金流压力。
   *
   * @return 有符号的资金流压力
   */
  public RateBps externalFlowPressureBps() {
    return externalFlowPressureBps;
  }

  /**
   * 返回关注度因子。
   *
   * @return 单位区间内的关注度
   */
  public RatePpm attentionPpm() {
    return attentionPpm;
  }

  /**
   * 返回流动性压力因子。
   *
   * @return 单位区间内的流动性压力
   */
  public RatePpm liquidityStressPpm() {
    return liquidityStressPpm;
  }

  /**
   * 返回借券供给提示。
   *
   * @return 非负数量
   */
  public Quantity borrowSupplyHintUnits() {
    return borrowSupplyHintUnits;
  }

  /**
   * 返回输入质量分类。
   *
   * @return 输入质量
   */
  public DataQuality dataQuality() {
    return dataQuality;
  }

  /**
   * 返回派生的参与者输入哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String inputHash() {
    return inputHash;
  }

  /**
   * 比较每个规范化字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ParticipantOpenInput)) {
      return false;
    }
    ParticipantOpenInput that = (ParticipantOpenInput) other;
    return schemaVersion == that.schemaVersion
        && dayId == that.dayId
        && seed == that.seed
        && participantPolicyVersion == that.participantPolicyVersion
        && instrumentStateVersion == that.instrumentStateVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && inputId.equals(that.inputId)
        && instrumentId.equals(that.instrumentId)
        && instrumentSpecHash.equals(that.instrumentSpecHash)
        && generationId.equals(that.generationId)
        && configHash.equals(that.configHash)
        && participantStateHash.equals(that.participantStateHash)
        && previousDaySummaryHash.equals(that.previousDaySummaryHash)
        && marketOpenBaseSnapshotHash.equals(that.marketOpenBaseSnapshotHash)
        && retailActivityDeltaPpm.equals(that.retailActivityDeltaPpm)
        && institutionActivityDeltaPpm.equals(that.institutionActivityDeltaPpm)
        && factionActivityDeltaPpm.equals(that.factionActivityDeltaPpm)
        && retailParticipationPpm.equals(that.retailParticipationPpm)
        && institutionParticipationPpm.equals(that.institutionParticipationPpm)
        && factionParticipationPpm.equals(that.factionParticipationPpm)
        && externalFlowPressureBps.equals(that.externalFlowPressureBps)
        && attentionPpm.equals(that.attentionPpm)
        && liquidityStressPpm.equals(that.liquidityStressPpm)
        && borrowSupplyHintUnits.equals(that.borrowSupplyHintUnits)
        && dataQuality == that.dataQuality;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        inputId,
        instrumentId,
        instrumentSpecHash,
        dayId,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        previousDaySummaryHash,
        marketOpenBaseSnapshotHash,
        canonicalEncodingVersion,
        retailActivityDeltaPpm,
        institutionActivityDeltaPpm,
        factionActivityDeltaPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        externalFlowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        borrowSupplyHintUnits,
        dataQuality);
  }
}
