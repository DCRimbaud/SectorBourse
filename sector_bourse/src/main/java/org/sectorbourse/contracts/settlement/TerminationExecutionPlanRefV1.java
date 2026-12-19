// 不可变的规范十二字段终止计划引用，绑定计划哈希、终止事件、价格记录、工具与结算模式。
// 构造时校验标识长度、SHA-256 哈希格式，gameDay 与 stateGeneration 必须非负，feePolicyVersion 必须为正。
// 作为执行批次与签发结果的精确绑定凭据，status 字段用于校验计划是否处于 ISSUED 状态。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;

/** 不可变的规范十二字段终止计划引用。 */
public final class TerminationExecutionPlanRefV1 {
  private final String planId;
  private final String planHash;
  private final String terminationEventId;
  private final String terminationPriceRecordId;
  private final String recordHash;
  private final String instrumentId;
  private final TerminationKindV1 terminationKind;
  private final long gameDay;
  private final long stateGeneration;
  private final TerminationSettlementModeV1 settlementMode;
  private final int feePolicyVersion;
  private final TerminationExecutionPlanStatusV1 status;

  /**
   * 创建一个规范计划引用。
   *
   * @param planId 稳定的计划标识
   * @param planHash 规范计划哈希
   * @param terminationEventId 终止事件标识
   * @param terminationPriceRecordId 价格记录标识
   * @param recordHash 价格记录哈希
   * @param instrumentId 股票工具标识
   * @param terminationKind 终止类型
   * @param gameDay 定价截止日
   * @param stateGeneration 源生成
   * @param settlementMode 结算模式
   * @param feePolicyVersion 费用策略版本
   * @param status 计划状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、哈希、日期、版本或生成无效
   */
  public TerminationExecutionPlanRefV1(
      String planId,
      String planHash,
      String terminationEventId,
      String terminationPriceRecordId,
      String recordHash,
      String instrumentId,
      TerminationKindV1 terminationKind,
      long gameDay,
      long stateGeneration,
      TerminationSettlementModeV1 settlementMode,
      int feePolicyVersion,
      TerminationExecutionPlanStatusV1 status) {
    this.planId = SettlementText.requireIdentifier(planId, "planId", 160);
    this.planHash = SettlementText.requireSha256(planHash, "planHash");
    this.terminationEventId =
        SettlementText.requireIdentifier(terminationEventId, "terminationEventId", 160);
    this.terminationPriceRecordId =
        SettlementText.requireIdentifier(terminationPriceRecordId, "terminationPriceRecordId", 160);
    this.recordHash = SettlementText.requireSha256(recordHash, "recordHash");
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.terminationKind = Objects.requireNonNull(terminationKind, "terminationKind");
    if (gameDay < 0L || stateGeneration < 0L || feePolicyVersion <= 0) {
      throw new IllegalArgumentException("plan-reference day, generation, or version is invalid");
    }
    this.gameDay = gameDay;
    this.stateGeneration = stateGeneration;
    this.settlementMode = Objects.requireNonNull(settlementMode, "settlementMode");
    this.feePolicyVersion = feePolicyVersion;
    this.status = Objects.requireNonNull(status, "status");
  }

  /**
   * 返回稳定的计划标识。
   *
   * @return 稳定的计划标识
   */
  public String planId() {
    return planId;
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
   * 返回终止事件标识。
   *
   * @return 终止事件标识
   */
  public String terminationEventId() {
    return terminationEventId;
  }

  /**
   * 返回价格记录标识。
   *
   * @return 价格记录标识
   */
  public String terminationPriceRecordId() {
    return terminationPriceRecordId;
  }

  /**
   * 返回价格记录哈希。
   *
   * @return 价格记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  /**
   * 返回股票工具标识。
   *
   * @return 股票工具标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回终止类型。
   *
   * @return 终止类型
   */
  public TerminationKindV1 terminationKind() {
    return terminationKind;
  }

  /**
   * 返回定价截止日。
   *
   * @return 定价截止的游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回源生成。
   *
   * @return 源状态生成
   */
  public long stateGeneration() {
    return stateGeneration;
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
   * 返回费用策略版本。
   *
   * @return 费用策略版本
   */
  public int feePolicyVersion() {
    return feePolicyVersion;
  }

  /**
   * 返回计划状态。
   *
   * @return 计划状态
   */
  public TerminationExecutionPlanStatusV1 status() {
    return status;
  }
}
