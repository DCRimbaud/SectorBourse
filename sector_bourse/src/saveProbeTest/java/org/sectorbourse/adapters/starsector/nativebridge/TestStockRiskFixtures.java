/*
 * 职责：为不加载原生 DLL 的适配器测试构造最小闭合股票风险快照。
 * 边界：只存在于 saveProbe 测试源码，不进入生产 JAR，也不实现保证金算法或生产回退路径。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Collections;
import java.util.OptionalLong;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;

/** 不加载原生库时使用的最小风险快照夹具。 */
final class TestStockRiskFixtures {
  private TestStockRiskFixtures() {}

  /** 构造无持仓、无敞口且带指定融资借款的闭合可用风险结果。 */
  static StockRiskResultV1 noExposureWithLoan(
      String accountId, long tick, long cashFreeMinorUnits, long loanMinorUnits) {
    Money cash = Money.ofMinorUnits(cashFreeMinorUnits);
    Money loan = Money.ofMinorUnits(loanMinorUnits);
    Money equity = cash.minus(loan);
    return StockRiskResultV1.available(
        new StockRiskSnapshotV1(
            accountId,
            StockRiskPolicyV1.currentRetailDefault(),
            tick,
            cash,
            cash,
            Money.zero(),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            loan,
            Money.zero(),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            equity,
            Money.zero(),
            Money.zero(),
            Money.zero(),
            Money.zero(),
            false,
            Money.zero(),
            equity,
            equity,
            OptionalLong.empty(),
            StockRiskStatusV1.NO_EXPOSURE,
            Collections.emptyList()));
  }
}
