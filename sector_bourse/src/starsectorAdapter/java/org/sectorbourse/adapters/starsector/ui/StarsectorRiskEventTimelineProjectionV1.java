/*
 * 职责：把已提交快照的风险/市场/订单原始字段转发给无状态 Rust ABI77 typed 操作。
 * 边界：只映射字段、校验生成结果和构造只读视图，不筛选、不排序、不映射严重度。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java 时间线算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.EventKindV1;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.EventV1;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.SeverityV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp077ProjectRiskEventTimelineRequestV1T;
import sxb.protocol.SxbOp077ProjectRiskEventTimelineResultV1T;
import sxb.protocol.SxbRiskEventTimelineProjectionEventResultV1T;
import sxb.protocol.SxbRiskEventTimelineProjectionMarketRequestV1T;
import sxb.protocol.SxbRiskEventTimelineProjectionOrderEventRequestV1T;
import sxb.protocol.SxbRiskEventTimelineProjectionRiskResultRequestV1T;

/** 风险事件时间线的 Starsector Rust 端口。 */
final class StarsectorRiskEventTimelineProjectionV1 {
  static final StarsectorRiskEventTimelineProjectionV1 INSTANCE =
      new StarsectorRiskEventTimelineProjectionV1(
          StarsectorRiskEventTimelineProjectionV1::invokeTyped);

  private final Function<
          SxbOp077ProjectRiskEventTimelineRequestV1T, SxbOp077ProjectRiskEventTimelineResultV1T>
      nativeCall;

  StarsectorRiskEventTimelineProjectionV1(
      Function<
              SxbOp077ProjectRiskEventTimelineRequestV1T, SxbOp077ProjectRiskEventTimelineResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  RiskEventTimelineViewV1 project(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, int maximumEvents) {
    Objects.requireNonNull(snapshot, "snapshot");
    SxbOp077ProjectRiskEventTimelineResultV1T response;
    try {
      response = nativeCall.apply(request(snapshot, maximumEvents));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("risk event timeline native call failed", failure);
    }
    return validate(response);
  }

  static SxbOp077ProjectRiskEventTimelineRequestV1T request(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, int maximumEvents) {
    SxbRiskEventTimelineProjectionRiskResultRequestV1T risk =
        new SxbRiskEventTimelineProjectionRiskResultRequestV1T();
    Optional<StockRiskResultV1> riskResult = snapshot.riskResult();
    risk.setAvailable(riskResult.isPresent() && riskResult.get().snapshot().isPresent());
    risk.setReasonCode(
        riskResult.flatMap(StockRiskResultV1::reasonCode).map(Enum::name).orElse(null));
    if (riskResult.isPresent() && riskResult.get().snapshot().isPresent()) {
      StockRiskSnapshotV1 value = riskResult.get().snapshot().get();
      risk.setHasAsOfTick(true);
      risk.setAsOfTick(value.asOfTick());
      risk.setStatus(value.status().name());
      risk.setHasMarginEquityMinorUnits(true);
      risk.setMarginEquityMinorUnits(value.marginEquity().minorUnits());
      risk.setHasRiskBufferMinorUnits(true);
      risk.setRiskBufferMinorUnits(value.riskBuffer().minorUnits());
      risk.setHasRequiresLiquidation(true);
      risk.setRequiresLiquidation(value.requiresLiquidation());
    }
    SxbRiskEventTimelineProjectionMarketRequestV1T[] markets =
        new SxbRiskEventTimelineProjectionMarketRequestV1T[snapshot.markets().size()];
    int marketIndex = 0;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : snapshot.markets().entrySet()) {
      FillStagedCommitMarketStateV1 market = Objects.requireNonNull(entry.getValue(), "market");
      SxbRiskEventTimelineProjectionMarketRequestV1T target =
          new SxbRiskEventTimelineProjectionMarketRequestV1T();
      target.setInstrumentId(Objects.requireNonNull(entry.getKey(), "instrumentId"));
      target.setInstrumentStatus(market.instrumentStatus().name());
      target.setAvailability(market.availability().name());
      target.setTick(market.snapshot().tick());
      markets[marketIndex++] = target;
    }
    List<SxbRiskEventTimelineProjectionOrderEventRequestV1T> orderEvents =
        new ArrayList<SxbRiskEventTimelineProjectionOrderEventRequestV1T>();
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      appendOrderEvents(orderEvents, view);
    }
    for (OrderReadViewV1 view : snapshot.terminalOrders()) {
      appendOrderEvents(orderEvents, view);
    }
    SxbOp077ProjectRiskEventTimelineRequestV1T request =
        new SxbOp077ProjectRiskEventTimelineRequestV1T();
    request.setMaximumEvents(maximumEvents);
    request.setRiskResult(risk);
    request.setMarkets(markets);
    request.setOrderEvents(
        orderEvents.toArray(new SxbRiskEventTimelineProjectionOrderEventRequestV1T[0]));
    return request;
  }

  private static void appendOrderEvents(
      List<SxbRiskEventTimelineProjectionOrderEventRequestV1T> orderEvents, OrderReadViewV1 view) {
    OrderReadViewV1 checked = Objects.requireNonNull(view, "orderView");
    for (OrderEventV1 event : checked.events()) {
      OrderEventV1 checkedEvent = Objects.requireNonNull(event, "orderEvent");
      SxbRiskEventTimelineProjectionOrderEventRequestV1T target =
          new SxbRiskEventTimelineProjectionOrderEventRequestV1T();
      target.setTick(checkedEvent.tick());
      target.setSequence(checkedEvent.eventSequence());
      target.setToStatus(checkedEvent.toStatus().name());
      target.setReasonCode(checkedEvent.reasonCode().map(Enum::name).orElse(null));
      target.setOrderId(checkedEvent.orderId());
      orderEvents.add(target);
    }
  }

  static RiskEventTimelineViewV1 validate(SxbOp077ProjectRiskEventTimelineResultV1T response) {
    if (response == null) {
      throw new IllegalStateException("risk event timeline typed result is null");
    }
    SxbRiskEventTimelineProjectionEventResultV1T[] eventsValue = response.getEvents();
    if (eventsValue == null) {
      throw new IllegalStateException("risk event timeline events are missing");
    }
    List<EventV1> events = new ArrayList<EventV1>(eventsValue.length);
    for (SxbRiskEventTimelineProjectionEventResultV1T event : eventsValue) {
      if (event == null
          || event.getTick() < 0L
          || event.getSequence() < 0L
          || event.getKind() == null
          || event.getSeverity() == null
          || event.getCode() == null
          || event.getCode().trim().isEmpty()
          || event.getDetail() == null
          || event.getDetail().trim().isEmpty()) {
        throw new IllegalStateException("risk event timeline event payload is inconsistent");
      }
      EventKindV1 eventKind;
      SeverityV1 eventSeverity;
      try {
        eventKind = EventKindV1.valueOf(event.getKind());
        eventSeverity = SeverityV1.valueOf(event.getSeverity());
      } catch (RuntimeException failure) {
        throw new IllegalStateException("risk event timeline enum is invalid", failure);
      }
      events.add(
          new EventV1(
              event.getTick(),
              event.getSequence(),
              eventKind,
              eventSeverity,
              event.getCode(),
              event.getDetail()));
    }
    return new RiskEventTimelineViewV1(events);
  }

  private static SxbOp077ProjectRiskEventTimelineResultV1T invokeTyped(
      SxbOp077ProjectRiskEventTimelineRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_RISK_EVENT_TIMELINE,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "risk-event-timeline:"
                + request.getMaximumEvents()
                + ":"
                + request.getMarkets().length);
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp077(response);
  }
}
