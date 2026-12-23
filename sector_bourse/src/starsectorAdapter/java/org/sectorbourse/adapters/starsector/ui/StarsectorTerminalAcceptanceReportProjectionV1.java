/*
 * 职责：把验收检查与报告请求映射为生成 ABI85/86 typed DTO，并还原 Rust 结果。
 * 边界：只复制生成字段、校验闭合状态并构造 DTO；报告 JSON 仅由生成文档渲染到诊断文件。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 报告公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckStatusV1;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEnumTerminalAcceptanceReportStatusRequestV1;
import sxb.protocol.SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T;
import sxb.protocol.SxbOp085NormalizeTerminalAcceptanceCheckResultV1T;
import sxb.protocol.SxbOp086ProjectTerminalAcceptanceReportRequestV1T;
import sxb.protocol.SxbOp086ProjectTerminalAcceptanceReportResultV1T;
import sxb.protocol.SxbTerminalAcceptanceReportCheckRequestV1T;
import sxb.protocol.SxbTerminalAcceptanceReportCheckResultV1T;
import sxb.protocol.SxbTerminalAcceptanceReportReportCheckDocumentV1T;
import sxb.protocol.SxbTerminalAcceptanceReportReportDocumentV1T;

/** 终端完整验收报告的 Starsector Rust 端口。 */
final class StarsectorTerminalAcceptanceReportProjectionV1 {
  @FunctionalInterface
  interface NormalizeDelivery {
    ResponseEnvelopeV1T invoke(SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T request);
  }

  @FunctionalInterface
  interface ReportDelivery {
    ResponseEnvelopeV1T invoke(SxbOp086ProjectTerminalAcceptanceReportRequestV1T request);
  }

  static final StarsectorTerminalAcceptanceReportProjectionV1 INSTANCE =
      new StarsectorTerminalAcceptanceReportProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.NORMALIZE_TERMINAL_ACCEPTANCE_CHECK,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "terminal-acceptance-check"),
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_TERMINAL_ACCEPTANCE_REPORT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "terminal-acceptance-report:" + request.getSessionId()));

  private final NormalizeDelivery normalizeDelivery;
  private final ReportDelivery reportDelivery;

  StarsectorTerminalAcceptanceReportProjectionV1(
      NormalizeDelivery normalizeDelivery, ReportDelivery reportDelivery) {
    this.normalizeDelivery = Objects.requireNonNull(normalizeDelivery, "normalizeDelivery");
    this.reportDelivery = Objects.requireNonNull(reportDelivery, "reportDelivery");
  }

  CheckV1 normalize(String category, String name, CheckStatusV1 status, String evidence) {
    SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T request =
        encodeNormalizeRequest(category, name, status, evidence);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              normalizeDelivery.invoke(request), "terminal acceptance check response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("terminal acceptance check native call failed", failure);
    }
    return parseNormalizeResponse(response);
  }

  ReportProjectionV1 project(
      String sessionId, String startedAt, String completedAt, List<CheckV1> checks) {
    SxbOp086ProjectTerminalAcceptanceReportRequestV1T request =
        encodeReportRequest(sessionId, startedAt, completedAt, checks);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              reportDelivery.invoke(request), "terminal acceptance report response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("terminal acceptance report native call failed", failure);
    }
    return parseReportResponse(response);
  }

  static SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T encodeNormalizeRequest(
      String category, String name, CheckStatusV1 status, String evidence) {
    if (category == null || name == null || status == null) {
      throw new IllegalArgumentException("SXB-ACCEPTANCE-REQUEST");
    }
    SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T request =
        new SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T();
    request.setCategory(category);
    request.setName(name);
    request.setStatus(encodeStatus(status));
    request.setEvidence(evidence);
    return request;
  }

  static SxbOp086ProjectTerminalAcceptanceReportRequestV1T encodeReportRequest(
      String sessionId, String startedAt, String completedAt, List<CheckV1> checks) {
    Objects.requireNonNull(checks, "checks");
    SxbOp086ProjectTerminalAcceptanceReportRequestV1T request =
        new SxbOp086ProjectTerminalAcceptanceReportRequestV1T();
    request.setSessionId(sessionId);
    request.setStartedAt(startedAt);
    request.setCompletedAt(completedAt);
    SxbTerminalAcceptanceReportCheckRequestV1T[] encoded =
        new SxbTerminalAcceptanceReportCheckRequestV1T[checks.size()];
    for (int index = 0; index < encoded.length; index++) {
      CheckV1 check = Objects.requireNonNull(checks.get(index), "check");
      SxbTerminalAcceptanceReportCheckRequestV1T item =
          new SxbTerminalAcceptanceReportCheckRequestV1T();
      item.setCategory(requireText(check.category(), "category"));
      item.setName(requireText(check.name(), "name"));
      item.setStatus(encodeStatus(check.status()));
      item.setEvidence(check.evidence());
      encoded[index] = item;
    }
    request.setChecks(encoded);
    return request;
  }

  static CheckV1 parseNormalizeResponse(ResponseEnvelopeV1T response) {
    requireStatus(response, LiveStatus.NORMALIZED);
    SxbOp085NormalizeTerminalAcceptanceCheckResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp085(response);
    SxbTerminalAcceptanceReportCheckResultV1T check = result.getCheck();
    if (check == null) {
      throw new IllegalStateException("terminal acceptance check success payload is invalid");
    }
    CheckStatusV1 status;
    try {
      status = CheckStatusV1.valueOf(requireText(check.getStatus(), "status"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("terminal acceptance check status is unknown", failure);
    }
    return new CheckV1(
        requireText(check.getCategory(), "category"),
        requireText(check.getName(), "name"),
        status,
        check.getEvidence() == null ? "" : check.getEvidence(),
        requireText(check.getCompactText(), "compactText"));
  }

  static ReportProjectionV1 parseReportResponse(ResponseEnvelopeV1T response) {
    requireStatus(response, LiveStatus.PROJECTED);
    SxbOp086ProjectTerminalAcceptanceReportResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp086(response);
    if (!result.getHasPassCount()
        || !result.getHasFailCount()
        || !result.getHasInfoCount()
        || !result.getHasManualCount()
        || !result.getHasHasAutomatedFailure()
        || result.getReport() == null) {
      throw new IllegalStateException("terminal acceptance report success payload is invalid");
    }
    SxbTerminalAcceptanceReportReportDocumentV1T report = result.getReport();
    if (report.getSchemaVersion() != 1L
        || report.getSessionId() == null
        || report.getStartedAt() == null
        || report.getCompletedAt() == null
        || report.getSummary() == null
        || report.getChecks() == null) {
      throw new IllegalStateException("terminal acceptance report document is incomplete");
    }
    return new ReportProjectionV1(
        requireText(result.getSummary(), "summary"),
        checkedCount(result.getPassCount(), "passCount"),
        checkedCount(result.getFailCount(), "failCount"),
        checkedCount(result.getInfoCount(), "infoCount"),
        checkedCount(result.getManualCount(), "manualCount"),
        result.getHasAutomatedFailure(),
        report);
  }

  private static void requireStatus(ResponseEnvelopeV1T response, int expectedStatus) {
    Objects.requireNonNull(response, "terminal acceptance response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.isEmpty()) {
        throw new IllegalStateException("terminal acceptance failure requires diagnosticCode");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != expectedStatus || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("terminal acceptance response status is invalid");
    }
  }

  private static int encodeStatus(CheckStatusV1 status) {
    switch (Objects.requireNonNull(status, "status")) {
      case PASS:
        return SxbEnumTerminalAcceptanceReportStatusRequestV1.Pass;
      case FAIL:
        return SxbEnumTerminalAcceptanceReportStatusRequestV1.Fail;
      case INFO:
        return SxbEnumTerminalAcceptanceReportStatusRequestV1.Info;
      case MANUAL:
        return SxbEnumTerminalAcceptanceReportStatusRequestV1.Manual;
      default:
        throw new AssertionError("unreachable acceptance status");
    }
  }

  private static int checkedCount(long value, String label) {
    if (value < 0L || value > Integer.MAX_VALUE) {
      throw new IllegalStateException("terminal acceptance " + label + " is invalid");
    }
    return (int) value;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("terminal acceptance " + label + " is invalid");
    }
    return value;
  }

  /** 已投影的验收摘要、计数和 Rust 返回的生成报告文档。 */
  static final class ReportProjectionV1 {
    private final String summary;
    private final int passCount;
    private final int failCount;
    private final int infoCount;
    private final int manualCount;
    private final boolean hasAutomatedFailure;
    private final SxbTerminalAcceptanceReportReportDocumentV1T report;

    ReportProjectionV1(
        String summary,
        int passCount,
        int failCount,
        int infoCount,
        int manualCount,
        boolean hasAutomatedFailure,
        SxbTerminalAcceptanceReportReportDocumentV1T report) {
      this.summary = Objects.requireNonNull(summary, "summary");
      this.passCount = passCount;
      this.failCount = failCount;
      this.infoCount = infoCount;
      this.manualCount = manualCount;
      this.hasAutomatedFailure = hasAutomatedFailure;
      this.report = Objects.requireNonNull(report, "report");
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

    /** 把 Rust 生成的 typed 报告文档渲染为可写入诊断文件的一行 JSON。 */
    String reportJson() {
      StringBuilder output = new StringBuilder(256);
      output
          .append("{\"schemaVersion\":")
          .append(report.getSchemaVersion())
          .append(",\"sessionId\":");
      appendJsonString(output, report.getSessionId());
      output.append(",\"startedAt\":");
      appendJsonString(output, report.getStartedAt());
      output.append(",\"completedAt\":");
      appendJsonString(output, report.getCompletedAt());
      output.append(",\"summary\":");
      appendJsonString(output, report.getSummary());
      output.append(",\"checks\":[");
      SxbTerminalAcceptanceReportReportCheckDocumentV1T[] checks = report.getChecks();
      for (int index = 0; index < checks.length; index++) {
        if (index > 0) {
          output.append(',');
        }
        SxbTerminalAcceptanceReportReportCheckDocumentV1T check = checks[index];
        output.append("{\"category\":");
        appendJsonString(output, check.getCategory());
        output.append(",\"name\":");
        appendJsonString(output, check.getName());
        output.append(",\"status\":");
        appendJsonString(output, check.getStatus());
        output.append(",\"evidence\":");
        appendJsonString(output, check.getEvidence());
        output.append('}');
      }
      return output.append("]}").toString();
    }

    private static void appendJsonString(StringBuilder output, String value) {
      String checked = Objects.requireNonNull(value, "report field");
      output.append('"');
      for (int index = 0; index < checked.length(); index++) {
        char character = checked.charAt(index);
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
      output.append('"');
    }
  }
}
