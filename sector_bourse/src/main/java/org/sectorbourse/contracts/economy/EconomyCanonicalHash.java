// 以长度前缀加 UTF-8 字节流的方式对经济契约对象做 SHA-256 规范哈希，输出小写十六进制。
// 哈希仅覆盖与区域设置无关的业务字段，展示名称一律排除；可选值用 none/some 标记区分缺失与零。
// 集合按契约内已稳定的顺序逐项写入并先写元素个数，保证同内容必得同哈希。
// SHA-256 不可用时抛出 IllegalStateException，属于环境性失败而非数据校验失败。

package org.sectorbourse.contracts.economy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** 包私有的规范哈希编码器，用于经济观察与分类契约。 */
final class EconomyCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  /** 阻止实例化。 */
  private EconomyCanonicalHash() {}

  static String commodityObservation(EconomyCommodityObservationV1 observation) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_COMMODITY_OBSERVATION_V1");
    update(digest, observation.commodityId());
    update(digest, observation.normalizedCommodityId());
    updateOptionalLong(digest, observation.sourceQuantity());
    updateList(digest, observation.tags());
    updateList(digest, observation.categories());
    return finish(digest);
  }

  static String industryObservation(EconomyIndustryObservationV1 observation) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_INDUSTRY_OBSERVATION_V1");
    update(digest, observation.marketId());
    update(digest, observation.factionId());
    update(digest, observation.normalizedFactionId());
    update(digest, observation.industryId());
    update(digest, observation.normalizedIndustryId());
    updateOptionalLong(digest, observation.sourceQuantity());
    update(digest, observation.kind().name());
    update(digest, Boolean.toString(observation.operationalEvidence().playerOwned()));
    update(digest, Boolean.toString(observation.operationalEvidence().functional()));
    update(digest, Boolean.toString(observation.operationalEvidence().disrupted()));
    update(digest, Boolean.toString(observation.operationalEvidence().building()));
    update(digest, Boolean.toString(observation.operationalEvidence().upgrading()));
    updateOptionalLong(digest, observation.incomeMinorUnits());
    updateOptionalLong(digest, observation.upkeepMinorUnits());
    updateOptionalLong(digest, observation.disruptedDaysMilli());
    if (observation.permanentDamageMinorUnits().isPresent()
        || observation.restartCostMinorUnits().isPresent()) {
      update(digest, "structured-disruption-cost-v1");
      updateOptionalLong(digest, observation.permanentDamageMinorUnits());
      updateOptionalLong(digest, observation.restartCostMinorUnits());
    }
    updateList(digest, observation.tags());
    updateList(digest, observation.categories());
    update(digest, Integer.toString(observation.commodities().size()));
    for (EconomyCommodityObservationV1 commodity : observation.commodities()) {
      update(digest, commodity.observationHash());
    }
    return finish(digest);
  }

  static String sectorDefinition(EconomySectorDefinitionV1 definition) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_SECTOR_DEFINITION_V1");
    update(digest, definition.sectorId());
    update(digest, definition.role().name());
    return finish(digest);
  }

  static String sectorRule(EconomySectorRuleV1 rule) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_SECTOR_RULE_V1");
    update(digest, rule.ruleId());
    update(digest, Integer.toString(rule.priority()));
    updateCriteria(digest, rule.criteria());
    update(digest, rule.target().definitionHash());
    return finish(digest);
  }

  static String aggregationKey(EconomyAggregationKeyV1 key) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_AGGREGATION_KEY_V1");
    update(digest, key.kind().name());
    update(digest, key.normalizedFactionId());
    update(digest, key.aggregationIdentity());
    return finish(digest);
  }

  static String classification(EconomySectorClassificationV1 classification) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_SECTOR_CLASSIFICATION_V1");
    update(digest, classification.observation().observationHash());
    update(digest, classification.status().name());
    if (classification.sector().isPresent()) {
      update(digest, "sector");
      update(digest, classification.sector().get().definitionHash());
    } else {
      update(digest, "no-sector");
    }
    updateOptionalText(digest, classification.selectedRuleKey());
    updateList(digest, classification.candidateRuleKeys());
    update(digest, classification.aggregationKey().keyHash());
    return finish(digest);
  }

  static String observationSet(List<EconomyIndustryObservationV1> observations) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_OBSERVATION_SET_V1");
    update(digest, Integer.toString(observations.size()));
    for (EconomyIndustryObservationV1 observation : observations) {
      update(digest, observation.observationHash());
    }
    return finish(digest);
  }

  static String classificationBatch(EconomySectorClassificationBatchV1 batch) {
    MessageDigest digest = digest();
    update(digest, "SXB_ECONOMY_CLASSIFICATION_BATCH_V1");
    update(digest, batch.observationSetHash());
    update(digest, Integer.toString(batch.results().size()));
    for (EconomySectorClassificationV1 result : batch.results()) {
      update(digest, result.classificationHash());
    }
    return finish(digest);
  }

  static String disruptionFacilityEvidence(IndustryDisruptionFacilityEvidenceV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_INDUSTRY_DISRUPTION_FACILITY_EVIDENCE_V1");
    update(digest, value.facilityId());
    updateOptionalLong(digest, value.monthlyIncomeMinorUnits());
    updateOptionalLong(digest, value.remainingDisruptedDaysMilli());
    updateOptionalLong(digest, value.permanentDamageMinorUnits());
    updateOptionalLong(digest, value.restartCostMinorUnits());
    update(digest, Boolean.toString(value.functional()));
    update(digest, Boolean.toString(value.disrupted()));
    return finish(digest);
  }

  static String disruptionObservationSet(
      long lastGameDay, List<IndustryDisruptionFacilityEvidenceV1> facilities) {
    MessageDigest digest = digest();
    update(digest, "SXB_INDUSTRY_DISRUPTION_OBSERVATION_SET_V1");
    update(digest, Long.toString(lastGameDay));
    update(digest, Integer.toString(facilities.size()));
    for (IndustryDisruptionFacilityEvidenceV1 facility : facilities) {
      update(digest, disruptionFacilityEvidence(facility));
    }
    return finish(digest);
  }

  static String disruptionLedger(IndustryDisruptionLedgerSnapshotV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_INDUSTRY_DISRUPTION_LEDGER_V1");
    update(digest, Long.toString(value.lastGameDay()));
    update(digest, value.observationHash());
    List<IndustryDisruptionFacilityEvidenceV1> facilities = value.facilities();
    update(digest, Integer.toString(facilities.size()));
    for (IndustryDisruptionFacilityEvidenceV1 facility : facilities) {
      update(digest, disruptionFacilityEvidence(facility));
    }
    return finish(digest);
  }

  private static void updateCriteria(MessageDigest digest, EconomyRuleCriteriaV1 criteria) {
    updateList(digest, criteria.industryIds());
    updateList(digest, criteria.industryTags());
    updateList(digest, criteria.industryCategories());
    updateList(digest, criteria.commodityIds());
    updateList(digest, criteria.commodityTags());
    updateList(digest, criteria.commodityCategories());
  }

  private static void updateOptionalText(MessageDigest digest, Optional<String> value) {
    if (!value.isPresent()) {
      update(digest, "none");
      return;
    }
    update(digest, "some");
    update(digest, value.get());
  }

  private static void updateOptionalLong(MessageDigest digest, OptionalLong value) {
    if (!value.isPresent()) {
      update(digest, "none");
      return;
    }
    update(digest, "some");
    update(digest, Long.toString(value.getAsLong()));
  }

  private static void updateList(MessageDigest digest, List<String> values) {
    update(digest, Integer.toString(values.size()));
    for (String value : values) {
      update(digest, value);
    }
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
