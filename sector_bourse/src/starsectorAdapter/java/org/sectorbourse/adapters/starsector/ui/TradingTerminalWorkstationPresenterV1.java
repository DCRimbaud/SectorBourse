/*
 * 职责：把已提交会话投影组织为 retained 页面、票据、上下文条、侧栏和只读表格 Content 规格。
 * 边界：只构造不可变内容模型，不直接写像素或提交交易命令。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import java.awt.Color;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToLongFunction;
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
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarInspectorContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountDashboardContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountInspectorContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyInspectorContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MetricStripViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersDashboardContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersInspectorContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckContentV1;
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
import org.sectorbourse.adapters.starsector.ui.framework.UiCardGridViewContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiProgressPanelContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiSemanticToneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextHighlightV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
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
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.AccountDailyHistoryEntryV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionStatusKindV1;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.AccountCalendarMetricV1;
import org.sectorbourse.ui.AccountCalendarScopeV1;
import org.sectorbourse.ui.AccountCalendarWindowV1;
import org.sectorbourse.ui.AccountPositionFilterV1;
import org.sectorbourse.ui.CompanyNewsCopyV1;
import org.sectorbourse.ui.CompanyNewsEditorialKeyV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.OrdersViewFilterV1;
import org.sectorbourse.ui.PortholeVisualSettingsV1;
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

  /**
   * 账户与公司迷你趋势统一覆盖最近两年日样本。
   *
   * <p>只取 60–90 天时，长期上涨或下跌会被季节性噪声淹没，用户看到的只是局部波动。720 天能跨两个 完整游戏年，同时由共享指标条压到 24
   * 个控制点；该常量只限制展示窗口，不截断任何业务历史或训练数据。
   */
  static final int SPARKLINE_LOOKBACK_DAYS = MetricStripViewV1.MAX_RENDERABLE_SPARKLINE_POINTS;

  String[] campaignClockLines() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return new String[] {
        session().label("sxb.ui.clock.date_unavailable", "DATE --"),
        session().label("sxb.ui.clock.time_unavailable", "--:--")
      };
    }
    CampaignClockAPI clock = Global.getSector().getClock();
    // 顶部日期统一使用 StarsectorCampaignTime 的固定历法格式；原版 getDateString() 会随
    // 本地化和配置变成 “Mar 26, c206” 一类格式，跨日刷新时会突然改变列宽与视觉节奏。
    String date = StarsectorCampaignTime.gameDate(clock);
    int minute = 0;
    Calendar calendar = clock.getCal();
    if (calendar != null) {
      minute = calendar.get(Calendar.MINUTE);
    }
    return new String[] {
      date, String.format(java.util.Locale.ROOT, "%02d:%02d", clock.getHour(), minute)
    };
  }

  /** 观景台右上角使用紧凑日期时间，格式与发布预览和日志时间保持同一 ISO 顺序。 */
  String portholeClockStamp() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return session().label("sxb.ui.clock.date_unavailable", "DATE --")
          + " "
          + session().label("sxb.ui.clock.time_unavailable", "--:--");
    }
    CampaignClockAPI clock = Global.getSector().getClock();
    int minute = 0;
    Calendar calendar = clock.getCal();
    if (calendar != null) {
      minute = calendar.get(Calendar.MINUTE);
    }
    // 舷窗时间同样从规范化的游戏日回显日期，避免负周期或月/日非零填充越过显示边界。
    String date = StarsectorCampaignTime.gameDate(clock);
    return String.format(Locale.ROOT, "%s %02d:%02d", date, clock.getHour(), minute);
  }

  /**
   * 读取当前星区名用于观景台状态条。
   *
   * <p>游戏尚未创建战役、当前地点不可用或宿主查询失败时退回本地化占位，不允许异常穿过 UI 渲染边界。
   */
  String portholeLocationName() {
    try {
      if (Global.getSector() == null) {
        return session().label("sxb.ui.porthole.unknown_location", "Unknown location");
      }
      LocationAPI location = Global.getSector().getCurrentLocation();
      if (location == null) {
        return session().label("sxb.ui.porthole.unknown_location", "Unknown location");
      }
      String name = location.getNameWithNoType();
      if (name == null || name.trim().isEmpty()) {
        return session().label("sxb.ui.porthole.unknown_location", "Unknown location");
      }
      return name.trim();
    } catch (RuntimeException | LinkageError failure) {
      session().logUiWarning("porthole location lookup failed", failure);
      return session().label("sxb.ui.porthole.unknown_location", "Unknown location");
    }
  }

  /** 观景台详情优先显示所选公司真实覆盖的本地市场，缺数据时退回当前星区。 */
  String portholeLocalMarketName() {
    for (GameMarketObservation market : companyMarketObservations(session().selectedInstrumentId)) {
      if (market != null && market.name() != null && !market.name().trim().isEmpty()) {
        return market.name().trim();
      }
    }
    return portholeLocationName();
  }

  /** 观景台风险卡把无持仓和健康风险都归并成“健康”，避免同一种安全状态出现两种文案。 */
  String portholeRiskText(CommittedSnapshotV1 snapshot) {
    if (snapshot == null) {
      return session()
          .label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable.");
    }
    if (snapshot.riskResult().isPresent() && snapshot.riskResult().get().snapshot().isPresent()) {
      StockRiskStatusV1 status = snapshot.riskResult().get().snapshot().get().status();
      if (status == StockRiskStatusV1.NO_EXPOSURE || status == StockRiskStatusV1.HEALTHY) {
        return session().label("sxb.ui.risk.healthy", "Healthy");
      }
    }
    return session().riskStateText(snapshot);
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
          || displayName.equals(session().catalogCompanyDisplayName(entry, locale))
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
    // 0.10.0 关闭槽固定为 82px 的切角装甲按钮；短字号下 Close [ESC]/关闭 [ESC]
    // 能完整放入，同时仍由输入路由处理实际 ESC，不能只留下没有快捷键提示的裸文案。
    return session().localization.text(TerminalLocalization.KEY_CLOSE, "Close") + " [ESC]";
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
            session().label("sxb.ui.header.net_assets", "Net assets"), netAssetsText),
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.header.cash", "Cash"), cashBalanceText),
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.header.debt", "Debt"), totalLiabilitiesText),
        new TradingWorkstationHeaderViewV1.FundsMetricV1(
            session().label("sxb.ui.header.available_margin", "Avail. margin"),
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
    // 0.10.0 结构把舷窗作为右侧独立工作区入口，交易总监与指数紧接行业条之后，
    // 两者在功能未实现前保持禁用占位，不伪造可点击动作。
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
    if (session().companyStatusFilter != null) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "status",
              session().productLabel("sxb.ui.column.status", "Status", "状态"),
              session().companyLifecycleText(session().companyStatusFilter),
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
    // 目标公司轨直接以双行卡片展示名称和交易代码/行业，不再占用一行通用表头。
    String nameHeader = "";
    String statusHeader = "";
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
    int rowCapacity =
        CompanyRailViewV1.rowCapacity(viewHeight, filtersActive, selectionCount, false);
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
      String subtitle = companySelectionSubtitle(selectionKey);
      String status = session().companySelectionStatusText(selectionKey);
      if (name.isEmpty() || status.isEmpty()) {
        continue;
      }
      rows.add(
          new CompanyRailContentV1.RowV1(
              selectionKey,
              name,
              subtitle,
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

  /** 返回公司轨次行摘要：目录公司显示交易代码与行业，上市公司显示所属行业。 */
  String companySelectionSubtitle(String key) {
    if (key.startsWith("instrument:")) {
      CompanyLifecycleStateV1 state =
          session().companyForInstrumentPresentation(key.substring("instrument:".length()));
      return state == null
          ? session().label("sxb.ui.company.not_available", "N/A")
          : session().sectorDisplayName(state.identity().normalizedSector());
    }
    String companyId = key.substring("catalog:".length());
    return session()
        .companyCatalog
        .findByCompanyId(companyId)
        .map(
            entry ->
                entry.ticker() + " · " + session().companyCategoryDisplayName(entry.categoryId()))
        .orElse(session().label("sxb.ui.company.not_available", "N/A"));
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
      entry =
          session()
              .companyCatalog
              .findForSector(factionId, categoryId, company.identity().normalizedSector());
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
        projection.sectorAggregates;
    List<MarketSectorAggregate> sectorAggregates =
        new ArrayList<MarketSectorAggregate>(rawSectorAggregates.size());
    for (TradingRuntimeSessionV1.SectorAggregateV1 value : rawSectorAggregates) {
      sectorAggregates.add(session().new MarketSectorAggregate(value));
    }
    MarketBreadthViewV1 screenerBreadth =
        projection.screenerBreadth == null ? new MarketBreadthViewV1() : projection.screenerBreadth;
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
    boolean companyHeatmap =
        session().marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
            && session().marketHeatmapScope == MarketHeatmapScope.COMPANY;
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
      if (companyHeatmap) {
        String industryLabel =
            session().label("sxb.ui.market.sector_filter", "Industry filter")
                + (session().marketSectorFilter == null
                    ? ""
                    : " · " + session().marketSectorDisplayName(session().marketSectorFilter));
        // 公司热力图直接提供行业筛选入口，与点击行业块下钻共用 marketSectorFilter；
        // 选中态只表示存在行业条件，具体行业名已写入按钮文案，避免另造第二份筛选状态。
        toolbar.add(
            new MarketScreenerContentV1.ActionV1(
                "market-industry-filter",
                industryLabel,
                true,
                session().marketSectorFilter != null,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_MARKET_INDUSTRY_FILTER)));
      }
      // 排行不再常驻在热力图下方：按钮按当前聚合口径打开对应板块或公司排行，
      // 浮层内部仍读取本方法构造的同一份行集合，避免展示口径出现第二套统计。
      toolbar.add(
          new MarketScreenerContentV1.ActionV1(
              "market-open-ranking",
              session()
                  .label(
                      companyHeatmap
                          ? "sxb.ui.market.company_ranking"
                          : "sxb.ui.market.sector_ranking",
                      companyHeatmap ? "Company ranking" : "Sector ranking"),
              true,
              session().marketRankingOpen,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_RANKING_OPEN)));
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
    if (session().marketSectorFilter != null && !companyHeatmap) {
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
    List<MarketScreenerContentV1.ColumnV1> columns =
        session().marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST || companyHeatmap
            ? marketScreenerListColumns()
            : marketSectorRankingColumns();
    List<MarketScreenerContentV1.RowV1> rows;
    List<MarketScreenerContentV1.HeatmapTileV1> tiles = Collections.emptyList();
    MarketScreenerContentV1.CompanyCardV1 companyCard = null;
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
      // 公司热力图一次投影全部筛选结果，但固定视图会把全部色块压进当前红框视口；
      // 不按页截断公司，也不以最小面积抬高小公司权重。极小色块只省略文字，缩放查看留待后续批次。
      tiles = session().marketCompanyHeatTiles(snapshot, screened);
      rows = session().marketScreenerRows(snapshot, screened);
      companyCard = marketCompanyCardContent(snapshot, rows);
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
        .breadth(advancing, declining, unchanged)
        .list(
            session().marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? rankingTitle
                : listTitle,
            columns,
            rows,
            selectedRowId,
            rowListener)
        .heatmap(heatmapTitle, tiles, heatmapListener)
        .heatmapFitsViewport(companyHeatmap)
        .companyCard(companyCard)
        .pager(pager)
        .emptyMessage(emptyMessage)
        .footnote("")
        .build();
  }

  /**
   * 把当前热力图选中公司投影成非模态浮卡规格。
   *
   * <p>这里复用已经由 Rust 会话投影整理好的行情行：公司名、行业、最新价、周期涨跌、资产规模与状态 必须与列表页保持同一口径。行情页右栏删除后，原“公司与持仓”五行也在这里从同一
   * committed snapshot、公司生命周期投影和持仓投影取值，再作为浮卡详情区渲染，不能在 View 层二次构造
   * 第二套业务事实。选中公司不在当前筛选结果中或快照缺失时立即关闭浮卡意图，避免刷新后浮卡 仍挂在不可见的旧标的上。
   */
  MarketScreenerContentV1.CompanyCardV1 marketCompanyCardContent(
      CommittedSnapshotV1 snapshot, List<MarketScreenerContentV1.RowV1> rows) {
    String instrumentId = session().selectedInstrumentId;
    if (!session().marketCompanyCardOpen
        || snapshot == null
        || instrumentId == null
        || rows == null) {
      return null;
    }
    MarketScreenerContentV1.RowV1 selected = null;
    for (MarketScreenerContentV1.RowV1 row : rows) {
      if (row != null && instrumentId.equals(row.rowId())) {
        selected = row;
        break;
      }
    }
    if (selected == null || selected.cells().size() < 6) {
      session().marketCompanyCardOpen = false;
      return null;
    }
    List<String> cells = selected.cells();
    String industry = cells.get(1);
    String ticker = instrumentTickerForCard(instrumentId);
    String subtitle = ticker.isEmpty() ? industry : industry + " · " + ticker;
    List<MarketScreenerContentV1.CardMetricV1> metrics =
        Arrays.asList(
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.market.column.last", "最新价"),
                cells.get(2),
                "-".equals(cells.get(2))
                    ? MarketScreenerContentV1.ToneV1.MUTED
                    : MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.market.column.period", "周期涨跌"),
                cells.get(3),
                selected.tone()),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.market.column.size", "资产规模"),
                cells.get(4),
                "-".equals(cells.get(4))
                    ? MarketScreenerContentV1.ToneV1.MUTED
                    : MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.market.column.status", "状态"),
                cells.get(5),
                MarketScreenerContentV1.ToneV1.MUTED));
    // 右侧市场信息栏已从行情页删除，“公司与持仓”数据不能跟着丢失：
    // 这里沿用检查器的同一快照投影与格式化口径，把五行迁入选中公司的非模态浮卡。
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    Optional<FillStagedCommitMarketStateV1> selectedMarket = session().selectedMarket(snapshot);
    String notAvailable = session().label("sxb.ui.company.not_available", "不可用");
    String marketCap =
        company != null && selectedMarket.isPresent()
            ? session().companyMarketCapText(instrumentId, selectedMarket.get())
            : notAvailable;
    String coveredMarkets =
        company == null ? notAvailable : Integer.toString(company.coveredMarketIds().size());
    String lastUpdated =
        company == null || company.lastValidObservationGameDay() < 0L
            ? notAvailable
            : StarsectorCampaignTime.gameDate(company.lastValidObservationGameDay());
    PositionAggregateV1 position = presenter.positionAggregatesById.get(instrumentId);
    String unitsText =
        position == null ? "0" : position.overflow ? "-" : Long.toString(position.signedUnits);
    String activeOrders = Integer.toString(presenter.selectedActiveOrderCount);
    List<MarketScreenerContentV1.CardMetricV1> companyDetails =
        Arrays.asList(
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.company.market_cap", "当前市值"),
                marketCap,
                notAvailable.equals(marketCap)
                    ? MarketScreenerContentV1.ToneV1.MUTED
                    : MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.company.covered_markets", "覆盖市场"),
                coveredMarkets,
                notAvailable.equals(coveredMarkets)
                    ? MarketScreenerContentV1.ToneV1.MUTED
                    : MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.company.last_observation", "最近更新"),
                lastUpdated,
                notAvailable.equals(lastUpdated)
                    ? MarketScreenerContentV1.ToneV1.MUTED
                    : MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.company.player_holding_coverage", "当前持仓"),
                unitsText,
                MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                session().label("sxb.ui.company.active_orders", "活动委托"),
                activeOrders,
                MarketScreenerContentV1.ToneV1.TEXT));
    String watchlistLabel =
        session().watchlistInstrumentIds.contains(instrumentId)
            ? session().label("sxb.ui.watchlist.remove", "移除自选")
            : session().label("sxb.ui.watchlist.add", "加入自选");
    return new MarketScreenerContentV1.CompanyCardV1(
        instrumentId,
        cells.get(0),
        session().companyNameColor(instrumentId),
        subtitle,
        metrics,
        session().label("sxb.ui.market.inspector.profile", "公司与持仓"),
        companyDetails,
        session().label("sxb.ui.market.enter_trade", "进入交易"),
        () ->
            buttonPressed(
                TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId),
        watchlistLabel,
        session().watchlistInstrumentIds.contains(instrumentId),
        () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE),
        session().label("sxb.ui.company_card.close", "关闭"),
        () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_COMPANY_CARD_CLOSE),
        session().marketCompanyCardNormalizedX,
        session().marketCompanyCardNormalizedY,
        (normalizedX, normalizedY) -> {
          session().marketCompanyCardNormalizedX = normalizedX;
          session().marketCompanyCardNormalizedY = normalizedY;
        });
  }

  /**
   * 查询精选公司目录中的交易短码，仅用于浮卡副标题。
   *
   * <p>先按稳定公司身份查找；未命中时沿用现有公司投影的行业目录回退。两者都缺失时返回空串， 让副标题自然退化为行业名，绝不从公司显示名截字伪造 ticker。
   */
  String instrumentTickerForCard(String instrumentId) {
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    Optional<CompanyCatalogEntryV1> entry =
        session().companyCatalog.findByCompanyId(company.identity().companyId());
    if (!entry.isPresent()) {
      String categoryId = CompanyCategoryResolverV1.resolve(company.identity().normalizedSector());
      entry =
          session()
              .companyCatalog
              .findForSector(
                  company.identity().factionId(),
                  categoryId,
                  company.identity().normalizedSector());
    }
    return entry.isPresent() ? entry.get().ticker() : "";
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
        projection.marketBreadth == null ? new MarketBreadthViewV1() : projection.marketBreadth;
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
    if (projection.hasBestPeriodPerformer) {
      String instrumentId = projection.bestPeriodInstrumentId;
      bestName = session().instrumentDisplayName(instrumentId);
      bestColor = session().companyNameColor(instrumentId);
      bestReturn =
          session()
              .marketReturnSummary(snapshot, instrumentId, snapshot.markets().get(instrumentId));
    }
    if (projection.hasWorstPeriodPerformer) {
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
    List<TradingRuntimeSessionV1.SectorAggregateV1> sectorAggregates = projection.sectorAggregates;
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
    PortholeVisualSettingsV1 visualSettings = session().portholeVisualSettings;
    String localMarketStatus =
        session().label("sxb.ui.porthole.local_market_open", "Local market open");
    Optional<FillStagedCommitMarketStateV1> selectedMarket = session().selectedMarket(snapshot);
    if (selectedMarket.isPresent()
        && !"TRADABLE".equals(selectedMarket.get().availability().name())) {
      localMarketStatus = session().availabilityText(selectedMarket.get().availability());
    }
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.PORTHOLE), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            portholeLocationName(), portholeClockStamp(), ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(
            portholeLocalMarketName() + " · " + localMarketStatus,
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            session().label("sxb.ui.porthole.controls.frame_glow", "Frame glow")
                + " · "
                + visualSettings.frameGlowPercent()
                + "%",
            ContextHeaderContentV1.ToneV1.INFO);
  }

  /**
   * 只刷新观景台顶部状态条，不重建 1760px 主页面。
   *
   * <p>滑杆拖动或开关变化时，右侧控件自己已经完成局部重绘；这里仅把“边框高光”的新读数 同步到旧 ContextHeader，避免整页重建打断拖动，也避免顶栏继续显示旧百分比。
   */
  void refreshPortholeContextHeader() {
    if (contextHeaderView == null) {
      return;
    }
    if (contextHeaderView.updateContent(stockContextHeaderContent())) {
      contextHeaderLayoutDirty = true;
    }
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
        return session().label("sxb.ui.context.porthole", "Observation Deck");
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
    if (session().directionUp.equals(color) || session().directionBuy.equals(color)) {
      return ContextHeaderContentV1.ToneV1.POSITIVE;
    }
    if (session().directionDown.equals(color) || session().directionSell.equals(color)) {
      return ContextHeaderContentV1.ToneV1.NEGATIVE;
    }
    if (legacyWarningTextColor().equals(color) || WORKSTATION_WARM.equals(color)) {
      return ContextHeaderContentV1.ToneV1.WARNING;
    }
    if (WORKSTATION_INFO.equals(color)) {
      return ContextHeaderContentV1.ToneV1.INFO;
    }
    if (WORKSTATION_ACCENT.equals(color)) {
      return ContextHeaderContentV1.ToneV1.ACCENT;
    }
    if (legacyMutedTextColor().equals(color) || WORKSTATION_MUTED.equals(color)) {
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
      return catalogCompanyDashboardContent(catalogCompany.get());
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
        return companyOperationsDashboardContent(state, instrumentId, selected.get());
      case FINANCIALS:
        return companyFinancialsDashboardContent(instrumentId, selected.get());
      case OWNERSHIP:
        return companyOwnershipDashboardContent(state, instrumentId, selected.get());
      case NEWS:
        return companyNewsBoardContent(selected.get(), viewportHeight);
      case OVERVIEW:
        return companyOverviewDashboardContent(state, selected.get());
      default:
        return companyUnavailableContent(
            session()
                .label(
                    "sxb.ui.company.section_unavailable",
                    "No committed evidence is available for this section."));
    }
  }

  /**
   * 新公司概览页：把原本的纯文字堆叠收敛到指标、信号、覆盖证据和近期新闻四个区块。
   *
   * <p>所有数值仍来自同一个 committed market 与 Rust 投影；未被目标布局展示的字段已迁移到 右侧检查器或对应下钻页签，不在绘制阶段重新计算，也不生成示例方向。
   */
  CompanyResearchContentV1 companyOverviewDashboardContent(
      CompanyLifecycleStateV1 state, FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    CompanyResearchContentV1.MetricsBlockV1 metrics = companyOverviewMetricBlock(state, market);
    CompanyResearchContentV1.SignalPanelV1 signal = companySignalPanel(state, instrumentId, market);
    CompanyResearchContentV1.CoveragePanelV1 coverage = companyCoveragePanel(state, instrumentId);
    CompanyResearchContentV1.NewsFeedBlockV1 news = companyOverviewNewsFeed(market);
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.overview(metrics, signal, coverage, news)),
        null);
  }

  /** 目录候选没有市场和财务投影，但必须用同一 dashboard 模型呈现“无证据”而不是伪造数值。 */
  CompanyResearchContentV1 catalogCompanyDashboardContent(CompanyCatalogEntryV1 entry) {
    if (session().companyResearchSection == CompanyResearchSectionV1.NEWS) {
      return catalogCompanyEmptyNewsBoard();
    }
    if (session().companyResearchSection != CompanyResearchSectionV1.OVERVIEW) {
      return catalogCompanyEmptyBreakdown(entry);
    }
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    CompanyResearchContentV1.MetricsBlockV1 metrics =
        CompanyResearchContentV1.metrics(
            "",
            Arrays.asList(
                new CompanyResearchContentV1.MetricV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.dashboard.catalog_status", "Listing status", "上市状态"),
                    session().catalogCompanyShortStatusText(entry),
                    "",
                    CompanyResearchContentV1.ToneV1.INFO),
                new CompanyResearchContentV1.MetricV1(
                    session().label("sxb.ui.company.faction", "Faction"),
                    session().factionDisplayName(entry.factionId()),
                    entry.ticker(),
                    CompanyResearchContentV1.ToneV1.TEXT),
                new CompanyResearchContentV1.MetricV1(
                    session().label("sxb.ui.company.industry", "Industry"),
                    session().companyCategoryDisplayName(entry.categoryId()),
                    "",
                    CompanyResearchContentV1.ToneV1.TEXT),
                new CompanyResearchContentV1.MetricV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.dashboard.catalog_evidence", "Market evidence", "市场证据"),
                    notAvailable,
                    session().catalogCompanyStatusText(entry),
                    CompanyResearchContentV1.ToneV1.MUTED)));
    CompanyResearchContentV1.SignalPanelV1 signal =
        new CompanyResearchContentV1.SignalPanelV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.signal_title",
                    "Operating & valuation signal",
                    "当前经营与估值信号"),
            session().label("sxb.ui.company.news_neutral", "Neutral"),
            CompanyResearchContentV1.ToneV1.MUTED,
            0L,
            0L,
            notAvailable,
            notAvailable,
            Collections.singletonList(
                new CompanyResearchContentV1.ProgressItemV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.dashboard.market_evidence",
                            "Listed market evidence",
                            "上市市场证据"),
                    notAvailable,
                    0f,
                    CompanyResearchContentV1.ToneV1.MUTED)),
            Collections.<CompanyResearchContentV1.QuarterRowV1>emptyList(),
            "",
            session()
                .productLabel(
                    "sxb.ui.company.catalog_unavailable",
                    "This company is not listed yet.",
                    "该公司尚未上市。"));
    CompanyResearchContentV1.CoveragePanelV1 coverage =
        new CompanyResearchContentV1.CoveragePanelV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.coverage_title", "Research coverage", "研究覆盖"),
            notAvailable,
            0f,
            Arrays.asList(
                new CompanyResearchContentV1.StatV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.dashboard.covered_markets_stat",
                            "Covered markets",
                            "覆盖市场"),
                    "0"),
                new CompanyResearchContentV1.StatV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.dashboard.observation_windows_stat",
                            "Observation windows",
                            "观察窗口"),
                    "0")),
            session()
                .productLabel(
                    "sxb.ui.company.industry_supply", "Industry & primary supply", "行业与主要供给商品"),
            notAvailable,
            session().label("sxb.ui.company.covered_markets", "Covered markets"),
            Collections.<String>emptyList(),
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.coverage_evidence", "Coverage evidence", "覆盖来源"),
            Collections.<CompanyResearchContentV1.ProgressItemV1>emptyList());
    CompanyResearchContentV1.NewsFeedBlockV1 news =
        CompanyResearchContentV1.newsFeed(
            session().productLabel("sxb.ui.company.dashboard.recent_news", "Recent news", "近期资讯"),
            "",
            null,
            Collections.<CompanyResearchContentV1.NewsCardV1>emptyList());
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.overview(metrics, signal, coverage, news)),
        null);
  }

  private CompanyResearchContentV1 catalogCompanyEmptyBreakdown(CompanyCatalogEntryV1 entry) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    CompanyResearchSectionV1 section = session().companyResearchSection;
    String title = session().label(section.labelKey(), section.fallbackLabel());
    String subtitle =
        session()
            .productLabel(
                "sxb.ui.company.catalog_unavailable",
                "Catalog candidate: no listed market evidence in this save.",
                "目录候选：当前存档没有对应的上市市场证据。");
    List<CompanyResearchContentV1.ProgressItemV1> primaryRows =
        Collections.singletonList(
            new CompanyResearchContentV1.ProgressItemV1(
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.catalog_evidence", "Listing evidence", "上市证据"),
                notAvailable,
                0f,
                CompanyResearchContentV1.ToneV1.MUTED));
    List<CompanyResearchContentV1.DetailRowV1> detailRows =
        Collections.singletonList(
            new CompanyResearchContentV1.DetailRowV1(
                session().label("sxb.ui.company.catalog_state", "Catalog state"),
                session().catalogCompanyStatusText(entry),
                session().catalogCompanyShortStatusText(entry),
                CompanyResearchContentV1.ToneV1.INFO));
    List<CompanyResearchContentV1.KeyValueV1> summaryRows =
        Collections.singletonList(
            new CompanyResearchContentV1.KeyValueV1(
                session().label("sxb.ui.company.catalog_state", "Catalog state"),
                session().catalogCompanyShortStatusText(entry)));
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.breakdown(
                title,
                subtitle,
                Arrays.asList(
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.faction", "Faction"),
                        session().factionDisplayName(entry.factionId()),
                        entry.ticker(),
                        CompanyResearchContentV1.ToneV1.TEXT),
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.industry", "Industry"),
                        session().companyCategoryDisplayName(entry.categoryId()),
                        "",
                        CompanyResearchContentV1.ToneV1.TEXT),
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.catalog_state", "Catalog state"),
                        session().catalogCompanyShortStatusText(entry),
                        "",
                        CompanyResearchContentV1.ToneV1.INFO)),
                title,
                primaryRows,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.coverage_evidence", "Coverage evidence", "覆盖来源"),
                Collections.<String>emptyList(),
                subtitle,
                0f,
                notAvailable,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.key_snapshot", "Catalog detail", "目录明细"),
                detailRows,
                session()
                    .productLabel("sxb.ui.company.dashboard.key_snapshot", "Key snapshot", "关键摘要"),
                summaryRows)),
        null);
  }

  private CompanyResearchContentV1 catalogCompanyEmptyNewsBoard() {
    String empty =
        session()
            .productLabel(
                "sxb.ui.company.catalog_unavailable",
                "Catalog candidates have no listed-company news in this save.",
                "目录候选在当前存档中没有上市公司资讯。");
    List<CompanyResearchContentV1.NewsFilterV1> filters =
        Arrays.asList(
            catalogNewsFilter(
                "all", session().productLabel("sxb.ui.company.news_filter.all", "All", "全部"), true),
            catalogNewsFilter(
                "operations",
                session().productLabel("sxb.ui.company.news_filter.operations", "Operations", "经营"),
                false),
            catalogNewsFilter(
                "risk",
                session().productLabel("sxb.ui.company.news_filter.risk", "Risk", "风险"),
                false),
            catalogNewsFilter(
                "market",
                session().productLabel("sxb.ui.company.news_filter.market", "Market", "行情"),
                false),
            catalogNewsFilter(
                "corporate",
                session().productLabel("sxb.ui.company.news_filter.corporate", "Corporate", "公司行动"),
                false),
            catalogNewsFilter(
                "report",
                session().productLabel("sxb.ui.company.news_filter.report", "Reports", "经营报告"),
                false));
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.newsBoard(
                session().productLabel("sxb.ui.company.news_title", "Company news", "公司资讯"),
                filters,
                session().productLabel("sxb.ui.company.news_period_all", "All history", "全部历史"),
                Collections.<CompanyResearchContentV1.NewsCardV1>emptyList(),
                empty)),
        null);
  }

  private static CompanyResearchContentV1.NewsFilterV1 catalogNewsFilter(
      String id, String label, boolean selected) {
    return new CompanyResearchContentV1.NewsFilterV1(
        id,
        label,
        selected,
        false,
        () -> {
          // 目录候选不存在已上市新闻流；按钮保持禁用，不允许伪造筛选结果。
        });
  }

  private CompanyResearchContentV1.MetricsBlockV1 companyOverviewMetricBlock(
      CompanyLifecycleStateV1 state, FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session().companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    String priceCaption = session().sectorDisplayName(state.identity().normalizedSector());
    CompanyResearchContentV1.ToneV1 priceTone = CompanyResearchContentV1.ToneV1.FOCUS;
    CommittedSnapshotV1 snapshot = session().displaySnapshot().orElse(null);
    float[] priceTrend = companyPriceSparkline(snapshot, instrumentId, market);
    if (snapshot != null) {
      ViewV1 sessionReturn = session().currentSessionReturnSummary(snapshot, instrumentId, market);
      if (sessionReturn.available()) {
        // 指标卡紧挨着“最新价”，用当日涨跌作为副标题比再重复一次所属行业更直接；
        // 方向色复用与顶栏/检查器相同的当日收益结论，避免同一价格在不同区域颜色不一致。
        priceCaption =
            session().marketReturnText(sessionReturn)
                + " "
                + session().label("sxb.ui.company.session_change", "Session");
        priceTone = companyDirectionTone(sessionReturn.changePpm());
      }
    }
    PeriodFinancials latestQuarter =
        periodFinancials(
            financial.orElse(null),
            CompanyNewsCopyV1.ReportPeriodV1.QUARTER,
            market.snapshot().dayId());
    String operatingChange = periodComparisonText(latestQuarter);
    CompanyResearchContentV1.ToneV1 operatingTone =
        !operatingResult.isPresent()
            ? CompanyResearchContentV1.ToneV1.MUTED
            : latestQuarter.hasComparison
                ? periodComparisonTone(latestQuarter)
                : CompanyResearchContentV1.ToneV1.INFO;
    String operatingCaption =
        operatingResult.isPresent()
            ? session().label("sxb.ui.company.operating_result", "Monthly result (est.)")
                + " "
                + session().signedMoney(operatingResult.getAsLong())
                + (operatingChange.isEmpty() ? "" : " · " + operatingChange)
            : session().label("sxb.ui.company.not_available", "N/A");
    return CompanyResearchContentV1.metrics(
        "",
        Arrays.asList(
            new CompanyResearchContentV1.MetricV1(
                session().label("sxb.ui.workstation.last", "LAST"),
                TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
                priceCaption,
                priceTone,
                priceTrend),
            new CompanyResearchContentV1.MetricV1(
                session().label("sxb.ui.company.market_cap", "Market cap"),
                session().companyMarketCapText(instrumentId, market),
                "",
                CompanyResearchContentV1.ToneV1.TEXT,
                // 冻结股本下市值与价格只差常数倍，复用同一真实价格走势不会改变形状，
                // 也不额外读取一次历史数据。
                priceTrend),
            new CompanyResearchContentV1.MetricV1(
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.monthly_operating_income",
                        "Monthly operating income",
                        "月经营收入"),
                financial.isPresent()
                    ? financialMetricText(financial.get().income())
                    : session().label("sxb.ui.company.not_available", "N/A"),
                operatingCaption,
                operatingTone),
            new CompanyResearchContentV1.MetricV1(
                session().label("sxb.ui.company.fundamental_reference", "Fundamental reference"),
                valuation.isPresent()
                    ? TradingTerminalSessionController.priceText(
                        valuation.get().fundamentalReferencePrice())
                    : session().label("sxb.ui.company.not_available", "N/A"),
                valuation.isPresent()
                    ? session().label("sxb.ui.company.valuation_signal", "Valuation gap")
                        + " "
                        + valuationPercentText(valuation.get().valuationGapPpm())
                    : "",
                valuation.isPresent()
                    ? companyDirectionTone(valuation.get().valuationGapPpm())
                    : CompanyResearchContentV1.ToneV1.MUTED)));
  }

  /**
   * 从会话已缓存的真实价格历史取最近最多 720 个交易日日收盘，供概览价格/市值卡绘制迷你走势。
   *
   * <p>只在公司页内容重建时调用一次；复用图表已缓存的 ABI 分页结果，不新增 ABI 读取，不伪造缺失历史。 原始历史若含同日多
   * tick，只保留当日最后一个已提交样本，确保横轴是交易日而不是任意 tick 数； 末点再与当前已提交清洁价对齐。不足共享渲染器要求的门槛时由视图退回纯文字，避免新上市公司的
   * 少量点被放大成假趋势。
   */
  private float[] companyPriceSparkline(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    if (snapshot == null || market == null) {
      return new float[0];
    }
    List<CommittedPriceSampleV1> source =
        session().committedPriceHistory(snapshot, instrumentId, false);
    return buildCompanyPriceSparkline(
        source, market.snapshot().dayId(), market.snapshot().cleanMark().raw());
  }

  /** 纯序列投影：按交易日去重、取最近最多 720 日并以当前清洁价覆盖末日，便于定向回归。 */
  static float[] buildCompanyPriceSparkline(
      List<CommittedPriceSampleV1> source, long currentDay, long currentCloseRaw) {
    if (source == null || source.size() < 2) {
      return new float[0];
    }
    // 历史按时间升序返回；从尾端向前只收集最多 720 个不同交易日，避免每家公司重建时扫描整页
    // 最多 5,000 条历史。使用原始 float[] 暂存，避免为两年日样本额外创建数百个 Float 装箱对象。
    // 未来日号属于跨快照不一致证据，直接跳过，不能画进当前收盘价之前。
    float[] newestFirst = new float[SPARKLINE_LOOKBACK_DAYS];
    long lastDay = Long.MAX_VALUE;
    long newestDay = Long.MIN_VALUE;
    int newestCount = 0;
    for (int index = source.size() - 1;
        index >= 0 && newestCount < SPARKLINE_LOOKBACK_DAYS;
        index--) {
      CommittedPriceSampleV1 sample = source.get(index);
      if (sample == null || sample.dayId() > currentDay || sample.dayId() == lastDay) {
        continue;
      }
      if (newestCount == 0) {
        newestDay = sample.dayId();
      }
      newestFirst[newestCount++] = (float) sample.price().raw();
      lastDay = sample.dayId();
    }
    if (newestCount == 0) {
      return new float[0];
    }
    float currentClose = (float) currentCloseRaw;
    if (newestDay == currentDay) {
      // 只有“今天”这一个新的交易日时，历史已被同日去重或全部缺失；单点不是折线，
      // 必须返回空数组满足共享 2..720 点契约，不能让内容模型构造函数抛异常。
      if (newestCount < 2) {
        return new float[0];
      }
      newestFirst[0] = currentClose;
      float[] trend = new float[newestCount];
      for (int index = 0; index < newestCount; index++) {
        trend[index] = newestFirst[newestCount - 1 - index];
      }
      return trend;
    }
    if (newestDay < currentDay) {
      int outputCount = Math.min(SPARKLINE_LOOKBACK_DAYS, newestCount + 1);
      int historicalCount = outputCount - 1;
      float[] trend = new float[outputCount];
      // newestFirst 是倒序采样；只保留最靠近当前日的 historicalCount 条，再反向写成
      // “旧 → 新”，最后追加当前清洁价。旧错误写法把现价放首端，会让首尾方向反转。
      for (int outputIndex = 0; outputIndex < historicalCount; outputIndex++) {
        trend[outputIndex] = newestFirst[historicalCount - 1 - outputIndex];
      }
      trend[historicalCount] = currentClose;
      return trend;
    }
    // 未来样本此前已跳过，且 newestCount 已保证非零，因此这里只可能是快照关系自相矛盾。
    // 失败关闭为空走势，绝不把顺序可疑的数据伪装成可绘制趋势。
    return new float[0];
  }

  private CompanyResearchContentV1.SignalPanelV1 companySignalPanel(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1.SignalBalanceV1> balance =
        session().companySignalBalanceForDisplay(market);
    long bullishWeight = balance.isPresent() ? balance.get().bullishWeightRaw() : 0L;
    long bearishWeight = balance.isPresent() ? balance.get().bearishWeightRaw() : 0L;
    long total = bullishWeight + bearishWeight;
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    String bullishText =
        total > 0L
            ? session().productLabel("sxb.ui.company.dashboard.bullish_share", "Bullish", "多")
                + " "
                + String.format(Locale.ROOT, "%.1f%%", 100d * bullishWeight / total)
            : notAvailable;
    String bearishText =
        total > 0L
            ? session().productLabel("sxb.ui.company.dashboard.bearish_share", "Bearish", "空")
                + " "
                + String.format(Locale.ROOT, "%.1f%%", 100d * bearishWeight / total)
            : notAvailable;
    String stanceLabel =
        total <= 0L
            ? session().label("sxb.ui.company.news_neutral", "Neutral")
            : companySignalDirectionText(bullishWeight - bearishWeight);
    CompanyResearchContentV1.ToneV1 stanceTone =
        total <= 0L
            ? CompanyResearchContentV1.ToneV1.MUTED
            : companyDirectionTone(bullishWeight - bearishWeight);
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    PeriodFinancials latestQuarter =
        periodFinancials(
            financial.orElse(null),
            CompanyNewsCopyV1.ReportPeriodV1.QUARTER,
            market.snapshot().dayId());
    Optional<CompanyValuationGapReadViewV1> valuation =
        session().companyValuationGapForDisplay(instrumentId, market);
    List<CompanyResearchContentV1.ProgressItemV1> drivers =
        new ArrayList<CompanyResearchContentV1.ProgressItemV1>();
    if (financial.isPresent()) {
      OptionalLong operatingResult = financial.get().operatingResultMinorUnits();
      OptionalLong completeIncome = financial.get().income().completeSumMinorUnits();
      float margin =
          operatingResult.isPresent()
                  && completeIncome.isPresent()
                  && completeIncome.getAsLong() > 0L
              ? clamp01((float) operatingResult.getAsLong() / (float) completeIncome.getAsLong())
              : 0f;
      drivers.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session().label("sxb.ui.company.operating_flash", "Operating flash"),
              operatingResult.isPresent()
                  ? session().signedMoney(operatingResult.getAsLong())
                  : notAvailable,
              margin,
              operatingResult.isPresent()
                  ? latestQuarter.hasComparison
                      ? periodComparisonTone(latestQuarter)
                      : CompanyResearchContentV1.ToneV1.INFO
                  : CompanyResearchContentV1.ToneV1.MUTED));
    } else {
      drivers.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session().label("sxb.ui.company.operating_flash", "Operating flash"),
              notAvailable,
              0f,
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    if (valuation.isPresent()) {
      float pricedToReference =
          valuation.get().fundamentalReferencePrice().raw() <= 0L
              ? 0f
              : clamp01(
                  (float) market.snapshot().cleanMark().raw()
                      / (float) valuation.get().fundamentalReferencePrice().raw());
      drivers.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
              valuationPercentText(valuation.get().valuationGapPpm()),
              pricedToReference,
              companyDirectionTone(valuation.get().valuationGapPpm())));
    } else {
      drivers.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
              notAvailable,
              0f,
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    drivers.add(
        new CompanyResearchContentV1.ProgressItemV1(
            session().label("sxb.ui.company.coverage", "Coverage"),
            companyCoveragePercentText(state),
            companyCoverageFraction(state),
            CompanyResearchContentV1.ToneV1.INFO));
    // 四季柱状图把不同规模的季度利润按最大值归一化，柱子既不代表真实累计金额，
    // 也无法说明利润从哪里变化；玩家在季度简报和当前经营/估值指标里已经能读到同一事实。
    // 这里改为真实数字表，保留季度、经营结果与环比三列，无历史季度时整块不显示。
    List<CompanyResearchContentV1.QuarterRowV1> quarterlyRows =
        companyQuarterRows(financial.orElse(null));
    String quarterlyTitle =
        quarterlyRows.isEmpty()
            ? ""
            : session()
                .productLabel(
                    "sxb.ui.company.dashboard.quarterly_table", "Quarter snapshot", "季度快照");
    return new CompanyResearchContentV1.SignalPanelV1(
        session()
            .productLabel(
                "sxb.ui.company.dashboard.signal_title",
                "Operating & valuation signal",
                "当前经营与估值信号"),
        stanceLabel,
        stanceTone,
        bullishWeight,
        bearishWeight,
        bullishText,
        bearishText,
        drivers,
        quarterlyRows,
        quarterlyTitle,
        companyObservationText(state));
  }

  /**
   * 把最近四个真实季度整理成可直接核对的数字行。
   *
   * <p>与旧柱状图不同，这里不做绝对值归一化：经营结果保留原始带符号金额，环比只在相邻季度都连续存在时 计算，缺口直接显示 {@code
   * --}，避免把跨越缺口的两个季度误当成环比。季度历史只读 ABI57 已提交事实， 缺失时返回空列表让页面不占位，不在 Java 侧反推过去季度。
   */
  private List<CompanyResearchContentV1.QuarterRowV1> companyQuarterRows(
      CompanyFinancialProjectionReadViewV1 financial) {
    if (financial == null || financial.quarterlyBars().isEmpty()) {
      return Collections.emptyList();
    }
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> allBars = financial.quarterlyBars();
    int firstVisible = Math.max(0, allBars.size() - 4);
    List<CompanyResearchContentV1.QuarterRowV1> rows = new ArrayList<>();
    for (int index = firstVisible; index < allBars.size(); index++) {
      CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar = allBars.get(index);
      CompanyFinancialProjectionReadViewV1.QuarterBarV1 previous =
          quarterBarByIndex(allBars, bar.quarterIndex() - 1L);
      long value = bar.operatingResultMinorUnits();
      Double growth =
          previous == null
              ? null
              : periodGrowthPercent(value, previous.operatingResultMinorUnits());
      CompanyResearchContentV1.ToneV1 tone =
          previous == null || growth == null
              ? CompanyResearchContentV1.ToneV1.MUTED
              : periodGrowthTone(growth, value, previous.operatingResultMinorUnits());
      rows.add(
          new CompanyResearchContentV1.QuarterRowV1(
              companyQuarterPeriodLabel(bar),
              session().signedMoney(value),
              growth == null ? "--" : compactGrowthPercent(growth),
              tone));
    }
    return rows;
  }

  /**
   * 把季度事实格式化成带完整游戏周期的稳定标签。
   *
   * <p>季度表跨年时若只显示 Q1..Q4，玩家无法区分相邻两年的同一季度；这里始终携带 {@code calendarCycleNumber}，且只格式化 Rust
   * 已提交事实，不重新从日期推算季度。
   */
  static String companyQuarterPeriodLabel(CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar) {
    Objects.requireNonNull(bar, "quarter bar");
    return bar.calendarCycleNumber() + " Q" + bar.calendarQuarterNumber();
  }

  /** 在季度历史列表中按稳定季度索引定位上一季；只供数字表判断环比连续性。 */
  private static CompanyFinancialProjectionReadViewV1.QuarterBarV1 quarterBarByIndex(
      List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> bars, long quarterIndex) {
    for (CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar : bars) {
      if (bar.quarterIndex() == quarterIndex) {
        return bar;
      }
    }
    return null;
  }

  /**
   * 一个报告周期（季度/半年/年度）的展示聚合与可比上期。
   *
   * <p>季度历史保存的是季末运行率快照而不是现金流发生额，因此半年与年度卡采用最近 2/4 个季度快照的平均值，并和紧邻的前 2/4 个季度平均值比较，避免把运行率误当累计流水。
   */
  private static final class PeriodFinancials {
    final boolean hasValues;
    final boolean complete;
    final boolean hasIncome;
    final boolean hasUpkeep;
    final boolean hasResult;
    final long incomeMinorUnits;
    final long upkeepMinorUnits;
    final long operatingResultMinorUnits;
    final boolean hasComparison;
    final Double growthPercent;
    final long previousOperatingResultMinorUnits;
    final String comparisonKey;

    PeriodFinancials(
        boolean hasValues,
        boolean complete,
        boolean hasIncome,
        boolean hasUpkeep,
        boolean hasResult,
        long incomeMinorUnits,
        long upkeepMinorUnits,
        long operatingResultMinorUnits,
        boolean hasComparison,
        Double growthPercent,
        long previousOperatingResultMinorUnits,
        String comparisonKey) {
      this.hasValues = hasValues;
      this.complete = complete;
      this.hasIncome = hasIncome;
      this.hasUpkeep = hasUpkeep;
      this.hasResult = hasResult;
      this.incomeMinorUnits = incomeMinorUnits;
      this.upkeepMinorUnits = upkeepMinorUnits;
      this.operatingResultMinorUnits = operatingResultMinorUnits;
      this.hasComparison = hasComparison;
      this.growthPercent = growthPercent;
      this.previousOperatingResultMinorUnits = previousOperatingResultMinorUnits;
      this.comparisonKey = comparisonKey == null ? "" : comparisonKey;
    }
  }

  private PeriodFinancials periodFinancials(
      CompanyFinancialProjectionReadViewV1 financial,
      CompanyNewsCopyV1.ReportPeriodV1 periodType,
      long gameDay) {
    String comparisonKey =
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            ? "qoq"
            : periodType == CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR ? "half" : "yoy";
    if (financial == null) {
      return new PeriodFinancials(
          false, false, false, false, false, 0L, 0L, 0L, false, null, 0L, comparisonKey);
    }
    int window =
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            ? 1
            : periodType == CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR ? 2 : 4;
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> bars = financial.quarterlyBars();
    if (bars.size() >= window) {
      int currentStart = bars.size() - window;
      List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> current =
          new ArrayList<CompanyFinancialProjectionReadViewV1.QuarterBarV1>(
              bars.subList(currentStart, bars.size()));
      if (consecutiveQuarters(current)) {
        Long income =
            averageQuarterField(
                current,
                CompanyFinancialProjectionReadViewV1.QuarterBarV1::incomeCompleteSumMinorUnits);
        Long upkeep =
            averageQuarterField(
                current,
                CompanyFinancialProjectionReadViewV1.QuarterBarV1::upkeepCompleteSumMinorUnits);
        Long result =
            averageQuarterField(
                current,
                CompanyFinancialProjectionReadViewV1.QuarterBarV1::operatingResultMinorUnits);
        if (income != null && upkeep != null && result != null) {
          boolean hasComparison = false;
          Double growth = null;
          long previousResult = 0L;
          int previousEnd = currentStart;
          if (previousEnd >= window) {
            List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> previous =
                new ArrayList<CompanyFinancialProjectionReadViewV1.QuarterBarV1>(
                    bars.subList(previousEnd - window, previousEnd));
            if (consecutiveQuarters(previous)
                && previous.get(0).quarterIndex() + window == current.get(0).quarterIndex()) {
              Long prior =
                  averageQuarterField(
                      previous,
                      CompanyFinancialProjectionReadViewV1.QuarterBarV1::operatingResultMinorUnits);
              if (prior != null) {
                previousResult = prior;
                growth = periodGrowthPercent(result, previousResult);
                hasComparison = true;
              }
            }
          }
          return new PeriodFinancials(
              true,
              true,
              true,
              true,
              true,
              income,
              upkeep,
              result,
              hasComparison,
              growth,
              previousResult,
              comparisonKey);
        }
      }
    }
    Long income =
        financial.income().completeSumMinorUnits().isPresent()
            ? financial.income().completeSumMinorUnits().getAsLong()
            : financial.income().knownSumMinorUnits();
    Long upkeep =
        financial.upkeep().completeSumMinorUnits().isPresent()
            ? financial.upkeep().completeSumMinorUnits().getAsLong()
            : financial.upkeep().knownSumMinorUnits();
    OptionalLong resultOptional = financial.operatingResultMinorUnits();
    boolean hasIncome = financial.income().presentSourceCount() > 0;
    boolean hasUpkeep = financial.upkeep().presentSourceCount() > 0;
    boolean hasResult = resultOptional.isPresent();
    boolean hasValues = hasIncome || hasUpkeep || hasResult;
    return new PeriodFinancials(
        hasValues,
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            && hasIncome
            && hasUpkeep
            && hasResult,
        hasIncome,
        hasUpkeep,
        hasResult,
        hasIncome && income != null ? income : 0L,
        hasUpkeep && upkeep != null ? upkeep : 0L,
        hasResult ? resultOptional.getAsLong() : 0L,
        false,
        null,
        0L,
        comparisonKey);
  }

  /**
   * 从已关闭季度窗口构造正式报告的经营快照与可比上期。
   *
   * <p>季度报表只使用当季一条；半年/年度分别取连续 2/4 个季末快照的平均值，与紧邻的 前 2/4 个连续季度比较。任一窗口缺口都返回空比较且不推高 tone，避免跨过缺失季度
   * 伪造同比或环比；上游已经保证正式报告的季度柱全部处于季末，因此这里只需要校验窗口连续。
   */
  private PeriodFinancials periodFinancialsFromBars(
      List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> bars,
      int endExclusive,
      CompanyNewsCopyV1.ReportPeriodV1 periodType) {
    String comparisonKey =
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            ? "qoq"
            : periodType == CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR ? "half" : "yoy";
    int window =
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            ? 1
            : periodType == CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR ? 2 : 4;
    if (bars == null || endExclusive < window || endExclusive > bars.size()) {
      return new PeriodFinancials(
          false, false, false, false, false, 0L, 0L, 0L, false, null, 0L, comparisonKey);
    }
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> current =
        new ArrayList<CompanyFinancialProjectionReadViewV1.QuarterBarV1>(
            bars.subList(endExclusive - window, endExclusive));
    if (!consecutiveQuarters(current)) {
      return new PeriodFinancials(
          false, false, false, false, false, 0L, 0L, 0L, false, null, 0L, comparisonKey);
    }
    Long income =
        averageQuarterField(
            current,
            CompanyFinancialProjectionReadViewV1.QuarterBarV1::incomeCompleteSumMinorUnits);
    Long upkeep =
        averageQuarterField(
            current,
            CompanyFinancialProjectionReadViewV1.QuarterBarV1::upkeepCompleteSumMinorUnits);
    Long result =
        averageQuarterField(
            current, CompanyFinancialProjectionReadViewV1.QuarterBarV1::operatingResultMinorUnits);
    if (income == null || upkeep == null || result == null) {
      return new PeriodFinancials(
          false, false, false, false, false, 0L, 0L, 0L, false, null, 0L, comparisonKey);
    }
    boolean hasComparison = false;
    Double growth = null;
    long previousResult = 0L;
    int previousEnd = endExclusive - window;
    if (previousEnd >= window) {
      List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> previous =
          new ArrayList<CompanyFinancialProjectionReadViewV1.QuarterBarV1>(
              bars.subList(previousEnd - window, previousEnd));
      if (consecutiveQuarters(previous)
          && previous.get(0).quarterIndex() + window == current.get(0).quarterIndex()) {
        Long prior =
            averageQuarterField(
                previous,
                CompanyFinancialProjectionReadViewV1.QuarterBarV1::operatingResultMinorUnits);
        if (prior != null) {
          previousResult = prior;
          growth = periodGrowthPercent(result, previousResult);
          hasComparison = true;
        }
      }
    }
    return new PeriodFinancials(
        true,
        true,
        true,
        true,
        true,
        income,
        upkeep,
        result,
        hasComparison,
        growth,
        previousResult,
        comparisonKey);
  }

  private static boolean consecutiveQuarters(
      List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> bars) {
    for (int index = 1; index < bars.size(); index++) {
      if (bars.get(index).quarterIndex() != bars.get(index - 1).quarterIndex() + 1L) {
        return false;
      }
    }
    return !bars.isEmpty();
  }

  private static Long averageQuarterField(
      List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> bars,
      ToLongFunction<CompanyFinancialProjectionReadViewV1.QuarterBarV1> getter) {
    try {
      long sum = 0L;
      for (CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar : bars) {
        sum = Math.addExact(sum, getter.applyAsLong(bar));
      }
      return sum / (long) bars.size();
    } catch (ArithmeticException failure) {
      return null;
    }
  }

  static Double periodGrowthPercent(long current, long previous) {
    if (previous == 0L) {
      return null;
    }
    double growth = (((double) current - (double) previous) / Math.abs((double) previous)) * 100d;
    return Double.isFinite(growth) ? growth : null;
  }

  static CompanyResearchContentV1.ToneV1 periodGrowthTone(
      Double growthPercent, long current, long previous) {
    if (growthPercent != null) {
      if (growthPercent > 0d) {
        return CompanyResearchContentV1.ToneV1.POSITIVE;
      }
      if (growthPercent < 0d) {
        return CompanyResearchContentV1.ToneV1.NEGATIVE;
      }
      return CompanyResearchContentV1.ToneV1.INFO;
    }
    int direction = Double.compare((double) current, (double) previous);
    return direction > 0
        ? CompanyResearchContentV1.ToneV1.POSITIVE
        : direction < 0
            ? CompanyResearchContentV1.ToneV1.NEGATIVE
            : CompanyResearchContentV1.ToneV1.INFO;
  }

  static String compactGrowthPercent(double growthPercent) {
    return String.format(
        Locale.ROOT, Math.abs(growthPercent) >= 100d ? "%+.0f%%" : "%+.1f%%", growthPercent);
  }

  String periodComparisonText(PeriodFinancials period) {
    if (period == null || !period.hasComparison) {
      return "";
    }
    String raw;
    if (period.growthPercent != null) {
      raw = compactGrowthPercent(period.growthPercent);
    } else {
      double current = (double) period.operatingResultMinorUnits;
      double previous = (double) period.previousOperatingResultMinorUnits;
      if (Double.compare(current, previous) == 0) {
        raw = "0.0%";
      } else {
        try {
          raw =
              session()
                  .signedMoney(
                      Math.subtractExact(
                          period.operatingResultMinorUnits,
                          period.previousOperatingResultMinorUnits));
        } catch (ArithmeticException failure) {
          raw = "--";
        }
      }
    }
    String key;
    String fallback;
    if ("qoq".equals(period.comparisonKey)) {
      key = "sxb.ui.company.report.compare.qoq";
      fallback = "QoQ {value}";
    } else if ("half".equals(period.comparisonKey)) {
      key = "sxb.ui.company.report.compare.half";
      fallback = "vs prior {value}";
    } else {
      key = "sxb.ui.company.report.compare.yoy";
      fallback = "YoY {value}";
    }
    // 第二个参数是本地化缺失时的纯文本回退，不是资源键；不能再次送进 label() 校验，
    // 否则含空格或占位符的回退文案会被 UiResourceKey 当作非法键并在报告刷新时持续抛异常。
    String pattern = session().label(key, fallback);
    return pattern.replace("{value}", raw);
  }

  CompanyResearchContentV1.ToneV1 periodComparisonTone(PeriodFinancials period) {
    if (period == null || !period.hasComparison) {
      return CompanyResearchContentV1.ToneV1.INFO;
    }
    return periodGrowthTone(
        period.growthPercent,
        period.operatingResultMinorUnits,
        period.previousOperatingResultMinorUnits);
  }

  private CompanyResearchContentV1.CoveragePanelV1 companyCoveragePanel(
      CompanyLifecycleStateV1 state, String instrumentId) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    List<String> marketLabels = new ArrayList<String>();
    for (int index = 0;
        index < state.coveredMarketIds().size() && marketLabels.size() < 3;
        index++) {
      marketLabels.add(economyMarketName(state.coveredMarketIds().get(index)));
    }
    int covered = state.coveredMarketIds().size();
    int missing = state.missingMarketIds().size();
    float presence = covered + missing <= 0 ? 0f : clamp01((float) covered / (covered + missing));
    List<CompanyResearchContentV1.ProgressItemV1> sources =
        Arrays.asList(
            new CompanyResearchContentV1.ProgressItemV1(
                session().label("sxb.ui.company.dashboard.market_coverage", "Market coverage"),
                presence <= 0f
                    ? notAvailable
                    : String.format(Locale.ROOT, "%.0f%%", presence * 100f),
                presence,
                presence >= 0.8f
                    ? CompanyResearchContentV1.ToneV1.SUCCESS
                    : CompanyResearchContentV1.ToneV1.WARNING),
            new CompanyResearchContentV1.ProgressItemV1(
                session().label("sxb.ui.company.observation_windows", "Observation windows"),
                Integer.toString(state.validObservationWindows()),
                clamp01(state.validObservationWindows() / 12f),
                CompanyResearchContentV1.ToneV1.INFO),
            new CompanyResearchContentV1.ProgressItemV1(
                session().label("sxb.ui.company.blockers", "Blockers"),
                companyBlockerSummary(state),
                state.blockers().isEmpty() ? 1f : 0f,
                state.blockers().isEmpty()
                    ? CompanyResearchContentV1.ToneV1.SUCCESS
                    : CompanyResearchContentV1.ToneV1.WARNING));
    return new CompanyResearchContentV1.CoveragePanelV1(
        session()
            .productLabel("sxb.ui.company.dashboard.coverage_title", "Research coverage", "经营覆盖"),
        companyCoveragePercentText(state),
        companyCoverageFraction(state),
        Arrays.asList(
            new CompanyResearchContentV1.StatV1(
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.covered_markets_stat", "Covered markets", "覆盖市场"),
                Integer.toString(covered)),
            new CompanyResearchContentV1.StatV1(
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.observation_windows_stat",
                        "Observation windows",
                        "观察窗口"),
                Integer.toString(state.validObservationWindows()))),
        session()
            .productLabel(
                "sxb.ui.company.industry_supply", "Industry & primary supply", "行业与主要供给商品"),
        session().companyIndustrySupplyText(state, instrumentId, 4),
        session().label("sxb.ui.company.covered_markets", "Covered markets"),
        marketLabels,
        session()
            .productLabel(
                "sxb.ui.company.dashboard.coverage_evidence", "Coverage evidence", "覆盖来源"),
        sources);
  }

  private CompanyResearchContentV1.NewsFeedBlockV1 companyOverviewNewsFeed(
      FillStagedCommitMarketStateV1 market) {
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    String instrumentId = market.snapshot().instrumentId();
    String companyName = session().instrumentDisplayName(instrumentId);
    int companyColor = session().companyNameColor(instrumentId);
    List<CompanyResearchContentV1.NewsCardV1> cards =
        new ArrayList<CompanyResearchContentV1.NewsCardV1>();
    for (CompanyNewsFeedV1.RowV1 row : feed.rows()) {
      CompanyResearchContentV1.NewsCardV1 card = companyNewsCard(row, companyName, companyColor);
      if (card != null) {
        cards.add(card);
        if (cards.size() >= 3) {
          break;
        }
      }
    }
    return CompanyResearchContentV1.newsFeed(
        session().productLabel("sxb.ui.company.dashboard.recent_news", "Recent news", "近期资讯"),
        session().productLabel("sxb.ui.company.dashboard.view_all", "View all  >", "查看全部  >"),
        () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_RESEARCH_TAB),
        cards);
  }

  private CompanyResearchContentV1 companyOperationsDashboardContent(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    String income =
        financial.isPresent() ? financialMetricText(financial.get().income()) : notAvailable;
    String upkeep =
        financial.isPresent() ? financialMetricText(financial.get().upkeep()) : notAvailable;
    String marketCap =
        financial.isPresent() && financial.get().marketCapMinorUnits().isPresent()
            ? session().money(financial.get().marketCapMinorUnits().getAsLong())
            : session().companyMarketCapText(instrumentId, market);
    List<CompanyResearchContentV1.ProgressItemV1> primaryRows =
        new ArrayList<CompanyResearchContentV1.ProgressItemV1>();
    if (financial.isPresent()) {
      primaryRows.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session()
                  .productLabel(
                      "sxb.ui.company.dashboard.income_coverage", "Income coverage", "收入覆盖"),
              incomeCoverageText(financial.get().income()),
              sourceCoverageFraction(financial.get().income()),
              CompanyResearchContentV1.ToneV1.INFO));
      primaryRows.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session()
                  .productLabel(
                      "sxb.ui.company.dashboard.upkeep_coverage", "Upkeep coverage", "维护覆盖"),
              incomeCoverageText(financial.get().upkeep()),
              sourceCoverageFraction(financial.get().upkeep()),
              CompanyResearchContentV1.ToneV1.INFO));
    } else {
      primaryRows.add(
          new CompanyResearchContentV1.ProgressItemV1(
              session()
                  .productLabel(
                      "sxb.ui.company.dashboard.income_coverage", "Income coverage", "收入覆盖"),
              notAvailable,
              0f,
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    primaryRows.add(
        new CompanyResearchContentV1.ProgressItemV1(
            session().label("sxb.ui.company.coverage", "Coverage"),
            companyCoveragePercentText(state),
            companyCoverageFraction(state),
            CompanyResearchContentV1.ToneV1.INFO));
    List<CompanyResearchContentV1.DetailRowV1> details =
        new ArrayList<CompanyResearchContentV1.DetailRowV1>();
    for (CompanyMarketObservationV1 observation : state.marketObservations()) {
      if (details.size() >= 5) {
        break;
      }
      float marketCoverage = clamp01(observation.coverage().ppm() / 1_000_000d);
      boolean active = observation.activeEconomy() && observation.readable();
      details.add(
          new CompanyResearchContentV1.DetailRowV1(
              economyMarketName(observation.marketId()),
              String.format(Locale.ROOT, "%.0f%%", marketCoverage * 100f),
              active
                  ? session().productLabel("sxb.ui.company.dashboard.market_active", "Active", "活跃")
                  : observation.readable()
                      ? session()
                          .productLabel(
                              "sxb.ui.company.dashboard.market_readable", "Readable", "可读")
                      : session()
                          .productLabel(
                              "sxb.ui.company.dashboard.market_unobserved", "Unobserved", "未观测"),
              active
                  ? CompanyResearchContentV1.ToneV1.INFO
                  : observation.readable()
                      ? CompanyResearchContentV1.ToneV1.MUTED
                      : CompanyResearchContentV1.ToneV1.WARNING));
    }
    if (details.isEmpty()) {
      details.add(
          new CompanyResearchContentV1.DetailRowV1(
              session().label("sxb.ui.company.covered_markets", "Covered markets"),
              notAvailable,
              companyBlockerSummary(state),
              state.blockers().isEmpty()
                  ? CompanyResearchContentV1.ToneV1.MUTED
                  : CompanyResearchContentV1.ToneV1.WARNING));
    }
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.breakdown(
                session()
                    .label(
                        CompanyResearchSectionV1.OPERATIONS_ASSETS.labelKey(),
                        CompanyResearchSectionV1.OPERATIONS_ASSETS.fallbackLabel()),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.operations_subtitle",
                        "Capacity, utilization and supply coverage",
                        "产能、设施利用率与供给覆盖"),
                Arrays.asList(
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.market_cap", "Market cap"),
                        marketCap,
                        "",
                        CompanyResearchContentV1.ToneV1.TEXT),
                    new CompanyResearchContentV1.MetricV1(
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.operating_income",
                                "Operating income",
                                "经营收入"),
                        income,
                        "",
                        CompanyResearchContentV1.ToneV1.INFO),
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.covered_markets", "Covered markets"),
                        Integer.toString(state.coveredMarketIds().size()),
                        session().label("sxb.ui.company.observation_windows", "Observation windows")
                            + " "
                            + state.validObservationWindows(),
                        CompanyResearchContentV1.ToneV1.TEXT)),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.operating_evidence",
                        "Operating evidence",
                        "经营证据"),
                primaryRows,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.supply_coverage", "Supply & coverage", "供给与覆盖"),
                Arrays.asList(
                    session().sectorDisplayName(state.identity().normalizedSector()),
                    incomeCoverageText(
                        financial.map(CompanyFinancialProjectionReadViewV1::income).orElse(null)),
                    incomeCoverageText(
                        financial.map(CompanyFinancialProjectionReadViewV1::upkeep).orElse(null))),
                session().companyIndustrySupplyText(state, instrumentId, 4),
                companyCoverageFraction(state),
                companyCoveragePercentText(state),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.market_footprint", "Market footprint", "设施与市场分布"),
                details,
                session()
                    .productLabel("sxb.ui.company.dashboard.key_snapshot", "Key snapshot", "关键摘要"),
                Arrays.asList(
                    new CompanyResearchContentV1.KeyValueV1(
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.operating_income",
                                "Operating income",
                                "经营收入"),
                        income),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.upkeep", "Operating upkeep"), upkeep),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.covered_markets", "Covered markets"),
                        Integer.toString(state.coveredMarketIds().size())),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.coverage", "Coverage"),
                        companyCoveragePercentText(state))))),
        null);
  }

  /** 财务页：三张关键指标、可解释的覆盖率条、财务明细与摘要卡都来自同一 Rust 投影。 */
  CompanyResearchContentV1 companyFinancialsDashboardContent(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    CompanyLifecycleStateV1 state = session().companyForInstrumentPresentation(instrumentId);
    Optional<CompanyFinancialProjectionReadViewV1> financialOptional =
        session().companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuationOptional =
        session().companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    CompanyFinancialProjectionReadViewV1 financial = financialOptional.orElse(null);
    OptionalLong resultOptional =
        financial == null ? OptionalLong.empty() : financial.operatingResultMinorUnits();
    PeriodFinancials latestQuarter =
        periodFinancials(
            financial, CompanyNewsCopyV1.ReportPeriodV1.QUARTER, market.snapshot().dayId());
    String quarterlyChange = periodComparisonText(latestQuarter);
    CompanyResearchContentV1.ToneV1 operatingResultTone =
        !resultOptional.isPresent()
            ? CompanyResearchContentV1.ToneV1.MUTED
            : latestQuarter.hasComparison
                ? periodComparisonTone(latestQuarter)
                : CompanyResearchContentV1.ToneV1.INFO;
    String income = financial == null ? notAvailable : financialMetricText(financial.income());
    String upkeep = financial == null ? notAvailable : financialMetricText(financial.upkeep());
    String result =
        resultOptional.isPresent()
            ? session().signedMoney(resultOptional.getAsLong())
            : notAvailable;
    float incomeCoverage = financial == null ? 0f : sourceCoverageFraction(financial.income());
    float upkeepCoverage = financial == null ? 0f : sourceCoverageFraction(financial.upkeep());
    List<CompanyResearchContentV1.ProgressItemV1> primaryRows =
        new ArrayList<CompanyResearchContentV1.ProgressItemV1>();
    primaryRows.add(
        new CompanyResearchContentV1.ProgressItemV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.income_coverage", "Income coverage", "收入覆盖"),
            financial == null ? notAvailable : incomeCoverageText(financial.income()),
            incomeCoverage,
            financial == null
                ? CompanyResearchContentV1.ToneV1.MUTED
                : CompanyResearchContentV1.ToneV1.INFO));
    primaryRows.add(
        new CompanyResearchContentV1.ProgressItemV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.upkeep_coverage", "Upkeep coverage", "维护覆盖"),
            financial == null ? notAvailable : incomeCoverageText(financial.upkeep()),
            upkeepCoverage,
            financial == null
                ? CompanyResearchContentV1.ToneV1.MUTED
                : CompanyResearchContentV1.ToneV1.INFO));
    float margin =
        financial != null
                && resultOptional.isPresent()
                && financial.income().completeSumMinorUnits().isPresent()
                && financial.income().completeSumMinorUnits().getAsLong() > 0L
            ? clamp01(
                (float) resultOptional.getAsLong()
                    / (float) financial.income().completeSumMinorUnits().getAsLong())
            : 0f;
    primaryRows.add(
        new CompanyResearchContentV1.ProgressItemV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.operating_margin", "Operating margin", "经营利润率"),
            resultOptional.isPresent() && margin > 0f
                ? String.format(Locale.ROOT, "%.1f%%", margin * 100f)
                : notAvailable,
            margin,
            resultOptional.isPresent()
                ? companyDirectionTone(resultOptional.getAsLong())
                : CompanyResearchContentV1.ToneV1.MUTED));
    float assetToMarketCap =
        financial != null
                && financial.assetBaseMinorUnits().isPresent()
                && financial.marketCapMinorUnits().isPresent()
                && financial.marketCapMinorUnits().getAsLong() > 0L
            ? clamp01(
                (float) financial.assetBaseMinorUnits().getAsLong()
                    / (float) financial.marketCapMinorUnits().getAsLong())
            : 0f;
    primaryRows.add(
        new CompanyResearchContentV1.ProgressItemV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.asset_to_market_cap", "Asset / market cap", "资产/市值"),
            assetToMarketCap > 0f
                ? String.format(Locale.ROOT, "%.0f%%", assetToMarketCap * 100f)
                : notAvailable,
            assetToMarketCap,
            CompanyResearchContentV1.ToneV1.INFO));
    List<CompanyResearchContentV1.DetailRowV1> details =
        new ArrayList<CompanyResearchContentV1.DetailRowV1>();
    details.add(
        new CompanyResearchContentV1.DetailRowV1(
            session().label("sxb.ui.company.market_cap", "Market cap"),
            financial != null && financial.marketCapMinorUnits().isPresent()
                ? session().money(financial.marketCapMinorUnits().getAsLong())
                : session().companyMarketCapText(instrumentId, market),
            session().label("sxb.ui.company.market_cap_coverage", "Current price x frozen shares"),
            CompanyResearchContentV1.ToneV1.MUTED));
    details.add(
        new CompanyResearchContentV1.DetailRowV1(
            session().label("sxb.ui.company.asset_size_estimate", "Company assets (est.)"),
            financial != null && financial.assetBaseMinorUnits().isPresent()
                ? session().money(financial.assetBaseMinorUnits().getAsLong())
                : notAvailable,
            session().label("sxb.ui.company.asset_model_coverage", "60% of market cap"),
            CompanyResearchContentV1.ToneV1.TEXT));
    if (valuationOptional.isPresent()) {
      CompanyValuationGapReadViewV1 gap = valuationOptional.get();
      details.add(
          new CompanyResearchContentV1.DetailRowV1(
              session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
              valuationPercentText(gap.valuationGapPpm()),
              session().label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                  + " "
                  + TradingTerminalSessionController.priceText(gap.fundamentalReferencePrice()),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      details.add(
          new CompanyResearchContentV1.DetailRowV1(
              session().label("sxb.ui.company.valuation_signal", "Valuation gap"),
              notAvailable,
              session()
                  .label(
                      "sxb.ui.company.signal_balance_valuation_unavailable",
                      "Valuation unavailable"),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    details.add(
        new CompanyResearchContentV1.DetailRowV1(
            session().label("sxb.ui.company.operating_result", "Operating result"),
            result,
            resultOptional.isPresent()
                ? quarterlyChange.isEmpty()
                    ? companySignalDirectionText(resultOptional.getAsLong())
                    : quarterlyChange
                : session().label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
            operatingResultTone));
    Optional<IndustryDisruptionProjectionV1> disruption =
        Optional.ofNullable(session().companyDisruptionProjectionByInstrument.get(instrumentId));
    if (disruption.isPresent() && disruption.get().facilityCount() > 0) {
      details.add(
          new CompanyResearchContentV1.DetailRowV1(
              session().label("sxb.ui.company.disruption_remaining", "Remaining disruption loss"),
              financial == null
                  ? notAvailable
                  : disruptionMetricText(
                      financial.scaledCurrentRemainingLossMinorUnits(),
                      disruption.get().allCurrentRemainingLossKnown(),
                      notAvailable),
              disruption.get().completeFacilityCount()
                  + "/"
                  + disruption.get().facilityCount()
                  + " "
                  + session().label("sxb.ui.company.disruption_facilities", "facilities"),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
    } else {
      details.add(
          new CompanyResearchContentV1.DetailRowV1(
              session().label("sxb.ui.company.income", "Operating income"),
              income,
              financial == null ? notAvailable : incomeCoverageText(financial.income()),
              CompanyResearchContentV1.ToneV1.INFO));
    }
    List<String> coverageChips =
        Arrays.asList(
            session()
                    .productLabel(
                        "sxb.ui.company.dashboard.income_coverage", "Income coverage", "收入覆盖")
                + " "
                + (financial == null ? notAvailable : incomeCoverageText(financial.income())),
            session()
                    .productLabel(
                        "sxb.ui.company.dashboard.upkeep_coverage", "Upkeep coverage", "维护覆盖")
                + " "
                + (financial == null ? notAvailable : incomeCoverageText(financial.upkeep())),
            financial != null && financial.marketCapScaled()
                ? session()
                    .productLabel(
                        "sxb.ui.company.dashboard.market_cap_model", "Market-cap model", "市值模型缩放")
                : session()
                    .productLabel("sxb.ui.company.dashboard.direct_scale", "Direct scale", "直接尺度"));
    float coverageProgress = state == null ? 0f : companyCoverageFraction(state);
    String coverageValue = state == null ? notAvailable : companyCoveragePercentText(state);
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.breakdown(
                session()
                    .label(
                        CompanyResearchSectionV1.FINANCIALS.labelKey(),
                        CompanyResearchSectionV1.FINANCIALS.fallbackLabel()),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.financials_subtitle",
                        "Income, cost, margin and valuation evidence",
                        "收入、成本与利润率趋势"),
                Arrays.asList(
                    new CompanyResearchContentV1.MetricV1(
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.monthly_operating_income",
                                "Monthly operating income",
                                "月经营收入"),
                        income,
                        financial == null ? "" : incomeCoverageText(financial.income()),
                        CompanyResearchContentV1.ToneV1.INFO),
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.upkeep", "Operating upkeep"),
                        upkeep,
                        financial == null ? "" : incomeCoverageText(financial.upkeep()),
                        CompanyResearchContentV1.ToneV1.TEXT),
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.operating_result", "Operating result"),
                        result,
                        resultOptional.isPresent()
                            ? quarterlyChange.isEmpty()
                                ? companySignalDirectionText(resultOptional.getAsLong())
                                : quarterlyChange
                            : "",
                        operatingResultTone)),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.financial_evidence",
                        "Financial evidence",
                        "财务证据"),
                primaryRows,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.coverage_evidence", "Coverage evidence", "覆盖证据"),
                coverageChips,
                companyFundamentalSummaryLine(instrumentId, market),
                coverageProgress,
                coverageValue,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.valuation_detail",
                        "Valuation & financial detail",
                        "估值与财务明细"),
                details,
                session()
                    .productLabel("sxb.ui.company.dashboard.key_snapshot", "Key snapshot", "关键摘要"),
                Arrays.asList(
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.income", "Operating income"), income),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.upkeep", "Operating upkeep"), upkeep),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.operating_result", "Operating result"),
                        result,
                        operatingResultTone),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.coverage", "Coverage"), coverageValue)))),
        null);
  }

  /** 股东股本页：用真实冻结股本、玩家持仓和月度股息估计替代预览中的静态分类条。 */
  CompanyResearchContentV1 companyOwnershipDashboardContent(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    OptionalLong shares = session().frozenSharesOutstandingUnits();
    OptionalLong heldUnits = session().playerHoldingUnitsForDisplay(instrumentId);
    OptionalLong marketCap = session().companyMarketCapMinorUnits(instrumentId, market);
    Optional<MonthlyReportDividendClaimV1> dividendEstimate =
        heldUnits.isPresent() && heldUnits.getAsLong() > 0L
            ? session()
                .previewMonthlyDividendForDisplay(instrumentId, heldUnits.getAsLong(), market)
            : Optional.<MonthlyReportDividendClaimV1>empty();
    String sharesText =
        shares.isPresent() ? session().sharesText(shares.getAsLong()) : notAvailable;
    String heldText =
        heldUnits.isPresent()
            ? String.format(Locale.ROOT, "%,d", heldUnits.getAsLong())
                + " "
                + session().label("sxb.ui.position.shares", "shares")
            : notAvailable;
    String ownershipPercent =
        heldUnits.isPresent() && shares.isPresent()
            ? TradingTerminalSessionPresenterV1.holdingPercentText(
                heldUnits.getAsLong(), shares.getAsLong())
            : notAvailable;
    float ownershipFraction =
        heldUnits.isPresent() && shares.isPresent() && shares.getAsLong() > 0L
            ? clamp01((float) heldUnits.getAsLong() / (float) shares.getAsLong())
            : 0f;
    String dividendText;
    if (!heldUnits.isPresent()) {
      dividendText = notAvailable;
    } else if (heldUnits.getAsLong() <= 0L) {
      dividendText = session().money(0L) + " / " + session().label("sxb.ui.company.month", "month");
    } else if (dividendEstimate.isPresent()) {
      dividendText =
          session().money(dividendEstimate.get().totalIncome().minorUnits())
              + " / "
              + session().label("sxb.ui.company.month", "month");
    } else {
      dividendText = notAvailable;
    }
    float coverageProgress = companyCoverageFraction(state);
    String coverageValue = companyCoveragePercentText(state);
    List<CompanyResearchContentV1.ProgressItemV1> primaryRows =
        Arrays.asList(
            new CompanyResearchContentV1.ProgressItemV1(
                session().label("sxb.ui.company.holding_ratio", "My ownership"),
                ownershipPercent,
                ownershipFraction,
                heldUnits.isPresent() && heldUnits.getAsLong() > 0L
                    ? CompanyResearchContentV1.ToneV1.FOCUS
                    : CompanyResearchContentV1.ToneV1.MUTED),
            new CompanyResearchContentV1.ProgressItemV1(
                session().label("sxb.ui.company.coverage", "Coverage"),
                coverageValue,
                coverageProgress,
                CompanyResearchContentV1.ToneV1.INFO),
            new CompanyResearchContentV1.ProgressItemV1(
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.dividend_estimate",
                        "Dividend estimate",
                        "月度股息预估"),
                dividendText,
                dividendEstimate.isPresent() ? 1f : 0f,
                dividendEstimate.isPresent()
                    ? CompanyResearchContentV1.ToneV1.INFO
                    : CompanyResearchContentV1.ToneV1.MUTED));
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.breakdown(
                session()
                    .label(
                        CompanyResearchSectionV1.OWNERSHIP.labelKey(),
                        CompanyResearchSectionV1.OWNERSHIP.fallbackLabel()),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.ownership_subtitle",
                        "Frozen shares, player holding and dividend projection",
                        "股本结构、主要股东与我的持股"),
                Arrays.asList(
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.total_shares", "Total shares"),
                        sharesText,
                        session().label("sxb.ui.company.frozen_at_start", "Frozen at start"),
                        CompanyResearchContentV1.ToneV1.INFO),
                    new CompanyResearchContentV1.MetricV1(
                        session().label("sxb.ui.company.player_holding", "My holding"),
                        heldText,
                        session().label("sxb.ui.company.holding_ratio", "My ownership")
                            + " "
                            + ownershipPercent,
                        heldUnits.isPresent() && heldUnits.getAsLong() > 0L
                            ? CompanyResearchContentV1.ToneV1.FOCUS
                            : CompanyResearchContentV1.ToneV1.MUTED),
                    new CompanyResearchContentV1.MetricV1(
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.monthly_dividend",
                                "Monthly dividend",
                                "月股息"),
                        dividendText,
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.dividend_estimate",
                                "Estimate before month-end settlement",
                                "月末结算前估计"),
                        dividendEstimate.isPresent()
                            ? CompanyResearchContentV1.ToneV1.INFO
                            : CompanyResearchContentV1.ToneV1.MUTED)),
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.equity_evidence", "Equity evidence", "股本证据"),
                primaryRows,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.major_holders",
                        "Holdings & dividend evidence",
                        "主要股东与股息证据"),
                Arrays.asList(sharesText, heldText, dividendText),
                session()
                    .productLabel(
                        "sxb.ui.company.ownership_model_note",
                        "Estimated monthly dividends use company income and a 0.25% market-value cap.",
                        "月度股息估计使用公司经营收入，并受市值 0.25% 上限约束。"),
                coverageProgress,
                coverageValue,
                session()
                    .productLabel(
                        "sxb.ui.company.dashboard.holding_detail", "Holding detail", "持股明细"),
                Arrays.asList(
                    new CompanyResearchContentV1.DetailRowV1(
                        session().label("sxb.ui.company.total_shares", "Total shares"),
                        sharesText,
                        session().label("sxb.ui.company.frozen_at_start", "Frozen at start"),
                        CompanyResearchContentV1.ToneV1.INFO),
                    new CompanyResearchContentV1.DetailRowV1(
                        session().label("sxb.ui.company.market_cap", "Market cap"),
                        marketCap.isPresent()
                            ? session().money(marketCap.getAsLong())
                            : notAvailable,
                        session()
                            .label(
                                "sxb.ui.company.market_cap_coverage",
                                "Current price x frozen shares"),
                        CompanyResearchContentV1.ToneV1.MUTED),
                    new CompanyResearchContentV1.DetailRowV1(
                        session().label("sxb.ui.company.player_holding", "My holding"),
                        heldText,
                        session().label("sxb.ui.company.holding_ratio", "My ownership"),
                        heldUnits.isPresent() && heldUnits.getAsLong() > 0L
                            ? CompanyResearchContentV1.ToneV1.INFO
                            : CompanyResearchContentV1.ToneV1.MUTED),
                    new CompanyResearchContentV1.DetailRowV1(
                        session().label("sxb.ui.company.holding_ratio", "My ownership"),
                        ownershipPercent,
                        heldUnits.isPresent()
                            ? session()
                                .label(
                                    "sxb.ui.company.player_holding_coverage",
                                    "Current committed account position")
                            : notAvailable,
                        heldUnits.isPresent() && heldUnits.getAsLong() > 0L
                            ? CompanyResearchContentV1.ToneV1.FOCUS
                            : CompanyResearchContentV1.ToneV1.MUTED),
                    new CompanyResearchContentV1.DetailRowV1(
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.monthly_dividend",
                                "Monthly dividend",
                                "月股息"),
                        dividendText,
                        dividendEstimate.isPresent()
                            ? session()
                                .productLabel(
                                    "sxb.ui.company.dashboard.dividend_estimate",
                                    "Estimate before month-end settlement",
                                    "月末结算前估计")
                            : session()
                                .productLabel(
                                    "sxb.ui.company.dashboard.dividend_unavailable",
                                    "Projection unavailable",
                                    "暂无预估"),
                        dividendEstimate.isPresent()
                            ? CompanyResearchContentV1.ToneV1.INFO
                            : CompanyResearchContentV1.ToneV1.MUTED)),
                session()
                    .productLabel("sxb.ui.company.dashboard.key_snapshot", "Key snapshot", "关键摘要"),
                Arrays.asList(
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.total_shares", "Total shares"), sharesText),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.player_holding", "My holding"), heldText),
                    new CompanyResearchContentV1.KeyValueV1(
                        session().label("sxb.ui.company.holding_ratio", "My ownership"),
                        ownershipPercent),
                    new CompanyResearchContentV1.KeyValueV1(
                        session()
                            .productLabel(
                                "sxb.ui.company.dashboard.monthly_dividend",
                                "Monthly dividend",
                                "月股息"),
                        dividendText,
                        dividendEstimate.isPresent()
                            ? CompanyResearchContentV1.ToneV1.POSITIVE
                            : CompanyResearchContentV1.ToneV1.MUTED)))),
        null);
  }

  /**
   * 完整资讯页：分类筛选、报告卡和单列表滚动都先作用于同一份已投影新闻流。
   *
   * <p>季度/半年/年度正式报告只注入“全部/经营报告”视图，不写回新闻档案，也不改变 Rust 对实时与历史信号的排序；市场行情拥有独立筛选入口。新闻卡改由 {@link
   * CompanyNewsBoardViewV1} 的唯一纵向 ScrollView 承载，不再使用底部翻页器： 历史信号按事件去重后条目数量有限，单滚动条比几十页翻页更容易浏览，也不会在筛选后
   * 出现页码与真实卡片数量错位。
   */
  CompanyResearchContentV1 companyNewsBoardContent(
      FillStagedCommitMarketStateV1 market, int viewportHeight) {
    CompanyResearchContentV1.NewsCategoryV1 selectedFilter =
        session().companyNewsFilter == null
            ? CompanyResearchContentV1.NewsCategoryV1.ALL
            : session().companyNewsFilter;
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    List<CompanyNewsFeedV1.RowV1> filteredRows = new ArrayList<CompanyNewsFeedV1.RowV1>();
    for (CompanyNewsFeedV1.RowV1 row : feed.rows()) {
      if (selectedFilter == CompanyResearchContentV1.NewsCategoryV1.ALL
          || companyNewsCategoryForRow(row) == selectedFilter) {
        filteredRows.add(row);
      }
    }
    boolean reportsAvailable =
        selectedFilter == CompanyResearchContentV1.NewsCategoryV1.ALL
            || selectedFilter == CompanyResearchContentV1.NewsCategoryV1.REPORT;
    CompanyResearchContentV1.NewsFeedBlockV1 builtCards =
        companyNewsFeedBlock(
            filteredRows, market.snapshot().instrumentId(), market, reportsAvailable);
    List<CompanyResearchContentV1.NewsFilterV1> filters =
        Arrays.asList(
            companyNewsFilter(
                CompanyResearchContentV1.NewsCategoryV1.ALL,
                session().productLabel("sxb.ui.company.news_filter.all", "All", "全部"),
                selectedFilter),
            companyNewsFilter(
                CompanyResearchContentV1.NewsCategoryV1.OPERATIONS,
                session().productLabel("sxb.ui.company.news_filter.operations", "Operations", "经营"),
                selectedFilter),
            companyNewsFilter(
                CompanyResearchContentV1.NewsCategoryV1.RISK,
                session().productLabel("sxb.ui.company.news_filter.risk", "Risk", "风险"),
                selectedFilter),
            companyNewsFilter(
                CompanyResearchContentV1.NewsCategoryV1.MARKET,
                session().productLabel("sxb.ui.company.news_filter.market", "Market", "行情"),
                selectedFilter),
            companyNewsFilter(
                CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
                session().productLabel("sxb.ui.company.news_filter.corporate", "Corporate", "公司行动"),
                selectedFilter),
            companyNewsFilter(
                CompanyResearchContentV1.NewsCategoryV1.REPORT,
                session().productLabel("sxb.ui.company.news_filter.report", "Reports", "经营报告"),
                selectedFilter));
    CompanyResearchContentV1.NewsBoardBlockV1 board =
        CompanyResearchContentV1.newsBoard(
            session().productLabel("sxb.ui.company.news_title", "Company news", "公司资讯"),
            filters,
            session().productLabel("sxb.ui.company.news_period_all", "All history", "全部历史"),
            builtCards.cards(),
            session()
                .productLabel(
                    "sxb.ui.company.news_filter.empty",
                    "No news matches this category.",
                    "当前分类没有可显示的资讯。"));
    // 单列表滚动模式不再构造分页器；保留 viewportHeight 参数供既有调用方和后续
    // 数据链探针复用，页面高度由 retained ScrollView 自行测量。
    return companyResearchContent(
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(board), null);
  }

  private CompanyResearchContentV1.NewsFilterV1 companyNewsFilter(
      CompanyResearchContentV1.NewsCategoryV1 kind,
      String label,
      CompanyResearchContentV1.NewsCategoryV1 selected) {
    return new CompanyResearchContentV1.NewsFilterV1(
        "company-news-filter-" + kind.id(),
        label,
        selected == kind,
        true,
        () ->
            buttonPressed(
                TradingTerminalSessionController.OPTION_COMPANY_NEWS_FILTER_PREFIX + kind.id()));
  }

  private CompanyResearchContentV1.NewsCategoryV1 companyNewsCategoryForRow(
      CompanyNewsFeedV1.RowV1 row) {
    if (row == null) {
      return CompanyResearchContentV1.NewsCategoryV1.ALL;
    }
    if (row.kind() == CompanyNewsFeedV1.RowV1.KindV1.CURRENT_CONDITION
        || row.kind() == CompanyNewsFeedV1.RowV1.KindV1.PUBLIC_SIGNAL) {
      PublicMarketSignalV1 signal = row.signal().orElse(null);
      return signal == null
          ? CompanyResearchContentV1.NewsCategoryV1.ALL
          : companyNewsCategoryKind(companyNewsCategory(signal.kind()));
    }
    if (row.kind() == CompanyNewsFeedV1.RowV1.KindV1.ARCHIVED_SIGNAL) {
      CompanyNewsArchiveEntryV1 entry = row.archiveEntry().orElse(null);
      return entry == null || !entry.signalKind().isPresent()
          ? CompanyResearchContentV1.NewsCategoryV1.ALL
          : companyNewsCategoryKind(companyNewsCategory(entry.signalKind().get()));
    }
    return CompanyResearchContentV1.NewsCategoryV1.CORPORATE;
  }

  private static CompanyResearchContentV1.NewsCategoryV1 companyNewsCategoryKind(
      CompanyNewsCopyV1.CategoryV1 category) {
    switch (category) {
      case OPERATIONS:
        return CompanyResearchContentV1.NewsCategoryV1.OPERATIONS;
      case RISK:
        return CompanyResearchContentV1.NewsCategoryV1.RISK;
      case MARKET:
        return CompanyResearchContentV1.NewsCategoryV1.MARKET;
      case CORPORATE:
        return CompanyResearchContentV1.NewsCategoryV1.CORPORATE;
      case REPORT:
        return CompanyResearchContentV1.NewsCategoryV1.REPORT;
      default:
        return CompanyResearchContentV1.NewsCategoryV1.CORPORATE;
    }
  }

  /**
   * 按事件性质决定新闻篇幅层级。
   *
   * <p>军事行动、直接市场中断与明显风险默认按重大新闻生成两段背景解读；常规经营变化 使用一段背景；仅商品过剩、市场恢复、产能重新上线等低冲击例行更新使用简讯。该层级
   * 只影响背景解释段数量，不改变事实、排序或新闻筛选归属。
   */
  private static CompanyNewsCopyV1.ImportanceV1 companyNewsImportance(
      CompanyNewsCopyV1.CategoryV1 category,
      PublicMarketSignalKindV1 kind,
      CompanyNewsEditorialKeyV1 editorial) {
    // 只有 Intel 行动会生成 editorial key；未知行动族也必须按重大军事动态处理，
    // 不能因为模板族尚未登记就退化成普通例行简讯。
    if (editorial != null) {
      return CompanyNewsCopyV1.ImportanceV1.MAJOR;
    }
    if (kind != null) {
      switch (kind) {
        case COMMODITY_EXCESS:
        case MARKET_RECOVERY:
        case INDUSTRY_ONLINE:
          return CompanyNewsCopyV1.ImportanceV1.BRIEF;
        case MARKET_STRESS:
        case INDUSTRY_DISRUPTION:
        case INDUSTRY_OFFLINE:
        case CAMPAIGN_EVENT:
        case FACTION_HOSTILITY:
        case COLONY_LOST:
        case MARKET_DOWNGRADED:
        case STATION_REMOVED:
          return CompanyNewsCopyV1.ImportanceV1.MAJOR;
        default:
          return CompanyNewsCopyV1.ImportanceV1.NORMAL;
      }
    }
    return category == CompanyNewsCopyV1.CategoryV1.RISK
        ? CompanyNewsCopyV1.ImportanceV1.MAJOR
        : CompanyNewsCopyV1.ImportanceV1.NORMAL;
  }

  private Runnable companyNewsOpenAction(String rowId) {
    String checked = rowId == null ? "" : rowId.trim();
    if (checked.isEmpty()) {
      return () -> {
        // 无效 rowId 不得打开空详情；保留显式空动作让宿主诊断到内容构造错误。
      };
    }
    return () ->
        buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_NEWS_OPEN_PREFIX + checked);
  }

  private float companyCoverageFraction(CompanyLifecycleStateV1 state) {
    return clamp01(state.coverage().ppm() / 1_000_000f);
  }

  /** 将业务层已计算的比例收敛到进度条接受的 [0,1] 区间，不改变原始权威数值。 */
  private static float clamp01(double value) {
    if (!Double.isFinite(value)) {
      return 0f;
    }
    return (float) Math.max(0d, Math.min(1d, value));
  }

  private String companyCoveragePercentText(CompanyLifecycleStateV1 state) {
    return BigDecimal.valueOf(state.coverage().ppm(), 4).stripTrailingZeros().toPlainString() + "%";
  }

  private String incomeCoverageText(CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    return metric == null
        ? session().label("sxb.ui.company.not_available", "N/A")
        : financialCoverageText(metric);
  }

  private static float sourceCoverageFraction(
      CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    if (metric == null || metric.sourceCount() <= 0) {
      return 0f;
    }
    return Math.max(0f, Math.min(1f, metric.presentSourceCount() / (float) metric.sourceCount()));
  }

  /**
   * 把 Rust 已筛选、排序并去重的新闻行转换为本地化卡片组。
   *
   * <p>本方法不重算新闻聚合或排序；每行只解析展示所需的公司名、市场名、方向与压力文本。 标题和正文由 `CompanyNewsCopyV1` 按稳定事件身份从 `ui.json`
   * 选择同一编号的完整成稿，因此同一条新闻在重绘、翻页、切换语言或读档后保持同一 标题、正文和背景组合，不会跨编号混搭或出现中英文硬编码；周期报告按官方期末日 与普通新闻统一倒序交错。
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
    if (includePeriodicReports && cards.size() > 1) {
      // Rust 新闻流已经按时间倒序；历史正式报告按各自期末日插入其中，不能全部堆在
      // 当前新闻最上方。日期解析失败时回退到最早位置，保留稳定顺序而不制造未来时间。
      cards.sort(
          (left, right) ->
              Long.compare(newsCardGameDay(right.date()), newsCardGameDay(left.date())));
    }
    return CompanyResearchContentV1.newsFeed(cards);
  }

  /**
   * 把已关闭季度的真实财务快照展开为季度、半年和年度正式经营报告。
   *
   * <p>只接受 {@code quarterlyBars} 中 {@code asOfGameDay == quarterIndex * 90 + 89} 的
   * 已结算季度，并遵循一年四个披露点的现实节奏：Q1 季报、上半年 H1 报告、Q3 季报和年度报告。 连续两个季度才形成半年报，连续四个季度才形成年报；窗口不完整时退化为当季季报，不在同一季末
   * 同时叠加季度、半年和年度三张卡。当前仍在进行中的季度柱只用于公司页趋势与实时摘要，绝不冒充 已经披露的正式报告；半年/年报的经营结果按对应季度快照平均，并只与紧邻的前一同窗长度周期比较。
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
    long currentGameDay = market.snapshot().dayId();
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> closedBars =
        closedQuarterBars(financial.orElse(null), currentGameDay);
    if (closedBars.isEmpty()) {
      return;
    }
    int companyColorArgb = session().companyNameColor(instrumentId);
    String periodFormat = session().label("sxb.ui.company.report.period.format", "%s %s");
    for (int index = closedBars.size() - 1; index >= 0; index--) {
      CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar = closedBars.get(index);
      int quarter = bar.calendarQuarterNumber();
      String cycleText = Long.toString(bar.calendarCycleNumber());
      String quarterPeriodKey =
          switch (quarter) {
            case 1 -> "sxb.ui.company.report.period.quarter_1";
            case 2 -> "sxb.ui.company.report.period.quarter_2";
            case 3 -> "sxb.ui.company.report.period.quarter_3";
            case 4 -> "sxb.ui.company.report.period.quarter_4";
            default -> throw new IllegalStateException("unsupported calendar quarter: " + quarter);
          };
      String quarterLabel =
          String.format(
              Locale.ROOT,
              periodFormat,
              cycleText,
              session().label(quarterPeriodKey, "Q" + quarter));
      // 每个季末最多生成一张正式报告：Q2 用半年报替代 Q2 季报，Q4 用年报替代 Q4 季报；
      // 只有累计窗口不完整时才退回当季季报，避免同一日期堆叠多份重复口径的披露。
      boolean addedCombinedReport = false;
      if (quarter == 4
          && index >= 3
          && consecutiveQuarters(closedBars.subList(index - 3, index + 1))) {
        String annualLabel =
            String.format(
                Locale.ROOT,
                session().label("sxb.ui.company.report.period.annual_format", "FY %s"),
                cycleText);
        cards.add(
            companyReportCard(
                CompanyNewsCopyV1.ReportPeriodV1.ANNUAL,
                cycleText + "FY",
                annualLabel,
                company,
                companyName,
                companyColorArgb,
                financial,
                periodFinancialsFromBars(
                    closedBars, index + 1, CompanyNewsCopyV1.ReportPeriodV1.ANNUAL),
                bar.asOfGameDay()));
        addedCombinedReport = true;
      }
      if (!addedCombinedReport
          && quarter == 2
          && index >= 1
          && closedBars.get(index - 1).quarterIndex() == bar.quarterIndex() - 1L) {
        String halfLabel =
            String.format(
                Locale.ROOT,
                periodFormat,
                cycleText,
                session().label("sxb.ui.company.report.period.half_1", "H1"));
        cards.add(
            companyReportCard(
                CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR,
                cycleText + "H1",
                halfLabel,
                company,
                companyName,
                companyColorArgb,
                financial,
                periodFinancialsFromBars(
                    closedBars, index + 1, CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR),
                bar.asOfGameDay()));
        addedCombinedReport = true;
      }
      if (!addedCombinedReport) {
        cards.add(
            companyReportCard(
                CompanyNewsCopyV1.ReportPeriodV1.QUARTER,
                cycleText + "Q" + quarter,
                quarterLabel,
                company,
                companyName,
                companyColorArgb,
                financial,
                periodFinancialsFromBars(
                    closedBars, index + 1, CompanyNewsCopyV1.ReportPeriodV1.QUARTER),
                bar.asOfGameDay()));
      }
    }
  }

  /**
   * 从 Rust 季度投影中只保留已经真正结算的季末柱。
   *
   * <p>契约固定每个游戏季度 90 天，季度索引 q 的结算日为 {@code q * 90 + 89}； 当前进行中季度的柱虽然可用于趋势图和实时摘要，但 {@code
   * asOfGameDay} 尚未到季末， 因此不能生成正式报告。历史条目的日期必须严格等于理论结算日，缺失或异常日期直接跳过。
   */
  private static List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> closedQuarterBars(
      CompanyFinancialProjectionReadViewV1 financial, long currentGameDay) {
    if (financial == null || financial.quarterlyBars().isEmpty()) {
      return Collections.emptyList();
    }
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> closed =
        new ArrayList<CompanyFinancialProjectionReadViewV1.QuarterBarV1>();
    for (CompanyFinancialProjectionReadViewV1.QuarterBarV1 bar : financial.quarterlyBars()) {
      if (bar == null) {
        continue;
      }
      long closeDay = quarterCloseGameDay(bar.quarterIndex());
      if (closeDay >= 0L && bar.asOfGameDay() == closeDay && closeDay <= currentGameDay) {
        closed.add(bar);
      }
    }
    return closed;
  }

  /** 返回全局季度索引对应的季末游戏日；索引溢出时返回 -1，绝不回绕成过去日期。 */
  static long quarterCloseGameDay(long quarterIndex) {
    if (quarterIndex < 0L || quarterIndex > (Long.MAX_VALUE - 89L) / 90L) {
      return -1L;
    }
    return quarterIndex * 90L + 89L;
  }

  /**
   * 把玩家可读的 {@code cycle-MM-dd} 新闻日期还原为游戏日序号供稳定排序。
   *
   * <p>正式报告使用季末日，历史新闻使用事件发生日；两者同列展示时必须按真实游戏日 倒序交错，不能把全部历史报告固定堆到当前新闻上方。格式不合法时按最早日期处理。
   */
  private static long newsCardGameDay(String date) {
    if (date == null) {
      return Long.MIN_VALUE;
    }
    String[] parts = date.split("-", 3);
    if (parts.length != 3) {
      return Long.MIN_VALUE;
    }
    try {
      long cycle = Long.parseLong(parts[0]);
      int month = Integer.parseInt(parts[1]);
      int day = Integer.parseInt(parts[2]);
      if (cycle < 0L || month < 1 || month > 12 || day < 1 || day > 30) {
        return Long.MIN_VALUE;
      }
      return Math.addExact(Math.multiplyExact(cycle, 360L), (month - 1L) * 30L + day - 1L);
    } catch (NumberFormatException | ArithmeticException failure) {
      return Long.MIN_VALUE;
    }
  }

  /**
   * 构造一张只读周期经营报告卡片。
   *
   * <p>状态色表达相对上一可比周期（季度环比、半年/年度同口径平均）的变化方向， 不再仅凭本期盈利就把所有报告都涂成同一颜色；缺少可比上期时保持中性色。
   */
  CompanyResearchContentV1.NewsCardV1 companyReportCard(
      CompanyNewsCopyV1.ReportPeriodV1 periodType,
      String periodCode,
      String periodLabel,
      CompanyLifecycleStateV1 company,
      String companyName,
      int companyColorArgb,
      Optional<CompanyFinancialProjectionReadViewV1> financial,
      PeriodFinancials period,
      long gameDay) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    String status;
    CompanyResearchContentV1.ToneV1 tone;
    if (period == null || !period.hasValues || !period.complete) {
      status = session().label("sxb.ui.company.report.status.incomplete", "Data incomplete");
      tone = CompanyResearchContentV1.ToneV1.INFO;
    } else if (period.operatingResultMinorUnits > 0L) {
      status = session().label("sxb.ui.company.report.status.profit", "Profitable");
      tone = CompanyResearchContentV1.ToneV1.INFO;
    } else if (period.operatingResultMinorUnits < 0L) {
      status = session().label("sxb.ui.company.report.status.loss", "Loss-making");
      tone = CompanyResearchContentV1.ToneV1.INFO;
    } else {
      status = session().label("sxb.ui.company.report.status.breakeven", "Break-even");
      tone = CompanyResearchContentV1.ToneV1.INFO;
    }
    if (period != null && period.complete && period.hasComparison) {
      tone = periodComparisonTone(period);
    }
    String income =
        period != null && period.hasIncome
            ? session().money(period.incomeMinorUnits)
            : notAvailable;
    String upkeep =
        period != null && period.hasUpkeep
            ? session().money(period.upkeepMinorUnits)
            : notAvailable;
    String resultText =
        period != null && period.hasResult
            ? session().signedMoney(period.operatingResultMinorUnits)
            : notAvailable;
    String basisKey =
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            ? "sxb.ui.company.report.basis.quarter"
            : periodType == CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR
                ? "sxb.ui.company.report.basis.half"
                : "sxb.ui.company.report.basis.annual";
    String basisFallback =
        periodType == CompanyNewsCopyV1.ReportPeriodV1.QUARTER
            ? "quarterly snapshot"
            : periodType == CompanyNewsCopyV1.ReportPeriodV1.HALF_YEAR
                ? "2-quarter average"
                : "4-quarter average";
    String basis = session().label(basisKey, basisFallback);
    String comparison = periodComparisonText(period);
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
            + session().label("sxb.ui.company.operating_result", "Operating result")
            + " "
            + resultText
            + " ("
            + basis
            + ")"
            + (comparison.isEmpty() ? "" : " · " + comparison);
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
            session()
                .label(
                    "sxb.ui.company.report.note_closed",
                    "Operating data as of %s; scale, shares, and market coverage use the latest "
                        + "available projection and are unaudited."),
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
    if (!comparison.isEmpty()) {
      addNewsHighlight(highlights, comparison, tone);
    }
    addNewsHighlight(highlights, coverage, CompanyResearchContentV1.ToneV1.INFO);
    String rowId = "report-" + periodType.keySegment() + "-" + periodCode;
    return new CompanyResearchContentV1.NewsCardV1(
        rowId,
        StarsectorCampaignTime.gameDate(gameDay),
        copy.category(),
        CompanyResearchContentV1.NewsCategoryV1.REPORT,
        copy.title(),
        copy.summary(),
        copy.body(),
        periodLabel,
        status,
        tone,
        highlights,
        companyNewsOpenAction(rowId));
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
    String actorText = "";
    String stageText = "";
    CompanyNewsCopyV1.CategoryV1 category;
    CompanyResearchContentV1.ToneV1 tone;
    PublicMarketSignalKindV1 signalKindForImportance = null;
    CompanyNewsEditorialKeyV1 editorial =
        CompanyNewsEditorialKeyV1.parse(feedRow.eventText()).orElse(null);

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
      // 活动信号的 eventText 默认是稳定来源哈希；没有 editorial key 时必须用信号类别
      // 生成可读事件名，不能把 64 位哈希直接塞进新闻标题。
      eventLabel = companySignalKindText(signal.get().kind());
      biasText = companySignalDirectionText(pressure);
      pressureText = archivedSignalPressureText(pressure);
      category = companyNewsCategory(signal.get().kind());
      tone = companyDirectionTone(pressure);
      signalKindForImportance = signal.get().kind();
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
      signalKindForImportance = entry.signalKind().get();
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
      signalKindForImportance = signal.kind();
    }

    if (editorial != null) {
      eventLabel = companyMilitaryEventText(editorial.eventType());
      actorText = companyNewsActorText(editorial.factionId());
      stageText = companyMilitaryStageText(editorial.stage());
    }
    // 生命周期事件没有模型压力值；正文使用自然语言占位，底部元信息仍保持简洁的短横线。
    String pressureForCopy =
        "-".equals(pressureText)
            ? session().label("sxb.ui.company.news_pressure_na", "n/a")
            : pressureText;
    String metaText =
        actorText.isEmpty()
            ? biasText + (("-".equals(pressureText)) ? "" : " " + pressureText)
            : actorText + " · " + stageText;
    CompanyNewsCopyV1.ImportanceV1 importance =
        companyNewsImportance(category, signalKindForImportance, editorial);
    CompanyNewsCopyV1.CopyV1 copy =
        CompanyNewsCopyV1.resolve(
            new CompanyNewsCopyV1.RequestV1(
                category,
                stableIdentity,
                companyName,
                marketName,
                eventLabel,
                biasText,
                pressureForCopy,
                editorial == null ? "" : editorial.eventType(),
                actorText,
                stageText,
                importance),
            session()::label);
    List<CompanyResearchContentV1.NewsHighlightV1> highlights =
        new ArrayList<CompanyResearchContentV1.NewsHighlightV1>();
    addNewsHighlight(highlights, companyName, companyColorArgb);
    addNewsHighlight(highlights, marketName, CompanyResearchContentV1.ToneV1.INFO);
    addNewsHighlight(highlights, eventLabel, CompanyResearchContentV1.ToneV1.TEXT);
    addNewsHighlight(highlights, biasText, tone);
    addNewsHighlight(highlights, actorText, CompanyResearchContentV1.ToneV1.WARNING);
    addNewsHighlight(highlights, stageText, CompanyResearchContentV1.ToneV1.INFO);
    if (!"-".equals(pressureText)) {
      addNewsHighlight(highlights, pressureText, tone);
    }
    String rowId = companyNewsRowId(feedRow);
    return new CompanyResearchContentV1.NewsCardV1(
        rowId,
        dayText,
        copy.category(),
        companyNewsCategoryKind(category),
        copy.title(),
        copy.summary(),
        copy.body(),
        marketName,
        metaText,
        tone,
        highlights,
        companyNewsOpenAction(rowId));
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
      // 持续中的市场条件每天都会重新投影；若把日期拼进 rowId，同一事件会被当成
      // 新卡片并失去稳定的详情选中态。优先使用信号哈希，未匹配信号时才回退日期。
      if (row.signal().isPresent()) {
        return "condition-" + row.signal().get().sourceHash();
      }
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

  /**
   * 把 Rust editorial key 中的事件类型转为新闻事件名。
   *
   * <p>事件类型是结构化的稳定英文 token，不直接展示给玩家；这里只按明确关键词归入已批准的 行动族，未知事件统一回退“军事动态”，不能把调试字段或原始类名塞进标题和正文。
   */
  private String companyMilitaryEventText(String eventType) {
    String value = eventType == null ? "" : eventType.toLowerCase(Locale.ROOT);
    if (value.contains("takeover") || value.contains("capture")) {
      return session().label("sxb.ui.company.news_event.takeover", "Takeover operation");
    }
    if (value.contains("punitive")) {
      return session().label("sxb.ui.company.news_event.punitive", "Punitive expedition");
    }
    if (value.contains("blockade")) {
      return session().label("sxb.ui.company.news_event.blockade", "Blockade operation");
    }
    if (value.contains("raid")) {
      return session().label("sxb.ui.company.news_event.raid", "Raid operation");
    }
    if (value.contains("expedition") || value.contains("invasion")) {
      return session().label("sxb.ui.company.news_event.expedition", "Expeditionary operation");
    }
    if (value.contains("pirate")) {
      return session().label("sxb.ui.company.news_event.pirate", "Pirate activity");
    }
    if (value.contains("luddic")) {
      return session().label("sxb.ui.company.news_event.luddic", "Luddic Path activity");
    }
    if (value.contains("hostility") || value.contains("war")) {
      return session().label("sxb.ui.company.news_event.hostility", "Faction hostility");
    }
    return session().label("sxb.ui.company.news_event.general", "Military development");
  }

  /**
   * 把原版 Intel 与 Campaign 事件的阶段 token 归一为读者能理解的进展阶段。
   *
   * <p>不同事件源使用数字阶段或动作 ID；这里按稳定关键词归纳，无法识别的阶段不原样泄露动作 类名，只回退“行动进行中”，避免新闻正文出现开发字段。
   */
  private String companyMilitaryStageText(String stage) {
    String value = stage == null ? "" : stage.toLowerCase(Locale.ROOT).replace('-', '_');
    if (value.contains("sleeper") || value.contains("dormant") || value.contains("latent")) {
      return session().label("sxb.ui.company.news_stage.dormant", "Dormant network");
    }
    if (value.contains("large") || value.contains("tier") || value.contains("fortified")) {
      return session().label("sxb.ui.company.news_stage.entrenched", "Established base");
    }
    if (value.contains("prepare")
        || value.contains("spawn")
        || value.contains("assemble")
        || value.equals("stage_0")) {
      return session().label("sxb.ui.company.news_stage.preparing", "Preparing to deploy");
    }
    if (value.contains("travel")
        || value.contains("approach")
        || value.contains("enroute")
        || value.contains("inbound")
        || value.contains("outbound")
        || value.equals("stage_1")) {
      return session().label("sxb.ui.company.news_stage.enroute", "En route");
    }
    if (value.contains("blockade") || value.equals("stage_2")) {
      return session().label("sxb.ui.company.news_stage.blockade", "Imposing the blockade");
    }
    if (value.contains("raid") || value.equals("stage_3")) {
      return session().label("sxb.ui.company.news_stage.raid", "Conducting raids");
    }
    if (value.contains("bombard") || value.equals("stage_4")) {
      return session().label("sxb.ui.company.news_stage.bombardment", "Orbital pressure");
    }
    if (value.contains("assault")
        || value.contains("landing")
        || value.contains("ground")
        || value.equals("stage_5")) {
      return session().label("sxb.ui.company.news_stage.ground", "Ground operations");
    }
    if (value.contains("occupy")
        || value.contains("capture")
        || value.contains("secure")
        || value.equals("stage_6")) {
      return session().label("sxb.ui.company.news_stage.securing", "Securing control");
    }
    if (value.contains("return") || value.contains("withdraw") || value.equals("stage_7")) {
      return session().label("sxb.ui.company.news_stage.withdrawing", "Withdrawing");
    }
    if (value.contains("complete") || value.contains("succeed") || value.equals("stage_8")) {
      return session().label("sxb.ui.company.news_stage.complete", "Operation completed");
    }
    return session().label("sxb.ui.company.news_stage.active", "Operation underway");
  }

  /** 把事件发起势力 ID 转为本地化名称；未知或被宿主原样回传的 ID 不冒充真实势力名。 */
  private String companyNewsActorText(String factionId) {
    String raw = factionId == null ? "" : factionId.trim();
    if (raw.isEmpty()) {
      return session().label("sxb.ui.company.news_actor_unknown", "An unidentified fleet");
    }
    String display = session().factionDisplayName(raw);
    if (display == null || display.trim().isEmpty() || display.trim().equalsIgnoreCase(raw)) {
      return session().label("sxb.ui.company.news_actor_unknown", "An unidentified fleet");
    }
    return display.trim();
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

  /**
   * 将已提交快照投影为订单仪表盘内容。
   *
   * <p>指标与筛选数量始终来自快照中的全量活动/终态订单，卡片列表再叠加当前快速筛选、搜索和 最近/最早排序；所有数值都保留真实口径，缺少分批计划或费用证据时只展示已知字段，不伪造。
   */
  OrdersDashboardContentV1 ordersDashboardContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    boolean history = session().terminalOrderHistory;
    List<OrderReadViewV1> filtered = ordersDashboardFiltered(snapshot);
    session().ensureSelectedOrder(snapshot, filtered);
    List<OrdersDashboardContentV1.MetricV1> metrics = ordersDashboardMetrics(snapshot, history);
    List<OrdersDashboardContentV1.ActionV1> tabs =
        Arrays.asList(
            ordersDashboardAction(
                "orders-tab-active",
                session().productLabel("sxb.ui.orders.tab.active", "Active", "活动"),
                true,
                !history,
                OrdersDashboardContentV1.ToneV1.MUTED,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_HISTORY_TOGGLE)),
            ordersDashboardAction(
                "orders-tab-history",
                session().productLabel("sxb.ui.orders.tab.history", "History", "历史"),
                true,
                history,
                OrdersDashboardContentV1.ToneV1.MUTED,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_HISTORY_TOGGLE)));
    List<OrdersDashboardContentV1.ActionV1> filters =
        ordersDashboardFilterActions(snapshot, history);
    OrdersDashboardContentV1.SearchV1 search =
        new OrdersDashboardContentV1.SearchV1(
            "orders-search",
            session().ordersSearchQuery,
            session()
                .productLabel(
                    "sxb.ui.orders.search_placeholder", "Search company / type", "搜索公司 / 类型"),
            true,
            session().ordersSearchFocused,
            new OrdersDashboardContentV1.SearchListenerV1() {
              @Override
              public void changed(String value) {
                ordersSearchChanged(value);
              }

              @Override
              public void submitted(String value) {
                ordersSearchSubmitted(value);
              }

              @Override
              public void cancelled() {
                ordersSearchCancelled();
              }
            });
    OrdersDashboardContentV1.ActionV1 recent =
        ordersDashboardAction(
            "orders-sort-recent",
            session().ordersSortRecentFirst
                ? session().productLabel("sxb.ui.orders.sort.recent", "Recent", "最近")
                : session().productLabel("sxb.ui.orders.sort.oldest", "Oldest", "最早"),
            true,
            false,
            OrdersDashboardContentV1.ToneV1.MUTED,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_SORT_RECENT));
    List<OrdersDashboardContentV1.OrderCardV1> cards =
        new ArrayList<OrdersDashboardContentV1.OrderCardV1>(filtered.size());
    for (OrderReadViewV1 view : filtered) {
      cards.add(ordersDashboardCard(snapshot, view));
    }
    OrdersDashboardContentV1.ExecutionV1 execution =
        history ? null : ordersExecutionContent(snapshot, filtered);
    return new OrdersDashboardContentV1(
        history,
        metrics,
        tabs,
        filters,
        search,
        recent,
        history
            ? session().productLabel("sxb.ui.orders.history_title", "Order history", "历史委托")
            : session().productLabel("sxb.ui.orders.section", "Active orders", "活动委托"),
        Integer.toString(filtered.size()),
        history
            ? session().productLabel("sxb.ui.orders.read_only_hint", "Read only", "只读")
            : session().productLabel("sxb.ui.orders.hover_hint", "Hover to inspect", "悬停查看详情"),
        cards,
        execution,
        history
            ? session()
                .productLabel(
                    "sxb.ui.orders.history_empty",
                    "No terminal orders are available.",
                    "没有符合当前筛选的历史委托。")
            : session()
                .productLabel(
                    "sxb.ui.orders.filter_empty",
                    "No working orders match this filter.",
                    "没有符合当前筛选的活动委托。"));
  }

  /** 快照尚未可用时仍渲染完整订单骨架，但所有操作禁用并由空卡说明失败语义。 */
  OrdersDashboardContentV1 unavailableOrdersDashboardContent() {
    String unavailable =
        session()
            .productLabel(
                "sxb.ui.runtime.unavailable",
                "The trading service is temporarily unavailable.",
                "交易服务暂时不可用。");
    List<OrdersDashboardContentV1.ActionV1> tabs =
        Arrays.asList(
            ordersDashboardAction(
                "orders-tab-active",
                session().productLabel("sxb.ui.orders.tab.active", "Active", "活动"),
                false,
                true,
                OrdersDashboardContentV1.ToneV1.MUTED,
                TradingTerminalWorkstationPresenterV1::disabledNavigationAction),
            ordersDashboardAction(
                "orders-tab-history",
                session().productLabel("sxb.ui.orders.tab.history", "History", "历史"),
                false,
                false,
                OrdersDashboardContentV1.ToneV1.MUTED,
                TradingTerminalWorkstationPresenterV1::disabledNavigationAction));
    return new OrdersDashboardContentV1(
        session().terminalOrderHistory,
        Arrays.asList(
            new OrdersDashboardContentV1.MetricV1(
                session().productLabel("sxb.ui.orders.section", "Active orders", "活动委托"),
                "-",
                "",
                OrdersDashboardContentV1.ToneV1.MUTED),
            new OrdersDashboardContentV1.MetricV1(
                session().productLabel("sxb.ui.runtime.reserved", "Reserved", "冻结资金"),
                "-",
                "",
                OrdersDashboardContentV1.ToneV1.MUTED),
            new OrdersDashboardContentV1.MetricV1(
                session().productLabel("sxb.ui.orders.metric.today_fills", "Filled today", "今日成交"),
                "-",
                "",
                OrdersDashboardContentV1.ToneV1.MUTED),
            new OrdersDashboardContentV1.MetricV1(
                session().productLabel("sxb.ui.orders.metric.attention", "Attention", "需要关注"),
                "-",
                "",
                OrdersDashboardContentV1.ToneV1.MUTED)),
        tabs,
        Collections.<OrdersDashboardContentV1.ActionV1>emptyList(),
        new OrdersDashboardContentV1.SearchV1(
            "orders-search",
            "",
            session()
                .productLabel(
                    "sxb.ui.orders.search_placeholder", "Search company / type", "搜索公司 / 类型"),
            false,
            false,
            new OrdersDashboardContentV1.SearchListenerV1() {
              @Override
              public void changed(String value) {}

              @Override
              public void submitted(String value) {}

              @Override
              public void cancelled() {}
            }),
        ordersDashboardAction(
            "orders-sort-recent",
            session().productLabel("sxb.ui.orders.sort.recent", "Recent", "最近"),
            false,
            false,
            OrdersDashboardContentV1.ToneV1.MUTED,
            TradingTerminalWorkstationPresenterV1::disabledNavigationAction),
        session().productLabel("sxb.ui.orders.section", "Active orders", "活动委托"),
        "0",
        "",
        Collections.<OrdersDashboardContentV1.OrderCardV1>emptyList(),
        session().terminalOrderHistory
            ? null
            : new OrdersDashboardContentV1.ExecutionV1(
                session().productLabel("sxb.ui.orders.batch_execution", "Batch execution", "分批执行"),
                "",
                "",
                Collections.<OrdersDashboardContentV1.TimelinePointV1>emptyList(),
                0f,
                ""),
        unavailable);
  }

  /** 构造订单右侧检查器内容；未选中时保留结构完整的空提示与禁用动作。 */
  OrdersInspectorContentV1 ordersInspectorContent(CommittedSnapshotV1 snapshot) {
    Optional<OrderReadViewV1> selected = session().selectedOrder(snapshot);
    if (!selected.isPresent()) {
      String prompt =
          session().terminalOrderHistory
              ? session()
                  .productLabel(
                      "sxb.ui.orders.select_history_prompt",
                      "Select a historical order to inspect its details.",
                      "选择一笔历史委托查看详情。")
              : session()
                  .productLabel(
                      "sxb.ui.orders.select_prompt",
                      "Select a working order to inspect its details.",
                      "选择一笔活动委托查看详情。");
      return new OrdersInspectorContentV1(
          session().terminalOrderHistory, null, null, null, null, null, prompt);
    }
    OrderReadViewV1 view = selected.get();
    OrderV2 order = view.order();
    boolean history = session().terminalOrderHistory || order.status().isTerminal();
    String companyName = session().instrumentDisplayName(order.instrumentId());
    int companyColor = session().companyNameColor(order.instrumentId());
    long requested = Math.max(0L, order.requestedQuantity().units());
    long remaining = Math.max(0L, Math.min(requested, order.remainingQuantity().units()));
    long filled = Math.max(0L, requested - remaining);
    float progress = requested <= 0L ? 0f : Math.max(0f, Math.min(1f, filled / (float) requested));
    OrdersDashboardContentV1.ToneV1 sideTone = ordersSideTone(order.side());
    OrdersDashboardContentV1.ToneV1 statusTone = ordersStatusTone(order.status());
    String price = ordersOrderPriceText(order);
    long reservedMinor = ordersReservationAmountMinor(view);
    long feeMinor =
        view.reservation().isPresent() ? view.reservation().get().feeBuffer().minorUnits() : 0L;
    List<CashTradingAccountReadViewV1.FillV1> orderFills =
        ordersFillsFor(snapshot, order.orderId());
    long filledNotional = ordersFillsNotionalMinor(orderFills);

    List<OrdersInspectorContentV1.KeyValueV1> detailFields =
        Arrays.asList(
            ordersField(
                session().productLabel("sxb.ui.orders.field.price", "Price", "委托价"),
                price,
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.tif", "TIF", "有效期"),
                session().orderTimeInForceText(order.timeInForce()),
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.reserved", "Reserved", "冻结"),
                reservedMinor > 0L ? session().money(reservedMinor) : "-",
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.fee", "Est. fee", "预计费用"),
                feeMinor > 0L ? session().money(feeMinor) : "-",
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.quantity", "Order qty", "委托数量"),
                requested + " " + session().label("sxb.ui.orders.share_unit", "sh"),
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.remaining", "Remaining", "剩余数量"),
                remaining + " " + session().label("sxb.ui.orders.share_unit", "sh"),
                OrdersDashboardContentV1.ToneV1.TEXT));
    OrdersInspectorContentV1.DetailsV1 details =
        new OrdersInspectorContentV1.DetailsV1(
            session().productLabel("sxb.ui.orders.details", "Order details", "委托详情"),
            session().orderStatusText(order.status()),
            statusTone,
            companyName,
            companyColor,
            session().sideText(order.side()),
            sideTone,
            session().orderTypeText(order.orderType()),
            filled
                + " / "
                + requested
                + " "
                + session().productLabel("sxb.ui.orders.filled_state", "filled", "已成交"),
            remaining + " " + session().productLabel("sxb.ui.orders.remaining_state", "left", "剩余"),
            progress,
            detailFields);
    OrdersInspectorContentV1.PricePathV1 pricePath = ordersPricePath(snapshot, view, history);
    OrdersInspectorContentV1.ConstraintsV1 constraints =
        ordersConstraints(snapshot, view, filled, filledNotional, orderFills, history);
    OrdersInspectorContentV1.SlicesV1 slices = ordersSlices(view, orderFills, filled, history);
    final String orderId = order.orderId();
    OrdersInspectorContentV1.ActionsV1 actions =
        new OrdersInspectorContentV1.ActionsV1(
            ordersDashboardAction(
                "cancel-selected-order",
                history
                    ? session().productLabel("sxb.ui.orders.read_only_action", "Read only", "只读")
                    : session().productLabel("sxb.ui.orders.cancel_action", "Cancel order", "撤单"),
                !history && !session().isRuntimeViewStale(),
                false,
                history
                    ? OrdersDashboardContentV1.ToneV1.MUTED
                    : OrdersDashboardContentV1.ToneV1.NEGATIVE,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_CANCEL_PREFIX + orderId)),
            ordersDashboardAction(
                "view-selected-order-company",
                session().productLabel("sxb.ui.orders.view_company", "View company", "查看公司"),
                true,
                false,
                OrdersDashboardContentV1.ToneV1.ACCENT,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_ORDER_VIEW_COMPANY_PREFIX
                            + order.instrumentId())));
    return new OrdersInspectorContentV1(
        history,
        details,
        pricePath,
        constraints,
        slices,
        actions,
        session()
            .productLabel(
                "sxb.ui.orders.select_prompt",
                "Select a working order to inspect its details.",
                "选择一笔活动委托查看详情。"));
  }

  /** 按当前历史/活动上下文、快速筛选、搜索与排序返回可见订单。 */
  List<OrderReadViewV1> ordersDashboardFiltered(CommittedSnapshotV1 snapshot) {
    boolean history = session().terminalOrderHistory;
    List<OrderReadViewV1> source = history ? snapshot.terminalOrders() : snapshot.activeOrders();
    String query =
        session().ordersSearchQuery == null
            ? ""
            : session().ordersSearchQuery.trim().toLowerCase(Locale.ROOT);
    List<OrderReadViewV1> result = new ArrayList<OrderReadViewV1>();
    for (OrderReadViewV1 view : source) {
      OrderV2 order = view.order();
      if (!ordersMatchesFilter(view, history)) {
        continue;
      }
      if (!query.isEmpty()) {
        String haystack =
            (session().instrumentDisplayName(order.instrumentId())
                    + " "
                    + session().sideText(order.side())
                    + " "
                    + session().orderTypeText(order.orderType())
                    + " "
                    + session().orderStatusText(order.status())
                    + " "
                    + order.orderId())
                .toLowerCase(Locale.ROOT);
        if (!haystack.contains(query)) {
          continue;
        }
      }
      result.add(view);
    }
    result.sort(
        (left, right) -> {
          long leftSequence = left.order().globalSequenceNo();
          long rightSequence = right.order().globalSequenceNo();
          return session().ordersSortRecentFirst
              ? Long.compare(rightSequence, leftSequence)
              : Long.compare(leftSequence, rightSequence);
        });
    return result;
  }

  private boolean ordersMatchesFilter(OrderReadViewV1 view, boolean history) {
    OrderV2 order = view.order();
    OrdersViewFilterV1 filter = session().ordersViewFilter;
    if (filter == null || filter == OrdersViewFilterV1.ALL) {
      return history ? order.status().isTerminal() : !order.status().isTerminal();
    }
    if (history) {
      switch (filter) {
        case COMPLETED:
          return order.status() == OrderStatus.COMPLETED;
        case CANCELLED:
          return order.status() == OrderStatus.CANCELLED
              || order.status() == OrderStatus.PARTIALLY_FILLED_CANCELLED;
        case EXPIRED:
          return order.status() == OrderStatus.EXPIRED || order.status() == OrderStatus.REJECTED;
        default:
          return false;
      }
    }
    switch (filter) {
      case CANCELLABLE:
        return !order.status().isTerminal();
      case BATCHED:
        return order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE;
      case PENDING_TRIGGER:
        return order.status() == OrderStatus.PENDING_TRIGGER;
      case ATTENTION:
        return order.status() == OrderStatus.PENDING_PROTECTION
            || order.status() == OrderStatus.SUSPENDED
            || order.reasonCode().isPresent();
      default:
        return false;
    }
  }

  private List<OrdersDashboardContentV1.MetricV1> ordersDashboardMetrics(
      CommittedSnapshotV1 snapshot, boolean history) {
    if (history) {
      int completed = 0;
      int cancelled = 0;
      int expired = 0;
      for (OrderReadViewV1 view : snapshot.terminalOrders()) {
        OrderStatus status = view.order().status();
        if (status == OrderStatus.COMPLETED) {
          completed++;
        } else if (status == OrderStatus.CANCELLED
            || status == OrderStatus.PARTIALLY_FILLED_CANCELLED) {
          cancelled++;
        } else if (status == OrderStatus.EXPIRED || status == OrderStatus.REJECTED) {
          expired++;
        }
      }
      return Arrays.asList(
          new OrdersDashboardContentV1.MetricV1(
              session().productLabel("sxb.ui.orders.metric.history", "Order history", "历史委托"),
              snapshot.terminalOrders().size()
                  + " "
                  + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
              session().productLabel("sxb.ui.orders.baseline.read_only", "Read only", "只读"),
              OrdersDashboardContentV1.ToneV1.TEXT),
          new OrdersDashboardContentV1.MetricV1(
              session().productLabel("sxb.ui.orders.metric.completed", "Completed", "已完成"),
              completed + " " + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
              session().productLabel("sxb.ui.orders.baseline.settled", "Settled", "已结算"),
              OrdersDashboardContentV1.ToneV1.TEXT),
          new OrdersDashboardContentV1.MetricV1(
              session().productLabel("sxb.ui.orders.metric.cancelled", "Cancelled", "已撤销"),
              cancelled + " " + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
              session().productLabel("sxb.ui.orders.baseline.released", "Released", "已释放"),
              OrdersDashboardContentV1.ToneV1.TEXT),
          new OrdersDashboardContentV1.MetricV1(
              session().productLabel("sxb.ui.orders.metric.expired", "Expired", "已过期"),
              expired + " " + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
              session().productLabel("sxb.ui.orders.baseline.expired", "Expired", "已过期"),
              OrdersDashboardContentV1.ToneV1.WARNING));
    }
    int cancellable = 0;
    int attention = 0;
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      OrderStatus status = view.order().status();
      if (!status.isTerminal()) {
        cancellable++;
      }
      if (status == OrderStatus.PENDING_PROTECTION || status == OrderStatus.SUSPENDED) {
        attention++;
      }
    }
    long today = snapshot.observation().dayId();
    int todayFillCount = 0;
    long todayNotional = 0L;
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (fill.gameDay() != today) {
        continue;
      }
      todayFillCount++;
      todayNotional =
          ordersSaturatingAdd(
              todayNotional,
              ordersSaturatingMultiply(fill.quantity().units(), fill.fillPrice().raw()));
    }
    return Arrays.asList(
        new OrdersDashboardContentV1.MetricV1(
            session().productLabel("sxb.ui.orders.section", "Active orders", "活动委托"),
            snapshot.activeOrders().size()
                + " "
                + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
            session().productLabel("sxb.ui.orders.baseline.cancellable", "Cancellable", "可撤")
                + " "
                + cancellable
                + " "
                + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
            OrdersDashboardContentV1.ToneV1.TEXT),
        new OrdersDashboardContentV1.MetricV1(
            session().productLabel("sxb.ui.runtime.reserved", "Reserved", "冻结资金"),
            session().money(snapshot.account().orderReserved().minorUnits()),
            session().productLabel("sxb.ui.orders.baseline.reserved", "Order reserve", "订单预占"),
            OrdersDashboardContentV1.ToneV1.TEXT),
        new OrdersDashboardContentV1.MetricV1(
            session().productLabel("sxb.ui.orders.metric.today_fills", "Filled today", "今日成交"),
            todayFillCount
                + " "
                + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
            session().productLabel("sxb.ui.orders.baseline.notional", "Notional", "成交额")
                + " "
                + session().money(todayNotional),
            OrdersDashboardContentV1.ToneV1.TEXT),
        new OrdersDashboardContentV1.MetricV1(
            session().productLabel("sxb.ui.orders.metric.attention", "Attention", "需要关注"),
            attention + " " + session().productLabel("sxb.ui.orders.count_unit", "orders", "笔"),
            session().productLabel("sxb.ui.orders.baseline.trigger", "Price trigger", "价格触发"),
            OrdersDashboardContentV1.ToneV1.WARNING));
  }

  private List<OrdersDashboardContentV1.ActionV1> ordersDashboardFilterActions(
      CommittedSnapshotV1 snapshot, boolean history) {
    List<OrdersDashboardContentV1.ActionV1> actions =
        new ArrayList<OrdersDashboardContentV1.ActionV1>();
    if (history) {
      int completed = 0;
      int cancelled = 0;
      int expired = 0;
      for (OrderReadViewV1 view : snapshot.terminalOrders()) {
        OrderStatus status = view.order().status();
        if (status == OrderStatus.COMPLETED) {
          completed++;
        } else if (status == OrderStatus.CANCELLED
            || status == OrderStatus.PARTIALLY_FILLED_CANCELLED) {
          cancelled++;
        } else if (status == OrderStatus.EXPIRED || status == OrderStatus.REJECTED) {
          expired++;
        }
      }
      actions.add(
          ordersFilterAction(
              OrdersViewFilterV1.ALL,
              session().productLabel("sxb.ui.orders.filter.all", "All", "全部"),
              snapshot.terminalOrders().size()));
      actions.add(
          ordersFilterAction(
              OrdersViewFilterV1.COMPLETED,
              session().productLabel("sxb.ui.orders.filter.completed", "Filled", "已成交"),
              completed));
      actions.add(
          ordersFilterAction(
              OrdersViewFilterV1.CANCELLED,
              session().productLabel("sxb.ui.orders.filter.cancelled", "Cancelled", "已撤销"),
              cancelled));
      actions.add(
          ordersFilterAction(
              OrdersViewFilterV1.EXPIRED,
              session().productLabel("sxb.ui.orders.filter.expired", "Expired", "已过期"),
              expired));
      return actions;
    }
    int cancellable = 0;
    int batched = 0;
    int pendingTrigger = 0;
    int attention = 0;
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      OrderV2 order = view.order();
      if (!order.status().isTerminal()) {
        cancellable++;
      }
      if (order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE) {
        batched++;
      }
      if (order.status() == OrderStatus.PENDING_TRIGGER) {
        pendingTrigger++;
      }
      if (order.status() == OrderStatus.PENDING_PROTECTION
          || order.status() == OrderStatus.SUSPENDED
          || order.reasonCode().isPresent()) {
        attention++;
      }
    }
    actions.add(
        ordersFilterAction(
            OrdersViewFilterV1.ALL,
            session().productLabel("sxb.ui.orders.filter.all", "All", "全部"),
            snapshot.activeOrders().size()));
    actions.add(
        ordersFilterAction(
            OrdersViewFilterV1.CANCELLABLE,
            session().productLabel("sxb.ui.orders.filter.cancellable", "Cancellable", "可撤"),
            cancellable));
    actions.add(
        ordersFilterAction(
            OrdersViewFilterV1.BATCHED,
            session().productLabel("sxb.ui.orders.filter.batched", "Batched", "分批"),
            batched));
    actions.add(
        ordersFilterAction(
            OrdersViewFilterV1.PENDING_TRIGGER,
            session()
                .productLabel("sxb.ui.orders.filter.pending_trigger", "Pending trigger", "待触发"),
            pendingTrigger));
    actions.add(
        ordersFilterAction(
            OrdersViewFilterV1.ATTENTION,
            session().productLabel("sxb.ui.orders.filter.attention", "Attention", "异常"),
            attention));
    return actions;
  }

  private OrdersDashboardContentV1.ActionV1 ordersFilterAction(
      OrdersViewFilterV1 filter, String label, int count) {
    return ordersDashboardAction(
        "orders-filter-" + filter.id(),
        label + " " + count,
        true,
        session().ordersViewFilter == filter,
        session().ordersViewFilter == filter
            ? OrdersDashboardContentV1.ToneV1.ACCENT
            : OrdersDashboardContentV1.ToneV1.MUTED,
        () ->
            buttonPressed(
                TradingTerminalSessionController.OPTION_ORDER_FILTER_PREFIX + filter.id()));
  }

  private OrdersDashboardContentV1.OrderCardV1 ordersDashboardCard(
      CommittedSnapshotV1 snapshot, OrderReadViewV1 view) {
    OrderV2 order = view.order();
    long requested = Math.max(0L, order.requestedQuantity().units());
    long remaining = Math.max(0L, Math.min(requested, order.remainingQuantity().units()));
    long filled = requested - remaining;
    float progress = requested <= 0L ? 0f : filled / (float) requested;
    String price = ordersOrderPriceText(order);
    String company = session().instrumentDisplayName(order.instrumentId());
    String reservation = ordersCardReservationText(snapshot, view);
    String footerLeft = ordersOrderFooterLeft(order);
    OrdersDashboardContentV1.TooltipV1 tooltip =
        new OrdersDashboardContentV1.TooltipV1(
            company
                + " · "
                + session().orderTypeText(order.orderType())
                + session().sideText(order.side()),
            filled + " / " + requested + " " + session().label("sxb.ui.orders.share_unit", "sh"),
            session().productLabel("sxb.ui.orders.tooltip.price", "Price", "价格")
                + " "
                + price
                + " · "
                + session().orderTimeInForceText(order.timeInForce()),
            reservation,
            session().productLabel("sxb.ui.orders.tooltip.remaining", "Remaining", "剩余")
                + " "
                + remaining
                + " "
                + session().label("sxb.ui.orders.share_unit", "sh"));
    final String orderId = order.orderId();
    return new OrdersDashboardContentV1.OrderCardV1(
        orderId,
        session().sideText(order.side()),
        ordersSideTone(order.side()),
        company,
        session().companyNameColor(order.instrumentId()),
        session().orderTypeText(order.orderType()),
        filled + " / " + requested,
        price,
        session().orderStatusText(order.status()),
        ordersStatusTone(order.status()),
        progress,
        ordersSideTone(order.side()),
        footerLeft,
        reservation,
        orderId.equals(session().selectedOrderId),
        tooltip,
        () -> buttonPressed(TradingTerminalSessionController.OPTION_SELECT_ORDER_PREFIX + orderId));
  }

  private OrdersDashboardContentV1.ExecutionV1 ordersExecutionContent(
      CommittedSnapshotV1 snapshot, List<OrderReadViewV1> visible) {
    OrderReadViewV1 selected = null;
    for (OrderReadViewV1 view : visible) {
      if (view.order().orderId().equals(session().selectedOrderId)) {
        selected = view;
        break;
      }
    }
    if (selected == null && !visible.isEmpty()) {
      selected = visible.get(0);
    }
    if (selected == null) {
      return new OrdersDashboardContentV1.ExecutionV1(
          session().productLabel("sxb.ui.orders.batch_execution", "Batch execution", "分批执行"),
          session()
              .productLabel(
                  "sxb.ui.orders.execution_empty",
                  "Select an active order to inspect execution.",
                  "选择一笔活动委托查看执行节奏。"),
          "",
          Collections.<OrdersDashboardContentV1.TimelinePointV1>emptyList(),
          0f,
          "");
    }
    OrderV2 order = selected.order();
    long requested = Math.max(0L, order.requestedQuantity().units());
    long remaining = Math.max(0L, Math.min(requested, order.remainingQuantity().units()));
    long filled = requested - remaining;
    float progress = requested <= 0L ? 0f : filled / (float) requested;
    List<CashTradingAccountReadViewV1.FillV1> fills = ordersFillsFor(snapshot, order.orderId());
    fills.sort((left, right) -> Long.compare(left.gameDay(), right.gameDay()));
    List<OrdersDashboardContentV1.TimelinePointV1> points =
        new ArrayList<OrdersDashboardContentV1.TimelinePointV1>();
    int index = 0;
    while (index < fills.size()) {
      long day = fills.get(index).gameDay();
      long units = 0L;
      while (index < fills.size() && fills.get(index).gameDay() == day) {
        units += fills.get(index).quantity().units();
        index++;
      }
      points.add(
          new OrdersDashboardContentV1.TimelinePointV1(
              ordersCompactGameDay(day),
              session().productLabel("sxb.ui.orders.timeline.filled", "Filled", "已成交")
                  + " "
                  + units,
              OrdersDashboardContentV1.ToneV1.SUCCESS));
    }
    if (remaining > 0L) {
      points.add(
          new OrdersDashboardContentV1.TimelinePointV1(
              ordersCompactGameDay(snapshot.observation().dayId()),
              session().productLabel("sxb.ui.orders.timeline.pending", "Pending", "待执行")
                  + " "
                  + remaining,
              OrdersDashboardContentV1.ToneV1.WARNING));
    }
    String badge =
        order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE
            ? session().productLabel("sxb.ui.orders.batch_remaining", "Batch remaining", "剩余")
                + " "
                + remaining
                + " "
                + session().label("sxb.ui.orders.share_unit", "sh")
            : session().orderTimeInForceText(order.timeInForce());
    String subtitle =
        session().instrumentDisplayName(order.instrumentId())
            + " · "
            + session().productLabel("sxb.ui.orders.remaining", "Remaining", "剩余")
            + " "
            + remaining
            + " / "
            + requested
            + " "
            + session().label("sxb.ui.orders.share_unit", "sh");
    return new OrdersDashboardContentV1.ExecutionV1(
        session().productLabel("sxb.ui.orders.batch_execution", "Batch execution", "分批执行"),
        subtitle,
        badge,
        points,
        progress,
        session().productLabel("sxb.ui.orders.progress", "Executed", "已执行")
            + " "
            + Math.round(progress * 100f)
            + "%");
  }

  private OrdersInspectorContentV1.PricePathV1 ordersPricePath(
      CommittedSnapshotV1 snapshot, OrderReadViewV1 view, boolean history) {
    OrderV2 order = view.order();
    List<CashTradingAccountReadViewV1.FillV1> fills =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (order.instrumentId().equals(fill.instrumentId())) {
        fills.add(fill);
      }
    }
    fills.sort(
        (left, right) -> {
          int day = Long.compare(left.gameDay(), right.gameDay());
          return day != 0 ? day : Long.compare(left.transactionTick(), right.transactionTick());
        });
    List<Float> points = new ArrayList<Float>();
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      points.add(Float.valueOf(fill.fillPrice().raw() / (float) Price.SCALE));
    }
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(order.instrumentId());
    Price current = market == null ? null : market.snapshot().cleanMark();
    if (points.isEmpty() && current != null) {
      points.add(Float.valueOf(current.raw() / (float) Price.SCALE));
    }
    if (!points.isEmpty()
        && current != null
        && Math.abs(
                points.get(points.size() - 1).floatValue() - current.raw() / (float) Price.SCALE)
            > 0.0001f) {
      points.add(Float.valueOf(current.raw() / (float) Price.SCALE));
    }
    if (points.isEmpty()) {
      if (order.limitPrice().isPresent()) {
        points.add(Float.valueOf(order.limitPrice().get().raw() / (float) Price.SCALE));
      } else if (order.triggerPrice().isPresent()) {
        points.add(Float.valueOf(order.triggerPrice().get().raw() / (float) Price.SCALE));
      } else {
        points.add(Float.valueOf(1f));
      }
    }
    Optional<Price> markerPrice =
        order.limitPrice().isPresent() ? order.limitPrice() : order.triggerPrice();
    String badge = session().orderTypeText(order.orderType()) + " " + ordersOrderPriceText(order);
    String currentValue =
        current == null ? "-" : TradingTerminalSessionController.priceText(current);
    String distance = session().productLabel("sxb.ui.orders.no_distance", "No comparison", "无可比价格");
    if (markerPrice.isPresent() && current != null) {
      long delta = markerPrice.get().raw() - current.raw();
      distance =
          session().productLabel("sxb.ui.orders.distance_to_order", "Distance", "距委托价")
              + " "
              + (delta > 0L ? "+" : delta < 0L ? "-" : "")
              + TradingTerminalSessionController.priceText(Price.ofRaw(Math.abs(delta)));
    }
    return new OrdersInspectorContentV1.PricePathV1(
        session().productLabel("sxb.ui.orders.price_path", "Price path", "价格路径"),
        badge,
        points,
        markerPrice.isPresent()
            ? markerPrice.get().raw() / (float) Price.SCALE
            : points.get(points.size() - 1).floatValue(),
        markerPrice.isPresent(),
        session().productLabel("sxb.ui.orders.current_price", "Last", "现价"),
        currentValue,
        distance);
  }

  private OrdersInspectorContentV1.ConstraintsV1 ordersConstraints(
      CommittedSnapshotV1 snapshot,
      OrderReadViewV1 view,
      long filled,
      long filledNotional,
      List<CashTradingAccountReadViewV1.FillV1> fills,
      boolean history) {
    OrderV2 order = view.order();
    if (history) {
      long quantity = 0L;
      long notional = 0L;
      long fee = 0L;
      for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
        quantity = ordersSaturatingAdd(quantity, fill.quantity().units());
        notional =
            ordersSaturatingAdd(
                notional,
                ordersSaturatingMultiply(fill.quantity().units(), fill.fillPrice().raw()));
        if (fill.feeMinorUnits().isPresent()) {
          fee = ordersSaturatingAdd(fee, Math.max(0L, fill.feeMinorUnits().getAsLong()));
        }
      }
      Price average = ordersAverageFillPrice(fills);
      return new OrdersInspectorContentV1.ConstraintsV1(
          session().productLabel("sxb.ui.orders.execution_result", "Execution result", "成交结果"),
          Arrays.asList(
              ordersField(
                  session().productLabel("sxb.ui.orders.field.filled_qty", "Filled qty", "成交数量"),
                  quantity + " " + session().label("sxb.ui.orders.share_unit", "sh"),
                  OrdersDashboardContentV1.ToneV1.TEXT),
              ordersField(
                  session().productLabel("sxb.ui.orders.field.avg_price", "Avg price", "成交均价"),
                  average == null ? "-" : TradingTerminalSessionController.priceText(average),
                  OrdersDashboardContentV1.ToneV1.TEXT),
              ordersField(
                  session()
                      .productLabel("sxb.ui.orders.field.filled_notional", "Filled amount", "成交金额"),
                  notional > 0L ? session().money(notional) : "-",
                  OrdersDashboardContentV1.ToneV1.TEXT),
              ordersField(
                  session().productLabel("sxb.ui.orders.field.fee", "Est. fee", "预计费用"),
                  fee > 0L ? session().money(fee) : "-",
                  OrdersDashboardContentV1.ToneV1.TEXT),
              ordersField(
                  session().productLabel("sxb.ui.orders.field.final", "Final status", "终态"),
                  session().orderStatusText(order.status()),
                  ordersStatusTone(order.status()))),
          -1);
    }
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    long availableMargin =
        snapshot
            .riskResult()
            .flatMap(result -> result.snapshot())
            .map(risk -> risk.availableMargin().minorUnits())
            .orElse(0L);
    long dailyRemaining = 0L;
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(order.instrumentId());
    if (market != null) {
      dailyRemaining =
          Math.max(
              0L,
              market.snapshot().dailyPlayerBudget().units()
                  - market.snapshot().dailyPlayerConsumed().units());
    }
    String riskText = session().riskStateText(snapshot);
    OrdersDashboardContentV1.ToneV1 riskTone =
        context != null && "SUCCESS".equals(context.riskTone)
            ? OrdersDashboardContentV1.ToneV1.SUCCESS
            : OrdersDashboardContentV1.ToneV1.WARNING;
    long reserved = ordersReservationAmountMinor(view);
    long fee =
        view.reservation().isPresent()
            ? Math.max(0L, view.reservation().get().feeBuffer().minorUnits())
            : 0L;
    return new OrdersInspectorContentV1.ConstraintsV1(
        session()
            .productLabel("sxb.ui.orders.execution_constraints", "Execution constraints", "执行约束"),
        Arrays.asList(
            ordersField(
                session()
                    .productLabel(
                        "sxb.ui.orders.field.available_margin", "Available margin", "可用保证金"),
                session().money(availableMargin),
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session()
                    .productLabel(
                        "sxb.ui.orders.field.daily_remaining", "Daily remaining", "今日剩余额度"),
                dailyRemaining + " " + session().label("sxb.ui.orders.share_unit", "sh"),
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.risk_check", "Risk check", "风险检查"),
                riskText,
                riskTone),
            ordersField(
                session()
                    .productLabel("sxb.ui.orders.field.reserved_funds", "Reserved funds", "冻结资金"),
                reserved > 0L ? session().money(reserved) : "-",
                OrdersDashboardContentV1.ToneV1.TEXT),
            ordersField(
                session().productLabel("sxb.ui.orders.field.fee", "Est. fee", "预计费用"),
                fee > 0L ? session().money(fee) : "-",
                OrdersDashboardContentV1.ToneV1.TEXT)),
        3);
  }

  private OrdersInspectorContentV1.SlicesV1 ordersSlices(
      OrderReadViewV1 view,
      List<CashTradingAccountReadViewV1.FillV1> fills,
      long filled,
      boolean history) {
    List<CashTradingAccountReadViewV1.FillV1> ordered =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>(fills);
    ordered.sort(
        (left, right) -> {
          int day = Long.compare(right.gameDay(), left.gameDay());
          return day != 0 ? day : Long.compare(right.transactionTick(), left.transactionTick());
        });
    List<OrdersInspectorContentV1.SliceRowV1> rows =
        new ArrayList<OrdersInspectorContentV1.SliceRowV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : ordered) {
      if (rows.size() >= 6) {
        break;
      }
      rows.add(
          new OrdersInspectorContentV1.SliceRowV1(
              ordersCompactGameDay(fill.gameDay()),
              fill.quantity().units() + " " + session().label("sxb.ui.orders.share_unit", "sh"),
              TradingTerminalSessionController.priceText(fill.fillPrice()),
              session().productLabel("sxb.ui.orders.slice.filled", "Filled", "已成交"),
              OrdersDashboardContentV1.ToneV1.SUCCESS));
    }
    if (rows.isEmpty()) {
      OrderV2 order = view.order();
      rows.add(
          new OrdersInspectorContentV1.SliceRowV1(
              "--",
              (filled > 0L ? filled : order.requestedQuantity().units())
                  + " "
                  + session().label("sxb.ui.orders.share_unit", "sh"),
              ordersOrderPriceText(order),
              session().orderStatusText(order.status()),
              ordersStatusTone(order.status())));
    }
    return new OrdersInspectorContentV1.SlicesV1(
        session().productLabel("sxb.ui.orders.slices", "Slice log", "切片记录"), rows);
  }

  private String ordersCardReservationText(CommittedSnapshotV1 snapshot, OrderReadViewV1 view) {
    OrderV2 order = view.order();
    long reserved = ordersReservationAmountMinor(view);
    StringBuilder text = new StringBuilder();
    if (reserved > 0L) {
      text.append(
              session()
                  .productLabel(
                      order.side() == OrderSide.SELL
                          ? "sxb.ui.orders.expected"
                          : "sxb.ui.orders.frozen_short",
                      order.side() == OrderSide.SELL ? "Est." : "Frozen",
                      order.side() == OrderSide.SELL ? "预计" : "冻结"))
          .append(' ')
          .append(session().money(reserved));
      long fee =
          view.reservation().isPresent()
              ? Math.max(0L, view.reservation().get().feeBuffer().minorUnits())
              : 0L;
      if (fee > 0L) {
        text.append(" · ")
            .append(session().productLabel("sxb.ui.orders.fee_short", "Fee", "费"))
            .append(' ')
            .append(session().money(fee));
      }
      return text.toString();
    }
    long notional = ordersFillsNotionalMinor(ordersFillsFor(snapshot, order.orderId()));
    if (notional > 0L) {
      return session().productLabel("sxb.ui.orders.filled_notional_short", "Filled", "成交")
          + " "
          + session().money(notional);
    }
    return order.status().isTerminal()
        ? session().productLabel("sxb.ui.orders.unfilled_short", "Unfilled", "未成交")
        : "";
  }

  private String ordersOrderFooterLeft(OrderV2 order) {
    if (order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE) {
      return session().productLabel("sxb.ui.orders.batch_short", "Batch", "分批");
    }
    if (order.orderType() == OrderType.BASIC_STOP) {
      return session().productLabel("sxb.ui.orders.basic_stop_short", "Base stop", "基础止损");
    }
    return session().orderTimeInForceText(order.timeInForce());
  }

  /** 返回订单当前价格：限价优先、其次触发价，否则以市价语义展示。 */
  private String ordersOrderPriceText(OrderV2 order) {
    if (order.limitPrice().isPresent()) {
      return TradingTerminalSessionController.priceText(order.limitPrice().get());
    }
    if (order.triggerPrice().isPresent()) {
      return TradingTerminalSessionController.priceText(order.triggerPrice().get());
    }
    return session().productLabel("sxb.ui.orders.market", "MKT", "市价");
  }

  private long ordersReservationAmountMinor(OrderReadViewV1 view) {
    if (!view.reservation().isPresent()) {
      return 0L;
    }
    ReservationV1 reservation = view.reservation().get();
    return reservation.totalCashReservation().minorUnits() > 0L
        ? reservation.totalCashReservation().minorUnits()
        : ordersSaturatingMultiply(
            reservation.reservedQuantity().units(), reservation.referencePrice().raw());
  }

  private List<CashTradingAccountReadViewV1.FillV1> ordersFillsFor(
      CommittedSnapshotV1 snapshot, String orderId) {
    List<CashTradingAccountReadViewV1.FillV1> result =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (orderId.equals(fill.orderId())) {
        result.add(fill);
      }
    }
    return result;
  }

  private static long ordersFillsNotionalMinor(List<CashTradingAccountReadViewV1.FillV1> fills) {
    long total = 0L;
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      total =
          ordersSaturatingAdd(
              total, ordersSaturatingMultiply(fill.quantity().units(), fill.fillPrice().raw()));
    }
    return total;
  }

  private Price ordersAverageFillPrice(List<CashTradingAccountReadViewV1.FillV1> fills) {
    long totalUnits = 0L;
    double weighted = 0d;
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      long units = fill.quantity().units();
      totalUnits += units;
      weighted += fill.fillPrice().raw() * (double) units;
    }
    return totalUnits <= 0L ? null : Price.ofRaw(Math.round(weighted / totalUnits));
  }

  private OrdersInspectorContentV1.KeyValueV1 ordersField(
      String label, String value, OrdersDashboardContentV1.ToneV1 tone) {
    return new OrdersInspectorContentV1.KeyValueV1(label, value, tone);
  }

  private OrdersDashboardContentV1.ActionV1 ordersDashboardAction(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      OrdersDashboardContentV1.ToneV1 tone,
      Runnable activation) {
    return new OrdersDashboardContentV1.ActionV1(id, label, enabled, selected, tone, activation);
  }

  private OrdersDashboardContentV1.ToneV1 ordersSideTone(OrderSide side) {
    return side == OrderSide.SELL
        ? OrdersDashboardContentV1.ToneV1.NEGATIVE
        : OrdersDashboardContentV1.ToneV1.POSITIVE;
  }

  private OrdersDashboardContentV1.ToneV1 ordersStatusTone(OrderStatus status) {
    switch (status) {
      case COMPLETED:
        return OrdersDashboardContentV1.ToneV1.SUCCESS;
      case CANCELLED:
      case PARTIALLY_FILLED_CANCELLED:
        return OrdersDashboardContentV1.ToneV1.MUTED;
      case EXPIRED:
      case REJECTED:
        return OrdersDashboardContentV1.ToneV1.WARNING;
      case PENDING_TRIGGER:
      case PENDING_PROTECTION:
      case SUSPENDED:
        return OrdersDashboardContentV1.ToneV1.WARNING;
      case PARTIALLY_FILLED:
        return OrdersDashboardContentV1.ToneV1.INFO;
      case ACTIVE:
      default:
        return OrdersDashboardContentV1.ToneV1.ACCENT;
    }
  }

  private static long ordersSaturatingMultiply(long left, long right) {
    if (left == 0L || right == 0L) {
      return 0L;
    }
    try {
      return Math.multiplyExact(left, right);
    } catch (ArithmeticException failure) {
      return left > 0L == right > 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
    }
  }

  private static long ordersSaturatingAdd(long left, long right) {
    try {
      return Math.addExact(left, right);
    } catch (ArithmeticException failure) {
      return (left > 0L) == (right > 0L) ? (left > 0L ? Long.MAX_VALUE : Long.MIN_VALUE) : left;
    }
  }

  ReadOnlyDataContentV1 ordersPageContent(CommittedSnapshotV1 snapshot) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    List<ReadOnlyDataContentV1.ActionV1> toolbar = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    int orderCount =
        session().terminalOrderHistory
            ? snapshot.terminalOrders().size()
            : snapshot.activeOrders().size();
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            "",
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    session()
                        .label(
                            session().terminalOrderHistory
                                ? "sxb.ui.orders.history_title"
                                : "sxb.ui.orders.section",
                            session().terminalOrderHistory ? "ORDER HISTORY" : "WORKING ORDERS"),
                    Integer.toString(orderCount),
                    session().terminalOrderHistory
                        ? ReadOnlyDataContentV1.ToneV1.TEXT
                        : ReadOnlyDataContentV1.ToneV1.FOCUS),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.runtime.reserved", "Reserved"),
                    session().money(snapshot.account().orderReserved().minorUnits()),
                    ReadOnlyDataContentV1.ToneV1.INFO),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.orders.fills", "Fills"),
                    Integer.toString(snapshot.account().recentFills().size()),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.runtime.risk", "Risk"),
                    session().riskStateText(snapshot),
                    readOnlyRiskTone(context)))));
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
      List<UiCardGridViewContentV1.CardV1> cards =
          new ArrayList<UiCardGridViewContentV1.CardV1>(visible.size());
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
        long requested = order.requestedQuantity().units();
        long remaining = order.remainingQuantity().units();
        float progress =
            requested <= 0L
                ? UiCardGridViewContentV1.NO_PROGRESS
                : Math.max(0f, Math.min(1f, (float) (requested - remaining) / (float) requested));
        String footerLeft =
            session().orderTypeText(order.orderType()) + session().orderExecutionSuffix(order);
        String footerRight =
            view.reservation().isPresent()
                ? session().label("sxb.ui.runtime.reserved", "RESERVED")
                    + " "
                    + session().money(view.reservation().get().totalCashReservation().minorUnits())
                : session().terminalOrderHistory
                    ? session()
                        .label(
                            "sxb.ui.orders.history_read_only",
                            "Terminal orders cannot be cancelled and reserve no cash")
                    : "";
        final String orderId = order.orderId();
        cards.add(
            new UiCardGridViewContentV1.CardV1(
                orderId,
                session().sideText(order.side()),
                companyName,
                session().orderStatusText(order.status()),
                remaining + "/" + requested,
                priceText,
                footerLeft,
                footerRight,
                progress,
                tone.semanticTone(),
                session().companyNameColor(order.instrumentId()),
                orderId.equals(session().selectedOrderId),
                true,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_SELECT_ORDER_PREFIX + orderId)));
      }
      blocks.add(
          ReadOnlyDataContentV1.cards(
              new UiCardGridViewContentV1("", 2, "@order-row-select", cards)));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(), 0, null, toolbar, blocks, null);
  }

  /**
   * 构造独立观景台工作区内容。
   *
   * <p>顶部只保留一行真实账户/风险指标和简短状态说明，正文其余空间交给透明舷窗开口。这样观景台 既不是空页面，也不会把业务表格或大段解释性文本重新堆回舷窗上。
   */
  /**
   * 构造观景台完整内容：左侧透明大舷窗由布局测量，右侧只放真正改变画面的视觉设置。
   *
   * <p>边框高光、十字准线、方位刻度和强化装甲框都会写入当前会话设置，壳层绘制器下一帧 即可读取；返回按钮只切回交易终端，不改变市场或账务状态。
   */
  PortholeDeckContentV1 portholeDeckContent(CommittedSnapshotV1 snapshot) {
    PortholeVisualSettingsV1 settings = session().portholeVisualSettings;
    String systemName = portholeLocationName();
    String marketName = portholeLocalMarketName();
    String marketStatus = session().label("sxb.ui.porthole.local_market_open", "Local market open");
    if (snapshot != null) {
      Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
      if (selected.isPresent() && !"TRADABLE".equals(selected.get().availability().name())) {
        marketStatus = session().availabilityText(selected.get().availability());
      }
    }
    return new PortholeDeckContentV1(
        settings,
        session().label("sxb.ui.porthole.controls.title", "Observation controls"),
        session().label("sxb.ui.porthole.controls.mode", "Armored observation"),
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "frame-glow",
                session().label("sxb.ui.porthole.controls.frame_glow", "Frame glow"),
                settings.frameGlowPercent(),
                (value, committed) -> {
                  session().portholeVisualSettings =
                      session().portholeVisualSettings.withFrameGlowPercent(value);
                  refreshPortholeContextHeader();
                })),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1(
                "crosshair",
                session().label("sxb.ui.porthole.controls.crosshair", "Crosshair"),
                settings.crosshairEnabled(),
                () -> {
                  session().portholeVisualSettings =
                      session()
                          .portholeVisualSettings
                          .withCrosshairEnabled(
                              !session().portholeVisualSettings.crosshairEnabled());
                  refreshPortholeContextHeader();
                }),
            new PortholeDeckContentV1.ToggleV1(
                "bearing-ticks",
                session().label("sxb.ui.porthole.controls.bearing_ticks", "Bearing ticks"),
                settings.bearingTicksEnabled(),
                () -> {
                  session().portholeVisualSettings =
                      session()
                          .portholeVisualSettings
                          .withBearingTicksEnabled(
                              !session().portholeVisualSettings.bearingTicksEnabled());
                  refreshPortholeContextHeader();
                }),
            new PortholeDeckContentV1.ToggleV1(
                "reinforced-frame",
                session().label("sxb.ui.porthole.controls.reinforced_frame", "Reinforced frame"),
                settings.reinforcedFrame(),
                () -> {
                  session().portholeVisualSettings =
                      session()
                          .portholeVisualSettings
                          .withReinforcedFrame(!session().portholeVisualSettings.reinforcedFrame());
                  refreshPortholeContextHeader();
                })),
        session().label("sxb.ui.porthole.environment.title", "Environment"),
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1(
                session().label("sxb.ui.porthole.environment.system", "System"), systemName),
            new PortholeDeckContentV1.InfoRowV1(
                session().label("sxb.ui.porthole.environment.dock", "Docking point"), marketName),
            new PortholeDeckContentV1.InfoRowV1(
                session().label("sxb.ui.porthole.environment.market_status", "Market status"),
                marketStatus),
            new PortholeDeckContentV1.InfoRowV1(
                session().label("sxb.ui.porthole.environment.observation", "Observation"),
                settings.reinforcedFrame()
                    ? session()
                        .label(
                            "sxb.ui.porthole.environment.observation_reinforced",
                            "Reinforced armor")
                    : session()
                        .label(
                            "sxb.ui.porthole.environment.observation_standard", "Standard armor"))),
        session().label("sxb.ui.porthole.assist.title", "Observation aids"),
        Arrays.asList(
            session()
                .label(
                    "sxb.ui.porthole.assist.crosshair",
                    "Crosshair centers the observation window without covering the star map."),
            session()
                .label(
                    "sxb.ui.porthole.assist.ticks",
                    "Bearing ticks follow the window rim for quick direction checks."),
            session()
                .label(
                    "sxb.ui.porthole.assist.frame",
                    "Reinforced armor adds structural depth without changing fleet or market state.")),
        Arrays.asList(
            new PortholeDeckContentV1.StatusItemV1(
                session().label("sxb.ui.porthole.status.system", "Current system"), systemName),
            new PortholeDeckContentV1.StatusItemV1(
                session().label("sxb.ui.porthole.status.market", "Local market"), marketName),
            new PortholeDeckContentV1.StatusItemV1(
                session().label("sxb.ui.porthole.status.time", "Game time"), portholeClockStamp())),
        session().label("sxb.ui.porthole.return", "Back to terminal"),
        () ->
            buttonPressed(
                TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX
                    + WorkspaceId.INSTRUMENT.id()));
  }

  ReadOnlyDataContentV1 accountPageContent(CommittedSnapshotV1 snapshot, int viewportHeight) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    AccountUnrealizedPnlReadViewV1 pnlSummary = accountUnrealizedPnlSummary(snapshot);
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    String netAssets =
        context != null && context.hasNetAssets
            ? session().money(context.netAssetsMinorUnits)
            : "-";
    String unrealizedPnl =
        pnlSummary.totalUnrealizedPnlMinorUnits().isPresent()
            ? session().signedMoney(pnlSummary.totalUnrealizedPnlMinorUnits().getAsLong())
            : "-";
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            "",
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.account.net_assets", "Net assets"),
                    netAssets,
                    "",
                    ReadOnlyDataContentV1.ToneV1.FOCUS),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.runtime.cash_balance", "Cash balance"),
                    session().money(snapshot.account().cash().minorUnits()),
                    session().label("sxb.ui.runtime.cash_free", "Available")
                        + " "
                        + session().money(snapshot.account().cashFree().minorUnits()),
                    ReadOnlyDataContentV1.ToneV1.INFO),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.runtime.position_value", "Position value"),
                    session().money(snapshot.positionValueMinorUnits()),
                    Integer.toString(snapshot.positionLots().size())
                        + " "
                        + session().label("sxb.ui.runtime.positions", "Positions"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.MetricV1(
                    session().label("sxb.ui.account.unrealized_pl", "Unrealized P&L"),
                    unrealizedPnl,
                    pnlSummary.returnPercentText(),
                    accountUnrealizedPnlTone(pnlSummary)))));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session().label("sxb.ui.account.positions", "POSITIONS").toUpperCase(Locale.ROOT)));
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

  /**
   * 构造账户专用仪表盘内容：四项资金指标、风险条、持仓、资产/保证金与活动区。
   *
   * <p>所有数值仍来自同一 committed 快照和风险投影；Java 侧只把已格式化字符串和可视化比例装入
   * AccountDashboardContentV1，不重新判断风险状态、成交或可用保证金。
   */
  AccountDashboardContentV1 accountDashboardContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    AccountUnrealizedPnlReadViewV1 pnlSummary = accountUnrealizedPnlSummary(snapshot);
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    String netAssets =
        context != null && context.hasNetAssets
            ? session().money(context.netAssetsMinorUnits)
            : "-";
    long netAssetsMinor =
        context != null && context.hasNetAssets ? context.netAssetsMinorUnits : 0L;
    // 顶部走势必须来自真实 committed 日线历史：净资产卡滚动取最近 720 个自然日的逐日
    // 累计盈亏形状，避免只看到局部噪声；今日盈亏当前没有分时净值序列，因此保持静态，
    // 不拿多日曲线冒充当日走势。两处都不生成样例点，也不从填充文本反推数据。
    long todayForSeries = session().accountCalendarToday();
    float[] assetCurve =
        accountTrailingAssetCurve(snapshot.account().dailyHistory(), todayForSeries);
    float[] todayCurve = new float[0];
    long cash = snapshot.account().cash().minorUnits();
    long cashFree = snapshot.account().cashFree().minorUnits();
    float cashAvailability =
        cash <= 0L ? 0f : (float) Math.max(0d, Math.min(1d, cashFree / (double) cash));
    long today = session().accountCalendarToday();
    AccountDailyHistoryEntryV1 todayEntry =
        today < 0L ? null : accountDailyHistoryEntry(snapshot, today);
    long todayNet = todayEntry == null ? 0L : todayEntry.netPnlMinorDelta();
    UiSemanticToneV1 todayTone = toneForSignedMinorDelta(todayNet);
    String todayReturn = accountReturnPercentText(todayNet, netAssetsMinor);

    Optional<RiskAccountProjectionReadViewV1> projectionOptional =
        session().riskAccountProjection(snapshot);
    StockRiskSnapshotV1 risk =
        projectionOptional.isPresent() && projectionOptional.get().riskSnapshot().isPresent()
            ? projectionOptional.get().riskSnapshot().get()
            : null;
    long equity = risk == null ? 0L : risk.marginEquity().minorUnits();
    String riskState = session().riskStateText(snapshot);
    String marginRatio = session().marginRatioText(presenter);
    float scaleProgress =
        risk == null || !risk.marginRatioPpm().isPresent()
            ? 0f
            : (float) Math.max(0d, Math.min(1d, risk.marginRatioPpm().getAsLong() / 2_000_000d));
    String availableMargin =
        risk == null ? "-" : session().money(risk.availableMargin().minorUnits());
    String riskBuffer = risk == null ? "-" : session().money(risk.riskBuffer().minorUnits());
    UiSemanticToneV1 riskStatusTone = uiRiskTone(context);
    UiSemanticToneV1 riskBufferTone =
        risk != null && risk.riskBuffer().isPositive()
            ? UiSemanticToneV1.POSITIVE
            : UiSemanticToneV1.CRITICAL;
    String liquidationThreshold =
        risk == null
            ? "-"
            : session().label("sxb.ui.risk.liquidation_short", "Liq")
                + " "
                + ratePercentText(risk.policy().liquidationMarginRate().ppm());
    String maintenanceThreshold =
        risk == null
            ? "-"
            : session().label("sxb.ui.risk.maintenance_short", "Maint")
                + " "
                + ratePercentText(risk.policy().maintenanceMarginRate().ppm());
    String warningThreshold =
        risk == null
            ? "-"
            : session().label("sxb.ui.risk.warning_short", "Warn")
                + " "
                + ratePercentText(risk.policy().warningMarginRate().ppm());
    // 风险刻度固定展开 0%..200% 保证金率；三个政策阈值先换算成同一归一化坐标，
    // 视图据此同时放置刻度线与图例，避免界面写死 23%/30%/35% 而政策改变后错位。
    float liquidationProgress =
        risk == null ? 0f : riskScaleProgress(risk.policy().liquidationMarginRate().ppm());
    float maintenanceProgress =
        risk == null ? 0f : riskScaleProgress(risk.policy().maintenanceMarginRate().ppm());
    float warningProgress =
        risk == null ? 0f : riskScaleProgress(risk.policy().warningMarginRate().ppm());
    long maxBuyUnits = Math.max(0L, presenter.ticketMarginPreviewBoundedMaxBuyUnits);
    AccountDashboardContentV1.RiskV1 riskContent =
        new AccountDashboardContentV1.RiskV1(
            session().label("sxb.ui.risk.status", "Risk status"),
            riskState,
            riskStatusTone,
            session().label("sxb.ui.runtime.margin_ratio", "Margin ratio"),
            marginRatio,
            session().label("sxb.ui.risk.scale", "Risk scale"),
            liquidationThreshold,
            maintenanceThreshold,
            warningThreshold,
            liquidationProgress,
            maintenanceProgress,
            warningProgress,
            scaleProgress,
            "200%",
            session().label("sxb.ui.risk.max_buy", "Max buy"),
            session().sharesText(maxBuyUnits),
            session().label("sxb.ui.risk.risk_buffer", "Risk buffer"),
            riskBuffer,
            riskBufferTone);

    List<AccountDashboardContentV1.PositionRowV1> allPositionRows =
        accountDashboardPositionRows(pnlSummary, presenter, snapshot, viewportHeight);
    AccountPositionFilterV1 filter = session().accountPositionFilter;
    List<AccountDashboardContentV1.PositionRowV1> filteredPositionRows =
        new ArrayList<AccountDashboardContentV1.PositionRowV1>();
    for (AccountDashboardContentV1.PositionRowV1 row : allPositionRows) {
      String id = row.rowId();
      boolean isLong = positionSignedUnits(snapshot, presenter, id) > 0L;
      if (filter == AccountPositionFilterV1.ALL
          || (filter == AccountPositionFilterV1.LONG && isLong)
          || (filter == AccountPositionFilterV1.SHORT && !isLong)) {
        filteredPositionRows.add(row);
      }
    }
    String selectedPositionId = session().selectedAccountPositionRowId;
    if (selectedPositionId == null || selectedPositionId.isEmpty()) {
      selectedPositionId =
          filteredPositionRows.isEmpty() ? "" : filteredPositionRows.get(0).rowId();
    }
    List<String> positionHeaders =
        Arrays.asList(
            session().label("sxb.ui.account.company", "Company"),
            session().label("sxb.ui.positions.side", "Side"),
            session().label("sxb.ui.orders.quantity", "Qty"),
            session().label("sxb.ui.position.entry", "Avg"),
            session().label("sxb.ui.workstation.last", "Last"),
            session().label("sxb.ui.runtime.position_value", "Value"),
            session().label("sxb.ui.position.pnl", "P&L"),
            session().label("sxb.ui.account.weight", "Weight"));
    List<AccountPositionFilterV1> filters = AccountPositionFilterV1.tabSet().tabs();
    List<String> filterLabels = AccountPositionFilterV1.tabSet().labels(session()::label);
    int selectedFilter = AccountPositionFilterV1.tabSet().selectedIndex(filter);
    AccountDashboardContentV1.PositionsV1 positionContent =
        new AccountDashboardContentV1.PositionsV1(
            session().label("sxb.ui.account.positions", "Positions"),
            allPositionRows.size()
                + " "
                + session().label("sxb.ui.account.position_count_unit", "items"),
            positionHeaders,
            filterLabels,
            selectedFilter,
            index ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_ACCOUNT_POSITION_FILTER_PREFIX
                        + filters.get(index).id()),
            filteredPositionRows,
            selectedPositionId,
            filteredPositionRows.size() + " / " + allPositionRows.size(),
            session().label("sxb.ui.account.positions.view_all", "View all →"),
            () ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_ACCOUNT_POSITION_FILTER_PREFIX
                        + AccountPositionFilterV1.ALL.id()));

    long availableCashPart = Math.max(0L, cashFree);
    long frozenPart = Math.max(0L, cash - cashFree);
    long positionPart = Math.max(0L, snapshot.positionValueMinorUnits());
    if (netAssetsMinor > 0L) {
      long unexplained = netAssetsMinor - availableCashPart - frozenPart - positionPart;
      if (unexplained > 0L) {
        frozenPart += unexplained;
      }
    }
    double allocationBase =
        (double) availableCashPart + (double) frozenPart + (double) positionPart;
    float cashShare =
        allocationBase <= 0d ? 0f : (float) Math.min(1d, availableCashPart / allocationBase);
    float reservedShare =
        allocationBase <= 0d ? 0f : (float) Math.min(1d, frozenPart / allocationBase);
    float positionShare =
        allocationBase <= 0d ? 0f : (float) Math.min(1d, positionPart / allocationBase);
    UiTheme.Colors colors = UiTheme.defaults().colors();
    List<AccountDashboardContentV1.AllocationSliceV1> allocationRows =
        Arrays.asList(
            new AccountDashboardContentV1.AllocationSliceV1(
                session().label("sxb.ui.account.allocation.cash", "Available cash"),
                session().money(availableCashPart),
                cashShare,
                colors.focus()),
            new AccountDashboardContentV1.AllocationSliceV1(
                session().label("sxb.ui.account.allocation.frozen", "Frozen / payable"),
                session().money(frozenPart),
                reservedShare,
                colors.categorySecondary()),
            new AccountDashboardContentV1.AllocationSliceV1(
                session().label("sxb.ui.account.positions", "Positions"),
                session().money(positionPart),
                positionShare,
                colors.categoryTertiary()));
    String compactNetAssets = stripCurrencySuffix(netAssets);
    AccountDashboardContentV1.AllocationV1 allocationContent =
        new AccountDashboardContentV1.AllocationV1(
            session().label("sxb.ui.account.asset_mix", "Asset mix"),
            compactNetAssets,
            compactNetAssets,
            session().label("sxb.ui.account.net_assets", "Net assets"),
            allocationRows);

    List<AccountDashboardContentV1.MarginRowV1> marginRows;
    if (risk == null) {
      marginRows =
          Collections.singletonList(
              new AccountDashboardContentV1.MarginRowV1(
                  session().label("sxb.ui.risk.unavailable", "Risk projection unavailable"),
                  "-",
                  0f,
                  UiSemanticToneV1.WARNING));
    } else {
      marginRows =
          Arrays.asList(
              new AccountDashboardContentV1.MarginRowV1(
                  session().label("sxb.ui.risk.initial_margin_short", "Initial"),
                  session().money(risk.initialMargin().minorUnits()),
                  normalizedRiskRatio(risk.initialMargin().minorUnits(), equity),
                  UiSemanticToneV1.ACCENT),
              new AccountDashboardContentV1.MarginRowV1(
                  session().label("sxb.ui.risk.maintenance_margin_short", "Maintenance"),
                  session().money(risk.maintenanceMargin().minorUnits()),
                  normalizedRiskRatio(risk.maintenanceMargin().minorUnits(), equity),
                  UiSemanticToneV1.POSITIVE),
              new AccountDashboardContentV1.MarginRowV1(
                  session().label("sxb.ui.runtime.cash_free", "Available"),
                  availableMargin,
                  normalizedRiskRatio(risk.availableMargin().minorUnits(), equity),
                  risk.availableMargin().isPositive()
                      ? UiSemanticToneV1.INFO
                      : UiSemanticToneV1.CRITICAL),
              new AccountDashboardContentV1.MarginRowV1(
                  session().label("sxb.ui.risk.risk_buffer", "Risk buffer"),
                  riskBuffer,
                  normalizedRiskRatio(risk.riskBuffer().minorUnits(), equity),
                  risk.riskBuffer().isPositive()
                      ? UiSemanticToneV1.INFO
                      : UiSemanticToneV1.CRITICAL));
    }
    AccountDashboardContentV1.MarginV1 marginContent =
        new AccountDashboardContentV1.MarginV1(
            session().label("sxb.ui.account.margin", "Margin"),
            session().label("sxb.ui.runtime.cash_free", "Available"),
            availableMargin,
            marginRows);

    long longExposure = risk == null ? 0L : Math.max(0L, risk.longRiskValue().minorUnits());
    long shortExposure = risk == null ? 0L : Math.max(0L, risk.shortRiskValue().minorUnits());
    double exposureTotal = (double) longExposure + (double) shortExposure;
    float longShare = exposureTotal <= 0d ? 0f : (float) Math.min(1d, longExposure / exposureTotal);
    float shortShare =
        exposureTotal <= 0d ? 0f : (float) Math.min(1d, shortExposure / exposureTotal);
    List<AccountDashboardContentV1.ProgressSegmentV1> exposureSegments =
        exposureTotal <= 0d
            ? Collections.<AccountDashboardContentV1.ProgressSegmentV1>emptyList()
            : Arrays.asList(
                new AccountDashboardContentV1.ProgressSegmentV1(
                    longShare, UiSemanticToneV1.POSITIVE),
                new AccountDashboardContentV1.ProgressSegmentV1(
                    shortShare, UiSemanticToneV1.NEGATIVE));
    boolean netLong = longExposure >= shortExposure;
    String exposureSide =
        netLong
            ? session().label("sxb.ui.position.long_short", "Long")
            : session().label("sxb.ui.position.short_short", "Short");
    int exposurePercent = Math.round((netLong ? longShare : shortShare) * 100f);
    String cashAvailabilityNote =
        Math.round(cashAvailability * 100f)
            + "% "
            + session().label("sxb.ui.runtime.cash_free", "Available");
    List<AccountDashboardContentV1.ProgressSegmentV1> cashSegments =
        cashAvailability <= 0f
            ? Collections.<AccountDashboardContentV1.ProgressSegmentV1>emptyList()
            : Collections.singletonList(
                new AccountDashboardContentV1.ProgressSegmentV1(
                    cashAvailability, UiSemanticToneV1.ACCENT));
    // 趋势范围（如“近两年”）只是时间窗口元数据，不代表资产上涨；不能用 POSITIVE 绿色，
    // 否则下跌曲线配上绿色标题会自相矛盾。方向只由真实序列绘制进折线与箭头。
    UiSemanticToneV1 assetTrendCaptionTone =
        assetCurve.length < MetricStripViewV1.MIN_RENDERABLE_SPARKLINE_POINTS
            ? UiSemanticToneV1.MUTED
            : UiSemanticToneV1.INFO;
    return new AccountDashboardContentV1(
        Arrays.asList(
            new AccountDashboardContentV1.MetricV1(
                session().label("sxb.ui.account.net_assets", "Net assets"),
                netAssets,
                assetCurve.length < MetricStripViewV1.MIN_RENDERABLE_SPARKLINE_POINTS
                    ? ""
                    : accountTrendRangeLabel(assetCurve.length),
                UiSemanticToneV1.TEXT,
                assetTrendCaptionTone,
                assetCurve.length < MetricStripViewV1.MIN_RENDERABLE_SPARKLINE_POINTS
                    ? AccountDashboardContentV1.MetricVisualV1.NONE
                    : AccountDashboardContentV1.MetricVisualV1.SPARKLINE,
                Collections.<AccountDashboardContentV1.ProgressSegmentV1>emptyList(),
                "",
                assetCurve),
            new AccountDashboardContentV1.MetricV1(
                session().label("sxb.ui.runtime.cash_balance", "Cash balance"),
                session().money(cash),
                session().label("sxb.ui.runtime.cash_free", "Available")
                    + " "
                    + session().money(cashFree),
                UiSemanticToneV1.TEXT,
                UiSemanticToneV1.MUTED,
                cashSegments.isEmpty()
                    ? AccountDashboardContentV1.MetricVisualV1.NONE
                    : AccountDashboardContentV1.MetricVisualV1.SEGMENTS,
                cashSegments,
                cashAvailabilityNote,
                new float[0]),
            new AccountDashboardContentV1.MetricV1(
                session().label("sxb.ui.runtime.position_value", "Position value"),
                session().money(snapshot.positionValueMinorUnits()),
                session().label("sxb.ui.account.net_exposure", "Net exposure")
                    + " "
                    + (risk == null ? "-" : session().signedMoney(risk.netExposure().minorUnits())),
                UiSemanticToneV1.TEXT,
                UiSemanticToneV1.MUTED,
                exposureSegments.isEmpty()
                    ? AccountDashboardContentV1.MetricVisualV1.NONE
                    : AccountDashboardContentV1.MetricVisualV1.SEGMENTS,
                exposureSegments,
                exposureSide + " " + exposurePercent + "%",
                new float[0]),
            new AccountDashboardContentV1.MetricV1(
                session().label("sxb.ui.account.today_pl", "Today's P&L"),
                session().signedMoney(todayNet),
                todayReturn + " " + session().label("sxb.ui.account.today", "Today"),
                todayTone,
                todayTone,
                AccountDashboardContentV1.MetricVisualV1.NONE,
                Collections.<AccountDashboardContentV1.ProgressSegmentV1>emptyList(),
                "",
                todayCurve)),
        riskContent,
        positionContent,
        allocationContent,
        marginContent,
        accountDashboardActivityContent(snapshot, viewportHeight));
  }

  /**
   * 把最近最多 720 个游戏日已提交的逐日账户净额增量投影为滚动累计曲线。
   *
   * <p>窗口包含当前日与之前 719 个自然日，严格排除未来日期和窗口外旧数据。防复发：不能从 窗口起点就一直填零；账户只有 30 天历史时会把前 60 天伪造成平线，却仍声称展示完整窗口。
   * 当前从窗口内最早一条真实观察记录开始，保留其后的无事件日期为水平延伸，直到当前日； 若窗口内完全没有观察记录则返回空数组，不能把“没有历史”画成趋势。数组使用原始 float，
   * 避免每帧重建时创建数百个装箱对象。
   */
  static float[] accountTrailingAssetCurve(
      List<AccountDailyHistoryEntryV1> history, long currentGameDay) {
    if (history == null || currentGameDay < 0L) {
      return new float[0];
    }
    long windowStart = Math.max(0L, currentGameDay - (long) (SPARKLINE_LOOKBACK_DAYS - 1));
    double[] netByOffset = new double[SPARKLINE_LOOKBACK_DAYS];
    int firstObservedOffset = SPARKLINE_LOOKBACK_DAYS;
    for (AccountDailyHistoryEntryV1 entry : history) {
      if (entry == null || entry.gameDay() < windowStart || entry.gameDay() > currentGameDay) {
        continue;
      }
      int offset = (int) (entry.gameDay() - windowStart);
      netByOffset[offset] += entry.netPnlMinorDelta() / 10_000d;
      firstObservedOffset = Math.min(firstObservedOffset, offset);
    }
    // 只有一条观察记录时长度为 1，既无法表示时间变化，也会违反共享趋势输入要求。
    // 与公司走势相同，在生产者边界直接返回空数组；至少两条真实观察日才构造曲线。
    if (firstObservedOffset >= SPARKLINE_LOOKBACK_DAYS - 1) {
      return new float[0];
    }
    float[] curve = new float[SPARKLINE_LOOKBACK_DAYS - firstObservedOffset];
    double cumulative = 0d;
    for (int offset = firstObservedOffset; offset < SPARKLINE_LOOKBACK_DAYS; offset++) {
      // 没有账本事件的日期保持累计值不变，仍占一个自然日横轴位置；这使曲线刻画完整的
      // 已观察时间长度，而不是只在偶发成交日之间跳跃；最早观察日之前则完全省略。
      cumulative += netByOffset[offset];
      curve[offset - firstObservedOffset] = (float) cumulative;
    }
    return curve;
  }

  /** 返回账户趋势标题：满两年显示 2Y，较短真实历史显示实际观察天数，不把缺史伪装成固定窗口。 */
  private String accountTrendRangeLabel(int observedDays) {
    if (observedDays >= SPARKLINE_LOOKBACK_DAYS) {
      return session().label("sxb.ui.account.trend_2y", "2Y");
    }
    return String.format(
        Locale.ROOT,
        session().label("sxb.ui.account.trend_days", "%dD"),
        Math.max(1, observedDays));
  }

  /**
   * 把当前未实现盈亏投影转换为账户页可点击的持仓行。
   *
   * <p>市值为空或估值不完整的行继续显示占位符，不把未实现收益当成现金；占比以全部持仓的 绝对市值之和为分母，筛选只过滤呈现集合，不改变快照顺序或真实仓位。
   */
  List<AccountDashboardContentV1.PositionRowV1> accountDashboardPositionRows(
      AccountUnrealizedPnlReadViewV1 summary,
      SessionPresenterProjectionV1 presenter,
      CommittedSnapshotV1 snapshot,
      int viewportHeight) {
    double totalAbsoluteValue = 0d;
    for (AccountUnrealizedPnlReadViewV1.PositionV1 position : summary.positions()) {
      if (position.marketValueMinorUnits().isPresent()) {
        totalAbsoluteValue += Math.abs((double) position.marketValueMinorUnits().getAsLong());
      }
    }
    List<AccountDashboardContentV1.PositionRowV1> rows =
        new ArrayList<AccountDashboardContentV1.PositionRowV1>();
    for (AccountUnrealizedPnlReadViewV1.PositionV1 position : summary.positions()) {
      long signedUnits = position.signedUnits().orElse(0L);
      if (signedUnits == 0L) {
        continue;
      }
      boolean valued = position.isComplete();
      long pnl = position.unrealizedPnlMinorUnits().orElse(0L);
      long absoluteValue =
          position.marketValueMinorUnits().isPresent()
              ? Math.abs(position.marketValueMinorUnits().getAsLong())
              : 0L;
      float share =
          totalAbsoluteValue <= 0d
              ? 0f
              : (float) Math.max(0d, Math.min(1d, absoluteValue / totalAbsoluteValue));
      PositionAggregateV1 aggregate =
          presenter == null ? null : presenter.positionAggregatesById.get(position.instrumentId());
      String averageCost = aggregate == null ? "-" : aggregate.averageCostText;
      String companyName = session().instrumentDisplayName(position.instrumentId());
      String lastPrice =
          position.lastMarkRaw().isPresent()
              ? TradingTerminalSessionController.priceText(
                  Price.ofRaw(position.lastMarkRaw().getAsLong()))
              : "-";
      String marketValue =
          position.marketValueMinorUnits().isPresent() ? session().money(absoluteValue) : "-";
      String pnlText = valued ? session().signedMoney(pnl) : "-";
      UiSemanticToneV1 directionTone =
          signedUnits > 0L ? UiSemanticToneV1.POSITIVE : UiSemanticToneV1.NEGATIVE;
      UiSemanticToneV1 pnlTone = !valued ? UiSemanticToneV1.MUTED : toneForSignedMinorDelta(pnl);
      final String instrumentId = position.instrumentId();
      rows.add(
          new AccountDashboardContentV1.PositionRowV1(
              instrumentId,
              companyName,
              signedUnits > 0L
                  ? session().label("sxb.ui.position.long_short", "Long")
                  : session().label("sxb.ui.position.short_short", "Short"),
              directionTone,
              Long.toString(signedUnits),
              averageCost,
              lastPrice,
              marketValue,
              pnlText,
              pnlTone,
              String.format(Locale.ROOT, "%.1f%%", share * 100f),
              share,
              session().companyNameColor(instrumentId),
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_ACCOUNT_POSITION_SELECT_PREFIX
                          + instrumentId)));
    }
    return rows;
  }

  long positionSignedUnits(
      CommittedSnapshotV1 snapshot, SessionPresenterProjectionV1 presenter, String instrumentId) {
    AccountUnrealizedPnlReadViewV1 summary = accountUnrealizedPnlSummary(snapshot);
    for (AccountUnrealizedPnlReadViewV1.PositionV1 position : summary.positions()) {
      if (instrumentId.equals(position.instrumentId())) {
        return position.signedUnits().orElse(0L);
      }
    }
    return 0L;
  }

  static UiSemanticToneV1 toneForSignedMinorDelta(long delta) {
    if (delta > 0L) {
      return UiSemanticToneV1.POSITIVE;
    }
    if (delta < 0L) {
      return UiSemanticToneV1.NEGATIVE;
    }
    return UiSemanticToneV1.TEXT;
  }

  String accountReturnPercentText(long deltaMinorUnits, long basisMinorUnits) {
    if (basisMinorUnits <= 0L) {
      return "-";
    }
    return String.format(Locale.ROOT, "%+.2f%%", deltaMinorUnits / (double) basisMinorUnits * 100d);
  }

  static String ratePercentText(long ppm) {
    return BigDecimal.valueOf(ppm, 4).stripTrailingZeros().toPlainString() + "%";
  }

  /**
   * 把保证金政策阈值换算到风险刻度条的 0..1 位置。
   *
   * <p>刻度右端固定代表 200% 保证金率，因为 0%..200% 是交易界面统一讨论强平、维持与预警
   * 区间所需的完整跨度。输入缺失或越界时夹紧到刻度内，绘制不会产生负宽度或越过卡片边界的命中。
   */
  static float riskScaleProgress(long marginRatePpm) {
    return (float) Math.max(0d, Math.min(1d, marginRatePpm / 2_000_000d));
  }

  static String stripCurrencySuffix(String value) {
    if (value == null) {
      return "-";
    }
    String checked = value.trim();
    if (checked.endsWith(" cr")) {
      return checked.substring(0, checked.length() - 3);
    }
    return checked;
  }

  UiSemanticToneV1 uiRiskTone(SessionWorkstationContextV1 context) {
    return uiTone(readOnlyRiskTone(context));
  }

  static UiSemanticToneV1 uiTone(ReadOnlyDataContentV1.ToneV1 tone) {
    switch (tone) {
      case POSITIVE:
        return UiSemanticToneV1.POSITIVE;
      case NEGATIVE:
        return UiSemanticToneV1.NEGATIVE;
        // 成功/危急是与涨跌方向无关的状态语义。中文涨跌配色会交换 positive/negative，
        // 这里若继续折叠到 POSITIVE/NEGATIVE，正常上市或可交易状态会在中文界面变成“跌色”。
      case SUCCESS:
        return UiSemanticToneV1.SUCCESS;
      case CRITICAL:
        return UiSemanticToneV1.CRITICAL;
      case WARNING:
        return UiSemanticToneV1.WARNING;
      case FOCUS:
        return UiSemanticToneV1.ACCENT;
      case INFO:
        return UiSemanticToneV1.INFO;
      case MUTED:
        return UiSemanticToneV1.MUTED;
      case TEXT:
      default:
        return UiSemanticToneV1.TEXT;
    }
  }

  /** 构造底部三页签账户动态；日历已独立为全屏页，不再占用活动页签。 */
  AccountDashboardContentV1.ActivityV1 accountDashboardActivityContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    AccountActivityModeV1 mode = session().accountActivityMode;
    if (mode == null || mode == AccountActivityModeV1.CALENDAR) {
      mode = AccountActivityModeV1.LEDGER;
    }
    List<AccountDashboardContentV1.ActivityTabV1> tabs =
        Arrays.asList(
            activityTab(
                "sxb.ui.account.activity.ledger",
                "Ledger",
                AccountDashboardContentV1.ActivityKindV1.LEDGER,
                mode == AccountActivityModeV1.LEDGER),
            activityTab(
                "sxb.ui.account.activity.fills",
                "Fills",
                AccountDashboardContentV1.ActivityKindV1.FILLS,
                mode == AccountActivityModeV1.FILLS),
            activityTab(
                "sxb.ui.account.activity.risk",
                "Risk events",
                AccountDashboardContentV1.ActivityKindV1.RISK,
                mode == AccountActivityModeV1.RISK));
    AccountDashboardContentV1.ActivityKindV1 selectedKind =
        mode == AccountActivityModeV1.FILLS
            ? AccountDashboardContentV1.ActivityKindV1.FILLS
            : mode == AccountActivityModeV1.RISK
                ? AccountDashboardContentV1.ActivityKindV1.RISK
                : AccountDashboardContentV1.ActivityKindV1.LEDGER;
    List<AccountDashboardContentV1.LedgerRowV1> ledgerRows =
        selectedKind == AccountDashboardContentV1.ActivityKindV1.LEDGER
            ? accountDashboardLedgerRows(snapshot)
            : Collections.<AccountDashboardContentV1.LedgerRowV1>emptyList();
    List<AccountDashboardContentV1.FillRowV1> fillRows =
        selectedKind == AccountDashboardContentV1.ActivityKindV1.FILLS
            ? accountDashboardFillRows(snapshot)
            : Collections.<AccountDashboardContentV1.FillRowV1>emptyList();
    List<AccountDashboardContentV1.RiskEventRowV1> riskRows =
        selectedKind == AccountDashboardContentV1.ActivityKindV1.RISK
            ? accountDashboardRiskRows(snapshot)
            : Collections.<AccountDashboardContentV1.RiskEventRowV1>emptyList();
    String countCaption =
        selectedKind == AccountDashboardContentV1.ActivityKindV1.FILLS
            ? String.format(
                Locale.ROOT,
                session().label("sxb.ui.account.fill_count", "%d fills"),
                fillRows.size())
            : "";
    return new AccountDashboardContentV1.ActivityV1(
        session().label("sxb.ui.account.activity", "Account activity"),
        tabs,
        selectedKind,
        ledgerRows,
        fillRows,
        riskRows,
        Arrays.asList(
            session().label("sxb.ui.orders.time", "Time"),
            session().label("sxb.ui.orders.type", "Type"),
            session().label("sxb.ui.orders.description", "Description"),
            session().label("sxb.ui.account.ledger.cash", "Cash impact"),
            session().label("sxb.ui.orders.status", "Status")),
        Arrays.asList(
            session().label("sxb.ui.orders.time", "Time"),
            session().label("sxb.ui.positions.side", "Side"),
            session().label("sxb.ui.account.company", "Company"),
            session().label("sxb.ui.orders.quantity", "Qty"),
            session().label("sxb.ui.orders.price", "Price"),
            session().label("sxb.ui.orders.realized", "Realized P&L")),
        session().label("sxb.ui.account.activity.ledger", "Ledger"),
        session().label("sxb.ui.account.activity.fills", "Fills"),
        session().label("sxb.ui.account.activity.risk", "Risk events"),
        countCaption,
        session().label("sxb.ui.account.activity.empty", "No recent activity."),
        accountActivityLimitLabel(selectedKind));
  }

  /**
   * 返回当前动态页签的静态保留上限说明。
   *
   * <p>上限按页签独立：账本 200 条、成交 100 条、风险事件 100 条。这里只格式化玩家提示， 不注册按钮动作；真正的裁剪由各 row builder 在构造行对象前完成，三者共享
   * ActivityV1 常量。
   */
  private String accountActivityLimitLabel(AccountDashboardContentV1.ActivityKindV1 kind) {
    int limit;
    switch (kind) {
      case FILLS:
        limit = AccountDashboardContentV1.ActivityV1.FILL_LIMIT;
        break;
      case RISK:
        limit = AccountDashboardContentV1.ActivityV1.RISK_LIMIT;
        break;
      case LEDGER:
      default:
        limit = AccountDashboardContentV1.ActivityV1.LEDGER_LIMIT;
        break;
    }
    return String.format(
        Locale.ROOT, session().label("sxb.ui.account.activity.limit", "Latest %d"), limit);
  }

  AccountDashboardContentV1.ActivityTabV1 activityTab(
      String key,
      String fallback,
      AccountDashboardContentV1.ActivityKindV1 kind,
      boolean selected) {
    String label = session().label(key, fallback);
    return new AccountDashboardContentV1.ActivityTabV1(
        label,
        kind,
        selected,
        () ->
            buttonPressed(
                TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREFIX
                    + activityKindId(kind)));
  }

  static String activityKindId(AccountDashboardContentV1.ActivityKindV1 kind) {
    switch (kind) {
      case FILLS:
        return AccountActivityModeV1.FILLS.id();
      case RISK:
        return AccountActivityModeV1.RISK.id();
      case LEDGER:
      default:
        return AccountActivityModeV1.LEDGER.id();
    }
  }

  List<AccountDashboardContentV1.LedgerRowV1> accountDashboardLedgerRows(
      CommittedSnapshotV1 snapshot) {
    List<AccountLedgerEventV1> events =
        activityFeedWindow(
            snapshot.account().recentLedgerEvents(),
            AccountDashboardContentV1.ActivityV1.LEDGER_LIMIT);
    List<AccountDashboardContentV1.LedgerRowV1> rows = new ArrayList<>(events.size());
    for (AccountLedgerEventV1 event : events) {
      long cashDelta =
          event.cashFreeMinorDelta() != 0L ? event.cashFreeMinorDelta() : event.cashMinorDelta();
      rows.add(
          new AccountDashboardContentV1.LedgerRowV1(
              accountActivityTime(event.gameDay(), event.transactionTick()),
              ledgerShortType(event.kind()),
              ledgerTypeTone(event.kind()),
              ledgerShortDescription(event),
              session().signedMoney(cashDelta),
              toneForSignedMinorDelta(cashDelta),
              ledgerStatusText(event.kind(), cashDelta)));
    }
    return rows;
  }

  List<AccountDashboardContentV1.FillRowV1> accountDashboardFillRows(CommittedSnapshotV1 snapshot) {
    // recentFills() 从 Rust fills_view 到严格类型映射器都按“最新在前、同日 fillId 倒序”
    // 校验并冻结；这里不得再次 reverse，否则动态流会从最新变成最旧。窗口只复制前 100 条引用，
    // 行对象也只构造这 100 条，不为被裁掉的旧成交创建字符串、颜色或子节点。
    List<CashTradingAccountReadViewV1.FillV1> fills =
        activityFeedWindow(
            snapshot.account().recentFills(), AccountDashboardContentV1.ActivityV1.FILL_LIMIT);
    List<AccountDashboardContentV1.FillRowV1> rows = new ArrayList<>(fills.size());
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      OptionalLong realized = fill.realizedPnlMinorUnits();
      long realizedValue = realized.isPresent() ? realized.getAsLong() : 0L;
      rows.add(
          new AccountDashboardContentV1.FillRowV1(
              accountActivityTime(fill.gameDay(), fill.transactionTick()),
              session().sideText(fill.side()),
              fill.side() == OrderSide.BUY ? UiSemanticToneV1.POSITIVE : UiSemanticToneV1.NEGATIVE,
              session().instrumentDisplayName(fill.instrumentId()),
              Long.toString(fill.quantity().units()),
              TradingTerminalSessionController.priceText(fill.fillPrice()),
              realized.isPresent() ? session().signedMoney(realizedValue) : "-",
              !realized.isPresent()
                  ? UiSemanticToneV1.TEXT
                  : toneForSignedMinorDelta(realizedValue)));
    }
    return rows;
  }

  List<AccountDashboardContentV1.RiskEventRowV1> accountDashboardRiskRows(
      CommittedSnapshotV1 snapshot) {
    RiskEventTimelineViewV1 timeline = session().riskTimeline(snapshot);
    // ABI77 返回按 tick/sequence 倒序的事件；共享风险时间线仍保留全量给诊断与其他页面，
    // 账户动态只在视图窗口处截取最新 100 条，不得反向修改共享 timeline 的数据语义。
    List<RiskEventTimelineViewV1.EventV1> events =
        activityFeedWindow(timeline.events(), AccountDashboardContentV1.ActivityV1.RISK_LIMIT);
    List<AccountDashboardContentV1.RiskEventRowV1> rows = new ArrayList<>(events.size());
    for (RiskEventTimelineViewV1.EventV1 event : events) {
      String description =
          event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET && !event.detail().isEmpty()
              ? session().instrumentDisplayName(event.detail())
                  + " · "
                  + session().riskEventKindText(event.kind())
              : session().riskEventKindText(event.kind()) + " · " + event.detail();
      rows.add(
          new AccountDashboardContentV1.RiskEventRowV1(
              "T" + String.format(Locale.ROOT, "%02d", event.tick()),
              session().riskEventSeverityText(event.severity()),
              riskSeverityTone(event.severity()),
              description,
              session().riskEventKindText(event.kind())));
    }
    return rows;
  }

  /**
   * 截取已按最新在前排列的活动源，并在复制边界拒绝非法上限或空元素。
   *
   * <p>防复发：调用方不得先把完整历史复制再 reverse，更不能在循环里 skip 到末尾才截断； 该窗口最多复制 {@code maximumRows}
   * 个引用，确保后续展示对象只为真正保留的新条目构造。 返回值是不可修改的，源列表顺序保持不变；裁剪只影响 UI 动态流，不删除持久化账本、成交或风险事实。
   */
  static <T> List<T> activityFeedWindow(List<T> newestFirst, int maximumRows) {
    if (maximumRows <= 0) {
      throw new IllegalArgumentException("activity feed limit must be positive");
    }
    if (newestFirst == null || newestFirst.isEmpty()) {
      return Collections.emptyList();
    }
    int retained = Math.min(newestFirst.size(), maximumRows);
    List<T> window = new ArrayList<>(retained);
    for (int index = 0; index < retained; index++) {
      window.add(Objects.requireNonNull(newestFirst.get(index), "activity feed source"));
    }
    return Collections.unmodifiableList(window);
  }

  static UiSemanticToneV1 riskSeverityTone(RiskEventTimelineViewV1.SeverityV1 severity) {
    switch (severity) {
      case WARNING:
        return UiSemanticToneV1.WARNING;
      case CRITICAL:
        return UiSemanticToneV1.CRITICAL;
      case INFO:
      default:
        return UiSemanticToneV1.ACCENT;
    }
  }

  static String accountEventTime(long gameDay, long tick) {
    return accountShortGameDate(gameDay)
        + "  T"
        + String.format(Locale.ROOT, "%02d", Math.max(0L, tick));
  }

  /**
   * 返回只含月日的游戏历短日期，供已知上下文已经足够明确的紧凑面板使用。
   *
   * <p>周期号长度并不固定，不能按固定索引裁切年份；这里始终以第一个连字符为分界。 负时间仍按适配边界规范化为第 0 天，避免日历展示出现非法负日期。
   */
  static String accountShortGameDate(long gameDay) {
    String date = StarsectorCampaignTime.gameDate(Math.max(0L, gameDay));
    int firstSeparator = date.indexOf('-');
    return firstSeparator >= 0 ? date.substring(firstSeparator + 1) : date;
  }

  /**
   * 把账户动态时间格式化为“完整游戏历日期 + tick”。
   *
   * <p>动态流已改为跨月、跨年的最近 N 条滚动窗口，不能再使用只有月日的紧凑格式，否则 206-12-30 与 207-12-30 会在同一列表中显示成同一天；追加 tick
   * 又能区分同一天内的 多笔成交、费用与风险事件。这里始终保留完整周期信息，由视图列宽负责缩放。
   */
  static String accountActivityTime(long gameDay, long tick) {
    return StarsectorCampaignTime.gameDate(Math.max(0L, gameDay))
        + "  T"
        + String.format(Locale.ROOT, "%02d", Math.max(0L, tick));
  }

  /**
   * 把订单时间线、切片记录和待执行节点统一格式化为完整游戏历日期。
   *
   * <p>订单生命周期可能跨周期，原先仅输出 MM-DD 会在跨年后产生重复标签，并让时间线排序看似回绕。 完整 {@code cycle-MM-dd}
   * 仍能放入现有时间列，故保留方法名以兼容已有调用点，但不再丢弃周期号。
   */
  static String ordersCompactGameDay(long gameDay) {
    return StarsectorCampaignTime.gameDate(Math.max(0L, gameDay));
  }

  String ledgerShortType(LedgerTransactionKind kind) {
    switch (kind) {
      case TRADE_SETTLEMENT:
        return session().label("sxb.ui.account.ledger.type.trade", "Trade");
      case DIVIDEND_ACCRUAL:
      case DIVIDEND_PAYMENT:
        return session().label("sxb.ui.account.ledger.type.dividend", "Dividend");
      case INTEREST_ACCRUAL:
      case FINANCING_FEE_ACCRUAL:
        return session().label("sxb.ui.account.ledger.type.interest", "Interest");
      case BORROW_FEE_ACCRUAL:
        return session().label("sxb.ui.account.ledger.type.borrow", "Borrow");
      default:
        return ledgerEventKindText(kind);
    }
  }

  static UiSemanticToneV1 ledgerTypeTone(LedgerTransactionKind kind) {
    switch (kind) {
      case TRADE_SETTLEMENT:
        return UiSemanticToneV1.ACCENT;
      case DIVIDEND_ACCRUAL:
      case DIVIDEND_PAYMENT:
        return UiSemanticToneV1.POSITIVE;
      case FEE:
      case INTEREST_ACCRUAL:
      case BORROW_FEE_ACCRUAL:
      case FINANCING_FEE_ACCRUAL:
        return UiSemanticToneV1.WARNING;
      default:
        return UiSemanticToneV1.MUTED;
    }
  }

  String ledgerShortDescription(AccountLedgerEventV1 event) {
    String kind = ledgerEventKindText(event.kind());
    if (event.instrumentId() == null || event.instrumentId().trim().isEmpty()) {
      return kind;
    }
    String company = session().instrumentDisplayName(event.instrumentId());
    String quantity =
        event.quantityUnits() == null
            ? ""
            : " "
                + Math.abs(event.quantityUnits().longValue())
                + " "
                + session().label("sxb.ui.account.shares_short", "sh");
    return kind + " · " + company + quantity;
  }

  String ledgerStatusText(LedgerTransactionKind kind, long cashDelta) {
    switch (kind) {
      case TRADE_SETTLEMENT:
        return session().label("sxb.ui.account.status.settled", "Settled");
      case DIVIDEND_ACCRUAL:
      case DIVIDEND_PAYMENT:
        return session().label("sxb.ui.account.status.posted", "Posted");
      case FEE:
      case INTEREST_ACCRUAL:
      case BORROW_FEE_ACCRUAL:
      case FINANCING_FEE_ACCRUAL:
        return session().label("sxb.ui.account.status.charged", "Charged");
      default:
        return cashDelta < 0L
            ? session().label("sxb.ui.account.status.debited", "Debited")
            : session().label("sxb.ui.account.status.recorded", "Recorded");
    }
  }

  /**
   * 构造独立全屏交易日历内容。
   *
   * <p>日期窗口严格使用 Starsector 每年 12 月、每月 30 日历法；金额/百分比共享同一个已提交 每日净额集合。百分比分母取“期初资产基准”，避免把当日盈亏并入收益基数。
   */
  AccountCalendarContentV1 accountCalendarContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    long today = session().accountCalendarToday();
    normalizeAccountCalendarWindow(today);
    AccountCalendarScopeV1 scope = session().accountCalendarScope;
    boolean yearScope = scope == AccountCalendarScopeV1.YEAR;
    boolean percent = session().accountCalendarMetric == AccountCalendarMetricV1.PERCENT;
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    long netAssetsMinor =
        context != null && context.hasNetAssets ? context.netAssetsMinorUnits : 0L;
    long cycle = Math.max(0L, session().accountCalendarCycle);
    int month = Math.max(1, Math.min(12, session().accountCalendarMonth));
    long selectedDay = session().accountCalendarSelectedDay;
    long monthStart = cycle * 360L + (month - 1L) * 30L;
    if (selectedDay == Long.MIN_VALUE) {
      selectedDay = monthStart;
    }

    AccountCalendarWindowV1 monthWindow =
        AccountCalendarWindowV1.normalize(
            cycle, month, session().accountCalendarSelectedDay, today);
    boolean previousEnabled = yearScope ? cycle > 0L : monthWindow.canShiftPrevious();
    long currentYear = today < 0L ? cycle : today / 360L;
    boolean nextEnabled = yearScope ? cycle < currentYear : monthWindow.canShiftNext(today);
    String periodLabel =
        yearScope
            ? String.format(
                Locale.ROOT,
                session().label("sxb.ui.account.calendar.year_title", "%s Year"),
                cycle)
            : String.format(
                Locale.ROOT,
                session().label("sxb.ui.account.calendar.month_title", "%s-%s"),
                cycle,
                month);
    AccountCalendarContentV1.ToolbarV1 toolbar =
        new AccountCalendarContentV1.ToolbarV1(
            Arrays.asList(
                session().label("sxb.ui.account.calendar.month", "Month"),
                session().label("sxb.ui.account.calendar.year", "Year")),
            yearScope ? 1 : 0,
            index ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_SCOPE_PREFIX
                        + (index == 1 ? "year" : "month")),
            "<",
            previousEnabled,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_PREVIOUS),
            periodLabel,
            ">",
            nextEnabled,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_NEXT),
            Arrays.asList(
                session().label("sxb.ui.account.calendar.amount", "Amount"),
                session().label("sxb.ui.account.calendar.percent", "Percent")),
            percent ? 1 : 0,
            index ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_METRIC_PREFIX
                        + (index == 1 ? "percent" : "amount")),
            session().label("sxb.ui.account.calendar.back", "Back"),
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_CLOSE));
    if (yearScope) {
      return accountCalendarYearContent(
          snapshot, toolbar, percent, cycle, selectedDay, today, netAssetsMinor);
    }
    return accountCalendarMonthContent(
        snapshot, toolbar, percent, cycle, month, monthStart, selectedDay, today, netAssetsMinor);
  }

  AccountCalendarContentV1.MonthV1 accountCalendarMonthContent(
      CommittedSnapshotV1 snapshot,
      AccountCalendarContentV1.ToolbarV1 toolbar,
      boolean percent,
      long cycle,
      int month,
      long monthStart,
      long selectedDay,
      long today,
      long netAssetsMinor) {
    long monthNet = accountPeriodNetMinor(snapshot, monthStart, monthStart + 30L);
    long returnBase = accountReturnBaseMinor(netAssetsMinor, monthNet);
    List<AccountCalendarContentV1.CellV1> cells = new ArrayList<>();
    for (int day = 1; day <= 30; day++) {
      long gameDay = monthStart + day - 1L;
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, gameDay);
      boolean observed = entry != null;
      long net = observed ? entry.netPnlMinorDelta() : 0L;
      String value = !observed ? "" : formatAccountSignedMinor(net, percent, returnBase, false);
      final long activatedDay = gameDay;
      cells.add(
          new AccountCalendarContentV1.CellV1(
              day,
              gameDay == today
                  ? session().label("sxb.ui.account.calendar.today_short", "Now")
                  : String.format(Locale.ROOT, "%02d", day),
              value,
              observed ? toneForSignedMinorDelta(net) : UiSemanticToneV1.MUTED,
              observed,
              gameDay == selectedDay,
              today >= 0L && gameDay <= today,
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_DAY_PREFIX
                          + activatedDay)));
    }
    int firstObservedDay = Integer.MAX_VALUE;
    int lastObservedDay = Integer.MIN_VALUE;
    for (int day = 1; day <= 30; day++) {
      long gameDay = monthStart + day - 1L;
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, gameDay);
      if (entry == null) {
        continue;
      }
      firstObservedDay = Math.min(firstObservedDay, day);
      lastObservedDay = Math.max(lastObservedDay, day);
    }
    List<Float> cumulative = new ArrayList<>();
    int selectedPointIndex = -1;
    String axisStart = "--";
    String axisMiddle = "--";
    String axisEnd = "--";
    if (firstObservedDay <= lastObservedDay) {
      double running = 0d;
      for (int day = firstObservedDay; day <= lastObservedDay; day++) {
        AccountDailyHistoryEntryV1 entry =
            accountDailyHistoryEntry(snapshot, monthStart + day - 1L);
        if (entry != null) {
          running += entry.netPnlMinorDelta() / 10_000d;
        }
        // 只有中间缺口才允许沿用上一累计值占一天位置；首尾按真实首个/最后一个观察日截断，
        // 不能把“没有历史记录”伪装成月初至今一直为零。选中这些缺口日时仍能定位平台期。
        cumulative.add(Float.valueOf((float) running));
        if (monthStart + day - 1L == selectedDay) {
          selectedPointIndex = cumulative.size() - 1;
        }
      }
      axisStart = String.format(Locale.ROOT, "%02d", firstObservedDay);
      axisMiddle =
          String.format(
              Locale.ROOT, "%02d", firstObservedDay + (lastObservedDay - firstObservedDay) / 2);
      axisEnd = String.format(Locale.ROOT, "%02d", lastObservedDay);
    }
    if (cumulative.isEmpty()) {
      cumulative.add(Float.valueOf(0f));
    }
    AccountCalendarContentV1.CumulativeChartV1 chart =
        new AccountCalendarContentV1.CumulativeChartV1(
            session().label("sxb.ui.account.calendar.cumulative", "Monthly cumulative P&L"),
            formatAccountSignedMinor(monthNet, percent, returnBase, false),
            toneForSignedMinorDelta(monthNet),
            cumulative,
            axisStart,
            axisMiddle,
            axisEnd,
            selectedPointIndex);

    long realized = 0L;
    long dividends = 0L;
    long expenses = 0L;
    for (int day = 1; day <= 30; day++) {
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, monthStart + day - 1L);
      if (entry == null) {
        continue;
      }
      realized = Math.addExact(realized, entry.realizedPnlMinorDelta());
      dividends = Math.addExact(dividends, entry.dividendIncomeMinorDelta());
      expenses = Math.addExact(expenses, entry.expenseMinorDelta());
    }
    // 日历史的契约明确说明 realized/dividend/expense 只解释账本事件，不能相加当作净额；
    // 差额归入“浮动估值与其他”残差，避免把未实现价格变动误标成已实现交易利润。
    long valuationAndOther = Math.subtractExact(Math.subtractExact(monthNet, realized), dividends);
    valuationAndOther = Math.subtractExact(valuationAndOther, expenses);
    long[] attributionValues = {realized, dividends, expenses, valuationAndOther};
    double maximumAttribution = 0d;
    for (long value : attributionValues) {
      maximumAttribution = Math.max(maximumAttribution, Math.abs((double) value));
    }
    List<AccountCalendarContentV1.ContributionV1> contributions = new ArrayList<>();
    String[] attributionLabels = {
      session().label("sxb.ui.account.calendar.attribution_trading", "Realized trading"),
      session().label("sxb.ui.account.calendar.dividend_income", "Dividend income"),
      session().label("sxb.ui.account.calendar.fees_borrow", "Fees & borrow"),
      session().label("sxb.ui.account.calendar.attribution_other", "Valuation & other")
    };
    for (int index = 0; index < attributionValues.length; index++) {
      long value = attributionValues[index];
      float signedFraction = maximumAttribution <= 0d ? 0f : (float) (value / maximumAttribution);
      signedFraction = Math.max(-1f, Math.min(1f, signedFraction));
      contributions.add(
          new AccountCalendarContentV1.ContributionV1(
              attributionLabels[index],
              formatAccountSignedMinor(value, percent, returnBase, false),
              signedFraction,
              toneForSignedMinorDelta(value)));
    }
    AccountCalendarContentV1.AttributionV1 attribution =
        new AccountCalendarContentV1.AttributionV1(
            session()
                .productLabel(
                    "sxb.ui.account.calendar.attribution", "What moved the account", "本月资金变化归因"),
            session()
                .productLabel(
                    "sxb.ui.account.calendar.attribution_caption",
                    "Event flows plus mark-to-market residual",
                    "账本事件与浮动估值残差"),
            contributions);
    return new AccountCalendarContentV1.MonthV1(toolbar, percent, cells, chart, attribution);
  }

  AccountCalendarContentV1.YearV1 accountCalendarYearContent(
      CommittedSnapshotV1 snapshot,
      AccountCalendarContentV1.ToolbarV1 toolbar,
      boolean percent,
      long cycle,
      long selectedDay,
      long today,
      long netAssetsMinor) {
    long yearStart = cycle * 360L;
    long yearNet = accountPeriodNetMinor(snapshot, yearStart, yearStart + 360L);
    long returnBase = accountReturnBaseMinor(netAssetsMinor, yearNet);
    int upDays = 0;
    int downDays = 0;
    for (int day = 0; day < 360; day++) {
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, yearStart + day);
      if (entry != null) {
        if (entry.netPnlMinorDelta() > 0L) {
          upDays++;
        } else if (entry.netPnlMinorDelta() < 0L) {
          downDays++;
        }
      }
    }
    int profitableMonths = 0;
    int losingMonths = 0;
    List<AccountCalendarContentV1.YearMonthV1> months = new ArrayList<>();
    for (int month = 1; month <= 12; month++) {
      long monthStart = yearStart + (month - 1L) * 30L;
      long monthNet = accountPeriodNetMinor(snapshot, monthStart, monthStart + 30L);
      long monthBase = accountReturnBaseMinor(netAssetsMinor, monthNet);
      if (monthNet > 0L) {
        profitableMonths++;
      } else if (monthNet < 0L) {
        losingMonths++;
      }
      List<AccountCalendarContentV1.CellV1> days = new ArrayList<>();
      boolean hasData = false;
      for (int day = 1; day <= 30; day++) {
        long gameDay = monthStart + day - 1L;
        AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, gameDay);
        boolean observed = entry != null;
        hasData |= observed;
        long net = observed ? entry.netPnlMinorDelta() : 0L;
        final long activatedDay = gameDay;
        days.add(
            new AccountCalendarContentV1.CellV1(
                day,
                Integer.toString(day),
                observed ? formatAccountSignedMinor(net, percent, monthBase, true) : "",
                observed ? toneForSignedMinorDelta(net) : UiSemanticToneV1.MUTED,
                observed,
                gameDay == selectedDay,
                today >= 0L && gameDay <= today,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_DAY_PREFIX
                            + activatedDay)));
      }
      months.add(
          new AccountCalendarContentV1.YearMonthV1(
              month,
              String.format(
                  Locale.ROOT,
                  session().label("sxb.ui.account.calendar.month_short", "%sM"),
                  month),
              hasData ? formatAccountSignedMinor(monthNet, percent, monthBase, true) : "--",
              hasData ? toneForSignedMinorDelta(monthNet) : UiSemanticToneV1.MUTED,
              selectedDay >= monthStart && selectedDay < monthStart + 30L,
              days));
    }
    int activeMonths = profitableMonths + losingMonths;
    float winRate = activeMonths <= 0 ? 0f : profitableMonths / (float) activeMonths;
    List<AccountCalendarContentV1.YearMetricV1> metrics =
        Arrays.asList(
            new AccountCalendarContentV1.YearMetricV1(
                session().label("sxb.ui.account.calendar.year_pl", "Year P&L"),
                formatAccountSignedMinor(yearNet, percent, returnBase, false),
                toneForSignedMinorDelta(yearNet)),
            new AccountCalendarContentV1.YearMetricV1(
                session().label("sxb.ui.account.calendar.up_days", "Up sessions"),
                Integer.toString(upDays),
                UiSemanticToneV1.POSITIVE),
            new AccountCalendarContentV1.YearMetricV1(
                session().label("sxb.ui.account.calendar.down_days", "Down sessions"),
                Integer.toString(downDays),
                UiSemanticToneV1.NEGATIVE),
            new AccountCalendarContentV1.YearMetricV1(
                session().label("sxb.ui.account.calendar.month_win_rate", "Month win rate"),
                String.format(Locale.ROOT, "%.1f%%", winRate * 100f),
                UiSemanticToneV1.ACCENT));
    return new AccountCalendarContentV1.YearV1(toolbar, percent, metrics, months);
  }

  long accountPeriodNetMinor(CommittedSnapshotV1 snapshot, long startInclusive, long endExclusive) {
    long total = 0L;
    for (AccountDailyHistoryEntryV1 entry : snapshot.account().dailyHistory()) {
      if (entry.gameDay() >= startInclusive && entry.gameDay() < endExclusive) {
        total = Math.addExact(total, entry.netPnlMinorDelta());
      }
    }
    return total;
  }

  static long accountReturnBaseMinor(long currentNetAssetsMinor, long periodDeltaMinor) {
    if (currentNetAssetsMinor <= 0L) {
      return 0L;
    }
    long base;
    try {
      base = Math.subtractExact(currentNetAssetsMinor, periodDeltaMinor);
    } catch (ArithmeticException overflow) {
      base = currentNetAssetsMinor;
    }
    return base > 0L ? base : currentNetAssetsMinor;
  }

  String formatAccountSignedMinor(
      long minorUnits, boolean percent, long baseMinorUnits, boolean yearCell) {
    if (minorUnits == 0L) {
      return percent ? "0%" : "0";
    }
    if (percent) {
      if (baseMinorUnits <= 0L) {
        return "-";
      }
      return String.format(
          Locale.ROOT,
          yearCell ? "%+.1f%%" : "%+.2f%%",
          minorUnits / (double) baseMinorUnits * 100d);
    }
    double credits = minorUnits / 10_000d;
    if (Math.abs(credits) >= 1_000_000d) {
      return String.format(Locale.ROOT, "%+.2fM", credits / 1_000_000d);
    }
    if (Math.abs(credits) >= 1_000d) {
      return String.format(Locale.ROOT, "%+.1fK", credits / 1_000d);
    }
    return String.format(Locale.ROOT, "%+.0f", credits);
  }

  String formatAccountHeadlineMinor(long minorUnits) {
    double credits = minorUnits / 10_000d;
    if (Math.abs(credits) >= 1_000_000d) {
      return String.format(Locale.ROOT, "%+.2fM", credits / 1_000_000d);
    }
    if (Math.abs(credits) >= 1_000d) {
      return String.format(Locale.ROOT, "%+.2fK", credits / 1_000d);
    }
    return String.format(Locale.ROOT, "%+.2f", credits);
  }

  /** 构造全屏日历右侧“选中日期 / 月度摘要 / 当日动态”三卡内容。 */
  AccountCalendarInspectorContentV1 accountCalendarInspectorContent(CommittedSnapshotV1 snapshot) {
    long today = session().accountCalendarToday();
    normalizeAccountCalendarWindow(today);
    long cycle = Math.max(0L, session().accountCalendarCycle);
    int month = Math.max(1, Math.min(12, session().accountCalendarMonth));
    long monthStart = cycle * 360L + (month - 1L) * 30L;
    long monthEnd = monthStart + 30L;
    long selectedDay = session().accountCalendarSelectedDay;
    if (selectedDay == Long.MIN_VALUE || selectedDay < monthStart || selectedDay >= monthEnd) {
      selectedDay = monthStart;
    }
    AccountDailyHistoryEntryV1 selectedEntry = accountDailyHistoryEntry(snapshot, selectedDay);
    long selectedNet = selectedEntry == null ? 0L : selectedEntry.netPnlMinorDelta();
    long monthNet = accountPeriodNetMinor(snapshot, monthStart, monthEnd);
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    long netAssetsMinor =
        context != null && context.hasNetAssets ? context.netAssetsMinorUnits : 0L;
    long returnBase = accountReturnBaseMinor(netAssetsMinor, monthNet);
    boolean percent = session().accountCalendarMetric == AccountCalendarMetricV1.PERCENT;
    UiSemanticToneV1 selectedTone =
        selectedEntry == null ? UiSemanticToneV1.MUTED : toneForSignedMinorDelta(selectedNet);
    String statusLabel =
        selectedEntry == null
            ? session().label("sxb.ui.account.calendar.no_activity_short", "No activity")
            : selectedNet > 0L
                ? session().label("sxb.ui.account.calendar.profit", "Gain")
                : selectedNet < 0L
                    ? session().label("sxb.ui.account.calendar.loss", "Loss")
                    : session().label("sxb.ui.account.calendar.flat", "Flat");
    String amountHeadline = formatAccountHeadlineMinor(selectedNet) + " cr";
    String percentHeadline = formatAccountSignedMinor(selectedNet, true, returnBase, false);
    String headline = percent ? percentHeadline : amountHeadline;
    String subline =
        percent
            ? session().label("sxb.ui.account.calendar.equals", "Equals") + " " + amountHeadline
            : session().label("sxb.ui.account.calendar.daily_return", "Daily return")
                + " "
                + percentHeadline;
    int fillsCount = 0;
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (fill.gameDay() == selectedDay) {
        fillsCount++;
      }
    }
    List<AccountCalendarInspectorContentV1.KeyValueV1> selectedRows =
        Arrays.asList(
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.realized_pl", "Realized P&L"),
                selectedEntry == null
                    ? "-"
                    : session().signedMoney(selectedEntry.realizedPnlMinorDelta()),
                selectedEntry == null
                    ? UiSemanticToneV1.MUTED
                    : toneForSignedMinorDelta(selectedEntry.realizedPnlMinorDelta())),
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.dividend_income", "Dividend income"),
                selectedEntry == null
                    ? "-"
                    : session().signedMoney(selectedEntry.dividendIncomeMinorDelta()),
                selectedEntry == null
                    ? UiSemanticToneV1.MUTED
                    : toneForSignedMinorDelta(selectedEntry.dividendIncomeMinorDelta())),
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.fees_borrow", "Fees & borrow"),
                selectedEntry == null
                    ? "-"
                    : session().signedMoney(selectedEntry.expenseMinorDelta()),
                selectedEntry == null
                    ? UiSemanticToneV1.MUTED
                    : toneForSignedMinorDelta(selectedEntry.expenseMinorDelta())),
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.fills", "Fills"),
                String.format(
                    Locale.ROOT,
                    session().label("sxb.ui.account.fill_count", "%d fills"),
                    fillsCount),
                UiSemanticToneV1.TEXT));
    AccountCalendarInspectorContentV1.SelectedDayV1 selected =
        new AccountCalendarInspectorContentV1.SelectedDayV1(
            session().label("sxb.ui.account.calendar.selected_day", "Selected day"),
            statusLabel,
            selectedTone,
            StarsectorCampaignTime.gameDate(selectedDay)
                + " · "
                + String.format(
                    Locale.ROOT,
                    session().label("sxb.ui.account.calendar.day_number", "Day %d"),
                    selectedDay % 30L + 1L),
            headline,
            selectedTone,
            subline,
            selectedRows);
    int upDays = 0;
    int downDays = 0;
    long bestDay = 0L;
    long worstDay = 0L;
    for (int day = 0; day < 30; day++) {
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshot, monthStart + day);
      if (entry == null) {
        continue;
      }
      long net = entry.netPnlMinorDelta();
      if (net > 0L) {
        upDays++;
      } else if (net < 0L) {
        downDays++;
      }
      bestDay = Math.max(bestDay, net);
      worstDay = Math.min(worstDay, net);
    }
    int activeDays = upDays + downDays;
    float winRate = activeDays <= 0 ? 0f : upDays / (float) activeDays;
    List<AccountCalendarInspectorContentV1.KeyValueV1> summaryRows =
        Arrays.asList(
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.up_days_short", "Up days"),
                upDays + " " + session().label("sxb.ui.account.calendar.days_unit", "days"),
                UiSemanticToneV1.POSITIVE),
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.down_days_short", "Down days"),
                downDays + " " + session().label("sxb.ui.account.calendar.days_unit", "days"),
                UiSemanticToneV1.NEGATIVE),
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.best_day", "Best day"),
                formatAccountHeadlineMinor(bestDay) + " cr",
                toneForSignedMinorDelta(bestDay)),
            new AccountCalendarInspectorContentV1.KeyValueV1(
                session().label("sxb.ui.account.calendar.worst_day", "Worst day"),
                formatAccountHeadlineMinor(worstDay) + " cr",
                toneForSignedMinorDelta(worstDay)));
    AccountCalendarInspectorContentV1.MonthSummaryV1 summary =
        new AccountCalendarInspectorContentV1.MonthSummaryV1(
            session().label("sxb.ui.account.calendar.month_summary", "Month summary"),
            formatAccountSignedMinor(monthNet, percent, returnBase, true),
            toneForSignedMinorDelta(monthNet),
            session().label("sxb.ui.account.calendar.month_win_rate", "Win rate"),
            String.format(Locale.ROOT, "%.1f%%", winRate * 100f),
            winRate,
            summaryRows);
    List<AccountCalendarInspectorContentV1.EventV1> dayEvents = new ArrayList<>();
    List<AccountLedgerEventV1> events = new ArrayList<>(snapshot.account().recentLedgerEvents());
    Collections.reverse(events);
    for (AccountLedgerEventV1 event : events) {
      if (event.gameDay() != selectedDay) {
        continue;
      }
      long cashDelta =
          event.cashFreeMinorDelta() != 0L ? event.cashFreeMinorDelta() : event.cashMinorDelta();
      dayEvents.add(
          new AccountCalendarInspectorContentV1.EventV1(
              accountEventTime(event.gameDay(), event.transactionTick()),
              ledgerShortDescription(event),
              session().signedMoney(cashDelta),
              toneForSignedMinorDelta(cashDelta)));
      if (dayEvents.size() == 4) {
        break;
      }
    }
    if (dayEvents.isEmpty()) {
      dayEvents.add(
          new AccountCalendarInspectorContentV1.EventV1(
              "--",
              session().label("sxb.ui.account.calendar.no_activity_short", "No activity"),
              "-",
              UiSemanticToneV1.TEXT));
    }
    AccountCalendarInspectorContentV1.DayEventsV1 eventsContent =
        new AccountCalendarInspectorContentV1.DayEventsV1(
            session().label("sxb.ui.account.calendar.day_events", "Day activity"),
            dayEvents,
            session().label("sxb.ui.account.calendar.profit", "Gain"),
            session().label("sxb.ui.account.calendar.loss", "Loss"));
    return new AccountCalendarInspectorContentV1(selected, summary, eventsContent);
  }

  /**
   * 构造账户右侧检查器内容：单金额输入资金划转、紧凑月历与真实负债动作。
   *
   * <p>金额输入同时写入存取草稿，使同一输入框对两个动作都生效；“全部”读取当前可提额度， 偿还按钮只在恢复状态正常且确有未清义务时启用。
   */
  AccountInspectorContentV1 accountInspectorContent(CommittedSnapshotV1 current) {
    WalletRecoverySnapshotV1 recovery = session().walletRecoverySnapshot();
    boolean walletAllowed = recovery.normalWalletOperationsAllowed();
    final String depositBeforeEdit = session().walletDepositDraft;
    final String withdrawBeforeEdit = session().walletWithdrawalDraft;
    TradingFormContentV1.TextInputSpecV1 amountInput =
        new TradingFormContentV1.TextInputSpecV1(
            "wallet-amount-input",
            depositBeforeEdit == null ? "" : depositBeforeEdit,
            "0",
            TextInputStateV1.ModeV1.POSITIVE_INTEGER,
            walletAllowed,
            new TradingFormContentV1.TextInputListenerV1() {
              @Override
              public void changed(String value) {
                String checked = value == null ? "" : value;
                session().walletDepositDraft = checked;
                session().walletWithdrawalDraft = checked;
              }

              @Override
              public void submitted(String value) {
                String checked = value == null ? "" : value.trim();
                session().walletDepositDraft = checked;
                session().walletWithdrawalDraft = checked;
              }

              @Override
              public void cancelled() {
                session().walletDepositDraft = depositBeforeEdit;
                session().walletWithdrawalDraft = withdrawBeforeEdit;
                renderLocal();
              }
            },
            StarsectorUiClipboardV1.INSTANCE);
    List<AccountInspectorContentV1.ActionV1> presets =
        Arrays.asList(
            accountInspectorAction(
                "account-wallet-preset-1k",
                "1K",
                walletAllowed,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_ACCOUNT_WALLET_PRESET_PREFIX
                            + "1k")),
            accountInspectorAction(
                "account-wallet-preset-10k",
                "10K",
                walletAllowed,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_ACCOUNT_WALLET_PRESET_PREFIX
                            + "10k")),
            accountInspectorAction(
                "account-wallet-preset-all",
                session().label("sxb.ui.accounts.all", "All"),
                walletAllowed,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_ACCOUNT_WALLET_PRESET_PREFIX
                            + "all")));
    AccountInspectorContentV1.TransferV1 transfer =
        new AccountInspectorContentV1.TransferV1(
            session().label("sxb.ui.ticket.cash_transfer", "Cash transfer"),
            session().label("sxb.ui.wallet.available_to_withdraw_short", "Available"),
            session().money(current.availableToWithdrawMinorUnits()),
            session().label("sxb.ui.unit.credit_short", "cr"),
            amountInput,
            presets,
            accountInspectorAction(
                "wallet-deposit-submit",
                session().label("sxb.ui.wallet.mode.deposit", "Deposit"),
                walletAllowed,
                ReadOnlyDataContentV1.ToneV1.FOCUS,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_INLINE_DEPOSIT)),
            accountInspectorAction(
                "wallet-withdraw-submit",
                session().label("sxb.ui.wallet.mode.withdraw", "Withdraw"),
                walletAllowed,
                ReadOnlyDataContentV1.ToneV1.FOCUS,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_INLINE_WITHDRAW)));

    long today = session().accountCalendarToday();
    // 账户页小日历始终跟随当前游戏月自动翻页，不复用全屏日历的历史浏览窗口；
    // 全屏日历翻到旧月份时不能把右侧小日历一起钉在过去月份。
    AccountCalendarWindowV1 compactWindow =
        AccountCalendarWindowV1.normalize(
            AccountCalendarWindowV1.UNINITIALIZED_DAY,
            1,
            AccountCalendarWindowV1.UNINITIALIZED_DAY,
            today);
    long cycle = compactWindow.cycle();
    int month = compactWindow.month();
    long monthStart = compactWindow.monthStartDay();
    long selectedDay = compactWindow.selectedDay();
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(current);
    long netAssetsMinor =
        context != null && context.hasNetAssets ? context.netAssetsMinorUnits : 0L;
    long monthNet = accountPeriodNetMinor(snapshotOf(current), monthStart, monthStart + 30L);
    long returnBase = accountReturnBaseMinor(netAssetsMinor, monthNet);
    List<ReadOnlyDataContentV1.CalendarDayV1> compactDays = new ArrayList<>();
    for (int day = 1; day <= 30; day++) {
      long gameDay = monthStart + day - 1L;
      AccountDailyHistoryEntryV1 entry = accountDailyHistoryEntry(snapshotOf(current), gameDay);
      boolean observed = entry != null;
      long net = observed ? entry.netPnlMinorDelta() : 0L;
      String value =
          !observed
              ? "--"
              : formatAccountSignedMinor(
                  net,
                  session().accountCalendarMetric == AccountCalendarMetricV1.PERCENT,
                  returnBase,
                  false);
      String label = day + "\n" + value;
      ReadOnlyDataContentV1.ToneV1 tone =
          !observed
              ? ReadOnlyDataContentV1.ToneV1.MUTED
              : net > 0L
                  ? ReadOnlyDataContentV1.ToneV1.POSITIVE
                  : net < 0L
                      ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                      : ReadOnlyDataContentV1.ToneV1.TEXT;
      final long activatedDay = gameDay;
      compactDays.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              day,
              label,
              tone,
              today >= 0L && gameDay <= today,
              gameDay == selectedDay,
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_DAY_PREFIX
                          + activatedDay)));
    }
    long nextMonthStart = month < 12 ? monthStart + 30L : cycle * 360L + 360L;
    // 下次股息固定在下一游戏月最后一天；跨 12→1 月时也必须按完整游戏日换算后再取月日，
    // 不能依赖“年份恰好三位”的固定字符串偏移，否则多周期存档会截出错误日期。
    String nextDividendDate = accountShortGameDate(nextMonthStart + 29L);
    Optional<MonthlyReportDividendClaimV1> dividendPreview =
        session().previewMonthlyDividendForAccountDisplay();
    long estimatedDividendMinorUnits =
        dividendPreview.isPresent() ? dividendPreview.get().net().minorUnits() : 0L;
    String estimatedDividendText =
        session().label("sxb.ui.account.calendar.estimated", "Est.")
            + " "
            + (dividendPreview.isPresent()
                ? session().signedMoney(estimatedDividendMinorUnits)
                : "--");
    UiSemanticToneV1 dividendTone =
        !dividendPreview.isPresent()
            ? UiSemanticToneV1.MUTED
            : estimatedDividendMinorUnits > 0L
                ? UiSemanticToneV1.POSITIVE
                : estimatedDividendMinorUnits < 0L
                    ? UiSemanticToneV1.NEGATIVE
                    : UiSemanticToneV1.TEXT;
    AccountInspectorContentV1.CalendarV1 calendar =
        new AccountInspectorContentV1.CalendarV1(
            session().label("sxb.ui.account.calendar.title_short", "Trading calendar"),
            String.format(Locale.ROOT, "%d-%02d", cycle, month),
            monthNet > 0L
                ? UiSemanticToneV1.POSITIVE
                : monthNet < 0L ? UiSemanticToneV1.NEGATIVE : UiSemanticToneV1.MUTED,
            compactDays,
            Arrays.asList(
                new AccountInspectorContentV1.NoticeV1(
                    session().label("sxb.ui.account.calendar.today", "Today"),
                    session().label("sxb.ui.account.calendar.close_settlement", "Close settlement"),
                    "16:00",
                    UiSemanticToneV1.ACCENT),
                new AccountInspectorContentV1.NoticeV1(
                    nextDividendDate,
                    session().label("sxb.ui.account.calendar.monthly_dividend", "Monthly dividend"),
                    estimatedDividendText,
                    dividendTone)),
            accountInspectorAction(
                "open-trading-calendar",
                session().label("sxb.ui.account.calendar.open_full", "Open calendar"),
                true,
                ReadOnlyDataContentV1.ToneV1.FOCUS,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_CALENDAR_OPEN)));

    Optional<RiskAccountProjectionReadViewV1> projection = session().riskAccountProjection(current);
    StockRiskSnapshotV1 risk =
        projection.isPresent() && projection.get().riskSnapshot().isPresent()
            ? projection.get().riskSnapshot().get()
            : null;
    long outstanding = 0L;
    if (risk != null) {
      outstanding =
          safeAdd(
              safeAdd(risk.loan().minorUnits(), risk.debt().minorUnits()),
              risk.payable().minorUnits());
    }
    long payable =
        risk == null ? 0L : safeAdd(risk.debt().minorUnits(), risk.payable().minorUnits());
    List<UiProgressPanelContentV1.RowV1> obligations =
        Arrays.asList(
            new UiProgressPanelContentV1.RowV1(
                session().label("sxb.ui.account.obligation.order_reserve", "Order reserve"),
                session().money(current.account().orderReserved().minorUnits()),
                0f,
                UiSemanticToneV1.INFO),
            new UiProgressPanelContentV1.RowV1(
                session().label("sxb.ui.account.obligation.margin_loan", "Margin loan"),
                risk == null ? "-" : session().money(risk.loan().minorUnits()),
                0f,
                UiSemanticToneV1.WARNING),
            new UiProgressPanelContentV1.RowV1(
                session().label("sxb.ui.account.obligation.payable", "Payables"),
                session().money(payable),
                0f,
                UiSemanticToneV1.WARNING),
            new UiProgressPanelContentV1.RowV1(
                session().label("sxb.ui.account.obligation.next_charge", "Next charge"),
                session().label("sxb.ui.account.calendar.tomorrow", "Tomorrow"),
                0f,
                UiSemanticToneV1.TEXT));
    boolean repayEnabled = walletAllowed && outstanding > 0L;
    AccountInspectorContentV1.ObligationsV1 obligationsContent =
        new AccountInspectorContentV1.ObligationsV1(
            session().label("sxb.ui.account.obligations", "Settlement tasks"),
            obligations,
            accountInspectorAction(
                "account-repay-debt",
                session().label("sxb.ui.wallet.mode.repay", "Repay debt"),
                repayEnabled,
                ReadOnlyDataContentV1.ToneV1.FOCUS,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_REPAY_DEBT)));
    return new AccountInspectorContentV1(transfer, calendar, obligationsContent);
  }

  AccountInspectorContentV1.ActionV1 accountInspectorAction(
      String id,
      String label,
      boolean enabled,
      ReadOnlyDataContentV1.ToneV1 tone,
      Runnable activation) {
    return new AccountInspectorContentV1.ActionV1(id, label, enabled, false, tone, activation);
  }

  static long safeAdd(long first, long second) {
    try {
      return Math.addExact(first, second);
    } catch (ArithmeticException overflow) {
      return first < 0L || second < 0L ? Long.MIN_VALUE : Long.MAX_VALUE;
    }
  }

  static CommittedSnapshotV1 snapshotOf(CommittedSnapshotV1 snapshot) {
    return snapshot;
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
        new ReadOnlyDataContentV1.ColumnV1(
            session().label("sxb.ui.position.pnl", "PNL"),
            0.26f,
            130,
            UiTextAlignment.RIGHT,
            true));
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
    long equity = risk.marginEquity().minorUnits();
    blocks.add(
        ReadOnlyDataContentV1.progress(
            new UiProgressPanelContentV1(
                session().label("sxb.ui.risk.dashboard", "RISK & MARGIN"),
                Arrays.asList(
                    new UiProgressPanelContentV1.RowV1(
                        session().label("sxb.ui.runtime.available_margin", "Available margin"),
                        session().money(risk.availableMargin().minorUnits())
                            + " / "
                            + session().money(equity),
                        normalizedRiskRatio(risk.availableMargin().minorUnits(), equity),
                        risk.availableMargin().isPositive()
                            ? UiSemanticToneV1.POSITIVE
                            : UiSemanticToneV1.CRITICAL),
                    new UiProgressPanelContentV1.RowV1(
                        session().label("sxb.ui.risk.initial_margin", "Initial margin"),
                        session().money(risk.initialMargin().minorUnits()),
                        normalizedRiskRatio(risk.initialMargin().minorUnits(), equity),
                        UiSemanticToneV1.INFO),
                    new UiProgressPanelContentV1.RowV1(
                        session().label("sxb.ui.risk.maintenance_margin", "Maintenance margin"),
                        session().money(risk.maintenanceMargin().minorUnits()),
                        normalizedRiskRatio(risk.maintenanceMargin().minorUnits(), equity),
                        UiSemanticToneV1.WARNING),
                    new UiProgressPanelContentV1.RowV1(
                        session().label("sxb.ui.risk.risk_buffer", "Risk buffer"),
                        session().money(risk.riskBuffer().minorUnits()),
                        normalizedRiskRatio(risk.riskBuffer().minorUnits(), equity),
                        risk.riskBuffer().isPositive()
                            ? UiSemanticToneV1.POSITIVE
                            : UiSemanticToneV1.NEGATIVE)))));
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

  /**
   * 把风险面板的已投影金额换算成 [0,1] 进度条长度。
   *
   * <p>风险状态与可开仓资格仍由 Rust 快照决定；这里仅把同一金额映射为视觉比例， 权益缺失或金额为负时返回 0，不制造满格或负数进度。
   */
  private static float normalizedRiskRatio(long amountMinorUnits, long equityMinorUnits) {
    if (equityMinorUnits <= 0L || amountMinorUnits <= 0L) {
      return 0f;
    }
    double ratio = amountMinorUnits / (double) equityMinorUnits;
    return (float) Math.max(0d, Math.min(1d, ratio));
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
    List<TradingFormContentV1.BlockV1> summaryBlocks =
        new ArrayList<TradingFormContentV1.BlockV1>(blocks);
    blocks.clear();
    Optional<OrderReadViewV1> selected = session().selectedOrder(snapshot);
    if (!selected.isPresent()) {
      TradingFormContentV1.TextBlockV1 prompt =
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
                          "Select a working order to inspect its details."));
      return new TradingFormContentV1(
          Arrays.asList(
              TradingFormContentV1.group(
                  "orders-control", TradingFormContentV1.ToneV1.INFO, summaryBlocks),
              TradingFormContentV1.group(
                  "orders-selected",
                  TradingFormContentV1.ToneV1.MUTED,
                  Collections.<TradingFormContentV1.BlockV1>singletonList(prompt))));
    }
    OrderV2 order = selected.get().order();
    TradingFormContentV1.ToneV1 selectedTone =
        order.side() == OrderSide.SELL
            ? TradingFormContentV1.ToneV1.NEGATIVE
            : TradingFormContentV1.ToneV1.POSITIVE;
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
    return new TradingFormContentV1(
        Arrays.asList(
            TradingFormContentV1.group(
                "orders-control", TradingFormContentV1.ToneV1.INFO, summaryBlocks),
            TradingFormContentV1.group("orders-selected", selectedTone, blocks)));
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

  /**
   * 构造公司页右侧检查器：交易快照、我的持仓、公司状态三张卡共享同一已选公司。
   *
   * <p>玩家在公司页已经选定标的时，“进入交易”只切换工作区，不重复选择市场；不可交易、 目录候选或缺少快照时按钮禁用并给出原因。持仓卡只读当前 committed 未实现盈亏投影；
   * 所有金额和比例都来自 Rust 已投影字段，不在绘制层重算账务。
   */
  CompanyInspectorContentV1 companyInspectorContent(CommittedSnapshotV1 snapshot) {
    Optional<CompanyCatalogEntryV1> catalog = session().selectedCatalogCompanyEntry();
    if (catalog.isPresent()) {
      return catalogCompanyInspectorContent(catalog.get());
    }
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    if (snapshot == null) {
      return unavailableCompanyInspectorContent(
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."));
    }
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return unavailableCompanyInspectorContent(
          session().label("sxb.ui.company.not_available", "No company is available."));
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return unavailableCompanyInspectorContent(
          session().label("sxb.ui.company.not_available", "Company identity is unavailable."));
    }
    String unavailableStatus = companyAvailabilityText(market);
    CompanyResearchContentV1.ToneV1 availabilityTone = companyAvailabilityTone(market);
    ViewV1 sessionReturn = session().currentSessionReturnSummary(snapshot, instrumentId, market);
    CompanyResearchContentV1.ToneV1 returnTone =
        sessionReturn.available()
            ? companyDirectionTone(sessionReturn.changePpm())
            : CompanyResearchContentV1.ToneV1.MUTED;
    long bidRaw = market.snapshot().bid().raw();
    long askRaw = market.snapshot().ask().raw();
    String spreadText =
        askRaw >= bidRaw
            ? TradingTerminalSessionController.priceDeltaText(askRaw - bidRaw)
            : notAvailable;
    CompanyInspectorContentV1.QuoteV1 quote =
        new CompanyInspectorContentV1.QuoteV1(
            session()
                .productLabel("sxb.ui.company.inspector.quote_title", "Trade snapshot", "交易快照"),
            unavailableStatus,
            availabilityTone,
            TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
            session().marketReturnText(sessionReturn),
            returnTone,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.market.bid", "Bid"),
                    TradingTerminalSessionController.priceText(market.snapshot().bid())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.market.ask", "Ask"),
                    TradingTerminalSessionController.priceText(market.snapshot().ask())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.market.spread", "Spread"), spreadText),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().productLabel("sxb.ui.company.inspector.tick", "Tick", "市场时点"),
                    Long.toString(market.snapshot().tick()))),
            session().label("sxb.ui.market.enter_trade", "Enter trade"),
            true,
            () ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX
                        + WorkspaceId.INSTRUMENT.id()));

    Optional<AccountUnrealizedPnlReadViewV1.PositionV1> positionOptional = Optional.empty();
    for (AccountUnrealizedPnlReadViewV1.PositionV1 position :
        accountUnrealizedPnlSummary(snapshot).positions()) {
      if (position.instrumentId().equals(instrumentId)) {
        positionOptional = Optional.of(position);
        break;
      }
    }
    long heldUnits = positionOptional.map(value -> value.signedUnits().orElse(0L)).orElse(0L);
    OptionalLong shares = session().frozenSharesOutstandingUnits();
    float ownershipFraction =
        shares.isPresent() && shares.getAsLong() > 0L && heldUnits > 0L
            ? clamp01((float) heldUnits / (float) shares.getAsLong())
            : 0f;
    String averageCost = "-";
    PositionAggregateV1 aggregate =
        session().sessionPresenterProjection(snapshot).positionAggregatesById.get(instrumentId);
    if (aggregate != null) {
      averageCost = aggregate.averageCostText;
    }
    String marketValue =
        positionOptional.isPresent() && positionOptional.get().marketValueMinorUnits().isPresent()
            ? session().money(positionOptional.get().marketValueMinorUnits().getAsLong())
            : "-";
    long pnlMinor =
        positionOptional.isPresent() && positionOptional.get().isComplete()
            ? positionOptional.get().unrealizedPnlMinorUnits().orElse(0L)
            : 0L;
    String pnl =
        positionOptional.isPresent() && positionOptional.get().isComplete()
            ? session().signedMoney(pnlMinor)
            : "-";
    Optional<MonthlyReportDividendClaimV1> dividend =
        heldUnits > 0L
            ? session().previewMonthlyDividendForDisplay(instrumentId, heldUnits, market)
            : Optional.<MonthlyReportDividendClaimV1>empty();
    String dividendText =
        heldUnits <= 0L
            ? session().money(0L)
            : dividend.isPresent()
                ? session().money(dividend.get().totalIncome().minorUnits())
                : notAvailable;
    CompanyInspectorContentV1.HoldingV1 holding =
        new CompanyInspectorContentV1.HoldingV1(
            session().productLabel("sxb.ui.company.inspector.holding_title", "My position", "我的持仓"),
            heldUnits > 0L
                ? String.format(Locale.ROOT, "%,d", heldUnits)
                    + " "
                    + session().label("sxb.ui.position.shares", "shares")
                : session()
                    .productLabel("sxb.ui.company.inspector.no_position", "No position", "未持有"),
            ownershipFraction,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(
                    session()
                        .productLabel("sxb.ui.company.inspector.average_cost", "Avg cost", "成本"),
                    averageCost),
                new CompanyInspectorContentV1.KeyValueV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.inspector.market_value", "Market value", "市值"),
                    marketValue),
                new CompanyInspectorContentV1.KeyValueV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.inspector.unrealized_pnl", "Unrealized P&L", "浮盈"),
                    pnl,
                    positionOptional.isPresent() && positionOptional.get().isComplete()
                        ? toneForSignedMinorDelta(pnlMinor)
                        : UiSemanticToneV1.MUTED),
                new CompanyInspectorContentV1.KeyValueV1(
                    session()
                        .productLabel(
                            "sxb.ui.company.dashboard.monthly_dividend", "Monthly dividend", "月股息"),
                    dividendText,
                    dividend.isPresent() && heldUnits > 0L
                        ? UiSemanticToneV1.POSITIVE
                        : UiSemanticToneV1.MUTED)),
            shares.isPresent()
                ? session().label("sxb.ui.company.holding_ratio", "My ownership")
                    + " "
                    + TradingTerminalSessionPresenterV1.holdingPercentText(
                        Math.max(0L, heldUnits), shares.getAsLong())
                : session().label("sxb.ui.company.not_available", "N/A"));

    List<CompanyInspectorContentV1.CoverageRowV1> coverageRows =
        new ArrayList<CompanyInspectorContentV1.CoverageRowV1>();
    coverageRows.add(
        new CompanyInspectorContentV1.CoverageRowV1(
            session().label("sxb.ui.company.coverage", "Coverage"),
            companyCoveragePercentText(company),
            companyCoverageFraction(company),
            CompanyResearchContentV1.ToneV1.INFO));
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session().companyFinancialForDisplay(instrumentId, market);
    if (financial.isPresent()) {
      coverageRows.add(
          new CompanyInspectorContentV1.CoverageRowV1(
              session().label("sxb.ui.company.income", "Operating income"),
              incomeCoverageText(financial.get().income()),
              sourceCoverageFraction(financial.get().income()),
              CompanyResearchContentV1.ToneV1.INFO));
      coverageRows.add(
          new CompanyInspectorContentV1.CoverageRowV1(
              session().label("sxb.ui.company.upkeep", "Operating upkeep"),
              incomeCoverageText(financial.get().upkeep()),
              sourceCoverageFraction(financial.get().upkeep()),
              CompanyResearchContentV1.ToneV1.INFO));
    }
    coverageRows.add(
        new CompanyInspectorContentV1.CoverageRowV1(
            session()
                .productLabel(
                    "sxb.ui.company.dashboard.market_coverage", "Market coverage", "市场覆盖"),
            Integer.toString(company.coveredMarketIds().size()),
            company.coveredMarketIds().size() + company.missingMarketIds().size() <= 0
                ? 0f
                : clamp01(
                    (float) company.coveredMarketIds().size()
                        / (company.coveredMarketIds().size() + company.missingMarketIds().size())),
            company.missingMarketIds().isEmpty()
                ? CompanyResearchContentV1.ToneV1.SUCCESS
                : CompanyResearchContentV1.ToneV1.WARNING));
    String instrumentKey = "instrument:" + instrumentId;
    // 已经在资讯页时不再显示一个点了没反应的“查看全部公告”按钮；只有位于其他公司页签时
    // 才提供跳转到资讯页的动作，避免可见控件处于无声明的空操作状态。
    boolean newsSectionActive = session().companyResearchSection == CompanyResearchSectionV1.NEWS;
    CompanyInspectorContentV1.StatusV1 status =
        new CompanyInspectorContentV1.StatusV1(
            session()
                .productLabel("sxb.ui.company.inspector.status_title", "Company status", "公司状态"),
            session().companySelectionStatusText(instrumentKey),
            companyRailToneAsDashboardTone(companySelectionStatusTone(instrumentKey)),
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(
                    session()
                        .productLabel("sxb.ui.company.inspector.lifecycle", "Lifecycle", "生命周期"),
                    session().companyLifecycleText(company.instrumentLifecycle())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.total_shares", "Total shares"),
                    shares.isPresent() ? session().sharesText(shares.getAsLong()) : notAvailable),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.observation_windows", "Valid windows"),
                    Integer.toString(company.validObservationWindows())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.covered_markets", "Covered markets"),
                    Integer.toString(company.coveredMarketIds().size())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.blockers", "Blockers"),
                    companyBlockerSummary(company))),
            session().label("sxb.ui.company.coverage", "Coverage"),
            companyCoveragePercentText(company),
            companyCoverageFraction(company),
            coverageRows,
            session()
                .productLabel(
                    "sxb.ui.company.inspector.coverage_breakdown", "Coverage breakdown", "覆盖明细"),
            newsSectionActive
                ? ""
                : session()
                    .productLabel(
                        "sxb.ui.company.dashboard.view_all_news", "View all news", "查看全部公告"),
            !newsSectionActive,
            newsSectionActive
                ? null
                : () -> {
                  session().companyResearchSection = CompanyResearchSectionV1.NEWS;
                  session().companyNewsPage = 0;
                  session().companyNewsDetailRowId = "";
                  session().workstationRebuildPending = session().nativeWorkstation;
                });
    return new CompanyInspectorContentV1(quote, holding, status);
  }

  private CompanyInspectorContentV1 catalogCompanyInspectorContent(CompanyCatalogEntryV1 entry) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    String companyName =
        session().catalogCompanyDisplayName(entry, session().localization.requestedLocale());
    CompanyInspectorContentV1.QuoteV1 quote =
        new CompanyInspectorContentV1.QuoteV1(
            session()
                .productLabel("sxb.ui.company.inspector.quote_title", "Trade snapshot", "交易快照"),
            session().catalogCompanyShortStatusText(entry),
            CompanyResearchContentV1.ToneV1.INFO,
            notAvailable,
            "",
            CompanyResearchContentV1.ToneV1.MUTED,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.faction", "Faction"),
                    session().factionDisplayName(entry.factionId())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.industry", "Industry"),
                    session().companyCategoryDisplayName(entry.categoryId())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().productLabel("sxb.ui.company.inspector.ticker", "Ticker", "代码"),
                    entry.ticker()),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.catalog_state", "Catalog state"),
                    session().catalogCompanyStatusText(entry))),
            session().label("sxb.ui.market.enter_trade", "Enter trade"),
            false,
            null);
    CompanyInspectorContentV1.HoldingV1 holding =
        new CompanyInspectorContentV1.HoldingV1(
            session().productLabel("sxb.ui.company.inspector.holding_title", "My position", "我的持仓"),
            session().productLabel("sxb.ui.company.inspector.no_position", "No position", "未持有"),
            0f,
            Collections.<CompanyInspectorContentV1.KeyValueV1>emptyList(),
            session()
                .productLabel(
                    "sxb.ui.company.catalog_unavailable",
                    "This company is not listed yet.",
                    "该公司尚未上市。"));
    CompanyInspectorContentV1.StatusV1 status =
        new CompanyInspectorContentV1.StatusV1(
            session()
                .productLabel("sxb.ui.company.inspector.status_title", "Company status", "公司状态"),
            session().catalogCompanyShortStatusText(entry),
            CompanyResearchContentV1.ToneV1.INFO,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.faction", "Faction"),
                    session().factionDisplayName(entry.factionId())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.industry", "Industry"),
                    session().companyCategoryDisplayName(entry.categoryId())),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().productLabel("sxb.ui.company.inspector.company_id", "Company", "公司"),
                    companyName),
                new CompanyInspectorContentV1.KeyValueV1(
                    session().label("sxb.ui.company.listed", "Listing"),
                    session().catalogCompanyShortStatusText(entry))),
            session().label("sxb.ui.company.coverage", "Coverage"),
            notAvailable,
            0f,
            Collections.<CompanyInspectorContentV1.CoverageRowV1>emptyList(),
            session()
                .productLabel("sxb.ui.company.dashboard.view_all_news", "View all news", "查看全部公告"),
            false,
            null);
    return new CompanyInspectorContentV1(quote, holding, status);
  }

  private CompanyInspectorContentV1 unavailableCompanyInspectorContent(String message) {
    String notAvailable = session().label("sxb.ui.company.not_available", "N/A");
    return new CompanyInspectorContentV1(
        new CompanyInspectorContentV1.QuoteV1(
            session()
                .productLabel("sxb.ui.company.inspector.quote_title", "Trade snapshot", "交易快照"),
            session().label("sxb.ui.company.not_available", "N/A"),
            CompanyResearchContentV1.ToneV1.MUTED,
            notAvailable,
            "",
            CompanyResearchContentV1.ToneV1.MUTED,
            Collections.<CompanyInspectorContentV1.KeyValueV1>emptyList(),
            "",
            false,
            null),
        new CompanyInspectorContentV1.HoldingV1(
            session().productLabel("sxb.ui.company.inspector.holding_title", "My position", "我的持仓"),
            session().productLabel("sxb.ui.company.inspector.no_position", "No position", "未持有"),
            0f,
            Collections.<CompanyInspectorContentV1.KeyValueV1>emptyList(),
            message),
        new CompanyInspectorContentV1.StatusV1(
            session()
                .productLabel("sxb.ui.company.inspector.status_title", "Company status", "公司状态"),
            session().label("sxb.ui.company.not_available", "N/A"),
            CompanyResearchContentV1.ToneV1.MUTED,
            Collections.<CompanyInspectorContentV1.KeyValueV1>emptyList(),
            session().label("sxb.ui.company.coverage", "Coverage"),
            notAvailable,
            0f,
            Collections.<CompanyInspectorContentV1.CoverageRowV1>emptyList(),
            "",
            false,
            null));
  }

  private String companyAvailabilityText(FillStagedCommitMarketStateV1 market) {
    switch (market.availability()) {
      case RISK_REDUCTION_ONLY:
        return session().label("sxb.ui.availability.reduce_only", "Reduce only");
      case HALTED:
        return session().label("sxb.ui.availability.halted", "Trading paused");
      case CLOSED:
        return session().label("sxb.ui.availability.closed", "Closed");
      case TRADABLE:
      default:
        return session().label("sxb.ui.availability.tradable", "Tradable");
    }
  }

  private CompanyResearchContentV1.ToneV1 companyAvailabilityTone(
      FillStagedCommitMarketStateV1 market) {
    switch (market.availability()) {
      case TRADABLE:
        return CompanyResearchContentV1.ToneV1.SUCCESS;
      case RISK_REDUCTION_ONLY:
        return CompanyResearchContentV1.ToneV1.WARNING;
      case HALTED:
        return CompanyResearchContentV1.ToneV1.CRITICAL;
      case CLOSED:
      default:
        return CompanyResearchContentV1.ToneV1.MUTED;
    }
  }

  private static CompanyResearchContentV1.ToneV1 companyRailToneAsDashboardTone(
      CompanyRailContentV1.ToneV1 tone) {
    switch (tone) {
      case ACCENT:
        return CompanyResearchContentV1.ToneV1.FOCUS;
      case INFO:
        return CompanyResearchContentV1.ToneV1.INFO;
      case POSITIVE:
        return CompanyResearchContentV1.ToneV1.POSITIVE;
      case NEGATIVE:
        return CompanyResearchContentV1.ToneV1.NEGATIVE;
      case SUCCESS:
        return CompanyResearchContentV1.ToneV1.SUCCESS;
      case CRITICAL:
        return CompanyResearchContentV1.ToneV1.CRITICAL;
      case WARNING:
        return CompanyResearchContentV1.ToneV1.WARNING;
      case TEXT:
        return CompanyResearchContentV1.ToneV1.TEXT;
      case MUTED:
      default:
        return CompanyResearchContentV1.ToneV1.MUTED;
    }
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

  /** 搜索框字符变化：更新会话查询并优先原地刷新订单页面，保留输入焦点。 */
  abstract void ordersSearchChanged(String value);

  abstract void ordersSearchSubmitted(String value);

  abstract void ordersSearchCancelled();

  /** 尝试只更新订单主视图与检查器内容；结构切换失败时返回 false。 */
  abstract boolean refreshOrdersContentInPlace();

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
