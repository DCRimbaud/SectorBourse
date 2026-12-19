// 钱包 saga 日志的只读快照来源函数接口，仅暴露 snapshot 一个捕获方法。
// 契约：返回的快照必须不可变，捕获后底层日志的后续变更不得影响已返回内容。

package org.sectorbourse.contracts.wallet;

/** 钱包 saga 日志的只读快照来源。 */
@FunctionalInterface
public interface WalletSagaJournalSnapshotPort {
  /**
   * 捕获当前的钱包 saga 日志。
   *
   * @return 不可变的钱包日志快照
   */
  WalletSagaJournalSnapshotV1 snapshot();
}
