/*
 * 测试职责：验证完整 fill 历史按近期状态预算分区后的闭包、封条归档、前缀承诺与失败闭合。
 * 边界：只构造进程内真实 committed fill，不启用生产裁剪，也不读写正式存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.RuntimeFillHistoryArchiveV1;
import org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** fill 有界快照分区的近期闭包与旧前缀承诺回归。 */
class RuntimeFillSealedSnapshotV1Test {
  @Test
  void unprunedPartitionKeepsWholeHistoryAndEmptyArchive() {
    RuntimeFillSnapshotV1 full = fiveFillSnapshot();
    int historySize = full.marketHistory().size();
    RuntimeFillSealedSnapshotV1 sealed = RuntimeFillSealedSnapshotV1.fromFull(full, historySize);
    RuntimeFillSealedSnapshotV1 repeated =
        RuntimeFillSealedSnapshotV1.fromFull(full, historySize + 3);

    assertFalse(sealed.isCompacted());
    assertFalse(sealed.retainedWindowBase().isPresent());
    assertEquals(full.marketHistory().get(0), sealed.initialMarketState());
    assertEquals(full.marketHistory(), sealed.retainedHistory());
    assertEquals(full.records(), sealed.retainedRecords());
    assertEquals(full, sealed.retainedSnapshot());
    assertEquals(full.marketHistory().get(historySize - 1), sealed.currentMarketState());
    assertTrue(sealed.archivedRecords().isEmpty());
    assertEquals(sealed, repeated);
    assertEquals(sealed.stateHash(), repeated.stateHash());
    assertTrue(sealed.stateHash().matches("[0-9a-f]{64}"));
    assertTrue(sealed.removedPrefixDigest().matches("[0-9a-f]{64}"));
    assertThrows(
        IllegalArgumentException.class, () -> RuntimeFillSealedSnapshotV1.fromFull(full, 0));
    assertThrows(NullPointerException.class, () -> RuntimeFillSealedSnapshotV1.fromFull(null, 4));
  }

  @Test
  void prunedPartitionRetainsRecentClosureAndSealsRemovedRecords() {
    RuntimeFillSnapshotV1 full = fiveFillSnapshot();
    int historySize = full.marketHistory().size();
    assertEquals(11, historySize);
    int retainedStateCount = 4;
    int cut = historySize - retainedStateCount;
    Map<FillStagedCommitMarketStateV1, Integer> indexes =
        new HashMap<FillStagedCommitMarketStateV1, Integer>();
    for (int index = 0; index < historySize; index++) {
      indexes.put(full.marketHistory().get(index), Integer.valueOf(index));
    }
    List<FillStagedCommitRecordV1> expectedArchived = new ArrayList<FillStagedCommitRecordV1>();
    List<FillStagedCommitRecordV1> expectedRetained = new ArrayList<FillStagedCommitRecordV1>();
    for (FillStagedCommitRecordV1 record : full.records()) {
      int beforeIndex = indexes.get(record.beforeMarketState()).intValue();
      if (beforeIndex < cut) {
        expectedArchived.add(record);
      } else {
        expectedRetained.add(record);
      }
    }

    RuntimeFillSealedSnapshotV1 sealed =
        RuntimeFillSealedSnapshotV1.fromFull(full, retainedStateCount);
    RuntimeFillSealedSnapshotV1 repeated =
        RuntimeFillSealedSnapshotV1.fromFull(full, retainedStateCount);
    RuntimeFillSealedSnapshotV1 lessCompacted =
        RuntimeFillSealedSnapshotV1.fromFull(full, retainedStateCount + 1);

    assertTrue(sealed.isCompacted());
    assertEquals(full.marketHistory().get(0), sealed.initialMarketState());
    assertEquals(Optional.of(full.marketHistory().get(cut)), sealed.retainedWindowBase());
    assertEquals(3, sealed.retainedTailStates().size());
    assertEquals(full.marketHistory().subList(cut, historySize), sealed.retainedHistory());
    assertEquals(full.marketHistory().get(historySize - 1), sealed.currentMarketState());
    assertEquals(expectedRetained, sealed.retainedRecords());
    assertEquals(expectedArchived.size(), sealed.archivedRecords().size());
    for (FillStagedCommitRecordV1 archived : expectedArchived) {
      assertTrue(sealed.archivedRecords().matches(archived));
    }
    RuntimeFillSnapshotV1 expectedRetainedSnapshot =
        new RuntimeFillSnapshotV1(
            full.marketHistory().subList(cut, historySize),
            expectedRetained,
            full.impactTransitionPolicy());
    assertEquals(expectedRetainedSnapshot, sealed.retainedSnapshot());
    assertEquals(sealed, repeated);
    assertEquals(sealed.stateHash(), repeated.stateHash());
    assertNotEquals(sealed.removedPrefixDigest(), lessCompacted.removedPrefixDigest());
    assertNotEquals(sealed.stateHash(), lessCompacted.stateHash());
    assertEquals(historySize, full.marketHistory().size());
  }

  @Test
  void restoreRejectsWrongVersionPrefixOverlapAndWindowIdentity() {
    RuntimeFillSnapshotV1 full = fiveFillSnapshot();
    RuntimeFillSealedSnapshotV1 sealed = RuntimeFillSealedSnapshotV1.fromFull(full, 4);
    FillStagedCommitRecordV1 retained = sealed.retainedRecords().get(0);
    RuntimeFillHistoryArchiveV1 overlappingArchive =
        RuntimeFillHistoryArchiveV1.of(
            Collections.singletonList(RuntimeFillRecordSealV1.from(retained)));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION + 1,
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                sealed.removedPrefixDigest(),
                sealed.impactTransitionPolicy()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                overlappingArchive,
                sealed.removedPrefixDigest(),
                sealed.impactTransitionPolicy()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                "bad-digest",
                sealed.impactTransitionPolicy()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
                sealed.initialMarketState(),
                Optional.of(sealed.initialMarketState()),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                sealed.removedPrefixDigest(),
                sealed.impactTransitionPolicy()));
    RuntimeFillSealedSnapshotV1 unpruned =
        RuntimeFillSealedSnapshotV1.fromFull(full, full.marketHistory().size());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
                unpruned.initialMarketState(),
                unpruned.retainedWindowBase(),
                unpruned.retainedTailStates(),
                unpruned.retainedRecords(),
                unpruned.archivedRecords(),
                sealed.removedPrefixDigest(),
                unpruned.displayHistory(),
                unpruned.impactTransitionPolicy()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                unpruned.removedPrefixDigest(),
                sealed.displayHistory(),
                sealed.impactTransitionPolicy()));

    RuntimeFillRecordSealV1 archived = sealed.archivedRecords().seals().get(0);
    RuntimeFillRecordSealV1 wrongGeneration =
        RuntimeFillRecordSealV1.restore(
            archived.schemaVersion(),
            archived.fillId(),
            archived.accountId(),
            "0000000002",
            archived.journalIdempotencyKey(),
            archived.ledgerTransactionId(),
            archived.ledgerStagingTokenId(),
            archived.instrumentId(),
            archived.dayId(),
            archived.tick(),
            archived.impactTransitionPolicyHash(),
            archived.recordDigest(),
            archived.beforeMarketStateDigest(),
            archived.afterMarketStateDigest());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                RuntimeFillHistoryArchiveV1.of(Collections.singletonList(wrongGeneration)),
                sealed.removedPrefixDigest(),
                sealed.impactTransitionPolicy()));
  }

  @Test
  void restoreRejectsDisplayHistoryOutsideRetainedSuffixAndLimit() {
    RuntimeFillSnapshotV1 full = fiveFillSnapshot();
    RuntimeFillSealedSnapshotV1 sealed = RuntimeFillSealedSnapshotV1.fromFull(full, 4);
    List<CommittedPriceSampleV1> alteredSuffix =
        new ArrayList<CommittedPriceSampleV1>(sealed.displayHistory());
    int retainedStart = alteredSuffix.size() - sealed.retainedHistory().size();
    CommittedPriceSampleV1 original = alteredSuffix.get(retainedStart);
    alteredSuffix.set(
        retainedStart,
        new CommittedPriceSampleV1(
            original.dayId(),
            original.tick(),
            Price.ofRaw(original.price().raw() + 1L),
            original.marketActivityVolumeUnits()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                sealed.schemaVersion(),
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                sealed.removedPrefixDigest(),
                alteredSuffix,
                sealed.impactTransitionPolicy()));

    List<CommittedPriceSampleV1> incompleteSuffix =
        new ArrayList<CommittedPriceSampleV1>(
            sealed
                .displayHistory()
                .subList(sealed.displayHistory().size() - 1, sealed.displayHistory().size()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                sealed.schemaVersion(),
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                sealed.removedPrefixDigest(),
                incompleteSuffix,
                sealed.impactTransitionPolicy()));

    List<CommittedPriceSampleV1> outOfOrder =
        new ArrayList<CommittedPriceSampleV1>(sealed.displayHistory());
    outOfOrder.set(
        0,
        new CommittedPriceSampleV1(
            sealed.currentMarketState().snapshot().dayId() + 1L,
            0L,
            outOfOrder.get(0).price(),
            0L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                sealed.schemaVersion(),
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                sealed.removedPrefixDigest(),
                outOfOrder,
                sealed.impactTransitionPolicy()));

    List<CommittedPriceSampleV1> oversized =
        new ArrayList<CommittedPriceSampleV1>(
            Collections.nCopies(
                RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES + 1,
                sealed.displayHistory().get(sealed.displayHistory().size() - 1)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotV1.restore(
                sealed.schemaVersion(),
                sealed.initialMarketState(),
                sealed.retainedWindowBase(),
                sealed.retainedTailStates(),
                sealed.retainedRecords(),
                sealed.archivedRecords(),
                sealed.removedPrefixDigest(),
                oversized,
                sealed.impactTransitionPolicy()));
  }

  @Test
  void rollingRecompactUpdatesPrefixChainAndPreservesDisplayHistory() {
    RuntimeFillSnapshotV1 full = fiveFillSnapshot();
    RuntimeFillSealedSnapshotV1 unpruned =
        RuntimeFillSealedSnapshotV1.fromFull(full, full.marketHistory().size());
    RuntimeFillSealedSnapshotV1 firstRolling = unpruned.recompact(4).recompact(4);
    RuntimeFillSealedSnapshotV1 secondRolling = firstRolling.recompact(2);

    assertEquals(RuntimeFillSealedSnapshotV1.SCHEMA_VERSION, firstRolling.schemaVersion());
    assertFalse(unpruned.displayHistory().isEmpty());
    assertEquals(unpruned.displayHistory(), firstRolling.displayHistory());
    assertEquals(unpruned.displayHistory(), secondRolling.displayHistory());
    assertEquals(4, firstRolling.retainedHistory().size());
    assertEquals(2, secondRolling.retainedHistory().size());
    assertTrue(secondRolling.archivedRecords().size() > 0);
    assertTrue(secondRolling.archivedRecords().size() >= firstRolling.archivedRecords().size());
    assertNotEquals(firstRolling.removedPrefixDigest(), secondRolling.removedPrefixDigest());
    assertEquals(
        secondRolling,
        RuntimeFillSealedSnapshotV1.restore(
            secondRolling.schemaVersion(),
            secondRolling.initialMarketState(),
            secondRolling.retainedWindowBase(),
            secondRolling.retainedTailStates(),
            secondRolling.retainedRecords(),
            secondRolling.archivedRecords(),
            secondRolling.removedPrefixDigest(),
            secondRolling.displayHistory(),
            secondRolling.impactTransitionPolicy()));
  }

  private static RuntimeFillSnapshotV1 fiveFillSnapshot() {
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy());
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < 5; index++) {
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "sealed-order-%02d", index),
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
                  String.format(Locale.ROOT, "sealed-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    return fixture.fillRuntime.captureSnapshot();
  }

  private static OrderReservationPolicyV1 policy() {
    return new OrderReservationPolicyV1(
        "fill-sealed-snapshot-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }
}
