// 终止计划签发请求的不可变结构化结果，通过私有构造与静态工厂保证载荷一致性。
// 不变量：CREATED/EXISTING 时 plan 与 priceRecord 必须同时存在，CONFLICT/REJECTED 时两者必须同时为空，违反即抛出异常。
// plan() 与 priceRecord() 以 Optional 暴露，仅在成功结果中非空。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import java.util.Optional;

/** 一次终止计划签发请求的不可变结构化结果。 */
public final class TerminationExecutionPlanResultV1 {
  private final TerminationExecutionPlanOutcomeV1 outcome;
  private final TerminationExecutionPlanV1 plan;
  private final TerminationPriceRecordV1 priceRecord;

  private TerminationExecutionPlanResultV1(
      TerminationExecutionPlanOutcomeV1 outcome,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 priceRecord) {
    this.outcome = Objects.requireNonNull(outcome, "outcome");
    this.plan = plan;
    this.priceRecord = priceRecord;
    boolean success =
        outcome == TerminationExecutionPlanOutcomeV1.CREATED
            || outcome == TerminationExecutionPlanOutcomeV1.EXISTING;
    if (success != (plan != null && priceRecord != null)) {
      throw new IllegalArgumentException("termination-plan result payload is inconsistent");
    }
  }

  /**
   * 创建一个新建计划结果。
   *
   * @param plan 新建的计划
   * @param priceRecord 精确绑定的记录
   * @return 新建的结果
   */
  public static TerminationExecutionPlanResultV1 created(
      TerminationExecutionPlanV1 plan, TerminationPriceRecordV1 priceRecord) {
    return new TerminationExecutionPlanResultV1(
        TerminationExecutionPlanOutcomeV1.CREATED,
        Objects.requireNonNull(plan, "plan"),
        Objects.requireNonNull(priceRecord, "priceRecord"));
  }

  /**
   * 创建一个精确的既有计划结果。
   *
   * @param plan 既有的计划
   * @param priceRecord 精确绑定的记录
   * @return 既有的结果
   */
  public static TerminationExecutionPlanResultV1 existing(
      TerminationExecutionPlanV1 plan, TerminationPriceRecordV1 priceRecord) {
    return new TerminationExecutionPlanResultV1(
        TerminationExecutionPlanOutcomeV1.EXISTING,
        Objects.requireNonNull(plan, "plan"),
        Objects.requireNonNull(priceRecord, "priceRecord"));
  }

  /**
   * 创建一个冲突结果。
   *
   * @return 冲突结果
   */
  public static TerminationExecutionPlanResultV1 conflict() {
    return new TerminationExecutionPlanResultV1(
        TerminationExecutionPlanOutcomeV1.CONFLICT, null, null);
  }

  /**
   * 创建一个拒绝结果。
   *
   * @return 被拒绝的结果
   */
  public static TerminationExecutionPlanResultV1 rejected() {
    return new TerminationExecutionPlanResultV1(
        TerminationExecutionPlanOutcomeV1.REJECTED, null, null);
  }

  /**
   * 返回签发结果。
   *
   * @return 签发结果
   */
  public TerminationExecutionPlanOutcomeV1 outcome() {
    return outcome;
  }

  /**
   * 当结果成功时返回计划。
   *
   * @return 计划，或当未返回计划时为空值
   */
  public Optional<TerminationExecutionPlanV1> plan() {
    return Optional.ofNullable(plan);
  }

  /**
   * 当结果成功时返回精确绑定的价格记录。
   *
   * @return 绑定的价格记录，或当未返回记录时为空值
   */
  public Optional<TerminationPriceRecordV1> priceRecord() {
    return Optional.ofNullable(priceRecord);
  }
}
