/*
 * 文件职责：以 LiveRuntimeDomainAdapterV1 为底座，提供 owner-thread 的 authoritative cash session 包装，
 * 并在同一 Rust owner 会话边界内承载 ABI125 钱包短事务的薄客户端与执行器。
 * 关键输入输出：ABI114/121 构造输入；命令结果、账户/订单/风险/熔断证据/终止回执读视图、snapshot/导出和稳定错误输出。
 * 生命周期：handle 必须在同一线程 init、command、read、snapshot、close；关闭后不得重用。
 * 边界：当前作为插件默认现金交易权威，Java 市场适配器不得写入第二份账户或订单。
 * 失败语义：fence 过期、字段未物化或 owner 结果不完整时 fail closed；不得伪造 ledger 或 lot 数据。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp125WalletShortTransactionRequestV1T;
import sxb.protocol.SxbOp125WalletShortTransactionResultV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionCompensationDispatchViewV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionPayloadV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionPlanViewV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionResultViewV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionStatusViewV1T;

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
  private final LiveRuntimeDomainAdapterV1 client;
  private final Thread ownerThread;
  private volatile boolean closed;

  private RustAuthoritativeCashSessionV1(LiveRuntimeDomainAdapterV1 client) {
    this.client = Objects.requireNonNull(client, "client");
    this.ownerThread = Thread.currentThread();
  }

  /** 包装调用方已经创建且绑定当前 owner 线程的同一 live client。 */
  static RustAuthoritativeCashSessionV1 wrapLiveRuntimeClient(LiveRuntimeDomainAdapterV1 client) {
    Objects.requireNonNull(client, "client");
    client.observation();
    return new RustAuthoritativeCashSessionV1(client);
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

  /** 以生成 typed ABI031 请求应用一组 EconomyAPI 当前事实。 */
  public LiveRuntimeDomainAdapterV1.ProductCatalogMutationResultV1 observeProductCatalog(
      sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    return client.observeProductCatalog(request, client.observation().sequence());
  }

  /** 以 ABI90 生成的 typed 替换体调用 ABI032。 */
  public LiveRuntimeDomainAdapterV1.ProductCatalogMutationResultV1 replaceProductIndices(
      sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T replacementBody) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(replacementBody, "replacementBody");
    sxb.protocol.SxbOp032ReplaceProductIndicesRequestV1T request =
        new sxb.protocol.SxbOp032ReplaceProductIndicesRequestV1T();
    sxb.protocol.SxbProductIndexDefinitionPlannerIndexViewV1T[] indices =
        replacementBody.getIndices();
    if (indices == null) {
      throw new IllegalArgumentException("replacementBody.indices is missing");
    }
    sxb.protocol.SxbHandleProductIndexDefinitionInputDtoV1T[] encoded =
        new sxb.protocol.SxbHandleProductIndexDefinitionInputDtoV1T[indices.length];
    for (int index = 0; index < indices.length; index++) {
      sxb.protocol.SxbProductIndexDefinitionPlannerIndexViewV1T source = indices[index];
      if (source == null) {
        throw new IllegalArgumentException("replacementBody.indices contains null");
      }
      sxb.protocol.SxbHandleProductIndexDefinitionInputDtoV1T target =
          new sxb.protocol.SxbHandleProductIndexDefinitionInputDtoV1T();
      target.setIndexId(source.getIndexId());
      target.setDisplayNameKey(source.getDisplayNameKey());
      target.setKind(source.getKind());
      sxb.protocol.SxbProductIndexDefinitionPlannerComponentViewV1T[] components =
          source.getComponents();
      if (components == null) {
        throw new IllegalArgumentException("replacementBody.indices.components is missing");
      }
      sxb.protocol.SxbHandleProductIndexComponentInputDtoV1T[] encodedComponents =
          new sxb.protocol.SxbHandleProductIndexComponentInputDtoV1T[components.length];
      for (int componentIndex = 0; componentIndex < components.length; componentIndex++) {
        sxb.protocol.SxbProductIndexDefinitionPlannerComponentViewV1T component =
            components[componentIndex];
        if (component == null) {
          throw new IllegalArgumentException("replacementBody component is null");
        }
        sxb.protocol.SxbHandleProductIndexComponentInputDtoV1T componentTarget =
            new sxb.protocol.SxbHandleProductIndexComponentInputDtoV1T();
        componentTarget.setInstrumentId(component.getInstrumentId());
        componentTarget.setWeightPpm(component.getWeightPpm());
        encodedComponents[componentIndex] = componentTarget;
      }
      target.setComponents(encodedComponents);
      encoded[index] = target;
    }
    request.setIndices(encoded);
    return client.replaceProductIndices(request, client.observation().sequence());
  }

  /** 以 typed 商品合约策略读取当前合约。 */
  public Optional<LiveRuntimeDomainAdapterV1.CurrentCommodityContractsViewV1>
      currentCommodityContracts(sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T policy) {
    requireOwnerThread();
    requireOpen();
    return client.readCurrentCommodityContracts(policy, client.observation().sequence());
  }

  /**
   * 读取当前产品目录。
   *
   * @return 目录存在时的强类型视图
   */
  public Optional<LiveRuntimeDomainAdapterV1.ProductCatalogViewV1> productCatalog() {
    requireOwnerThread();
    requireOpen();
    return client.readProductCatalog(client.observation().sequence());
  }

  /** 以生成 typed ABI034 请求应用一组主线程商品公开报价观测。 */
  public LiveRuntimeDomainAdapterV1.ProductQuoteMutationResultV1 observeProductQuotes(
      sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    return client.observeProductQuotes(request, client.observation().sequence());
  }

  /**
   * 读取全部商品最新报价。
   *
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeDomainAdapterV1.ProductQuotesViewV1> productQuotes() {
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
  public Optional<LiveRuntimeDomainAdapterV1.ProductQuotesViewV1> productQuoteHistory(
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
  public Optional<LiveRuntimeDomainAdapterV1.ProductQuoteSnapshotViewV1> productQuoteSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.readProductQuoteSnapshot(client.observation().sequence());
  }

  /**
   * 使用当前已提交股票报价读取产品目录指数水平。
   *
   * @return 产品目录存在时的强类型指数水平视图
   */
  public Optional<LiveRuntimeDomainAdapterV1.ProductIndexLevelsViewV1> productIndexLevels() {
    requireOwnerThread();
    requireOpen();
    return client.readProductIndexLevels(client.observation().sequence());
  }

  /** 读取指定标的的已认证官方日收盘历史。 */
  public LiveRuntimeDomainAdapterV1.OfficialCloseHistoryViewV1 officialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireOwnerThread();
    requireOpen();
    return client.readOfficialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
  }

  /** 返回当前同代 catalog/quote 引用，仅供同一 owner-thread authority 使用。 */
  public LiveRuntimeDomainAdapterV1.CommodityMarketReferenceV1 commodityMarketReference() {
    requireOwnerThread();
    requireOpen();
    return client.commodityMarketReference();
  }

  /** 预览商品 LONG 开仓。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 previewCommodityOpen(
      String accountId, String sourceModId, String commodityId, long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.previewCommodityOpen(
        accountId, sourceModId, commodityId, quantityUnits, commodityMarketReference());
  }

  /** 预览商品 LONG 平仓。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 previewCommodityClose(
      String accountId, String contractInstrumentId, long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.previewCommodityClose(
        accountId, contractInstrumentId, quantityUnits, commodityMarketReference());
  }

  /** 提交商品 LONG 全额现金开仓。 */
  public LiveRuntimeDomainAdapterV1.CommodityTradeResultV1 openCommodityPosition(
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
  public LiveRuntimeDomainAdapterV1.CommodityTradeResultV1 closeCommodityPosition(
      String requestId, String accountId, String contractInstrumentId, long quantityUnits) {
    requireOwnerThread();
    requireOpen();
    return client.closeCommodityPosition(
        requestId, accountId, contractInstrumentId, quantityUnits, commodityMarketReference());
  }

  /** 标记一组当前已持有商品合约。 */
  public LiveRuntimeDomainAdapterV1.CommodityMarkResultV1 markCommodityContracts(
      List<String> contractInstrumentIds) {
    requireOwnerThread();
    requireOpen();
    return client.markCommodityContracts(contractInstrumentIds, commodityMarketReference());
  }

  /** 结算一个到期商品合约的全部账户。 */
  public LiveRuntimeDomainAdapterV1.CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId) {
    requireOwnerThread();
    requireOpen();
    return client.settleCommodityExpiry(
        requestId, contractInstrumentId, commodityMarketReference());
  }

  /** 读取商品 book；account/contract 均为可选过滤。 */
  public LiveRuntimeDomainAdapterV1.CommodityBookViewV1 commodityBook(
      String accountId, String contractInstrumentId) {
    requireOwnerThread();
    requireOpen();
    return client.readCommodityBook(accountId, contractInstrumentId, commodityMarketReference());
  }

  /**
   * 在 owner 线程执行一条基金命令。
   *
   * @param request 生成 typed 基金命令请求
   * @return 强类型命令结果
   */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 executeFundCommand(
      sxb.protocol.SxbOp039FundCommandRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    return client.executeFundCommand(request, client.observation().sequence());
  }

  /** 安装版本化二进制基金 runtime 快照。 */
  public LiveRuntimeDomainAdapterV1.FundCommandResultV1 installFundRuntimeSnapshot(
      byte[] runtimeSnapshot) {
    requireOwnerThread();
    requireOpen();
    return client.installFundRuntimeSnapshot(runtimeSnapshot);
  }

  /**
   * 读取 canonical 基金 runtime 快照。
   *
   * @return 尚未安装基金状态时为空
   */
  public Optional<LiveRuntimeDomainAdapterV1.FundSnapshotViewV1> fundRuntimeSnapshot() {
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
  public Optional<LiveRuntimeDomainAdapterV1.FundViewV1> fundView(String orderId) {
    requireOwnerThread();
    requireOpen();
    return client.readFundView(client.observation().sequence(), orderId);
  }

  /** 安装分红 runtime canonical 快照。 */
  public LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 installDividendRuntimeSnapshot(
      byte[] runtimeSnapshot) {
    requireOwnerThread();
    requireOpen();
    return client.installDividendRuntimeSnapshot(runtimeSnapshot);
  }

  /** 初始化分红 runtime。 */
  public LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 initializeDividendRuntime(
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

  /** 只读投影月报自动股息，不登记 claim 或修改任何账本。 */
  public MonthlyReportDividendClaimV1 previewMonthlyReportDividendIncome(
      long gameDay,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    requireOwnerThread();
    requireOpen();
    return client.previewMonthlyReportDividendIncome(
        gameDay, accountId, signedUnitsByInstrument, cleanMarksByInstrument);
  }

  /** 注册分红公告。 */
  public LiveRuntimeDomainAdapterV1.DividendActionMutationV1 registerDividendAction(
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
  public LiveRuntimeDomainAdapterV1.DividendActionMutationV1 cancelDividendAction(String actionId) {
    requireOwnerThread();
    requireOpen();
    return client.cancelDividendAction(actionId);
  }

  /** 推进分红服务日。 */
  public LiveRuntimeDomainAdapterV1.DividendAdvanceResultV1 advanceDividendServiceDay(
      long serviceDay) {
    requireOwnerThread();
    requireOpen();
    return client.advanceDividendServiceDay(serviceDay);
  }

  /** 冻结记录日持仓。 */
  public LiveRuntimeDomainAdapterV1.DividendFreezeResultV1 freezeDividendRecordDay(
      String actionId,
      long recordDay,
      LiveRuntimeDomainAdapterV1.DividendPositionSnapshotV1 positions) {
    requireOwnerThread();
    requireOpen();
    return client.freezeDividendRecordDay(actionId, recordDay, positions);
  }

  /** 读取分红支付批次。 */
  public LiveRuntimeDomainAdapterV1.DividendPaymentBatchV1 prepareDividendPaymentBatch(
      String actionId) {
    requireOwnerThread();
    requireOpen();
    return client.prepareDividendPaymentBatch(actionId);
  }

  /** 仅按 claimId 结算当前分红 payment item。 */
  public LiveRuntimeDomainAdapterV1.DividendPaymentSettlementV1 settleDividendPayment(
      String claimId) {
    requireOwnerThread();
    requireOpen();
    return client.settleDividendPayment(claimId);
  }

  /** 读取分红 runtime canonical 快照。 */
  public Optional<LiveRuntimeDomainAdapterV1.DividendSnapshotViewV1> dividendRuntimeSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.readDividendSnapshot(client.observation().sequence());
  }

  /** 读取分红公告、claim、回执和 current payment item。 */
  public Optional<LiveRuntimeDomainAdapterV1.DividendViewV1> dividendView(String activeScenario) {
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
    LiveRuntimeDomainAdapterV1.ObservationV1 before = client.observation();
    LiveRuntimeDomainAdapterV1.RiskReadResultV1 result =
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
      LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 hostSnapshot) {
    requireOwnerThread();
    requireOpen();
    requireNonEmptyText(accountId, "accountId");
    requireNonEmptyText(riskPolicyId, "riskPolicyId");
    LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 required =
        Objects.requireNonNull(hostSnapshot, "hostSnapshot");
    LiveRuntimeDomainAdapterV1.RiskReadResultV1 result = required.risk();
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
    LiveRuntimeDomainAdapterV1.ObservationV1 before = client.observation();
    LiveRuntimeDomainAdapterV1.RiskReadResultV1 result =
        client.readRiskWithAccountProjection(accountId, riskPolicyId, borrowInstrumentId);
    if (!before.equals(result.observation())) {
      throw mappingFailure("risk projection observation changed or differs from its fence", null);
    }
    StockRiskResultV1 riskResult = mapRiskResult(accountId, riskPolicyId, result, before);
    LiveRuntimeDomainAdapterV1.RiskAccountProjectionRawV1 projection =
        result.riskAccountProjection();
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
  public LiveRuntimeDomainAdapterV1.BorrowRecallResultV1 recallBorrow(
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
  public LiveRuntimeDomainAdapterV1.BuyInResultV1 executeBuyIn(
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
  public LiveRuntimeDomainAdapterV1.BorrowFeeAccrualResultV1 accrueBorrowFee(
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
  public LiveRuntimeDomainAdapterV1.DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey) {
    requireOwnerThread();
    requireOpen();
    return client.repayDebt(accountId, amount, idempotencyKey);
  }

  /** 导出 ABI120 单 key committed snapshot，不推进 observation。 */
  public LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exportCommittedSnapshot() {
    requireOwnerThread();
    requireOpen();
    return client.exportCommittedSnapshot();
  }

  /** 返回同一 owner-thread live client，供同包终止与插件适配器后续复用。 */
  LiveRuntimeDomainAdapterV1 liveRuntimeClient() {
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
    LiveRuntimeDomainAdapterV1.TerminationSettlementReceiptV1 nativeReceipt =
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
    Optional<LiveRuntimeDomainAdapterV1.TerminationReceiptViewV1> nativeReceipt =
        client.terminationReceiptByIdempotencyKey(accountId, idempotencyKey);
    if (!nativeReceipt.isPresent()) {
      return Optional.empty();
    }
    LiveRuntimeDomainAdapterV1.TerminationReceiptViewV1 value = nativeReceipt.get();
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
  public LiveRuntimeDomainAdapterV1.TerminationSettlementReceiptV1 settleTermination(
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
  public LiveRuntimeDomainAdapterV1.TerminationSettlementReceiptV1 settleTermination(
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
  public java.util.Optional<LiveRuntimeDomainAdapterV1.TerminationReceiptViewV1>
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
  public java.util.Optional<LiveRuntimeDomainAdapterV1.TerminationReceiptViewV1>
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
  public java.util.Optional<LiveRuntimeDomainAdapterV1.TerminationReceiptViewV1>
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
  public java.util.Optional<LiveRuntimeDomainAdapterV1.TerminationReceiptViewV1>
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

  /** 以生成 typed ABI117 请求在单一 live handle 中原子推进市场会话。 */
  public LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 advanceMarketSession(
      sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request) {
    requireOwnerThread();
    requireOpen();
    return client.advanceMarketSession(request);
  }

  /**
   * 为一次受控市场日切签发 worker 租约。
   *
   * <p>调用后到 poll 收敛前，本会话任一 owner 线程入口都会先等待 worker 完成，保证外部看不到 “Rust 已换日、Java 尚未归并 observation”的中间态。
   */
  <T> LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<T> beginAsyncMarketAdvanceSession() {
    return beginAsyncMarketAdvanceSession(result -> {});
  }

  /**
   * 为一次受控市场日切签发 worker 租约，并绑定主线程归并完成回调。
   *
   * <p>回调与 pending 栅栏同步执行，确保直接持有现金会话的 UI、钱包或持久化入口也不会越过 基金净值、商品日终与训练通知等 authority 后置步骤。
   */
  <T> LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<T> beginAsyncMarketAdvanceSession(
      java.util.function.Consumer<T> onMergedOnOwnerThread) {
    requireOwnerThread();
    requireOpen();
    return client.beginAsyncMarketAdvanceSession(onMergedOnOwnerThread);
  }

  /** 主线程非阻塞查询 worker 是否完成；完成时原子归并影子 observation 并返回结果。 */
  <T> java.util.Optional<T> pollAsyncMarketAdvanceOnOwnerThread(
      LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<T> lease) {
    requireOwnerThread();
    requireOpen();
    return client.pollAsyncMarketAdvanceOnOwnerThread(lease);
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
      LiveRuntimeDomainAdapterV1.RiskReadResultV1 result,
      LiveRuntimeDomainAdapterV1.ObservationV1 observation) {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(observation, "observation");
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    if (!policy.policyId().equals(requestedPolicyId)
        || !policy.policyId().equals(result.riskPolicyId())
        || !policy.policyHash().equals(result.riskPolicyHash())) {
      throw mappingFailure("risk result policy is not the supported retail policy", null);
    }
    if (result.evaluationStatus() == LiveRuntimeDomainAdapterV1.RiskEvaluationStatusV1.AVAILABLE) {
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
    if (result.evaluationStatus() != LiveRuntimeDomainAdapterV1.RiskEvaluationStatusV1.UNAVAILABLE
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
      LiveRuntimeDomainAdapterV1.RiskStatusV1 nativeStatus,
      LiveRuntimeDomainAdapterV1.RiskSnapshotV1 source,
      LiveRuntimeDomainAdapterV1.ObservationV1 observation) {
    List<StockRiskPositionValuationV1> positions =
        new ArrayList<StockRiskPositionValuationV1>(source.positions().size());
    for (LiveRuntimeDomainAdapterV1.RiskPositionViewV1 position : source.positions()) {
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
        positions,
        source.canOpenRisk(),
        source.requiresLiquidation());
  }

  private static StockRiskPositionValuationV1 mapRiskPosition(
      LiveRuntimeDomainAdapterV1.RiskPositionViewV1 source,
      StockRiskPolicyV1 policy,
      LiveRuntimeDomainAdapterV1.ObservationV1 observation) {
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

  private static StockRiskStatusV1 mapRiskStatus(LiveRuntimeDomainAdapterV1.RiskStatusV1 status) {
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

  private static StockRiskReasonCodeV1 mapRiskReason(
      LiveRuntimeDomainAdapterV1.RiskReasonCodeV1 reason) {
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
      LiveRuntimeDomainAdapterV1.ObservationV1 observation) {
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
        LiveRuntimeDomainAdapterV1.DOMAIN_MAPPING_DIAGNOSTIC,
        "",
        diagnostic,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostDomainMappingFailure());
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          LiveRuntimeDomainAdapterV1.THREAD_DIAGNOSTIC,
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
          LiveRuntimeDomainAdapterV1.CLOSED_DIAGNOSTIC,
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

  /** 规范化 STATUS 结果；Rust 对空 repeated 字段按省略序列化。 */
  static SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[] walletStatusPayload(
      SxbOp125WalletShortTransactionResultV1T body, String label) {
    RustWalletShortTransactionClientV1.requirePhase(body, "STATUS", label);
    SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[] values = body.getStatuses();
    return values == null
        ? new SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[0]
        : values;
  }

  /** ABI125 钱包短事务 typed 客户端，只映射生成 DTO 并同步 observation。 */
  private static final class RustWalletShortTransactionClientV1 {
    private final LiveRuntimeDomainAdapterV1 client;

    RustWalletShortTransactionClientV1(LiveRuntimeDomainAdapterV1 client) {
      this.client = Objects.requireNonNull(client, "client");
    }

    PreparationV1 prepare(
        String requestId,
        String accountId,
        WalletShortTransactionModeV1 mode,
        Money requestedAmount,
        Money observedWalletBalance) {
      LiveRuntimeDomainAdapterV1.ObservationV1 before = client.observation();
      SxbWalletShortTransactionWalletShortTransactionPayloadV1T payload =
          new SxbWalletShortTransactionWalletShortTransactionPayloadV1T();
      payload.setExpectedGeneration(before.generation().value());
      payload.setHasExpectedSequence(true);
      payload.setExpectedSequence(before.sequence());
      payload.setRequestId(requestId);
      payload.setAccountId(accountId);
      payload.setMode(mode.name());
      payload.setHasRequestedMinorUnits(true);
      payload.setRequestedMinorUnits(requestedAmount.minorUnits());
      payload.setHasObservedWalletBalanceMinorUnits(true);
      payload.setObservedWalletBalanceMinorUnits(observedWalletBalance.minorUnits());
      ResponseEnvelopeV1T response =
          invoke(
              "PREPARE",
              payload,
              "wallet-prepare:"
                  + requestId
                  + ":"
                  + before.generation().value()
                  + ":"
                  + before.sequence());
      SxbOp125WalletShortTransactionResultV1T body = requireResult(response, "wallet prepare");
      int status = response.getStatus();
      PreparationV1 result;
      if (status == LiveStatus.PREVIEWED) {
        requirePhase(body, "PLAN", "wallet prepare");
        if (body.getPlan() == null) {
          throw protocolFailure("wallet prepare plan is missing");
        }
        PlanV1 plan =
            parsePlan(
                body.getPlan(),
                requestId,
                accountId,
                mode,
                requestedAmount,
                observedWalletBalance,
                before);
        result = PreparationV1.plan(plan);
      } else if (status == LiveStatus.REPLAYED || status == LiveStatus.DEFERRED) {
        requirePhase(body, "RESULT", "wallet prepare");
        if (body.getResult() == null) {
          throw protocolFailure("wallet prepare result is missing");
        }
        WalletShortTransactionResultV1 terminal = parseResult(body.getResult());
        if (terminal.replayed() != (status == LiveStatus.REPLAYED)) {
          throw protocolFailure("wallet prepare replay status differs from result");
        }
        if (status == LiveStatus.REPLAYED) {
          requireSuccessfulResult(terminal, "wallet prepare replay");
        }
        if (!terminal.recoveryRequired()) {
          requireResultMatchesRequest(
              body.getResult(), requestId, accountId, mode, requestedAmount, observedWalletBalance);
        }
        result = PreparationV1.result(terminal);
      } else {
        throw unexpectedStatus(response, "wallet prepare");
      }
      client.acceptWalletShortTransactionObservation(
          client.typedWalletObservation(response, "wallet prepare"), false);
      return result;
    }

    WalletShortTransactionResultV1 completeEffect(
        PlanV1 plan, String outcome, String hostDiagnosticCode) {
      SxbWalletShortTransactionWalletShortTransactionPayloadV1T payload =
          new SxbWalletShortTransactionWalletShortTransactionPayloadV1T();
      payload.setExpectedGeneration(plan.baseGeneration);
      payload.setHasExpectedSequence(true);
      payload.setExpectedSequence(plan.baseSequence);
      payload.setRequestId(plan.requestId);
      payload.setAccountId(plan.accountId);
      payload.setMode(plan.mode.name());
      payload.setHasRequestedMinorUnits(true);
      payload.setRequestedMinorUnits(plan.requestedAmount.minorUnits());
      payload.setHasObservedWalletBalanceMinorUnits(true);
      payload.setObservedWalletBalanceMinorUnits(plan.observedWalletBalance.minorUnits());
      payload.setOperationId(plan.operationId);
      payload.setAttemptId(plan.attemptId);
      payload.setIdempotencyToken(plan.idempotencyToken);
      payload.setRequestFingerprint(plan.requestFingerprint);
      payload.setOutcome(outcome);
      if (hostDiagnosticCode != null) {
        payload.setHostDiagnosticCode(hostDiagnosticCode);
      }
      ResponseEnvelopeV1T response =
          invoke(
              "COMPLETE_EFFECT",
              payload,
              "wallet-complete-effect:" + plan.operationId + ":" + plan.attemptId + ":" + outcome);
      int status = response.getStatus();
      if (status != LiveStatus.APPLIED
          && status != LiveStatus.REPLAYED
          && status != LiveStatus.DEFERRED) {
        throw unexpectedStatus(response, "wallet complete effect");
      }
      SxbOp125WalletShortTransactionResultV1T body =
          requireResult(response, "wallet complete effect");
      requirePhase(body, "RESULT", "wallet complete effect");
      if (body.getResult() == null) {
        throw protocolFailure("wallet complete effect result is missing");
      }
      WalletShortTransactionResultV1 result = parseResult(body.getResult());
      boolean applied = status == LiveStatus.APPLIED;
      requireResultMatchesPlan(body.getResult(), plan, applied);
      if (result.replayed() != (status == LiveStatus.REPLAYED)) {
        throw protocolFailure("wallet complete effect replay flag differs from status");
      }
      if (applied || status == LiveStatus.REPLAYED) {
        requireSuccessfulResult(
            result, applied ? "wallet complete effect APPLIED" : "wallet complete effect REPLAYED");
      }
      if (applied && result.recoveryRequired()) {
        throw protocolFailure("wallet APPLIED response is recovery-required");
      }
      client.acceptWalletShortTransactionObservation(
          client.typedWalletObservation(response, "wallet complete effect"), applied);
      return result;
    }

    CompensationRequestOutcomeV1 requestCompensation(PlanV1 plan) {
      SxbWalletShortTransactionWalletShortTransactionPayloadV1T payload = identityPayload(plan);
      ResponseEnvelopeV1T response =
          invoke(
              "REQUEST_COMPENSATION",
              payload,
              "wallet-request-compensation:" + plan.operationId + ":" + plan.attemptId);
      SxbOp125WalletShortTransactionResultV1T body =
          requireResult(response, "wallet request compensation");
      int status = response.getStatus();
      CompensationRequestOutcomeV1 result;
      if (status == LiveStatus.PREVIEWED) {
        requirePhase(body, "COMPENSATION", "wallet request compensation");
        if (body.getCompensation() == null) {
          throw protocolFailure("wallet compensation dispatch is missing");
        }
        CompensationV1 compensation = parseCompensation(body.getCompensation());
        requireCompensationMatchesPlan(compensation, plan);
        result = CompensationRequestOutcomeV1.dispatch(compensation);
      } else if (status == LiveStatus.DEFERRED) {
        requirePhase(body, "RESULT", "wallet request compensation");
        if (body.getResult() == null) {
          throw protocolFailure("wallet compensation result is missing");
        }
        WalletShortTransactionResultV1 terminal = parseResult(body.getResult());
        if (!terminal.recoveryRequired()) {
          throw protocolFailure("wallet compensation denial did not preserve recovery-required");
        }
        requireResultMatchesPlan(body.getResult(), plan, false);
        result = CompensationRequestOutcomeV1.result(terminal);
      } else {
        throw unexpectedStatus(response, "wallet request compensation");
      }
      client.acceptWalletShortTransactionObservation(
          client.typedWalletObservation(response, "wallet request compensation"), false);
      return result;
    }

    WalletShortTransactionResultV1 completeCompensation(
        PlanV1 plan, CompensationV1 compensation, String outcome, String hostDiagnosticCode) {
      SxbWalletShortTransactionWalletShortTransactionPayloadV1T payload = identityPayload(plan);
      payload.setCompensationId(compensation.compensationId);
      payload.setCompensationToken(compensation.compensationToken);
      payload.setOutcome(outcome);
      if (hostDiagnosticCode != null) {
        payload.setHostDiagnosticCode(hostDiagnosticCode);
      }
      ResponseEnvelopeV1T response =
          invoke(
              "COMPLETE_COMPENSATION",
              payload,
              "wallet-complete-compensation:"
                  + plan.operationId
                  + ":"
                  + plan.attemptId
                  + ":"
                  + compensation.compensationId
                  + ":"
                  + outcome);
      if (response.getStatus() != LiveStatus.DEFERRED) {
        throw unexpectedStatus(response, "wallet complete compensation");
      }
      SxbOp125WalletShortTransactionResultV1T body =
          requireResult(response, "wallet complete compensation");
      requirePhase(body, "RESULT", "wallet complete compensation");
      if (body.getResult() == null) {
        throw protocolFailure("wallet complete compensation result is missing");
      }
      WalletShortTransactionResultV1 result = parseResult(body.getResult());
      if (!result.recoveryRequired()
          || result.replayed()
          || result.compensationApplied() != "COMPENSATED".equals(outcome)) {
        throw protocolFailure("wallet compensation completion did not preserve recovery-required");
      }
      requireResultMatchesPlan(body.getResult(), plan, false);
      client.acceptWalletShortTransactionObservation(
          client.typedWalletObservation(response, "wallet complete compensation"), false);
      return result;
    }

    WalletRecoverySnapshotV1 recoverySnapshot() {
      LiveRuntimeDomainAdapterV1.ObservationV1 current = client.observation();
      ResponseEnvelopeV1T response =
          invoke(
              "STATUS",
              null,
              "wallet-status:" + current.generation().value() + ":" + current.sequence());
      if (response.getStatus() != LiveStatus.PREVIEWED) {
        throw unexpectedStatus(response, "wallet status");
      }
      SxbOp125WalletShortTransactionResultV1T body = requireResult(response, "wallet status");
      SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[] values =
          walletStatusPayload(body, "wallet status");
      if (values.length > 1) {
        throw protocolFailure("wallet status returned multiple active transactions");
      }
      List<WalletRecoveryStatusV1> statuses = new ArrayList<WalletRecoveryStatusV1>(values.length);
      for (SxbWalletShortTransactionWalletShortTransactionStatusViewV1T value : values) {
        statuses.add(parseStatus(value));
      }
      client.acceptWalletShortTransactionObservation(
          client.typedWalletObservation(response, "wallet status"), false);
      return WalletRecoverySnapshotV1.available(statuses);
    }

    private static SxbWalletShortTransactionWalletShortTransactionPayloadV1T identityPayload(
        PlanV1 plan) {
      SxbWalletShortTransactionWalletShortTransactionPayloadV1T payload =
          new SxbWalletShortTransactionWalletShortTransactionPayloadV1T();
      payload.setExpectedGeneration(plan.baseGeneration);
      payload.setOperationId(plan.operationId);
      payload.setAttemptId(plan.attemptId);
      payload.setIdempotencyToken(plan.idempotencyToken);
      payload.setRequestFingerprint(plan.requestFingerprint);
      return payload;
    }

    private ResponseEnvelopeV1T invoke(
        String action,
        SxbWalletShortTransactionWalletShortTransactionPayloadV1T payload,
        String logicalKey) {
      SxbOp125WalletShortTransactionRequestV1T request =
          new SxbOp125WalletShortTransactionRequestV1T();
      request.setAction(action);
      request.setPayload(payload);
      return client.invokeWalletShortTransaction(request, logicalKey);
    }

    private static SxbOp125WalletShortTransactionResultV1T requireResult(
        ResponseEnvelopeV1T response, String label) {
      try {
        SxbOp125WalletShortTransactionResultV1T result =
            GeneratedLiveOperationBindingsV1.requireResultOp125(response);
        if (result == null) {
          throw protocolFailure(label + " result is missing");
        }
        return result;
      } catch (IllegalArgumentException failure) {
        throw protocolFailure(label + " result is malformed");
      }
    }

    private static void requirePhase(
        SxbOp125WalletShortTransactionResultV1T body, String expected, String label) {
      if (!expected.equals(walletRequiredText(body.getPhase(), label + " phase"))
          || (("PLAN".equals(expected)) != (body.getPlan() != null))
          || (("RESULT".equals(expected)) != (body.getResult() != null))
          || (("COMPENSATION".equals(expected)) != (body.getCompensation() != null))
          || (!"STATUS".equals(expected)
              && body.getStatuses() != null
              && body.getStatuses().length != 0)) {
        throw protocolFailure(label + " phase payload is inconsistent");
      }
    }

    private static PlanV1 parsePlan(
        SxbWalletShortTransactionWalletShortTransactionPlanViewV1T value,
        String requestId,
        String accountId,
        WalletShortTransactionModeV1 mode,
        Money requestedAmount,
        Money observedWalletBalance,
        LiveRuntimeDomainAdapterV1.ObservationV1 before) {
      if (value == null) {
        throw protocolFailure("wallet plan is missing");
      }
      String baseGeneration =
          walletRequiredText(value.getBaseGeneration(), "wallet plan baseGeneration");
      long baseSequence = walletNonNegative(value.getBaseSequence(), "wallet plan baseSequence");
      long baseDayId = walletNonNegative(value.getBaseDayId(), "wallet plan baseDayId");
      long baseTick = walletNonNegative(value.getBaseTick(), "wallet plan baseTick");
      long baseLedgerTick =
          walletNonNegative(value.getBaseLedgerTick(), "wallet plan baseLedgerTick");
      String baseStateHash =
          walletRequiredText(value.getBaseStateHash(), "wallet plan baseStateHash");
      if (!baseGeneration.equals(before.generation().value())
          || baseSequence != before.sequence()
          || baseDayId != before.dayId()
          || baseTick != before.tick()
          || baseLedgerTick != before.ledgerTick()
          || !baseStateHash.equals(before.stateHash())) {
        throw protocolFailure("wallet plan does not close with the request observation");
      }
      if (!requestId.equals(walletRequiredText(value.getRequestId(), "wallet plan requestId"))
          || !accountId.equals(walletRequiredText(value.getAccountId(), "wallet plan accountId"))
          || mode != parseMode(walletRequiredText(value.getMode(), "wallet plan mode"))) {
        throw protocolFailure("wallet plan request identity differs");
      }
      Money planRequested =
          Money.ofMinorUnits(
              walletPositive(
                  value.getRequestedAmountMinorUnits(), "wallet plan requestedAmountMinorUnits"));
      Money planned =
          Money.ofMinorUnits(
              walletPositive(
                  value.getPlannedTransferMinorUnits(), "wallet plan plannedTransferMinorUnits"));
      Money delta = Money.ofMinorUnits(value.getWalletDeltaMinorUnits());
      Money observed =
          Money.ofMinorUnits(
              walletNonNegative(
                  value.getObservedWalletBalanceMinorUnits(),
                  "wallet plan observedWalletBalanceMinorUnits"));
      Money expectedAfter =
          Money.ofMinorUnits(
              walletNonNegative(
                  value.getExpectedWalletBalanceAfterMinorUnits(),
                  "wallet plan expectedWalletBalanceAfterMinorUnits"));
      long mandatory =
          walletNonNegative(
              value.getMandatoryObligationMinorUnits(),
              "wallet plan mandatoryObligationMinorUnits");
      long debtRepaid =
          walletNonNegative(value.getDebtRepaidMinorUnits(), "wallet plan debtRepaidMinorUnits");
      long marginLoanRepaid =
          walletNonNegative(
              value.getMarginLoanRepaidMinorUnits(), "wallet plan marginLoanRepaidMinorUnits");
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
          walletRequiredText(value.getOperationId(), "wallet plan operationId"),
          walletRequiredText(value.getAttemptId(), "wallet plan attemptId"),
          walletRequiredText(value.getIdempotencyToken(), "wallet plan idempotencyToken"),
          walletRequiredText(value.getRequestFingerprint(), "wallet plan requestFingerprint"));
    }

    private static WalletShortTransactionResultV1 parseResult(
        SxbWalletShortTransactionWalletShortTransactionResultViewV1T value) {
      if (value == null) {
        throw protocolFailure("wallet result is missing");
      }
      WalletSagaOutcome outcome =
          parseOutcome(walletRequiredText(value.getOutcome(), "wallet result outcome"));
      WalletShortTransactionModeV1 mode =
          parseMode(walletRequiredText(value.getMode(), "wallet result mode"));
      Money requested =
          Money.ofMinorUnits(
              walletPositive(
                  value.getRequestedAmountMinorUnits(), "wallet result requestedAmount"));
      Money planned =
          Money.ofMinorUnits(
              walletNonNegative(value.getPlannedTransferMinorUnits(), "wallet plannedTransfer"));
      Money delta = Money.ofMinorUnits(value.getWalletDeltaMinorUnits());
      long observed =
          walletNonNegative(
              value.getObservedWalletBalanceMinorUnits(), "wallet observedWalletBalance");
      long expectedAfter =
          walletNonNegative(
              value.getExpectedWalletBalanceAfterMinorUnits(), "wallet expectedWalletBalanceAfter");
      long ledgerApplied =
          walletNonNegative(value.getLedgerAppliedAmountMinorUnits(), "wallet ledgerAppliedAmount");
      walletNonNegative(value.getMandatoryObligationMinorUnits(), "wallet mandatoryObligation");
      long debtRepaid = walletNonNegative(value.getDebtRepaidMinorUnits(), "wallet debtRepaid");
      long marginLoanRepaid =
          walletNonNegative(value.getMarginLoanRepaidMinorUnits(), "wallet marginLoanRepaid");
      walletNonNegative(value.getCashFreeAfterMinorUnits(), "wallet cashFreeAfter");
      walletNonNegative(value.getDebtAfterMinorUnits(), "wallet debtAfter");
      walletNonNegative(value.getMarginLoanAfterMinorUnits(), "wallet marginLoanAfter");
      walletOptionalText(value.getOperationId(), "wallet result operationId");
      walletOptionalText(value.getAttemptId(), "wallet result attemptId");
      walletOptionalText(value.getIdempotencyToken(), "wallet result idempotencyToken");
      walletOptionalText(value.getRequestFingerprint(), "wallet result requestFingerprint");
      boolean replayed = value.getReplayed();
      boolean recoveryRequired = value.getRecoveryRequired();
      boolean compensationAllowed = value.getCompensationAllowed();
      boolean compensationApplied = value.getCompensationApplied();
      String diagnosticCode =
          walletOptionalText(value.getDiagnosticCode(), "wallet result diagnosticCode");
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
        SxbWalletShortTransactionWalletShortTransactionResultViewV1T value,
        String requestId,
        String accountId,
        WalletShortTransactionModeV1 mode,
        Money requestedAmount,
        Money observedWalletBalance) {
      if (!requestId.equals(walletRequiredText(value.getRequestId(), "wallet result requestId"))
          || !accountId.equals(walletRequiredText(value.getAccountId(), "wallet result accountId"))
          || mode != parseMode(walletRequiredText(value.getMode(), "wallet result mode"))
          || walletPositive(value.getRequestedAmountMinorUnits(), "wallet result requestedAmount")
              != requestedAmount.minorUnits()
          || walletNonNegative(
                  value.getObservedWalletBalanceMinorUnits(), "wallet result observedWalletBalance")
              != observedWalletBalance.minorUnits()) {
        throw protocolFailure("wallet result request identity differs from its command");
      }
    }

    private static void requireResultMatchesPlan(
        SxbWalletShortTransactionWalletShortTransactionResultViewV1T value,
        PlanV1 plan,
        boolean requireSuccessfulAllocation) {
      requireResultMatchesRequest(
          value,
          plan.requestId,
          plan.accountId,
          plan.mode,
          plan.requestedAmount,
          plan.observedWalletBalance);
      long planned =
          walletNonNegative(value.getPlannedTransferMinorUnits(), "wallet result plannedTransfer");
      long walletDelta = value.getWalletDeltaMinorUnits();
      long expectedAfter =
          walletNonNegative(
              value.getExpectedWalletBalanceAfterMinorUnits(),
              "wallet result expectedWalletBalanceAfter");
      if (planned != plan.plannedTransfer.minorUnits()
          || walletDelta != plan.walletDelta.minorUnits()
          || expectedAfter != plan.expectedWalletBalanceAfter.minorUnits()) {
        throw protocolFailure("wallet result plan fields differ from the frozen plan");
      }
      if (requireSuccessfulAllocation
          && (walletNonNegative(
                      value.getMandatoryObligationMinorUnits(), "wallet result mandatoryObligation")
                  != plan.mandatoryObligation.minorUnits()
              || walletNonNegative(value.getDebtRepaidMinorUnits(), "wallet result debtRepaid")
                  != plan.debtRepaid.minorUnits()
              || walletNonNegative(
                      value.getMarginLoanRepaidMinorUnits(), "wallet result marginLoanRepaid")
                  != plan.marginLoanRepaid.minorUnits())) {
        throw protocolFailure("wallet result allocation differs from the frozen plan");
      }
      if (!plan.operationId.equals(
              walletRequiredText(value.getOperationId(), "wallet result operationId"))
          || !plan.attemptId.equals(
              walletRequiredText(value.getAttemptId(), "wallet result attemptId"))
          || !plan.idempotencyToken.equals(
              walletRequiredText(value.getIdempotencyToken(), "wallet result idempotencyToken"))
          || !plan.requestFingerprint.equals(
              walletRequiredText(
                  value.getRequestFingerprint(), "wallet result requestFingerprint"))) {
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

    private static CompensationV1 parseCompensation(
        SxbWalletShortTransactionWalletShortTransactionCompensationDispatchViewV1T value) {
      if (value == null) {
        throw protocolFailure("wallet compensation is missing");
      }
      Money reverseDelta = Money.ofMinorUnits(value.getReverseWalletDeltaMinorUnits());
      if (reverseDelta.isZero()) {
        throw protocolFailure("wallet compensation delta must be non-zero");
      }
      return new CompensationV1(
          walletRequiredText(value.getAccountId(), "wallet compensation accountId"),
          reverseDelta,
          walletRequiredText(value.getOperationId(), "wallet compensation operationId"),
          walletRequiredText(value.getAttemptId(), "wallet compensation attemptId"),
          walletRequiredText(value.getIdempotencyToken(), "wallet compensation idempotencyToken"),
          walletRequiredText(
              value.getRequestFingerprint(), "wallet compensation requestFingerprint"),
          walletRequiredText(value.getCompensationId(), "wallet compensation compensationId"),
          walletRequiredText(
              value.getCompensationToken(), "wallet compensation compensationToken"));
    }

    private static WalletRecoveryStatusV1 parseStatus(
        SxbWalletShortTransactionWalletShortTransactionStatusViewV1T value) {
      if (value == null) {
        throw protocolFailure("wallet status item is missing");
      }
      WalletShortTransactionStatusKindV1 kind =
          parseStatusKind(walletRequiredText(value.getKind(), "wallet status kind"));
      Money requested =
          Money.ofMinorUnits(
              walletPositive(
                  value.getRequestedAmountMinorUnits(), "wallet status requestedAmount"));
      Money plannedTransfer =
          Money.ofMinorUnits(
              walletNonNegative(
                  value.getPlannedTransferMinorUnits(), "wallet status plannedTransfer"));
      boolean compensationAllowed = value.getCompensationAllowed();
      boolean compensationApplied = value.getCompensationApplied();
      if (kind == WalletShortTransactionStatusKindV1.HOST_EFFECT_PENDING
          && (compensationAllowed || compensationApplied)) {
        throw protocolFailure("pending wallet status carries compensation evidence");
      }
      if (compensationAllowed
          && (kind != WalletShortTransactionStatusKindV1.RECOVERY_REQUIRED
              || compensationApplied)) {
        throw protocolFailure("wallet status compensation evidence is not closed");
      }
      return new WalletRecoveryStatusV1(
          kind,
          walletRequiredText(value.getRequestId(), "wallet status requestId"),
          walletRequiredText(value.getAccountId(), "wallet status accountId"),
          parseMode(walletRequiredText(value.getMode(), "wallet status mode")),
          requested,
          plannedTransfer,
          walletRequiredText(value.getOperationId(), "wallet status operationId"),
          walletRequiredText(value.getAttemptId(), "wallet status attemptId"),
          walletRequiredText(value.getIdempotencyToken(), "wallet status idempotencyToken"),
          walletRequiredText(value.getRequestFingerprint(), "wallet status requestFingerprint"),
          walletRequiredText(value.getDiagnosticCode(), "wallet status diagnosticCode"),
          compensationAllowed,
          compensationApplied);
    }

    private static LiveRuntimeClientException unexpectedStatus(
        ResponseEnvelopeV1T response, String label) {
      return new LiveRuntimeClientException(
          LiveRuntimeDomainAdapterV1.ENVELOPE_DIAGNOSTIC,
          LiveStatus.name(response.getStatus()),
          label + " received unexpected status " + LiveStatus.name(response.getStatus()),
          null,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }

    private static LiveRuntimeClientException protocolFailure(String diagnostic) {
      return new LiveRuntimeClientException(
          LiveRuntimeDomainAdapterV1.ENVELOPE_DIAGNOSTIC,
          "",
          diagnostic,
          null,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }

    private static String walletRequiredText(String value, String label) {
      if (value == null || value.isEmpty()) {
        throw protocolFailure(label + " must be non-empty text");
      }
      return value;
    }

    private static String walletOptionalText(String value, String label) {
      if (value == null) {
        return null;
      }
      if (value.isEmpty()) {
        throw protocolFailure(label + " must be null or non-empty text");
      }
      return value;
    }

    private static long walletPositive(long value, String label) {
      if (value <= 0L) {
        throw protocolFailure(label + " must be positive");
      }
      return value;
    }

    private static long walletNonNegative(long value, String label) {
      if (value < 0L) {
        throw protocolFailure(label + " must be non-negative");
      }
      return value;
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
