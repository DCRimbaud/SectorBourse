/*
 * 职责：从活动 Starsector 经济、钱包和首日原始观察编码 ABI114 host bootstrap 请求计划。
 * 关键输入输出：Campaign Sector 与公开信号端口输入；严格 JSON 请求、原始日开源和 frozen 开局配置输出。
 * 生命周期：只在游戏主线程读取平台对象；本类不创建 native handle，也不保存第二份业务状态。
 * 失败语义：无有效钱包/市场、重复工具、编码闭合失败一律 fail closed，不返回半份请求。
 * 已知风险：开局配置仍由宿主读取设置后编码，Rust 负责校验、冻结并绑定 committed 快照；设置观察源尚未迁入 Rust。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.persistence;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.market.ProductionPublicSignalPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorEquityMarketLiquidityPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.market.StarsectorEquityValuationPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.market.StarsectorProductionPublicSignalPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyLifecycleAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.StarsectorCompanyObservationFactoryV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.GameRuntimeIdentity;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorPlayerWalletObserver;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitSettings;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.wallet.GameWalletObservation;

/** 使用活动 Starsector observation 准备唯一 ABI114 原始首日 bootstrap 请求。 */
public final class StarsectorFreshSessionBootstrap {
  /** runtime、交易账户与后续 wallet saga 共用的稳定账户身份。 */
  public static final String PLAYER_ACCOUNT_ID = "player";

  private static final Logger LOG = Global.getLogger(StarsectorFreshSessionBootstrap.class);

  private StarsectorFreshSessionBootstrap() {}

  /** 使用当前 Campaign 公开信号端口准备首日请求。 */
  public static FreshBootstrapPlanV1 prepare(SectorAPI sector) {
    return prepare(sector, new StarsectorProductionPublicSignalPortV1());
  }

  /**
   * 准备首个 ABI114 host bootstrap 请求；调用方负责在同一 owner 线程把它提交给 Rust。
   *
   * @param sector 活动 campaign sector
   * @param publicSignalPort 当前 Campaign listener journal 端口
   * @return 严格请求 JSON、首日原始日开源和 frozen 开局配置
   */
  public static FreshBootstrapPlanV1 prepare(
      SectorAPI sector, ProductionPublicSignalPortV1 publicSignalPort) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(publicSignalPort, "publicSignalPort");
    GameEconomySnapshot economy = new StarsectorEconomyObserver().observe(sector);
    logEconomyEvidence(economy);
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
    logEquityPlan(
        companyProjections,
        equityPlan,
        boardLotSize,
        bootstrapValuationPolicy,
        bootstrapFallbackPrice);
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
    String runtimeId = "runtime-" + shortHash(identity.campaignSeed(), identity.playerName());
    StarsectorMarketDayOpenSource initialDaySource =
        new StarsectorMarketDayOpenSource(
            sector, generation, campaignStartConfiguration, publicSignalPort);
    List<String> initialInstrumentIds = new ArrayList<String>(bootstrapMarkets.size());
    for (NpcEquityBootstrapPlanV1.SelectionV1 marketSelection : bootstrapMarkets) {
      initialInstrumentIds.add(marketSelection.instrumentId());
    }
    Collections.sort(initialInstrumentIds);
    StarsectorMarketDayOpenSource.RawDayOpenPlanV1 rawPlan =
        initialDaySource.observeRawInitialDay(day, initialInstrumentIds);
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
    Map<String, Object> request =
        encodeRequest(
            runtimeId,
            generation,
            day,
            selected.instrumentId(),
            campaignStartConfiguration,
            marketConfiguration,
            orderCapacityPolicy,
            bootstrapMarkets,
            rawPlan.dayJson(),
            wallet,
            companyCatalog,
            initialCompanyObservations,
            economy);
    return new FreshBootstrapPlanV1(
        LiveRuntimeJsonWriteV1.write(request),
        initialDaySource,
        campaignStartConfiguration,
        StockRiskPolicyV1.currentRetailDefault().policyId());
  }

  private static Map<String, Object> encodeRequest(
      String runtimeId,
      GenerationId generation,
      long day,
      String primaryInstrumentId,
      CampaignStartConfigurationV1 campaignStartConfiguration,
      MarketRuntimeConfigurationV1 marketConfiguration,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets,
      String rawObservationJson,
      GameWalletObservation wallet,
      CompanyCatalogV1 companyCatalog,
      CompanyObservationBatchV1 companyObservations,
      GameEconomySnapshot economy) {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Integer.valueOf(1));
    request.put("runtimeId", runtimeId);
    request.put("generation", generation.value());
    request.put("dayId", Long.valueOf(day));
    request.put("tick", Integer.valueOf(0));
    request.put("ticksPerDay", Integer.valueOf(campaignStartConfiguration.ticksPerDay()));
    request.put(
        "maxActiveOrders", Long.valueOf(orderCapacityPolicy.maximumActiveOrdersPerAccount()));
    request.put("primaryInstrumentId", primaryInstrumentId);
    request.put("reservationPolicy", encodeReservationPolicy(reservationPolicy()));
    request.put("impactPolicy", encodeImpactPolicy(impactPolicy()));
    request.put("marketConfiguration", encodeMarketConfiguration(marketConfiguration));
    request.put(
        "campaignStartConfiguration",
        StrictJson.parseObject(
            StarsectorCampaignStartSettings.encodeFrozen(campaignStartConfiguration)));
    request.put("markets", encodeMarkets(bootstrapMarkets));
    request.put("firstDayObservation", StrictJson.parseObject(rawObservationJson));
    request.put("accounts", encodeAccounts(wallet));
    Map<String, Object> sideDomains = new LinkedHashMap<String, Object>();
    sideDomains.put(
        "companyDayInitialization",
        encodeCompanyDayInitialization(day, companyCatalog, companyObservations, economy));
    request.put("sideDomains", sideDomains);
    return request;
  }

  private static List<Object> encodeMarkets(
      List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets) {
    List<NpcEquityBootstrapPlanV1.SelectionV1> sorted =
        new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>(bootstrapMarkets);
    Collections.sort(
        sorted,
        new Comparator<NpcEquityBootstrapPlanV1.SelectionV1>() {
          @Override
          public int compare(
              NpcEquityBootstrapPlanV1.SelectionV1 left,
              NpcEquityBootstrapPlanV1.SelectionV1 right) {
            return left.instrumentId().compareTo(right.instrumentId());
          }
        });
    List<Object> markets = new ArrayList<Object>(sorted.size());
    String previous = null;
    for (NpcEquityBootstrapPlanV1.SelectionV1 selection : sorted) {
      if (previous != null && previous.compareTo(selection.instrumentId()) >= 0) {
        throw new IllegalStateException("bootstrap market identities must be strictly sorted");
      }
      previous = selection.instrumentId();
      InstrumentSpec spec = selection.instrument().instrumentSpec();
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("instrumentId", spec.instrumentId());
      item.put("instrumentKind", "STOCK");
      item.put("code", spec.code());
      item.put("lotSizeUnits", Long.valueOf(spec.lotSizeUnits().units()));
      item.put("tickSizeRaw", Long.valueOf(spec.tickSize().raw()));
      item.put("marginPolicyId", spec.marginPolicyId());
      item.put("liquidityPolicyId", spec.liquidityPolicyId());
      item.put("displayNameKey", spec.displayNameKey());
      item.put("status", spec.status().name());
      item.put(
          "terminationPolicyId",
          spec.terminationPolicyId().isPresent() ? spec.terminationPolicyId().get() : null);
      item.put("frozenFallbackReferencePriceRaw", null);
      item.put("volatilityState", "NORMAL");
      item.put("eventTags", Collections.<String>emptyList());
      item.put("instrumentAvailability", "TRADABLE");
      markets.add(item);
    }
    return markets;
  }

  private static Map<String, Object> encodeReservationPolicy(OrderReservationPolicyV1 policy) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("policyId", policy.policyId());
    result.put("priceBufferBps", Long.valueOf(policy.priceBufferBps().minorUnits()));
    result.put("impactBufferBps", Long.valueOf(policy.impactBufferBps().minorUnits()));
    result.put("feeRateBps", Long.valueOf(policy.feeRateBps().minorUnits()));
    result.put("minimumFeeMinorUnits", Long.valueOf(policy.minimumFee().minorUnits()));
    return result;
  }

  private static Map<String, Object> encodeImpactPolicy(FillImpactTransitionPolicyV1 policy) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("pressureRetentionPpm", Long.valueOf(policy.pressureRetentionPpm().ppm()));
    result.put(
        "pressurePerTurnoverBps", Long.valueOf(policy.pressurePerTurnoverBps().minorUnits()));
    result.put("playerPressureCapBps", Long.valueOf(policy.playerPressureCapBps().minorUnits()));
    result.put(
        "regimePressureTargetBps", Long.valueOf(policy.regimePressureTargetBps().minorUnits()));
    result.put("mathAlgorithmVersion", policy.mathAlgorithmVersion());
    return result;
  }

  private static Map<String, Object> encodeMarketConfiguration(
      MarketRuntimeConfigurationV1 configuration) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("multiInstrumentEnabled", Boolean.valueOf(configuration.multiInstrumentEnabled()));
    result.put("maximumInstrumentCount", Integer.valueOf(configuration.maximumInstrumentCount()));
    result.put(
        "synchronizedClockRequired", Boolean.valueOf(configuration.synchronizedClockRequired()));
    result.put(
        "dynamicInstrumentRegistrationEnabled",
        Boolean.valueOf(configuration.dynamicInstrumentRegistrationEnabled()));
    return result;
  }

  private static List<Object> encodeAccounts(GameWalletObservation wallet) {
    Map<String, Object> account = new LinkedHashMap<String, Object>();
    account.put("accountId", PLAYER_ACCOUNT_ID);
    account.put("cashMinorUnits", Long.valueOf(wallet.requireMinorUnits()));
    account.put("positions", Collections.<Object>emptyList());
    List<Object> accounts = new ArrayList<Object>(1);
    accounts.add(account);
    return accounts;
  }

  private static Map<String, Object> encodeCompanyDayInitialization(
      long day,
      CompanyCatalogV1 companyCatalog,
      CompanyObservationBatchV1 observations,
      GameEconomySnapshot economy) {
    CompanyLifecyclePolicyV1 policy = NpcEquityBootstrapPlanner.bootstrapLifecyclePolicy();
    Map<String, Object> initialization = new LinkedHashMap<String, Object>();
    initialization.put(
        "catalogJson", StarsectorCompanyLifecycleAuthorityV1.encodeCatalog(companyCatalog));
    initialization.put("batch", StarsectorCompanyLifecycleAuthorityV1.encodeBatch(observations));
    initialization.put("policy", StarsectorCompanyLifecycleAuthorityV1.encodePolicy(policy));
    initialization.put("gameDay", Long.valueOf(day));
    List<Object> evidenceValues = new ArrayList<Object>();
    if (economy.completeObservation()) {
      for (EconomySectorClassificationV1 classification : economy.classification().results()) {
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
    }
    initialization.put("shutdownEvidence", evidenceValues);
    return initialization;
  }

  private static void putOptionalLong(
      Map<String, Object> target, String field, java.util.OptionalLong value) {
    target.put(field, value.isPresent() ? Long.valueOf(value.getAsLong()) : null);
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

  private static void logEconomyEvidence(GameEconomySnapshot economy) {
    int marketIncomeEvidence = 0;
    int marketUpkeepEvidence = 0;
    int industryIncomeEvidence = 0;
    int industryUpkeepEvidence = 0;
    for (GameMarketObservation market : economy.markets()) {
      if (market.industryIncomeMinorUnits().isPresent()) {
        marketIncomeEvidence++;
      }
      if (market.industryUpkeepMinorUnits().isPresent()) {
        marketUpkeepEvidence++;
      }
      for (GameIndustryObservation industry : market.industries()) {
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
  }

  private static void logEquityPlan(
      EconomyCompanyProjectionBatchV1 projections,
      NpcEquityBootstrapPlanV1 plan,
      long boardLotSize,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      Price fallbackPrice) {
    int fundamentalSelections = 0;
    long minimumReferencePriceRaw = Long.MAX_VALUE;
    long maximumReferencePriceRaw = Long.MIN_VALUE;
    for (NpcEquityBootstrapPlanV1.SelectionV1 selection : plan.selections()) {
      if (selection.fundamentalPriceAvailable()) {
        fundamentalSelections++;
      }
      minimumReferencePriceRaw =
          Math.min(minimumReferencePriceRaw, selection.referencePrice().raw());
      maximumReferencePriceRaw =
          Math.max(maximumReferencePriceRaw, selection.referencePrice().raw());
    }
    LOG.info(
        "[SXB][BOOTSTRAP] rawObserved=true projections="
            + projections.companies().size()
            + " selections="
            + plan.selections().size()
            + " fundamental="
            + fundamentalSelections
            + " fallback="
            + (plan.selections().size() - fundamentalSelections)
            + " referencePriceRaw=["
            + (minimumReferencePriceRaw == Long.MAX_VALUE ? 0L : minimumReferencePriceRaw)
            + ","
            + (maximumReferencePriceRaw == Long.MIN_VALUE ? 0L : maximumReferencePriceRaw)
            + "] boardLot="
            + boardLotSize
            + " valuationPolicy="
            + valuationPort.policy().policyHash()
            + " fallbackPriceRaw="
            + fallbackPrice.raw());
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

  private static String shortHash(String... values) {
    return sha256(values).substring(0, 24);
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

  /** 可提交给 ABI114 的首日请求计划，不持有 handle 或业务状态。 */
  public static final class FreshBootstrapPlanV1 {
    private final String requestJson;
    private final StarsectorMarketDayOpenSource marketDayOpenSource;
    private final CampaignStartConfigurationV1 campaignStartConfiguration;
    private final String riskPolicyId;

    private FreshBootstrapPlanV1(
        String requestJson,
        StarsectorMarketDayOpenSource marketDayOpenSource,
        CampaignStartConfigurationV1 campaignStartConfiguration,
        String riskPolicyId) {
      this.requestJson = Objects.requireNonNull(requestJson, "requestJson");
      this.marketDayOpenSource = Objects.requireNonNull(marketDayOpenSource, "marketDayOpenSource");
      this.campaignStartConfiguration =
          Objects.requireNonNull(campaignStartConfiguration, "campaignStartConfiguration");
      this.riskPolicyId = Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    }

    /** 返回严格 ABI114 JSON。 */
    public String requestJson() {
      return requestJson;
    }

    /** 返回后续原始日开观察来源。 */
    public StarsectorMarketDayOpenSource marketDayOpenSource() {
      return marketDayOpenSource;
    }

    /** 返回当前 Campaign 开局配置供 UI 显示。 */
    public CampaignStartConfigurationV1 campaignStartConfiguration() {
      return campaignStartConfiguration;
    }

    /** 返回 Rust 风险策略身份。 */
    public String riskPolicyId() {
      return riskPolicyId;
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
