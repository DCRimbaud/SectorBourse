/*
 * 职责：声明观测钱包到期初余额 bootstrap 证据的 Rust 只读/构建端口。
 * 边界：不生成 claim、intent、交易身份、分录或 journal；这些均由 Rust owner 返回。
 */
package org.sectorbourse.bootstrap.runtime;

import org.sectorbourse.contracts.wallet.GameWalletObservation;

/** 新战役期初余额 bootstrap 的窄端口。 */
@FunctionalInterface
public interface OpeningBalanceBootstrapPortV1 {
  /**
   * 返回未绑定端口。
   *
   * @return 始终拒绝的端口
   */
  static OpeningBalanceBootstrapPortV1 unbound() {
    return (lineageId, openingBasisId, accountId, wallet) -> {
      throw new IllegalStateException("opening balance bootstrap port is unbound");
    };
  }

  /**
   * 从一次已观测钱包生成已接受的期初交易与组合 journal。
   *
   * @param lineageId 稳定 campaign lineage
   * @param openingBasisId 稳定 opening basis
   * @param accountId 交易账户身份
   * @param wallet 已观测游戏钱包
   * @return 已提交期初交易与规范组合 journal
   */
  OpeningBalanceBootstrapResultV1 prepare(
      String lineageId, String openingBasisId, String accountId, GameWalletObservation wallet);
}
