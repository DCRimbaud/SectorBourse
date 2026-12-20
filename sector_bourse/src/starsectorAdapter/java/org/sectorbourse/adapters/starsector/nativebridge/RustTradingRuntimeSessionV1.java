/*
 * 职责：把 Rust 权威现金账户/订单/风险/借券池与同一 live handle 的 committed 市场、公司只读投影组合成终端会话。
 * 输入输出：ABI115 host view 的账户、订单、风险、熔断证据与 committed snapshot 的市场、公司数据组成终端读模型。
 * 不变量：generation、账户、day/tick 和账本元数据必须一致；成交与资金历史只使用同一 ABI
 * 账户快照的 recentFills 和 recentLedgerEvents。
 * 边界：全部业务状态来自同一 Rust handle；Java 只构造不可变只读快照和显示历史。
 * 线程/生命周期：所有 read 必须由 owner 线程调用；close 只关闭 Rust hold，不关闭共享市场投影。
 * 最近修改：2026-12-20
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.bootstrap.runtime.CommittedMarketQuoteReadPortV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketQuoteSnapshotV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketViewReadPortV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketViewSnapshotV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeReadSnapshotV1;
import org.sectorbourse.bootstrap.runtime.RustTradingRuntimeMappingV1;
import org.sectorbourse.bootstrap.runtime.TradingFillViewV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeRevisionPortV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;

/** Rust-backed 终端只读会话。 */
public final class RustTradingRuntimeSessionV1
    implements TradingRuntimeSessionV1, TradingRuntimeRevisionPortV1, AutoCloseable {
  private static final Logger LOG = Logger.getLogger(RustTradingRuntimeSessionV1.class);

  private final RustCashTradingReadPortV1 cashSession;
  private final TradingRuntimeSessionV1 marketProjection;
  private final RustMarketStateProjectionV1 rustMarketProjection;
  private final String riskPolicyId;

  /** 同一 owner 线程最近一次完整读取使用的市场快照，仅供紧随其后的修订键复用。 */
  private CommittedMarketQuoteSnapshotV1 lastMarketQuotes;

  private CashTradingObservationV1 lastMarketObservation;

  /** 最近一次完整终端快照及其轻量修订键；只用于同一 owner 线程的重复刷新复用。 */
  private CoreSessionRuntimeReadSnapshotV1 lastCommittedSnapshot;

  private String lastCommittedSnapshotAccountId;

  private CashTradingObservationV1 lastCommittedSnapshotObservation;

  private String lastCommittedSnapshotMarketRevision;

  /**
   * 创建一个由同一 owner 线程读取的 Rust-backed 会话候选。
   *
   * @param cashSession Rust 权威现金只读会话
   * @param marketProjection 市场/公司只读投影源
   * @param riskPolicyId Rust 风险策略身份
   */
  public RustTradingRuntimeSessionV1(
      RustCashTradingReadPortV1 cashSession,
      TradingRuntimeSessionV1 marketProjection,
      String riskPolicyId) {
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.marketProjection = Objects.requireNonNull(marketProjection, "marketProjection");
    this.rustMarketProjection = null;
    this.riskPolicyId = Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    if (riskPolicyId.isEmpty()) {
      throw new IllegalArgumentException("riskPolicyId must not be empty");
    }
  }

  /**
   * 创建完全由 Rust committed 市场 owner 驱动的只读会话。
   *
   * @param cashSession Rust 权威现金只读会话
   * @param marketProjection Rust committed 市场投影
   * @param riskPolicyId Rust 风险策略身份
   */
  public RustTradingRuntimeSessionV1(
      RustCashTradingReadPortV1 cashSession,
      RustMarketStateProjectionV1 marketProjection,
      String riskPolicyId) {
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.marketProjection = null;
    this.rustMarketProjection = Objects.requireNonNull(marketProjection, "marketProjection");
    this.riskPolicyId = Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    if (riskPolicyId.isEmpty()) {
      throw new IllegalArgumentException("riskPolicyId must not be empty");
    }
  }

  /** 返回底层 Rust 现金会话，供交易命令组合根使用。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The composition root owns this live handle and must use the same owner thread.")
  public RustCashTradingReadPortV1 cashSession() {
    return cashSession;
  }

  @Override
  public String committedRevisionKey(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    if (rustMarketProjection != null) {
      CashTradingObservationV1 observation = cashSession.observation();
      RustMarketStateProjectionV1.ViewV1 market = rustMarketProjection.readMarketView();
      requireSameFence(rustMarketProjection.identity(), market.markets(), observation);
      return revisionKey(observation, market.revisionKey());
    }
    if (!(marketProjection instanceof CommittedMarketQuoteReadPortV1)) {
      CoreSessionRuntimeReadSnapshotV1 snapshot = readSnapshot(accountId);
      return revisionKeyFromSnapshot(snapshot);
    }
    CashTradingObservationV1 observation = cashSession.observation();
    CommittedMarketQuoteSnapshotV1 market = reusableOrReadMarketQuotes(observation);
    requireSameFence(market.identity(), market.markets(), observation);
    return revisionKey(observation, market.revisionKey());
  }

  @Override
  public String committedRevisionKeyFor(
      CoreSessionRuntimeReadSnapshotV1 snapshot, String accountId) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(accountId, "accountId");
    if (rustMarketProjection != null) {
      return committedRevisionKey(accountId);
    }
    if (!(marketProjection instanceof CommittedMarketQuoteReadPortV1)) {
      return revisionKeyFromSnapshot(snapshot);
    }
    if (snapshot == lastCommittedSnapshot
        && accountId.equals(lastCommittedSnapshotAccountId)
        && lastCommittedSnapshotObservation != null
        && lastCommittedSnapshotMarketRevision != null) {
      return revisionKey(lastCommittedSnapshotObservation, lastCommittedSnapshotMarketRevision);
    }
    return committedRevisionKey(accountId);
  }

  @Override
  public CoreSessionRuntimeReadSnapshotV1 readSnapshot(String accountId) {
    Objects.requireNonNull(accountId, "accountId");
    if (cashSession instanceof RustAuthoritativeCashSessionV1
        && rustMarketProjection instanceof RustCommittedMarketProjectionV1) {
      return readCommittedHostSnapshot(accountId);
    }
    CashTradingObservationV1 observation = readStage("OBS", cashSession::observation);
    if (lastCommittedSnapshot != null
        && accountId.equals(lastCommittedSnapshotAccountId)
        && observation.equals(lastCommittedSnapshotObservation)
        && lastCommittedSnapshotMarketRevision != null
        && (rustMarketProjection != null
            || (lastMarketQuotes != null
                && lastCommittedSnapshotMarketRevision.equals(lastMarketQuotes.revisionKey())))) {
      return lastCommittedSnapshot;
    }
    org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1 identity;
    Map<String, FillStagedCommitMarketStateV1> markets;
    FillStagedCommitMarketStateV1 primary;
    Map<String, Price> previousMarks;
    Map<String, List<Price>> recentMarks;
    String marketRevision;
    if (rustMarketProjection != null) {
      RustMarketStateProjectionV1.ViewV1 marketView =
          readStage("MKT", rustMarketProjection::readMarketView);
      identity = rustMarketProjection.identity();
      markets = marketView.markets();
      primary = marketView.primary();
      previousMarks = marketView.previousCleanMarks();
      recentMarks = marketView.recentCleanMarks();
      marketRevision = marketView.revisionKey();
    } else {
      CoreSessionRuntimeReadSnapshotV1 fullMarket = null;
      CommittedMarketViewSnapshotV1 marketView = null;
      if (marketProjection instanceof CommittedMarketViewReadPortV1) {
        marketView =
            readStage(
                "MKT",
                () ->
                    ((CommittedMarketViewReadPortV1) marketProjection)
                        .readCommittedMarketView(
                            CoreSessionRuntimeReadSnapshotV1.MARKET_VIEW_CLEAN_MARKS));
      } else {
        fullMarket = readStage("MKT", () -> marketProjection.readSnapshot(accountId));
      }
      if (marketView != null) {
        lastMarketQuotes = marketView.quotes();
        lastMarketObservation = observation;
        identity = marketView.quotes().identity();
        markets = marketView.markets();
        primary = marketView.primary();
        previousMarks = marketView.previousCleanMarks();
        recentMarks = marketView.recentCleanMarks();
        marketRevision = lastMarketQuotes.revisionKey();
      } else {
        identity = fullMarket.identity();
        markets = fullMarket.marketStates();
        primary = fullMarket.marketState().orElse(null);
        previousMarks = previousCleanMarks(fullMarket);
        recentMarks = recentCleanMarks(fullMarket);
        marketRevision = revisionKeyFromSnapshot(fullMarket);
      }
    }
    requireSameFence(identity, markets, observation);
    List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets =
        lifecycleMarketContexts(markets);
    CashTradingAccountReadViewV1 account =
        readStage("ACC", () -> cashSession.readAccount(accountId, lifecycleMarkets));
    CashTradingOrderReadViewV1 orders =
        readStage(
            "ORD",
            () -> cashSession.readOrders(accountId, null, null, CashTradingOrderScopeV1.ALL));
    if (!observation.equals(account.observation())
        || !observation.equals(orders.observation())
        || !accountId.equals(account.accountId())
        || !accountId.equals(orders.accountId())) {
      throw new IllegalStateException("Rust read views do not share one observation/account");
    }
    RustCashTradingReadPortV1.RiskWithCircuitBreakersV1 riskRead =
        readStage("RSK", () -> cashSession.readRiskWithCircuitBreakers(accountId, riskPolicyId));
    if (!observation.equals(riskRead.observation())) {
      throw new IllegalStateException("Rust risk read does not share one observation");
    }
    List<PositionLotV1> positions = RustTradingRuntimeMappingV1.mapPositions(account);
    TreeMap<String, Price> cleanMarks = new TreeMap<String, Price>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      cleanMarks.put(entry.getKey(), entry.getValue().snapshot().cleanMark());
    }
    CashAccountSnapshotV1 cashAccount =
        marginBoundedAccount(
            RustTradingRuntimeMappingV1.mapAccount(account, positions, cleanMarks),
            riskRead.riskResult());
    List<TradingFillViewV1> fills = RustTradingRuntimeMappingV1.mapFills(account);
    CoreSessionRuntimeReadSnapshotV1 snapshot =
        new CoreSessionRuntimeReadSnapshotV1(
            identity,
            cashAccount,
            positions,
            RustTradingRuntimeMappingV1.mapActiveOrders(orders),
            Collections.<FillStagedCommitRecordV1>emptyList(),
            primary == null ? null : primary.snapshot().instrumentId(),
            markets,
            previousMarks,
            riskRead.riskResult(),
            recentMarks,
            Collections.<String, List<CommittedPriceSampleV1>>emptyMap(),
            fills,
            riskRead.circuitBreakers(),
            account.realizedPnl().valueMinorUnits(),
            account.recentLedgerEvents(),
            RustTradingRuntimeMappingV1.mapTerminalOrders(orders),
            OptionalLong.of(observation.ledgerTick()),
            account.unrealizedPnlSummary(),
            account.lifecycleTerminalStatuses());
    lastCommittedSnapshot = snapshot;
    lastCommittedSnapshotAccountId = accountId;
    lastCommittedSnapshotObservation = observation;
    lastCommittedSnapshotMarketRevision = marketRevision;
    return snapshot;
  }

  /** 从同一 ABI115 committed host view 组装账户、订单、风险与市场快照。 */
  private CoreSessionRuntimeReadSnapshotV1 readCommittedHostSnapshot(String accountId) {
    RustAuthoritativeCashSessionV1 authoritativeCash = (RustAuthoritativeCashSessionV1) cashSession;
    RustCommittedMarketProjectionV1 committedProjection =
        (RustCommittedMarketProjectionV1) rustMarketProjection;
    RustHostRuntimeCoreViewV1.SnapshotV1 host =
        readStage("OBS", () -> committedProjection.readHostSnapshot());
    CashTradingObservationV1 observation = host.observation();
    if (lastCommittedSnapshot != null
        && accountId.equals(lastCommittedSnapshotAccountId)
        && observation.equals(lastCommittedSnapshotObservation)) {
      return lastCommittedSnapshot;
    }
    RustMarketStateProjectionV1.ViewV1 marketView = committedProjection.readMarketView();
    Map<String, FillStagedCommitMarketStateV1> markets = marketView.markets();
    requireSameFence(committedProjection.identity(), markets, observation);
    CashTradingAccountReadViewV1 account = host.hostView().account();
    CashTradingOrderReadViewV1 orders = host.hostView().orders();
    if (!observation.equals(account.observation())
        || !observation.equals(orders.observation())
        || !accountId.equals(account.accountId())
        || !accountId.equals(orders.accountId())) {
      throw new IllegalStateException("committed host view does not share one observation/account");
    }
    RustCashTradingReadPortV1.RiskWithCircuitBreakersV1 riskRead =
        readStage(
            "RSK",
            () -> authoritativeCash.mapCommittedHostRisk(accountId, riskPolicyId, host.hostView()));
    if (!observation.equals(riskRead.observation())) {
      throw new IllegalStateException("Rust host risk read does not share one observation");
    }
    List<PositionLotV1> positions = RustTradingRuntimeMappingV1.mapPositions(account);
    TreeMap<String, Price> cleanMarks = new TreeMap<String, Price>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      cleanMarks.put(entry.getKey(), entry.getValue().snapshot().cleanMark());
    }
    CashAccountSnapshotV1 cashAccount =
        marginBoundedAccount(
            RustTradingRuntimeMappingV1.mapAccount(account, positions, cleanMarks),
            riskRead.riskResult());
    List<TradingFillViewV1> fills = RustTradingRuntimeMappingV1.mapFills(account);
    CoreSessionRuntimeReadSnapshotV1 snapshot =
        new CoreSessionRuntimeReadSnapshotV1(
            committedProjection.identity(),
            cashAccount,
            positions,
            RustTradingRuntimeMappingV1.mapActiveOrders(orders),
            Collections.<FillStagedCommitRecordV1>emptyList(),
            marketView.primary().snapshot().instrumentId(),
            markets,
            marketView.previousCleanMarks(),
            riskRead.riskResult(),
            marketView.recentCleanMarks(),
            Collections.<String, List<CommittedPriceSampleV1>>emptyMap(),
            fills,
            riskRead.circuitBreakers(),
            account.realizedPnl().valueMinorUnits(),
            account.recentLedgerEvents(),
            RustTradingRuntimeMappingV1.mapTerminalOrders(orders),
            OptionalLong.of(observation.ledgerTick()),
            account.unrealizedPnlSummary(),
            account.lifecycleTerminalStatuses());
    lastCommittedSnapshot = snapshot;
    lastCommittedSnapshotAccountId = accountId;
    lastCommittedSnapshotObservation = observation;
    lastCommittedSnapshotMarketRevision = marketView.revisionKey();
    return snapshot;
  }

  private List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarketContexts(
      Map<String, FillStagedCommitMarketStateV1> markets) {
    List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> result =
        new ArrayList<CashTradingAccountReadViewV1.LifecycleMarketContextV1>(markets.size());
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      String instrumentId = entry.getKey();
      FillStagedCommitMarketStateV1 market = Objects.requireNonNull(entry.getValue(), "market");
      Optional<CompanyLifecycleStateV1> company = companyForInstrumentInternal(instrumentId);
      result.add(
          new CashTradingAccountReadViewV1.LifecycleMarketContextV1(
              instrumentId,
              market.instrumentStatus(),
              market.availability(),
              company.isPresent() ? company.get().instrumentLifecycle() : null,
              company.isPresent() ? Boolean.valueOf(company.get().listed()) : null));
    }
    return Collections.unmodifiableList(result);
  }

  /** 可提现现金不得超过风险快照允许动用的可用保证金，避免重复使用质押现金。 */
  private static CashAccountSnapshotV1 marginBoundedAccount(
      CashAccountSnapshotV1 account, StockRiskResultV1 riskResult) {
    long withdrawable = 0L;
    if (riskResult.snapshot().isPresent()) {
      long cashFree = account.cashFree().minorUnits();
      long available = riskResult.snapshot().get().availableMargin().minorUnits();
      withdrawable = available <= 0L ? 0L : Math.min(cashFree, available);
    }
    Money bounded = Money.ofMinorUnits(withdrawable);
    if (bounded.equals(account.availableToWithdraw())) {
      return account;
    }
    return new CashAccountSnapshotV1(
        account.accountId(),
        account.ledgerVersion(),
        account.ledgerHash(),
        account.cash(),
        account.cashFree(),
        account.orderReserved(),
        account.positionValue(),
        bounded);
  }

  @Override
  public List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples) {
    return rustMarketProjection != null
        ? rustMarketProjection.readPriceHistory(instrumentId, maximumSamples)
        : marketProjection.readPriceHistory(instrumentId, maximumSamples);
  }

  @Override
  public OptionalLong ledgerTick() {
    return OptionalLong.of(cashSession.observation().ledgerTick());
  }

  @Override
  public List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId) {
    return cashSession.readBorrowPools(accountId, instrumentId);
  }

  @Override
  public StockShortPreviewV1 previewOpenShort(
      org.sectorbourse.contracts.order.OrderSubmissionCommandV1 command) {
    return cashSession.previewOpenShort(command);
  }

  /** 读取指定账户的商品 book；没有 concrete Rust 权威会话时 fail closed。 */
  public LiveRuntimeClientV1.CommodityBookViewV1 commodityBook(
      String accountId, String contractInstrumentId) {
    Objects.requireNonNull(accountId, "accountId");
    if (!(cashSession instanceof RustAuthoritativeCashSessionV1)) {
      throw new IllegalStateException(
          "commodity book requires the Rust authoritative cash session");
    }
    return ((RustAuthoritativeCashSessionV1) cashSession)
        .commodityBook(accountId, contractInstrumentId);
  }

  @Override
  public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
    return companyForInstrumentInternal(instrumentId);
  }

  @Override
  public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return rustMarketProjection != null
        ? rustMarketProjection.companyNewsArchive()
        : marketProjection.companyNewsArchive();
  }

  @Override
  public Optional<CompanyValuationReadViewV1> companyValuation(CompanyValuationQueryV1 query) {
    return Optional.of(cashSession.readCompanyValuation(query));
  }

  @Override
  public Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(
      String accountId, String borrowInstrumentId) {
    return cashSession.readRiskAccountProjection(accountId, riskPolicyId, borrowInstrumentId);
  }

  @Override
  public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
    return rustMarketProjection != null
        ? rustMarketProjection.industryDisruptionLedger()
        : marketProjection.industryDisruptionLedger();
  }

  @Override
  public boolean isClosed() {
    return cashSession.isClosed();
  }

  @Override
  public void close() {
    cashSession.close();
  }

  private Optional<CompanyLifecycleStateV1> companyForInstrumentInternal(String instrumentId) {
    return rustMarketProjection != null
        ? rustMarketProjection.companyForInstrument(instrumentId)
        : marketProjection.companyForInstrument(instrumentId);
  }

  private static void requireSameFence(
      org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1 identity,
      Map<String, FillStagedCommitMarketStateV1> markets,
      CashTradingObservationV1 observation) {
    if (!identity.generationId().equals(observation.generationId())) {
      throw new IllegalStateException("market and Rust generation differ");
    }
    for (FillStagedCommitMarketStateV1 state : markets.values()) {
      if (state.snapshot().dayId() != observation.dayId()
          || state.snapshot().tick() != observation.tick()) {
        throw new IllegalStateException("market and Rust day/tick differ");
      }
    }
  }

  private static String revisionKeyFromSnapshot(CoreSessionRuntimeReadSnapshotV1 snapshot) {
    return snapshot.identity().generationId().value() + ":" + snapshot.hashCode();
  }

  private static String revisionKey(CashTradingObservationV1 observation, String marketRevision) {
    return observation.generationId().value()
        + ":"
        + observation.sequence()
        + ":"
        + observation.dayId()
        + ":"
        + observation.tick()
        + ":"
        + observation.ledgerTick()
        + ":"
        + observation.stateHash()
        + ":"
        + marketRevision;
  }

  private static <T> T readStage(String stageCode, Supplier<T> read) {
    RuntimeJniStageV1 stage = RuntimeJniStageV1.fromCode(stageCode);
    long startedNanos = System.nanoTime();
    boolean developerMode = SectorBourseDiagnosticLog.developerMode();
    try {
      T result = read.get();
      if (developerMode) {
        long elapsedNanos = System.nanoTime() - startedNanos;
        if (elapsedNanos >= 2_000_000L) {
          SectorBourseDiagnosticLog.developer(
              LOG, "SXB-DEV-STAGE-SLOW", stageCode + " elapsedUs=" + (elapsedNanos / 1_000L));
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
      recordJniStage(stage, System.nanoTime() - startedNanos);
    }
  }

  private static void recordJniStage(RuntimeJniStageV1 stage, long elapsedNanos) {
    try {
      RuntimePerformanceTelemetryV1.recordJniStage(stage, Math.max(0L, elapsedNanos));
    } catch (RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][PERF] jni stage telemetry failed.", failure);
    }
  }

  private static Map<String, Price> previousCleanMarks(CoreSessionRuntimeReadSnapshotV1 market) {
    TreeMap<String, Price> result = new TreeMap<String, Price>();
    for (String instrumentId : market.marketStates().keySet()) {
      market.previousCleanMark(instrumentId).ifPresent(value -> result.put(instrumentId, value));
    }
    return result;
  }

  private static Map<String, List<Price>> recentCleanMarks(
      CoreSessionRuntimeReadSnapshotV1 market) {
    TreeMap<String, List<Price>> result = new TreeMap<String, List<Price>>();
    for (String instrumentId : market.marketStates().keySet()) {
      result.put(instrumentId, market.recentCleanMarks(instrumentId));
    }
    return result;
  }

  /** 在权威 observation 未变化时复用最近一次市场读取，避免一次 UI 刷新重复捕获并复制全部 lane。 */
  private CommittedMarketQuoteSnapshotV1 reusableOrReadMarketQuotes(
      CashTradingObservationV1 observation) {
    if (lastMarketQuotes != null
        && lastMarketObservation != null
        && lastMarketObservation.equals(observation)) {
      return lastMarketQuotes;
    }
    CommittedMarketQuoteSnapshotV1 market =
        ((CommittedMarketQuoteReadPortV1) marketProjection).readCommittedMarketQuotes();
    lastMarketQuotes = market;
    lastMarketObservation = observation;
    return market;
  }
}
