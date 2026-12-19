/*
 * 测试职责：验证 ABI32 商品现金 typed client 的字段、fence、request 序列化和无内部 hash 视图。
 * 边界：只使用内存 Transport 与 JSON 响应，不加载 DLL、不启动游戏、不读取正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveRuntimeClientV1CommodityTest {
  private static final String INITIAL_HASH =
      "1111111111111111111111111111111111111111111111111111111111111111";
  private static final String OPEN_HASH =
      "2222222222222222222222222222222222222222222222222222222222222222";
  private static final String MARK_HASH =
      "3333333333333333333333333333333333333333333333333333333333333333";
  private static final String CLOSE_HASH =
      "4444444444444444444444444444444444444444444444444444444444444444";
  private static final String EXPIRY_HASH =
      "5555555555555555555555555555555555555555555555555555555555555555";
  private static final String CATALOG_HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String QUOTE_HASH =
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
  private static final String CONTRACT_ID = "commodity-0123456789abcdef";
  private static final String CONTRACT =
      "{\"contractInstrumentId\":\""
          + CONTRACT_ID
          + "\",\"commodity\":{\"sourceModId\":\"vanilla\",\"commodityId\":\"ore\"},"
          + "\"lastTradeGameDay\":28,\"expiryGameDay\":30,\"multiplierUnits\":100}";

  @Test
  void typedOperationsSerializeOnlyProtocolInputsAndParseCommittedViews() throws Exception {
    List<String> requests = new ArrayList<String>();
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put(
        "previewCommodityOrder",
        envelope("COMMODITY_ORDER_PREVIEWED", previewResult("OPEN"), 0L, INITIAL_HASH));
    responses.put(
        "openCommodityPosition",
        envelope("COMMODITY_POSITION_OPENED", tradeResult("OPEN", "APPLIED"), 1L, OPEN_HASH));
    responses.put(
        "markCommodityContracts",
        envelope(
            "COMMODITY_CONTRACTS_MARKED",
            "{\"schemaVersion\":1,\"status\":\"APPLIED\",\"contractInstrumentIds\":[\""
                + CONTRACT_ID
                + "\"]}",
            2L,
            MARK_HASH));
    responses.put(
        "closeCommodityPosition",
        envelope("COMMODITY_POSITION_CLOSED", tradeResult("CLOSE", "APPLIED"), 3L, CLOSE_HASH));
    responses.put(
        "settleCommodityExpiry",
        envelope("COMMODITY_EXPIRY_SETTLED", expiryResult(), 4L, EXPIRY_HASH));
    responses.put("readCommodityBook", envelope("COMMODITY_BOOK", bookResult(), 4L, EXPIRY_HASH));
    responses.put("close", envelope("CLOSED", null, 4L, EXPIRY_HASH));
    LiveRuntimeClientV1 client = client(responses, requests);
    try {
      LiveRuntimeClientV1.CommodityMarketReferenceV1 initial =
          reference(client.observation(), CATALOG_HASH, QUOTE_HASH);
      LiveRuntimeClientV1.CommodityTradePreviewV1 openPreview =
          client.previewCommodityOpen("acct-a", "vanilla", "ore", 1L, initial);
      assertEquals(LiveRuntimeClientV1.CommodityCashflowKindV1.OPEN, openPreview.kind());
      assertEquals(1_200_120L, openPreview.requiredCash().minorUnits());
      assertEquals(0L, client.observation().sequence());

      LiveRuntimeClientV1.CommodityTradeResultV1 opened =
          client.openCommodityPosition("open-request", "acct-a", "vanilla", "ore", 1L, initial);
      assertEquals(LiveRuntimeClientV1.MutationStatusV1.APPLIED, opened.status());
      assertEquals(1L, client.observation().sequence());

      LiveRuntimeClientV1.CommodityMarkResultV1 marked =
          client.markCommodityContracts(
              Arrays.asList(CONTRACT_ID),
              reference(client.observation(), CATALOG_HASH, QUOTE_HASH));
      assertEquals(2L, client.observation().sequence());
      assertEquals(Arrays.asList(CONTRACT_ID), marked.contractInstrumentIds());

      LiveRuntimeClientV1.CommodityTradeResultV1 closed =
          client.closeCommodityPosition(
              "close-request",
              "acct-a",
              CONTRACT_ID,
              1L,
              reference(client.observation(), CATALOG_HASH, QUOTE_HASH));
      assertEquals(LiveRuntimeClientV1.CommodityCashflowKindV1.CLOSE, closed.kind());
      assertEquals(3L, client.observation().sequence());

      LiveRuntimeClientV1.CommodityExpiryResultV1 settled =
          client.settleCommodityExpiry(
              "expiry-request",
              CONTRACT_ID,
              reference(client.observation(), CATALOG_HASH, QUOTE_HASH));
      assertEquals(1, settled.settlements().size());
      assertEquals(4L, client.observation().sequence());

      LiveRuntimeClientV1.CommodityBookViewV1 book =
          client.readCommodityBook(
              "acct-a", CONTRACT_ID, reference(client.observation(), CATALOG_HASH, QUOTE_HASH));
      assertEquals(1, book.positions().size());
      assertEquals(
          LiveRuntimeClientV1.CommodityPositionSideV1.LONG, book.positions().get(0).side());
      assertEquals(30L, book.expiries().get(0).contract().expiryGameDay());
      assertEquals(
          Arrays.asList(CONTRACT_ID), RustTradingAuthorityV1.commodityMarkContractIds(book));
      assertTrue(RustTradingAuthorityV1.commodityExpiringContractIds(book, 29L).isEmpty());
      assertEquals(
          Arrays.asList(CONTRACT_ID),
          RustTradingAuthorityV1.commodityExpiringContractIds(book, 30L));

      Map<String, Object> previewRequest = StrictJson.parseObject(requests.get(0));
      assertEquals(Long.valueOf(1L), previewRequest.get("schemaVersion"));
      assertEquals(Long.valueOf(1L), previewRequest.get("expectedDayId"));
      assertEquals(Long.valueOf(5L), previewRequest.get("expectedTick"));
      assertEquals(CATALOG_HASH, previewRequest.get("expectedCatalogStateHash"));
      assertEquals("LONG", previewRequest.get("side"));
      assertFalse(previewRequest.containsKey("priceRaw"));
      assertFalse(previewRequest.containsKey("contract"));

      Map<String, Object> openRequest = StrictJson.parseObject(requests.get(1));
      assertEquals("open-request", openRequest.get("requestId"));
      assertEquals("vanilla", ((Map<?, ?>) openRequest.get("commodityKey")).get("sourceModId"));
      assertFalse(openRequest.containsKey("priceRaw"));
      assertFalse(openRequest.containsKey("multiplierUnits"));

      Map<String, Object> closeRequest = StrictJson.parseObject(requests.get(3));
      assertEquals(CONTRACT_ID, closeRequest.get("contractInstrumentId"));
      assertFalse(closeRequest.containsKey("commodityKey"));

      Map<String, Object> readRequest = StrictJson.parseObject(requests.get(5));
      assertEquals("acct-a", readRequest.get("accountId"));
      assertEquals(CONTRACT_ID, readRequest.get("contractInstrumentId"));
    } finally {
      client.close();
    }
  }

  @Test
  void strictResponsesRejectUnknownMissingDuplicateAndShortFields() throws Exception {
    assertPreviewRejected(
        previewResult("OPEN").replaceFirst("\\}$", ",\"sourceHash\":\"" + QUOTE_HASH + "\"}"));
    assertPreviewRejected(previewResult("OPEN").replace("\"feeMinorUnits\":120,", ""));
    assertPreviewRejected(previewResult("OPEN").replaceFirst(",", ",\"side\":\"LONG\","));
    assertPreviewRejected(previewResult("OPEN").replace("\"side\":\"LONG\"", "\"side\":\"SHORT\""));
  }

  @Test
  void nonCanonicalHashAndLegacyTwoXErrorFailClosed() throws Exception {
    LiveRuntimeClientV1 client =
        client(new LinkedHashMap<String, String>(), new ArrayList<String>());
    try {
      assertThrows(
          IllegalArgumentException.class,
          () -> reference(client.observation(), "ABCDEF", QUOTE_HASH));
    } finally {
      client.close();
    }

    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put(
        "openCommodityPosition",
        "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-CONFIG\","
            + "\"diagnostic\":\"commodity opening requires a frozen 100% cash margin policy\","
            + "\"handleId\":1,\"sequence\":0,\"generation\":\"0000000001\","
            + "\"dayId\":1,\"tick\":5,\"ledgerTick\":5,\"stateHash\":\""
            + INITIAL_HASH
            + "\",\"result\":null,\"snapshotJson\":null,"
            + "\"severity\":\"CRITICAL\",\"recoverability\":\"FATAL\","
            + "\"retryable\":false,\"playerMessageKey\":\"sxb.error.ui.recovery_required\","
            + "\"operationId\":\"sxb-op-test-commodity\"}");
    LiveRuntimeClientV1 legacy = client(responses, new ArrayList<String>());
    try {
      LiveRuntimeClientException failure =
          assertThrows(
              LiveRuntimeClientException.class,
              () ->
                  legacy.openCommodityPosition(
                      "legacy-open",
                      "acct-a",
                      "vanilla",
                      "ore",
                      1L,
                      reference(legacy.observation(), CATALOG_HASH, QUOTE_HASH)));
      assertEquals("SXB-LIVE-CONFIG", failure.diagnosticCode());
      assertEquals("FATAL", failure.recoverability());
      assertFalse(failure.isRecoverableCommandFailure());
      assertEquals("sxb-op-test-commodity", failure.operationId());
    } finally {
      legacy.close();
    }
  }

  @Test
  void operationNumbersExposeContinuousAbi32Range() {
    assertEquals(45, SectorBourseNativeBridge.LIVE_OPERATION_PREVIEW_COMMODITY_ORDER);
    assertEquals(46, SectorBourseNativeBridge.LIVE_OPERATION_OPEN_COMMODITY_POSITION);
    assertEquals(47, SectorBourseNativeBridge.LIVE_OPERATION_CLOSE_COMMODITY_POSITION);
    assertEquals(48, SectorBourseNativeBridge.LIVE_OPERATION_MARK_COMMODITY_CONTRACTS);
    assertEquals(49, SectorBourseNativeBridge.LIVE_OPERATION_SETTLE_COMMODITY_EXPIRY);
    assertEquals(50, SectorBourseNativeBridge.LIVE_OPERATION_READ_COMMODITY_BOOK);
  }

  @Test
  void uiFacingCommodityViewsDoNotExposeInternalHashes() {
    assertNoHashMethods(LiveRuntimeClientV1.CommodityTradePreviewV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityTradeResultV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityMarkResultV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityExpiryResultV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityExpirySettlementV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityBookViewV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityBookPositionV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityBookMarkV1.class);
    assertNoHashMethods(LiveRuntimeClientV1.CommodityCashContractViewV1.class);
  }

  private static void assertPreviewRejected(String result) throws Exception {
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put(
        "previewCommodityOrder", envelope("COMMODITY_ORDER_PREVIEWED", result, 0L, INITIAL_HASH));
    LiveRuntimeClientV1 client = client(responses, new ArrayList<String>());
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () ->
              client.previewCommodityOpen(
                  "acct-a",
                  "vanilla",
                  "ore",
                  1L,
                  reference(client.observation(), CATALOG_HASH, QUOTE_HASH)));
    } finally {
      client.close();
    }
  }

  private static void assertNoHashMethods(Class<?> type) {
    for (java.lang.reflect.Method method : type.getMethods()) {
      if (method.getDeclaringClass() == Object.class) {
        continue;
      }
      assertFalse(
          method.getName().toLowerCase(Locale.ROOT).contains("hash"),
          type.getSimpleName() + " exposes internal hash method " + method.getName());
    }
  }

  private static LiveRuntimeClientV1 client(Map<String, String> responses, List<String> requests) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientV1CommodityTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return envelope("INITIALIZED", null, 0L, INITIAL_HASH);
                  }
                  if ("close".equals(name)) {
                    String close = responses.get("close");
                    return close != null ? close : envelope("CLOSED", null, 0L, INITIAL_HASH);
                  }
                  if (name.startsWith("previewCommodity")
                      || name.startsWith("openCommodity")
                      || name.startsWith("closeCommodity")
                      || name.startsWith("markCommodity")
                      || name.startsWith("settleCommodity")
                      || name.startsWith("readCommodity")) {
                    requests.add((String) arguments[1]);
                    String response = responses.get(name);
                    if (response == null) {
                      throw new IllegalStateException("missing commodity response: " + name);
                    }
                    return response;
                  }
                  if ("toString".equals(name)) {
                    return "CommodityTransport";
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

  private static LiveRuntimeClientV1.CommodityMarketReferenceV1 reference(
      LiveRuntimeClientV1.ObservationV1 observation, String catalogStateHash, String quoteStateHash)
      throws Exception {
    Constructor<LiveRuntimeClientV1.CommodityMarketReferenceV1> constructor =
        LiveRuntimeClientV1.CommodityMarketReferenceV1.class.getDeclaredConstructor(
            LiveRuntimeClientV1.ObservationV1.class, String.class, String.class);
    constructor.setAccessible(true);
    try {
      return constructor.newInstance(observation, catalogStateHash, quoteStateHash);
    } catch (InvocationTargetException failure) {
      Throwable cause = failure.getCause();
      if (cause instanceof RuntimeException) {
        throw (RuntimeException) cause;
      }
      if (cause instanceof Error) {
        throw (Error) cause;
      }
      throw failure;
    }
  }

  private static String previewResult(String kind) {
    return "{\"schemaVersion\":1,\"kind\":\""
        + kind
        + "\",\"accountId\":\"acct-a\",\"contract\":"
        + CONTRACT
        + ",\"side\":\"LONG\",\"quantityUnits\":1,\"priceRaw\":12000,"
        + "\"notionalMinorUnits\":1200000,\"feeMinorUnits\":120,"
        + "\"marginDeltaMinorUnits\":1200000,\"realizedPnlMinorUnits\":0,"
        + "\"cashDeltaMinorUnits\":-120,\"availableCashMinorUnits\":5000000,"
        + "\"requiredCashMinorUnits\":1200120,\"sufficientCash\":true}";
  }

  private static String tradeResult(String kind, String status) {
    boolean close = "CLOSE".equals(kind);
    return "{\"schemaVersion\":1,\"status\":\""
        + status
        + "\",\"kind\":\""
        + kind
        + "\",\"accountId\":\"acct-a\",\"contract\":"
        + CONTRACT
        + ",\"side\":\"LONG\",\"quantityUnits\":1,\"priceRaw\":"
        + (close ? "10000" : "12000")
        + ",\"notionalMinorUnits\":"
        + (close ? "1000000" : "1200000")
        + ",\"feeMinorUnits\":120,\"marginDeltaMinorUnits\":"
        + (close ? "-1000000" : "1200000")
        + ",\"realizedPnlMinorUnits\":"
        + (close ? "-200000" : "0")
        + ",\"cashDeltaMinorUnits\":"
        + (close ? "-200120" : "-120")
        + "}";
  }

  private static String expiryResult() {
    return "{\"schemaVersion\":1,\"status\":\"APPLIED\",\"settlements\":[{"
        + "\"accountId\":\"acct-a\",\"contract\":"
        + CONTRACT
        + ",\"gameDay\":30,\"longQuantityUnits\":1,\"shortQuantityUnits\":0,"
        + "\"cashDeltaMinorUnits\":-200000,\"marginReleaseMinorUnits\":1200000,"
        + "\"realizedPnlMinorUnits\":-200000,\"finalMark\":{"
        + "\"gameDay\":30,\"priceRaw\":10000,\"certifiedAtTick\":5}}]}";
  }

  private static String bookResult() {
    return "{\"schemaVersion\":1,\"positionCount\":1,\"expiryCount\":1,"
        + "\"positions\":[{\"accountId\":\"acct-a\",\"contract\":"
        + CONTRACT
        + ",\"side\":\"LONG\",\"quantityUnits\":1,\"entryPriceRaw\":12000,"
        + "\"openedGameDay\":1,\"initialMarginMinorUnits\":1200000,"
        + "\"maintenanceMarginMinorUnits\":720000,\"lastMark\":null}],"
        + "\"expiries\":[{\"accountId\":\"acct-a\",\"contract\":"
        + CONTRACT
        + ",\"gameDay\":30,\"longQuantityUnits\":1,\"shortQuantityUnits\":0,"
        + "\"cashDeltaMinorUnits\":-200000,\"marginReleaseMinorUnits\":1200000,"
        + "\"realizedPnlMinorUnits\":-200000,\"finalMark\":{"
        + "\"gameDay\":30,\"priceRaw\":10000,\"certifiedAtTick\":5}}],"
        + "\"marks\":[{\"contractInstrumentId\":\""
        + CONTRACT_ID
        + "\",\"gameDay\":30,\"priceRaw\":10000}]}";
  }

  private static String envelope(String status, String result, long sequence, String stateHash) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":1,\"tick\":5,\"ledgerTick\":5,"
        + "\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }
}
