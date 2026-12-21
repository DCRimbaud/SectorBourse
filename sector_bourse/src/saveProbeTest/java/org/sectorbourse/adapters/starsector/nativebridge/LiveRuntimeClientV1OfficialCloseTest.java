/*
 * 测试职责：验证 ABI33 官方收盘历史客户端的严格字段、fence、排序和空结果语义。
 * 边界：只使用内存 Transport 与 JSON 响应，不加载 DLL、不启动游戏、不读取存档。
 */

package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveRuntimeClientV1OfficialCloseTest {
  private static final String HASH = repeat('a');
  private static final String SOURCE_HASH = repeat('b');

  @Test
  void parsesCertifiedHistoryAndSendsOnlyItsReadFence() throws Exception {
    List<String> requests = new ArrayList<String>();
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put(
        "readOfficialCloseHistory",
        envelope("OFFICIAL_CLOSE_HISTORY", result("CERTIFIED_SAMPLES", 1, snapshot(4L)), 4L));
    LiveRuntimeClientV1 client = client(responses, requests);
    try {
      LiveRuntimeClientV1.OfficialCloseHistoryViewV1 history =
          client.readOfficialCloseHistory("equity:a", 5L, 3);

      assertEquals("equity:a", history.instrumentId());
      assertEquals(5L, history.throughGameDay());
      assertEquals(3, history.targetWindowDays());
      assertEquals(1, history.snapshots().size());
      assertEquals(4L, history.snapshots().get(0).gameDay());
      assertEquals(100_000L, history.snapshots().get(0).officialClose().raw());
      assertEquals(3, history.snapshots().get(0).observationCount());
      assertEquals(2L, history.snapshots().get(0).capturedTick());
      assertEquals(9L, history.snapshots().get(0).sourceStateVersion());
      assertEquals(SOURCE_HASH, history.snapshots().get(0).sourceHash());
      assertEquals(4L, client.observation().sequence());

      Map<String, Object> request = StrictJson.parseObject(requests.get(0));
      assertEquals("0000000001", request.get("expectedGeneration"));
      assertEquals(Long.valueOf(4L), request.get("expectedSequence"));
      assertEquals("equity:a", request.get("instrumentId"));
      assertEquals(Long.valueOf(5L), request.get("throughGameDay"));
      assertEquals(Long.valueOf(3L), request.get("targetWindowDays"));
    } finally {
      client.close();
    }
  }

  @Test
  void acceptsExplicitEmptyHistoryWithoutInventingAPrice() throws Exception {
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put(
        "readOfficialCloseHistory",
        envelope("OFFICIAL_CLOSE_HISTORY", result("NO_CERTIFIED_SAMPLES", 0, null), 4L));
    LiveRuntimeClientV1 client = client(responses, new ArrayList<String>());
    try {
      LiveRuntimeClientV1.OfficialCloseHistoryViewV1 history =
          client.readOfficialCloseHistory("equity:a", 5L, 3);
      assertTrue(history.snapshots().isEmpty());
    } finally {
      client.close();
    }
  }

  @Test
  void acceptsWindowLargerThanLegacySixtyFourDayBound() throws Exception {
    List<String> requests = new ArrayList<String>();
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put(
        "readOfficialCloseHistory",
        envelope(
            "OFFICIAL_CLOSE_HISTORY",
            resultForWindow("CERTIFIED_SAMPLES", 1, snapshot(4L), 70),
            4L));
    LiveRuntimeClientV1 client = client(responses, requests);
    try {
      LiveRuntimeClientV1.OfficialCloseHistoryViewV1 history =
          client.readOfficialCloseHistory("equity:a", 5L, 70);
      assertEquals(70, history.targetWindowDays());
      assertEquals(1, history.snapshots().size());
      Map<String, Object> request = StrictJson.parseObject(requests.get(0));
      assertEquals(Long.valueOf(70L), request.get("targetWindowDays"));
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsUnorderedSnapshotsAndCountOrPolicyMismatches() throws Exception {
    assertRejected(result("CERTIFIED_SAMPLES", 1, snapshot(5L)).replace("100000", "-1"));
    assertRejected(result("CERTIFIED_SAMPLES", 2, snapshot(4L)));
    assertRejected(
        result("CERTIFIED_SAMPLES", 1, snapshot(4L))
            .replace("sxb-official-close-tick-median-v1", "unknown-policy"));
    assertRejected(
        result("CERTIFIED_SAMPLES", 1, snapshot(4L)).replace("\"gameDay\":4,", "\"gameDay\":6,"));
  }

  @Test
  void rejectsUnexpectedSnapshotPayloadOnAReadResponse() throws Exception {
    assertEnvelopeRejected(
        envelope("OFFICIAL_CLOSE_HISTORY", result("NO_CERTIFIED_SAMPLES", 0, null), 4L)
            .replace("\"snapshotJson\":null", "\"snapshotJson\":\"{}\""));
  }

  private static void assertRejected(String result) throws Exception {
    assertEnvelopeRejected(envelope("OFFICIAL_CLOSE_HISTORY", result, 4L));
  }

  private static void assertEnvelopeRejected(String response) throws Exception {
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put("readOfficialCloseHistory", response);
    LiveRuntimeClientV1 client = client(responses, new ArrayList<String>());
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () -> client.readOfficialCloseHistory("equity:a", 5L, 3));
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1 client(Map<String, String> responses, List<String> requests) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientV1OfficialCloseTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return envelope("INITIALIZED", null, 4L);
                  }
                  if ("close".equals(name)) {
                    return envelope("CLOSED", null, 4L);
                  }
                  if ("readOfficialCloseHistory".equals(name)) {
                    requests.add((String) arguments[1]);
                    String response = responses.get(name);
                    if (response == null) {
                      throw new IllegalStateException("missing official close response");
                    }
                    return response;
                  }
                  if ("toString".equals(name)) {
                    return "OfficialCloseTransport";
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

  private static String result(String availability, int availableCount, String snapshot) {
    return resultForWindow(availability, availableCount, snapshot, 3);
  }

  private static String resultForWindow(
      String availability, int availableCount, String snapshot, int targetWindowDays) {
    return "{\"policyId\":\"sxb-official-close-tick-median-v1\","
        + "\"policyVersion\":1,\"instrumentId\":\"equity:a\","
        + "\"throughGameDay\":5,\"targetWindowDays\":"
        + targetWindowDays
        + ","
        + "\"availability\":\""
        + availability
        + "\",\"availableCount\":"
        + availableCount
        + ",\"snapshots\":["
        + (snapshot == null ? "" : snapshot)
        + "]}";
  }

  private static String snapshot(long gameDay) {
    return "{\"snapshotId\":\"official-close-4\",\"gameDay\":"
        + gameDay
        + ",\"officialCloseRaw\":100000,\"rawObservationCount\":3,"
        + "\"eligibleObservationCount\":3,\"sourceStateVersion\":9,"
        + "\"capturedTick\":2,\"sourceHash\":\""
        + SOURCE_HASH
        + "\"}";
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
