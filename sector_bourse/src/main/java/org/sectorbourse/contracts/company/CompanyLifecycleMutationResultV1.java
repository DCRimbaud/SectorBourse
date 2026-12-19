// 公司生命周期单次变更的不可变结果，封装状态、追加事件列表与可选原因码。
// 不变量：APPLIED/REPLAYED 必须携带非空事件且无原因码；CONFLICT/REJECTED 必须无事件且携带原因码，构造时强制校验闭合性。
// 事件列表在构造时深拷贝并不可变化，访问器返回防御性副本，外部无法篡改已发布的事件序列。
// 工厂方法 applied/replayed/conflict/rejected 是唯一合法构造路径，保证结果载荷与状态语义一致。

package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 一次公司生命周期变更的不可变结果。 */
public final class CompanyLifecycleMutationResultV1 {
  private final CompanyLifecycleMutationStatusV1 status;
  private final List<CompanyLifecycleEventV1> events;
  private final Optional<CompanyLifecycleReasonCodeV1> reasonCode;

  private CompanyLifecycleMutationResultV1(
      CompanyLifecycleMutationStatusV1 status,
      List<CompanyLifecycleEventV1> events,
      Optional<CompanyLifecycleReasonCodeV1> reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    Objects.requireNonNull(events, "events");
    List<CompanyLifecycleEventV1> copied = new ArrayList<CompanyLifecycleEventV1>(events.size());
    for (CompanyLifecycleEventV1 event : events) {
      copied.add(Objects.requireNonNull(event, "event"));
    }
    this.events = Collections.unmodifiableList(copied);
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    boolean success =
        status == CompanyLifecycleMutationStatusV1.APPLIED
            || status == CompanyLifecycleMutationStatusV1.REPLAYED;
    if (success == reasonCode.isPresent()
        || (!success && (!this.events.isEmpty() || !reasonCode.isPresent()))) {
      throw new IllegalArgumentException("company lifecycle result payload is not closed");
    }
  }

  /**
   * 创建一个已应用结果。
   *
   * @param events 新追加的事件
   * @return 已应用结果
   */
  public static CompanyLifecycleMutationResultV1 applied(List<CompanyLifecycleEventV1> events) {
    return new CompanyLifecycleMutationResultV1(
        CompanyLifecycleMutationStatusV1.APPLIED,
        events,
        Optional.<CompanyLifecycleReasonCodeV1>empty());
  }

  /**
   * 创建一个已重放结果。
   *
   * @param events 最初提交的事件
   * @return 已重放结果
   */
  public static CompanyLifecycleMutationResultV1 replayed(List<CompanyLifecycleEventV1> events) {
    return new CompanyLifecycleMutationResultV1(
        CompanyLifecycleMutationStatusV1.REPLAYED,
        events,
        Optional.<CompanyLifecycleReasonCodeV1>empty());
  }

  /**
   * 创建一个冲突结果。
   *
   * @return 冲突结果
   */
  public static CompanyLifecycleMutationResultV1 conflict() {
    return new CompanyLifecycleMutationResultV1(
        CompanyLifecycleMutationStatusV1.CONFLICT,
        Collections.<CompanyLifecycleEventV1>emptyList(),
        Optional.of(CompanyLifecycleReasonCodeV1.IDEMPOTENCY_CONFLICT));
  }

  /**
   * 创建一个已拒绝结果。
   *
   * @param reasonCode 稳定的拒绝原因
   * @return 已拒绝结果
   */
  public static CompanyLifecycleMutationResultV1 rejected(CompanyLifecycleReasonCodeV1 reasonCode) {
    return new CompanyLifecycleMutationResultV1(
        CompanyLifecycleMutationStatusV1.REJECTED,
        Collections.<CompanyLifecycleEventV1>emptyList(),
        Optional.of(Objects.requireNonNull(reasonCode, "reasonCode")));
  }

  /**
   * 返回变更状态。
   *
   * @return 变更状态
   */
  public CompanyLifecycleMutationStatusV1 status() {
    return status;
  }

  /**
   * 返回不可变事件。
   *
   * @return 不可变事件
   */
  public List<CompanyLifecycleEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
  }

  /**
   * 返回可选的拒绝或冲突原因。
   *
   * @return 可选的拒绝或冲突原因
   */
  public Optional<CompanyLifecycleReasonCodeV1> reasonCode() {
    return reasonCode;
  }
}
