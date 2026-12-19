/*
 * 职责：把已提交参与者上下文转发给无状态 Rust ABI65，并严格解析不可变归因视图。
 * 边界：只序列化原始字段、解析协议和映射 DTO，不筛选活动来源、不排序、不计算加权压力。
 * 失败语义：原生调用或畸形协议直接失败，禁止在本地重算排序、取整或返回部分视图。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 参与者市场归因投影的 Starsector Rust 端口。 */
final class StarsectorParticipantAttributionProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final int EXPIRES_AFTER_DAYS_MAX = 30;

  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "model", "diagnosticCode")));

  private static final Set<String> MODEL_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "instrumentId",
                  "gameDay",
                  "retailFlowPpm",
                  "institutionFlowPpm",
                  "factionFlowPpm",
                  "retailParticipationPpm",
                  "institutionParticipationPpm",
                  "factionParticipationPpm",
                  "externalFlowPressureBps",
                  "attentionPpm",
                  "liquidityStressPpm",
                  "borrowSupplyHintUnits",
                  "retailSentimentPpm",
                  "institutionValuationGapPpm",
                  "institutionTargetExposurePpm",
                  "factionStrategicPressureBps",
                  "warIntensityPpm",
                  "expectedWarRiskBps",
                  "warAdaptationPpm",
                  "warFatiguePpm",
                  "materialDamageSurpriseBps",
                  "activeSourceCount",
                  "sources")));

  private static final Set<String> SOURCE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "kind",
                  "sourceDay",
                  "marketId",
                  "relatedCommodityId",
                  "pressureDeltaBps",
                  "effectivePressureDeltaBps",
                  "attentionDeltaPpm",
                  "sourceWeightPpm",
                  "expiresAfterDays")));

  static final StarsectorParticipantAttributionProjectionV1 INSTANCE =
      new StarsectorParticipantAttributionProjectionV1(
          SectorBourseNativeBridge::projectParticipantAttribution);

  private final UnaryOperator<String> nativeCall;

  StarsectorParticipantAttributionProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ViewV1 project(ParticipantMarketContextV1 context, long gameDay) {
    Objects.requireNonNull(context, "context");
    return parseResponse(nativeCall.apply(requestJson(context, gameDay)));
  }

  static String requestJson(ParticipantMarketContextV1 context, long gameDay) {
    Objects.requireNonNull(context, "context");
    ParticipantOpenInput open = context.openInput();
    ParticipantFlowStateV1 flow = context.flowState();
    ConflictAdaptationStateV1 conflict = context.conflictState();
    StringBuilder request =
        new StringBuilder(1_024)
            .append("{\"instrumentId\":")
            .append(quoted(open.instrumentId()))
            .append(",\"gameDay\":")
            .append(gameDay)
            .append(",\"retailFlowPpm\":")
            .append(open.retailActivityDeltaPpm().ppm())
            .append(",\"institutionFlowPpm\":")
            .append(open.institutionActivityDeltaPpm().ppm())
            .append(",\"factionFlowPpm\":")
            .append(open.factionActivityDeltaPpm().ppm())
            .append(",\"retailParticipationPpm\":")
            .append(open.retailParticipationPpm().ppm())
            .append(",\"institutionParticipationPpm\":")
            .append(open.institutionParticipationPpm().ppm())
            .append(",\"factionParticipationPpm\":")
            .append(open.factionParticipationPpm().ppm())
            .append(",\"externalFlowPressureBps\":")
            .append(open.externalFlowPressureBps().minorUnits())
            .append(",\"attentionPpm\":")
            .append(open.attentionPpm().ppm())
            .append(",\"liquidityStressPpm\":")
            .append(open.liquidityStressPpm().ppm())
            .append(",\"borrowSupplyHintUnits\":")
            .append(open.borrowSupplyHintUnits().units())
            .append(",\"retailSentimentPpm\":")
            .append(flow.retailSentimentPpm().ppm())
            .append(",\"institutionValuationGapPpm\":")
            .append(flow.institutionValuationGapPpm().ppm())
            .append(",\"institutionTargetExposurePpm\":")
            .append(flow.institutionTargetExposurePpm().ppm())
            .append(",\"factionStrategicPressureBps\":")
            .append(flow.factionStrategicPressureBps().minorUnits())
            .append(",\"warIntensityPpm\":")
            .append(conflict.warIntensityPpm().ppm())
            .append(",\"expectedWarRiskBps\":")
            .append(conflict.expectedWarRiskBps().minorUnits())
            .append(",\"warAdaptationPpm\":")
            .append(conflict.warAdaptationPpm().ppm())
            .append(",\"warFatiguePpm\":")
            .append(conflict.warFatiguePpm().ppm())
            .append(",\"materialDamageSurpriseBps\":")
            .append(conflict.materialDamageSurpriseBps().minorUnits())
            .append(",\"sourceSignals\":[");
    List<PublicMarketSignalV1> signals = context.sourceSignals();
    for (int index = 0; index < signals.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      appendSignal(request, signals.get(index));
    }
    return request.append("]}").toString();
  }

  private static void appendSignal(StringBuilder request, PublicMarketSignalV1 signal) {
    request
        .append("{\"kind\":")
        .append(quoted(signal.kind().name()))
        .append(",\"sourceDay\":")
        .append(signal.sourceDay())
        .append(",\"marketId\":")
        .append(quoted(signal.marketId()))
        .append(",\"relatedCommodityId\":")
        .append(
            signal.relatedCommodityId().isPresent()
                ? quoted(signal.relatedCommodityId().get())
                : "null")
        .append(",\"pressureDeltaBps\":")
        .append(signal.pressureDeltaBps().minorUnits())
        .append(",\"attentionDeltaPpm\":")
        .append(signal.attentionDeltaPpm().ppm())
        .append(",\"sourceWeightPpm\":")
        .append(signal.sourceWeightPpm().ppm())
        .append(",\"expiresAfterDays\":")
        .append(signal.expiresAfterDays())
        .append(",\"sourceHash\":")
        .append(quoted(signal.sourceHash()))
        .append('}');
  }

  static ViewV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("participant attribution response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "participant attribution response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("participant attribution response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant attribution response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object model = root.get("model");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || model != null) {
        throw new IllegalStateException("participant attribution failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(model instanceof Map)) {
      throw new IllegalStateException("participant attribution success payload is inconsistent");
    }
    return parseModel(copyObject(model, "model"));
  }

  private static ViewV1 parseModel(Map<String, Object> model) {
    if (!model.keySet().equals(MODEL_FIELDS)) {
      throw new IllegalStateException("participant attribution model fields are not canonical");
    }
    String instrumentId = requiredNonEmptyString(model, "instrumentId");
    long gameDay = requiredNonNegativeLong(model, "gameDay");
    long activeSourceCount = requiredNonNegativeLong(model, "activeSourceCount");
    Object rawSources = model.get("sources");
    if (!(rawSources instanceof List)) {
      throw new IllegalStateException("participant attribution sources are not a list");
    }
    List<SourceV1> sources = new ArrayList<SourceV1>();
    for (Object rawSource : (List<?>) rawSources) {
      sources.add(parseSource(copyObject(rawSource, "source")));
    }
    if (activeSourceCount < sources.size()) {
      throw new IllegalStateException(
          "participant attribution active count is smaller than visible sources");
    }
    return new ViewV1(
        instrumentId,
        gameDay,
        requiredLong(model, "retailFlowPpm"),
        requiredLong(model, "institutionFlowPpm"),
        requiredLong(model, "factionFlowPpm"),
        requiredLong(model, "retailParticipationPpm"),
        requiredLong(model, "institutionParticipationPpm"),
        requiredLong(model, "factionParticipationPpm"),
        requiredLong(model, "externalFlowPressureBps"),
        requiredLong(model, "attentionPpm"),
        requiredLong(model, "liquidityStressPpm"),
        requiredNonNegativeLong(model, "borrowSupplyHintUnits"),
        requiredLong(model, "retailSentimentPpm"),
        requiredLong(model, "institutionValuationGapPpm"),
        requiredLong(model, "institutionTargetExposurePpm"),
        requiredLong(model, "factionStrategicPressureBps"),
        requiredLong(model, "warIntensityPpm"),
        requiredNonNegativeLong(model, "expectedWarRiskBps"),
        requiredLong(model, "warAdaptationPpm"),
        requiredLong(model, "warFatiguePpm"),
        requiredNonNegativeLong(model, "materialDamageSurpriseBps"),
        activeSourceCount,
        sources);
  }

  private static SourceV1 parseSource(Map<String, Object> source) {
    if (!source.keySet().equals(SOURCE_FIELDS)) {
      throw new IllegalStateException("participant attribution source fields are not canonical");
    }
    String kindText = requiredNonEmptyString(source, "kind");
    PublicMarketSignalKindV1 kind;
    try {
      kind = PublicMarketSignalKindV1.valueOf(kindText);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("participant attribution source kind is unknown", failure);
    }
    Object related = source.get("relatedCommodityId");
    String relatedCommodityId;
    if (related == null) {
      relatedCommodityId = "";
    } else if (related instanceof String && !((String) related).isEmpty()) {
      relatedCommodityId = (String) related;
    } else {
      throw new IllegalStateException("participant attribution related commodity id is malformed");
    }
    long expiresAfterDays = requiredLong(source, "expiresAfterDays");
    if (expiresAfterDays < 0L || expiresAfterDays > EXPIRES_AFTER_DAYS_MAX) {
      throw new IllegalStateException("participant attribution expiry is outside supported range");
    }
    return new SourceV1(
        kind,
        requiredNonNegativeLong(source, "sourceDay"),
        requiredNonEmptyString(source, "marketId"),
        relatedCommodityId,
        requiredLong(source, "pressureDeltaBps"),
        requiredLong(source, "effectivePressureDeltaBps"),
        requiredLong(source, "attentionDeltaPpm"),
        requiredLong(source, "sourceWeightPpm"),
        (int) expiresAfterDays);
  }

  private static Map<String, Object> copyObject(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("participant attribution " + label + " is not an object");
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(
            "participant attribution " + label + " contains a non-string key");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static long requiredLong(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("participant attribution field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }

  private static long requiredNonNegativeLong(Map<String, Object> object, String field) {
    long value = requiredLong(object, field);
    if (value < 0L) {
      throw new IllegalStateException(
          "participant attribution field must be non-negative: " + field);
    }
    return value;
  }

  private static String requiredNonEmptyString(Map<String, Object> object, String field) {
    Object value = object.get(field);
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(
          "participant attribution field is not a non-empty string: " + field);
    }
    return (String) value;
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

  /** Rust committed context 对应的不可变归因视图。 */
  static final class ViewV1 {
    private final String instrumentId;
    private final long gameDay;
    private final long retailFlowPpm;
    private final long institutionFlowPpm;
    private final long factionFlowPpm;
    private final long retailParticipationPpm;
    private final long institutionParticipationPpm;
    private final long factionParticipationPpm;
    private final long externalFlowPressureBps;
    private final long attentionPpm;
    private final long liquidityStressPpm;
    private final long borrowSupplyHintUnits;
    private final long retailSentimentPpm;
    private final long institutionValuationGapPpm;
    private final long institutionTargetExposurePpm;
    private final long factionStrategicPressureBps;
    private final long warIntensityPpm;
    private final long expectedWarRiskBps;
    private final long warAdaptationPpm;
    private final long warFatiguePpm;
    private final long materialDamageSurpriseBps;
    private final long activeSourceCount;
    private final List<SourceV1> sources;

    private ViewV1(
        String instrumentId,
        long gameDay,
        long retailFlowPpm,
        long institutionFlowPpm,
        long factionFlowPpm,
        long retailParticipationPpm,
        long institutionParticipationPpm,
        long factionParticipationPpm,
        long externalFlowPressureBps,
        long attentionPpm,
        long liquidityStressPpm,
        long borrowSupplyHintUnits,
        long retailSentimentPpm,
        long institutionValuationGapPpm,
        long institutionTargetExposurePpm,
        long factionStrategicPressureBps,
        long warIntensityPpm,
        long expectedWarRiskBps,
        long warAdaptationPpm,
        long warFatiguePpm,
        long materialDamageSurpriseBps,
        long activeSourceCount,
        List<SourceV1> sources) {
      this.instrumentId = instrumentId;
      this.gameDay = gameDay;
      this.retailFlowPpm = retailFlowPpm;
      this.institutionFlowPpm = institutionFlowPpm;
      this.factionFlowPpm = factionFlowPpm;
      this.retailParticipationPpm = retailParticipationPpm;
      this.institutionParticipationPpm = institutionParticipationPpm;
      this.factionParticipationPpm = factionParticipationPpm;
      this.externalFlowPressureBps = externalFlowPressureBps;
      this.attentionPpm = attentionPpm;
      this.liquidityStressPpm = liquidityStressPpm;
      this.borrowSupplyHintUnits = borrowSupplyHintUnits;
      this.retailSentimentPpm = retailSentimentPpm;
      this.institutionValuationGapPpm = institutionValuationGapPpm;
      this.institutionTargetExposurePpm = institutionTargetExposurePpm;
      this.factionStrategicPressureBps = factionStrategicPressureBps;
      this.warIntensityPpm = warIntensityPpm;
      this.expectedWarRiskBps = expectedWarRiskBps;
      this.warAdaptationPpm = warAdaptationPpm;
      this.warFatiguePpm = warFatiguePpm;
      this.materialDamageSurpriseBps = materialDamageSurpriseBps;
      this.activeSourceCount = activeSourceCount;
      this.sources = Collections.unmodifiableList(new ArrayList<SourceV1>(sources));
    }

    String instrumentId() {
      return instrumentId;
    }

    long gameDay() {
      return gameDay;
    }

    long retailFlowPpm() {
      return retailFlowPpm;
    }

    long institutionFlowPpm() {
      return institutionFlowPpm;
    }

    long factionFlowPpm() {
      return factionFlowPpm;
    }

    long retailParticipationPpm() {
      return retailParticipationPpm;
    }

    long institutionParticipationPpm() {
      return institutionParticipationPpm;
    }

    long factionParticipationPpm() {
      return factionParticipationPpm;
    }

    long externalFlowPressureBps() {
      return externalFlowPressureBps;
    }

    long attentionPpm() {
      return attentionPpm;
    }

    long liquidityStressPpm() {
      return liquidityStressPpm;
    }

    long borrowSupplyHintUnits() {
      return borrowSupplyHintUnits;
    }

    long retailSentimentPpm() {
      return retailSentimentPpm;
    }

    long institutionValuationGapPpm() {
      return institutionValuationGapPpm;
    }

    long institutionTargetExposurePpm() {
      return institutionTargetExposurePpm;
    }

    long factionStrategicPressureBps() {
      return factionStrategicPressureBps;
    }

    long warIntensityPpm() {
      return warIntensityPpm;
    }

    long expectedWarRiskBps() {
      return expectedWarRiskBps;
    }

    long warAdaptationPpm() {
      return warAdaptationPpm;
    }

    long warFatiguePpm() {
      return warFatiguePpm;
    }

    long materialDamageSurpriseBps() {
      return materialDamageSurpriseBps;
    }

    long activeSourceCount() {
      return activeSourceCount;
    }

    List<SourceV1> sources() {
      return sources;
    }
  }

  /** 一个公开来源的 Rust 只读归因投影。 */
  static final class SourceV1 {
    private final PublicMarketSignalKindV1 kind;
    private final long sourceDay;
    private final String marketId;
    private final String relatedCommodityId;
    private final long pressureDeltaBps;
    private final long effectivePressureDeltaBps;
    private final long attentionDeltaPpm;
    private final long sourceWeightPpm;
    private final int expiresAfterDays;

    private SourceV1(
        PublicMarketSignalKindV1 kind,
        long sourceDay,
        String marketId,
        String relatedCommodityId,
        long pressureDeltaBps,
        long effectivePressureDeltaBps,
        long attentionDeltaPpm,
        long sourceWeightPpm,
        int expiresAfterDays) {
      this.kind = kind;
      this.sourceDay = sourceDay;
      this.marketId = marketId;
      this.relatedCommodityId = relatedCommodityId;
      this.pressureDeltaBps = pressureDeltaBps;
      this.effectivePressureDeltaBps = effectivePressureDeltaBps;
      this.attentionDeltaPpm = attentionDeltaPpm;
      this.sourceWeightPpm = sourceWeightPpm;
      this.expiresAfterDays = expiresAfterDays;
    }

    PublicMarketSignalKindV1 kind() {
      return kind;
    }

    long sourceDay() {
      return sourceDay;
    }

    String marketId() {
      return marketId;
    }

    String relatedCommodityId() {
      return relatedCommodityId;
    }

    long pressureDeltaBps() {
      return pressureDeltaBps;
    }

    long effectivePressureDeltaBps() {
      return effectivePressureDeltaBps;
    }

    long attentionDeltaPpm() {
      return attentionDeltaPpm;
    }

    long sourceWeightPpm() {
      return sourceWeightPpm;
    }

    int expiresAfterDays() {
      return expiresAfterDays;
    }
  }
}
