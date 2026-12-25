/*
 * 职责：映射持久化的阶段3现金订单生命周期状态与冻结终态元数据。
 * 边界：枚举常量元数据与 Rust 持久化名称一一对应，不保存或推导运行状态。
 */

package org.sectorbourse.contracts.order;

/** 持久化的阶段3现金订单生命周期状态。 */
public enum OrderStatus {
  /** 基础止损单正在等待其触发条件。 */
  PENDING_TRIGGER(false),

  /** 订单已激活，可能在后续的 tick 中执行。 */
  ACTIVE(false),

  /** 已激活的订单收到了非终态的部分成交。 */
  PARTIALLY_FILLED(false),

  /** 已触发的订单当前违反其限价或止损保护。 */
  PENDING_PROTECTION(false),

  /** 交易品种停牌阻止执行，同时保留预占。 */
  SUSPENDED(false),

  /** 请求的全部数量已完成。 */
  COMPLETED(true),

  /** 剩余数量已被取消。 */
  CANCELLED(true),

  /** 部分成交后剩余数量被取消。 */
  PARTIALLY_FILLED_CANCELLED(true),

  /** DAY 订单到达其日终到期时间。 */
  EXPIRED(true),

  /** 提交被拒绝，不存在任何可执行的订单。 */
  REJECTED(true);

  private final boolean terminal;

  OrderStatus(boolean terminal) {
    this.terminal = terminal;
  }

  /**
   * 测试该状态是否为终态。
   *
   * @return 对于已完成、已取消、已过期、已拒绝或部分成交后取消的状态返回 {@code true}
   */
  public boolean isTerminal() {
    return terminal;
  }
}
