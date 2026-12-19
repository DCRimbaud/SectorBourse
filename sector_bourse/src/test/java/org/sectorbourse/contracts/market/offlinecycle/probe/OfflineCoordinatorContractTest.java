// 直接构造离线协调器命令结果对象，验证其不变量而非持久化路径。
// 锁定：COMMITTED/REPLAYED 状态必须携带回执与被观察根，回执命令类型须匹配，
// 回执提交序列不得越过被观察根序列；违反任一即抛 IllegalArgumentException。
// 失败时优先检查根序列与回执的先后关系是否被反转。

package org.sectorbourse.contracts.market.offlinecycle.probe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;

/** 针对非持久化离线协调器结果的直接契约测试。 */
class OfflineCoordinatorContractTest {
  @Test
  void successResultAcceptsReceiptBehindTheObservedRoot() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();

    OfflineMarketCommandResultV1 result =
        new OfflineMarketCommandResultV1(
            OfflineMarketCommandStatusV1.COMMITTED,
            OfflineMarketCommandKindV1.OPEN_DAY,
            Optional.of(graph.receipt()),
            graph.root().rootSequence() + 1L,
            Optional.of(new NonGenesisHashRefV1(graph.root().rootHash().value())),
            Optional.of(OfflineMarketPhaseV1.DAY_OPEN),
            Optional.<OfflineMarketReasonCodeV1>empty());

    assertEquals(
        graph.receipt().committedRootSequence(), result.receipt().get().committedRootSequence());
    assertEquals(graph.root().rootSequence() + 1L, result.observedRootSequence());
  }

  @Test
  void committedResultRejectsReceiptCommandKindMismatch() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketCommandResultV1(
                OfflineMarketCommandStatusV1.COMMITTED,
                OfflineMarketCommandKindV1.PROCESS_TICK,
                Optional.of(graph.receipt()),
                graph.root().rootSequence(),
                Optional.of(new NonGenesisHashRefV1(graph.root().rootHash().value())),
                Optional.of(graph.root().phase()),
                Optional.<OfflineMarketReasonCodeV1>empty()));
  }

  @Test
  void successfulResultStatusesRejectMissingObservedRoot() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketCommandResultV1(
                OfflineMarketCommandStatusV1.COMMITTED,
                OfflineMarketCommandKindV1.OPEN_DAY,
                Optional.of(graph.receipt()),
                -1L,
                Optional.<NonGenesisHashRefV1>empty(),
                Optional.<OfflineMarketPhaseV1>empty(),
                Optional.<OfflineMarketReasonCodeV1>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketCommandResultV1(
                OfflineMarketCommandStatusV1.REPLAYED,
                OfflineMarketCommandKindV1.OPEN_DAY,
                Optional.of(graph.receipt()),
                -1L,
                Optional.<NonGenesisHashRefV1>empty(),
                Optional.<OfflineMarketPhaseV1>empty(),
                Optional.<OfflineMarketReasonCodeV1>empty()));
  }

  @Test
  void committedResultRejectsReceiptAheadOfObservedRoot() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketCommandReceiptV1 receipt = graph.receipt();
    OfflineMarketCommandReceiptV1 aheadReceipt =
        OfflineMarketCommandReceiptV1.create(
            receipt.schemaVersion(),
            receipt.canonicalEncodingVersion(),
            receipt.commitId(),
            receipt.commandKind(),
            receipt.requestKeyHash(),
            receipt.payloadHash(),
            receipt.headerHash(),
            graph.root().rootSequence(),
            Optional.of(new HashRefV1(graph.root().rootHash().value())),
            graph.root().rootSequence() + 1L,
            receipt.committedDayId(),
            receipt.committedPhase(),
            OptionalLong.empty());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketCommandResultV1(
                OfflineMarketCommandStatusV1.COMMITTED,
                OfflineMarketCommandKindV1.OPEN_DAY,
                Optional.of(aheadReceipt),
                graph.root().rootSequence(),
                Optional.of(new NonGenesisHashRefV1(graph.root().rootHash().value())),
                Optional.of(graph.root().phase()),
                Optional.<OfflineMarketReasonCodeV1>empty()));
  }
}
