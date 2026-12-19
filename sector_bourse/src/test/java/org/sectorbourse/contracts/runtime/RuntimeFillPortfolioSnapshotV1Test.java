// 保护多品种成交组合快照的确定性：通道按品种标识排序、显式主品种保持引用不变、状态哈希可复现。
// 验证失败语义：空映射、主品种缺失、跨交易日混入、影响策略不一致均必须拒绝构造。
// 若排序或哈希漂移，优先排查品种标识比较与快照捕获路径。

package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护确定性多品种成交快照组合。 */
class RuntimeFillPortfolioSnapshotV1Test {
  @Test
  void sortsLanesAndRetainsExplicitPrimaryAndStableHash() {
    RuntimeFillSnapshotV1 first = fillSnapshot("equity:a", 100L, policy(500_000L));
    RuntimeFillSnapshotV1 second = fillSnapshot("equity:b", 100L, policy(500_000L));
    Map<String, RuntimeFillSnapshotV1> source = new LinkedHashMap<String, RuntimeFillSnapshotV1>();
    source.put("equity:b", second);
    source.put("equity:a", first);

    RuntimeFillPortfolioSnapshotV1 portfolio =
        new RuntimeFillPortfolioSnapshotV1("equity:b", source);
    RuntimeFillPortfolioSnapshotV1 same = new RuntimeFillPortfolioSnapshotV1("equity:b", source);

    assertEquals(Arrays.asList("equity:a", "equity:b"), portfolio.instrumentIds());
    assertSame(second, portfolio.primary());
    assertSame(first, portfolio.markets().get("equity:a"));
    assertEquals(portfolio, same);
    assertEquals(portfolio.stateHash(), same.stateHash());
  }

  @Test
  void rejectsEmptyMissingPrimaryCrossDayAndPolicyMismatch() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillPortfolioSnapshotV1(
                "equity:a", Collections.<String, RuntimeFillSnapshotV1>emptyMap()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillPortfolioSnapshotV1(
                "equity:missing",
                Collections.singletonMap(
                    "equity:a", fillSnapshot("equity:a", 100L, policy(500_000L)))));

    Map<String, RuntimeFillSnapshotV1> crossDay =
        new LinkedHashMap<String, RuntimeFillSnapshotV1>();
    crossDay.put("equity:a", fillSnapshot("equity:a", 100L, policy(500_000L)));
    crossDay.put("equity:b", fillSnapshot("equity:b", 101L, policy(500_000L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RuntimeFillPortfolioSnapshotV1("equity:a", crossDay));

    Map<String, RuntimeFillSnapshotV1> mixedPolicy =
        new LinkedHashMap<String, RuntimeFillSnapshotV1>();
    mixedPolicy.put("equity:a", fillSnapshot("equity:a", 100L, policy(500_000L)));
    mixedPolicy.put("equity:b", fillSnapshot("equity:b", 100L, policy(400_000L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RuntimeFillPortfolioSnapshotV1("equity:a", mixedPolicy));
  }

  private static RuntimeFillSnapshotV1 fillSnapshot(
      String instrumentId, long dayId, FillImpactTransitionPolicyV1 policy) {
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "runtime-" + instrumentId.replace(':', '-'),
            GenerationId.of(1L),
            instrumentId,
            dayId,
            8,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_990L),
            Price.ofRaw(100_010L),
            800L,
            100L,
            800L,
            policy,
            reservationPolicy(),
            Collections.emptyList());
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      return runtime.captureStateSnapshot().fills();
    }
  }

  private static FillImpactTransitionPolicyV1 policy(long retentionPpm) {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(retentionPpm),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "portfolio-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }
}
