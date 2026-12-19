// 单个标的单个 tick 的不可变参与者观测契约，承载散户、机构、派系三类带符号流与单位区间内的参与度、关注度、流动性压力。
// 构造时强制 schema 与规范编码版本固定为 1，dayId 与 tick 非负，generationId 为十位数字，coverageHash 为小写 SHA-256。
// 观测哈希按规范编码派生，采用双重检查锁惰性缓存，保证并发下各线程看到同一哈希值。
// 任何字段校验失败立即抛出 IllegalArgumentException，不产生部分构造的实例。

package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对单个标的 tick 的不可变、确定性聚合参与者观测。 */
public final class ParticipantTickObservationV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final String generationId;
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
  private final String coverageHash;
  private volatile String observationHash;

  private ParticipantTickObservationV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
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
      String coverageHash) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(dayId, "dayId");
    ParticipantContractText.requireNonNegative(tick, "tick");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = ParticipantContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.generationId = ParticipantContractText.requireGenerationId(generationId, "generationId");
    this.retailFlowPpm = Objects.requireNonNull(retailFlowPpm, "retailFlowPpm");
    this.institutionFlowPpm = Objects.requireNonNull(institutionFlowPpm, "institutionFlowPpm");
    this.factionFlowPpm = Objects.requireNonNull(factionFlowPpm, "factionFlowPpm");
    this.retailParticipationPpm =
        ParticipantContractText.requireUnitInterval(
            retailParticipationPpm, "retailParticipationPpm");
    this.institutionParticipationPpm =
        ParticipantContractText.requireUnitInterval(
            institutionParticipationPpm, "institutionParticipationPpm");
    this.factionParticipationPpm =
        ParticipantContractText.requireUnitInterval(
            factionParticipationPpm, "factionParticipationPpm");
    this.borrowSupplyHintUnits =
        Objects.requireNonNull(borrowSupplyHintUnits, "borrowSupplyHintUnits");
    this.flowPressureBps = Objects.requireNonNull(flowPressureBps, "flowPressureBps");
    this.attentionPpm = ParticipantContractText.requireUnitInterval(attentionPpm, "attentionPpm");
    this.liquidityStressPpm =
        ParticipantContractText.requireUnitInterval(liquidityStressPpm, "liquidityStressPpm");
    this.dataQuality = Objects.requireNonNull(dataQuality, "dataQuality");
    this.coverageHash = ParticipantContractText.requireHashRef(coverageHash, "coverageHash");
  }

  /**
   * 创建一条经过校验的参与者 tick 观测。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范标的标识
   * @param dayId 非负游戏日
   * @param tick 非负 tick
   * @param generationId 十位数字的生成标识
   * @param retailFlowPpm 带符号的散户流
   * @param institutionFlowPpm 带符号的机构流
   * @param factionFlowPpm 带符号的派系流
   * @param retailParticipationPpm 单位区间内的散户参与度
   * @param institutionParticipationPpm 单位区间内的机构参与度
   * @param factionParticipationPpm 单位区间内的派系参与度
   * @param borrowSupplyHintUnits 非负的借券供给政策提示
   * @param flowPressureBps 带符号的流压力
   * @param attentionPpm 单位区间内的关注度
   * @param liquidityStressPpm 单位区间内的流动性压力
   * @param dataQuality 输入数据质量
   * @param coverageHash 来源覆盖哈希
   * @return 带派生哈希的不可变观测
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static ParticipantTickObservationV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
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
      String coverageHash) {
    return new ParticipantTickObservationV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        tick,
        generationId,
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
        coverageHash);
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
   * 返回规范编码版本。
   *
   * @return 固定的编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回标的标识。
   *
   * @return 标的 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回游戏日。
   *
   * @return 非负游戏日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回生成标识。
   *
   * @return 十位数字的生成 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回散户流。
   *
   * @return 带符号的散户流
   */
  public RatePpm retailFlowPpm() {
    return retailFlowPpm;
  }

  /**
   * 返回机构流。
   *
   * @return 带符号的机构流
   */
  public RatePpm institutionFlowPpm() {
    return institutionFlowPpm;
  }

  /**
   * 返回派系流。
   *
   * @return 带符号的派系流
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
   * 返回借券供给提示。
   *
   * @return 非负数量
   */
  public Quantity borrowSupplyHintUnits() {
    return borrowSupplyHintUnits;
  }

  /**
   * 返回流压力。
   *
   * @return 带符号的压力
   */
  public RateBps flowPressureBps() {
    return flowPressureBps;
  }

  /**
   * 返回关注度。
   *
   * @return 单位区间内的关注度
   */
  public RatePpm attentionPpm() {
    return attentionPpm;
  }

  /**
   * 返回流动性压力。
   *
   * @return 单位区间内的压力
   */
  public RatePpm liquidityStressPpm() {
    return liquidityStressPpm;
  }

  /**
   * 返回输入数据质量。
   *
   * @return 数据质量
   */
  public DataQuality dataQuality() {
    return dataQuality;
  }

  /**
   * 返回来源覆盖哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String coverageHash() {
    return coverageHash;
  }

  /**
   * 返回派生的观测哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String observationHash() {
    String value = observationHash;
    if (value == null) {
      synchronized (this) {
        value = observationHash;
        if (value == null) {
          value = CanonicalParticipantHash.observation(this);
          observationHash = value;
        }
      }
    }
    return value;
  }
}
