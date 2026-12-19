/*
 * 文件职责：把生产公开信号转换为统一参与者开盘输入、状态、策略和 tick 零投影。
 * 输入输出：市场/公司稳定身份、基础量和公开信号批次输入；完整参与者投影输出。
 * 不变量：所有子对象使用同一 generation、标的、日期和策略；tick 固定为零。
 * 边界：不读取游戏 API、不拥有报价、账户、订单或持久化。
 */
package org.sectorbourse.modules.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.participant.ConflictAdaptationEnginePortV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowCalculatorV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanPortV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalInterpreterPortV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 将公开信号确定性地绑定为市场 tick 零参与者输入。 */
public final class ParticipantMarketBootstrapServiceV1 {
  private final PublicMarketSignalInterpreterPortV1 signalInterpreter;
  private final ParticipantFlowCalculatorV1 flowCalculator;
  private final ConflictAdaptationEnginePortV1 conflictEngine;
  private final ParticipantMarketDayPlanPortV1 dayPlanPort;

  /** 使用显式 Rust 信号解释端口创建 fail-closed bootstrap 服务。 */
  public ParticipantMarketBootstrapServiceV1(
      PublicMarketSignalInterpreterPortV1 signalInterpreter) {
    this(
        signalInterpreter,
        ParticipantFlowCalculatorV1.unbound(),
        ConflictAdaptationEnginePortV1.unbound(),
        ParticipantMarketDayPlanPortV1.unbound());
  }

  /** 使用显式 Rust 信号解释与参与者流计算端口创建 fail-closed bootstrap 服务。 */
  public ParticipantMarketBootstrapServiceV1(
      PublicMarketSignalInterpreterPortV1 signalInterpreter,
      ParticipantFlowCalculatorV1 flowCalculator) {
    this(
        signalInterpreter,
        flowCalculator,
        ConflictAdaptationEnginePortV1.unbound(),
        ParticipantMarketDayPlanPortV1.unbound());
  }

  /** 使用显式 Rust 信号解释、参与者流计算与冲突适应端口创建 bootstrap 服务。 */
  public ParticipantMarketBootstrapServiceV1(
      PublicMarketSignalInterpreterPortV1 signalInterpreter,
      ParticipantFlowCalculatorV1 flowCalculator,
      ConflictAdaptationEnginePortV1 conflictEngine) {
    this(
        signalInterpreter,
        flowCalculator,
        conflictEngine,
        ParticipantMarketDayPlanPortV1.unbound());
  }

  /** 使用显式 Rust 信号解释、参与流、冲突适应与日初规划端口创建 bootstrap 服务。 */
  public ParticipantMarketBootstrapServiceV1(
      PublicMarketSignalInterpreterPortV1 signalInterpreter,
      ParticipantFlowCalculatorV1 flowCalculator,
      ConflictAdaptationEnginePortV1 conflictEngine,
      ParticipantMarketDayPlanPortV1 dayPlanPort) {
    this.signalInterpreter = Objects.requireNonNull(signalInterpreter, "signalInterpreter");
    this.flowCalculator = Objects.requireNonNull(flowCalculator, "flowCalculator");
    this.conflictEngine = Objects.requireNonNull(conflictEngine, "conflictEngine");
    this.dayPlanPort = Objects.requireNonNull(dayPlanPort, "dayPlanPort");
  }

  /**
   * 创建一个完整的 tick 零参与者投影。
   *
   * @param generationId 十位代际身份
   * @param instrumentId 标的身份
   * @param dayId 游戏日
   * @param seed 确定性种子
   * @param sharesOutstandingUnits 公司总股本
   * @param syntheticActivityUnits 当日基础活动
   * @param instrumentSpecHash 公司/工具证据哈希
   * @param marketOpenBaseHash 市场开盘基准哈希
   * @param previousDaySummaryHash 可选前日摘要
   * @param previousLiquiditySnapshotHash 上一真实快照或创世哨兵
   * @param signalBatch 已映射到该标的的公开信号
   * @return 完整参与者输入和投影
   */
  public ResultV1 create(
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
      PublicMarketSignalBatchV1 signalBatch,
      Optional<ParticipantMarketContextV1> previousContext) {
    return create(
        generationId,
        instrumentId,
        dayId,
        seed,
        sharesOutstandingUnits,
        syntheticActivityUnits,
        instrumentSpecHash,
        marketOpenBaseHash,
        previousDaySummaryHash,
        previousLiquiditySnapshotHash,
        Optional.of(Objects.requireNonNull(signalBatch, "signalBatch")),
        previousContext);
  }

  /**
   * 创建可没有活动公开信号的 tick 零参与者投影。
   *
   * @param signalBatch 当前有效公开信号；没有证据时为空，不得伪造来源
   * @param previousContext 可选上一已提交参与者上下文，允许跨多个游戏日
   * @return 完整参与者输入和投影
   */
  public ResultV1 create(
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
    Objects.requireNonNull(signalBatch, "signalBatch");
    Objects.requireNonNull(previousContext, "previousContext");
    if (signalBatch.isPresent() && !instrumentId.equals(signalBatch.get().instrumentId())) {
      throw new IllegalArgumentException("signal batch instrument differs from request");
    }
    if (sharesOutstandingUnits <= 0L || syntheticActivityUnits <= 0L) {
      throw new IllegalArgumentException(
          "share and synthetic activity quantities must be positive");
    }
    if (previousContext.isPresent()
        && (!instrumentId.equals(previousContext.get().openInput().instrumentId())
            || dayId <= previousContext.get().openInput().dayId()
            || !generationId.equals(previousContext.get().openInput().generationId()))) {
      throw new IllegalArgumentException(
          "previous participant context must be an earlier market day for the same instrument");
    }
    ParticipantFlowPolicyV1 policy = dayPlanPort.currentDefaultPolicy();
    List<PublicMarketSignalV1> sourceSignals =
        signalBatch.isPresent()
            ? signalBatch.get().signals()
            : Collections.<PublicMarketSignalV1>emptyList();
    List<PublicMarketSignalV1> previousSignals =
        previousContext.isPresent()
            ? previousContext.get().sourceSignals()
            : Collections.<PublicMarketSignalV1>emptyList();
    List<Integer> selectedIndices =
        dayPlanPort.selectCurrentSignals(dayId, previousSignals, sourceSignals);
    List<PublicMarketSignalV1> currentSignals =
        new ArrayList<PublicMarketSignalV1>(selectedIndices.size());
    for (Integer selectedIndex : selectedIndices) {
      int index = selectedIndex == null ? -1 : selectedIndex.intValue();
      if (index < 0 || index >= sourceSignals.size()) {
        throw new IllegalStateException("participant signal selection index is out of range");
      }
      currentSignals.add(sourceSignals.get(index));
    }
    ParticipantEventInputV1 event = null;
    if (!currentSignals.isEmpty()) {
      event =
          signalInterpreter
              .interpret(
                  instrumentId,
                  dayId,
                  0L,
                  new PublicMarketSignalBatchV1(instrumentId, currentSignals))
              .orElse(null);
    }
    ParticipantMarketDayPlanV1 dayPlan =
        dayPlanPort.plan(
            generationId,
            instrumentId,
            dayId,
            seed,
            sharesOutstandingUnits,
            instrumentSpecHash,
            policy.participantPolicyVersion(),
            policy.modelVersion(),
            policy.policyHash(),
            marketOpenBaseHash,
            previousDaySummaryHash,
            previousContext,
            Optional.ofNullable(event));
    ParticipantFlowStateV1 state = dayPlan.state();
    ParticipantOpenInput open = dayPlan.openInput();
    String tickInputId = dayPlan.tickInputId();
    ParticipantFlowRequestV1 request =
        ParticipantFlowRequestV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            tickInputId,
            open,
            state,
            policy,
            Optional.ofNullable(event),
            marketOpenBaseHash,
            previousLiquiditySnapshotHash,
            marketOpenBaseHash,
            Quantity.ofUnits(syntheticActivityUnits),
            0L);
    ParticipantFlowProjectionV1 projection = flowCalculator.project(request);
    ConflictAdaptationPolicyV1 conflictPolicy = ConflictAdaptationPolicyV1.currentDefault();
    ConflictAdaptationStateV1 conflictState =
        previousContext.isPresent()
            ? conflictEngine.advance(
                previousContext.get().conflictState(), conflictPolicy, dayId, sourceSignals)
            : conflictEngine.initialize(conflictPolicy, instrumentId, dayId, sourceSignals);
    ParticipantMarketContextV1 context =
        ParticipantMarketContextV1.create(open, state, policy, conflictState, sourceSignals);
    return new ResultV1(open, state, policy, event, projection, context);
  }

  /** 一个完整 tick 零参与者投影及其不可变来源。 */
  public static final class ResultV1 {
    private final ParticipantOpenInput openInput;
    private final ParticipantFlowStateV1 state;
    private final ParticipantFlowPolicyV1 policy;
    private final Optional<ParticipantEventInputV1> eventInput;
    private final ParticipantFlowProjectionV1 projection;
    private final ParticipantMarketContextV1 context;

    private ResultV1(
        ParticipantOpenInput openInput,
        ParticipantFlowStateV1 state,
        ParticipantFlowPolicyV1 policy,
        ParticipantEventInputV1 eventInput,
        ParticipantFlowProjectionV1 projection,
        ParticipantMarketContextV1 context) {
      this.openInput = Objects.requireNonNull(openInput, "openInput");
      this.state = Objects.requireNonNull(state, "state");
      this.policy = Objects.requireNonNull(policy, "policy");
      this.eventInput = Optional.ofNullable(eventInput);
      this.projection = Objects.requireNonNull(projection, "projection");
      this.context = Objects.requireNonNull(context, "context");
    }

    public ParticipantOpenInput openInput() {
      return openInput;
    }

    public ParticipantFlowStateV1 state() {
      return state;
    }

    public ParticipantFlowPolicyV1 policy() {
      return policy;
    }

    public Optional<ParticipantEventInputV1> eventInput() {
      return eventInput;
    }

    public ParticipantFlowProjectionV1 projection() {
      return projection;
    }

    public ParticipantLiquidityInput liquidityInput() {
      return projection.liquidityInput();
    }

    public ParticipantMarketContextV1 context() {
      return context;
    }
  }
}
