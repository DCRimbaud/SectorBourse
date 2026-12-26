/*
 * 文件职责：承载 Rust ABI136 过滤、过滤未来标记并稳定排序后的图表覆盖层 DTO。
 * 边界与不变量：同标的筛选、时间窗口、排序和年龄计算全部由 Rust 持有；Java 仅保留输入 DTO
 * 的结构约束、协议序列化和不可变结果读取。
 * 失败语义：空身份、负时间、线/标记约束冲突或畸形响应立即失败。
 * 线程与生命周期：DTO 构造后不可变，可跨线程读取。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/** 交易图表覆盖层的协议入口与不可变 DTO。 */
public final class PriceChartOverlayProjectionV1 {
  private PriceChartOverlayProjectionV1() {}

  /** 投影当前标的可见覆盖层。 */
  public static List<OverlayV1> project(
      String instrumentId, long currentDayId, long currentTick, List<InputV1> inputs) {
    return PriceChartProjectionNativeAdapterV1.overlayProject(
        instrumentId, currentDayId, currentTick, inputs);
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
    RISK_FILL(true),
    DO_T(true);

    private final boolean marker;

    Kind(boolean marker) {
      this.marker = marker;
    }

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

    public String instrumentId() {
      return instrumentId;
    }

    public Kind kind() {
      return kind;
    }

    public long priceRaw() {
      return priceRaw;
    }

    public long dayId() {
      return dayId;
    }

    public long tick() {
      return tick;
    }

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
    private final OptionalLong ageTicks;

    OverlayV1(
        Kind kind, long priceRaw, long dayId, long tick, String sourceId, OptionalLong ageTicks) {
      this.kind = kind;
      this.priceRaw = priceRaw;
      this.dayId = dayId;
      this.tick = tick;
      this.sourceId = sourceId;
      this.ageTicks = ageTicks;
    }

    public Kind kind() {
      return kind;
    }

    public long priceRaw() {
      return priceRaw;
    }

    public long dayId() {
      return dayId;
    }

    public long tick() {
      return tick;
    }

    public boolean marker() {
      return kind.marker();
    }

    public String sourceId() {
      return sourceId;
    }

    public OptionalLong ageTicks() {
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
