/*
 * 职责：承载 Rust ABI154 已校验并派生哈希的单个流动性 tick 参与者输入 DTO。
 * 边界：Java 只编码输入字段并保存不可变结果，不重复文本、范围或哈希校验。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;
import sxb.protocol.SxbMarketOrderRiskParticipantLiquidityInputProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 单个流动性 tick 的不可变参与者输入。 */
public final class ParticipantLiquidityInput {
  private final int schemaVersion;
  private final String inputId;
  private final String openInputId;
  private final String openInputHash;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final String generationId;
  private final long seed;
  private final String configHash;
  private final long participantPolicyVersion;
  private final long instrumentStateVersion;
  private final String participantStateHash;
  private final String marketBaseSnapshotHash;
  private final String previousLiquiditySnapshotHash;
  private final String taskSetHash;
  private final int canonicalEncodingVersion;
  private final RatePpm retailFlowPpm;
  private final RatePpm institutionFlowPpm;
  private final RatePpm factionFlowPpm;
  private final RatePpm retailParticipationPpm;
  private final RatePpm institutionParticipationPpm;
  private final RatePpm factionParticipationPpm;
  private final Quantity borrowSupplyHintUnits;
  private final RateBps flowPressureBps;
  private final RatePpm attentionPpm;
  private final RatePpm liquidityStressPpm;
  private final DataQuality dataQuality;
  private final String inputHash;

  private ParticipantLiquidityInput(
      int schemaVersion,
      String inputId,
      String openInputId,
      String openInputHash,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      long seed,
      String configHash,
      long participantPolicyVersion,
      long instrumentStateVersion,
      String participantStateHash,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      String taskSetHash,
      int canonicalEncodingVersion,
      RatePpm retailFlowPpm,
      RatePpm institutionFlowPpm,
      RatePpm factionFlowPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      Quantity borrowSupplyHintUnits,
      RateBps flowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      DataQuality dataQuality,
      String inputHash) {
    this.schemaVersion = schemaVersion;
    this.inputId = Objects.requireNonNull(inputId, "inputId");
    this.openInputId = Objects.requireNonNull(openInputId, "openInputId");
    this.openInputHash = Objects.requireNonNull(openInputHash, "openInputHash");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.seed = seed;
    this.configHash = Objects.requireNonNull(configHash, "configHash");
    this.participantPolicyVersion = participantPolicyVersion;
    this.instrumentStateVersion = instrumentStateVersion;
    this.participantStateHash =
        Objects.requireNonNull(participantStateHash, "participantStateHash");
    this.marketBaseSnapshotHash =
        Objects.requireNonNull(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.previousLiquiditySnapshotHash =
        Objects.requireNonNull(previousLiquiditySnapshotHash, "previousLiquiditySnapshotHash");
    this.taskSetHash = Objects.requireNonNull(taskSetHash, "taskSetHash");
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.retailFlowPpm = Objects.requireNonNull(retailFlowPpm, "retailFlowPpm");
    this.institutionFlowPpm = Objects.requireNonNull(institutionFlowPpm, "institutionFlowPpm");
    this.factionFlowPpm = Objects.requireNonNull(factionFlowPpm, "factionFlowPpm");
    this.retailParticipationPpm =
        Objects.requireNonNull(retailParticipationPpm, "retailParticipationPpm");
    this.institutionParticipationPpm =
        Objects.requireNonNull(institutionParticipationPpm, "institutionParticipationPpm");
    this.factionParticipationPpm =
        Objects.requireNonNull(factionParticipationPpm, "factionParticipationPpm");
    this.borrowSupplyHintUnits =
        Objects.requireNonNull(borrowSupplyHintUnits, "borrowSupplyHintUnits");
    this.flowPressureBps = Objects.requireNonNull(flowPressureBps, "flowPressureBps");
    this.attentionPpm = Objects.requireNonNull(attentionPpm, "attentionPpm");
    this.liquidityStressPpm = Objects.requireNonNull(liquidityStressPpm, "liquidityStressPpm");
    this.dataQuality = Objects.requireNonNull(dataQuality, "dataQuality");
    this.inputHash = Objects.requireNonNull(inputHash, "inputHash");
  }

  /**
   * 创建经过校验的参与者流动性输入。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param inputId 调用方提供的稳定输入标识
   * @param openInputId 稳定的开放输入标识
   * @param openInputHash 非创世开放输入哈希
   * @param instrumentId 规范化的标的标识
   * @param dayId 非负的日标识
   * @param tick 非负的 tick
   * @param generationId 十位数的生成标识
   * @param seed 完整的带符号确定性种子
   * @param configHash 非创世配置哈希
   * @param participantPolicyVersion 非负的参与者策略版本
   * @param instrumentStateVersion 非负的标的状态版本
   * @param participantStateHash 非创世参与者状态哈希
   * @param marketBaseSnapshotHash 非创世基础快照哈希
   * @param previousLiquiditySnapshotHash 上一个快照哈希或作用域内的创世哨兵值
   * @param taskSetHash 非创世任务集哈希
   * @param canonicalEncodingVersion 规范化编码版本，固定为 1
   * @param retailFlowPpm 带符号的散户流量
   * @param institutionFlowPpm 带符号的机构流量
   * @param factionFlowPpm 带符号的派系流量
   * @param retailParticipationPpm 单位区间内的散户参与度
   * @param institutionParticipationPpm 单位区间内的机构参与度
   * @param factionParticipationPpm 单位区间内的派系参与度
   * @param borrowSupplyHintUnits 非负的借入供应量提示
   * @param flowPressureBps 带符号的流量压力
   * @param attentionPpm 单位区间内的关注度
   * @param liquidityStressPpm 单位区间内的流动性压力
   * @param dataQuality 输入质量
   * @return 带有派生哈希的不可变输入
   * @throws NullPointerException 当必需参数为 {@code null} 时
   * @throws IllegalArgumentException 当某个字段违反 schema 时
   */
  public static ParticipantLiquidityInput create(
      int schemaVersion,
      String inputId,
      String openInputId,
      String openInputHash,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      long seed,
      String configHash,
      long participantPolicyVersion,
      long instrumentStateVersion,
      String participantStateHash,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      String taskSetHash,
      int canonicalEncodingVersion,
      RatePpm retailFlowPpm,
      RatePpm institutionFlowPpm,
      RatePpm factionFlowPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      Quantity borrowSupplyHintUnits,
      RateBps flowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      DataQuality dataQuality) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_PARTICIPANT_LIQUIDITY_INPUT");
    SxbMarketOrderRiskParticipantLiquidityInputProjectionV1T input =
        new SxbMarketOrderRiskParticipantLiquidityInputProjectionV1T();
    input.setSchemaVersion(schemaVersion);
    input.setInputId(Objects.requireNonNull(inputId, "inputId"));
    input.setOpenInputId(Objects.requireNonNull(openInputId, "openInputId"));
    input.setOpenInputHash(Objects.requireNonNull(openInputHash, "openInputHash"));
    input.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    input.setDayId(dayId);
    input.setTick(tick);
    input.setGenerationId(Objects.requireNonNull(generationId, "generationId"));
    input.setSeed(seed);
    input.setConfigHash(Objects.requireNonNull(configHash, "configHash"));
    input.setParticipantPolicyVersion(participantPolicyVersion);
    input.setInstrumentStateVersion(instrumentStateVersion);
    input.setParticipantStateHash(
        Objects.requireNonNull(participantStateHash, "participantStateHash"));
    input.setMarketBaseSnapshotHash(
        Objects.requireNonNull(marketBaseSnapshotHash, "marketBaseSnapshotHash"));
    input.setPreviousLiquiditySnapshotHash(
        Objects.requireNonNull(previousLiquiditySnapshotHash, "previousLiquiditySnapshotHash"));
    input.setTaskSetHash(Objects.requireNonNull(taskSetHash, "taskSetHash"));
    input.setCanonicalEncodingVersion(canonicalEncodingVersion);
    input.setRetailFlowPpm(Objects.requireNonNull(retailFlowPpm, "retailFlowPpm").ppm());
    input.setInstitutionFlowPpm(
        Objects.requireNonNull(institutionFlowPpm, "institutionFlowPpm").ppm());
    input.setFactionFlowPpm(Objects.requireNonNull(factionFlowPpm, "factionFlowPpm").ppm());
    input.setRetailParticipationPpm(
        Objects.requireNonNull(retailParticipationPpm, "retailParticipationPpm").ppm());
    input.setInstitutionParticipationPpm(
        Objects.requireNonNull(institutionParticipationPpm, "institutionParticipationPpm").ppm());
    input.setFactionParticipationPpm(
        Objects.requireNonNull(factionParticipationPpm, "factionParticipationPpm").ppm());
    input.setBorrowSupplyHintUnits(
        Objects.requireNonNull(borrowSupplyHintUnits, "borrowSupplyHintUnits").units());
    input.setFlowPressureBps(
        Objects.requireNonNull(flowPressureBps, "flowPressureBps").minorUnits());
    input.setAttentionPpm(Objects.requireNonNull(attentionPpm, "attentionPpm").ppm());
    input.setLiquidityStressPpm(
        Objects.requireNonNull(liquidityStressPpm, "liquidityStressPpm").ppm());
    input.setDataQuality(Objects.requireNonNull(dataQuality, "dataQuality").name());
    request.setParticipantLiquidityInput(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    return new ParticipantLiquidityInput(
        schemaVersion,
        inputId,
        openInputId,
        openInputHash,
        instrumentId,
        dayId,
        tick,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        marketBaseSnapshotHash,
        previousLiquiditySnapshotHash,
        taskSetHash,
        canonicalEncodingVersion,
        retailFlowPpm,
        institutionFlowPpm,
        factionFlowPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        borrowSupplyHintUnits,
        flowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        dataQuality,
        Objects.requireNonNull(result.getProjectedHash(), "inputHash"));
  }

  /** 映射 Rust 已校验并携带规范哈希的参与者流动性输入字段。 */
  public static ParticipantLiquidityInput fromAuthoritativeFields(
      int schemaVersion,
      String inputId,
      String openInputId,
      String openInputHash,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      long seed,
      String configHash,
      long participantPolicyVersion,
      long instrumentStateVersion,
      String participantStateHash,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      String taskSetHash,
      int canonicalEncodingVersion,
      RatePpm retailFlowPpm,
      RatePpm institutionFlowPpm,
      RatePpm factionFlowPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      Quantity borrowSupplyHintUnits,
      RateBps flowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      DataQuality dataQuality,
      String inputHash) {
    return new ParticipantLiquidityInput(
        schemaVersion,
        inputId,
        openInputId,
        openInputHash,
        instrumentId,
        dayId,
        tick,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        marketBaseSnapshotHash,
        previousLiquiditySnapshotHash,
        taskSetHash,
        canonicalEncodingVersion,
        retailFlowPpm,
        institutionFlowPpm,
        factionFlowPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        borrowSupplyHintUnits,
        flowPressureBps,
        attentionPpm,
        liquidityStressPpm,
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
   * 返回开放输入标识。
   *
   * @return 稳定的开放输入 ID
   */
  public String openInputId() {
    return openInputId;
  }

  /**
   * 返回开放输入哈希。
   *
   * @return 非创世开放输入哈希
   */
  public String openInputHash() {
    return openInputHash;
  }

  /**
   * 返回规范化的标的标识。
   *
   * @return 标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回日标识。
   *
   * @return 非负的日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回生成标识。
   *
   * @return 十位数的生成 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回完整的带符号种子。
   *
   * @return 确定性种子
   */
  public long seed() {
    return seed;
  }

  /**
   * 返回配置哈希。
   *
   * @return 非创世配置哈希
   */
  public String configHash() {
    return configHash;
  }

  /**
   * 返回参与者策略版本。
   *
   * @return 非负的策略版本
   */
  public long participantPolicyVersion() {
    return participantPolicyVersion;
  }

  /**
   * 返回标的状态版本。
   *
   * @return 非负的状态版本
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
   * 返回市场基础快照哈希。
   *
   * @return 非创世基础快照哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回上一个最终流动性快照哈希。
   *
   * @return 上一个哈希或作用域内的创世哨兵值
   */
  public String previousLiquiditySnapshotHash() {
    return previousLiquiditySnapshotHash;
  }

  /**
   * 返回任务集哈希。
   *
   * @return 非创世任务集哈希
   */
  public String taskSetHash() {
    return taskSetHash;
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
   * 返回散户流量。
   *
   * @return 带符号的散户流量
   */
  public RatePpm retailFlowPpm() {
    return retailFlowPpm;
  }

  /**
   * 返回机构流量。
   *
   * @return 带符号的机构流量
   */
  public RatePpm institutionFlowPpm() {
    return institutionFlowPpm;
  }

  /**
   * 返回派系流量。
   *
   * @return 带符号的派系流量
   */
  public RatePpm factionFlowPpm() {
    return factionFlowPpm;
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
   * 返回借入供应量提示。
   *
   * @return 非负的数量
   */
  public Quantity borrowSupplyHintUnits() {
    return borrowSupplyHintUnits;
  }

  /**
   * 返回流量压力。
   *
   * @return 带符号的流量压力
   */
  public RateBps flowPressureBps() {
    return flowPressureBps;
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
   * 返回输入质量分类。
   *
   * @return 输入质量
   */
  public DataQuality dataQuality() {
    return dataQuality;
  }

  /**
   * 返回派生的参与者流动性输入哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String inputHash() {
    return inputHash;
  }

  /**
   * 比较每一个规范化字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ParticipantLiquidityInput)) {
      return false;
    }
    ParticipantLiquidityInput that = (ParticipantLiquidityInput) other;
    return schemaVersion == that.schemaVersion
        && dayId == that.dayId
        && tick == that.tick
        && seed == that.seed
        && participantPolicyVersion == that.participantPolicyVersion
        && instrumentStateVersion == that.instrumentStateVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && inputId.equals(that.inputId)
        && openInputId.equals(that.openInputId)
        && openInputHash.equals(that.openInputHash)
        && instrumentId.equals(that.instrumentId)
        && generationId.equals(that.generationId)
        && configHash.equals(that.configHash)
        && participantStateHash.equals(that.participantStateHash)
        && marketBaseSnapshotHash.equals(that.marketBaseSnapshotHash)
        && previousLiquiditySnapshotHash.equals(that.previousLiquiditySnapshotHash)
        && taskSetHash.equals(that.taskSetHash)
        && retailFlowPpm.equals(that.retailFlowPpm)
        && institutionFlowPpm.equals(that.institutionFlowPpm)
        && factionFlowPpm.equals(that.factionFlowPpm)
        && retailParticipationPpm.equals(that.retailParticipationPpm)
        && institutionParticipationPpm.equals(that.institutionParticipationPpm)
        && factionParticipationPpm.equals(that.factionParticipationPpm)
        && borrowSupplyHintUnits.equals(that.borrowSupplyHintUnits)
        && flowPressureBps.equals(that.flowPressureBps)
        && attentionPpm.equals(that.attentionPpm)
        && liquidityStressPpm.equals(that.liquidityStressPpm)
        && dataQuality == that.dataQuality;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        inputId,
        openInputId,
        openInputHash,
        instrumentId,
        dayId,
        tick,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        marketBaseSnapshotHash,
        previousLiquiditySnapshotHash,
        taskSetHash,
        canonicalEncodingVersion,
        retailFlowPpm,
        institutionFlowPpm,
        factionFlowPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        borrowSupplyHintUnits,
        flowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        dataQuality);
  }
}
