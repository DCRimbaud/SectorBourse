/*
 * 职责：从已提交参与者 context 和当前市场 tick 生成显式只读的模型时点投影。
 * 边界：这是派生展示投影，不是已持久化的逐 tick 成交、预算或执行真相，也不写回市场状态。
 * 失败语义：context 缺少闭合哈希或输入非法时返回空；调用方显示无模型时点数据。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.market.StarsectorPublicMarketSignalInterpreterPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorParticipantFlowCalculatorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowCalculatorV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalInterpreterPortV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 只读模型时点参与者投影；不代表持久化的逐 tick 事实。 */
public final class ParticipantDerivedTickProjectionV1 {
  private static final PublicMarketSignalInterpreterPortV1 SIGNAL_INTERPRETER =
      StarsectorPublicMarketSignalInterpreterPortV1.INSTANCE;
  private static final ParticipantFlowCalculatorV1 FLOW_CALCULATOR =
      StarsectorParticipantFlowCalculatorV1.INSTANCE;

  private ParticipantDerivedTickProjectionV1() {}

  /**
   * 从当前已提交市场状态生成模型时点投影。
   *
   * @param market 已提交市场状态
   * @return 可显示的派生投影；输入不完整时为空
   */
  public static Optional<ResultV1> project(FillStagedCommitMarketStateV1 market) {
    return project(market, SIGNAL_INTERPRETER);
  }

  static Optional<ResultV1> project(
      FillStagedCommitMarketStateV1 market, PublicMarketSignalInterpreterPortV1 signalInterpreter) {
    Objects.requireNonNull(market, "market");
    if (!market.participantContext().isPresent()) {
      return Optional.empty();
    }
    return project(
        market.participantContext().get(),
        market.snapshot().marketBaseSnapshotHash(),
        market.snapshot().snapshotHash(),
        market.snapshot().baseVolumeAtOpen(),
        market.snapshot().tick(),
        signalInterpreter);
  }

  /**
   * 纯值投影入口，供面板和边界测试使用。
   *
   * @param context 已提交参与者 context
   * @param marketBaseHash 当前市场基础哈希
   * @param previousSnapshotHash 当前已提交快照哈希
   * @param syntheticActivityUnits 当前市场活动量
   * @param tick 当前市场 tick
   * @return 可显示的模型时点投影
   */
  public static Optional<ResultV1> project(
      ParticipantMarketContextV1 context,
      String marketBaseHash,
      String previousSnapshotHash,
      Quantity syntheticActivityUnits,
      long tick) {
    return project(
        context,
        marketBaseHash,
        previousSnapshotHash,
        syntheticActivityUnits,
        tick,
        SIGNAL_INTERPRETER);
  }

  static Optional<ResultV1> project(
      ParticipantMarketContextV1 context,
      String marketBaseHash,
      String previousSnapshotHash,
      Quantity syntheticActivityUnits,
      long tick,
      PublicMarketSignalInterpreterPortV1 signalInterpreter) {
    return project(
        context,
        marketBaseHash,
        previousSnapshotHash,
        syntheticActivityUnits,
        tick,
        signalInterpreter,
        FLOW_CALCULATOR);
  }

  static Optional<ResultV1> project(
      ParticipantMarketContextV1 context,
      String marketBaseHash,
      String previousSnapshotHash,
      Quantity syntheticActivityUnits,
      long tick,
      PublicMarketSignalInterpreterPortV1 signalInterpreter,
      ParticipantFlowCalculatorV1 flowCalculator) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(marketBaseHash, "marketBaseHash");
    Objects.requireNonNull(previousSnapshotHash, "previousSnapshotHash");
    Objects.requireNonNull(syntheticActivityUnits, "syntheticActivityUnits");
    Objects.requireNonNull(signalInterpreter, "signalInterpreter");
    Objects.requireNonNull(flowCalculator, "flowCalculator");
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    ParticipantOpenInput open = context.openInput();
    if (!open.instrumentId().equals(context.flowState().instrumentId())
        || open.dayId() != context.flowState().dayId()
        || !open.generationId().equals(context.flowState().sourceGeneration())) {
      return Optional.empty();
    }
    List<PublicMarketSignalV1> activeSignals = new ArrayList<PublicMarketSignalV1>();
    for (PublicMarketSignalV1 signal : context.sourceSignals()) {
      if (signal.activeOn(open.dayId())) {
        activeSignals.add(signal);
      }
    }
    Optional<ParticipantEventInputV1> event = Optional.empty();
    if (!activeSignals.isEmpty()) {
      PublicMarketSignalBatchV1 batch =
          new PublicMarketSignalBatchV1(open.instrumentId(), activeSignals);
      event = signalInterpreter.interpret(open.instrumentId(), open.dayId(), tick, batch);
    }
    String tickInputId = "derived-" + context.contextHash().substring(0, 24) + "-" + tick;
    try {
      ParticipantFlowRequestV1 request =
          ParticipantFlowRequestV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              tickInputId,
              open,
              context.flowState(),
              context.flowPolicy(),
              event,
              marketBaseHash,
              previousSnapshotHash,
              context.contextHash(),
              syntheticActivityUnits,
              tick);
      return Optional.of(
          new ResultV1(flowCalculator.project(request), activeSignals.size(), event.isPresent()));
    } catch (RuntimeException failure) {
      return Optional.empty();
    }
  }

  /** 一次模型时点投影及其来源计数。 */
  public static final class ResultV1 {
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

    /** 返回参与者流投影。 */
    public ParticipantFlowProjectionV1 projection() {
      return projection;
    }

    /** 返回参与本次模型时点的公开来源数。 */
    public int activeSourceCount() {
      return activeSourceCount;
    }

    /** 返回是否把公开来源事件应用到本次模型时点。 */
    public boolean eventApplied() {
      return eventApplied;
    }
  }
}
