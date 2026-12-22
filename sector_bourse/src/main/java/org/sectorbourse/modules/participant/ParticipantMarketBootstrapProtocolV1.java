/*
 * 文件职责：映射参与者市场日初 bootstrap ABI137 请求/响应与 host snapshot 原生上下文对象。
 * 边界与不变量：只做字段映射、严格键集合/类型/既有子 DTO 校验与规范载荷转运；
 * 信号选择、事件解释、策略读取、日计划、流投影、冲突适应、上下文关系及上下文哈希由 Rust 持有。
 * 失败语义：协议损坏、未知/缺失字段、子 DTO 哈希不一致或载荷形态错误立即抛出
 * IllegalStateException；稳定领域诊断映射为对应运行时异常，不返回部分结果。
 * 线程与生命周期：无状态静态入口，每次调用局部构造请求、响应树或原生上下文镜像。
 */
package org.sectorbourse.modules.participant;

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
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantClassV1;
import org.sectorbourse.contracts.participant.ParticipantCoverageV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** ABI137 请求/响应映射器。 */
public final class ParticipantMarketBootstrapProtocolV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields("schemaVersion", "status", "diagnosticCode", "result");
  private static final Set<String> RESULT_FIELDS =
      fields(
          "kind",
          "flowPolicy",
          "plan",
          "event",
          "flowMetrics",
          "conflictState",
          "sourceSignals",
          "stateHash",
          "openInputHash",
          "eventInputHash",
          "coverageHash",
          "observationHash",
          "liquidityInputHash",
          "conflictStateHash",
          "contextHash",
          "contextPayload");
  private static final Set<String> POLICY_FIELDS =
      fields(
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
          "policyHash");
  private static final Set<String> PLAN_FIELDS =
      fields(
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
          "openBorrowSupplyHintUnits");
  private static final Set<String> EVENT_FIELDS =
      fields(
          "eventId",
          "instrumentId",
          "dayId",
          "tick",
          "attentionDeltaPpm",
          "pressureDeltaBps",
          "factionActivationPpm",
          "liquidityReductionPpm");
  private static final Set<String> METRICS_FIELDS =
      fields(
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
          "eventInputCount");
  private static final Set<String> CONFLICT_FIELDS =
      fields(
          "instrumentId",
          "dayId",
          "stateVersion",
          "policyHash",
          "warIntensityPpm",
          "expectedWarRiskBps",
          "warAdaptationPpm",
          "warFatiguePpm",
          "materialDamageSurpriseBps",
          "appliedDamageSourceHashes");
  private static final Set<String> CONTEXT_FIELDS =
      fields(
          "openInput",
          "flowState",
          "flowPolicy",
          "conflictState",
          "sourceSignals",
          "contextHash",
          "canonicalPayload");
  private static final Set<String> CONTEXT_OPEN_FIELDS =
      fields(
          "schemaVersion",
          "inputId",
          "instrumentId",
          "instrumentSpecHash",
          "dayId",
          "generationId",
          "seed",
          "configHash",
          "participantPolicyVersion",
          "instrumentStateVersion",
          "participantStateHash",
          "previousDaySummaryHash",
          "marketOpenBaseSnapshotHash",
          "canonicalEncodingVersion",
          "retailActivityDeltaPpm",
          "institutionActivityDeltaPpm",
          "factionActivityDeltaPpm",
          "retailParticipationPpm",
          "institutionParticipationPpm",
          "factionParticipationPpm",
          "externalFlowPressureBps",
          "attentionPpm",
          "liquidityStressPpm",
          "borrowSupplyHintUnits",
          "dataQuality",
          "inputHash");
  private static final Set<String> CONTEXT_FLOW_STATE_FIELDS =
      fields(
          "schemaVersion",
          "canonicalEncodingVersion",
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
          "lastPolicyHash",
          "stateHash");
  private static final Set<String> CONTEXT_CONFLICT_FIELDS =
      fields(
          "schemaVersion",
          "canonicalEncodingVersion",
          "instrumentId",
          "dayId",
          "stateVersion",
          "policyHash",
          "warIntensityPpm",
          "expectedWarRiskBps",
          "warAdaptationPpm",
          "warFatiguePpm",
          "materialDamageSurpriseBps",
          "appliedDamageSourceHashes",
          "stateHash");
  private static final Set<String> SIGNAL_FIELDS =
      fields(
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
  private static final List<ParticipantClassV1> COVERED_CLASSES =
      Collections.unmodifiableList(
          Arrays.asList(
              ParticipantClassV1.RETAIL,
              ParticipantClassV1.INSTITUTION,
              ParticipantClassV1.FACTION_FUND));

  private ParticipantMarketBootstrapProtocolV1() {}

  /**
   * 把 Rust 已提交快照中的完整参与者上下文 JSON 投影为不可变 Java 只读镜像。
   *
   * <p>上下文关系、规范哈希与载荷 canonicality 均由 Rust 校验；本方法只做字段映射和既有子 DTO 形态校验。
   */
  public static ParticipantMarketContextV1 parseNativeContextObject(Map<String, Object> values) {
    Objects.requireNonNull(values, "values");
    requireExactFields(values, CONTEXT_FIELDS, "participantContext");
    ParticipantOpenInput open =
        parseNativeOpen(requireMap(values.get("openInput"), "participantContext.openInput"));
    ParticipantFlowStateV1 state =
        parseNativeFlowState(requireMap(values.get("flowState"), "participantContext.flowState"));
    ParticipantFlowPolicyV1 policy =
        reconstructPolicy(requireMap(values.get("flowPolicy"), "participantContext.flowPolicy"));
    ConflictAdaptationStateV1 conflict =
        parseNativeConflict(
            requireMap(values.get("conflictState"), "participantContext.conflictState"));
    List<Object> rawSignals =
        requireList(values.get("sourceSignals"), "participantContext.sourceSignals");
    List<PublicMarketSignalV1> signals = new ArrayList<PublicMarketSignalV1>(rawSignals.size());
    for (Object raw : rawSignals) {
      Map<String, Object> signal =
          new LinkedHashMap<String, Object>(requireMap(raw, "participantContext.sourceSignal"));
      if (preciseInt(requireLong(signal.remove("schemaVersion"), "schemaVersion"), "schemaVersion")
              != MarketSchemaVersions.SCHEMA_VERSION
          || preciseInt(
                  requireLong(
                      signal.remove("canonicalEncodingVersion"), "canonicalEncodingVersion"),
                  "canonicalEncodingVersion")
              != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
        throw new IllegalStateException("native participant signal schema is unsupported");
      }
      signals.add(reconstructSignal(signal));
    }
    return ParticipantMarketContextV1.fromRustProjection(
        open,
        state,
        policy,
        conflict,
        signals,
        requireHash(values.get("contextHash"), "participantContext.contextHash"),
        requireText(values.get("canonicalPayload"), "participantContext.canonicalPayload"));
  }

  private static ParticipantOpenInput parseNativeOpen(Map<String, Object> values) {
    requireExactFields(values, CONTEXT_OPEN_FIELDS, "participantContext.openInput");
    ParticipantOpenInput result =
        ParticipantOpenInput.create(
            preciseInt(requireLong(values.get("schemaVersion"), "schemaVersion"), "schemaVersion"),
            requireText(values.get("inputId"), "inputId"),
            requireText(values.get("instrumentId"), "instrumentId"),
            requireText(values.get("instrumentSpecHash"), "instrumentSpecHash"),
            requireLong(values.get("dayId"), "dayId"),
            requireText(values.get("generationId"), "generationId"),
            requireLong(values.get("seed"), "seed"),
            requireText(values.get("configHash"), "configHash"),
            requireLong(values.get("participantPolicyVersion"), "participantPolicyVersion"),
            requireLong(values.get("instrumentStateVersion"), "instrumentStateVersion"),
            requireText(values.get("participantStateHash"), "participantStateHash"),
            optionalText(values.get("previousDaySummaryHash"), "previousDaySummaryHash"),
            requireText(values.get("marketOpenBaseSnapshotHash"), "marketOpenBaseSnapshotHash"),
            preciseInt(
                requireLong(values.get("canonicalEncodingVersion"), "canonicalEncodingVersion"),
                "canonicalEncodingVersion"),
            RatePpm.ofPpm(
                requireLong(values.get("retailActivityDeltaPpm"), "retailActivityDeltaPpm")),
            RatePpm.ofPpm(
                requireLong(
                    values.get("institutionActivityDeltaPpm"), "institutionActivityDeltaPpm")),
            RatePpm.ofPpm(
                requireLong(values.get("factionActivityDeltaPpm"), "factionActivityDeltaPpm")),
            RatePpm.ofUnitInterval(
                requireLong(values.get("retailParticipationPpm"), "retailParticipationPpm")),
            RatePpm.ofUnitInterval(
                requireLong(
                    values.get("institutionParticipationPpm"), "institutionParticipationPpm")),
            RatePpm.ofUnitInterval(
                requireLong(values.get("factionParticipationPpm"), "factionParticipationPpm")),
            RateBps.ofMinorUnits(
                requireLong(values.get("externalFlowPressureBps"), "externalFlowPressureBps")),
            RatePpm.ofUnitInterval(requireLong(values.get("attentionPpm"), "attentionPpm")),
            RatePpm.ofUnitInterval(
                requireLong(values.get("liquidityStressPpm"), "liquidityStressPpm")),
            Quantity.ofUnits(
                requireLong(values.get("borrowSupplyHintUnits"), "borrowSupplyHintUnits")),
            DataQuality.valueOf(requireText(values.get("dataQuality"), "dataQuality")));
    if (!result.inputHash().equals(requireHash(values.get("inputHash"), "inputHash"))) {
      throw new IllegalStateException("native participant open input hash is inconsistent");
    }
    return result;
  }

  private static ParticipantFlowStateV1 parseNativeFlowState(Map<String, Object> values) {
    requireExactFields(values, CONTEXT_FLOW_STATE_FIELDS, "participantContext.flowState");
    ParticipantFlowStateV1 result =
        ParticipantFlowStateV1.create(
            preciseInt(requireLong(values.get("schemaVersion"), "schemaVersion"), "schemaVersion"),
            preciseInt(
                requireLong(values.get("canonicalEncodingVersion"), "canonicalEncodingVersion"),
                "canonicalEncodingVersion"),
            requireText(values.get("instrumentId"), "instrumentId"),
            requireLong(values.get("dayId"), "dayId"),
            requireLong(values.get("stateVersion"), "stateVersion"),
            requireText(values.get("participantModelVersion"), "participantModelVersion"),
            requireText(values.get("sourceGeneration"), "sourceGeneration"),
            RatePpm.ofUnitInterval(
                requireLong(values.get("retailAttentionPpm"), "retailAttentionPpm")),
            RatePpm.ofPpm(requireLong(values.get("retailSentimentPpm"), "retailSentimentPpm")),
            RatePpm.ofPpm(
                requireLong(
                    values.get("institutionValuationGapPpm"), "institutionValuationGapPpm")),
            RatePpm.ofUnitInterval(
                requireLong(
                    values.get("institutionTargetExposurePpm"), "institutionTargetExposurePpm")),
            RatePpm.ofUnitInterval(
                requireLong(
                    values.get("institutionRebalanceRatePpm"), "institutionRebalanceRatePpm")),
            Quantity.ofUnits(requireLong(values.get("factionBudgetUnits"), "factionBudgetUnits")),
            RatePpm.ofUnitInterval(
                requireLong(values.get("factionStrategicTargetPpm"), "factionStrategicTargetPpm")),
            RateBps.ofMinorUnits(
                requireLong(
                    values.get("factionStrategicPressureBps"), "factionStrategicPressureBps")),
            RatePpm.ofUnitInterval(
                requireLong(values.get("externalSavingsRatePpm"), "externalSavingsRatePpm")),
            RatePpm.ofUnitInterval(
                requireLong(values.get("externalWithdrawalRatePpm"), "externalWithdrawalRatePpm")),
            requireText(values.get("lastPolicyHash"), "lastPolicyHash"));
    if (!result.stateHash().equals(requireHash(values.get("stateHash"), "stateHash"))) {
      throw new IllegalStateException("native participant flow state hash is inconsistent");
    }
    return result;
  }

  private static ConflictAdaptationStateV1 parseNativeConflict(Map<String, Object> values) {
    requireExactFields(values, CONTEXT_CONFLICT_FIELDS, "participantContext.conflictState");
    List<Object> rawHashes =
        requireList(values.get("appliedDamageSourceHashes"), "appliedDamageSourceHashes");
    List<String> hashes = new ArrayList<String>(rawHashes.size());
    for (Object raw : rawHashes) {
      hashes.add(requireHash(raw, "damageSourceHash"));
    }
    ConflictAdaptationStateV1 result =
        ConflictAdaptationStateV1.create(
            preciseInt(requireLong(values.get("schemaVersion"), "schemaVersion"), "schemaVersion"),
            preciseInt(
                requireLong(values.get("canonicalEncodingVersion"), "canonicalEncodingVersion"),
                "canonicalEncodingVersion"),
            requireText(values.get("instrumentId"), "instrumentId"),
            requireLong(values.get("dayId"), "dayId"),
            requireLong(values.get("stateVersion"), "stateVersion"),
            requireHash(values.get("policyHash"), "policyHash"),
            RatePpm.ofUnitInterval(requireLong(values.get("warIntensityPpm"), "warIntensityPpm")),
            RateBps.ofMinorUnits(
                requireLong(values.get("expectedWarRiskBps"), "expectedWarRiskBps")),
            RatePpm.ofUnitInterval(requireLong(values.get("warAdaptationPpm"), "warAdaptationPpm")),
            RatePpm.ofUnitInterval(requireLong(values.get("warFatiguePpm"), "warFatiguePpm")),
            RateBps.ofMinorUnits(
                requireLong(values.get("materialDamageSurpriseBps"), "materialDamageSurpriseBps")),
            hashes);
    if (!result.stateHash().equals(requireHash(values.get("stateHash"), "stateHash"))) {
      throw new IllegalStateException("native conflict state hash is inconsistent");
    }
    return result;
  }

  private static int preciseInt(long value, String label) {
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside the int range");
    }
    return (int) value;
  }

  static String requestJson(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      long sharesOutstandingUnits,
      long syntheticActivityUnits,
      String instrumentSpecHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      String previousLiquiditySnapshotHash,
      Optional<PublicMarketSignalBatchV1> signalBatch,
      Optional<ParticipantMarketContextV1> previousContext) {
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash");
    Objects.requireNonNull(marketOpenBaseHash, "marketOpenBaseHash");
    Objects.requireNonNull(previousDaySummaryHash, "previousDaySummaryHash");
    Objects.requireNonNull(previousLiquiditySnapshotHash, "previousLiquiditySnapshotHash");
    Objects.requireNonNull(signalBatch, "signalBatch");
    Objects.requireNonNull(previousContext, "previousContext");
    StringBuilder out = new StringBuilder(4096);
    out.append("{\"generationId\":");
    appendString(out, generationId);
    out.append(",\"instrumentId\":");
    appendString(out, instrumentId);
    out.append(",\"dayId\":")
        .append(dayId)
        .append(",\"seed\":")
        .append(seed)
        .append(",\"sharesOutstandingUnits\":")
        .append(sharesOutstandingUnits)
        .append(",\"syntheticActivityUnits\":")
        .append(syntheticActivityUnits)
        .append(",\"instrumentSpecHash\":");
    appendString(out, instrumentSpecHash);
    out.append(",\"marketOpenBaseHash\":");
    appendString(out, marketOpenBaseHash);
    out.append(",\"previousDaySummaryHash\":");
    appendOptionalString(out, previousDaySummaryHash);
    out.append(",\"previousLiquiditySnapshotHash\":");
    appendString(out, previousLiquiditySnapshotHash);
    out.append(",\"signalBatch\":");
    if (signalBatch.isPresent()) {
      appendSignalBatch(out, signalBatch.get());
    } else {
      out.append("null");
    }
    out.append(",\"previousContextPayload\":");
    if (previousContext.isPresent()) {
      appendString(out, previousContext.get().canonicalPayload());
    } else {
      out.append("null");
    }
    return out.append('}').toString();
  }

  static RequestContext requestContext(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      String instrumentSpecHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      String previousLiquiditySnapshotHash,
      Optional<PublicMarketSignalBatchV1> signalBatch,
      Optional<ParticipantMarketContextV1> previousContext) {
    Objects.requireNonNull(previousDaySummaryHash, "previousDaySummaryHash");
    Objects.requireNonNull(signalBatch, "signalBatch");
    Objects.requireNonNull(previousContext, "previousContext");
    String expectedPriorSummaryHash =
        previousDaySummaryHash.orElse(
            previousContext.isPresent() ? previousContext.get().contextHash() : null);
    List<String> expectedSourceSignalHashes = new ArrayList<String>();
    if (signalBatch.isPresent()) {
      for (PublicMarketSignalV1 signal : signalBatch.get().signals()) {
        expectedSourceSignalHashes.add(signal.sourceHash());
      }
    }
    return new RequestContext(
        generationId,
        instrumentId,
        dayId,
        seed,
        instrumentSpecHash,
        marketOpenBaseHash,
        previousLiquiditySnapshotHash,
        expectedPriorSummaryHash,
        Collections.unmodifiableList(expectedSourceSignalHashes));
  }

  static ParticipantMarketBootstrapServiceV1.ResultV1 parseResponse(
      RequestContext context, String response) {
    if (response == null) {
      throw new IllegalStateException("participant bootstrap response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictResponseJsonParser.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("participant bootstrap response is not strict JSON", failure);
    }
    requireExactFields(root, RESPONSE_FIELDS, "response");
    if (requireLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("participant bootstrap schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object result = root.get("result");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()
          || result != null) {
        throw new IllegalStateException("participant bootstrap failure payload is inconsistent");
      }
      throw domainFailure((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(result instanceof Map)) {
      throw new IllegalStateException("participant bootstrap success payload is inconsistent");
    }
    Map<String, Object> values = requireMap(result, "result");
    requireExactFields(values, RESULT_FIELDS, "result");
    if (!"PARTICIPANT_MARKET_BOOTSTRAP".equals(values.get("kind"))) {
      throw new IllegalStateException("participant bootstrap result kind is inconsistent");
    }
    try {
      return reconstruct(context, values);
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "participant bootstrap projection violates Java contract", failure);
    }
  }

  private static ParticipantMarketBootstrapServiceV1.ResultV1 reconstruct(
      RequestContext context, Map<String, Object> values) {
    ParticipantFlowPolicyV1 policy =
        reconstructPolicy(requireMap(values.get("flowPolicy"), "flowPolicy"));
    Map<String, Object> plan = requireMap(values.get("plan"), "plan");
    requireExactFields(plan, PLAN_FIELDS, "plan");
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            context.instrumentId,
            context.dayId,
            requireLong(plan.get("stateVersion"), "stateVersion"),
            policy.modelVersion(),
            context.generationId,
            RatePpm.ofUnitInterval(
                requireLong(plan.get("retailAttentionPpm"), "retailAttentionPpm")),
            RatePpm.ofPpm(requireLong(plan.get("retailSentimentPpm"), "retailSentimentPpm")),
            RatePpm.ofPpm(
                requireLong(plan.get("institutionValuationGapPpm"), "institutionValuationGapPpm")),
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
            policy.policyHash());
    String stateHash = requireHash(values.get("stateHash"), "stateHash");
    if (!stateHash.equals(state.stateHash())) {
      throw new IllegalStateException("participant state hash disagrees with reconstructed DTO");
    }
    Optional<String> priorSummaryHash =
        optionalText(plan.get("priorSummaryHash"), "priorSummaryHash");
    if (!priorSummaryHash.equals(Optional.ofNullable(context.expectedPriorSummaryHash))) {
      throw new IllegalStateException(
          "participant prior summary hash disagrees with request context");
    }

    ParticipantOpenInput open =
        ParticipantOpenInput.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            requireText(plan.get("openInputId"), "openInputId"),
            context.instrumentId,
            context.instrumentSpecHash,
            context.dayId,
            context.generationId,
            context.seed,
            policy.policyHash(),
            policy.participantPolicyVersion(),
            requireLong(plan.get("instrumentStateVersion"), "instrumentStateVersion"),
            state.stateHash(),
            priorSummaryHash,
            context.marketOpenBaseHash,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            RatePpm.ofPpm(
                requireLong(plan.get("openRetailActivityDeltaPpm"), "openRetailActivityDeltaPpm")),
            RatePpm.ofPpm(
                requireLong(
                    plan.get("openInstitutionActivityDeltaPpm"),
                    "openInstitutionActivityDeltaPpm")),
            RatePpm.ofPpm(
                requireLong(
                    plan.get("openFactionActivityDeltaPpm"), "openFactionActivityDeltaPpm")),
            RatePpm.ofUnitInterval(
                requireLong(plan.get("openRetailParticipationPpm"), "openRetailParticipationPpm")),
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
    String openInputHash = requireHash(values.get("openInputHash"), "openInputHash");
    if (!openInputHash.equals(open.inputHash())) {
      throw new IllegalStateException(
          "participant open-input hash disagrees with reconstructed DTO");
    }

    Object rawEvent = values.get("event");
    ParticipantEventInputV1 event = null;
    String eventInputHash = nullableHash(values.get("eventInputHash"), "eventInputHash");
    if (rawEvent != null) {
      Map<String, Object> eventValues = requireMap(rawEvent, "event");
      requireExactFields(eventValues, EVENT_FIELDS, "event");
      event =
          ParticipantEventInputV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              requireText(eventValues.get("eventId"), "eventId"),
              requireText(eventValues.get("instrumentId"), "instrumentId"),
              requireLong(eventValues.get("dayId"), "dayId"),
              requireLong(eventValues.get("tick"), "tick"),
              RatePpm.ofPpm(requireLong(eventValues.get("attentionDeltaPpm"), "attentionDeltaPpm")),
              RateBps.ofMinorUnits(
                  requireLong(eventValues.get("pressureDeltaBps"), "pressureDeltaBps")),
              RatePpm.ofUnitInterval(
                  requireLong(eventValues.get("factionActivationPpm"), "factionActivationPpm")),
              RatePpm.ofUnitInterval(
                  requireLong(eventValues.get("liquidityReductionPpm"), "liquidityReductionPpm")));
    }
    if ((event == null) != (eventInputHash == null)
        || event != null && !event.inputHash().equals(eventInputHash)) {
      throw new IllegalStateException("participant event hash/presence is inconsistent");
    }
    if (event != null
        && (!event.instrumentId().equals(context.instrumentId)
            || event.dayId() != context.dayId
            || event.tick() != 0L)) {
      throw new IllegalStateException("participant event identity is inconsistent");
    }

    Map<String, Object> metrics = requireMap(values.get("flowMetrics"), "flowMetrics");
    requireExactFields(metrics, METRICS_FIELDS, "flowMetrics");
    long eventCount = requireLong(metrics.get("eventInputCount"), "eventInputCount");
    if (eventCount < 0L || eventCount > 1L || eventCount != (event == null ? 0L : 1L)) {
      throw new IllegalStateException("participant event count is inconsistent");
    }
    ParticipantCoverageV1 coverage =
        ParticipantCoverageV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            requireText(metrics.get("coverageId"), "coverageId"),
            context.instrumentId,
            context.dayId,
            0L,
            context.generationId,
            COVERED_CLASSES,
            (int) eventCount,
            DataQuality.VALID);
    String coverageHash = requireHash(values.get("coverageHash"), "coverageHash");
    if (!coverageHash.equals(coverage.coverageHash())) {
      throw new IllegalStateException("participant coverage hash disagrees with reconstructed DTO");
    }
    ParticipantTickObservationV1 observation =
        ParticipantTickObservationV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            context.instrumentId,
            context.dayId,
            0L,
            context.generationId,
            RatePpm.ofPpm(requireLong(metrics.get("retailFlowPpm"), "retailFlowPpm")),
            RatePpm.ofPpm(requireLong(metrics.get("institutionFlowPpm"), "institutionFlowPpm")),
            RatePpm.ofPpm(requireLong(metrics.get("factionFlowPpm"), "factionFlowPpm")),
            RatePpm.ofUnitInterval(
                requireLong(metrics.get("retailParticipationPpm"), "retailParticipationPpm")),
            RatePpm.ofUnitInterval(
                requireLong(
                    metrics.get("institutionParticipationPpm"), "institutionParticipationPpm")),
            RatePpm.ofUnitInterval(
                requireLong(metrics.get("factionParticipationPpm"), "factionParticipationPpm")),
            open.borrowSupplyHintUnits(),
            RateBps.ofMinorUnits(requireLong(metrics.get("flowPressureBps"), "flowPressureBps")),
            RatePpm.ofUnitInterval(requireLong(metrics.get("attentionPpm"), "attentionPpm")),
            RatePpm.ofUnitInterval(
                requireLong(metrics.get("liquidityStressPpm"), "liquidityStressPpm")),
            DataQuality.VALID,
            coverage.coverageHash());
    String observationHash = requireHash(values.get("observationHash"), "observationHash");
    if (!observationHash.equals(observation.observationHash())) {
      throw new IllegalStateException(
          "participant observation hash disagrees with reconstructed DTO");
    }
    ParticipantLiquidityInput liquidity =
        ParticipantLiquidityInput.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            requireText(plan.get("tickInputId"), "tickInputId"),
            open.inputId(),
            open.inputHash(),
            context.instrumentId,
            context.dayId,
            0L,
            context.generationId,
            context.seed,
            open.configHash(),
            policy.participantPolicyVersion(),
            open.instrumentStateVersion(),
            state.stateHash(),
            context.marketOpenBaseHash,
            context.previousLiquiditySnapshotHash,
            context.marketOpenBaseHash,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            observation.retailFlowPpm(),
            observation.institutionFlowPpm(),
            observation.factionFlowPpm(),
            observation.retailParticipationPpm(),
            observation.institutionParticipationPpm(),
            observation.factionParticipationPpm(),
            observation.borrowSupplyHintUnits(),
            observation.flowPressureBps(),
            observation.attentionPpm(),
            observation.liquidityStressPpm(),
            observation.dataQuality());
    String liquidityInputHash = requireHash(values.get("liquidityInputHash"), "liquidityInputHash");
    if (!liquidityInputHash.equals(liquidity.inputHash())) {
      throw new IllegalStateException(
          "participant liquidity-input hash disagrees with reconstructed DTO");
    }
    ParticipantFlowProjectionV1 projection =
        ParticipantFlowProjectionV1.create(observation, coverage, liquidity);

    ConflictAdaptationStateV1 conflict =
        reconstructConflict(requireMap(values.get("conflictState"), "conflictState"));
    String conflictStateHash = requireHash(values.get("conflictStateHash"), "conflictStateHash");
    if (!conflictStateHash.equals(conflict.stateHash())) {
      throw new IllegalStateException("participant conflict-state hash is inconsistent");
    }
    List<Object> rawSignals = requireList(values.get("sourceSignals"), "sourceSignals");
    List<PublicMarketSignalV1> sourceSignals = new ArrayList<PublicMarketSignalV1>();
    String previousSourceHash = null;
    for (Object raw : rawSignals) {
      PublicMarketSignalV1 signal = reconstructSignal(requireMap(raw, "sourceSignal"));
      if (previousSourceHash != null && previousSourceHash.compareTo(signal.sourceHash()) >= 0) {
        throw new IllegalStateException("participant source signals are not sorted and unique");
      }
      previousSourceHash = signal.sourceHash();
      sourceSignals.add(signal);
    }
    if (!sourceSignalsHashes(sourceSignals).equals(context.expectedSourceSignalHashes)) {
      throw new IllegalStateException(
          "participant source signals disagree with request signal batch");
    }
    String contextHash = requireHash(values.get("contextHash"), "contextHash");
    String contextPayload = requireText(values.get("contextPayload"), "contextPayload");
    if (!contextPayload.startsWith("SXB-PMC-1:")) {
      throw new IllegalStateException("participant context payload prefix is inconsistent");
    }
    ParticipantMarketContextV1 participantContext =
        ParticipantMarketContextV1.fromRustProjection(
            open, state, policy, conflict, sourceSignals, contextHash, contextPayload);
    return new ParticipantMarketBootstrapServiceV1.ResultV1(
        open, state, policy, event, projection, participantContext);
  }

  private static ParticipantFlowPolicyV1 reconstructPolicy(Map<String, Object> policy) {
    requireExactFields(policy, POLICY_FIELDS, "flowPolicy");
    long schema = requireLong(policy.get("schemaVersion"), "schemaVersion");
    long canonical =
        requireLong(policy.get("canonicalEncodingVersion"), "canonicalEncodingVersion");
    if (schema != MarketSchemaVersions.SCHEMA_VERSION
        || canonical != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalStateException("participant flow policy version is unsupported");
    }
    ParticipantFlowPolicyV1 result =
        ParticipantFlowPolicyV1.create(
            (int) schema,
            (int) canonical,
            requireLong(policy.get("participantPolicyVersion"), "participantPolicyVersion"),
            requireText(policy.get("modelVersion"), "modelVersion"),
            RatePpm.ofPpm(
                requireLong(policy.get("retailSentimentWeightPpm"), "retailSentimentWeightPpm")),
            RatePpm.ofUnitInterval(
                requireLong(
                    policy.get("institutionRebalanceWeightPpm"), "institutionRebalanceWeightPpm")),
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
    if (!result.policyHash().equals(requireHash(policy.get("policyHash"), "policyHash"))) {
      throw new IllegalStateException("participant flow policy hash is inconsistent");
    }
    return result;
  }

  private static ConflictAdaptationStateV1 reconstructConflict(Map<String, Object> state) {
    requireExactFields(state, CONFLICT_FIELDS, "conflictState");
    List<Object> rawHashes =
        requireList(state.get("appliedDamageSourceHashes"), "appliedDamageSourceHashes");
    List<String> hashes = new ArrayList<String>(rawHashes.size());
    for (Object raw : rawHashes) {
      hashes.add(requireHash(raw, "damageSourceHash"));
    }
    return ConflictAdaptationStateV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        requireText(state.get("instrumentId"), "instrumentId"),
        requireLong(state.get("dayId"), "dayId"),
        requireLong(state.get("stateVersion"), "stateVersion"),
        requireHash(state.get("policyHash"), "policyHash"),
        RatePpm.ofUnitInterval(requireLong(state.get("warIntensityPpm"), "warIntensityPpm")),
        RateBps.ofMinorUnits(requireLong(state.get("expectedWarRiskBps"), "expectedWarRiskBps")),
        RatePpm.ofUnitInterval(requireLong(state.get("warAdaptationPpm"), "warAdaptationPpm")),
        RatePpm.ofUnitInterval(requireLong(state.get("warFatiguePpm"), "warFatiguePpm")),
        RateBps.ofMinorUnits(
            requireLong(state.get("materialDamageSurpriseBps"), "materialDamageSurpriseBps")),
        hashes);
  }

  private static PublicMarketSignalV1 reconstructSignal(Map<String, Object> signal) {
    requireExactFields(signal, SIGNAL_FIELDS, "sourceSignal");
    PublicMarketSignalKindV1 kind;
    try {
      kind = PublicMarketSignalKindV1.valueOf(requireText(signal.get("kind"), "kind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("participant source signal kind is unsupported", failure);
    }
    long expires = requireLong(signal.get("expiresAfterDays"), "expiresAfterDays");
    if (expires < Integer.MIN_VALUE || expires > Integer.MAX_VALUE) {
      throw new IllegalStateException("participant signal expiry is outside int range");
    }
    PublicMarketSignalV1 result =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            kind,
            requireText(signal.get("sourceId"), "sourceId"),
            requireLong(signal.get("sourceDay"), "sourceDay"),
            requireText(signal.get("marketId"), "marketId"),
            requireText(signal.get("factionId"), "factionId"),
            optionalText(signal.get("relatedCommodityId"), "relatedCommodityId"),
            RatePpm.ofPpm(requireLong(signal.get("attentionDeltaPpm"), "attentionDeltaPpm")),
            RateBps.ofMinorUnits(requireLong(signal.get("pressureDeltaBps"), "pressureDeltaBps")),
            RatePpm.ofUnitInterval(
                requireLong(signal.get("factionActivationPpm"), "factionActivationPpm")),
            RatePpm.ofUnitInterval(
                requireLong(signal.get("liquidityReductionPpm"), "liquidityReductionPpm")),
            RatePpm.ofUnitInterval(requireLong(signal.get("sourceWeightPpm"), "sourceWeightPpm")),
            optionalPpm(signal.get("capacityLossPpm"), "capacityLossPpm"),
            optionalPpm(signal.get("outputLossPpm"), "outputLossPpm"),
            optionalPpm(signal.get("routeDisruptionPpm"), "routeDisruptionPpm"),
            optionalPpm(signal.get("marketAccessLossPpm"), "marketAccessLossPpm"),
            optionalBps(signal.get("expectedDamageBps"), "expectedDamageBps"),
            optionalPpm(signal.get("warIntensityPpm"), "warIntensityPpm"),
            (int) expires);
    if (!result.sourceHash().equals(requireHash(signal.get("sourceHash"), "sourceHash"))) {
      throw new IllegalStateException("participant source signal hash is inconsistent");
    }
    return result;
  }

  private static void appendSignalBatch(StringBuilder out, PublicMarketSignalBatchV1 batch) {
    out.append("{\"instrumentId\":");
    appendString(out, batch.instrumentId());
    out.append(",\"batchHash\":");
    appendString(out, batch.batchHash());
    out.append(",\"signals\":");
    appendSignals(out, batch.signals());
    out.append('}');
  }

  private static void appendSignals(StringBuilder out, List<PublicMarketSignalV1> signals) {
    out.append('[');
    for (int index = 0; index < signals.size(); index++) {
      if (index > 0) {
        out.append(',');
      }
      appendSignal(out, signals.get(index));
    }
    out.append(']');
  }

  private static void appendSignal(StringBuilder out, PublicMarketSignalV1 signal) {
    out.append("{\"kind\":");
    appendString(out, signal.kind().name());
    out.append(",\"sourceId\":");
    appendString(out, signal.sourceId());
    out.append(",\"sourceDay\":").append(signal.sourceDay()).append(",\"marketId\":");
    appendString(out, signal.marketId());
    out.append(",\"factionId\":");
    appendString(out, signal.factionId());
    out.append(",\"relatedCommodityId\":");
    appendOptionalString(out, signal.relatedCommodityId());
    out.append(",\"attentionDeltaPpm\":")
        .append(signal.attentionDeltaPpm().ppm())
        .append(",\"pressureDeltaBps\":")
        .append(signal.pressureDeltaBps().minorUnits())
        .append(",\"factionActivationPpm\":")
        .append(signal.factionActivationPpm().ppm())
        .append(",\"liquidityReductionPpm\":")
        .append(signal.liquidityReductionPpm().ppm())
        .append(",\"sourceWeightPpm\":")
        .append(signal.sourceWeightPpm().ppm())
        .append(",\"capacityLossPpm\":");
    appendOptionalPpm(out, signal.capacityLossPpm());
    out.append(",\"outputLossPpm\":");
    appendOptionalPpm(out, signal.outputLossPpm());
    out.append(",\"routeDisruptionPpm\":");
    appendOptionalPpm(out, signal.routeDisruptionPpm());
    out.append(",\"marketAccessLossPpm\":");
    appendOptionalPpm(out, signal.marketAccessLossPpm());
    out.append(",\"expectedDamageBps\":");
    appendOptionalBps(out, signal.expectedDamageBps());
    out.append(",\"warIntensityPpm\":");
    appendOptionalPpm(out, signal.warIntensityPpm());
    out.append(",\"expiresAfterDays\":")
        .append(signal.expiresAfterDays())
        .append(",\"sourceHash\":");
    appendString(out, signal.sourceHash());
    out.append('}');
  }

  private static void appendOptionalPpm(StringBuilder out, Optional<RatePpm> value) {
    if (value.isPresent()) {
      out.append(value.get().ppm());
    } else {
      out.append("null");
    }
  }

  private static void appendOptionalBps(StringBuilder out, Optional<RateBps> value) {
    if (value.isPresent()) {
      out.append(value.get().minorUnits());
    } else {
      out.append("null");
    }
  }

  private static void appendStringArray(StringBuilder out, List<String> values) {
    out.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        out.append(',');
      }
      appendString(out, values.get(index));
    }
    out.append(']');
  }

  private static void appendOptionalString(StringBuilder out, Optional<String> value) {
    if (value.isPresent()) {
      appendString(out, value.get());
    } else {
      out.append("null");
    }
  }

  private static void appendString(StringBuilder out, String value) {
    Objects.requireNonNull(value, "JSON string");
    out.append('"');
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      switch (current) {
        case '"':
          out.append("\\\"");
          break;
        case '\\':
          out.append("\\\\");
          break;
        case '\b':
          out.append("\\b");
          break;
        case '\f':
          out.append("\\f");
          break;
        case '\n':
          out.append("\\n");
          break;
        case '\r':
          out.append("\\r");
          break;
        case '\t':
          out.append("\\t");
          break;
        default:
          if (current < 0x20) {
            out.append(String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(current)));
          } else {
            out.append(current);
          }
      }
    }
    out.append('"');
  }

  private static Optional<String> optionalText(Object raw, String label) {
    return raw == null ? Optional.<String>empty() : Optional.of(requireText(raw, label));
  }

  private static Optional<RatePpm> optionalPpm(Object raw, String label) {
    return raw == null
        ? Optional.<RatePpm>empty()
        : Optional.of(RatePpm.ofUnitInterval(requireLong(raw, label)));
  }

  private static Optional<RateBps> optionalBps(Object raw, String label) {
    return raw == null
        ? Optional.<RateBps>empty()
        : Optional.of(RateBps.ofMinorUnits(requireLong(raw, label)));
  }

  private static Map<String, Object> requireMap(Object raw, String label) {
    if (!(raw instanceof Map)) {
      throw new IllegalStateException(label + " must be an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) raw;
    return map;
  }

  private static List<Object> requireList(Object raw, String label) {
    if (!(raw instanceof List)) {
      throw new IllegalStateException(label + " must be an array");
    }
    @SuppressWarnings("unchecked")
    List<Object> list = (List<Object>) raw;
    return list;
  }

  private static void requireExactFields(
      Map<String, Object> values, Set<String> expected, String label) {
    if (!values.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static long requireLong(Object raw, String label) {
    if (!(raw instanceof Long)) {
      throw new IllegalStateException(label + " must be an integer");
    }
    return ((Long) raw).longValue();
  }

  private static String requireText(Object raw, String label) {
    if (!(raw instanceof String) || ((String) raw).trim().isEmpty()) {
      throw new IllegalStateException(label + " must be non-empty text");
    }
    return (String) raw;
  }

  private static String requireHash(Object raw, String label) {
    String value = requireText(raw, label);
    if (value.length() != 64) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (!(current >= '0' && current <= '9') && !(current >= 'a' && current <= 'f')) {
        throw new IllegalStateException(label + " must be a lower-case SHA-256 value");
      }
    }
    return value;
  }

  private static String nullableHash(Object raw, String label) {
    return raw == null ? null : requireHash(raw, label);
  }

  private static List<String> sourceSignalsHashes(List<PublicMarketSignalV1> signals) {
    List<String> hashes = new ArrayList<String>(signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      hashes.add(signal.sourceHash());
    }
    return Collections.unmodifiableList(hashes);
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  /**
   * 有界严格 JSON 响应解析器，拒绝重复键、浮点数、非法转义、控制字符和超深嵌套。
   *
   * <p>解析只产生 {@code Map<String,Object>}、{@code List<Object>}、{@code String}、 {@code Long}、{@code
   * Boolean} 或 {@code null}，供上方固定字段集合和响应契约逐层核对。
   */
  private static final class StrictResponseJsonParser {
    private static final int MAX_DEPTH = 64;

    private final String source;
    private int index;
    private int depth;

    private StrictResponseJsonParser(String source) {
      this.source = source;
    }

    static Map<String, Object> parseObject(String source) {
      if (source == null) {
        throw new NullPointerException("source");
      }
      StrictResponseJsonParser parser = new StrictResponseJsonParser(source);
      Object value = parser.parseValue();
      parser.skipWhitespace();
      if (!parser.atEnd()) {
        throw parser.failure("trailing content");
      }
      if (!(value instanceof Map)) {
        throw parser.failure("response must be a JSON object");
      }
      return asStringMap(value);
    }

    private Object parseValue() {
      skipWhitespace();
      if (atEnd()) {
        throw failure("expected value");
      }
      char current = source.charAt(index);
      if (current == '{') {
        return parseObjectValue();
      }
      if (current == '[') {
        return parseArrayValue();
      }
      if (current == '"') {
        return parseStringValue();
      }
      if (current == 't') {
        parseLiteral("true");
        return Boolean.TRUE;
      }
      if (current == 'f') {
        parseLiteral("false");
        return Boolean.FALSE;
      }
      if (current == 'n') {
        parseLiteral("null");
        return null;
      }
      if (current == '-' || isAsciiDigit(current)) {
        return Long.valueOf(parseInteger());
      }
      throw failure("unsupported value");
    }

    private Map<String, Object> parseObjectValue() {
      enterDepth();
      expect('{');
      LinkedHashMap<String, Object> result = new LinkedHashMap<String, Object>();
      skipWhitespace();
      if (consume('}')) {
        depth--;
        return result;
      }
      while (true) {
        skipWhitespace();
        if (atEnd() || source.charAt(index) != '"') {
          throw failure("expected object key");
        }
        String key = parseStringValue();
        if (result.containsKey(key)) {
          throw failure("duplicate object key: " + key);
        }
        skipWhitespace();
        expect(':');
        result.put(key, parseValue());
        skipWhitespace();
        if (consume('}')) {
          depth--;
          return result;
        }
        expect(',');
      }
    }

    private List<Object> parseArrayValue() {
      enterDepth();
      expect('[');
      List<Object> result = new ArrayList<Object>();
      skipWhitespace();
      if (consume(']')) {
        depth--;
        return result;
      }
      while (true) {
        result.add(parseValue());
        skipWhitespace();
        if (consume(']')) {
          depth--;
          return result;
        }
        expect(',');
      }
    }

    private void enterDepth() {
      depth++;
      if (depth > MAX_DEPTH) {
        throw failure("maximum JSON nesting depth exceeded");
      }
    }

    private String parseStringValue() {
      expect('"');
      StringBuilder result = new StringBuilder();
      while (!atEnd()) {
        char current = source.charAt(index++);
        if (current == '"') {
          return result.toString();
        }
        if (current == '\\') {
          result.append(parseEscapeValue());
        } else {
          if (current < 0x20) {
            throw failure("unescaped control character in string");
          }
          if (Character.isHighSurrogate(current)) {
            if (atEnd() || !Character.isLowSurrogate(source.charAt(index))) {
              throw failure("unpaired high surrogate in string");
            }
            result.append(current);
            result.append(source.charAt(index++));
            continue;
          }
          if (Character.isLowSurrogate(current)) {
            throw failure("unpaired low surrogate in string");
          }
          result.append(current);
        }
      }
      throw failure("unterminated string");
    }

    private String parseEscapeValue() {
      if (atEnd()) {
        throw failure("unterminated escape");
      }
      char escaped = source.charAt(index++);
      switch (escaped) {
        case '"':
          return "\"";
        case '\\':
          return "\\";
        case '/':
          return "/";
        case 'b':
          return "\b";
        case 'f':
          return "\f";
        case 'n':
          return "\n";
        case 'r':
          return "\r";
        case 't':
          return "\t";
        case 'u':
          return parseUnicodeEscape();
        default:
          throw failure("invalid string escape");
      }
    }

    private String parseUnicodeEscape() {
      char first = parseUnicodeCodeUnit();
      if (Character.isHighSurrogate(first)) {
        if (index + 1 >= source.length()
            || source.charAt(index) != '\\'
            || source.charAt(index + 1) != 'u') {
          throw failure("high surrogate must be followed by a unicode low surrogate");
        }
        index += 2;
        char second = parseUnicodeCodeUnit();
        if (!Character.isLowSurrogate(second)) {
          throw failure("high surrogate must be followed by a unicode low surrogate");
        }
        return new String(new char[] {first, second});
      }
      if (Character.isLowSurrogate(first)) {
        throw failure("unpaired low surrogate in unicode escape");
      }
      return String.valueOf(first);
    }

    private char parseUnicodeCodeUnit() {
      if (index + 4 > source.length()) {
        throw failure("truncated unicode escape");
      }
      int value = 0;
      for (int digit = 0; digit < 4; digit++) {
        int hex = asciiHexValue(source.charAt(index++));
        if (hex < 0) {
          throw failure("invalid unicode escape");
        }
        value = (value << 4) | hex;
      }
      return (char) value;
    }

    private long parseInteger() {
      int start = index;
      if (source.charAt(index) == '-') {
        index++;
        if (atEnd()) {
          throw failure("truncated integer");
        }
      }
      if (source.charAt(index) == '0') {
        index++;
        if (!atEnd() && isAsciiDigit(source.charAt(index))) {
          throw failure("leading zero in integer");
        }
      } else {
        if (source.charAt(index) < '1' || source.charAt(index) > '9') {
          throw failure("invalid integer");
        }
        while (!atEnd() && isAsciiDigit(source.charAt(index))) {
          index++;
        }
      }
      if (!atEnd()
          && (source.charAt(index) == '.'
              || source.charAt(index) == 'e'
              || source.charAt(index) == 'E')) {
        throw failure("response requires integer numbers");
      }
      try {
        return Long.parseLong(source.substring(start, index));
      } catch (NumberFormatException exception) {
        throw failure("integer is outside long range");
      }
    }

    private void parseLiteral(String literal) {
      if (!source.startsWith(literal, index)) {
        throw failure("expected " + literal);
      }
      index += literal.length();
    }

    private void expect(char expected) {
      skipWhitespace();
      if (atEnd() || source.charAt(index) != expected) {
        throw failure("expected '" + expected + "'");
      }
      index++;
    }

    private boolean consume(char expected) {
      if (!atEnd() && source.charAt(index) == expected) {
        index++;
        return true;
      }
      return false;
    }

    private void skipWhitespace() {
      while (!atEnd()) {
        char current = source.charAt(index);
        if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
          break;
        }
        index++;
      }
    }

    private boolean atEnd() {
      return index >= source.length();
    }

    private IllegalArgumentException failure(String message) {
      return new IllegalArgumentException(message + " at JSON index " + index);
    }

    private static boolean isAsciiDigit(char value) {
      return value >= '0' && value <= '9';
    }

    private static int asciiHexValue(char value) {
      if (value >= '0' && value <= '9') {
        return value - '0';
      }
      if (value >= 'a' && value <= 'f') {
        return value - 'a' + 10;
      }
      if (value >= 'A' && value <= 'F') {
        return value - 'A' + 10;
      }
      return -1;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringMap(Object value) {
      return (Map<String, Object>) value;
    }
  }

  private static RuntimeException domainFailure(String diagnosticCode) {
    if (diagnosticCode.endsWith("-CAPACITY")) {
      return new IllegalStateException(diagnosticCode);
    }
    if (diagnosticCode.startsWith("SXB-PUBLIC-SIGNAL-")
        || diagnosticCode.startsWith("SXB-PARTICIPANT-SIGNAL-SELECT-")
        || diagnosticCode.startsWith("SXB-PARTICIPANT-FLOW-POLICY-")) {
      return new IllegalArgumentException(diagnosticCode);
    }
    if (diagnosticCode.endsWith("-OVERFLOW")) {
      return new ArithmeticException(diagnosticCode);
    }
    if ("SXB-PARTICIPANT-BOOTSTRAP-SELECTION".equals(diagnosticCode)) {
      return new IllegalStateException(diagnosticCode);
    }
    if ("SXB-PARTICIPANT-BOOTSTRAP-OPEN-INPUT".equals(diagnosticCode)
        || "SXB-PARTICIPANT-BOOTSTRAP-LIQUIDITY-INPUT".equals(diagnosticCode)
        || "SXB-PARTICIPANT-BOOTSTRAP-CONTEXT".equals(diagnosticCode)
        || "SXB-PARTICIPANT-BOOTSTRAP-REQUEST".equals(diagnosticCode)
        || "SXB-PARTICIPANT-BOOTSTRAP-SERIALIZE".equals(diagnosticCode)) {
      return new IllegalStateException(diagnosticCode);
    }
    if (diagnosticCode.startsWith("SXB-PARTICIPANT-BOOTSTRAP-")
        || diagnosticCode.startsWith("SXB-PARTICIPANT-DAY-")
        || diagnosticCode.startsWith("SXB-PARTICIPANT-FLOW-")
        || diagnosticCode.startsWith("SXB-CONFLICT-")) {
      return new IllegalArgumentException(diagnosticCode);
    }
    return new IllegalStateException("unknown participant bootstrap diagnostic: " + diagnosticCode);
  }

  static final class RequestContext {
    final String generationId;
    final String instrumentId;
    final long dayId;
    final long seed;
    final String instrumentSpecHash;
    final String marketOpenBaseHash;
    final String previousLiquiditySnapshotHash;
    final String expectedPriorSummaryHash;
    final List<String> expectedSourceSignalHashes;

    private RequestContext(
        String generationId,
        String instrumentId,
        long dayId,
        long seed,
        String instrumentSpecHash,
        String marketOpenBaseHash,
        String previousLiquiditySnapshotHash,
        String expectedPriorSummaryHash,
        List<String> expectedSourceSignalHashes) {
      this.generationId = generationId;
      this.instrumentId = instrumentId;
      this.dayId = dayId;
      this.seed = seed;
      this.instrumentSpecHash = instrumentSpecHash;
      this.marketOpenBaseHash = marketOpenBaseHash;
      this.previousLiquiditySnapshotHash = previousLiquiditySnapshotHash;
      this.expectedPriorSummaryHash = expectedPriorSummaryHash;
      this.expectedSourceSignalHashes = expectedSourceSignalHashes;
    }
  }
}
