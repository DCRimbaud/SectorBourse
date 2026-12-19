// 外部钱包的观察与精确变动应用端口，applyExact 按稳定幂等 token 最多生效一次。
// 不变量：重复提交相同账户、变动与稳定 token 不得再次移动钱包；冲突复用 token 必须失败。
// 前置条件：仅在存在持久化 PREPARED 意图后调用；变动为非零带符号金额，负值表示扣款。
// 最近修改：2026-12-20 02:57:02 +08:00。

package org.sectorbourse.contracts.wallet;

import org.sectorbourse.contracts.ledger.Money;

/**
 * 用于观察和应用精确外部钱包变动的端口。
 *
 * <p>{@link #applyExact(String, Money, String)} 基于 {@code actionId} 是幂等的。重复调用
 * 相同的账户、增量和动作标识时，不得再次移动钱包。冲突地 复用动作标识必须失败。在存在持久的 PREPARED 意图之前，不得调用实现。
 */
public interface WalletPort {
  /**
   * 观察当前精确的钱包快照。
   *
   * @param accountId 稳定的外部钱包账户标识
   * @return 当前非负的钱包快照
   * @throws WalletSagaPortException 如果无法可靠地观察钱包
   */
  WalletSnapshot observe(String accountId) throws WalletSagaPortException;

  /**
   * 对提供的动作标识，最多应用一次精确的带符号钱包变动。
   *
   * @param accountId 稳定的外部钱包账户标识
   * @param expectedWalletDelta 精确的非零带符号变动；负值从钱包扣款
   * @param actionId 跨 attempt 稳定的幂等 token；不得用单次 attemptId 替换
   * @throws WalletSagaPortException 如果变动被拒绝或其结果无法被证明
   */
  void applyExact(String accountId, Money expectedWalletDelta, String actionId)
      throws WalletSagaPortException;

  /**
   * 使用跨重试稳定的幂等 token 应用一次精确变动，并把 attemptId 仅保留为调用关联身份。
   *
   * <p>同一 token 携带相同账户与变动时必须幂等返回且不得再次移动钱包；同一 token 携带不同载荷
   * 必须由底层 {@link #applyExact} 拒绝。换 attemptId 不得改变去重范围，失败或未知结果也不得在
   * 本方法内自动重试。
   *
   * @param accountId 稳定的外部钱包账户标识
   * @param expectedWalletDelta 精确的非零带符号变动；负值从钱包扣款
   * @param idempotencyToken Rust 候选生成的跨 attempt 稳定幂等 token
   * @param attemptId Rust 候选生成的单次调用关联身份
   * @throws WalletSagaPortException 如果变动被拒绝或其结果无法被证明
   * @throws IllegalArgumentException 如果 token 或 attemptId 不是有界可见 ASCII
   */
  default void applyStableEffect(
      String accountId,
      Money expectedWalletDelta,
      String idempotencyToken,
      String attemptId)
      throws WalletSagaPortException {
    String checkedToken =
        WalletContractText.requireIdentifier(idempotencyToken, "idempotencyToken", 128);
    WalletContractText.requireIdentifier(attemptId, "attemptId", 128);
    applyExact(accountId, expectedWalletDelta, checkedToken);
  }
}
