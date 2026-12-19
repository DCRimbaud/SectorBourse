/*
 * 职责：把参与者 tick 请求编码为 ABI95，并严格重建观察、覆盖与流动性输入 DTO。
 * 边界：只序列化原始字段、协议校验和 DTO 映射；不计算流量、压力、参与度、注意力或覆盖率公式。
 * 失败语义：Rust 拒绝、溢出、未知字段或类型错误时 fail closed，不回退 Java 公式。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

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
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantClassV1;
import org.sectorbourse.contracts.participant.ParticipantCoverageV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowCalculatorV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;

/** 参与者单 tick 流投影的 Starsector Rust ABI95 端口。 */
public final class StarsectorParticipantFlowCalculatorV1 implements ParticipantFlowCalculatorV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "metrics")));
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

  /** 生产单例。 */
  public static final StarsectorParticipantFlowCalculatorV1 INSTANCE =
      new StarsectorParticipantFlowCalculatorV1(SectorBourseNativeBridge::projectParticipantFlow);

  private final UnaryOperator<String> nativeCall;

  StarsectorParticipantFlowCalculatorV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public boolean supportsParallelProjection() {
    return true;
  }

  /** {@inheritDoc} */
  @Override
  public ParticipantFlowProjectionV1 project(ParticipantFlowRequestV1 request) {
    Objects.requireNonNull(request, "request");
    String response;
    try {
      response = nativeCall.apply(requestJson(request));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant flow native call failed", failure);
    }
    return parseResponse(request, response);
  }

  static String requestJson(ParticipantFlowRequestV1 request) {
    ParticipantOpenInput open = request.openInput();
    ParticipantFlowStateV1 state = request.state();
    ParticipantFlowPolicyV1 policy = request.policy();
    Map<String, Object> openValues = new LinkedHashMap<String, Object>();
    openValues.put("inputHash", open.inputHash());
    openValues.put("instrumentId", open.instrumentId());
    openValues.put("dayId", Long.valueOf(open.dayId()));
    openValues.put("retailParticipationPpm", Long.valueOf(open.retailParticipationPpm().ppm()));
    openValues.put(
        "institutionParticipationPpm", Long.valueOf(open.institutionParticipationPpm().ppm()));
    openValues.put("factionParticipationPpm", Long.valueOf(open.factionParticipationPpm().ppm()));

    Map<String, Object> stateValues = new LinkedHashMap<String, Object>();
    stateValues.put("retailAttentionPpm", Long.valueOf(state.retailAttentionPpm().ppm()));
    stateValues.put("retailSentimentPpm", Long.valueOf(state.retailSentimentPpm().ppm()));
    stateValues.put(
        "institutionValuationGapPpm", Long.valueOf(state.institutionValuationGapPpm().ppm()));
    stateValues.put(
        "institutionTargetExposurePpm", Long.valueOf(state.institutionTargetExposurePpm().ppm()));
    stateValues.put(
        "institutionRebalanceRatePpm", Long.valueOf(state.institutionRebalanceRatePpm().ppm()));
    stateValues.put("factionBudgetUnits", Long.valueOf(state.factionBudgetUnits().units()));
    stateValues.put(
        "factionStrategicTargetPpm", Long.valueOf(state.factionStrategicTargetPpm().ppm()));
    stateValues.put(
        "factionStrategicPressureBps",
        Long.valueOf(state.factionStrategicPressureBps().minorUnits()));

    Map<String, Object> policyValues = new LinkedHashMap<String, Object>();
    policyValues.put("policyHash", policy.policyHash());
    policyValues.put(
        "retailSentimentWeightPpm", Long.valueOf(policy.retailSentimentWeightPpm().ppm()));
    policyValues.put(
        "institutionRebalanceWeightPpm",
        Long.valueOf(policy.institutionRebalanceWeightPpm().ppm()));
    policyValues.put(
        "factionActivationWeightPpm", Long.valueOf(policy.factionActivationWeightPpm().ppm()));
    policyValues.put(
        "retailPressureWeightBps", Long.valueOf(policy.retailPressureWeightBps().minorUnits()));
    policyValues.put(
        "institutionPressureWeightBps",
        Long.valueOf(policy.institutionPressureWeightBps().minorUnits()));
    policyValues.put(
        "factionPressureWeightBps", Long.valueOf(policy.factionPressureWeightBps().minorUnits()));
    policyValues.put("pressureCapBps", Long.valueOf(policy.pressureCapBps().minorUnits()));
    policyValues.put("baseLiquidityStressPpm", Long.valueOf(policy.baseLiquidityStressPpm().ppm()));
    policyValues.put("retailStressWeightPpm", Long.valueOf(policy.retailStressWeightPpm().ppm()));
    policyValues.put(
        "institutionStressWeightPpm", Long.valueOf(policy.institutionStressWeightPpm().ppm()));
    policyValues.put("factionStressWeightPpm", Long.valueOf(policy.factionStressWeightPpm().ppm()));
    policyValues.put("stressCapPpm", Long.valueOf(policy.stressCapPpm().ppm()));
    policyValues.put(
        "institutionRebalanceRateCapPpm",
        Long.valueOf(policy.institutionRebalanceRateCapPpm().ppm()));
    policyValues.put("factionBudgetCapUnits", Long.valueOf(policy.factionBudgetCapUnits().units()));

    Map<String, Object> eventValues = null;
    if (request.eventInput().isPresent()) {
      ParticipantEventInputV1 event = request.eventInput().get();
      eventValues = new LinkedHashMap<String, Object>();
      eventValues.put("attentionDeltaPpm", Long.valueOf(event.attentionDeltaPpm().ppm()));
      eventValues.put("pressureDeltaBps", Long.valueOf(event.pressureDeltaBps().minorUnits()));
      eventValues.put("factionActivationPpm", Long.valueOf(event.factionActivationPpm().ppm()));
    }

    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("open", openValues);
    root.put("state", stateValues);
    root.put("policy", policyValues);
    root.put("event", eventValues);
    root.put("tick", Long.valueOf(request.tick()));
    root.put("syntheticActivityUnits", Long.valueOf(request.syntheticActivityUnits().units()));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static ParticipantFlowProjectionV1 parseResponse(
      ParticipantFlowRequestV1 request, String response) {
    if (response == null) {
      throw new IllegalStateException("participant flow response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("participant flow response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("participant flow response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant flow schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object metricsValue = root.get("metrics");
    if ("INVALID_INPUT".equals(status)) {
      if (metricsValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("participant flow failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(metricsValue instanceof Map)) {
      throw new IllegalStateException("participant flow success payload is invalid");
    }
    return reconstruct(request, parseMetrics((Map<?, ?>) metricsValue));
  }

  private static FlowMetrics parseMetrics(Map<?, ?> metrics) {
    if (!metrics.keySet().equals(METRIC_FIELDS)) {
      throw new IllegalStateException("participant flow metric fields are not canonical");
    }
    long eventCount = requireLong(metrics.get("eventInputCount"), "eventInputCount");
    if (eventCount < 0L || eventCount > Integer.MAX_VALUE) {
      throw new IllegalStateException("participant flow event count is invalid");
    }
    return new FlowMetrics(
        requireLong(metrics.get("retailFlowPpm"), "retailFlowPpm"),
        requireLong(metrics.get("institutionFlowPpm"), "institutionFlowPpm"),
        requireLong(metrics.get("factionFlowPpm"), "factionFlowPpm"),
        requireLong(metrics.get("retailParticipationPpm"), "retailParticipationPpm"),
        requireLong(metrics.get("institutionParticipationPpm"), "institutionParticipationPpm"),
        requireLong(metrics.get("factionParticipationPpm"), "factionParticipationPpm"),
        requireLong(metrics.get("flowPressureBps"), "flowPressureBps"),
        requireLong(metrics.get("attentionPpm"), "attentionPpm"),
        requireLong(metrics.get("liquidityStressPpm"), "liquidityStressPpm"),
        requireText(metrics.get("coverageId"), "coverageId"),
        (int) eventCount);
  }

  private static ParticipantFlowProjectionV1 reconstruct(
      ParticipantFlowRequestV1 request, FlowMetrics metrics) {
    ParticipantOpenInput open = request.openInput();
    ParticipantFlowStateV1 state = request.state();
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
              request.tick(),
              open.generationId(),
              ALL_CLASSES,
              metrics.eventInputCount,
              open.dataQuality());
      ParticipantTickObservationV1 observation =
          ParticipantTickObservationV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              open.instrumentId(),
              open.dayId(),
              request.tick(),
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
      ParticipantLiquidityInput liquidity =
          ParticipantLiquidityInput.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              request.tickInputId(),
              open.inputId(),
              open.inputHash(),
              open.instrumentId(),
              open.dayId(),
              request.tick(),
              open.generationId(),
              open.seed(),
              open.configHash(),
              open.participantPolicyVersion(),
              open.instrumentStateVersion(),
              state.stateHash(),
              request.marketBaseSnapshotHash(),
              request.previousLiquiditySnapshotHash(),
              request.taskSetHash(),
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
      return ParticipantFlowProjectionV1.create(observation, coverage, liquidity);
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException("participant flow metrics violate Java contract", failure);
    }
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("participant flow " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("participant flow " + label + " is invalid");
    }
    return ((Long) value).longValue();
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
}
