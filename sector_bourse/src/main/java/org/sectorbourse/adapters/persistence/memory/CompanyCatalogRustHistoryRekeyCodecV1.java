/*
 * 职责：编码公司目录 Rust HISTORY 重键请求，并严格解析原生成功或失败响应。
 * 边界：只处理公开值型 JSON 协议，不加载 DLL、不读取存档、不发布状态。
 * 失败语义：重复或未知字段、错误状态、缺失配对字段、非法哈希或非规范诊断全部拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.contracts.company.CompanyCatalogRustHistoryRekeyRequestV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustRekeyMappingV1;

/** 公司目录 Rust HISTORY 重键协议的严格协议编解码器。 */
public final class CompanyCatalogRustHistoryRekeyCodecV1 {
  /** 请求与成功响应的协议 schema。 */
  public static final int SCHEMA_VERSION = 1;

  private static final String DIAGNOSTIC_CODE = "SXB-LIVE-COMPANY-REKEY";

  private CompanyCatalogRustHistoryRekeyCodecV1() {}

  /**
   * 编码严格 camelCase 请求 JSON。
   *
   * @param request 不可变重键请求
   * @return Rust 操作 56 可解码的请求文本
   */
  public static String encodeRequest(CompanyCatalogRustHistoryRekeyRequestV1 request) {
    Objects.requireNonNull(request, "request");
    StringBuilder result = new StringBuilder(request.liveRuntimeJson().length() + 4096);
    result.append('{');
    appendLong(result, "schemaVersion", SCHEMA_VERSION, true);
    appendString(result, "liveRuntimeJson", request.liveRuntimeJson(), false);
    appendOptionalString(result, "productCatalogJson", request.productCatalogJson());
    appendOptionalString(result, "productQuoteJson", request.productQuoteJson());
    appendOptionalString(result, "fundBookJson", request.fundBookJson());
    appendOptionalString(result, "fundRuntimeJson", request.fundRuntimeJson());
    appendOptionalString(result, "dividendRuntimeJson", request.dividendRuntimeJson());
    appendKey(result, "mapping", false);
    appendMapping(result, request.mapping());
    result.append('}');
    return result.toString();
  }

  /**
   * 严格解析 Rust 操作 56 的成功响应；失败响应转换为带稳定诊断的异常。
   *
   * @param source 原生层响应 JSON
   * @return 已按字段集合与配对规则验证的成功响应
   */
  public static DecodedResponseV1 decodeResponse(String source) {
    Objects.requireNonNull(source, "source");
    Map<String, Object> root = StrictJson.parseObject(source);
    int schemaVersion = intField(root, "schemaVersion");
    if (schemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY response schemaVersion is unsupported: " + schemaVersion);
    }
    String status = stringField(root, "status");
    if ("ERROR".equals(status)) {
      requireExactKeys(
          root,
          keys("schemaVersion", "status", "diagnosticCode", "diagnostic"),
          "company catalog Rust HISTORY error response");
      String diagnosticCode = stringField(root, "diagnosticCode");
      String diagnostic = stringField(root, "diagnostic");
      if (!DIAGNOSTIC_CODE.equals(diagnosticCode)
          || diagnostic.isEmpty()
          || diagnostic.length() > 4096) {
        throw new IllegalArgumentException(
            "company catalog Rust HISTORY error diagnostic is malformed");
      }
      throw new IllegalStateException(
          "native Rust HISTORY company rekey failed: " + diagnosticCode + ": " + diagnostic);
    }
    if (!"REKEYED".equals(status)) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY response status is unsupported: " + status);
    }

    Set<String> expectedKeys =
        keys(
            "schemaVersion",
            "status",
            "historyEncodingVersion",
            "liveRuntimeJson",
            "liveRuntimeStateHash");
    addIfPresent(root, expectedKeys, "productCatalogJson");
    addIfPresent(root, expectedKeys, "productCatalogStateHash");
    addIfPresent(root, expectedKeys, "productQuoteJson");
    addIfPresent(root, expectedKeys, "fundBookJson");
    addIfPresent(root, expectedKeys, "fundRuntimeJson");
    addIfPresent(root, expectedKeys, "dividendRuntimeJson");
    addIfPresent(root, expectedKeys, "dividendRuntimeStateHash");
    requireExactKeys(root, expectedKeys, "company catalog Rust HISTORY response");

    int historyEncodingVersion = intField(root, "historyEncodingVersion");
    if (historyEncodingVersion < 1 || historyEncodingVersion > 6) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY historyEncodingVersion is unsupported");
    }
    String liveRuntimeJson = nonEmptyStringField(root, "liveRuntimeJson");
    String liveRuntimeStateHash = sha256StringField(root, "liveRuntimeStateHash");
    String productCatalogJson = optionalStringField(root, "productCatalogJson");
    String productCatalogStateHash = optionalStringField(root, "productCatalogStateHash");
    if ((productCatalogJson == null) != (productCatalogStateHash == null)) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY product catalog payload and hash must be paired");
    }
    if (productCatalogStateHash != null) {
      requireSha256(productCatalogStateHash, "productCatalogStateHash");
    }
    String productQuoteJson = optionalStringField(root, "productQuoteJson");
    if (productQuoteJson != null && productCatalogJson == null) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY product quotes require a product catalog");
    }
    String fundBookJson = optionalStringField(root, "fundBookJson");
    String fundRuntimeJson = optionalStringField(root, "fundRuntimeJson");
    String dividendRuntimeJson = optionalStringField(root, "dividendRuntimeJson");
    String dividendRuntimeStateHash = optionalStringField(root, "dividendRuntimeStateHash");
    if ((dividendRuntimeJson == null) != (dividendRuntimeStateHash == null)) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY dividend payload and hash must be paired");
    }
    if (dividendRuntimeStateHash != null) {
      requireSha256(dividendRuntimeStateHash, "dividendRuntimeStateHash");
    }
    if (fundRuntimeJson != null && fundBookJson == null) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY fund runtime must carry its derived fund book");
    }
    if ((fundBookJson != null || fundRuntimeJson != null || dividendRuntimeJson != null)
        && (productCatalogJson == null || productQuoteJson == null)) {
      throw new IllegalArgumentException(
          "company catalog Rust HISTORY fund or dividend state requires product state");
    }
    return new DecodedResponseV1(
        historyEncodingVersion,
        liveRuntimeJson,
        liveRuntimeStateHash,
        productCatalogJson,
        productCatalogStateHash,
        productQuoteJson,
        fundBookJson,
        fundRuntimeJson,
        dividendRuntimeJson,
        dividendRuntimeStateHash);
  }

  private static void appendMapping(
      StringBuilder result, CompanyCatalogRustRekeyMappingV1 mapping) {
    result.append('{');
    appendMap(result, "instrumentIds", mapping.instrumentIds(), true);
    appendMap(result, "companyIds", mapping.companyIds(), false);
    appendMap(result, "impactStateHashes", mapping.impactStateHashes(), false);
    appendMap(result, "participantOpenInputHashes", mapping.participantOpenInputHashes(), false);
    appendMap(result, "positionPayloadHashes", mapping.positionPayloadHashes(), false);
    appendMap(result, "terminationPlanIds", mapping.terminationPlanIds(), false);
    appendMap(result, "terminationQuoteIds", mapping.terminationQuoteIds(), false);
    appendMap(result, "terminationQuoteHashes", mapping.terminationQuoteHashes(), false);
    appendMap(
        result, "terminationCompanyStateHashes", mapping.terminationCompanyStateHashes(), false);
    appendMap(
        result,
        "terminationMarketEvidenceHashes",
        mapping.terminationMarketEvidenceHashes(),
        false);
    appendMap(
        result, "terminationBatchIdentityHashes", mapping.terminationBatchIdentityHashes(), false);
    result.append('}');
  }

  private static void appendMap(
      StringBuilder result, String key, Map<String, String> values, boolean first) {
    appendKey(result, key, first);
    result.append('{');
    boolean firstEntry = true;
    for (Map.Entry<String, String> entry : values.entrySet()) {
      appendString(result, entry.getKey(), entry.getValue(), firstEntry);
      firstEntry = false;
    }
    result.append('}');
  }

  private static void appendOptionalString(StringBuilder result, String key, String value) {
    if (value != null) {
      appendString(result, key, value, false);
    }
  }

  private static void appendLong(StringBuilder result, String key, long value, boolean first) {
    appendKey(result, key, first);
    result.append(value);
  }

  private static void appendString(StringBuilder result, String key, String value, boolean first) {
    appendKey(result, key, first);
    appendJsonString(result, value);
  }

  private static void appendKey(StringBuilder result, String key, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendJsonString(result, key);
    result.append(':');
  }

  private static void appendJsonString(StringBuilder result, String value) {
    Objects.requireNonNull(value, "value");
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character == '"' || character == '\\') {
        result.append('\\').append(character);
      } else if (character == '\b') {
        result.append("\\b");
      } else if (character == '\f') {
        result.append("\\f");
      } else if (character == '\n') {
        result.append("\\n");
      } else if (character == '\r') {
        result.append("\\r");
      } else if (character == '\t') {
        result.append("\\t");
      } else if (character < 0x20) {
        result.append("\\u00");
        result.append(Character.forDigit((character >>> 4) & 0xf, 16));
        result.append(Character.forDigit(character & 0xf, 16));
      } else {
        result.append(character);
      }
    }
    result.append('"');
  }

  private static int intField(Map<String, Object> object, String key) {
    Object value = object.get(key);
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(key + " must be an integer");
    }
    long number = ((Long) value).longValue();
    if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(key + " is outside integer range");
    }
    return (int) number;
  }

  private static String stringField(Map<String, Object> object, String key) {
    return requireString(object.get(key), key);
  }

  private static String nonEmptyStringField(Map<String, Object> object, String key) {
    String value = stringField(object, key);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(key + " must not be empty");
    }
    return value;
  }

  private static String sha256StringField(Map<String, Object> object, String key) {
    String value = stringField(object, key);
    requireSha256(value, key);
    return value;
  }

  private static String optionalStringField(Map<String, Object> object, String key) {
    if (!object.containsKey(key)) {
      return null;
    }
    return nonEmptyStringField(object, key);
  }

  private static String requireString(Object value, String key) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(key + " must be a string");
    }
    return (String) value;
  }

  private static void requireSha256(String value, String key) {
    if (value.length() != 64) {
      throw new IllegalArgumentException(key + " must be lower-case SHA-256");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(key + " must be lower-case SHA-256");
      }
    }
  }

  private static void requireExactKeys(
      Map<String, Object> object, Set<String> expected, String label) {
    if (object.size() != expected.size() || !object.keySet().equals(expected)) {
      Set<String> missing = new HashSet<String>(expected);
      missing.removeAll(object.keySet());
      Set<String> unknown = new HashSet<String>(object.keySet());
      unknown.removeAll(expected);
      throw new IllegalArgumentException(
          label + " schema mismatch, missing=" + missing + ", unknown=" + unknown);
    }
  }

  private static void addIfPresent(Map<String, Object> object, Set<String> expected, String key) {
    if (object.containsKey(key)) {
      expected.add(key);
    }
  }

  private static Set<String> keys(String... values) {
    return new HashSet<String>(Arrays.asList(values));
  }

  /** 已严格解析的操作 56 成功响应。 */
  public static final class DecodedResponseV1 {
    private final int historyEncodingVersion;
    private final String liveRuntimeJson;
    private final String liveRuntimeStateHash;
    private final String productCatalogJson;
    private final String productCatalogStateHash;
    private final String productQuoteJson;
    private final String fundBookJson;
    private final String fundRuntimeJson;
    private final String dividendRuntimeJson;
    private final String dividendRuntimeStateHash;

    private DecodedResponseV1(
        int historyEncodingVersion,
        String liveRuntimeJson,
        String liveRuntimeStateHash,
        String productCatalogJson,
        String productCatalogStateHash,
        String productQuoteJson,
        String fundBookJson,
        String fundRuntimeJson,
        String dividendRuntimeJson,
        String dividendRuntimeStateHash) {
      this.historyEncodingVersion = historyEncodingVersion;
      this.liveRuntimeJson = liveRuntimeJson;
      this.liveRuntimeStateHash = liveRuntimeStateHash;
      this.productCatalogJson = productCatalogJson;
      this.productCatalogStateHash = productCatalogStateHash;
      this.productQuoteJson = productQuoteJson;
      this.fundBookJson = fundBookJson;
      this.fundRuntimeJson = fundRuntimeJson;
      this.dividendRuntimeJson = dividendRuntimeJson;
      this.dividendRuntimeStateHash = dividendRuntimeStateHash;
    }

    public int historyEncodingVersion() {
      return historyEncodingVersion;
    }

    public String liveRuntimeJson() {
      return liveRuntimeJson;
    }

    public String liveRuntimeStateHash() {
      return liveRuntimeStateHash;
    }

    public Optional<String> productCatalogJson() {
      return Optional.ofNullable(productCatalogJson);
    }

    public Optional<String> productCatalogStateHash() {
      return Optional.ofNullable(productCatalogStateHash);
    }

    public Optional<String> productQuoteJson() {
      return Optional.ofNullable(productQuoteJson);
    }

    public Optional<String> fundBookJson() {
      return Optional.ofNullable(fundBookJson);
    }

    public Optional<String> fundRuntimeJson() {
      return Optional.ofNullable(fundRuntimeJson);
    }

    public Optional<String> dividendRuntimeJson() {
      return Optional.ofNullable(dividendRuntimeJson);
    }

    public Optional<String> dividendRuntimeStateHash() {
      return Optional.ofNullable(dividendRuntimeStateHash);
    }
  }
}
