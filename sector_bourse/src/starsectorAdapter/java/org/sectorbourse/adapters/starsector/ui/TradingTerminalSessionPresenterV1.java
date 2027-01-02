/*
 * 职责：把已提交快照、风险和公司投影转换为稳定的只读展示文本与图表/列表输入。
 * 边界：不执行命令、不触发持久化副作用；所有业务结果来自 Rust committed ViewModel。
 * 线程/生命周期：只由战役主线程上的 TradingTerminalSessionController 持有与释放。
 * 最近修改：2026-12-31。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.StarsectorCompanySettings;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.SectorBreadthTableViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CatalogMetadataV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.InstrumentMetadataV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.PositionAggregateV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionMarketProjectionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionMarketRequestV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionPresenterProjectionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionPresenterRequestV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionWorkstationContextV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SupplyClassificationV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SupplyCommodityV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SupplyIndustryV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SupplyMarketV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyCategoryResolverV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.ui.CompanyNameColorV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportPresetV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.RuntimeSnapshotDisplayPolicyV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.ui.localization.CompanyNameLocalePacksV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp150ProjectSessionPresenterRequestV1T;
import sxb.protocol.SxbOp150ProjectSessionPresenterResultV1T;

abstract class TradingTerminalSessionPresenterV1 extends TradingTerminalSessionStateV1 {
  // 顶部只固定排序有实际上市来源的行业；无上市公司来源的行业不再显示空占位。
  private static final String[] CORE_LISTED_SECTOR_IDS = {
    "food_production",
    "mining",
    "refining",
    "energy_processing",
    "heavy_industry",
    "consumer_goods",
    "fleet_services",
    "medical_sciences",
    "advanced_materials"
  };

  // 非公司市场通道没有真实势力身份；协议字段仍要求非空，因此使用稳定哨兵而不是空字符串。
  private static final String UNCLASSIFIED_FACTION_ID = "SXB";
  private static final String UNCLASSIFIED_SECTOR_ID = "SXB";

  /** 顶栏行业项硬上限，避免 Mod 商品或历史公司把导航挤爆。 */
  static final int MAX_VISIBLE_SECTOR_ENTRIES_V1 = 10;

  private final Map<String, String> displayPercentTextCache =
      new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
          return size() > 512;
        }
      };

  static boolean isExitPlanAction(Object optionData) {
    if (!(optionData instanceof String)) {
      return false;
    }
    String action = (String) optionData;
    return action.startsWith(OPTION_EXIT_PLAN_MODE_PREFIX)
        || action.startsWith(OPTION_EXIT_PLAN_BASIS_PREFIX)
        || action.startsWith(OPTION_EXIT_PLAN_PERCENT_PRESET_PREFIX)
        || action.startsWith(OPTION_EXIT_PLAN_RATIO_PREFIX)
        || action.startsWith(OPTION_EXIT_PLAN_DISTANCE_PREFIX)
        || OPTION_EXIT_PLAN_PRICE_EDIT.equals(action)
        || OPTION_EXIT_PLAN_PERCENT_EDIT.equals(action)
        || OPTION_EXIT_PLAN_QUANTITY_EDIT.equals(action)
        || OPTION_EXIT_PLAN_TIF_DAY.equals(action)
        || OPTION_EXIT_PLAN_TIF_GTC.equals(action)
        || OPTION_EXIT_PLAN_APPLY.equals(action)
        || OPTION_EXIT_PLAN_CANCEL.equals(action);
  }

  static String safeActionId(Object optionData) {
    if (optionData == null) {
      return "null";
    }
    String value = String.valueOf(optionData);
    if (value.startsWith(OPTION_SELECT_MARKET_PREFIX)) {
      return "select-market";
    }
    if (value.startsWith(OPTION_SELECT_CATALOG_COMPANY_PREFIX)) {
      return "select-company-catalog";
    }
    if (value.startsWith(OPTION_CANCEL_PREFIX)) {
      return "cancel-order";
    }
    if (value.startsWith(OPTION_TEST_PREFIX)) {
      return value;
    }
    return value.length() > 80 ? value.substring(0, 80) : value;
  }

  void logUiSummary(String message) {
    uiRuntimeLog.summary(message);
  }

  void logUiDetailed(String message) {
    uiRuntimeLog.detailed(message);
  }

  void logUiWarning(String message, Throwable failure) {
    logUiSummary("WARN " + message);
    if (failure == null) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-WARN", message);
    } else {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-WARN", message, failure);
    }
  }

  /** 股票订单动作只允许在股票相关筛选下进入。 */
  boolean allowsEquityOrderActions() {
    return assetFilter != AssetFilter.FUTURES;
  }

  String productLabel(String key, String englishFallback, String chineseFallback) {
    String fallback =
        localization.requestedLocale().toLowerCase(Locale.ROOT).startsWith("zh")
            ? chineseFallback
            : englishFallback;
    return label(key, fallback);
  }

  /** 从同一已提交快照经 Rust ABI77 派生或复用最多 20 条风险/市场/订单事件。 */
  RiskEventTimelineViewV1 riskTimeline(CommittedSnapshotV1 snapshot) {
    if (snapshot == riskTimelineSnapshot && riskTimelineCache != null) {
      return riskTimelineCache;
    }
    RiskEventTimelineViewV1 projected =
        StarsectorRiskEventTimelineProjectionV1.INSTANCE.project(
            snapshot, RISK_TIMELINE_MAX_EVENTS);
    riskTimelineSnapshot = snapshot;
    riskTimelineCache = projected;
    return projected;
  }

  /** 当前权威风险状态或明确不可用原因；普通界面只返回本地化玩家文案。 */
  String currentRiskStateCode(CommittedSnapshotV1 snapshot) {
    return riskStateText(snapshot);
  }

  /** 生成本地选择与产品视图指纹；不变运行时数据由快照引用单独比较。 */
  String workstationDataFingerprint() {
    StringBuilder fingerprint =
        new StringBuilder(1024)
            .append(isRuntimeViewStale() ? '1' : '0')
            .append('/')
            .append(navigation.current().id())
            .append('/')
            .append(selectedInstrumentId)
            .append('/')
            .append(selectedCatalogCompanyId == null ? "" : selectedCatalogCompanyId)
            .append('/')
            .append(assetFilter.name())
            .append('/')
            .append(marketSort.name())
            .append('/')
            .append(marketGroupByFaction)
            .append('/')
            .append(marketPerformancePeriod.name())
            .append('/')
            .append(marketPage)
            .append('/')
            .append(marketScrollRow)
            .append('/')
            .append(marketScreenerMode.name())
            .append('/')
            .append(marketScreenerPage)
            .append('/')
            .append(marketSectorFilter == null ? "" : marketSectorFilter)
            .append('/')
            .append(companySearchState.query())
            .append('/')
            .append(companyFactionFilterId == null ? "" : companyFactionFilterId)
            .append('/')
            .append(companyIndustryFilterId == null ? "" : companyIndustryFilterId)
            .append('/')
            .append(companyStatusFilter == null ? "" : companyStatusFilter.name())
            .append('/')
            .append(companyListScrollRow)
            .append('/')
            .append(companyResearchSection.name())
            .append('/')
            .append(companyNewsPage)
            .append('/')
            .append(orderFilter.name())
            .append('/')
            .append(ordersViewFilter.id())
            .append('/')
            .append(terminalOrderHistory)
            .append('/')
            .append(selectedOrderId == null ? "" : selectedOrderId)
            .append('/')
            .append(ordersSearchQuery)
            .append('/')
            .append(ordersSortRecentFirst)
            .append('/')
            .append(accountActivityMode.name())
            .append('/')
            .append(accountActivityPage)
            .append('/')
            .append(ticketSide.name())
            .append('/')
            .append(ticketFinancing.name())
            .append('/')
            .append(ticketMode.name())
            .append('/')
            .append(orderTimeInForce.name())
            .append('/')
            .append(orderQuantityDraft)
            .append('/')
            .append(orderPriceDraft)
            .append('/')
            .append(ticketAutoBatch)
            .append('/')
            .append(ticketCloseMode)
            .append('/')
            .append(ticketMarginLeverage.halfUnits())
            .append('/')
            .append(positionClosePercentageDraft)
            .append('/')
            .append(chartMode.name())
            .append('/')
            .append(chartPeriod.name())
            .append('/')
            .append(chartIndicator.name())
            .append('/')
            .append(chartVolumeVisible ? '1' : '0')
            .append('/')
            .append(chartViewport.startIndex())
            .append(':')
            .append(chartViewport.endExclusive())
            .append(':')
            .append(chartViewport.totalPoints())
            .append('/');
    for (String instrumentId : watchlistInstrumentIds) {
      fingerprint.append(instrumentId).append(',');
    }
    return fingerprint
        .append('/')
        .append(feedback == null ? "" : feedback)
        .append('/')
        .append(feedbackError ? '1' : '0')
        .toString();
  }

  /** 返回行情行的名称列内容；涨跌列由独立 Label 固定在共享像素列。 */
  String marketWatchNameText(String instrumentId) {
    String prefix =
        (instrumentId.equals(selectedInstrumentId) ? "> " : "")
            + (marketGroupByFaction ? marketFactionGroupMarker(instrumentId) + " " : "");
    return prefix + marketWatchCompanyName(instrumentId);
  }

  /** 返回行情行内可独立着色的公司名片段。 */
  String marketWatchCompanyName(String instrumentId) {
    return compactInstrumentName(instrumentDisplayName(instrumentId), 10);
  }

  /** 返回行情行的周期涨跌文本；无真实参考价时明确显示不可用。 */
  String marketWatchChangeText(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
    switch (summary.status()) {
      case AVAILABLE:
        return signedPercent(summary.changePpm());
      case INSUFFICIENT_HISTORY:
        return label("sxb.ui.market.return.pending", "待历史");
      case HISTORY_UNAVAILABLE:
        return label("sxb.ui.market.return.failed", "读取失败");
      default:
        throw new AssertionError("unreachable market return status");
    }
  }

  String marketFactionGroupMarker(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    String faction = compactInstrumentName(factionDisplayName(company.identity().factionId()), 3);
    return faction.isEmpty() ? "" : "[" + faction + "]";
  }

  /** 返回所选周期收益；数值与状态全部来自 ABI148 Rust 批量投影。 */
  ViewV1 marketReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    return returnView(
        sessionMarketProjection(snapshot),
        instrumentId,
        false,
        market == null ? 1L : market.snapshot().cleanMark().raw());
  }

  /** 周收益与其余周期共享同一 ABI148 投影。 */
  ViewV1 weeklyMarketSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    return marketReturnSummary(snapshot, instrumentId, market);
  }

  ViewV1 periodReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    return marketReturnSummary(snapshot, instrumentId, market);
  }

  /** 仅读取 ABI148 已投影的当日收益，不在 Java 重算开盘参考价。 */
  ViewV1 currentSessionReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    return returnView(
        sessionMarketProjection(snapshot),
        instrumentId,
        true,
        market == null ? 1L : market.snapshot().cleanMark().raw());
  }

  static ViewV1 returnView(
      SessionMarketProjectionV1 projection,
      String instrumentId,
      boolean session,
      long fallbackDisplayPriceRaw) {
    TradingRuntimeSessionV1.MarketReturnViewV1 value =
        projection == null ? null : projection.marketReturnsById.get(instrumentId);
    if (value == null) {
      return StarsectorMarketReturnPresentationProjectionV1.ViewV1.unavailable(
          Math.max(1L, fallbackDisplayPriceRaw),
          StarsectorMarketReturnPresentationProjectionV1.StatusV1.HISTORY_UNAVAILABLE);
    }
    String status = session ? value.sessionStatus : value.status;
    boolean hasReference = session ? value.hasSessionReferencePriceRaw : value.hasReferencePriceRaw;
    boolean hasChange = session ? value.hasSessionChangePpm : value.hasChangePpm;
    long reference = session ? value.sessionReferencePriceRaw : value.referencePriceRaw;
    long change = session ? value.sessionChangePpm : value.changePpm;
    if ("AVAILABLE".equals(status)) {
      if (!hasReference || !hasChange || reference <= 0L) {
        return StarsectorMarketReturnPresentationProjectionV1.ViewV1.unavailable(
            value.displayPriceRaw,
            StarsectorMarketReturnPresentationProjectionV1.StatusV1.HISTORY_UNAVAILABLE);
      }
      return StarsectorMarketReturnPresentationProjectionV1.ViewV1.available(
          value.displayPriceRaw, reference, change);
    }
    StarsectorMarketReturnPresentationProjectionV1.StatusV1 parsed =
        "INSUFFICIENT_HISTORY".equals(status)
            ? StarsectorMarketReturnPresentationProjectionV1.StatusV1.INSUFFICIENT_HISTORY
            : StarsectorMarketReturnPresentationProjectionV1.StatusV1.HISTORY_UNAVAILABLE;
    return StarsectorMarketReturnPresentationProjectionV1.ViewV1.unavailable(
        value.displayPriceRaw, parsed);
  }

  /** 一次构造 ABI148 请求；本地化显示名由 Java 提供，业务事实和排序由 Rust 读取。 */
  SessionMarketRequestV1 sessionMarketRequest(CommittedSnapshotV1 snapshot) {
    ensureWatchlistInitialized();
    SessionMarketRequestV1 request = new SessionMarketRequestV1();
    request.assetFilter = assetFilter.name();
    request.marketSort = marketSort.name();
    request.groupByFaction = marketGroupByFaction;
    request.marketPerformancePeriod = marketPerformancePeriod.name();
    request.marketSectorFilter = marketSectorFilter;
    request.watchlistInstrumentIds =
        Collections.unmodifiableList(new ArrayList<String>(watchlistInstrumentIds));
    request.selectedInstrumentId = selectedInstrumentId;
    request.companySearchQuery =
        companySearchState == null || companySearchState.query() == null
            ? ""
            : companySearchState.query();
    request.companyFactionFilterId = companyFactionFilterId;
    request.companyIndustryFilterId = companyIndustryFilterId;
    request.companyStatusFilter = companyStatusFilter == null ? null : companyStatusFilter.name();
    Set<String> visibleFactions = new TreeSet<String>();
    List<InstrumentMetadataV1> metadata = new ArrayList<InstrumentMetadataV1>();
    for (String instrumentId : snapshot.markets().keySet()) {
      metadata.add(marketInstrumentMetadata(instrumentId, visibleFactions));
    }
    if (businessTitleSnapshot != null) {
      visibleFactions.add("player");
      for (String factionId : businessTitleSnapshot.factionNamesById().keySet()) {
        visibleFactions.add(factionId.toLowerCase(Locale.ROOT));
      }
    }
    request.visibleFactionIds =
        Collections.unmodifiableList(new ArrayList<String>(visibleFactions));
    OptionalLong shares = frozenSharesOutstandingUnits();
    request.sharesOutstandingUnits = shares.isPresent() ? Long.valueOf(shares.getAsLong()) : null;
    request.instrumentMetadata = Collections.unmodifiableList(metadata);
    List<CatalogMetadataV1> catalog = new ArrayList<CatalogMetadataV1>();
    for (CompanyCatalogEntryV1 entry : companyCatalog.entries()) {
      CatalogMetadataV1 item = new CatalogMetadataV1();
      item.companyId = entry.companyId();
      item.displayName = catalogCompanyDisplayName(entry, localization.requestedLocale());
      item.factionDisplayName = factionDisplayName(entry.factionId());
      item.categoryDisplayName = companyCategoryDisplayName(entry.categoryId());
      catalog.add(item);
    }
    request.catalogMetadata = Collections.unmodifiableList(catalog);
    return request;
  }

  /**
   * 构造单条 ABI148 展示元数据，并对无公司身份的原始市场通道提供非空中性身份。
   *
   * <p>ABI148 的字段是展示元数据而不是业务事实；但 Java 传输层要求字符串非空。没有公司的通道不能伪装成任何真实势力， 因此统一写入 {@code SXB}
   * 哨兵和本地化“未分类”名称，避免一条空元数据拖垮整份市场投影。
   */
  InstrumentMetadataV1 marketInstrumentMetadata(String instrumentId, Set<String> visibleFactions) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(visibleFactions, "visibleFactions");
    InstrumentMetadataV1 item = new InstrumentMetadataV1();
    item.instrumentId = instrumentId;
    // 桥接层对六个展示字段逐一执行非空校验；任意外部名称或分类缺失都不能再拖垮整份 ABI148 投影。
    item.displayName = nonBlank(instrumentDisplayName(instrumentId), instrumentId);
    item.sectorId = nonBlank(instrumentSectorKey(instrumentId), UNCLASSIFIED_SECTOR_ID);
    item.sectorDisplayName = nonBlank(marketSectorDisplayName(item.sectorId), item.sectorId);
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    String factionId =
        company == null ? "" : Objects.toString(company.identity().factionId(), "").trim();
    if (factionId.isEmpty()) {
      item.factionId = UNCLASSIFIED_FACTION_ID;
      item.factionDisplayName = label("sxb.ui.sector.unclassified", "未分类");
      return item;
    }
    item.factionId = factionId;
    item.factionDisplayName =
        nonBlank(factionDisplayName(factionId), label("sxb.ui.sector.unclassified", "未分类"));
    visibleFactions.add(factionId.toLowerCase(Locale.ROOT));
    return item;
  }

  /** ABI 字符串字段统一拒绝 null/纯空白；缺失时使用调用方给出的稳定展示兜底。 */
  private static String nonBlank(String value, String fallback) {
    return value == null || value.trim().isEmpty()
        ? Objects.requireNonNull(fallback, "fallback")
        : value;
  }

  String sessionMarketProjectionKey(CommittedSnapshotV1 snapshot) {
    StringBuilder key = new StringBuilder(512);
    key.append(snapshot.revisionKey())
        .append('/')
        .append(snapshot.observation().sequence())
        .append('/')
        .append(assetFilter.name())
        .append('/')
        .append(marketSort.name())
        .append('/')
        .append(marketGroupByFaction)
        .append('/')
        .append(marketPerformancePeriod.name())
        .append('/')
        .append(marketSectorFilter == null ? "" : marketSectorFilter)
        .append('/')
        .append(selectedInstrumentId == null ? "" : selectedInstrumentId)
        .append('/')
        .append(companySearchState.query())
        .append('/')
        .append(companyFactionFilterId == null ? "" : companyFactionFilterId)
        .append('/')
        .append(companyIndustryFilterId == null ? "" : companyIndustryFilterId)
        .append('/')
        .append(companyStatusFilter == null ? "" : companyStatusFilter.name())
        .append('/')
        .append(localization.requestedLocale())
        .append('/')
        .append(System.identityHashCode(companyCatalog))
        .append('/')
        .append(System.identityHashCode(companyDisplayNames))
        .append('/')
        .append(System.identityHashCode(businessTitleSnapshot))
        .append('/')
        .append(frozenSharesOutstandingUnits().orElse(Long.MIN_VALUE))
        .append('/');
    for (String instrumentId : watchlistInstrumentIds) {
      key.append(instrumentId).append(',');
    }
    return key.toString();
  }

  SessionMarketProjectionV1 sessionMarketProjection(CommittedSnapshotV1 snapshot) {
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (sessionMarketProjectionRuntime != runtime) {
      // 运行时切换可能来自读档或新战役；即使两个存档恰好处于同一游戏月，也不能沿用上一会话的树图面积。
      marketHeatmapWeightProfile.clear();
    }
    String key = sessionMarketProjectionKey(snapshot);
    if (sessionMarketProjection != null
        && sessionMarketProjectionSnapshot == snapshot
        && sessionMarketProjectionRuntime == runtime
        && key.equals(sessionMarketProjectionKey)) {
      return sessionMarketProjection;
    }
    SessionMarketProjectionV1 projected = null;
    if (runtime != null) {
      try {
        projected =
            runtime.projectSessionMarket(snapshot, sessionMarketRequest(snapshot)).orElse(null);
      } catch (RuntimeException | LinkageError failure) {
        logUiWarning("session market projection unavailable", failure);
      }
    }
    if (projected == null) {
      projected = new SessionMarketProjectionV1();
    }
    sessionMarketProjectionSnapshot = snapshot;
    sessionMarketProjectionRuntime = runtime;
    sessionMarketProjectionKey = key;
    sessionMarketProjection = projected;
    return projected;
  }

  /** 返回同一不可变快照上的 ABI149 工作台账户/订单上下文；缺失时保持为空并由调用方失败关闭。 */
  SessionWorkstationContextV1 sessionWorkstationContext(CommittedSnapshotV1 snapshot) {
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (sessionWorkstationContextSnapshot == snapshot
        && sessionWorkstationContextRuntime == runtime) {
      return sessionWorkstationContext;
    }
    SessionWorkstationContextV1 projected = null;
    if (runtime != null) {
      try {
        projected = runtime.projectSessionWorkstationContext(snapshot).orElse(null);
      } catch (RuntimeException | LinkageError failure) {
        logUiWarning("session workstation context projection unavailable", failure);
      }
    }
    sessionWorkstationContextSnapshot = snapshot;
    sessionWorkstationContextRuntime = runtime;
    sessionWorkstationContext = projected;
    return projected;
  }

  /** 一次构造 ABI150 交易 Presenter 请求；所有业务规则由 Rust committed handle 计算。 */
  SessionPresenterRequestV1 sessionPresenterRequest(CommittedSnapshotV1 snapshot) {
    SessionPresenterRequestV1 request = new SessionPresenterRequestV1();
    request.selectedInstrumentId = selectedInstrumentId;
    request.ticketSide = ticketSide == null ? "BUY" : ticketSide.name();
    request.ticketMode = ticketMode == null ? "MARKET" : ticketMode.name();
    request.ticketFinancing = ticketFinancing == null ? "CASH" : ticketFinancing.name();
    request.ticketMarginLeverageHalfUnits = ticketMarginLeverage.halfUnits();
    request.maximumMarginLeverageHalfUnits = tradingSettings.maximumMarginLeverageHalfUnits();
    try {
      request.ticketQuantityUnits = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
      request.hasTicketQuantity = true;
    } catch (IllegalArgumentException invalidQuantity) {
      request.ticketQuantityUnits = 0L;
      request.hasTicketQuantity = false;
    }
    try {
      request.conditionalPriceRaw = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft).raw();
      request.hasConditionalPrice = true;
    } catch (IllegalArgumentException invalidPrice) {
      request.conditionalPriceRaw = 0L;
      request.hasConditionalPrice = false;
    }
    request.orderTimeInForce = orderTimeInForce == null ? "GTC" : orderTimeInForce.name();
    request.positionClosePercentage = positionClosePercentageDraft;
    request.exitPlanMode = exitPlanMode == null ? "TAKE_PROFIT" : exitPlanMode.name();
    request.exitPlanTriggerBasis =
        exitPlanTriggerBasis == null ? "RETURN_PERCENT" : exitPlanTriggerBasis.name();
    try {
      request.exitPlanPercentBps = PLAYER_NUMERIC_INPUT.parsePercentBps(exitPlanPercentDraft);
    } catch (IllegalArgumentException invalidPercent) {
      request.exitPlanPercentBps = 0;
    }
    request.exitPlanTrailingDistanceBps = exitPlanTrailingDistanceBps;
    request.exitPlanDistanceBps = 0;
    request.exitPlanQuantityPercentage = exitPlanQuantityPercentage;
    request.stopTriggerDiscountBps = tradingSettings.stopTriggerDiscountBps().minorUnits();
    request.selectedOrderId = selectedOrderId;
    return request;
  }

  String sessionPresenterProjectionKey(CommittedSnapshotV1 snapshot) {
    SessionPresenterRequestV1 request = sessionPresenterRequest(snapshot);
    return snapshot.revisionKey()
        + "/"
        + snapshot.observation().sequence()
        + "/"
        + request.selectedInstrumentId
        + "/"
        + request.ticketSide
        + "/"
        + request.ticketMode
        + "/"
        + request.ticketFinancing
        + "/"
        + request.ticketMarginLeverageHalfUnits
        + "/"
        + request.maximumMarginLeverageHalfUnits
        + "/"
        + request.hasTicketQuantity
        + ":"
        + request.ticketQuantityUnits
        + "/"
        + request.hasConditionalPrice
        + ":"
        + request.conditionalPriceRaw
        + "/"
        + request.orderTimeInForce
        + "/"
        + request.positionClosePercentage
        + "/"
        + request.exitPlanMode
        + "/"
        + request.exitPlanTriggerBasis
        + "/"
        + request.exitPlanPercentBps
        + "/"
        + request.exitPlanTrailingDistanceBps
        + "/"
        + request.exitPlanQuantityPercentage
        + "/"
        + request.stopTriggerDiscountBps
        + "/"
        + (request.selectedOrderId == null ? "" : request.selectedOrderId);
  }

  SessionPresenterProjectionV1 sessionPresenterProjection(CommittedSnapshotV1 snapshot) {
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    String key = sessionPresenterProjectionKey(snapshot);
    if (sessionPresenterProjection != null
        && sessionPresenterProjectionSnapshot == snapshot
        && sessionPresenterProjectionRuntime == runtime
        && key.equals(sessionPresenterProjectionKey)) {
      return sessionPresenterProjection;
    }
    SessionPresenterProjectionV1 projected =
        invokeSessionPresenter(snapshot, sessionPresenterRequest(snapshot));
    if (projected == null) {
      projected = new SessionPresenterProjectionV1();
    }
    sessionPresenterProjectionSnapshot = snapshot;
    sessionPresenterProjectionRuntime = runtime;
    sessionPresenterProjectionKey = key;
    sessionPresenterProjection = projected;
    return projected;
  }

  SessionPresenterProjectionV1 invokeSessionPresenter(
      CommittedSnapshotV1 snapshot, SessionPresenterRequestV1 request) {
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (runtime == null) {
      return null;
    }
    try {
      return runtime.projectSessionPresenter(snapshot, request).orElse(null);
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("session presenter projection unavailable", failure);
      return null;
    }
  }

  List<CommittedPriceSampleV1> readPriceHistoryDirect(String instrumentId) {
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (!displayed.isPresent()) {
      directPriceHistorySnapshot = null;
      directPriceHistoryInstrumentId = null;
      directPriceHistoryCache = Collections.emptyList();
      return directPriceHistoryCache;
    }
    CommittedSnapshotV1 snapshot = displayed.get();
    if (snapshot == directPriceHistorySnapshot
        && instrumentId.equals(directPriceHistoryInstrumentId)) {
      return directPriceHistoryCache;
    }
    int ticksPerDay =
        selectedMarket(snapshot).map(market -> market.dayState().ticksPerDay()).orElse(2);
    int maximumSamples = Math.max(2, Math.min(256, ticksPerDay));
    directPriceHistorySnapshot = snapshot;
    directPriceHistoryInstrumentId = instrumentId;
    directPriceHistoryCache =
        readPriceHistoryResult(instrumentId, maximumSamples)
            .orElse(Collections.<CommittedPriceSampleV1>emptyList());
    return directPriceHistoryCache;
  }

  Optional<List<CommittedPriceSampleV1>> readPriceHistoryResult(
      String instrumentId, int maximumSamples) {
    Optional<TradingRuntimeSessionV1> runtime = displayRuntimeSession();
    if (!runtime.isPresent()) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          runtime
              .get()
              .readPriceHistory(
                  instrumentId,
                  Math.max(
                      1,
                      Math.min(
                          maximumSamples,
                          TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES))));
    } catch (RuntimeException | LinkageError failure) {
      return Optional.empty();
    }
  }

  static String compactInstrumentName(String value, int maximumCodePoints) {
    String text = value == null ? "" : value.trim();
    int length = text.codePointCount(0, text.length());
    if (length <= maximumCodePoints) {
      return text;
    }
    int end = text.offsetByCodePoints(0, Math.max(1, maximumCodePoints - 1));
    return text.substring(0, end) + "…";
  }

  boolean committedRuntimeChanged() {
    try {
      Optional<? extends TradingRuntimeSessionV1> runtime = runtimeProvider.read();
      if (!runtime.isPresent()) {
        committedRuntimeRevision = null;
        return runtimeSnapshot.isPresent();
      }
      Optional<String> latestRevision =
          runtime.get().committedRevisionKey(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      if (latestRevision.isPresent()) {
        String latest = latestRevision.get();
        boolean changed =
            !runtimeSnapshot.isPresent() || !Objects.equals(committedRuntimeRevision, latest);
        committedRuntimeRevision = latest;
        return changed;
      }
      committedRuntimeRevision = null;
      CommittedSnapshotV1 latest =
          runtime.get().readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      return !runtimeSnapshot.isPresent() || !latest.equals(runtimeSnapshot.get());
    } catch (RuntimeException | LinkageError failure) {
      // 读取失败必须进入可见错误状态，不能因为“没有变化”继续显示旧数据。
      return true;
    }
  }

  void logRuntimeDataChange(CommittedSnapshotV1 before, CommittedSnapshotV1 after) {
    if (after == null) {
      if (lastLoggedSnapshotSummary == null) {
        lastLoggedSnapshotSummary = "unavailable";
        logUiWarning("runtimeSnapshot unavailable", null);
      }
      return;
    }
    String summary = runtimeSnapshotSummary(after);
    if (Objects.equals(before, after) || summary.equals(lastLoggedSnapshotSummary)) {
      return;
    }
    lastLoggedSnapshotSummary = summary;
    logUiSummary("snapshot " + runtimeSnapshotSummary(before) + " -> " + summary);
    if (allMarksAreFallbackUnit(after)) {
      uiRuntimeLog.flush();
      TerminalUiDiagnosticBundle.capture(
          campaignDiagnostics,
          "ALL_MARKS_ONE",
          "all committed marks are 10000 raw with multiple markets",
          after,
          uiRuntimeLog.recentLines());
    }
    if (displaySettings.uiLoggingDetailed()) {
      logUiDetailed(
          "snapshotCounts markets="
              + after.markets().size()
              + " positions="
              + after.positionLots().size()
              + " orders="
              + after.activeOrders().size()
              + " fills="
              + after.account().recentFills().size());
    }
  }

  static boolean allMarksAreFallbackUnit(CommittedSnapshotV1 snapshot) {
    if (snapshot.markets().size() <= 1) {
      return false;
    }
    for (FillStagedCommitMarketStateV1 state : snapshot.markets().values()) {
      if (state.snapshot().cleanMark().raw() != 10_000L) {
        return false;
      }
    }
    return true;
  }

  String runtimeSnapshotSummary(CommittedSnapshotV1 snapshot) {
    if (snapshot == null) {
      return "none";
    }
    StringBuilder result = new StringBuilder();
    result.append("generation=").append(snapshot.observation().generationId().value());
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(snapshot);
    if (!market.isPresent()) {
      return result.append(" market=none").toString();
    }
    FillStagedCommitMarketStateV1 state = market.get();
    String instrumentId = state.snapshot().instrumentId();
    return result
        .append(" instrument=")
        .append(instrumentSectorCode(instrumentId))
        .append(" tick=")
        .append(state.snapshot().tick())
        .append(" mark=")
        .append(priceText(state.snapshot().cleanMark()))
        .append(" bid=")
        .append(priceText(state.snapshot().bid()))
        .append(" ask=")
        .append(priceText(state.snapshot().ask()))
        .append(" points=")
        .append(snapshot.recentCleanMarks(instrumentId).size())
        .append(" positions=")
        .append(snapshot.positionLots().size())
        .append(" orders=")
        .append(snapshot.activeOrders().size())
        .append(" fills=")
        .append(snapshot.account().recentFills().size())
        .toString();
  }

  boolean campaignTimePaused() {
    if (campaignPauseIntent != null) {
      return campaignPauseIntent.paused();
    }
    return Global.getSector() != null && Global.getSector().isPaused();
  }

  String campaignTimeControlLabel() {
    return campaignTimePaused()
        ? label("sxb.ui.workstation.resume", "Resume")
        : label("sxb.ui.workstation.pause", "Pause");
  }

  boolean economySnapshotVisible() {
    return navigation.current() == WorkspaceId.COMPANY_RESEARCH
        || navigation.current() == WorkspaceId.DIAGNOSTICS;
  }

  String companyCatalogMigrationFailureText(CompanyCatalogMigrationUiPort.FailureV1 failure) {
    switch (failure) {
      case NOT_PENDING:
        return label("sxb.ui.company_migration.failure_not_pending", "当前没有待确认迁移；没有写入新的存档代次。");
      case PLAN_CHANGED:
        return label(
            "sxb.ui.company_migration.failure_plan_changed", "预览后存档或目录已变化；本次未执行。请重新检查后再确认。");
      case CATALOG_ENTRY_MISSING:
        return label("sxb.ui.company_migration.missing_detail", "未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。");
      case SEALED_ARCHIVE:
        return label(
            "sxb.ui.company_migration.sealed_detail",
            "该存档已写入 sealed MARKET v5 且仍含旧身份；缺少可重建历史证据时不允许改写。");
      case UNSUPPORTED_SOURCE:
        return label("sxb.ui.company_migration.unsupported_detail", "当前来源版本不在可迁移范围内，未执行任何写入。");
      case RUNTIME_ACTIVE:
        return label(
            "sxb.ui.company_migration.failure_runtime_active", "当前仍有活动交易会话，无法覆盖确认；请保存并重新读档后再检查。");
      case SAVE_NOT_CONFIRMED:
        return label(
            "sxb.ui.company_migration.failure_save_not_confirmed",
            "保存契约未确认，本次迁移未发布；旧代次保持不变。请重新检查或读档后重试。");
      case RUNTIME_NOT_RESTORED:
        return label(
            "sxb.ui.company_migration.runtime_pending_detail", "新存档代次已确认；请重新打开终端或重新读档后再交易。");
      case APPLY_FAILED:
        return label("sxb.ui.company_migration.failure_apply", "迁移写入失败，未发布半成品；旧代次保持不变。请查看诊断日志后重试。");
      case UNAVAILABLE:
        return label(
            "sxb.ui.company_migration.failure_unavailable", "当前无法读取或确认迁移；未修改存档。请重新打开终端后再试。");
      case NONE:
      default:
        return "";
    }
  }

  static CompanyCatalogMigrationUiPort.PreviewV1 unavailableCompanyCatalogMigrationPreviewView() {
    return new CompanyCatalogMigrationUiPort.PreviewV1(
        CompanyCatalogMigrationUiPort.StateV1.UNAVAILABLE,
        CompanyCatalogMigrationUiPort.BlockReasonV1.NONE,
        "",
        0,
        0,
        0,
        0,
        0,
        java.util.Collections.<CompanyCatalogMigrationUiPort.TargetCompanyV1>emptyList());
  }

  List<SectorBreadthAccumulator> sectorBreadthRows(CommittedSnapshotV1 current) {
    List<SectorBreadthAccumulator> result = new ArrayList<SectorBreadthAccumulator>();
    for (TradingRuntimeSessionV1.SectorBreadthRowV1 row :
        sessionMarketProjection(current).sectorBreadthRows) {
      result.add(new SectorBreadthAccumulator(row));
    }
    return Collections.unmodifiableList(result);
  }

  List<String> sectorBreadthTickerPages(CommittedSnapshotV1 snapshot) {
    List<SectorBreadthAccumulator> rows = sectorBreadthRows(snapshot);
    if (rows.isEmpty()) {
      return Collections.emptyList();
    }
    List<String> items = new ArrayList<String>(rows.size());
    for (SectorBreadthAccumulator row : rows) {
      items.add(sectorBreadthItem(row));
    }
    // 布局阶段按头部实际可用宽度整项换行；一页展示全部行业，避免持续轮播看不出全貌。
    return Collections.singletonList(TradingNavigationViewV1.joinStatusItems(items));
  }

  /** 顶部行业表格项；每项包含玩家可读名称、涨跌文本和方向语义色。 */
  List<SectorBreadthTableViewV1.EntryV1> sectorBreadthTickerEntries(CommittedSnapshotV1 snapshot) {
    List<SectorBreadthAccumulator> rows = sectorBreadthRows(snapshot);
    List<String> orderedCoreNames = new ArrayList<String>(CORE_LISTED_SECTOR_IDS.length);
    for (String sectorId : CORE_LISTED_SECTOR_IDS) {
      orderedCoreNames.add(sectorDisplayName(sectorId));
    }
    return orderSectorBreadthEntries(rows, orderedCoreNames);
  }

  /** 先按核心行业排序，再追加真实返回的其他行业；没有上市公司行的核心行业不占位。 */
  static List<SectorBreadthTableViewV1.EntryV1> orderSectorBreadthEntries(
      List<SectorBreadthAccumulator> rows, List<String> orderedCoreNames) {
    Map<String, SectorBreadthAccumulator> remaining =
        new LinkedHashMap<String, SectorBreadthAccumulator>();
    for (SectorBreadthAccumulator row : rows) {
      remaining.put(row.name, row);
    }
    List<SectorBreadthTableViewV1.EntryV1> entries =
        new ArrayList<SectorBreadthTableViewV1.EntryV1>(rows.size());
    for (String displayName : orderedCoreNames) {
      SectorBreadthAccumulator row = remaining.remove(displayName);
      if (row != null) {
        entries.add(
            new SectorBreadthTableViewV1.EntryV1(
                displayName, sectorBreadthValue(row), sectorBreadthTone(row)));
      }
    }
    for (SectorBreadthAccumulator row : remaining.values()) {
      if (entries.size() >= MAX_VISIBLE_SECTOR_ENTRIES_V1) {
        break;
      }
      entries.add(
          new SectorBreadthTableViewV1.EntryV1(
              row.name, sectorBreadthValue(row), sectorBreadthTone(row)));
    }
    return Collections.unmodifiableList(entries);
  }

  static String sectorBreadthItem(SectorBreadthAccumulator sector) {
    return sector.name + " " + sectorBreadthValue(sector);
  }

  static String sectorBreadthValue(SectorBreadthAccumulator sector) {
    return sector.hasChange()
        ? String.format(Locale.ROOT, "%+.2f%%", sector.average() * 100d)
        : "--";
  }

  static SectorBreadthTableViewV1.ToneV1 sectorBreadthTone(SectorBreadthAccumulator sector) {
    if (!sector.hasChange()) {
      return SectorBreadthTableViewV1.ToneV1.MUTED;
    }
    if (sector.average() > 0d) {
      return SectorBreadthTableViewV1.ToneV1.POSITIVE;
    }
    if (sector.average() < 0d) {
      return SectorBreadthTableViewV1.ToneV1.NEGATIVE;
    }
    return SectorBreadthTableViewV1.ToneV1.TEXT;
  }

  List<String> companyInstrumentIds(CommittedSnapshotV1 current) {
    return new ArrayList<String>(sessionMarketProjection(current).companyInstrumentIds);
  }

  List<String> companySelectionKeys(CommittedSnapshotV1 current) {
    return new ArrayList<String>(sessionMarketProjection(current).companySelectionKeys);
  }

  List<CompanyCatalogEntryV1> companyCatalogCandidates(CommittedSnapshotV1 current) {
    List<CompanyCatalogEntryV1> result = new ArrayList<CompanyCatalogEntryV1>();
    for (String companyId : sessionMarketProjection(current).companyCatalogCandidateIds) {
      Optional<CompanyCatalogEntryV1> entry = companyCatalog.findByCompanyId(companyId);
      if (!entry.isPresent()) {
        throw new IllegalStateException("projected catalog candidate is missing: " + companyId);
      }
      CompanyCatalogEntryV1 candidate = entry.get();
      // 目录候选是展示层可见事实，只做后置契约观察，不在 UI 侧修复公司归属或改写列表。
      // 休眠占位行若漏到候选列表，会让未经营公司开局凭空出现；旧宽类行在已有语义行业
      // 条目时漏出，则会把回退公司当成第二家真实公司，必须留下可定位的稳定诊断码。
      if ("DORMANT".equalsIgnoreCase(candidate.runtimeState())) {
        SectorBourseDiagnosticLog.error(
            LOG,
            "SXB-CATALOG-DORMANT-CANDIDATE",
            "companyId="
                + candidate.companyId()
                + ";factionId="
                + candidate.factionId()
                + ";profileId="
                + candidate.profileId());
      }
      if (!candidate.profileId().startsWith("company.sector.")
          && hasSectorCatalogEntry(candidate.factionId(), candidate.categoryId())) {
        SectorBourseDiagnosticLog.error(
            LOG,
            "SXB-CATALOG-LEGACY-CANDIDATE",
            "companyId="
                + candidate.companyId()
                + ";factionId="
                + candidate.factionId()
                + ";profileId="
                + candidate.profileId());
      }
      result.add(candidate);
    }
    return result;
  }

  /** 判断同一势力、同一宽类是否已有语义行业目录行；仅用于候选可见性后置诊断。 */
  private boolean hasSectorCatalogEntry(String factionId, String categoryId) {
    for (CompanyCatalogEntryV1 entry : companyCatalog.entries()) {
      if (entry.profileId().startsWith("company.sector.")
          && entry.factionId().equalsIgnoreCase(factionId)
          && entry.categoryId().equalsIgnoreCase(categoryId)) {
        return true;
      }
    }
    return false;
  }

  Optional<CompanyCatalogEntryV1> selectedCatalogCompanyEntry() {
    return selectedCatalogCompanyId == null
        ? Optional.<CompanyCatalogEntryV1>empty()
        : companyCatalog.findByCompanyId(selectedCatalogCompanyId);
  }

  String catalogCompanyDisplayName(CompanyCatalogEntryV1 entry, String locale) {
    String baseName = entry.displayName(locale);
    if (!entry.displayNameOverride().isPresent()) {
      baseName =
          CompanyNameLocalePacksV1.resolve(
              entry.companyId(), locale, entry.chineseName(), entry.englishName());
    }
    return companyDisplayNames.resolve(entry.companyId(), locale, baseName);
  }

  static String companyInstrumentSelectionKey(String instrumentId) {
    return "instrument:" + instrumentId;
  }

  static String companyCatalogSelectionKey(String companyId) {
    return "catalog:" + companyId;
  }

  static boolean companySelectionIsActive(
      String key, String selectedInstrumentId, String selectedCatalogCompanyId) {
    if (key.startsWith("instrument:")) {
      return selectedCatalogCompanyId == null
          && key.substring("instrument:".length()).equals(selectedInstrumentId);
    }
    return key.substring("catalog:".length()).equals(selectedCatalogCompanyId);
  }

  String companySelectionStatusText(String key) {
    if (key.startsWith("instrument:")) {
      CompanyLifecycleStateV1 state =
          companyForInstrumentPresentation(key.substring("instrument:".length()));
      if (state == null) {
        return "";
      }
      // ACTIVE 只表示生命周期未停牌/退市，是否真正挂牌必须同时检查 listed 标志。
      if (state.instrumentLifecycle() == InstrumentLifecycle.ACTIVE && !state.listed()) {
        return productLabel("sxb.ui.company.catalog_not_listed", "未上市", "未上市");
      }
      return companyLifecycleShortText(state.instrumentLifecycle());
    }
    String companyId = key.substring("catalog:".length());
    return companyCatalog
        .findByCompanyId(companyId)
        .map(this::catalogCompanyShortStatusText)
        .orElse(productLabel("sxb.ui.company.catalog_not_listed", "未上市", "未上市"));
  }

  String companyLifecycleShortText(InstrumentLifecycle lifecycle) {
    switch (lifecycle) {
      case ACTIVE:
        return productLabel("sxb.ui.company.lifecycle.active_short", "上市", "上市");
      case SUSPENDED:
        return productLabel("sxb.ui.company.lifecycle.suspended_short", "停牌", "停牌");
      case DELIST_PENDING:
        return productLabel("sxb.ui.company.lifecycle.delisting_short", "退市", "退市");
      case SETTLED:
        return productLabel("sxb.ui.company.lifecycle.settled_short", "结算", "结算");
      default:
        throw new AssertionError("unreachable company lifecycle");
    }
  }

  /** 公司研究页的势力筛选值只来自当前已提交公司。 */
  List<String> companyFactionFilterIds(CommittedSnapshotV1 snapshot) {
    return new ArrayList<String>(sessionMarketProjection(snapshot).companyFactionFilterIds);
  }

  /** 公司研究页的行业筛选值与行情页状态分离。 */
  List<String> companyIndustryFilterIds(CommittedSnapshotV1 snapshot) {
    return new ArrayList<String>(sessionMarketProjection(snapshot).companyIndustryFilterIds);
  }

  String companyFactionFilterButtonText() {
    return productLabel("sxb.ui.market.filter.faction", "FAC", "势力");
  }

  String companyIndustryFilterButtonText() {
    return productLabel("sxb.ui.market.filter.industry", "IND", "行业");
  }

  String companyStatusFilterButtonText() {
    // 选中态由按钮的填充高亮和下方常驻摘要条共同表达；不再往按钮文案后追加星号，
    // 否则状态筛选与势力/行业筛选的标签风格不一致，英文下还会把按钮挤出省略。
    return productLabel("sxb.ui.column.status", "Status", "状态");
  }

  String companyFilterSummary() {
    CommittedSnapshotV1 snapshot = displaySnapshot().orElse(null);
    if (snapshot == null) {
      return "";
    }
    List<String> parts = new ArrayList<String>();
    for (TradingRuntimeSessionV1.FilterSummaryPartV1 part :
        sessionMarketProjection(snapshot).companyFilterSummaryParts) {
      switch (part.kind) {
        case "QUERY":
          parts.add(part.value);
          break;
        case "FACTION":
          parts.add(
              productLabel("sxb.ui.market.filter.faction", "FAC", "势力")
                  + " "
                  + factionDisplayName(part.value));
          break;
        case "INDUSTRY":
          parts.add(
              productLabel("sxb.ui.market.filter.industry", "IND", "行业")
                  + " "
                  + sectorDisplayName(part.value));
          break;
        case "STATUS":
          parts.add(
              productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
                  + " "
                  + companyLifecycleText(InstrumentLifecycle.valueOf(part.value)));
          break;
        default:
          throw new IllegalStateException("unknown company filter summary kind: " + part.kind);
      }
    }
    return String.join(" / ", parts);
  }

  boolean companyFiltersActive() {
    CommittedSnapshotV1 snapshot = displaySnapshot().orElse(null);
    return snapshot != null
        ? sessionMarketProjection(snapshot).companyFiltersActive
        : !companySearchState.query().trim().isEmpty()
            || companyFactionFilterId != null
            || companyIndustryFilterId != null
            || companyStatusFilter != null;
  }

  int marketScreenerPageCount(CommittedSnapshotV1 snapshot, int viewWidth, int viewHeight) {
    SessionMarketProjectionV1 projection = sessionMarketProjection(snapshot);
    if (marketScreenerMode != MarketScreenerContentV1.ViewV1.LIST) {
      // 热力图全量投影到一个纵向滚动视图，翻页状态只属于列表模式。
      return 1;
    }
    int size = projection.screenerFilteredIds.size();
    int capacity = MarketScreenerViewV1.listPageCapacity(viewHeight);
    return Math.max(1, (size + Math.max(1, capacity) - 1) / Math.max(1, capacity));
  }

  List<String> marketScreenerFilteredIds(CommittedSnapshotV1 snapshot, List<String> universe) {
    if (snapshot == null || universe == null || universe.isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> allowed =
        new LinkedHashSet<String>(sessionMarketProjection(snapshot).screenerFilteredIds);
    List<String> result = new ArrayList<String>();
    for (String instrumentId : universe) {
      if (allowed.contains(instrumentId)) {
        result.add(instrumentId);
      }
    }
    return result;
  }

  /**
   * 返回当前市场投影里有公司的全部行业标识，供公司热力图行业筛选浮窗使用。
   *
   * <p>顺序沿用 Rust 行业聚合的稳定顺序；这里只收集标识，不重建行业名称或统计值，选项文案仍由 {@link #marketSectorDisplayName(String)}
   * 统一本地化。空快照返回空列表，不触发回退行业。
   */
  List<String> marketSectorFilterIds(CommittedSnapshotV1 snapshot) {
    if (snapshot == null) {
      return Collections.emptyList();
    }
    List<String> ids = new ArrayList<String>();
    Set<String> seen = new LinkedHashSet<String>();
    for (TradingRuntimeSessionV1.SectorAggregateV1 aggregate :
        sessionMarketProjection(snapshot).sectorAggregates) {
      if (aggregate != null && aggregate.sectorId != null && seen.add(aggregate.sectorId)) {
        ids.add(aggregate.sectorId);
      }
    }
    return ids;
  }

  List<MarketScreenerContentV1.RowV1> marketScreenerRows(
      CommittedSnapshotV1 snapshot, List<String> ids) {
    if (ids.isEmpty()) {
      return Collections.emptyList();
    }
    SessionMarketProjectionV1 projection = sessionMarketProjection(snapshot);
    List<MarketScreenerContentV1.RowV1> rows =
        new ArrayList<MarketScreenerContentV1.RowV1>(ids.size());
    for (String instrumentId : ids) {
      TradingRuntimeSessionV1.ScreenerRowV1 projected =
          projection.screenerRowsById.get(instrumentId);
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      String name = instrumentDisplayName(instrumentId);
      int nameColor = companyNameColor(instrumentId);
      String sector = instrumentSectorName(instrumentId);
      if (market == null || projected == null) {
        rows.add(
            new MarketScreenerContentV1.RowV1(
                instrumentId,
                Arrays.asList(
                    name, sector, "-", label("sxb.ui.market.return.failed", "读取失败"), "-", "-"),
                MarketScreenerContentV1.ToneV1.MUTED,
                0,
                name,
                nameColor));
        continue;
      }
      ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
      String status = instrumentStatusText(market.instrumentStatus());
      if (projected.held) {
        status += " · " + label("sxb.ui.asset.positions", "持仓");
      }
      if (projected.activeOrder) {
        status += " · " + label("sxb.ui.orders.section", "委托");
      }
      String marketCap =
          !projected.hasCompany
              ? "-"
              : projected.hasMarketCapMinorUnits
                  ? money(projected.marketCapMinorUnits)
                  : label("sxb.ui.company.not_available", "N/A");
      rows.add(
          new MarketScreenerContentV1.RowV1(
              instrumentId,
              Arrays.asList(
                  name,
                  sector,
                  priceText(market.snapshot().cleanMark()),
                  marketReturnText(summary),
                  marketCap,
                  status),
              screenerTone(projected.tone),
              0,
              name,
              nameColor));
    }
    return rows;
  }

  List<MarketSectorAggregate> marketSectorAggregates(
      CommittedSnapshotV1 snapshot, List<String> ids) {
    if (ids == null || ids.isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> selectedSectors = new TreeSet<String>();
    for (String instrumentId : ids) {
      selectedSectors.add(instrumentSectorKey(instrumentId));
    }
    List<MarketSectorAggregate> result = new ArrayList<MarketSectorAggregate>();
    for (TradingRuntimeSessionV1.SectorAggregateV1 value :
        sessionMarketProjection(snapshot).sectorAggregates) {
      if (selectedSectors.isEmpty() || selectedSectors.contains(value.sectorId)) {
        result.add(new MarketSectorAggregate(value));
      }
    }
    return result;
  }

  List<MarketScreenerContentV1.HeatmapTileV1> marketSectorHeatTiles(
      List<MarketSectorAggregate> aggregates) {
    return marketSectorHeatTiles(aggregates, Collections.<String, Double>emptyMap());
  }

  /**
   * 按当前筛选公司汇集行业树图面积权重。
   *
   * <p>权重只用于 UI 树图面积：优先使用 Rust 投影的市值，缺失市值时退化为 1， 用 double 累加避免多 Mod 大市值相加溢出；不会改写任何业务聚合值。
   */
  Map<String, Double> marketSectorHeatWeights(CommittedSnapshotV1 snapshot, List<String> ids) {
    if (snapshot == null || ids == null || ids.isEmpty()) {
      return Collections.emptyMap();
    }
    SessionMarketProjectionV1 projection = sessionMarketProjection(snapshot);
    marketHeatmapWeightProfile.enterGameDay(snapshot.observation().dayId());
    Map<String, Double> weights = new LinkedHashMap<String, Double>();
    for (String instrumentId : ids) {
      TradingRuntimeSessionV1.ScreenerRowV1 projected =
          projection.screenerRowsById.get(instrumentId);
      double weight =
          projected != null
                  && projected.hasMarketCapMinorUnits
                  && projected.marketCapMinorUnits > 0L
              ? (double) projected.marketCapMinorUnits
              : 1d;
      // 行业面积只汇总各公司当月冻结权重；区间收益、涨跌色和领涨公司仍来自当前快照。
      weight = marketHeatmapWeightProfile.companyWeight(instrumentId, weight);
      String sectorId = instrumentSectorKey(instrumentId);
      weights.put(sectorId, weights.getOrDefault(sectorId, 0d) + weight);
    }
    return Collections.unmodifiableMap(weights);
  }

  List<MarketScreenerContentV1.HeatmapTileV1> marketSectorHeatTiles(
      List<MarketSectorAggregate> aggregates, Map<String, Double> weights) {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(aggregates.size());
    for (MarketSectorAggregate aggregate : aggregates) {
      tiles.add(
          new MarketScreenerContentV1.HeatmapTileV1(
              aggregate.sectorId,
              aggregate.name,
              aggregate.returnText(),
              aggregate.breadthText(),
              aggregate.leaderText(),
              MarketScreenerContentV1.heatmapTone(aggregate.tone()),
              aggregate.intensity(),
              aggregate.sectorId.equals(marketSectorFilter),
              aggregate.leaderName(),
              aggregate.leaderColorArgb(),
              weights.getOrDefault(aggregate.sectorId, 1d)));
    }
    return tiles;
  }

  /**
   * 把当前筛选后的真实公司行投影为紧凑热力块。
   *
   * <p>每块只携带公司名与周期涨跌幅；实现强度沿用 Rust 行业热度的 6% 归一化， 行业/家数/领涨等说明保留在下方排行表和右侧检查器，不塞进色块。
   */
  List<MarketScreenerContentV1.HeatmapTileV1> marketCompanyHeatTiles(
      CommittedSnapshotV1 snapshot, List<String> ids) {
    if (snapshot == null || ids == null || ids.isEmpty()) {
      return Collections.emptyList();
    }
    SessionMarketProjectionV1 projection = sessionMarketProjection(snapshot);
    marketHeatmapWeightProfile.enterGameDay(snapshot.observation().dayId());
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(ids.size());
    for (String instrumentId : ids) {
      TradingRuntimeSessionV1.ScreenerRowV1 projected =
          projection.screenerRowsById.get(instrumentId);
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      String name = instrumentDisplayName(instrumentId);
      String returnText;
      MarketScreenerContentV1.ToneV1 tone;
      float intensity;
      double weight;
      if (projected == null || market == null) {
        returnText = label("sxb.ui.market.return.failed", "读取失败");
        tone = MarketScreenerContentV1.ToneV1.MUTED;
        intensity = 0f;
        weight = 1d;
      } else {
        ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
        returnText = marketReturnText(summary);
        tone = screenerTone(projected.tone);
        intensity =
            projected.hasChangePpm
                ? (float) Math.min(1d, Math.abs((double) projected.changePpm) / 60_000d)
                : 0f;
        weight =
            projected.hasMarketCapMinorUnits && projected.marketCapMinorUnits > 0L
                ? (double) projected.marketCapMinorUnits
                : 1d;
      }
      // 面积权重按月冻结；同月后续快照仍刷新名称、涨跌幅、强度和选中态，但不会重复重排面积。
      weight = marketHeatmapWeightProfile.companyWeight(instrumentId, weight);
      tiles.add(
          new MarketScreenerContentV1.HeatmapTileV1(
              instrumentId,
              name,
              returnText,
              "",
              "",
              MarketScreenerContentV1.heatmapTone(tone),
              intensity,
              instrumentId.equals(selectedInstrumentId),
              "",
              0,
              weight));
    }
    return tiles;
  }

  List<MarketScreenerContentV1.RowV1> marketSectorRankingRows(
      List<MarketSectorAggregate> aggregates) {
    List<MarketScreenerContentV1.RowV1> rows =
        new ArrayList<MarketScreenerContentV1.RowV1>(aggregates.size());
    for (MarketSectorAggregate aggregate : aggregates) {
      rows.add(
          new MarketScreenerContentV1.RowV1(
              "sector:" + aggregate.sectorId,
              Arrays.asList(
                  aggregate.name,
                  aggregate.returnText(),
                  aggregate.breadthText(),
                  aggregate.leaderText()),
              aggregate.tone(),
              aggregate.leaderName().isEmpty() ? -1 : 3,
              aggregate.leaderName(),
              aggregate.leaderColorArgb()));
    }
    return rows;
  }

  ReadOnlyDataContentV1.ToneV1 marketReturnContentTone(
      CommittedSnapshotV1 snapshot, String instrumentId, boolean session) {
    TradingRuntimeSessionV1.MarketReturnViewV1 value =
        sessionMarketProjection(snapshot).marketReturnsById.get(instrumentId);
    if (value == null) {
      return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
    String tone = session ? value.sessionTone : value.tone;
    if ("POSITIVE".equals(tone)) {
      return ReadOnlyDataContentV1.ToneV1.POSITIVE;
    }
    if ("NEGATIVE".equals(tone)) {
      return ReadOnlyDataContentV1.ToneV1.NEGATIVE;
    }
    if ("TEXT".equals(tone)) {
      return ReadOnlyDataContentV1.ToneV1.TEXT;
    }
    return ReadOnlyDataContentV1.ToneV1.MUTED;
  }

  List<String> marketIdsForWatchlist(CommittedSnapshotV1 snapshot) {
    // 自选集合必须保持完整；行数和翻页由 retained 视口组件决定，不能在这里截断数据。
    return sortedMarketIdsForActiveFilter(snapshot);
  }

  List<String> sortedMarketIdsForActiveFilter(CommittedSnapshotV1 snapshot) {
    return new ArrayList<String>(sessionMarketProjection(snapshot).sortedMarketIds);
  }

  Set<String> heldInstrumentIds(CommittedSnapshotV1 snapshot) {
    return new TreeSet<String>(sessionMarketProjection(snapshot).heldInstrumentIds);
  }

  /** 自选默认空列表；只在玩家明确添加时写入，避免新档自动灌入公司列表。 */
  void ensureWatchlistInitialized() {
    if (watchlistInitialized) {
      return;
    }
    watchlistInitialized = true;
  }

  static Set<String> decodeWatchlistPreference(String raw) {
    Set<String> decoded = new LinkedHashSet<String>();
    if (raw == null || raw.isEmpty()) {
      return decoded;
    }
    for (String instrumentId : raw.split("\\n")) {
      if (!instrumentId.isEmpty()) {
        decoded.add(instrumentId);
      }
    }
    return decoded;
  }

  static String encodeWatchlistPreference(Set<String> instrumentIds) {
    return String.join("\n", new TreeSet<String>(instrumentIds));
  }

  String assetFilterText(AssetFilter filter) {
    switch (filter) {
      case WATCHLIST:
        return label("sxb.ui.asset.watchlist", "自选");
      case STOCKS:
        return label("sxb.ui.asset.stocks", "股票");
      case POSITIONS:
        return label("sxb.ui.asset.positions", "持仓");
      default:
        throw new AssertionError("unreachable asset filter");
    }
  }

  boolean isAssetFilterVisible(AssetFilter filter) {
    return filter != AssetFilter.FUTURES;
  }

  AssetFilter stockOnlyAssetFilter(AssetFilter requested) {
    return isAssetFilterVisible(requested) ? requested : AssetFilter.STOCKS;
  }

  String marketSortText(MarketSort sort) {
    switch (sort) {
      case CHANGE:
        return label("sxb.ui.sort.change", "涨跌");
      case MARKET_CAP:
        return label("sxb.ui.sort.market_cap", "市值");
      default:
        throw new AssertionError("unreachable market sort");
    }
  }

  /**
   * 统一返回周期按钮与行情列头使用的短标签。
   *
   * <p>“开局至今”不写成含糊的“至今”，避免与“今年至今（YTD）”混淆；底层 Rust 投影按最早已提交价格计算，因此后上市公司的起点自然是其首个市场价格。
   */
  String marketPerformancePeriodText(MarketPerformancePeriodV1 period) {
    switch (period) {
      case WEEK:
        return label("sxb.ui.market.period.week", "周涨跌");
      case MONTH:
        return label("sxb.ui.market.period.month", "月涨跌");
      case QUARTER:
        return label("sxb.ui.market.period.quarter", "3月涨跌");
      case HALF_YEAR:
        return label("sxb.ui.market.period.half_year", "半年涨跌");
      case YEAR:
        return label("sxb.ui.market.period.year", "1年涨跌");
      case THREE_YEAR:
        return label("sxb.ui.market.period.three_year", "3年涨跌");
      case SINCE_START:
        return label("sxb.ui.market.period.since_start", "开局至今");
      default:
        throw new AssertionError("unreachable market performance period");
    }
  }

  String assetFilterEmptyText() {
    switch (assetFilter) {
      case WATCHLIST:
        return label("sxb.ui.asset.empty.watchlist", "自选列表为空。");
      case POSITIONS:
        return label("sxb.ui.asset.empty.positions", "当前没有持仓。");
      case STOCKS:
      default:
        return label("sxb.ui.order.no_market", "当前没有可交易市场。");
    }
  }

  /** 账户主区以持仓表为主，底部再显示有界的风险摘要，而不是把全部域拼接成一段文字。 */
  void ensureCompanyResearchSelection() {
    String key = selectedCompanyResearchKey();
    if (key.equals(companyResearchSelectionKey)) {
      return;
    }
    companyResearchSelectionKey = key;
    companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
    companyNewsPage = 0;
    companyNewsFilter = CompanyResearchContentV1.NewsCategoryV1.ALL;
    companyNewsDetailRowId = "";
  }

  String selectedCompanyResearchKey() {
    Optional<CompanyCatalogEntryV1> catalog = selectedCatalogCompanyEntry();
    if (catalog.isPresent()) {
      return "catalog:" + catalog.get().companyId();
    }
    if (!displaySnapshot().isPresent()) {
      return "";
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(displaySnapshot().get());
    if (!selected.isPresent()) {
      return "";
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null
        ? "instrument:" + instrumentId
        : "company:" + company.identity().companyId();
  }

  Optional<CompanyValuationReadViewV1.SignalBalanceV1> companySignalBalanceForDisplay(
      FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    return companyValuationForDisplay(instrumentId, market)
        .map(CompanyValuationReadViewV1::signalBalance);
  }

  Optional<CompanyValuationReadViewV1> companyValuationForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    if (instrumentId == null || instrumentId.isEmpty() || market == null) {
      return Optional.empty();
    }
    Optional<EconomyCompanyProjectionV1> projectionOptional =
        companyFinancialProjectionForInstrument(instrumentId, market.snapshot().dayId());
    if (!projectionOptional.isPresent()) {
      return Optional.empty();
    }
    IndustryDisruptionProjectionV1 disruption =
        companyDisruptionProjectionByInstrument.get(instrumentId);
    Optional<TradingRuntimeSessionV1> runtimeOptional = displayRuntimeSession();
    OptionalLong shares = frozenSharesOutstandingUnits();
    Optional<CampaignStartConfigurationV1> configuration =
        SectorBourseModPlugin.campaignStartConfiguration();
    CommittedSnapshotV1 snapshot = displaySnapshot().orElse(null);
    if (disruption == null
        || !runtimeOptional.isPresent()
        || !shares.isPresent()
        || !configuration.isPresent()
        || snapshot == null) {
      return Optional.empty();
    }
    Price current = market.snapshot().cleanMark();
    TradingRuntimeSessionV1 runtime = runtimeOptional.get();
    if (snapshot == companyValuationSnapshot
        && runtime == companyValuationRuntime
        && instrumentId.equals(companyValuationInstrumentId)
        && current.equals(companyValuationCurrentPrice)) {
      return companyValuationCache;
    }
    try {
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy =
          StarsectorCampaignStartSettings.resolveValuationPolicy(configuration.get());
      CompanyValuationQueryV1 query =
          new CompanyValuationQueryV1(
              projectionOptional.get(),
              disruption,
              snapshot.observation().dayId(),
              market.participantContext().isPresent()
                  ? market.participantContext().get().sourceSignals()
                  : Collections.<PublicMarketSignalV1>emptyList(),
              shares.getAsLong(),
              valuationPolicy.getMinimumMarketCapCredits(),
              valuationPolicy.getMaximumMarketCapCredits(),
              projectionOptional.get().instrument().instrumentSpec().tickSize(),
              current);
      Optional<CompanyValuationReadViewV1> result = runtime.companyValuation(query);
      companyValuationSnapshot = snapshot;
      companyValuationRuntime = runtime;
      companyValuationInstrumentId = instrumentId;
      companyValuationCurrentPrice = current;
      companyValuationCache = result;
      return result;
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("company valuation unavailable", failure);
      clearCompanyValuationCache();
      return Optional.empty();
    }
  }

  Optional<CompanyValuationGapReadViewV1> companyValuationGapForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1> valuation =
        companyValuationForDisplay(instrumentId, market);
    return valuation.isPresent()
        ? valuation.get().valuationGap()
        : Optional.<CompanyValuationGapReadViewV1>empty();
  }

  void clearCompanyValuationCache() {
    companyValuationSnapshot = null;
    companyValuationRuntime = null;
    companyValuationInstrumentId = null;
    companyValuationCurrentPrice = null;
    companyValuationCache = Optional.empty();
  }

  String riskStateText(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent()) {
      return riskUnavailableReasonText(Optional.<StockRiskReasonCodeV1>empty());
    }
    if (snapshot.riskResult().get().snapshot().isPresent()) {
      return riskStatusText(snapshot.riskResult().get().snapshot().get().status());
    }
    return riskUnavailableReasonText(snapshot.riskResult().get().reasonCode());
  }

  static PriceChartViewportPresetV1.RangeV1 chartRangeForOption(String presetId) {
    if (OPTION_CHART_RANGE_ALL.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.ALL;
    }
    if (OPTION_CHART_RANGE_1M.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.ONE_MONTH;
    }
    if (OPTION_CHART_RANGE_3M.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.THREE_MONTHS;
    }
    if (OPTION_CHART_RANGE_1Y.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.ONE_YEAR;
    }
    return PriceChartViewportPresetV1.RangeV1.ALL;
  }

  /**
   * 查询不受当前输入草稿影响的最大可买整手数。
   *
   * <p>容量由 Rust ABI150 在同一 committed handle 内按当前票据与风险快照计算。
   */
  long marginMaximumBuyQuantity(CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
    Objects.requireNonNull(market, "market");
    return sessionPresenterProjection(current).ticketMaximumMarginBuyQuantityUnits;
  }

  String positionClosePercentageText() {
    return label("sxb.ui.position.close_percentage", "平仓比例")
        + " "
        + positionClosePercentageDraft
        + "%";
  }

  String positionCloseQuantityText() {
    long quantity = positionCloseQuantityAt(positionClosePercentageDraft);
    return label("sxb.ui.position.close_quantity", "可平")
        + " "
        + (quantity <= 0L ? "-" : Long.toString(quantity))
        + " "
        + label("sxb.ui.position.shares", "股");
  }

  long positionCloseQuantityAt(int percentage) {
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      return 0L;
    }
    CommittedSnapshotV1 snapshot = runtimeSnapshot.get();
    if (percentage == positionClosePercentageDraft) {
      return sessionPresenterProjection(snapshot).positionCloseQuantityUnits;
    }
    SessionPresenterRequestV1 request = sessionPresenterRequest(snapshot);
    request.positionClosePercentage = percentage;
    SessionPresenterProjectionV1 projected = invokeSessionPresenter(snapshot, request);
    return projected == null ? 0L : projected.positionCloseQuantityUnits;
  }

  static String marginLeverageText(MarginLeverageV1 leverage) {
    return leverage.toString();
  }

  /** 滑杆拖动只做与 Rust 相同的本地范围夹取，避免每个指针事件同步穿透 JNI。 */
  static int clampTicketMarginLeverageHalfUnitsLocally(int selected, int configuredMaximum) {
    int maximum = Math.max(MarginLeverageV1.MIN_HALF_UNITS, configuredMaximum);
    return Math.max(MarginLeverageV1.MIN_HALF_UNITS, Math.min(maximum, selected));
  }

  MarginLeverageV1 effectiveTicketMarginLeverage() {
    long halfUnits =
        runtimeSnapshot.isPresent()
            ? sessionPresenterProjection(runtimeSnapshot.get())
                .ticketEffectiveMarginLeverageHalfUnits
            : 0L;
    if (halfUnits < MarginLeverageV1.MIN_HALF_UNITS
        || halfUnits > MarginLeverageV1.MAX_HALF_UNITS) {
      return MarginLeverageV1.ofHalfUnits(
          clampTicketMarginLeverageHalfUnitsLocally(
              ticketMarginLeverage.halfUnits(), tradingSettings.maximumMarginLeverageHalfUnits()));
    }
    return MarginLeverageV1.ofHalfUnits((int) halfUnits);
  }

  String signedPercent(long ppm) {
    return String.format(Locale.ROOT, "%+.2f%%", ppm / 10_000d);
  }

  String marketReturnText(ViewV1 summary) {
    switch (summary.status()) {
      case AVAILABLE:
        return signedPercent(summary.changePpm());
      case INSUFFICIENT_HISTORY:
        return label("sxb.ui.market.return.pending", "Pending history");
      case HISTORY_UNAVAILABLE:
        return label("sxb.ui.market.return.failed", "History unavailable");
      default:
        throw new AssertionError("unreachable market return status");
    }
  }

  Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(CommittedSnapshotV1 snapshot) {
    Optional<TradingRuntimeSessionV1> runtimeOptional = displayRuntimeSession();
    TradingRuntimeSessionV1 runtime = runtimeOptional.orElse(null);
    if (riskProjectionCache != null
        && riskProjectionSnapshot == snapshot
        && riskProjectionRuntime == runtime
        && Objects.equals(riskProjectionInstrumentId, selectedInstrumentId)) {
      return Optional.of(riskProjectionCache);
    }
    if (!runtimeOptional.isPresent()) {
      clearRiskAccountProjectionCache();
      return Optional.empty();
    }
    try {
      Optional<RiskAccountProjectionReadViewV1> projected =
          runtimeOptional
              .get()
              .riskAccountProjection(
                  StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID, selectedInstrumentId);
      if (!projected.isPresent()) {
        clearRiskAccountProjectionCache();
        return Optional.empty();
      }
      riskProjectionCache = projected.get();
      riskProjectionSnapshot = snapshot;
      riskProjectionRuntime = runtime;
      riskProjectionInstrumentId = selectedInstrumentId;
      return projected;
    } catch (RuntimeException failure) {
      logUiDetailed(
          "risk account projection failed for "
              + selectedInstrumentId
              + ": "
              + failure.getClass().getSimpleName());
      clearRiskAccountProjectionCache();
      return Optional.empty();
    }
  }

  void clearRiskAccountProjectionCache() {
    riskProjectionCache = null;
    riskProjectionSnapshot = null;
    riskProjectionRuntime = null;
    riskProjectionInstrumentId = null;
  }

  String riskEventLine(RiskEventTimelineViewV1.EventV1 event) {
    StringBuilder line = new StringBuilder();
    line.append(label("sxb.ui.orders.fill_tick", "Market point"))
        .append(' ')
        .append(event.tick())
        .append("   ")
        .append(riskEventKindText(event.kind()))
        .append("   ")
        .append(riskEventSeverityText(event.severity()))
        .append("   ")
        .append(PlayerFacingCopyV1.riskEventSummary(event, this::productLabel));
    if (event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET) {
      line.append("   ").append(instrumentDisplayName(event.detail()));
    }
    return line.toString();
  }

  String riskEventKindText(RiskEventTimelineViewV1.EventKindV1 kind) {
    switch (kind) {
      case RISK:
        return productLabel("sxb.ui.risk.timeline.kind.risk", "RISK", "风险");
      case MARKET:
        return productLabel("sxb.ui.risk.timeline.kind.market", "MARKET", "市场");
      case ORDER:
        return productLabel("sxb.ui.risk.timeline.kind.order", "ORDER", "订单");
      default:
        return productLabel("sxb.ui.risk.timeline.kind.unknown", "UNKNOWN", "未知");
    }
  }

  String riskEventSeverityText(RiskEventTimelineViewV1.SeverityV1 severity) {
    switch (severity) {
      case INFO:
        return productLabel("sxb.ui.risk.timeline.severity.info", "INFO", "信息");
      case WARNING:
        return productLabel("sxb.ui.risk.timeline.severity.warning", "WARNING", "警告");
      case CRITICAL:
        return productLabel("sxb.ui.risk.timeline.severity.critical", "CRITICAL", "严重");
      default:
        return productLabel("sxb.ui.risk.timeline.severity.unknown", "UNKNOWN", "未知");
    }
  }

  String diagnosticMarketStatusSummary(CommittedSnapshotV1 snapshot) {
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(snapshot);
    return label("sxb.ui.company.lifecycle.active_short", "LISTED")
        + " "
        + projected.diagnosticActiveMarketCount
        + "   "
        + label("sxb.ui.company.lifecycle.suspended_short", "HALT")
        + " "
        + projected.diagnosticSuspendedMarketCount
        + "   "
        + label("sxb.ui.company.lifecycle.delisting_short", "DELIST")
        + " "
        + projected.diagnosticDelistingMarketCount
        + "   "
        + label("sxb.ui.company.lifecycle.settled_short", "DONE")
        + " "
        + projected.diagnosticSettledMarketCount
        + "   "
        + label("sxb.ui.diagnostic.other", "OTHER")
        + " "
        + projected.diagnosticOtherMarketCount;
  }

  String workstationTradingLine() {
    if (!displaySnapshot().isPresent()) {
      return workstationDataStateText();
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    String totalLiabilitiesText = "-";
    String availableMarginText = "-";
    if (current.riskResult().isPresent() && current.riskResult().get().snapshot().isPresent()) {
      StockRiskSnapshotV1 risk = current.riskResult().get().snapshot().get();
      try {
        totalLiabilitiesText =
            money(
                Math.addExact(
                    Math.addExact(risk.loan().minorUnits(), risk.debt().minorUnits()),
                    risk.payable().minorUnits()));
      } catch (ArithmeticException ignored) {
        totalLiabilitiesText = "-";
      }
      availableMarginText = money(risk.availableMargin().minorUnits());
    }
    return label("sxb.ui.runtime.total_liabilities", "Total liabilities")
        + " "
        + totalLiabilitiesText
        + "   "
        + label("sxb.ui.runtime.available_margin", "Available margin")
        + " "
        + availableMarginText;
  }

  String persistenceStateText(PersistenceStatusSummaryV1 status) {
    return status.writeAllowed()
        ? label("sxb.ui.status.writable", "Writable")
        : label("sxb.ui.status.read_only", "Read-only");
  }

  String workstationDataStateText() {
    if (isRuntimeViewStale()) {
      return label("sxb.ui.status.data_stale", "STALE");
    }
    return displaySnapshot().isPresent()
        ? label("sxb.ui.status.data_committed", "COMMITTED")
        : label("sxb.ui.status.data_unavailable", "UNAVAILABLE");
  }

  String instrumentDisplayName(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company != null) {
      String faction = factionDisplayName(company.identity().factionId());
      String normalizedSector = company.identity().normalizedSector();
      String sector = sectorDisplayName(normalizedSector);
      String fallback =
          sector
              + " "
              + label("sxb.ui.company.entity_suffix", "Industrial Group")
              + " · "
              + faction;
      String displayNameKey = company.identity().displayNameKey();
      String defaultDisplayName =
          displayNameKey.startsWith("sxb.") ? label(displayNameKey, fallback) : fallback;
      String categoryId = CompanyCategoryResolverV1.resolve(normalizedSector);
      Optional<CompanyCatalogEntryV1> catalogEntry =
          companyCatalog.findByCompanyId(company.identity().companyId());
      if (!catalogEntry.isPresent()) {
        catalogEntry =
            companyCatalog.findForSector(
                company.identity().factionId(), categoryId, normalizedSector);
      }
      String catalogDisplayName =
          catalogEntry.isPresent()
              ? catalogCompanyDisplayName(catalogEntry.get(), localization.requestedLocale())
              : defaultDisplayName;
      return companyDisplayNames.resolve(
          company.identity().companyId(), localization.requestedLocale(), catalogDisplayName);
    }
    return label("sxb.ui.workstation.unlisted_company", "Unclassified listed company");
  }

  /** 解析当前公司名文本色；玩家势力走显示设置预设，其余取本次 FactionAPI 观察色。 */
  int companyNameColor(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null
        ? TradingWorkstationPaletteV1.TEXT
        : companyNameColorForFaction(company.identity().factionId());
  }

  /** 解析未上市目录公司的名称颜色。 */
  int catalogCompanyNameColor(CompanyCatalogEntryV1 entry) {
    return entry == null
        ? TradingWorkstationPaletteV1.TEXT
        : companyNameColorForFaction(entry.factionId());
  }

  int companyNameColorForFaction(String factionId) {
    Map<String, Integer> runtimeColors =
        snapshot.isPresent()
            ? snapshot.get().factionColorsById()
            : Collections.<String, Integer>emptyMap();
    return CompanyNameColorV1.resolve(
        factionId,
        runtimeColors,
        displaySettings.playerFactionColorPreset(),
        TradingWorkstationPaletteV1.TEXT);
  }

  String instrumentSectorName(String instrumentId) {
    return marketSectorDisplayName(instrumentSectorKey(instrumentId));
  }

  String instrumentSectorKey(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null ? "SXB" : company.identity().normalizedSector();
  }

  String marketSectorDisplayName(String sectorId) {
    if (sectorId == null || sectorId.isEmpty() || "SXB".equalsIgnoreCase(sectorId)) {
      return label("sxb.ui.sector.unclassified", "未分类");
    }
    return sectorDisplayName(sectorId);
  }

  /** 详情票据标题只在该页追加行业与代表商品，不改变目录正式显示名。 */
  String instrumentBusinessTitle(String instrumentId) {
    String name = instrumentDisplayName(instrumentId);
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return name;
    }
    String sector = sectorDisplayName(company.identity().normalizedSector());
    String commodities = classifiedCommodityText(company, instrumentId, 2);
    return commodities.isEmpty()
        ? name + " - " + sector
        : name + " - " + sector + " - " + commodities;
  }

  String companyIndustrySupplyText(
      CompanyLifecycleStateV1 company, String instrumentId, int maximumCommodities) {
    String sector = marketSectorDisplayName(company.identity().normalizedSector());
    String supply;
    if (!snapshot.isPresent()) {
      supply =
          label(
              "sxb.ui.company.supply_unavailable", "Current market observations are unavailable.");
    } else {
      String commodities =
          classifiedCommoditySummary(company, instrumentId, maximumCommodities, true);
      supply =
          commodities.isEmpty()
              ? label("sxb.ui.company.supply_none", "No legal supplied goods were identified.")
              : commodities;
    }
    return label("sxb.ui.company.industry", "INDUSTRY")
        + " "
        + sector
        + "   "
        + label("sxb.ui.company.supply_commodities", "PRIMARY SUPPLIED GOODS")
        + " "
        + supply;
  }

  String classifiedCommodityText(
      CompanyLifecycleStateV1 company, String instrumentId, int maximumCommodities) {
    return classifiedCommoditySummary(company, instrumentId, maximumCommodities, false);
  }

  String classifiedCommoditySummary(
      CompanyLifecycleStateV1 company,
      String instrumentId,
      int maximumCommodities,
      boolean includeRemaining) {
    if (!snapshot.isPresent() || !runtimeSnapshot.isPresent() || maximumCommodities <= 0) {
      return "";
    }
    if (businessTitleSnapshot != snapshot.get()) {
      businessTitleSnapshot = snapshot.get();
      businessTitleCache.clear();
    }
    String cacheKey =
        instrumentId
            + "|"
            + company.stateHash()
            + "|"
            + localization.requestedLocale()
            + "|"
            + maximumCommodities
            + "|"
            + includeRemaining;
    String cached = businessTitleCache.get(cacheKey);
    if (cached != null) {
      return cached;
    }
    GameEconomySnapshot economy = snapshot.get();
    SessionPresenterRequestV1 request = sessionPresenterRequest(runtimeSnapshot.get());
    request.hasDisplayCompanySupply = true;
    request.displayCompanySectorId = company.identity().normalizedSector();
    request.displayCompanyFactionId = company.identity().factionId();
    request.displayCompanyCoveredMarketIds =
        Collections.unmodifiableList(new ArrayList<String>(company.coveredMarketIds()));
    request.displayCompanyMaximumCommodities = maximumCommodities;
    List<SupplyMarketV1> markets = new ArrayList<SupplyMarketV1>(economy.markets().size());
    for (GameMarketObservation market : economy.markets()) {
      SupplyMarketV1 projectedMarket = new SupplyMarketV1();
      projectedMarket.marketId = market.marketId();
      List<SupplyIndustryV1> industries =
          new ArrayList<SupplyIndustryV1>(market.industries().size());
      for (GameIndustryObservation industry : market.industries()) {
        SupplyIndustryV1 projectedIndustry = new SupplyIndustryV1();
        projectedIndustry.industryId = industry.id();
        projectedIndustry.supplyCommodityIds =
            Collections.unmodifiableList(new ArrayList<String>(industry.supplyCommodityIds()));
        industries.add(projectedIndustry);
      }
      projectedMarket.industries = Collections.unmodifiableList(industries);
      List<SupplyCommodityV1> commodities =
          new ArrayList<SupplyCommodityV1>(market.commodities().size());
      for (GameCommodityObservation commodity : market.commodities()) {
        SupplyCommodityV1 projectedCommodity = new SupplyCommodityV1();
        projectedCommodity.commodityId = commodity.id();
        projectedCommodity.displayName = commodity.displayName();
        projectedCommodity.availableUnits = commodity.availableUnits();
        projectedCommodity.maxSupplyUnits = commodity.maxSupplyUnits();
        projectedCommodity.illegal = commodity.illegal();
        projectedCommodity.supplyLegal = commodity.supplyLegal();
        commodities.add(projectedCommodity);
      }
      projectedMarket.commodities = Collections.unmodifiableList(commodities);
      markets.add(projectedMarket);
    }
    request.displayCompanyMarkets = Collections.unmodifiableList(markets);
    List<SupplyClassificationV1> classifications =
        new ArrayList<SupplyClassificationV1>(economy.classification().results().size());
    for (EconomySectorClassificationV1 result : economy.classification().results()) {
      SupplyClassificationV1 projectedClassification = new SupplyClassificationV1();
      projectedClassification.classified =
          result.status() == EconomyClassificationStatusV1.CLASSIFIED;
      projectedClassification.sectorId = result.sectorId().orElse("");
      EconomyIndustryObservationV1 observation = result.observation();
      projectedClassification.marketId = observation.marketId();
      projectedClassification.normalizedFactionId = observation.normalizedFactionId();
      projectedClassification.industryId = observation.industryId();
      classifications.add(projectedClassification);
    }
    request.displayCompanyClassifications = Collections.unmodifiableList(classifications);
    SessionPresenterProjectionV1 projected = invokeSessionPresenter(runtimeSnapshot.get(), request);
    if (projected == null || !projected.hasDisplayCompanySupply) {
      return "";
    }
    StringBuilder text = new StringBuilder();
    for (String label : projected.displayCompanySupplyLabels) {
      if (text.length() > 0) {
        text.append("、");
      }
      text.append(label);
    }
    if (includeRemaining && projected.displayCompanySupplyOmittedCount > 0) {
      if (text.length() > 0) {
        text.append("  ");
      }
      text.append(
          String.format(
              Locale.ROOT,
              label("sxb.ui.company.supply_more", "%s more"),
              projected.displayCompanySupplyOmittedCount));
    }
    String result = text.toString();
    businessTitleCache.put(cacheKey, result);
    return result;
  }

  String instrumentSectorCode(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null ? "SXB" : sectorCode(company.identity().normalizedSector());
  }

  String factionDisplayName(String factionId) {
    if (snapshot.isPresent()) {
      String factionName = snapshot.get().factionNamesById().get(factionId);
      if (factionName != null) {
        return factionName;
      }
    }
    return factionId;
  }

  /**
   * 为当前已提交快照一次性建立公司展示索引。
   *
   * <p>市场列表和订单表每帧会多次请求显示代码；逐次扫描全部市场会形成二次复杂度，并重复触发公司注册表读取。
   */
  void ensureInstrumentMetadataIndex() {
    CommittedSnapshotV1 current = displaySnapshot().orElse(null);
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (current == instrumentMetadataSnapshot && runtime == instrumentMetadataRuntime) {
      return;
    }
    if (current == null) {
      instrumentMetadataSnapshot = null;
      instrumentMetadataRuntime = runtime;
      companyByInstrumentId = Collections.emptyMap();
      companyFinancialProjectionClassificationHash = null;
      companyFinancialProjectionDay = Long.MIN_VALUE;
      companyFinancialProjectionCatalogMode = false;
      companyFinancialProjectionMobileIncomeAdjustments = Collections.emptyMap();
      companyFinancialProjectionMobileMarketIds = Collections.emptySet();
      companyFinancialProjectionByInstrument = Collections.emptyMap();
      clearCompanyValuationCache();
      companyDisruptionProjectionByInstrument = Collections.emptyMap();
      companyNewsArchiveSnapshot = null;
      companyNewsArchiveRuntime = null;
      companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return;
    }
    TreeMap<String, CompanyLifecycleStateV1> companies =
        new TreeMap<String, CompanyLifecycleStateV1>();
    for (String instrumentId : current.markets().keySet()) {
      if (runtime == null) {
        break;
      }
      Optional<CompanyLifecycleStateV1> company = runtime.companyForInstrument(instrumentId);
      if (company.isPresent()) {
        companies.put(instrumentId, company.get());
      }
    }
    instrumentMetadataSnapshot = current;
    instrumentMetadataRuntime = runtime;
    companyByInstrumentId = Collections.unmodifiableMap(companies);
  }

  CompanyLifecycleStateV1 companyForInstrumentPresentation(String instrumentId) {
    ensureInstrumentMetadataIndex();
    return companyByInstrumentId.get(instrumentId);
  }

  Optional<EconomyCompanyProjectionV1> companyFinancialProjectionForInstrument(
      String instrumentId, long gameDay) {
    if (instrumentId == null || instrumentId.isEmpty() || gameDay < 0L || !snapshot.isPresent()) {
      return Optional.empty();
    }
    GameEconomySnapshot economy = snapshot.get();
    String classificationHash = economy.classification().classificationHash();
    CompanyLifecycleStateV1 lifecycleState = companyForInstrumentPresentation(instrumentId);
    boolean catalogMode =
        lifecycleState != null
            && CompanyCatalogIdentityModeV1.catalogContinuationEnabled(
                Collections.singletonList(lifecycleState));
    Map<String, Long> mobileIncomeAdjustments =
        StarsectorEconomyCompanyProjectionAdapterV1.committedMobileIncomeAdjustments(
            companyByInstrumentId.values());
    Set<String> mobileMarketIds = economy.mobileMarketIds();
    if (!classificationHash.equals(companyFinancialProjectionClassificationHash)
        || companyFinancialProjectionDay != gameDay
        || companyFinancialProjectionCatalogMode != catalogMode
        || !companyFinancialProjectionMobileIncomeAdjustments.equals(mobileIncomeAdjustments)
        || !companyFinancialProjectionMobileMarketIds.equals(mobileMarketIds)) {
      TreeMap<String, EconomyCompanyProjectionV1> projections =
          new TreeMap<String, EconomyCompanyProjectionV1>();
      TreeMap<String, IndustryDisruptionProjectionV1> disruptions =
          new TreeMap<String, IndustryDisruptionProjectionV1>();
      try {
        CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
        EconomyCompanyProjectionBatchV1 batch =
            StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE.project(
                economy.classification(),
                StarsectorCompanySettings.loadProjectionPolicy(),
                activeCatalog,
                gameDay,
                mobileIncomeAdjustments,
                mobileMarketIds);
        for (EconomyCompanyProjectionV1 projection : batch.companies()) {
          String companyInstrumentId = projection.instrument().instrumentSpec().instrumentId();
          projections.put(companyInstrumentId, projection);
        }
        disruptions.putAll(
            StarsectorIndustryDisruptionValuationPortV1.INSTANCE.projectForCompanies(
                batch, economy.classification()));
      } catch (RuntimeException | LinkageError failure) {
        SectorBourseDiagnosticLog.warn(
            LOG, "SXB-UI-COMPANY-FINANCIALS", "company financial projection", failure);
        projections.clear();
        disruptions.clear();
      }
      companyFinancialProjectionClassificationHash = classificationHash;
      companyFinancialProjectionDay = gameDay;
      companyFinancialProjectionCatalogMode = catalogMode;
      companyFinancialProjectionMobileIncomeAdjustments = mobileIncomeAdjustments;
      companyFinancialProjectionMobileMarketIds = mobileMarketIds;
      companyFinancialProjectionByInstrument = Collections.unmodifiableMap(projections);
      companyDisruptionProjectionByInstrument = Collections.unmodifiableMap(disruptions);
      clearCompanyValuationCache();
    }
    return Optional.ofNullable(companyFinancialProjectionByInstrument.get(instrumentId));
  }

  OptionalLong frozenSharesOutstandingUnits() {
    return SectorBourseModPlugin.campaignBootstrapSharesOutstandingUnits();
  }

  Optional<CompanyFinancialProjectionReadViewV1> companyFinancialForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1> valuation =
        companyValuationForDisplay(instrumentId, market);
    return valuation.isPresent()
        ? Optional.of(valuation.get().financial())
        : Optional.<CompanyFinancialProjectionReadViewV1>empty();
  }

  OptionalLong companyMarketCapMinorUnits(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    return financial.isPresent() ? financial.get().marketCapMinorUnits() : OptionalLong.empty();
  }

  String companyMarketCapText(String instrumentId, FillStagedCommitMarketStateV1 market) {
    OptionalLong marketCap = companyMarketCapMinorUnits(instrumentId, market);
    return marketCap.isPresent()
        ? money(marketCap.getAsLong())
        : label("sxb.ui.company.not_available", "N/A");
  }

  /** 返回当前账户在指定股票上的净多头持股，数据来自 Rust ABI150 committed 持仓投影。 */
  OptionalLong playerHoldingUnitsForDisplay(String instrumentId) {
    Optional<CommittedSnapshotV1> current = displaySnapshot();
    if (!current.isPresent() || instrumentId == null || instrumentId.isEmpty()) {
      return OptionalLong.empty();
    }
    PositionAggregateV1 aggregate =
        sessionPresenterProjection(current.get()).positionAggregatesById.get(instrumentId);
    if (aggregate == null || aggregate.overflow) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(Math.max(0L, aggregate.signedUnits));
  }

  /** 用真实月报派息同一条 Rust 计算链返回只读预计金额；不登记 claim、不写账本。 */
  Optional<MonthlyReportDividendClaimV1> previewMonthlyDividendForDisplay(
      String instrumentId, long heldUnits, FillStagedCommitMarketStateV1 market) {
    if (instrumentId == null || instrumentId.isEmpty() || heldUnits <= 0L || market == null) {
      return Optional.empty();
    }
    Optional<TradingRuntimeSessionV1> runtimeOptional = displayRuntimeSession();
    if (!runtimeOptional.isPresent() || runtimeOptional.get().isClosed()) {
      return Optional.empty();
    }
    Map<String, Long> positions = new TreeMap<String, Long>();
    positions.put(instrumentId, Long.valueOf(heldUnits));
    Map<String, Price> marks = new TreeMap<String, Price>();
    marks.put(instrumentId, market.snapshot().cleanMark());
    try {
      return runtimeOptional
          .get()
          .previewMonthlyReportDividendIncome(
              market.snapshot().dayId(),
              StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
              positions,
              marks);
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("monthly dividend preview unavailable", failure);
      return Optional.empty();
    }
  }

  /**
   * 聚合当前账户全部多空持仓，调用 Rust 月报派息同一条只读预览链。
   *
   * <p>小日历展示的是账户级预计净股息，不能只挑某一只多头持仓，也不能在 Java 侧自行乘收益率。 因此这里把 committed Presenter 投影中的全部非零 signed
   * units 与各自市场的 clean mark 原样送入 Rust；空头由 Rust 记为应付并从净额扣除。该方法不登记月度 claim、不改账本，也不会改变下一次真实派息。
   *
   * <p>任一持仓聚合发生溢出、缺少对应市场、市场交易日不一致或运行时已关闭时整体返回空，界面显示 “--”。这些情况代表投影输入不完整，若跳过坏行继续计算会把少算部分误显示为完整预测。异常只做
   * 限频路径上的既有 UI 警告，不把原生失败传播到绘制热路径。
   */
  Optional<MonthlyReportDividendClaimV1> previewMonthlyDividendForAccountDisplay() {
    Optional<CommittedSnapshotV1> currentOptional = displaySnapshot();
    Optional<TradingRuntimeSessionV1> runtimeOptional = displayRuntimeSession();
    if (!currentOptional.isPresent()
        || !runtimeOptional.isPresent()
        || runtimeOptional.get().isClosed()) {
      return Optional.empty();
    }
    CommittedSnapshotV1 snapshot = currentOptional.get();
    long gameDay = -1L;
    for (FillStagedCommitMarketStateV1 market : snapshot.markets().values()) {
      if (market == null || market.snapshot() == null) {
        return Optional.empty();
      }
      long marketDay = market.snapshot().dayId();
      if (gameDay < 0L) {
        gameDay = marketDay;
      } else if (gameDay != marketDay) {
        // 同一 committed snapshot 内不同市场若出现日号漂移，说明状态组合已越过一致时点；
        // 把跨日洁净价拼进一次派息预览会生成现实中不存在的组合，必须直接失败关闭。
        return Optional.empty();
      }
    }
    if (gameDay < 0L) {
      return Optional.empty();
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(snapshot);
    Map<String, Long> positions = new TreeMap<String, Long>();
    Map<String, Price> marks = new TreeMap<String, Price>();
    for (Map.Entry<String, PositionAggregateV1> entry :
        projected.positionAggregatesById.entrySet()) {
      String instrumentId = entry.getKey();
      PositionAggregateV1 aggregate = entry.getValue();
      if (instrumentId == null
          || instrumentId.isEmpty()
          || aggregate == null
          || aggregate.overflow
          || !instrumentId.equals(aggregate.instrumentId)) {
        return Optional.empty();
      }
      if (aggregate.signedUnits == 0L) {
        continue;
      }
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      if (market == null || market.snapshot() == null) {
        return Optional.empty();
      }
      positions.put(instrumentId, Long.valueOf(aggregate.signedUnits));
      marks.put(instrumentId, market.snapshot().cleanMark());
    }
    try {
      return runtimeOptional
          .get()
          .previewMonthlyReportDividendIncome(
              gameDay, StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID, positions, marks);
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("account monthly dividend preview unavailable", failure);
      return Optional.empty();
    }
  }

  static String holdingPercentText(long heldUnits, long sharesOutstandingUnits) {
    if (heldUnits <= 0L || sharesOutstandingUnits <= 0L) {
      return "0%";
    }
    BigDecimal percent =
        BigDecimal.valueOf(heldUnits)
            .multiply(BigDecimal.valueOf(100L))
            .divide(BigDecimal.valueOf(sharesOutstandingUnits), 4, RoundingMode.HALF_UP)
            .stripTrailingZeros();
    return percent.toPlainString() + "%";
  }

  String sharesText(long sharesOutstandingUnits) {
    BigDecimal exact = BigDecimal.valueOf(sharesOutstandingUnits);
    BigDecimal divisor = BigDecimal.ONE;
    String suffix = "";
    if (sharesOutstandingUnits >= 1_000_000_000L) {
      divisor = BigDecimal.valueOf(1_000_000_000L);
      suffix = "B";
    } else if (sharesOutstandingUnits >= 1_000_000L) {
      divisor = BigDecimal.valueOf(1_000_000L);
      suffix = "M";
    } else if (sharesOutstandingUnits >= 1_000L) {
      divisor = BigDecimal.valueOf(1_000L);
      suffix = "K";
    }
    String amount =
        suffix.isEmpty()
            ? Long.toString(sharesOutstandingUnits)
            : exact.divide(divisor, 2, RoundingMode.HALF_UP).toPlainString() + suffix;
    return amount + " " + label("sxb.ui.position.shares", "shares");
  }

  static String humanizeSector(String normalizedSector) {
    String[] words = normalizedSector.split("_");
    StringBuilder result = new StringBuilder();
    for (String word : words) {
      if (word.isEmpty()) {
        continue;
      }
      if (result.length() > 0) {
        result.append(' ');
      }
      result.append(Character.toUpperCase(word.charAt(0)));
      if (word.length() > 1) {
        result.append(word.substring(1));
      }
    }
    return result.toString();
  }

  String sectorDisplayName(String normalizedSector) {
    return label("sxb.ui.sector." + normalizedSector, humanizeSector(normalizedSector));
  }

  String companyCategoryDisplayName(String categoryId) {
    if (CompanyCategoryResolverV1.CIVIL.equals(categoryId)) {
      return productLabel("sxb.ui.company.category.civil", "Civil", "民用");
    }
    if (CompanyCategoryResolverV1.RESOURCES.equals(categoryId)) {
      return productLabel("sxb.ui.company.category.resources", "Resources", "资源");
    }
    if (CompanyCategoryResolverV1.INDUSTRY.equals(categoryId)) {
      return productLabel("sxb.ui.company.category.industry", "Industry", "工业");
    }
    if (CompanyCategoryResolverV1.MEDICAL_RESEARCH.equals(categoryId)) {
      return productLabel(
          "sxb.ui.company.category.medical_research", "Medical & Research", "医疗与研究");
    }
    return productLabel("sxb.ui.company.category.frontier", "Frontier", "边疆");
  }

  String catalogCompanyStatusText(CompanyCatalogEntryV1 entry) {
    String runtimeState = entry.runtimeState().toUpperCase(Locale.ROOT);
    switch (runtimeState) {
      case "PUBLIC":
        return productLabel(
            "sxb.ui.company.catalog_status.public", "CATALOG PUBLIC / NOT LISTED", "目录公开 / 未上市");
      case "ELIGIBLE_UNLISTED":
        return productLabel(
            "sxb.ui.company.catalog_status.eligible", "ELIGIBLE / NOT LISTED", "符合条件 / 未上市");
      case "DORMANT":
        return productLabel(
            "sxb.ui.company.catalog_status.dormant",
            "CANDIDATE / NO ECONOMIC COVERAGE",
            "候选 / 产业未覆盖");
      case "CANDIDATE":
        return productLabel(
            "sxb.ui.company.catalog_status.candidate", "CANDIDATE / NOT LISTED", "候选 / 未上市");
      case "LISTING_REVIEW":
        return productLabel(
            "sxb.ui.company.catalog_status.listing_review", "LISTING REVIEW", "上市审核中");
      case "LISTING_APPROVED":
        return productLabel(
            "sxb.ui.company.catalog_status.listing_approved",
            "APPROVED / PENDING LISTING",
            "已批准 / 待挂牌");
      case "PENDING_LISTING":
        return productLabel(
            "sxb.ui.company.catalog_status.pending_listing", "PENDING LISTING", "待挂牌");
      default:
        return productLabel("sxb.ui.company.catalog_status.unknown", "NOT LISTED", "未上市");
    }
  }

  String catalogCompanyShortStatusText(CompanyCatalogEntryV1 entry) {
    String runtimeState = entry.runtimeState().toUpperCase(Locale.ROOT);
    switch (runtimeState) {
      case "ELIGIBLE_UNLISTED":
        return productLabel("sxb.ui.company.catalog_status.eligible_short", "ELIGIBLE", "待上市");
      case "DORMANT":
      case "CANDIDATE":
        return productLabel("sxb.ui.company.catalog_status.candidate_short", "CANDIDATE", "候选");
      case "LISTING_REVIEW":
        return productLabel("sxb.ui.company.catalog_status.review_short", "REVIEW", "审核中");
      case "LISTING_APPROVED":
        return productLabel("sxb.ui.company.catalog_status.approved_short", "APPROVED", "已批准");
      case "PENDING_LISTING":
        return productLabel("sxb.ui.company.catalog_status.pending_short", "PENDING", "待挂牌");
      case "PUBLIC":
      default:
        return productLabel("sxb.ui.company.catalog_not_listed", "未上市", "未上市");
    }
  }

  static String sectorCode(String normalizedSector) {
    StringBuilder code = new StringBuilder();
    String[] words = normalizedSector.split("_");
    for (String word : words) {
      if (!word.isEmpty() && code.length() < 3) {
        code.append(Character.toUpperCase(word.charAt(0)));
      }
    }
    if (code.length() < 3) {
      String compact = normalizedSector.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
      code.append(compact, 0, Math.min(3 - code.length(), compact.length()));
    }
    while (code.length() < 3) {
      code.append('X');
    }
    return code.substring(0, 3);
  }

  PersistenceStatusSummaryV1 safePersistenceStatus() {
    try {
      PersistenceStatusSummaryV1 status = persistenceStatusProvider.get();
      return status == null
          ? PersistenceStatusSummaryV1.unavailable("SXB-SAVE-STATUS-UNAVAILABLE")
          : status;
    } catch (RuntimeException | LinkageError failure) {
      return PersistenceStatusSummaryV1.unavailable("SXB-SAVE-STATUS-READ-FAILED");
    }
  }

  void ensureChartViewport(String instrumentId, int totalPoints) {
    if (!Objects.equals(chartViewInstrumentId, instrumentId)) {
      chartViewInstrumentId = instrumentId;
      chartViewport =
          chartPeriod == PriceChartPeriodV1.TICK
              ? PriceChartViewportV1.create(totalPoints, PriceChartViewportV1.MIN_VISIBLE_POINTS)
              : synchronizeChartViewport(null, totalPoints);
      chartViewportPreset = null;
      clearChartHover();
      return;
    }
    chartViewport = synchronizeChartViewport(chartViewport, totalPoints);
    if (chartHoveredCandleIndex >= chartViewport.visiblePointCount()) {
      clearChartHover();
    }
  }

  /** 数据总量未变时直接复用当前视口，避免稳态每帧进入 ABI136 视口更新。 */
  static PriceChartViewportV1 synchronizeChartViewport(
      PriceChartViewportV1 current, int totalPoints) {
    if (current == null) {
      return PriceChartViewportV1.initial(totalPoints);
    }
    if (current.totalPoints() == totalPoints) {
      return current;
    }
    return current.withTotalPoints(totalPoints);
  }

  List<PriceChartProjectedSeriesV1.CandleV1> visibleChartCandles(
      List<PriceChartProjectedSeriesV1.CandleV1> allCandles) {
    return chartWindowMemo.resolve(
        allCandles, chartViewport.startIndex(), chartViewport.endExclusive());
  }

  List<PriceChartAxisModelV1.AxisTickV1> visibleChartAxisTicks(
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles) {
    return chartAxisTickMemo.resolve(visibleCandles);
  }

  List<PriceChartProjectedSeriesV1.CandleV1> projectedChartCandles(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    if (snapshot == chartProjectionSnapshot
        && Objects.equals(instrumentId, chartProjectionInstrumentId)
        && chartPeriod == chartProjectionPeriod) {
      return chartProjectionCache;
    }
    boolean intraday = chartPeriod == PriceChartPeriodV1.TICK;
    List<CommittedPriceSampleV1> source = committedPriceHistory(snapshot, instrumentId, intraday);
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(source.size());
    List<PriceChartProjectedSeriesV1.ExtremumV1> extremes =
        new ArrayList<PriceChartProjectedSeriesV1.ExtremumV1>();
    for (CommittedPriceSampleV1 sample : source) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              sample.dayId(),
              sample.tick(),
              sample.price().raw(),
              sample.marketActivityVolumeUnits(),
              sample.sessionOpenRaw()));
      if (sample.sessionHighRaw() > 0L && sample.sessionLowRaw() > 0L) {
        extremes.add(
            new PriceChartProjectedSeriesV1.ExtremumV1(
                sample.dayId(), sample.tick(), sample.sessionHighRaw()));
        extremes.add(
            new PriceChartProjectedSeriesV1.ExtremumV1(
                sample.dayId(), sample.tick(), sample.sessionLowRaw()));
      }
    }
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (!instrumentId.equals(fill.instrumentId())) {
        continue;
      }
      extremes.add(
          new PriceChartProjectedSeriesV1.ExtremumV1(
              fill.gameDay(), fill.transactionTick(), fill.fillPrice().raw()));
    }
    chartProjectionSnapshot = snapshot;
    chartProjectionInstrumentId = instrumentId;
    chartProjectionPeriod = chartPeriod;
    chartProjectionCache =
        PriceChartProjectedSeriesV1.projectWithExtremes(
            samples, extremes, chartPeriod, TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES);
    return chartProjectionCache;
  }

  /** 同一不可变快照和标的只读取一次按需价格历史，供当日区间与周期图表共享。 */
  List<CommittedPriceSampleV1> committedPriceHistory(
      CommittedSnapshotV1 snapshot, String instrumentId, boolean includeIntraday) {
    if (snapshot == chartHistorySnapshot
        && Objects.equals(instrumentId, chartHistoryInstrumentId)
        && chartHistoryIntraday == includeIntraday) {
      return chartHistoryCache;
    }
    Optional<TradingRuntimeSessionV1> displayRuntime = displayRuntimeSession();
    List<CommittedPriceSampleV1> source;
    if (!displayRuntime.isPresent()) {
      source = Collections.emptyList();
    } else if (includeIntraday) {
      // 单页上限只限制传输，不代表完整历史；展示层必须通过排他游标取尽所有页后再投影，
      // 否则长期存档超过 5000 个日内点后，旧分时、交易回合及指标会静默缺失。
      source = displayRuntime.get().readAllIntradayHistory(instrumentId);
    } else {
      source =
          displayRuntime
              .get()
              .readPriceHistory(
                  instrumentId, TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES);
    }
    chartHistorySnapshot = snapshot;
    chartHistoryInstrumentId = instrumentId;
    chartHistoryIntraday = includeIntraday;
    chartHistoryCache = source;
    return source;
  }

  /** 返回当前股票图表上下文对应的真实蜡烛源。 */
  List<PriceChartProjectedSeriesV1.CandleV1> currentChartCandles() {
    if (!displaySnapshot().isPresent() || workstationChartInstrumentId == null) {
      return Collections.emptyList();
    }
    return projectedChartCandles(displaySnapshot().get(), workstationChartInstrumentId);
  }

  /**
   * 复用同一蜡烛列表、可见窗口和副图选择的 MA/MACD/KDJ 派生序列。
   *
   * <p>刷新、十字光标和窗口重绘仍每帧发生，但纯指标计算只在快照、缩放或指标按钮变化时执行。
   */
  PriceChartRenderSeriesV1 chartRenderSeries(List<PriceChartProjectedSeriesV1.CandleV1> candles) {
    if (chartRenderSource == candles
        && chartRenderStartIndex == chartViewport.startIndex()
        && chartRenderEndIndex == chartViewport.endExclusive()
        && chartRenderIndicator == chartIndicator
        && chartRenderSeries != null) {
      return chartRenderSeries;
    }
    chartRenderSource = candles;
    chartRenderStartIndex = chartViewport.startIndex();
    chartRenderEndIndex = chartViewport.endExclusive();
    chartRenderIndicator = chartIndicator;
    chartRenderSeries =
        PriceChartRenderSeriesV1.buildVisible(
            candles, chartRenderStartIndex, chartRenderEndIndex, chartIndicator);
    return chartRenderSeries;
  }

  /** 价格轴视口只作用于当前可见窗口的渲染范围，避免不同标的共享旧的 Y 缩放。 */
  PriceChartPriceViewportV1.RangeV1 chartPriceRange(PriceChartRenderSeriesV1 series) {
    return chartPriceRangeMemo.resolve(chartPriceViewport, series);
  }

  List<PriceChartEventMarkerProjectionV1.InputV1> chartEventInputs(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    Optional<FillStagedCommitMarketStateV1> market = marketForInstrument(snapshot, instrumentId);
    if (!market.isPresent() || !market.get().participantContext().isPresent()) {
      return Collections.emptyList();
    }
    List<PriceChartEventMarkerProjectionV1.InputV1> inputs =
        new ArrayList<PriceChartEventMarkerProjectionV1.InputV1>();
    for (PublicMarketSignalV1 signal : market.get().participantContext().get().sourceSignals()) {
      inputs.add(
          new PriceChartEventMarkerProjectionV1.InputV1(
              signal.sourceDay(),
              signal.effectivePressureDeltaBps().minorUnits(),
              signal.sourceHash()));
    }
    return inputs;
  }

  List<PriceChartOverlayProjectionV1.InputV1> chartOverlayInputs(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    List<PriceChartOverlayProjectionV1.InputV1> inputs =
        new ArrayList<PriceChartOverlayProjectionV1.InputV1>();
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(snapshot);
    marketForInstrument(snapshot, instrumentId)
        .ifPresent(
            market ->
                inputs.add(
                    new PriceChartOverlayProjectionV1.InputV1(
                        instrumentId,
                        PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                        market.snapshot().cleanMark().raw(),
                        -1L,
                        -1L,
                        "current-mark")));
    OptionalLong averageCostRaw = averagePositionCostRaw(snapshot, instrumentId);
    if (averageCostRaw.isPresent()) {
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId,
              PriceChartOverlayProjectionV1.Kind.POSITION_COST,
              averageCostRaw.getAsLong(),
              -1L,
              -1L,
              "position-cost"));
    }
    if (instrumentId.equals(selectedInstrumentId)
        && projected.hasSelectedPositionLiquidationPrice) {
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId,
              PriceChartOverlayProjectionV1.Kind.LIQUIDATION,
              projected.selectedPositionLiquidationPriceRaw,
              -1L,
              -1L,
              "risk-liquidation-estimate"));
    }
    for (OrderReadViewV1 active : snapshot.activeOrders()) {
      OrderV2 order = active.order();
      if (!instrumentId.equals(order.instrumentId())) {
        continue;
      }
      Optional<Price> line =
          order.orderType() == OrderType.BASIC_STOP ? order.triggerPrice() : order.limitPrice();
      if (!line.isPresent()) {
        continue;
      }
      PriceChartOverlayProjectionV1.Kind kind =
          order.orderType() == OrderType.BASIC_STOP
              ? PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER
              : order.side() == OrderSide.BUY
                  ? PriceChartOverlayProjectionV1.Kind.LIMIT_BUY
                  : PriceChartOverlayProjectionV1.Kind.LIMIT_SELL;
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId, kind, line.get().raw(), -1L, -1L, "order-" + order.orderId()));
    }
    List<CashTradingAccountReadViewV1.FillV1> fills = snapshot.account().recentFills();
    Set<String> basicStopOrderIds = basicStopOrderIds(snapshot);
    Set<String> riskFillIds = new LinkedHashSet<String>();
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      if (instrumentId.equals(fill.instrumentId()) && basicStopOrderIds.contains(fill.orderId())) {
        riskFillIds.add(fill.fillId());
      }
    }
    Set<String> doTFillIds =
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(fills, instrumentId, riskFillIds);
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      if (!instrumentId.equals(fill.instrumentId())) {
        continue;
      }
      PriceChartOverlayProjectionV1.Kind kind = chartFillKind(fill, basicStopOrderIds);
      if (kind != PriceChartOverlayProjectionV1.Kind.RISK_FILL
          && doTFillIds.contains(fill.fillId())) {
        kind = PriceChartOverlayProjectionV1.Kind.DO_T;
      }
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId,
              kind,
              fill.fillPrice().raw(),
              fill.gameDay(),
              fill.transactionTick(),
              "fill-" + fill.fillId()));
    }
    return inputs;
  }

  static PriceChartOverlayProjectionV1.Kind chartFillKind(
      CommittedSnapshotV1 snapshot, CashTradingAccountReadViewV1.FillV1 fill) {
    return chartFillKind(fill, basicStopOrderIds(snapshot));
  }

  private static Set<String> basicStopOrderIds(CommittedSnapshotV1 snapshot) {
    Set<String> orderIds = new LinkedHashSet<String>();
    for (OrderReadViewV1 order : snapshot.activeOrders()) {
      if (order.order().orderType() == OrderType.BASIC_STOP) {
        orderIds.add(order.order().orderId());
      }
    }
    for (OrderReadViewV1 order : snapshot.terminalOrders()) {
      if (order.order().orderType() == OrderType.BASIC_STOP) {
        orderIds.add(order.order().orderId());
      }
    }
    return orderIds;
  }

  private static PriceChartOverlayProjectionV1.Kind chartFillKind(
      CashTradingAccountReadViewV1.FillV1 fill, Set<String> basicStopOrderIds) {
    if (basicStopOrderIds.contains(fill.orderId())) {
      return PriceChartOverlayProjectionV1.Kind.RISK_FILL;
    }
    return fill.side() == OrderSide.BUY
        ? PriceChartOverlayProjectionV1.Kind.BUY_FILL
        : PriceChartOverlayProjectionV1.Kind.SELL_FILL;
  }

  static String chartFillMarkerCode(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case BUY_FILL:
        return "B";
      case SELL_FILL:
        return "S";
      case RISK_FILL:
        return "R";
      case DO_T:
        return "T";
      default:
        throw new IllegalArgumentException("chart overlay is not a fill marker: " + kind);
    }
  }

  static int markerCandleIndex(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartOverlayProjectionV1.OverlayV1 overlay) {
    for (int index = 0; index < candles.size(); index++) {
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      if (overlay.dayId() < candle.startDayId() || overlay.dayId() > candle.endDayId()) {
        continue;
      }
      if (overlay.dayId() == candle.startDayId() && overlay.tick() < candle.startTick()) {
        continue;
      }
      if (overlay.dayId() == candle.endDayId() && overlay.tick() > candle.endTick()) {
        continue;
      }
      return index;
    }
    return -1;
  }

  static String chartOverlayCode(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case POSITION_COST:
        return "COST";
      case LIQUIDATION:
        return "LIQ";
      case STOP_TRIGGER:
        return "SL";
      case TAKE_PROFIT:
        return "TP";
      case LIMIT_BUY:
        return "BUY";
      case LIMIT_SELL:
        return "SELL";
      default:
        return "";
    }
  }

  OptionalLong averagePositionCostRaw(CommittedSnapshotV1 snapshot, String instrumentId) {
    PositionAggregateV1 aggregate =
        sessionPresenterProjection(snapshot).positionAggregatesById.get(instrumentId);
    return aggregate != null && aggregate.hasAverageCostRaw
        ? OptionalLong.of(aggregate.averageCostRaw)
        : OptionalLong.empty();
  }

  void clearChartHover() {
    chartCrosshairVisible = false;
    chartHoveredCandleIndex = -1;
    ui().refreshChartReadoutLabel();
  }

  /** 关闭工作站时释放当前图表派生对象与商品报价查找结果，禁止跨会话保留。 */
  void clearChartHotpathCaches() {
    displayPercentTextCache.clear();
    chartWindowMemo.clear();
    chartPriceRangeMemo.clear();
    chartAxisTickMemo.clear();
    chartReadoutTextMemo.clear();
  }

  String chartReadoutText() {
    // 玩家抬头只保留均线读数；视口范围与模型活动量属于内部诊断，不再暴露到界面。
    return chartMovingAverageText();
  }

  String chartIndicatorLegendText() {
    if (!displaySnapshot().isPresent() || workstationChartInstrumentId == null) {
      return "";
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = currentChartCandles();
    if (candles.isEmpty()) {
      return "";
    }
    if (chartIndicator == PriceChartIndicatorV1.NONE) {
      // 指标关闭时不再把内部“模型活动量”诊断读数显示给玩家；成交量由 VOL 抬头表达。
      return "";
    }
    if (workstationChartWidth > 0f && workstationChartWidth < 520f) {
      return chartIndicatorText();
    }
    PriceChartRenderSeriesV1 series = chartRenderSeries(candles);
    if (chartIndicator == PriceChartIndicatorV1.MACD) {
      return "MACD(12,26,9)  DIF "
          + lastIndicatorValue(series.macd().dif(), true)
          + "   DEA "
          + lastIndicatorValue(series.macd().dea(), true)
          + "   HIST "
          + lastIndicatorValue(series.macd().histogram(), true);
    }
    return "KDJ(9,3,3)  K "
        + lastIndicatorValue(series.kdj().k(), false)
        + "   D "
        + lastIndicatorValue(series.kdj().d(), false)
        + "   J "
        + lastIndicatorValue(series.kdj().j(), false);
  }

  static String lastIndicatorValue(List<OptionalLong> values, boolean priceRaw) {
    for (int index = values.size() - 1; index >= 0; index--) {
      if (values.get(index).isPresent()) {
        long value = values.get(index).getAsLong();
        if (priceRaw) {
          return BigDecimal.valueOf(value, 4).stripTrailingZeros().toPlainString();
        }
        return BigDecimal.valueOf(value, 2).stripTrailingZeros().toPlainString();
      }
    }
    return "-";
  }

  String chartPeriodText() {
    switch (chartPeriod) {
      case TICK:
        return label("sxb.ui.chart.period.tick", "TICK K");
      case FIVE_DAY:
        return label("sxb.ui.chart.period.five_day", "5D K");
      case DAY:
        return label("sxb.ui.chart.period.day", "DAY K");
      case WEEK:
        return label("sxb.ui.chart.period.week", "WEEK K");
      case MONTH:
        return label("sxb.ui.chart.period.month", "MONTH K");
      case QUARTER:
        return label("sxb.ui.chart.period.quarter", "3M K");
      case HALF_YEAR:
        return label("sxb.ui.chart.period.half_year", "6M K");
      case YEAR:
        return label("sxb.ui.chart.period.year", "YEAR K");
      default:
        throw new AssertionError("unreachable chart period");
    }
  }

  String chartQuickPeriodText(PriceChartPeriodV1 period) {
    switch (period) {
      case TICK:
        return label("sxb.ui.chart.period.tick", "分时");
      case FIVE_DAY:
        return label("sxb.ui.chart.period.five_day", "5日");
      case DAY:
        return label("sxb.ui.chart.period.day", "日K");
      case WEEK:
        return label("sxb.ui.chart.period.week", "周K");
      case MONTH:
        return label("sxb.ui.chart.period.month", "月K");
      case QUARTER:
        return label("sxb.ui.chart.period.quarter", "3月");
      case HALF_YEAR:
        return label("sxb.ui.chart.period.half_year", "6月");
      case YEAR:
        return label("sxb.ui.chart.period.year", "1年");
      default:
        throw new IllegalArgumentException("period is not part of the quick strip: " + period);
    }
  }

  static PriceChartPeriodV1 nextChartPeriod(PriceChartPeriodV1 current) {
    switch (current) {
      case TICK:
        return PriceChartPeriodV1.DAY;
      case FIVE_DAY:
        return PriceChartPeriodV1.DAY;
      case DAY:
        return PriceChartPeriodV1.WEEK;
      case WEEK:
        return PriceChartPeriodV1.MONTH;
      case MONTH:
        return PriceChartPeriodV1.QUARTER;
      case QUARTER:
        return PriceChartPeriodV1.HALF_YEAR;
      case HALF_YEAR:
        return PriceChartPeriodV1.YEAR;
      case YEAR:
        return PriceChartPeriodV1.DAY;
      default:
        throw new AssertionError("unreachable chart period");
    }
  }

  /** 股票支持分时与日 K 及以上周期；旧五日动作收敛到日 K。 */
  static PriceChartPeriodV1 normalizeRequestedChartPeriod(PriceChartPeriodV1 requested) {
    return requested == PriceChartPeriodV1.FIVE_DAY ? PriceChartPeriodV1.DAY : requested;
  }

  String chartIndicatorText() {
    switch (chartIndicator) {
      case NONE:
        return label("sxb.ui.chart.indicator.none", "IND OFF");
      case MACD:
        return "MACD";
      case KDJ:
        return "KDJ";
      default:
        throw new AssertionError("unreachable chart indicator");
    }
  }

  static PriceChartIndicatorV1 nextChartIndicator(PriceChartIndicatorV1 current) {
    switch (current) {
      case NONE:
        return PriceChartIndicatorV1.MACD;
      case MACD:
        return PriceChartIndicatorV1.KDJ;
      case KDJ:
        return PriceChartIndicatorV1.NONE;
      default:
        throw new AssertionError("unreachable chart indicator");
    }
  }

  String chartMovingAverageText() {
    if (!displaySnapshot().isPresent() || workstationChartInstrumentId == null) {
      return "";
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = currentChartCandles();
    if (candles.isEmpty()) {
      return "";
    }
    int from = Math.min(chartViewport.startIndex(), candles.size());
    int to = Math.min(chartViewport.endExclusive(), candles.size());
    if (to <= from) {
      return "";
    }
    PriceChartRenderSeriesV1 series = chartRenderSeries(candles);
    if (!chartReadoutTextMemo.matches(series)) {
      chartReadoutTextMemo.store(
          series,
          "   MA5 "
              + lastIndicatorValue(series.movingAverage5(), true)
              + "   MA10 "
              + lastIndicatorValue(series.movingAverage10(), true)
              + "   MA20 "
              + lastIndicatorValue(series.movingAverage20(), true));
    }
    return chartReadoutTextMemo.value();
  }

  static String chartAxisText(PriceChartAxisModelV1.AxisTickV1 tick) {
    return campaignDateText(tick.dayId());
  }

  /**
   * 把图表轴和跨日读数使用的绝对游戏日格式化为稳定的 {@code cycle-MM-dd}。
   *
   * <p>Starsector 战役历法每年固定 12 个游戏月、每月固定 30 日；不能借助宿主 {@code Calendar.add(DAY_OF_MONTH, ...)}
   * 推算，否则跨月时会按现实月长进位，跨年时还会因 年长差异造成一天偏移。这里直接复用统一的 {@link StarsectorCampaignTime#gameDate(long)}
   * 纯换算，既覆盖任意周期位数，也让图表轴、顶部日期、订单与新闻日期保持同一权威格式。 负数仅可能来自损坏或哨兵投影，按适配层既有规则夹到游戏历第 0 天，避免绘制层抛异常。
   */
  static String campaignDateText(long dayId) {
    return StarsectorCampaignTime.gameDate(Math.max(0L, dayId));
  }

  /** 把运行时异常压成检查器可显示的稳定短码，不把完整消息带进绘制层。 */
  static String runtimeFailureCode(Throwable failure) {
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof LiveRuntimeClientException) {
        return ((LiveRuntimeClientException) current).diagnosticCode();
      }
    }
    return "SXB-UI-RUNTIME-READ";
  }

  /**
   * 读取一次连贯的已提交运行时快照并更新会话缓存。
   *
   * <p>读取结果只决定状态码；文本呈现留在调用方，避免控制器接触游戏 UI 绘制。临时失败不覆盖最后展示快照， 命令侧仍通过本方法返回的非成功状态丢弃写入能力。
   */
  int readRuntimeSnapshot() {
    try {
      Optional<? extends TradingRuntimeSessionV1> runtimeOptional = runtimeProvider.read();
      if (!runtimeOptional.isPresent()) {
        committedRuntimeRevision = null;
        renderedRuntime = Optional.empty();
        lastRuntimeFailureCode = "SXB-UI-RUNTIME-UNAVAILABLE";
        return RUNTIME_READ_UNAVAILABLE;
      }
      TradingRuntimeSessionV1 runtime = runtimeOptional.get();
      renderedRuntime = Optional.of(runtime);
      // 一次读取快照同时提供账户、持仓、活动订单和市场状态；若在此拼接独立读取，标签和命令选项可能来自不同代际或 tick。
      CommittedSnapshotV1 snapshot =
          runtime.readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      // 本次渲染后续的工具代码、名称和物料文本必须读取刚捕获的同一快照，不能继续使用上一次刷新结果。
      runtimeSnapshot = Optional.of(snapshot);
      displayRuntimeSnapshot = Optional.of(snapshot);
      displayRuntime = Optional.of(runtime);
      lastRuntimeFailureCode = null;
      committedRuntimeRevision =
          runtime.committedRevisionKeyFor(
              snapshot, StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      ensureSelectedMarket(snapshot);
      return RUNTIME_READ_AVAILABLE;
    } catch (RuntimeException | LinkageError failure) {
      committedRuntimeRevision = null;
      renderedRuntime = Optional.empty();
      lastRuntimeFailureCode = runtimeFailureCode(failure);
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-UI-RUNTIME-READ", "runtime snapshot", failure);
      return RUNTIME_READ_FAILED;
    }
  }

  /** 命令提交前刷新只读快照；不可用或失败时返回空，拒绝基于过期事实写入。 */
  Optional<CommittedSnapshotV1> refreshRuntimeSessionForCommand() {
    return readRuntimeSnapshot() == RUNTIME_READ_AVAILABLE ? runtimeSnapshot : Optional.empty();
  }

  /** 返回可用于只读展示的快照；权威读取失败时允许继续展示最后一次已提交画面。 */
  Optional<CommittedSnapshotV1> displaySnapshot() {
    return RuntimeSnapshotDisplayPolicyV1.display(runtimeSnapshot, displayRuntimeSnapshot);
  }

  /** 返回仅供展示元数据使用的运行时，不用于命令构造。 */
  Optional<TradingRuntimeSessionV1> displayRuntimeSession() {
    return runtimeSnapshot.isPresent() ? renderedRuntime : displayRuntime;
  }

  /** 当前权威快照缺失但存在可展示快照时，界面处于过期只读状态。 */
  boolean isRuntimeViewStale() {
    return RuntimeSnapshotDisplayPolicyV1.isStale(runtimeSnapshot, displayRuntimeSnapshot);
  }

  void ensureSelectedMarket(CommittedSnapshotV1 snapshot) {
    restorePersistedSelection(snapshot);
    ensureMarketSelection(snapshot);
    applyPendingCatalogSelection();
  }

  private void ensureMarketSelection(CommittedSnapshotV1 snapshot) {
    SessionMarketProjectionV1 projection = sessionMarketProjection(snapshot);
    Set<String> held = new TreeSet<String>(projection.heldInstrumentIds);
    Set<String> activeOrderInstruments = new TreeSet<String>(projection.activeOrderInstrumentIds);
    Set<String> catalogBacked = new TreeSet<String>(projection.catalogBackedInstrumentIds);
    Set<String> economicCoverage = new TreeSet<String>(projection.economicCoverageInstrumentIds);
    if (selectedInstrumentId != null && snapshot.markets().containsKey(selectedInstrumentId)) {
      // 显式选择或读档恢复的标的必须保留，即使当前停牌或缺少经济覆盖；
      // 否则公司页会立刻被自动选择逻辑跳回其它可交易公司，用户无法查看风险状态。
      return;
    }
    for (String instrumentId : snapshot.markets().keySet()) {
      if (catalogBacked.contains(instrumentId) && economicCoverage.contains(instrumentId)) {
        selectInstrument(instrumentId);
        return;
      }
    }
    for (String instrumentId : held) {
      if (snapshot.markets().containsKey(instrumentId)) {
        selectInstrument(instrumentId);
        return;
      }
    }
    for (String instrumentId : activeOrderInstruments) {
      if (snapshot.markets().containsKey(instrumentId)) {
        selectInstrument(instrumentId);
        return;
      }
    }
    Optional<FillStagedCommitMarketStateV1> primary = snapshot.primaryMarket();
    if (primary.isPresent()) {
      selectInstrument(primary.get().snapshot().instrumentId());
      return;
    }
    selectInstrument(
        snapshot.markets().isEmpty() ? null : snapshot.markets().keySet().iterator().next());
  }

  private void restorePersistedSelection(CommittedSnapshotV1 snapshot) {
    if (selectionMemoryLoaded) {
      return;
    }
    selectionMemoryLoaded = true;
    String stored = StarsectorTradingTerminalSelectionMemoryV1.loadKey();
    if (stored == null) {
      return;
    }
    if (stored.startsWith(StarsectorTradingTerminalSelectionMemoryV1.CATALOG_PREFIX)) {
      String companyId =
          stored.substring(StarsectorTradingTerminalSelectionMemoryV1.CATALOG_PREFIX.length());
      if (!companyId.isEmpty()) {
        pendingCatalogSelectionId = companyId;
      }
      return;
    }
    if (stored.startsWith(StarsectorTradingTerminalSelectionMemoryV1.INSTRUMENT_PREFIX)) {
      String instrumentId =
          stored.substring(StarsectorTradingTerminalSelectionMemoryV1.INSTRUMENT_PREFIX.length());
      if (!instrumentId.isEmpty() && snapshot.markets().containsKey(instrumentId)) {
        selectedInstrumentId = instrumentId;
        selectedCatalogCompanyId = null;
      }
    }
  }

  private void applyPendingCatalogSelection() {
    String companyId = pendingCatalogSelectionId;
    pendingCatalogSelectionId = null;
    if (companyId == null) {
      return;
    }
    if (companyCatalog == null || companyCatalog.findByCompanyId(companyId).isPresent()) {
      selectCatalogCompany(companyId);
    }
  }

  void selectCatalogCompany(String companyId) {
    if (companyId == null || companyId.trim().isEmpty()) {
      return;
    }
    selectedCatalogCompanyId = companyId;
    StarsectorTradingTerminalSelectionMemoryV1.remember(
        StarsectorTradingTerminalSelectionMemoryV1.catalogKey(companyId));
  }

  /** 标的切换必须清理与该市场绑定的票据草稿，避免把旧价格或空头模式带到新公司。 */
  void selectInstrument(String instrumentId) {
    if (Objects.equals(selectedInstrumentId, instrumentId) && selectedCatalogCompanyId == null) {
      return;
    }
    boolean retainMarginLong =
        ticketFinancing == TicketFinancing.MARGIN_LONG
            && tradingSettings.marginLongEnabled()
            && ticketSide == TicketSide.BUY
            && ticketMode != TicketMode.STOP;
    selectedInstrumentId = instrumentId;
    selectedCatalogCompanyId = null;
    if (instrumentId != null && !instrumentId.trim().isEmpty()) {
      StarsectorTradingTerminalSelectionMemoryV1.remember(
          StarsectorTradingTerminalSelectionMemoryV1.instrumentKey(instrumentId));
    }
    orderPriceDraft = "";
    orderQuantityDraft = Long.toString(tradingSettings.primaryOrderQuantity());
    ticketFinancing = retainMarginLong ? TicketFinancing.MARGIN_LONG : TicketFinancing.CASH;
    ticketCloseMode = false;
    positionClosePercentageDraft = POSITION_CLOSE_MAX_PERCENT;
    chartViewport = PriceChartViewportV1.initial(0);
    chartPriceViewport = PriceChartPriceViewportV1.initial();
    chartViewportPreset = null;
    chartViewInstrumentId = null;
    clearChartHover();
  }

  Optional<FillStagedCommitMarketStateV1> selectedMarket(CommittedSnapshotV1 snapshot) {
    if (selectedInstrumentId != null) {
      FillStagedCommitMarketStateV1 selected = snapshot.markets().get(selectedInstrumentId);
      if (selected != null) {
        return Optional.of(selected);
      }
    }
    return snapshot.primaryMarket();
  }

  boolean showsAccountSummary() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ORDERS || workspace == WorkspaceId.ACCOUNT;
  }

  boolean showsRisk() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ACCOUNT;
  }

  boolean showsQuote() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.INSTRUMENT || workspace == WorkspaceId.COMPANY_RESEARCH;
  }

  boolean showsOrders() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ORDERS;
  }

  boolean terminationSettlementReady(CommittedSnapshotV1 current) {
    if (!renderedRuntime.isPresent()) {
      return false;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(current);
    if (!market.isPresent()) {
      return false;
    }
    String instrumentId = market.get().snapshot().instrumentId();
    Optional<org.sectorbourse.contracts.company.CompanyLifecycleStateV1> company =
        Optional.ofNullable(companyForInstrumentPresentation(instrumentId));
    if (!company.isPresent()
        || company.get().listed()
        || company.get().instrumentLifecycle()
            != org.sectorbourse.contracts.company.InstrumentLifecycle.DELIST_PENDING) {
      return false;
    }
    return current
        .lifecycleTerminalStatus(instrumentId)
        .map(
            lifecycle ->
                lifecycle.instrumentStatus() == InstrumentStatus.DELIST_PENDING
                    && lifecycle.cashSettlementReady())
        .orElse(false);
  }

  String instrumentStatusText(InstrumentStatus status) {
    return PlayerFacingCopyV1.instrumentStatus(status, this::productLabel);
  }

  String instrumentStatusWithReason(FillStagedCommitMarketStateV1 market) {
    if (market.instrumentStatus() == InstrumentStatus.SUSPENDED
        && !market.participantContext().isPresent()) {
      return label("sxb.ui.status.suspended_no_economy", "SUSPENDED / NO CURRENT ECONOMY COVERAGE");
    }
    return instrumentStatusText(market.instrumentStatus());
  }

  String orderTypeText(OrderType type) {
    return PlayerFacingCopyV1.orderType(type, this::productLabel);
  }

  String orderTimeInForceText(TimeInForce value) {
    return PlayerFacingCopyV1.timeInForce(value, this::productLabel);
  }

  String orderExecutionSuffix(OrderV2 order) {
    return order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE
        ? "·" + label("sxb.ui.orders.batch_short", "智能")
        : "";
  }

  String sideText(OrderSide side) {
    return PlayerFacingCopyV1.orderSide(side, this::productLabel);
  }

  String orderCommandStatusText(OrderCommandStatusV1 status) {
    return PlayerFacingCopyV1.orderCommandStatus(status, this::productLabel);
  }

  String riskStatusText(StockRiskStatusV1 status) {
    return PlayerFacingCopyV1.riskStatus(status, this::productLabel);
  }

  String riskUnavailableReasonText(Optional<StockRiskReasonCodeV1> reason) {
    return PlayerFacingCopyV1.riskUnavailableReason(
        reason == null ? null : reason.orElse(null), this::productLabel);
  }

  String availabilityText(InstrumentAvailability availability) {
    return PlayerFacingCopyV1.availability(availability, this::productLabel);
  }

  String walletModeText(WalletShortTransactionModeV1 mode) {
    switch (mode) {
      case DEPOSIT:
        return label("sxb.ui.wallet.mode.deposit", "存入");
      case WITHDRAWAL:
        return label("sxb.ui.wallet.mode.withdraw", "提取");
      case REPAYMENT:
        return label("sxb.ui.wallet.mode.repay", "偿还负债");
      default:
        throw new AssertionError("unreachable wallet mode");
    }
  }

  List<OrderReadViewV1> filteredOrders(CommittedSnapshotV1 snapshot) {
    if (terminalOrderHistory) {
      return snapshot.terminalOrders();
    }
    List<OrderReadViewV1> result = new ArrayList<OrderReadViewV1>();
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      if (orderFilter.matches(view.order().status())) {
        result.add(view);
      }
    }
    return result;
  }

  Optional<OrderReadViewV1> selectedOrder(CommittedSnapshotV1 snapshot) {
    if (selectedOrderId == null) {
      return Optional.empty();
    }
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      if (selectedOrderId.equals(view.order().orderId())) {
        return Optional.of(view);
      }
    }
    for (OrderReadViewV1 view : snapshot.terminalOrders()) {
      if (selectedOrderId.equals(view.order().orderId())) {
        return Optional.of(view);
      }
    }
    return Optional.empty();
  }

  String orderFilterText() {
    switch (orderFilter) {
      case PENDING_TRIGGER:
        return label("sxb.ui.order.status.pending_trigger", "PENDING TRIGGER");
      case ACTIVE:
        return label("sxb.ui.order.status.active", "ACTIVE");
      case PARTIALLY_FILLED:
        return label("sxb.ui.order.status.partial", "PARTIAL");
      case PENDING_PROTECTION:
        return label("sxb.ui.order.status.protection", "PROTECTION");
      case SUSPENDED:
        return label("sxb.ui.order.status.suspended", "SUSPENDED");
      case ALL:
      default:
        return label("sxb.ui.market.filter.all", "ALL");
    }
  }

  String orderReasonText(OrderReasonCode reason) {
    return PlayerFacingCopyV1.orderReason(reason, this::productLabel);
  }

  String orderStatusText(OrderStatus status) {
    return PlayerFacingCopyV1.orderStatus(status, this::productLabel);
  }

  String walletOutcomeText(WalletSagaOutcome outcome) {
    return PlayerFacingCopyV1.walletOutcome(outcome, this::productLabel);
  }

  String settlementStatusText(TerminationSettlementStatusV1 status) {
    return PlayerFacingCopyV1.settlementStatus(status, this::productLabel);
  }

  String settlementReasonText(TerminationSettlementReasonCodeV1 reason) {
    return PlayerFacingCopyV1.settlementReason(reason, this::productLabel);
  }

  String persistenceSaveEventText(PersistenceSaveEventV1 event) {
    return PlayerFacingCopyV1.persistenceSaveEvent(event, this::productLabel);
  }

  String companyStructureText(CompanyAggregationKindV1 kind) {
    return kind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
        ? label("sxb.ui.company.structure.independent", "INDEPENDENT")
        : label("sxb.ui.company.structure.consortium", "SECTOR CONSORTIUM");
  }

  String companyLifecycleText(InstrumentLifecycle lifecycle) {
    switch (lifecycle) {
      case ACTIVE:
        return label("sxb.ui.company.lifecycle.active", "ACTIVE");
      case SUSPENDED:
        return label("sxb.ui.company.lifecycle.suspended", "SUSPENDED");
      case DELIST_PENDING:
        return label("sxb.ui.company.lifecycle.delisting", "DELIST PENDING");
      case SETTLED:
        return label("sxb.ui.company.lifecycle.settled", "SETTLED");
      default:
        throw new AssertionError("unreachable company lifecycle");
    }
  }

  String signedMoney(long minorUnits) {
    if (minorUnits == Long.MIN_VALUE) {
      return "-";
    }
    return (minorUnits > 0L ? "+" : "") + money(minorUnits);
  }

  String optionalMoney(OptionalLong minorUnits) {
    return minorUnits.isPresent() ? money(minorUnits.getAsLong()) : "-";
  }

  String optionalSignedMoney(OptionalLong minorUnits) {
    return minorUnits.isPresent() ? signedMoney(minorUnits.getAsLong()) : "-";
  }

  static Optional<FillStagedCommitMarketStateV1> marketForInstrument(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
    return market == null ? Optional.<FillStagedCommitMarketStateV1>empty() : Optional.of(market);
  }

  String money(long minorUnits) {
    return creditAmountFormatter.compactCredits(minorUnits);
  }

  String marginRatioText(SessionPresenterProjectionV1 projected) {
    return projected != null && projected.selectedMarginRatioPresent
        ? BigDecimal.valueOf(projected.selectedMarginRatioPpm, 4)
                .stripTrailingZeros()
                .toPlainString()
            + "%"
        : "-";
  }

  static String percent(RateBps rate) {
    return BigDecimal.valueOf(rate.minorUnits(), 6).stripTrailingZeros().toPlainString();
  }

  static String priceText(Price price) {
    return rawPriceText(price.raw());
  }

  static String rawPriceText(long raw) {
    BigDecimal value = BigDecimal.valueOf(raw, Money.DECIMAL_SCALE).stripTrailingZeros();
    return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
  }

  static String priceDeltaText(long delta) {
    BigDecimal value = BigDecimal.valueOf(delta, Money.DECIMAL_SCALE).abs().stripTrailingZeros();
    return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
  }

  static String optionalVolumeValue(OptionalLong value) {
    return value != null && value.isPresent()
        ? String.format(Locale.ROOT, "%,d", value.getAsLong())
        : "-";
  }

  CashOrderTicketFactoryV1.TicketType currentTicketType() {
    if (ticketFinancing == TicketFinancing.SHORT_OPEN) {
      return ticketMode == TicketMode.LIMIT
          ? CashOrderTicketFactoryV1.TicketType.OPEN_SHORT_LIMIT
          : CashOrderTicketFactoryV1.TicketType.OPEN_SHORT_MARKET;
    }
    if (ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      return ticketMode == TicketMode.LIMIT
          ? CashOrderTicketFactoryV1.TicketType.CLOSE_SHORT_LIMIT
          : CashOrderTicketFactoryV1.TicketType.CLOSE_SHORT_MARKET;
    }
    if (ticketSide == TicketSide.BUY) {
      return ticketMode == TicketMode.LIMIT
          ? CashOrderTicketFactoryV1.TicketType.LIMIT_BUY
          : CashOrderTicketFactoryV1.TicketType.MARKET_BUY;
    }
    if (ticketMode == TicketMode.LIMIT) {
      return CashOrderTicketFactoryV1.TicketType.LIMIT_SELL;
    }
    if (ticketMode == TicketMode.STOP) {
      return CashOrderTicketFactoryV1.TicketType.STOP_SELL;
    }
    return CashOrderTicketFactoryV1.TicketType.MARKET_SELL;
  }

  String ticketSubmitText(boolean hasActiveBatch) {
    if (hasActiveBatch) {
      return label("sxb.ui.ticket.auto_batch_exists", "已有智能委托");
    }
    String action;
    if (ticketCloseMode) {
      action = label("sxb.ui.position.close_submit", "CLOSE POSITION");
    } else if (ticketFinancing == TicketFinancing.SHORT_OPEN) {
      action = label("sxb.ui.ticket.open_short", "OPEN SHORT");
    } else if (ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      action = label("sxb.ui.ticket.cover_short", "COVER SHORT");
    } else {
      action =
          ticketSide == TicketSide.BUY
              ? label("sxb.ui.ticket.buy", "BUY").toUpperCase(Locale.ROOT)
              : label("sxb.ui.ticket.sell", "SELL").toUpperCase(Locale.ROOT);
    }
    return ticketAutoBatch && ticketMode != TicketMode.STOP
        ? label("sxb.ui.ticket.batch_prefix", "智能") + " " + action
        : action;
  }

  /** 返回当前市场的 board lot；没有市场快照时使用一股兼容值。 */
  long activeLotSize() {
    if (!runtimeSnapshot.isPresent()) {
      return 1L;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    return market.isPresent() ? market.get().snapshot().lotSizeUnits().units() : 1L;
  }

  OrderSide ticketOrderSide() {
    return ticketSide == TicketSide.BUY ? OrderSide.BUY : OrderSide.SELL;
  }

  /** 在创建预览或提交命令前校验方向相关的数量规则。 */
  boolean validateTicketQuantity(long quantity) {
    if (quantitySatisfiesTicketGrid(quantity)) {
      return true;
    }
    setFeedback(quantityInputErrorMessage(), true);
    ui().render();
    return false;
  }

  boolean quantitySatisfiesTicketGrid(long quantity) {
    return ORDER_TICKET_QUANTITY_PROJECTION
        .project(ticketOrderSide(), Math.max(1L, activeLotSize()), quantity, null, null)
        .requestedQuantityValid();
  }

  String quantityInputErrorMessage() {
    if (ticketSide == TicketSide.SELL) {
      return label(
          "sxb.ui.input.whole_quantity", "Quantity must be a positive whole number of shares.");
    }
    return String.format(
        Locale.ROOT,
        label("sxb.ui.input.lot_quantity", "Quantity must be a positive multiple of %d shares."),
        Math.max(1L, activeLotSize()));
  }

  /** 把快捷按钮数量向上调整为至少一手。 */
  long normalizeQuickQuantity(long configuredQuantity) {
    long lotSize = Math.max(1L, activeLotSize());
    return ORDER_TICKET_QUANTITY_PROJECTION
        .project(ticketOrderSide(), lotSize, configuredQuantity, null, null)
        .normalizedQuantityUnits();
  }

  String defaultExitPlanPriceText() {
    if (!runtimeSnapshot.isPresent()) {
      return "";
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(runtimeSnapshot.get());
    return projected.hasExitPlanDefaultPrice
        ? priceText(Price.ofRaw(projected.exitPlanDefaultPriceRaw))
        : "";
  }

  String exitPlanPriceFromPercent(int bps) {
    if (!runtimeSnapshot.isPresent()) {
      return "";
    }
    CommittedSnapshotV1 snapshot = runtimeSnapshot.get();
    SessionPresenterRequestV1 request = sessionPresenterRequest(snapshot);
    request.exitPlanPercentBps = bps;
    SessionPresenterProjectionV1 projected = invokeSessionPresenter(snapshot, request);
    return projected != null && projected.hasExitPlanPriceFromPercent
        ? priceText(Price.ofRaw(projected.exitPlanPriceFromPercentRaw))
        : "";
  }

  Optional<Price> selectedEstimatedLiquidationPrice() {
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      return Optional.empty();
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(runtimeSnapshot.get());
    return projected.hasSelectedPositionLiquidationPrice
        ? Optional.of(Price.ofRaw(projected.selectedPositionLiquidationPriceRaw))
        : Optional.empty();
  }

  String exitPlanPriceFromDistance(int distanceBps) {
    if (!runtimeSnapshot.isPresent()) {
      return "";
    }
    CommittedSnapshotV1 snapshot = runtimeSnapshot.get();
    SessionPresenterRequestV1 request = sessionPresenterRequest(snapshot);
    request.exitPlanDistanceBps = distanceBps;
    SessionPresenterProjectionV1 projected = invokeSessionPresenter(snapshot, request);
    return projected != null && projected.hasExitPlanPriceFromDistance
        ? priceText(Price.ofRaw(projected.exitPlanPriceFromDistanceRaw))
        : "";
  }

  OptionalLong selectedCleanMarkRaw() {
    if (!runtimeSnapshot.isPresent()) {
      return OptionalLong.empty();
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(runtimeSnapshot.get());
    return projected.hasSelectedCleanMark
        ? OptionalLong.of(projected.selectedCleanMarkRaw)
        : OptionalLong.empty();
  }

  static long closeQuantity(long totalUnits, int percentage, long step) {
    SxbOp150ProjectSessionPresenterRequestV1T request =
        new SxbOp150ProjectSessionPresenterRequestV1T();
    request.setSchemaVersion(1L);
    request.setCloseTotalUnits(totalUnits);
    request.setClosePercentage(percentage);
    request.setCloseStep(step);
    try {
      ResponseEnvelopeV1T response =
          LiveRuntimeTypedInvocationV1.invoke(
              LiveOperation.PROJECT_SESSION_PRESENTER,
              request,
              LiveRuntimeOperationContextV1.Origin.OBSERVER,
              "session-presenter-close-quantity");
      LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
      return GeneratedLiveOperationBindingsV1.requireResultOp150(response).getCloseQuantityUnits();
    } catch (RuntimeException | LinkageError failure) {
      return 0L;
    }
  }

  static long clampMarginLeverageHalfUnits(int selectedHalfUnits, int maximumHalfUnits) {
    SxbOp150ProjectSessionPresenterRequestV1T request =
        new SxbOp150ProjectSessionPresenterRequestV1T();
    request.setSchemaVersion(1L);
    request.setTicketMarginLeverageHalfUnits(selectedHalfUnits);
    request.setMaximumMarginLeverageHalfUnits(maximumHalfUnits);
    SxbOp150ProjectSessionPresenterResultV1T result =
        invokeStatelessPresenter(request, "session-presenter-leverage");
    return result == null
        ? MarginLeverageV1.MIN_HALF_UNITS
        : result.getTicketEffectiveMarginLeverageHalfUnits();
  }

  long clampTicketMarginLeverageHalfUnits(int selectedHalfUnits) {
    return clampMarginLeverageHalfUnits(
        selectedHalfUnits, tradingSettings.maximumMarginLeverageHalfUnits());
  }

  String priceChangePercent(Price previous, Price current) {
    if (previous.raw() <= 0L) {
      return "-";
    }
    String key = "p:" + previous.raw() + ":" + current.raw();
    String cached = displayPercentTextCache.get(key);
    if (cached != null) {
      return cached;
    }
    SxbOp150ProjectSessionPresenterRequestV1T request =
        new SxbOp150ProjectSessionPresenterRequestV1T();
    request.setSchemaVersion(1L);
    request.setHasDisplayPriceChange(true);
    request.setDisplayPriceReferenceRaw(previous.raw());
    request.setDisplayPriceCurrentRaw(current.raw());
    SxbOp150ProjectSessionPresenterResultV1T result =
        invokeStatelessPresenter(request, "session-presenter-price-change");
    String text =
        result != null && result.getHasDisplayPriceChangePercent()
            ? formatPercentHundredths(result.getDisplayPriceChangePercentHundredths())
            : "-";
    displayPercentTextCache.put(key, text);
    return text;
  }

  String signedReturnPercent(long realizedPnlMinorUnits, long costMinorUnits) {
    if (costMinorUnits <= 0L) {
      return "-";
    }
    String key = "r:" + realizedPnlMinorUnits + ":" + costMinorUnits;
    String cached = displayPercentTextCache.get(key);
    if (cached != null) {
      return cached;
    }
    SxbOp150ProjectSessionPresenterRequestV1T request =
        new SxbOp150ProjectSessionPresenterRequestV1T();
    request.setSchemaVersion(1L);
    request.setHasDisplayReturn(true);
    request.setDisplayReturnPnlMinorUnits(realizedPnlMinorUnits);
    request.setDisplayReturnCostMinorUnits(costMinorUnits);
    SxbOp150ProjectSessionPresenterResultV1T result =
        invokeStatelessPresenter(request, "session-presenter-return");
    String text =
        result != null && result.getHasDisplayReturnPercent()
            ? formatPercentHundredths(result.getDisplayReturnPercentHundredths())
            : "-";
    displayPercentTextCache.put(key, text);
    return text;
  }

  static long orderFilledUnits(long requestedUnits, long remainingUnits) {
    SxbOp150ProjectSessionPresenterRequestV1T request =
        new SxbOp150ProjectSessionPresenterRequestV1T();
    request.setSchemaVersion(1L);
    request.setHasDisplayOrderQuantity(true);
    request.setDisplayOrderRequestedUnits(requestedUnits);
    request.setDisplayOrderRemainingUnits(remainingUnits);
    SxbOp150ProjectSessionPresenterResultV1T result =
        invokeStatelessPresenter(request, "session-presenter-order-filled");
    return result != null && result.getHasDisplayOrderFilledUnits()
        ? result.getDisplayOrderFilledUnits()
        : -1L;
  }

  private static SxbOp150ProjectSessionPresenterResultV1T invokeStatelessPresenter(
      SxbOp150ProjectSessionPresenterRequestV1T request, String context) {
    try {
      ResponseEnvelopeV1T response =
          LiveRuntimeTypedInvocationV1.invoke(
              LiveOperation.PROJECT_SESSION_PRESENTER,
              request,
              LiveRuntimeOperationContextV1.Origin.OBSERVER,
              context);
      LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
      return GeneratedLiveOperationBindingsV1.requireResultOp150(response);
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static String formatPercentHundredths(long hundredths) {
    BigDecimal change = BigDecimal.valueOf(hundredths, 2).stripTrailingZeros();
    String sign = change.signum() > 0 ? "+" : "";
    return sign + change.toPlainString() + "%";
  }

  /** 使用后端同一预占公式反推包含费用、冲击和价格缓冲后的最大可买整手数量。 */
  long maximumAffordableCashBuyQuantity(
      CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
    Objects.requireNonNull(market, "market");
    return sessionPresenterProjection(current).ticketMaximumAffordableCashQuantityUnits;
  }

  Price defaultConditionalPrice(FillStagedCommitMarketStateV1 market) {
    if (ticketMode == TicketMode.LIMIT && ticketSide == TicketSide.SELL) {
      return market.snapshot().ask();
    }
    return market.snapshot().bid();
  }

  String estimatedTicketValue(FillStagedCommitMarketStateV1 market) {
    Objects.requireNonNull(market, "market");
    if (!runtimeSnapshot.isPresent()) {
      return "-";
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(runtimeSnapshot.get());
    return projected.hasTicketEstimatedValue
        ? money(projected.ticketEstimatedValueMinorUnits)
        : "-";
  }

  /** 保证金票据使用风险快照中的可用保证金，现金余额不能再当作购买力展示。 */
  String ticketAvailableMarginText(CommittedSnapshotV1 current) {
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(current);
    return projected.hasTicketAvailableMargin
        ? money(projected.ticketAvailableMarginMinorUnits)
        : "-";
  }

  /** 现金提单最多只能动用未被保证金质押的部分，避免同一笔现金重复使用。 */
  long ticketSpendableCashMinorUnits(CommittedSnapshotV1 current) {
    // 这是购买力（min(自由现金, 可用保证金)），会随未实现盈亏变化；UI 必须使用独立的
    // “可动用现金”文案键，不能复用“现金余额”键，否则玩家会误以为真实现金在随行情波动。
    return sessionPresenterProjection(current).ticketSpendableCashMinorUnits;
  }

  String ticketSpendableCashText(CommittedSnapshotV1 current) {
    return money(ticketSpendableCashMinorUnits(current));
  }

  Optional<OrderTicketQuantityProjectionV1.EstimateV1> cashReservationEstimate(
      FillStagedCommitMarketStateV1 market, long quantity) {
    Objects.requireNonNull(market, "market");
    if (quantity <= 0L || !runtimeSnapshot.isPresent()) {
      return Optional.empty();
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(runtimeSnapshot.get());
    if (!projected.hasTicketCashReservation) {
      return Optional.empty();
    }
    return Optional.of(
        OrderTicketQuantityProjectionV1.EstimateV1.projected(
            projected.ticketCashReservationPrincipalMinorUnits,
            projected.ticketCashReservationFeeMinorUnits,
            projected.ticketCashReservationImpactMinorUnits,
            projected.ticketCashReservationTotalMinorUnits));
  }

  String ticketPositionLine(CommittedSnapshotV1 snapshot, String instrumentId) {
    PositionAggregateV1 aggregate =
        sessionPresenterProjection(snapshot).positionAggregatesById.get(instrumentId);
    if (aggregate == null) {
      return label("sxb.ui.company.position_units", "POSITION") + " 0";
    }
    if (aggregate.overflow || aggregate.signedCostMinor == Long.MIN_VALUE) {
      return label("sxb.ui.company.position_units", "POSITION") + " -";
    }
    long units = aggregate.signedUnits;
    long shortPositionUnits = aggregate.shortUnits;
    if (units <= 0L && shortPositionUnits <= 0L) {
      return label("sxb.ui.company.position_units", "POSITION") + " 0";
    }
    if (units <= 0L) {
      return label("sxb.ui.runtime.short_positions", "SHORT") + " " + shortPositionUnits;
    }
    String shortLine =
        shortPositionUnits > 0L
            ? "   " + label("sxb.ui.runtime.short_positions", "SHORT") + " " + shortPositionUnits
            : "";
    return label("sxb.ui.company.position_units", "POSITION")
        + " "
        + units
        + "   "
        + label("sxb.ui.workstation.average_cost", "AVG")
        + " "
        + aggregate.averageCostText
        + shortLine;
  }

  /** 同一标的存在智能委托时禁止再次提交，避免重复点击叠加完整资金预占。 */
  boolean rejectDuplicateAutoBatch(boolean autoBatch, String instrumentId) {
    if (!autoBatch || !runtimeSnapshot.isPresent()) {
      return false;
    }
    int existing = sessionPresenterProjection(runtimeSnapshot.get()).activeAutoBatchCount;
    if (existing <= 0) {
      return false;
    }
    setFeedback(
        String.format(
            Locale.ROOT,
            label("sxb.ui.ticket.auto_batch_duplicate", "该股票已有 %d 笔智能委托；请先撤销，不能连续点击重复冻结资金。"),
            existing),
        true);
    ui().render();
    return true;
  }

  Optional<CommittedOrderContext> committedOrderContext() {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return Optional.empty();
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      ui().render();
      return Optional.empty();
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current.get());
    if (!selected.isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      ui().render();
      return Optional.empty();
    }
    CommittedSnapshotV1 runtimeState = current.get();
    FillStagedCommitMarketStateV1 market = selected.get();
    return Optional.of(
        new CommittedOrderContext(
            runtimeState.observation().generationId(),
            market.snapshot().instrumentId(),
            market.snapshot().tick(),
            market.snapshot().bid(),
            market.snapshot().ask()));
  }

  /**
   * 玩家提交订单前把市场推进到当前战役日。
   *
   * <p>日频市场不再由盘中开闭市状态阻塞交易；只读时钟仍必须和游戏日历对齐，避免使用前一日的 tick 和报价构造命令。
   */
  boolean synchronizeRuntimeClockForCommand() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      runtimeSnapshot = refreshRuntimeSessionForCommand();
      return false;
    }
    boolean aligned =
        runtimeProvider.alignMarketClockForCommand(
            StarsectorCampaignTime.normalizeTimestamp(
                Global.getSector().getClock().getTimestamp()));
    runtimeSnapshot = refreshRuntimeSessionForCommand();
    return aligned;
  }

  void setClockAlignmentFeedback() {
    setFeedback(
        label(
            "sxb.ui.order.clock_not_aligned",
            "The market time is still catching up. Please try again in a moment."),
        true);
    ui().render();
  }

  OptionalLong sellableQuantity(Optional<CommittedSnapshotV1> current) {
    if (!current.isPresent() || !selectedMarket(current.get()).isPresent()) {
      return OptionalLong.empty();
    }
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(current.get());
    return projected.hasSellableLongUnits
        ? OptionalLong.of(projected.sellableLongUnits)
        : OptionalLong.empty();
  }

  /** 从同一已提交风险视图汇总当前标的的空头单位，供回补 MAX 使用。 */
  OptionalLong shortUnits(CommittedSnapshotV1 snapshot, String instrumentId) {
    if (instrumentId == null || instrumentId.isEmpty()) {
      return OptionalLong.empty();
    }
    PositionAggregateV1 aggregate =
        sessionPresenterProjection(snapshot).positionAggregatesById.get(instrumentId);
    return aggregate != null && aggregate.shortUnits > 0L
        ? OptionalLong.of(aggregate.shortUnits)
        : OptionalLong.empty();
  }

  String terminationResultText(TerminationSettlementResultV1 result) {
    StringBuilder text =
        new StringBuilder(label("sxb.ui.company.settlement_result", "Termination settlement"))
            .append(": ")
            .append(settlementStatusText(result.status()));
    if (result.cashflow().isPresent()) {
      text.append(" | ")
          .append(label("sxb.ui.company.net_cashflow", "Net cashflow"))
          .append(": ")
          .append(money(result.cashflow().get().netCashflow().minorUnits()))
          .append(" | ")
          .append(label("sxb.ui.company.debt_increase", "Debt"))
          .append(": ")
          .append(money(result.cashflow().get().debtIncrease().minorUnits()));
    }
    result
        .reasonCode()
        .ifPresent(reason -> text.append(" | ").append(settlementReasonText(reason)));
    return text.toString();
  }

  static boolean terminationNeedsAttention(TerminationSettlementResultV1 result) {
    return result.status() != TerminationSettlementStatusV1.APPLIED
        && result.status() != TerminationSettlementStatusV1.REPLAYED;
  }

  WalletRecoverySnapshotV1 walletRecoverySnapshot() {
    try {
      return commandProvider.walletRecoverySnapshot();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][WALLET] Recovery status projection failed.", failure);
      return WalletRecoverySnapshotV1.unavailable("wallet-recovery-projection-failed");
    }
  }

  String walletRecoveryBlockedText() {
    return label(
        "sxb.ui.wallet.operations_blocked",
        "Wallet operations are safety-locked. Save and fully reload the campaign before retrying.");
  }

  String resultText(OrderResultV1 result) {
    StringBuilder text =
        new StringBuilder(label("sxb.ui.order.result", "Order result"))
            .append(": ")
            .append(orderCommandStatusText(result.status()));
    result.reasonCode().ifPresent(reason -> text.append(" | ").append(orderReasonText(reason)));
    result
        .orderView()
        .ifPresent(
            view -> {
              OrderV2 order = view.order();
              long filled =
                  orderFilledUnits(
                      order.requestedQuantity().units(), order.remainingQuantity().units());
              text.append(" | ")
                  .append(label("sxb.ui.order.filled_quantity", "已成交"))
                  .append(" ")
                  .append(filled < 0L ? "-" : Long.toString(filled))
                  .append("/")
                  .append(order.requestedQuantity().units());
              if (order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE
                  && order.remainingQuantity().units() > 0L) {
                text.append(" | ")
                    .append(label("sxb.ui.order.batch_remaining", "智能剩余"))
                    .append(" ")
                    .append(order.remainingQuantity().units());
              }
            });
    return text.toString();
  }

  String walletResultText(WalletShortTransactionResultV1 result) {
    StringBuilder text =
        new StringBuilder(label("sxb.ui.wallet.result", "Wallet result"))
            .append(": ")
            .append(walletOutcomeText(result.outcome()));
    if (result.ledgerAppliedAmount().minorUnits() > 0L) {
      text.append(" | ")
          .append(label("sxb.ui.wallet.amount", "Applied"))
          .append(": ")
          .append(money(result.ledgerAppliedAmount().minorUnits()));
    }
    if (walletNeedsAttention(result)) {
      text.append(" | ")
          .append(
              label(
                  "sxb.ui.wallet.feedback_hint",
                  "If the status does not update, save and fully reload the campaign."));
    }
    return text.toString();
  }

  static boolean isError(OrderResultV1 result) {
    return result.status() == OrderCommandStatusV1.REJECTED
        || result.status() == OrderCommandStatusV1.RECOVERY_REQUIRED;
  }

  static boolean walletNeedsAttention(WalletShortTransactionResultV1 result) {
    return result.outcome() != WalletSagaOutcome.COMPLETED;
  }

  void setFeedback(String message, boolean error) {
    feedback = message;
    feedbackError = error;
  }

  String nextCommandSuffix(String action) {
    commandSequence++;
    // nanoTime 区分重开的对话框和进程内回调，commandSequence 区分同一时钟值内的命令；这些 ID 只标识尝试，经济幂等仍由内核命令字段和日志保证。
    return action
        + "-"
        + Long.toUnsignedString(System.nanoTime())
        + "-"
        + Long.toUnsignedString(commandSequence);
  }

  static String shortId(String value) {
    // 此值仅用于展示，绝不能作为命令身份。
    return value.substring(0, Math.min(10, value.length()));
  }

  String label(String key, String fallback) {
    return localization.text(key, fallback);
  }

  String workspaceLabel(WorkspaceId workspace) {
    WorkspaceId canonical = WorkspaceId.canonicalForNavigation(workspace);
    // 穷尽式 switch 让新增 WorkspaceId 在编译期就必须补齐导航文案；此前默认分支漏掉
    // PORTHOLE 会直接阻断终端标题栏构造，且离线预览使用独立硬编码导航无法暴露该错误。
    String fallback =
        switch (canonical) {
          case MARKETS -> "Markets";
          case INSTRUMENT -> "Trade";
          case ORDERS -> "Orders";
          case ACCOUNT -> "Account";
          case COMPANY_RESEARCH -> "Company";
          case PORTHOLE -> "Porthole";
          case DIAGNOSTICS -> "Diagnostics";
          case OVERVIEW ->
              throw new IllegalStateException(
                  "OVERVIEW must be canonicalized before navigation labeling");
        };
    return label(canonical.labelKey(), fallback);
  }

  String workspaceNavigationLabel(WorkspaceId workspace) {
    if (workspace == WorkspaceId.INSTRUMENT) {
      return label("sxb.ui.nav.instrument_short", "Trade");
    }
    if (workspace == WorkspaceId.COMPANY_RESEARCH) {
      return label("sxb.ui.nav.company_short", "Company");
    }
    return workspaceLabel(workspace);
  }

  static WorkspaceId parseWorkspace(String id) {
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      if (workspace.id().equals(id)) {
        return WorkspaceId.canonicalForNavigation(workspace);
      }
    }
    throw new IllegalArgumentException("unknown workspace id: " + id);
  }

  static <T> List<T> limited(List<T> values, int maximum) {
    if (values.size() <= maximum) {
      return values;
    }
    return new ArrayList<T>(values.subList(0, maximum));
  }
}
