// 覆盖组合级校验器对 schema 构造器故意不校验的跨对象引用的拒绝能力。
// 保护不变量：合法创世与已链接 DAG 通过校验；跨域哈希、过期上游引用、冲击状态投影或哈希不匹配均被拒绝。
// 失败诊断方向：断言异常消息包含具体字段标签，若标签变化需同步更新校验器与夹具的字段命名。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 针对 schema 构造器不得校验的引用的组合级别覆盖。 */
class MarketSchemaDagValidatorTest {
  @Test
  void validGenesisAndLinkedDagsPassCompositionValidation() {
    MarketSchemaFixtures.Dag genesisDag = MarketSchemaFixtures.defaultDag();

    MarketBaseSnapshot currentBase =
        MarketSchemaFixtures.base(
            genesisDag.spec,
            42L,
            8L,
            genesisDag.base.eventTags(),
            genesisDag.base.marketBaseSnapshotHash());
    ParticipantOpenInput currentOpen = MarketSchemaFixtures.open(genesisDag.spec, currentBase);
    ParticipantLiquidityInput currentParticipant =
        MarketSchemaFixtures.participant(
            currentOpen, currentBase, 8L, genesisDag.snapshot.snapshotHash());
    LiquiditySnapshot currentSnapshot =
        MarketSchemaFixtures.snapshot(
            currentBase,
            currentOpen,
            currentParticipant,
            genesisDag.impact,
            genesisDag.spec.lotSizeUnits(),
            13L);
    LiquidityDayState currentDay = MarketSchemaFixtures.day(currentOpen);
    MarketSchemaFixtures.Dag linkedDag =
        new MarketSchemaFixtures.Dag(
            genesisDag.spec,
            currentBase,
            currentOpen,
            currentParticipant,
            genesisDag.impact,
            currentSnapshot,
            currentDay);

    assertDoesNotThrow(() -> MarketSchemaDagValidator.validate(genesisDag));
    assertDoesNotThrow(
        () -> MarketSchemaDagValidator.validate(linkedDag, genesisDag.base, genesisDag.snapshot));
  }

  @Test
  void rejectsWellFormedHashReferenceFromTheWrongDomain() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    MarketBaseSnapshot wrongDomainBase =
        MarketBaseSnapshot.create(
            MarketSchemaFixtures.INSTRUMENT_ID,
            baseline.impact.impactStateHash(),
            baseline.base.dayId(),
            baseline.base.tick(),
            baseline.base.generationId(),
            baseline.base.cleanMark(),
            baseline.base.volatilityState(),
            baseline.base.eventTags(),
            baseline.base.instrumentAvailability(),
            baseline.base.previousMarketBaseSnapshotHash());
    ParticipantOpenInput open = MarketSchemaFixtures.open(baseline.spec, wrongDomainBase);
    ParticipantLiquidityInput participant =
        MarketSchemaFixtures.participant(
            open, wrongDomainBase, 7L, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    LiquiditySnapshot snapshot =
        MarketSchemaFixtures.snapshot(
            wrongDomainBase, open, participant, baseline.impact, baseline.spec.lotSizeUnits(), 12L);
    MarketSchemaFixtures.Dag wrongDomainDag =
        new MarketSchemaFixtures.Dag(
            baseline.spec,
            wrongDomainBase,
            open,
            participant,
            baseline.impact,
            snapshot,
            MarketSchemaFixtures.day(open));

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () -> MarketSchemaDagValidator.validate(wrongDomainDag));

    assertTrue(error.getMessage().contains("base.instrumentSpecHash"));
  }

  @Test
  void rejectsStaleUpstreamParticipantReferences() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    InstrumentSpec changedSpec = MarketSchemaFixtures.spec("SXB-BETA");
    MarketBaseSnapshot currentBase = MarketSchemaFixtures.base(changedSpec);
    ParticipantOpenInput currentOpen = MarketSchemaFixtures.open(changedSpec, currentBase);
    ParticipantLiquidityInput staleParticipant = baseline.participant;
    LiquiditySnapshot currentSnapshot =
        MarketSchemaFixtures.snapshot(
            currentBase,
            currentOpen,
            staleParticipant,
            baseline.impact,
            changedSpec.lotSizeUnits(),
            12L);
    MarketSchemaFixtures.Dag staleDag =
        new MarketSchemaFixtures.Dag(
            changedSpec,
            currentBase,
            currentOpen,
            staleParticipant,
            baseline.impact,
            currentSnapshot,
            MarketSchemaFixtures.day(currentOpen));

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class, () -> MarketSchemaDagValidator.validate(staleDag));

    assertTrue(error.getMessage().contains("participant.openInputHash"));
  }

  @Test
  void rejectsMismatchedImpactStateProjection() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    LiquiditySnapshot mismatchedSnapshot =
        MarketSchemaFixtures.snapshotWithImpactReference(
            baseline.base,
            baseline.open,
            baseline.participant,
            baseline.impact,
            RateBps.ofMinorUnits(12001L),
            baseline.impact.stateVersion(),
            baseline.impact.impactStateHash(),
            baseline.spec.lotSizeUnits(),
            12L);
    MarketSchemaFixtures.Dag mismatchedDag = replaceSnapshot(baseline, mismatchedSnapshot);

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class, () -> MarketSchemaDagValidator.validate(mismatchedDag));

    assertTrue(error.getMessage().contains("snapshot.permanentImpact"));
  }

  @Test
  void rejectsMismatchedImpactStateHash() {
    MarketSchemaFixtures.Dag baseline = MarketSchemaFixtures.defaultDag();
    LiquiditySnapshot mismatchedSnapshot =
        MarketSchemaFixtures.snapshotWithImpactReference(
            baseline.base,
            baseline.open,
            baseline.participant,
            baseline.impact,
            baseline.impact.permanentImpact(),
            baseline.impact.stateVersion(),
            MarketSchemaFixtures.LIQUIDITY_POLICY_HASH,
            baseline.spec.lotSizeUnits(),
            12L);
    MarketSchemaFixtures.Dag mismatchedDag = replaceSnapshot(baseline, mismatchedSnapshot);

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class, () -> MarketSchemaDagValidator.validate(mismatchedDag));

    assertTrue(error.getMessage().contains("snapshot.impactStateHash"));
  }

  private static MarketSchemaFixtures.Dag replaceSnapshot(
      MarketSchemaFixtures.Dag baseline, LiquiditySnapshot snapshot) {
    return new MarketSchemaFixtures.Dag(
        baseline.spec,
        baseline.base,
        baseline.open,
        baseline.participant,
        baseline.impact,
        snapshot,
        baseline.day);
  }
}
