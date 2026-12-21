/*
 * 职责：验证战役诊断状态在去重、异常节流、写入配额、性能采样、关闭和静态字段边界上的生命周期契约。
 * 边界：只操作纯内存诊断对象和类元数据，不读取游戏全局对象、存档或文件。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;
import org.sectorbourse.diagnostics.RuntimePersistenceStageV1;

class DiagnosticsLifecycleOwnerTest {
  @Test
  void campaignOwnersKeepIndependentDeduplicationAndBudgets() {
    StarsectorCampaignDiagnosticsV1 first = new StarsectorCampaignDiagnosticsV1(true, true);
    StarsectorCampaignDiagnosticsV1 second = new StarsectorCampaignDiagnosticsV1(true, true);

    assertNotSame(first, second);
    assertTrue(first.logsEnabled());
    assertTrue(first.developerMode());
    assertTrue(first.shouldEmit("same-summary"));
    assertFalse(first.shouldEmit("same-summary"));
    assertTrue(second.shouldEmit("same-summary"));
    assertTrue(first.claimDiagnosticOnce("font.load"));
    assertFalse(first.claimDiagnosticOnce("font.load"));
    assertTrue(second.claimDiagnosticOnce("font.load"));

    assertTrue(first.issueCaptureAllowed("UI_WARNING", 1_000L, 30_000L));
    first.markIssueCaptured("UI_WARNING", 1_000L);
    assertFalse(first.issueCaptureAllowed("UI_WARNING", 2_000L, 30_000L));
    assertTrue(first.issueCaptureAllowed("UI_WARNING", 31_000L, 30_000L));
    assertTrue(second.issueCaptureAllowed("UI_WARNING", 2_000L, 30_000L));
    first.resetIssueDeduplication();
    assertTrue(first.issueCaptureAllowed("UI_WARNING", 2_000L, 30_000L));

    assertTrue(first.reserveUiLogWriteChars(60L, 100L));
    assertFalse(first.reserveUiLogWriteChars(50L, 100L));
    assertTrue(first.reserveUiLogWriteChars(40L, 100L));
    assertFalse(first.reserveUiLogWriteChars(1L, 100L));
    assertTrue(second.reserveUiLogWriteChars(100L, 100L));
  }

  @Test
  void summaryDedupeRotatesAtTheBoundedWindowBoundary() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, false);

    for (int index = 0; index < StarsectorCampaignDiagnosticsV1.MAX_EMITTED_DETAILS; index++) {
      assertTrue(diagnostics.shouldEmit("detail-" + index));
    }
    assertTrue(diagnostics.shouldEmit("detail-after-rotation"));
    assertTrue(diagnostics.shouldEmit("detail-0"));
  }

  @Test
  void terminalSessionResetPreservesPersistenceSamplesOnlyInsideOneCampaign() {
    StarsectorCampaignDiagnosticsV1 first = new StarsectorCampaignDiagnosticsV1(true, false);
    StarsectorCampaignDiagnosticsV1 second = new StarsectorCampaignDiagnosticsV1(true, false);

    first.recordPerformanceFrame(1_000L);
    first.recordPerformanceFrame(2_000_000L);
    first.recordPerformanceRenderDuration(500_000L);
    first.recordPerformanceJniStage(RuntimeJniStageV1.RISK, 250_000L);
    first.recordPerformancePersistenceStage(RuntimePersistenceStageV1.SAVE, 750_000L);
    first.beginPerformanceSession();

    RuntimePerformanceSamplerV1.SnapshotV1 sameCampaign = first.performanceSnapshot();
    assertEquals(0, sameCampaign.frameSampleCount());
    assertEquals(0, sameCampaign.renderSampleCount());
    assertEquals(0, sameCampaign.jniStages().get(RuntimeJniStageV1.RISK.ordinal()).sampleCount());
    assertEquals(
        1,
        sameCampaign
            .persistenceStages()
            .get(RuntimePersistenceStageV1.SAVE.ordinal())
            .sampleCount());

    RuntimePerformanceSamplerV1.SnapshotV1 nextCampaign = second.performanceSnapshot();
    assertEquals(0, nextCampaign.frameSampleCount());
    assertEquals(
        0,
        nextCampaign
            .persistenceStages()
            .get(RuntimePersistenceStageV1.SAVE.ordinal())
            .sampleCount());
  }

  @Test
  void closedOwnerRejectsLateLoggingSamplingAndBudgetWrites() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, true);
    diagnostics.close();

    assertTrue(diagnostics.isClosed());
    assertFalse(diagnostics.logsEnabled());
    assertFalse(diagnostics.developerMode());
    assertFalse(diagnostics.shouldEmit("late-summary"));
    assertFalse(diagnostics.issueCaptureAllowed("LATE", 1L, 30_000L));
    assertFalse(diagnostics.reserveUiLogWriteChars(1L, 100L));
    diagnostics.recordPerformanceFrame(2_000_000L);
    diagnostics.recordPerformanceRenderDuration(1L);
    diagnostics.recordPerformancePersistenceStage(RuntimePersistenceStageV1.SAVE, 1L);
    assertEquals(0, diagnostics.performanceSnapshot().frameSampleCount());
    assertEquals("", diagnostics.lastPerformanceReportPath());
  }

  @Test
  void diagnosticClassesHoldNoStaticCampaignScopedState() throws Exception {
    String[] classes = {
      "org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1",
      "org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog",
      "org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1",
      "org.sectorbourse.adapters.starsector.ui.TerminalUiRuntimeLog",
      "org.sectorbourse.adapters.starsector.ui.TerminalUiDiagnosticBundle",
      "org.sectorbourse.adapters.starsector.ui.StarsectorTerminalTestTools",
      "org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1",
      "org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext",
      "org.sectorbourse.adapters.starsector.StarsectorCampaignSessionV1",
      "org.sectorbourse.adapters.starsector.SectorBourseModPlugin"
    };

    for (String name : classes) {
      Class<?> type =
          Class.forName(name, false, DiagnosticsLifecycleOwnerTest.class.getClassLoader());
      for (Field field : type.getDeclaredFields()) {
        if (!Modifier.isStatic(field.getModifiers())) {
          continue;
        }
        assertTrue(
            Modifier.isFinal(field.getModifiers()),
            "Static diagnostic field must be final: " + name + "." + field.getName());
        boolean constantValue =
            field.getType().isPrimitive()
                || field.getType() == String.class
                || field.getType().getName().equals("java.lang.Class");
        assertTrue(
            constantValue
                || hasNoInstanceStateFields(field.getType())
                || isAllowedProcessResourceCache(type, field),
            "Static diagnostic reference must be immutable or stateless: "
                + name
                + "."
                + field.getName());
      }
    }
  }

  private static boolean isAllowedProcessResourceCache(Class<?> owner, Field field) {
    if (!Modifier.isFinal(field.getModifiers())
        || !java.util.Map.class.isAssignableFrom(field.getType())) {
      return false;
    }
    String key = owner.getName() + "." + field.getName();
    return key.equals("org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1.CACHE")
        || key.equals(
            "org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1.FAILED")
        || key.equals(
            "org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext.SPRITES")
        || key.equals(
            "org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext.SPRITE_SIZES");
  }

  private static boolean hasNoInstanceStateFields(Class<?> type) {
    if (type.getName().equals("org.apache.log4j.Logger")) {
      return true;
    }
    for (Field field : type.getDeclaredFields()) {
      if (!Modifier.isStatic(field.getModifiers())) {
        return false;
      }
    }
    return true;
  }
}
