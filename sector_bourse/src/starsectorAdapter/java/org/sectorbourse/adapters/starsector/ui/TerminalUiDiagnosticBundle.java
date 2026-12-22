/*
 * 职责：把终端 UI 的故障/手动导出边界转接到当前 Campaign 的 Rust incident 会话。
 * 边界：不写旧 UI 最新 JSON、不序列化 UI 快照或日志原文、不持有静态会话状态；只传递稳定短码与摘要。
 * 失败语义：诊断句柄关闭、磁盘失败或协议异常只返回 false，不改变终端、订单、账本或市场结果。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Optional;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorDiagnosticIncidentSessionV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

/** 终端 UI 诊断故障/导出到 Rust incident store 的薄适配器。 */
public final class TerminalUiDiagnosticBundle {
  /** 历史 UI 侧节流窗口保留为常量，实际重复累计由 Rust incident owner 负责。 */
  public static final long DEDUPLICATION_MILLIS = 30_000L;

  private TerminalUiDiagnosticBundle() {}

  /** 玩家手动导出当前会话故障证据与最后完整 flight 快照。 */
  public static synchronized boolean export(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, String recentLog) {
    return export(
        SectorBourseModPlugin.currentCampaignDiagnostics(), snapshot, null, null, null, recentLog);
  }

  /** 玩家手动导出当前会话故障证据与最后完整 flight 快照。 */
  public static synchronized boolean export(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      PersistenceStatusSummaryV1 persistence,
      String recentLog) {
    return export(
        SectorBourseModPlugin.currentCampaignDiagnostics(),
        snapshot,
        persistence,
        null,
        null,
        recentLog);
  }

  /** 玩家手动导出当前会话故障证据与最后完整 flight 快照。 */
  public static synchronized boolean export(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      PersistenceStatusSummaryV1 persistence,
      TerminalLocalization localization,
      String recentLog) {
    return export(
        SectorBourseModPlugin.currentCampaignDiagnostics(),
        snapshot,
        persistence,
        localization,
        null,
        recentLog);
  }

  /** 玩家手动导出当前会话故障证据与最后完整 flight 快照。 */
  public static synchronized boolean export(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      PersistenceStatusSummaryV1 persistence,
      TerminalLocalization localization,
      GameEconomySnapshot economy,
      String recentLog) {
    return export(
        SectorBourseModPlugin.currentCampaignDiagnostics(),
        snapshot,
        persistence,
        localization,
        economy,
        recentLog);
  }

  static synchronized boolean export(
      StarsectorCampaignDiagnosticsV1 diagnostics,
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      PersistenceStatusSummaryV1 persistence,
      TerminalLocalization localization,
      GameEconomySnapshot economy,
      String recentLog) {
    if (diagnostics == null || diagnostics.isClosed()) {
      return false;
    }
    String summary =
        "manual diagnostic export snapshot="
            + (snapshot == null ? "unavailable" : snapshot.observation().generationId().value())
            + " persistence="
            + (persistence == null ? "unavailable" : persistence.statusCode())
            + " locale="
            + (localization == null ? "unavailable" : localization.resolvedLocale())
            + " economy="
            + (economy == null ? "unavailable" : Integer.toString(economy.visibleMarketCount()))
            + " recentLines="
            + countLines(recentLog);
    Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captured;
    try {
      captured = diagnostics.captureManualExport("manual", summary);
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
    return captured.isPresent();
  }

  /** 捕获一次 UI/数据异常；重复同一稳定码由 Rust 累计 incident 次数与首末时间。 */
  public static synchronized boolean capture(
      String code,
      String details,
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      String recentLog) {
    return capture(
        SectorBourseModPlugin.currentCampaignDiagnostics(), code, details, snapshot, recentLog);
  }

  static synchronized boolean capture(
      StarsectorCampaignDiagnosticsV1 diagnostics,
      String code,
      String details,
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      String recentLog) {
    if (diagnostics == null || diagnostics.isClosed()) {
      return false;
    }
    String summary =
        (details == null || details.trim().isEmpty() ? "UI diagnostic failure" : details)
            + ";snapshot="
            + (snapshot == null ? "unavailable" : snapshot.observation().generationId().value())
            + ";recentLines="
            + countLines(recentLog);
    try {
      return diagnostics.captureUiWarning(code, summary).isPresent();
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private static int countLines(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    int count = 1;
    for (int index = 0; index < text.length(); index++) {
      if (text.charAt(index) == '\n') {
        count++;
      }
    }
    return count;
  }
}
