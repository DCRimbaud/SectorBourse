/*
 * 文件职责：从活动 Starsector 经济、玩家钱包和启用 Mod observation 创建首个可玩 runtime generation。
 * 关键输入输出：Campaign Sector 与空 StateStore 输入；首代 runtime 协调器和已确认保存结果输出。
 * 生命周期：只在游戏主线程读取平台对象；钱包、市场、NPC 股票和 opening journal 必须同代组装。
 * 失败语义：无有效市场/钱包或首代未确认时 fail closed，不发布半运行时。
 * 已知风险：真实游戏 map、平台 API 与物理存档行为需游戏副本集成验证。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.persistence;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.market.ProductionPublicSignalPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorEquityMarketLiquidityPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.market.StarsectorEquityValuationPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketPriceTransitionPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorProductionPublicSignalPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorRuntimeCompositionIdentityPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCommittedStockRiskEvaluationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyObservationFactoryV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorLedgerDigestPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorOpeningBalanceBootstrapPortV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.GameRuntimeIdentity;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorPlayerWalletObserver;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitSettings;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.bootstrap.runtime.OpeningBalanceBootstrapResultV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.CompatibilitySeal;
import org.sectorbourse.contracts.persistence.DiagnosticsSummary;
import org.sectorbourse.contracts.persistence.EconomySampleSeal;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.RiskPolicy;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.wallet.GameWalletObservation;

/** 使用活动 Starsector observation 创建首个可玩 runtime generation。 */
public final class StarsectorFreshSessionBootstrap {
  /** runtime、wallet ledger 与 wallet saga 共用的稳定账户身份。 */
  public static final String PLAYER_ACCOUNT_ID = "player";

  private static final String PRODUCER_VERSION = "0.0.0-stage3-preview";
  private static final String BRANCH_ID = "main";
  private static final Logger LOG = Global.getLogger(StarsectorFreshSessionBootstrap.class);

  private StarsectorFreshSessionBootstrap() {}

  /**
   * 创建并提交首个 runtime generation。
   *
   * @param sector 活动 campaign sector
   * @param stateStore 空的游戏后端 StateStore
   * @return 已提交 runtime 协调器
   * @throws IllegalArgumentException 无有效市场或钱包可用时抛出
   * @throws IllegalStateException 首代未确认时抛出
   */
  public static FreshBootstrapResultV1 create(SectorAPI sector, StateStore stateStore) {
    return create(sector, stateStore, new StarsectorProductionPublicSignalPortV1());
  }

  /**
   * 使用调用方提供的公开信号端口创建首个 runtime generation。
   *
   * @param sector 活动 campaign sector
   * @param stateStore 空的游戏后端 StateStore
   * @param publicSignalPort 绑定当前 Campaign listener journal 的生产端口
   * @return 已提交 runtime 协调器
   */
  public static FreshBootstrapResultV1 create(
      SectorAPI sector, StateStore stateStore, ProductionPublicSignalPortV1 publicSignalPort) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(publicSignalPort, "publicSignalPort");
    GameEconomySnapshot economy = new StarsectorEconomyObserver().observe(sector);
    int marketIncomeEvidence = 0;
    int marketUpkeepEvidence = 0;
    int industryIncomeEvidence = 0;
    int industryUpkeepEvidence = 0;
    for (org.sectorbourse.adapters.starsector.observation.GameMarketObservation market :
        economy.markets()) {
      if (market.industryIncomeMinorUnits().isPresent()) {
        marketIncomeEvidence++;
      }
      if (market.industryUpkeepMinorUnits().isPresent()) {
        marketUpkeepEvidence++;
      }
      for (org.sectorbourse.adapters.starsector.observation.GameIndustryObservation industry :
          market.industries()) {
        if (industry.incomeMinorUnits().isPresent()) {
          industryIncomeEvidence++;
        }
        if (industry.upkeepMinorUnits().isPresent()) {
          industryUpkeepEvidence++;
        }
      }
    }
    LOG.info(
        "[SXB][BOOTSTRAP] markets="
            + economy.markets().size()
            + " marketIncomeEvidence="
            + marketIncomeEvidence
            + " marketUpkeepEvidence="
            + marketUpkeepEvidence
            + " industryIncomeEvidence="
            + industryIncomeEvidence
            + " industryUpkeepEvidence="
            + industryUpkeepEvidence);
    GameWalletObservation wallet =
        new StarsectorPlayerWalletObserver(StarsectorWalletCreditLimitSettings.load())
            .observe(sector);
    if (!wallet.isObserved() || !wallet.gameDay().isPresent()) {
      throw new IllegalArgumentException("player wallet is unavailable for fresh bootstrap");
    }
    long day = wallet.gameDay().getAsLong();
    CampaignStartConfigurationV1 campaignStartConfiguration =
        StarsectorCampaignStartSettings.loadCurrent();
    long boardLotSize = campaignStartConfiguration.boardLotSize();
    NpcEquityBootstrapValuationPortV1 bootstrapValuationPolicy =
        StarsectorCampaignStartSettings.resolveValuationPolicy(campaignStartConfiguration);
    CompanyCatalogV1 companyCatalog = CompanyCatalogSettings.load();
    NpcEquityBootstrapPlanner equityPlanner =
        new NpcEquityBootstrapPlanner(
            StarsectorEquityValuationPortV1.INSTANCE,
            StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE,
            boardLotSize,
            bootstrapValuationPolicy,
            companyCatalog,
            StarsectorEquityMarketLiquidityPolicyProjectionV1.INSTANCE,
            StarsectorCompanyObservationFactoryV1.INSTANCE);
    EconomyCompanyProjectionPolicyV1 companyPolicy =
        campaignStartConfiguration.companyProjectionPolicy();
    long bootstrapSharesOutstanding = campaignStartConfiguration.bootstrapSharesOutstandingUnits();
    Price bootstrapFallbackPrice = campaignStartConfiguration.bootstrapFallbackPrice();
    EconomyCompanyProjectionBatchV1 companyProjections =
        StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE.project(
            economy.classification(), companyPolicy, companyCatalog, day);
    Map<String, IndustryDisruptionProjectionV1> disruptionsByInstrument =
        StarsectorIndustryDisruptionValuationPortV1.INSTANCE.projectForCompanies(
            companyProjections, economy.classification());
    NpcEquityBootstrapPlanV1 equityPlan =
        equityPlanner.plan(
            companyProjections,
            disruptionsByInstrument,
            day,
            bootstrapFallbackPrice,
            bootstrapSharesOutstanding);
    int fundamentalSelections = 0;
    long minimumReferencePriceRaw = Long.MAX_VALUE;
    long maximumReferencePriceRaw = Long.MIN_VALUE;
    for (NpcEquityBootstrapPlanV1.SelectionV1 selection : equityPlan.selections()) {
      if (selection.fundamentalPriceAvailable()) {
        fundamentalSelections++;
      }
      minimumReferencePriceRaw =
          Math.min(minimumReferencePriceRaw, selection.referencePrice().raw());
      maximumReferencePriceRaw =
          Math.max(maximumReferencePriceRaw, selection.referencePrice().raw());
    }
    LOG.info(
        "[SXB][BOOTSTRAP] projections="
            + companyProjections.companies().size()
            + " selections="
            + equityPlan.selections().size()
            + " fundamental="
            + fundamentalSelections
            + " fallback="
            + (equityPlan.selections().size() - fundamentalSelections)
            + " referencePriceRaw=["
            + (minimumReferencePriceRaw == Long.MAX_VALUE ? 0L : minimumReferencePriceRaw)
            + ","
            + (maximumReferencePriceRaw == Long.MIN_VALUE ? 0L : maximumReferencePriceRaw)
            + "]"
            + " boardLot="
            + boardLotSize
            + " marketCapRangeCredits=["
            + bootstrapValuationPolicy.policy().minimumMarketCapCredits()
            + ","
            + bootstrapValuationPolicy.policy().maximumMarketCapCredits()
            + "] valuationPolicy="
            + bootstrapValuationPolicy.policy().policyHash()
            + " fallbackPriceRaw="
            + bootstrapFallbackPrice.raw());
    FallbackCompanyEvidence fallback = null;
    if (!equityPlan.hasSelection()) {
      fallback =
          selectFallbackCompany(economy)
              .orElseThrow(() -> new IllegalArgumentException("no public NPC market is available"));
      equityPlan =
          equityPlanner.fallback(
              fallback.company,
              day,
              bootstrapFallbackPrice,
              bootstrapSharesOutstanding,
              fallback.sourceEvidenceHash);
      LOG.warn(
          "[SXB][BOOTSTRAP] No classified NPC company is eligible; using non-fundamental "
              + "fallback equity for market "
              + fallback.marketId
              + ".");
    }
    NpcEquityBootstrapPlanV1.SelectionV1 selected = equityPlan.primary();
    MarketRuntimeConfigurationV1 marketConfiguration =
        campaignStartConfiguration.marketRuntimeConfiguration(selected.instrumentId());
    OrderCapacityPolicyV1 orderCapacityPolicy = StarsectorOrderSettings.loadCapacityPolicy();
    List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets =
        selectBootstrapMarkets(equityPlan, marketConfiguration);
    GenerationId generation = GenerationId.of(1L);
    GameRuntimeIdentity identity = economy.identity();
    String lineageId = "campaign-" + shortHash(identity.campaignSeed(), identity.playerName());
    String openingBasisId =
        "opening-"
            + shortHash(
                identity.campaignSeed(),
                identity.playerName(),
                selected.instrumentId(),
                Long.toString(day));
    OpeningBalanceBootstrapResultV1 opening =
        StarsectorOpeningBalanceBootstrapPortV1.INSTANCE.prepare(
            lineageId, openingBasisId, PLAYER_ACCOUNT_ID, wallet);
    String runtimeId = "runtime-" + shortHash(identity.campaignSeed(), identity.playerName());
    StarsectorMarketDayOpenSource initialDaySource =
        new StarsectorMarketDayOpenSource(
            sector, generation, campaignStartConfiguration, publicSignalPort);
    List<String> initialInstrumentIds = new ArrayList<String>(bootstrapMarkets.size());
    for (NpcEquityBootstrapPlanV1.SelectionV1 marketSelection : bootstrapMarkets) {
      initialInstrumentIds.add(marketSelection.instrumentId());
    }
    Collections.sort(initialInstrumentIds);
    Map<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>(
            initialDaySource.openInitialDay(day, initialInstrumentIds).markets());
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withRuntimeId(runtimeId)
            .withGenerationId(generation)
            .withInitialMarkets(markets, marketConfiguration)
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(reservationPolicy())
            .withOrderCapacityPolicy(orderCapacityPolicy)
            .withRiskPolicy(StockRiskPolicyV1.currentRetailDefault())
            .withStockRiskEvaluationPort(StarsectorCommittedStockRiskEvaluationPortV1.INSTANCE)
            .withIndustryDisruptionValuationPort(
                StarsectorIndustryDisruptionValuationPortV1.INSTANCE)
            .withPriceTransitionPort(StarsectorMarketPriceTransitionPortV1.INSTANCE)
            .withLedgerDigestPort(StarsectorLedgerDigestPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(StarsectorRuntimeCompositionIdentityPortV1.INSTANCE)
            .withCompanyCatalog(companyCatalog)
            .withMarketDayOpenSource(initialDaySource)
            .withOpeningTransactions(opening.transactions())
            .build();
    RustTradingAuthorityV1 authority = null;
    try {
      authority = RustTradingAuthorityV1.initialize(runtime, PLAYER_ACCOUNT_ID);
      runtime.bindCompanyLifecycleAuthority(authority.companyLifecycleAuthority());
      CompanyObservationBatchV1 initialCompanyObservations =
          fallback == null
              ? StarsectorCompanyObservationFactoryV1.INSTANCE.create(
                  companyProjections, day, 0L, false)
              : StarsectorCompanyObservationFactoryV1.INSTANCE.createFallback(
                  selected.instrument().company(),
                  fallback.marketId,
                  fallback.sourceEvidenceHash,
                  fallback.playerOwned,
                  day,
                  false);
      CompanyLifecycleMutationResultV1 lifecycle =
          runtime.observeCompanyLifecycle(
              initialCompanyObservations, NpcEquityBootstrapPlanner.bootstrapLifecyclePolicy());
      if (lifecycle.status() != CompanyLifecycleMutationStatusV1.APPLIED
          && lifecycle.status() != CompanyLifecycleMutationStatusV1.REPLAYED) {
        throw new IllegalStateException(
            "fresh company lifecycle observation was not accepted: " + lifecycle.status());
      }
      if (economy.completeObservation()) {
        runtime.observeIndustryDisruptions(economy.classification(), day);
      }
      CoreSessionRuntimePersistenceCoordinator coordinator =
          CoreSessionRuntimePersistenceCoordinator.createFresh(
              stateStore,
              runtime,
              withCampaignStartConfiguration(opening.journalText(), campaignStartConfiguration),
              "sxb-fresh-" + shortHash(identity.campaignSeed(), Long.toString(day)),
              metadata(
                  economy,
                  wallet,
                  lineageId,
                  openingBasisId,
                  selected,
                  equityPlan,
                  marketConfiguration,
                  campaignStartConfiguration),
              companyCatalog);
      return new FreshBootstrapResultV1(coordinator, authority);
    } catch (RuntimeException | LinkageError failure) {
      if (authority != null) {
        authority.close();
      }
      runtime.close();
      SectorBourseDiagnosticLog.warn(LOG, "SXB-BOOTSTRAP-FRESH", "fresh runtime creation", failure);
      throw failure;
    }
  }

  /** 新战役引导结果，持有同一活动的运行时协调器与 Rust 权威。 */
  public static final class FreshBootstrapResultV1 {
    private final CoreSessionRuntimePersistenceCoordinator coordinator;
    private final RustTradingAuthorityV1 authority;

    private FreshBootstrapResultV1(
        CoreSessionRuntimePersistenceCoordinator coordinator, RustTradingAuthorityV1 authority) {
      this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
      this.authority = Objects.requireNonNull(authority, "authority");
    }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "引导结果把唯一的运行时协调器移交给同一主线程组合根。")
    public CoreSessionRuntimePersistenceCoordinator coordinator() {
      return coordinator;
    }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "引导结果把唯一的 Rust 权威句柄移交给同一主线程组合根。")
    public RustTradingAuthorityV1 authority() {
      return authority;
    }
  }

  private static List<NpcEquityBootstrapPlanV1.SelectionV1> selectBootstrapMarkets(
      NpcEquityBootstrapPlanV1 equityPlan, MarketRuntimeConfigurationV1 configuration) {
    int requestedCount =
        configuration.multiInstrumentEnabled() ? configuration.maximumInstrumentCount() : 1;
    int count = Math.min(requestedCount, equityPlan.selections().size());
    return Collections.unmodifiableList(
        new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>(
            equityPlan.selections().subList(0, count)));
  }

  private static Optional<FallbackCompanyEvidence> selectFallbackCompany(
      GameEconomySnapshot economy) {
    Map<String, FallbackCompanyEvidence> candidates =
        new TreeMap<String, FallbackCompanyEvidence>();
    for (GameMarketObservation market : economy.markets()) {
      // 玩家持有公司需要独立发行方生命周期，不能静默作为 NPC fallback 股票展示。
      if (market.playerOwned()) {
        continue;
      }
      List<String> sectors = new ArrayList<String>();
      for (GameIndustryObservation industry : market.industries()) {
        sectors.add(industry.id());
      }
      if (sectors.isEmpty()) {
        sectors.addAll(market.industryIds());
      }
      if (sectors.isEmpty()) {
        sectors.add("market-" + market.marketId());
      }
      for (String sector : sectors) {
        String normalizedSector = normalizedIdentifier(sector);
        CompanyIdentityV1 legacyCompany =
            new CompanyIdentityV1(
                CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
                normalizedIdentifier(market.factionId()),
                normalizedSector,
                Optional.<String>empty(),
                0L,
                "sxb.company.equity."
                    + shortHash(market.factionId(), market.marketId(), normalizedSector));
        candidates.put(
            market.marketId() + "\u0000" + normalizedSector,
            new FallbackCompanyEvidence(
                legacyCompany, market.marketId(), market.sourceHash(), market.playerOwned()));
      }
    }
    return candidates.isEmpty()
        ? Optional.<FallbackCompanyEvidence>empty()
        : Optional.of(candidates.values().iterator().next());
  }

  private static RootMetadata metadata(
      GameEconomySnapshot economy,
      GameWalletObservation wallet,
      String lineageId,
      String openingBasisId,
      NpcEquityBootstrapPlanV1.SelectionV1 selected,
      NpcEquityBootstrapPlanV1 equityPlan,
      MarketRuntimeConfigurationV1 marketConfiguration,
      CampaignStartConfigurationV1 campaignStartConfiguration) {
    GameRuntimeIdentity identity = economy.identity();
    long day = wallet.gameDay().getAsLong();
    String environmentHash =
        prefixedHash(identity.gameVersion(), identity.campaignSeed(), identity.playerFaction());
    String modOrderHash = prefixedHash(enabledModOrder());
    String settingsHash =
        prefixedHash(
            identity.difficulty(),
            Boolean.toString(identity.ironMode()),
            marketConfiguration.configurationHash(),
            MarketLiquidityPolicyV1.MODEL_ID,
            campaignStartConfiguration.configurationHash());
    String economyHash =
        prefixedHash(
            selected.instrumentId(),
            selected.companyId(),
            selected.companyEvidenceHash(),
            selected.valuationEvidenceHash(),
            equityPlan.planHash(),
            Long.toString(day));
    String diagnosticsHash =
        prefixedHash(identity.gameVersion(), identity.playerName(), Long.toString(day));
    Map<String, Integer> extensions = new TreeMap<String, Integer>();
    extensions.put("compatibility", 1);
    extensions.put("diagnostics", 1);
    extensions.put("economy_sample", 1);
    return new RootMetadata(
        PRODUCER_VERSION,
        lineageId,
        BRANCH_ID,
        openingBasisId,
        extensions,
        new CompatibilitySeal(
            1, "C0", identity.gameVersion(), environmentHash, modOrderHash, settingsHash),
        new RiskPolicy("stock-risk-retail-2x-v1", 2, false),
        new EconomySampleSeal("economy-" + day, day, economyHash),
        new DiagnosticsSummary(1, "diagnostics-" + day, diagnosticsHash, day),
        day);
  }

  private static String enabledModOrder() {
    List<ModSpecAPI> mods = Global.getSettings().getModManager().getEnabledModsCopy();
    List<String> values = new ArrayList<String>(mods.size());
    for (ModSpecAPI mod : mods) {
      values.add(mod.getId() + ":" + mod.getVersion());
    }
    Collections.sort(values);
    return String.join("|", values);
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofBps(800L),
        RateBps.ofBps(800L),
        RateBps.ofBps(0L),
        FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION);
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return StarsectorOrderSettings.load();
  }

  private static String withCampaignStartConfiguration(
      String openingJournalText, CampaignStartConfigurationV1 configuration) {
    SectorBourseJournalSnapshotV1 journal = SectorBourseJournalCodec.decode(openingJournalText);
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            journal.openingBalance(),
            journal.walletJournal(),
            journal.companyCatalogBindings(),
            journal.companyNewsArchive(),
            journal.industryDisruptionLedger(),
            configuration));
  }

  private static String shortHash(String... values) {
    return sha256(values).substring(0, 24);
  }

  private static String prefixedHash(String... values) {
    return "sha256:" + sha256(values);
  }

  private static String normalizedIdentifier(String value) {
    String normalized = value.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9-]", "-");
    normalized = normalized.replaceAll("-+", "-").replaceAll("^-|-$", "");
    if (normalized.isEmpty()) {
      normalized = "sector";
    }
    if (normalized.length() > 96) {
      normalized = normalized.substring(0, 96);
    }
    return normalized;
  }

  private static String sha256(String... values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (String value : values) {
        byte[] bytes = Objects.requireNonNull(value, "hashValue").getBytes(StandardCharsets.UTF_8);
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
      }
      byte[] result = digest.digest();
      StringBuilder text = new StringBuilder(result.length * 2);
      for (byte value : result) {
        text.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
      }
      return text.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 algorithm is unavailable", exception);
    }
  }

  private static final class FallbackCompanyEvidence {
    private final CompanyIdentityV1 company;
    private final String marketId;
    private final String sourceEvidenceHash;
    private final boolean playerOwned;

    private FallbackCompanyEvidence(
        CompanyIdentityV1 company,
        String marketId,
        String sourceEvidenceHash,
        boolean playerOwned) {
      this.company = company;
      this.marketId = marketId;
      this.sourceEvidenceHash = sourceEvidenceHash;
      this.playerOwned = playerOwned;
    }
  }
}
