/*
 * 职责：把公司目录条目与身份转发给无状态 Rust ABI75，并按身份缓存公开主体键。
 * 边界：只序列化原始字段、严格解析结果和执行适配器缓存，不计算类别映射或分组键。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java legacy/catalog 公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;

/** 公司目录公开主体资格的 Starsector Rust 端口。 */
final class StarsectorCompanyCatalogInstrumentEligibilityV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "groupKey", "diagnosticCode")));

  private final String catalogEntriesJson;
  private final UnaryOperator<String> nativeCall;
  private final Map<CompanyIdentityV1, Optional<String>> cache =
      new HashMap<CompanyIdentityV1, Optional<String>>();

  StarsectorCompanyCatalogInstrumentEligibilityV1(CompanyCatalogV1 catalog) {
    this(catalog, SectorBourseNativeBridge::projectCompanyCatalogEligibility);
  }

  StarsectorCompanyCatalogInstrumentEligibilityV1(
      CompanyCatalogV1 catalog, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(catalog, "catalog");
    this.catalogEntriesJson = catalogEntriesJson(catalog);
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  Optional<String> publicGroupKey(CompanyIdentityV1 identity) {
    Objects.requireNonNull(identity, "identity");
    Optional<String> cached = cache.get(identity);
    if (cached != null) {
      return cached;
    }
    String response;
    try {
      response = nativeCall.apply(requestJson(catalogEntriesJson, identity));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company catalog eligibility native call failed", failure);
    }
    Optional<String> projected = parseResponse(response);
    cache.put(identity, projected);
    return projected;
  }

  static String catalogEntriesJson(CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    StringBuilder result = new StringBuilder(512).append('[');
    int index = 0;
    for (CompanyCatalogEntryV1 entry : catalog.entries()) {
      if (index++ > 0) {
        result.append(',');
      }
      result
          .append("{\"factionId\":")
          .append(quoted(entry.factionId()))
          .append(",\"categoryId\":")
          .append(quoted(entry.categoryId()))
          .append(",\"companyId\":")
          .append(quoted(entry.companyId()))
          .append('}');
    }
    return result.append(']').toString();
  }

  static String requestJson(String catalogEntriesJson, CompanyIdentityV1 identity) {
    Objects.requireNonNull(catalogEntriesJson, "catalogEntriesJson");
    Objects.requireNonNull(identity, "identity");
    return "{\"catalogEntries\":"
        + catalogEntriesJson
        + ",\"identity\":{\"companyId\":"
        + quoted(identity.companyId())
        + ",\"factionId\":"
        + quoted(identity.factionId())
        + ",\"normalizedSector\":"
        + quoted(identity.normalizedSector())
        + "}}";
  }

  static Optional<String> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("company catalog eligibility response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company catalog eligibility response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("company catalog eligibility fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("company catalog eligibility schema is unsupported");
    }
    Object status = root.get("status");
    Object groupKey = root.get("groupKey");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || groupKey != null) {
        throw new IllegalStateException("company catalog eligibility failure payload is invalid");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if ("ABSENT".equals(status)) {
      if (groupKey != null || diagnostic != null) {
        throw new IllegalStateException("company catalog eligibility absence payload is invalid");
      }
      return Optional.empty();
    }
    if (!"PUBLIC".equals(status)
        || diagnostic != null
        || !(groupKey instanceof String)
        || ((String) groupKey).trim().isEmpty()) {
      throw new IllegalStateException("company catalog eligibility public payload is invalid");
    }
    return Optional.of((String) groupKey);
  }

  private static String quoted(String value) {
    StringBuilder output = new StringBuilder(value.length() + 2).append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (character < 0x20) {
            output.append(
                String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(character)));
          } else {
            output.append(character);
          }
      }
    }
    return output.append('"').toString();
  }
}
