// 验证七对象市场 DAG 的前向引用闭合：每个下游对象必须持有上游对象的精确哈希，且创世引用不得自指。
// 保护不变量：各域变体只改变自身哈希，重建后传播到全部依赖对象，而独立域（如冲击状态）保持不变。
// 同时锁定同日与跨日引用在首次提交后不得回退为创世哈希，以及列表入参防御性拷贝、字段 final 私有等不可变契约。
// 失败诊断方向：哈希不匹配时先核对夹具的构建顺序，再检查规范哈希重算是否与对象内存储一致。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 完整的 DAG 传播、隔离和不可变值对象测试。 */
class MarketSchemaDagTest {
  @Test
  void completeDagClosesEveryForwardReferenceWithoutGenesisSelfHashes() {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();

    assertEquals(dag.spec.instrumentSpecHash(), dag.base.instrumentSpecHash());
    assertEquals(dag.spec.instrumentSpecHash(), dag.open.instrumentSpecHash());
    assertEquals(dag.base.marketBaseSnapshotHash(), dag.open.marketOpenBaseSnapshotHash());
    assertEquals(dag.open.inputId(), dag.participant.openInputId());
    assertEquals(dag.open.inputHash(), dag.participant.openInputHash());
    assertEquals(dag.base.marketBaseSnapshotHash(), dag.participant.marketBaseSnapshotHash());
    assertEquals(dag.base.marketBaseSnapshotHash(), dag.snapshot.marketBaseSnapshotHash());
    assertEquals(dag.open.inputId(), dag.snapshot.participantOpenInputId());
    assertEquals(dag.open.inputHash(), dag.snapshot.participantOpenInputHash());
    assertEquals(dag.participant.inputId(), dag.snapshot.participantLiquidityInputId());
    assertEquals(dag.participant.inputHash(), dag.snapshot.participantLiquidityInputHash());
    assertEquals(dag.impact.impactStateHash(), dag.snapshot.impactStateHash());
    assertEquals(dag.impact.stateVersion(), dag.snapshot.impactStateVersion());
    assertEquals(dag.open.inputId(), dag.day.participantOpenInputId());
    assertEquals(dag.open.inputHash(), dag.day.participantOpenInputHash());
    assertEquals(
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH, dag.base.previousMarketBaseSnapshotHash());
    assertEquals(
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        dag.participant.previousLiquiditySnapshotHash());
    assertNotEquals(dag.snapshot.snapshotHash(), dag.participant.previousLiquiditySnapshotHash());

    List<String> hashes =
        Arrays.asList(
            dag.spec.instrumentSpecHash(),
            dag.base.marketBaseSnapshotHash(),
            dag.open.inputHash(),
            dag.participant.inputHash(),
            dag.impact.impactStateHash(),
            dag.snapshot.snapshotHash(),
            dag.day.liquidityDayStateHash());
    for (String hash : hashes) {
      assertTrue(hash.matches("[0-9a-f]{64}"));
      assertNotEquals(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH, hash);
    }
    for (int left = 0; left < hashes.size(); left++) {
      for (int right = left + 1; right < hashes.size(); right++) {
        assertNotEquals(hashes.get(left), hashes.get(right));
      }
    }
  }

  @Test
  void eachDomainVariantChangesOnlyItsOwnHashUntilDependentsAreRebuilt() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    String baselineBaseHash = baseline.base.marketBaseSnapshotHash();
    String baselineOpenHash = baseline.open.inputHash();
    String baselineParticipantHash = baseline.participant.inputHash();
    String baselineImpactHash = baseline.impact.impactStateHash();
    String baselineSnapshotHash = baseline.snapshot.snapshotHash();
    String baselineDayHash = baseline.day.liquidityDayStateHash();

    InstrumentSpec changedSpec = MarketSchemaFixtures.spec("SXB-BETA");
    MarketBaseSnapshot changedBase =
        MarketSchemaFixtures.base(baseline.spec, 8L, Arrays.asList("DIVIDEND", "GUIDANCE"));
    ParticipantOpenInput changedOpen =
        MarketSchemaFixtures.open(
            baseline.spec, baseline.base, -20261203L, Optional.<String>empty());
    ParticipantLiquidityInput changedParticipant =
        MarketSchemaFixtures.participant(
            baseline.open, baseline.base, 7L, MarketSchemaFixtures.PREVIOUS_SNAPSHOT_HASH);
    ImpactState changedImpact =
        MarketSchemaFixtures.impact(
            MarketSchemaFixtures.POSITIVE_RATE,
            RateBps.ofMinorUnits(50000L),
            MarketSchemaFixtures.NEGATIVE_RATE,
            40000L,
            11L);
    LiquiditySnapshot changedSnapshot =
        MarketSchemaFixtures.snapshot(
            baseline.base,
            baseline.open,
            baseline.participant,
            baseline.impact,
            baseline.spec.lotSizeUnits(),
            13L);
    LiquidityDayState changedDay =
        MarketSchemaFixtures.day(
            baseline.open,
            Arrays.asList(
                Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L)),
            Arrays.asList(
                Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L)),
            Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
            4000L,
            1L,
            13L);

    assertNotEquals(baseline.spec.instrumentSpecHash(), changedSpec.instrumentSpecHash());
    assertNotEquals(baselineBaseHash, changedBase.marketBaseSnapshotHash());
    assertNotEquals(baselineOpenHash, changedOpen.inputHash());
    assertNotEquals(baselineParticipantHash, changedParticipant.inputHash());
    assertNotEquals(baselineImpactHash, changedImpact.impactStateHash());
    assertNotEquals(baselineSnapshotHash, changedSnapshot.snapshotHash());
    assertNotEquals(baselineDayHash, changedDay.liquidityDayStateHash());

    assertEquals(baselineBaseHash, baseline.base.marketBaseSnapshotHash());
    assertEquals(baselineOpenHash, baseline.open.inputHash());
    assertEquals(baselineParticipantHash, baseline.participant.inputHash());
    assertEquals(baselineImpactHash, baseline.impact.impactStateHash());
    assertEquals(baselineSnapshotHash, baseline.snapshot.snapshotHash());
    assertEquals(baselineDayHash, baseline.day.liquidityDayStateHash());
  }

  @Test
  void rebuildingAfterSpecChangePropagatesEveryDependentHash() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    InstrumentSpec changedSpec = MarketSchemaFixtures.spec("SXB-BETA");
    MarketSchemaFixtures.Dag rebuilt = MarketSchemaFixtures.rebuild(changedSpec);

    assertNotEquals(baseline.spec.instrumentSpecHash(), rebuilt.spec.instrumentSpecHash());
    assertNotEquals(baseline.base.marketBaseSnapshotHash(), rebuilt.base.marketBaseSnapshotHash());
    assertNotEquals(baseline.open.inputHash(), rebuilt.open.inputHash());
    assertNotEquals(baseline.participant.inputHash(), rebuilt.participant.inputHash());
    assertNotEquals(baseline.snapshot.snapshotHash(), rebuilt.snapshot.snapshotHash());
    assertNotEquals(baseline.day.liquidityDayStateHash(), rebuilt.day.liquidityDayStateHash());
    assertEquals(baseline.impact.impactStateHash(), rebuilt.impact.impactStateHash());
  }

  @Test
  void sameDayAndCrossDayReferencesNeverResetToGenesisAfterFirstCommit() {
    InstrumentSpec spec = MarketSchemaFixtures.spec();
    MarketBaseSnapshot first =
        MarketSchemaFixtures.base(
            spec,
            42L,
            7L,
            Collections.<String>emptyList(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    MarketBaseSnapshot sameDay =
        MarketSchemaFixtures.base(
            spec, 42L, 8L, Collections.<String>emptyList(), first.marketBaseSnapshotHash());
    MarketBaseSnapshot nextDay =
        MarketSchemaFixtures.base(
            spec, 43L, 0L, Collections.<String>emptyList(), first.marketBaseSnapshotHash());
    ParticipantOpenInput open = MarketSchemaFixtures.open(spec, nextDay);
    String firstFinalSnapshotHash = MarketSchemaFixtures.PREVIOUS_SNAPSHOT_HASH;
    ParticipantLiquidityInput sameDayInput =
        MarketSchemaFixtures.participant(open, sameDay, 42L, 8L, firstFinalSnapshotHash);
    ParticipantLiquidityInput nextDayInput =
        MarketSchemaFixtures.participant(open, nextDay, 43L, 0L, firstFinalSnapshotHash);

    assertEquals(first.marketBaseSnapshotHash(), sameDay.previousMarketBaseSnapshotHash());
    assertEquals(first.marketBaseSnapshotHash(), nextDay.previousMarketBaseSnapshotHash());
    assertEquals(firstFinalSnapshotHash, sameDayInput.previousLiquiditySnapshotHash());
    assertEquals(firstFinalSnapshotHash, nextDayInput.previousLiquiditySnapshotHash());
    assertNotEquals(sameDayInput.inputHash(), nextDayInput.inputHash());
  }

  @Test
  void snapshotAndSpecLotMismatchIsAcceptedOnlyUntilCompositionChecksIt() {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();
    Quantity differentLot = Quantity.ofUnits(11L);
    LiquiditySnapshot snapshot =
        MarketSchemaFixtures.snapshot(
            dag.base, dag.open, dag.participant, dag.impact, differentLot, 12L);

    assertEquals(10L, dag.spec.lotSizeUnits().units());
    assertEquals(11L, snapshot.lotSizeUnits().units());
    assertThrows(
        IllegalArgumentException.class, () -> rejectCrossObjectLotMismatch(dag.spec, snapshot));
  }

  @Test
  void listSourcesAreCopiedAndEverySchemaFieldIsFinalAndPrivate() {
    InstrumentSpec spec = MarketSchemaFixtures.spec();
    List<String> mutableTags = new ArrayList<String>();
    mutableTags.add("DIVIDEND");
    mutableTags.add("GUIDANCE");
    MarketBaseSnapshot base = MarketSchemaFixtures.base(spec, 7L, mutableTags);
    mutableTags.add("SPLIT");

    assertEquals(Arrays.asList("DIVIDEND", "GUIDANCE"), base.eventTags());
    assertThrows(UnsupportedOperationException.class, () -> base.eventTags().add("SPLIT"));

    List<Quantity> mutableCumulative =
        new ArrayList<Quantity>(
            Arrays.asList(
                Quantity.ofUnits(10000L), Quantity.ofUnits(25000L), Quantity.ofUnits(40000L)));
    List<Quantity> mutableBudget =
        new ArrayList<Quantity>(
            Arrays.asList(
                Quantity.ofUnits(10000L), Quantity.ofUnits(15000L), Quantity.ofUnits(15000L)));
    List<Quantity> mutableConsumed =
        new ArrayList<Quantity>(
            Arrays.asList(Quantity.ofUnits(4000L), Quantity.ofUnits(0L), Quantity.ofUnits(0L)));
    ParticipantOpenInput open = MarketSchemaFixtures.open(spec, base);
    LiquidityDayState day =
        MarketSchemaFixtures.day(
            open, mutableCumulative, mutableBudget, mutableConsumed, 4000L, 1L, 12L);
    mutableCumulative.clear();
    mutableBudget.clear();
    mutableConsumed.clear();

    assertEquals(3, day.tickCumulativeBudget().size());
    assertEquals(3, day.tickBudget().size());
    assertEquals(3, day.tickConsumed().size());
    assertThrows(
        UnsupportedOperationException.class,
        () -> day.tickCumulativeBudget().add(Quantity.ofUnits(50000L)));
    assertThrows(
        UnsupportedOperationException.class, () -> day.tickBudget().add(Quantity.ofUnits(1L)));
    assertThrows(
        UnsupportedOperationException.class, () -> day.tickConsumed().add(Quantity.ofUnits(1L)));

    assertImmutableSchemaClass(InstrumentSpec.class, 14);
    assertImmutableSchemaClass(MarketBaseSnapshot.class, 10);
    assertImmutableSchemaClass(ParticipantOpenInput.class, 25);
    assertImmutableSchemaClass(ParticipantLiquidityInput.class, 28);
    assertImmutableSchemaClass(ImpactState.class, 13);
    assertImmutableSchemaClass(LiquiditySnapshot.class, 31);
    assertImmutableSchemaClass(LiquidityDayState.class, 23);
  }

  @Test
  void progressReusingCurrentConsumptionMatchesRegularFactoryAndDoesNotExposeItsList() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    LiquidityDayState progressed = baseline.day.withProgress(Quantity.ofUnits(4000L), 2L, 10L, 13L);
    LiquidityDayState expected =
        MarketSchemaFixtures.day(
            baseline.open,
            baseline.day.tickCumulativeBudget(),
            baseline.day.tickBudget(),
            baseline.day.tickConsumed(),
            4000L,
            2L,
            13L);

    assertEquals(expected.liquidityDayStateHash(), progressed.liquidityDayStateHash());
    assertEquals(2L, progressed.tickCursor());
    assertEquals(13L, progressed.stateVersion());
    List<Quantity> detached = progressed.tickConsumed();
    assertThrows(UnsupportedOperationException.class, () -> detached.set(0, Quantity.ofUnits(1L)));
    assertEquals(4000L, progressed.tickConsumed().get(0).units());
  }

  @Test
  void optionalReferenceChangesPropagateIntoTheOwningCanonicalHash() {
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

    assertNotEquals(baseline.open.inputHash(), withSummary.inputHash());
    assertNotEquals(baseline.impact.impactStateHash(), withPressure.impactStateHash());
  }

  @Test
  void insufficientAndTamperedGeneratedHashesAreRejectedByConsumers() {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketBaseSnapshot.create(
                MarketSchemaFixtures.INSTRUMENT_ID,
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                42L,
                7L,
                MarketSchemaFixtures.GENERATION_ID,
                MarketSchemaFixtures.CLEAN_MARK,
                VolatilityState.NORMAL,
                Arrays.asList("DIVIDEND"),
                InstrumentAvailability.TRADABLE,
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.open(
                dag.spec,
                dag.base,
                dag.open.seed(),
                Optional.of(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSchemaFixtures.participant(
                dag.open, dag.base, 7L, "SHA256:" + MarketSchemaFixtures.PREVIOUS_SNAPSHOT_HASH));
  }

  private static void assertImmutableSchemaClass(Class<?> type, int canonicalFieldCount) {
    assertTrue(Modifier.isFinal(type.getModifiers()));
    Field[] fields = type.getDeclaredFields();
    for (Field field : fields) {
      assertTrue(Modifier.isPrivate(field.getModifiers()), type.getSimpleName());
      assertTrue(Modifier.isFinal(field.getModifiers()), type.getSimpleName());
    }
    assertEquals(canonicalFieldCount + 1, fields.length);
    for (Constructor<?> constructor : type.getDeclaredConstructors()) {
      assertFalse(Modifier.isPublic(constructor.getModifiers()), type.getSimpleName());
    }
    boolean foundCreate = false;
    for (Method method : type.getDeclaredMethods()) {
      String methodName = method.getName();
      boolean setter =
          methodName.startsWith("set")
              && methodName.length() > 3
              && Character.isUpperCase(methodName.charAt(3));
      assertFalse(setter, type.getSimpleName());
      if (method.getName().equals("create") && Modifier.isPublic(method.getModifiers())) {
        foundCreate = true;
        assertEquals(canonicalFieldCount, method.getParameterTypes().length);
      }
    }
    assertTrue(foundCreate, type.getSimpleName());
  }

  private static void rejectCrossObjectLotMismatch(
      InstrumentSpec spec, LiquiditySnapshot snapshot) {
    if (!spec.lotSizeUnits().equals(snapshot.lotSizeUnits())) {
      throw new IllegalArgumentException("snapshot lot size does not match resolved spec");
    }
  }
}
