// 锁定确定性 tick 分配策略与曲线的契约：黄金哈希稳定、单位区间边界与不支持的算法被拒绝。
// 保护不变量：曲线单调递增、每个预算单位守恒、逐 tick 差分与累计值一致，同策略可重放。
// 保护不变量：曲线构造拒绝长度不符、差分错误与累计不匹配，哈希验证器能发现反射篡改的存储哈希。
// 保护不变量：策略与曲线哈希与流动性日状态中的不透明引用对齐并通过离线市场验证。
// 失败诊断方向：黄金哈希漂移说明分配算法或规范化编码被改动，需确认是否为有意变更。

package org.sectorbourse.contracts.market.allocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对确定性 tick 分配策略与曲线的契约与代数测试。 */
class TickAllocationContractTest {
  private static final String GOLDEN_POLICY_HASH =
      "2e55974e53fd21d717216b0bb0910b1e88fe5d34f5299ebb497aceede004e0ed";
  private static final String GOLDEN_CURVE_HASH =
      "3f25a1bf84daafdc2e630f0c0dd341db00931eb24e13e04ddb48954a32bf4352";

  @Test
  void fixedGoldenPolicyAndCurveHashesRemainStable() {
    TickAllocationPolicyV1 policy = policy(RatePpm.ofUnitInterval(250000L));
    TickAllocationCurveV1 curve = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(100000L));

    assertEquals(GOLDEN_POLICY_HASH, policy.policyHash());
    assertEquals(GOLDEN_CURVE_HASH, curve.curveHash());
  }

  @Test
  void rejectsUnitIntervalBoundariesAndUnsupportedAlgorithm() {
    assertThrows(IllegalArgumentException.class, () -> policy(RatePpm.ofPpm(-1L)));
    assertThrows(IllegalArgumentException.class, () -> policy(RatePpm.ofPpm(1000001L)));
    assertThrows(IllegalArgumentException.class, () -> policyWithTicks(0));
    assertEquals(1024, policyWithTicks(1024).ticksPerDay());
    assertThrows(IllegalArgumentException.class, () -> policyWithTicks(1025));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TickAllocationPolicyV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "stock-001",
                0L,
                "0000000001",
                12,
                1L,
                "unsupported-cdf",
                42L,
                RatePpm.ofUnitInterval(0L)));
  }

  @Test
  void derivesMonotonicIntegerCurveAndConservesEveryBudgetUnit() {
    TickAllocationPolicyV1 policy = policy(RatePpm.ofUnitInterval(0L));
    TickAllocationCurveV1 curve = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(101L));

    List<RatePpm> normalized = curve.normalizedCumulativeAllocationPpm();
    assertEquals(policy.ticksPerDay(), normalized.size());
    long previousWeight = -1L;
    for (RatePpm value : normalized) {
      assertTrue(value.ppm() >= previousWeight);
      previousWeight = value.ppm();
    }
    assertEquals(RatePpm.UNIT_INTERVAL_MAX_PPM, previousWeight);
    assertEquals(policy.ticksPerDay(), curve.tickCumulativeBudget().size());
    assertEquals(policy.ticksPerDay(), curve.tickBudget().size());
    assertEquals(101L, curve.tickCumulativeBudget().get(policy.ticksPerDay() - 1).units());
    assertEquals(101L, sum(curve.tickBudget()));
    assertEquals(curve.tickBudget().get(0).units(), curve.tickCumulativeBudget().get(0).units());
    for (int tick = 1; tick < policy.ticksPerDay(); tick++) {
      assertEquals(
          curve.tickCumulativeBudget().get(tick).units()
              - curve.tickCumulativeBudget().get(tick - 1).units(),
          curve.tickBudget().get(tick).units());
    }
    assertTrue(TickAllocationHashVerifier.verifyPolicy(policy).match());
    assertTrue(TickAllocationHashVerifier.verifyCurve(curve).match());
  }

  @Test
  void samePolicyIsReplayableAndShareFactorChangesTheShape() {
    TickAllocationPolicyV1 policy = policy(RatePpm.ofUnitInterval(0L));
    TickAllocationCurveV1 first = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(1000000L));
    TickAllocationCurveV1 second = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(1000000L));
    TickAllocationCurveV1 shaped =
        TickAllocationCurveV1.derive(
            policy(RatePpm.ofUnitInterval(1000000L)), Quantity.ofUnits(1000000L));

    assertEquals(first.tickCumulativeBudget(), second.tickCumulativeBudget());
    assertEquals(first.curveHash(), second.curveHash());
    assertNotEquals(
        first.normalizedCumulativeAllocationPpm(), shaped.normalizedCumulativeAllocationPpm());
  }

  @Test
  void rejectsArrayLengthDifferenceLastValueAndCumulativeMismatch() {
    TickAllocationPolicyV1 policy = policy(RatePpm.ofUnitInterval(100000L));
    TickAllocationCurveV1 valid = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(1000L));

    List<Quantity> shortList =
        new ArrayList<Quantity>(valid.tickCumulativeBudget().subList(0, policy.ticksPerDay() - 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TickAllocationCurveV1.create(
                policy, shortList, valid.tickBudget().subList(0, shortList.size())));

    List<Quantity> wrongDifference = new ArrayList<Quantity>(valid.tickBudget());
    wrongDifference.set(0, Quantity.ofUnits(wrongDifference.get(0).units() + 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> TickAllocationCurveV1.create(policy, valid.tickCumulativeBudget(), wrongDifference));

    List<Quantity> wrongCumulative = new ArrayList<Quantity>(valid.tickCumulativeBudget());
    wrongCumulative.set(
        0,
        Quantity.ofUnits(
            Math.min(wrongCumulative.get(1).units(), wrongCumulative.get(0).units() + 1L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> TickAllocationCurveV1.create(policy, wrongCumulative, valid.tickBudget()));
  }

  @Test
  void hashVerifierDetectsReflectiveStoredHashTampering() throws Exception {
    TickAllocationPolicyV1 policy = policy(RatePpm.ofUnitInterval(250000L));
    TickAllocationCurveV1 curve = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(5000L));

    setField(policy, "policyHash", repeat('0'));
    setField(curve, "curveHash", repeat('1'));

    assertFalse(TickAllocationHashVerifier.verifyPolicy(policy).match());
    assertFalse(TickAllocationHashVerifier.verifyCurve(curve).match());
  }

  @Test
  void policyAndCurveHashesAlignWithOpaqueLiquidityDayStateReferences() {
    TickAllocationPolicyV1 policy = policy(RatePpm.ofUnitInterval(750000L));
    TickAllocationCurveV1 curve = TickAllocationCurveV1.derive(policy, Quantity.ofUnits(20000L));
    ParticipantOpenInput open = participantOpen();
    LiquidityDayState day =
        LiquidityDayState.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            policy.instrumentId(),
            policy.dayId(),
            policy.generationId(),
            1L,
            repeat('2'),
            open.inputId(),
            open.inputHash(),
            Quantity.ofUnits(50000L),
            policy.ticksPerDay(),
            policy.tickAllocationPolicyVersion(),
            policy.policyHash(),
            curve.tickCumulativeBudget(),
            curve.tickBudget(),
            curve.curveHash(),
            RatePpm.ofUnitInterval(200000L),
            curve.dailyPlayerBudget(),
            Quantity.ofUnits(0L),
            zeros(policy.ticksPerDay()),
            0L,
            0L,
            1L);

    assertEquals(policy.policyHash(), day.tickAllocationPolicyHash());
    assertEquals(curve.curveHash(), day.tickAllocationCurveHash());
    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        MarketObjectHashVerifier.verifyLiquidityDayState(day).status());
  }

  private static TickAllocationPolicyV1 policy(RatePpm tickShareFactor) {
    return policyWithTicksAndShare(12, tickShareFactor);
  }

  private static TickAllocationPolicyV1 policyWithTicks(int ticksPerDay) {
    return policyWithTicksAndShare(ticksPerDay, RatePpm.ofUnitInterval(0L));
  }

  private static TickAllocationPolicyV1 policyWithTicksAndShare(
      int ticksPerDay, RatePpm tickShareFactor) {
    return TickAllocationPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "stock-001",
        0L,
        "0000000001",
        ticksPerDay,
        1L,
        TickAllocationPolicyV1.SUPPORTED_CDF_ALGORITHM_VERSION,
        42L,
        tickShareFactor);
  }

  private static ParticipantOpenInput participantOpen() {
    return ParticipantOpenInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "open-001",
        "stock-001",
        repeat('1'),
        0L,
        "0000000001",
        42L,
        repeat('2'),
        1L,
        1L,
        repeat('3'),
        Optional.empty(),
        repeat('4'),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        RatePpm.ofUnitInterval(200000L),
        RatePpm.ofUnitInterval(200000L),
        RatePpm.ofUnitInterval(200000L),
        RateBps.ofMinorUnits(0L),
        RatePpm.ofUnitInterval(500000L),
        RatePpm.ofUnitInterval(100000L),
        Quantity.ofUnits(1000L),
        DataQuality.VALID);
  }

  private static List<Quantity> zeros(int count) {
    List<Quantity> values = new ArrayList<Quantity>(count);
    for (int index = 0; index < count; index++) {
      values.add(Quantity.ofUnits(0L));
    }
    return values;
  }

  private static long sum(List<Quantity> values) {
    long total = 0L;
    for (Quantity value : values) {
      total += value.units();
    }
    return total;
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static void setField(Object target, String name, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(name);
    field.setAccessible(true);
    field.set(target, value);
  }
}
