/*
 * 职责：把已提交参与者上下文与市场字段送入无状态 ABI141，并映射生成 typed 结果。
 * 边界：只复制生成字段并重建 DTO；不筛选来源、不解释信号、不计算指标或哈希。
 * 失败语义：缺失上下文返回空；原生调用、拒绝、溢出或不一致哈希立即失败。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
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
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp141ProjectParticipantDerivedTickRequestV1T;
import sxb.protocol.SxbOp141ProjectParticipantDerivedTickResultV1T;
import sxb.protocol.SxbParticipantDerivedTickDerivedTickResultViewV1T;
import sxb.protocol.SxbParticipantDerivedTickFlowMetricsViewV1T;

/** 参与者模型 tick 派生投影的 Starsector ABI141 薄端口。 */
final class StarsectorParticipantDerivedTickProjectionV1 {
  private static final List<ParticipantClassV1> ALL_CLASSES =
      Collections.unmodifiableList(
          Arrays.asList(
              ParticipantClassV1.RETAIL,
              ParticipantClassV1.INSTITUTION,
              ParticipantClassV1.FACTION_FUND));

  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp141ProjectParticipantDerivedTickRequestV1T request);
  }

  static final StarsectorParticipantDerivedTickProjectionV1 INSTANCE =
      new StarsectorParticipantDerivedTickProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_PARTICIPANT_DERIVED_TICK,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "participant-derived-tick:" + request.getTick()));

  private final Delivery delivery;

  StarsectorParticipantDerivedTickProjectionV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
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
    SxbOp141ProjectParticipantDerivedTickRequestV1T request =
        encodeRequest(
            context.map(ParticipantMarketContextV1::canonicalPayload).orElse(null),
            marketBaseSnapshotHash,
            previousLiquiditySnapshotHash,
            syntheticActivityUnits,
            tick);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(delivery.invoke(request), "participant derived tick response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant derived tick native call failed", failure);
    }
    return parseResponse(
        context, marketBaseSnapshotHash, previousLiquiditySnapshotHash, tick, response);
  }

  static SxbOp141ProjectParticipantDerivedTickRequestV1T encodeRequest(
      String contextPayload,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long syntheticActivityUnits,
      long tick) {
    SxbOp141ProjectParticipantDerivedTickRequestV1T request =
        new SxbOp141ProjectParticipantDerivedTickRequestV1T();
    request.setHasParticipantContextPayload(true);
    request.setParticipantContextPayloadIsNull(contextPayload == null);
    if (contextPayload != null) {
      request.setParticipantContextPayload(contextPayload);
    }
    request.setMarketBaseSnapshotHash(marketBaseSnapshotHash);
    request.setPreviousLiquiditySnapshotHash(previousLiquiditySnapshotHash);
    request.setSyntheticActivityUnits(syntheticActivityUnits);
    request.setTick(tick);
    return request;
  }

  static Optional<ResultV1> parseResponse(
      Optional<ParticipantMarketContextV1> context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long tick,
      ResponseEnvelopeV1T response) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(response, "participant derived tick response");
    int status = response.getStatus();
    if (status == LiveStatus.UNAVAILABLE) {
      if (GeneratedLiveOperationBindingsV1.requireResultOp141(response).getResult() != null) {
        throw new IllegalStateException(
            "participant derived tick unavailable payload is malformed");
      }
      return Optional.empty();
    }
    if (status == LiveStatus.INVALID_INPUT) {
      String code = requireDiagnostic(response);
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (status != LiveStatus.PROJECTED) {
      throw new IllegalStateException(
          "participant derived tick returned unexpected status "
              + status
              + ": "
              + requireDiagnostic(response));
    }
    SxbOp141ProjectParticipantDerivedTickResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp141(response);
    SxbParticipantDerivedTickDerivedTickResultViewV1T view = result.getResult();
    if (view == null || !context.isPresent()) {
      throw new IllegalStateException("participant derived tick success payload is malformed");
    }
    return Optional.of(
        parseResult(
            context.get(), marketBaseSnapshotHash, previousLiquiditySnapshotHash, tick, view));
  }

  private static ResultV1 parseResult(
      ParticipantMarketContextV1 context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long tick,
      SxbParticipantDerivedTickDerivedTickResultViewV1T result) {
    String tickInputId = requireNonEmptyText(result.getTickInputId(), "tickInputId");
    long rawActiveSourceCount = result.getActiveSourceCount();
    if (rawActiveSourceCount < 0L || rawActiveSourceCount > Integer.MAX_VALUE) {
      throw new IllegalStateException(
          "participant derived tick active source count is out of range");
    }
    SxbParticipantDerivedTickFlowMetricsViewV1T metrics = result.getFlowMetrics();
    if (metrics == null) {
      throw new IllegalStateException("participant derived tick flow metrics are missing");
    }
    long eventInputCount = metrics.getEventInputCount();
    if (eventInputCount < 0L || eventInputCount > 1L) {
      throw new IllegalStateException("participant derived tick event input count is invalid");
    }
    boolean eventApplied = result.getEventApplied();
    if (eventApplied != (eventInputCount == 1L)) {
      throw new IllegalStateException(
          "participant derived tick event state disagrees with metrics");
    }
    String coverageHash = requireHash(result.getCoverageHash(), "coverageHash");
    String observationHash = requireHash(result.getObservationHash(), "observationHash");
    String liquidityInputHash = requireHash(result.getLiquidityInputHash(), "liquidityInputHash");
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

  private static ParticipantFlowProjectionV1 reconstruct(
      ParticipantMarketContextV1 context,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash,
      long tick,
      String tickInputId,
      SxbParticipantDerivedTickFlowMetricsViewV1T metrics,
      String expectedCoverageHash,
      String expectedObservationHash,
      String expectedLiquidityInputHash) {
    ParticipantOpenInput open = context.openInput();
    ParticipantFlowStateV1 state = context.flowState();
    try {
      RatePpm retailFlow = RatePpm.ofPpm(metrics.getRetailFlowPpm());
      RatePpm institutionFlow = RatePpm.ofPpm(metrics.getInstitutionFlowPpm());
      RatePpm factionFlow = RatePpm.ofPpm(metrics.getFactionFlowPpm());
      RatePpm retailParticipation = RatePpm.ofUnitInterval(metrics.getRetailParticipationPpm());
      RatePpm institutionParticipation =
          RatePpm.ofUnitInterval(metrics.getInstitutionParticipationPpm());
      RatePpm factionParticipation = RatePpm.ofUnitInterval(metrics.getFactionParticipationPpm());
      RateBps pressure = RateBps.ofMinorUnits(metrics.getFlowPressureBps());
      RatePpm attention = RatePpm.ofUnitInterval(metrics.getAttentionPpm());
      RatePpm stress = RatePpm.ofUnitInterval(metrics.getLiquidityStressPpm());
      int eventInputCount = Math.toIntExact(metrics.getEventInputCount());
      ParticipantCoverageV1 coverage =
          ParticipantCoverageV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              requireNonEmptyText(metrics.getCoverageId(), "coverageId"),
              open.instrumentId(),
              open.dayId(),
              tick,
              open.generationId(),
              ALL_CLASSES,
              eventInputCount,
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

  private static String requireDiagnostic(ResponseEnvelopeV1T response) {
    String code = response.getDiagnosticCode();
    if (code == null || code.trim().isEmpty()) {
      code = response.getDiagnostic();
    }
    return code == null || code.trim().isEmpty() ? "SXB-PARTICIPANT-DERIVED-TICK" : code;
  }

  private static String requireNonEmptyText(String value, String field) {
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException(
          "participant derived tick field is not non-empty text: " + field);
    }
    return value;
  }

  private static String requireHash(String value, String field) {
    String hash = requireNonEmptyText(value, field);
    if (!hash.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(
          "participant derived tick hash is not lowercase SHA-256: " + field);
    }
    return hash;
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
