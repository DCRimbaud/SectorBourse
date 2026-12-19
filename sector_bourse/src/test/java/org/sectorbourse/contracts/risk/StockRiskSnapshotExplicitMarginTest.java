/*
 * 测试职责：校验逐单显式保证金状态不会被全局比率阈值误判，并保持与 Rust 投影口径一致。
 */
package org.sectorbourse.contracts.risk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Arrays;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;

/** 逐单显式保证金状态必须与 Rust 口径一致，不能被全局比率阈值误判。 */
class StockRiskSnapshotExplicitMarginTest {
  private static final String HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

  @Test
  void explicitThresholdsGovernStatusWhenLeverageDiffersFromPolicy() {
    StockRiskStatusV1 status = snapshot(true, StockRiskStatusV1.WARNING).status();

    assertEquals(StockRiskStatusV1.WARNING, status);
    assertFalse(snapshot(true, StockRiskStatusV1.WARNING).canOpenRisk());
  }

  @Test
  void globalPolicyPathStillUsesMarginRatio() {
    assertEquals(
        StockRiskStatusV1.LIQUIDATION_REQUIRED,
        snapshot(false, StockRiskStatusV1.LIQUIDATION_REQUIRED).status());
  }

  private static StockRiskSnapshotV1 snapshot(
      boolean explicitMarginAmounts, StockRiskStatusV1 status) {
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    StockRiskMarkV1 mark = StockRiskMarkV1.available(Price.ofRaw(100_000L), 0L, HASH);
    StockRiskPositionValuationV1 position =
        new StockRiskPositionValuationV1(
            "equity:test",
            1L,
            mark,
            Money.ofMinorUnits(100_000L),
            Money.ofMinorUnits(20_000L),
            Money.ofMinorUnits(12_000L),
            Money.ofMinorUnits(14_000L),
            Money.ofMinorUnits(9_200L));
    return new StockRiskSnapshotV1(
        "acct-test",
        policy,
        0L,
        Money.ofMinorUnits(13_000L),
        Money.ofMinorUnits(13_000L),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.ofMinorUnits(100_000L),
        Money.zero(),
        Money.zero(),
        Money.ofMinorUnits(100_000L),
        Money.zero(),
        Money.ofMinorUnits(100_000L),
        Money.ofMinorUnits(100_000L),
        Money.ofMinorUnits(13_000L),
        Money.ofMinorUnits(20_000L),
        Money.ofMinorUnits(12_000L),
        Money.ofMinorUnits(14_000L),
        Money.ofMinorUnits(9_200L),
        explicitMarginAmounts,
        Money.zero(),
        Money.ofMinorUnits(-7_000L),
        Money.ofMinorUnits(1_000L),
        OptionalLong.of(130_000L),
        status,
        Arrays.asList(position));
  }
}
