/*
 * 职责：为纯 Java 离线重放测试保留已冻结的参与者日累积 oracle。
 * 边界：只存在于测试源码，不进入生产 JAR，也不访问游戏或存档。
 */
package org.sectorbourse.testfixtures;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationEntryV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationPortV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationRequestV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;

/** 测试专用参与者日累积独立实现。 */
public final class TestParticipantDayAccumulatorV1 implements ParticipantDayAccumulationPortV1 {
  /** 无状态测试单例。 */
  public static final TestParticipantDayAccumulatorV1 INSTANCE =
      new TestParticipantDayAccumulatorV1();

  private static final long FLOW_TARGET_DIVISOR = 20L;

  private TestParticipantDayAccumulatorV1() {}

  @Override
  public boolean supportsParallelAccumulation() {
    return true;
  }

  @Override
  public ParticipantFlowStateV1 accumulate(ParticipantDayAccumulationRequestV1 request) {
    Objects.requireNonNull(request, "request");
    ParticipantFlowStateV1 opening = request.openingState();
    ParticipantFlowPolicyV1 policy = request.policy();
    List<ParticipantDayAccumulationEntryV1> entries = request.entries();
    long count = entries.size();
    long attentionTotal = 0L;
    long institutionFlowTotal = 0L;
    long factionFlowTotal = 0L;
    long eventPressureTotal = 0L;
    for (ParticipantDayAccumulationEntryV1 entry : entries) {
      ParticipantTickObservationV1 observation = entry.observation();
      attentionTotal = FixedPointMath.checkedAdd(attentionTotal, observation.attentionPpm().ppm());
      institutionFlowTotal =
          FixedPointMath.checkedAdd(institutionFlowTotal, observation.institutionFlowPpm().ppm());
      factionFlowTotal =
          FixedPointMath.checkedAdd(factionFlowTotal, observation.factionFlowPpm().ppm());
      if (entry.eventInput().isPresent()) {
        ParticipantEventInputV1 event = entry.eventInput().get();
        eventPressureTotal =
            FixedPointMath.checkedAdd(eventPressureTotal, event.pressureDeltaBps().minorUnits());
      }
    }
    long averageAttention = attentionTotal / count;
    long averageInstitutionFlow = institutionFlowTotal / count;
    long averageFactionFlow = factionFlowTotal / count;
    long averageEventPressure = eventPressureTotal / count;
    long externalDelta =
        FixedPointMath.checkedSubtract(
            opening.externalSavingsRatePpm().ppm(), opening.externalWithdrawalRatePpm().ppm());
    long scaledExternalDelta =
        mulDivHalfAway(
            externalDelta, policy.externalFlowInfluencePpm().ppm(), RatePpm.RATIO_DENOMINATOR);
    long sentiment =
        clampSigned(
            FixedPointMath.checkedAdd(opening.retailSentimentPpm().ppm(), scaledExternalDelta),
            RatePpm.MAX_PPM);
    long target =
        clampUnit(
            FixedPointMath.checkedAdd(
                opening.institutionTargetExposurePpm().ppm(),
                averageInstitutionFlow / FLOW_TARGET_DIVISOR));
    long strategicTarget =
        clampUnit(
            FixedPointMath.checkedAdd(
                opening.factionStrategicTargetPpm().ppm(),
                averageFactionFlow / FLOW_TARGET_DIVISOR));
    long strategicPressure =
        clampSigned(
            FixedPointMath.checkedAdd(
                opening.factionStrategicPressureBps().minorUnits(), averageEventPressure),
            RateBps.MAX_MINOR_UNITS);
    long rebalanceRate =
        Math.min(
            opening.institutionRebalanceRatePpm().ppm(),
            policy.institutionRebalanceRateCapPpm().ppm());
    long factionBudget =
        Math.min(opening.factionBudgetUnits().units(), policy.factionBudgetCapUnits().units());
    return ParticipantFlowStateV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        opening.instrumentId(),
        FixedPointMath.checkedAdd(opening.dayId(), 1L),
        FixedPointMath.checkedAdd(opening.stateVersion(), 1L),
        policy.modelVersion(),
        opening.sourceGeneration(),
        RatePpm.ofUnitInterval(averageAttention),
        RatePpm.ofPpm(sentiment),
        opening.institutionValuationGapPpm(),
        RatePpm.ofUnitInterval(target),
        RatePpm.ofUnitInterval(rebalanceRate),
        Quantity.ofUnits(factionBudget),
        RatePpm.ofUnitInterval(strategicTarget),
        RateBps.ofMinorUnits(strategicPressure),
        opening.externalSavingsRatePpm(),
        opening.externalWithdrawalRatePpm(),
        policy.policyHash());
  }

  private static long clampUnit(long value) {
    return Math.max(0L, Math.min(value, RatePpm.UNIT_INTERVAL_MAX_PPM));
  }

  private static long clampSigned(long value, long cap) {
    return Math.max(-cap, Math.min(value, cap));
  }

  private static long mulDivHalfAway(long left, long right, long denominator) {
    if (denominator <= 0L) {
      throw new ArithmeticException("DENOMINATOR_NOT_POSITIVE");
    }
    long product = Math.multiplyExact(left, right);
    boolean negative = product < 0L;
    long magnitude = negative ? -product : product;
    long quotient = magnitude / denominator;
    long remainder = magnitude % denominator;
    if (remainder >= denominator - remainder) {
      quotient = Math.addExact(quotient, 1L);
    }
    return negative ? -quotient : quotient;
  }
}
