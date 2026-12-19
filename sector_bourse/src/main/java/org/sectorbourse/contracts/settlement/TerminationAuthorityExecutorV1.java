// 组合根调用 Rust 权威终止执行的窄端口。
// 该端口不暴露 live handle、JNI、账本或持仓对象，只接收冻结意图并返回 typed 回执。

package org.sectorbourse.contracts.settlement;

import java.util.Optional;

/** Rust 权威终止执行的窄应用端口。 */
public interface TerminationAuthorityExecutorV1 {
  /**
   * 执行或精确重放一次 Rust 权威终止结算。
   *
   * @param intent Java 终止域冻结的命令、经济条款与 audit identity
   * @return 已应用或重放的完整回执
   */
  TerminationAuthorityReceiptV1 settle(TerminationAuthorityIntentV1 intent);

  /**
   * 按原幂等键读取 Rust 已持久化回执。
   *
   * <p>用于 Rust 已提交但 Java audit 丢失响应后的恢复；查询本身不得推进账户 sequence。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @return 已持久化回执；不存在时为空
   */
  Optional<TerminationAuthorityReceiptV1> findReceipt(String accountId, String idempotencyKey);
}
