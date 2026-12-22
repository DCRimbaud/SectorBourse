/*
 * 测试职责：验证诊断报告入口只向原生传输投影原始持久化字段并返回原生文本。
 * 失败不变量：空命令立即拒绝；缺失摘要显式为 null；响应损坏时不得返回空报告冒充成功。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

class DiagnosticReportV1Test {
  @Test
  void projectsRawPersistenceFieldsWithoutFormattingTheReportInJava() {
    AtomicReference<String> request = new AtomicReference<String>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":null,"
              + "\"text\":\"native-report\",\"fingerprint\":null,\"diagnosticCode\":null,"
              + "\"errorMessage\":null}";
        });
    PersistenceStatusSummaryV1 persistence =
        PersistenceStatusSummaryV1.singleKeyBound("0000000007", 42L, true)
            .withSaveEvent(PersistenceSaveEventV1.SAVE_FAILED, "SXB-SAVE-CALLBACK-FAILED");

    assertEquals("native-report", DiagnosticReportV1.render(DiagnosticCommandV1.DUMP, persistence));
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"RENDER_REPORT\",\"command\":\"DUMP\","
            + "\"persistence\":{\"bound\":true,\"writeAllowed\":true,"
            + "\"saveEvent\":\"SAVE_FAILED\",\"diagnosticCode\":null}}",
        request.get());

    assertEquals("native-report", DiagnosticReportV1.render(DiagnosticCommandV1.CHECK, null));
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"RENDER_REPORT\",\"command\":\"CHECK\","
            + "\"persistence\":null}",
        request.get());

    PersistenceStatusSummaryV1 unavailable =
        PersistenceStatusSummaryV1.unavailable("SXB-SAVE-MAP-ACCESS");
    DiagnosticReportV1.render(DiagnosticCommandV1.RECOVER_INSPECT, unavailable);
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"RENDER_REPORT\","
            + "\"command\":\"RECOVER_INSPECT\",\"persistence\":{\"bound\":false,"
            + "\"writeAllowed\":false,\"saveEvent\":\"NOT_OBSERVED\","
            + "\"diagnosticCode\":\"SXB-SAVE-MAP-ACCESS\"}}",
        request.get());
  }

  @Test
  void rejectsNullCommandAndInvalidNativeTextShape() {
    AtomicInteger calls = new AtomicInteger();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          calls.incrementAndGet();
          return "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":null,"
              + "\"text\":\"native-report\",\"fingerprint\":null,\"diagnosticCode\":null,"
              + "\"errorMessage\":null}";
        });
    assertThrows(NullPointerException.class, () -> DiagnosticReportV1.render(null, null));
    assertEquals(0, calls.get());

    DiagnosticCommandV1.bindNativeTransport(
        value ->
            "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":null,\"text\":null,"
                + "\"fingerprint\":null,\"diagnosticCode\":null,\"errorMessage\":null}");
    assertThrows(
        IllegalStateException.class,
        () -> DiagnosticReportV1.render(DiagnosticCommandV1.CHECK, null));
  }
}
