/*
 * 职责：承载 K 线交易悬浮卡的只读往返摘要和原始逐笔输入 DTO。
 * 边界：只保存不可变字段，不执行 FIFO 配对、排序、加权价格或成本计算。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;

/** K 线交易悬浮卡的不可变只读数据。 */
public final class PriceChartTradeSummaryV1 {
  private PriceChartTradeSummaryV1() {}

  /** 单笔成交的只读输入；开平仓效果必须由账本/成交证据显式提供。 */
  public static final class InputV1 {
    private final String fillId;
    private final String instrumentId;
    private final OrderSide side;
    private final long gameDay;
    private final long transactionTick;
    private final long quantityUnits;
    private final long fillPriceRaw;
    private final OptionalLong realizedPnlMinorUnits;
    private final FillPositionEffectV1 effect;

    public InputV1(
        String fillId,
        String instrumentId,
        OrderSide side,
        long gameDay,
        long transactionTick,
        long quantityUnits,
        long fillPriceRaw,
        OptionalLong realizedPnlMinorUnits,
        FillPositionEffectV1 effect) {
      this.fillId = Objects.requireNonNull(fillId, "fillId");
      this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.gameDay = gameDay;
      this.transactionTick = transactionTick;
      this.quantityUnits = quantityUnits;
      this.fillPriceRaw = fillPriceRaw;
      this.realizedPnlMinorUnits =
          Objects.requireNonNull(realizedPnlMinorUnits, "realizedPnlMinorUnits");
      this.effect = Objects.requireNonNull(effect, "effect");
    }

    public String fillId() {
      return fillId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public OrderSide side() {
      return side;
    }

    public long gameDay() {
      return gameDay;
    }

    public long transactionTick() {
      return transactionTick;
    }

    public long quantityUnits() {
      return quantityUnits;
    }

    public long fillPriceRaw() {
      return fillPriceRaw;
    }

    public OptionalLong realizedPnlMinorUnits() {
      return realizedPnlMinorUnits;
    }

    public FillPositionEffectV1 effect() {
      return effect;
    }
  }

  /** 已由 Rust 完整 FIFO 配对的一笔往返摘要。 */
  public static final class SummaryV1 {
    private final String instrumentId;
    private final String closeFillId;
    private final String firstOpenFillId;
    private final boolean shortPosition;
    private final long quantityUnits;
    private final long openPriceRaw;
    private final long closePriceRaw;
    private final long openDayId;
    private final long openTick;
    private final long closeDayId;
    private final long closeTick;
    private final long realizedPnlMinorUnits;
    private final OptionalLong costMinorUnits;

    public SummaryV1(
        String instrumentId,
        String closeFillId,
        String firstOpenFillId,
        boolean shortPosition,
        long quantityUnits,
        long openPriceRaw,
        long closePriceRaw,
        long openDayId,
        long openTick,
        long closeDayId,
        long closeTick,
        long realizedPnlMinorUnits,
        OptionalLong costMinorUnits) {
      this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
      this.closeFillId = Objects.requireNonNull(closeFillId, "closeFillId");
      this.firstOpenFillId = Objects.requireNonNull(firstOpenFillId, "firstOpenFillId");
      this.shortPosition = shortPosition;
      this.quantityUnits = quantityUnits;
      this.openPriceRaw = openPriceRaw;
      this.closePriceRaw = closePriceRaw;
      this.openDayId = openDayId;
      this.openTick = openTick;
      this.closeDayId = closeDayId;
      this.closeTick = closeTick;
      this.realizedPnlMinorUnits = realizedPnlMinorUnits;
      this.costMinorUnits = Objects.requireNonNull(costMinorUnits, "costMinorUnits");
    }

    public String instrumentId() {
      return instrumentId;
    }

    public String closeFillId() {
      return closeFillId;
    }

    public String firstOpenFillId() {
      return firstOpenFillId;
    }

    public boolean shortPosition() {
      return shortPosition;
    }

    public long quantityUnits() {
      return quantityUnits;
    }

    public long openPriceRaw() {
      return openPriceRaw;
    }

    public long closePriceRaw() {
      return closePriceRaw;
    }

    public long openDayId() {
      return openDayId;
    }

    public long openTick() {
      return openTick;
    }

    public long closeDayId() {
      return closeDayId;
    }

    public long closeTick() {
      return closeTick;
    }

    public long realizedPnlMinorUnits() {
      return realizedPnlMinorUnits;
    }

    public OptionalLong costMinorUnits() {
      return costMinorUnits;
    }
  }
}
