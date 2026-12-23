/*
 * 职责：把持仓平均成本换算请求转发给无状态 Rust ABI68 typed 操作。
 * 边界：只映射两个定点整数、校验生成结果和返回文本，不执行除法、舍入或小数格式化。
 * 失败语义：畸形协议 fail-closed，禁止回退到 Java BigDecimal 公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp068FormatHoldingAverageCostRequestV1T;
import sxb.protocol.SxbOp068FormatHoldingAverageCostResultV1T;

/** 持仓平均成本显示文本的 Starsector Rust 端口。 */
final class StarsectorHoldingPriceDisplayProjectionV1 {
  static final StarsectorHoldingPriceDisplayProjectionV1 INSTANCE =
      new StarsectorHoldingPriceDisplayProjectionV1(
          StarsectorHoldingPriceDisplayProjectionV1::invokeTyped);

  private final Function<
          SxbOp068FormatHoldingAverageCostRequestV1T, SxbOp068FormatHoldingAverageCostResultV1T>
      nativeCall;

  StarsectorHoldingPriceDisplayProjectionV1(
      Function<
              SxbOp068FormatHoldingAverageCostRequestV1T, SxbOp068FormatHoldingAverageCostResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  String averageCostPriceText(long signedCostMinor, long signedUnits) {
    SxbOp068FormatHoldingAverageCostRequestV1T request =
        new SxbOp068FormatHoldingAverageCostRequestV1T();
    request.setSignedCostMinor(signedCostMinor);
    request.setSignedUnits(signedUnits);
    SxbOp068FormatHoldingAverageCostResultV1T result = nativeCall.apply(request);
    if (result == null || result.getText() == null || result.getText().isEmpty()) {
      throw new IllegalStateException("holding price formatted payload is inconsistent");
    }
    return result.getText();
  }

  private static SxbOp068FormatHoldingAverageCostResultV1T invokeTyped(
      SxbOp068FormatHoldingAverageCostRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.FORMAT_HOLDING_AVERAGE_COST,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "holding-average-cost:"
                + request.getSignedCostMinor()
                + ":"
                + request.getSignedUnits());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.FORMATTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp068(response);
  }
}
