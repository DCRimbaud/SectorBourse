/*
 * 职责：把 ABI122 单一 committed 宿主快照与 ABI124 分页价格历史映射成终端只读会话。
 * 边界：Java 只接收 Rust 已验证的闭合 DTO，不计算持仓市值、可提现金额、历史窗口或业务闭包。
 * 线程/生命周期：全部读取由 Rust live handle 的 owner 线程执行；关闭只关闭底层句柄。
 * 失败语义：缺失账户、代际围栏或协议字段不闭合时 fail closed，不构造部分读取模型。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.MarketDayOpenCarryV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp148ProjectSessionMarketViewRequestV1T;
import sxb.protocol.SxbOp149ProjectSessionWorkstationContextRequestV1T;
import sxb.protocol.SxbOp150ProjectSessionPresenterRequestV1T;
import sxb.protocol.SxbSessionMarketBreadthViewV1T;
import sxb.protocol.SxbSessionMarketCatalogMetadataV1T;
import sxb.protocol.SxbSessionMarketFilterSummaryPartV1T;
import sxb.protocol.SxbSessionMarketInstrumentMetadataV1T;
import sxb.protocol.SxbSessionMarketMarketReturnViewV1T;
import sxb.protocol.SxbSessionMarketScreenerRowV1T;
import sxb.protocol.SxbSessionMarketSectorAggregateViewV1T;
import sxb.protocol.SxbSessionMarketSectorBreadthRowV1T;
import sxb.protocol.SxbSessionPresenterOrderFactV1T;
import sxb.protocol.SxbSessionPresenterPositionAggregateV1T;
import sxb.protocol.SxbSessionPresenterSupplyClassificationV1T;
import sxb.protocol.SxbSessionPresenterSupplyCommodityV1T;
import sxb.protocol.SxbSessionPresenterSupplyIndustryV1T;
import sxb.protocol.SxbSessionPresenterSupplyMarketV1T;

/** Rust ABI122/124 驱动的终端只读会话。 */
public final class RustTradingRuntimeSessionV1 implements TradingRuntimeSessionV1, AutoCloseable {
  private static final Logger LOG = Logger.getLogger(RustTradingRuntimeSessionV1.class);

  private final RustAuthoritativeCashSessionV1 cashSession;
  private final LiveRuntimeDomainAdapterV1 client;
  private final String accountId;
  private final GenerationId generationId;
  private final String riskPolicyId;

  private LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 cachedHostSnapshot;
  private String cachedHostSnapshotAccountId;
  private TradingRuntimeSessionV1.CommittedSnapshotV1 cachedSnapshot;
  private String cachedSnapshotAccountId;
  private int cachedTicksPerDay;

  /**
   * 创建绑定单一 Rust 权威现金会话和账户的终端只读会话。
   *
   * @param cashSession Rust 权威现金会话
   * @param accountId 终端账户身份
   * @param generationId Rust committed observation 的 generation 围栏
   * @param riskPolicyId Rust 风险策略身份
   */
  public RustTradingRuntimeSessionV1(
      RustAuthoritativeCashSessionV1 cashSession,
      String accountId,
      GenerationId generationId,
      String riskPolicyId) {
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.client = cashSession.liveRuntimeClient();
    this.accountId = requireText(accountId, "accountId");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.riskPolicyId = requireText(riskPolicyId, "riskPolicyId");
  }

  /** 返回底层 Rust 现金会话，供交易命令组合根复用。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The composition root owns this live handle and must use the same owner thread.")
  public RustCashTradingReadPortV1 cashSession() {
    return cashSession;
  }

  @Override
  public Optional<String> committedRevisionKey(String requestedAccountId) {
    return Optional.of(
        readHostSnapshot(requireText(requestedAccountId, "accountId")).revisionKey());
  }

  @Override
  public TradingRuntimeSessionV1.CommittedSnapshotV1 readSnapshot(String requestedAccountId) {
    String requiredAccountId = requireText(requestedAccountId, "accountId");
    LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 host =
        readHostSnapshot(requiredAccountId);
    if (cachedSnapshot != null
        && requiredAccountId.equals(cachedSnapshotAccountId)
        && cachedSnapshot.observation().equals(host.account().observation())
        && cachedSnapshot.revisionKey().equals(host.revisionKey())) {
      return cachedSnapshot;
    }
    RustCashTradingReadPortV1.RiskWithCircuitBreakersV1 risk =
        cashSession.mapHostRuntimeRisk(requiredAccountId, riskPolicyId, host);
    TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot =
        new TradingRuntimeSessionV1.CommittedSnapshotV1(
            host.account().observation(),
            host.revisionKey(),
            host.account(),
            host.orders(),
            host.markets(),
            host.primary(),
            host.previousCleanMarks(),
            host.recentCleanMarks(),
            Optional.ofNullable(risk.riskResult()),
            risk.circuitBreakers(),
            host.positionValueMinorUnits(),
            host.availableToWithdrawMinorUnits(),
            host.observation().operationId().orElse(null),
            host.observation().attemptId().orElse(null));
    cachedSnapshot = snapshot;
    cachedSnapshotAccountId = requiredAccountId;
    return snapshot;
  }

  /**
   * 通过 ABI148 在同一 handle 栅栏内批量投影市场与公司视图。
   *
   * <p>请求只携带 UI 状态和本地化显示名；排序、过滤、聚合、收益与语义色全部由 Rust committed 状态计算。响应数组必须完整且字段闭合，否则失败关闭。
   */
  @Override
  public Optional<TradingRuntimeSessionV1.SessionMarketProjectionV1> projectSessionMarket(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      TradingRuntimeSessionV1.SessionMarketRequestV1 request) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(request, "request");
    SxbOp148ProjectSessionMarketViewRequestV1T wire =
        new SxbOp148ProjectSessionMarketViewRequestV1T();
    wire.setSchemaVersion(1L);
    wire.setExpectedGeneration(snapshot.observation().generationId().value());
    wire.setExpectedSequence(snapshot.observation().sequence());
    wire.setAccountId(snapshot.account().accountId());
    wire.setAssetFilter(requireText(request.assetFilter, "assetFilter"));
    wire.setMarketSort(requireText(request.marketSort, "marketSort"));
    wire.setGroupByFaction(request.groupByFaction);
    wire.setMarketPerformancePeriod(
        requireText(request.marketPerformancePeriod, "marketPerformancePeriod"));
    if (request.marketSectorFilter != null) {
      wire.setMarketSectorFilter(request.marketSectorFilter);
    }
    wire.setWatchlistInstrumentIds(stringArray(request.watchlistInstrumentIds, "watchlist"));
    if (request.selectedInstrumentId != null) {
      wire.setSelectedInstrumentId(request.selectedInstrumentId);
    }
    wire.setCompanySearchQuery(
        request.companySearchQuery == null ? "" : request.companySearchQuery);
    if (request.companyFactionFilterId != null) {
      wire.setCompanyFactionFilterId(request.companyFactionFilterId);
    }
    if (request.companyIndustryFilterId != null) {
      wire.setCompanyIndustryFilterId(request.companyIndustryFilterId);
    }
    if (request.companyStatusFilter != null) {
      wire.setCompanyStatusFilter(request.companyStatusFilter);
    }
    wire.setVisibleFactionIds(stringArray(request.visibleFactionIds, "visibleFactions"));
    if (request.sharesOutstandingUnits != null) {
      if (request.sharesOutstandingUnits <= 0L) {
        throw new IllegalArgumentException("sharesOutstandingUnits must be positive");
      }
      wire.setHasSharesOutstandingUnits(true);
      wire.setSharesOutstandingUnits(request.sharesOutstandingUnits);
    }
    wire.setInstrumentMetadata(instrumentMetadata(request.instrumentMetadata));
    wire.setCatalogMetadata(catalogMetadata(request.catalogMetadata));
    ResponseEnvelopeV1T response =
        readStage(
            "MKT",
            () ->
                LiveRuntimeTypedInvocationV1.invokeWithHandle(
                    cashSession.handleId(),
                    LiveOperation.PROJECT_SESSION_MARKET_VIEW,
                    wire,
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "session-market:"
                        + snapshot.observation().sequence()
                        + ":"
                        + request.assetFilter
                        + ":"
                        + request.marketSort
                        + ":"
                        + request.marketPerformancePeriod));
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return Optional.of(projection(GeneratedLiveOperationBindingsV1.requireResultOp148(response)));
  }

  /**
   * 通过 ABI149 在同一 handle 栅栏内批量投影工作台账户与订单上下文。
   *
   * <p>请求只携带 committed observation 栅栏和账户身份；净资产、冻结资金、风险 tone 与订单计数全部由 Rust 计算，字段不闭合时失败关闭。
   */
  @Override
  public Optional<TradingRuntimeSessionV1.SessionWorkstationContextV1>
      projectSessionWorkstationContext(TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    SxbOp149ProjectSessionWorkstationContextRequestV1T wire =
        new SxbOp149ProjectSessionWorkstationContextRequestV1T();
    wire.setSchemaVersion(1L);
    wire.setExpectedGeneration(snapshot.observation().generationId().value());
    wire.setExpectedSequence(snapshot.observation().sequence());
    wire.setAccountId(snapshot.account().accountId());
    ResponseEnvelopeV1T response =
        readStage(
            "OBS",
            () ->
                LiveRuntimeTypedInvocationV1.invokeWithHandle(
                    cashSession.handleId(),
                    LiveOperation.PROJECT_SESSION_WORKSTATION_CONTEXT,
                    wire,
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "session-workstation:"
                        + snapshot.observation().sequence()
                        + ":"
                        + snapshot.account().accountId()));
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return Optional.of(
        workstationContext(GeneratedLiveOperationBindingsV1.requireResultOp149(response)));
  }

  /**
   * 通过 ABI150 在同一 handle 栅栏内批量投影会话交易 Presenter 只读事实。
   *
   * <p>请求只携带 committed observation 栅栏、账户/标的身份和票据/退出计划 UI 输入；成本、杠杆、容量与平仓数量全部由 Rust 计算。
   */
  @Override
  public Optional<TradingRuntimeSessionV1.SessionPresenterProjectionV1> projectSessionPresenter(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
      TradingRuntimeSessionV1.SessionPresenterRequestV1 request) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(request, "request");
    SxbOp150ProjectSessionPresenterRequestV1T wire =
        new SxbOp150ProjectSessionPresenterRequestV1T();
    wire.setSchemaVersion(1L);
    wire.setExpectedGeneration(snapshot.observation().generationId().value());
    wire.setExpectedSequence(snapshot.observation().sequence());
    wire.setAccountId(snapshot.account().accountId());
    if (request.selectedInstrumentId != null) {
      wire.setSelectedInstrumentId(request.selectedInstrumentId);
    }
    wire.setTicketSide(requireText(request.ticketSide, "ticketSide"));
    wire.setTicketMode(requireText(request.ticketMode, "ticketMode"));
    wire.setTicketFinancing(requireText(request.ticketFinancing, "ticketFinancing"));
    wire.setTicketMarginLeverageHalfUnits(request.ticketMarginLeverageHalfUnits);
    wire.setMaximumMarginLeverageHalfUnits(request.maximumMarginLeverageHalfUnits);
    wire.setHasTicketQuantity(request.hasTicketQuantity);
    wire.setTicketQuantityUnits(request.ticketQuantityUnits);
    wire.setHasConditionalPrice(request.hasConditionalPrice);
    wire.setConditionalPriceRaw(request.conditionalPriceRaw);
    wire.setOrderTimeInForce(requireText(request.orderTimeInForce, "orderTimeInForce"));
    wire.setPositionClosePercentage(request.positionClosePercentage);
    wire.setExitPlanMode(requireText(request.exitPlanMode, "exitPlanMode"));
    wire.setExitPlanTriggerBasis(requireText(request.exitPlanTriggerBasis, "exitPlanTriggerBasis"));
    wire.setExitPlanPercentBps(request.exitPlanPercentBps);
    wire.setExitPlanTrailingDistanceBps(request.exitPlanTrailingDistanceBps);
    wire.setExitPlanDistanceBps(request.exitPlanDistanceBps);
    wire.setExitPlanQuantityPercentage(request.exitPlanQuantityPercentage);
    wire.setStopTriggerDiscountBps(request.stopTriggerDiscountBps);
    if (request.selectedOrderId != null) {
      wire.setSelectedOrderId(request.selectedOrderId);
    }
    wire.setHasDisplayPriceChange(request.hasDisplayPriceChange);
    wire.setDisplayPriceReferenceRaw(request.displayPriceReferenceRaw);
    wire.setDisplayPriceCurrentRaw(request.displayPriceCurrentRaw);
    wire.setHasDisplayReturn(request.hasDisplayReturn);
    wire.setDisplayReturnPnlMinorUnits(request.displayReturnPnlMinorUnits);
    wire.setDisplayReturnCostMinorUnits(request.displayReturnCostMinorUnits);
    wire.setHasDisplayOrderQuantity(request.hasDisplayOrderQuantity);
    wire.setDisplayOrderRequestedUnits(request.displayOrderRequestedUnits);
    wire.setDisplayOrderRemainingUnits(request.displayOrderRemainingUnits);
    wire.setHasDisplayCompanySupply(request.hasDisplayCompanySupply);
    wire.setDisplayCompanySectorId(
        request.displayCompanySectorId == null ? "" : request.displayCompanySectorId);
    wire.setDisplayCompanyFactionId(
        request.displayCompanyFactionId == null ? "" : request.displayCompanyFactionId);
    wire.setDisplayCompanyCoveredMarketIds(
        stringArray(request.displayCompanyCoveredMarketIds, "displayCompanyCoveredMarketIds"));
    wire.setDisplayCompanyMaximumCommodities(request.displayCompanyMaximumCommodities);
    if (request.hasDisplayCompanySupply) {
      List<SxbSessionPresenterSupplyMarketV1T> markets =
          new ArrayList<SxbSessionPresenterSupplyMarketV1T>(request.displayCompanyMarkets.size());
      for (TradingRuntimeSessionV1.SupplyMarketV1 value : request.displayCompanyMarkets) {
        if (value == null) {
          throw new IllegalArgumentException("displayCompanyMarkets contains null");
        }
        SxbSessionPresenterSupplyMarketV1T market = new SxbSessionPresenterSupplyMarketV1T();
        market.setMarketId(requireText(value.marketId, "supplyMarket.marketId"));
        List<SxbSessionPresenterSupplyIndustryV1T> industries =
            new ArrayList<SxbSessionPresenterSupplyIndustryV1T>(value.industries.size());
        for (TradingRuntimeSessionV1.SupplyIndustryV1 industry : value.industries) {
          if (industry == null) {
            throw new IllegalArgumentException("supplyMarket.industries contains null");
          }
          SxbSessionPresenterSupplyIndustryV1T target = new SxbSessionPresenterSupplyIndustryV1T();
          target.setIndustryId(requireText(industry.industryId, "supplyIndustry.industryId"));
          target.setSupplyCommodityIds(
              stringArray(industry.supplyCommodityIds, "supplyIndustry.supplyCommodityIds"));
          industries.add(target);
        }
        market.setIndustries(industries.toArray(new SxbSessionPresenterSupplyIndustryV1T[0]));
        List<SxbSessionPresenterSupplyCommodityV1T> commodities =
            new ArrayList<SxbSessionPresenterSupplyCommodityV1T>(value.commodities.size());
        for (TradingRuntimeSessionV1.SupplyCommodityV1 commodity : value.commodities) {
          if (commodity == null) {
            throw new IllegalArgumentException("supplyMarket.commodities contains null");
          }
          SxbSessionPresenterSupplyCommodityV1T target =
              new SxbSessionPresenterSupplyCommodityV1T();
          target.setCommodityId(requireText(commodity.commodityId, "supplyCommodity.commodityId"));
          target.setDisplayName(commodity.displayName == null ? "" : commodity.displayName);
          target.setAvailableUnits(commodity.availableUnits);
          target.setMaxSupplyUnits(commodity.maxSupplyUnits);
          target.setIllegal(commodity.illegal);
          target.setSupplyLegal(commodity.supplyLegal);
          commodities.add(target);
        }
        market.setCommodities(commodities.toArray(new SxbSessionPresenterSupplyCommodityV1T[0]));
        markets.add(market);
      }
      wire.setDisplayCompanyMarkets(markets.toArray(new SxbSessionPresenterSupplyMarketV1T[0]));
      List<SxbSessionPresenterSupplyClassificationV1T> classifications =
          new ArrayList<SxbSessionPresenterSupplyClassificationV1T>(
              request.displayCompanyClassifications.size());
      for (TradingRuntimeSessionV1.SupplyClassificationV1 value :
          request.displayCompanyClassifications) {
        if (value == null) {
          throw new IllegalArgumentException("displayCompanyClassifications contains null");
        }
        SxbSessionPresenterSupplyClassificationV1T target =
            new SxbSessionPresenterSupplyClassificationV1T();
        target.setClassified(value.classified);
        target.setSectorId(value.sectorId == null ? "" : value.sectorId);
        target.setMarketId(requireText(value.marketId, "supplyClassification.marketId"));
        target.setNormalizedFactionId(
            requireText(value.normalizedFactionId, "supplyClassification.normalizedFactionId"));
        target.setIndustryId(requireText(value.industryId, "supplyClassification.industryId"));
        classifications.add(target);
      }
      wire.setDisplayCompanyClassifications(
          classifications.toArray(new SxbSessionPresenterSupplyClassificationV1T[0]));
    } else {
      wire.setDisplayCompanyMarkets(new SxbSessionPresenterSupplyMarketV1T[0]);
      wire.setDisplayCompanyClassifications(new SxbSessionPresenterSupplyClassificationV1T[0]);
    }
    ResponseEnvelopeV1T response =
        readStage(
            "OBS",
            () ->
                LiveRuntimeTypedInvocationV1.invokeWithHandle(
                    cashSession.handleId(),
                    LiveOperation.PROJECT_SESSION_PRESENTER,
                    wire,
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "session-presenter:"
                        + snapshot.observation().sequence()
                        + ":"
                        + Objects.toString(request.selectedInstrumentId, "")));
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return Optional.of(
        sessionPresenterProjection(GeneratedLiveOperationBindingsV1.requireResultOp150(response)));
  }

  private static TradingRuntimeSessionV1.SessionMarketProjectionV1 projection(
      sxb.protocol.SxbOp148ProjectSessionMarketViewResultV1T source) {
    if (source == null) {
      throw new IllegalStateException("session market projection is null");
    }
    TradingRuntimeSessionV1.SessionMarketProjectionV1 result =
        new TradingRuntimeSessionV1.SessionMarketProjectionV1();
    result.sortedMarketIds = stringList(source.getSortedMarketIds(), "sortedMarketIds");
    result.heldInstrumentIds = stringList(source.getHeldInstrumentIds(), "heldInstrumentIds");
    result.activeOrderInstrumentIds =
        stringList(source.getActiveOrderInstrumentIds(), "activeOrderInstrumentIds");
    result.catalogBackedInstrumentIds =
        stringList(source.getCatalogBackedInstrumentIds(), "catalogBackedInstrumentIds");
    result.economicCoverageInstrumentIds =
        stringList(source.getEconomicCoverageInstrumentIds(), "economicCoverageInstrumentIds");
    result.companyInstrumentIds =
        stringList(source.getCompanyInstrumentIds(), "companyInstrumentIds");
    result.companySelectionKeys =
        stringList(source.getCompanySelectionKeys(), "companySelectionKeys");
    result.companyCatalogCandidateIds =
        stringList(source.getCompanyCatalogCandidateIds(), "companyCatalogCandidateIds");
    result.companyFactionFilterIds =
        stringList(source.getCompanyFactionFilterIds(), "companyFactionFilterIds");
    result.companyIndustryFilterIds =
        stringList(source.getCompanyIndustryFilterIds(), "companyIndustryFilterIds");
    result.companyFiltersActive = source.getCompanyFiltersActive();
    List<TradingRuntimeSessionV1.FilterSummaryPartV1> summaryParts =
        new ArrayList<TradingRuntimeSessionV1.FilterSummaryPartV1>();
    for (SxbSessionMarketFilterSummaryPartV1T part :
        requireArray(source.getCompanyFilterSummaryParts(), "companyFilterSummaryParts")) {
      if (part == null) {
        throw new IllegalStateException("companyFilterSummaryParts contains null");
      }
      String kind = requireText(part.getKind(), "filterSummary.kind");
      String value = requireText(part.getValue(), "filterSummary.value");
      TradingRuntimeSessionV1.FilterSummaryPartV1 item =
          new TradingRuntimeSessionV1.FilterSummaryPartV1();
      item.kind = kind;
      item.value = value;
      summaryParts.add(item);
    }
    result.companyFilterSummaryParts = Collections.unmodifiableList(summaryParts);
    result.screenerFilteredIds = stringList(source.getScreenerFilteredIds(), "screenerFilteredIds");
    List<TradingRuntimeSessionV1.ScreenerRowV1> rows =
        new ArrayList<TradingRuntimeSessionV1.ScreenerRowV1>();
    Map<String, TradingRuntimeSessionV1.ScreenerRowV1> rowsById =
        new LinkedHashMap<String, TradingRuntimeSessionV1.ScreenerRowV1>();
    for (SxbSessionMarketScreenerRowV1T value :
        requireArray(source.getScreenerRows(), "screenerRows")) {
      TradingRuntimeSessionV1.ScreenerRowV1 row = screenerRow(value);
      if (rowsById.put(row.instrumentId, row) != null) {
        throw new IllegalStateException("duplicate screener row instrumentId");
      }
      rows.add(row);
    }
    result.screenerRows = Collections.unmodifiableList(rows);
    result.screenerRowsById = Collections.unmodifiableMap(rowsById);
    List<TradingRuntimeSessionV1.SectorAggregateV1> sectors =
        new ArrayList<TradingRuntimeSessionV1.SectorAggregateV1>();
    Set<String> sectorIds = new LinkedHashSet<String>();
    for (SxbSessionMarketSectorAggregateViewV1T value :
        requireArray(source.getSectorAggregates(), "sectorAggregates")) {
      TradingRuntimeSessionV1.SectorAggregateV1 aggregate = sectorAggregate(value);
      if (!sectorIds.add(aggregate.sectorId)) {
        throw new IllegalStateException("duplicate sector aggregate");
      }
      sectors.add(aggregate);
    }
    result.sectorAggregates = Collections.unmodifiableList(sectors);
    List<TradingRuntimeSessionV1.SectorBreadthRowV1> breadth =
        new ArrayList<TradingRuntimeSessionV1.SectorBreadthRowV1>();
    for (SxbSessionMarketSectorBreadthRowV1T value :
        requireArray(source.getSectorBreadthRows(), "sectorBreadthRows")) {
      if (value == null) {
        throw new IllegalStateException("sectorBreadthRows contains null");
      }
      TradingRuntimeSessionV1.SectorBreadthRowV1 row =
          new TradingRuntimeSessionV1.SectorBreadthRowV1();
      row.name = requireText(value.getName(), "sectorBreadth.name");
      row.hasChange = value.getHasChange();
      row.averageRatio = value.getAverageRatio();
      if (!Double.isFinite(row.averageRatio)) {
        throw new IllegalStateException("sector breadth averageRatio is not finite");
      }
      breadth.add(row);
    }
    result.sectorBreadthRows = Collections.unmodifiableList(breadth);
    List<TradingRuntimeSessionV1.MarketReturnViewV1> returns =
        new ArrayList<TradingRuntimeSessionV1.MarketReturnViewV1>();
    Map<String, TradingRuntimeSessionV1.MarketReturnViewV1> returnsById =
        new LinkedHashMap<String, TradingRuntimeSessionV1.MarketReturnViewV1>();
    for (SxbSessionMarketMarketReturnViewV1T value :
        requireArray(source.getMarketReturns(), "marketReturns")) {
      TradingRuntimeSessionV1.MarketReturnViewV1 view = marketReturn(value);
      if (returnsById.put(view.instrumentId, view) != null) {
        throw new IllegalStateException("duplicate market return instrumentId");
      }
      returns.add(view);
    }
    result.marketReturns = Collections.unmodifiableList(returns);
    result.marketReturnsById = Collections.unmodifiableMap(returnsById);
    result.marketBreadth = marketBreadth(source.getMarketBreadth(), "marketBreadth");
    result.screenerBreadth = marketBreadth(source.getScreenerBreadth(), "screenerBreadth");
    result.hasBestPeriodPerformer = source.getHasBestPeriodPerformer();
    result.bestPeriodInstrumentId =
        projectionReturnId(
            result.hasBestPeriodPerformer,
            source.getBestPeriodInstrumentId(),
            "bestPeriodInstrumentId",
            returnsById);
    result.hasWorstPeriodPerformer = source.getHasWorstPeriodPerformer();
    result.worstPeriodInstrumentId =
        projectionReturnId(
            result.hasWorstPeriodPerformer,
            source.getWorstPeriodInstrumentId(),
            "worstPeriodInstrumentId",
            returnsById);
    return result;
  }

  private static TradingRuntimeSessionV1.MarketBreadthViewV1 marketBreadth(
      SxbSessionMarketBreadthViewV1T source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is missing");
    }
    TradingRuntimeSessionV1.MarketBreadthViewV1 result =
        new TradingRuntimeSessionV1.MarketBreadthViewV1();
    result.advancing = nonNegativeInt(source.getAdvancing(), label + ".advancing");
    result.declining = nonNegativeInt(source.getDeclining(), label + ".declining");
    result.unchanged = nonNegativeInt(source.getUnchanged(), label + ".unchanged");
    result.pending = nonNegativeInt(source.getPending(), label + ".pending");
    result.failed = nonNegativeInt(source.getFailed(), label + ".failed");
    return result;
  }

  private static String projectionReturnId(
      boolean present,
      String value,
      String label,
      Map<String, TradingRuntimeSessionV1.MarketReturnViewV1> returnsById) {
    if (!present) {
      if (value != null && !value.isEmpty()) {
        throw new IllegalStateException(label + " is present while flag is false");
      }
      return "";
    }
    String checked = requireText(value, label);
    if (!returnsById.containsKey(checked)) {
      throw new IllegalStateException(label + " is absent from marketReturns");
    }
    return checked;
  }

  private static TradingRuntimeSessionV1.SessionWorkstationContextV1 workstationContext(
      sxb.protocol.SxbOp149ProjectSessionWorkstationContextResultV1T source) {
    if (source == null) {
      throw new IllegalStateException("session workstation context is null");
    }
    TradingRuntimeSessionV1.SessionWorkstationContextV1 result =
        new TradingRuntimeSessionV1.SessionWorkstationContextV1();
    result.hasNetAssets = source.getHasNetAssets();
    result.netAssetsMinorUnits = source.getNetAssetsMinorUnits();
    if (!result.hasNetAssets && result.netAssetsMinorUnits != 0L) {
      throw new IllegalStateException("netAssets is non-zero while flag is false");
    }
    result.hasFrozenMinorUnits = source.getHasFrozenMinorUnits();
    result.frozenMinorUnits = source.getFrozenMinorUnits();
    if (!result.hasFrozenMinorUnits && result.frozenMinorUnits != 0L) {
      throw new IllegalStateException("frozen funds is non-zero while flag is false");
    }
    if (result.hasFrozenMinorUnits && result.frozenMinorUnits < 0L) {
      throw new IllegalStateException("frozen funds must be non-negative");
    }
    result.riskTone = requireRiskTone(source.getRiskTone());
    result.completedOrderCount =
        nonNegativeInt(source.getCompletedOrderCount(), "completedOrderCount");
    result.cancelledOrderCount =
        nonNegativeInt(source.getCancelledOrderCount(), "cancelledOrderCount");
    result.expiredOrderCount = nonNegativeInt(source.getExpiredOrderCount(), "expiredOrderCount");
    result.rejectedOrderCount =
        nonNegativeInt(source.getRejectedOrderCount(), "rejectedOrderCount");
    result.activeBuyOrderCount =
        nonNegativeInt(source.getActiveBuyOrderCount(), "activeBuyOrderCount");
    result.activeSellOrderCount =
        nonNegativeInt(source.getActiveSellOrderCount(), "activeSellOrderCount");
    return result;
  }

  private static TradingRuntimeSessionV1.SessionPresenterProjectionV1 sessionPresenterProjection(
      sxb.protocol.SxbOp150ProjectSessionPresenterResultV1T source) {
    if (source == null) {
      throw new IllegalStateException("session presenter projection is null");
    }
    TradingRuntimeSessionV1.SessionPresenterProjectionV1 result =
        new TradingRuntimeSessionV1.SessionPresenterProjectionV1();
    SxbSessionPresenterPositionAggregateV1T[] aggregates =
        requireArray(source.getPositionAggregates(), "positionAggregates");
    List<TradingRuntimeSessionV1.PositionAggregateV1> aggregateList =
        new ArrayList<TradingRuntimeSessionV1.PositionAggregateV1>(aggregates.length);
    Map<String, TradingRuntimeSessionV1.PositionAggregateV1> aggregateMap =
        new LinkedHashMap<String, TradingRuntimeSessionV1.PositionAggregateV1>();
    for (SxbSessionPresenterPositionAggregateV1T value : aggregates) {
      if (value == null) {
        throw new IllegalStateException("positionAggregates contains null");
      }
      TradingRuntimeSessionV1.PositionAggregateV1 aggregate =
          new TradingRuntimeSessionV1.PositionAggregateV1();
      aggregate.instrumentId =
          requireText(value.getInstrumentId(), "positionAggregate.instrumentId");
      aggregate.overflow = value.getOverflow();
      aggregate.signedUnits = value.getSignedUnits();
      aggregate.signedCostMinor = value.getSignedCostMinor();
      aggregate.hasAverageCostRaw = value.getHasAverageCostRaw();
      aggregate.averageCostRaw = value.getAverageCostRaw();
      aggregate.hasAverageEntryRaw = value.getHasAverageEntryRaw();
      aggregate.averageEntryRaw = value.getAverageEntryRaw();
      aggregate.averageCostText =
          value.getAverageCostText() == null ? "-" : value.getAverageCostText();
      aggregate.shortUnits = value.getShortUnits();
      if (aggregateMap.put(aggregate.instrumentId, aggregate) != null) {
        throw new IllegalStateException("positionAggregates contains duplicate instrumentId");
      }
      aggregateList.add(aggregate);
    }
    result.positionAggregates = Collections.unmodifiableList(aggregateList);
    result.positionAggregatesById = Collections.unmodifiableMap(aggregateMap);
    SxbSessionPresenterOrderFactV1T[] orderFacts =
        requireArray(source.getOrderFacts(), "orderFacts");
    List<TradingRuntimeSessionV1.OrderFactV1> orderFactList =
        new ArrayList<TradingRuntimeSessionV1.OrderFactV1>(orderFacts.length);
    Map<String, TradingRuntimeSessionV1.OrderFactV1> orderFactMap =
        new LinkedHashMap<String, TradingRuntimeSessionV1.OrderFactV1>();
    for (SxbSessionPresenterOrderFactV1T value : orderFacts) {
      if (value == null) {
        throw new IllegalStateException("orderFacts contains null");
      }
      TradingRuntimeSessionV1.OrderFactV1 fact = new TradingRuntimeSessionV1.OrderFactV1();
      fact.orderId = requireText(value.getOrderId(), "orderFact.orderId");
      fact.requestedUnits = value.getRequestedUnits();
      fact.remainingUnits = value.getRemainingUnits();
      fact.hasFilledUnits = value.getHasFilledUnits();
      fact.filledUnits = value.getFilledUnits();
      if (orderFactMap.put(fact.orderId, fact) != null) {
        throw new IllegalStateException("orderFacts contains duplicate orderId");
      }
      orderFactList.add(fact);
    }
    result.orderFacts = Collections.unmodifiableList(orderFactList);
    result.orderFactsById = Collections.unmodifiableMap(orderFactMap);
    result.hasSelectedCleanMark = source.getHasSelectedCleanMark();
    result.selectedCleanMarkRaw = source.getSelectedCleanMarkRaw();
    result.selectedEffectiveLeverageScaled8 = source.getSelectedEffectiveLeverageScaled8();
    if (result.selectedEffectiveLeverageScaled8 <= 0L) {
      throw new IllegalStateException("selectedEffectiveLeverageScaled8 must be positive");
    }
    result.hasExitPlanPriceFromPercent = source.getHasExitPlanPriceFromPercent();
    result.exitPlanPriceFromPercentRaw = source.getExitPlanPriceFromPercentRaw();
    result.hasExitPlanPriceFromDistance = source.getHasExitPlanPriceFromDistance();
    result.exitPlanPriceFromDistanceRaw = source.getExitPlanPriceFromDistanceRaw();
    result.hasExitPlanDefaultPrice = source.getHasExitPlanDefaultPrice();
    result.exitPlanDefaultPriceRaw = source.getExitPlanDefaultPriceRaw();
    result.hasPositionCloseQuantity = source.getHasPositionCloseQuantity();
    result.positionCloseQuantityUnits = source.getPositionCloseQuantityUnits();
    result.hasExitPlanCloseQuantity = source.getHasExitPlanCloseQuantity();
    result.exitPlanCloseQuantityUnits = source.getExitPlanCloseQuantityUnits();
    result.closeQuantityUnits = source.getCloseQuantityUnits();
    result.hasSellableLongUnits = source.getHasSellableLongUnits();
    result.sellableLongUnits = source.getSellableLongUnits();
    result.ticketSpendableCashMinorUnits = source.getTicketSpendableCashMinorUnits();
    result.hasTicketAvailableMargin = source.getHasTicketAvailableMargin();
    result.ticketAvailableMarginMinorUnits = source.getTicketAvailableMarginMinorUnits();
    result.hasTicketEstimatedValue = source.getHasTicketEstimatedValue();
    result.ticketEstimatedValueMinorUnits = source.getTicketEstimatedValueMinorUnits();
    result.hasTicketCashReservation = source.getHasTicketCashReservation();
    result.ticketCashReservationPrincipalMinorUnits =
        source.getTicketCashReservationPrincipalMinorUnits();
    result.ticketCashReservationFeeMinorUnits = source.getTicketCashReservationFeeMinorUnits();
    result.ticketCashReservationImpactMinorUnits =
        source.getTicketCashReservationImpactMinorUnits();
    result.ticketCashReservationTotalMinorUnits = source.getTicketCashReservationTotalMinorUnits();
    result.ticketCashReservationShortfallMinorUnits =
        source.getTicketCashReservationShortfallMinorUnits();
    result.hasTicketMaximumAffordableCashQuantity =
        source.getHasTicketMaximumAffordableCashQuantity();
    result.ticketMaximumAffordableCashQuantityUnits =
        source.getTicketMaximumAffordableCashQuantityUnits();
    result.ticketMaximumMarginBuyQuantityUnits = source.getTicketMaximumMarginBuyQuantityUnits();
    result.ticketEffectiveMarginLeverageHalfUnits =
        source.getTicketEffectiveMarginLeverageHalfUnits();
    result.hasTicketMarginPreview = source.getHasTicketMarginPreview();
    result.ticketMarginPreviewInitialMarginMinorUnits =
        source.getTicketMarginPreviewInitialMarginMinorUnits();
    result.ticketMarginPreviewMaintenanceMarginMinorUnits =
        source.getTicketMarginPreviewMaintenanceMarginMinorUnits();
    result.ticketMarginPreviewMaxBuyUnits = source.getTicketMarginPreviewMaxBuyUnits();
    result.ticketMarginPreviewBoundedMaxBuyUnits =
        source.getTicketMarginPreviewBoundedMaxBuyUnits();
    result.hasTicketMarginPreviewLiquidationPrice =
        source.getHasTicketMarginPreviewLiquidationPrice();
    result.ticketMarginPreviewLiquidationPriceRaw =
        source.getTicketMarginPreviewLiquidationPriceRaw();
    result.hasSelectedPreviousCleanMark = source.getHasSelectedPreviousCleanMark();
    result.selectedPreviousCleanMarkRaw = source.getSelectedPreviousCleanMarkRaw();
    result.hasSelectedCleanMarkDelta = source.getHasSelectedCleanMarkDelta();
    result.selectedCleanMarkDeltaRaw = source.getSelectedCleanMarkDeltaRaw();
    result.hasSelectedCleanMarkChangePpm = source.getHasSelectedCleanMarkChangePpm();
    result.selectedCleanMarkChangePpm = source.getSelectedCleanMarkChangePpm();
    result.hasSelectedSpreadRaw = source.getHasSelectedSpreadRaw();
    result.selectedSpreadRaw = source.getSelectedSpreadRaw();
    result.selectedActiveOrderCount =
        nonNegativeInt(source.getSelectedActiveOrderCount(), "selectedActiveOrderCount");
    result.selectedActiveOrderIds =
        stringList(source.getSelectedActiveOrderIds(), "selectedActiveOrderIds");
    result.hasSelectedOrderFilledUnits = source.getHasSelectedOrderFilledUnits();
    result.selectedOrderFilledUnits = source.getSelectedOrderFilledUnits();
    result.activeAutoBatchCount =
        nonNegativeInt(source.getActiveAutoBatchCount(), "activeAutoBatchCount");
    result.activeAutoBatchRequestedUnits = source.getActiveAutoBatchRequestedUnits();
    result.activeAutoBatchRemainingUnits = source.getActiveAutoBatchRemainingUnits();
    result.activeAutoBatchFilledUnits = source.getActiveAutoBatchFilledUnits();
    result.activeAutoBatchOrderIds =
        stringList(source.getActiveAutoBatchOrderIds(), "activeAutoBatchOrderIds");
    result.selectedPositionHasPosition = source.getSelectedPositionHasPosition();
    result.selectedPositionIsLong = source.getSelectedPositionIsLong();
    result.selectedPositionUnits = source.getSelectedPositionUnits();
    result.selectedPositionCostMinor = source.getSelectedPositionCostMinor();
    result.hasSelectedPositionPnl = source.getHasSelectedPositionPnl();
    result.selectedPositionPnlMinorUnits = source.getSelectedPositionPnlMinorUnits();
    result.hasSelectedPositionRoi = source.getHasSelectedPositionRoi();
    result.selectedPositionRoiPpm = source.getSelectedPositionRoiPpm();
    result.hasSelectedPositionMargin = source.getHasSelectedPositionMargin();
    result.selectedPositionMarginMinorUnits = source.getSelectedPositionMarginMinorUnits();
    result.hasSelectedPositionLeverage = source.getHasSelectedPositionLeverage();
    result.selectedPositionLeverageHundredths = source.getSelectedPositionLeverageHundredths();
    result.hasSelectedPositionLiquidationPrice = source.getHasSelectedPositionLiquidationPrice();
    result.selectedPositionLiquidationPriceRaw = source.getSelectedPositionLiquidationPriceRaw();
    result.selectedPositionRequiresLiquidation = source.getSelectedPositionRequiresLiquidation();
    result.selectedPositionAverageCostText =
        source.getSelectedPositionAverageCostText() == null
            ? "-"
            : source.getSelectedPositionAverageCostText();
    result.hasSelectedPositionAverageEntryRaw = source.getHasSelectedPositionAverageEntryRaw();
    result.selectedPositionAverageEntryRaw = source.getSelectedPositionAverageEntryRaw();
    result.selectedMarginRatioPresent = source.getSelectedMarginRatioPresent();
    result.selectedMarginRatioPpm = source.getSelectedMarginRatioPpm();
    result.hasSelectedTakeProfit = source.getHasSelectedTakeProfit();
    result.selectedTakeProfitRaw = source.getSelectedTakeProfitRaw();
    result.selectedTakeProfitMarginReturnPercentHundredths =
        source.getSelectedTakeProfitMarginReturnPercentHundredths();
    result.hasSelectedStopLoss = source.getHasSelectedStopLoss();
    result.selectedStopLossRaw = source.getSelectedStopLossRaw();
    result.selectedStopLossMarginReturnPercentHundredths =
        source.getSelectedStopLossMarginReturnPercentHundredths();
    result.hasSelectedTrailingStop = source.getHasSelectedTrailingStop();
    result.selectedTrailingStopRaw = source.getSelectedTrailingStopRaw();
    result.selectedTrailingStopMarginReturnPercentHundredths =
        source.getSelectedTrailingStopMarginReturnPercentHundredths();
    result.diagnosticActiveMarketCount =
        nonNegativeInt(source.getDiagnosticActiveMarketCount(), "diagnosticActiveMarketCount");
    result.diagnosticSuspendedMarketCount =
        nonNegativeInt(
            source.getDiagnosticSuspendedMarketCount(), "diagnosticSuspendedMarketCount");
    result.diagnosticDelistingMarketCount =
        nonNegativeInt(
            source.getDiagnosticDelistingMarketCount(), "diagnosticDelistingMarketCount");
    result.diagnosticSettledMarketCount =
        nonNegativeInt(source.getDiagnosticSettledMarketCount(), "diagnosticSettledMarketCount");
    result.diagnosticOtherMarketCount =
        nonNegativeInt(source.getDiagnosticOtherMarketCount(), "diagnosticOtherMarketCount");
    result.hasDisplayPriceChangePercent = source.getHasDisplayPriceChangePercent();
    result.displayPriceChangePercentHundredths = source.getDisplayPriceChangePercentHundredths();
    result.hasDisplayReturnPercent = source.getHasDisplayReturnPercent();
    result.displayReturnPercentHundredths = source.getDisplayReturnPercentHundredths();
    result.hasDisplayOrderFilledUnits = source.getHasDisplayOrderFilledUnits();
    result.displayOrderFilledUnits = source.getDisplayOrderFilledUnits();
    result.hasDisplayCompanySupply = source.getHasDisplayCompanySupply();
    result.displayCompanySupplyLabels =
        stringList(
            requireArray(source.getDisplayCompanySupplyLabels(), "displayCompanySupplyLabels"),
            "displayCompanySupplyLabels");
    result.displayCompanySupplyOmittedCount =
        nonNegativeInt(
            source.getDisplayCompanySupplyOmittedCount(), "displayCompanySupplyOmittedCount");
    return result;
  }

  private static TradingRuntimeSessionV1.ScreenerRowV1 screenerRow(
      SxbSessionMarketScreenerRowV1T value) {
    if (value == null) {
      throw new IllegalStateException("screenerRows contains null");
    }
    TradingRuntimeSessionV1.ScreenerRowV1 row = new TradingRuntimeSessionV1.ScreenerRowV1();
    row.instrumentId = requireText(value.getInstrumentId(), "screener.instrumentId");
    row.instrumentStatus = requireText(value.getInstrumentStatus(), "screener.status");
    row.held = value.getHeld();
    row.activeOrder = value.getActiveOrder();
    row.hasCompany = value.getHasCompany();
    row.returnStatus = requireReturnStatus(value.getReturnStatus(), "screener.returnStatus");
    row.hasChangePpm = value.getHasChangePpm();
    row.changePpm = value.getChangePpm();
    if (row.returnStatus.equals("AVAILABLE") != row.hasChangePpm) {
      throw new IllegalStateException("screener changePpm presence is inconsistent");
    }
    row.hasMarketCapMinorUnits = value.getHasMarketCapMinorUnits();
    row.marketCapMinorUnits = value.getMarketCapMinorUnits();
    row.tone = requireTone(value.getTone(), "screener.tone");
    return row;
  }

  private static TradingRuntimeSessionV1.SectorAggregateV1 sectorAggregate(
      SxbSessionMarketSectorAggregateViewV1T value) {
    if (value == null) {
      throw new IllegalStateException("sectorAggregates contains null");
    }
    TradingRuntimeSessionV1.SectorAggregateV1 aggregate =
        new TradingRuntimeSessionV1.SectorAggregateV1();
    aggregate.sectorId = requireText(value.getSectorId(), "sectorAggregate.sectorId");
    aggregate.name = requireText(value.getName(), "sectorAggregate.name");
    aggregate.hasChange = value.getHasChange();
    aggregate.averagePpm = value.getAveragePpm();
    aggregate.intensity = value.getIntensity();
    if (!Float.isFinite(aggregate.intensity)
        || aggregate.intensity < 0.0f
        || aggregate.intensity > 1.0f) {
      throw new IllegalStateException("sector intensity is outside 0..1");
    }
    aggregate.tone = requireTone(value.getTone(), "sectorAggregate.tone");
    aggregate.advancing = nonNegativeInt(value.getAdvancing(), "advancing");
    aggregate.declining = nonNegativeInt(value.getDeclining(), "declining");
    aggregate.unchanged = nonNegativeInt(value.getUnchanged(), "unchanged");
    aggregate.pending = nonNegativeInt(value.getPending(), "pending");
    aggregate.failed = nonNegativeInt(value.getFailed(), "failed");
    aggregate.hasLeader = value.getHasLeader();
    aggregate.leaderInstrumentId =
        value.getLeaderInstrumentId() == null ? "" : value.getLeaderInstrumentId();
    aggregate.leaderChangePpm = value.getLeaderChangePpm();
    if (aggregate.hasLeader && aggregate.leaderInstrumentId.isEmpty()) {
      throw new IllegalStateException("sector leader is missing instrumentId");
    }
    return aggregate;
  }

  private static TradingRuntimeSessionV1.MarketReturnViewV1 marketReturn(
      SxbSessionMarketMarketReturnViewV1T value) {
    if (value == null) {
      throw new IllegalStateException("marketReturns contains null");
    }
    TradingRuntimeSessionV1.MarketReturnViewV1 view =
        new TradingRuntimeSessionV1.MarketReturnViewV1();
    view.instrumentId = requireText(value.getInstrumentId(), "marketReturn.instrumentId");
    view.status = requireReturnStatus(value.getStatus(), "marketReturn.status");
    view.displayPriceRaw = value.getDisplayPriceRaw();
    if (view.displayPriceRaw <= 0L) {
      throw new IllegalStateException("marketReturn displayPriceRaw must be positive");
    }
    view.hasReferencePriceRaw = value.getHasReferencePriceRaw();
    view.referencePriceRaw = value.getReferencePriceRaw();
    view.hasChangePpm = value.getHasChangePpm();
    view.changePpm = value.getChangePpm();
    if (view.status.equals("AVAILABLE") != view.hasReferencePriceRaw
        || view.status.equals("AVAILABLE") != view.hasChangePpm
        || (view.hasReferencePriceRaw && view.referencePriceRaw <= 0L)) {
      throw new IllegalStateException("marketReturn period payload is inconsistent");
    }
    view.tone = requireTone(value.getTone(), "marketReturn.tone");
    view.sessionStatus =
        requireReturnStatus(value.getSessionStatus(), "marketReturn.sessionStatus");
    view.hasSessionReferencePriceRaw = value.getHasSessionReferencePriceRaw();
    view.sessionReferencePriceRaw = value.getSessionReferencePriceRaw();
    view.hasSessionChangePpm = value.getHasSessionChangePpm();
    view.sessionChangePpm = value.getSessionChangePpm();
    if (view.sessionStatus.equals("AVAILABLE") != view.hasSessionReferencePriceRaw
        || view.sessionStatus.equals("AVAILABLE") != view.hasSessionChangePpm
        || (view.hasSessionReferencePriceRaw && view.sessionReferencePriceRaw <= 0L)) {
      throw new IllegalStateException("marketReturn session payload is inconsistent");
    }
    view.sessionTone = requireTone(value.getSessionTone(), "marketReturn.sessionTone");
    view.hasPreviousCleanMarkRaw = value.getHasPreviousCleanMarkRaw();
    view.previousCleanMarkRaw = value.getPreviousCleanMarkRaw();
    view.hasMarketCapMinorUnits = value.getHasMarketCapMinorUnits();
    view.marketCapMinorUnits = value.getMarketCapMinorUnits();
    return view;
  }

  private static SxbSessionMarketInstrumentMetadataV1T[] instrumentMetadata(
      List<TradingRuntimeSessionV1.InstrumentMetadataV1> values) {
    Objects.requireNonNull(values, "instrumentMetadata");
    SxbSessionMarketInstrumentMetadataV1T[] result =
        new SxbSessionMarketInstrumentMetadataV1T[values.size()];
    for (int index = 0; index < values.size(); index++) {
      TradingRuntimeSessionV1.InstrumentMetadataV1 value = values.get(index);
      if (value == null) {
        throw new IllegalArgumentException("instrumentMetadata contains null");
      }
      SxbSessionMarketInstrumentMetadataV1T target = new SxbSessionMarketInstrumentMetadataV1T();
      target.setInstrumentId(requireText(value.instrumentId, "instrumentMetadata.instrumentId"));
      target.setDisplayName(requireText(value.displayName, "instrumentMetadata.displayName"));
      target.setSectorId(requireText(value.sectorId, "instrumentMetadata.sectorId"));
      target.setSectorDisplayName(
          requireText(value.sectorDisplayName, "instrumentMetadata.sectorDisplayName"));
      target.setFactionId(requireText(value.factionId, "instrumentMetadata.factionId"));
      target.setFactionDisplayName(
          requireText(value.factionDisplayName, "instrumentMetadata.factionDisplayName"));
      result[index] = target;
    }
    return result;
  }

  private static SxbSessionMarketCatalogMetadataV1T[] catalogMetadata(
      List<TradingRuntimeSessionV1.CatalogMetadataV1> values) {
    Objects.requireNonNull(values, "catalogMetadata");
    SxbSessionMarketCatalogMetadataV1T[] result =
        new SxbSessionMarketCatalogMetadataV1T[values.size()];
    for (int index = 0; index < values.size(); index++) {
      TradingRuntimeSessionV1.CatalogMetadataV1 value = values.get(index);
      if (value == null) {
        throw new IllegalArgumentException("catalogMetadata contains null");
      }
      SxbSessionMarketCatalogMetadataV1T target = new SxbSessionMarketCatalogMetadataV1T();
      target.setCompanyId(requireText(value.companyId, "catalogMetadata.companyId"));
      target.setDisplayName(requireText(value.displayName, "catalogMetadata.displayName"));
      target.setFactionDisplayName(
          requireText(value.factionDisplayName, "catalogMetadata.factionDisplayName"));
      target.setCategoryDisplayName(
          requireText(value.categoryDisplayName, "catalogMetadata.categoryDisplayName"));
      result[index] = target;
    }
    return result;
  }

  private static String[] stringArray(List<String> values, String label) {
    Objects.requireNonNull(values, label);
    String[] result = new String[values.size()];
    for (int index = 0; index < values.size(); index++) {
      result[index] = requireText(values.get(index), label + "[" + index + "]");
    }
    return result;
  }

  private static List<String> stringList(String[] values, String label) {
    if (values == null) {
      throw new IllegalStateException(label + " is missing");
    }
    List<String> result = new ArrayList<String>(values.length);
    Set<String> unique = new LinkedHashSet<String>();
    for (String value : values) {
      String checked = requireText(value, label + " element");
      if (!unique.add(checked)) {
        throw new IllegalStateException(label + " contains duplicate value");
      }
      result.add(checked);
    }
    return Collections.unmodifiableList(result);
  }

  private static <T> T[] requireArray(T[] values, String label) {
    if (values == null) {
      throw new IllegalStateException(label + " is missing");
    }
    return values;
  }

  private static int nonNegativeInt(long value, String label) {
    if (value < 0L || value > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside int range");
    }
    return (int) value;
  }

  private static String requireReturnStatus(String value, String label) {
    String checked = requireText(value, label);
    if (!checked.equals("AVAILABLE")
        && !checked.equals("INSUFFICIENT_HISTORY")
        && !checked.equals("HISTORY_UNAVAILABLE")) {
      throw new IllegalStateException(label + " is unknown");
    }
    return checked;
  }

  private static String requireTone(String value, String label) {
    String checked = requireText(value, label);
    if (!checked.equals("POSITIVE")
        && !checked.equals("NEGATIVE")
        && !checked.equals("TEXT")
        && !checked.equals("MUTED")) {
      throw new IllegalStateException(label + " is unknown");
    }
    return checked;
  }

  private static String requireRiskTone(String value) {
    String checked = requireText(value, "workstation.riskTone");
    if (!checked.equals("SUCCESS")
        && !checked.equals("MUTED")
        && !checked.equals("WARNING")
        && !checked.equals("CRITICAL")) {
      throw new IllegalStateException("workstation.riskTone is unknown");
    }
    return checked;
  }

  @Override
  public Optional<MonthlyReportDividendClaimV1> claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    return Optional.of(
        cashSession.claimMonthlyReportDividendIncome(
            gameDay,
            monthBoundaryObserved,
            accountId,
            signedUnitsByInstrument,
            cleanMarksByInstrument));
  }

  @Override
  public Optional<MonthlyReportDividendClaimV1> previewMonthlyReportDividendIncome(
      long gameDay,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    return Optional.of(
        cashSession.previewMonthlyReportDividendIncome(
            gameDay, accountId, signedUnitsByInstrument, cleanMarksByInstrument));
  }

  /**
   * 分页读取 Rust 持久价格历史；排序、游标定位和完整性均由 Rust 负责。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 本页最大样本数
   * @param beforeDayId 可选排他游标日
   * @param beforeTick 可选排他游标 tick
   * @return 单页历史结果及其 observation
   */
  public LiveRuntimeDomainAdapterV1.HostRuntimePriceHistoryResultV1 readPriceHistoryPage(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    return readPriceHistoryPage(instrumentId, maximumSamples, beforeDayId, beforeTick, false);
  }

  public LiveRuntimeDomainAdapterV1.HostRuntimePriceHistoryResultV1 readPriceHistoryPage(
      String instrumentId,
      int maximumSamples,
      Long beforeDayId,
      Long beforeTick,
      boolean includeIntraday) {
    return readStage(
        "MKT",
        () ->
            client.readHostRuntimePriceHistory(
                instrumentId, maximumSamples, beforeDayId, beforeTick, includeIntraday));
  }

  @Override
  public List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples) {
    return readPriceHistoryPage(instrumentId, maximumSamples, null, null).samples();
  }

  @Override
  public List<CommittedPriceSampleV1> readIntradayHistoryPage(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    return readPriceHistoryPage(instrumentId, maximumSamples, beforeDayId, beforeTick, true)
        .samples();
  }

  @Override
  public OptionalLong ledgerTick() {
    return OptionalLong.of(cashSession.observation().ledgerTick());
  }

  @Override
  public List<StockBorrowPoolViewV1> readBorrowPools(
      String requestedAccountId, String instrumentId) {
    return cashSession.readBorrowPools(requestedAccountId, instrumentId);
  }

  @Override
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    return cashSession.previewOpenShort(command);
  }

  /** 读取指定账户的商品 book；非 Rust 权威会话直接 fail closed。 */
  public LiveRuntimeDomainAdapterV1.CommodityBookViewV1 commodityBook(
      String requestedAccountId, String contractInstrumentId) {
    return cashSession.commodityBook(requestedAccountId, contractInstrumentId);
  }

  @Override
  public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
    return readHostSnapshot(accountId).companyForInstrument(instrumentId);
  }

  @Override
  public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return client.readCompanyNewsArchiveTyped(client.observation().sequence());
  }

  @Override
  public Optional<CompanyValuationReadViewV1> companyValuation(CompanyValuationQueryV1 query) {
    return Optional.of(cashSession.readCompanyValuation(query));
  }

  @Override
  public Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(
      String requestedAccountId, String borrowInstrumentId) {
    return cashSession.readRiskAccountProjection(
        requestedAccountId, riskPolicyId, borrowInstrumentId);
  }

  /** 读取下一市场日原始开盘观察的最小 lane carry，不构造完整宿主快照。 */
  public Map<String, MarketDayOpenCarryV1> marketDayOpenCarry() {
    return client.readMarketDayOpenCarry();
  }

  /** 返回当前已提交市场 owner 的每交易日 tick 数。 */
  int ticksPerDay() {
    if (cachedTicksPerDay <= 0) {
      cachedTicksPerDay =
          readSnapshot(accountId)
              .primaryMarket()
              .orElseThrow(
                  () ->
                      new IllegalStateException(
                          "committed market snapshot does not contain a primary lane"))
              .dayState()
              .ticksPerDay();
    }
    return cachedTicksPerDay;
  }

  @Override
  public boolean isClosed() {
    return cashSession.isClosed();
  }

  @Override
  public void close() {
    cashSession.close();
  }

  private LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 readHostSnapshot(
      String requestedAccountId) {
    LiveRuntimeDomainAdapterV1.ObservationV1 current = client.observation();
    if (cachedHostSnapshot != null
        && requestedAccountId.equals(cachedHostSnapshotAccountId)
        && current.equals(cachedHostSnapshot.observation())) {
      return cachedHostSnapshot;
    }
    LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 host =
        readStage("OBS", () -> client.readHostRuntimeSnapshot(requestedAccountId, riskPolicyId));
    if (!generationId.equals(host.observation().generation())) {
      throw new IllegalStateException(
          "committed host generation differs from the session generation");
    }
    cachedHostSnapshot = host;
    cachedHostSnapshotAccountId = requestedAccountId;
    return host;
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return value;
  }

  private static <T> T readStage(String stageCode, Supplier<T> read) {
    RuntimeJniStageV1 stage = RuntimeJniStageV1.fromCode(stageCode);
    long startedNanos = System.nanoTime();
    boolean developerMode = SectorBourseDiagnosticLog.developerMode();
    long elapsedNanos = -1L;
    try {
      T result = read.get();
      elapsedNanos = System.nanoTime() - startedNanos;
      // JNI 读取超预算仍返回真实响应；固定阶段上下文由战役诊断去重，避免每次轮询刷屏。
      if (elapsedNanos >= RuntimePerformanceSamplerV1.JNI_STAGE_SOFT_BUDGET_NANOS) {
        SectorBourseDiagnosticLog.severeWarning(
            LOG,
            "SXB-PERF-BUDGET-EXCEEDED",
            "stage=jni_read;stageCode="
                + stageCode
                + ";softBudgetUs="
                + (RuntimePerformanceSamplerV1.JNI_STAGE_SOFT_BUDGET_NANOS / 1_000L));
      }
      if (developerMode) {
        if (elapsedNanos >= RuntimePerformanceSamplerV1.JNI_STAGE_SOFT_BUDGET_NANOS) {
          SectorBourseDiagnosticLog.developer(
              LOG,
              "SXB-DEV-STAGE-SLOW",
              stageCode + " elapsedUs=" + (elapsedNanos / 1_000L) + contextFields());
        }
      }
      return result;
    } catch (RuntimeException failure) {
      SectorBourseDiagnosticLog.developerWithReason(LOG, "SXB-DEV-STAGE-FAIL", stageCode, failure);
      throw new IllegalStateException(
          stageCode
              + ":"
              + (failure.getMessage() == null
                  ? failure.getClass().getSimpleName()
                  : failure.getMessage()),
          failure);
    } finally {
      long recordedNanos = elapsedNanos >= 0L ? elapsedNanos : System.nanoTime() - startedNanos;
      recordJniStage(stage, Math.max(0L, recordedNanos));
    }
  }

  private static String contextFields() {
    LiveRuntimeOperationContextV1 context = LiveRuntimeOperationContextV1.current();
    if (context == null) {
      return "";
    }
    return " operationId="
        + context.operationId()
        + " attemptId="
        + context.attemptId()
        + " attempt="
        + context.attemptNumber()
        + context.incidentId().map(value -> " incidentId=" + value).orElse("");
  }

  private static void recordJniStage(RuntimeJniStageV1 stage, long elapsedNanos) {
    try {
      RuntimePerformanceTelemetryV1.recordJniStage(stage, Math.max(0L, elapsedNanos));
    } catch (RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][PERF] jni stage telemetry failed.", failure);
    }
  }
}
