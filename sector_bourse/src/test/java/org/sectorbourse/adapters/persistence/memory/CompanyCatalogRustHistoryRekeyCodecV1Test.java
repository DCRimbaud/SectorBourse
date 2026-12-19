/*
 * 测试职责：验证公司目录 Rust HISTORY 重键协议的请求映射与严格响应解析。
 * 边界：只测试纯值 JSON 和不可变映射，不加载 DLL，不读取或写入存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogRustHistoryRekeyRequestV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustRekeyMappingV1;

class CompanyCatalogRustHistoryRekeyCodecV1Test {
  private static final String HASH_A = repeat('a');
  private static final String HASH_B = repeat('b');

  @Test
  void encodesCompleteCamelCaseRequestAndRejectsInvalidMappings() {
    Map<String, String> instruments = new TreeMap<String, String>();
    instruments.put("equity:legacy", "eq.portable.target");
    CompanyCatalogRustRekeyMappingV1 mapping =
        mapping(instruments, Collections.<String, String>emptyMap());
    String encoded =
        CompanyCatalogRustHistoryRekeyCodecV1.encodeRequest(
            new CompanyCatalogRustHistoryRekeyRequestV1(
                "{\"fixture\":\"live\"}",
                "{\"fixture\":\"catalog\"}",
                null,
                null,
                null,
                null,
                mapping));
    Map<String, Object> root = StrictJson.parseObject(encoded);
    assertEquals(Long.valueOf(1L), root.get("schemaVersion"));
    assertTrue(root.containsKey("mapping"));

    Map<String, String> duplicate = new TreeMap<String, String>();
    duplicate.put("equity:a", "eq.portable.shared");
    duplicate.put("equity:b", "eq.portable.shared");
    assertThrows(
        IllegalArgumentException.class,
        () -> mapping(duplicate, Collections.<String, String>emptyMap()));

    Map<String, String> chained = new TreeMap<String, String>();
    chained.put("equity:a", "eq.portable.b");
    chained.put("eq.portable.b", "eq.portable.c");
    assertThrows(
        IllegalArgumentException.class,
        () -> mapping(chained, Collections.<String, String>emptyMap()));

    Map<String, String> invalidHash = new TreeMap<String, String>();
    invalidHash.put(HASH_A, HASH_B.toUpperCase(java.util.Locale.ROOT));
    assertThrows(
        IllegalArgumentException.class,
        () -> mapping(Collections.<String, String>emptyMap(), invalidHash));
  }

  @Test
  void decodesSuccessStrictlyAndPreservesNativeFailureDiagnostic() {
    String success =
        "{\"schemaVersion\":1,\"status\":\"REKEYED\",\"historyEncodingVersion\":1,"
            + "\"liveRuntimeJson\":\"live\",\"liveRuntimeStateHash\":\""
            + HASH_A
            + "\"}";
    CompanyCatalogRustHistoryRekeyCodecV1.DecodedResponseV1 decoded =
        CompanyCatalogRustHistoryRekeyCodecV1.decodeResponse(success);
    assertEquals(1, decoded.historyEncodingVersion());
    assertEquals("live", decoded.liveRuntimeJson());
    assertEquals(HASH_A, decoded.liveRuntimeStateHash());
    assertTrue(!decoded.productCatalogJson().isPresent());

    String unknown = success.substring(0, success.length() - 1) + ",\"unexpected\":\"value\"}";
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeResponse(unknown));

    String error =
        "{\"schemaVersion\":1,\"status\":\"ERROR\","
            + "\"diagnosticCode\":\"SXB-LIVE-COMPANY-REKEY\","
            + "\"diagnostic\":\"missing mapping\"}";
    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeResponse(error));
    assertTrue(failure.getMessage().contains("missing mapping"));
  }

  private static CompanyCatalogRustRekeyMappingV1 mapping(
      Map<String, String> instruments, Map<String, String> impactHashes) {
    return new CompanyCatalogRustRekeyMappingV1(
        instruments,
        Collections.<String, String>emptyMap(),
        impactHashes,
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap(),
        Collections.<String, String>emptyMap());
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
