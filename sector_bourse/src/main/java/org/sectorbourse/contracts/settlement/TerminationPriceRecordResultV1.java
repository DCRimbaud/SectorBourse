// 一次终止价格评估的不可变结构化结果，携带结果状态、可选记录、候选键与原因代码。
// 通过 created/existing/deferred/conflict/rejected 工厂构造，构造时校验载荷闭合：
// 成功结果必须含记录与候选键，DEFERRED 须携带延迟记录及原因，失败结果不得暴露记录。
// record 与 exactCandidateKey 以 Optional 暴露，冲突与拒绝时不泄露新记录内容。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import java.util.Optional;

/** 一次终止价格评估的不可变结构化结果。 */
public final class TerminationPriceRecordResultV1 {
  private final TerminationPriceRecordOutcomeV1 outcome;
  private final TerminationPriceRecordV1 record;
  private final String exactCandidateKey;
  private final TerminationPriceReasonCodeV1 reasonCode;

  private TerminationPriceRecordResultV1(
      TerminationPriceRecordOutcomeV1 outcome,
      TerminationPriceRecordV1 record,
      String exactCandidateKey,
      TerminationPriceReasonCodeV1 reasonCode) {
    this.outcome = Objects.requireNonNull(outcome, "outcome");
    this.record = record;
    this.exactCandidateKey =
        SettlementText.optionalIdentifier(exactCandidateKey, "exactCandidateKey", 160);
    this.reasonCode = reasonCode;
    validatePayload();
  }

  /**
   * 为新追加的记录创建结果。
   *
   * @param record 追加的记录
   * @param exactCandidateKey 精确的候选身份
   * @return 创建的结果
   */
  public static TerminationPriceRecordResultV1 created(
      TerminationPriceRecordV1 record, String exactCandidateKey) {
    return new TerminationPriceRecordResultV1(
        TerminationPriceRecordOutcomeV1.CREATED,
        Objects.requireNonNull(record, "record"),
        exactCandidateKey,
        null);
  }

  /**
   * 为精确匹配的先前已追加记录创建结果。
   *
   * @param record 已存在的记录
   * @param exactCandidateKey 精确的候选身份
   * @return 已存在的结果
   */
  public static TerminationPriceRecordResultV1 existing(
      TerminationPriceRecordV1 record, String exactCandidateKey) {
    return new TerminationPriceRecordResultV1(
        TerminationPriceRecordOutcomeV1.EXISTING,
        Objects.requireNonNull(record, "record"),
        exactCandidateKey,
        null);
  }

  /**
   * 为新追加的延迟记录创建结果。
   *
   * @param record 延迟记录
   * @param exactCandidateKey 精确的候选身份
   * @return 延迟结果
   */
  public static TerminationPriceRecordResultV1 deferred(
      TerminationPriceRecordV1 record, String exactCandidateKey) {
    return new TerminationPriceRecordResultV1(
        TerminationPriceRecordOutcomeV1.DEFERRED,
        Objects.requireNonNull(record, "record"),
        exactCandidateKey,
        record.reasonCode());
  }

  /**
   * 创建冲突结果，且不暴露新创建的记录。
   *
   * @param reasonCode 稳定的冲突原因
   * @return 冲突结果
   */
  public static TerminationPriceRecordResultV1 conflict(TerminationPriceReasonCodeV1 reasonCode) {
    return new TerminationPriceRecordResultV1(
        TerminationPriceRecordOutcomeV1.CONFLICT, null, null, reasonCode);
  }

  /**
   * 创建拒绝结果，且不追加任何记录。
   *
   * @param reasonCode 稳定的拒绝原因
   * @return 被拒绝的结果
   */
  public static TerminationPriceRecordResultV1 rejected(TerminationPriceReasonCodeV1 reasonCode) {
    return new TerminationPriceRecordResultV1(
        TerminationPriceRecordOutcomeV1.REJECTED, null, null, reasonCode);
  }

  /**
   * 返回评估结果。
   *
   * @return 稳定的结果状态
   */
  public TerminationPriceRecordOutcomeV1 outcome() {
    return outcome;
  }

  /**
   * 返回已提交的记录（如果存在）。
   *
   * @return 可选的已提交记录
   */
  public Optional<TerminationPriceRecordV1> record() {
    return Optional.ofNullable(record);
  }

  /**
   * 返回已评估的精确候选身份（如果存在）。
   *
   * @return 可选的候选身份
   */
  public Optional<String> exactCandidateKey() {
    return Optional.ofNullable(exactCandidateKey);
  }

  /**
   * 返回稳定的失败或延迟原因。
   *
   * @return 可选的原因代码
   */
  public Optional<TerminationPriceReasonCodeV1> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  private void validatePayload() {
    boolean success =
        outcome == TerminationPriceRecordOutcomeV1.CREATED
            || outcome == TerminationPriceRecordOutcomeV1.EXISTING
            || outcome == TerminationPriceRecordOutcomeV1.DEFERRED;
    if (success) {
      if (record == null || exactCandidateKey == null) {
        throw new IllegalArgumentException("successful price result payload is incomplete");
      }
      if (outcome == TerminationPriceRecordOutcomeV1.DEFERRED
          && (record.status() != TerminationPriceStatusV1.DEFERRED || reasonCode == null)) {
        throw new IllegalArgumentException("deferred result must carry a deferred record");
      }
      if (outcome != TerminationPriceRecordOutcomeV1.DEFERRED && reasonCode != null) {
        throw new IllegalArgumentException("certified result must not carry a failure reason");
      }
    } else if (record != null || exactCandidateKey != null || reasonCode == null) {
      throw new IllegalArgumentException("failed price result payload is inconsistent");
    }
  }
}
