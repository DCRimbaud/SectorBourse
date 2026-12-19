// 跨所有者发布回调契约：publish 只能替换预先构造的不可变引用，
// 禁止嵌套账本提交、阻塞 I/O 或可能失败的业务构造；
// rollback 在发布失败后被调用，必须尝试恢复所有已变更的所有者，即使部分回滚已失败。

package org.sectorbourse.contracts.ledger;

/**
 * 在账本屏障租约下执行的一个不可分割的跨所有者发布回调。
 *
 * <p>{@link #publish()} 只能替换已准备好的不可变引用。它不得调用 另一个账本提交、执行阻塞 I/O，或构造可能失败的业务候选对象。{@link #rollback()}
 * 在任何后续发布失败之后被调用，必须尝试恢复它更改过的每一个 所有者，即使更早的回滚操作已经失败。
 */
public interface LedgerAtomicPublicationV1 {
  /** 发布所有预先构造的非账本所有者引用。 */
  void publish();

  /** 尝试恢复之前被 {@link #publish()} 更改过的每一个非账本所有者。 */
  void rollback();
}
