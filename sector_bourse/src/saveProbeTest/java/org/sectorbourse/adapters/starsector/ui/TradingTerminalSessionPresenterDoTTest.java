/*
 * 职责：验证图表做T标记只在有隔夜底仓且同日反向成交完成配对时产生。
 * 边界：只测只读成交投影，不创建运行时、订单、账本或存档状态。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1.FillV1;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;

class TradingTerminalSessionPresenterDoTTest {
  private static final String INSTRUMENT = "eq.test";

  @Test
  void marksOnlyTheMatchingCompletionLegForPositiveAndReverseLongDoT() {
    List<FillV1> positive =
        Arrays.asList(
            fill("day2-sell", OrderSide.SELL, 2, 2, 400, FillPositionEffectV1.CLOSE_LONG),
            fill("day1-base", OrderSide.BUY, 1, 1, 1000, FillPositionEffectV1.OPEN_LONG),
            fill("day2-buy", OrderSide.BUY, 2, 1, 400, FillPositionEffectV1.OPEN_LONG));
    assertEquals(
        Collections.singleton("day2-sell"),
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(
            positive, INSTRUMENT, Collections.<String>emptySet()));

    List<FillV1> reverse =
        Arrays.asList(
            fill("day1-base", OrderSide.BUY, 1, 1, 1000, FillPositionEffectV1.OPEN_LONG),
            fill("day2-buy-back", OrderSide.BUY, 2, 2, 300, FillPositionEffectV1.OPEN_LONG),
            fill("day2-sell", OrderSide.SELL, 2, 1, 300, FillPositionEffectV1.CLOSE_LONG));
    assertEquals(
        Collections.singleton("day2-buy-back"),
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(
            reverse, INSTRUMENT, Collections.<String>emptySet()));
  }

  @Test
  void ignoresSameDayRoundTripsWithoutAnOvernightBasePosition() {
    List<FillV1> fills =
        Arrays.asList(
            fill("buy", OrderSide.BUY, 2, 1, 100, FillPositionEffectV1.OPEN_LONG),
            fill("sell", OrderSide.SELL, 2, 2, 100, FillPositionEffectV1.CLOSE_LONG));
    assertTrue(
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(
                fills, INSTRUMENT, Collections.<String>emptySet())
            .isEmpty());
  }

  @Test
  void excludesRiskOrdersAndFailsClosedOnUnknownLegacyEffects() {
    Set<String> excluded = new HashSet<String>(Collections.singleton("risk-sell"));
    List<FillV1> risk =
        Arrays.asList(
            fill("base", OrderSide.BUY, 1, 1, 1000, FillPositionEffectV1.OPEN_LONG),
            fill("same-day-buy", OrderSide.BUY, 2, 1, 200, FillPositionEffectV1.OPEN_LONG),
            fill("risk-sell", OrderSide.SELL, 2, 2, 200, FillPositionEffectV1.CLOSE_LONG));
    assertTrue(
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(risk, INSTRUMENT, excluded)
            .isEmpty());

    List<FillV1> unknown =
        Arrays.asList(
            fill("legacy-unknown", OrderSide.BUY, 1, 1, 1000, FillPositionEffectV1.UNKNOWN),
            fill("day2-buy", OrderSide.BUY, 2, 1, 200, FillPositionEffectV1.OPEN_LONG),
            fill("day2-sell", OrderSide.SELL, 2, 2, 200, FillPositionEffectV1.CLOSE_LONG));
    assertTrue(
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(
                unknown, INSTRUMENT, Collections.<String>emptySet())
            .isEmpty());
  }

  @Test
  void partialFillMatchesOnlyTheAvailableBasePreservingQuantity() {
    List<FillV1> fills =
        Arrays.asList(
            fill("base", OrderSide.BUY, 1, 1, 100, FillPositionEffectV1.OPEN_LONG),
            fill("extra-buy", OrderSide.BUY, 2, 1, 150, FillPositionEffectV1.OPEN_LONG),
            fill("first-sell", OrderSide.SELL, 2, 2, 100, FillPositionEffectV1.CLOSE_LONG),
            fill("second-sell", OrderSide.SELL, 2, 3, 50, FillPositionEffectV1.CLOSE_LONG));
    assertEquals(
        new HashSet<String>(Arrays.asList("first-sell", "second-sell")),
        TradingTerminalDoTMarkerClassifierV1.completionFillIds(
            fills, INSTRUMENT, Collections.<String>emptySet()));
  }

  private static FillV1 fill(
      String id, OrderSide side, long day, long tick, long units, FillPositionEffectV1 effect) {
    return new FillV1(
        id,
        "order-" + id,
        INSTRUMENT,
        side,
        day,
        tick,
        Quantity.ofUnits(units),
        Price.ofRaw(100_000L),
        null,
        null,
        effect);
  }
}
