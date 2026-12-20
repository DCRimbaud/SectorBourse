/*
 * 职责：在主线程观察实时经济，投影公司候选并把完整每日覆盖集合交给活动运行时。
 * 边界：gameDay 必须非负，市场覆盖必须来自同一观察；适配器不补市场、不修改公司状态或重试部分批次。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyLifecycleAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyObservationFactoryV1;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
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

  /**
   * 为一个已关闭市场日生成 ABI117 公司日观察对象，不提交任何领域状态。
   *
   * <p>公司状态和停产基线全部来自同一 Rust 权威的 committed 快照，不依赖宿主 Java 运行时对象。
   *
   * @param authority 正在推进的 Rust 交易权威
   * @param gameDay 已关闭市场日
   * @return 严格 JSON 公司日观察对象
   */
  public String prepareObservationJson(RustTradingAuthorityV1 authority, long gameDay) {
    Objects.requireNonNull(authority, "authority");
    CompanyLifecycleSnapshotV1 snapshot =
        authority
            .companyLifecycleAuthority()
            .readSnapshot()
            .orElse(CompanyLifecycleSnapshotV1.empty());
    return prepareObservationJson(
        snapshot.states(), authority.tradingSession().industryDisruptionLedger(), gameDay);
  }

  private String prepareObservationJson(
      List<CompanyLifecycleStateV1> currentCompanies,
      Optional<IndustryDisruptionLedgerSnapshotV1> ledger,
      long gameDay) {
    Objects.requireNonNull(currentCompanies, "currentCompanies");
    Objects.requireNonNull(ledger, "ledger");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    GameEconomySnapshot economy = economyObserver.observe(sector);
    boolean catalogMode = CompanyCatalogIdentityModeV1.catalogContinuationEnabled(currentCompanies);
    CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
    EconomyCompanyProjectionBatchV1 projections =
        projectionPort.project(economy.classification(), projectionPolicy, activeCatalog, gameDay);
    Set<String> expectedMarketIds = new TreeSet<String>();
    for (CompanyLifecycleStateV1 state : currentCompanies) {
      expectedMarketIds.addAll(state.coveredMarketIds());
      expectedMarketIds.addAll(state.missingMarketIds());
    }
    CompanyObservationBatchV1 batch =
        observationFactoryPort.create(
            projections, gameDay, 0L, !expectedMarketIds.isEmpty(), expectedMarketIds);
    Map<String, Object> observation = new LinkedHashMap<String, Object>();
    observation.put("gameDay", Long.valueOf(gameDay));
    observation.put(
        "catalogJson", StarsectorCompanyLifecycleAuthorityV1.encodeCatalog(activeCatalog));
    observation.put("batch", StarsectorCompanyLifecycleAuthorityV1.encodeBatch(batch));
    observation.put(
        "policy",
        StarsectorCompanyLifecycleAuthorityV1.encodePolicy(
            NpcEquityBootstrapPlanner.bootstrapLifecyclePolicy()));
    if (economy.completeObservation() && shouldObserveIndustryDisruption(gameDay, ledger)) {
      List<Object> evidenceValues = new ArrayList<Object>();
      for (org.sectorbourse.contracts.economy.EconomySectorClassificationV1 classification :
          economy.classification().results()) {
        IndustryDisruptionFacilityEvidenceV1 evidence =
            IndustryDisruptionFacilityEvidenceV1.from(classification.observation());
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("facilityId", evidence.facilityId());
        putOptionalLong(item, "monthlyIncomeMinorUnits", evidence.monthlyIncomeMinorUnits());
        putOptionalLong(
            item, "remainingDisruptedDaysMilli", evidence.remainingDisruptedDaysMilli());
        putOptionalLong(item, "permanentDamageMinorUnits", evidence.permanentDamageMinorUnits());
        putOptionalLong(item, "restartCostMinorUnits", evidence.restartCostMinorUnits());
        item.put("functional", Boolean.valueOf(evidence.functional()));
        item.put("disrupted", Boolean.valueOf(evidence.disrupted()));
        evidenceValues.add(item);
      }
      observation.put("shutdownEvidence", evidenceValues);
    }
    return LiveRuntimeJsonWriteV1.write(observation);
  }

  private static void putOptionalLong(
      Map<String, Object> target, String field, java.util.OptionalLong value) {
    target.put(field, value.isPresent() ? Long.valueOf(value.getAsLong()) : null);
  }

  /** 已持久化停产基线领先于追赶市场日时跳过旧日观察，避免把基线回退或卡死启动时钟。 */
  static boolean shouldObserveIndustryDisruption(
      long gameDay, Optional<IndustryDisruptionLedgerSnapshotV1> ledger) {
    return !ledger.isPresent() || gameDay >= ledger.get().lastGameDay();
  }
}
