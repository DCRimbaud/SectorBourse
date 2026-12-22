/*
 * 职责：保存单个 Campaign 会话独占的诊断去重、日志去重、UI 日志写入配额、异常导出节流和性能采样器。
 * 边界：状态只随当前战役会话创建和关闭，不写存档、不接触游戏对象，也不向其他战役共享可变集合。
 * 线程/生命周期：日志与采样由 Campaign 主线程调用；关闭后所有写入入口 fail-open 为无操作。
 * 失败语义：关闭后的迟到回调不得污染下一战役；采样与诊断失败不改变账本、订单或市场状态。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.util.HashSet;
import java.util.Set;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;
import org.sectorbourse.diagnostics.RuntimePersistenceStageV1;

/** 单个战役会话独占的诊断与性能采样状态。 */
public final class StarsectorCampaignDiagnosticsV1 {
  static final int MAX_EMITTED_DETAILS = 256;

  private final boolean logsEnabled;
  private final boolean developerMode;
  private final Set<String> emitted = new HashSet<String>();
  private final RuntimePerformanceSamplerV1 performanceSampler = new RuntimePerformanceSamplerV1();
  private volatile boolean closed;
  private volatile String lastPerformanceReportPath = "";
  private String lastIssueCode;
  private long lastIssueWriteMillis = Long.MIN_VALUE;
  private long uiLogWriteChars;
  private long hostLogFailures;

  /**
   * 创建只属于一个 Campaign 会话的诊断状态。
   *
   * @param logsEnabled 是否允许普通诊断日志
   * @param developerMode 是否允许开发者阶段日志
   */
  public StarsectorCampaignDiagnosticsV1(boolean logsEnabled, boolean developerMode) {
    this.logsEnabled = logsEnabled;
    this.developerMode = developerMode;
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

  /**
   * 判断同一异常码的 UI 诊断导出是否已经超出当前战役的去重窗口。
   *
   * @param code 稳定异常码
   * @param nowMillis 当前墙钟毫秒
   * @param deduplicationMillis 去重窗口毫秒
   * @return 允许写入时返回 {@code true}
   */
  public synchronized boolean issueCaptureAllowed(
      String code, long nowMillis, long deduplicationMillis) {
    if (closed || code == null) {
      return false;
    }
    return !code.equals(lastIssueCode) || nowMillis - lastIssueWriteMillis >= deduplicationMillis;
  }

  /**
   * 记录一次已成功写出的 UI 诊断异常码。
   *
   * @param code 稳定异常码
   * @param nowMillis 写入成功时的墙钟毫秒
   */
  public synchronized void markIssueCaptured(String code, long nowMillis) {
    if (closed) {
      return;
    }
    lastIssueCode = code;
    lastIssueWriteMillis = nowMillis;
  }

  /** 清除当前战役的 UI 异常导出节流，使下一次手动导出立即写入。 */
  public synchronized void resetIssueDeduplication() {
    if (closed) {
      return;
    }
    lastIssueCode = null;
    lastIssueWriteMillis = Long.MIN_VALUE;
  }

  /**
   * 在当前战役预算内预留一次 UI 日志整文件写入字符数。
   *
   * @param chars 本次计划写入的字符数
   * @param maximum 当前战役允许的累计写入字符数
   * @return 成功预留时返回 {@code true}
   */
  public synchronized boolean reserveUiLogWriteChars(long chars, long maximum) {
    if (closed || chars < 0L || maximum < 0L || chars > maximum - uiLogWriteChars) {
      return false;
    }
    uiLogWriteChars += chars;
    return true;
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
   * <p>计数器只属于当前战役；达到 {@code long} 上限后保持饱和，不回绕、不触发第二条日志。
   */
  synchronized void recordHostLogFailure() {
    if (!closed && hostLogFailures < Long.MAX_VALUE) {
      hostLogFailures++;
    }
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

  /** 关闭当前诊断状态并清空全部会话级可变内容，使迟到回调不再写入。 */
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    performanceSampler.reset();
    lastPerformanceReportPath = "";
    synchronized (emitted) {
      emitted.clear();
    }
    lastIssueCode = null;
    lastIssueWriteMillis = Long.MIN_VALUE;
    uiLogWriteChars = 0L;
    hostLogFailures = 0L;
  }
}
