/*
 * 职责：收集终端帧时、渲染、JNI/持久化阶段百分位、GC 与堆，并把实测报告写入 common 诊断目录。
 * 边界：采样器和最近报告路径由当前 Campaign 诊断状态持有；静态入口只解析当前会话，不保存跨战役样本。
 * 失败语义：未绑定战役会静默跳过采样或返回空报告；写入失败不阻断终端关闭，没有样本时明确为 unavailable。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;
import org.sectorbourse.diagnostics.RuntimePersistenceStageV1;
import org.sectorbourse.diagnostics.RuntimeUiStageV1;

/** Starsector 终端运行时性能证据的 owner-thread 入口。 */
public final class RuntimePerformanceTelemetryV1 {
  public static final String PATH = "sector_bourse/diagnostics/latest-runtime-metrics.json";
  public static final String FALLBACK_PATH = "sector_bourse/latest-runtime-metrics.json";

  private static final Logger LOG = Logger.getLogger(RuntimePerformanceTelemetryV1.class);

  /** 无实例字段的静态入口路由器；所有可变成分均来自当前 Campaign 诊断状态。 */
  private static final RuntimePerformanceAccessV1 SAMPLER = new RuntimePerformanceAccessV1();

  private RuntimePerformanceTelemetryV1() {}

  /** 在新终端会话开始时清空帧时、渲染、JNI 和 GC 基线，保留跨会话持久化样本。 */
  public static void beginSession() {
    SAMPLER.resetSessionMetrics();
  }

  /** 记录一次主线程帧入口时间。 */
  public static void recordFrame(long nowNanos) {
    SAMPLER.recordFrame(nowNanos);
  }

  /** 在指定战役诊断状态中记录一次主线程帧入口时间。 */
  public static void recordFrame(StarsectorCampaignDiagnosticsV1 diagnostics, long nowNanos) {
    if (diagnostics != null) {
      diagnostics.recordPerformanceFrame(nowNanos);
    }
  }

  /** 记录一次终端渲染主体耗时。 */
  public static void recordRenderDuration(long durationNanos) {
    warnRenderBudget(durationNanos);
    SAMPLER.recordRenderDuration(durationNanos);
  }

  /** 在指定战役诊断状态中记录一次终端渲染主体耗时。 */
  public static void recordRenderDuration(
      StarsectorCampaignDiagnosticsV1 diagnostics, long durationNanos) {
    warnRenderBudget(durationNanos);
    if (diagnostics != null) {
      diagnostics.recordPerformanceRenderDuration(durationNanos);
    }
  }

  private static void warnRenderBudget(long durationNanos) {
    // 单帧超过 30 FPS 的最短帧时只记录稳定诊断，不中断绘制；同一战役的渲染阶段只保留首条。
    if (durationNanos >= RuntimePerformanceSamplerV1.RENDER_SOFT_BUDGET_NANOS) {
      SectorBourseDiagnosticLog.severeWarning(
          LOG,
          "SXB-PERF-BUDGET-EXCEEDED",
          "stage=render;softBudgetMs="
              + (RuntimePerformanceSamplerV1.RENDER_SOFT_BUDGET_NANOS / 1_000_000L));
    }
  }

  /** 记录一次 Rust JNI 读取阶段耗时。 */
  public static void recordJniStage(RuntimeJniStageV1 stage, long durationNanos) {
    SAMPLER.recordJniStage(stage, durationNanos);
  }

  /** 记录一次终端主线程业务阶段耗时。 */
  public static void recordUiStage(RuntimeUiStageV1 stage, long durationNanos) {
    SAMPLER.recordUiStage(stage, durationNanos);
  }

  /** 记录一次游戏内持久化阶段耗时；样本跨终端对话框会话保留。 */
  public static void recordPersistenceStage(RuntimePersistenceStageV1 stage, long durationNanos) {
    SAMPLER.recordPersistenceStage(stage, durationNanos);
  }

  /** 在指定战役诊断状态中记录一次游戏内持久化阶段耗时。 */
  public static void recordPersistenceStage(
      StarsectorCampaignDiagnosticsV1 diagnostics,
      RuntimePersistenceStageV1 stage,
      long durationNanos) {
    if (diagnostics != null) {
      diagnostics.recordPerformancePersistenceStage(stage, durationNanos);
    }
  }

  /** 返回当前采样窗口的不可变快照。 */
  public static RuntimePerformanceSamplerV1.SnapshotV1 snapshot() {
    return SAMPLER.snapshot();
  }

  /** 返回最近一次成功写出的报告路径；尚未写出时为空。 */
  public static String lastReportPath() {
    return SAMPLER.lastReportPath();
  }

  /** 写出当前会话性能报告；成功时返回 common 相对路径。 */
  public static Optional<String> writeReport(String sessionId) {
    return SAMPLER.writeReport(sessionId);
  }

  /** 写出指定战役会话的性能报告；成功时返回 common 相对路径。 */
  public static Optional<String> writeReport(
      StarsectorCampaignDiagnosticsV1 diagnostics, String sessionId) {
    return writeReportFor(diagnostics, sessionId);
  }

  private static Optional<String> writeReportFor(
      StarsectorCampaignDiagnosticsV1 diagnostics, String sessionId) {
    if (diagnostics == null || diagnostics.isClosed()) {
      return Optional.empty();
    }
    try {
      String text = toJson(sessionId, diagnostics.performanceSnapshot()).toString(2);
      try {
        Global.getSettings().writeTextFileToCommon(PATH, text);
        diagnostics.markPerformanceReportPath(PATH);
        return Optional.of(PATH);
      } catch (IOException firstFailure) {
        Global.getSettings().writeTextFileToCommon(FALLBACK_PATH, text);
        diagnostics.markPerformanceReportPath(FALLBACK_PATH);
        return Optional.of(FALLBACK_PATH);
      }
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][PERF] runtime metrics report write failed.", failure);
      return Optional.empty();
    }
  }

  private static JSONObject toJson(
      String sessionId, RuntimePerformanceSamplerV1.SnapshotV1 snapshot) throws JSONException {
    JSONObject root = new JSONObject();
    root.put("schemaVersion", 4);
    root.put("sessionId", sessionId == null ? "" : sessionId);
    root.put("generatedAt", Instant.now().toString());
    root.put("samplingWindowMs", millis(snapshot.elapsedNanos()));
    root.put("frame", frameJson(snapshot));
    root.put("render", renderJson(snapshot));
    root.put("jni", jniJson(snapshot));
    root.put("uiStages", uiStagesJson(snapshot));
    root.put("persistence", persistenceJson(snapshot));
    root.put("jvm", jvmJson(snapshot));
    root.put("display", displayJson());
    root.put("vram", "requires external OS/GPU counter sampling");
    return root;
  }

  private static JSONObject frameJson(RuntimePerformanceSamplerV1.SnapshotV1 snapshot)
      throws JSONException {
    JSONObject frame = new JSONObject();
    frame.put("samples", snapshot.frameSampleCount());
    putMetric(frame, "p50Ms", snapshot.frameP50Nanos());
    putMetric(frame, "p95Ms", snapshot.frameP95Nanos());
    putMetric(frame, "p99Ms", snapshot.frameP99Nanos());
    putMetric(frame, "meanMs", snapshot.frameMeanNanos());
    frame.put(
        "averageFps",
        snapshot.averageFps() < 0.0d ? JSONObject.NULL : round3(snapshot.averageFps()));
    return frame;
  }

  private static JSONObject renderJson(RuntimePerformanceSamplerV1.SnapshotV1 snapshot)
      throws JSONException {
    JSONObject render = new JSONObject();
    render.put("samples", snapshot.renderSampleCount());
    putMetric(render, "p50Ms", snapshot.renderP50Nanos());
    putMetric(render, "p95Ms", snapshot.renderP95Nanos());
    putMetric(render, "p99Ms", snapshot.renderP99Nanos());
    putMetric(render, "meanMs", snapshot.renderMeanNanos());
    return render;
  }

  private static JSONObject jniJson(RuntimePerformanceSamplerV1.SnapshotV1 snapshot)
      throws JSONException {
    JSONObject jni = new JSONObject();
    for (RuntimePerformanceSamplerV1.JniStageSnapshotV1 stage : snapshot.jniStages()) {
      JSONObject metrics = new JSONObject();
      metrics.put("samples", stage.sampleCount());
      putMetric(metrics, "p50Ms", stage.p50Nanos());
      putMetric(metrics, "p95Ms", stage.p95Nanos());
      putMetric(metrics, "p99Ms", stage.p99Nanos());
      putMetric(metrics, "meanMs", stage.meanNanos());
      jni.put(stage.stage().code(), metrics);
    }
    return jni;
  }

  private static JSONObject persistenceJson(RuntimePerformanceSamplerV1.SnapshotV1 snapshot)
      throws JSONException {
    JSONObject persistence = new JSONObject();
    for (RuntimePerformanceSamplerV1.PersistenceStageSnapshotV1 stage :
        snapshot.persistenceStages()) {
      JSONObject metrics = new JSONObject();
      metrics.put("samples", stage.sampleCount());
      putMetric(metrics, "p50Ms", stage.p50Nanos());
      putMetric(metrics, "p95Ms", stage.p95Nanos());
      putMetric(metrics, "p99Ms", stage.p99Nanos());
      putMetric(metrics, "meanMs", stage.meanNanos());
      persistence.put(stage.stage().code(), metrics);
    }
    return persistence;
  }

  private static JSONObject uiStagesJson(RuntimePerformanceSamplerV1.SnapshotV1 snapshot)
      throws JSONException {
    JSONObject stages = new JSONObject();
    for (RuntimePerformanceSamplerV1.UiStageSnapshotV1 stage : snapshot.uiStages()) {
      JSONObject metrics = new JSONObject();
      metrics.put("samples", stage.sampleCount());
      putMetric(metrics, "p50Ms", stage.p50Nanos());
      putMetric(metrics, "p95Ms", stage.p95Nanos());
      putMetric(metrics, "p99Ms", stage.p99Nanos());
      putMetric(metrics, "meanMs", stage.meanNanos());
      stages.put(stage.stage().code(), metrics);
    }
    return stages;
  }

  private static JSONObject jvmJson(RuntimePerformanceSamplerV1.SnapshotV1 snapshot)
      throws JSONException {
    JSONObject jvm = new JSONObject();
    jvm.put("availableProcessors", snapshot.availableProcessors());
    jvm.put("gcCollections", snapshot.gcCollections());
    jvm.put("gcTimeMs", snapshot.gcTimeMillis());
    jvm.put("heapUsedMb", round3(snapshot.heapUsedBytes() / (1024.0d * 1024.0d)));
    jvm.put("heapCommittedMb", round3(snapshot.heapCommittedBytes() / (1024.0d * 1024.0d)));
    jvm.put("heapMaxMb", round3(snapshot.heapMaxBytes() / (1024.0d * 1024.0d)));
    return jvm;
  }

  private static JSONObject displayJson() throws JSONException {
    JSONObject display = new JSONObject();
    boolean created = false;
    try {
      created = Display.isCreated();
    } catch (RuntimeException | LinkageError ignored) {
      created = false;
    }
    display.put("available", created);
    if (created) {
      display.put("width", Display.getWidth());
      display.put("height", Display.getHeight());
      display.put("renderer", safeGlString(GL11.GL_RENDERER));
      display.put("vendor", safeGlString(GL11.GL_VENDOR));
      display.put("version", safeGlString(GL11.GL_VERSION));
    }
    return display;
  }

  private static String safeGlString(int name) {
    try {
      String value = GL11.glGetString(name);
      return value == null ? "" : value;
    } catch (RuntimeException | LinkageError failure) {
      return "";
    }
  }

  private static void putMetric(JSONObject target, String key, long nanos) throws JSONException {
    target.put(key, nanos < 0L ? JSONObject.NULL : round3(nanos / 1_000_000.0d));
  }

  private static double millis(long nanos) {
    return round3(Math.max(0L, nanos) / 1_000_000.0d);
  }

  private static double round3(double value) {
    return Double.parseDouble(String.format(Locale.ROOT, "%.3f", value));
  }

  private static StarsectorCampaignDiagnosticsV1 currentCampaignDiagnostics() {
    try {
      return SectorBourseModPlugin.currentCampaignDiagnostics();
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static RuntimePerformanceSamplerV1.SnapshotV1 emptySnapshot() {
    return new RuntimePerformanceSamplerV1().snapshot();
  }

  /** 无状态访问器，所有采样数据都存放在当前 Campaign 诊断状态中。 */
  private static final class RuntimePerformanceAccessV1 {
    private RuntimePerformanceAccessV1() {}

    void resetSessionMetrics() {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      if (diagnostics != null) {
        diagnostics.beginPerformanceSession();
      }
    }

    void recordFrame(long nowNanos) {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      if (diagnostics != null) {
        diagnostics.recordPerformanceFrame(nowNanos);
      }
    }

    void recordRenderDuration(long durationNanos) {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      if (diagnostics != null) {
        diagnostics.recordPerformanceRenderDuration(durationNanos);
      }
    }

    void recordJniStage(RuntimeJniStageV1 stage, long durationNanos) {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      if (diagnostics != null) {
        diagnostics.recordPerformanceJniStage(stage, durationNanos);
      }
    }

    void recordUiStage(RuntimeUiStageV1 stage, long durationNanos) {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      if (diagnostics != null) {
        diagnostics.recordPerformanceUiStage(stage, durationNanos);
      }
    }

    void recordPersistenceStage(RuntimePersistenceStageV1 stage, long durationNanos) {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      if (diagnostics != null) {
        diagnostics.recordPerformancePersistenceStage(stage, durationNanos);
      }
    }

    RuntimePerformanceSamplerV1.SnapshotV1 snapshot() {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      return diagnostics == null || diagnostics.isClosed()
          ? emptySnapshot()
          : diagnostics.performanceSnapshot();
    }

    String lastReportPath() {
      StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
      return diagnostics == null ? "" : diagnostics.lastPerformanceReportPath();
    }

    Optional<String> writeReport(String sessionId) {
      return writeReportFor(currentCampaignDiagnostics(), sessionId);
    }
  }
}
