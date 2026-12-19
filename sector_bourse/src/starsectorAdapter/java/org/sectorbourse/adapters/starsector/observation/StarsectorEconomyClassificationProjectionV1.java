/*
 * 职责：把规则与行业观察编码为 ABI88 请求，并严格把 Rust 决策还原为 Java 分类契约。
 * 边界：只序列化、协议校验和 DTO 映射；不实现默认规则、条件匹配、优先级裁决或聚合键选择。
 * 失败语义：Rust 拒绝、未知字段、枚举未知、决策数量不符或状态载荷不闭合时 fail closed。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyRuleCriteriaV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationPortV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.economy.EconomySectorRuleProvider;
import org.sectorbourse.contracts.economy.EconomySectorRuleV1;

/** 经济行业分类的 Starsector Rust ABI88 端口。 */
final class StarsectorEconomyClassificationProjectionV1
    implements EconomySectorClassificationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "decisions")));
  private static final Set<String> DECISION_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "status",
                  "sector",
                  "selectedRuleKey",
                  "candidateRuleKeys",
                  "aggregationKind",
                  "aggregationIdentity")));
  private static final Set<String> SECTOR_FIELDS =
      Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList("sectorId", "role")));

  static final StarsectorEconomyClassificationProjectionV1 INSTANCE =
      new StarsectorEconomyClassificationProjectionV1(
          SectorBourseNativeBridge::classifyEconomySectors);

  private final UnaryOperator<String> nativeCall;

  StarsectorEconomyClassificationProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public EconomySectorClassificationBatchV1 classify(
      List<EconomyIndustryObservationV1> observations,
      List<EconomySectorRuleProvider> customProviders,
      boolean includeVanillaDefaults) {
    Objects.requireNonNull(observations, "observations");
    Objects.requireNonNull(customProviders, "customProviders");
    String response;
    try {
      response =
          nativeCall.apply(requestJson(observations, customProviders, includeVanillaDefaults));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("economy sector classification native call failed", failure);
    }
    return parseResponse(response, observations);
  }

  static String requestJson(
      List<EconomyIndustryObservationV1> observations,
      List<EconomySectorRuleProvider> customProviders,
      boolean includeVanillaDefaults) {
    StringBuilder request =
        new StringBuilder(512)
            .append("{\"includeVanillaDefaults\":")
            .append(includeVanillaDefaults)
            .append(",\"providers\":[");
    for (int providerIndex = 0; providerIndex < customProviders.size(); providerIndex++) {
      if (providerIndex > 0) {
        request.append(',');
      }
      EconomySectorRuleProvider provider =
          Objects.requireNonNull(customProviders.get(providerIndex), "provider");
      request
          .append("{\"providerId\":")
          .append(quoted(Objects.requireNonNull(provider.providerId(), "providerId")))
          .append(",\"rules\":[");
      List<EconomySectorRuleV1> rules = Objects.requireNonNull(provider.rules(), "provider.rules");
      for (int ruleIndex = 0; ruleIndex < rules.size(); ruleIndex++) {
        if (ruleIndex > 0) {
          request.append(',');
        }
        EconomySectorRuleV1 rule = Objects.requireNonNull(rules.get(ruleIndex), "rule");
        EconomyRuleCriteriaV1 criteria = rule.criteria();
        request
            .append("{\"ruleId\":")
            .append(quoted(rule.ruleId()))
            .append(",\"priority\":")
            .append(rule.priority())
            .append(",\"criteria\":{\"industryIds\":")
            .append(quotedList(criteria.industryIds()))
            .append(",\"industryTags\":")
            .append(quotedList(criteria.industryTags()))
            .append(",\"industryCategories\":")
            .append(quotedList(criteria.industryCategories()))
            .append(",\"commodityIds\":")
            .append(quotedList(criteria.commodityIds()))
            .append(",\"commodityTags\":")
            .append(quotedList(criteria.commodityTags()))
            .append(",\"commodityCategories\":")
            .append(quotedList(criteria.commodityCategories()))
            .append("},\"target\":{\"sectorId\":")
            .append(quoted(rule.target().sectorId()))
            .append(",\"role\":")
            .append(quoted(rule.target().role().name()))
            .append("}}");
      }
      request.append("]}");
    }
    request.append("],\"observations\":[");
    for (int index = 0; index < observations.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      EconomyIndustryObservationV1 observation =
          Objects.requireNonNull(observations.get(index), "observation");
      request
          .append("{\"normalizedFactionId\":")
          .append(quoted(observation.normalizedFactionId()))
          .append(",\"normalizedIndustryId\":")
          .append(quoted(observation.normalizedIndustryId()))
          .append(",\"tags\":")
          .append(quotedList(observation.tags()))
          .append(",\"categories\":")
          .append(quotedList(observation.categories()))
          .append(",\"commodities\":[");
      List<EconomyCommodityObservationV1> commodities = observation.commodities();
      for (int commodityIndex = 0; commodityIndex < commodities.size(); commodityIndex++) {
        if (commodityIndex > 0) {
          request.append(',');
        }
        EconomyCommodityObservationV1 commodity =
            Objects.requireNonNull(commodities.get(commodityIndex), "commodity");
        request
            .append("{\"normalizedCommodityId\":")
            .append(quoted(commodity.normalizedCommodityId()))
            .append(",\"tags\":")
            .append(quotedList(commodity.tags()))
            .append(",\"categories\":")
            .append(quotedList(commodity.categories()))
            .append('}');
      }
      request.append("]}");
    }
    return request.append("]}").toString();
  }

  static EconomySectorClassificationBatchV1 parseResponse(
      String response, List<EconomyIndustryObservationV1> observations) {
    Map<String, Object> root = parseObject(response, "economy classification response");
    requireFields(root, RESPONSE_FIELDS, "economy classification response");
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object decisionsValue = root.get("decisions");
    if ("INVALID_INPUT".equals(status)) {
      if (decisionsValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("economy classification failure payload is not closed");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(decisionsValue instanceof List)) {
      throw new IllegalStateException("economy classification success payload is invalid");
    }
    List<?> decisions = (List<?>) decisionsValue;
    if (decisions.size() != observations.size()) {
      throw new IllegalStateException("economy classification decision count differs from input");
    }
    List<EconomySectorClassificationV1> results =
        new ArrayList<EconomySectorClassificationV1>(observations.size());
    for (int index = 0; index < observations.size(); index++) {
      Object decision = decisions.get(index);
      if (!(decision instanceof Map)) {
        throw new IllegalStateException("economy classification decision entry is invalid");
      }
      results.add(mapDecision((Map<?, ?>) decision, observations.get(index)));
    }
    return new EconomySectorClassificationBatchV1(results);
  }

  private static EconomySectorClassificationV1 mapDecision(
      Map<?, ?> decision, EconomyIndustryObservationV1 observation) {
    if (!decision.keySet().equals(DECISION_FIELDS)) {
      throw new IllegalStateException("economy classification decision fields are not canonical");
    }
    String statusText = requireText(decision.get("status"), "status");
    EconomyClassificationStatusV1 status;
    try {
      status = EconomyClassificationStatusV1.valueOf(statusText);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy classification status is unknown", failure);
    }
    String aggregationKind = requireText(decision.get("aggregationKind"), "aggregationKind");
    String aggregationIdentity =
        requireText(decision.get("aggregationIdentity"), "aggregationIdentity");
    EconomyAggregationKeyV1 aggregationKey;
    if ("FACTION_SECTOR".equals(aggregationKind)) {
      aggregationKey =
          EconomyAggregationKeyV1.forFactionSector(observation.factionId(), aggregationIdentity);
    } else if ("FACTION_UNCLASSIFIED_INDUSTRY".equals(aggregationKind)) {
      aggregationKey =
          EconomyAggregationKeyV1.forUnclassifiedIndustry(
              observation.factionId(), aggregationIdentity);
    } else {
      throw new IllegalStateException("economy classification aggregation kind is unknown");
    }
    List<String> candidates = stringList(decision.get("candidateRuleKeys"), "candidateRuleKeys");
    Object sectorValue = decision.get("sector");
    Object selectedValue = decision.get("selectedRuleKey");
    try {
      switch (status) {
        case CLASSIFIED:
          if (!(sectorValue instanceof Map)
              || !(selectedValue instanceof String)
              || !"FACTION_SECTOR".equals(aggregationKind)) {
            throw new IllegalStateException("classified decision payload is not closed");
          }
          Map<?, ?> sector = (Map<?, ?>) sectorValue;
          if (!sector.keySet().equals(SECTOR_FIELDS)) {
            throw new IllegalStateException("economy sector fields are not canonical");
          }
          EconomySectorRoleV1 role;
          try {
            role = EconomySectorRoleV1.valueOf(requireText(sector.get("role"), "role"));
          } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("economy sector role is unknown", failure);
          }
          return EconomySectorClassificationV1.classified(
              observation,
              new EconomySectorDefinitionV1(requireText(sector.get("sectorId"), "sectorId"), role),
              requireText(selectedValue, "selectedRuleKey"),
              candidates,
              aggregationKey);
        case UNCLASSIFIED:
          if (sectorValue != null
              || selectedValue != null
              || !candidates.isEmpty()
              || !"FACTION_UNCLASSIFIED_INDUSTRY".equals(aggregationKind)) {
            throw new IllegalStateException("unclassified decision payload is not closed");
          }
          return EconomySectorClassificationV1.unclassified(observation, aggregationKey);
        case CONFLICT:
          if (sectorValue != null
              || selectedValue != null
              || candidates.isEmpty()
              || !"FACTION_UNCLASSIFIED_INDUSTRY".equals(aggregationKind)) {
            throw new IllegalStateException("conflict decision payload is not closed");
          }
          return EconomySectorClassificationV1.conflict(observation, candidates, aggregationKey);
        default:
          throw new AssertionError("unreachable economy classification status");
      }
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy classification mapping violates contract", failure);
    }
  }

  private static Map<String, Object> parseObject(String response, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static void requireFields(Map<String, Object> object, Set<String> fields, String label) {
    if (!object.keySet().equals(fields)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("economy classification schema is unsupported");
    }
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("economy classification " + label + " is invalid");
    }
    return (String) value;
  }

  private static List<String> stringList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("economy classification " + label + " is not an array");
    }
    List<String> result = new ArrayList<String>();
    for (Object entry : (List<?>) value) {
      result.add(requireText(entry, label));
    }
    return result;
  }

  private static String quotedList(List<String> values) {
    StringBuilder output = new StringBuilder();
    output.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      output.append(quoted(Objects.requireNonNull(values.get(index), "token")));
    }
    return output.append(']').toString();
  }

  private static String quoted(String value) {
    StringBuilder output = new StringBuilder(value.length() + 2).append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (character < 0x20) {
            output.append(
                String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(character)));
          } else {
            output.append(character);
          }
      }
    }
    return output.append('"').toString();
  }
}
