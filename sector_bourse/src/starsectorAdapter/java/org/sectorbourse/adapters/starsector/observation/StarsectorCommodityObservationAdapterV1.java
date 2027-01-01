/*
 * 职责：把一个 CommodityOnMarketAPI 及其 CommodityMarketDataAPI 投影冻结为不可变商品观察。
 * 输入输出：输入为公开市场/商品对象，输出包含价格、供需、价差证据和跨市场价值份额的 DTO。
 * 边界：只读公开 getter；不修改市场，不持有游戏对象，不把缺失值转换为成功的零值。
 * 失败语义：商品主字段不可读时由调用方跳过；跨市场价格字段单独失败时保持 OptionalLong.empty。
 * 线程/生命周期：调用方必须在 Campaign 主线程执行；返回对象可安全跨线程只读传递。
 * 最近修改：2026-12-31。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.econ.CommodityMarketDataAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/** 商品公开字段到交易契约观察值的唯一适配器。 */
public final class StarsectorCommodityObservationAdapterV1 {
  private final GameObservationSourceProjectionV1 sourceProjection;

  /** 使用默认 ABI138 批量来源投影创建适配器。 */
  public StarsectorCommodityObservationAdapterV1() {
    this(new GameObservationSourceProjectionV1());
  }

  StarsectorCommodityObservationAdapterV1(GameObservationSourceProjectionV1 sourceProjection) {
    this.sourceProjection = Objects.requireNonNull(sourceProjection, "sourceProjection");
  }

  /**
   * 读取一个市场商品。
   *
   * @param market 商品所属市场
   * @param commodity 当前商品
   * @return 不可变商品观察
   */
  public GameCommodityObservation observe(MarketAPI market, CommodityOnMarketAPI commodity) {
    GameCommodityObservation captured = capture(market, commodity, true);
    List<String> hashes = sourceProjection.projectCommodities(Collections.singletonList(captured));
    if (hashes.size() != 1) {
      throw new IllegalStateException("commodity source projection count differs");
    }
    return captured.withProjectedSourceHash(hashes.get(0));
  }

  /**
   * 读取未投影商品观察，供经济快照与其他来源一次批量投影。
   *
   * <p>{@code includeCrossMarketFields} 只控制跨市场统计与库存投影；供给合法性、违禁状态与需求合法性是分类和公司
   * 资格判断的最小事实，必须在轻量日开路径中始终保留。这里曾把三项合法性与跨市场统计一起省略，导致新档首日靠完整 采集能建公司，第二天起却被分类成“无商品锚”并把全部行情通道冻结。
   */
  GameCommodityObservation capture(
      MarketAPI market, CommodityOnMarketAPI commodity, boolean includeCrossMarketFields) {
    String rawCommodityId = safe(commodity.getId(), "unknown");
    String commodityId = stableIdentity(rawCommodityId, "unknown", false);
    CommoditySpecAPI spec = commodity.getCommodity();
    String commodityName = spec == null ? commodityId : safe(spec.getName(), commodityId);
    ModSpecAPI sourceMod = spec == null ? null : spec.getSourceMod();
    String sourceModId =
        sourceMod == null
            ? StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID
            : stableIdentity(sourceMod.getId(), "unknown", true);
    String demandClass =
        spec == null || spec.getDemandClass() == null ? "" : spec.getDemandClass().trim();
    List<String> tags =
        spec == null || spec.getTags() == null
            ? Collections.<String>emptyList()
            : new ArrayList<String>(spec.getTags());
    long stockpileUnits = 0L;
    // 合法性由当前市场的商品对象直接给出，不依赖昂贵的跨市场统计，也不能在轻量日开路径里被默认成 false。
    boolean illegal = commodity.isIllegal();
    boolean supplyLegal = commodity.isSupplyLegal();
    boolean demandLegal = commodity.isDemandLegal();
    OptionalLong exportMarketSharePpm = OptionalLong.empty();
    OptionalLong marketValueSharePpm = OptionalLong.empty();
    OptionalLong maxExportGlobal = OptionalLong.empty();
    OptionalLong maxExportForFaction = OptionalLong.empty();
    OptionalLong marketValueRaw = OptionalLong.empty();
    OptionalLong marketValueOutsideFactionRaw = OptionalLong.empty();
    if (includeCrossMarketFields) {
      CommodityMarketDataAPI marketData = safeCommodityMarketData(commodity);
      stockpileUnits = roundedLong(commodity.getStockpile());
      exportMarketSharePpm = optionalPercentPpm(marketData, market, true);
      marketValueSharePpm = optionalPercentPpm(marketData, market, false);
      maxExportGlobal = optionalMaxExport(marketData, market.getFactionId(), true);
      maxExportForFaction = optionalMaxExport(marketData, market.getFactionId(), false);
      marketValueRaw = optionalMarketValue(marketData, market.getFactionId(), true);
      marketValueOutsideFactionRaw = optionalMarketValue(marketData, market.getFactionId(), false);
    }
    return new GameCommodityObservation(
        commodityId,
        commodityName,
        sourceModId,
        tags,
        demandClass,
        commodity.getAvailable(),
        commodity.getMaxSupply(),
        commodity.getMaxDemand(),
        stockpileUnits,
        fixed4(spec == null ? 0.0f : spec.getBasePrice()),
        fixed4(market.getSupplyPrice(rawCommodityId, 1.0d, true)),
        fixed4(market.getDemandPrice(rawCommodityId, 1.0d, true)),
        commodity.getExportIncome(),
        commodity.getDemandValue(),
        commodity.getDeficitQuantity(),
        commodity.getExcessQuantity(),
        illegal,
        supplyLegal,
        demandLegal,
        exportMarketSharePpm,
        marketValueSharePpm,
        maxExportGlobal,
        maxExportForFaction,
        marketValueRaw,
        marketValueOutsideFactionRaw);
  }

  private static CommodityMarketDataAPI safeCommodityMarketData(CommodityOnMarketAPI commodity) {
    try {
      return commodity.getCommodityMarketData();
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static OptionalLong optionalPercentPpm(
      CommodityMarketDataAPI data, MarketAPI market, boolean exportShare) {
    if (data == null) {
      return OptionalLong.empty();
    }
    int percent;
    try {
      percent =
          exportShare
              ? data.getExportMarketSharePercent(market)
              : data.getMarketValuePercent(market);
    } catch (RuntimeException | LinkageError failure) {
      return OptionalLong.empty();
    }
    if (percent < 0) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(Math.multiplyExact((long) percent, 10_000L));
  }

  private static OptionalLong optionalMaxExport(
      CommodityMarketDataAPI data, String factionId, boolean global) {
    if (data == null) {
      return OptionalLong.empty();
    }
    try {
      int value = global ? data.getMaxExportGlobal() : data.getMaxExport(factionId);
      return value < 0 ? OptionalLong.empty() : OptionalLong.of(value);
    } catch (RuntimeException | LinkageError failure) {
      return OptionalLong.empty();
    }
  }

  private static OptionalLong optionalMarketValue(
      CommodityMarketDataAPI data, String factionId, boolean outsideFaction) {
    if (data == null) {
      return OptionalLong.empty();
    }
    try {
      return optionalFixed4(
          outsideFaction ? data.getMarketValueOutsideFaction(factionId) : data.getMarketValue());
    } catch (RuntimeException | LinkageError failure) {
      return OptionalLong.empty();
    }
  }

  private static String stableIdentity(String raw, String fallback, boolean sourceModIdentity) {
    String canonical =
        sourceModIdentity
            ? StarsectorStableIdentityV1.sourceModId(raw)
            : StarsectorStableIdentityV1.commodityId(raw);
    return canonical == null ? fallback : canonical;
  }

  private static String safe(String value, String fallback) {
    if (value == null) {
      return fallback;
    }
    String trimmed = value.trim();
    return trimmed.isEmpty() ? fallback : trimmed;
  }

  private static long fixed4(float value) {
    return ObservationFixedPointV1.optionalFixed(value, 10_000.0d).orElse(0L);
  }

  private static long roundedLong(float value) {
    if (!Float.isFinite(value)) {
      return 0L;
    }
    if ((double) value > (double) Long.MAX_VALUE || (double) value < (double) Long.MIN_VALUE) {
      return 0L;
    }
    return Math.round((double) value);
  }

  private static OptionalLong optionalFixed4(float value) {
    if (!Float.isFinite(value) || value < 0.0f) {
      return OptionalLong.empty();
    }
    return ObservationFixedPointV1.optionalFixed(value, 10_000.0d);
  }
}
