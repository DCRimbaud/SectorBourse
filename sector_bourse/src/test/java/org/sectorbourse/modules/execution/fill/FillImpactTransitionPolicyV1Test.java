/*
 * 职责：填充影响策略 V1 的规范哈希和定向压力测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 填充影响策略 V1 的规范哈希和定向压力测试。 */
class FillImpactTransitionPolicyV1Test {
  @Test
  void canonicalPolicyHashRejectsTampering() {
    FillImpactTransitionPolicyV1 policy = FillStagedCommitTestFixture.impactPolicy();
    assertEquals(64, policy.policyHash().length());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FillImpactTransitionPolicyV1(
                RatePpm.ofUnitInterval(1_000_000L),
                RateBps.ofMinorUnits(20L),
                RateBps.ofMinorUnits(100L),
                RateBps.ofMinorUnits(0L),
                "market-math-v1",
                FillStagedCommitTestFixture.hash('0')));
  }

  @Test
  void buyAndSellProduceOppositeInventoryAndPermanentPressure() {
    FillImpactTransitionPolicyV1 policy = FillStagedCommitTestFixture.impactPolicy();
    ImpactState before = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);

    ImpactState buy =
        policy.transition(
            before,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            Quantity.ofUnits(100L),
            FillStagedCommitTestFixture.PARTICIPANT_HASH,
            "fill-buy",
            0L,
            1L,
            RateBps.ofMinorUnits(5L),
            2L);
    ImpactState sell =
        policy.transition(
            before,
            OrderSide.SELL,
            Quantity.ofUnits(10L),
            Quantity.ofUnits(100L),
            FillStagedCommitTestFixture.PARTICIPANT_HASH,
            "fill-sell",
            0L,
            1L,
            RateBps.ofMinorUnits(5L),
            2L);

    assertEquals(5L, buy.permanentImpact().minorUnits());
    assertEquals(2L, buy.inventoryPressureBps().minorUnits());
    assertEquals(-5L, sell.permanentImpact().minorUnits());
    assertEquals(-2L, sell.inventoryPressureBps().minorUnits());
    assertNotEquals(buy.impactStateHash(), sell.impactStateHash());
  }

  @Test
  void positiveFillRejectsZeroBaseVolume() {
    FillImpactTransitionPolicyV1 policy = FillStagedCommitTestFixture.impactPolicy();
    ImpactState before = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            policy.transition(
                before,
                OrderSide.BUY,
                Quantity.ofUnits(1L),
                Quantity.ofUnits(0L),
                FillStagedCommitTestFixture.PARTICIPANT_HASH,
                "fill-zero-base",
                0L,
                1L,
                RateBps.ofMinorUnits(1L),
                2L));
  }

  @Test
  void negativeRealizedImpactIsRejectedForBuyAndSell() {
    FillImpactTransitionPolicyV1 policy = FillStagedCommitTestFixture.impactPolicy();
    ImpactState before = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);

    for (OrderSide side : OrderSide.values()) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              policy.transition(
                  before,
                  side,
                  Quantity.ofUnits(10L),
                  Quantity.ofUnits(100L),
                  FillStagedCommitTestFixture.PARTICIPANT_HASH,
                  "fill-negative-" + side.name(),
                  0L,
                  1L,
                  RateBps.ofMinorUnits(-1L),
                  2L));
    }
  }

  @Test
  void pressureRetentionRejectsNegativeValues() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FillImpactTransitionPolicyV1.create(
                RatePpm.ofPpm(-1L),
                RateBps.ofMinorUnits(1L),
                RateBps.ofMinorUnits(1L),
                RateBps.ofMinorUnits(0L),
                "market-math-v1"));
  }

  @Test
  void pressureRetentionRejectsValuesAboveOneMillion() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FillImpactTransitionPolicyV1.create(
                RatePpm.ofPpm(1_000_001L),
                RateBps.ofMinorUnits(1L),
                RateBps.ofMinorUnits(1L),
                RateBps.ofMinorUnits(0L),
                "market-math-v1"));
  }

  @Test
  void positiveTargetPressureIsClampedBeforeMeanReversion() {
    FillImpactTransitionPolicyV1 positivePolicy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(1_000L),
            "market-math-v1");
    ImpactState before = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);

    ImpactState positive = transition(positivePolicy, before, OrderSide.BUY);

    assertEquals(100L, positive.inventoryPressureBps().minorUnits());
  }

  @Test
  void negativeTargetPressureIsClampedBeforeMeanReversion() {
    FillImpactTransitionPolicyV1 negativePolicy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(-1_000L),
            "market-math-v1");
    ImpactState before = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);

    ImpactState negative = transition(negativePolicy, before, OrderSide.SELL);

    assertEquals(-100L, negative.inventoryPressureBps().minorUnits());
  }

  @Test
  void transitionRejectsDifferentMathematicsVersion() {
    FillImpactTransitionPolicyV1 policy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(1_000_000L),
            RateBps.ofMinorUnits(20L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            "market-math-v2");
    ImpactState before = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);

    assertThrows(IllegalArgumentException.class, () -> transition(policy, before, OrderSide.BUY));
  }

  @Test
  void transitionRejectsAFillTickBeforeTheLastDecayTick() {
    FillImpactTransitionPolicyV1 policy = FillStagedCommitTestFixture.impactPolicy();
    ImpactState base = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);
    final ImpactState before =
        FillStagedCommitTestFixture.impactVariant(
            base,
            base.permanentImpact(),
            base.inventoryPressureBps(),
            1L,
            base.mathAlgorithmVersion());

    assertThrows(IllegalArgumentException.class, () -> transition(policy, before, OrderSide.BUY));
  }

  @Test
  void playerPressureUsesWideProductBeforeDivision() {
    FillImpactTransitionPolicyV1 policy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(1_000_000L),
            RateBps.ofMinorUnits(100_000_000L),
            RateBps.ofMinorUnits(100_000_000L),
            RateBps.ofMinorUnits(0L),
            "market-math-v1");
    ImpactState before =
        ImpactState.create(
            1,
            1,
            FillStagedCommitTestFixture.INSTRUMENT_ID,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100_000_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100_000_000L),
            java.util.Optional.<String>empty(),
            java.util.Optional.<String>empty(),
            0L,
            0L,
            "market-math-v1",
            1L);

    ImpactState after =
        policy.transition(
            before,
            OrderSide.BUY,
            Quantity.ofUnits(Quantity.MAX_UNITS),
            Quantity.ofUnits(Quantity.MAX_UNITS),
            FillStagedCommitTestFixture.PARTICIPANT_HASH,
            "fill-wide-product",
            0L,
            1L,
            RateBps.ofMinorUnits(1L),
            2L);

    assertEquals(100_000_000L, after.inventoryPressureBps().minorUnits());
  }

  @Test
  void liquidityModelSaturatesAndReversesWithoutAStepLimit() {
    FillImpactTransitionPolicyV1 policy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(1_000_000L),
            RateBps.ofBps(400L),
            RateBps.ofBps(400L),
            RateBps.ofMinorUnits(0L),
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION);
    ImpactState before =
        ImpactState.create(
            1,
            1,
            FillStagedCommitTestFixture.INSTRUMENT_ID,
            RateBps.ofMinorUnits(0L),
            RateBps.ofBps(400L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofBps(400L),
            java.util.Optional.<String>empty(),
            java.util.Optional.<String>empty(),
            0L,
            0L,
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION,
            1L);

    ImpactState bought =
        policy.transition(
            before,
            OrderSide.BUY,
            Quantity.ofUnits(1_000_000L),
            Quantity.ofUnits(3_000_000L),
            FillStagedCommitTestFixture.PARTICIPANT_HASH,
            "fill-liquidity-buy",
            0L,
            1L,
            RateBps.ofMinorUnits(0L),
            2L);
    ImpactState sold =
        policy.transition(
            bought,
            OrderSide.SELL,
            Quantity.ofUnits(1_000_000L),
            Quantity.ofUnits(3_000_000L),
            FillStagedCommitTestFixture.PARTICIPANT_HASH,
            "fill-liquidity-sell",
            0L,
            2L,
            RateBps.ofMinorUnits(0L),
            3L);

    assertEquals(999_999L, bought.inventoryPressureBps().minorUnits());
    assertTrue(Math.abs(sold.inventoryPressureBps().minorUnits()) <= 10L);
  }

  private static ImpactState transition(
      FillImpactTransitionPolicyV1 policy, ImpactState before, OrderSide side) {
    return policy.transition(
        before,
        side,
        Quantity.ofUnits(10L),
        Quantity.ofUnits(100L),
        FillStagedCommitTestFixture.PARTICIPANT_HASH,
        side == OrderSide.BUY ? "fill-buy" : "fill-sell",
        0L,
        1L,
        RateBps.ofMinorUnits(1L),
        2L);
  }
}
