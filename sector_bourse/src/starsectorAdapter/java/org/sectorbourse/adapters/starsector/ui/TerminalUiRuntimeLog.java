/*
 * 职责：把可开关的 UI 诊断记录写入有上限、可轮转的 common 文本文件。
 * 边界：只记录终端运行诊断，不写入账本、订单或存档状态；SettingsAPI 没有追加入口，因此只在诊断/关闭时整文件刷盘，并设置进程累计写入预算。
 * 失败语义：common 文件不可写时只记录一次标准日志警告，不阻塞终端。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;

/** 终端专用 UI 运行日志；避免把详细记录无限追加到全局日志。 */
public final class TerminalUiRuntimeLog {
  /** 当前日志文件在 common 目录下的相对路径。 */
  public static final String LOG_PATH = "sector_bourse/ui-runtime.log";

  /** 轮转备份文件路径。 */
  public static final String BACKUP_PATH = "sector_bourse/ui-runtime.log.1";

  /** 单文件字符上限；超过后轮转一次并截断当前文件。 */
  public static final int MAX_CHARS = 512 * 1024;

  /** 单进程累计写入上限，防止多次整文件重写触发 SettingsAPI 的跨文件写限制。 */
  static final long MAX_TOTAL_WRITE_CHARS = 16L * 1024L * 1024L;

  private static final Logger LOG = Global.getLogger(TerminalUiRuntimeLog.class);

  private final TerminalDisplaySettingsV1 settings;
  private final StringBuilder pending = new StringBuilder();
  private final Deque<String> recentLines = new ArrayDeque<String>();
  private String currentFile;
  private boolean writeFailureReported;
  private static long totalWriteChars;

  /** 使用已解析的玩家设置创建日志。 */
  public TerminalUiRuntimeLog(TerminalDisplaySettingsV1 settings) {
    this.settings = settings;
  }

  /** 记录一条概要日志。 */
  public void summary(String message) {
    append("SUMMARY", message);
  }

  /** 记录一条详细日志；未开启详细模式时忽略。 */
  public void detailed(String message) {
    if (settings.uiLoggingDetailed()) {
      append("DETAIL", message);
    }
  }

  /** 把当前缓冲区写入 common 文件。 */
  public void flush() {
    if (!settings.uiLoggingEnabled() || pending.length() == 0) {
      return;
    }
    try {
      if (currentFile == null) {
        currentFile = Global.getSettings().fileExistsInCommon(LOG_PATH) ? safeRead(LOG_PATH) : "";
      }
      String previousFile = currentFile;
      if (previousFile.length() + pending.length() > MAX_CHARS) {
        if (!previousFile.isEmpty()) {
          if (!reserveWriteChars(previousFile.length())) {
            pending.setLength(0);
            return;
          }
          Global.getSettings().writeTextFileToCommon(BACKUP_PATH, previousFile);
        }
        previousFile = "";
      }
      StringBuilder next = new StringBuilder(previousFile.length() + pending.length());
      next.append(previousFile).append(pending);
      String nextFile = next.toString();
      long estimatedWriteChars = nextFile.length();
      if (!reserveWriteChars(estimatedWriteChars)) {
        pending.setLength(0);
        return;
      }
      Global.getSettings().writeTextFileToCommon(LOG_PATH, nextFile);
      currentFile = nextFile;
      pending.setLength(0);
      writeFailureReported = false;
    } catch (IOException | RuntimeException | LinkageError failure) {
      if (!writeFailureReported) {
        writeFailureReported = true;
        SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-LOG-WRITE", "UI diagnostic log", failure);
      }
      // 文件锁或磁盘瞬时失败时保留待写内容；下一次 flush 继续重试，成功后再清空。
      if (pending.length() > MAX_CHARS) {
        pending.delete(0, pending.length() - MAX_CHARS);
      }
    }
  }

  /** 追加一行；缓冲区达到上限时立即落盘。 */
  private void append(String level, String message) {
    if (!settings.uiLoggingEnabled()) {
      return;
    }
    String timestamp = Instant.now().toString();
    pending.append(timestamp).append(" [").append(level).append("] ").append(message).append('\n');
    if (recentLines.size() >= 80) {
      recentLines.removeFirst();
    }
    recentLines.addLast(timestamp + " [" + level + "] " + message);
    if (pending.length() > MAX_CHARS) {
      pending.delete(0, pending.length() - MAX_CHARS);
    }
  }

  /** 返回最近的已缓冲日志，供异常诊断快照使用。 */
  public String recentLines() {
    StringBuilder result = new StringBuilder();
    for (String line : recentLines) {
      result.append(line).append('\n');
    }
    return result.toString();
  }

  private static String safeRead(String path) throws IOException {
    String value = Global.getSettings().readTextFileFromCommon(path);
    return value == null ? "" : value;
  }

  private static synchronized boolean reserveWriteChars(long chars) {
    if (chars < 0L || chars > MAX_TOTAL_WRITE_CHARS - totalWriteChars) {
      return false;
    }
    totalWriteChars += chars;
    return true;
  }
}
