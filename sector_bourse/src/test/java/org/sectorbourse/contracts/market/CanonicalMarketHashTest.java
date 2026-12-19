// 用独立手写的原像构造与黄金向量锁定规范市场哈希编码器的字节级契约。
// 覆盖有符号长整型编码、可选值存在位、UTF-8 文本与列表、哈希引用及七个域对象的完整原像与摘要。
// 保护不变量：域分隔符互不混用、可选哈希字段以原始 32 字节进入原像、哈希结果与运行区域设置无关。
// 失败诊断方向：先比对十六进制原像定位差异字段，再核对域字符串与字段计数是否偏离冻结模式。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** 针对规范市场哈希编码器的黄金向量与精确原像测试。 */
class CanonicalMarketHashTest {
  private static final String[] DOMAINS = {
    "INSTRUMENT_SPEC_V1",
    "MARKET_BASE_SNAPSHOT_V1",
    "PARTICIPANT_OPEN_INPUT_V1",
    "PARTICIPANT_LIQUIDITY_INPUT_V1",
    "IMPACT_STATE_V1",
    "LIQUIDITY_SNAPSHOT_V1",
    "LIQUIDITY_DAY_STATE_V1"
  };

  @Test
  void signedLongBytesMatchEveryGoldenVector() {
    assertEquals("0000000000000000", hex(CanonicalMarketHash.encodeSignedLong(0L)));
    assertEquals("0000000000000001", hex(CanonicalMarketHash.encodeSignedLong(1L)));
    assertEquals("ffffffffffffffff", hex(CanonicalMarketHash.encodeSignedLong(-1L)));
    assertEquals("8000000000000000", hex(CanonicalMarketHash.encodeSignedLong(Long.MIN_VALUE)));
    assertEquals("7fffffffffffffff", hex(CanonicalMarketHash.encodeSignedLong(Long.MAX_VALUE)));
    assertEquals("0000000000001388", hex(CanonicalMarketHash.encodeSignedLong(5000L)));
  }

  @Test
  void scalarAdaptersUseTheSameSignedLongMapping() {
    byte[] expected = CanonicalMarketHash.encodeSignedLong(5000L);

    assertArrayEquals(expected, CanonicalMarketHash.encodeSignedLong(Price.ofRaw(5000L).raw()));
    assertArrayEquals(
        expected, CanonicalMarketHash.encodeSignedLong(Quantity.ofUnits(5000L).units()));
    assertArrayEquals(
        expected, CanonicalMarketHash.encodeSignedLong(RateBps.ofMinorUnits(5000L).minorUnits()));
    assertArrayEquals(expected, CanonicalMarketHash.encodeSignedLong(RatePpm.ofPpm(5000L).ppm()));
  }

  @Test
  void optionalLongUsesOneBytePresenceAndSignedLongPayload() {
    assertEquals("00", hex(CanonicalMarketHash.encodeOptionalLong(OptionalLong.empty())));
    assertEquals(
        "010000000000000000", hex(CanonicalMarketHash.encodeOptionalLong(OptionalLong.of(0L))));
    assertEquals(
        "01ffffffffffffffff", hex(CanonicalMarketHash.encodeOptionalLong(OptionalLong.of(-1L))));
    assertEquals(
        "018000000000000000",
        hex(CanonicalMarketHash.encodeOptionalLong(OptionalLong.of(Long.MIN_VALUE))));
    assertThrows(NullPointerException.class, () -> CanonicalMarketHash.encodeOptionalLong(null));
    assertEquals(
        "00", hex(CanonicalMarketHash.encodeOptionalHashReference(Optional.<String>empty())));
    assertEquals(
        "01" + MarketSchemaFixtures.PREVIOUS_BASE_HASH,
        hex(
            CanonicalMarketHash.encodeOptionalHashReference(
                Optional.of(MarketSchemaFixtures.PREVIOUS_BASE_HASH))));
  }

  @Test
  void completeShortPreimageMatchesFrozenBytesAndDigest() {
    byte[] preimage =
        concat(
            independentText("PRIMITIVE_VECTOR_V1"),
            independentText("value"),
            independentSignedLong(5000L));

    assertEquals(40, preimage.length);
    assertEquals(
        "000000135052494d49544956455f564543544f525f5631"
            + "0000000576616c7565"
            + "0000000000001388",
        hex(preimage));
    assertEquals(
        "c2a19604334aea4ac18b940cccc949590fba94221082f8981fba7f5d82f6ba2b",
        independentSha256(preimage));
    assertEquals(
        "c2a19604334aea4ac18b940cccc949590fba94221082f8981fba7f5d82f6ba2b",
        CanonicalMarketHash.sha256Hex(preimage));
  }

  @Test
  void textListAndHashRefPrimitivesUseCanonicalUtf8AndRawBytes() {
    assertEquals("00000005474c4f4241", hex(CanonicalMarketHash.encodeText("GLOBA")));
    assertEquals("00000000", hex(CanonicalMarketHash.encodeText("")));
    assertEquals(
        "0000000200000000000000010000000000000002",
        hex(
            CanonicalMarketHash.encodeQuantityList(
                Arrays.asList(Quantity.ofUnits(1L), Quantity.ofUnits(2L)))));
    assertEquals(
        32, CanonicalMarketHash.encodeHashReference(MarketSchemaFixtures.SPEC_INPUT_HASH).length);
    assertEquals(
        "00000001" + "0000000000000001" + "0000000000000000" + "00000001" + "ffffffffffffffff",
        hex(
            concat(
                independentUnsignedInt(1),
                independentSignedLong(1L),
                independentSignedLong(0L),
                independentUnsignedInt(1),
                independentSignedLong(-1L))));
    assertThrows(
        IllegalArgumentException.class, () -> CanonicalMarketHash.encodeText("bad\u0000value"));
    assertThrows(
        IllegalArgumentException.class, () -> CanonicalMarketHash.encodeText("bad\uD800value"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CanonicalMarketHash.encodeHashReference(
                MarketSchemaFixtures.PREVIOUS_BASE_HASH.toUpperCase(Locale.ROOT)));
  }

  @Test
  void sevenObjectHashesMatchIndependentExactPreimagesAndFieldCounts() {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();
    Field[] specFields = instrumentSpecFields(dag.spec);
    Field[] baseFields = marketBaseFields(dag.base);
    Field[] openFields = participantOpenFields(dag.open);
    Field[] participantFields = participantLiquidityFields(dag.participant);
    Field[] impactFields = impactFields(dag.impact);
    Field[] snapshotFields = liquiditySnapshotFields(dag.snapshot);
    Field[] dayFields = liquidityDayStateFields(dag.day);

    assertEquals(14, specFields.length);
    assertEquals(10, baseFields.length);
    assertEquals(25, openFields.length);
    assertEquals(28, participantFields.length);
    assertEquals(13, impactFields.length);
    assertEquals(31, snapshotFields.length);
    assertEquals(23, dayFields.length);
    assertEquals(
        144,
        sum(
            specFields,
            baseFields,
            openFields,
            participantFields,
            impactFields,
            snapshotFields,
            dayFields));

    assertEquals(independentHash(DOMAINS[0], specFields), dag.spec.instrumentSpecHash());
    assertEquals(independentHash(DOMAINS[1], baseFields), dag.base.marketBaseSnapshotHash());
    assertEquals(independentHash(DOMAINS[2], openFields), dag.open.inputHash());
    assertEquals(independentHash(DOMAINS[3], participantFields), dag.participant.inputHash());
    assertEquals(independentHash(DOMAINS[4], impactFields), dag.impact.impactStateHash());
    assertEquals(independentHash(DOMAINS[5], snapshotFields), dag.snapshot.snapshotHash());
    assertEquals(independentHash(DOMAINS[6], dayFields), dag.day.liquidityDayStateHash());
  }

  @Test
  void domainReplacementCannotReuseTheInstrumentSpecificationHash() {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();
    Field[] fields = instrumentSpecFields(dag.spec);

    assertEquals(independentHash(DOMAINS[0], fields), dag.spec.instrumentSpecHash());
    for (int index = 1; index < DOMAINS.length; index++) {
      assertNotEquals(dag.spec.instrumentSpecHash(), independentHash(DOMAINS[index], fields));
    }
  }

  @Test
  void presentOptionalHashFieldsUseRawHashBytesInsideTheirExactPreimages() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    ParticipantOpenInput withSummary =
        MarketSchemaFixtures.open(
            baseline.spec,
            baseline.base,
            baseline.open.seed(),
            Optional.of(MarketSchemaFixtures.PREVIOUS_SUMMARY_HASH));
    ImpactState withPressure =
        ImpactState.create(
            1,
            1,
            MarketSchemaFixtures.INSTRUMENT_ID,
            MarketSchemaFixtures.POSITIVE_RATE,
            RateBps.ofMinorUnits(50000L),
            MarketSchemaFixtures.NEGATIVE_RATE,
            RateBps.ofMinorUnits(40000L),
            Optional.of(MarketSchemaFixtures.PRESSURE_INPUT_HASH),
            Optional.of("fill.pressure.0001"),
            6L,
            10L,
            MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
            4L);

    assertEquals(
        independentHash(DOMAINS[2], participantOpenFields(withSummary)), withSummary.inputHash());
    assertEquals(
        independentHash(DOMAINS[4], impactFields(withPressure)), withPressure.impactStateHash());
  }

  @Test
  void localeDoesNotChangeAnyCanonicalSchemaHash() {
    Locale original = Locale.getDefault();
    try {
      Locale.setDefault(Locale.US);
      MarketSchemaFixtures.Dag english = MarketSchemaFixtures.defaultDag();
      Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
      MarketSchemaFixtures.Dag chinese = MarketSchemaFixtures.defaultDag();

      assertEquals(english.spec.instrumentSpecHash(), chinese.spec.instrumentSpecHash());
      assertEquals(english.base.marketBaseSnapshotHash(), chinese.base.marketBaseSnapshotHash());
      assertEquals(english.open.inputHash(), chinese.open.inputHash());
      assertEquals(english.participant.inputHash(), chinese.participant.inputHash());
      assertEquals(english.impact.impactStateHash(), chinese.impact.impactStateHash());
      assertEquals(english.snapshot.snapshotHash(), chinese.snapshot.snapshotHash());
      assertEquals(english.day.liquidityDayStateHash(), chinese.day.liquidityDayStateHash());
    } finally {
      Locale.setDefault(original);
    }
  }

  @Test
  void writerRejectsNegativeUnsignedIntegers() {
    assertThrows(IllegalArgumentException.class, () -> CanonicalMarketHash.encodeUnsignedInt(-1));
  }

  private static Field[] instrumentSpecFields(InstrumentSpec value) {
    return new Field[] {
      field("schemaVersion", independentUnsignedInt(value.schemaVersion())),
      field("canonicalEncodingVersion", independentUnsignedInt(value.canonicalEncodingVersion())),
      field("instrumentId", independentText(value.instrumentId())),
      field("kind", independentText(value.kind().name())),
      field("code", independentText(value.code())),
      field("lotSizeUnits", independentSignedLong(value.lotSizeUnits().units())),
      field("tickSize", independentSignedLong(value.tickSize().raw())),
      field("expiryDay", independentOptionalLong(value.expiryDay())),
      field("settlementMode", independentText(value.settlementMode().name())),
      field("marginPolicyId", independentText(value.marginPolicyId())),
      field("liquidityPolicyId", independentText(value.liquidityPolicyId())),
      field("displayNameKey", independentText(value.displayNameKey())),
      field("status", independentText(value.status().name())),
      field("terminationPolicyId", independentOptionalText(value.terminationPolicyId()))
    };
  }

  private static Field[] marketBaseFields(MarketBaseSnapshot value) {
    return new Field[] {
      field("instrumentId", independentText(value.instrumentId())),
      field("instrumentSpecHash", independentHashRef(value.instrumentSpecHash())),
      field("dayId", independentSignedLong(value.dayId())),
      field("tick", independentSignedLong(value.tick())),
      field("generationId", independentText(value.generationId())),
      field("cleanMark", independentSignedLong(value.cleanMark().raw())),
      field("volatilityState", independentText(value.volatilityState().name())),
      field("eventTags", independentTextList(value.eventTags())),
      field("instrumentAvailability", independentText(value.instrumentAvailability().name())),
      field(
          "previousMarketBaseSnapshotHash",
          independentHashRef(value.previousMarketBaseSnapshotHash()))
    };
  }

  private static Field[] participantOpenFields(ParticipantOpenInput value) {
    return new Field[] {
      field("schemaVersion", independentUnsignedInt(value.schemaVersion())),
      field("inputId", independentText(value.inputId())),
      field("instrumentId", independentText(value.instrumentId())),
      field("instrumentSpecHash", independentHashRef(value.instrumentSpecHash())),
      field("dayId", independentSignedLong(value.dayId())),
      field("generationId", independentText(value.generationId())),
      field("seed", independentSignedLong(value.seed())),
      field("configHash", independentHashRef(value.configHash())),
      field("participantPolicyVersion", independentSignedLong(value.participantPolicyVersion())),
      field("instrumentStateVersion", independentSignedLong(value.instrumentStateVersion())),
      field("participantStateHash", independentHashRef(value.participantStateHash())),
      field("previousDaySummaryHash", independentOptionalHashRef(value.previousDaySummaryHash())),
      field("marketOpenBaseSnapshotHash", independentHashRef(value.marketOpenBaseSnapshotHash())),
      field("canonicalEncodingVersion", independentUnsignedInt(value.canonicalEncodingVersion())),
      field("retailActivityDeltaPpm", independentSignedLong(value.retailActivityDeltaPpm().ppm())),
      field(
          "institutionActivityDeltaPpm",
          independentSignedLong(value.institutionActivityDeltaPpm().ppm())),
      field(
          "factionActivityDeltaPpm", independentSignedLong(value.factionActivityDeltaPpm().ppm())),
      field("retailParticipationPpm", independentSignedLong(value.retailParticipationPpm().ppm())),
      field(
          "institutionParticipationPpm",
          independentSignedLong(value.institutionParticipationPpm().ppm())),
      field(
          "factionParticipationPpm", independentSignedLong(value.factionParticipationPpm().ppm())),
      field(
          "externalFlowPressureBps",
          independentSignedLong(value.externalFlowPressureBps().minorUnits())),
      field("attentionPpm", independentSignedLong(value.attentionPpm().ppm())),
      field("liquidityStressPpm", independentSignedLong(value.liquidityStressPpm().ppm())),
      field("borrowSupplyHintUnits", independentSignedLong(value.borrowSupplyHintUnits().units())),
      field("dataQuality", independentText(value.dataQuality().name()))
    };
  }

  private static Field[] participantLiquidityFields(ParticipantLiquidityInput value) {
    return new Field[] {
      field("schemaVersion", independentUnsignedInt(value.schemaVersion())),
      field("inputId", independentText(value.inputId())),
      field("openInputId", independentText(value.openInputId())),
      field("openInputHash", independentHashRef(value.openInputHash())),
      field("instrumentId", independentText(value.instrumentId())),
      field("dayId", independentSignedLong(value.dayId())),
      field("tick", independentSignedLong(value.tick())),
      field("generationId", independentText(value.generationId())),
      field("seed", independentSignedLong(value.seed())),
      field("configHash", independentHashRef(value.configHash())),
      field("participantPolicyVersion", independentSignedLong(value.participantPolicyVersion())),
      field("instrumentStateVersion", independentSignedLong(value.instrumentStateVersion())),
      field("participantStateHash", independentHashRef(value.participantStateHash())),
      field("marketBaseSnapshotHash", independentHashRef(value.marketBaseSnapshotHash())),
      field(
          "previousLiquiditySnapshotHash",
          independentHashRef(value.previousLiquiditySnapshotHash())),
      field("taskSetHash", independentHashRef(value.taskSetHash())),
      field("canonicalEncodingVersion", independentUnsignedInt(value.canonicalEncodingVersion())),
      field("retailFlowPpm", independentSignedLong(value.retailFlowPpm().ppm())),
      field("institutionFlowPpm", independentSignedLong(value.institutionFlowPpm().ppm())),
      field("factionFlowPpm", independentSignedLong(value.factionFlowPpm().ppm())),
      field("retailParticipationPpm", independentSignedLong(value.retailParticipationPpm().ppm())),
      field(
          "institutionParticipationPpm",
          independentSignedLong(value.institutionParticipationPpm().ppm())),
      field(
          "factionParticipationPpm", independentSignedLong(value.factionParticipationPpm().ppm())),
      field("borrowSupplyHintUnits", independentSignedLong(value.borrowSupplyHintUnits().units())),
      field("flowPressureBps", independentSignedLong(value.flowPressureBps().minorUnits())),
      field("attentionPpm", independentSignedLong(value.attentionPpm().ppm())),
      field("liquidityStressPpm", independentSignedLong(value.liquidityStressPpm().ppm())),
      field("dataQuality", independentText(value.dataQuality().name()))
    };
  }

  private static Field[] impactFields(ImpactState value) {
    return new Field[] {
      field("schemaVersion", independentUnsignedInt(value.schemaVersion())),
      field("canonicalEncodingVersion", independentUnsignedInt(value.canonicalEncodingVersion())),
      field("instrumentId", independentText(value.instrumentId())),
      field("permanentImpact", independentSignedLong(value.permanentImpact().minorUnits())),
      field(
          "permanentImpactCapBps",
          independentSignedLong(value.permanentImpactCapBps().minorUnits())),
      field(
          "inventoryPressureBps", independentSignedLong(value.inventoryPressureBps().minorUnits())),
      field(
          "inventoryPressureCapBps",
          independentSignedLong(value.inventoryPressureCapBps().minorUnits())),
      field("lastPressureInputHash", independentOptionalHashRef(value.lastPressureInputHash())),
      field("lastPressureFillId", independentOptionalText(value.lastPressureFillId())),
      field("lastDecayTick", independentSignedLong(value.lastDecayTick())),
      field("lastFillSeq", independentSignedLong(value.lastFillSeq())),
      field("mathAlgorithmVersion", independentText(value.mathAlgorithmVersion())),
      field("stateVersion", independentSignedLong(value.stateVersion()))
    };
  }

  private static Field[] liquiditySnapshotFields(LiquiditySnapshot value) {
    return new Field[] {
      field("schemaVersion", independentUnsignedInt(value.schemaVersion())),
      field("canonicalEncodingVersion", independentUnsignedInt(value.canonicalEncodingVersion())),
      field("instrumentId", independentText(value.instrumentId())),
      field("tick", independentSignedLong(value.tick())),
      field("dayId", independentSignedLong(value.dayId())),
      field("generationId", independentText(value.generationId())),
      field("cleanMark", independentSignedLong(value.cleanMark().raw())),
      field("bid", independentSignedLong(value.bid().raw())),
      field("ask", independentSignedLong(value.ask().raw())),
      field("spreadBps", independentSignedLong(value.spreadBps().minorUnits())),
      field("effectiveSpreadBps", independentSignedLong(value.effectiveSpreadBps().minorUnits())),
      field("lotSizeUnits", independentSignedLong(value.lotSizeUnits().units())),
      field("baseVolumeAtOpen", independentSignedLong(value.baseVolumeAtOpen().units())),
      field("tickBudget", independentSignedLong(value.tickBudget().units())),
      field("dailyPlayerBudget", independentSignedLong(value.dailyPlayerBudget().units())),
      field("dailyPlayerConsumed", independentSignedLong(value.dailyPlayerConsumed().units())),
      field("permanentImpact", independentSignedLong(value.permanentImpact().minorUnits())),
      field(
          "temporaryImpactCapBps",
          independentSignedLong(value.temporaryImpactCapBps().minorUnits())),
      field(
          "permanentImpactCapBps",
          independentSignedLong(value.permanentImpactCapBps().minorUnits())),
      field(
          "inventoryPressureBps", independentSignedLong(value.inventoryPressureBps().minorUnits())),
      field(
          "inventoryPressureCapBps",
          independentSignedLong(value.inventoryPressureCapBps().minorUnits())),
      field("impactStateVersion", independentSignedLong(value.impactStateVersion())),
      field("impactStateHash", independentHashRef(value.impactStateHash())),
      field("liquidityPolicyVersion", independentSignedLong(value.liquidityPolicyVersion())),
      field("liquidityPolicyHash", independentHashRef(value.liquidityPolicyHash())),
      field("marketBaseSnapshotHash", independentHashRef(value.marketBaseSnapshotHash())),
      field("participantOpenInputId", independentText(value.participantOpenInputId())),
      field("participantOpenInputHash", independentHashRef(value.participantOpenInputHash())),
      field("participantLiquidityInputId", independentText(value.participantLiquidityInputId())),
      field(
          "participantLiquidityInputHash",
          independentHashRef(value.participantLiquidityInputHash())),
      field("stateVersion", independentSignedLong(value.stateVersion()))
    };
  }

  private static Field[] liquidityDayStateFields(LiquidityDayState value) {
    return new Field[] {
      field("schemaVersion", independentUnsignedInt(value.schemaVersion())),
      field("canonicalEncodingVersion", independentUnsignedInt(value.canonicalEncodingVersion())),
      field("instrumentId", independentText(value.instrumentId())),
      field("dayId", independentSignedLong(value.dayId())),
      field("generationId", independentText(value.generationId())),
      field("liquidityPolicyVersion", independentSignedLong(value.liquidityPolicyVersion())),
      field("liquidityPolicyHash", independentHashRef(value.liquidityPolicyHash())),
      field("participantOpenInputId", independentText(value.participantOpenInputId())),
      field("participantOpenInputHash", independentHashRef(value.participantOpenInputHash())),
      field("baseVolumeAtOpen", independentSignedLong(value.baseVolumeAtOpen().units())),
      field("ticksPerDay", independentUnsignedInt(value.ticksPerDay())),
      field(
          "tickAllocationPolicyVersion",
          independentSignedLong(value.tickAllocationPolicyVersion())),
      field("tickAllocationPolicyHash", independentHashRef(value.tickAllocationPolicyHash())),
      field("tickCumulativeBudget", independentQuantityList(value.tickCumulativeBudget())),
      field("tickBudget", independentQuantityList(value.tickBudget())),
      field("tickAllocationCurveHash", independentHashRef(value.tickAllocationCurveHash())),
      field(
          "effectivePlayerParticipationPpm",
          independentSignedLong(value.effectivePlayerParticipationPpm().ppm())),
      field("dailyPlayerBudget", independentSignedLong(value.dailyPlayerBudget().units())),
      field("dailyPlayerConsumed", independentSignedLong(value.dailyPlayerConsumed().units())),
      field("tickConsumed", independentQuantityList(value.tickConsumed())),
      field("tickCursor", independentSignedLong(value.tickCursor())),
      field("lastCommittedFillSeq", independentSignedLong(value.lastCommittedFillSeq())),
      field("stateVersion", independentSignedLong(value.stateVersion()))
    };
  }

  private static String independentHash(String domain, Field... fields) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    write(output, independentText(domain));
    for (Field field : fields) {
      assertFalse(field.tag.contains("["));
      assertFalse(field.tag.contains("]"));
      write(output, independentText(field.tag));
      write(output, field.value);
    }
    return independentSha256(output.toByteArray());
  }

  private static Field field(String tag, byte[] value) {
    return new Field(tag, value);
  }

  private static byte[] independentUnsignedInt(int value) {
    if (value < 0) {
      throw new IllegalArgumentException("value must be non-negative");
    }
    return new byte[] {
      (byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value
    };
  }

  private static byte[] independentSignedLong(long value) {
    return new byte[] {
      (byte) (value >>> 56),
      (byte) (value >>> 48),
      (byte) (value >>> 40),
      (byte) (value >>> 32),
      (byte) (value >>> 24),
      (byte) (value >>> 16),
      (byte) (value >>> 8),
      (byte) value
    };
  }

  private static byte[] independentText(String value) {
    byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
    return concat(independentUnsignedInt(utf8.length), utf8);
  }

  private static byte[] independentOptionalLong(OptionalLong value) {
    if (!value.isPresent()) {
      return new byte[] {0};
    }
    return concat(new byte[] {1}, independentSignedLong(value.getAsLong()));
  }

  private static byte[] independentOptionalText(Optional<String> value) {
    if (!value.isPresent()) {
      return new byte[] {0};
    }
    return concat(new byte[] {1}, independentText(value.get()));
  }

  private static byte[] independentOptionalHashRef(Optional<String> value) {
    if (!value.isPresent()) {
      return new byte[] {0};
    }
    return concat(new byte[] {1}, independentHashRef(value.get()));
  }

  private static byte[] independentHashRef(String value) {
    byte[] decoded = new byte[32];
    for (int index = 0; index < decoded.length; index++) {
      int high = Character.digit(value.charAt(index * 2), 16);
      int low = Character.digit(value.charAt(index * 2 + 1), 16);
      decoded[index] = (byte) ((high << 4) | low);
    }
    return decoded;
  }

  private static byte[] independentTextList(List<String> values) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    write(output, independentUnsignedInt(values.size()));
    for (String value : values) {
      write(output, independentText(value));
    }
    return output.toByteArray();
  }

  private static byte[] independentQuantityList(List<Quantity> values) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    write(output, independentUnsignedInt(values.size()));
    for (Quantity value : values) {
      write(output, independentSignedLong(value.units()));
    }
    return output.toByteArray();
  }

  private static String independentSha256(byte[] value) {
    try {
      return hex(MessageDigest.getInstance("SHA-256").digest(value));
    } catch (NoSuchAlgorithmException exception) {
      throw new AssertionError(exception);
    }
  }

  private static byte[] concat(byte[]... values) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    for (byte[] value : values) {
      write(output, value);
    }
    return output.toByteArray();
  }

  private static void write(ByteArrayOutputStream output, byte[] value) {
    output.write(value, 0, value.length);
  }

  private static String hex(byte[] value) {
    StringBuilder result = new StringBuilder(value.length * 2);
    for (byte current : value) {
      int unsigned = current & 0xff;
      result.append(Character.forDigit(unsigned >>> 4, 16));
      result.append(Character.forDigit(unsigned & 0x0f, 16));
    }
    return result.toString();
  }

  private static int sum(Field[]... groups) {
    int total = 0;
    for (Field[] group : groups) {
      total += group.length;
    }
    return total;
  }

  private static final class Field {
    private final String tag;
    private final byte[] value;

    private Field(String tag, byte[] value) {
      this.tag = tag;
      this.value = value;
    }
  }
}
