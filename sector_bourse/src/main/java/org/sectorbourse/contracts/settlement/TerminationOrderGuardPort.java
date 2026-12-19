// NPC 终止结算前的窄只读订单闸门，仅暴露 hasActiveOrder 查询。
// 返回 true 表示该账户在该品种上仍有活跃订单，须阻塞结算；false 不保证无并发新订单。
// 继承 MutationBarrierAwareV1，调用前须确认变更围栏以避免读到过期订单状态。

package org.sectorbourse.contracts.settlement;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** NPC 终止结算前使用的窄只读订单闸门。 */
public interface TerminationOrderGuardPort extends MutationBarrierAwareV1 {
  /**
   * 测试某账户是否仍持有某证券品种的活跃订单。
   *
   * @param accountId 持有账户标识
   * @param instrumentId 股票品种标识
   * @return 当存在活跃订单阻塞结算时为 {@code true}
   */
  boolean hasActiveOrder(String accountId, String instrumentId);
}
