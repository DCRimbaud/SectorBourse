/*
 * 文件职责：以 LiveRuntimeClientV1 为底座，提供 owner-thread 的 authoritative cash session 包装，
 * 并在同一 Rust owner 会话边界内承载 ABI125 钱包短事务的薄客户端与执行器。
 * 关键输入输出：ABI114/121 构造输入；命令结果、账户/订单/风险/熔断证据/终止回执读视图、snapshot/导出和稳定错误输出。
 * 生命周期：handle 必须在同一线程 init、command、read、snapshot、close；关闭后不得重用。
 * 边界：当前作为插件默认现金交易权威，Java 市场适配器不得写入第二份账户或订单。
 * 失败语义：fence 过期、字段未物化或 owner 结果不完整时 fail closed；不得伪造 ledger 或 lot 数据。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockRiskMarkV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CashTradingRiskReadPortV1;
import org.sectorbourse.contracts.runtime.CashTradingSessionSnapshotV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityExecutorV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityIntentV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityReceiptV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionStatusKindV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;

/**
 * 基于一个 Rust live handle 的生产权威现金会话。
 *
 * <p>本类是默认交易会话的 Rust 现金权威边界。它不拥有旧账本或订单存储，并强制每次调用都发生在创建线程；原生命令结果原样传递，读方法只暴露当前 ABI 实际返回的字段。
 */
public final class RustAuthoritativeCashSessionV1
    implements CashTradingKernelCommandPortV1,
        RustCashTradingReadPortV1,
        CashTradingAccountReadPortV1,
        CashTradingOrderReadPortV1,
        CashTradingRiskReadPortV1,
        TerminationAuthorityExecutorV1,
        AutoCloseable {
  private final LiveRuntimeClientV1 client;
  private final Thread ownerThread;
  private volatile boolean closed;

  private RustAuthoritativeCashSessionV1(LiveRuntimeClientV1 client) {
    this.client = Objects.requireNonNull(client, "client");
    this.ownerThread = Thread.currentThread();
  }

  /** 包装调用方已经创建且绑定当前 owner 线程的同一 live client。 */
  static RustAuthoritativeCashSessionV1 wrapLiveRuntimeClient(LiveRuntimeClientV1 client) {
    Objects.requireNonNull(client, "client");
    client.observation();
    return new RustAuthoritativeCashSessionV1(client);
  }

  /** 使用 ABI114 host bootstrap 创建 owner-thread 现金会话。 */
  public static RustAuthoritativeCashSessionV1 bootstrapHostRuntimeClient(String requestJson) {
    return new RustAuthoritativeCashSessionV1(
        LiveRuntimeClientV1.bootstrapHostRuntimeClient(requestJson));
  }

  static RustAuthoritativeCashSessionV1 bootstrapHostRuntimeClient(
      String requestJson, LiveRuntimeClientV1.Transport transport) {
    return new RustAuthoritativeCashSessionV1(
        LiveRuntimeClientV1.bootstrapHostRuntimeClient(requestJson, transport));
  }

  /** 使用 ABI121 单 key committed snapshot 恢复 owner-thread 现金会话。 */
  public static RustAuthoritativeCashSessionV1 restoreCommittedSnapshot(String singleKeySnapshot) {
    return new RustAuthoritativeCashSessionV1(
        LiveRuntimeClientV1.restoreCommittedSnapshot(singleKeySnapshot));
  }

  static RustAuthoritativeCashSessionV1 restoreCommittedSnapshot(
      String singleKeySnapshot, LiveRuntimeClientV1.Transport transport) {
    return new RustAuthoritativeCashSessionV1(
        LiveRuntimeClientV1.restoreCommittedSnapshot(singleKeySnapshot, transport));
  }

  /**
   * 返回正的原生 handle 身份。
   *
   * @return 正的原生 handle 身份
   */
  public long handleId() {
    requireOwnerThread();
    return client.handleId();
  }

  /** 返回绑定到当前 live handle 的公司生命周期权威端口。 */
  public org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1
      companyLifecycleAuthority() {
    requireOwnerThread();
    requireOpen();
    return new StarsectorCompanyLifecycleAuthorityV1(client);
  }

  /**
   * 返回当前实现无关的权威 observation。
   *
   * @return 权威 observation
   */
  public CashTradingObservationV1 observation() {
    requireOwnerThread();
    requireOpen();
    return mapObservation(client.observation());
  }

  /**
   * 安装或替换 canonical 产品目录。
   *
   * @param productCatalogJson canonical 产品目录
   * @return 强类型安装结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 installProductCatalog(
      String productCatalogJson) {
    requireOwnerThread();
    requireOpen();
    return client.installProductCatalog(productCatalogJson, client.observation().sequence());
  }

  /**
   * 应用一组 EconomyAPI 当前事实并增量更新产品目录。
   *
   * @param observationBodyJson 严格产品目录观测对象
   * @return 强类型观测更新结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 observeProductCatalog(
      String observationBodyJson) {
    requireOwnerThread();
    requireOpen();
    return client.observeProductCatalog(observationBodyJson, client.observation().sequence());
  }

  /**
   * 替换当前产品目录中的全部指数定义。
   *
   * @param replacementBodyJson 严格指数定义替换对象
   * @return 强类型替换结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 replaceProductIndices(
      String replacementBodyJson) {
    requireOwnerThread();
    requireOpen();
    return client.replaceProductIndices(replacementBodyJson, client.observation().sequence());
  }

  /**
   * 读取当前商品主力合约派生视图。
   *
   * @param policyJson 严格 canonical 商品合约周期策略
   * @return 目录存在时的强类型合约视图
   */
  public Optional<LiveRuntimeClientV1.CurrentCommodityContractsViewV1> currentCommodityContracts(
      String policyJson) {
    requireOwnerThread();
    requireOpen();
    return client.readCurrentCommodityContracts(policyJson, client.observation().sequence());
  }

  /**
   * 读取当前产品目录。
   *
   * @return 目录存在时的强类型视图
   */
  public Optional<LiveRuntimeClientV1.ProductCatalogViewV1> productCatalog() {
    requireOwnerThread();
    requireOpen();
    return client.readProductCatalog(client.observation().sequence());
  }

  /**
   * 应用一组主线程商品公开报价观测。
   *
   * @param observationBodyJson 严格商品报价观测对象
   * @return 强类型报价更新结果
   */
  public LiveRuntimeClientV1.ProductQuoteMutationResultV1 observeProductQuotes(
      String observationBodyJson) {
    requireOwnerThread();
    requireOpen();
    return client.observeProductQuotes(observationBodyJson, client.observation().sequence());
  }

  /**
   * 安装 canonical 商品报价快照。
   *
   * @param quoteJson canonical 商品报价快照
   * @param catalogStateHash 快照绑定的产品目录哈希
   * @return 强类型安装结果
   */
  public LiveRuntimeClientV1.ProductQuoteMutationResultV1 installProductQuotes(
      String quoteJson, String catalogStateHash) {
    requireOwnerThread();
    requireOpen();
    return client.installProductQuotes(
        quoteJson, catalogStateHash, client.observation().sequence());
  }

  /**
   * 读取全部商品最新报价。
   *
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeClientV1.ProductQuotesViewV1> productQuotes() {
    requireOwnerThread();
    requireOpen();
    return client.readProductQuotes(client.observation().sequence());
  }

  /**
   * 读取单个商品最新报价和日线尾部。
   *
   * @param sourceModId 商品来源 Mod
   * @param commodityId 来源内商品 ID
   * @param historyDays 日线数量
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeClientV1.ProductQuotesViewV1> productQuoteHistory(
      String sourceModId, String commodityId, int historyDays) {
    requireOwnerThread();
    requireOpen();
    return client.readProductQuotes(
        sourceModId, commodityId, historyDays, client.observation().sequence());
  }

  /**
   * 读取 canonical 商品报价快照供保存。
   *
   * @return 报价存在时的强类型快照
   */
  public Optional<LiveRuntimeClientV1.ProductQuoteSnapshotViewV1> productQuoteSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.readProductQuoteSnapshot(client.observation().sequence());
  }

  /**
   * 使用当前已提交股票报价读取产品目录指数水平。
   *
   * @return 产品目录存在时的强类型指数水平视图
   */
  public Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> productIndexLevels() {
    requireOwnerThread();
    requireOpen();
    return client.readProductIndexLevels(client.observation().sequence());
  }

  /** 读取指定标的的已认证官方日收盘历史。 */
  public LiveRuntimeClientV1.OfficialCloseHistoryViewV1 officialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireOwnerThread();
    requireOpen();
    return client.readOfficialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
  }

  /** 返回当前同代 catalog/quote 引用，仅供同一 owner-thread authority 使用。 */
  public LiveRuntimeClientV1.CommodityMarketReferenceV1 commodityMarketReference() {
    requireOwnerThread();
    requireOpen();
    return client.commodityMarketReference();
  }

  /** 预览商品 LONG 开仓。 */
  public LiveRuntimeClientV1.CommodityTradePreviewV1 previewCommodityOpen(
      String accountId, String sourceModId, String commodityId, long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.previewCommodityOpen(
        accountId, sourceModId, commodityId, quantityUnits, commodityMarketReference());
  }

  /** 预览商品 LONG 平仓。 */
  public LiveRuntimeClientV1.CommodityTradePreviewV1 previewCommodityClose(
      String accountId, String contractInstrumentId, long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.previewCommodityClose(
        accountId, contractInstrumentId, quantityUnits, commodityMarketReference());
  }

  /** 提交商品 LONG 全额现金开仓。 */
  public LiveRuntimeClientV1.CommodityTradeResultV1 openCommodityPosition(
      String requestId,
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.openCommodityPosition(
        requestId, accountId, sourceModId, commodityId, quantityUnits, commodityMarketReference());
  }

  /** 提交商品 LONG FIFO 平仓。 */
  public LiveRuntimeClientV1.CommodityTradeResultV1 closeCommodityPosition(
      String requestId, String accountId, String contractInstrumentId, long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.closeCommodityPosition(
        requestId, accountId, contractInstrumentId, quantityUnits, commodityMarketReference());
  }

  /** 标记一组当前已持有商品合约。 */
  public LiveRuntimeClientV1.CommodityMarkResultV1 markCommodityContracts(
      List<String> contractInstrumentIds) {
    requireOwnerThread();
    requireOpen();
    return client.markCommodityContracts(contractInstrumentIds, commodityMarketReference());
  }

  /** 结算一个到期商品合约的全部账户。 */
  public LiveRuntimeClientV1.CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId) {
    requireOwnerThread();
    requireOpen();
    return client.settleCommodityExpiry(
        requestId, contractInstrumentId, commodityMarketReference());
  }

  /** 读取商品 book；account/contract 均为可选过滤。 */
  public LiveRuntimeClientV1.CommodityBookViewV1 commodityBook(
      String accountId, String contractInstrumentId) {
    requireOwnerThread();
    requireOpen();
    return client.readCommodityBook(accountId, contractInstrumentId, commodityMarketReference());
  }

  /**
   * 在 owner 线程执行一条基金命令。
   *
   * @param commandBodyJson canonical 基金命令体
   * @return 强类型命令结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 executeFundCommand(String commandBodyJson) {
    requireOwnerThread();
    requireOpen();
    return client.executeFundCommand(commandBodyJson, client.observation().sequence());
  }

  /**
   * 读取 canonical 基金 runtime 快照。
   *
   * @return 尚未安装基金状态时为空
   */
  public Optional<LiveRuntimeClientV1.FundSnapshotViewV1> fundRuntimeSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.readFundSnapshot(client.observation().sequence());
  }

  /**
   * 读取基金只读视图。
   *
   * @param orderId 可选订单过滤
   * @return 尚未注册基金时为空
   */
  public Optional<LiveRuntimeClientV1.FundViewV1> fundView(String orderId) {
    requireOwnerThread();
    requireOpen();
    return client.readFundView(client.observation().sequence(), orderId);
  }

  /** 安装分红 runtime canonical 快照。 */
  public LiveRuntimeClientV1.DividendRuntimeMutationV1 installDividendRuntimeSnapshot(
      String runtimeJson) {
    requireOwnerThread();
    requireOpen();
    return client.installDividendRuntimeSnapshot(runtimeJson);
  }

  /** 初始化分红 runtime。 */
  public LiveRuntimeClientV1.DividendRuntimeMutationV1 initializeDividendRuntime(
      String runtimeId, Long serviceDay) {
    requireOwnerThread();
    requireOpen();
    return client.initializeDividendRuntime(runtimeId, serviceDay);
  }

  /** 请求 Rust 判定月报回调归属并原子领取自动月报域。 */
  public MonthlyReportDividendClaimV1 claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    requireOwnerThread();
    requireOpen();
    return client.claimMonthlyReportDividendIncome(
        gameDay, monthBoundaryObserved, accountId, signedUnitsByInstrument, cleanMarksByInstrument);
  }

  /** 注册分红公告。 */
  public LiveRuntimeClientV1.DividendActionMutationV1 registerDividendAction(
      String actionId,
      String companyId,
      String instrumentId,
      long announceDay,
      long recordDay,
      long exDay,
      long payDay,
      long amountPerShareMinorUnits) {
    requireOwnerThread();
    requireOpen();
    return client.registerDividendAction(
        actionId,
        companyId,
        instrumentId,
        announceDay,
        recordDay,
        exDay,
        payDay,
        amountPerShareMinorUnits);
  }

  /** 取消记录日前的分红公告。 */
  public LiveRuntimeClientV1.DividendActionMutationV1 cancelDividendAction(String actionId) {
    requireOwnerThread();
    requireOpen();
    return client.cancelDividendAction(actionId);
  }

  /** 推进分红服务日。 */
  public LiveRuntimeClientV1.DividendAdvanceResultV1 advanceDividendServiceDay(long serviceDay) {
    requireOwnerThread();
    requireOpen();
    return client.advanceDividendServiceDay(serviceDay);
  }

  /** 冻结记录日持仓。 */
  public LiveRuntimeClientV1.DividendFreezeResultV1 freezeDividendRecordDay(
      String actionId, long recordDay, LiveRuntimeClientV1.DividendPositionSnapshotV1 positions) {
    requireOwnerThread();
    requireOpen();
    return client.freezeDividendRecordDay(actionId, recordDay, positions);
  }

  /** 读取分红支付批次。 */
  public LiveRuntimeClientV1.DividendPaymentBatchV1 prepareDividendPaymentBatch(String actionId) {
    requireOwnerThread();
    requireOpen();
    return client.prepareDividendPaymentBatch(actionId);
  }

  /** 仅按 claimId 结算当前分红 payment item。 */
  public LiveRuntimeClientV1.DividendPaymentSettlementV1 settleDividendPayment(String claimId) {
    requireOwnerThread();
    requireOpen();
    return client.settleDividendPayment(claimId);
  }

  /** 读取分红 runtime canonical 快照。 */
  public Optional<LiveRuntimeClientV1.DividendSnapshotViewV1> dividendRuntimeSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.readDividendSnapshot(client.observation().sequence());
  }

  /** 读取分红公告、claim、回执和 current payment item。 */
  public Optional<LiveRuntimeClientV1.DividendViewV1> dividendView(String activeScenario) {
    requireOwnerThread();
    requireOpen();
    return client.readDividendView(client.observation().sequence(), activeScenario);
  }

  /**
   * 返回会话是否已完成关闭。
   *
   * @return 成功关闭后为 {@code true}
   */
  public boolean isClosed() {
    return closed;
  }

  @Override
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.preview(command);
  }

  @Override
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.submit(command);
  }

  /**
   * 预检一笔保证金多头订单，不创建订单、账本或保证金预占。
   *
   * @param command 买入订单意图
   * @return Rust typed 预览
   */
  public OrderPreviewV1 previewMarginLong(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.previewMarginLong(command);
  }

  /**
   * 提交一笔保证金多头订单。
   *
   * @param command 买入订单意图
   * @return Rust typed 提交结果
   */
  public OrderResultV1 submitMarginLong(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.submitMarginLong(command);
  }

  @Override
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.cancel(command);
  }

  @Override
  public CashTradingAccountReadViewV1 readAccount(String accountId) {
    return readAccount(
        accountId,
        java.util.Collections.<CashTradingAccountReadViewV1.LifecycleMarketContextV1>emptyList());
  }

  /** 读取账户快照，并在同一 Rust 操作中投影调用方给定的生命周期事实。 */
  @Override
  public CashTradingAccountReadViewV1 readAccount(
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    requireOwnerThread();
    requireOpen();
    return client.accountSnapshot(accountId, lifecycleMarkets);
  }

  @Override
  public CashTradingOrderReadViewV1 readOrders(
      String accountId, String instrumentId, String orderId) {
    return readOrders(accountId, instrumentId, orderId, CashTradingOrderScopeV1.ALL);
  }

  @Override
  public CashTradingOrderReadViewV1 readOrders(
      String accountId, String instrumentId, String orderId, CashTradingOrderScopeV1 scope) {
    requireOwnerThread();
    requireOpen();
    return client.orderSnapshot(accountId, instrumentId, orderId, scope);
  }

  @Override
  public StockRiskResultV1 readRisk(String accountId, String riskPolicyId) {
    return readRiskWithCircuitBreakers(accountId, riskPolicyId).riskResult();
  }

  /**
   * 通过单次 READ_RISK 读取同一 observation 的风险结果和逐标的熔断证据。
   *
   * @param accountId 稳定账户身份
   * @param riskPolicyId 稳定股票风险策略身份
   * @return 同一读取 fence 下的风险结果与熔断证据
   */
  @Override
  public RiskWithCircuitBreakersV1 readRiskWithCircuitBreakers(
      String accountId, String riskPolicyId) {
    requireOwnerThread();
    requireOpen();
    requireNonEmptyText(accountId, "accountId");
    requireNonEmptyText(riskPolicyId, "riskPolicyId");
    LiveRuntimeClientV1.ObservationV1 before = client.observation();
    LiveRuntimeClientV1.RiskReadResultV1 result =
        client.readRisk(before.generation(), before.sequence(), accountId, riskPolicyId);
    // READ_RISK 在同一 owner 线程内不得推进运行时；响应 observation 已足以验证 fence，
    // 不再额外触发一次 JNI observation 读取。
    if (!before.equals(result.observation())) {
      throw mappingFailure("risk read observation changed or differs from its fence", null);
    }
    return new RiskWithCircuitBreakersV1(
        mapObservation(result.observation()),
        mapRiskResult(accountId, riskPolicyId, result, before),
        result.circuitBreakers());
  }

  /** 从同一 ABI122 committed host 快照映射风险结果与熔断证据。 */
  RiskWithCircuitBreakersV1 mapHostRuntimeRisk(
      String accountId,
      String riskPolicyId,
      LiveRuntimeClientV1.HostRuntimeSnapshotResultV1 hostSnapshot) {
    requireOwnerThread();
    requireOpen();
    requireNonEmptyText(accountId, "accountId");
    requireNonEmptyText(riskPolicyId, "riskPolicyId");
    LiveRuntimeClientV1.HostRuntimeSnapshotResultV1 required =
        Objects.requireNonNull(hostSnapshot, "hostSnapshot");
    LiveRuntimeClientV1.RiskReadResultV1 result = required.risk();
    if (!required.observation().equals(result.observation())) {
      throw mappingFailure("host risk differs from the committed host observation", null);
    }
    return new RiskWithCircuitBreakersV1(
        mapObservation(required.observation()),
        mapRiskResult(accountId, riskPolicyId, result, required.observation()),
        result.circuitBreakers());
  }

  /** 在 owner 线程读取风险结果并由 Rust 形成排序后的账户风险投影。 */
  @Override
  public Optional<RiskAccountProjectionReadViewV1> readRiskAccountProjection(
      String accountId, String riskPolicyId, String borrowInstrumentId) {
    requireOwnerThread();
    requireOpen();
    requireNonEmptyText(accountId, "accountId");
    requireNonEmptyText(riskPolicyId, "riskPolicyId");
    LiveRuntimeClientV1.ObservationV1 before = client.observation();
    LiveRuntimeClientV1.RiskReadResultV1 result =
        client.readRiskWithAccountProjection(accountId, riskPolicyId, borrowInstrumentId);
    if (!before.equals(result.observation())) {
      throw mappingFailure("risk projection observation changed or differs from its fence", null);
    }
    StockRiskResultV1 riskResult = mapRiskResult(accountId, riskPolicyId, result, before);
    LiveRuntimeClientV1.RiskAccountProjectionRawV1 projection = result.riskAccountProjection();
    if (projection == null) {
      throw mappingFailure("risk projection payload is missing", null);
    }
    List<StockRiskPositionValuationV1> orderedPositions =
        orderRiskPositions(riskResult, projection.riskPositionOrder());
    return Optional.of(
        new RiskAccountProjectionReadViewV1(
            riskResult,
            orderedPositions,
            projection.borrowPools(),
            projection.borrowContracts(),
            projection.borrowDataUnavailable(),
            projection.activeRiskOrderCount(),
            projection.recalledContractCount(),
            projection.buyInRequiredContractCount()));
  }

  @Override
  public CompanyValuationReadViewV1 readCompanyValuation(CompanyValuationQueryV1 query) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(query, "query");
    return client.readCompanyValuation(query);
  }

  /**
   * 读取股票借券池和合同视图。
   *
   * @param accountId 可选账户过滤
   * @param instrumentId 可选标的过滤
   * @return 已验证的只读借券池
   */
  @Override
  public List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId) {
    requireOwnerThread();
    requireOpen();
    return client.readBorrowPools(accountId, instrumentId);
  }

  @Override
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.previewOpenShort(command);
  }

  /**
   * 提交一笔股票空头开仓委托。
   *
   * @param command 卖出订单意图
   * @return Rust typed 提交结果
   */
  public OrderResultV1 submitOpenShort(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.submitOpenShort(command);
  }

  /**
   * 预检一笔股票空头买入回补。
   *
   * @param command 买入订单意图
   * @return Rust typed 预览
   */
  public OrderPreviewV1 previewCloseShort(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.previewCloseShort(command).toDomainPreviewOrThrow();
  }

  /**
   * 提交一笔股票空头买入回补。
   *
   * @param command 买入订单意图
   * @return Rust typed 提交结果
   */
  public OrderResultV1 submitCloseShort(OrderSubmissionCommandV1 command) {
    requireOwnerThread();
    requireOpen();
    return client.submitCloseShort(command);
  }

  /**
   * 召回指定借券合同。
   *
   * @return Rust typed 召回结果
   */
  public LiveRuntimeClientV1.BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    requireOwnerThread();
    requireOpen();
    return client.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks);
  }

  /**
   * 执行指定召回合同的强制买券。
   *
   * @return Rust typed 强制买券结果
   */
  public LiveRuntimeClientV1.BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    requireOwnerThread();
    requireOpen();
    return client.executeBuyIn(accountId, borrowId, evidenceHash, executionTick);
  }

  /**
   * 为一个活动借券合同计提当前游戏日费用。
   *
   * @return Rust typed 借券费计提结果
   */
  public LiveRuntimeClientV1.BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay) {
    requireOwnerThread();
    requireOpen();
    return client.accrueBorrowFee(accountId, borrowId, gameDay);
  }

  /**
   * 使用自由现金偿还无担保债务。
   *
   * @return Rust typed 债务偿还结果
   */
  public LiveRuntimeClientV1.DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey) {
    requireOwnerThread();
    requireOpen();
    return client.repayDebt(accountId, amount, idempotencyKey);
  }

  /**
   * 返回一个已验证 canonical 快照。
   *
   * @return 权威快照与 observation
   */
  public CashTradingSessionSnapshotV1 snapshot() {
    LiveRuntimeClientV1.SnapshotResultV1 result = committedSnapshot();
    return new CashTradingSessionSnapshotV1(
        mapObservation(result.observation()), result.snapshotJson());
  }

  /**
   * 返回同一 sequence 下的核心、产品、基金和分红 committed snapshot。
   *
   * <p>调用方只能使用同一结果的字段组装持久化载荷，不得再按字段分别发起读取。
   */
  public LiveRuntimeClientV1.SnapshotResultV1 committedSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.snapshot();
  }

  /** 导出 ABI120 单 key committed snapshot，不推进 observation。 */
  public LiveRuntimeClientV1.CommittedSnapshotExportResultV1 exportCommittedSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.exportCommittedSnapshot();
  }

  /** 返回同一 owner-thread live client，供同包终止与插件适配器后续复用。 */
  LiveRuntimeClientV1 liveRuntimeClient() {
    requireOwnerThread();
    requireOpen();
    return client;
  }

  /**
   * 读取 Rust canonical snapshot 中各工具当前日消耗。
   *
   * @return 工具身份到日消耗单位的不可变映射
   */
  public Map<String, Long> dayConsumedByInstrument() {
    requireOwnerThread();
    requireOpen();
    return client.dayConsumedByInstrument();
  }

  /**
   * 提交一笔由钱包 saga 构造的 canonical ledger transaction。
   *
   * @param transactionJson 严格 canonical transaction JSON
   * @return 原生账本提交结果
   */
  public LiveRuntimeClientV1.LedgerCommitResultV1 commitLedgerTransaction(String transactionJson) {
    requireOwnerThread();
    requireOpen();
    return client.commitLedgerTransaction(transactionJson);
  }

  /**
   * 执行 Rust 权威终止并把 ABI 回执映射为核心 typed 回执。
   *
   * <p>ledgerTransaction 来自 Rust ABI typed 对象映射，不解析或哈希交易 JSON。
   *
   * <p>任一字段、经济闭包或 observation fence 错误都在返回前 fail closed。
   *
   * @param intent 宿主终止域冻结的命令、经济条款与 audit identity
   * @return 核心层可验证的 authority 回执
   */
  @Override
  public TerminationAuthorityReceiptV1 settle(TerminationAuthorityIntentV1 intent) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(intent, "intent");
    LiveRuntimeClientV1.TerminationSettlementReceiptV1 nativeReceipt =
        settleTermination(
            intent.command(),
            intent.auditBatchIdentityHash(),
            intent.referencePrice(),
            intent.feeRate(),
            intent.fixedFee(),
            intent.explicitHaircut());
    return mapTerminationReceipt(
        nativeReceipt.replayed(),
        nativeReceipt.transactionId(),
        intent.auditBatchIdentityHash(),
        nativeReceipt.ledgerTransaction(),
        nativeReceipt.settledQuantity(),
        nativeReceipt.referencePrice(),
        nativeReceipt.grossNotional(),
        nativeReceipt.explicitHaircut(),
        nativeReceipt.grossCashflow(),
        nativeReceipt.carryingAmount(),
        nativeReceipt.terminationFee(),
        nativeReceipt.netCashflow(),
        nativeReceipt.cashIncrease(),
        nativeReceipt.cashDecrease(),
        nativeReceipt.debtIncrease(),
        nativeReceipt.realizedPnl(),
        requiredLong(nativeReceipt.beforePositionVersion(), "beforePositionVersion"),
        requiredText(nativeReceipt.beforePositionHash(), "beforePositionHash"),
        requiredLong(nativeReceipt.afterPositionVersion(), "afterPositionVersion"),
        requiredText(nativeReceipt.afterPositionHash(), "afterPositionHash"));
  }

  /**
   * 按原幂等键读取 Rust 已持久化终止回执。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @return 核心 authority 回执；不存在时为空
   */
  @Override
  public Optional<TerminationAuthorityReceiptV1> findReceipt(
      String accountId, String idempotencyKey) {
    requireOwnerThread();
    requireOpen();
    Optional<LiveRuntimeClientV1.TerminationReceiptViewV1> nativeReceipt =
        client.terminationReceiptByIdempotencyKey(accountId, idempotencyKey);
    if (!nativeReceipt.isPresent()) {
      return Optional.empty();
    }
    LiveRuntimeClientV1.TerminationReceiptViewV1 value = nativeReceipt.get();
    return Optional.of(
        mapTerminationReceipt(
            true,
            value.transactionId(),
            value.auditBatchIdentityHash(),
            value.ledgerTransaction(),
            value.settledQuantity(),
            value.referencePrice(),
            value.grossNotional(),
            value.explicitHaircut(),
            value.grossCashflow(),
            value.carryingAmount(),
            value.terminationFee(),
            value.netCashflow(),
            value.cashIncrease(),
            value.cashDecrease(),
            value.debtIncrease(),
            value.realizedPnl(),
            value.beforePositionVersion(),
            value.beforePositionHash(),
            value.afterPositionVersion(),
            value.afterPositionHash()));
  }

  /**
   * 在 Rust 权威账户和持仓上执行一次全量股票终止结算。
   *
   * @param command 已冻结的终止结算身份与栅栏
   * @param auditBatchIdentityHash 终止批次合约派生的审计身份
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   * @return 已应用或重放的原生结算回执
   */
  public LiveRuntimeClientV1.TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut) {
    return settleTermination(
        command,
        auditBatchIdentityHash,
        referencePrice,
        feeRate,
        fixedFee,
        explicitHaircut,
        client.observation().sequence());
  }

  /**
   * 使用显式 sequence fence 执行或精确重放一次终止结算。
   *
   * @param command 已冻结的终止结算身份与栅栏
   * @param auditBatchIdentityHash 终止批次合约派生的审计身份
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   * @param expectedSequence 客户端观察到或用于恢复的 sequence fence
   * @return 已应用或重放的原生结算回执
   */
  public LiveRuntimeClientV1.TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut,
      long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    return client.settleTermination(
        command,
        auditBatchIdentityHash,
        referencePrice,
        feeRate,
        fixedFee,
        explicitHaircut,
        expectedSequence);
  }

  /**
   * 按幂等键读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @return 回执视图；不存在时为空
   */
  public java.util.Optional<LiveRuntimeClientV1.TerminationReceiptViewV1>
      terminationReceiptByIdempotencyKey(String accountId, String idempotencyKey) {
    requireOwnerThread();
    requireOpen();
    return client.terminationReceiptByIdempotencyKey(accountId, idempotencyKey);
  }

  /**
   * 使用显式旧 sequence 按幂等键读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  public java.util.Optional<LiveRuntimeClientV1.TerminationReceiptViewV1>
      terminationReceiptByIdempotencyKey(
          String accountId, String idempotencyKey, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    return client.terminationReceiptByIdempotencyKey(accountId, idempotencyKey, expectedSequence);
  }

  /**
   * 按交易身份读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @return 回执视图；不存在时为空
   */
  public java.util.Optional<LiveRuntimeClientV1.TerminationReceiptViewV1>
      terminationReceiptByTransactionId(String accountId, String transactionId) {
    requireOwnerThread();
    requireOpen();
    return client.terminationReceiptByTransactionId(accountId, transactionId);
  }

  /**
   * 使用显式旧 sequence 按交易身份读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  public java.util.Optional<LiveRuntimeClientV1.TerminationReceiptViewV1>
      terminationReceiptByTransactionId(
          String accountId, String transactionId, long expectedSequence) {
    requireOwnerThread();
    requireOpen();
    return client.terminationReceiptByTransactionId(accountId, transactionId, expectedSequence);
  }

  /**
   * 查询指定账户交易是否已经提交。
   *
   * @param accountId 账户身份
   * @param transactionId 交易身份
   * @return 已提交时为 {@code true}
   */
  public boolean hasCommittedTransaction(String accountId, String transactionId) {
    requireOwnerThread();
    requireOpen();
    return client.hasCommittedTransaction(accountId, transactionId);
  }

  /** 在单一 live handle 中原子推进市场会话。 */
  public LiveRuntimeClientV1.AdvanceMarketSessionResultV1 advanceMarketSession(String requestJson) {
    requireOwnerThread();
    requireOpen();
    return client.advanceMarketSession(requestJson);
  }

  /** 在 owner 线程上且仅关闭一次原生 handle。 */
  @Override
  public void close() {
    requireOwnerThread();
    if (closed) {
      return;
    }
    client.close();
    closed = true;
  }

  private static StockRiskResultV1 mapRiskResult(
      String accountId,
      String requestedPolicyId,
      LiveRuntimeClientV1.RiskReadResultV1 result,
      LiveRuntimeClientV1.ObservationV1 observation) {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(observation, "observation");
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    if (!policy.policyId().equals(requestedPolicyId)
        || !policy.policyId().equals(result.riskPolicyId())
        || !policy.policyHash().equals(result.riskPolicyHash())) {
      throw mappingFailure("risk result policy is not the supported retail policy", null);
    }
    if (result.evaluationStatus() == LiveRuntimeClientV1.RiskEvaluationStatusV1.AVAILABLE) {
      if (result.riskStatus() == null || result.reasonCode() != null || result.snapshot() == null) {
        throw mappingFailure("available risk result payload is not closed", null);
      }
      try {
        StockRiskSnapshotV1 snapshot =
            mapRiskSnapshot(accountId, policy, result.riskStatus(), result.snapshot(), observation);
        if (snapshot.status() != mapRiskStatus(result.riskStatus())) {
          throw new IllegalArgumentException("risk status differs after Java validation");
        }
        if (snapshot.canOpenRisk() != result.snapshot().canOpenRisk()
            || snapshot.requiresLiquidation() != result.snapshot().requiresLiquidation()) {
          throw new IllegalArgumentException("risk action flags do not close");
        }
        return StockRiskResultV1.available(snapshot);
      } catch (ArithmeticException exception) {
        throw mappingFailure("risk mapping overflowed exact Java arithmetic", exception);
      } catch (IllegalArgumentException exception) {
        throw mappingFailure("risk mapping violates the Java risk contract", exception);
      }
    }
    if (result.evaluationStatus() != LiveRuntimeClientV1.RiskEvaluationStatusV1.UNAVAILABLE
        || result.riskStatus() != null
        || result.reasonCode() == null
        || result.snapshot() != null) {
      throw mappingFailure("unavailable risk result payload is not closed", null);
    }
    return StockRiskResultV1.unavailable(mapRiskReason(result.reasonCode()));
  }

  private static List<StockRiskPositionValuationV1> orderRiskPositions(
      StockRiskResultV1 riskResult, List<String> instrumentOrder) {
    if (!riskResult.snapshot().isPresent()) {
      if (!instrumentOrder.isEmpty()) {
        throw mappingFailure("unavailable risk result contains a position order", null);
      }
      return Collections.emptyList();
    }
    List<StockRiskPositionValuationV1> source = riskResult.snapshot().get().positions();
    Map<String, StockRiskPositionValuationV1> byInstrument =
        new HashMap<String, StockRiskPositionValuationV1>(source.size());
    for (StockRiskPositionValuationV1 position : source) {
      byInstrument.put(position.instrumentId(), position);
    }
    List<StockRiskPositionValuationV1> ordered =
        new ArrayList<StockRiskPositionValuationV1>(instrumentOrder.size());
    Set<String> seen = new java.util.HashSet<String>();
    for (String instrumentId : instrumentOrder) {
      StockRiskPositionValuationV1 position = byInstrument.get(instrumentId);
      if (position == null || !seen.add(instrumentId)) {
        throw mappingFailure("risk position order is not a snapshot permutation", null);
      }
      ordered.add(position);
    }
    if (ordered.size() != source.size()) {
      throw mappingFailure("risk position order omits snapshot positions", null);
    }
    return Collections.unmodifiableList(ordered);
  }

  private static StockRiskSnapshotV1 mapRiskSnapshot(
      String accountId,
      StockRiskPolicyV1 policy,
      LiveRuntimeClientV1.RiskStatusV1 nativeStatus,
      LiveRuntimeClientV1.RiskSnapshotV1 source,
      LiveRuntimeClientV1.ObservationV1 observation) {
    List<StockRiskPositionValuationV1> positions =
        new ArrayList<StockRiskPositionValuationV1>(source.positions().size());
    for (LiveRuntimeClientV1.RiskPositionViewV1 position : source.positions()) {
      positions.add(mapRiskPosition(position, policy, observation));
    }
    OptionalLong marginRatioPpm;
    if (source.marginRatioPpm() == null) {
      marginRatioPpm = OptionalLong.empty();
    } else {
      marginRatioPpm = OptionalLong.of(source.marginRatioPpm().longValue());
    }
    return new StockRiskSnapshotV1(
        accountId,
        policy,
        observation.tick(),
        Money.ofMinorUnits(source.cashMinorUnits()),
        Money.ofMinorUnits(source.cashFreeMinorUnits()),
        Money.ofMinorUnits(source.cashReservedOrderMinorUnits()),
        Money.ofMinorUnits(source.cashRestrictedShortMinorUnits()),
        Money.ofMinorUnits(source.cashSettlementHoldbackMinorUnits()),
        Money.ofMinorUnits(source.cashPayableReserveMinorUnits()),
        Money.ofMinorUnits(source.loanMinorUnits()),
        Money.ofMinorUnits(source.debtMinorUnits()),
        Money.ofMinorUnits(source.payableMinorUnits()),
        Money.ofMinorUnits(source.longRiskValueMinorUnits()),
        Money.ofMinorUnits(source.shortRiskValueMinorUnits()),
        Money.ofMinorUnits(source.grossExposureMinorUnits()),
        Money.ofMinorUnits(source.netExposureMinorUnits()),
        Money.ofMinorUnits(source.marginEquityMinorUnits()),
        Money.ofMinorUnits(source.initialMarginMinorUnits()),
        Money.ofMinorUnits(source.maintenanceMarginMinorUnits()),
        Money.ofMinorUnits(source.warningMarginMinorUnits()),
        Money.ofMinorUnits(source.liquidationMarginMinorUnits()),
        source.explicitMarginAmounts(),
        Money.ofMinorUnits(source.reservedMarginCapacityMinorUnits()),
        Money.ofMinorUnits(source.availableMarginMinorUnits()),
        Money.ofMinorUnits(source.riskBufferMinorUnits()),
        marginRatioPpm,
        mapRiskStatus(nativeStatus),
        positions);
  }

  private static StockRiskPositionValuationV1 mapRiskPosition(
      LiveRuntimeClientV1.RiskPositionViewV1 source,
      StockRiskPolicyV1 policy,
      LiveRuntimeClientV1.ObservationV1 observation) {
    Objects.requireNonNull(source, "position");
    if (source.signedUnits() == 0L
        || source.isLong() != (source.signedUnits() > 0L)
        || source.markPrice() == null
        || source.markTick() == null
        || source.markEvidenceHash() == null) {
      throw new IllegalArgumentException("risk position direction or mark evidence is incomplete");
    }
    long markTick = source.markTick().longValue();
    if (markTick > observation.tick()
        || observation.tick() - markTick > policy.maximumMarkAgeTicks()) {
      throw new IllegalArgumentException("risk position mark is future or stale");
    }
    return new StockRiskPositionValuationV1(
        source.instrumentId(),
        source.signedUnits(),
        StockRiskMarkV1.available(source.markPrice(), markTick, source.markEvidenceHash()),
        Money.ofMinorUnits(source.riskNotionalMinorUnits()),
        Money.ofMinorUnits(source.initialMarginMinorUnits()),
        Money.ofMinorUnits(source.maintenanceMarginMinorUnits()),
        Money.ofMinorUnits(source.warningMarginMinorUnits()),
        Money.ofMinorUnits(source.liquidationMarginMinorUnits()));
  }

  private static StockRiskStatusV1 mapRiskStatus(LiveRuntimeClientV1.RiskStatusV1 status) {
    Objects.requireNonNull(status, "status");
    switch (status) {
      case NO_EXPOSURE:
        return StockRiskStatusV1.NO_EXPOSURE;
      case HEALTHY:
        return StockRiskStatusV1.HEALTHY;
      case WARNING:
        return StockRiskStatusV1.WARNING;
      case MARGIN_CALL:
        return StockRiskStatusV1.MARGIN_CALL;
      case LIQUIDATION_REQUIRED:
        return StockRiskStatusV1.LIQUIDATION_REQUIRED;
      default:
        throw new AssertionError("unreachable risk status: " + status);
    }
  }

  private static StockRiskReasonCodeV1 mapRiskReason(LiveRuntimeClientV1.RiskReasonCodeV1 reason) {
    Objects.requireNonNull(reason, "reason");
    switch (reason) {
      case MISSING_MARK:
        return StockRiskReasonCodeV1.MISSING_MARK;
      case STALE_MARK:
        return StockRiskReasonCodeV1.STALE_MARK;
      case INCONSISTENT_MARK:
        return StockRiskReasonCodeV1.INCONSISTENT_MARK;
      case OVERFLOW:
        return StockRiskReasonCodeV1.OVERFLOW;
      default:
        throw new AssertionError("unreachable risk reason: " + reason);
    }
  }

  /**
   * 把原生终止回执映射成核心契约并保留完整账本证据。
   *
   * <p>ledgerTransaction 已是 ABI 层映射后的不可变值。
   *
   * <p>本方法只转交核心契约校验与复制，不解析交易 JSON、不重算金额或哈希。
   */
  private static TerminationAuthorityReceiptV1 mapTerminationReceipt(
      boolean replayed,
      String transactionId,
      String auditBatchIdentityHash,
      LedgerTransaction ledgerTransaction,
      long settledQuantity,
      Price referencePrice,
      Money grossNotional,
      Money explicitHaircut,
      Money grossCashflow,
      Money carryingAmount,
      Money terminationFee,
      Money netCashflow,
      Money cashIncrease,
      Money cashDecrease,
      Money debtIncrease,
      Money realizedPnl,
      long beforePositionVersion,
      String beforePositionHash,
      long afterPositionVersion,
      String afterPositionHash) {
    return new TerminationAuthorityReceiptV1(
        replayed,
        transactionId,
        auditBatchIdentityHash,
        ledgerTransaction,
        settledQuantity,
        referencePrice,
        grossNotional,
        explicitHaircut,
        grossCashflow,
        carryingAmount,
        terminationFee,
        netCashflow,
        cashIncrease,
        cashDecrease,
        debtIncrease,
        realizedPnl,
        beforePositionVersion,
        beforePositionHash,
        afterPositionVersion,
        afterPositionHash);
  }

  private static long requiredLong(Optional<Long> value, String label) {
    if (!value.isPresent()) {
      throw new IllegalArgumentException(label + " is missing from native termination receipt");
    }
    return value.get().longValue();
  }

  private static String requiredText(Optional<String> value, String label) {
    if (!value.isPresent() || value.get().isEmpty()) {
      throw new IllegalArgumentException(label + " is missing from native termination receipt");
    }
    return value.get();
  }

  private static CashTradingObservationV1 mapObservation(
      LiveRuntimeClientV1.ObservationV1 observation) {
    Objects.requireNonNull(observation, "observation");
    return new CashTradingObservationV1(
        observation.generation(),
        observation.sequence(),
        observation.dayId(),
        observation.tick(),
        observation.ledgerTick(),
        observation.stateHash());
  }

  private static void requireNonEmptyText(String value, String label) {
    if (value == null || value.isEmpty()) {
      throw mappingFailure(label + " must be a non-empty string", null);
    }
  }

  private static LiveRuntimeClientException mappingFailure(String diagnostic, Throwable cause) {
    return new LiveRuntimeClientException(
        LiveRuntimeClientV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "",
        diagnostic,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostDomainMappingFailure());
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          LiveRuntimeClientV1.THREAD_DIAGNOSTIC,
          "",
          "authoritative cash session is restricted to its owner thread",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  private void requireOpen() {
    if (closed || client.isClosed()) {
      throw new LiveRuntimeClientException(
          LiveRuntimeClientV1.CLOSED_DIAGNOSTIC,
          "",
          "authoritative cash session is closed",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  /** ABI125 钱包短事务的 Java 组合执行器，只串联 Rust 计划与一次宿主副作用。 */
  public static final class RustWalletShortTransactionExecutorV1 {
    private final String accountId;
    private final WalletHostPortV1 walletPort;
    private final RustWalletShortTransactionClientV1 client;

    /** 从同一 owner-thread Rust 现金会话和主线程钱包适配器创建执行器。 */
    public RustWalletShortTransactionExecutorV1(
        RustAuthoritativeCashSessionV1 cashSession, WalletHostPortV1 walletPort, String accountId) {
      Objects.requireNonNull(cashSession, "cashSession");
      this.accountId = requireIdentifier(accountId, "accountId", 64);
      this.walletPort = Objects.requireNonNull(walletPort, "walletPort");
      this.client = new RustWalletShortTransactionClientV1(cashSession.liveRuntimeClient());
    }

    /**
     * 执行一条钱包短事务；宿主动作至多调用一次，未知结果不自动重试。
     *
     * @param mode Rust 钱包模式
     * @param requestedAmount 请求金额
     * @param requestId 调用方稳定命令身份
     * @return Rust 终态或 recovery-required 结果
     */
    public WalletShortTransactionResultV1 execute(
        WalletShortTransactionModeV1 mode, Money requestedAmount, String requestId) {
      Objects.requireNonNull(mode, "mode");
      Objects.requireNonNull(requestedAmount, "requestedAmount");
      Objects.requireNonNull(requestId, "requestId");

      final Money observedWalletBalance;
      try {
        observedWalletBalance = walletPort.observeExactBalance();
        if (observedWalletBalance == null || observedWalletBalance.isNegative()) {
          return WalletShortTransactionResultV1.observationFailed(
              requestedAmount, "wallet-observation-invalid");
        }
      } catch (WalletHostPortV1.ObservationException failure) {
        return WalletShortTransactionResultV1.observationFailed(
            requestedAmount, failure.diagnosticCode());
      } catch (RuntimeException failure) {
        return WalletShortTransactionResultV1.observationFailed(
            requestedAmount, "wallet-observation-failed");
      }

      RustWalletShortTransactionClientV1.PreparationV1 preparation =
          client.prepare(requestId, accountId, mode, requestedAmount, observedWalletBalance);
      if (preparation.plan() == null) {
        return preparation.result();
      }
      RustWalletShortTransactionClientV1.PlanV1 plan = preparation.plan();
      WalletHostPortV1.ApplyResultV1 hostResult =
          applyHostOnce(
              plan.accountId,
              plan.observedWalletBalance,
              plan.expectedWalletBalanceAfter,
              plan.walletDelta,
              plan.idempotencyToken,
              plan.attemptId);
      final WalletShortTransactionResultV1 result;
      switch (hostResult.status()) {
        case APPLIED:
          result = client.completeEffect(plan, "CONFIRMED", null);
          break;
        case NOT_APPLIED:
          return client.completeEffect(plan, "FAILED", hostResult.diagnosticCode());
        case UNKNOWN:
          return client.completeEffect(plan, "UNKNOWN", hostResult.diagnosticCode());
        default:
          throw new IllegalStateException("unsupported wallet host status");
      }
      return settleCompensationOnce(plan, result);
    }

    /** 只读返回 Rust 当前 pending/recovery 状态。 */
    public WalletRecoverySnapshotV1 recoverySnapshot() {
      return client.recoverySnapshot();
    }

    private WalletShortTransactionResultV1 settleCompensationOnce(
        RustWalletShortTransactionClientV1.PlanV1 plan, WalletShortTransactionResultV1 result) {
      if (!result.recoveryRequired() || !result.compensationAllowed()) {
        return result;
      }
      RustWalletShortTransactionClientV1.CompensationRequestOutcomeV1 compensationOutcome =
          client.requestCompensation(plan);
      RustWalletShortTransactionClientV1.CompensationV1 compensation =
          compensationOutcome.compensation();
      if (compensation == null) {
        return compensationOutcome.result();
      }
      WalletHostPortV1.ApplyResultV1 compensationHostResult =
          applyHostOnce(
              compensation.accountId,
              plan.expectedWalletBalanceAfter,
              plan.observedWalletBalance,
              compensation.reverseWalletDelta,
              compensation.compensationToken,
              compensation.compensationId);
      switch (compensationHostResult.status()) {
        case APPLIED:
          return client.completeCompensation(plan, compensation, "COMPENSATED", null);
        case NOT_APPLIED:
          return client.completeCompensation(
              plan, compensation, "FAILED", compensationHostResult.diagnosticCode());
        case UNKNOWN:
          return client.completeCompensation(
              plan, compensation, "UNKNOWN", compensationHostResult.diagnosticCode());
        default:
          throw new IllegalStateException("unsupported wallet compensation status");
      }
    }

    private WalletHostPortV1.ApplyResultV1 applyHostOnce(
        String accountId,
        Money expectedBalanceBefore,
        Money expectedBalanceAfter,
        Money walletDelta,
        String idempotencyToken,
        String attemptId) {
      try {
        WalletHostPortV1.ApplyResultV1 result =
            walletPort.applyExactOnce(
                accountId,
                expectedBalanceBefore,
                expectedBalanceAfter,
                walletDelta,
                idempotencyToken,
                attemptId);
        return result == null
            ? WalletHostPortV1.ApplyResultV1.unknown("wallet-host-null-result")
            : result;
      } catch (RuntimeException failure) {
        return WalletHostPortV1.ApplyResultV1.unknown("wallet-host-exception");
      }
    }

    private static String requireIdentifier(String value, String label, int maximumLength) {
      Objects.requireNonNull(value, label);
      if (value.isEmpty() || value.length() > maximumLength) {
        throw new IllegalArgumentException(
            label + " must contain 1 to " + maximumLength + " chars");
      }
      for (int index = 0; index < value.length(); index++) {
        char character = value.charAt(index);
        if (character < 0x21 || character > 0x7e) {
          throw new IllegalArgumentException(label + " must contain visible ASCII without spaces");
        }
      }
      return value;
    }
  }

  /** ABI125 钱包短事务严格客户端，只编码请求、解码闭合响应并同步 observation。 */
  private static final class RustWalletShortTransactionClientV1 {
    private static final Set<String> PLAN_FIELDS =
        keys(
            "baseGeneration",
            "baseSequence",
            "baseDayId",
            "baseTick",
            "baseLedgerTick",
            "baseStateHash",
            "requestId",
            "accountId",
            "mode",
            "requestedAmountMinorUnits",
            "plannedTransferMinorUnits",
            "walletDeltaMinorUnits",
            "observedWalletBalanceMinorUnits",
            "expectedWalletBalanceAfterMinorUnits",
            "mandatoryObligationMinorUnits",
            "debtRepaidMinorUnits",
            "marginLoanRepaidMinorUnits",
            "operationId",
            "attemptId",
            "idempotencyToken",
            "requestFingerprint");
    private static final Set<String> RESULT_FIELDS =
        keys(
            "outcome",
            "requestId",
            "accountId",
            "mode",
            "requestedAmountMinorUnits",
            "plannedTransferMinorUnits",
            "walletDeltaMinorUnits",
            "observedWalletBalanceMinorUnits",
            "expectedWalletBalanceAfterMinorUnits",
            "ledgerAppliedAmountMinorUnits",
            "mandatoryObligationMinorUnits",
            "debtRepaidMinorUnits",
            "marginLoanRepaidMinorUnits",
            "cashFreeAfterMinorUnits",
            "debtAfterMinorUnits",
            "marginLoanAfterMinorUnits",
            "operationId",
            "attemptId",
            "idempotencyToken",
            "requestFingerprint",
            "replayed",
            "recoveryRequired",
            "compensationAllowed",
            "compensationApplied",
            "diagnosticCode");
    private static final Set<String> COMPENSATION_FIELDS =
        keys(
            "accountId",
            "reverseWalletDeltaMinorUnits",
            "operationId",
            "attemptId",
            "idempotencyToken",
            "requestFingerprint",
            "compensationId",
            "compensationToken");
    private static final Set<String> STATUS_FIELDS =
        keys(
            "kind",
            "requestId",
            "accountId",
            "mode",
            "requestedAmountMinorUnits",
            "plannedTransferMinorUnits",
            "operationId",
            "attemptId",
            "idempotencyToken",
            "requestFingerprint",
            "diagnosticCode",
            "compensationAllowed",
            "compensationApplied");

    private final LiveRuntimeClientV1 client;

    RustWalletShortTransactionClientV1(LiveRuntimeClientV1 client) {
      this.client = Objects.requireNonNull(client, "client");
    }

    PreparationV1 prepare(
        String requestId,
        String accountId,
        WalletShortTransactionModeV1 mode,
        Money requestedAmount,
        Money observedWalletBalance) {
      LiveRuntimeClientV1.ObservationV1 before = client.observation();
      Map<String, Object> payload = new LinkedHashMap<String, Object>();
      payload.put("expectedGeneration", before.generation().value());
      payload.put("expectedSequence", Long.valueOf(before.sequence()));
      payload.put("requestId", requestId);
      payload.put("accountId", accountId);
      payload.put("mode", mode.name());
      payload.put("requestedMinorUnits", Long.valueOf(requestedAmount.minorUnits()));
      payload.put(
          "observedWalletBalanceMinorUnits", Long.valueOf(observedWalletBalance.minorUnits()));
      LiveRuntimeEnvelopeV1 response = invoke("PREPARE", payload);
      Map<String, Object> body = requireResult(response, "wallet prepare");
      PreparationV1 result;
      if (response.status == LiveRuntimeEnvelopeV1.StatusV1.PREVIEWED) {
        PlanV1 plan =
            parsePlan(
                requirePhaseObject(body, "PLAN", "plan", "wallet prepare"),
                requestId,
                accountId,
                mode,
                requestedAmount,
                observedWalletBalance,
                before);
        result = PreparationV1.plan(plan);
      } else if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED
          || response.status == LiveRuntimeEnvelopeV1.StatusV1.DEFERRED) {
        Map<String, Object> resultObject =
            requirePhaseObject(body, "RESULT", "result", "wallet prepare");
        WalletShortTransactionResultV1 terminal = parseResult(resultObject);
        if (terminal.replayed() != (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED)) {
          throw protocolFailure("wallet prepare replay status differs from result");
        }
        if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
          requireSuccessfulResult(terminal, "wallet prepare replay");
        }
        if (!terminal.recoveryRequired()) {
          requireResultMatchesRequest(
              resultObject, requestId, accountId, mode, requestedAmount, observedWalletBalance);
        }
        result = PreparationV1.result(terminal);
      } else {
        throw unexpectedStatus(response, "wallet prepare");
      }
      client.acceptWalletShortTransactionObservation(response.observation, false);
      return result;
    }

    WalletShortTransactionResultV1 completeEffect(
        PlanV1 plan, String outcome, String hostDiagnosticCode) {
      Map<String, Object> payload = new LinkedHashMap<String, Object>();
      payload.put("expectedGeneration", plan.baseGeneration);
      payload.put("expectedSequence", Long.valueOf(plan.baseSequence));
      payload.put("requestId", plan.requestId);
      payload.put("accountId", plan.accountId);
      payload.put("mode", plan.mode.name());
      payload.put("requestedMinorUnits", Long.valueOf(plan.requestedAmount.minorUnits()));
      payload.put(
          "observedWalletBalanceMinorUnits", Long.valueOf(plan.observedWalletBalance.minorUnits()));
      payload.put("operationId", plan.operationId);
      payload.put("attemptId", plan.attemptId);
      payload.put("idempotencyToken", plan.idempotencyToken);
      payload.put("requestFingerprint", plan.requestFingerprint);
      payload.put("outcome", outcome);
      if (hostDiagnosticCode != null) {
        payload.put("hostDiagnosticCode", hostDiagnosticCode);
      }
      LiveRuntimeEnvelopeV1 response = invoke("COMPLETE_EFFECT", payload);
      if (response.status != LiveRuntimeEnvelopeV1.StatusV1.APPLIED
          && response.status != LiveRuntimeEnvelopeV1.StatusV1.REPLAYED
          && response.status != LiveRuntimeEnvelopeV1.StatusV1.DEFERRED) {
        throw unexpectedStatus(response, "wallet complete effect");
      }
      Map<String, Object> resultObject =
          requirePhaseObject(
              requireResult(response, "wallet complete effect"),
              "RESULT",
              "result",
              "wallet complete effect");
      WalletShortTransactionResultV1 result = parseResult(resultObject);
      requireResultMatchesPlan(
          resultObject, plan, response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED);
      boolean applied = response.status == LiveRuntimeEnvelopeV1.StatusV1.APPLIED;
      if (result.replayed() != (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED)) {
        throw protocolFailure("wallet complete effect replay flag differs from status");
      }
      if (applied) {
        requireSuccessfulResult(result, "wallet complete effect APPLIED");
      } else if (response.status == LiveRuntimeEnvelopeV1.StatusV1.REPLAYED) {
        requireSuccessfulResult(result, "wallet complete effect REPLAYED");
      }
      if (applied && result.recoveryRequired()) {
        throw protocolFailure("wallet APPLIED response is recovery-required");
      }
      client.acceptWalletShortTransactionObservation(response.observation, applied);
      return result;
    }

    CompensationRequestOutcomeV1 requestCompensation(PlanV1 plan) {
      Map<String, Object> payload = identityPayload(plan);
      LiveRuntimeEnvelopeV1 response = invoke("REQUEST_COMPENSATION", payload);
      Map<String, Object> body = requireResult(response, "wallet request compensation");
      CompensationRequestOutcomeV1 result;
      if (response.status == LiveRuntimeEnvelopeV1.StatusV1.PREVIEWED) {
        CompensationV1 compensation =
            parseCompensation(
                requirePhaseObject(
                    body, "COMPENSATION", "compensation", "wallet request compensation"));
        requireCompensationMatchesPlan(compensation, plan);
        result = CompensationRequestOutcomeV1.dispatch(compensation);
      } else if (response.status == LiveRuntimeEnvelopeV1.StatusV1.DEFERRED) {
        Map<String, Object> resultObject =
            requirePhaseObject(body, "RESULT", "result", "wallet request compensation");
        WalletShortTransactionResultV1 terminal = parseResult(resultObject);
        if (!terminal.recoveryRequired()) {
          throw protocolFailure("wallet compensation denial did not preserve recovery-required");
        }
        requireResultMatchesPlan(resultObject, plan, false);
        result = CompensationRequestOutcomeV1.result(terminal);
      } else {
        throw unexpectedStatus(response, "wallet request compensation");
      }
      client.acceptWalletShortTransactionObservation(response.observation, false);
      return result;
    }

    WalletShortTransactionResultV1 completeCompensation(
        PlanV1 plan, CompensationV1 compensation, String outcome, String hostDiagnosticCode) {
      Map<String, Object> payload = identityPayload(plan);
      payload.put("compensationId", compensation.compensationId);
      payload.put("compensationToken", compensation.compensationToken);
      payload.put("outcome", outcome);
      if (hostDiagnosticCode != null) {
        payload.put("hostDiagnosticCode", hostDiagnosticCode);
      }
      LiveRuntimeEnvelopeV1 response = invoke("COMPLETE_COMPENSATION", payload);
      if (response.status != LiveRuntimeEnvelopeV1.StatusV1.DEFERRED) {
        throw unexpectedStatus(response, "wallet complete compensation");
      }
      Map<String, Object> resultObject =
          requirePhaseObject(
              requireResult(response, "wallet complete compensation"),
              "RESULT",
              "result",
              "wallet complete compensation");
      WalletShortTransactionResultV1 result = parseResult(resultObject);
      if (!result.recoveryRequired()
          || result.replayed()
          || result.compensationApplied() != "COMPENSATED".equals(outcome)) {
        throw protocolFailure("wallet compensation completion did not preserve recovery-required");
      }
      requireResultMatchesPlan(resultObject, plan, false);
      client.acceptWalletShortTransactionObservation(response.observation, false);
      return result;
    }

    WalletRecoverySnapshotV1 recoverySnapshot() {
      LiveRuntimeEnvelopeV1 response = invoke("STATUS", null);
      if (response.status != LiveRuntimeEnvelopeV1.StatusV1.PREVIEWED) {
        throw unexpectedStatus(response, "wallet status");
      }
      Map<String, Object> body = requireResult(response, "wallet status");
      requireExactKeys(body, keys("phase", "statuses"), "wallet status");
      if (!"STATUS".equals(requiredText(body, "phase"))) {
        throw protocolFailure("wallet status phase mismatch");
      }
      List<Object> values = requiredArray(body, "statuses");
      if (values.size() > 1) {
        throw protocolFailure("wallet status returned multiple active transactions");
      }
      List<WalletRecoveryStatusV1> statuses = new ArrayList<WalletRecoveryStatusV1>(values.size());
      for (Object value : values) {
        statuses.add(parseStatus(requireObject(value, "wallet status item")));
      }
      client.acceptWalletShortTransactionObservation(response.observation, false);
      return WalletRecoverySnapshotV1.available(statuses);
    }

    private Map<String, Object> identityPayload(PlanV1 plan) {
      Map<String, Object> payload = new LinkedHashMap<String, Object>();
      payload.put("expectedGeneration", plan.baseGeneration);
      payload.put("operationId", plan.operationId);
      payload.put("attemptId", plan.attemptId);
      payload.put("idempotencyToken", plan.idempotencyToken);
      payload.put("requestFingerprint", plan.requestFingerprint);
      return payload;
    }

    private LiveRuntimeEnvelopeV1 invoke(String action, Map<String, Object> payload) {
      Map<String, Object> envelope = new LinkedHashMap<String, Object>();
      envelope.put("action", action);
      if (payload != null) {
        envelope.put("request", payload);
      }
      return client.invokeWalletShortTransaction(LiveRuntimeJsonWriteV1.write(envelope));
    }

    private static PlanV1 parsePlan(
        Map<String, Object> value,
        String requestId,
        String accountId,
        WalletShortTransactionModeV1 mode,
        Money requestedAmount,
        Money observedWalletBalance,
        LiveRuntimeClientV1.ObservationV1 before) {
      requireExactKeys(value, PLAN_FIELDS, "wallet plan");
      String baseGeneration = requiredText(value, "baseGeneration");
      long baseSequence = requiredNonNegativeLong(value, "baseSequence");
      long baseDayId = requiredNonNegativeLong(value, "baseDayId");
      long baseTick = requiredNonNegativeLong(value, "baseTick");
      long baseLedgerTick = requiredNonNegativeLong(value, "baseLedgerTick");
      String baseStateHash = requiredText(value, "baseStateHash");
      if (!baseGeneration.equals(before.generation().value())
          || baseSequence != before.sequence()
          || baseDayId != before.dayId()
          || baseTick != before.tick()
          || baseLedgerTick != before.ledgerTick()
          || !baseStateHash.equals(before.stateHash())) {
        throw protocolFailure("wallet plan does not close with the request observation");
      }
      if (!requestId.equals(requiredText(value, "requestId"))
          || !accountId.equals(requiredText(value, "accountId"))
          || mode != parseMode(requiredText(value, "mode"))) {
        throw protocolFailure("wallet plan request identity differs");
      }
      Money planRequested =
          Money.ofMinorUnits(requiredPositiveLong(value, "requestedAmountMinorUnits"));
      Money planned = Money.ofMinorUnits(requiredPositiveLong(value, "plannedTransferMinorUnits"));
      Money delta = Money.ofMinorUnits(requiredLong(value, "walletDeltaMinorUnits"));
      Money observed =
          Money.ofMinorUnits(requiredNonNegativeLong(value, "observedWalletBalanceMinorUnits"));
      Money expectedAfter =
          Money.ofMinorUnits(
              requiredNonNegativeLong(value, "expectedWalletBalanceAfterMinorUnits"));
      long mandatory = requiredNonNegativeLong(value, "mandatoryObligationMinorUnits");
      long debtRepaid = requiredNonNegativeLong(value, "debtRepaidMinorUnits");
      long marginLoanRepaid = requiredNonNegativeLong(value, "marginLoanRepaidMinorUnits");
      if (!planRequested.equals(requestedAmount) || !observed.equals(observedWalletBalance)) {
        throw protocolFailure("wallet plan request amounts differ");
      }
      if (mode == WalletShortTransactionModeV1.WITHDRAWAL) {
        if (!delta.equals(planned) || !safePlus(observed, delta).equals(expectedAfter)) {
          throw protocolFailure("wallet withdrawal plan arithmetic is not closed");
        }
      } else {
        if (!delta.isNegative() || !delta.negated().equals(planned)) {
          throw protocolFailure("wallet debit plan delta is not negative planned transfer");
        }
        if (!safeMinus(observed, planned).equals(expectedAfter)) {
          throw protocolFailure("wallet debit plan balance is not closed");
        }
      }
      if (mode == WalletShortTransactionModeV1.WITHDRAWAL
          && (debtRepaid != 0L || marginLoanRepaid != 0L)) {
        throw protocolFailure("wallet withdrawal plan carries liability repayment");
      }
      if (mode == WalletShortTransactionModeV1.DEPOSIT
          && (mandatory != 0L || debtRepaid != 0L || marginLoanRepaid != 0L)) {
        throw protocolFailure("wallet deposit plan carries repayment fields");
      }
      if (sumExceeds(debtRepaid, marginLoanRepaid, planned.minorUnits())) {
        throw protocolFailure("wallet repayment plan exceeds planned transfer");
      }
      return new PlanV1(
          baseGeneration,
          baseSequence,
          requestId,
          accountId,
          mode,
          planRequested,
          planned,
          delta,
          observed,
          expectedAfter,
          Money.ofMinorUnits(mandatory),
          Money.ofMinorUnits(debtRepaid),
          Money.ofMinorUnits(marginLoanRepaid),
          requiredText(value, "operationId"),
          requiredText(value, "attemptId"),
          requiredText(value, "idempotencyToken"),
          requiredText(value, "requestFingerprint"));
    }

    private static WalletShortTransactionResultV1 parseResult(Map<String, Object> value) {
      requireExactKeys(value, RESULT_FIELDS, "wallet result");
      WalletSagaOutcome outcome = parseOutcome(requiredText(value, "outcome"));
      WalletShortTransactionModeV1 mode = parseMode(requiredText(value, "mode"));
      Money requested =
          Money.ofMinorUnits(requiredPositiveLong(value, "requestedAmountMinorUnits"));
      Money planned =
          Money.ofMinorUnits(requiredNonNegativeLong(value, "plannedTransferMinorUnits"));
      Money delta = Money.ofMinorUnits(requiredLong(value, "walletDeltaMinorUnits"));
      long observed = requiredNonNegativeLong(value, "observedWalletBalanceMinorUnits");
      long expectedAfter = requiredNonNegativeLong(value, "expectedWalletBalanceAfterMinorUnits");
      long ledgerApplied = requiredNonNegativeLong(value, "ledgerAppliedAmountMinorUnits");
      requiredNonNegativeLong(value, "mandatoryObligationMinorUnits");
      long debtRepaid = requiredNonNegativeLong(value, "debtRepaidMinorUnits");
      long marginLoanRepaid = requiredNonNegativeLong(value, "marginLoanRepaidMinorUnits");
      requiredNonNegativeLong(value, "cashFreeAfterMinorUnits");
      requiredNonNegativeLong(value, "debtAfterMinorUnits");
      requiredNonNegativeLong(value, "marginLoanAfterMinorUnits");
      optionalText(value, "operationId");
      optionalText(value, "attemptId");
      optionalText(value, "idempotencyToken");
      optionalText(value, "requestFingerprint");
      boolean replayed = requiredBoolean(value, "replayed");
      boolean recoveryRequired = requiredBoolean(value, "recoveryRequired");
      boolean compensationAllowed = requiredBoolean(value, "compensationAllowed");
      boolean compensationApplied = requiredBoolean(value, "compensationApplied");
      String diagnosticCode = optionalText(value, "diagnosticCode");
      if (recoveryRequired != (outcome == WalletSagaOutcome.RECOVERY_REQUIRED)) {
        throw protocolFailure("wallet result recoveryRequired differs from outcome");
      }
      if (compensationAllowed && !recoveryRequired) {
        throw protocolFailure("wallet compensation is allowed outside recovery");
      }
      if (compensationApplied && (!recoveryRequired || compensationAllowed)) {
        throw protocolFailure("wallet compensationApplied state is not closed");
      }
      boolean success =
          outcome == WalletSagaOutcome.COMPLETED || outcome == WalletSagaOutcome.PARTIALLY_APPLIED;
      if (success) {
        if (ledgerApplied <= 0L || ledgerApplied != planned.minorUnits()) {
          throw protocolFailure("wallet success result ledger application does not close");
        }
        if (outcome == WalletSagaOutcome.COMPLETED && !planned.equals(requested)) {
          throw protocolFailure("wallet completed result was partially planned");
        }
        if (outcome == WalletSagaOutcome.PARTIALLY_APPLIED
            && (planned.isZero() || planned.minorUnits() >= requested.minorUnits())) {
          throw protocolFailure("wallet partial result does not reduce the request");
        }
      } else if (ledgerApplied != 0L || replayed) {
        throw protocolFailure("wallet non-success result claims ledger application or replay");
      }
      if (ledgerApplied > planned.minorUnits()
          || sumExceeds(debtRepaid, marginLoanRepaid, ledgerApplied)) {
        throw protocolFailure("wallet result amounts do not close");
      }
      if (mode == WalletShortTransactionModeV1.WITHDRAWAL
          && ledgerApplied > 0L
          && !delta.equals(planned)) {
        throw protocolFailure("wallet withdrawal result delta differs from planned transfer");
      }
      if (mode != WalletShortTransactionModeV1.WITHDRAWAL
          && ledgerApplied > 0L
          && (!delta.isNegative() || !delta.negated().equals(planned))) {
        throw protocolFailure("wallet debit result delta differs from planned transfer");
      }
      if (success) {
        Money expected =
            mode == WalletShortTransactionModeV1.WITHDRAWAL
                ? safePlus(Money.ofMinorUnits(observed), delta)
                : safeMinus(Money.ofMinorUnits(observed), planned);
        if (!expected.equals(Money.ofMinorUnits(expectedAfter))) {
          throw protocolFailure("wallet success result balance boundary is not closed");
        }
      }
      if (observed < 0L || expectedAfter < 0L) {
        throw protocolFailure("wallet result wallet balances must be non-negative");
      }
      return new WalletShortTransactionResultV1(
          outcome,
          requested,
          planned,
          Money.ofMinorUnits(ledgerApplied),
          replayed,
          recoveryRequired,
          compensationAllowed,
          compensationApplied,
          diagnosticCode);
    }

    private static void requireSuccessfulResult(
        WalletShortTransactionResultV1 result, String label) {
      if (result.outcome() != WalletSagaOutcome.COMPLETED
          && result.outcome() != WalletSagaOutcome.PARTIALLY_APPLIED) {
        throw protocolFailure(label + " has a non-success outcome");
      }
      if (result.recoveryRequired()
          || result.compensationAllowed()
          || result.compensationApplied()) {
        throw protocolFailure(label + " carries recovery flags");
      }
    }

    private static void requireResultMatchesRequest(
        Map<String, Object> value,
        String requestId,
        String accountId,
        WalletShortTransactionModeV1 mode,
        Money requestedAmount,
        Money observedWalletBalance) {
      if (!requestId.equals(requiredText(value, "requestId"))
          || !accountId.equals(requiredText(value, "accountId"))
          || mode != parseMode(requiredText(value, "mode"))
          || requiredPositiveLong(value, "requestedAmountMinorUnits")
              != requestedAmount.minorUnits()
          || requiredNonNegativeLong(value, "observedWalletBalanceMinorUnits")
              != observedWalletBalance.minorUnits()) {
        throw protocolFailure("wallet result request identity differs from its command");
      }
    }

    private static void requireResultMatchesPlan(
        Map<String, Object> value, PlanV1 plan, boolean requireSuccessfulAllocation) {
      requireResultMatchesRequest(
          value,
          plan.requestId,
          plan.accountId,
          plan.mode,
          plan.requestedAmount,
          plan.observedWalletBalance);
      long planned = requiredNonNegativeLong(value, "plannedTransferMinorUnits");
      long walletDelta = requiredLong(value, "walletDeltaMinorUnits");
      long expectedAfter = requiredNonNegativeLong(value, "expectedWalletBalanceAfterMinorUnits");
      if (planned != plan.plannedTransfer.minorUnits()
          || walletDelta != plan.walletDelta.minorUnits()
          || expectedAfter != plan.expectedWalletBalanceAfter.minorUnits()) {
        throw protocolFailure("wallet result plan fields differ from the frozen plan");
      }
      if (requireSuccessfulAllocation
          && (requiredNonNegativeLong(value, "mandatoryObligationMinorUnits")
                  != plan.mandatoryObligation.minorUnits()
              || requiredNonNegativeLong(value, "debtRepaidMinorUnits")
                  != plan.debtRepaid.minorUnits()
              || requiredNonNegativeLong(value, "marginLoanRepaidMinorUnits")
                  != plan.marginLoanRepaid.minorUnits())) {
        throw protocolFailure("wallet result allocation differs from the frozen plan");
      }
      if (!plan.operationId.equals(requiredText(value, "operationId"))
          || !plan.attemptId.equals(requiredText(value, "attemptId"))
          || !plan.idempotencyToken.equals(requiredText(value, "idempotencyToken"))
          || !plan.requestFingerprint.equals(requiredText(value, "requestFingerprint"))) {
        throw protocolFailure("wallet result identity differs from the frozen plan");
      }
    }

    private static void requireCompensationMatchesPlan(CompensationV1 value, PlanV1 plan) {
      if (!plan.accountId.equals(value.accountId)
          || !plan.walletDelta.negated().equals(value.reverseWalletDelta)
          || !plan.operationId.equals(value.operationId)
          || !plan.attemptId.equals(value.attemptId)
          || !plan.idempotencyToken.equals(value.idempotencyToken)
          || !plan.requestFingerprint.equals(value.requestFingerprint)) {
        throw protocolFailure("wallet compensation dispatch differs from the frozen plan");
      }
    }

    private static CompensationV1 parseCompensation(Map<String, Object> value) {
      requireExactKeys(value, COMPENSATION_FIELDS, "wallet compensation");
      long reverseDelta = requiredLong(value, "reverseWalletDeltaMinorUnits");
      if (reverseDelta == 0L) {
        throw protocolFailure("wallet compensation delta must be non-zero");
      }
      return new CompensationV1(
          requiredText(value, "accountId"),
          Money.ofMinorUnits(reverseDelta),
          requiredText(value, "operationId"),
          requiredText(value, "attemptId"),
          requiredText(value, "idempotencyToken"),
          requiredText(value, "requestFingerprint"),
          requiredText(value, "compensationId"),
          requiredText(value, "compensationToken"));
    }

    private static WalletRecoveryStatusV1 parseStatus(Map<String, Object> value) {
      requireExactKeys(value, STATUS_FIELDS, "wallet status item");
      WalletShortTransactionStatusKindV1 kind = parseStatusKind(requiredText(value, "kind"));
      Money requested =
          Money.ofMinorUnits(requiredPositiveLong(value, "requestedAmountMinorUnits"));
      Money plannedTransfer =
          Money.ofMinorUnits(requiredNonNegativeLong(value, "plannedTransferMinorUnits"));
      boolean compensationAllowed = requiredBoolean(value, "compensationAllowed");
      boolean compensationApplied = requiredBoolean(value, "compensationApplied");
      if (kind == WalletShortTransactionStatusKindV1.HOST_EFFECT_PENDING
          && (compensationAllowed || compensationApplied)) {
        throw protocolFailure("pending wallet status carries compensation evidence");
      }
      if (compensationAllowed
          && (kind != WalletShortTransactionStatusKindV1.RECOVERY_REQUIRED
              || compensationApplied)) {
        throw protocolFailure("wallet status compensation evidence is not closed");
      }
      WalletRecoveryStatusV1 status =
          new WalletRecoveryStatusV1(
              kind,
              requiredText(value, "requestId"),
              requiredText(value, "accountId"),
              parseMode(requiredText(value, "mode")),
              requested,
              plannedTransfer,
              requiredText(value, "operationId"),
              requiredText(value, "attemptId"),
              requiredText(value, "idempotencyToken"),
              requiredText(value, "requestFingerprint"),
              requiredText(value, "diagnosticCode"),
              compensationAllowed,
              compensationApplied);
      return status;
    }

    private static Map<String, Object> requirePhaseObject(
        Map<String, Object> body, String phase, String field, String label) {
      requireExactKeys(body, keys("phase", field), label);
      if (!phase.equals(requiredText(body, "phase"))) {
        throw protocolFailure(label + " phase mismatch");
      }
      return requiredObject(body.get(field), label + " " + field);
    }

    private static Map<String, Object> requireResult(LiveRuntimeEnvelopeV1 response, String label) {
      if (response.result == null) {
        throw protocolFailure(label + " response has no result object");
      }
      return response.result;
    }

    private static LiveRuntimeClientException unexpectedStatus(
        LiveRuntimeEnvelopeV1 response, String label) {
      return new LiveRuntimeClientException(
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          response.status.name(),
          label + " received unexpected status " + response.status,
          response.observation,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }

    private static LiveRuntimeClientException protocolFailure(String diagnostic) {
      return new LiveRuntimeClientException(
          LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC,
          "",
          diagnostic,
          null,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }

    private static WalletShortTransactionModeV1 parseMode(String value) {
      try {
        return WalletShortTransactionModeV1.valueOf(value);
      } catch (IllegalArgumentException failure) {
        throw protocolFailure("unknown wallet transaction mode");
      }
    }

    private static WalletSagaOutcome parseOutcome(String value) {
      try {
        return WalletSagaOutcome.valueOf(value);
      } catch (IllegalArgumentException failure) {
        throw protocolFailure("unknown wallet transaction outcome");
      }
    }

    private static WalletShortTransactionStatusKindV1 parseStatusKind(String value) {
      try {
        return WalletShortTransactionStatusKindV1.valueOf(value);
      } catch (IllegalArgumentException failure) {
        throw protocolFailure("unknown wallet status kind");
      }
    }

    private static Map<String, Object> requireObject(Object value, String label) {
      if (!(value instanceof Map<?, ?>)) {
        throw protocolFailure(label + " must be an object");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> result = (Map<String, Object>) value;
      return result;
    }

    private static Map<String, Object> requiredObject(Object value, String label) {
      return requireObject(value, label);
    }

    private static List<Object> requiredArray(Map<String, Object> object, String field) {
      Object value = object.get(field);
      if (!(value instanceof List<?>)) {
        throw protocolFailure("wallet field " + field + " must be an array");
      }
      @SuppressWarnings("unchecked")
      List<Object> result = (List<Object>) value;
      return result;
    }

    private static String requiredText(Map<String, Object> object, String field) {
      Object value = object.get(field);
      if (!(value instanceof String) || ((String) value).isEmpty()) {
        throw protocolFailure("wallet field " + field + " must be non-empty text");
      }
      return (String) value;
    }

    private static String optionalText(Map<String, Object> object, String field) {
      Object value = object.get(field);
      if (value == null) {
        return null;
      }
      if (!(value instanceof String) || ((String) value).isEmpty()) {
        throw protocolFailure("wallet optional field " + field + " must be non-empty text or null");
      }
      return (String) value;
    }

    private static long requiredLong(Map<String, Object> object, String field) {
      Object value = object.get(field);
      if (!(value instanceof Long) && !(value instanceof Integer)) {
        throw protocolFailure("wallet field " + field + " must be an integer");
      }
      return ((Number) value).longValue();
    }

    private static long requiredPositiveLong(Map<String, Object> object, String field) {
      long value = requiredLong(object, field);
      if (value <= 0L) {
        throw protocolFailure("wallet field " + field + " must be positive");
      }
      return value;
    }

    private static long requiredNonNegativeLong(Map<String, Object> object, String field) {
      long value = requiredLong(object, field);
      if (value < 0L) {
        throw protocolFailure("wallet field " + field + " must be non-negative");
      }
      return value;
    }

    private static boolean requiredBoolean(Map<String, Object> object, String field) {
      Object value = object.get(field);
      if (!(value instanceof Boolean)) {
        throw protocolFailure("wallet field " + field + " must be boolean");
      }
      return ((Boolean) value).booleanValue();
    }

    private static Money safePlus(Money left, Money right) {
      try {
        return left.plus(right);
      } catch (ArithmeticException failure) {
        throw protocolFailure("wallet protocol arithmetic overflow");
      }
    }

    private static Money safeMinus(Money left, Money right) {
      try {
        return left.minus(right);
      } catch (ArithmeticException failure) {
        throw protocolFailure("wallet protocol arithmetic overflow");
      }
    }

    private static boolean sumExceeds(long left, long right, long limit) {
      if (left < 0L || right < 0L || limit < 0L) {
        return true;
      }
      return left > limit || right > limit - left;
    }

    private static void requireExactKeys(
        Map<String, Object> object, Set<String> expected, String label) {
      if (!object.keySet().equals(expected)) {
        throw protocolFailure(label + " fields do not match the closed schema");
      }
    }

    private static Set<String> keys(String... values) {
      return Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(values)));
    }

    /** prepare 的可执行计划或无需宿主动作结果。 */
    static final class PreparationV1 {
      private final PlanV1 plan;
      private final WalletShortTransactionResultV1 result;

      private PreparationV1(PlanV1 plan, WalletShortTransactionResultV1 result) {
        this.plan = plan;
        this.result = result;
      }

      static PreparationV1 plan(PlanV1 plan) {
        return new PreparationV1(Objects.requireNonNull(plan, "plan"), null);
      }

      static PreparationV1 result(WalletShortTransactionResultV1 result) {
        return new PreparationV1(null, Objects.requireNonNull(result, "result"));
      }

      PlanV1 plan() {
        return plan;
      }

      WalletShortTransactionResultV1 result() {
        return result;
      }
    }

    /** 显式反向补偿请求的两种输出。 */
    static final class CompensationRequestOutcomeV1 {
      private final CompensationV1 compensation;
      private final WalletShortTransactionResultV1 result;

      private CompensationRequestOutcomeV1(
          CompensationV1 compensation, WalletShortTransactionResultV1 result) {
        this.compensation = compensation;
        this.result = result;
      }

      static CompensationRequestOutcomeV1 dispatch(CompensationV1 compensation) {
        return new CompensationRequestOutcomeV1(
            Objects.requireNonNull(compensation, "compensation"), null);
      }

      static CompensationRequestOutcomeV1 result(WalletShortTransactionResultV1 result) {
        return new CompensationRequestOutcomeV1(null, Objects.requireNonNull(result, "result"));
      }

      CompensationV1 compensation() {
        return compensation;
      }

      WalletShortTransactionResultV1 result() {
        return result;
      }
    }

    /** 已冻结的 Rust 钱包短事务计划。 */
    static final class PlanV1 {
      final String baseGeneration;
      final long baseSequence;
      final String requestId;
      final String accountId;
      final WalletShortTransactionModeV1 mode;
      final Money requestedAmount;
      final Money plannedTransfer;
      final Money walletDelta;
      final Money observedWalletBalance;
      final Money expectedWalletBalanceAfter;
      final Money mandatoryObligation;
      final Money debtRepaid;
      final Money marginLoanRepaid;
      final String operationId;
      final String attemptId;
      final String idempotencyToken;
      final String requestFingerprint;

      private PlanV1(
          String baseGeneration,
          long baseSequence,
          String requestId,
          String accountId,
          WalletShortTransactionModeV1 mode,
          Money requestedAmount,
          Money plannedTransfer,
          Money walletDelta,
          Money observedWalletBalance,
          Money expectedWalletBalanceAfter,
          Money mandatoryObligation,
          Money debtRepaid,
          Money marginLoanRepaid,
          String operationId,
          String attemptId,
          String idempotencyToken,
          String requestFingerprint) {
        this.baseGeneration = baseGeneration;
        this.baseSequence = baseSequence;
        this.requestId = requestId;
        this.accountId = accountId;
        this.mode = mode;
        this.requestedAmount = requestedAmount;
        this.plannedTransfer = plannedTransfer;
        this.walletDelta = walletDelta;
        this.observedWalletBalance = observedWalletBalance;
        this.expectedWalletBalanceAfter = expectedWalletBalanceAfter;
        this.mandatoryObligation = mandatoryObligation;
        this.debtRepaid = debtRepaid;
        this.marginLoanRepaid = marginLoanRepaid;
        this.operationId = operationId;
        this.attemptId = attemptId;
        this.idempotencyToken = idempotencyToken;
        this.requestFingerprint = requestFingerprint;
      }
    }

    /** 一次性显式反向补偿。 */
    static final class CompensationV1 {
      final String accountId;
      final Money reverseWalletDelta;
      final String operationId;
      final String attemptId;
      final String idempotencyToken;
      final String requestFingerprint;
      final String compensationId;
      final String compensationToken;

      private CompensationV1(
          String accountId,
          Money reverseWalletDelta,
          String operationId,
          String attemptId,
          String idempotencyToken,
          String requestFingerprint,
          String compensationId,
          String compensationToken) {
        this.accountId = accountId;
        this.reverseWalletDelta = reverseWalletDelta;
        this.operationId = operationId;
        this.attemptId = attemptId;
        this.idempotencyToken = idempotencyToken;
        this.requestFingerprint = requestFingerprint;
        this.compensationId = compensationId;
        this.compensationToken = compensationToken;
      }
    }
  }
}
