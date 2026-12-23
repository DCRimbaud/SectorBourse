/*
 * 职责：在主线程扫描公共 EconomyAPI，生成 ABI24 产品目录观测请求体。
 * 输入输出：活的 SectorAPI 只读投影为生成 ABI031 typed 请求；不保留 MarketAPI、CommoditySpecAPI 等对象引用。
 * 不变量：商品身份使用 sourceModId + commodityId；当前事实排序稳定，上市历史和首见日由 Rust 维护。
 * 失败语义：经济 API 缺失或时钟不可读时拒绝生成请求，不用空集合伪装完整扫描。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.observation.StarsectorStableIdentityV1;
import sxb.protocol.SxbHandleCommodityKeyDtoV1T;
import sxb.protocol.SxbHandleProductCatalogObservationDtoV1T;
import sxb.protocol.SxbHandleProductListingPolicyDtoV1T;
import sxb.protocol.SxbHandleProductVenuePolicyDtoV1T;
import sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T;

/** Starsector EconomyAPI 到 canonical 产品目录观测请求的只读适配器。 */
public final class StarsectorProductCatalogObservationAdapterV1 {
  private static final Logger LOG =
      Global.getLogger(StarsectorProductCatalogObservationAdapterV1.class);
  private static final String POLICY_ID = "commodity-listing-v1";
  private static final int MINIMUM_HISTORY_GAME_DAYS = 30;
  private static final int MINIMUM_ACTIVE_TRADE_DAYS = 20;
  private static final int MINIMUM_PRODUCTION_MARKETS = 1;
  private static final int MINIMUM_DEMAND_MARKETS = 1;
  private static final long MINIMUM_ECONOMIC_SCALE = 1L;
  private static final String VENUE_ID = "sector-bourse";
  private static final String JURISDICTION_ID = "core";
  private static final Set<String> STORY_MARKET_TAGS =
      Collections.unmodifiableSet(
          new java.util.HashSet<String>(
              Arrays.asList(
                  "story", "story_only", "story-only", "mission", "hidden", "temporary", "temp")));

  /**
   * 扫描当前星区并返回严格观测请求体。
   *
   * @param sector 当前 Campaign 星区
   * @return 生成 ABI031 typed 请求
   */
  public SxbOp031ObserveProductCatalogRequestV1T observe(SectorAPI sector) {
    return observe(sector, -1L);
  }

  /**
   * 扫描当前星区，并校验游戏日与研究内核权威 dayId 一致。
   *
   * @param sector 当前 Campaign 星区
   * @param expectedGameDay Rust 权威 dayId；负数表示不校验
   * @return 生成 typed ABI031 请求
   */
  public SxbOp031ObserveProductCatalogRequestV1T observe(SectorAPI sector, long expectedGameDay) {
    Objects.requireNonNull(sector, "sector");
    EconomyAPI economy = sector.getEconomy();
    if (economy == null) {
      throw new IllegalStateException("EconomyAPI is unavailable");
    }
    long asOfGameDay = StarsectorCampaignTime.gameDay(sector.getClock());
    if (expectedGameDay >= 0L && asOfGameDay != expectedGameDay) {
      throw new IllegalStateException(
          "Campaign day and Rust authority day differ: game="
              + asOfGameDay
              + " rust="
              + expectedGameDay);
    }
    TreeMap<String, CommodityAccumulator> byKey = new TreeMap<String, CommodityAccumulator>();
    ScanDiagnostics diagnostics = new ScanDiagnostics();
    boolean completeSpecScan = seedSpecs(economy, asOfGameDay, byKey, diagnostics);
    int eligibleMarketCount = aggregateMarkets(economy, asOfGameDay, byKey, diagnostics);
    if (diagnostics.unstableIdentityCount > 0) {
      LOG.warn(
          "[SXB][PRODUCT] skipped "
              + diagnostics.unstableIdentityCount
              + " commodity observations with unstable source identity during day "
              + asOfGameDay
              + ".");
    }
    requireCompleteScan(
        completeSpecScan
            && eligibleMarketCount > 0
            && !byKey.isEmpty()
            && hasAnyEconomicSample(byKey));

    SxbHandleProductCatalogObservationDtoV1T[] observations =
        new SxbHandleProductCatalogObservationDtoV1T[byKey.size()];
    int observationIndex = 0;
    for (CommodityAccumulator value : byKey.values()) {
      observations[observationIndex++] = value.toTyped(asOfGameDay);
    }
    SxbHandleProductListingPolicyDtoV1T policy = new SxbHandleProductListingPolicyDtoV1T();
    policy.setPolicyId(POLICY_ID);
    policy.setMinimumHistoryGameDays(MINIMUM_HISTORY_GAME_DAYS);
    policy.setMinimumActiveTradeDays(MINIMUM_ACTIVE_TRADE_DAYS);
    policy.setMinimumProductionMarkets(MINIMUM_PRODUCTION_MARKETS);
    policy.setMinimumDemandMarkets(MINIMUM_DEMAND_MARKETS);
    policy.setMinimumEconomicScale(MINIMUM_ECONOMIC_SCALE);
    SxbHandleProductVenuePolicyDtoV1T venue = new SxbHandleProductVenuePolicyDtoV1T();
    venue.setVenueId(VENUE_ID);
    venue.setJurisdictionId(JURISDICTION_ID);
    venue.setProhibitedCommodities(new SxbHandleCommodityKeyDtoV1T[0]);
    SxbOp031ObserveProductCatalogRequestV1T request = new SxbOp031ObserveProductCatalogRequestV1T();
    request.setPolicy(policy);
    request.setVenue(venue);
    request.setObservations(observations);
    // 缺失键由 Rust 基于已提交产品目录与本次完整观测集合派生。
    request.setSourceMissingCommodityKeys(new SxbHandleCommodityKeyDtoV1T[0]);
    request.setHasSourceMissingAsOfGameDay(true);
    request.setSourceMissingAsOfGameDay(asOfGameDay);
    LOG.info(
        "[SXB][PRODUCT] EconomyAPI observation prepared: day="
            + asOfGameDay
            + " commodities="
            + observations.length
            + " missing=derived-by-rust");
    return request;
  }

  private static boolean seedSpecs(
      EconomyAPI economy,
      long asOfGameDay,
      Map<String, CommodityAccumulator> byKey,
      ScanDiagnostics diagnostics) {
    List<String> ids = economy.getAllCommodityIds();
    if (ids == null) {
      return false;
    }
    boolean complete = true;
    for (String id : ids) {
      CommoditySpecAPI spec = id == null ? null : economy.getCommoditySpec(id);
      if (addSpec(asOfGameDay, spec, byKey, diagnostics) == null) {
        complete = false;
      }
    }
    return complete;
  }

  private static int aggregateMarkets(
      EconomyAPI economy,
      long asOfGameDay,
      Map<String, CommodityAccumulator> byKey,
      ScanDiagnostics diagnostics) {
    List<MarketAPI> markets = economy.getMarketsCopy();
    if (markets == null) {
      return -1;
    }
    boolean complete = true;
    int eligibleMarketCount = 0;
    for (MarketAPI market : markets) {
      if (market == null || market.isHidden() || !market.isInEconomy()) {
        continue;
      }
      boolean storyOrTemporary = isStoryOrTemporaryMarket(market);
      if (!storyOrTemporary) {
        eligibleMarketCount++;
      }
      List<CommodityOnMarketAPI> commodities = market.getCommoditiesCopy();
      if (commodities == null) {
        complete = false;
        continue;
      }
      for (CommodityOnMarketAPI commodity : commodities) {
        if (commodity == null) {
          continue;
        }
        CommoditySpecAPI spec = commodity.getCommodity();
        CommodityAccumulator aggregate = addSpec(asOfGameDay, spec, byKey, diagnostics);
        if (aggregate == null) {
          complete = false;
          continue;
        }
        if (storyOrTemporary) {
          aggregate.observeStoryMarket();
          continue;
        }
        try {
          aggregate.observeMarket(commodity);
        } catch (RuntimeException | LinkageError failure) {
          complete = false;
          LOG.warn(
              "[SXB][PRODUCT] skipped an unreadable commodity on market " + market.getId(),
              failure);
        }
      }
    }
    return complete ? eligibleMarketCount : -1;
  }

  static boolean isStoryOrTemporaryMarket(MarketAPI market) {
    return isStoryOrTemporaryMarket(market.isInvalidMissionTarget(), market.getTags());
  }

  static boolean isStoryOrTemporaryMarket(
      boolean invalidMissionTarget, java.util.Collection<String> tags) {
    if (invalidMissionTarget) {
      return true;
    }
    if (tags == null) {
      return false;
    }
    for (String tag : tags) {
      if (tag != null && STORY_MARKET_TAGS.contains(tag.trim().toLowerCase(Locale.ROOT))) {
        return true;
      }
    }
    return false;
  }

  static void requireCompleteScan(boolean complete) {
    if (!complete) {
      throw new IllegalStateException(
          "EconomyAPI product scan is partial; catalog mutation was skipped");
    }
  }

  private static boolean hasAnyEconomicSample(Map<String, CommodityAccumulator> byKey) {
    for (CommodityAccumulator value : byKey.values()) {
      if (value.hasEconomicSample) {
        return true;
      }
    }
    return false;
  }

  private static CommodityAccumulator addSpec(
      long asOfGameDay,
      CommoditySpecAPI spec,
      Map<String, CommodityAccumulator> byKey,
      ScanDiagnostics diagnostics) {
    if (spec == null) {
      return null;
    }
    String commodityId = StarsectorStableIdentityV1.commodityId(spec.getId());
    ModSpecAPI sourceMod = spec.getSourceMod();
    String sourceModId =
        sourceMod == null
            ? StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID
            : StarsectorStableIdentityV1.sourceModId(sourceMod.getId());
    if (commodityId == null || sourceModId == null) {
      diagnostics.unstableIdentityCount++;
      return null;
    }
    String key = sourceModId + '\u0000' + commodityId;
    CommodityAccumulator aggregate = byKey.get(key);
    if (aggregate == null) {
      aggregate =
          new CommodityAccumulator(
              sourceModId,
              commodityId,
              spec.isNonEcon(),
              spec.isMeta(),
              spec.isPersonnel(),
              hasStoryTag(spec.getTags()));
      byKey.put(key, aggregate);
    }
    aggregate.asOfGameDay = Math.max(aggregate.asOfGameDay, asOfGameDay);
    return aggregate;
  }

  private static boolean hasStoryTag(Set<String> tags) {
    if (tags == null) {
      return false;
    }
    for (String tag : tags) {
      if (tag != null && STORY_MARKET_TAGS.contains(tag.trim().toLowerCase(Locale.ROOT))) {
        return true;
      }
    }
    return false;
  }

  private static final class ScanDiagnostics {
    private int unstableIdentityCount;
  }

  private static final class CommodityAccumulator {
    private final String sourceModId;
    private final String commodityId;
    private final boolean nonEconomic;
    private final boolean meta;
    private final boolean personnel;
    private final boolean storyOnlySpec;
    private boolean observedInNormalMarket;
    private boolean observedInStoryMarket;
    private long asOfGameDay = -1L;
    private int productionMarketCount;
    private int demandMarketCount;
    private long economicScale;
    private boolean hasEconomicSample;
    private boolean positiveReferencePrice;

    private CommodityAccumulator(
        String sourceModId,
        String commodityId,
        boolean nonEconomic,
        boolean meta,
        boolean personnel,
        boolean storyOnlySpec) {
      this.sourceModId = sourceModId;
      this.commodityId = commodityId;
      this.nonEconomic = nonEconomic;
      this.meta = meta;
      this.personnel = personnel;
      this.storyOnlySpec = storyOnlySpec;
    }

    private void observeMarket(CommodityOnMarketAPI commodity) {
      observedInNormalMarket = true;
      if (commodity.getMaxSupply() > 0) {
        productionMarketCount = increment(productionMarketCount);
        hasEconomicSample = true;
      }
      if (commodity.getMaxDemand() > 0) {
        demandMarketCount = increment(demandMarketCount);
        hasEconomicSample = true;
      }
      long scale =
          Math.max(0L, commodity.getExportIncome()) + Math.max(0L, commodity.getDemandValue());
      economicScale = saturatedAdd(economicScale, scale);
      hasEconomicSample |= scale > 0L;
      positiveReferencePrice |=
          commodity.getMarket().getSupplyPrice(commodity.getId(), 1.0d, true) > 0f
              || commodity.getMarket().getDemandPrice(commodity.getId(), 1.0d, true) > 0f;
    }

    private void observeStoryMarket() {
      observedInStoryMarket = true;
    }

    private SxbHandleProductCatalogObservationDtoV1T toTyped(long defaultAsOfDay) {
      SxbHandleCommodityKeyDtoV1T key = new SxbHandleCommodityKeyDtoV1T();
      key.setSourceModId(sourceModId);
      key.setCommodityId(commodityId);
      SxbHandleProductCatalogObservationDtoV1T value =
          new SxbHandleProductCatalogObservationDtoV1T();
      value.setKey(key);
      value.setAsOfGameDay(asOfGameDay < 0L ? defaultAsOfDay : asOfGameDay);
      value.setProductionMarketCount(productionMarketCount);
      value.setDemandMarketCount(demandMarketCount);
      value.setEconomicScale(economicScale);
      value.setHasEconomicSample(hasEconomicSample);
      value.setPositiveReferencePrice(positiveReferencePrice);
      value.setStableIdentity(true);
      value.setNonEconomic(nonEconomic);
      value.setMeta(meta);
      value.setPersonnel(personnel);
      value.setStoryOnlyMarket(storyOnlySpec || (observedInStoryMarket && !observedInNormalMarket));
      return value;
    }

    private String identity() {
      return sourceModId + '\u0000' + commodityId;
    }

    private static int increment(int value) {
      return value == Integer.MAX_VALUE ? value : value + 1;
    }

    private static long saturatedAdd(long left, long right) {
      try {
        return Math.addExact(left, right);
      } catch (ArithmeticException exception) {
        return Long.MAX_VALUE;
      }
    }
  }
}
