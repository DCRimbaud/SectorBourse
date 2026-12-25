/*
 * 测试职责：验证 ABI134 typed 请求字段保真、订单 DTO 重建和原生失败关闭。
 * 边界：只用纯协议夹具与假 typed 调用，不启动 DLL、游戏或存档。
 */
package org.sectorbourse.adapters.starsector.trading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCashOrderTicketFactoryAdvancedSpecViewV1T;
import sxb.protocol.SxbCashOrderTicketFactoryCommandViewV1T;
import sxb.protocol.SxbCashOrderTicketFactoryTrailingStopViewV1T;
import sxb.protocol.SxbOp134CreateCashOrderTicketRequestV1T;
import sxb.protocol.SxbOp134CreateCashOrderTicketResultV1T;

class CashOrderTicketFactoryV1Test {
  private static final GenerationId GENERATION = new GenerationId("0000000001");
  private static final Price BID = Price.ofRaw(100_000L);
  private static final Price ASK = Price.ofRaw(101_000L);

  @Test
  void quotedRequestKeepsTypedFieldsForEveryTicketType() {
    TerminalTradingSettingsV1 settings =
        new TerminalTradingSettingsV1(
            2_500L,
            1_000L,
            3L,
            25L,
            TimeInForce.DAY,
            RateBps.ofMinorUnits(10_000_000L),
            RateBps.ofMinorUnits(3_000_000L));
    for (CashOrderTicketFactoryV1.TicketType ticketType :
        CashOrderTicketFactoryV1.TicketType.values()) {
      SxbOp134CreateCashOrderTicketRequestV1T request =
          CashOrderTicketFactoryV1.quotedRequestJson(
              "account-a",
              "equity:test",
              GENERATION,
              17L,
              BID,
              ASK,
              ticketType,
              3L,
              "ticket-1",
              TimeInForce.DAY,
              settings,
              MarginLeverageV1.ofHalfUnits(7));
      assertEquals("QUOTED", request.getMode());
      assertEquals(ticketType.name(), request.getTicketType());
      assertEquals("equity:test", request.getInstrumentId());
      assertEquals(17L, request.getMarketTick());
      assertEquals(3L, request.getQuantityUnits());
      assertEquals(7L, request.getMarginLeverageHalfUnits());
      assertTrue(request.getHasQuote());
      assertFalse(request.getQuoteIsNull());
      assertEquals(100_000L, request.getQuote().getBidRaw());
      assertEquals(101_000L, request.getQuote().getAskRaw());
      assertEquals(10_000_000L, request.getQuote().getStopTriggerDiscountBps());
      assertEquals(3_000_000L, request.getQuote().getStopProtectionBps());
      assertTrue(request.getConditionalPriceRawIsNull());
      assertTrue(request.getProtectionBpsIsNull());
      assertTrue(request.getAdvancedSpecIsNull());
      assertEquals(134, LiveOperation.CREATE_CASH_ORDER_TICKET);
    }
  }

  @Test
  void customAndAdvancedRequestsPreserveOptionalTypedTerms() {
    SxbOp134CreateCashOrderTicketRequestV1T custom =
        CashOrderTicketFactoryV1.customRequestJson(
            "CUSTOM",
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.LIMIT_SELL,
            4L,
            Price.ofRaw(123_456L),
            null,
            TimeInForce.GTC,
            "custom-limit",
            MarginLeverageV1.defaults(),
            null);
    assertTrue(custom.getQuoteIsNull());
    assertTrue(custom.getHasConditionalPriceRaw());
    assertFalse(custom.getConditionalPriceRawIsNull());
    assertEquals(123_456L, custom.getConditionalPriceRaw());
    assertTrue(custom.getProtectionBpsIsNull());
    assertTrue(custom.getAdvancedSpecIsNull());

    AdvancedOrderSpecV1 advanced =
        AdvancedOrderSpecV1.trailingStop(
            new AdvancedOrderSpecV1.TrailingStopParameters(
                Price.ofRaw(108_000L),
                RateBps.ofMinorUnits(5_000_000L),
                RateBps.ofMinorUnits(50_000L)),
            null,
            "pair-a");
    SxbOp134CreateCashOrderTicketRequestV1T advancedRequest =
        CashOrderTicketFactoryV1.customRequestJson(
            "ADVANCED",
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            CashOrderTicketFactoryV1.TicketType.STOP_SELL,
            4L,
            Price.ofRaw(108_000L),
            RateBps.ofMinorUnits(5_000_000L),
            TimeInForce.GTC,
            "advanced-trailing",
            MarginLeverageV1.ofHalfUnits(10),
            advanced);
    assertEquals("ADVANCED", advancedRequest.getMode());
    assertEquals("TRAILING_STOP", advancedRequest.getAdvancedSpec().getKind());
    assertEquals("pair-a", advancedRequest.getAdvancedSpec().getOcoGroupId());
    assertTrue(advancedRequest.getAdvancedSpec().getExpiresAtMomentIsNull());
    assertEquals(108_000L, advancedRequest.getAdvancedSpec().getTrailing().getActivationPriceRaw());
    assertEquals(
        5_000_000L, advancedRequest.getAdvancedSpec().getTrailing().getTrailingDistanceBps());
    assertEquals(50_000L, advancedRequest.getAdvancedSpec().getTrailing().getMinimumStepBps());
  }

  @Test
  void responseParserReconstructsEveryTicketShapeAndLeverage() {
    for (CashOrderTicketFactoryV1.TicketType ticketType :
        CashOrderTicketFactoryV1.TicketType.values()) {
      OrderSubmissionCommandV1 command =
          CashOrderTicketFactoryV1.parseResponse(createdResponse(ticketType, 4L, null));
      assertExpectedShape(ticketType, command, 4L);
      assertEquals(TimeInForce.GTC, command.timeInForce());
      assertEquals(OrderFillPolicy.PARTIAL_CANCEL, command.fillPolicy());
      assertEquals(GENERATION, command.generationId());
      assertEquals("account-a", command.accountId());
      assertEquals("equity:test", command.instrumentId());
      assertEquals("ticket-1", command.idempotencyKey());
      assertEquals(17L, command.createdMoment());
      assertEquals(0L, command.globalSequenceNo());
    }

    AdvancedOrderSpecV1 advanced =
        AdvancedOrderSpecV1.trailingStop(
            new AdvancedOrderSpecV1.TrailingStopParameters(
                Price.ofRaw(108_000L),
                RateBps.ofMinorUnits(5_000_000L),
                RateBps.ofMinorUnits(50_000L)),
            null,
            "pair-a");
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.parseResponse(
            createdResponse(CashOrderTicketFactoryV1.TicketType.STOP_SELL, 10L, advanced));
    assertEquals(10, command.marginLeverage().halfUnits());
    assertTrue(command.advancedSpec().isPresent());
    assertEquals(AdvancedOrderSpecV1.Kind.TRAILING_STOP, command.advancedSpec().get().kind());
    assertEquals("pair-a", command.advancedSpec().get().ocoGroupId());
    assertEquals(108_000L, command.advancedSpec().get().trailing().activationPrice().raw());
  }

  @Test
  void executeCallsTypedDeliveryOnceAndNativeFailuresHaveNoFallback() {
    SxbOp134CreateCashOrderTicketRequestV1T request =
        CashOrderTicketFactoryV1.quotedRequestJson(
            "account-a",
            "equity:test",
            GENERATION,
            17L,
            BID,
            ASK,
            CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
            3L,
            "ticket-1",
            TimeInForce.GTC,
            TerminalTradingSettingsV1.defaults(),
            MarginLeverageV1.defaults());
    AtomicInteger calls = new AtomicInteger();
    AtomicReference<SxbOp134CreateCashOrderTicketRequestV1T> captured =
        new AtomicReference<SxbOp134CreateCashOrderTicketRequestV1T>();
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.execute(
            source -> {
              calls.incrementAndGet();
              captured.set(source);
              return createdResponse(CashOrderTicketFactoryV1.TicketType.LIMIT_BUY, 4L, null);
            },
            request);
    assertEquals(1, calls.get());
    assertEquals(request, captured.get());
    assertEquals(OrderType.LIMIT, command.orderType());
    assertEquals(Price.ofRaw(100_000L), command.limitPrice().get());

    IllegalStateException linkage =
        assertThrows(
            IllegalStateException.class,
            () ->
                CashOrderTicketFactoryV1.execute(
                    source -> {
                      throw new LinkageError("native library unavailable");
                    },
                    request));
    assertTrue(linkage.getCause() instanceof LinkageError);
  }

  @Test
  void rejectedAndMalformedTypedResponsesFailClosed() {
    ResponseEnvelopeV1T rejected =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.CREATE_CASH_ORDER_TICKET,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp134CreateCashOrderTicketResultV1T());
    rejected.setDiagnosticCode("SXB-ORDER-TICKET-BID-ASK");
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class, () -> CashOrderTicketFactoryV1.parseResponse(rejected));
    assertEquals("SXB-ORDER-TICKET-BID-ASK", diagnostic.getMessage());

    ResponseEnvelopeV1T missing =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.CREATE_CASH_ORDER_TICKET,
            LiveStatus.CREATED,
            null,
            new SxbOp134CreateCashOrderTicketResultV1T());
    assertThrows(
        IllegalStateException.class, () -> CashOrderTicketFactoryV1.parseResponse(missing));

    ResponseEnvelopeV1T inconsistent =
        createdResponse(CashOrderTicketFactoryV1.TicketType.STOP_SELL, 4L, null);
    inconsistent
        .getHighResult()
        .asSxbOp134CreateCashOrderTicketResultV1()
        .getCommand()
        .setOrderType("UNKNOWN");
    assertThrows(
        IllegalStateException.class, () -> CashOrderTicketFactoryV1.parseResponse(inconsistent));
  }

  private static ResponseEnvelopeV1T createdResponse(
      CashOrderTicketFactoryV1.TicketType type, long halfUnits, AdvancedOrderSpecV1 advancedSpec) {
    SxbCashOrderTicketFactoryCommandViewV1T command = new SxbCashOrderTicketFactoryCommandViewV1T();
    command.setAccountId("account-a");
    command.setInstrumentId("equity:test");
    command.setOrderType(orderType(type).name());
    command.setSide(orderSide(type).name());
    command.setRequestedQuantityUnits(3L);
    Long limit = limitPrice(type);
    command.setHasLimitPriceRaw(limit != null);
    if (limit != null) {
      command.setLimitPriceRaw(limit.longValue());
    }
    Long trigger = triggerPrice(type);
    command.setHasTriggerPriceRaw(trigger != null);
    if (trigger != null) {
      command.setTriggerPriceRaw(trigger.longValue());
    }
    Long protection = protectionBps(type);
    command.setHasProtectionBps(protection != null);
    if (protection != null) {
      command.setProtectionBps(protection.longValue());
    }
    command.setTimeInForce("GTC");
    command.setGenerationId(GENERATION.toString());
    command.setIdempotencyKey("ticket-1");
    command.setCreatedMoment(17L);
    command.setGlobalSequenceNo(0L);
    command.setMarginLeverageHalfUnits(halfUnits);
    command.setFillPolicy("PARTIAL_CANCEL");
    if (advancedSpec != null) {
      SxbCashOrderTicketFactoryTrailingStopViewV1T trailing =
          new SxbCashOrderTicketFactoryTrailingStopViewV1T();
      trailing.setActivationPriceRaw(advancedSpec.trailing().activationPrice().raw());
      trailing.setTrailingDistanceBps(advancedSpec.trailing().trailingDistanceBps().minorUnits());
      trailing.setMinimumStepBps(advancedSpec.trailing().minimumStepBps().minorUnits());
      SxbCashOrderTicketFactoryAdvancedSpecViewV1T view =
          new SxbCashOrderTicketFactoryAdvancedSpecViewV1T();
      view.setKind(advancedSpec.kind().name());
      view.setHasExpiresAtMoment(advancedSpec.expiresAtMoment() != null);
      if (advancedSpec.expiresAtMoment() != null) {
        view.setExpiresAtMoment(advancedSpec.expiresAtMoment().longValue());
      }
      view.setOcoGroupId(advancedSpec.ocoGroupId());
      view.setTrailing(trailing);
      command.setAdvancedSpec(view);
    }
    SxbOp134CreateCashOrderTicketResultV1T result = new SxbOp134CreateCashOrderTicketResultV1T();
    result.setCommand(command);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.CREATE_CASH_ORDER_TICKET, LiveStatus.CREATED, null, result);
  }

  private static void assertExpectedShape(
      CashOrderTicketFactoryV1.TicketType ticketType,
      OrderSubmissionCommandV1 command,
      long halfUnits) {
    assertEquals(orderType(ticketType), command.orderType(), ticketType.name());
    assertEquals(orderSide(ticketType), command.side(), ticketType.name());
    assertEquals(halfUnits, command.marginLeverage().halfUnits());
    Long expectedLimit = limitPrice(ticketType);
    if (expectedLimit == null) {
      assertFalse(command.limitPrice().isPresent(), ticketType.name());
    } else {
      assertEquals(expectedLimit.longValue(), command.limitPrice().get().raw(), ticketType.name());
    }
    Long expectedTrigger = triggerPrice(ticketType);
    if (expectedTrigger == null) {
      assertFalse(command.triggerPrice().isPresent(), ticketType.name());
    } else {
      assertEquals(
          expectedTrigger.longValue(), command.triggerPrice().get().raw(), ticketType.name());
    }
    Long expectedProtection = protectionBps(ticketType);
    if (expectedProtection == null) {
      assertFalse(command.protectionBps().isPresent(), ticketType.name());
    } else {
      assertEquals(
          expectedProtection.longValue(),
          command.protectionBps().get().minorUnits(),
          ticketType.name());
    }
  }

  private static OrderType orderType(CashOrderTicketFactoryV1.TicketType type) {
    switch (type) {
      case MARKET_BUY:
      case MARKET_SELL:
      case OPEN_SHORT_MARKET:
      case CLOSE_SHORT_MARKET:
        return OrderType.MARKET;
      case LIMIT_BUY:
      case LIMIT_SELL:
      case OPEN_SHORT_LIMIT:
      case CLOSE_SHORT_LIMIT:
        return OrderType.LIMIT;
      case STOP_SELL:
        return OrderType.BASIC_STOP;
      default:
        throw new AssertionError("unexpected ticket type: " + type);
    }
  }

  private static OrderSide orderSide(CashOrderTicketFactoryV1.TicketType type) {
    switch (type) {
      case MARKET_BUY:
      case LIMIT_BUY:
      case CLOSE_SHORT_MARKET:
      case CLOSE_SHORT_LIMIT:
        return OrderSide.BUY;
      case MARKET_SELL:
      case LIMIT_SELL:
      case STOP_SELL:
      case OPEN_SHORT_MARKET:
      case OPEN_SHORT_LIMIT:
        return OrderSide.SELL;
      default:
        throw new AssertionError("unexpected ticket type: " + type);
    }
  }

  private static Long limitPrice(CashOrderTicketFactoryV1.TicketType type) {
    switch (type) {
      case LIMIT_BUY:
      case OPEN_SHORT_LIMIT:
        return Long.valueOf(100_000L);
      case LIMIT_SELL:
      case CLOSE_SHORT_LIMIT:
        return Long.valueOf(101_000L);
      default:
        return null;
    }
  }

  private static Long triggerPrice(CashOrderTicketFactoryV1.TicketType type) {
    return type == CashOrderTicketFactoryV1.TicketType.STOP_SELL ? Long.valueOf(95_000L) : null;
  }

  private static Long protectionBps(CashOrderTicketFactoryV1.TicketType type) {
    return type == CashOrderTicketFactoryV1.TicketType.STOP_SELL ? Long.valueOf(5_000_000L) : null;
  }
}
