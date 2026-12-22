/*
 * 测试职责：验证诊断命令入口只做严格请求投影和响应解码，真实解析规则由 Rust 向量覆盖。
 * 失败不变量：可空边界在 Java 侧立即拒绝；协议拒绝映射参数异常，损坏或未知响应一律失败关闭。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DiagnosticCommandV1Test {
  private static final String RESOLVED_RECOVER_EXPORT =
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":\"RECOVER_EXPORT\","
          + "\"text\":null,\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null}";

  @Test
  void delegatesCanonicalizationAndUsageToNativeAndMapsResolvedCommand() {
    AtomicReference<String> request = new AtomicReference<String>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          if (value.contains("\"operation\":\"PARSE_COMMAND\"")) {
            return RESOLVED_RECOVER_EXPORT;
          }
          return "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":null,"
              + "\"text\":\"native usage\",\"fingerprint\":null,\"diagnosticCode\":null,"
              + "\"errorMessage\":null}";
        });

    assertEquals(
        DiagnosticCommandV1.RECOVER_EXPORT, DiagnosticCommandV1.parse(" SXB recover export "));
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"PARSE_COMMAND\","
            + "\"commandLine\":\" SXB recover export \"}",
        request.get());

    assertEquals("native usage", DiagnosticCommandV1.usage());
    assertEquals("{\"schemaVersion\":1,\"operation\":\"COMMAND_USAGE\"}", request.get());
  }

  @Test
  void preservesNullBoundaryAndMapsNativeRejectionToExistingExceptionType() {
    AtomicInteger calls = new AtomicInteger();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          calls.incrementAndGet();
          return RESOLVED_RECOVER_EXPORT;
        });
    assertThrows(NullPointerException.class, () -> DiagnosticCommandV1.parse(null));
    assertEquals(0, calls.get());

    DiagnosticCommandV1.bindNativeTransport(
        value ->
            "{\"schemaVersion\":1,\"status\":\"REJECTED\",\"command\":null,\"text\":null,"
                + "\"fingerprint\":null,\"diagnosticCode\":\"SXB-DIAGNOSTIC-COMMAND\","
                + "\"errorMessage\":\"unsupported sxb diagnostic command: sxb repair\"}");
    IllegalArgumentException failure =
        assertThrows(IllegalArgumentException.class, () -> DiagnosticCommandV1.parse("sxb repair"));
    assertEquals("unsupported sxb diagnostic command: sxb repair", failure.getMessage());
  }

  @Test
  void rejectsMissingExtraWrongTypeUnknownEnumAndInvalidProtocolResponses() {
    String[] malformed = {
      "{\"status\":\"RESOLVED\",\"command\":\"CHECK\",\"text\":null,\"fingerprint\":null,"
          + "\"diagnosticCode\":null,\"errorMessage\":null}",
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":\"CHECK\",\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null,\"extra\":1}",
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":\"CHECK\",\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null,"
          + "\"diagnosticCode\":null}",
      "{\"schemaVersion\":1,\"status\":\"FUTURE\",\"command\":\"CHECK\",\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null}",
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":\"REPAIR\",\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null}",
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":1,\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null}",
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":\"CHECK\","
          + "\"text\":\"ambiguous\",\"fingerprint\":null,\"diagnosticCode\":null,"
          + "\"errorMessage\":null}",
      "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"command\":null,\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":\"SXB-DIAGNOSTIC-REQUEST\","
          + "\"errorMessage\":null}"
    };
    for (String response : malformed) {
      DiagnosticCommandV1.bindNativeTransport(value -> response);
      assertThrows(
          IllegalStateException.class, () -> DiagnosticCommandV1.parse("sxb check"), response);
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
