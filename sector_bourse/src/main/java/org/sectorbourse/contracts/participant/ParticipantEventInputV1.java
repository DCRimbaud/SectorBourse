// 参与者事件输入契约：单个 tick 内影响注意力、压力、派系激活与流动性削减的不可变事件。
// 不变量：事件标识与标的标识格式稳定；dayId 与 tick 非负；派系激活与流动性削减限定在单位区间内，注意力与压力增量可带符号。
// 失败语义：任一字段越界或为空在构造期抛出异常；inputHash 在构造时一次性派生，之后不可变。

package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 不可变的事件输入，可在单个 tick 内影响参与者注意力和压力。 */
public final class ParticipantEventInputV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String eventId;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final RatePpm attentionDeltaPpm;
  private final RateBps pressureDeltaBps;
  private final RatePpm factionActivationPpm;
  private final RatePpm liquidityReductionPpm;
  private final String inputHash;

  private ParticipantEventInputV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String eventId,
      String instrumentId,
      long dayId,
      long tick,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm) {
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
    this.eventId = ParticipantContractText.requireStableId(eventId, "eventId");
    this.instrumentId = ParticipantContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.attentionDeltaPpm = Objects.requireNonNull(attentionDeltaPpm, "attentionDeltaPpm");
    this.pressureDeltaBps = Objects.requireNonNull(pressureDeltaBps, "pressureDeltaBps");
    this.factionActivationPpm =
        ParticipantContractText.requireUnitInterval(factionActivationPpm, "factionActivationPpm");
    this.liquidityReductionPpm =
        ParticipantContractText.requireUnitInterval(liquidityReductionPpm, "liquidityReductionPpm");
    this.inputHash = CanonicalParticipantHash.event(this);
  }

  /**
   * 创建一个经过校验的参与者事件输入。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param eventId 稳定的事件标识
   * @param instrumentId 规范的标的标识
   * @param dayId 非负的游戏日
   * @param tick 非负的 tick
   * @param attentionDeltaPpm 带符号的注意力增量
   * @param pressureDeltaBps 带符号的压力增量
   * @param factionActivationPpm 单位区间内的派系激活值
   * @param liquidityReductionPpm 单位区间内的当日合成流动性削减
   * @return 带有派生哈希的不可变事件输入
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static ParticipantEventInputV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String eventId,
      String instrumentId,
      long dayId,
      long tick,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm) {
    return new ParticipantEventInputV1(
        schemaVersion,
        canonicalEncodingVersion,
        eventId,
        instrumentId,
        dayId,
        tick,
        attentionDeltaPpm,
        pressureDeltaBps,
        factionActivationPpm,
        liquidityReductionPpm);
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
   * 返回稳定的事件标识。
   *
   * @return 稳定的事件 ID
   */
  public String eventId() {
    return eventId;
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
   * @return 非负的游戏日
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
   * 返回注意力增量。
   *
   * @return 带符号的注意力增量
   */
  public RatePpm attentionDeltaPpm() {
    return attentionDeltaPpm;
  }

  /**
   * 返回压力增量。
   *
   * @return 带符号的压力增量
   */
  public RateBps pressureDeltaBps() {
    return pressureDeltaBps;
  }

  /**
   * 返回派系激活值。
   *
   * @return 单位区间内的激活值
   */
  public RatePpm factionActivationPpm() {
    return factionActivationPpm;
  }

  /**
   * 返回当日合成流动性削减。
   *
   * @return 单位区间内的削减值
   */
  public RatePpm liquidityReductionPpm() {
    return liquidityReductionPpm;
  }

  /**
   * 返回派生的事件哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String inputHash() {
    return inputHash;
  }
}
