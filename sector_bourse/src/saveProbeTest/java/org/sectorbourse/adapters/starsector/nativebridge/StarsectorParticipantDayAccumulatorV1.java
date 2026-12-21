/*
 * 职责：把参与者日累积请求编码为 ABI93，严格还原 Rust 返回的下一日策略状态。
 * 边界：只序列化原始整数、严格解析并重建 DTO；不累加、平均、缩放、夹紧或计算下一状态。
 * 失败语义：Rust 拒绝、溢出、未知字段或类型错误时 fail closed，不回退 Java 公式。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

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
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationEntryV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationPortV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;

/** 参与者日累积的 Starsector Rust ABI93 端口。 */
public final class StarsectorParticipantDayAccumulatorV1
    implements ParticipantDayAccumulationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "state")));
  private static final Set<String> STATE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "instrumentId",
                  "dayId",
                  "stateVersion",
                  "participantModelVersion",
                  "sourceGeneration",
                  "retailAttentionPpm",
                  "retailSentimentPpm",
                  "institutionValuationGapPpm",
                  "institutionTargetExposurePpm",
                  "institutionRebalanceRatePpm",
                  "factionBudgetUnits",
                  "factionStrategicTargetPpm",
                  "factionStrategicPressureBps",
                  "externalSavingsRatePpm",
                  "externalWithdrawalRatePpm",
                  "policyHash")));

  /** 生产单例。 */
  public static final StarsectorParticipantDayAccumulatorV1 INSTANCE =
      new StarsectorParticipantDayAccumulatorV1(SectorBourseNativeBridge::accumulateParticipantDay);

  private final UnaryOperator<String> nativeCall;

  StarsectorParticipantDayAccumulatorV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public boolean supportsParallelAccumulation() {
    return true;
  }

  /** {@inheritDoc} */
  @Override
  public ParticipantFlowStateV1 accumulate(ParticipantDayAccumulationRequestV1 request) {
    Objects.requireNonNull(request, "request");
    String response;
    try {
      response = nativeCall.apply(requestJson(request));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant day accumulator native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(ParticipantDayAccumulationRequestV1 request) {
    ParticipantFlowStateV1 opening = request.openingState();
    ParticipantFlowPolicyV1 policy = request.policy();
    Map<String, Object> openingValues = new LinkedHashMap<String, Object>();
    openingValues.put("instrumentId", opening.instrumentId());
    openingValues.put("dayId", Long.valueOf(opening.dayId()));
    openingValues.put("stateVersion", Long.valueOf(opening.stateVersion()));
    openingValues.put("sourceGeneration", opening.sourceGeneration());
    openingValues.put("retailSentimentPpm", Long.valueOf(opening.retailSentimentPpm().ppm()));
    openingValues.put(
        "institutionValuationGapPpm", Long.valueOf(opening.institutionValuationGapPpm().ppm()));
    openingValues.put(
        "institutionTargetExposurePpm", Long.valueOf(opening.institutionTargetExposurePpm().ppm()));
    openingValues.put(
        "institutionRebalanceRatePpm", Long.valueOf(opening.institutionRebalanceRatePpm().ppm()));
    openingValues.put("factionBudgetUnits", Long.valueOf(opening.factionBudgetUnits().units()));
    openingValues.put(
        "factionStrategicTargetPpm", Long.valueOf(opening.factionStrategicTargetPpm().ppm()));
    openingValues.put(
        "factionStrategicPressureBps",
        Long.valueOf(opening.factionStrategicPressureBps().minorUnits()));
    openingValues.put(
        "externalSavingsRatePpm", Long.valueOf(opening.externalSavingsRatePpm().ppm()));
    openingValues.put(
        "externalWithdrawalRatePpm", Long.valueOf(opening.externalWithdrawalRatePpm().ppm()));

    Map<String, Object> policyValues = new LinkedHashMap<String, Object>();
    policyValues.put("participantModelVersion", policy.modelVersion());
    policyValues.put(
        "externalFlowInfluencePpm", Long.valueOf(policy.externalFlowInfluencePpm().ppm()));
    policyValues.put(
        "institutionRebalanceRateCapPpm",
        Long.valueOf(policy.institutionRebalanceRateCapPpm().ppm()));
    policyValues.put("factionBudgetCapUnits", Long.valueOf(policy.factionBudgetCapUnits().units()));
    policyValues.put("policyHash", policy.policyHash());

    List<Map<String, Object>> entries =
        new ArrayList<Map<String, Object>>(request.entries().size());
    for (ParticipantDayAccumulationEntryV1 entry : request.entries()) {
      Map<String, Object> values = new LinkedHashMap<String, Object>();
      values.put("attentionPpm", Long.valueOf(entry.observation().attentionPpm().ppm()));
      values.put(
          "institutionFlowPpm", Long.valueOf(entry.observation().institutionFlowPpm().ppm()));
      values.put("factionFlowPpm", Long.valueOf(entry.observation().factionFlowPpm().ppm()));
      values.put(
          "eventPressureDeltaBps",
          entry.eventInput().isPresent()
              ? Long.valueOf(entry.eventInput().get().pressureDeltaBps().minorUnits())
              : null);
      entries.add(values);
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("opening", openingValues);
    root.put("policy", policyValues);
    root.put("entries", entries);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static ParticipantFlowStateV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("participant day accumulator response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "participant day accumulator response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException(
          "participant day accumulator response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant day accumulator schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object state = root.get("state");
    if ("INVALID_INPUT".equals(status)) {
      if (state != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException(
            "participant day accumulator failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"ACCUMULATED".equals(status) || diagnostic != null || !(state instanceof Map)) {
      throw new IllegalStateException("participant day accumulator success payload is invalid");
    }
    return parseState((Map<?, ?>) state);
  }

  private static ParticipantFlowStateV1 parseState(Map<?, ?> state) {
    if (!state.keySet().equals(STATE_FIELDS)) {
      throw new IllegalStateException("participant day accumulator state fields are not canonical");
    }
    try {
      return ParticipantFlowStateV1.create(
          MarketSchemaVersions.SCHEMA_VERSION,
          MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
          requireText(state.get("instrumentId"), "instrumentId"),
          requireLong(state.get("dayId"), "dayId"),
          requireLong(state.get("stateVersion"), "stateVersion"),
          requireText(state.get("participantModelVersion"), "participantModelVersion"),
          requireText(state.get("sourceGeneration"), "sourceGeneration"),
          RatePpm.ofUnitInterval(
              requireLong(state.get("retailAttentionPpm"), "retailAttentionPpm")),
          RatePpm.ofPpm(requireLong(state.get("retailSentimentPpm"), "retailSentimentPpm")),
          RatePpm.ofPpm(
              requireLong(state.get("institutionValuationGapPpm"), "institutionValuationGapPpm")),
          RatePpm.ofUnitInterval(
              requireLong(
                  state.get("institutionTargetExposurePpm"), "institutionTargetExposurePpm")),
          RatePpm.ofUnitInterval(
              requireLong(state.get("institutionRebalanceRatePpm"), "institutionRebalanceRatePpm")),
          Quantity.ofUnits(requireLong(state.get("factionBudgetUnits"), "factionBudgetUnits")),
          RatePpm.ofUnitInterval(
              requireLong(state.get("factionStrategicTargetPpm"), "factionStrategicTargetPpm")),
          RateBps.ofMinorUnits(
              requireLong(state.get("factionStrategicPressureBps"), "factionStrategicPressureBps")),
          RatePpm.ofUnitInterval(
              requireLong(state.get("externalSavingsRatePpm"), "externalSavingsRatePpm")),
          RatePpm.ofUnitInterval(
              requireLong(state.get("externalWithdrawalRatePpm"), "externalWithdrawalRatePpm")),
          requireText(state.get("policyHash"), "policyHash"));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "participant day accumulator state violates Java contract", failure);
    }
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("participant day accumulator " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("participant day accumulator " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }
}
