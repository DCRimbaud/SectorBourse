/*
 * 职责：重播运行程序的确定性、零玩家、事件和跨日测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.market.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.allocation.TickAllocationCurveV1;
import org.sectorbourse.contracts.market.allocation.TickAllocationPolicyV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDaySummaryV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDefinitionV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayFixtureV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayResultV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayTraceRowV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayTraceSinkV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowCalculatorV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;
import org.sectorbourse.testfixtures.TestParticipantDayAccumulatorV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;

/** 重播运行程序的确定性、零玩家、事件和跨日测试。 */
class NoPlayerMarketReplayRunnerTest {
  @Test
  void sameSeedReplaysIdenticallyAndDifferentSeedChangesTheRun() {
    NoPlayerMarketReplayRunner runner = runner();
    NoPlayerMarketReplayResultV1 first = runner.run(fixture(42L, 2, 3, false));
    NoPlayerMarketReplayResultV1 second = runner.run(fixture(42L, 2, 3, false));
    NoPlayerMarketReplayResultV1 different = runner.run(fixture(43L, 2, 3, false));

    assertEquals(first.runHash(), second.runHash());
    assertEquals(
        first.daySummaries().get(0).instrumentSummaries().get(0).closingCleanMark(),
        second.daySummaries().get(0).instrumentSummaries().get(0).closingCleanMark());
    assertNotEquals(first.fixtureHash(), different.fixtureHash());
    assertNotEquals(first.runHash(), different.runHash());
    assertNotEquals(
        first.daySummaries().get(0).instrumentSummaries().get(0).closingCleanMark(),
        different.daySummaries().get(0).instrumentSummaries().get(0).closingCleanMark());
  }

  @Test
  void sequentialAndInstrumentParallelPoliciesProduceTheSameRun() {
    NoPlayerMarketReplayFixtureV1 fixture = fixture(42L, 2, 3, true);
    NoPlayerMarketReplayResultV1 sequential = runner().run(fixture);
    NoPlayerMarketReplayResultV1 parallel =
        new NoPlayerMarketReplayRunner(
                TestParticipantFlowCalculatorV1.INSTANCE,
                TestParticipantDayAccumulatorV1.INSTANCE,
                NoPlayerMarketReplayExecutionPolicy.INSTRUMENT_PARALLEL,
                TestFundamentalPriceAnchorOracleV1.INSTANCE)
            .run(fixture);

    assertEquals(sequential.fixtureHash(), parallel.fixtureHash());
    assertEquals(sequential.runHash(), parallel.runHash());
    assertEquals(sequential.participantCoverageHash(), parallel.participantCoverageHash());
    assertEquals(sequential.daySummaries().size(), parallel.daySummaries().size());
    for (int day = 0; day < sequential.daySummaries().size(); day++) {
      assertEquals(
          sequential.daySummaries().get(day).dayHash(), parallel.daySummaries().get(day).dayHash());
    }
  }

  @Test
  void defaultPolicySelectsParallelOnlyForThreadSafePortPairs() {
    TestParticipantDayAccumulatorV1 accumulator = TestParticipantDayAccumulatorV1.INSTANCE;
    assertEquals(
        NoPlayerMarketReplayExecutionPolicy.INSTRUMENT_PARALLEL,
        NoPlayerMarketReplayRunner.selectDefaultExecutionPolicy(
            TestParticipantFlowCalculatorV1.INSTANCE, accumulator));
    assertEquals(
        NoPlayerMarketReplayExecutionPolicy.SEQUENTIAL,
        NoPlayerMarketReplayRunner.selectDefaultExecutionPolicy(
            new RecordingCalculator(TestParticipantFlowCalculatorV1.INSTANCE), accumulator));
  }

  @Test
  void zeroPlayerReplayKeepsBudgetsAndFillSequenceAtZeroAndReferencesPriorDay() {
    NoPlayerMarketReplayResultV1 result = runner().run(fixture(42L, 2, 3, false));

    for (int day = 0; day < result.daySummaries().size(); day++) {
      for (NoPlayerMarketInstrumentDaySummaryV1 summary :
          result.daySummaries().get(day).instrumentSummaries()) {
        assertEquals(0L, summary.dailyPlayerConsumed().units());
        assertEquals(0L, summary.fillSequence());
      }
    }
    NoPlayerMarketInstrumentDaySummaryV1 firstDay =
        result.daySummaries().get(0).instrumentSummaries().get(0);
    NoPlayerMarketInstrumentDaySummaryV1 secondDay =
        result.daySummaries().get(1).instrumentSummaries().get(0);
    assertEquals(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH, firstDay.firstBasePreviousHash());
    assertEquals(
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        firstDay.firstParticipantPreviousLiquidityHash());
    assertEquals(firstDay.finalBaseSnapshotHash(), secondDay.firstBasePreviousHash());
    assertEquals(firstDay.finalSnapshotHash(), secondDay.firstParticipantPreviousLiquidityHash());
    assertEquals(firstDay.finalImpactStateHash(), secondDay.firstImpactStateHash());
  }

  @Test
  void instrumentDaySummaryRejectsAnyPlayerConsumptionOrFillSequence() {
    NoPlayerMarketInstrumentDaySummaryV1 valid =
        runner().run(fixture(42L, 1, 3, false)).daySummaries().get(0).instrumentSummaries().get(0);
    List<Quantity> nonZeroTickConsumed = new ArrayList<Quantity>(valid.closingTickConsumed());
    nonZeroTickConsumed.set(1, Quantity.ofUnits(1L));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            summaryWithNoPlayerState(
                valid, Quantity.ofUnits(1L), valid.fillSequence(), valid.closingTickConsumed()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            summaryWithNoPlayerState(
                valid, valid.dailyPlayerConsumed(), 1L, valid.closingTickConsumed()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            summaryWithNoPlayerState(
                valid, valid.dailyPlayerConsumed(), valid.fillSequence(), nonZeroTickConsumed));
  }

  @Test
  void explicitEventLowersSyntheticLiquidityWithoutChangingFrozenPlayerBudget() {
    NoPlayerMarketReplayResultV1 baseline = runner().run(fixture(42L, 1, 3, false));
    NoPlayerMarketReplayResultV1 evented = runner().run(fixture(42L, 1, 3, true));
    NoPlayerMarketInstrumentDaySummaryV1 baselineSummary =
        baseline.daySummaries().get(0).instrumentSummaries().get(0);
    NoPlayerMarketInstrumentDaySummaryV1 eventedSummary =
        evented.daySummaries().get(0).instrumentSummaries().get(0);

    assertEquals(
        baselineSummary.frozenDailyPlayerBudget(), eventedSummary.frozenDailyPlayerBudget());
    assertTrue(
        eventedSummary.remainingSyntheticLiquidity().units()
            < baselineSummary.remainingSyntheticLiquidity().units());
    assertNotEquals(baselineSummary.finalSnapshotHash(), eventedSummary.finalSnapshotHash());
    assertFalse(evented.participantCoverageHash().isEmpty());
  }

  @Test
  void eventPriceEffectDecaysTowardTheFundamentalAnchor() {
    NoPlayerMarketReplayResultV1 baseline = runner().run(fixture(42L, 3, 1, false));
    NoPlayerMarketReplayResultV1 evented = runner().run(fixture(42L, 3, 1, true));
    NoPlayerMarketInstrumentDaySummaryV1 baselineDayZero =
        baseline.daySummaries().get(0).instrumentSummaries().get(0);
    NoPlayerMarketInstrumentDaySummaryV1 eventedDayZero =
        evented.daySummaries().get(0).instrumentSummaries().get(0);
    NoPlayerMarketInstrumentDaySummaryV1 baselineDayOne =
        baseline.daySummaries().get(1).instrumentSummaries().get(0);
    NoPlayerMarketInstrumentDaySummaryV1 eventedDayOne =
        evented.daySummaries().get(1).instrumentSummaries().get(0);

    long dayZeroEffect =
        eventedDayZero.closingCleanMark().raw() - baselineDayZero.closingCleanMark().raw();
    long dayOneEffect =
        eventedDayOne.closingCleanMark().raw() - baselineDayOne.closingCleanMark().raw();
    assertTrue(dayZeroEffect > 0L);
    assertTrue(dayOneEffect > 0L);
    assertTrue(dayOneEffect < dayZeroEffect);
  }

  @Test
  void optionalTraceSinkExportsFlowFeaturesWithoutChangingRunHash() {
    NoPlayerMarketReplayFixtureV1 fixture = fixture(42L, 2, 3, true);
    NoPlayerMarketReplayResultV1 baseline = runner().run(fixture);
    CollectingTraceSink sink = new CollectingTraceSink();
    NoPlayerMarketReplayRunner tracedRunner =
        new NoPlayerMarketReplayRunner(
            TestParticipantFlowCalculatorV1.INSTANCE,
            TestParticipantDayAccumulatorV1.INSTANCE,
            NoPlayerMarketReplayExecutionPolicy.INSTRUMENT_PARALLEL,
            sink,
            TestFundamentalPriceAnchorOracleV1.INSTANCE);

    NoPlayerMarketReplayResultV1 traced = tracedRunner.run(fixture);
    List<NoPlayerMarketReplayTraceRowV1> rows = sink.rows();

    assertEquals(baseline.runHash(), traced.runHash());
    assertEquals(6, rows.size());
    int eventCount = 0;
    for (NoPlayerMarketReplayTraceRowV1 row : rows) {
      eventCount += row.eventCount();
      assertTrue(row.attentionPpm() >= 0L);
      assertTrue(row.liquidityStressPpm() >= 0L);
      assertTrue(row.openingCleanMark().raw() > 0L);
      assertTrue(row.closingCleanMark().raw() > 0L);
    }
    assertEquals(1, eventCount);
  }

  @Test
  void dayStateAndCoverageHashesBindEveryTickAndCrossDayOpenFence() {
    RecordingCalculator recording =
        new RecordingCalculator(TestParticipantFlowCalculatorV1.INSTANCE);
    NoPlayerMarketReplayRunner runner =
        new NoPlayerMarketReplayRunner(
            recording,
            TestParticipantDayAccumulatorV1.INSTANCE,
            TestFundamentalPriceAnchorOracleV1.INSTANCE);
    NoPlayerMarketReplayFixtureV1 fixture = fixture(42L, 2, 3, true);
    NoPlayerMarketReplayResultV1 result = runner.run(fixture);

    for (int day = 0; day < 2; day++) {
      for (NoPlayerMarketInstrumentDaySummaryV1 summary :
          result.daySummaries().get(day).instrumentSummaries()) {
        String key = key(summary.instrumentId(), day);
        assertEquals(recording.lastCoverageHash(key), summary.participantCoverageHash());
        assertEquals(3, recording.requests(key).size());
        assertEquals(recording.requests(key).get(2).taskSetHash(), summary.closingDayStateHash());
        assertEquals(3L, summary.closingTickCursor());
        assertEquals(0L, summary.dailyPlayerConsumed().units());
        assertEquals(0L, summary.fillSequence());
        for (org.sectorbourse.contracts.market.Quantity consumed : summary.closingTickConsumed()) {
          assertEquals(0L, consumed.units());
        }
      }
    }
    String instrumentId = result.daySummaries().get(1).instrumentSummaries().get(0).instrumentId();
    assertEquals(
        Optional.of(result.daySummaries().get(0).dayHash()),
        recording.requests(key(instrumentId, 1)).get(0).openInput().previousDaySummaryHash());

    List<ParticipantFlowRequestV1> firstDayRequests = recording.requests(key(instrumentId, 0));
    String tickZeroHash = firstDayRequests.get(0).taskSetHash();
    String tickOneHash = firstDayRequests.get(1).taskSetHash();
    String tickTwoHash = firstDayRequests.get(2).taskSetHash();
    assertNotEquals(tickZeroHash, tickOneHash);
    assertNotEquals(tickOneHash, tickTwoHash);
    assertNotEquals(tickZeroHash, tickTwoHash);
    assertEquals(
        tickTwoHash,
        result.daySummaries().get(0).instrumentSummaries().get(0).closingDayStateHash());
    NoPlayerMarketInstrumentDefinitionV1 definition = definition(fixture, instrumentId);
    int instrumentIndex = fixture.instruments().indexOf(definition);
    for (int tick = 0; tick < fixture.ticksPerDay(); tick++) {
      LiquidityDayState expected =
          expectedDayStateAtTick(
              fixture, definition, firstDayRequests.get(0).openInput(), instrumentIndex, 0L, tick);
      assertEquals(tick + 1L, expected.tickCursor());
      assertEquals(tick + 1L, expected.stateVersion());
      assertEquals(expected.liquidityDayStateHash(), firstDayRequests.get(tick).taskSetHash());
    }
  }

  @Test
  void fixtureRejectsCapacityAndWindowOverruns() {
    assertEquals(
        NoPlayerMarketReplayFixtureV1.MAX_DAYS,
        fixture(42L, NoPlayerMarketReplayFixtureV1.MAX_DAYS, 1, false).days());
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture(42L, NoPlayerMarketReplayFixtureV1.MAX_DAYS + 1, 1, false));
    assertThrows(IllegalArgumentException.class, () -> fixtureWithDefinitions(definitions(101, 1)));
    assertThrows(IllegalArgumentException.class, () -> fixtureWithDefinitions(definitions(1, 2)));
  }

  @Test
  void impactDecayTickUsesTheActualTicksPerDay() {
    ImpactState before =
        ImpactState.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            "stock-001",
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(5000000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(5000000L),
            Optional.empty(),
            Optional.empty(),
            0L,
            0L,
            MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
            0L);
    ParticipantTickObservationV1 observation =
        ParticipantTickObservationV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            "stock-001",
            2L,
            3L,
            "0000000001",
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            Quantity.ofUnits(0L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            DataQuality.VALID,
            repeat('9'));

    ImpactState after = NoPlayerMarketReplayRunner.nextImpact(before, observation, 2, 3, 12);

    assertEquals(27L, after.lastDecayTick());
  }

  private static NoPlayerMarketReplayRunner runner() {
    return new NoPlayerMarketReplayRunner(
        TestParticipantFlowCalculatorV1.INSTANCE,
        TestParticipantDayAccumulatorV1.INSTANCE,
        NoPlayerMarketReplayExecutionPolicy.SEQUENTIAL,
        TestFundamentalPriceAnchorOracleV1.INSTANCE);
  }

  private static NoPlayerMarketInstrumentDaySummaryV1 summaryWithNoPlayerState(
      NoPlayerMarketInstrumentDaySummaryV1 source,
      Quantity dailyPlayerConsumed,
      long fillSequence,
      List<Quantity> closingTickConsumed) {
    return NoPlayerMarketInstrumentDaySummaryV1.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        source.instrumentId(),
        source.instrumentKind(),
        source.openingCleanMark(),
        source.closingCleanMark(),
        source.finalBid(),
        source.finalAsk(),
        source.dailyActivityVolume(),
        source.frozenDailyPlayerBudget(),
        dailyPlayerConsumed,
        fillSequence,
        source.closingDayStateHash(),
        source.closingTickCursor(),
        closingTickConsumed,
        source.remainingSyntheticLiquidity(),
        source.participantCoverageHash(),
        source.finalSnapshotHash(),
        source.finalBaseSnapshotHash(),
        source.firstImpactStateHash(),
        source.finalImpactStateHash(),
        source.firstBasePreviousHash(),
        source.firstParticipantPreviousLiquidityHash());
  }

  private static NoPlayerMarketInstrumentDefinitionV1 definition(
      NoPlayerMarketReplayFixtureV1 fixture, String instrumentId) {
    for (NoPlayerMarketInstrumentDefinitionV1 definition : fixture.instruments()) {
      if (definition.instrumentId().equals(instrumentId)) {
        return definition;
      }
    }
    throw new IllegalArgumentException("missing instrument " + instrumentId);
  }

  private static LiquidityDayState expectedDayStateAtTick(
      NoPlayerMarketReplayFixtureV1 fixture,
      NoPlayerMarketInstrumentDefinitionV1 definition,
      ParticipantOpenInput openInput,
      int instrumentIndex,
      long dayId,
      int tick) {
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
    return LiquidityDayState.create(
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
        tick + 1L,
        0L,
        tick + 1L);
  }

  private static List<Quantity> zeroQuantities(int count) {
    List<Quantity> values = new ArrayList<Quantity>(count);
    for (int index = 0; index < count; index++) {
      values.add(Quantity.ofUnits(0L));
    }
    return values;
  }

  private static NoPlayerMarketReplayFixtureV1 fixture(
      long seed, int days, int ticks, boolean event) {
    List<NoPlayerMarketInstrumentDefinitionV1> definitions = definitions(2, 1);
    List<ParticipantEventInputV1> events =
        event
            ? Collections.singletonList(
                ParticipantEventInputV1.create(
                    MarketSchemaVersions.SCHEMA_VERSION,
                    MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                    "event-war",
                    definitions.get(0).instrumentId(),
                    0L,
                    0L,
                    RatePpm.ofPpm(100000L),
                    RateBps.ofMinorUnits(25000L),
                    RatePpm.ofUnitInterval(800000L),
                    RatePpm.ofUnitInterval(200000L)))
            : Collections.<ParticipantEventInputV1>emptyList();
    return NoPlayerMarketReplayFixtureV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture-001",
        seed,
        "0000000001",
        ticks,
        days,
        repeat('7'),
        definitions,
        participantPolicy(),
        RatePpm.ofUnitInterval(500000L),
        events);
  }

  private static NoPlayerMarketReplayFixtureV1 fixtureWithDefinitions(
      List<NoPlayerMarketInstrumentDefinitionV1> definitions) {
    return NoPlayerMarketReplayFixtureV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture-capacity",
        42L,
        "0000000001",
        3,
        1,
        repeat('7'),
        definitions,
        participantPolicy(),
        RatePpm.ofUnitInterval(500000L),
        Collections.<ParticipantEventInputV1>emptyList());
  }

  private static List<NoPlayerMarketInstrumentDefinitionV1> definitions(
      int stockCount, int indexCount) {
    List<NoPlayerMarketInstrumentDefinitionV1> definitions =
        new ArrayList<NoPlayerMarketInstrumentDefinitionV1>(stockCount + indexCount);
    for (int index = 1; index <= stockCount; index++) {
      definitions.add(
          NoPlayerMarketInstrumentDefinitionV1.create(
              "stock-" + threeDigits(index),
              InstrumentKind.STOCK,
              "S" + index,
              Price.ofRaw(100000L + index * 100L),
              Quantity.ofUnits(10L),
              Price.ofRaw(1L),
              Quantity.ofUnits(1000000L),
              RatePpm.ofUnitInterval(200000L),
              RateBps.ofMinorUnits(5000L)));
    }
    for (int index = 1; index <= indexCount; index++) {
      definitions.add(
          NoPlayerMarketInstrumentDefinitionV1.create(
              "index-" + threeDigits(index),
              InstrumentKind.INDEX,
              "I" + index,
              Price.ofRaw(2000000L),
              Quantity.ofUnits(1L),
              Price.ofRaw(10L),
              Quantity.ofUnits(2000000L),
              RatePpm.ofUnitInterval(100000L),
              RateBps.ofMinorUnits(2500L)));
    }
    return definitions;
  }

  private static ParticipantFlowPolicyV1 participantPolicy() {
    return ParticipantFlowPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        1L,
        "participant-flow-v1",
        RatePpm.ofPpm(500000L),
        RatePpm.ofUnitInterval(800000L),
        RatePpm.ofUnitInterval(700000L),
        RateBps.ofMinorUnits(5000L),
        RateBps.ofMinorUnits(4000L),
        RateBps.ofMinorUnits(3000L),
        RateBps.ofMinorUnits(100000L),
        RatePpm.ofUnitInterval(50000L),
        RatePpm.ofUnitInterval(200000L),
        RatePpm.ofUnitInterval(250000L),
        RatePpm.ofUnitInterval(150000L),
        RatePpm.ofUnitInterval(900000L),
        RatePpm.ofUnitInterval(100000L),
        Quantity.ofUnits(10000L),
        RatePpm.ofUnitInterval(100000L));
  }

  private static String threeDigits(int value) {
    if (value < 10) {
      return "00" + value;
    }
    if (value < 100) {
      return "0" + value;
    }
    return Integer.toString(value);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static String key(String instrumentId, long dayId) {
    return instrumentId + "|" + dayId;
  }

  private static final class RecordingCalculator implements ParticipantFlowCalculatorV1 {
    private final ParticipantFlowCalculatorV1 delegate;
    private final Map<String, List<ParticipantFlowRequestV1>> requests =
        new LinkedHashMap<String, List<ParticipantFlowRequestV1>>();
    private final Map<String, String> lastCoverageHashes = new LinkedHashMap<String, String>();

    private RecordingCalculator(ParticipantFlowCalculatorV1 delegate) {
      this.delegate = delegate;
    }

    @Override
    public ParticipantFlowProjectionV1 project(ParticipantFlowRequestV1 request) {
      ParticipantFlowProjectionV1 projection = delegate.project(request);
      String key = key(request.openInput().instrumentId(), request.openInput().dayId());
      List<ParticipantFlowRequestV1> values = requests.get(key);
      if (values == null) {
        values = new ArrayList<ParticipantFlowRequestV1>();
        requests.put(key, values);
      }
      values.add(request);
      lastCoverageHashes.put(key, projection.coverage().coverageHash());
      return projection;
    }

    private List<ParticipantFlowRequestV1> requests(String key) {
      return requests.get(key);
    }

    private String lastCoverageHash(String key) {
      return lastCoverageHashes.get(key);
    }
  }

  private static final class CollectingTraceSink implements NoPlayerMarketReplayTraceSinkV1 {
    private final List<NoPlayerMarketReplayTraceRowV1> values =
        new ArrayList<NoPlayerMarketReplayTraceRowV1>();

    @Override
    public void accept(NoPlayerMarketReplayTraceRowV1 row) {
      values.add(row);
    }

    private List<NoPlayerMarketReplayTraceRowV1> rows() {
      return values;
    }
  }
}
