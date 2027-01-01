/*
 * 职责：离线验证 Campaign listener 单实例注册、读档重绑、重复修复和 journal 去重过期。
 * 边界：不启动游戏、不访问 SectorAPI 或正式存档；fake registry 只服务生命周期契约。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import sxb.protocol.SxbOp132RecordPublicEventRequestV1T;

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

    StarsectorCampaignEventJournalV1 sameSessionJournal = firstJournal;
    assertEquals(
        StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1.REUSED,
        StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(registry, sameSessionJournal));
    assertEquals(1, registry.listeners.size());
    assertSame(listener, registry.listeners.get(0));
    assertTrue(listener.isAttachedTo(sameSessionJournal));
  }

  @Test
  void newCampaignJournalReplacesOldListenerInsteadOfRebindingLateCallbacks() {
    FakeRegistry registry = new FakeRegistry();
    StarsectorCampaignEventJournalV1 oldJournal = new StarsectorCampaignEventJournalV1();
    StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(registry, oldJournal);
    StarsectorCampaignEventJournalListenerV1 oldListener =
        (StarsectorCampaignEventJournalListenerV1) registry.listeners.get(0);
    StarsectorCampaignEventJournalV1 newJournal = new StarsectorCampaignEventJournalV1();

    assertEquals(
        StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1.REPAIRED,
        StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(registry, newJournal));

    assertEquals(1, registry.listeners.size());
    StarsectorCampaignEventJournalListenerV1 replacement =
        (StarsectorCampaignEventJournalListenerV1) registry.listeners.get(0);
    assertNotSame(oldListener, replacement);
    assertFalse(oldListener.isAttachedTo(oldJournal));
    assertFalse(oldListener.isAttachedTo(newJournal));
    assertTrue(replacement.isAttachedTo(newJournal));
    assertEquals(Collections.singletonList(oldListener), registry.removed);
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
    StarsectorCampaignEventJournalListenerV1 replacement =
        (StarsectorCampaignEventJournalListenerV1) registry.listeners.get(0);
    assertNotSame(first, replacement);
    assertNotSame(duplicate, replacement);
    assertFalse(first.isAttachedTo(journal));
    assertFalse(duplicate.isAttachedTo(journal));
    assertTrue(replacement.isAttachedTo(journal));
    assertEquals(2, registry.removed.size());
    assertTrue(registry.removed.contains(first));
    assertTrue(registry.removed.contains(duplicate));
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
  void journalForwardsRecordRequestAndReturnsOnlyPersistedChanges() {
    FakePort port = new FakePort();
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1(port);
    GamePublicEventObservation event = event("listener.player_market_transaction", "event-a");
    port.recordOutcome =
        new StarsectorCampaignEventJournalV1.RecordOutcomeV1(
            "ADDED", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");

    assertTrue(journal.record(10L, true, event));
    SxbOp132RecordPublicEventRequestV1T request = port.capturedRecordRequest;
    assertEquals(10L, request.getGameDay());
    assertTrue(request.getSignalEligible());
    assertEquals("listener.player_market_transaction", request.getEventType());
    assertEquals("event-a", request.getEventId());
    assertEquals("signal_attention", request.getStage());
    assertEquals("hegemony", request.getFactionId());

    port.recordOutcome =
        new StarsectorCampaignEventJournalV1.RecordOutcomeV1(
            "DUPLICATE", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
    assertFalse(journal.record(10L, true, event));
    assertTrue(journal.recordHandled(10L, true, event));
    port.recordOutcome = null;
    assertFalse(journal.recordHandled(10L, true, event));
    port.recordOutcome =
        new StarsectorCampaignEventJournalV1.RecordOutcomeV1(
            "DUPLICATE", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
    int callsBeforeDiagnostic = port.recordCalls;
    assertFalse(journal.record(10L, false, event));
    assertFalse(journal.recordHandled(10L, false, event));
    assertEquals(callsBeforeDiagnostic, port.recordCalls);

    port.recordOutcome =
        new StarsectorCampaignEventJournalV1.RecordOutcomeV1(
            "ADDED", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
    assertTrue(journal.record(10L, true, event));
  }

  @Test
  void journalReturnsRustWindowOrderWithoutLocalStorage() {
    FakePort port = new FakePort();
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1(port);
    GamePublicEventObservation first = event("listener.player_market_opened", "event-open");
    GamePublicEventObservation second = event("listener.player_battle_finished", "event-battle");
    List<GamePublicEventObservation> rustOrdered = Arrays.asList(second, first);
    port.readWindow = new StarsectorCampaignEventJournalV1.ReadWindowV1(10L, rustOrdered);

    assertEquals(rustOrdered, journal.observationsForSignal(10L));
    assertEquals(10L, port.capturedReadDay);

    port.readWindow = null;
    assertTrue(journal.observationsForSignal(11L).isEmpty());
    assertEquals(11L, port.capturedReadDay);

    port.readWindow = new StarsectorCampaignEventJournalV1.ReadWindowV1(12L, rustOrdered);
    assertThrows(IllegalStateException.class, () -> journal.observationsForSignal(11L));
  }

  @Test
  void unboundJournalFailsOpenWithoutLocalBuffering() {
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1();
    GamePublicEventObservation event = event("listener.player_market_transaction", "event-a");

    assertFalse(journal.record(10L, true, event));
    assertTrue(journal.observationsForSignal(10L).isEmpty());
  }

  @Test
  void closedJournalDropsLateCampaignCallbacksBeforeTouchingAnyPort() {
    FakePort port = new FakePort();
    StarsectorCampaignEventJournalV1 journal = new StarsectorCampaignEventJournalV1(port);
    GamePublicEventObservation event = event("listener.player_market_transaction", "event-a");
    port.recordOutcome =
        new StarsectorCampaignEventJournalV1.RecordOutcomeV1(
            "ADDED", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
    journal.close();

    assertTrue(journal.isClosed());
    assertFalse(journal.record(10L, true, event));
    assertTrue(journal.observationsForSignal(10L).isEmpty());
    assertEquals(0, port.recordCalls);
    assertEquals(Long.MIN_VALUE, port.capturedReadDay);
    journal.close();
    assertTrue(journal.isClosed());
  }

  private static GamePublicEventObservation event(String type, String id) {
    return new GamePublicEventObservation(
        type, id, "signal_attention", "", "hegemony", Collections.<String>emptyList());
  }

  private static final class FakePort implements StarsectorCampaignEventJournalV1.PortV1 {
    private SxbOp132RecordPublicEventRequestV1T capturedRecordRequest = null;
    private long capturedReadDay = Long.MIN_VALUE;
    private int recordCalls;
    private StarsectorCampaignEventJournalV1.RecordOutcomeV1 recordOutcome;
    private StarsectorCampaignEventJournalV1.ReadWindowV1 readWindow;

    @Override
    public StarsectorCampaignEventJournalV1.RecordOutcomeV1 record(
        SxbOp132RecordPublicEventRequestV1T request) {
      recordCalls++;
      capturedRecordRequest = request;
      return recordOutcome;
    }

    @Override
    public StarsectorCampaignEventJournalV1.ReadWindowV1 readPending(long currentDay) {
      capturedReadDay = currentDay;
      return readWindow;
    }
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
