// 锁定行业观察与板块分类契约：原始证据无损保留，标签与商品按规范排序。
// 判定标准只负责规范化和携带谓词；匹配语义归 Rust 分类 owner，空谓词集的规则必须被拒绝。
// 聚合键忽略派系大小写但不忽略板块范围；板块标识必须是可投影的稳定小写短横线串。
// 分类必须拒绝来自其他派系的聚合键，批量分类必须拒绝重复的行业来源身份。
// 失败诊断方向：证据丢失、排序漂移或跨派系校验放宽时立即报错。

package org.sectorbourse.contracts.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** 针对无损原始证据、判定标准语义和规范哈希的契约测试。 */
class EconomySectorContractTest {
  @Test
  void observationPreservesAbsentQuantityAndSortsCommodities() {
    EconomyIndustryObservationV1 observation =
        observation(
            Optional.<String>empty(),
            OptionalLong.empty(),
            Arrays.asList("Structure", "mod_specific"),
            Collections.singletonList("Unknown"),
            Arrays.asList(commodity("zeta", null, null), commodity("alpha", "Alpha", 7L)));

    assertFalse(observation.sourceQuantity().isPresent());
    assertFalse(observation.industryName().isPresent());
    assertEquals(Arrays.asList("mod_specific", "structure"), observation.tags());
    assertEquals(Arrays.asList("unknown"), observation.categories());
    assertEquals("alpha", observation.commodities().get(0).commodityId());
    assertEquals("zeta", observation.commodities().get(1).commodityId());
    assertFalse(observation.commodities().get(1).sourceQuantity().isPresent());
    assertEquals(64, observation.observationHash().length());
  }

  @Test
  void criteriaNormalizeAndDeduplicateTokensForRustMatching() {
    EconomyRuleCriteriaV1 criteria =
        criteria(
            Arrays.asList("Custom_Academy", "custom_academy"),
            Arrays.asList("Industrial", "industrial"),
            Arrays.asList("Processing", "processing"),
            Arrays.asList("Custom_Parts", "custom_parts"),
            Arrays.asList("Manufactured", "manufactured"),
            Arrays.asList("Components", "components"));

    assertEquals(Collections.singletonList("custom_academy"), criteria.industryIds());
    assertEquals(Collections.singletonList("industrial"), criteria.industryTags());
    assertEquals(Collections.singletonList("processing"), criteria.industryCategories());
    assertEquals(Collections.singletonList("custom_parts"), criteria.commodityIds());
    assertEquals(Collections.singletonList("manufactured"), criteria.commodityTags());
    assertEquals(Collections.singletonList("components"), criteria.commodityCategories());
  }

  @Test
  void ruleRejectsAnEmptyPredicateSet() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new EconomySectorRuleV1(
                "empty",
                1,
                EconomyRuleCriteriaV1.empty(),
                new EconomySectorDefinitionV1("services", EconomySectorRoleV1.SERVICES)));
  }

  @Test
  void aggregationIdentityIgnoresOriginalFactionCaseButNotScope() {
    EconomyAggregationKeyV1 first =
        EconomyAggregationKeyV1.forFactionSector("Faction-A", "Agriculture");
    EconomyAggregationKeyV1 same =
        EconomyAggregationKeyV1.forFactionSector("faction-a", "agriculture");
    EconomyAggregationKeyV1 otherSector =
        EconomyAggregationKeyV1.forFactionSector("faction-a", "mining");

    assertEquals(first.keyHash(), same.keyHash());
    assertFalse(first.keyHash().equals(otherSector.keyHash()));
  }

  @Test
  void sectorIdentityMustBeAProjectableStableSlug() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new EconomySectorDefinitionV1("energy services", EconomySectorRoleV1.SERVICES));
    assertThrows(
        IllegalArgumentException.class,
        () -> EconomyAggregationKeyV1.forFactionSector("hegemony", "2d-printing"));
  }

  @Test
  void classificationRejectsAggregationKeyFromAnotherFaction() {
    EconomyIndustryObservationV1 observation =
        observation(
            Optional.of("Arc Smelter"),
            OptionalLong.empty(),
            Collections.singletonList("refining"),
            Collections.singletonList("processing"),
            Collections.emptyList());
    EconomyAggregationKeyV1 otherFaction =
        EconomyAggregationKeyV1.forFactionSector("persean", "refining");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            EconomySectorClassificationV1.classified(
                observation,
                new EconomySectorDefinitionV1("refining", EconomySectorRoleV1.PROCESSING),
                "rule-refining",
                Collections.singletonList("rule-refining"),
                otherFaction));
  }

  @Test
  void classificationBatchRejectsDuplicateIndustrySourceIdentity() {
    EconomyIndustryObservationV1 observation =
        observation(
            Optional.of("Arc Smelter"),
            OptionalLong.empty(),
            Collections.singletonList("refining"),
            Collections.singletonList("processing"),
            Collections.emptyList());
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("refining", EconomySectorRoleV1.PROCESSING),
            "rule-refining",
            Collections.singletonList("rule-refining"),
            EconomyAggregationKeyV1.forFactionSector("Faction-A", "refining"));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new EconomySectorClassificationBatchV1(Arrays.asList(classification, classification)));
  }

  private static EconomyIndustryObservationV1 observation(
      Optional<String> name,
      OptionalLong quantity,
      java.util.Collection<String> tags,
      java.util.Collection<String> categories,
      java.util.Collection<EconomyCommodityObservationV1> commodities) {
    return new EconomyIndustryObservationV1(
        "market-a", "Faction-A", "Unknown_Industry", name, quantity, tags, categories, commodities);
  }

  private static EconomyCommodityObservationV1 commodity(String id, String name, Long quantity) {
    return commodity(id, name, quantity, Collections.<String>emptyList());
  }

  private static EconomyCommodityObservationV1 commodity(
      String id, String name, Long quantity, java.util.Collection<String> tags) {
    return new EconomyCommodityObservationV1(
        id,
        name == null ? Optional.<String>empty() : Optional.of(name),
        quantity == null ? OptionalLong.empty() : OptionalLong.of(quantity.longValue()),
        tags,
        Collections.<String>emptyList());
  }

  private static EconomyRuleCriteriaV1 criteria(
      java.util.Collection<String> industryIds,
      java.util.Collection<String> industryTags,
      java.util.Collection<String> industryCategories,
      java.util.Collection<String> commodityIds,
      java.util.Collection<String> commodityTags,
      java.util.Collection<String> commodityCategories) {
    return new EconomyRuleCriteriaV1(
        industryIds,
        industryTags,
        industryCategories,
        commodityIds,
        commodityTags,
        commodityCategories);
  }
}
