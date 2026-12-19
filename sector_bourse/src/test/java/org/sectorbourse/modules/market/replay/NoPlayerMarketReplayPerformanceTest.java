/*
 * 职责：固定 100 只股票加一个指数、365 天重播绩效基准。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.market.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.api.Timeout;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDefinitionV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayFixtureV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayResultV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.testfixtures.TestParticipantDayAccumulatorV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;

/** 固定 100 只股票加一个指数、365 天重播绩效基准。 */
class NoPlayerMarketReplayPerformanceTest {
  private static final long SINGLE_REPLAY_BUDGET_MILLIS = 15_000L;
  private static final long DOUBLE_REPLAY_BUDGET_MILLIS = 30_000L;

  private static final Logger LOGGER =
      Logger.getLogger(NoPlayerMarketReplayPerformanceTest.class.getName());

  @Test
  void performanceFixtureUsesTheCurrentProductionTickRate() throws Exception {
    String settings =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/resources/data/config/sector_bourse/settings.json")),
            StandardCharsets.UTF_8);

    assertTrue(settings.contains("\"ticksPerDay\": 1"));
    assertEquals(1, fullYearFixture().ticksPerDay());
  }

  @Test
  @Timeout(30)
  void replaysHundredStocksAndOneIndexFor365DaysWithinTimeout(TestReporter reporter) {
    NoPlayerMarketReplayFixtureV1 fixture = fullYearFixture();
    long startedNanos = System.nanoTime();

    NoPlayerMarketReplayResultV1 result =
        new NoPlayerMarketReplayRunner(
                TestParticipantFlowCalculatorV1.INSTANCE,
                TestParticipantDayAccumulatorV1.INSTANCE,
                TestFundamentalPriceAnchorOracleV1.INSTANCE)
            .run(fixture);

    long elapsedMillis = (System.nanoTime() - startedNanos) / 1000000L;
    LOGGER.info("scenario=100x1-365x1 elapsedMillis=" + elapsedMillis);
    reporter.publishEntry("scenario", "100 stocks + 1 index, 365 days, 1 tick");
    reporter.publishEntry("executionPolicy", "DEFAULT_AUTO");
    reporter.publishEntry("elapsedMillis", Long.toString(elapsedMillis));
    assertTrue(elapsedMillis < SINGLE_REPLAY_BUDGET_MILLIS, "elapsedMillis=" + elapsedMillis);
    assertTrue(result.instrumentCount() == 101);
    assertTrue(result.totalTicks() == 36865);
    assertTrue(result.daySummaries().size() == 365);
    for (org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayDaySummaryV1 day :
        result.daySummaries()) {
      assertTrue(day.instrumentSummaries().size() == 101);
    }
    assertFalse(result.participantCoverageHash().isEmpty());
    assertFalse(result.runHash().isEmpty());
  }

  @Test
  @Timeout(60)
  void sameSeedFullYearReplaysHaveTheSameRunHash(TestReporter reporter) {
    NoPlayerMarketReplayFixtureV1 fixture = fullYearFixture();
    NoPlayerMarketReplayRunner runner =
        new NoPlayerMarketReplayRunner(
            TestParticipantFlowCalculatorV1.INSTANCE,
            TestParticipantDayAccumulatorV1.INSTANCE,
            NoPlayerMarketReplayExecutionPolicy.INSTRUMENT_PARALLEL,
            TestFundamentalPriceAnchorOracleV1.INSTANCE);

    long firstStartedNanos = System.nanoTime();
    NoPlayerMarketReplayResultV1 first = runner.run(fixture);
    long firstElapsedMillis = (System.nanoTime() - firstStartedNanos) / 1000000L;
    long secondStartedNanos = System.nanoTime();
    NoPlayerMarketReplayResultV1 second = runner.run(fixture);
    long secondElapsedMillis = (System.nanoTime() - secondStartedNanos) / 1000000L;

    LOGGER.info(
        "determinism firstElapsedMillis="
            + firstElapsedMillis
            + " secondElapsedMillis="
            + secondElapsedMillis);
    reporter.publishEntry("firstElapsedMillis", Long.toString(firstElapsedMillis));
    reporter.publishEntry("secondElapsedMillis", Long.toString(secondElapsedMillis));
    assertTrue(
        firstElapsedMillis < DOUBLE_REPLAY_BUDGET_MILLIS,
        "firstElapsedMillis=" + firstElapsedMillis);
    assertTrue(
        secondElapsedMillis < DOUBLE_REPLAY_BUDGET_MILLIS,
        "secondElapsedMillis=" + secondElapsedMillis);
    assertTrue(first.runHash().equals(second.runHash()));
    assertTrue(first.daySummaries().size() == 365);
    assertTrue(second.daySummaries().size() == 365);
    assertTrue(first.totalTicks() == 36865);
    assertTrue(second.totalTicks() == 36865);
  }

  private static NoPlayerMarketReplayFixtureV1 fullYearFixture() {
    List<NoPlayerMarketInstrumentDefinitionV1> definitions =
        new ArrayList<NoPlayerMarketInstrumentDefinitionV1>(101);
    for (int index = 1; index <= 100; index++) {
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
    definitions.add(
        NoPlayerMarketInstrumentDefinitionV1.create(
            "index-001",
            InstrumentKind.INDEX,
            "I1",
            Price.ofRaw(2000000L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10L),
            Quantity.ofUnits(2000000L),
            RatePpm.ofUnitInterval(100000L),
            RateBps.ofMinorUnits(2500L)));
    return NoPlayerMarketReplayFixtureV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture-year",
        42L,
        "0000000001",
        1,
        365,
        repeat('7'),
        definitions,
        participantPolicy(),
        RatePpm.ofUnitInterval(500000L),
        Collections.<ParticipantEventInputV1>emptyList());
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
}
