// 账务事务的持久化生命周期状态枚举。
// 仅 COMMITTED 状态的事务可被 Stage 1A 内存账本接受；PREPARED 表示意图已持久化但余额未变，REVERSED 表示已被后续已提交更正冲正。

package org.sectorbourse.contracts.ledger;

/**
 * 账务事务的持久化生命周期状态。
 *
 * <p>只有 {@link #COMMITTED} 状态的事务才能被 Stage 1A 内存账本接受。其余 状态保留完整契约，用于后续的恢复与冲正流程。
 */
public enum LedgerStatus {
  /** 事务已作为意图持久化，但尚未改变账户余额。 */
  PREPARED,

  /** 事务已被接受并计入账户投影。 */
  COMMITTED,

  /** 事务已被后续已提交的更正冲正。 */
  REVERSED
}
