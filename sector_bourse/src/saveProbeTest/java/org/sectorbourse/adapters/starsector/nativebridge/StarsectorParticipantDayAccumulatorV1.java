/*
 * 职责：把参与者日累积请求映射为 ABI93 生成 typed 消息并还原下一日策略状态。
 * 边界：只复制原始整数与具名字段；不累加、平均、缩放、夹紧或计算下一状态。
 * 失败语义：Rust 拒绝、溢出、缺失状态或合同约束失败均 fail closed，不回退 Java 公式。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationEntryV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationPortV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp093AccumulateParticipantDayRequestV1T;
import sxb.protocol.SxbOp093AccumulateParticipantDayResultV1T;
import sxb.protocol.SxbParticipantDayAccumulatorEntryRequestV1T;
import sxb.protocol.SxbParticipantDayAccumulatorOpeningRequestV1T;
import sxb.protocol.SxbParticipantDayAccumulatorPolicyRequestV1T;
import sxb.protocol.SxbParticipantDayAccumulatorStateViewV1T;

/** 参与者日累积的 Starsector Rust ABI93 端口。 */
public final class StarsectorParticipantDayAccumulatorV1
    implements ParticipantDayAccumulationPortV1 {
  /** 生产单例。 */
  public static final StarsectorParticipantDayAccumulatorV1 INSTANCE =
      new StarsectorParticipantDayAccumulatorV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.ACCUMULATE_PARTICIPANT_DAY,
                  request,
                  LiveRuntimeOperationContextV1.Origin.TICK,
                  "participant-day:"
                      + request.getOpening().getInstrumentId()
                      + ":"
                      + request.getOpening().getDayId()
                      + ":"
                      + request.getOpening().getStateVersion()
                      + ":"
                      + request.getPolicy().getPolicyHash()));

  private final Function<SxbOp093AccumulateParticipantDayRequestV1T, ResponseEnvelopeV1T>
      nativeCall;

  StarsectorParticipantDayAccumulatorV1(
      Function<SxbOp093AccumulateParticipantDayRequestV1T, ResponseEnvelopeV1T> nativeCall) {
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
    ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              nativeCall.apply(request(request)), "participant day accumulator response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("participant day accumulator native call failed", failure);
    }
    return mapResponse(response);
  }

  static SxbOp093AccumulateParticipantDayRequestV1T request(
      ParticipantDayAccumulationRequestV1 request) {
    ParticipantFlowStateV1 opening = request.openingState();
    ParticipantFlowPolicyV1 policy = request.policy();
    SxbParticipantDayAccumulatorOpeningRequestV1T openingWire =
        new SxbParticipantDayAccumulatorOpeningRequestV1T();
    openingWire.setInstrumentId(opening.instrumentId());
    openingWire.setDayId(opening.dayId());
    openingWire.setStateVersion(opening.stateVersion());
    openingWire.setSourceGeneration(opening.sourceGeneration());
    openingWire.setRetailSentimentPpm(opening.retailSentimentPpm().ppm());
    openingWire.setInstitutionValuationGapPpm(opening.institutionValuationGapPpm().ppm());
    openingWire.setInstitutionTargetExposurePpm(opening.institutionTargetExposurePpm().ppm());
    openingWire.setInstitutionRebalanceRatePpm(opening.institutionRebalanceRatePpm().ppm());
    openingWire.setFactionBudgetUnits(opening.factionBudgetUnits().units());
    openingWire.setFactionStrategicTargetPpm(opening.factionStrategicTargetPpm().ppm());
    openingWire.setFactionStrategicPressureBps(opening.factionStrategicPressureBps().minorUnits());
    openingWire.setExternalSavingsRatePpm(opening.externalSavingsRatePpm().ppm());
    openingWire.setExternalWithdrawalRatePpm(opening.externalWithdrawalRatePpm().ppm());

    SxbParticipantDayAccumulatorPolicyRequestV1T policyWire =
        new SxbParticipantDayAccumulatorPolicyRequestV1T();
    policyWire.setParticipantModelVersion(policy.modelVersion());
    policyWire.setExternalFlowInfluencePpm(policy.externalFlowInfluencePpm().ppm());
    policyWire.setInstitutionRebalanceRateCapPpm(policy.institutionRebalanceRateCapPpm().ppm());
    policyWire.setFactionBudgetCapUnits(policy.factionBudgetCapUnits().units());
    policyWire.setPolicyHash(policy.policyHash());

    SxbParticipantDayAccumulatorEntryRequestV1T[] entries =
        new SxbParticipantDayAccumulatorEntryRequestV1T[request.entries().size()];
    for (int index = 0; index < entries.length; index++) {
      ParticipantDayAccumulationEntryV1 entry = request.entries().get(index);
      SxbParticipantDayAccumulatorEntryRequestV1T target =
          new SxbParticipantDayAccumulatorEntryRequestV1T();
      target.setAttentionPpm(entry.observation().attentionPpm().ppm());
      target.setInstitutionFlowPpm(entry.observation().institutionFlowPpm().ppm());
      target.setFactionFlowPpm(entry.observation().factionFlowPpm().ppm());
      if (entry.eventInput().isPresent()) {
        target.setHasEventPressureDeltaBps(true);
        target.setEventPressureDeltaBps(entry.eventInput().get().pressureDeltaBps().minorUnits());
      }
      entries[index] = target;
    }

    SxbOp093AccumulateParticipantDayRequestV1T wire =
        new SxbOp093AccumulateParticipantDayRequestV1T();
    wire.setOpening(openingWire);
    wire.setPolicy(policyWire);
    wire.setEntries(entries);
    return wire;
  }

  static ParticipantFlowStateV1 mapResponse(ResponseEnvelopeV1T response) {
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String code = diagnosticCode(response);
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.ACCUMULATED);
    SxbOp093AccumulateParticipantDayResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp093(response);
    SxbParticipantDayAccumulatorStateViewV1T state = result.getState();
    if (state == null) {
      throw new IllegalStateException("participant day accumulator state is missing");
    }
    try {
      return ParticipantFlowStateV1.create(
          MarketSchemaVersions.SCHEMA_VERSION,
          MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
          requireText(state.getInstrumentId(), "instrumentId"),
          state.getDayId(),
          state.getStateVersion(),
          requireText(state.getParticipantModelVersion(), "participantModelVersion"),
          requireText(state.getSourceGeneration(), "sourceGeneration"),
          RatePpm.ofUnitInterval(state.getRetailAttentionPpm()),
          RatePpm.ofPpm(state.getRetailSentimentPpm()),
          RatePpm.ofPpm(state.getInstitutionValuationGapPpm()),
          RatePpm.ofUnitInterval(state.getInstitutionTargetExposurePpm()),
          RatePpm.ofUnitInterval(state.getInstitutionRebalanceRatePpm()),
          Quantity.ofUnits(state.getFactionBudgetUnits()),
          RatePpm.ofUnitInterval(state.getFactionStrategicTargetPpm()),
          RateBps.ofMinorUnits(state.getFactionStrategicPressureBps()),
          RatePpm.ofUnitInterval(state.getExternalSavingsRatePpm()),
          RatePpm.ofUnitInterval(state.getExternalWithdrawalRatePpm()),
          requireText(state.getPolicyHash(), "policyHash"));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "participant day accumulator state violates Java contract", failure);
    }
  }

  private static String diagnosticCode(ResponseEnvelopeV1T response) {
    String code = response.getDiagnosticCode();
    if (code == null || code.trim().isEmpty()) {
      throw new IllegalStateException("participant day accumulator rejection has no diagnostic");
    }
    return code;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("participant day accumulator " + label + " is invalid");
    }
    return value;
  }
}
