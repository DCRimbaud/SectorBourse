/*
 * 测试职责：把确定性参与者领域夹具映射为生成式 typed wire DTO。
 * 边界：只存在于测试源码，不进入生产 JAR；不实现生产解析、哈希或业务推导。
 */
package org.sectorbourse.testfixtures;

import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.SxbParticipantMarketContextConflictStateViewV1T;
import sxb.protocol.SxbParticipantMarketContextFlowPolicyViewV1T;
import sxb.protocol.SxbParticipantMarketContextFlowStateViewV1T;
import sxb.protocol.SxbParticipantMarketContextOpenInputViewV1T;
import sxb.protocol.SxbParticipantMarketContextSignalViewV1T;
import sxb.protocol.SxbParticipantMarketContextViewV1T;

/** 生成式参与者上下文 DTO 的测试夹具工厂。 */
public final class ParticipantTestContextWireFactoryV1 {
  private ParticipantTestContextWireFactoryV1() {}

  /** 把完整只读上下文映射为生成 DTO，供协议与宿主映射测试使用。 */
  public static SxbParticipantMarketContextViewV1T toTyped(ParticipantMarketContextV1 context) {
    SxbParticipantMarketContextViewV1T view = new SxbParticipantMarketContextViewV1T();
    view.setOpenInput(openInput(context.openInput()));
    view.setFlowState(flowState(context.flowState()));
    view.setFlowPolicy(flowPolicy(context.flowPolicy()));
    view.setConflictState(conflictState(context.conflictState()));
    SxbParticipantMarketContextSignalViewV1T[] signals =
        new SxbParticipantMarketContextSignalViewV1T[context.sourceSignals().size()];
    for (int index = 0; index < signals.length; index++) {
      signals[index] = signal(context.sourceSignals().get(index));
    }
    view.setSourceSignals(signals);
    view.setContextHash(context.contextHash());
    view.setCanonicalPayload(context.canonicalPayload());
    return view;
  }

  private static SxbParticipantMarketContextOpenInputViewV1T openInput(ParticipantOpenInput value) {
    SxbParticipantMarketContextOpenInputViewV1T view =
        new SxbParticipantMarketContextOpenInputViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setInputId(value.inputId());
    view.setInstrumentId(value.instrumentId());
    view.setInstrumentSpecHash(value.instrumentSpecHash());
    view.setDayId(value.dayId());
    view.setGenerationId(value.generationId());
    view.setSeed(value.seed());
    view.setConfigHash(value.configHash());
    view.setParticipantPolicyVersion(value.participantPolicyVersion());
    view.setInstrumentStateVersion(value.instrumentStateVersion());
    view.setParticipantStateHash(value.participantStateHash());
    view.setPreviousDaySummaryHash(value.previousDaySummaryHash().orElse(null));
    view.setMarketOpenBaseSnapshotHash(value.marketOpenBaseSnapshotHash());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setRetailActivityDeltaPpm(value.retailActivityDeltaPpm().ppm());
    view.setInstitutionActivityDeltaPpm(value.institutionActivityDeltaPpm().ppm());
    view.setFactionActivityDeltaPpm(value.factionActivityDeltaPpm().ppm());
    view.setRetailParticipationPpm(value.retailParticipationPpm().ppm());
    view.setInstitutionParticipationPpm(value.institutionParticipationPpm().ppm());
    view.setFactionParticipationPpm(value.factionParticipationPpm().ppm());
    view.setExternalFlowPressureBps(value.externalFlowPressureBps().minorUnits());
    view.setAttentionPpm(value.attentionPpm().ppm());
    view.setLiquidityStressPpm(value.liquidityStressPpm().ppm());
    view.setBorrowSupplyHintUnits(value.borrowSupplyHintUnits().units());
    view.setDataQuality(value.dataQuality().name());
    view.setInputHash(value.inputHash());
    return view;
  }

  private static SxbParticipantMarketContextFlowStateViewV1T flowState(
      ParticipantFlowStateV1 value) {
    SxbParticipantMarketContextFlowStateViewV1T view =
        new SxbParticipantMarketContextFlowStateViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setInstrumentId(value.instrumentId());
    view.setDayId(value.dayId());
    view.setStateVersion(value.stateVersion());
    view.setParticipantModelVersion(value.participantModelVersion());
    view.setSourceGeneration(value.sourceGeneration());
    view.setRetailAttentionPpm(value.retailAttentionPpm().ppm());
    view.setRetailSentimentPpm(value.retailSentimentPpm().ppm());
    view.setInstitutionValuationGapPpm(value.institutionValuationGapPpm().ppm());
    view.setInstitutionTargetExposurePpm(value.institutionTargetExposurePpm().ppm());
    view.setInstitutionRebalanceRatePpm(value.institutionRebalanceRatePpm().ppm());
    view.setFactionBudgetUnits(value.factionBudgetUnits().units());
    view.setFactionStrategicTargetPpm(value.factionStrategicTargetPpm().ppm());
    view.setFactionStrategicPressureBps(value.factionStrategicPressureBps().minorUnits());
    view.setExternalSavingsRatePpm(value.externalSavingsRatePpm().ppm());
    view.setExternalWithdrawalRatePpm(value.externalWithdrawalRatePpm().ppm());
    view.setLastPolicyHash(value.lastPolicyHash());
    view.setStateHash(value.stateHash());
    return view;
  }

  private static SxbParticipantMarketContextFlowPolicyViewV1T flowPolicy(
      ParticipantFlowPolicyV1 value) {
    SxbParticipantMarketContextFlowPolicyViewV1T view =
        new SxbParticipantMarketContextFlowPolicyViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setParticipantPolicyVersion(value.participantPolicyVersion());
    view.setModelVersion(value.modelVersion());
    view.setRetailSentimentWeightPpm(value.retailSentimentWeightPpm().ppm());
    view.setInstitutionRebalanceWeightPpm(value.institutionRebalanceWeightPpm().ppm());
    view.setFactionActivationWeightPpm(value.factionActivationWeightPpm().ppm());
    view.setRetailPressureWeightBps(value.retailPressureWeightBps().minorUnits());
    view.setInstitutionPressureWeightBps(value.institutionPressureWeightBps().minorUnits());
    view.setFactionPressureWeightBps(value.factionPressureWeightBps().minorUnits());
    view.setPressureCapBps(value.pressureCapBps().minorUnits());
    view.setBaseLiquidityStressPpm(value.baseLiquidityStressPpm().ppm());
    view.setRetailStressWeightPpm(value.retailStressWeightPpm().ppm());
    view.setInstitutionStressWeightPpm(value.institutionStressWeightPpm().ppm());
    view.setFactionStressWeightPpm(value.factionStressWeightPpm().ppm());
    view.setStressCapPpm(value.stressCapPpm().ppm());
    view.setInstitutionRebalanceRateCapPpm(value.institutionRebalanceRateCapPpm().ppm());
    view.setFactionBudgetCapUnits(value.factionBudgetCapUnits().units());
    view.setExternalFlowInfluencePpm(value.externalFlowInfluencePpm().ppm());
    view.setPolicyHash(value.policyHash());
    return view;
  }

  private static SxbParticipantMarketContextConflictStateViewV1T conflictState(
      ConflictAdaptationStateV1 value) {
    SxbParticipantMarketContextConflictStateViewV1T view =
        new SxbParticipantMarketContextConflictStateViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setInstrumentId(value.instrumentId());
    view.setDayId(value.dayId());
    view.setStateVersion(value.stateVersion());
    view.setPolicyHash(value.policyHash());
    view.setWarIntensityPpm(value.warIntensityPpm().ppm());
    view.setExpectedWarRiskBps(value.expectedWarRiskBps().minorUnits());
    view.setWarAdaptationPpm(value.warAdaptationPpm().ppm());
    view.setWarFatiguePpm(value.warFatiguePpm().ppm());
    view.setMaterialDamageSurpriseBps(value.materialDamageSurpriseBps().minorUnits());
    view.setAppliedDamageSourceHashes(value.appliedDamageSourceHashes().toArray(new String[0]));
    view.setStateHash(value.stateHash());
    return view;
  }

  private static SxbParticipantMarketContextSignalViewV1T signal(PublicMarketSignalV1 value) {
    SxbParticipantMarketContextSignalViewV1T view = new SxbParticipantMarketContextSignalViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setKind(value.kind().name());
    view.setSourceId(value.sourceId());
    view.setSourceDay(value.sourceDay());
    view.setMarketId(value.marketId());
    view.setFactionId(value.factionId());
    view.setRelatedCommodityId(value.relatedCommodityId().orElse(null));
    view.setAttentionDeltaPpm(value.attentionDeltaPpm().ppm());
    view.setPressureDeltaBps(value.pressureDeltaBps().minorUnits());
    view.setFactionActivationPpm(value.factionActivationPpm().ppm());
    view.setLiquidityReductionPpm(value.liquidityReductionPpm().ppm());
    view.setSourceWeightPpm(value.sourceWeightPpm().ppm());
    setOptionalPpm(value.capacityLossPpm(), view::setHasCapacityLossPpm, view::setCapacityLossPpm);
    setOptionalPpm(value.outputLossPpm(), view::setHasOutputLossPpm, view::setOutputLossPpm);
    setOptionalPpm(
        value.routeDisruptionPpm(), view::setHasRouteDisruptionPpm, view::setRouteDisruptionPpm);
    setOptionalPpm(
        value.marketAccessLossPpm(), view::setHasMarketAccessLossPpm, view::setMarketAccessLossPpm);
    if (value.expectedDamageBps().isPresent()) {
      view.setHasExpectedDamageBps(true);
      view.setExpectedDamageBps(value.expectedDamageBps().get().minorUnits());
    }
    setOptionalPpm(value.warIntensityPpm(), view::setHasWarIntensityPpm, view::setWarIntensityPpm);
    view.setExpiresAfterDays(value.expiresAfterDays());
    view.setSourceHash(value.sourceHash());
    view.setEffectivePressureDeltaBps(value.effectivePressureDeltaBps().minorUnits());
    return view;
  }

  private static void setOptionalPpm(
      java.util.Optional<org.sectorbourse.contracts.market.RatePpm> value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.LongConsumer setValue) {
    if (value.isPresent()) {
      setHas.accept(Boolean.TRUE);
      setValue.accept(value.get().ppm());
    }
  }
}
