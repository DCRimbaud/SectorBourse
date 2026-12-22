/*
 * 职责：把五类原始观察字段批量编码给 Rust ABI138，并严格解析来源哈希与合并后停产证据。
 * 边界：不计算哈希、不合并证据、不访问游戏 API；只做批量协议传输、严格校验和不可变投影映射。
 * 失败语义：缺失/未知字段、非法数字、非法哈希、条目数量不符或 Rust 拒绝均 fail closed，不返回半成品。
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
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

/** ABI138 批量来源投影适配器。 */
final class GameObservationSourceProjectionV1 {
  private static final String OPERATION = "PROJECT_OBSERVATION_SOURCES";
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> INVALID_RESPONSE_FIELDS =
      fields(
          "schemaVersion", "status", "diagnosticCode", "classification", "companyDayObservation");
  private static final Set<String> PROJECTED_RESPONSE_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "diagnosticCode",
          "classification",
          "companyDayObservation",
          "sourceProjection");
  private static final Set<String> PROJECTION_FIELDS =
      fields("industries", "commodities", "conditions", "priceUpdates", "markets");
  private static final Set<String> INDUSTRY_PROJECTION_FIELDS =
      fields("sourceHash", "permanentDamageMinorUnits", "restartCostMinorUnits");
  private static final Set<String> HASH_PROJECTION_FIELDS = fields("sourceHash");

  private final UnaryOperator<String> nativeCall;

  GameObservationSourceProjectionV1() {
    this(SectorBourseNativeBridge::assembleEconomyObservation);
  }

  GameObservationSourceProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  List<MarketProjectionV1> projectMarkets(
      List<GameMarketObservation> markets,
      Map<
              GameIndustryObservation,
              List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          evidenceSources) {
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(evidenceSources, "evidenceSources");
    List<Map<String, Object>> industries = new ArrayList<Map<String, Object>>();
    List<Map<String, Object>> commodities = new ArrayList<Map<String, Object>>();
    List<Map<String, Object>> conditions = new ArrayList<Map<String, Object>>();
    List<Map<String, Object>> marketRequests = new ArrayList<Map<String, Object>>(markets.size());
    int[] industryCounts = new int[markets.size()];
    int[] commodityCounts = new int[markets.size()];
    int[] conditionCounts = new int[markets.size()];

    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      GameMarketObservation market = Objects.requireNonNull(markets.get(marketIndex), "market");
      int industryStart = industries.size();
      for (GameIndustryObservation industry : market.industries()) {
        GameIndustryObservation checked = Objects.requireNonNull(industry, "industry");
        List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> sources =
            evidenceSources.get(checked);
        industries.add(
            industryMap(
                checked,
                sources == null
                    ? Collections
                        .<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
                            emptyList()
                    : sources));
      }
      int commodityStart = commodities.size();
      for (GameCommodityObservation commodity : market.commodities()) {
        commodities.add(commodityMap(Objects.requireNonNull(commodity, "commodity")));
      }
      int conditionStart = conditions.size();
      for (GameMarketConditionObservation condition : market.conditions()) {
        conditions.add(conditionMap(Objects.requireNonNull(condition, "condition")));
      }
      industryCounts[marketIndex] = industries.size() - industryStart;
      commodityCounts[marketIndex] = commodities.size() - commodityStart;
      conditionCounts[marketIndex] = conditions.size() - conditionStart;
      marketRequests.add(
          marketMap(
              market,
              refs(industryStart, industryCounts[marketIndex]),
              refs(commodityStart, commodityCounts[marketIndex]),
              refs(conditionStart, conditionCounts[marketIndex])));
    }

    ProjectionResponseV1 response =
        call(
            industries,
            commodities,
            conditions,
            Collections.<Map<String, Object>>emptyList(),
            marketRequests);
    requireSize(response.industries, industries.size(), "industries");
    requireSize(response.commodities, commodities.size(), "commodities");
    requireSize(response.conditions, conditions.size(), "conditions");
    requireSize(response.priceUpdates, 0, "priceUpdates");
    requireSize(response.markets, markets.size(), "markets");

    List<MarketProjectionV1> result = new ArrayList<MarketProjectionV1>(markets.size());
    int industryCursor = 0;
    int commodityCursor = 0;
    int conditionCursor = 0;
    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      List<IndustryProjectionV1> marketIndustries =
          new ArrayList<IndustryProjectionV1>(industryCounts[marketIndex]);
      for (int index = 0; index < industryCounts[marketIndex]; index++) {
        marketIndustries.add(response.industries.get(industryCursor++));
      }
      List<String> marketCommodities = new ArrayList<String>(commodityCounts[marketIndex]);
      for (int index = 0; index < commodityCounts[marketIndex]; index++) {
        marketCommodities.add(response.commodities.get(commodityCursor++));
      }
      List<String> marketConditions = new ArrayList<String>(conditionCounts[marketIndex]);
      for (int index = 0; index < conditionCounts[marketIndex]; index++) {
        marketConditions.add(response.conditions.get(conditionCursor++));
      }
      result.add(
          new MarketProjectionV1(
              response.markets.get(marketIndex),
              marketIndustries,
              marketCommodities,
              marketConditions));
    }
    return Collections.unmodifiableList(result);
  }

  List<String> projectConditions(List<GameMarketConditionObservation> conditions) {
    Objects.requireNonNull(conditions, "conditions");
    List<Map<String, Object>> encoded = new ArrayList<Map<String, Object>>(conditions.size());
    for (GameMarketConditionObservation condition : conditions) {
      encoded.add(conditionMap(Objects.requireNonNull(condition, "condition")));
    }
    ProjectionResponseV1 response =
        call(
            Collections.<Map<String, Object>>emptyList(),
            Collections.<Map<String, Object>>emptyList(),
            encoded,
            Collections.<Map<String, Object>>emptyList(),
            Collections.<Map<String, Object>>emptyList());
    requireSize(response.conditions, encoded.size(), "conditions");
    requireSize(response.industries, 0, "industries");
    requireSize(response.commodities, 0, "commodities");
    requireSize(response.priceUpdates, 0, "priceUpdates");
    requireSize(response.markets, 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.conditions));
  }

  List<String> projectCommodities(List<GameCommodityObservation> commodities) {
    Objects.requireNonNull(commodities, "commodities");
    List<Map<String, Object>> encoded = new ArrayList<Map<String, Object>>(commodities.size());
    for (GameCommodityObservation commodity : commodities) {
      encoded.add(commodityMap(Objects.requireNonNull(commodity, "commodity")));
    }
    ProjectionResponseV1 response =
        call(
            Collections.<Map<String, Object>>emptyList(),
            encoded,
            Collections.<Map<String, Object>>emptyList(),
            Collections.<Map<String, Object>>emptyList(),
            Collections.<Map<String, Object>>emptyList());
    requireSize(response.commodities, encoded.size(), "commodities");
    requireSize(response.industries, 0, "industries");
    requireSize(response.conditions, 0, "conditions");
    requireSize(response.priceUpdates, 0, "priceUpdates");
    requireSize(response.markets, 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.commodities));
  }

  List<String> projectPriceUpdates(List<GamePriceUpdateObservation> updates) {
    Objects.requireNonNull(updates, "updates");
    List<Map<String, Object>> encoded = new ArrayList<Map<String, Object>>(updates.size());
    for (GamePriceUpdateObservation update : updates) {
      encoded.add(priceUpdateMap(Objects.requireNonNull(update, "update")));
    }
    ProjectionResponseV1 response =
        call(
            Collections.<Map<String, Object>>emptyList(),
            Collections.<Map<String, Object>>emptyList(),
            Collections.<Map<String, Object>>emptyList(),
            encoded,
            Collections.<Map<String, Object>>emptyList());
    requireSize(response.priceUpdates, encoded.size(), "priceUpdates");
    requireSize(response.industries, 0, "industries");
    requireSize(response.commodities, 0, "commodities");
    requireSize(response.conditions, 0, "conditions");
    requireSize(response.markets, 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.priceUpdates));
  }

  private ProjectionResponseV1 call(
      List<Map<String, Object>> industries,
      List<Map<String, Object>> commodities,
      List<Map<String, Object>> conditions,
      List<Map<String, Object>> priceUpdates,
      List<Map<String, Object>> markets) {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("operation", OPERATION);
    request.put("industries", industries);
    request.put("commodities", commodities);
    request.put("conditions", conditions);
    request.put("priceUpdates", priceUpdates);
    request.put("markets", markets);
    String response;
    try {
      response = nativeCall.apply(LiveRuntimeJsonWriteV1.write(request));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("observation source projection native call failed", failure);
    }
    return parseResponse(response);
  }

  private static ProjectionResponseV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("observation source projection response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "observation source projection response is not strict JSON", failure);
    }
    Object statusValue = root.get("status");
    if (!(statusValue instanceof String)) {
      throw new IllegalStateException("observation source projection status is invalid");
    }
    if ("INVALID_INPUT".equals(statusValue)) {
      return parseInvalidResponse(root);
    }
    if (!"PROJECTED".equals(statusValue)) {
      throw new IllegalStateException("observation source projection status is unsupported");
    }
    requireExactFields(root, PROJECTED_RESPONSE_FIELDS, "projection response");
    requireSchema(root);
    if (root.get("diagnosticCode") != null
        || root.get("classification") != null
        || root.get("companyDayObservation") != null) {
      throw new IllegalStateException(
          "observation source projection success payload is not closed");
    }
    return parseProjection(requireMap(root.get("sourceProjection"), "sourceProjection"));
  }

  private static ProjectionResponseV1 parseInvalidResponse(Map<String, Object> root) {
    requireExactFields(root, INVALID_RESPONSE_FIELDS, "projection rejection");
    requireSchema(root);
    Object diagnostic = root.get("diagnosticCode");
    if (root.get("classification") != null
        || root.get("companyDayObservation") != null
        || !(diagnostic instanceof String)
        || ((String) diagnostic).trim().isEmpty()) {
      throw new IllegalStateException("observation source projection rejection is not closed");
    }
    String code = (String) diagnostic;
    if (code.endsWith("-OVERFLOW")) {
      throw new ArithmeticException(code);
    }
    throw new IllegalArgumentException(code);
  }

  private static ProjectionResponseV1 parseProjection(Map<String, Object> projection) {
    requireExactFields(projection, PROJECTION_FIELDS, "sourceProjection");
    List<Object> rawIndustries = requireList(projection.get("industries"), "industries");
    List<IndustryProjectionV1> industries =
        new ArrayList<IndustryProjectionV1>(rawIndustries.size());
    for (Object value : rawIndustries) {
      Map<String, Object> item = requireMap(value, "industry projection");
      requireExactFields(item, INDUSTRY_PROJECTION_FIELDS, "industry projection");
      String sourceHash = requireProjectedSourceHash(item.get("sourceHash"), "sourceHash");
      OptionalLong permanentDamage =
          optionalNonNegativeLong(
              item.get("permanentDamageMinorUnits"), "permanentDamageMinorUnits");
      OptionalLong restartCost =
          optionalNonNegativeLong(item.get("restartCostMinorUnits"), "restartCostMinorUnits");
      industries.add(
          new IndustryProjectionV1(
              sourceHash, StarsectorIndustryDisruptionEvidenceV1.of(permanentDamage, restartCost)));
    }
    return new ProjectionResponseV1(
        industries,
        parseHashList(projection.get("commodities"), "commodities"),
        parseHashList(projection.get("conditions"), "conditions"),
        parseHashList(projection.get("priceUpdates"), "priceUpdates"),
        parseHashList(projection.get("markets"), "markets"));
  }

  private static List<String> parseHashList(Object value, String label) {
    List<Object> raw = requireList(value, label);
    List<String> result = new ArrayList<String>(raw.size());
    for (Object itemValue : raw) {
      Map<String, Object> item = requireMap(itemValue, label + " projection");
      requireExactFields(item, HASH_PROJECTION_FIELDS, label + " projection");
      result.add(requireProjectedSourceHash(item.get("sourceHash"), label + " sourceHash"));
    }
    return Collections.unmodifiableList(result);
  }

  private static Map<String, Object> industryMap(
      GameIndustryObservation industry,
      List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> evidenceSources) {
    List<Object> encodedSources = new ArrayList<Object>(evidenceSources.size());
    for (StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1 source :
        evidenceSources) {
      Objects.requireNonNull(source, "evidence source");
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put("sourceId", source.sourceId());
      if (source.available()) {
        encoded.put("status", "VALUE");
        encoded.put(
            "permanentDamageMinorUnits",
            optionalLong(source.evidence().permanentDamageMinorUnits()));
        encoded.put(
            "restartCostMinorUnits", optionalLong(source.evidence().restartCostMinorUnits()));
      } else {
        encoded.put("status", "UNAVAILABLE");
      }
      encodedSources.add(encoded);
    }
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("id", industry.id());
    item.put("sourceModId", industry.sourceModId());
    item.put("tags", new ArrayList<String>(industry.tags()));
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
    item.put("supplyCommodityIds", new ArrayList<String>(industry.supplyCommodityIds()));
    item.put("demandCommodityIds", new ArrayList<String>(industry.demandCommodityIds()));
    item.put("evidenceSources", encodedSources);
    return item;
  }

  private static Map<String, Object> commodityMap(GameCommodityObservation commodity) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("id", commodity.id());
    item.put("sourceModId", commodity.sourceModId());
    item.put("tags", new ArrayList<String>(commodity.tags()));
    item.put("availableUnits", Integer.valueOf(commodity.availableUnits()));
    item.put("maxSupplyUnits", Integer.valueOf(commodity.maxSupplyUnits()));
    item.put("maxDemandUnits", Integer.valueOf(commodity.maxDemandUnits()));
    item.put("stockpileUnits", Long.valueOf(commodity.stockpileUnits()));
    item.put("basePriceRaw", Long.valueOf(commodity.basePriceRaw()));
    item.put("supplyPriceRaw", Long.valueOf(commodity.supplyPriceRaw()));
    item.put("demandPriceRaw", Long.valueOf(commodity.demandPriceRaw()));
    item.put("exportIncome", Integer.valueOf(commodity.exportIncome()));
    item.put("demandValue", Integer.valueOf(commodity.demandValue()));
    item.put("deficitUnits", Integer.valueOf(commodity.deficitUnits()));
    item.put("excessUnits", Integer.valueOf(commodity.excessUnits()));
    item.put("illegal", Boolean.valueOf(commodity.illegal()));
    item.put("supplyLegal", Boolean.valueOf(commodity.supplyLegal()));
    item.put("demandLegal", Boolean.valueOf(commodity.demandLegal()));
    item.put("exportMarketSharePpm", optionalLong(commodity.exportMarketSharePpm()));
    item.put("marketValueSharePpm", optionalLong(commodity.marketValueSharePpm()));
    item.put("maxExportGlobal", optionalLong(commodity.maxExportGlobal()));
    item.put("maxExportForFaction", optionalLong(commodity.maxExportForFaction()));
    item.put("marketValueRaw", optionalLong(commodity.marketValueRaw()));
    item.put(
        "marketValueOutsideFactionRaw", optionalLong(commodity.marketValueOutsideFactionRaw()));
    return item;
  }

  private static Map<String, Object> conditionMap(GameMarketConditionObservation condition) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("conditionId", condition.conditionId());
    item.put("instanceId", condition.instanceId());
    item.put("sourceModId", condition.sourceModId());
    item.put("relatedCommodityIds", new ArrayList<String>(condition.relatedCommodityIds()));
    item.put("tags", new ArrayList<String>(condition.tags()));
    return item;
  }

  private static Map<String, Object> priceUpdateMap(GamePriceUpdateObservation update) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("marketId", update.marketId());
    item.put("commodityId", update.commodityId());
    item.put("state", update.state().name());
    item.put("supplyPriceRaw", optionalLong(update.supplyPriceRaw()));
    item.put("demandPriceRaw", optionalLong(update.demandPriceRaw()));
    item.put("demandRaw", optionalLong(update.demandRaw()));
    item.put("availableRaw", optionalLong(update.availableRaw()));
    item.put("timestamp", Long.valueOf(update.timestamp()));
    return item;
  }

  private static Map<String, Object> marketMap(
      GameMarketObservation market,
      List<Integer> industryRefs,
      List<Integer> commodityRefs,
      List<Integer> conditionRefs) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("marketId", market.marketId());
    item.put("factionId", market.factionId());
    item.put("size", Integer.valueOf(market.size()));
    item.put("playerOwned", Boolean.valueOf(market.playerOwned()));
    item.put("stabilityMilli", optionalLong(market.stabilityMilli()));
    item.put("netIncomeMinorUnits", optionalLong(market.netIncomeMinorUnits()));
    item.put("grossIncomeMinorUnits", optionalLong(market.grossIncomeMinorUnits()));
    item.put("exportIncomeMinorUnits", optionalLong(market.exportIncomeMinorUnits()));
    item.put("industryIncomeMinorUnits", optionalLong(market.industryIncomeMinorUnits()));
    item.put("industryUpkeepMinorUnits", optionalLong(market.industryUpkeepMinorUnits()));
    item.put("tags", new ArrayList<String>(market.tags()));
    item.put("industryIds", new ArrayList<String>(market.industryIds()));
    item.put("industryRefs", industryRefs);
    item.put("commodityRefs", commodityRefs);
    item.put("conditionRefs", conditionRefs);
    return item;
  }

  private static List<Integer> refs(int start, int count) {
    List<Integer> result = new ArrayList<Integer>(count);
    for (int index = 0; index < count; index++) {
      result.add(Integer.valueOf(start + index));
    }
    return result;
  }

  private static void requireSize(List<?> values, int expected, String label) {
    if (values.size() != expected) {
      throw new IllegalStateException(
          "observation source projection " + label + " count differs from request");
    }
  }

  private static String requireProjectedSourceHash(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalStateException("observation source projection " + label + " is invalid");
    }
    String hash = (String) value;
    if (hash.length() != 64) {
      throw new IllegalStateException("observation source projection " + label + " is invalid");
    }
    for (int index = 0; index < hash.length(); index++) {
      char character = hash.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalStateException("observation source projection " + label + " is invalid");
      }
    }
    return hash;
  }

  private static OptionalLong optionalNonNegativeLong(Object value, String label) {
    if (value == null) {
      return OptionalLong.empty();
    }
    if (!(value instanceof Long)) {
      throw new IllegalStateException("observation source projection " + label + " is invalid");
    }
    long number = ((Long) value).longValue();
    if (number < 0L) {
      throw new IllegalStateException("observation source projection " + label + " is invalid");
    }
    return OptionalLong.of(number);
  }

  private static Long optionalLong(OptionalLong value) {
    OptionalLong checked = Objects.requireNonNull(value, "optionalLong");
    return checked.isPresent() ? Long.valueOf(checked.getAsLong()) : null;
  }

  private static void requireSchema(Map<String, Object> root) {
    Object value = root.get("schemaVersion");
    if (!(value instanceof Long) || ((Long) value).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("observation source projection schema is unsupported");
    }
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(
          "observation source projection " + label + " is not an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result = (Map<String, Object>) value;
    return result;
  }

  private static List<Object> requireList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException(
          "observation source projection " + label + " is not an array");
    }
    @SuppressWarnings("unchecked")
    List<Object> result = (List<Object>) value;
    return result;
  }

  private static void requireExactFields(
      Map<String, Object> value, Set<String> expected, String label) {
    if (!value.keySet().equals(expected)) {
      throw new IllegalStateException("observation source projection " + label + " fields differ");
    }
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  static final class MarketProjectionV1 {
    private final String sourceHash;
    private final List<IndustryProjectionV1> industries;
    private final List<String> commodities;
    private final List<String> conditions;

    private MarketProjectionV1(
        String sourceHash,
        List<IndustryProjectionV1> industries,
        List<String> commodities,
        List<String> conditions) {
      this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
      this.industries =
          Collections.unmodifiableList(
              new ArrayList<IndustryProjectionV1>(
                  Objects.requireNonNull(industries, "industries")));
      this.commodities =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(commodities, "commodities")));
      this.conditions =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(conditions, "conditions")));
    }

    String sourceHash() {
      return sourceHash;
    }

    List<IndustryProjectionV1> industries() {
      return industries;
    }

    List<String> commodities() {
      return commodities;
    }

    List<String> conditions() {
      return conditions;
    }
  }

  static final class IndustryProjectionV1 {
    private final String sourceHash;
    private final StarsectorIndustryDisruptionEvidenceV1 evidence;

    private IndustryProjectionV1(
        String sourceHash, StarsectorIndustryDisruptionEvidenceV1 evidence) {
      this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
      this.evidence = Objects.requireNonNull(evidence, "evidence");
    }

    String sourceHash() {
      return sourceHash;
    }

    StarsectorIndustryDisruptionEvidenceV1 evidence() {
      return evidence;
    }
  }

  private static final class ProjectionResponseV1 {
    private final List<IndustryProjectionV1> industries;
    private final List<String> commodities;
    private final List<String> conditions;
    private final List<String> priceUpdates;
    private final List<String> markets;

    private ProjectionResponseV1(
        List<IndustryProjectionV1> industries,
        List<String> commodities,
        List<String> conditions,
        List<String> priceUpdates,
        List<String> markets) {
      this.industries = industries;
      this.commodities = commodities;
      this.conditions = conditions;
      this.priceUpdates = priceUpdates;
      this.markets = markets;
    }
  }
}
