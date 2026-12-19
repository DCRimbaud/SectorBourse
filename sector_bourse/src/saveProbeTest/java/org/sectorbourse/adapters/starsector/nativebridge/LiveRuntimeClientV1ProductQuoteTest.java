/*
 * 测试职责：验证 ABI32 商品报价响应接受 Rust 默认 serde_json 的字典序对象键。
 * 边界：只使用内存 Transport 和严格 JSON 响应，不加载 DLL、不启动游戏、不读取存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LiveRuntimeClientV1ProductQuoteTest {
  private static final String HASH =
      "1111111111111111111111111111111111111111111111111111111111111111";

  @Test
  void acceptsRustSortedProductQuoteFields() {
    String quote =
        "{\"askRaw\":200,\"bidRaw\":100,\"commodityKey\":{\"commodityId\":\"ore\","
            + "\"sourceModId\":\"vanilla\"},\"demandUnits\":7,\"gameDay\":1,"
            + "\"marketCount\":1,\"midRaw\":150,\"sourceHash\":\""
            + HASH
            + "\",\"supplyUnits\":5,\"tick\":0}";
    String result =
        "{\"changedCount\":1,\"matchedCount\":1,\"quotes\":["
            + quote
            + "],\"quoteJson\":\"{}\",\"quoteStateHash\":\""
            + HASH
            + "\",\"changed\":true}";
    String observationBody =
        "{\"catalogStateHash\":\""
            + HASH
            + "\",\"observations\":[{\"marketId\":\"market-a\",\"key\":"
            + "{\"sourceModId\":\"vanilla\",\"commodityId\":\"ore\"},\"gameDay\":1,"
            + "\"tick\":0,\"supplyPriceRaw\":100,\"demandPriceRaw\":200,"
            + "\"supplyUnits\":5,\"demandUnits\":7}]}";
    List<String> requests = new ArrayList<String>();
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.initialize(
            "{}",
            transport(
                envelope("INITIALIZED", null, 0L, HASH),
                envelope("PRODUCT_QUOTES_UPDATED", result, 1L, HASH),
                requests));
    try {
      LiveRuntimeClientV1.ProductQuoteMutationResultV1 parsed =
          client.observeProductQuotes(observationBody, 0L);
      assertEquals(1, parsed.quotes().size());
      assertEquals(100L, parsed.quotes().get(0).bidRaw().longValue());
      assertEquals(200L, parsed.quotes().get(0).askRaw().longValue());
      assertEquals(1, requests.size());
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1.Transport transport(
      String initializeResponse, String observeResponse, List<String> requests) {
    return (LiveRuntimeClientV1.Transport)
        Proxy.newProxyInstance(
            LiveRuntimeClientV1ProductQuoteTest.class.getClassLoader(),
            new Class<?>[] {LiveRuntimeClientV1.Transport.class},
            (proxy, method, arguments) -> {
              String name = method.getName();
              if ("initialize".equals(name)) {
                return initializeResponse;
              }
              if ("observeProductQuotes".equals(name)) {
                requests.add((String) arguments[1]);
                return observeResponse;
              }
              if ("close".equals(name)) {
                return envelope("CLOSED", null, 1L, HASH);
              }
              if ("toString".equals(name)) {
                return "ProductQuoteTransport";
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

  private static String envelope(String status, String result, long sequence, String stateHash) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\"0000000001\",\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":null}";
  }
}
