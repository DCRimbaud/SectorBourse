/*
 * 测试职责：验证诊断报告入口只向 ABI140 投影 typed 持久化字段并返回原生文本。
 * 失败不变量：空命令立即拒绝；缺失摘要显式为 null；响应损坏时不得返回空报告冒充成功。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import sxb.protocol.SxbDiagnosticReportPersistenceRequestV1T;
import sxb.protocol.SxbDiagnosticReportRequestV1KindV1;
import sxb.protocol.SxbOp140ResolveDiagnosticsRequestV1T;

class DiagnosticReportV1Test {
  @Test
  void projectsRawPersistenceFieldsWithoutFormattingTheReportInJava() {
    AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T> request =
        new AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return DiagnosticResponseFixturesV1.resolvedText("native-report");
        });
    PersistenceStatusSummaryV1 persistence =
        PersistenceStatusSummaryV1.singleKeyBound("0000000007", 42L, true)
            .withSaveEvent(PersistenceSaveEventV1.SAVE_FAILED, "SXB-SAVE-CALLBACK-FAILED");

    assertEquals("native-report", DiagnosticReportV1.render(DiagnosticCommandV1.DUMP, persistence));
    assertEquals(SxbDiagnosticReportRequestV1KindV1.RenderReport, request.get().getTag());
    assertEquals(1L, request.get().getSchemaVersion());
    assertEquals("DUMP", request.get().getCommand());
    assertTrue(request.get().getHasPersistence());
    assertFalse(request.get().getPersistenceIsNull());
    SxbDiagnosticReportPersistenceRequestV1T encoded = request.get().getPersistence();
    assertTrue(encoded.getBound());
    assertTrue(encoded.getWriteAllowed());
    assertEquals("SAVE_FAILED", encoded.getSaveEvent());
    assertTrue(encoded.getHasDiagnosticCode());
    assertTrue(encoded.getDiagnosticCodeIsNull());
    assertNull(encoded.getDiagnosticCode());

    assertEquals("native-report", DiagnosticReportV1.render(DiagnosticCommandV1.CHECK, null));
    assertEquals("CHECK", request.get().getCommand());
    assertTrue(request.get().getHasPersistence());
    assertTrue(request.get().getPersistenceIsNull());
    assertNull(request.get().getPersistence());

    PersistenceStatusSummaryV1 unavailable =
        PersistenceStatusSummaryV1.unavailable("SXB-SAVE-MAP-ACCESS");
    DiagnosticReportV1.render(DiagnosticCommandV1.RECOVER_INSPECT, unavailable);
    assertEquals("RECOVER_INSPECT", request.get().getCommand());
    encoded = request.get().getPersistence();
    assertFalse(encoded.getBound());
    assertFalse(encoded.getWriteAllowed());
    assertEquals("NOT_OBSERVED", encoded.getSaveEvent());
    assertFalse(encoded.getDiagnosticCodeIsNull());
    assertEquals("SXB-SAVE-MAP-ACCESS", encoded.getDiagnosticCode());
  }

  @Test
  void rejectsNullCommandAndInvalidNativeTextShape() {
    AtomicInteger calls = new AtomicInteger();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          calls.incrementAndGet();
          return DiagnosticResponseFixturesV1.resolvedText("native-report");
        });
    assertThrows(NullPointerException.class, () -> DiagnosticReportV1.render(null, null));
    assertEquals(0, calls.get());

    DiagnosticCommandV1.bindNativeTransport(
        value ->
            DiagnosticResponseFixturesV1.response(
                sxb.protocol.LiveStatus.RESOLVED, null, null, null, null, null));
    assertThrows(
        IllegalStateException.class,
        () -> DiagnosticReportV1.render(DiagnosticCommandV1.CHECK, null));
  }
}
