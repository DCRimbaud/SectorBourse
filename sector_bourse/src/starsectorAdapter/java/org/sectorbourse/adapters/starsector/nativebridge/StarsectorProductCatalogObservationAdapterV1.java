/*
 * 职责：在主线程扫描公共 EconomyAPI，生成 ABI24 产品目录观测请求体。
 * 输入输出：活的 SectorAPI 只读投影为严格 JSON；不保留 MarketAPI、CommoditySpecAPI 等对象引用。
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.observation.StarsectorStableIdentityV1;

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
   * @return 可直接交给 {@link LiveRuntimeClientV1#observeProductCatalog(String, long)} 的 JSON
   */
  public String observe(SectorAPI sector) {
    return observe(sector, null, -1L);
  }

  /**
   * 扫描当前星区，并与已持久化目录比较生成来源消失键。
   *
   * @param sector 当前 Campaign 星区
   * @param previousCatalogJson 已安装 canonical 产品目录，或 {@code null}
   * @return 严格产品目录观测请求体
   */
  public String observe(SectorAPI sector, String previousCatalogJson) {
    return observe(sector, previousCatalogJson, -1L);
  }

  /**
   * 扫描当前星区，并校验游戏日与研究内核权威 dayId 一致。
   *
   * @param sector 当前 Campaign 星区
   * @param previousCatalogJson 已安装 canonical 产品目录，或 {@code null}
   * @param expectedGameDay Rust 权威 dayId；负数表示不校验
   * @return 严格产品目录观测请求体
   */
  public String observe(SectorAPI sector, String previousCatalogJson, long expectedGameDay) {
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
    Map<String, Object> previousCatalog = parsePreviousCatalog(previousCatalogJson);
    Map<String, CommodityAccumulator> byKey = new TreeMap<String, CommodityAccumulator>();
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

    List<Map<String, Object>> observations = new ArrayList<Map<String, Object>>();
    Set<String> currentKeys = new java.util.HashSet<String>();
    for (CommodityAccumulator value : byKey.values()) {
      observations.add(value.toJson(asOfGameDay));
      currentKeys.add(value.identity());
    }
    List<Map<String, Object>> missing = missingKeys(previousCatalog, currentKeys);
    Map<String, Object> policy = policy(previousCatalog);
    Map<String, Object> venue = venue(previousCatalog);
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("policy", policy);
    body.put("venue", venue);
    body.put("observations", observations);
    body.put("sourceMissingCommodityKeys", missing);
    body.put("sourceMissingAsOfGameDay", missing.isEmpty() ? null : Long.valueOf(asOfGameDay));
    LOG.info(
        "[SXB][PRODUCT] EconomyAPI observation prepared: day="
            + asOfGameDay
            + " commodities="
            + observations.size()
            + " missing="
            + missing.size());
    return LiveRuntimeClientV1.JsonWrite.write(body);
  }

  static List<Map<String, Object>> missingKeys(
      String previousCatalogJson, Set<String> currentKeys) {
    return missingKeys(parsePreviousCatalog(previousCatalogJson), currentKeys);
  }

  private static Map<String, Object> parsePreviousCatalog(String previousCatalogJson) {
    return previousCatalogJson == null || previousCatalogJson.isEmpty()
        ? null
        : StrictJson.parseObject(previousCatalogJson);
  }

  private static List<Map<String, Object>> missingKeys(
      Map<String, Object> catalog, Set<String> currentKeys) {
    if (catalog == null) {
      return Collections.emptyList();
    }
    Object values = catalog.get("commodities");
    if (!(values instanceof List)) {
      throw new IllegalArgumentException("previous product catalog commodities are missing");
    }
    List<Map<String, Object>> missing = new ArrayList<Map<String, Object>>();
    for (Object value : (List<?>) values) {
      if (!(value instanceof Map)) {
        throw new IllegalArgumentException("previous product commodity is not an object");
      }
      Map<?, ?> commodity = (Map<?, ?>) value;
      Object keyValue = commodity.get("key");
      if (!(keyValue instanceof Map)) {
        throw new IllegalArgumentException("previous product commodity key is missing");
      }
      Map<?, ?> key = (Map<?, ?>) keyValue;
      Object sourceValue = key.get("sourceModId");
      Object commodityValue = key.get("commodityId");
      if (!(sourceValue instanceof String) || !(commodityValue instanceof String)) {
        throw new IllegalArgumentException("previous product commodity identity is invalid");
      }
      String source = (String) sourceValue;
      String commodityId = (String) commodityValue;
      String identity = source + '\u0000' + commodityId;
      if (currentKeys.contains(identity)) {
        continue;
      }
      Map<String, Object> missingKey = new LinkedHashMap<String, Object>();
      missingKey.put("sourceModId", source);
      missingKey.put("commodityId", commodityId);
      missing.add(missingKey);
    }
    missing.sort(
        Comparator.comparing((Map<String, Object> key) -> (String) key.get("sourceModId"))
            .thenComparing(key -> (String) key.get("commodityId")));
    return missing;
  }

  static Map<String, Object> policy(Map<String, Object> catalog) {
    if (catalog == null) {
      Map<String, Object> policy = new LinkedHashMap<String, Object>();
      policy.put("policyId", POLICY_ID);
      policy.put("minimumHistoryGameDays", Integer.valueOf(MINIMUM_HISTORY_GAME_DAYS));
      policy.put("minimumActiveTradeDays", Integer.valueOf(MINIMUM_ACTIVE_TRADE_DAYS));
      policy.put("minimumProductionMarkets", Integer.valueOf(MINIMUM_PRODUCTION_MARKETS));
      policy.put("minimumDemandMarkets", Integer.valueOf(MINIMUM_DEMAND_MARKETS));
      policy.put("minimumEconomicScale", Long.valueOf(MINIMUM_ECONOMIC_SCALE));
      return policy;
    }
    Object value = catalog.get("policy");
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException("previous product catalog policy is missing");
    }
    Map<?, ?> source = (Map<?, ?>) value;
    Map<String, Object> policy = new LinkedHashMap<String, Object>();
    policy.put("policyId", source.get("policyId"));
    policy.put("minimumHistoryGameDays", source.get("minimumHistoryGameDays"));
    policy.put("minimumActiveTradeDays", source.get("minimumActiveTradeDays"));
    policy.put("minimumProductionMarkets", source.get("minimumProductionMarkets"));
    policy.put("minimumDemandMarkets", source.get("minimumDemandMarkets"));
    policy.put("minimumEconomicScale", source.get("minimumEconomicScale"));
    return policy;
  }

  static Map<String, Object> venue(Map<String, Object> catalog) {
    if (catalog == null) {
      Map<String, Object> venue = new LinkedHashMap<String, Object>();
      venue.put("venueId", VENUE_ID);
      venue.put("jurisdictionId", JURISDICTION_ID);
      venue.put("prohibitedCommodities", Collections.emptyList());
      return venue;
    }
    Object value = catalog.get("venue");
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException("previous product catalog venue is missing");
    }
    Map<?, ?> source = (Map<?, ?>) value;
    Map<String, Object> venue = new LinkedHashMap<String, Object>();
    venue.put("venueId", source.get("venueId"));
    venue.put("jurisdictionId", source.get("jurisdictionId"));
    venue.put("prohibitedCommodities", source.get("prohibitedCommodities"));
    return venue;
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

    private Map<String, Object> toJson(long defaultAsOfDay) {
      Map<String, Object> key = new LinkedHashMap<String, Object>();
      key.put("sourceModId", sourceModId);
      key.put("commodityId", commodityId);
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("key", key);
      value.put("asOfGameDay", Long.valueOf(asOfGameDay < 0L ? defaultAsOfDay : asOfGameDay));
      value.put("productionMarketCount", Integer.valueOf(productionMarketCount));
      value.put("demandMarketCount", Integer.valueOf(demandMarketCount));
      value.put("economicScale", Long.valueOf(economicScale));
      value.put("hasEconomicSample", Boolean.valueOf(hasEconomicSample));
      value.put("positiveReferencePrice", Boolean.valueOf(positiveReferencePrice));
      value.put("stableIdentity", Boolean.TRUE);
      value.put("nonEconomic", Boolean.valueOf(nonEconomic));
      value.put("meta", Boolean.valueOf(meta));
      value.put("personnel", Boolean.valueOf(personnel));
      value.put(
          "storyOnlyMarket",
          Boolean.valueOf(storyOnlySpec || (observedInStoryMarket && !observedInNormalMarket)));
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
