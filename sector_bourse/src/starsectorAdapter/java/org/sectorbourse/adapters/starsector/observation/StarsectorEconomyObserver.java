/*
 * 职责：在战役主线程读取市场、工业、商品、条件和停产证据来源并生成不可变原始观察。
 * 边界：不保留游戏对象引用、不修改经济、不推导分类或回退；来源哈希、停产证据合并和分类由 Rust ABI138 产生。
 * 缓存：商品/行业/条件定义对象只按身份缓存展示与来源元数据，所有市场、库存、价格和运行状态仍逐日读取。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MutableCommodityQuantity;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySourceModIdsV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapPlanV1;

/**
 * 在战役主线程读取公共 Starsector 经济对象并转换为不可变值快照。
 *
 * <p>观察器只复制市场、工业、商品、阵营和来源模组数据，随后排序稳定身份并交给 Rust ABI138
 * 批量投影来源哈希与合并停产证据；不保留可变游戏对象引用，也不修改经济。单个不可读市场/工业/商品会记录失败计数并跳过，时钟不可用时使用空身份；其他公共 API
 * 异常在边界处转换为诊断，而不是向调用方发布不完整对象。
 */
public final class StarsectorEconomyObserver {
  private static final Logger LOG = Global.getLogger(StarsectorEconomyObserver.class);
  private static final ThreadLocal<TransitionCaptureCacheV1> TRANSITION_CAPTURE =
      ThreadLocal.withInitial(TransitionCaptureCacheV1::new);
  private final StarsectorEconomyClassifierAdapter classifierAdapter =
      StarsectorEconomyClassifierAdapter.INSTANCE;
  private final StarsectorMarketConditionObserver conditionObserver =
      new StarsectorMarketConditionObserver();
  private final StarsectorCommodityObservationAdapterV1 commodityObserver =
      new StarsectorCommodityObservationAdapterV1();
  // 行业定义对象只读且随本次战役观察器存活；按身份缓存名称/来源/标签，动态运行字段仍逐日读取。
  private final Map<IndustrySpecAPI, CachedIndustrySpecFieldsV1> industrySpecFieldsByIdentity =
      new IdentityHashMap<IndustrySpecAPI, CachedIndustrySpecFieldsV1>();
  private final Function<
          Industry, List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
      disruptionEvidenceSourceProvider;
  private final GameObservationSourceProjectionV1 sourceProjection;

  /** 使用进程内注册的结构化停产成本提供者创建观察器。 */
  public StarsectorEconomyObserver() {
    this(
        StarsectorIndustryDisruptionEvidenceRegistryV1::resolve,
        new GameObservationSourceProjectionV1());
  }

  StarsectorEconomyObserver(GameObservationSourceProjectionV1 sourceProjection) {
    this(StarsectorIndustryDisruptionEvidenceRegistryV1::resolve, sourceProjection);
  }

  StarsectorEconomyObserver(
      Function<Industry, List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          disruptionEvidenceSourceProvider,
      GameObservationSourceProjectionV1 sourceProjection) {
    this.disruptionEvidenceSourceProvider =
        Objects.requireNonNull(
            disruptionEvidenceSourceProvider, "disruptionEvidenceSourceProvider");
    this.sourceProjection = Objects.requireNonNull(sourceProjection, "sourceProjection");
  }

  /** 在游戏主线程捕获只读经济快照；sector 不能为空。 */
  public GameEconomySnapshot observe(SectorAPI sector) {
    CaptureV1 capture = capture(sector, CaptureMode.FULL);
    return capture.withClassification(classifierAdapter.classify(capture.markets()));
  }

  /**
   * 为下一市场日开盘捕获轻量经济快照。
   *
   * <p>日开路径只需要分类结果和市场条件的来源哈希；市场、工业与商品来源哈希不参与该路径，避免重复 投影全部来源。
   */
  public GameEconomySnapshot observeForMarketDay(SectorAPI sector) {
    CaptureV1 capture = capture(sector, CaptureMode.MARKET_DAY);
    EconomySectorClassificationBatchV1 classification =
        classifierAdapter.classify(capture.markets());
    TransitionCaptureCacheV1 cache = TRANSITION_CAPTURE.get();
    if (cache.active && cache.sector == sector) {
      cache.rememberMarketDayClassification(classification);
    }
    return capture.withClassification(classification);
  }

  /** 把已由 Rust 分类的观察和已由 ABI126 选出的可选 fallback 交由 Rust 装配首日公司日 typed 对象。 */
  public sxb.protocol.SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T
      assembleCompanyDayInitialization(
          GameEconomySnapshot economy,
          EconomyCompanyProjectionPolicyV1 projectionPolicy,
          CompanyCatalogV1 companyCatalog,
          long gameDay,
          Optional<StarsectorNpcEquityBootstrapClientV1.FallbackResultV1> fallback) {
    Objects.requireNonNull(economy, "economy");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(fallback, "fallback");
    Optional<StarsectorCompanyDayObservationProjectionV1.BootstrapFallbackV1> bootstrapFallback =
        fallback.map(
            value -> {
              NpcEquityBootstrapPlanV1.SelectionV1 selection = value.plan().primary();
              return new StarsectorCompanyDayObservationProjectionV1.BootstrapFallbackV1(
                  selection.instrument().company(),
                  value.source().marketId(),
                  value.source().sourceEvidenceHash(),
                  value.source().playerOwned());
            });
    return StarsectorCompanyDayObservationProjectionV1.INSTANCE.assembleInitialization(
        economy, companyCatalog, projectionPolicy, gameDay, bootstrapFallback);
  }

  /** 在游戏主线程捕获未分类原始经济观察；分类由 Rust 单入口完成。 */
  CaptureV1 capture(SectorAPI sector) {
    return capture(sector, CaptureMode.FULL);
  }

  /** 为每日公司观察捕获市场与工业证据，不读取条件，也不做全来源哈希投影。 */
  CaptureV1 captureForCompanyDay(SectorAPI sector) {
    CaptureV1 capture = capture(sector, CaptureMode.COMPANY_DAY);
    TransitionCaptureCacheV1 cache = TRANSITION_CAPTURE.get();
    if (cache.active
        && cache.sector == sector
        && cache.classificationReusableForCompanyDay
        && cache.classification != null) {
      return capture.withCompanyDayClassification(cache.classification);
    }
    return capture.withCompanyDayClassification(classifierAdapter.classify(capture.markets()));
  }

  /** 开始一次日切观察作用域，使同一天的日开与公司日观察共享一次宿主经济读取。 */
  public static void beginDayTransitionCaptureScope() {
    TRANSITION_CAPTURE.get().begin();
    TransitionClassificationWireCacheV1.begin();
  }

  /** 结束日切观察作用域并立即释放缓存的宿主观察值。 */
  public static void endDayTransitionCaptureScope() {
    try {
      TRANSITION_CAPTURE.get().clear();
    } finally {
      TransitionClassificationWireCacheV1.end();
    }
  }

  private CaptureV1 capture(SectorAPI sector, CaptureMode mode) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(mode, "mode");
    TransitionCaptureCacheV1 cache = TRANSITION_CAPTURE.get();
    RawCaptureV1 raw = cache.raw;
    if (raw != null && cache.sector == sector && raw.canProject(mode)) {
      return raw.project(mode, this);
    }
    raw = readRawCapture(sector, mode != CaptureMode.COMPANY_DAY, mode == CaptureMode.FULL);
    logRawCaptureContract(raw, mode);
    if (cache.active) {
      cache.sector = sector;
      cache.raw = raw;
    }
    return raw.project(mode, this);
  }

  private RawCaptureV1 readRawCapture(
      SectorAPI sector, boolean includeConditions, boolean includeCrossMarketCommodityFields) {
    RawCaptureBuilderV1 builder =
        new RawCaptureBuilderV1(this, sector, includeConditions, includeCrossMarketCommodityFields);
    builder.step(Long.MAX_VALUE);
    return builder.finish();
  }

  /**
   * 创建可跨帧续跑的市场日原始采集器。
   *
   * <p>采集器只在创建它的战役主线程调用 {@link MarketDayCaptureSessionV1#step(long)}；
   * 每步在时间预算内读取少数市场，全部完成后清空宿主对象引用，只留下不可变数值快照供后台分类。
   */
  public MarketDayCaptureSessionV1 beginIncrementalMarketDayCapture(SectorAPI sector) {
    return new MarketDayCaptureSessionV1(this, sector);
  }

  /**
   * 主线程分帧采集会话。
   *
   * <p>一个市场内的 getter 组合不可拆分以保证局部一致；步进只按市场粒度让出控制权，避免把 全经济读取一次性压进单帧。完成时在仍处于主线程的 step 调用内完成势力与身份收尾。
   */
  public static final class MarketDayCaptureSessionV1 {
    private final StarsectorEconomyObserver owner;
    private final Thread ownerThread = Thread.currentThread();
    private RawCaptureBuilderV1 builder;
    private RawCaptureV1 finished;
    private RawMarketDayCaptureV1 rawView;

    private MarketDayCaptureSessionV1(StarsectorEconomyObserver owner, SectorAPI sector) {
      this.owner = Objects.requireNonNull(owner, "owner");
      this.builder = new RawCaptureBuilderV1(owner, sector, true, false);
    }

    /** 在给定纳秒预算内推进；完成时返回 true，之后重复调用保持 true。 */
    public boolean step(long budgetNanos) {
      requireOwnerThread();
      if (finished != null) {
        return true;
      }
      if (!(budgetNanos > 0L)) {
        throw new IllegalArgumentException("budgetNanos must be positive");
      }
      long deadline =
          budgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : System.nanoTime() + budgetNanos;
      builder.step(deadline);
      if (!builder.isFinished()) {
        return false;
      }
      finished = builder.finish();
      rawView = new RawMarketDayCaptureV1(owner, finished);
      builder = null;
      logRawCaptureContract(finished, CaptureMode.MARKET_DAY);
      return true;
    }

    /** 返回不可变原始观察；必须在 step 返回 true 后取用。 */
    public RawMarketDayCaptureV1 rawCapture() {
      if (finished == null) {
        throw new IllegalStateException("market day capture is not complete");
      }
      return rawView;
    }

    private void requireOwnerThread() {
      if (Thread.currentThread() != ownerThread) {
        throw new IllegalStateException(
            "incremental market day capture must stay on its campaign owner thread");
      }
    }
  }

  /**
   * 可交给后台线程分类和派生公司日输入的不可变原始观察。
   *
   * <p>对象不持有 SectorAPI、MarketAPI、Industry 或 FactionAPI 引用，只持有已冻结的字符串和值对象； 因此可在单一日切 worker 上调用无状态
   * Rust 分类，而不会从非主线程触碰游戏对象。
   */
  public static final class RawMarketDayCaptureV1 {
    private final StarsectorEconomyObserver owner;
    private final RawCaptureV1 raw;
    private GameEconomySnapshot classifiedSnapshot;

    private RawMarketDayCaptureV1(StarsectorEconomyObserver owner, RawCaptureV1 raw) {
      this.owner = Objects.requireNonNull(owner, "owner");
      this.raw = Objects.requireNonNull(raw, "raw");
    }

    /** 在后台线程完成市场日条件投影与无状态 Rust 分类，不访问任何游戏对象。 */
    public synchronized GameEconomySnapshot classifyForMarketDayOnWorker() {
      if (classifiedSnapshot != null) {
        return classifiedSnapshot;
      }
      CaptureV1 capture = raw.project(CaptureMode.MARKET_DAY, owner);
      EconomySectorClassificationBatchV1 classification =
          owner.classifierAdapter.classify(capture.markets());
      classifiedSnapshot = capture.withClassification(classification);
      return classifiedSnapshot;
    }

    /** 复用同一原始观察生成公司日捕获；无证据源时复用日开分类，否则在后台重新分类。 */
    CaptureV1 captureForCompanyDayOnWorker(GameEconomySnapshot snapshot) {
      Objects.requireNonNull(snapshot, "snapshot");
      CaptureV1 capture = raw.project(CaptureMode.COMPANY_DAY, owner);
      if (!raw.hasAnyIndustryEvidenceSources()) {
        return capture.withCompanyDayClassification(snapshot.classification());
      }
      return capture.withCompanyDayClassification(
          owner.classifierAdapter.classify(capture.markets()));
    }
  }

  /**
   * 一次原始经济采集的可续跑状态机。
   *
   * <p>除市场循环外，所有集合、失败计数与去重规则都与旧一次采集路径共用同一实现； 同步路径以无截止时间一次跑完，异步路径按市场边界返回，确保两路结果逐字段一致。
   */
  private static final class RawCaptureBuilderV1 {
    private final StarsectorEconomyObserver owner;
    private SectorAPI sector;
    private final boolean includeConditions;
    private final boolean includeCrossMarketCommodityFields;
    private final String modeLabel;
    private List<MarketAPI> sourceMarkets;
    private final Set<String> factionIds = new HashSet<String>();
    private final Map<String, Integer> factionColorsById = new TreeMap<String, Integer>();
    private final Set<String> mobileMarketIds = new TreeSet<String>();
    private final Set<String> industryIds = new TreeSet<String>();
    private final Set<String> commodityIds = new TreeSet<String>();
    private final Set<String> rawSourceModIds = new HashSet<String>();
    private final Set<String> rawSourceModIdsWithoutConditions = new HashSet<String>();
    private final List<GameMarketObservation> visibleMarkets =
        new ArrayList<GameMarketObservation>();
    private final Map<
            GameIndustryObservation,
            List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
        industryEvidenceSources =
            new IdentityHashMap<
                GameIndustryObservation,
                List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>();
    private int hiddenMarketCount;
    private int conditionOnlyMarketCount;
    private int failedMarketCount;
    private int failedIndustryCount;
    private int failedCommodityCount;
    private int industryInstanceCount;
    private int marketCursor;
    private boolean marketsFinished;
    private RawCaptureV1 finished;

    private RawCaptureBuilderV1(
        StarsectorEconomyObserver owner,
        SectorAPI sector,
        boolean includeConditions,
        boolean includeCrossMarketCommodityFields) {
      this.owner = Objects.requireNonNull(owner, "owner");
      this.sector = Objects.requireNonNull(sector, "sector");
      this.includeConditions = includeConditions;
      this.includeCrossMarketCommodityFields = includeCrossMarketCommodityFields;
      this.modeLabel =
          includeCrossMarketCommodityFields
              ? "FULL"
              : includeConditions ? "MARKET_DAY" : "COMPANY_DAY";
      EconomyAPI economy = sector.getEconomy();
      this.sourceMarkets =
          economy == null
              ? Collections.<MarketAPI>emptyList()
              : new ArrayList<MarketAPI>(economy.getMarketsCopy());
      if (sourceMarkets.isEmpty()) {
        marketsFinished = true;
      }
    }

    /** 按市场边界推进到截止时间；即使预算很小也至少处理一个市场，避免永不前进。 */
    private void step(long deadlineNanos) {
      while (!marketsFinished) {
        if (marketCursor > 0
            && deadlineNanos != Long.MAX_VALUE
            && System.nanoTime() >= deadlineNanos) {
          return;
        }
        captureMarket(sourceMarkets.get(marketCursor++));
        if (marketCursor >= sourceMarkets.size()) {
          marketsFinished = true;
        }
      }
    }

    private boolean isFinished() {
      return marketsFinished;
    }

    private RawCaptureV1 finish() {
      if (!marketsFinished) {
        throw new IllegalStateException("raw economy capture is not complete");
      }
      if (finished != null) {
        return finished;
      }
      List<FactionAPI> factions = sector.getAllFactions();
      if (factions != null) {
        for (FactionAPI faction : factions) {
          if (faction != null) {
            String factionId = safe(faction.getId(), "unknown");
            factionIds.add(factionId);
            rememberFactionColor(factionColorsById, factionId, faction);
          }
        }
      }
      visibleMarkets.sort(
          Comparator.comparingInt(GameMarketObservation::size)
              .reversed()
              .thenComparing(GameMarketObservation::name));
      GameRuntimeIdentity identity =
          new GameRuntimeIdentity(
              safe(Global.getSettings().getGameVersion(), "unknown"),
              formatDate(sector.getClock()),
              safePlayerName(sector),
              safePlayerFaction(sector),
              safe(sector.getSeedString(), "unknown"),
              safe(sector.getDifficulty(), "unknown"),
              sector.isIronMode());
      List<String> sourceModIds =
          new ArrayList<String>(EconomySourceModIdsV1.of(rawSourceModIds).values());
      List<String> sourceModIdsWithoutConditions =
          includeConditions
              ? new ArrayList<String>(
                  EconomySourceModIdsV1.of(rawSourceModIdsWithoutConditions).values())
              : sourceModIds;
      finished =
          new RawCaptureV1(
              identity,
              factionIds.size(),
              visibleMarkets.size(),
              hiddenMarketCount,
              conditionOnlyMarketCount,
              failedMarketCount,
              failedIndustryCount,
              failedCommodityCount,
              sourceModIds,
              sourceModIdsWithoutConditions,
              industryInstanceCount,
              industryIds.size(),
              commodityIds.size(),
              new ArrayList<String>(industryIds),
              visibleMarkets,
              industryEvidenceSources,
              includeConditions,
              factionColorsById,
              new ArrayList<String>(mobileMarketIds));
      // 原始值快照已经复制完毕；留在 builder 里的宿主列表会跨越后台计算生命周期，必须立即释放。
      sourceMarkets = Collections.emptyList();
      sector = null;
      visibleMarkets.clear();
      factionColorsById.clear();
      mobileMarketIds.clear();
      return finished;
    }

    private void captureMarket(MarketAPI market) {
      if (market == null) {
        return;
      }
      try {
        if (market.isHidden()) {
          hiddenMarketCount++;
          return;
        }
        if (market.isPlanetConditionMarketOnly() || !market.isInEconomy()) {
          conditionOnlyMarketCount++;
          return;
        }
        String observedMarketId = safe(market.getId(), "unknown");
        try {
          if (isMobileMarket(sector, market)) {
            if (!mobileMarketIds.add(observedMarketId)) {
              SectorBourseDiagnosticLog.error(
                  LOG,
                  "SXB-OBS-MOBILE-ID-DUPLICATE",
                  "mode=" + modeLabel + " market=" + observedMarketId);
            }
          }
        } catch (RuntimeException | LinkageError failure) {
          failedMarketCount++;
          SectorBourseDiagnosticLog.error(
              LOG,
              "SXB-OBS-MOBILE-DETECT-FAILED",
              "mode=" + modeLabel + " market=" + observedMarketId,
              failure);
          return;
        }

        String factionId = safe(market.getFactionId(), "unknown");
        factionIds.add(factionId);
        FactionAPI faction = market.getFaction();
        String factionName =
            faction == null ? factionId : safe(faction.getDisplayName(), factionId);
        rememberFactionColor(factionColorsById, factionId, faction);
        List<GameIndustryObservation> observedIndustries = new ArrayList<GameIndustryObservation>();
        List<Industry> sourceIndustries = market.getIndustries();
        if (sourceIndustries != null) {
          for (Industry industry : sourceIndustries) {
            if (industry == null || industry.isHidden()) {
              continue;
            }
            try {
              IndustryCaptureV1 captured = owner.observeIndustry(industry);
              GameIndustryObservation observation = captured.observation();
              observedIndustries.add(observation);
              industryEvidenceSources.put(observation, captured.evidenceSources());
              industryIds.add(observation.id());
              rawSourceModIds.add(observation.sourceModId());
              rawSourceModIdsWithoutConditions.add(observation.sourceModId());
              industryInstanceCount++;
            } catch (RuntimeException | LinkageError failure) {
              failedIndustryCount++;
              LOG.warn(
                  "Sector Bourse skipped an unreadable industry on market "
                      + safe(market.getId(), "unknown"),
                  failure);
            }
          }
        }
        observedIndustries.sort(
            Comparator.comparing(GameIndustryObservation::displayName)
                .thenComparing(GameIndustryObservation::id));
        List<String> industryNames = new ArrayList<String>();
        List<String> marketIndustryIds = new ArrayList<String>();
        for (GameIndustryObservation observation : observedIndustries) {
          industryNames.add(observation.displayName());
          marketIndustryIds.add(observation.id());
        }

        List<GameCommodityObservation> observedCommodities =
            new ArrayList<GameCommodityObservation>();
        List<CommodityOnMarketAPI> sourceCommodities = market.getCommoditiesCopy();
        if (sourceCommodities != null) {
          for (CommodityOnMarketAPI commodity : sourceCommodities) {
            if (commodity == null || commodity.isNonEcon() || commodity.isMeta()) {
              continue;
            }
            try {
              GameCommodityObservation observation =
                  owner.commodityObserver.capture(
                      market, commodity, includeCrossMarketCommodityFields);
              observedCommodities.add(observation);
              commodityIds.add(observation.id());
              rawSourceModIds.add(observation.sourceModId());
              rawSourceModIdsWithoutConditions.add(observation.sourceModId());
            } catch (RuntimeException | LinkageError failure) {
              failedCommodityCount++;
              LOG.warn(
                  "Sector Bourse skipped an unreadable commodity on market "
                      + safe(market.getId(), "unknown"),
                  failure);
            }
          }
        }
        observedCommodities.sort(
            Comparator.comparing(GameCommodityObservation::displayName)
                .thenComparing(GameCommodityObservation::id));
        List<GameMarketConditionObservation> observedConditions =
            !includeConditions
                ? Collections.<GameMarketConditionObservation>emptyList()
                : owner.conditionObserver.capture(market);
        for (GameMarketConditionObservation condition : observedConditions) {
          rawSourceModIds.add(condition.sourceModId());
        }
        visibleMarkets.add(
            new GameMarketObservation(
                safe(market.getId(), "unknown"),
                safe(market.getName(), safe(market.getId(), "unknown")),
                factionId,
                factionName,
                market.getSize(),
                market.isPlayerOwned(),
                optionalFixed3(market.getStabilityValue()),
                optionalFixed4(market.getNetIncome()),
                optionalFixed4(market.getGrossIncome()),
                optionalFixed4(market.getExportIncome(true)),
                optionalFixed4(market.getIndustryIncome()),
                optionalFixed4(market.getIndustryUpkeep()),
                new ArrayList<String>(market.getTags()),
                industryNames,
                marketIndustryIds,
                observedCommodities.size(),
                observedIndustries,
                observedCommodities,
                observedConditions));
      } catch (RuntimeException | LinkageError failure) {
        failedMarketCount++;
        LOG.warn(
            "Sector Bourse skipped an unreadable market: " + safe(market.getId(), "unknown"),
            failure);
      }
    }
  }

  /**
   * 只依据公开宿主关系识别移动市场：主实体本身是舰队，或玩家舰队当前直接挂载该市场。
   *
   * <p>不匹配任何 Mod ID、市场 ID、船体 ID 或星系坐标；关系读取异常必须向上抛出，由市场循环计入 `failedMarketCount`
   * 并跳过该市场，不能把不可读来源冒充成固定市场。
   */
  static boolean isMobileMarket(SectorAPI sector, MarketAPI market) {
    if (sector == null || market == null) {
      return false;
    }
    SectorEntityToken primary = market.getPrimaryEntity();
    if (primary instanceof CampaignFleetAPI) {
      return true;
    }
    CampaignFleetAPI playerFleet = sector.getPlayerFleet();
    return market.isPlayerOwned() && playerFleet != null && playerFleet.getMarket() == market;
  }

  private static String formatDate(CampaignClockAPI clock) {
    if (clock == null) {
      return "unknown";
    }
    String date = clock.getDateString();
    if (date != null && !date.trim().isEmpty()) {
      return date;
    }
    return clock.getCycle() + "-" + clock.getMonth() + "-" + clock.getDay();
  }

  private static String safePlayerName(SectorAPI sector) {
    if (sector.getPlayerPerson() == null) {
      return "unknown";
    }
    return safe(sector.getPlayerPerson().getNameString(), "unknown");
  }

  private static String safePlayerFaction(SectorAPI sector) {
    FactionAPI faction = sector.getPlayerFaction();
    return faction == null ? "unknown" : safe(faction.getDisplayName(), "unknown");
  }

  /**
   * 捕获 FactionAPI 的基础 UI 色；调用真实接口前已由 starfarer.api.jar 核对返回 java.awt.Color。
   * 颜色读取失败只省略该势力颜色，不阻断市场观察，也不回退或生成默认势力色。
   */
  static Integer captureFactionColor(FactionAPI faction) {
    if (faction == null) {
      return null;
    }
    try {
      Color color = faction.getBaseUIColor();
      return color == null ? null : Integer.valueOf(color.getRGB());
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static void rememberFactionColor(
      Map<String, Integer> factionColorsById, String factionId, FactionAPI faction) {
    if (factionColorsById.containsKey(factionId)) {
      return;
    }
    Integer color = captureFactionColor(faction);
    if (color != null) {
      factionColorsById.put(factionId, color);
    }
  }

  private static String safe(String value, String fallback) {
    if (value == null) {
      return fallback;
    }
    String trimmed = value.trim();
    return trimmed.isEmpty() ? fallback : trimmed;
  }

  /** 把采集失败计数提升为结构化契约诊断，避免只在通用 warn 堆栈里被其它 Mod 日志淹没。 */
  private static void logRawCaptureContract(RawCaptureV1 raw, CaptureMode mode) {
    if (raw.failedMarketCount > 0) {
      SectorBourseDiagnosticLog.error(
          LOG,
          "SXB-OBS-MARKET-DROPPED",
          "mode="
              + mode
              + " visible="
              + raw.visibleMarketCount
              + " droppedMarkets="
              + raw.failedMarketCount
              + " failedIndustries="
              + raw.failedIndustryCount
              + " failedCommodities="
              + raw.failedCommodityCount
              + " retained="
              + raw.markets.size());
    } else if (raw.failedIndustryCount > 0 || raw.failedCommodityCount > 0) {
      SectorBourseDiagnosticLog.severeWarning(
          LOG,
          "SXB-OBS-PARTIAL-ECONOMY",
          "mode="
              + mode
              + " visible="
              + raw.visibleMarketCount
              + " failedIndustries="
              + raw.failedIndustryCount
              + " failedCommodities="
              + raw.failedCommodityCount);
    }
  }

  private IndustryCaptureV1 observeIndustry(Industry industry) {
    String industryId = safe(industry.getId(), "unknown");
    IndustrySpecAPI spec = industry.getSpec();
    CachedIndustrySpecFieldsV1 specFields = industrySpecFields(spec, industryId);
    String industryName = specFields.displayName;
    String sourceModId = specFields.sourceModId;
    List<String> tags = specFields.tags;
    List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
        disruptionEvidenceSources = readDisruptionEvidenceSources(industry);
    GameIndustryObservation observation =
        new GameIndustryObservation(
            industryId,
            industryName,
            sourceModId,
            tags,
            industry.isIndustry(),
            industry.isStructure(),
            industry.isOther(),
            industry.isFunctional(),
            industry.isDisrupted(),
            industry.isBuilding(),
            industry.isUpgrading(),
            safelyOptionalIncome(industry),
            safelyOptionalUpkeep(industry),
            safelyOptionalDisruption(industry),
            commodityIds(industry.getAllSupply()),
            commodityIds(industry.getAllDemand()),
            OptionalLong.empty(),
            OptionalLong.empty());
    return new IndustryCaptureV1(observation, disruptionEvidenceSources);
  }

  private CachedIndustrySpecFieldsV1 industrySpecFields(IndustrySpecAPI spec, String fallbackName) {
    if (spec == null) {
      return new CachedIndustrySpecFieldsV1(
          fallbackName,
          StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID,
          Collections.<String>emptyList());
    }
    CachedIndustrySpecFieldsV1 cached = industrySpecFieldsByIdentity.get(spec);
    if (cached != null) {
      return cached;
    }
    String displayName = safe(spec.getName(), fallbackName);
    ModSpecAPI sourceMod = spec.getSourceMod();
    String sourceModId =
        sourceMod == null
            ? StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID
            : stableIdentity(sourceMod.getId(), "unknown", true);
    List<String> tags =
        spec.getTags() == null
            ? Collections.<String>emptyList()
            : Collections.unmodifiableList(new ArrayList<String>(spec.getTags()));
    cached = new CachedIndustrySpecFieldsV1(displayName, sourceModId, tags);
    industrySpecFieldsByIdentity.put(spec, cached);
    return cached;
  }

  private List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
      readDisruptionEvidenceSources(Industry industry) {
    try {
      List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> sources =
          disruptionEvidenceSourceProvider.apply(industry);
      return sources == null
          ? Collections
              .<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>emptyList()
          : sources;
    } catch (RuntimeException | LinkageError failure) {
      return Collections
          .<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>emptyList();
    }
  }

  private static List<String> commodityIds(List<MutableCommodityQuantity> values) {
    if (values == null) {
      return Collections.emptyList();
    }
    List<String> result = new ArrayList<String>();
    for (MutableCommodityQuantity value : values) {
      if (value != null) {
        result.add(safe(value.getCommodityId(), "unknown"));
      }
    }
    return result;
  }

  private static String stableIdentity(String raw, String fallback, boolean sourceModIdentity) {
    String canonical =
        sourceModIdentity
            ? StarsectorStableIdentityV1.sourceModId(raw)
            : StarsectorStableIdentityV1.commodityId(raw);
    return canonical == null ? fallback : canonical;
  }

  private static OptionalLong optionalModifiedValue(com.fs.starfarer.api.combat.MutableStat value) {
    return value == null ? OptionalLong.empty() : optionalFixed4(value.getModifiedValue());
  }

  private static OptionalLong safelyOptionalIncome(Industry industry) {
    try {
      return optionalModifiedValue(industry.getIncome());
    } catch (RuntimeException | LinkageError failure) {
      return OptionalLong.empty();
    }
  }

  private static OptionalLong safelyOptionalUpkeep(Industry industry) {
    try {
      return optionalModifiedValue(industry.getUpkeep());
    } catch (RuntimeException | LinkageError failure) {
      return OptionalLong.empty();
    }
  }

  private static OptionalLong safelyOptionalDisruption(Industry industry) {
    try {
      return optionalFixed3(industry.getDisruptedDays());
    } catch (RuntimeException | LinkageError failure) {
      return OptionalLong.empty();
    }
  }

  private static OptionalLong optionalFixed3(float value) {
    return optionalFixed(value, 1000.0d);
  }

  private static OptionalLong optionalFixed4(float value) {
    return optionalFixed(value, 10000.0d);
  }

  private static OptionalLong optionalFixed(float value, double scale) {
    return ObservationFixedPointV1.optionalFixed(value, scale);
  }

  private List<GameMarketObservation> projectCapturedMarkets(
      List<GameMarketObservation> markets,
      Map<
              GameIndustryObservation,
              List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          evidenceSources,
      CaptureMode mode) {
    if (markets.isEmpty()) {
      return markets;
    }
    switch (mode) {
      case FULL:
        return applyProjection(markets, sourceProjection.projectMarkets(markets, evidenceSources));
      case MARKET_DAY:
        return applyConditionProjection(markets);
      case COMPANY_DAY:
        if (!hasAnyEvidenceSources(evidenceSources)) {
          return markets;
        }
        return applyIndustryEvidenceProjection(markets, evidenceSources);
      default:
        throw new IllegalStateException("unsupported economy capture mode");
    }
  }

  private static boolean hasAnyEvidenceSources(
      Map<
              GameIndustryObservation,
              List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          evidenceSources) {
    for (List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> sources :
        evidenceSources.values()) {
      if (sources != null && !sources.isEmpty()) {
        return true;
      }
    }
    return false;
  }

  private List<GameMarketObservation> applyConditionProjection(
      List<GameMarketObservation> markets) {
    List<GameMarketConditionObservation> conditions =
        new ArrayList<GameMarketConditionObservation>();
    int[] conditionCounts = new int[markets.size()];
    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      List<GameMarketConditionObservation> marketConditions = markets.get(marketIndex).conditions();
      conditionCounts[marketIndex] = marketConditions.size();
      conditions.addAll(marketConditions);
    }
    if (conditions.isEmpty()) {
      return markets;
    }
    List<String> hashes = sourceProjection.projectConditions(conditions);
    if (hashes.size() != conditions.size()) {
      throw new IllegalStateException("condition source projection count differs");
    }
    int cursor = 0;
    List<GameMarketObservation> result = new ArrayList<GameMarketObservation>(markets.size());
    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      List<GameMarketConditionObservation> projected =
          new ArrayList<GameMarketConditionObservation>(conditionCounts[marketIndex]);
      for (int index = 0; index < conditionCounts[marketIndex]; index++) {
        projected.add(conditions.get(cursor).withProjectedSourceHash(hashes.get(cursor)));
        cursor++;
      }
      result.add(markets.get(marketIndex).withProjectedConditions(projected));
    }
    return Collections.unmodifiableList(result);
  }

  private List<GameMarketObservation> applyIndustryEvidenceProjection(
      List<GameMarketObservation> markets,
      Map<
              GameIndustryObservation,
              List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          evidenceSources) {
    List<GameObservationSourceProjectionV1.IndustryProjectionV1> projections =
        sourceProjection.projectIndustryEvidence(markets, evidenceSources);
    int totalIndustries = 0;
    for (GameMarketObservation market : markets) {
      totalIndustries += market.industries().size();
    }
    if (projections.size() != totalIndustries) {
      throw new IllegalStateException("industry evidence projection count differs");
    }
    int cursor = 0;
    List<GameMarketObservation> result = new ArrayList<GameMarketObservation>(markets.size());
    for (GameMarketObservation market : markets) {
      List<GameIndustryObservation> merged =
          new ArrayList<GameIndustryObservation>(market.industries().size());
      for (GameIndustryObservation industry : market.industries()) {
        StarsectorIndustryDisruptionEvidenceV1 evidence =
            Objects.requireNonNull(
                projections.get(cursor++).evidence(), "industry evidence projection");
        merged.add(
            industry.withMergedEvidence(
                evidence.permanentDamageMinorUnits(), evidence.restartCostMinorUnits()));
      }
      result.add(market.withMergedIndustryEvidence(merged));
    }
    return Collections.unmodifiableList(result);
  }

  static List<GameMarketObservation> applyProjection(
      List<GameMarketObservation> markets,
      List<GameObservationSourceProjectionV1.MarketProjectionV1> projections) {
    if (markets.size() != projections.size()) {
      throw new IllegalStateException("observation source projection market count differs");
    }
    List<GameMarketObservation> result = new ArrayList<GameMarketObservation>(markets.size());
    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      GameMarketObservation sourceMarket = markets.get(marketIndex);
      GameObservationSourceProjectionV1.MarketProjectionV1 marketProjection =
          Objects.requireNonNull(projections.get(marketIndex), "marketProjection");
      if (sourceMarket.industries().size() != marketProjection.industries().size()
          || sourceMarket.commodities().size() != marketProjection.commodities().size()
          || sourceMarket.conditions().size() != marketProjection.conditions().size()) {
        throw new IllegalStateException("observation source projection child count differs");
      }
      List<GameIndustryObservation> industries =
          new ArrayList<GameIndustryObservation>(sourceMarket.industries().size());
      for (int index = 0; index < sourceMarket.industries().size(); index++) {
        GameIndustryObservation sourceIndustry = sourceMarket.industries().get(index);
        GameObservationSourceProjectionV1.IndustryProjectionV1 industryProjection =
            marketProjection.industries().get(index);
        StarsectorIndustryDisruptionEvidenceV1 disruptionEvidence =
            Objects.requireNonNull(industryProjection.evidence(), "disruptionEvidence");
        industries.add(
            sourceIndustry.withProjectedEvidence(
                disruptionEvidence.permanentDamageMinorUnits(),
                disruptionEvidence.restartCostMinorUnits(),
                industryProjection.sourceHash()));
      }
      List<GameCommodityObservation> commodities =
          new ArrayList<GameCommodityObservation>(sourceMarket.commodities().size());
      for (int index = 0; index < sourceMarket.commodities().size(); index++) {
        commodities.add(
            sourceMarket
                .commodities()
                .get(index)
                .withProjectedSourceHash(marketProjection.commodities().get(index)));
      }
      List<GameMarketConditionObservation> conditions =
          new ArrayList<GameMarketConditionObservation>(sourceMarket.conditions().size());
      for (int index = 0; index < sourceMarket.conditions().size(); index++) {
        conditions.add(
            sourceMarket
                .conditions()
                .get(index)
                .withProjectedSourceHash(marketProjection.conditions().get(index)));
      }
      result.add(
          sourceMarket.withProjectedSources(
              industries, commodities, conditions, marketProjection.sourceHash()));
    }
    return Collections.unmodifiableList(result);
  }

  private enum CaptureMode {
    FULL,
    MARKET_DAY,
    COMPANY_DAY
  }

  private static final class IndustryCaptureV1 {
    private final GameIndustryObservation observation;
    private final List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
        evidenceSources;

    private IndustryCaptureV1(
        GameIndustryObservation observation,
        List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> evidenceSources) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.evidenceSources =
          Collections.unmodifiableList(
              new ArrayList<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>(
                  Objects.requireNonNull(evidenceSources, "evidenceSources")));
    }

    private GameIndustryObservation observation() {
      return observation;
    }

    private List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
        evidenceSources() {
      return evidenceSources;
    }
  }

  /** 一次不可变宿主经济观察；只携带原始市场与完整性计数，不包含分类或业务决策。 */
  private static final class TransitionCaptureCacheV1 {
    private boolean active;
    private SectorAPI sector;
    private RawCaptureV1 raw;
    private EconomySectorClassificationBatchV1 classification;
    private boolean classificationReusableForCompanyDay;

    private void begin() {
      active = true;
      sector = null;
      raw = null;
      classification = null;
      classificationReusableForCompanyDay = false;
    }

    private void clear() {
      active = false;
      sector = null;
      raw = null;
      classification = null;
      classificationReusableForCompanyDay = false;
    }

    private void rememberMarketDayClassification(EconomySectorClassificationBatchV1 value) {
      classification = Objects.requireNonNull(value, "classification");
      classificationReusableForCompanyDay = raw != null && !raw.hasAnyIndustryEvidenceSources();
    }
  }

  private static final class RawCaptureV1 {
    private final GameRuntimeIdentity identity;
    private final int factionCount;
    private final int visibleMarketCount;
    private final int hiddenMarketCount;
    private final int conditionOnlyMarketCount;
    private final int failedMarketCount;
    private final int failedIndustryCount;
    private final int failedCommodityCount;
    private final List<String> sourceModIds;
    private final List<String> sourceModIdsWithoutConditions;
    private final int industryInstanceCount;
    private final int uniqueIndustryCount;
    private final int economicCommodityCount;
    private final List<String> industryIds;
    private final List<GameMarketObservation> markets;
    private final Map<String, Integer> factionColorsById;
    private final List<String> mobileMarketIds;
    private final Map<
            GameIndustryObservation,
            List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
        industryEvidenceSources;
    private final boolean conditionsCaptured;

    private RawCaptureV1(
        GameRuntimeIdentity identity,
        int factionCount,
        int visibleMarketCount,
        int hiddenMarketCount,
        int conditionOnlyMarketCount,
        int failedMarketCount,
        int failedIndustryCount,
        int failedCommodityCount,
        List<String> sourceModIds,
        List<String> sourceModIdsWithoutConditions,
        int industryInstanceCount,
        int uniqueIndustryCount,
        int economicCommodityCount,
        List<String> industryIds,
        List<GameMarketObservation> markets,
        Map<
                GameIndustryObservation,
                List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
            industryEvidenceSources,
        boolean conditionsCaptured,
        Map<String, Integer> factionColorsById,
        List<String> mobileMarketIds) {
      this.identity = Objects.requireNonNull(identity, "identity");
      this.factionCount = factionCount;
      this.visibleMarketCount = visibleMarketCount;
      this.hiddenMarketCount = hiddenMarketCount;
      this.conditionOnlyMarketCount = conditionOnlyMarketCount;
      this.failedMarketCount = failedMarketCount;
      this.failedIndustryCount = failedIndustryCount;
      this.failedCommodityCount = failedCommodityCount;
      this.sourceModIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(sourceModIds, "sourceModIds")));
      this.sourceModIdsWithoutConditions =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(
                      sourceModIdsWithoutConditions, "sourceModIdsWithoutConditions")));
      this.industryInstanceCount = industryInstanceCount;
      this.uniqueIndustryCount = uniqueIndustryCount;
      this.economicCommodityCount = economicCommodityCount;
      this.industryIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(industryIds, "industryIds")));
      this.markets =
          Collections.unmodifiableList(
              new ArrayList<GameMarketObservation>(Objects.requireNonNull(markets, "markets")));
      this.factionColorsById =
          Collections.unmodifiableMap(
              new TreeMap<String, Integer>(
                  Objects.requireNonNull(factionColorsById, "factionColorsById")));
      this.mobileMarketIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(mobileMarketIds, "mobileMarketIds")));
      this.industryEvidenceSources =
          Objects.requireNonNull(industryEvidenceSources, "industryEvidenceSources");
      this.conditionsCaptured = conditionsCaptured;
    }

    private boolean canProject(CaptureMode mode) {
      return mode == CaptureMode.COMPANY_DAY || conditionsCaptured;
    }

    private CaptureV1 project(CaptureMode mode, StarsectorEconomyObserver observer) {
      List<GameMarketObservation> projected =
          observer.projectCapturedMarkets(markets, industryEvidenceSources, mode);
      List<String> projectedSourceModIds =
          mode == CaptureMode.COMPANY_DAY ? sourceModIdsWithoutConditions : sourceModIds;
      return new CaptureV1(
          identity,
          factionCount,
          visibleMarketCount,
          hiddenMarketCount,
          conditionOnlyMarketCount,
          failedMarketCount,
          failedIndustryCount,
          failedCommodityCount,
          projectedSourceModIds,
          industryInstanceCount,
          uniqueIndustryCount,
          economicCommodityCount,
          industryIds,
          projected,
          factionColorsById,
          mobileMarketIds);
    }

    private boolean hasAnyIndustryEvidenceSources() {
      return StarsectorEconomyObserver.hasAnyEvidenceSources(industryEvidenceSources);
    }
  }

  /** 行业定义对象的只读展示字段；不缓存任何市场或工业生产动态值。 */
  private static final class CachedIndustrySpecFieldsV1 {
    final String displayName;
    final String sourceModId;
    final List<String> tags;

    CachedIndustrySpecFieldsV1(String displayName, String sourceModId, List<String> tags) {
      this.displayName = displayName;
      this.sourceModId = sourceModId;
      this.tags = tags;
    }
  }

  static final class CaptureV1 {
    private final GameRuntimeIdentity identity;
    private final int factionCount;
    private final int visibleMarketCount;
    private final int hiddenMarketCount;
    private final int conditionOnlyMarketCount;
    private final int failedMarketCount;
    private final int failedIndustryCount;
    private final int failedCommodityCount;
    private final int industryInstanceCount;
    private final int uniqueIndustryCount;
    private final int economicCommodityCount;
    private final List<String> sourceModIds;
    private final List<String> industryIds;
    private final List<GameMarketObservation> markets;
    private final Map<String, Integer> factionColorsById;
    private final List<String> mobileMarketIds;
    private final EconomySectorClassificationBatchV1 classification;

    CaptureV1(
        GameRuntimeIdentity identity,
        int factionCount,
        int visibleMarketCount,
        int hiddenMarketCount,
        int conditionOnlyMarketCount,
        int failedMarketCount,
        int failedIndustryCount,
        int failedCommodityCount,
        List<String> sourceModIds,
        int industryInstanceCount,
        int uniqueIndustryCount,
        int economicCommodityCount,
        List<String> industryIds,
        List<GameMarketObservation> markets) {
      this(
          identity,
          factionCount,
          visibleMarketCount,
          hiddenMarketCount,
          conditionOnlyMarketCount,
          failedMarketCount,
          failedIndustryCount,
          failedCommodityCount,
          sourceModIds,
          industryInstanceCount,
          uniqueIndustryCount,
          economicCommodityCount,
          industryIds,
          markets,
          Collections.<String, Integer>emptyMap());
    }

    CaptureV1(
        GameRuntimeIdentity identity,
        int factionCount,
        int visibleMarketCount,
        int hiddenMarketCount,
        int conditionOnlyMarketCount,
        int failedMarketCount,
        int failedIndustryCount,
        int failedCommodityCount,
        List<String> sourceModIds,
        int industryInstanceCount,
        int uniqueIndustryCount,
        int economicCommodityCount,
        List<String> industryIds,
        List<GameMarketObservation> markets,
        Map<String, Integer> factionColorsById) {
      this(
          identity,
          factionCount,
          visibleMarketCount,
          hiddenMarketCount,
          conditionOnlyMarketCount,
          failedMarketCount,
          failedIndustryCount,
          failedCommodityCount,
          sourceModIds,
          industryInstanceCount,
          uniqueIndustryCount,
          economicCommodityCount,
          industryIds,
          markets,
          factionColorsById,
          Collections.<String>emptyList(),
          null);
    }

    CaptureV1(
        GameRuntimeIdentity identity,
        int factionCount,
        int visibleMarketCount,
        int hiddenMarketCount,
        int conditionOnlyMarketCount,
        int failedMarketCount,
        int failedIndustryCount,
        int failedCommodityCount,
        List<String> sourceModIds,
        int industryInstanceCount,
        int uniqueIndustryCount,
        int economicCommodityCount,
        List<String> industryIds,
        List<GameMarketObservation> markets,
        Map<String, Integer> factionColorsById,
        List<String> mobileMarketIds) {
      this(
          identity,
          factionCount,
          visibleMarketCount,
          hiddenMarketCount,
          conditionOnlyMarketCount,
          failedMarketCount,
          failedIndustryCount,
          failedCommodityCount,
          sourceModIds,
          industryInstanceCount,
          uniqueIndustryCount,
          economicCommodityCount,
          industryIds,
          markets,
          factionColorsById,
          mobileMarketIds,
          null);
    }

    private CaptureV1(
        GameRuntimeIdentity identity,
        int factionCount,
        int visibleMarketCount,
        int hiddenMarketCount,
        int conditionOnlyMarketCount,
        int failedMarketCount,
        int failedIndustryCount,
        int failedCommodityCount,
        List<String> sourceModIds,
        int industryInstanceCount,
        int uniqueIndustryCount,
        int economicCommodityCount,
        List<String> industryIds,
        List<GameMarketObservation> markets,
        Map<String, Integer> factionColorsById,
        List<String> mobileMarketIds,
        EconomySectorClassificationBatchV1 classification) {
      this.identity = Objects.requireNonNull(identity, "identity");
      this.factionCount = factionCount;
      this.visibleMarketCount = visibleMarketCount;
      this.hiddenMarketCount = hiddenMarketCount;
      this.conditionOnlyMarketCount = conditionOnlyMarketCount;
      this.failedMarketCount = failedMarketCount;
      this.failedIndustryCount = failedIndustryCount;
      this.failedCommodityCount = failedCommodityCount;
      this.industryInstanceCount = industryInstanceCount;
      this.uniqueIndustryCount = uniqueIndustryCount;
      this.economicCommodityCount = economicCommodityCount;
      this.sourceModIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(sourceModIds, "sourceModIds")));
      this.industryIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(industryIds, "industryIds")));
      this.markets =
          Collections.unmodifiableList(
              new ArrayList<GameMarketObservation>(Objects.requireNonNull(markets, "markets")));
      this.factionColorsById =
          Collections.unmodifiableMap(
              new TreeMap<String, Integer>(
                  Objects.requireNonNull(factionColorsById, "factionColorsById")));
      this.mobileMarketIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(mobileMarketIds, "mobileMarketIds")));
      this.classification = classification;
    }

    int visibleMarketCount() {
      return visibleMarketCount;
    }

    int failedMarketCount() {
      return failedMarketCount;
    }

    int failedIndustryCount() {
      return failedIndustryCount;
    }

    int failedCommodityCount() {
      return failedCommodityCount;
    }

    List<GameMarketObservation> markets() {
      return markets;
    }

    List<String> mobileMarketIds() {
      return mobileMarketIds;
    }

    EconomySectorClassificationBatchV1 classification() {
      if (classification == null) {
        throw new IllegalStateException("company day capture classification is missing");
      }
      return classification;
    }

    CaptureV1 withCompanyDayClassification(EconomySectorClassificationBatchV1 value) {
      return new CaptureV1(
          identity,
          factionCount,
          visibleMarketCount,
          hiddenMarketCount,
          conditionOnlyMarketCount,
          failedMarketCount,
          failedIndustryCount,
          failedCommodityCount,
          sourceModIds,
          industryInstanceCount,
          uniqueIndustryCount,
          economicCommodityCount,
          industryIds,
          markets,
          factionColorsById,
          mobileMarketIds,
          Objects.requireNonNull(value, "classification"));
    }

    GameEconomySnapshot withClassification(EconomySectorClassificationBatchV1 classification) {
      return new GameEconomySnapshot(
          identity,
          factionCount,
          visibleMarketCount,
          hiddenMarketCount,
          conditionOnlyMarketCount,
          failedMarketCount,
          failedIndustryCount,
          failedCommodityCount,
          sourceModIds,
          industryInstanceCount,
          uniqueIndustryCount,
          economicCommodityCount,
          industryIds,
          markets,
          Objects.requireNonNull(classification, "classification"),
          factionColorsById,
          mobileMarketIds);
    }
  }
}
