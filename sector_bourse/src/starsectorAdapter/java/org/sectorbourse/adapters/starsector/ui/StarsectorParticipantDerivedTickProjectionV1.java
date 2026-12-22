/*
 * 职责：把已提交参与者上下文载荷与市场字段送入无状态 ABI141，并严格重建只读派生投影。
 * 边界：只序列化原始字段、调用原生桥、校验协议并重建 DTO；不筛选来源、不解释信号、不计算指标或哈希。
 * 失败语义：缺失上下文返回空；原生调用、协议、拒收、溢出或不一致哈希立即失败，不回退为本地计算。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantClassV1;
import org.sectorbourse.contracts.participant.ParticipantCoverageV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;

/** 参与者模型 tick 派生投影的 Starsector ABI141 薄端口。 */
final class StarsectorParticipantDerivedTickProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "result")));
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "tickInputId",
                  "activeSourceCount",
                  "eventApplied",
                  "flowMetrics",
                  "coverageHash",
                  "observationHash",
                  "liquidityInputHash")));
  private static final Set<String> METRIC_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "retailFlowPpm",
                  "institutionFlowPpm",
                  "factionFlowPpm",
                  "retailParticipationPpm",
                  "institutionParticipationPpm",
                  "factionParticipationPpm",
                  "flowPressureBps",
                  "attentionPpm",
                  "liquidityStressPpm",
                  "coverageId",
                  "eventInputCount")));
  private static final List<ParticipantClassV1> ALL_CLASSES =
      Collections.unmodifiableList(
          Arrays.asList(
              ParticipantClassV1.RETAIL,
              ParticipantClassV1.INSTITUTION,
              ParticipantClassV1.FACTION_FUND));

  static final StarsectorParticipantDerivedTickProjectionV1 INSTANCE =
      new StarsectorParticipantDerivedTickProjectionV1(
          SectorBourseNativeBridge::projectParticipantDerivedTick);

  private final UnaryOperator<String> nativeCall;

  StarsectorParticipantDerivedTickProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  static Optional<ResultV1> project(FillStagedCommitMarketStateV1 market) {
    return INSTANCE.projectWith(market);
  }

  Optional<ResultV1> projectWith(FillStagedCommitMarketStateV1 market) {
    Objects.requireNonNull(market, "market");
    return projectWithContextPayload(
        market.participantContext(),
        market.snapshot().marketBaseSnapshotHash(),
        market.snapshot().snapshotHash(),
        market.snapshot().baseVolumeAtOpen().units(),
        market.snapshot().tick());
  }

  Optional<ResultV1> projectWithContextPayload(
      Optional<ParticipantMarketContextV1> context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long syntheticActivityUnits,
      long tick) {
    Objects.requireNonNull(context, "context");
    String contextPayload = context.isPresent() ? context.get().canonicalPayload() : null;
    String request =
        requestJson(
            contextPayload,
            marketBaseSnapshotHash,
            previousLiquiditySnapshotHash,
            syntheticActivityUnits,
            tick);
    final String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant derived tick native call failed", failure);
    }
    return parseResponse(
        context, marketBaseSnapshotHash, previousLiquiditySnapshotHash, tick, response);
  }

  static String requestJson(
      String contextPayload,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long syntheticActivityUnits,
      long tick) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("participantContextPayload", contextPayload);
    root.put("marketBaseSnapshotHash", marketBaseSnapshotHash);
    root.put("previousLiquiditySnapshotHash", previousLiquiditySnapshotHash);
    root.put("syntheticActivityUnits", Long.valueOf(syntheticActivityUnits));
    root.put("tick", Long.valueOf(tick));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static Optional<ResultV1> parseResponse(
      Optional<ParticipantMarketContextV1> context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long tick,
      String response) {
    Objects.requireNonNull(context, "context");
    if (response == null) {
      throw new IllegalStateException("participant derived tick response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "participant derived tick response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("participant derived tick response fields are not canonical");
    }
    Object schemaVersion = root.get("schemaVersion");
    if (!(schemaVersion instanceof Long) || ((Long) schemaVersion).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant derived tick response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnosticCode = root.get("diagnosticCode");
    Object result = root.get("result");
    if ("UNAVAILABLE".equals(status)) {
      if (diagnosticCode != null || result != null) {
        throw new IllegalStateException(
            "participant derived tick unavailable payload is malformed");
      }
      return Optional.empty();
    }
    if ("INVALID_INPUT".equals(status)) {
      if (result != null || !(diagnosticCode instanceof String)) {
        throw new IllegalStateException("participant derived tick failure payload is malformed");
      }
      String code = requiredNonEmptyText(diagnosticCode, "diagnosticCode");
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"PROJECTED".equals(status)
        || diagnosticCode != null
        || !(result instanceof Map)
        || !context.isPresent()) {
      throw new IllegalStateException("participant derived tick success payload is malformed");
    }
    return Optional.of(
        parseResult(
            context.get(),
            marketBaseSnapshotHash,
            previousLiquiditySnapshotHash,
            tick,
            copyObject(result, "result")));
  }

  private static ResultV1 parseResult(
      ParticipantMarketContextV1 context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long tick,
      Map<String, Object> result) {
    if (!result.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("participant derived tick result fields are not canonical");
    }
    String tickInputId = requiredNonEmptyText(result.get("tickInputId"), "tickInputId");
    long rawActiveSourceCount =
        requiredNonNegativeLong(result.get("activeSourceCount"), "activeSourceCount");
    if (rawActiveSourceCount > Integer.MAX_VALUE) {
      throw new IllegalStateException(
          "participant derived tick active source count is out of range");
    }
    Object eventAppliedValue = result.get("eventApplied");
    if (!(eventAppliedValue instanceof Boolean)) {
      throw new IllegalStateException("participant derived tick eventApplied is not a boolean");
    }
    boolean eventApplied = ((Boolean) eventAppliedValue).booleanValue();
    Object rawMetrics = result.get("flowMetrics");
    if (!(rawMetrics instanceof Map)) {
      throw new IllegalStateException("participant derived tick flow metrics are not an object");
    }
    FlowMetrics metrics = parseMetrics(copyObject(rawMetrics, "flowMetrics"));
    if (eventApplied != (metrics.eventInputCount == 1)) {
      throw new IllegalStateException(
          "participant derived tick event state disagrees with metrics");
    }
    String coverageHash = requiredHash(result.get("coverageHash"), "coverageHash");
    String observationHash = requiredHash(result.get("observationHash"), "observationHash");
    String liquidityInputHash =
        requiredHash(result.get("liquidityInputHash"), "liquidityInputHash");
    ParticipantFlowProjectionV1 projection =
        reconstruct(
            context,
            marketBaseSnapshotHash,
            previousLiquiditySnapshotHash,
            tick,
            tickInputId,
            metrics,
            coverageHash,
            observationHash,
            liquidityInputHash);
    return new ResultV1(projection, (int) rawActiveSourceCount, eventApplied);
  }

  private static FlowMetrics parseMetrics(Map<String, Object> metrics) {
    if (!metrics.keySet().equals(METRIC_FIELDS)) {
      throw new IllegalStateException("participant derived tick metric fields are not canonical");
    }
    long eventInputCount =
        requiredNonNegativeLong(metrics.get("eventInputCount"), "eventInputCount");
    if (eventInputCount > 1L) {
      throw new IllegalStateException("participant derived tick event input count is invalid");
    }
    return new FlowMetrics(
        requiredLong(metrics.get("retailFlowPpm"), "retailFlowPpm"),
        requiredLong(metrics.get("institutionFlowPpm"), "institutionFlowPpm"),
        requiredLong(metrics.get("factionFlowPpm"), "factionFlowPpm"),
        requiredLong(metrics.get("retailParticipationPpm"), "retailParticipationPpm"),
        requiredLong(metrics.get("institutionParticipationPpm"), "institutionParticipationPpm"),
        requiredLong(metrics.get("factionParticipationPpm"), "factionParticipationPpm"),
        requiredLong(metrics.get("flowPressureBps"), "flowPressureBps"),
        requiredLong(metrics.get("attentionPpm"), "attentionPpm"),
        requiredLong(metrics.get("liquidityStressPpm"), "liquidityStressPpm"),
        requiredNonEmptyText(metrics.get("coverageId"), "coverageId"),
        (int) eventInputCount);
  }

  private static ParticipantFlowProjectionV1 reconstruct(
      ParticipantMarketContextV1 context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long tick,
      String tickInputId,
      FlowMetrics metrics,
      String expectedCoverageHash,
      String expectedObservationHash,
      String expectedLiquidityInputHash) {
    ParticipantOpenInput open = context.openInput();
    ParticipantFlowStateV1 state = context.flowState();
    try {
      RatePpm retailFlow = RatePpm.ofPpm(metrics.retailFlowPpm);
      RatePpm institutionFlow = RatePpm.ofPpm(metrics.institutionFlowPpm);
      RatePpm factionFlow = RatePpm.ofPpm(metrics.factionFlowPpm);
      RatePpm retailParticipation = RatePpm.ofUnitInterval(metrics.retailParticipationPpm);
      RatePpm institutionParticipation =
          RatePpm.ofUnitInterval(metrics.institutionParticipationPpm);
      RatePpm factionParticipation = RatePpm.ofUnitInterval(metrics.factionParticipationPpm);
      RateBps pressure = RateBps.ofMinorUnits(metrics.flowPressureBps);
      RatePpm attention = RatePpm.ofUnitInterval(metrics.attentionPpm);
      RatePpm stress = RatePpm.ofUnitInterval(metrics.liquidityStressPpm);
      ParticipantCoverageV1 coverage =
          ParticipantCoverageV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              metrics.coverageId,
              open.instrumentId(),
              open.dayId(),
              tick,
              open.generationId(),
              ALL_CLASSES,
              metrics.eventInputCount,
              open.dataQuality());
      if (!coverage.coverageHash().equals(expectedCoverageHash)) {
        throw new IllegalStateException("participant derived tick coverage hash disagrees");
      }
      ParticipantTickObservationV1 observation =
          ParticipantTickObservationV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              open.instrumentId(),
              open.dayId(),
              tick,
              open.generationId(),
              retailFlow,
              institutionFlow,
              factionFlow,
              retailParticipation,
              institutionParticipation,
              factionParticipation,
              open.borrowSupplyHintUnits(),
              pressure,
              attention,
              stress,
              open.dataQuality(),
              coverage.coverageHash());
      if (!observation.observationHash().equals(expectedObservationHash)) {
        throw new IllegalStateException("participant derived tick observation hash disagrees");
      }
      ParticipantLiquidityInput liquidityInput =
          ParticipantLiquidityInput.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              tickInputId,
              open.inputId(),
              open.inputHash(),
              open.instrumentId(),
              open.dayId(),
              tick,
              open.generationId(),
              open.seed(),
              open.configHash(),
              context.flowPolicy().participantPolicyVersion(),
              open.instrumentStateVersion(),
              state.stateHash(),
              marketBaseSnapshotHash,
              previousLiquiditySnapshotHash,
              context.contextHash(),
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              retailFlow,
              institutionFlow,
              factionFlow,
              retailParticipation,
              institutionParticipation,
              factionParticipation,
              open.borrowSupplyHintUnits(),
              pressure,
              attention,
              stress,
              open.dataQuality());
      if (!liquidityInput.inputHash().equals(expectedLiquidityInputHash)) {
        throw new IllegalStateException("participant derived tick liquidity input hash disagrees");
      }
      return ParticipantFlowProjectionV1.create(observation, coverage, liquidityInput);
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "participant derived tick metrics violate Java contract", failure);
    }
  }

  private static Map<String, Object> copyObject(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("participant derived tick " + label + " is not an object");
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(
            "participant derived tick " + label + " contains a non-string key");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static long requiredLong(Object value, String field) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("participant derived tick field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }

  private static long requiredNonNegativeLong(Object value, String field) {
    long result = requiredLong(value, field);
    if (result < 0L) {
      throw new IllegalStateException(
          "participant derived tick field must be non-negative: " + field);
    }
    return result;
  }

  private static String requiredNonEmptyText(Object value, String field) {
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(
          "participant derived tick field is not non-empty text: " + field);
    }
    return (String) value;
  }

  private static String requiredHash(Object value, String field) {
    String hash = requiredNonEmptyText(value, field);
    if (hash.length() != 64) {
      throw new IllegalStateException("participant derived tick hash has invalid length: " + field);
    }
    for (int index = 0; index < hash.length(); index++) {
      char character = hash.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalStateException(
            "participant derived tick hash is not lowercase SHA-256: " + field);
      }
    }
    return hash;
  }

  private static final class FlowMetrics {
    private final long retailFlowPpm;
    private final long institutionFlowPpm;
    private final long factionFlowPpm;
    private final long retailParticipationPpm;
    private final long institutionParticipationPpm;
    private final long factionParticipationPpm;
    private final long flowPressureBps;
    private final long attentionPpm;
    private final long liquidityStressPpm;
    private final String coverageId;
    private final int eventInputCount;

    private FlowMetrics(
        long retailFlowPpm,
        long institutionFlowPpm,
        long factionFlowPpm,
        long retailParticipationPpm,
        long institutionParticipationPpm,
        long factionParticipationPpm,
        long flowPressureBps,
        long attentionPpm,
        long liquidityStressPpm,
        String coverageId,
        int eventInputCount) {
      this.retailFlowPpm = retailFlowPpm;
      this.institutionFlowPpm = institutionFlowPpm;
      this.factionFlowPpm = factionFlowPpm;
      this.retailParticipationPpm = retailParticipationPpm;
      this.institutionParticipationPpm = institutionParticipationPpm;
      this.factionParticipationPpm = factionParticipationPpm;
      this.flowPressureBps = flowPressureBps;
      this.attentionPpm = attentionPpm;
      this.liquidityStressPpm = liquidityStressPpm;
      this.coverageId = coverageId;
      this.eventInputCount = eventInputCount;
    }
  }

  /** 一次模型时点投影及其活动来源计数。 */
  static final class ResultV1 {
    private final ParticipantFlowProjectionV1 projection;
    private final int activeSourceCount;
    private final boolean eventApplied;

    private ResultV1(
        ParticipantFlowProjectionV1 projection, int activeSourceCount, boolean eventApplied) {
      this.projection = Objects.requireNonNull(projection, "projection");
      if (activeSourceCount < 0) {
        throw new IllegalArgumentException("activeSourceCount must be non-negative");
      }
      this.activeSourceCount = activeSourceCount;
      this.eventApplied = eventApplied;
    }

    ParticipantFlowProjectionV1 projection() {
      return projection;
    }

    int activeSourceCount() {
      return activeSourceCount;
    }

    boolean eventApplied() {
      return eventApplied;
    }
  }
}
