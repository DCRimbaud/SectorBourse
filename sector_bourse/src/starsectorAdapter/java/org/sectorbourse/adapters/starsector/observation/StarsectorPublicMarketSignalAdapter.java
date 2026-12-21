/*
 * 文件职责：把经济快照、公司投影和公开事件观察序列化为无状态 ABI131 请求，并严格解析 Rust 返回的公开市场信号批次。
 * 边界与不变量：Java 只复制协议字段、调用原生桥并回填既有 DTO；筛选、匹配、优先级、权重、去重、有效期、
 * 来源 ID/规范哈希和最终稳定排序均由 Rust 生成，不保留本地业务公式或回退路径。
 * 失败语义：空输入、负游戏日、Rust 拒绝、重复/未知/缺失协议字段或畸形响应全部显式失败关闭。
 * 线程与生命周期：实例仅持有调用函数引用；每次 adapt 构造局部请求并返回不可变 TreeMap，不持有业务状态或游戏对象。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionSourceV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 公开市场信号来源的无状态 Rust ABI131 投影适配器。 */
public final class StarsectorPublicMarketSignalAdapter {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields("schemaVersion", "status", "diagnosticCode", "batches");
  private static final Set<String> BATCH_FIELDS = fields("instrumentId", "batchHash", "signals");
  private static final Set<String> SIGNAL_FIELDS =
      fields(
          "schemaVersion",
          "canonicalEncodingVersion",
          "kind",
          "sourceId",
          "sourceDay",
          "marketId",
          "factionId",
          "relatedCommodityId",
          "attentionDeltaPpm",
          "pressureDeltaBps",
          "factionActivationPpm",
          "liquidityReductionPpm",
          "sourceWeightPpm",
          "capacityLossPpm",
          "outputLossPpm",
          "routeDisruptionPpm",
          "marketAccessLossPpm",
          "expectedDamageBps",
          "warIntensityPpm",
          "expiresAfterDays",
          "sourceHash");

  private final UnaryOperator<String> nativeCall;

  /** 生产无参构造，固定经 handle 0 调用无状态 ABI131。 */
  public StarsectorPublicMarketSignalAdapter() {
    this(SectorBourseNativeBridge::adaptPublicMarketSignalSources);
  }

  /** 使用显式原生调用函数创建协议测试适配器。 */
  StarsectorPublicMarketSignalAdapter(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /**
   * 把当前经济与公开事件事实投影为按 instrumentId 排序的公开市场信号批次。
   *
   * @param snapshot 当前主线程经济快照
   * @param projections 当前公司投影批次
   * @param currentDay 当前非负游戏日
   * @param eventObservations 当前结构化公开事件观察
   * @return 仅包含 Rust 已确认非空批次的不可变、按标的排序映射
   */
  public Map<String, PublicMarketSignalBatchV1> adapt(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Collection<GamePublicEventObservation> eventObservations) {
    String request = requestJson(snapshot, projections, currentDay, eventObservations);
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("public market signal source native call failed", failure);
    }
    return parseResponse(response);
  }

  /**
   * 兼容以来源哈希索引事件调用方的重载。
   *
   * @param eventObservations 事件来源哈希到观察的映射
   * @return 与集合重载相同的确定性结果
   */
  public Map<String, PublicMarketSignalBatchV1> adapt(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Map<String, GamePublicEventObservation> eventObservations) {
    Objects.requireNonNull(eventObservations, "eventObservations");
    return adapt(snapshot, projections, currentDay, eventObservations.values());
  }

  static String requestJson(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Collection<GamePublicEventObservation> eventObservations) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(eventObservations, "eventObservations");
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }

    List<Object> markets = new ArrayList<Object>(snapshot.markets().size());
    for (GameMarketObservation market : snapshot.markets()) {
      markets.add(market == null ? null : marketMap(market));
    }

    List<Object> classifications =
        new ArrayList<Object>(snapshot.classification().results().size());
    for (EconomySectorClassificationV1 classification : snapshot.classification().results()) {
      if (classification == null) {
        classifications.add(null);
        continue;
      }
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("classificationHash", classification.classificationHash());
      item.put("marketId", classification.observation().marketId());
      item.put("industryId", classification.observation().industryId());
      classifications.add(item);
    }

    List<Object> companies = new ArrayList<Object>(projections.companies().size());
    for (EconomyCompanyProjectionV1 company : projections.companies()) {
      companies.add(companyMap(company));
    }

    List<Object> events = new ArrayList<Object>(eventObservations.size());
    for (GamePublicEventObservation event : eventObservations) {
      events.add(eventMap(Objects.requireNonNull(event, "eventObservation")));
    }

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("currentDay", Long.valueOf(currentDay));
    request.put("markets", markets);
    request.put("classifications", classifications);
    request.put("companies", companies);
    request.put("events", events);
    return LiveRuntimeJsonWriteV1.write(request);
  }

  static Map<String, PublicMarketSignalBatchV1> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("public market signal source response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "public market signal source response is not strict JSON", failure);
    }
    requireExactFields(root, RESPONSE_FIELDS, "public market signal source response");
    if (requireLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("public market signal source schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object batchesValue = root.get("batches");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()
          || batchesValue != null) {
        throw new IllegalStateException(
            "public market signal source failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"ADAPTED".equals(status) || diagnostic != null || !(batchesValue instanceof List)) {
      throw new IllegalStateException("public market signal source success payload is invalid");
    }

    TreeMap<String, PublicMarketSignalBatchV1> result =
        new TreeMap<String, PublicMarketSignalBatchV1>();
    for (Object rawBatch : (List<?>) batchesValue) {
      PublicMarketSignalBatchV1 batch = parseBatch(rawBatch);
      if (result.put(batch.instrumentId(), batch) != null) {
        throw new IllegalStateException(
            "public market signal source response contains duplicate instruments");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static Map<String, Object> marketMap(GameMarketObservation market) {
    List<Object> industries = new ArrayList<Object>(market.industries().size());
    for (GameIndustryObservation industry : market.industries()) {
      if (industry == null) {
        industries.add(null);
        continue;
      }
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("id", industry.id());
      item.put("functional", Boolean.valueOf(industry.functional()));
      item.put("disrupted", Boolean.valueOf(industry.disrupted()));
      item.put("building", Boolean.valueOf(industry.building()));
      item.put("upgrading", Boolean.valueOf(industry.upgrading()));
      item.put("disruptedDaysMilli", nullableLong(industry.disruptedDaysMilli()));
      item.put("supplyCommodityIds", industry.supplyCommodityIds());
      item.put("demandCommodityIds", industry.demandCommodityIds());
      industries.add(item);
    }

    List<Object> commodities = new ArrayList<Object>(market.commodities().size());
    for (GameCommodityObservation commodity : market.commodities()) {
      Objects.requireNonNull(commodity, "commodity");
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("id", commodity.id());
      item.put("sourceModId", commodity.sourceModId());
      item.put("deficitUnits", Integer.valueOf(commodity.deficitUnits()));
      item.put("excessUnits", Integer.valueOf(commodity.excessUnits()));
      commodities.add(item);
    }

    List<Object> conditions = new ArrayList<Object>(market.conditions().size());
    for (GameMarketConditionObservation condition : market.conditions()) {
      Objects.requireNonNull(condition, "condition");
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("conditionId", condition.conditionId());
      item.put("instanceId", condition.instanceId());
      item.put("sourceHash", condition.sourceHash());
      item.put("relatedCommodityIds", condition.relatedCommodityIds());
      conditions.add(item);
    }

    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("marketId", market.marketId());
    result.put("factionId", market.factionId());
    result.put("stabilityMilli", nullableLong(market.stabilityMilli()));
    result.put("netIncomeMinorUnits", nullableLong(market.netIncomeMinorUnits()));
    result.put("industries", industries);
    result.put("commodities", commodities);
    result.put("conditions", conditions);
    return result;
  }

  private static Map<String, Object> companyMap(EconomyCompanyProjectionV1 company) {
    List<Object> sources = new ArrayList<Object>(company.sources().size());
    for (EconomyCompanyProjectionSourceV1 source : company.sources()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("marketId", source.marketId());
      item.put("classificationHash", source.classificationHash());
      sources.add(item);
    }

    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("companyId", company.company().companyId());
    result.put("factionId", company.company().factionId());
    result.put("instrumentId", company.instrument().instrumentSpec().instrumentId());
    result.put("role", company.role().name());
    result.put("incomeKnownSumMinorUnits", Long.valueOf(company.income().knownSumMinorUnits()));
    result.put("incomeSourceCount", Integer.valueOf(company.income().sourceCount()));
    result.put("incomePresentSourceCount", Integer.valueOf(company.income().presentSourceCount()));
    result.put("sources", sources);
    return result;
  }

  private static Map<String, Object> eventMap(GamePublicEventObservation event) {
    List<Object> priceUpdates = new ArrayList<Object>(event.priceUpdates().size());
    for (GamePriceUpdateObservation update : event.priceUpdates()) {
      Objects.requireNonNull(update, "priceUpdate");
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("commodityId", update.commodityId());
      item.put("state", update.state().name());
      priceUpdates.add(item);
    }

    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("eventType", event.eventType());
    result.put("eventId", event.eventId());
    result.put("sourceHash", event.sourceHash());
    result.put("marketId", event.marketId());
    result.put("factionId", event.factionId());
    result.put("relatedCommodityIds", event.relatedCommodityIds());
    result.put("priceUpdates", priceUpdates);
    return result;
  }

  private static PublicMarketSignalBatchV1 parseBatch(Object rawBatch) {
    Map<String, Object> values = requireMap(rawBatch, "batch");
    requireExactFields(values, BATCH_FIELDS, "batch");
    String instrumentId = requireText(values.get("instrumentId"), "instrumentId");
    String batchHash = requireSha256(values.get("batchHash"), "batchHash");
    Object rawSignals = values.get("signals");
    if (!(rawSignals instanceof List) || ((List<?>) rawSignals).isEmpty()) {
      throw new IllegalStateException("public market signal source batch signals are invalid");
    }
    List<PublicMarketSignalV1> signals =
        new ArrayList<PublicMarketSignalV1>(((List<?>) rawSignals).size());
    for (Object rawSignal : (List<?>) rawSignals) {
      signals.add(parseSignal(rawSignal));
    }
    PublicMarketSignalBatchV1 batch;
    try {
      batch = new PublicMarketSignalBatchV1(instrumentId, signals);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "public market signal source batch violates DTO contract", failure);
    }
    if (!batchHash.equals(batch.batchHash())) {
      throw new IllegalStateException("public market signal source batch hash mismatch");
    }
    return batch;
  }

  private static PublicMarketSignalV1 parseSignal(Object rawSignal) {
    Map<String, Object> values = requireMap(rawSignal, "signal");
    requireExactFields(values, SIGNAL_FIELDS, "signal");
    if (requireLong(values.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION
        || requireLong(values.get("canonicalEncodingVersion"), "canonicalEncodingVersion")
            != SCHEMA_VERSION) {
      throw new IllegalStateException("public market signal source signal schema is unsupported");
    }
    PublicMarketSignalKindV1 kind;
    try {
      kind = PublicMarketSignalKindV1.valueOf(requireText(values.get("kind"), "kind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("public market signal source kind is unsupported", failure);
    }
    String sourceHash = requireSha256(values.get("sourceHash"), "sourceHash");
    for (String absentField :
        Arrays.asList(
            "capacityLossPpm",
            "outputLossPpm",
            "routeDisruptionPpm",
            "marketAccessLossPpm",
            "expectedDamageBps",
            "warIntensityPpm")) {
      requireNull(values.get(absentField), absentField);
    }

    PublicMarketSignalV1 signal;
    try {
      signal =
          PublicMarketSignalV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              kind,
              requireText(values.get("sourceId"), "sourceId"),
              requireLong(values.get("sourceDay"), "sourceDay"),
              requireText(values.get("marketId"), "marketId"),
              requireText(values.get("factionId"), "factionId"),
              optionalText(values.get("relatedCommodityId"), "relatedCommodityId"),
              RatePpm.ofPpm(requireLong(values.get("attentionDeltaPpm"), "attentionDeltaPpm")),
              RateBps.ofMinorUnits(requireLong(values.get("pressureDeltaBps"), "pressureDeltaBps")),
              RatePpm.ofUnitInterval(
                  requireLong(values.get("factionActivationPpm"), "factionActivationPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(values.get("liquidityReductionPpm"), "liquidityReductionPpm")),
              RatePpm.ofUnitInterval(requireLong(values.get("sourceWeightPpm"), "sourceWeightPpm")),
              Optional.<RatePpm>empty(),
              Optional.<RatePpm>empty(),
              Optional.<RatePpm>empty(),
              Optional.<RatePpm>empty(),
              Optional.<RateBps>empty(),
              Optional.<RatePpm>empty(),
              requireInt(values.get("expiresAfterDays"), "expiresAfterDays"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "public market signal source signal violates DTO contract", failure);
    }
    if (!sourceHash.equals(signal.sourceHash())) {
      throw new IllegalStateException("public market signal source signal hash mismatch");
    }
    return signal;
  }

  private static Object nullableLong(OptionalLong value) {
    Objects.requireNonNull(value, "optionalLong");
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(
          "public market signal source " + label + " must be an object");
    }
    Map<?, ?> raw = (Map<?, ?>) value;
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(
            "public market signal source " + label + " has a non-string field");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static void requireExactFields(
      Map<String, Object> values, Set<String> expected, String label) {
    if (!values.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException(
          "public market signal source " + label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException(
          "public market signal source " + label + " is outside int range");
    }
    return (int) parsed;
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException(
          "public market signal source " + label + " must be a non-empty string");
    }
    return (String) value;
  }

  private static String requireSha256(Object value, String label) {
    String parsed = requireText(value, label);
    if (!parsed.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(
          "public market signal source " + label + " must be a lower-case SHA-256 digest");
    }
    return parsed;
  }

  private static Optional<String> optionalText(Object value, String label) {
    return value == null ? Optional.<String>empty() : Optional.of(requireText(value, label));
  }

  private static void requireNull(Object value, String label) {
    if (value != null) {
      throw new IllegalStateException("public market signal source " + label + " must be null");
    }
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }
}
