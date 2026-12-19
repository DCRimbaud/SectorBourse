/*
 * 职责：已提交仓位批次的版本/哈希冲突测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1.AccountPositionSnapshotV1;

/** 已提交仓位批次的版本/哈希冲突测试。 */
class InMemoryPositionLotStoreTest {
  @Test
  void fullPositionSnapshotRestoresVersionsHashesAndOrderedLots() {
    InMemoryPositionLotStore source =
        new InMemoryPositionLotStore(new ReentrantMutationBarrierV1());
    PositionLotV1 first =
        new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1");
    PositionLotV1 second =
        new PositionLotV1("lot-2", "equity:A", 3L, 2L, Money.ofCredits(11L), "fill-2");
    source.commitLots("account-a", 1L, Arrays.asList(first, second));
    source.commitLots("account-b", 1L, java.util.Collections.<PositionLotV1>emptyList());

    RuntimePositionSnapshotV1 snapshot = source.captureSnapshot();
    InMemoryPositionLotStore restored =
        InMemoryPositionLotStore.restoreSnapshot(new ReentrantMutationBarrierV1(), snapshot);

    assertEquals(snapshot, restored.captureSnapshot());
    assertEquals(Arrays.asList(first, second), restored.lots("account-a"));
    assertEquals(1L, restored.committedVersion("account-b"));
    assertTrue(restored.lots("account-b").isEmpty());
  }

  @Test
  void fullPositionSnapshotRestoreRejectsPayloadHashTampering() {
    InMemoryPositionLotStore source =
        new InMemoryPositionLotStore(new ReentrantMutationBarrierV1());
    PositionLotV1 lot =
        new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1");
    source.commitLots("account", 1L, Arrays.asList(lot));
    AccountPositionSnapshotV1 original = source.captureSnapshot().accounts().get("account");
    AccountPositionSnapshotV1 tampered =
        new AccountPositionSnapshotV1("account", original.version(), repeat('0'), original.lots());
    Map<String, AccountPositionSnapshotV1> accounts =
        new TreeMap<String, AccountPositionSnapshotV1>();
    accounts.put("account", tampered);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            InMemoryPositionLotStore.restoreSnapshot(
                new ReentrantMutationBarrierV1(), new RuntimePositionSnapshotV1(accounts)));
  }

  @Test
  void sameVersionSamePayloadReplaysButAnyPayloadDifferenceConflictsWithoutOverwrite() {
    InMemoryPositionLotStore store = new InMemoryPositionLotStore(new ReentrantMutationBarrierV1());
    List<PositionLotV1> original =
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1"));
    store.commitLots("account", 1L, original);

    store.commitLots(
        "account",
        1L,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1")));
    assertEquals(original, store.lots("account"));

    assertConflict(
        store,
        Arrays.asList(
            new PositionLotV1("lot-other", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1")));
    assertConflict(
        store,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 6L, 1L, Money.ofCredits(10L), "fill-1")));
    assertConflict(
        store,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(11L), "fill-1")));
    assertEquals(original, store.lots("account"));
    assertEquals(1L, store.committedVersion("account"));
  }

  @Test
  void versionMustAdvanceExactlyOnceAndRollbackRestoresThePriorVersion() {
    InMemoryPositionLotStore store = new InMemoryPositionLotStore(new ReentrantMutationBarrierV1());
    List<PositionLotV1> first =
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1"));

    assertThrows(IllegalArgumentException.class, () -> store.commitLots("account", 5L, first));
    org.sectorbourse.contracts.account.PositionLotStorePort.PositionLotCandidate candidate =
        store.prepareLots("account", 1L, first);
    store.publishPrepared(candidate);
    assertEquals(1L, store.committedVersion("account"));
    store.rollbackPrepared(candidate);
    assertEquals(0L, store.committedVersion("account"));
    assertTrue(store.lots("account").isEmpty());
    store.rollbackPrepared(candidate);
    assertEquals(0L, store.committedVersion("account"));
  }

  @Test
  void everySemanticFieldAndListOrderParticipatesInTheVersionPayloadHash() {
    InMemoryPositionLotStore store = new InMemoryPositionLotStore(new ReentrantMutationBarrierV1());
    PositionLotV1 first =
        new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-1");
    PositionLotV1 second =
        new PositionLotV1("lot-2", "equity:A", 3L, 2L, Money.ofCredits(11L), "fill-2");
    List<PositionLotV1> original = Arrays.asList(first, second);
    store.commitLots("account", 1L, original);

    assertConflict(
        store,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:B", 5L, 1L, Money.ofCredits(10L), "fill-1"),
            second));
    assertConflict(
        store,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 5L, 9L, Money.ofCredits(10L), "fill-1"),
            second));
    assertConflict(
        store,
        Arrays.asList(
            new PositionLotV1("lot-1", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill-other"),
            second));
    assertConflict(store, Arrays.asList(second, first));
    assertEquals(original, store.lots("account"));
  }

  private static void assertConflict(
      InMemoryPositionLotStore store, List<PositionLotV1> conflicting) {
    assertThrows(
        IllegalArgumentException.class, () -> store.commitLots("account", 1L, conflicting));
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
