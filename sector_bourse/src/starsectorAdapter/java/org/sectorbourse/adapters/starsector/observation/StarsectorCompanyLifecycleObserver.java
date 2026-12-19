/*
 * 职责：在主线程观察实时经济，投影公司候选并把完整每日覆盖集合交给活动运行时。
 * 边界：gameDay 必须非负，市场覆盖必须来自同一观察；适配器不补市场、不修改公司状态或重试部分批次。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyObservationFactoryV1;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;

/**
 * 将实时战役经济观察转换为一次完整的每日公司生命周期更新。
 *
 * <p>调用方必须位于战役主线程并提供活动运行时；观察器先抓取不可变经济快照，再按当前会话资格策略投影， 最后把同一 gameDay 的完整市场覆盖集合交给运行时。负
 * gameDay、运行时拒绝或观察不完整都向上返回明确失败， 适配器不自行补市场、不修改公司状态，也不重试部分批次。
 */
public final class StarsectorCompanyLifecycleObserver {
  private static final Logger LOG = Global.getLogger(StarsectorCompanyLifecycleObserver.class);

  private final SectorAPI sector;
  private final StarsectorEconomyObserver economyObserver;
  private final ProjectionPortV1 projectionPort;
  private final CompanyCatalogV1 companyCatalog;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final EconomyCompanyObservationFactoryPortV1 observationFactoryPort;

  /** 创建实时公司生命周期观察器，使用当前会话的公司资格策略。 */
  public StarsectorCompanyLifecycleObserver(
      SectorAPI sector, EconomyCompanyProjectionPolicyV1 projectionPolicy) {
    this(
        sector,
        new StarsectorEconomyObserver(),
        StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE,
        CompanyCatalogSettings.load(),
        projectionPolicy,
        StarsectorCompanyObservationFactoryV1.INSTANCE);
  }

  StarsectorCompanyLifecycleObserver(
      SectorAPI sector,
      StarsectorEconomyObserver economyObserver,
      ProjectionPortV1 projectionPort,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy) {
    this(
        sector,
        economyObserver,
        projectionPort,
        companyCatalog,
        projectionPolicy,
        StarsectorCompanyObservationFactoryV1.INSTANCE);
  }

  StarsectorCompanyLifecycleObserver(
      SectorAPI sector,
      StarsectorEconomyObserver economyObserver,
      ProjectionPortV1 projectionPort,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.economyObserver = Objects.requireNonNull(economyObserver, "economyObserver");
    this.projectionPort = Objects.requireNonNull(projectionPort, "projectionPort");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
    this.projectionPolicy = Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    this.observationFactoryPort =
        Objects.requireNonNull(observationFactoryPort, "observationFactoryPort");
  }

  /** 观察实时经济并按活动运行时契约应用一个完整生命周期批次；gameDay 必须非负。 */
  public CompanyLifecycleMutationResultV1 observe(CoreSessionRuntime runtime, long gameDay) {
    Objects.requireNonNull(runtime, "runtime");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    GameEconomySnapshot economy = economyObserver.observe(sector);
    boolean catalogMode =
        CompanyCatalogIdentityModeV1.catalogContinuationEnabled(runtime.companyLifecycle().all());
    CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
    EconomyCompanyProjectionBatchV1 projections =
        projectionPort.project(economy.classification(), projectionPolicy, activeCatalog, gameDay);
    Set<String> expectedMarketIds = new TreeSet<String>();
    for (CompanyLifecycleStateV1 state : runtime.companyLifecycle().all()) {
      expectedMarketIds.addAll(state.coveredMarketIds());
      expectedMarketIds.addAll(state.missingMarketIds());
    }
    CompanyLifecycleMutationResultV1 result =
        runtime.observeCompanyLifecycle(
            observationFactoryPort.create(
                projections, gameDay, 0L, !expectedMarketIds.isEmpty(), expectedMarketIds),
            NpcEquityBootstrapPlanner.bootstrapLifecyclePolicy());
    if (result.status() == CompanyLifecycleMutationStatusV1.APPLIED
        || result.status() == CompanyLifecycleMutationStatusV1.REPLAYED) {
      if (!economy.completeObservation()) {
        return result;
      }
      Optional<IndustryDisruptionLedgerSnapshotV1> ledger = runtime.industryDisruptionLedger();
      if (!shouldObserveIndustryDisruption(gameDay, ledger)) {
        // 旧档追赶市场日时，已持久化基线可能领先于运行时市场日；只推进市场，不允许把停产基线回写。
        LOG.warn(
            "[SXB][COMPANY] skipped stale industry disruption observation runtimeDay="
                + gameDay
                + " ledgerDay="
                + ledger.get().lastGameDay());
        return result;
      }
      runtime.observeIndustryDisruptions(economy.classification(), gameDay);
    }
    return result;
  }

  /** 已持久化停产基线领先于追赶市场日时跳过旧日观察，避免把基线回退或卡死启动时钟。 */
  static boolean shouldObserveIndustryDisruption(
      long gameDay, Optional<IndustryDisruptionLedgerSnapshotV1> ledger) {
    return !ledger.isPresent() || gameDay >= ledger.get().lastGameDay();
  }
}
