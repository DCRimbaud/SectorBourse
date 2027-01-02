/*
 * 职责：验证性能软预算阈值与稳定诊断码确实接在日切、JNI 和渲染三个生产观察点。
 * 边界：只读取常量与生产源码契约，不启动游戏或构造真实性能故障。
 * 失败语义：阈值漂移或任一观察点丢失稳定码时失败，避免性能问题重新退化为只有百分位报告。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;

class RuntimePerformanceBudgetContractTest {
  @Test
  void documentedSoftBudgetsAndProductionObservationPointsStayWired() throws IOException {
    assertEquals(2_000_000L, RuntimePerformanceSamplerV1.JNI_STAGE_SOFT_BUDGET_NANOS);
    assertEquals(33_333_333L, RuntimePerformanceSamplerV1.RENDER_SOFT_BUDGET_NANOS);

    String authority =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingAuthorityV1.java");
    String runtimeSession =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingRuntimeSessionV1.java");
    String telemetry =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/diagnostics/"
                + "RuntimePerformanceTelemetryV1.java");

    assertTrue(authority.contains("DAY_ADVANCE_SOFT_BUDGET_MICROS = 50_000L"));
    assertTrue(authority.contains("\"SXB-PERF-BUDGET-EXCEEDED\""));
    assertTrue(authority.contains("stage=day_advance_sync"));
    assertTrue(authority.contains("stage=day_advance_async"));
    assertTrue(runtimeSession.contains("\"SXB-PERF-BUDGET-EXCEEDED\""));
    assertTrue(runtimeSession.contains("RuntimePerformanceSamplerV1.JNI_STAGE_SOFT_BUDGET_NANOS"));
    assertTrue(telemetry.contains("\"SXB-PERF-BUDGET-EXCEEDED\""));
    assertTrue(telemetry.contains("RuntimePerformanceSamplerV1.RENDER_SOFT_BUDGET_NANOS"));
  }

  private static String read(String relativePath) throws IOException {
    Path path = Paths.get(relativePath);
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }
}
