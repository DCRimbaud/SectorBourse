/*
 * 职责：把同标的当前价、持仓成本、强平估算、活动条件单和成交投影为确定性的图表覆盖层。
 * 边界：只处理不可变价格、游戏日和 tick 身份，不依赖 UI、游戏 API、账本写入或持久化。
 * 失败语义：负日期、负 tick、来源身份为空、成交缺少时间或线型带日期时拒绝整个输入。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 交易图表覆盖层的纯选择、过滤和排序模型。 */
public final class PriceChartOverlayProjectionV1 {
  private static final Comparator<OverlayV1> ORDER =
      Comparator.comparing((OverlayV1 value) -> Integer.valueOf(value.kind().ordinal()))
          .thenComparingLong(value -> value.marker() ? value.dayId() : Long.MAX_VALUE)
          .thenComparingLong(value -> value.marker() ? value.tick() : Long.MAX_VALUE)
          .thenComparingLong(value -> Long.valueOf(value.priceRaw()))
          .thenComparing(OverlayV1::sourceId);

  private PriceChartOverlayProjectionV1() {}

  /**
   * 投影当前标的可见覆盖层。
   *
   * @param instrumentId 当前标的
   * @param currentDayId 当前已提交游戏日
   * @param currentTick 当前已提交本地 tick
   * @param inputs 候选覆盖层输入
   * @return 已过滤并稳定排序的不可变覆盖层
   */
  public static List<OverlayV1> project(
      String instrumentId, long currentDayId, long currentTick, List<InputV1> inputs) {
    requireText(instrumentId, "instrumentId");
    Objects.requireNonNull(inputs, "inputs");
    if (currentDayId < 0L || currentTick < 0L) {
      throw new IllegalArgumentException("currentDayId and currentTick must be non-negative");
    }
    List<OverlayV1> result = new ArrayList<OverlayV1>();
    for (InputV1 input : inputs) {
      InputV1 value = Objects.requireNonNull(input, "input");
      if (!instrumentId.equals(value.instrumentId())) {
        continue;
      }
      if (value.kind().marker()) {
        if (value.dayId() > currentDayId
            || value.dayId() == currentDayId && value.tick() > currentTick) {
          continue;
        }
      }
      result.add(
          new OverlayV1(
              value.kind(),
              value.priceRaw(),
              value.dayId(),
              value.tick(),
              value.sourceId(),
              value.kind().marker()
                  ? java.util.OptionalLong.of(currentTick - value.tick())
                  : java.util.OptionalLong.empty()));
    }
    Collections.sort(result, ORDER);
    return Collections.unmodifiableList(result);
  }

  /** 图表覆盖层类别。 */
  public enum Kind {
    CURRENT_PRICE(false),
    POSITION_COST(false),
    LIQUIDATION(false),
    LIMIT_BUY(false),
    LIMIT_SELL(false),
    STOP_TRIGGER(false),
    TAKE_PROFIT(false),
    BUY_FILL(true),
    SELL_FILL(true),
    RISK_FILL(true);

    private final boolean marker;

    Kind(boolean marker) {
      this.marker = marker;
    }

    /** 返回该类别是否是时间点标记。 */
    public boolean marker() {
      return marker;
    }
  }

  /** 一个候选覆盖层输入。 */
  public static final class InputV1 {
    private final String instrumentId;
    private final Kind kind;
    private final long priceRaw;
    private final long dayId;
    private final long tick;
    private final String sourceId;

    /**
     * 创建候选输入。
     *
     * @param instrumentId 所属标的
     * @param kind 覆盖层类别
     * @param priceRaw 覆盖价格 raw
     * @param dayId 游戏日；线型使用 -1
     * @param tick 本地 tick；线型使用 -1
     * @param sourceId 订单、成交或成本来源身份
     */
    public InputV1(
        String instrumentId, Kind kind, long priceRaw, long dayId, long tick, String sourceId) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.kind = Objects.requireNonNull(kind, "kind");
      if (priceRaw <= 0L) {
        throw new IllegalArgumentException("priceRaw must be positive");
      }
      this.priceRaw = priceRaw;
      if (dayId < -1L || tick < -1L) {
        throw new IllegalArgumentException("dayId and tick must be -1 or non-negative");
      }
      if (kind.marker()) {
        if (dayId < 0L || tick < 0L) {
          throw new IllegalArgumentException("marker overlay requires day and tick");
        }
      } else if (dayId != -1L || tick != -1L) {
        throw new IllegalArgumentException("line overlay must not carry day or tick");
      }
      this.dayId = dayId;
      this.tick = tick;
      this.sourceId = requireText(sourceId, "sourceId");
    }

    /** 返回所属标的。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回覆盖层类别。 */
    public Kind kind() {
      return kind;
    }

    /** 返回覆盖价格 raw。 */
    public long priceRaw() {
      return priceRaw;
    }

    /** 返回覆盖层游戏日；线型为 -1。 */
    public long dayId() {
      return dayId;
    }

    /** 返回成交 tick 或 -1。 */
    public long tick() {
      return tick;
    }

    /** 返回稳定来源身份。 */
    public String sourceId() {
      return sourceId;
    }
  }

  /** 已过滤、排序的覆盖层。 */
  public static final class OverlayV1 {
    private final Kind kind;
    private final long priceRaw;
    private final long dayId;
    private final long tick;
    private final String sourceId;
    private final java.util.OptionalLong ageTicks;

    private OverlayV1(
        Kind kind,
        long priceRaw,
        long dayId,
        long tick,
        String sourceId,
        java.util.OptionalLong ageTicks) {
      this.kind = kind;
      this.priceRaw = priceRaw;
      this.dayId = dayId;
      this.tick = tick;
      this.sourceId = sourceId;
      this.ageTicks = ageTicks;
    }

    /** 返回覆盖层类别。 */
    public Kind kind() {
      return kind;
    }

    /** 返回覆盖价格 raw。 */
    public long priceRaw() {
      return priceRaw;
    }

    /** 返回覆盖层游戏日；线型为 -1。 */
    public long dayId() {
      return dayId;
    }

    /** 返回成交 tick 或 -1。 */
    public long tick() {
      return tick;
    }

    /** 返回该覆盖层是否为成交时间点。 */
    public boolean marker() {
      return kind.marker();
    }

    /** 返回稳定来源身份。 */
    public String sourceId() {
      return sourceId;
    }

    /** 返回标记相对当前 tick 的年龄。 */
    public java.util.OptionalLong ageTicks() {
      return ageTicks;
    }
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return trimmed;
  }
}
