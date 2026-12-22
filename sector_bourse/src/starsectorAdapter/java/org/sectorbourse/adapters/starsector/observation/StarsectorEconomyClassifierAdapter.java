/*
 * 职责：把宿主原始市场观察编码为 ABI138 分类请求，并严格把 Rust 分类批次映射回现有 DTO。
 * 边界：只序列化原始观察、调用原生桥、校验协议并重建不可变对象；收入/维护费选择、分摊、商品回退、
 * 行业类型、规则分类和规范哈希全部由 Rust 持有。
 * 失败语义：协议畸形、未知字段、哈希漂移或 Rust 拒绝均 fail closed，不保留 Java 计算回退。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;

/** 经济市场观察分类的 Starsector Rust ABI138 端口。 */
public final class StarsectorEconomyClassifierAdapter {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields(
          "schemaVersion", "status", "diagnosticCode", "classification", "companyDayObservation");
  private static final Set<String> BATCH_FIELDS =
      fields("observationSetHash", "classificationHash", "results");
  private static final Set<String> RESULT_FIELDS =
      fields(
          "classificationHash",
          "status",
          "sector",
          "selectedRuleKey",
          "candidateRuleKeys",
          "aggregationKey",
          "observation");
  private static final Set<String> SECTOR_FIELDS = fields("sectorId", "role");
  private static final Set<String> AGGREGATION_KEY_FIELDS =
      fields("kind", "factionId", "normalizedFactionId", "aggregationIdentity", "keyHash");
  private static final Set<String> OBSERVATION_FIELDS =
      fields(
          "marketId",
          "factionId",
          "normalizedFactionId",
          "industryId",
          "normalizedIndustryId",
          "industryName",
          "sourceQuantity",
          "kind",
          "playerOwned",
          "functional",
          "disrupted",
          "building",
          "upgrading",
          "incomeMinorUnits",
          "upkeepMinorUnits",
          "disruptedDaysMilli",
          "permanentDamageMinorUnits",
          "restartCostMinorUnits",
          "tags",
          "categories",
          "commodities",
          "observationHash");
  private static final Set<String> COMMODITY_FIELDS =
      fields(
          "commodityId",
          "normalizedCommodityId",
          "displayName",
          "sourceQuantity",
          "tags",
          "categories",
          "observationHash");

  /** 生产单例。 */
  public static final StarsectorEconomyClassifierAdapter INSTANCE =
      new StarsectorEconomyClassifierAdapter(SectorBourseNativeBridge::assembleEconomyObservation);

  private final UnaryOperator<String> nativeCall;

  /** 使用已安装的 Rust 原生桥创建适配器。 */
  public StarsectorEconomyClassifierAdapter() {
    this(SectorBourseNativeBridge::assembleEconomyObservation);
  }

  StarsectorEconomyClassifierAdapter(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** 将原始市场观察交给 Rust 完整分类流水线并返回规范分类批次。 */
  public EconomySectorClassificationBatchV1 classify(List<GameMarketObservation> markets) {
    Objects.requireNonNull(markets, "markets");
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("operation", "CLASSIFY_MARKETS");
    request.put("markets", marketsMap(markets));
    String response;
    try {
      response = nativeCall.apply(LiveRuntimeJsonWriteV1.write(request));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("economy observation assembly native call failed", failure);
    }
    return parseClassificationResponse(response);
  }

  static List<Map<String, Object>> marketsMap(List<GameMarketObservation> markets) {
    Objects.requireNonNull(markets, "markets");
    List<Map<String, Object>> encoded = new ArrayList<Map<String, Object>>(markets.size());
    for (GameMarketObservation market : markets) {
      Objects.requireNonNull(market, "market");
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("marketId", market.marketId());
      item.put("factionId", market.factionId());
      item.put("playerOwned", Boolean.valueOf(market.playerOwned()));
      item.put("industryIncomeMinorUnits", optionalLong(market.industryIncomeMinorUnits()));
      item.put("grossIncomeMinorUnits", optionalLong(market.grossIncomeMinorUnits()));
      item.put("netIncomeMinorUnits", optionalLong(market.netIncomeMinorUnits()));
      item.put("exportIncomeMinorUnits", optionalLong(market.exportIncomeMinorUnits()));
      item.put("industryUpkeepMinorUnits", optionalLong(market.industryUpkeepMinorUnits()));
      List<Map<String, Object>> industries =
          new ArrayList<Map<String, Object>>(market.industries().size());
      for (GameIndustryObservation industry : market.industries()) {
        industries.add(industryMap(Objects.requireNonNull(industry, "industry")));
      }
      item.put("industries", industries);
      List<Map<String, Object>> commodities =
          new ArrayList<Map<String, Object>>(market.commodities().size());
      for (GameCommodityObservation commodity : market.commodities()) {
        commodities.add(commodityMap(Objects.requireNonNull(commodity, "commodity")));
      }
      item.put("commodities", commodities);
      encoded.add(item);
    }
    return encoded;
  }

  static EconomySectorClassificationBatchV1 parseClassificationResponse(String response) {
    Map<String, Object> root = parseObject(response, "economy observation response");
    requireFields(root, RESPONSE_FIELDS, "economy observation response");
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object classificationValue = root.get("classification");
    Object companyDayValue = root.get("companyDayObservation");
    if ("INVALID_INPUT".equals(status)) {
      if (classificationValue != null
          || companyDayValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("economy observation failure payload is not closed");
      }
      throw failureForDiagnostic((String) diagnostic);
    }
    if (!"CLASSIFIED".equals(status)
        || diagnostic != null
        || !(classificationValue instanceof Map)
        || companyDayValue != null) {
      throw new IllegalStateException("economy observation classification payload is invalid");
    }
    return parseClassificationBatch((Map<?, ?>) classificationValue);
  }

  private static Map<String, Object> industryMap(GameIndustryObservation industry) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("id", industry.id());
    item.put("displayName", industry.displayName());
    item.put("industry", Boolean.valueOf(industry.industry()));
    item.put("structure", Boolean.valueOf(industry.structure()));
    item.put("other", Boolean.valueOf(industry.other()));
    item.put("functional", Boolean.valueOf(industry.functional()));
    item.put("disrupted", Boolean.valueOf(industry.disrupted()));
    item.put("building", Boolean.valueOf(industry.building()));
    item.put("upgrading", Boolean.valueOf(industry.upgrading()));
    item.put("incomeMinorUnits", optionalLong(industry.incomeMinorUnits()));
    item.put("upkeepMinorUnits", optionalLong(industry.upkeepMinorUnits()));
    item.put("disruptedDaysMilli", optionalLong(industry.disruptedDaysMilli()));
    item.put("tags", new ArrayList<String>(industry.tags()));
    item.put("supplyCommodityIds", new ArrayList<String>(industry.supplyCommodityIds()));
    item.put("demandCommodityIds", new ArrayList<String>(industry.demandCommodityIds()));
    item.put("permanentDamageMinorUnits", optionalLong(industry.permanentDamageMinorUnits()));
    item.put("restartCostMinorUnits", optionalLong(industry.restartCostMinorUnits()));
    return item;
  }

  private static Map<String, Object> commodityMap(GameCommodityObservation commodity) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("id", commodity.id());
    item.put("displayName", commodity.displayName());
    item.put("tags", new ArrayList<String>(commodity.tags()));
    item.put("availableUnits", Integer.valueOf(commodity.availableUnits()));
    item.put("maxSupplyUnits", Integer.valueOf(commodity.maxSupplyUnits()));
    item.put("maxDemandUnits", Integer.valueOf(commodity.maxDemandUnits()));
    item.put("basePriceRaw", Long.valueOf(commodity.basePriceRaw()));
    item.put("supplyPriceRaw", Long.valueOf(commodity.supplyPriceRaw()));
    item.put("demandPriceRaw", Long.valueOf(commodity.demandPriceRaw()));
    item.put("exportIncome", Integer.valueOf(commodity.exportIncome()));
    item.put("demandValue", Integer.valueOf(commodity.demandValue()));
    return item;
  }

  private static EconomySectorClassificationBatchV1 parseClassificationBatch(
      Map<?, ?> classification) {
    requireFields(classification, BATCH_FIELDS, "economy classification batch");
    String observationSetHash =
        requireText(classification.get("observationSetHash"), "observationSetHash");
    String expectedBatchHash =
        requireText(classification.get("classificationHash"), "classificationHash");
    List<?> rawResults = requireList(classification.get("results"), "results");
    List<EconomySectorClassificationV1> results =
        new ArrayList<EconomySectorClassificationV1>(rawResults.size());
    for (Object rawResult : rawResults) {
      results.add(parseClassificationResult(requireMap(rawResult, "classification result")));
    }
    EconomySectorClassificationBatchV1 batch;
    try {
      batch = new EconomySectorClassificationBatchV1(results);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "economy classification batch violates DTO contract", failure);
    }
    if (!observationSetHash.equals(batch.observationSetHash())
        || !expectedBatchHash.equals(batch.classificationHash())) {
      throw new IllegalStateException("economy classification batch hash differs from Rust");
    }
    return batch;
  }

  private static EconomySectorClassificationV1 parseClassificationResult(Map<?, ?> result) {
    requireFields(result, RESULT_FIELDS, "economy classification result");
    String expectedHash = requireText(result.get("classificationHash"), "classificationHash");
    String statusText = requireText(result.get("status"), "status");
    EconomyClassificationStatusV1 status;
    try {
      status = EconomyClassificationStatusV1.valueOf(statusText);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy classification status is unknown", failure);
    }
    EconomyAggregationKeyV1 aggregationKey =
        parseAggregationKey(requireMap(result.get("aggregationKey"), "aggregationKey"));
    EconomyIndustryObservationV1 observation =
        parseObservation(requireMap(result.get("observation"), "observation"));
    List<String> candidates = stringList(result.get("candidateRuleKeys"), "candidateRuleKeys");
    Object sectorValue = result.get("sector");
    Object selectedValue = result.get("selectedRuleKey");
    EconomySectorClassificationV1 classification;
    try {
      switch (status) {
        case CLASSIFIED:
          if (!(sectorValue instanceof Map) || !(selectedValue instanceof String)) {
            throw new IllegalStateException("classified economy result payload is incomplete");
          }
          Map<?, ?> sectorMap = (Map<?, ?>) sectorValue;
          requireFields(sectorMap, SECTOR_FIELDS, "economy sector");
          EconomySectorDefinitionV1 sector =
              new EconomySectorDefinitionV1(
                  requireText(sectorMap.get("sectorId"), "sectorId"),
                  EconomySectorRoleV1.valueOf(requireText(sectorMap.get("role"), "role")));
          classification =
              EconomySectorClassificationV1.classified(
                  observation,
                  sector,
                  requireText(selectedValue, "selectedRuleKey"),
                  candidates,
                  aggregationKey);
          break;
        case UNCLASSIFIED:
          if (sectorValue != null || selectedValue != null || !candidates.isEmpty()) {
            throw new IllegalStateException("unclassified economy result payload is not closed");
          }
          classification = EconomySectorClassificationV1.unclassified(observation, aggregationKey);
          break;
        case CONFLICT:
          if (sectorValue != null || selectedValue != null || candidates.isEmpty()) {
            throw new IllegalStateException("conflict economy result payload is not closed");
          }
          classification =
              EconomySectorClassificationV1.conflict(observation, candidates, aggregationKey);
          break;
        default:
          throw new AssertionError("unreachable economy classification status");
      }
    } catch (IllegalArgumentException | IllegalStateException failure) {
      throw new IllegalStateException(
          "economy classification result violates DTO contract", failure);
    }
    if (!expectedHash.equals(classification.classificationHash())) {
      throw new IllegalStateException("economy classification hash differs from Rust");
    }
    return classification;
  }

  private static EconomyAggregationKeyV1 parseAggregationKey(Map<?, ?> key) {
    requireFields(key, AGGREGATION_KEY_FIELDS, "aggregationKey");
    String kindText = requireText(key.get("kind"), "kind");
    EconomyAggregationKeyV1 parsed;
    try {
      switch (kindText) {
        case "FACTION_SECTOR":
          parsed =
              EconomyAggregationKeyV1.fromCanonicalFields(
                  org.sectorbourse.contracts.economy.EconomyAggregationKindV1.FACTION_SECTOR,
                  requireText(key.get("factionId"), "factionId"),
                  requireText(key.get("normalizedFactionId"), "normalizedFactionId"),
                  requireText(key.get("aggregationIdentity"), "aggregationIdentity"),
                  requireText(key.get("keyHash"), "keyHash"));
          break;
        case "FACTION_UNCLASSIFIED_INDUSTRY":
          parsed =
              EconomyAggregationKeyV1.fromCanonicalFields(
                  org.sectorbourse.contracts.economy.EconomyAggregationKindV1
                      .FACTION_UNCLASSIFIED_INDUSTRY,
                  requireText(key.get("factionId"), "factionId"),
                  requireText(key.get("normalizedFactionId"), "normalizedFactionId"),
                  requireText(key.get("aggregationIdentity"), "aggregationIdentity"),
                  requireText(key.get("keyHash"), "keyHash"));
          break;
        default:
          throw new IllegalStateException("economy aggregation kind is unknown");
      }
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy aggregation key violates DTO contract", failure);
    }
    return parsed;
  }

  private static EconomyIndustryObservationV1 parseObservation(Map<?, ?> observation) {
    requireFields(observation, OBSERVATION_FIELDS, "economy industry observation");
    List<?> rawCommodities = requireList(observation.get("commodities"), "commodities");
    List<EconomyCommodityObservationV1> commodities =
        new ArrayList<EconomyCommodityObservationV1>(rawCommodities.size());
    for (Object rawCommodity : rawCommodities) {
      commodities.add(parseCommodity(requireMap(rawCommodity, "commodity")));
    }
    EconomyIndustryKindV1 kind;
    try {
      kind = EconomyIndustryKindV1.valueOf(requireText(observation.get("kind"), "kind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy industry kind is unknown", failure);
    }
    String expectedHash = requireText(observation.get("observationHash"), "observationHash");
    EconomyIndustryObservationV1 parsed;
    try {
      parsed =
          new EconomyIndustryObservationV1(
              requireText(observation.get("marketId"), "marketId"),
              requireText(observation.get("factionId"), "factionId"),
              requireText(observation.get("industryId"), "industryId"),
              optionalText(observation.get("industryName"), "industryName"),
              optionalLongValue(observation.get("sourceQuantity"), "sourceQuantity"),
              kind,
              new EconomyIndustryOperationalEvidenceV1(
                  requireBoolean(observation.get("playerOwned"), "playerOwned"),
                  requireBoolean(observation.get("functional"), "functional"),
                  requireBoolean(observation.get("disrupted"), "disrupted"),
                  requireBoolean(observation.get("building"), "building"),
                  requireBoolean(observation.get("upgrading"), "upgrading")),
              optionalLongValue(observation.get("incomeMinorUnits"), "incomeMinorUnits"),
              optionalLongValue(observation.get("upkeepMinorUnits"), "upkeepMinorUnits"),
              optionalLongValue(observation.get("disruptedDaysMilli"), "disruptedDaysMilli"),
              stringList(observation.get("tags"), "tags"),
              stringList(observation.get("categories"), "categories"),
              commodities,
              optionalLongValue(
                  observation.get("permanentDamageMinorUnits"), "permanentDamageMinorUnits"),
              optionalLongValue(observation.get("restartCostMinorUnits"), "restartCostMinorUnits"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "economy industry observation violates DTO contract", failure);
    }
    if (!expectedHash.equals(parsed.observationHash())
        || !requireText(observation.get("normalizedFactionId"), "normalizedFactionId")
            .equals(parsed.normalizedFactionId())
        || !requireText(observation.get("normalizedIndustryId"), "normalizedIndustryId")
            .equals(parsed.normalizedIndustryId())) {
      throw new IllegalStateException("economy industry observation differs from Rust");
    }
    return parsed;
  }

  private static EconomyCommodityObservationV1 parseCommodity(Map<?, ?> commodity) {
    requireFields(commodity, COMMODITY_FIELDS, "economy commodity observation");
    String expectedHash = requireText(commodity.get("observationHash"), "observationHash");
    EconomyCommodityObservationV1 parsed;
    try {
      parsed =
          new EconomyCommodityObservationV1(
              requireText(commodity.get("commodityId"), "commodityId"),
              optionalText(commodity.get("displayName"), "displayName"),
              optionalLongValue(commodity.get("sourceQuantity"), "sourceQuantity"),
              stringList(commodity.get("tags"), "tags"),
              stringList(commodity.get("categories"), "categories"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "economy commodity observation violates DTO contract", failure);
    }
    if (!expectedHash.equals(parsed.observationHash())
        || !requireText(commodity.get("normalizedCommodityId"), "normalizedCommodityId")
            .equals(parsed.normalizedCommodityId())) {
      throw new IllegalStateException("economy commodity observation differs from Rust");
    }
    return parsed;
  }

  private static Long optionalLong(OptionalLong value) {
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static OptionalLong optionalLongValue(Object value, String label) {
    if (value == null) {
      return OptionalLong.empty();
    }
    if (!(value instanceof Long)) {
      throw new IllegalStateException("economy observation " + label + " is not an integer");
    }
    return OptionalLong.of(((Long) value).longValue());
  }

  private static Optional<String> optionalText(Object value, String label) {
    return value == null ? Optional.<String>empty() : Optional.of(requireText(value, label));
  }

  private static List<String> stringList(Object value, String label) {
    List<?> raw = requireList(value, label);
    List<String> result = new ArrayList<String>(raw.size());
    for (Object entry : raw) {
      result.add(requireText(entry, label));
    }
    return Collections.unmodifiableList(result);
  }

  private static Map<?, ?> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("economy observation " + label + " is not an object");
    }
    return (Map<?, ?>) value;
  }

  private static List<?> requireList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("economy observation " + label + " is not an array");
    }
    return (List<?>) value;
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("economy observation " + label + " is invalid");
    }
    return (String) value;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("economy observation " + label + " is not a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static Map<String, Object> parseObject(String source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(source);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("economy observation schema is unsupported");
    }
  }

  private static void requireFields(Map<?, ?> object, Set<String> fields, String label) {
    if (!object.keySet().equals(fields)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static RuntimeException failureForDiagnostic(String diagnostic) {
    if (diagnostic.endsWith("-OVERFLOW")) {
      return new ArithmeticException(diagnostic);
    }
    return new IllegalArgumentException(diagnostic);
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
