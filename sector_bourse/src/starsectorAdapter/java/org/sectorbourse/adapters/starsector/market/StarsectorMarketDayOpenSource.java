/*
 * 职责：从主线程实时经济观察采集 ABI117 原始日开输入和参与者证据。
 * 输入：当前日、精确 instrument 集合、generation、tick 节奏、流动性和公司策略。
 * 边界：只输出原始 OBSERVED/FROZEN lane，不构造最终报价、预算、哈希或 lane 状态；
 * 旧完整开盘包入口保持 fail closed，最终市场状态只能由 Rust live handle 提交。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCompanySettings;
import org.sectorbourse.adapters.starsector.StarsectorMarketRuntimeSettings;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyObservationFactoryV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorConflictAdaptationEngineV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorParticipantFlowCalculatorV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorParticipantMarketDayPlanPortV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1.IndustryDisruptionValuationPortV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;

/**
 * 采集首日与下一日原始市场观察。
 *
 * <p>ABI114/117 路径只序列化原始输入，最终状态由 Rust 构造。旧完整开盘包入口始终失败关闭。
 */
public final class StarsectorMarketDayOpenSource implements MarketDayOpenSourceV1 {
  private static final Logger LOG = Logger.getLogger(StarsectorMarketDayOpenSource.class);
  private static final ProductionPublicSignalPortV1 NO_PUBLIC_SIGNALS =
      new ProductionPublicSignalPortV1() {
        @Override
        public Map<String, PublicMarketSignalBatchV1> observe(
            SectorAPI sector,
            GameEconomySnapshot economy,
            org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1 projections,
            long gameDay) {
          return Collections.emptyMap();
        }
      };
  private static final long RAW_TICK_ALLOCATION_POLICY_VERSION = 1L;
  private static final long RAW_TICK_SHARE_FACTOR_PPM = 1_000_000L;
  private static final StarsectorMarketLiquidityBootstrapProjectionV1
      LIQUIDITY_BOOTSTRAP_PROJECTION = StarsectorMarketLiquidityBootstrapProjectionV1.INSTANCE;

  private final SectorAPI sector;
  private final GenerationId generationId;
  private final int ticksPerDay;
  private final StarsectorEconomyObserver economyObserver;
  private final ProjectionPortV1 projectionPort;
  private final CompanyCatalogV1 companyCatalog;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final long bootstrapSharesOutstandingUnits;
  private final Price bootstrapFallbackPrice;
  private final NpcEquityBootstrapPlanner bootstrapPlanner;
  private final ProductionPublicSignalPortV1 publicSignalPort;
  private final IndustryDisruptionValuationPortV1 industryDisruptionValuation;
  private final ParticipantMarketBootstrapServiceV1 participantBootstrapService =
      new ParticipantMarketBootstrapServiceV1(
          StarsectorPublicMarketSignalInterpreterPortV1.INSTANCE,
          StarsectorParticipantFlowCalculatorV1.INSTANCE,
          StarsectorConflictAdaptationEngineV1.INSTANCE,
          StarsectorParticipantMarketDayPlanPortV1.INSTANCE);

  /** 创建实时开日来源；所需依赖不能为空，且 {@code ticksPerDay} 必须有效。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector, GenerationId generationId, int ticksPerDay) {
    this(
        sector,
        generationId,
        ticksPerDay,
        StarsectorCompanySettings.loadProjectionPolicy(),
        StarsectorCompanySettings.loadBootstrapSharesOutstanding(),
        StarsectorCompanySettings.loadBootstrapFallbackPrice(),
        StarsectorCompanySettings.loadBootstrapValuationPolicy(),
        StarsectorMarketRuntimeSettings.loadBoardLotSize());
  }

  /** 使用当前会话精确公司配置创建实时开日来源。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice) {
    this(
        sector,
        generationId,
        ticksPerDay,
        projectionPolicy,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        StarsectorCompanySettings.loadBootstrapValuationPolicy(),
        StarsectorMarketRuntimeSettings.loadBoardLotSize());
  }

  /** 使用当前会话精确公司、面值与 board lot 配置创建实时开日来源。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      NpcEquityBootstrapValuationPortV1 bootstrapValuationPolicy,
      long boardLotSize) {
    this(
        sector,
        generationId,
        ticksPerDay,
        new StarsectorEconomyObserver(),
        StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE,
        new NpcEquityBootstrapPlanner(
            StarsectorEquityValuationPortV1.INSTANCE,
            StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE,
            boardLotSize,
            bootstrapValuationPolicy,
            CompanyCatalogSettings.load(),
            StarsectorEquityMarketLiquidityPolicyProjectionV1.INSTANCE,
            StarsectorCompanyObservationFactoryV1.INSTANCE),
        projectionPolicy,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        bootstrapValuationPolicy,
        boardLotSize,
        CompanyCatalogSettings.load(),
        NO_PUBLIC_SIGNALS);
  }

  /** 创建带生产公开信号来源的实时开日来源。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      NpcEquityBootstrapValuationPortV1 bootstrapValuationPolicy,
      long boardLotSize,
      ProductionPublicSignalPortV1 publicSignalPort) {
    this(
        sector,
        generationId,
        ticksPerDay,
        new StarsectorEconomyObserver(),
        StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE,
        new NpcEquityBootstrapPlanner(
            StarsectorEquityValuationPortV1.INSTANCE,
            StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE,
            boardLotSize,
            bootstrapValuationPolicy,
            CompanyCatalogSettings.load(),
            StarsectorEquityMarketLiquidityPolicyProjectionV1.INSTANCE,
            StarsectorCompanyObservationFactoryV1.INSTANCE),
        projectionPolicy,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        bootstrapValuationPolicy,
        boardLotSize,
        CompanyCatalogSettings.load(),
        publicSignalPort);
  }

  /** 仅使用存档冻结开局配置创建后续开盘来源，当前设置不参与参数重建。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      CampaignStartConfigurationV1 configuration,
      ProductionPublicSignalPortV1 publicSignalPort) {
    this(
        sector,
        generationId,
        configuration.ticksPerDay(),
        configuration.companyProjectionPolicy(),
        configuration.bootstrapSharesOutstandingUnits(),
        configuration.bootstrapFallbackPrice(),
        org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings.resolveValuationPolicy(
            configuration),
        configuration.boardLotSize(),
        publicSignalPort);
  }

  /** 为测试和未来适配器注入纯规划依赖。 */
  StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      StarsectorEconomyObserver economyObserver,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapPlanner bootstrapPlanner) {
    this(
        sector,
        generationId,
        ticksPerDay,
        economyObserver,
        projectionPort,
        bootstrapPlanner,
        EconomyCompanyProjectionPolicyV1.defaultPolicy(),
        NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS,
        Price.ofRaw(10_000L),
        new StarsectorNpcEquityBootstrapValuationPortV1(),
        1L);
  }

  StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      StarsectorEconomyObserver economyObserver,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapPlanner bootstrapPlanner,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      NpcEquityBootstrapValuationPortV1 bootstrapValuationPolicy,
      long boardLotSize) {
    this(
        sector,
        generationId,
        ticksPerDay,
        economyObserver,
        projectionPort,
        bootstrapPlanner,
        projectionPolicy,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        bootstrapValuationPolicy,
        boardLotSize,
        CompanyCatalogV1.empty(),
        NO_PUBLIC_SIGNALS);
  }

  StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      StarsectorEconomyObserver economyObserver,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapPlanner bootstrapPlanner,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      NpcEquityBootstrapValuationPortV1 bootstrapValuationPolicy,
      long boardLotSize,
      CompanyCatalogV1 companyCatalog,
      ProductionPublicSignalPortV1 publicSignalPort) {
    this(
        sector,
        generationId,
        ticksPerDay,
        economyObserver,
        projectionPort,
        bootstrapPlanner,
        projectionPolicy,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        bootstrapValuationPolicy,
        boardLotSize,
        companyCatalog,
        publicSignalPort,
        StarsectorIndustryDisruptionValuationPortV1.INSTANCE);
  }

  StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      int ticksPerDay,
      StarsectorEconomyObserver economyObserver,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapPlanner bootstrapPlanner,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      NpcEquityBootstrapValuationPortV1 bootstrapValuationPolicy,
      long boardLotSize,
      CompanyCatalogV1 companyCatalog,
      ProductionPublicSignalPortV1 publicSignalPort,
      IndustryDisruptionValuationPortV1 industryDisruptionValuation) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    if (ticksPerDay < 1 || ticksPerDay > 4096) {
      throw new IllegalArgumentException("ticksPerDay must be between 1 and 4096");
    }
    this.ticksPerDay = ticksPerDay;
    this.economyObserver = Objects.requireNonNull(economyObserver, "economyObserver");
    this.projectionPort = Objects.requireNonNull(projectionPort, "projectionPort");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
    this.projectionPolicy = Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    if (bootstrapSharesOutstandingUnits <= 0L) {
      throw new IllegalArgumentException("bootstrapSharesOutstandingUnits must be positive");
    }
    this.bootstrapSharesOutstandingUnits = bootstrapSharesOutstandingUnits;
    this.bootstrapFallbackPrice =
        Objects.requireNonNull(bootstrapFallbackPrice, "bootstrapFallbackPrice");
    if (bootstrapFallbackPrice.raw() <= 0L) {
      throw new IllegalArgumentException("bootstrapFallbackPrice must be positive");
    }
    if (boardLotSize <= 0L) {
      throw new IllegalArgumentException("boardLotSize must be positive");
    }
    Objects.requireNonNull(bootstrapValuationPolicy, "bootstrapValuationPolicy");
    this.bootstrapPlanner = Objects.requireNonNull(bootstrapPlanner, "bootstrapPlanner");
    this.publicSignalPort = Objects.requireNonNull(publicSignalPort, "publicSignalPort");
    this.industryDisruptionValuation =
        Objects.requireNonNull(industryDisruptionValuation, "industryDisruptionValuation");
  }

  /** 已退役的完整下一日交易包入口；生产调用 fail closed，改用 {@link #observeRawNextDay}。 */
  @Override
  public MarketDayOpenBundleV1 openNextDay(long currentDayId, List<String> currentInstrumentIds) {
    throw new IllegalStateException(
        "derived day-open bundles are retired; submit raw day-open observations");
  }

  /** 已退役的完整下一日交易包入口；生产调用 fail closed。 */
  @Override
  public MarketDayOpenBundleV1 openNextDay(
      long currentDayId, Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
    throw new IllegalStateException(
        "derived day-open bundles are retired; submit raw day-open observations");
  }

  /**
   * 为下一市场日收集原始观察和冻结策略输入，不构造任何最终报价、预算、哈希或 lane 状态。
   *
   * @param currentDayId 当前已提交市场日
   * @param currentMarkets 当前已提交 lane 投影，仅用于参与者上下文和前一快照身份
   * @return 可直接放入 ABI117 请求的严格原始观察
   */
  public RawDayOpenPlanV1 observeRawNextDay(
      long currentDayId, Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
    Objects.requireNonNull(currentMarkets, "currentMarkets");
    if (currentDayId < 0L) {
      throw new IllegalArgumentException("currentDayId must be non-negative");
    }
    long targetDay = Math.addExact(currentDayId, 1L);
    List<String> instrumentIds = new ArrayList<String>(currentMarkets.keySet());
    Collections.sort(instrumentIds);
    return observeRawDay(targetDay, instrumentIds, currentMarkets);
  }

  /**
   * 为新存档首个市场日收集与下一日相同格式的原始观察，不构造最终报价、预算、哈希或 lane 状态。
   *
   * @param dayId 首日市场日
   * @param instrumentIds 已选定的初始股票工具
   * @return 可直接提交给 Rust 首日 bootstrap 的原始观察
   */
  public RawDayOpenPlanV1 observeRawInitialDay(long dayId, List<String> instrumentIds) {
    Objects.requireNonNull(instrumentIds, "instrumentIds");
    if (dayId < 0L || instrumentIds.isEmpty()) {
      throw new IllegalArgumentException("dayId must be non-negative and instruments non-empty");
    }
    List<String> sortedInstrumentIds = new ArrayList<String>(instrumentIds);
    Collections.sort(sortedInstrumentIds);
    return observeRawDay(
        dayId,
        sortedInstrumentIds,
        java.util.Collections.<String, FillStagedCommitMarketStateV1>emptyMap());
  }

  private RawDayOpenPlanV1 observeRawDay(
      long targetDay,
      List<String> instrumentIds,
      Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
    DayInputs inputs = collectDayInputs(targetDay, instrumentIds);
    List<Object> lanes = new ArrayList<Object>();
    TreeMap<String, ParticipantMarketContextV1> contexts =
        new TreeMap<String, ParticipantMarketContextV1>();
    for (String instrumentId : instrumentIds) {
      NpcEquityBootstrapPlanV1.SelectionV1 selection = inputs.selections.get(instrumentId);
      FillStagedCommitMarketStateV1 current = currentMarkets.get(instrumentId);
      if (selection == null && current == null) {
        throw new IllegalArgumentException(
            "day-open economy no longer contains instrument " + instrumentId);
      }
      if (selection == null) {
        lanes.add(encodeFrozenRawLane(instrumentId));
        continue;
      }
      ParticipantMarketBootstrapServiceV1.ResultV1 participant =
          participantFor(selection, current, targetDay, inputs.signalBatches.get(instrumentId))
              .orElseThrow(
                  () ->
                      new IllegalStateException(
                          "selected instrument is missing participant observation"));
      contexts.put(instrumentId, participant.context());
      lanes.add(encodeObservedRawLane(selection, participant));
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("dayId", Long.valueOf(targetDay));
    root.put("lanes", lanes);
    return new RawDayOpenPlanV1(
        targetDay, LiveRuntimeJsonWriteV1.write(root), Collections.unmodifiableMap(contexts));
  }

  private DayInputs collectDayInputs(long targetDay, List<String> currentInstrumentIds) {
    boolean catalogMode =
        !companyCatalog.entries().isEmpty()
            && CompanyCatalogIdentityModeV1.catalogMarketSet(currentInstrumentIds);
    GameEconomySnapshot economy = economyObserver.observe(sector);
    CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
    EconomyCompanyProjectionBatchV1 projections =
        projectionPort.project(
            economy.classification(), projectionPolicy, activeCatalog, targetDay);
    Map<String, IndustryDisruptionProjectionV1> disruptionsByInstrument =
        industryDisruptionValuation.projectForCompanies(projections, economy.classification());
    NpcEquityBootstrapPlanV1 plan =
        bootstrapPlanner.plan(
            projections,
            disruptionsByInstrument,
            targetDay,
            bootstrapFallbackPrice,
            bootstrapSharesOutstandingUnits);
    Map<String, PublicMarketSignalBatchV1> signalBatches =
        Objects.requireNonNull(
            publicSignalPort.observe(sector, economy, projections, targetDay),
            "publicSignalBatches");
    Map<String, NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new LinkedHashMap<String, NpcEquityBootstrapPlanV1.SelectionV1>();
    for (NpcEquityBootstrapPlanV1.SelectionV1 selection : plan.selections()) {
      selections.put(selection.instrumentId(), selection);
    }
    return new DayInputs(selections, signalBatches);
  }

  private static Map<String, Object> encodeObservedRawLane(
      NpcEquityBootstrapPlanV1.SelectionV1 selection,
      ParticipantMarketBootstrapServiceV1.ResultV1 participant) {
    Map<String, Object> lane = new LinkedHashMap<String, Object>();
    lane.put("kind", "OBSERVED");
    lane.put("instrumentId", selection.instrumentId());
    lane.put("externalReferencePriceRaw", Long.valueOf(selection.referencePrice().raw()));
    lane.put("sharesOutstandingUnits", Long.valueOf(selection.sharesOutstandingUnits()));
    lane.put("liquidityPolicy", encodeLiquidityPolicy(selection.liquidityPolicy()));
    lane.put("tickAllocationPolicyVersion", Long.valueOf(RAW_TICK_ALLOCATION_POLICY_VERSION));
    lane.put("tickShareFactorPpm", Long.valueOf(RAW_TICK_SHARE_FACTOR_PPM));
    lane.put("companyEvidenceHash", selection.companyEvidenceHash());
    lane.put("valuationEvidenceHash", selection.valuationEvidenceHash());
    lane.put("participant", encodeParticipantObservation(participant));
    return lane;
  }

  private Map<String, Object> encodeFrozenRawLane(String instrumentId) {
    Map<String, Object> lane = new LinkedHashMap<String, Object>();
    lane.put("kind", "FROZEN");
    lane.put("instrumentId", instrumentId);
    lane.put("sharesOutstandingUnits", Long.valueOf(bootstrapSharesOutstandingUnits));
    lane.put("liquidityPolicy", encodeLiquidityPolicy(MarketLiquidityPolicyV1.defaults()));
    lane.put("tickAllocationPolicyVersion", Long.valueOf(RAW_TICK_ALLOCATION_POLICY_VERSION));
    lane.put("tickShareFactorPpm", Long.valueOf(RAW_TICK_SHARE_FACTOR_PPM));
    return lane;
  }

  private static Map<String, Object> encodeLiquidityPolicy(MarketLiquidityPolicyV1 policy) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("dailyLiquidityRatePpm", Long.valueOf(policy.dailyLiquidityRate().ppm()));
    encoded.put("totalSpreadRatePpm", Long.valueOf(policy.totalSpreadRate().ppm()));
    encoded.put("maximumDailyVolumeUnits", Long.valueOf(policy.maximumDailyVolumeUnits()));
    return encoded;
  }

  private static Map<String, Object> encodeParticipantObservation(
      ParticipantMarketBootstrapServiceV1.ResultV1 participant) {
    ParticipantOpenInput open = participant.openInput();
    ParticipantLiquidityInput liquidity = participant.liquidityInput();
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put(
        "expectedWarRiskBpsMinorUnits",
        Long.valueOf(participant.context().conflictState().expectedWarRiskBps().minorUnits()));
    encoded.put("previousLiquiditySnapshotHash", liquidity.previousLiquiditySnapshotHash());
    Map<String, Object> openFields = new LinkedHashMap<String, Object>();
    openFields.put("inputId", open.inputId());
    openFields.put("configHash", open.configHash());
    openFields.put("participantPolicyVersion", Long.valueOf(open.participantPolicyVersion()));
    openFields.put("instrumentStateVersion", Long.valueOf(open.instrumentStateVersion()));
    openFields.put("participantStateHash", open.participantStateHash());
    openFields.put(
        "previousDaySummaryHash",
        open.previousDaySummaryHash().isPresent() ? open.previousDaySummaryHash().get() : null);
    openFields.put("retailActivityDeltaPpm", Long.valueOf(open.retailActivityDeltaPpm().ppm()));
    openFields.put(
        "institutionActivityDeltaPpm", Long.valueOf(open.institutionActivityDeltaPpm().ppm()));
    openFields.put("factionActivityDeltaPpm", Long.valueOf(open.factionActivityDeltaPpm().ppm()));
    openFields.put("retailParticipationPpm", Long.valueOf(open.retailParticipationPpm().ppm()));
    openFields.put(
        "institutionParticipationPpm", Long.valueOf(open.institutionParticipationPpm().ppm()));
    openFields.put("factionParticipationPpm", Long.valueOf(open.factionParticipationPpm().ppm()));
    openFields.put(
        "externalFlowPressureBpsMinorUnits",
        Long.valueOf(open.externalFlowPressureBps().minorUnits()));
    openFields.put("attentionPpm", Long.valueOf(open.attentionPpm().ppm()));
    openFields.put("liquidityStressPpm", Long.valueOf(open.liquidityStressPpm().ppm()));
    openFields.put("borrowSupplyHintUnits", Long.valueOf(open.borrowSupplyHintUnits().units()));
    openFields.put("dataQuality", open.dataQuality().name());
    encoded.put("open", openFields);
    Map<String, Object> liquidityFields = new LinkedHashMap<String, Object>();
    liquidityFields.put("inputId", liquidity.inputId());
    liquidityFields.put("retailFlowPpm", Long.valueOf(liquidity.retailFlowPpm().ppm()));
    liquidityFields.put("institutionFlowPpm", Long.valueOf(liquidity.institutionFlowPpm().ppm()));
    liquidityFields.put("factionFlowPpm", Long.valueOf(liquidity.factionFlowPpm().ppm()));
    liquidityFields.put(
        "retailParticipationPpm", Long.valueOf(liquidity.retailParticipationPpm().ppm()));
    liquidityFields.put(
        "institutionParticipationPpm", Long.valueOf(liquidity.institutionParticipationPpm().ppm()));
    liquidityFields.put(
        "factionParticipationPpm", Long.valueOf(liquidity.factionParticipationPpm().ppm()));
    liquidityFields.put(
        "flowPressureBpsMinorUnits", Long.valueOf(liquidity.flowPressureBps().minorUnits()));
    encoded.put("liquidity", liquidityFields);
    return encoded;
  }

  private Optional<ParticipantMarketBootstrapServiceV1.ResultV1> participantFor(
      NpcEquityBootstrapPlanV1.SelectionV1 selection,
      FillStagedCommitMarketStateV1 current,
      long dayId,
      PublicMarketSignalBatchV1 signalBatch) {
    if (selection == null) {
      return Optional.empty();
    }
    List<org.sectorbourse.contracts.participant.PublicMarketSignalV1> signals =
        mergeActiveSignals(
            current == null
                ? Optional
                    .<org.sectorbourse.contracts.participant.ParticipantMarketContextV1>empty()
                : current.participantContext(),
            signalBatch,
            dayId);
    Optional<PublicMarketSignalBatchV1> effectiveSignals =
        signals.isEmpty()
            ? Optional.<PublicMarketSignalBatchV1>empty()
            : Optional.of(new PublicMarketSignalBatchV1(selection.instrumentId(), signals));
    StarsectorMarketLiquidityBootstrapProjectionV1.ResultV1 baseLiquidity =
        LIQUIDITY_BOOTSTRAP_PROJECTION.calculate(
            selection.sharesOutstandingUnits(),
            ticksPerDay,
            selection.referencePrice(),
            selection.liquidityPolicy());
    String previousSnapshotHash =
        current == null
            ? org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH
            : current.snapshot().snapshotHash();
    long seed = Long.parseUnsignedLong(selection.valuationEvidenceHash().substring(0, 16), 16);
    return Optional.of(
        participantBootstrapService.create(
            generationId.value(),
            selection.instrumentId(),
            dayId,
            seed,
            selection.sharesOutstandingUnits(),
            baseLiquidity.baseVolumeUnits(),
            selection.companyEvidenceHash(),
            selection.valuationEvidenceHash(),
            current == null
                ? Optional.<String>empty()
                : Optional.of(current.snapshot().snapshotHash()),
            previousSnapshotHash,
            effectiveSignals,
            current == null
                ? Optional
                    .<org.sectorbourse.contracts.participant.ParticipantMarketContextV1>empty()
                : current.participantContext()));
  }

  static List<org.sectorbourse.contracts.participant.PublicMarketSignalV1> mergeActiveSignals(
      Optional<org.sectorbourse.contracts.participant.ParticipantMarketContextV1> previousContext,
      PublicMarketSignalBatchV1 signalBatch,
      long dayId) {
    Map<String, org.sectorbourse.contracts.participant.PublicMarketSignalV1> previousSignals =
        new TreeMap<String, org.sectorbourse.contracts.participant.PublicMarketSignalV1>();
    Map<String, org.sectorbourse.contracts.participant.PublicMarketSignalV1> currentSignals =
        new TreeMap<String, org.sectorbourse.contracts.participant.PublicMarketSignalV1>();
    if (previousContext.isPresent()) {
      for (org.sectorbourse.contracts.participant.PublicMarketSignalV1 signal :
          previousContext.get().sourceSignals()) {
        if (signal.activeOn(dayId)) {
          previousSignals.put(signal.sourceId(), signal);
        }
      }
    }
    if (signalBatch != null) {
      for (org.sectorbourse.contracts.participant.PublicMarketSignalV1 signal :
          signalBatch.signals()) {
        if (signal.activeOn(dayId)) {
          currentSignals.put(signal.sourceId(), signal);
        }
      }
    }

    TreeSet<String> currentConditionSources = new TreeSet<String>();
    for (String sourceId : currentSignals.keySet()) {
      if (isMarketConditionSource(sourceId) && !isMarketConditionRecovery(sourceId)) {
        currentConditionSources.add(sourceId);
      }
    }

    Map<String, org.sectorbourse.contracts.participant.PublicMarketSignalV1> mergedSignals =
        new TreeMap<String, org.sectorbourse.contracts.participant.PublicMarketSignalV1>();
    for (org.sectorbourse.contracts.participant.PublicMarketSignalV1 previous :
        previousSignals.values()) {
      if (isMarketConditionSource(previous.sourceId())) {
        if (isMarketConditionRecovery(previous.sourceId())) {
          String recoveredSource = baseMarketConditionSource(previous.sourceId());
          if (!currentConditionSources.contains(recoveredSource)) {
            mergedSignals.put(previous.sourceId(), previous);
          }
        } else if (currentConditionSources.contains(previous.sourceId())) {
          mergedSignals.put(previous.sourceId(), previous);
        }
      } else {
        mergedSignals.put(previous.sourceId(), previous);
      }
    }
    mergedSignals.putAll(currentSignals);

    for (org.sectorbourse.contracts.participant.PublicMarketSignalV1 previous :
        previousSignals.values()) {
      if (isMarketConditionSource(previous.sourceId())
          && !isMarketConditionRecovery(previous.sourceId())
          && !currentConditionSources.contains(previous.sourceId())) {
        String recoverySource = recoverySourceId(previous.sourceId());
        if (!mergedSignals.containsKey(recoverySource)) {
          mergedSignals.put(recoverySource, recoverySignal(previous, dayId));
        }
      }
    }
    return Collections.unmodifiableList(
        new ArrayList<org.sectorbourse.contracts.participant.PublicMarketSignalV1>(
            mergedSignals.values()));
  }

  private static boolean isMarketConditionSource(String sourceId) {
    return sourceId.startsWith("sxb.condition.");
  }

  private static boolean isMarketConditionRecovery(String sourceId) {
    return sourceId.endsWith(".recovery");
  }

  private static String baseMarketConditionSource(String recoverySourceId) {
    return recoverySourceId.substring(0, recoverySourceId.length() - ".recovery".length());
  }

  private static String recoverySourceId(String sourceId) {
    return sourceId + ".recovery";
  }

  private static org.sectorbourse.contracts.participant.PublicMarketSignalV1 recoverySignal(
      org.sectorbourse.contracts.participant.PublicMarketSignalV1 previous, long dayId) {
    long pressure = previous.pressureDeltaBps().minorUnits();
    long inversePressure =
        Math.max(-RateBps.MAX_MINOR_UNITS, Math.min(RateBps.MAX_MINOR_UNITS, -pressure));
    return org.sectorbourse.contracts.participant.PublicMarketSignalV1.create(
        previous.schemaVersion(),
        previous.canonicalEncodingVersion(),
        org.sectorbourse.contracts.participant.PublicMarketSignalKindV1.MARKET_RECOVERY,
        recoverySourceId(previous.sourceId()),
        dayId,
        previous.marketId(),
        previous.factionId(),
        previous.relatedCommodityId(),
        previous.attentionDeltaPpm(),
        RateBps.ofMinorUnits(inversePressure),
        RatePpm.ofUnitInterval(0L),
        RatePpm.ofUnitInterval(0L),
        previous.sourceWeightPpm(),
        5);
  }

  /** 下一市场日的原始观察计划和仅用于后续参与者规划的上下文。 */
  public static final class RawDayOpenPlanV1 {
    private final long dayId;
    private final String dayJson;
    private final Map<String, ParticipantMarketContextV1> contexts;

    private RawDayOpenPlanV1(
        long dayId, String dayJson, Map<String, ParticipantMarketContextV1> contexts) {
      this.dayId = dayId;
      this.dayJson = Objects.requireNonNull(dayJson, "dayJson");
      this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    /** 返回目标市场日。 */
    public long dayId() {
      return dayId;
    }

    /** 返回可直接放入 ABI117 {@code dayOpenFacts} 数组的原始观察对象。 */
    public String dayJson() {
      return dayJson;
    }

    /** 返回下一轮参与者规划需要的上下文，按标的排序。 */
    public Map<String, ParticipantMarketContextV1> participantContexts() {
      return contexts;
    }
  }

  private static final class DayInputs {
    private final Map<String, NpcEquityBootstrapPlanV1.SelectionV1> selections;
    private final Map<String, PublicMarketSignalBatchV1> signalBatches;

    private DayInputs(
        Map<String, NpcEquityBootstrapPlanV1.SelectionV1> selections,
        Map<String, PublicMarketSignalBatchV1> signalBatches) {
      this.selections = Objects.requireNonNull(selections, "selections");
      this.signalBatches = Objects.requireNonNull(signalBatches, "signalBatches");
    }
  }
}
