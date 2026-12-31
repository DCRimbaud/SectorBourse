/*
 * 职责：验证战役诊断状态在去重、有界 UI 最近行、性能采样、关闭和静态字段边界上的生命周期契约。
 * 边界：只操作纯内存诊断对象和类元数据，不读取游戏全局对象、存档或文件。
 * 最近修改：2026-12-23。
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

    first.appendUiLog("SUMMARY", "first-owner-line");
    assertTrue(first.recentUiLines().contains("first-owner-line"));
    assertFalse(second.recentUiLines().contains("first-owner-line"));
    first.clearUiSessionLog();
    assertEquals("", first.recentUiLines());
    second.appendUiLog("DETAIL", "second-owner-line");
    assertTrue(second.recentUiLines().contains("second-owner-line"));
  }

  @Test
  void uiRecentLinesAreBoundedAndIgnoreControlCharacters() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, true);
    for (int index = 0; index < 100; index++) {
      diagnostics.appendUiLog("SUMMARY", "line-" + index + "\n\u202e");
    }
    String recent = diagnostics.recentUiLines();
    assertEquals(80, countNewlines(recent));
    assertFalse(recent.contains("line-0\n"));
    assertTrue(recent.contains("line-99"));
    assertFalse(recent.contains("\u202e"));
    diagnostics.clearUiSessionLog();
    assertEquals("", diagnostics.recentUiLines());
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
    diagnostics.appendUiLog("SUMMARY", "late-ui-line");
    assertEquals("", diagnostics.recentUiLines());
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
      "org.sectorbourse.adapters.starsector.diagnostics.StarsectorCommonDiagnosticsDirectoryV1",
      "org.sectorbourse.adapters.starsector.diagnostics.StarsectorDiagnosticIncidentSessionV1",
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
    if (!Modifier.isFinal(field.getModifiers())) {
      return false;
    }
    String key = owner.getName() + "." + field.getName();
    // 字体解析缓存是每线程固定槽位、只保存进程级字体资源；它不引用战役对象，
    // 也不跨战役保存任何玩家或市场状态。显式列入白名单，避免放宽其他静态容器。
    if (java.lang.ThreadLocal.class.isAssignableFrom(field.getType())) {
      return key.equals(
          "org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1.RESOLUTION_CACHE");
    }
    if (!java.util.Map.class.isAssignableFrom(field.getType())) {
      return false;
    }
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

  private static int countNewlines(String value) {
    int count = 0;
    for (int index = 0; index < value.length(); index++) {
      if (value.charAt(index) == '\n') {
        count++;
      }
    }
    return count;
  }
}
