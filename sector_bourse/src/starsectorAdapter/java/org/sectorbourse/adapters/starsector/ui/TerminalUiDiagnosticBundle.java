/*
 * 职责：在检测到 UI/数据异常时保存一份精简诊断 JSON。
 * 边界：只保存公开运行时投影和最近 UI 日志，不复制、不修改正式存档；异常码去重只属于当前 Campaign。
 * 失败语义：诊断写入失败或旧战役迟到回调只返回未写入，不改变终端或新战役状态。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.time.Instant;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

/** 按异常码去重的单文件诊断快照。 */
public final class TerminalUiDiagnosticBundle {
  /** 固定诊断快照路径。 */
  public static final String PATH = "sector_bourse/diagnostics/latest-issue.json";

  /** 回退路径；仅用于 common 目录不支持子目录时。 */
  public static final String FALLBACK_PATH = "sector_bourse/latest-issue.json";

  /** 同一异常码的最小写入间隔。 */
  public static final long DEDUPLICATION_MILLIS = 30_000L;

  private static final Logger LOG = Global.getLogger(TerminalUiDiagnosticBundle.class);

  private TerminalUiDiagnosticBundle() {}

  /**
   * 执行一次用户主动触发的诊断导出。
   *
   * <p>不使用 UI 警告的限频窗口；每次点击都覆盖 latest-issue.json，内容仍只包含 公开快照字段和最近 UI 日志。
   *
   * @param snapshot 当前已提交快照，可为空
   * @param recentLog 最近 UI 日志
   * @return 是否写入成功
   */
  public static synchronized boolean export(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, String recentLog) {
    return export(
        SectorBourseModPlugin.currentCampaignDiagnostics(), snapshot, null, null, null, recentLog);
  }

  /**
   * 执行一次带当前持久化摘要的手动诊断导出。
   *
   * @param snapshot 当前已提交快照，可为空
   * @param persistence 当前持久化摘要，可为空
   * @param recentLog 最近 UI 日志
   * @return 是否写入成功
   */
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

  /**
   * 执行一次带持久化和本地化摘要的手动诊断导出。
   *
   * @param snapshot 当前已提交快照，可为空
   * @param persistence 当前持久化摘要，可为空
   * @param localization 当前本地化门面，可为空
   * @param recentLog 最近 UI 日志
   * @return 是否写入成功
   */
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

  /**
   * 执行一次带经济观察摘要的手动诊断导出。
   *
   * @param snapshot 当前已提交快照，可为空
   * @param persistence 当前持久化摘要，可为空
   * @param localization 当前本地化门面，可为空
   * @param economy 当前经济观察快照，可为空
   * @param recentLog 最近 UI 日志
   * @return 是否写入成功
   */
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
    diagnostics.resetIssueDeduplication();
    return capture(
        diagnostics,
        "MANUAL_EXPORT",
        "manual diagnostics export",
        snapshot,
        persistence,
        localization,
        economy,
        recentLog);
  }

  /**
   * 写入诊断快照。
   *
   * @param code 稳定异常码
   * @param details 非敏感说明
   * @param snapshot 当前已提交快照，可为空
   * @param recentLog 最近 UI 日志
   * @return 是否实际写入
   */
  public static synchronized boolean capture(
      String code,
      String details,
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      String recentLog) {
    return capture(
        SectorBourseModPlugin.currentCampaignDiagnostics(),
        code,
        details,
        snapshot,
        null,
        null,
        null,
        recentLog);
  }

  static synchronized boolean capture(
      StarsectorCampaignDiagnosticsV1 diagnostics,
      String code,
      String details,
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      String recentLog) {
    return capture(diagnostics, code, details, snapshot, null, null, null, recentLog);
  }

  static synchronized boolean capture(
      StarsectorCampaignDiagnosticsV1 diagnostics,
      String code,
      String details,
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      PersistenceStatusSummaryV1 persistence,
      TerminalLocalization localization,
      GameEconomySnapshot economy,
      String recentLog) {
    if (diagnostics == null || diagnostics.isClosed()) {
      return false;
    }
    long now = System.currentTimeMillis();
    if (!diagnostics.issueCaptureAllowed(code, now, DEDUPLICATION_MILLIS)) {
      return false;
    }
    JSONObject root = new JSONObject();
    try {
      root.put("schema_version", 1);
      root.put("code", code);
      root.put("captured_at", Instant.ofEpochMilli(now).toString());
      root.put("details", details == null ? "" : details);
      appendSnapshot(root, snapshot);
      appendPersistence(root, persistence);
      appendLocalization(root, localization);
      appendEconomy(root, economy);
      root.put("recent_ui_log", recentLog == null ? "" : recentLog);
      try {
        Global.getSettings().writeTextFileToCommon(PATH, root.toString(2));
      } catch (IOException firstFailure) {
        Global.getSettings().writeTextFileToCommon(FALLBACK_PATH, root.toString(2));
      }
      diagnostics.markIssueCaptured(code, now);
      return true;
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][UI][DIAGNOSTIC] issue snapshot could not be written.", failure);
      return false;
    }
  }

  private static void appendPersistence(JSONObject root, PersistenceStatusSummaryV1 persistence)
      throws JSONException {
    if (persistence == null) {
      root.put("persistence", "unavailable");
      return;
    }
    root.put("persistence_bound", persistence.bound());
    root.put("persistence_status", persistence.statusCode());
    root.put("persistence_generation", persistence.generationId().orElse(""));
    root.put(
        "persistence_committed_sequence",
        persistence.committedSequence().isPresent()
            ? persistence.committedSequence().getAsLong()
            : -1L);
    root.put("persistence_diagnostic", persistence.diagnosticCode().orElse(""));
    root.put("persistence_map_identity_stable", persistence.mapIdentityStable());
    root.put("persistence_write_allowed", persistence.writeAllowed());
    root.put("persistence_write_pipeline_enabled", persistence.writePipelineEnabled());
    root.put("persistence_save_event", persistence.saveEvent().name());
    root.put("persistence_save_event_diagnostic", persistence.saveEventDiagnosticCode().orElse(""));
  }

  private static void appendLocalization(JSONObject root, TerminalLocalization localization)
      throws JSONException {
    if (localization == null) {
      root.put("locale_status", "NOT_MEASURED");
      root.put("locale_requested", "NOT_MEASURED");
      root.put("locale_resolved", "NOT_MEASURED");
      root.put("locale_supported", "NOT_MEASURED");
      return;
    }
    root.put("locale_status", localization.catalogStatus());
    root.put("locale_requested", localization.requestedLocale());
    root.put("locale_resolved", localization.resolvedLocale());
    root.put("locale_supported", localization.supportedLocales().toString());
    root.put("font_status", "NOT_MEASURED");
    root.put("ime_status", "NOT_MEASURED");
  }

  private static void appendEconomy(JSONObject root, GameEconomySnapshot economy)
      throws JSONException {
    if (economy == null) {
      root.put("economy", "unavailable");
      return;
    }
    root.put("economy_visible_markets", economy.visibleMarketCount());
    root.put("economy_hidden_markets", economy.hiddenMarketCount());
    root.put("economy_failed_markets", economy.failedMarketCount());
    root.put("economy_failed_industries", economy.failedIndustryCount());
    root.put("economy_failed_commodities", economy.failedCommodityCount());
    root.put("economy_source_mod_count", economy.sourceModIds().size());
    root.put("economy_unique_industries", economy.uniqueIndustryCount());
    root.put("economy_commodities", economy.economicCommodityCount());
    root.put("economy_classified_industries", economy.classification().classifiedCount());
    root.put("economy_unclassified_industries", economy.classification().unclassifiedCount());
  }

  private static void appendSnapshot(
      JSONObject root, TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot) throws JSONException {
    if (snapshot == null) {
      root.put("snapshot", "unavailable");
      return;
    }
    root.put("generation_id", snapshot.observation().generationId().value());
    root.put("market_count", snapshot.markets().size());
    root.put("position_count", snapshot.positionLots().size());
    root.put("active_order_count", snapshot.activeOrders().size());
    root.put("fill_count", snapshot.account().recentFills().size());
    if (!snapshot.primaryMarket().isPresent()) {
      root.put("market", "unavailable");
      return;
    }
    FillStagedCommitMarketStateV1 state = snapshot.primary();
    String instrumentId = state.snapshot().instrumentId();
    root.put("instrument_id", instrumentId);
    root.put("market_tick", state.snapshot().tick());
    root.put("market_day", state.snapshot().dayId());
    root.put("clean_mark_raw", state.snapshot().cleanMark().raw());
    root.put("bid_raw", state.snapshot().bid().raw());
    root.put("ask_raw", state.snapshot().ask().raw());
    root.put("recent_clean_mark_count", snapshot.recentCleanMarks(instrumentId).size());
    appendParticipantContext(root, state);
  }

  private static void appendParticipantContext(JSONObject root, FillStagedCommitMarketStateV1 state)
      throws JSONException {
    if (!state.participantContext().isPresent()) {
      root.put("participant_context", "legacy_or_missing");
      return;
    }
    StarsectorParticipantAttributionProjectionV1.ViewV1 model =
        StarsectorParticipantAttributionProjectionV1.INSTANCE.project(
            state.participantContext().get(), state.snapshot().dayId());
    root.put("participant_context", "present");
    root.put("participant_active_sources", model.activeSourceCount());
    root.put("participant_visible_sources", model.sources().size());
    JSONArray sources = new JSONArray();
    for (StarsectorParticipantAttributionProjectionV1.SourceV1 source : model.sources()) {
      JSONObject item = new JSONObject();
      item.put("kind", source.kind().name());
      item.put("source_day", source.sourceDay());
      item.put("market_id", source.marketId());
      item.put("commodity_id", source.relatedCommodityId());
      item.put("pressure_raw_bps", source.pressureDeltaBps());
      item.put("effective_pressure_bps", source.effectivePressureDeltaBps());
      item.put("attention_ppm", source.attentionDeltaPpm());
      item.put("source_weight_ppm", source.sourceWeightPpm());
      item.put("expires_after_days", source.expiresAfterDays());
      sources.put(item);
    }
    root.put("participant_sources", sources);
  }
}
