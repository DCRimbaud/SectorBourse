/*
 * 职责：从一次主线程实时经济观察构建完整的下一日多标的市场包。
 * 输入：当前日、精确 instrument 集合、generation、tick 节奏、流动性和公司策略。
 * 边界：输出必须覆盖全部请求 lane 并保持同一 generation；缺失/重复行情 fail closed，本类不修改运行时或游戏经济。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.math.BigInteger;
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
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyObservationFactoryV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorConflictAdaptationEngineV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorParticipantFlowCalculatorV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorParticipantMarketDayPlanPortV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime.IndustryDisruptionValuationPortV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.FundamentalPriceAnchorPortV1;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;

/**
 * 从一次主线程实时经济观察构建完整的下一日交易包。
 *
 * <p>输入包含当前已提交日、精确 instrument 集合、活动 generation、tick 节奏、流动性/公司策略和当前经济 观察。输出必须覆盖请求的每个 lane 且保持同一
 * generation；缺失、重复或无法解释的行情会 fail closed。 本类只做读取和纯规划，不修改游戏经济、运行时、订单、账本或持久化状态。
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
  private static final long MAX_PARTICIPANT_PRICE_MOVE_BPS = 500L;
  private static final long MAX_EFFECTIVE_SPREAD_BPS = 400L;
  private static final long MIN_FLUIDITY_PPM = 100_000L;
  private static final StarsectorMarketLiquidityBootstrapProjectionV1
      LIQUIDITY_BOOTSTRAP_PROJECTION = StarsectorMarketLiquidityBootstrapProjectionV1.INSTANCE;
  private static final StarsectorMarketDayOpenQuotePortV1 DAY_OPEN_QUOTE =
      StarsectorMarketDayOpenQuotePortV1.INSTANCE;

  private final SectorAPI sector;
  private final GenerationId generationId;
  private final int ticksPerDay;
  private final StarsectorEconomyObserver economyObserver;
  private final ProjectionPortV1 projectionPort;
  private final CompanyCatalogV1 companyCatalog;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final long bootstrapSharesOutstandingUnits;
  private final Price bootstrapFallbackPrice;
  private final long boardLotSize;
  private final NpcEquityBootstrapPlanner bootstrapPlanner;
  private final ProductionPublicSignalPortV1 publicSignalPort;
  private final IndustryDisruptionValuationPortV1 industryDisruptionValuation;
  private final ParticipantMarketBootstrapServiceV1 participantBootstrapService =
      new ParticipantMarketBootstrapServiceV1(
          StarsectorPublicMarketSignalInterpreterPortV1.INSTANCE,
          StarsectorParticipantFlowCalculatorV1.INSTANCE,
          StarsectorConflictAdaptationEngineV1.INSTANCE,
          StarsectorParticipantMarketDayPlanPortV1.INSTANCE);
  private final FundamentalPriceAnchorPortV1 fundamentalPriceAnchor =
      new StarsectorFundamentalPriceAnchorPortV1();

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
    this.boardLotSize = boardLotSize;
    this.bootstrapPlanner = Objects.requireNonNull(bootstrapPlanner, "bootstrapPlanner");
    this.publicSignalPort = Objects.requireNonNull(publicSignalPort, "publicSignalPort");
    this.industryDisruptionValuation =
        Objects.requireNonNull(industryDisruptionValuation, "industryDisruptionValuation");
  }

  /** 构建并校验指定 lane 集合的完整下一日交易包；经济观察缺少任一精确 lane 时拒绝。 */
  @Override
  public MarketDayOpenBundleV1 openNextDay(long currentDayId, List<String> currentInstrumentIds) {
    return openNextDayInternal(
        currentDayId,
        Objects.requireNonNull(currentInstrumentIds, "currentInstrumentIds"),
        java.util.Collections.<String, FillStagedCommitMarketStateV1>emptyMap());
  }

  /** {@inheritDoc} */
  @Override
  public MarketDayOpenBundleV1 openNextDay(
      long currentDayId, Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
    Objects.requireNonNull(currentMarkets, "currentMarkets");
    List<String> instrumentIds = new ArrayList<String>(currentMarkets.keySet());
    Collections.sort(instrumentIds);
    return openNextDayInternal(currentDayId, instrumentIds, currentMarkets);
  }

  private MarketDayOpenBundleV1 openNextDayInternal(
      long currentDayId,
      List<String> currentInstrumentIds,
      Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
    Objects.requireNonNull(currentInstrumentIds, "currentInstrumentIds");
    if (currentDayId < 0L) {
      throw new IllegalArgumentException("currentDayId must be non-negative");
    }
    long nextDay = Math.addExact(currentDayId, 1L);
    return openDay(nextDay, currentInstrumentIds, currentMarkets);
  }

  /** 使用同一信号与参与者管线构建全新存档的首个市场日。 */
  public MarketDayOpenBundleV1 openInitialDay(long dayId, List<String> currentInstrumentIds) {
    Objects.requireNonNull(currentInstrumentIds, "currentInstrumentIds");
    if (dayId < 0L) {
      throw new IllegalArgumentException("dayId must be non-negative");
    }
    return openDay(
        dayId,
        currentInstrumentIds,
        java.util.Collections.<String, FillStagedCommitMarketStateV1>emptyMap());
  }

  private MarketDayOpenBundleV1 openDay(
      long targetDay,
      List<String> currentInstrumentIds,
      Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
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

    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    int changedMarks = 0;
    for (String instrumentId : currentInstrumentIds) {
      NpcEquityBootstrapPlanV1.SelectionV1 selection = selections.get(instrumentId);
      FillStagedCommitMarketStateV1 current = currentMarkets.get(instrumentId);
      if (selection == null && current == null) {
        throw new IllegalArgumentException(
            "next-day economy no longer contains instrument " + instrumentId);
      }
      Optional<ParticipantMarketBootstrapServiceV1.ResultV1> participant =
          participantFor(selection, current, targetDay, signalBatches.get(instrumentId));
      Price openingReference =
          current == null
              ? selection.referencePrice()
              : selection == null
                  ? current.snapshot().cleanMark()
                  : fundamentalPriceAnchor.convergeTowardAnchor(
                      movePriceByRawBps(
                          current.snapshot().cleanMark(),
                          StarsectorPlayerMarketImpactProjectionV1.INSTANCE.openPriceMoveRawBps(
                              current.impactState())),
                      selection.referencePrice());
      FillStagedCommitMarketStateV1 opened =
          selection == null
              ? frozenHaltedMarket(
                  generationId,
                  targetDay,
                  ticksPerDay,
                  instrumentId,
                  current.snapshot().cleanMark(),
                  bootstrapSharesOutstandingUnits,
                  MarketLiquidityPolicyV1.defaults(),
                  boardLotSize,
                  frozenStatusFor(current.instrumentStatus()),
                  // 停牌快照没有新的参与者开盘证据，不能把上一日 context 绑定到新 liquidity snapshot。
                  Optional
                      .<org.sectorbourse.contracts.participant.ParticipantMarketContextV1>empty())
              : nextDayMarket(
                  generationId,
                  targetDay,
                  ticksPerDay,
                  selection.instrumentId(),
                  openingReference,
                  selection.sharesOutstandingUnits(),
                  selection.liquidityPolicy(),
                  boardLotSize,
                  participant);
      markets.put(instrumentId, opened);
      if (current != null
          && !opened.snapshot().cleanMark().equals(current.snapshot().cleanMark())) {
        changedMarks++;
      }
    }
    String progress =
        "[SXB][CLOCK] day-open day="
            + targetDay
            + " markets="
            + markets.size()
            + " moved="
            + changedMarks;
    if (changedMarks == 0 && !markets.isEmpty() && !currentMarkets.isEmpty()) {
      LOG.warn(progress + " diagnostic=SXB-MARKET-FLAT-OPEN");
    } else {
      LOG.info(progress);
    }
    return new MarketDayOpenBundleV1(targetDay, markets);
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

  /** 使用规范 RateBps 原始单位推进价格，保留亚基点市场噪声。 */
  private static Price movePriceByRawBps(Price referencePrice, long moveRawBps) {
    BigInteger delta =
        BigInteger.valueOf(referencePrice.raw())
            .multiply(BigInteger.valueOf(moveRawBps))
            .divide(BigInteger.valueOf(RateBps.RATIO_DENOMINATOR));
    if (delta.signum() == 0 && moveRawBps != 0L) {
      delta = BigInteger.valueOf(moveRawBps > 0L ? 1L : -1L);
    }
    long moved =
        BigInteger.valueOf(referencePrice.raw())
            .add(delta)
            .max(BigInteger.ONE)
            .min(BigInteger.valueOf(Price.MAX_RAW))
            .longValueExact();
    return Price.ofRaw(moved);
  }

  /** 把参与者流量压力扣除战争风险后夹紧到市场日允许的开盘价格移动。 */
  static long participantOpenPriceMoveRawBps(long flowPressureRawBps, long expectedWarRiskRawBps) {
    long netPressure = Math.subtractExact(flowPressureRawBps, expectedWarRiskRawBps);
    long cap = Math.multiplyExact(MAX_PARTICIPANT_PRICE_MOVE_BPS, RateBps.RAW_PER_BPS);
    return Math.max(-cap, Math.min(cap, netPressure));
  }

  /** 将政策价差、供应压力与战争风险按基点合成；压力 ppm 必须先除以 10,000。 */
  static long effectiveSpreadBps(long baseSpreadBps, long stressPpm, long warRiskBps) {
    long pressureBps = Math.max(0L, stressPpm) / 10_000L;
    long riskPremiumBps = Math.max(0L, warRiskBps) / 2L;
    long combined = Math.max(0L, baseSpreadBps) + pressureBps + riskPremiumBps;
    return Math.min(MAX_EFFECTIVE_SPREAD_BPS, combined);
  }

  private static long multiplyPpm(long value, long ppm) {
    return BigInteger.valueOf(value)
        .multiply(BigInteger.valueOf(ppm))
        .divide(BigInteger.valueOf(RatePpm.UNIT_INTERVAL_MAX_PPM))
        .longValueExact();
  }

  private static FillStagedCommitMarketStateV1 nextDayMarket(
      GenerationId generationId,
      long dayId,
      int ticksPerDay,
      String instrumentId,
      Price referencePrice,
      long sharesOutstandingUnits,
      MarketLiquidityPolicyV1 liquidityPolicy,
      long boardLotSize) {
    return nextDayMarket(
        generationId,
        dayId,
        ticksPerDay,
        instrumentId,
        referencePrice,
        sharesOutstandingUnits,
        liquidityPolicy,
        boardLotSize,
        Optional.<ParticipantMarketBootstrapServiceV1.ResultV1>empty());
  }

  private static FillStagedCommitMarketStateV1 nextDayMarket(
      GenerationId generationId,
      long dayId,
      int ticksPerDay,
      String instrumentId,
      Price referencePrice,
      long sharesOutstandingUnits,
      MarketLiquidityPolicyV1 liquidityPolicy,
      long boardLotSize,
      Optional<ParticipantMarketBootstrapServiceV1.ResultV1> participant) {
    StarsectorMarketLiquidityBootstrapProjectionV1.ResultV1 liquidity =
        LIQUIDITY_BOOTSTRAP_PROJECTION.calculate(
            sharesOutstandingUnits, ticksPerDay, referencePrice, liquidityPolicy);
    Price adjustedReference = referencePrice;
    Price adjustedBid = liquidity.bid();
    Price adjustedAsk = liquidity.ask();
    long adjustedBaseVolume = liquidity.baseVolumeUnits();
    long adjustedTickBudget = liquidity.tickBudgetUnits();
    long adjustedPlayerBudget = liquidity.playerBudgetUnits();
    if (participant.isPresent()) {
      ParticipantFlowProjectionV1 projection = participant.get().projection();
      long warRiskRawBps =
          participant.get().context().conflictState().expectedWarRiskBps().minorUnits();
      long warRiskBps = warRiskRawBps / RateBps.RAW_PER_BPS;
      long pressureRawBps =
          participantOpenPriceMoveRawBps(
              projection.observation().flowPressureBps().minorUnits(), warRiskRawBps);
      adjustedReference = movePriceByRawBps(referencePrice, pressureRawBps);
      long stressPpm = projection.observation().liquidityStressPpm().ppm();
      long baseSpreadBps = liquidityPolicy.totalSpreadRate().ppm() / 100L;
      long effectiveSpreadBps = effectiveSpreadBps(baseSpreadBps, stressPpm, warRiskBps);
      StarsectorMarketDayOpenQuotePortV1.Quote quote =
          DAY_OPEN_QUOTE.quote(adjustedReference, effectiveSpreadBps);
      adjustedBid = quote.bid();
      adjustedAsk = quote.ask();
      long fluidityPpm =
          Math.max(
              MIN_FLUIDITY_PPM,
              RatePpm.UNIT_INTERVAL_MAX_PPM - Math.min(RatePpm.UNIT_INTERVAL_MAX_PPM, stressPpm));
      long scaledBase = multiplyPpm(liquidity.baseVolumeUnits(), fluidityPpm);
      adjustedTickBudget = Math.max(1L, scaledBase / ticksPerDay);
      try {
        adjustedBaseVolume = Math.multiplyExact(adjustedTickBudget, (long) ticksPerDay);
      } catch (ArithmeticException overflow) {
        throw new IllegalArgumentException("participant base volume overflow", overflow);
      }
      adjustedPlayerBudget = adjustedBaseVolume;
    }
    CoreSessionBootstrapSpecV1 spec =
        participant.isPresent()
            ? new CoreSessionBootstrapSpecV1(
                "runtime-market-day-open",
                generationId,
                instrumentId,
                dayId,
                ticksPerDay,
                adjustedReference,
                adjustedBid,
                adjustedAsk,
                adjustedBaseVolume,
                adjustedTickBudget,
                adjustedPlayerBudget,
                impactPolicy(),
                reservationPolicy(),
                java.util.Collections
                    .<org.sectorbourse.contracts.ledger.LedgerTransaction>emptyList(),
                boardLotSize,
                Optional.of(participant.get().openInput()),
                Optional.of(participant.get().liquidityInput()),
                Optional.of(participant.get().context()))
            : new CoreSessionBootstrapSpecV1(
                "runtime-market-day-open",
                generationId,
                instrumentId,
                dayId,
                ticksPerDay,
                adjustedReference,
                adjustedBid,
                adjustedAsk,
                adjustedBaseVolume,
                adjustedTickBudget,
                adjustedPlayerBudget,
                impactPolicy(),
                reservationPolicy(),
                java.util.Collections
                    .<org.sectorbourse.contracts.ledger.LedgerTransaction>emptyList(),
                boardLotSize);
    return CoreSessionRuntimeBootstrapFactory.createMarketState(spec);
  }

  private static FillStagedCommitMarketStateV1 frozenHaltedMarket(
      GenerationId generationId,
      long dayId,
      int ticksPerDay,
      String instrumentId,
      Price referencePrice,
      long sharesOutstandingUnits,
      MarketLiquidityPolicyV1 liquidityPolicy,
      long boardLotSize,
      InstrumentStatus status,
      Optional<org.sectorbourse.contracts.participant.ParticipantMarketContextV1>
          participantContext) {
    FillStagedCommitMarketStateV1 active =
        nextDayMarket(
            generationId,
            dayId,
            ticksPerDay,
            instrumentId,
            referencePrice,
            sharesOutstandingUnits,
            liquidityPolicy,
            boardLotSize);
    return new FillStagedCommitMarketStateV1(
        active.snapshot(),
        active.dayState(),
        active.impactState(),
        status,
        InstrumentAvailability.HALTED,
        active.executablePrice(),
        participantContext);
  }

  /**
   * 只把已有明确终态继续保留为终态；单个开盘计划缺少当日选择时只能视为暂停。
   *
   * <p>旧路径把所有缺少 economy selection 的现有市场都写成 DELIST_PENDING，导致新档开局在
   * 下一交易日后随机出现“退市中”。退市必须由公司生命周期权威状态决定，市场开盘源不能推断。
   */
  static InstrumentStatus frozenStatusFor(InstrumentStatus current) {
    return current == InstrumentStatus.DELIST_PENDING
            || current == InstrumentStatus.TERMINATION_PENDING
            || current == InstrumentStatus.SETTLED
        ? current
        : InstrumentStatus.SUSPENDED;
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        // 自然饱和曲线在当日流动性完全成交时产生约 400 bps 累计冲击；
        // 800 bps 振幅使 100 亿中位公司单笔 1000 万买单的次日冲击控制在约 0.69%。
        RateBps.ofBps(800L),
        RateBps.ofBps(800L),
        RateBps.ofBps(0L),
        FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION);
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return StarsectorOrderSettings.load();
  }
}
