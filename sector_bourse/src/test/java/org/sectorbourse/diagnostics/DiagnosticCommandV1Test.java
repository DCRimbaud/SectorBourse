/*
 * 测试职责：验证诊断命令入口只做 typed 请求投影和生成响应解码，真实解析规则由 Rust 向量覆盖。
 * 失败不变量：可空边界在 Java 侧立即拒绝；协议拒绝映射参数异常，未知状态或损坏 DTO 一律失败关闭。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDiagnosticReportRequestV1KindV1;
import sxb.protocol.SxbOp140ResolveDiagnosticsRequestV1T;

class DiagnosticCommandV1Test {
  @Test
  void delegatesCanonicalizationAndUsageToNativeAndMapsResolvedCommand() {
    AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T> request =
        new AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          if (value.getTag() == SxbDiagnosticReportRequestV1KindV1.ParseCommand) {
            return DiagnosticResponseFixturesV1.resolvedCommand("RECOVER_EXPORT");
          }
          return DiagnosticResponseFixturesV1.resolvedText("native usage");
        });

    assertEquals(
        DiagnosticCommandV1.RECOVER_EXPORT, DiagnosticCommandV1.parse(" SXB recover export "));
    assertEquals(SxbDiagnosticReportRequestV1KindV1.ParseCommand, request.get().getTag());
    assertEquals(1L, request.get().getSchemaVersion());
    assertEquals(" SXB recover export ", request.get().getCommandLine());

    assertEquals("native usage", DiagnosticCommandV1.usage());
    assertEquals(SxbDiagnosticReportRequestV1KindV1.CommandUsage, request.get().getTag());
  }

  @Test
  void preservesNullBoundaryAndMapsNativeRejectionToExistingExceptionType() {
    AtomicInteger calls = new AtomicInteger();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          calls.incrementAndGet();
          return DiagnosticResponseFixturesV1.resolvedCommand("RECOVER_EXPORT");
        });
    assertThrows(NullPointerException.class, () -> DiagnosticCommandV1.parse(null));
    assertEquals(0, calls.get());

    DiagnosticCommandV1.bindNativeTransport(
        value ->
            DiagnosticResponseFixturesV1.rejected(
                "SXB-DIAGNOSTIC-COMMAND", "unsupported sxb diagnostic command: sxb repair"));
    IllegalArgumentException failure =
        assertThrows(IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("sxb repair"));
    assertEquals("unsupported sxb diagnostic command: sxb repair", failure.getMessage());
  }

  @Test
  void rejectsUnknownEnumAndInvalidTypedResponses() {
    ResponseEnvelopeV1T[] malformed = {
      DiagnosticResponseFixturesV1.response(LiveStatus.RESOLVED, "REPAIR", null, null, null, null),
      DiagnosticResponseFixturesV1.response(
          LiveStatus.RESOLVED, "CHECK", "ambiguous", null, null, null),
      DiagnosticResponseFixturesV1.response(LiveStatus.RESOLVED, null, null, null, null, null),
      DiagnosticResponseFixturesV1.response(LiveStatus.ERROR, null, null, null, "SXB-X", null),
      DiagnosticResponseFixturesV1.response(LiveStatus.INVALID_INPUT, null, null, null, null, null),
      DiagnosticResponseFixturesV1.response(
          LiveStatus.REJECTED, null, null, null, "SXB-DIAGNOSTIC-COMMAND", "")
    };
    for (ResponseEnvelopeV1T response : malformed) {
      DiagnosticCommandV1.bindNativeTransport(value -> response);
      assertThrows(IllegalStateException.class, () -> DiagnosticCommandV1.parse("sxb check"));
    }
  }

  @Test
  void keepsHostOutputMetadataStable() {
    assertEquals("check", DiagnosticCommandV1.CHECK.id());
    assertEquals("", DiagnosticCommandV1.HELP.fileName());
    assertTrue(DiagnosticCommandV1.DUMP.writesReport());
    assertTrue(DiagnosticCommandV1.RECOVER_EXPORT.writesReport());
    assertEquals(false, DiagnosticCommandV1.CHECK.writesReport());
  }
}
