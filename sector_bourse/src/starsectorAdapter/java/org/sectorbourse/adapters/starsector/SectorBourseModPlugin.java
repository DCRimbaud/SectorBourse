/*
 * 职责：Starsector 生命周期组合根，绑定战役物理持久化 façade、运行时、保存桥和钱包短事务，并注册终端能力/时钟及月报股息监听器。
 * 线程：游戏 API、市场观察和保存回调只在战役主线程访问；静态入口按当前 sector 的 transient listener 查找会话。
 * 持久化：保存把 ABI120 不透明单 key 快照写入唯一 sector_bourse.save；恢复由 ABI121 原子重建同一 live handle。
 * 失败语义：命令级 native 拒绝只拒绝当前动作并保留 authority；传输、协议、恢复或发布状态不可证明时才锁定交易入口。
 * 市场推进：Java 只规划原始日开事实与公司日观察；跨日可先分帧冻结宿主快照，再由单 worker
 * 在受控 handle 租约内提交 ABI117，主线程完成归并与后置发布。
 * 已知坑：新档先在 onNewGameAfterEconomyLoad 暴露玩家钱包，再在 GameState.TITLE 下执行约 50 天
 * isInNewGameAdvance 预演，最后才进入 onGameLoad(true)。若提前创建 authority 或注册日切 worker，
 * 预演时钟会远快于 worker 提交速度，表现为生涯加载卡死；运行时必须等宿主进入稳定 CAMPAIGN 再 bootstrap。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorDiagnosticIncidentSessionV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketClockScript;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.market.StarsectorMonthlyDividendIncomeListenerV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1.RustWalletShortTransactionExecutorV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeRuntimeLoaderV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCommodityContractSettings;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCommodityQuoteObservationAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyProductIndexAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorProductCatalogObservationAdapterV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventJournalV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventListenerLifecycleV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCompanyLifecycleObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorPublicMarketSignalAdapter;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsRegistrar;
import org.sectorbourse.adapters.starsector.settings.StarsectorCompanyCatalogNamingV1;
import org.sectorbourse.adapters.starsector.telemetry.MarketDatasetRecorderV1;
import org.sectorbourse.adapters.starsector.telemetry.StarsectorSaveMarketDatasetDirectoryV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorCreditAmountDisplaySettings;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitSettings;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletPort;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.diagnostics.DiagnosticCommandV1;
import org.sectorbourse.diagnostics.DiagnosticReportV1;
import org.sectorbourse.diagnostics.RuntimePersistenceStageV1;
import org.sectorbourse.diagnostics.RuntimeUiStageV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/**
 * Sector Bourse 的 Starsector 生命周期组合根。
 *
 * <p>在游戏主线程绑定当前战役的唯一物理单 key 快照、Rust 交易权威和钱包会话，并注册终端能力、市场时钟与延迟 bootstrap。 交易只经窄命令入口进入活动运行时；保存与恢复都以同一
 * live handle 和 committed state hash 为边界，未绑定、失败或过期 fence 都原样转为诊断，不重试玩家可见动作，也不在失败时发布半状态。
 */
public final class SectorBourseModPlugin extends BaseModPlugin {
  /** 稳定模组标识。 */
  public static final String MOD_ID = "sector_bourse";

  /** 当前 Mod 发布版本，仅写入会话诊断环境上下文。 */
  public static final String MOD_VERSION = "0.9.29-preview";

  /** 稳定终端能力标识。 */
  public static final String ABILITY_ID = "sxb_open_market";

  /** 游戏地图尚未绑定时的稳定诊断。 */
  public static final String PERSISTENCE_NOT_BOUND = "SXB-SAVE-NOT-BOUND";

  /** 游戏地图绑定抛出异常时的稳定诊断。 */
  public static final String PERSISTENCE_BINDING_FAILED = "SXB-SAVE-BINDING-FAILED";

  private static final Logger LOG = Global.getLogger(SectorBourseModPlugin.class);

  /** 无实例字段的只读 EconomyAPI 扫描器，可跨战役复用于生成观测载荷。 */
  private static final StarsectorProductCatalogObservationAdapterV1
      PRODUCT_CATALOG_OBSERVATION_ADAPTER = new StarsectorProductCatalogObservationAdapterV1();

  /** 无实例字段的只读商品报价扫描器，可跨战役复用于生成观测载荷。 */
  private static final StarsectorCommodityQuoteObservationAdapterV1
      COMMODITY_QUOTE_OBSERVATION_ADAPTER = new StarsectorCommodityQuoteObservationAdapterV1();

  /** 插件实例仅保存当前会话引用，以便在下一 Campaign 安装前显式关闭旧 authority。 */
  private StarsectorCampaignSessionV1 activeSession;

  /** 插件实例保留待清理原生诊断句柄；条目已拒绝业务写入，仅在关闭传输失败时增长并在重试成功后移除。 */
  private final List<StarsectorDiagnosticIncidentSessionV1> pendingDiagnosticCloses =
      new ArrayList<StarsectorDiagnosticIncidentSessionV1>();

  /** 命令提交前最多执行的有界追赶轮数；每轮受 maximumCatchUpTicksPerFrame 限制。 */
  private static final int MAX_UI_COMMAND_CLOCK_ALIGNMENT_ROUNDS = 256;

  @Override
  public void onApplicationLoad() {
    LunaSettingsRegistrar.register();
    loadBundledNativeRuntime();
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-BOOT", "application loaded");
    LOG.info("[SXB] Sector Bourse adapter loaded.");
  }

  /**
   * 新档请求时只回收上一战役的运行时，不在宿主尚未切换到新 sector 时提前安装新 authority。
   *
   * <p>宿主随后还会生成星域与执行 50 天预演；旧 authority 必须先按精确引用关闭，避免旧 worker 在生成期间继续持有原生 handle，同时让真正的运行时恢复统一落到
   * post-time-pass 的 onGameLoad(true)。
   */
  @Override
  public void onNewGame() {
    StarsectorCampaignSessionV1 previous = activeSession;
    activeSession = null;
    if (previous != null) {
      closeAndDetachCampaignSession(previous);
    }
    retryPendingDiagnosticCloses();
    SectorBourseDiagnosticLog.developer(
        LOG, "SXB-DEV-GAME-LOAD", "new game requested; prior runtime detached");
  }

  @Override
  public void onGameLoad(boolean newGame) {
    replaceCampaignSession();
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
    retryPendingDiagnosticCloses();
    // 这里只标记宿主进入新档经济初始化，绝不创建 authority、市场时钟或 bootstrap 重试。
    // 宿主接下来会在 TITLE 状态模拟约 50 天新档预演；此时运行时会看到日号持续前跳并把每个日切交给
    // 单 worker，最终既耗尽加载时间又留下无法闭合的追赶队列。统一等到 onNewGameAfterTimePass 后的
    // onGameLoad(true) 再绑定持久化与 authority，日期已经稳定且只 bootstrap 一次。
    SectorBourseDiagnosticLog.developer(
        LOG,
        "SXB-DEV-GAME-LOAD",
        "new game after economy load; runtime deferred until post-time-pass game load");
    LOG.info(
        "[SXB][SAVE] New-game runtime initialization deferred until the host finishes its pre-play time pass.");
  }

  @Override
  public void onDevModeF8Reload() {
    replaceCampaignSession();
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-RELOAD", "F8 reload");
    resetCampaignEventJournalBinding();
    ensureCampaignEventListener();
    ensureMonthlyDividendIncomeListener();
    closeRuntimeSession(currentSession());
    bindPersistenceState();
    restoreRuntimeSession();
    ensureTerminalAbility();
    ensureMarketClockScript();
    ensureBootstrapRetryScript();
  }

  private static synchronized StarsectorCampaignSessionV1 currentSession() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return null;
    }
    ListenerManagerAPI manager = sector.getListenerManager();
    if (manager == null) {
      return null;
    }
    List<StarsectorCampaignSessionV1> sessions =
        manager.getListeners(StarsectorCampaignSessionV1.class);
    for (StarsectorCampaignSessionV1 session : sessions) {
      if (session != null && !session.closed && session.sector == sector) {
        return session;
      }
    }
    return null;
  }

  /**
   * 返回当前 Campaign 独占的诊断状态。
   *
   * @return 当前活动会话的诊断状态；未加载战役或访问游戏全局失败时返回 {@code null}
   */
  public static synchronized StarsectorCampaignDiagnosticsV1 currentCampaignDiagnostics() {
    try {
      StarsectorCampaignSessionV1 session = currentSession();
      return session == null ? null : session.diagnostics;
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  /** 返回当前已加载模组元数据版本；启动早期回退到编译期版本常量。 */
  public static String modVersion() {
    try {
      if (Global.getSettings() == null || Global.getSettings().getModManager() == null) {
        return MOD_VERSION;
      }
      ModSpecAPI mod = Global.getSettings().getModManager().getModSpec(MOD_ID);
      if (mod == null) {
        return MOD_VERSION;
      }
      String version = mod.getVersion();
      return version == null || version.trim().isEmpty() ? MOD_VERSION : version.trim();
    } catch (RuntimeException | LinkageError failure) {
      return MOD_VERSION;
    }
  }

  /** 返回当前 Campaign 会话独占的设置缓存；无会话或查找失败时返回 {@code null}。 */
  public static synchronized LunaSettingsBridge.CacheV1 currentCampaignSettingsCache() {
    try {
      StarsectorCampaignSessionV1 session = currentSession();
      return session == null || session.closed ? null : session.settingsCache;
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  /** 返回当前 Campaign 会话独占的公司目录缓存；无会话或查找失败时返回 {@code null}。 */
  public static synchronized CompanyCatalogSettings.CacheV1 currentCampaignCompanyCatalogCache() {
    try {
      StarsectorCampaignSessionV1 session = currentSession();
      return session == null || session.closed ? null : session.companyCatalogCache;
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static RustTradingAuthorityV1 currentTradingAuthority() {
    StarsectorCampaignSessionV1 session = currentSession();
    return session == null ? null : session.rustTradingAuthority;
  }

  StarsectorCampaignSessionV1 ensureCampaignSession() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return null;
    }
    StarsectorCampaignSessionV1 session = currentSession();
    if (session != null && session == activeSession) {
      return session;
    }
    return replaceCampaignSession();
  }

  StarsectorCampaignSessionV1 replaceCampaignSession() {
    retryPendingDiagnosticCloses();
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      StarsectorCampaignSessionV1 previous = activeSession;
      activeSession = null;
      if (previous != null) {
        closeAndDetachCampaignSession(previous);
      }
      retryPendingDiagnosticCloses();
      return null;
    }
    ListenerManagerAPI manager = sector.getListenerManager();
    return replaceCampaignSession(
        sector, manager, SectorBourseDiagnosticLog::createCampaignDiagnostics);
  }

  /**
   * 以事务顺序替换战役会话：先安装新会话，成功后才关闭旧会话。
   *
   * <p>安装失败时只清理本次半成品并保留上一会话；这确保读取或安装异常不会提前拆除仍有效的旧会话。
   */
  StarsectorCampaignSessionV1 replaceCampaignSession(
      SectorAPI sector,
      ListenerManagerAPI manager,
      Supplier<StarsectorCampaignDiagnosticsV1> diagnosticsSupplier) {
    Objects.requireNonNull(sector, "sector");
    StarsectorCampaignSessionV1 previous = activeSession;
    if (manager == null) {
      return previous;
    }
    final List<StarsectorCampaignSessionV1> staleSessions;
    try {
      staleSessions =
          new ArrayList<StarsectorCampaignSessionV1>(
              manager.getListeners(StarsectorCampaignSessionV1.class));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SESSION] Existing campaign session lookup failed.", failure);
      return previous;
    }
    final StarsectorCampaignDiagnosticsV1 diagnostics;
    try {
      diagnostics =
          Objects.requireNonNull(
              diagnosticsSupplier == null ? null : diagnosticsSupplier.get(), "diagnostics");
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SESSION] Campaign diagnostics creation failed.", failure);
      return previous;
    }
    StarsectorCampaignSessionV1 created = new StarsectorCampaignSessionV1(sector, diagnostics);
    try {
      manager.addListener(created, true);
    } catch (RuntimeException | LinkageError failure) {
      closeAndDetachCampaignSession(created);
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-CAMPAIGN-SESSION-INSTALL", "install transient campaign session", failure);
      retryPendingDiagnosticCloses();
      return previous;
    }
    activeSession = created;
    UiTheme.resetActiveDirectionConvention();
    if (previous != null) {
      closeAndDetachCampaignSession(previous);
    }
    for (StarsectorCampaignSessionV1 stale : staleSessions) {
      if (stale != null && stale != previous && stale != created) {
        closeAndDetachCampaignSession(stale);
      }
    }
    retryPendingDiagnosticCloses();
    return created;
  }

  /** 判断给定会话是否仍是当前战役的唯一有效 owner。 */
  static synchronized boolean isCampaignSessionCurrent(StarsectorCampaignSessionV1 session) {
    return session != null && !session.closed && currentSession() == session;
  }

  synchronized void closeAndDetachCampaignSession(StarsectorCampaignSessionV1 session) {
    if (session == null) {
      return;
    }
    retainPendingDiagnosticClose(closeCampaignSession(session));
    SectorAPI owner = session.sector;
    if (owner == null) {
      return;
    }
    try {
      ListenerManagerAPI manager = owner.getListenerManager();
      if (manager != null) {
        manager.removeListener(session);
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SESSION] Campaign session listener detach failed.", failure);
    }
  }

  static synchronized StarsectorDiagnosticIncidentSessionV1 closeCampaignSession(
      StarsectorCampaignSessionV1 session) {
    if (session == null || session.closed) {
      return null;
    }
    session.closed = true;
    detachSessionTransientScripts(session);
    closeRuntimeSession(session);
    StarsectorCampaignEventJournalV1 journal = session.campaignEventJournal;
    if (journal != null) {
      journal.close();
    }
    session.snapshotStore = null;
    session.hostRuntimePersistence = null;
    session.campaignEventJournal = null;
    session.marketClockScript = null;
    session.bootstrapRetryScript = null;
    detachSessionMonthlyListener(session);
    session.freshBootstrapDeferred = false;
    session.rustAuthorityRebindTerminal = false;
    session.rustAuthorityTerminalLogged = false;
    session.persistenceStatus = PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND);
    session.settingsCache.close();
    session.companyCatalogCache.close();
    StarsectorDiagnosticIncidentSessionV1 pending = session.diagnostics.closeAndGetPendingCleanup();
    UiTheme.resetActiveDirectionConvention();
    return pending;
  }

  private synchronized void retainPendingDiagnosticClose(
      StarsectorDiagnosticIncidentSessionV1 pending) {
    if (pending != null
        && pending.hasPendingClose()
        && !pendingDiagnosticCloses.contains(pending)) {
      pendingDiagnosticCloses.add(pending);
    }
  }

  /** 在宿主同 owner 线程重试所有待清理原生诊断句柄；失败条目保留到后续生命周期。 */
  synchronized void retryPendingDiagnosticCloses() {
    for (int index = pendingDiagnosticCloses.size() - 1; index >= 0; index--) {
      StarsectorDiagnosticIncidentSessionV1 pending = pendingDiagnosticCloses.get(index);
      try {
        pending.close();
      } catch (RuntimeException | LinkageError failure) {
        continue;
      }
      if (!pending.hasPendingClose()) {
        pendingDiagnosticCloses.remove(index);
      }
    }
  }

  private static void detachSessionTransientScripts(StarsectorCampaignSessionV1 session) {
    SectorAPI owner = session.sector;
    if (owner == null) {
      return;
    }
    try {
      if (session.marketClockScript != null) {
        try {
          // 在移除脚本与关闭 authority 前收敛 pending worker；否则旧 session 的迟到回调会失去 owner。
          session.marketClockScript.close();
        } catch (RuntimeException | LinkageError failure) {
          LOG.warn("[SXB][SESSION] Market clock script close failed.", failure);
        }
        owner.removeTransientScript(session.marketClockScript);
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SESSION] Market clock script detach failed.", failure);
    }
    try {
      if (session.bootstrapRetryScript != null) {
        owner.removeTransientScript(session.bootstrapRetryScript);
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SESSION] Bootstrap retry script detach failed.", failure);
    }
  }

  private static void detachSessionMonthlyListener(StarsectorCampaignSessionV1 session) {
    StarsectorMonthlyDividendIncomeListenerV1 listener = session.monthlyDividendListener;
    session.monthlyDividendListener = null;
    if (listener == null || session.sector == null) {
      return;
    }
    try {
      ListenerManagerAPI manager = session.sector.getListenerManager();
      if (manager != null) {
        manager.removeListener(listener);
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SESSION] Monthly dividend listener detach failed.", failure);
    }
  }

  @Override
  public void beforeGameSave() {
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-SAVE", "beforeGameSave");
    StarsectorCampaignSessionV1 session = currentSession();
    String diagnostic = saveRuntimeSession(session);
    observePersistenceState(session, "BEFORE_SAVE", PersistenceSaveEventV1.BEFORE_SAVE, diagnostic);
  }

  @Override
  public void afterGameSave() {
    SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-SAVE", "afterGameSave");
    StarsectorCampaignSessionV1 session = currentSession();
    String diagnostic = recordAfterGameSave(session);
    flushMarketDatasetAfterGameSave();
    observePersistenceState(
        session, "AFTER_SAVE", PersistenceSaveEventV1.AFTER_SAVE_CALLBACK, diagnostic);
  }

  @Override
  public void onGameSaveFailed() {
    retryPendingDiagnosticCloses();
    StarsectorCampaignSessionV1 session = currentSession();
    String diagnostic = recordGameSaveFailed(session, "SXB-SAVE-CALLBACK-FAILED");
    observePersistenceState(session, "SAVE_FAILED", PersistenceSaveEventV1.SAVE_FAILED, diagnostic);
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
    StarsectorCampaignSessionV1 session = currentSession();
    return session == null
        ? PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND)
        : session.persistenceStatus;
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
    StarsectorCampaignSessionV1 session = currentSession();
    PersistenceStatusSummaryV1 persistenceStatus =
        session == null
            ? PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND)
            : session.persistenceStatus;
    String report = DiagnosticReportV1.render(command, persistenceStatus);
    if (!command.writesReport()) {
      return report;
    }
    StarsectorCampaignDiagnosticsV1 diagnostics = session == null ? null : session.diagnostics;
    if (diagnostics != null) {
      Optional<StarsectorDiagnosticIncidentSessionV1.CaptureResultV1> captured =
          diagnostics.captureManualExport(command.id(), report);
      if (captured.isPresent()) {
        return "SXB-DIAGNOSTIC-CAPTURED incidentId=" + captured.get().incidentId();
      }
    }
    SectorBourseDiagnosticLog.warn(LOG, "SXB-DIAGNOSTIC-WRITE", "incident capture unavailable");
    return "SXB-DIAGNOSTIC-CAPTURE-FAILED";
  }

  /**
   * 返回当前战役加载的进程内身份。
   *
   * <p>真正重载后值会变化，且有意不持久化为游戏状态，仅供可选的保存/重载验收使用。
   */
  public static String campaignSessionId() {
    StarsectorCampaignSessionV1 session = currentSession();
    return session == null ? "unloaded" : session.campaignSessionId;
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
    StarsectorCampaignSessionV1 session = currentSession();
    return Optional.ofNullable(session == null ? null : session.activeCampaignStartConfiguration);
  }

  /**
   * 返回默认交易 UI 使用的 Rust 权威组合会话。
   *
   * <p>该方法没有本地权威回退：原生 DLL、fence、报价或迁移失败时返回空，终端只能显示只读可用性或失败诊断，不能悄悄恢复第二套账本。
   *
   * @return 可写 Rust 组合会话；不可用时为空
   */
  public static synchronized Optional<TradingRuntimeSessionV1> tradingRuntimeSession() {
    return tradingRuntimeSessionInternal(true);
  }

  /**
   * 为后台经济监听器返回已绑定的 Rust 运行时会话，不把新生存档的合法延迟窗口记成故障。
   *
   * <p>新战役在 economy load 后到钱包创建前会短暂处于 {@code freshBootstrapDeferred}；月股息监听器仍可能收到一次 economy
   * tick。这里在权威尚未接管时安静返回空，由下一轮重试自然接续，不生成 UI 诊断 incident， 也不改变终端入口 {@link #tradingRuntimeSession()}
   * 对玩家可见失败继续出声的契约。
   */
  public static synchronized Optional<TradingRuntimeSessionV1> tradingRuntimeSessionIfBound() {
    return tradingRuntimeSessionInternal(false);
  }

  private static Optional<TradingRuntimeSessionV1> tradingRuntimeSessionInternal(
      boolean diagnoseUnavailable) {
    StarsectorCampaignSessionV1 campaignSession = currentSession();
    RustTradingAuthorityV1 authority =
        campaignSession == null ? null : campaignSession.rustTradingAuthority;
    if (authority == null) {
      if (!diagnoseUnavailable) {
        return Optional.empty();
      }
      if (campaignSession != null && campaignSession.rustAuthorityRebindTerminal) {
        if (!campaignSession.rustAuthorityTerminalLogged) {
          campaignSession.rustAuthorityTerminalLogged = true;
          SectorBourseDiagnosticLog.warn(
              LOG, "SXB-RUNTIME-AUTHORITY", "terminal-recovery-failure; reload required");
        }
        return Optional.empty();
      }
      SectorBourseDiagnosticLog.warn(LOG, "SXB-RUNTIME-AUTHORITY", "authority-null");
      return Optional.empty();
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
          authority,
          "[SXB][RUST] Rust trading session is unavailable; trading is fail-closed.",
          failure);
      return Optional.empty();
    }
  }

  /**
   * 读取当前 Stage 5 基金视图。
   *
   * @param orderId 可选订单过滤
   * @return Rust 基金视图；权威不可用时为空
   */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.FundViewV1> fundView(
      String orderId) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return authority.fundView(orderId);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund view failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /**
   * 执行生成 typed 基金命令。
   *
   * @param command typed 基金命令
   * @return Rust 基金命令结果；权威不可用时为空
   */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.FundCommandResultV1>
      executeFundCommand(sxb.protocol.SxbOp039FundCommandRequestV1T command) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.executeFundCommand(command));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund command failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 提交基金申购的窄组合根入口。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.FundCommandResultV1>
      submitFundSubscription(
          String fundId, String accountId, String clientRequestId, long amountMinorUnits) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          authority.submitFundSubscription(fundId, accountId, clientRequestId, amountMinorUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund subscription failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 提交基金赎回的窄组合根入口。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.FundCommandResultV1>
      submitFundRedemption(String fundId, String accountId, String clientRequestId, long units) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.submitFundRedemption(fundId, accountId, clientRequestId, units));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund redemption failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 撤销基金订单的窄组合根入口。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.FundCommandResultV1>
      cancelFundOrder(String orderId, String reasonCode) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.cancelFundOrder(orderId, reasonCode));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund cancellation failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 准备基金结算 intent 的窄组合根入口；不会调用 MARK_SETTLED。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.FundCommandResultV1>
      prepareFundSettlement(String orderId) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.prepareFundSettlement(orderId));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][FUND] Fund settlement preparation failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /**
   * 在终端打开期间推进市场到战役时钟对应的 tick。
   *
   * <p>交互对话框会占用 Campaign 的脚本调度槽；UI 通过窄时钟端口复用相同的有界推进逻辑， 不直接读写市场或订单对象。
   */
  public static synchronized boolean advanceMarketClockForUi(long timestamp) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
    if (authority == null || clock == null) {
      return false;
    }
    long startedNanos = System.nanoTime();
    try {
      int ticksPerDay = authority.ticksPerDay();
      long gameDay = StarsectorCampaignTime.gameDay(clock);
      int targetTick = StarsectorCampaignTime.tickForCalendar(clock, ticksPerDay);
      StarsectorCompanyLifecycleObserver observer =
          new StarsectorCompanyLifecycleObserver(
              Global.getSector(),
              StarsectorCompanySettings.loadProjectionPolicy(),
              currentCampaignDiagnostics());
      boolean advanced =
          authority.advanceMarketClockTo(
              gameDay,
              targetTick,
              StarsectorMarketRuntimeSettings.loadMaximumCatchUpTicksPerFrame(),
              observer::prepareObservation);
      if (advanced) {
        afterRustMarketAdvance();
      }
      return advanced;
    } catch (RuntimeException | LinkageError failure) {
      if (RustTradingAuthorityV1.isRetryableMarketAdvanceFailure(failure)) {
        // 明确拒绝只说明本次推进没有提交，不能关闭仍可读的 authority；诊断入口本身按摘要
        // 去重，持续阻塞时不会随 UI 刷新周期反复刷日志，下一次时钟轮询仍可自动重试。
        SectorBourseDiagnosticLog.warnWithReason(
            LOG, "SXB-RUST-CLOCK-UI-RETRY", "retryable Rust market advance rejection", failure);
        return false;
      }
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-RUST-CLOCK-UI", "advance Rust market clock", failure);
      disableRustTradingAuthorityFor(authority);
      return false;
    } finally {
      RuntimePerformanceTelemetryV1.recordUiStage(
          RuntimeUiStageV1.DAY_ADVANCE, Math.max(0L, System.nanoTime() - startedNanos));
    }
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

  /**
   * 在活动 Rust authority 上执行一次钱包 owner 短事务。
   *
   * <p>恢复锁或 transport 失败会关闭 authority，不自动重试宿主动作。
   */
  public static synchronized Optional<WalletShortTransactionResultV1> executeWalletTransaction(
      WalletShortTransactionModeV1 mode, Money amount, String requestId) {
    StarsectorCampaignSessionV1 session = currentSession();
    RustWalletShortTransactionExecutorV1 executor =
        session == null ? null : session.walletTransactions;
    if (session == null
        || session.rustTradingAuthority == null
        || executor == null
        || !writableRuntimeForWallet(session)) {
      return Optional.empty();
    }
    try {
      WalletShortTransactionResultV1 result = executor.execute(mode, amount, requestId);
      if (result.recoveryRequired()) {
        captureWalletRecoverySnapshot(session, executor);
        disableRustTradingAuthority(session);
      }
      return Optional.of(result);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][WALLET] Wallet short transaction failed closed.", failure);
      disableRustTradingAuthority(session);
      return Optional.empty();
    }
  }

  /** 只读返回阻塞账户的钱包恢复项，不修改钱包或账本状态。 */
  public static synchronized WalletRecoverySnapshotV1 walletRecoverySnapshot() {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null) {
      return WalletRecoverySnapshotV1.unavailable("rust-authority-unavailable");
    }
    if (session.rustTradingAuthority == null) {
      if (session.walletRecoverySnapshot.available()
          && !session.walletRecoverySnapshot.statuses().isEmpty()) {
        return session.walletRecoverySnapshot;
      }
      return WalletRecoverySnapshotV1.unavailable("rust-authority-unavailable");
    }
    RustWalletShortTransactionExecutorV1 executor = session.walletTransactions;
    if (executor == null || !writableRuntimeForWallet(session)) {
      return WalletRecoverySnapshotV1.unavailable("wallet-session-unavailable");
    }
    try {
      WalletRecoverySnapshotV1 snapshot = executor.recoverySnapshot();
      if (snapshot.available()) {
        session.walletRecoverySnapshot = snapshot;
      }
      return snapshot;
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][WALLET] Recovery status read failed closed.", failure);
      disableRustTradingAuthority(session);
      return session.walletRecoverySnapshot.available()
              && !session.walletRecoverySnapshot.statuses().isEmpty()
          ? session.walletRecoverySnapshot
          : WalletRecoverySnapshotV1.unavailable("wallet-recovery-projection-failed");
    }
  }

  /** 钱包写入必须绑定同一活动 Rust 权威。 */
  private static boolean writableRuntimeForWallet(StarsectorCampaignSessionV1 session) {
    return session != null
        && !session.closed
        && session.rustTradingAuthority != null
        && session.walletTransactions != null;
  }

  private static void captureWalletRecoverySnapshot(
      StarsectorCampaignSessionV1 session, RustWalletShortTransactionExecutorV1 executor) {
    try {
      WalletRecoverySnapshotV1 snapshot = executor.recoverySnapshot();
      if (snapshot.available()) {
        session.walletRecoverySnapshot = snapshot;
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][WALLET] Recovery status capture failed closed.", failure);
      session.walletRecoverySnapshot =
          WalletRecoverySnapshotV1.unavailable("wallet-recovery-unavailable");
    }
  }

  // 游戏适配器只暴露窄命令桥；每个命令都经同一 Rust committed handle 校验和提交。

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
  private static OrderReasonCode handleRustOrderCommandFailure(
      RustTradingAuthorityV1 authority, String message, Throwable failure) {
    SectorBourseDiagnosticLog.warnWithReason(LOG, "SXB-ORDER-COMMAND", message, failure);
    OrderReasonCode reason = recoverableOrderReason(failure);
    if (reason == null) {
      disableRustTradingAuthorityFor(authority);
    }
    return reason;
  }

  /** 对活动运行时预览一条 UI 订单；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderPreviewV1> previewOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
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
          handleRustOrderCommandFailure(
              authority, "[SXB][RUST] Order preview failed closed.", failure);
      return reason == null
          ? Optional.<OrderPreviewV1>empty()
          : Optional.of(new OrderPreviewV1(false, null, reason));
    }
  }

  /** 对活动运行时预览一条保证金多头订单；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderPreviewV1> previewMarginLongOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewMarginLong(command));
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure(
              authority, "[SXB][RUST] Margin-long order preview failed closed.", failure);
      return reason == null
          ? Optional.<OrderPreviewV1>empty()
          : Optional.of(new OrderPreviewV1(false, null, reason));
    }
  }

  /** 对活动运行时预览一条股票空头开仓；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<StockShortPreviewV1> previewOpenShortOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewOpenShort(command));
    } catch (RuntimeException | LinkageError failure) {
      handleRustOrderCommandFailure(
          authority, "[SXB][RUST] Open-short preview failed closed.", failure);
      return Optional.empty();
    }
  }

  /** 对活动运行时预览一条股票空头买入回补；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderPreviewV1> previewCloseShortOrder(
      OrderSubmissionCommandV1 command) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewCloseShort(command));
    } catch (RuntimeException | LinkageError failure) {
      OrderReasonCode reason =
          handleRustOrderCommandFailure(
              authority, "[SXB][RUST] Short-cover preview failed closed.", failure);
      return reason == null
          ? Optional.<OrderPreviewV1>empty()
          : Optional.of(new OrderPreviewV1(false, null, reason));
    }
  }

  /** 提交一条 UI 订单到 Rust 权威；成交由后续已提交市场 tick 执行。 */
  public static synchronized Optional<OrderResultV1> submitAndExecuteOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = currentTradingAuthority();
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
          handleRustOrderCommandFailure(
              authority, "[SXB][RUST] Order submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 提交一条保证金多头订单到 Rust 权威；成交由后续已提交市场 tick 执行。 */
  public static synchronized Optional<OrderResultV1> submitMarginLongOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = currentTradingAuthority();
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
              authority, "[SXB][RUST] Margin-long order submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 提交一条股票空头开仓订单到 Rust 权威；成交由后续已提交市场 tick 执行。 */
  public static synchronized Optional<OrderResultV1> submitOpenShortOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = currentTradingAuthority();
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
              authority, "[SXB][RUST] Open-short submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 提交一条股票空头买入回补订单到 Rust 权威。 */
  public static synchronized Optional<OrderResultV1> submitCloseShortOrder(
      OrderSubmissionCommandV1 command, String executionId) {
    Objects.requireNonNull(executionId, "executionId");
    RustTradingAuthorityV1 authority = currentTradingAuthority();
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
              authority, "[SXB][RUST] Short-cover submission failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 召回活动账户的借券合同；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.BorrowRecallResultV1> recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Borrow recall failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 执行已到期召回合同的强制买券；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.BuyInResultV1> executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.executeBuyIn(accountId, borrowId, evidenceHash, executionTick));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Forced buy-in failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 为一个活动借券合同计提当前游戏日费用；失败关闭交易 authority，不自动重试。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.BorrowFeeAccrualResultV1>
      accrueBorrowFee(String accountId, String borrowId, long gameDay) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.accrueBorrowFee(accountId, borrowId, gameDay));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Borrow-fee accrual failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 预览玩家账户商品 LONG 开仓；失败关闭 authority，不返回乐观预览。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1>
      previewCommodityOpen(String sourceModId, String commodityId, long quantityUnits) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewCommodityOpen(sourceModId, commodityId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity-open preview failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 预览玩家账户商品 LONG FIFO 平仓；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1>
      previewCommodityClose(String contractInstrumentId, long quantityUnits) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.previewCommodityClose(contractInstrumentId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity-close preview failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 提交玩家账户商品 LONG 开仓；价格和合约由 Rust 权威报价派生。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityTradeResultV1>
      openCommodityPosition(
          String requestId, String sourceModId, String commodityId, long quantityUnits) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          authority.openCommodityPosition(requestId, sourceModId, commodityId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity open failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 提交玩家账户商品 LONG FIFO 平仓；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityTradeResultV1>
      closeCommodityPosition(String requestId, String contractInstrumentId, long quantityUnits) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          authority.closeCommodityPosition(requestId, contractInstrumentId, quantityUnits));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity close failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 使用当前已提交报价标记玩家持有商品合约；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityMarkResultV1>
      markCommodityContracts(List<String> contractInstrumentIds) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.markCommodityContracts(contractInstrumentIds));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity mark failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 结算一个到期商品合约；失败关闭 authority。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityExpiryResultV1>
      settleCommodityExpiry(String requestId, String contractInstrumentId) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.settleCommodityExpiry(requestId, contractInstrumentId));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity expiry settlement failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 读取活动玩家账户的商品 book；只允许当前绑定账户。 */
  public static synchronized Optional<LiveRuntimeDomainAdapterV1.CommodityBookViewV1>
      readCommodityBook(String accountId, String contractInstrumentId) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null || !StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID.equals(accountId)) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.commodityBook(contractInstrumentId));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Commodity book read failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  /** 对活动运行时取消一条 UI 订单；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<OrderResultV1> cancelOrder(OrderCancelCommandV1 command) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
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
          handleRustOrderCommandFailure(
              authority, "[SXB][RUST] Order cancellation failed closed.", failure);
      return reason == null
          ? Optional.<OrderResultV1>empty()
          : Optional.of(OrderResultV1.rejected(reason));
    }
  }

  /** 对活动运行时执行一次 NPC 终止结算；没有可写运行时绑定时返回空。 */
  public static synchronized Optional<TerminationSettlementResultV1> settleNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    RustTradingAuthorityV1 authority = currentTradingAuthority();
    if (authority == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(authority.settleNpcTermination(accountId, instrumentId, idempotencyKey));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] NPC termination failed closed.", failure);
      disableRustTradingAuthorityFor(authority);
      return Optional.empty();
    }
  }

  private static synchronized void setPersistenceStatus(
      StarsectorCampaignSessionV1 session, PersistenceStatusSummaryV1 status) {
    if (session != null && !session.closed) {
      session.persistenceStatus = status;
    }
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

  /** 激活已经创建但尚未接入插件回调的 Rust 权威。 */
  private static synchronized void adoptRustTradingAuthority(
      StarsectorCampaignSessionV1 session,
      RustTradingAuthorityV1 authority,
      boolean queueInitialObservation) {
    Objects.requireNonNull(session, "session");
    Objects.requireNonNull(authority, "authority");
    if (session.closed) {
      throw new IllegalStateException("campaign session is closed");
    }
    try {
      session.rustTradingAuthority = authority;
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
      if (queueInitialObservation) {
        // 新开局与首次绑定采集的旧档立即排队首日；同一存档已有绑定后不再重复排队读档当日，
        // 避免玩家读档后于同日交易再保存时把同一路径误判成不同分支而封死后续采集。
        afterRustMarketAdvance();
      }
    } catch (RuntimeException | LinkageError failure) {
      disableRustTradingAuthority(session);
      throw failure;
    }
  }

  /** 在 Rust 市场推进提交后只入内存训练队列，磁盘写入延迟到 afterGameSave。 */
  private static synchronized void afterRustMarketAdvance() {
    try {
      MarketDatasetBindingV1 binding = currentMarketDatasetBinding();
      if (binding == null || !binding.recordingEnabled) {
        return;
      }
      MarketDatasetRecorderV1.queueAfterRustMarketAdvance(
          binding.handleId,
          binding.observation.generationId().value(),
          binding.observation.sequence(),
          binding.observation.dayId(),
          binding.observation.tick(),
          binding.recordingEnabled,
          true,
          true);
    } catch (RuntimeException | LinkageError failure) {
      reportMarketDatasetHookFailure("after advance", failure);
    }
  }

  /**
   * 仅游戏正式保存成功后的回调触发整批训练数据写入。
   *
   * <p>beforeGameSave 与 onGameSaveFailed 均保持内存队列不动：成功保存承担一次集中 I/O，
   * 保存失败或退出未保存的观察不会冒充已保存数据；关闭采集开关则丢弃待写队列但保留旧文件。
   */
  private static synchronized void flushMarketDatasetAfterGameSave() {
    try {
      MarketDatasetBindingV1 binding = currentMarketDatasetBinding();
      if (binding == null) {
        return;
      }
      if (binding.recordingEnabled) {
        MarketDatasetRecorderV1.flushOnGameSave(
            binding.handleId,
            binding.observation.generationId().value(),
            binding.observation.sequence(),
            binding.observation.dayId(),
            binding.observation.tick(),
            true,
            true,
            true);
      } else {
        MarketDatasetRecorderV1.discardPendingOnGameSave(
            binding.handleId,
            binding.observation.generationId().value(),
            binding.observation.sequence(),
            binding.observation.dayId(),
            binding.observation.tick(),
            false,
            true,
            true);
      }
    } catch (RuntimeException | LinkageError failure) {
      reportMarketDatasetHookFailure("after game save", failure);
    }
  }

  /** 读取当前仍有效的训练采集绑定；迟到回调、关闭会话或失效 authority 返回空。 */
  private static MarketDatasetBindingV1 currentMarketDatasetBinding() {
    boolean recordingEnabled =
        StarsectorCreditAmountDisplaySettings.loadMarketDatasetRecordingEnabled();
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null || session.closed) {
      return null;
    }
    RustTradingAuthorityV1 authority = session.rustTradingAuthority;
    if (authority == null || !isCampaignSessionCurrent(session)) {
      return null;
    }
    try {
      return new MarketDatasetBindingV1(
          authority.cashSession().handleId(), authority.observation(), recordingEnabled);
    } catch (RuntimeException | LinkageError failure) {
      if (session.closed || !isCampaignSessionCurrent(session)) {
        return null;
      }
      throw failure;
    }
  }

  /** 记录录制 hook 的非预期失败；诊断自身失败也不得向市场推进外泄。 */
  private static void reportMarketDatasetHookFailure(String stage, Throwable failure) {
    try {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-DATASET-HOOK", "market dataset " + stage, failure);
    } catch (RuntimeException | LinkageError ignored) {
      // 市场推进优先于诊断。
    }
  }

  /** 训练采集保存回调所需的不可变会话快照，不跨回调缓存。 */
  private static final class MarketDatasetBindingV1 {
    final long handleId;
    final CashTradingObservationV1 observation;
    final boolean recordingEnabled;

    MarketDatasetBindingV1(
        long handleId, CashTradingObservationV1 observation, boolean recordingEnabled) {
      this.handleId = handleId;
      this.observation = observation;
      this.recordingEnabled = recordingEnabled;
    }
  }

  /** 仅当 authority 仍属于当前会话时关闭它，避免旧调用失败误伤新会话。 */
  private static synchronized void disableRustTradingAuthorityFor(
      RustTradingAuthorityV1 authority) {
    if (authority == null) {
      return;
    }
    StarsectorCampaignSessionV1 session = currentSession();
    if (session != null && session.rustTradingAuthority == authority) {
      disableRustTradingAuthority(session);
    }
  }

  /** 关闭指定会话的 Rust 写权威；任何失败都不回退到本地写入。 */
  private static synchronized void disableRustTradingAuthority(
      StarsectorCampaignSessionV1 session) {
    if (session == null) {
      return;
    }
    RustTradingAuthorityV1 authority = session.rustTradingAuthority;
    session.rustTradingAuthority = null;
    session.walletTransactions = null;
    session.lastProductCatalogObservationDay = Long.MIN_VALUE;
    session.lastProductCatalogObservationAttemptDay = Long.MIN_VALUE;
    session.lastProductQuoteObservationDay = Long.MIN_VALUE;
    session.lastProductQuoteObservationTick = Long.MIN_VALUE;
    session.lastFundServiceDeferredDay = Long.MIN_VALUE;
    if (authority == null) {
      return;
    }
    try {
      authority.close();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][RUST] Rust authority close failed during session cleanup.", failure);
    }
  }

  private static void refreshRustAuthoritySnapshotCache(RustTradingAuthorityV1 authority) {
    Objects.requireNonNull(authority, "authority");
  }

  /** 每个游戏日最多向 Rust 提交一次完整 EconomyAPI 商品观测。 */
  @SuppressFBWarnings(
      value = "UPM_UNCALLED_PRIVATE_METHOD",
      justification = "商品指数 UI 尚未接入运行路径；保留已验证的 ABI31 只读观察入口，不参与帧循环。")
  @SuppressWarnings("PMD.UnusedPrivateMethod")
  private static synchronized void refreshRustProductCatalog(RustTradingAuthorityV1 authority) {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null
        || authority == null
        || session.rustTradingAuthority != authority
        || Global.getSector() == null) {
      return;
    }
    try {
      long day = authority.observation().dayId();
      if (Global.getSector().getClock() == null
          || day != StarsectorCampaignTime.gameDay(Global.getSector().getClock())) {
        return;
      }
      if (day <= session.lastProductCatalogObservationDay
          || day <= session.lastProductCatalogObservationAttemptDay) {
        return;
      }
      session.lastProductCatalogObservationAttemptDay = day;
      boolean catalogAvailable = authority.hasProductCatalog();
      try {
        sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T request =
            PRODUCT_CATALOG_OBSERVATION_ADAPTER.observe(Global.getSector(), day);
        authority.observeProductCatalog(request);
        session.lastProductCatalogObservationDay = day;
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
    Optional<CompanyLifecycleSnapshotV1> snapshot =
        authority.companyLifecycleAuthority().readSnapshot();
    if (!snapshot.isPresent()) {
      return;
    }
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(StarsectorProductIndexSettings.loadPolicy());
    authority.replaceProductIndices(adapter.replacementBody(snapshot.get().states()));
  }

  /** 读取并记录当前商品合约派生视图；关闭商品合约开关时完全跳过。 */
  private static void validateRustCommodityContractView(RustTradingAuthorityV1 authority) {
    if (!StarsectorCommodityContractSettings.enabled()) {
      return;
    }
    Optional<LiveRuntimeDomainAdapterV1.CurrentCommodityContractsViewV1> view =
        authority.currentCommodityContracts(StarsectorCommodityContractSettings.loadPolicy());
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
    Optional<LiveRuntimeDomainAdapterV1.ProductIndexLevelsViewV1> view =
        authority.productIndexLevels();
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
   * 初始化股票核心所需的月报域 owner；基金仍在产品状态就绪后再初始化。
   *
   * <p>分红入账域独立于商品目录和报价；不能因可选产品数据缺失而跳过，否则月报监听器无法在 Rust 中领取唯一入账域。基金 NAV 依赖目录与报价，仍按游戏日延迟提示。
   */
  private static void initializeRustDividendAndOptionalFunds(
      StarsectorCampaignSessionV1 session, RustTradingAuthorityV1 authority) {
    if (session == null || authority == null || session.rustTradingAuthority != authority) {
      return;
    }
    String runtimeId = authority.observation().generationId().value();
    if (!authority.dividendSnapshot().isPresent()) {
      initializeRustDividendState(session, authority, runtimeId);
    }
    if (!authority.hasProductCatalog() || !authority.hasProductQuotes()) {
      long day = authority.observation().dayId();
      if (day > session.lastFundServiceDeferredDay) {
        session.lastFundServiceDeferredDay = day;
        LOG.warn(
            "[SXB][FUND] Fund initialization deferred until product catalog and quotes are "
                + "available: day="
                + day);
      }
      return;
    }
    if (!authority.fundSnapshot().isPresent()) {
      initializeRustFundState(session, authority, runtimeId);
    }
  }

  /** 恢复或创建 Stage 5 基金 runtime。 */
  private static void initializeRustFundState(
      StarsectorCampaignSessionV1 session, RustTradingAuthorityV1 authority, String runtimeId) {
    try {
      LiveRuntimeDomainAdapterV1.FundCommandResultV1 result =
          authority.initializeStage5FundRuntime(runtimeId + "-fund-runtime-v1");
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
      disableRustTradingAuthority(session);
      throw failure;
    }
  }

  /** 创建当前权威缺失的分红 runtime，并写入生成代际与已提交服务日。 */
  private static void initializeRustDividendState(
      StarsectorCampaignSessionV1 session, RustTradingAuthorityV1 authority, String runtimeId) {
    try {
      LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 result =
          authority.initializeDividendRuntime(
              runtimeId + "-dividend-runtime-v1", authority.observation().dayId());
      LOG.info(
          "[SXB][DIVIDEND] NPC dividend state initialized: status="
              + result.status()
              + " stateHash="
              + result.runtimeStateHash());
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][DIVIDEND] Dividend state initialization failed closed.", failure);
      disableRustTradingAuthority(session);
      throw failure;
    }
  }

  /**
   * 每个已对齐的 Rust 与宿主市场 tick 最多提交一次商品公开报价。
   *
   * <p>报价必须绑定当前 canonical 产品目录；读取失败或目录尚未安装时保留旧报价，不生成空值。
   */
  @SuppressFBWarnings(
      value = "UPM_UNCALLED_PRIVATE_METHOD",
      justification = "商品指数 UI 尚未接入运行路径；保留已验证的 ABI34 只读观察入口，不参与帧循环。")
  @SuppressWarnings("PMD.UnusedPrivateMethod")
  private static synchronized void refreshRustProductQuotes(RustTradingAuthorityV1 authority) {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null
        || authority == null
        || session.rustTradingAuthority != authority
        || Global.getSector() == null) {
      return;
    }
    try {
      if (!rustClockAlignedWithCampaignClock(authority)) {
        return;
      }
      long day = authority.observation().dayId();
      long tick = authority.observation().tick();
      if (day == session.lastProductQuoteObservationDay
          && tick == session.lastProductQuoteObservationTick) {
        return;
      }
      LiveRuntimeDomainAdapterV1.ProductCatalogViewV1 catalog =
          authority.productCatalog().orElse(null);
      if (catalog == null) {
        return;
      }
      sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T request =
          COMMODITY_QUOTE_OBSERVATION_ADAPTER.observe(
              Global.getSector(), catalog.catalogStateHash(), day, tick);
      LiveRuntimeDomainAdapterV1.ProductQuoteMutationResultV1 result =
          authority.observeProductQuotes(request);
      session.lastProductQuoteObservationDay = day;
      session.lastProductQuoteObservationTick = tick;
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
      disableRustTradingAuthority(session);
    }
  }

  /** 仅当 Rust 主时钟已追平 Campaign 日与日历 tick 时才读取官方补充产品观察。 */
  private static boolean rustClockAlignedWithCampaignClock(RustTradingAuthorityV1 authority) {
    if (authority == null || Global.getSector() == null || Global.getSector().getClock() == null) {
      return false;
    }
    long campaignDay = StarsectorCampaignTime.gameDay(Global.getSector().getClock());
    int campaignTick =
        StarsectorCampaignTime.tickForCalendar(
            Global.getSector().getClock(), authority.ticksPerDay());
    CashTradingObservationV1 observation = authority.observation();
    return observation.dayId() == campaignDay && observation.tick() == campaignTick;
  }

  /** Rust committed 市场 owner 是否与当前 Campaign 日及日历 tick 完全一致。 */
  private static boolean runtimeClockAlignedWithCampaignClock() {
    return rustClockAlignedWithCampaignClock(currentTradingAuthority());
  }

  /** 建立唯一 Campaign listener，并在重复 game load 或 F8 reload 后重绑当前 journal。 */
  private void ensureCampaignEventListener() {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null) {
      return;
    }
    if (session.campaignEventJournal == null) {
      session.campaignEventJournal =
          new StarsectorCampaignEventJournalV1(SectorBourseModPlugin::currentTradingAuthority);
    }
    if (currentTradingAuthority() == null) {
      return;
    }
    try {
      StarsectorCampaignEventListenerLifecycleV1.RegistrationResultV1 result =
          StarsectorCampaignEventListenerLifecycleV1.ensureRegistered(
              session.sector, session.campaignEventJournal);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-CAMPAIGN-LISTENER",
          "result=" + result.name() + ";storage=rust-committed-public-events");
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-CAMPAIGN-LISTENER-REGISTER", "campaign listener", failure);
    }
  }

  /** 丢弃旧战役 journal；已持久 listener 会在下一次 ensure 时重绑。 */
  private void resetCampaignEventJournalBinding() {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session != null && session.campaignEventJournal != null) {
      session.campaignEventJournal.close();
      session.campaignEventJournal = null;
    }
  }

  /** 注册一次原版经济月末收入监听；实例只读取当前活动运行时，不持有旧缺口。 */
  private void ensureMonthlyDividendIncomeListener() {
    SectorAPI sector = Global.getSector();
    StarsectorCampaignSessionV1 session = currentSession();
    if (sector == null || session == null) {
      return;
    }
    try {
      ListenerManagerAPI manager = sector.getListenerManager();
      if (manager == null) {
        return;
      }
      if (manager.hasListenerOfClass(StarsectorMonthlyDividendIncomeListenerV1.class)) {
        List<StarsectorMonthlyDividendIncomeListenerV1> existing =
            manager.getListeners(StarsectorMonthlyDividendIncomeListenerV1.class);
        if (existing != null
            && existing.size() == 1
            && existing.get(0) == session.monthlyDividendListener) {
          return;
        }
        if (existing != null) {
          for (StarsectorMonthlyDividendIncomeListenerV1 listener : existing) {
            manager.removeListener(listener);
          }
        }
      }
      StarsectorMonthlyDividendIncomeListenerV1 listener =
          new StarsectorMonthlyDividendIncomeListenerV1(session.campaignSessionId);
      session.monthlyDividendListener = listener;
      manager.addListener(listener);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][DIVIDEND] Monthly dividend listener could not be registered.", failure);
    }
  }

  private void bindPersistenceState() {
    StarsectorCampaignSessionV1 session = ensureCampaignSession();
    SectorAPI sector = Global.getSector();
    if (session == null || sector == null) {
      return;
    }
    try {
      session.snapshotStore = new StarsectorSingleKeySnapshotStoreV1(sector);
      session.hostRuntimePersistence =
          new RustHostRuntimePersistenceV1(
              session.snapshotStore, session.diagnostics.diagnosticSessionHandleId());
      observePersistenceState(session, "GAME_LOAD", PersistenceSaveEventV1.NOT_OBSERVED, null);
    } catch (RuntimeException | LinkageError failure) {
      session.snapshotStore = null;
      session.hostRuntimePersistence = null;
      setPersistenceStatus(
          session,
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_BINDING_FAILED)
              .withSaveEvent(PersistenceSaveEventV1.NOT_OBSERVED, null));
      session.diagnostics.captureSaveFailure(
          "save.bind", "persistent-data binding failed: " + failure.getClass().getSimpleName());
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-SAVE-BINDING-FAILED", "persistent-data binding", failure);
    }
  }

  void observePersistenceState(
      StarsectorCampaignSessionV1 session,
      String event,
      PersistenceSaveEventV1 saveEvent,
      String saveEventDiagnostic) {
    if (session == null || session.closed) {
      return;
    }
    if (session.snapshotStore == null || session.hostRuntimePersistence == null) {
      setPersistenceStatus(
          session,
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_NOT_BOUND)
              .withSaveEvent(saveEvent, saveEventDiagnostic));
      return;
    }
    try {
      PersistenceStatusSummaryV1 observed;
      RustTradingAuthorityV1 authority = session.rustTradingAuthority;
      if (authority == null) {
        observed =
            PersistenceStatusSummaryV1.unavailable("SXB-RUNTIME-NOT-BOUND")
                .withSaveEvent(saveEvent, saveEventDiagnostic);
      } else {
        CashTradingObservationV1 observation = authority.observation();
        observed =
            PersistenceStatusSummaryV1.singleKeyBound(
                    observation.generationId().value(), observation.sequence(), true)
                .withSaveEvent(saveEvent, saveEventDiagnostic);
      }
      setPersistenceStatus(session, observed);
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-PERSISTENCE",
          "event="
              + event
              + " status="
              + observed.statusCode()
              + " generation="
              + observed.generationId().orElse("none")
              + " committedSequence="
              + (observed.committedSequence().isPresent()
                  ? Long.toString(observed.committedSequence().getAsLong())
                  : "none"));
      LOG.info(
          "[SXB][SAVE] event="
              + event
              + " status="
              + observed.statusCode()
              + " generation="
              + observed.generationId().orElse("none")
              + " committedSequence="
              + (observed.committedSequence().isPresent()
                  ? Long.toString(observed.committedSequence().getAsLong())
                  : "none")
              + " diagnostic="
              + observed.diagnosticCode().orElse("none")
              + " saveEvent="
              + observed.saveEvent().name()
              + " saveEventDiagnostic="
              + observed.saveEventDiagnosticCode().orElse("none"));
    } catch (RuntimeException | LinkageError failure) {
      setPersistenceStatus(
          session,
          PersistenceStatusSummaryV1.unavailable(PERSISTENCE_BINDING_FAILED)
              .withSaveEvent(saveEvent, saveEventDiagnostic));
      SectorBourseDiagnosticLog.warn(LOG, "SXB-SAVE-OBSERVE-FAILED", event, failure);
    }
  }

  /**
   * 读档后同步 committed 公司目录，只允许严格追加缺失条目。
   *
   * <p>数据流：先通过 ABI162 读取 Rust committed 目录，再用当前星区经济事实和本次安装的 静态/运行库素材生成本次期望目录，最后只把 `companyId`
   * 尚不存在的条目送入 ABI162 事务。既有条目的身份、双语名称、Ticker 与生命周期历史一律不可改写，保证持仓和公司 状态始终能按稳定身份对回同一家公司。
   *
   * <p>失败恢复：读取、生成或追加任一阶段失败时都不发布半状态，保持原 committed 目录并 把错误留给诊断；成功时安装 Rust 返回的完整目录，使 UI、公司日观察投影和下次保存
   * 使用同一份已提交目录。此步骤只补目录，不创建公司状态；新增公司仍需下一次完整日观察 按市场证据注册和上市，因此目录追加回归必须同时覆盖后续日切提交而不是只检查条目数量。
   */
  private static void synchronizeCompanyCatalogOnRestore(
      LiveRuntimeDomainAdapterV1 restoredClient) {
    // ABI162 的 additions 必须来自不带显示覆盖的 canonical 分片；显示名配置只影响 UI 投影，
    // 不能写入 Rust committed 目录，否则用户清空名称覆盖后旧值仍会永久保留在存档摘要中。
    CompanyCatalogV1 staticCatalog = CompanyCatalogSettings.loadCanonical();
    CompanyCatalogV1 committedCatalog;
    try {
      committedCatalog = restoredClient.readCommittedCompanyCatalog();
    } catch (RuntimeException | LinkageError failure) {
      // 权威目录读取失败时不能退回静态目录：Rust committed handle 仍保存另一份目录，
      // 下一次 ABI116/A138 会因目录身份闭包不相等而拒绝日切。这里必须让整个恢复失败并由
      // 外层关闭半初始化的会话，保持旧句柄/存档不变，等待下一次完整重试。
      throw new IllegalStateException(
          "committed company catalog could not be read during restore", failure);
    }
    CompanyCatalogV1 merged;
    try {
      GameEconomySnapshot economy = new StarsectorEconomyObserver().observe(Global.getSector());
      merged =
          StarsectorCompanyCatalogNamingV1.generate(
              Global.getSector(), economy, committedCatalog, staticCatalog);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "[SXB][CATALOG] Runtime catalog generation failed during load; keeping committed"
              + " catalog.",
          failure);
      CompanyCatalogSettings.installRuntimeCatalog(committedCatalog);
      return;
    }
    Set<String> committedIds = new HashSet<String>();
    for (CompanyCatalogEntryV1 entry : committedCatalog.entries()) {
      committedIds.add(entry.companyId());
    }
    List<CompanyCatalogEntryV1> additions = new ArrayList<CompanyCatalogEntryV1>();
    for (CompanyCatalogEntryV1 entry : merged.entries()) {
      if (!committedIds.contains(entry.companyId())) {
        additions.add(entry);
      }
    }
    CompanyCatalogV1 installed = committedCatalog;
    if (!additions.isEmpty()) {
      try {
        installed = restoredClient.appendCommittedCompanyCatalog(additions);
      } catch (LiveRuntimeClientException failure) {
        LOG.warn(
            "[SXB][CATALOG] Runtime catalog append rejected during load; keeping committed"
                + " catalog.",
            failure);
        installed = committedCatalog;
      }
    }
    CompanyCatalogSettings.installRuntimeCatalog(installed);
    LOG.info(
        "[SXB][CATALOG] Runtime catalog synchronized on load: committed="
            + committedCatalog.entries().size()
            + " additions="
            + (installed == committedCatalog ? 0 : additions.size())
            + " installed="
            + installed.entries().size());
  }

  /**
   * 关闭旧会话后从已加载根恢复运行时。
   *
   * <p>NEW 状态会等待玩家钱包后创建新 generation；已有根必须同时提供 selected part 和 root，否则不绑定。
   * 任一步失败都关闭本次会话并清空桥，绝不保留半恢复的旧对象。
   */
  private void restoreRuntimeSession() {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null || session.closed) {
      return;
    }
    closeRuntimeSession(session);
    ensureCampaignEventListener();
    session.freshBootstrapDeferred = false;
    RustHostRuntimePersistenceV1 persistence = session.hostRuntimePersistence;
    if (persistence == null) {
      return;
    }
    LiveRuntimeDomainAdapterV1 pendingRestoredClient = null;
    try {
      long restoreStartedNanos = System.nanoTime();
      RustHostRuntimePersistenceV1.RestoreResultV1 restored;
      try {
        restored = persistence.restoreIfPresent();
      } finally {
        recordPersistenceStage(
            session,
            RuntimePersistenceStageV1.RUNTIME_RESTORE,
            System.nanoTime() - restoreStartedNanos);
      }
      if (restored.status() == RustHostRuntimePersistenceV1.RestoreStatusV1.REJECTED) {
        session.diagnostics.captureSaveFailure(
            "save.restore",
            "single-key restore rejected: "
                + restored.diagnosticCode().orElse("SXB-SAVE-RESTORE-REJECTED"));
        setPersistenceStatus(
            session,
            PersistenceStatusSummaryV1.unavailable(
                    restored.diagnosticCode().orElse("SXB-SAVE-RESTORE-REJECTED"))
                .withSaveEvent(
                    PersistenceSaveEventV1.NOT_OBSERVED, restored.diagnosticCode().orElse(null)));
        LOG.warn(
            "[SXB][SAVE] Single-key runtime restore rejected: diagnostic="
                + restored.diagnosticCode().orElse("none")
                + " detail="
                + restored.diagnostic().orElse("none"));
        return;
      }
      if (restored.status() == RustHostRuntimePersistenceV1.RestoreStatusV1.ABSENT) {
        // 钱包在 onNewGameAfterEconomyLoad 阶段就会出现，但此时 Campaign 还在 TITLE 新档预演；
        // 只有稳定进入 CAMPAIGN 后再 bootstrap，才能把 generation 的起始日锚在预演结束后的真实开局日。
        if (!campaignRuntimeReady()) {
          session.freshBootstrapDeferred = true;
          LOG.info(
              "[SXB][SAVE] Fresh runtime bootstrap deferred until the campaign reaches playable CAMPAIGN state.");
          return;
        }
        if (!playerWalletReady()) {
          session.freshBootstrapDeferred = true;
          LOG.info("[SXB][SAVE] Fresh runtime bootstrap deferred until the player wallet exists.");
          return;
        }
        long bootstrapStartedNanos = System.nanoTime();
        StarsectorFreshSessionBootstrap.FreshBootstrapPlanV1 freshPlan;
        try {
          freshPlan =
              StarsectorFreshSessionBootstrap.prepare(
                  Global.getSector(),
                  new StarsectorPublicMarketSignalAdapter(session.campaignEventJournal),
                  session.diagnostics);
        } finally {
          recordPersistenceStage(
              session,
              RuntimePersistenceStageV1.BOOTSTRAP,
              System.nanoTime() - bootstrapStartedNanos);
        }
        RustHostRuntimePersistenceV1.BootstrapResultV1 bootstrapped =
            persistence.bootstrap(freshPlan.request());
        if (bootstrapped.status() == RustHostRuntimePersistenceV1.BootstrapStatusV1.REJECTED) {
          session.diagnostics.captureSaveFailure(
              "save.bootstrap",
              "host bootstrap rejected: "
                  + bootstrapped.diagnosticCode().orElse("SXB-HOST-BOOTSTRAP-REJECTED"));
          setPersistenceStatus(
              session,
              PersistenceStatusSummaryV1.unavailable(
                      bootstrapped.diagnosticCode().orElse("SXB-HOST-BOOTSTRAP-REJECTED"))
                  .withSaveEvent(
                      PersistenceSaveEventV1.NOT_OBSERVED,
                      bootstrapped.diagnosticCode().orElse(null)));
          LOG.warn(
              "[SXB][BOOTSTRAP] ABI114 host bootstrap rejected: diagnostic="
                  + bootstrapped.diagnosticCode().orElse("none")
                  + " detail="
                  + bootstrapped.diagnostic().orElse("none"));
          // prepare() 可能已经在会话缓存安装候选目录；但 ABI114 明确拒绝时没有 authority
          // 接管该目录，必须在返回前清除，防止无运行时状态下 UI/重试继续引用未提交目录。
          session.companyCatalogCache.clearRuntimeCatalog();
          return;
        }
        session.activeCampaignStartConfiguration = freshPlan.campaignStartConfiguration();
        session.activeMarketDayOpenSource = freshPlan.marketDayOpenSource();
        LiveRuntimeDomainAdapterV1 bootstrappedClient = bootstrapped.client().get();
        pendingRestoredClient = bootstrappedClient;
        RustTradingAuthorityV1 authority =
            RustTradingAuthorityV1.fromLiveRuntimeClient(
                bootstrappedClient,
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                freshPlan.riskPolicyId(),
                session.activeMarketDayOpenSource);
        adoptRustTradingAuthority(session, authority, true);
        pendingRestoredClient = null;
        ensureCampaignEventListener();
        initializeRustDividendAndOptionalFunds(session, authority);
        bindWalletSession(session);
        session.freshBootstrapDeferred = false;
        observePersistenceState(
            session, "RUNTIME_READY", PersistenceSaveEventV1.NOT_OBSERVED, null);
        LOG.info(
            "[SXB][SAVE] Fresh single-key runtime session created: generation="
                + bootstrapped.observation().get().generation());
        return;
      }
      LiveRuntimeDomainAdapterV1 restoredClient = restored.client().get();
      // 在目录同步、配置读取和 authority 创建全部完成前，恢复结果的 native handle 仍由
      // 本方法临时托管；只有 adoptRustTradingAuthority 成功接手后才清空此引用。这样任何
      // 中间步骤抛错都能在 catch 中幂等关闭尚未交付的客户端，不会泄漏 live handle。
      pendingRestoredClient = restoredClient;
      synchronizeCompanyCatalogOnRestore(restoredClient);
      LiveRuntimeDomainAdapterV1.ObservationV1 observation = restoredClient.observation();
      GenerationId restoredGeneration = observation.generation();
      byte[] frozenConfigurationSnapshot =
          restoredClient.readCampaignStartConfigurationSnapshot(
              StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
              StockRiskPolicyV1.currentRetailDefault().policyId());
      CampaignStartConfigurationV1 configuration =
          StarsectorCampaignStartSettings.decodeFrozen(frozenConfigurationSnapshot);
      StarsectorMarketDayOpenSource restoredDayOpenSource =
          new StarsectorMarketDayOpenSource(
              Global.getSector(),
              restoredGeneration,
              configuration,
              new StarsectorPublicMarketSignalAdapter(session.campaignEventJournal),
              session.diagnostics);
      session.activeCampaignStartConfiguration = configuration;
      session.activeMarketDayOpenSource = restoredDayOpenSource;
      RustTradingAuthorityV1 authority =
          RustTradingAuthorityV1.fromLiveRuntimeClient(
              restoredClient,
              StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
              StockRiskPolicyV1.currentRetailDefault().policyId(),
              restoredDayOpenSource);
      adoptRustTradingAuthority(
          session, authority, !StarsectorSaveMarketDatasetDirectoryV1.hasDatasetScope());
      pendingRestoredClient = null;
      ensureCampaignEventListener();
      initializeRustDividendAndOptionalFunds(session, authority);
      bindWalletSession(session);
      session.freshBootstrapDeferred = false;
      observePersistenceState(session, "RUNTIME_READY", PersistenceSaveEventV1.NOT_OBSERVED, null);
      LOG.info(
          "[SXB][SAVE] Single-key runtime session restored: generation="
              + observation.generation()
              + " sequence="
              + observation.sequence()
              + " stateHash="
              + observation.stateHash());
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-RESTORE",
          "restored generation="
              + observation.generation()
              + ";sequence="
              + observation.sequence());
    } catch (RuntimeException | LinkageError failure) {
      closePendingRestoredClient(pendingRestoredClient);
      session.freshBootstrapDeferred = false;
      closeRuntimeSession(session);
      session.diagnostics.captureSaveFailure(
          "save.restore", "runtime restore failed: " + failure.getClass().getSimpleName());
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-SAVE-RESTORE-FAILED", "runtime session restore", failure);
    }
  }

  /**
   * 关闭恢复流程尚未移交给交易 authority 的临时 live 客户端。
   *
   * <p>所有权边界：恢复成功后由 {@link RustTradingAuthorityV1#close()} 统一关闭底层 handle；恢复中途失败时 authority
   * 尚未建立，必须在这里显式释放，且关闭异常不能覆盖 原始恢复诊断。客户端关闭幂等，因此即使 authority 构造阶段已部分关闭也可以安全重入。
   */
  private static void closePendingRestoredClient(LiveRuntimeDomainAdapterV1 client) {
    if (client == null) {
      return;
    }
    try {
      client.close();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SAVE] Pending restored runtime client close failed.", failure);
    }
  }

  /**
   * 返回玩家可读的公司目录迁移预览；只读，不改变单 key 快照或活动运行时。
   *
   * @param locale 当前终端 locale，仅用于目标公司显示名
   * @return 不可变预览；绑定或读取失败时返回不可用状态
   */
  public static synchronized CompanyCatalogMigrationUiPort.PreviewV1
      previewCompanyCatalogMigrationForUi(String locale) {
    Objects.requireNonNull(locale, "locale");
    return unavailableCompanyCatalogMigrationPreview();
  }

  /**
   * 玩家确认公司目录迁移，并在成功后恢复同一 Campaign 的运行时。
   *
   * <p>确认前重新生成预览并比较预览令牌；缺失目录条目、已 sealed v5 的旧身份、运行时仍占用 或摘要变化都不发布。保存确认后才恢复运行时；恢复失败与写入失败分别报告。
   */
  public static synchronized CompanyCatalogMigrationUiPort.ResultV1
      confirmCompanyCatalogMigrationForUi(String confirmationToken) {
    Objects.requireNonNull(confirmationToken, "confirmationToken");
    return companyCatalogMigrationFailure(CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE);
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

  /**
   * 在当前游戏日元数据下执行 before-save 写门。
   *
   * <p>只有 ABI120 成功返回已提交快照并完成唯一 key 写入后才报告成功；无运行时、拒绝或异常都返回稳定诊断， 不把尝试当作已保存。
   */
  String saveRuntimeSession(StarsectorCampaignSessionV1 session) {
    RustTradingAuthorityV1 authority =
        session == null || session.closed ? null : session.rustTradingAuthority;
    RustHostRuntimePersistenceV1 persistence =
        session == null || session.closed ? null : session.hostRuntimePersistence;
    if (authority == null || persistence == null) {
      LOG.info("[SXB][SAVE] Runtime session save skipped: no writable runtime.");
      return "SXB-SAVE-NO-RUNTIME";
    }
    long saveStartedNanos = System.nanoTime();
    try {
      RustHostRuntimePersistenceV1.SaveOutcomeV1 result = persistence.save(authority);
      if (result.status() == RustHostRuntimePersistenceV1.SaveStatusV1.SAVED) {
        LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported =
            result.exported().get();
        LOG.info(
            "[SXB][SAVE] Single-key committed snapshot saved: generation="
                + exported.observation().generation()
                + " sequence="
                + exported.sequence()
                + " stateHash="
                + exported.committedStateHash());
        return null;
      }
      String diagnostic = result.diagnosticCode().orElse("SXB-HOST-RUNTIME-SAVE");
      session.diagnostics.captureSaveFailure(
          "save.commit", "single-key save not confirmed: " + diagnostic);
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-SAVE-NOT-CONFIRMED", diagnostic + "/" + result.diagnostic().orElse("none"));
      return diagnostic;
    } catch (RuntimeException | LinkageError failure) {
      session.diagnostics.captureSaveFailure(
          "save.commit", "runtime save failed: " + failure.getClass().getSimpleName());
      SectorBourseDiagnosticLog.warn(LOG, "SXB-SAVE-RUNTIME-FAILED", "before game save", failure);
      return "SXB-SAVE-RUNTIME-FAILED";
    } finally {
      recordPersistenceStage(
          session, RuntimePersistenceStageV1.SAVE, System.nanoTime() - saveStartedNanos);
    }
  }

  private String recordAfterGameSave(StarsectorCampaignSessionV1 session) {
    return session == null || session.rustTradingAuthority == null ? "SXB-SAVE-NO-ATTEMPT" : null;
  }

  private String recordGameSaveFailed(StarsectorCampaignSessionV1 session, String failureCode) {
    return session == null || session.rustTradingAuthority == null
        ? "SXB-SAVE-NO-ATTEMPT"
        : failureCode;
  }

  private static boolean hasWritableRuntimeSession() {
    return currentTradingAuthority() != null;
  }

  private static boolean playerWalletReady() {
    SectorAPI sector = Global.getSector();
    return sector != null
        && sector.getPlayerFleet() != null
        && sector.getPlayerFleet().getCargo() != null
        && sector.getPlayerFleet().getCargo().getCredits() != null;
  }

  /**
   * 宿主是否已进入可安全初始化和推进市场运行时的稳定战斗外战役状态。
   *
   * <p>仅检查钱包或 player fleet 不够：新档预演期间两者都可能已经存在，但 GameState 仍是 TITLE， sector 仍处于
   * isInNewGameAdvance。只有离开预演并切到 CAMPAIGN 后，Campaign 时钟才代表玩家可见的 真实日期；在该门禁之前创建 authority、bootstrap
   * 或推进日切都会把宿主内部预演误当成市场时间。
   */
  static boolean campaignRuntimeReady() {
    SectorAPI sector = Global.getSector();
    if (sector == null || sector.isInNewGameAdvance()) {
      return false;
    }
    try {
      return Global.getCurrentState() == GameState.CAMPAIGN;
    } catch (RuntimeException | LinkageError failure) {
      // 离线探测或启动极早期可能尚未安装 SettingsAPI；此时按未就绪处理，等待后续帧重试。
      return false;
    }
  }

  void ensureBootstrapRetryScript() {
    StarsectorCampaignSessionV1 session = currentSession();
    if (session == null || !session.freshBootstrapDeferred) {
      return;
    }
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return;
    }
    List<EveryFrameScript> transientScripts = sector.getTransientScripts();
    if (session.bootstrapRetryScript != null
        && transientScripts != null
        && transientScripts.contains(session.bootstrapRetryScript)) {
      return;
    }
    if (transientScripts != null) {
      for (EveryFrameScript script : new ArrayList<EveryFrameScript>(transientScripts)) {
        if (script instanceof StarsectorBootstrapRetryScript) {
          sector.removeTransientScript(script);
        }
      }
    }
    StarsectorBootstrapRetryScript retryScript =
        new StarsectorBootstrapRetryScript(
            () -> retryDeferredBootstrap(session),
            System::nanoTime,
            () -> isCampaignSessionCurrent(session),
            SectorBourseModPlugin::campaignRuntimeReady);
    session.bootstrapRetryScript = retryScript;
    sector.addTransientScript(retryScript);
    LOG.info("[SXB][SAVE] Deferred fresh runtime bootstrap retry registered.");
  }

  @SuppressFBWarnings(
      value = "RCN_REDUNDANT_NULLCHECK_OF_NULL_VALUE",
      justification = "restoreRuntimeSession 通过 adoptRustTradingAuthority 有副作用地重绑会话；此处必须复核结果。")
  boolean retryDeferredBootstrap(StarsectorCampaignSessionV1 expected) {
    if (!isCampaignSessionCurrent(expected) || !expected.freshBootstrapDeferred) {
      return true;
    }
    if (expected.rustTradingAuthority != null) {
      expected.freshBootstrapDeferred = false;
      return true;
    }
    if (!campaignRuntimeReady()) {
      return false;
    }
    if (!playerWalletReady()) {
      return false;
    }
    restoreRuntimeSession();
    if (expected.rustTradingAuthority != null) {
      ensureTerminalAbility();
      ensureMarketClockScript();
      return true;
    }
    return !expected.freshBootstrapDeferred;
  }

  private static void closeRuntimeSession(StarsectorCampaignSessionV1 session) {
    if (session == null) {
      return;
    }
    disableRustTradingAuthority(session);
    // 目录缓存只有在 authority 成功接管后才与 committed handle 同生命周期；关闭运行时
    // 时清掉尚未提交或即将过期的已安装目录，下一次恢复必须重新从 Rust committed 目录与
    // 当前静态分片同步，避免失败恢复的候选目录残留到 UI、日观察或下一次重试。
    session.companyCatalogCache.clearRuntimeCatalog();
    clearWalletSession(session);
    session.activeMarketDayOpenSource = null;
    session.activeCampaignStartConfiguration = null;
    session.freshBootstrapDeferred = false;
  }

  private static synchronized void clearWalletSession(StarsectorCampaignSessionV1 session) {
    if (session == null) {
      return;
    }
    session.walletTransactions = null;
    session.walletRecoverySnapshot =
        WalletRecoverySnapshotV1.unavailable("wallet-session-unavailable");
  }

  private static synchronized void bindWalletSession(StarsectorCampaignSessionV1 session) {
    if (session == null || session.closed) {
      return;
    }
    session.walletTransactions = null;
    session.walletRecoverySnapshot =
        WalletRecoverySnapshotV1.unavailable("wallet-session-unavailable");
    if (session.rustTradingAuthority == null || Global.getSector() == null) {
      return;
    }
    try {
      String accountId = StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID;
      session.walletTransactions =
          new RustWalletShortTransactionExecutorV1(
              session.rustTradingAuthority.cashSession(),
              new StarsectorWalletPort(
                  Global.getSector(), accountId, StarsectorWalletCreditLimitSettings.load()),
              accountId);
      SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-WALLET", "bound account=" + accountId);
      LOG.info("[SXB][WALLET] Owner-thread wallet short transactions bound to Rust.");
    } catch (RuntimeException | LinkageError failure) {
      session.walletTransactions = null;
      LOG.warn("[SXB][WALLET] Wallet short transaction binding failed.", failure);
    }
  }

  private static void recordPersistenceStage(
      StarsectorCampaignSessionV1 session, RuntimePersistenceStageV1 stage, long elapsedNanos) {
    try {
      RuntimePerformanceTelemetryV1.recordPersistenceStage(
          session == null ? null : session.diagnostics, stage, Math.max(0L, elapsedNanos));
    } catch (RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][PERF] persistence timing telemetry failed.", failure);
    }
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

  static synchronized void ensureMarketClockScript() {
    SectorAPI sector = Global.getSector();
    StarsectorCampaignSessionV1 session = currentSession();
    if (sector == null || session == null) {
      return;
    }
    try {
      if (sector.hasScript(StarsectorMarketClockScript.class)) {
        // 旧版本把该脚本注册为持久对象；反序列化后不能保证 runtime-provider 字段恢复完整，因此用下面的
        // 瞬时、可重新绑定实例替换旧实例。
        sector.removeScriptsOfClass(StarsectorMarketClockScript.class);
      }
      List<EveryFrameScript> transientScripts = sector.getTransientScripts();
      if (session.marketClockScript != null
          && transientScripts != null
          && transientScripts.contains(session.marketClockScript)) {
        return;
      }
      if (session.marketClockScript != null) {
        try {
          session.marketClockScript.close();
        } catch (RuntimeException | LinkageError failure) {
          LOG.warn("[SXB][CLOCK] Stale market clock script close failed.", failure);
        }
        session.marketClockScript = null;
      }
      if (transientScripts != null) {
        for (EveryFrameScript script : new ArrayList<EveryFrameScript>(transientScripts)) {
          if (script instanceof StarsectorMarketClockScript) {
            try {
              ((StarsectorMarketClockScript) script).close();
            } catch (RuntimeException | LinkageError failure) {
              LOG.warn("[SXB][CLOCK] Orphan market clock script close failed.", failure);
            }
            sector.removeTransientScript(script);
          }
        }
      }
      int maximumCatchUpTicksPerFrame =
          StarsectorMarketRuntimeSettings.loadMaximumCatchUpTicksPerFrame();
      StarsectorCompanyLifecycleObserver companyLifecycleObserver =
          new StarsectorCompanyLifecycleObserver(
              sector, StarsectorCompanySettings.loadProjectionPolicy(), session.diagnostics);
      StarsectorMarketClockScript clockScript =
          new StarsectorMarketClockScript(
              () ->
                  isCampaignSessionCurrent(session)
                      ? Optional.ofNullable(session.rustTradingAuthority)
                      : Optional.<RustTradingAuthorityV1>empty(),
              maximumCatchUpTicksPerFrame,
              companyLifecycleObserver::prepareObservation,
              companyLifecycleObserver,
              SectorBourseModPlugin::afterRustMarketAdvance,
              () -> isCampaignSessionCurrent(session),
              SectorBourseModPlugin::campaignRuntimeReady);
      session.marketClockScript = clockScript;
      sector.addTransientScript(clockScript);
      SectorBourseDiagnosticLog.developer(
          LOG, "SXB-DEV-CLOCK", "registered maxCatchUp=" + maximumCatchUpTicksPerFrame);
      LOG.info("[SXB][CLOCK] Campaign market clock script registered.");
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][CLOCK] Campaign market clock script could not be registered.", failure);
    }
  }
}
