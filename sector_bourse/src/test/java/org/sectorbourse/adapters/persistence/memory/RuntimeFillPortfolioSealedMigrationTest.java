/*
 * 测试职责：验证旧 v1-v4 完整 MARKET 向 sealed v5 的严格迁移预览、计数守恒和拒绝路径。
 * 边界：只构造进程内真实 committed fill 与旧编码文本，不写 StateStore、不切生产 mapper。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSealedMigrationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** 完整 fill portfolio 向 sealed v5 迁移预览的严格回归。 */
class RuntimeFillPortfolioSealedMigrationTest {
  private static final int FILL_COUNT = 20;

  @Test
  void previewsV4CompactWithExactPartitionCountsHashesAndRoundTripTarget() {
    MigrationFixture fixture = fixture();
    String sourceV4 =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactDeltaReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);
    RuntimeFillPortfolioSealedMigrationV1 preview =
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
            sourceV4, fixture.ledger, 4);
    RuntimeFillSealedPortfolioSnapshotV1 expectedSealed =
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(fixture.fullPortfolio, 4);

    assertEquals(4, preview.sourceEncodingVersion());
    assertEquals(sourceV4.contains("\"payload_codec\""), preview.sourceCompressed());
    assertEquals(fixture.fullPortfolio.stateHash(), preview.sourceStateHash());
    assertEquals(expectedSealed.stateHash(), preview.targetStateHash());
    assertEquals(1, preview.laneCount());
    int sourceStateCount = fixture.fullPortfolio.primary().marketHistory().size();
    int sourceRecordCount = fixture.fullPortfolio.primary().records().size();
    assertEquals(sourceStateCount, preview.sourceStateCount());
    assertEquals(4, preview.retainedStateCount());
    assertEquals(sourceStateCount - 4, preview.removedStateCount());
    assertEquals(sourceRecordCount, preview.sourceRecordCount());
    assertEquals(expectedSealed.primary().retainedRecords().size(), preview.retainedRecordCount());
    assertEquals(expectedSealed.primary().archivedRecords().size(), preview.archivedRecordCount());
    assertEquals(sourceV4.length(), preview.sourceChars());
    assertEquals(preview.sourceChars() - preview.encodedTargetChars(), preview.charsSaved());
    assertTrue(preview.strictlySmallerThanSource());
    assertTrue(preview.encodedTargetChars() <= preview.expandedTargetChars());
    assertEquals(64, preview.previewHash().length());
    assertEquals(64, preview.targetMarketTextHash().length());
    assertTrue(preview.targetMarketText().contains("\"canonical_encoding_version\":5"));
    assertEquals(
        expectedSealed,
        RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
            preview.targetMarketText(), fixture.transactionIndex));
    assertEquals(
        preview,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
            sourceV4, fixture.ledger, 4));
    assertEquals(
        preview.previewHash(),
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(sourceV4, fixture.ledger, 4)
            .previewHash());
    assertFalse(
        preview.targetCompressed()
            && preview.encodedTargetChars() >= preview.expandedTargetChars());
  }

  @Test
  void acceptsFullV1V2V4PortfoliosAndLegacySingleMarketSources() {
    MigrationFixture fixture = fixture();
    RuntimeFillSnapshotV1 fullLane = fixture.fullPortfolio.primary();
    String legacyV1 = RuntimeFillSnapshotCodec.encode(fullLane);
    String legacyV2 = RuntimeFillSnapshotCodec.encodeReferenced(fullLane, fixture.transactionIndex);
    String legacyV4 =
        RuntimeFillSnapshotCodec.encodeDeltaReferenced(fullLane, fixture.transactionIndex);
    String portfolioV1 = RuntimeFillPortfolioSnapshotCodec.encode(fixture.fullPortfolio);
    String portfolioV2 =
        RuntimeFillPortfolioSnapshotCodec.encodeReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);
    String portfolioV4 =
        RuntimeFillPortfolioSnapshotCodec.encodeDeltaReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);

    assertEquals(
        fixture.fullPortfolio.stateHash(),
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(legacyV1, fixture.ledger, 4)
            .sourceStateHash());
    assertEquals(
        2,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(legacyV2, fixture.ledger, 4)
            .sourceEncodingVersion());
    assertEquals(
        4,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(legacyV4, fixture.ledger, 4)
            .sourceEncodingVersion());
    assertEquals(
        4,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(legacyV4, fixture.ledger, 4)
            .sourceEncodingVersion());
    assertEquals(
        1,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                portfolioV1, fixture.ledger, 4)
            .sourceEncodingVersion());
    assertEquals(
        2,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                portfolioV2, fixture.ledger, 4)
            .sourceEncodingVersion());
    assertEquals(
        4,
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                portfolioV4, fixture.ledger, 4)
            .sourceEncodingVersion());
  }

  @Test
  void rejectsInvalidBudgetAlreadySealedMissingLedgerAndTamperedSource() {
    MigrationFixture fixture = fixture();
    String sourceV4 =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactDeltaReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);
    String sourceV4Plain =
        RuntimeFillPortfolioSnapshotCodec.encodeDeltaReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);
    RuntimeFillPortfolioSealedMigrationV1 preview =
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
            sourceV4, fixture.ledger, 4);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                sourceV4, fixture.ledger, 0));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                preview.targetMarketText(), fixture.ledger, 4));
    RuntimeLedgerSnapshotV1 missingLedger =
        new RuntimeLedgerSnapshotV1(
            Collections.singletonMap("other-account", Collections.emptyList()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                sourceV4, missingLedger, 4));
    String transactionId =
        fixture.fullPortfolio.primary().records().get(0).ledgerTransaction().transactionId();
    String tampered = sourceV4Plain.replace(transactionId, "missing-ledger-transaction");
    assertFalse(tampered.equals(sourceV4Plain));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                tampered, fixture.ledger, 4));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
                " " + sourceV4, fixture.ledger, 4));
  }

  private static MigrationFixture fixture() {
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy());
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < FILL_COUNT; index++) {
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "migration-order-%02d", index),
                  index));
      OrderV2 order = submitted.orderView().orElseThrow(AssertionError::new).order();
      OrderResultV1 filled =
          fixture.application.processTick(
              fixture.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "migration-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    RuntimeFillSnapshotV1 fullLane = fixture.fillRuntime.captureSnapshot();
    String instrumentId = fullLane.marketHistory().get(0).snapshot().instrumentId();
    RuntimeFillPortfolioSnapshotV1 fullPortfolio =
        new RuntimeFillPortfolioSnapshotV1(
            instrumentId, Collections.singletonMap(instrumentId, fullLane));
    RuntimeLedgerSnapshotV1 ledger = fixture.ledger.captureSnapshot();
    return new MigrationFixture(
        fullPortfolio, ledger, RuntimeLedgerSnapshotCodec.indexTransactions(ledger));
  }

  private static OrderReservationPolicyV1 policy() {
    return new OrderReservationPolicyV1(
        "fill-portfolio-migration-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class MigrationFixture {
    private final RuntimeFillPortfolioSnapshotV1 fullPortfolio;
    private final RuntimeLedgerSnapshotV1 ledger;
    private final RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex;

    private MigrationFixture(
        RuntimeFillPortfolioSnapshotV1 fullPortfolio,
        RuntimeLedgerSnapshotV1 ledger,
        RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
      this.fullPortfolio = fullPortfolio;
      this.ledger = ledger;
      this.transactionIndex = transactionIndex;
    }
  }
}
