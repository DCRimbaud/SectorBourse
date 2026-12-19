/*
 * 测试职责：验证终端 ticket 到现金订单命令的精确映射。
 * 边界：不提交订单；非法价格、保护字段或有效期组合必须拒绝。
 */
package org.sectorbourse.application.trading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;

/** 保护终端 ticket 到现金订单命令契约的精确映射。 */
class CashOrderTicketFactoryV1Test {
  private static final GenerationId GENERATION = new GenerationId("0000000001");
  private static final Price BID = Price.ofRaw(100_000L);
  private static final Price ASK = Price.ofRaw(101_000L);

  @Test
  void marketTicketsUseCurrentSideAndNoConditionalPrice() {
    OrderSubmissionCommandV1 buy = create(CashOrderTicketFactoryV1.TicketType.MARKET_BUY, "buy");
    OrderSubmissionCommandV1 sell = create(CashOrderTicketFactoryV1.TicketType.MARKET_SELL, "sell");

    assertEquals(OrderType.MARKET, buy.orderType());
    assertEquals(OrderSide.BUY, buy.side());
    assertFalse(buy.limitPrice().isPresent());
    assertFalse(buy.triggerPrice().isPresent());
    assertEquals(OrderSide.SELL, sell.side());
  }

  @Test
  void limitTicketsUseBidForBuyAndAskForSell() {
    OrderSubmissionCommandV1 buy =
        create(CashOrderTicketFactoryV1.TicketType.LIMIT_BUY, "limit-buy");
    OrderSubmissionCommandV1 sell =
        create(CashOrderTicketFactoryV1.TicketType.LIMIT_SELL, "limit-sell");

    assertEquals(OrderType.LIMIT, buy.orderType());
    assertEquals(BID, buy.limitPrice().get());
    assertFalse(buy.triggerPrice().isPresent());
    assertEquals(OrderType.LIMIT, sell.orderType());
    assertEquals(ASK, sell.limitPrice().get());
    assertFalse(sell.protectionBps().isPresent());
  }

  @Test
  void shortTicketsUseSellForOpenBuyForCoverAndCorrectLimitSide() {
    OrderSubmissionCommandV1 openMarket =
        create(CashOrderTicketFactoryV1.TicketType.OPEN_SHORT_MARKET, "open-short-market");
    OrderSubmissionCommandV1 openLimit =
        create(CashOrderTicketFactoryV1.TicketType.OPEN_SHORT_LIMIT, "open-short-limit");
    OrderSubmissionCommandV1 coverMarket =
        create(CashOrderTicketFactoryV1.TicketType.CLOSE_SHORT_MARKET, "cover-market");
    OrderSubmissionCommandV1 coverLimit =
        create(CashOrderTicketFactoryV1.TicketType.CLOSE_SHORT_LIMIT, "cover-limit");

    assertEquals(OrderType.MARKET, openMarket.orderType());
    assertEquals(OrderSide.SELL, openMarket.side());
    assertEquals(OrderType.LIMIT, openLimit.orderType());
    assertEquals(OrderSide.SELL, openLimit.side());
    assertEquals(BID, openLimit.limitPrice().get());
    assertEquals(OrderType.MARKET, coverMarket.orderType());
    assertEquals(OrderSide.BUY, coverMarket.side());
    assertEquals(OrderType.LIMIT, coverLimit.orderType());
    assertEquals(OrderSide.BUY, coverLimit.side());
    assertEquals(ASK, coverLimit.limitPrice().get());
  }

  @Test
  void basicStopSellUsesFivePercentBelowBidAndFivePercentProtection() {
    OrderSubmissionCommandV1 stop = create(CashOrderTicketFactoryV1.TicketType.STOP_SELL, "stop");

    assertEquals(OrderType.BASIC_STOP, stop.orderType());
    assertEquals(OrderSide.SELL, stop.side());
    assertEquals(Price.ofRaw(95_000L), stop.triggerPrice().get());
    assertEquals(TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS, stop.protectionBps().get());
    assertFalse(stop.limitPrice().isPresent());
  }

  @Test
  void everyTicketUsesQuantityIdentityGenerationAndGtc() {
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.create(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            BID,
            ASK,
            CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
            3L,
            "ticket-1");

    assertEquals(3L, command.requestedQuantity().units());
    assertEquals("ticket-1", command.idempotencyKey());
    assertEquals(GENERATION, command.generationId());
    assertEquals(17L, command.createdMoment());
    assertEquals(TimeInForce.GTC, command.timeInForce());
  }

  @Test
  void explicitDayValidityIsPreservedForEveryTicketType() {
    for (CashOrderTicketFactoryV1.TicketType ticketType :
        CashOrderTicketFactoryV1.TicketType.values()) {
      OrderSubmissionCommandV1 command =
          CashOrderTicketFactoryV1.create(
              "account-a",
              "equity:test",
              GENERATION,
              17L,
              BID,
              ASK,
              ticketType,
              1L,
              "day-" + ticketType.name(),
              TimeInForce.DAY);

      assertEquals(TimeInForce.DAY, command.timeInForce());
    }
  }

  @Test
  void customPlayerStopSettingsChangeTriggerAndProtection() {
    TerminalTradingSettingsV1 settings =
        new TerminalTradingSettingsV1(
            2_500L,
            1_000L,
            3L,
            25L,
            TimeInForce.DAY,
            org.sectorbourse.contracts.market.RateBps.ofMinorUnits(10_000_000L),
            org.sectorbourse.contracts.market.RateBps.ofMinorUnits(3_000_000L));

    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.create(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            BID,
            ASK,
            CashOrderTicketFactoryV1.TicketType.STOP_SELL,
            3L,
            "configured-stop",
            settings.defaultTimeInForce(),
            settings);

    assertEquals(Price.ofRaw(90_000L), command.triggerPrice().get());
    assertEquals(3_000_000L, command.protectionBps().get().minorUnits());
    assertEquals(TimeInForce.DAY, command.timeInForce());
  }

  @Test
  void customTicketsUseExactLimitAndStopPrices() {
    OrderSubmissionCommandV1 limit =
        CashOrderTicketFactoryV1.createCustom(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.LIMIT_SELL,
            4L,
            Price.ofRaw(123_456L),
            null,
            TimeInForce.GTC,
            "custom-limit");
    OrderSubmissionCommandV1 stop =
        CashOrderTicketFactoryV1.createCustom(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.STOP_SELL,
            5L,
            Price.ofRaw(91_234L),
            org.sectorbourse.contracts.market.RateBps.ofMinorUnits(2_500_000L),
            TimeInForce.DAY,
            "custom-stop");

    assertEquals(Price.ofRaw(123_456L), limit.limitPrice().get());
    assertFalse(limit.triggerPrice().isPresent());
    assertEquals(Price.ofRaw(91_234L), stop.triggerPrice().get());
    assertEquals(2_500_000L, stop.protectionBps().get().minorUnits());
    assertEquals(TimeInForce.DAY, stop.timeInForce());
  }

  @Test
  void customTicketConditionalFieldsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CashOrderTicketFactoryV1.createCustom(
                "account-a",
                "equity:test",
                GENERATION,
                17L,
                CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
                1L,
                Price.ofRaw(10_000L),
                null,
                TimeInForce.GTC,
                "market-with-price"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CashOrderTicketFactoryV1.createCustom(
                "account-a",
                "equity:test",
                GENERATION,
                17L,
                CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
                1L,
                null,
                null,
                TimeInForce.GTC,
                "limit-without-price"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CashOrderTicketFactoryV1.createCustom(
                "account-a",
                "equity:test",
                GENERATION,
                17L,
                CashOrderTicketFactoryV1.TicketType.STOP_SELL,
                1L,
                Price.ofRaw(10_000L),
                null,
                TimeInForce.GTC,
                "stop-without-protection"));
  }

  @Test
  void advancedTicketFactoryPreservesGtdAndTrailingSpec() {
    AdvancedOrderSpecV1 gtd = AdvancedOrderSpecV1.gtd(123L);
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.createCustomWithAdvanced(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.STOP_SELL,
            3L,
            Price.ofRaw(90_000L),
            TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
            TimeInForce.GTC,
            "advanced-gtd",
            gtd);

    assertTrue(command.advancedSpec().isPresent());
    assertEquals(gtd, command.advancedSpec().get());
    assertEquals(17L, command.createdMoment());
  }

  @Test
  void takeProfitAndTrailingExitPlansRemainTypedAdvancedCommands() {
    AdvancedOrderSpecV1 takeProfit = AdvancedOrderSpecV1.takeProfit(null, null);
    OrderSubmissionCommandV1 takeProfitCommand =
        CashOrderTicketFactoryV1.createCustomWithAdvanced(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.STOP_SELL,
            25L,
            Price.ofRaw(110_000L),
            TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
            TimeInForce.GTC,
            "advanced-take-profit",
            takeProfit);
    assertEquals(
        AdvancedOrderSpecV1.Kind.TAKE_PROFIT, takeProfitCommand.advancedSpec().get().kind());
    assertEquals(110_000L, takeProfitCommand.triggerPrice().get().raw());

    AdvancedOrderSpecV1 trailing =
        AdvancedOrderSpecV1.trailingStop(
            new AdvancedOrderSpecV1.TrailingStopParameters(
                Price.ofRaw(108_000L), RateBps.ofBps(500L), RateBps.ofBps(5L)),
            null,
            null);
    OrderSubmissionCommandV1 trailingCommand =
        CashOrderTicketFactoryV1.createCustomWithAdvanced(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.STOP_SELL,
            25L,
            Price.ofRaw(108_000L),
            TerminalTradingSettingsV1.DEFAULT_STOP_PERCENT_BPS,
            TimeInForce.GTC,
            "advanced-trailing",
            trailing);
    assertEquals(
        AdvancedOrderSpecV1.Kind.TRAILING_STOP, trailingCommand.advancedSpec().get().kind());
    assertEquals(
        5_000_000L,
        trailingCommand.advancedSpec().get().trailing().trailingDistanceBps().minorUnits());
  }

  @Test
  void invalidQuantityQuotesAndNullsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CashOrderTicketFactoryV1.create(
                "account-a",
                "equity:test",
                GENERATION,
                0L,
                BID,
                ASK,
                CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
                0L,
                "zero"));
    assertTrue(
        assertThrows(
                IllegalArgumentException.class,
                () ->
                    CashOrderTicketFactoryV1.create(
                        "account-a",
                        "equity:test",
                        GENERATION,
                        0L,
                        ASK,
                        BID,
                        CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
                        1L,
                        "crossed"))
            .getMessage()
            .contains("bid"));
    assertThrows(
        NullPointerException.class,
        () ->
            CashOrderTicketFactoryV1.create(
                "account-a",
                "equity:test",
                GENERATION,
                0L,
                null,
                ASK,
                CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
                1L,
                "null-bid"));
  }

  private static OrderSubmissionCommandV1 create(
      CashOrderTicketFactoryV1.TicketType ticketType, String idempotencyKey) {
    return CashOrderTicketFactoryV1.create(
        "account-a", "equity:test", GENERATION, 17L, BID, ASK, ticketType, 1L, idempotencyKey);
  }
}
