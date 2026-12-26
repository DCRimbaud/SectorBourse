/*
 * 职责：保存单个 Campaign sector 内的运行时、持久化、钱包、诊断、产品观察节流和公开事件端口状态。
 * 生命周期：由 ListenerManager 以 transient listener 持有；切换战役、读档或 F8 重载时整体替换并关闭旧 authority。
 * 边界：不实现游戏回调，不写存档，不跨 sector 共享；静态 UI 入口只按当前 Global.getSector() 查找该对象。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketClockScript;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.market.StarsectorMonthlyDividendIncomeListenerV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1.RustWalletShortTransactionExecutorV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventJournalV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;

/** 单个 Campaign sector 独占的进程内会话状态。 */
final class StarsectorCampaignSessionV1 {
  /** 会话所属 sector；用于证明生命周期与当前战役一致。 */
  final SectorAPI sector;

  /** 当前战役加载的进程内身份，不写入业务状态或存档。 */
  final String campaignSessionId;

  /** 关闭后的会话不允许再被静态入口命中，也不允许重新绑定 authority。 */
  boolean closed;

  /** 供 UI 读取的最新轻量持久化观察。 */
  PersistenceStatusSummaryV1 persistenceStatus =
      PersistenceStatusSummaryV1.unavailable(SectorBourseModPlugin.PERSISTENCE_NOT_BOUND);

  /** 当前战役绑定的唯一单 key 物理存储。 */
  StarsectorSingleKeySnapshotStoreV1 snapshotStore;

  /** 当前战役的 ABI114/120/121 宿主持久化边界。 */
  RustHostRuntimePersistenceV1 hostRuntimePersistence;

  /** Rust 生产交易权威；未加载或迁移失败时为空。 */
  RustTradingAuthorityV1 rustTradingAuthority;

  /** 当前战役唯一原始日开观察来源，不拥有已提交市场状态。 */
  StarsectorMarketDayOpenSource activeMarketDayOpenSource;

  /** 当前战役冻结开局配置的只读显示快照。 */
  CampaignStartConfigurationV1 activeCampaignStartConfiguration;

  /** 当前战役独占的日志去重、性能采样、异常导出节流与 UI 日志写入配额。 */
  final StarsectorCampaignDiagnosticsV1 diagnostics;

  /** 当前战役独占的合并玩家设置缓存；关闭时清空，不得跨读档或 F8 重载复用。 */
  final LunaSettingsBridge.CacheV1 settingsCache = new LunaSettingsBridge.CacheV1();

  /** 当前战役独占的公司目录与显示名覆盖投影缓存。 */
  final CompanyCatalogSettings.CacheV1 companyCatalogCache = new CompanyCatalogSettings.CacheV1();

  /** 产品目录观察的最近成功日与尝试日。 */
  long lastProductCatalogObservationDay = Long.MIN_VALUE;

  long lastProductCatalogObservationAttemptDay = Long.MIN_VALUE;

  /** 商品报价观察的最近游戏日与 tick。 */
  long lastProductQuoteObservationDay = Long.MIN_VALUE;

  long lastProductQuoteObservationTick = Long.MIN_VALUE;

  /** 基金服务延迟 bootstrap 的最近失败日。 */
  long lastFundServiceDeferredDay = Long.MIN_VALUE;

  /** 绑定同一 Rust live handle 的钱包短事务执行器。 */
  RustWalletShortTransactionExecutorV1 walletTransactions;

  /** 关闭 authority 后保留的唯一只读钱包恢复证据。 */
  WalletRecoverySnapshotV1 walletRecoverySnapshot =
      WalletRecoverySnapshotV1.unavailable("wallet-session-unavailable");

  /** UI 读取空 authority 时的重绑节流与终态一次性日志标记。 */
  long lastUiAuthorityRebindNanos = Long.MIN_VALUE;

  boolean rustAuthorityRebindTerminal;

  boolean rustAuthorityTerminalLogged;

  /** 新游戏引导是否正在等待玩家钱包出现。 */
  boolean freshBootstrapDeferred;

  /** 当前战役的公开事件端口；对象引用不存档，事件事实随 Rust live handle 保存。 */
  StarsectorCampaignEventJournalV1 campaignEventJournal;

  /** 当前战役独占的瞬时市场时钟脚本；关闭时按精确引用摘除。 */
  StarsectorMarketClockScript marketClockScript;

  /** 当前战役独占的延迟引导脚本；关闭时按精确引用摘除。 */
  StarsectorBootstrapRetryScript bootstrapRetryScript;

  /** 当前战役独占的开发者装配槽兼容脚本；关闭时按精确引用摘除。 */
  StarsectorRefitStatusCompatibilityScript refitStatusCompatibilityScript;

  /** 当前战役独占的月报股息监听器；F8 同 sector 重载时替换旧实例。 */
  StarsectorMonthlyDividendIncomeListenerV1 monthlyDividendListener;

  StarsectorCampaignSessionV1(SectorAPI sector) {
    this(sector, new StarsectorCampaignDiagnosticsV1(true, false));
  }

  StarsectorCampaignSessionV1(SectorAPI sector, StarsectorCampaignDiagnosticsV1 diagnostics) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    this.campaignSessionId = diagnostics.campaignSessionId();
  }
}
