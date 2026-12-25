/*
 * 文件职责：在领域 DTO 与 ABI137 生成 typed 请求/结果之间做零动态字段解释的薄映射。
 * 边界与不变量：请求、响应与上下文均只消费生成 DTO；上下文从 typed 表严格重建，规范
 * SXB-PMC-1 字符串只作为 Rust 已校验载荷透传，本类不再解析其二进制正文。
 * 失败语义：协议缺字段、typed 上下文不一致或哈希不闭合立即抛出，不返回部分投影。
 * 线程与生命周期：静态无状态映射入口，不持有句柄、缓存或宿主持久化状态。
 */
package org.sectorbourse.modules.participant;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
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
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp137BootstrapParticipantMarketDayRequestV1T;
import sxb.protocol.SxbOp137BootstrapParticipantMarketDayResultV1T;
import sxb.protocol.SxbParticipantMarketBootstrapBootstrapResultViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapDayPlanViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapEventViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapFlowMetricsViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapSignalBatchRequestV1T;
import sxb.protocol.SxbParticipantMarketBootstrapSignalRequestV1T;

/** ABI137 typed 请求/结果与领域 DTO 的薄映射器。 */
public final class ParticipantMarketBootstrapProtocolV1 {
  private static final List<ParticipantClassV1> COVERED_CLASSES =
      Collections.unmodifiableList(
          Arrays.asList(
              ParticipantClassV1.RETAIL,
              ParticipantClassV1.INSTITUTION,
              ParticipantClassV1.FACTION_FUND));

  private ParticipantMarketBootstrapProtocolV1() {}

  static SxbOp137BootstrapParticipantMarketDayRequestV1T request(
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
    SxbOp137BootstrapParticipantMarketDayRequestV1T output =
        new SxbOp137BootstrapParticipantMarketDayRequestV1T();
    output.setGenerationId(generationId);
    output.setInstrumentId(instrumentId);
    output.setDayId(dayId);
    output.setSeed(seed);
    output.setSharesOutstandingUnits(sharesOutstandingUnits);
    output.setSyntheticActivityUnits(syntheticActivityUnits);
    output.setInstrumentSpecHash(instrumentSpecHash);
    output.setMarketOpenBaseHash(marketOpenBaseHash);
    setOptionalString(
        previousDaySummaryHash,
        output::setHasPreviousDaySummaryHash,
        output::setPreviousDaySummaryHashIsNull,
        output::setPreviousDaySummaryHash);
    output.setPreviousLiquiditySnapshotHash(previousLiquiditySnapshotHash);
    output.setHasSignalBatch(true);
    if (signalBatch.isPresent()) {
      output.setSignalBatchIsNull(false);
      output.setSignalBatch(toSignalBatch(signalBatch.get()));
    } else {
      output.setSignalBatchIsNull(true);
    }
    output.setHasPreviousContextPayload(true);
    if (previousContext.isPresent()) {
      output.setPreviousContextPayloadIsNull(false);
      output.setPreviousContextPayload(previousContext.get().canonicalPayload());
    } else {
      output.setPreviousContextPayloadIsNull(true);
    }
    return output;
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
    return new RequestContext(
        generationId,
        instrumentId,
        dayId,
        seed,
        instrumentSpecHash,
        marketOpenBaseHash,
        previousLiquiditySnapshotHash);
  }

  static ParticipantMarketBootstrapServiceV1.ResultV1 parseResponse(
      RequestContext context, ResponseEnvelopeV1T response) {
    Objects.requireNonNull(context, "context");
    if (response == null) {
      throw new IllegalStateException("participant bootstrap response is null");
    }
    if (response.getSchemaVersion() != 1L) {
      throw new IllegalStateException("participant bootstrap schemaVersion is unsupported");
    }
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("participant bootstrap failure lacks a diagnostic code");
      }
      throw domainFailure(diagnostic);
    }
    if (status != LiveStatus.PROJECTED) {
      throw new IllegalStateException("participant bootstrap success payload is inconsistent");
    }
    final SxbOp137BootstrapParticipantMarketDayResultV1T encoded;
    try {
      encoded = GeneratedLiveOperationBindingsV1.requireResultOp137(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("participant bootstrap typed result is invalid", failure);
    }
    SxbParticipantMarketBootstrapBootstrapResultViewV1T values = encoded.getResult();
    if (values == null
        || !"PARTICIPANT_MARKET_BOOTSTRAP".equals(requireText(values.getKind(), "kind"))) {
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
      RequestContext context, SxbParticipantMarketBootstrapBootstrapResultViewV1T values) {
    String contextPayload = requireText(values.getContextPayload(), "contextPayload");
    if (values.getContext() == null) {
      throw new IllegalStateException("participant typed context is missing");
    }
    final ParticipantMarketContextV1 participantContext;
    try {
      participantContext = ParticipantMarketContextTypedMappingV1.fromTyped(values.getContext());
    } catch (RuntimeException failure) {
      throw new IllegalStateException("participant typed context is invalid", failure);
    }
    if (!contextPayload.equals(participantContext.canonicalPayload())) {
      throw new IllegalStateException("participant typed context payload is inconsistent");
    }
    String contextHash = requireHash(values.getContextHash(), "contextHash");
    if (!contextHash.equals(participantContext.contextHash())) {
      throw new IllegalStateException("participant context hash is inconsistent");
    }
    ParticipantOpenInput open = participantContext.openInput();
    ParticipantFlowStateV1 state = participantContext.flowState();
    ParticipantFlowPolicyV1 policy = participantContext.flowPolicy();
    if (!requireHash(values.getStateHash(), "stateHash").equals(state.stateHash())) {
      throw new IllegalStateException("participant state hash disagrees with typed context");
    }
    if (!requireHash(values.getOpenInputHash(), "openInputHash").equals(open.inputHash())) {
      throw new IllegalStateException("participant open-input hash disagrees with typed context");
    }
    if (values.getFlowPolicy() == null
        || !requireHash(values.getFlowPolicy().getPolicyHash(), "policyHash")
            .equals(policy.policyHash())) {
      throw new IllegalStateException("participant flow policy hash is inconsistent");
    }
    SxbParticipantMarketBootstrapDayPlanViewV1T plan = values.getPlan();
    if (plan == null) {
      throw new IllegalStateException("participant day plan is missing");
    }

    String eventInputHash = nullableHash(values.getEventInputHash(), "eventInputHash");
    ParticipantEventInputV1 event = typedEvent(values.getEvent());
    if ((event == null) != (eventInputHash == null)
        || event != null && !event.inputHash().equals(eventInputHash)) {
      throw new IllegalStateException("participant event hash/presence is inconsistent");
    }
    SxbParticipantMarketBootstrapFlowMetricsViewV1T metrics = values.getFlowMetrics();
    if (metrics == null) {
      throw new IllegalStateException("participant flow metrics are missing");
    }
    long eventCount = metrics.getEventInputCount();
    if (eventCount < 0L || eventCount > 1L || eventCount != (event == null ? 0L : 1L)) {
      throw new IllegalStateException("participant event count is inconsistent");
    }
    String coverageHash = requireHash(values.getCoverageHash(), "coverageHash");
    ParticipantCoverageV1 coverage =
        ParticipantCoverageV1.fromRustProjection(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            requireText(metrics.getCoverageId(), "coverageId"),
            context.instrumentId,
            context.dayId,
            0L,
            context.generationId,
            COVERED_CLASSES,
            (int) eventCount,
            DataQuality.VALID,
            coverageHash);
    String observationHash = requireHash(values.getObservationHash(), "observationHash");
    ParticipantTickObservationV1 observation =
        ParticipantTickObservationV1.fromRustProjection(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            context.instrumentId,
            context.dayId,
            0L,
            context.generationId,
            RatePpm.ofPpm(metrics.getRetailFlowPpm()),
            RatePpm.ofPpm(metrics.getInstitutionFlowPpm()),
            RatePpm.ofPpm(metrics.getFactionFlowPpm()),
            RatePpm.ofUnitInterval(metrics.getRetailParticipationPpm()),
            RatePpm.ofUnitInterval(metrics.getInstitutionParticipationPpm()),
            RatePpm.ofUnitInterval(metrics.getFactionParticipationPpm()),
            open.borrowSupplyHintUnits(),
            RateBps.ofMinorUnits(metrics.getFlowPressureBps()),
            RatePpm.ofUnitInterval(metrics.getAttentionPpm()),
            RatePpm.ofUnitInterval(metrics.getLiquidityStressPpm()),
            DataQuality.VALID,
            coverageHash,
            observationHash);
    ParticipantLiquidityInput liquidity =
        ParticipantLiquidityInput.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            requireText(plan.getTickInputId(), "tickInputId"),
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
    requireHash(values.getLiquidityInputHash(), "liquidityInputHash");
    ParticipantFlowProjectionV1 projection =
        ParticipantFlowProjectionV1.create(observation, coverage, liquidity);

    ConflictAdaptationStateV1 conflict = participantContext.conflictState();
    if (!requireHash(values.getConflictStateHash(), "conflictStateHash")
        .equals(conflict.stateHash())) {
      throw new IllegalStateException("participant conflict-state hash is inconsistent");
    }
    return new ParticipantMarketBootstrapServiceV1.ResultV1(
        open, state, policy, event, projection, participantContext);
  }

  private static ParticipantEventInputV1 typedEvent(
      SxbParticipantMarketBootstrapEventViewV1T value) {
    if (value == null) {
      return null;
    }
    return ParticipantEventInputV1.fromRustProjection(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        requireText(value.getEventId(), "eventId"),
        requireText(value.getInstrumentId(), "instrumentId"),
        value.getDayId(),
        value.getTick(),
        RatePpm.ofPpm(value.getAttentionDeltaPpm()),
        RateBps.ofMinorUnits(value.getPressureDeltaBps()),
        RatePpm.ofUnitInterval(value.getFactionActivationPpm()),
        RatePpm.ofUnitInterval(value.getLiquidityReductionPpm()),
        requireHash(value.getInputHash(), "event.inputHash"));
  }

  private static SxbParticipantMarketBootstrapSignalBatchRequestV1T toSignalBatch(
      PublicMarketSignalBatchV1 batch) {
    SxbParticipantMarketBootstrapSignalBatchRequestV1T output =
        new SxbParticipantMarketBootstrapSignalBatchRequestV1T();
    output.setInstrumentId(batch.instrumentId());
    output.setBatchHash(batch.batchHash());
    List<PublicMarketSignalV1> signals = batch.signals();
    SxbParticipantMarketBootstrapSignalRequestV1T[] encoded =
        new SxbParticipantMarketBootstrapSignalRequestV1T[signals.size()];
    for (int index = 0; index < signals.size(); index++) {
      encoded[index] = toSignal(signals.get(index));
    }
    output.setSignals(encoded);
    return output;
  }

  private static SxbParticipantMarketBootstrapSignalRequestV1T toSignal(
      PublicMarketSignalV1 signal) {
    SxbParticipantMarketBootstrapSignalRequestV1T output =
        new SxbParticipantMarketBootstrapSignalRequestV1T();
    output.setKind(signal.kind().name());
    output.setSourceId(signal.sourceId());
    output.setSourceDay(signal.sourceDay());
    output.setMarketId(signal.marketId());
    output.setFactionId(signal.factionId());
    setOptionalString(
        signal.relatedCommodityId(),
        output::setHasRelatedCommodityId,
        output::setRelatedCommodityIdIsNull,
        output::setRelatedCommodityId);
    output.setAttentionDeltaPpm(signal.attentionDeltaPpm().ppm());
    output.setPressureDeltaBps(signal.pressureDeltaBps().minorUnits());
    output.setFactionActivationPpm(signal.factionActivationPpm().ppm());
    output.setLiquidityReductionPpm(signal.liquidityReductionPpm().ppm());
    output.setSourceWeightPpm(signal.sourceWeightPpm().ppm());
    setOptionalLong(
        signal.capacityLossPpm().map(RatePpm::ppm),
        output::setHasCapacityLossPpm,
        output::setCapacityLossPpmIsNull,
        output::setCapacityLossPpm);
    setOptionalLong(
        signal.outputLossPpm().map(RatePpm::ppm),
        output::setHasOutputLossPpm,
        output::setOutputLossPpmIsNull,
        output::setOutputLossPpm);
    setOptionalLong(
        signal.routeDisruptionPpm().map(RatePpm::ppm),
        output::setHasRouteDisruptionPpm,
        output::setRouteDisruptionPpmIsNull,
        output::setRouteDisruptionPpm);
    setOptionalLong(
        signal.marketAccessLossPpm().map(RatePpm::ppm),
        output::setHasMarketAccessLossPpm,
        output::setMarketAccessLossPpmIsNull,
        output::setMarketAccessLossPpm);
    setOptionalLong(
        signal.expectedDamageBps().map(RateBps::minorUnits),
        output::setHasExpectedDamageBps,
        output::setExpectedDamageBpsIsNull,
        output::setExpectedDamageBps);
    setOptionalLong(
        signal.warIntensityPpm().map(RatePpm::ppm),
        output::setHasWarIntensityPpm,
        output::setWarIntensityPpmIsNull,
        output::setWarIntensityPpm);
    output.setExpiresAfterDays(signal.expiresAfterDays());
    output.setSourceHash(signal.sourceHash());
    return output;
  }

  private static void setOptionalString(
      Optional<String> value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.Consumer<Boolean> setIsNull,
      java.util.function.Consumer<String> setValue) {
    setHas.accept(Boolean.TRUE);
    setIsNull.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      setValue.accept(value.get());
    }
  }

  private static void setOptionalLong(
      Optional<Long> value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.Consumer<Boolean> setIsNull,
      java.util.function.LongConsumer setValue) {
    setHas.accept(Boolean.TRUE);
    setIsNull.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      setValue.accept(value.get().longValue());
    }
  }

  private static String nullableHash(String value, String label) {
    return value == null ? null : requireHash(value, label);
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException(label + " must be non-empty text");
    }
    return value;
  }

  private static String requireHash(String value, String label) {
    String checked = requireText(value, label);
    if (checked.length() != 64) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < checked.length(); index++) {
      char current = checked.charAt(index);
      if (!(current >= '0' && current <= '9') && !(current >= 'a' && current <= 'f')) {
        throw new IllegalStateException(label + " must be a lower-case SHA-256 value");
      }
    }
    return checked;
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

    private RequestContext(
        String generationId,
        String instrumentId,
        long dayId,
        long seed,
        String instrumentSpecHash,
        String marketOpenBaseHash,
        String previousLiquiditySnapshotHash) {
      this.generationId = generationId;
      this.instrumentId = instrumentId;
      this.dayId = dayId;
      this.seed = seed;
      this.instrumentSpecHash = instrumentSpecHash;
      this.marketOpenBaseHash = marketOpenBaseHash;
      this.previousLiquiditySnapshotHash = previousLiquiditySnapshotHash;
    }
  }
}
