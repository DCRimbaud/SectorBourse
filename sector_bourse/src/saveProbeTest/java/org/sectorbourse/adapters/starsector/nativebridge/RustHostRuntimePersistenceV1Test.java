/*
 * 测试职责：验证 ABI114 bootstrap、ABI121 单 key 恢复和 ABI120 保存的宿主持久化闭环。
 * 边界：只使用注入式 Transport、丢弃式 map 与确定性 JSON，不访问游戏存档或 native DLL。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Base64;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.CommittedSnapshotExportResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.BootstrapResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.BootstrapStatusV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.RestoreResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.RestoreStatusV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.SaveOutcomeV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.SaveStatusV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1;

class RustHostRuntimePersistenceV1Test {
  private static final String GENERATION = "0000000001";
  private static final String SNAPSHOT_KEY = "sector_bourse.save";
  private static final String SNAPSHOT_PREFIX = "SXB1:";
  private static final String BUILD_ID = "sector-bourse-core-0.1.0-committed-snapshot-v1";
  private static final String INITIAL_HASH = repeat('a');
  private static final String RESTORED_HASH = repeat('b');
  private static final String RUNTIME_HASH = repeat('c');
  private static final String BOOTSTRAP_HASH = repeat('d');
  private static final String STATE_SHA256 = repeat('e');
  private static final String COMPRESSED_SHA256 = repeat('f');
  private static final long STATE_LEN = 4_096L;
  private static final long COMPRESSED_LEN = 512L;
  private static final long ENVELOPE_LEN = COMPRESSED_LEN + 102L + BUILD_ID.length() + 32L;
  private static final String SNAPSHOT_TEXT =
      SNAPSHOT_PREFIX + Base64.getEncoder().encodeToString(new byte[Math.toIntExact(ENVELOPE_LEN)]);

  @Test
  void absentStoreReturnsAbsentWithoutCallingNativeRestoreOrWriting() {
    CountingMap persistentData = new CountingMap();
    TransportScript transport = new TransportScript();
    RustHostRuntimePersistenceV1 persistence =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(persistentData), transportProxy(transport));

    RestoreResultV1 result = persistence.restoreIfPresent();

    assertEquals(RestoreStatusV1.ABSENT, result.status());
    assertFalse(result.client().isPresent());
    assertEquals(0, transport.restoreCalls);
    assertEquals(0L, persistentData.putCalls);
    assertEquals(1L, persistentData.getCalls);
  }

  @Test
  void bootstrapCreatesClientWithValidatedHostEnvelope() {
    CountingMap persistentData = new CountingMap();
    TransportScript transport = new TransportScript();
    transport.bootstrapResponse = bootstrapResponse();
    RustHostRuntimePersistenceV1 persistence =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(persistentData), transportProxy(transport));

    BootstrapResultV1 result = persistence.bootstrap("{}");

    assertEquals(BootstrapStatusV1.BOOTSTRAPPED, result.status());
    assertTrue(result.client().isPresent());
    assertEquals(41L, result.client().get().handleId());
    assertEquals(1, transport.bootstrapCalls);
    assertEquals("{}", transport.bootstrapRequest);
    assertEquals(0L, result.observation().get().sequence());
    assertEquals(INITIAL_HASH, result.observation().get().stateHash());
    assertEquals(0L, persistentData.putCalls);
  }

  @Test
  void restoreThenSaveUsesOneKeyAndPreservesForeignPersistentData() {
    CountingMap persistentData = new CountingMap();
    Object foreign = new Object();
    persistentData.put("other_mod.object", foreign);
    persistentData.put(SNAPSHOT_KEY, SNAPSHOT_TEXT);
    persistentData.resetCounts();
    TransportScript transport = new TransportScript();
    transport.restoreResponse = restoreResponse();
    transport.exportResponse =
        exportResponse(
            42L, 17L, RESTORED_HASH, exportResultJson(SNAPSHOT_TEXT, 17L, RESTORED_HASH));
    RustHostRuntimePersistenceV1 persistence =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(persistentData), transportProxy(transport));

    RestoreResultV1 restored = persistence.restoreIfPresent();

    assertEquals(RestoreStatusV1.RESTORED, restored.status());
    assertEquals(42L, restored.client().get().handleId());
    assertEquals(17L, restored.observation().get().sequence());
    assertEquals(RESTORED_HASH, restored.observation().get().stateHash());
    assertEquals(1, transport.restoreCalls);
    assertEquals(0L, transport.restoreHandleId);
    assertEquals(SNAPSHOT_TEXT, transport.restoreSnapshot);

    SaveOutcomeV1 saved = persistence.save(restored.client().get());

    assertEquals(SaveStatusV1.SAVED, saved.status());
    CommittedSnapshotExportResultV1 exported = saved.exported().get();
    assertEquals(42L, transport.exportHandleId);
    assertEquals(SNAPSHOT_KEY, exported.snapshotKey());
    assertEquals(17L, exported.sequence());
    assertEquals(RESTORED_HASH, exported.committedStateHash());
    assertEquals(SNAPSHOT_TEXT, persistentData.get(SNAPSHOT_KEY));
    assertSame(foreign, persistentData.get("other_mod.object"));
    assertEquals(1L, persistentData.putCalls);
  }

  @Test
  void storeTypeRejectionAndMalformedSnapshotFailClosedBeforeNativeRestore() {
    CountingMap invalidStoreMap = new CountingMap();
    invalidStoreMap.put(SNAPSHOT_KEY, Integer.valueOf(7));
    TransportScript invalidStoreTransport = new TransportScript();
    RustHostRuntimePersistenceV1 invalidStore =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(invalidStoreMap),
            transportProxy(invalidStoreTransport));

    RestoreResultV1 storeRejected = invalidStore.restoreIfPresent();

    assertEquals(RestoreStatusV1.REJECTED, storeRejected.status());
    assertEquals(
        StarsectorSingleKeySnapshotStoreV1.SCHEMA_DIAGNOSTIC, storeRejected.diagnosticCode().get());
    assertEquals(0, invalidStoreTransport.restoreCalls);

    CountingMap malformedMap = new CountingMap();
    malformedMap.put(SNAPSHOT_KEY, "not-a-single-key-snapshot");
    TransportScript malformedTransport = new TransportScript();
    RustHostRuntimePersistenceV1 malformed =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(malformedMap),
            transportProxy(malformedTransport));

    RestoreResultV1 rejected = malformed.restoreIfPresent();

    assertEquals(RestoreStatusV1.REJECTED, rejected.status());
    assertTrue(rejected.diagnosticCode().isPresent());
    assertTrue(rejected.diagnostic().isPresent());
    assertEquals(0, malformedTransport.restoreCalls);
    assertEquals("not-a-single-key-snapshot", malformedMap.get(SNAPSHOT_KEY));
  }

  @Test
  void exportFailureDoesNotOverwriteExistingSnapshot() {
    CountingMap persistentData = new CountingMap();
    persistentData.put(SNAPSHOT_KEY, SNAPSHOT_TEXT);
    persistentData.resetCounts();
    TransportScript transport = new TransportScript();
    transport.restoreResponse = restoreResponse();
    transport.exportResponse = snapshotErrorResponse();
    RustHostRuntimePersistenceV1 persistence =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(persistentData), transportProxy(transport));
    LiveRuntimeClientV1 client = persistence.restoreIfPresent().client().get();

    SaveOutcomeV1 result = persistence.save(client);

    assertEquals(SaveStatusV1.REJECTED, result.status());
    assertEquals("SXB-LIVE-SNAPSHOT", result.diagnosticCode().get());
    assertEquals(0L, persistentData.putCalls);
    assertEquals(SNAPSHOT_TEXT, persistentData.get(SNAPSHOT_KEY));
  }

  @Test
  void nonOwnerThreadIsRejectedBeforeStoreOrNativeAccess() {
    CountingMap persistentData = new CountingMap();
    TransportScript transport = new TransportScript();
    RustHostRuntimePersistenceV1 persistence =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(persistentData), transportProxy(transport));
    Throwable[] failure = new Throwable[1];

    Thread worker =
        new Thread(
            () -> {
              try {
                persistence.restoreIfPresent();
              } catch (Throwable caught) {
                failure[0] = caught;
              }
            });
    worker.start();
    try {
      worker.join();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }

    assertTrue(failure[0] instanceof IllegalStateException);
    assertTrue(failure[0].getMessage().contains(RustHostRuntimePersistenceV1.THREAD_DIAGNOSTIC));
    assertEquals(0L, persistentData.getCalls);
    assertEquals(0, transport.restoreCalls);
  }

  private static String bootstrapResponse() {
    return "{\"status\":\"BOOTSTRAPPED\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":41,\"sequence\":0,\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + INITIAL_HASH
        + "\",\"result\":{\"bootstrapVersion\":1,\"primaryInstrumentId\":\"equity:aaa\","
        + "\"marketCount\":1,\"accountCount\":1,\"configurationHash\":\""
        + RUNTIME_HASH
        + "\",\"compositionHash\":\""
        + RUNTIME_HASH
        + "\",\"bootstrapHash\":\""
        + BOOTSTRAP_HASH
        + "\"},\"snapshotJson\":null}";
  }

  private static String restoreResponse() {
    return envelope("RESTORED", 42L, 17L, RESTORED_HASH, restoreResultJson(), "null");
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

  private static String exportResponse(
      long handleId, long observationSequence, String observationHash, String resultJson) {
    return envelope(
        "COMMITTED_SNAPSHOT", handleId, observationSequence, observationHash, resultJson, "null");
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

  private static String snapshotErrorResponse() {
    return "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-SNAPSHOT\","
        + "\"diagnostic\":\"committed snapshot failed\",\"handleId\":42,\"sequence\":17,"
        + "\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + RESTORED_HASH
        + "\",\"result\":null,\"snapshotJson\":null,\"severity\":\"CRITICAL\","
        + "\"recoverability\":\"RECOVERY_REQUIRED\",\"retryable\":false,"
        + "\"playerMessageKey\":\"sxb.error.ui.inconsistent_snapshot\","
        + "\"operationId\":\"sxb-op-snapshot\",\"domainReasonCode\":null}";
  }

  private static String envelope(
      String status,
      long handleId,
      long sequence,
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
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + resultJson
        + ",\"snapshotJson\":"
        + snapshotJson
        + "}";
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

  private static LiveRuntimeClientV1.Transport transportProxy(TransportScript script) {
    return (LiveRuntimeClientV1.Transport)
        Proxy.newProxyInstance(
            LiveRuntimeClientV1.class.getClassLoader(),
            new Class<?>[] {LiveRuntimeClientV1.Transport.class},
            script);
  }

  private static final class TransportScript implements InvocationHandler {
    private String bootstrapResponse;
    private String restoreResponse;
    private String exportResponse;
    private int bootstrapCalls;
    private int restoreCalls;
    private int exportCalls;
    private String bootstrapRequest;
    private long restoreHandleId = Long.MIN_VALUE;
    private String restoreSnapshot;
    private long exportHandleId = Long.MIN_VALUE;

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "RustHostRuntimePersistenceTestTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == args[0]);
      }
      if ("bootstrapHostRuntime".equals(name)) {
        bootstrapCalls++;
        bootstrapRequest = (String) args[0];
        return required(bootstrapResponse, name);
      }
      if ("restoreCommittedSnapshot".equals(name)) {
        restoreCalls++;
        restoreHandleId = ((Long) args[0]).longValue();
        restoreSnapshot = (String) args[1];
        return required(restoreResponse, name);
      }
      if ("exportCommittedSnapshot".equals(name)) {
        exportCalls++;
        exportHandleId = ((Long) args[0]).longValue();
        return required(exportResponse, name);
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

  private static final class CountingMap extends LinkedHashMap<String, Object> {
    private static final long serialVersionUID = 1L;
    private long getCalls;
    private long putCalls;

    @Override
    public Object get(Object key) {
      getCalls++;
      return super.get(key);
    }

    @Override
    public Object put(String key, Object value) {
      putCalls++;
      return super.put(key, value);
    }

    private void resetCounts() {
      getCalls = 0L;
      putCalls = 0L;
    }
  }
}
