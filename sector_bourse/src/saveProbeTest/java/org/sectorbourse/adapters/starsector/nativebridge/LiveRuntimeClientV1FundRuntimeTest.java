/*
 * 测试职责：验证 Java 客户端只接受基金 runtime 快照，并拒绝旧 FundBook-only 响应。
 * 边界：使用内存 Transport 替身，不加载 DLL、不访问游戏或正式存档。
 * 最近修改：2026-12-09 15:20:00 +08:00。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

/** 保护基金 runtime ABI 的严格读取边界。 */
class LiveRuntimeClientV1FundRuntimeTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String INITIALIZED = envelope("INITIALIZED", null, 1L, 0L, 1L, 5L, "null");
  private static final String CLOSED = envelope("CLOSED", null, 1L, 0L, 1L, 5L, "null");

  @Test
  void readsRuntimeSnapshotWithServiceClockAndCursors() {
    String runtimeJson =
        "{\"bookJson\":\"{}\",\"bookStateHash\":\""
            + HASH
            + "\",\"navCursors\":[],\"runtimeId\":\"fund-runtime-a\","
            + "\"schemaVersion\":1,\"serviceDay\":6,\"serviceTick\":12,"
            + "\"stateHash\":\""
            + HASH
            + "\"}";
    String response =
        envelope(
            "FUND_RUNTIME_SNAPSHOT",
            "{"
                + "\"runtimeJson\":\""
                + runtimeJson.replace("\"", "\\\"")
                + "\","
                + "\"runtimeStateHash\":\""
                + HASH
                + "\","
                + "\"bookStateHash\":\""
                + HASH
                + "\","
                + "\"runtimeSchemaVersion\":1,"
                + "\"serviceTick\":12,"
                + "\"serviceDay\":6"
                + "}",
            1L,
            0L,
            1L,
            5L,
            "null");
    LiveRuntimeClientV1 client = client(response);
    try {
      LiveRuntimeClientV1.FundSnapshotViewV1 snapshot =
          client.readFundSnapshot(0L).orElseThrow(AssertionError::new);
      assertEquals(runtimeJson, snapshot.runtimeJson());
      assertEquals(HASH, snapshot.runtimeStateHash());
      assertEquals(HASH, snapshot.bookStateHash());
      assertEquals(1L, snapshot.runtimeSchemaVersion());
      assertEquals(12L, snapshot.serviceTick());
      assertEquals(6L, snapshot.serviceDay());
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsRuntimeSnapshotWithUnknownField() {
    String response =
        envelope(
            "FUND_RUNTIME_SNAPSHOT",
            "{"
                + "\"runtimeJson\":\"{}\","
                + "\"runtimeStateHash\":\""
                + HASH
                + "\","
                + "\"bookStateHash\":\""
                + HASH
                + "\","
                + "\"runtimeSchemaVersion\":1,"
                + "\"serviceTick\":12,"
                + "\"serviceDay\":6,"
                + "\"legacyBook\":null"
                + "}",
            1L,
            0L,
            1L,
            5L,
            "null");
    LiveRuntimeClientV1 client = client(response);
    try {
      assertThrows(LiveRuntimeClientException.class, () -> client.readFundSnapshot(0L));
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsLegacyFundBookSnapshotStatus() {
    String response =
        envelope(
            "FUND_BOOK_SNAPSHOT",
            "{\"bookJson\":\"{}\",\"bookStateHash\":\"" + HASH + "\"}",
            1L,
            0L,
            1L,
            5L,
            "null");
    LiveRuntimeClientV1 client = client(response);
    try {
      assertThrows(LiveRuntimeClientException.class, () -> client.readFundSnapshot(0L));
    } finally {
      client.close();
    }
  }

  @Test
  void emptyRuntimeReturnsTypedEmptyResult() {
    String response = envelope("NO_FUND_RUNTIME", null, 1L, 0L, 1L, 5L, "null");
    LiveRuntimeClientV1 client = client(response);
    try {
      assertFalse(client.readFundSnapshot(0L).isPresent());
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1 client(String fundResponse) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientV1FundRuntimeTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return INITIALIZED;
                  }
                  if ("readFundSnapshot".equals(name)) {
                    return fundResponse;
                  }
                  if ("close".equals(name)) {
                    return CLOSED;
                  }
                  if ("toString".equals(name)) {
                    return "FundRuntimeTransport";
                  }
                  if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == arguments[0]);
                  }
                  throw new UnsupportedOperationException(name);
                });
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static String envelope(
      String status,
      String result,
      long handleId,
      long sequence,
      long dayId,
      long tick,
      String snapshotJson) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":"
        + handleId
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":"
        + dayId
        + ",\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + tick
        + ",\"stateHash\":\""
        + HASH
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":"
        + snapshotJson
        + "}";
  }
}
