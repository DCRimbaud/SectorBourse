/*
 * 测试职责：验证多工具 fill port 的确定性路由和装配校验。
 * 边界：不构造真实 fill；共享屏障或 impact 策略不一致时拒绝路由。
 */
package org.sectorbourse.application.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;

/** 在不构造真实 fill 的前提下保护确定性多工具路由。 */
class RoutedFillStagedCommitExecutionPortV1Test {
  @Test
  void exposesSortedInstrumentsAndRoutesByExplicitKey() {
    ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    FillImpactTransitionPolicyV1 policy = policy();
    FakePort first = new FakePort(barrier, policy);
    FakePort second = new FakePort(barrier, policy);
    Map<String, FillStagedCommitExecutionPortV1> ports =
        new LinkedHashMap<String, FillStagedCommitExecutionPortV1>();
    ports.put("equity:b", second);
    ports.put("equity:a", first);

    RoutedFillStagedCommitExecutionPortV1 routed =
        new RoutedFillStagedCommitExecutionPortV1("equity:b", ports);

    assertEquals("equity:b", routed.primaryInstrumentId());
    assertEquals(Arrays.asList("equity:a", "equity:b"), routed.instrumentIds());
    assertSame(first, routed.lane("equity:a"));
    assertSame(second, routed.lane("equity:b"));
    assertFalse(routed.currentMarketState("missing").isPresent());
    assertSame(barrier, routed.mutationBarrier());
    assertEquals(policy, routed.impactTransitionPolicy().get());
  }

  @Test
  void rejectsEmptyMissingPrimaryBarrierMismatchAndPolicyMismatch() {
    ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    ReentrantMutationBarrierV1 otherBarrier = new ReentrantMutationBarrierV1();
    FillImpactTransitionPolicyV1 policy = policy();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RoutedFillStagedCommitExecutionPortV1(
                "equity:a", Collections.<String, FillStagedCommitExecutionPortV1>emptyMap()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RoutedFillStagedCommitExecutionPortV1(
                "equity:missing",
                Collections.<String, FillStagedCommitExecutionPortV1>singletonMap(
                    "equity:a", new FakePort(barrier, policy))));
    Map<String, FillStagedCommitExecutionPortV1> mixedBarrier =
        new LinkedHashMap<String, FillStagedCommitExecutionPortV1>();
    mixedBarrier.put("equity:a", new FakePort(barrier, policy));
    mixedBarrier.put("equity:b", new FakePort(otherBarrier, policy));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RoutedFillStagedCommitExecutionPortV1("equity:a", mixedBarrier));
    Map<String, FillStagedCommitExecutionPortV1> mixedPolicy =
        new LinkedHashMap<String, FillStagedCommitExecutionPortV1>();
    mixedPolicy.put("equity:a", new FakePort(barrier, policy));
    mixedPolicy.put("equity:b", new FakePort(barrier, otherPolicy()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RoutedFillStagedCommitExecutionPortV1("equity:a", mixedPolicy));
    assertThrows(IllegalArgumentException.class, () -> routed(barrier, policy).lane("missing"));
  }

  private static RoutedFillStagedCommitExecutionPortV1 routed(
      MutationBarrierV1 barrier, FillImpactTransitionPolicyV1 policy) {
    return new RoutedFillStagedCommitExecutionPortV1(
        "equity:a",
        Collections.<String, FillStagedCommitExecutionPortV1>singletonMap(
            "equity:a", new FakePort(barrier, policy)));
  }

  private static FillImpactTransitionPolicyV1 policy() {
    return FillImpactTransitionPolicyV1.create(
        org.sectorbourse.contracts.market.RatePpm.ofUnitInterval(500_000L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(100L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(100L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(0L),
        "test-math-v1");
  }

  private static FillImpactTransitionPolicyV1 otherPolicy() {
    return FillImpactTransitionPolicyV1.create(
        org.sectorbourse.contracts.market.RatePpm.ofUnitInterval(400_000L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(100L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(100L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(0L),
        "test-math-v1");
  }

  private static final class FakePort implements FillStagedCommitExecutionPortV1 {
    private final MutationBarrierV1 barrier;
    private final FillImpactTransitionPolicyV1 policy;

    private FakePort(MutationBarrierV1 barrier, FillImpactTransitionPolicyV1 policy) {
      this.barrier = barrier;
      this.policy = policy;
    }

    @Override
    public FillStagedCommitResultV1 commit(
        FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant) {
      throw new UnsupportedOperationException();
    }

    @Override
    public FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 permit) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<FillStagedCommitMarketStateV1> currentMarketState() {
      return Optional.empty();
    }

    @Override
    public Optional<FillImpactTransitionPolicyV1> impactTransitionPolicy() {
      return Optional.of(policy);
    }

    @Override
    public Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
      return Optional.empty();
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }
}
