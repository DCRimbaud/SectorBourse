/*
 * 测试职责：验证外部报价热路径只包装原始 JSON 数组，不在 Java 中解析后重新序列化。
 * 边界：使用内存 Transport 和固定信封，不加载 DLL、不启动游戏、不读取正式存档。
 * 最近修改：2026-12-10。
 */

package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LiveRuntimeClientV1ExternalQuotesTest {
  private static final String STATE_HASH = repeat('a');
  private static final String NEXT_STATE_HASH = repeat('b');
  private static final String QUOTES = "[ {\"instrumentId\" : \"equity:aaa\"} ]";

  @Test
  void updateExternalQuotesPreservesRawArrayText() {
    List<String> requests = new ArrayList<String>();
    LiveRuntimeClientV1.Transport transport =
        transport(
            requests, envelope("UNCHANGED", "{\"changed\":false}", 7L, 5L, 4L, STATE_HASH), null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      client.updateExternalQuotes(QUOTES);

      assertEquals(1, requests.size());
      assertTrue(requests.get(0).contains("\"quotes\":" + QUOTES));
    } finally {
      client.close();
    }
  }

  @Test
  void atomicMarketAdvancePreservesRawArrayAndRequestIdentity() {
    List<String> requests = new ArrayList<String>();
    String result =
        "{\"requestId\":\"tick-8\",\"replayed\":false,"
            + "\"fromDayId\":5,\"fromTick\":4,\"toDayId\":5,\"toTick\":5,"
            + "\"fillIds\":[],\"expiredOrderIds\":[]}";
    LiveRuntimeClientV1.Transport transport =
        transport(
            requests,
            envelope("APPLIED", result, 8L, 5L, 5L, NEXT_STATE_HASH),
            envelope("APPLIED", result, 8L, 5L, 5L, NEXT_STATE_HASH));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      client.advanceTickWithExternalQuotes("tick-8", QUOTES);

      assertEquals(1, requests.size());
      assertTrue(requests.get(0).contains("\"requestId\":\"tick-8\""));
      assertTrue(requests.get(0).contains("\"quotes\":" + QUOTES));
    } finally {
      client.close();
    }
  }

  @Test
  void atomicMarketAdvanceCarriesOptionalFundAndDividendClocks() {
    List<String> requests = new ArrayList<String>();
    String result =
        "{\"requestId\":\"tick-9\",\"replayed\":false,"
            + "\"fromDayId\":5,\"fromTick\":4,\"toDayId\":5,\"toTick\":5,"
            + "\"fillIds\":[],\"expiredOrderIds\":[]}";
    LiveRuntimeClientV1.Transport transport =
        transport(requests, null, envelope("APPLIED", result, 8L, 5L, 5L, NEXT_STATE_HASH));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      client.advanceTickWithExternalQuotes("tick-9", QUOTES, 2L, 1L, 1L);

      assertEquals(1, requests.size());
      assertTrue(requests.get(0).contains("\"fundServiceTick\":2"));
      assertTrue(requests.get(0).contains("\"fundServiceDay\":1"));
      assertTrue(requests.get(0).contains("\"dividendServiceDay\":1"));
      assertTrue(requests.get(0).contains("\"quotes\":" + QUOTES));
    } finally {
      client.close();
    }
  }

  @Test
  void atomicMarketAdvanceRejectsUnpairedFundClockBeforeNative() {
    List<String> requests = new ArrayList<String>();
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize("{}", transport(requests, null, null));
    try {
      assertThrows(
          IllegalArgumentException.class,
          () -> client.advanceTickWithExternalQuotes("tick-10", QUOTES, 2L, null, null));
      assertTrue(requests.isEmpty());
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsNonArrayEnvelopeBeforeCallingNative() {
    List<String> requests = new ArrayList<String>();
    LiveRuntimeClientV1.Transport transport =
        transport(
            requests, envelope("UNCHANGED", "{\"changed\":false}", 7L, 5L, 4L, STATE_HASH), null);
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () -> client.updateExternalQuotes("{\"instrumentId\":\"equity:aaa\"}"));
      assertTrue(requests.isEmpty());
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1.Transport transport(
      List<String> requests, String quoteResponse, String advanceResponse) {
    boolean[] advanced = new boolean[1];
    return (LiveRuntimeClientV1.Transport)
        Proxy.newProxyInstance(
            LiveRuntimeClientV1ExternalQuotesTest.class.getClassLoader(),
            new Class<?>[] {LiveRuntimeClientV1.Transport.class},
            (proxy, method, arguments) -> {
              String name = method.getName();
              if ("initialize".equals(name)) {
                return envelope("INITIALIZED", null, 7L, 5L, 4L, STATE_HASH);
              }
              if ("setExternalQuotes".equals(name)) {
                requests.add((String) arguments[1]);
                return quoteResponse;
              }
              if ("advanceTickWithExternalQuotes".equals(name)) {
                requests.add((String) arguments[1]);
                if (advanceResponse == null) {
                  throw new AssertionError("atomic external quote transport was not expected");
                }
                advanced[0] = true;
                return advanceResponse;
              }
              if ("close".equals(name)) {
                return advanced[0]
                    ? envelope("CLOSED", null, 8L, 5L, 5L, NEXT_STATE_HASH)
                    : envelope("CLOSED", null, 7L, 5L, 4L, STATE_HASH);
              }
              if ("toString".equals(name)) {
                return "ExternalQuotesTransport";
              }
              if ("hashCode".equals(name)) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(name)) {
                return Boolean.valueOf(proxy == arguments[0]);
              }
              throw new UnsupportedOperationException(name);
            });
  }

  private static String envelope(
      String status, String result, long sequence, long day, long tick, String stateHash) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":"
        + day
        + ",\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + tick
        + ",\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
