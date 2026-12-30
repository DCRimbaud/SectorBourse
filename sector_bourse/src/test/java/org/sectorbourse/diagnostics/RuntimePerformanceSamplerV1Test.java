/*
 * 职责：验证主线程业务阶段的固定容量采样、百分位、阶段隔离和会话重置语义。
 * 边界：只测试纯 Java 采样器，不依赖 Starsector、JNI 或真实性能阈值。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

final class RuntimePerformanceSamplerV1Test {
  @Test
  void uiStagesComputePercentilesAndRemainIsolated() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    sampler.recordUiStage(RuntimeUiStageV1.DAY_ADVANCE, 1_000_000L);
    sampler.recordUiStage(RuntimeUiStageV1.DAY_ADVANCE, 2_000_000L);
    sampler.recordUiStage(RuntimeUiStageV1.DAY_ADVANCE, 3_000_000L);
    sampler.recordUiStage(RuntimeUiStageV1.DAY_ADVANCE, 4_000_000L);
    sampler.recordUiStage(RuntimeUiStageV1.ECONOMY_REFRESH, 8_000_000L);

    RuntimePerformanceSamplerV1.SnapshotV1 snapshot = sampler.snapshot();
    RuntimePerformanceSamplerV1.UiStageSnapshotV1 day = snapshot.uiStages().get(0);
    RuntimePerformanceSamplerV1.UiStageSnapshotV1 economy = snapshot.uiStages().get(1);
    RuntimePerformanceSamplerV1.UiStageSnapshotV1 region = snapshot.uiStages().get(2);

    assertEquals(RuntimeUiStageV1.DAY_ADVANCE, day.stage());
    assertEquals(4, day.sampleCount());
    assertEquals(2_000_000L, day.p50Nanos());
    assertEquals(4_000_000L, day.p95Nanos());
    assertEquals(2_500_000L, day.meanNanos());
    assertEquals(1, economy.sampleCount());
    assertEquals(8_000_000L, economy.p50Nanos());
    assertEquals(0, region.sampleCount());
    assertEquals(-1L, region.p50Nanos());
    assertEquals(-1L, region.meanNanos());
  }

  @Test
  void sessionResetClearsUiStagesButKeepsPersistenceSamples() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    sampler.recordUiStage(RuntimeUiStageV1.REGION_REBUILD, 5_000_000L);
    sampler.recordPersistenceStage(RuntimePersistenceStageV1.SAVE, 7_000_000L);

    sampler.resetSessionMetrics();
    RuntimePerformanceSamplerV1.SnapshotV1 snapshot = sampler.snapshot();

    assertEquals(0, snapshot.uiStages().get(2).sampleCount());
    assertEquals(1, snapshot.persistenceStages().get(3).sampleCount());
    assertEquals(7_000_000L, snapshot.persistenceStages().get(3).p50Nanos());
  }

  @Test
  void invalidUiStageInputsAndCodesFailClosed() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    assertThrows(IllegalArgumentException.class, () -> sampler.recordUiStage(null, 1_000_000L));
    assertThrows(
        IllegalArgumentException.class,
        () -> sampler.recordUiStage(RuntimeUiStageV1.DAY_ADVANCE, -1L));
    assertThrows(IllegalArgumentException.class, () -> RuntimeUiStageV1.fromCode("UNKNOWN"));
    assertEquals(RuntimeUiStageV1.DAY_ADVANCE, RuntimeUiStageV1.fromCode("DAY"));
  }
}
