/*
 * 职责：为交易终端提供不依赖 nativebridge 类型的商品报价和真实日线只读视图。
 * 输入/输出：可选商品身份和有界历史天数输出不可变商品报价视图。
 * 边界：只读；不得提交订单、推进市场、写账本或暴露 native DTO。
 * 线程/生命周期：实现只在战役主线程调用，失败时返回空而不保留半更新状态。
 * 最近修改：2026-12-08 23:55:00 +08:00
 */
package org.sectorbourse.adapters.starsector.ui;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 终端商品报价窄端口。 */
@FunctionalInterface
public interface ProductQuoteUiProvider {
  /** 最大允许读取的真实日线数量。 */
  int MAX_HISTORY_DAYS = 8192;

  /**
   * 读取一次商品报价视图。
   *
   * @param selected 需要同时读取日线的商品；为 {@code null} 时只读取报价列表
   * @param historyDays 最多读取的日线数量；无选择时必须为 0
   * @return 权威报价存在时的不可变 UI 视图
   */
  Optional<ProductQuoteUiViewV1> read(ProductQuoteKeyV1 selected, int historyDays);

  /** 商品稳定身份。 */
  final class ProductQuoteKeyV1 {
    private static final char TOKEN_SEPARATOR = '\u0000';

    private final String sourceModId;
    private final String commodityId;

    /** 创建商品键。 */
    public ProductQuoteKeyV1(String sourceModId, String commodityId) {
      this.sourceModId = requireText(sourceModId, "sourceModId");
      this.commodityId = requireText(commodityId, "commodityId");
    }

    /** 返回来源 Mod。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品 ID。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回只用于 UI 内部映射的稳定身份，不作为玩家可见文本。 */
    public String identity() {
      return sourceModId + TOKEN_SEPARATOR + commodityId;
    }

    /** 返回按钮 optionData 使用的内部令牌，不作为玩家可见文本。 */
    public String optionToken() {
      return sourceModId.length()
          + ":"
          + sourceModId
          + ":"
          + commodityId.length()
          + ":"
          + commodityId;
    }

    /** 从内部 optionData 令牌重建商品键。 */
    public static ProductQuoteKeyV1 fromOptionToken(String token) {
      String checked = requireText(token, "token");
      int sourceLengthEnd = checked.indexOf(':');
      int sourceLength = parseLength(checked, 0, sourceLengthEnd, "source");
      int sourceStart = sourceLengthEnd + 1;
      int sourceEnd = sourceStart + sourceLength;
      if (sourceEnd >= checked.length() || checked.charAt(sourceEnd) != ':') {
        throw new IllegalArgumentException("commodity option token is malformed");
      }
      int commodityLengthStart = sourceEnd + 1;
      int commodityLengthEnd = checked.indexOf(':', commodityLengthStart);
      int commodityLength =
          parseLength(checked, commodityLengthStart, commodityLengthEnd, "commodity");
      String source = checked.substring(sourceStart, sourceEnd);
      String commodity = checked.substring(commodityLengthEnd + 1);
      if (commodity.length() != commodityLength) {
        throw new IllegalArgumentException("commodity option token is malformed");
      }
      return new ProductQuoteKeyV1(source, commodity);
    }

    private static int parseLength(String token, int start, int end, String field) {
      if (end <= start || end > start + 10) {
        throw new IllegalArgumentException(
            "commodity option token " + field + " length is malformed");
      }
      for (int index = start; index < end; index++) {
        char current = token.charAt(index);
        if (current < '0' || current > '9') {
          throw new IllegalArgumentException(
              "commodity option token " + field + " length is malformed");
        }
      }
      int value;
      try {
        value = Integer.parseInt(token.substring(start, end));
      } catch (NumberFormatException failure) {
        throw new IllegalArgumentException("commodity option token length is malformed", failure);
      }
      if (value <= 0) {
        throw new IllegalArgumentException("commodity option token length must be positive");
      }
      return value;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof ProductQuoteKeyV1)) {
        return false;
      }
      ProductQuoteKeyV1 that = (ProductQuoteKeyV1) other;
      return sourceModId.equals(that.sourceModId) && commodityId.equals(that.commodityId);
    }

    @Override
    public int hashCode() {
      return Objects.hash(sourceModId, commodityId);
    }
  }

  /** 一次商品报价读取的不可变 UI 视图。 */
  final class ProductQuoteUiViewV1 {
    private final long authoritySequence;
    private final List<ProductQuoteV1> quotes;
    private final List<ProductDailyBarV1> history;

    /** 创建已防御性复制和稳定排序的视图。 */
    public ProductQuoteUiViewV1(
        long authoritySequence, List<ProductQuoteV1> quotes, List<ProductDailyBarV1> history) {
      if (authoritySequence < 0L) {
        throw new IllegalArgumentException("authoritySequence must be non-negative");
      }
      this.authoritySequence = authoritySequence;
      List<ProductQuoteV1> quoteCopy =
          new ArrayList<ProductQuoteV1>(Objects.requireNonNull(quotes, "quotes"));
      Collections.sort(
          quoteCopy,
          (left, right) -> {
            int bySource = left.sourceModId().compareTo(right.sourceModId());
            return bySource != 0 ? bySource : left.commodityId().compareTo(right.commodityId());
          });
      this.quotes = Collections.unmodifiableList(quoteCopy);
      List<ProductDailyBarV1> historyCopy =
          new ArrayList<ProductDailyBarV1>(Objects.requireNonNull(history, "history"));
      Collections.sort(historyCopy, (left, right) -> Long.compare(left.gameDay(), right.gameDay()));
      this.history = Collections.unmodifiableList(historyCopy);
    }

    /** 返回读取时绑定的权威客户端 sequence。 */
    public long authoritySequence() {
      return authoritySequence;
    }

    /** 返回商品报价。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is unmodifiable and its elements are immutable UI values.")
    public List<ProductQuoteV1> quotes() {
      return quotes;
    }

    /** 返回所选商品的真实日线；未选择商品时为空。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is unmodifiable and its elements are immutable UI values.")
    public List<ProductDailyBarV1> history() {
      return history;
    }
  }

  /** 单一商品最新聚合报价。 */
  final class ProductQuoteV1 {
    private final String sourceModId;
    private final String commodityId;
    private final long gameDay;
    private final long tick;
    private final OptionalLong bidRaw;
    private final OptionalLong askRaw;
    private final long midRaw;
    private final long supplyUnits;
    private final long demandUnits;
    private final int marketCount;

    /** 创建一项已校验商品报价。 */
    public ProductQuoteV1(
        String sourceModId,
        String commodityId,
        long gameDay,
        long tick,
        OptionalLong bidRaw,
        OptionalLong askRaw,
        long midRaw,
        long supplyUnits,
        long demandUnits,
        int marketCount) {
      this.sourceModId = requireText(sourceModId, "sourceModId");
      this.commodityId = requireText(commodityId, "commodityId");
      if (gameDay < 0L
          || tick < 0L
          || midRaw <= 0L
          || supplyUnits < 0L
          || demandUnits < 0L
          || marketCount <= 0) {
        throw new IllegalArgumentException("product quote contains invalid values");
      }
      Objects.requireNonNull(bidRaw, "bidRaw");
      Objects.requireNonNull(askRaw, "askRaw");
      if ((bidRaw.isPresent() && bidRaw.getAsLong() <= 0L)
          || (askRaw.isPresent() && askRaw.getAsLong() <= 0L)) {
        throw new IllegalArgumentException("product bid/ask must be positive when present");
      }
      this.gameDay = gameDay;
      this.tick = tick;
      this.bidRaw = bidRaw;
      this.askRaw = askRaw;
      this.midRaw = midRaw;
      this.supplyUnits = supplyUnits;
      this.demandUnits = demandUnits;
      this.marketCount = marketCount;
    }

    /** 返回来源 Mod。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品 ID。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回商品键。 */
    public ProductQuoteKeyV1 key() {
      return new ProductQuoteKeyV1(sourceModId, commodityId);
    }

    /** 返回游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回游戏 tick。 */
    public long tick() {
      return tick;
    }

    /** 返回可选真实 bid。 */
    public OptionalLong bidRaw() {
      return bidRaw;
    }

    /** 返回可选真实 ask。 */
    public OptionalLong askRaw() {
      return askRaw;
    }

    /** 返回真实 mid。 */
    public long midRaw() {
      return midRaw;
    }

    /** 返回聚合供给单位，仅作解释，不当作成交量。 */
    public long supplyUnits() {
      return supplyUnits;
    }

    /** 返回聚合需求单位，仅作解释，不当作成交量。 */
    public long demandUnits() {
      return demandUnits;
    }

    /** 返回参与报价的市场数。 */
    public int marketCount() {
      return marketCount;
    }
  }

  /** Rust 已提交报价派生的单日真实 OHLC。 */
  final class ProductDailyBarV1 {
    private final long gameDay;
    private final long openRaw;
    private final long highRaw;
    private final long lowRaw;
    private final long closeRaw;
    private final long firstTick;
    private final long lastTick;
    private final int observationCount;

    /** 创建一项真实日线。 */
    public ProductDailyBarV1(
        long gameDay,
        long openRaw,
        long highRaw,
        long lowRaw,
        long closeRaw,
        long firstTick,
        long lastTick,
        int observationCount) {
      if (gameDay < 0L
          || openRaw <= 0L
          || highRaw <= 0L
          || lowRaw <= 0L
          || closeRaw <= 0L
          || highRaw < lowRaw
          || openRaw < lowRaw
          || openRaw > highRaw
          || closeRaw < lowRaw
          || closeRaw > highRaw
          || firstTick < 0L
          || lastTick < firstTick
          || observationCount <= 0) {
        throw new IllegalArgumentException("product daily bar contains invalid values");
      }
      this.gameDay = gameDay;
      this.openRaw = openRaw;
      this.highRaw = highRaw;
      this.lowRaw = lowRaw;
      this.closeRaw = closeRaw;
      this.firstTick = firstTick;
      this.lastTick = lastTick;
      this.observationCount = observationCount;
    }

    /** 返回游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回真实 open。 */
    public long openRaw() {
      return openRaw;
    }

    /** 返回真实 high。 */
    public long highRaw() {
      return highRaw;
    }

    /** 返回真实 low。 */
    public long lowRaw() {
      return lowRaw;
    }

    /** 返回真实 close。 */
    public long closeRaw() {
      return closeRaw;
    }

    /** 返回首个观测 tick。 */
    public long firstTick() {
      return firstTick;
    }

    /** 返回最后观测 tick。 */
    public long lastTick() {
      return lastTick;
    }

    /** 返回当日真实观测次数，不表示成交量。 */
    public int observationCount() {
      return observationCount;
    }
  }

  /** 校验并规范化 UI 内部可见标识。 */
  static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    String checked = value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return checked;
  }
}
