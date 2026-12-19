/*
 * 测试职责：验证运行时性能采样器的百分位、环形容量、重置和非法输入语义。
 * 边界：纯 JVM 测试，不访问游戏、OpenGL 或文件系统。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class RuntimePerformanceSamplerV1Test {
  @Test
  void computesDeterministicFrameAndRenderPercentiles() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    long now = 1_000L;
    sampler.recordFrame(now);
    for (int index = 1; index <= 100; index++) {
      now += index > 95 ? 50_000_000L : index > 90 ? 20_000_000L : 10_000_000L;
      sampler.recordFrame(now);
      sampler.recordRenderDuration(index > 95 ? 15_000_000L : index > 90 ? 5_000_000L : 2_000_000L);
    }

    RuntimePerformanceSamplerV1.SnapshotV1 snapshot = sampler.snapshot();

    assertEquals(100, snapshot.frameSampleCount());
    assertEquals(10_000_000L, snapshot.frameP50Nanos());
    assertEquals(20_000_000L, snapshot.frameP95Nanos());
    assertEquals(50_000_000L, snapshot.frameP99Nanos());
    assertEquals(100, snapshot.renderSampleCount());
    assertEquals(2_000_000L, snapshot.renderP50Nanos());
    assertEquals(5_000_000L, snapshot.renderP95Nanos());
    assertEquals(15_000_000L, snapshot.renderP99Nanos());
    assertTrue(snapshot.averageFps() > 0.0d);
    assertTrue(snapshot.heapUsedBytes() >= 0L);
    assertTrue(snapshot.gcCollections() >= 0L);
  }

  @Test
  void boundsHistoryToCapacityAndResetClearsSamples() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    sampler.recordFrame(1L);
    for (int index = 1; index <= RuntimePerformanceSamplerV1.CAPACITY + 10; index++) {
      sampler.recordFrame(1L + index * 1_000_000L);
      sampler.recordRenderDuration(index);
      sampler.recordJniStage(RuntimeJniStageV1.RISK, index);
      sampler.recordPersistenceStage(RuntimePersistenceStageV1.SAVE, index);
    }

    RuntimePerformanceSamplerV1.SnapshotV1 bounded = sampler.snapshot();
    assertEquals(RuntimePerformanceSamplerV1.CAPACITY, bounded.frameSampleCount());
    assertEquals(RuntimePerformanceSamplerV1.CAPACITY, bounded.renderSampleCount());
    assertEquals(
        RuntimePerformanceSamplerV1.CAPACITY,
        bounded.jniStages().get(RuntimeJniStageV1.RISK.ordinal()).sampleCount());
    assertEquals(
        RuntimePerformanceSamplerV1.CAPACITY,
        bounded.persistenceStages().get(RuntimePersistenceStageV1.SAVE.ordinal()).sampleCount());
    RuntimePerformanceSamplerV1.SnapshotV1 copied = sampler.snapshot();
    sampler.recordJniStage(RuntimeJniStageV1.RISK, 99L);
    assertEquals(
        RuntimePerformanceSamplerV1.CAPACITY,
        copied.jniStages().get(RuntimeJniStageV1.RISK.ordinal()).sampleCount());

    sampler.reset();
    RuntimePerformanceSamplerV1.SnapshotV1 empty = sampler.snapshot();
    assertEquals(0, empty.frameSampleCount());
    assertEquals(-1L, empty.frameP50Nanos());
    assertEquals(-1.0d, empty.averageFps());
    for (RuntimePerformanceSamplerV1.JniStageSnapshotV1 stage : empty.jniStages()) {
      assertEquals(0, stage.sampleCount());
      assertEquals(-1L, stage.p50Nanos());
      assertEquals(-1L, stage.p95Nanos());
      assertEquals(-1L, stage.p99Nanos());
      assertEquals(-1L, stage.meanNanos());
    }
    for (RuntimePerformanceSamplerV1.PersistenceStageSnapshotV1 stage : empty.persistenceStages()) {
      assertEquals(0, stage.sampleCount());
      assertEquals(-1L, stage.p50Nanos());
      assertEquals(-1L, stage.p95Nanos());
      assertEquals(-1L, stage.p99Nanos());
      assertEquals(-1L, stage.meanNanos());
    }
  }

  @Test
  void recordsJniStagesIndependentlyInStableOrder() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    for (int index = 1; index <= 100; index++) {
      long observationNanos = index > 95 ? 15_000_000L : index > 90 ? 5_000_000L : 1_000_000L;
      sampler.recordJniStage(RuntimeJniStageV1.OBSERVATION, observationNanos);
      sampler.recordJniStage(RuntimeJniStageV1.MARKET, index * 1_000L);
    }
    sampler.recordJniStage(RuntimeJniStageV1.ACCOUNT, 1L);
    sampler.recordJniStage(RuntimeJniStageV1.ACCOUNT, 3L);
    sampler.recordJniStage(RuntimeJniStageV1.ACCOUNT, 2L);

    List<RuntimePerformanceSamplerV1.JniStageSnapshotV1> stages = sampler.snapshot().jniStages();

    assertEquals(RuntimeJniStageV1.values().length, stages.size());
    assertEquals(RuntimeJniStageV1.OBSERVATION, stages.get(0).stage());
    assertEquals(RuntimeJniStageV1.MARKET, stages.get(1).stage());
    assertEquals(RuntimeJniStageV1.ACCOUNT, stages.get(2).stage());
    assertEquals(RuntimeJniStageV1.ORDER, stages.get(3).stage());
    assertEquals(RuntimeJniStageV1.RISK, stages.get(4).stage());
    assertEquals(100, stages.get(0).sampleCount());
    assertEquals(1_000_000L, stages.get(0).p50Nanos());
    assertEquals(5_000_000L, stages.get(0).p95Nanos());
    assertEquals(15_000_000L, stages.get(0).p99Nanos());
    assertEquals(1_900_000L, stages.get(0).meanNanos());
    assertEquals(100, stages.get(1).sampleCount());
    assertEquals(50_000L, stages.get(1).p50Nanos());
    assertEquals(95_000L, stages.get(1).p95Nanos());
    assertEquals(99_000L, stages.get(1).p99Nanos());
    assertEquals(50_500L, stages.get(1).meanNanos());
    assertEquals(3, stages.get(2).sampleCount());
    assertEquals(2L, stages.get(2).p50Nanos());
    assertEquals(3L, stages.get(2).p95Nanos());
    assertEquals(3L, stages.get(2).p99Nanos());
    assertEquals(2L, stages.get(2).meanNanos());
    assertEquals(0, stages.get(3).sampleCount());
    assertEquals(-1L, stages.get(3).meanNanos());
    assertEquals(0, stages.get(4).sampleCount());
    assertEquals(-1L, stages.get(4).meanNanos());
    assertThrows(UnsupportedOperationException.class, () -> stages.add(stages.get(0)));
  }

  @Test
  void mapsJniStageCodesAndRejectsInvalidSamples() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();

    assertEquals(RuntimeJniStageV1.OBSERVATION, RuntimeJniStageV1.fromCode("OBS"));
    assertEquals(RuntimeJniStageV1.MARKET, RuntimeJniStageV1.fromCode("MKT"));
    assertEquals(RuntimeJniStageV1.ACCOUNT, RuntimeJniStageV1.fromCode("ACC"));
    assertEquals(RuntimeJniStageV1.ORDER, RuntimeJniStageV1.fromCode("ORD"));
    assertEquals(RuntimeJniStageV1.RISK, RuntimeJniStageV1.fromCode("RSK"));
    assertThrows(IllegalArgumentException.class, () -> RuntimeJniStageV1.fromCode("mkt"));
    assertThrows(IllegalArgumentException.class, () -> RuntimeJniStageV1.fromCode("UNKNOWN"));
    assertThrows(IllegalArgumentException.class, () -> RuntimeJniStageV1.fromCode(null));
    assertThrows(
        IllegalArgumentException.class, () -> sampler.recordJniStage(RuntimeJniStageV1.RISK, -1L));
    assertThrows(IllegalArgumentException.class, () -> sampler.recordJniStage(null, 1L));
  }

  @Test
  void recordsPersistenceStagesAndKeepsThemAcrossTerminalSessionReset() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();
    for (int index = 1; index <= 100; index++) {
      long saveNanos = index > 95 ? 15_000_000L : index > 90 ? 5_000_000L : 1_000_000L;
      sampler.recordPersistenceStage(RuntimePersistenceStageV1.SAVE, saveNanos);
    }
    sampler.recordPersistenceStage(RuntimePersistenceStageV1.WALLET_CHECKPOINT, 1L);
    sampler.recordPersistenceStage(RuntimePersistenceStageV1.WALLET_CHECKPOINT, 3L);
    sampler.recordPersistenceStage(RuntimePersistenceStageV1.WALLET_CHECKPOINT, 2L);
    sampler.recordFrame(1_000L);
    sampler.recordFrame(2_000_000L);
    sampler.recordRenderDuration(1_000L);
    sampler.recordJniStage(RuntimeJniStageV1.RISK, 1_000L);

    RuntimePerformanceSamplerV1.SnapshotV1 beforeReset = sampler.snapshot();
    List<RuntimePerformanceSamplerV1.PersistenceStageSnapshotV1> stages =
        beforeReset.persistenceStages();
    assertEquals(RuntimePersistenceStageV1.values().length, stages.size());
    assertEquals(RuntimePersistenceStageV1.STATE_LOAD, stages.get(0).stage());
    assertEquals(RuntimePersistenceStageV1.RUNTIME_RESTORE, stages.get(1).stage());
    assertEquals(RuntimePersistenceStageV1.BOOTSTRAP, stages.get(2).stage());
    assertEquals(RuntimePersistenceStageV1.SAVE, stages.get(3).stage());
    assertEquals(RuntimePersistenceStageV1.WALLET_CHECKPOINT, stages.get(4).stage());
    assertEquals(100, stages.get(3).sampleCount());
    assertEquals(1_000_000L, stages.get(3).p50Nanos());
    assertEquals(5_000_000L, stages.get(3).p95Nanos());
    assertEquals(15_000_000L, stages.get(3).p99Nanos());
    assertEquals(1_900_000L, stages.get(3).meanNanos());
    assertEquals(3, stages.get(4).sampleCount());
    assertEquals(2L, stages.get(4).p50Nanos());
    assertEquals(3L, stages.get(4).p95Nanos());
    assertEquals(2L, stages.get(4).meanNanos());
    assertEquals(0, stages.get(0).sampleCount());
    assertEquals(-1L, stages.get(0).meanNanos());
    assertThrows(UnsupportedOperationException.class, () -> stages.add(stages.get(0)));
    sampler.recordPersistenceStage(RuntimePersistenceStageV1.STATE_LOAD, 7L);
    assertEquals(0, beforeReset.persistenceStages().get(0).sampleCount());

    sampler.resetSessionMetrics();
    RuntimePerformanceSamplerV1.SnapshotV1 nextSession = sampler.snapshot();
    assertEquals(0, nextSession.frameSampleCount());
    assertEquals(0, nextSession.renderSampleCount());
    assertEquals(0, nextSession.jniStages().get(RuntimeJniStageV1.RISK.ordinal()).sampleCount());
    assertEquals(
        1,
        nextSession
            .persistenceStages()
            .get(RuntimePersistenceStageV1.STATE_LOAD.ordinal())
            .sampleCount());
    assertEquals(
        100,
        nextSession
            .persistenceStages()
            .get(RuntimePersistenceStageV1.SAVE.ordinal())
            .sampleCount());
    assertEquals(
        3,
        nextSession
            .persistenceStages()
            .get(RuntimePersistenceStageV1.WALLET_CHECKPOINT.ordinal())
            .sampleCount());
  }

  @Test
  void mapsPersistenceStageCodesAndRejectsInvalidSamples() {
    RuntimePerformanceSamplerV1 sampler = new RuntimePerformanceSamplerV1();

    assertEquals(RuntimePersistenceStageV1.STATE_LOAD, RuntimePersistenceStageV1.fromCode("LOD"));
    assertEquals(
        RuntimePersistenceStageV1.RUNTIME_RESTORE, RuntimePersistenceStageV1.fromCode("RST"));
    assertEquals(RuntimePersistenceStageV1.BOOTSTRAP, RuntimePersistenceStageV1.fromCode("BOT"));
    assertEquals(RuntimePersistenceStageV1.SAVE, RuntimePersistenceStageV1.fromCode("SAV"));
    assertEquals(
        RuntimePersistenceStageV1.WALLET_CHECKPOINT, RuntimePersistenceStageV1.fromCode("WAL"));
    assertThrows(IllegalArgumentException.class, () -> RuntimePersistenceStageV1.fromCode("sav"));
    assertThrows(IllegalArgumentException.class, () -> RuntimePersistenceStageV1.fromCode("NONE"));
    assertThrows(IllegalArgumentException.class, () -> RuntimePersistenceStageV1.fromCode(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> sampler.recordPersistenceStage(RuntimePersistenceStageV1.SAVE, -1L));
    assertThrows(IllegalArgumentException.class, () -> sampler.recordPersistenceStage(null, 1L));
  }
}
