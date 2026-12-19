/*
 * 测试职责：验证公司股票主键迁移影响清点覆盖订单、持仓、账本、市场和成交引用。
 * 失败不变量：清点必须只读、按旧主键稳定聚合，不能把未映射工具误报为迁移对象。
 */
package org.sectorbourse.application.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogInstrumentMigrationMapV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

class CompanyCatalogInstrumentMigrationImpactAnalyzerV1Test {
  @Test
  void countsEveryPersistedInstrumentReferenceOwner() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "migration-impact", 0L))
            .orderView()
            .get()
            .order();
    OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(
                order,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "migration-impact-fill"));
    assertTrue(result.orderView().isPresent());
    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId("fill-migration-impact-fill").get();
    RuntimeFillSnapshotV1 fills =
        new RuntimeFillSnapshotV1(
            Arrays.asList(record.beforeMarketState(), record.afterMarketState()),
            Collections.singletonList(record),
            fixture.fillRuntime.impactTransitionPolicy().get());
    CoreSessionRuntimeSnapshotV1 snapshot =
        new CoreSessionRuntimeSnapshotV1(
            "migration-impact-runtime",
            CashOrderTestFixture.GENERATION_ID,
            Arrays.asList("ledger", "positions", "orders", "fills"),
            repeat('a'),
            fixture.fillRuntime.impactTransitionPolicy().get(),
            CashOrderTestFixture.defaultPolicy(),
            fixture.ledger.captureSnapshot(),
            fixture.lotStore.captureSnapshot(),
            fixture.orders.captureSnapshot(),
            fills);
    CompanyCatalogInstrumentMigrationMapV1 mapping =
        CompanyCatalogInstrumentMigrationMapV1.of(
            Collections.singletonMap(CashOrderTestFixture.INSTRUMENT_ID, "eq.catalog-target"));

    CompanyCatalogInstrumentMigrationImpactAnalyzerV1.ImpactV1 impact =
        CompanyCatalogInstrumentMigrationImpactAnalyzerV1.analyze(snapshot, mapping);

    assertEquals(1, impact.orders());
    assertEquals(1, impact.positionLots());
    assertTrue(impact.ledgerPostings() > 0);
    assertEquals(1, impact.marketLanes());
    assertEquals(2, impact.fillMarketStates());
    assertEquals(1, impact.fillIntents());
    assertEquals(1, impact.fillAttributions());
    assertEquals(0, impact.terminationEvents());
    assertEquals(1, impact.referencesByLegacyInstrument().size());
    assertEquals(
        Integer.valueOf(impact.totalReferences()),
        impact.referencesByLegacyInstrument().get(CashOrderTestFixture.INSTRUMENT_ID));
    assertTrue(impact.requiresMigration());
  }

  @Test
  void unrelatedMappingProducesAnEmptyImpact() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    CoreSessionRuntimeSnapshotV1 snapshot =
        new CoreSessionRuntimeSnapshotV1(
            "migration-empty-runtime",
            CashOrderTestFixture.GENERATION_ID,
            Arrays.asList("ledger", "positions", "orders", "fills"),
            repeat('a'),
            fixture.fillRuntime.impactTransitionPolicy().get(),
            CashOrderTestFixture.defaultPolicy(),
            fixture.ledger.captureSnapshot(),
            fixture.lotStore.captureSnapshot(),
            fixture.orders.captureSnapshot(),
            fixture.fillRuntime.captureSnapshot());
    CompanyCatalogInstrumentMigrationMapV1 mapping =
        CompanyCatalogInstrumentMigrationMapV1.of(
            Collections.singletonMap("equity:missing", "eq.catalog-target"));

    CompanyCatalogInstrumentMigrationImpactAnalyzerV1.ImpactV1 impact =
        CompanyCatalogInstrumentMigrationImpactAnalyzerV1.analyze(snapshot, mapping);

    assertEquals(0, impact.totalReferences());
    assertFalse(impact.requiresMigration());
    assertTrue(impact.referencesByLegacyInstrument().isEmpty());
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
