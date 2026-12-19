/*
 * 职责：验证验收检查与报告端口的 ABI85/86 请求、DTO 映射和严格解析。
 * 边界：只使用纯值与假原生响应，不读取游戏、文件、日志或存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckStatusV1;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckV1;

class StarsectorTerminalAcceptanceReportProjectionV1Test {
  @Test
  void normalizesCheckAndParsesCompactText() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorTerminalAcceptanceReportProjectionV1 port =
        new StarsectorTerminalAcceptanceReportProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"NORMALIZED\",\"check\":{"
                  + "\"category\":\"runtime\",\"name\":\"authority\",\"status\":\"FAIL\","
                  + "\"evidence\":\"no runtime\",\"compactText\":"
                  + "\"[FAIL] runtime/authority no runtime\"},\"diagnosticCode\":null}";
            },
            request -> {
              throw new AssertionError("report call not expected");
            });

    CheckV1 check = port.normalize("  runtime ", " authority  ", CheckStatusV1.FAIL, "no runtime");

    assertEquals(
        "{\"category\":\"  runtime \",\"name\":\" authority  \","
            + "\"status\":\"FAIL\",\"evidence\":\"no runtime\"}",
        captured.get());
    assertEquals("runtime", check.category());
    assertEquals("authority", check.name());
    assertEquals(CheckStatusV1.FAIL, check.status());
    assertEquals("[FAIL] runtime/authority no runtime", check.compactText());
    assertEquals(85, SectorBourseNativeBridge.LIVE_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK);
  }

  @Test
  void serializesChecksAndParsesProjectedReport() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorTerminalAcceptanceReportProjectionV1 port =
        new StarsectorTerminalAcceptanceReportProjectionV1(
            request -> {
              throw new AssertionError("normalize call not expected");
            },
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                  + "\"summary\":\"FULL ACCEPTANCE AUTO FAIL | pass=1 fail=1 info=0 manual=1\","
                  + "\"passCount\":1,\"failCount\":1,\"infoCount\":0,\"manualCount\":1,"
                  + "\"hasAutomatedFailure\":true,"
                  + "\"reportJson\":\"{\\\"schemaVersion\\\":1,\\\"sessionId\\\":\\\"s\\\"}\","
                  + "\"diagnosticCode\":null}";
            });
    CheckV1 pass = new CheckV1("runtime", "ok", CheckStatusV1.PASS, "", "[PASS] runtime/ok ");
    CheckV1 fail =
        new CheckV1("runtime", "bad", CheckStatusV1.FAIL, "boom", "[FAIL] runtime/bad boom");
    CheckV1 manual =
        new CheckV1("manual", "review", CheckStatusV1.MANUAL, "", "[MANUAL] manual/review ");

    StarsectorTerminalAcceptanceReportProjectionV1.ReportProjectionV1 report =
        port.project("s", "t0", "t1", Arrays.asList(pass, fail, manual));

    assertEquals(
        "{\"sessionId\":\"s\",\"startedAt\":\"t0\",\"completedAt\":\"t1\",\"checks\":["
            + "{\"category\":\"runtime\",\"name\":\"ok\",\"status\":\"PASS\",\"evidence\":\"\"},"
            + "{\"category\":\"runtime\",\"name\":\"bad\",\"status\":\"FAIL\","
            + "\"evidence\":\"boom\"},"
            + "{\"category\":\"manual\",\"name\":\"review\",\"status\":\"MANUAL\","
            + "\"evidence\":\"\"}]}",
        captured.get());
    assertTrue(report.hasAutomatedFailure());
    assertEquals(1, report.count(CheckStatusV1.PASS));
    assertEquals(1, report.count(CheckStatusV1.FAIL));
    assertEquals(0, report.count(CheckStatusV1.INFO));
    assertEquals(1, report.count(CheckStatusV1.MANUAL));
    assertEquals("{\"schemaVersion\":1,\"sessionId\":\"s\"}", report.reportJson());
    assertEquals(86, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT);
  }

  @Test
  void rejectsRustFailureAndMalformedPayloads() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorTerminalAcceptanceReportProjectionV1.parseNormalizeResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"check\":null,"
                    + "\"diagnosticCode\":\"SXB-ACCEPTANCE-CATEGORY\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorTerminalAcceptanceReportProjectionV1.parseNormalizeResponse("{}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorTerminalAcceptanceReportProjectionV1.parseReportResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"summary\":null,"
                    + "\"passCount\":null,\"failCount\":null,\"infoCount\":null,"
                    + "\"manualCount\":null,\"hasAutomatedFailure\":null,"
                    + "\"reportJson\":null,"
                    + "\"diagnosticCode\":\"SXB-ACCEPTANCE-TIME\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorTerminalAcceptanceReportProjectionV1.parseReportResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"summary\":\"x\","
                    + "\"passCount\":1,\"failCount\":0,\"infoCount\":0,"
                    + "\"manualCount\":0,\"hasAutomatedFailure\":false,"
                    + "\"reportJson\":\"x\",\"diagnosticCode\":null,"
                    + "\"extra\":true}"));
    assertFalse(
        StarsectorTerminalAcceptanceReportProjectionV1.normalizeRequestJson(
                "a", "b", CheckStatusV1.INFO, null)
            .isEmpty());
  }
}
