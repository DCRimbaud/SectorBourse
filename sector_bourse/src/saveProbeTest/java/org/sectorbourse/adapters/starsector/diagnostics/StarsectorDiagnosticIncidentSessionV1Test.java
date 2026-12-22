/*
 * 测试职责：验证 common 路径解析、诊断 ABI 严格响应投影、重复 incident 结果、显式刷盘与关闭防复活。
 * 边界：使用注入的内存传输与纯字符串，不加载 DLL、不访问游戏 global、正式存档或真实磁盘。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;

class StarsectorDiagnosticIncidentSessionV1Test {
  @Test
  void commonPathResolutionMirrorsVerifiedSavesPropertyAndCommonSubdirectory() {
    String root = StarsectorCommonDiagnosticsDirectoryV1.incidentsRootForSavesPath("../saves");
    assertTrue(Paths.get(root).isAbsolute());
    assertTrue(
        Paths.get(root).endsWith(Paths.get("common", "sector_bourse", "diagnostics", "incidents")));
  }

  @Test
  void strictSessionParsesCaptureFlushAndRejectsLateCallsAfterClose() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse =
        address(
            "OPENED",
            9L,
            openResult("session-a", "C:\\saves\\common\\sector_bourse\\diagnostics\\incidents"));
    transport.captureResponses.add(
        address(
            "CAPTURED", 9L, captureResult("sxb-incident-v1-" + repeat('a', 64), 3L, 100L, 250L)));
    transport.flushResponse = address("FLUSHED", 9L, flushResult());
    transport.closeResponse = address("CLOSED", 9L, null);

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-a",
            "C:\\saves\\common\\sector_bourse\\diagnostics\\incidents",
            "0.98a-RC8",
            "zh-CN",
            "0.9.12-preview",
            true,
            transport);

    assertTrue(session.isOpen());
    assertEquals(9L, session.handleId());
    assertEquals(1, transport.openCalls);

    Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captured =
        session.capture(request("repeat"));
    assertTrue(captured.isPresent());
    assertEquals("sxb-incident-v1-" + repeat('a', 64), captured.get().incidentId());
    assertEquals(3L, captured.get().occurrenceCount());
    assertEquals(100L, captured.get().firstSeenUnixMillis());
    assertEquals(250L, captured.get().lastSeenUnixMillis());
    assertTrue(captured.get().flightSnapshotPersisted());
    assertEquals(1, transport.captureCalls);

    Optional<StarsectorDiagnosticIncidentSessionV1.FlushResultV1> flushed = session.flush();
    assertTrue(flushed.isPresent());
    assertTrue(flushed.get().storeHealthy());
    assertEquals(3L, flushed.get().storeRecords());
    assertTrue(flushed.get().flightSnapshotPersisted());
    assertEquals(Optional.of("00"), flushed.get().flightSnapshotHex());

    session.close();
    assertFalse(session.isOpen());
    assertEquals(0L, session.handleId());
    assertFalse(session.capture(request("late")).isPresent());
    assertFalse(session.flush().isPresent());
    assertEquals(1, transport.captureCalls);
    assertEquals(1, transport.closeCalls);
  }

  @Test
  void strictSessionRejectsUnknownOrMalformedFieldsWithoutPartialResult() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse = address("OPENED", 9L, openResult("session-b", "C:\\diag"));
    Map<String, Object> invalidResult =
        captureResult("sxb-incident-v1-" + repeat('b', 64), 1L, 1L, 2L);
    invalidResult.put("extra", Boolean.TRUE);
    transport.captureResponses.add(address("CAPTURED", 9L, invalidResult));

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-b", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

    assertFalse(session.capture(request("bad-shape")).isPresent());
    assertNotEquals("", session.lastErrorCode());
    assertTrue(session.isOpen());
    transport.closeResponse = address("CLOSED", 9L, null);
    session.close();
  }

  @Test
  void rejectedOpenResponseOrIdentityAlwaysAttemptsToCloseNativeHandle() {
    for (int variant = 0; variant < 2; variant++) {
      ScriptedTransport transport = new ScriptedTransport();
      Map<String, Object> result = openResult("session-open", "C:\\diag");
      if (variant == 0) {
        result.remove("flightCapacity");
      } else {
        result.put("sessionId", "different-session");
      }
      transport.openResponse = address("OPENED", 13L, result);
      transport.closeResponse = address("CLOSED", 13L, null);

      StarsectorDiagnosticIncidentSessionV1 session =
          StarsectorDiagnosticIncidentSessionV1.open(
              "session-open", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

      assertFalse(session.isOpen());
      assertEquals(0L, session.handleId());
      assertEquals("SXB-DIAG-RESPONSE", session.lastErrorCode());
      assertEquals(1, transport.closeCalls);
      assertEquals(13L, transport.lastCloseHandle);
      session.close();
      assertEquals(1, transport.closeCalls);
    }
  }

  @Test
  void rejectedOpenCleanupFailureRetainsPendingHandleForOwnerRetry() {
    ScriptedTransport transport = new ScriptedTransport();
    Map<String, Object> result = openResult("session-open", "C:\\diag");
    result.remove("flightCapacity");
    transport.openResponse = address("OPENED", 14L, result);
    transport.closeFailuresBeforeResponse = 1;
    transport.closeResponse = address("CLOSED", 14L, null);

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-open", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

    assertFalse(session.isOpen());
    assertEquals(1, transport.closeCalls);
    session.close();
    assertEquals(2, transport.closeCalls);
    assertEquals(14L, transport.lastCloseHandle);
    session.close();
    assertEquals(2, transport.closeCalls);
  }

  @Test
  void closeTransportFailureKeepsPendingHandleRetryAndRejectsBusinessCalls() throws Exception {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse = address("OPENED", 9L, openResult("session-a", "C:\\diag"));
    transport.closeResponse = address("CLOSED", 9L, null);
    transport.closeFailuresBeforeResponse = 1;

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-a", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

    session.close();
    assertFalse(session.isOpen());
    assertEquals(0L, session.handleId());
    assertEquals("SXB-DIAG-TRANSPORT", session.lastErrorCode());
    assertEquals(1, transport.closeCalls);
    assertFalse(session.capture(request("after-close")).isPresent());
    assertFalse(session.flush().isPresent());
    assertEquals(0, transport.captureCalls);
    assertEquals(0, transport.flushCalls);

    AtomicReference<Throwable> otherThreadFailure = new AtomicReference<Throwable>();
    Thread contender =
        new Thread(
            () -> {
              try {
                session.close();
              } catch (Throwable failure) {
                otherThreadFailure.set(failure);
              }
            });
    contender.start();
    contender.join();
    assertTrue(otherThreadFailure.get() instanceof IllegalStateException);
    assertEquals(1, transport.closeCalls);

    session.close();
    assertEquals(2, transport.closeCalls);
    assertEquals(9L, transport.lastCloseHandle);
    session.close();
    assertEquals(2, transport.closeCalls);
  }

  @Test
  void closeFlushErrorIsDiagnosticAndNativeHandleIsAlreadyReleased() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse = address("OPENED", 9L, openResult("session-a", "C:\\diag"));
    transport.closeResponse = errorEnvelope("SXB-DIAG-FLIGHT-FILE", 9L);

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-a", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

    session.close();
    assertEquals(1, transport.closeCalls);
    assertEquals("SXB-DIAG-FLIGHT-FILE", session.lastErrorCode());
    session.close();
    assertEquals(1, transport.closeCalls);
  }

  @Test
  void flushResultRequiresExactPersistedSnapshotOrSnapshotErrorShape() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse = address("OPENED", 9L, openResult("session-a", "C:\\diag"));
    Map<String, Object> missingHex = flushResult();
    missingHex.put("flightSnapshotHex", null);
    Map<String, Object> neitherSnapshotNorError = flushResult();
    neitherSnapshotNorError.put("flightSnapshot", null);
    neitherSnapshotNorError.put("flightSnapshotHex", null);
    Map<String, Object> snapshotFailure = flushResult();
    snapshotFailure.put("flightSnapshot", null);
    snapshotFailure.put("flightSnapshotHex", null);
    snapshotFailure.put("snapshotErrorCode", "SXB-DIAG-FLIGHT-FILE");
    transport.flushResponses.add(address("FLUSHED", 9L, missingHex));
    transport.flushResponses.add(address("FLUSHED", 9L, neitherSnapshotNorError));
    transport.flushResponses.add(address("FLUSHED", 9L, snapshotFailure));
    transport.closeResponse = address("CLOSED", 9L, null);

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-a", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

    assertFalse(session.flush().isPresent());
    assertNotEquals("", session.lastErrorCode());
    assertTrue(session.isOpen());
    assertFalse(session.flush().isPresent());
    assertNotEquals("", session.lastErrorCode());
    assertTrue(session.isOpen());
    Optional<StarsectorDiagnosticIncidentSessionV1.FlushResultV1> failedSnapshot = session.flush();
    assertTrue(failedSnapshot.isPresent());
    assertFalse(failedSnapshot.get().flightSnapshotPersisted());
    assertFalse(failedSnapshot.get().flightSnapshotHex().isPresent());
    assertEquals("SXB-DIAG-FLIGHT-FILE", failedSnapshot.get().snapshotErrorCode().orElse(""));
    assertEquals(3, transport.flushCalls);
    session.close();
  }

  @Test
  void campaignOwnerHandsPendingNativeCloseBackToHostForRetry() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse = address("OPENED", 9L, openResult("session-cleanup", "C:\\diag"));
    transport.closeResponse = address("CLOSED", 9L, null);
    transport.closeFailuresBeforeResponse = 1;
    StarsectorDiagnosticIncidentSessionV1 nativeSession =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-cleanup",
            "C:\\diag",
            "0.98a-RC8",
            "zh-CN",
            "0.9.12-preview",
            false,
            transport);
    StarsectorCampaignDiagnosticsV1 diagnostics =
        new StarsectorCampaignDiagnosticsV1("session-cleanup", true, true, nativeSession);

    StarsectorDiagnosticIncidentSessionV1 pending = diagnostics.closeAndGetPendingCleanup();

    assertTrue(diagnostics.isClosed());
    assertEquals(nativeSession, pending);
    assertTrue(pending.hasPendingClose());
    assertFalse(pending.capture(request("after-host-close")).isPresent());
    assertFalse(pending.flush().isPresent());
    assertEquals(1, transport.closeCalls);
    pending.close();
    assertFalse(pending.hasPendingClose());
    assertEquals(2, transport.closeCalls);
    assertNull(diagnostics.closeAndGetPendingCleanup());
  }

  private static StarsectorDiagnosticIncidentSessionV1.CaptureRequestV1 request(String key) {
    return new StarsectorDiagnosticIncidentSessionV1.CaptureRequestV1(
        "host.log:" + key,
        "JNI_BOUNDARY",
        "host.log",
        "SXB-HOST-LOG-FAILED",
        "SXB-HOST-LOG-FAILED",
        "sxb.error.ui.read_failed",
        "ERROR",
        "RECOVERABLE",
        "UNCHANGED",
        false,
        false,
        true,
        "host log failure",
        null,
        1);
  }

  private static Map<String, Object> openResult(String sessionId, String rootPath) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("sessionId", sessionId);
    result.put("rootPath", rootPath);
    result.put("storeMaxFiles", 32L);
    result.put("storeMaxBytes", 16_777_216L);
    result.put("flightCapacity", 512L);
    result.put("actionRingCapacity", 256L);
    return result;
  }

  private static Map<String, Object> captureResult(
      String incidentId, long occurrences, long first, long last) {
    Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
    snapshot.put("capacity", 512L);
    snapshot.put("retainedCount", 2L);
    snapshot.put("acceptedCount", "3");
    snapshot.put("droppedCount", "0");
    snapshot.put("encodedBytes", 250L);
    snapshot.put("sha256", repeat('c', 64));
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("incidentId", incidentId);
    result.put("occurrenceCount", occurrences);
    result.put("firstSeenUnixMillis", first);
    result.put("lastSeenUnixMillis", last);
    result.put("storeSequence", 4L);
    result.put("evictedSequences", Arrays.asList(1L));
    result.put("storeRecords", 3L);
    result.put("flightAcceptedCount", "5");
    result.put("flightDroppedCount", "0");
    result.put("flightRetainedCount", 5L);
    result.put("flightAnomalies", 0L);
    result.put("flightSnapshot", snapshot);
    result.put("snapshotErrorCode", null);
    return result;
  }

  private static Map<String, Object> flushResult() {
    Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
    snapshot.put("capacity", 512L);
    snapshot.put("retainedCount", 2L);
    snapshot.put("acceptedCount", "3");
    snapshot.put("droppedCount", "0");
    snapshot.put("encodedBytes", 1L);
    snapshot.put("sha256", repeat('d', 64));
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("storeHealthy", Boolean.TRUE);
    result.put("storeErrorCode", null);
    result.put("storeRecords", 3L);
    result.put("recoveryRequired", Boolean.FALSE);
    result.put("flightSnapshot", snapshot);
    result.put("flightSnapshotHex", "00");
    result.put("snapshotErrorCode", null);
    return result;
  }

  private static String address(String status, long handleId, Map<String, Object> result) {
    Map<String, Object> envelope = new LinkedHashMap<String, Object>();
    envelope.put("status", status);
    envelope.put("diagnosticCode", null);
    envelope.put("diagnostic", null);
    envelope.put("handleId", handleId);
    envelope.put("result", result);
    return LiveRuntimeJsonWriteV1.write(envelope);
  }

  private static String errorEnvelope(String code, long handleId) {
    Map<String, Object> envelope = new LinkedHashMap<String, Object>();
    envelope.put("status", "ERROR");
    envelope.put("diagnosticCode", code);
    envelope.put("diagnostic", "diagnostic failure");
    envelope.put("handleId", Long.valueOf(handleId));
    envelope.put("result", null);
    return LiveRuntimeJsonWriteV1.write(envelope);
  }

  private static String repeat(char value, int count) {
    char[] chars = new char[count];
    Arrays.fill(chars, value);
    return new String(chars);
  }

  private static final class ScriptedTransport
      implements StarsectorDiagnosticIncidentSessionV1.Transport {
    String openResponse;
    final List<String> captureResponses = new ArrayList<String>();
    String flushResponse;
    final List<String> flushResponses = new ArrayList<String>();
    String closeResponse;
    int openCalls;
    int captureCalls;
    int flushCalls;
    int closeCalls;
    int closeFailuresBeforeResponse;
    long lastCloseHandle;

    @Override
    public String open(String requestJson) {
      openCalls++;
      return openResponse;
    }

    @Override
    public String capture(long handleId, String requestJson) {
      captureCalls++;
      return captureResponses.remove(0);
    }

    @Override
    public String flush(long handleId, String requestJson) {
      flushCalls++;
      return flushResponses.isEmpty() ? flushResponse : flushResponses.remove(0);
    }

    @Override
    public String close(long handleId, String requestJson) {
      closeCalls++;
      lastCloseHandle = handleId;
      if (closeFailuresBeforeResponse > 0) {
        closeFailuresBeforeResponse--;
        throw new IllegalStateException("simulated JNI close failure");
      }
      return closeResponse;
    }
  }
}
