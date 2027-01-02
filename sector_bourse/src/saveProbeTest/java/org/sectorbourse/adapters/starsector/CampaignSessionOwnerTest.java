/*
 * 职责：用纯内存伪 Campaign 与真实插件生命周期入口验证会话安装、替换、关闭和迟到回调隔离。
 * 边界：只操作伪 SectorAPI、伪 ListenerManager 和丢弃式 persistent-data map，不启动游戏、不读写正式存档或原生 DLL。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.log4j.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorDiagnosticIncidentSessionV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketClockScript;
import org.sectorbourse.adapters.starsector.market.StarsectorMonthlyDividendIncomeListenerV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1;
import org.sectorbourse.adapters.starsector.observation.GamePublicEventObservation;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventJournalV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T;
import sxb.protocol.SxbOp144OpenDiagnosticSessionResultV1T;
import sxb.protocol.SxbOp147CloseDiagnosticSessionResultV1T;

class CampaignSessionOwnerTest {
  private SectorAPI previousSector;

  @BeforeEach
  void rememberGlobalSector() {
    previousSector = Global.getSector();
  }

  @AfterEach
  void restoreGlobalSector() {
    Global.setSector(previousSector);
  }

  @Test
  void pluginHasNoStaticMutableCampaignState() throws Exception {
    Class<?> plugin =
        Class.forName(
            "org.sectorbourse.adapters.starsector.SectorBourseModPlugin",
            false,
            CampaignSessionOwnerTest.class.getClassLoader());
    Field activeSession = null;
    for (Field field : plugin.getDeclaredFields()) {
      if (Modifier.isStatic(field.getModifiers())) {
        assertTrue(
            Modifier.isFinal(field.getModifiers()),
            "Static field must be immutable: " + field.getName());
      } else if ("activeSession".equals(field.getName())) {
        activeSession = field;
      }
    }
    assertNotNull(activeSession);
    assertEquals(
        "org.sectorbourse.adapters.starsector.StarsectorCampaignSessionV1",
        activeSession.getType().getName());

    Class<?> session =
        Class.forName(
            "org.sectorbourse.adapters.starsector.StarsectorCampaignSessionV1",
            false,
            CampaignSessionOwnerTest.class.getClassLoader());
    for (Field field : session.getDeclaredFields()) {
      assertFalse(
          Modifier.isStatic(field.getModifiers()),
          "Campaign session field must be per-instance: " + field.getName());
    }
  }

  @Test
  void sessionsKeepIndependentIdsAndClosedState() {
    FakeCampaign firstCampaign = new FakeCampaign("first");
    FakeCampaign secondCampaign = new FakeCampaign("second");
    StarsectorCampaignSessionV1 first = new StarsectorCampaignSessionV1(firstCampaign.sector);
    StarsectorCampaignSessionV1 second = new StarsectorCampaignSessionV1(secondCampaign.sector);

    assertNotEquals(first.campaignSessionId, second.campaignSessionId);
    assertNotEquals(first.diagnostics, second.diagnostics);
    first.diagnostics.appendUiLog("SUMMARY", "first-session");
    assertTrue(first.diagnostics.recentUiLines().contains("first-session"));
    assertFalse(second.diagnostics.recentUiLines().contains("first-session"));
    assertFalse(first.closed);
    assertFalse(second.closed);
    first.closed = true;
    assertTrue(first.closed);
    assertFalse(second.closed);
    first.diagnostics.close();
    assertTrue(first.diagnostics.isClosed());
    assertFalse(second.diagnostics.isClosed());
    first.diagnostics.appendUiLog("SUMMARY", "late-first");
    assertEquals("", first.diagnostics.recentUiLines());
    second.diagnostics.appendUiLog("SUMMARY", "fresh-second");
    assertTrue(second.diagnostics.recentUiLines().contains("fresh-second"));
  }

  @Test
  void explicitWorkerDiagnosticsDoNotWaitForPluginClassMonitor() throws Exception {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, false);
    SectorBourseModPlugin.modVersion();
    Throwable[] failure = new Throwable[1];
    synchronized (SectorBourseModPlugin.class) {
      Thread worker =
          new Thread(
              () -> {
                try {
                  SectorBourseDiagnosticLog.developerFor(
                      Logger.getLogger(CampaignSessionOwnerTest.class),
                      "SXB-DEV-WORKER-TEST",
                      "ctx=class-monitor-probe",
                      diagnostics);
                } catch (Throwable error) {
                  failure[0] = error;
                }
              },
              "SXB-Diagnostic-Worker-Test");
      worker.setDaemon(true);
      worker.start();
      worker.join(1_000L);
      assertFalse(
          worker.isAlive(),
          "worker diagnostic logging must not wait for SectorBourseModPlugin class monitor");
    }
    assertNull(failure[0]);
    diagnostics.close();
  }

  @Test
  void newGamePrePlayCallbacksDoNotCreateRuntimeOrClockBeforePostTimePassLoad() {
    SectorBourseModPlugin plugin = new SectorBourseModPlugin();
    FakeCampaign previousCampaign = new FakeCampaign("previous");
    Global.setSector(previousCampaign.sector);
    plugin.onGameLoad(false);
    StarsectorCampaignSessionV1 previousSession = onlySession(previousCampaign);

    plugin.onNewGame();
    assertTrue(previousSession.closed);
    assertNull(previousSession.rustTradingAuthority);
    assertNull(previousSession.marketClockScript);

    FakeCampaign newGame = new FakeCampaign("new-game-pre-play");
    newGame.newGameAdvance = true;
    Global.setSector(newGame.sector);
    plugin.onNewGameAfterEconomyLoad();

    // 宿主新档预演阶段尚未进入 onGameLoad(true)，不得建立会话、市场时钟或 bootstrap 重试。
    assertTrue(newGame.manager.listenersOf(StarsectorCampaignSessionV1.class).isEmpty());
    assertTrue(newGame.transientScripts.isEmpty());

    newGame.newGameAdvance = false;
    plugin.onGameLoad(true);
    StarsectorCampaignSessionV1 session = onlySession(newGame);
    assertNotNull(session.marketClockScript);
    assertNotNull(session.bootstrapRetryScript);
    assertTrue(session.freshBootstrapDeferred);
    assertEquals(1, countTransientScripts(newGame, StarsectorMarketClockScript.class));
    assertEquals(1, countTransientScripts(newGame, StarsectorBootstrapRetryScript.class));
  }

  @Test
  void newGameLoadAndF8ReplacementCyclesIsolateEveryOldSessionCallback() {
    SectorBourseModPlugin plugin = new SectorBourseModPlugin();
    FakeCampaign newGame = new FakeCampaign("new-game");
    Global.setSector(newGame.sector);
    plugin.onGameLoad(true);
    attachSessionClockScript(newGame, onlySession(newGame));

    StarsectorCampaignSessionV1 sessionA = onlySession(newGame);
    String idA = sessionA.campaignSessionId;
    StarsectorCampaignDiagnosticsV1 diagnosticsA = sessionA.diagnostics;
    StarsectorCampaignEventJournalV1 journalA = sessionA.campaignEventJournal;
    StarsectorMarketClockScript clockA = sessionA.marketClockScript;
    StarsectorBootstrapRetryScript retryA = sessionA.bootstrapRetryScript;
    RustHostRuntimePersistenceV1 persistenceA = sessionA.hostRuntimePersistence;
    assertNotNull(journalA);
    assertNotNull(clockA);
    assertNotNull(retryA);
    assertNotNull(persistenceA);
    assertEquals(1, newGame.manager.listenersOf(StarsectorCampaignSessionV1.class).size());
    assertEquals(
        1, newGame.manager.listenersOf(StarsectorMonthlyDividendIncomeListenerV1.class).size());
    assertTrue(newGame.transientScripts.contains(clockA));
    assertTrue(newGame.transientScripts.contains(retryA));

    assertSame(sessionA, plugin.ensureCampaignSession());
    assertSame(sessionA, plugin.ensureCampaignSession());
    assertEquals(idA, SectorBourseModPlugin.campaignSessionId());
    assertEquals(idA, SectorBourseModPlugin.campaignSessionId());
    assertEquals(1, newGame.manager.listenersOf(StarsectorCampaignSessionV1.class).size());

    plugin.onNewGameAfterEconomyLoad();
    assertSame(sessionA, onlySession(newGame));
    assertEquals(1, newGame.manager.listenersOf(StarsectorCampaignSessionV1.class).size());
    assertEquals(1, countTransientScripts(newGame, StarsectorMarketClockScript.class));
    assertEquals(1, countTransientScripts(newGame, StarsectorBootstrapRetryScript.class));

    sessionA.rustAuthorityRebindTerminal = true;
    FakeCampaign loaded = new FakeCampaign("loaded");
    Global.setSector(loaded.sector);
    plugin.onGameLoad(false);
    StarsectorCampaignSessionV1 sessionB = onlySession(loaded);
    attachSessionClockScript(loaded, sessionB);
    String idB = sessionB.campaignSessionId;
    StarsectorCampaignDiagnosticsV1 diagnosticsB = sessionB.diagnostics;
    StarsectorCampaignEventJournalV1 journalB = sessionB.campaignEventJournal;
    StarsectorMarketClockScript clockB = sessionB.marketClockScript;
    StarsectorBootstrapRetryScript retryB = sessionB.bootstrapRetryScript;
    StarsectorMonthlyDividendIncomeListenerV1 monthlyB =
        loaded.manager.listenersOf(StarsectorMonthlyDividendIncomeListenerV1.class).get(0);
    assertNotEquals(idA, idB);
    assertTrue(sessionA.closed);
    assertTrue(diagnosticsA.isClosed());
    assertTrue(journalA.isClosed());
    assertNull(sessionA.campaignEventJournal);
    assertNull(sessionA.marketClockScript);
    assertNull(sessionA.bootstrapRetryScript);
    assertNull(sessionA.snapshotStore);
    assertNull(sessionA.hostRuntimePersistence);
    assertNull(sessionA.rustTradingAuthority);
    assertNull(sessionA.walletTransactions);
    assertFalse(sessionA.walletRecoverySnapshot.available());
    assertFalse(sessionA.freshBootstrapDeferred);
    assertFalse(sessionA.rustAuthorityRebindTerminal);
    assertNull(sessionB.rustTradingAuthority);
    assertEquals(0, newGame.manager.listenersOf(StarsectorCampaignSessionV1.class).size());
    assertFalse(newGame.transientScripts.contains(clockA));
    assertFalse(newGame.transientScripts.contains(retryA));

    diagnosticsA.appendUiLog("SUMMARY", "late-old-callback");
    assertEquals("", diagnosticsA.recentUiLines());
    diagnosticsA.recordPerformanceFrame(1_000L);
    diagnosticsA.recordPerformanceJniStage(RuntimeJniStageV1.RISK, 1_000L);
    assertEquals(0, diagnosticsA.performanceSnapshot().frameSampleCount());
    diagnosticsB.appendUiLog("SUMMARY", "fresh-runtime-line");
    assertTrue(diagnosticsB.recentUiLines().contains("fresh-runtime-line"));

    GamePublicEventObservation staleEvent =
        new GamePublicEventObservation(
            "listener.player_market_transaction",
            "late-old-event",
            "signal_attention",
            "market-old",
            "faction-old",
            Collections.<String>emptyList());
    assertFalse(journalA.record(10L, true, staleEvent));
    assertTrue(journalA.observationsForSignal(10L).isEmpty());

    loaded.clock.resetReads();
    clockA.advance(1f);
    assertEquals(0, loaded.clock.readCount());
    assertTrue(plugin.retryDeferredBootstrap(sessionA));
    assertTrue(sessionB.freshBootstrapDeferred);
    assertSame(sessionB, onlySession(loaded));
    assertNull(sessionA.rustTradingAuthority);
    assertNull(sessionB.rustTradingAuthority);

    PersistenceStatusSummaryV1 closedStatusA = sessionA.persistenceStatus;
    PersistenceStatusSummaryV1 statusBeforeB = sessionB.persistenceStatus;
    plugin.observePersistenceState(
        sessionA, "LATE_OBSERVATION", PersistenceSaveEventV1.AFTER_SAVE_CALLBACK, "old-session");
    assertSame(closedStatusA, sessionA.persistenceStatus);
    assertSame(statusBeforeB, sessionB.persistenceStatus);
    assertEquals("SXB-SAVE-NO-RUNTIME", plugin.saveRuntimeSession(sessionA));
    assertEquals(
        RustHostRuntimePersistenceV1.RestoreStatusV1.ABSENT,
        persistenceA.restoreIfPresent().status());
    assertTrue(newGame.persistentData.isEmpty());

    assertTrue(
        SectorBourseModPlugin.executeWalletTransaction(
                WalletShortTransactionModeV1.DEPOSIT, Money.ofCredits(1L), "late-old-wallet")
            .isEmpty());
    assertNull(sessionA.walletTransactions);
    assertFalse(sessionA.walletRecoverySnapshot.available());

    plugin.onDevModeF8Reload();
    StarsectorCampaignSessionV1 sessionC = onlySession(loaded);
    attachSessionClockScript(loaded, sessionC);
    String idC = sessionC.campaignSessionId;
    assertNotEquals(idB, idC);
    assertTrue(sessionB.closed);
    assertTrue(diagnosticsB.isClosed());
    assertTrue(journalB.isClosed());
    assertNull(sessionB.campaignEventJournal);
    assertNull(sessionB.marketClockScript);
    assertNull(sessionB.bootstrapRetryScript);
    assertEquals(1, loaded.manager.listenersOf(StarsectorCampaignSessionV1.class).size());
    assertEquals(
        1, loaded.manager.listenersOf(StarsectorMonthlyDividendIncomeListenerV1.class).size());
    StarsectorMonthlyDividendIncomeListenerV1 monthlyC =
        loaded.manager.listenersOf(StarsectorMonthlyDividendIncomeListenerV1.class).get(0);
    assertNotSame(monthlyB, monthlyC);
    monthlyB.reportEconomyTick(0);
    assertEquals(1, countTransientScripts(loaded, StarsectorMarketClockScript.class));
    assertEquals(1, countTransientScripts(loaded, StarsectorBootstrapRetryScript.class));
    assertFalse(containsIdentity(loaded.transientScripts, clockB));
    assertFalse(containsIdentity(loaded.transientScripts, retryB));
    assertNotSame(clockB, sessionC.marketClockScript);
    assertNotSame(retryB, sessionC.bootstrapRetryScript);

    FakeCampaign secondNewGame = new FakeCampaign("second-new-game");
    Global.setSector(secondNewGame.sector);
    plugin.onGameLoad(true);
    StarsectorCampaignSessionV1 sessionD = onlySession(secondNewGame);
    String idD = sessionD.campaignSessionId;
    assertNotEquals(idC, idD);
    assertTrue(sessionC.closed);
    assertTrue(sessionC.diagnostics.isClosed());
    assertTrue(sessionC.campaignEventJournal == null);
    assertEquals(0, loaded.manager.listenersOf(StarsectorCampaignSessionV1.class).size());

    StarsectorCampaignSessionV1 beforeClose = onlySession(secondNewGame);
    assertSame(beforeClose, plugin.ensureCampaignSession());
    assertSame(beforeClose, plugin.ensureCampaignSession());
    assertEquals(1, secondNewGame.manager.listenersOf(StarsectorCampaignSessionV1.class).size());

    plugin.closeAndDetachCampaignSession(sessionD);
    plugin.closeAndDetachCampaignSession(sessionD);
    assertTrue(sessionD.closed);
    assertTrue(sessionD.diagnostics.isClosed());
    assertTrue(sessionD.campaignEventJournal == null);
    assertEquals(0, secondNewGame.manager.listenersOf(StarsectorCampaignSessionV1.class).size());
    assertEquals(0, countTransientScripts(secondNewGame, StarsectorMarketClockScript.class));
    assertEquals(0, countTransientScripts(secondNewGame, StarsectorBootstrapRetryScript.class));
    assertEquals("unloaded", SectorBourseModPlugin.campaignSessionId());
  }

  @Test
  void installFailureDisposesOnlyPartialOwnerAndPreservesPreviousSession() {
    FakeCampaign campaign = new FakeCampaign("install-failure");
    StarsectorBourseFixture fixture = new StarsectorBourseFixture(campaign);
    Global.setSector(campaign.sector);
    StarsectorCampaignSessionV1 first = fixture.replace();
    String firstId = first.campaignSessionId;

    campaign.manager.failNextAddAfter = true;
    StarsectorCampaignSessionV1 afterAddThrow =
        fixture.plugin.replaceCampaignSession(
            campaign.sector, campaign.manager.api, fixture::newDiagnostics);
    assertSame(first, afterAddThrow);
    assertFalse(first.closed);
    assertFalse(first.diagnostics.isClosed());
    assertNotNull(campaign.manager.lastAddAttempt);
    StarsectorCampaignSessionV1 created =
        (StarsectorCampaignSessionV1) campaign.manager.lastAddAttempt;
    assertTrue(created.closed);
    assertTrue(created.diagnostics.isClosed());
    assertEquals(
        Collections.singletonList(first),
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class));
    assertEquals(firstId, SectorBourseModPlugin.campaignSessionId());

    campaign.manager.failNextAddBefore = true;
    assertSame(
        first,
        fixture.plugin.replaceCampaignSession(
            campaign.sector, campaign.manager.api, fixture::newDiagnostics));
    assertFalse(first.closed);
    assertEquals(
        Collections.singletonList(first),
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class));

    assertSame(
        first,
        fixture.plugin.replaceCampaignSession(
            campaign.sector,
            campaign.manager.api,
            () -> {
              throw new IllegalStateException("diagnostics factory failed");
            }));
    assertFalse(first.closed);

    campaign.manager.failNextGetListeners = true;
    assertSame(
        first,
        fixture.plugin.replaceCampaignSession(
            campaign.sector, campaign.manager.api, fixture::newDiagnostics));
    assertFalse(first.closed);
    assertEquals(
        Collections.singletonList(first),
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class));

    StarsectorCampaignSessionV1 replacement =
        fixture.plugin.replaceCampaignSession(
            campaign.sector, campaign.manager.api, fixture::newDiagnostics);
    assertNotSame(first, replacement);
    assertTrue(first.closed);
    assertTrue(first.diagnostics.isClosed());
    assertFalse(replacement.closed);
    assertEquals(
        Collections.singletonList(replacement),
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class));

    fixture.plugin.closeAndDetachCampaignSession(replacement);
    fixture.plugin.closeAndDetachCampaignSession(replacement);
    assertTrue(replacement.closed);
    assertEquals(
        Collections.<StarsectorCampaignSessionV1>emptyList(),
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class));
    assertEquals("unloaded", SectorBourseModPlugin.campaignSessionId());
  }

  @Test
  void pluginRetainsPendingNativeCloseAfterDetachAndRetriesOnNextReplacement() throws Exception {
    FakeCampaign campaign = new FakeCampaign("retry-pending-close");
    Global.setSector(campaign.sector);
    SectorBourseModPlugin plugin = new SectorBourseModPlugin();
    AtomicInteger closeCalls = new AtomicInteger();
    StarsectorDiagnosticIncidentSessionV1 nativeSession =
        diagnosticSessionWithCloseRetry(closeCalls, 41L);
    StarsectorCampaignDiagnosticsV1 diagnostics =
        campaignDiagnosticsWithIncidentSession("session-pending-close", nativeSession);
    StarsectorCampaignSessionV1 oldSession =
        new StarsectorCampaignSessionV1(campaign.sector, diagnostics);
    campaign.manager.api.addListener(oldSession, true);

    plugin.closeAndDetachCampaignSession(oldSession);

    assertTrue(oldSession.closed);
    assertTrue(diagnostics.isClosed());
    assertTrue(nativeSession.hasPendingClose());
    assertEquals(1, closeCalls.get());
    assertEquals(0, campaign.manager.listenersOf(StarsectorCampaignSessionV1.class).size());

    StarsectorCampaignDiagnosticsV1 freshDiagnostics =
        new StarsectorCampaignDiagnosticsV1(true, false);
    StarsectorCampaignSessionV1 replacement =
        plugin.replaceCampaignSession(
            campaign.sector, campaign.manager.api, () -> freshDiagnostics);

    assertNotNull(replacement);
    assertFalse(replacement.closed);
    assertFalse(nativeSession.hasPendingClose());
    assertEquals(2, closeCalls.get());
    assertEquals(
        Collections.singletonList(replacement),
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class));
  }

  private static void attachSessionClockScript(
      FakeCampaign campaign, StarsectorCampaignSessionV1 session) {
    if (session.marketClockScript == null) {
      StarsectorMarketClockScript script =
          new StarsectorMarketClockScript(
              () ->
                  SectorBourseModPlugin.isCampaignSessionCurrent(session)
                      ? Optional.ofNullable(session.rustTradingAuthority)
                      : Optional.empty(),
              1,
              (closedDay, context) -> new SxbMarketAdvanceCompanyDayObservationDtoV1T(),
              () -> {},
              () -> SectorBourseModPlugin.isCampaignSessionCurrent(session));
      session.marketClockScript = script;
      campaign.sector.addTransientScript(script);
    }
  }

  private static StarsectorCampaignSessionV1 onlySession(FakeCampaign campaign) {
    List<StarsectorCampaignSessionV1> sessions =
        campaign.manager.listenersOf(StarsectorCampaignSessionV1.class);
    assertEquals(1, sessions.size());
    return sessions.get(0);
  }

  private static int countTransientScripts(
      FakeCampaign campaign, Class<? extends EveryFrameScript> type) {
    int count = 0;
    for (EveryFrameScript script : campaign.transientScripts) {
      if (type.isInstance(script)) {
        count++;
      }
    }
    return count;
  }

  private static final class StarsectorBourseFixture {
    final SectorBourseModPlugin plugin = new SectorBourseModPlugin();
    final FakeCampaign campaign;

    StarsectorBourseFixture(FakeCampaign campaign) {
      this.campaign = campaign;
    }

    StarsectorCampaignDiagnosticsV1 newDiagnostics() {
      return new StarsectorCampaignDiagnosticsV1(true, true);
    }

    StarsectorCampaignSessionV1 replace() {
      return plugin.replaceCampaignSession(
          campaign.sector, campaign.manager.api, this::newDiagnostics);
    }
  }

  private static StarsectorCampaignDiagnosticsV1 campaignDiagnosticsWithIncidentSession(
      String sessionId, StarsectorDiagnosticIncidentSessionV1 incidentSession) throws Exception {
    Constructor<StarsectorCampaignDiagnosticsV1> constructor =
        StarsectorCampaignDiagnosticsV1.class.getDeclaredConstructor(
            String.class,
            boolean.class,
            boolean.class,
            StarsectorDiagnosticIncidentSessionV1.class);
    constructor.setAccessible(true);
    return constructor.newInstance(sessionId, true, true, incidentSession);
  }

  private static StarsectorDiagnosticIncidentSessionV1 diagnosticSessionWithCloseRetry(
      AtomicInteger closeCalls, long handleId) throws Exception {
    Class<?> transportType =
        Class.forName(
            "org.sectorbourse.adapters.starsector.diagnostics."
                + "StarsectorDiagnosticIncidentSessionV1$Transport");
    Object transport =
        Proxy.newProxyInstance(
            transportType.getClassLoader(),
            new Class<?>[] {transportType},
            (proxy, method, arguments) -> {
              if ("open".equals(method.getName())) {
                SxbOp144OpenDiagnosticSessionResultV1T result =
                    new SxbOp144OpenDiagnosticSessionResultV1T();
                result.setSessionId("session-pending-close");
                result.setRootPath("C:\\diag");
                result.setStoreMaxFiles(32L);
                result.setStoreMaxBytes(16_777_216L);
                result.setFlightCapacity(512L);
                result.setActionRingCapacity(256L);
                ResponseEnvelopeV1T response =
                    GeneratedLiveOperationBindingsV1.response(
                        LiveOperation.OPEN_DIAGNOSTIC_SESSION, LiveStatus.OPENED, null, result);
                response.setHasHandleId(true);
                response.setHandleId(handleId);
                return response;
              }
              if ("close".equals(method.getName())) {
                if (closeCalls.incrementAndGet() == 1) {
                  throw new IllegalStateException("simulated close transport failure");
                }
                ResponseEnvelopeV1T response =
                    GeneratedLiveOperationBindingsV1.response(
                        LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
                        LiveStatus.CLOSED,
                        null,
                        new SxbOp147CloseDiagnosticSessionResultV1T());
                response.setHasHandleId(true);
                response.setHandleId(handleId);
                return response;
              }
              throw new UnsupportedOperationException(method.getName());
            });
    Method open =
        StarsectorDiagnosticIncidentSessionV1.class.getDeclaredMethod(
            "open",
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            boolean.class,
            transportType);
    open.setAccessible(true);
    return (StarsectorDiagnosticIncidentSessionV1)
        open.invoke(
            null,
            "session-pending-close",
            "C:\\diag",
            "0.98a-RC8",
            "zh-CN",
            "0.9.12-preview",
            false,
            transport);
  }

  private static final class FakeCampaign {
    final Map<String, Object> persistentData = new LinkedHashMap<String, Object>();
    final List<EveryFrameScript> transientScripts = new ArrayList<EveryFrameScript>();
    final List<CampaignEventListener> sectorListeners = new ArrayList<CampaignEventListener>();
    final ScriptedClock clock = new ScriptedClock();
    final ScriptedListenerManager manager = new ScriptedListenerManager();
    final SectorAPI sector;
    boolean newGameAdvance;

    FakeCampaign(String label) {
      sector =
          (SectorAPI)
              Proxy.newProxyInstance(
                  SectorAPI.class.getClassLoader(),
                  new Class<?>[] {SectorAPI.class},
                  (proxy, method, arguments) -> {
                    switch (method.getName()) {
                      case "getPersistentData":
                        return persistentData;
                      case "getListenerManager":
                        return manager.api;
                      case "getClock":
                        return clock.api;
                      case "getPlayerFleet":
                      case "getCharacterData":
                        return null;
                      case "getTransientScripts":
                        return new ArrayList<EveryFrameScript>(transientScripts);
                      case "isInNewGameAdvance":
                        return Boolean.valueOf(newGameAdvance);
                      case "addTransientScript":
                        if (!containsIdentity(transientScripts, arguments[0])) {
                          transientScripts.add((EveryFrameScript) arguments[0]);
                        }
                        return null;
                      case "removeTransientScript":
                        removeIdentity(transientScripts, arguments[0]);
                        return null;
                      case "removeTransientScriptsOfClass":
                        removeInstances(transientScripts, (Class<?>) arguments[0]);
                        return null;
                      case "hasTransientScript":
                        return hasInstance(transientScripts, (Class<?>) arguments[0]);
                      case "hasScript":
                        return Boolean.FALSE;
                      case "removeScriptsOfClass":
                        return null;
                      case "getAllListeners":
                        return new ArrayList<CampaignEventListener>(sectorListeners);
                      case "addListener":
                        sectorListeners.add((CampaignEventListener) arguments[0]);
                        return null;
                      case "removeListener":
                        removeIdentity(sectorListeners, arguments[0]);
                        return null;
                      default:
                        return objectMethod(proxy, method, arguments, "FakeCampaign-" + label);
                    }
                  });
    }
  }

  private static final class ScriptedClock {
    private int cycle = 206;
    private int month = 1;
    private int day = 1;
    private int hour = 0;
    private int reads;
    final CampaignClockAPI api;

    ScriptedClock() {
      api =
          (CampaignClockAPI)
              Proxy.newProxyInstance(
                  CampaignClockAPI.class.getClassLoader(),
                  new Class<?>[] {CampaignClockAPI.class},
                  (proxy, method, arguments) -> {
                    switch (method.getName()) {
                      case "getCycle":
                        reads++;
                        return Integer.valueOf(cycle);
                      case "getMonth":
                        reads++;
                        return Integer.valueOf(month);
                      case "getDay":
                        reads++;
                        return Integer.valueOf(day);
                      case "getHour":
                        reads++;
                        return Integer.valueOf(hour);
                      case "getTimestamp":
                        reads++;
                        return Long.valueOf(0L);
                      case "getCal":
                        reads++;
                        return null;
                      default:
                        return objectMethod(proxy, method, arguments, "ScriptedClock");
                    }
                  });
    }

    int readCount() {
      return reads;
    }

    void resetReads() {
      reads = 0;
    }
  }

  private static final class ScriptedListenerManager {
    final List<Object> listeners = new ArrayList<Object>();
    final ListenerManagerAPI api;
    boolean failNextAddBefore;
    boolean failNextAddAfter;
    boolean failNextGetListeners;
    Object lastAddAttempt;

    @SuppressWarnings("unchecked")
    <T> List<T> listenersOf(Class<T> type) {
      List<T> result = new ArrayList<T>();
      for (Object listener : listeners) {
        if (type.isInstance(listener)) {
          result.add((T) listener);
        }
      }
      return result;
    }

    ScriptedListenerManager() {
      api =
          (ListenerManagerAPI)
              Proxy.newProxyInstance(
                  ListenerManagerAPI.class.getClassLoader(),
                  new Class<?>[] {ListenerManagerAPI.class},
                  (proxy, method, arguments) -> {
                    switch (method.getName()) {
                      case "addListener":
                        lastAddAttempt = arguments[0];
                        if (failNextAddBefore) {
                          failNextAddBefore = false;
                          throw new IllegalStateException("injected add before failure");
                        }
                        if (!containsIdentity(listeners, arguments[0])) {
                          listeners.add(arguments[0]);
                        }
                        if (failNextAddAfter) {
                          failNextAddAfter = false;
                          throw new IllegalStateException("injected add after failure");
                        }
                        return null;
                      case "removeListener":
                        removeIdentity(listeners, arguments[0]);
                        return null;
                      case "removeListenerOfClass":
                        removeInstances(listeners, (Class<?>) arguments[0]);
                        return null;
                      case "hasListener":
                        return containsIdentity(listeners, arguments[0]);
                      case "hasListenerOfClass":
                        return hasInstance(listeners, (Class<?>) arguments[0]);
                      case "getListeners":
                        if (failNextGetListeners) {
                          failNextGetListeners = false;
                          throw new IllegalStateException("injected listener lookup failure");
                        }
                        return listenersOf((Class<?>) arguments[0]);
                      default:
                        return objectMethod(proxy, method, arguments, "ScriptedListenerManager");
                    }
                  });
    }
  }

  private static Object objectMethod(
      Object proxy, java.lang.reflect.Method method, Object[] arguments, String label) {
    if ("toString".equals(method.getName())) {
      return label;
    }
    if ("hashCode".equals(method.getName())) {
      return Integer.valueOf(System.identityHashCode(proxy));
    }
    if ("equals".equals(method.getName())) {
      return Boolean.valueOf(proxy == arguments[0]);
    }
    throw new UnsupportedOperationException(method.getName());
  }

  private static boolean containsIdentity(List<?> values, Object candidate) {
    for (Object value : values) {
      if (value == candidate) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasInstance(List<?> values, Class<?> type) {
    for (Object value : values) {
      if (type.isInstance(value)) {
        return true;
      }
    }
    return false;
  }

  private static void removeIdentity(List<?> values, Object candidate) {
    for (int index = values.size() - 1; index >= 0; index--) {
      if (values.get(index) == candidate) {
        values.remove(index);
      }
    }
  }

  private static void removeInstances(List<?> values, Class<?> type) {
    for (int index = values.size() - 1; index >= 0; index--) {
      if (type.isInstance(values.get(index))) {
        values.remove(index);
      }
    }
  }
}
