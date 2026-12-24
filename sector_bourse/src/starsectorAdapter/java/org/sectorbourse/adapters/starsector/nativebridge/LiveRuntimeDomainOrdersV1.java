/*
 * 职责：编排现金、保证金多空订单预览、提交与撤单的 typed 命令映射。
 * 边界：只做生成 typed DTO 到宿主只读 DTO 的严格映射；业务规则、权威状态与持久化均在 Rust。
 * 线程/生命周期：仅由 LiveRuntimeDomainAdapterV1 的 owner 线程调用，关闭后拒绝新调用。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1.*;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainTypedMappingV1.*;

import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;

final class LiveRuntimeDomainOrdersV1 {
  private final LiveRuntimeDomainAdapterV1 owner;

  LiveRuntimeDomainOrdersV1(LiveRuntimeDomainAdapterV1 owner) {
    this.owner = owner;
  }

  OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    return owner.preview(command, owner.currentSequence()).toDomainPreviewOrThrow();
  }

  /**
   * 在不修改状态的前提下预检一个 fenced 提交。
   *
   * @param command 已验证订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配预检
   */
  OrderPreviewResultV1 preview(OrderSubmissionCommandV1 command, long expectedSequence) {
    return previewWithFinancing(command, expectedSequence, OrderFinancing.CASH);
  }

  /**
   * 在当前权威 sequence 下预检一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @return 强类型领域预览
   */
  OrderPreviewV1 previewMarginLong(OrderSubmissionCommandV1 command) {
    return owner.previewMarginLong(command, owner.currentSequence()).toDomainPreviewOrThrow();
  }

  /**
   * 在显式 sequence fence 下预检一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配预检
   */
  OrderPreviewResultV1 previewMarginLong(OrderSubmissionCommandV1 command, long expectedSequence) {
    return previewWithFinancing(command, expectedSequence, OrderFinancing.MARGIN_LONG);
  }

  /** 在当前权威 sequence 下预览一笔股票空头买入回补。 */
  OrderPreviewResultV1 previewCloseShort(OrderSubmissionCommandV1 command) {
    return owner.previewCloseShort(command, owner.currentSequence());
  }

  /** 在显式 sequence fence 下预览一笔股票空头买入回补。 */
  OrderPreviewResultV1 previewCloseShort(OrderSubmissionCommandV1 command, long expectedSequence) {
    return previewWithFinancing(command, expectedSequence, OrderFinancing.CLOSE_SHORT);
  }

  /** 在当前权威 sequence 下预览一笔股票空头开仓。 */
  StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    return owner.previewOpenShort(command, owner.currentSequence());
  }

  /** 在显式 sequence fence 下预览一笔股票空头开仓。 */
  StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    if (command.side() != OrderSide.SELL) {
      throw new IllegalArgumentException("short preview requires SELL");
    }
    if (command.orderType() != OrderType.MARKET && command.orderType() != OrderType.LIMIT) {
      throw new IllegalArgumentException("short preview accepts MARKET and LIMIT only");
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp021PreviewOpenShortRequestV1T request =
        new sxb.protocol.SxbOp021PreviewOpenShortRequestV1T();
    request.setExpectedGeneration(command.generationId().value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(typedSubmissionCommand(command));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.PREVIEW_OPEN_SHORT,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "order-preview-short:"
                + command.generationId().value()
                + ":"
                + command.idempotencyKey());
    sxb.protocol.SxbOp021PreviewOpenShortResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp021(response);
    owner.requireTypedReadObservation(response, before, "short preview");
    return typedShortPreview(result, command, owner.observation);
  }

  /** 在当前权威 sequence 下提交一笔股票空头开仓委托。 */
  OrderResultV1 submitOpenShort(OrderSubmissionCommandV1 command) {
    return owner.submitOpenShort(command, owner.currentSequence()).toDomainResultOrThrow();
  }

  /** 在显式 sequence fence 下提交一笔股票空头开仓委托。 */
  OrderCommandResultV1 submitOpenShort(OrderSubmissionCommandV1 command, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    if (command.side() != OrderSide.SELL) {
      throw new IllegalArgumentException("short submit requires SELL");
    }
    if (command.orderType() != OrderType.MARKET && command.orderType() != OrderType.LIMIT) {
      throw new IllegalArgumentException("short submit accepts MARKET and LIMIT only");
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp022SubmitOpenShortRequestV1T request =
        new sxb.protocol.SxbOp022SubmitOpenShortRequestV1T();
    request.setExpectedGeneration(command.generationId().value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(typedSubmissionCommand(command));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.SUBMIT_OPEN_SHORT,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "order-submit-short:"
                + command.generationId().value()
                + ":"
                + command.idempotencyKey());
    sxb.protocol.SxbOp022SubmitOpenShortResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp022(response);
    if (response.getObservation() == null) {
      throw envelopeFailure("short submit response observation is missing");
    }
    ObservationV1 next = owner.typedCore.observation();
    requireHandleAndObservation(next);
    OrderCommandResultV1 mapped = typedOrderResult(result.getPayload(), next);
    owner.applyTypedOrderCommandObservation(
        response, mapped, OrderOperation.SUBMIT, command, null, before, next);
    return mapped;
  }

  private OrderPreviewResultV1 previewWithFinancing(
      OrderSubmissionCommandV1 command, long expectedSequence, OrderFinancing financing) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(financing, "financing");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbHandleSubmissionCommandDtoV1T body = typedSubmissionCommand(command);
    sxb.protocol.ResponseEnvelopeV1T response;
    sxb.protocol.SxbOrderPreviewResultV1T payload;
    int operation;
    String logicalKey;
    switch (financing) {
      case CASH:
        {
          sxb.protocol.SxbOp002PreviewRequestV1T request =
              new sxb.protocol.SxbOp002PreviewRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          operation = sxb.protocol.LiveOperation.PREVIEW;
          logicalKey =
              "order-preview:" + command.generationId().value() + ":" + command.idempotencyKey();
          response =
              owner.invokeTyped(
                  operation, request, LiveRuntimeOperationContextV1.Origin.UI_CLICK, logicalKey);
          payload = GeneratedLiveOperationBindingsV1.requireResultOp002(response).getPayload();
          break;
        }
      case MARGIN_LONG:
        {
          sxb.protocol.SxbOp018PreviewMarginLongRequestV1T request =
              new sxb.protocol.SxbOp018PreviewMarginLongRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          operation = sxb.protocol.LiveOperation.PREVIEW_MARGIN_LONG;
          logicalKey =
              "order-preview-margin:"
                  + command.generationId().value()
                  + ":"
                  + command.idempotencyKey();
          response =
              owner.invokeTyped(
                  operation, request, LiveRuntimeOperationContextV1.Origin.UI_CLICK, logicalKey);
          payload = GeneratedLiveOperationBindingsV1.requireResultOp018(response).getPayload();
          break;
        }
      case CLOSE_SHORT:
        {
          sxb.protocol.SxbOp023PreviewCloseShortRequestV1T request =
              new sxb.protocol.SxbOp023PreviewCloseShortRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          operation = sxb.protocol.LiveOperation.PREVIEW_CLOSE_SHORT;
          logicalKey =
              "order-preview-close-short:"
                  + command.generationId().value()
                  + ":"
                  + command.idempotencyKey();
          response =
              owner.invokeTyped(
                  operation, request, LiveRuntimeOperationContextV1.Origin.UI_CLICK, logicalKey);
          payload = GeneratedLiveOperationBindingsV1.requireResultOp023(response).getPayload();
          break;
        }
      default:
        throw new IllegalStateException("unsupported preview financing");
    }
    owner.requireTypedReadObservation(response, before, "order preview");
    return typedPreview(
        payload,
        command,
        owner.observation,
        financing == OrderFinancing.CASH
            ? ReservationKind.OPEN_CASH_BUY
            : financing == OrderFinancing.MARGIN_LONG
                ? ReservationKind.OPEN_MARGIN_LONG
                : ReservationKind.CLOSE_SHORT);
  }

  OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    return owner.submit(command, owner.currentSequence()).toDomainResultOrThrow();
  }

  /**
   * 提交一个 fenced 订单。
   *
   * @param command 已验证订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  OrderCommandResultV1 submit(OrderSubmissionCommandV1 command, long expectedSequence) {
    return submitWithFinancing(command, expectedSequence, OrderFinancing.CASH);
  }

  /**
   * 在当前权威 sequence 下提交一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @return 强类型领域结果
   */
  OrderResultV1 submitMarginLong(OrderSubmissionCommandV1 command) {
    return owner.submitMarginLong(command, owner.currentSequence()).toDomainResultOrThrow();
  }

  /**
   * 在显式 sequence fence 下提交一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  OrderCommandResultV1 submitMarginLong(OrderSubmissionCommandV1 command, long expectedSequence) {
    return submitWithFinancing(command, expectedSequence, OrderFinancing.MARGIN_LONG);
  }

  /** 在当前权威 sequence 下提交一笔股票空头买入回补。 */
  OrderResultV1 submitCloseShort(OrderSubmissionCommandV1 command) {
    return owner.submitCloseShort(command, owner.currentSequence()).toDomainResultOrThrow();
  }

  /** 在显式 sequence fence 下提交一笔股票空头买入回补。 */
  OrderCommandResultV1 submitCloseShort(OrderSubmissionCommandV1 command, long expectedSequence) {
    return submitWithFinancing(command, expectedSequence, OrderFinancing.CLOSE_SHORT);
  }

  private OrderCommandResultV1 submitWithFinancing(
      OrderSubmissionCommandV1 command, long expectedSequence, OrderFinancing financing) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(financing, "financing");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbHandleSubmissionCommandDtoV1T body = typedSubmissionCommand(command);
    sxb.protocol.ResponseEnvelopeV1T response;
    sxb.protocol.SxbOrderCommandResultV1T payload;
    switch (financing) {
      case CASH:
        {
          sxb.protocol.SxbOp003SubmitRequestV1T request =
              new sxb.protocol.SxbOp003SubmitRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          response =
              owner.invokeTyped(
                  sxb.protocol.LiveOperation.SUBMIT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.UI_CLICK,
                  "order-submit:"
                      + command.generationId().value()
                      + ":"
                      + command.idempotencyKey());
          payload = GeneratedLiveOperationBindingsV1.requireResultOp003(response).getPayload();
          break;
        }
      case MARGIN_LONG:
        {
          sxb.protocol.SxbOp019SubmitMarginLongRequestV1T request =
              new sxb.protocol.SxbOp019SubmitMarginLongRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          response =
              owner.invokeTyped(
                  sxb.protocol.LiveOperation.SUBMIT_MARGIN_LONG,
                  request,
                  LiveRuntimeOperationContextV1.Origin.UI_CLICK,
                  "order-submit-margin:"
                      + command.generationId().value()
                      + ":"
                      + command.idempotencyKey());
          payload = GeneratedLiveOperationBindingsV1.requireResultOp019(response).getPayload();
          break;
        }
      case CLOSE_SHORT:
        {
          sxb.protocol.SxbOp024SubmitCloseShortRequestV1T request =
              new sxb.protocol.SxbOp024SubmitCloseShortRequestV1T();
          request.setExpectedGeneration(command.generationId().value());
          request.setExpectedSequence(expectedSequence);
          request.setCommand(body);
          response =
              owner.invokeTyped(
                  sxb.protocol.LiveOperation.SUBMIT_CLOSE_SHORT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.UI_CLICK,
                  "order-submit-close-short:"
                      + command.generationId().value()
                      + ":"
                      + command.idempotencyKey());
          payload = GeneratedLiveOperationBindingsV1.requireResultOp024(response).getPayload();
          break;
        }
      default:
        throw new IllegalStateException("unsupported submit financing");
    }
    if (response.getObservation() == null) {
      throw envelopeFailure("order submit response observation is missing");
    }
    ObservationV1 next = owner.typedCore.observation();
    requireHandleAndObservation(next);
    OrderCommandResultV1 mapped = typedOrderResult(payload, next);
    owner.applyTypedOrderCommandObservation(
        response, mapped, OrderOperation.SUBMIT, command, null, before, next);
    return mapped;
  }

  OrderResultV1 cancel(OrderCancelCommandV1 command) {
    return owner.cancel(command, owner.currentSequence()).toDomainResultOrThrow();
  }

  /**
   * 撤销或过期一个 fenced 订单。
   *
   * @param command 已验证终止命令
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  OrderCommandResultV1 cancel(OrderCancelCommandV1 command, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(command, "command");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp004CancelRequestV1T request = new sxb.protocol.SxbOp004CancelRequestV1T();
    request.setExpectedGeneration(command.generationId().value());
    request.setExpectedSequence(expectedSequence);
    request.setCommand(typedCancelCommand(command));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.CANCEL,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "order-cancel:" + command.generationId().value() + ":" + command.idempotencyKey());
    if (response.getObservation() == null) {
      throw envelopeFailure("order cancel response observation is missing");
    }
    ObservationV1 next = owner.typedCore.observation();
    requireHandleAndObservation(next);
    OrderCommandResultV1 mapped =
        typedOrderResult(
            GeneratedLiveOperationBindingsV1.requireResultOp004(response).getPayload(), next);
    owner.applyTypedOrderCommandObservation(
        response, mapped, OrderOperation.CANCEL, null, command, before, next);
    return mapped;
  }
}
