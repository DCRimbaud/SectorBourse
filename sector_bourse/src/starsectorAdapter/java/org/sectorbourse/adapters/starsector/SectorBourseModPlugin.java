/*
 * 职责：Starsector 生命周期组合根，绑定战役物理持久化 façade、运行时、保存桥和钱包 saga，并注册终端能力/时钟。
 * 线程：游戏 API、市场观察和保存回调只在战役主线程访问；跨静态入口只共享不可变状态或窄命令桥。
 * 持久化：保存先经过共享写门、恢复日志和 root-last 提交；未确认结果不得推进活动根或伪装成已保存代际。
 * 失败语义：命令级 native 拒绝只拒绝当前动作并保留 authority；传输、协议、恢复或发布状态不可证明时才锁定交易入口。
 * 已知风险：Rust submit 与宿主市场 tick 分属两个系统；时钟桥必须按严格一步顺序推进，不能把过期票据误判成桥接死亡。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketClockCatchUpV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketClockScript;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketPriceTransitionPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMonthlyDividendIncomeListenerV1;
import org.sectorbourse.adapters.starsector.market.StarsectorProductionPublicSignalPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorRuntimeCompositionIdentityPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustWalletLedgerPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeRuntimeLoaderV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCommittedStockRiskEvaluationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCommodityContractSettings;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCommodityQuoteObservationAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyCatalogRustRekeyPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyLifecycleAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyProductIndexAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorLedgerDigestPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorProductCatalogObservationAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventJournalV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventListenerLifecycleV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCompanyLifecycleObserver;
import org.sectorbourse.adapters.starsector.persistence.PersistentDataStateStoreDiagnosticsV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.persistence.StarsectorPersistentDataStateStore;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsRegistrar;
import org.sectorbourse.adapters.starsector.settings.StockOnlyProductScopeV1;
import org.sectorbourse.adapters.starsector.telemetry.MarketDatasetRecorderV1;
import org.sectorbourse.adapters.starsector.ui.RustClosingPriceHistoryPort;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitSettings;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletPort;
import org.sectorbourse.application.company.CompanyCatalogLifecycleMigrationV1;
import org.sectorbourse.bootstrap.runtime.CompanyCatalogIdentityMigrationTransactionV1;
import org.sectorbourse.bootstrap.runtime.CompanyCatalogMigrationUiLogic;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeSaveBridge;
import org.sectorbourse.bootstrap.runtime.MarketSealedMigrationTransactionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementStatusV1;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSagaResult;
import org.sectorbourse.diagnostics.DiagnosticCommandV1;
import org.sectorbourse.diagnostics.DiagnosticReportV1;
import org.sectorbourse.diagnostics.RuntimePersistenceStageV1;
import org.sectorbourse.modules.accounting.wallet.DurableWalletSagaJournal;
import org.sectorbourse.modules.accounting.wallet.WalletSagaService;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/**
 * Sector Bourse 的 Starsector 生命周期组合根。
 *
 * <p>在游戏主线程绑定当前战役的物理持久化 façade、运行时协调器、保存桥和可恢复钱包 saga，并注册终端能力、 市场时钟与延迟
 * bootstrap。交易只经窄命令入口进入活动运行时；保存先经过共享写门和 root-last 提交，未绑定、 未确认或过期 fence
 * 都原样转为诊断，不重试玩家可见动作，也不在失败时发布半状态。
 */
public final class SectorBourseModPlugin extends BaseModPlugin {
  /** 稳定模组标识。 */
  public static final String MOD_ID = "sector_bourse";

  /** 稳定终端能力标识。 */
  public static final String ABILITY_ID = "sxb_open_market";

  /** 游戏地图尚未绑定时的稳定诊断。 */
  public static final String PERSISTENCE_NOT_BOUND = "SXB-SAVE-NOT-BOUND";

  /** 游戏地图绑定抛出异常时的稳定诊断。 */
  public static final String PERSISTENCE_BINDING_FAILED = "SXB-SAVE-BINDING-FAILED";

  private static final Logger LOG = Global.getLogger(SectorBourseModPlugin.class);

  /** 当前应用内生命周期实例；只供玩家主动确认迁移后恢复同一运行时。 */
  private static volatile SectorBourseModPlugin activePlugin;

  /** 供 UI 读取的最新轻量持久化观察。 */
  private static volatile PersistenceStatusSummaryV1 persistenceStatus =
      PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND);

  /** 当前战役绑定的精确持久化适配器；未绑定时为 {@code null}。 */
  private static volatile StarsectorPersistentDataStateStore persistenceStateStore;

  /** 绑定到活动代际的实时运行时协调器；未绑定时为 {@code null}。 */
  private static volatile CoreSessionRuntimePersistenceCoordinator runtimePersistence;

  /** Rust 生产交易权威；未加载或迁移失败时为 {@code null}。 */
  private static volatile RustTradingAuthorityV1 rustTradingAuthority;

  private static final StarsectorProductCatalogObservationAdapterV1
      PRODUCT_CATALOG_OBSERVATION_ADAPTER = new StarsectorProductCatalogObservationAdapterV1();
  private static final StarsectorCommodityQuoteObservationAdapterV1
      COMMODITY_QUOTE_OBSERVATION_ADAPTER = new StarsectorCommodityQuoteObservationAdapterV1();
  private static volatile long lastProductCatalogObservationDay = Long.MIN_VALUE;
  private static volatile long lastProductCatalogObservationAttemptDay = Long.MIN_VALUE;
  private static volatile long lastProductQuoteObservationDay = Long.MIN_VALUE;
  private static volatile long lastProductQuoteObservationTick = Long.MIN_VALUE;
  private static volatile long lastFundServiceDeferredDay = Long.MIN_VALUE;

  /** 当前阶段只让股票链路参与运行时启动；非股票服务失败不得关闭股票权威。 */
  private static final boolean STOCK_ONLY_PRODUCT_SCOPE = StockOnlyProductScopeV1.enabled();

  /** 与运行时和物理 map façade 共用同一绑定的保存尝试桥；未绑定时为 {@code null}。 */
  private static volatile CoreSessionRuntimeSaveBridge runtimeSaveBridge;

  /** 与实时运行时同代的可恢复钱包 saga；未绑定时为 {@code null}。 */
  private static volatile WalletSagaService walletSaga;

  /** 下一次保存使用的活动代际元数据。 */
  private static volatile RootMetadata activeRootMetadata;

  /**
   * 当前战役加载的进程内身份。
   *
   * <p>仅用于可选保存/重载验收，区分终端重新打开与真正重载；绝不写入生产运行时或业务哈希。
   */
  private static volatile String campaignSessionId = "unloaded";

  /** UI 读取空 authority 时的重绑节流，避免每帧重建 native 会话。 */
  private static volatile long lastUiAuthorityRebindNanos = Long.MIN_VALUE;

  /** 当前战役状态对已被证明无法通过同一快照恢复时，禁止 UI 周期重绑。 */
  private static volatile boolean rustAuthorityRebindTerminal;

  /** 终态恢复失败只记录一次，避免 UI 刷新刷日志。 */
  private static volatile boolean rustAuthorityTerminalLogged;

  /** 新游戏引导是否正在等待玩家钱包出现。 */
  private volatile boolean freshBootstrapDeferred;

  /** 当前战役的离散 Campaign listener journal；不进入存档。 */
  private StarsectorCampaignEventJournalV1 campaignEventJournal;

  /** journal 所属 sector；切换战役时用于丢弃旧绑定。 */
  private SectorAPI campaignEventJournalSector;

  /** UI 时钟最近一次尝试跨日的游戏日，用于抑制失败日志刷屏。 */
  private static long lastUiDayOpenAttempt = Long.MIN_VALUE;

  /** 命令提交前最多执行的有界追赶轮数；每轮受 maximumCatchUpTicksPerFrame 限制。 */
  private static final int MAX_UI_COMMAND_CLOCK_ALIGNMENT_ROUNDS = 256;

  @Override
  public void onApplicationLoad() {
    rememberActivePlugin(this);
    beginCampaignSession();
    LunaSettingsRegistrar.register();
    SectorBourseDiagnosticLog.configureFromSettings();
    loadBundledNativeRuntime();
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-BOOT", "application loaded");
    LOG.info("[SXB] Sector Bourse adapter loaded.");
  }

  @Override
  public void onGameLoad(boolean newGame) {
    rememberActivePlugin(this);
    beginCampaignSession();
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-GAME-LOAD", "newGame=" + newGame);
    resetCampaignEventJournalBinding();
    ensureCampaignEventListener();
    ensureMonthlyDividendIncomeListener();
    bindPersistenceState();
    restoreRuntimeSession();
    ensureTerminalAbility();
    ensureMarketClockScript();
    ensureBootstrapRetryScript();
  }

  @Override
  public void onNewGameAfterEconomyLoad() {
    rememberActivePlugin(this);
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-GAME-LOAD", "new game after economy load");
    ensureCampaignEventListener();
    ensureMonthlyDividendIncomeListener();
    if (persistenceStateStore == null) {
      bindPersistenceState();
    }
    restoreRuntimeSession();
    ensureTerminalAbility();
    ensureMarketClockScript();
    ensureBootstrapRetryScript();
  }

  @Override
  public void onDevModeF8Reload() {
    rememberActivePlugin(this);
    SectorBourseDiagnosticLog.configureFromSettings();
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-RELOAD", "F8 reload");
    beginCampaignSession();
    resetCampaignEventJournalBinding();
    ensureCampaignEventListener();
    ensureMonthlyDividendIncomeListener();
    closeRuntimeSession();
    bindPersistenceState();
    restoreRuntimeSession();
    ensureTerminalAbility();
    ensureMarketClockScript();
    ensureBootstrapRetryScript();
  }

  private static void rememberActivePlugin(SectorBourseModPlugin plugin) {
    activePlugin = plugin;
  }

  @Override
  public void beforeGameSave() {
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-SAVE", "beforeGameSave");
    String diagnostic = saveRuntimeSession();
    observePersistenceState("BEFORE_SAVE", PersistenceSaveEventV1.BEFORE_SAVE, diagnostic);
  }

  @Override
  public void afterGameSave() {
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-SAVE", "afterGameSave");
    String diagnostic = recordAfterGameSave();
    observePersistenceState("AFTER_SAVE", PersistenceSaveEventV1.AFTER_SAVE_CALLBACK, diagnostic);
  }

  @Override
  public void onGameSaveFailed() {
    String diagnostic = recordGameSaveFailed("SXB-SAVE-CALLBACK-FAILED");
    observePersistenceState("SAVE_FAILED", PersistenceSaveEventV1.SAVE_FAILED, diagnostic);
  }

  @Override
  public void onEnabled(boolean wasEnabledBefore) {
    SectorBourseDiagnosticLog.developer(
        LOG, "SXB-DEV-ENABLED", "wasEnabledBefore=" + wasEnabledBefore);
    if (!wasEnabledBefore) {
      LOG.info("[SXB][SAVE] Sector Bourse was not enabled in this save before.");
    }
  }

  /** 返回供 UI 安全读取的最新持久化状态摘要。 */
  @SuppressFBWarnings(
      value = "MS_EXPOSE_REP",
      justification = "PersistenceStatusSummaryV1 is deeply immutable.")
  public static PersistenceStatusSummaryV1 persistenceStatus() {
    return persistenceStatus;
  }

  /**
   * 执行一条只读诊断命令。
   *
   * <p>游戏本体没有公开控制台注册接口；外部 Console Commands 适配器或离线测试可直接调用本入口。 check/inspect 返回脱敏报告，dump/export 原子写入
   * common 诊断目录，不修复或修改任何状态。
   */
  public static synchronized String executeDiagnosticCommand(String commandLine) {
    DiagnosticCommandV1 command = DiagnosticCommandV1.parse(commandLine);
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-DIAGNOSTIC", "command=" + command.id());
    if (command == DiagnosticCommandV1.HELP) {
      return DiagnosticCommandV1.usage();
    }
    LoadOutcome load = null;
    try {
      if (persistenceStateStore != null) {
        load = timedPersistenceLoad();
      }
    } catch (RuntimeException failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-DIAGNOSTIC-LOAD", "diagnostic command", failure);
    }
    String report = DiagnosticReportV1.render(command, persistenceStatus, load);
    if (!command.writesReport()) {
      return report;
    }
    String path = "sector_bourse/diagnostics/" + command.fileName();
    try {
      Global.getSettings().writeTextFileToCommon(path, report);
      return "SXB-DIAGNOSTIC-WRITTEN path=" + path;
    } catch (IOException | RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-DIAGNOSTIC-WRITE", path, failure);
      return "SXB-DIAGNOSTIC-WRITE-FAILED path=" + path;
    }
  }

  /**
   * 返回当前战役加载的进程内身份。
   *
   * <p>真正重载后值会变化，且有意不持久化为游戏状态，仅供可选的保存/重载验收使用。
   */
  public static String campaignSessionId() {
    return campaignSessionId;
  }

  /** 仅供插件内部市场时钟与持久化桥读取宿主市场源；UI 和命令不得调用。 */
  private static synchronized Optional<CoreSessionRuntime> runtimeMarketSource() {
    if (runtimePersistence == null) {
      return Optional.empty();
    }
    try {
      CoreSessionRuntime runtime = runtimePersistence.runtime();
      return runtime.isClosed() || !runtimePersistence.writesAllowed()
          ? Optional.empty()
          : Optional.of(runtime);
    } catch (RuntimeException | LinkageError exception) {
      return Optional.empty();
    }
  }

  /**
   * 返回当前战役冻结的开局总股本，供公司页和市值展示使用。
   *
   * <p>该值来自已提交开局配置或协调器为旧档证明的过渡配置，不读取当前 LunaLib 热配置。
   */
  public static synchronized OptionalLong campaignBootstrapSharesOutstandingUnits() {
    Optional<CampaignStartConfigurationV1> configuration = campaignStartConfiguration();
    return configuration.isPresent()
        ? OptionalLong.of(configuration.get().bootstrapSharesOutstandingUnits())
        : OptionalLong.empty();
  }

  /**
   * 返回当前战役的冻结开局配置只读快照。
   *
   * <p>估值区间、估值政策哈希和 bootstrap 股本均来自该快照，不读取中途可改的显示或杠杆配置。
   */
  public static synchronized Optional<CampaignStartConfigurationV1> campaignStartConfiguration() {
    if (runtimePersistence == null) {
      return Optional.empty();
    }
    try {
      return runtimePersistence.campaignStartConfiguration();
    } catch (RuntimeException | LinkageError failure) {
      return Optional.empty();
    }
  }

  /**
   * 返回默认交易 UI 使用的 Rust 权威组合会话。
   *
   * <p>该方法没有本地权威回退：原生 DLL、fence、报价或迁移失败时返回空，终端只能显示只读可用性或失败诊断，不能悄悄恢复第二套账本。
   *
   * @return 可写 Rust 组合会话；不可用时为空
   */
  public static synchronized Optional<TradingRuntimeSessionV1> tradingRuntimeSession() {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      if (rustAuthorityRebindTerminal) {
        if (!rustAuthorityTerminalLogged) {
          rustAuthorityTerminalLogged = true;
          SectorBourseDiagnosticLog.warn(
              LOG, "SXB-RUNTIME-AUTHORITY", "terminal-recovery-failure; reload required");
        }
        return Optional.empty();
      }
      long now = System.nanoTime();
      if (lastUiAuthorityRebindNanos == Long.MIN_VALUE
          || now - lastUiAuthorityRebindNanos >= 2_000_000_000L) {
        lastUiAuthorityRebindNanos = now;
        bindRustTradingAuthority();
        authority = rustTradingAuthority;
      }
      if (authority == null) {
        SectorBourseDiagnosticLog.warn(LOG, "SXB-RUNTIME-AUTHORITY", "authority-null");
        return Optional.empty();
      }
    }
    try {
      TradingRuntimeSessionV1 session = authority.tradingSession();
      if (session.isClosed()) {
        SectorBourseDiagnosticLog.warn(LOG, "SXB-RUNTIME-SESSION", "session-closed");
        return Optional.empty();
      }
      authority.observation();
      return Optional.of(session);
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-RUNTIME-SESSION-READ", "trading-session", failure);
      handleRustOrderCommandFailure(
          "[SXB][RUST] Rust trading session is unavailable; trading is fail-closed.", failure);
      return Optional.empty();
    }
  }

  /**
   * 读取当前 Stage 5 基金视图。
   *
   * @param orderId 可选订单过滤
   * @return Rust 基金视图；权威不可用时为空
   */
  public static synchronized Optional<LiveRuntimeClientV1.FundViewV1> fundView(String orderId) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return authority.fundView(orderId);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund view failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /**
   * 执行 canonical 基金命令。
   *
   * @param commandBody canonical 命令体
   * @return Rust 基金命令结果；权威不可用时为空
   */
  public static synchronized Optional<LiveRuntimeClientV1.FundCommandResultV1> executeFundCommand(
      String commandBody) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.executeFundCommand(commandBody));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund command failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 提交基金申购的窄组合根入口。 */
  public static synchronized Optional<LiveRuntimeClientV1.FundCommandResultV1>
      submitFundSubscription(
          String fundId, String accountId, String clientRequestId, long amountMinorUnits) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          authority.submitFundSubscription(fundId, accountId, clientRequestId, amountMinorUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund subscription failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 提交基金赎回的窄组合根入口。 */
  public static synchronized Optional<LiveRuntimeClientV1.FundCommandResultV1> submitFundRedemption(
      String fundId, String accountId, String clientRequestId, long units) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.submitFundRedemption(fundId, accountId, clientRequestId, units));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund redemption failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 撤销基金订单的窄组合根入口。 */
  public static synchronized Optional<LiveRuntimeClientV1.FundCommandResultV1> cancelFundOrder(
      String orderId, String reasonCode) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.cancelFundOrder(orderId, reasonCode));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund cancellation failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 准备基金结算 intent 的窄组合根入口；不会调用 MARK_SETTLED。 */
  public static synchronized Optional<LiveRuntimeClientV1.FundCommandResultV1>
      prepareFundSettlement(String orderId) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.prepareFundSettlement(orderId));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund settlement preparation failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /**
   * 在终端打开期间推进市场到战役时钟对应的 tick。
   *
   * <p>交互对话框会占用 Campaign 的脚本调度槽；UI 通过窄时钟端口复用相同的有界推进逻辑， 不直接读写市场或订单对象。
   */
  public static synchronized boolean advanceMarketClockForUi(long timestamp) {
    Optional<CoreSessionRuntime> runtimeOptional = runtimeMarketSource();
    if (!runtimeOptional.isPresent()) {
      return false;
    }
    CoreSessionRuntime runtime = runtimeOptional.get();
    Optional<FillStagedCommitMarketStateV1> currentOptional = runtime.currentMarketState();
    if (!currentOptional.isPresent()) {
      return false;
    }
    FillStagedCommitMarketStateV1 current = currentOptional.get();
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
    long gameDay = StarsectorCampaignTime.gameDay(clock);
    if (current.snapshot().dayId() != gameDay) {
      return advanceUiMarketToCampaignDay(runtime, current, gameDay);
    }
    int targetTick =
        StarsectorCampaignTime.tickForCalendar(clock, current.dayState().ticksPerDay());
    int maximum = StarsectorMarketRuntimeSettings.loadMaximumCatchUpTicksPerFrame();
    int advanced =
        StarsectorMarketClockCatchUpV1.advanceWithinDay(
            StarsectorMarketClockCatchUpV1.forRuntime(
                runtime, SectorBourseModPlugin::synchronizeRustAfterJavaAdvance),
            gameDay,
            targetTick,
            maximum);
    return advanced > 0;
  }

  /**
   * 市场命令提交前把宿主市场与 Rust 权威时钟链推进到当前战役日与 tick。
   *
   * <p>每轮仍使用配置的单帧上限，但命令不能在旧 tick 上继续执行，因此循环到对齐或达到总安全上限； 追不上时返回 false，由 UI 明确拒绝下单、撤单或清算。
   */
  public static synchronized boolean ensureMarketClockAlignedForUi(long timestamp) {
    for (int round = 0; round < MAX_UI_COMMAND_CLOCK_ALIGNMENT_ROUNDS; round++) {
      if (runtimeClockAlignedWithCampaignClock()) {
        return true;
      }
      if (!advanceMarketClockForUi(timestamp)) {
        return runtimeClockAlignedWithCampaignClock();
      }
    }
    return runtimeClockAlignedWithCampaignClock();
  }

  /** UI 打开期间执行闭市与下一日开盘，避免交互对话框占用脚本槽后市场永久停在最后 tick。 */
  private static boolean advanceUiMarketToCampaignDay(
      CoreSessionRuntime runtime, FillStagedCommitMarketStateV1 current, long campaignDay) {
    if (current.snapshot().dayId() > campaignDay) {
      if (lastUiDayOpenAttempt != campaignDay) {
        lastUiDayOpenAttempt = campaignDay;
        LOG.warn(
            "[SXB][CLOCK] Runtime market day "
                + current.snapshot().dayId()
                + " is ahead of campaign day "
                + campaignDay
                + "; refusing to rewind.");
      }
      return false;
    }
    try {
      StarsectorCompanyLifecycleObserver observer =
          new StarsectorCompanyLifecycleObserver(
              Global.getSector(), StarsectorCompanySettings.loadProjectionPolicy());
      int maximum = StarsectorMarketRuntimeSettings.loadMaximumCatchUpTicksPerFrame();
      int advanced =
          StarsectorMarketClockCatchUpV1.advanceToCampaignDay(
              StarsectorMarketClockCatchUpV1.forRuntime(
                  runtime, SectorBourseModPlugin::synchronizeRustAfterJavaAdvance),
              campaignDay,
              maximum,
              closedDay -> observer.observe(runtime, closedDay));
      Optional<FillStagedCommitMarketStateV1> latestOptional = runtime.currentMarketState();
      if (!latestOptional.isPresent()) {
        return false;
      }
      FillStagedCommitMarketStateV1 latest = latestOptional.get();
      boolean reachedCampaignDay = latest.snapshot().dayId() == campaignDay;
      boolean waitingForDayOpen =
          !reachedCampaignDay && latest.snapshot().tick() >= latest.dayState().ticksPerDay();
      if (waitingForDayOpen && lastUiDayOpenAttempt != campaignDay) {
        lastUiDayOpenAttempt = campaignDay;
        LOG.warn(
            "[SXB][CLOCK] UI clock closed market day "
                + latest.snapshot().dayId()
                + " but no validated next-day bundle reached campaign day "
                + campaignDay
                + ".");
      }
      if (reachedCampaignDay) {
        lastUiDayOpenAttempt = Long.MIN_VALUE;
      }
      return advanced > 0;
    } catch (RuntimeException | LinkageError failure) {
      if (lastUiDayOpenAttempt != campaignDay) {
        lastUiDayOpenAttempt = campaignDay;
        LOG.warn("[SXB][CLOCK] UI market day transition failed closed.", failure);
      }
      return false;
    }
  }

  /** 在活动代际可写时执行一次可恢复钱包命令；没有钱包会话时返回空。 */
  public static synchronized Optional<WalletSagaResult> executeWalletSaga(
      WalletSagaCommand command) {
    if (rustTradingAuthority == null) {
      return Optional.empty();
    }
    WalletSagaService service = walletSaga;
    return service == null || !writableRuntimeForWallet()
        ? Optional.<WalletSagaResult>empty()
        : Optional.of(service.execute(command));
  }

  /** 只读返回阻塞账户的钱包恢复项，不修改钱包或账本状态。 */
  public static synchronized WalletRecoverySnapshotV1 walletRecoverySnapshot() {
    if (rustTradingAuthority == null) {
      return WalletRecoverySnapshotV1.unavailable("rust-authority-unavailable");
    }
    WalletSagaService service = walletSaga;
    return service == null
        ? WalletRecoverySnapshotV1.unavailable("wallet-session-unavailable")
        : service.recoverySnapshot();
  }

  /** 使用原始幂等身份重试一个持久化钱包意图。 */
  public static synchronized Optional<WalletSagaResult> recoverWalletSaga(String walletIntentId) {
    if (rustTradingAuthority == null) {
      return Optional.empty();
    }
    WalletSagaService service = walletSaga;
    return service == null || !writableRuntimeForWallet()
        ? Optional.<WalletSagaResult>empty()
        : Optional.of(service.recover(walletIntentId));
  }

  /** 测试共享运行时持久化写门，不暴露 StateStore 细节。 */
  private static boolean writableRuntimeForWallet() {
    CoreSessionRuntimePersistenceCoordinator coordinator = runtimePersistence;
    if (coordinator == null) {
      return false;
    }
    try {
      return coordinator.writesAllowed();
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  // 游戏适配器只暴露窄命令桥，不把可变运行时内部交给对话框。每个命令仍必须经过 CoreSessionRuntime
  // 校验、变更屏障、staged commit 和恢复日志。

  /**
   * 把命令级 native 拒绝映射为订单原因；协议或传输错误不得伪装成业务拒绝。
   *
   * @return 可恢复原因；非命令级失败返回 null
   */
  private static OrderReasonCode recoverableOrderReason(Throwable failure) {
    if (!(failure instanceof LiveRuntimeClientException)) {
      return null;
    }
    LiveRuntimeClientException liveFailure = (LiveRuntimeClientException) failure;
    if (!liveFailure.isRecoverableCommandFailure()) {
      return null;
    }
    return liveFailure.orderReasonCode().orElse(null);
  }

  /** 命令级拒绝保留 authority；只有不可证明未发布状态的失败才关闭整个交易入口。 */
  private static OrderReasonCode handleRustOrderCommandFailure(String message, Throwable failure) {
    SectorBourseDiagnosticLog.warnWithReason(LOG, "SXB-ORDER-COMMAND", message, failure);
    OrderReasonCode reason = recoverableOrderReason(failure);
    if (reason == null) {
      disableRustTradingAuthority();
    }
    return reason;
  }

  /** 对活动运行时预览一条 UI 订单；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderPreviewV1> previewOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      OrderPreviewV1 preview = authority.preview(command);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-ORDER",
          "preview instrument="
              + command.instrumentId()
              + " type="
              + command.orderType().name()
              + " side="
              + command.side().name()
              + " qty="
              + command.requestedQuantity().units()
              + " available="
              + preview.available());
      return Optional.of(preview);
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure("[SXB][RUST] Order preview failed closed.", failure);
      return reason == null
          ? Optional.<OrderPreviewV1>empty()
          : Optional.of(new OrderPreviewV1(false, null, reason));
    }
  }

  /** 对活动运行时预览一条保证金多头订单；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderPreviewV1> previewMarginLongOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewMarginLong(command));
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure(
              "[SXB][RUST] Margin-long order preview failed closed.", failure);
      return reason == null
          ? Optional.<OrderPreviewV1>empty()
          : Optional.of(new OrderPreviewV1(false, null, reason));
    }
  }

  /** 对活动运行时预览一条股票空头开仓；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<StockShortPreviewV1> previewOpenShortOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewOpenShort(command));
    } catch (RuntimeException | LinkageError failure) {
      handleRustOrderCommandFailure("[SXB][RUST] Open-short preview failed closed.", failure);
      return Optional.empty();
    }
  }

  /** 对活动运行时预览一条股票空头买入回补；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderPreviewV1> previewCloseShortOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewCloseShort(command));
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure("[SXB][RUST] Short-cover preview failed closed.", failure);
      return reason == null
          ? Optional.<OrderPreviewV1>empty()
          : Optional.of(new OrderPreviewV1(false, null, reason));
    }
  }

  /** 提交一条 UI 订单到 Rust 权威；成交由后续已提交市场 tick 执行。 */
  public static synchronized Optional<OrderResultV1> submitAndExecuteOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      OrderResultV1 result = authority.submit(command);
      refreshRustAuthoritySnapshotCache(authority);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-ORDER",
          "submit execution="
              + executionId
              + " instrument="
              + command.instrumentId()
              + " type="
              + command.orderType().name()
              + " status="
              + result.status().name());
      return Optional.of(result);
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure("[SXB][RUST] Order submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 提交一条保证金多头订单到 Rust 权威；成交由后续已提交市场 tick 执行。 */
  public static synchronized Optional<OrderResultV1> submitMarginLongOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      OrderResultV1 result = authority.submitMarginLong(command);
      refreshRustAuthoritySnapshotCache(authority);
      return Optional.of(result);
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure(
              "[SXB][RUST] Margin-long order submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 提交一条股票空头开仓订单到 Rust 权威；成交由后续已提交市场 tick 执行。 */
  public static synchronized Optional<OrderResultV1> submitOpenShortOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      OrderResultV1 result = authority.submitOpenShort(command);
      refreshRustAuthoritySnapshotCache(authority);
      return Optional.of(result);
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure(
              "[SXB][RUST] Open-short submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 提交一条股票空头买入回补订单到 Rust 权威。 */
  public static synchronized Optional<OrderResultV1> submitCloseShortOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      OrderResultV1 result = authority.submitCloseShort(command);
      refreshRustAuthoritySnapshotCache(authority);
      return Optional.of(result);
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure(
              "[SXB][RUST] Short-cover submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 召回活动账户的借券合同；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeClientV1.BorrowRecallResultV1> recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Borrow recall failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 执行已到期召回合同的强制买券；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeClientV1.BuyInResultV1> executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.executeBuyIn(accountId, borrowId, evidenceHash, executionTick));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Forced buy-in failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 为一个活动借券合同计提当前游戏日费用；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeClientV1.BorrowFeeAccrualResultV1> accrueBorrowFee(
      String accountId, String borrowId, long gameDay) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.accrueBorrowFee(accountId, borrowId, gameDay));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Borrow-fee accrual failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 使用自由现金偿还无担保债务；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeClientV1.DebtRepaymentResultV1> repayDebt(
      String accountId, Money amount, String idempotencyKey) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.repayDebt(accountId, amount, idempotencyKey));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Debt repayment failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 预览玩家账户商品 LONG 开仓；失败关闭 authority，不返回乐观预览。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityTradePreviewV1>
      previewCommodityOpen(String sourceModId, String commodityId, long quantityUnits) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewCommodityOpen(sourceModId, commodityId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity-open preview failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 预览玩家账户商品 LONG FIFO 平仓；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityTradePreviewV1>
      previewCommodityClose(String contractInstrumentId, long quantityUnits) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewCommodityClose(contractInstrumentId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity-close preview failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 提交玩家账户商品 LONG 开仓；价格和合约由 Rust 权威报价派生。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityTradeResultV1>
      openCommodityPosition(
          String requestId, String sourceModId, String commodityId, long quantityUnits) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          authority.openCommodityPosition(requestId, sourceModId, commodityId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity open failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 提交玩家账户商品 LONG FIFO 平仓；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityTradeResultV1>
      closeCommodityPosition(String requestId, String contractInstrumentId, long quantityUnits) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          authority.closeCommodityPosition(requestId, contractInstrumentId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity close failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 使用当前已提交报价标记玩家持有商品合约；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityMarkResultV1>
      markCommodityContracts(List<String> contractInstrumentIds) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.markCommodityContracts(contractInstrumentIds));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity mark failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 结算一个到期商品合约；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityExpiryResultV1>
      settleCommodityExpiry(String requestId, String contractInstrumentId) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.settleCommodityExpiry(requestId, contractInstrumentId));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity expiry settlement failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 读取活动玩家账户的商品 book；只允许当前绑定账户。 */
  public static synchronized Optional<LiveRuntimeClientV1.CommodityBookViewV1> readCommodityBook(
      String accountId, String contractInstrumentId) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null || !StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID.equals(accountId)) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.commodityBook(contractInstrumentId));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity book read failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  /** 对活动运行时取消一条 UI 订单；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderResultV1> cancelOrder(OrderCancelCommandV1 command) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      OrderResultV1 result = authority.cancel(command);
      refreshRustAuthoritySnapshotCache(authority);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-ORDER",
          "cancel order=" + command.orderId() + " status=" + result.status().name());
      return Optional.of(result);
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure("[SXB][RUST] Order cancellation failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 对活动运行时执行一次 NPC 终止结算；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<TerminationSettlementResultV1> settleNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.settleNpcTermination(accountId, instrumentId, idempotencyKey));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] NPC termination failed closed.", failure);
      disableRustTradingAuthority();
      return Optional.empty();
    }
  }

  private static synchronized void setPersistenceStatus(PersistenceStatusSummaryV1 status) {
    persistenceStatus = status;
  }

  /** 从当前 Mod 目录加载并探测唯一 Rust 生产 DLL。 */
  private void loadBundledNativeRuntime() {
    try {
      ModSpecAPI mod = Global.getSettings().getModManager().getModSpec(MOD_ID);
      if (mod == null) {
        LOG.warn("[SXB][RUST] ModSpec is unavailable; bundled native runtime was not loaded.");
        return;
      }
      org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge.ProbeResult
          result = SectorBourseNativeRuntimeLoaderV1.loadBundled(mod.getPath());
      if (result.available()) {
        SectorBourseDiagnosticLog.developer(
            LOG,
            "SXB-DEV-NATIVE-LOAD",
            "available abi=" + result.abiVersion() + " path=" + result.library().orElse("unknown"));
        LOG.info(
            "[SXB][RUST] Bundled native runtime loaded: abi="
                + result.abiVersion()
                + " path="
                + result.library().orElse("unknown"));
      } else {
        LOG.warn("[SXB][RUST] Bundled native runtime unavailable: " + result.diagnosticCode());
      }
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-NATIVE-LOAD", "bundled native runtime", failure);
    }
  }

  /** 从活动宿主市场投影创建一个新的 Rust 写权威。 */
  private static synchronized void bindRustTradingAuthority() {
    if (rustAuthorityRebindTerminal) {
      return;
    }
    disableRustTradingAuthority();
    if (runtimePersistence == null) {
      return;
    }
    RustTradingAuthorityV1 authority = null;
    try {
      CoreSessionRuntime runtime = runtimePersistence.runtime();
      String savedSnapshot = runtimePersistence.rustLiveSnapshotText();
      String savedProductCatalog = runtimePersistence.rustProductCatalogText();
      String savedProductQuotes = runtimePersistence.rustProductQuoteText();
      String savedFundBook = runtimePersistence.rustFundBookText();
      String savedFundRuntime = runtimePersistence.rustFundRuntimeText();
      String savedDividendRuntime = runtimePersistence.rustDividendRuntimeText();
      if (!STOCK_ONLY_PRODUCT_SCOPE && savedFundBook != null) {
        throw new IllegalStateException(
            "HISTORY v4 FundBook is read-only and cannot replace the fund runtime");
      }
      CompanyCatalogV1 companyCatalog = CompanyCatalogSettings.load();
      CompanyLifecycleSnapshotV1 expectedCompany = runtime.companyLifecycle().captureSnapshot();
      String companySnapshotJson =
          StarsectorCompanyLifecycleAuthorityV1.encodeSnapshot(expectedCompany);
      String companyCatalogJson =
          StarsectorCompanyLifecycleAuthorityV1.encodeCatalog(companyCatalog);
      if (savedSnapshot == null) {
        authority =
            RustTradingAuthorityV1.initialize(
                runtime,
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                savedProductCatalog,
                savedProductQuotes);
        authority.companyLifecycleAuthority().installSnapshot(expectedCompany, companyCatalog);
      } else {
        authority =
            RustTradingAuthorityV1.restore(
                runtime,
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                savedSnapshot,
                savedProductCatalog,
                savedProductQuotes,
                savedFundRuntime,
                savedDividendRuntime,
                companySnapshotJson,
                companyCatalogJson);
      }
      runtime.bindCompanyLifecycleAuthority(authority.companyLifecycleAuthority());
      CompanyLifecycleSnapshotV1 actualCompany = runtime.companyLifecycle().captureSnapshot();
      if (!actualCompany.equals(expectedCompany)) {
        throw new IllegalStateException(
            "restored company lifecycle snapshot differs from persisted canonical state");
      }
      adoptRustTradingAuthority(authority, savedFundRuntime, savedDividendRuntime);
    } catch (RuntimeException | LinkageError failure) {
      if (authority != null) {
        try {
          authority.close();
        } catch (RuntimeException | LinkageError closeFailure) {
          failure.addSuppressed(closeFailure);
        }
      }
      rustTradingAuthority = null;
      rustAuthorityRebindTerminal = RustTradingAuthorityV1.isTerminalRecoveryFailure(failure);
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-NATIVE-AUTHORITY", "production Rust authority", failure);
    }
  }

  /** 激活已经创建但尚未接入插件回调的 Rust 权威。 */
  private static synchronized void adoptRustTradingAuthority(
      RustTradingAuthorityV1 authority, String savedFundRuntime, String savedDividendRuntime) {
    Objects.requireNonNull(authority, "authority");
    CoreSessionRuntime runtime = runtimePersistence.runtime();
    try {
      rustTradingAuthority = authority;
      refreshRustAuthoritySnapshotCache(authority);
      runtime.bindClosingPriceHistorySource(
          new RustClosingPriceHistoryPort(
              SectorBourseModPlugin::tradingRuntimeSession, runtime.mutationBarrier()));
      if (!STOCK_ONLY_PRODUCT_SCOPE) {
        refreshRustProductCatalog(authority);
        refreshRustProductQuotes(authority);
        if (rustClockAlignedWithCampaignClock(authority)) {
          authority.processCommodityDayEndAfterQuoteRefresh(
              Math.max(-1L, authority.observation().dayId() - 1L));
          initializeRustOptionalServicesIfReady(authority, savedFundRuntime, savedDividendRuntime);
        }
      }
      LOG.info(
          "[SXB][RUST] Production trading authority bound: generation="
              + authority.observation().generationId().value()
              + " day="
              + authority.observation().dayId()
              + " tick="
              + authority.observation().tick());
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-AUTHORITY",
          "bound generation="
              + authority.observation().generationId().value()
              + " day="
              + authority.observation().dayId()
              + " tick="
              + authority.observation().tick());
    } catch (RuntimeException | LinkageError failure) {
      disableRustTradingAuthority();
      throw failure;
    }
  }

  /** 在宿主市场 tick 提交后同步 Rust 时钟；失败后禁用全部后续交易。 */
  private static synchronized void synchronizeRustAfterJavaAdvance(CoreSessionRuntime runtime) {
    MarketDatasetRecorderV1.recordAfterMarketAdvance(runtime);
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    if (authority == null) {
      return;
    }
    try {
      long previousDay = authority.observation().dayId();
      authority.afterJavaMarketAdvanced();
      boolean alignedWithCampaignClock = rustClockAlignedWithCampaignClock(authority);
      if (!STOCK_ONLY_PRODUCT_SCOPE && alignedWithCampaignClock) {
        refreshRustProductCatalog(authority);
        refreshRustProductQuotes(authority);
      }
      if (!STOCK_ONLY_PRODUCT_SCOPE
          && alignedWithCampaignClock
          && rustTradingAuthority == authority) {
        authority.processCommodityDayEndAfterQuoteRefresh(previousDay);
        initializeRustOptionalServicesIfReady(
            authority,
            runtimePersistence.rustFundRuntimeText(),
            runtimePersistence.rustDividendRuntimeText());
      }
      if (alignedWithCampaignClock && rustTradingAuthority == authority) {
        refreshRustAuthoritySnapshotCache(authority);
      }
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-NATIVE-CLOCK", "market clock synchronization", failure);
      disableRustTradingAuthority();
    }
  }

  /** 关闭并清空 Rust 写权威；任何失败都不回退到本地写入。 */
  private static synchronized void disableRustTradingAuthority() {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    rustTradingAuthority = null;
    lastProductCatalogObservationDay = Long.MIN_VALUE;
    lastProductCatalogObservationAttemptDay = Long.MIN_VALUE;
    lastProductQuoteObservationDay = Long.MIN_VALUE;
    lastProductQuoteObservationTick = Long.MIN_VALUE;
    lastFundServiceDeferredDay = Long.MIN_VALUE;
    if (authority == null) {
      return;
    }
    try {
      authority.close();
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-NATIVE-CLOSE", "Rust authority close", failure);
    }
  }

  /**
   * 将当前 Rust live canonical snapshot 绑定到同一活动代际的保存请求。
   *
   * <p>保存前必须能读取该证据；没有 Rust 权威时禁止写入，避免用旧账户投影覆盖 Rust 权威存档状态。
   */
  private static synchronized void captureRustAuthoritySnapshotForPersistence() {
    RustTradingAuthorityV1 authority = rustTradingAuthority;
    CoreSessionRuntimePersistenceCoordinator coordinator = runtimePersistence;
    if (authority == null || coordinator == null) {
      throw new IllegalStateException("Rust authority snapshot is unavailable for save");
    }
    bindRustAuthoritySnapshot(authority, coordinator);
  }

  private static void refreshRustAuthoritySnapshotCache(RustTradingAuthorityV1 authority) {
    CoreSessionRuntimePersistenceCoordinator coordinator = runtimePersistence;
    if (authority == null || coordinator == null || rustTradingAuthority != authority) {
      return;
    }
    try {
      bindRustAuthoritySnapshot(authority, coordinator);
    } catch (RuntimeException | LinkageError failure) {
      // 保存前仍会重新读取并强制校验完整快照；内存缓存失败不关闭可验证的活 authority。
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-NATIVE-SNAPSHOT", "cache live Rust snapshot", failure);
    }
  }

  private static void bindRustAuthoritySnapshot(
      RustTradingAuthorityV1 authority, CoreSessionRuntimePersistenceCoordinator coordinator) {
    LiveRuntimeClientV1.SnapshotResultV1 committed = authority.committedSnapshot();
    String fundRuntime =
        STOCK_ONLY_PRODUCT_SCOPE
            ? coordinator.rustFundRuntimeText()
            : committed.fundRuntimeJson().orElse(null);
    String dividendRuntime =
        STOCK_ONLY_PRODUCT_SCOPE
            ? coordinator.rustDividendRuntimeText()
            : committed.dividendRuntimeJson().orElse(null);
    String productCatalog =
        STOCK_ONLY_PRODUCT_SCOPE
            ? coordinator.rustProductCatalogText()
            : committed.productCatalogJson().orElse(null);
    String productQuotes =
        STOCK_ONLY_PRODUCT_SCOPE
            ? coordinator.rustProductQuoteText()
            : committed.productQuoteJson().orElse(null);
    String fundBook = STOCK_ONLY_PRODUCT_SCOPE ? coordinator.rustFundBookText() : null;
    coordinator.bindRustLiveState(
        committed.snapshotJson(),
        productCatalog,
        productQuotes,
        fundBook,
        fundRuntime,
        dividendRuntime);
  }

  /** 每个游戏日最多向 Rust 提交一次完整 EconomyAPI 商品观测。 */
  private static synchronized void refreshRustProductCatalog(RustTradingAuthorityV1 authority) {
    if (authority == null || Global.getSector() == null) {
      return;
    }
    try {
      long day = authority.observation().dayId();
      if (Global.getSector().getClock() == null
          || day != StarsectorCampaignTime.gameDay(Global.getSector().getClock())) {
        return;
      }
      if (day <= lastProductCatalogObservationDay
          || day <= lastProductCatalogObservationAttemptDay) {
        return;
      }
      lastProductCatalogObservationAttemptDay = day;
      String previousCatalog = authority.canonicalProductCatalogJson();
      boolean catalogAvailable = previousCatalog != null;
      try {
        String body =
            PRODUCT_CATALOG_OBSERVATION_ADAPTER.observe(Global.getSector(), previousCatalog, day);
        authority.observeProductCatalog(body);
        lastProductCatalogObservationDay = day;
        catalogAvailable = true;
      } catch (RuntimeException | LinkageError failure) {
        LOG.warn("[SXB][PRODUCT] EconomyAPI product catalog refresh failed.", failure);
      }
      if (catalogAvailable) {
        try {
          refreshRustProductIndices(authority);
          validateRustCommodityContractView(authority);
          validateRustProductIndexLevels(authority);
        } catch (RuntimeException | LinkageError failure) {
          LOG.warn("[SXB][PRODUCT] Product definition or contract view refresh failed.", failure);
        }
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][PRODUCT] Product catalog refresh gate failed.", failure);
    }
  }

  /** 把当前已提交公司生命周期定义同步到 Rust 产品目录，规范哈希仍由 Rust 独占计算。 */
  private static void refreshRustProductIndices(RustTradingAuthorityV1 authority) {
    CoreSessionRuntimePersistenceCoordinator coordinator = runtimePersistence;
    if (coordinator == null) {
      return;
    }
    List<CompanyLifecycleStateV1> companies = coordinator.runtime().companyLifecycle().all();
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(StarsectorProductIndexSettings.loadPolicy());
    authority.replaceProductIndices(adapter.replacementBody(companies));
  }

  /** 读取并记录当前商品合约派生视图；关闭商品合约开关时完全跳过。 */
  private static void validateRustCommodityContractView(RustTradingAuthorityV1 authority) {
    if (!StarsectorCommodityContractSettings.enabled()) {
      return;
    }
    Optional<LiveRuntimeClientV1.CurrentCommodityContractsViewV1> view =
        authority.currentCommodityContracts(StarsectorCommodityContractSettings.loadPolicyJson());
    if (view.isPresent()) {
      LOG.info(
          "[SXB][CONTRACT] Current commodity contracts derived: count="
              + view.get().contracts().size()
              + " catalogStateHash="
              + view.get().catalogStateHash());
    }
  }

  /** 读取并记录由已提交股票报价计算的指数水平。 */
  private static void validateRustProductIndexLevels(RustTradingAuthorityV1 authority) {
    Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> view = authority.productIndexLevels();
    if (view.isPresent()) {
      LOG.info(
          "[SXB][INDEX] Product index levels evaluated: count="
              + view.get().indices().size()
              + " day="
              + view.get().gameDay()
              + " catalogStateHash="
              + view.get().catalogStateHash());
    }
  }

  /**
   * 仅在商品目录和报价都可认证后初始化基金与分红。
   *
   * <p>产品数据尚未就绪时基金 NAV 无法计算，但股票账户仍可保存。延迟状态按游戏日 记录一次，后续 tick 在目录恢复后自动补做初始化，不把可选产品服务伪装成已启用。
   */
  private static void initializeRustOptionalServicesIfReady(
      RustTradingAuthorityV1 authority, String savedFundRuntime, String savedDividendRuntime) {
    if (authority.canonicalProductCatalogJson() == null
        || authority.canonicalProductQuoteJson() == null) {
      long day = authority.observation().dayId();
      if (day > lastFundServiceDeferredDay) {
        lastFundServiceDeferredDay = day;
        LOG.warn(
            "[SXB][FUND] Fund and dividend initialization deferred until product catalog and "
                + "quotes are available: day="
                + day);
      }
      return;
    }
    String runtimeId = authority.observation().generationId().value();
    if (!authority.fundSnapshot().isPresent()) {
      initializeRustFundState(authority, savedFundRuntime, runtimeId);
    }
    if (!authority.dividendSnapshot().isPresent()) {
      initializeRustDividendState(authority, savedDividendRuntime, runtimeId);
    }
  }

  /** 恢复或创建 Stage 5 基金 runtime。 */
  private static void initializeRustFundState(
      RustTradingAuthorityV1 authority, String savedFundRuntime, String runtimeId) {
    try {
      LiveRuntimeClientV1.FundCommandResultV1 result =
          savedFundRuntime != null
              ? authority.installFundRuntime(savedFundRuntime)
              : authority.initializeStage5FundRuntime(runtimeId + "-fund-runtime-v1");
      LOG.info(
          "[SXB][FUND] Stage 5 fund state initialized: status="
              + result.status()
              + " stateHash="
              + (result.runtimeStateHash() == null
                  ? "legacy:" + result.bookStateHash()
                  : result.runtimeStateHash()));
      authority.synchronizeFundStateAfterRuntimeReady();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund state initialization failed closed.", failure);
      disableRustTradingAuthority();
      throw failure;
    }
  }

  /** 恢复或创建 NPC 分红 runtime；旧 v5 存档在首次读取后获得空 runtime。 */
  private static void initializeRustDividendState(
      RustTradingAuthorityV1 authority, String savedDividendRuntime, String runtimeId) {
    try {
      LiveRuntimeClientV1.DividendRuntimeMutationV1 result =
          savedDividendRuntime != null
              ? authority.installDividendRuntime(savedDividendRuntime)
              : authority.initializeDividendRuntime(
                  runtimeId + "-dividend-runtime-v1", authority.observation().dayId());
      LOG.info(
          "[SXB][DIVIDEND] NPC dividend state initialized: status="
              + result.status()
              + " stateHash="
              + result.runtimeStateHash());
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][DIVIDEND] Dividend state initialization failed closed.", failure);
      disableRustTradingAuthority();
      throw failure;
    }
  }

  /**
   * 每个已对齐的 Rust 与宿主市场 tick 最多提交一次商品公开报价。
   *
   * <p>报价必须绑定当前 canonical 产品目录；读取失败或目录尚未安装时保留旧报价，不生成空值。
   */
  private static synchronized void refreshRustProductQuotes(RustTradingAuthorityV1 authority) {
    if (authority == null || Global.getSector() == null) {
      return;
    }
    try {
      if (!rustClockAlignedWithCampaignClock(authority)) {
        return;
      }
      long day = authority.observation().dayId();
      long tick = authority.observation().tick();
      if (day == lastProductQuoteObservationDay && tick == lastProductQuoteObservationTick) {
        return;
      }
      String catalog = authority.canonicalProductCatalogJson();
      if (catalog == null) {
        return;
      }
      String body =
          COMMODITY_QUOTE_OBSERVATION_ADAPTER.observe(Global.getSector(), catalog, day, tick);
      LiveRuntimeClientV1.ProductQuoteMutationResultV1 result =
          authority.observeProductQuotes(body);
      lastProductQuoteObservationDay = day;
      lastProductQuoteObservationTick = tick;
      LOG.info(
          "[SXB][PRODUCT] Commodity quotes synchronized: day="
              + day
              + " tick="
              + tick
              + " changed="
              + result.changedCount()
              + " matched="
              + result.matchedCount()
              + " stateHash="
              + result.quoteStateHash());
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][PRODUCT] Commodity quote refresh failed closed.", failure);
      disableRustTradingAuthority();
    }
  }

  /** 仅当 Rust 主时钟已追平 Campaign 日与日历 tick 时才读取官方补充产品观察。 */
  private static boolean rustClockAlignedWithCampaignClock(RustTradingAuthorityV1 authority) {
    if (authority == null || Global.getSector() == null || Global.getSector().getClock() == null) {
      return false;
    }
    CoreSessionRuntimePersistenceCoordinator coordinator = runtimePersistence;
    if (coordinator == null) {
      return false;
    }
    Optional<FillStagedCommitMarketStateV1> current = coordinator.runtime().currentMarketState();
    if (!current.isPresent()) {
      return false;
    }
    long campaignDay = StarsectorCampaignTime.gameDay(Global.getSector().getClock());
    int campaignTick =
        StarsectorCampaignTime.tickForCalendar(
            Global.getSector().getClock(), current.get().dayState().ticksPerDay());
    CashTradingObservationV1 observation = authority.observation();
    return observation.dayId() == campaignDay && observation.tick() == campaignTick;
  }

  /** Java 已提交市场状态是否与当前 Campaign 日及日历 tick 完全一致。 */
  private static boolean runtimeClockAlignedWithCampaignClock() {
    Optional<CoreSessionRuntime> runtimeOptional = runtimeMarketSource();
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
    if (!runtimeOptional.isPresent() || clock == null) {
      return false;
    }
    Optional<FillStagedCommitMarketStateV1> current = runtimeOptional.get().currentMarketState();
    if (!current.isPresent()) {
      return false;
    }
    long campaignDay = StarsectorCampaignTime.gameDay(clock);
    int campaignTick =
        StarsectorCampaignTime.tickForCalendar(clock, current.get().dayState().ticksPerDay());
    return current.get().snapshot().dayId() == campaignDay
        && current.get().snapshot().tick() == campaignTick;
  }

  private static void beginCampaignSession() {
    campaignSessionId = UUID.randomUUID().toString();
    lastUiAuthorityRebindNanos = Long.MIN_VALUE;
    rustAuthorityRebindTerminal = false;
    rustAuthorityTerminalLogged = false;
  }

  /** 建立唯一 Campaign listener，并在重复 game load 或 F8 reload 后重绑当前 journal。 */
  private void ensureCampaignEventListener() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      campaignEventJournal = null;
      campaignEventJournalSector = null;
      return;
    }
    if (campaignEventJournal == null || campaignEventJournalSector != sector) {
      campaignEventJournal = new StarsectorCampaignEventJournalV1();
      campaignEventJournalSector = sector;
    }
    try {
      StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1 result =
          StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(sector, campaignEventJournal);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-CAMPAIGN-LISTENER",
          "result="
              + result.name()
              + ";journalCapacity="
              + StarsectorCampaignEventJournalV1.DEFAULT_CAPACITY);
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-CAMPAIGN-LISTENER-REGISTER", "campaign listener", failure);
    }
  }

  /** 丢弃旧战役 journal；已持久 listener 会在下一次 ensure 时重绑。 */
  private void resetCampaignEventJournalBinding() {
    campaignEventJournal = null;
    campaignEventJournalSector = null;
  }

  /** 注册一次原版经济月末收入监听；实例只读取当前活动运行时，不持有旧缺口。 */
  private static void ensureMonthlyDividendIncomeListener() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return;
    }
    try {
      ListenerManagerAPI manager = sector.getListenerManager();
      if (manager != null
          && !manager.hasListenerOfClass(StarsectorMonthlyDividendIncomeListenerV1.class)) {
        manager.addListener(new StarsectorMonthlyDividendIncomeListenerV1());
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][DIVIDEND] Monthly dividend listener could not be registered.", failure);
    }
  }

  private void bindPersistenceState() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      persistenceStateStore = null;
      setPersistenceStatus(
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND)
              .withSaveEvent(PersistenceSaveEventV1.NOT_OBSERVED, null));
      return;
    }
    try {
      persistenceStateStore = new StarsectorPersistentDataStateStore(sector);
      observePersistenceState("GAME_LOAD", PersistenceSaveEventV1.NOT_OBSERVED, null);
    } catch (RuntimeException | LinkageError failure) {
      persistenceStateStore = null;
      setPersistenceStatus(
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_BINDING_FAILED)
              .withSaveEvent(PersistenceSaveEventV1.NOT_OBSERVED, null));
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-SAVE-BINDING-FAILED", "persistent-data binding", failure);
    }
  }

  private void observePersistenceState(
      String event, PersistenceSaveEventV1 saveEvent, String saveEventDiagnostic) {
    if (persistenceStateStore == null) {
      setPersistenceStatus(
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND)
              .withSaveEvent(saveEvent, saveEventDiagnostic));
      return;
    }
    try {
      LoadOutcome outcome = timedPersistenceLoad();
      PersistentDataStateStoreDiagnosticsV1 diagnostics = persistenceStateStore.diagnostics();
      PersistenceStatusSummaryV1 observed =
          PersistenceStatusSummaryV1.bound(
                  outcome,
                  diagnostics.mapIdentityStable(),
                  diagnostics.physicalMultiKeyAtomicityProven(),
                  hasWritableRuntimeSession())
              .withSaveEvent(saveEvent, saveEventDiagnostic);
      setPersistenceStatus(observed);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-PERSISTENCE",
          "event="
              + event
              + " status="
              + observed.statusCode()
              + " generation="
              + observed.generationId().orElse("none")
              + " rootSequence="
              + (observed.rootCommitSequence().isPresent()
                  ? Long.toString(observed.rootCommitSequence().getAsLong())
                  : "none"));
      LOG.info(
          "[SXB][SAVE] event="
              + event
              + " status="
              + observed.statusCode()
              + " generation="
              + observed.generationId().orElse("none")
              + " rootSequence="
              + (observed.rootCommitSequence().isPresent()
                  ? Long.toString(observed.rootCommitSequence().getAsLong())
                  : "none")
              + " diagnostic="
              + observed.diagnosticCode().orElse("none")
              + " saveEvent="
              + observed.saveEvent().name()
              + " saveEventDiagnostic="
              + observed.saveEventDiagnosticCode().orElse("none")
              + " physicalAtomicityProven=false");
    } catch (RuntimeException | LinkageError failure) {
      setPersistenceStatus(
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_BINDING_FAILED)
              .withSaveEvent(saveEvent, saveEventDiagnostic));
      SectorBourseDiagnosticLog.warn(LOG, "SXB-SAVE-OBSERVE-FAILED", event, failure);
    }
  }

  /**
   * 关闭旧会话后从已加载根恢复运行时。
   *
   * <p>NEW 状态会等待玩家钱包后创建新 generation；已有根必须同时提供 selected part 和 root，否则不绑定。
   * 任一步失败都关闭本次会话并清空桥，绝不保留半恢复的旧对象。
   */
  private void restoreRuntimeSession() {
    closeRuntimeSession();
    ensureCampaignEventListener();
    freshBootstrapDeferred = false;
    if (persistenceStateStore == null) {
      return;
    }
    try {
      LoadOutcome loaded = timedPersistenceLoad();
      if (loaded.status() == LoadStatus.NEW) {
        if (!playerWalletReady()) {
          freshBootstrapDeferred = true;
          LOG.info("[SXB][SAVE] Fresh runtime bootstrap deferred until the player wallet exists.");
          return;
        }
        long bootstrapStartedNanos = System.nanoTime();
        StarsectorFreshSessionBootstrap.FreshBootstrapResultV1 fresh;
        try {
          fresh =
              StarsectorFreshSessionBootstrap.create(
                  Global.getSector(),
                  persistenceStateStore,
                  new StarsectorProductionPublicSignalPortV1(campaignEventJournal));
        } finally {
          recordPersistenceStage(
              RuntimePersistenceStageV1.BOOTSTRAP, System.nanoTime() - bootstrapStartedNanos);
        }
        runtimePersistence = fresh.coordinator();
        LoadOutcome created = timedPersistenceLoad();
        activeRootMetadata =
            created
                .root()
                .orElseThrow(() -> new IllegalStateException("fresh root is unavailable"))
                .metadata();
        runtimeSaveBridge =
            CoreSessionRuntimeSaveBridge.attach(
                runtimePersistence, persistenceStateStore, campaignSessionId);
        adoptRustTradingAuthority(fresh.authority(), null, null);
        bindWalletSession();
        freshBootstrapDeferred = false;
        observePersistenceState("RUNTIME_READY", PersistenceSaveEventV1.NOT_OBSERVED, null);
        LOG.info(
            "[SXB][SAVE] Fresh runtime session created: generation="
                + created.selectedGeneration().get().generationId().value());
        return;
      }
      if (loaded.selectedPartTexts().isEmpty() || !loaded.root().isPresent()) {
        LOG.info(
            "[SXB][SAVE] Runtime session not restored: status="
                + loaded.status().name()
                + " diagnostic="
                + loaded.diagnosticCode().orElse("none"));
        return;
      }
      long restoreStartedNanos = System.nanoTime();
      GenerationId restoredRuntimeGeneration;
      try {
        CompanyCatalogV1 activeCompanyCatalog = CompanyCatalogSettings.load();
        Optional<CompanyCatalogMigrationPlanV1> companyMigrationPlan =
            CompanyCatalogIdentityMigrationTransactionV1.previewPending(
                loaded, activeCompanyCatalog);
        boolean deferSealedMarketUpgrade = false;
        if (companyMigrationPlan.isPresent()) {
          CompanyCatalogMigrationPlanV1 plan = companyMigrationPlan.get();
          int sourceMarketVersion =
              CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(loaded.selectedPartTexts());
          if (sourceMarketVersion >= 1 && sourceMarketVersion <= 4) {
            observePersistenceState(
                "COMPANY_CATALOG_MIGRATION_REQUIRED", PersistenceSaveEventV1.NOT_OBSERVED, null);
            LOG.warn(
                "[SXB][SAVE] Legacy company catalog migration requires manual confirmation before "
                    + "MARKET sealing; companies="
                    + plan.items().size()
                    + " missingCatalogEntries="
                    + (plan.hasMissingCatalogEntry() ? "present" : "none")
                    + " sourceMarketVersion="
                    + sourceMarketVersion);
            return;
          }
          if (sourceMarketVersion == 5) {
            LOG.warn(
                "[SXB][SAVE] Company catalog migration cannot rewrite legacy identities "
                    + "inside sealed MARKET v5 without archive provenance.");
          }
        }
        if (!deferSealedMarketUpgrade) {
          MarketSealedMigrationTransactionV1.UpgradeResultV1 marketUpgrade =
              MarketSealedMigrationTransactionV1.upgradeIfNeeded(
                  persistenceStateStore,
                  loaded,
                  CoreSessionRuntimePersistenceCoordinator.PRODUCTION_RETAINED_STATES_PER_LANE,
                  "market-v5-upgrade");
          loaded = marketUpgrade.loadOutcome();
          if (marketUpgrade.migrated()) {
            LOG.info(
                "[SXB][SAVE] Legacy MARKET upgraded to sealed v5: sourceVersion="
                    + marketUpgrade.sourceMarketEncodingVersion()
                    + " targetVersion="
                    + marketUpgrade.targetMarketEncodingVersion()
                    + " attempt="
                    + marketUpgrade.migration().get().saveResult().attemptId());
          }
        }
        SectorBourseJournalSnapshotV1 restoredJournal =
            SectorBourseJournalCodec.decode(
                loaded.selectedPartTexts().get(GenerationDomain.JOURNAL));
        boolean legacyJournal = !restoredJournal.campaignStartConfiguration().isPresent();
        CampaignStartConfigurationV1 campaignStartConfiguration;
        if (restoredJournal.campaignStartConfiguration().isPresent()) {
          campaignStartConfiguration = restoredJournal.campaignStartConfiguration().get();
        } else {
          campaignStartConfiguration =
              StarsectorCampaignStartSettings.inferLegacy(loaded.selectedPartTexts());
        }
        if (legacyJournal) {
          LOG.warn(
              "[SXB][SAVE] Legacy journal has no frozen campaign-start configuration; "
                  + "using snapshot cadence/lot and current startup policy once, "
                  + "then persisting v5 on the next successful save.");
        }
        restoredRuntimeGeneration =
            CoreSessionRuntimePersistenceCoordinator.runtimeGeneration(
                persistenceStateStore, loaded);
        runtimePersistence =
            CoreSessionRuntimePersistenceCoordinator.restore(
                persistenceStateStore,
                loaded,
                StockRiskPolicyV1.currentRetailDefault(),
                StarsectorCommittedStockRiskEvaluationPortV1.INSTANCE,
                new StarsectorMarketDayOpenSource(
                    Global.getSector(),
                    restoredRuntimeGeneration,
                    campaignStartConfiguration,
                    new StarsectorProductionPublicSignalPortV1(campaignEventJournal)),
                StarsectorOrderSettings.loadCapacityPolicy(),
                activeCompanyCatalog,
                legacyJournal ? campaignStartConfiguration : null,
                StarsectorMarketPriceTransitionPortV1.INSTANCE,
                StarsectorIndustryDisruptionValuationPortV1.INSTANCE,
                StarsectorLedgerDigestPortV1.INSTANCE,
                StarsectorRuntimeCompositionIdentityPortV1.INSTANCE);
      } finally {
        recordPersistenceStage(
            RuntimePersistenceStageV1.RUNTIME_RESTORE, System.nanoTime() - restoreStartedNanos);
      }
      LoadOutcome settled = timedPersistenceLoad();
      activeRootMetadata = settled.root().get().metadata();
      runtimeSaveBridge =
          CoreSessionRuntimeSaveBridge.attach(
              runtimePersistence, persistenceStateStore, campaignSessionId);
      bindRustTradingAuthority();
      bindWalletSession();
      freshBootstrapDeferred = false;
      observePersistenceState("RUNTIME_READY", PersistenceSaveEventV1.NOT_OBSERVED, null);
      LOG.info(
          "[SXB][SAVE] Runtime session restored: generation="
              + restoredRuntimeGeneration.value()
              + " storeGeneration="
              + loaded.selectedGeneration().get().generationId().value());
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-RESTORE",
          "restored generation="
              + restoredRuntimeGeneration.value()
              + ";storeGeneration="
              + loaded.selectedGeneration().get().generationId().value());
    } catch (RuntimeException | LinkageError failure) {
      freshBootstrapDeferred = false;
      closeRuntimeSession();
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-SAVE-RESTORE-FAILED", "runtime session restore", failure);
    }
  }

  /**
   * 返回玩家可读的公司目录迁移预览；只读，不改变 StateStore 或活动运行时。
   *
   * @param locale 当前终端 locale，仅用于目标公司显示名
   * @return 不可变预览；绑定或读取失败时返回不可用状态
   */
  public static synchronized CompanyCatalogMigrationUiPort.PreviewV1
      previewCompanyCatalogMigrationForUi(String locale) {
    if (persistenceStateStore == null) {
      return unavailableCompanyCatalogMigrationPreview();
    }
    try {
      LoadOutcome loaded = timedPersistenceLoad();
      return CompanyCatalogMigrationUiLogic.inspect(loaded, CompanyCatalogSettings.load(), locale);
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-COMPANY-MIGRATION-PREVIEW", "company catalog migration preview", failure);
      return unavailableCompanyCatalogMigrationPreview();
    }
  }

  /**
   * 玩家确认公司目录迁移，并在成功后恢复同一 Campaign 的运行时。
   *
   * <p>确认前重新生成预览并比较预览令牌；缺失目录条目、已 sealed v5 的旧身份、运行时仍占用 或摘要变化都不发布。保存确认后才恢复运行时；恢复失败与写入失败分别报告。
   */
  public static synchronized CompanyCatalogMigrationUiPort.ResultV1
      confirmCompanyCatalogMigrationForUi(String confirmationToken) {
    if (confirmationToken == null || confirmationToken.trim().isEmpty()) {
      return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.PLAN_CHANGED);
    }
    if (persistenceStateStore == null) {
      return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE);
    }
    try {
      LoadOutcome loaded = timedPersistenceLoad();
      CompanyCatalogV1 catalog = CompanyCatalogSettings.load();
      Optional<CompanyCatalogMigrationPlanV1> planOptional =
          CompanyCatalogIdentityMigrationTransactionV1.previewPending(loaded, catalog);
      if (!planOptional.isPresent()) {
        return new CompanyCatalogMigrationUiPort.ResultV1(
            false,
            hasWritableRuntimeSession(),
            CompanyCatalogMigrationUiPort.FailureV1.NOT_PENDING,
            0,
            0);
      }
      CompanyCatalogMigrationPlanV1 plan = planOptional.get();
      CompanyCatalogMigrationUiPort.PreviewV1 preview =
          CompanyCatalogMigrationUiLogic.inspectPlan(loaded, plan, catalog, "en-US");
      if (preview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED) {
        return companyCatalogMigrationFailure(failureForBlock(preview.blockReason()));
      }
      if (preview.state() == CompanyCatalogMigrationUiPort.StateV1.UNAVAILABLE) {
        return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE);
      }
      if (preview.state() == CompanyCatalogMigrationUiPort.StateV1.NONE) {
        return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.NOT_PENDING);
      }
      if (!preview.confirmationToken().equals(confirmationToken.trim())) {
        return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.PLAN_CHANGED);
      }
      if (runtimePersistence != null) {
        return companyCatalogMigrationFailure(
            CompanyCatalogMigrationUiPort.FailureV1.RUNTIME_ACTIVE);
      }
      CompanyCatalogIdentityMigrationTransactionV1.ResultV1 applied;
      try {
        StarsectorCompanyCatalogRustRekeyPortV1 rustPorts =
            new StarsectorCompanyCatalogRustRekeyPortV1();
        CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort = rustPorts;
        StarsectorRuntimeCompositionIdentityPortV1 runtimeCompositionPort =
            StarsectorRuntimeCompositionIdentityPortV1.INSTANCE;
        applied =
            CompanyCatalogIdentityMigrationTransactionV1.applyWithRustRekey(
                persistenceStateStore,
                plan,
                "company-catalog-v39-manual-upgrade",
                rustPorts,
                lifecycleMigrationPort,
                runtimeCompositionPort);
      } catch (RuntimeException | LinkageError failure) {
        SectorBourseDiagnosticLog.warn(
            LOG, "SXB-COMPANY-MIGRATION-APPLY", "company catalog migration apply", failure);
        return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.APPLY_FAILED);
      }
      if (!applied.saveResult().confirmed()) {
        LOG.warn(
            "[SXB][SAVE] Manual company catalog migration was not confirmed: phase="
                + applied.saveResult().phase().name()
                + " diagnostic="
                + applied.saveResult().diagnosticCode().orElse("none"));
        return companyCatalogMigrationFailure(
            CompanyCatalogMigrationUiPort.FailureV1.SAVE_NOT_CONFIRMED);
      }
      SectorBourseModPlugin plugin = activePlugin;
      if (plugin != null) {
        plugin.restoreRuntimeSession();
      }
      boolean runtimeReady = hasWritableRuntimeSession();
      LOG.info(
          "[SXB][SAVE] Manual company catalog migration confirmed: companies="
              + applied.migration().remappedCompanies()
              + " instruments="
              + applied.migration().remappedInstruments()
              + " runtimeReady="
              + runtimeReady);
      return new CompanyCatalogMigrationUiPort.ResultV1(
          true,
          runtimeReady,
          runtimeReady
              ? CompanyCatalogMigrationUiPort.FailureV1.NONE
              : CompanyCatalogMigrationUiPort.FailureV1.RUNTIME_NOT_RESTORED,
          applied.migration().remappedCompanies(),
          applied.migration().remappedInstruments());
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-COMPANY-MIGRATION-CONFIRM", "company catalog migration confirm", failure);
      return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE);
    }
  }

  private static CompanyCatalogMigrationUiPort.PreviewV1
      unavailableCompanyCatalogMigrationPreview() {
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

  private static CompanyCatalogMigrationUiPort.ResultV1 companyCatalogMigrationFailure(
      CompanyCatalogMigrationUiPort.FailureV1 failure) {
    return new CompanyCatalogMigrationUiPort.ResultV1(
        false, hasWritableRuntimeSession(), failure, 0, 0);
  }

  private static CompanyCatalogMigrationUiPort.FailureV1 failureForBlock(
      CompanyCatalogMigrationUiPort.BlockReasonV1 reason) {
    switch (reason) {
      case CATALOG_ENTRY_MISSING:
        return CompanyCatalogMigrationUiPort.FailureV1.CATALOG_ENTRY_MISSING;
      case SEALED_ARCHIVE:
        return CompanyCatalogMigrationUiPort.FailureV1.SEALED_ARCHIVE;
      case UNSUPPORTED_SOURCE:
        return CompanyCatalogMigrationUiPort.FailureV1.UNSUPPORTED_SOURCE;
      case NONE:
      default:
        return CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE;
    }
  }

  /**
   * 在当前游戏日元数据下执行 before-save 写门。
   *
   * <p>只有 {@link SaveAttemptResult#confirmed()} 才推进活动根元数据；未确认、无运行时或异常都返回稳定诊断， 不把尝试当作已保存代际。
   */
  private String saveRuntimeSession() {
    if (runtimePersistence == null || runtimeSaveBridge == null || activeRootMetadata == null) {
      LOG.info("[SXB][SAVE] Runtime session save skipped: no writable runtime.");
      return "SXB-SAVE-NO-RUNTIME";
    }
    long saveStartedNanos = System.nanoTime();
    try {
      captureRustAuthoritySnapshotForPersistence();
      RootMetadata metadata = metadataForCurrentGameDay(activeRootMetadata);
      SaveAttemptResult result =
          runtimeSaveBridge.beforeGameSave(metadata, SaveWriteModeV1.ORDINARY, null);
      if (result.confirmed()) {
        activeRootMetadata = metadata;
        LOG.info(
            "[SXB][SAVE] Runtime session saved: attempt="
                + result.attemptId()
                + " root="
                + result.observedRootCommitId().get().value());
        return null;
      } else {
        SectorBourseDiagnosticLog.warn(
            LOG,
            "SXB-SAVE-NOT-CONFIRMED",
            result.phase().name() + "/" + result.diagnosticCode().orElse("none"));
        return result.diagnosticCode().orElse("SXB-SAVE-" + result.phase().name());
      }
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-SAVE-RUNTIME-FAILED", "before game save", failure);
      return "SXB-SAVE-RUNTIME-FAILED";
    } finally {
      recordPersistenceStage(RuntimePersistenceStageV1.SAVE, System.nanoTime() - saveStartedNanos);
    }
  }

  private String recordAfterGameSave() {
    CoreSessionRuntimeSaveBridge bridge = runtimeSaveBridge;
    if (bridge == null) {
      return "SXB-SAVE-NO-ATTEMPT";
    }
    try {
      return settlementDiagnostic(bridge.afterGameSave());
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-SAVE-CALLBACK-EVIDENCE", "after game save", failure);
      return "SXB-SAVE-CALLBACK-EVIDENCE";
    }
  }

  private String recordGameSaveFailed(String failureCode) {
    CoreSessionRuntimeSaveBridge bridge = runtimeSaveBridge;
    if (bridge == null) {
      return "SXB-SAVE-NO-ATTEMPT";
    }
    try {
      return settlementDiagnostic(bridge.onGameSaveFailed(failureCode));
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-SAVE-CALLBACK-FAILED", failureCode, failure);
      return "SXB-SAVE-CALLBACK-EVIDENCE";
    }
  }

  private static String settlementDiagnostic(SaveAttemptSettlementResultV1 result) {
    if (result.status() == SaveAttemptSettlementStatusV1.APPLIED
        || result.status() == SaveAttemptSettlementStatusV1.REPLAYED) {
      return null;
    }
    return result.diagnosticCode().orElse("SXB-SAVE-" + result.status().name());
  }

  private static RootMetadata metadataForCurrentGameDay(RootMetadata source) {
    long gameDay = 0L;
    SectorAPI sector = Global.getSector();
    if (sector != null && sector.getClock() != null) {
      gameDay = StarsectorCampaignTime.gameDay(sector.getClock());
    }
    return new RootMetadata(
        source.producerModVersion(),
        source.lineageId(),
        source.branchId(),
        source.openingBasisId().orElse(null),
        source.extensionSchema(),
        source.compatibility(),
        source.riskPolicy(),
        source.economySample(),
        source.diagnosticsSummary(),
        gameDay);
  }

  private static boolean hasWritableRuntimeSession() {
    CoreSessionRuntimePersistenceCoordinator coordinator = runtimePersistence;
    if (coordinator == null) {
      return false;
    }
    try {
      return coordinator.writesAllowed();
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private static boolean playerWalletReady() {
    SectorAPI sector = Global.getSector();
    return sector != null
        && sector.getPlayerFleet() != null
        && sector.getPlayerFleet().getCargo() != null
        && sector.getPlayerFleet().getCargo().getCredits() != null;
  }

  private void ensureBootstrapRetryScript() {
    if (!freshBootstrapDeferred) {
      return;
    }
    SectorAPI sector = Global.getSector();
    if (sector == null || sector.hasTransientScript(StarsectorBootstrapRetryScript.class)) {
      return;
    }
    sector.addTransientScript(new StarsectorBootstrapRetryScript(this::retryDeferredBootstrap));
    LOG.info("[SXB][SAVE] Deferred fresh runtime bootstrap retry registered.");
  }

  private boolean retryDeferredBootstrap() {
    if (!freshBootstrapDeferred) {
      return true;
    }
    if (runtimePersistence != null) {
      freshBootstrapDeferred = false;
      return true;
    }
    if (!playerWalletReady()) {
      return false;
    }
    restoreRuntimeSession();
    if (runtimePersistence != null) {
      ensureTerminalAbility();
      ensureMarketClockScript();
      return true;
    }
    return !freshBootstrapDeferred;
  }

  private void closeRuntimeSession() {
    disableRustTradingAuthority();
    clearWalletSession();
    runtimeSaveBridge = null;
    if (runtimePersistence != null) {
      runtimePersistence.close();
      runtimePersistence = null;
    }
    activeRootMetadata = null;
  }

  private static synchronized void clearWalletSession() {
    walletSaga = null;
  }

  private static synchronized void bindWalletSession() {
    walletSaga = null;
    if (rustTradingAuthority == null
        || runtimePersistence == null
        || activeRootMetadata == null
        || Global.getSector() == null) {
      return;
    }
    try {
      SectorBourseJournalSnapshotV1 journal = runtimePersistence.journalSnapshot();
      OpeningBalanceIntentJournalSnapshotV1 openingSnapshot = journal.openingBalance();
      String accountId = StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID;
      DurableWalletSagaJournal durableJournal =
          new DurableWalletSagaJournal(
              journal.walletJournal(), SectorBourseModPlugin::checkpointWalletJournal);
      runtimePersistence.bindJournalTextProvider(
          () ->
              SectorBourseJournalCodec.encode(
                  new SectorBourseJournalSnapshotV1(openingSnapshot, durableJournal.snapshot())));
      walletSaga =
          new WalletSagaService(
              new StarsectorWalletPort(
                  Global.getSector(), accountId, StarsectorWalletCreditLimitSettings.load()),
              durableJournal,
              new RustWalletLedgerPortV1(rustTradingAuthority.cashSession()),
              rustTradingAuthority.walletObligationsPort(),
              accountId);
      SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-WALLET", "bound account=" + accountId);
      LOG.info("[SXB][WALLET] Recoverable wallet saga bound to the active runtime.");
    } catch (RuntimeException | LinkageError failure) {
      walletSaga = null;
      LOG.warn("[SXB][WALLET] Wallet saga binding failed.", failure);
    }
  }

  /** 将钱包 saga 日志 checkpoint 到同一活动根；未绑定或未确认时向 saga 抛出失败。 */
  private static synchronized void checkpointWalletJournal(
      WalletSagaJournalSnapshotV1 snapshot, WalletPersistenceScopeV1 scope)
      throws WalletSagaPortException {
    CoreSessionRuntimeSaveBridge bridge = runtimeSaveBridge;
    RootMetadata metadata = activeRootMetadata;
    if (bridge == null || metadata == null) {
      throw new WalletSagaPortException("No writable runtime is bound for wallet checkpointing");
    }
    long startedNanos = System.nanoTime();
    try {
      RootMetadata currentMetadata = metadataForCurrentGameDay(metadata);
      SaveAttemptResult result = bridge.checkpointWalletJournal(snapshot, currentMetadata, scope);
      if (!result.confirmed()) {
        LOG.warn(
            "[SXB][WALLET] Journal checkpoint rejected phase="
                + result.phase().name()
                + " diagnostic="
                + result.diagnosticCode().orElse("none")
                + " attempt="
                + result.attemptId());
        throw new WalletSagaPortException(
            "Wallet journal checkpoint was not confirmed: "
                + result.phase().name()
                + " "
                + result.diagnosticCode().orElse("no diagnostic"));
      }
      activeRootMetadata = currentMetadata;
      LOG.info(
          "[SXB][WALLET] checkpoint scope="
              + scope.name()
              + " elapsedMs="
              + elapsedMillis(startedNanos)
              + " attempt="
              + result.attemptId());
    } catch (WalletSagaPortException exception) {
      LOG.warn(
          "[SXB][WALLET] Journal checkpoint failed closed scope="
              + scope.name()
              + " elapsedMs="
              + elapsedMillis(startedNanos),
          exception);
      throw exception;
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "[SXB][WALLET] Journal checkpoint failed unexpectedly scope="
              + scope.name()
              + " elapsedMs="
              + elapsedMillis(startedNanos),
          failure);
      throw new WalletSagaPortException("Wallet journal checkpoint failed", failure);
    } finally {
      recordPersistenceStage(
          RuntimePersistenceStageV1.WALLET_CHECKPOINT, System.nanoTime() - startedNanos);
    }
  }

  private static LoadOutcome timedPersistenceLoad() {
    long startedNanos = System.nanoTime();
    try {
      return persistenceStateStore.load();
    } finally {
      recordPersistenceStage(
          RuntimePersistenceStageV1.STATE_LOAD, System.nanoTime() - startedNanos);
    }
  }

  private static void recordPersistenceStage(RuntimePersistenceStageV1 stage, long elapsedNanos) {
    try {
      RuntimePerformanceTelemetryV1.recordPersistenceStage(stage, Math.max(0L, elapsedNanos));
    } catch (RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][PERF] persistence timing telemetry failed.", failure);
    }
  }

  private static long elapsedMillis(long startedNanos) {
    return (System.nanoTime() - startedNanos) / 1_000_000L;
  }

  private static void ensureTerminalAbility() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return;
    }
    if (sector.getPlayerFleet() == null) {
      LOG.info("[SXB] Terminal ability registration deferred until the player fleet exists.");
      return;
    }
    if (sector.getCharacterData() == null) {
      LOG.info("[SXB] Terminal ability registration deferred until character data exists.");
      return;
    }
    try {
      AbilitySpecAPI spec = Global.getSettings().getAbilitySpec(ABILITY_ID);
      if (spec == null) {
        LOG.warn("[SXB] Ability spec is missing: " + ABILITY_ID);
        return;
      }
      CharacterDataAPI characterData = sector.getCharacterData();
      Set<String> abilities = characterData.getAbilities();
      if (abilities == null) {
        LOG.warn("[SXB] Character ability set is unavailable.");
        return;
      }
      if (!abilities.contains(ABILITY_ID)) {
        characterData.addAbility(ABILITY_ID);
        LOG.info("[SXB] Terminal ability added to the current campaign.");
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB] Terminal ability could not be registered.", failure);
    }
  }

  private static void ensureMarketClockScript() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return;
    }
    try {
      if (sector.hasScript(StarsectorMarketClockScript.class)) {
        // 旧版本把该脚本注册为持久对象；反序列化后不能保证 runtime-provider 字段恢复完整，因此用下面的
        // 瞬时、可重新绑定实例替换旧实例。
        sector.removeScriptsOfClass(StarsectorMarketClockScript.class);
      }
      if (!sector.hasTransientScript(StarsectorMarketClockScript.class)) {
        int maximumCatchUpTicksPerFrame =
            StarsectorMarketRuntimeSettings.loadMaximumCatchUpTicksPerFrame();
        StarsectorCompanyLifecycleObserver companyLifecycleObserver =
            new StarsectorCompanyLifecycleObserver(
                sector, StarsectorCompanySettings.loadProjectionPolicy());
        sector.addTransientScript(
            new StarsectorMarketClockScript(
                SectorBourseModPlugin::runtimeMarketSource,
                maximumCatchUpTicksPerFrame,
                companyLifecycleObserver::observe,
                SectorBourseModPlugin::synchronizeRustAfterJavaAdvance));
        SectorBourseDiagnosticLog.developer(
            LOG, "SXB-DEV-CLOCK", "registered maxCatchUp=" + maximumCatchUpTicksPerFrame);
        LOG.info("[SXB][CLOCK] Campaign market clock script registered.");
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][CLOCK] Campaign market clock script could not be registered.", failure);
    }
  }
}
