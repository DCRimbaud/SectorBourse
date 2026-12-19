/*
 * 测试职责：覆盖 runtime 组件身份、单/多 lane 摘要向量、乱序输入与未绑定端口失败边界。
 * 边界：使用测试参考端口，不加载原生 DLL，也不依赖游戏进程或正式存档。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.application.company.CompanyCatalogIdentityMigrationServiceV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

class CoreSessionRuntimeCompositionIdentityV1Test {
  private static final GenerationId GENERATION = GenerationId.of(1L);

  @Test
  void singleAndMultiLaneIdentityMatchFrozenSha256Vectors() {
    FillStagedCommitMarketStateV1 a = marketState("equity:a");
    FillStagedCommitMarketStateV1 b = marketState("equity:b");
    FillImpactTransitionPolicyV1 impactPolicy = impactPolicy();
    OrderReservationPolicyV1 reservationPolicy = reservationPolicy();

    SessionRuntimeIdentityV1 single =
        CoreSessionRuntimeCompositionIdentityV1.derive(
            TestRuntimeCompositionIdentityPortV1.INSTANCE,
            "runtime-vector-single",
            GENERATION,
            Collections.singletonMap("equity:a", a),
            impactPolicy,
            reservationPolicy,
            new MarketRuntimeConfigurationV1("equity:a", true, 256, true, false));
    assertEquals(
        "11b54d7e07550acd6daffce82f1c0bff2cb75f4880560b6aeadeb96954865681",
        single.compositionHash());
    List<String> singleComponents = new ArrayList<String>();
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      singleComponents.add(single.componentId(component));
    }
    assertEquals(
        Arrays.asList(
            "runtime-vector-single/LEDGER",
            "runtime-vector-single/LEDGER_STAGING",
            "runtime-vector-single/ACCOUNT_READ_MODEL",
            "runtime-vector-single/POSITION_LOTS",
            "runtime-vector-single/CASH_ORDERS",
            "runtime-vector-single/FILL_COMMITS",
            "runtime-vector-single/MARKET_QUOTES",
            "runtime-vector-single/EXECUTION_PLANNER",
            "runtime-vector-single/TRADING_APPLICATION",
            "runtime-vector-single/COMPANY_LIFECYCLE",
            "runtime-vector-single/TERMINATION_COMPANY_LIFECYCLE",
            "runtime-vector-single/TERMINATION_EVIDENCE"),
        singleComponents);

    Map<String, FillStagedCommitMarketStateV1> unordered =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    unordered.put("equity:b", b);
    unordered.put("equity:a", a);
    SessionRuntimeIdentityV1 multi =
        CoreSessionRuntimeCompositionIdentityV1.derive(
            TestRuntimeCompositionIdentityPortV1.INSTANCE,
            "runtime-vector-multi",
            GENERATION,
            unordered,
            impactPolicy,
            reservationPolicy,
            new MarketRuntimeConfigurationV1("equity:a", true, 2, true, false));
    assertEquals(
        "a0e6e1fea662a46d06a35680f8cd517c1d285d8f5ed16bdce22edcfeae38fb39",
        multi.compositionHash());
  }

  @Test
  void builderRequiresExplicitBoundCompositionIdentityPort() {
    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                CoreSessionRuntime.builder()
                    .withRuntimeId("runtime-unbound")
                    .withGenerationId(GENERATION)
                    .withInitialMarketState(marketState("equity:a"))
                    .withImpactTransitionPolicy(impactPolicy())
                    .withReservationPolicy(reservationPolicy())
                    .build());
    assertEquals("runtime composition identity port is unbound", failure.getMessage());

    IllegalStateException recoveredFailure =
        assertThrows(
            IllegalStateException.class,
            () ->
                CompanyCatalogIdentityMigrationServiceV1.PortV1.unbound()
                    .recoverPortfolioCompositionHash(
                        null, null, null, null, null, Collections.<String>emptyList()));
    assertEquals("runtime composition identity port is unbound", recoveredFailure.getMessage());
  }

  @Test
  void explicitPortBuilderProducesFrozenRuntimeIdentity() {
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withRuntimeId("runtime-vector-single")
            .withGenerationId(GENERATION)
            .withInitialMarketState(marketState("equity:a"))
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(reservationPolicy())
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(
          "11b54d7e07550acd6daffce82f1c0bff2cb75f4880560b6aeadeb96954865681",
          runtime.identity().compositionHash());
      assertEquals(
          "runtime-vector-single/LEDGER",
          runtime.identity().componentId(SessionRuntimeComponentV1.LEDGER));
    } finally {
      runtime.close();
    }
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "runtime-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static FillStagedCommitMarketStateV1 marketState(String instrumentId) {
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            instrumentId,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            "market-math-v1",
            1L);
    List<Quantity> budgets =
        Arrays.asList(
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L));
    List<Quantity> cumulative =
        Arrays.asList(
            Quantity.ofUnits(100L),
            Quantity.ofUnits(200L),
            Quantity.ofUnits(300L),
            Quantity.ofUnits(400L));
    List<Quantity> consumed =
        Arrays.asList(
            Quantity.ofUnits(0L), Quantity.ofUnits(0L), Quantity.ofUnits(0L), Quantity.ofUnits(0L));
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            instrumentId,
            7L,
            GENERATION.value(),
            1L,
            repeat('c'),
            "participant-open",
            repeat('f'),
            Quantity.ofUnits(400L),
            4,
            1L,
            repeat('d'),
            cumulative,
            budgets,
            repeat('e'),
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(400L),
            Quantity.ofUnits(0L),
            consumed,
            0L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            instrumentId,
            0L,
            7L,
            GENERATION.value(),
            Price.ofRaw(100_000L),
            Price.ofRaw(99_500L),
            Price.ofRaw(100_500L),
            RateBps.ofMinorUnits(1_000_000L),
            RateBps.ofMinorUnits(1_000_000L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(400L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(400L),
            Quantity.ofUnits(0L),
            impact.permanentImpact(),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            impact.inventoryPressureBps(),
            RateBps.ofMinorUnits(100L),
            impact.stateVersion(),
            impact.impactStateHash(),
            1L,
            repeat('c'),
            repeat('b'),
            "participant-open",
            repeat('f'),
            "participant-liquidity",
            repeat('a'),
            1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        Price.ofRaw(100_000L));
  }

  private static String repeat(char character) {
    StringBuilder value = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      value.append(character);
    }
    return value.toString();
  }
}
