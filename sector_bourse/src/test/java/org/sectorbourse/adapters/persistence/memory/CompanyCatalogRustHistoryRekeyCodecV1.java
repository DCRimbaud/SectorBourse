/*
 * 职责：编码并严格解析公司目录 Rust HISTORY 重键和生命周期迁移值型协议。
 * 边界：只处理公开值型 JSON 与 DTO，不加载 DLL、不读取存档、不实现迁移公式或发布状态。
 * 失败语义：重复或未知字段、错误状态、缺失配对字段、非法哈希、映射不闭合或非规范诊断全部拒绝。
 * 协议边界：ABI110 快照使用生产 typed camelCase 映射器，不在测试中实现规范快照编解码或哈希重算。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.sectorbourse.application.company.CompanyCatalogLifecycleMigrationV1;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustHistoryRekeyRequestV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustRekeyMappingV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;

/** 公司目录 Rust HISTORY 重键与生命周期迁移协议的严格编解码器。 */
public final class CompanyCatalogRustHistoryRekeyCodecV1 {
  /** 请求与成功响应的协议 schema。 */
  public static final int SCHEMA_VERSION = 1;

  private static final String DIAGNOSTIC_CODE = "SXB-LIVE-COMPANY-REKEY";
  private static final String LIFECYCLE_DIAGNOSTIC_PREFIX = "SXB-COMPANY-MIGRATION-";
  private static final int MAX_DIAGNOSTIC_CHARACTERS = 128;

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

  /**
   * 编码 ABI110 严格 camelCase 生命周期迁移请求。
   *
   * @param source 旧完整生命周期快照
   * @param plan 公司目录迁移计划
   * @return Rust ABI110 可严格解码的请求文本
   */
  public static String encodeLifecycleMigrationRequest(
      CompanyLifecycleSnapshotV1 source, CompanyCatalogMigrationPlanV1 plan) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(plan, "plan");
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    appendLong(result, "schemaVersion", SCHEMA_VERSION, true);
    appendKey(result, "snapshot", false);
    result.append(writeWireJson(source.toAbiWireFields()));
    appendKey(result, "plan", false);
    result.append("{\"items\":[");
    boolean first = true;
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      if (!first) {
        result.append(',');
      }
      appendLifecyclePlanItem(result, item);
      first = false;
    }
    result.append("]}}");
    return result.toString();
  }

  /**
   * 严格解析 ABI110 响应并构造不可变迁移结果。
   *
   * @param source 原生层响应 JSON
   * @return 已校验协议字段、快照哈希和映射闭包的迁移结果
   */
  public static CompanyCatalogLifecycleMigrationV1.ResultV1 decodeLifecycleMigrationResponse(
      String source) {
    Objects.requireNonNull(source, "source");
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(source);
      requireExactKeys(
          root,
          keys(
              "schemaVersion",
              "status",
              "snapshot",
              "snapshotStateHash",
              "stateHashesByLegacyHash",
              "companyIdsByLegacyId",
              "eventHashesByLegacyHash",
              "changedCompanies",
              "changedStates",
              "diagnosticCode"),
          "company catalog lifecycle migration response");
      if (intField(root, "schemaVersion") != SCHEMA_VERSION) {
        throw new IllegalArgumentException(
            "company catalog lifecycle migration response schemaVersion is unsupported");
      }
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company catalog lifecycle migration response is invalid", failure);
    }

    String status;
    try {
      status = stringField(root, "status");
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company catalog lifecycle migration response status is invalid", failure);
    }
    if ("INVALID_INPUT".equals(status)) {
      String diagnosticCode;
      try {
        requireLifecycleInvalidPayloadShape(root);
        diagnosticCode = stringField(root, "diagnosticCode");
        if (diagnosticCode.isEmpty()
            || diagnosticCode.length() > MAX_DIAGNOSTIC_CHARACTERS
            || !diagnosticCode.startsWith(LIFECYCLE_DIAGNOSTIC_PREFIX)) {
          throw new IllegalArgumentException(
              "company catalog lifecycle migration diagnosticCode is malformed");
        }
      } catch (RuntimeException failure) {
        throw new IllegalStateException(
            "company catalog lifecycle migration failure payload is invalid", failure);
      }
      throw new IllegalArgumentException(
          "native Rust company catalog lifecycle migration rejected: " + diagnosticCode);
    }
    if (!"MIGRATED".equals(status)) {
      throw new IllegalStateException(
          "company catalog lifecycle migration response status is unsupported: " + status);
    }
    try {
      return decodeLifecycleMigrationSuccess(root);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "company catalog lifecycle migration success payload is invalid", failure);
    }
  }

  /**
   * 创建只做 DTO 编码、原生调用和严格响应解析的生命周期迁移端口。
   *
   * @param nativeCall 只接收严格 camelCase 请求 JSON 的无状态原生调用
   * @return 显式 Rust 生命周期迁移端口
   */
  public static CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort(
      UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(nativeCall, "nativeCall");
    return (source, plan) ->
        decodeLifecycleMigrationResponse(
            Objects.requireNonNull(
                nativeCall.apply(encodeLifecycleMigrationRequest(source, plan)),
                "native response"));
  }

  private static CompanyCatalogLifecycleMigrationV1.ResultV1 decodeLifecycleMigrationSuccess(
      Map<String, Object> root) {
    if (root.get("diagnosticCode") != null) {
      throw new IllegalArgumentException(
          "company catalog lifecycle migration success must not carry diagnosticCode");
    }
    String snapshotStateHash = sha256StringField(root, "snapshotStateHash");
    Map<String, String> stateHashes =
        lifecycleMapField(root.get("stateHashesByLegacyHash"), "stateHashesByLegacyHash", true);
    Map<String, String> companyIds =
        lifecycleMapField(root.get("companyIdsByLegacyId"), "companyIdsByLegacyId", false);
    Map<String, String> eventHashes =
        lifecycleMapField(root.get("eventHashesByLegacyHash"), "eventHashesByLegacyHash", true);
    int changedCompanies = lifecycleCountField(root, "changedCompanies");
    int changedStates = lifecycleCountField(root, "changedStates");
    CompanyLifecycleSnapshotV1 snapshot =
        CompanyLifecycleSnapshotV1.fromAbiWireFields(
            root.get("snapshot"), "company catalog lifecycle migration snapshot");
    if (!snapshot.stateHash().equals(snapshotStateHash)) {
      throw new IllegalArgumentException(
          "company catalog lifecycle migration snapshot hash is inconsistent");
    }
    validateLifecycleResultClosure(
        snapshot, stateHashes, companyIds, eventHashes, changedCompanies, changedStates);
    return new CompanyCatalogLifecycleMigrationV1.ResultV1(
        snapshot, stateHashes, companyIds, eventHashes, changedCompanies, changedStates);
  }

  private static void appendLifecyclePlanItem(
      StringBuilder result, CompanyCatalogMigrationPlanV1.ItemV1 item) {
    result.append('{');
    appendString(result, "legacyCompanyId", item.legacyCompanyId(), true);
    appendString(result, "status", item.status().name(), false);
    appendKey(result, "alias", false);
    if (item.alias().isPresent()) {
      CompanyCatalogAliasV1 alias = item.alias().get();
      result.append('{');
      appendString(result, "portableCompanyId", alias.portableCompanyId(), true);
      appendString(result, "sourceModId", alias.sourceModId(), false);
      appendString(result, "factionId", alias.factionId(), false);
      appendString(result, "categoryId", alias.categoryId(), false);
      appendString(result, "profileId", alias.profileId(), false);
      result.append('}');
    } else {
      result.append("null");
    }
    appendString(result, "legacyInstrumentId", item.legacyInstrumentId(), false);
    appendString(result, "targetInstrumentId", item.targetInstrumentId(), false);
    result.append('}');
  }

  private static void requireLifecycleInvalidPayloadShape(Map<String, Object> root) {
    if (root.get("snapshot") != null
        || root.get("snapshotStateHash") != null
        || root.get("stateHashesByLegacyHash") != null
        || root.get("companyIdsByLegacyId") != null
        || root.get("eventHashesByLegacyHash") != null
        || root.get("changedCompanies") != null
        || root.get("changedStates") != null) {
      throw new IllegalArgumentException(
          "company catalog lifecycle migration failure payload is inconsistent");
    }
  }

  private static Map<String, String> lifecycleMapField(Object value, String label, boolean sha256) {
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException(label + " must be a JSON object");
    }
    Map<?, ?> raw = (Map<?, ?>) value;
    TreeMap<String, String> ordered = new TreeMap<String, String>();
    String previousKey = null;
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof String)) {
        throw new IllegalArgumentException(label + " entries must be strings");
      }
      String key = (String) entry.getKey();
      String target = (String) entry.getValue();
      if (previousKey != null && previousKey.compareTo(key) >= 0) {
        throw new IllegalArgumentException(label + " keys are not in canonical order");
      }
      validateLifecycleMapValue(key, label, sha256);
      validateLifecycleMapValue(target, label, sha256);
      ordered.put(key, target);
      previousKey = key;
    }
    validateLifecycleMapClosure(ordered, label);
    return Collections.unmodifiableMap(ordered);
  }

  private static void validateLifecycleMapClosure(Map<String, String> values, String label) {
    Map<String, String> targets = new TreeMap<String, String>();
    for (Map.Entry<String, String> entry : values.entrySet()) {
      if (targets.put(entry.getValue(), entry.getKey()) != null) {
        throw new IllegalArgumentException(label + " contains duplicate migration targets");
      }
    }
    for (Map.Entry<String, String> entry : values.entrySet()) {
      String next = values.get(entry.getValue());
      if (next != null && !next.equals(entry.getValue())) {
        throw new IllegalArgumentException(label + " contains a chained migration mapping");
      }
    }
  }

  private static void validateLifecycleResultClosure(
      CompanyLifecycleSnapshotV1 snapshot,
      Map<String, String> stateHashes,
      Map<String, String> companyIds,
      Map<String, String> eventHashes,
      int changedCompanies,
      int changedStates) {
    Set<String> outputCompanyIds = new HashSet<String>();
    Set<String> outputStateHashes = new HashSet<String>();
    for (CompanyLifecycleStateV1 state : snapshot.states()) {
      outputCompanyIds.add(state.identity().companyId());
      outputStateHashes.add(state.stateHash());
    }
    Set<String> outputEventHashes = new HashSet<String>();
    for (CompanyLifecycleEventV1 event : snapshot.events()) {
      outputEventHashes.add(event.eventHash());
      outputStateHashes.add(event.afterState().stateHash());
      if (event.beforeState().isPresent()) {
        outputStateHashes.add(event.beforeState().get().stateHash());
      }
    }
    requireLifecycleTargetSet(stateHashes, outputStateHashes, "stateHashesByLegacyHash");
    requireLifecycleTargetSet(companyIds, outputCompanyIds, "companyIdsByLegacyId");
    requireLifecycleTargetSet(eventHashes, outputEventHashes, "eventHashesByLegacyHash");

    Map<String, String> legacyCompanyIds = invertLifecycleMap(companyIds);
    int expectedChangedCompanies = 0;
    for (CompanyLifecycleStateV1 state : snapshot.states()) {
      String current = state.identity().companyId();
      if (!current.equals(legacyCompanyIds.get(current))) {
        expectedChangedCompanies++;
      }
    }
    if (changedCompanies != expectedChangedCompanies) {
      throw new IllegalArgumentException(
          "company catalog lifecycle migration changedCompanies is inconsistent");
    }
    Map<String, String> legacyStateHashes = invertLifecycleMap(stateHashes);
    int expectedChangedStates = 0;
    for (CompanyLifecycleStateV1 state : snapshot.states()) {
      String current = state.stateHash();
      if (!current.equals(legacyStateHashes.get(current))) {
        expectedChangedStates++;
      }
    }
    if (changedStates != expectedChangedStates) {
      throw new IllegalArgumentException(
          "company catalog lifecycle migration changedStates is inconsistent");
    }
  }

  private static void requireLifecycleTargetSet(
      Map<String, String> mapping, Set<String> expectedTargets, String label) {
    if (mapping.size() != expectedTargets.size()
        || !new HashSet<String>(mapping.values()).equals(expectedTargets)) {
      throw new IllegalArgumentException(label + " does not close over the migrated snapshot");
    }
  }

  private static Map<String, String> invertLifecycleMap(Map<String, String> mapping) {
    Map<String, String> inverse = new TreeMap<String, String>();
    for (Map.Entry<String, String> entry : mapping.entrySet()) {
      inverse.put(entry.getValue(), entry.getKey());
    }
    return inverse;
  }

  private static void validateLifecycleMapValue(String value, String label, boolean sha256) {
    if (sha256) {
      if (value.length() != 64) {
        throw new IllegalArgumentException(label + " contains an invalid SHA-256");
      }
      for (int index = 0; index < value.length(); index++) {
        char character = value.charAt(index);
        if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
          throw new IllegalArgumentException(label + " contains an invalid SHA-256");
        }
      }
      return;
    }
    if (value.isEmpty() || value.length() > 128) {
      throw new IllegalArgumentException(label + " contains an invalid identifier");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " contains an invalid identifier");
      }
    }
  }

  private static int lifecycleCountField(Map<String, Object> root, String key) {
    int value = intField(root, key);
    if (value < 0) {
      throw new IllegalArgumentException(key + " must be non-negative");
    }
    return value;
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

  /** 以通用 JSON 值写入测试传输中的 typed camelCase 对象，不解释领域字段或重算哈希。 */
  public static String writeWireJson(Map<String, ?> value) {
    StringBuilder result = new StringBuilder(4096);
    appendJsonValue(result, value);
    return result.toString();
  }

  private static void appendJsonValue(StringBuilder result, Object value) {
    if (value == null) {
      result.append("null");
    } else if (value instanceof String) {
      appendJsonString(result, (String) value);
    } else if (value instanceof Boolean) {
      result.append(((Boolean) value).booleanValue() ? "true" : "false");
    } else if (value instanceof Integer || value instanceof Long) {
      result.append(value);
    } else if (value instanceof Map) {
      result.append('{');
      boolean first = true;
      for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
        if (!(entry.getKey() instanceof String)) {
          throw new IllegalArgumentException("typed wire map keys must be strings");
        }
        if (!first) {
          result.append(',');
        }
        appendJsonString(result, (String) entry.getKey());
        result.append(':');
        appendJsonValue(result, entry.getValue());
        first = false;
      }
      result.append('}');
    } else if (value instanceof java.util.List) {
      result.append('[');
      boolean first = true;
      for (Object item : (java.util.List<?>) value) {
        if (!first) {
          result.append(',');
        }
        appendJsonValue(result, item);
        first = false;
      }
      result.append(']');
    } else {
      throw new IllegalArgumentException(
          "typed wire value is not representable: " + value.getClass().getName());
    }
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
