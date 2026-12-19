// 单次账本暂存操作的稳定生命周期状态枚举。
// PREPARED 表示候选就绪待协调者提交或丢弃；COMMITTED 表示候选已原子发布；REPLAYED 表示同一事务已提交且未新建候选。
// DISCARDED 与 REJECTED 均不改变公开账本状态。

package org.sectorbourse.contracts.ledger;

/** 单个账本暂存操作的稳定生命周期结果。 */
public enum LedgerStagingStatus {
  /** 私有候选已就绪，等待协调器提交或丢弃。 */
  PREPARED,

  /** 候选已作为一个原子账本事务发布。 */
  COMMITTED,

  /** 相同的事务已提交，未创建候选。 */
  REPLAYED,

  /** 候选被丢弃，未改变公开账本状态。 */
  DISCARDED,

  /** 操作被拒绝，未改变公开账本状态。 */
  REJECTED
}
