/*
 * 测试职责：验证 common 路径、诊断 ABI144-147 typed 投影、显式刷盘与关闭防复活。
 * 边界：使用注入的 typed 内存传输，不加载 DLL、不访问游戏 global、正式存档或真实磁盘。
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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDiagnosticsDiagnosticFlightSnapshotViewV1T;
import sxb.protocol.SxbOp144OpenDiagnosticSessionRequestV1T;
import sxb.protocol.SxbOp144OpenDiagnosticSessionResultV1T;
import sxb.protocol.SxbOp145CaptureDiagnosticIncidentRequestV1T;
import sxb.protocol.SxbOp145CaptureDiagnosticIncidentResultV1T;
import sxb.protocol.SxbOp146FlushDiagnosticSessionRequestV1T;
import sxb.protocol.SxbOp146FlushDiagnosticSessionResultV1T;
import sxb.protocol.SxbOp147CloseDiagnosticSessionRequestV1T;
import sxb.protocol.SxbOp147CloseDiagnosticSessionResultV1T;

class StarsectorDiagnosticIncidentSessionV1Test {
  @Test
  void commonPathResolutionMirrorsVerifiedSavesPropertyAndCommonSubdirectory() {
    String root = StarsectorCommonDiagnosticsDirectoryV1.incidentsRootForSavesPath("../saves");
    assertTrue(Paths.get(root).isAbsolute());
    assertTrue(
        Paths.get(root).endsWith(Paths.get("common", "sector_bourse", "diagnostics", "incidents")));
  }

  @Test
  void strictSessionMapsCaptureFlushAndRejectsLateCallsAfterClose() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse =
        address(
            LiveOperation.OPEN_DIAGNOSTIC_SESSION,
            LiveStatus.OPENED,
            9L,
            openResult("session-a", "C:\\saves\\common\\sector_bourse\\diagnostics\\incidents"));
    transport.captureResponses.add(
        address(
            LiveOperation.CAPTURE_DIAGNOSTIC_INCIDENT,
            LiveStatus.CAPTURED,
            9L,
            captureResult("sxb-incident-v1-" + repeat('a', 64), 3L, 100L, 250L)));
    transport.flushResponse =
        address(
            LiveOperation.FLUSH_DIAGNOSTIC_SESSION,
            LiveStatus.FLUSHED,
            9L,
            flushResult(snapshot(), new int[] {0}, null));
    transport.closeResponse =
        address(
            LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
            LiveStatus.CLOSED,
            9L,
            new SxbOp147CloseDiagnosticSessionResultV1T());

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
  void strictSessionRejectsBrokenTypedCaptureShapeWithoutPartialResult() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse =
        address(
            LiveOperation.OPEN_DIAGNOSTIC_SESSION,
            LiveStatus.OPENED,
            9L,
            openResult("session-b", "C:\\diag"));
    SxbOp145CaptureDiagnosticIncidentResultV1T invalid =
        captureResult("sxb-incident-v1-" + repeat('b', 64), 1L, 1L, 2L);
    invalid.setFlightSnapshot(null);
    invalid.setSnapshotErrorCode(null);
    transport.captureResponses.add(
        address(LiveOperation.CAPTURE_DIAGNOSTIC_INCIDENT, LiveStatus.CAPTURED, 9L, invalid));

    StarsectorDiagnosticIncidentSessionV1 session =
        StarsectorDiagnosticIncidentSessionV1.open(
            "session-b", "C:\\diag", "0.98a-RC8", "zh-CN", "0.9.12-preview", false, transport);

    assertFalse(session.capture(request("bad-shape")).isPresent());
    assertNotEquals("", session.lastErrorCode());
    assertTrue(session.isOpen());
    transport.closeResponse =
        address(
            LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
            LiveStatus.CLOSED,
            9L,
            new SxbOp147CloseDiagnosticSessionResultV1T());
    session.close();
  }

  @Test
  void rejectedOpenResponseOrIdentityAlwaysAttemptsToCloseNativeHandle() {
    for (int variant = 0; variant < 2; variant++) {
      ScriptedTransport transport = new ScriptedTransport();
      SxbOp144OpenDiagnosticSessionResultV1T result = openResult("session-open", "C:\\diag");
      if (variant == 0) {
        result.setFlightCapacity(0L);
      } else {
        result.setSessionId("different-session");
      }
      transport.openResponse =
          address(LiveOperation.OPEN_DIAGNOSTIC_SESSION, LiveStatus.OPENED, 13L, result);
      transport.closeResponse =
          address(
              LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
              LiveStatus.CLOSED,
              13L,
              new SxbOp147CloseDiagnosticSessionResultV1T());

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
    SxbOp144OpenDiagnosticSessionResultV1T result = openResult("session-open", "C:\\diag");
    result.setFlightCapacity(0L);
    transport.openResponse =
        address(LiveOperation.OPEN_DIAGNOSTIC_SESSION, LiveStatus.OPENED, 14L, result);
    transport.closeFailuresBeforeResponse = 1;
    transport.closeResponse =
        address(
            LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
            LiveStatus.CLOSED,
            14L,
            new SxbOp147CloseDiagnosticSessionResultV1T());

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
    transport.openResponse =
        address(
            LiveOperation.OPEN_DIAGNOSTIC_SESSION,
            LiveStatus.OPENED,
            9L,
            openResult("session-a", "C:\\diag"));
    transport.closeResponse =
        address(
            LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
            LiveStatus.CLOSED,
            9L,
            new SxbOp147CloseDiagnosticSessionResultV1T());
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
    transport.openResponse =
        address(
            LiveOperation.OPEN_DIAGNOSTIC_SESSION,
            LiveStatus.OPENED,
            9L,
            openResult("session-a", "C:\\diag"));
    transport.closeResponse =
        errorEnvelope(LiveOperation.CLOSE_DIAGNOSTIC_SESSION, "SXB-DIAG-FLIGHT-FILE", 9L);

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
  void flushResultRequiresExactPersistedBinarySnapshotOrSnapshotErrorShape() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.openResponse =
        address(
            LiveOperation.OPEN_DIAGNOSTIC_SESSION,
            LiveStatus.OPENED,
            9L,
            openResult("session-a", "C:\\diag"));
    transport.flushResponses.add(
        address(
            LiveOperation.FLUSH_DIAGNOSTIC_SESSION,
            LiveStatus.FLUSHED,
            9L,
            flushResult(snapshot(), null, null)));
    transport.flushResponses.add(
        address(
            LiveOperation.FLUSH_DIAGNOSTIC_SESSION,
            LiveStatus.FLUSHED,
            9L,
            flushResult(null, null, null)));
    transport.flushResponses.add(
        address(
            LiveOperation.FLUSH_DIAGNOSTIC_SESSION,
            LiveStatus.FLUSHED,
            9L,
            flushResult(null, null, "SXB-DIAG-FLIGHT-FILE")));
    transport.closeResponse =
        address(
            LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
            LiveStatus.CLOSED,
            9L,
            new SxbOp147CloseDiagnosticSessionResultV1T());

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
    transport.openResponse =
        address(
            LiveOperation.OPEN_DIAGNOSTIC_SESSION,
            LiveStatus.OPENED,
            9L,
            openResult("session-cleanup", "C:\\diag"));
    transport.closeResponse =
        address(
            LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
            LiveStatus.CLOSED,
            9L,
            new SxbOp147CloseDiagnosticSessionResultV1T());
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

  private static SxbOp144OpenDiagnosticSessionResultV1T openResult(
      String sessionId, String rootPath) {
    SxbOp144OpenDiagnosticSessionResultV1T result = new SxbOp144OpenDiagnosticSessionResultV1T();
    result.setSessionId(sessionId);
    result.setRootPath(rootPath);
    result.setStoreMaxFiles(32L);
    result.setStoreMaxBytes(16_777_216L);
    result.setFlightCapacity(512L);
    result.setActionRingCapacity(256L);
    return result;
  }

  private static SxbOp145CaptureDiagnosticIncidentResultV1T captureResult(
      String incidentId, long occurrences, long first, long last) {
    SxbOp145CaptureDiagnosticIncidentResultV1T result =
        new SxbOp145CaptureDiagnosticIncidentResultV1T();
    result.setIncidentId(incidentId);
    result.setOccurrenceCount(occurrences);
    result.setFirstSeenUnixMillis(first);
    result.setLastSeenUnixMillis(last);
    result.setStoreSequence(4L);
    result.setEvictedSequences(new long[] {1L});
    result.setStoreRecords(3L);
    result.setFlightAcceptedCount("5");
    result.setFlightDroppedCount("0");
    result.setFlightRetainedCount(5L);
    result.setFlightAnomalies(0L);
    result.setFlightSnapshot(snapshot());
    result.setSnapshotErrorCode(null);
    return result;
  }

  private static SxbDiagnosticsDiagnosticFlightSnapshotViewV1T snapshot() {
    SxbDiagnosticsDiagnosticFlightSnapshotViewV1T snapshot =
        new SxbDiagnosticsDiagnosticFlightSnapshotViewV1T();
    snapshot.setCapacity(512L);
    snapshot.setRetainedCount(2L);
    snapshot.setAcceptedCount("3");
    snapshot.setDroppedCount("0");
    snapshot.setEncodedBytes(1L);
    snapshot.setSha256(repeat('d', 64));
    return snapshot;
  }

  private static SxbOp146FlushDiagnosticSessionResultV1T flushResult(
      SxbDiagnosticsDiagnosticFlightSnapshotViewV1T snapshot,
      int[] binary,
      String snapshotErrorCode) {
    SxbOp146FlushDiagnosticSessionResultV1T result = new SxbOp146FlushDiagnosticSessionResultV1T();
    result.setStoreHealthy(true);
    result.setStoreErrorCode(null);
    result.setStoreRecords(3L);
    result.setRecoveryRequired(false);
    result.setFlightSnapshot(snapshot);
    result.setFlightSnapshotBinary(binary);
    result.setSnapshotErrorCode(snapshotErrorCode);
    return result;
  }

  private static ResponseEnvelopeV1T address(
      int operation, int status, long handleId, Object result) {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(operation, status, null, result);
    response.setHasHandleId(true);
    response.setHandleId(handleId);
    return response;
  }

  private static ResponseEnvelopeV1T errorEnvelope(int operation, String code, long handleId) {
    Object result;
    if (operation == LiveOperation.CLOSE_DIAGNOSTIC_SESSION) {
      result = new SxbOp147CloseDiagnosticSessionResultV1T();
    } else {
      throw new IllegalArgumentException("unsupported diagnostic error operation");
    }
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(operation, LiveStatus.ERROR, null, result);
    response.setDiagnosticCode(code);
    response.setDiagnostic("diagnostic failure");
    response.setHasHandleId(true);
    response.setHandleId(handleId);
    return response;
  }

  private static String repeat(char value, int count) {
    char[] chars = new char[count];
    Arrays.fill(chars, value);
    return new String(chars);
  }

  private static final class ScriptedTransport
      implements StarsectorDiagnosticIncidentSessionV1.Transport {
    ResponseEnvelopeV1T openResponse;
    final List<ResponseEnvelopeV1T> captureResponses = new ArrayList<ResponseEnvelopeV1T>();
    ResponseEnvelopeV1T flushResponse;
    final List<ResponseEnvelopeV1T> flushResponses = new ArrayList<ResponseEnvelopeV1T>();
    ResponseEnvelopeV1T closeResponse;
    int openCalls;
    int captureCalls;
    int flushCalls;
    int closeCalls;
    int closeFailuresBeforeResponse;
    long lastCloseHandle;

    @Override
    public ResponseEnvelopeV1T open(SxbOp144OpenDiagnosticSessionRequestV1T request) {
      openCalls++;
      return openResponse;
    }

    @Override
    public ResponseEnvelopeV1T capture(
        long handleId, SxbOp145CaptureDiagnosticIncidentRequestV1T request) {
      captureCalls++;
      return captureResponses.remove(0);
    }

    @Override
    public ResponseEnvelopeV1T flush(
        long handleId, SxbOp146FlushDiagnosticSessionRequestV1T request) {
      flushCalls++;
      return flushResponses.isEmpty() ? flushResponse : flushResponses.remove(0);
    }

    @Override
    public ResponseEnvelopeV1T close(
        long handleId, SxbOp147CloseDiagnosticSessionRequestV1T request) {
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
