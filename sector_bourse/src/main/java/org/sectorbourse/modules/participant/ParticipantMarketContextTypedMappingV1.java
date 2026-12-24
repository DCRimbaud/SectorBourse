/*
 * 文件职责：把生成式参与者上下文 FlatBuffers DTO 严格重建为只读领域镜像。
 * 边界：不解析 SXB-PMC-1 二进制、不推断业务结论；字段、排序、身份与全部子哈希逐项核对。
 * 失败语义：缺失表/字段、非法枚举、关系或哈希不一致立即拒绝，不返回部分上下文。
 * 线程与生命周期：静态无状态映射入口，不持有缓存、句柄或游戏对象。
 */
package org.sectorbourse.modules.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.SxbParticipantMarketContextConflictStateViewV1T;
import sxb.protocol.SxbParticipantMarketContextFlowPolicyViewV1T;
import sxb.protocol.SxbParticipantMarketContextFlowStateViewV1T;
import sxb.protocol.SxbParticipantMarketContextOpenInputViewV1T;
import sxb.protocol.SxbParticipantMarketContextSignalViewV1T;
import sxb.protocol.SxbParticipantMarketContextViewV1T;

/** 生成式参与者上下文 DTO 的严格领域重建器。 */
public final class ParticipantMarketContextTypedMappingV1 {
  // Rust 规范载荷前缀；这里只校验前缀，不解析其二进制正文。
  private static final String CONTEXT_PAYLOAD_PREFIX = "SXB-PMC-1:";

  private ParticipantMarketContextTypedMappingV1() {}

  /** 从完整 typed 上下文重建只读领域值，并复核所有子哈希与上下文哈希。 */
  public static ParticipantMarketContextV1 fromTyped(SxbParticipantMarketContextViewV1T value) {
    if (value == null) {
      throw invalid("participant typed context is missing");
    }
    try {
      ParticipantOpenInput open = typedOpenInput(value.getOpenInput());
      ParticipantFlowStateV1 state = typedFlowState(value.getFlowState());
      ParticipantFlowPolicyV1 policy = typedFlowPolicy(value.getFlowPolicy());
      ConflictAdaptationStateV1 conflict = typedConflictState(value.getConflictState());
      SxbParticipantMarketContextSignalViewV1T[] signalViews = value.getSourceSignals();
      if (signalViews == null) {
        throw invalid("participant typed sourceSignals are missing");
      }
      List<PublicMarketSignalV1> signals = new ArrayList<PublicMarketSignalV1>(signalViews.length);
      String previousHash = null;
      for (int index = 0; index < signalViews.length; index++) {
        PublicMarketSignalV1 signal = typedSignal(signalViews[index], index);
        if (previousHash != null && previousHash.compareTo(signal.sourceHash()) >= 0) {
          throw invalid("participant typed sourceSignals are not strictly sorted and unique");
        }
        previousHash = signal.sourceHash();
        signals.add(signal);
      }
      validateRelations(open, state, policy, conflict);
      String contextHash = requireHash(value.getContextHash(), "contextHash");
      String canonicalPayload = requireText(value.getCanonicalPayload(), "canonicalPayload");
      if (!canonicalPayload.startsWith(CONTEXT_PAYLOAD_PREFIX)) {
        throw invalid("participant canonicalPayload prefix is unsupported");
      }
      return ParticipantMarketContextV1.fromRustTypedProjection(
          open,
          state,
          policy,
          conflict,
          Collections.unmodifiableList(signals),
          contextHash,
          canonicalPayload);
    } catch (IllegalArgumentException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw invalid("participant typed context violates Java contract", failure);
    }
  }

  private static ParticipantOpenInput typedOpenInput(
      SxbParticipantMarketContextOpenInputViewV1T value) {
    if (value == null) {
      throw invalid("participant typed openInput is missing");
    }
    ParticipantOpenInput open =
        ParticipantOpenInput.create(
            preciseInt(value.getSchemaVersion(), "openInput.schemaVersion"),
            requireText(value.getInputId(), "openInput.inputId"),
            requireText(value.getInstrumentId(), "openInput.instrumentId"),
            requireText(value.getInstrumentSpecHash(), "openInput.instrumentSpecHash"),
            value.getDayId(),
            requireText(value.getGenerationId(), "openInput.generationId"),
            value.getSeed(),
            requireText(value.getConfigHash(), "openInput.configHash"),
            value.getParticipantPolicyVersion(),
            value.getInstrumentStateVersion(),
            requireText(value.getParticipantStateHash(), "openInput.participantStateHash"),
            Optional.ofNullable(value.getPreviousDaySummaryHash()),
            requireText(
                value.getMarketOpenBaseSnapshotHash(), "openInput.marketOpenBaseSnapshotHash"),
            preciseInt(value.getCanonicalEncodingVersion(), "openInput.canonicalEncodingVersion"),
            RatePpm.ofPpm(value.getRetailActivityDeltaPpm()),
            RatePpm.ofPpm(value.getInstitutionActivityDeltaPpm()),
            RatePpm.ofPpm(value.getFactionActivityDeltaPpm()),
            RatePpm.ofUnitInterval(value.getRetailParticipationPpm()),
            RatePpm.ofUnitInterval(value.getInstitutionParticipationPpm()),
            RatePpm.ofUnitInterval(value.getFactionParticipationPpm()),
            RateBps.ofMinorUnits(value.getExternalFlowPressureBps()),
            RatePpm.ofUnitInterval(value.getAttentionPpm()),
            RatePpm.ofUnitInterval(value.getLiquidityStressPpm()),
            Quantity.ofUnits(value.getBorrowSupplyHintUnits()),
            DataQuality.valueOf(requireText(value.getDataQuality(), "openInput.dataQuality")));
    String expectedHash = requireHash(value.getInputHash(), "openInput.inputHash");
    if (!open.inputHash().equals(expectedHash)) {
      throw invalid("participant typed openInput hash is inconsistent");
    }
    return open;
  }

  private static ParticipantFlowStateV1 typedFlowState(
      SxbParticipantMarketContextFlowStateViewV1T value) {
    if (value == null) {
      throw invalid("participant typed flowState is missing");
    }
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.create(
            preciseInt(value.getSchemaVersion(), "flowState.schemaVersion"),
            preciseInt(value.getCanonicalEncodingVersion(), "flowState.canonicalEncodingVersion"),
            requireText(value.getInstrumentId(), "flowState.instrumentId"),
            value.getDayId(),
            value.getStateVersion(),
            requireText(value.getParticipantModelVersion(), "flowState.participantModelVersion"),
            requireText(value.getSourceGeneration(), "flowState.sourceGeneration"),
            RatePpm.ofUnitInterval(value.getRetailAttentionPpm()),
            RatePpm.ofPpm(value.getRetailSentimentPpm()),
            RatePpm.ofPpm(value.getInstitutionValuationGapPpm()),
            RatePpm.ofUnitInterval(value.getInstitutionTargetExposurePpm()),
            RatePpm.ofUnitInterval(value.getInstitutionRebalanceRatePpm()),
            Quantity.ofUnits(value.getFactionBudgetUnits()),
            RatePpm.ofUnitInterval(value.getFactionStrategicTargetPpm()),
            RateBps.ofMinorUnits(value.getFactionStrategicPressureBps()),
            RatePpm.ofUnitInterval(value.getExternalSavingsRatePpm()),
            RatePpm.ofUnitInterval(value.getExternalWithdrawalRatePpm()),
            requireText(value.getLastPolicyHash(), "flowState.lastPolicyHash"));
    if (!state.stateHash().equals(requireHash(value.getStateHash(), "flowState.stateHash"))) {
      throw invalid("participant typed flowState hash is inconsistent");
    }
    return state;
  }

  private static ParticipantFlowPolicyV1 typedFlowPolicy(
      SxbParticipantMarketContextFlowPolicyViewV1T value) {
    if (value == null) {
      throw invalid("participant typed flowPolicy is missing");
    }
    ParticipantFlowPolicyV1 policy =
        ParticipantFlowPolicyV1.create(
            preciseInt(value.getSchemaVersion(), "flowPolicy.schemaVersion"),
            preciseInt(value.getCanonicalEncodingVersion(), "flowPolicy.canonicalEncodingVersion"),
            value.getParticipantPolicyVersion(),
            requireText(value.getModelVersion(), "flowPolicy.modelVersion"),
            RatePpm.ofPpm(value.getRetailSentimentWeightPpm()),
            RatePpm.ofUnitInterval(value.getInstitutionRebalanceWeightPpm()),
            RatePpm.ofUnitInterval(value.getFactionActivationWeightPpm()),
            RateBps.ofMinorUnits(value.getRetailPressureWeightBps()),
            RateBps.ofMinorUnits(value.getInstitutionPressureWeightBps()),
            RateBps.ofMinorUnits(value.getFactionPressureWeightBps()),
            RateBps.ofMinorUnits(value.getPressureCapBps()),
            RatePpm.ofUnitInterval(value.getBaseLiquidityStressPpm()),
            RatePpm.ofUnitInterval(value.getRetailStressWeightPpm()),
            RatePpm.ofUnitInterval(value.getInstitutionStressWeightPpm()),
            RatePpm.ofUnitInterval(value.getFactionStressWeightPpm()),
            RatePpm.ofUnitInterval(value.getStressCapPpm()),
            RatePpm.ofUnitInterval(value.getInstitutionRebalanceRateCapPpm()),
            Quantity.ofUnits(value.getFactionBudgetCapUnits()),
            RatePpm.ofUnitInterval(value.getExternalFlowInfluencePpm()));
    if (!policy.policyHash().equals(requireHash(value.getPolicyHash(), "flowPolicy.policyHash"))) {
      throw invalid("participant typed flowPolicy hash is inconsistent");
    }
    return policy;
  }

  private static ConflictAdaptationStateV1 typedConflictState(
      SxbParticipantMarketContextConflictStateViewV1T value) {
    if (value == null) {
      throw invalid("participant typed conflictState is missing");
    }
    String[] hashValues = value.getAppliedDamageSourceHashes();
    if (hashValues == null) {
      throw invalid("participant typed conflictState source hashes are missing");
    }
    List<String> hashes = new ArrayList<String>(hashValues.length);
    for (String hash : hashValues) {
      hashes.add(requireHash(hash, "conflictState.appliedDamageSourceHash"));
    }
    ConflictAdaptationStateV1 conflict =
        ConflictAdaptationStateV1.create(
            preciseInt(value.getSchemaVersion(), "conflictState.schemaVersion"),
            preciseInt(
                value.getCanonicalEncodingVersion(), "conflictState.canonicalEncodingVersion"),
            requireText(value.getInstrumentId(), "conflictState.instrumentId"),
            value.getDayId(),
            value.getStateVersion(),
            requireText(value.getPolicyHash(), "conflictState.policyHash"),
            RatePpm.ofUnitInterval(value.getWarIntensityPpm()),
            RateBps.ofMinorUnits(value.getExpectedWarRiskBps()),
            RatePpm.ofUnitInterval(value.getWarAdaptationPpm()),
            RatePpm.ofUnitInterval(value.getWarFatiguePpm()),
            RateBps.ofMinorUnits(value.getMaterialDamageSurpriseBps()),
            hashes);
    if (!conflict
        .stateHash()
        .equals(requireHash(value.getStateHash(), "conflictState.stateHash"))) {
      throw invalid("participant typed conflictState hash is inconsistent");
    }
    return conflict;
  }

  private static PublicMarketSignalV1 typedSignal(
      SxbParticipantMarketContextSignalViewV1T value, int index) {
    if (value == null) {
      throw invalid("participant typed sourceSignal[" + index + "] is missing");
    }
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            preciseInt(value.getSchemaVersion(), "sourceSignal.schemaVersion"),
            preciseInt(
                value.getCanonicalEncodingVersion(), "sourceSignal.canonicalEncodingVersion"),
            PublicMarketSignalKindV1.valueOf(requireText(value.getKind(), "sourceSignal.kind")),
            requireText(value.getSourceId(), "sourceSignal.sourceId"),
            value.getSourceDay(),
            requireText(value.getMarketId(), "sourceSignal.marketId"),
            requireText(value.getFactionId(), "sourceSignal.factionId"),
            Optional.ofNullable(value.getRelatedCommodityId()),
            RatePpm.ofPpm(value.getAttentionDeltaPpm()),
            RateBps.ofMinorUnits(value.getPressureDeltaBps()),
            RatePpm.ofUnitInterval(value.getFactionActivationPpm()),
            RatePpm.ofUnitInterval(value.getLiquidityReductionPpm()),
            RatePpm.ofUnitInterval(value.getSourceWeightPpm()),
            optionalPpm(value.getHasCapacityLossPpm(), value.getCapacityLossPpm()),
            optionalPpm(value.getHasOutputLossPpm(), value.getOutputLossPpm()),
            optionalPpm(value.getHasRouteDisruptionPpm(), value.getRouteDisruptionPpm()),
            optionalPpm(value.getHasMarketAccessLossPpm(), value.getMarketAccessLossPpm()),
            optionalBps(value.getHasExpectedDamageBps(), value.getExpectedDamageBps()),
            optionalPpm(value.getHasWarIntensityPpm(), value.getWarIntensityPpm()),
            value.getExpiresAfterDays());
    if (!signal
        .sourceHash()
        .equals(requireHash(value.getSourceHash(), "sourceSignal.sourceHash"))) {
      throw invalid("participant typed sourceSignal hash is inconsistent");
    }
    return signal;
  }

  private static void validateRelations(
      ParticipantOpenInput open,
      ParticipantFlowStateV1 state,
      ParticipantFlowPolicyV1 policy,
      ConflictAdaptationStateV1 conflict) {
    if (!open.instrumentId().equals(state.instrumentId())
        || !open.instrumentId().equals(conflict.instrumentId())
        || open.dayId() != state.dayId()
        || open.dayId() != conflict.dayId()
        || !open.generationId().equals(state.sourceGeneration())
        || !open.participantStateHash().equals(state.stateHash())
        || open.participantPolicyVersion() != policy.participantPolicyVersion()
        || !state.participantModelVersion().equals(policy.modelVersion())
        || !state.lastPolicyHash().equals(policy.policyHash())) {
      throw invalid("participant typed context identities or hashes disagree");
    }
  }

  private static Optional<RatePpm> optionalPpm(boolean present, long value) {
    return present ? Optional.of(RatePpm.ofUnitInterval(value)) : Optional.<RatePpm>empty();
  }

  private static Optional<RateBps> optionalBps(boolean present, long value) {
    return present ? Optional.of(RateBps.ofMinorUnits(value)) : Optional.<RateBps>empty();
  }

  private static int preciseInt(long value, String label) {
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw invalid(label + " exceeds int range");
    }
    return (int) value;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw invalid(label + " must be non-empty text");
    }
    return value;
  }

  private static String requireHash(String value, String label) {
    String checked = requireText(value, label);
    if (checked.length() != 64) {
      throw invalid(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < checked.length(); index++) {
      char current = checked.charAt(index);
      if (!(current >= '0' && current <= '9') && !(current >= 'a' && current <= 'f')) {
        throw invalid(label + " must be a lower-case SHA-256 value");
      }
    }
    return checked;
  }

  private static IllegalArgumentException invalid(String message) {
    return new IllegalArgumentException(message);
  }

  private static IllegalArgumentException invalid(String message, RuntimeException cause) {
    return new IllegalArgumentException(message, cause);
  }
}
