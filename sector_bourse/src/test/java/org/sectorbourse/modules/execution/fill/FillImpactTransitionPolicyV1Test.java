/*
 * 职责：验证成交冲击策略值对象的规范哈希、参数围栏和不可变相等语义。
 * 边界：冲击状态转移数学由 Rust sxb-market 与 ABI108 测试覆盖，本测试不保留 Java 算法副本。
 */
package org.sectorbourse.modules.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 成交冲击策略值对象的规范哈希与参数校验测试。 */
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
}
