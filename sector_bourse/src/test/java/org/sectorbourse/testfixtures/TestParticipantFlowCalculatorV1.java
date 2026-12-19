/*
 * 职责：聚合参与者策略模型的确定性整数实现。 该引擎生成政策观察结果和一个现有的 。它 不拥有玩家流动性预算、库存压力真相、账户、现金、托管、订单、 或坚持。
 * 边界：保持契约内依赖、确定性输出和不可变边界，不访问 UI、游戏 API 或外部持久化。
 * 计算：参与者流量按稳定 tick/顺序累积；重复输入、覆盖缺口和溢出必须显式拒绝。
 */
package org.sectorbourse.testfixtures;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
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

/** 测试专用参与者流计算独立实现。 */
public final class TestParticipantFlowCalculatorV1 implements ParticipantFlowCalculatorV1 {
  private static final long NEUTRAL_EXPOSURE_PPM = 500000L;
  private static final List<ParticipantClassV1> ALL_CLASSES =
      Arrays.asList(
          ParticipantClassV1.RETAIL,
          ParticipantClassV1.INSTITUTION,
          ParticipantClassV1.FACTION_FUND);

  /** 无状态测试单例。 */
  public static final TestParticipantFlowCalculatorV1 INSTANCE =
      new TestParticipantFlowCalculatorV1();

  private final TestParticipantDeterministicSignalPortV1 signalPort =
      TestParticipantDeterministicSignalPortV1.INSTANCE;

  private TestParticipantFlowCalculatorV1() {}

  /** {@inheritDoc} */
  @Override
  public boolean supportsParallelProjection() {
    return true;
  }

  /**
   * 预测一个确定性聚合参与者刻度。
   *
   * @param request 不可变的参与者流请求
   * @return 观察、覆盖范围和03流动性输入
   * @throws NullPointerException 如果 {@code request} 是 {@code null}
   * @throws IllegalArgumentException 如果请求不一致
   */
  @Override
  public ParticipantFlowProjectionV1 project(ParticipantFlowRequestV1 request) {
    Objects.requireNonNull(request, "request");
    ParticipantOpenInput open = request.openInput();
    ParticipantFlowStateV1 state = request.state();
    ParticipantFlowPolicyV1 policy = request.policy();
    Optional<ParticipantEventInputV1> optionalEvent = request.eventInput();
    ParticipantEventInputV1 event = optionalEvent.orElse(null);

    TestParticipantDeterministicSignalPortV1.Channels channelSignals =
        signalPort.channels(policy.policyHash(), open.instrumentId(), open.dayId(), request.tick());
    long retailNoise = channelSignals.retailNoisePpm();
    long institutionNoise = channelSignals.institutionNoisePpm();
    long attentionNoise = channelSignals.attentionNoisePpm();

    RatePpm retailFlow = retailFlow(state, policy, retailNoise);
    RatePpm institutionFlow = institutionFlow(state, policy, institutionNoise);
    RatePpm factionFlow = factionFlow(state, policy, event, request.syntheticActivityUnits());
    RateBps pressure = flowPressure(policy, retailFlow, institutionFlow, factionFlow, event);
    RatePpm attention = attention(state, event, attentionNoise);
    RatePpm stress = liquidityStress(policy, retailFlow, institutionFlow, factionFlow, event);
    RatePpm retailParticipation = participation(open.retailParticipationPpm(), retailFlow);
    RatePpm institutionParticipation =
        participation(open.institutionParticipationPpm(), institutionFlow);
    RatePpm factionParticipation = participation(open.factionParticipationPpm(), factionFlow);

    String coverageId = "coverage-" + open.inputHash().substring(0, 12) + "-" + request.tick();
    ParticipantCoverageV1 coverage =
        ParticipantCoverageV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            coverageId,
            open.instrumentId(),
            open.dayId(),
            request.tick(),
            open.generationId(),
            ALL_CLASSES,
            event == null ? 0 : 1,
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
    ParticipantLiquidityInput liquidityInput =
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
            policy.participantPolicyVersion(),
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
    return ParticipantFlowProjectionV1.create(observation, coverage, liquidityInput);
  }

  private static RatePpm retailFlow(
      ParticipantFlowStateV1 state, ParticipantFlowPolicyV1 policy, long noise) {
    long sentimentComponent =
        mulDivHalfAway(
            state.retailSentimentPpm().ppm(),
            state.retailAttentionPpm().ppm(),
            RatePpm.RATIO_DENOMINATOR);
    long weighted =
        mulDivHalfAway(
            sentimentComponent, policy.retailSentimentWeightPpm().ppm(), RatePpm.RATIO_DENOMINATOR);
    return RatePpm.ofPpm(clampSigned(weighted + noise, RatePpm.MAX_PPM));
  }

  private static RatePpm institutionFlow(
      ParticipantFlowStateV1 state, ParticipantFlowPolicyV1 policy, long noise) {
    long targetGap =
        FixedPointMath.checkedAdd(
            FixedPointMath.checkedSubtract(
                state.institutionTargetExposurePpm().ppm(), NEUTRAL_EXPOSURE_PPM),
            state.institutionValuationGapPpm().ppm() / 4L);
    long cappedGap = clampSigned(targetGap, RatePpm.UNIT_INTERVAL_MAX_PPM);
    long rate =
        Math.min(
            state.institutionRebalanceRatePpm().ppm(),
            policy.institutionRebalanceRateCapPpm().ppm());
    long rebalanced = mulDivHalfAway(cappedGap, rate, RatePpm.RATIO_DENOMINATOR);
    long weighted =
        mulDivHalfAway(
            rebalanced, policy.institutionRebalanceWeightPpm().ppm(), RatePpm.RATIO_DENOMINATOR);
    return RatePpm.ofPpm(clampSigned(weighted + noise / 4L, RatePpm.MAX_PPM));
  }

  private static RatePpm factionFlow(
      ParticipantFlowStateV1 state,
      ParticipantFlowPolicyV1 policy,
      ParticipantEventInputV1 event,
      Quantity syntheticActivityUnits) {
    if (event == null) {
      return RatePpm.ofPpm(0L);
    }
    long target =
        FixedPointMath.checkedSubtract(
            state.factionStrategicTargetPpm().ppm(), NEUTRAL_EXPOSURE_PPM);
    long pressureComponent = state.factionStrategicPressureBps().minorUnits() / 100L;
    long requested =
        clampSigned(
            FixedPointMath.checkedAdd(target, pressureComponent), RatePpm.UNIT_INTERVAL_MAX_PPM);
    long active =
        mulDivHalfAway(requested, event.factionActivationPpm().ppm(), RatePpm.RATIO_DENOMINATOR);
    long weighted =
        mulDivHalfAway(
            active, policy.factionActivationWeightPpm().ppm(), RatePpm.RATIO_DENOMINATOR);
    long factionBudget =
        Math.min(state.factionBudgetUnits().units(), policy.factionBudgetCapUnits().units());
    long budgetRatePpm =
        syntheticActivityUnits.units() == 0L
            ? 0L
            : Math.min(
                RatePpm.UNIT_INTERVAL_MAX_PPM,
                FixedPointMath.mulDivFloor(
                    factionBudget, RatePpm.UNIT_INTERVAL_MAX_PPM, syntheticActivityUnits.units()));
    return RatePpm.ofPpm(mulDivHalfAway(weighted, budgetRatePpm, RatePpm.RATIO_DENOMINATOR));
  }

  private static RateBps flowPressure(
      ParticipantFlowPolicyV1 policy,
      RatePpm retailFlow,
      RatePpm institutionFlow,
      RatePpm factionFlow,
      ParticipantEventInputV1 event) {
    long value =
        FixedPointMath.checkedAdd(
            weightedPressure(policy.retailPressureWeightBps(), retailFlow),
            FixedPointMath.checkedAdd(
                weightedPressure(policy.institutionPressureWeightBps(), institutionFlow),
                weightedPressure(policy.factionPressureWeightBps(), factionFlow)));
    if (event != null) {
      value = FixedPointMath.checkedAdd(value, event.pressureDeltaBps().minorUnits());
    }
    return RateBps.ofMinorUnits(clampSigned(value, policy.pressureCapBps().minorUnits()));
  }

  private static long weightedPressure(RateBps weight, RatePpm flow) {
    return mulDivHalfAway(flow.ppm(), weight.minorUnits(), RatePpm.RATIO_DENOMINATOR);
  }

  private static RatePpm attention(
      ParticipantFlowStateV1 state, ParticipantEventInputV1 event, long noise) {
    long value = FixedPointMath.checkedAdd(state.retailAttentionPpm().ppm(), noise / 100L);
    if (event != null) {
      value = FixedPointMath.checkedAdd(value, event.attentionDeltaPpm().ppm());
    }
    return RatePpm.ofUnitInterval(clampUnit(value));
  }

  private static RatePpm liquidityStress(
      ParticipantFlowPolicyV1 policy,
      RatePpm retailFlow,
      RatePpm institutionFlow,
      RatePpm factionFlow,
      ParticipantEventInputV1 event) {
    long value =
        FixedPointMath.checkedAdd(
            policy.baseLiquidityStressPpm().ppm(),
            FixedPointMath.checkedAdd(
                weightedStress(policy.retailStressWeightPpm(), retailFlow),
                FixedPointMath.checkedAdd(
                    weightedStress(policy.institutionStressWeightPpm(), institutionFlow),
                    weightedStress(policy.factionStressWeightPpm(), factionFlow))));
    if (event != null) {
      long eventPressurePpm =
          Math.abs(FixedPointMath.mulDivFloor(event.pressureDeltaBps().minorUnits(), 1L, 100L));
      value = FixedPointMath.checkedAdd(value, eventPressurePpm);
    }
    return RatePpm.ofUnitInterval(Math.min(value, policy.stressCapPpm().ppm()));
  }

  private static long weightedStress(RatePpm weight, RatePpm flow) {
    return mulDivHalfAway(Math.abs(flow.ppm()), weight.ppm(), RatePpm.RATIO_DENOMINATOR);
  }

  private static RatePpm participation(RatePpm base, RatePpm flow) {
    long adjusted = FixedPointMath.checkedAdd(base.ppm(), flow.ppm() / 20L);
    return RatePpm.ofUnitInterval(clampUnit(adjusted));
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
