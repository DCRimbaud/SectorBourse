/*
 * 测试职责：验证 ABI114/115/116 与 committed snapshot 十三字段元数据的严格 Java 客户端契约。
 * 边界：默认 test source set 不包含 starsectorAdapter 输出，因此只读加载已编译适配器类并注入内存传输；
 * 不加载真实 DLL、不访问游戏、不修改存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LiveRuntimeHostAbi114To116ContractTest {
  private static final String GENERATION = "0000000001";
  private static final String COMMITTED_HASH = repeat('a');
  private static final String RUNTIME_HASH = repeat('b');
  private static final String BOOTSTRAP_HASH = repeat('c');
  private static final String SNAPSHOT_HASH = repeat('d');
  private static final String LIFECYCLE_HASH = repeat('e');
  private static final String SHUTDOWN_HASH = repeat('f');
  private static final String NEXT_COMMITTED_HASH = repeat('1');
  private static final String WRONG_HASH = repeat('2');
  private static final String MARKET_HASH = repeat('3');

  private static URLClassLoader adapterLoader;
  private static Class<?> clientClass;
  private static Class<?> transportClass;
  private static Class<?> snapshotClass;

  @BeforeAll
  static void loadCompiledAdapter() throws Exception {
    Path output = Paths.get("build", "classes", "java", "starsectorAdapter").toAbsolutePath();
    Assumptions.assumeTrue(
        Files.isDirectory(output), "run compileStarsectorAdapterJava before this contract test");
    adapterLoader = openAdapterLoader(output);
    clientClass =
        Class.forName(
            "org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1",
            true,
            adapterLoader);
    transportClass = Class.forName(clientClass.getName() + "$Transport", false, adapterLoader);
    snapshotClass =
        Class.forName(clientClass.getName() + "$SnapshotResultV1", false, adapterLoader);
  }

  @AfterAll
  static void closeAdapterLoader() throws IOException {
    if (adapterLoader != null) {
      adapterLoader.close();
    }
  }

  @Test
  void abiConstantsAndNativeBridgeThinEntriesMatchFrozenContract() throws Exception {
    String apiJar = System.getenv("STARSECTOR_API_JAR");
    Assumptions.assumeTrue(
        apiJar != null && Files.isRegularFile(Paths.get(apiJar)),
        "STARSECTOR_API_JAR is required to initialize SectorBourseNativeBridge");
    Class<?> bridge =
        Class.forName(
            "org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge",
            true,
            adapterLoader);

    assertEquals(40, bridge.getField("EXPECTED_ABI_VERSION").getInt(null));
    assertEquals(114, bridge.getField("LIVE_OPERATION_BOOTSTRAP_HOST_RUNTIME").getInt(null));
    assertEquals(115, bridge.getField("LIVE_OPERATION_READ_COMMITTED_HOST_VIEW").getInt(null));
    assertEquals(116, bridge.getField("LIVE_OPERATION_OBSERVE_COMPANY_DAY").getInt(null));
    assertEquals(117, bridge.getField("LIVE_OPERATION_ADVANCE_MARKET_SESSION").getInt(null));
    assertEquals(118, bridge.getField("LIVE_OPERATION_TERMINATION_COMMAND").getInt(null));
    assertEquals(119, bridge.getField("LIVE_OPERATION_READ_TERMINATION_STATE").getInt(null));
    assertEquals(120, bridge.getField("LIVE_OPERATION_EXPORT_COMMITTED_SNAPSHOT").getInt(null));
    assertEquals(121, bridge.getField("LIVE_OPERATION_RESTORE_COMMITTED_SNAPSHOT").getInt(null));
    assertEquals(122, bridge.getField("LIVE_OPERATION_READ_HOST_RUNTIME_SNAPSHOT").getInt(null));
    assertEquals(123, bridge.getField("LIVE_OPERATION_EXECUTE_NPC_TERMINATION").getInt(null));
    assertEquals(
        124, bridge.getField("LIVE_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY").getInt(null));
    assertEquals(130, bridge.getField("LIVE_OPERATION_CAMPAIGN_START_CONFIGURATION").getInt(null));
    assertEquals(132, bridge.getField("LIVE_OPERATION_RECORD_PUBLIC_EVENT").getInt(null));
    assertEquals(133, bridge.getField("LIVE_OPERATION_READ_PENDING_PUBLIC_EVENTS").getInt(null));
    assertEquals(140, bridge.getField("LIVE_OPERATION_RESOLVE_DIAGNOSTICS").getInt(null));
    assertEquals(
        141, bridge.getField("LIVE_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK").getInt(null));
    assertEquals(
        142,
        bridge.getField("LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE").getInt(null));
    assertEquals(143, bridge.getField("LIVE_OPERATION_PROJECT_ORDER_TICKET_QUANTITY").getInt(null));

    Method bootstrap = bridge.getMethod("bootstrapHostRuntimeBuffered", String.class);
    Method readView =
        bridge.getMethod("readCommittedHostViewLiveCashStock", long.class, String.class);
    Method observe = bridge.getMethod("observeCompanyDayLiveCashStock", long.class, String.class);
    Method advance =
        bridge.getMethod("advanceMarketSessionLiveCashStock", long.class, String.class);
    Method termination =
        bridge.getMethod("terminationCommandLiveCashStock", long.class, String.class);
    Method readTermination =
        bridge.getMethod("readTerminationStateLiveCashStock", long.class, String.class);
    Method exportCommitted = bridge.getMethod("exportCommittedSnapshotLiveCashStock", long.class);
    Method restoreCommitted =
        bridge.getMethod("restoreCommittedSnapshotLiveCashStock", String.class);
    Method readHostSnapshot =
        bridge.getMethod("readHostRuntimeSnapshotLiveCashStock", long.class, String.class);
    Method executeNpcTermination =
        bridge.getMethod("executeNpcTerminationLiveCashStock", long.class, String.class);
    Method readHostHistory =
        bridge.getMethod("readHostRuntimePriceHistoryLiveCashStock", long.class, String.class);
    Method campaignStartConfiguration =
        bridge.getMethod("resolveCampaignStartConfiguration", String.class);
    Method recordPublicEvent =
        bridge.getMethod("recordPublicEventLiveCashStock", long.class, String.class);
    Method readPendingPublicEvents =
        bridge.getMethod("readPendingPublicEventsLiveCashStock", long.class, String.class);
    Method resolveDiagnostics = bridge.getMethod("resolveDiagnostics", String.class);
    Method projectParticipantDerivedTick =
        bridge.getMethod("projectParticipantDerivedTick", String.class);
    assertTrue(bootstrap.getReturnType().equals(String.class));
    assertTrue(readView.getReturnType().equals(String.class));
    assertTrue(observe.getReturnType().equals(String.class));
    assertTrue(advance.getReturnType().equals(String.class));
    assertTrue(termination.getReturnType().equals(String.class));
    assertTrue(readTermination.getReturnType().equals(String.class));
    assertTrue(exportCommitted.getReturnType().equals(String.class));
    assertTrue(restoreCommitted.getReturnType().equals(String.class));
    assertTrue(readHostSnapshot.getReturnType().equals(String.class));
    assertTrue(executeNpcTermination.getReturnType().equals(String.class));
    assertTrue(readHostHistory.getReturnType().equals(String.class));
    assertTrue(campaignStartConfiguration.getReturnType().equals(String.class));
    assertTrue(recordPublicEvent.getReturnType().equals(String.class));
    assertTrue(readPendingPublicEvents.getReturnType().equals(String.class));
    assertTrue(resolveDiagnostics.getReturnType().equals(String.class));
    assertTrue(projectParticipantDerivedTick.getReturnType().equals(String.class));
    Class<?> handle =
        Class.forName(
            "org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge$LiveCashStockHandle",
            false,
            adapterLoader);
    assertEquals(
        String.class, handle.getMethod("readCommittedHostView", String.class).getReturnType());
    assertEquals(String.class, handle.getMethod("observeCompanyDay", String.class).getReturnType());
    assertEquals(
        String.class, handle.getMethod("advanceMarketSession", String.class).getReturnType());
    assertEquals(
        String.class, handle.getMethod("terminationCommand", String.class).getReturnType());
    assertEquals(
        String.class, handle.getMethod("readTerminationState", String.class).getReturnType());
    assertEquals(
        String.class, handle.getMethod("readHostRuntimeSnapshot", String.class).getReturnType());
    assertEquals(
        String.class, handle.getMethod("executeNpcTermination", String.class).getReturnType());
    assertEquals(
        String.class,
        handle.getMethod("readHostRuntimePriceHistory", String.class).getReturnType());
    assertEquals(String.class, handle.getMethod("exportCommittedSnapshot").getReturnType());
    assertThrows(
        NullPointerException.class, () -> invokeReflective(bootstrap, null, new Object[] {null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(readView, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(observe, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(advance, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(termination, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(readTermination, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(restoreCommitted, null, new Object[] {null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(readHostSnapshot, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () ->
            invokeReflective(executeNpcTermination, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(readHostHistory, null, new Object[] {Long.valueOf(41L), null}));
    assertThrows(
        NullPointerException.class,
        () -> invokeReflective(resolveDiagnostics, null, new Object[] {null}));
  }

  @Test
  void bootstrapParsesExactMetadataAndPreservesHostRequest() throws Exception {
    TransportScript transport = new TransportScript();
    transport.bootstrapResponse = bootstrapResponse();
    String request = "{\"schemaVersion\":1,\"runtimeId\":\"runtime-a\"}";

    Object result =
        callStatic(
            clientClass,
            "bootstrapHostRuntime",
            new Class<?>[] {String.class, transportClass},
            request,
            proxy(transport));

    assertEquals(request, transport.bootstrapRequest);
    assertEquals(41L, call(result, "handleId"));
    assertEquals(0L, call(call(result, "observation"), "sequence"));
    assertEquals(1L, call(result, "bootstrapVersion"));
    assertEquals("equity:aaa", call(result, "primaryInstrumentId"));
    assertEquals(1L, call(result, "marketCount"));
    assertEquals(1L, call(result, "accountCount"));
    assertEquals(RUNTIME_HASH, call(result, "configurationHash"));
    assertEquals(RUNTIME_HASH, call(result, "compositionHash"));
    assertEquals(BOOTSTRAP_HASH, call(result, "bootstrapHash"));
  }

  @Test
  void bootstrapFailsClosedOnHandleVersionHashAndUnknownFields() throws Exception {
    String valid = bootstrapResponse();
    assertRejected(() -> bootstrapWith(valid.replace("\"handleId\":41", "\"handleId\":0")));
    assertRejected(
        () -> bootstrapWith(valid.replace("\"bootstrapVersion\":1", "\"bootstrapVersion\":2")));
    assertRejected(
        () -> bootstrapWith(valid.replace("\"marketCount\":1", "\"marketCount\":\"1\"")));
    assertRejected(
        () ->
            bootstrapWith(
                valid.replace(
                    "\"configurationHash\":\"" + RUNTIME_HASH + "\"",
                    "\"configurationHash\":\"" + RUNTIME_HASH.toUpperCase(Locale.ROOT) + "\"")));
    assertRejected(() -> bootstrapWith(valid.replaceFirst("}$", ",\"unexpected\":true}")));
  }

  @Test
  void committedHostViewParsesAllSectionsWithoutAdvancingObservation() throws Exception {
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse();
    transport.viewResponse = viewResponse(validViewResult());
    Object client =
        callStatic(
            clientClass,
            "initialize",
            new Class<?>[] {String.class, transportClass},
            "{}",
            proxy(transport));

    Object result =
        call(
            client,
            "readCommittedHostView",
            new Class<?>[] {String.class},
            "{\"schemaVersion\":1,\"accountId\":\"acct-a\",\"expectedGeneration\":\""
                + GENERATION
                + "\",\"expectedSequence\":0}");

    assertTrue(transport.viewRequest.contains("\"accountId\":\"acct-a\""));
    assertEquals(1, call(result, "schemaVersion"));
    assertEquals(0L, call(call(result, "observation"), "sequence"));
    assertEquals(RUNTIME_HASH, call(result, "runtimeStateHash"));
    Object market = call(result, "market");
    assertEquals("equity:aaa", ((Optional<?>) call(market, "primaryInstrumentId")).get());
    assertEquals(1, ((List<?>) call(market, "quotes")).size());
    assertEquals("acct-a", call(call(result, "account"), "accountId"));
    assertEquals("acct-a", call(call(result, "orders"), "accountId"));
    assertEquals("UNAVAILABLE", String.valueOf(call(call(result, "risk"), "evaluationStatus")));
    Object sides = call(result, "sideDomains");
    assertEquals("UNBOUND", String.valueOf(call(call(sides, "productCatalog"), "status")));
    assertEquals("UNBOUND", String.valueOf(call(call(sides, "companyDay"), "status")));
    assertTrue(((String) call(result, "accountJson")).contains("\"accountId\":\"acct-a\""));
    assertEquals(0L, call(call(client, "observation"), "sequence"));
  }

  @Test
  void committedHostViewConvenienceFenceAndBootstrapClientWork() throws Exception {
    TransportScript transport = new TransportScript();
    transport.bootstrapResponse = bootstrapResponse();
    transport.viewResponse = viewResponse(validViewResult());
    Object client =
        callStatic(
            clientClass,
            "bootstrapHostRuntimeClient",
            new Class<?>[] {String.class, transportClass},
            "{\"schemaVersion\":1}",
            proxy(transport));

    Object result =
        call(
            client,
            "readCommittedHostView",
            new Class<?>[] {String.class, long.class},
            "acct-a",
            Long.valueOf(0L));

    assertTrue(transport.viewRequest.contains("\"expectedGeneration\":\"" + GENERATION + "\""));
    assertTrue(transport.viewRequest.contains("\"expectedSequence\":0"));
    assertEquals("acct-a", call(call(result, "account"), "accountId"));
  }

  @Test
  void committedHostViewRejectsObservationHashHandleAndAccountMismatch() throws Exception {
    String valid = validViewResult();
    assertViewRejected(
        valid.replace(
            "\"observation\":{\"sequence\":0,\"generation\":\""
                + GENERATION
                + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
                + COMMITTED_HASH
                + "\"",
            "\"observation\":{\"sequence\":0,\"generation\":\""
                + GENERATION
                + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
                + WRONG_HASH
                + "\""));
    assertViewRejected(
        valid.replace(
            "\"snapshotHash\":\"" + RUNTIME_HASH + "\"",
            "\"snapshotHash\":\"" + RUNTIME_HASH.toUpperCase(Locale.ROOT) + "\""));
    assertViewRejected(valid.replace("\"tickBudgetUnits\":100", "\"tickBudgetUnits\":101"));
    assertViewRejected(valid.replace("\"permanentImpact\":0", "\"permanentImpact\":10001"));
    TransportScript wrongHandle = new TransportScript();
    wrongHandle.initializeResponse = initializedResponse();
    wrongHandle.viewResponse = viewResponse(valid).replace("\"handleId\":41", "\"handleId\":42");
    Object client = initializeClient(wrongHandle);
    assertRejected(
        () ->
            call(
                client,
                "readCommittedHostView",
                new Class<?>[] {String.class},
                "{\"schemaVersion\":1,\"accountId\":\"acct-a\"}"));
    assertViewRejectedForAccount(valid, "acct-b");
  }

  @Test
  void committedHostViewRejectsInvalidSideDomainStatusShapeAndClosure() throws Exception {
    String valid = validViewResult();
    assertViewRejected(valid.replace("\"status\":\"UNBOUND\"", "\"status\":\"BROKEN\""));
    String unavailableWithSnapshot =
        valid.replace(
            "\"productCatalog\":{\"status\":\"UNBOUND\",\"stateHash\":null,"
                + "\"snapshotJson\":null,\"itemCount\":null,"
                + "\"reasonCode\":\"OPTIONAL_SIDE_DOMAIN_NOT_BOUND\"}",
            "\"productCatalog\":{\"status\":\"UNAVAILABLE\",\"stateHash\":null,"
                + "\"snapshotJson\":\"{}\",\"itemCount\":null,"
                + "\"reasonCode\":\"SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE\"}");
    assertViewRejected(unavailableWithSnapshot);
    String brokenDependency =
        valid.replace(
            "\"fundRuntime\":{\"status\":\"UNBOUND\",\"stateHash\":null,"
                + "\"snapshotJson\":null,\"itemCount\":null,"
                + "\"reasonCode\":\"OPTIONAL_SIDE_DOMAIN_NOT_BOUND\"}",
            "\"fundRuntime\":{\"status\":\"UNAVAILABLE\",\"stateHash\":null,"
                + "\"snapshotJson\":null,\"itemCount\":null,"
                + "\"reasonCode\":\"SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE\"}");
    assertViewRejected(brokenDependency);
  }

  @Test
  void committedHostViewRejectsUnknownMissingAndDuplicateFields() throws Exception {
    String valid = validViewResult();
    assertViewRejected(
        valid.replace("\"schemaVersion\":1,", "\"schemaVersion\":1,\"unexpected\":1,"));
    assertViewRejected(valid.replace("\"schemaVersion\":1,", ""));
    assertViewRejected(
        valid.replace("\"schemaVersion\":1,", "\"schemaVersion\":1,\"schemaVersion\":1,"));
  }

  @Test
  void companyDayAppliedAndReplayedAdvanceOnlyOnApplied() throws Exception {
    TransportScript appliedTransport = new TransportScript();
    appliedTransport.initializeResponse = initializedResponse();
    appliedTransport.companyDayResponse =
        companyDayResponse(
            "APPLIED",
            "null",
            "APPLIED",
            "null",
            "APPLIED",
            "[\"event-1\"]",
            1L,
            NEXT_COMMITTED_HASH,
            1L,
            1L);
    Object appliedClient = initializeClient(appliedTransport);
    Object applied =
        call(
            appliedClient,
            "observeCompanyDay",
            new Class<?>[] {String.class},
            "{\"expectedGeneration\":\"" + GENERATION + "\",\"expectedSequence\":0}");
    assertEquals("APPLIED", String.valueOf(call(applied, "status")));
    assertEquals("APPLIED", String.valueOf(call(applied, "shutdownBaseline")));
    assertEquals(
        "{\"expectedGeneration\":\"" + GENERATION + "\",\"expectedSequence\":0}",
        appliedTransport.companyDayRequest);
    assertEquals(1L, call(call(appliedClient, "observation"), "sequence"));
    assertEquals(NEXT_COMMITTED_HASH, call(call(appliedClient, "observation"), "stateHash"));

    TransportScript replayTransport = new TransportScript();
    replayTransport.initializeResponse = initializedResponse();
    replayTransport.companyDayResponse =
        companyDayResponse(
            "REPLAYED",
            "null",
            "REPLAYED",
            "null",
            "REPLAYED",
            "[\"event-1\"]",
            0L,
            COMMITTED_HASH,
            1L,
            1L);
    Object replayClient = initializeClient(replayTransport);
    Object replay =
        call(
            replayClient,
            "observeCompanyDay",
            new Class<?>[] {String.class},
            "{\"expectedSequence\":0}");
    assertEquals("REPLAYED", String.valueOf(call(replay, "status")));
    assertEquals("REPLAYED", String.valueOf(call(replay, "shutdownBaseline")));
    assertEquals(0L, call(call(replayClient, "observation"), "sequence"));
  }

  @Test
  void companyDayRejectedAndConflictStatusesAreValidated() throws Exception {
    TransportScript rejectedTransport = new TransportScript();
    rejectedTransport.initializeResponse = initializedResponse();
    rejectedTransport.companyDayResponse =
        companyDayResponse(
            "REJECTED",
            "\"LIFECYCLE_REJECTED\"",
            "REJECTED",
            "\"INVALID_OBSERVATION\"",
            "UNCHANGED",
            "[]",
            0L,
            COMMITTED_HASH,
            -1L,
            0L);
    Object rejectedClient = initializeClient(rejectedTransport);
    Object rejected =
        call(
            rejectedClient,
            "observeCompanyDay",
            new Class<?>[] {String.class},
            "{\"expectedSequence\":0}");
    assertEquals("REJECTED", String.valueOf(call(rejected, "status")));
    assertEquals("LIFECYCLE_REJECTED", String.valueOf(call(rejected, "reasonCode")));
    assertEquals(0L, call(call(rejectedClient, "observation"), "sequence"));

    String conflictAsRejected =
        companyDayResponse(
                "REJECTED",
                "\"IDEMPOTENCY_CONFLICT\"",
                "null",
                "null",
                "UNCHANGED",
                "[]",
                0L,
                COMMITTED_HASH,
                -1L,
                0L)
            .replace(
                "\"status\":\"REJECTED\",\"reasonCode\":\"IDEMPOTENCY_CONFLICT\"",
                "\"status\":\"REJECTED\",\"reasonCode\":\"IDEMPOTENCY_CONFLICT\"");
    assertCompanyDayRejected(conflictAsRejected);

    String conflictAsConflict =
        companyDayResponse(
                "CONFLICT",
                "\"IDEMPOTENCY_CONFLICT\"",
                "CONFLICT",
                "\"IDEMPOTENCY_CONFLICT\"",
                "UNCHANGED",
                "[]",
                0L,
                COMMITTED_HASH,
                1L,
                1L)
            .replace("\"status\":\"CONFLICT\"", "\"status\":\"REJECTED\"");
    assertCompanyDayRejected(conflictAsConflict);
  }

  @Test
  void companyDayRejectsInvalidEnumsHashesJsonBoundaryAndMutationFence() throws Exception {
    String validRejected =
        companyDayResponse(
            "REJECTED",
            "\"LIFECYCLE_REJECTED\"",
            "REJECTED",
            "\"INVALID_OBSERVATION\"",
            "UNCHANGED",
            "[]",
            0L,
            COMMITTED_HASH,
            -1L,
            0L);
    assertCompanyDayRejected(
        validRejected.replace("\"INVALID_OBSERVATION\"", "\"UNKNOWN_REASON\""));
    assertCompanyDayRejected(
        validRejected.replace(LIFECYCLE_HASH, LIFECYCLE_HASH.toUpperCase(Locale.ROOT)));
    assertCompanyDayRejected(
        validRejected.replace("\"snapshotJson\":\"{}\"", "\"snapshotJson\":\"{} \""));
    assertCompanyDayRejected(
        validRejected.replace("\"lifecycleStatus\":\"REJECTED\"", "\"lifecycleStatus\":\"BOGUS\""));

    TransportScript fenceTransport = new TransportScript();
    fenceTransport.initializeResponse = initializedResponse();
    fenceTransport.companyDayResponse =
        companyDayResponse(
            "APPLIED", "null", "APPLIED", "null", "APPLIED", "[]", 0L, NEXT_COMMITTED_HASH, 1L, 1L);
    Object client = initializeClient(fenceTransport);
    assertRejected(
        () ->
            call(
                client,
                "observeCompanyDay",
                new Class<?>[] {String.class},
                "{\"expectedSequence\":0}"));
  }

  @Test
  void marketAdvanceParsesAppliedReplayedAndRejectedOutcomes() throws Exception {
    String appliedRequest =
        "{\"schemaVersion\":1,\"requestId\":\"advance-1\","
            + "\"expectedGeneration\":\""
            + GENERATION
            + "\",\"expectedSequence\":0,\"target\":{\"dayId\":1,\"localTick\":6},"
            + "\"dayOpenFacts\":[]}";
    TransportScript appliedTransport = new TransportScript();
    appliedTransport.initializeResponse = initializedResponse();
    appliedTransport.advanceResponse =
        envelope(
            "APPLIED",
            41L,
            1L,
            1L,
            6L,
            8L,
            NEXT_COMMITTED_HASH,
            marketAdvanceResult("APPLIED", "advance-1", false),
            null);
    Object appliedClient = initializeClient(appliedTransport);
    Object applied =
        call(appliedClient, "advanceMarketSession", new Class<?>[] {String.class}, appliedRequest);
    assertEquals(appliedRequest, appliedTransport.advanceRequest);
    assertEquals("APPLIED", String.valueOf(call(applied, "status")));
    assertEquals("advance-1", call(applied, "requestId"));
    assertEquals(1L, call(call(applied, "observation"), "sequence"));
    assertEquals(8L, call(call(applied, "observation"), "ledgerTick"));

    String derivedRequest =
        "{\"schemaVersion\":1,\"expectedGeneration\":\""
            + GENERATION
            + "\",\"expectedSequence\":0,\"target\":{\"dayId\":1,\"localTick\":6},"
            + "\"dayOpenFacts\":[]}";
    TransportScript derivedTransport = new TransportScript();
    derivedTransport.initializeResponse = initializedResponse();
    derivedTransport.advanceResponse =
        envelope(
            "APPLIED",
            41L,
            1L,
            1L,
            6L,
            8L,
            NEXT_COMMITTED_HASH,
            marketAdvanceResult("APPLIED", "sxb-market-derived", false),
            null);
    Object derivedClient = initializeClient(derivedTransport);
    Object derived =
        call(derivedClient, "advanceMarketSession", new Class<?>[] {String.class}, derivedRequest);
    assertEquals(derivedRequest, derivedTransport.advanceRequest);
    assertEquals("sxb-market-derived", call(derived, "requestId"));

    String replayResult = marketAdvanceResult("REPLAYED", "advance-1", false);
    TransportScript replayTransport = new TransportScript();
    replayTransport.initializeResponse =
        envelope("INITIALIZED", 41L, 0L, 1L, 6L, 8L, NEXT_COMMITTED_HASH, null, null);
    replayTransport.advanceResponse =
        envelope("REPLAYED", 41L, 0L, 1L, 6L, 8L, NEXT_COMMITTED_HASH, replayResult, null);
    Object replayClient = initializeClient(replayTransport);
    Object replayed =
        call(replayClient, "advanceMarketSession", new Class<?>[] {String.class}, appliedRequest);
    assertEquals("REPLAYED", String.valueOf(call(replayed, "status")));
    assertEquals(0L, call(call(replayed, "observation"), "sequence"));
    assertEquals(5L, call(call(replayed, "from"), "localTick"));
    assertEquals(6L, call(call(replayed, "to"), "localTick"));

    TransportScript lostResponseRetryTransport = new TransportScript();
    lostResponseRetryTransport.initializeResponse =
        envelope("INITIALIZED", 41L, 0L, 1L, 5L, 7L, COMMITTED_HASH, null, null);
    lostResponseRetryTransport.advanceResponse =
        envelope(
            "REPLAYED",
            41L,
            1L,
            1L,
            6L,
            8L,
            NEXT_COMMITTED_HASH,
            marketAdvanceResult("REPLAYED", "advance-1", false),
            null);
    Object lostResponseRetryClient = initializeClient(lostResponseRetryTransport);
    Object lostResponseReplay =
        call(
            lostResponseRetryClient,
            "advanceMarketSession",
            new Class<?>[] {String.class},
            appliedRequest);
    assertEquals("REPLAYED", String.valueOf(call(lostResponseReplay, "status")));
    assertEquals(1L, call(call(lostResponseReplay, "observation"), "sequence"));
    assertEquals(
        NEXT_COMMITTED_HASH, call(call(lostResponseRetryClient, "observation"), "stateHash"));
    assertEquals(6L, call(call(lostResponseRetryClient, "observation"), "tick"));

    String rejectionResult =
        "{\"status\":\"REJECTED\",\"requestId\":\"advance-1\","
            + "\"reasonCode\":\"IDEMPOTENCY_CONFLICT\","
            + "\"diagnosticCode\":\"SXB-LIVE-MARKET-ADVANCE-IDEMPOTENCY\","
            + "\"diagnostic\":\"requestId was reused\"}";
    TransportScript rejectedTransport = new TransportScript();
    rejectedTransport.initializeResponse = initializedResponse();
    rejectedTransport.advanceResponse =
        rejectedMarketAdvanceEnvelope(
            0L, 1L, 5L, 7L, COMMITTED_HASH, rejectionResult, "SXB-LIVE-MARKET-ADVANCE-IDEMPOTENCY");
    Object rejectedClient = initializeClient(rejectedTransport);
    Object rejected =
        call(rejectedClient, "advanceMarketSession", new Class<?>[] {String.class}, appliedRequest);
    assertEquals("REJECTED", String.valueOf(call(rejected, "status")));
    assertEquals("advance-1", call(rejected, "requestId"));
    assertEquals(
        "IDEMPOTENCY_CONFLICT", ((Optional<?>) call(rejected, "rejectionReasonCode")).get());
    assertEquals(0L, call(call(rejectedClient, "observation"), "sequence"));
    assertEquals(COMMITTED_HASH, call(call(rejectedClient, "observation"), "stateHash"));

    String derivedRejectionResult = rejectionResult.replace("advance-1", "sxb-market-derived");
    TransportScript derivedRejectedTransport = new TransportScript();
    derivedRejectedTransport.initializeResponse = initializedResponse();
    derivedRejectedTransport.advanceResponse =
        rejectedMarketAdvanceEnvelope(
            0L,
            1L,
            5L,
            7L,
            COMMITTED_HASH,
            derivedRejectionResult,
            "SXB-LIVE-MARKET-ADVANCE-IDEMPOTENCY");
    Object derivedRejectedClient = initializeClient(derivedRejectedTransport);
    Object derivedRejected =
        call(
            derivedRejectedClient,
            "advanceMarketSession",
            new Class<?>[] {String.class},
            "{\"schemaVersion\":1,\"expectedGeneration\":\""
                + GENERATION
                + "\",\"expectedSequence\":0,\"target\":{\"dayId\":1,\"localTick\":6},"
                + "\"dayOpenFacts\":[]}");
    assertEquals("sxb-market-derived", call(derivedRejected, "requestId"));
  }

  @Test
  void marketAdvanceRejectsStaleFenceAndInconsistentReplayPayload() throws Exception {
    TransportScript staleTransport = new TransportScript();
    staleTransport.initializeResponse = initializedResponse();
    Object staleClient = initializeClient(staleTransport);
    String staleRequest =
        "{\"schemaVersion\":1,\"requestId\":\"advance-stale\","
            + "\"expectedGeneration\":\""
            + GENERATION
            + "\",\"expectedSequence\":1,\"target\":{\"dayId\":1,\"localTick\":6},"
            + "\"dayOpenFacts\":[]}";
    assertRejected(
        () ->
            call(staleClient, "advanceMarketSession", new Class<?>[] {String.class}, staleRequest));
    assertEquals(null, staleTransport.advanceRequest);

    TransportScript wrongReplayTransport = new TransportScript();
    wrongReplayTransport.initializeResponse = initializedResponse();
    wrongReplayTransport.advanceResponse =
        envelope(
            "REPLAYED",
            41L,
            0L,
            1L,
            5L,
            7L,
            COMMITTED_HASH,
            marketAdvanceResult("REPLAYED", "advance-other", false),
            null);
    Object wrongReplayClient = initializeClient(wrongReplayTransport);
    String request =
        "{\"schemaVersion\":1,\"requestId\":\"advance-1\","
            + "\"expectedGeneration\":\""
            + GENERATION
            + "\",\"expectedSequence\":0,\"target\":{\"dayId\":1,\"localTick\":6},"
            + "\"dayOpenFacts\":[]}";
    assertRejected(
        () ->
            call(
                wrongReplayClient, "advanceMarketSession", new Class<?>[] {String.class}, request));
  }

  @Test
  void snapshotMetadataAcceptsLegacySevenAndExtendedThirteenAndRestoresLosslessly()
      throws Exception {
    String snapshotDocument = v11Snapshot();
    String legacyMetadata =
        "{\"runtimeStateHash\":\""
            + COMMITTED_HASH
            + "\",\"committedStateHash\":\""
            + NEXT_COMMITTED_HASH
            + "\",\"productCatalogJson\":\"{}\",\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
            + "\"companyLifecycleJson\":null}";
    TransportScript legacyTransport = new TransportScript();
    legacyTransport.initializeResponse = initializedResponse(NEXT_COMMITTED_HASH);
    legacyTransport.snapshotResponse =
        snapshotResponse(snapshotDocument, legacyMetadata, NEXT_COMMITTED_HASH);
    legacyTransport.restoreResponse = restoredResponse(NEXT_COMMITTED_HASH);
    Object legacyClient = initializeClient(legacyTransport);
    Object legacySnapshot = call(legacyClient, "snapshot", new Class<?>[] {});
    assertEquals(false, call(legacySnapshot, "hasExtendedMetadata"));
    assertEquals("{}", ((Optional<?>) call(legacySnapshot, "productCatalogJson")).orElse(null));
    assertFalse(((Optional<?>) call(legacySnapshot, "companyDayJson")).isPresent());
    callStatic(
        clientClass,
        "restoreCommitted",
        new Class<?>[] {snapshotClass, transportClass},
        legacySnapshot,
        proxy(legacyTransport));
    assertFalse(legacyTransport.restoreRequest.contains("\"primaryInstrumentId\""));
    assertFalse(legacyTransport.restoreRequest.contains("\"companyDayJson\""));

    String extendedMetadata =
        "{\"runtimeStateHash\":\""
            + COMMITTED_HASH
            + "\",\"committedStateHash\":\""
            + NEXT_COMMITTED_HASH
            + "\",\"primaryInstrumentId\":\"equity:aaa\",\"bootstrapHash\":\""
            + BOOTSTRAP_HASH
            + "\",\"productCatalogJson\":\"{}\",\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
            + "\"companyDayJson\":\"{}\",\"companyLifecycleJson\":\"{}\","
            + "\"companyCatalogJson\":\"{}\",\"terminationEventsJson\":\"{}\","
            + "\"terminationStoreJson\":\"{}\"}";
    TransportScript extendedTransport = new TransportScript();
    extendedTransport.initializeResponse = initializedResponse(NEXT_COMMITTED_HASH);
    extendedTransport.snapshotResponse =
        snapshotResponse(snapshotDocument, extendedMetadata, NEXT_COMMITTED_HASH);
    extendedTransport.restoreResponse = restoredResponse(NEXT_COMMITTED_HASH);
    Object extendedClient = initializeClient(extendedTransport);
    Object extendedSnapshot = call(extendedClient, "snapshot", new Class<?>[] {});
    assertEquals(true, call(extendedSnapshot, "hasExtendedMetadata"));
    assertEquals("equity:aaa", ((Optional<?>) call(extendedSnapshot, "primaryInstrumentId")).get());
    assertEquals(BOOTSTRAP_HASH, ((Optional<?>) call(extendedSnapshot, "bootstrapHash")).get());
    assertEquals("{}", ((Optional<?>) call(extendedSnapshot, "companyDayJson")).get());
    assertEquals("{}", ((Optional<?>) call(extendedSnapshot, "companyCatalogJson")).get());
    assertEquals("{}", ((Optional<?>) call(extendedSnapshot, "terminationEventsJson")).get());
    assertEquals("{}", ((Optional<?>) call(extendedSnapshot, "terminationStoreJson")).get());
    callStatic(
        clientClass,
        "restoreCommitted",
        new Class<?>[] {snapshotClass, transportClass},
        extendedSnapshot,
        proxy(extendedTransport));
    String restore = extendedTransport.restoreRequest;
    assertTrue(restore.contains("\"primaryInstrumentId\":\"equity:aaa\""));
    assertTrue(restore.contains("\"bootstrapHash\":\"" + BOOTSTRAP_HASH + "\""));
    assertTrue(restore.contains("\"committedStateHash\":\"" + NEXT_COMMITTED_HASH + "\""));
    assertTrue(restore.contains("\"companyDayJson\":\"{}\""));
    assertTrue(restore.contains("\"companyLifecycleJson\":\"{}\""));
    assertTrue(restore.contains("\"companyCatalogJson\":\"{}\""));
    assertTrue(restore.contains("\"terminationEventsJson\":\"{}\""));
    assertTrue(restore.contains("\"terminationStoreJson\":\"{}\""));
  }

  @Test
  void snapshotMetadataRestoresDividendRuntimeWithoutOptionalProductState() throws Exception {
    String metadata =
        "{\"runtimeStateHash\":\""
            + COMMITTED_HASH
            + "\",\"committedStateHash\":\""
            + NEXT_COMMITTED_HASH
            + "\",\"productCatalogJson\":null,\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":\"{\\\"schemaVersion\\\":2}\","
            + "\"companyLifecycleJson\":null}";
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse(NEXT_COMMITTED_HASH);
    transport.snapshotResponse = snapshotResponse(v11Snapshot(), metadata, NEXT_COMMITTED_HASH);
    transport.restoreResponse = restoredResponse(NEXT_COMMITTED_HASH);
    Object client = initializeClient(transport);
    Object snapshot = call(client, "snapshot", new Class<?>[] {});
    assertTrue(((Optional<?>) call(snapshot, "dividendRuntimeJson")).isPresent());
    assertFalse(((Optional<?>) call(snapshot, "productCatalogJson")).isPresent());

    callStatic(
        clientClass,
        "restoreCommitted",
        new Class<?>[] {snapshotClass, transportClass},
        snapshot,
        proxy(transport));
    assertTrue(transport.restoreRequest.contains("\"dividendRuntimeJson\":{\"schemaVersion\":2}"));
    assertTrue(transport.restoreRequest.contains("\"productCatalogJson\":null"));
    assertTrue(transport.restoreRequest.contains("\"productQuoteJson\":null"));
  }

  @Test
  void snapshotMetadataAcceptsMarketOwnerExecutionSnapshotAndRestoresIt() throws Exception {
    String snapshotDocument = marketOwnerExecutionSnapshot();
    String marketDocument = marketStateDocument(1L, 7L);
    String metadata = marketOwnerMetadata(marketDocument);
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse(NEXT_COMMITTED_HASH);
    transport.snapshotResponse = snapshotResponse(snapshotDocument, metadata, NEXT_COMMITTED_HASH);
    transport.restoreResponse = restoredResponse(NEXT_COMMITTED_HASH);
    Object client = initializeClient(transport);

    Object snapshot = call(client, "snapshot", new Class<?>[] {});
    assertEquals(true, call(snapshot, "hasExtendedMetadata"));
    assertEquals(true, call(snapshot, "hasMarketMetadata"));
    assertEquals(MARKET_HASH, ((Optional<?>) call(snapshot, "marketStateHash")).get());
    assertEquals(marketDocument, ((Optional<?>) call(snapshot, "marketStateJson")).get());
    assertEquals("{}", ((Optional<?>) call(snapshot, "productCatalogJson")).get());

    callStatic(
        clientClass,
        "restoreCommitted",
        new Class<?>[] {snapshotClass, transportClass},
        snapshot,
        proxy(transport));
    String restore = transport.restoreRequest;
    assertTrue(restore.contains("\"committedSnapshotVersion\":2"));
    assertTrue(restore.contains("\"marketStateJson\":\"" + escapeJson(marketDocument) + "\""));
    assertTrue(restore.contains("\"committedStateHash\":\"" + NEXT_COMMITTED_HASH + "\""));
    assertFalse(restore.contains("\"marketStateHash\""));
  }

  @Test
  void marketOwnerSnapshotRejectsClockHashAndMetadataTampering() throws Exception {
    String snapshot = marketOwnerExecutionSnapshot();
    String market = marketStateDocument(1L, 7L);
    String metadata = marketOwnerMetadata(market);
    assertSnapshotRejected(
        snapshot,
        metadata.replace(
            "\"marketStateHash\":\"" + MARKET_HASH + "\"",
            "\"marketStateHash\":\"" + WRONG_HASH + "\""),
        NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshot, marketOwnerMetadata(marketStateDocument(2L, 7L)), NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshot, marketOwnerMetadata(marketStateDocument(1L, 8L)), NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshot.replace(
            "\"state_hash\":\"" + RUNTIME_HASH + "\"", "\"state_hash\":\"" + WRONG_HASH + "\""),
        metadata,
        NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshot,
        metadata.replace("\"committedStateHash\":\"" + NEXT_COMMITTED_HASH + "\",", ""),
        NEXT_COMMITTED_HASH);
  }

  @Test
  void snapshotMetadataRejectsMixedMissingUnknownDuplicateAndHashMismatch() throws Exception {
    String snapshotDocument = v11Snapshot();
    String legacy =
        "{\"runtimeStateHash\":\""
            + COMMITTED_HASH
            + "\",\"committedStateHash\":\""
            + NEXT_COMMITTED_HASH
            + "\",\"productCatalogJson\":\"{}\",\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
            + "\"companyLifecycleJson\":null}";
    String extended =
        "{\"runtimeStateHash\":\""
            + COMMITTED_HASH
            + "\",\"committedStateHash\":\""
            + NEXT_COMMITTED_HASH
            + "\",\"primaryInstrumentId\":\"equity:aaa\",\"bootstrapHash\":\""
            + BOOTSTRAP_HASH
            + "\",\"productCatalogJson\":\"{}\",\"productQuoteJson\":null,"
            + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
            + "\"companyDayJson\":\"{}\",\"companyLifecycleJson\":\"{}\","
            + "\"companyCatalogJson\":\"{}\",\"terminationEventsJson\":\"{}\","
            + "\"terminationStoreJson\":\"{}\"}";
    assertSnapshotRejected(
        snapshotDocument,
        legacy.replace(
            "\"companyLifecycleJson\":null",
            "\"companyLifecycleJson\":null," + "\"primaryInstrumentId\":null"),
        NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshotDocument,
        extended.replace(",\"terminationStoreJson\":\"{}\"", ""),
        NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshotDocument,
        extended.substring(0, extended.length() - 1) + ",\"unexpected\":null}",
        NEXT_COMMITTED_HASH);
    assertSnapshotRejected(
        snapshotDocument,
        extended.replace(
            "\"runtimeStateHash\":\"" + COMMITTED_HASH + "\"",
            "\"runtimeStateHash\":\""
                + COMMITTED_HASH
                + "\","
                + "\"runtimeStateHash\":\""
                + COMMITTED_HASH
                + "\""),
        NEXT_COMMITTED_HASH);
    assertSnapshotRejected(snapshotDocument, extended, WRONG_HASH);
  }

  @Test
  void errorContractAndTransportFailureNeverFabricateSuccess() throws Exception {
    TransportScript errorTransport = new TransportScript();
    errorTransport.bootstrapResponse = errorResponse();
    RuntimeException contractFailure =
        assertRejected(
            () ->
                callStatic(
                    clientClass,
                    "bootstrapHostRuntime",
                    new Class<?>[] {String.class, transportClass},
                    "{}",
                    proxy(errorTransport)));
    assertEquals("LiveRuntimeClientException", contractFailure.getClass().getSimpleName());
    assertEquals("SXB-LIVE-HOST-ERROR", call(contractFailure, "diagnosticCode"));
    assertEquals("ERROR", call(contractFailure, "severity"));
    assertEquals("RECOVERABLE", call(contractFailure, "recoverability"));
    assertEquals(false, call(contractFailure, "retryable"));
    assertEquals("sxb-op-host-contract", call(contractFailure, "operationId"));
    assertTrue((Boolean) call(contractFailure, "isRecoverableCommandFailure"));

    TransportScript failedTransport = new TransportScript();
    failedTransport.failBootstrap = true;
    RuntimeException transportFailure =
        assertRejected(
            () ->
                callStatic(
                    clientClass,
                    "bootstrapHostRuntime",
                    new Class<?>[] {String.class, transportClass},
                    "{}",
                    proxy(failedTransport)));
    assertEquals("LiveRuntimeClientException", transportFailure.getClass().getSimpleName());
    assertEquals("SXB-JAVA-LIVE-TRANSPORT", call(transportFailure, "diagnosticCode"));
    assertEquals("FATAL", call(transportFailure, "recoverability"));
  }

  private static RuntimeException assertRejected(ThrowingRunnable action) {
    return assertThrows(RuntimeException.class, action::run);
  }

  private static void assertViewRejected(String resultJson) throws Exception {
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse();
    transport.viewResponse = viewResponse(resultJson);
    Object client = initializeClient(transport);
    assertRejected(
        () ->
            call(
                client,
                "readCommittedHostView",
                new Class<?>[] {String.class},
                "{\"schemaVersion\":1,\"accountId\":\"acct-a\"}"));
  }

  private static void assertViewRejectedForAccount(String resultJson, String requestAccountId)
      throws Exception {
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse();
    transport.viewResponse = viewResponse(resultJson);
    Object client = initializeClient(transport);
    assertRejected(
        () ->
            call(
                client,
                "readCommittedHostView",
                new Class<?>[] {String.class},
                "{\"schemaVersion\":1,\"accountId\":\"" + requestAccountId + "\"}"));
  }

  private static void assertCompanyDayRejected(String response) throws Exception {
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse();
    transport.companyDayResponse = response;
    Object client = initializeClient(transport);
    assertRejected(
        () ->
            call(
                client,
                "observeCompanyDay",
                new Class<?>[] {String.class},
                "{\"expectedSequence\":0}"));
  }

  private static void assertSnapshotRejected(
      String snapshotDocument, String metadata, String observationHash) throws Exception {
    TransportScript transport = new TransportScript();
    transport.initializeResponse = initializedResponse(observationHash);
    transport.snapshotResponse = snapshotResponse(snapshotDocument, metadata, observationHash);
    Object client = initializeClient(transport);
    assertRejected(() -> call(client, "snapshot", new Class<?>[] {}));
  }

  private static Object bootstrapWith(String response) throws Exception {
    TransportScript transport = new TransportScript();
    transport.bootstrapResponse = response;
    return callStatic(
        clientClass,
        "bootstrapHostRuntime",
        new Class<?>[] {String.class, transportClass},
        "{}",
        proxy(transport));
  }

  private static Object initializeClient(TransportScript transport) throws Exception {
    return callStatic(
        clientClass,
        "initialize",
        new Class<?>[] {String.class, transportClass},
        "{}",
        proxy(transport));
  }

  private static Object proxy(TransportScript handler) {
    return Proxy.newProxyInstance(adapterLoader, new Class<?>[] {transportClass}, handler);
  }

  private static Object call(
      Object target, String name, Class<?>[] parameterTypes, Object... args) {
    try {
      Method method = target.getClass().getMethod(name, parameterTypes);
      return invokeReflective(method, target, args);
    } catch (NoSuchMethodException failure) {
      throw new AssertionError(failure);
    }
  }

  private static Object call(Object target, String name) {
    return call(target, name, new Class<?>[0]);
  }

  private static Object callStatic(
      Class<?> owner, String name, Class<?>[] parameterTypes, Object... args) {
    try {
      Method method = owner.getDeclaredMethod(name, parameterTypes);
      method.setAccessible(true);
      return invokeReflective(method, null, args);
    } catch (NoSuchMethodException failure) {
      throw new AssertionError(failure);
    }
  }

  private static Object invokeReflective(Method method, Object target, Object... args) {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException failure) {
      Throwable cause = failure.getCause();
      if (cause instanceof RuntimeException) {
        throw (RuntimeException) cause;
      }
      if (cause instanceof Error) {
        throw (Error) cause;
      }
      throw new AssertionError(cause);
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError(failure);
    }
  }

  private static URLClassLoader openAdapterLoader(Path output) throws IOException {
    List<URL> urls = new ArrayList<URL>();
    urls.add(output.toUri().toURL());
    String apiJar = System.getenv("STARSECTOR_API_JAR");
    if (apiJar != null && Files.isRegularFile(Paths.get(apiJar))) {
      Path parent = Paths.get(apiJar).getParent();
      if (parent != null) {
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(parent, "*.jar")) {
          for (Path jar : jars) {
            urls.add(jar.toUri().toURL());
          }
        }
      }
    }
    return new URLClassLoader(
        urls.toArray(new URL[urls.size()]),
        LiveRuntimeHostAbi114To116ContractTest.class.getClassLoader());
  }

  private static String bootstrapResponse() {
    return envelope(
        "BOOTSTRAPPED",
        41L,
        0L,
        1L,
        5L,
        7L,
        COMMITTED_HASH,
        "{\"bootstrapVersion\":1,\"primaryInstrumentId\":\"equity:aaa\","
            + "\"marketCount\":1,\"accountCount\":1,\"configurationHash\":\""
            + RUNTIME_HASH
            + "\",\"compositionHash\":\""
            + RUNTIME_HASH
            + "\",\"bootstrapHash\":\""
            + BOOTSTRAP_HASH
            + "\"}",
        null);
  }

  private static String initializedResponse() {
    return initializedResponse(COMMITTED_HASH);
  }

  private static String initializedResponse(String stateHash) {
    return envelope("INITIALIZED", 41L, 0L, 1L, 5L, 7L, stateHash, null, null);
  }

  private static String restoredResponse(String stateHash) {
    return envelope("RESTORED", 41L, 0L, 1L, 5L, 7L, stateHash, null, null);
  }

  private static String viewResponse(String resultJson) {
    return envelope("COMMITTED_HOST_VIEW", 41L, 0L, 1L, 5L, 7L, COMMITTED_HASH, resultJson, null);
  }

  private static String validViewResult() {
    return "{\"schemaVersion\":1,\"observation\":{\"sequence\":0,\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + COMMITTED_HASH
        + "\",\"runtimeStateHash\":\""
        + RUNTIME_HASH
        + "\"},\"market\":"
        + validMarketJson()
        + ",\"account\":"
        + validAccountJson()
        + ",\"orders\":{\"accountId\":\"acct-a\",\"instrumentId\":null,"
        + "\"orderId\":null,\"scope\":\"ALL\",\"orders\":[]},\"risk\":"
        + validRiskJson()
        + ",\"sideDomains\":"
        + unboundSideDomainsJson()
        + "}";
  }

  private static String validMarketJson() {
    String quote =
        "{\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
            + "\"instrumentId\":\"equity:aaa\",\"tick\":5,\"dayId\":1,"
            + "\"generationId\":\""
            + GENERATION
            + "\",\"cleanMarkRaw\":100000,\"bidRaw\":99000,\"askRaw\":101000,"
            + "\"spreadBps\":10000,\"effectiveSpreadBps\":10000,\"lotSizeUnits\":1,"
            + "\"baseVolumeAtOpenUnits\":1000,\"tickBudgetUnits\":100,"
            + "\"dailyPlayerBudgetUnits\":100,\"dailyPlayerConsumedUnits\":0,"
            + "\"permanentImpact\":0,\"temporaryImpactCapBps\":10000,"
            + "\"permanentImpactCapBps\":10000,\"inventoryPressureBps\":0,"
            + "\"inventoryPressureCapBps\":10000,\"impactStateVersion\":1,"
            + "\"impactStateHash\":\""
            + RUNTIME_HASH
            + "\",\"liquidityPolicyVersion\":1,\"liquidityPolicyHash\":\""
            + RUNTIME_HASH
            + "\",\"marketBaseSnapshotHash\":\""
            + RUNTIME_HASH
            + "\",\"participantOpenInputId\":\"open-input\","
            + "\"participantOpenInputHash\":\""
            + RUNTIME_HASH
            + "\",\"participantLiquidityInputId\":\"liquidity-input\","
            + "\"participantLiquidityInputHash\":\""
            + RUNTIME_HASH
            + "\",\"stateVersion\":1,\"snapshotHash\":\""
            + RUNTIME_HASH
            + "\"}";
    return "{\"primaryInstrumentId\":\"equity:aaa\",\"dayId\":1,\"tick\":5,"
        + "\"ledgerTick\":7,\"quotes\":["
        + quote
        + "],\"tickConsumed\":{\"equity:aaa\":0},\"dayConsumed\":{\"equity:aaa\":0}}";
  }

  private static String validAccountJson() {
    return "{\"accountId\":\"acct-a\",\"cash\":{\"freeMinorUnits\":0,"
        + "\"reservedOrderMinorUnits\":0,\"restrictedShortMinorUnits\":0,"
        + "\"settlementHoldbackMinorUnits\":0,\"payableReserveMinorUnits\":0,"
        + "\"totalMinorUnits\":0,\"ledgerVersion\":0,\"ledgerHash\":\""
        + COMMITTED_HASH
        + "\"},\"positions\":[],\"openReservations\":[],\"recentFills\":[],"
        + "\"recentLedgerEvents\":[],\"realizedPnl\":{\"available\":false,"
        + "\"valueMinorUnits\":null,\"source\":\"TEST\","
        + "\"unavailableReason\":\"UNAVAILABLE\"},\"unrealizedPnlSummary\":"
        + "{\"positions\":[],\"totalUnrealizedPnlMinorUnits\":null,"
        + "\"totalCostBasisMinorUnits\":null,\"direction\":\"UNAVAILABLE\","
        + "\"complete\":false,\"returnPercentText\":\"-\"},"
        + "\"lifecycleTerminalStatuses\":[],\"evidence\":{"
        + "\"source\":\"COMMITTED_LIVE_RUNTIME_STATE_HASH\",\"snapshotStateHash\":\""
        + COMMITTED_HASH
        + "\"}}";
  }

  private static String validRiskJson() {
    return "{\"available\":false,\"view\":{\"evaluationStatus\":\"UNAVAILABLE\","
        + "\"riskStatus\":null,\"reasonCode\":\"MISSING_MARK\","
        + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\",\"riskPolicyHash\":\""
        + RUNTIME_HASH
        + "\",\"snapshot\":null,\"riskAccountProjection\":{"
        + "\"riskPositionOrder\":[],\"borrow\":{\"pools\":[],\"contracts\":[],"
        + "\"recalledContractCount\":0,\"buyInRequiredContractCount\":0,"
        + "\"borrowDataUnavailable\":false},\"activeRiskOrderCount\":0},"
        + "\"circuitBreakers\":[]}}";
  }

  private static String unboundSideDomainsJson() {
    String unbound =
        "{\"status\":\"UNBOUND\",\"stateHash\":null,\"snapshotJson\":null,"
            + "\"itemCount\":null,\"reasonCode\":\"OPTIONAL_SIDE_DOMAIN_NOT_BOUND\"}";
    return "{\"productCatalog\":"
        + unbound
        + ",\"productQuotes\":"
        + unbound
        + ",\"fundRuntime\":"
        + unbound
        + ",\"dividendRuntime\":"
        + unbound
        + ",\"campaignStartConfiguration\":"
        + unbound
        + ",\"companyLifecycle\":"
        + unbound
        + ",\"companyDay\":"
        + unbound
        + ",\"industryDisruption\":"
        + unbound
        + ",\"terminationEvents\":"
        + unbound
        + ",\"terminationStore\":"
        + unbound
        + "}";
  }

  private static String companyDayResponse(
      String status,
      String reasonCode,
      String lifecycleStatus,
      String lifecycleReasonCode,
      String shutdownBaseline,
      String eventKeys,
      long sequence,
      String stateHash,
      long shutdownLastGameDay,
      long shutdownFacilityCount) {
    String result =
        "{\"status\":\""
            + status
            + "\",\"reasonCode\":"
            + reasonCode
            + ",\"lifecycleStatus\":"
            + (lifecycleStatus.equals("null") ? "null" : "\"" + lifecycleStatus + "\"")
            + ",\"lifecycleReasonCode\":"
            + lifecycleReasonCode
            + ",\"shutdownBaseline\":\""
            + shutdownBaseline
            + "\",\"eventKeys\":"
            + eventKeys
            + ",\"snapshotJson\":\"{}\",\"snapshotStateHash\":\""
            + SNAPSHOT_HASH
            + "\",\"lifecycleSnapshotJson\":\"{}\",\"lifecycleStateHash\":\""
            + LIFECYCLE_HASH
            + "\",\"shutdownBaselineJson\":\"{}\",\"shutdownBaselineStateHash\":\""
            + SHUTDOWN_HASH
            + "\",\"shutdownLastGameDay\":"
            + shutdownLastGameDay
            + ",\"shutdownFacilityCount\":"
            + shutdownFacilityCount
            + "}";
    return envelope("COMPANY_DAY_RESULT", 41L, sequence, 1L, 5L, 7L, stateHash, result, null);
  }

  private static String snapshotResponse(
      String snapshotDocument, String metadata, String observationHash) {
    return envelope(
        "SNAPSHOT", 41L, 0L, 1L, 5L, 7L, observationHash, metadata, escapeJson(snapshotDocument));
  }

  private static String errorResponse() {
    return "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-HOST-ERROR\","
        + "\"diagnostic\":\"host rejected\",\"handleId\":null,\"sequence\":null,"
        + "\"generation\":null,\"dayId\":null,\"tick\":null,\"ledgerTick\":null,"
        + "\"stateHash\":null,\"result\":null,\"snapshotJson\":null,"
        + "\"severity\":\"ERROR\",\"recoverability\":\"RECOVERABLE\","
        + "\"retryable\":false,\"playerMessageKey\":\"sxb.error.ui.read_failed\","
        + "\"operationId\":\"sxb-op-host-contract\","
        + "\"domainReasonCode\":\"INSUFFICIENT_MARGIN\"}";
  }

  private static String envelope(
      String status,
      Long handleId,
      long sequence,
      long dayId,
      long tick,
      long ledgerTick,
      String stateHash,
      String result,
      String snapshotJson) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":"
        + handleId
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION
        + "\",\"dayId\":"
        + dayId
        + ",\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + ledgerTick
        + ",\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + (result == null ? "null" : result)
        + ",\"snapshotJson\":"
        + (snapshotJson == null ? "null" : "\"" + snapshotJson + "\"")
        + "}";
  }

  private static String v11Snapshot() {
    return "{"
        + "\"schema_version\":1,"
        + "\"canonical_encoding_version\":11,"
        + "\"generation_id\":\""
        + GENERATION
        + "\","
        + "\"day_id\":1,"
        + "\"tick\":5,"
        + "\"ticks_per_day\":10,"
        + "\"max_active_orders\":16,"
        + "\"reservation_policy\":{\"policy_id\":\"cash-standard\","
        + "\"price_buffer_bps\":0,\"impact_buffer_bps\":0,\"fee_rate_bps\":0,"
        + "\"minimum_fee\":0,\"policy_hash\":\""
        + RUNTIME_HASH
        + "\"},"
        + "\"quotes\":[],"
        + "\"account_ids\":[\"acct-a\"],"
        + "\"ledger\":{},"
        + "\"positions\":{},"
        + "\"orders\":{},"
        + "\"commodity_contract_policy\":{\"policy_id\":\"commodity-contract-v1\","
        + "\"cycle_game_days\":30,\"settlement_window_game_days\":2,"
        + "\"multiplier_units\":100,\"margin_policy_id\":\"commodity-margin-v1\","
        + "\"policy_hash\":\""
        + RUNTIME_HASH
        + "\"},"
        + "\"commodity_margin_policy\":{\"policy_id\":\"commodity-margin-v1\","
        + "\"initial_margin_ppm\":1000000,\"maintenance_margin_ppm\":1000000,"
        + "\"policy_hash\":\""
        + RUNTIME_HASH
        + "\"},"
        + "\"commodity_contract_book\":{\"schema_version\":1,"
        + "\"canonical_encoding_version\":1,\"positions\":[],\"intents\":[],"
        + "\"receipts\":[],\"marks\":[],\"expiries\":[],\"next_open_sequence\":1,"
        + "\"current_game_day\":1,\"state_hash\":\""
        + RUNTIME_HASH
        + "\"},"
        + "\"commodity_contract_book_state_hash\":\""
        + RUNTIME_HASH
        + "\","
        + "\"official_close_history\":{\"schemaVersion\":1,"
        + "\"policyId\":\"sxb-official-close-tick-median-v1\",\"policyVersion\":1,"
        + "\"observations\":[],\"snapshots\":[],\"stateHash\":\""
        + RUNTIME_HASH
        + "\"},"
        + "\"tick_consumed\":[],"
        + "\"day_consumed\":[],"
        + "\"tick_receipts\":[],"
        + "\"state_hash\":\""
        + COMMITTED_HASH
        + "\"}";
  }

  private static String marketOwnerExecutionSnapshot() {
    return "{"
        + "\"schema_version\":1,"
        + "\"canonical_encoding_version\":1,"
        + "\"generation_id\":\""
        + GENERATION
        + "\","
        + "\"max_active_orders\":16,"
        + "\"reservation_policy\":{\"policy_id\":\"cash-standard\","
        + "\"price_buffer_bps\":0,\"impact_buffer_bps\":0,\"fee_rate_bps\":0,"
        + "\"minimum_fee\":0,\"policy_hash\":\""
        + RUNTIME_HASH
        + "\"},"
        + "\"account_ids\":[\"acct-a\"],"
        + "\"ledger\":{},"
        + "\"positions\":{},"
        + "\"orders\":{},"
        + "\"state_hash\":\""
        + RUNTIME_HASH
        + "\"}";
  }

  private static String marketStateDocument(long dayId, long ledgerTick) {
    String clock =
        "{\"generationId\":\"" + GENERATION + "\",\"dayId\":" + dayId + ",\"localTick\":5}";
    return "{\"codecVersion\":1,\"clockJson\":\""
        + escapeJson(clock)
        + "\",\"impactPolicyJson\":\"{\\\"policyVersion\\\":1}\",\"ledgerTick\":"
        + ledgerTick
        + ",\"receipts\":[],\"officialCloseHistoryJson\":\"{\\\"schemaVersion\\\":1}\","
        + "\"stateHash\":\""
        + MARKET_HASH
        + "\"}";
  }

  private static String marketOwnerMetadata(String marketDocument) {
    return "{\"runtimeStateHash\":\""
        + RUNTIME_HASH
        + "\",\"marketStateHash\":\""
        + MARKET_HASH
        + "\",\"marketStateJson\":\""
        + escapeJson(marketDocument)
        + "\",\"committedStateHash\":\""
        + NEXT_COMMITTED_HASH
        + "\",\"primaryInstrumentId\":\"equity:aaa\",\"bootstrapHash\":\""
        + BOOTSTRAP_HASH
        + "\",\"productCatalogJson\":\"{}\",\"productQuoteJson\":null,"
        + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
        + "\"companyDayJson\":null,\"companyLifecycleJson\":null,"
        + "\"companyCatalogJson\":null,\"terminationEventsJson\":null,"
        + "\"terminationStoreJson\":null}";
  }

  private static String marketAdvanceResult(String status, String requestId, boolean closed) {
    return "{\"status\":\""
        + status
        + "\",\"requestId\":\""
        + requestId
        + "\",\"from\":{\"dayId\":1,\"localTick\":5,\"ledgerTick\":7,"
        + "\"closed\":false},\"to\":{\"dayId\":1,\"localTick\":6,\"ledgerTick\":8,"
        + "\"closed\":"
        + closed
        + "},\"ticks\":[{\"dayId\":1,\"localTick\":5,\"ledgerTick\":7,"
        + "\"fillIds\":[],\"expiredOrderIds\":[]}],\"closedDays\":[],"
        + "\"openedDays\":[],\"companyDays\":[],"
        + "\"fundService\":{\"beforeTick\":null,\"beforeDay\":null,"
        + "\"afterTick\":null,\"afterDay\":null},"
        + "\"dividendService\":{\"beforeDay\":null,\"afterDay\":null}}";
  }

  private static String rejectedMarketAdvanceEnvelope(
      long sequence,
      long dayId,
      long tick,
      long ledgerTick,
      String stateHash,
      String result,
      String diagnosticCode) {
    return "{\"status\":\"REJECTED\",\"diagnosticCode\":\""
        + diagnosticCode
        + "\",\"diagnostic\":null,\"handleId\":41,\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION
        + "\",\"dayId\":"
        + dayId
        + ",\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + ledgerTick
        + ",\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }

  private static String escapeJson(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  private static final class TransportScript implements InvocationHandler {
    private String initializeResponse;
    private String bootstrapResponse;
    private String viewResponse;
    private String companyDayResponse;
    private String advanceResponse;
    private String snapshotResponse;
    private String restoreResponse;
    private boolean failBootstrap;
    private String bootstrapRequest;
    private String viewRequest;
    private String companyDayRequest;
    private String advanceRequest;
    private String restoreRequest;

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "HostContractTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == args[0]);
      }
      if ("initialize".equals(name)) {
        return required(initializeResponse, name);
      }
      if ("bootstrapHostRuntime".equals(name)) {
        bootstrapRequest = (String) args[0];
        if (failBootstrap) {
          throw new IllegalStateException("transport failed");
        }
        return required(bootstrapResponse, name);
      }
      if ("readCommittedHostView".equals(name)) {
        viewRequest = (String) args[1];
        return required(viewResponse, name);
      }
      if ("observeCompanyDay".equals(name)) {
        companyDayRequest = (String) args[1];
        return required(companyDayResponse, name);
      }
      if ("advanceMarketSession".equals(name)) {
        advanceRequest = (String) args[1];
        return required(advanceResponse, name);
      }
      if ("snapshot".equals(name)) {
        return required(snapshotResponse, name);
      }
      if ("restore".equals(name)) {
        restoreRequest = (String) args[0];
        return required(restoreResponse, name);
      }
      throw new UnsupportedOperationException(name + " is not configured");
    }

    private static String required(String response, String operation) {
      if (response == null) {
        throw new UnsupportedOperationException(operation + " is not configured");
      }
      return response;
    }
  }
}
