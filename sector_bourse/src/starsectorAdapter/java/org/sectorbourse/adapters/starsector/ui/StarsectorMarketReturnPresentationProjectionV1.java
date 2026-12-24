/*
 * 职责：把行情周期收益展示状态和价格转发给无状态 Rust ABI74 typed 操作。
 * 边界：只映射三个原始字段、校验生成结果和暴露不可变 ViewV1，不执行任何收益公式。
 * 失败语义：畸形协议、未知状态或非法字段组合 fail-closed，禁止回退到 Java 或零涨跌。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp074ProjectMarketReturnPresentationRequestV1T;
import sxb.protocol.SxbOp074ProjectMarketReturnPresentationResultV1T;

/** 行情周期收益展示投影的 Starsector Rust 端口。 */
final class StarsectorMarketReturnPresentationProjectionV1 {
  static final StarsectorMarketReturnPresentationProjectionV1 INSTANCE =
      new StarsectorMarketReturnPresentationProjectionV1(
          StarsectorMarketReturnPresentationProjectionV1::invokeTyped);

  private final Function<
          SxbOp074ProjectMarketReturnPresentationRequestV1T,
          SxbOp074ProjectMarketReturnPresentationResultV1T>
      nativeCall;

  StarsectorMarketReturnPresentationProjectionV1(
      Function<
              SxbOp074ProjectMarketReturnPresentationRequestV1T,
              SxbOp074ProjectMarketReturnPresentationResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ViewV1 available(long displayPriceRaw, long referencePriceRaw) {
    return project(displayPriceRaw, OptionalLong.of(referencePriceRaw), StatusV1.AVAILABLE);
  }

  ViewV1 insufficientHistory(long displayPriceRaw) {
    return project(displayPriceRaw, OptionalLong.empty(), StatusV1.INSUFFICIENT_HISTORY);
  }

  ViewV1 historyUnavailable(long displayPriceRaw) {
    return project(displayPriceRaw, OptionalLong.empty(), StatusV1.HISTORY_UNAVAILABLE);
  }

  private ViewV1 project(
      long displayPriceRaw, OptionalLong referencePriceRaw, StatusV1 presentationStatus) {
    SxbOp074ProjectMarketReturnPresentationRequestV1T request =
        new SxbOp074ProjectMarketReturnPresentationRequestV1T();
    request.setDisplayPriceRaw(displayPriceRaw);
    request.setHasReferencePriceRaw(referencePriceRaw.isPresent());
    request.setReferencePriceRaw(referencePriceRaw.orElse(0L));
    request.setPresentationStatus(presentationStatus.name());
    SxbOp074ProjectMarketReturnPresentationResultV1T result;
    try {
      result = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market return presentation native call failed", failure);
    }
    if (result == null) {
      throw new IllegalStateException("market return presentation result is null");
    }
    StatusV1 parsedStatus;
    try {
      parsedStatus = StatusV1.valueOf(result.getPresentationStatus());
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market return presentation status is invalid", failure);
    }
    if (!result.getHasDisplayPriceRaw() || result.getDisplayPriceRaw() <= 0L) {
      throw new IllegalStateException("market return presentation display price is invalid");
    }
    if (parsedStatus == StatusV1.AVAILABLE) {
      if (!result.getHasReferencePriceRaw()
          || result.getReferencePriceRaw() <= 0L
          || !result.getHasChangePpm()) {
        throw new IllegalStateException(
            "available market return presentation payload is inconsistent");
      }
      return ViewV1.available(
          result.getDisplayPriceRaw(), result.getReferencePriceRaw(), result.getChangePpm());
    }
    if (result.getHasReferencePriceRaw() || result.getHasChangePpm()) {
      throw new IllegalStateException(
          "unavailable market return presentation carries a numeric result");
    }
    return ViewV1.unavailable(result.getDisplayPriceRaw(), parsedStatus);
  }

  private static SxbOp074ProjectMarketReturnPresentationResultV1T invokeTyped(
      SxbOp074ProjectMarketReturnPresentationRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_MARKET_RETURN_PRESENTATION,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "market-return-presentation:"
                + request.getDisplayPriceRaw()
                + ":"
                + request.getPresentationStatus());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp074(response);
  }

  /** 收益证据状态；值名与 Rust 投影保持一致。 */
  enum StatusV1 {
    AVAILABLE,
    INSUFFICIENT_HISTORY,
    HISTORY_UNAVAILABLE
  }

  /** Rust 已经计算完成的不可变周期收益展示投影。 */
  static final class ViewV1 {
    private final long displayPriceRaw;
    private final long referencePriceRaw;
    private final StatusV1 status;
    private final long changePpm;

    private ViewV1(long displayPriceRaw, long referencePriceRaw, StatusV1 status, long changePpm) {
      if (displayPriceRaw <= 0L) {
        throw new IllegalStateException("displayPriceRaw must be positive");
      }
      this.displayPriceRaw = displayPriceRaw;
      this.referencePriceRaw = referencePriceRaw;
      this.status = Objects.requireNonNull(status, "status");
      this.changePpm = changePpm;
      if (status == StatusV1.AVAILABLE && referencePriceRaw <= 0L) {
        throw new IllegalStateException("available return requires a positive reference");
      }
    }

    static ViewV1 available(long displayPriceRaw, long referencePriceRaw, long changePpm) {
      return new ViewV1(displayPriceRaw, referencePriceRaw, StatusV1.AVAILABLE, changePpm);
    }

    static ViewV1 unavailable(long displayPriceRaw, StatusV1 status) {
      if (status == StatusV1.AVAILABLE) {
        throw new IllegalStateException("available return requires numeric evidence");
      }
      return new ViewV1(displayPriceRaw, Long.MIN_VALUE, status, Long.MIN_VALUE);
    }

    long displayPriceRaw() {
      return displayPriceRaw;
    }

    long referencePriceRaw() {
      return referencePriceRaw;
    }

    StatusV1 status() {
      return status;
    }

    boolean available() {
      return status == StatusV1.AVAILABLE;
    }

    /** 返回 Rust 已计算并随响应缓存的整数 ppm，缺失证据时拒绝读取。 */
    long changePpm() {
      if (!available()) {
        throw new IllegalStateException("period return evidence is unavailable");
      }
      return changePpm;
    }
  }
}
