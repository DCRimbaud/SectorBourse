/*
 * 职责：编排现金订单 preview、submit、cancel、tick 处理和成交投影。
 * 关键契约：订单与 fill owner 共享变更屏障；不直接发布 ledger，也不绕过订单生命周期。
 * 失败语义：缺失当前报价、fence 不一致或跨 owner 发布失败时返回稳定拒绝或恢复结果。
 */
package org.sectorbourse.application.trading;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.ExecutionPlanResultV1;
import org.sectorbourse.contracts.execution.ExecutionProjectionPortV1;
import org.sectorbourse.contracts.execution.ExecutionProjectionReasonCode;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderRiskPriority;
import org.sectorbourse.contracts.execution.OrderSortKeyV1;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashFillExecutionResultV1;
import org.sectorbourse.contracts.order.CashFillExecutionStatusV1;
import org.sectorbourse.contracts.order.CashMarketQuotePort;
import org.sectorbourse.contracts.order.CashMarketQuoteV1;
import org.sectorbourse.contracts.order.CashOrderLifecyclePort;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCancellationResultV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderObservationCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * Stage 3A 现金交易应用层单入口。
 *
 * <p>服务解析已提交市场报价，把订单修改委托给生命周期端口，再使用纯执行投影与窄现金成交端口。 它绝不直接修改订单或预占状态，也绝不在订单侧发布路径之外独立发布 ledger
 * transaction。
 */
public final class CashTradingApplicationService {
  /** 当前纯现金订单切片的零 impact 策略。 */
  private static final RateBps ZERO_IMPACT = RateBps.ofMinorUnits(0L);

  /** 现金订单生命周期端口。 */
  private final CashOrderLifecyclePort orders;

  /** 已提交报价来源。 */
  private final CashMarketQuotePort quotes;

  /** 纯执行投影端口。 */
  private final ExecutionProjectionPortV1 projection;

  /**
   * 创建 Stage 3A 应用服务。
   *
   * @param mutationBarrier 订单与 fill owner 共享的聚合屏障
   * @param orders 现金订单生命周期端口
   * @param quotes 已提交报价来源
   * @param projection 纯执行投影端口
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 订单或 fill 端口使用其他屏障时抛出
   */
  public CashTradingApplicationService(
      MutationBarrierV1 mutationBarrier,
      CashOrderLifecyclePort orders,
      CashMarketQuotePort quotes,
      ExecutionProjectionPortV1 projection) {
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.orders = Objects.requireNonNull(orders, "orders");
    this.quotes = Objects.requireNonNull(quotes, "quotes");
    this.projection = Objects.requireNonNull(projection, "projection");
    if (orders.mutationBarrier() != mutationBarrier) {
      throw new IllegalArgumentException("order port must share the application barrier");
    }
  }

  /**
   * 使用已提交报价预检一个现金订单。
   *
   * @param command 客户端订单意图
   * @return available 或 rejected 预检结果
   */
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    if (command == null) {
      return new OrderPreviewV1(false, null, OrderReasonCode.INVALID_COMMAND);
    }
    CashMarketQuoteV1 quote = quote(command.instrumentId(), command.createdMoment());
    return quote == null
        ? new OrderPreviewV1(false, null, OrderReasonCode.INVALID_COMMAND)
        : orders.preview(command, quote);
  }

  /**
   * 使用已提交报价提交一个现金订单。
   *
   * @param command 客户端订单意图
   * @return accepted、replayed 或 rejected 结果
   */
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    if (command == null) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    CashMarketQuoteV1 quote = quote(command.instrumentId(), command.createdMoment());
    return quote == null
        ? OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND)
        : orders.submit(command, quote);
  }

  /**
   * 撤销一个未终止订单并释放其预占。
   *
   * @param command 带乐观并发检查的终止命令
   * @return cancelled、replayed 或 rejected 结果
   */
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    return orders.cancel(command);
  }

  /**
   * 针对一个已提交现金市场 tick 处理一个订单。
   *
   * @param command 具有确定性 tick 与 fill 身份 fence 的命令
   * @return updated、cancelled、replayed 或 rejected 结果
   */
  public OrderResultV1 processTick(CashTradingTickCommandV1 command) {
    if (command == null) {
      return OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    Optional<OrderResultV1> replay = orders.replayTick(command);
    if (replay.isPresent()) {
      return replay.get();
    }
    Optional<OrderReadViewV1> optionalView = orders.read(command.accountId(), command.orderId());
    if (!optionalView.isPresent()) {
      return OrderResultV1.rejected(OrderReasonCode.ORDER_NOT_FOUND);
    }
    OrderReadViewV1 view = optionalView.get();
    OrderV2 order = view.order();
    if (!order.generationId().equals(command.generationId())) {
      return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
    }
    if (order.version() != command.expectedOrderVersion()) {
      return OrderResultV1.rejected(OrderReasonCode.STALE_VERSION);
    }
    if (order.status().isTerminal()) {
      return OrderResultV1.rejected(OrderReasonCode.TERMINAL_ORDER);
    }
    boolean dayExpiry =
        command.dayTickFence() == ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY
            && order.timeInForce() == TimeInForce.DAY;
    CashMarketQuoteV1 quote = quote(order.instrumentId(), command.tick());
    if (quote == null) {
      return dayExpiry
          ? expireAtDayEnd(order, command)
          : OrderResultV1.rejected(OrderReasonCode.INVALID_COMMAND);
    }
    if (dayExpiry
        && (quote.instrumentStatus() != InstrumentStatus.ACTIVE
            || quote.availability() != InstrumentAvailability.TRADABLE)) {
      return expireAtDayEnd(order, command);
    }
    if (quote.instrumentStatus() == InstrumentStatus.DELIST_PENDING) {
      List<OrderCancellationResultV1> cancellationResults =
          orders.cancelAllForInstrument(
              order.instrumentId(),
              command.generationId(),
              command.tick(),
              command.globalSequenceNo());
      for (OrderCancellationResultV1 attributed : cancellationResults) {
        if (attributed.orderId().equals(order.orderId())) {
          OrderResultV1 cancellation = attributed.result();
          return cancellation.status() == OrderCommandStatusV1.CANCELLED
                  && cancellation.orderView().isPresent()
                  && cancellation.orderView().get().order().status() == OrderStatus.CANCELLED
              ? cancellation
              : cancellation.status() == OrderCommandStatusV1.RECOVERY_REQUIRED
                  ? cancellation
                  : OrderResultV1.rejected(
                      cancellation.reasonCode().orElse(OrderReasonCode.INSTRUMENT_DELISTED));
        }
      }
      Optional<OrderReadViewV1> current = orders.read(command.accountId(), command.orderId());
      return current.isPresent() && current.get().order().status() == OrderStatus.CANCELLED
          ? new OrderResultV1(
              OrderCommandStatusV1.CANCELLED, current.get(), OrderReasonCode.INSTRUMENT_DELISTED)
          : OrderResultV1.rejected(OrderReasonCode.INSTRUMENT_NOT_TRADABLE);
    }
    if (quote.instrumentStatus() == InstrumentStatus.SUSPENDED) {
      if (order.status() == OrderStatus.SUSPENDED) {
        return new OrderResultV1(
            OrderCommandStatusV1.REPLAYED, view, OrderReasonCode.INSTRUMENT_SUSPENDED);
      }
      return orders.observe(
          new OrderObservationCommandV1(
              order.accountId(),
              order.orderId(),
              order.version(),
              command.generationId(),
              OrderStatus.SUSPENDED,
              OrderReasonCode.INSTRUMENT_SUSPENDED,
              command.tick(),
              "suspend-" + order.orderId() + "-" + command.tick(),
              command.marketBaseSnapshotHash(),
              command.globalSequenceNo()));
    }
    if (quote.instrumentStatus() != InstrumentStatus.ACTIVE
        || quote.availability() != InstrumentAvailability.TRADABLE) {
      return OrderResultV1.rejected(OrderReasonCode.INSTRUMENT_NOT_TRADABLE);
    }

    ExecutionIntentV1 intent = intent(order, command, quote);
    ExecutionPlanResultV1 plan =
        projection.plan(
            intent,
            command.tick(),
            command.dayTickFence(),
            command.tickBudgetRemaining(),
            command.dayBudgetRemaining(),
            command.lotSize(),
            quote.referencePrice(),
            quote.executablePrice(),
            ZERO_IMPACT,
            ZERO_IMPACT,
            ZERO_IMPACT,
            command.participantLiquidityInputHash(),
            command.marketBaseSnapshotHash());

    if (!plan.proposal().isPresent()) {
      if (dayExpiry) {
        return expireAtDayEnd(order, command);
      }
      return observeWait(order, command, plan.reasonCode());
    }

    CashFillExecutionCommandV1 fill =
        new CashFillExecutionCommandV1(
            order.accountId(),
            order.orderId(),
            order.version(),
            command.generationId(),
            command.expectedLedgerVersion(),
            plan.proposal().get(),
            command.tick(),
            command.transactionId(),
            command.transactionIdempotencyKey(),
            command.fillId(),
            view.reservation().isPresent()
                ? view.reservation().get().riskPolicyId()
                : "reservation-policy-missing",
            view.reservation().isPresent()
                ? view.reservation().get().riskPolicyHash()
                : "0000000000000000000000000000000000000000000000000000000000000000",
            command.marketBaseSnapshotHash(),
            dayExpiry,
            plan.remainderInstruction().orElse(null),
            command.globalSequenceNo());
    CashFillExecutionResultV1 result = orders.executePlannedFill(fill, quote, command);
    if (result.status() == CashFillExecutionStatusV1.COMMITTED
        || result.status() == CashFillExecutionStatusV1.REPLAYED) {
      return new OrderResultV1(
          result.status() == CashFillExecutionStatusV1.REPLAYED
              ? OrderCommandStatusV1.REPLAYED
              : OrderCommandStatusV1.UPDATED,
          result.orderView().get(),
          result.reasonCode().orElse(null));
    }
    if (result.status() == CashFillExecutionStatusV1.RECOVERY_REQUIRED) {
      return OrderResultV1.recoveryRequired(
          result.reasonCode().orElse(OrderReasonCode.RECOVERY_REQUIRED),
          result.recoveryEvidence().orElse("fill=rollback-unknown"));
    }
    return OrderResultV1.rejected(result.reasonCode().orElse(OrderReasonCode.FILL_REJECTED));
  }

  /** 解析一条报价，同时避免 contracts 依赖 runtime 类型。 */
  private CashMarketQuoteV1 quote(String instrumentId, long tick) {
    try {
      return quotes.quote(instrumentId, tick);
    } catch (RuntimeException exception) {
      return null;
    }
  }

  /** 将一条持久订单映射为纯执行意图。 */
  private static ExecutionIntentV1 intent(
      OrderV2 order, CashTradingTickCommandV1 command, CashMarketQuoteV1 quote) {
    return new ExecutionIntentV1(
        order.orderId(),
        order.orderId(),
        command.generationId(),
        order.instrumentId(),
        order.side(),
        order.remainingQuantity(),
        order.orderType(),
        OrderFillPolicy.PARTIAL_CANCEL,
        order.limitPrice().orElse(null),
        order.triggerPrice().orElse(null),
        order.protectionBps().orElse(null),
        new OrderSortKeyV1(
            OrderRiskPriority.NORMAL,
            quote.executablePrice(),
            order.createdMoment(),
            order.sequenceNo(),
            order.orderId()));
  }

  /** 应用一次未终止订单的 wait、protection 或 trigger observation。 */
  private OrderResultV1 observeWait(
      OrderV2 order, CashTradingTickCommandV1 command, ExecutionProjectionReasonCode reason) {
    OrderStatus target;
    OrderReasonCode reasonCode;
    if (reason == ExecutionProjectionReasonCode.PENDING_TRIGGER) {
      target = OrderStatus.PENDING_TRIGGER;
      reasonCode = OrderReasonCode.PENDING_TRIGGER;
    } else if (reason == ExecutionProjectionReasonCode.PENDING_PROTECTION) {
      target = OrderStatus.PENDING_PROTECTION;
      reasonCode = OrderReasonCode.PENDING_PROTECTION;
    } else {
      target = OrderStatus.ACTIVE;
      reasonCode = OrderReasonCode.LIQUIDITY_STALL;
    }
    return orders.observe(
        new OrderObservationCommandV1(
            order.accountId(),
            order.orderId(),
            order.version(),
            command.generationId(),
            target,
            reasonCode,
            command.tick(),
            "tick-" + order.orderId() + "-" + command.tick(),
            command.marketBaseSnapshotHash(),
            command.globalSequenceNo()));
  }

  /** 日终使 DAY 订单过期并释放其预占。 */
  private OrderResultV1 expireAtDayEnd(OrderV2 order, CashTradingTickCommandV1 command) {
    return orders.cancel(
        new OrderCancelCommandV1(
            order.accountId(),
            order.orderId(),
            order.version(),
            OrderStatus.EXPIRED,
            OrderReasonCode.DAY_EXPIRED,
            command.tick(),
            command.generationId(),
            "expire-" + order.orderId() + "-" + command.dayId(),
            command.globalSequenceNo()));
  }
}
