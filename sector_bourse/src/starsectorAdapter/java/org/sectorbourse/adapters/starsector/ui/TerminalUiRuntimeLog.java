/*
 * 职责：把可开关的 UI 诊断记录写入有上限、可轮转的 common 文本文件。
 * 边界：只记录终端运行诊断，不写入账本、订单或存档；写入预算属于当前 Campaign，最近行缓冲属于当前终端实例。
 * 失败语义：common 文件不可写或战役已关闭时停止写入并只警告一次，不阻塞终端。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;

/** 终端专用 UI 运行日志；避免把详细记录无限追加到全局日志。 */
public final class TerminalUiRuntimeLog {
  /** 当前日志文件在 common 目录下的相对路径。 */
  public static final String LOG_PATH = "sector_bourse/ui-runtime.log";

  /** 轮转备份文件路径。 */
  public static final String BACKUP_PATH = "sector_bourse/ui-runtime.log.1";

  /** 单文件字符上限；超过后轮转一次并截断当前文件。 */
  public static final int MAX_CHARS = 512 * 1024;

  /** 单 Campaign 累计写入上限，防止多次整文件重写触发 SettingsAPI 的跨文件写限制。 */
  static final long MAX_TOTAL_WRITE_CHARS = 16L * 1024L * 1024L;

  private static final int RECENT_LINE_LIMIT = 80;
  private static final Logger LOG = Global.getLogger(TerminalUiRuntimeLog.class);

  private final TerminalDisplaySettingsV1 settings;
  private final StarsectorCampaignDiagnosticsV1 campaignDiagnostics;
  private final FileAccessV1 files;
  private final long maxTotalWriteChars;
  private final StringBuilder pending = new StringBuilder();
  private final Deque<String> recentLines = new ArrayDeque<String>();
  private String currentFile;
  private boolean writeFailureReported;
  private long fallbackWriteChars;

  /** 使用已解析的玩家设置和当前 Campaign 诊断状态创建日志。 */
  public TerminalUiRuntimeLog(
      TerminalDisplaySettingsV1 settings, StarsectorCampaignDiagnosticsV1 campaignDiagnostics) {
    this(settings, campaignDiagnostics, globalFiles(), MAX_TOTAL_WRITE_CHARS);
  }

  TerminalUiRuntimeLog(
      TerminalDisplaySettingsV1 settings,
      StarsectorCampaignDiagnosticsV1 campaignDiagnostics,
      FileAccessV1 files,
      long maxTotalWriteChars) {
    this.settings = settings;
    this.campaignDiagnostics = campaignDiagnostics;
    this.files = files;
    if (maxTotalWriteChars < 0L) {
      throw new IllegalArgumentException("maxTotalWriteChars must be non-negative");
    }
    this.maxTotalWriteChars = maxTotalWriteChars;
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

  /** 把当前缓冲区写入 common 文件。 */
  public void flush() {
    if (!enabled() || pending.length() == 0) {
      return;
    }
    try {
      if (currentFile == null) {
        currentFile = files.exists(LOG_PATH) ? safeRead(LOG_PATH) : "";
      }
      String previousFile = currentFile;
      if (previousFile.length() + pending.length() > MAX_CHARS) {
        if (!previousFile.isEmpty()) {
          if (!reserveWriteChars(previousFile.length())) {
            pending.setLength(0);
            return;
          }
          files.write(BACKUP_PATH, previousFile);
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
      files.write(LOG_PATH, nextFile);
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
    if (!enabled()) {
      return;
    }
    String timestamp = Instant.now().toString();
    pending.append(timestamp).append(" [").append(level).append("] ").append(message).append('\n');
    if (recentLines.size() >= RECENT_LINE_LIMIT) {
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

  /** 清空单个终端会话的待写内容与最近行缓冲，不重置 Campaign 写入配额。 */
  void resetSessionBuffer() {
    pending.setLength(0);
    recentLines.clear();
    currentFile = null;
    writeFailureReported = false;
    fallbackWriteChars = 0L;
  }

  private boolean enabled() {
    return settings.uiLoggingEnabled()
        && (campaignDiagnostics == null || !campaignDiagnostics.isClosed());
  }

  private String safeRead(String path) throws IOException {
    String value = files.read(path);
    return value == null ? "" : value;
  }

  private synchronized boolean reserveWriteChars(long chars) {
    if (campaignDiagnostics != null) {
      return campaignDiagnostics.reserveUiLogWriteChars(chars, maxTotalWriteChars);
    }
    if (chars < 0L || chars > maxTotalWriteChars - fallbackWriteChars) {
      return false;
    }
    fallbackWriteChars += chars;
    return true;
  }

  private static FileAccessV1 globalFiles() {
    return new FileAccessV1() {
      @Override
      public boolean exists(String path) {
        return Global.getSettings().fileExistsInCommon(path);
      }

      @Override
      public String read(String path) throws IOException {
        return Global.getSettings().readTextFileFromCommon(path);
      }

      @Override
      public void write(String path, String value) throws IOException {
        Global.getSettings().writeTextFileToCommon(path, value);
      }
    };
  }

  /** 诊断日志所需的 common 文件读写端口。 */
  interface FileAccessV1 {
    boolean exists(String path);

    String read(String path) throws IOException;

    void write(String path, String value) throws IOException;
  }
}
