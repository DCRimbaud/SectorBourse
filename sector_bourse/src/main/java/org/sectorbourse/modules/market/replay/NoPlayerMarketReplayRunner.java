/*
 * 职责：确定性无人市场重播跑步者。 跑步者使用注入的参与者计算器并仅生成不可变的日/跑步 总结。它不消耗玩家订单、账本、预订、游戏 API、保存、UI、网络或 适配器状态。物理保存和进程崩溃行为不在这种类型的证据范围内。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 * 重放：相同输入必须产生相同 hash/快照；不访问正式存档或真实游戏进程。
 */
package org.sectorbourse.modules.market.replay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.FundamentalPriceAnchorPortV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.VolatilityState;
import org.sectorbourse.contracts.market.allocation.TickAllocationCurveV1;
import org.sectorbourse.contracts.market.allocation.TickAllocationPolicyV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDaySummaryV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDefinitionV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayDaySummaryV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayFixtureV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayResultV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayTraceRowV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayTraceSinkV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationEntryV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationPortV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationRequestV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowCalculatorV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;

/**
 * 确定性无人市场重播跑步者。
 *
 * <p>跑步者使用注入的参与者计算器并仅生成不可变的日/跑步 总结。它不消耗玩家订单、账本、预订、游戏 API、保存、UI、网络或 适配器状态。物理保存和进程崩溃行为不在这种类型的证据范围内。
 */
public final class NoPlayerMarketReplayRunner {
  private static final long PRESSURE_CAP_BPS = 5000000L;
  private static final long TEMPORARY_IMPACT_CAP_BPS = 2000000L;
  private static final long PRESSURE_TO_MARK_DENOMINATOR = 1000000L;
  private static final ThreadLocal<MessageDigest> SHA_256 =
      new ThreadLocal<MessageDigest>() {
        @Override
        protected MessageDigest initialValue() {
          try {
            return MessageDigest.getInstance("SHA-256");
          } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
          }
        }
      };

  private final ParticipantFlowCalculatorV1 participantCalculator;
  private final ParticipantDayAccumulationPortV1 participantDayAccumulator;
  private final NoPlayerMarketReplayExecutionPolicy executionPolicy;
  private final NoPlayerMarketReplayTraceSinkV1 traceSink;
  private final FundamentalPriceAnchorPortV1 fundamentalPriceAnchor;

  /**
   * 创建一个重放运行器，仅当两个注入端口时才启用并行仪器工作 通过他们的标记合约宣传线程安全。
   *
   * @param participantCalculator 确定性参与者流端口
   * @param participantDayAccumulator 全天参与者聚合端口
   * @param fundamentalPriceAnchor Rust 基本面价格锚端口
   */
  public NoPlayerMarketReplayRunner(
      ParticipantFlowCalculatorV1 participantCalculator,
      ParticipantDayAccumulationPortV1 participantDayAccumulator,
      FundamentalPriceAnchorPortV1 fundamentalPriceAnchor) {
    this(
        participantCalculator,
        participantDayAccumulator,
        selectDefaultExecutionPolicy(participantCalculator, participantDayAccumulator),
        NoPlayerMarketReplayTraceSinkV1.none(),
        fundamentalPriceAnchor);
  }

  /**
   * 创建具有显式调度策略的重播运行器。
   *
   * @param participantCalculator 确定性参与者流端口
   * @param participantDayAccumulator 全天参与者聚合端口
   * @param executionPolicy 调度策略；并行模式需要线程安全端口
   * @param fundamentalPriceAnchor Rust 基本面价格锚端口
   */
  public NoPlayerMarketReplayRunner(
      ParticipantFlowCalculatorV1 participantCalculator,
      ParticipantDayAccumulationPortV1 participantDayAccumulator,
      NoPlayerMarketReplayExecutionPolicy executionPolicy,
      FundamentalPriceAnchorPortV1 fundamentalPriceAnchor) {
    this(
        participantCalculator,
        participantDayAccumulator,
        executionPolicy,
        NoPlayerMarketReplayTraceSinkV1.none(),
        fundamentalPriceAnchor);
  }

  /**
   * 创建一个带只读训练特征接收端口的离线回放运行器。
   *
   * @param participantCalculator 确定性参与者流端口
   * @param participantDayAccumulator 全天参与者聚合端口
   * @param executionPolicy 调度策略；并行模式需要线程安全端口
   * @param traceSink 只读训练特征接收端
   * @param fundamentalPriceAnchor Rust 基本面价格锚端口
   */
  public NoPlayerMarketReplayRunner(
      ParticipantFlowCalculatorV1 participantCalculator,
      ParticipantDayAccumulationPortV1 participantDayAccumulator,
      NoPlayerMarketReplayExecutionPolicy executionPolicy,
      NoPlayerMarketReplayTraceSinkV1 traceSink,
      FundamentalPriceAnchorPortV1 fundamentalPriceAnchor) {
    this.participantCalculator =
        Objects.requireNonNull(participantCalculator, "participantCalculator");
    this.participantDayAccumulator =
        Objects.requireNonNull(participantDayAccumulator, "participantDayAccumulator");
    this.executionPolicy = Objects.requireNonNull(executionPolicy, "executionPolicy");
    this.traceSink = Objects.requireNonNull(traceSink, "traceSink");
    this.fundamentalPriceAnchor =
        Objects.requireNonNull(fundamentalPriceAnchor, "fundamentalPriceAnchor");
  }

  /**
   * 执行一次完整的确定性无人重放。
   *
   * @param fixture 不可变的重放装置
   * @return 完整的一天和运行摘要与稳定的哈希值
   * @throws NullPointerException 如果 {@code fixture} 是 {@code null}
   * @throws IllegalArgumentException 如果重播关系未通过内部验证
   * @throws ArithmeticException 如果检查重放算术溢出
   */
  public NoPlayerMarketReplayResultV1 run(NoPlayerMarketReplayFixtureV1 fixture) {
    Objects.requireNonNull(fixture, "fixture");
    List<NoPlayerMarketInstrumentDefinitionV1> instruments = fixture.instruments();
    List<ParticipantEventInputV1> events = fixture.events();
    List<ReplayInstrumentState> states = initialState(fixture, instruments);
    List<NoPlayerMarketReplayDaySummaryV1> daySummaries =
        new ArrayList<NoPlayerMarketReplayDaySummaryV1>(fixture.days());
    for (int day = 0; day < fixture.days(); day++) {
      List<NoPlayerMarketInstrumentDaySummaryV1> instrumentSummaries =
          replayInstrumentDays(fixture, events, states, day);
      NoPlayerMarketReplayDaySummaryV1 daySummary =
          NoPlayerMarketReplayDaySummaryV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              day,
              instrumentSummaries);
      daySummaries.add(daySummary);
      for (ReplayInstrumentState state : states) {
        state.previousDaySummaryHash = Optional.of(daySummary.dayHash());
      }
    }
    int totalTicks = states.size() * fixture.days() * fixture.ticksPerDay();
    return NoPlayerMarketReplayResultV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        fixture.fixtureHash(),
        states.size(),
        totalTicks,
        aggregateCoverageHash(daySummaries),
        daySummaries);
  }

  private List<NoPlayerMarketInstrumentDaySummaryV1> replayInstrumentDays(
      NoPlayerMarketReplayFixtureV1 fixture,
      List<ParticipantEventInputV1> events,
      List<ReplayInstrumentState> states,
      int dayId) {
    if (traceSink != NoPlayerMarketReplayTraceSinkV1.none()
        || executionPolicy == NoPlayerMarketReplayExecutionPolicy.SEQUENTIAL
        || states.size() < 2
        || Runtime.getRuntime().availableProcessors() < 2) {
      List<NoPlayerMarketInstrumentDaySummaryV1> summaries =
          new ArrayList<NoPlayerMarketInstrumentDaySummaryV1>(states.size());
      for (ReplayInstrumentState state : states) {
        summaries.add(replayDay(fixture, events, state, dayId));
      }
      return summaries;
    }
    return IntStream.range(0, states.size())
        .parallel()
        .mapToObj(index -> replayDay(fixture, events, states.get(index), dayId))
        .collect(Collectors.toList());
  }

  static NoPlayerMarketReplayExecutionPolicy selectDefaultExecutionPolicy(
      ParticipantFlowCalculatorV1 participantCalculator,
      ParticipantDayAccumulationPortV1 participantDayAccumulator) {
    Objects.requireNonNull(participantCalculator, "participantCalculator");
    Objects.requireNonNull(participantDayAccumulator, "participantDayAccumulator");
    return participantCalculator.supportsParallelProjection()
            && participantDayAccumulator.supportsParallelAccumulation()
        ? NoPlayerMarketReplayExecutionPolicy.INSTRUMENT_PARALLEL
        : NoPlayerMarketReplayExecutionPolicy.SEQUENTIAL;
  }

  private List<ReplayInstrumentState> initialState(
      NoPlayerMarketReplayFixtureV1 fixture,
      List<NoPlayerMarketInstrumentDefinitionV1> instruments) {
    List<ReplayInstrumentState> states = new ArrayList<ReplayInstrumentState>(instruments.size());
    int index = 0;
    for (NoPlayerMarketInstrumentDefinitionV1 definition : instruments) {
      long signal = replaySignal(fixture.seed(), definition.instrumentId(), 0L, index);
      long attention = clampUnit(200000L + Math.abs(signal % 300000L));
      long sentiment = clampSigned(signal * 2L, RatePpm.MAX_PPM);
      ParticipantFlowStateV1 participantState =
          ParticipantFlowStateV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              definition.instrumentId(),
              0L,
              0L,
              fixture.participantPolicy().modelVersion(),
              fixture.generationId(),
              RatePpm.ofUnitInterval(attention),
              RatePpm.ofPpm(sentiment),
              RatePpm.ofPpm(-sentiment / 3L),
              RatePpm.ofUnitInterval(500000L),
              RatePpm.ofUnitInterval(250000L),
              fixture.participantPolicy().factionBudgetCapUnits(),
              RatePpm.ofUnitInterval(500000L),
              RateBps.ofMinorUnits(0L),
              RatePpm.ofUnitInterval(250000L),
              RatePpm.ofUnitInterval(150000L),
              fixture.participantPolicy().policyHash());
      ImpactState impactState =
          ImpactState.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              definition.instrumentId(),
              RateBps.ofMinorUnits(0L),
              RateBps.ofMinorUnits(PRESSURE_CAP_BPS),
              RateBps.ofMinorUnits(0L),
              RateBps.ofMinorUnits(PRESSURE_CAP_BPS),
              Optional.empty(),
              Optional.empty(),
              0L,
              0L,
              MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
              0L);
      states.add(
          new ReplayInstrumentState(
              definition,
              index,
              participantState,
              impactState,
              definition.initialCleanMark(),
              MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
              MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
              Optional.empty(),
              0L));
      index++;
    }
    return states;
  }

  private NoPlayerMarketInstrumentDaySummaryV1 replayDay(
      NoPlayerMarketReplayFixtureV1 fixture,
      List<ParticipantEventInputV1> events,
      ReplayInstrumentState state,
      int dayId) {
    NoPlayerMarketInstrumentDefinitionV1 definition = state.definition;
    int instrumentIndex = state.instrumentIndex;
    TickAllocationPolicyV1 allocationPolicy =
        TickAllocationPolicyV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            definition.instrumentId(),
            dayId,
            fixture.generationId(),
            fixture.ticksPerDay(),
            1L,
            TickAllocationPolicyV1.SUPPORTED_CDF_ALGORITHM_VERSION,
            fixture.seed() ^ (long) instrumentIndex,
            fixture.tickShareFactor());
    Quantity playerBudget =
        Quantity.ofUnits(
            FixedPointMath.mulDivFloor(
                definition.baseDailyActivityUnits().units(),
                definition.playerParticipationPpm().ppm(),
                RatePpm.RATIO_DENOMINATOR));
    TickAllocationCurveV1 curve = TickAllocationCurveV1.derive(allocationPolicy, playerBudget);
    ParticipantEventInputV1 firstEvent = findEvent(events, definition.instrumentId(), dayId, 0L);
    Price openingCleanMark = state.cleanMark;
    MarketBaseSnapshot firstBase = createBase(fixture, state, definition, dayId, 0, firstEvent);
    String firstBasePreviousHash = firstBase.previousMarketBaseSnapshotHash();
    String firstParticipantPreviousHash = state.previousSnapshotHash;
    ParticipantOpenInput openInput = createOpenInput(fixture, definition, state, firstBase, dayId);
    String firstImpactStateHash = state.impactState.impactStateHash();
    LiquidityDayState openingDayState =
        LiquidityDayState.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            definition.instrumentId(),
            dayId,
            fixture.generationId(),
            1L,
            fixture.configHash(),
            openInput.inputId(),
            openInput.inputHash(),
            definition.baseDailyActivityUnits(),
            fixture.ticksPerDay(),
            allocationPolicy.tickAllocationPolicyVersion(),
            allocationPolicy.policyHash(),
            curve.tickCumulativeBudget(),
            curve.tickBudget(),
            curve.curveHash(),
            definition.playerParticipationPpm(),
            playerBudget,
            Quantity.ofUnits(0L),
            zeroQuantities(fixture.ticksPerDay()),
            0L,
            0L,
            0L);
    List<Quantity> tickBudgets = openingDayState.tickBudget();
    LiquidityDayState dayState = openingDayState;
    List<ParticipantDayAccumulationEntryV1> dayEntries =
        new ArrayList<ParticipantDayAccumulationEntryV1>(fixture.ticksPerDay());
    String lastCoverageHash = null;
    long dailyActivityTotal = 0L;
    long retailFlowTotal = 0L;
    long institutionFlowTotal = 0L;
    long factionFlowTotal = 0L;
    long flowPressureTotal = 0L;
    long attentionTotal = 0L;
    long liquidityStressTotal = 0L;
    long eventPressureTotal = 0L;
    int eventCount = 0;
    long remainingSyntheticLiquidity = definition.baseDailyActivityUnits().units();
    MarketBaseSnapshot base = firstBase;
    LiquiditySnapshot lastSnapshot = null;
    for (int tick = 0; tick < fixture.ticksPerDay(); tick++) {
      if (tick > 0) {
        base =
            createBase(
                fixture,
                state,
                definition,
                dayId,
                tick,
                findEvent(events, definition.instrumentId(), dayId, tick));
      }
      ParticipantEventInputV1 event = findEvent(events, definition.instrumentId(), dayId, tick);
      dayState = dayStateAtTick(openingDayState, tick + 1, tick + 1L);
      String taskSetHash = dayState.liquidityDayStateHash();
      String tickInputId = "input-" + definitionFragment(definition) + "-" + dayId + "-" + tick;
      ParticipantFlowRequestV1 request =
          ParticipantFlowRequestV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              tickInputId,
              openInput,
              state.participantState,
              fixture.participantPolicy(),
              Optional.ofNullable(event),
              base.marketBaseSnapshotHash(),
              state.previousSnapshotHash,
              taskSetHash,
              definition.baseDailyActivityUnits(),
              tick);
      ParticipantFlowProjectionV1 projection = participantCalculator.project(request);
      ParticipantTickObservationV1 observation = projection.observation();
      retailFlowTotal =
          FixedPointMath.checkedAdd(retailFlowTotal, observation.retailFlowPpm().ppm());
      institutionFlowTotal =
          FixedPointMath.checkedAdd(institutionFlowTotal, observation.institutionFlowPpm().ppm());
      factionFlowTotal =
          FixedPointMath.checkedAdd(factionFlowTotal, observation.factionFlowPpm().ppm());
      flowPressureTotal =
          FixedPointMath.checkedAdd(flowPressureTotal, observation.flowPressureBps().minorUnits());
      attentionTotal = FixedPointMath.checkedAdd(attentionTotal, observation.attentionPpm().ppm());
      liquidityStressTotal =
          FixedPointMath.checkedAdd(liquidityStressTotal, observation.liquidityStressPpm().ppm());
      if (event != null) {
        eventCount++;
        eventPressureTotal =
            FixedPointMath.checkedAdd(eventPressureTotal, event.pressureDeltaBps().minorUnits());
      }
      dayEntries.add(
          ParticipantDayAccumulationEntryV1.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              observation,
              Optional.ofNullable(event)));
      lastCoverageHash = projection.coverage().coverageHash();
      state.impactState =
          nextImpact(state.impactState, observation, dayId, tick, fixture.ticksPerDay());
      state.cleanMark =
          nextCleanMark(
              fixture,
              state.cleanMark,
              definition.initialCleanMark(),
              observation.flowPressureBps(),
              dayId,
              tick,
              instrumentIndex,
              fundamentalPriceAnchor);
      RateBps effectiveSpread = effectiveSpread(definition, observation, state.impactState);
      Price bid = quantizeBid(state.cleanMark, effectiveSpread, definition.tickSize());
      Price ask = quantizeAsk(state.cleanMark, effectiveSpread, definition.tickSize());
      long activityMultiplier =
          clampSigned(
              1000000L
                  + observation.attentionPpm().ppm() / 10L
                  - observation.liquidityStressPpm().ppm() / 5L,
              2000000L);
      activityMultiplier = Math.max(100000L, activityMultiplier);
      long tickActivity =
          FixedPointMath.mulDivFloor(
              definition.baseDailyActivityUnits().units(),
              activityMultiplier,
              RatePpm.RATIO_DENOMINATOR);
      dailyActivityTotal = checkedActivityTotal(dailyActivityTotal, tickActivity);
      if (event != null) {
        long reduction =
            FixedPointMath.mulDivFloor(
                remainingSyntheticLiquidity,
                event.liquidityReductionPpm().ppm(),
                RatePpm.RATIO_DENOMINATOR);
        remainingSyntheticLiquidity =
            Math.max(0L, FixedPointMath.checkedSubtract(remainingSyntheticLiquidity, reduction));
      }
      state.stateVersion = FixedPointMath.checkedAdd(state.stateVersion, 1L);
      LiquiditySnapshot snapshot =
          LiquiditySnapshot.create(
              MarketSchemaVersions.SCHEMA_VERSION,
              MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
              definition.instrumentId(),
              tick,
              dayId,
              fixture.generationId(),
              state.cleanMark,
              bid,
              ask,
              definition.baseSpreadBps(),
              effectiveSpread,
              definition.lotSizeUnits(),
              definition.baseDailyActivityUnits(),
              tickBudgets.get(tick),
              playerBudget,
              Quantity.ofUnits(0L),
              state.impactState.permanentImpact(),
              RateBps.ofMinorUnits(TEMPORARY_IMPACT_CAP_BPS),
              state.impactState.permanentImpactCapBps(),
              state.impactState.inventoryPressureBps(),
              state.impactState.inventoryPressureCapBps(),
              state.impactState.stateVersion(),
              state.impactState.impactStateHash(),
              1L,
              fixture.configHash(),
              base.marketBaseSnapshotHash(),
              openInput.inputId(),
              openInput.inputHash(),
              projection.liquidityInput().inputId(),
              projection.liquidityInput().inputHash(),
              state.stateVersion);
      state.previousBaseHash = base.marketBaseSnapshotHash();
      state.previousSnapshotHash = snapshot.snapshotHash();
      lastSnapshot = snapshot;
    }
    requireClosedNoPlayerDay(dayState, fixture.ticksPerDay());
    ParticipantDayAccumulationRequestV1 accumulationRequest =
        ParticipantDayAccumulationRequestV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            state.participantState,
            fixture.participantPolicy(),
            dayEntries);
    state.participantState = participantDayAccumulator.accumulate(accumulationRequest);
    NoPlayerMarketInstrumentDaySummaryV1 summary =
        NoPlayerMarketInstrumentDaySummaryV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            definition.instrumentId(),
            definition.instrumentKind(),
            openingCleanMark,
            state.cleanMark,
            lastSnapshot.bid(),
            lastSnapshot.ask(),
            Quantity.ofUnits(dailyActivityTotal),
            playerBudget,
            Quantity.ofUnits(0L),
            0L,
            dayState.liquidityDayStateHash(),
            dayState.tickCursor(),
            dayState.tickConsumed(),
            Quantity.ofUnits(remainingSyntheticLiquidity),
            lastCoverageHash,
            lastSnapshot.snapshotHash(),
            state.previousBaseHash,
            firstImpactStateHash,
            state.impactState.impactStateHash(),
            firstBasePreviousHash,
            firstParticipantPreviousHash);
    traceSink.accept(
        NoPlayerMarketReplayTraceRowV1.create(
            fixture.generationId(),
            fixture.seed(),
            dayId,
            definition.instrumentId(),
            openingCleanMark,
            state.cleanMark,
            lastSnapshot.bid(),
            lastSnapshot.ask(),
            Quantity.ofUnits(dailyActivityTotal),
            Quantity.ofUnits(remainingSyntheticLiquidity),
            retailFlowTotal,
            institutionFlowTotal,
            factionFlowTotal,
            flowPressureTotal,
            attentionTotal,
            liquidityStressTotal,
            eventCount,
            eventPressureTotal));
    return summary;
  }

  private static LiquidityDayState dayStateAtTick(
      LiquidityDayState opening, long nextTick, long stateVersion) {
    return opening.withProgress(Quantity.ofUnits(0L), nextTick, 0L, stateVersion);
  }

  private static MarketBaseSnapshot createBase(
      NoPlayerMarketReplayFixtureV1 fixture,
      ReplayInstrumentState state,
      NoPlayerMarketInstrumentDefinitionV1 definition,
      int dayId,
      int tick,
      ParticipantEventInputV1 event) {
    List<String> tags =
        event == null
            ? Collections.<String>emptyList()
            : Collections.singletonList("PARTICIPANT_EVENT");
    VolatilityState volatility =
        state.impactState.inventoryPressureBps().minorUnits() == 0L
            ? VolatilityState.NORMAL
            : VolatilityState.HIGH;
    return MarketBaseSnapshot.create(
        definition.instrumentId(),
        definition.instrumentSpecHash(),
        dayId,
        tick,
        fixture.generationId(),
        state.cleanMark,
        volatility,
        tags,
        InstrumentAvailability.TRADABLE,
        state.previousBaseHash);
  }

  private static ParticipantOpenInput createOpenInput(
      NoPlayerMarketReplayFixtureV1 fixture,
      NoPlayerMarketInstrumentDefinitionV1 definition,
      ReplayInstrumentState state,
      MarketBaseSnapshot firstBase,
      int dayId) {
    long signal = replaySignal(fixture.seed(), definition.instrumentId(), dayId, 1);
    return ParticipantOpenInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "open-" + definitionFragment(definition) + "-" + dayId,
        definition.instrumentId(),
        definition.instrumentSpecHash(),
        dayId,
        fixture.generationId(),
        fixture.seed(),
        fixture.configHash(),
        fixture.participantPolicy().participantPolicyVersion(),
        dayId,
        state.participantState.stateHash(),
        state.previousDaySummaryHash,
        firstBase.marketBaseSnapshotHash(),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(signal / 4L),
        RatePpm.ofPpm(-signal / 5L),
        RatePpm.ofPpm(signal / 7L),
        definition.playerParticipationPpm(),
        clampParticipation(definition.playerParticipationPpm().ppm() + Math.abs(signal) / 8L),
        clampParticipation(definition.playerParticipationPpm().ppm() + Math.abs(signal) / 10L),
        RateBps.ofMinorUnits(signal / 100L),
        RatePpm.ofUnitInterval(clampUnit(state.participantState.retailAttentionPpm().ppm())),
        RatePpm.ofUnitInterval(
            clampUnit(
                Math.abs(signal) / 2L
                    + state.impactState.inventoryPressureBps().minorUnits() / 20L)),
        Quantity.ofUnits(definition.baseDailyActivityUnits().units() / 20L),
        DataQuality.VALID);
  }

  static ImpactState nextImpact(
      ImpactState before,
      ParticipantTickObservationV1 observation,
      int dayId,
      int tick,
      int ticksPerDay) {
    long target = observation.flowPressureBps().minorUnits();
    long blended =
        FixedPointMath.checkedAdd(before.inventoryPressureBps().minorUnits(), target) / 2L;
    long pressure =
        Math.max(
            -before.inventoryPressureCapBps().minorUnits(),
            Math.min(blended, before.inventoryPressureCapBps().minorUnits()));
    long globalTick =
        FixedPointMath.checkedAdd(FixedPointMath.checkedMultiply(dayId, (long) ticksPerDay), tick);
    return ImpactState.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        before.instrumentId(),
        before.permanentImpact(),
        before.permanentImpactCapBps(),
        RateBps.ofMinorUnits(pressure),
        before.inventoryPressureCapBps(),
        Optional.empty(),
        Optional.empty(),
        globalTick,
        0L,
        before.mathAlgorithmVersion(),
        FixedPointMath.checkedAdd(before.stateVersion(), 1L));
  }

  private static Price nextCleanMark(
      NoPlayerMarketReplayFixtureV1 fixture,
      Price current,
      Price anchor,
      RateBps pressure,
      int dayId,
      int tick,
      int instrumentIndex,
      FundamentalPriceAnchorPortV1 fundamentalPriceAnchor) {
    long flowDelta =
        mulDivHalfAway(current.raw(), pressure.minorUnits(), PRESSURE_TO_MARK_DENOMINATOR);
    long reversion =
        FixedPointMath.checkedSubtract(
            fundamentalPriceAnchor.convergeTowardAnchor(current, anchor).raw(), current.raw());
    long pulse =
        mulDivHalfAway(
            current.raw(),
            replaySignal(fixture.seed() + instrumentIndex, "price", dayId, tick) / 50L,
            RatePpm.RATIO_DENOMINATOR);
    long raw =
        FixedPointMath.checkedAdd(
            current.raw(), FixedPointMath.checkedAdd(flowDelta, reversion + pulse));
    return Price.ofRaw(Math.max(1L, Math.min(raw, Price.MAX_RAW)));
  }

  private static RateBps effectiveSpread(
      NoPlayerMarketInstrumentDefinitionV1 definition,
      ParticipantTickObservationV1 observation,
      ImpactState impactState) {
    long stressAddon = observation.liquidityStressPpm().ppm() / 100L;
    long pressureAddon = Math.abs(impactState.inventoryPressureBps().minorUnits()) / 8L;
    long raw =
        FixedPointMath.checkedAdd(
            definition.baseSpreadBps().minorUnits(),
            FixedPointMath.checkedAdd(stressAddon, pressureAddon));
    return RateBps.ofMinorUnits(Math.min(raw, RateBps.MAX_MINOR_UNITS));
  }

  private static Price quantizeBid(Price mark, RateBps spread, Price tickSize) {
    long halfSpread =
        Math.max(
            mulDivHalfAway(tickSize.raw(), 1L, 2L),
            mulDivHalfAway(mark.raw(), spread.minorUnits(), 200000000L));
    long unquantized = Math.max(tickSize.raw(), mark.raw() - halfSpread);
    long raw = (unquantized / tickSize.raw()) * tickSize.raw();
    return Price.ofRaw(Math.max(tickSize.raw(), raw));
  }

  private static Price quantizeAsk(Price mark, RateBps spread, Price tickSize) {
    long halfSpread =
        Math.max(
            mulDivHalfAway(tickSize.raw(), 1L, 2L),
            mulDivHalfAway(mark.raw(), spread.minorUnits(), 200000000L));
    long unquantized = FixedPointMath.checkedAdd(mark.raw(), halfSpread);
    long raw = ((unquantized + tickSize.raw() - 1L) / tickSize.raw()) * tickSize.raw();
    return Price.ofRaw(Math.min(Price.MAX_RAW, Math.max(raw, mark.raw())));
  }

  private static List<Quantity> zeroQuantities(int count) {
    List<Quantity> values = new ArrayList<Quantity>(count);
    for (int index = 0; index < count; index++) {
      values.add(Quantity.ofUnits(0L));
    }
    return values;
  }

  private static ParticipantEventInputV1 findEvent(
      List<ParticipantEventInputV1> events, String instrumentId, long dayId, long tick) {
    for (ParticipantEventInputV1 event : events) {
      if (event.instrumentId().equals(instrumentId)
          && event.dayId() == dayId
          && event.tick() == tick) {
        return event;
      }
    }
    return null;
  }

  private static long checkedActivityTotal(long current, long increment) {
    try {
      return Math.min(Quantity.MAX_UNITS, FixedPointMath.checkedAdd(current, increment));
    } catch (ArithmeticException exception) {
      return Quantity.MAX_UNITS;
    }
  }

  private static void requireClosedNoPlayerDay(LiquidityDayState dayState, int ticksPerDay) {
    if (dayState.tickCursor() != ticksPerDay
        || dayState.dailyPlayerConsumed().units() != 0L
        || dayState.lastCommittedFillSeq() != 0L) {
      throw new IllegalStateException("no-player day did not close at zero consumption");
    }
    long consumedTotal = 0L;
    for (Quantity consumed : dayState.tickConsumed()) {
      consumedTotal = FixedPointMath.checkedAdd(consumedTotal, consumed.units());
    }
    if (consumedTotal != 0L) {
      throw new IllegalStateException("no-player day has non-zero tick consumption");
    }
    List<Quantity> cumulative = dayState.tickCumulativeBudget();
    List<Quantity> budgets = dayState.tickBudget();
    long budgetTotal = 0L;
    for (Quantity budget : budgets) {
      budgetTotal = FixedPointMath.checkedAdd(budgetTotal, budget.units());
    }
    if (cumulative.isEmpty()
        || cumulative.get(cumulative.size() - 1).units() != dayState.dailyPlayerBudget().units()
        || budgetTotal != dayState.dailyPlayerBudget().units()) {
      throw new IllegalStateException("no-player daily budget arrays are not conserved");
    }
  }

  private static String definitionFragment(NoPlayerMarketInstrumentDefinitionV1 definition) {
    return definition.definitionHash().substring(0, 12);
  }

  private static long replaySignal(long seed, String key, long first, long second) {
    MessageDigest digest = SHA_256.get();
    digest.reset();
    digest.update("NO_PLAYER_REPLAY_SIGNAL_V1".getBytes(StandardCharsets.UTF_8));
    updateLong(digest, seed);
    digest.update(key.getBytes(StandardCharsets.UTF_8));
    updateLong(digest, first);
    updateLong(digest, second);
    byte[] value = digest.digest();
    long signal = 0L;
    for (int index = 0; index < 7; index++) {
      signal = (signal << 8) | (value[index] & 0xffL);
    }
    return (signal % 200001L) - 100000L;
  }

  private static String aggregateCoverageHash(List<NoPlayerMarketReplayDaySummaryV1> daySummaries) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update("NO_PLAYER_REPLAY_COVERAGE_V1".getBytes(StandardCharsets.UTF_8));
      for (NoPlayerMarketReplayDaySummaryV1 day : daySummaries) {
        for (NoPlayerMarketInstrumentDaySummaryV1 instrument : day.instrumentSummaries()) {
          byte[] hash = dayHashBytes(instrument.participantCoverageHash());
          digest.update(hash);
        }
      }
      return lowerHex(digest.digest());
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static byte[] dayHashBytes(String value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream(32);
    for (int index = 0; index < value.length(); index += 2) {
      output.write((hexNibble(value.charAt(index)) << 4) | hexNibble(value.charAt(index + 1)));
    }
    return output.toByteArray();
  }

  private static int hexNibble(char value) {
    if (value >= '0' && value <= '9') {
      return value - '0';
    }
    return value - 'a' + 10;
  }

  private static String lowerHex(byte[] bytes) {
    char[] alphabet = "0123456789abcdef".toCharArray();
    StringBuilder result = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      int unsigned = value & 0xff;
      result.append(alphabet[unsigned >>> 4]);
      result.append(alphabet[unsigned & 0x0f]);
    }
    return result.toString();
  }

  private static void updateLong(MessageDigest digest, long value) {
    for (int shift = 56; shift >= 0; shift -= 8) {
      digest.update((byte) (value >>> shift));
    }
  }

  private static long clampUnit(long value) {
    return Math.max(0L, Math.min(value, RatePpm.UNIT_INTERVAL_MAX_PPM));
  }

  private static long clampSigned(long value, long cap) {
    return Math.max(-cap, Math.min(value, cap));
  }

  private static RatePpm clampParticipation(long value) {
    return RatePpm.ofUnitInterval(clampUnit(value));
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
