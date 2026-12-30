/*
 * 职责：把已提交会话投影组织为 retained 页面、票据、上下文条、侧栏和只读表格 Content 规格。
 * 边界：只构造不可变内容模型，不直接写像素或提交交易命令。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import java.awt.Color;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.AssetFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ChartMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanTriggerBasis;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketHeatmapScope;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketSectorAggregate;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketSort;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.OrderFilter;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartTradeSummaryV1;
import org.sectorbourse.adapters.starsector.ui.framework.RailScrollV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.SectorBreadthTableViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.Table;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationProductionSceneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextHighlightV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.MarketBreadthViewV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.PositionAggregateV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionMarketProjectionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionPresenterProjectionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionWorkstationContextV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCategoryResolverV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.runtime.AccountDailyHistoryEntryV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionStatusKindV1;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.AccountCalendarWindowV1;
import org.sectorbourse.ui.CompanyNewsCopyV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingListWindowV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.UiLocalizedTabSetV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

abstract class TradingTerminalWorkstationPresenterV1 extends TradingTerminalWorkstationStateV1 {
  /** 账户活动页签的声明顺序、标识和本地化标题只从共享描述集合读取。 */
  private static final UiLocalizedTabSetV1<AccountActivityModeV1> ACCOUNT_ACTIVITY_TABS =
      AccountActivityModeV1.tabSet();

  /** 公司研究页签与输入层共用同一顺序和回退文案，避免 Presenter 另维护标题数组。 */
  private static final UiLocalizedTabSetV1<CompanyResearchSectionV1> COMPANY_RESEARCH_TABS =
      CompanyResearchSectionV1.tabSet();

  String[] campaignClockLines() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return new String[] {
        session().label("sxb.ui.clock.date_unavailable", "DATE --"),
        session().label("sxb.ui.clock.time_unavailable", "--:--")
      };
    }
    CampaignClockAPI clock = Global.getSector().getClock();
    String date = clock.getDateString();
    if (date == null || date.isEmpty()) {
      date = clock.getCycle() + "-" + clock.getMonth() + "-" + clock.getDay();
    }
    int minute = 0;
    Calendar calendar = clock.getCal();
    if (calendar != null) {
      minute = calendar.get(Calendar.MINUTE);
    }
    return new String[] {
      date, String.format(java.util.Locale.ROOT, "%02d:%02d", clock.getHour(), minute)
    };
  }

  Color marketChangeColor(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = session().marketReturnSummary(snapshot, instrumentId, market);
    return summary.available() ? directionColor(summary.changePpm()) : WORKSTATION_TEXT;
  }

  static int marketPageCount(List<String> allIds, int pageCapacity) {
    return TradingListWindowV1.pageCount(allIds.size(), Math.max(1, pageCapacity));
  }

  TradingFormContentV1 companyCatalogMigrationFormContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            session().label("sxb.ui.company_migration.title", "公司身份迁移")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session()
                .label(
                    "sxb.ui.company_migration.subtitle", "核对后才会写入新存档代次；现金、持仓、订单和历史目标身份按同一映射保留。")));
    if (session().companyCatalogMigrationResult != null) {
      addCompanyCatalogMigrationResultBlocks(blocks, session().companyCatalogMigrationResult);
    } else {
      addCompanyCatalogMigrationPreviewBlocks(
          blocks,
          session().companyCatalogMigrationPreview == null
              ? TradingTerminalSessionController.unavailableCompanyCatalogMigrationPreviewView()
              : session().companyCatalogMigrationPreview);
    }
    blocks.add(companyCatalogMigrationActions());
    return new TradingFormContentV1(blocks);
  }

  void addCompanyCatalogMigrationPreviewBlocks(
      List<TradingFormContentV1.BlockV1> blocks, CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    TradingFormContentV1.ToneV1 tone =
        preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
            ? TradingFormContentV1.ToneV1.ACCENT
            : preview.state() == CompanyCatalogMigrationUiPort.StateV1.NONE
                ? TradingFormContentV1.ToneV1.INFO
                : TradingFormContentV1.ToneV1.WARNING;
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            tone,
            companyCatalogMigrationPreviewHeadline(preview)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            preview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED
                ? TradingFormContentV1.ToneV1.WARNING
                : TradingFormContentV1.ToneV1.TEXT,
            companyCatalogMigrationPreviewDetail(preview)));
    if (preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
        || preview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED) {
      addCompanyCatalogMigrationCountBlocks(blocks, preview);
    }
  }

  void addCompanyCatalogMigrationCountBlocks(
      List<TradingFormContentV1.BlockV1> blocks, CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            session().label("sxb.ui.company_migration.count_to_migrate", "待迁移公司")
                + " "
                + preview.mappedCompanies()
                + "    "
                + session().label("sxb.ui.company_migration.count_already", "已可移植")
                + " "
                + preview.alreadyCatalogBackedCompanies()
                + "    "
                + session().label("sxb.ui.company_migration.count_independent", "独立市场不变")
                + " "
                + preview.independentMarketCompanies()
                + "    "
                + session().label("sxb.ui.company_migration.count_missing", "缺少目录条目")
                + " "
                + preview.missingCatalogEntries()));
    if (!preview.mappedTargets().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              session().label("sxb.ui.company_migration.targets", "目标公司")));
      List<UiTextHighlightV1> targetHighlights = new ArrayList<UiTextHighlightV1>();
      String locale = session().localization.requestedLocale();
      for (CompanyCatalogMigrationUiPort.TargetCompanyV1 target : preview.mappedTargets()) {
        String displayName = target.displayName(locale);
        if (!displayName.isEmpty()) {
          targetHighlights.add(
              new UiTextHighlightV1(
                  displayName, companyCatalogMigrationTargetColor(target, locale)));
        }
      }
      blocks.add(
          TradingFormContentV1.highlightedText(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              companyCatalogMigrationTargetSummary(preview),
              targetHighlights.toArray(new UiTextHighlightV1[targetHighlights.size()])));
    }
  }

  void addCompanyCatalogMigrationResultBlocks(
      List<TradingFormContentV1.BlockV1> blocks, CompanyCatalogMigrationUiPort.ResultV1 result) {
    if (result.applied()) {
      boolean ready = result.runtimeReady();
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              ready ? TradingFormContentV1.ToneV1.POSITIVE : TradingFormContentV1.ToneV1.WARNING,
              session()
                  .label(
                      ready
                          ? "sxb.ui.company_migration.success_heading"
                          : "sxb.ui.company_migration.runtime_pending_heading",
                      ready ? "迁移已保存" : "迁移已保存，交易服务尚未恢复")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              session()
                  .label(
                      ready
                          ? "sxb.ui.company_migration.success_detail"
                          : "sxb.ui.company_migration.runtime_pending_detail",
                      ready ? "新存档代次已确认；现金、持仓、订单与历史按同一映射保留。" : "新存档代次已确认；请重新打开终端或重新读档后再交易。")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session().label("sxb.ui.company_migration.migrated_companies", "已迁移公司")
                  + " "
                  + result.migratedCompanies()
                  + "    "
                  + session().label("sxb.ui.company_migration.migrated_instruments", "已重键工具")
                  + " "
                  + result.migratedInstruments()));
      return;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.WARNING,
            session().label("sxb.ui.company_migration.failure_heading", "迁移未确认")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.WARNING,
            session().companyCatalogMigrationFailureText(result.failure())));
  }

  TradingFormContentV1.RowBlockV1 companyCatalogMigrationActions() {
    List<TradingFormContentV1.CellV1> cells = new ArrayList<TradingFormContentV1.CellV1>();
    if (session().companyCatalogMigrationResult != null) {
      if (session().companyCatalogMigrationResult.applied()
          && session().companyCatalogMigrationResult.runtimeReady()) {
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-continue",
                session().label("sxb.ui.company_migration.continue", "继续"),
                true,
                true,
                TradingFormContentV1.ToneV1.ACCENT,
                TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CLOSE));
      } else {
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-refresh",
                session().label("sxb.ui.company_migration.refresh", "重新检查"),
                true,
                false,
                TradingFormContentV1.ToneV1.INFO,
                TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REFRESH));
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-close",
                session().label("sxb.ui.company_migration.close", "关闭"),
                true,
                false,
                TradingFormContentV1.ToneV1.TEXT,
                TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CLOSE));
      }
      return TradingFormContentV1.row(
          30, 4, cells.toArray(new TradingFormContentV1.CellV1[cells.size()]));
    }
    CompanyCatalogMigrationUiPort.PreviewV1 preview =
        session().companyCatalogMigrationPreview == null
            ? TradingTerminalSessionController.unavailableCompanyCatalogMigrationPreviewView()
            : session().companyCatalogMigrationPreview;
    boolean ready = preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY;
    cells.add(
        companyCatalogMigrationButtonCell(
            "company-migration-confirm",
            session().label("sxb.ui.company_migration.confirm", "确认迁移"),
            ready,
            ready,
            ready ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CONFIRM));
    if (!ready) {
      cells.add(
          companyCatalogMigrationButtonCell(
              "company-migration-refresh",
              session().label("sxb.ui.company_migration.refresh", "重新检查"),
              true,
              false,
              TradingFormContentV1.ToneV1.INFO,
              TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REFRESH));
    }
    cells.add(
        companyCatalogMigrationButtonCell(
            "company-migration-cancel",
            session()
                .label(
                    ready ? "sxb.ui.company_migration.cancel" : "sxb.ui.company_migration.close",
                    ready ? "稍后处理" : "关闭"),
            true,
            false,
            TradingFormContentV1.ToneV1.TEXT,
            TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CLOSE));
    return TradingFormContentV1.row(
        30, 4, cells.toArray(new TradingFormContentV1.CellV1[cells.size()]));
  }

  TradingFormContentV1.CellV1 companyCatalogMigrationButtonCell(
      String id,
      String text,
      boolean enabled,
      boolean selected,
      TradingFormContentV1.ToneV1 tone,
      String optionId) {
    return TradingFormContentV1.buttonCell(
        new TradingFormContentV1.ActionV1(
            id, text, enabled, selected, tone, () -> buttonPressed(optionId)),
        1f,
        120);
  }

  String companyCatalogMigrationTargetSummary(CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    StringBuilder summary = new StringBuilder();
    String locale = session().localization.requestedLocale();
    for (CompanyCatalogMigrationUiPort.TargetCompanyV1 target : preview.mappedTargets()) {
      if (summary.length() > 0) {
        summary.append(" · ");
      }
      summary.append(target.displayName(locale)).append(" (").append(target.ticker()).append(")");
    }
    int remaining = preview.mappedCompanies() - preview.mappedTargets().size();
    if (remaining > 0) {
      if (summary.length() > 0) {
        summary.append(" · ");
      }
      summary
          .append(session().label("sxb.ui.company_migration.more", "另有"))
          .append(" ")
          .append(remaining);
    }
    return summary.toString();
  }

  int companyCatalogMigrationTargetColor(
      CompanyCatalogMigrationUiPort.TargetCompanyV1 target, String locale) {
    String displayName = target.displayName(locale);
    for (CompanyCatalogEntryV1 entry : session().companyCatalog.entries()) {
      if ((!target.ticker().isEmpty() && target.ticker().equalsIgnoreCase(entry.ticker()))
          || displayName.equals(entry.displayName(locale))) {
        return session().catalogCompanyNameColor(entry);
      }
    }
    return TradingWorkstationPaletteV1.TEXT;
  }

  String companyCatalogMigrationPreviewHeadline(CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return session().label("sxb.ui.company_migration.ready_heading", "可确认迁移");
      case BLOCKED:
        switch (preview.blockReason()) {
          case CATALOG_ENTRY_MISSING:
            return session().label("sxb.ui.company_migration.missing_heading", "公司目录缺少条目");
          case SEALED_ARCHIVE:
            return session().label("sxb.ui.company_migration.sealed_heading", "已封存历史阻断迁移");
          case UNSUPPORTED_SOURCE:
          default:
            return session().label("sxb.ui.company_migration.unsupported_heading", "旧档版本不受支持");
        }
      case UNAVAILABLE:
        return session().label("sxb.ui.company_migration.unavailable_heading", "迁移预览暂不可用");
      case NONE:
      default:
        return session().label("sxb.ui.company_migration.none_heading", "无需人工迁移");
    }
  }

  String companyCatalogMigrationPreviewDetail(CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return session()
            .label("sxb.ui.company_migration.ready_detail", "旧公司身份可映射到可移植目录身份；确认前交易与保存保持不可用。");
      case BLOCKED:
        switch (preview.blockReason()) {
          case CATALOG_ENTRY_MISSING:
            return session()
                .label("sxb.ui.company_migration.missing_detail", "未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。");
          case SEALED_ARCHIVE:
            return session()
                .label(
                    "sxb.ui.company_migration.sealed_detail",
                    "该存档已写入 sealed MARKET v5 且仍含旧身份；缺少可重建历史证据时不允许改写。");
          case UNSUPPORTED_SOURCE:
          default:
            return session()
                .label("sxb.ui.company_migration.unsupported_detail", "当前来源版本不在可迁移范围内，未执行任何写入。");
        }
      case UNAVAILABLE:
        return session()
            .label(
                "sxb.ui.company_migration.unavailable_detail",
                "无法读取当前存档的迁移预览；没有修改存档。请查看诊断日志后重新检查。");
      case NONE:
      default:
        return session().label("sxb.ui.company_migration.none_detail", "当前存档没有需要人工确认的旧公司身份。");
    }
  }

  TradingFormContentV1 exitPlanFormContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            session().label("sxb.ui.exit_plan.title", "仓位止盈 / 止损计划")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.exit_plan.subtitle", "仅在触发后提交退出订单。")));
    ExitPlanMode[] modes = {
      ExitPlanMode.TAKE_PROFIT, ExitPlanMode.STOP_LOSS, ExitPlanMode.TRAILING_STOP
    };
    List<TradingFormContentV1.CellV1> modeCells = new ArrayList<TradingFormContentV1.CellV1>();
    for (ExitPlanMode mode : modes) {
      boolean active = mode == session().exitPlanMode;
      modeCells.add(
          TradingFormContentV1.buttonCell(
              new TradingFormContentV1.ActionV1(
                  "exit-plan-mode-" + mode.name(),
                  exitPlanModeText(mode),
                  true,
                  active,
                  active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                  () ->
                      buttonPressed(
                          TradingTerminalSessionController.OPTION_EXIT_PLAN_MODE_PREFIX
                              + mode.name())),
              1f,
              72));
    }
    blocks.add(
        TradingFormContentV1.group(
            "exit-plan-mode-group",
            TradingFormContentV1.ToneV1.ACCENT,
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session().label("sxb.ui.exit_plan.section.mode", "计划类型")),
            TradingFormContentV1.row(
                32, 4, modeCells.toArray(new TradingFormContentV1.CellV1[0]))));
    List<TradingFormContentV1.BlockV1> triggerBlocks =
        new ArrayList<TradingFormContentV1.BlockV1>();
    triggerBlocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.exit_plan.section.trigger", "触发条件")));
    if (session().exitPlanMode != ExitPlanMode.TRAILING_STOP) {
      triggerBlocks.add(
          TradingFormContentV1.row(
              30,
              4,
              TradingFormContentV1.textCell(
                      TradingFormContentV1.TextRoleV1.CAPTION,
                      TradingFormContentV1.ToneV1.MUTED,
                      session().label("sxb.ui.exit_plan.trigger_basis", "触发方式"),
                      0.72f,
                      62,
                      UiTextAlignment.LEFT)
                  .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "exit-plan-basis-percent",
                      session().label("sxb.ui.exit_plan.basis.percent", "盈亏 %"),
                      true,
                      session().exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT,
                      session().exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT
                          ? TradingFormContentV1.ToneV1.ACCENT
                          : TradingFormContentV1.ToneV1.TEXT,
                      () ->
                          buttonPressed(
                              TradingTerminalSessionController.OPTION_EXIT_PLAN_BASIS_PREFIX
                                  + ExitPlanTriggerBasis.RETURN_PERCENT.name())),
                  1f,
                  76),
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "exit-plan-basis-price",
                      session().label("sxb.ui.exit_plan.basis.price", "绝对价格"),
                      true,
                      session().exitPlanTriggerBasis == ExitPlanTriggerBasis.ABSOLUTE_PRICE,
                      session().exitPlanTriggerBasis == ExitPlanTriggerBasis.ABSOLUTE_PRICE
                          ? TradingFormContentV1.ToneV1.ACCENT
                          : TradingFormContentV1.ToneV1.TEXT,
                      () ->
                          buttonPressed(
                              TradingTerminalSessionController.OPTION_EXIT_PLAN_BASIS_PREFIX
                                  + ExitPlanTriggerBasis.ABSOLUTE_PRICE.name())),
                  1f,
                  76)));
    }
    boolean percentBasis = session().exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT;
    String exitPlanValueBeforeEdit =
        percentBasis ? session().exitPlanPercentDraft : session().exitPlanPriceDraft;
    triggerBlocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    percentBasis
                        ? session().label("sxb.ui.exit_plan.return_percent", "盈亏 %")
                        : session().exitPlanMode == ExitPlanMode.TRAILING_STOP
                            ? session().label("sxb.ui.exit_plan.activation_price", "激活价")
                            : session().label("sxb.ui.exit_plan.trigger", "触发价"),
                    0.72f,
                    62,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    percentBasis ? "exit-plan-percent-input" : "exit-plan-price-input",
                    exitPlanValueBeforeEdit,
                    percentBasis ? "10" : "0.00",
                    TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                    true,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        if (percentBasis) {
                          session().exitPlanPercentDraft = value == null ? "" : value;
                        } else {
                          session().exitPlanPriceDraft = value == null ? "" : value;
                        }
                        session().exitPlanError = null;
                      }

                      @Override
                      public void submitted(String value) {
                        session()
                            .commitExitPlanInlineDraft(
                                percentBasis, value, exitPlanValueBeforeEdit);
                      }

                      @Override
                      public void cancelled() {
                        session()
                            .cancelInlineDraft(
                                () -> {
                                  if (percentBasis) {
                                    session().exitPlanPercentDraft = exitPlanValueBeforeEdit;
                                  } else {
                                    session().exitPlanPriceDraft = exitPlanValueBeforeEdit;
                                  }
                                  session().exitPlanError = null;
                                });
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.2f,
                100)));
    if (session().exitPlanMode == ExitPlanMode.TRAILING_STOP) {
      int[] presets = {200, 500, 1000};
      List<TradingFormContentV1.CellV1> presetCells = new ArrayList<TradingFormContentV1.CellV1>();
      presetCells.add(
          TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  session().label("sxb.ui.exit_plan.distance", "距现价"),
                  0.72f,
                  62,
                  UiTextAlignment.LEFT)
              .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH));
      for (int bps : presets) {
        boolean active = session().exitPlanTrailingDistanceBps == bps;
        presetCells.add(
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-distance-" + bps,
                    (bps / 100) + "%",
                    true,
                    active,
                    active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_EXIT_PLAN_DISTANCE_PREFIX
                                + bps)),
                1f,
                48));
      }
      triggerBlocks.add(
          TradingFormContentV1.row(28, 5, presetCells.toArray(new TradingFormContentV1.CellV1[0])));
    } else {
      int[] presets = {500, 1000, 2000, 5000};
      List<TradingFormContentV1.CellV1> presetCells = new ArrayList<TradingFormContentV1.CellV1>();
      presetCells.add(
          TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  session().label("sxb.ui.exit_plan.presets", "快捷幅度"),
                  0.72f,
                  62,
                  UiTextAlignment.LEFT)
              .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH));
      int currentBps = currentExitPlanPercentBps();
      for (int bps : presets) {
        boolean active = percentBasis && currentBps == bps;
        presetCells.add(
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-percent-preset-" + bps,
                    (bps / 100) + "%",
                    true,
                    active,
                    active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_EXIT_PLAN_PERCENT_PRESET_PREFIX
                                + bps)),
                1f,
                42));
      }
      triggerBlocks.add(
          TradingFormContentV1.row(28, 4, presetCells.toArray(new TradingFormContentV1.CellV1[0])));
    }
    triggerBlocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            exitPlanDescription()));
    blocks.add(
        TradingFormContentV1.group(
            "exit-plan-trigger-group", TradingFormContentV1.ToneV1.INFO, triggerBlocks));
    List<TradingFormContentV1.BlockV1> executionBlocks =
        new ArrayList<TradingFormContentV1.BlockV1>();
    executionBlocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.exit_plan.section.execution", "执行设置")));
    int[] exitRatios = {25, 50, 75, 100};
    List<TradingFormContentV1.CellV1> exitRatioCells = new ArrayList<TradingFormContentV1.CellV1>();
    exitRatioCells.add(
        TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session().label("sxb.ui.exit_plan.quantity", "退出比例"),
                0.72f,
                62,
                UiTextAlignment.LEFT)
            .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH));
    for (int ratio : exitRatios) {
      boolean active = session().exitPlanQuantityPercentage == ratio;
      exitRatioCells.add(
          TradingFormContentV1.buttonCell(
              new TradingFormContentV1.ActionV1(
                  "exit-plan-ratio-" + ratio,
                  ratio == 100
                      ? session().label("sxb.ui.exit_plan.quantity_all", "全部")
                      : ratio + "%",
                  true,
                  active,
                  active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                  () ->
                      buttonPressed(
                          TradingTerminalSessionController.OPTION_EXIT_PLAN_RATIO_PREFIX + ratio)),
              1f,
              42));
    }
    exitRatioCells.add(
        TradingFormContentV1.buttonCell(
            new TradingFormContentV1.ActionV1(
                "exit-plan-quantity-edit",
                session().label("sxb.ui.exit_plan.quantity_custom", "自定义"),
                true,
                session().exitPlanQuantityPercentage != 25
                    && session().exitPlanQuantityPercentage != 50
                    && session().exitPlanQuantityPercentage != 75
                    && session().exitPlanQuantityPercentage != 100,
                TradingFormContentV1.ToneV1.INFO,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_QUANTITY_EDIT)),
            0.9f,
            48));
    executionBlocks.add(
        TradingFormContentV1.row(
            28, 4, exitRatioCells.toArray(new TradingFormContentV1.CellV1[0])));
    executionBlocks.add(
        TradingFormContentV1.text(
            "exit-plan-quantity",
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.ACCENT,
            exitPlanQuantityText(),
            UiTextAlignment.LEFT));
    executionBlocks.add(
        TradingFormContentV1.row(
            28,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session().label("sxb.ui.orders.time_in_force", "有效期"),
                0.72f,
                62,
                UiTextAlignment.LEFT),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-tif-day",
                    session().label("sxb.ui.ticket.tif.day", "DAY"),
                    true,
                    session().orderTimeInForce == TimeInForce.DAY,
                    session().orderTimeInForce == TimeInForce.DAY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_TIF_DAY)),
                1f,
                56),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-tif-gtc",
                    session().label("sxb.ui.ticket.tif.gtc", "GTC"),
                    true,
                    session().orderTimeInForce == TimeInForce.GTC,
                    session().orderTimeInForce == TimeInForce.GTC
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_TIF_GTC)),
                1f,
                56)));
    blocks.add(
        TradingFormContentV1.group(
            "exit-plan-execution-group", TradingFormContentV1.ToneV1.ACCENT, executionBlocks));
    if (session().exitPlanError != null && !session().exitPlanError.isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.NEGATIVE,
              session().exitPlanError));
    }
    blocks.add(
        TradingFormContentV1.row(
            32,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-cancel",
                    session().label("sxb.ui.command.cancel", "取消"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_CANCEL)),
                1f,
                80),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-apply",
                    session().label("sxb.ui.exit_plan.apply", "创建自动退出计划"),
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_APPLY)),
                1.4f,
                120)));
    return new TradingFormContentV1(blocks);
  }

  String exitPlanModeText(ExitPlanMode mode) {
    switch (mode) {
      case TAKE_PROFIT:
        return session().label("sxb.ui.exit_plan.mode.take_profit", "固定止盈");
      case STOP_LOSS:
        return session().label("sxb.ui.exit_plan.mode.stop_loss", "固定止损");
      case TRAILING_STOP:
        return session().label("sxb.ui.exit_plan.mode.trailing", "移动止损");
      default:
        throw new AssertionError("unreachable exit plan mode");
    }
  }

  /** 读取当前草稿对应的百分比档位；无有效正数草稿时返回最低档，仅供快捷按钮选中态使用。 */
  int currentExitPlanPercentBps() {
    try {
      return Math.max(
          100,
          Math.min(
              20_000,
              TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parsePercentBps(
                  session().exitPlanPercentDraft)));
    } catch (IllegalArgumentException failure) {
      return 100;
    }
  }

  String exitPlanQuantityText() {
    long quantity =
        session().runtimeSnapshot.isPresent()
            ? session()
                .sessionPresenterProjection(session().runtimeSnapshot.get())
                .exitPlanCloseQuantityUnits
            : 0L;
    return session().exitPlanQuantityPercentage
        + "% / "
        + quantity
        + " "
        + session().label("sxb.ui.position.shares", "股");
  }

  String exitPlanDescription() {
    if (session().exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT
        && session().exitPlanMode != ExitPlanMode.TRAILING_STOP) {
      String signedPercent =
          session().exitPlanMode == ExitPlanMode.TAKE_PROFIT
              ? "+" + session().exitPlanPercentDraft + "%"
              : "-" + session().exitPlanPercentDraft + "%";
      return String.format(
          Locale.ROOT,
          session().label("sxb.ui.exit_plan.percent_help", "保证金收益达到 %s（有效杠杆 %sx）时触发；预计触发价为 %s。"),
          signedPercent,
          BigDecimal.valueOf(
                  session().runtimeSnapshot.isPresent()
                      ? session()
                          .sessionPresenterProjection(session().runtimeSnapshot.get())
                          .selectedEffectiveLeverageScaled8
                      : 100_000_000L,
                  8)
              .setScale(2, RoundingMode.HALF_UP)
              .toPlainString(),
          session().exitPlanPriceDraft.isEmpty() ? "-" : session().exitPlanPriceDraft);
    }
    switch (session().exitPlanMode) {
      case TAKE_PROFIT:
        return session().label("sxb.ui.exit_plan.take_profit_help", "标记价达到触发价后，按所选比例提交受保护卖出。");
      case STOP_LOSS:
        return session().label("sxb.ui.exit_plan.stop_loss_help", "标记价跌到触发价后，按所选比例提交受保护卖出。");
      case TRAILING_STOP:
        return String.format(
            Locale.ROOT,
            session().label("sxb.ui.exit_plan.trailing_help", "激活价 %s；达到后跟踪有利价格，回撤 %s%% 触发卖出。"),
            session().exitPlanPriceDraft.isEmpty() ? "-" : session().exitPlanPriceDraft,
            session().exitPlanTrailingDistanceBps / 100d);
      default:
        throw new AssertionError("unreachable exit plan mode");
    }
  }

  TradingWorkstationHeaderViewV1.Content workstationHeaderContent(
      TradingWorkstationHeaderViewV1.Navigation navigation) {
    String[] clock = campaignClockLines();
    TradingWorkstationHeaderViewV1.Navigation resolvedNavigation =
        navigation != null ? navigation : workstationHeaderNavigation();
    return new TradingWorkstationHeaderViewV1.Content(
        clock[0],
        clock[1],
        workstationFundsMetrics(),
        workstationCloseLabel(),
        this::closeWorkstation,
        resolvedNavigation);
  }

  String workstationCloseLabel() {
    // 关闭槽固定为 108px 且内容左右各缩进，英文 "CLOSE [ESC]" 会触发省略号。
    // 快捷键说明不再塞进按钮文案，只保留完整可读的本地化 Close/关闭。
    return session()
        .localization
        .text(TerminalLocalization.KEY_CLOSE, "Close")
        .toUpperCase(Locale.ROOT);
  }

  /** 顶部资金栏固定为两行四项：净资产、现金余额、总负债、可用保证金。 */
  List<TradingWorkstationHeaderViewV1.FundsMetricV1> workstationFundsMetrics() {
    String netAssetsText = "-";
    String cashBalanceText = "-";
    String totalLiabilitiesText = "-";
    String availableMarginText = "-";
    Optional<CommittedSnapshotV1> displayed = session().displaySnapshot();
    if (displayed.isPresent()) {
      CommittedSnapshotV1 current = displayed.get();
      CashTradingAccountReadViewV1 account = current.account();
      SessionWorkstationContextV1 context = session().sessionWorkstationContext(current);
      if (context != null && context.hasNetAssets) {
        netAssetsText = session().money(context.netAssetsMinorUnits);
      }
      cashBalanceText = session().money(account.cashFree().minorUnits());
      if (current.riskResult().isPresent() && current.riskResult().get().snapshot().isPresent()) {
        StockRiskSnapshotV1 risk = current.riskResult().get().snapshot().get();
        try {
          long totalLiabilities =
              Math.addExact(
                  Math.addExact(risk.loan().minorUnits(), risk.debt().minorUnits()),
                  risk.payable().minorUnits());
          totalLiabilitiesText = session().money(totalLiabilities);
        } catch (ArithmeticException ignored) {
          totalLiabilitiesText = "-";
        }
        availableMarginText = session().money(risk.availableMargin().minorUnits());
      }
    }
    return Arrays.asList(
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.account.net_assets", "Net assets"), netAssetsText),
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.runtime.cash_balance", "Cash balance"), cashBalanceText),
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.runtime.total_liabilities", "Total liabilities"),
            totalLiabilitiesText),
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.runtime.available_margin", "Available margin"),
            availableMarginText));
  }

  /** 保留单行文本投影，供旧路径和无 retained 树场景复用同一资金口径。 */
  String workstationAccountLine() {
    List<TradingWorkstationHeaderViewV1.FundsMetricV1> metrics = workstationFundsMetrics();
    return metrics.get(0).label()
        + " "
        + metrics.get(0).value()
        + "   "
        + metrics.get(1).label()
        + " "
        + metrics.get(1).value();
  }

  /** 构造命令栏内嵌导航；工作区切换才重建，时钟和账户刷新只替换文本。 */
  TradingWorkstationHeaderViewV1.Navigation workstationHeaderNavigation() {
    List<WorkspaceId> visible = new ArrayList<WorkspaceId>();
    visible.add(WorkspaceId.INSTRUMENT);
    visible.add(WorkspaceId.MARKETS);
    visible.add(WorkspaceId.ORDERS);
    visible.add(WorkspaceId.ACCOUNT);
    visible.add(WorkspaceId.COMPANY_RESEARCH);
    List<TradingNavigationViewV1.Item> primaryItems =
        new ArrayList<TradingNavigationViewV1.Item>(visible.size());
    for (WorkspaceId workspace : visible) {
      primaryItems.add(
          new TradingNavigationViewV1.Item(
              workspace.id(),
              session().workspaceNavigationLabel(workspace),
              true,
              workspace == session().navigation.current(),
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX + workspace.id())));
    }
    // 旧的详情、诊断和暂停按钮退出生产命令栏；舷窗成为独立工作区入口，
    // 交易总监与指数在功能未实现前保持禁用占位，不伪造可点击动作。
    TradingNavigationViewV1.Item portholeItem =
        new TradingNavigationViewV1.Item(
            WorkspaceId.PORTHOLE.id(),
            session().workspaceNavigationLabel(WorkspaceId.PORTHOLE),
            true,
            session().navigation.current() == WorkspaceId.PORTHOLE,
            () ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX
                        + WorkspaceId.PORTHOLE.id()));
    TradingNavigationViewV1.Item tradeDirectorItem =
        new TradingNavigationViewV1.Item(
            "trade-director",
            session().label("sxb.ui.nav.trade_director", "Desk"),
            false,
            false,
            TradingTerminalWorkstationPresenterV1::disabledNavigationAction);
    TradingNavigationViewV1.Item indexItem =
        new TradingNavigationViewV1.Item(
            "index",
            session().label("sxb.ui.nav.index", "Indices"),
            false,
            false,
            TradingTerminalWorkstationPresenterV1::disabledNavigationAction);
    sectorBreadthTickerSnapshot = session().displaySnapshot().orElse(null);
    sectorBreadthTickerEntries =
        sectorBreadthTickerSnapshot == null
            ? Collections.<SectorBreadthTableViewV1.EntryV1>emptyList()
            : session().sectorBreadthTickerEntries(sectorBreadthTickerSnapshot);
    return new TradingWorkstationHeaderViewV1.Navigation(
        primaryItems, portholeItem, tradeDirectorItem, indexItem, sectorBreadthTickerEntries);
  }

  /**
   * 尚未启用的导航占位只保留不可点击状态，不绑定任何业务命令。
   *
   * <p>NavigationView 的项构造仍要求提供 Runnable；用命名方法表达“禁用占位”，比内联空 lambda 更便于数据链审计和源码契约检查。
   */
  private static void disabledNavigationAction() {
    return;
  }

  CompanyRailContentV1 buildCompanyRailContent(int viewHeight) {
    CompanyRailContentV1.SearchV1 search =
        new CompanyRailContentV1.SearchV1(
            "company-rail-search",
            session().companySearchState.query(),
            session()
                .productLabel(
                    "sxb.ui.company.search.placeholder",
                    "Search company, industry, or faction",
                    "搜索公司、行业或势力"),
            session().label("sxb.ui.company.search.apply", "FIND"),
            true,
            this::applyCompanyRailSearch,
            this::companyRailSearchChanged,
            this::companyRailSearchSubmitted,
            this::companyRailSearchCancelled);
    List<CompanyRailContentV1.ActionV1> filters = new ArrayList<CompanyRailContentV1.ActionV1>(3);
    filters.add(
        new CompanyRailContentV1.ActionV1(
            TradingTerminalSessionController.OPTION_COMPANY_FACTION_CYCLE,
            session().companyFactionFilterButtonText(),
            true,
            session().companyFactionFilterId != null,
            session().companyFactionFilterId == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_FACTION_CYCLE)));
    filters.add(
        new CompanyRailContentV1.ActionV1(
            TradingTerminalSessionController.OPTION_COMPANY_INDUSTRY_CYCLE,
            session().companyIndustryFilterButtonText(),
            true,
            session().companyIndustryFilterId != null,
            session().companyIndustryFilterId == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_INDUSTRY_CYCLE)));
    filters.add(
        new CompanyRailContentV1.ActionV1(
            TradingTerminalSessionController.OPTION_COMPANY_STATUS_CYCLE,
            session().companyStatusFilterButtonText(),
            true,
            session().companyStatusFilter != null,
            session().companyStatusFilter == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_STATUS_CYCLE)));
    List<CompanyRailContentV1.SelectionV1> selections =
        new ArrayList<CompanyRailContentV1.SelectionV1>(2);
    if (session().companyFactionFilterId != null) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "faction",
              session().productLabel("sxb.ui.company.filter.faction", "Faction", "势力"),
              session().factionDisplayName(session().companyFactionFilterId),
              CompanyRailContentV1.ToneV1.ACCENT));
    }
    if (session().companyIndustryFilterId != null) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "industry",
              session().productLabel("sxb.ui.company.filter.industry", "Industry", "行业"),
              session().sectorDisplayName(session().companyIndustryFilterId),
              CompanyRailContentV1.ToneV1.ACCENT));
    }
    int selectionCount = selections.size();
    boolean filtersActive = session().companyFiltersActive();
    CompanyRailContentV1.ActionV1 clearAction =
        filtersActive
            ? new CompanyRailContentV1.ActionV1(
                "company-clear-filters",
                session().label("sxb.ui.market.filter.clear", "CLEAR"),
                true,
                false,
                CompanyRailContentV1.ToneV1.INFO,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_CLEAR_FILTERS))
            : null;
    String title = session().label("sxb.ui.company.list_title", "COMPANIES");
    String nameHeader = session().label("sxb.ui.workstation.name", "NAME");
    String statusHeader = session().label("sxb.ui.company.lifecycle_status", "STATUS");
    String emptyMessage =
        filtersActive
            ? session()
                    .label(
                        "sxb.ui.company.filter.empty",
                        "No companies match the current search and filters.")
                + " ["
                + session().companyFilterSummary()
                + "]"
            : session().label("sxb.ui.company.list_empty", "No listed companies are available.");
    Optional<CommittedSnapshotV1> displayed = session().displaySnapshot();
    if (!displayed.isPresent()) {
      return TradingWorkstationProductionSceneV1.buildCompanyRail(
          title,
          "0",
          nameHeader,
          statusHeader,
          search,
          filters,
          selections,
          clearAction,
          null,
          Collections.<CompanyRailContentV1.RowV1>emptyList(),
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."));
    }
    CommittedSnapshotV1 current = displayed.get();
    session().ensureSelectedMarket(current);
    List<String> allKeys = session().companySelectionKeys(current);
    if (allKeys.isEmpty()) {
      return TradingWorkstationProductionSceneV1.buildCompanyRail(
          title,
          "0",
          nameHeader,
          statusHeader,
          search,
          filters,
          selections,
          clearAction,
          null,
          Collections.<CompanyRailContentV1.RowV1>emptyList(),
          emptyMessage);
    }
    String activeKey =
        session().selectedCatalogCompanyId == null
            ? session().selectedInstrumentId == null
                ? ""
                : TradingTerminalSessionController.companyInstrumentSelectionKey(
                    session().selectedInstrumentId)
            : TradingTerminalSessionController.companyCatalogSelectionKey(
                session().selectedCatalogCompanyId);
    if (!allKeys.contains(activeKey)) {
      session().selectCompanyListKey(allKeys.get(0));
    }
    int rowCapacity = CompanyRailViewV1.rowCapacity(viewHeight, filtersActive, selectionCount);
    int maxFirstRow = Math.max(0, allKeys.size() - rowCapacity);
    int firstRow = Math.max(0, Math.min(session().companyListScrollRow, maxFirstRow));
    session().companyListScrollRow = firstRow;
    List<String> visibleKeys =
        new ArrayList<String>(
            TradingListWindowV1.window(allKeys, firstRow, Math.max(1, rowCapacity)));
    RailScrollV1 scroll =
        allKeys.size() > rowCapacity
            ? new RailScrollV1(
                firstRow, visibleKeys.size(), allKeys.size(), this::scrollCompanyListRows)
            : null;
    List<CompanyRailContentV1.RowV1> rows =
        new ArrayList<CompanyRailContentV1.RowV1>(visibleKeys.size());
    for (String selectionKey : visibleKeys) {
      String name = companySelectionDisplayName(selectionKey);
      String status = session().companySelectionStatusText(selectionKey);
      if (name.isEmpty() || status.isEmpty()) {
        continue;
      }
      rows.add(
          new CompanyRailContentV1.RowV1(
              selectionKey,
              name,
              status,
              companySelectionStatusTone(selectionKey),
              TradingTerminalSessionController.companySelectionIsActive(
                  selectionKey, session().selectedInstrumentId, session().selectedCatalogCompanyId),
              companySelectionNameColor(selectionKey),
              companySelectionActivation(selectionKey)));
    }
    return TradingWorkstationProductionSceneV1.buildCompanyRail(
        title,
        Integer.toString(allKeys.size()),
        nameHeader,
        statusHeader,
        search,
        filters,
        selections,
        clearAction,
        scroll,
        rows,
        emptyMessage);
  }

  String companySelectionDisplayName(String key) {
    if (key.startsWith("instrument:")) {
      return session().instrumentDisplayName(key.substring("instrument:".length()));
    }
    String companyId = key.substring("catalog:".length());
    return session()
        .companyCatalog
        .findByCompanyId(companyId)
        .map(
            entry ->
                session()
                    .catalogCompanyDisplayName(entry, session().localization.requestedLocale()))
        .orElse("");
  }

  int companySelectionNameColor(String key) {
    if (key.startsWith("instrument:")) {
      return session().companyNameColor(key.substring("instrument:".length()));
    }
    String companyId = key.substring("catalog:".length());
    return session()
        .companyCatalog
        .findByCompanyId(companyId)
        .map(session()::catalogCompanyNameColor)
        .orElse(session().companyNameColorForFaction(""));
  }

  Runnable companySelectionActivation(String key) {
    if (key.startsWith("instrument:")) {
      String instrumentId = key.substring("instrument:".length());
      return () ->
          buttonPressed(
              TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId);
    }
    String companyId = key.substring("catalog:".length());
    return () ->
        buttonPressed(
            TradingTerminalSessionController.OPTION_SELECT_CATALOG_COMPANY_PREFIX + companyId);
  }

  CompanyRailContentV1.ToneV1 companySelectionStatusTone(String key) {
    if (key.startsWith("instrument:")) {
      CompanyLifecycleStateV1 state =
          session().companyForInstrumentPresentation(key.substring("instrument:".length()));
      if (state == null) {
        return CompanyRailContentV1.ToneV1.MUTED;
      }
      switch (state.instrumentLifecycle()) {
        case ACTIVE:
          // 与状态文本保持一致：仅真正挂牌的活跃公司使用成功色，观察期/缺失阻断使用静默色。
          return state.listed()
              ? CompanyRailContentV1.ToneV1.SUCCESS
              : CompanyRailContentV1.ToneV1.MUTED;
        case SUSPENDED:
          return CompanyRailContentV1.ToneV1.WARNING;
        case DELIST_PENDING:
          return CompanyRailContentV1.ToneV1.CRITICAL;
        case SETTLED:
        default:
          return CompanyRailContentV1.ToneV1.MUTED;
      }
    }
    String companyId = key.substring("catalog:".length());
    Optional<CompanyCatalogEntryV1> entry = session().companyCatalog.findByCompanyId(companyId);
    if (!entry.isPresent()) {
      return CompanyRailContentV1.ToneV1.MUTED;
    }
    String runtimeState = entry.get().runtimeState().toUpperCase(Locale.ROOT);
    if ("ELIGIBLE_UNLISTED".equals(runtimeState)) {
      return CompanyRailContentV1.ToneV1.INFO;
    }
    if ("LISTING_REVIEW".equals(runtimeState)
        || "LISTING_APPROVED".equals(runtimeState)
        || "PENDING_LISTING".equals(runtimeState)) {
      return CompanyRailContentV1.ToneV1.ACCENT;
    }
    return CompanyRailContentV1.ToneV1.MUTED;
  }

  /** 公司行在快照 tick 变化时原地更新名称与生命周期状态，不重建搜索框。 */
  boolean updateWorkstationCompanyRows() {
    if (session().navigation.current() != WorkspaceId.COMPANY_RESEARCH
        || companyRailUiRoot == null
        || companyRailView == null
        || workstationLayout == null) {
      return false;
    }
    int viewHeight = Math.max(1, Math.round(workstationLayout.marketWatch().height()));
    if (!companyRailView.updateContent(buildCompanyRailContent(viewHeight))) {
      return false;
    }
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
    return true;
  }

  /** 从当前权威展示快照生成完整轨道内容；所有动作仍走既有工作台命令入口。 */
  MarketRailContentV1 buildMarketRailContent() {
    List<MarketRailContentV1.ActionV1> tabs = new ArrayList<MarketRailContentV1.ActionV1>();
    for (AssetFilter filter : AssetFilter.values()) {
      if (!isStockRailAssetFilter(filter)) {
        continue;
      }
      String optionId = TradingTerminalSessionController.OPTION_ASSET_FILTER_PREFIX + filter.name();
      tabs.add(
          marketRailAction(
              optionId, session().assetFilterText(filter), session().assetFilter == filter));
    }
    boolean controlsVisible = session().navigation.current() != WorkspaceId.MARKETS;
    List<MarketRailContentV1.ActionV1> controls = new ArrayList<MarketRailContentV1.ActionV1>();
    if (controlsVisible) {
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_SORT_CHANGE,
              session().marketSortText(MarketSort.CHANGE),
              session().marketSort == MarketSort.CHANGE));
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_SORT_MARKET_CAP,
              session().marketSortText(MarketSort.MARKET_CAP),
              session().marketSort == MarketSort.MARKET_CAP));
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_GROUP_FACTION,
              session().productLabel("sxb.ui.market.filter.faction", "Faction", "势力"),
              session().marketGroupByFaction));
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_PERIOD_CYCLE,
              session().marketPerformancePeriodText(session().marketPerformancePeriod) + " >",
              true));
    }
    String title = session().label("sxb.ui.workstation.market_watch", "MARKET WATCH");
    String nameHeader = session().label("sxb.ui.workstation.name", "NAME");
    String priceHeader = session().label("sxb.ui.workstation.last", "LAST");
    String changeHeader = session().marketPerformancePeriodText(session().marketPerformancePeriod);
    String emptyMessage = session().assetFilterEmptyText();
    Optional<CommittedSnapshotV1> displayed = session().displaySnapshot();
    if (!displayed.isPresent()) {
      return TradingWorkstationProductionSceneV1.buildMarketRail(
          title,
          "0",
          nameHeader,
          priceHeader,
          changeHeader,
          tabs,
          controls,
          null,
          Collections.<MarketRailContentV1.RowV1>emptyList(),
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."));
    }
    CommittedSnapshotV1 current = displayed.get();
    session().ensureSelectedMarket(current);
    List<String> allIds = session().marketIdsForWatchlist(current);
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    int rowCapacity = Math.max(1, MarketRailViewV1.rowCapacity(viewHeight, controlsVisible));
    int maxFirstRow = Math.max(0, allIds.size() - rowCapacity);
    int firstRow = Math.max(0, Math.min(session().marketScrollRow, maxFirstRow));
    session().marketScrollRow = firstRow;
    List<String> visibleIds =
        new ArrayList<String>(
            TradingListWindowV1.window(allIds, firstRow, Math.max(1, rowCapacity)));
    RailScrollV1 scroll =
        allIds.size() > rowCapacity
            ? new RailScrollV1(
                firstRow, visibleIds.size(), allIds.size(), this::scrollMarketListRows)
            : null;
    List<MarketRailContentV1.RowV1> rows =
        new ArrayList<MarketRailContentV1.RowV1>(visibleIds.size());
    for (String instrumentId : visibleIds) {
      FillStagedCommitMarketStateV1 market = current.markets().get(instrumentId);
      if (market == null) {
        continue;
      }
      String changeText = session().marketWatchChangeText(current, instrumentId, market);
      if (changeText == null || changeText.isEmpty()) {
        changeText = "-";
      }
      boolean selected = instrumentId.equals(session().selectedInstrumentId);
      MarketRailContentV1.ToneV1 tone = marketRailTone(current, instrumentId, market);
      rows.add(
          new MarketRailContentV1.RowV1(
              instrumentId,
              session().instrumentDisplayName(instrumentId),
              TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
              marketRailMetaText(instrumentId),
              changeText,
              tone,
              session().productLabel("sxb.ui.asset.stock", "Stock", "股票"),
              MarketRailContentV1.ToneV1.ACCENT,
              selected,
              session().watchlistInstrumentIds.contains(instrumentId),
              session().companyNameColor(instrumentId),
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId),
              () -> session().toggleWatchlistInstrument(instrumentId)));
    }
    return TradingWorkstationProductionSceneV1.buildMarketRail(
        title,
        Integer.toString(allIds.size()),
        nameHeader,
        priceHeader,
        changeHeader,
        tabs,
        controls,
        scroll,
        rows,
        emptyMessage);
  }

  MarketRailContentV1.ActionV1 marketRailAction(String optionId, String text, boolean selected) {
    return new MarketRailContentV1.ActionV1(
        optionId,
        text,
        true,
        selected,
        selected ? MarketRailContentV1.ToneV1.ACCENT : MarketRailContentV1.ToneV1.MUTED,
        () -> buttonPressed(optionId));
  }

  MarketRailContentV1.ToneV1 marketRailTone(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = session().marketReturnSummary(snapshot, instrumentId, market);
    if (!summary.available()) {
      return MarketRailContentV1.ToneV1.TEXT;
    }
    long change = summary.changePpm();
    if (change > 0L) {
      return MarketRailContentV1.ToneV1.POSITIVE;
    }
    if (change < 0L) {
      return MarketRailContentV1.ToneV1.NEGATIVE;
    }
    return MarketRailContentV1.ToneV1.TEXT;
  }

  /** 轨道副行只显示可读势力名与目录短代码；缺少目录时省略，不暴露内部身份。 */
  String marketRailMetaText(String instrumentId) {
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    String factionId = company.identity().factionId();
    String faction = session().factionDisplayName(factionId);
    if (faction == null || faction.trim().isEmpty() || faction.trim().equals(factionId)) {
      faction = "";
    }
    String ticker = "";
    Optional<CompanyCatalogEntryV1> entry =
        session().companyCatalog.findByCompanyId(company.identity().companyId());
    if (!entry.isPresent()) {
      String categoryId = CompanyCategoryResolverV1.resolve(company.identity().normalizedSector());
      entry = session().companyCatalog.findByFactionCategory(factionId, categoryId);
    }
    if (entry.isPresent()) {
      ticker = entry.get().ticker();
    }
    if (!faction.isEmpty() && !ticker.isEmpty()) {
      return faction + " · " + ticker;
    }
    return !faction.isEmpty() ? faction : ticker;
  }

  boolean isStockRailAssetFilter(AssetFilter filter) {
    return session().isAssetFilterVisible(filter)
        && (filter == AssetFilter.WATCHLIST
            || filter == AssetFilter.STOCKS
            || filter == AssetFilter.POSITIONS);
  }

  ReadOnlyDataContentV1 marketInspectorContent(CommittedSnapshotV1 current) {
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(current);
    if (!selected.isPresent()) {
      return readOnlyUnavailableContent(
          session().label("sxb.ui.order.no_market", "No committed market is available."));
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    String companyName = session().instrumentDisplayName(instrumentId);
    int companyNameColor = session().companyNameColor(instrumentId);
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(current);
    ViewV1 sessionReturn = session().currentSessionReturnSummary(current, instrumentId, market);
    ViewV1 period = session().marketReturnSummary(current, instrumentId, market);
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.market.inspector.title", "市场信息")));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.FOCUS,
            companyName,
            companyNameColor));
    blocks.add(
        ReadOnlyDataContentV1.highlightedText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().instrumentBusinessTitle(instrumentId),
            companyName,
            companyNameColor));
    ReadOnlyDataContentV1.ToneV1 sessionTone =
        session().marketReturnContentTone(current, instrumentId, true);
    ReadOnlyDataContentV1.ToneV1 periodTone =
        session().marketReturnContentTone(current, instrumentId, false);
    // 顶部行情条只读当前 committed mark 与两个既定收益口径；切换周期时只替换指标值，
    // 不在这里重新计算业务收益或修改所选公司。
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            session().label("sxb.ui.market.inspector.snapshot", "行情快照"),
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.column.last_price", "最新价"),
                    TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
                    sessionTone),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.market.today_change", "今日"),
                    session().marketReturnText(sessionReturn),
                    sessionTone),
                new ReadOnlyDataContentV1.MetricV1(
                    session().marketPerformancePeriodText(session().marketPerformancePeriod),
                    session().marketReturnText(period),
                    periodTone))));
    String spreadText =
        presenter.hasSelectedSpreadRaw
            ? TradingTerminalSessionController.priceDeltaText(presenter.selectedSpreadRaw)
            : "-";
    // 报价区使用固定三列表格，价差缺失时显式显示破折号，禁止用买价/卖价临时推算并冒充权威价差。
    blocks.add(
        ReadOnlyDataContentV1.table(
            session().label("sxb.ui.market.inspector.quote_book", "报价"),
            Arrays.asList(
                new ReadOnlyDataContentV1.ColumnV1(
                    session().label("sxb.ui.market.bid", "买价"), 1f, 54, UiTextAlignment.RIGHT),
                new ReadOnlyDataContentV1.ColumnV1(
                    session().label("sxb.ui.market.ask", "卖价"), 1f, 54, UiTextAlignment.RIGHT),
                new ReadOnlyDataContentV1.ColumnV1(
                    session().label("sxb.ui.market.spread", "价差"), 1f, 54, UiTextAlignment.RIGHT)),
            Collections.singletonList(
                new ReadOnlyDataContentV1.RowV1(
                    "market-quote",
                    Arrays.asList(
                        TradingTerminalSessionController.priceText(market.snapshot().bid()),
                        TradingTerminalSessionController.priceText(market.snapshot().ask()),
                        spreadText),
                    ReadOnlyDataContentV1.ToneV1.TEXT)),
            "",
            null));
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    List<ReadOnlyDataContentV1.RowV1> profileRows = new ArrayList<ReadOnlyDataContentV1.RowV1>();
    if (company != null) {
      profileRows.add(
          new ReadOnlyDataContentV1.RowV1(
              "market-company-cap",
              Arrays.asList(
                  session().label("sxb.ui.company.market_cap", "市值"),
                  session().companyMarketCapText(instrumentId, market)),
              ReadOnlyDataContentV1.ToneV1.TEXT));
      profileRows.add(
          new ReadOnlyDataContentV1.RowV1(
              "market-company-coverage",
              Arrays.asList(
                  session().label("sxb.ui.company.covered_markets", "覆盖市场"),
                  Integer.toString(company.coveredMarketIds().size())),
              ReadOnlyDataContentV1.ToneV1.TEXT));
      profileRows.add(
          new ReadOnlyDataContentV1.RowV1(
              "market-company-observed",
              Arrays.asList(
                  session().label("sxb.ui.company.last_observation", "最近观察"),
                  company.lastValidObservationGameDay() < 0L
                      ? session().label("sxb.ui.company.not_available", "暂无")
                      : StarsectorCampaignTime.gameDate(company.lastValidObservationGameDay())),
              ReadOnlyDataContentV1.ToneV1.MUTED));
    }
    PositionAggregateV1 position = presenter.positionAggregatesById.get(instrumentId);
    String unitsText =
        position == null ? "0" : position.overflow ? "-" : Long.toString(position.signedUnits);
    int activeOrders = presenter.selectedActiveOrderCount;
    // 公司与持仓表把生命周期投影、当前持仓和活动委托放在同一数据源顺序中；
    // 即使公司画像缺失，持仓/订单/市场状态行仍保留，避免检查器无解释地整块消失。
    profileRows.add(
        new ReadOnlyDataContentV1.RowV1(
            "market-position",
            Arrays.asList(session().label("sxb.ui.company.position_units", "当前持仓"), unitsText),
            ReadOnlyDataContentV1.ToneV1.TEXT));
    profileRows.add(
        new ReadOnlyDataContentV1.RowV1(
            "market-orders",
            Arrays.asList(
                session().label("sxb.ui.company.active_orders", "活动委托"),
                Integer.toString(activeOrders)),
            ReadOnlyDataContentV1.ToneV1.TEXT));
    profileRows.add(
        new ReadOnlyDataContentV1.RowV1(
            "market-status",
            Arrays.asList(
                session().label("sxb.ui.company.market_status", "市场状态"),
                session().instrumentStatusText(market.instrumentStatus())),
            ReadOnlyDataContentV1.ToneV1.INFO));
    blocks.add(
        ReadOnlyDataContentV1.table(
            session().label("sxb.ui.market.inspector.profile", "公司与持仓"),
            Arrays.asList(
                new ReadOnlyDataContentV1.ColumnV1(
                    session().label("sxb.ui.market.inspector.metric", "项目"),
                    0.52f,
                    92,
                    UiTextAlignment.LEFT),
                new ReadOnlyDataContentV1.ColumnV1(
                    session().label("sxb.ui.market.inspector.value", "数据"),
                    0.48f,
                    92,
                    UiTextAlignment.RIGHT)),
            profileRows,
            "",
            null));
    List<ReadOnlyDataContentV1.ActionV1> actions = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-enter-trade",
            session().label("sxb.ui.market.enter_trade", "进入交易"),
            true,
            false,
            () ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId)));
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-watchlist",
            session().watchlistInstrumentIds.contains(instrumentId)
                ? session().label("sxb.ui.watchlist.remove", "移除自选")
                : session().label("sxb.ui.watchlist.add", "加入自选"),
            true,
            false,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE)));
    blocks.add(ReadOnlyDataContentV1.actionList("", actions));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  MarketScreenerContentV1 marketScreenerContent(
      CommittedSnapshotV1 snapshot, int viewWidth, int viewHeight) {
    List<String> universe = session().sortedMarketIdsForActiveFilter(snapshot);
    List<String> screened = session().marketScreenerFilteredIds(snapshot, universe);
    SessionMarketProjectionV1 projection = session().sessionMarketProjection(snapshot);
    List<TradingRuntimeSessionV1.SectorAggregateV1> rawSectorAggregates =
        projection == null
            ? Collections.<TradingRuntimeSessionV1.SectorAggregateV1>emptyList()
            : projection.sectorAggregates;
    List<MarketSectorAggregate> sectorAggregates =
        new ArrayList<MarketSectorAggregate>(rawSectorAggregates.size());
    for (TradingRuntimeSessionV1.SectorAggregateV1 value : rawSectorAggregates) {
      sectorAggregates.add(session().new MarketSectorAggregate(value));
    }
    MarketBreadthViewV1 screenerBreadth =
        projection == null || projection.screenerBreadth == null
            ? new MarketBreadthViewV1()
            : projection.screenerBreadth;
    int advancing = screenerBreadth.advancing;
    int declining = screenerBreadth.declining;
    int unchanged = screenerBreadth.unchanged;
    int pending = screenerBreadth.pending;
    int failed = screenerBreadth.failed;
    StringBuilder lead = new StringBuilder();
    lead.append(screened.size())
        .append(" ")
        .append(session().label("sxb.ui.runtime.markets", "上市公司"));
    if (session().marketSectorFilter != null) {
      lead.append("   ")
          .append(session().label("sxb.ui.market.sector_filter", "行业筛选"))
          .append(": ")
          .append(session().marketSectorDisplayName(session().marketSectorFilter));
    }
    lead.append("   ")
        .append(session().label("sxb.ui.market.advancing", "上涨"))
        .append(" ")
        .append(advancing)
        .append("   ")
        .append(session().label("sxb.ui.market.declining", "下跌"))
        .append(" ")
        .append(declining)
        .append("   ")
        .append(session().label("sxb.ui.market.unchanged", "平盘"))
        .append(" ")
        .append(unchanged)
        .append("   ")
        .append(session().label("sxb.ui.market.pending_history", "待历史"))
        .append(" ")
        .append(pending);
    if (failed > 0) {
      lead.append("   ")
          .append(session().label("sxb.ui.market.history_failed", "读取失败"))
          .append(" ")
          .append(failed);
    }
    StringBuilder detail = new StringBuilder();
    detail
        .append(session().label("sxb.ui.market.period_summary", "观察周期"))
        .append(" ")
        .append(session().marketPerformancePeriodText(session().marketPerformancePeriod))
        .append("   ")
        .append(session().label("sxb.ui.market.sector_breadth", "板块表现"));
    int breadthParts = 0;
    for (MarketSectorAggregate aggregate : sectorAggregates) {
      if (!aggregate.hasChange()) {
        continue;
      }
      detail
          .append(breadthParts == 0 ? "  " : "   ")
          .append(aggregate.name)
          .append(" ")
          .append(aggregate.returnText());
      breadthParts++;
      if (breadthParts >= 6) {
        break;
      }
    }
    if (breadthParts == 0) {
      detail
          .append("  ")
          .append(session().label("sxb.ui.market.sector_history_pending", "板块历史仍在积累"));
    }
    List<MarketScreenerContentV1.ActionV1> toolbar =
        new ArrayList<MarketScreenerContentV1.ActionV1>();
    if (session().marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP) {
      toolbar.add(
          new MarketScreenerContentV1.ActionV1(
              "market-heat-scope-industry",
              session().productLabel("sxb.ui.market.heatmap.scope.industry", "Sectors", "行业"),
              true,
              session().marketHeatmapScope == MarketHeatmapScope.INDUSTRY,
              () ->
                  buttonPressed(TradingTerminalSessionController.OPTION_MARKET_HEATMAP_INDUSTRY)));
      toolbar.add(
          new MarketScreenerContentV1.ActionV1(
              "market-heat-scope-company",
              session().productLabel("sxb.ui.market.heatmap.scope.company", "Companies", "公司"),
              true,
              session().marketHeatmapScope == MarketHeatmapScope.COMPANY,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_HEATMAP_COMPANY)));
    }
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-sort-change",
            session().marketSortText(MarketSort.CHANGE),
            true,
            session().marketSort == MarketSort.CHANGE,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SORT_CHANGE)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-sort-cap",
            session().marketSortText(MarketSort.MARKET_CAP),
            true,
            session().marketSort == MarketSort.MARKET_CAP,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SORT_MARKET_CAP)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-group-faction",
            session().productLabel("sxb.ui.market.filter.faction", "Faction", "势力"),
            true,
            session().marketGroupByFaction,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_GROUP_FACTION)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-period",
            session().marketPerformancePeriodText(session().marketPerformancePeriod) + " >",
            true,
            false,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_PERIOD_CYCLE)));
    if (session().marketSectorFilter != null) {
      toolbar.add(
          new MarketScreenerContentV1.ActionV1(
              "market-clear-sector",
              session().label("sxb.ui.market.clear_sector", "清除行业")
                  + " · "
                  + session().marketSectorDisplayName(session().marketSectorFilter),
              true,
              false,
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_MARKET_SCREENER_CLEAR_SECTOR)));
    }
    boolean companyHeatmap =
        session().marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
            && session().marketHeatmapScope == MarketHeatmapScope.COMPANY;
    List<MarketScreenerContentV1.ColumnV1> columns =
        session().marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST || companyHeatmap
            ? marketScreenerListColumns()
            : marketSectorRankingColumns();
    List<MarketScreenerContentV1.RowV1> rows;
    List<MarketScreenerContentV1.HeatmapTileV1> tiles = Collections.emptyList();
    MarketScreenerContentV1.PagerV1 pager = null;
    String listTitle =
        session().label("sxb.ui.market.list_title", "行情列表")
            + " · "
            + session().marketPerformancePeriodText(session().marketPerformancePeriod);
    String heatmapTitle =
        (companyHeatmap
                ? session().label("sxb.ui.market.company_heatmap_title", "公司热力图")
                : session().label("sxb.ui.market.heatmap_title", "行业热力图"))
            + " · "
            + session().marketPerformancePeriodText(session().marketPerformancePeriod);
    if (session().marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST) {
      int pageSize = MarketScreenerViewV1.listPageCapacity(viewHeight);
      int pageCount =
          Math.max(1, (screened.size() + Math.max(1, pageSize) - 1) / Math.max(1, pageSize));
      session().marketScreenerPage =
          Math.max(0, Math.min(session().marketScreenerPage, pageCount - 1));
      List<String> pageIds =
          new ArrayList<String>(
              TradingListWindowV1.page(
                  screened, session().marketScreenerPage, Math.max(1, pageSize)));
      rows = session().marketScreenerRows(snapshot, pageIds);
      if (pageCount > 1) {
        pager =
            new MarketScreenerContentV1.PagerV1(
                session().label("sxb.ui.market.page", "页")
                    + " "
                    + (session().marketScreenerPage + 1)
                    + "/"
                    + pageCount,
                "<",
                ">",
                session().marketScreenerPage > 0,
                session().marketScreenerPage + 1 < pageCount,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_PREVIOUS),
                () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_NEXT));
      }
    } else if (companyHeatmap) {
      // 公司热力图一次投影全部筛选结果；高度随公司数量增长，由外层 ScrollView 统一上下滚动。
      // 不再按页截断色块，也不以最小面积抬高小公司权重；下方排行同样保留完整集合并跟随滚动。
      tiles = session().marketCompanyHeatTiles(snapshot, screened);
      rows = session().marketScreenerRows(snapshot, screened);
    } else {
      // 行业数量天然有限，仍与公司模式共享“全量单页 + 外层滚动”的数据流。
      tiles =
          session()
              .marketSectorHeatTiles(
                  sectorAggregates, session().marketSectorHeatWeights(snapshot, screened));
      rows = session().marketSectorRankingRows(sectorAggregates);
    }
    String emptyMessage =
        screened.isEmpty()
            ? session().assetFilterEmptyText()
            : session().label("sxb.ui.market.sector_empty", "当前行业筛选没有可比较的公司。");
    boolean sectorHeatmap =
        session().marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP && !companyHeatmap;
    String selectedRowId =
        sectorHeatmap
            ? (session().marketSectorFilter == null ? "" : "sector:" + session().marketSectorFilter)
            : (session().selectedInstrumentId == null ? "" : session().selectedInstrumentId);
    Table.SelectionListener rowListener =
        sectorHeatmap
            ? (row, index) ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_MARKET_SCREENER_SECTOR_PREFIX
                        + row.rowId().substring("sector:".length()))
            : (row, index) ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_MARKET_SCREENER_SELECT_PREFIX
                        + row.rowId());
    MarketScreenerContentV1.HeatmapListener heatmapListener =
        sectorHeatmap
            ? sectorId ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_MARKET_SCREENER_SECTOR_PREFIX
                        + sectorId)
            : instrumentId ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_MARKET_SCREENER_SELECT_PREFIX
                        + instrumentId);
    String rankingTitle =
        companyHeatmap
            ? session().label("sxb.ui.market.company_ranking", "公司排行")
            : session().label("sxb.ui.market.sector_ranking", "板块排行");
    return MarketScreenerContentV1.builder(
            session().label("sxb.ui.market.view.list", "列表"),
            session().label("sxb.ui.market.view.heatmap", "板块热度"))
        .selectedView(session().marketScreenerMode, this::selectMarketScreenerView)
        .toolbar(toolbar)
        .summary(lead.toString(), detail.toString())
        .list(
            session().marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? rankingTitle
                : listTitle,
            columns,
            rows,
            selectedRowId,
            rowListener)
        .heatmap(heatmapTitle, tiles, heatmapListener)
        .pager(pager)
        .emptyMessage(emptyMessage)
        .footnote("")
        .build();
  }

  MarketScreenerContentV1 unavailableMarketScreenerContent() {
    return MarketScreenerContentV1.builder(
            session().label("sxb.ui.market.view.list", "列表"),
            session().label("sxb.ui.market.view.heatmap", "板块热度"))
        .selectedView(session().marketScreenerMode, this::selectMarketScreenerView)
        .summary(
            session()
                .label(
                    "sxb.ui.runtime.unavailable",
                    "The trading service is temporarily unavailable."),
            "")
        .list(
            session().label("sxb.ui.market.list_title", "行情列表"),
            session().marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST
                ? marketScreenerListColumns()
                : marketSectorRankingColumns(),
            Collections.emptyList(),
            "",
            null)
        .heatmap(
            session().label("sxb.ui.market.heatmap_title", "板块热度"), Collections.emptyList(), null)
        .emptyMessage(
            session()
                .label(
                    "sxb.ui.runtime.unavailable",
                    "The trading service is temporarily unavailable."))
        .build();
  }

  List<MarketScreenerContentV1.ColumnV1> marketScreenerListColumns() {
    return Arrays.asList(
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.company", "公司"),
            0.30f,
            150,
            UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.sector", "行业"), 0.14f, 84, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.last", "最新价"), 0.11f, 68, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.period", "周期涨跌"),
            0.14f,
            86,
            UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.size", "资产规模"), 0.14f, 90, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.status", "状态"),
            0.17f,
            100,
            UiTextAlignment.LEFT));
  }

  List<MarketScreenerContentV1.ColumnV1> marketSectorRankingColumns() {
    return Arrays.asList(
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.sector", "行业"), 0.26f, 120, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.period", "周期涨跌"),
            0.16f,
            86,
            UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.breadth", "涨 / 跌 / 平"),
            0.22f,
            110,
            UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session().label("sxb.ui.market.column.leader", "领涨公司"),
            0.36f,
            190,
            UiTextAlignment.LEFT));
  }

  ContextHeaderContentV1 stockContextHeaderContent() {
    WorkspaceId workspace = session().navigation.current();
    CommittedSnapshotV1 current = session().displaySnapshot().orElse(null);
    if (current == null) {
      CompanyCatalogMigrationUiPort.PreviewV1 migrationPreview =
          session().companyCatalogMigrationPreview;
      if (migrationPreview != null
          && (migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
              || migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED)) {
        return applyContextHeaderFeedback(
            ContextHeaderContentV1.builder()
                .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
                .trailing(
                    companyCatalogMigrationPreviewHeadline(migrationPreview),
                    "",
                    companyCatalogMigrationHeaderTone(migrationPreview))
                .detail(
                    companyCatalogMigrationPreviewDetail(migrationPreview),
                    companyCatalogMigrationHeaderTone(migrationPreview))
                .action(
                    new ContextHeaderContentV1.ActionV1(
                        TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REVIEW,
                        companyCatalogMigrationActionLabel(),
                        true,
                        false,
                        companyCatalogMigrationHeaderTone(migrationPreview),
                        () ->
                            buttonPressed(
                                TradingTerminalSessionController
                                    .OPTION_COMPANY_MIGRATION_REVIEW))));
      }
      return applyContextHeaderFeedback(
          ContextHeaderContentV1.builder()
              .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
              .detail(
                  session()
                      .label(
                          "sxb.ui.runtime.unavailable",
                          "The trading service is temporarily unavailable."),
                  ContextHeaderContentV1.ToneV1.MUTED));
    }
    switch (workspace) {
      case INSTRUMENT:
        return applyContextHeaderFeedback(instrumentContextHeaderContent(current));
      case MARKETS:
        return applyContextHeaderFeedback(marketContextHeaderContent(current));
      case ORDERS:
        return applyContextHeaderFeedback(ordersContextHeaderContent(current));
      case ACCOUNT:
        return applyContextHeaderFeedback(accountContextHeaderContent(current));
      case COMPANY_RESEARCH:
        return applyContextHeaderFeedback(companyContextHeaderContent(current));
      case PORTHOLE:
        return applyContextHeaderFeedback(portholeContextHeaderContent(current));
      case DIAGNOSTICS:
        return applyContextHeaderFeedback(diagnosticsContextHeaderContent(current));
      default:
        return applyContextHeaderFeedback(
            ContextHeaderContentV1.builder()
                .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
                .detail(
                    session()
                        .label(
                            "sxb.ui.runtime.unavailable",
                            "The trading service is temporarily unavailable."),
                    ContextHeaderContentV1.ToneV1.MUTED));
    }
  }

  CompanyCatalogMigrationUiPort.PreviewV1 effectiveCompanyCatalogMigrationPreview() {
    return session().companyCatalogMigrationPreview == null
        ? TradingTerminalSessionController.unavailableCompanyCatalogMigrationPreviewView()
        : session().companyCatalogMigrationPreview;
  }

  ContextHeaderContentV1.ToneV1 companyCatalogMigrationHeaderTone(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return ContextHeaderContentV1.ToneV1.ACCENT;
      case BLOCKED:
        return ContextHeaderContentV1.ToneV1.WARNING;
      case UNAVAILABLE:
        return ContextHeaderContentV1.ToneV1.WARNING;
      case NONE:
      default:
        return ContextHeaderContentV1.ToneV1.INFO;
    }
  }

  String companyCatalogMigrationActionLabel() {
    CompanyCatalogMigrationUiPort.PreviewV1 preview = effectiveCompanyCatalogMigrationPreview();
    switch (preview.state()) {
      case READY:
        return session().label("sxb.ui.company_migration.action_confirm", "复核并确认");
      case BLOCKED:
        return session().label("sxb.ui.company_migration.action_blocked", "查看迁移阻断");
      case UNAVAILABLE:
        return session().label("sxb.ui.company_migration.action_retry", "重试迁移检查");
      case NONE:
      default:
        return session().label("sxb.ui.company_migration.action_review", "公司身份迁移");
    }
  }

  ContextHeaderContentV1 applyContextHeaderFeedback(ContextHeaderContentV1.BuilderV1 builder) {
    if (session().feedback != null && !session().feedback.isEmpty()) {
      builder.detailRight(
          contextHeaderCopy(session().feedback, 220),
          session().feedbackError
              ? ContextHeaderContentV1.ToneV1.WARNING
              : ContextHeaderContentV1.ToneV1.POSITIVE);
    }
    return builder.build();
  }

  ContextHeaderContentV1.BuilderV1 instrumentContextHeaderContent(CommittedSnapshotV1 snapshot) {
    session().ensureSelectedMarket(snapshot);
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return ContextHeaderContentV1.builder()
          .leading(contextHeaderTitle(WorkspaceId.INSTRUMENT), ContextHeaderContentV1.ToneV1.ACCENT)
          .detail(
              session().label("sxb.ui.order.no_market", "No committed market is available."),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    long delta = presenter.hasSelectedCleanMarkDelta ? presenter.selectedCleanMarkDeltaRaw : 0L;
    String changeText = "-";
    if (presenter.hasSelectedPreviousCleanMark && presenter.hasSelectedCleanMarkDelta) {
      if (presenter.hasSelectedCleanMarkChangePpm) {
        changeText =
            (delta > 0L ? "+" : "")
                + TradingTerminalSessionController.priceDeltaText(delta)
                + "  "
                + session().signedPercent(presenter.selectedCleanMarkChangePpm);
      }
    }
    PositionAggregateV1 position = presenter.positionAggregatesById.get(instrumentId);
    long units = position == null || position.overflow ? 0L : position.signedUnits;
    String positionLine =
        session().label("sxb.ui.company.position_units", "Position")
            + " "
            + (position != null && position.overflow ? "-" : units);
    if (position != null && !position.overflow && units > 0L) {
      positionLine +=
          "   "
              + session().label("sxb.ui.workstation.average_cost", "Average cost")
              + " "
              + position.averageCostText;
    }
    String riskLine =
        session().label("sxb.ui.runtime.risk", "Risk") + " " + session().riskStateText(snapshot);
    if (presenter.selectedMarginRatioPresent) {
      riskLine +=
          "   "
              + session().label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + " "
              + BigDecimal.valueOf(presenter.selectedMarginRatioPpm, 4)
                  .stripTrailingZeros()
                  .toPlainString()
              + "%";
    }
    String watchlistLabel =
        session().selectedInstrumentId != null
                && session().watchlistInstrumentIds.contains(session().selectedInstrumentId)
            ? session().label("sxb.ui.watchlist.remove", "Remove watchlist")
            : session().label("sxb.ui.watchlist.add", "Add watchlist");
    String companyName = session().instrumentDisplayName(instrumentId);
    int companyNameColor = session().companyNameColor(instrumentId);
    ContextHeaderContentV1.BuilderV1 builder =
        ContextHeaderContentV1.builder()
            .leading(
                contextHeaderCopy(session().instrumentBusinessTitle(instrumentId), 240),
                ContextHeaderContentV1.ToneV1.ACCENT)
            .leadingHighlights(new UiTextHighlightV1(companyName, companyNameColor))
            .trailing(
                TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
                changeText,
                contextHeaderToneForColor(directionColor(delta)))
            .detail(
                session().label("sxb.ui.runtime.bid", "BID")
                    + " "
                    + TradingTerminalSessionController.priceText(market.snapshot().bid())
                    + "   "
                    + session().label("sxb.ui.runtime.ask", "ASK")
                    + " "
                    + TradingTerminalSessionController.priceText(market.snapshot().ask())
                    + "   "
                    + session().label("sxb.ui.runtime.spread", "SPREAD")
                    + " "
                    + (presenter.hasSelectedSpreadRaw
                        ? TradingTerminalSessionController.rawPriceText(presenter.selectedSpreadRaw)
                        : "-")
                    + "   "
                    + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                    + " "
                    + session().money(snapshot.account().cashFree().minorUnits()),
                ContextHeaderContentV1.ToneV1.MUTED)
            .detailRight(
                contextHeaderCopy(positionLine + "   " + riskLine, 256),
                units > 0L
                    ? ContextHeaderContentV1.ToneV1.ACCENT
                    : contextHeaderRiskTone(session().sessionWorkstationContext(snapshot)))
            .action(
                new ContextHeaderContentV1.ActionV1(
                    "context-watchlist-toggle",
                    watchlistLabel,
                    session().selectedInstrumentId != null,
                    false,
                    ContextHeaderContentV1.ToneV1.INFO,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE)));
    return builder;
  }

  ContextHeaderContentV1.BuilderV1 marketContextHeaderContent(CommittedSnapshotV1 snapshot) {
    List<String> ids = session().sortedMarketIdsForActiveFilter(snapshot);
    SessionMarketProjectionV1 projection = session().sessionMarketProjection(snapshot);
    MarketBreadthViewV1 marketBreadth =
        projection == null || projection.marketBreadth == null
            ? new MarketBreadthViewV1()
            : projection.marketBreadth;
    int advancing = marketBreadth.advancing;
    int declining = marketBreadth.declining;
    int unchanged = marketBreadth.unchanged;
    int pending = marketBreadth.pending;
    int failed = marketBreadth.failed;
    String bestName = "";
    String worstName = "";
    int bestColor = 0;
    int worstColor = 0;
    ViewV1 bestReturn = null;
    ViewV1 worstReturn = null;
    if (projection != null && projection.hasBestPeriodPerformer) {
      String instrumentId = projection.bestPeriodInstrumentId;
      bestName = session().instrumentDisplayName(instrumentId);
      bestColor = session().companyNameColor(instrumentId);
      bestReturn =
          session()
              .marketReturnSummary(snapshot, instrumentId, snapshot.markets().get(instrumentId));
    }
    if (projection != null && projection.hasWorstPeriodPerformer) {
      String instrumentId = projection.worstPeriodInstrumentId;
      worstName = session().instrumentDisplayName(instrumentId);
      worstColor = session().companyNameColor(instrumentId);
      worstReturn =
          session()
              .marketReturnSummary(snapshot, instrumentId, snapshot.markets().get(instrumentId));
    }
    String breadth =
        advancing
            + " "
            + session().label("sxb.ui.market.advancing", "Advancing")
            + " / "
            + declining
            + " "
            + session().label("sxb.ui.market.declining", "Declining")
            + " / "
            + unchanged
            + " "
            + session().label("sxb.ui.market.unchanged", "Unchanged")
            + "   "
            + session().label("sxb.ui.market.pending_history", "Pending history")
            + " "
            + pending
            + (failed > 0
                ? "   "
                    + session().label("sxb.ui.market.history_failed", "History failed")
                    + " "
                    + failed
                : "");
    StringBuilder sectorSummary = new StringBuilder();
    int shownSectors = 0;
    List<TradingRuntimeSessionV1.SectorAggregateV1> sectorAggregates =
        projection == null
            ? Collections.<TradingRuntimeSessionV1.SectorAggregateV1>emptyList()
            : projection.sectorAggregates;
    for (TradingRuntimeSessionV1.SectorAggregateV1 value : sectorAggregates) {
      MarketSectorAggregate aggregate = session().new MarketSectorAggregate(value);
      if (!aggregate.hasChange()) {
        continue;
      }
      if (shownSectors > 0) {
        sectorSummary.append("   ");
      }
      sectorSummary.append(aggregate.name).append(' ').append(aggregate.returnText());
      if (++shownSectors >= 2) {
        break;
      }
    }
    String right =
        bestName.isEmpty() || bestReturn == null
            ? ""
            : session().label("sxb.ui.market.leader_gain", "Leader")
                + " "
                + bestName
                + " "
                + session().marketReturnText(bestReturn)
                + (worstName.isEmpty() || worstReturn == null
                    ? ""
                    : "   "
                        + session().label("sxb.ui.market.leader_loss", "Laggard")
                        + " "
                        + worstName
                        + " "
                        + session().marketReturnText(worstReturn));
    List<UiTextHighlightV1> performerHighlights = new ArrayList<UiTextHighlightV1>();
    if (!bestName.isEmpty() && right.contains(bestName)) {
      performerHighlights.add(new UiTextHighlightV1(bestName, bestColor));
    }
    if (!worstName.isEmpty() && right.contains(worstName)) {
      performerHighlights.add(new UiTextHighlightV1(worstName, worstColor));
    }
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.MARKETS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            ids.size()
                + " "
                + session().label("sxb.ui.market.listed_companies", "listed companies"),
            breadth,
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            session().label("sxb.ui.market.period_summary", "Period")
                + " "
                + session().marketPerformancePeriodText(session().marketPerformancePeriod)
                + "   "
                + session().label("sxb.ui.market.sector_breadth", "Sector performance")
                + " "
                + (sectorSummary.length() == 0
                    ? session()
                        .label(
                            "sxb.ui.market.sector_history_pending",
                            "Sector history is still being collected")
                    : sectorSummary.toString()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(right, ContextHeaderContentV1.ToneV1.INFO)
        .detailRightHighlights(
            performerHighlights.toArray(new UiTextHighlightV1[performerHighlights.size()]));
  }

  ContextHeaderContentV1.BuilderV1 ordersContextHeaderContent(CommittedSnapshotV1 snapshot) {
    String riskLine =
        session().label("sxb.ui.runtime.risk", "RISK") + " " + session().riskStateText(snapshot);
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    if (session().terminalOrderHistory) {
      int completed = context == null ? 0 : context.completedOrderCount;
      int cancelled = context == null ? 0 : context.cancelledOrderCount;
      int expired = context == null ? 0 : context.expiredOrderCount;
      int rejected = context == null ? 0 : context.rejectedOrderCount;
      StringBuilder summary = new StringBuilder();
      appendCount(summary, session().orderStatusText(OrderStatus.COMPLETED), completed);
      appendCount(summary, session().orderStatusText(OrderStatus.CANCELLED), cancelled);
      appendCount(summary, session().orderStatusText(OrderStatus.EXPIRED), expired);
      appendCount(summary, session().orderStatusText(OrderStatus.REJECTED), rejected);
      return ContextHeaderContentV1.builder()
          .leading(contextHeaderTitle(WorkspaceId.ORDERS), ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing(
              snapshot.terminalOrders().size()
                  + " "
                  + session().label("sxb.ui.orders.history_orders", "historical orders"),
              summary.toString(),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              session()
                  .label(
                      "sxb.ui.orders.history_summary",
                      "Order history is read-only and sorted stably."),
              ContextHeaderContentV1.ToneV1.MUTED)
          .detailRight(riskLine, contextHeaderRiskTone(context));
    }
    int buys = context == null ? 0 : context.activeBuyOrderCount;
    int sells = context == null ? 0 : context.activeSellOrderCount;
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.ORDERS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            snapshot.activeOrders().size()
                + " "
                + session().label("sxb.ui.orders.active_orders", "working orders"),
            snapshot.terminalOrders().size()
                + " "
                + session().label("sxb.ui.orders.history_orders", "historical orders"),
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            session().label("sxb.ui.ticket.buy", "BUY")
                + " "
                + buys
                + "   "
                + session().label("sxb.ui.ticket.sell", "SELL")
                + " "
                + sells
                + "   "
                + session().label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + session().money(snapshot.account().orderReserved().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session().money(snapshot.account().cashFree().minorUnits()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(riskLine, contextHeaderRiskTone(context));
  }

  ContextHeaderContentV1.BuilderV1 accountContextHeaderContent(CommittedSnapshotV1 snapshot) {
    CashTradingAccountReadViewV1 account = snapshot.account();
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    String netAssetsText =
        context != null && context.hasNetAssets
            ? session().money(context.netAssetsMinorUnits)
            : "-";
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.ACCOUNT), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            session().label("sxb.ui.account.net_assets", "Net assets") + " " + netAssetsText,
            session().label("sxb.ui.runtime.available_to_withdraw", "Withdrawable")
                + " "
                + session().money(snapshot.availableToWithdrawMinorUnits()),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(
            session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session().money(account.cashFree().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + session().money(account.orderReserved().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.position_value", "POSITION VALUE")
                + " "
                + session().money(snapshot.positionValueMinorUnits()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            session().label("sxb.ui.runtime.risk", "Risk")
                + " "
                + session().riskStateText(snapshot)
                + "   "
                + session().label("sxb.ui.runtime.margin_ratio", "Margin ratio")
                + " "
                + session().marginRatioText(presenter),
            contextHeaderRiskTone(context));
  }

  /**
   * 构造观景台顶部状态条。
   *
   * <p>只呈现当前游戏日、资产与风险摘要，不重复交易操作；大舷窗透明开口由下方 retained 页面 的实际内容高度计算，壳体切孔和玻璃层仍由共享工作站绘制器负责。
   */
  ContextHeaderContentV1.BuilderV1 portholeContextHeaderContent(CommittedSnapshotV1 snapshot) {
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    String date = campaignClockLines()[0];
    String netAssets =
        context != null && context.hasNetAssets
            ? session().money(context.netAssetsMinorUnits)
            : "-";
    String risk =
        session().label("sxb.ui.runtime.risk", "Risk") + " " + session().riskStateText(snapshot);
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.PORTHOLE), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            date,
            session().label("sxb.ui.account.net_assets", "Net assets") + " " + netAssets,
            contextHeaderRiskTone(context))
        .detail(
            snapshot.markets().size()
                + " "
                + session().label("sxb.ui.market.listed_companies", "listed companies")
                + "   "
                + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session().money(snapshot.account().cashFree().minorUnits()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(risk, contextHeaderRiskTone(context));
  }

  ContextHeaderContentV1.BuilderV1 companyContextHeaderContent(CommittedSnapshotV1 snapshot) {
    Optional<CompanyCatalogEntryV1> catalogCompany = session().selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      CompanyCatalogEntryV1 entry = catalogCompany.get();
      String companyName =
          session().catalogCompanyDisplayName(entry, session().localization.requestedLocale());
      return ContextHeaderContentV1.builder()
          .leading(
              contextHeaderCopy(
                  session().label("sxb.ui.context.company_research", "Company research")
                      + " · "
                      + companyName,
                  240),
              ContextHeaderContentV1.ToneV1.ACCENT)
          .leadingHighlights(
              new UiTextHighlightV1(companyName, session().catalogCompanyNameColor(entry)))
          .trailing(
              session().catalogCompanyShortStatusText(entry),
              session()
                  .label("sxb.ui.company.not_listed_short", "No listed instrument in this save"),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              session().productLabel("sxb.ui.company.faction", "Faction", "势力")
                  + " "
                  + session().factionDisplayName(entry.factionId())
                  + "   "
                  + session().productLabel("sxb.ui.company.industry", "Industry", "行业")
                  + " "
                  + session().companyCategoryDisplayName(entry.categoryId())
                  + "   "
                  + session().label("sxb.ui.company.catalog_state", "Catalog state")
                  + " "
                  + session().catalogCompanyStatusText(entry),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return ContextHeaderContentV1.builder()
          .leading(
              contextHeaderTitle(WorkspaceId.COMPANY_RESEARCH),
              ContextHeaderContentV1.ToneV1.ACCENT)
          .detail(
              session().label("sxb.ui.company.not_available", "No listed company is selected."),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    String companyName = session().instrumentDisplayName(instrumentId);
    int companyNameColor = session().companyNameColor(instrumentId);
    ViewV1 sessionReturn =
        session().currentSessionReturnSummary(snapshot, instrumentId, selected.get());
    return ContextHeaderContentV1.builder()
        .leading(
            contextHeaderCopy(
                session().label("sxb.ui.context.company_research", "Company research")
                    + " · "
                    + companyName,
                240),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .leadingHighlights(new UiTextHighlightV1(companyName, companyNameColor))
        .trailing(
            session().label("sxb.ui.workstation.last", "LAST")
                + " "
                + TradingTerminalSessionController.priceText(selected.get().snapshot().cleanMark()),
            session().marketReturnText(sessionReturn),
            contextHeaderToneForColor(marketChangeColor(snapshot, instrumentId, selected.get())))
        .detail(
            company == null
                ? session()
                    .label("sxb.ui.company.not_available", "Company identity is unavailable.")
                : session().label("sxb.ui.company.faction", "Faction")
                    + " "
                    + session().factionDisplayName(company.identity().factionId())
                    + "   "
                    + session().label("sxb.ui.company.industry", "Industry")
                    + " "
                    + session().sectorDisplayName(company.identity().normalizedSector())
                    + "   "
                    + session().label("sxb.ui.company.lifecycle_status", "Status")
                    + " "
                    + session().companyLifecycleText(company.instrumentLifecycle())
                    + "   "
                    + session().label("sxb.ui.company.observation_windows", "Observation periods")
                    + " "
                    + company.validObservationWindows()
                    + "   "
                    + session().label("sxb.ui.company.covered_markets", "Covered markets")
                    + " "
                    + company.coveredMarketIds().size(),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            company == null
                ? ""
                : session().label("sxb.ui.company.coverage", "Data coverage")
                    + " "
                    + BigDecimal.valueOf(company.coverage().ppm(), 4)
                        .stripTrailingZeros()
                        .toPlainString()
                    + "%",
            ContextHeaderContentV1.ToneV1.INFO);
  }

  ContextHeaderContentV1.BuilderV1 diagnosticsContextHeaderContent(CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = session().safePersistenceStatus();
    boolean saveReady = status.writeAllowed() && status.writePipelineEnabled();
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.DIAGNOSTICS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            session()
                .label(
                    status.writeAllowed()
                        ? "sxb.ui.diagnostic.overall.ok"
                        : "sxb.ui.diagnostic.overall.blocked",
                    status.writeAllowed() ? "SYSTEM HEALTHY" : "SYSTEM BLOCKED"),
            session()
                .label(
                    saveReady ? "sxb.ui.status.save_ready" : "sxb.ui.status.save_blocked",
                    saveReady ? "Save ready · writer enabled" : "Save read-only · writer disabled"),
            saveReady
                ? ContextHeaderContentV1.ToneV1.SUCCESS
                : ContextHeaderContentV1.ToneV1.CRITICAL)
        .detail(
            snapshot.markets().size()
                + " "
                + session().label("sxb.ui.market.listed_companies", "listed companies")
                + "   "
                + snapshot.activeOrders().size()
                + " "
                + session().label("sxb.ui.orders.active_orders", "working orders")
                + "   "
                + session().label("sxb.ui.runtime.positions", "POSITIONS")
                + " "
                + snapshot.positionLots().size()
                + "   "
                + session().label("sxb.ui.runtime.risk", "RISK")
                + " "
                + session().riskStateText(snapshot),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            session().label("sxb.ui.diagnostic.export_ready", "Logs and export ready"),
            ContextHeaderContentV1.ToneV1.INFO);
  }

  String contextHeaderTitle(WorkspaceId workspace) {
    WorkspaceId canonical = WorkspaceId.canonicalForNavigation(workspace);
    switch (canonical) {
      case INSTRUMENT:
        return session().label("sxb.ui.nav.instrument_short", "Trading");
      case MARKETS:
        return session().label("sxb.ui.context.markets", "Market overview");
      case ORDERS:
        return session().label("sxb.ui.context.orders", "Order management");
      case ACCOUNT:
        return session().label("sxb.ui.nav.accounts_risk", "Portfolio & risk");
      case COMPANY_RESEARCH:
        return session().label("sxb.ui.context.company_research", "Company research");
      case PORTHOLE:
        return session().label("sxb.ui.context.porthole", "Viewing deck");
      case DIAGNOSTICS:
        return session().label("sxb.ui.context.diagnostics", "System diagnostics");
      default:
        throw new IllegalArgumentException("unsupported workspace: " + workspace);
    }
  }

  static ContextHeaderContentV1.ToneV1 contextHeaderRiskTone(SessionWorkstationContextV1 context) {
    if (context == null) {
      return ContextHeaderContentV1.ToneV1.WARNING;
    }
    switch (context.riskTone) {
      case "SUCCESS":
        return ContextHeaderContentV1.ToneV1.SUCCESS;
      case "MUTED":
        return ContextHeaderContentV1.ToneV1.MUTED;
      case "WARNING":
        return ContextHeaderContentV1.ToneV1.WARNING;
      case "CRITICAL":
        return ContextHeaderContentV1.ToneV1.CRITICAL;
      default:
        return ContextHeaderContentV1.ToneV1.WARNING;
    }
  }

  static void appendCount(StringBuilder text, String label, int count) {
    if (count <= 0) {
      return;
    }
    if (text.length() > 0) {
      text.append(" / ");
    }
    text.append(label).append(' ').append(count);
  }

  ContextHeaderContentV1.ToneV1 contextHeaderToneForColor(Color color) {
    if (color == null) {
      return ContextHeaderContentV1.ToneV1.TEXT;
    }
    if (Color.GREEN.equals(color)
        || session().directionUp.equals(color)
        || session().directionBuy.equals(color)) {
      return ContextHeaderContentV1.ToneV1.POSITIVE;
    }
    if (Color.RED.equals(color)
        || session().directionDown.equals(color)
        || session().directionSell.equals(color)) {
      return ContextHeaderContentV1.ToneV1.NEGATIVE;
    }
    if (Color.ORANGE.equals(color) || WORKSTATION_WARM.equals(color)) {
      return ContextHeaderContentV1.ToneV1.WARNING;
    }
    if (WORKSTATION_INFO.equals(color)) {
      return ContextHeaderContentV1.ToneV1.INFO;
    }
    if (WORKSTATION_ACCENT.equals(color)) {
      return ContextHeaderContentV1.ToneV1.ACCENT;
    }
    if (Color.LIGHT_GRAY.equals(color) || WORKSTATION_MUTED.equals(color)) {
      return ContextHeaderContentV1.ToneV1.MUTED;
    }
    return ContextHeaderContentV1.ToneV1.TEXT;
  }

  static String contextHeaderCopy(String value, int maximumCodePoints) {
    if (value == null) {
      return "";
    }
    int count = value.codePointCount(0, value.length());
    if (count <= maximumCodePoints) {
      return value;
    }
    int end = value.offsetByCodePoints(0, Math.max(0, maximumCodePoints - 3));
    return value.substring(0, end) + "...";
  }

  CompanyResearchContentV1 companyResearchContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    Optional<CompanyCatalogEntryV1> catalogCompany = session().selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      return catalogCompanyContent(catalogCompany.get());
    }
    if (snapshot == null) {
      return companyUnavailableContent(
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."));
    }
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return companyUnavailableContent(
          session().label("sxb.ui.company.not_available", "No company is available."));
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 state = session().companyForInstrumentPresentation(instrumentId);
    if (state == null) {
      return companyUnavailableContent(
          session().label("sxb.ui.company.not_available", "Company identity is unavailable."));
    }
    switch (session().companyResearchSection) {
      case OPERATIONS_ASSETS:
        return companyOperationsContent(state, instrumentId, selected.get());
      case FINANCIALS:
        return companyFinancialsContent(instrumentId, selected.get());
      case OWNERSHIP:
        return companyOwnershipContent(state, instrumentId, selected.get());
      case NEWS:
        return companyNewsContent(selected.get(), viewportHeight);
      case OVERVIEW:
        return companyOverviewContent(state, selected.get());
      default:
        return companyUnavailableContent(
            session()
                .label(
                    "sxb.ui.company.section_unavailable",
                    "No committed evidence is available for this section."));
    }
  }

  CompanyResearchContentV1 catalogCompanyContent(CompanyCatalogEntryV1 entry) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    if (session().companyResearchSection != CompanyResearchSectionV1.OVERVIEW) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.SECTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              session()
                  .label(
                      session().companyResearchSection.labelKey(),
                      session().companyResearchSection.fallbackLabel())
                  .toUpperCase(Locale.ROOT)));
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              session()
                  .label(
                      "sxb.ui.company.section_unavailable",
                      "No committed evidence is available for this section.")));
      return companyResearchContent(blocks, null);
    }
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .productLabel("sxb.ui.company.catalog_profile", "CATALOG COMPANY PROFILE", "目录公司档案")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session().productLabel("sxb.ui.company.structure", "STRUCTURE", "结构")
                + " "
                + session()
                    .productLabel("sxb.ui.company.catalog_candidate", "CATALOG CANDIDATE", "目录候选")
                + "   "
                + session().productLabel("sxb.ui.company.listed", "LISTING", "上市状态")
                + " "
                + session().catalogCompanyShortStatusText(entry)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            session().productLabel("sxb.ui.company.faction", "FACTION", "势力")
                + " "
                + session().factionDisplayName(entry.factionId())
                + "   "
                + session().productLabel("sxb.ui.company.industry", "INDUSTRY", "行业")
                + " "
                + session().companyCategoryDisplayName(entry.categoryId())
                + "   "
                + session().productLabel("sxb.ui.company.catalog_state", "CATALOG STATE", "目录状态")
                + " "
                + session().catalogCompanyStatusText(entry)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(
                    "sxb.ui.company.supply_catalog_unavailable",
                    "No matching operating market exists in this save.")));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .productLabel(
                    "sxb.ui.company.catalog_unavailable",
                    "This company is not listed yet.",
                    "该公司尚未上市。")));
    return companyResearchContent(blocks, null);
  }

  CompanyResearchContentV1 companyOverviewContent(
      CompanyLifecycleStateV1 state, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.profile", "COMPANY FUNDAMENTALS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session().label("sxb.ui.company.structure", "STRUCTURE")
                + " "
                + session().companyStructureText(state.identity().aggregationKind())
                + "   "
                + session().label("sxb.ui.company.listed", "LISTING")
                + " "
                + (state.listed()
                    ? session().label("sxb.ui.company.listed_active", "ACTIVE")
                    : session().label("sxb.ui.company.listed_inactive", "NOT LISTED"))
                + "   "
                + session().label("sxb.ui.company.observation_windows", "VALID WINDOWS")
                + " "
                + state.validObservationWindows()
                + "   "
                + session().label("sxb.ui.company.coverage", "COVERAGE")
                + " "
                + BigDecimal.valueOf(state.coverage().ppm(), 4).stripTrailingZeros().toPlainString()
                + "%"));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.operating_metrics", "OPERATING METRICS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            companyOperatingMetricsText(state, market.snapshot().instrumentId(), market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(
                    "sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(companySignalBalanceBlock(market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyFundamentalSummaryLine(market.snapshot().instrumentId(), market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session().companyIndustrySupplyText(state, market.snapshot().instrumentId(), 8)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            state.blockers().isEmpty()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.WARNING,
            companyObservationText(state)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.covered_markets", "MARKET FOOTPRINT")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyMarketFootprintText(state, 8)));
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session().label("sxb.ui.company.news_title", "PUBLIC NEWS").toUpperCase(Locale.ROOT)));
    if (feed.rows().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.CAPTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              session().label("sxb.ui.company.news_empty", "No recent public company news.")));
    } else {
      CompanyNewsFeedV1.PageV1 page = feed.page(0, 2);
      CompanyResearchContentV1.NewsFeedBlockV1 newsBlock =
          companyNewsFeedBlock(page.rows(), market.snapshot().instrumentId(), market, false);
      if (newsBlock.cards().isEmpty()) {
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                session().label("sxb.ui.company.news_empty", "No recent public company news.")));
      } else {
        blocks.add(newsBlock);
        int remaining = page.totalRows() - page.rows().size();
        if (remaining > 0) {
          blocks.add(
              companyText(
                  CompanyResearchContentV1.TextRoleV1.CAPTION,
                  CompanyResearchContentV1.ToneV1.INFO,
                  remaining
                      + " "
                      + session().label("sxb.ui.company.news_more", "more")
                      + "   "
                      + session().label("sxb.ui.company.tab.news", "News")));
        }
      }
    }
    return companyResearchContent(blocks, null);
  }

  CompanyResearchContentV1 companyOperationsContent(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(
                    CompanyResearchSectionV1.OPERATIONS_ASSETS.labelKey(),
                    CompanyResearchSectionV1.OPERATIONS_ASSETS.fallbackLabel())
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            companyOperatingMetricsText(state, instrumentId, market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(
                    "sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyFundamentalSummaryLine(instrumentId, market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session().companyIndustrySupplyText(state, instrumentId, 12)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            state.blockers().isEmpty()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.WARNING,
            companyObservationText(state)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.covered_markets", "MARKET FOOTPRINT")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyMarketFootprintText(state, 8)));
    return companyResearchContent(blocks, null);
  }

  CompanyResearchContentV1 companyFinancialsContent(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(CompanyResearchSectionV1.FINANCIALS.labelKey(), "Financials")
                .toUpperCase(Locale.ROOT)));
    Optional<CompanyResearchContentV1.TableBlockV1> table =
        companyFinancialTable(instrumentId, market);
    if (table.isPresent()) {
      blocks.add(table.get());
    } else {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              session().label("sxb.ui.company.section_unavailable", "No data is available.")));
    }
    return companyResearchContent(blocks, null);
  }

  CompanyResearchContentV1 companyOwnershipContent(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(CompanyResearchSectionV1.OWNERSHIP.labelKey(), "Ownership & equity")
                .toUpperCase(Locale.ROOT)));
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    OptionalLong shares = session().frozenSharesOutstandingUnits();
    OptionalLong marketCap = session().companyMarketCapMinorUnits(instrumentId, market);
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "total-shares",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.total_shares", "Total shares"),
                shares.isPresent() ? session().sharesText(shares.getAsLong()) : notAvailable,
                shares.isPresent()
                    ? session().label("sxb.ui.company.frozen_at_start", "Frozen at start")
                    : session().label("sxb.ui.company.not_available", "N/A")),
            shares.isPresent()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "market-cap",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.market_cap", "Market cap"),
                marketCap.isPresent() ? session().money(marketCap.getAsLong()) : notAvailable,
                session()
                    .label("sxb.ui.company.market_cap_coverage", "Current price x frozen shares")),
            marketCap.isPresent()
                ? CompanyResearchContentV1.ToneV1.TEXT
                : CompanyResearchContentV1.ToneV1.MUTED));
    OptionalLong heldUnits = session().playerHoldingUnitsForDisplay(instrumentId);
    Optional<MonthlyReportDividendClaimV1> dividendEstimate =
        heldUnits.isPresent() && heldUnits.getAsLong() > 0L
            ? session()
                .previewMonthlyDividendForDisplay(instrumentId, heldUnits.getAsLong(), market)
            : Optional.<MonthlyReportDividendClaimV1>empty();
    String heldValue =
        heldUnits.isPresent()
            ? String.format(Locale.ROOT, "%,d", heldUnits.getAsLong())
                + " "
                + session().label("sxb.ui.position.shares", "shares")
            : notAvailable;
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "player-holding",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.player_holding", "My holding"),
                heldValue,
                session()
                    .label(
                        "sxb.ui.company.player_holding_coverage",
                        "Current committed account position")),
            heldUnits.isPresent() && heldUnits.getAsLong() > 0L
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    String ratioValue =
        heldUnits.isPresent() && shares.isPresent()
            ? TradingTerminalSessionPresenterV1.holdingPercentText(
                heldUnits.getAsLong(), shares.getAsLong())
            : notAvailable;
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "player-holding-ratio",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.holding_ratio", "My ownership"),
                ratioValue,
                session()
                    .label(
                        "sxb.ui.company.holding_ratio_coverage",
                        "Current holding / frozen total shares")),
            heldUnits.isPresent() && heldUnits.getAsLong() > 0L
                ? CompanyResearchContentV1.ToneV1.FOCUS
                : CompanyResearchContentV1.ToneV1.MUTED));
    String dividendValue;
    String dividendEvidence;
    if (!heldUnits.isPresent()) {
      dividendValue = notAvailable;
      dividendEvidence =
          session()
              .label(
                  "sxb.ui.company.estimated_monthly_dividend_unavailable",
                  "Position projection unavailable");
    } else if (heldUnits.getAsLong() <= 0L) {
      dividendValue =
          session().money(0L) + " / " + session().label("sxb.ui.company.month", "month");
      dividendEvidence =
          session()
              .label(
                  "sxb.ui.company.estimated_monthly_dividend_estimate",
                  "Estimate before month-end settlement");
    } else if (dividendEstimate.isPresent()) {
      dividendValue =
          session().money(dividendEstimate.get().totalIncome().minorUnits())
              + " / "
              + session().label("sxb.ui.company.month", "month");
      dividendEvidence =
          session()
              .label(
                  "sxb.ui.company.estimated_monthly_dividend_estimate",
                  "Estimate before month-end settlement");
    } else {
      dividendValue = notAvailable;
      dividendEvidence =
          session()
              .label(
                  "sxb.ui.company.estimated_monthly_dividend_unavailable",
                  "Position projection unavailable");
    }
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "estimated-monthly-dividend",
            java.util.Arrays.asList(
                session()
                    .label(
                        "sxb.ui.company.estimated_monthly_dividend", "Estimated monthly dividend"),
                dividendValue,
                dividendEvidence),
            dividendEstimate.isPresent()
                ? CompanyResearchContentV1.ToneV1.POSITIVE
                : CompanyResearchContentV1.ToneV1.MUTED));
    blocks.add(
        companyTable(
            session().label("sxb.ui.company.equity_evidence", "EQUITY EVIDENCE"),
            java.util.Arrays.asList(
                companyColumn(
                    session().label("sxb.ui.company.financial_metric", "METRIC"),
                    0.40f,
                    130,
                    UiTextAlignment.LEFT),
                companyColumn(
                    session().label("sxb.ui.company.financial_value", "VALUE"),
                    0.24f,
                    80,
                    UiTextAlignment.RIGHT),
                companyColumn(
                    session().label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                    0.36f,
                    140,
                    UiTextAlignment.LEFT)),
            rows));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(
                    "sxb.ui.company.ownership_model_note",
                    "Estimated monthly dividends use company income and a 0.25% market-value"
                        + " cap.")));
    if (!state.coveredMarketIds().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.INFO,
              session().label("sxb.ui.company.covered_markets", "COVERED MARKETS")
                  + " "
                  + state.coveredMarketIds().size()
                  + "   "
                  + session().label("sxb.ui.company.blockers", "BLOCKERS")
                  + " "
                  + companyBlockerSummary(state)));
    }
    return companyResearchContent(blocks, null);
  }

  CompanyResearchContentV1 companyNewsContent(
      FillStagedCommitMarketStateV1 market, int viewportHeight) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label(CompanyResearchSectionV1.NEWS.labelKey(), "News")
                .toUpperCase(Locale.ROOT)));
    blocks.add(companySignalBalanceBlock(market));
    blocks.add(companyFundamentalDriversTable(market.snapshot().instrumentId(), market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.company.news_events_title", "PUBLIC EVENTS")
                .toUpperCase(Locale.ROOT)));
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    if (feed.rows().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              session().label("sxb.ui.company.news_empty", "No recent public company news.")));
      return companyResearchContent(blocks, null);
    }
    int pageSize = CompanyResearchViewV1.newsPageCapacity(viewportHeight);
    CompanyNewsFeedV1.PageV1 page = feed.page(session().companyNewsPage, pageSize);
    session().companyNewsPage = page.pageIndex();
    blocks.add(
        companyNewsFeedBlock(
            page.rows(), market.snapshot().instrumentId(), market, page.pageIndex() == 0));
    int remaining = page.totalRows() - page.pageIndex() * pageSize - page.rows().size();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session().label("sxb.ui.company.news_page", "Page")
                + " "
                + (page.pageIndex() + 1)
                + "/"
                + page.pageCount()
                + "   "
                + page.totalRows()
                + " "
                + session().label("sxb.ui.company.news_total", "events")
                + (remaining > 0
                    ? "   " + remaining + " " + session().label("sxb.ui.company.news_more", "more")
                    : "")));
    CompanyResearchContentV1.PagerV1 pager =
        page.pageCount() <= 1
            ? null
            : new CompanyResearchContentV1.PagerV1(
                session().label("sxb.ui.company.news_page", "Page")
                    + " "
                    + (page.pageIndex() + 1)
                    + "/"
                    + page.pageCount(),
                session().label("sxb.ui.company.news_previous", "Previous"),
                session().label("sxb.ui.company.news_next", "Next"),
                page.hasPrevious(),
                page.hasNext(),
                () -> {
                  if (page.hasPrevious()) {
                    session().companyNewsPage = page.pageIndex() - 1;
                    session().workstationRebuildPending = session().nativeWorkstation;
                  }
                },
                () -> {
                  if (page.hasNext()) {
                    session().companyNewsPage = page.pageIndex() + 1;
                    session().workstationRebuildPending = session().nativeWorkstation;
                  }
                });
    return companyResearchContent(blocks, pager);
  }

  Optional<CompanyResearchContentV1.TableBlockV1> companyFinancialTable(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financialOptional =
        session().companyFinancialForDisplay(instrumentId, market);
    if (!financialOptional.isPresent()) {
      return Optional.empty();
    }
    CompanyFinancialProjectionReadViewV1 financial = financialOptional.get();
    Optional<IndustryDisruptionProjectionV1> disruption =
        Optional.ofNullable(session().companyDisruptionProjectionByInstrument.get(instrumentId));
    Optional<CompanyValuationGapReadViewV1> valuationGap =
        session().companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    long operatingResult = financial.operatingResultMinorUnits().orElse(Long.MIN_VALUE);
    CompanyResearchContentV1.ToneV1 resultTone =
        operatingResult == Long.MIN_VALUE
            ? CompanyResearchContentV1.ToneV1.MUTED
            : operatingResult < 0L
                ? CompanyResearchContentV1.ToneV1.NEGATIVE
                : CompanyResearchContentV1.ToneV1.POSITIVE;
    String scaleSuffix =
        financial.marketCapScaled()
            ? " · " + session().label("sxb.ui.company.market_cap_scale_short", "Market-cap model")
            : "";
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "market-cap",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.market_cap", "Market cap"),
                financial.marketCapMinorUnits().isPresent()
                    ? session().money(financial.marketCapMinorUnits().getAsLong())
                    : notAvailable,
                session()
                    .label("sxb.ui.company.market_cap_coverage", "Current price x frozen shares")),
            financial.marketCapMinorUnits().isPresent()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "asset-base",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.asset_size_estimate", "Company assets (est.)"),
                financial.assetBaseMinorUnits().isPresent()
                    ? session().money(financial.assetBaseMinorUnits().getAsLong())
                    : notAvailable,
                session().label("sxb.ui.company.asset_model_coverage", "60% of market cap")),
            financial.assetBaseMinorUnits().isPresent()
                ? CompanyResearchContentV1.ToneV1.TEXT
                : CompanyResearchContentV1.ToneV1.MUTED));
    if (valuationGap.isPresent()) {
      CompanyValuationGapReadViewV1 gap = valuationGap.get();
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  valuationPercentText(gap.valuationGapPpm()),
                  session().label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                      + " "
                      + TradingTerminalSessionController.priceText(gap.fundamentalReferencePrice())
                      + " · "
                      + session().label("sxb.ui.company.day_convergence", "1-day pull")
                      + " "
                      + valuationPercentText(gap.oneDayConvergenceMovePpm())),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  notAvailable,
                  session()
                      .label(
                          "sxb.ui.company.signal_balance_valuation_unavailable",
                          "Valuation unavailable")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "income",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.income", "Operating income"),
                financialMetricText(financial.income()),
                financialCoverageText(financial.income()) + scaleSuffix),
            CompanyResearchContentV1.ToneV1.INFO));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "upkeep",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.upkeep", "Operating upkeep"),
                financialMetricText(financial.upkeep()),
                financialCoverageText(financial.upkeep())
                    + (financial.marketCapScaled()
                        ? " · "
                            + session()
                                .label("sxb.ui.company.scaled_with_income", "Scaled with income")
                        : "")),
            CompanyResearchContentV1.ToneV1.TEXT));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "operating-result",
            java.util.Arrays.asList(
                session().label("sxb.ui.company.operating_result", "Operating result"),
                operatingResult == Long.MIN_VALUE
                    ? notAvailable
                    : session().signedMoney(operatingResult),
                session()
                    .label(
                        "sxb.ui.company.financial_result_coverage",
                        "Income and upkeep must both be complete")),
            resultTone));
    if (disruption.isPresent() && disruption.get().facilityCount() > 0) {
      IndustryDisruptionProjectionV1 exposure = disruption.get();
      String coverage =
          exposure.completeFacilityCount()
              + "/"
              + exposure.facilityCount()
              + " "
              + session().label("sxb.ui.company.disruption_facilities", "facilities")
              + scaleSuffix;
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-remaining",
              java.util.Arrays.asList(
                  session()
                      .label("sxb.ui.company.disruption_remaining", "Remaining disruption loss"),
                  disruptionMetricText(
                      financial.scaledCurrentRemainingLossMinorUnits(),
                      exposure.allCurrentRemainingLossKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-1d",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.disruption_one_day", "1-day disruption exposure"),
                  disruptionMetricText(
                      financial.scaledOneDayIncomeLossMinorUnits(),
                      exposure.allScenariosKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-60d",
              java.util.Arrays.asList(
                  session()
                      .label("sxb.ui.company.disruption_sixty_day", "60-day disruption exposure"),
                  disruptionMetricText(
                      financial.scaledSixtyDayIncomeLossMinorUnits(),
                      exposure.allScenariosKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-120d",
              java.util.Arrays.asList(
                  session()
                      .label(
                          "sxb.ui.company.disruption_one_twenty_day",
                          "120-day disruption exposure"),
                  disruptionMetricText(
                      financial.scaledOneHundredTwentyDayIncomeLossMinorUnits(),
                      exposure.allScenariosKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-permanent",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.disruption_permanent_damage", "Permanent damage"),
                  disruptionMetricText(
                      financial.scaledPermanentDamageMinorUnits(),
                      exposure.allPermanentDamageKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-restart",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.disruption_restart_cost", "Restart cost"),
                  disruptionMetricText(
                      financial.scaledRestartCostMinorUnits(),
                      exposure.allRestartCostKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
    }
    return Optional.of(
        companyTable(
            session()
                .label("sxb.ui.company.financials_title", "FINANCIALS / MARKET-CAP MODEL ESTIMATE"),
            java.util.Arrays.asList(
                companyColumn(
                    session().label("sxb.ui.company.financial_metric", "METRIC"),
                    0.34f,
                    110,
                    UiTextAlignment.LEFT),
                companyColumn(
                    session().label("sxb.ui.company.financial_value", "VALUE"),
                    0.28f,
                    90,
                    UiTextAlignment.RIGHT),
                companyColumn(
                    session().label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                    0.38f,
                    150,
                    UiTextAlignment.LEFT)),
            rows));
  }

  /**
   * 把 Rust 已筛选、排序并去重的新闻行转换为本地化卡片组。
   *
   * <p>本方法不重算新闻聚合或排序；每行只解析展示所需的公司名、市场名、方向与压力文本。 标题和正文由 `CompanyNewsCopyV1` 按稳定事件身份从 `ui.json`
   * 选择模板，因此同一条新闻 在重绘、翻页、切换语言或读档后保持同一槽位，不会出现随机跳变或中英文硬编码。
   */
  CompanyResearchContentV1.NewsFeedBlockV1 companyNewsFeedBlock(
      List<CompanyNewsFeedV1.RowV1> feedRows,
      String instrumentId,
      FillStagedCommitMarketStateV1 market,
      boolean includePeriodicReports) {
    String companyName = session().instrumentDisplayName(instrumentId);
    List<CompanyResearchContentV1.NewsCardV1> cards =
        new ArrayList<CompanyResearchContentV1.NewsCardV1>(feedRows.size());
    if (includePeriodicReports) {
      appendCompanyReportCards(cards, instrumentId, companyName, market);
    }
    int companyColorArgb = session().companyNameColor(instrumentId);
    for (CompanyNewsFeedV1.RowV1 feedRow : feedRows) {
      CompanyResearchContentV1.NewsCardV1 card =
          companyNewsCard(feedRow, companyName, companyColorArgb);
      if (card != null) {
        cards.add(card);
      }
    }
    return CompanyResearchContentV1.newsFeed(cards);
  }

  /**
   * 为资讯首页补充季度、半年和年度经营报告卡片。
   *
   * <p>报告直接读取 Rust 已投影的公司生命周期状态与财务快照，只展示当前已提交事实；它不是历史 归档事件，因此不会写入公司新闻档案、不会伪造过去某一天的数值。文案明确标注数据截至日与
   * “未审计快照”，并在每个报告周期使用稳定身份选择模板槽位。
   */
  void appendCompanyReportCards(
      List<CompanyResearchContentV1.NewsCardV1> cards,
      String instrumentId,
      String companyName,
      FillStagedCommitMarketStateV1 market) {
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return;
    }
    long gameDay = market.snapshot().dayId();
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    int companyColorArgb = session().companyNameColor(instrumentId);
    long cycle = gameDay / 360L;
    int month = (int) ((gameDay % 360L) / 30L) + 1;
    int quarter = Math.max(1, Math.min(4, (month - 1) / 3 + 1));
    int half = month <= 6 ? 1 : 2;
    String periodFormat = session().label("sxb.ui.company.report.period.format", "%s %s");
    String cycleText = Long.toString(cycle);
    String quarterPeriodKey =
        switch (quarter) {
          case 1 -> "sxb.ui.company.report.period.quarter_1";
          case 2 -> "sxb.ui.company.report.period.quarter_2";
          case 3 -> "sxb.ui.company.report.period.quarter_3";
          case 4 -> "sxb.ui.company.report.period.quarter_4";
          default -> throw new IllegalStateException("unsupported calendar quarter: " + quarter);
        };
    String halfPeriodKey =
        half == 1 ? "sxb.ui.company.report.period.half_1" : "sxb.ui.company.report.period.half_2";
    String quarterLabel =
        String.format(
            Locale.ROOT, periodFormat, cycleText, session().label(quarterPeriodKey, "Q" + quarter));
    String halfLabel =
        String.format(
            Locale.ROOT,
            periodFormat,
            cycleText,
            session().label(halfPeriodKey, half == 1 ? "H1" : "H2"));
    String annualLabel =
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.company.report.period.annual_format", "FY %s"),
            cycleText);
    cards.add(
        companyReportCard(
            CompanyNewsCopyV1.ReportPeriodV1.QUARTER,
            cycle + "Q" + quarter,
            quarterLabel,
            company,
            companyName,
            companyColorArgb,
            financial,
            gameDay));
    cards.add(
        companyReportCard(
            CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR,
            cycle + "H" + half,
            halfLabel,
            company,
            companyName,
            companyColorArgb,
            financial,
            gameDay));
    cards.add(
        companyReportCard(
            CompanyNewsCopyV1.ReportPeriodV1.ANNUAL,
            cycle + "FY",
            annualLabel,
            company,
            companyName,
            companyColorArgb,
            financial,
            gameDay));
  }

  /** 构造一张只读周期经营报告卡片；缺少财务投影时保留数据不足状态而不编造数值。 */
  CompanyResearchContentV1.NewsCardV1 companyReportCard(
      CompanyNewsCopyV1.ReportPeriodV1 periodType,
      String periodCode,
      String periodLabel,
      CompanyLifecycleStateV1 company,
      String companyName,
      int companyColorArgb,
      Optional<CompanyFinancialProjectionReadViewV1> financial,
      long gameDay) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    String status;
    CompanyResearchContentV1.ToneV1 tone;
    if (!operatingResult.isPresent()) {
      status = session().label("sxb.ui.company.report.status.incomplete", "Data incomplete");
      tone = CompanyResearchContentV1.ToneV1.INFO;
    } else if (operatingResult.getAsLong() > 0L) {
      status = session().label("sxb.ui.company.report.status.profit", "Profitable");
      tone = CompanyResearchContentV1.ToneV1.POSITIVE;
    } else if (operatingResult.getAsLong() < 0L) {
      status = session().label("sxb.ui.company.report.status.loss", "Loss-making");
      tone = CompanyResearchContentV1.ToneV1.NEGATIVE;
    } else {
      status = session().label("sxb.ui.company.report.status.breakeven", "Break-even");
      tone = CompanyResearchContentV1.ToneV1.INFO;
    }
    String income =
        financial.isPresent() ? financialMetricText(financial.get().income()) : notAvailable;
    String upkeep =
        financial.isPresent() ? financialMetricText(financial.get().upkeep()) : notAvailable;
    String resultText =
        operatingResult.isPresent()
            ? session().signedMoney(operatingResult.getAsLong())
            : notAvailable;
    String operations =
        session().label("sxb.ui.company.report.operations", "Current operations")
            + ": "
            + session().label("sxb.ui.company.income", "Operating income")
            + " "
            + income
            + " · "
            + session().label("sxb.ui.company.upkeep", "Operating upkeep")
            + " "
            + upkeep
            + " · "
            + session().label("sxb.ui.company.operating_flash", "Operating flash")
            + " "
            + resultText;
    String marketCap = notAvailable;
    String assetBase = notAvailable;
    String shares = notAvailable;
    if (financial.isPresent()) {
      if (financial.get().marketCapMinorUnits().isPresent()) {
        marketCap = session().money(financial.get().marketCapMinorUnits().getAsLong());
      }
      if (financial.get().assetBaseMinorUnits().isPresent()) {
        assetBase = session().money(financial.get().assetBaseMinorUnits().getAsLong());
      }
      if (financial.get().sharesOutstandingUnits().isPresent()) {
        shares = Long.toString(financial.get().sharesOutstandingUnits().getAsLong());
      }
    }
    String scale =
        session().label("sxb.ui.company.report.market_cap", "Market cap")
            + " "
            + marketCap
            + " · "
            + session().label("sxb.ui.company.report.asset_base", "Asset base")
            + " "
            + assetBase
            + " · "
            + session().label("sxb.ui.company.report.shares", "Shares")
            + " "
            + shares;
    int coveredMarkets = company.coveredMarketIds().size();
    int missingMarkets = company.missingMarketIds().size();
    String markets =
        session().label("sxb.ui.company.report.market_unit", "Markets covered")
            + ": "
            + coveredMarkets
            + (missingMarkets > 0
                ? " · "
                    + session()
                        .label("sxb.ui.company.report.missing_market_unit", "Missing markets")
                    + ": "
                    + missingMarkets
                : "");
    String coverage =
        BigDecimal.valueOf(company.coverage().ppm(), 4).stripTrailingZeros().toPlainString() + "%";
    String note =
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.company.report.note", "As of %s; unaudited snapshot."),
            StarsectorCampaignTime.gameDate(gameDay));
    CompanyNewsCopyV1.CopyV1 copy =
        CompanyNewsCopyV1.resolveReport(
            new CompanyNewsCopyV1.ReportRequestV1(
                periodType,
                company.identity().companyId() + "|" + periodCode,
                companyName,
                periodLabel,
                status,
                markets,
                coverage,
                scale,
                operations,
                note),
            session()::label);
    List<CompanyResearchContentV1.NewsHighlightV1> highlights =
        new ArrayList<CompanyResearchContentV1.NewsHighlightV1>();
    addNewsHighlight(highlights, companyName, companyColorArgb);
    addNewsHighlight(highlights, periodLabel, CompanyResearchContentV1.ToneV1.FOCUS);
    addNewsHighlight(highlights, status, tone);
    addNewsHighlight(highlights, coverage, CompanyResearchContentV1.ToneV1.INFO);
    return new CompanyResearchContentV1.NewsCardV1(
        "report-" + periodType.keySegment() + "-" + periodCode,
        StarsectorCampaignTime.gameDate(gameDay),
        copy.category(),
        copy.title(),
        copy.body(),
        periodLabel,
        status,
        tone,
        highlights);
  }

  /**
   * 解析单条新闻行的展示事实并渲染本地化模板。
   *
   * <p>当前条件没有匹配到公开信号时返回空：原始观察不是“新闻方向”，不得伪造为事件。 历史条目分别从公司新闻档案的 `signalKind` 或 `lifecycleReason`
   * 取事实，不从正文反推。
   */
  CompanyResearchContentV1.NewsCardV1 companyNewsCard(
      CompanyNewsFeedV1.RowV1 feedRow, String companyName, int companyColorArgb) {
    String stableIdentity;
    String dayText;
    String marketName;
    String eventLabel;
    String biasText;
    String pressureText;
    CompanyNewsCopyV1.CategoryV1 category;
    CompanyResearchContentV1.ToneV1 tone;

    if (feedRow.kind() == CompanyNewsFeedV1.RowV1.KindV1.CURRENT_CONDITION) {
      Optional<PublicMarketSignalV1> signal = feedRow.signal();
      if (!signal.isPresent()) {
        return null;
      }
      long pressure = signal.get().effectivePressureDeltaBps().minorUnits();
      stableIdentity =
          "condition|"
              + feedRow.day()
              + "|"
              + feedRow.marketName()
              + "|"
              + feedRow.eventText()
              + "|"
              + signal.get().sourceHash();
      dayText = StarsectorCampaignTime.gameDate(feedRow.day());
      marketName = feedRow.marketName();
      eventLabel = feedRow.eventText();
      biasText = companySignalDirectionText(pressure);
      pressureText = archivedSignalPressureText(pressure);
      category = companyNewsCategory(signal.get().kind());
      tone = companyDirectionTone(pressure);
    } else if (feedRow.kind() == CompanyNewsFeedV1.RowV1.KindV1.ARCHIVED_SIGNAL) {
      CompanyNewsArchiveEntryV1 entry = feedRow.archiveEntry().get();
      long pressure = entry.effectivePressureDeltaBps().getAsLong();
      stableIdentity = entry.entryId();
      dayText = StarsectorCampaignTime.gameDate(entry.gameDay());
      marketName = companyNewsMarketName(entry);
      eventLabel = companySignalKindText(entry.signalKind().get());
      biasText = companySignalDirectionText(pressure);
      pressureText = archivedSignalPressureText(pressure);
      category = companyNewsCategory(entry.signalKind().get());
      tone = companyDirectionTone(pressure);
    } else if (feedRow.kind() == CompanyNewsFeedV1.RowV1.KindV1.LIFECYCLE_EVENT) {
      CompanyNewsArchiveEntryV1 entry = feedRow.archiveEntry().get();
      stableIdentity = entry.entryId();
      dayText = StarsectorCampaignTime.gameDate(entry.gameDay());
      marketName = session().label("sxb.ui.company.news_corporate_filings", "corporate filings");
      eventLabel = companyLifecycleNewsText(entry.lifecycleReason().get());
      biasText = session().label("sxb.ui.company.news_neutral", "Neutral");
      pressureText = "-";
      category = CompanyNewsCopyV1.CategoryV1.CORPORATE;
      tone = CompanyResearchContentV1.ToneV1.INFO;
    } else {
      PublicMarketSignalV1 signal = feedRow.signal().get();
      long pressure = signal.effectivePressureDeltaBps().minorUnits();
      stableIdentity = signal.sourceHash();
      dayText = StarsectorCampaignTime.gameDate(feedRow.day());
      marketName = feedRow.marketName();
      eventLabel = companySignalKindText(signal.kind());
      biasText = companySignalDirectionText(pressure);
      pressureText = companySignalPressureText(signal);
      category = companyNewsCategory(signal.kind());
      tone = companyDirectionTone(pressure);
    }

    // 生命周期事件没有模型压力值；正文使用自然语言占位，底部元信息仍保持简洁的短横线。
    String pressureForCopy =
        "-".equals(pressureText)
            ? session().label("sxb.ui.company.news_pressure_na", "n/a")
            : pressureText;
    CompanyNewsCopyV1.CopyV1 copy =
        CompanyNewsCopyV1.resolve(
            new CompanyNewsCopyV1.RequestV1(
                category,
                stableIdentity,
                companyName,
                marketName,
                eventLabel,
                biasText,
                pressureForCopy),
            session()::label);
    List<CompanyResearchContentV1.NewsHighlightV1> highlights =
        new ArrayList<CompanyResearchContentV1.NewsHighlightV1>();
    addNewsHighlight(highlights, companyName, companyColorArgb);
    addNewsHighlight(highlights, marketName, CompanyResearchContentV1.ToneV1.INFO);
    addNewsHighlight(highlights, eventLabel, CompanyResearchContentV1.ToneV1.TEXT);
    addNewsHighlight(highlights, biasText, tone);
    if (!"-".equals(pressureText)) {
      addNewsHighlight(highlights, pressureText, tone);
    }
    String rowId = companyNewsRowId(feedRow);
    return new CompanyResearchContentV1.NewsCardV1(
        rowId,
        dayText,
        copy.category(),
        copy.title(),
        copy.body(),
        marketName,
        biasText + (("-".equals(pressureText)) ? "" : " " + pressureText),
        tone,
        highlights);
  }

  /** 登记一个精确子串高亮；同一文本重复出现时保留首个语义，避免绘制阶段产生歧义。 */
  private static void addNewsHighlight(
      List<CompanyResearchContentV1.NewsHighlightV1> highlights,
      String text,
      CompanyResearchContentV1.ToneV1 tone) {
    if (text == null || text.trim().isEmpty()) {
      return;
    }
    String checked = text.trim();
    for (CompanyResearchContentV1.NewsHighlightV1 existing : highlights) {
      if (existing.text().equals(checked)) {
        return;
      }
    }
    highlights.add(new CompanyResearchContentV1.NewsHighlightV1(checked, tone));
  }

  /** 登记携带公司识别色的精确子串高亮。 */
  private static void addNewsHighlight(
      List<CompanyResearchContentV1.NewsHighlightV1> highlights, String text, int colorArgb) {
    if (text == null || text.trim().isEmpty() || (colorArgb >>> 24) == 0) {
      return;
    }
    String checked = text.trim();
    for (CompanyResearchContentV1.NewsHighlightV1 existing : highlights) {
      if (existing.text().equals(checked)) {
        return;
      }
    }
    highlights.add(new CompanyResearchContentV1.NewsHighlightV1(checked, colorArgb));
  }

  String companyNewsRowId(CompanyNewsFeedV1.RowV1 row) {
    if (row.kind() == CompanyNewsFeedV1.RowV1.KindV1.CURRENT_CONDITION) {
      return "condition-" + row.day() + "-" + row.marketName();
    }
    if (row.archiveEntry().isPresent()) {
      return "archive-" + row.archiveEntry().get().entryId();
    }
    return "signal-" + row.signal().get().sourceHash();
  }

  String companyNewsMarketName(CompanyNewsArchiveEntryV1 entry) {
    return entry.marketId().isPresent()
        ? economyMarketName(entry.marketId().get())
        : session().label("sxb.ui.company.market_name_unavailable", "Market details unavailable");
  }

  CompanyNewsCopyV1.CategoryV1 companyNewsCategory(PublicMarketSignalKindV1 kind) {
    switch (kind) {
      case MARKET_RECOVERY:
      case INDUSTRY_ONLINE:
      case INDUSTRY_UPGRADED:
      case COLONY_ESTABLISHED:
      case MARKET_UPGRADED:
      case STATION_ADDED:
      case GATEWAY_OPENED:
      case TERRAFORMING_COMPLETED:
        return CompanyNewsCopyV1.CategoryV1.OPERATIONS;
      case MARKET_STRESS:
      case INDUSTRY_DISRUPTION:
      case INDUSTRY_OFFLINE:
      case COMMODITY_DEFICIT:
      case CAMPAIGN_EVENT:
      case FACTION_HOSTILITY:
      case COLONY_LOST:
      case MARKET_DOWNGRADED:
      case STATION_REMOVED:
        return CompanyNewsCopyV1.CategoryV1.RISK;
      case COMMODITY_EXCESS:
      default:
        return CompanyNewsCopyV1.CategoryV1.MARKET;
    }
  }

  CompanyNewsCopyV1.CategoryV1 companyNewsCategory(String persistedKind) {
    try {
      return companyNewsCategory(PublicMarketSignalKindV1.valueOf(persistedKind));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "unsupported persisted public market signal kind: " + persistedKind, failure);
    }
  }

  CompanyResearchContentV1 companyUnavailableContent(String message) {
    return companyResearchContent(
        java.util.Arrays.<CompanyResearchContentV1.BlockV1>asList(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                session()
                    .label(
                        session().companyResearchSection.labelKey(),
                        session().companyResearchSection.fallbackLabel())
                    .toUpperCase(Locale.ROOT)),
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.MUTED,
                message)),
        null);
  }

  CompanyResearchContentV1 companyResearchContent(
      List<CompanyResearchContentV1.BlockV1> blocks, CompanyResearchContentV1.PagerV1 pager) {
    List<String> labels = COMPANY_RESEARCH_TABS.labels(session()::label);
    return new CompanyResearchContentV1(
        labels, session().companyResearchSection.index(), blocks, pager);
  }

  static CompanyResearchContentV1.TextBlockV1 companyText(
      CompanyResearchContentV1.TextRoleV1 role, CompanyResearchContentV1.ToneV1 tone, String text) {
    return CompanyResearchContentV1.text(role, tone, text);
  }

  static CompanyResearchContentV1.ColumnV1 companyColumn(
      String header, float weight, int minimumWidth, UiTextAlignment alignment) {
    return new CompanyResearchContentV1.ColumnV1(header, weight, minimumWidth, alignment);
  }

  static CompanyResearchContentV1.ColumnV1 companyColumn(
      String header,
      float weight,
      int minimumWidth,
      UiTextAlignment alignment,
      boolean semanticColor) {
    return new CompanyResearchContentV1.ColumnV1(
        header, weight, minimumWidth, alignment, semanticColor);
  }

  static CompanyResearchContentV1.TableBlockV1 companyTable(
      String title,
      List<CompanyResearchContentV1.ColumnV1> columns,
      List<CompanyResearchContentV1.RowV1> rows) {
    return CompanyResearchContentV1.table(title, columns, rows);
  }

  CompanyResearchContentV1.SignalBalanceBlockV1 companySignalBalanceBlock(
      FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1.SignalBalanceV1> balanceOptional =
        session().companySignalBalanceForDisplay(market);
    long bullishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bullishWeightRaw() : 0L;
    long bearishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bearishWeightRaw() : 0L;
    return CompanyResearchContentV1.signalBalance(bullishWeight, bearishWeight);
  }

  TradingFormContentV1.SignalBalanceBlockV1 tradingSignalBalanceBlock(
      FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1.SignalBalanceV1> balanceOptional =
        session().companySignalBalanceForDisplay(market);
    long bullishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bullishWeightRaw() : 0L;
    long bearishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bearishWeightRaw() : 0L;
    return TradingFormContentV1.signalBalance(bullishWeight, bearishWeight);
  }

  CompanyResearchContentV1.TableBlockV1 companyFundamentalDriversTable(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session().companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    if (operatingResult.isPresent()) {
      CompanyFinancialProjectionReadViewV1 value = financial.get();
      long result = operatingResult.getAsLong();
      String coverage =
          value.income().presentSourceCount()
              + "/"
              + value.income().sourceCount()
              + " "
              + session().label("sxb.ui.company.sources", "sources");
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "operating-flash",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.operating_flash", "Operating flash"),
                  companySignalDirectionText(result),
                  session().signedMoney(result),
                  session().label("sxb.ui.company.income", "Operating income")
                      + " "
                      + financialMetricText(value.income())
                      + " · "
                      + session().label("sxb.ui.company.upkeep", "Operating upkeep")
                      + " "
                      + financialMetricText(value.upkeep())
                      + " · "
                      + coverage),
              companyDirectionTone(result)));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "operating-flash",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.operating_flash", "Operating flash"),
                  session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                  notAvailable,
                  session()
                      .label(
                          "sxb.ui.company.operating_incomplete",
                          "Income or upkeep coverage is incomplete; operating direction is "
                              + "unavailable.")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    if (valuation.isPresent()) {
      CompanyValuationGapReadViewV1 gap = valuation.get();
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  companySignalDirectionText(gap.valuationGapPpm()),
                  valuationPercentText(gap.valuationGapPpm()),
                  session().label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                      + " "
                      + TradingTerminalSessionController.priceText(gap.fundamentalReferencePrice())
                      + " · "
                      + session().label("sxb.ui.company.day_convergence", "1-day pull")
                      + " "
                      + valuationPercentText(gap.oneDayConvergenceMovePpm())),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                  notAvailable,
                  session()
                      .label(
                          "sxb.ui.company.signal_balance_valuation_unavailable",
                          "Valuation unavailable")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    return companyTable(
        session()
            .label("sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS"),
        java.util.Arrays.asList(
            companyColumn(
                session().label("sxb.ui.company.news_type", "EVENT"),
                0.16f,
                72,
                UiTextAlignment.LEFT),
            companyColumn(
                session().label("sxb.ui.company.news_direction", "BIAS"),
                0.12f,
                60,
                UiTextAlignment.LEFT),
            companyColumn(
                session().label("sxb.ui.company.financial_value", "VALUE"),
                0.20f,
                90,
                UiTextAlignment.RIGHT),
            companyColumn(
                session().label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                0.52f,
                200,
                UiTextAlignment.LEFT)),
        rows);
  }

  String companyFundamentalSummaryLine(String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session().companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    String operating =
        session().label("sxb.ui.company.operating_flash", "Operating flash")
            + " "
            + (operatingResult.isPresent()
                ? companySignalDirectionText(operatingResult.getAsLong())
                    + " ("
                    + session().signedMoney(operatingResult.getAsLong())
                    + ")"
                : session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
    String valuationText =
        session().label("sxb.ui.company.valuation_signal", "Valuation gap")
            + " "
            + (valuation.isPresent()
                ? companySignalDirectionText(valuation.get().valuationGapPpm())
                    + " ("
                    + valuationPercentText(valuation.get().valuationGapPpm())
                    + ", "
                    + session()
                        .label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                    + " "
                    + TradingTerminalSessionController.priceText(
                        valuation.get().fundamentalReferencePrice())
                    + ", "
                    + session().label("sxb.ui.company.day_convergence", "1-day pull")
                    + " "
                    + valuationPercentText(valuation.get().oneDayConvergenceMovePpm())
                    + ")"
                : session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
    return operating + "   " + valuationText;
  }

  String companyFundamentalCompactLine(String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session().companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    return session().label("sxb.ui.company.operating_flash", "Operating flash")
        + " "
        + (operatingResult.isPresent()
            ? companySignalDirectionText(operatingResult.getAsLong())
                + " "
                + session().signedMoney(operatingResult.getAsLong())
            : session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"))
        + "   "
        + session().label("sxb.ui.company.valuation_signal", "Valuation gap")
        + " "
        + (valuation.isPresent()
            ? companySignalDirectionText(valuation.get().valuationGapPpm())
                + " "
                + valuationPercentText(valuation.get().valuationGapPpm())
            : session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
  }

  String companySignalDirectionText(long signedModelValue) {
    if (signedModelValue > 0L) {
      return session().label("sxb.ui.company.news_bullish", "Bullish");
    }
    if (signedModelValue < 0L) {
      return session().label("sxb.ui.company.news_bearish", "Bearish");
    }
    return session().label("sxb.ui.company.news_neutral", "Neutral");
  }

  CompanyResearchContentV1.ToneV1 companyDirectionTone(long signedModelValue) {
    if (signedModelValue > 0L) {
      return CompanyResearchContentV1.ToneV1.POSITIVE;
    }
    if (signedModelValue < 0L) {
      return CompanyResearchContentV1.ToneV1.NEGATIVE;
    }
    return CompanyResearchContentV1.ToneV1.MUTED;
  }

  String valuationPercentText(long valuationPpm) {
    BigDecimal percent = BigDecimal.valueOf(valuationPpm, 4).stripTrailingZeros();
    String sign = percent.signum() > 0 ? "+" : "";
    return sign + percent.toPlainString() + "%";
  }

  String companyOperatingMetricsText(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    String marketCap =
        financial.isPresent() && financial.get().marketCapMinorUnits().isPresent()
            ? session().money(financial.get().marketCapMinorUnits().getAsLong())
            : session().companyMarketCapText(instrumentId, market);
    String assetEstimate =
        financial.isPresent() && financial.get().assetBaseMinorUnits().isPresent()
            ? session().money(financial.get().assetBaseMinorUnits().getAsLong())
            : notAvailable;
    String monthlyIncome =
        financial.isPresent() ? financialMetricText(financial.get().income()) : notAvailable;
    return session().label("sxb.ui.company.market_cap", "Market cap")
        + " "
        + marketCap
        + "   "
        + session().label("sxb.ui.company.asset_proxy", "Company assets (est.)")
        + " "
        + assetEstimate
        + "   "
        + session().label("sxb.ui.company.economic_flow", "Monthly operating income (est.)")
        + " "
        + monthlyIncome
        + "   "
        + session().label("sxb.ui.company.covered_markets", "Covered markets")
        + " "
        + state.coveredMarketIds().size();
  }

  String companyObservationText(CompanyLifecycleStateV1 state) {
    return session().label("sxb.ui.company.last_observation", "LAST OBSERVATION")
        + " "
        + (state.lastValidObservationGameDay() < 0L
            ? session().label("sxb.ui.company.not_available", "N/A")
            : session().label("sxb.ui.company.game_day", "Game date")
                + " "
                + StarsectorCampaignTime.gameDate(state.lastValidObservationGameDay()))
        + "   "
        + session().label("sxb.ui.company.blockers", "BLOCKERS")
        + " "
        + companyBlockerSummary(state);
  }

  ReadOnlyDataContentV1 readOnlyUnavailableContent(String message) {
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        Collections.<ReadOnlyDataContentV1.BlockV1>singletonList(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                message)),
        null);
  }

  ReadOnlyDataContentV1 ordersPageContent(CommittedSnapshotV1 snapshot) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    List<ReadOnlyDataContentV1.ActionV1> toolbar = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            (session().terminalOrderHistory
                    ? session().label("sxb.ui.orders.history_title", "ORDER HISTORY")
                    : session().label("sxb.ui.orders.section", "WORKING ORDERS"))
                .toUpperCase(Locale.ROOT)));
    toolbar.add(
        readOnlyAction(
            "order-view",
            session().label("sxb.ui.orders.view", "VIEW")
                + ": "
                + (session().terminalOrderHistory
                    ? session().label("sxb.ui.orders.history", "HISTORY")
                    : session().label("sxb.ui.orders.active", "ACTIVE"))
                + "  >",
            true,
            session().terminalOrderHistory,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_HISTORY_TOGGLE)));
    if (!session().terminalOrderHistory) {
      toolbar.add(
          readOnlyAction(
              "order-filter",
              session().label("sxb.ui.orders.filter", "FILTER")
                  + ": "
                  + session().orderFilterText()
                  + "  >",
              true,
              session().orderFilter != OrderFilter.ALL,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_FILTER_CYCLE)));
    }
    List<OrderReadViewV1> filtered = session().filteredOrders(snapshot);
    session().ensureSelectedOrder(snapshot, filtered);
    List<OrderReadViewV1> visible = filtered;
    if (visible.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().terminalOrderHistory
                  ? session()
                      .label("sxb.ui.orders.history_empty", "No terminal orders are available.")
                  : session()
                      .label(
                          "sxb.ui.orders.filter_empty",
                          "No working orders match this status filter.")));
    } else {
      List<ReadOnlyDataContentV1.ColumnV1> columns =
          java.util.Arrays.asList(
              readOnlyColumn(
                  session().label("sxb.ui.ticket.side", "SIDE"), 0.08f, 52, UiTextAlignment.LEFT),
              readOnlyColumn(
                  session().label("sxb.ui.orders.limit", "TYPE"), 0.12f, 66, UiTextAlignment.LEFT),
              readOnlyColumn(
                  session().label("sxb.ui.account.company", "COMPANY"),
                  0.34f,
                  180,
                  UiTextAlignment.LEFT),
              readOnlyColumn(
                  session().label("sxb.ui.orders.quantity", "QTY"),
                  0.13f,
                  80,
                  UiTextAlignment.RIGHT),
              readOnlyColumn(
                  session().label("sxb.ui.orders.trigger", "PRICE"),
                  0.13f,
                  80,
                  UiTextAlignment.RIGHT),
              readOnlyColumn(
                  session().label("sxb.ui.company.lifecycle_status", "STATUS"),
                  0.20f,
                  110,
                  UiTextAlignment.LEFT));
      List<ReadOnlyDataContentV1.RowV1> rows =
          new ArrayList<ReadOnlyDataContentV1.RowV1>(visible.size());
      for (OrderReadViewV1 view : visible) {
        OrderV2 order = view.order();
        String priceText =
            order.limitPrice().isPresent()
                ? TradingTerminalSessionController.priceText(order.limitPrice().get())
                : order.triggerPrice().isPresent()
                    ? TradingTerminalSessionController.priceText(order.triggerPrice().get())
                    : session().label("sxb.ui.orders.market", "MKT");
        ReadOnlyDataContentV1.ToneV1 tone =
            order.status().isTerminal()
                ? ReadOnlyDataContentV1.ToneV1.MUTED
                : order.side() == OrderSide.SELL
                    ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                    : ReadOnlyDataContentV1.ToneV1.POSITIVE;
        String companyName = session().instrumentDisplayName(order.instrumentId());
        rows.add(
            new ReadOnlyDataContentV1.RowV1(
                order.orderId(),
                java.util.Arrays.asList(
                    session().sideText(order.side()),
                    session().orderTypeText(order.orderType())
                        + session().orderExecutionSuffix(order),
                    companyName,
                    order.remainingQuantity().units() + "/" + order.requestedQuantity().units(),
                    priceText,
                    session().orderStatusText(order.status())),
                tone,
                2,
                companyName,
                session().companyNameColor(order.instrumentId())));
      }
      blocks.add(
          readOnlyTable(
              "",
              columns,
              rows,
              session().selectedOrderId,
              (row, index) ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_SELECT_ORDER_PREFIX + row.rowId())));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(), 0, null, toolbar, blocks, null);
  }

  /**
   * 构造独立观景台工作区内容。
   *
   * <p>顶部只保留一行真实账户/风险指标和简短状态说明，正文其余空间交给透明舷窗开口。这样观景台 既不是空页面，也不会把业务表格或大段解释性文本重新堆回舷窗上。
   */
  ReadOnlyDataContentV1 portholePageContent(CommittedSnapshotV1 snapshot) {
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    String netAssets =
        context != null && context.hasNetAssets
            ? session().money(context.netAssetsMinorUnits)
            : "-";
    List<ReadOnlyDataContentV1.MetricV1> metrics =
        Arrays.asList(
            new ReadOnlyDataContentV1.MetricV1(
                session().label("sxb.ui.account.net_assets", "Net assets"),
                netAssets,
                ReadOnlyDataContentV1.ToneV1.FOCUS),
            new ReadOnlyDataContentV1.MetricV1(
                session().label("sxb.ui.runtime.cash_balance", "Cash balance"),
                session().money(snapshot.account().cashFree().minorUnits()),
                ReadOnlyDataContentV1.ToneV1.INFO),
            new ReadOnlyDataContentV1.MetricV1(
                session().label("sxb.ui.runtime.positions", "Positions"),
                Integer.toString(snapshot.positionLots().size()),
                ReadOnlyDataContentV1.ToneV1.TEXT),
            new ReadOnlyDataContentV1.MetricV1(
                session().label("sxb.ui.runtime.risk", "Risk"),
                session().riskStateText(snapshot),
                readOnlyRiskTone(context)));
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(ReadOnlyDataContentV1.metrics("", metrics));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.porthole.caption", "Live view from the current system")));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  ReadOnlyDataContentV1 accountPageContent(CommittedSnapshotV1 snapshot, int viewportHeight) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.account.positions", "POSITIONS").toUpperCase(Locale.ROOT)));
    AccountUnrealizedPnlReadViewV1 pnlSummary = accountUnrealizedPnlSummary(snapshot);
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            accountUnrealizedPnlTone(pnlSummary),
            accountUnrealizedPnlSummaryText(pnlSummary)));
    List<ReadOnlyDataContentV1.RowV1> positionRows = accountPositionRows(pnlSummary, presenter);
    if (positionRows.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.account.no_positions", "No open positions.")));
    } else {
      blocks.add(readOnlyTable("", accountPositionColumns(), positionRows, "", null));
    }
    appendAccountRiskBlocks(blocks, snapshot);
    ReadOnlyDataContentV1 activity = accountActivityContent(snapshot, viewportHeight);
    blocks.addAll(activity.blocks());
    return new ReadOnlyDataContentV1(
        activity.tabLabels(),
        activity.selectedTabIndex(),
        activity.tabListener(),
        activity.toolbarActions(),
        blocks,
        activity.pager());
  }

  ReadOnlyDataContentV1 accountActivityContent(CommittedSnapshotV1 snapshot, int viewportHeight) {
    List<AccountActivityModeV1> modes = ACCOUNT_ACTIVITY_TABS.tabs();
    List<String> labels = ACCOUNT_ACTIVITY_TABS.labels(session()::label);
    int selectedIndex = ACCOUNT_ACTIVITY_TABS.selectedIndex(session().accountActivityMode);
    int capacity = accountActivityCapacity(viewportHeight);
    AccountActivityModeV1 mode = session().accountActivityMode;
    // 枚举 switch 表达式由编译器强制穷尽；新增模式必须提供正文投影，不能静默落入成交分支。
    AccountActivityBodyV1 body =
        switch (mode) {
          case CALENDAR -> accountCalendarBody(snapshot);
          case LEDGER -> accountLedgerBody(snapshot, capacity);
          case RISK -> accountRiskBody(snapshot, capacity);
          case FILLS -> accountFillBody(snapshot, capacity);
        };
    ReadOnlyDataContentV1.PagerV1 pager = null;
    if (mode.paged()) {
      int pages = Math.max(1, TradingListWindowV1.pageCount(body.itemCount, Math.max(1, capacity)));
      session().accountActivityPage =
          Math.max(0, Math.min(session().accountActivityPage, pages - 1));
      pager =
          new ReadOnlyDataContentV1.PagerV1(
              session().label("sxb.ui.account.activity.page", "PAGE")
                  + " "
                  + (session().accountActivityPage + 1)
                  + "/"
                  + pages,
              "<",
              ">",
              session().accountActivityPage > 0,
              session().accountActivityPage + 1 < pages,
              () ->
                  buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREVIOUS),
              () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_NEXT));
    }
    return new ReadOnlyDataContentV1(
        labels,
        selectedIndex,
        index ->
            buttonPressed(
                ACCOUNT_ACTIVITY_TABS.routeId(
                    TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREFIX,
                    modes.get(index))),
        body.toolbarActions,
        body.blocks,
        pager);
  }

  /** 构造账户日历模式的完整正文与工具栏，不改变账本或业务状态。 */
  AccountActivityBodyV1 accountCalendarBody(CommittedSnapshotV1 snapshot) {
    return new AccountActivityBodyV1(1, accountCalendarToolbar(), accountCalendarBlocks(snapshot));
  }

  /**
   * 构造账本流水模式的分页正文。
   *
   * <p>这里只对 Rust 已提交账本事件做当前页切片和显示格式化；完整集合与合计仍来自同一个 committed 快照，页码在生成 pager 时再按真实页数夹紧。
   */
  AccountActivityBodyV1 accountLedgerBody(CommittedSnapshotV1 snapshot, int capacity) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    int itemCount = snapshot.account().recentLedgerEvents().size();
    if (itemCount == 0) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session()
                  .label("sxb.ui.account.activity.no_ledger", "No committed account movements.")));
    } else {
      for (AccountLedgerEventV1 event :
          TradingListWindowV1.page(
              snapshot.account().recentLedgerEvents(), session().accountActivityPage, capacity)) {
        String line = ledgerEventText(event);
        if (event.instrumentId() == null) {
          blocks.add(
              readOnlyText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  ReadOnlyDataContentV1.ToneV1.TEXT,
                  line));
        } else {
          blocks.add(
              ReadOnlyDataContentV1.highlightedText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  ReadOnlyDataContentV1.ToneV1.TEXT,
                  line,
                  session().instrumentDisplayName(event.instrumentId()),
                  session().companyNameColor(event.instrumentId())));
        }
      }
    }
    return new AccountActivityBodyV1(
        itemCount, Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(), blocks);
  }

  /**
   * 构造风险事件时间线的当前页正文。
   *
   * <p>事件总数与事件顺序由 Rust 风险投影决定，本方法只把当前页事件转成带语义色的 retained 文案， 不在 Java 侧重新推导风险等级。
   */
  AccountActivityBodyV1 accountRiskBody(CommittedSnapshotV1 snapshot, int capacity) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    RiskEventTimelineViewV1 timeline = session().riskTimeline(snapshot);
    int itemCount = timeline.events().size();
    if (itemCount == 0) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.account.activity.no_risk", "No committed risk events.")));
    } else {
      for (RiskEventTimelineViewV1.EventV1 event :
          TradingListWindowV1.page(timeline.events(), session().accountActivityPage, capacity)) {
        String companyName =
            event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET && !event.detail().isEmpty()
                ? session().instrumentDisplayName(event.detail())
                : "";
        String line =
            session().riskEventKindText(event.kind())
                + "  "
                + session().riskEventSeverityText(event.severity())
                + "  "
                + session().label("sxb.ui.orders.fill_tick", "TICK")
                + " "
                + event.tick();
        if (companyName.isEmpty()) {
          blocks.add(
              readOnlyText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  readOnlyRiskEventTone(event.severity()),
                  line));
        } else {
          blocks.add(
              ReadOnlyDataContentV1.highlightedText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  readOnlyRiskEventTone(event.severity()),
                  line + "  " + companyName,
                  companyName,
                  session().companyNameColor(event.detail())));
        }
      }
    }
    return new AccountActivityBodyV1(
        itemCount, Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(), blocks);
  }

  /** 构造最近成交模式的当前页表格；显示顺序反转只影响呈现，不改写快照中的成交记录。 */
  AccountActivityBodyV1 accountFillBody(CommittedSnapshotV1 snapshot, int capacity) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    List<CashTradingAccountReadViewV1.FillV1> fills =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>(snapshot.account().recentFills());
    Collections.reverse(fills);
    int itemCount = fills.size();
    if (itemCount == 0) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.orders.no_fills", "No fills in this session.")));
    } else {
      blocks.add(
          readOnlyTable(
              "",
              fillColumns(),
              fillRows(TradingListWindowV1.page(fills, session().accountActivityPage, capacity)),
              "",
              null));
    }
    return new AccountActivityBodyV1(
        itemCount, Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(), blocks);
  }

  /**
   * 把日历窗口夹紧到真实存在的游戏月份，禁止进入未来或负周期。
   *
   * <p>首次进入时对齐当前游戏日；若用户正在查看旧月份则保留，不会因每日刷新擅自杀回当月。
   */
  void normalizeAccountCalendarWindow(long today) {
    AccountCalendarWindowV1 window =
        AccountCalendarWindowV1.normalize(
            session().accountCalendarCycle,
            session().accountCalendarMonth,
            session().accountCalendarSelectedDay,
            today);
    session().accountCalendarCycle = window.cycle();
    session().accountCalendarMonth = window.month();
    session().accountCalendarSelectedDay = window.selectedDay();
  }

  List<ReadOnlyDataContentV1.ActionV1> accountCalendarToolbar() {
    long today = session().accountCalendarToday();
    AccountCalendarWindowV1 window =
        AccountCalendarWindowV1.normalize(
            session().accountCalendarCycle,
            session().accountCalendarMonth,
            session().accountCalendarSelectedDay,
            today);
    session().accountCalendarCycle = window.cycle();
    session().accountCalendarMonth = window.month();
    session().accountCalendarSelectedDay = window.selectedDay();
    boolean previousEnabled = window.canShiftPrevious();
    boolean nextEnabled = window.canShiftNext(today);
    List<ReadOnlyDataContentV1.ActionV1> actions = new ArrayList<ReadOnlyDataContentV1.ActionV1>(2);
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "account-calendar-previous",
            "<",
            previousEnabled,
            false,
            () ->
                buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_PREVIOUS)));
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "account-calendar-next",
            ">",
            nextEnabled,
            false,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_NEXT)));
    return actions;
  }

  List<ReadOnlyDataContentV1.BlockV1> accountCalendarBlocks(CommittedSnapshotV1 snapshot) {
    long today = session().accountCalendarToday();
    normalizeAccountCalendarWindow(today);
    long monthStart =
        Math.addExact(
            Math.multiplyExact(session().accountCalendarCycle, 360L),
            (long) (session().accountCalendarMonth - 1) * 30L);
    long monthEnd = Math.addExact(monthStart, 30L);
    long selectedDay = session().accountCalendarSelectedDay;
    if (selectedDay == Long.MIN_VALUE) {
      if (today >= monthStart && today < monthEnd) {
        selectedDay = today;
      } else {
        for (AccountDailyHistoryEntryV1 entry : snapshot.account().dailyHistory()) {
          if (entry.gameDay() >= monthStart && entry.gameDay() < monthEnd) {
            selectedDay = entry.gameDay();
            break;
          }
        }
      }
      if (selectedDay == Long.MIN_VALUE) {
        selectedDay = monthStart;
      }
      session().accountCalendarSelectedDay = selectedDay;
    }
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>(4);
    String format = session().label("sxb.ui.account.calendar.month_title", "%s 年 %s 月");
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            String.format(
                Locale.ROOT,
                format,
                session().accountCalendarCycle,
                session().accountCalendarMonth)));
    long monthRealized = 0L;
    long monthDividend = 0L;
    long monthExpense = 0L;
    for (AccountDailyHistoryEntryV1 entry : snapshot.account().dailyHistory()) {
      if (entry.gameDay() < monthStart || entry.gameDay() >= monthEnd) {
        continue;
      }
      // 仅汇总 Rust 已提交账本的展示增量；checked 失败即拒绝构造，不回绕或静默截断。
      monthRealized = Math.addExact(monthRealized, entry.realizedPnlMinorDelta());
      monthDividend = Math.addExact(monthDividend, entry.dividendIncomeMinorDelta());
      monthExpense = Math.addExact(monthExpense, entry.expenseMinorDelta());
    }
    long monthNet = Math.subtractExact(Math.addExact(monthRealized, monthDividend), monthExpense);
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            "",
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.account.calendar.net", "Net"),
                    session().signedMoney(monthNet),
                    dailyHistoryNetTone(monthNet)),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.account.calendar.realized", "Realized"),
                    session().signedMoney(monthRealized),
                    dailyHistoryNetTone(monthRealized)),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.account.calendar.dividend", "Dividend"),
                    session().signedMoney(monthDividend),
                    dailyHistoryNetTone(monthDividend)),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.account.calendar.expense", "Fees"),
                    session().money(monthExpense),
                    ReadOnlyDataContentV1.ToneV1.WARNING))));
    AccountDailyHistoryEntryV1 selectedEntry =
        accountDailyHistoryEntry(snapshot, session().accountCalendarSelectedDay);
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            selectedEntry == null
                ? ReadOnlyDataContentV1.ToneV1.MUTED
                : dailyHistoryTone(selectedEntry),
            accountCalendarSelectedDayText(session().accountCalendarSelectedDay, selectedEntry)));
    List<ReadOnlyDataContentV1.CalendarDayV1> days =
        new ArrayList<ReadOnlyDataContentV1.CalendarDayV1>(30);
    for (int dayOfMonth = 1; dayOfMonth <= 30; dayOfMonth++) {
      long gameDay = monthStart + dayOfMonth - 1L;
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, gameDay);
      String amount = entry == null ? "--" : session().signedMoney(entry.netPnlMinorDelta());
      String label = String.format(Locale.ROOT, "%02d\n%s", dayOfMonth, amount);
      final long cellGameDay = gameDay;
      days.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              dayOfMonth,
              label,
              dailyHistoryTone(entry),
              today >= 0L && gameDay <= today,
              gameDay == session().accountCalendarSelectedDay,
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_DAY_PREFIX
                          + cellGameDay)));
    }
    blocks.add(ReadOnlyDataContentV1.calendar("", days));
    return blocks;
  }

  AccountDailyHistoryEntryV1 accountDailyHistoryEntry(CommittedSnapshotV1 snapshot, long gameDay) {
    for (AccountDailyHistoryEntryV1 entry : snapshot.account().dailyHistory()) {
      if (entry.gameDay() == gameDay) {
        return entry;
      }
    }
    return null;
  }

  static ReadOnlyDataContentV1.ToneV1 dailyHistoryTone(AccountDailyHistoryEntryV1 entry) {
    if (entry == null) {
      return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
    return dailyHistoryNetTone(entry.netPnlMinorDelta());
  }

  /** 把单个已格式化净额映射到语义色；零值为普通文本，不使用方向色。 */
  static ReadOnlyDataContentV1.ToneV1 dailyHistoryNetTone(long netPnlMinorDelta) {
    if (netPnlMinorDelta > 0L) {
      return ReadOnlyDataContentV1.ToneV1.POSITIVE;
    }
    if (netPnlMinorDelta < 0L) {
      return ReadOnlyDataContentV1.ToneV1.NEGATIVE;
    }
    return ReadOnlyDataContentV1.ToneV1.TEXT;
  }

  String accountCalendarSelectedDayText(long gameDay, AccountDailyHistoryEntryV1 entry) {
    String date = StarsectorCampaignTime.gameDate(gameDay);
    if (entry == null) {
      return date
          + "  "
          + session()
              .label(
                  "sxb.ui.account.calendar.no_activity",
                  "No committed account activity on this day.");
    }
    return date
        + "  "
        + session().label("sxb.ui.account.calendar.realized", "Realized")
        + " "
        + session().signedMoney(entry.realizedPnlMinorDelta())
        + "  "
        + session().label("sxb.ui.account.calendar.dividend", "Dividend")
        + " "
        + session().signedMoney(entry.dividendIncomeMinorDelta())
        + "  "
        + session().label("sxb.ui.account.calendar.expense", "Fees")
        + " "
        + session().signedMoney(entry.expenseMinorDelta())
        + "  "
        + session().label("sxb.ui.account.calendar.net", "Net")
        + " "
        + session().signedMoney(entry.netPnlMinorDelta())
        + "  "
        + session().label("sxb.ui.account.calendar.events", "Events")
        + " "
        + entry.eventCount();
  }

  ReadOnlyDataContentV1 staleInspectorContent(CommittedSnapshotV1 current) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            session().label("sxb.ui.runtime.stale_short", "LIVE DATA STALE / TRADING DISABLED")));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session()
                .label(
                    "sxb.ui.runtime.stale",
                    "Live data is temporarily unreadable. Trading is disabled; showing the last"
                        + " committed view.")));
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(current);
    if (selected.isPresent()) {
      FillStagedCommitMarketStateV1 market = selected.get();
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.TEXT,
              session().instrumentDisplayName(market.snapshot().instrumentId()),
              session().companyNameColor(market.snapshot().instrumentId())));
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.runtime.reference_price", "Reference price")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().cleanMark())
                  + "  "
                  + session().label("sxb.ui.runtime.bid", "Bid")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().bid())
                  + "  "
                  + session().label("sxb.ui.runtime.ask", "Ask")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().ask())));
    } else {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.order.no_market", "No committed market is available.")));
    }
    CashTradingAccountReadViewV1 account = current.account();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            session().label("sxb.ui.runtime.account", "Account")
                + "  "
                + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session().money(account.cashFree().minorUnits())
                + "  "
                + session().label("sxb.ui.runtime.reserved", "Reserved")
                + " "
                + session().money(account.orderReserved().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.runtime.position_value", "Position value")
                + " "
                + session().money(current.positionValueMinorUnits())
                + "  "
                + session().label("sxb.ui.runtime.positions", "Positions")
                + " "
                + current.positionLots().size()
                + "  "
                + session().label("sxb.ui.runtime.active_orders", "Active orders")
                + " "
                + current.activeOrders().size()));
    if (!selected.isPresent()) {
      return new ReadOnlyDataContentV1(
          Collections.<String>emptyList(),
          0,
          null,
          Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
          blocks,
          null);
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(current);
    PositionAggregateV1 position = presenter.positionAggregatesById.get(instrumentId);
    if (position != null
        && !position.overflow
        && position.signedUnits > 0L
        && position.signedCostMinor != Long.MIN_VALUE) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.INFO,
              session().label("sxb.ui.company.position_units", "Position")
                  + "  "
                  + position.signedUnits
                  + "  "
                  + session().label("sxb.ui.workstation.average_cost", "Average cost")
                  + " "
                  + position.averageCostText));
    }
    List<OrderReadViewV1> active = new ArrayList<OrderReadViewV1>();
    for (String orderId : presenter.selectedActiveOrderIds) {
      for (OrderReadViewV1 view : current.activeOrders()) {
        if (orderId.equals(view.order().orderId())) {
          active.add(view);
          break;
        }
      }
    }
    if (!active.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.SECTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.runtime.active_orders", "Active orders")));
      List<OrderReadViewV1> shown = TradingTerminalSessionController.limited(active, 3);
      for (OrderReadViewV1 view : shown) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.TEXT,
                session().orderStatusText(view.order().status())
                    + "  "
                    + session().orderTypeText(view.order().orderType())
                    + " "
                    + session().sideText(view.order().side())
                    + " "
                    + view.order().remainingQuantity().units()));
      }
      if (active.size() > shown.size()) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                session().label("sxb.ui.risk.more", "More")
                    + " +"
                    + (active.size() - shown.size())));
      }
    }
    List<CashTradingAccountReadViewV1.FillV1> fills =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : current.account().recentFills()) {
      if (instrumentId.equals(fill.instrumentId())) {
        fills.add(fill);
      }
    }
    if (!fills.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.SECTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session().label("sxb.ui.orders.fills", "Fills")));
      List<CashTradingAccountReadViewV1.FillV1> recent = TradingListWindowV1.latestFirst(fills, 3);
      for (CashTradingAccountReadViewV1.FillV1 fill :
          TradingTerminalSessionController.limited(recent, 3)) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.TEXT,
                session().sideText(fill.side())
                    + " "
                    + fill.quantity().units()
                    + " @ "
                    + TradingTerminalSessionController.priceText(fill.fillPrice())));
      }
      if (fills.size() > recent.size()) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                session().label("sxb.ui.risk.more", "More")
                    + " +"
                    + (fills.size() - recent.size())));
      }
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  List<ReadOnlyDataContentV1.ColumnV1> accountPositionColumns() {
    return java.util.Arrays.asList(
        readOnlyColumn(
            session().label("sxb.ui.account.company", "COMPANY"), 0.22f, 120, UiTextAlignment.LEFT),
        readOnlyColumn(
            session().label("sxb.ui.orders.quantity", "QTY"), 0.10f, 54, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.position.entry", "AVG"), 0.12f, 70, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.workstation.last", "LAST"), 0.12f, 70, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.runtime.position_value", "VALUE"),
            0.18f,
            100,
            UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.position.pnl", "PNL"), 0.26f, 130, UiTextAlignment.RIGHT));
  }

  static AccountUnrealizedPnlReadViewV1 accountUnrealizedPnlSummary(CommittedSnapshotV1 snapshot) {
    return snapshot.account().unrealizedPnlSummary();
  }

  static ReadOnlyDataContentV1.ToneV1 accountUnrealizedPnlTone(
      AccountUnrealizedPnlReadViewV1 summary) {
    switch (summary.direction()) {
      case POSITIVE:
        return ReadOnlyDataContentV1.ToneV1.POSITIVE;
      case NEGATIVE:
        return ReadOnlyDataContentV1.ToneV1.NEGATIVE;
      case FLAT:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
      case UNAVAILABLE:
      default:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
    }
  }

  String accountUnrealizedPnlSummaryText(AccountUnrealizedPnlReadViewV1 summary) {
    String amount =
        summary.totalUnrealizedPnlMinorUnits().isPresent()
            ? session().signedMoney(summary.totalUnrealizedPnlMinorUnits().getAsLong())
            : "-";
    return session().label("sxb.ui.account.unrealized_pl", "Unrealized P&L")
        + "  "
        + amount
        + "  ("
        + summary.returnPercentText()
        + ")";
  }

  List<ReadOnlyDataContentV1.RowV1> accountPositionRows(
      AccountUnrealizedPnlReadViewV1 summary, SessionPresenterProjectionV1 presenter) {
    List<ReadOnlyDataContentV1.RowV1> rows = new ArrayList<ReadOnlyDataContentV1.RowV1>();
    for (AccountUnrealizedPnlReadViewV1.PositionV1 position : summary.positions()) {
      PositionAggregateV1 aggregate = presenter.positionAggregatesById.get(position.instrumentId());
      String average = aggregate == null ? "-" : aggregate.averageCostText;
      boolean valued = position.isComplete();
      long pnl = position.unrealizedPnlMinorUnits().orElse(0L);
      String companyName = session().instrumentDisplayName(position.instrumentId());
      ReadOnlyDataContentV1.ToneV1 tone =
          !valued
              ? ReadOnlyDataContentV1.ToneV1.MUTED
              : position.signedUnits().orElse(0L) < 0L
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : pnl < 0L
                      ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                      : pnl > 0L
                          ? ReadOnlyDataContentV1.ToneV1.POSITIVE
                          : ReadOnlyDataContentV1.ToneV1.TEXT;
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              position.instrumentId(),
              java.util.Arrays.asList(
                  companyName,
                  position.signedUnits().isPresent()
                      ? Long.toString(position.signedUnits().getAsLong())
                      : "-",
                  average,
                  position.lastMarkRaw().isPresent()
                      ? TradingTerminalSessionController.priceText(
                          Price.ofRaw(position.lastMarkRaw().getAsLong()))
                      : "-",
                  valued && position.marketValueMinorUnits().isPresent()
                      ? session().money(position.marketValueMinorUnits().getAsLong())
                      : "-",
                  valued ? session().signedMoney(pnl) : "-"),
              tone,
              0,
              companyName,
              session().companyNameColor(position.instrumentId())));
    }
    return rows;
  }

  void appendAccountRiskBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.risk.dashboard", "RISK & MARGIN").toUpperCase(Locale.ROOT)));
    Optional<RiskAccountProjectionReadViewV1> projectionOptional =
        session().riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.WARNING,
              session().label("sxb.ui.risk.unavailable", "Risk projection unavailable")));
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.WARNING,
              session().label("sxb.ui.risk.unavailable", "Risk snapshot unavailable")
                  + ": "
                  + session().riskUnavailableReasonText(projection.unavailableReason())));
      return;
    }
    StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            readOnlyRiskTone(session().sessionWorkstationContext(snapshot)),
            session().riskStatusText(risk.status())
                + "   "
                + session().label("sxb.ui.runtime.margin_ratio", "MARGIN")
                + " "
                + session().marginRatioText(session().sessionPresenterProjection(snapshot))
                + "   "
                + session().label("sxb.ui.risk.margin_equity", "EQUITY")
                + " "
                + session().money(risk.marginEquity().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.available_margin", "AVAILABLE")
                + " "
                + session().money(risk.availableMargin().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            session().label("sxb.ui.risk.gross_exposure", "GROSS")
                + " "
                + session().money(risk.grossExposure().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.net_exposure", "NET")
                + " "
                + session().money(risk.netExposure().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.initial_margin", "INITIAL")
                + " "
                + session().money(risk.initialMargin().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.maintenance_margin", "MAINTENANCE")
                + " "
                + session().money(risk.maintenanceMargin().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            risk.loan().isPositive() || risk.debt().isPositive() || risk.payable().isPositive()
                ? ReadOnlyDataContentV1.ToneV1.WARNING
                : ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.risk.loan", "LOAN")
                + " "
                + session().money(risk.loan().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.debt", "DEBT")
                + " "
                + session().money(risk.debt().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.payable", "PAYABLE")
                + " "
                + session().money(risk.payable().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.risk_buffer", "RISK BUFFER")
                + " "
                + session().money(risk.riskBuffer().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            projection.buyInRequiredContractCount() > 0L
                ? ReadOnlyDataContentV1.ToneV1.WARNING
                : ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.risk.recalled", "RECALLED")
                + " "
                + projection.recalledContractCount()
                + "   "
                + session().label("sxb.ui.risk.buy_in", "BUY-IN")
                + " "
                + projection.buyInRequiredContractCount()
                + "   "
                + session().label("sxb.ui.risk.active_orders", "RISK ORDERS")
                + " "
                + projection.activeRiskOrderCount()
                + "   "
                + session().label("sxb.ui.risk.breaker.title", "CIRCUIT BREAKERS")
                + " "
                + snapshot.circuitBreakerEvidence().size()));
  }

  List<ReadOnlyDataContentV1.ColumnV1> fillColumns() {
    return java.util.Arrays.asList(
        readOnlyColumn(
            session().label("sxb.ui.ticket.side", "SIDE"), 0.10f, 52, UiTextAlignment.LEFT),
        readOnlyColumn(
            session().label("sxb.ui.account.company", "COMPANY"), 0.32f, 130, UiTextAlignment.LEFT),
        readOnlyColumn(
            session().label("sxb.ui.orders.quantity", "QTY"), 0.12f, 56, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.orders.trigger", "PRICE"), 0.14f, 64, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.orders.fee", "FEE"), 0.14f, 64, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session().label("sxb.ui.position.pnl", "P&L"), 0.18f, 80, UiTextAlignment.RIGHT));
  }

  List<ReadOnlyDataContentV1.RowV1> fillRows(List<CashTradingAccountReadViewV1.FillV1> fills) {
    List<ReadOnlyDataContentV1.RowV1> rows =
        new ArrayList<ReadOnlyDataContentV1.RowV1>(fills.size());
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      String companyName = session().instrumentDisplayName(fill.instrumentId());
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              fill.fillId(),
              java.util.Arrays.asList(
                  session().sideText(fill.side()),
                  companyName,
                  Long.toString(fill.quantity().units()),
                  TradingTerminalSessionController.priceText(fill.fillPrice()),
                  session().optionalMoney(fill.feeMinorUnits()),
                  session().optionalSignedMoney(fill.realizedPnlMinorUnits())),
              fill.side() == OrderSide.SELL
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE,
              1,
              companyName,
              session().companyNameColor(fill.instrumentId())));
    }
    return rows;
  }

  static ReadOnlyDataContentV1.TextV1 readOnlyText(
      ReadOnlyDataContentV1.TextRoleV1 role, ReadOnlyDataContentV1.ToneV1 tone, String text) {
    return ReadOnlyDataContentV1.text(role, tone, text);
  }

  static ReadOnlyDataContentV1.TextV1 readOnlyText(
      ReadOnlyDataContentV1.TextRoleV1 role,
      ReadOnlyDataContentV1.ToneV1 tone,
      String text,
      int colorArgb) {
    return ReadOnlyDataContentV1.text(role, tone, text, colorArgb);
  }

  static ReadOnlyDataContentV1.ActionV1 readOnlyAction(
      String id, String label, boolean enabled, boolean selected, Runnable activation) {
    return new ReadOnlyDataContentV1.ActionV1(id, label, enabled, selected, activation);
  }

  static ReadOnlyDataContentV1.ColumnV1 readOnlyColumn(
      String header, float weight, int minimumWidth, UiTextAlignment alignment) {
    return new ReadOnlyDataContentV1.ColumnV1(header, weight, minimumWidth, alignment);
  }

  static ReadOnlyDataContentV1.TableV1 readOnlyTable(
      String title,
      List<ReadOnlyDataContentV1.ColumnV1> columns,
      List<ReadOnlyDataContentV1.RowV1> rows,
      String selectedRowId,
      Table.SelectionListener selectionListener) {
    return ReadOnlyDataContentV1.table(
        title, columns, rows, selectedRowId == null ? "" : selectedRowId, selectionListener);
  }

  ReadOnlyDataContentV1.ToneV1 readOnlyRiskTone(SessionWorkstationContextV1 context) {
    if (context == null) {
      return ReadOnlyDataContentV1.ToneV1.WARNING;
    }
    switch (context.riskTone) {
      case "SUCCESS":
        return ReadOnlyDataContentV1.ToneV1.SUCCESS;
      case "MUTED":
        return ReadOnlyDataContentV1.ToneV1.MUTED;
      case "WARNING":
        return ReadOnlyDataContentV1.ToneV1.WARNING;
      case "CRITICAL":
        return ReadOnlyDataContentV1.ToneV1.CRITICAL;
      default:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
    }
  }

  static ReadOnlyDataContentV1.ToneV1 readOnlyRiskEventTone(
      RiskEventTimelineViewV1.SeverityV1 severity) {
    switch (severity) {
      case CRITICAL:
        return ReadOnlyDataContentV1.ToneV1.CRITICAL;
      case WARNING:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
      case INFO:
      default:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
  }

  String financialMetricText(CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    if (metric.presentSourceCount() <= 0) {
      return session().label("sxb.ui.company.not_available", "N/A");
    }
    String known = session().money(metric.knownSumMinorUnits());
    return metric.complete()
        ? known
        : known + " (" + session().label("sxb.ui.company.partial", "Partial") + ")";
  }

  String financialCoverageText(CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    return metric.presentSourceCount()
        + "/"
        + metric.sourceCount()
        + " "
        + session().label("sxb.ui.company.sources", "sources");
  }

  String disruptionMetricText(OptionalLong value, boolean allKnown, String notAvailable) {
    if (!value.isPresent()) {
      return notAvailable;
    }
    String known = session().money(value.getAsLong());
    return allKnown
        ? known
        : known + " (" + session().label("sxb.ui.company.partial", "Partial") + ")";
  }

  CompanyNewsFeedV1.FeedV1 companyNewsFeed(FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    List<PublicMarketSignalV1> signals =
        market.participantContext().isPresent()
            ? market.participantContext().get().sourceSignals()
            : Collections.<PublicMarketSignalV1>emptyList();
    List<GameMarketObservation> markets = companyMarketObservations(instrumentId);
    long gameDay = market.snapshot().dayId();
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return CompanyNewsFeedV1.project(markets, signals, gameDay);
    }
    return CompanyNewsFeedV1.projectWithHistory(
        markets, signals, gameDay, companyNewsArchiveForDisplay(), company.identity().companyId());
  }

  CompanyNewsArchiveSnapshotV1 companyNewsArchiveForDisplay() {
    CommittedSnapshotV1 current = session().displaySnapshot().orElse(null);
    TradingRuntimeSessionV1 runtime = session().displayRuntimeSession().orElse(null);
    if (current == null) {
      session().companyNewsArchiveSnapshot = null;
      session().companyNewsArchiveRuntime = null;
      session().companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return session().companyNewsArchive;
    }
    if (current == session().companyNewsArchiveSnapshot
        && runtime == session().companyNewsArchiveRuntime) {
      return session().companyNewsArchive;
    }
    if (runtime == null) {
      return current == session().companyNewsArchiveSnapshot
          ? session().companyNewsArchive
          : new CompanyNewsArchiveSnapshotV1();
    }
    try {
      CompanyNewsArchiveSnapshotV1 archived =
          runtime.companyNewsArchive().orElse(new CompanyNewsArchiveSnapshotV1());
      session().companyNewsArchiveSnapshot = current;
      session().companyNewsArchiveRuntime = runtime;
      session().companyNewsArchive = archived;
      return archived;
    } catch (RuntimeException | LinkageError failure) {
      session().logUiWarning("company news archive unavailable", failure);
      session().companyNewsArchiveSnapshot = current;
      session().companyNewsArchiveRuntime = runtime;
      session().companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return session().companyNewsArchive;
    }
  }

  List<GameMarketObservation> companyMarketObservations(String instrumentId) {
    if (!session().snapshot.isPresent() || instrumentId == null) {
      return Collections.emptyList();
    }
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null || company.coveredMarketIds().isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> covered = new TreeSet<String>(company.coveredMarketIds());
    List<GameMarketObservation> result = new ArrayList<GameMarketObservation>();
    for (GameMarketObservation market : session().snapshot.get().markets()) {
      if (covered.contains(market.marketId())) {
        result.add(market);
      }
    }
    return result;
  }

  String companyMarketFootprintText(CompanyLifecycleStateV1 state, int limit) {
    List<String> names = new ArrayList<String>();
    for (String marketId : state.coveredMarketIds()) {
      if (names.size() >= limit) {
        break;
      }
      names.add(economyMarketName(marketId));
    }
    if (names.isEmpty()) {
      return session()
          .label(
              "sxb.ui.company.market_footprint_empty", "No public market footprint is available.");
    }
    String joined = String.join(", ", names);
    int remaining = state.coveredMarketIds().size() - names.size();
    return remaining > 0 ? joined + " +" + remaining : joined;
  }

  String economyMarketName(String marketId) {
    if (session().snapshot.isPresent()) {
      for (org.sectorbourse.adapters.starsector.observation.GameMarketObservation market :
          session().snapshot.get().markets()) {
        if (market.marketId().equals(marketId)) {
          return market.name();
        }
      }
    }
    return session().label("sxb.ui.company.market_name_unavailable", "Market details unavailable");
  }

  String companyBlockerSummary(CompanyLifecycleStateV1 state) {
    if (state.blockers().isEmpty()) {
      return session().label("sxb.ui.company.blockers_none", "None");
    }
    List<String> names = new ArrayList<String>();
    for (CompanyLifecycleBlockerV1 blocker : state.blockers()) {
      if (names.size() >= 2) {
        break;
      }
      names.add(companyBlockerText(blocker));
    }
    String joined = String.join(", ", names);
    int remaining = state.blockers().size() - names.size();
    return remaining > 0 ? joined + " +" + remaining : joined;
  }

  String companyBlockerText(CompanyLifecycleBlockerV1 blocker) {
    switch (blocker) {
      case PLAYER_OWNED_MARKET:
        return session().label("sxb.ui.company.blocker.player_owned", "Player-controlled market");
      case NON_PUBLIC_MARKET:
        return session().label("sxb.ui.company.blocker.non_public", "Non-public market");
      case UNCLASSIFIED_INDUSTRY:
        return session().label("sxb.ui.company.blocker.unclassified", "Industry not classified");
      case INSUFFICIENT_COMPLETE_WINDOW:
        return session().label("sxb.ui.company.blocker.window", "Observation period incomplete");
      case INSUFFICIENT_ECONOMIC_FLOW:
        return session().label("sxb.ui.company.blocker.flow", "Operating value too low");
      case INSUFFICIENT_ASSET_PROXY:
        return session().label("sxb.ui.company.blocker.assets", "Asset value too low");
      case INSUFFICIENT_SECTOR_COVERAGE:
        return session().label("sxb.ui.company.blocker.coverage", "Industry coverage incomplete");
      case QUALITY_NOT_VALID:
        return session()
            .label("sxb.ui.company.blocker.quality", "Market data quality insufficient");
      case HISTORY_NOT_MATURE:
        return session().label("sxb.ui.company.blocker.history", "Company history incomplete");
      case OWNERSHIP_REVIEW:
        return session().label("sxb.ui.company.blocker.ownership", "Ownership review pending");
      case MARKET_MISSING:
        return session().label("sxb.ui.company.blocker.market_missing", "Market data missing");
      case INSTRUMENT_SUSPENDED:
        return session().label("sxb.ui.company.blocker.suspended", "Trading suspended");
      case DELIST_PENDING:
        return session().label("sxb.ui.company.blocker.delisting", "Delisting pending");
      case SETTLED:
        return session().label("sxb.ui.company.blocker.settled", "Settled");
      default:
        throw new AssertionError("unreachable company blocker");
    }
  }

  String companySignalKindText(PublicMarketSignalKindV1 kind) {
    switch (kind) {
      case MARKET_STRESS:
        return session().label("sxb.ui.attribution.kind.market_stress", "Market stress");
      case MARKET_RECOVERY:
        return session().label("sxb.ui.attribution.kind.market_recovery", "Market recovery");
      case INDUSTRY_DISRUPTION:
        return session()
            .label("sxb.ui.attribution.kind.industry_disruption", "Industry disruption");
      case INDUSTRY_ONLINE:
        return session().label("sxb.ui.attribution.kind.industry_online", "Industry online");
      case INDUSTRY_UPGRADED:
        return session().label("sxb.ui.attribution.kind.industry_upgraded", "Industry upgraded");
      case INDUSTRY_OFFLINE:
        return session().label("sxb.ui.attribution.kind.industry_offline", "Industry offline");
      case COMMODITY_DEFICIT:
        return session().label("sxb.ui.attribution.kind.commodity_deficit", "Commodity deficit");
      case COMMODITY_EXCESS:
        return session().label("sxb.ui.attribution.kind.commodity_excess", "Commodity excess");
      case CAMPAIGN_EVENT:
        return session().label("sxb.ui.attribution.kind.campaign_event", "Campaign event");
      case FACTION_HOSTILITY:
        return session().label("sxb.ui.attribution.kind.faction_hostility", "Faction hostility");
      case COLONY_ESTABLISHED:
        return session().label("sxb.ui.attribution.kind.colony_established", "Colony established");
      case COLONY_LOST:
        return session().label("sxb.ui.attribution.kind.colony_lost", "Colony lost");
      case MARKET_UPGRADED:
        return session().label("sxb.ui.attribution.kind.market_upgraded", "Market upgraded");
      case MARKET_DOWNGRADED:
        return session().label("sxb.ui.attribution.kind.market_downgraded", "Market downgraded");
      case STATION_ADDED:
        return session().label("sxb.ui.attribution.kind.station_added", "Station added");
      case STATION_REMOVED:
        return session().label("sxb.ui.attribution.kind.station_removed", "Station removed");
      case GATEWAY_OPENED:
        return session().label("sxb.ui.attribution.kind.gateway_opened", "Gateway opened");
      case TERRAFORMING_COMPLETED:
        return session()
            .label("sxb.ui.attribution.kind.terraforming_completed", "Terraforming completed");
      default:
        throw new AssertionError("unreachable public signal kind");
    }
  }

  String companySignalPressureText(PublicMarketSignalV1 signal) {
    long effectiveMinorUnits = signal.effectivePressureDeltaBps().minorUnits();
    return archivedSignalPressureText(effectiveMinorUnits);
  }

  String archivedSignalPressureText(long effectiveMinorUnits) {
    BigDecimal percent = BigDecimal.valueOf(effectiveMinorUnits, 6).stripTrailingZeros();
    String sign = percent.signum() > 0 ? "+" : "";
    return sign + percent.toPlainString() + "%";
  }

  String companyLifecycleNewsText(CompanyLifecycleReasonCodeV1 reason) {
    switch (reason) {
      case COMPANY_REGISTERED:
        return session().label("sxb.ui.company.news_lifecycle_registered", "Company registered");
      case COMPANY_LISTED:
        return session().label("sxb.ui.company.lifecycle.active_short", "Listed");
      case INSTRUMENT_SUSPENDED:
        return session().label("sxb.ui.company.lifecycle.suspended", "Suspended");
      case DELIST_REVIEW_STARTED:
        return session().label("sxb.ui.company.lifecycle.delisting", "Delisting");
      case INSTRUMENT_SETTLED:
        return session().label("sxb.ui.company.lifecycle.settled", "Settled");
      case MARKET_TOMBSTONE_CONFIRMED:
        return session().label("sxb.ui.company.news_lifecycle_market_removed", "Market removed");
      case MARKET_REPLACED:
        return session().label("sxb.ui.company.news_lifecycle_market_replaced", "Market replaced");
      case OWNERSHIP_REVIEW_STARTED:
        return session()
            .label("sxb.ui.company.news_lifecycle_ownership_started", "Ownership change review");
      case OWNERSHIP_REVIEW_RESOLVED:
        return session()
            .label(
                "sxb.ui.company.news_lifecycle_ownership_resolved", "Ownership change confirmed");
      case MARKET_MISSING_CANDIDATE:
        return session().label("sxb.ui.company.news_lifecycle_market_missing", "Market missing");
      case MARKET_REBIRTH_CANDIDATE:
        return session()
            .label("sxb.ui.company.news_lifecycle_market_rebirth_review", "Market rebirth review");
      case MARKET_REBIRTH_CONFIRMED:
        return session().label("sxb.ui.company.news_lifecycle_market_reborn", "Market restored");
      case ENVIRONMENT_RESET:
        return session().label("sxb.ui.company.news_lifecycle_economy_reset", "Economy reset");
      default:
        return session().label("sxb.ui.company.news_lifecycle_update", "Corporate update");
    }
  }

  TradingFormContentV1 ordersSidePanelContent(CommittedSnapshotV1 snapshot) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.orders.control", "ORDER CONTROL").toUpperCase(Locale.ROOT)));
    if (session().terminalOrderHistory) {
      int completed = context == null ? 0 : context.completedOrderCount;
      int cancelled = context == null ? 0 : context.cancelledOrderCount;
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              session().label("sxb.ui.orders.history_title", "ORDER HISTORY")
                  + " "
                  + snapshot.terminalOrders().size()
                  + "   "
                  + session().orderStatusText(OrderStatus.COMPLETED)
                  + " "
                  + completed
                  + "   "
                  + session().orderStatusText(OrderStatus.CANCELLED)
                  + " "
                  + cancelled));
    } else {
      int buys = context == null ? 0 : context.activeBuyOrderCount;
      int sells = context == null ? 0 : context.activeSellOrderCount;
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              session().label("sxb.ui.orders.section", "Working orders")
                  + " "
                  + snapshot.activeOrders().size()
                  + "   "
                  + session().label("sxb.ui.ticket.buy", "BUY")
                  + " "
                  + buys
                  + "   "
                  + session().label("sxb.ui.ticket.sell", "SELL")
                  + " "
                  + sells));
    }
    String marginRatio = session().marginRatioText(presenter);
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            session().label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + session().money(snapshot.account().orderReserved().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session().money(snapshot.account().cashFree().minorUnits())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            riskTone(context),
            session().label("sxb.ui.runtime.risk", "RISK")
                + " "
                + session().riskStateText(snapshot)
                + "   "
                + session().label("sxb.ui.runtime.margin_ratio", "Margin ratio")
                + " "
                + marginRatio));
    Optional<OrderReadViewV1> selected = session().selectedOrder(snapshot);
    if (!selected.isPresent()) {
      blocks.add(TradingFormContentV1.divider());
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              session().terminalOrderHistory
                  ? session()
                      .label(
                          "sxb.ui.orders.select_history_prompt",
                          "Select a historical order to inspect its details.")
                  : session()
                      .label(
                          "sxb.ui.orders.select_prompt",
                          "Select a working order to inspect its details.")));
      return new TradingFormContentV1(blocks);
    }
    OrderV2 order = selected.get().order();
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.orders.selected", "SELECTED ORDER").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            session().instrumentDisplayName(order.instrumentId()),
            session().companyNameColor(order.instrumentId())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            order.side() == OrderSide.SELL
                ? TradingFormContentV1.ToneV1.NEGATIVE
                : TradingFormContentV1.ToneV1.POSITIVE,
            session().sideText(order.side())
                + "  "
                + session().orderTypeText(order.orderType())
                + "  "
                + session().orderStatusText(order.status())));
    order
        .reasonCode()
        .ifPresent(
            reason ->
                blocks.add(
                    TradingFormContentV1.text(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        session().label("sxb.ui.orders.reason", "REASON")
                            + " "
                            + session().orderReasonText(reason))));
    long filled = presenter.hasSelectedOrderFilledUnits ? presenter.selectedOrderFilledUnits : -1L;
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            session().label("sxb.ui.orders.quantity", "QUANTITY")
                + " "
                + order.remainingQuantity().units()
                + "/"
                + order.requestedQuantity().units()
                + "   "
                + session().label("sxb.ui.orders.filled", "FILLED")
                + " "
                + (filled < 0L ? "-" : Long.toString(filled))));
    String price =
        order.limitPrice().isPresent()
            ? TradingTerminalSessionController.priceText(order.limitPrice().get())
            : order.triggerPrice().isPresent()
                ? TradingTerminalSessionController.priceText(order.triggerPrice().get())
                : session().label("sxb.ui.orders.market", "MKT");
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.INFO,
            session().label("sxb.ui.orders.trigger", "PRICE")
                + " "
                + price
                + "   "
                + session().label("sxb.ui.orders.time_in_force", "TIF")
                + " "
                + session().orderTimeInForceText(order.timeInForce())));
    if (selected.get().reservation().isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session().label("sxb.ui.runtime.reserved", "RESERVED")
                  + " "
                  + session()
                      .money(
                          selected.get().reservation().get().totalCashReservation().minorUnits())));
    } else if (session().terminalOrderHistory) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session()
                  .label(
                      "sxb.ui.orders.history_read_only",
                      "Terminal orders cannot be cancelled and reserve no cash")));
    }
    if (!order.status().isTerminal()) {
      String actionId = TradingTerminalSessionController.OPTION_CANCEL_PREFIX + order.orderId();
      blocks.add(TradingFormContentV1.spacer(2));
      blocks.add(
          TradingFormContentV1.row(
              28,
              4,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "cancel-selected-order",
                      session().label("sxb.ui.orders.cancel_action", "CANCEL ORDER"),
                      !session().isRuntimeViewStale(),
                      false,
                      TradingFormContentV1.ToneV1.NEGATIVE,
                      () -> buttonPressed(actionId)),
                  1f,
                  120)));
    }
    return new TradingFormContentV1(blocks);
  }

  TradingFormContentV1.ToneV1 riskTone(SessionWorkstationContextV1 context) {
    if (context == null) {
      return TradingFormContentV1.ToneV1.WARNING;
    }
    switch (context.riskTone) {
      case "SUCCESS":
        return TradingFormContentV1.ToneV1.SUCCESS;
      case "MUTED":
        return TradingFormContentV1.ToneV1.MUTED;
      case "WARNING":
        return TradingFormContentV1.ToneV1.WARNING;
      case "CRITICAL":
        return TradingFormContentV1.ToneV1.CRITICAL;
      default:
        return TradingFormContentV1.ToneV1.WARNING;
    }
  }

  TradingFormContentV1 companySidePanelContent(CommittedSnapshotV1 snapshot) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session()
                .productLabel("sxb.ui.company.actions", "CORPORATE ACTIONS", "公司行动")
                .toUpperCase(Locale.ROOT)));
    Optional<CompanyCatalogEntryV1> catalogCompany = session().selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              session().productLabel("sxb.ui.company.lifecycle_status", "LISTING STATUS", "上市状态")
                  + " "
                  + session().catalogCompanyStatusText(catalogCompany.get())));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              session()
                  .productLabel(
                      "sxb.ui.company.catalog_trade_unavailable",
                      "This company is not listed yet.",
                      "该公司尚未上市。")));
      return new TradingFormContentV1(blocks).withDataChainSurface("company");
    }
    appendSelectedCompanySideSummary(blocks, snapshot);
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.MUTED,
            session()
                .productLabel(
                    "sxb.ui.dividend.auto.note", "Paid automatically each month.", "每月自动发放。")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.INFO,
            session().label("sxb.ui.company.lifecycle_status", "LISTING STATUS")
                + " "
                + companyLifecycleForSelected(snapshot)));
    return new TradingFormContentV1(blocks).withDataChainSurface("company");
  }

  void appendSelectedCompanySideSummary(
      List<TradingFormContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            session().label("sxb.ui.company.faction", "FACTION")
                + " "
                + session().factionDisplayName(company.identity().factionId())
                + "   "
                + session().label("sxb.ui.company.industry", "INDUSTRY")
                + " "
                + session().sectorDisplayName(company.identity().normalizedSector())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            company.listed() ? TradingFormContentV1.ToneV1.TEXT : TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.company.lifecycle_status", "STATUS")
                + " "
                + session().companyLifecycleText(company.instrumentLifecycle())
                + "   "
                + session().label("sxb.ui.company.listed", "LISTING")
                + " "
                + (company.listed()
                    ? session().label("sxb.ui.company.listed_active", "ACTIVE")
                    : session().label("sxb.ui.company.listed_inactive", "NOT LISTED"))
                + "   "
                + session().label("sxb.ui.company.covered_markets", "MARKETS")
                + " "
                + company.coveredMarketIds().size()));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            session().label("sxb.ui.company.market_cap", "MARKET CAP")
                + " "
                + session().companyMarketCapText(instrumentId, selected.get())
                + "   "
                + session().label("sxb.ui.company.asset_proxy", "COMPANY ASSETS (EST.)")
                + " "
                + session()
                    .companyFinancialForDisplay(instrumentId, selected.get())
                    .filter(value -> value.assetBaseMinorUnits().isPresent())
                    .map(value -> session().money(value.assetBaseMinorUnits().getAsLong()))
                    .orElse(session().label("sxb.ui.company.not_available", "N/A"))));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            companyFundamentalCompactLine(instrumentId, selected.get())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            company.blockers().isEmpty()
                ? TradingFormContentV1.ToneV1.MUTED
                : TradingFormContentV1.ToneV1.WARNING,
            session().label("sxb.ui.company.blockers", "BLOCKERS")
                + " "
                + companyBlockerSummary(company)));
  }

  String companyLifecycleForSelected(CommittedSnapshotV1 snapshot) {
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return session().label("sxb.ui.company.not_available", "N/A");
    }
    CompanyLifecycleStateV1 company =
        session().companyForInstrumentPresentation(selected.get().snapshot().instrumentId());
    return company == null
        ? session().label("sxb.ui.company.not_available", "N/A")
        : session().companyLifecycleText(company.instrumentLifecycle());
  }

  TradingFormContentV1 diagnosticsSidePanelContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.diagnostic.actions", "DIAGNOSTIC ACTIONS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.diagnostic.actions_help", "状态详情已集中到主区；这里提供迁移复核、导出和验收动作。")));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    TradingTerminalSessionController.OPTION_EXPORT_DIAGNOSTICS,
                    session().label("sxb.ui.command.export_diagnostics", "Export diagnostics"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    () ->
                        buttonPressed(TradingTerminalSessionController.OPTION_EXPORT_DIAGNOSTICS)),
                1f,
                120)));
    CompanyCatalogMigrationUiPort.PreviewV1 migrationPreview =
        effectiveCompanyCatalogMigrationPreview();
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REVIEW,
                    companyCatalogMigrationActionLabel(),
                    true,
                    false,
                    migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED
                            ? TradingFormContentV1.ToneV1.WARNING
                            : TradingFormContentV1.ToneV1.INFO,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REVIEW)),
                1f,
                120)));
    if (session().testTools.enabled()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              session().label("sxb.ui.test.actions", "ACCEPTANCE")));
      for (TerminalTestToolHost.Action action : session().testTools.actions()) {
        String optionId = TradingTerminalSessionController.OPTION_TEST_PREFIX + action.id();
        blocks.add(
            TradingFormContentV1.row(
                30,
                4,
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        optionId,
                        formatTestActionLabel(action),
                        true,
                        false,
                        TradingFormContentV1.ToneV1.INFO,
                        () -> buttonPressed(optionId)),
                    1f,
                    120)));
      }
    }
    return new TradingFormContentV1(blocks);
  }

  int accountActivityCapacity(float height) {
    AccountActivityModeV1 mode = session().accountActivityMode;
    if (!mode.paged()) {
      return 1;
    }
    int maximumRows = mode.maximumRows(session().displaySettings.visibleFillLimit());
    return Math.max(1, tableRowCapacity(height - 50f, 52f, 18f, maximumRows));
  }

  String ledgerEventText(AccountLedgerEventV1 event) {
    StringBuilder text = new StringBuilder(ledgerEventKindText(event.kind()));
    text.append("  ")
        .append(session().label("sxb.ui.column.game_day", "DAY"))
        .append(' ')
        .append(StarsectorCampaignTime.gameDate(event.gameDay()))
        .append("  ")
        .append(session().label("sxb.ui.orders.fill_tick", "TICK"))
        .append(' ')
        .append(event.transactionTick());
    boolean hasDelta = false;
    hasDelta |=
        appendLedgerDelta(text, "sxb.ui.account.ledger.cash", "CASH", event.cashFreeMinorDelta());
    if (event.cashMinorDelta() != event.cashFreeMinorDelta()) {
      hasDelta |=
          appendLedgerDelta(
              text, "sxb.ui.account.ledger.cash_total", "CASH TOTAL", event.cashMinorDelta());
    }
    hasDelta |=
        appendLedgerDelta(
            text, "sxb.ui.account.ledger.margin", "MARGIN", event.marginLoanMinorDelta());
    hasDelta |=
        appendLedgerDelta(text, "sxb.ui.account.ledger.debt", "DEBT", event.debtMinorDelta());
    hasDelta |=
        appendLedgerDelta(text, "sxb.ui.account.ledger.pnl", "P&L", event.realizedPnlMinorDelta());
    hasDelta |=
        appendLedgerDelta(
            text, "sxb.ui.account.ledger.dividend", "DIVIDEND", event.dividendIncomeMinorDelta());
    hasDelta |=
        appendLedgerDelta(
            text, "sxb.ui.account.ledger.expense", "EXPENSE", event.expenseMinorDelta());
    if (!hasDelta) {
      text.append("  ")
          .append(
              session().label("sxb.ui.account.ledger.no_cash_effect", "NO AGGREGATE CASH EFFECT"));
    }
    if (event.instrumentId() != null) {
      text.append("  ").append(session().instrumentDisplayName(event.instrumentId()));
      if (event.quantityUnits() != null) {
        text.append(" x").append(event.quantityUnits().longValue());
      }
    }
    return text.toString();
  }

  boolean appendLedgerDelta(StringBuilder text, String key, String fallback, long minorDelta) {
    if (minorDelta == 0L) {
      return false;
    }
    text.append("  ")
        .append(session().label(key, fallback))
        .append(' ')
        .append(session().signedMoney(minorDelta));
    return true;
  }

  String ledgerEventKindText(LedgerTransactionKind kind) {
    switch (kind) {
      case OPENING_BALANCE:
        return session().label("sxb.ui.ledger.kind.opening_balance", "OPENING BALANCE");
      case DEPOSIT:
        return session().label("sxb.ui.ledger.kind.deposit", "DEPOSIT");
      case WITHDRAWAL:
        return session().label("sxb.ui.ledger.kind.withdrawal", "WITHDRAWAL");
      case CASH_RECLASSIFICATION:
        return session().label("sxb.ui.ledger.kind.cash_reclassification", "CASH TRANSFER");
      case ORDER_RESERVATION:
        return session().label("sxb.ui.ledger.kind.order_reservation", "ORDER RESERVE");
      case TRADE_SETTLEMENT:
        return session().label("sxb.ui.ledger.kind.trade_settlement", "TRADE SETTLEMENT");
      case FEE:
        return session().label("sxb.ui.ledger.kind.fee", "FEE");
      case INTEREST_ACCRUAL:
        return session().label("sxb.ui.ledger.kind.interest_accrual", "INTEREST");
      case BORROW_FEE_ACCRUAL:
        return session().label("sxb.ui.ledger.kind.borrow_fee_accrual", "BORROW FEE");
      case FINANCING_FEE_ACCRUAL:
        return session().label("sxb.ui.ledger.kind.financing_fee_accrual", "FINANCING FEE");
      case DIVIDEND_ACCRUAL:
        return session().label("sxb.ui.ledger.kind.dividend_accrual", "DIVIDEND ACCRUAL");
      case DIVIDEND_PAYMENT:
        return session().label("sxb.ui.ledger.kind.dividend_payment", "DIVIDEND PAYMENT");
      case DEBT_REPAYMENT:
        return session().label("sxb.ui.ledger.kind.debt_repayment", "DEBT REPAYMENT");
      case LOAN_REPAYMENT:
        return session().label("sxb.ui.ledger.kind.loan_repayment", "LOAN REPAYMENT");
      case OBLIGATION_PAYMENT:
        return session().label("sxb.ui.ledger.kind.obligation_payment", "OBLIGATION PAYMENT");
      case LIQUIDATION:
        return session().label("sxb.ui.ledger.kind.liquidation", "LIQUIDATION");
      case TERMINATION_SETTLEMENT:
        return session().label("sxb.ui.ledger.kind.termination_settlement", "TERMINATION");
      case ROUNDING_ADJUSTMENT:
        return session().label("sxb.ui.ledger.kind.rounding_adjustment", "ROUNDING");
      case REVERSAL:
        return session().label("sxb.ui.ledger.kind.reversal", "REVERSAL");
      case LEGACY_MIGRATION:
        return session().label("sxb.ui.ledger.kind.legacy_migration", "LEGACY MIGRATION");
      case GAP_SETTLEMENT:
        return session().label("sxb.ui.ledger.kind.gap_settlement", "GAP SETTLEMENT");
      default:
        return session().label("sxb.ui.ledger.kind.other", "ACCOUNT MOVEMENT");
    }
  }

  static int tableRowCapacity(float height, float fixedHeight, float rowHeight, int maximumRows) {
    return Math.max(
        1,
        TradingListWindowV1.rowCapacity(height, fixedHeight, rowHeight, Math.max(1, maximumRows)));
  }

  PriceChartContentV1.BuilderV1 stockPriceChartBuilder(
      String instrumentId,
      List<PriceChartContentV1.ActionV1> actions,
      PriceChartContentV1.ActionV1 watchlistAction) {
    return PriceChartContentV1.builder(priceChartCopy(session().chartIndicator, instrumentId))
        .mode(
            session().chartPeriod != PriceChartPeriodV1.TICK
                    && session().chartMode == ChartMode.CANDLE
                ? PriceChartContentV1.ModeV1.CANDLE
                : PriceChartContentV1.ModeV1.LINE)
        .indicator(session().chartIndicator)
        .volumeVisible(
            session().chartPeriod != PriceChartPeriodV1.TICK && session().chartVolumeVisible)
        .actions(actions)
        .watchlistAction(watchlistAction)
        .leftToolbarCaption(session().label("sxb.ui.chart.group.period", "K线周期"))
        .rightToolbarCaption(session().label("sxb.ui.chart.group.controls", "指标 / 显示范围"))
        .helpText(priceChartHelpText())
        .flatHistoryMessage(session().label("sxb.ui.chart.flat_history", "当前价格区间较窄，K 线保持中性。"))
        .initialViewport(session().chartViewport)
        .initialPriceViewport(session().chartPriceViewport)
        .listener(
            new PriceChartContentV1.ViewportListenerV1() {

              @Override
              public void changed(
                  PriceChartViewportV1 horizontal,
                  PriceChartPriceViewportV1 vertical,
                  boolean committed) {
                if (!horizontal.equals(session().chartViewport)) {
                  session().chartViewportPreset = null;
                  session().chartViewport = horizontal;
                }
                session().chartPriceViewport = vertical;
              }
            });
  }

  static List<PriceChartTradeSummaryV1.SummaryV1> chartTradeSummaries(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    List<PriceChartTradeSummaryV1.InputV1> inputs =
        new ArrayList<PriceChartTradeSummaryV1.InputV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (!instrumentId.equals(fill.instrumentId())) {
        continue;
      }
      inputs.add(
          new PriceChartTradeSummaryV1.InputV1(
              fill.fillId(),
              fill.instrumentId(),
              fill.side(),
              fill.gameDay(),
              fill.transactionTick(),
              fill.quantity().units(),
              fill.fillPrice().raw(),
              fill.realizedPnlMinorUnits(),
              fill.positionEffect()));
    }
    return StarsectorPriceChartTradeSummaryProjectionV1.INSTANCE.project(instrumentId, inputs);
  }

  List<PriceChartContentV1.ActionV1> priceChartActions(float width) {
    List<PriceChartContentV1.ActionV1> actions = new ArrayList<PriceChartContentV1.ActionV1>();
    boolean quickPeriods = width >= 900f;
    if (quickPeriods) {
      PriceChartPeriodV1[] periods = {
        PriceChartPeriodV1.TICK,
        PriceChartPeriodV1.DAY,
        PriceChartPeriodV1.WEEK,
        PriceChartPeriodV1.MONTH,
        PriceChartPeriodV1.YEAR
      };
      for (PriceChartPeriodV1 period : periods) {
        actions.add(
            priceChartAction(
                TradingTerminalSessionController.OPTION_CHART_PERIOD_PREFIX + period.name(),
                session().chartQuickPeriodText(period),
                true,
                session().chartPeriod == period,
                session().chartPeriod == period
                    ? PriceChartContentV1.ToneV1.ACCENT
                    : PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_CHART_PERIOD_PREFIX
                            + period.name())));
      }
    }
    actions.add(
        priceChartAction(
            TradingTerminalSessionController.OPTION_CHART_MODE_CYCLE,
            session().chartPeriod == PriceChartPeriodV1.TICK
                ? session().label("sxb.ui.chart.line", "折线")
                : session().chartMode == ChartMode.CANDLE
                    ? session().label("sxb.ui.chart.candle", "K线")
                    : session().label("sxb.ui.chart.line", "折线"),
            session().chartPeriod != PriceChartPeriodV1.TICK,
            false,
            PriceChartContentV1.ToneV1.INFO,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_MODE_CYCLE)));
    actions.add(
        priceChartAction(
            TradingTerminalSessionController.OPTION_CHART_FOLLOW,
            session().label("sxb.ui.chart.follow", "最新"),
            session().chartViewport.canPanNewer(),
            session().chartViewport.isAtLatest(),
            session().chartViewport.isAtLatest()
                ? PriceChartContentV1.ToneV1.MUTED
                : PriceChartContentV1.ToneV1.ACCENT,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_FOLLOW)));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_1M, "1M", "1月"));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_3M, "3M", "3月"));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_1Y, "1Y", "1年"));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_ALL, "ALL", "全部"));
    actions.add(
        priceChartAction(
            TradingTerminalSessionController.OPTION_CHART_RESET,
            session().label("sxb.ui.chart.reset", "复位"),
            true,
            false,
            PriceChartContentV1.ToneV1.MUTED,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_RESET)));
    boolean compactIndicatorControls = width < 1080f;
    if (compactIndicatorControls) {
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_INDICATOR_CYCLE,
              session().chartIndicatorText(),
              true,
              session().chartIndicator != PriceChartIndicatorV1.NONE,
              session().chartIndicator == PriceChartIndicatorV1.NONE
                  ? PriceChartContentV1.ToneV1.INFO
                  : PriceChartContentV1.ToneV1.ACCENT,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_INDICATOR_CYCLE)));
    } else {
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_KDJ,
              "KDJ",
              true,
              session().chartIndicator == PriceChartIndicatorV1.KDJ,
              session().chartIndicator == PriceChartIndicatorV1.KDJ
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_KDJ)));
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_MACD,
              "MACD",
              true,
              session().chartIndicator == PriceChartIndicatorV1.MACD,
              session().chartIndicator == PriceChartIndicatorV1.MACD
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_MACD)));
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_VOLUME,
              session().productLabel("sxb.ui.chart.activity_short", "VOL", "量"),
              session().chartPeriod != PriceChartPeriodV1.TICK,
              session().chartPeriod != PriceChartPeriodV1.TICK && session().chartVolumeVisible,
              session().chartPeriod != PriceChartPeriodV1.TICK && session().chartVolumeVisible
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_VOLUME)));
    }
    if (!quickPeriods) {
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_PERIOD_CYCLE,
              session().chartPeriodText(),
              true,
              false,
              PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_PERIOD_CYCLE)));
    }
    return actions;
  }

  PriceChartContentV1.ActionV1 chartRangeAction(
      String id, String englishLabel, String chineseLabel) {
    boolean selected = id.equals(session().chartViewportPreset);
    return priceChartAction(
        id,
        session()
            .productLabel(
                "sxb.ui.chart."
                    + id.substring(
                        TradingTerminalSessionController.OPTION_CHART_RANGE_PREFIX.length()),
                englishLabel,
                chineseLabel),
        true,
        selected,
        selected ? PriceChartContentV1.ToneV1.ACCENT : PriceChartContentV1.ToneV1.MUTED,
        PriceChartContentV1.AlignmentV1.RIGHT,
        () -> buttonPressed(id));
  }

  PriceChartContentV1.ActionV1 priceChartWatchlistAction() {
    String text =
        session().watchlistInstrumentIds.contains(session().selectedInstrumentId)
            ? session().label("sxb.ui.watchlist.remove", "移除自选")
            : session().label("sxb.ui.watchlist.add", "加入自选");
    return priceChartAction(
        TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE,
        text,
        session().selectedInstrumentId != null,
        false,
        PriceChartContentV1.ToneV1.INFO,
        PriceChartContentV1.AlignmentV1.RIGHT,
        () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE));
  }

  static PriceChartContentV1.ActionV1 priceChartAction(
      final String id,
      String label,
      boolean enabled,
      boolean selected,
      PriceChartContentV1.ToneV1 tone,
      PriceChartContentV1.AlignmentV1 alignment,
      Runnable activation) {
    return new PriceChartContentV1.ActionV1(
        id, label, enabled, selected, tone, alignment, activation);
  }

  PriceChartContentV1.CopyV1 priceChartCopy(
      final PriceChartIndicatorV1 indicator, final String instrumentId) {
    return new PriceChartContentV1.CopyV1() {

      @Override
      public String instrumentName() {
        return instrumentId == null ? "" : session().instrumentDisplayName(instrumentId);
      }

      @Override
      public int instrumentNameColorArgb() {
        return instrumentId == null ? 0 : session().companyNameColor(instrumentId);
      }

      @Override
      public String periodLabel() {
        return session().chartPeriodText();
      }

      @Override
      public String openLabel() {
        return session().productLabel("sxb.ui.chart.open_short", "O", "开");
      }

      @Override
      public String highLabel() {
        return session().productLabel("sxb.ui.chart.high_short", "H", "高");
      }

      @Override
      public String lowLabel() {
        return session().productLabel("sxb.ui.chart.low_short", "L", "低");
      }

      @Override
      public String closeLabel() {
        return session().productLabel("sxb.ui.chart.close_short", "C", "收");
      }

      @Override
      public String volumeLabel() {
        return session().productLabel("sxb.ui.chart.volume_short", "VOL", "量");
      }

      @Override
      public String previousCloseLabel() {
        return session().productLabel("sxb.ui.chart.previous_close", "PREV", "昨收");
      }

      @Override
      public String tradeProfitLabel() {
        return session().productLabel("sxb.ui.chart.trade_profit", "PnL", "盈亏");
      }

      @Override
      public String tradeHoldingLabel() {
        return session().productLabel("sxb.ui.chart.trade_holding", "QTY", "持仓");
      }

      @Override
      public String axisPercentLabel(long referenceRaw, long priceRaw) {
        if (referenceRaw <= 0L) {
          return "-";
        }
        return session().priceChangePercent(Price.ofRaw(referenceRaw), Price.ofRaw(priceRaw));
      }

      @Override
      public String tradePnlLabel(long realizedPnlMinorUnits) {
        return session().signedMoney(realizedPnlMinorUnits);
      }

      @Override
      public String tradeReturnLabel(long realizedPnlMinorUnits, long costMinorUnits) {
        return session().signedReturnPercent(realizedPnlMinorUnits, costMinorUnits);
      }

      @Override
      public String tradeQuantityLabel(long quantityUnits) {
        return String.format(Locale.ROOT, "%,d", quantityUnits)
            + " "
            + session().productLabel("sxb.ui.position.shares", "shares", "股");
      }

      @Override
      public String tradeMoreLabel(int count) {
        return String.format(
            Locale.ROOT, session().label("sxb.ui.chart.more_trades", "+%d 笔"), count);
      }

      @Override
      public String tradeLaneLabel() {
        return session().productLabel("sxb.ui.chart.trade_lane", "ROUND TRIPS", "回合泳道");
      }

      @Override
      public String tradeLaneCountLabel(int count) {
        return String.format(
            Locale.ROOT, session().label("sxb.ui.chart.trade_lane_count", "%d 笔"), count);
      }

      @Override
      public String tradeLaneEmptyLabel() {
        return session()
            .productLabel("sxb.ui.chart.trade_lane_empty", "NO CLOSED ROUND TRIPS", "当前区间暂无已平仓回合");
      }

      @Override
      public String volumeValueLabel(long volumeUnits) {
        return volumeUnits > 0L ? String.format(Locale.ROOT, "%,d", volumeUnits) : "-";
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> volumeLegendParts(
          PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session().productLabel("sxb.ui.chart.volume_short", "VOL", "量") + " ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                volumeValueLabel(frame.headerCandle().volumeUnits()),
                PriceChartContentV1.ToneV1.TEXT));
        parts.add(new PriceChartContentV1.LabelPartV1("   MA5 ", PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.optionalVolumeValue(
                    frame.volumeMovingAverage5Units()),
                PriceChartContentV1.ToneV1.MA5));
        parts.add(new PriceChartContentV1.LabelPartV1("   MA10 ", PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.optionalVolumeValue(
                    frame.volumeMovingAverage10Units()),
                PriceChartContentV1.ToneV1.MA10));
        return parts;
      }

      @Override
      public String ohlcHeader(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return "";
        }
        return TradingTerminalSessionController.campaignDateText(frame.headerCandle().endDayId())
            + "  "
            + session().label("sxb.ui.chart.open", "开盘")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerOpen()))
            + "  "
            + session().label("sxb.ui.chart.high", "最高")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerHigh()))
            + "  "
            + session().label("sxb.ui.chart.low", "最低")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerLow()))
            + "  "
            + session().label("sxb.ui.chart.close", "最新")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerClose()))
            + "  "
            + session()
                .priceChangePercent(
                    Price.ofRaw(frame.headerOpen()), Price.ofRaw(frame.headerClose()));
      }

      @Override
      public String readout(PriceChartContentV1.FrameV1 frame) {
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        return new StringBuilder("MA5 ")
            .append(
                TradingTerminalSessionController.lastIndicatorValue(series.movingAverage5(), true))
            .append("   MA10 ")
            .append(
                TradingTerminalSessionController.lastIndicatorValue(series.movingAverage10(), true))
            .append("   MA20 ")
            .append(
                TradingTerminalSessionController.lastIndicatorValue(series.movingAverage20(), true))
            .toString();
      }

      @Override
      public String indicatorLegend(PriceChartContentV1.FrameV1 frame) {
        if (indicator == PriceChartIndicatorV1.NONE) {
          return "";
        }
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        if (indicator == PriceChartIndicatorV1.MACD && series.macd() != null) {
          return "MACD(12,26,9)  DIF "
              + TradingTerminalSessionController.lastIndicatorValue(series.macd().dif(), true)
              + "   DEA "
              + TradingTerminalSessionController.lastIndicatorValue(series.macd().dea(), true)
              + "   HIST "
              + TradingTerminalSessionController.lastIndicatorValue(
                  series.macd().histogram(), true);
        }
        if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
          return "KDJ(9,3,3)  K "
              + TradingTerminalSessionController.lastIndicatorValue(series.kdj().k(), false)
              + "   D "
              + TradingTerminalSessionController.lastIndicatorValue(series.kdj().d(), false)
              + "   J "
              + TradingTerminalSessionController.lastIndicatorValue(series.kdj().j(), false);
        }
        return "";
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> ohlcHeaderParts(
          PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        PriceChartContentV1.ToneV1 changeTone =
            chartChangeTone(frame.headerClose() - frame.headerOpen());
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.campaignDateText(frame.headerCandle().endDayId())
                    + "  ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session().label("sxb.ui.chart.open", "开盘") + " ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerOpen())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session().label("sxb.ui.chart.high", "最高") + " ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerHigh())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session().label("sxb.ui.chart.low", "最低") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerLow())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session().label("sxb.ui.chart.close", "最新") + " ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerClose())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session()
                    .priceChangePercent(
                        Price.ofRaw(frame.headerOpen()), Price.ofRaw(frame.headerClose())),
                changeTone));
        return parts;
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> readoutParts(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "MA5 "
                    + TradingTerminalSessionController.lastIndicatorValue(
                        series.movingAverage5(), true),
                PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "   MA10 "
                    + TradingTerminalSessionController.lastIndicatorValue(
                        series.movingAverage10(), true),
                PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "   MA20 "
                    + TradingTerminalSessionController.lastIndicatorValue(
                        series.movingAverage20(), true),
                PriceChartContentV1.ToneV1.MA20));
        return parts;
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> indicatorLegendParts(
          PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        if (indicator == PriceChartIndicatorV1.MACD && series.macd() != null) {
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "MACD(12,26,9)  ", PriceChartContentV1.ToneV1.MUTED));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "DIF "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.macd().dif(), true)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA5));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "DEA "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.macd().dea(), true)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA10));
          PriceChartContentV1.ToneV1 histTone =
              chartChangeTone(lastRawValue(series.macd().histogram()));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "MACD "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.macd().histogram(), true),
                  histTone));
          return parts;
        }
        if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "KDJ(9,3,3)  ", PriceChartContentV1.ToneV1.MUTED));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "K "
                      + TradingTerminalSessionController.lastIndicatorValue(series.kdj().k(), false)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA5));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "D "
                      + TradingTerminalSessionController.lastIndicatorValue(series.kdj().d(), false)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA10));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "J "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.kdj().j(), false),
                  PriceChartContentV1.ToneV1.MA20));
          return parts;
        }
        return parts;
      }

      @Override
      public String volumeLegend(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return "";
        }
        return session().productLabel("sxb.ui.chart.volume_short", "VOL", "量")
            + " "
            + volumeValueLabel(frame.headerCandle().volumeUnits());
      }

      @Override
      public String priceLabel(long raw) {
        return TradingTerminalSessionController.priceText(Price.ofRaw(raw));
      }

      @Override
      public String dateLabel(long dayId, long tick) {
        String date = TradingTerminalSessionController.campaignDateText(dayId);
        if (session().chartPeriod != PriceChartPeriodV1.TICK) {
          return date;
        }
        return date
            + " "
            + String.format(
                Locale.ROOT, session().label("sxb.ui.chart.intraday_step", "步%d"), tick);
      }

      @Override
      public String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw) {
        String name;
        switch (kind) {
          case CURRENT_PRICE:
            name = session().label("sxb.ui.chart.overlay.latest", "最新");
            break;
          case POSITION_COST:
            name = session().label("sxb.ui.chart.overlay.cost", "持仓均价");
            break;
          case LIQUIDATION:
            name = session().label("sxb.ui.chart.overlay.liquidation", "强平");
            break;
          case STOP_TRIGGER:
            name = session().label("sxb.ui.chart.overlay.stop", "止损");
            break;
          case TAKE_PROFIT:
            name = session().label("sxb.ui.chart.overlay.take_profit", "止盈");
            break;
          case LIMIT_BUY:
            name = session().label("sxb.ui.chart.overlay.limit_buy", "限价买");
            break;
          case LIMIT_SELL:
            name = session().label("sxb.ui.chart.overlay.limit_sell", "限价卖");
            break;
          default:
            return "";
        }
        return name + " " + TradingTerminalSessionController.priceText(Price.ofRaw(priceRaw));
      }
    };
  }

  static PriceChartContentV1.ToneV1 chartChangeTone(long change) {
    if (change > 0L) {
      return PriceChartContentV1.ToneV1.POSITIVE;
    }
    if (change < 0L) {
      return PriceChartContentV1.ToneV1.NEGATIVE;
    }
    return PriceChartContentV1.ToneV1.TEXT;
  }

  static long lastRawValue(List<OptionalLong> values) {
    if (values == null) {
      return 0L;
    }
    for (int index = values.size() - 1; index >= 0; index--) {
      OptionalLong value = values.get(index);
      if (value != null && value.isPresent()) {
        return value.getAsLong();
      }
    }
    return 0L;
  }

  String priceChartHelpText() {
    return session().chartPeriodText()
        + "  |  "
        + session().label("sxb.ui.chart.help", "Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动");
  }

  /**
   * 权威读取失败时保留最后一份已提交画面的只读检查器。
   *
   * <p>该方法只读取 display snapshot，不构造命令、不请求 margin preview，也不注册任何按钮； 交易恢复仍必须等待新的 runtime snapshot。
   */
  /** 右侧底部的位置卡只显示同一 committed 快照中的仓位、风险与可执行动作。 */
  TradingFormContentV1 positionCardContent(
      CommittedSnapshotV1 snapshot,
      FillStagedCommitMarketStateV1 market,
      String instrumentId,
      int height,
      int cardWidth,
      SessionPresenterProjectionV1 presenter) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    int activeBatchCount = presenter.activeAutoBatchCount;
    boolean hasPosition = presenter.selectedPositionHasPosition;
    boolean longPosition = hasPosition && presenter.selectedPositionIsLong;
    // 仓位卡改成四列键值表（左右两组标签与数值）：标签列锁定宽度、数值列按权重对齐，
    // 窄宽度下每条指标都有固定扫描基线，不再把字段拼成难扫的长句。
    int labelWidth = cardWidth >= 340 ? 72 : cardWidth >= 300 ? 64 : 56;
    if (!hasPosition) {
      blocks.add(
          TradingFormContentV1.inlineText(
              "position-summary",
              TradingFormContentV1.TextRoleV1.SECTION,
              UiTextAlignment.LEFT,
              TradingFormContentV1.span(
                  session().label("sxb.ui.position.card", "POSITION").toUpperCase(Locale.ROOT),
                  TradingFormContentV1.ToneV1.INFO)));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session().label("sxb.ui.position.none", "No open position for this company.")));
    } else {
      long units = presenter.selectedPositionUnits;
      long pnl = presenter.selectedPositionPnlMinorUnits;
      long margin = presenter.selectedPositionMarginMinorUnits;
      String side =
          longPosition
              ? session().label("sxb.ui.position.long", "LONG")
              : session().label("sxb.ui.position.short", "SHORT");
      TradingFormContentV1.ToneV1 sideTone =
          longPosition
              ? TradingFormContentV1.ToneV1.POSITIVE
              : TradingFormContentV1.ToneV1.NEGATIVE;
      blocks.add(
          positionTableRow(
              labelWidth,
              session().label("sxb.ui.position.card", "POSITION"),
              side,
              sideTone,
              session().label("sxb.ui.position.units", "QTY"),
              session().sharesText(units),
              TradingFormContentV1.ToneV1.TEXT));
      String pnlText = presenter.hasSelectedPositionPnl ? session().signedMoney(pnl) : "-";
      TradingFormContentV1.ToneV1 pnlTone =
          !presenter.hasSelectedPositionPnl || pnl == 0L
              ? TradingFormContentV1.ToneV1.MUTED
              : pnl > 0L
                  ? TradingFormContentV1.ToneV1.POSITIVE
                  : TradingFormContentV1.ToneV1.NEGATIVE;
      long roiPpm = presenter.selectedPositionRoiPpm;
      String roiText =
          presenter.hasSelectedPositionRoi
              ? String.format(Locale.ROOT, "%+.2f%%", roiPpm / 10_000d)
              : "-";
      TradingFormContentV1.ToneV1 roiTone =
          !presenter.hasSelectedPositionRoi || roiPpm == 0L
              ? TradingFormContentV1.ToneV1.MUTED
              : roiPpm > 0L
                  ? TradingFormContentV1.ToneV1.POSITIVE
                  : TradingFormContentV1.ToneV1.NEGATIVE;
      blocks.add(
          positionTableRow(
              labelWidth,
              session().label("sxb.ui.position.pnl", "PnL"),
              pnlText,
              pnlTone,
              session().label("sxb.ui.position.return", "ROE"),
              roiText,
              roiTone));
      String marginText = presenter.hasSelectedPositionMargin ? session().money(margin) : "-";
      String leverageText =
          presenter.hasSelectedPositionLeverage
              ? BigDecimal.valueOf(presenter.selectedPositionLeverageHundredths, 2).toPlainString()
                  + "x"
              : "-";
      blocks.add(
          positionTableRow(
              labelWidth,
              session().label("sxb.ui.position.margin", "MARGIN"),
              marginText,
              TradingFormContentV1.ToneV1.TEXT,
              session().label("sxb.ui.position.leverage", "LEV"),
              leverageText,
              TradingFormContentV1.ToneV1.TEXT));
      String liquidationText = "-";
      if (presenter.hasSelectedPositionMargin) {
        liquidationText =
            presenter.hasSelectedPositionLiquidationPrice
                ? TradingTerminalSessionController.priceText(
                    Price.ofRaw(presenter.selectedPositionLiquidationPriceRaw))
                : presenter.selectedPositionRequiresLiquidation
                    ? session().label("sxb.ui.position.liquidation_triggered", "Triggered")
                    : session().label("sxb.ui.position.liquidation_none", "None");
      }
      String ratioText =
          presenter.selectedMarginRatioPresent
              ? String.format(Locale.ROOT, "%.2f%%", presenter.selectedMarginRatioPpm / 10_000d)
              : "-";
      blocks.add(
          positionTableRow(
              labelWidth,
              session().label("sxb.ui.position.margin_ratio", "RATIO"),
              ratioText,
              TradingFormContentV1.ToneV1.TEXT,
              session().label("sxb.ui.position.liquidation", "LIQ"),
              liquidationText,
              presenter.selectedPositionRequiresLiquidation
                  ? TradingFormContentV1.ToneV1.NEGATIVE
                  : TradingFormContentV1.ToneV1.TEXT));
      String entry =
          presenter.selectedPositionAverageCostText == null
                  || presenter.selectedPositionAverageCostText.isEmpty()
              ? "-"
              : presenter.selectedPositionAverageCostText;
      String mark = TradingTerminalSessionController.priceText(market.snapshot().cleanMark());
      blocks.add(
          positionTableRow(
              labelWidth,
              session().label("sxb.ui.position.entry", "ENTRY"),
              entry,
              TradingFormContentV1.ToneV1.TEXT,
              session().label("sxb.ui.position.mark", "MARK"),
              mark,
              TradingFormContentV1.ToneV1.TEXT));
      if (height >= 198f) {
        appendPositionExitPriceBlocks(blocks, presenter, labelWidth);
      }
    }
    if (activeBatchCount > 0 && height >= 190f) {
      blocks.add(
          positionTableRow(
              labelWidth,
              session().label("sxb.ui.position.auto_batch_progress", "Auto batch"),
              activeBatchCount
                  + " · "
                  + presenter.activeAutoBatchFilledUnits
                  + "/"
                  + presenter.activeAutoBatchRequestedUnits,
              activeBatchCount > 1
                  ? TradingFormContentV1.ToneV1.NEGATIVE
                  : TradingFormContentV1.ToneV1.ACCENT,
              session().label("sxb.ui.position.auto_batch_remaining", "left"),
              session().sharesText(presenter.activeAutoBatchRemainingUnits),
              TradingFormContentV1.ToneV1.TEXT));
    }
    if (hasPosition) {
      blocks.add(TradingFormContentV1.divider());
      int[] ratios = {25, 50, 75, 100};
      List<TradingFormContentV1.CellV1> ratioCells = new ArrayList<TradingFormContentV1.CellV1>();
      ratioCells.add(
          TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  session().label("sxb.ui.position.close_ratio_short", "平仓"),
                  0.64f,
                  36,
                  UiTextAlignment.LEFT)
              .withFixedWidth(labelWidth));
      for (int ratio : ratios) {
        boolean active = session().positionClosePercentageDraft == ratio;
        ratioCells.add(
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "position-close-ratio-" + ratio,
                    ratio == 100
                        ? session().label("sxb.ui.position.close_all_short", "全部")
                        : ratio + "%",
                    true,
                    active,
                    active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_POSITION_CLOSE_RATIO_PREFIX
                                + ratio)),
                1f,
                34));
      }
      blocks.add(
          TradingFormContentV1.row(26, 4, ratioCells.toArray(new TradingFormContentV1.CellV1[0])));
      String leftActionOption =
          activeBatchCount == 0
              ? TradingTerminalSessionController.OPTION_POSITION_EXIT_PLAN
              : TradingTerminalSessionController.OPTION_TICKET_CANCEL_AUTO_BATCH;
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "position-card-left-action",
                      activeBatchCount == 0
                          ? session().label("sxb.ui.position.exit_plan", "自动退出")
                          : session().label("sxb.ui.position.cancel_auto_batch", "撤销智能单"),
                      activeBatchCount > 0 || longPosition,
                      false,
                      activeBatchCount > 0
                          ? TradingFormContentV1.ToneV1.NEGATIVE
                          : longPosition
                              ? TradingFormContentV1.ToneV1.WARNING
                              : TradingFormContentV1.ToneV1.MUTED,
                      () -> buttonPressed(leftActionOption)),
                  1f,
                  72),
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "position-card-close",
                      session().label("sxb.ui.position.close", "填入平仓单"),
                      true,
                      false,
                      TradingFormContentV1.ToneV1.ACCENT,
                      () -> buttonPressed(TradingTerminalSessionController.OPTION_POSITION_CLOSE)),
                  1.15f,
                  84)));
    }
    return new TradingFormContentV1(blocks);
  }

  /** 构造一行四列键值表：左标签、左数值、右标签、右数值共享固定列宽与统一行高。 */
  private TradingFormContentV1.BlockV1 positionTableRow(
      int labelWidth,
      String leftLabel,
      String leftValue,
      TradingFormContentV1.ToneV1 leftTone,
      String rightLabel,
      String rightValue,
      TradingFormContentV1.ToneV1 rightTone) {
    return TradingFormContentV1.row(
        20,
        6,
        TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                leftLabel,
                1f,
                labelWidth,
                UiTextAlignment.LEFT)
            .withFixedWidth(labelWidth),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            leftTone,
            leftValue,
            1f,
            48,
            UiTextAlignment.RIGHT),
        TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                rightLabel,
                1f,
                labelWidth,
                UiTextAlignment.LEFT)
            .withFixedWidth(labelWidth),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            rightTone,
            rightValue,
            1f,
            48,
            UiTextAlignment.RIGHT));
  }

  /**
   * 向仓位卡追加自动退出摘要行。
   *
   * <p>摘要行延续主表的标签列与左侧数值起点；多个保护计划不把整张卡撑高，只显示首个 计划加剩余数量，完整明细仍由“自动退出”入口进入弹窗查看。
   */
  void appendPositionExitPriceBlocks(
      List<TradingFormContentV1.BlockV1> blocks,
      SessionPresenterProjectionV1 presenter,
      int labelWidth) {
    List<String> summaries = new ArrayList<String>();
    if (presenter.hasSelectedTakeProfit) {
      summaries.add(
          exitPlanPriceSummary(
              session().label("sxb.ui.position.exit_tag.take_profit", "止盈"),
              presenter.selectedTakeProfitRaw,
              presenter.selectedTakeProfitMarginReturnPercentHundredths));
    }
    if (presenter.hasSelectedStopLoss) {
      summaries.add(
          exitPlanPriceSummary(
              session().label("sxb.ui.position.exit_tag.stop_loss", "止损"),
              presenter.selectedStopLossRaw,
              presenter.selectedStopLossMarginReturnPercentHundredths));
    }
    if (presenter.hasSelectedTrailingStop) {
      summaries.add(
          exitPlanPriceSummary(
              session().label("sxb.ui.position.exit_tag.trailing", "追踪"),
              presenter.selectedTrailingStopRaw,
              presenter.selectedTrailingStopMarginReturnPercentHundredths));
    }
    String summaryText;
    TradingFormContentV1.ToneV1 summaryTone;
    if (summaries.isEmpty()) {
      summaryText = session().label("sxb.ui.position.exit_plans_none", "未设置");
      summaryTone = TradingFormContentV1.ToneV1.MUTED;
    } else {
      summaryText = summaries.get(0);
      if (summaries.size() > 1) {
        summaryText +=
            " · "
                + String.format(
                    Locale.ROOT,
                    session().label("sxb.ui.position.exit_plans_more", "%d more"),
                    summaries.size() - 1);
      }
      summaryTone = TradingFormContentV1.ToneV1.INFO;
    }
    blocks.add(
        TradingFormContentV1.row(
            20,
            6,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    session().label("sxb.ui.position.exit_plan", "自动退出"),
                    1f,
                    labelWidth,
                    UiTextAlignment.LEFT)
                .withFixedWidth(labelWidth),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                summaryTone,
                summaryText,
                1f,
                120,
                UiTextAlignment.LEFT)));
  }

  TradingFormContentV1.ToneV1 formToneForColor(Color color) {
    if (session().directionBuy.equals(color)) {
      return TradingFormContentV1.ToneV1.POSITIVE;
    }
    if (session().directionSell.equals(color)) {
      return TradingFormContentV1.ToneV1.NEGATIVE;
    }
    if (WORKSTATION_INFO.equals(color)) {
      return TradingFormContentV1.ToneV1.INFO;
    }
    if (WORKSTATION_WARM.equals(color) || WORKSTATION_ACCENT.equals(color)) {
      return TradingFormContentV1.ToneV1.WARNING;
    }
    if (WORKSTATION_MUTED.equals(color) || WORKSTATION_GRID.equals(color)) {
      return TradingFormContentV1.ToneV1.MUTED;
    }
    return TradingFormContentV1.ToneV1.TEXT;
  }

  String exitPlanPriceSummary(String mode, long triggerRaw, long marginReturnPercentHundredths) {
    return mode
        + " "
        + TradingTerminalSessionController.priceText(Price.ofRaw(triggerRaw))
        + " "
        + String.format(Locale.ROOT, "%+.2f%%", marginReturnPercentHundredths / 100d);
  }

  TradingFormContentV1 accountActionTicketContent(CommittedSnapshotV1 current) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.nav.account", "ACCOUNT").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.VALUE,
            TradingFormContentV1.ToneV1.ACCENT,
            session().money(current.account().cash().minorUnits())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session().money(current.account().cashFree().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.reserved", "Reserved")
                + " "
                + session().money(current.account().orderReserved().minorUnits())
                + "\n"
                + session().label("sxb.ui.runtime.available_to_withdraw", "Available to withdraw")
                + " "
                + session().money(current.availableToWithdrawMinorUnits())));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.ticket.cash_transfer", "CASH TRANSFER")
                .toUpperCase(Locale.ROOT)));
    WalletRecoverySnapshotV1 recoverySnapshot = session().walletRecoverySnapshot();
    boolean normalWalletOperations = recoverySnapshot.normalWalletOperationsAllowed();
    String depositBeforeEdit = session().walletDepositDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session().label("sxb.ui.wallet.custom_deposit", "Custom deposit"),
                0.85f,
                70,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-deposit-input",
                    session().walletDepositDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    normalWalletOperations,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        session().walletDepositDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        session().walletDepositDraft = value == null ? "" : value.trim();
                      }

                      @Override
                      public void cancelled() {
                        session().walletDepositDraft = depositBeforeEdit;
                        renderLocal();
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-deposit-submit",
                    session().label("sxb.ui.wallet.mode.deposit", "Deposit"),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_INLINE_DEPOSIT)),
                1f,
                // “Deposit” 是运行时标准英文按钮，56px 会把单词拆成两行；76px 仍为输入框
                // 保留足够宽度，并让常见金融缩写/单词完整单行显示。
                76)));
    String withdrawBeforeEdit = session().walletWithdrawalDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session().label("sxb.ui.wallet.custom_withdraw", "Custom withdrawal"),
                0.85f,
                70,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-withdraw-input",
                    session().walletWithdrawalDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    normalWalletOperations,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        session().walletWithdrawalDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        session().walletWithdrawalDraft = value == null ? "" : value.trim();
                      }

                      @Override
                      public void cancelled() {
                        session().walletWithdrawalDraft = withdrawBeforeEdit;
                        renderLocal();
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-withdraw-submit",
                    session().label("sxb.ui.wallet.mode.withdraw", "Withdraw"),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_INLINE_WITHDRAW)),
                1f,
                76)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-deposit-preset",
                    String.format(
                        Locale.ROOT,
                        session().label("sxb.ui.wallet.deposit_1000", "Deposit %s"),
                        session()
                            .money(
                                Money.ofCredits(session().tradingSettings.walletDepositCredits())
                                    .minorUnits())),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_DEPOSIT_ONE_THOUSAND)),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-withdraw-preset",
                    String.format(
                        Locale.ROOT,
                        session().label("sxb.ui.wallet.withdraw_1000", "Withdraw %s"),
                        session()
                            .money(
                                Money.ofCredits(session().tradingSettings.walletWithdrawalCredits())
                                    .minorUnits())),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_WITHDRAW_ONE_THOUSAND)),
                1f,
                72)));
    blocks.add(TradingFormContentV1.divider());
    if (!recoverySnapshot.available()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.WARNING,
              session().label("sxb.ui.wallet.recovery_section", "WALLET RECOVERY")
                  + ": "
                  + session().label("sxb.ui.wallet.recovery_unavailable", "evidence unavailable")
                  + "\n"
                  + session()
                      .label(
                          "sxb.ui.wallet.recovery_reload_hint",
                          "Save and fully reload the campaign before trying again.")));
    } else if (recoverySnapshot.statuses().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.INFO,
              session().label("sxb.ui.runtime.position_value", "Position value")
                  + " "
                  + session().money(current.positionValueMinorUnits())
                  + "   "
                  + session().label("sxb.ui.runtime.active_orders", "Active orders")
                  + " "
                  + current.activeOrders().size()));
    } else {
      WalletRecoveryStatusV1 recovery = recoverySnapshot.statuses().get(0);
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.WARNING,
              session().label("sxb.ui.wallet.recovery_section", "WALLET RECOVERY")
                  + ": "
                  + session().walletModeText(recovery.mode())
                  + " "
                  + session().money(recovery.requestedAmount().minorUnits())
                  + "\n"
                  + (recovery.kind() == WalletShortTransactionStatusKindV1.HOST_EFFECT_PENDING
                      ? session().label("sxb.ui.wallet.state.prepared", "Wallet effect pending")
                      : session()
                          .label("sxb.ui.wallet.state.recovery_required", "Recovery required"))
                  + (recovery.compensationApplied()
                      ? " / "
                          + session()
                              .label(
                                  "sxb.ui.wallet.recovery.compensated",
                                  "Reverse compensation confirmed; save and reload")
                      : "")));
    }
    return new TradingFormContentV1(blocks);
  }

  /** 诊断主区使用共享只读滚动态，不再按 Tooltip 高度截断技术详情和事件时间线。 */
  ReadOnlyDataContentV1 diagnosticsMainContent(CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = session().safePersistenceStatus();
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.diagnostic.runtime", "RUNTIME").toUpperCase(Locale.ROOT)));
    String clock = session().label("sxb.ui.diagnostic.not_available", "N/A");
    Optional<FillStagedCommitMarketStateV1> firstMarket =
        snapshot.markets().values().stream().findFirst();
    if (firstMarket.isPresent()) {
      clock =
          session().label("sxb.ui.chart.day", "DAY")
              + " "
              + firstMarket.get().snapshot().dayId()
              + "  "
              + session().label("sxb.ui.chart.axis", "TICK")
              + " "
              + firstMarket.get().snapshot().tick();
    }
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            session().label("sxb.ui.runtime.generation", "Generation")
                + " "
                + TradingTerminalSessionController.shortId(
                    snapshot.observation().generationId().value())
                + "   "
                + clock
                + "   "
                + session().label("sxb.ui.status.data", "DATA")
                + " "
                + session().workstationDataStateText()));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.diagnostic.field.last_runtime_error", "Last read error")
                + " "
                + (session().lastRuntimeFailureCode == null
                        || session().lastRuntimeFailureCode.trim().isEmpty()
                    ? session().label("sxb.ui.diagnostic.overall.ok", "OK")
                    : session().lastRuntimeFailureCode)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.diagnostic.persistence", "PERSISTENCE")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            status.writeAllowed()
                ? ReadOnlyDataContentV1.ToneV1.TEXT
                : ReadOnlyDataContentV1.ToneV1.WARNING,
            session().label("sxb.ui.diagnostic.state", "STATUS")
                + " "
                + status.statusCode()
                + "   "
                + session().label("sxb.ui.diagnostic.field.write_allowed", "WRITE")
                + " "
                + (status.writeAllowed()
                    ? session().label("sxb.ui.status.writable", "Writable")
                    : session().label("sxb.ui.status.read_only", "Read-only"))
                + "   "
                + session().label("sxb.ui.diagnostic.field.map_identity", "MAP")
                + " "
                + (status.mapIdentityStable()
                    ? session().label("sxb.ui.diagnostic.map_stable", "Map stable")
                    : session().label("sxb.ui.diagnostic.map_changed", "Map changed"))));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session()
                .label("sxb.ui.diagnostic.market_health", "MARKET HEALTH")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            session().diagnosticMarketStatusSummary(snapshot)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            session().label("sxb.ui.runtime.positions", "POSITION LOTS")
                + " "
                + snapshot.positionLots().size()
                + "   "
                + session().label("sxb.ui.orders.section", "ACTIVE ORDERS")
                + " "
                + snapshot.activeOrders().size()));
    appendDiagnosticsRiskTimelineBlocks(blocks, snapshot);
    if (session().displaySettings.showParticipantAttribution()) {
      Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
      if (selected.isPresent()) {
        new ParticipantAttributionPanelV1(session().localization, session().snapshot)
            .appendDiagnosticsBlocks(blocks, selected.get());
      }
    }
    if (session().testTools.enabled()) {
      session()
          .testTools
          .activeScenarioSummary()
          .ifPresent(
              summary ->
                  blocks.add(
                      readOnlyText(
                          ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                          ReadOnlyDataContentV1.ToneV1.WARNING,
                          summary)));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  void appendDiagnosticsRiskTimelineBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    RiskEventTimelineViewV1 timeline = session().riskTimeline(snapshot);
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session()
                .productLabel("sxb.ui.risk.timeline.title", "RISK & ORDER EVENTS", "风险与订单事件")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            readOnlyRiskTone(session().sessionWorkstationContext(snapshot)),
            session().productLabel("sxb.ui.risk.timeline.current", "CURRENT RISK", "当前风险")
                + "  "
                + session().currentRiskStateCode(snapshot)));
    if (timeline.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session()
                  .productLabel(
                      "sxb.ui.risk.timeline.empty",
                      "No risk, market availability, or order events in this committed snapshot.",
                      "暂无风险、停牌或订单事件。")));
      return;
    }
    for (RiskEventTimelineViewV1.EventV1 event : timeline.events()) {
      if (event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET && !event.detail().isEmpty()) {
        blocks.add(
            ReadOnlyDataContentV1.highlightedText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                readOnlyRiskEventTone(event.severity()),
                session().riskEventLine(event),
                session().instrumentDisplayName(event.detail()),
                session().companyNameColor(event.detail())));
      } else {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                readOnlyRiskEventTone(event.severity()),
                session().riskEventLine(event)));
      }
    }
  }

  /** 单个账户活动模式已构造完成的正文、工具栏和总数，供统一页脚与页签装配消费。 */
  private static final class AccountActivityBodyV1 {
    final int itemCount;
    final List<ReadOnlyDataContentV1.ActionV1> toolbarActions;
    final List<ReadOnlyDataContentV1.BlockV1> blocks;

    AccountActivityBodyV1(
        int itemCount,
        List<ReadOnlyDataContentV1.ActionV1> toolbarActions,
        List<ReadOnlyDataContentV1.BlockV1> blocks) {
      if (itemCount < 0) {
        throw new IllegalArgumentException("account activity item count must not be negative");
      }
      this.itemCount = itemCount;
      this.toolbarActions =
          Collections.unmodifiableList(
              new ArrayList<ReadOnlyDataContentV1.ActionV1>(toolbarActions));
      this.blocks =
          Collections.unmodifiableList(new ArrayList<ReadOnlyDataContentV1.BlockV1>(blocks));
    }
  }

  String formatTestActionLabel(TerminalTestToolHost.Action action) {
    String value = session().label(action.labelKey(), action.fallbackLabel());
    Object[] args = action.formatArgs();
    return args.length == 0 ? value : String.format(Locale.ROOT, value, args);
  }

  public abstract void buttonPressed(Object buttonId);

  abstract void renderLocal();

  abstract void closeWorkstation();

  abstract void applyCompanyRailSearch();

  abstract void companyRailSearchChanged(String value);

  abstract void companyRailSearchSubmitted(String value);

  abstract void companyRailSearchCancelled();

  /** 按有符号行数移动公司左栏的可见窗口；调用方负责夹紧与原地刷新。 */
  abstract void scrollCompanyListRows(int deltaRows);

  /** 按有符号行数移动行情左栏的可见窗口；调用方负责夹紧与原地刷新。 */
  abstract void scrollMarketListRows(int deltaRows);

  /** 打开当前公司左栏的势力或行业滚动选择浮窗。 */
  abstract void openCompanyFilterPopover(boolean factionFilter);

  /** 关闭当前公司筛选浮窗并恢复筛选按钮焦点。 */
  abstract void closeCompanyFilterPopover();

  abstract void selectMarketScreenerView(int index);

  abstract void syncCompanyRailFocusTargets();

  abstract void updatePositionCloseCardLabels();
}
