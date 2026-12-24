/*
 * 职责：把参与者 tick 请求映射为生成 ABI95 typed DTO，并重建观察、覆盖与流动性输入。
 * 边界：只复制生成字段；不计算流量、压力、参与度、注意力或覆盖率公式。
 * 失败语义：Rust 拒绝、溢出或类型错误时 fail closed，不回退 Java 公式。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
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
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp095ProjectParticipantFlowRequestV1T;
import sxb.protocol.SxbOp095ProjectParticipantFlowResultV1T;
import sxb.protocol.SxbParticipantFlowEngineEventRequestV1T;
import sxb.protocol.SxbParticipantFlowEngineMetricsViewV1T;
import sxb.protocol.SxbParticipantFlowEngineOpenRequestV1T;
import sxb.protocol.SxbParticipantFlowEnginePolicyRequestV1T;
import sxb.protocol.SxbParticipantFlowEngineStateRequestV1T;

/** 参与者单 tick 流投影的 Starsector Rust ABI95 端口。 */
public final class StarsectorParticipantFlowCalculatorV1 implements ParticipantFlowCalculatorV1 {
  private static final List<ParticipantClassV1> ALL_CLASSES =
      Collections.unmodifiableList(
          Arrays.asList(
              ParticipantClassV1.RETAIL,
              ParticipantClassV1.INSTITUTION,
              ParticipantClassV1.FACTION_FUND));

  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp095ProjectParticipantFlowRequestV1T request);
  }

  /** 生产单例。 */
  public static final StarsectorParticipantFlowCalculatorV1 INSTANCE =
      new StarsectorParticipantFlowCalculatorV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_PARTICIPANT_FLOW,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "participant-flow:" + request.getTick()));

  private final Delivery delivery;

  StarsectorParticipantFlowCalculatorV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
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
    SxbOp095ProjectParticipantFlowRequestV1T encoded = encodeRequest(request);
    final ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(delivery.invoke(encoded), "participant flow response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant flow native call failed", failure);
    }
    return parseResponse(request, response);
  }

  static SxbOp095ProjectParticipantFlowRequestV1T encodeRequest(ParticipantFlowRequestV1 request) {
    Objects.requireNonNull(request, "request");
    ParticipantOpenInput open = request.openInput();
    ParticipantFlowStateV1 state = request.state();
    ParticipantFlowPolicyV1 policy = request.policy();
    SxbParticipantFlowEngineOpenRequestV1T openWire = new SxbParticipantFlowEngineOpenRequestV1T();
    openWire.setInputHash(open.inputHash());
    openWire.setInstrumentId(open.instrumentId());
    openWire.setDayId(open.dayId());
    openWire.setRetailParticipationPpm(open.retailParticipationPpm().ppm());
    openWire.setInstitutionParticipationPpm(open.institutionParticipationPpm().ppm());
    openWire.setFactionParticipationPpm(open.factionParticipationPpm().ppm());

    SxbParticipantFlowEngineStateRequestV1T stateWire =
        new SxbParticipantFlowEngineStateRequestV1T();
    stateWire.setRetailAttentionPpm(state.retailAttentionPpm().ppm());
    stateWire.setRetailSentimentPpm(state.retailSentimentPpm().ppm());
    stateWire.setInstitutionValuationGapPpm(state.institutionValuationGapPpm().ppm());
    stateWire.setInstitutionTargetExposurePpm(state.institutionTargetExposurePpm().ppm());
    stateWire.setInstitutionRebalanceRatePpm(state.institutionRebalanceRatePpm().ppm());
    stateWire.setFactionBudgetUnits(state.factionBudgetUnits().units());
    stateWire.setFactionStrategicTargetPpm(state.factionStrategicTargetPpm().ppm());
    stateWire.setFactionStrategicPressureBps(state.factionStrategicPressureBps().minorUnits());

    SxbParticipantFlowEnginePolicyRequestV1T policyWire =
        new SxbParticipantFlowEnginePolicyRequestV1T();
    policyWire.setPolicyHash(policy.policyHash());
    policyWire.setRetailSentimentWeightPpm(policy.retailSentimentWeightPpm().ppm());
    policyWire.setInstitutionRebalanceWeightPpm(policy.institutionRebalanceWeightPpm().ppm());
    policyWire.setFactionActivationWeightPpm(policy.factionActivationWeightPpm().ppm());
    policyWire.setRetailPressureWeightBps(policy.retailPressureWeightBps().minorUnits());
    policyWire.setInstitutionPressureWeightBps(policy.institutionPressureWeightBps().minorUnits());
    policyWire.setFactionPressureWeightBps(policy.factionPressureWeightBps().minorUnits());
    policyWire.setPressureCapBps(policy.pressureCapBps().minorUnits());
    policyWire.setBaseLiquidityStressPpm(policy.baseLiquidityStressPpm().ppm());
    policyWire.setRetailStressWeightPpm(policy.retailStressWeightPpm().ppm());
    policyWire.setInstitutionStressWeightPpm(policy.institutionStressWeightPpm().ppm());
    policyWire.setFactionStressWeightPpm(policy.factionStressWeightPpm().ppm());
    policyWire.setStressCapPpm(policy.stressCapPpm().ppm());
    policyWire.setInstitutionRebalanceRateCapPpm(policy.institutionRebalanceRateCapPpm().ppm());
    policyWire.setFactionBudgetCapUnits(policy.factionBudgetCapUnits().units());

    SxbParticipantFlowEngineEventRequestV1T eventWire = null;
    if (request.eventInput().isPresent()) {
      ParticipantEventInputV1 event = request.eventInput().get();
      eventWire = new SxbParticipantFlowEngineEventRequestV1T();
      eventWire.setAttentionDeltaPpm(event.attentionDeltaPpm().ppm());
      eventWire.setPressureDeltaBps(event.pressureDeltaBps().minorUnits());
      eventWire.setFactionActivationPpm(event.factionActivationPpm().ppm());
    }

    SxbOp095ProjectParticipantFlowRequestV1T output =
        new SxbOp095ProjectParticipantFlowRequestV1T();
    output.setOpen(openWire);
    output.setState(stateWire);
    output.setPolicy(policyWire);
    output.setEvent(eventWire);
    output.setTick(request.tick());
    output.setSyntheticActivityUnits(request.syntheticActivityUnits().units());
    return output;
  }

  static ParticipantFlowProjectionV1 parseResponse(
      ParticipantFlowRequestV1 request, ResponseEnvelopeV1T response) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(response, "participant flow response");
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String code = requireDiagnostic(response);
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (status != LiveStatus.PROJECTED) {
      throw new IllegalStateException(
          "participant flow returned unexpected status "
              + status
              + ": "
              + requireDiagnostic(response));
    }
    SxbOp095ProjectParticipantFlowResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp095(response);
    SxbParticipantFlowEngineMetricsViewV1T metrics = result.getMetrics();
    if (metrics == null) {
      throw new IllegalStateException("participant flow success payload is invalid");
    }
    return reconstruct(request, metrics);
  }

  private static ParticipantFlowProjectionV1 reconstruct(
      ParticipantFlowRequestV1 request, SxbParticipantFlowEngineMetricsViewV1T metrics) {
    ParticipantOpenInput open = request.openInput();
    ParticipantFlowStateV1 state = request.state();
    long rawEventCount = metrics.getEventInputCount();
    if (rawEventCount < 0L || rawEventCount > Integer.MAX_VALUE) {
      throw new IllegalStateException("participant flow event count is invalid");
    }
    int eventInputCount = (int) rawEventCount;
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
      ParticipantCoverageV1 coverage =
          ParticipantCoverageV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              requireText(metrics.getCoverageId(), "coverageId"),
              open.instrumentId(),
              open.dayId(),
              request.tick(),
              open.generationId(),
              ALL_CLASSES,
              eventInputCount,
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

  private static String requireDiagnostic(ResponseEnvelopeV1T response) {
    String code = response.getDiagnosticCode();
    if (code == null || code.trim().isEmpty()) {
      code = response.getDiagnostic();
    }
    if (code == null || code.trim().isEmpty()) {
      return "SXB-PARTICIPANT-FLOW";
    }
    return code;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("participant flow " + label + " is invalid");
    }
    return value;
  }
}
