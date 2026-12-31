/*
 * 职责：定义终端 UI 消费的 Rust committed 只读会话边界。
 * 输入/输出：账户身份输出同一观察窗口的不可变读快照；标的输出公司状态和借券池只读投影。
 * 不变量：实现只能暴露 Rust 已提交视图，不得在 Java 推导成交、估值、持仓或账本结果。
 * 线程/生命周期：由组合根保证主线程调用；关闭后的实现必须稳定报告 closed。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingBorrowReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingShortPreviewReadPortV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;

/** Rust 权威运行时向终端 UI 提供的只读会话端口。 */
public interface TradingRuntimeSessionV1
    extends CashTradingBorrowReadPortV1, CashTradingShortPreviewReadPortV1 {
  /** 单页价格历史读取上限，与 Rust ABI124 单页边界一致；仅限制单次传输，不限制历史总量。 */
  int MAX_PRICE_HISTORY_PAGE_SAMPLES = 5_000;

  /** 分页价格历史的单页读取端口；仅由核心分页算法与运行时实现调用。 */
  @FunctionalInterface
  interface IntradayHistoryPageSourceV1 {
    /**
     * 读取一页按时间升序排列的日内历史。
     *
     * @param instrumentId 稳定标的身份
     * @param maximumSamples 本页最大样本数
     * @param beforeDayId 可选排他游标游戏日
     * @param beforeTick 可选排他游标路径步
     * @return 当前页样本，最新页在前、页内时间升序
     */
    List<CommittedPriceSampleV1> read(
        String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick);
  }

  /**
   * 返回同一 Rust observation 下的账户、持仓、订单、市场、成交和风险读视图。
   *
   * @param accountId 稳定账户身份
   * @return 已提交只读快照
   */
  CommittedSnapshotV1 readSnapshot(String accountId);

  /**
   * 返回指定账户当前已提交状态的轻量修订键。
   *
   * <p>实现无法提供稳定修订键时返回空，由调用方回退到完整快照比较。
   *
   * @param accountId 稳定账户身份
   * @return 仅用于相等比较的修订键
   */
  default Optional<String> committedRevisionKey(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    return Optional.empty();
  }

  /**
   * 返回刚捕获快照所对应的已提交修订键。
   *
   * <p>快照自身携带与该 observation 绑定的修订键；默认实现直接归还该键，避免用较新的修订覆盖旧显示快照。
   *
   * @param snapshot 刚从同一会话捕获的不可变快照
   * @param accountId 快照所属稳定账户身份
   * @return 仅用于相等比较、且绑定该快照 observation 的修订键
   */
  default String committedRevisionKeyFor(CommittedSnapshotV1 snapshot, String accountId) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(accountId, "accountId");
    if (!snapshot.account().accountId().equals(accountId)) {
      throw new IllegalArgumentException("snapshot account differs from requested account");
    }
    return snapshot.revisionKey();
  }

  /**
   * 读取指定标的最近一段已提交价格样本。
   *
   * @param instrumentId 稳定标的身份
   * @param maximumSamples 最多返回的样本数
   * @return 按时间升序的不可变样本列表
   */
  List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples);

  /**
   * 分页读取指定标的的全部日内细步轨迹样本。
   *
   * @param instrumentId 稳定标的身份
   * @param maximumSamples 本页最大样本数
   * @param beforeDayId 可选排他游标游戏日
   * @param beforeTick 可选排他游标路径步
   * @return 按时间和路径步升序的不可变样本列表
   */
  default List<CommittedPriceSampleV1> readIntradayHistoryPage(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    return Collections.emptyList();
  }

  /** 读取最新一页日内细步轨迹样本。 */
  default List<CommittedPriceSampleV1> readIntradayHistory(
      String instrumentId, int maximumSamples) {
    return readIntradayHistoryPage(instrumentId, maximumSamples, null, null);
  }

  /**
   * 通过排他游标读取指定标的目前保留的全部日内细步历史。
   *
   * <p>Rust 单页最多返回 {@link #MAX_PRICE_HISTORY_PAGE_SAMPLES} 条且页内按时间升序排列。 本方法从最新页开始，以当前页最旧样本的
   * `(dayId, tick)` 作为下一页排他上界，直到取空或 遇到不足一页的末页；随后反转页顺序并合并为整体时间升序。游标必须严格向过去推进，若实现
   * 返回重复/前进游标则失败关闭，避免死循环或把同一页重复计入。这里只限制单次 ABI 传输量， 不截断长期历史总量。
   *
   * @param instrumentId 稳定标的身份
   * @param source 单页历史读取实现
   * @return 当前运行时保留的全部日内历史，按时间升序且不可变
   */
  static List<CommittedPriceSampleV1> readAllIntradayHistory(
      String instrumentId, IntradayHistoryPageSourceV1 source) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(source, "source");
    List<List<CommittedPriceSampleV1>> newestPagesFirst =
        new ArrayList<List<CommittedPriceSampleV1>>();
    Long beforeDayId = null;
    Long beforeTick = null;
    long totalSamples = 0L;
    // Rust 每页按时间升序返回“截至排他游标之前的最新一批样本”，因此外层需要从新到旧
    // 逐页取回并暂存页列表；不能边取边追加，否则最终顺序会变成新页在前、旧页在后。
    while (true) {
      List<CommittedPriceSampleV1> page =
          Objects.requireNonNull(
              source.read(instrumentId, MAX_PRICE_HISTORY_PAGE_SAMPLES, beforeDayId, beforeTick),
              "intraday history page");
      if (page.isEmpty()) {
        // 空页是唯一明确的“没有更旧样本”终止证据；即使上一页刚好等于页上限也必须再取一次。
        break;
      }
      // 下一页游标使用本页最旧（列表首项）样本的复合键，并用严格“小于”关系排除该样本，
      // 保证跨页不重复、不跳点；实现若返回相同或更新的游标，说明存储顺序或分页契约被破坏。
      CommittedPriceSampleV1 oldest = page.get(0);
      if (beforeDayId != null
          && (oldest.dayId() > beforeDayId.longValue()
              || (oldest.dayId() == beforeDayId.longValue()
                  && oldest.tick() >= beforeTick.longValue()))) {
        throw new IllegalStateException("intraday history cursor did not move strictly older");
      }
      totalSamples = Math.addExact(totalSamples, page.size());
      if (totalSamples > Integer.MAX_VALUE) {
        // Java List 无法表达超过 2^31-1 个元素；这里只防表示溢出，不把正常长期历史截断成秘密上限。
        throw new IllegalStateException("intraday history exceeds supported list size");
      }
      newestPagesFirst.add(page);
      if (page.size() < MAX_PRICE_HISTORY_PAGE_SAMPLES) {
        // 不足一页已可证明到达最旧端，省去一次必然为空的 ABI 调用；满页则继续以首项游标探测。
        break;
      }
      beforeDayId = Long.valueOf(oldest.dayId());
      beforeTick = Long.valueOf(oldest.tick());
    }
    // 暂存页按“新页到旧页”收集；反向遍历后一次性拼成整体时间升序，避免头部插入造成 O(n²)。
    List<CommittedPriceSampleV1> result = new ArrayList<CommittedPriceSampleV1>((int) totalSamples);
    for (int index = newestPagesFirst.size() - 1; index >= 0; index--) {
      result.addAll(newestPagesFirst.get(index));
    }
    return Collections.unmodifiableList(result);
  }

  /** 读取指定标的当前保留的全部日内细步历史，按时间升序返回。 */
  default List<CommittedPriceSampleV1> readAllIntradayHistory(String instrumentId) {
    return readAllIntradayHistory(instrumentId, this::readIntradayHistoryPage);
  }

  /** 返回运行时会话内全局单调的账本 tick；非 live authority 默认不可用。 */
  default OptionalLong ledgerTick() {
    return OptionalLong.empty();
  }

  /**
   * 返回标的对应的公司生命周期只读状态。
   *
   * @param instrumentId 稳定标的身份
   * @return 可选公司状态
   */
  Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId);

  /** 返回由已提交市场父历史和公司生命周期事件派生的完整历史新闻档案。 */
  default Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return Optional.empty();
  }

  /** 通过 Rust 只读计算返回公司财务投影、估值缺口和慢速单日估值引力；经营基本面仍是唯一参考价来源。 */
  default Optional<CompanyValuationReadViewV1> companyValuation(CompanyValuationQueryV1 query) {
    Objects.requireNonNull(query, "query");
    return Optional.empty();
  }

  /** 通过 Rust READ_RISK 返回排序后的风险持仓、风险订单计数和所选标的借券摘要。 */
  default Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(
      String accountId, String borrowInstrumentId) {
    Objects.requireNonNull(accountId, "accountId");
    return Optional.empty();
  }

  /**
   * 请求 Rust 判定本次游戏日回调是否关闭月度周期，并原子登记原版月报的自动股息域。
   *
   * <p>实现必须把原始净持仓与洁净价发送给 Rust；Java 不计算月度周期、收益率或金额，也不在未获 {@link
   * MonthlyReportDividendClaimV1.OutcomeV1#APPLIED} 时写入原版月报。
   *
   * @param gameDay 宿主观察到的非负游戏日
   * @param monthBoundaryObserved 本次刷新是否首次观察到宿主周期或月份切换
   * @param accountId 月报所属账户
   * @param signedUnitsByInstrument 按标的净持仓
   * @param cleanMarksByInstrument 按标的已提交洁净价
   * @return Rust 权威领取结果；无写会话时为空
   */
  default Optional<MonthlyReportDividendClaimV1> claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    Objects.requireNonNull(signedUnitsByInstrument, "signedUnitsByInstrument");
    Objects.requireNonNull(cleanMarksByInstrument, "cleanMarksByInstrument");
    return Optional.empty();
  }

  /**
   * 投影一次月报自动股息，不登记周期 claim、不写月报、不改账本。
   *
   * <p>实现必须与月初真实派息使用同一 Rust 计算链；公司页只把这个只读结果显示为“预计”。
   */
  default Optional<MonthlyReportDividendClaimV1> previewMonthlyReportDividendIncome(
      long gameDay,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    Objects.requireNonNull(signedUnitsByInstrument, "signedUnitsByInstrument");
    Objects.requireNonNull(cleanMarksByInstrument, "cleanMarksByInstrument");
    return Optional.empty();
  }

  /**
   * 批量投影当前会话的市场广度、市场筛选/排序、行业聚合与公司筛选摘要。
   *
   * <p>实现必须在一个 handle 栅栏内完成，不得逐行调用原生接口；默认空实现只用于非 Rust 测试会话，调用方必须把空结果视为不可用并保持失败关闭。
   */
  default Optional<SessionMarketProjectionV1> projectSessionMarket(
      CommittedSnapshotV1 snapshot, SessionMarketRequestV1 request) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(request, "request");
    return Optional.empty();
  }

  /**
   * 批量投影工作台账户与订单上下文。
   *
   * <p>实现必须在同一 handle 栅栏内计算净资产、冻结资金、风险 tone 与订单计数；默认空实现仅用于非 Rust 测试会话，调用方必须失败关闭。
   */
  default Optional<SessionWorkstationContextV1> projectSessionWorkstationContext(
      CommittedSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    return Optional.empty();
  }

  /**
   * 批量投影会话交易 Presenter 的持仓、票据与退出计划只读事实。
   *
   * <p>实现必须在同一 handle 栅栏内完成成本、杠杆、现金/保证金容量与平仓数量计算；默认空实现仅用于非 Rust 测试会话，调用方必须失败关闭。
   */
  default Optional<SessionPresenterProjectionV1> projectSessionPresenter(
      CommittedSnapshotV1 snapshot, SessionPresenterRequestV1 request) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(request, "request");
    return Optional.empty();
  }

  /** 返回会话是否已关闭。 */
  boolean isClosed();

  /** ABI148 会话市场视图的批量请求；所有字段均由 UI 状态与显示元数据组成。 */
  final class SessionMarketRequestV1 {
    public String assetFilter = "";
    public String marketSort = "";
    public boolean groupByFaction;
    public String marketPerformancePeriod = "";
    public String marketSectorFilter;
    public List<String> watchlistInstrumentIds = Collections.emptyList();
    public String selectedInstrumentId;
    public String companySearchQuery = "";
    public String companyFactionFilterId;
    public String companyIndustryFilterId;
    public String companyStatusFilter;
    public List<String> visibleFactionIds = Collections.emptyList();
    public Long sharesOutstandingUnits;
    public List<InstrumentMetadataV1> instrumentMetadata = Collections.emptyList();
    public List<CatalogMetadataV1> catalogMetadata = Collections.emptyList();
  }

  /** 单个市场行的本地化显示元数据。 */
  final class InstrumentMetadataV1 {
    public String instrumentId = "";
    public String displayName = "";
    public String sectorId = "";
    public String sectorDisplayName = "";
    public String factionId = "";
    public String factionDisplayName = "";
  }

  /** 公司目录候选的本地化显示元数据；业务过滤事实仍来自 Rust committed 目录。 */
  final class CatalogMetadataV1 {
    public String companyId = "";
    public String displayName = "";
    public String factionDisplayName = "";
    public String categoryDisplayName = "";
  }

  /** ABI148 一次返回的全部只读市场与公司视图。 */
  final class SessionMarketProjectionV1 {
    public List<String> sortedMarketIds = Collections.emptyList();
    public List<String> heldInstrumentIds = Collections.emptyList();
    public List<String> activeOrderInstrumentIds = Collections.emptyList();
    public List<String> catalogBackedInstrumentIds = Collections.emptyList();
    public List<String> economicCoverageInstrumentIds = Collections.emptyList();
    public List<String> companyInstrumentIds = Collections.emptyList();
    public List<String> companySelectionKeys = Collections.emptyList();
    public List<String> companyCatalogCandidateIds = Collections.emptyList();
    public List<String> companyFactionFilterIds = Collections.emptyList();
    public List<String> companyIndustryFilterIds = Collections.emptyList();
    public boolean companyFiltersActive;
    public List<FilterSummaryPartV1> companyFilterSummaryParts = Collections.emptyList();
    public List<String> screenerFilteredIds = Collections.emptyList();
    public List<ScreenerRowV1> screenerRows = Collections.emptyList();
    public List<SectorAggregateV1> sectorAggregates = Collections.emptyList();
    public List<SectorBreadthRowV1> sectorBreadthRows = Collections.emptyList();
    public List<MarketReturnViewV1> marketReturns = Collections.emptyList();
    public Map<String, MarketReturnViewV1> marketReturnsById = Collections.emptyMap();
    public Map<String, ScreenerRowV1> screenerRowsById = Collections.emptyMap();
    public MarketBreadthViewV1 marketBreadth = new MarketBreadthViewV1();
    public MarketBreadthViewV1 screenerBreadth = new MarketBreadthViewV1();
    public boolean hasBestPeriodPerformer;
    public String bestPeriodInstrumentId = "";
    public boolean hasWorstPeriodPerformer;
    public String worstPeriodInstrumentId = "";
  }

  /** 市场广度统计；全部计数由 Rust 在已筛选集合上计算。 */
  final class MarketBreadthViewV1 {
    public int advancing;
    public int declining;
    public int unchanged;
    public int pending;
    public int failed;
  }

  /** ABI149 一次返回的账户与订单工作台上下文。 */
  final class SessionWorkstationContextV1 {
    public boolean hasNetAssets;
    public long netAssetsMinorUnits;
    public boolean hasFrozenMinorUnits;
    public long frozenMinorUnits;
    public String riskTone = "";
    public int completedOrderCount;
    public int cancelledOrderCount;
    public int expiredOrderCount;
    public int rejectedOrderCount;
    public int activeBuyOrderCount;
    public int activeSellOrderCount;
  }

  /** ABI150 会话交易 Presenter 聚合请求。 */
  final class SessionPresenterRequestV1 {
    public String selectedInstrumentId;
    public String ticketSide = "";
    public String ticketMode = "";
    public String ticketFinancing = "";
    public long ticketMarginLeverageHalfUnits;
    public long maximumMarginLeverageHalfUnits;
    public boolean hasTicketQuantity;
    public long ticketQuantityUnits;
    public boolean hasConditionalPrice;
    public long conditionalPriceRaw;
    public String orderTimeInForce = "";
    public int positionClosePercentage;
    public String exitPlanMode = "";
    public String exitPlanTriggerBasis = "";
    public int exitPlanPercentBps;
    public int exitPlanTrailingDistanceBps;
    public int exitPlanDistanceBps;
    public int exitPlanQuantityPercentage;
    public long stopTriggerDiscountBps;
    public String selectedOrderId;
    public boolean hasDisplayPriceChange;
    public long displayPriceReferenceRaw;
    public long displayPriceCurrentRaw;
    public boolean hasDisplayReturn;
    public long displayReturnPnlMinorUnits;
    public long displayReturnCostMinorUnits;
    public boolean hasDisplayOrderQuantity;
    public long displayOrderRequestedUnits;
    public long displayOrderRemainingUnits;
    public boolean hasDisplayCompanySupply;
    public String displayCompanySectorId = "";
    public String displayCompanyFactionId = "";
    public List<String> displayCompanyCoveredMarketIds = Collections.emptyList();
    public int displayCompanyMaximumCommodities;
    public List<SupplyMarketV1> displayCompanyMarkets = Collections.emptyList();
    public List<SupplyClassificationV1> displayCompanyClassifications = Collections.emptyList();
  }

  /** 公司行业供给投影使用的市场商品原始观察行。 */
  final class SupplyCommodityV1 {
    public String commodityId = "";
    public String displayName = "";
    public long availableUnits;
    public long maxSupplyUnits;
    public boolean illegal;
    public boolean supplyLegal;
  }

  /** 公司行业供给投影使用的市场工业供给引用。 */
  final class SupplyIndustryV1 {
    public String industryId = "";
    public List<String> supplyCommodityIds = Collections.emptyList();
  }

  /** 公司行业供给投影使用的市场原始观察。 */
  final class SupplyMarketV1 {
    public String marketId = "";
    public List<SupplyIndustryV1> industries = Collections.emptyList();
    public List<SupplyCommodityV1> commodities = Collections.emptyList();
  }

  /** 公司行业供给投影使用的语义分类结果。 */
  final class SupplyClassificationV1 {
    public boolean classified;
    public String sectorId = "";
    public String marketId = "";
    public String normalizedFactionId = "";
    public String industryId = "";
  }

  /** 单个标的的已提交持仓聚合与平均成本投影。 */
  final class PositionAggregateV1 {
    public String instrumentId = "";
    public boolean overflow;
    public long signedUnits;
    public long signedCostMinor;
    public boolean hasAverageCostRaw;
    public long averageCostRaw;
    public boolean hasAverageEntryRaw;
    public long averageEntryRaw;
    public String averageCostText = "";
    public long shortUnits;
  }

  /** 单笔订单在已提交快照中的数量事实。 */
  final class OrderFactV1 {
    public String orderId = "";
    public long requestedUnits;
    public long remainingUnits;
    public boolean hasFilledUnits;
    public long filledUnits;
  }

  /** ABI150 一次返回的会话交易 Presenter 只读投影。 */
  final class SessionPresenterProjectionV1 {
    public List<PositionAggregateV1> positionAggregates = Collections.emptyList();
    public Map<String, PositionAggregateV1> positionAggregatesById = Collections.emptyMap();
    public List<OrderFactV1> orderFacts = Collections.emptyList();
    public Map<String, OrderFactV1> orderFactsById = Collections.emptyMap();
    public boolean hasSelectedCleanMark;
    public long selectedCleanMarkRaw;
    public long selectedEffectiveLeverageScaled8 = 100_000_000L;
    public boolean hasExitPlanPriceFromPercent;
    public long exitPlanPriceFromPercentRaw;
    public boolean hasExitPlanPriceFromDistance;
    public long exitPlanPriceFromDistanceRaw;
    public boolean hasExitPlanDefaultPrice;
    public long exitPlanDefaultPriceRaw;
    public boolean hasPositionCloseQuantity;
    public long positionCloseQuantityUnits;
    public boolean hasExitPlanCloseQuantity;
    public long exitPlanCloseQuantityUnits;
    public long closeQuantityUnits;
    public boolean hasSellableLongUnits;
    public long sellableLongUnits;
    public long ticketSpendableCashMinorUnits;
    public boolean hasTicketAvailableMargin;
    public long ticketAvailableMarginMinorUnits;
    public boolean hasTicketEstimatedValue;
    public long ticketEstimatedValueMinorUnits;
    public boolean hasTicketCashReservation;
    public long ticketCashReservationPrincipalMinorUnits;
    public long ticketCashReservationFeeMinorUnits;
    public long ticketCashReservationImpactMinorUnits;
    public long ticketCashReservationTotalMinorUnits;
    public long ticketCashReservationShortfallMinorUnits;
    public boolean hasTicketMaximumAffordableCashQuantity;
    public long ticketMaximumAffordableCashQuantityUnits;
    public long ticketMaximumMarginBuyQuantityUnits;
    public long ticketEffectiveMarginLeverageHalfUnits;
    public boolean hasTicketMarginPreview;
    public long ticketMarginPreviewInitialMarginMinorUnits;
    public long ticketMarginPreviewMaintenanceMarginMinorUnits;
    public long ticketMarginPreviewMaxBuyUnits;
    public long ticketMarginPreviewBoundedMaxBuyUnits;
    public boolean hasTicketMarginPreviewLiquidationPrice;
    public long ticketMarginPreviewLiquidationPriceRaw;
    public boolean hasSelectedPreviousCleanMark;
    public long selectedPreviousCleanMarkRaw;
    public boolean hasSelectedCleanMarkDelta;
    public long selectedCleanMarkDeltaRaw;
    public boolean hasSelectedCleanMarkChangePpm;
    public long selectedCleanMarkChangePpm;
    public boolean hasSelectedSpreadRaw;
    public long selectedSpreadRaw;
    public int selectedActiveOrderCount;
    public List<String> selectedActiveOrderIds = Collections.emptyList();
    public boolean hasSelectedOrderFilledUnits;
    public long selectedOrderFilledUnits;
    public int activeAutoBatchCount;
    public long activeAutoBatchRequestedUnits;
    public long activeAutoBatchRemainingUnits;
    public long activeAutoBatchFilledUnits;
    public List<String> activeAutoBatchOrderIds = Collections.emptyList();
    public boolean selectedPositionHasPosition;
    public boolean selectedPositionIsLong;
    public long selectedPositionUnits;
    public long selectedPositionCostMinor;
    public boolean hasSelectedPositionPnl;
    public long selectedPositionPnlMinorUnits;
    public boolean hasSelectedPositionRoi;
    public long selectedPositionRoiPpm;
    public boolean hasSelectedPositionMargin;
    public long selectedPositionMarginMinorUnits;
    public boolean hasSelectedPositionLeverage;
    public long selectedPositionLeverageHundredths;
    public boolean hasSelectedPositionLiquidationPrice;
    public long selectedPositionLiquidationPriceRaw;
    public boolean selectedPositionRequiresLiquidation;
    public String selectedPositionAverageCostText = "";
    public boolean hasSelectedPositionAverageEntryRaw;
    public long selectedPositionAverageEntryRaw;
    public boolean selectedMarginRatioPresent;
    public long selectedMarginRatioPpm;
    public boolean hasSelectedTakeProfit;
    public long selectedTakeProfitRaw;
    public long selectedTakeProfitMarginReturnPercentHundredths;
    public boolean hasSelectedStopLoss;
    public long selectedStopLossRaw;
    public long selectedStopLossMarginReturnPercentHundredths;
    public boolean hasSelectedTrailingStop;
    public long selectedTrailingStopRaw;
    public long selectedTrailingStopMarginReturnPercentHundredths;
    public int diagnosticActiveMarketCount;
    public int diagnosticSuspendedMarketCount;
    public int diagnosticDelistingMarketCount;
    public int diagnosticSettledMarketCount;
    public int diagnosticOtherMarketCount;
    public boolean hasDisplayPriceChangePercent;
    public long displayPriceChangePercentHundredths;
    public boolean hasDisplayReturnPercent;
    public long displayReturnPercentHundredths;
    public boolean hasDisplayOrderFilledUnits;
    public long displayOrderFilledUnits;
    public boolean hasDisplayCompanySupply;
    public List<String> displayCompanySupplyLabels = Collections.emptyList();
    public int displayCompanySupplyOmittedCount;
  }

  /** 单个市场的周期与当日收益、语义色及市值投影。 */
  final class MarketReturnViewV1 {
    public String instrumentId = "";
    public String status = "";
    public long displayPriceRaw;
    public boolean hasReferencePriceRaw;
    public long referencePriceRaw;
    public boolean hasChangePpm;
    public long changePpm;
    public String tone = "";
    public String sessionStatus = "";
    public boolean hasSessionReferencePriceRaw;
    public long sessionReferencePriceRaw;
    public boolean hasSessionChangePpm;
    public long sessionChangePpm;
    public String sessionTone = "";
    public boolean hasPreviousCleanMarkRaw;
    public long previousCleanMarkRaw;
    public boolean hasMarketCapMinorUnits;
    public long marketCapMinorUnits;
  }

  /** 市场筛选表一行所需的已计算业务字段。 */
  final class ScreenerRowV1 {
    public String instrumentId = "";
    public String instrumentStatus = "";
    public boolean held;
    public boolean activeOrder;
    public boolean hasCompany;
    public String returnStatus = "";
    public boolean hasChangePpm;
    public long changePpm;
    public boolean hasMarketCapMinorUnits;
    public long marketCapMinorUnits;
    public String tone = "";
  }

  /** 行业聚合与热度瓦片所需的已计算字段。 */
  final class SectorAggregateV1 {
    public String sectorId = "";
    public String name = "";
    public boolean hasChange;
    public long averagePpm;
    public float intensity;
    public String tone = "";
    public int advancing;
    public int declining;
    public int unchanged;
    public int pending;
    public int failed;
    public boolean hasLeader;
    public String leaderInstrumentId = "";
    public long leaderChangePpm;
  }

  /** 顶部行业广度条的一行。 */
  final class SectorBreadthRowV1 {
    public String name = "";
    public boolean hasChange;
    public double averageRatio;
  }

  /** 公司筛选摘要的结构化片段；标签和拼接由 Java 本地化层完成。 */
  final class FilterSummaryPartV1 {
    public String kind = "";
    public String value = "";
  }

  /**
   * Rust ABI122/124 已提交读视图的薄不可变容器。
   *
   * <p>本对象只持有一份相同 observation 的 Rust typed 读视图，不复制或重算成交、持仓、盈亏、订单或市场结果。
   */
  final class CommittedSnapshotV1 {
    private final CashTradingObservationV1 observation;
    private final String revisionKey;
    private final CashTradingAccountReadViewV1 account;
    private final CashTradingOrderReadViewV1 orders;
    private final Map<String, FillStagedCommitMarketStateV1> markets;
    private final FillStagedCommitMarketStateV1 primary;
    private final Map<String, Price> previousCleanMarks;
    private final Map<String, List<Price>> recentCleanMarks;
    private final Optional<StockRiskResultV1> riskResult;
    private final List<CircuitBreakerEvidenceV1> circuitBreakerEvidence;
    private final long positionValueMinorUnits;
    private final long availableToWithdrawMinorUnits;
    private final List<CashTradingAccountReadViewV1.LotV1> positionLots;
    private final String operationId;
    private final String attemptId;

    /**
     * 创建同一 Rust observation 的只读视图组合。
     *
     * @param observation Rust 已提交观察
     * @param revisionKey 与该 observation 绑定的稳定修订键
     * @param account Rust 已物化账户读视图
     * @param orders Rust 已物化订单读视图
     * @param markets 按工具排序的已提交市场状态
     * @param primary 当前主工具市场状态；市场集合为空时为 null
     * @param previousCleanMarks 按工具记录的上一 clean mark
     * @param recentCleanMarks 按工具记录的有界 clean-mark 历史
     * @param riskResult 可选 Rust 已计算股票风险结果
     * @param circuitBreakerEvidence 与风险观察同窗口的熔断证据
     * @param positionValueMinorUnits Rust 已计算持仓市值
     * @param availableToWithdrawMinorUnits Rust 已计算可提现金额
     */
    public CommittedSnapshotV1(
        CashTradingObservationV1 observation,
        String revisionKey,
        CashTradingAccountReadViewV1 account,
        CashTradingOrderReadViewV1 orders,
        Map<String, FillStagedCommitMarketStateV1> markets,
        FillStagedCommitMarketStateV1 primary,
        Map<String, Price> previousCleanMarks,
        Map<String, List<Price>> recentCleanMarks,
        Optional<StockRiskResultV1> riskResult,
        List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
        long positionValueMinorUnits,
        long availableToWithdrawMinorUnits) {
      this(
          observation,
          revisionKey,
          account,
          orders,
          markets,
          primary,
          previousCleanMarks,
          recentCleanMarks,
          riskResult,
          circuitBreakerEvidence,
          positionValueMinorUnits,
          availableToWithdrawMinorUnits,
          null,
          null);
    }

    /**
     * 创建携带同一 Rust 只读请求 operationId/attemptId 的已提交快照。
     *
     * @param operationId 产生该快照的稳定 operationId；旧兼容路径可为 null
     * @param attemptId 对应单次 attemptId；必须与 operationId 同时存在
     */
    public CommittedSnapshotV1(
        CashTradingObservationV1 observation,
        String revisionKey,
        CashTradingAccountReadViewV1 account,
        CashTradingOrderReadViewV1 orders,
        Map<String, FillStagedCommitMarketStateV1> markets,
        FillStagedCommitMarketStateV1 primary,
        Map<String, Price> previousCleanMarks,
        Map<String, List<Price>> recentCleanMarks,
        Optional<StockRiskResultV1> riskResult,
        List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
        long positionValueMinorUnits,
        long availableToWithdrawMinorUnits,
        String operationId,
        String attemptId) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.revisionKey = requireText(revisionKey, "revisionKey");
      this.account = Objects.requireNonNull(account, "account");
      this.orders = Objects.requireNonNull(orders, "orders");
      if (!observation.equals(account.observation()) || !observation.equals(orders.observation())) {
        throw new IllegalArgumentException("snapshot read views must share one observation");
      }
      this.markets =
          Collections.unmodifiableMap(
              new TreeMap<String, FillStagedCommitMarketStateV1>(
                  Objects.requireNonNull(markets, "markets")));
      this.primary = primary;
      if (primary != null && !this.markets.containsKey(primary.snapshot().instrumentId())) {
        throw new IllegalArgumentException("primary market must belong to the committed markets");
      }
      this.previousCleanMarks =
          Collections.unmodifiableMap(
              new TreeMap<String, Price>(
                  Objects.requireNonNull(previousCleanMarks, "previousCleanMarks")));
      Map<String, List<Price>> copiedRecent = new TreeMap<String, List<Price>>();
      for (Map.Entry<String, List<Price>> entry :
          Objects.requireNonNull(recentCleanMarks, "recentCleanMarks").entrySet()) {
        copiedRecent.put(
            Objects.requireNonNull(entry.getKey(), "instrumentId"),
            Collections.unmodifiableList(
                new ArrayList<Price>(
                    Objects.requireNonNull(entry.getValue(), "recentCleanMarks value"))));
      }
      this.recentCleanMarks = Collections.unmodifiableMap(copiedRecent);
      this.riskResult = Objects.requireNonNull(riskResult, "riskResult");
      this.circuitBreakerEvidence =
          Collections.unmodifiableList(
              new ArrayList<CircuitBreakerEvidenceV1>(
                  Objects.requireNonNull(circuitBreakerEvidence, "circuitBreakerEvidence")));
      this.positionValueMinorUnits = positionValueMinorUnits;
      this.availableToWithdrawMinorUnits = availableToWithdrawMinorUnits;
      if ((operationId == null) != (attemptId == null)) {
        throw new IllegalArgumentException("operationId and attemptId must be paired");
      }
      this.operationId = operationId == null ? null : requireText(operationId, "operationId");
      this.attemptId = attemptId == null ? null : requireText(attemptId, "attemptId");
      List<CashTradingAccountReadViewV1.LotV1> lots =
          new ArrayList<CashTradingAccountReadViewV1.LotV1>();
      for (CashTradingAccountReadViewV1.PositionV1 position : account.positions()) {
        lots.addAll(position.lots());
      }
      this.positionLots = Collections.unmodifiableList(lots);
    }

    /** 返回 Rust committed observation。 */
    public CashTradingObservationV1 observation() {
      return observation;
    }

    /** 返回与当前 observation 绑定的稳定修订键。 */
    public String revisionKey() {
      return revisionKey;
    }

    /** 返回 Rust 已物化账户读视图。 */
    public CashTradingAccountReadViewV1 account() {
      return account;
    }

    /** 返回指定工具的 Rust 已计算生命周期终止就绪摘要。 */
    public Optional<CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatus(
        String instrumentId) {
      return Optional.ofNullable(
          account
              .lifecycleTerminalStatuses()
              .get(Objects.requireNonNull(instrumentId, "instrumentId")));
    }

    /** 返回 Rust 已物化订单读视图。 */
    public CashTradingOrderReadViewV1 orders() {
      return orders;
    }

    /** 返回全部已物化持仓批次，保持 Rust 位置和批次顺序。 */
    public List<CashTradingAccountReadViewV1.LotV1> positionLots() {
      return positionLots;
    }

    /** 返回非终态订单完整视图。 */
    public List<org.sectorbourse.contracts.order.OrderReadViewV1> activeOrders() {
      return orders.activeOrderViews();
    }

    /** 返回终态订单完整视图。 */
    public List<org.sectorbourse.contracts.order.OrderReadViewV1> terminalOrders() {
      return orders.terminalOrderViews();
    }

    /** 返回按工具排序的已提交市场状态。 */
    public Map<String, FillStagedCommitMarketStateV1> markets() {
      return markets;
    }

    /** 返回可选的当前主工具市场状态。 */
    public Optional<FillStagedCommitMarketStateV1> primaryMarket() {
      return Optional.ofNullable(primary);
    }

    /** 返回当前主工具市场状态；快照没有市场时显式失败。 */
    public FillStagedCommitMarketStateV1 primary() {
      if (primary == null) {
        throw new IllegalStateException("committed snapshot does not contain a market");
      }
      return primary;
    }

    /** 返回按工具记录的上一 clean mark。 */
    public Map<String, Price> previousCleanMarks() {
      return previousCleanMarks;
    }

    /** 返回指定工具的上一 clean mark。 */
    public Optional<Price> previousCleanMark(String instrumentId) {
      return Optional.ofNullable(
          previousCleanMarks.get(Objects.requireNonNull(instrumentId, "instrumentId")));
    }

    /** 返回按工具记录的有界 clean-mark 历史。 */
    public Map<String, List<Price>> recentCleanMarks() {
      return recentCleanMarks;
    }

    /** 返回指定工具的 clean-mark 历史；缺失时为空列表。 */
    public List<Price> recentCleanMarks(String instrumentId) {
      List<Price> values =
          recentCleanMarks.get(Objects.requireNonNull(instrumentId, "instrumentId"));
      return values == null ? Collections.<Price>emptyList() : values;
    }

    /** 返回可选 Rust 已计算股票风险结果。 */
    public Optional<StockRiskResultV1> riskResult() {
      return riskResult;
    }

    /** 返回与风险观察同窗口的熔断证据。 */
    public List<CircuitBreakerEvidenceV1> circuitBreakerEvidence() {
      return circuitBreakerEvidence;
    }

    /** 返回 Rust 已计算持仓市值。 */
    public long positionValueMinorUnits() {
      return positionValueMinorUnits;
    }

    /** 返回 Rust 已计算可提现金额。 */
    public long availableToWithdrawMinorUnits() {
      return availableToWithdrawMinorUnits;
    }

    /** 返回产生该只读快照的请求 operationId；旧兼容路径为空。 */
    public Optional<String> operationId() {
      return Optional.ofNullable(operationId);
    }

    /** 返回产生该只读快照的单次 attemptId；旧兼容路径为空。 */
    public Optional<String> attemptId() {
      return Optional.ofNullable(attemptId);
    }

    private static String requireText(String value, String label) {
      Objects.requireNonNull(value, label);
      if (value.trim().isEmpty()) {
        throw new IllegalArgumentException(label + " must not be blank");
      }
      return value;
    }
  }
}
