/*
 * 职责：把参与者日初输入编码为 ABI97，并严格重建状态、开盘输入和稳定 tick 身份。
 * 边界：只做原始字段序列化、协议校验和 DTO 映射；不计算衰减、夹紧、版本推进或稳定 ID。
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
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanPortV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 参与者市场日初规划的 Starsector Rust ABI97 端口。 */
public final class StarsectorParticipantMarketDayPlanPortV1
    implements ParticipantMarketDayPlanPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "plan")));
  private static final Set<String> SELECTION_RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "selectedIndices")));
  private static final Set<String> POLICY_RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "policy")));
  private static final Set<String> POLICY_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "canonicalEncodingVersion",
                  "participantPolicyVersion",
                  "modelVersion",
                  "retailSentimentWeightPpm",
                  "institutionRebalanceWeightPpm",
                  "factionActivationWeightPpm",
                  "retailPressureWeightBps",
                  "institutionPressureWeightBps",
                  "factionPressureWeightBps",
                  "pressureCapBps",
                  "baseLiquidityStressPpm",
                  "retailStressWeightPpm",
                  "institutionStressWeightPpm",
                  "factionStressWeightPpm",
                  "stressCapPpm",
                  "institutionRebalanceRateCapPpm",
                  "factionBudgetCapUnits",
                  "externalFlowInfluencePpm",
                  "policyHash")));
  private static final Set<String> PLAN_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "stateVersion",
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
                  "instrumentStateVersion",
                  "priorSummaryHash",
                  "openInputId",
                  "tickInputId",
                  "openRetailActivityDeltaPpm",
                  "openInstitutionActivityDeltaPpm",
                  "openFactionActivityDeltaPpm",
                  "openRetailParticipationPpm",
                  "openInstitutionParticipationPpm",
                  "openFactionParticipationPpm",
                  "openExternalFlowPressureBps",
                  "openAttentionPpm",
                  "openLiquidityStressPpm",
                  "openBorrowSupplyHintUnits")));

  /** 生产单例。 */
  public static final StarsectorParticipantMarketDayPlanPortV1 INSTANCE =
      new StarsectorParticipantMarketDayPlanPortV1(
          SectorBourseNativeBridge::prepareParticipantMarketDayPlan);

  private final UnaryOperator<String> nativeCall;

  StarsectorParticipantMarketDayPlanPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public ParticipantMarketDayPlanV1 plan(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      long sharesOutstandingUnits,
      String instrumentSpecHash,
      long participantPolicyVersion,
      String participantModelVersion,
      String policyHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      Optional<ParticipantMarketContextV1> previousContext,
      Optional<ParticipantEventInputV1> eventInput) {
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash");
    Objects.requireNonNull(participantModelVersion, "participantModelVersion");
    Objects.requireNonNull(policyHash, "policyHash");
    Objects.requireNonNull(marketOpenBaseHash, "marketOpenBaseHash");
    Objects.requireNonNull(previousDaySummaryHash, "previousDaySummaryHash");
    Objects.requireNonNull(previousContext, "previousContext");
    Objects.requireNonNull(eventInput, "eventInput");
    RequestContext context =
        new RequestContext(
            generationId,
            instrumentId,
            dayId,
            seed,
            instrumentSpecHash,
            participantPolicyVersion,
            participantModelVersion,
            policyHash,
            marketOpenBaseHash);
    String request =
        requestJson(
            generationId,
            instrumentId,
            dayId,
            sharesOutstandingUnits,
            previousDaySummaryHash,
            previousContext,
            eventInput);
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant market day plan native call failed", failure);
    }
    return parseResponse(context, response);
  }

  /** {@inheritDoc} */
  @Override
  public List<Integer> selectCurrentSignals(
      long dayId,
      List<PublicMarketSignalV1> previousSignals,
      List<PublicMarketSignalV1> sourceSignals) {
    Objects.requireNonNull(previousSignals, "previousSignals");
    Objects.requireNonNull(sourceSignals, "sourceSignals");
    String request = selectionRequestJson(dayId, previousSignals, sourceSignals);
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant signal selection native call failed", failure);
    }
    List<Integer> indices = parseSelectionResponse(response);
    for (Integer index : indices) {
      if (index.intValue() < 0 || index.intValue() >= sourceSignals.size()) {
        throw new IllegalStateException("participant signal selection index is out of range");
      }
    }
    return Collections.unmodifiableList(new ArrayList<Integer>(indices));
  }

  /** {@inheritDoc} */
  @Override
  public ParticipantFlowPolicyV1 currentDefaultPolicy() {
    String response;
    try {
      response = nativeCall.apply("{}");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant flow policy native call failed", failure);
    }
    return parseDefaultPolicyResponse(response);
  }

  static String requestJson(
      String generationId,
      String instrumentId,
      long dayId,
      long sharesOutstandingUnits,
      Optional<String> previousDaySummaryHash,
      Optional<ParticipantMarketContextV1> previousContext,
      Optional<ParticipantEventInputV1> eventInput) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("generationId", generationId);
    root.put("instrumentId", instrumentId);
    root.put("dayId", Long.valueOf(dayId));
    root.put("sharesOutstandingUnits", Long.valueOf(sharesOutstandingUnits));
    root.put("previousDaySummaryHash", previousDaySummaryHash.orElse(null));
    Map<String, Object> previous = null;
    if (previousContext.isPresent()) {
      ParticipantMarketContextV1 context = previousContext.get();
      ParticipantFlowStateV1 state = context.flowState();
      previous = new LinkedHashMap<String, Object>();
      previous.put("openDayId", Long.valueOf(context.openInput().dayId()));
      previous.put(
          "instrumentStateVersion", Long.valueOf(context.openInput().instrumentStateVersion()));
      previous.put("contextHash", context.contextHash());
      previous.put("stateVersion", Long.valueOf(state.stateVersion()));
      previous.put("retailAttentionPpm", Long.valueOf(state.retailAttentionPpm().ppm()));
      previous.put("retailSentimentPpm", Long.valueOf(state.retailSentimentPpm().ppm()));
      previous.put(
          "institutionValuationGapPpm", Long.valueOf(state.institutionValuationGapPpm().ppm()));
      previous.put(
          "factionStrategicPressureBps",
          Long.valueOf(state.factionStrategicPressureBps().minorUnits()));
    }
    root.put("previousContext", previous);
    Map<String, Object> event = null;
    if (eventInput.isPresent()) {
      ParticipantEventInputV1 value = eventInput.get();
      event = new LinkedHashMap<String, Object>();
      event.put("attentionDeltaPpm", Long.valueOf(value.attentionDeltaPpm().ppm()));
      event.put("pressureDeltaBps", Long.valueOf(value.pressureDeltaBps().minorUnits()));
      event.put("factionActivationPpm", Long.valueOf(value.factionActivationPpm().ppm()));
      event.put("liquidityReductionPpm", Long.valueOf(value.liquidityReductionPpm().ppm()));
    }
    root.put("event", event);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String selectionRequestJson(
      long dayId,
      List<PublicMarketSignalV1> previousSignals,
      List<PublicMarketSignalV1> sourceSignals) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("dayId", Long.valueOf(dayId));
    root.put("previousSignals", encodeSelectionSignals(previousSignals));
    root.put("sourceSignals", encodeSelectionSignals(sourceSignals));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static List<Integer> parseSelectionResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("participant signal selection response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "participant signal selection response is not strict JSON", failure);
    }
    if (!root.keySet().equals(SELECTION_RESPONSE_FIELDS)) {
      throw new IllegalStateException(
          "participant signal selection response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant signal selection schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object indicesValue = root.get("selectedIndices");
    if ("INVALID_INPUT".equals(status)) {
      if (indicesValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException(
            "participant signal selection failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (code.endsWith("-CAPACITY")) {
        throw new IllegalStateException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"SELECTED".equals(status) || diagnostic != null || !(indicesValue instanceof List)) {
      throw new IllegalStateException("participant signal selection success payload is invalid");
    }
    List<Integer> indices = new ArrayList<Integer>();
    int previous = -1;
    for (Object value : (List<?>) indicesValue) {
      if (!(value instanceof Long)) {
        throw new IllegalStateException("participant signal selection index is invalid");
      }
      long raw = ((Long) value).longValue();
      if (raw < 0L || raw > Integer.MAX_VALUE || raw <= previous) {
        throw new IllegalStateException("participant signal selection indices are not canonical");
      }
      previous = (int) raw;
      indices.add(Integer.valueOf(previous));
    }
    return indices;
  }

  static ParticipantFlowPolicyV1 parseDefaultPolicyResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("participant flow policy response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "participant flow policy response is not strict JSON", failure);
    }
    if (!root.keySet().equals(POLICY_RESPONSE_FIELDS)) {
      throw new IllegalStateException("participant flow policy response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant flow policy schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object policyValue = root.get("policy");
    if ("INVALID_INPUT".equals(status)) {
      if (policyValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("participant flow policy failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (code.endsWith("-CAPACITY")) {
        throw new IllegalStateException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"RESOLVED".equals(status) || diagnostic != null || !(policyValue instanceof Map)) {
      throw new IllegalStateException("participant flow policy success payload is invalid");
    }
    return reconstructPolicy((Map<?, ?>) policyValue);
  }

  private static ParticipantFlowPolicyV1 reconstructPolicy(Map<?, ?> policy) {
    if (!policy.keySet().equals(POLICY_FIELDS)) {
      throw new IllegalStateException("participant flow policy fields are not canonical");
    }
    try {
      long schemaVersion = requireLong(policy.get("schemaVersion"), "schemaVersion");
      long canonicalVersion =
          requireLong(policy.get("canonicalEncodingVersion"), "canonicalEncodingVersion");
      if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION
          || canonicalVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
        throw new IllegalStateException("participant flow policy version is unsupported");
      }
      ParticipantFlowPolicyV1 result =
          ParticipantFlowPolicyV1.create(
              (int) schemaVersion,
              (int) canonicalVersion,
              requireLong(policy.get("participantPolicyVersion"), "participantPolicyVersion"),
              requireText(policy.get("modelVersion"), "modelVersion"),
              RatePpm.ofPpm(
                  requireLong(policy.get("retailSentimentWeightPpm"), "retailSentimentWeightPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      policy.get("institutionRebalanceWeightPpm"),
                      "institutionRebalanceWeightPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      policy.get("factionActivationWeightPpm"), "factionActivationWeightPpm")),
              RateBps.ofMinorUnits(
                  requireLong(policy.get("retailPressureWeightBps"), "retailPressureWeightBps")),
              RateBps.ofMinorUnits(
                  requireLong(
                      policy.get("institutionPressureWeightBps"), "institutionPressureWeightBps")),
              RateBps.ofMinorUnits(
                  requireLong(policy.get("factionPressureWeightBps"), "factionPressureWeightBps")),
              RateBps.ofMinorUnits(requireLong(policy.get("pressureCapBps"), "pressureCapBps")),
              RatePpm.ofUnitInterval(
                  requireLong(policy.get("baseLiquidityStressPpm"), "baseLiquidityStressPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(policy.get("retailStressWeightPpm"), "retailStressWeightPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      policy.get("institutionStressWeightPpm"), "institutionStressWeightPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(policy.get("factionStressWeightPpm"), "factionStressWeightPpm")),
              RatePpm.ofUnitInterval(requireLong(policy.get("stressCapPpm"), "stressCapPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      policy.get("institutionRebalanceRateCapPpm"),
                      "institutionRebalanceRateCapPpm")),
              Quantity.ofUnits(
                  requireLong(policy.get("factionBudgetCapUnits"), "factionBudgetCapUnits")),
              RatePpm.ofUnitInterval(
                  requireLong(policy.get("externalFlowInfluencePpm"), "externalFlowInfluencePpm")));
      String returnedHash = requireText(policy.get("policyHash"), "policyHash");
      if (!result.policyHash().equals(returnedHash)) {
        throw new IllegalStateException(
            "participant flow policy hash disagrees with Java contract");
      }
      return result;
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException("participant flow policy violates Java contract", failure);
    }
  }

  private static List<Object> encodeSelectionSignals(List<PublicMarketSignalV1> signals) {
    List<Object> values = new ArrayList<Object>(signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      Objects.requireNonNull(signal, "signal");
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put("kind", signal.kind().name());
      encoded.put("sourceId", signal.sourceId());
      encoded.put("sourceDay", Long.valueOf(signal.sourceDay()));
      encoded.put("marketId", signal.marketId());
      encoded.put("factionId", signal.factionId());
      encoded.put("relatedCommodityId", signal.relatedCommodityId().orElse(null));
      encoded.put("attentionDeltaPpm", Long.valueOf(signal.attentionDeltaPpm().ppm()));
      encoded.put("pressureDeltaBps", Long.valueOf(signal.pressureDeltaBps().minorUnits()));
      encoded.put("factionActivationPpm", Long.valueOf(signal.factionActivationPpm().ppm()));
      encoded.put("liquidityReductionPpm", Long.valueOf(signal.liquidityReductionPpm().ppm()));
      encoded.put("sourceWeightPpm", Long.valueOf(signal.sourceWeightPpm().ppm()));
      encoded.put("capacityLossPpm", optionalPpm(signal.capacityLossPpm()));
      encoded.put("outputLossPpm", optionalPpm(signal.outputLossPpm()));
      encoded.put("routeDisruptionPpm", optionalPpm(signal.routeDisruptionPpm()));
      encoded.put("marketAccessLossPpm", optionalPpm(signal.marketAccessLossPpm()));
      encoded.put("expectedDamageBps", optionalBps(signal.expectedDamageBps()));
      encoded.put("warIntensityPpm", optionalPpm(signal.warIntensityPpm()));
      encoded.put("expiresAfterDays", Long.valueOf(signal.expiresAfterDays()));
      values.add(encoded);
    }
    return values;
  }

  static ParticipantMarketDayPlanV1 parseResponse(RequestContext context, String response) {
    if (response == null) {
      throw new IllegalStateException("participant market day plan response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "participant market day plan response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException(
          "participant market day plan response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("participant market day plan schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object planValue = root.get("plan");
    if ("INVALID_INPUT".equals(status)) {
      if (planValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException(
            "participant market day plan failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      if (code.endsWith("-CAPACITY")) {
        throw new IllegalStateException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(planValue instanceof Map)) {
      throw new IllegalStateException("participant market day plan success payload is invalid");
    }
    return reconstruct(context, (Map<?, ?>) planValue);
  }

  private static ParticipantMarketDayPlanV1 reconstruct(RequestContext context, Map<?, ?> plan) {
    if (!plan.keySet().equals(PLAN_FIELDS)) {
      throw new IllegalStateException("participant market day plan fields are not canonical");
    }
    try {
      ParticipantFlowStateV1 state =
          ParticipantFlowStateV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              context.instrumentId,
              context.dayId,
              requireLong(plan.get("stateVersion"), "stateVersion"),
              context.participantModelVersion,
              context.generationId,
              RatePpm.ofUnitInterval(
                  requireLong(plan.get("retailAttentionPpm"), "retailAttentionPpm")),
              RatePpm.ofPpm(requireLong(plan.get("retailSentimentPpm"), "retailSentimentPpm")),
              RatePpm.ofPpm(
                  requireLong(
                      plan.get("institutionValuationGapPpm"), "institutionValuationGapPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      plan.get("institutionTargetExposurePpm"), "institutionTargetExposurePpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      plan.get("institutionRebalanceRatePpm"), "institutionRebalanceRatePpm")),
              Quantity.ofUnits(requireLong(plan.get("factionBudgetUnits"), "factionBudgetUnits")),
              RatePpm.ofUnitInterval(
                  requireLong(plan.get("factionStrategicTargetPpm"), "factionStrategicTargetPpm")),
              RateBps.ofMinorUnits(
                  requireLong(
                      plan.get("factionStrategicPressureBps"), "factionStrategicPressureBps")),
              RatePpm.ofUnitInterval(
                  requireLong(plan.get("externalSavingsRatePpm"), "externalSavingsRatePpm")),
              RatePpm.ofUnitInterval(
                  requireLong(plan.get("externalWithdrawalRatePpm"), "externalWithdrawalRatePpm")),
              context.policyHash);
      ParticipantOpenInput open =
          ParticipantOpenInput.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              requireText(plan.get("openInputId"), "openInputId"),
              context.instrumentId,
              context.instrumentSpecHash,
              context.dayId,
              context.generationId,
              context.seed,
              context.policyHash,
              context.participantPolicyVersion,
              requireLong(plan.get("instrumentStateVersion"), "instrumentStateVersion"),
              state.stateHash(),
              optionalText(plan.get("priorSummaryHash"), "priorSummaryHash"),
              context.marketOpenBaseHash,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              RatePpm.ofPpm(
                  requireLong(
                      plan.get("openRetailActivityDeltaPpm"), "openRetailActivityDeltaPpm")),
              RatePpm.ofPpm(
                  requireLong(
                      plan.get("openInstitutionActivityDeltaPpm"),
                      "openInstitutionActivityDeltaPpm")),
              RatePpm.ofPpm(
                  requireLong(
                      plan.get("openFactionActivityDeltaPpm"), "openFactionActivityDeltaPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      plan.get("openRetailParticipationPpm"), "openRetailParticipationPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      plan.get("openInstitutionParticipationPpm"),
                      "openInstitutionParticipationPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(
                      plan.get("openFactionParticipationPpm"), "openFactionParticipationPpm")),
              RateBps.ofMinorUnits(
                  requireLong(
                      plan.get("openExternalFlowPressureBps"), "openExternalFlowPressureBps")),
              RatePpm.ofUnitInterval(requireLong(plan.get("openAttentionPpm"), "openAttentionPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(plan.get("openLiquidityStressPpm"), "openLiquidityStressPpm")),
              Quantity.ofUnits(
                  requireLong(plan.get("openBorrowSupplyHintUnits"), "openBorrowSupplyHintUnits")),
              DataQuality.VALID);
      return new ParticipantMarketDayPlanV1(
          state, open, requireText(plan.get("tickInputId"), "tickInputId"));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "participant market day plan violates Java contract", failure);
    }
  }

  private static Optional<String> optionalText(Object value, String label) {
    return value == null ? Optional.<String>empty() : Optional.of(requireText(value, label));
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("participant market day plan " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("participant market day plan " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }

  private static Long optionalPpm(Optional<RatePpm> value) {
    return value.isPresent() ? Long.valueOf(value.get().ppm()) : null;
  }

  private static Long optionalBps(Optional<RateBps> value) {
    return value.isPresent() ? Long.valueOf(value.get().minorUnits()) : null;
  }

  static final class RequestContext {
    private final String generationId;
    private final String instrumentId;
    private final long dayId;
    private final long seed;
    private final String instrumentSpecHash;
    private final long participantPolicyVersion;
    private final String participantModelVersion;
    private final String policyHash;
    private final String marketOpenBaseHash;

    RequestContext(
        String generationId,
        String instrumentId,
        long dayId,
        long seed,
        String instrumentSpecHash,
        long participantPolicyVersion,
        String participantModelVersion,
        String policyHash,
        String marketOpenBaseHash) {
      this.generationId = generationId;
      this.instrumentId = instrumentId;
      this.dayId = dayId;
      this.seed = seed;
      this.instrumentSpecHash = instrumentSpecHash;
      this.participantPolicyVersion = participantPolicyVersion;
      this.participantModelVersion = participantModelVersion;
      this.policyHash = policyHash;
      this.marketOpenBaseHash = marketOpenBaseHash;
    }
  }
}
