/*
 * 职责：把公司生命周期与指数策略编码为 ABI90 请求，并严格校验 Rust 返回的 ABI24 替换体。
 * 边界：只序列化、协议校验和返回不可变 JSON 文本；不筛选公司、分组、排序、分配权重或命名。
 * 失败语义：Rust 拒绝、未知字段、类型错误或替换体结构不闭合时 fail closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionProjectionPortV1;

/** 产品指数定义规划的 Starsector Rust ABI90 端口。 */
public final class StarsectorProductIndexDefinitionProjectionV1
    implements ProductIndexDefinitionProjectionPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "bodyJson")));
  private static final Set<String> BODY_FIELDS =
      Collections.unmodifiableSet(new LinkedHashSet<String>(Collections.singletonList("indices")));
  private static final Set<String> INDEX_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("indexId", "displayNameKey", "kind", "components")));
  private static final Set<String> COMPONENT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(Arrays.asList("instrumentId", "weightPpm")));
  private static final Set<String> KINDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(Arrays.asList("COMPOSITE", "INDUSTRY", "FACTION_READ_ONLY")));

  /** 生产单例。 */
  public static final StarsectorProductIndexDefinitionProjectionV1 INSTANCE =
      new StarsectorProductIndexDefinitionProjectionV1(
          SectorBourseNativeBridge::planProductIndexDefinitions);

  private final UnaryOperator<String> nativeCall;

  StarsectorProductIndexDefinitionProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public String replacementBody(
      List<CompanyLifecycleStateV1> companies, ProductIndexDefinitionPolicyV1 policy) {
    Objects.requireNonNull(companies, "companies");
    Objects.requireNonNull(policy, "policy");
    String response;
    try {
      response = nativeCall.apply(requestJson(companies, policy));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("product index definition native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      List<CompanyLifecycleStateV1> companies, ProductIndexDefinitionPolicyV1 policy) {
    StringBuilder request =
        new StringBuilder(512)
            .append("{\"policy\":{\"compositeEnabled\":")
            .append(policy.compositeEnabled())
            .append(",\"industryEnabled\":")
            .append(policy.industryEnabled())
            .append(",\"factionReadOnlyEnabled\":")
            .append(policy.factionReadOnlyEnabled())
            .append(",\"minimumGroupComponents\":")
            .append(policy.minimumGroupComponents())
            .append(",\"maximumIndustryIndices\":")
            .append(policy.maximumIndustryIndices())
            .append(",\"maximumFactionIndices\":")
            .append(policy.maximumFactionIndices())
            .append("},\"companies\":[");
    for (int index = 0; index < companies.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      CompanyLifecycleStateV1 company = Objects.requireNonNull(companies.get(index), "company");
      request
          .append("{\"companyId\":")
          .append(quoted(company.identity().companyId()))
          .append(",\"normalizedSector\":")
          .append(quoted(company.identity().normalizedSector()))
          .append(",\"factionId\":")
          .append(quoted(company.identity().factionId()))
          .append(",\"listed\":")
          .append(company.listed())
          .append(",\"marketExistence\":")
          .append(quoted(company.marketExistence().name()))
          .append(",\"instrumentLifecycle\":")
          .append(quoted(company.instrumentLifecycle().name()))
          .append(",\"observationQuality\":")
          .append(quoted(company.observationQuality().name()))
          .append(",\"hasBlockers\":")
          .append(!company.blockers().isEmpty())
          .append(",\"economicFlowProxy\":")
          .append(company.economicFlowProxy())
          .append('}');
    }
    return request.append("]}").toString();
  }

  static String parseResponse(String response) {
    Map<String, Object> root = parseObject(response, "product index definition response");
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("product index response fields are not canonical");
    }
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object body = root.get("bodyJson");
    if ("INVALID_INPUT".equals(status)) {
      if (body != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("product index failure payload is not closed");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PLANNED".equals(status)
        || diagnostic != null
        || !(body instanceof String)
        || ((String) body).trim().isEmpty()) {
      throw new IllegalStateException("product index success payload is invalid");
    }
    validateReplacementBody((String) body);
    return (String) body;
  }

  private static void validateReplacementBody(String body) {
    Map<String, Object> root = parseObject(body, "product index replacement body");
    if (!root.keySet().equals(BODY_FIELDS) || !(root.get("indices") instanceof List)) {
      throw new IllegalStateException("product index replacement body is not canonical");
    }
    for (Object value : (List<?>) root.get("indices")) {
      if (!(value instanceof Map)) {
        throw new IllegalStateException("product index definition entry is invalid");
      }
      Map<?, ?> definition = (Map<?, ?>) value;
      if (!definition.keySet().equals(INDEX_FIELDS)) {
        throw new IllegalStateException("product index definition fields are not canonical");
      }
      requireText(definition.get("indexId"), "indexId");
      requireText(definition.get("displayNameKey"), "displayNameKey");
      String kind = requireText(definition.get("kind"), "kind");
      if (!KINDS.contains(kind)) {
        throw new IllegalStateException("product index definition kind is unknown");
      }
      Object components = definition.get("components");
      if (!(components instanceof List) || ((List<?>) components).isEmpty()) {
        throw new IllegalStateException("product index components are invalid");
      }
      for (Object componentValue : (List<?>) components) {
        if (!(componentValue instanceof Map)) {
          throw new IllegalStateException("product index component entry is invalid");
        }
        Map<?, ?> component = (Map<?, ?>) componentValue;
        if (!component.keySet().equals(COMPONENT_FIELDS)) {
          throw new IllegalStateException("product index component fields are not canonical");
        }
        requireText(component.get("instrumentId"), "instrumentId");
        Object weight = component.get("weightPpm");
        if (!(weight instanceof Long)
            || ((Long) weight).longValue() <= 0L
            || ((Long) weight).longValue() > 1_000_000L) {
          throw new IllegalStateException("product index component weight is invalid");
        }
      }
    }
  }

  private static Map<String, Object> parseObject(String source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(source);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("product index schema is unsupported");
    }
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("product index " + label + " is invalid");
    }
    return (String) value;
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
