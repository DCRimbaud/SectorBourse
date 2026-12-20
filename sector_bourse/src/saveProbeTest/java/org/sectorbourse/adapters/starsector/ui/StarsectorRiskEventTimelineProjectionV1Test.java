/*
 * 职责：验证风险事件时间线端口的 ABI77 请求、DTO 映射和严格响应解析。
 * 边界：使用不可变读快照夹具和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.EventKindV1;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.SeverityV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;

class StarsectorRiskEventTimelineProjectionV1Test {
  private static final String ACCOUNT_ID = "account-a";
  private static final String GENERATION = "0000000001";
  private static final String HASH_A = repeat('a');

  @Test
  void serializesEmptySnapshotAndAcceptsEmptyProjection() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorRiskEventTimelineProjectionV1 projection =
        new StarsectorRiskEventTimelineProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"events\":[],"
                  + "\"diagnosticCode\":null}";
            });

    RiskEventTimelineViewV1 view =
        projection.project(snapshot(Collections.<OrderReadViewV1>emptyList(), null), 20);

    assertTrue(view.isEmpty());
    assertEquals(
        "{\"maximumEvents\":20,\"riskResult\":null,\"markets\":[],\"orderEvents\":[]}",
        captured.get());
    assertEquals(77, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_RISK_EVENT_TIMELINE);
  }

  @Test
  void serializesUnavailableRiskAndMapsRustEvent() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorRiskEventTimelineProjectionV1 projection =
        new StarsectorRiskEventTimelineProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"events\":["
                  + "{\"tick\":0,\"sequence\":0,\"kind\":\"RISK\","
                  + "\"severity\":\"CRITICAL\",\"code\":\"RISK_UNAVAILABLE\","
                  + "\"detail\":\"MISSING_MARK\"}],\"diagnosticCode\":null}";
            });

    RiskEventTimelineViewV1 view =
        projection.project(
            snapshot(
                Collections.<OrderReadViewV1>emptyList(),
                StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK)),
            20);

    assertEquals(
        "{\"maximumEvents\":20,\"riskResult\":{\"available\":false,"
            + "\"reasonCode\":\"MISSING_MARK\",\"asOfTick\":null,\"status\":null,"
            + "\"marginEquityMinorUnits\":null,\"riskBufferMinorUnits\":null,"
            + "\"requiresLiquidation\":null},\"markets\":[],\"orderEvents\":[]}",
        captured.get());
    assertEquals(1, view.events().size());
    assertEquals(EventKindV1.RISK, view.events().get(0).kind());
    assertEquals(SeverityV1.CRITICAL, view.events().get(0).severity());
    assertEquals("RISK_UNAVAILABLE", view.events().get(0).code());
  }

  @Test
  void serializesActiveOrderEventsForRustSorting() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorRiskEventTimelineProjectionV1 projection =
        new StarsectorRiskEventTimelineProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"events\":[],"
                  + "\"diagnosticCode\":null}";
            });

    projection.project(snapshot(Collections.singletonList(orderWithEvents()), null), 2);

    assertEquals(
        "{\"maximumEvents\":2,\"riskResult\":null,\"markets\":[],\"orderEvents\":["
            + "{\"tick\":9,\"sequence\":1,\"toStatus\":\"PARTIALLY_FILLED\","
            + "\"reasonCode\":null,\"orderId\":\"order-a\"},"
            + "{\"tick\":10,\"sequence\":2,\"toStatus\":\"PARTIALLY_FILLED\","
            + "\"reasonCode\":null,\"orderId\":\"order-a\"}]}",
        captured.get());
  }

  @Test
  void exposesRustRejectionAndRejectsMalformedResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorRiskEventTimelineProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"events\":[],"
                    + "\"diagnosticCode\":\"SXB-RISK-TIMELINE-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorRiskEventTimelineProjectionV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorRiskEventTimelineProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"events\":["
                    + "{\"tick\":0,\"sequence\":0,\"kind\":\"UNKNOWN\","
                    + "\"severity\":\"INFO\",\"code\":\"C\",\"detail\":\"D\"}],"
                    + "\"diagnosticCode\":null}"));
  }

  private static TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot(
      List<OrderReadViewV1> orders, StockRiskResultV1 riskResult) {
    CashTradingObservationV1 observation =
        new CashTradingObservationV1(new GenerationId(GENERATION), 0L, 1L, 0L, HASH_A);
    CashTradingAccountReadViewV1 account =
        new CashTradingAccountReadViewV1(
            observation,
            ACCOUNT_ID,
            Money.ofMinorUnits(1_000L),
            Money.ofMinorUnits(1_000L),
            Money.zero(),
            Collections.<CashTradingAccountReadViewV1.PositionV1>emptyList(),
            CashTradingAccountReadViewV1.RealizedPnlV1.unavailable("TEST", "UNAVAILABLE"));
    CashTradingOrderReadViewV1 orderView =
        new CashTradingOrderReadViewV1(
            observation, ACCOUNT_ID, null, null, CashTradingOrderScopeV1.ALL, orders);
    return new TradingRuntimeSessionV1.CommittedSnapshotV1(
        observation,
        "rev-test",
        account,
        orderView,
        Collections.emptyMap(),
        null,
        Collections.emptyMap(),
        Collections.emptyMap(),
        Optional.ofNullable(riskResult),
        Collections.emptyList(),
        0L,
        0L);
  }

  private static OrderReadViewV1 orderWithEvents() {
    GenerationId generation = new GenerationId(GENERATION);
    OrderV2 order =
        new OrderV2(
            ACCOUNT_ID,
            generation,
            "order-a",
            "equity:a",
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(2L),
            Quantity.ofUnits(1L),
            null,
            null,
            null,
            TimeInForce.DAY,
            OrderStatus.PARTIALLY_FILLED,
            null,
            OrderFillPolicy.PARTIAL_CANCEL,
            2L,
            "idem-a",
            8L,
            1L,
            1L,
            null);
    OrderEventV1 first =
        new OrderEventV1(
            "event-1",
            "order-a",
            1L,
            OrderStatus.PENDING_TRIGGER,
            OrderStatus.PARTIALLY_FILLED,
            9L,
            null,
            Money.zero(),
            null,
            null,
            "correlation-a",
            null);
    OrderEventV1 second =
        new OrderEventV1(
            "event-2",
            "order-a",
            2L,
            OrderStatus.PARTIALLY_FILLED,
            OrderStatus.PARTIALLY_FILLED,
            10L,
            null,
            Money.zero(),
            null,
            null,
            "correlation-a",
            null);
    return new OrderReadViewV1(order, null, Arrays.asList(first, second));
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
