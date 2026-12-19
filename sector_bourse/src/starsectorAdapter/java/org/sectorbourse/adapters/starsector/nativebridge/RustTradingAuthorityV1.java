/*
 * 职责：组合 Java 市场投影与单个 Rust 权威现金会话，并把 UI 交易命令送入 Rust。
 * 输入输出：已提交 Java 市场/公司投影、账户身份和 typed order command；返回 Rust 只读会话与命令结果。
 * 不变量：Rust 是账户、持仓、订单、成交和风险写入权威；Java 只提供游戏适配的市场/公司投影。
 * 生命周期：所有方法必须在战役主线程调用；Rust live handle 与 Java 市场源必须共享同一代际和时钟。
 * 失败语义：任一 fence、时钟、报价或 native 闭包失败都设置写锁并停止后续交易，不回退到 Java 双写；
 * 跨代或陈旧多 tick 的 Rust 快照拒绝恢复，不得用不完整的 Java 投影重建权威账户。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.apache.log4j.Logger;
import org.sectorbourse.bootstrap.runtime.CommittedMarketQuoteSnapshotV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeReadSnapshotV1;
import org.sectorbourse.bootstrap.runtime.RustLiveRuntimeConfigMapperV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.wallet.MandatoryObligationsPort;

/**
 * Java 市场投影到 Rust 生产交易权威的 owner-thread 组合根。
 *
 * <p>本类不实现行情价格，也不把 Java 账户当成第二写源。Java 市场源推进后，调用方必须先完成 Java 已提交 tick，再调用 {@link
 * #afterJavaMarketAdvanced()}；Rust 用旧 tick 报价执行订单并推进 到同一新 tick，随后安装新 tick 报价。任何阶段不一致都会关闭交易入口。 生产
 * one-step tick 把外部报价、基金服务时钟和分红服务日放进同一个 Rust committed 请求。
 */
public final class RustTradingAuthorityV1 implements AutoCloseable {
  private static final Logger LOG = Logger.getLogger(RustTradingAuthorityV1.class);

  /** 基金领域固定为每日两个日历 tick；市场 tick 数不同时在适配层做单调映射。 */
  private static final long FUND_TICKS_PER_DAY = 2L;

  /** Stage 5 每七天形成一个基金窗口。 */
  private static final long FUND_WINDOW_INTERVAL_TICKS = 14L;

  /** 每个七天窗口在第十个基金 tick 截止 NAV。 */
  private static final long FUND_NAV_CUTOFF_OFFSET_TICKS = 10L;

  /** Stage 5 综合指数稳定身份。 */
  private static final String COMPOSITE_INDEX_ID = "sxb-composite";

  /** Stage 5 货币基金收益策略稳定身份。 */
  private static final String MONEY_MARKET_POLICY_ID = "money-market-v1";

  /** 综合指数基金 NAV 来源版本。 */
  private static final String COMPOSITE_NAV_SOURCE_VERSION = "sxb-composite-close-v1";

  /** 货币基金 NAV 算法版本；任何参数或舍入变化都必须提升版本。 */
  private static final String MONEY_MARKET_NAV_SOURCE_VERSION = "sxb-money-market-nav-v1";

  /** 货币基金名义单位净值 1.0000，价格原始精度为万分之一。 */
  private static final long MONEY_MARKET_BASE_NAV_RAW = Price.SCALE;

  /** v1 采用 2% 年化单利，避免在缺少可认证资产质量输入时伪造风险调整。 */
  private static final long MONEY_MARKET_ANNUAL_YIELD_PPM = 20_000L;

  /** 年化收益计息天数。 */
  private static final long MONEY_MARKET_DAY_COUNT = 365L;

  /** Rust 配置与宿主市场源使用的稳定账户身份。 */
  private final String accountId;

  /** 由游戏适配器维护的已提交市场/公司投影源。 */
  private final CoreSessionRuntime marketSource;

  /** Rust 权威现金会话。 */
  private final RustAuthoritativeCashSessionV1 cashSession;

  /** 供 UI 只读的 Rust 权威与宿主投影组合会话。 */
  private final RustTradingRuntimeSessionV1 tradingSession;

  /** 创建线程，所有 live handle 调用都必须回到该线程。 */
  private final Thread ownerThread;

  /** 首次硬失败诊断；非空后禁止继续交易。 */
  private volatile String failureDiagnostic;

  /** Java termination audit 尚未闭合；此状态下只允许重试同一终止恢复入口。 */
  private volatile boolean terminationAuditPending;

  /** 是否已经完成关闭。 */
  private volatile boolean closed;

  /** 绑定时已存在的基金 runtime；股票模式保持 false，避免每 tick 重复探测。 */
  private boolean fundRuntimeEnabled;

  /** 绑定时已存在的分红 runtime；股票模式保持 false，避免每 tick 重复探测。 */
  private boolean dividendRuntimeEnabled;

  /** 进程内 NAV 调度游标；持久权威仍是 Rust runtime 中的 NAV cursor。 */
  private final FundNavSchedulerV1 fundNavScheduler = new FundNavSchedulerV1();

  private RustTradingAuthorityV1(
      CoreSessionRuntime marketSource,
      String accountId,
      RustAuthoritativeCashSessionV1 cashSession) {
    this.marketSource = Objects.requireNonNull(marketSource, "marketSource");
    this.accountId = requireText(accountId, "accountId");
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.tradingSession =
        new RustTradingRuntimeSessionV1(
            cashSession, marketSource, marketSource.riskPolicy().policyId());
    this.ownerThread = Thread.currentThread();
    this.fundRuntimeEnabled = cashSession.fundRuntimeSnapshot().isPresent();
    this.dividendRuntimeEnabled = cashSession.dividendRuntimeSnapshot().isPresent();
  }

  /**
   * 从已提交 Java 市场源创建一个 Rust 权威交易会话。
   *
   * @param marketSource 已启动的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @return 已完成初始 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 initialize(
      CoreSessionRuntime marketSource, String accountId) {
    return initialize(marketSource, accountId, null);
  }

  /**
   * 从已提交 Java 市场源创建一个带可选产品目录的 Rust 权威交易会话。
   *
   * @param marketSource 已启动的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @param productCatalogJson 可选 canonical 产品目录
   * @return 已完成初始 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 initialize(
      CoreSessionRuntime marketSource, String accountId, String productCatalogJson) {
    return initialize(marketSource, accountId, productCatalogJson, null);
  }

  /**
   * 从已提交 Java 市场源创建一个带可选产品目录和报价快照的 Rust 权威交易会话。
   *
   * @param marketSource 已启动的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @param productCatalogJson 可选 canonical 产品目录
   * @param productQuoteJson 可选 canonical 商品报价快照
   * @return 已完成初始 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 initialize(
      CoreSessionRuntime marketSource,
      String accountId,
      String productCatalogJson,
      String productQuoteJson) {
    Objects.requireNonNull(marketSource, "marketSource");
    String requiredAccountId = requireText(accountId, "accountId");
    String config =
        RustLiveRuntimeConfigMapperV1.encodeInitializeConfig(marketSource, requiredAccountId);
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.initialize(config, productCatalogJson, productQuoteJson);
    RustTradingAuthorityV1 authority =
        new RustTradingAuthorityV1(marketSource, requiredAccountId, cashSession);
    try {
      authority.requireCurrentFence();
      return authority;
    } catch (RuntimeException | LinkageError failure) {
      cashSession.close();
      throw failure;
    }
  }

  /**
   * 从 Rust 规范 live 快照恢复生产交易权威。
   *
   * @param marketSource 已恢复的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @param snapshotJson Rust 规范 live 快照
   * @return 已完成 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 restore(
      CoreSessionRuntime marketSource, String accountId, String snapshotJson) {
    return restore(marketSource, accountId, snapshotJson, null);
  }

  /**
   * 从 Rust 规范 live 快照和可选产品目录恢复生产交易权威。
   *
   * @param marketSource 已恢复的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @param snapshotJson Rust 规范 live 快照
   * @param productCatalogJson 可选 canonical 产品目录
   * @return 已完成 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 restore(
      CoreSessionRuntime marketSource,
      String accountId,
      String snapshotJson,
      String productCatalogJson) {
    return restore(marketSource, accountId, snapshotJson, productCatalogJson, null);
  }

  /**
   * 从 Rust 规范 live 快照、产品目录和商品报价快照恢复生产交易权威。
   *
   * @param marketSource 已恢复的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @param snapshotJson Rust 规范 live 快照
   * @param productCatalogJson 可选 canonical 产品目录
   * @param productQuoteJson 可选 canonical 商品报价快照
   * @return 已完成 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 restore(
      CoreSessionRuntime marketSource,
      String accountId,
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson) {
    return restore(
        marketSource, accountId, snapshotJson, productCatalogJson, productQuoteJson, null, null);
  }

  /**
   * 从完整 committed 快照一次恢复核心与全部可选侧域。
   *
   * @param marketSource 已恢复的 Java 市场/公司投影源
   * @param accountId 玩家账户身份
   * @param snapshotJson Rust 规范 live 快照
   * @param productCatalogJson 可选 canonical 产品目录
   * @param productQuoteJson 可选 canonical 商品报价快照
   * @param fundRuntimeJson 可选 canonical 基金 runtime
   * @param dividendRuntimeJson 可选 canonical 分红 runtime
   * @return 已完成 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 restore(
      CoreSessionRuntime marketSource,
      String accountId,
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson) {
    return restore(
        marketSource,
        accountId,
        snapshotJson,
        productCatalogJson,
        productQuoteJson,
        fundRuntimeJson,
        dividendRuntimeJson,
        null,
        null);
  }

  /**
   * 从完整 committed 快照一次恢复核心、全部可选侧域与公司生命周期。
   *
   * @param marketSource 已恢复的市场/公司投影源
   * @param accountId 玩家账户身份
   * @param snapshotJson Rust 规范 live 快照
   * @param productCatalogJson 可选 canonical 产品目录
   * @param productQuoteJson 可选 canonical 商品报价快照
   * @param fundRuntimeJson 可选 canonical 基金 runtime
   * @param dividendRuntimeJson 可选 canonical 分红 runtime
   * @param companyLifecycleJson 可选 canonical 公司生命周期快照
   * @param companyCatalogJson 可选 canonical 公司目录
   * @return 已完成 fence 校验的 Rust 权威组合
   */
  public static RustTradingAuthorityV1 restore(
      CoreSessionRuntime marketSource,
      String accountId,
      String snapshotJson,
      String productCatalogJson,
      String productQuoteJson,
      String fundRuntimeJson,
      String dividendRuntimeJson,
      String companyLifecycleJson,
      String companyCatalogJson) {
    Objects.requireNonNull(marketSource, "marketSource");
    String requiredAccountId = requireText(accountId, "accountId");
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.restore(
            requireText(snapshotJson, "snapshotJson"),
            productCatalogJson,
            productQuoteJson,
            fundRuntimeJson,
            dividendRuntimeJson,
            companyLifecycleJson,
            companyCatalogJson);
    RustTradingAuthorityV1 authority =
        new RustTradingAuthorityV1(marketSource, requiredAccountId, cashSession);
    try {
      CommittedMarketQuoteSnapshotV1 javaCurrent = marketSource.readCommittedMarketQuotes();
      CashTradingObservationV1 restored = cashSession.observation();
      FillStagedCommitMarketStateV1 primary = javaCurrent.primary();
      if (!primary.snapshot().generationId().equals(restored.generationId().value())) {
        cashSession.close();
        throw new RecoveryRejectedException(
            "Rust live snapshot generation differs from the Java runtime; refusing recovery");
      }
      if (primary.snapshot().dayId() == restored.dayId()
          && primary.snapshot().tick() == restored.tick()) {
        authority.synchronizeCurrentQuotes(javaCurrent);
      } else {
        try {
          requireExpectedOneStepAdvance(primary, restored);
        } catch (IllegalStateException staleAuthority) {
          if (productCatalogJson == null
              && productQuoteJson == null
              && canSafelyRebootstrap(cashSession, marketSource, requiredAccountId)) {
            cashSession.close();
            LOG.warn(
                "[SXB][RUST] Stale Rust snapshot has no positions, orders, fills or ledger activity; "
                    + "reinitializing from the aligned Java market clock.");
            return initialize(marketSource, requiredAccountId);
          }
          // 有交易历史的陈旧快照不能伪造中间报价，也不能静默丢弃 Rust 账户状态。
          cashSession.close();
          throw new RecoveryRejectedException(
              "Rust live snapshot is too stale to align safely; refusing recovery", staleAuthority);
        }
        String requestId =
            "sxb-restore-align-"
                + restored.generationId().value()
                + "-"
                + restored.dayId()
                + "-"
                + restored.tick();
        long targetDay = primary.snapshot().dayId();
        long targetTick = primary.snapshot().tick();
        long marketTicksPerDay = javaCurrent.primary().dayState().ticksPerDay();
        Long fundServiceTick =
            fundRuntimeJson == null
                ? null
                : Long.valueOf(fundServiceTick(targetDay, targetTick, marketTicksPerDay));
        Long fundServiceDay = fundRuntimeJson == null ? null : Long.valueOf(targetDay);
        Long dividendServiceDay = dividendRuntimeJson == null ? null : Long.valueOf(targetDay);
        cashSession.advanceTickWithExternalQuotes(
            requestId,
            RustLiveRuntimeConfigMapperV1.encodeExternalQuotes(javaCurrent),
            fundServiceTick,
            fundServiceDay,
            dividendServiceDay);
        authority.requireCurrentFence(javaCurrent);
      }
      return authority;
    } catch (RuntimeException | LinkageError failure) {
      cashSession.close();
      throw failure;
    }
  }

  private static boolean canSafelyRebootstrap(
      RustAuthoritativeCashSessionV1 cashSession,
      CoreSessionRuntime marketSource,
      String accountId) {
    try {
      CashTradingAccountReadViewV1 rustAccount = cashSession.readAccount(accountId);
      CashTradingOrderReadViewV1 rustOrders =
          cashSession.readOrders(accountId, null, null, CashTradingOrderScopeV1.ALL);
      CoreSessionRuntimeReadSnapshotV1 javaSnapshot = marketSource.readSnapshot(accountId);
      return canSafelyRebootstrap(rustAccount, rustOrders, javaSnapshot);
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  static boolean canSafelyRebootstrap(
      CashTradingAccountReadViewV1 rustAccount,
      CashTradingOrderReadViewV1 rustOrders,
      CoreSessionRuntimeReadSnapshotV1 javaSnapshot) {
    return canSafelyRebootstrap(
        rustAccount,
        rustOrders,
        javaSnapshot.account(),
        javaSnapshot.positions().isEmpty()
            && javaSnapshot.activeOrders().isEmpty()
            && javaSnapshot.terminalOrders().isEmpty()
            && javaSnapshot.fills().isEmpty()
            && javaSnapshot.fillViews().isEmpty());
  }

  static boolean canSafelyRebootstrap(
      CashTradingAccountReadViewV1 rustAccount,
      CashTradingOrderReadViewV1 rustOrders,
      CashAccountSnapshotV1 javaAccount,
      boolean javaHasNoTradingActivity) {
    Objects.requireNonNull(rustAccount, "rustAccount");
    Objects.requireNonNull(rustOrders, "rustOrders");
    Objects.requireNonNull(javaAccount, "javaAccount");
    if (!rustAccount.accountId().equals(javaAccount.accountId())
        || !rustAccount.cash().equals(javaAccount.cash())
        || !rustAccount.cashFree().equals(javaAccount.cashFree())
        || !rustAccount.orderReserved().isZero()
        || !rustAccount.cashRestrictedShort().isZero()
        || !rustAccount.cashSettlementHoldback().isZero()
        || !rustAccount.cashPayableReserve().isZero()) {
      return false;
    }
    if (!rustAccount.positions().isEmpty()
        || !rustAccount.openReservations().isEmpty()
        || !rustAccount.recentFills().isEmpty()
        || !rustAccount.recentLedgerEvents().isEmpty()) {
      return false;
    }
    if (rustAccount.realizedPnl().available()
        && rustAccount.realizedPnl().valueMinorUnits().getAsLong() != 0L) {
      return false;
    }
    if (!rustOrders.activeOrders().isEmpty()
        || !rustOrders.terminalOrders().isEmpty()
        || !rustOrders.orderViews().isEmpty()) {
      return false;
    }
    return javaHasNoTradingActivity;
  }

  /**
   * 返回 UI 只读会话。
   *
   * @return Rust 权威账户/订单与 Java 市场投影组合
   */
  public TradingRuntimeSessionV1 tradingSession() {
    requireTradingOpen();
    return tradingSession;
  }

  /**
   * 返回底层 Rust 现金会话，供组合根在同一 owner 线程执行 typed 命令。
   *
   * @return Rust 权威现金会话
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The composition root receives this owner-thread session for typed wallet and termination commands.")
  public RustAuthoritativeCashSessionV1 cashSession() {
    requireTradingOpen();
    return cashSession;
  }

  /**
   * 返回把保证金质押现金保留在账户内的钱包义务端口。
   *
   * <p>该端口只约束提现和自愿还款，不把保证金贷款记成强制债务，也不修改账本。
   */
  public MandatoryObligationsPort walletObligationsPort() {
    requireTradingOpen();
    return new RustWalletObligationsPortV1(
        cashSession, cashSession, marketSource.riskPolicy().policyId());
  }

  /**
   * 预检一条订单，并在同一 tick 安装最新报价。
   *
   * @param command 订单意图
   * @return Rust 强类型预览
   */
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.preview(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条订单。订单的实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.submit(Objects.requireNonNull(command, "command"));
  }

  /**
   * 预检一条保证金多头订单，并在同一 tick 安装最新报价。
   *
   * @param command 买入订单意图
   * @return Rust 强类型预览
   */
  public OrderPreviewV1 previewMarginLong(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.previewMarginLong(Objects.requireNonNull(command, "command"));
  }

  /**
   * 预检一条股票空头开仓订单，并在同一 tick 安装最新报价。
   *
   * @param command 卖出订单意图
   * @return Rust 强类型空头预览
   */
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.previewOpenShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 预检一条股票空头买入回补订单，并在同一 tick 安装最新报价。
   *
   * @param command 买入订单意图
   * @return Rust 强类型预览
   */
  public OrderPreviewV1 previewCloseShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.previewCloseShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条保证金多头订单；实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 买入订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submitMarginLong(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.submitMarginLong(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条股票空头开仓订单；实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 卖出订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submitOpenShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.submitOpenShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 提交一条股票空头买入回补订单；实际成交由后续已提交市场 tick 的 Rust 推进完成。
   *
   * @param command 买入订单意图
   * @return Rust 强类型提交结果
   */
  public OrderResultV1 submitCloseShort(OrderSubmissionCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.submitCloseShort(Objects.requireNonNull(command, "command"));
  }

  /**
   * 召回一个借券合同。
   *
   * @return Rust typed 召回结果
   */
  public LiveRuntimeClientV1.BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks);
  }

  /**
   * 执行一个已召回合同的强制买券。
   *
   * @return Rust typed 强制买券结果
   */
  public LiveRuntimeClientV1.BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.executeBuyIn(accountId, borrowId, evidenceHash, executionTick);
  }

  /**
   * 为一个活动借券合同计提当前游戏日费用。
   *
   * @return Rust typed 借券费计提结果
   */
  public LiveRuntimeClientV1.BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.accrueBorrowFee(accountId, borrowId, gameDay);
  }

  /**
   * 使用自由现金偿还无担保债务。
   *
   * @return Rust typed 债务偿还结果
   */
  public LiveRuntimeClientV1.DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey) {
    requireOpen();
    return cashSession.repayDebt(accountId, amount, idempotencyKey);
  }

  /**
   * 撤销一条 Rust 订单。
   *
   * @param command 乐观撤单命令
   * @return Rust typed 撤单结果
   */
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.cancel(Objects.requireNonNull(command, "command"));
  }

  /**
   * 在 Rust 权威账户上执行 NPC 终止，并在同一 Java 聚合租约内发布审计状态。
   *
   * <p>Java 市场时钟、公司状态和报价账本仍由 {@link CoreSessionRuntime} 拥有；现金、 持仓、订单和最终经济金额只由 Rust 回执提供。该入口失败后不回退
   * Java 账本。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 尝试身份
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结果
   */
  public TerminationSettlementResultV1 settleNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    requireOpen();
    if (!this.accountId.equals(accountId)) {
      throw new IllegalArgumentException("termination account differs from Rust authority");
    }
    try {
      synchronizeCurrentQuotes();
      TerminationSettlementResultV1 result =
          marketSource.settleNpcTerminationWithAuthority(
              accountId, instrumentId, idempotencyKey, cashSession);
      terminationAuditPending = result.status() == TerminationSettlementStatusV1.RECOVERY_REQUIRED;
      return result;
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust NPC termination failed");
      throw failure;
    }
  }

  /**
   * 在 Java 市场源已经提交下一 tick 后推进 Rust 权威时钟。
   *
   * <p>调用顺序是承重契约：Java tick 必须已经提交；Rust 当前报价仍是前一 tick；Rust 推进后 执行前一 tick 的符合条件订单，再安装 Java 新 tick
   * 报价。任何顺序错误都会锁死交易入口。
   */
  public void afterJavaMarketAdvanced() {
    requireTradingOpen();
    requireOwnerThread();
    try {
      CommittedMarketQuoteSnapshotV1 quotes = marketSource.readCommittedMarketQuotes();
      FillStagedCommitMarketStateV1 current = quotes.primary();
      CashTradingObservationV1 observation = cashSession.observation();
      if (current.snapshot().generationId().equals(observation.generationId().value())
          && current.snapshot().dayId() == observation.dayId()
          && current.snapshot().tick() == observation.tick()) {
        synchronizeCurrentQuotes(quotes);
        if (fundRuntimeEnabled) {
          advanceFundServiceClock();
          publishScheduledFundNavIfDue();
        }
        return;
      }
      requireExpectedOneStepAdvance(current, observation);
      String requestId =
          "sxb-market-"
              + observation.generationId().value()
              + "-"
              + observation.dayId()
              + "-"
              + observation.tick();
      long targetDay = current.snapshot().dayId();
      long targetTick = current.snapshot().tick();
      long marketTicksPerDay = current.dayState().ticksPerDay();
      Long fundServiceTick =
          fundRuntimeEnabled
              ? Long.valueOf(fundServiceTick(targetDay, targetTick, marketTicksPerDay))
              : null;
      Long fundServiceDay = fundRuntimeEnabled ? Long.valueOf(targetDay) : null;
      Long dividendServiceDay = dividendRuntimeEnabled ? Long.valueOf(targetDay) : null;
      cashSession.advanceTickWithExternalQuotes(
          requestId,
          RustLiveRuntimeConfigMapperV1.encodeExternalQuotes(quotes),
          fundServiceTick,
          fundServiceDay,
          dividendServiceDay);
      if (fundRuntimeEnabled) {
        publishScheduledFundNavIfDue();
      }
      requireCurrentFence(quotes);
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust market advancement failed");
      throw failure;
    }
  }

  /**
   * 在当前游戏日商品报价已同步后执行跨日 mark 和到期结算。
   *
   * <p>该方法必须由组合根在 {@link #afterJavaMarketAdvanced()} 和商品报价刷新都成功之后调用。 在报价刷新前调用会因旧 day/tick fence 而被
   * Rust 拒绝。
   *
   * @param previousDay tick 推进前已完成商品处理的游戏日
   */
  public void processCommodityDayEndAfterQuoteRefresh(long previousDay) {
    requireTradingOpen();
    requireOwnerThread();
    processCommodityDayEnd(previousDay);
  }

  private void advanceFundServiceClock() {
    CashTradingObservationV1 observation = cashSession.observation();
    FundClockPointV1 fundClock = fundClockPoint(observation);
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "ADVANCE_SERVICE_CLOCK");
    body.put("serviceTick", Long.valueOf(fundClock.serviceTick()));
    body.put("serviceDay", Long.valueOf(fundClock.serviceDay()));
    executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /**
   * 在跨日时标记当前商品持仓，并对已到期合约执行现金结算。
   *
   * <p>该过程只在 Java 市场已提交新游戏日的第一个权威 tick 触发。mark 使用当前已提交商品报价； expiry 只处理 book
   * 中仍有数量且到期的合约，不自动开下一期，也不使用历史或模型价格回填。
   */
  private void processCommodityDayEnd(long previousDay) {
    try {
      CashTradingObservationV1 observation = cashSession.observation();
      if (observation.dayId() <= previousDay) {
        return;
      }
      LiveRuntimeClientV1.CommodityBookViewV1 book = cashSession.commodityBook(null, null);
      List<String> contractIds = commodityMarkContractIds(book);
      List<String> expiringContractIds = commodityExpiringContractIds(book, observation.dayId());
      if (!contractIds.isEmpty()) {
        cashSession.markCommodityContracts(contractIds);
      }
      for (String contractId : expiringContractIds) {
        String requestId =
            "sxb-ce-"
                + observation.generationId().value()
                + "-"
                + observation.dayId()
                + "-"
                + contractId;
        cashSession.settleCommodityExpiry(requestId, contractId);
      }
    } catch (RuntimeException | LinkageError failure) {
      // 商品数据可能尚未初始化；失败只记录，不回滚已完成的股票/宏观 tick。
      LOG.warn("[SXB][COMMODITY] Day-end mark or expiry processing failed closed.", failure);
    }
  }

  /** 返回当前仍有多头持仓、需要日终 mark 的合约，按稳定 ID 排序。 */
  static List<String> commodityMarkContractIds(LiveRuntimeClientV1.CommodityBookViewV1 book) {
    TreeSet<String> contractIds = new TreeSet<String>();
    for (LiveRuntimeClientV1.CommodityBookPositionV1 position : book.positions()) {
      if (position.quantity().units() > 0L) {
        contractIds.add(position.contract().contractInstrumentId());
      }
    }
    return new ArrayList<String>(contractIds);
  }

  /** 返回当前游戏日已经到期且仍有多头持仓的合约。 */
  static List<String> commodityExpiringContractIds(
      LiveRuntimeClientV1.CommodityBookViewV1 book, long currentDay) {
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    TreeSet<String> contractIds = new TreeSet<String>();
    for (LiveRuntimeClientV1.CommodityBookPositionV1 position : book.positions()) {
      if (position.quantity().units() > 0L && position.contract().expiryGameDay() <= currentDay) {
        contractIds.add(position.contract().contractInstrumentId());
      }
    }
    return new ArrayList<String>(contractIds);
  }

  /**
   * 在基金 runtime 安装或恢复后立即对齐服务时钟，并尝试补发当前截止窗口的 NAV。
   *
   * <p>该方法只处理已经提交的 Rust 权威与宿主市场状态；若不是 NAV 截止 tick，则不读取指数也不写 NAV。
   */
  public void synchronizeFundStateAfterRuntimeReady() {
    requireTradingOpen();
    requireOwnerThread();
    try {
      advanceFundServiceClock();
      publishScheduledFundNavIfDue();
      requireCurrentFence();
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust fund service initialization failed");
      throw failure;
    }
  }

  /** 仅在当前服务时钟命中冻结窗口截止点时发布两只基金的官方 NAV。 */
  private void publishScheduledFundNavIfDue() {
    try {
      CashTradingObservationV1 observation = cashSession.observation();
      FundClockPointV1 fundClock = fundClockPoint(observation);
      fundNavScheduler.publishIfDue(
          new ProductionFundNavPortV1(observation),
          fundClock.serviceTick(),
          fundClock.serviceDay());
    } catch (RuntimeException | LinkageError failure) {
      // 基金估值是产品服务；来源未就绪时必须延后，不能阻断已提交的股票 tick 或存档。
      LOG.warn("[SXB][FUND] Scheduled NAV publication deferred.", failure);
    }
  }

  /**
   * 把市场日内的 `dayId + tick` 映射为基金领域的绝对 tick。
   *
   * <p>基金日历固定为每日两个 tick。若玩家把市场配置为其他 tick 数，以同一游戏日为锚， 将市场 tick 单调压缩到基金 tick，确保跨日时不会出现服务 tick 从 1 回到
   * 0。
   */
  static long fundServiceTick(long dayId, long marketTick, long marketTicksPerDay) {
    if (dayId < 0L
        || marketTick < 0L
        || marketTicksPerDay <= 0L
        || marketTick >= marketTicksPerDay) {
      throw new IllegalArgumentException("fund clock inputs are outside their valid ranges");
    }
    long scaledTick = Math.multiplyExact(marketTick, FUND_TICKS_PER_DAY);
    long intradayFundTick = scaledTick / marketTicksPerDay;
    if (intradayFundTick < 0L || intradayFundTick >= FUND_TICKS_PER_DAY) {
      throw new IllegalArgumentException("mapped fund tick is outside one fund day");
    }
    return Math.addExact(Math.multiplyExact(dayId, FUND_TICKS_PER_DAY), intradayFundTick);
  }

  /** 判断绝对基金 tick 是否为一个窗口的 NAV 截止点。 */
  static boolean isFundNavCutoffTick(long serviceTick) {
    if (serviceTick < FUND_NAV_CUTOFF_OFFSET_TICKS) {
      return false;
    }
    return (serviceTick - FUND_NAV_CUTOFF_OFFSET_TICKS) % FUND_WINDOW_INTERVAL_TICKS == 0L;
  }

  /**
   * 计算货币基金 v1 官方估值。
   *
   * <p>策略为 1.0000 基准、2% 年化单利、365 日、按价格原始单位向下取整。 当前没有可认证的资产质量或压力调整输入，因此 v1 不应用未经验证的风险折价。
   */
  static long moneyMarketNavRaw(long serviceDay) {
    if (serviceDay < 0L) {
      throw new IllegalArgumentException("serviceDay must be non-negative");
    }
    BigInteger numerator =
        BigInteger.valueOf(MONEY_MARKET_BASE_NAV_RAW)
            .multiply(BigInteger.valueOf(MONEY_MARKET_ANNUAL_YIELD_PPM))
            .multiply(BigInteger.valueOf(serviceDay));
    BigInteger denominator =
        BigInteger.valueOf(1_000_000L).multiply(BigInteger.valueOf(MONEY_MARKET_DAY_COUNT));
    long accruedRaw = numerator.divide(denominator).longValueExact();
    long navRaw = Math.addExact(MONEY_MARKET_BASE_NAV_RAW, accruedRaw);
    if (navRaw <= 0L || navRaw > Price.MAX_RAW) {
      throw new IllegalArgumentException("money-market NAV is outside the price domain");
    }
    return navRaw;
  }

  /** 从当前已提交 Java 市场状态构造并校验基金绝对时钟。 */
  private FundClockPointV1 fundClockPoint(CashTradingObservationV1 observation) {
    FillStagedCommitMarketStateV1 current = requireJavaCurrentMarket();
    if (current.snapshot().dayId() != observation.dayId()
        || current.snapshot().tick() != observation.tick()) {
      throw new IllegalStateException("fund clock source is not aligned with Rust");
    }
    long marketTicksPerDay = current.dayState().ticksPerDay();
    long serviceTick = fundServiceTick(observation.dayId(), observation.tick(), marketTicksPerDay);
    long serviceDay = observation.dayId();
    if (serviceTick / FUND_TICKS_PER_DAY != serviceDay) {
      throw new IllegalStateException("fund service tick does not close to its service day");
    }
    return new FundClockPointV1(serviceTick, serviceDay);
  }

  /**
   * 将 Java 当前 tick 的报价安装到 Rust。
   *
   * <p>该方法只在 Rust 权威与宿主市场已经处于同一 day/tick 时允许调用。它不会推进时钟，也不会伪装执行订单。
   */
  public void synchronizeCurrentQuotes() {
    syncCurrentQuotes(marketSource.readCommittedMarketQuotes());
  }

  private void synchronizeCurrentQuotes(CommittedMarketQuoteSnapshotV1 snapshot) {
    syncCurrentQuotes(snapshot);
  }

  private void syncCurrentQuotes(CommittedMarketQuoteSnapshotV1 snapshot) {
    requireOpen();
    requireOwnerThread();
    try {
      requireCurrentFence(snapshot);
      String quotes = RustLiveRuntimeConfigMapperV1.encodeExternalQuotes(snapshot);
      try {
        cashSession.updateExternalQuotes(quotes);
      } catch (LiveRuntimeClientException failure) {
        throw new IllegalStateException(
            "Rust quote update failed: "
                + failure.diagnosticCode()
                + " diagnostic="
                + failure.diagnostic().orElse(""),
            failure);
      }
      requireCurrentFence(snapshot);
    } catch (RuntimeException | LinkageError failure) {
      markFailed("Rust quote synchronization failed");
      throw failure;
    }
  }

  /**
   * 返回当前 Rust observation。
   *
   * @return 权威 observation
   */
  public CashTradingObservationV1 observation() {
    requireOpen();
    requireOwnerThread();
    return cashSession.observation();
  }

  /** 返回与当前 live handle 同一权威的公司生命周期端口。 */
  public org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1
      companyLifecycleAuthority() {
    requireOwnerThread();
    requireOpen();
    return cashSession.companyLifecycleAuthority();
  }

  /**
   * 返回 Rust canonical snapshot，供持久化桥在 Save 回调中读取。
   *
   * @return 已验证 Rust 快照
   */
  public String canonicalSnapshotJson() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.snapshot().snapshotJson();
  }

  /**
   * 返回同一 sequence 下的核心与全部可选侧域快照，供保存桥原子组装 HISTORY。
   *
   * @return 已验证的统一 committed snapshot
   */
  public LiveRuntimeClientV1.SnapshotResultV1 committedSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.committedSnapshot();
  }

  /**
   * 判断恢复失败是否会在同一 Rust 与宿主市场状态对上重复发生。
   *
   * <p>跨代和不可对齐的陈旧快照只有在重新读档或重建运行时代际后才可能改变。调用方可据此停止 UI 周期重绑，避免反复解压、解析和创建必然失败的 native 会话。
   *
   * @param failure 恢复链抛出的失败
   * @return 失败原因属于当前会话终态时为 {@code true}
   */
  public static boolean isTerminalRecoveryFailure(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof RecoveryRejectedException) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  /**
   * 返回 Rust canonical 产品目录，供同一 Save 代际持久化。
   *
   * @return canonical 产品目录；尚未安装时为 {@code null}
   */
  public String canonicalProductCatalogJson() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productCatalog().map(value -> value.catalogJson()).orElse(null);
  }

  /**
   * 安装或替换当前交易权威的 canonical 产品目录。
   *
   * @param productCatalogJson canonical 产品目录
   * @return 强类型安装结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 installProductCatalog(
      String productCatalogJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.installProductCatalog(productCatalogJson);
  }

  /**
   * 把主线程 EconomyAPI 当前事实送入 Rust 增量产品目录。
   *
   * @param observationBodyJson 严格产品目录观测对象
   * @return 强类型观测更新结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 observeProductCatalog(
      String observationBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.observeProductCatalog(observationBodyJson);
  }

  /**
   * 把公司生命周期投影生成的指数定义送入 Rust 产品权威。
   *
   * @param replacementBodyJson 严格指数定义替换对象
   * @return 强类型替换结果
   */
  public LiveRuntimeClientV1.ProductCatalogMutationResultV1 replaceProductIndices(
      String replacementBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.replaceProductIndices(replacementBodyJson);
  }

  /**
   * 读取当前商品主力合约派生视图。
   *
   * @param policyJson 严格 canonical 商品合约周期策略
   * @return 目录存在时的强类型合约视图
   */
  public Optional<LiveRuntimeClientV1.CurrentCommodityContractsViewV1> currentCommodityContracts(
      String policyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.currentCommodityContracts(policyJson);
  }

  /**
   * 把主线程 EconomyAPI 商品公开报价送入 Rust 聚合。
   *
   * @param observationBodyJson 严格商品报价观测对象
   * @return 强类型报价更新结果
   */
  public LiveRuntimeClientV1.ProductQuoteMutationResultV1 observeProductQuotes(
      String observationBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.observeProductQuotes(observationBodyJson);
  }

  /**
   * 读取全部商品最新报价。
   *
   * @return 报价存在时的强类型视图
   */
  public Optional<LiveRuntimeClientV1.ProductQuotesViewV1> productQuotes() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuotes();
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
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuoteHistory(sourceModId, commodityId, historyDays);
  }

  /**
   * 返回 canonical 商品报价快照供同一 Save 代际持久化。
   *
   * @return canonical 商品报价快照；尚未产生报价时为 {@code null}
   */
  public String canonicalProductQuoteJson() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productQuoteSnapshot().map(value -> value.quoteJson()).orElse(null);
  }

  /**
   * 使用当前已提交股票报价读取产品目录指数水平。
   *
   * @return 产品目录存在时的强类型指数水平视图
   */
  public Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> productIndexLevels() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.productIndexLevels();
  }

  /** 读取指定标的的已认证官方日收盘历史。 */
  public LiveRuntimeClientV1.OfficialCloseHistoryViewV1 officialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.officialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
  }

  /** 预览玩家账户的商品 LONG 开仓。 */
  public LiveRuntimeClientV1.CommodityTradePreviewV1 previewCommodityOpen(
      String sourceModId, String commodityId, long quantityUnits) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.previewCommodityOpen(accountId, sourceModId, commodityId, quantityUnits);
  }

  /** 预览玩家账户的商品 LONG FIFO 平仓。 */
  public LiveRuntimeClientV1.CommodityTradePreviewV1 previewCommodityClose(
      String contractInstrumentId, long quantityUnits) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.previewCommodityClose(accountId, contractInstrumentId, quantityUnits);
  }

  /** 开立玩家账户的商品 LONG 全额现金仓位。 */
  public LiveRuntimeClientV1.CommodityTradeResultV1 openCommodityPosition(
      String requestId, String sourceModId, String commodityId, long quantityUnits) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.openCommodityPosition(
        requestId, accountId, sourceModId, commodityId, quantityUnits);
  }

  /** 按 FIFO 平掉玩家账户的商品 LONG 仓位。 */
  public LiveRuntimeClientV1.CommodityTradeResultV1 closeCommodityPosition(
      String requestId, String contractInstrumentId, long quantityUnits) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.closeCommodityPosition(
        requestId, accountId, contractInstrumentId, quantityUnits);
  }

  /** 使用当前 handle 报价标记商品合约。 */
  public LiveRuntimeClientV1.CommodityMarkResultV1 markCommodityContracts(
      java.util.List<String> contractInstrumentIds) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.markCommodityContracts(contractInstrumentIds);
  }

  /** 结算一个到期商品合约的全部账户。 */
  public LiveRuntimeClientV1.CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId) {
    requireTradingOpen();
    synchronizeCurrentQuotes();
    return cashSession.settleCommodityExpiry(requestId, contractInstrumentId);
  }

  /** 读取玩家账户商品 book，可按 contract 过滤。 */
  public LiveRuntimeClientV1.CommodityBookViewV1 commodityBook(String contractInstrumentId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.commodityBook(accountId, contractInstrumentId);
  }

  /**
   * 执行一条基金命令。
   *
   * @param commandBodyJson canonical 基金命令体
   * @return 强类型命令结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 executeFundCommand(String commandBodyJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.executeFundCommand(commandBodyJson);
  }

  /** 提交基金申购命令。 */
  public LiveRuntimeClientV1.FundCommandResultV1 submitFundSubscription(
      String fundId, String accountId, String clientRequestId, long amountMinorUnits) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "SUBMIT_ORDER");
    body.put("accountId", Objects.requireNonNull(accountId, "accountId"));
    body.put("fundId", Objects.requireNonNull(fundId, "fundId"));
    body.put("clientRequestId", Objects.requireNonNull(clientRequestId, "clientRequestId"));
    body.put("amountMinorUnits", Long.valueOf(amountMinorUnits));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /** 提交基金赎回命令。 */
  public LiveRuntimeClientV1.FundCommandResultV1 submitFundRedemption(
      String fundId, String accountId, String clientRequestId, long units) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "SUBMIT_ORDER");
    body.put("accountId", Objects.requireNonNull(accountId, "accountId"));
    body.put("fundId", Objects.requireNonNull(fundId, "fundId"));
    body.put("clientRequestId", Objects.requireNonNull(clientRequestId, "clientRequestId"));
    body.put("units", Long.valueOf(units));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /** 撤销基金订单。 */
  public LiveRuntimeClientV1.FundCommandResultV1 cancelFundOrder(
      String orderId, String reasonCode) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "CANCEL_ORDER");
    body.put("orderId", Objects.requireNonNull(orderId, "orderId"));
    body.put("reasonCode", Objects.requireNonNull(reasonCode, "reasonCode"));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /** 准备基金结算 intent，不提交账本或钱包。 */
  public LiveRuntimeClientV1.FundCommandResultV1 prepareFundSettlement(String orderId) {
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "PREPARE_SETTLEMENT");
    body.put("orderId", Objects.requireNonNull(orderId, "orderId"));
    return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
  }

  /**
   * 读取基金只读视图。
   *
   * @param orderId 可选订单过滤
   * @return 尚未注册基金时为空
   */
  public Optional<LiveRuntimeClientV1.FundViewV1> fundView(String orderId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.fundView(orderId);
  }

  /**
   * 返回 canonical 基金 runtime 快照。
   *
   * @return 尚未安装基金状态时为空
   */
  public Optional<LiveRuntimeClientV1.FundSnapshotViewV1> fundSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.fundRuntimeSnapshot();
  }

  /**
   * 返回 canonical 分红 runtime 快照。
   *
   * @return 尚未安装分红状态时为空
   */
  public Optional<LiveRuntimeClientV1.DividendSnapshotViewV1> dividendSnapshot() {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.dividendRuntimeSnapshot();
  }

  /**
   * 安装 HISTORY v6 中的 canonical 分红 runtime。
   *
   * @param runtimeJson canonical 分红 runtime 快照
   * @return 安装或未变化结果
   */
  public LiveRuntimeClientV1.DividendRuntimeMutationV1 installDividendRuntime(String runtimeJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    LiveRuntimeClientV1.DividendRuntimeMutationV1 result =
        cashSession.installDividendRuntimeSnapshot(runtimeJson);
    dividendRuntimeEnabled = true;
    return result;
  }

  /**
   * 初始化一个空分红 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceDay 初始服务日
   * @return 初始化结果
   */
  public LiveRuntimeClientV1.DividendRuntimeMutationV1 initializeDividendRuntime(
      String runtimeId, long serviceDay) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    return cashSession.initializeDividendRuntime(runtimeId, Long.valueOf(serviceDay));
  }

  /**
   * 安装 HISTORY v5 中的 canonical 基金 runtime。
   *
   * @param runtimeJson canonical 基金 runtime 快照
   * @return 安装或未变化结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 installFundRuntime(String runtimeJson) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "INSTALL_RUNTIME_SNAPSHOT");
    body.put("runtimeJson", Objects.requireNonNull(runtimeJson, "runtimeJson"));
    LiveRuntimeClientV1.FundCommandResultV1 result =
        executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
    fundRuntimeEnabled = true;
    return result;
  }

  /**
   * 用固定双产品定义和服务时钟初始化基金 runtime。
   *
   * @param runtimeId 稳定基金 runtime 身份
   * @return 初始化或未变化结果
   */
  public LiveRuntimeClientV1.FundCommandResultV1 initializeStage5FundRuntime(String runtimeId) {
    requireTradingOpen();
    requireOwnerThread();
    requireCurrentFence();
    Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
    body.put("kind", "INITIALIZE_STAGE5_RUNTIME");
    body.put("runtimeId", Objects.requireNonNull(runtimeId, "runtimeId"));
    FundClockPointV1 fundClock = fundClockPoint(cashSession.observation());
    body.put("serviceTick", Long.valueOf(fundClock.serviceTick()));
    body.put("serviceDay", Long.valueOf(fundClock.serviceDay()));
    body.put("indexId", COMPOSITE_INDEX_ID);
    body.put("moneyMarketPolicyId", MONEY_MARKET_POLICY_ID);
    LiveRuntimeClientV1.FundCommandResultV1 result =
        executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body));
    fundRuntimeEnabled = true;
    return result;
  }

  /** 生产 NAV 端口只读取已提交状态，并通过既有基金命令 ABI 写入认证 NAV。 */
  private final class ProductionFundNavPortV1 implements FundNavPortV1 {
    private final CashTradingObservationV1 expectedObservation;

    private ProductionFundNavPortV1(CashTradingObservationV1 expectedObservation) {
      this.expectedObservation = expectedObservation;
    }

    @Override
    public CompositeNavSourceV1 loadCompositeNav(long cutoffTick, long serviceDay) {
      Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> maybeLevels = productIndexLevels();
      if (!maybeLevels.isPresent()) {
        throw new IllegalStateException("composite index levels are unavailable");
      }
      return selectCompositeNavSource(
          maybeLevels.get(),
          expectedObservation.generationId().value(),
          serviceDay,
          expectedObservation.tick(),
          cutoffTick);
    }

    @Override
    public LiveRuntimeClientV1.MutationStatusV1 publishComposite(
        long cutoffTick, long publishedTick, CompositeNavSourceV1 source) {
      Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
      body.put("kind", "PUBLISH_NAV");
      body.put("fundId", "fund-composite-index-v1");
      body.put("cutoffTick", Long.valueOf(cutoffTick));
      body.put("publishedTick", Long.valueOf(publishedTick));
      body.put("navRaw", Long.valueOf(source.navRaw()));
      body.put("sourceKind", "COMPOSITE_INDEX_CLOSE");
      body.put("sourceIndexId", source.sourceIndexId());
      body.put("certifiedSnapshotId", source.certifiedSnapshotId());
      body.put("sourceVersion", source.sourceVersion());
      return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body)).status();
    }

    @Override
    public LiveRuntimeClientV1.MutationStatusV1 publishMoneyMarket(
        long cutoffTick, long publishedTick, long serviceDay, long navRaw) {
      Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
      body.put("kind", "PUBLISH_NAV");
      body.put("fundId", "fund-money-market-v1");
      body.put("cutoffTick", Long.valueOf(cutoffTick));
      body.put("publishedTick", Long.valueOf(publishedTick));
      body.put("navRaw", Long.valueOf(navRaw));
      body.put("sourceKind", "MONEY_MARKET_VALUATION");
      body.put("sourcePolicyId", MONEY_MARKET_POLICY_ID);
      body.put(
          "valuationId",
          MONEY_MARKET_POLICY_ID + "-d" + serviceDay + "-t" + cutoffTick + "-n" + navRaw);
      body.put("sourceVersion", MONEY_MARKET_NAV_SOURCE_VERSION);
      return executeFundCommand(LiveRuntimeClientV1.JsonWrite.write(body)).status();
    }
  }

  /** 截止窗口的 NAV 来源端口；测试可替换为纯内存实现。 */
  interface FundNavPortV1 {
    CompositeNavSourceV1 loadCompositeNav(long cutoffTick, long serviceDay);

    LiveRuntimeClientV1.MutationStatusV1 publishComposite(
        long cutoffTick, long publishedTick, CompositeNavSourceV1 source);

    LiveRuntimeClientV1.MutationStatusV1 publishMoneyMarket(
        long cutoffTick, long publishedTick, long serviceDay, long navRaw);
  }

  /** 从强类型指数视图选择唯一综合指数，并拒绝陈旧、缺失或重复来源。 */
  static CompositeNavSourceV1 selectCompositeNavSource(
      LiveRuntimeClientV1.ProductIndexLevelsViewV1 levels,
      String expectedGeneration,
      long expectedDay,
      long expectedTick,
      long cutoffTick) {
    Objects.requireNonNull(levels, "levels");
    String generation = requireText(expectedGeneration, "expectedGeneration");
    if (expectedDay < 0L || expectedTick < 0L || cutoffTick < 0L) {
      throw new IllegalArgumentException("composite index fence must be non-negative");
    }
    LiveRuntimeClientV1.ObservationV1 readObservation = levels.observation();
    if (!generation.equals(readObservation.generation().value())
        || expectedDay != readObservation.dayId()
        || expectedTick != readObservation.tick()
        || levels.gameDay() != expectedDay) {
      throw new IllegalStateException("composite index read crossed the fund clock fence");
    }
    LiveRuntimeClientV1.ProductIndexLevelViewV1 selected = null;
    for (LiveRuntimeClientV1.ProductIndexLevelViewV1 candidate : levels.indices()) {
      if (COMPOSITE_INDEX_ID.equals(candidate.indexId())) {
        if (selected != null) {
          throw new IllegalStateException("composite index identity is duplicated");
        }
        selected = candidate;
      }
    }
    if (selected == null
        || !"COMPOSITE".equals(selected.kind())
        || !"AVAILABLE".equals(selected.status())
        || selected.levelRaw() == null
        || selected.levelRaw().longValue() <= 0L
        || selected.levelRaw().longValue() > Price.MAX_RAW
        || !selected.missingComponentIds().isEmpty()) {
      throw new IllegalStateException("composite index is not a complete certified level");
    }
    String certifiedSnapshotId =
        "composite-close-v1-d" + expectedDay + "-t" + cutoffTick + "-" + levels.catalogStateHash();
    return new CompositeNavSourceV1(
        selected.levelRaw().longValue(),
        COMPOSITE_INDEX_ID,
        certifiedSnapshotId,
        COMPOSITE_NAV_SOURCE_VERSION);
  }

  /** 可验证的综合指数 NAV 来源字段。 */
  static final class CompositeNavSourceV1 {
    private final long navRaw;
    private final String sourceIndexId;
    private final String certifiedSnapshotId;
    private final String sourceVersion;

    CompositeNavSourceV1(
        long navRaw, String sourceIndexId, String certifiedSnapshotId, String sourceVersion) {
      if (navRaw <= 0L || navRaw > Price.MAX_RAW) {
        throw new IllegalArgumentException("composite NAV is outside the price domain");
      }
      this.navRaw = navRaw;
      this.sourceIndexId = requireText(sourceIndexId, "sourceIndexId");
      this.certifiedSnapshotId = requireText(certifiedSnapshotId, "certifiedSnapshotId");
      this.sourceVersion = requireText(sourceVersion, "sourceVersion");
    }

    long navRaw() {
      return navRaw;
    }

    String sourceIndexId() {
      return sourceIndexId;
    }

    String certifiedSnapshotId() {
      return certifiedSnapshotId;
    }

    String sourceVersion() {
      return sourceVersion;
    }
  }

  /**
   * 仅在冻结窗口截止点调度 NAV。
   *
   * <p>本地截止游标只用于避免同一进程在同一窗口重复读取行情；真正的幂等和冲突拒绝仍由 Rust runtime 的官方 NAV cursor 完成。恢复后重复发送相同 NAV 会得到
   * UNCHANGED。
   */
  static final class FundNavSchedulerV1 {
    private long lastCompositeCutoffTick = Long.MIN_VALUE;
    private long lastMoneyMarketCutoffTick = Long.MIN_VALUE;

    boolean publishIfDue(FundNavPortV1 port, long serviceTick, long serviceDay) {
      Objects.requireNonNull(port, "port");
      if (serviceTick < 0L
          || serviceDay < 0L
          || serviceTick / FUND_TICKS_PER_DAY != serviceDay
          || !isFundNavCutoffTick(serviceTick)) {
        return false;
      }

      boolean compositeDue = lastCompositeCutoffTick < serviceTick;
      boolean moneyMarketDue = lastMoneyMarketCutoffTick < serviceTick;
      if (!compositeDue && !moneyMarketDue) {
        return false;
      }

      CompositeNavSourceV1 composite = null;
      long moneyMarketNavRaw = 0L;
      if (compositeDue) {
        composite =
            Objects.requireNonNull(port.loadCompositeNav(serviceTick, serviceDay), "composite");
      }
      if (moneyMarketDue) {
        moneyMarketNavRaw = moneyMarketNavRaw(serviceDay);
      }

      if (compositeDue) {
        requireSuccessfulStatus(
            port.publishComposite(serviceTick, serviceTick, composite), "composite NAV publish");
        lastCompositeCutoffTick = serviceTick;
      }
      if (moneyMarketDue) {
        requireSuccessfulStatus(
            port.publishMoneyMarket(serviceTick, serviceTick, serviceDay, moneyMarketNavRaw),
            "money-market NAV publish");
        lastMoneyMarketCutoffTick = serviceTick;
      }
      return true;
    }

    private static void requireSuccessfulStatus(
        LiveRuntimeClientV1.MutationStatusV1 status, String operation) {
      Objects.requireNonNull(status, operation);
    }
  }

  /** 已校验的绝对基金服务时钟。 */
  private static final class FundClockPointV1 {
    private final long serviceTick;
    private final long serviceDay;

    private FundClockPointV1(long serviceTick, long serviceDay) {
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    private long serviceTick() {
      return serviceTick;
    }

    private long serviceDay() {
      return serviceDay;
    }
  }

  @Override
  public void close() {
    requireOwnerThread();
    if (closed) {
      return;
    }
    closed = true;
    cashSession.close();
  }

  /** 校验 Java 和 Rust 当前代际、日、tick 完全一致。 */
  private void requireCurrentFence() {
    requireCurrentFence(marketSource.readCommittedMarketQuotes());
  }

  /** 使用已捕获的轻量市场快照校验 Java 和 Rust 当前时钟。 */
  private void requireCurrentFence(CommittedMarketQuoteSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    FillStagedCommitMarketStateV1 current = snapshot.primary();
    CashTradingObservationV1 observation = cashSession.observation();
    if (!current.snapshot().generationId().equals(observation.generationId().value())
        || current.snapshot().dayId() != observation.dayId()
        || current.snapshot().tick() != observation.tick()) {
      throw new IllegalStateException("Java and Rust market clocks are not aligned");
    }
  }

  /** 返回并校验所有 Java lane 的当前市场时钟。 */
  private FillStagedCommitMarketStateV1 requireJavaCurrentMarket() {
    return marketSource.readCommittedMarketQuotes().primary();
  }

  /** 校验 Java 已提交状态恰好比 Rust 当前状态前进一步。 */
  private static void requireExpectedOneStepAdvance(
      FillStagedCommitMarketStateV1 javaCurrent, CashTradingObservationV1 rust) {
    long javaDay = javaCurrent.snapshot().dayId();
    long javaTick = javaCurrent.snapshot().tick();
    long rustDay = rust.dayId();
    long rustTick = rust.tick();
    long ticksPerDay = javaCurrent.dayState().ticksPerDay();
    boolean sameDayNextTick = javaDay == rustDay && javaTick == rustTick + 1L;
    boolean nextDayOpen = javaDay == rustDay + 1L && javaTick == 0L && rustTick == ticksPerDay - 1L;
    if (!sameDayNextTick && !nextDayOpen) {
      throw new IllegalStateException(
          "Java/Rust market advancement is not one exact tick: java="
              + javaDay
              + "/"
              + javaTick
              + " rust="
              + rustDay
              + "/"
              + rustTick);
    }
  }

  /** 安装不可逆失败锁。 */
  private void markFailed(String message) {
    if (failureDiagnostic == null) {
      failureDiagnostic = message;
    }
  }

  /** 要求 owner 线程。 */
  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          LiveRuntimeClientV1.THREAD_DIAGNOSTIC,
          "",
          "Rust trading authority is owner-thread only",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  /** 要求会话未关闭且没有不可逆失败锁。 */
  private void requireOpen() {
    requireOwnerThread();
    if (closed || cashSession.isClosed()) {
      throw new IllegalStateException("Rust trading authority is closed");
    }
    if (failureDiagnostic != null) {
      throw new IllegalStateException(failureDiagnostic);
    }
  }

  /** 要求普通交易入口可用，且没有等待 Java audit 闭包的终止。 */
  private void requireTradingOpen() {
    requireOpen();
    if (terminationAuditPending) {
      throw new IllegalStateException("NPC termination audit publication is pending");
    }
  }

  /** 校验非空文本身份。 */
  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }

  /** 同一状态对无法自行恢复的跨代或陈旧快照拒绝。 */
  static final class RecoveryRejectedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    RecoveryRejectedException(String message) {
      super(message);
    }

    RecoveryRejectedException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
