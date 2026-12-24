/*
 * 职责：把已提交参与者上下文转发给无状态 Rust ABI65 typed 操作，并消费不可变归因视图。
 * 边界：只映射原始字段、校验生成结果和映射 DTO，不筛选活动来源、不排序、不计算加权压力。
 * 失败语义：原生调用或畸形协议直接失败，禁止在本地重算排序、取整或返回部分视图。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp065ProjectParticipantAttributionRequestV1T;
import sxb.protocol.SxbParticipantAttributionModelViewV1T;
import sxb.protocol.SxbParticipantAttributionSignalRequestV1T;
import sxb.protocol.SxbParticipantAttributionSourceViewV1T;

/** 参与者市场归因投影的 Starsector Rust 端口。 */
final class StarsectorParticipantAttributionProjectionV1 {
  private static final int EXPIRES_AFTER_DAYS_MAX = 30;

  static final StarsectorParticipantAttributionProjectionV1 INSTANCE =
      new StarsectorParticipantAttributionProjectionV1(
          StarsectorParticipantAttributionProjectionV1::invokeTyped);

  private final Function<
          SxbOp065ProjectParticipantAttributionRequestV1T, SxbParticipantAttributionModelViewV1T>
      nativeCall;

  StarsectorParticipantAttributionProjectionV1(
      Function<
              SxbOp065ProjectParticipantAttributionRequestV1T,
              SxbParticipantAttributionModelViewV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ViewV1 project(ParticipantMarketContextV1 context, long gameDay) {
    Objects.requireNonNull(context, "context");
    return validate(nativeCall.apply(request(context, gameDay)));
  }

  static SxbOp065ProjectParticipantAttributionRequestV1T request(
      ParticipantMarketContextV1 context, long gameDay) {
    Objects.requireNonNull(context, "context");
    ParticipantOpenInput open = context.openInput();
    ParticipantFlowStateV1 flow = context.flowState();
    ConflictAdaptationStateV1 conflict = context.conflictState();
    List<PublicMarketSignalV1> signals = context.sourceSignals();
    SxbParticipantAttributionSignalRequestV1T[] signalValues =
        new SxbParticipantAttributionSignalRequestV1T[signals.size()];
    for (int index = 0; index < signals.size(); index++) {
      PublicMarketSignalV1 signal = signals.get(index);
      SxbParticipantAttributionSignalRequestV1T target =
          new SxbParticipantAttributionSignalRequestV1T();
      target.setKind(signal.kind().name());
      target.setSourceDay(signal.sourceDay());
      target.setMarketId(signal.marketId());
      target.setRelatedCommodityId(signal.relatedCommodityId().orElse(null));
      target.setPressureDeltaBps(signal.pressureDeltaBps().minorUnits());
      target.setAttentionDeltaPpm(signal.attentionDeltaPpm().ppm());
      target.setSourceWeightPpm(signal.sourceWeightPpm().ppm());
      target.setExpiresAfterDays(signal.expiresAfterDays());
      target.setSourceHash(signal.sourceHash());
      signalValues[index] = target;
    }
    SxbOp065ProjectParticipantAttributionRequestV1T request =
        new SxbOp065ProjectParticipantAttributionRequestV1T();
    request.setInstrumentId(open.instrumentId());
    request.setGameDay(gameDay);
    request.setRetailFlowPpm(open.retailActivityDeltaPpm().ppm());
    request.setInstitutionFlowPpm(open.institutionActivityDeltaPpm().ppm());
    request.setFactionFlowPpm(open.factionActivityDeltaPpm().ppm());
    request.setRetailParticipationPpm(open.retailParticipationPpm().ppm());
    request.setInstitutionParticipationPpm(open.institutionParticipationPpm().ppm());
    request.setFactionParticipationPpm(open.factionParticipationPpm().ppm());
    request.setExternalFlowPressureBps(open.externalFlowPressureBps().minorUnits());
    request.setAttentionPpm(open.attentionPpm().ppm());
    request.setLiquidityStressPpm(open.liquidityStressPpm().ppm());
    request.setBorrowSupplyHintUnits(open.borrowSupplyHintUnits().units());
    request.setRetailSentimentPpm(flow.retailSentimentPpm().ppm());
    request.setInstitutionValuationGapPpm(flow.institutionValuationGapPpm().ppm());
    request.setInstitutionTargetExposurePpm(flow.institutionTargetExposurePpm().ppm());
    request.setFactionStrategicPressureBps(flow.factionStrategicPressureBps().minorUnits());
    request.setWarIntensityPpm(conflict.warIntensityPpm().ppm());
    request.setExpectedWarRiskBps(conflict.expectedWarRiskBps().minorUnits());
    request.setWarAdaptationPpm(conflict.warAdaptationPpm().ppm());
    request.setWarFatiguePpm(conflict.warFatiguePpm().ppm());
    request.setMaterialDamageSurpriseBps(conflict.materialDamageSurpriseBps().minorUnits());
    request.setSourceSignals(signalValues);
    return request;
  }

  static ViewV1 validate(SxbParticipantAttributionModelViewV1T model) {
    if (model == null) {
      throw new IllegalStateException("participant attribution model is null");
    }
    String instrumentId = requiredNonEmptyString(model.getInstrumentId(), "instrumentId");
    long gameDay = requiredNonNegativeLong(model.getGameDay(), "gameDay");
    long activeSourceCount =
        requiredNonNegativeLong(model.getActiveSourceCount(), "activeSourceCount");
    SxbParticipantAttributionSourceViewV1T[] rawSources = model.getSources();
    if (rawSources == null) {
      throw new IllegalStateException("participant attribution sources are missing");
    }
    List<SourceV1> sources = new ArrayList<SourceV1>(rawSources.length);
    for (SxbParticipantAttributionSourceViewV1T rawSource : rawSources) {
      sources.add(validateSource(rawSource));
    }
    if (activeSourceCount < rawSources.length) {
      throw new IllegalStateException(
          "participant attribution active count is smaller than visible sources");
    }
    return new ViewV1(
        instrumentId,
        gameDay,
        model.getRetailFlowPpm(),
        model.getInstitutionFlowPpm(),
        model.getFactionFlowPpm(),
        model.getRetailParticipationPpm(),
        model.getInstitutionParticipationPpm(),
        model.getFactionParticipationPpm(),
        model.getExternalFlowPressureBps(),
        model.getAttentionPpm(),
        model.getLiquidityStressPpm(),
        model.getBorrowSupplyHintUnits(),
        model.getRetailSentimentPpm(),
        model.getInstitutionValuationGapPpm(),
        model.getInstitutionTargetExposurePpm(),
        model.getFactionStrategicPressureBps(),
        model.getWarIntensityPpm(),
        model.getExpectedWarRiskBps(),
        model.getWarAdaptationPpm(),
        model.getWarFatiguePpm(),
        model.getMaterialDamageSurpriseBps(),
        activeSourceCount,
        sources);
  }

  private static SourceV1 validateSource(SxbParticipantAttributionSourceViewV1T source) {
    if (source == null) {
      throw new IllegalStateException("participant attribution source is null");
    }
    String kindText = requiredNonEmptyString(source.getKind(), "kind");
    PublicMarketSignalKindV1 kind;
    try {
      kind = PublicMarketSignalKindV1.valueOf(kindText);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("participant attribution source kind is unknown", failure);
    }
    String related = source.getRelatedCommodityId();
    String relatedCommodityId;
    if (related == null) {
      relatedCommodityId = "";
    } else if (!related.isEmpty()) {
      relatedCommodityId = related;
    } else {
      throw new IllegalStateException("participant attribution related commodity id is malformed");
    }
    long expiresAfterDays = source.getExpiresAfterDays();
    if (expiresAfterDays < 0L || expiresAfterDays > EXPIRES_AFTER_DAYS_MAX) {
      throw new IllegalStateException("participant attribution expiry is outside supported range");
    }
    return new SourceV1(
        kind,
        requiredNonNegativeLong(source.getSourceDay(), "sourceDay"),
        requiredNonEmptyString(source.getMarketId(), "marketId"),
        relatedCommodityId,
        source.getPressureDeltaBps(),
        source.getEffectivePressureDeltaBps(),
        source.getAttentionDeltaPpm(),
        source.getSourceWeightPpm(),
        (int) expiresAfterDays);
  }

  private static long requiredNonNegativeLong(long value, String field) {
    if (value < 0L) {
      throw new IllegalStateException(
          "participant attribution field must be non-negative: " + field);
    }
    return value;
  }

  private static String requiredNonEmptyString(String value, String field) {
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException(
          "participant attribution field is not a non-empty string: " + field);
    }
    return value;
  }

  private static SxbParticipantAttributionModelViewV1T invokeTyped(
      SxbOp065ProjectParticipantAttributionRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_PARTICIPANT_ATTRIBUTION,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "participant-attribution:" + request.getInstrumentId() + ":" + request.getGameDay());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp065(response).getModel();
  }

  /** Rust committed context 对应的不可变归因视图。 */
  static final class ViewV1 {
    private final String instrumentId;
    private final long gameDay;
    private final long retailFlowPpm;
    private final long institutionFlowPpm;
    private final long factionFlowPpm;
    private final long retailParticipationPpm;
    private final long institutionParticipationPpm;
    private final long factionParticipationPpm;
    private final long externalFlowPressureBps;
    private final long attentionPpm;
    private final long liquidityStressPpm;
    private final long borrowSupplyHintUnits;
    private final long retailSentimentPpm;
    private final long institutionValuationGapPpm;
    private final long institutionTargetExposurePpm;
    private final long factionStrategicPressureBps;
    private final long warIntensityPpm;
    private final long expectedWarRiskBps;
    private final long warAdaptationPpm;
    private final long warFatiguePpm;
    private final long materialDamageSurpriseBps;
    private final long activeSourceCount;
    private final List<SourceV1> sources;

    private ViewV1(
        String instrumentId,
        long gameDay,
        long retailFlowPpm,
        long institutionFlowPpm,
        long factionFlowPpm,
        long retailParticipationPpm,
        long institutionParticipationPpm,
        long factionParticipationPpm,
        long externalFlowPressureBps,
        long attentionPpm,
        long liquidityStressPpm,
        long borrowSupplyHintUnits,
        long retailSentimentPpm,
        long institutionValuationGapPpm,
        long institutionTargetExposurePpm,
        long factionStrategicPressureBps,
        long warIntensityPpm,
        long expectedWarRiskBps,
        long warAdaptationPpm,
        long warFatiguePpm,
        long materialDamageSurpriseBps,
        long activeSourceCount,
        List<SourceV1> sources) {
      this.instrumentId = instrumentId;
      this.gameDay = gameDay;
      this.retailFlowPpm = retailFlowPpm;
      this.institutionFlowPpm = institutionFlowPpm;
      this.factionFlowPpm = factionFlowPpm;
      this.retailParticipationPpm = retailParticipationPpm;
      this.institutionParticipationPpm = institutionParticipationPpm;
      this.factionParticipationPpm = factionParticipationPpm;
      this.externalFlowPressureBps = externalFlowPressureBps;
      this.attentionPpm = attentionPpm;
      this.liquidityStressPpm = liquidityStressPpm;
      this.borrowSupplyHintUnits = borrowSupplyHintUnits;
      this.retailSentimentPpm = retailSentimentPpm;
      this.institutionValuationGapPpm = institutionValuationGapPpm;
      this.institutionTargetExposurePpm = institutionTargetExposurePpm;
      this.factionStrategicPressureBps = factionStrategicPressureBps;
      this.warIntensityPpm = warIntensityPpm;
      this.expectedWarRiskBps = expectedWarRiskBps;
      this.warAdaptationPpm = warAdaptationPpm;
      this.warFatiguePpm = warFatiguePpm;
      this.materialDamageSurpriseBps = materialDamageSurpriseBps;
      this.activeSourceCount = activeSourceCount;
      this.sources = Collections.unmodifiableList(new ArrayList<SourceV1>(sources));
    }

    String instrumentId() {
      return instrumentId;
    }

    long gameDay() {
      return gameDay;
    }

    long retailFlowPpm() {
      return retailFlowPpm;
    }

    long institutionFlowPpm() {
      return institutionFlowPpm;
    }

    long factionFlowPpm() {
      return factionFlowPpm;
    }

    long retailParticipationPpm() {
      return retailParticipationPpm;
    }

    long institutionParticipationPpm() {
      return institutionParticipationPpm;
    }

    long factionParticipationPpm() {
      return factionParticipationPpm;
    }

    long externalFlowPressureBps() {
      return externalFlowPressureBps;
    }

    long attentionPpm() {
      return attentionPpm;
    }

    long liquidityStressPpm() {
      return liquidityStressPpm;
    }

    long borrowSupplyHintUnits() {
      return borrowSupplyHintUnits;
    }

    long retailSentimentPpm() {
      return retailSentimentPpm;
    }

    long institutionValuationGapPpm() {
      return institutionValuationGapPpm;
    }

    long institutionTargetExposurePpm() {
      return institutionTargetExposurePpm;
    }

    long factionStrategicPressureBps() {
      return factionStrategicPressureBps;
    }

    long warIntensityPpm() {
      return warIntensityPpm;
    }

    long expectedWarRiskBps() {
      return expectedWarRiskBps;
    }

    long warAdaptationPpm() {
      return warAdaptationPpm;
    }

    long warFatiguePpm() {
      return warFatiguePpm;
    }

    long materialDamageSurpriseBps() {
      return materialDamageSurpriseBps;
    }

    long activeSourceCount() {
      return activeSourceCount;
    }

    List<SourceV1> sources() {
      return sources;
    }
  }

  /** 一个公开来源的 Rust 只读归因投影。 */
  static final class SourceV1 {
    private final PublicMarketSignalKindV1 kind;
    private final long sourceDay;
    private final String marketId;
    private final String relatedCommodityId;
    private final long pressureDeltaBps;
    private final long effectivePressureDeltaBps;
    private final long attentionDeltaPpm;
    private final long sourceWeightPpm;
    private final int expiresAfterDays;

    private SourceV1(
        PublicMarketSignalKindV1 kind,
        long sourceDay,
        String marketId,
        String relatedCommodityId,
        long pressureDeltaBps,
        long effectivePressureDeltaBps,
        long attentionDeltaPpm,
        long sourceWeightPpm,
        int expiresAfterDays) {
      this.kind = kind;
      this.sourceDay = sourceDay;
      this.marketId = marketId;
      this.relatedCommodityId = relatedCommodityId;
      this.pressureDeltaBps = pressureDeltaBps;
      this.effectivePressureDeltaBps = effectivePressureDeltaBps;
      this.attentionDeltaPpm = attentionDeltaPpm;
      this.sourceWeightPpm = sourceWeightPpm;
      this.expiresAfterDays = expiresAfterDays;
    }

    PublicMarketSignalKindV1 kind() {
      return kind;
    }

    long sourceDay() {
      return sourceDay;
    }

    String marketId() {
      return marketId;
    }

    String relatedCommodityId() {
      return relatedCommodityId;
    }

    long pressureDeltaBps() {
      return pressureDeltaBps;
    }

    long effectivePressureDeltaBps() {
      return effectivePressureDeltaBps;
    }

    long attentionDeltaPpm() {
      return attentionDeltaPpm;
    }

    long sourceWeightPpm() {
      return sourceWeightPpm;
    }

    int expiresAfterDays() {
      return expiresAfterDays;
    }
  }
}
