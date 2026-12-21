/*
 * 测试职责：验证 ABI134 请求字段保真、严格响应解析、订单 DTO 重建和原生失败关闭。
 * 边界：只用纯协议夹具和假原生调用，不启动 DLL、游戏或存档；不在测试中重算票据业务规则。
 */
package org.sectorbourse.adapters.starsector.trading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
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

/** 现金订单票据 ABI134 适配器的协议测试。 */
class CashOrderTicketFactoryV1Test {
  private static final GenerationId GENERATION = new GenerationId("0000000001");
  private static final Price BID = Price.ofRaw(100_000L);
  private static final Price ASK = Price.ofRaw(101_000L);

  @Test
  void bridgeExposesStatelessAbi134CreateOperation() {
    assertEquals(134, SectorBourseNativeBridge.LIVE_OPERATION_CREATE_CASH_ORDER_TICKET);
  }

  @Test
  void quotedRequestSerializesRawFieldsForEveryTicketType() {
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
      Map<String, Object> root =
          StrictJson.parseObject(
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
                  MarginLeverageV1.ofHalfUnits(7)));

      assertEquals(
          fields(
              "mode",
              "accountId",
              "instrumentId",
              "generationId",
              "marketTick",
              "ticketType",
              "quantityUnits",
              "idempotencyKey",
              "timeInForce",
              "marginLeverageHalfUnits",
              "quote",
              "conditionalPriceRaw",
              "protectionBps",
              "advancedSpec"),
          root.keySet());
      assertEquals("QUOTED", root.get("mode"));
      assertEquals(ticketType.name(), root.get("ticketType"));
      assertEquals(Long.valueOf(17L), root.get("marketTick"));
      assertEquals(Long.valueOf(3L), root.get("quantityUnits"));
      assertEquals(Long.valueOf(7L), root.get("marginLeverageHalfUnits"));
      assertNull(root.get("conditionalPriceRaw"));
      assertNull(root.get("protectionBps"));
      assertNull(root.get("advancedSpec"));
      Map<String, Object> quote = asMap(root.get("quote"));
      assertEquals(
          fields("bidRaw", "askRaw", "stopTriggerDiscountBps", "stopProtectionBps"),
          quote.keySet());
      assertEquals(Long.valueOf(100_000L), quote.get("bidRaw"));
      assertEquals(Long.valueOf(101_000L), quote.get("askRaw"));
      assertEquals(Long.valueOf(10_000_000L), quote.get("stopTriggerDiscountBps"));
      assertEquals(Long.valueOf(3_000_000L), quote.get("stopProtectionBps"));
    }
  }

  @Test
  void customAndAdvancedRequestsPreserveNullableFieldsAndTerms() {
    Map<String, Object> custom =
        StrictJson.parseObject(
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
                null));
    assertNull(custom.get("quote"));
    assertEquals(Long.valueOf(123_456L), custom.get("conditionalPriceRaw"));
    assertNull(custom.get("protectionBps"));
    assertNull(custom.get("advancedSpec"));

    AdvancedOrderSpecV1 advanced =
        AdvancedOrderSpecV1.trailingStop(
            new AdvancedOrderSpecV1.TrailingStopParameters(
                Price.ofRaw(108_000L), RateBps.ofBps(500L), RateBps.ofBps(5L)),
            null,
            null);
    Map<String, Object> advancedRoot =
        StrictJson.parseObject(
            CashOrderTicketFactoryV1.customRequestJson(
                "ADVANCED",
                "account-a",
                "equity:test",
                GENERATION,
                17L,
                CashOrderTicketFactoryV1.TicketType.STOP_SELL,
                4L,
                Price.ofRaw(108_000L),
                RateBps.ofBps(500L),
                TimeInForce.GTC,
                "advanced-trailing",
                MarginLeverageV1.ofHalfUnits(10),
                advanced));
    assertEquals("ADVANCED", advancedRoot.get("mode"));
    assertNull(advancedRoot.get("quote"));
    Map<String, Object> spec = asMap(advancedRoot.get("advancedSpec"));
    assertEquals(fields("kind", "expiresAtMoment", "ocoGroupId", "trailing"), spec.keySet());
    assertEquals("TRAILING_STOP", spec.get("kind"));
    assertNull(spec.get("expiresAtMoment"));
    assertNull(spec.get("ocoGroupId"));
    Map<String, Object> trailing = asMap(spec.get("trailing"));
    assertEquals(
        fields("activationPriceRaw", "trailingDistanceBps", "minimumStepBps"), trailing.keySet());
    assertEquals(Long.valueOf(108_000L), trailing.get("activationPriceRaw"));
    assertEquals(Long.valueOf(5_000_000L), trailing.get("trailingDistanceBps"));
    assertEquals(Long.valueOf(50_000L), trailing.get("minimumStepBps"));
  }

  @Test
  void responseParserReconstructsEveryTicketOrderShapeAndLeverage() {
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
                Price.ofRaw(108_000L), RateBps.ofBps(500L), RateBps.ofBps(5L)),
            null,
            "pair-a");
    OrderSubmissionCommandV1 advancedCommand =
        CashOrderTicketFactoryV1.parseResponse(advancedCreatedResponse(advanced, 10L));
    assertEquals(10, advancedCommand.marginLeverage().halfUnits());
    assertTrue(advancedCommand.advancedSpec().isPresent());
    assertEquals(
        AdvancedOrderSpecV1.Kind.TRAILING_STOP, advancedCommand.advancedSpec().get().kind());
    assertEquals("pair-a", advancedCommand.advancedSpec().get().ocoGroupId());
    assertEquals(
        Long.valueOf(108_000L),
        advancedCommand.advancedSpec().get().trailing().activationPrice().raw());
  }

  @Test
  void executeCallsNativeOnceAndNativeFailureHasNoFallback() {
    AtomicInteger calls = new AtomicInteger();
    AtomicReference<String> captured = new AtomicReference<String>();
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.execute(
            request -> {
              calls.incrementAndGet();
              captured.set(request);
              return createdResponse(CashOrderTicketFactoryV1.TicketType.LIMIT_BUY, 4L, null);
            },
            "{\"probe\":true}");
    assertEquals(1, calls.get());
    assertEquals("{\"probe\":true}", captured.get());
    assertEquals(OrderType.LIMIT, command.orderType());
    assertEquals(Price.ofRaw(100_000L), command.limitPrice().get());

    IllegalStateException linkage =
        assertThrows(
            IllegalStateException.class,
            () ->
                CashOrderTicketFactoryV1.execute(
                    request -> {
                      throw new LinkageError("native library unavailable");
                    },
                    "{}"));
    assertTrue(linkage.getCause() instanceof LinkageError);

    IllegalStateException serviceFailure =
        assertThrows(
            IllegalStateException.class,
            () ->
                CashOrderTicketFactoryV1.execute(
                    request -> {
                      throw new IllegalStateException("bridge failed");
                    },
                    "{}"));
    assertTrue(serviceFailure.getCause() instanceof IllegalStateException);
  }

  @Test
  void rustRejectionBecomesIllegalArgumentAndMalformedResponsesFailClosed() {
    IllegalArgumentException rejected =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                CashOrderTicketFactoryV1.parseResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-ORDER-TICKET-BID-ASK\","
                        + "\"command\":null}"));
    assertEquals("SXB-ORDER-TICKET-BID-ASK", rejected.getMessage());

    assertThrows(IllegalStateException.class, () -> CashOrderTicketFactoryV1.parseResponse(null));
    assertThrows(IllegalStateException.class, () -> CashOrderTicketFactoryV1.parseResponse("{}"));

    Map<String, Object> root =
        StrictJson.parseObject(
            createdResponse(CashOrderTicketFactoryV1.TicketType.MARKET_BUY, 4L, null));
    root.put("extra", Boolean.TRUE);
    assertThrows(
        IllegalStateException.class,
        () -> CashOrderTicketFactoryV1.parseResponse(LiveRuntimeJsonWriteV1.write(root)));

    Map<String, Object> wrongSchema =
        StrictJson.parseObject(
            createdResponse(CashOrderTicketFactoryV1.TicketType.MARKET_BUY, 4L, null));
    wrongSchema.put("schemaVersion", Long.valueOf(2L));
    assertThrows(
        IllegalStateException.class,
        () -> CashOrderTicketFactoryV1.parseResponse(LiveRuntimeJsonWriteV1.write(wrongSchema)));

    Map<String, Object> command =
        asMap(
            StrictJson.parseObject(
                    createdResponse(CashOrderTicketFactoryV1.TicketType.MARKET_BUY, 4L, null))
                .get("command"));
    command.remove("limitPriceRaw");
    Map<String, Object> missingCommandField = new LinkedHashMap<String, Object>();
    missingCommandField.put("schemaVersion", Long.valueOf(1L));
    missingCommandField.put("status", "CREATED");
    missingCommandField.put("diagnosticCode", null);
    missingCommandField.put("command", command);
    assertThrows(
        IllegalStateException.class,
        () ->
            CashOrderTicketFactoryV1.parseResponse(
                LiveRuntimeJsonWriteV1.write(missingCommandField)));
  }

  @Test
  void inconsistentSuccessPayloadsAndAdvancedTermsFailClosed() {
    assertThrows(
        IllegalStateException.class,
        () ->
            CashOrderTicketFactoryV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-ORDER-TICKET-TYPE\","
                    + "\"command\":{}}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            CashOrderTicketFactoryV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"CREATED\","
                    + "\"diagnosticCode\":null,\"command\":null}"));

    Map<String, Object> spec = new LinkedHashMap<String, Object>();
    spec.put("kind", "TRAILING_STOP");
    spec.put("expiresAtMoment", null);
    spec.put("ocoGroupId", null);
    spec.put("trailing", null);
    assertThrows(
        IllegalStateException.class,
        () ->
            CashOrderTicketFactoryV1.parseResponse(
                createdResponse(CashOrderTicketFactoryV1.TicketType.STOP_SELL, 4L, spec)));
  }

  private static String createdResponse(
      CashOrderTicketFactoryV1.TicketType type, long halfUnits, Object advancedSpec) {
    Map<String, Object> command = new LinkedHashMap<String, Object>();
    command.put("accountId", "account-a");
    command.put("instrumentId", "equity:test");
    command.put("orderType", orderType(type).name());
    command.put("side", orderSide(type).name());
    command.put("requestedQuantityUnits", Long.valueOf(3L));
    command.put("limitPriceRaw", nullableLong(limitPrice(type)));
    command.put("triggerPriceRaw", nullableLong(triggerPrice(type)));
    command.put("protectionBps", nullableLong(protectionBps(type)));
    command.put("timeInForce", "GTC");
    command.put("generationId", GENERATION.toString());
    command.put("idempotencyKey", "ticket-1");
    command.put("createdMoment", Long.valueOf(17L));
    command.put("globalSequenceNo", Long.valueOf(0L));
    command.put("advancedSpec", advancedSpec);
    command.put("marginLeverageHalfUnits", Long.valueOf(halfUnits));
    command.put("fillPolicy", "PARTIAL_CANCEL");

    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "CREATED");
    root.put("diagnosticCode", null);
    root.put("command", command);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static String advancedCreatedResponse(AdvancedOrderSpecV1 spec, long halfUnits) {
    Map<String, Object> trailing = new LinkedHashMap<String, Object>();
    trailing.put("activationPriceRaw", Long.valueOf(spec.trailing().activationPrice().raw()));
    trailing.put(
        "trailingDistanceBps", Long.valueOf(spec.trailing().trailingDistanceBps().minorUnits()));
    trailing.put("minimumStepBps", Long.valueOf(spec.trailing().minimumStepBps().minorUnits()));
    Map<String, Object> advanced = new LinkedHashMap<String, Object>();
    advanced.put("kind", spec.kind().name());
    advanced.put("expiresAtMoment", spec.expiresAtMoment());
    advanced.put("ocoGroupId", spec.ocoGroupId());
    advanced.put("trailing", trailing);

    Map<String, Object> command = new LinkedHashMap<String, Object>();
    command.put("accountId", "account-a");
    command.put("instrumentId", "equity:test");
    command.put("orderType", "BASIC_STOP");
    command.put("side", "SELL");
    command.put("requestedQuantityUnits", Long.valueOf(4L));
    command.put("limitPriceRaw", null);
    command.put("triggerPriceRaw", Long.valueOf(108_000L));
    command.put("protectionBps", Long.valueOf(5_000_000L));
    command.put("timeInForce", "GTC");
    command.put("generationId", GENERATION.toString());
    command.put("idempotencyKey", "ticket-1");
    command.put("createdMoment", Long.valueOf(17L));
    command.put("globalSequenceNo", Long.valueOf(0L));
    command.put("advancedSpec", advanced);
    command.put("marginLeverageHalfUnits", Long.valueOf(halfUnits));
    command.put("fillPolicy", "PARTIAL_CANCEL");

    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "CREATED");
    root.put("diagnosticCode", null);
    root.put("command", command);
    return LiveRuntimeJsonWriteV1.write(root);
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
    assertFalse(command.advancedSpec().isPresent(), ticketType.name());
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

  private static Long nullableLong(Long value) {
    return value;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    return (Map<String, Object>) value;
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }
}
