/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：CoreSessionRuntime.java
 * 模块：org.sectorbourse.bootstrap.runtime
 * 主要类型：CoreSessionRuntime
 *
 * 职责：
 *   组合现金账本、持仓、订单、成交与已提交行情，在同一变更屏障下提供预览、提交、撤单和快照操作。
 *
 * 边界与不变量：
 *   所有写操作必须经过运行时锁与 staged commit；任何失败都不得发布半状态或创建第二状态源。
 *
 * 已知风险：
 *   提交与执行是相邻但不合并的屏障调用；两次调用之间若有新 tick 提交，执行可能返回过期 fence，调用方不得盲目重试。
 *
 * 最近修改：2026-12-20
 * SXB-FILE-HEADER:END
 */
/*
 * 文件职责：组装并运行纯 Java 核心交易会话，协调账户、订单、市场、成交、结算与恢复日志。
 * 关键契约：所有 owner 和 reader 共享同一变更屏障；聚合命令只在全部候选成功后发布。
 * 失败语义：提交、回滚或恢复证据不确定时 fail closed，不保留可见半状态。
 * 生命周期：builder 单次使用；多市场 lane 必须保持 generation、day 与 tick 同步。
 * 边界：不依赖 Starsector、UI、Save API 或隐藏全局状态。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitRuntimePortfolio;
import org.sectorbourse.application.company.CompanyNewsArchiveDerivationV1;
import org.sectorbourse.application.trading.CashTradingApplicationService;
import org.sectorbourse.contracts.account.CashAccountEvidenceStatusV1;
import org.sectorbourse.contracts.account.CashAccountReadModelPort;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.CommittedMarkPricePort;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleRegistryPort;
import org.sectorbourse.contracts.company.CompanyLifecycleRuntimePortFactoryV1;
import org.sectorbourse.contracts.company.CompanyLifecycleRuntimePortV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.CashMarketQuoteV1;
import org.sectorbourse.contracts.order.CashOrderLifecyclePort;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderQuantityRulesV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeAccountsPersistenceSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalEntryV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.NpcCompanyTerminationPortV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityExecutorV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityIntentV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityReceiptV1;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort;
import org.sectorbourse.contracts.settlement.TerminationEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanOutcomeV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRequestV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanResultV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationGlobalPositionEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuotePort;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuotePublisherPort;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordOutcomeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordResultV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRequestV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferencePricePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletLedgerPort;
import org.sectorbourse.modules.accounting.InMemoryCashAccountReadModel;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.modules.accounting.LedgerSnapshot;
import org.sectorbourse.modules.accounting.wallet.InMemoryLedgerWalletPort;
import org.sectorbourse.modules.company.RustBackedCompanyLifecycleServiceV1;
import org.sectorbourse.modules.execution.ExecutionProjectionPlanner;
import org.sectorbourse.modules.order.CashOrderLifecycleService;
import org.sectorbourse.modules.settlement.CashOrderTerminationGuardAdapter;
import org.sectorbourse.modules.settlement.NpcCompanyTerminationService;
import org.sectorbourse.modules.settlement.StagedCompanyLifecycleTerminationAdapter;

/**
 * 面向新鲜内存交易状态的 Java 8 核心会话运行时。
 *
 * <p>本类是现金交易聚合的显式组合根。一次构建只拥有一个变更屏障、一本账本、一个持仓 lot 存储、 一套订单生命周期、一个成交运行时、一个报价投影和一个交易应用服务；不得回退到其他账本、
 * 行情源或静态单例。调用方只能看到应用命令和不可变读端口，账本暂存、候选发布和订单状态修改 仍由运行时私有持有。
 *
 * <p>Builder 只能消费一次。运行时关闭只安装进程内生命周期栅栏，不提供 durable Save、进程崩溃原子性 或持久化恢复；{@link #close()}
 * 幂等，释放引用后仍依赖正常 GC 回收。
 */
public final class CoreSessionRuntime
    implements AutoCloseable,
        CashTradingKernelCommandPortV1,
        TradingRuntimeSessionV1,
        CommittedMarketQuoteReadPortV1,
        CommittedMarketViewReadPortV1 {
  /** 运行时的组合身份。 */
  private final SessionRuntimeIdentityV1 identity;

  /** 所有 owner 和读端口共享的唯一聚合变更屏障。 */
  private final MutationBarrierV1 mutationBarrier;

  /** 已提交流水 owner，用于读取 canonical snapshot 所需的账户身份证据。 */
  private final InMemoryLedgerService ledger;

  /** 已提交持仓 lot owner，用于读取 canonical snapshot 所需的持仓身份证据。 */
  private final InMemoryPositionLotStore positionLots;

  /** 集成成交 owner，负责当前已提交市场证据。 */
  private final InMemoryFillStagedCommitRuntimePortfolio fillCommits;

  /** 已提交现金订单 owner，用于直接捕获运行时状态。 */
  private final CashOrderLifecycleService orders;

  /** 已提交 NPC 公司生命周期 owner。 */
  private final CompanyLifecycleRuntimePortV1 companies;

  /** 暴露给调用方的只读公司生命周期注册表。 */
  private final CompanyLifecycleRegistryPort companyReads;

  /** NPC 终止流程使用的窄 staged 生命周期适配器。 */
  private final TerminationCompanyLifecyclePort terminationCompanies;

  /** 已提交 NPC 终止事件证据 owner。 */
  private final RuntimeTerminationEvidenceStore terminationEvidence;

  /** 运行时终止流动性报价 owner。 */
  private final RuntimeTerminationLiquidityQuoteStore terminationQuotes;

  /** 完整的 NPC 终止应用服务。 */
  private final NpcCompanyTerminationService terminationService;

  /** 已提交且不可替换的 impact 策略。 */
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;

  /** 已提交且不可替换的预占与费用策略。 */
  private final OrderReservationPolicyV1 reservationPolicy;

  /** 当前运行时绑定的活跃订单容量策略。 */
  private final OrderCapacityPolicyV1 orderCapacityPolicy;

  /** 用于恢复账户指纹的精确期初账本交易。 */
  private final List<LedgerTransaction> openingTransactions;

  /** 所有修改型运行时方法共同经过的应用边界。 */
  private final CashTradingApplicationService trading;

  /** 暴露给调用方的只读账户端口。 */
  private final CashAccountReadModelPort accountReads;

  /** 暴露给调用方的只读订单端口。 */
  private final SessionRuntimeOrderReadPortV1 orderReads;

  /** 暴露给调用方的已提交报价投影。 */
  private final SessionRuntimeQuotePortV1 quoteReads;

  /** 基于已提交市场历史计算的只读收盘价投影。 */
  private final CommittedClosingPriceHistoryPort closingPriceHistory;

  /** 由组合根延迟绑定的认证收盘源；未绑定时返回显式 PARTIAL。 */
  private final BindingClosingPriceHistoryPort bindingClosingPriceHistory;

  /** 基于当前已提交市场状态的只读 clean-mark 投影。 */
  private final CommittedMarkPricePort committedMarks;

  /** NPC 终止流程使用的只读剩余持仓证据。 */
  private final TerminationGlobalPositionEvidencePort terminationGlobalPositions;

  /** 可选的外部已验证次日开盘源。 */
  private final MarketDayOpenSourceV1 marketDayOpenSource;

  /** 只读风险投影使用的玩家股票风险阈值。 */
  private final StockRiskPolicyV1 riskPolicy;

  /** Rust 已提交风险投影端口；未绑定时必须在读取前 fail closed。 */
  private final SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation;

  /** 最近一次完整产业观察的停产恢复差分基线；持久化时写入 JOURNAL v4。 */
  private IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger;

  /** Rust 单源停产估值与差分重估端口；未绑定时在首次观察前 fail closed。 */
  private final IndustryDisruptionValuationPortV1 industryDisruptionValuation;

  /** 进程内生命周期栅栏；关闭后不能再次进入交易路径。 */
  private boolean closed;

  /** 按提交顺序记录的成功命令，用于确定性恢复。 */
  private List<SessionRuntimeRestoreJournalEntryV1> restoreJournalEntries =
      new ArrayList<SessionRuntimeRestoreJournalEntryV1>();

  /** 非空时锁定后续修改与恢复 journal 捕获，直到显式恢复。 */
  private String restoreLockEvidence;

  /**
   * Rust 已收到或可能已提交、但 Java audit 尚未确认发布的终止意图。
   *
   * <p>该映射只在当前进程内保存；存在时 restoreLockEvidence 同步锁定其他写操作和 StateStore 捕获，防止 Rust 已提交状态先进入存档而 Java
   * 审计尚未闭合。
   */
  private final Map<String, TerminationAuthorityIntentV1> pendingAuthorityTerminations =
      new TreeMap<String, TerminationAuthorityIntentV1>();

  /** 停产现金流暴露与差分重估的窄 Rust 权威端口。 */
  public interface IndustryDisruptionValuationPortV1 {
    /** 从显式设施证据构建停产投影。 */
    IndustryDisruptionProjectionV1 project(List<IndustryDisruptionFacilityEvidenceV1> evidence);

    /** 从真实行业观察构建停产投影。 */
    IndustryDisruptionProjectionV1 projectFromObservations(
        List<EconomyIndustryObservationV1> observations);

    /** 从与公司投影来源哈希闭合的分类结果构建停产投影。 */
    IndustryDisruptionProjectionV1 projectForCompany(
        EconomyCompanyProjectionV1 projection, EconomySectorClassificationBatchV1 classifications);

    /** 一次索引分类批次并为全部公司投影构建停产投影。 */
    Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
        EconomyCompanyProjectionBatchV1 projections,
        EconomySectorClassificationBatchV1 classifications);

    /** 计算相邻停产投影的期限、永久损伤与重启成本差分。 */
    IndustryDisruptionRevaluationV1 revalue(
        IndustryDisruptionProjectionV1 previous,
        IndustryDisruptionProjectionV1 current,
        long elapsedDays);

    /** 返回未绑定端口；任何方法调用都会显式失败。 */
    static IndustryDisruptionValuationPortV1 unbound() {
      return new IndustryDisruptionValuationPortV1() {
        @Override
        public IndustryDisruptionProjectionV1 project(
            List<IndustryDisruptionFacilityEvidenceV1> evidence) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public IndustryDisruptionProjectionV1 projectFromObservations(
            List<EconomyIndustryObservationV1> observations) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public IndustryDisruptionProjectionV1 projectForCompany(
            EconomyCompanyProjectionV1 projection,
            EconomySectorClassificationBatchV1 classifications) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
            EconomyCompanyProjectionBatchV1 projections,
            EconomySectorClassificationBatchV1 classifications) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }

        @Override
        public IndustryDisruptionRevaluationV1 revalue(
            IndustryDisruptionProjectionV1 previous,
            IndustryDisruptionProjectionV1 current,
            long elapsedDays) {
          throw new IllegalStateException("industry disruption valuation port is unbound");
        }
      };
    }
  }

  /** 在全部组件接受同一变更屏障后创建完整接线的运行时。 */
  private CoreSessionRuntime(
      SessionRuntimeIdentityV1 identity,
      MutationBarrierV1 mutationBarrier,
      InMemoryLedgerService ledger,
      InMemoryPositionLotStore positionLots,
      InMemoryLedgerStaging staging,
      InMemoryFillStagedCommitRuntimePortfolio fillCommits,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      List<LedgerTransaction> openingTransactions,
      InMemoryCashAccountReadModel accountModel,
      CashOrderLifecycleService orders,
      CompanyLifecycleRuntimePortV1 companies,
      RuntimeTerminationEvidenceStore terminationEvidence,
      TerminationStoreSnapshotV1 terminationStore,
      CashTradingApplicationService trading,
      SessionRuntimeQuotePortV1 quotes,
      MarketDayOpenSourceV1 marketDayOpenSource,
      StockRiskPolicyV1 riskPolicy,
      SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
      IndustryDisruptionValuationPortV1 industryDisruptionValuation,
      IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger) {
    this.identity = Objects.requireNonNull(identity, "identity");
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.positionLots = Objects.requireNonNull(positionLots, "positionLots");
    Objects.requireNonNull(staging, "staging");
    this.fillCommits = Objects.requireNonNull(fillCommits, "fillCommits");
    this.impactTransitionPolicy =
        Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
    this.reservationPolicy = Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    this.orderCapacityPolicy = Objects.requireNonNull(orderCapacityPolicy, "orderCapacityPolicy");
    Objects.requireNonNull(openingTransactions, "openingTransactions");
    List<LedgerTransaction> copiedOpeningTransactions =
        new ArrayList<LedgerTransaction>(openingTransactions.size());
    for (LedgerTransaction transaction : openingTransactions) {
      copiedOpeningTransactions.add(Objects.requireNonNull(transaction, "openingTransaction"));
    }
    this.openingTransactions = Collections.unmodifiableList(copiedOpeningTransactions);
    Objects.requireNonNull(accountModel, "accountModel");
    this.orders = Objects.requireNonNull(orders, "orders");
    this.companies = Objects.requireNonNull(companies, "companies");
    this.companyReads = companies;
    this.terminationCompanies = new StagedCompanyLifecycleTerminationAdapter(companies);
    this.terminationEvidence = Objects.requireNonNull(terminationEvidence, "terminationEvidence");
    Objects.requireNonNull(terminationStore, "terminationStore");
    this.terminationQuotes =
        RuntimeTerminationLiquidityQuoteStore.restoreSnapshot(
            mutationBarrier, terminationStore.quotes());
    this.trading = Objects.requireNonNull(trading, "trading");
    this.accountReads = new AccountReadPort(accountModel);
    this.orderReads = new OrderReadPort(orders);
    this.quoteReads = new QuoteReadPort(quotes);
    this.bindingClosingPriceHistory = new BindingClosingPriceHistoryPort(mutationBarrier);
    this.closingPriceHistory = bindingClosingPriceHistory;
    this.committedMarks =
        new RuntimeCommittedMarkPricePort(mutationBarrier, fillCommits::captureCurrentMarkets);
    this.terminationGlobalPositions =
        new RuntimeTerminationGlobalPositionEvidencePort(
            mutationBarrier, positionLots::captureSnapshot);
    this.terminationService =
        NpcCompanyTerminationService.restore(
            mutationBarrier,
            identity.generationId(),
            terminationCompanies,
            terminationEvidence,
            closingPriceHistory,
            committedMarks,
            positionLots,
            accountReads,
            terminationGlobalPositions,
            new CashOrderTerminationGuardAdapter(orders),
            staging,
            terminationQuotes,
            terminationStore);
    terminationEvidence.bindPriceRecordSource(terminationService::priceRecord);
    this.marketDayOpenSource = marketDayOpenSource;
    this.riskPolicy = Objects.requireNonNull(riskPolicy, "riskPolicy");
    this.stockRiskEvaluation = Objects.requireNonNull(stockRiskEvaluation, "stockRiskEvaluation");
    this.industryDisruptionValuation =
        Objects.requireNonNull(industryDisruptionValuation, "industryDisruptionValuation");
    this.industryDisruptionLedger =
        Objects.requireNonNull(industryDisruptionLedger, "industryDisruptionLedger");
  }

  /**
   * 启动一个一次性的运行时 builder。
   *
   * @return 新的一次性 builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * 返回逻辑运行时及其组件身份。
   *
   * @return 不可变的组合身份
   */
  public SessionRuntimeIdentityV1 identity() {
    return identity;
  }

  /**
   * 返回所有运行时组件共享的精确聚合变更屏障。
   *
   * @return 共享变更屏障
   */
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /**
   * 返回当前运行时冻结的订单预占与费用策略。
   *
   * <p>该值用于 Rust 权威迁移和诊断，不允许调用方在运行时创建后替换。
   *
   * @return 不可变预占策略
   */
  public OrderReservationPolicyV1 reservationPolicy() {
    return reservationPolicy;
  }

  /**
   * 返回当前运行时冻结的订单容量策略。
   *
   * @return 不可变容量策略
   */
  public OrderCapacityPolicyV1 orderCapacityPolicy() {
    return orderCapacityPolicy;
  }

  /**
   * 返回当前运行时只读风险策略。
   *
   * @return 不可变风险策略
   */
  public StockRiskPolicyV1 riskPolicy() {
    return riskPolicy;
  }

  /**
   * 返回只读的已提交现金账户端口。
   *
   * @return 受屏障保护的账户读端口
   */
  public CashAccountReadModelPort accountReads() {
    return accountReads;
  }

  /**
   * 基于运行时唯一账本返回窄钱包账本适配器。
   *
   * <p>适配器只能读取和提交指定账户的交易，不暴露账本对象，也不会创建第二余额源。
   *
   * @param accountId 绑定到适配器的稳定账户身份
   * @return 限定账户范围的钱包账本端口
   * @throws IllegalArgumentException 账户身份格式非法时抛出
   * @throws IllegalStateException 运行时已关闭时抛出
   */
  public WalletLedgerPort walletLedgerPort(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      String requiredAccountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
      return new InMemoryLedgerWalletPort(ledger, requiredAccountId);
    } finally {
      lease.close();
    }
  }

  /**
   * 返回只读的已提交订单端口。
   *
   * @return 受屏障保护的订单读端口
   */
  public SessionRuntimeOrderReadPortV1 orderReads() {
    return orderReads;
  }

  /**
   * 返回已提交报价投影。
   *
   * @return 受屏障保护的报价读端口
   */
  public SessionRuntimeQuotePortV1 quoteReads() {
    return quoteReads;
  }

  /**
   * 返回只读的已提交官方收盘价历史。
   *
   * @return 受屏障保护的收盘价历史端口
   */
  public CommittedClosingPriceHistoryPort closingPriceHistory() {
    return closingPriceHistory;
  }

  /**
   * 从组合根把认证收盘源绑定到当前核心 runtime。
   *
   * @param source Rust 权威收盘历史只读适配器
   */
  public void bindClosingPriceHistorySource(CommittedClosingPriceHistoryPort source) {
    bindingClosingPriceHistory.bind(source);
  }

  /**
   * 返回只读的已提交 clean-mark 投影。
   *
   * @return 受屏障保护的已提交标记端口
   */
  public CommittedMarkPricePort committedMarks() {
    return committedMarks;
  }

  /**
   * 返回 NPC 终止流程使用的只读剩余持仓证据。
   *
   * @return 受屏障保护的终止持仓证据端口
   */
  public TerminationGlobalPositionEvidencePort terminationGlobalPositions() {
    return terminationGlobalPositions;
  }

  /**
   * 返回已提交的只读 NPC 公司生命周期注册表。
   *
   * @return 受屏障保护的公司生命周期注册表
   */
  public CompanyLifecycleRuntimePortV1 companyLifecycle() {
    return companies;
  }

  /**
   * 将公司生命周期运行时端口绑定到实际已提交权威。
   *
   * @param authority 与当前会话同一代的权威端口
   */
  public void bindCompanyLifecycleAuthority(
      org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1 authority) {
    Objects.requireNonNull(authority, "authority");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      companies.bindAuthority(authority);
    } finally {
      lease.close();
    }
  }

  /**
   * 解析拥有指定确定性股票工具的已提交公司状态。
   *
   * @param instrumentId 股票工具身份
   * @return 已提交公司状态；工具不属于当前 NPC 公司时为空
   * @throws IllegalArgumentException 工具身份格式非法时抛出
   */
  public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
    String requiredInstrumentId =
        SessionRuntimeText.requireIdentifier(instrumentId, "instrumentId", 128);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      Optional<String> companyIdCandidate =
          org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1.companyIdCandidate(
              requiredInstrumentId);
      if (companyIdCandidate.isPresent()) {
        Optional<CompanyLifecycleStateV1> direct = companyReads.find(companyIdCandidate.get());
        if (direct.isPresent()
            && org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1.forCompany(
                    direct.get().identity())
                .equals(requiredInstrumentId)) {
          return direct;
        }
      }
      // 只有无法从工具身份反推唯一公司标识的兼容身份才回退到线性扫描。
      for (CompanyLifecycleStateV1 state : companyReads.all()) {
        if (org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1.forCompany(
                state.identity())
            .equals(requiredInstrumentId)) {
          return Optional.of(state);
        }
      }
      return Optional.empty();
    } finally {
      lease.close();
    }
  }

  @Override
  public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return Optional.of(CompanyNewsArchiveDerivationV1.derive(captureSealedStateSnapshot()));
  }

  @Override
  public List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return Collections.emptyList();
    } finally {
      lease.close();
    }
  }

  /**
   * 返回 NPC 终止流程使用的窄 staged 生命周期端口。
   *
   * @return 受屏障保护的终止生命周期端口
   */
  public TerminationCompanyLifecyclePort terminationCompanyLifecycle() {
    return terminationCompanies;
  }

  /**
   * 返回已提交终止事件证据端口。
   *
   * @return 受屏障保护的终止证据端口
   */
  public TerminationEvidencePort terminationEvidence() {
    return terminationEvidence;
  }

  /**
   * 返回完整的 NPC 终止应用服务。
   *
   * @return 终止应用服务
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "Callers receive the narrow application port; every mutation remains barrier-guarded.")
  public NpcCompanyTerminationPortV1 terminationService() {
    return terminationService;
  }

  /**
   * 返回只读终止流动性报价源。
   *
   * @return 受屏障保护的报价读端口
   */
  public TerminationLiquidityQuotePort terminationLiquidityQuotes() {
    return terminationQuotes;
  }

  /**
   * 返回窄终止流动性报价发布端口。
   *
   * @return 受屏障保护的报价发布端口
   */
  public TerminationLiquidityQuotePublisherPort terminationQuotePublisher() {
    return terminationQuotes;
  }

  /**
   * 连同当前报价证据捕获完整终止服务状态。
   *
   * @return 不可变终止存储快照
   * @throws IllegalStateException 运行时已关闭或处于恢复锁时抛出
   */
  public TerminationStoreSnapshotV1 captureTerminationSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException("runtime requires recovery before termination capture");
      }
      return terminationService.captureSnapshot(terminationQuotes.captureSnapshot());
    } finally {
      lease.close();
    }
  }

  /**
   * 提交一个不可变 NPC 终止事件。
   *
   * @param event 由已提交公司生命周期证据派生的事件
   * @return 已提交事件
   * @throws IllegalArgumentException 事件哈希或身份冲突时抛出
   * @throws IllegalStateException 运行时已关闭或处于恢复锁时抛出
   */
  public CompanyTerminationEventV1 commitTerminationEvent(CompanyTerminationEventV1 event) {
    Objects.requireNonNull(event, "event");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException("runtime requires recovery before termination events");
      }
      return terminationEvidence.commit(event);
    } finally {
      lease.close();
    }
  }

  /**
   * 根据已提交公司生命周期状态创建并提交终止事件。
   *
   * @param companyId canonical NPC 公司身份
   * @param instrumentId 已上市股票工具身份
   * @param idempotencyKey 调用方稳定幂等键
   * @param gameDay 非负终止游戏日
   * @param feePolicy 已提交终止费用策略
   * @return 不可变的已提交终止事件
   * @throws IllegalArgumentException 公司未处于待退市状态或状态非法时抛出
   * @throws IllegalStateException 运行时已关闭或处于恢复锁时抛出
   */
  public CompanyTerminationEventV1 recordNpcTermination(
      String companyId,
      String instrumentId,
      String idempotencyKey,
      long gameDay,
      TerminationFeePolicyV1 feePolicy) {
    Objects.requireNonNull(feePolicy, "feePolicy");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException("runtime requires recovery before termination events");
      }
      Optional<CompanyLifecycleStateV1> foundCompany = companies.find(companyId);
      if (!foundCompany.isPresent()) {
        throw new IllegalArgumentException("termination company is unavailable");
      }
      CompanyLifecycleStateV1 company = foundCompany.get();
      if (company.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING || company.listed()) {
        throw new IllegalArgumentException("company is not pending delisting settlement");
      }
      String eventId =
          SettlementHashV1.derivedId(
              "npc-termination-event", idempotencyKey + "|" + companyId + "|" + instrumentId);
      CompanyTerminationEventV1 unsigned =
          new CompanyTerminationEventV1(
              eventId,
              idempotencyKey,
              companyId,
              instrumentId,
              TerminationKindV1.STOCK_DELIST,
              gameDay,
              company.stateHash(),
              company.stateHash(),
              feePolicy.feePolicyHash(),
              feePolicy.fixedFee(),
              company.stateHash());
      return terminationEvidence.commit(
          new CompanyTerminationEventV1(
              eventId,
              idempotencyKey,
              companyId,
              instrumentId,
              TerminationKindV1.STOCK_DELIST,
              gameDay,
              company.stateHash(),
              company.stateHash(),
              feePolicy.feePolicyHash(),
              feePolicy.fixedFee(),
              SettlementHashV1.recomputeEventHash(unsigned)));
    } finally {
      lease.close();
    }
  }

  /**
   * 为一个玩家持仓执行完整的纯现金 NPC 终止流程。
   *
   * <p>运行时从同一份已提交生命周期和市场视图派生终止事件、参考价、执行计划、流动性报价和 结算命令。调用方幂等键约束每一步，重复 UI 操作必须返回原结算结果，不能重复修改现金或持仓。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已上市 NPC 股票身份
   * @param idempotencyKey 稳定的 UI 尝试身份
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结果
   * @throws IllegalArgumentException 身份格式非法时抛出
   * @throws IllegalStateException 运行时已关闭或处于恢复锁时抛出
   */
  public TerminationSettlementResultV1 settleNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    String requiredAccountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
    String requiredInstrumentId =
        SessionRuntimeText.requireIdentifier(instrumentId, "instrumentId", 128);
    String requiredIdempotencyKey =
        SessionRuntimeText.requireIdentifier(idempotencyKey, "idempotencyKey", 96);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return TerminationSettlementResultV1.recoveryRequired(restoreLockEvidence);
      }
      Optional<TerminationSettlementResultV1> existing =
          terminationService.settlementByIdempotencyKey(requiredIdempotencyKey);
      if (existing.isPresent()) {
        TerminationSettlementResultV1 prior = existing.get();
        if (prior.batch().isPresent()
            && prior.cashflow().isPresent()
            && prior.queue().isPresent()) {
          if (!requiredAccountId.equals(prior.cashflow().get().accountId())
              || !requiredInstrumentId.equals(prior.cashflow().get().instrumentId())) {
            return TerminationSettlementResultV1.conflict();
          }
          return TerminationSettlementResultV1.replayed(
              prior.batch().get(), prior.cashflow().get(), prior.queue().get());
        }
        return prior;
      }
      AuthorityPreparation preparation =
          prepareNpcTerminationAuthorityLocked(
              requiredAccountId, requiredInstrumentId, requiredIdempotencyKey);
      if (preparation.failure().isPresent()) {
        return preparation.failure().get();
      }
      return terminationService.settle(preparation.intent().get().command());
    } catch (ArithmeticException overflow) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.OVERFLOW);
    } finally {
      lease.close();
    }
  }

  /**
   * 在单一屏障工作流内完成 Rust 权威终止和宿主审计发布。
   *
   * <p>命令、参考价、费用、plan/record/quote 与 audit identity 全部在同一租约内冻结；Rust 提交与 termination store/company
   * lifecycle 发布之间没有可插入的队列推进。生产组合根必须使用本方法，不能拆成“先取 identity、再单独提交”的两个公开调用。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 尝试身份
   * @param authorityExecutor Rust 权威终止执行端口
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结果
   * @throws IllegalArgumentException 身份或执行端口非法时抛出
   * @throws IllegalStateException 运行时已关闭、恢复锁定或 Rust 执行失败时抛出
   */
  public TerminationSettlementResultV1 settleNpcTerminationWithAuthority(
      String accountId,
      String instrumentId,
      String idempotencyKey,
      TerminationAuthorityExecutorV1 authorityExecutor) {
    String requiredAccountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
    String requiredInstrumentId =
        SessionRuntimeText.requireIdentifier(instrumentId, "instrumentId", 128);
    String requiredIdempotencyKey =
        SessionRuntimeText.requireIdentifier(idempotencyKey, "idempotencyKey", 96);
    Objects.requireNonNull(authorityExecutor, "authorityExecutor");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null
          && !isAuthorityTerminationPendingLock(requiredIdempotencyKey)) {
        return TerminationSettlementResultV1.recoveryRequired(restoreLockEvidence);
      }

      Optional<TerminationSettlementResultV1> existing =
          terminationService.settlementByIdempotencyKey(requiredIdempotencyKey);
      Optional<TerminationSettlementCommandV1> storedCommand =
          terminationService.settlementCommand(requiredIdempotencyKey);
      if (existing.isPresent()) {
        if (!storedCommand.isPresent()) {
          return TerminationSettlementResultV1.recoveryRequired(
              "authority-audit=result-without-command");
        }
        Optional<TerminationAuthorityReceiptV1> authorityReceipt =
            authorityExecutor.findReceipt(requiredAccountId, requiredIdempotencyKey);
        if (!authorityReceipt.isPresent()) {
          return TerminationSettlementResultV1.recoveryRequired(
              "authority-audit=rust-receipt-missing");
        }
        TerminationSettlementResultV1 result =
            terminationService.settleFromAuthorityReceipt(
                storedCommand.get(), authorityReceipt.get());
        if (isSuccessfulSettlement(result)) {
          clearAuthorityTerminationPendingLocked(requiredIdempotencyKey);
        }
        return result;
      }
      Optional<TerminationAuthorityIntentV1> pending =
          Optional.ofNullable(pendingAuthorityTerminations.get(requiredIdempotencyKey));
      if (pending.isPresent()) {
        TerminationAuthorityIntentV1 intent = pending.get();
        if (!intent.command().accountId().equals(requiredAccountId)
            || !intent.command().instrumentId().equals(requiredInstrumentId)) {
          return TerminationSettlementResultV1.conflict();
        }
        Optional<TerminationAuthorityReceiptV1> persistedReceipt =
            authorityExecutor.findReceipt(requiredAccountId, requiredIdempotencyKey);
        if (persistedReceipt.isPresent()) {
          TerminationSettlementResultV1 result =
              terminationService.settleFromAuthorityReceipt(
                  intent.command(), persistedReceipt.get());
          if (isSuccessfulSettlement(result)) {
            clearAuthorityTerminationPendingLocked(requiredIdempotencyKey);
          }
          return result;
        }
        if (!authorityIntentMatchesCurrentClockLocked(intent)) {
          pendingAuthorityTerminations.remove(requiredIdempotencyKey);
          clearAuthorityTerminationPendingLocked(requiredIdempotencyKey);
        } else {
          return executeAndPublishAuthorityTerminationLocked(
              requiredIdempotencyKey, intent, authorityExecutor);
        }
      }
      if (storedCommand.isPresent()) {
        return TerminationSettlementResultV1.recoveryRequired(
            "authority-audit=command-without-result");
      }

      AuthorityPreparation preparation =
          prepareNpcTerminationAuthorityLocked(
              requiredAccountId, requiredInstrumentId, requiredIdempotencyKey);
      if (preparation.failure().isPresent()) {
        return preparation.failure().get();
      }
      TerminationAuthorityIntentV1 intent = preparation.intent().get();
      pendingAuthorityTerminations.put(requiredIdempotencyKey, intent);
      restoreLockEvidence = authorityTerminationPendingEvidence(requiredIdempotencyKey);
      return executeAndPublishAuthorityTerminationLocked(
          requiredIdempotencyKey, intent, authorityExecutor);
    } catch (ArithmeticException overflow) {
      return TerminationSettlementResultV1.rejected(TerminationSettlementReasonCodeV1.OVERFLOW);
    } finally {
      lease.close();
    }
  }

  /** 执行 Rust 终止并尽力发布 Java audit，失败时保留可恢复意图与写锁。 */
  private TerminationSettlementResultV1 executeAndPublishAuthorityTerminationLocked(
      String idempotencyKey,
      TerminationAuthorityIntentV1 intent,
      TerminationAuthorityExecutorV1 authorityExecutor) {
    TerminationAuthorityReceiptV1 receipt;
    try {
      receipt = authorityExecutor.settle(intent);
    } catch (RuntimeException failure) {
      return TerminationSettlementResultV1.recoveryRequired(
          "authority-executor-unresolved:" + safeFailure(failure));
    }
    TerminationSettlementResultV1 result;
    try {
      result = terminationService.settleFromAuthorityReceipt(intent.command(), receipt);
    } catch (RuntimeException failure) {
      result =
          TerminationSettlementResultV1.recoveryRequired(
              "authority-audit-unhandled:" + safeFailure(failure));
    }
    if (isSuccessfulSettlement(result)) {
      clearAuthorityTerminationPendingLocked(idempotencyKey);
    }
    return result;
  }

  /** 判断冻结的 authority 命令是否仍对应当前 market clock。 */
  private boolean authorityIntentMatchesCurrentClockLocked(TerminationAuthorityIntentV1 intent) {
    Optional<CommittedMarketClockV1> clock = committedMarks.clock();
    return clock.isPresent()
        && intent.command().settlementGameDay() == clock.get().dayId()
        && intent.command().stateGeneration() == clock.get().tick();
  }

  private static boolean isSuccessfulSettlement(TerminationSettlementResultV1 result) {
    return result.status() == TerminationSettlementStatusV1.APPLIED
        || result.status() == TerminationSettlementStatusV1.REPLAYED;
  }

  private static String authorityTerminationPendingEvidence(String idempotencyKey) {
    return "authority-audit-pending:" + idempotencyKey;
  }

  private boolean isAuthorityTerminationPendingLock(String idempotencyKey) {
    return authorityTerminationPendingEvidence(idempotencyKey).equals(restoreLockEvidence)
        && pendingAuthorityTerminations.containsKey(idempotencyKey);
  }

  private void clearAuthorityTerminationPendingLocked(String idempotencyKey) {
    pendingAuthorityTerminations.remove(idempotencyKey);
    String evidence = authorityTerminationPendingEvidence(idempotencyKey);
    if (evidence.equals(restoreLockEvidence)) {
      restoreLockEvidence = null;
    }
  }

  /**
   * 在当前共享租约内创建 authority 终止意图。
   *
   * <p>该 helper 允许追加事件、价格记录、计划和报价，但不会提交账户账本或 Rust 结算。 返回的 intent 同时冻结 command 和由
   * plan/record/quote/queue 派生的 audit identity。
   */
  private AuthorityPreparation prepareNpcTerminationAuthorityLocked(
      String requiredAccountId, String requiredInstrumentId, String requiredIdempotencyKey) {
    Optional<CompanyLifecycleStateV1> foundCompany = companyForInstrument(requiredInstrumentId);
    if (!foundCompany.isPresent()) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.rejected(
              TerminationSettlementReasonCodeV1.COMPANY_UNAVAILABLE));
    }
    CompanyLifecycleStateV1 company = foundCompany.get();
    if (company.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING || company.listed()) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.rejected(
              TerminationSettlementReasonCodeV1.ILLEGAL_LIFECYCLE));
    }
    Optional<CommittedMarketClockV1> foundClock = committedMarks.clock();
    if (!foundClock.isPresent()) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.rejected(
              TerminationSettlementReasonCodeV1.STALE_MARKET_CLOCK));
    }
    CommittedMarketClockV1 clock = foundClock.get();
    long tick = clock.tick();
    long gameDay = clock.dayId();
    TerminationFeePolicyV1 feePolicy = defaultTerminationFeePolicy();
    CompanyTerminationEventV1 event =
        recordNpcTermination(
            company.identity().companyId(),
            requiredInstrumentId,
            requiredIdempotencyKey + "-event-" + gameDay + "-" + tick,
            gameDay,
            feePolicy);
    TerminationReferencePricePolicyV1 pricePolicy =
        TerminationReferencePricePolicyV1.stockDefaultV1(
            "sxb-stock-termination-v1", 1, Price.ofRaw(1L));
    TerminationPriceRecordResultV1 priceResult =
        terminationService.evaluatePrice(
            new TerminationPriceRequestV1(
                event.eventId(), requiredInstrumentId, gameDay, gameDay, tick, tick),
            pricePolicy);
    if (!priceResult.record().isPresent()) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.rejected(
              TerminationSettlementReasonCodeV1.PRICE_RECORD_MISMATCH));
    }
    TerminationPriceRecordV1 record = priceResult.record().get();
    if (priceResult.outcome() == TerminationPriceRecordOutcomeV1.DEFERRED
        || record.status() == TerminationPriceStatusV1.DEFERRED) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.deferred(TerminationSettlementReasonCodeV1.NO_LIQUIDITY));
    }
    if (record.status() != TerminationPriceStatusV1.CERTIFIED
        || !record.certifiedMedian().isPresent()) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.rejected(
              TerminationSettlementReasonCodeV1.PRICE_RECORD_MISMATCH));
    }
    String budgetPolicyHash = SettlementHashV1.derivedId("sxb-termination-budget-v1", "v1");
    TerminationExecutionPlanResultV1 planResult =
        terminationService.issuePlan(
            new TerminationExecutionPlanRequestV1(
                event.eventId(),
                record.recordId(),
                1,
                feePolicy,
                "sxb-termination-budget-v1",
                1,
                budgetPolicyHash,
                tick,
                tick));
    if ((planResult.outcome() != TerminationExecutionPlanOutcomeV1.CREATED
            && planResult.outcome() != TerminationExecutionPlanOutcomeV1.EXISTING)
        || !planResult.plan().isPresent()) {
      return AuthorityPreparation.failure(
          TerminationSettlementResultV1.rejected(
              TerminationSettlementReasonCodeV1.PLAN_UNAVAILABLE));
    }
    TerminationExecutionPlanV1 plan = planResult.plan().get();
    TerminationLiquidityQuoteV1 quote =
        terminationQuotes.publish(
            requiredAccountId,
            plan,
            record,
            event,
            clock,
            tick,
            Money.ofMinorUnits(Long.MAX_VALUE),
            Money.ofMinorUnits(Long.MAX_VALUE),
            plan.settlementQueuePolicyVersion(),
            plan.settlementBudgetPolicyHash(),
            1,
            SettlementHashV1.derivedId("sxb-termination-liquidity-v1", "v1"),
            Math.addExact(tick, 100L),
            gameDay);
    TerminationSettlementCommandV1 command =
        new TerminationSettlementCommandV1(
            requiredIdempotencyKey,
            requiredAccountId,
            company.identity().companyId(),
            requiredInstrumentId,
            plan.planId(),
            quote.quoteId(),
            quote.quoteHash(),
            company.stateHash(),
            clock.marketEvidenceHash(),
            identity.generationId(),
            gameDay,
            tick);
    String auditBatchIdentityHash = terminationService.terminationBatchIdentityHash(command);
    return AuthorityPreparation.success(
        new TerminationAuthorityIntentV1(
            command,
            auditBatchIdentityHash,
            record.certifiedMedian().get(),
            plan.settlementFeeRate(),
            plan.fixedFee(),
            plan.explicitTerminationHaircut()));
  }

  /**
   * 从当前已提交终止领域重算 authority batch identity。
   *
   * <p>组合根只转发只读校验；身份公式和 plan/record/quote 闭包仍由终止服务独占。
   *
   * @param command 已构造但尚未提交的终止命令
   * @return 小写 SHA-256 audit identity
   */
  public String terminationBatchIdentityHash(TerminationSettlementCommandV1 command) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return terminationService.terminationBatchIdentityHash(command);
    } finally {
      lease.close();
    }
  }

  /**
   * 将一个规范化 NPC 公司观测批次应用到已提交生命周期状态。
   *
   * <p>该命令只能通过完整 direct state snapshot 持久化。仅依赖交易命令 journal 的运行时恢复 无法重建公司观测，因此公司状态非空时必须 fail closed。
   *
   * @param batch 规范化公司观测批次
   * @param policy 带版本的公司生命周期策略
   * @return 已应用、重放、冲突或拒绝的生命周期结果
   */
  public CompanyLifecycleMutationResultV1 observeCompanyLifecycle(
      CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy) {
    Objects.requireNonNull(batch, "batch");
    Objects.requireNonNull(policy, "policy");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return CompanyLifecycleMutationResultV1.rejected(
            org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      return companies.observe(batch, policy);
    } finally {
      lease.close();
    }
  }

  /**
   * 记录一次完整经济分类中的产业停产观察并计算与已提交基线的差分。
   *
   * <p>只有调用方确认完整扫描后才能调用；设施缺失不会伪造恢复，基线随下一次保存进入 {@code JOURNAL v4}。
   *
   * @param classifications 同一游戏日的完整分类批次
   * @param gameDay 非负游戏日
   * @return 与上次基线之间的停产差分
   */
  public IndustryDisruptionRevaluationV1 observeIndustryDisruptions(
      EconomySectorClassificationBatchV1 classifications, long gameDay) {
    Objects.requireNonNull(classifications, "classifications");
    List<EconomyIndustryObservationV1> observations =
        new ArrayList<EconomyIndustryObservationV1>(classifications.results().size());
    for (EconomySectorClassificationV1 result : classifications.results()) {
      observations.add(Objects.requireNonNull(result, "classificationResult").observation());
    }
    return observeIndustryDisruptions(observations, gameDay);
  }

  /**
   * 记录一次完整设施证据集合并计算与已提交基线的差分。
   *
   * @param observations 同一次完整扫描的产业观察
   * @param gameDay 非负游戏日
   * @return 停产恢复差分；重复同日证据为稳定零差分
   */
  public IndustryDisruptionRevaluationV1 observeIndustryDisruptions(
      List<EconomyIndustryObservationV1> observations, long gameDay) {
    Objects.requireNonNull(observations, "observations");
    List<IndustryDisruptionFacilityEvidenceV1> evidence =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(observations.size());
    for (EconomyIndustryObservationV1 observation : observations) {
      evidence.add(
          IndustryDisruptionFacilityEvidenceV1.from(
              Objects.requireNonNull(observation, "observation")));
    }
    return observeIndustryDisruptionEvidence(evidence, gameDay);
  }

  /**
   * 记录一次完整且显式的设施停产证据并计算与已提交基线的差分。
   *
   * <p>该入口供生产观察器和未来结构化永久损伤/重启成本来源共用，保持同一基线、幂等和差分规则。
   *
   * @param evidence 同一完整扫描的设施证据
   * @param gameDay 非负游戏日
   * @return 停产恢复差分
   */
  public IndustryDisruptionRevaluationV1 observeIndustryDisruptionEvidence(
      List<IndustryDisruptionFacilityEvidenceV1> evidence, long gameDay) {
    Objects.requireNonNull(evidence, "evidence");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    IndustryDisruptionLedgerSnapshotV1 candidate =
        new IndustryDisruptionLedgerSnapshotV1(gameDay, evidence);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException("runtime requires recovery before disruption observation");
      }
      if (!industryDisruptionLedger.isEmpty() && gameDay < industryDisruptionLedger.lastGameDay()) {
        throw new IllegalArgumentException("industry disruption gameDay regressed");
      }
      IndustryDisruptionProjectionV1 current =
          industryDisruptionValuation.project(candidate.facilities());
      IndustryDisruptionProjectionV1 previous =
          industryDisruptionLedger.isEmpty()
              ? industryDisruptionValuation.project(Collections.emptyList())
              : industryDisruptionValuation.project(industryDisruptionLedger.facilities());
      long elapsedDays =
          industryDisruptionLedger.isEmpty()
              ? 0L
              : gameDay - industryDisruptionLedger.lastGameDay();
      IndustryDisruptionRevaluationV1 delta =
          industryDisruptionValuation.revalue(previous, current, elapsedDays);
      if (industryDisruptionLedger.isEmpty()
          || gameDay != industryDisruptionLedger.lastGameDay()
          || !candidate.observationHash().equals(industryDisruptionLedger.observationHash())) {
        industryDisruptionLedger = candidate;
      }
      return delta;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return industryDisruptionLedger.isEmpty()
          ? Optional.<IndustryDisruptionLedgerSnapshotV1>empty()
          : Optional.of(industryDisruptionLedger);
    } finally {
      lease.close();
    }
  }

  /**
   * 通过产品应用边界预检一个现金订单。
   *
   * @param command 客户端订单意图
   * @return 可用或拒绝的预检结果
   */
  @Override
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return new OrderPreviewV1(false, null, OrderReasonCode.RECOVERY_REQUIRED);
      }
      if (command != null && !quantityMatchesBoardLotLocked(command)) {
        return new OrderPreviewV1(false, null, OrderReasonCode.INVALID_COMMAND);
      }
      return trading.preview(command);
    } finally {
      lease.close();
    }
  }

  /**
   * 通过产品应用边界提交一个现金订单。
   *
   * @param command 客户端订单意图
   * @return 接受、重放或拒绝结果
   */
  @Override
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return restoreLockedResult();
      }
      if (command != null && !quantityMatchesBoardLotLocked(command)) {
        return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
      }
      long previousOrderVersion = 0L;
      OrderResultV1 result = trading.submit(command);
      recordMutationResult(
          result,
          command == null ? null : SessionRuntimeRestoreJournalEntryV1.submission(command),
          previousOrderVersion);
      return result;
    } finally {
      lease.close();
    }
  }

  /**
   * 通过产品应用边界撤销或过期一个现金订单。
   *
   * @param command 乐观终止命令
   * @return 已撤销、已过期、重放或拒绝结果
   */
  @Override
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return restoreLockedResult();
      }
      long previousOrderVersion =
          command == null ? 0L : currentOrderVersion(command.accountId(), command.orderId());
      OrderResultV1 result = trading.cancel(command);
      recordMutationResult(
          result,
          command == null ? null : SessionRuntimeRestoreJournalEntryV1.cancellation(command),
          previousOrderVersion);
      return result;
    } finally {
      lease.close();
    }
  }

  /**
   * 通过产品应用边界处理一个现金订单 tick。
   *
   * @param command 确定性 tick 与成交身份 fence
   * @return 更新、撤销、重放或拒绝结果
   */
  public OrderResultV1 processTick(CashTradingTickCommandV1 command) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return restoreLockedResult();
      }
      long previousOrderVersion =
          command == null ? 0L : currentOrderVersion(command.accountId(), command.orderId());
      OrderResultV1 result = trading.processTick(command);
      recordMutationResult(
          result,
          command == null ? null : SessionRuntimeRestoreJournalEntryV1.processing(command),
          previousOrderVersion);
      return result;
    } finally {
      lease.close();
    }
  }

  /**
   * 使用当前已提交市场 tick 执行一个既有订单。
   *
   * <p>该便捷命令从已提交运行时状态派生预算 fence、哈希、账本版本和确定性交易身份；订单、 成交、账本、持仓和预占规则仍全部委托给正常应用服务与 staged-commit 边界。
   *
   * @param accountId 订单所属账户
   * @param orderId 既有订单身份
   * @param executionId 本次执行尝试的稳定调用方身份
   * @return 更新、撤销、重放或拒绝结果
   * @throws IllegalArgumentException 身份格式非法时抛出
   * @throws IllegalStateException 运行时已关闭或处于恢复锁时抛出
   */
  public OrderResultV1 executeCurrentTick(String accountId, String orderId, String executionId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      // 同一个已提交运行时视图派生全部执行 fence，UI 调用方不能自行编造预算、哈希、版本或交易身份。
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return restoreLockedResult();
      }

      // 先校验调用方身份，再读取状态或构造修改命令；格式错误属于编程错误，订单不存在则返回类型化结果。
      String requiredAccountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
      String requiredOrderId = SessionRuntimeText.requireIdentifier(orderId, "orderId", 128);
      String requiredExecutionId =
          SessionRuntimeText.requireIdentifier(executionId, "executionId", 96);
      Optional<OrderReadViewV1> optionalOrder = orderReads.read(requiredAccountId, requiredOrderId);
      if (!optionalOrder.isPresent()) {
        return OrderResultV1.rejected(OrderReasonCode.ORDER_NOT_FOUND);
      }
      Optional<FillStagedCommitRecordV1> existingExecution =
          fillCommits.findRecordByFillId("fill-" + requiredExecutionId);
      if (existingExecution.isPresent()) {
        FillStagedCommitRecordV1 record = existingExecution.get();
        if (!requiredAccountId.equals(record.accountId())
            || !requiredOrderId.equals(record.intent().intentId())) {
          return OrderResultV1.rejected(OrderReasonCode.IDEMPOTENCY_CONFLICT);
        }
        Optional<OrderReadViewV1> replayedOrder =
            orderReads.read(requiredAccountId, requiredOrderId);
        return replayedOrder.isPresent()
            ? new OrderResultV1(
                OrderCommandStatusV1.REPLAYED, replayedOrder.get(), OrderReasonCode.FILL_REPLAYED)
            : OrderResultV1.recoveryRequired(
                OrderReasonCode.ORDER_NOT_FOUND, "fill=committed-order-missing");
      }
      if (optionalOrder.get().order().status().isTerminal()) {
        return OrderResultV1.rejected(OrderReasonCode.TERMINAL_ORDER);
      }
      String orderInstrumentId = optionalOrder.get().order().instrumentId();
      if (!alignMarketToExecutionTickLocked(orderInstrumentId)) {
        if (optionalOrder.get().order().timeInForce() == TimeInForce.DAY
            && isAtCommittedDayEndLocked(orderInstrumentId)) {
          return expireDayOrderAtCommittedEndLocked(
              requiredAccountId,
              optionalOrder.get().order(),
              requiredExecutionId,
              orderInstrumentId);
        }
        return OrderResultV1.rejected(OrderReasonCode.LIQUIDITY_STALL);
      }
      FillStagedCommitMarketStateV1 market =
          fillCommits
              .currentMarketState(orderInstrumentId)
              .orElseThrow(
                  () -> new IllegalStateException("committed market state is unavailable"));
      validateMarketState(market);
      long tick = market.snapshot().tick();
      if (tick < 0L || tick >= market.dayState().ticksPerDay()) {
        return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
      }

      // 市场日状态、账户账本版本和已提交哈希在运行时屏障内冻结；正常 tick 处理器发布成交前会重新验证。
      int tickIndex = (int) tick;
      long tickBudget = market.dayState().tickBudget().get(tickIndex).units();
      long tickConsumed = market.dayState().tickConsumed().get(tickIndex).units();
      long dayBudget = market.dayState().dailyPlayerBudget().units();
      long dayConsumed = market.dayState().dailyPlayerConsumed().units();
      CashAccountSnapshotV1 account = accountReads.snapshot(requiredAccountId);

      // final-tick fence 由市场时钟派生而非 UI 提供，确保 DAY 订单与调度 tick 使用相同收盘语义。
      // 三个关联身份让相同 executionId 的重试解析到原幂等交易与成交，避免产生第二次经济效果。
      CashTradingTickCommandV1 command =
          new CashTradingTickCommandV1(
              requiredAccountId,
              requiredOrderId,
              optionalOrder.get().order().version(),
              identity.generationId(),
              account.ledgerVersion().value(),
              market.dayState().dayId(),
              tick,
              tick + 1L == market.dayState().ticksPerDay()
                  ? ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY
                  : ExecutionDayTickFenceV1.WITHIN_DAY,
              Quantity.ofUnits(tickBudget - tickConsumed),
              Quantity.ofUnits(dayBudget - dayConsumed),
              market.snapshot().lotSizeUnits(),
              market.snapshot().participantLiquidityInputHash(),
              market.snapshot().marketBaseSnapshotHash(),
              "tx-" + requiredExecutionId,
              "tx-idem-" + requiredExecutionId,
              "fill-" + requiredExecutionId);
      OrderResultV1 result = trading.processTick(command);
      recordMutationResult(
          result,
          SessionRuntimeRestoreJournalEntryV1.processing(command),
          optionalOrder.get().order().version());
      return result;
    } finally {
      lease.close();
    }
  }

  /**
   * 返回当前已提交市场状态。
   *
   * @return 可选当前状态
   * @throws IllegalStateException 运行时已关闭时抛出
   */
  public Optional<FillStagedCommitMarketStateV1> currentMarketState() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return fillCommits.currentMarketState();
    } finally {
      lease.close();
    }
  }

  /**
   * 按工具身份返回一个已提交市场状态。
   *
   * @param instrumentId 稳定市场工具身份
   * @return 可选匹配市场状态
   * @throws IllegalStateException 运行时已关闭时抛出
   */
  public Optional<FillStagedCommitMarketStateV1> currentMarketState(String instrumentId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return fillCommits.currentMarketState(instrumentId);
    } finally {
      lease.close();
    }
  }

  /**
   * 按确定性字典序返回已配置市场工具。
   *
   * @return 不可变工具身份列表
   * @throws IllegalStateException 运行时已关闭时抛出
   */
  public List<String> marketInstrumentIds() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return fillCommits.instrumentIds();
    } finally {
      lease.close();
    }
  }

  /**
   * 在一次屏障租约内捕获全部已提交市场 lane。
   *
   * <p>该读模型只服务报价同步和代际、游戏日与 tick fence，不构造账户、订单、成交历史、风险或保存快照。 返回对象不可变，并保证主 lane 与全部工具共享同一代际、游戏日和
   * tick。
   *
   * @return 高频报价同步使用的最小已提交市场快照
   * @throws IllegalStateException 运行时已关闭、主 lane 缺失或已提交市场状态非法时抛出
   */
  public CommittedMarketQuoteSnapshotV1 readCommittedMarketQuotes() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return captureCommittedMarketQuotesLocked();
    } finally {
      lease.close();
    }
  }

  /**
   * 在一次屏障租约内读取终端市场区域所需的当前报价和有界 clean-mark 历史。
   *
   * @param maximumCleanMarks 每个市场最多返回的 clean-mark 点数
   * @return 轻量不可变市场视图
   */
  @Override
  public CommittedMarketViewSnapshotV1 readCommittedMarketView(int maximumCleanMarks) {
    if (maximumCleanMarks < 1
        || maximumCleanMarks > CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_CLEAN_MARKS) {
      throw new IllegalArgumentException(
          "maximumCleanMarks must be between 1 and "
              + CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_CLEAN_MARKS);
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      CommittedMarketQuoteSnapshotV1 quotes = captureCommittedMarketQuotesLocked();
      Map<String, Price> previousCleanMarks = new TreeMap<String, Price>();
      Map<String, List<Price>> recentCleanMarks = new TreeMap<String, List<Price>>();
      for (String instrumentId : quotes.markets().keySet()) {
        List<CommittedPriceSampleV1> history =
            fillCommits.captureDisplayHistory(instrumentId, Math.addExact(maximumCleanMarks, 1));
        if (history.size() > 1) {
          previousCleanMarks.put(instrumentId, history.get(history.size() - 2).price());
        }
        int from = Math.max(0, history.size() - maximumCleanMarks);
        List<Price> marks = new ArrayList<Price>(history.size() - from);
        for (int index = from; index < history.size(); index++) {
          marks.add(history.get(index).price());
        }
        recentCleanMarks.put(instrumentId, marks);
      }
      return new CommittedMarketViewSnapshotV1(quotes, previousCleanMarks, recentCleanMarks);
    } finally {
      lease.close();
    }
  }

  private CommittedMarketQuoteSnapshotV1 captureCommittedMarketQuotesLocked() {
    Map<String, FillStagedCommitMarketStateV1> markets = captureMarketStatesLocked();
    FillStagedCommitMarketStateV1 primary = markets.get(fillCommits.primaryInstrumentId());
    if (primary == null) {
      throw new IllegalStateException("committed primary market is unavailable");
    }
    return new CommittedMarketQuoteSnapshotV1(identity, primary, markets);
  }

  /**
   * 按标的读取最近有界价格样本，不构造全市场图表历史或完整成交快照。
   *
   * @param instrumentId 稳定市场工具身份
   * @param maximumSamples 最多返回的样本数
   * @return 按时间升序的不可变价格样本
   */
  @Override
  public List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      String requiredInstrumentId =
          SessionRuntimeText.requireIdentifier(instrumentId, "instrumentId", 128);
      if (maximumSamples < 1
          || maximumSamples > CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES) {
        throw new IllegalArgumentException(
            "maximumSamples must be between 1 and "
                + CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES);
      }
      return fillCommits.captureDisplayHistory(requiredInstrumentId, maximumSamples);
    } finally {
      lease.close();
    }
  }

  /**
   * 请求并应用一个外部已验证的下一交易日开盘 bundle。
   *
   * <p>来源必须返回 {@code currentDay + 1} 的精确当前 lane 集合。运行时原子校验并发布每个 lane， 不自行生成跨日价格。
   *
   * @return 已应用开盘 bundle；未配置来源时为空
   * @throws IllegalStateException 运行时已关闭或来源失败时抛出
   * @throws IllegalArgumentException 返回 bundle 与当前运行时不匹配时抛出
   */
  public Optional<MarketDayOpenBundleV1> openNextTradingDay() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null || marketDayOpenSource == null) {
        return Optional.empty();
      }
      long currentDayId = requireCommittedDayEndLocked();
      MarketDayOpenBundleV1 bundle =
          Objects.requireNonNull(
              marketDayOpenSource.openNextDay(currentDayId, captureMarketStatesLocked()),
              "marketDayOpenBundle");
      if (!fillCommits.instrumentIds().equals(bundle.instrumentIds())
          || bundle.dayId() != Math.addExact(currentDayId, 1L)) {
        throw new IllegalArgumentException(
            "day-open bundle does not match the committed market day or lane set");
      }
      fillCommits.applyNextDayOpen(bundle);
      for (FillStagedCommitMarketStateV1 state : bundle.markets().values()) {
        validateMarketState(state);
      }
      restoreJournalEntries.add(
          SessionRuntimeRestoreJournalEntryV1.marketDayOpen(bundle.dayId(), bundle.bundleHash()));
      return Optional.of(bundle);
    } finally {
      lease.close();
    }
  }

  /**
   * 在最后已提交可执行 tick 关闭当前市场日。
   *
   * <p>该转换只推进每日游标和状态版本，不创建或修改价格、成交、impact 或账户状态。恢复交易前， 次日开盘源仍必须提供完整且已验证的 bundle。
   *
   * @return 本次调用是否把运行时推进到已收盘日
   * @throws IllegalStateException 运行时已关闭或 lane 未处于最后 tick 时抛出
   */
  public boolean closeTradingDay() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        return false;
      }
      FillStagedCommitMarketStateV1 current =
          fillCommits
              .currentMarketState()
              .orElseThrow(
                  () -> new IllegalStateException("committed market state is unavailable"));
      if (current.dayState().tickCursor() == current.dayState().ticksPerDay()) {
        return false;
      }
      Optional<Map<String, FillStagedCommitMarketStateV1>> closed =
          fillCommits.closeAllSnapshotsToDayEnd();
      if (!closed.isPresent()) {
        return false;
      }
      long closedDay = current.snapshot().dayId();
      for (FillStagedCommitMarketStateV1 state : closed.get().values()) {
        validateMarketState(state);
        if (state.snapshot().dayId() != closedDay
            || state.dayState().tickCursor() != state.dayState().ticksPerDay()) {
          throw new IllegalStateException("day-close state does not match the current day");
        }
      }
      restoreJournalEntries.add(SessionRuntimeRestoreJournalEntryV1.marketDayClose(closedDay));
      return true;
    } finally {
      lease.close();
    }
  }

  /**
   * 将已关闭成交的市场快照推进到下一个可执行 tick。
   *
   * <p>快照已表示当前日游标时该操作幂等；它不修改成交记录、账户状态或订单状态，日终返回 {@code false}。
   *
   * @return 操作后是否存在可执行当前 tick
   * @throws IllegalStateException 运行时已关闭时抛出
   */
  public boolean advanceToNextExecutionTick() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (fillCommits.instrumentIds().size() != 1) {
        if (restoreLockEvidence != null) {
          return false;
        }
        FillStagedCommitMarketStateV1 before =
            fillCommits
                .currentMarketState()
                .orElseThrow(
                    () -> new IllegalStateException("committed market state is unavailable"));
        Optional<Map<String, FillStagedCommitMarketStateV1>> advanced =
            fillCommits.advanceAllSnapshotsToNextTick();
        if (!advanced.isPresent()) {
          return false;
        }
        long targetTick = advanced.get().values().iterator().next().snapshot().tick();
        if (targetTick > before.snapshot().tick()) {
          restoreJournalEntries.add(
              SessionRuntimeRestoreJournalEntryV1.allMarketsAdvance(targetTick));
        }
        return true;
      }
      FillStagedCommitMarketStateV1 market =
          fillCommits
              .currentMarketState()
              .orElseThrow(
                  () -> new IllegalStateException("committed market state is unavailable"));
      return restoreLockEvidence == null
          && advanceMarketClockTickLocked(market.snapshot().instrumentId());
    } finally {
      lease.close();
    }
  }

  /**
   * 按稳定成交身份查找一个已提交成交记录。
   *
   * @param fillId 稳定成交身份
   * @return 可选已提交记录
   * @throws IllegalStateException 运行时已关闭时抛出
   */
  public Optional<FillStagedCommitRecordV1> findFillRecordByFillId(String fillId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      return fillCommits.findRecordByFillId(fillId);
    } finally {
      lease.close();
    }
  }

  /**
   * 读取一个一致的账户、lot 与已提交市场身份。
   *
   * @param accountId 稳定账户身份
   * @return 不可变快照身份
   * @throws IllegalStateException 运行时已关闭或已提交状态不一致时抛出
   */
  public SessionRuntimeSnapshotIdentityV1 snapshotIdentity(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      String requiredAccountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
      LedgerSnapshot ledgerSnapshot = ledger.snapshot(requiredAccountId);
      long lotVersion = positionLots.committedVersion(requiredAccountId);
      String lotHash = positionLots.committedPayloadHash(requiredAccountId);
      FillStagedCommitMarketStateV1 market =
          fillCommits
              .currentMarketState()
              .orElseThrow(
                  () -> new IllegalStateException("committed market state is unavailable"));
      validateMarketState(market);
      return new SessionRuntimeSnapshotIdentityV1(
          identity.runtimeId(),
          identity.generationId(),
          requiredAccountId,
          ledgerSnapshot.transactionCount(),
          ledgerSnapshot.ledgerHash(),
          lotVersion,
          lotHash,
          market.snapshot().instrumentId(),
          market.snapshot().tick(),
          market.snapshot().dayId(),
          market.snapshot().stateVersion(),
          market.snapshot().snapshotHash(),
          market.dayState().liquidityDayStateHash(),
          market.impactState().impactStateHash(),
          market.executablePrice().raw(),
          market.instrumentStatus(),
          market.availability());
    } finally {
      lease.close();
    }
  }

  /**
   * 为指定账户捕获一个一致的只读视图。
   *
   * <p>完整的账户、持仓、活动订单和市场读取都在共享变更屏障内完成。返回对象不可变，不能提交 或撤销订单。
   *
   * @param accountId 稳定账户身份
   * @return 一致的已提交读快照
   * @throws IllegalStateException 运行时已关闭或已提交市场状态非法时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1 readSnapshot(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      String requiredAccountId = SessionRuntimeText.requireIdentifier(accountId, "accountId", 64);
      CashAccountSnapshotV1 account = accountReads.snapshot(requiredAccountId);
      List<PositionLotV1> positions = accountReads.positions(requiredAccountId);
      List<OrderReadViewV1> activeOrders = orderReads.activeOrders(requiredAccountId);
      Map<String, FillStagedCommitMarketStateV1> markets =
          new TreeMap<String, FillStagedCommitMarketStateV1>();
      for (String instrumentId : fillCommits.instrumentIds()) {
        FillStagedCommitMarketStateV1 market =
            fillCommits
                .currentMarketState(instrumentId)
                .orElseThrow(
                    () -> new IllegalStateException("committed market state is unavailable"));
        validateMarketState(market);
        markets.put(instrumentId, market);
      }
      List<FillStagedCommitRecordV1> accountFills =
          fillCommits.captureRecordsForAccount(
              requiredAccountId, CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES);
      Map<String, Price> previousCleanMarks = new TreeMap<String, Price>();
      Map<String, List<Price>> recentCleanMarks = new TreeMap<String, List<Price>>();
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples = Collections.emptyMap();
      for (String instrumentId : fillCommits.instrumentIds()) {
        List<CommittedPriceSampleV1> history =
            fillCommits.captureDisplayHistory(
                instrumentId, CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_CLEAN_MARKS + 1);
        if (history.size() > 1) {
          previousCleanMarks.put(instrumentId, history.get(history.size() - 2).price());
        }
        List<Price> marks = new ArrayList<Price>();
        int from =
            Math.max(0, history.size() - CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_CLEAN_MARKS);
        for (int index = from; index < history.size(); index++) {
          marks.add(history.get(index).price());
        }
        recentCleanMarks.put(instrumentId, Collections.unmodifiableList(marks));
      }
      StockRiskResultV1 riskResult =
          SessionRuntimeRiskProjectionV1.evaluate(
              stockRiskEvaluation, account, positions, markets, riskPolicy);
      CashAccountSnapshotV1 visibleAccount = marginBoundedAccount(account, riskResult);
      return new CoreSessionRuntimeReadSnapshotV1(
          identity,
          visibleAccount,
          positions,
          activeOrders,
          accountFills,
          fillCommits.primaryInstrumentId(),
          markets,
          previousCleanMarks,
          riskResult,
          recentCleanMarks,
          recentPriceSamples);
    } finally {
      lease.close();
    }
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

  /**
   * 捕获只包含 ACCOUNTS 持久化输入的活动状态。
   *
   * <p>钱包 checkpoint 不需要成交父历史、公司生命周期和终止状态。该读取仍与账户写入共享同一变更屏障，但避免复制完整 fill
   * portfolio；调用方只能把结果用于同一活动代际的 ACCOUNTS/JOURNAL 保存。
   *
   * @return 轻量账户持久化快照
   * @throws IllegalStateException 运行时已关闭、要求恢复或 owner 仍有预备候选时抛出
   */
  public RuntimeAccountsPersistenceSnapshotV1 captureAccountsPersistenceSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException(
            "core session runtime requires recovery: " + restoreLockEvidence);
      }
      List<String> componentIds = new ArrayList<String>();
      for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
        componentIds.add(identity.componentId(component));
      }
      return new RuntimeAccountsPersistenceSnapshotV1(
          identity.runtimeId(),
          identity.generationId(),
          componentIds,
          identity.compositionHash(),
          reservationPolicy,
          positionLots.captureSnapshot(),
          orders.captureSnapshot(),
          ledger.captureSnapshot());
    } finally {
      lease.close();
    }
  }

  /**
   * 捕获当前已提交运行时的确定性恢复证据。
   *
   * @return 包含成功命令和终态账户哈希的不可变恢复 journal
   * @throws IllegalStateException 运行时已关闭或已提交状态不一致时抛出
   */
  public SessionRuntimeRestoreJournalV1 captureRestoreJournal() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException(
            "core session runtime requires recovery: " + restoreLockEvidence);
      }
      if (!companies.captureSnapshot().states().isEmpty()) {
        throw new IllegalStateException(
            "company lifecycle state requires a direct state snapshot, not command replay");
      }
      List<SessionRuntimeRestoreJournalEntryV1> entries =
          new ArrayList<SessionRuntimeRestoreJournalEntryV1>(restoreJournalEntries);
      Map<String, String> identityHashes = new TreeMap<String, String>();
      for (String accountId : knownAccountIds(entries)) {
        identityHashes.put(accountId, snapshotIdentity(accountId).identityHash());
      }
      return new SessionRuntimeRestoreJournalV1(
          identity.runtimeId(),
          identity.generationId(),
          identity.compositionHash(),
          entries,
          identityHashes);
    } finally {
      lease.close();
    }
  }

  /**
   * 在同一个聚合屏障下捕获所有已提交 owner。
   *
   * <p>返回快照是 direct state 候选而非命令 journal；只有在没有恢复锁或可见预备发布时才能捕获。
   *
   * @return 完整的不可变跨 owner 快照
   * @throws IllegalStateException 运行时已关闭、正在恢复或 owner 存在 prepared candidate 时抛出
   */
  public CoreSessionRuntimeSnapshotV1 captureStateSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException(
            "core session runtime requires recovery: " + restoreLockEvidence);
      }
      List<String> componentIds = new ArrayList<String>();
      for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
        componentIds.add(identity.componentId(component));
      }
      RuntimeLedgerSnapshotV1 ledgerSnapshot = ledger.captureSnapshot();
      RuntimePositionSnapshotV1 positionSnapshot = positionLots.captureSnapshot();
      RuntimeCashOrderSnapshotV1 orderSnapshot = orders.captureSnapshot();
      RuntimeFillPortfolioSnapshotV1 fillSnapshot = fillCommits.captureSnapshot();
      return new CoreSessionRuntimeSnapshotV1(
          identity.runtimeId(),
          identity.generationId(),
          componentIds,
          identity.compositionHash(),
          impactTransitionPolicy,
          reservationPolicy,
          ledgerSnapshot,
          positionSnapshot,
          orderSnapshot,
          fillSnapshot,
          companies.captureSnapshot(),
          terminationEvidence.captureSnapshot(),
          terminationService.captureSnapshot(terminationQuotes.captureSnapshot()));
    } finally {
      lease.close();
    }
  }

  /**
   * 在同一个聚合屏障下捕获带旧前缀归档的 sealed 运行时快照。
   *
   * <p>本入口不丢弃已归档前缀；返回快照可在没有旧完整市场状态时按近期窗口恢复。普通 保存仍须经显式 sealed写路径，不能把本快照 当作完整历史快照回写。
   *
   * @return 完整的不可变 sealed 跨 owner 快照
   * @throws IllegalStateException 运行时已关闭、正在恢复或 owner 存在 prepared candidate 时抛出
   */
  public CoreSessionRuntimeSealedSnapshotV1 captureSealedStateSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence != null) {
        throw new IllegalStateException(
            "core session runtime requires recovery: " + restoreLockEvidence);
      }
      List<String> componentIds = new ArrayList<String>();
      for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
        componentIds.add(identity.componentId(component));
      }
      RuntimeAccountsPersistenceSnapshotV1 accounts =
          new RuntimeAccountsPersistenceSnapshotV1(
              identity.runtimeId(),
              identity.generationId(),
              componentIds,
              identity.compositionHash(),
              reservationPolicy,
              positionLots.captureSnapshot(),
              orders.captureSnapshot(),
              ledger.captureSnapshot());
      return new CoreSessionRuntimeSealedSnapshotV1(
          accounts,
          fillCommits.captureSealedSnapshot(),
          companies.captureSnapshot(),
          terminationEvidence.captureSnapshot(),
          terminationService.captureSnapshot(terminationQuotes.captureSnapshot()));
    } finally {
      lease.close();
    }
  }

  /**
   * 返回生命周期栅栏是否已关闭。
   *
   * @return 调用 {@link #close()} 后为 {@code true}
   */
  public boolean isClosed() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return closed;
    } finally {
      lease.close();
    }
  }

  /** 安装仅供聚焦测试使用的恢复锁，不触碰已提交 owner。 */
  void lockRestoreForTest(String evidence) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      requireOpenLocked();
      if (restoreLockEvidence == null) {
        restoreLockEvidence = Objects.requireNonNull(evidence, "evidence");
      }
    } finally {
      lease.close();
    }
  }

  /**
   * 关闭所有运行时入口；重复调用是安全的。
   *
   * <p>关闭不会尝试 durable persistence 或修改已提交业务状态，只阻止继续通过该运行时对象访问。
   */
  @Override
  public void close() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      closed = true;
    } finally {
      lease.close();
    }
  }

  /** 在持有聚合屏障时要求运行时仍开启。 */
  private void requireOpenLocked() {
    if (closed) {
      throw new IllegalStateException("core session runtime is closed");
    }
  }

  /** 在语义恢复期间应用一个成功修改命令或纯市场推进。 */
  private void replayEntry(SessionRuntimeRestoreJournalEntryV1 entry) {
    switch (entry.kind()) {
      case SUBMIT:
        requireCommittedReplayResult(trading.submit(entry.submissionCommand().get()));
        return;
      case CANCEL:
        requireCommittedReplayResult(trading.cancel(entry.cancellationCommand().get()));
        return;
      case PROCESS_TICK:
        requireCommittedReplayResult(trading.processTick(entry.processingCommand().get()));
        return;
      case ADVANCE_MARKET_TICK:
        replayMarketAdvance(entry);
        return;
      case CLOSE_MARKET_DAY:
        replayMarketDayClose(entry);
        return;
      case OPEN_MARKET_DAY:
        replayMarketDayOpen(entry);
        return;
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  /** 要求重放命令重新产生已提交修改。 */
  private static void requireCommittedReplayResult(OrderResultV1 result) {
    if (!isCommittedMutation(result.status())) {
      throw new IllegalArgumentException(
          "restore command did not commit: " + result.status().name());
    }
  }

  /** 精确重放一次纯市场 tick 转换，包括 lane 范围推进。 */
  private void replayMarketAdvance(SessionRuntimeRestoreJournalEntryV1 entry) {
    long targetTick = entry.marketAdvanceTick().getAsLong();
    if (entry.marketAdvanceAll()) {
      Optional<Map<String, FillStagedCommitMarketStateV1>> advanced =
          fillCommits.advanceAllSnapshotsToNextTick();
      if (!advanced.isPresent()) {
        throw new IllegalArgumentException("restore all-market tick did not advance");
      }
      for (FillStagedCommitMarketStateV1 state : advanced.get().values()) {
        if (state.snapshot().tick() != targetTick) {
          throw new IllegalArgumentException("restore all-market tick did not match journal");
        }
      }
      return;
    }
    Optional<FillStagedCommitMarketStateV1> advanced =
        entry.marketAdvanceInstrumentId().isPresent()
            ? fillCommits.advanceSnapshotToNextTick(entry.marketAdvanceInstrumentId().get())
            : fillCommits.advanceSnapshotToNextTick();
    if (!advanced.isPresent() || advanced.get().snapshot().tick() != targetTick) {
      throw new IllegalArgumentException("restore market tick did not match journal");
    }
  }

  /** 通过已配置开盘源重放一次完整日开盘转换。 */
  private void replayMarketDayOpen(SessionRuntimeRestoreJournalEntryV1 entry) {
    if (marketDayOpenSource == null) {
      throw new IllegalArgumentException("restore day-open source is unavailable");
    }
    long currentDayId = requireCommittedDayEndLocked();
    MarketDayOpenBundleV1 bundle =
        Objects.requireNonNull(
            marketDayOpenSource.openNextDay(currentDayId, captureMarketStatesLocked()),
            "marketDayOpenBundle");
    if (!fillCommits.instrumentIds().equals(bundle.instrumentIds())
        || bundle.dayId() != entry.marketDayId().getAsLong()
        || !bundle.bundleHash().equals(entry.marketDayOpenBundleHash().get())) {
      throw new IllegalArgumentException("restore day-open bundle does not match the journal");
    }
    fillCommits.applyNextDayOpen(bundle);
    for (FillStagedCommitMarketStateV1 state : bundle.markets().values()) {
      validateMarketState(state);
    }
  }

  /** 重放一次完整的同步日收盘转换。 */
  private void replayMarketDayClose(SessionRuntimeRestoreJournalEntryV1 entry) {
    Optional<Map<String, FillStagedCommitMarketStateV1>> closed =
        fillCommits.closeAllSnapshotsToDayEnd();
    if (!closed.isPresent()) {
      throw new IllegalArgumentException("restore day close did not advance");
    }
    for (FillStagedCommitMarketStateV1 state : closed.get().values()) {
      if (state.snapshot().dayId() != entry.marketDayId().getAsLong()
          || state.dayState().tickCursor() != state.dayState().ticksPerDay()) {
        throw new IllegalArgumentException("restore day close does not match the journal");
      }
    }
  }

  /** 根据一个已验证语义 journal 重建当前新鲜运行时。 */
  private void restoreFromJournal(SessionRuntimeRestoreJournalV1 journal) {
    Objects.requireNonNull(journal, "journal");
    if (!identity.runtimeId().equals(journal.runtimeId())
        || !identity.generationId().equals(journal.generationId())
        || !identity.compositionHash().equals(journal.compositionHash())) {
      throw new IllegalArgumentException("restore journal does not match runtime composition");
    }
    for (SessionRuntimeRestoreJournalEntryV1 entry : journal.entries()) {
      replayEntry(entry);
    }
    List<SessionRuntimeRestoreJournalEntryV1> restoredEntries =
        new ArrayList<SessionRuntimeRestoreJournalEntryV1>(journal.entries());
    for (Map.Entry<String, String> expected : journal.accountIdentityHashes().entrySet()) {
      String observed = snapshotIdentity(expected.getKey()).identityHash();
      if (!expected.getValue().equals(observed)) {
        throw new IllegalArgumentException(
            "restore terminal identity mismatch for account " + expected.getKey());
      }
    }
    restoreJournalEntries = new ArrayList<SessionRuntimeRestoreJournalEntryV1>(restoredEntries);
    SessionRuntimeRestoreJournalV1 reconstructed = captureRestoreJournal();
    if (!journal.equals(reconstructed)) {
      throw new IllegalArgumentException("restored journal evidence does not match");
    }
  }

  /** 锁定 recovery-required 健康状态，或追加一个已提交修改命令。 */
  private void recordMutationResult(
      OrderResultV1 result, SessionRuntimeRestoreJournalEntryV1 entry, long previousOrderVersion) {
    if (result.status() == OrderCommandStatusV1.RECOVERY_REQUIRED) {
      restoreLockEvidence = result.recoveryEvidence().orElse("runtime=recovery-required");
      return;
    }
    if (!isCommittedMutation(result.status()) || entry == null) {
      return;
    }
    if (!result.orderView().isPresent()
        || result.orderView().get().order().version() <= previousOrderVersion) {
      return;
    }
    restoreJournalEntries.add(entry);
  }

  /** 在候选修改前读取当前订单版本；订单不存在时返回零。 */
  private long currentOrderVersion(String accountId, String orderId) {
    Optional<OrderReadViewV1> current = orderReads.read(accountId, orderId);
    return current.isPresent() ? current.get().order().version() : 0L;
  }

  /** 不触碰 owner 地返回稳定 recovery-required 结果。 */
  private OrderResultV1 restoreLockedResult() {
    return OrderResultV1.recoveryRequired(OrderReasonCode.RECOVERY_REQUIRED, restoreLockEvidence);
  }

  /** 判断应用状态是否推进了已提交状态。 */
  private static boolean isCommittedMutation(OrderCommandStatusV1 status) {
    return status == OrderCommandStatusV1.ACCEPTED
        || status == OrderCommandStatusV1.UPDATED
        || status == OrderCommandStatusV1.CANCELLED
        || status == OrderCommandStatusV1.EXPIRED;
  }

  /** 返回可放入恢复证据的短失败摘要。 */
  private static String safeFailure(RuntimeException failure) {
    String message = failure.getMessage();
    if (message == null || message.trim().isEmpty()) {
      return failure.getClass().getSimpleName();
    }
    return message.length() > 180 ? message.substring(0, 180) : message;
  }

  private static TerminationFeePolicyV1 defaultTerminationFeePolicy() {
    return new TerminationFeePolicyV1(
        "sxb-termination-fee-v1",
        1,
        RatePpm.ofUnitInterval(0L),
        Money.zero(),
        RateBps.ofMinorUnits(0L));
  }

  /** 终止 authority 准备工作产生的类型化成功或失败。 */
  private static final class AuthorityPreparation {
    private final TerminationAuthorityIntentV1 intent;
    private final TerminationSettlementResultV1 failure;

    private AuthorityPreparation(
        TerminationAuthorityIntentV1 intent, TerminationSettlementResultV1 failure) {
      this.intent = intent;
      this.failure = failure;
    }

    private static AuthorityPreparation success(TerminationAuthorityIntentV1 intent) {
      return new AuthorityPreparation(Objects.requireNonNull(intent, "intent"), null);
    }

    private static AuthorityPreparation failure(TerminationSettlementResultV1 failure) {
      return new AuthorityPreparation(null, Objects.requireNonNull(failure, "failure"));
    }

    private Optional<TerminationAuthorityIntentV1> intent() {
      return Optional.ofNullable(intent);
    }

    private Optional<TerminationSettlementResultV1> failure() {
      return Optional.ofNullable(failure);
    }
  }

  /** 收集期初证据或已提交命令引用到的全部账户。 */
  private Set<String> knownAccountIds(List<SessionRuntimeRestoreJournalEntryV1> entries) {
    Set<String> accounts = new TreeSet<String>();
    accounts.addAll(ledger.captureSnapshot().transactionsByAccount().keySet());
    for (LedgerTransaction transaction : openingTransactions) {
      accounts.add(transaction.accountId());
    }
    for (SessionRuntimeRestoreJournalEntryV1 entry : entries) {
      switch (entry.kind()) {
        case SUBMIT:
          accounts.add(entry.submissionCommand().get().accountId());
          break;
        case CANCEL:
          accounts.add(entry.cancellationCommand().get().accountId());
          break;
        case PROCESS_TICK:
          accounts.add(entry.processingCommand().get().accountId());
          break;
        case ADVANCE_MARKET_TICK:
        case CLOSE_MARKET_DAY:
        case OPEN_MARKET_DAY:
          break;
        default:
          throw new AssertionError("unreachable journal entry kind");
      }
    }
    return accounts;
  }

  /** 按确定性工具顺序捕获全部当前 lane 状态。 */
  private Map<String, FillStagedCommitMarketStateV1> captureMarketStatesLocked() {
    Map<String, FillStagedCommitMarketStateV1> result =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (String instrumentId : fillCommits.instrumentIds()) {
      FillStagedCommitMarketStateV1 state =
          fillCommits
              .currentMarketState(instrumentId)
              .orElseThrow(
                  () -> new IllegalStateException("market lane is unavailable: " + instrumentId));
      result.put(instrumentId, state);
    }
    return result;
  }

  /** 校验整数股数量；买入使用整手，卖出允许部分减仓。 */
  private boolean quantityMatchesBoardLotLocked(OrderSubmissionCommandV1 command) {
    Optional<FillStagedCommitMarketStateV1> market =
        fillCommits.currentMarketState(command.instrumentId());
    if (!market.isPresent()) {
      return false;
    }
    long lotSize = market.get().snapshot().lotSizeUnits().units();
    long quantity = command.requestedQuantity().units();
    if (lotSize <= 0L || quantity <= 0L) {
      return false;
    }
    return OrderQuantityRulesV1.isValidQuantity(command.side(), quantity, lotSize);
  }

  /** 验证每个已提交市场对象及其跨对象关系。 */
  private static void validateMarketState(FillStagedCommitMarketStateV1 market) {
    requireHash(MarketObjectHashVerifier.verifyLiquiditySnapshot(market.snapshot()));
    requireHash(MarketObjectHashVerifier.verifyLiquidityDayState(market.dayState()));
    requireHash(MarketObjectHashVerifier.verifyImpactState(market.impactState()));
    if (!market.snapshot().instrumentId().equals(market.dayState().instrumentId())
        || !market.snapshot().instrumentId().equals(market.impactState().instrumentId())
        || market.snapshot().dayId() != market.dayState().dayId()
        || !market.snapshot().generationId().equals(market.dayState().generationId())
        || market.snapshot().tick() < 0L
        || market.snapshot().tick() >= market.dayState().ticksPerDay()
        || market.snapshot().tick() > market.dayState().tickCursor()
        || !market
            .snapshot()
            .tickBudget()
            .equals(market.dayState().tickBudget().get((int) market.snapshot().tick()))
        || !market.snapshot().dailyPlayerConsumed().equals(market.dayState().dailyPlayerConsumed())
        || !market.snapshot().impactStateHash().equals(market.impactState().impactStateHash())
        || market.snapshot().impactStateVersion() != market.impactState().stateVersion()
        || market.executablePrice().compareTo(market.snapshot().bid()) < 0
        || market.executablePrice().compareTo(market.snapshot().ask()) > 0) {
      throw new IllegalStateException("committed market state is inconsistent");
    }
  }

  /** 推进一个时钟 tick，或把快照对齐到成交推进后的日游标。 */
  private boolean advanceMarketClockTickLocked(String instrumentId) {
    FillStagedCommitMarketStateV1 before =
        fillCommits
            .currentMarketState(instrumentId)
            .orElseThrow(() -> new IllegalStateException("committed market state is unavailable"));
    Optional<FillStagedCommitMarketStateV1> advanced =
        fillCommits.advanceSnapshotToNextTick(instrumentId);
    if (!advanced.isPresent()) {
      return false;
    }
    if (advanced.get().snapshot().tick() != before.snapshot().tick()) {
      restoreJournalEntries.add(
          SessionRuntimeRestoreJournalEntryV1.marketAdvance(
              instrumentId, advanced.get().snapshot().tick()));
    }
    return true;
  }

  /** 推进纯市场状态，直到当前快照追平日游标。 */
  private boolean alignMarketToExecutionTickLocked(String instrumentId) {
    while (true) {
      FillStagedCommitMarketStateV1 market =
          fillCommits
              .currentMarketState(instrumentId)
              .orElseThrow(
                  () -> new IllegalStateException("committed market state is unavailable"));
      long tick = market.snapshot().tick();
      long cursor = market.dayState().tickCursor();
      if (tick >= cursor) {
        return tick < market.dayState().ticksPerDay();
      }
      if (cursor >= market.dayState().ticksPerDay()) {
        return false;
      }
      Optional<FillStagedCommitMarketStateV1> advanced =
          fillCommits.advanceSnapshotToNextTick(instrumentId);
      if (!advanced.isPresent() || advanced.get().snapshot().tick() <= tick) {
        return false;
      }
      restoreJournalEntries.add(
          SessionRuntimeRestoreJournalEntryV1.marketAdvance(
              instrumentId, advanced.get().snapshot().tick()));
    }
  }

  /** 返回已提交市场是否到达日终游标。 */
  private boolean isAtCommittedDayEndLocked(String instrumentId) {
    FillStagedCommitMarketStateV1 market =
        fillCommits
            .currentMarketState(instrumentId)
            .orElseThrow(() -> new IllegalStateException("committed market state is unavailable"));
    return market.dayState().tickCursor() == market.dayState().ticksPerDay();
  }

  /**
   * 要求全部已配置 lane 在完整日终状态下同步。
   *
   * @return 共同的已提交市场日
   */
  private long requireCommittedDayEndLocked() {
    List<String> instrumentIds = fillCommits.instrumentIds();
    if (instrumentIds.isEmpty()) {
      throw new IllegalStateException("committed market lane set is empty");
    }
    long commonDayId = -1L;
    String commonGeneration = null;
    int commonTicksPerDay = -1;
    for (String instrumentId : instrumentIds) {
      FillStagedCommitMarketStateV1 state =
          fillCommits
              .currentMarketState(instrumentId)
              .orElseThrow(
                  () -> new IllegalStateException("committed market state is unavailable"));
      String generationId = state.snapshot().generationId();
      int ticksPerDay = Math.toIntExact(state.dayState().ticksPerDay());
      if (ticksPerDay <= 0
          || state.dayState().tickCursor() != ticksPerDay
          || state.snapshot().tick() != ticksPerDay - 1L) {
        throw new IllegalStateException("market day has not reached a complete day end");
      }
      if (commonDayId < 0L) {
        commonDayId = state.snapshot().dayId();
        commonGeneration = generationId;
        commonTicksPerDay = ticksPerDay;
      } else if (commonDayId != state.snapshot().dayId()
          || !commonGeneration.equals(generationId)
          || commonTicksPerDay != ticksPerDay) {
        throw new IllegalStateException("market lanes are not synchronized at day end");
      }
    }
    if (!identity.generationId().value().equals(commonGeneration)) {
      throw new IllegalStateException("market generation differs from runtime identity");
    }
    return commonDayId;
  }

  /** 在最后可用市场 tick 后使一个 DAY 订单过期，不创建伪成交。 */
  private OrderResultV1 expireDayOrderAtCommittedEndLocked(
      String accountId, OrderV2 order, String executionId, String instrumentId) {
    FillStagedCommitMarketStateV1 market =
        fillCommits
            .currentMarketState(instrumentId)
            .orElseThrow(() -> new IllegalStateException("committed market state is unavailable"));
    OrderCancelCommandV1 command =
        new OrderCancelCommandV1(
            accountId,
            order.orderId(),
            order.version(),
            OrderStatus.EXPIRED,
            OrderReasonCode.DAY_EXPIRED,
            Math.max(0L, market.dayState().ticksPerDay() - 1L),
            identity.generationId(),
            "expire-" + executionId);
    OrderResultV1 result = trading.cancel(command);
    recordMutationResult(
        result, SessionRuntimeRestoreJournalEntryV1.cancellation(command), order.version());
    return result;
  }

  /** 要求一个市场对象通过哈希验证。 */
  private static void requireHash(
      MarketObjectHashVerifier.MarketObjectHashVerificationResultV1 verification) {
    if (verification.status() != OfflineMarketVerificationStatusV1.MATCH) {
      throw new IllegalStateException("committed market object hash mismatch");
    }
  }

  /** 受屏障保护的已提交账户读端口。 */
  private final class AccountReadPort implements CashAccountReadModelPort {
    /** 具体已提交账户读模型。 */
    private final InMemoryCashAccountReadModel delegate;

    /** 创建一个受屏障保护的账户端口。 */
    private AccountReadPort(InMemoryCashAccountReadModel delegate) {
      this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /** {@inheritDoc} */
    @Override
    public CashAccountSnapshotV1 snapshot(String accountId) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        requireOpenLocked();
        return delegate.snapshot(accountId);
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public List<PositionLotV1> positions(String accountId) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        requireOpenLocked();
        return delegate.positions(accountId);
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public CashAccountEvidenceStatusV1 verifyEvidence(CashAccountSnapshotV1 snapshot) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        requireOpenLocked();
        return delegate.verifyEvidence(snapshot);
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }
  }

  /** 受屏障保护的只读订单端口。 */
  private final class OrderReadPort implements SessionRuntimeOrderReadPortV1 {
    /** 内部订单端口持有精确的已提交读取实现。 */
    private final CashOrderLifecyclePort orders;

    /** 创建一个受屏障保护的订单端口。 */
    private OrderReadPort(CashOrderLifecyclePort orders) {
      this.orders = Objects.requireNonNull(orders, "orders");
    }

    /** {@inheritDoc} */
    @Override
    public Optional<OrderReadViewV1> read(String accountId, String orderId) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        requireOpenLocked();
        return orders.read(accountId, orderId);
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public List<OrderReadViewV1> activeOrders(String accountId) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        requireOpenLocked();
        return orders.activeOrders(accountId);
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }
  }

  /** 受屏障保护的已提交报价投影。 */
  private final class QuoteReadPort implements SessionRuntimeQuotePortV1 {
    /** 交易应用使用的精确已提交报价投影。 */
    private final SessionRuntimeQuotePortV1 delegate;

    /** 创建一个报价投影。 */
    private QuoteReadPort(SessionRuntimeQuotePortV1 delegate) {
      this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /** {@inheritDoc} */
    @Override
    public CashMarketQuoteV1 quote(String requestedInstrumentId, long tick) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        requireOpenLocked();
        return delegate.quote(requestedInstrumentId, tick);
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }
  }

  /** 用于构建单个核心会话运行时的显式一次性 builder。 */
  public static final class Builder {
    /** 调用方提供的运行时身份。 */
    private String runtimeId;

    /** 持久化代际 fence。 */
    private GenerationId generationId;

    /** 初始已提交市场状态。 */
    private FillStagedCommitMarketStateV1 initialMarketState;

    /** 新鲜多 lane 初始市场；旧单 lane 路径为 {@code null}。 */
    private Map<String, FillStagedCommitMarketStateV1> initialMarkets;

    /** 与 {@link #initialMarkets} 配套的玩家市场配置。 */
    private MarketRuntimeConfigurationV1 marketConfiguration;

    /** 已提交 impact-transition 策略。 */
    private FillImpactTransitionPolicyV1 impactTransitionPolicy;

    /** 可信现金预占与费用策略。 */
    private OrderReservationPolicyV1 reservationPolicy;

    /** 玩家活动订单容量策略。 */
    private OrderCapacityPolicyV1 orderCapacityPolicy;

    /** 通过真实账本重放的已提交期初交易。 */
    private List<LedgerTransaction> openingTransactions =
        Collections.<LedgerTransaction>emptyList();

    /** 可选语义恢复证据，在新鲜组合完成后应用。 */
    private SessionRuntimeRestoreJournalV1 restoreJournal;

    /** 可选的直接跨 owner 状态快照，用于替代命令重放。 */
    private CoreSessionRuntimeSnapshotV1 stateSnapshot;

    /** 可选的直接 sealed 跨 owner 状态快照，保留旧前缀归档。 */
    private CoreSessionRuntimeSealedSnapshotV1 sealedStateSnapshot;

    /** 仅供组合测试使用的包内故障注入缝。 */
    private FillStagedCommitFaultInjectorV1 fillFaultInjector;

    /** 可选的外部已验证次日开盘源。 */
    private MarketDayOpenSourceV1 marketDayOpenSource;

    /** 可选玩家股票风险策略；省略时使用默认值。 */
    private StockRiskPolicyV1 riskPolicy;

    /** Rust 已提交风险投影端口；省略时保持未绑定并在风险读取时 fail closed。 */
    private SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation =
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort();

    /** Rust 停产现金流暴露与重估端口；省略时保持未绑定并在观察前 fail closed。 */
    private IndustryDisruptionValuationPortV1 industryDisruptionValuation =
        IndustryDisruptionValuationPortV1.unbound();

    /** 新公司身份使用的当前公司目录；省略时保持旧身份兼容行为。 */
    private CompanyCatalogV1 companyCatalog = CompanyCatalogV1.empty();

    /** 可选公司生命周期运行时端口工厂；省略时使用只读缓存并等待权威绑定。 */
    private CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory;

    /** Rust 单源市场价格转移端口；省略时在首次 tick 推进前 fail closed。 */
    private FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition =
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound();

    /** Rust 账本排序与快照摘要端口；省略时在首次账本排序或快照前 fail closed。 */
    private LedgerSnapshot.PortV1 ledgerDigestPort = LedgerSnapshot.PortV1.unbound();

    /** Rust runtime 组合身份端口；省略时在身份派生时 fail closed。 */
    private CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity =
        CoreSessionRuntimeCompositionIdentityV1.PortV1.unbound();

    /** 从 JOURNAL v4 恢复的停产恢复差分基线。 */
    private IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger =
        IndustryDisruptionLedgerSnapshotV1.empty();

    /** builder 是否已经产出运行时。 */
    private boolean built;

    /** 创建一个空的一次性 builder。 */
    private Builder() {}

    /**
     * 设置调用方运行时身份。
     *
     * @param value 唯一的 visible-ASCII 运行时 id
     * @return 当前 builder
     */
    public synchronized Builder withRuntimeId(String value) {
      runtimeId = value;
      return this;
    }

    /**
     * 设置持久化代际 fence。
     *
     * @param value 十位代数
     * @return 当前 builder
     */
    public synchronized Builder withGenerationId(GenerationId value) {
      generationId = value;
      return this;
    }

    /**
     * 设置不可变的初始已提交市场状态。
     *
     * @param value 初始市场复合状态
     * @return 当前 builder
     */
    public synchronized Builder withInitialMarketState(FillStagedCommitMarketStateV1 value) {
      initialMarketState = value;
      return this;
    }

    /**
     * 设置一个新鲜且显式配置的多市场组合。
     *
     * <p>旧 {@link #withInitialMarketState(FillStagedCommitMarketStateV1)} 重载保留为单 lane 兼容路径。本方法复制
     * map，并在 builder 消费时校验配置、主工具、lane 数量、代际和同步时钟。
     *
     * @param values 按工具身份唯一索引的初始市场状态
     * @param configuration 玩家市场运行时配置
     * @return 当前 builder
     * @throws NullPointerException 参数或元素为 {@code null} 时抛出
     */
    public synchronized Builder withInitialMarkets(
        Map<String, FillStagedCommitMarketStateV1> values,
        MarketRuntimeConfigurationV1 configuration) {
      Objects.requireNonNull(values, "initialMarkets");
      TreeMap<String, FillStagedCommitMarketStateV1> copied =
          new TreeMap<String, FillStagedCommitMarketStateV1>();
      for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : values.entrySet()) {
        copied.put(
            Objects.requireNonNull(entry.getKey(), "instrumentId"),
            Objects.requireNonNull(entry.getValue(), "initialMarket"));
      }
      initialMarkets = Collections.unmodifiableMap(copied);
      marketConfiguration = Objects.requireNonNull(configuration, "marketConfiguration");
      return this;
    }

    /**
     * 设置可信 impact-transition 策略。
     *
     * @param value 已提交 impact 策略
     * @return 当前 builder
     */
    public synchronized Builder withImpactTransitionPolicy(FillImpactTransitionPolicyV1 value) {
      impactTransitionPolicy = value;
      return this;
    }

    /**
     * 设置可信现金预占与费用策略。
     *
     * @param value 可信预占策略
     * @return 当前 builder
     */
    public synchronized Builder withReservationPolicy(OrderReservationPolicyV1 value) {
      reservationPolicy = value;
      return this;
    }

    /**
     * 设置玩家活动订单容量策略。
     *
     * @param value 已验证的账户容量策略
     * @return 当前 builder
     */
    public synchronized Builder withOrderCapacityPolicy(OrderCapacityPolicyV1 value) {
      orderCapacityPolicy = Objects.requireNonNull(value, "orderCapacityPolicy");
      return this;
    }

    /**
     * 构造期间通过真实账本重放已提交期初交易。
     *
     * <p>列表会被防御性复制。任一交易被拒绝时，在运行时发布给调用方前中止构造。
     *
     * @param values 期初交易
     * @return 当前 builder
     */
    public synchronized Builder withOpeningTransactions(List<LedgerTransaction> values) {
      Objects.requireNonNull(values, "openingTransactions");
      List<LedgerTransaction> copied = new ArrayList<LedgerTransaction>(values.size());
      for (LedgerTransaction transaction : values) {
        copied.add(Objects.requireNonNull(transaction, "openingTransaction"));
      }
      openingTransactions = Collections.unmodifiableList(copied);
      return this;
    }

    /**
     * 设置一份在新鲜组合后重放的语义恢复 journal。
     *
     * @param value 来自同一运行时组合的不可变恢复证据
     * @return 当前 builder
     */
    public synchronized Builder withRestoreJournal(SessionRuntimeRestoreJournalV1 value) {
      restoreJournal = Objects.requireNonNull(value, "restoreJournal");
      return this;
    }

    /**
     * 设置一个完整 direct state 快照，用安装状态替代命令重放。
     *
     * @param value 不可变跨 owner 状态快照
     * @return 当前 builder
     */
    public synchronized Builder withStateSnapshot(CoreSessionRuntimeSnapshotV1 value) {
      stateSnapshot = Objects.requireNonNull(value, "stateSnapshot");
      return this;
    }

    /**
     * 设置一个完整 sealed 跨 owner 状态快照，用安装状态替代命令重放。
     *
     * @param value 带近期窗口和可选旧前缀归档的不可变快照
     * @return 当前 builder
     */
    public synchronized Builder withSealedStateSnapshot(CoreSessionRuntimeSealedSnapshotV1 value) {
      sealedStateSnapshot = Objects.requireNonNull(value, "sealedStateSnapshot");
      return this;
    }

    /** 为聚焦组合测试设置包内成交故障注入缝。 */
    synchronized Builder withFillFaultInjectorForTest(FillStagedCommitFaultInjectorV1 value) {
      fillFaultInjector = value;
      return this;
    }

    /**
     * 设置可选的外部已验证次日开盘源。
     *
     * @param value 完整次日开盘 bundle 来源
     * @return 当前 builder
     */
    public synchronized Builder withMarketDayOpenSource(MarketDayOpenSourceV1 value) {
      marketDayOpenSource = Objects.requireNonNull(value, "marketDayOpenSource");
      return this;
    }

    /**
     * 设置只读风险投影使用的玩家股票风险阈值。
     *
     * @param value 已验证股票风险策略
     * @return 当前 builder
     */
    public synchronized Builder withRiskPolicy(StockRiskPolicyV1 value) {
      riskPolicy = Objects.requireNonNull(value, "riskPolicy");
      return this;
    }

    /**
     * 设置已提交股票风险的 Rust 投影端口。
     *
     * @param value 只读风险投影实现
     * @return 当前 builder
     */
    public synchronized Builder withStockRiskEvaluationPort(
        SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 value) {
      stockRiskEvaluation = Objects.requireNonNull(value, "stockRiskEvaluation");
      return this;
    }

    /**
     * 注入 Rust 停产现金流暴露与差分重估端口。
     *
     * @param value 停产估值端口实现
     * @return 当前 builder
     */
    public synchronized Builder withIndustryDisruptionValuationPort(
        IndustryDisruptionValuationPortV1 value) {
      industryDisruptionValuation = Objects.requireNonNull(value, "industryDisruptionValuation");
      return this;
    }

    /**
     * 设置新公司身份使用的当前公司目录。
     *
     * @param value 已验证的公司目录
     * @return 当前 builder
     */
    public synchronized Builder withCompanyCatalog(CompanyCatalogV1 value) {
      companyCatalog = Objects.requireNonNull(value, "companyCatalog");
      return this;
    }

    /**
     * 注入公司生命周期运行时端口。
     *
     * @param value 只读缓存或返回已提交结果的端口
     * @return 当前 builder
     */
    public synchronized Builder withCompanyLifecycleFactory(
        CompanyLifecycleRuntimePortFactoryV1 value) {
      companyLifecycleFactory = Objects.requireNonNull(value, "companyLifecycleFactory");
      return this;
    }

    /**
     * 注入 Rust 单源市场价格转移端口。
     *
     * @param value 负责生成下一 tick clean mark、bid 和 ask 的实现
     * @return 当前 builder
     */
    public synchronized Builder withPriceTransitionPort(
        FillStagedMarketStatePort.PriceTransitionPortV1 value) {
      priceTransition = Objects.requireNonNull(value, "priceTransition");
      return this;
    }

    /**
     * 注入 Rust 账本规范排序与快照摘要端口。
     *
     * @param value 账本排序和摘要实现
     * @return 当前 builder
     */
    public synchronized Builder withLedgerDigestPort(LedgerSnapshot.PortV1 value) {
      ledgerDigestPort = Objects.requireNonNull(value, "ledgerDigestPort");
      return this;
    }

    /**
     * 注入 Rust runtime 组合身份与摘要端口。
     *
     * @param value 完整组件身份和组合摘要端口
     * @return 当前 builder
     */
    public synchronized Builder withRuntimeCompositionIdentityPort(
        CoreSessionRuntimeCompositionIdentityV1.PortV1 value) {
      runtimeCompositionIdentity = Objects.requireNonNull(value, "runtimeCompositionIdentity");
      return this;
    }

    /**
     * 设置从 journal 恢复的停产差分基线。
     *
     * @param value 已验证的停产基线
     * @return 当前 builder
     */
    public synchronized Builder withIndustryDisruptionLedger(
        IndustryDisruptionLedgerSnapshotV1 value) {
      industryDisruptionLedger = Objects.requireNonNull(value, "industryDisruptionLedger");
      return this;
    }

    /**
     * 构建一个完整运行时。
     *
     * @return 完整接线的独立运行时
     * @throws IllegalStateException builder 已被消费时抛出
     * @throws IllegalArgumentException 必填输入缺失或不一致时抛出
     */
    public synchronized CoreSessionRuntime build() {
      if (built) {
        throw new IllegalStateException("core session runtime builder is single-use");
      }
      if (sealedStateSnapshot != null) {
        if (stateSnapshot != null
            || runtimeId != null
            || generationId != null
            || initialMarketState != null
            || initialMarkets != null
            || marketConfiguration != null
            || impactTransitionPolicy != null
            || reservationPolicy != null
            || !openingTransactions.isEmpty()
            || restoreJournal != null
            || fillFaultInjector != null) {
          throw new IllegalArgumentException(
              "sealed state snapshot cannot be combined with fresh or journal restore inputs");
        }
        CoreSessionRuntime restored =
            buildFromSealedStateSnapshot(
                sealedStateSnapshot,
                marketDayOpenSource,
                requiredRiskPolicy(),
                stockRiskEvaluation,
                requiredOrderCapacityPolicy(),
                companyCatalog,
                companyLifecycleFactory,
                industryDisruptionValuation,
                industryDisruptionLedger,
                priceTransition,
                ledgerDigestPort,
                runtimeCompositionIdentity);
        built = true;
        return restored;
      }
      if (stateSnapshot != null) {
        if (runtimeId != null
            || generationId != null
            || initialMarketState != null
            || initialMarkets != null
            || marketConfiguration != null
            || impactTransitionPolicy != null
            || reservationPolicy != null
            || !openingTransactions.isEmpty()
            || restoreJournal != null
            || fillFaultInjector != null) {
          throw new IllegalArgumentException(
              "state snapshot cannot be combined with fresh or journal restore inputs");
        }
        CoreSessionRuntime restored =
            buildFromStateSnapshot(
                stateSnapshot,
                marketDayOpenSource,
                requiredRiskPolicy(),
                stockRiskEvaluation,
                requiredOrderCapacityPolicy(),
                companyCatalog,
                companyLifecycleFactory,
                industryDisruptionValuation,
                industryDisruptionLedger,
                priceTransition,
                ledgerDigestPort,
                runtimeCompositionIdentity);
        built = true;
        return restored;
      }
      String requiredRuntimeId = SessionRuntimeText.requireIdentifier(runtimeId, "runtimeId", 128);
      GenerationId requiredGeneration = Objects.requireNonNull(generationId, "generationId");
      FillImpactTransitionPolicyV1 requiredImpactPolicy =
          Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
      OrderReservationPolicyV1 requiredReservationPolicy =
          Objects.requireNonNull(reservationPolicy, "reservationPolicy");
      OrderCapacityPolicyV1 requiredOrderCapacityPolicy = requiredOrderCapacityPolicy();
      StockRiskPolicyV1 requiredRiskPolicy = requiredRiskPolicy();
      if (initialMarketState != null && initialMarkets != null) {
        throw new IllegalArgumentException(
            "single and multi initial market inputs cannot be combined");
      }
      Map<String, FillStagedCommitMarketStateV1> requiredMarkets;
      MarketRuntimeConfigurationV1 requiredConfiguration;
      if (initialMarkets == null) {
        FillStagedCommitMarketStateV1 requiredMarket =
            Objects.requireNonNull(initialMarketState, "initialMarketState");
        validateInitialMarket(requiredMarket, requiredGeneration, requiredImpactPolicy);
        requiredMarkets =
            Collections.singletonMap(requiredMarket.snapshot().instrumentId(), requiredMarket);
        requiredConfiguration =
            MarketRuntimeConfigurationV1.defaults(requiredMarket.snapshot().instrumentId());
      } else {
        if (initialMarketState != null) {
          throw new IllegalArgumentException(
              "single and multi initial market inputs cannot be combined");
        }
        requiredConfiguration = Objects.requireNonNull(marketConfiguration, "marketConfiguration");
        requiredMarkets =
            copyAndValidateInitialMarkets(
                initialMarkets, requiredGeneration, requiredImpactPolicy, requiredConfiguration);
      }

      MutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
      InMemoryLedgerService ledger = new InMemoryLedgerService(barrier, ledgerDigestPort);
      for (LedgerTransaction transaction : openingTransactions) {
        LedgerCommitResult result = ledger.commit(transaction);
        if (!result.accepted()) {
          throw new IllegalArgumentException(
              "opening ledger transaction was rejected: " + result.error().get().code());
        }
      }
      InMemoryPositionLotStore positionLots = new InMemoryPositionLotStore(barrier);
      InMemoryLedgerStaging staging =
          new InMemoryLedgerStaging(ledger, requiredGeneration, barrier);
      FillStagedCommitStage3AuthorityV1 stage3Authority = new FillStagedCommitStage3AuthorityV1();
      InMemoryFillStagedCommitRuntimePortfolio fillCommits =
          new InMemoryFillStagedCommitRuntimePortfolio(
              staging,
              requiredMarkets,
              barrier,
              fillFaultInjector,
              requiredImpactPolicy,
              positionLots,
              stage3Authority,
              requiredConfiguration,
              priceTransition);
      InMemoryCashAccountReadModel accountReadModel =
          new InMemoryCashAccountReadModel(ledger, positionLots);
      CashOrderLifecycleService orders =
          new CashOrderLifecycleService(
              barrier,
              staging,
              accountReadModel,
              positionLots,
              fillCommits,
              stage3Authority,
              requiredGeneration,
              requiredReservationPolicy,
              requiredOrderCapacityPolicy);
      CompanyLifecycleRuntimePortV1 companies =
          companyLifecycleFactory != null
              ? companyLifecycleFactory.create(
                  barrier, companyCatalog, CompanyLifecycleSnapshotV1.empty())
              : new RustBackedCompanyLifecycleServiceV1(
                  barrier, companyCatalog, CompanyLifecycleSnapshotV1.empty());
      RuntimeTerminationEvidenceStore terminationEvidence =
          new RuntimeTerminationEvidenceStore(barrier);
      SessionRuntimeQuotePortV1 quotes = new RuntimeQuoteSource(fillCommits, barrier);
      CashTradingApplicationService trading =
          new CashTradingApplicationService(
              barrier, orders, quotes, new ExecutionProjectionPlanner());
      SessionRuntimeIdentityV1 identity =
          buildPortfolioIdentity(
              runtimeCompositionIdentity,
              requiredRuntimeId,
              requiredGeneration,
              requiredMarkets,
              requiredImpactPolicy,
              requiredReservationPolicy,
              identityConfiguration(requiredConfiguration, requiredMarkets.size()));
      CoreSessionRuntime runtime =
          new CoreSessionRuntime(
              identity,
              barrier,
              ledger,
              positionLots,
              staging,
              fillCommits,
              requiredImpactPolicy,
              requiredReservationPolicy,
              requiredOrderCapacityPolicy,
              openingTransactions,
              accountReadModel,
              orders,
              companies,
              terminationEvidence,
              TerminationStoreSnapshotV1.empty(),
              trading,
              quotes,
              marketDayOpenSource,
              requiredRiskPolicy,
              stockRiskEvaluation,
              industryDisruptionValuation,
              industryDisruptionLedger);
      if (restoreJournal != null) {
        try {
          runtime.restoreFromJournal(restoreJournal);
        } catch (RuntimeException exception) {
          runtime.close();
          throw exception;
        }
      }
      built = true;
      return runtime;
    }

    /** 直接从已验证 sealed 跨 owner 快照构建运行时。 */
    private static CoreSessionRuntime buildFromSealedStateSnapshot(
        CoreSessionRuntimeSealedSnapshotV1 snapshot,
        MarketDayOpenSourceV1 marketDayOpenSource,
        StockRiskPolicyV1 riskPolicy,
        SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
        OrderCapacityPolicyV1 orderCapacityPolicy,
        CompanyCatalogV1 companyCatalog,
        CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory,
        IndustryDisruptionValuationPortV1 industryDisruptionValuation,
        IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger,
        FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
        LedgerSnapshot.PortV1 ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
      Objects.requireNonNull(snapshot, "sealedStateSnapshot");
      TreeMap<String, FillStagedCommitMarketStateV1> initialMarkets =
          new TreeMap<String, FillStagedCommitMarketStateV1>();
      for (Map.Entry<String, org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1> entry :
          snapshot.fillPortfolio().markets().entrySet()) {
        initialMarkets.put(entry.getKey(), entry.getValue().initialMarketState());
      }
      MarketRuntimeConfigurationV1 configuration =
          configurationForSealedPortfolio(snapshot.fillPortfolio());
      SessionRuntimeIdentityV1 identity =
          buildPortfolioIdentity(
              runtimeCompositionIdentity,
              snapshot.runtimeId(),
              snapshot.generationId(),
              initialMarkets,
              snapshot.impactTransitionPolicy(),
              snapshot.reservationPolicy(),
              configuration);
      List<String> expectedComponents = new ArrayList<String>();
      for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
        expectedComponents.add(identity.componentId(component));
      }
      if (!expectedComponents.equals(snapshot.componentIds())
          || !identity.compositionHash().equals(snapshot.compositionHash())) {
        throw new IllegalArgumentException("sealed state snapshot runtime identity does not match");
      }

      MutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
      InMemoryLedgerService ledger =
          InMemoryLedgerService.restoreSnapshot(barrier, snapshot.ledger(), ledgerDigestPort);
      InMemoryPositionLotStore positionLots =
          InMemoryPositionLotStore.restoreSnapshot(barrier, snapshot.positions());
      InMemoryLedgerStaging staging =
          new InMemoryLedgerStaging(ledger, snapshot.generationId(), barrier);
      FillStagedCommitStage3AuthorityV1 stage3Authority = new FillStagedCommitStage3AuthorityV1();
      InMemoryFillStagedCommitRuntimePortfolio fillCommits =
          InMemoryFillStagedCommitRuntimePortfolio.restoreSealedSnapshot(
              staging,
              snapshot.fillPortfolio(),
              barrier,
              positionLots,
              stage3Authority,
              configuration,
              priceTransition);
      InMemoryCashAccountReadModel accountReadModel =
          new InMemoryCashAccountReadModel(ledger, positionLots);
      CashOrderLifecycleService orders =
          new CashOrderLifecycleService(
              barrier,
              staging,
              accountReadModel,
              positionLots,
              fillCommits,
              stage3Authority,
              snapshot.generationId(),
              snapshot.reservationPolicy(),
              orderCapacityPolicy);
      orders.restoreSnapshot(snapshot.orders());
      CompanyLifecycleRuntimePortV1 companies =
          companyLifecycleFactory != null
              ? companyLifecycleFactory.create(barrier, companyCatalog, snapshot.companyLifecycle())
              : new RustBackedCompanyLifecycleServiceV1(
                  barrier, companyCatalog, snapshot.companyLifecycle());
      RuntimeTerminationEvidenceStore terminationEvidence =
          RuntimeTerminationEvidenceStore.restoreSnapshot(barrier, snapshot.terminationEvents());
      SessionRuntimeQuotePortV1 quotes = new RuntimeQuoteSource(fillCommits, barrier);
      CashTradingApplicationService trading =
          new CashTradingApplicationService(
              barrier, orders, quotes, new ExecutionProjectionPlanner());
      CoreSessionRuntime runtime =
          new CoreSessionRuntime(
              identity,
              barrier,
              ledger,
              positionLots,
              staging,
              fillCommits,
              snapshot.impactTransitionPolicy(),
              snapshot.reservationPolicy(),
              orderCapacityPolicy,
              Collections.<LedgerTransaction>emptyList(),
              accountReadModel,
              orders,
              companies,
              terminationEvidence,
              snapshot.terminationStore(),
              trading,
              quotes,
              marketDayOpenSource,
              riskPolicy,
              stockRiskEvaluation,
              industryDisruptionValuation,
              industryDisruptionLedger);
      try {
        if (!snapshot.equals(runtime.captureSealedStateSnapshot())) {
          throw new IllegalArgumentException("restored sealed runtime snapshot does not match");
        }
        return runtime;
      } catch (RuntimeException exception) {
        runtime.close();
        throw exception;
      }
    }

    /** 直接从已验证跨 owner 快照构建运行时。 */
    private static CoreSessionRuntime buildFromStateSnapshot(
        CoreSessionRuntimeSnapshotV1 snapshot,
        MarketDayOpenSourceV1 marketDayOpenSource,
        StockRiskPolicyV1 riskPolicy,
        SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 stockRiskEvaluation,
        OrderCapacityPolicyV1 orderCapacityPolicy,
        CompanyCatalogV1 companyCatalog,
        CompanyLifecycleRuntimePortFactoryV1 companyLifecycleFactory,
        IndustryDisruptionValuationPortV1 industryDisruptionValuation,
        IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger,
        FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition,
        LedgerSnapshot.PortV1 ledgerDigestPort,
        CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity) {
      Objects.requireNonNull(snapshot, "stateSnapshot");
      if (snapshot.fills().marketHistory().isEmpty()) {
        throw new IllegalArgumentException("state snapshot has no initial market state");
      }
      TreeMap<String, FillStagedCommitMarketStateV1> initialMarkets =
          new TreeMap<String, FillStagedCommitMarketStateV1>();
      for (Map.Entry<String, RuntimeFillSnapshotV1> entry :
          snapshot.fillPortfolio().markets().entrySet()) {
        RuntimeFillSnapshotV1 fills = entry.getValue();
        if (fills.marketHistory().isEmpty()) {
          throw new IllegalArgumentException("state snapshot contains an empty market lane");
        }
        initialMarkets.put(entry.getKey(), fills.marketHistory().get(0));
      }
      MarketRuntimeConfigurationV1 configuration =
          configurationForPortfolio(snapshot.fillPortfolio());
      SessionRuntimeIdentityV1 identity =
          buildPortfolioIdentity(
              runtimeCompositionIdentity,
              snapshot.runtimeId(),
              snapshot.generationId(),
              initialMarkets,
              snapshot.impactTransitionPolicy(),
              snapshot.reservationPolicy(),
              configuration);
      List<String> expectedComponents = new ArrayList<String>();
      for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
        expectedComponents.add(identity.componentId(component));
      }
      if (!expectedComponents.equals(snapshot.componentIds())
          || !identity.compositionHash().equals(snapshot.compositionHash())) {
        throw new IllegalArgumentException("state snapshot runtime identity does not match");
      }

      MutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
      InMemoryLedgerService ledger =
          InMemoryLedgerService.restoreSnapshot(barrier, snapshot.ledger(), ledgerDigestPort);
      InMemoryPositionLotStore positionLots =
          InMemoryPositionLotStore.restoreSnapshot(barrier, snapshot.positions());
      InMemoryLedgerStaging staging =
          new InMemoryLedgerStaging(ledger, snapshot.generationId(), barrier);
      FillStagedCommitStage3AuthorityV1 stage3Authority = new FillStagedCommitStage3AuthorityV1();
      InMemoryFillStagedCommitRuntimePortfolio fillCommits =
          InMemoryFillStagedCommitRuntimePortfolio.restoreSnapshot(
              staging,
              snapshot.fillPortfolio(),
              barrier,
              positionLots,
              stage3Authority,
              configurationForPortfolio(snapshot.fillPortfolio()),
              priceTransition);
      InMemoryCashAccountReadModel accountReadModel =
          new InMemoryCashAccountReadModel(ledger, positionLots);
      CashOrderLifecycleService orders =
          new CashOrderLifecycleService(
              barrier,
              staging,
              accountReadModel,
              positionLots,
              fillCommits,
              stage3Authority,
              snapshot.generationId(),
              snapshot.reservationPolicy(),
              orderCapacityPolicy);
      orders.restoreSnapshot(snapshot.orders());
      CompanyLifecycleRuntimePortV1 companies =
          companyLifecycleFactory != null
              ? companyLifecycleFactory.create(barrier, companyCatalog, snapshot.companyLifecycle())
              : new RustBackedCompanyLifecycleServiceV1(
                  barrier, companyCatalog, snapshot.companyLifecycle());
      RuntimeTerminationEvidenceStore terminationEvidence =
          RuntimeTerminationEvidenceStore.restoreSnapshot(barrier, snapshot.terminationEvents());
      SessionRuntimeQuotePortV1 quotes = new RuntimeQuoteSource(fillCommits, barrier);
      CashTradingApplicationService trading =
          new CashTradingApplicationService(
              barrier, orders, quotes, new ExecutionProjectionPlanner());
      CoreSessionRuntime runtime =
          new CoreSessionRuntime(
              identity,
              barrier,
              ledger,
              positionLots,
              staging,
              fillCommits,
              snapshot.impactTransitionPolicy(),
              snapshot.reservationPolicy(),
              orderCapacityPolicy,
              Collections.<LedgerTransaction>emptyList(),
              accountReadModel,
              orders,
              companies,
              terminationEvidence,
              snapshot.terminationStore(),
              trading,
              quotes,
              marketDayOpenSource,
              riskPolicy,
              stockRiskEvaluation,
              industryDisruptionValuation,
              industryDisruptionLedger);
      if (!snapshot.equals(runtime.captureStateSnapshot())) {
        runtime.close();
        throw new IllegalArgumentException("restored runtime state snapshot does not match");
      }
      return runtime;
    }

    /** 返回已配置风险策略或当前零售默认策略。 */
    private StockRiskPolicyV1 requiredRiskPolicy() {
      return riskPolicy == null ? StockRiskPolicyV1.currentRetailDefault() : riskPolicy;
    }

    /** 返回已配置订单容量策略或旧运行时默认策略。 */
    private OrderCapacityPolicyV1 requiredOrderCapacityPolicy() {
      return orderCapacityPolicy == null ? OrderCapacityPolicyV1.defaults() : orderCapacityPolicy;
    }

    /** 校验初始已提交市场 DAG 与代际。 */
    private static void validateInitialMarket(
        FillStagedCommitMarketStateV1 market,
        GenerationId generationId,
        FillImpactTransitionPolicyV1 impactPolicy) {
      validateMarketState(market);
      if (!generationId.value().equals(market.snapshot().generationId())
          || !generationId.value().equals(market.dayState().generationId())
          || !impactPolicy
              .mathAlgorithmVersion()
              .equals(market.impactState().mathAlgorithmVersion())) {
        throw new IllegalArgumentException(
            "initial market generation or impact policy does not match runtime configuration");
      }
    }

    /** 派生恢复已捕获组合所需的最小运行时配置。 */
    private static MarketRuntimeConfigurationV1 configurationForPortfolio(
        RuntimeFillPortfolioSnapshotV1 portfolio) {
      return new MarketRuntimeConfigurationV1(
          portfolio.primaryInstrumentId(),
          true,
          Math.max(1, portfolio.instrumentIds().size()),
          true,
          false);
    }

    /** 派生恢复 sealed 组合所需的最小运行时配置。 */
    private static MarketRuntimeConfigurationV1 configurationForSealedPortfolio(
        RuntimeFillSealedPortfolioSnapshotV1 portfolio) {
      return new MarketRuntimeConfigurationV1(
          portfolio.primaryInstrumentId(),
          true,
          Math.max(1, portfolio.instrumentIds().size()),
          true,
          false);
    }

    /** 将组合身份使用的配置组件归一到不可变快照实际包含的 lane 数量。活动组合保留玩家最大值， 恢复快照只能派生观测到的数量。 */
    private static MarketRuntimeConfigurationV1 identityConfiguration(
        MarketRuntimeConfigurationV1 configuration, int actualInstrumentCount) {
      return new MarketRuntimeConfigurationV1(
          configuration.primaryInstrumentId(),
          configuration.multiInstrumentEnabled(),
          Math.max(1, actualInstrumentCount),
          true,
          false);
    }

    /** 在同一配置下校验并复制全部新鲜 lane。 */
    private static Map<String, FillStagedCommitMarketStateV1> copyAndValidateInitialMarkets(
        Map<String, FillStagedCommitMarketStateV1> values,
        GenerationId generationId,
        FillImpactTransitionPolicyV1 impactPolicy,
        MarketRuntimeConfigurationV1 configuration) {
      if (values.isEmpty()) {
        throw new IllegalArgumentException("initialMarkets must not be empty");
      }
      if (!configuration.multiInstrumentEnabled() && values.size() != 1) {
        throw new IllegalArgumentException(
            "multiInstrumentEnabled=false requires exactly one initial market");
      }
      if (values.size() > configuration.maximumInstrumentCount()) {
        throw new IllegalArgumentException("initial market count exceeds maximumInstrumentCount");
      }
      TreeMap<String, FillStagedCommitMarketStateV1> copied =
          new TreeMap<String, FillStagedCommitMarketStateV1>();
      for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : values.entrySet()) {
        String instrumentId = Objects.requireNonNull(entry.getKey(), "instrumentId");
        FillStagedCommitMarketStateV1 market =
            Objects.requireNonNull(entry.getValue(), "initialMarket");
        if (!instrumentId.equals(market.snapshot().instrumentId())) {
          throw new IllegalArgumentException("initial market key differs from state instrument");
        }
        validateInitialMarket(market, generationId, impactPolicy);
        copied.put(instrumentId, market);
      }
      if (!copied.containsKey(configuration.primaryInstrumentId())) {
        throw new IllegalArgumentException(
            "market configuration primary instrument is not present in initialMarkets");
      }
      return Collections.unmodifiableMap(copied);
    }

    /** 从全部初始 lane 构建身份，同时保留旧单 lane 哈希兼容性。 */
    private static SessionRuntimeIdentityV1 buildPortfolioIdentity(
        CoreSessionRuntimeCompositionIdentityV1.PortV1 runtimeCompositionIdentity,
        String runtimeId,
        GenerationId generationId,
        Map<String, FillStagedCommitMarketStateV1> markets,
        FillImpactTransitionPolicyV1 impactPolicy,
        OrderReservationPolicyV1 reservationPolicy,
        MarketRuntimeConfigurationV1 configuration) {
      return CoreSessionRuntimeCompositionIdentityV1.derive(
          runtimeCompositionIdentity,
          runtimeId,
          generationId,
          markets,
          impactPolicy,
          reservationPolicy,
          configuration);
    }
  }

  /** 从精确已提交成交市场状态派生的应用报价源。 */
  private static final class RuntimeQuoteSource implements SessionRuntimeQuotePortV1 {
    /** 集成成交运行时。 */
    private final FillStagedCommitExecutionPortV1 runtime;

    /** 共享聚合变更屏障。 */
    private final MutationBarrierV1 mutationBarrier;

    /** 创建一个已提交报价源。 */
    private RuntimeQuoteSource(
        FillStagedCommitExecutionPortV1 runtime, MutationBarrierV1 mutationBarrier) {
      this.runtime = Objects.requireNonNull(runtime, "runtime");
      this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    }

    /** {@inheritDoc} */
    @Override
    public CashMarketQuoteV1 quote(String requestedInstrumentId, long tick) {
      MutationBarrierV1.Lease lease = mutationBarrier.acquire();
      try {
        String instrumentId =
            SessionRuntimeText.requireIdentifier(
                requestedInstrumentId, "requestedInstrumentId", 128);
        Optional<FillStagedCommitMarketStateV1> current = runtime.currentMarketState(instrumentId);
        if (!current.isPresent()) {
          return null;
        }
        FillStagedCommitMarketStateV1 market = current.get();
        validateMarketState(market);
        if (!instrumentId.equals(market.snapshot().instrumentId())
            || tick != market.snapshot().tick()) {
          return null;
        }
        return new CashMarketQuoteV1(
            instrumentId,
            market.snapshot().tick(),
            market.instrumentStatus(),
            market.availability(),
            market.snapshot().cleanMark(),
            market.executablePrice(),
            market.snapshot().marketBaseSnapshotHash(),
            market.snapshot().spreadBps(),
            market.snapshot().effectiveSpreadBps(),
            market.snapshot().stateVersion(),
            market.snapshot().snapshotHash(),
            market.snapshot().baseVolumeAtOpen().units(),
            market.snapshot().temporaryImpactCapBps(),
            market.snapshot().inventoryPressureBps());
      } finally {
        lease.close();
      }
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }
  }
}
