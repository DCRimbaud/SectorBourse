// 不可变的终止执行计划头 DTO；价格记录闭合、策略校验与 planHash 由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbContractClosureExecutionPlanRequestV1T;

/**
 * 不可变的、由 06 拥有的终止执行计划头。
 *
 * <p>该计划将一条已认证的价格记录绑定到明确的费用、减记和结算预算 策略。它刻意不包含账户身份、剩余数量、每日消耗或 批次序列；这些属于 03 执行队列和批次。
 */
public final class TerminationExecutionPlanV1 {
  /** 当前计划模式版本。 */
  public static final int PLAN_SCHEMA_VERSION = 1;

  /** 当前规范编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  private final int planSchemaVersion;
  private final int canonicalEncodingVersion;
  private final String planId;
  private final String idempotencyKey;
  private final int planPolicyVersion;
  private final String terminationEventId;
  private final String terminationPriceRecordId;
  private final String recordSeriesId;
  private final int recordVersion;
  private final String recordHash;
  private final String instrumentId;
  private final TerminationPlanScopeKindV1 scopeKind;
  private final String scopeId;
  private final TerminationKindV1 terminationKind;
  private final long gameDay;
  private final TerminationSettlementModeV1 settlementMode;
  private final String feePolicyId;
  private final int feePolicyVersion;
  private final String feePolicyHash;
  private final RatePpm settlementFeeRate;
  private final Money fixedFee;
  private final RateBps explicitTerminationHaircut;
  private final String settlementBudgetPolicyId;
  private final int settlementQueuePolicyVersion;
  private final String settlementBudgetPolicyHash;
  private final long issuedTick;
  private final long stateGeneration;
  private final TerminationExecutionPlanStatusV1 status;
  private final String planHash;

  /**
   * 创建一个完全闭合的已签发计划。
   *
   * @param planId 稳定的计划身份
   * @param idempotencyKey 稳定的计划幂等键
   * @param planPolicyVersion 正的计划策略版本
   * @param record 复制进计划的已认证价格记录
   * @param feePolicy 复制进计划的费用策略
   * @param settlementBudgetPolicyId 结算预算策略身份
   * @param settlementQueuePolicyVersion 正的结算队列策略版本
   * @param settlementBudgetPolicyHash 规范的结算预算策略哈希
   * @param issuedTick 非负的签发 tick
   * @param stateGeneration 非负的源代次
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果记录未认证或计划值不闭合
   */
  public TerminationExecutionPlanV1(
      String planId,
      String idempotencyKey,
      int planPolicyVersion,
      TerminationPriceRecordV1 record,
      TerminationFeePolicyV1 feePolicy,
      String settlementBudgetPolicyId,
      int settlementQueuePolicyVersion,
      String settlementBudgetPolicyHash,
      long issuedTick,
      long stateGeneration) {
    this.planSchemaVersion = PLAN_SCHEMA_VERSION;
    this.canonicalEncodingVersion = CANONICAL_ENCODING_VERSION;
    TerminationPriceRecordV1 checkedRecord = Objects.requireNonNull(record, "record");
    TerminationFeePolicyV1 checkedFee = Objects.requireNonNull(feePolicy, "feePolicy");
    SxbContractClosureExecutionPlanRequestV1T request =
        new SxbContractClosureExecutionPlanRequestV1T();
    request.setPlanId(Objects.requireNonNull(planId, "planId"));
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setPlanPolicyVersion(planPolicyVersion);
    request.setRecord(SettlementContractProtocolV1.wirePriceRecord(checkedRecord));
    request.setFeePolicy(SettlementContractProtocolV1.wireFeePolicy(checkedFee));
    request.setSettlementBudgetPolicyId(
        Objects.requireNonNull(settlementBudgetPolicyId, "settlementBudgetPolicyId"));
    request.setSettlementQueuePolicyVersion(settlementQueuePolicyVersion);
    request.setSettlementBudgetPolicyHash(
        Objects.requireNonNull(settlementBudgetPolicyHash, "settlementBudgetPolicyHash"));
    request.setIssuedTick(issuedTick);
    request.setStateGeneration(stateGeneration);
    String projectedHash = SettlementContractProtocolV1.executionPlanHash(request);

    this.planId = planId;
    this.idempotencyKey = idempotencyKey;
    this.planPolicyVersion = planPolicyVersion;
    this.terminationEventId = checkedRecord.terminationEventId();
    this.terminationPriceRecordId = checkedRecord.recordId();
    this.recordSeriesId = checkedRecord.recordSeriesId();
    this.recordVersion = checkedRecord.recordVersion();
    this.recordHash = checkedRecord.recordHash();
    this.instrumentId = checkedRecord.instrumentId();
    this.scopeKind = TerminationPlanScopeKindV1.INSTRUMENT;
    this.scopeId = checkedRecord.instrumentId();
    this.terminationKind = checkedRecord.terminationKind();
    this.gameDay = checkedRecord.gameDay();
    this.settlementMode = TerminationSettlementModeV1.CASH_ONLY;
    this.feePolicyId = checkedFee.feePolicyId();
    this.feePolicyVersion = checkedFee.feePolicyVersion();
    this.feePolicyHash = checkedFee.feePolicyHash();
    this.settlementFeeRate = checkedFee.settlementFeeRate();
    this.fixedFee = checkedFee.fixedFee();
    this.explicitTerminationHaircut = checkedFee.explicitTerminationHaircut();
    this.settlementBudgetPolicyId = settlementBudgetPolicyId;
    this.settlementQueuePolicyVersion = settlementQueuePolicyVersion;
    this.settlementBudgetPolicyHash = settlementBudgetPolicyHash;
    this.issuedTick = issuedTick;
    this.stateGeneration = stateGeneration;
    this.status = TerminationExecutionPlanStatusV1.ISSUED;
    this.planHash = Objects.requireNonNull(projectedHash, "planHash");
  }

  /**
   * 返回计划模式版本。
   *
   * @return 计划模式版本
   */
  public int planSchemaVersion() {
    return planSchemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定的计划身份。
   *
   * @return 稳定的计划身份
   */
  public String planId() {
    return planId;
  }

  /**
   * 返回稳定的计划幂等键。
   *
   * @return 稳定的计划幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回正的计划策略版本。
   *
   * @return 计划策略版本
   */
  public int planPolicyVersion() {
    return planPolicyVersion;
  }

  /**
   * 返回绑定的终止事件身份。
   *
   * @return 绑定的终止事件身份
   */
  public String terminationEventId() {
    return terminationEventId;
  }

  /**
   * 返回绑定的价格记录身份。
   *
   * @return 绑定的价格记录身份
   */
  public String terminationPriceRecordId() {
    return terminationPriceRecordId;
  }

  /**
   * 返回绑定的价格记录序列身份。
   *
   * @return 绑定的价格记录序列身份
   */
  public String recordSeriesId() {
    return recordSeriesId;
  }

  /**
   * 返回绑定的价格记录版本。
   *
   * @return 绑定的价格记录版本
   */
  public int recordVersion() {
    return recordVersion;
  }

  /**
   * 返回绑定的价格记录哈希。
   *
   * @return 绑定的价格记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  /**
   * 返回绑定的股票工具身份。
   *
   * @return 绑定的股票工具身份
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回计划范围种类。
   *
   * @return 计划范围种类
   */
  public TerminationPlanScopeKindV1 scopeKind() {
    return scopeKind;
  }

  /**
   * 返回计划范围身份。
   *
   * @return 计划范围身份
   */
  public String scopeId() {
    return scopeId;
  }

  /**
   * 返回终止种类。
   *
   * @return 终止种类
   */
  public TerminationKindV1 terminationKind() {
    return terminationKind;
  }

  /**
   * 返回已认证定价截止日。
   *
   * @return 已认证定价截止游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回结算模式。
   *
   * @return 结算模式
   */
  public TerminationSettlementModeV1 settlementMode() {
    return settlementMode;
  }

  /**
   * 返回费用策略身份。
   *
   * @return 费用策略身份
   */
  public String feePolicyId() {
    return feePolicyId;
  }

  /**
   * 返回费用策略版本。
   *
   * @return 费用策略版本
   */
  public int feePolicyVersion() {
    return feePolicyVersion;
  }

  /**
   * 返回费用策略哈希。
   *
   * @return 费用策略哈希
   */
  public String feePolicyHash() {
    return feePolicyHash;
  }

  /**
   * 返回按比例结算费率。
   *
   * @return 按比例结算费率
   */
  public RatePpm settlementFeeRate() {
    return settlementFeeRate;
  }

  /**
   * 返回固定结算费。
   *
   * @return 固定结算费
   */
  public Money fixedFee() {
    return fixedFee;
  }

  /**
   * 返回明确的终止减记。
   *
   * @return 明确的终止减记
   */
  public RateBps explicitTerminationHaircut() {
    return explicitTerminationHaircut;
  }

  /**
   * 返回结算预算策略身份。
   *
   * @return 结算预算策略身份
   */
  public String settlementBudgetPolicyId() {
    return settlementBudgetPolicyId;
  }

  /**
   * 返回结算队列策略版本。
   *
   * @return 结算队列策略版本
   */
  public int settlementQueuePolicyVersion() {
    return settlementQueuePolicyVersion;
  }

  /**
   * 返回结算预算策略哈希。
   *
   * @return 结算预算策略哈希
   */
  public String settlementBudgetPolicyHash() {
    return settlementBudgetPolicyHash;
  }

  /**
   * 返回签发 tick。
   *
   * @return 签发 tick
   */
  public long issuedTick() {
    return issuedTick;
  }

  /**
   * 返回源代次。
   *
   * @return 源状态代次
   */
  public long stateGeneration() {
    return stateGeneration;
  }

  /**
   * 返回计划状态。
   *
   * @return 计划状态
   */
  public TerminationExecutionPlanStatusV1 status() {
    return status;
  }

  /**
   * 返回规范计划哈希。
   *
   * @return 规范计划哈希
   */
  public String planHash() {
    return planHash;
  }

  /**
   * 返回执行方消费的精确规范引用投影。
   *
   * @return 不可变的十二字段计划引用
   */
  public TerminationExecutionPlanRefV1 reference() {
    return new TerminationExecutionPlanRefV1(
        planId,
        planHash,
        terminationEventId,
        terminationPriceRecordId,
        recordHash,
        instrumentId,
        terminationKind,
        gameDay,
        stateGeneration,
        settlementMode,
        feePolicyVersion,
        status);
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationExecutionPlanV1
            && planHash.equals(((TerminationExecutionPlanV1) other).planHash));
  }

  @Override
  public int hashCode() {
    return planHash.hashCode();
  }
}
