/*
 * 职责：按玩家配置把 SXB 运行期异常和开发者阶段日志写成预编码、去重的游戏日志。
 * 边界：普通模式只记录压缩摘要；开发者模式才输出异常堆栈和低频阶段信息，UI 详细文件仍由
 * TerminalUiRuntimeLog 管理。
 * 失败语义：配置或格式化失败时静默跳过可选日志，不阻断游戏主线程。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.util.HashSet;
import java.util.Set;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.ui.StarsectorCreditAmountDisplaySettings;
import org.sectorbourse.diagnostics.CompactFailureDiagnosticV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;

/** 受 `uiLoggingEnabled` 和 `developerMode` 控制的源头诊断入口。 */
public final class SectorBourseDiagnosticLog {
  private static final int MAX_EMITTED = 256;
  private static final Set<String> EMITTED = new HashSet<String>();
  private static volatile boolean enabled = true;
  private static volatile boolean developerMode;

  private SectorBourseDiagnosticLog() {}

  /** 在 Mod 启动或开发重载时读取一次开关，错误路径不再触碰设置解析。 */
  public static void configureFromSettings() {
    try {
      TerminalDisplaySettingsV1 settings = StarsectorCreditAmountDisplaySettings.load();
      enabled = settings.uiLoggingEnabled();
      developerMode = settings.developerMode();
    } catch (RuntimeException | LinkageError failure) {
      enabled = true;
      developerMode = false;
    }
  }

  /** 记录一次异常；同一摘要只输出一次，避免每帧重复刷日志。 */
  public static void warn(Logger logger, String code, String context, Throwable failure) {
    if (!enabled()) {
      return;
    }
    String detail;
    try {
      detail = CompactFailureDiagnosticV1.format(code, context, failure);
    } catch (RuntimeException | LinkageError formattingFailure) {
      logger.warn(
          "[SXB][DIAG] code="
              + "SXB-DIAG-FORMAT"
              + ";ctx=preencode;failure="
              + formattingFailure.getClass().getSimpleName());
      return;
    }
    if (shouldEmit(detail)) {
      if (developerMode && failure != null) {
        logger.warn("[SXB][DIAG] " + detail, failure);
      } else {
        logger.warn("[SXB][DIAG] " + detail);
      }
    }
  }

  /** 记录一条保留短原因的临界诊断；原因会被压成单行并截断，不输出完整堆栈。 */
  public static void warnWithReason(Logger logger, String code, String context, Throwable failure) {
    if (!enabled()) {
      return;
    }
    String detail;
    try {
      detail = CompactFailureDiagnosticV1.format(code, context, failure);
      String reason = boundedReason(failure == null ? null : failure.getMessage());
      if (!reason.isEmpty()) {
        detail += ";reason=" + reason;
      }
    } catch (RuntimeException | LinkageError formattingFailure) {
      logger.warn(
          "[SXB][DIAG] code=SXB-DIAG-FORMAT;ctx=reason;failure="
              + formattingFailure.getClass().getSimpleName());
      return;
    }
    if (shouldEmit(detail)) {
      if (developerMode && failure != null) {
        logger.warn("[SXB][DIAG] " + detail, failure);
      } else {
        logger.warn("[SXB][DIAG] " + detail);
      }
    }
  }

  /** 记录一次不含异常对象的稳定阶段诊断。 */
  public static void warn(Logger logger, String code, String context) {
    warn(logger, code, context, null);
  }

  /**
   * 开发者模式下记录一条单行阶段日志；相同阶段只输出一次，避免逐帧刷屏。
   *
   * @param logger 目标游戏日志器
   * @param code 稳定阶段码
   * @param context 单行上下文
   */
  public static void developer(Logger logger, String code, String context) {
    if (!enabled() || !developerMode()) {
      return;
    }
    String detail = developerLine(code, context);
    if (shouldEmit(detail)) {
      logger.info("[SXB][DEV] " + detail);
    }
  }

  /** 开发者模式下记录阶段和异常摘要；异常仍只输出一次，避免重复堆栈。 */
  public static void developerWithReason(
      Logger logger, String code, String context, Throwable failure) {
    if (!enabled() || !developerMode()) {
      return;
    }
    String detail = developerLine(code, context);
    if (failure != null) {
      detail += ";failure=" + oneLine(failure.getClass().getSimpleName());
    }
    if (shouldEmit(detail)) {
      if (failure == null) {
        logger.info("[SXB][DEV] " + detail);
      } else {
        logger.info("[SXB][DEV] " + detail, failure);
      }
    }
  }

  /** 返回当前进程是否启用了开发者诊断模式。 */
  public static boolean developerMode() {
    return developerMode;
  }

  private static boolean enabled() {
    return enabled;
  }

  private static boolean shouldEmit(String detail) {
    synchronized (EMITTED) {
      if (EMITTED.contains(detail)) {
        return false;
      }
      if (EMITTED.size() >= MAX_EMITTED) {
        EMITTED.clear();
      }
      EMITTED.add(detail);
      return true;
    }
  }

  private static String developerLine(String code, String context) {
    StringBuilder result = new StringBuilder(32);
    result.append("code=").append(oneLine(code)).append(";ctx=").append(oneLine(context));
    if (result.length() > 240) {
      result.setLength(240);
    }
    return result.toString();
  }

  private static String oneLine(String value) {
    if (value == null) {
      return "";
    }
    StringBuilder result = new StringBuilder(Math.min(160, value.length()));
    boolean whitespace = false;
    for (int index = 0; index < value.length() && result.length() < 160; index++) {
      char character = value.charAt(index);
      if (Character.isISOControl(character) || Character.isWhitespace(character)) {
        whitespace = true;
        continue;
      }
      if (whitespace && result.length() > 0) {
        result.append(' ');
      }
      whitespace = false;
      result.append(character);
    }
    return result.toString();
  }

  private static String boundedReason(String value) {
    if (value == null) {
      return "";
    }
    StringBuilder result = new StringBuilder(Math.min(160, value.length()));
    boolean whitespace = false;
    for (int index = 0; index < value.length() && result.length() < 160; index++) {
      char character = value.charAt(index);
      if (Character.isISOControl(character) || Character.isWhitespace(character)) {
        whitespace = true;
        continue;
      }
      if (whitespace && result.length() > 0) {
        result.append(' ');
      }
      whitespace = false;
      result.append(character);
    }
    return result.toString();
  }
}
