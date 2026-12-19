// 锁定六个带版本市场 schema 工厂的校验顺序：版本检查必须先于字段与哈希校验。
// 对每个工厂分别注入非法 schemaVersion 与 canonicalEncodingVersion，断言精确的拒绝消息。
// 若消息或顺序回归，说明版本门禁被绕过，可能让坏数据进入哈希计算。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 验证每个带版本的公共 schema 工厂在版本拒绝时的顺序。 */
class MarketSchemaVersionValidationTest {
  private static final int INVALID_VERSION = 2;

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidFactories")
  void versionedFactoriesRejectInvalidVersionsBeforeFieldAndHashValidation(
      String name, String expectedMessage, Executable factory) {
    IllegalArgumentException error = assertThrows(IllegalArgumentException.class, factory, name);

    assertEquals(expectedMessage, error.getMessage(), name);
  }

  private static Stream<Arguments> invalidFactories() {
    return Stream.of(
        Arguments.of(
            "InstrumentSpec.schemaVersion",
            "schemaVersion must be 1",
            (Executable) () -> instrumentSpec(INVALID_VERSION, 1)),
        Arguments.of(
            "InstrumentSpec.canonicalEncodingVersion",
            "canonicalEncodingVersion must be 1",
            (Executable) () -> instrumentSpec(1, INVALID_VERSION)),
        Arguments.of(
            "ParticipantOpenInput.schemaVersion",
            "schemaVersion must be 1",
            (Executable) () -> participantOpenInput(INVALID_VERSION, 1)),
        Arguments.of(
            "ParticipantOpenInput.canonicalEncodingVersion",
            "canonicalEncodingVersion must be 1",
            (Executable) () -> participantOpenInput(1, INVALID_VERSION)),
        Arguments.of(
            "ParticipantLiquidityInput.schemaVersion",
            "schemaVersion must be 1",
            (Executable) () -> participantLiquidityInput(INVALID_VERSION, 1)),
        Arguments.of(
            "ParticipantLiquidityInput.canonicalEncodingVersion",
            "canonicalEncodingVersion must be 1",
            (Executable) () -> participantLiquidityInput(1, INVALID_VERSION)),
        Arguments.of(
            "ImpactState.schemaVersion",
            "schemaVersion must be 1",
            (Executable) () -> impactState(INVALID_VERSION, 1)),
        Arguments.of(
            "ImpactState.canonicalEncodingVersion",
            "canonicalEncodingVersion must be 1",
            (Executable) () -> impactState(1, INVALID_VERSION)),
        Arguments.of(
            "LiquiditySnapshot.schemaVersion",
            "schemaVersion must be 1",
            (Executable) () -> liquiditySnapshot(INVALID_VERSION, 1)),
        Arguments.of(
            "LiquiditySnapshot.canonicalEncodingVersion",
            "canonicalEncodingVersion must be 1",
            (Executable) () -> liquiditySnapshot(1, INVALID_VERSION)),
        Arguments.of(
            "LiquidityDayState.schemaVersion",
            "schemaVersion must be 1",
            (Executable) () -> liquidityDayState(INVALID_VERSION, 1)),
        Arguments.of(
            "LiquidityDayState.canonicalEncodingVersion",
            "canonicalEncodingVersion must be 1",
            (Executable) () -> liquidityDayState(1, INVALID_VERSION)));
  }

  private static InstrumentSpec instrumentSpec(int schemaVersion, int canonicalEncodingVersion) {
    return InstrumentSpec.create(
        schemaVersion,
        canonicalEncodingVersion,
        MarketSchemaFixtures.INSTRUMENT_ID,
        InstrumentKind.STOCK,
        MarketSchemaFixtures.CODE,
        Quantity.ofUnits(0L),
        Price.ofRaw(50000L),
        OptionalLong.empty(),
        SettlementMode.NONE,
        "margin.policy.v1",
        "liquidity.policy.v1",
        "sxb.market.equity.stock.alpha",
        InstrumentStatus.ACTIVE,
        Optional.<String>empty());
  }

  private static ParticipantOpenInput participantOpenInput(
      int schemaVersion, int canonicalEncodingVersion) {
    return ParticipantOpenInput.create(
        schemaVersion,
        MarketSchemaFixtures.OPEN_INPUT_ID,
        MarketSchemaFixtures.INSTRUMENT_ID,
        MarketSchemaFixtures.SPEC_INPUT_HASH,
        42L,
        MarketSchemaFixtures.GENERATION_ID,
        -1L,
        "not-a-hash",
        3L,
        9L,
        MarketSchemaFixtures.PARTICIPANT_STATE_HASH,
        Optional.<String>empty(),
        MarketSchemaFixtures.PREVIOUS_BASE_HASH,
        canonicalEncodingVersion,
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        MarketSchemaFixtures.UNIT_HALF,
        MarketSchemaFixtures.UNIT_QUARTER,
        MarketSchemaFixtures.UNIT_QUARTER,
        MarketSchemaFixtures.SIGNED_ZERO,
        MarketSchemaFixtures.UNIT_ZERO,
        MarketSchemaFixtures.UNIT_ZERO,
        MarketSchemaFixtures.ZERO_QUANTITY,
        DataQuality.VALID);
  }

  private static ParticipantLiquidityInput participantLiquidityInput(
      int schemaVersion, int canonicalEncodingVersion) {
    return ParticipantLiquidityInput.create(
        schemaVersion,
        MarketSchemaFixtures.LIQUIDITY_INPUT_ID,
        MarketSchemaFixtures.OPEN_INPUT_ID,
        "not-a-hash",
        MarketSchemaFixtures.INSTRUMENT_ID,
        42L,
        7L,
        MarketSchemaFixtures.GENERATION_ID,
        -1L,
        MarketSchemaFixtures.CONFIG_HASH,
        3L,
        9L,
        MarketSchemaFixtures.PARTICIPANT_STATE_HASH,
        MarketSchemaFixtures.PREVIOUS_BASE_HASH,
        MarketSchemaFixtures.PREVIOUS_SNAPSHOT_HASH,
        MarketSchemaFixtures.TAG_SET_HASH,
        canonicalEncodingVersion,
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        MarketSchemaFixtures.UNIT_HALF,
        MarketSchemaFixtures.UNIT_QUARTER,
        MarketSchemaFixtures.UNIT_QUARTER,
        MarketSchemaFixtures.ZERO_QUANTITY,
        MarketSchemaFixtures.SIGNED_ZERO,
        MarketSchemaFixtures.UNIT_ZERO,
        MarketSchemaFixtures.UNIT_ZERO,
        DataQuality.VALID);
  }

  private static ImpactState impactState(int schemaVersion, int canonicalEncodingVersion) {
    return ImpactState.create(
        schemaVersion,
        canonicalEncodingVersion,
        MarketSchemaFixtures.INSTRUMENT_ID,
        MarketSchemaFixtures.POSITIVE_RATE,
        RateBps.ofMinorUnits(50000L),
        MarketSchemaFixtures.NEGATIVE_RATE,
        RateBps.ofMinorUnits(40000L),
        Optional.of("not-a-hash"),
        Optional.of("fill.pressure.0001"),
        6L,
        10L,
        MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
        4L);
  }

  private static LiquiditySnapshot liquiditySnapshot(
      int schemaVersion, int canonicalEncodingVersion) {
    return LiquiditySnapshot.create(
        schemaVersion,
        canonicalEncodingVersion,
        MarketSchemaFixtures.INSTRUMENT_ID,
        7L,
        42L,
        MarketSchemaFixtures.GENERATION_ID,
        MarketSchemaFixtures.CLEAN_MARK,
        MarketSchemaFixtures.BID,
        MarketSchemaFixtures.ASK,
        RateBps.ofMinorUnits(16000L),
        RateBps.ofMinorUnits(22000L),
        MarketSchemaFixtures.LOT_SIZE,
        Quantity.ofUnits(100000L),
        Quantity.ofUnits(5000L),
        Quantity.ofUnits(40000L),
        Quantity.ofUnits(4000L),
        MarketSchemaFixtures.POSITIVE_RATE,
        RateBps.ofMinorUnits(60000L),
        RateBps.ofMinorUnits(50000L),
        MarketSchemaFixtures.NEGATIVE_RATE,
        RateBps.ofMinorUnits(40000L),
        4L,
        "not-a-hash",
        2L,
        MarketSchemaFixtures.LIQUIDITY_POLICY_HASH,
        MarketSchemaFixtures.PREVIOUS_BASE_HASH,
        MarketSchemaFixtures.OPEN_INPUT_ID,
        MarketSchemaFixtures.SPEC_INPUT_HASH,
        MarketSchemaFixtures.LIQUIDITY_INPUT_ID,
        MarketSchemaFixtures.CONFIG_HASH,
        12L);
  }

  private static LiquidityDayState liquidityDayState(
      int schemaVersion, int canonicalEncodingVersion) {
    return LiquidityDayState.create(
        schemaVersion,
        canonicalEncodingVersion,
        MarketSchemaFixtures.INSTRUMENT_ID,
        42L,
        MarketSchemaFixtures.GENERATION_ID,
        2L,
        MarketSchemaFixtures.LIQUIDITY_POLICY_HASH,
        MarketSchemaFixtures.OPEN_INPUT_ID,
        "not-a-hash",
        Quantity.ofUnits(100000L),
        3,
        1L,
        MarketSchemaFixtures.TICK_POLICY_HASH,
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L)),
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L)),
        MarketSchemaFixtures.TICK_CURVE_HASH,
        RatePpm.ofUnitInterval(400000L),
        Quantity.ofUnits(40000L),
        Quantity.ofUnits(4000L),
        Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
        1L,
        10L,
        12L);
  }
}
