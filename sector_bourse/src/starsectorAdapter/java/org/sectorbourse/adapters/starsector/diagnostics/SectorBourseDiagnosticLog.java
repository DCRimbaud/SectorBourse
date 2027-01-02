/*
 * 职责：按玩家配置把 SXB 运行期异常和开发者阶段日志写成预编码、去重的游戏日志。
 * 边界：普通模式只记录压缩摘要；开发者模式才输出异常堆栈和低频阶段信息；唯一告警同时交给
 * 当前会话诊断句柄形成 Rust incident，Java 不写 latest JSON 或整文件 UI 日志。
 * 失败语义：配置或格式化失败时静默跳过可选日志；会话外日志不建立跨战役去重状态，不阻断主线程。
 * 最近修改：2026-12-31。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.util.UUID;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.ui.StarsectorCreditAmountDisplaySettings;
import org.sectorbourse.diagnostics.CompactFailureDiagnosticV1;

/** 受 `uiLoggingEnabled` 和 `developerMode` 控制的源头诊断入口。 */
public final class SectorBourseDiagnosticLog {
  private SectorBourseDiagnosticLog() {}

  /** 为新的 Campaign 会话读取当前设置并创建独立诊断状态。 */
  public static StarsectorCampaignDiagnosticsV1 createCampaignDiagnostics() {
    LogPolicyV1 policy = loadPolicy();
    String gameVersion = "unavailable";
    try {
      String loaded = Global.getSettings().getGameVersion();
      if (loaded != null && !loaded.trim().isEmpty()) {
        gameVersion = loaded;
      }
    } catch (RuntimeException | LinkageError failure) {
      gameVersion = "unavailable";
    }
    return StarsectorCampaignDiagnosticsV1.createProduction(
        UUID.randomUUID().toString(),
        policy.enabled,
        policy.developerMode,
        gameVersion,
        SectorBourseModPlugin.modVersion());
  }

  private static LogPolicyV1 loadPolicy() {
    // 启动阶段尚不能依赖 ABI 或 Campaign 会话，只读取游戏合并 JSON 与 Luna 直接值；
    // 这样运行时引导失败的堆栈也会遵循玩家的 developerMode 设置。
    try {
      JSONObject merged =
          LunaSettingsBridge.load(StarsectorCreditAmountDisplaySettings.SETTINGS_PATH);
      JSONObject display =
          merged.optJSONObject(StarsectorCreditAmountDisplaySettings.DISPLAY_SECTION);
      if (display == null) {
        return new LogPolicyV1(
            StarsectorCreditAmountDisplaySettings.DEFAULT_UI_LOGGING_ENABLED, false);
      }
      return new LogPolicyV1(
          display.optBoolean(
              StarsectorCreditAmountDisplaySettings.UI_LOGGING_ENABLED_KEY,
              StarsectorCreditAmountDisplaySettings.DEFAULT_UI_LOGGING_ENABLED),
          display.optBoolean(StarsectorCreditAmountDisplaySettings.DEVELOPER_MODE_KEY, false));
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      return new LogPolicyV1(true, false);
    }
  }

  /** 记录一次异常；同一摘要只输出一次，避免每帧重复刷日志。 */
  public static void warn(Logger logger, String code, String context, Throwable failure) {
    StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
    LogPolicyV1 bootstrapPolicy = diagnostics == null ? loadPolicy() : null;
    boolean enabled = diagnostics == null ? bootstrapPolicy.enabled : diagnostics.logsEnabled();
    if (!enabled) {
      return;
    }
    String detail;
    try {
      detail = CompactFailureDiagnosticV1.format(code, context, failure);
    } catch (RuntimeException | LinkageError formattingFailure) {
      StarsectorHostLogBoundaryV1.warn(
          logger,
          "[SXB][DIAG] code="
              + "SXB-DIAG-FORMAT"
              + ";ctx=preencode;failure="
              + formattingFailure.getClass().getSimpleName(),
          null,
          diagnostics);
      return;
    }
    if (diagnostics == null || diagnostics.shouldEmit(detail)) {
      boolean developerMode =
          diagnostics == null ? bootstrapPolicy.developerMode : diagnostics.developerMode();
      String incidentId =
          diagnostics == null
              ? ""
              : diagnostics
                  .captureUiWarning(code, detail)
                  .map(StarsectorDiagnosticIncidentSessionV1.CaptureResultV1::incidentId)
                  .orElse("");
      String line =
          "[SXB][DIAG]" + (incidentId.isEmpty() ? " " : " incidentId=" + incidentId + " ") + detail;
      if (developerMode && failure != null) {
        StarsectorHostLogBoundaryV1.warn(logger, line, failure, diagnostics);
      } else {
        StarsectorHostLogBoundaryV1.warn(logger, line, null, diagnostics);
      }
    }
  }

  /** 记录一条保留短原因的临界诊断；原因会被压成单行并截断，不输出完整堆栈。 */
  public static void warnWithReason(Logger logger, String code, String context, Throwable failure) {
    StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
    LogPolicyV1 bootstrapPolicy = diagnostics == null ? loadPolicy() : null;
    boolean enabled = diagnostics == null ? bootstrapPolicy.enabled : diagnostics.logsEnabled();
    if (!enabled) {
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
      StarsectorHostLogBoundaryV1.warn(
          logger,
          "[SXB][DIAG] code=SXB-DIAG-FORMAT;ctx=reason;failure="
              + formattingFailure.getClass().getSimpleName(),
          null,
          diagnostics);
      return;
    }
    if (diagnostics == null || diagnostics.shouldEmit(detail)) {
      boolean developerMode =
          diagnostics == null ? bootstrapPolicy.developerMode : diagnostics.developerMode();
      String incidentId =
          diagnostics == null
              ? ""
              : diagnostics
                  .captureUiWarning(code, detail)
                  .map(StarsectorDiagnosticIncidentSessionV1.CaptureResultV1::incidentId)
                  .orElse("");
      String line =
          "[SXB][DIAG]" + (incidentId.isEmpty() ? " " : " incidentId=" + incidentId + " ") + detail;
      if (developerMode && failure != null) {
        StarsectorHostLogBoundaryV1.warn(logger, line, failure, diagnostics);
      } else {
        StarsectorHostLogBoundaryV1.warn(logger, line, null, diagnostics);
      }
    }
  }

  /** 记录一次不含异常对象的稳定阶段诊断。 */
  public static void warn(Logger logger, String code, String context) {
    warn(logger, code, context, null);
  }

  /**
   * 记录“程序仍在运行，但已偏离设计契约”的严重警告。
   *
   * <p>它不把契约违例伪装成崩溃，也不静默降级：日志以 {@code [SXB][SEVERE]} 输出，并在诊断 incident 中保留 WARNING
   * 严重度与独立稳定键。典型场景是日开没有任何可交易标的、移动殖民地有合格产业却没有任何已上市公司可承接，或 完整/轻量采集路径丢掉了分类必需事实。
   */
  public static void severeWarning(Logger logger, String code, String context) {
    emitInvariant(logger, code, context, null, null, false);
  }

  /** 记录带异常对象的严重警告；只有开发者模式输出异常堆栈。 */
  public static void severeWarning(Logger logger, String code, String context, Throwable failure) {
    emitInvariant(logger, code, context, failure, null, false);
  }

  /** 使用调用方所属战役的诊断状态记录严重警告，禁止异步 worker 再查询静态当前会话。 */
  public static void severeWarningFor(
      Logger logger,
      String code,
      String context,
      StarsectorCampaignDiagnosticsV1 explicitDiagnostics) {
    emitInvariant(logger, code, context, null, explicitDiagnostics, false);
  }

  /**
   * 记录已经使可观察数据或结果错误的契约错误。
   *
   * <p>ERROR 表示设计上必须成立的事实被破坏，例如 Rust 已产出带商品锚的分类、适配层却送出了零条公司观察，或市场 仍有通道却被计划成零个标的。日志与 incident 均使用
   * ERROR 严重度，但本方法仍只观察、不修改业务状态。
   */
  public static void error(Logger logger, String code, String context) {
    emitInvariant(logger, code, context, null, null, true);
  }

  /** 记录带异常对象的契约错误；普通模式仍只输出压缩摘要，开发者模式附异常堆栈。 */
  public static void error(Logger logger, String code, String context, Throwable failure) {
    emitInvariant(logger, code, context, failure, null, true);
  }

  /** 使用调用方所属战役的诊断状态记录契约错误，禁止异步 worker 再查询静态当前会话。 */
  public static void errorFor(
      Logger logger,
      String code,
      String context,
      StarsectorCampaignDiagnosticsV1 explicitDiagnostics) {
    emitInvariant(logger, code, context, null, explicitDiagnostics, true);
  }

  private static void emitInvariant(
      Logger logger,
      String code,
      String context,
      Throwable failure,
      StarsectorCampaignDiagnosticsV1 explicitDiagnostics,
      boolean error) {
    StarsectorCampaignDiagnosticsV1 diagnostics =
        explicitDiagnostics != null ? explicitDiagnostics : currentCampaignDiagnostics();
    LogPolicyV1 bootstrapPolicy = diagnostics == null ? loadPolicy() : null;
    boolean enabled = diagnostics == null ? bootstrapPolicy.enabled : diagnostics.logsEnabled();
    if (!enabled) {
      return;
    }
    String detail;
    try {
      detail = CompactFailureDiagnosticV1.format(code, context, failure);
    } catch (RuntimeException | LinkageError formattingFailure) {
      StarsectorHostLogBoundaryV1.warn(
          logger,
          "[SXB][DIAG] code=SXB-DIAG-FORMAT;ctx=invariant;failure="
              + formattingFailure.getClass().getSimpleName(),
          null,
          diagnostics);
      return;
    }
    // 同一 code 在 ERROR 与 SEVERE 下使用独立去重键，防止不同严重度互相吞掉首条证据。
    String dedupeKey = (error ? "ERROR:" : "SEVERE:") + detail;
    if (diagnostics == null || diagnostics.shouldEmit(dedupeKey)) {
      boolean developerMode =
          diagnostics == null ? bootstrapPolicy.developerMode : diagnostics.developerMode();
      String incidentId =
          diagnostics == null
              ? ""
              : (error
                      ? diagnostics.captureDiagnosticError(code, detail)
                      : diagnostics.captureDiagnosticWarning(code, detail))
                  .map(StarsectorDiagnosticIncidentSessionV1.CaptureResultV1::incidentId)
                  .orElse("");
      String prefix = error ? "[SXB][ERROR]" : "[SXB][SEVERE]";
      String line =
          prefix + (incidentId.isEmpty() ? " " : " incidentId=" + incidentId + " ") + detail;
      if (error) {
        if (developerMode && failure != null) {
          StarsectorHostLogBoundaryV1.error(logger, line, failure, diagnostics);
        } else {
          StarsectorHostLogBoundaryV1.error(logger, line, null, diagnostics);
        }
      } else if (developerMode && failure != null) {
        StarsectorHostLogBoundaryV1.warn(logger, line, failure, diagnostics);
      } else {
        StarsectorHostLogBoundaryV1.warn(logger, line, null, diagnostics);
      }
    }
  }

  /**
   * 开发者模式下记录一条单行阶段日志；相同阶段只输出一次，避免逐帧刷屏。
   *
   * @param logger 目标游戏日志器
   * @param code 稳定阶段码
   * @param context 单行上下文
   */
  public static void developer(Logger logger, String code, String context) {
    developerWithDiagnostics(logger, code, context, null);
  }

  /** 使用调用方所属战役的诊断状态记录开发者阶段日志，禁止异步 worker 再查询静态当前会话。 */
  public static void developerFor(
      Logger logger,
      String code,
      String context,
      StarsectorCampaignDiagnosticsV1 explicitDiagnostics) {
    developerWithDiagnostics(logger, code, context, explicitDiagnostics);
  }

  private static void developerWithDiagnostics(
      Logger logger,
      String code,
      String context,
      StarsectorCampaignDiagnosticsV1 explicitDiagnostics) {
    StarsectorCampaignDiagnosticsV1 diagnostics =
        explicitDiagnostics != null ? explicitDiagnostics : currentCampaignDiagnostics();
    LogPolicyV1 bootstrapPolicy = diagnostics == null ? loadPolicy() : null;
    boolean enabled = diagnostics == null ? bootstrapPolicy.enabled : diagnostics.logsEnabled();
    boolean developerMode =
        diagnostics == null ? bootstrapPolicy.developerMode : diagnostics.developerMode();
    if (!enabled || !developerMode) {
      return;
    }
    String detail = developerLine(code, context);
    if (diagnostics == null || diagnostics.shouldEmit(detail)) {
      StarsectorHostLogBoundaryV1.info(logger, "[SXB][DEV] " + detail, null, diagnostics);
    }
  }

  /** 开发者模式下记录阶段和异常摘要；异常仍只输出一次，避免重复堆栈。 */
  public static void developerWithReason(
      Logger logger, String code, String context, Throwable failure) {
    StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
    LogPolicyV1 bootstrapPolicy = diagnostics == null ? loadPolicy() : null;
    boolean enabled = diagnostics == null ? bootstrapPolicy.enabled : diagnostics.logsEnabled();
    boolean developerMode =
        diagnostics == null ? bootstrapPolicy.developerMode : diagnostics.developerMode();
    if (!enabled || !developerMode) {
      return;
    }
    String detail = developerLine(code, context);
    if (failure != null) {
      detail += ";failure=" + oneLine(failure.getClass().getSimpleName());
    }
    if (diagnostics == null || diagnostics.shouldEmit(detail)) {
      if (failure == null) {
        StarsectorHostLogBoundaryV1.info(logger, "[SXB][DEV] " + detail, null, diagnostics);
      } else {
        StarsectorHostLogBoundaryV1.info(logger, "[SXB][DEV] " + detail, failure, diagnostics);
      }
    }
  }

  /** 返回当前 Campaign 会话是否启用了开发者诊断模式。 */
  public static boolean developerMode() {
    StarsectorCampaignDiagnosticsV1 diagnostics = currentCampaignDiagnostics();
    return diagnostics == null ? loadPolicy().developerMode : diagnostics.developerMode();
  }

  private static StarsectorCampaignDiagnosticsV1 currentCampaignDiagnostics() {
    try {
      return SectorBourseModPlugin.currentCampaignDiagnostics();
    } catch (RuntimeException | LinkageError failure) {
      return null;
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

  private static final class LogPolicyV1 {
    private final boolean enabled;
    private final boolean developerMode;

    private LogPolicyV1(boolean enabled, boolean developerMode) {
      this.enabled = enabled;
      this.developerMode = developerMode;
    }
  }
}
