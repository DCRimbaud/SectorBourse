/*
 * 职责：把验收检查与报告请求转发给无状态 Rust ABI85/86，并严格解析结果。
 * 边界：只序列化、校验协议和构造 DTO，不归一文本、不统计、不生成摘要或报告 JSON。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 报告公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckStatusV1;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckV1;

/** 终端完整验收报告的 Starsector Rust 端口。 */
final class StarsectorTerminalAcceptanceReportProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> NORMALIZE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "check", "diagnosticCode")));
  private static final Set<String> CHECK_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("category", "name", "status", "evidence", "compactText")));
  private static final Set<String> REPORT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "summary",
                  "passCount",
                  "failCount",
                  "infoCount",
                  "manualCount",
                  "hasAutomatedFailure",
                  "reportJson",
                  "diagnosticCode")));

  static final StarsectorTerminalAcceptanceReportProjectionV1 INSTANCE =
      new StarsectorTerminalAcceptanceReportProjectionV1(
          SectorBourseNativeBridge::normalizeTerminalAcceptanceCheck,
          SectorBourseNativeBridge::projectTerminalAcceptanceReport);

  private final UnaryOperator<String> normalizeCall;
  private final UnaryOperator<String> reportCall;

  StarsectorTerminalAcceptanceReportProjectionV1(
      UnaryOperator<String> normalizeCall, UnaryOperator<String> reportCall) {
    this.normalizeCall = Objects.requireNonNull(normalizeCall, "normalizeCall");
    this.reportCall = Objects.requireNonNull(reportCall, "reportCall");
  }

  CheckV1 normalize(String category, String name, CheckStatusV1 status, String evidence) {
    String response;
    try {
      response = normalizeCall.apply(normalizeRequestJson(category, name, status, evidence));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("terminal acceptance check native call failed", failure);
    }
    return parseNormalizeResponse(response);
  }

  ReportProjectionV1 project(
      String sessionId, String startedAt, String completedAt, List<CheckV1> checks) {
    String response;
    try {
      response = reportCall.apply(reportRequestJson(sessionId, startedAt, completedAt, checks));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("terminal acceptance report native call failed", failure);
    }
    return parseReportResponse(response);
  }

  static String normalizeRequestJson(
      String category, String name, CheckStatusV1 status, String evidence) {
    return "{\"category\":"
        + (category == null ? "null" : quoted(category))
        + ",\"name\":"
        + (name == null ? "null" : quoted(name))
        + ",\"status\":"
        + (status == null ? "null" : quoted(status.name()))
        + ",\"evidence\":"
        + (evidence == null ? "null" : quoted(evidence))
        + "}";
  }

  static String reportRequestJson(
      String sessionId, String startedAt, String completedAt, List<CheckV1> checks) {
    Objects.requireNonNull(checks, "checks");
    StringBuilder request =
        new StringBuilder(256)
            .append("{\"sessionId\":")
            .append(sessionId == null ? "null" : quoted(sessionId))
            .append(",\"startedAt\":")
            .append(startedAt == null ? "null" : quoted(startedAt))
            .append(",\"completedAt\":")
            .append(completedAt == null ? "null" : quoted(completedAt))
            .append(",\"checks\":[");
    for (int index = 0; index < checks.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      CheckV1 check = Objects.requireNonNull(checks.get(index), "check");
      request
          .append("{\"category\":")
          .append(quoted(check.category()))
          .append(",\"name\":")
          .append(quoted(check.name()))
          .append(",\"status\":")
          .append(quoted(check.status().name()))
          .append(",\"evidence\":")
          .append(quoted(check.evidence()))
          .append('}');
    }
    return request.append("]}").toString();
  }

  static CheckV1 parseNormalizeResponse(String response) {
    Map<String, Object> root = parseObject(response, "terminal acceptance check response");
    if (!root.keySet().equals(NORMALIZE_FIELDS)) {
      throw new IllegalStateException("terminal acceptance check fields are not canonical");
    }
    requireSchema(root);
    Object status = root.get("status");
    Object check = root.get("check");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      rejectInvalid(check, diagnostic);
    }
    if (!"NORMALIZED".equals(status) || diagnostic != null || !(check instanceof Map)) {
      throw new IllegalStateException("terminal acceptance check success payload is invalid");
    }
    return parseCheck((Map<?, ?>) check);
  }

  static ReportProjectionV1 parseReportResponse(String response) {
    Map<String, Object> root = parseObject(response, "terminal acceptance report response");
    if (!root.keySet().equals(REPORT_FIELDS)) {
      throw new IllegalStateException("terminal acceptance report fields are not canonical");
    }
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      rejectInvalid(null, diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("terminal acceptance report success payload is invalid");
    }
    String summary = requireText(root.get("summary"), "summary");
    int pass = requireCount(root.get("passCount"), "passCount");
    int fail = requireCount(root.get("failCount"), "failCount");
    int info = requireCount(root.get("infoCount"), "infoCount");
    int manual = requireCount(root.get("manualCount"), "manualCount");
    Object automatedFailure = root.get("hasAutomatedFailure");
    if (!(automatedFailure instanceof Boolean)) {
      throw new IllegalStateException("terminal acceptance automated failure flag is invalid");
    }
    String reportJson = requireText(root.get("reportJson"), "reportJson");
    return new ReportProjectionV1(
        summary, pass, fail, info, manual, ((Boolean) automatedFailure).booleanValue(), reportJson);
  }

  private static CheckV1 parseCheck(Map<?, ?> check) {
    if (!check.keySet().equals(CHECK_FIELDS)) {
      throw new IllegalStateException("terminal acceptance check entry fields are not canonical");
    }
    String category = requireText(check.get("category"), "category");
    String name = requireText(check.get("name"), "name");
    Object status = check.get("status");
    if (!(status instanceof String)) {
      throw new IllegalStateException("terminal acceptance check status is invalid");
    }
    CheckStatusV1 parsedStatus;
    try {
      parsedStatus = CheckStatusV1.valueOf((String) status);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("terminal acceptance check status is unknown", failure);
    }
    Object evidence = check.get("evidence");
    if (!(evidence instanceof String)) {
      throw new IllegalStateException("terminal acceptance check evidence is invalid");
    }
    String compact = requireText(check.get("compactText"), "compactText");
    return new CheckV1(category, name, parsedStatus, (String) evidence, compact);
  }

  private static Map<String, Object> parseObject(String response, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("terminal acceptance response schema is unsupported");
    }
  }

  private static void rejectInvalid(Object payload, Object diagnostic) {
    if (payload != null || !(diagnostic instanceof String) || ((String) diagnostic).isEmpty()) {
      throw new IllegalStateException("terminal acceptance failure payload is inconsistent");
    }
    throw new IllegalArgumentException((String) diagnostic);
  }

  private static int requireCount(Object value, String label) {
    if (!(value instanceof Long)
        || ((Long) value).longValue() < 0L
        || ((Long) value).longValue() > Integer.MAX_VALUE) {
      throw new IllegalStateException("terminal acceptance " + label + " is invalid");
    }
    return ((Long) value).intValue();
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("terminal acceptance " + label + " is invalid");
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

  /** 已投影的验收摘要、计数和最终 JSON。 */
  static final class ReportProjectionV1 {
    private final String summary;
    private final int passCount;
    private final int failCount;
    private final int infoCount;
    private final int manualCount;
    private final boolean hasAutomatedFailure;
    private final String reportJson;

    ReportProjectionV1(
        String summary,
        int passCount,
        int failCount,
        int infoCount,
        int manualCount,
        boolean hasAutomatedFailure,
        String reportJson) {
      this.summary = Objects.requireNonNull(summary, "summary");
      this.passCount = passCount;
      this.failCount = failCount;
      this.infoCount = infoCount;
      this.manualCount = manualCount;
      this.hasAutomatedFailure = hasAutomatedFailure;
      this.reportJson = Objects.requireNonNull(reportJson, "reportJson");
    }

    String summary() {
      return summary;
    }

    int count(CheckStatusV1 status) {
      switch (Objects.requireNonNull(status, "status")) {
        case PASS:
          return passCount;
        case FAIL:
          return failCount;
        case INFO:
          return infoCount;
        case MANUAL:
          return manualCount;
        default:
          throw new AssertionError("unreachable acceptance status");
      }
    }

    boolean hasAutomatedFailure() {
      return hasAutomatedFailure;
    }

    String reportJson() {
      return reportJson;
    }
  }
}
