/*
 * 职责：把 Rust 风险快照中的保证金质押现金转换为钱包提现前的强制保留金额。
 * 输入输出：同一账户的 cashFree 与 availableMargin；输出不得提现的非负现金。
 * 边界：不把贷款本金误算成债务，也不修改账本或风险状态。
 * 失败语义：账户或风险快照不可读时显式失败，不得把不可用当成可提现。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingRiskReadPortV1;
import org.sectorbourse.contracts.wallet.MandatoryObligationsPort;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;

/** Rust 账户的保证金质押现金读取端口。 */
public final class RustWalletObligationsPortV1 implements MandatoryObligationsPort {
  private final CashTradingAccountReadPortV1 accountReadPort;
  private final CashTradingRiskReadPortV1 riskReadPort;
  private final String riskPolicyId;

  /** 使用同一 owner 线程的账户与风险读端口创建。 */
  public RustWalletObligationsPortV1(
      CashTradingAccountReadPortV1 accountReadPort,
      CashTradingRiskReadPortV1 riskReadPort,
      String riskPolicyId) {
    this.accountReadPort = Objects.requireNonNull(accountReadPort, "accountReadPort");
    this.riskReadPort = Objects.requireNonNull(riskReadPort, "riskReadPort");
    this.riskPolicyId = requireText(riskPolicyId, "riskPolicyId");
  }

  @Override
  public Money unfundedMandatoryObligation(String accountId) throws WalletSagaPortException {
    String requiredAccountId = requireText(accountId, "accountId");
    try {
      long cashFree = accountReadPort.readAccount(requiredAccountId).cashFree().minorUnits();
      StockRiskResultV1 result = riskReadPort.readRisk(requiredAccountId, riskPolicyId);
      StockRiskSnapshotV1 risk =
          result
              .snapshot()
              .orElseThrow(
                  () ->
                      new WalletSagaPortException(
                          "margin collateral risk snapshot is unavailable"));
      if (cashFree < 0L) {
        throw new WalletSagaPortException("cashFree must be non-negative");
      }
      long availableMargin = risk.availableMargin().minorUnits();
      long withdrawable = availableMargin <= 0L ? 0L : Math.min(cashFree, availableMargin);
      return Money.ofMinorUnits(Math.subtractExact(cashFree, withdrawable));
    } catch (WalletSagaPortException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw new WalletSagaPortException("margin collateral obligation read failed closed", failure);
    }
  }

  private static String requireText(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return checked;
  }
}
