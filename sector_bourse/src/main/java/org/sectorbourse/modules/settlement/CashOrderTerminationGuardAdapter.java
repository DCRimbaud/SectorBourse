/*
 * 职责：使 Stage 3A 现金订单读取表面适应狭窄的结算订单门。
 * 边界：终止结算要求公司、报价、批次和账本引用闭合；失败不得发布半结算或孤儿预占。
 */
package org.sectorbourse.modules.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.order.CashOrderLifecyclePort;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.TerminationOrderGuardPort;

/** 使 Stage 3A 现金订单读取表面适应狭窄的结算订单门。 */
public final class CashOrderTerminationGuardAdapter implements TerminationOrderGuardPort {
  private final CashOrderLifecyclePort orders;

  /**
   * 对已承诺的现金订单创建一名警卫。
   *
   * @param orders 现金订单生命周期端口
   * @throws NullPointerException 如果 {@code orders} 是 {@code null}
   */
  public CashOrderTerminationGuardAdapter(CashOrderLifecyclePort orders) {
    this.orders = Objects.requireNonNull(orders, "orders");
  }

  /** {@inheritDoc} */
  @Override
  public boolean hasActiveOrder(String accountId, String instrumentId) {
    for (OrderReadViewV1 view : orders.activeOrders(accountId)) {
      if (view.order().instrumentId().equals(instrumentId)) {
        return true;
      }
    }
    return false;
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return orders.mutationBarrier();
  }
}
