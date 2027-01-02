/*
 * 职责：从活动 Starsector 经济、钱包和首日原始观察编码 ABI114 host bootstrap 请求计划。
 * 边界：bootstrap 选择、fallback、证据哈希与市场范围来自 Rust ABI126，分类与公司日初始化装配来自 Rust ABI138，本类只做宿主观察和协议编码。
 * 生命周期：只在游戏主线程读取平台对象；本类不创建 native handle，也不保存第二份业务状态。
 * 失败语义：无有效钱包/市场、重复工具、编码闭合失败一律 fail closed，不返回半份请求。
 * 已知风险：开局配置仍由宿主读取设置后编码，Rust 负责校验、冻结并绑定 committed 快照；设置观察源尚未迁入 Rust。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.persistence;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.GameRuntimeIdentity;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorNpcEquityBootstrapClientV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorPlayerWalletObserver;
import org.sectorbourse.adapters.starsector.observation.StarsectorPublicMarketSignalAdapter;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.StarsectorCompanyCatalogNamingV1;
import org.sectorbourse.adapters.starsector.wallet.StarsectorWalletCreditLimitSettings;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.contracts.wallet.GameWalletObservation;
import sxb.protocol.SxbHostRuntimeBootstrapAccountSeedDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapImpactPolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapMarketConfigurationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapMarketMetadataDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapPositionSeedDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapReservationPolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapSideDomainsDtoV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T;

/** 使用活动 Starsector observation 准备唯一 ABI114 原始首日 bootstrap 请求。 */
public final class StarsectorFreshSessionBootstrap {
  /** runtime、交易账户与后续 wallet saga 共用的稳定账户身份。 */
  public static final String PLAYER_ACCOUNT_ID = "player";

  private static final Logger LOG = Global.getLogger(StarsectorFreshSessionBootstrap.class);

  private StarsectorFreshSessionBootstrap() {}

  /** 使用默认公开信号适配器准备首日请求。 */
  public static FreshBootstrapPlanV1 prepare(SectorAPI sector) {
    return prepare(sector, new StarsectorPublicMarketSignalAdapter());
  }

  /**
   * 准备首个 ABI114 host bootstrap 请求；调用方负责在同一 owner 线程把它提交给 Rust。
   *
   * @param sector 活动 campaign sector
   * @param publicSignalAdapter 当前 Campaign listener journal 公开信号适配器
   * @return 严格请求 JSON、首日原始日开源和 frozen 开局配置
   */
  public static FreshBootstrapPlanV1 prepare(
      SectorAPI sector, StarsectorPublicMarketSignalAdapter publicSignalAdapter) {
    return prepare(sector, publicSignalAdapter, null);
  }

  /** 准备首个 ABI114 host bootstrap 请求，并把当前战役诊断状态绑定到后续日开来源。 */
  public static FreshBootstrapPlanV1 prepare(
      SectorAPI sector,
      StarsectorPublicMarketSignalAdapter publicSignalAdapter,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(publicSignalAdapter, "publicSignalAdapter");
    StarsectorEconomyObserver economyObserver = new StarsectorEconomyObserver();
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
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T bootstrapValuationPolicy =
        StarsectorCampaignStartSettings.resolveValuationPolicy(campaignStartConfiguration);
    EconomyCompanyProjectionPolicyV1 companyPolicy =
        campaignStartConfiguration.companyProjectionPolicy();
    long bootstrapSharesOutstanding = campaignStartConfiguration.bootstrapSharesOutstandingUnits();
    Price bootstrapFallbackPrice = campaignStartConfiguration.bootstrapFallbackPrice();
    GameEconomySnapshot economy = economyObserver.observe(sector);
    logEconomyEvidence(economy);
    // 新档目录生成同样只接受 canonical CSV 条目；玩家显示名覆盖由 UI 缓存按当前设置投影。
    CompanyCatalogV1 staticCatalog = CompanyCatalogSettings.loadCanonical();
    CompanyCatalogV1 companyCatalog;
    try {
      companyCatalog =
          CompanyCatalogSettings.installRuntimeCatalog(
              StarsectorCompanyCatalogNamingV1.generate(
                  sector, economy, CompanyCatalogV1.empty(), staticCatalog));
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "[SXB][BOOTSTRAP] Runtime company catalog generation failed; using static catalog.",
          failure);
      companyCatalog = CompanyCatalogSettings.installRuntimeCatalog(staticCatalog);
    }
    StarsectorNpcEquityBootstrapClientV1 bootstrapClient =
        StarsectorNpcEquityBootstrapClientV1.INSTANCE;
    StarsectorNpcEquityBootstrapClientV1.PlanResultV1 bootstrapPlan =
        bootstrapClient.plan(
            economy.classification(),
            companyPolicy,
            companyCatalog,
            day,
            bootstrapValuationPolicy,
            bootstrapFallbackPrice,
            campaignStartConfiguration,
            Collections.<String, Long>emptyMap(),
            economy.mobileMarketIds());
    NpcEquityBootstrapPlanV1 equityPlan = bootstrapPlan.plan();
    List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets = bootstrapPlan.bootstrapMarkets();
    logEquityPlan(equityPlan, boardLotSize, bootstrapValuationPolicy, bootstrapFallbackPrice);
    StarsectorNpcEquityBootstrapClientV1.FallbackResultV1 fallback = null;
    if (!equityPlan.hasSelection()) {
      fallback =
          bootstrapClient.fallback(
              economy,
              companyCatalog,
              day,
              bootstrapFallbackPrice,
              bootstrapSharesOutstanding,
              boardLotSize);
      equityPlan = fallback.plan();
      bootstrapMarkets = fallback.bootstrapMarkets();
      LOG.warn(
          "[SXB][BOOTSTRAP] No classified NPC company is eligible; using non-fundamental "
              + "fallback equity for market "
              + fallback.source().marketId()
              + ".");
    }
    SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T companyDayInitialization =
        economyObserver.assembleCompanyDayInitialization(
            economy, companyPolicy, companyCatalog, day, Optional.ofNullable(fallback));
    NpcEquityBootstrapPlanV1.SelectionV1 selected = equityPlan.primary();
    MarketRuntimeConfigurationV1 marketConfiguration =
        campaignStartConfiguration.marketRuntimeConfiguration(selected.instrumentId());
    OrderCapacityPolicyV1 orderCapacityPolicy = StarsectorOrderSettings.loadCapacityPolicy();
    GenerationId generation = GenerationId.of(1L);
    GameRuntimeIdentity identity = economy.identity();
    String runtimeId = "runtime-" + shortHash(identity.campaignSeed(), identity.playerName());
    StarsectorMarketDayOpenSource initialDaySource =
        new StarsectorMarketDayOpenSource(
            sector, generation, campaignStartConfiguration, publicSignalAdapter, diagnostics);
    StarsectorMarketDayOpenSource.RawDayOpenPlanV1 rawPlan =
        initialDaySource.observeRawInitialDay(day, bootstrapMarkets);
    SxbOp114BootstrapHostRuntimeRequestV1T request =
        encodeRequest(
            runtimeId,
            generation,
            day,
            selected.instrumentId(),
            campaignStartConfiguration,
            marketConfiguration,
            orderCapacityPolicy,
            bootstrapMarkets,
            rawPlan.initialObservation(),
            wallet,
            companyDayInitialization);
    return new FreshBootstrapPlanV1(
        request,
        initialDaySource,
        campaignStartConfiguration,
        StockRiskPolicyV1.currentRetailDefault().policyId());
  }

  private static SxbOp114BootstrapHostRuntimeRequestV1T encodeRequest(
      String runtimeId,
      GenerationId generation,
      long day,
      String primaryInstrumentId,
      CampaignStartConfigurationV1 campaignStartConfiguration,
      MarketRuntimeConfigurationV1 marketConfiguration,
      OrderCapacityPolicyV1 orderCapacityPolicy,
      List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets,
      sxb.protocol.SxbHostRuntimeBootstrapFirstDayObservationDtoV1T firstDayObservation,
      GameWalletObservation wallet,
      SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T companyDayInitialization) {
    SxbOp114BootstrapHostRuntimeRequestV1T request = new SxbOp114BootstrapHostRuntimeRequestV1T();
    request.setSchemaVersion(1L);
    request.setRuntimeId(runtimeId);
    request.setGeneration(generation.value());
    request.setDayId(day);
    request.setTick(0L);
    request.setTicksPerDay(campaignStartConfiguration.ticksPerDay());
    request.setMaxActiveOrders(orderCapacityPolicy.maximumActiveOrdersPerAccount());
    request.setPrimaryInstrumentId(primaryInstrumentId);
    request.setReservationPolicy(encodeReservationPolicy(reservationPolicy()));
    request.setImpactPolicy(encodeImpactPolicy());
    request.setMarketConfiguration(encodeMarketConfiguration(marketConfiguration));
    request.setMarkets(encodeMarkets(bootstrapMarkets));
    request.setFirstDayObservation(
        Objects.requireNonNull(firstDayObservation, "firstDayObservation"));
    request.setAccounts(encodeAccounts(wallet));
    SxbHostRuntimeBootstrapSideDomainsDtoV1T sideDomains =
        new SxbHostRuntimeBootstrapSideDomainsDtoV1T();
    sideDomains.setCompanyDayInitialization(
        Objects.requireNonNull(companyDayInitialization, "companyDayInitialization"));
    request.setSideDomains(sideDomains);
    request.setCampaignStartConfigurationSnapshot(
        toUnsignedInts(campaignStartConfiguration.canonicalSnapshot()));
    return request;
  }

  private static SxbHostRuntimeBootstrapMarketMetadataDtoV1T[] encodeMarkets(
      List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets) {
    SxbHostRuntimeBootstrapMarketMetadataDtoV1T[] markets =
        new SxbHostRuntimeBootstrapMarketMetadataDtoV1T[bootstrapMarkets.size()];
    for (int index = 0; index < markets.length; index++) {
      NpcEquityBootstrapPlanV1.SelectionV1 selection = bootstrapMarkets.get(index);
      InstrumentSpec spec = selection.instrument().instrumentSpec();
      SxbHostRuntimeBootstrapMarketMetadataDtoV1T item =
          new SxbHostRuntimeBootstrapMarketMetadataDtoV1T();
      item.setInstrumentId(spec.instrumentId());
      item.setInstrumentKind("STOCK");
      item.setCode(spec.code());
      item.setLotSizeUnits(spec.lotSizeUnits().units());
      item.setTickSizeRaw(spec.tickSize().raw());
      item.setMarginPolicyId(spec.marginPolicyId());
      item.setLiquidityPolicyId(spec.liquidityPolicyId());
      item.setDisplayNameKey(spec.displayNameKey());
      item.setStatus(spec.status().name());
      item.setHasTerminationPolicyId(true);
      item.setTerminationPolicyIdIsNull(!spec.terminationPolicyId().isPresent());
      if (spec.terminationPolicyId().isPresent()) {
        item.setTerminationPolicyId(spec.terminationPolicyId().get());
      }
      item.setHasFrozenFallbackReferencePriceRaw(true);
      item.setFrozenFallbackReferencePriceRawIsNull(true);
      item.setVolatilityState("NORMAL");
      item.setEventTags(new String[0]);
      item.setInstrumentAvailability("TRADABLE");
      markets[index] = item;
    }
    return markets;
  }

  private static SxbHostRuntimeBootstrapReservationPolicyDtoV1T encodeReservationPolicy(
      OrderReservationPolicyV1 policy) {
    SxbHostRuntimeBootstrapReservationPolicyDtoV1T result =
        new SxbHostRuntimeBootstrapReservationPolicyDtoV1T();
    result.setPolicyId(policy.policyId());
    result.setPriceBufferBps(policy.priceBufferBps().minorUnits());
    result.setImpactBufferBps(policy.impactBufferBps().minorUnits());
    result.setFeeRateBps(policy.feeRateBps().minorUnits());
    result.setMinimumFeeMinorUnits(policy.minimumFee().minorUnits());
    return result;
  }

  private static SxbHostRuntimeBootstrapImpactPolicyDtoV1T encodeImpactPolicy() {
    SxbHostRuntimeBootstrapImpactPolicyDtoV1T result =
        new SxbHostRuntimeBootstrapImpactPolicyDtoV1T();
    result.setPressureRetentionPpm(1_000_000L);
    result.setPressurePerTurnoverBps(8_000_000L);
    result.setPlayerPressureCapBps(8_000_000L);
    result.setRegimePressureTargetBps(0L);
    result.setMathAlgorithmVersion("market-math-liquidity-v2");
    return result;
  }

  private static SxbHostRuntimeBootstrapMarketConfigurationDtoV1T encodeMarketConfiguration(
      MarketRuntimeConfigurationV1 configuration) {
    SxbHostRuntimeBootstrapMarketConfigurationDtoV1T result =
        new SxbHostRuntimeBootstrapMarketConfigurationDtoV1T();
    result.setMultiInstrumentEnabled(configuration.multiInstrumentEnabled());
    result.setMaximumInstrumentCount(configuration.maximumInstrumentCount());
    result.setSynchronizedClockRequired(configuration.synchronizedClockRequired());
    result.setDynamicInstrumentRegistrationEnabled(
        configuration.dynamicInstrumentRegistrationEnabled());
    return result;
  }

  private static SxbHostRuntimeBootstrapAccountSeedDtoV1T[] encodeAccounts(
      GameWalletObservation wallet) {
    SxbHostRuntimeBootstrapAccountSeedDtoV1T account =
        new SxbHostRuntimeBootstrapAccountSeedDtoV1T();
    account.setAccountId(PLAYER_ACCOUNT_ID);
    account.setCashMinorUnits(wallet.requireMinorUnits());
    account.setPositions(new SxbHostRuntimeBootstrapPositionSeedDtoV1T[0]);
    return new SxbHostRuntimeBootstrapAccountSeedDtoV1T[] {account};
  }

  private static int[] toUnsignedInts(byte[] source) {
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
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
      NpcEquityBootstrapPlanV1 plan,
      long boardLotSize,
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy,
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
        "[SXB][BOOTSTRAP] rawObserved=true selections="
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
            + valuationPolicy.getPolicyHash()
            + " fallbackPriceRaw="
            + fallbackPrice.raw());
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return StarsectorOrderSettings.load();
  }

  private static String shortHash(String... values) {
    return sha256(values).substring(0, 24);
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
    private final SxbOp114BootstrapHostRuntimeRequestV1T request;
    private final StarsectorMarketDayOpenSource marketDayOpenSource;
    private final CampaignStartConfigurationV1 campaignStartConfiguration;
    private final String riskPolicyId;

    private FreshBootstrapPlanV1(
        SxbOp114BootstrapHostRuntimeRequestV1T request,
        StarsectorMarketDayOpenSource marketDayOpenSource,
        CampaignStartConfigurationV1 campaignStartConfiguration,
        String riskPolicyId) {
      this.request = Objects.requireNonNull(request, "request");
      this.marketDayOpenSource = Objects.requireNonNull(marketDayOpenSource, "marketDayOpenSource");
      this.campaignStartConfiguration =
          Objects.requireNonNull(campaignStartConfiguration, "campaignStartConfiguration");
      this.riskPolicyId = Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    }

    /** 返回生成 typed ABI114 bootstrap 请求。 */
    public SxbOp114BootstrapHostRuntimeRequestV1T request() {
      return request;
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
}
