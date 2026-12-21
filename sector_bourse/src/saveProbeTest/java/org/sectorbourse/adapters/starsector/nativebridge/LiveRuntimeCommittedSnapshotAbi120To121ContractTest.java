/*
 * 测试职责：验证 ABI120/121 单 key committed snapshot 的 Java 薄客户端、严格元数据解析与只读/恢复语义。
 * 边界：只使用注入式 Transport 和确定性 JSON 向量，不加载 DLL、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Base64;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.CommittedSnapshotExportResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.ObservationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.Transport;

class LiveRuntimeCommittedSnapshotAbi120To121ContractTest {
  private static final String GENERATION = "0000000001";
  private static final String SNAPSHOT_KEY = "sector_bourse.save";
  private static final String SNAPSHOT_PREFIX = "SXB1:";
  private static final String BUILD_ID = "sector-bourse-core-0.1.0-committed-snapshot-v1";
  private static final String OBS_HASH = repeat('a');
  private static final String RESTORED_HASH = repeat('b');
  private static final String STATE_SHA256 = repeat('c');
  private static final String COMPRESSED_SHA256 = repeat('d');
  private static final String WRONG_HASH = repeat('e');
  private static final long STATE_LEN = 4_096L;
  private static final long COMPRESSED_LEN = 512L;
  private static final long ENVELOPE_LEN = COMPRESSED_LEN + 102L + BUILD_ID.length() + 32L;
  private static final String SNAPSHOT_TEXT = singleKeyText(ENVELOPE_LEN);

  @Test
  void exportParsesExactSingleKeyMetadataWithoutAdvancingObservation() {
    TransportScript transport = new TransportScript();
    transport.exportResponse = exportResponse();
    LiveRuntimeClientV1 client = newInitializedClient(transport);
    ObservationV1 before = client.observation();

    CommittedSnapshotExportResultV1 result = client.exportCommittedSnapshot();

    assertEquals(1, transport.exportCalls);
    assertEquals(41L, transport.exportHandleId);
    assertSame(before, client.observation());
    assertEquals(before, result.observation());
    assertEquals(0L, client.observation().sequence());
    assertEquals(OBS_HASH, client.observation().stateHash());
    assertEquals(SNAPSHOT_TEXT, result.singleKeySnapshot());
    assertEquals(SNAPSHOT_KEY, result.snapshotKey());
    assertEquals(BUILD_ID, result.buildId());
    assertEquals(1, result.stateSchemaVersion());
    assertEquals(1, result.envelopeSchemaVersion());
    assertEquals(OBS_HASH, result.committedStateHash());
    assertEquals(0L, result.sequence());
    assertEquals(STATE_LEN, result.stateLen());
    assertEquals(COMPRESSED_LEN, result.compressedLen());
    assertEquals(ENVELOPE_LEN, result.envelopeLen());
    assertEquals(STATE_SHA256, result.stateSha256());
    assertEquals(COMPRESSED_SHA256, result.compressedSha256());
  }

  @Test
  void exportRejectsPayloadMetadataLengthHashAndObservationDrift() {
    assertExportRejected(exportResponse().replace(SNAPSHOT_TEXT, "not-a-single-key-text"));
    assertExportRejected(
        exportResponse()
            .replace(SNAPSHOT_TEXT, SNAPSHOT_TEXT.substring(0, SNAPSHOT_TEXT.length() - 1) + "*"));
    assertExportRejected(
        exportResponse()
            .replace("\"snapshotKey\":\"" + SNAPSHOT_KEY + "\"", "\"snapshotKey\":\"wrong\""));
    assertExportRejected(
        exportResponse()
            .replace("\"buildId\":\"" + BUILD_ID + "\"", "\"buildId\":\"wrong-build\""));
    assertExportRejected(
        exportResponse().replace("\"stateSchemaVersion\":1", "\"stateSchemaVersion\":2"));
    assertExportRejected(
        exportResponse().replace("\"envelopeSchemaVersion\":1", "\"envelopeSchemaVersion\":2"));
    assertExportRejected(
        exportResponse()
            .replace(
                "\"stateSha256\":\"" + STATE_SHA256 + "\"",
                "\"stateSha256\":\"" + STATE_SHA256.toUpperCase(Locale.ROOT) + "\""));
    assertExportRejected(
        exportResponse()
            .replace(
                "\"compressedSha256\":\"" + COMPRESSED_SHA256 + "\"",
                "\"compressedSha256\":\"bad\""));
    assertExportRejected(
        exportResponse()
            .replace(
                "\"committedStateHash\":\"" + OBS_HASH + "\"",
                "\"committedStateHash\":\"" + WRONG_HASH + "\""));
    assertExportRejected(
        exportResponse()
            .replace(
                "\"committedStateHash\":\"" + OBS_HASH + "\",\"sequence\":0",
                "\"committedStateHash\":\"" + OBS_HASH + "\",\"sequence\":1"));
    assertExportRejected(exportResponse().replace("\"stateLen\":" + STATE_LEN, "\"stateLen\":0"));
    assertExportRejected(
        exportResponse().replace("\"compressedLen\":" + COMPRESSED_LEN, "\"compressedLen\":0"));
    assertExportRejected(
        exportResponse()
            .replace("\"envelopeLen\":" + ENVELOPE_LEN, "\"envelopeLen\":" + (ENVELOPE_LEN + 1L)));
    assertExportRejected(
        exportResponseWithResult(insertBeforeClose(exportResultJson(), ",\"unexpected\":true")));
    assertExportRejected(exportResponse().replace("\"handleId\":41", "\"handleId\":42"));
    assertExportRejected(
        exportResponse()
            .replace(
                "\"sequence\":0,\"generation\":\"" + GENERATION + "\"",
                "\"sequence\":1,\"generation\":\"" + GENERATION + "\""));
    assertExportRejected(
        exportResponse().replace("\"snapshotJson\":null", "\"snapshotJson\":\"{}\""));
  }

  @Test
  void exportPreservesObservationOnNativeErrorAndTransportFailure() {
    TransportScript errorTransport = new TransportScript();
    errorTransport.exportResponse = snapshotErrorResponse();
    LiveRuntimeClientV1 errorClient = newInitializedClient(errorTransport);
    ObservationV1 errorBefore = errorClient.observation();

    LiveRuntimeClientException nativeFailure =
        assertThrows(LiveRuntimeClientException.class, errorClient::exportCommittedSnapshot);

    assertEquals("SXB-LIVE-SNAPSHOT", nativeFailure.diagnosticCode());
    assertEquals("RECOVERY_REQUIRED", nativeFailure.recoverability());
    assertEquals("sxb.error.ui.inconsistent_snapshot", nativeFailure.playerMessageKey());
    assertFalse(nativeFailure.retryable());
    assertSame(errorBefore, errorClient.observation());

    TransportScript failedTransport = new TransportScript();
    failedTransport.failExport = true;
    LiveRuntimeClientV1 failedClient = newInitializedClient(failedTransport);
    ObservationV1 failedBefore = failedClient.observation();
    LiveRuntimeClientException transportFailure =
        assertThrows(LiveRuntimeClientException.class, failedClient::exportCommittedSnapshot);

    assertEquals(LiveRuntimeClientV1.TRANSPORT_DIAGNOSTIC, transportFailure.diagnosticCode());
    assertEquals("FATAL", transportFailure.recoverability());
    assertSame(failedBefore, failedClient.observation());
  }

  @Test
  void restoreUsesHandleZeroAndExactRawSxbTextThenReturnsBoundClient() {
    TransportScript transport = new TransportScript();
    transport.restoreResponse = restoreResponse();
    transport.exportResponse =
        exportResponse(
            42L, 17L, RESTORED_HASH, exportResultJson(SNAPSHOT_TEXT, 17L, RESTORED_HASH));

    LiveRuntimeClientV1 restored =
        LiveRuntimeClientV1.restoreCommittedSnapshot(SNAPSHOT_TEXT, transportProxy(transport));

    assertEquals(1, transport.restoreCalls);
    assertEquals(0L, transport.restoreHandleId);
    assertSame(SNAPSHOT_TEXT, transport.restoreSnapshot);
    assertEquals(42L, restored.handleId());
    assertEquals(17L, restored.observation().sequence());
    assertEquals(RESTORED_HASH, restored.observation().stateHash());

    CommittedSnapshotExportResultV1 exported = restored.exportCommittedSnapshot();
    assertEquals(1, transport.exportCalls);
    assertEquals(42L, transport.exportHandleId);
    assertEquals(SNAPSHOT_TEXT, exported.singleKeySnapshot());
    assertEquals(17L, exported.sequence());
  }

  @Test
  void restoreRejectsMalformedRawInputBeforeTransportAndTruncatedEnvelopeByMetadata() {
    assertRestoreInputRejected("");
    assertRestoreInputRejected(SNAPSHOT_PREFIX);
    assertRestoreInputRejected("SXB0:" + SNAPSHOT_TEXT.substring(SNAPSHOT_PREFIX.length()));
    assertRestoreInputRejected(SNAPSHOT_TEXT + "\n");
    assertRestoreInputRejected(SNAPSHOT_TEXT.substring(0, SNAPSHOT_TEXT.length() - 1));
    assertRestoreInputRejected(
        SNAPSHOT_PREFIX + "*" + SNAPSHOT_TEXT.substring(SNAPSHOT_PREFIX.length() + 1));
    assertRestoreInputRejected("SXB1:AB==");
    assertRestoreInputRejected("SXB1:AAB=");
    assertRestoreInputRejected("{\"singleKeySnapshot\":\"" + SNAPSHOT_TEXT + "\"}");
    assertThrows(
        NullPointerException.class,
        () ->
            LiveRuntimeClientV1.restoreCommittedSnapshot(
                null, transportProxy(new TransportScript())));

    assertRestoreResponseRejected(
        SNAPSHOT_TEXT.substring(0, SNAPSHOT_TEXT.length() - 4), restoreResponse());
  }

  @Test
  void restoreRejectsCorruptMetadataHandleStatusAndObservation() {
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace("\"snapshotKey\":\"" + SNAPSHOT_KEY + "\"", "\"snapshotKey\":\"wrong\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse().replace("\"buildId\":\"" + BUILD_ID + "\"", "\"buildId\":\"wrong\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse().replace("\"stateSchemaVersion\":1", "\"stateSchemaVersion\":2"));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse().replace("\"envelopeSchemaVersion\":1", "\"envelopeSchemaVersion\":2"));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace(
                "\"stateSha256\":\"" + STATE_SHA256 + "\"",
                "\"stateSha256\":\"" + STATE_SHA256.toUpperCase(Locale.ROOT) + "\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace(
                "\"compressedSha256\":\"" + COMPRESSED_SHA256 + "\"",
                "\"compressedSha256\":\"bad\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace(
                "\"committedStateHash\":\"" + RESTORED_HASH + "\"",
                "\"committedStateHash\":\"" + WRONG_HASH + "\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace(
                "\"committedStateHash\":\"" + RESTORED_HASH + "\",\"sequence\":17",
                "\"committedStateHash\":\"" + RESTORED_HASH + "\",\"sequence\":18"));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT, restoreResponse().replace("\"stateLen\":" + STATE_LEN, "\"stateLen\":0"));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse().replace("\"compressedLen\":" + COMPRESSED_LEN, "\"compressedLen\":0"));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace("\"envelopeLen\":" + ENVELOPE_LEN, "\"envelopeLen\":" + (ENVELOPE_LEN + 1L)));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT, restoreResponse().replace("\"handleId\":42", "\"handleId\":0"));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse().replace("\"status\":\"RESTORED\"", "\"status\":\"COMMITTED_SNAPSHOT\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse().replace("\"snapshotJson\":null", "\"snapshotJson\":\"{}\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        restoreResponse()
            .replace(
                "\"sequence\":17,\"generation\":\"" + GENERATION + "\"",
                "\"sequence\":18,\"generation\":\"" + GENERATION + "\""));
    assertRestoreResponseRejected(
        SNAPSHOT_TEXT,
        envelope(
            "RESTORED",
            42L,
            17L,
            GENERATION,
            RESTORED_HASH,
            insertBeforeClose(restoreResultJson(), ",\"unexpected\":true"),
            "null"));
  }

  @Test
  void restorePreservesNativeErrorContractWithoutJsonFallback() {
    TransportScript errorTransport = new TransportScript();
    errorTransport.restoreResponse = snapshotErrorResponse();

    LiveRuntimeClientException nativeFailure =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                LiveRuntimeClientV1.restoreCommittedSnapshot(
                    SNAPSHOT_TEXT, transportProxy(errorTransport)));

    assertEquals(1, errorTransport.restoreCalls);
    assertEquals(0L, errorTransport.restoreHandleId);
    assertEquals("SXB-LIVE-SNAPSHOT", nativeFailure.diagnosticCode());
    assertEquals("RECOVERY_REQUIRED", nativeFailure.recoverability());
    assertEquals("sxb.error.ui.inconsistent_snapshot", nativeFailure.playerMessageKey());
    assertFalse(nativeFailure.retryable());

    TransportScript failedTransport = new TransportScript();
    failedTransport.failRestore = true;
    LiveRuntimeClientException transportFailure =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                LiveRuntimeClientV1.restoreCommittedSnapshot(
                    SNAPSHOT_TEXT, transportProxy(failedTransport)));
    assertEquals(LiveRuntimeClientV1.TRANSPORT_DIAGNOSTIC, transportFailure.diagnosticCode());
    assertEquals("FATAL", transportFailure.recoverability());

    TransportScript fallbackTransport = new TransportScript();
    String oldJsonRestore = "{\"snapshotJson\":\"{}\"}";
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeClientV1.restoreCommittedSnapshot(
                oldJsonRestore, transportProxy(fallbackTransport)));
    assertEquals(0, fallbackTransport.restoreCalls);
    assertEquals(0, fallbackTransport.initializeCalls);
  }

  private static void assertExportRejected(String response) {
    TransportScript transport = new TransportScript();
    transport.exportResponse = response;
    LiveRuntimeClientV1 client = newInitializedClient(transport);
    ObservationV1 before = client.observation();
    assertThrows(LiveRuntimeClientException.class, client::exportCommittedSnapshot);
    assertSame(before, client.observation());
    assertEquals(0L, client.observation().sequence());
    assertEquals(OBS_HASH, client.observation().stateHash());
  }

  private static void assertRestoreInputRejected(String input) {
    TransportScript transport = new TransportScript();
    assertThrows(
        LiveRuntimeClientException.class,
        () -> LiveRuntimeClientV1.restoreCommittedSnapshot(input, transportProxy(transport)));
    assertEquals(0, transport.restoreCalls);
    assertEquals(0, transport.initializeCalls);
  }

  private static void assertRestoreResponseRejected(String input, String response) {
    TransportScript transport = new TransportScript();
    transport.restoreResponse = response;
    assertThrows(
        LiveRuntimeClientException.class,
        () -> LiveRuntimeClientV1.restoreCommittedSnapshot(input, transportProxy(transport)));
    assertEquals(1, transport.restoreCalls);
    assertEquals(0L, transport.restoreHandleId);
    assertSame(input, transport.restoreSnapshot);
  }

  private static LiveRuntimeClientV1 newInitializedClient(TransportScript script) {
    return LiveRuntimeClientV1.initialize("{}", transportProxy(script));
  }

  private static Transport transportProxy(TransportScript script) {
    return (Transport)
        Proxy.newProxyInstance(
            LiveRuntimeClientV1.class.getClassLoader(), new Class<?>[] {Transport.class}, script);
  }

  private static String exportResponse() {
    return exportResponse(41L, 0L, OBS_HASH, exportResultJson());
  }

  private static String exportResponseWithResult(String resultJson) {
    return exportResponse(41L, 0L, OBS_HASH, resultJson);
  }

  private static String exportResponse(
      long handleId, long observationSequence, String observationHash, String resultJson) {
    return envelope(
        "COMMITTED_SNAPSHOT",
        handleId,
        observationSequence,
        GENERATION,
        observationHash,
        resultJson,
        "null");
  }

  private static String exportResultJson() {
    return exportResultJson(SNAPSHOT_TEXT, 0L, OBS_HASH);
  }

  private static String exportResultJson(
      String snapshotText, long sequence, String committedStateHash) {
    return "{\"singleKeySnapshot\":\""
        + escapeJson(snapshotText)
        + "\",\"snapshotKey\":\""
        + SNAPSHOT_KEY
        + "\",\"buildId\":\""
        + BUILD_ID
        + "\",\"stateSchemaVersion\":1,\"envelopeSchemaVersion\":1,"
        + "\"committedStateHash\":\""
        + committedStateHash
        + "\",\"sequence\":"
        + sequence
        + ",\"stateLen\":"
        + STATE_LEN
        + ",\"compressedLen\":"
        + COMPRESSED_LEN
        + ",\"envelopeLen\":"
        + ENVELOPE_LEN
        + ",\"stateSha256\":\""
        + STATE_SHA256
        + "\",\"compressedSha256\":\""
        + COMPRESSED_SHA256
        + "\"}";
  }

  private static String restoreResponse() {
    return envelope("RESTORED", 42L, 17L, GENERATION, RESTORED_HASH, restoreResultJson(), "null");
  }

  private static String restoreResultJson() {
    return "{\"snapshotKey\":\""
        + SNAPSHOT_KEY
        + "\",\"buildId\":\""
        + BUILD_ID
        + "\",\"stateSchemaVersion\":1,\"envelopeSchemaVersion\":1,"
        + "\"committedStateHash\":\""
        + RESTORED_HASH
        + "\",\"sequence\":17,\"stateLen\":"
        + STATE_LEN
        + ",\"compressedLen\":"
        + COMPRESSED_LEN
        + ",\"envelopeLen\":"
        + ENVELOPE_LEN
        + ",\"stateSha256\":\""
        + STATE_SHA256
        + "\",\"compressedSha256\":\""
        + COMPRESSED_SHA256
        + "\"}";
  }

  private static String initializedResponse() {
    return envelope("INITIALIZED", 41L, 0L, GENERATION, OBS_HASH, "null", "null");
  }

  private static String snapshotErrorResponse() {
    return "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-SNAPSHOT\","
        + "\"diagnostic\":\"committed snapshot failed\",\"handleId\":41,\"sequence\":0,"
        + "\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + OBS_HASH
        + "\",\"result\":null,\"snapshotJson\":null,\"severity\":\"CRITICAL\","
        + "\"recoverability\":\"RECOVERY_REQUIRED\",\"retryable\":false,"
        + "\"playerMessageKey\":\"sxb.error.ui.inconsistent_snapshot\","
        + "\"operationId\":\"sxb-op-snapshot\",\"domainReasonCode\":null}";
  }

  private static String envelope(
      String status,
      long handleId,
      long sequence,
      String generation,
      String stateHash,
      String resultJson,
      String snapshotJson) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":"
        + handleId
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + generation
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + resultJson
        + ",\"snapshotJson\":"
        + snapshotJson
        + "}";
  }

  private static String singleKeyText(long envelopeLen) {
    return SNAPSHOT_PREFIX
        + Base64.getEncoder().encodeToString(new byte[Math.toIntExact(envelopeLen)]);
  }

  private static String insertBeforeClose(String json, String inserted) {
    return json.substring(0, json.length() - 1) + inserted + "}";
  }

  private static String escapeJson(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static final class TransportScript implements InvocationHandler {
    private String initializeResponse = initializedResponse();
    private String exportResponse;
    private String restoreResponse;
    private int initializeCalls;
    private int exportCalls;
    private int restoreCalls;
    private long exportHandleId = Long.MIN_VALUE;
    private long restoreHandleId = Long.MIN_VALUE;
    private String restoreSnapshot;
    private boolean failExport;
    private boolean failRestore;

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "CommittedSnapshotContractTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == args[0]);
      }
      if ("initialize".equals(name)) {
        initializeCalls++;
        return initializeResponse;
      }
      if ("exportCommittedSnapshot".equals(name)) {
        exportCalls++;
        exportHandleId = ((Long) args[0]).longValue();
        if (failExport) {
          throw new IllegalStateException("export transport failed");
        }
        return required(exportResponse, name);
      }
      if ("restoreCommittedSnapshot".equals(name)) {
        restoreCalls++;
        restoreHandleId = ((Long) args[0]).longValue();
        restoreSnapshot = (String) args[1];
        if (failRestore) {
          throw new IllegalStateException("restore transport failed");
        }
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
