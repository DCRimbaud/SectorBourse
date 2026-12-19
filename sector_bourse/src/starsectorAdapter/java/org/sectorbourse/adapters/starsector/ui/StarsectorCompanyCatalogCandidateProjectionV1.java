/*
 * 职责：把公开公司目录候选投影请求转发给无状态 Rust ABI64 并映射回目录条目。
 * 边界：只序列化原始目录/身份、校验编号列表和按编号映射，不执行过滤、身份推导或排序。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java 候选算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;

/** 公开公司目录候选的 Starsector Rust 投影。 */
final class StarsectorCompanyCatalogCandidateProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "companyIds", "diagnosticCode")));

  static final StarsectorCompanyCatalogCandidateProjectionV1 INSTANCE =
      new StarsectorCompanyCatalogCandidateProjectionV1(
          SectorBourseNativeBridge::projectCompanyCatalogCandidates);

  private final UnaryOperator<String> nativeCall;

  StarsectorCompanyCatalogCandidateProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  List<CompanyCatalogEntryV1> project(
      CompanyCatalogV1 catalog, Collection<CompanyIdentityV1> identities) {
    Objects.requireNonNull(catalog, "catalog");
    Objects.requireNonNull(identities, "identities");
    if (catalog.entries().isEmpty()) {
      return Collections.emptyList();
    }
    String response = nativeCall.apply(requestJson(catalog, identities));
    List<String> companyIds = parseResponse(response);
    List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>(companyIds.size());
    for (String companyId : companyIds) {
      Optional<CompanyCatalogEntryV1> entry = catalog.findByCompanyId(companyId);
      if (!entry.isPresent()) {
        throw new IllegalStateException(
            "candidate projection returned unknown company " + companyId);
      }
      result.add(entry.get());
    }
    return Collections.unmodifiableList(result);
  }

  static String requestJson(CompanyCatalogV1 catalog, Collection<CompanyIdentityV1> identities) {
    StringBuilder request = new StringBuilder(512).append("{\"catalogEntries\":[");
    int index = 0;
    for (CompanyCatalogEntryV1 entry : catalog.entries()) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"companyId\":")
          .append(quoted(entry.companyId()))
          .append(",\"profileId\":")
          .append(quoted(entry.profileId()))
          .append(",\"sourceModId\":")
          .append(quoted(entry.sourceModId()))
          .append(",\"factionId\":")
          .append(quoted(entry.factionId()))
          .append(",\"categoryId\":")
          .append(quoted(entry.categoryId()))
          .append(",\"runtimeState\":")
          .append(quoted(entry.runtimeState()))
          .append('}');
    }
    request.append("],\"identities\":[");
    index = 0;
    for (CompanyIdentityV1 identity : identities) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"companyId\":")
          .append(quoted(identity.companyId()))
          .append(",\"aggregationKind\":")
          .append(quoted(identity.aggregationKind().name()))
          .append(",\"factionId\":")
          .append(quoted(identity.factionId()))
          .append(",\"normalizedSector\":")
          .append(quoted(identity.normalizedSector()))
          .append(",\"independentMarketId\":")
          .append(
              identity.independentMarketId().isPresent()
                  ? quoted(identity.independentMarketId().get())
                  : "null")
          .append(",\"catalogOrigin\":");
      if (identity.catalogOrigin().isPresent()) {
        CompanyCatalogOriginV1 origin = identity.catalogOrigin().get();
        request
            .append("{\"sourceModId\":")
            .append(quoted(origin.sourceModId()))
            .append(",\"factionId\":")
            .append(quoted(origin.factionId()))
            .append(",\"categoryId\":")
            .append(quoted(origin.categoryId()))
            .append(",\"profileId\":")
            .append(quoted(origin.profileId()))
            .append('}');
      } else {
        request.append("null");
      }
      request.append('}');
    }
    return request.append("]}").toString();
  }

  static List<String> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("candidate projection response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("candidate projection response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("candidate projection fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("candidate projection schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object ids = root.get("companyIds");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || !(ids instanceof List)
          || !((List<?>) ids).isEmpty()) {
        throw new IllegalStateException("candidate projection failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(ids instanceof List)) {
      throw new IllegalStateException("candidate projection success payload is inconsistent");
    }
    List<String> result = new ArrayList<String>();
    Set<String> unique = new LinkedHashSet<String>();
    for (Object value : (List<?>) ids) {
      if (!(value instanceof String) || ((String) value).isEmpty() || !unique.add((String) value)) {
        throw new IllegalStateException("candidate projection returned invalid company ids");
      }
      result.add((String) value);
    }
    return result;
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
