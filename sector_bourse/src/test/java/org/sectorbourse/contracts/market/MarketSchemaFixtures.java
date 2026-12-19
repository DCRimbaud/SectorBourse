// 为市场模式契约测试提供确定性夹具：固定标识符、哈希常量与价格/数量/费率值，保证跨测试可复现。
// 提供 defaultDag 与 rebuild 构建完整七对象 DAG，以及各对象的独立工厂，支持对单个域做变体替换。
// 边界：仅服务测试，不参与生产校验；所有工厂方法不做组合级一致性保证，需配合 MarketSchemaDagValidator 使用。

package org.sectorbourse.contracts.market;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** 由聚焦契约测试共享的确定性 Stage 2A 模式夹具。 */
final class MarketSchemaFixtures {
  static final String INSTRUMENT_ID = "sxb.equity.alpha";
  static final String CODE = "SXB-ALPHA";
  static final String GENERATION_ID = "0000000042";
  static final String SPEC_INPUT_HASH = hash('1');
  static final String OPEN_INPUT_ID = "open.input.0001";
  static final String CONFIG_HASH = hash('2');
  static final String PARTICIPANT_STATE_HASH = hash('3');
  static final String TAG_SET_HASH = hash('4');
  static final String LIQUIDITY_POLICY_HASH = hash('5');
  static final String TICK_POLICY_HASH = hash('6');
  static final String TICK_CURVE_HASH = hash('7');
  static final String PRESSURE_INPUT_HASH = hash('8');
  static final String PREVIOUS_SUMMARY_HASH = hash('9');
  static final String PREVIOUS_BASE_HASH = hash('a');
  static final String PREVIOUS_SNAPSHOT_HASH = hash('b');
  static final String LIQUIDITY_INPUT_ID = "liquidity.input.0007";
  static final Price CLEAN_MARK = Price.ofRaw(123400L);
  static final Price BID = Price.ofRaw(123300L);
  static final Price ASK = Price.ofRaw(123500L);
  static final Quantity LOT_SIZE = Quantity.ofUnits(10L);
  static final RatePpm UNIT_ZERO = RatePpm.ofUnitInterval(0L);
  static final RatePpm UNIT_HALF = RatePpm.ofUnitInterval(500000L);
  static final RatePpm UNIT_QUARTER = RatePpm.ofUnitInterval(250000L);
  static final RatePpm UNIT_THREE_QUARTERS = RatePpm.ofUnitInterval(750000L);
  static final RateBps SIGNED_ZERO = RateBps.ofMinorUnits(0L);
  static final RateBps POSITIVE_RATE = RateBps.ofMinorUnits(12000L);
  static final RateBps NEGATIVE_RATE = RateBps.ofMinorUnits(-30000L);
  static final Quantity ZERO_QUANTITY = Quantity.ofUnits(0L);

  private MarketSchemaFixtures() {}

  static Dag defaultDag() {
    return rebuild(spec());
  }

  static Dag rebuild(InstrumentSpec spec) {
    MarketBaseSnapshot base = base(spec);
    ParticipantOpenInput open = open(spec, base);
    ParticipantLiquidityInput participant = participant(open, base);
    ImpactState impact = impact();
    LiquiditySnapshot snapshot =
        snapshot(base, open, participant, impact, spec.lotSizeUnits(), 12L);
    LiquidityDayState day = day(open);
    return new Dag(spec, base, open, participant, impact, snapshot, day);
  }

  static InstrumentSpec spec() {
    return spec("SXB-ALPHA");
  }

  static InstrumentSpec spec(String code) {
    return InstrumentSpec.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        InstrumentKind.STOCK,
        code,
        LOT_SIZE,
        Price.ofRaw(50000L),
        OptionalLong.empty(),
        SettlementMode.NONE,
        "margin.policy.v1",
        "liquidity.policy.v1",
        "sxb.market.equity.stock.alpha",
        InstrumentStatus.ACTIVE,
        Optional.<String>empty());
  }

  static MarketBaseSnapshot base(InstrumentSpec spec) {
    return base(spec, 7L, Arrays.asList("DIVIDEND", "GUIDANCE"));
  }

  static MarketBaseSnapshot base(InstrumentSpec spec, long tick, List<String> eventTags) {
    return base(spec, 42L, tick, eventTags, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
  }

  static MarketBaseSnapshot base(
      InstrumentSpec spec, long dayId, long tick, List<String> eventTags, String previousBaseHash) {
    return MarketBaseSnapshot.create(
        INSTRUMENT_ID,
        spec.instrumentSpecHash(),
        dayId,
        tick,
        GENERATION_ID,
        CLEAN_MARK,
        VolatilityState.NORMAL,
        eventTags,
        InstrumentAvailability.TRADABLE,
        previousBaseHash);
  }

  static ParticipantOpenInput open(InstrumentSpec spec, MarketBaseSnapshot base) {
    return open(spec, base, -20261201L, Optional.<String>empty());
  }

  static ParticipantOpenInput open(
      InstrumentSpec spec, MarketBaseSnapshot base, long seed, Optional<String> summary) {
    return ParticipantOpenInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        OPEN_INPUT_ID,
        INSTRUMENT_ID,
        spec.instrumentSpecHash(),
        42L,
        GENERATION_ID,
        seed,
        CONFIG_HASH,
        3L,
        9L,
        PARTICIPANT_STATE_HASH,
        summary,
        base.marketBaseSnapshotHash(),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(-250000L),
        RatePpm.ofPpm(100000L),
        RatePpm.ofPpm(0L),
        UNIT_HALF,
        RatePpm.ofUnitInterval(300000L),
        RatePpm.ofUnitInterval(200000L),
        RateBps.ofMinorUnits(-12345L),
        UNIT_THREE_QUARTERS,
        UNIT_QUARTER,
        Quantity.ofUnits(1000L),
        DataQuality.VALID);
  }

  static ParticipantLiquidityInput participant(ParticipantOpenInput open, MarketBaseSnapshot base) {
    return participant(open, base, 7L, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
  }

  static ParticipantLiquidityInput participant(
      ParticipantOpenInput open,
      MarketBaseSnapshot base,
      long tick,
      String previousLiquiditySnapshotHash) {
    return participant(open, base, 42L, tick, previousLiquiditySnapshotHash);
  }

  static ParticipantLiquidityInput participant(
      ParticipantOpenInput open,
      MarketBaseSnapshot base,
      long dayId,
      long tick,
      String previousLiquiditySnapshotHash) {
    return participant(open, base, dayId, tick, previousLiquiditySnapshotHash, UNIT_HALF);
  }

  static ParticipantLiquidityInput participant(
      ParticipantOpenInput open,
      MarketBaseSnapshot base,
      long dayId,
      long tick,
      String previousLiquiditySnapshotHash,
      RatePpm retailParticipation) {
    return ParticipantLiquidityInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        LIQUIDITY_INPUT_ID,
        open.inputId(),
        open.inputHash(),
        INSTRUMENT_ID,
        dayId,
        tick,
        GENERATION_ID,
        -20261202L,
        CONFIG_HASH,
        3L,
        9L,
        PARTICIPANT_STATE_HASH,
        base.marketBaseSnapshotHash(),
        previousLiquiditySnapshotHash,
        TAG_SET_HASH,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(-100000L),
        RatePpm.ofPpm(125000L),
        RatePpm.ofPpm(0L),
        retailParticipation,
        RatePpm.ofUnitInterval(300000L),
        RatePpm.ofUnitInterval(200000L),
        Quantity.ofUnits(900L),
        RateBps.ofMinorUnits(6789L),
        RatePpm.ofUnitInterval(800000L),
        RatePpm.ofUnitInterval(200000L),
        DataQuality.VALID);
  }

  static ImpactState impact() {
    return impact(POSITIVE_RATE, RateBps.ofMinorUnits(50000L), NEGATIVE_RATE, 40000L, 10L);
  }

  static ImpactState impact(
      RateBps permanentImpact,
      RateBps permanentImpactCap,
      RateBps inventoryPressure,
      long inventoryPressureCap,
      long lastFillSeq) {
    return ImpactState.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        permanentImpact,
        permanentImpactCap,
        inventoryPressure,
        RateBps.ofMinorUnits(inventoryPressureCap),
        Optional.<String>empty(),
        Optional.<String>empty(),
        6L,
        lastFillSeq,
        MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
        4L);
  }

  static LiquiditySnapshot snapshot(
      MarketBaseSnapshot base,
      ParticipantOpenInput open,
      ParticipantLiquidityInput participant,
      ImpactState impact,
      Quantity lotSize,
      long stateVersion) {
    return snapshotWithImpactReference(
        base,
        open,
        participant,
        impact,
        impact.permanentImpact(),
        impact.stateVersion(),
        impact.impactStateHash(),
        lotSize,
        stateVersion);
  }

  static LiquiditySnapshot snapshotWithImpactReference(
      MarketBaseSnapshot base,
      ParticipantOpenInput open,
      ParticipantLiquidityInput participant,
      ImpactState impact,
      RateBps permanentImpact,
      long impactStateVersion,
      String impactStateHash,
      Quantity lotSize,
      long stateVersion) {
    return LiquiditySnapshot.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        base.tick(),
        base.dayId(),
        GENERATION_ID,
        CLEAN_MARK,
        BID,
        ASK,
        RateBps.ofMinorUnits(16000L),
        RateBps.ofMinorUnits(22000L),
        lotSize,
        Quantity.ofUnits(100000L),
        Quantity.ofUnits(5000L),
        Quantity.ofUnits(40000L),
        Quantity.ofUnits(4000L),
        permanentImpact,
        RateBps.ofMinorUnits(60000L),
        impact.permanentImpactCapBps(),
        impact.inventoryPressureBps(),
        impact.inventoryPressureCapBps(),
        impactStateVersion,
        impactStateHash,
        2L,
        LIQUIDITY_POLICY_HASH,
        base.marketBaseSnapshotHash(),
        open.inputId(),
        open.inputHash(),
        participant.inputId(),
        participant.inputHash(),
        stateVersion);
  }

  static LiquidityDayState day(ParticipantOpenInput open) {
    return day(
        open,
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L)),
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L)),
        Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
        4000L,
        1L,
        12L);
  }

  static LiquidityDayState day(
      ParticipantOpenInput open,
      List<Quantity> cumulative,
      List<Quantity> budget,
      List<Quantity> consumed,
      long dailyConsumed,
      long cursor,
      long stateVersion) {
    return LiquidityDayState.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        42L,
        GENERATION_ID,
        2L,
        LIQUIDITY_POLICY_HASH,
        open.inputId(),
        open.inputHash(),
        Quantity.ofUnits(100000L),
        3,
        1L,
        TICK_POLICY_HASH,
        cumulative,
        budget,
        TICK_CURVE_HASH,
        RatePpm.ofUnitInterval(400000L),
        Quantity.ofUnits(40000L),
        Quantity.ofUnits(dailyConsumed),
        consumed,
        cursor,
        10L,
        stateVersion);
  }

  static String hash(char digit) {
    if ((digit < '0' || digit > '9') && (digit < 'a' || digit > 'f')) {
      throw new IllegalArgumentException("digit must be lower-case hexadecimal");
    }
    char[] value = new char[64];
    Arrays.fill(value, digit);
    return new String(value);
  }

  static final class Dag {
    final InstrumentSpec spec;
    final MarketBaseSnapshot base;
    final ParticipantOpenInput open;
    final ParticipantLiquidityInput participant;
    final ImpactState impact;
    final LiquiditySnapshot snapshot;
    final LiquidityDayState day;

    Dag(
        InstrumentSpec spec,
        MarketBaseSnapshot base,
        ParticipantOpenInput open,
        ParticipantLiquidityInput participant,
        ImpactState impact,
        LiquiditySnapshot snapshot,
        LiquidityDayState day) {
      this.spec = spec;
      this.base = base;
      this.open = open;
      this.participant = participant;
      this.impact = impact;
      this.snapshot = snapshot;
      this.day = day;
    }
  }
}
