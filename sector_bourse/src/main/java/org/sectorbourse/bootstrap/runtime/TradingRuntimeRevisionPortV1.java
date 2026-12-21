/*
 * 职责：让 UI 用轻量、不可变的提交修订键判断是否需要读取完整交易运行时会话。
 * 边界：只暴露变更检测键，不承载账户、成交、风险或市场详情。
 * 失败语义：实现不得用猜测数据伪造修订；无法证明一致性时由调用方回退到完整读取。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Objects;

/** 交易终端刷新使用的轻量提交修订端口。 */
public interface TradingRuntimeRevisionPortV1 {
  /**
   * 返回指定账户当前已提交状态的稳定修订键。
   *
   * @param accountId 稳定账户身份
   * @return 仅用于相等比较的修订键
   */
  String committedRevisionKey(String accountId);

  /**
   * 返回刚捕获快照所对应的已提交修订键。
   *
   * <p>快照自身携带与该 observation 绑定的修订键；默认实现直接归还该键，避免用较新的修订覆盖旧显示快照。
   *
   * @param snapshot 刚从同一会话捕获的不可变快照
   * @param accountId 快照所属稳定账户身份
   * @return 仅用于相等比较、且绑定该快照 observation 的修订键
   */
  default String committedRevisionKeyFor(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, String accountId) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(accountId, "accountId");
    if (!snapshot.account().accountId().equals(accountId)) {
      throw new IllegalArgumentException("snapshot account differs from requested account");
    }
    return snapshot.revisionKey();
  }
}
