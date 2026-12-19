// 验证面向 UI 的持久化状态投影只暴露轻量身份与状态字段，不泄漏生成标识等内部细节。
// 不变量：保存失败事件在后续成功读取后仍保持可见；未绑定状态一律禁止写入。
// 失败时检查 LoadOutcome 到摘要的映射以及诊断码透传是否被改动。

package org.sectorbourse.contracts.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;

/** 测试轻量级 UI 安全的持久化状态投影。 */
class PersistenceStatusSummaryV1Test {
  @Test
  void activeOutcomeKeepsOnlyLightweightIdentityAndStatus() {
    PersistenceStatusSummaryV1 summary =
        PersistenceStatusSummaryV1.bound(
            new LoadOutcome(
                LoadStatus.ACTIVE,
                null,
                null,
                Collections.<GenerationDomain, String>emptyMap(),
                null,
                null),
            true,
            false,
            false);

    assertTrue(summary.bound());
    assertEquals("ACTIVE", summary.statusCode());
    assertTrue(summary.mapIdentityStable());
    assertFalse(summary.physicalAtomicityProven());
    assertTrue(summary.writeAllowed());
    assertFalse(summary.writePipelineEnabled());
    assertEquals(PersistenceSaveEventV1.NOT_OBSERVED, summary.saveEvent());
    assertFalse(summary.generationId().isPresent());
  }

  @Test
  void saveFailureRemainsVisibleAfterASuccessfulReadObservation() {
    PersistenceStatusSummaryV1 active =
        PersistenceStatusSummaryV1.bound(
            new LoadOutcome(
                LoadStatus.ACTIVE,
                null,
                null,
                Collections.<GenerationDomain, String>emptyMap(),
                null,
                null),
            true,
            false,
            false);

    PersistenceStatusSummaryV1 failed =
        active.withSaveEvent(PersistenceSaveEventV1.SAVE_FAILED, "SXB-SAVE-CALLBACK-FAILED");

    assertEquals("ACTIVE", failed.statusCode());
    assertEquals(PersistenceSaveEventV1.SAVE_FAILED, failed.saveEvent());
    assertEquals("SXB-SAVE-CALLBACK-FAILED", failed.saveEventDiagnosticCode().get());
    assertTrue(failed.writeAllowed());
    assertFalse(failed.writePipelineEnabled());
  }

  @Test
  void unavailableSummaryNeverAllowsWrites() {
    PersistenceStatusSummaryV1 summary =
        PersistenceStatusSummaryV1.unavailable("SXB-SAVE-MAP-ACCESS");

    assertFalse(summary.bound());
    assertEquals("UNAVAILABLE", summary.statusCode());
    assertEquals("SXB-SAVE-MAP-ACCESS", summary.diagnosticCode().get());
    assertEquals(PersistenceSaveEventV1.NOT_OBSERVED, summary.saveEvent());
    assertFalse(summary.writeAllowed());
    assertFalse(summary.writePipelineEnabled());
  }
}
