/*
 * 职责：验证保证金质押现金被计为提现前必须保留的强制金额。
 * 边界：使用内存账本端口夹具，不加载原生 DLL，不读取正式存档或启动游戏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;

class RustWalletObligationsPortV1Test {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void reservesCashPledgedToMarginLoanAndLeavesOnlyExcessWithdrawable() throws Exception {
    StockRiskResultV1 risk =
        TestStockRiskFixtures.noExposureWithLoan("account-1", 1L, 1_000L, 400L);
    RustWalletObligationsPortV1 obligations =
        new RustWalletObligationsPortV1(
            account(1_000L), (accountId, riskPolicyId) -> risk, "risk-policy");

    assertEquals(Money.ofMinorUnits(400L), obligations.unfundedMandatoryObligation("account-1"));
  }

  @Test
  void failsClosedWhenRiskSnapshotIsUnavailable() {
    RustWalletObligationsPortV1 obligations =
        new RustWalletObligationsPortV1(
            account(1_000L),
            (accountId, riskPolicyId) ->
                StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK),
            "risk-policy");

    assertThrows(
        WalletSagaPortException.class, () -> obligations.unfundedMandatoryObligation("account-1"));
  }

  private static CashTradingAccountReadPortV1 account(long cashFree) {
    CashTradingObservationV1 observation =
        new CashTradingObservationV1(
            org.sectorbourse.contracts.persistence.GenerationId.of(1L), 2L, 9L, 4L, HASH);
    CashTradingAccountReadViewV1 view =
        new CashTradingAccountReadViewV1(
            observation,
            "account-1",
            Money.ofMinorUnits(cashFree),
            Money.ofMinorUnits(cashFree),
            Money.zero(),
            Collections.emptyList(),
            CashTradingAccountReadViewV1.RealizedPnlV1.unavailable("TEST", "not-needed"));
    return ignored -> view;
  }
}
