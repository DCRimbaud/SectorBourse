/*
 * 职责：保存单个 Campaign 会话独占的故障 incident 句柄、日志去重、最近 UI 日志、异常节流与性能采样。
 * 边界：所有可变状态只属于当前会话；生产故障经显式 ABI 句柄写入 Rust incident store，日志与磁盘
 * 失败只记录稳定错误码，不改变交易、账本、订单、市场或宿主调用结果。
 * 线程/生命周期：由 Campaign 主线程创建、采样和关闭；关闭后句柄永久失效，迟到回调不能写入下一会话。
 * 最近修改：2026-12-31。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;
import org.sectorbourse.diagnostics.RuntimePersistenceStageV1;
import org.sectorbourse.diagnostics.RuntimeUiStageV1;

/** 单个战役会话独占的诊断与性能采样状态。 */
public final class StarsectorCampaignDiagnosticsV1 {
  static final int MAX_EMITTED_DETAILS = 256;
  private static final int UI_RECENT_LINE_LIMIT = 80;
  private static final int UI_LINE_CHAR_LIMIT = 240;

  private final String campaignSessionId;
  private final StarsectorDiagnosticIncidentSessionV1 incidentSession;
  private final boolean logsEnabled;
  private final boolean developerMode;
  private final Set<String> emitted = new HashSet<String>();
  private final Deque<String> recentUiLines = new ArrayDeque<String>();
  private final RuntimePerformanceSamplerV1 performanceSampler = new RuntimePerformanceSamplerV1();
  private volatile boolean closed;
  private volatile String lastPerformanceReportPath = "";
  private long hostLogFailures;

  /**
   * 创建只属于一个 Campaign 会话的内存诊断状态；离线测试默认不打开原生句柄。
   *
   * @param logsEnabled 是否允许普通诊断日志
   * @param developerMode 是否允许开发者阶段日志
   */
  public StarsectorCampaignDiagnosticsV1(boolean logsEnabled, boolean developerMode) {
    this(UUID.randomUUID().toString(), logsEnabled, developerMode, null);
  }

  StarsectorCampaignDiagnosticsV1(
      String campaignSessionId,
      boolean logsEnabled,
      boolean developerMode,
      StarsectorDiagnosticIncidentSessionV1 incidentSession) {
    this.campaignSessionId = campaignSessionId;
    this.logsEnabled = logsEnabled;
    this.developerMode = developerMode;
    this.incidentSession = incidentSession;
  }

  /** 为当前 Campaign 解析 common 路径并打开显式 Rust 诊断句柄。 */
  static StarsectorCampaignDiagnosticsV1 createProduction(
      String campaignSessionId,
      boolean logsEnabled,
      boolean developerMode,
      String gameVersion,
      String modVersion) {
    String root = StarsectorCommonDiagnosticsDirectoryV1.incidentsRoot().orElse(null);
    String locale = Locale.getDefault().toLanguageTag();
    if (locale.trim().isEmpty()) {
      locale = "und";
    }
    StarsectorDiagnosticIncidentSessionV1 incidentSession =
        StarsectorDiagnosticIncidentSessionV1.open(
            campaignSessionId, root, gameVersion, locale, modVersion, developerMode);
    return new StarsectorCampaignDiagnosticsV1(
        campaignSessionId, logsEnabled, developerMode, incidentSession);
  }

  /** 返回当前 Campaign 会话身份。 */
  public String campaignSessionId() {
    return campaignSessionId;
  }

  /** 返回当前仍打开的 Rust 诊断句柄；无原生会话或已关闭时为零。 */
  public synchronized long diagnosticSessionHandleId() {
    return !closed && incidentSession != null ? incidentSession.handleId() : 0L;
  }

  /** 返回最近一次依据语言环境默认值选出的稳定 locale 标识。 */
  public static String defaultLocaleIdentifier() {
    String locale = Locale.getDefault().toLanguageTag();
    return locale.trim().isEmpty() ? "und" : locale;
  }

  /** 返回当前战役是否仍允许输出普通诊断日志。 */
  public boolean logsEnabled() {
    return !closed && logsEnabled;
  }

  /** 返回当前战役是否仍允许输出开发者阶段日志。 */
  public boolean developerMode() {
    return !closed && developerMode;
  }

  /** 返回当前诊断状态是否已经随旧战役关闭。 */
  public boolean isClosed() {
    return closed;
  }

  /** 判断一条摘要是否应在当前战役内首次输出。 */
  boolean shouldEmit(String detail) {
    if (closed) {
      return false;
    }
    synchronized (emitted) {
      if (closed) {
        return false;
      }
      if (emitted.contains(detail)) {
        return false;
      }
      if (emitted.size() >= MAX_EMITTED_DETAILS) {
        emitted.clear();
      }
      emitted.add(detail);
      return true;
    }
  }

  /**
   * 占用当前战役内一个一次性诊断键。
   *
   * @param key 稳定的诊断用途键
   * @return 首次占用时返回 {@code true}；重复或已关闭时返回 {@code false}
   */
  public boolean claimDiagnosticOnce(String key) {
    return shouldEmit("once:" + (key == null ? "" : key));
  }

  /** 捕获一条 UI/数据异常；相同稳定键在 Rust 中累计发生次数并更新最后时间。 */
  public Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captureUiWarning(
      String code, String summary) {
    String stableCode = safeWireIdentifier(code, "SXB-UI-WARN");
    return capture(
        "ui.warning:" + stableCode,
        "UI_INPUT",
        "ui.warning",
        stableCode,
        stableCode,
        "sxb.error.ui.read_failed",
        "WARNING",
        "RECOVERABLE",
        "UNCHANGED",
        false,
        false,
        true,
        summary);
  }

  /**
   * 捕获一条“仍能运行但已偏离设计契约”的严重警告。
   *
   * <p>它和普通 UI 警告一样不改变业务状态，但在 incident 中使用独立稳定键，避免与可恢复交互失败混为一谈。
   */
  public Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captureDiagnosticWarning(
      String code, String summary) {
    return captureRuntimeInvariant(code, summary, "WARNING");
  }

  /**
   * 捕获一条已造成可观察结果错误或必要事实丢失的契约错误。
   *
   * <p>严重度写入 incident 的 ERROR 字段，便于离线探针与玩家报告工具把静默错误和普通警告分开；Java 仍不在 日志路径修改交易、公司或市场状态，保持诊断与业务写权威隔离。
   */
  public Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captureDiagnosticError(
      String code, String summary) {
    return captureRuntimeInvariant(code, summary, "ERROR");
  }

  private Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captureRuntimeInvariant(
      String code, String summary, String severity) {
    String stableCode = safeWireIdentifier(code, "SXB-RUNTIME-INVARIANT");
    String normalizedSeverity = "ERROR".equals(severity) ? "ERROR" : "WARNING";
    return capture(
        "runtime.invariant." + normalizedSeverity.toLowerCase(Locale.ROOT) + ":" + stableCode,
        "RUNTIME_INVARIANT",
        "runtime.invariant." + normalizedSeverity.toLowerCase(Locale.ROOT),
        stableCode,
        stableCode,
        "sxb.error.ui.read_failed",
        normalizedSeverity,
        "RECOVERABLE",
        "UNCHANGED",
        false,
        false,
        true,
        summary);
  }

  /** 捕获一次宿主保存失败，保留原 HOST/Save 边界但绝不修改持久化或业务结果。 */
  public Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captureSaveFailure(
      String operation, String summary) {
    String action = safeWireIdentifier(operation, "save.write");
    return capture(
        "save.failure:" + action,
        "SAVE_BOUNDARY",
        action,
        "SXB-SAVE-RUNTIME-FAILED",
        "SXB-SAVE-RUNTIME-FAILED",
        "sxb.error.ui.read_failed",
        "ERROR",
        "RECOVERABLE",
        "UNCHANGED",
        true,
        true,
        true,
        summary);
  }

  /** 执行玩家主动诊断导出：捕获不可变 incident 并刷新最后完整 flight 快照。 */
  public Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captureManualExport(
      String commandId, String summary) {
    String safeCommand = safeWireIdentifier(commandId, "manual");
    Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captured =
        capture(
            "diagnostic.export:" + safeCommand,
            "DIAGNOSTICS",
            "diagnostic.export",
            "SXB-DIAGNOSTIC-EXPORT",
            "SXB-DIAGNOSTIC-EXPORT",
            "sxb.diagnostic.export",
            "INFO",
            "RECOVERABLE",
            "UNCHANGED",
            false,
            false,
            true,
            summary);
    Optional<StarsectorDiagnosticIncidentSessionV1.FlushResultV1> flushed = flush();
    return captured.isPresent()
            && flushed.isPresent()
            && flushed.get().storeHealthy()
            && flushed.get().flightSnapshotPersisted()
        ? captured
        : Optional.empty();
  }

  /** 显式恢复 incident store 并刷新最后完整 flight 快照。 */
  Optional<StarsectorDiagnosticIncidentSessionV1.FlushResultV1> flush() {
    if (closed || incidentSession == null) {
      return Optional.empty();
    }
    return incidentSession.flush();
  }

  /** 返回最近一次诊断 ABI 失败的稳定错误码；无会话或成功时为空。 */
  public synchronized Optional<String> diagnosticErrorCode() {
    if (incidentSession == null) {
      return Optional.empty();
    }
    String code = incidentSession.lastErrorCode();
    return code == null || code.isEmpty() ? Optional.empty() : Optional.of(code);
  }

  /** 在当前会话的有界 ring 中追加一条 UI 日志，不执行任何文件写入。 */
  public synchronized void appendUiLog(String level, String message) {
    if (closed) {
      return;
    }
    String cleanLevel = sanitizeLine(level, 16);
    String cleanMessage = sanitizeLine(message, UI_LINE_CHAR_LIMIT);
    String line = Instant.now() + " [" + cleanLevel + "] " + cleanMessage;
    if (recentUiLines.size() >= UI_RECENT_LINE_LIMIT) {
      recentUiLines.removeFirst();
    }
    recentUiLines.addLast(line);
  }

  /** 返回当前终端对话框最近的有界 UI 日志快照。 */
  public synchronized String recentUiLines() {
    StringBuilder result = new StringBuilder();
    for (String line : recentUiLines) {
      result.append(line).append('\n');
    }
    return result.toString();
  }

  /** 清空当前终端对话框的最近日志窗口，不影响 Campaign 级 incident 历史。 */
  public synchronized void clearUiSessionLog() {
    recentUiLines.clear();
  }

  /** 为当前战役的新终端对话框清空帧时、渲染和 JNI 样本，保留持久化阶段样本。 */
  public void beginPerformanceSession() {
    if (!closed) {
      performanceSampler.resetSessionMetrics();
    }
  }

  /** 记录一次当前战役终端的帧入口时间。 */
  public void recordPerformanceFrame(long nowNanos) {
    if (!closed) {
      performanceSampler.recordFrame(nowNanos);
    }
  }

  /** 记录一次当前战役终端的渲染主体耗时。 */
  public void recordPerformanceRenderDuration(long durationNanos) {
    if (!closed) {
      performanceSampler.recordRenderDuration(durationNanos);
    }
  }

  /** 记录一次当前战役的 JNI 阶段耗时。 */
  public void recordPerformanceJniStage(RuntimeJniStageV1 stage, long durationNanos) {
    if (!closed) {
      performanceSampler.recordJniStage(stage, durationNanos);
    }
  }

  /** 记录一次当前战役终端主线程业务阶段耗时。 */
  public void recordPerformanceUiStage(RuntimeUiStageV1 stage, long durationNanos) {
    if (!closed) {
      performanceSampler.recordUiStage(stage, durationNanos);
    }
  }

  /** 记录一次当前战役的持久化阶段耗时。 */
  public void recordPerformancePersistenceStage(
      RuntimePersistenceStageV1 stage, long durationNanos) {
    if (!closed) {
      performanceSampler.recordPersistenceStage(stage, durationNanos);
    }
  }

  /**
   * 记录一次被宿主日志边界隔离的写入失败。
   *
   * <p>计数器只属于当前战役；达到 {@code long} 上限后保持饱和。故障同时进入 Rust incident 句柄，磁盘或传输失败不得向宿主日志调用传播。
   */
  synchronized void recordHostLogFailure() {
    if (closed) {
      return;
    }
    if (hostLogFailures < Long.MAX_VALUE) {
      hostLogFailures++;
    }
    capture(
        "host.log",
        "JNI_BOUNDARY",
        "host.log",
        "SXB-HOST-LOG-FAILED",
        "SXB-HOST-LOG-FAILED",
        "sxb.error.ui.read_failed",
        "ERROR",
        "RECOVERABLE",
        "UNCHANGED",
        false,
        false,
        true,
        "host Log4j boundary isolated failure");
  }

  /** 返回当前战役内被隔离的宿主日志失败次数。 */
  public synchronized long hostLogFailureCount() {
    return hostLogFailures;
  }

  /** 返回当前战役采样器生成的不可变统计快照。 */
  public RuntimePerformanceSamplerV1.SnapshotV1 performanceSnapshot() {
    return performanceSampler.snapshot();
  }

  /** 返回当前战役最近一次成功写出的性能报告路径。 */
  public String lastPerformanceReportPath() {
    return lastPerformanceReportPath;
  }

  /**
   * 记录当前战役最近一次成功写出的性能报告路径。
   *
   * @param path common 相对路径；空值归一为空字符串
   */
  public void markPerformanceReportPath(String path) {
    if (!closed) {
      lastPerformanceReportPath = path == null ? "" : path;
    }
  }

  /** 关闭当前诊断状态、释放 Rust 句柄并清空全部会话级可变内容。 */
  public synchronized void close() {
    closeAndGetPendingCleanup();
  }

  /**
   * 关闭当前诊断状态，并把仍需同 owner 重试清理的原生句柄交还宿主生命周期 owner。
   *
   * <p>成功释放或无需原生句柄时返回空；本对象仍保持关闭态，拒绝后续业务与诊断写入。
   */
  public synchronized StarsectorDiagnosticIncidentSessionV1 closeAndGetPendingCleanup() {
    if (!closed) {
      closed = true;
      performanceSampler.reset();
      lastPerformanceReportPath = "";
      synchronized (emitted) {
        emitted.clear();
      }
      recentUiLines.clear();
      hostLogFailures = 0L;
    }
    if (incidentSession != null) {
      try {
        incidentSession.close();
      } catch (RuntimeException | LinkageError ignored) {
        // 关闭路径不再写日志；旧句柄失效由 Java 关闭位和 Rust 单调墓碑共同保证。
      }
      if (incidentSession.hasPendingClose()) {
        return incidentSession;
      }
    }
    return null;
  }

  private Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> capture(
      String incidentKey,
      String boundary,
      String action,
      String outcomeCode,
      String reasonCode,
      String playerMessageKey,
      String severity,
      String recoverability,
      String businessStateEffect,
      boolean retryable,
      boolean idempotentReplay,
      boolean sameOperationIdRequired,
      String summary) {
    if (closed || incidentSession == null || !incidentSession.isOpen()) {
      return Optional.empty();
    }
    try {
      StarsectorDiagnosticIncidentSessionV1.CaptureRequestV1 request =
          new StarsectorDiagnosticIncidentSessionV1.CaptureRequestV1(
              incidentKey,
              boundary,
              action,
              outcomeCode,
              reasonCode,
              playerMessageKey,
              severity,
              recoverability,
              businessStateEffect,
              retryable,
              idempotentReplay,
              sameOperationIdRequired,
              summary,
              null,
              1);
      return incidentSession.capture(request);
    } catch (RuntimeException | LinkageError failure) {
      return Optional.empty();
    }
  }

  private static String safeWireIdentifier(String value, String fallback) {
    if (value == null || value.isEmpty() || value.length() > 96) {
      return fallback;
    }
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (!((current >= 'a' && current <= 'z')
          || (current >= 'A' && current <= 'Z')
          || (current >= '0' && current <= '9')
          || current == '.'
          || current == '_'
          || current == '-'
          || current == ':')) {
        return fallback;
      }
    }
    return value;
  }

  private static String sanitizeLine(String value, int limit) {
    if (value == null) {
      return "";
    }
    StringBuilder output = new StringBuilder(Math.min(limit, value.length()));
    for (int index = 0; index < value.length() && output.length() < limit; index++) {
      char current = value.charAt(index);
      if (!Character.isISOControl(current)
          && current != '\u202e'
          && current != '\u200b'
          && current != '\ufeff') {
        output.append(current);
      }
    }
    return output.toString();
  }
}
