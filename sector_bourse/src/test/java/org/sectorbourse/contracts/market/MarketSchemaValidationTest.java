// 锁定 Stage 2A 市场模式的对象本地校验契约：枚举取值与顺序、版本常量、文本规则（标识符/代码/展示键/稳定标识/世代号）。
// 保护不变量：事件标签严格升序且不可重写，哈希引用必须为小写十六进制，创世哈希仅限前向引用场景使用。
// 同时覆盖 InstrumentSpec 的全部本地违规拒绝路径，包括版本不匹配与状态-策略组合约束。
// 失败诊断方向：先核对 MarketContractText 与 MarketSnapshotHashes 的规则实现，再检查枚举声明顺序是否被改动。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 针对 Stage 2A 市场模式的对象本地校验与枚举测试。 */
class MarketSchemaValidationTest {
  @Test
  void enumsAndVersionsMatchTheExactContract() {
    assertEquals(Arrays.asList("STOCK", "INDEX"), Arrays.asList(names(InstrumentKind.class)));
    assertEquals(
        Arrays.asList(
            "ACTIVE",
            "SUSPENDED",
            "DELIST_PENDING",
            "TERMINATION_PENDING",
            "SETTLED",
            "LEGACY_PRICE_CONTRACT"),
        Arrays.asList(names(InstrumentStatus.class)));
    assertEquals(
        Arrays.asList("LOW", "NORMAL", "HIGH", "EXTREME"),
        Arrays.asList(names(VolatilityState.class)));
    assertEquals(
        Arrays.asList("TRADABLE", "RISK_REDUCTION_ONLY", "HALTED", "CLOSED"),
        Arrays.asList(names(InstrumentAvailability.class)));
    assertEquals(
        Arrays.asList("NONE", "CASH_ONLY", "MARKET_THEN_CASH"),
        Arrays.asList(names(SettlementMode.class)));
    assertEquals(
        Arrays.asList("VALID", "DEGRADED", "INVALID"), Arrays.asList(names(DataQuality.class)));
    assertEquals(1, MarketSchemaVersions.SCHEMA_VERSION);
    assertEquals(1, MarketSchemaVersions.CANONICAL_ENCODING_VERSION);
    assertEquals(
        "fixedpoint-v1.strictmath-exp-q30-v1.strictmath-sqrt-q30-v1",
        MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION);
  }

  @Test
  void instrumentIdCodeDisplayKeyAndStableIdUseExactAsciiRules() {
    assertEquals("a", MarketContractText.requireInstrumentId("a", "instrumentId"));
    assertEquals("a.b:c-d_e", MarketContractText.requireInstrumentId("a.b:c-d_e", "instrumentId"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireInstrumentId("A", "instrumentId"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireInstrumentId("1abc", "instrumentId"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireInstrumentId(repeat('a', 65), "instrumentId"));

    assertEquals("A", MarketContractText.requireCode("A", "code"));
    assertEquals("SXB.A-B_C", MarketContractText.requireCode("SXB.A-B_C", "code"));
    assertThrows(
        IllegalArgumentException.class, () -> MarketContractText.requireCode("sxb", "code"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireCode(repeat('A', 17), "code"));

    String displayKey = "sxb.market.equity.stock";
    assertEquals(
        displayKey, MarketContractText.requireDisplayNameKey(displayKey, "displayNameKey"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireDisplayNameKey("sxb.market.equity", "displayNameKey"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketContractText.requireDisplayNameKey("SXB.market.equity.stock", "displayNameKey"));

    String stableId = repeat('a', 96);
    assertEquals(stableId, MarketContractText.requireStableId(stableId, "inputId"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireStableId(repeat('a', 97), "inputId"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.requireStableId("9bad", "inputId"));
  }

  @Test
  void generationIdRequiresTenAsciiDigitsWithoutLocaleParsing() {
    assertEquals(
        "0000000000", MarketContractText.requireGenerationId("0000000000", "generationId"));
    assertEquals(
        "9999999999", MarketContractText.requireGenerationId("9999999999", "generationId"));
    for (String invalid :
        Arrays.asList("42", "000000004", "00000000420", "+000000042", "-000000042", "００００００００４２")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> MarketContractText.requireGenerationId(invalid, "generationId"));
    }
  }

  @Test
  void eventTagsAreStrictlyAscendingAndNeverRewritten() {
    List<String> empty = Collections.emptyList();
    List<String> single = Collections.singletonList("DIVIDEND");
    List<String> ordered = Arrays.asList("DIVIDEND", "GUIDANCE", "SPLIT");

    assertEquals(empty, MarketContractText.immutableEventTags(empty));
    assertEquals(single, MarketContractText.immutableEventTags(single));
    assertEquals(ordered, MarketContractText.immutableEventTags(ordered));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.immutableEventTags(Arrays.asList("SPLIT", "DIVIDEND")));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.immutableEventTags(Arrays.asList("SPLIT", "SPLIT")));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketContractText.immutableEventTags(Arrays.asList("DIVIDEND", "")));
    assertThrows(
        NullPointerException.class,
        () -> MarketContractText.immutableEventTags(Arrays.asList("DIVIDEND", null)));
    List<String> tooMany = new ArrayList<String>();
    for (int index = 0; index < 65; index++) {
      tooMany.add(String.format("TAG_%02d", index));
    }
    assertThrows(
        IllegalArgumentException.class, () -> MarketContractText.immutableEventTags(tooMany));
  }

  @Test
  void hashRefsUseExactLowercaseSha256AndGenesisIsScoped() {
    assertEquals(
        MarketSchemaFixtures.SPEC_INPUT_HASH,
        MarketSnapshotHashes.requireHashRef(MarketSchemaFixtures.SPEC_INPUT_HASH, "hash"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSnapshotHashes.requireHashRef(
                MarketSchemaFixtures.PREVIOUS_BASE_HASH.toUpperCase(Locale.ROOT), "hash"));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketSnapshotHashes.requireHashRef("sha256:abcd", "hash"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSnapshotHashes.requireNonGenesisHashRef(
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH, "hash"));
    assertEquals(repeat('0', 64), MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
  }

  @Test
  void instrumentSpecRejectsAllStage2aLocalViolations() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(0L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.ACTIVE,
                Optional.<String>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.INDEX,
                "SXB-INDEX",
                Quantity.ofUnits(1L),
                OptionalLong.of(20L),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.ACTIVE,
                Optional.<String>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.CASH_ONLY,
                "margin.policy.v1",
                InstrumentStatus.ACTIVE,
                Optional.<String>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "Margin.Policy",
                InstrumentStatus.ACTIVE,
                Optional.<String>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.DELIST_PENDING,
                Optional.<String>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.LEGACY_PRICE_CONTRACT,
                Optional.of("termination.policy.v1")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                2,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.ACTIVE,
                Optional.<String>empty()));

    InstrumentSpec suspendedWithPolicy =
        spec(
            MarketSchemaVersions.SCHEMA_VERSION,
            InstrumentKind.STOCK,
            "SXB-ALPHA",
            Quantity.ofUnits(1L),
            OptionalLong.empty(),
            SettlementMode.NONE,
            "margin.policy.v1",
            InstrumentStatus.SUSPENDED,
            Optional.of("termination.policy.v1"));
    assertEquals(Optional.of("termination.policy.v1"), suspendedWithPolicy.terminationPolicyId());
  }

  @ParameterizedTest
  @ValueSource(strings = {"none", "null", "tbd"})
  void instrumentSpecRejectsTerminationPolicyPlaceholders(String placeholder) {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.SUSPENDED,
                Optional.of(placeholder)));
  }

  @Test
  void terminationPolicyOptionalRulesRemainStatusSpecific() {
    assertEquals(
        Optional.empty(),
        spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.ACTIVE,
                Optional.<String>empty())
            .terminationPolicyId());
    assertEquals(
        Optional.empty(),
        spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.SUSPENDED,
                Optional.<String>empty())
            .terminationPolicyId());
    assertEquals(
        Optional.of("termination.policy.v1"),
        spec(
                MarketSchemaVersions.SCHEMA_VERSION,
                InstrumentKind.STOCK,
                "SXB-ALPHA",
                Quantity.ofUnits(1L),
                OptionalLong.empty(),
                SettlementMode.NONE,
                "margin.policy.v1",
                InstrumentStatus.SUSPENDED,
                Optional.of("termination.policy.v1"))
            .terminationPolicyId());
    for (InstrumentStatus status :
        Arrays.asList(
            InstrumentStatus.DELIST_PENDING,
            InstrumentStatus.TERMINATION_PENDING,
            InstrumentStatus.SETTLED)) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              spec(
                  MarketSchemaVersions.SCHEMA_VERSION,
                  InstrumentKind.STOCK,
                  "SXB-ALPHA",
                  Quantity.ofUnits(1L),
                  OptionalLong.empty(),
                  SettlementMode.NONE,
                  "margin.policy.v1",
                  status,
                  Optional.<String>empty()));
    }
  }

  @Test
  void placeholderWordsRemainValidForOtherStableIds() {
    assertEquals("none", MarketContractText.requireStableId("none", "marginPolicyId"));
    assertEquals("null", MarketContractText.requireStableId("null", "liquidityPolicyId"));
    assertEquals("tbd", MarketContractText.requireStableId("tbd", "inputId"));
  }

  @Test
  void marketBaseRejectsNegativeCoordinatesAndInvalidEventOrdering() {
    InstrumentSpec spec = MarketSchemaFixtures.spec();
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketSchemaFixtures.base(spec, -1L, Collections.<String>emptyList()));
    MarketBaseSnapshot genesisPrevious = MarketSchemaFixtures.base(spec);
    assertEquals(
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        genesisPrevious.previousMarketBaseSnapshotHash());

    MarketBaseSnapshot later =
        MarketBaseSnapshot.create(
            MarketSchemaFixtures.INSTRUMENT_ID,
            spec.instrumentSpecHash(),
            43L,
            0L,
            MarketSchemaFixtures.GENERATION_ID,
            MarketSchemaFixtures.CLEAN_MARK,
            VolatilityState.HIGH,
            Collections.<String>emptyList(),
            InstrumentAvailability.CLOSED,
            genesisPrevious.marketBaseSnapshotHash());
    assertEquals(genesisPrevious.marketBaseSnapshotHash(), later.previousMarketBaseSnapshotHash());
  }

  @Test
  void participantInputsRejectOutOfUnitBusinessRatesAndGenesisRefs() {
    InstrumentSpec spec = MarketSchemaFixtures.spec();
    MarketBaseSnapshot base = MarketSchemaFixtures.base(spec);
    RatePpm tooLarge = RatePpm.ofPpm(1000001L);
    RatePpm negative = RatePpm.ofPpm(-1L);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            openInput(tooLarge, MarketSchemaFixtures.UNIT_HALF, MarketSchemaFixtures.CONFIG_HASH));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            openInput(MarketSchemaFixtures.UNIT_HALF, negative, MarketSchemaFixtures.CONFIG_HASH));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            openInput(
                MarketSchemaFixtures.UNIT_HALF,
                MarketSchemaFixtures.UNIT_HALF,
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            openInput(
                MarketSchemaFixtures.UNIT_HALF,
                MarketSchemaFixtures.UNIT_HALF,
                MarketSchemaFixtures.CONFIG_HASH,
                Optional.of(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH)));

    ParticipantOpenInput open =
        MarketSchemaFixtures.open(spec, base, Long.MIN_VALUE, Optional.<String>empty());
    ParticipantOpenInput maxSeed =
        MarketSchemaFixtures.open(spec, base, Long.MAX_VALUE, Optional.<String>empty());
    assertNotEquals(open.inputHash(), maxSeed.inputHash());
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketSchemaFixtures.participant(open, base, 8L, "not-a-hash"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.participant(
                open,
                base,
                42L,
                7L,
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                RatePpm.ofPpm(1000001L)));
  }

  @Test
  void impactCapsRejectBothSignsAndNegativeCapValues() {
    RateBps positiveOver = RateBps.ofMinorUnits(50001L);
    RateBps negativeOver = RateBps.ofMinorUnits(-50001L);
    RateBps inventoryPositiveOver = RateBps.ofMinorUnits(40001L);
    RateBps inventoryNegativeOver = RateBps.ofMinorUnits(-40001L);
    RateBps cap = RateBps.ofMinorUnits(50000L);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.impact(
                positiveOver, cap, MarketSchemaFixtures.NEGATIVE_RATE, 40000L, 10L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.impact(
                negativeOver, cap, MarketSchemaFixtures.NEGATIVE_RATE, 40000L, 10L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.impact(
                MarketSchemaFixtures.POSITIVE_RATE, cap, inventoryPositiveOver, 40000L, 10L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.impact(
                MarketSchemaFixtures.POSITIVE_RATE, cap, inventoryNegativeOver, 40000L, 10L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.impact(
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(-1L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                40000L,
                10L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.impact(
                MarketSchemaFixtures.POSITIVE_RATE,
                cap,
                MarketSchemaFixtures.NEGATIVE_RATE,
                -1L,
                10L));

    ImpactState paired =
        ImpactState.create(
            1,
            1,
            MarketSchemaFixtures.INSTRUMENT_ID,
            MarketSchemaFixtures.POSITIVE_RATE,
            cap,
            MarketSchemaFixtures.NEGATIVE_RATE,
            RateBps.ofMinorUnits(40000L),
            Optional.of(MarketSchemaFixtures.PRESSURE_INPUT_HASH),
            Optional.of("fill.pressure.0001"),
            6L,
            10L,
            MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
            4L);
    assertEquals(
        Optional.of(MarketSchemaFixtures.PRESSURE_INPUT_HASH), paired.lastPressureInputHash());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ImpactState.create(
                1,
                1,
                MarketSchemaFixtures.INSTRUMENT_ID,
                MarketSchemaFixtures.POSITIVE_RATE,
                cap,
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L),
                Optional.of(MarketSchemaFixtures.PRESSURE_INPUT_HASH),
                Optional.<String>empty(),
                6L,
                10L,
                MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
                4L));
  }

  @Test
  void liquiditySnapshotRejectsLotPriceSpreadCapAndBudgetViolations() {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                Quantity.ofUnits(0L),
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.ASK,
                MarketSchemaFixtures.BID,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(-1L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                RateBps.ofMinorUnits(50001L),
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(29999L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(30000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(-1L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(-1L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                RateBps.ofMinorUnits(-50001L),
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                RateBps.ofMinorUnits(40001L),
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(-1L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(40001L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                dag,
                MarketSchemaFixtures.LOT_SIZE,
                MarketSchemaFixtures.BID,
                MarketSchemaFixtures.ASK,
                RateBps.ofMinorUnits(16000L),
                RateBps.ofMinorUnits(22000L),
                Quantity.ofUnits(100000L),
                Quantity.ofUnits(5000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(40001L),
                MarketSchemaFixtures.POSITIVE_RATE,
                RateBps.ofMinorUnits(60000L),
                RateBps.ofMinorUnits(50000L),
                MarketSchemaFixtures.NEGATIVE_RATE,
                RateBps.ofMinorUnits(40000L)));
  }

  @Test
  void liquidityDayStateRunsEveryCheckedEquation() {
    ParticipantOpenInput open = MarketSchemaFixtures.defaultDag().open;
    List<Quantity> cumulative =
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L));
    List<Quantity> budget =
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L));
    List<Quantity> consumed =
        Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.day(
                open,
                Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(25000L)),
                budget,
                consumed,
                4000L,
                1L,
                12L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.day(
                open,
                Arrays.asList(
                    Quantity.ofUnits(10000L), Quantity.ofUnits(5000L), Quantity.ofUnits(40000L)),
                budget,
                consumed,
                4000L,
                1L,
                12L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.day(
                open,
                cumulative,
                Arrays.asList(
                    Quantity.ofUnits(10000L), Quantity.ofUnits(14000L), Quantity.ofUnits(16000L)),
                consumed,
                4000L,
                1L,
                12L));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketSchemaFixtures.day(open, cumulative, budget, consumed, 4001L, 1L, 12L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.day(
                open,
                cumulative,
                budget,
                Arrays.asList(Quantity.ofUnits(0L), Quantity.ofUnits(1L), Quantity.ofUnits(0L)),
                1L,
                1L,
                1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> MarketSchemaFixtures.day(open, cumulative, budget, consumed, 4000L, 4L, 1L));
    LiquidityDayState completed =
        MarketSchemaFixtures.day(
            open,
            cumulative,
            budget,
            Arrays.asList(
                Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L)),
            40000L,
            3L,
            12L);
    assertEquals(3L, completed.tickCursor());
    assertEquals(40000L, completed.dailyPlayerConsumed().units());
  }

  @Test
  void liquidityDayStateRejectsUnequalLengthsAndInvalidParticipation() {
    ParticipantOpenInput open = MarketSchemaFixtures.defaultDag().open;
    List<Quantity> cumulative =
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L));
    List<Quantity> budget =
        Arrays.asList(Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L));
    List<Quantity> consumed =
        Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiquidityDayState.create(
                1,
                1,
                MarketSchemaFixtures.INSTRUMENT_ID,
                42L,
                MarketSchemaFixtures.GENERATION_ID,
                2L,
                MarketSchemaFixtures.LIQUIDITY_POLICY_HASH,
                open.inputId(),
                open.inputHash(),
                Quantity.ofUnits(100000L),
                4,
                1L,
                MarketSchemaFixtures.TICK_POLICY_HASH,
                cumulative,
                budget,
                MarketSchemaFixtures.TICK_CURVE_HASH,
                RatePpm.ofUnitInterval(400000L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                consumed,
                1L,
                10L,
                12L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiquidityDayState.create(
                1,
                1,
                MarketSchemaFixtures.INSTRUMENT_ID,
                42L,
                MarketSchemaFixtures.GENERATION_ID,
                2L,
                MarketSchemaFixtures.LIQUIDITY_POLICY_HASH,
                open.inputId(),
                open.inputHash(),
                Quantity.ofUnits(100000L),
                3,
                1L,
                MarketSchemaFixtures.TICK_POLICY_HASH,
                cumulative,
                budget,
                MarketSchemaFixtures.TICK_CURVE_HASH,
                RatePpm.ofPpm(1000001L),
                Quantity.ofUnits(40000L),
                Quantity.ofUnits(4000L),
                consumed,
                1L,
                10L,
                12L));
  }

  @Test
  void previousReferencesAcceptGenesisAndRealHashesButOtherRefsRejectGenesis() {
    InstrumentSpec spec = MarketSchemaFixtures.spec();
    MarketBaseSnapshot first = MarketSchemaFixtures.base(spec);
    MarketBaseSnapshot second =
        MarketBaseSnapshot.create(
            MarketSchemaFixtures.INSTRUMENT_ID,
            spec.instrumentSpecHash(),
            42L,
            8L,
            MarketSchemaFixtures.GENERATION_ID,
            MarketSchemaFixtures.CLEAN_MARK,
            VolatilityState.NORMAL,
            Collections.<String>emptyList(),
            InstrumentAvailability.TRADABLE,
            first.marketBaseSnapshotHash());
    ParticipantOpenInput open = MarketSchemaFixtures.open(spec, second);
    ParticipantLiquidityInput firstFinal =
        MarketSchemaFixtures.participant(
            open, second, 8L, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    ParticipantLiquidityInput nextFinal =
        MarketSchemaFixtures.participant(
            open, second, 8L, MarketSchemaFixtures.PREVIOUS_SNAPSHOT_HASH);

    assertNotEquals(firstFinal.inputHash(), nextFinal.inputHash());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketBaseSnapshot.create(
                MarketSchemaFixtures.INSTRUMENT_ID,
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                42L,
                8L,
                MarketSchemaFixtures.GENERATION_ID,
                MarketSchemaFixtures.CLEAN_MARK,
                VolatilityState.NORMAL,
                Collections.<String>emptyList(),
                InstrumentAvailability.TRADABLE,
                first.marketBaseSnapshotHash()));
  }

  private static InstrumentSpec spec(
      int schemaVersion,
      InstrumentKind kind,
      String code,
      Quantity lotSize,
      OptionalLong expiryDay,
      SettlementMode settlementMode,
      String marginPolicyId,
      InstrumentStatus status,
      Optional<String> terminationPolicyId) {
    return InstrumentSpec.create(
        schemaVersion,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        MarketSchemaFixtures.INSTRUMENT_ID,
        kind,
        code,
        lotSize,
        Price.ofRaw(50000L),
        expiryDay,
        settlementMode,
        marginPolicyId,
        "liquidity.policy.v1",
        "sxb.market.equity.stock.alpha",
        status,
        terminationPolicyId);
  }

  private static ParticipantOpenInput openInput(
      RatePpm retailParticipation, RatePpm attention, String configHash) {
    return openInput(retailParticipation, attention, configHash, Optional.<String>empty());
  }

  private static ParticipantOpenInput openInput(
      RatePpm retailParticipation,
      RatePpm attention,
      String configHash,
      Optional<String> previousDaySummaryHash) {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();
    return ParticipantOpenInput.create(
        1,
        MarketSchemaFixtures.OPEN_INPUT_ID,
        MarketSchemaFixtures.INSTRUMENT_ID,
        dag.spec.instrumentSpecHash(),
        42L,
        MarketSchemaFixtures.GENERATION_ID,
        -1L,
        configHash,
        3L,
        9L,
        MarketSchemaFixtures.PARTICIPANT_STATE_HASH,
        previousDaySummaryHash,
        dag.base.marketBaseSnapshotHash(),
        1,
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        RatePpm.ofPpm(0L),
        retailParticipation,
        MarketSchemaFixtures.UNIT_QUARTER,
        MarketSchemaFixtures.UNIT_QUARTER,
        MarketSchemaFixtures.SIGNED_ZERO,
        attention,
        MarketSchemaFixtures.UNIT_ZERO,
        MarketSchemaFixtures.ZERO_QUANTITY,
        DataQuality.VALID);
  }

  private static LiquiditySnapshot snapshot(
      MarketSchemaFixtures.Dag dag,
      Quantity lotSize,
      Price bid,
      Price ask,
      RateBps spread,
      RateBps effectiveSpread,
      Quantity baseVolume,
      Quantity tickBudget,
      Quantity dailyBudget,
      Quantity consumed,
      RateBps permanentImpact,
      RateBps temporaryCap,
      RateBps permanentCap,
      RateBps inventoryPressure,
      RateBps inventoryCap) {
    return LiquiditySnapshot.create(
        1,
        1,
        MarketSchemaFixtures.INSTRUMENT_ID,
        7L,
        42L,
        MarketSchemaFixtures.GENERATION_ID,
        MarketSchemaFixtures.CLEAN_MARK,
        bid,
        ask,
        spread,
        effectiveSpread,
        lotSize,
        baseVolume,
        tickBudget,
        dailyBudget,
        consumed,
        permanentImpact,
        temporaryCap,
        permanentCap,
        inventoryPressure,
        inventoryCap,
        dag.impact.stateVersion(),
        dag.impact.impactStateHash(),
        2L,
        MarketSchemaFixtures.LIQUIDITY_POLICY_HASH,
        dag.base.marketBaseSnapshotHash(),
        dag.open.inputId(),
        dag.open.inputHash(),
        dag.participant.inputId(),
        dag.participant.inputHash(),
        12L);
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static String[] names(Class<? extends Enum<?>> enumType) {
    Enum<?>[] values = enumType.getEnumConstants();
    String[] names = new String[values.length];
    for (int index = 0; index < values.length; index++) {
      names[index] = values[index].name();
    }
    return names;
  }
}
