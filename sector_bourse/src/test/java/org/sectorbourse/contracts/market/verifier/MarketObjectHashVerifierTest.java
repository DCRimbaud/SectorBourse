// 验证市场对象哈希校验器的外部包 API 可见性与七类对象的重算匹配行为。
// 保护的不变量：校验只读不改写对象，不匹配时报告存储哈希与重算哈希的原始值。
// 同时锁定哈希引用类型的规范形式：拒绝大写、前缀、截断与创世哈希进入非创世引用。
// 失败诊断方向：若匹配失败，先比对规范编码版本与测试 DAG 各对象哈希链的构造顺序。

package org.sectorbourse.contracts.market.verifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.MarketObjectHashVerificationResultV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.MarketObjectKindV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.SettlementMode;
import org.sectorbourse.contracts.market.VolatilityState;

/** 针对 {@link MarketObjectHashVerifier} 的外部包 API 与行为测试。 */
class MarketObjectHashVerifierTest {
  private static final String INSTRUMENT_ID = "sxb.equity.alpha";
  private static final String GENERATION_ID = "0000000042";
  private static final long DAY_ID = 42L;
  private static final String CONFIG_HASH = hash('2');
  private static final String PARTICIPANT_STATE_HASH = hash('3');
  private static final String TASK_SET_HASH = hash('4');
  private static final String LIQUIDITY_POLICY_HASH = hash('5');
  private static final String TICK_POLICY_HASH = hash('6');
  private static final String TICK_CURVE_HASH = hash('7');
  private static final Price CLEAN_MARK = Price.ofRaw(123400L);
  private static final Quantity LOT_SIZE = Quantity.ofUnits(10L);

  @Test
  void verifiesAllSevenObjectsThroughPublicApi() {
    Dag dag = defaultDag();

    assertMatch(
        MarketObjectKindV1.INSTRUMENT_SPEC,
        dag.spec.instrumentSpecHash(),
        MarketObjectHashVerifier.verifyInstrumentSpec(dag.spec));
    assertMatch(
        MarketObjectKindV1.MARKET_BASE_SNAPSHOT,
        dag.base.marketBaseSnapshotHash(),
        MarketObjectHashVerifier.verifyMarketBaseSnapshot(dag.base));
    assertMatch(
        MarketObjectKindV1.PARTICIPANT_OPEN_INPUT,
        dag.open.inputHash(),
        MarketObjectHashVerifier.verifyParticipantOpenInput(dag.open));
    assertMatch(
        MarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT,
        dag.participant.inputHash(),
        MarketObjectHashVerifier.verifyParticipantLiquidityInput(dag.participant));
    assertMatch(
        MarketObjectKindV1.IMPACT_STATE,
        dag.impact.impactStateHash(),
        MarketObjectHashVerifier.verifyImpactState(dag.impact));
    assertMatch(
        MarketObjectKindV1.LIQUIDITY_SNAPSHOT,
        dag.snapshot.snapshotHash(),
        MarketObjectHashVerifier.verifyLiquiditySnapshot(dag.snapshot));
    assertMatch(
        MarketObjectKindV1.LIQUIDITY_DAY_STATE,
        dag.day.liquidityDayStateHash(),
        MarketObjectHashVerifier.verifyLiquidityDayState(dag.day));
  }

  @Test
  void reportsStoredHashMismatchWithoutMutatingTheObject() throws ReflectiveOperationException {
    Dag dag = defaultDag();
    String original = dag.spec.instrumentSpecHash();
    String replacement = hash('f');
    overwriteStoredHash(dag.spec, "instrumentSpecHash", replacement);

    MarketObjectHashVerificationResultV1 result =
        MarketObjectHashVerifier.verifyInstrumentSpec(dag.spec);

    assertEquals(OfflineMarketVerificationStatusV1.MISMATCH, result.status());
    assertEquals(MarketObjectKindV1.INSTRUMENT_SPEC, result.objectKind());
    assertEquals(replacement, result.storedHash().value());
    assertEquals(original, result.recomputedHash().value());
  }

  @Test
  void hashReferenceTypesAcceptCanonicalValuesAndRejectInvalidNestedValues() {
    String valid = hash('a');
    String genesis = MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH;

    assertEquals(valid, new HashRefV1(valid).value());
    assertEquals(valid, new NonGenesisHashRefV1(valid).value());
    assertEquals(genesis, new HashRefV1(genesis).value());

    assertThrows(
        IllegalArgumentException.class, () -> new HashRefV1(valid.toUpperCase(Locale.ROOT)));
    assertThrows(IllegalArgumentException.class, () -> new HashRefV1("sha256:" + valid));
    assertThrows(IllegalArgumentException.class, () -> new HashRefV1(valid.substring(1)));
    assertThrows(IllegalArgumentException.class, () -> new NonGenesisHashRefV1(genesis));
    assertThrows(NullPointerException.class, () -> new HashRefV1(null));
    assertThrows(NullPointerException.class, () -> new NonGenesisHashRefV1(null));
  }

  @Test
  void publicNestedApiIsVisibleAndImmutableFromTheTestPackage() throws NoSuchMethodException {
    assertPublic(MarketObjectHashVerifier.class);
    assertPublic(HashRefV1.class);
    assertPublic(NonGenesisHashRefV1.class);
    assertPublic(MarketObjectKindV1.class);
    assertPublic(OfflineMarketVerificationStatusV1.class);
    assertPublic(MarketObjectHashVerificationResultV1.class);

    MarketObjectHashVerifier.class.getMethod("verifyInstrumentSpec", InstrumentSpec.class);
    MarketObjectHashVerifier.class.getMethod("verifyMarketBaseSnapshot", MarketBaseSnapshot.class);
    MarketObjectHashVerifier.class.getMethod(
        "verifyParticipantOpenInput", ParticipantOpenInput.class);
    MarketObjectHashVerifier.class.getMethod(
        "verifyParticipantLiquidityInput", ParticipantLiquidityInput.class);
    MarketObjectHashVerifier.class.getMethod("verifyImpactState", ImpactState.class);
    MarketObjectHashVerifier.class.getMethod("verifyLiquiditySnapshot", LiquiditySnapshot.class);
    MarketObjectHashVerifier.class.getMethod("verifyLiquidityDayState", LiquidityDayState.class);
  }

  private static void assertMatch(
      MarketObjectKindV1 kind, String storedHash, MarketObjectHashVerificationResultV1 result) {
    assertEquals(OfflineMarketVerificationStatusV1.MATCH, result.status());
    assertEquals(kind, result.objectKind());
    assertEquals(storedHash, result.storedHash().value());
    assertEquals(storedHash, result.recomputedHash().value());
  }

  private static void assertPublic(Class<?> type) {
    assertTrue(Modifier.isPublic(type.getModifiers()), type.getName());
    assertTrue(Modifier.isFinal(type.getModifiers()), type.getName());
  }

  private static void overwriteStoredHash(Object target, String fieldName, String replacement)
      throws ReflectiveOperationException {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, replacement);
  }

  private static Dag defaultDag() {
    InstrumentSpec spec = spec();
    MarketBaseSnapshot base = base(spec);
    ParticipantOpenInput open = open(spec, base);
    ParticipantLiquidityInput participant = participant(open, base);
    ImpactState impact = impact();
    LiquiditySnapshot snapshot =
        snapshot(base, open, participant, impact, spec.lotSizeUnits(), 12L);
    LiquidityDayState day = day(open);
    return new Dag(spec, base, open, participant, impact, snapshot, day);
  }

  private static InstrumentSpec spec() {
    return InstrumentSpec.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        InstrumentKind.STOCK,
        "SXB-ALPHA",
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

  private static MarketBaseSnapshot base(InstrumentSpec spec) {
    return MarketBaseSnapshot.create(
        INSTRUMENT_ID,
        spec.instrumentSpecHash(),
        DAY_ID,
        7L,
        GENERATION_ID,
        CLEAN_MARK,
        VolatilityState.NORMAL,
        Arrays.asList("DIVIDEND", "GUIDANCE"),
        InstrumentAvailability.TRADABLE,
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
  }

  private static ParticipantOpenInput open(InstrumentSpec spec, MarketBaseSnapshot base) {
    return ParticipantOpenInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "open.input.0001",
        INSTRUMENT_ID,
        spec.instrumentSpecHash(),
        DAY_ID,
        GENERATION_ID,
        -20261201L,
        CONFIG_HASH,
        3L,
        9L,
        PARTICIPANT_STATE_HASH,
        Optional.<String>empty(),
        base.marketBaseSnapshotHash(),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(-250000L),
        RatePpm.ofPpm(100000L),
        RatePpm.ofPpm(0L),
        RatePpm.ofUnitInterval(500000L),
        RatePpm.ofUnitInterval(300000L),
        RatePpm.ofUnitInterval(200000L),
        RateBps.ofMinorUnits(-12345L),
        RatePpm.ofUnitInterval(750000L),
        RatePpm.ofUnitInterval(250000L),
        Quantity.ofUnits(1000L),
        DataQuality.VALID);
  }

  private static ParticipantLiquidityInput participant(
      ParticipantOpenInput open, MarketBaseSnapshot base) {
    return ParticipantLiquidityInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "liquidity.input.0007",
        open.inputId(),
        open.inputHash(),
        INSTRUMENT_ID,
        DAY_ID,
        7L,
        GENERATION_ID,
        -20261202L,
        CONFIG_HASH,
        3L,
        9L,
        PARTICIPANT_STATE_HASH,
        base.marketBaseSnapshotHash(),
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        TASK_SET_HASH,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(-100000L),
        RatePpm.ofPpm(125000L),
        RatePpm.ofPpm(0L),
        RatePpm.ofUnitInterval(500000L),
        RatePpm.ofUnitInterval(300000L),
        RatePpm.ofUnitInterval(200000L),
        Quantity.ofUnits(900L),
        RateBps.ofMinorUnits(6789L),
        RatePpm.ofUnitInterval(800000L),
        RatePpm.ofUnitInterval(200000L),
        DataQuality.VALID);
  }

  private static ImpactState impact() {
    return ImpactState.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        RateBps.ofMinorUnits(12000L),
        RateBps.ofMinorUnits(50000L),
        RateBps.ofMinorUnits(-30000L),
        RateBps.ofMinorUnits(40000L),
        Optional.<String>empty(),
        Optional.<String>empty(),
        6L,
        10L,
        MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
        4L);
  }

  private static LiquiditySnapshot snapshot(
      MarketBaseSnapshot base,
      ParticipantOpenInput open,
      ParticipantLiquidityInput participant,
      ImpactState impact,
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
        Price.ofRaw(123300L),
        Price.ofRaw(123500L),
        RateBps.ofMinorUnits(16000L),
        RateBps.ofMinorUnits(22000L),
        lotSize,
        Quantity.ofUnits(100000L),
        Quantity.ofUnits(5000L),
        Quantity.ofUnits(40000L),
        Quantity.ofUnits(4000L),
        impact.permanentImpact(),
        RateBps.ofMinorUnits(60000L),
        impact.permanentImpactCapBps(),
        impact.inventoryPressureBps(),
        impact.inventoryPressureCapBps(),
        impact.stateVersion(),
        impact.impactStateHash(),
        2L,
        LIQUIDITY_POLICY_HASH,
        base.marketBaseSnapshotHash(),
        open.inputId(),
        open.inputHash(),
        participant.inputId(),
        participant.inputHash(),
        stateVersion);
  }

  private static LiquidityDayState day(ParticipantOpenInput open) {
    return LiquidityDayState.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        INSTRUMENT_ID,
        DAY_ID,
        GENERATION_ID,
        2L,
        LIQUIDITY_POLICY_HASH,
        open.inputId(),
        open.inputHash(),
        Quantity.ofUnits(100000L),
        3,
        1L,
        TICK_POLICY_HASH,
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L)),
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L)),
        TICK_CURVE_HASH,
        RatePpm.ofUnitInterval(400000L),
        Quantity.ofUnits(40000L),
        Quantity.ofUnits(4000L),
        Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
        1L,
        10L,
        12L);
  }

  private static String hash(char digit) {
    char[] value = new char[64];
    Arrays.fill(value, digit);
    return new String(value);
  }

  private static final class Dag {
    private final InstrumentSpec spec;
    private final MarketBaseSnapshot base;
    private final ParticipantOpenInput open;
    private final ParticipantLiquidityInput participant;
    private final ImpactState impact;
    private final LiquiditySnapshot snapshot;
    private final LiquidityDayState day;

    private Dag(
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
