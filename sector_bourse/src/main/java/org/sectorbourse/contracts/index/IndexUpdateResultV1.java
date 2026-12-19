// 单次索引更新的不可变结果契约，承载状态、读模型、事件与结构化原因。
// 不变量：APPLIED/REPLAYED/DEGRADED 必须同时携带读模型与事件，且事件 afterState 与读模型一致；
// REJECTED/UNAVAILABLE/CONFLICT 不得暴露新状态，且必须给出原因码；仅 DEGRADED 允许同时携带原因码。
// 构造期校验失败抛出 IllegalArgumentException，禁止出现状态与载荷不一致的实例。

package org.sectorbourse.contracts.index;

import java.util.Objects;
import java.util.Optional;

/** 单次索引更新的不可变结构化结果。 */
public final class IndexUpdateResultV1 {
  private final IndexMutationStatusV1 status;
  private final Optional<IndexReadModelV1> readModel;
  private final Optional<IndexEventV1> event;
  private final Optional<IndexReasonCodeV1> reasonCode;

  private IndexUpdateResultV1(
      IndexMutationStatusV1 status,
      Optional<IndexReadModelV1> readModel,
      Optional<IndexEventV1> event,
      Optional<IndexReasonCodeV1> reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.readModel = Objects.requireNonNull(readModel, "readModel");
    this.event = Objects.requireNonNull(event, "event");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    if ((status == IndexMutationStatusV1.APPLIED
            || status == IndexMutationStatusV1.REPLAYED
            || status == IndexMutationStatusV1.DEGRADED)
        && (!readModel.isPresent() || !event.isPresent())) {
      throw new IllegalArgumentException("published index result requires state and event");
    }
    if (readModel.isPresent()
        && event.isPresent()
        && !readModel.get().equals(event.get().afterState())) {
      throw new IllegalArgumentException("index result event does not close over its state");
    }
    if ((status == IndexMutationStatusV1.REJECTED
            || status == IndexMutationStatusV1.CONFLICT
            || status == IndexMutationStatusV1.UNAVAILABLE)
        && !reasonCode.isPresent()) {
      throw new IllegalArgumentException("non-applied index result requires a reason");
    }
    if (status == IndexMutationStatusV1.CONFLICT && (readModel.isPresent() || event.isPresent())) {
      throw new IllegalArgumentException("conflicting index result cannot expose a new state");
    }
    if (status == IndexMutationStatusV1.REJECTED || status == IndexMutationStatusV1.UNAVAILABLE) {
      if (readModel.isPresent() || event.isPresent()) {
        throw new IllegalArgumentException("rejected index result cannot expose a new state");
      }
    }
    if ((status == IndexMutationStatusV1.APPLIED
            || status == IndexMutationStatusV1.REPLAYED
            || status == IndexMutationStatusV1.DEGRADED)
        && reasonCode.isPresent()
        && status != IndexMutationStatusV1.DEGRADED) {
      throw new IllegalArgumentException("applied index result cannot carry a rejection reason");
    }
  }

  /**
   * 创建一个带有已发布状态和事件的已应用结果。
   *
   * @param readModel 已发布状态
   * @param event 追加的事件
   * @return 已应用结果
   */
  public static IndexUpdateResultV1 applied(IndexReadModelV1 readModel, IndexEventV1 event) {
    return new IndexUpdateResultV1(
        IndexMutationStatusV1.APPLIED,
        Optional.of(readModel),
        Optional.of(event),
        Optional.<IndexReasonCodeV1>empty());
  }

  /**
   * 使用原始状态和事件创建一个幂等重放结果。
   *
   * @param readModel 原始已发布状态
   * @param event 原始追加事件
   * @return 重放结果
   */
  public static IndexUpdateResultV1 replayed(IndexReadModelV1 readModel, IndexEventV1 event) {
    return new IndexUpdateResultV1(
        IndexMutationStatusV1.REPLAYED,
        Optional.of(readModel),
        Optional.of(event),
        Optional.<IndexReasonCodeV1>empty());
  }

  /**
   * 创建一个降级结果，当存在冻结的最后一个有效点时保留该点。
   *
   * @param readModel 已发布的降级或过期状态
   * @param event 追加的降级事件
   * @param reason 稳定的降级原因
   * @return 降级结果
   */
  public static IndexUpdateResultV1 degraded(
      IndexReadModelV1 readModel, IndexEventV1 event, IndexReasonCodeV1 reason) {
    return new IndexUpdateResultV1(
        IndexMutationStatusV1.DEGRADED,
        Optional.of(readModel),
        Optional.of(event),
        Optional.of(Objects.requireNonNull(reason, "reason")));
  }

  /**
   * 创建一个没有新点的不可用结果。
   *
   * @param reason 稳定的不可用原因
   * @return 不可用结果
   */
  public static IndexUpdateResultV1 unavailable(IndexReasonCodeV1 reason) {
    return new IndexUpdateResultV1(
        IndexMutationStatusV1.UNAVAILABLE,
        Optional.<IndexReadModelV1>empty(),
        Optional.<IndexEventV1>empty(),
        Optional.of(Objects.requireNonNull(reason, "reason")));
  }

  /**
   * 创建一个没有新点的被拒绝结果。
   *
   * @param reason 稳定的拒绝原因
   * @return 被拒绝结果
   */
  public static IndexUpdateResultV1 rejected(IndexReasonCodeV1 reason) {
    return new IndexUpdateResultV1(
        IndexMutationStatusV1.REJECTED,
        Optional.<IndexReadModelV1>empty(),
        Optional.<IndexEventV1>empty(),
        Optional.of(Objects.requireNonNull(reason, "reason")));
  }

  /**
   * 为重复使用的幂等键创建一个冲突结果。
   *
   * @return 冲突结果
   */
  public static IndexUpdateResultV1 conflict() {
    return new IndexUpdateResultV1(
        IndexMutationStatusV1.CONFLICT,
        Optional.<IndexReadModelV1>empty(),
        Optional.<IndexEventV1>empty(),
        Optional.of(IndexReasonCodeV1.INVALID_COMMAND));
  }

  /**
   * 返回变更状态。
   *
   * @return 变更状态
   */
  public IndexMutationStatusV1 status() {
    return status;
  }

  /**
   * 返回已发布状态（如果存在）。
   *
   * @return 可选读模型
   */
  public Optional<IndexReadModelV1> readModel() {
    return readModel;
  }

  /**
   * 返回追加的事件（如果存在）。
   *
   * @return 可选事件
   */
  public Optional<IndexEventV1> event() {
    return event;
  }

  /**
   * 返回结构化原因（如果存在）。
   *
   * @return 可选原因
   */
  public Optional<IndexReasonCodeV1> reasonCode() {
    return reasonCode;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IndexUpdateResultV1)) {
      return false;
    }
    IndexUpdateResultV1 that = (IndexUpdateResultV1) other;
    return status == that.status
        && readModel.equals(that.readModel)
        && event.equals(that.event)
        && reasonCode.equals(that.reasonCode);
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, readModel, event, reasonCode);
  }
}
