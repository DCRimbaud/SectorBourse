/*
 * 职责：验证验收检查与报告端口的 ABI85/86 typed 请求、DTO 映射和失败关闭。
 * 边界：只使用纯值与假 typed 响应，不读取游戏、文件、日志或存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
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

class StarsectorTerminalAcceptanceReportProjectionV1Test {
  @Test
  void normalizesCheckThroughGeneratedRequestAndMapsTypedResult() {
    AtomicReference<SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T> captured =
        new AtomicReference<SxbOp085NormalizeTerminalAcceptanceCheckRequestV1T>();
    StarsectorTerminalAcceptanceReportProjectionV1 port =
        new StarsectorTerminalAcceptanceReportProjectionV1(
            request -> {
              captured.set(request);
              SxbTerminalAcceptanceReportCheckResultV1T check =
                  new SxbTerminalAcceptanceReportCheckResultV1T();
              check.setCategory("runtime");
              check.setName("authority");
              check.setStatus("FAIL");
              check.setEvidence("no runtime");
              check.setCompactText("[FAIL] runtime/authority no runtime");
              SxbOp085NormalizeTerminalAcceptanceCheckResultV1T result =
                  new SxbOp085NormalizeTerminalAcceptanceCheckResultV1T();
              result.setCheck(check);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.NORMALIZE_TERMINAL_ACCEPTANCE_CHECK,
                  LiveStatus.NORMALIZED,
                  null,
                  result);
            },
            request -> {
              throw new AssertionError("report call not expected");
            });

    CheckV1 check = port.normalize("  runtime ", " authority  ", CheckStatusV1.FAIL, "no runtime");

    assertEquals("  runtime ", captured.get().getCategory());
    assertEquals(" authority  ", captured.get().getName());
    assertEquals(SxbEnumTerminalAcceptanceReportStatusRequestV1.Fail, captured.get().getStatus());
    assertEquals("no runtime", captured.get().getEvidence());
    assertEquals("runtime", check.category());
    assertEquals("authority", check.name());
    assertEquals(CheckStatusV1.FAIL, check.status());
    assertEquals("[FAIL] runtime/authority no runtime", check.compactText());
    assertEquals(85, LiveOperation.NORMALIZE_TERMINAL_ACCEPTANCE_CHECK);
  }

  @Test
  void serializesTypedChecksAndMapsProjectedReport() {
    AtomicReference<SxbOp086ProjectTerminalAcceptanceReportRequestV1T> captured =
        new AtomicReference<SxbOp086ProjectTerminalAcceptanceReportRequestV1T>();
    StarsectorTerminalAcceptanceReportProjectionV1 port =
        new StarsectorTerminalAcceptanceReportProjectionV1(
            request -> {
              throw new AssertionError("normalize call not expected");
            },
            request -> {
              captured.set(request);
              return projectedReportResponse(request.getChecks());
            });
    CheckV1 pass = new CheckV1("runtime", "ok", CheckStatusV1.PASS, "", "[PASS] runtime/ok ");
    CheckV1 fail =
        new CheckV1("runtime", "bad", CheckStatusV1.FAIL, "boom", "[FAIL] runtime/bad boom");
    CheckV1 manual =
        new CheckV1("manual", "review", CheckStatusV1.MANUAL, "", "[MANUAL] manual/review ");

    StarsectorTerminalAcceptanceReportProjectionV1.ReportProjectionV1 report =
        port.project("s", "t0", "t1", Arrays.asList(pass, fail, manual));

    SxbOp086ProjectTerminalAcceptanceReportRequestV1T request = captured.get();
    assertEquals("s", request.getSessionId());
    assertEquals("t0", request.getStartedAt());
    assertEquals("t1", request.getCompletedAt());
    assertEquals(3, request.getChecks().length);
    assertEquals("bad", request.getChecks()[1].getName());
    assertTrue(report.hasAutomatedFailure());
    assertEquals(1, report.count(CheckStatusV1.PASS));
    assertEquals(1, report.count(CheckStatusV1.FAIL));
    assertEquals(0, report.count(CheckStatusV1.INFO));
    assertEquals(1, report.count(CheckStatusV1.MANUAL));
    assertTrue(report.reportJson().contains("\"sessionId\":\"s\""));
    assertEquals(86, LiveOperation.PROJECT_TERMINAL_ACCEPTANCE_REPORT);
  }

  @Test
  void rejectsTypedDiagnosticsAndMalformedPayloads() {
    ResponseEnvelopeV1T invalidNormalize =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.NORMALIZE_TERMINAL_ACCEPTANCE_CHECK,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp085NormalizeTerminalAcceptanceCheckResultV1T());
    invalidNormalize.setDiagnosticCode("SXB-ACCEPTANCE-CATEGORY");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorTerminalAcceptanceReportProjectionV1.parseNormalizeResponse(
                invalidNormalize));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorTerminalAcceptanceReportProjectionV1.parseNormalizeResponse(
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.NORMALIZE_TERMINAL_ACCEPTANCE_CHECK,
                    LiveStatus.NORMALIZED,
                    null,
                    new SxbOp085NormalizeTerminalAcceptanceCheckResultV1T())));

    ResponseEnvelopeV1T invalidReport =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_TERMINAL_ACCEPTANCE_REPORT,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp086ProjectTerminalAcceptanceReportResultV1T());
    invalidReport.setDiagnosticCode("SXB-ACCEPTANCE-TIME");
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorTerminalAcceptanceReportProjectionV1.parseReportResponse(invalidReport));
    SxbOp086ProjectTerminalAcceptanceReportRequestV1T encoded =
        StarsectorTerminalAcceptanceReportProjectionV1.encodeReportRequest(
            "s", "t0", "t1", Arrays.asList(new CheckV1("a", "b", CheckStatusV1.INFO, "", "")));
    assertFalse(encoded.getChecks().length == 0);
  }

  private static ResponseEnvelopeV1T projectedReportResponse(
      SxbTerminalAcceptanceReportCheckRequestV1T[] input) {
    SxbTerminalAcceptanceReportReportCheckDocumentV1T[] checks =
        new SxbTerminalAcceptanceReportReportCheckDocumentV1T[input.length];
    for (int index = 0; index < input.length; index++) {
      checks[index] = new SxbTerminalAcceptanceReportReportCheckDocumentV1T();
      checks[index].setCategory(input[index].getCategory());
      checks[index].setName(input[index].getName());
      checks[index].setStatus(statusName(input[index].getStatus()));
      checks[index].setEvidence(input[index].getEvidence());
    }
    SxbTerminalAcceptanceReportReportDocumentV1T document =
        new SxbTerminalAcceptanceReportReportDocumentV1T();
    document.setSchemaVersion(1L);
    document.setSessionId("s");
    document.setStartedAt("t0");
    document.setCompletedAt("t1");
    document.setSummary("FULL ACCEPTANCE AUTO FAIL | pass=1 fail=1 info=0 manual=1");
    document.setChecks(checks);
    SxbOp086ProjectTerminalAcceptanceReportResultV1T result =
        new SxbOp086ProjectTerminalAcceptanceReportResultV1T();
    result.setSummary("FULL ACCEPTANCE AUTO FAIL | pass=1 fail=1 info=0 manual=1");
    result.setHasPassCount(true);
    result.setPassCount(1L);
    result.setHasFailCount(true);
    result.setFailCount(1L);
    result.setHasInfoCount(true);
    result.setInfoCount(0L);
    result.setHasManualCount(true);
    result.setManualCount(1L);
    result.setHasHasAutomatedFailure(true);
    result.setHasAutomatedFailure(true);
    result.setReport(document);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_TERMINAL_ACCEPTANCE_REPORT, LiveStatus.PROJECTED, null, result);
  }

  private static String statusName(int status) {
    if (status == SxbEnumTerminalAcceptanceReportStatusRequestV1.Pass) {
      return "PASS";
    }
    if (status == SxbEnumTerminalAcceptanceReportStatusRequestV1.Fail) {
      return "FAIL";
    }
    if (status == SxbEnumTerminalAcceptanceReportStatusRequestV1.Info) {
      return "INFO";
    }
    if (status == SxbEnumTerminalAcceptanceReportStatusRequestV1.Manual) {
      return "MANUAL";
    }
    throw new IllegalArgumentException("unknown acceptance status: " + status);
  }
}
