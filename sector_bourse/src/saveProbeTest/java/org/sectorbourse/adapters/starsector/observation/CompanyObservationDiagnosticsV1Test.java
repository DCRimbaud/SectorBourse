/*
 * 测试职责：验证公司日契约诊断只依据 Rust 返回的分类事实统计商品锚，不自行重算业务资格。
 * 边界：只构造内存分类对象，不读取游戏 API、存档、日志文件或原生运行时。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;

class CompanyObservationDiagnosticsV1Test {
  @Test
  void countsAnchoredClassificationsWithoutRecomputingEligibility() {
    EconomySectorClassificationBatchV1 batch =
        batch(
            classification("market-a", true, '1'),
            classification("mobile-a", true, '2'),
            classification("mobile-b", false, '3'));

    assertEquals(2, CompanyObservationDiagnosticsV1.anchorClassificationCount(batch));
    assertTrue(
        CompanyObservationDiagnosticsV1.hasMobileAnchor(
            batch, new HashSet<String>(Arrays.asList("mobile-a"))));
    assertFalse(
        CompanyObservationDiagnosticsV1.hasMobileAnchor(
            batch, new HashSet<String>(Arrays.asList("mobile-b"))));
    assertFalse(
        CompanyObservationDiagnosticsV1.hasMobileAnchor(
            batch, new HashSet<String>(Arrays.asList("absent"))));
  }

  private static EconomySectorClassificationBatchV1 batch(
      EconomySectorClassificationV1... classifications) {
    return EconomySectorClassificationBatchV1.fromAuthoritativeFields(
        Arrays.asList(classifications), repeat('a', 64), repeat('b', 64));
  }

  private static EconomySectorClassificationV1 classification(
      String marketId, boolean anchored, char hashSeed) {
    EconomyCommodityObservationV1 commodity =
        EconomyCommodityObservationV1.fromAuthoritativeFields(
            "ore",
            "ore",
            Optional.of("Ore"),
            OptionalLong.of(100L),
            Collections.<String>emptyList(),
            anchored
                ? Collections.singletonList("commodity_anchor")
                : Collections.<String>emptyList(),
            repeat(hashSeed, 64));
    EconomyIndustryObservationV1 observation =
        EconomyIndustryObservationV1.fromAuthoritativeFields(
            marketId,
            "hegemony",
            "hegemony",
            "mining",
            "mining",
            Optional.of("Mining"),
            OptionalLong.of(10L),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(1_000L),
            OptionalLong.of(200L),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.singletonList(commodity),
            repeat(hashSeed, 64));
    return EconomySectorClassificationV1.fromAuthoritativeFields(
        observation,
        EconomyClassificationStatusV1.CLASSIFIED,
        Optional.of(
            EconomySectorDefinitionV1.fromAuthoritativeFields(
                "mining", EconomySectorRoleV1.PRODUCTIVE, repeat(hashSeed, 64))),
        Optional.of("rule-mining"),
        Collections.singletonList("rule-mining"),
        EconomyAggregationKeyV1.fromCanonicalFields(
            EconomyAggregationKindV1.FACTION_SECTOR,
            "hegemony",
            "hegemony",
            "mining",
            repeat(hashSeed, 64)),
        repeat(hashSeed, 64));
  }

  private static String repeat(char value, int count) {
    char[] output = new char[count];
    Arrays.fill(output, value);
    return new String(output);
  }
}
