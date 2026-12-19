// 封装离线 tick 策略单次查找的不可变结果。
// 不变量：policy 与 reasonCode 恰好存在其一，构造时强制校验，两者同空或同存抛出 IllegalArgumentException。
// 成功时通过 policy() 取策略，失败时通过 reasonCode() 取稳定拒绝原因码。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;

/** 解析单个离线 tick 策略的不可变结果。 */
public final class OfflineTickPolicyLookupResultV1 {
  private final Optional<OfflineTickPolicyV1> policy;
  private final Optional<OfflineMarketReasonCodeV1> reasonCode;

  /**
   * 创建一个查找结果，其中策略或稳定的拒绝原因恰好存在其一。
   *
   * @param policy 已解析的不可变策略
   * @param reasonCode 稳定的查找失败原因
   * @throws NullPointerException 如果可选容器或存在的值为 {@code null}
   * @throws IllegalArgumentException 如果两个字段都为空或都存在
   */
  public OfflineTickPolicyLookupResultV1(
      Optional<OfflineTickPolicyV1> policy, Optional<OfflineMarketReasonCodeV1> reasonCode) {
    this.policy = Objects.requireNonNull(policy, "policy");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    if (policy.isPresent()) {
      Objects.requireNonNull(policy.get(), "policy value");
    }
    if (reasonCode.isPresent()) {
      Objects.requireNonNull(reasonCode.get(), "reasonCode value");
    }
    if (policy.isPresent() == reasonCode.isPresent()) {
      throw new IllegalArgumentException("exactly one of policy or reasonCode must be present");
    }
  }

  /**
   * 返回已解析的策略。
   *
   * @return 成功时为存在的策略，否则为空
   */
  public Optional<OfflineTickPolicyV1> policy() {
    return policy;
  }

  /**
   * 返回稳定的查找失败原因。
   *
   * @return 成功时为空，否则为失败原因
   */
  public Optional<OfflineMarketReasonCodeV1> reasonCode() {
    return reasonCode;
  }
}
