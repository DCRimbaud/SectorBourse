/*
 * 职责：在主线程只读扫描公共 EconomyAPI，把产品目录中已注册商品的逐市场供需价格和数量
 * 转换为生成 ABI034 typed 商品报价观测请求。
 * 边界与不变量：不读取基础价，不生成成交量，不保留 MarketAPI 引用；商品身份继续使用
 * sourceModId + commodityId，输出按商品和市场稳定排序。价格用四位小数原始单位的半远离零
 * 正数舍入，非有限值按缺失处理。
 * 失败语义：经济 API、目录哈希、市场价格或市场身份不可验证时拒绝整批观测，不用空集合或
 * 部分市场伪装完整扫描。
 * 已知风险：引擎价格是可成交模型参考价，不代表真实盘口深度或历史成交量；该适配器尚未
 * 接入正式 HISTORY 保存往返。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.observation.StarsectorStableIdentityV1;
import sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T;
import sxb.protocol.SxbProductQuotesCommodityKeyDtoV1T;
import sxb.protocol.SxbProductQuotesProductMarketQuoteDtoV1T;

/** Starsector EconomyAPI 到商品公开报价观测请求的只读适配器。 */
public final class StarsectorCommodityQuoteObservationAdapterV1 {
  private static final Logger LOG =
      Logger.getLogger(StarsectorCommodityQuoteObservationAdapterV1.class);

  /**
   * 扫描当前星区并返回 typed 报价观测请求。
   *
   * @param sector 当前 Campaign 星区
   * @param catalogStateHash 当前 Rust 产品目录状态哈希
   * @param expectedGameDay Rust 权威游戏日
   * @param expectedTick Rust 权威 tick
   * @return 包含 catalogStateHash 和 observations 的生成 ABI034 请求
   */
  public SxbOp034ObserveProductQuotesRequestV1T observe(
      SectorAPI sector, String catalogStateHash, long expectedGameDay, long expectedTick) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(catalogStateHash, "catalogStateHash");
    if (expectedGameDay < 0L || expectedTick < 0L) {
      throw new IllegalArgumentException("expected game time must be non-negative");
    }
    EconomyAPI economy = sector.getEconomy();
    if (economy == null) {
      throw new IllegalStateException("EconomyAPI is unavailable");
    }
    long gameDay = StarsectorCampaignTime.gameDay(sector.getClock());
    if (gameDay != expectedGameDay) {
      throw new IllegalStateException(
          "Campaign day and Rust authority day differ: game="
              + gameDay
              + " rust="
              + expectedGameDay);
    }
    List<MarketAPI> markets = economy.getMarketsCopy();
    if (markets == null) {
      throw new IllegalStateException("EconomyAPI market enumeration is unavailable");
    }
    List<QuoteRow> rows = new ArrayList<QuoteRow>();
    for (MarketAPI market : markets) {
      if (market == null || market.isHidden() || !market.isInEconomy()) {
        continue;
      }
      if (StarsectorProductCatalogObservationAdapterV1.isStoryOrTemporaryMarket(market)) {
        continue;
      }
      String marketId = visible(market.getId(), 160);
      if (marketId == null) {
        throw new IllegalStateException("A visible economy market has no stable identity");
      }
      List<CommodityOnMarketAPI> commodities = market.getCommoditiesCopy();
      if (commodities == null) {
        throw new IllegalStateException(
            "EconomyAPI commodity enumeration is unavailable for market " + marketId);
      }
      for (CommodityOnMarketAPI commodity : commodities) {
        if (commodity == null) {
          continue;
        }
        CommoditySpecAPI spec = commodity.getCommodity();
        String commodityId =
            spec == null ? null : StarsectorStableIdentityV1.commodityId(spec.getId());
        if (commodityId == null) {
          continue;
        }
        ModSpecAPI sourceMod = spec.getSourceMod();
        String sourceModId =
            sourceMod == null
                ? StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID
                : StarsectorStableIdentityV1.sourceModId(sourceMod.getId());
        if (sourceModId == null) {
          continue;
        }
        long supplyPriceRaw = fixed4(market.getSupplyPrice(commodityId, 1.0d, true));
        long demandPriceRaw = fixed4(market.getDemandPrice(commodityId, 1.0d, true));
        int supplyUnits = Math.max(0, commodity.getMaxSupply());
        int demandUnits = Math.max(0, commodity.getMaxDemand());
        if (supplyPriceRaw == 0L && demandPriceRaw == 0L && supplyUnits == 0 && demandUnits == 0) {
          continue;
        }
        rows.add(
            new QuoteRow(
                sourceModId,
                commodityId,
                marketId,
                expectedGameDay,
                expectedTick,
                supplyPriceRaw == 0L ? null : Long.valueOf(supplyPriceRaw),
                demandPriceRaw == 0L ? null : Long.valueOf(demandPriceRaw),
                supplyUnits,
                demandUnits));
      }
    }
    Collections.sort(rows, QuoteRow.ORDER);
    Set<String> identities = new HashSet<String>();
    SxbProductQuotesProductMarketQuoteDtoV1T[] observations =
        new SxbProductQuotesProductMarketQuoteDtoV1T[rows.size()];
    int observationIndex = 0;
    for (QuoteRow row : rows) {
      if (!identities.add(row.identity())) {
        throw new IllegalStateException("Commodity quote scan produced a duplicate identity");
      }
      observations[observationIndex++] = row.toTyped();
    }
    SxbOp034ObserveProductQuotesRequestV1T request = new SxbOp034ObserveProductQuotesRequestV1T();
    request.setCatalogStateHash(catalogStateHash);
    request.setObservations(observations);
    LOG.info(
        "[SXB][PRODUCT] commodity quote observation prepared: day="
            + expectedGameDay
            + " tick="
            + expectedTick
            + " rows="
            + observations.length);
    return request;
  }

  /**
   * 把游戏浮点价格量化为规范四位小数原始单位。
   *
   * <p>只接受有限正数；零、负数、NaN、无穷和超出有符号 64 位整数范围的值均作为缺失报价。
   */
  static long fixed4(float value) {
    if (!Float.isFinite(value) || value <= 0f) {
      return 0L;
    }
    BigDecimal scaled =
        new BigDecimal(Float.toString(value)).movePointRight(4).setScale(0, RoundingMode.HALF_UP);
    if (scaled.signum() <= 0 || scaled.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0) {
      return 0L;
    }
    return scaled.longValueExact();
  }

  private static String visible(String value, int maximumLength) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > maximumLength) {
      return null;
    }
    for (int index = 0; index < trimmed.length(); index++) {
      char character = trimmed.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        return null;
      }
    }
    return trimmed;
  }

  private static final class QuoteRow {
    private static final Comparator<QuoteRow> ORDER =
        Comparator.comparing((QuoteRow value) -> value.sourceModId)
            .thenComparing(value -> value.commodityId)
            .thenComparing(value -> value.marketId);

    private final String sourceModId;
    private final String commodityId;
    private final String marketId;
    private final long gameDay;
    private final long tick;
    private final Long supplyPriceRaw;
    private final Long demandPriceRaw;
    private final int supplyUnits;
    private final int demandUnits;

    private QuoteRow(
        String sourceModId,
        String commodityId,
        String marketId,
        long gameDay,
        long tick,
        Long supplyPriceRaw,
        Long demandPriceRaw,
        int supplyUnits,
        int demandUnits) {
      this.sourceModId = sourceModId;
      this.commodityId = commodityId;
      this.marketId = marketId;
      this.gameDay = gameDay;
      this.tick = tick;
      this.supplyPriceRaw = supplyPriceRaw;
      this.demandPriceRaw = demandPriceRaw;
      this.supplyUnits = supplyUnits;
      this.demandUnits = demandUnits;
    }

    private String identity() {
      return sourceModId + '\u0000' + commodityId + '\u0000' + marketId;
    }

    private SxbProductQuotesProductMarketQuoteDtoV1T toTyped() {
      SxbProductQuotesCommodityKeyDtoV1T key = new SxbProductQuotesCommodityKeyDtoV1T();
      key.setSourceModId(sourceModId);
      key.setCommodityId(commodityId);
      SxbProductQuotesProductMarketQuoteDtoV1T value =
          new SxbProductQuotesProductMarketQuoteDtoV1T();
      value.setMarketId(marketId);
      value.setKey(key);
      value.setGameDay(gameDay);
      value.setTick(tick);
      value.setHasSupplyPriceRaw(supplyPriceRaw != null);
      value.setSupplyPriceRaw(supplyPriceRaw == null ? 0L : supplyPriceRaw.longValue());
      value.setHasDemandPriceRaw(demandPriceRaw != null);
      value.setDemandPriceRaw(demandPriceRaw == null ? 0L : demandPriceRaw.longValue());
      value.setSupplyUnits(supplyUnits);
      value.setDemandUnits(demandUnits);
      return value;
    }
  }
}
