/*
 * 职责：把终端 UI 运行日志写入当前 Campaign 诊断 owner 的有界最近行窗口，不再整文件重写日志。
 * 边界：不访问 SettingsAPI、文件系统或 static 会话状态；每个实例只引用当前对话框设置与会话诊断对象。
 * 失败语义：会话关闭后忽略迟到日志与清空，不建立跨战役缓冲，也不改变终端或业务结果。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;

/** 终端专用有界内存日志视图；持久故障证据由 Rust incident store 持有。 */
public final class TerminalUiRuntimeLog {
  private static final int RECENT_LINE_LIMIT = 80;

  private final TerminalDisplaySettingsV1 settings;
  private final StarsectorCampaignDiagnosticsV1 campaignDiagnostics;
  private final Deque<String> fallbackLines = new ArrayDeque<String>();

  /** 使用已解析设置和当前 Campaign 诊断对象创建终端日志视图。 */
  public TerminalUiRuntimeLog(
      TerminalDisplaySettingsV1 settings, StarsectorCampaignDiagnosticsV1 campaignDiagnostics) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.campaignDiagnostics = campaignDiagnostics;
  }

  /** 记录一条概要日志。 */
  public void summary(String message) {
    append("SUMMARY", message);
  }

  /** 记录一条详细日志；未开启详细模式时忽略。 */
  public void detailed(String message) {
    if (settings.uiLoggingDetailed() && enabled()) {
      append("DETAIL", message);
    }
  }

  /** 显式刷写入口保留为空操作；最近窗口只存在于当前 Campaign 诊断 owner。 */
  public void flush() {
    // 旧整文件写入路径已删除；incident 和 flight 落盘由显式 Rust 诊断 ABI 完成。
  }

  /** 返回最近的已缓冲日志，供异常诊断快照或手动导出使用。 */
  public String recentLines() {
    if (campaignDiagnostics != null) {
      return campaignDiagnostics.recentUiLines();
    }
    StringBuilder result = new StringBuilder();
    for (String line : fallbackLines) {
      result.append(line).append('\n');
    }
    return result.toString();
  }

  /** 清空单个终端对话框的最近行窗口，不触及 Campaign 级 incident 历史和配额。 */
  public void resetSessionBuffer() {
    fallbackLines.clear();
    if (campaignDiagnostics != null) {
      campaignDiagnostics.clearUiSessionLog();
    }
  }

  private void append(String level, String message) {
    if (!enabled()) {
      return;
    }
    if (campaignDiagnostics != null) {
      campaignDiagnostics.appendUiLog(level, message);
      return;
    }
    if (fallbackLines.size() >= RECENT_LINE_LIMIT) {
      fallbackLines.removeFirst();
    }
    fallbackLines.addLast("[" + level + "] " + (message == null ? "" : message));
  }

  private boolean enabled() {
    return settings.uiLoggingEnabled()
        && (campaignDiagnostics == null || !campaignDiagnostics.isClosed());
  }
}
