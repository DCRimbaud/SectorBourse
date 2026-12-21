/*
 * 测试职责：验证单 key 持久化状态摘要只暴露轻量绑定身份、提交序列和保存事件。
 * 失败不变量：保存失败事件在后续成功读取后仍保持可见；未绑定状态一律禁止写入。
 */
package org.sectorbourse.contracts.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PersistenceStatusSummaryV1Test {
  @Test
  void singleKeyBindingKeepsOnlyCurrentRuntimeIdentityAndStatus() {
    PersistenceStatusSummaryV1 summary =
        PersistenceStatusSummaryV1.singleKeyBound("0000000007", 42L, true);

    assertTrue(summary.bound());
    assertEquals("ACTIVE", summary.statusCode());
    assertEquals("0000000007", summary.generationId().get());
    assertEquals(42L, summary.committedSequence().getAsLong());
    assertTrue(summary.mapIdentityStable());
    assertTrue(summary.writeAllowed());
    assertTrue(summary.writePipelineEnabled());
    assertEquals(PersistenceSaveEventV1.NOT_OBSERVED, summary.saveEvent());
  }

  @Test
  void saveFailureRemainsVisibleAfterASuccessfulReadObservation() {
    PersistenceStatusSummaryV1 active =
        PersistenceStatusSummaryV1.singleKeyBound("0000000007", 42L, true);
    PersistenceStatusSummaryV1 failed =
        active.withSaveEvent(PersistenceSaveEventV1.SAVE_FAILED, "SXB-SAVE-CALLBACK-FAILED");

    assertEquals("ACTIVE", failed.statusCode());
    assertEquals("0000000007", failed.generationId().get());
    assertEquals(42L, failed.committedSequence().getAsLong());
    assertEquals(PersistenceSaveEventV1.SAVE_FAILED, failed.saveEvent());
    assertEquals("SXB-SAVE-CALLBACK-FAILED", failed.saveEventDiagnosticCode().get());
    assertTrue(failed.writeAllowed());
    assertTrue(failed.writePipelineEnabled());
  }

  @Test
  void unavailableSummaryNeverAllowsWrites() {
    PersistenceStatusSummaryV1 summary =
        PersistenceStatusSummaryV1.unavailable("SXB-SAVE-MAP-ACCESS");

    assertFalse(summary.bound());
    assertEquals("UNAVAILABLE", summary.statusCode());
    assertFalse(summary.generationId().isPresent());
    assertFalse(summary.committedSequence().isPresent());
    assertEquals("SXB-SAVE-MAP-ACCESS", summary.diagnosticCode().get());
    assertEquals(PersistenceSaveEventV1.NOT_OBSERVED, summary.saveEvent());
    assertFalse(summary.writeAllowed());
    assertFalse(summary.writePipelineEnabled());
  }
}
