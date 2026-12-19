/*
 * 职责：离线验证 Campaign listener 单实例注册、读档重绑、重复修复和 journal 去重过期。
 * 边界：不启动游戏、不访问 SectorAPI 或正式存档；fake registry 只服务生命周期契约。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class StarsectorCampaignEventListenerLifecycleV1Test {
  @Test
  void firstRegistrationAddsOneListenerAndRepeatedLoadReusesIt() {
    FakeRegistry registry = new FakeRegistry();
    StarsectorCampaignEventJournalV1 firstJournal = new StarsectorCampaignEventJournalV1();

    assertEquals(
        StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1.ADDED,
        StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(registry, firstJournal));
    assertEquals(1, registry.listeners.size());
    StarsectorCampaignEventJournalListenerV1 listener =
        (StarsectorCampaignEventJournalListenerV1) registry.listeners.get(0);
    assertTrue(listener.isAttachedTo(firstJournal));

    StarsectorCampaignEventJournalV1 reloadedJournal = new StarsectorCampaignEventJournalV1();
    assertEquals(
        StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1.REUSED,
        StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(registry, reloadedJournal));
    assertEquals(1, registry.listeners.size());
    assertSame(listener, registry.listeners.get(0));
    assertTrue(listener.isAttachedTo(reloadedJournal));
  }

  @Test
  void duplicateListenersAreRemovedAndCurrentSinkIsReattached() {
    FakeRegistry registry = new FakeRegistry();
    StarsectorCampaignEventJournalListenerV1 first = new StarsectorCampaignEventJournalListenerV1();
    StarsectorCampaignEventJournalListenerV1 duplicate =
        new StarsectorCampaignEventJournalListenerV1();
    first.attach(new StarsectorCampaignEventJournalV1());
    duplicate.attach(new StarsectorCampaignEventJournalV1());
    registry.listeners.add(first);
    registry.listeners.add(duplicate);
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1();

    assertEquals(
        StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1.REPAIRED,
        StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(registry, journal));
    assertEquals(1, registry.listeners.size());
    assertSame(first, registry.listeners.get(0));
    assertTrue(first.isAttachedTo(journal));
    assertEquals(Collections.singletonList(duplicate), registry.removed);
  }

  @Test
  void removeAllDetachesAndDeletesEveryManagedListener() {
    FakeRegistry registry = new FakeRegistry();
    StarsectorCampaignEventJournalListenerV1 listener =
        new StarsectorCampaignEventJournalListenerV1();
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1();
    listener.attach(journal);
    registry.listeners.add(listener);

    assertEquals(1, StarsectorCampaignEventListenerLifecycleV1.removeAll(registry));
    assertTrue(registry.listeners.isEmpty());
    assertFalse(listener.isAttachedTo(journal));
  }

  @Test
  void journalDeduplicatesBySourceAndExpiresAfterOnePreviousDay() {
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1(2);
    GamePublicEventObservation event = event("listener.player_market_transaction", "event-a");

    assertTrue(journal.record(10L, false, event));
    assertTrue(journal.record(10L, true, event));
    assertFalse(journal.record(10L, true, event));
    assertEquals(1, journal.size());
    assertEquals(Collections.singletonList(event), journal.observationsForSignal(10L));
    assertEquals(Collections.singletonList(event), journal.observationsForSignal(11L));
    assertTrue(journal.observationsForSignal(12L).isEmpty());
  }

  @Test
  void journalEvictsOldestWhenCapacityIsReached() {
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1(1);
    GamePublicEventObservation first = event("listener.player_market_opened", "event-open");
    GamePublicEventObservation second = event("listener.player_battle_finished", "event-battle");

    journal.record(1L, false, first);
    journal.record(2L, true, second);

    assertEquals(1, journal.size());
    assertEquals(Collections.singletonList(second), journal.recent(1));
    assertEquals(Collections.singletonList(second), journal.observationsForSignal(2L));
  }

  private static GamePublicEventObservation event(String type, String id) {
    return new GamePublicEventObservation(
        type, id, "signal_attention", "", "hegemony", Collections.<String>emptyList());
  }

  private static final class FakeRegistry
      implements StarsectorCampaignEventListenerLifecycleV1.RegistryPortV1 {
    private final List<Object> listeners = new ArrayList<Object>();
    private final List<Object> removed = new ArrayList<Object>();

    @Override
    public List<?> listenersCopy() {
      return new ArrayList<Object>(listeners);
    }

    @Override
    public void add(StarsectorCampaignEventJournalListenerV1 listener) {
      listeners.add(listener);
    }

    @Override
    public void remove(Object listener) {
      removed.add(listener);
      for (int index = listeners.size() - 1; index >= 0; index--) {
        if (listeners.get(index) == listener) {
          listeners.remove(index);
        }
      }
    }
  }
}
