/*
 * 测试职责：验证 ABI132/133 的严格响应解析、只读/写入 observation 语义和公开事件 DTO 映射。
 * 边界：仅使用内存 Transport 与严格 JSON，不加载 DLL、不启动游戏、不读取存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveRuntimeClientV1PublicEventTest {
  private static final String STATE_A = repeat('a');
  private static final String STATE_B = repeat('b');
  private static final String EVENT_HASH = repeat('c');
  private static final String STORE_HASH = repeat('d');

  @Test
  void recordAdvancesOnlyForCommittedPublicFacts() {
    EventTransport transport = new EventTransport();
    transport.recordResponse =
        envelope(
            "PUBLIC_EVENT_RECORDED",
            1L,
            STATE_B,
            "{\"schemaVersion\":1,\"outcome\":\"ADDED\",\"sourceHash\":\""
                + EVENT_HASH
                + "\",\"eventCount\":1,\"publicEventsStateHash\":\""
                + STORE_HASH
                + "\"}");
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      LiveRuntimeClientV1.PublicEventRecordResultV1 added =
          client.recordPublicEvent("{\"schemaVersion\":1}");
      assertEquals("ADDED", added.outcome());
      assertEquals(EVENT_HASH, added.sourceHash());
      assertEquals(1L, added.eventCount());
      assertEquals(STORE_HASH, added.publicEventsStateHash());
      assertEquals(1L, client.observation().sequence());
      assertEquals(STATE_B, client.observation().stateHash());
      assertEquals("{\"schemaVersion\":1}", transport.lastRecordRequest);

      transport.recordResponse =
          envelope(
              "PUBLIC_EVENT_OBSERVED",
              1L,
              STATE_B,
              "{\"schemaVersion\":1,\"outcome\":\"DUPLICATE\",\"sourceHash\":\""
                  + EVENT_HASH
                  + "\",\"eventCount\":1,\"publicEventsStateHash\":\""
                  + STORE_HASH
                  + "\"}");
      LiveRuntimeClientV1.PublicEventRecordResultV1 duplicate =
          client.recordPublicEvent("{\"schemaVersion\":1}");
      assertEquals("DUPLICATE", duplicate.outcome());
      assertEquals(1L, client.observation().sequence());
      assertEquals(STATE_B, client.observation().stateHash());
    } finally {
      client.close();
    }
  }

  @Test
  void readParsesWindowAndLeavesObservationUnchanged() {
    EventTransport transport = new EventTransport();
    transport.readResponse =
        envelope(
            "PUBLIC_EVENTS_READ",
            0L,
            STATE_A,
            "{\"schemaVersion\":1,\"currentDay\":10,\"events\":[{"
                + "\"sourceHash\":\""
                + EVENT_HASH
                + "\",\"gameDay\":10,\"signalEligible\":true,"
                + "\"eventType\":\"listener.player_market_transaction\","
                + "\"eventId\":\"event-a\",\"stage\":\"signal_attention\","
                + "\"marketId\":\"market-a\",\"factionId\":\"hegemony\","
                + "\"relatedCommodityIds\":[\"food\"],\"priceUpdates\":[{"
                + "\"sourceHash\":\""
                + repeat('e')
                + "\",\"marketId\":\"market-a\",\"commodityId\":\"food\","
                + "\"state\":\"EXPENSIVE\",\"supplyPriceRaw\":100,"
                + "\"demandPriceRaw\":null,\"demandRaw\":50,"
                + "\"availableRaw\":10,\"timestamp\":44}]}],"
                + "\"eventCount\":1,\"publicEventsStateHash\":\""
                + STORE_HASH
                + "\"}");
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      LiveRuntimeClientV1.PublicEventsReadResultV1 read = client.readPendingPublicEvents(10L);
      assertEquals(10L, read.currentDay());
      assertEquals(1L, read.eventCount());
      assertEquals(STORE_HASH, read.publicEventsStateHash());
      assertEquals(1, read.events().size());
      LiveRuntimeClientV1.PublicEventFactV1 fact = read.events().get(0);
      assertEquals("event-a", fact.eventId());
      assertEquals(1, fact.priceUpdates().size());
      assertEquals(OptionalLong.of(100L), fact.priceUpdates().get(0).supplyPriceRaw());
      assertEquals(OptionalLong.empty(), fact.priceUpdates().get(0).demandPriceRaw());
      assertEquals(0L, client.observation().sequence());
      assertEquals(STATE_A, client.observation().stateHash());
      assertEquals(10L, StrictJson.parseObject(transport.lastReadRequest).get("currentDay"));
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsOutOfWindowOrMalformedFactsWithoutMutatingObservation() {
    EventTransport transport = new EventTransport();
    transport.readResponse =
        envelope(
            "PUBLIC_EVENTS_READ",
            0L,
            STATE_A,
            "{\"schemaVersion\":1,\"currentDay\":10,\"events\":[{"
                + "\"sourceHash\":\""
                + EVENT_HASH
                + "\",\"gameDay\":8,\"signalEligible\":true,"
                + "\"eventType\":\"x\",\"eventId\":\"event-a\",\"stage\":\"\","
                + "\"marketId\":\"\",\"factionId\":\"\","
                + "\"relatedCommodityIds\":[],\"priceUpdates\":[]}],"
                + "\"eventCount\":1,\"publicEventsStateHash\":\""
                + STORE_HASH
                + "\"}");
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize("{}", transport);
    try {
      assertThrows(LiveRuntimeClientException.class, () -> client.readPendingPublicEvents(10L));
      assertEquals(0L, client.observation().sequence());
      assertEquals(STATE_A, client.observation().stateHash());
    } finally {
      client.close();
    }
  }

  private static String envelope(String status, long sequence, String stateHash, String result) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":0,\"tick\":0,\"ledgerTick\":0,"
        + "\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private static final class EventTransport implements LiveRuntimeClientV1.Transport {
    private long sequence;
    private String stateHash = STATE_A;
    private String recordResponse;
    private String readResponse;
    private String lastRecordRequest;
    private String lastReadRequest;

    @Override
    public String initialize(String requestJson) {
      sequence = 0L;
      stateHash = STATE_A;
      return envelope("INITIALIZED", sequence, stateHash, "{}");
    }

    @Override
    public String recordPublicEvent(long handleId, String requestJson) {
      lastRecordRequest = requestJson;
      String response = recordResponse;
      if (response.contains("\"PUBLIC_EVENT_RECORDED\"")) {
        sequence = 1L;
        stateHash = STATE_B;
      }
      return response;
    }

    @Override
    public String readPendingPublicEvents(long handleId, String requestJson) {
      lastReadRequest = requestJson;
      return readResponse;
    }

    @Override
    public String preview(long handleId, String requestJson) {
      throw new AssertionError("preview must not be called");
    }

    @Override
    public String submit(long handleId, String requestJson) {
      throw new AssertionError("submit must not be called");
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      throw new AssertionError("cancel must not be called");
    }

    @Override
    public String restore(String requestJson) {
      throw new AssertionError("restore must not be called");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      throw new AssertionError("readView must not be called");
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      throw new AssertionError("readRisk must not be called");
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      throw new AssertionError("accountSnapshot must not be called");
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      throw new AssertionError("orderSnapshot must not be called");
    }

    @Override
    public String snapshot(long handleId) {
      throw new AssertionError("snapshot must not be called");
    }

    @Override
    public String close(long handleId) {
      return envelope("CLOSED", sequence, stateHash, null);
    }
  }
}
