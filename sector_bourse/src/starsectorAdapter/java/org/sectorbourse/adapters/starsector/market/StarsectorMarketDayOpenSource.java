/*
 * 职责：从主线程实时经济观察采集 ABI117 原始日开输入、参与者载荷和信号批次输入。
 * 输入：当前日、精确 instrument 集合、generation、tick 节奏、流动性和公司策略。
 * 边界：只输出原始 OBSERVED/FROZEN lane，不构造最终报价、预算或 lane 状态；信号合并保持既有输入语义，
 * 上下文关系与哈希由 Rust 校验，最终市场状态只能由 Rust live handle 提交。
 * 线程：宿主经济、目录和公开事件只在战役主线程预采为不可变值；预采完成后的投影、ABI126/139
 * 与参与者计算不读取任何游戏对象，可由日切 worker 执行。
 * 已退役完整开盘包入口保持 fail closed。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.campaign.SectorAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.observation.CompanyObservationDiagnosticsV1;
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
import org.sectorbourse.contracts.market.MarketDayOpenCarryV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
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
  // 恢复、延迟新档 bootstrap 和 ABI162 目录同步都可能替换当前会话 canonical 目录；
  // 日开来源每次采集都读取当前缓存，禁止在构造时固化一份可能过期或缺少随机条目的目录。
  private final Supplier<CompanyCatalogV1> companyCatalogLoader;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final long bootstrapSharesOutstandingUnits;
  private final Price bootstrapFallbackPrice;
  private final SxbNpcEquityBootstrapPlanValuationPolicyViewV1T bootstrapValuationPolicy;
  private final StarsectorNpcEquityBootstrapClientV1 bootstrapClient;
  private final StarsectorPublicMarketSignalAdapter publicSignalAdapter;

  /** 所属战役诊断状态；异步日切 worker 直接使用该引用，禁止回查插件类锁。 */
  private final StarsectorCampaignDiagnosticsV1 diagnostics;

  private final ParticipantMarketBootstrapServiceV1 participantBootstrapService =
      new ParticipantMarketBootstrapServiceV1();

  /** 仅使用存档冻结开局配置创建后续开盘来源，当前设置不参与参数重建。 */
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      CampaignStartConfigurationV1 configuration,
      StarsectorPublicMarketSignalAdapter publicSignalAdapter) {
    this(sector, generationId, configuration, publicSignalAdapter, null);
  }

  /** 创建绑定当前战役诊断状态的后续开盘来源。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "Diagnostics is the session-owned logging sink intentionally shared with the day-open"
              + " worker; it is never returned or exposed.")
  public StarsectorMarketDayOpenSource(
      SectorAPI sector,
      GenerationId generationId,
      CampaignStartConfigurationV1 configuration,
      StarsectorPublicMarketSignalAdapter publicSignalAdapter,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.campaignStartConfiguration = Objects.requireNonNull(configuration, "configuration");
    this.ticksPerDay = configuration.ticksPerDay();
    this.economyObserver = new StarsectorEconomyObserver();
    this.projectionPort = StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE;
    // 日观察请求中的目录会参与 Rust 身份闭包与快照比较，必须逐日解析不含显示覆盖的当前 canonical 视图。
    this.companyCatalogLoader = CompanyCatalogSettings::loadCanonical;
    this.projectionPolicy =
        Objects.requireNonNull(configuration.companyProjectionPolicy(), "companyProjectionPolicy");
    this.bootstrapSharesOutstandingUnits = configuration.bootstrapSharesOutstandingUnits();
    this.bootstrapFallbackPrice = configuration.bootstrapFallbackPrice();
    this.bootstrapValuationPolicy =
        org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings.resolveValuationPolicy(
            configuration);
    this.bootstrapClient = StarsectorNpcEquityBootstrapClientV1.INSTANCE;
    this.publicSignalAdapter = Objects.requireNonNull(publicSignalAdapter, "publicSignalAdapter");
    this.diagnostics = diagnostics;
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
      long currentDayId, Map<String, MarketDayOpenCarryV1> currentMarkets) {
    return observeRawNextDay(currentDayId, currentMarkets, Collections.<String, Long>emptyMap());
  }

  /** 为下一市场日收集原始观察，并把已提交移动经营收入增量交给 Rust 固定投影。 */
  public RawDayOpenPlanV1 observeRawNextDay(
      long currentDayId,
      Map<String, MarketDayOpenCarryV1> currentMarkets,
      Map<String, Long> mobileIncomeAdjustments) {
    Objects.requireNonNull(currentMarkets, "currentMarkets");
    Objects.requireNonNull(mobileIncomeAdjustments, "mobileIncomeAdjustments");
    if (currentDayId < 0L) {
      throw new IllegalArgumentException("currentDayId must be non-negative");
    }
    long targetDay = Math.addExact(currentDayId, 1L);
    List<String> instrumentIds = new ArrayList<String>(currentMarkets.keySet());
    return observeRawDay(targetDay, instrumentIds, currentMarkets, null, mobileIncomeAdjustments);
  }

  /** 在战役主线程创建按市场边界续跑的经济原始采集；worker 不得调用返回会话。 */
  public StarsectorEconomyObserver.MarketDayCaptureSessionV1 beginMarketDayCaptureOnMain() {
    return economyObserver.beginIncrementalMarketDayCapture(sector);
  }

  /** 在战役主线程捕获当前 canonical 公司目录，供 worker 生成同一日开与公司日输入。 */
  public CompanyCatalogV1 captureCompanyCatalogOnMain() {
    return Objects.requireNonNull(companyCatalogLoader.get(), "companyCatalog");
  }

  /**
   * 在战役主线程读取活动公开事件并完成 ABI132 持久化，返回可交给 worker 的纯值快照。
   *
   * <p>该步骤会推进 live handle 的 sequence，必须在签发日切 worker 租约前执行。
   */
  public StarsectorPublicMarketSignalAdapter.CapturedEventsV1 capturePublicSignalsOnMain(
      long targetDay) {
    return publicSignalAdapter.captureEventsOnMain(sector, targetDay);
  }

  /**
   * 使用主线程已冻结的经济、目录和事件快照生成下一日原始开盘计划。
   *
   * <p>本方法不得访问 {@link #sector}；ABI126、ABI139 与参与者服务全部只吃不可变值对象， 因此可由持有唯一市场日切租约的 worker 调用。
   */
  public RawDayOpenPlanV1 observeRawNextDayFromCapturedOnWorker(
      GameEconomySnapshot economy,
      CompanyCatalogV1 companyCatalog,
      long currentDayId,
      Map<String, MarketDayOpenCarryV1> currentMarkets,
      Map<String, Long> mobileIncomeAdjustments,
      StarsectorPublicMarketSignalAdapter.CapturedEventsV1 capturedEvents) {
    Objects.requireNonNull(economy, "economy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(currentMarkets, "currentMarkets");
    Objects.requireNonNull(mobileIncomeAdjustments, "mobileIncomeAdjustments");
    Objects.requireNonNull(capturedEvents, "capturedEvents");
    if (currentDayId < 0L) {
      throw new IllegalArgumentException("currentDayId must be non-negative");
    }
    long targetDay = Math.addExact(currentDayId, 1L);
    List<String> instrumentIds = new ArrayList<String>(currentMarkets.keySet());
    DayInputs inputs =
        collectDayInputsFromSnapshot(
            targetDay,
            instrumentIds,
            null,
            mobileIncomeAdjustments,
            economy,
            companyCatalog,
            capturedEvents);
    return assembleRawDayPlan(
        targetDay,
        instrumentIds,
        currentMarkets,
        Collections.<String, NpcEquityBootstrapPlanV1.SelectionV1>emptyMap(),
        inputs);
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
        java.util.Collections.<String, MarketDayOpenCarryV1>emptyMap(),
        selections,
        Collections.<String, Long>emptyMap());
  }

  private RawDayOpenPlanV1 observeRawDay(
      long targetDay,
      List<String> instrumentIds,
      Map<String, MarketDayOpenCarryV1> currentMarkets,
      Map<String, NpcEquityBootstrapPlanV1.SelectionV1> initialSelections,
      Map<String, Long> mobileIncomeAdjustments) {
    DayInputs inputs =
        collectDayInputs(targetDay, instrumentIds, initialSelections, mobileIncomeAdjustments);
    return assembleRawDayPlan(targetDay, instrumentIds, currentMarkets, initialSelections, inputs);
  }

  private RawDayOpenPlanV1 assembleRawDayPlan(
      long targetDay,
      List<String> requestedInstrumentIds,
      Map<String, MarketDayOpenCarryV1> currentMarkets,
      Map<String, NpcEquityBootstrapPlanV1.SelectionV1> initialSelections,
      DayInputs inputs) {
    long startedNanos = System.nanoTime();
    List<String> instrumentIds =
        mergeDayOpenInstrumentIds(requestedInstrumentIds, inputs.selections.keySet());
    logDayTiming("ctx=day-participants-start day=" + targetDay + " lanes=" + instrumentIds.size());
    long participantsStartedNanos = System.nanoTime();
    List<SxbMarketAdvanceRawDayOpenLaneDtoV1T> lanes =
        new ArrayList<SxbMarketAdvanceRawDayOpenLaneDtoV1T>();
    Map<String, ParticipantMarketContextV1> contexts =
        new LinkedHashMap<String, ParticipantMarketContextV1>();
    for (String instrumentId : instrumentIds) {
      NpcEquityBootstrapPlanV1.SelectionV1 selection = inputs.selections.get(instrumentId);
      MarketDayOpenCarryV1 current = currentMarkets.get(instrumentId);
      if (selection == null && current == null && initialSelections.get(instrumentId) == null) {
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
    long participantsUs = elapsedUs(participantsStartedNanos);
    logDayTiming(
        "ctx=day-open day="
            + targetDay
            + " totalUs="
            + elapsedUs(startedNanos)
            + " participantsUs="
            + participantsUs
            + " lanes="
            + lanes.size());
    SxbMarketAdvanceRawDayOpenObservationDtoV1T observation =
        new SxbMarketAdvanceRawDayOpenObservationDtoV1T();
    observation.setDayId(targetDay);
    observation.setLanes(lanes.toArray(new SxbMarketAdvanceRawDayOpenLaneDtoV1T[0]));
    return new RawDayOpenPlanV1(targetDay, observation, Collections.unmodifiableMap(contexts));
  }

  static List<String> mergeDayOpenInstrumentIds(
      List<String> currentInstrumentIds, Set<String> plannedInstrumentIds) {
    Set<String> merged = new TreeSet<String>(currentInstrumentIds);
    merged.addAll(plannedInstrumentIds);
    return new ArrayList<String>(merged);
  }

  private DayInputs collectDayInputs(
      long targetDay,
      List<String> currentInstrumentIds,
      Map<String, NpcEquityBootstrapPlanV1.SelectionV1> initialSelections,
      Map<String, Long> mobileIncomeAdjustments) {
    CompanyCatalogV1 companyCatalog =
        Objects.requireNonNull(companyCatalogLoader.get(), "companyCatalog");
    GameEconomySnapshot economy = economyObserver.observeForMarketDay(sector);
    StarsectorPublicMarketSignalAdapter.CapturedEventsV1 capturedEvents =
        publicSignalAdapter.captureEventsOnMain(sector, targetDay);
    return collectDayInputsFromSnapshot(
        targetDay,
        currentInstrumentIds,
        initialSelections,
        mobileIncomeAdjustments,
        economy,
        companyCatalog,
        capturedEvents);
  }

  private DayInputs collectDayInputsFromSnapshot(
      long targetDay,
      List<String> currentInstrumentIds,
      Map<String, NpcEquityBootstrapPlanV1.SelectionV1> initialSelections,
      Map<String, Long> mobileIncomeAdjustments,
      GameEconomySnapshot economy,
      CompanyCatalogV1 companyCatalog,
      StarsectorPublicMarketSignalAdapter.CapturedEventsV1 capturedEvents) {
    long startedNanos = System.nanoTime();
    boolean catalogMode =
        !companyCatalog.entries().isEmpty()
            && CompanyCatalogIdentityModeV1.catalogMarketSet(currentInstrumentIds);
    CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
    long projectionUs = 0L;
    long planUs = 0L;
    EconomyCompanyProjectionBatchV1 projections;
    Map<String, NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new LinkedHashMap<String, NpcEquityBootstrapPlanV1.SelectionV1>();
    if (initialSelections != null) {
      long projectionStartedNanos = System.nanoTime();
      projections =
          projectionPort.project(
              economy.classification(),
              projectionPolicy,
              activeCatalog,
              targetDay,
              mobileIncomeAdjustments,
              economy.mobileMarketIds());
      projectionUs = elapsedUs(projectionStartedNanos);
      selections.putAll(initialSelections);
    } else {
      long planStartedNanos = System.nanoTime();
      StarsectorNpcEquityBootstrapClientV1.PlanResultV1 planned =
          bootstrapClient.plan(
              economy.classification(),
              projectionPolicy,
              activeCatalog,
              targetDay,
              bootstrapValuationPolicy,
              bootstrapFallbackPrice,
              campaignStartConfiguration,
              mobileIncomeAdjustments,
              economy.mobileMarketIds());
      planUs = elapsedUs(planStartedNanos);
      projections = planned.projectionBatch();
      for (NpcEquityBootstrapPlanV1.SelectionV1 selection : planned.plan().selections()) {
        selections.put(selection.instrumentId(), selection);
      }
      if (!currentInstrumentIds.isEmpty()
          && (selections.isEmpty() || selections.size() > projections.companyCount())) {
        String diagnosticContext =
            "day="
                + targetDay
                + " lanes="
                + currentInstrumentIds.size()
                + " markets="
                + economy.visibleMarketCount()
                + " anchors="
                + CompanyObservationDiagnosticsV1.anchorClassificationCount(
                    economy.classification())
                + " projected="
                + projections.companyCount()
                + " exclusions="
                + projections.exclusionCount()
                + " selections="
                + selections.size()
                + " mobile="
                + economy.mobileMarketIds().size()
                + " catalogMode="
                + catalogMode;
        if (projections.companyCount() > 0 || selections.size() > projections.companyCount()) {
          // 已有可投影公司却没有选中标的，或选择数反超公司数，都是计划结果与投影事实不一致；
          // 此时全部或部分行情通道会冻结/丢标的，必须作为可定位 ERROR 而不是普通计时信息。
          SectorBourseDiagnosticLog.errorFor(
              LOG, "SXB-MARKET-DAY-PLAN-MISMATCH", diagnosticContext, diagnostics);
        } else {
          // 没有可投影公司通常来自经济覆盖、Mod 兼容或轻量采集退化；运行仍可继续，但次日行情将缺少更新。
          SectorBourseDiagnosticLog.severeWarningFor(
              LOG, "SXB-MARKET-DAY-NO-SELECTIONS", diagnosticContext, diagnostics);
        }
      }
    }
    long signalsStartedNanos = System.nanoTime();
    Map<String, PublicMarketSignalBatchV1> signalBatches =
        Objects.requireNonNull(
            publicSignalAdapter.assembleCapturedEvents(
                economy, projections, targetDay, capturedEvents),
            "publicSignalBatches");
    long signalsUs = elapsedUs(signalsStartedNanos);
    logDayTiming(
        "ctx=day-inputs day="
            + targetDay
            + " totalUs="
            + elapsedUs(startedNanos)
            + " projectionUs="
            + projectionUs
            + " planUs="
            + planUs
            + " signalsUs="
            + signalsUs
            + " markets="
            + economy.visibleMarketCount()
            + " selections="
            + selections.size());
    return new DayInputs(selections, signalBatches);
  }

  private static long elapsedUs(long startedNanos) {
    return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000L);
  }

  private void logDayTiming(String context) {
    SectorBourseDiagnosticLog.developerFor(LOG, "SXB-DEV-DAY-SLOW", context, diagnostics);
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
      MarketDayOpenCarryV1 current,
      long dayId,
      PublicMarketSignalBatchV1 signalBatch) {
    if (selection == null) {
      return Optional.empty();
    }
    Optional<PublicMarketSignalBatchV1> effectiveSignals = Optional.ofNullable(signalBatch);
    StarsectorMarketLiquidityBootstrapProjectionV1.ResultV1 baseLiquidity =
        LIQUIDITY_BOOTSTRAP_PROJECTION.calculate(
            selection.sharesOutstandingUnits(),
            ticksPerDay,
            selection.referencePrice(),
            selection.liquidityPolicy());
    String previousSnapshotHash =
        current == null
            ? org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH
            : current.snapshotHash();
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
            current == null ? Optional.<String>empty() : Optional.of(current.snapshotHash()),
            previousSnapshotHash,
            effectiveSignals,
            current == null
                ? Optional
                    .<org.sectorbourse.contracts.participant.ParticipantMarketContextV1>empty()
                : current.participantContext()));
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
