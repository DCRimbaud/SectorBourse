// 参与者资金流状态：承载日累计、覆盖率、信号投影和状态哈希。
// 计数器和累计值必须单调且相互闭包；缺失覆盖证据时不得推断为零流入。
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 不可变的聚合参与者策略状态。
 *
 * <p>该对象不包含现金、托管、持仓、借入合约、账户或可执行预算 字段。其派系预算是策略活动上限，而非可支用余额。
 */
public final class ParticipantFlowStateV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final long stateVersion;
  private final String participantModelVersion;
  private final String sourceGeneration;
  private final RatePpm retailAttentionPpm;
  private final RatePpm retailSentimentPpm;
  private final RatePpm institutionValuationGapPpm;
  private final RatePpm institutionTargetExposurePpm;
  private final RatePpm institutionRebalanceRatePpm;
  private final Quantity factionBudgetUnits;
  private final RatePpm factionStrategicTargetPpm;
  private final RateBps factionStrategicPressureBps;
  private final RatePpm externalSavingsRatePpm;
  private final RatePpm externalWithdrawalRatePpm;
  private final String lastPolicyHash;
  private final String stateHash;

  private ParticipantFlowStateV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long stateVersion,
      String participantModelVersion,
      String sourceGeneration,
      RatePpm retailAttentionPpm,
      RatePpm retailSentimentPpm,
      RatePpm institutionValuationGapPpm,
      RatePpm institutionTargetExposurePpm,
      RatePpm institutionRebalanceRatePpm,
      Quantity factionBudgetUnits,
      RatePpm factionStrategicTargetPpm,
      RateBps factionStrategicPressureBps,
      RatePpm externalSavingsRatePpm,
      RatePpm externalWithdrawalRatePpm,
      String lastPolicyHash) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(dayId, "dayId");
    ParticipantContractText.requireNonNegative(stateVersion, "stateVersion");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = ParticipantContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.stateVersion = stateVersion;
    this.participantModelVersion =
        ParticipantContractText.requireStableId(participantModelVersion, "participantModelVersion");
    this.sourceGeneration =
        ParticipantContractText.requireGenerationId(sourceGeneration, "sourceGeneration");
    this.retailAttentionPpm =
        ParticipantContractText.requireUnitInterval(retailAttentionPpm, "retailAttentionPpm");
    this.retailSentimentPpm = Objects.requireNonNull(retailSentimentPpm, "retailSentimentPpm");
    this.institutionValuationGapPpm =
        Objects.requireNonNull(institutionValuationGapPpm, "institutionValuationGapPpm");
    this.institutionTargetExposurePpm =
        ParticipantContractText.requireUnitInterval(
            institutionTargetExposurePpm, "institutionTargetExposurePpm");
    this.institutionRebalanceRatePpm =
        ParticipantContractText.requireUnitInterval(
            institutionRebalanceRatePpm, "institutionRebalanceRatePpm");
    this.factionBudgetUnits = Objects.requireNonNull(factionBudgetUnits, "factionBudgetUnits");
    this.factionStrategicTargetPpm =
        ParticipantContractText.requireUnitInterval(
            factionStrategicTargetPpm, "factionStrategicTargetPpm");
    this.factionStrategicPressureBps =
        Objects.requireNonNull(factionStrategicPressureBps, "factionStrategicPressureBps");
    this.externalSavingsRatePpm =
        ParticipantContractText.requireUnitInterval(
            externalSavingsRatePpm, "externalSavingsRatePpm");
    this.externalWithdrawalRatePpm =
        ParticipantContractText.requireUnitInterval(
            externalWithdrawalRatePpm, "externalWithdrawalRatePpm");
    this.lastPolicyHash = ParticipantContractText.requireHashRef(lastPolicyHash, "lastPolicyHash");
    this.stateHash = CanonicalParticipantHash.state(this);
  }

  /**
   * 创建一个经过校验的聚合参与者策略状态。
   *
   * @param schemaVersion 模式版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范工具标识
   * @param dayId 非负游戏日
   * @param stateVersion 非负状态版本
   * @param participantModelVersion 稳定的模型标识
   * @param sourceGeneration 十位数的源生成号
   * @param retailAttentionPpm 单位区间内的散户关注度
   * @param retailSentimentPpm 带符号的散户情绪
   * @param institutionValuationGapPpm 带符号的机构估值差距
   * @param institutionTargetExposurePpm 单位区间内的目标敞口
   * @param institutionRebalanceRatePpm 单位区间内的再平衡速率
   * @param factionBudgetUnits 非负的派系策略活动上限
   * @param factionStrategicTargetPpm 单位区间内的战略目标
   * @param factionStrategicPressureBps 带符号的战略压力
   * @param externalSavingsRatePpm 单位区间内的次日外部储蓄率
   * @param externalWithdrawalRatePpm 单位区间内的次日外部提现率
   * @param lastPolicyHash 源参与者策略哈希
   * @return 带有派生哈希的不可变状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static ParticipantFlowStateV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long stateVersion,
      String participantModelVersion,
      String sourceGeneration,
      RatePpm retailAttentionPpm,
      RatePpm retailSentimentPpm,
      RatePpm institutionValuationGapPpm,
      RatePpm institutionTargetExposurePpm,
      RatePpm institutionRebalanceRatePpm,
      Quantity factionBudgetUnits,
      RatePpm factionStrategicTargetPpm,
      RateBps factionStrategicPressureBps,
      RatePpm externalSavingsRatePpm,
      RatePpm externalWithdrawalRatePpm,
      String lastPolicyHash) {
    return new ParticipantFlowStateV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        participantModelVersion,
        sourceGeneration,
        retailAttentionPpm,
        retailSentimentPpm,
        institutionValuationGapPpm,
        institutionTargetExposurePpm,
        institutionRebalanceRatePpm,
        factionBudgetUnits,
        factionStrategicTargetPpm,
        factionStrategicPressureBps,
        externalSavingsRatePpm,
        externalWithdrawalRatePpm,
        lastPolicyHash);
  }

  /**
   * 返回固定的模式版本。
   *
   * @return 模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回固定的规范编码版本。
   *
   * @return 规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回规范工具标识。
   *
   * @return 工具标识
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
   * 返回状态版本。
   *
   * @return 非负状态版本
   */
  public long stateVersion() {
    return stateVersion;
  }

  /**
   * 返回参与者模型标识。
   *
   * @return 稳定的模型标识
   */
  public String participantModelVersion() {
    return participantModelVersion;
  }

  /**
   * 返回源生成号。
   *
   * @return 十位数的生成号
   */
  public String sourceGeneration() {
    return sourceGeneration;
  }

  /**
   * 返回散户关注度。
   *
   * @return 单位区间内的关注度
   */
  public RatePpm retailAttentionPpm() {
    return retailAttentionPpm;
  }

  /**
   * 返回散户情绪。
   *
   * @return 带符号的情绪
   */
  public RatePpm retailSentimentPpm() {
    return retailSentimentPpm;
  }

  /**
   * 返回机构估值差距。
   *
   * @return 带符号的估值差距
   */
  public RatePpm institutionValuationGapPpm() {
    return institutionValuationGapPpm;
  }

  /**
   * 返回机构目标敞口。
   *
   * @return 单位区间内的目标
   */
  public RatePpm institutionTargetExposurePpm() {
    return institutionTargetExposurePpm;
  }

  /**
   * 返回机构再平衡速率。
   *
   * @return 单位区间内的速率
   */
  public RatePpm institutionRebalanceRatePpm() {
    return institutionRebalanceRatePpm;
  }

  /**
   * 返回派系策略活动上限。
   *
   * @return 非负的策略数量
   */
  public Quantity factionBudgetUnits() {
    return factionBudgetUnits;
  }

  /**
   * 返回派系战略目标。
   *
   * @return 单位区间内的目标
   */
  public RatePpm factionStrategicTargetPpm() {
    return factionStrategicTargetPpm;
  }

  /**
   * 返回派系战略压力。
   *
   * @return 带符号的战略压力
   */
  public RateBps factionStrategicPressureBps() {
    return factionStrategicPressureBps;
  }

  /**
   * 返回外部储蓄率。
   *
   * @return 单位区间内的次日速率
   */
  public RatePpm externalSavingsRatePpm() {
    return externalSavingsRatePpm;
  }

  /**
   * 返回外部提现率。
   *
   * @return 单位区间内的次日速率
   */
  public RatePpm externalWithdrawalRatePpm() {
    return externalWithdrawalRatePpm;
  }

  /**
   * 返回源策略哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String lastPolicyHash() {
    return lastPolicyHash;
  }

  /**
   * 返回派生的规范状态哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String stateHash() {
    return stateHash;
  }

  /**
   * 比较每一个规范字段。
   *
   * @param other 候选对象
   * @return 当所有规范字段都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ParticipantFlowStateV1)) {
      return false;
    }
    ParticipantFlowStateV1 that = (ParticipantFlowStateV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && stateVersion == that.stateVersion
        && instrumentId.equals(that.instrumentId)
        && participantModelVersion.equals(that.participantModelVersion)
        && sourceGeneration.equals(that.sourceGeneration)
        && retailAttentionPpm.equals(that.retailAttentionPpm)
        && retailSentimentPpm.equals(that.retailSentimentPpm)
        && institutionValuationGapPpm.equals(that.institutionValuationGapPpm)
        && institutionTargetExposurePpm.equals(that.institutionTargetExposurePpm)
        && institutionRebalanceRatePpm.equals(that.institutionRebalanceRatePpm)
        && factionBudgetUnits.equals(that.factionBudgetUnits)
        && factionStrategicTargetPpm.equals(that.factionStrategicTargetPpm)
        && factionStrategicPressureBps.equals(that.factionStrategicPressureBps)
        && externalSavingsRatePpm.equals(that.externalSavingsRatePpm)
        && externalWithdrawalRatePpm.equals(that.externalWithdrawalRatePpm)
        && lastPolicyHash.equals(that.lastPolicyHash);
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
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        participantModelVersion,
        sourceGeneration,
        retailAttentionPpm,
        retailSentimentPpm,
        institutionValuationGapPpm,
        institutionTargetExposurePpm,
        institutionRebalanceRatePpm,
        factionBudgetUnits,
        factionStrategicTargetPpm,
        factionStrategicPressureBps,
        externalSavingsRatePpm,
        externalWithdrawalRatePpm,
        lastPolicyHash);
  }
}
