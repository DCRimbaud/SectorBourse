/*
 * 测试职责：验证结构化停产成本提供者的冲突/异常边界，以及分类器对扩展字段的透传。
 * 边界：只使用代理与不可变观察值，不启动游戏或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;

class StarsectorIndustryDisruptionObservationTest {
  @Test
  void registryMergesAgreeingProvidersAndFailsClosedOnConflictOrFailure() {
    StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 first =
        StarsectorIndustryDisruptionEvidenceRegistryV1.register(
            "test.industry-costs.a",
            ignored ->
                StarsectorIndustryDisruptionEvidenceV1.of(
                    OptionalLong.of(100L), OptionalLong.of(200L)));
    try {
      StarsectorIndustryDisruptionEvidenceV1 single =
          StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
      assertEquals(OptionalLong.of(100L), single.permanentDamageMinorUnits());
      assertEquals(OptionalLong.of(200L), single.restartCostMinorUnits());

      StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 second =
          StarsectorIndustryDisruptionEvidenceRegistryV1.register(
              "test.industry-costs.b",
              ignored ->
                  StarsectorIndustryDisruptionEvidenceV1.of(
                      OptionalLong.of(101L), OptionalLong.of(200L)));
      try {
        StarsectorIndustryDisruptionEvidenceV1 conflicted =
            StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
        assertFalse(conflicted.permanentDamageMinorUnits().isPresent());
        assertEquals(OptionalLong.of(200L), conflicted.restartCostMinorUnits());
      } finally {
        second.close();
      }
    } finally {
      first.close();
    }

    StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 failing =
        StarsectorIndustryDisruptionEvidenceRegistryV1.register(
            "test.industry-costs.failure",
            ignored -> {
              throw new IllegalStateException("structured provider failed");
            });
    try {
      StarsectorIndustryDisruptionEvidenceV1 unavailable =
          StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
      assertFalse(unavailable.permanentDamageMinorUnits().isPresent());
      assertFalse(unavailable.restartCostMinorUnits().isPresent());
    } finally {
      failing.close();
    }
  }

  @Test
  void classifierCarriesOnlyExplicitStructuredCostsIntoEconomicObservation() {
    GameIndustryObservation explicit =
        new GameIndustryObservation(
            "heavy-industry",
            "Heavy Industry",
            "core",
            Collections.<String>emptyList(),
            true,
            false,
            false,
            false,
            true,
            false,
            false,
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            OptionalLong.of(500L),
            OptionalLong.of(300L));
    GameIndustryObservation legacy =
        new GameIndustryObservation(
            "heavy-industry",
            "Heavy Industry",
            "core",
            Collections.<String>emptyList(),
            true,
            false,
            false,
            false,
            true,
            false,
            false,
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList());
    assertFalse(legacy.permanentDamageMinorUnits().isPresent());
    assertNotEquals(explicit.sourceHash(), legacy.sourceHash());

    GameMarketObservation market = market(explicit);
    StarsectorEconomyClassifierAdapter adapter =
        new StarsectorEconomyClassifierAdapter(
            (marketTotal, industryValues) -> industryValues,
            (observations, providers, includeDefaults) -> unclassified(observations));
    EconomySectorClassificationBatchV1 batch = adapter.classify(Collections.singletonList(market));
    EconomyIndustryObservationV1 economic = batch.results().get(0).observation();
    assertEquals(OptionalLong.of(500L), economic.permanentDamageMinorUnits());
    assertEquals(OptionalLong.of(300L), economic.restartCostMinorUnits());

    GameMarketObservation legacyMarket = market(legacy);
    EconomyIndustryObservationV1 legacyEconomic =
        adapter.classify(Collections.singletonList(legacyMarket)).results().get(0).observation();
    assertFalse(legacyEconomic.permanentDamageMinorUnits().isPresent());
    assertFalse(legacyEconomic.restartCostMinorUnits().isPresent());
  }

  private static GameMarketObservation market(GameIndustryObservation industry) {
    return new GameMarketObservation(
        "market-a",
        "Market A",
        "hegemony",
        "Hegemony",
        5,
        false,
        OptionalLong.of(50_000L),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.of(30_000L),
        OptionalLong.of(10_000L),
        Collections.<String>emptyList(),
        Collections.singletonList("Heavy Industry"),
        Collections.singletonList("heavy-industry"),
        0,
        Collections.singletonList(industry),
        Collections.emptyList());
  }

  private static EconomySectorClassificationBatchV1 unclassified(
      List<EconomyIndustryObservationV1> observations) {
    List<EconomySectorClassificationV1> results =
        new ArrayList<EconomySectorClassificationV1>(observations.size());
    for (EconomyIndustryObservationV1 observation : observations) {
      results.add(
          EconomySectorClassificationV1.unclassified(
              observation,
              EconomyAggregationKeyV1.forUnclassifiedIndustry(
                  observation.factionId(), observation.industryId())));
    }
    return new EconomySectorClassificationBatchV1(results);
  }
}
