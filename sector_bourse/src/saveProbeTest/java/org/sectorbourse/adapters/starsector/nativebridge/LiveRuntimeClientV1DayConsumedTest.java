/*
 * 测试职责：验证 ABI39 day-consumed 轻量读取不经过完整 snapshot，并严格校验 fence 与字段。
 * 边界：只使用内存 Transport 与 JSON 响应，不加载 DLL、不启动游戏、不读取存档。
 */

package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveRuntimeClientV1DayConsumedTest {
  private static final String HASH = repeat('a');

  @Test
  void readsLightweightProjectionWithoutCallingSnapshot() throws Exception {
    int[] snapshotCalls = new int[1];
    int[] dayConsumedCalls = new int[1];
    List<String> requests = new ArrayList<String>();
    LiveRuntimeClientV1.Transport transport =
        transport(
            snapshotCalls,
            dayConsumedCalls,
            requests,
            envelope(
                "DAY_CONSUMED",
                "{\"dayConsumed\":["
                    + "{\"instrumentId\":\"equity:aaa\",\"consumedUnits\":140},"
                    + "{\"instrumentId\":\"equity:bbb\",\"consumedUnits\":0}]}",
                7L));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      Map<String, Long> consumed = client.dayConsumedByInstrument();

      assertEquals(Long.valueOf(140L), consumed.get("equity:aaa"));
      assertEquals(Long.valueOf(0L), consumed.get("equity:bbb"));
      assertEquals(0, snapshotCalls[0]);
      assertEquals(1, dayConsumedCalls[0]);
      Map<String, Object> request = StrictJson.parseObject(requests.get(0));
      assertEquals("0000000001", request.get("expectedGeneration"));
      assertEquals(Long.valueOf(7L), request.get("expectedSequence"));
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsAProjectionThatCarriesAFullSnapshot() throws Exception {
    LiveRuntimeClientV1.Transport transport =
        transport(
            new int[1],
            new int[1],
            new ArrayList<String>(),
            envelope("DAY_CONSUMED", "{\"dayConsumed\":[]}", 7L)
                .replace("\"snapshotJson\":null", "\"snapshotJson\":\"{}\""));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      assertThrows(LiveRuntimeClientException.class, () -> client.dayConsumedByInstrument());
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1.Transport transport(
      int[] snapshotCalls,
      int[] dayConsumedCalls,
      List<String> requests,
      String dayConsumedResponse) {
    return (LiveRuntimeClientV1.Transport)
        Proxy.newProxyInstance(
            LiveRuntimeClientV1DayConsumedTest.class.getClassLoader(),
            new Class<?>[] {LiveRuntimeClientV1.Transport.class},
            (proxy, method, arguments) -> {
              String name = method.getName();
              if ("initialize".equals(name)) {
                return envelope("INITIALIZED", null, 7L);
              }
              if ("readDayConsumed".equals(name)) {
                dayConsumedCalls[0]++;
                requests.add((String) arguments[1]);
                return dayConsumedResponse;
              }
              if ("snapshot".equals(name)) {
                snapshotCalls[0]++;
                throw new AssertionError("day-consumed read must not request a full snapshot");
              }
              if ("close".equals(name)) {
                return envelope("CLOSED", null, 7L);
              }
              if ("toString".equals(name)) {
                return "DayConsumedTransport";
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

  private static String envelope(String status, String result, long sequence) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":5,\"tick\":4,\"ledgerTick\":4,"
        + "\"stateHash\":\""
        + HASH
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
