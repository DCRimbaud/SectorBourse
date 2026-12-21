/*
 * 职责：验证 ABI32 分红 Java 客户端的严格字段、金额闭合、空 runtime 和命令参数。
 * 边界：使用内存 Transport 和 JSON fixture，不加载 DLL、不启动游戏或读取正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveRuntimeClientV1DividendTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String INITIALIZED = envelope("INITIALIZED", null, 0L);
  private static final String CLOSED = envelope("CLOSED", null, 0L);

  @Test
  void readsAndClosesDividendViewFixture() throws IOException {
    LiveRuntimeClientV1 client = client(resource("/fixtures/dividend-view-v1.json"), null, null);
    try {
      LiveRuntimeClientV1.DividendViewV1 view =
          client.readDividendView(0L, "player").orElseThrow(AssertionError::new);
      assertEquals(2L, view.serviceDay());
      assertEquals("player", view.activeScenario().get());
      assertEquals(1, view.actions().size());
      assertEquals(1, view.claims().size());
      assertEquals(1, view.paymentReceipts().size());
      assertEquals(1, view.paymentItems().size());
      assertEquals(
          LiveRuntimeClientV1.DividendPaymentStatusV1.PARTIALLY_PAID,
          view.paymentReceipts().get(0).status());
      assertEquals(4000L, view.paymentItems().get(0).remainingAmountMinorUnits());
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsReceiptOrItemArithmeticMismatchAndUnknownField() throws IOException {
    String fixture = resource("/fixtures/dividend-view-v1.json");
    assertRejected(
        fixture.replaceFirst(
            "\"remainingAmountMinorUnits\": 4000", "\"remainingAmountMinorUnits\": 3999"));
    assertRejected(
        fixture.replace(
            "\"claimAmountMinorUnits\": 5000",
            "\"claimAmountMinorUnits\": 5000,\"uiForgedAmount\":1"));
  }

  @Test
  void noRuntimeIsTypedEmptyForSnapshotAndView() {
    String empty = envelope("NO_DIVIDEND_RUNTIME", null, 0L);
    LiveRuntimeClientV1 client = client(empty, empty, empty);
    try {
      assertFalse(client.readDividendSnapshot(0L).isPresent());
      assertFalse(client.readDividendView(0L, null).isPresent());
    } finally {
      client.close();
    }
  }

  @Test
  void parsesCanonicalSnapshot() {
    String snapshot =
        envelope(
            "DIVIDEND_RUNTIME_SNAPSHOT",
            "{"
                + "\"runtimeJson\":\"{}\","
                + "\"runtimeStateHash\":\""
                + HASH
                + "\","
                + "\"serviceDay\":4,"
                + "\"runtimeSchemaVersion\":2"
                + "}",
            0L);
    LiveRuntimeClientV1 client = client(null, snapshot, null);
    try {
      LiveRuntimeClientV1.DividendSnapshotViewV1 view =
          client.readDividendSnapshot(0L).orElseThrow(AssertionError::new);
      assertEquals("{}", view.runtimeJson());
      assertEquals(HASH, view.runtimeStateHash());
      assertEquals(4L, view.serviceDay().getAsLong());
      assertEquals(2L, view.runtimeSchemaVersion());
    } finally {
      client.close();
    }
  }

  @Test
  void typedCommandsSendOnlyProtocolFencesAndStrongFields() {
    AtomicReference<String> request = new AtomicReference<String>();
    LiveRuntimeClientV1 client =
        client(
            null,
            null,
            envelope(
                "DIVIDEND_PAYMENT_SETTLED",
                "{"
                    + "\"ledgerStatus\":\"COMMITTED\","
                    + "\"claimId\":\"claim-a\","
                    + "\"paymentAmountMinorUnits\":500,"
                    + "\"runtimeStateHash\":\""
                    + HASH
                    + "\","
                    + "\"serviceDay\":2"
                    + "}",
                1L),
            request);
    try {
      LiveRuntimeClientV1.DividendPaymentSettlementV1 result =
          client.settleDividendPayment("claim-a");
      assertEquals(LiveRuntimeClientV1.DividendLedgerStatusV1.COMMITTED, result.ledgerStatus());
      Map<String, Object> encoded = StrictJson.parseObject(request.get());
      assertEquals("0000000001", encoded.get("expectedGeneration"));
      assertEquals(Long.valueOf(0L), encoded.get("expectedSequence"));
      assertEquals("SETTLE_PAYMENT", encoded.get("kind"));
      assertEquals("claim-a", encoded.get("claimId"));
      assertEquals(4, encoded.size());
      assertFalse(encoded.containsKey("amountMinorUnits"));
      assertFalse(encoded.containsKey("remainingAmountMinorUnits"));
    } finally {
      client.close();
    }
  }

  @Test
  void freezeSerializesNestedSignedPositionsDeterministically() {
    AtomicReference<String> request = new AtomicReference<String>();
    LiveRuntimeClientV1 client =
        client(
            null,
            null,
            envelope(
                "DIVIDEND_COMMAND_APPLIED",
                "{"
                    + "\"receiptHash\":\""
                    + HASH
                    + "\","
                    + "\"claimIds\":[],"
                    + "\"outcome\":\"APPLIED\","
                    + "\"claimCount\":0,"
                    + "\"runtimeStateHash\":\""
                    + HASH
                    + "\","
                    + "\"serviceDay\":0"
                    + "}",
                1L),
            request);
    Map<String, Map<String, Long>> positions = new LinkedHashMap<String, Map<String, Long>>();
    positions.put(
        "equity:bbb",
        new LinkedHashMap<String, Long>(Collections.singletonMap("acct-z", Long.valueOf(-2L))));
    positions.put(
        "equity:aaa",
        new LinkedHashMap<String, Long>(Collections.singletonMap("acct-a", Long.valueOf(100L))));
    try {
      client.freezeDividendRecordDay(
          "action-a", 0L, new LiveRuntimeClientV1.DividendPositionSnapshotV1(positions));
      Map<String, Object> encoded = StrictJson.parseObject(request.get());
      assertEquals("FREEZE_RECORD_DAY", encoded.get("kind"));
      assertEquals("action-a", encoded.get("actionId"));
      assertEquals(Long.valueOf(0L), encoded.get("recordDay"));
      @SuppressWarnings("unchecked")
      Map<String, Object> frozen = (Map<String, Object>) encoded.get("positions");
      assertEquals("[equity:aaa, equity:bbb]", frozen.keySet().toString());
      @SuppressWarnings("unchecked")
      Map<String, Object> aaa = (Map<String, Object>) frozen.get("equity:aaa");
      assertEquals(Long.valueOf(100L), aaa.get("acct-a"));
    } finally {
      client.close();
    }
  }

  @Test
  void monthlyReportClaimSerializesRawPositionsAndParsesDeferredProjection() {
    AtomicReference<String> request = new AtomicReference<String>();
    String response =
        envelope(
            "UNCHANGED",
            "{"
                + "\"reportingDay\":29,"
                + "\"period\":0,"
                + "\"writeReport\":false,"
                + "\"outcome\":\"DEFERRED\","
                + "\"policyVersion\":\"monthly-dividend-value-yield-v1\","
                + "\"monthlyYieldPpm\":1000,"
                + "\"lines\":[{"
                + "\"instrumentId\":\"equity:aaa\","
                + "\"signedUnits\":10000,"
                + "\"cleanMarkRaw\":10000000,"
                + "\"amountMinorUnits\":100000000,"
                + "\"payable\":false"
                + "}],"
                + "\"totalIncomeMinorUnits\":100000000,"
                + "\"totalUpkeepMinorUnits\":0,"
                + "\"netMinorUnits\":100000000,"
                + "\"runtimeStateHash\":\""
                + HASH
                + "\","
                + "\"serviceDay\":0"
                + "}",
            0L);
    LiveRuntimeClientV1 client = client(null, null, response, request);
    try {
      Map<String, Long> positions = new LinkedHashMap<String, Long>();
      positions.put("equity:bbb", Long.valueOf(0L));
      positions.put("equity:aaa", Long.valueOf(10_000L));
      Map<String, org.sectorbourse.contracts.market.Price> marks =
          new LinkedHashMap<String, org.sectorbourse.contracts.market.Price>();
      marks.put("equity:aaa", org.sectorbourse.contracts.market.Price.ofRaw(10_000_000L));
      org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1 claim =
          client.claimMonthlyReportDividendIncome(29L, false, "player", positions, marks);
      assertEquals(
          org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1.OutcomeV1.DEFERRED,
          claim.outcome());
      assertFalse(claim.writeReport());
      assertEquals(29L, claim.reportingDay());
      assertEquals(0L, claim.period());
      assertEquals(1, claim.lines().size());
      assertEquals(100_000_000L, claim.lines().get(0).amount().minorUnits());
      Map<String, Object> encoded = StrictJson.parseObject(request.get());
      assertEquals("CLAIM_MONTHLY_REPORT_INCOME", encoded.get("kind"));
      assertEquals(Long.valueOf(29L), encoded.get("gameDay"));
      assertEquals(Boolean.FALSE, encoded.get("monthBoundaryObserved"));
      assertEquals("player", encoded.get("accountId"));
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> signedUnits =
          (List<Map<String, Object>>) encoded.get("signedUnits");
      assertEquals("equity:aaa", signedUnits.get(0).get("instrumentId"));
      assertEquals("equity:bbb", signedUnits.get(1).get("instrumentId"));
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> cleanMarks = (List<Map<String, Object>>) encoded.get("cleanMarks");
      assertEquals(Long.valueOf(10_000_000L), cleanMarks.get(0).get("priceRaw"));
    } finally {
      client.close();
    }
  }

  @Test
  void unchangedCommandKeepsObservationAndExplicitStatus() {
    String response =
        envelope(
            "UNCHANGED",
            "{"
                + "\"actionId\":\"action-a\","
                + "\"status\":\"ANNOUNCED\","
                + "\"outcome\":\"APPLIED\","
                + "\"runtimeStateHash\":\""
                + HASH
                + "\","
                + "\"serviceDay\":0"
                + "}",
            0L);
    LiveRuntimeClientV1 client = client(null, null, response, null);
    try {
      LiveRuntimeClientV1.DividendActionMutationV1 result = client.cancelDividendAction("action-a");
      assertEquals(LiveRuntimeClientV1.MutationStatusV1.UNCHANGED, result.status());
      assertEquals(0L, result.observation().sequence());
    } finally {
      client.close();
    }
  }

  private static void assertRejected(String dividendViewResponse) {
    LiveRuntimeClientV1 client = client(dividendViewResponse, null, null);
    try {
      assertThrows(LiveRuntimeClientException.class, () -> client.readDividendView(0L, "player"));
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1 client(
      String viewResponse, String snapshotResponse, String commandResponse) {
    return client(viewResponse, snapshotResponse, commandResponse, null);
  }

  private static LiveRuntimeClientV1 client(
      String viewResponse,
      String snapshotResponse,
      String commandResponse,
      AtomicReference<String> capturedRequest) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientV1DividendTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  switch (method.getName()) {
                    case "initialize":
                      return INITIALIZED;
                    case "readDividendView":
                      return viewResponse;
                    case "readDividendSnapshot":
                      return snapshotResponse;
                    case "dividendCommand":
                      if (capturedRequest != null) {
                        capturedRequest.set((String) arguments[1]);
                      }
                      return commandResponse;
                    case "close":
                      return commandResponse != null
                              && commandResponse.contains("\"status\":\"DIVIDEND_")
                              && !commandResponse.contains("\"status\":\"UNCHANGED\"")
                          ? envelope("CLOSED", null, 1L)
                          : CLOSED;
                    case "toString":
                      return "DividendTransport";
                    case "hashCode":
                      return Integer.valueOf(System.identityHashCode(proxy));
                    case "equals":
                      return Boolean.valueOf(proxy == arguments[0]);
                    default:
                      throw new UnsupportedOperationException(method.getName());
                  }
                });
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static String envelope(String status, String result, long sequence) {
    return "{"
        + "\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":1,\"tick\":5,\"ledgerTick\":5,"
        + "\"stateHash\":\""
        + HASH
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null"
        + "}";
  }

  private static String resource(String path) throws IOException {
    try (InputStream input = LiveRuntimeClientV1DividendTest.class.getResourceAsStream(path)) {
      if (input == null) {
        throw new IOException("test resource is missing: " + path);
      }
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
