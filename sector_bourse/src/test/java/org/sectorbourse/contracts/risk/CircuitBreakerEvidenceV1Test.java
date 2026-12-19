/*
 * 职责：验证熔断证据契约的可选字段、模式优先级和失败关闭边界。
 * 边界：不启动游戏，不读取原生 handle，只测试不可变 Java 契约。
 */
package org.sectorbourse.contracts.risk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CircuitBreakerEvidenceV1Test {
  @Test
  void acceptsClosedNormalEvidence() {
    CircuitBreakerEvidenceV1 evidence = evidence(CircuitBreakerModeV1.NORMAL, false, false, false);

    assertEquals("equity:test", evidence.instrumentId());
    assertEquals(8L, evidence.evaluationDay());
    assertEquals(40L, evidence.evaluationTick());
    assertEquals(6_000_000L, evidence.abnormalTickMoveBpsRaw());
    assertEquals(3, evidence.volatilityMultiple());
    assertEquals(20, evidence.volatilityLookbackTicks());
    assertEquals(3, evidence.recentMoveSampleCount());
    assertTrue(evidence.lastAcceptedRiskPriceRaw().isPresent());
    assertFalse(evidence.currentlyPaused());
    assertFalse(evidence.currentlyDailyLimited());
    assertFalse(evidence.currentlyInCooldown());
  }

  @Test
  void rejectsModeFlagDisagreement() {
    assertThrows(
        IllegalArgumentException.class,
        () -> evidence(CircuitBreakerModeV1.NORMAL, true, false, false));
    assertThrows(
        IllegalArgumentException.class,
        () -> evidence(CircuitBreakerModeV1.PAUSED, false, false, false));
  }

  @Test
  void rejectsInvalidOptionalSentinelAndPolicyOrdering() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CircuitBreakerEvidenceV1(
                "equity:test",
                8L,
                40L,
                1,
                CircuitBreakerEvidenceV1.RETAIL_POLICY_ID,
                1,
                6_000_000L,
                3,
                20,
                3L,
                12_000_000L,
                25_000_000L,
                3L,
                40L,
                8L,
                39L,
                100_000L,
                99_000L,
                101_000L,
                100_500L,
                100_000L,
                0,
                0L,
                -2L,
                -1L,
                -1L,
                -1L,
                false,
                false,
                false,
                CircuitBreakerModeV1.NORMAL));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CircuitBreakerEvidenceV1(
                "equity:test",
                8L,
                40L,
                1,
                CircuitBreakerEvidenceV1.RETAIL_POLICY_ID,
                1,
                12_000_000L,
                3,
                20,
                3L,
                12_000_000L,
                25_000_000L,
                3L,
                40L,
                8L,
                39L,
                100_000L,
                99_000L,
                101_000L,
                100_500L,
                100_000L,
                0,
                0L,
                -1L,
                -1L,
                -1L,
                -1L,
                false,
                false,
                false,
                CircuitBreakerModeV1.NORMAL));
  }

  private static CircuitBreakerEvidenceV1 evidence(
      CircuitBreakerModeV1 mode, boolean paused, boolean dailyLimited, boolean cooldown) {
    return new CircuitBreakerEvidenceV1(
        "equity:test",
        8L,
        40L,
        1,
        CircuitBreakerEvidenceV1.RETAIL_POLICY_ID,
        1,
        6_000_000L,
        3,
        20,
        3L,
        12_000_000L,
        25_000_000L,
        3L,
        40L,
        8L,
        39L,
        100_000L,
        99_000L,
        101_000L,
        100_500L,
        100_000L,
        3,
        2_000_000L,
        1_000_000L,
        paused ? 43L : -1L,
        dailyLimited ? 8L : -1L,
        cooldown ? 11L : -1L,
        paused,
        dailyLimited,
        cooldown,
        mode);
  }
}
