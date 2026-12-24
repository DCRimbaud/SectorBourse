/*
 * 职责：从主线程实时经济观察采集 ABI117 原始日开输入、参与者载荷和信号批次输入。
 * 输入：当前日、精确 instrument 集合、generation、tick 节奏、流动性和公司策略。
 * 边界：只输出原始 OBSERVED/FROZEN lane，不构造最终报价、预算或 lane 状态；信号合并保持既有输入语义，
 * 上下文关系与哈希由 Rust 校验，最终市场状态只能由 Rust live handle 提交。
 * 已退役完整开盘包入口保持 fail closed。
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
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorNpcEquityBootstrapClientV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorPublicMarketSignalAdapter;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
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
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;
import sxb.protocol.SxbHostRuntimeBootstrapFirstDayObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapParticipantLiquidityObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapParticipantObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapParticipantOpenObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1KindV1;
import sxb.protocol.SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T;
import sxb.protocol.SxbMarketAdvanceLiquidityPolicyDtoV1T;
import sxb.protocol.SxbMarketAdvanceParticipantLiquidityObservationDtoV1T;
import sxb.protocol.SxbMarketAdvanceParticipantObservationDtoV1T;
import sxb.protocol.SxbMarketAdvanceParticipantOpenObservationDtoV1T;
import sxb.protocol.SxbMarketAdvanceRawDayOpenLaneDtoV1KindV1;
import sxb.protocol.SxbMarketAdvanceRawDayOpenLaneDtoV1T;
import sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;

/**
 * 采集首日与下一日原始市场观察。
 *
 * <p>ABI114/117 路径只序列化原始输入，最终状态由 Rust 构造。旧完整开盘包入口始终失败关闭。
 */
public final class StarsectorMarketDayOpenSource implements MarketDayOpenSourceV1 {
  private static final Logger LOG = Logger.getLogger(StarsectorMarketDayOpenSource.class);
  private static final long RAW_TICK_ALLOCATION_POLICY_VERSION = 1L;
  private static final long RAW_TICK_SHARE_FACTOR_PPM = 1_000_000L;
  private static final StarsectorMarketLiquidityBootstrapProjectionV1
      LIQUIDITY_BOOTSTRAP_PROJECTION = StarsectorMarketLiquidityBootstrapProjectionV1.INSTANCE;

  private final SectorAPI sector;
  private final GenerationId generationId;
  private final CampaignStartConfigurationV1 campaignStartConfiguration;
  private final int ticksPerDay;
  private final StarsectorEconomyObserver economyObserver;
  private final StarsectorEconomyCompanyProjectionAdapterV1 projectionPort;
  private final CompanyCatalogV1 companyCatalog;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final long bootstrapSharesOutstandingUnits;
  private final Price bootstrapFallbackPrice;
  private final SxbNpcEquityBootstrapPlanValuationPolicyViewV1T bootstrapValuationPolicy;
  private final StarsectorNpcEquityBootstrapClientV1 bootstrapClient;
  private final StarsectorPublicMarketSignalAdapter publicSignalAdapter;
  private final ParticipantMarketBootstrapServiceV1 participantBootstrapService =
      new ParticipantMarketBootstrapServiceV1();

  /** 仅使用存档冻结开局配置创建后续开盘来源，当前设置不参与参数重建。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      CampaignStartConfigurationV1 configuration,
      StarsectorPublicMarketSignalAdapter publicSignalAdapter) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.campaignStartConfiguration = Objects.requireNonNull(configuration, "configuration");
    this.ticksPerDay = configuration.ticksPerDay();
    this.economyObserver = new StarsectorEconomyObserver();
    this.projectionPort = StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE;
    this.companyCatalog = CompanyCatalogSettings.load();
    this.projectionPolicy =
        Objects.requireNonNull(configuration.companyProjectionPolicy(), "companyProjectionPolicy");
    this.bootstrapSharesOutstandingUnits = configuration.bootstrapSharesOutstandingUnits();
    this.bootstrapFallbackPrice = configuration.bootstrapFallbackPrice();
    this.bootstrapValuationPolicy =
        org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings.resolveValuationPolicy(
            configuration);
    this.bootstrapClient = StarsectorNpcEquityBootstrapClientV1.INSTANCE;
    this.publicSignalAdapter = Objects.requireNonNull(publicSignalAdapter, "publicSignalAdapter");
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
   * @param currentMarkets 按工具身份排序的当前已提交 lane 投影，仅用于参与者上下文和前一快照身份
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
    return observeRawDay(targetDay, instrumentIds, currentMarkets, null);
  }

  /**
   * 为新存档首个市场日收集与下一日相同格式的原始观察，不构造最终报价、预算、哈希或 lane 状态。
   *
   * @param dayId 首日市场日
   * @param bootstrapMarkets Rust ABI126 已截取、排序并附带证据的初始市场列表
   * @return 可直接提交给 Rust 首日 bootstrap 的原始观察
   */
  public RawDayOpenPlanV1 observeRawInitialDay(
      long dayId, List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets) {
    Objects.requireNonNull(bootstrapMarkets, "bootstrapMarkets");
    if (dayId < 0L || bootstrapMarkets.isEmpty()) {
      throw new IllegalArgumentException("dayId must be non-negative and instruments non-empty");
    }
    List<String> instrumentIds = new ArrayList<String>(bootstrapMarkets.size());
    Map<String, NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new LinkedHashMap<String, NpcEquityBootstrapPlanV1.SelectionV1>();
    for (NpcEquityBootstrapPlanV1.SelectionV1 selection : bootstrapMarkets) {
      instrumentIds.add(selection.instrumentId());
      selections.put(selection.instrumentId(), selection);
    }
    return observeRawDay(
        dayId,
        instrumentIds,
        java.util.Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
        selections);
  }

  private RawDayOpenPlanV1 observeRawDay(
      long targetDay,
      List<String> instrumentIds,
      Map<String, FillStagedCommitMarketStateV1> currentMarkets,
      Map<String, NpcEquityBootstrapPlanV1.SelectionV1> initialSelections) {
    DayInputs inputs = collectDayInputs(targetDay, instrumentIds, initialSelections);
    List<SxbMarketAdvanceRawDayOpenLaneDtoV1T> lanes =
        new ArrayList<SxbMarketAdvanceRawDayOpenLaneDtoV1T>();
    Map<String, ParticipantMarketContextV1> contexts =
        new LinkedHashMap<String, ParticipantMarketContextV1>();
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
    SxbMarketAdvanceRawDayOpenObservationDtoV1T observation =
        new SxbMarketAdvanceRawDayOpenObservationDtoV1T();
    observation.setDayId(targetDay);
    observation.setLanes(lanes.toArray(new SxbMarketAdvanceRawDayOpenLaneDtoV1T[0]));
    return new RawDayOpenPlanV1(targetDay, observation, Collections.unmodifiableMap(contexts));
  }

  private DayInputs collectDayInputs(
      long targetDay,
      List<String> currentInstrumentIds,
      Map<String, NpcEquityBootstrapPlanV1.SelectionV1> initialSelections) {
    boolean catalogMode =
        !companyCatalog.entries().isEmpty()
            && CompanyCatalogIdentityModeV1.catalogMarketSet(currentInstrumentIds);
    GameEconomySnapshot economy = economyObserver.observe(sector);
    CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
    EconomyCompanyProjectionBatchV1 projections =
        projectionPort.project(
            economy.classification(), projectionPolicy, activeCatalog, targetDay);
    Map<String, NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new LinkedHashMap<String, NpcEquityBootstrapPlanV1.SelectionV1>();
    if (initialSelections != null) {
      selections.putAll(initialSelections);
    } else {
      NpcEquityBootstrapPlanV1 plan =
          bootstrapClient
              .plan(
                  economy.classification(),
                  projectionPolicy,
                  activeCatalog,
                  targetDay,
                  bootstrapValuationPolicy,
                  bootstrapFallbackPrice,
                  campaignStartConfiguration)
              .plan();
      for (NpcEquityBootstrapPlanV1.SelectionV1 selection : plan.selections()) {
        selections.put(selection.instrumentId(), selection);
      }
    }
    Map<String, PublicMarketSignalBatchV1> signalBatches =
        Objects.requireNonNull(
            publicSignalAdapter.observe(sector, economy, projections, targetDay),
            "publicSignalBatches");
    return new DayInputs(selections, signalBatches);
  }

  private static SxbMarketAdvanceRawDayOpenLaneDtoV1T encodeObservedRawLane(
      NpcEquityBootstrapPlanV1.SelectionV1 selection,
      ParticipantMarketBootstrapServiceV1.ResultV1 participant) {
    SxbMarketAdvanceRawDayOpenLaneDtoV1T lane = new SxbMarketAdvanceRawDayOpenLaneDtoV1T();
    lane.setKind(SxbMarketAdvanceRawDayOpenLaneDtoV1KindV1.Observed);
    lane.setInstrumentId(selection.instrumentId());
    lane.setExternalReferencePriceRaw(selection.referencePrice().raw());
    lane.setSharesOutstandingUnits(selection.sharesOutstandingUnits());
    lane.setLiquidityPolicy(encodeLiquidityPolicy(selection.liquidityPolicy()));
    lane.setTickAllocationPolicyVersion(RAW_TICK_ALLOCATION_POLICY_VERSION);
    lane.setTickShareFactorPpm(RAW_TICK_SHARE_FACTOR_PPM);
    lane.setCompanyEvidenceHash(selection.companyEvidenceHash());
    lane.setValuationEvidenceHash(selection.valuationEvidenceHash());
    lane.setParticipant(encodeParticipantObservation(participant));
    return lane;
  }

  private SxbMarketAdvanceRawDayOpenLaneDtoV1T encodeFrozenRawLane(String instrumentId) {
    SxbMarketAdvanceRawDayOpenLaneDtoV1T lane = new SxbMarketAdvanceRawDayOpenLaneDtoV1T();
    lane.setKind(SxbMarketAdvanceRawDayOpenLaneDtoV1KindV1.Frozen);
    lane.setInstrumentId(instrumentId);
    lane.setSharesOutstandingUnits(bootstrapSharesOutstandingUnits);
    lane.setLiquidityPolicy(encodeLiquidityPolicy(MarketLiquidityPolicyV1.defaults()));
    lane.setTickAllocationPolicyVersion(RAW_TICK_ALLOCATION_POLICY_VERSION);
    lane.setTickShareFactorPpm(RAW_TICK_SHARE_FACTOR_PPM);
    return lane;
  }

  private static SxbMarketAdvanceLiquidityPolicyDtoV1T encodeLiquidityPolicy(
      MarketLiquidityPolicyV1 policy) {
    SxbMarketAdvanceLiquidityPolicyDtoV1T encoded = new SxbMarketAdvanceLiquidityPolicyDtoV1T();
    encoded.setDailyLiquidityRatePpm(policy.dailyLiquidityRate().ppm());
    encoded.setTotalSpreadRatePpm(policy.totalSpreadRate().ppm());
    encoded.setMaximumDailyVolumeUnits(policy.maximumDailyVolumeUnits());
    return encoded;
  }

  private static SxbMarketAdvanceParticipantObservationDtoV1T encodeParticipantObservation(
      ParticipantMarketBootstrapServiceV1.ResultV1 participant) {
    ParticipantOpenInput open = participant.openInput();
    ParticipantLiquidityInput liquidity = participant.liquidityInput();
    SxbMarketAdvanceParticipantOpenObservationDtoV1T openFields =
        new SxbMarketAdvanceParticipantOpenObservationDtoV1T();
    openFields.setInputId(open.inputId());
    openFields.setConfigHash(open.configHash());
    openFields.setParticipantPolicyVersion(open.participantPolicyVersion());
    openFields.setInstrumentStateVersion(open.instrumentStateVersion());
    openFields.setParticipantStateHash(open.participantStateHash());
    openFields.setHasPreviousDaySummaryHash(true);
    openFields.setPreviousDaySummaryHashIsNull(!open.previousDaySummaryHash().isPresent());
    if (open.previousDaySummaryHash().isPresent()) {
      openFields.setPreviousDaySummaryHash(open.previousDaySummaryHash().get());
    }
    openFields.setRetailActivityDeltaPpm(open.retailActivityDeltaPpm().ppm());
    openFields.setInstitutionActivityDeltaPpm(open.institutionActivityDeltaPpm().ppm());
    openFields.setFactionActivityDeltaPpm(open.factionActivityDeltaPpm().ppm());
    openFields.setRetailParticipationPpm(open.retailParticipationPpm().ppm());
    openFields.setInstitutionParticipationPpm(open.institutionParticipationPpm().ppm());
    openFields.setFactionParticipationPpm(open.factionParticipationPpm().ppm());
    openFields.setExternalFlowPressureBpsMinorUnits(open.externalFlowPressureBps().minorUnits());
    openFields.setAttentionPpm(open.attentionPpm().ppm());
    openFields.setLiquidityStressPpm(open.liquidityStressPpm().ppm());
    openFields.setBorrowSupplyHintUnits(open.borrowSupplyHintUnits().units());
    openFields.setDataQuality(open.dataQuality().name());
    SxbMarketAdvanceParticipantLiquidityObservationDtoV1T liquidityFields =
        new SxbMarketAdvanceParticipantLiquidityObservationDtoV1T();
    liquidityFields.setInputId(liquidity.inputId());
    liquidityFields.setRetailFlowPpm(liquidity.retailFlowPpm().ppm());
    liquidityFields.setInstitutionFlowPpm(liquidity.institutionFlowPpm().ppm());
    liquidityFields.setFactionFlowPpm(liquidity.factionFlowPpm().ppm());
    liquidityFields.setRetailParticipationPpm(liquidity.retailParticipationPpm().ppm());
    liquidityFields.setInstitutionParticipationPpm(liquidity.institutionParticipationPpm().ppm());
    liquidityFields.setFactionParticipationPpm(liquidity.factionParticipationPpm().ppm());
    liquidityFields.setFlowPressureBpsMinorUnits(liquidity.flowPressureBps().minorUnits());
    SxbMarketAdvanceParticipantObservationDtoV1T encoded =
        new SxbMarketAdvanceParticipantObservationDtoV1T();
    encoded.setExpectedWarRiskBpsMinorUnits(
        participant.context().conflictState().expectedWarRiskBps().minorUnits());
    encoded.setPreviousLiquiditySnapshotHash(liquidity.previousLiquiditySnapshotHash());
    encoded.setOpen(openFields);
    encoded.setLiquidity(liquidityFields);
    encoded.setContextPayload(participant.context().canonicalPayload());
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
    private final SxbMarketAdvanceRawDayOpenObservationDtoV1T advanceObservation;
    private final Map<String, ParticipantMarketContextV1> contexts;

    private RawDayOpenPlanV1(
        long dayId,
        SxbMarketAdvanceRawDayOpenObservationDtoV1T advanceObservation,
        Map<String, ParticipantMarketContextV1> contexts) {
      this.dayId = dayId;
      this.advanceObservation = Objects.requireNonNull(advanceObservation, "advanceObservation");
      this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    /** 返回目标市场日。 */
    public long dayId() {
      return dayId;
    }

    /** 返回可直接放入 ABI117 {@code dayOpenFacts} 数组的强类型原始观察。 */
    public SxbMarketAdvanceRawDayOpenObservationDtoV1T advanceObservation() {
      return advanceObservation;
    }

    /** 返回可直接放入 ABI114 {@code firstDayObservation} 的强类型原始观察。 */
    public SxbHostRuntimeBootstrapFirstDayObservationDtoV1T initialObservation() {
      SxbHostRuntimeBootstrapFirstDayObservationDtoV1T output =
          new SxbHostRuntimeBootstrapFirstDayObservationDtoV1T();
      output.setDayId(advanceObservation.getDayId());
      SxbMarketAdvanceRawDayOpenLaneDtoV1T[] lanes = advanceObservation.getLanes();
      SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T[] encoded =
          new SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T[lanes.length];
      for (int index = 0; index < lanes.length; index++) {
        encoded[index] = toInitialLane(Objects.requireNonNull(lanes[index], "raw day lane"));
      }
      output.setLanes(encoded);
      return output;
    }

    /** 返回与 Rust 已排序原始 lanes 同序的下一轮参与者规划上下文。 */
    public Map<String, ParticipantMarketContextV1> participantContexts() {
      return contexts;
    }
  }

  private static SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T toInitialLane(
      SxbMarketAdvanceRawDayOpenLaneDtoV1T source) {
    SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T output =
        new SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T();
    output.setKind(
        source.getKind() == SxbMarketAdvanceRawDayOpenLaneDtoV1KindV1.Observed
            ? SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1KindV1.Observed
            : SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1KindV1.Frozen);
    output.setInstrumentId(source.getInstrumentId());
    output.setExternalReferencePriceRaw(source.getExternalReferencePriceRaw());
    output.setSharesOutstandingUnits(source.getSharesOutstandingUnits());
    output.setLiquidityPolicy(toInitialLiquidity(source.getLiquidityPolicy()));
    output.setTickAllocationPolicyVersion(source.getTickAllocationPolicyVersion());
    output.setTickShareFactorPpm(source.getTickShareFactorPpm());
    output.setCompanyEvidenceHash(source.getCompanyEvidenceHash());
    output.setValuationEvidenceHash(source.getValuationEvidenceHash());
    if (source.getParticipant() != null) {
      output.setParticipant(toInitialParticipant(source.getParticipant()));
    }
    return output;
  }

  private static SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T toInitialLiquidity(
      SxbMarketAdvanceLiquidityPolicyDtoV1T source) {
    SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T output =
        new SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T();
    output.setDailyLiquidityRatePpm(source.getDailyLiquidityRatePpm());
    output.setTotalSpreadRatePpm(source.getTotalSpreadRatePpm());
    output.setMaximumDailyVolumeUnits(source.getMaximumDailyVolumeUnits());
    return output;
  }

  private static SxbHostRuntimeBootstrapParticipantObservationDtoV1T toInitialParticipant(
      SxbMarketAdvanceParticipantObservationDtoV1T source) {
    SxbHostRuntimeBootstrapParticipantObservationDtoV1T output =
        new SxbHostRuntimeBootstrapParticipantObservationDtoV1T();
    output.setExpectedWarRiskBpsMinorUnits(source.getExpectedWarRiskBpsMinorUnits());
    output.setPreviousLiquiditySnapshotHash(source.getPreviousLiquiditySnapshotHash());
    output.setContextPayload(source.getContextPayload());
    SxbMarketAdvanceParticipantOpenObservationDtoV1T open = source.getOpen();
    SxbHostRuntimeBootstrapParticipantOpenObservationDtoV1T targetOpen =
        new SxbHostRuntimeBootstrapParticipantOpenObservationDtoV1T();
    targetOpen.setInputId(open.getInputId());
    targetOpen.setConfigHash(open.getConfigHash());
    targetOpen.setParticipantPolicyVersion(open.getParticipantPolicyVersion());
    targetOpen.setInstrumentStateVersion(open.getInstrumentStateVersion());
    targetOpen.setParticipantStateHash(open.getParticipantStateHash());
    targetOpen.setHasPreviousDaySummaryHash(open.getHasPreviousDaySummaryHash());
    targetOpen.setPreviousDaySummaryHashIsNull(open.getPreviousDaySummaryHashIsNull());
    targetOpen.setPreviousDaySummaryHash(open.getPreviousDaySummaryHash());
    targetOpen.setRetailActivityDeltaPpm(open.getRetailActivityDeltaPpm());
    targetOpen.setInstitutionActivityDeltaPpm(open.getInstitutionActivityDeltaPpm());
    targetOpen.setFactionActivityDeltaPpm(open.getFactionActivityDeltaPpm());
    targetOpen.setRetailParticipationPpm(open.getRetailParticipationPpm());
    targetOpen.setInstitutionParticipationPpm(open.getInstitutionParticipationPpm());
    targetOpen.setFactionParticipationPpm(open.getFactionParticipationPpm());
    targetOpen.setExternalFlowPressureBpsMinorUnits(open.getExternalFlowPressureBpsMinorUnits());
    targetOpen.setAttentionPpm(open.getAttentionPpm());
    targetOpen.setLiquidityStressPpm(open.getLiquidityStressPpm());
    targetOpen.setBorrowSupplyHintUnits(open.getBorrowSupplyHintUnits());
    targetOpen.setDataQuality(open.getDataQuality());
    output.setOpen(targetOpen);
    SxbMarketAdvanceParticipantLiquidityObservationDtoV1T liquidity = source.getLiquidity();
    SxbHostRuntimeBootstrapParticipantLiquidityObservationDtoV1T targetLiquidity =
        new SxbHostRuntimeBootstrapParticipantLiquidityObservationDtoV1T();
    targetLiquidity.setInputId(liquidity.getInputId());
    targetLiquidity.setRetailFlowPpm(liquidity.getRetailFlowPpm());
    targetLiquidity.setInstitutionFlowPpm(liquidity.getInstitutionFlowPpm());
    targetLiquidity.setFactionFlowPpm(liquidity.getFactionFlowPpm());
    targetLiquidity.setRetailParticipationPpm(liquidity.getRetailParticipationPpm());
    targetLiquidity.setInstitutionParticipationPpm(liquidity.getInstitutionParticipationPpm());
    targetLiquidity.setFactionParticipationPpm(liquidity.getFactionParticipationPpm());
    targetLiquidity.setFlowPressureBpsMinorUnits(liquidity.getFlowPressureBpsMinorUnits());
    output.setLiquidity(targetLiquidity);
    return output;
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
