/*
 * 职责：把已提交持仓批次转发给无状态 Rust ABI67 typed 操作。
 * 边界：只映射批次原始字段、校验生成结果和映射 OptionalLong，不筛选或汇总数量。
 * 失败语义：负批次、数量溢出或畸形响应 fail-closed，不回退到 Java 汇总公式。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCashSellableQuantityLotRequestV1T;
import sxb.protocol.SxbOp067ProjectCashSellableQuantityRequestV1T;
import sxb.protocol.SxbOp067ProjectCashSellableQuantityResultV1T;

/** 现金多头整仓可卖数量的 Starsector Rust 端口。 */
final class StarsectorCashSellableQuantityProjectionV1 {
  static final StarsectorCashSellableQuantityProjectionV1 INSTANCE =
      new StarsectorCashSellableQuantityProjectionV1(
          StarsectorCashSellableQuantityProjectionV1::invokeTyped);

  private final Function<SxbOp067ProjectCashSellableQuantityRequestV1T, TypedProjectionV1>
      nativeCall;

  StarsectorCashSellableQuantityProjectionV1(
      Function<SxbOp067ProjectCashSellableQuantityRequestV1T, TypedProjectionV1> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  OptionalLong sellableLongUnits(
      List<CashTradingAccountReadViewV1.LotV1> positions, String instrumentId) {
    Objects.requireNonNull(positions, "positions");
    SxbCashSellableQuantityLotRequestV1T[] lots =
        new SxbCashSellableQuantityLotRequestV1T[positions.size()];
    for (int index = 0; index < positions.size(); index++) {
      CashTradingAccountReadViewV1.LotV1 lot =
          Objects.requireNonNull(positions.get(index), "positionLot");
      SxbCashSellableQuantityLotRequestV1T target = new SxbCashSellableQuantityLotRequestV1T();
      target.setInstrumentId(lot.instrumentId());
      target.setSignedQuantity(lot.signedQuantityUnits());
      lots[index] = target;
    }
    SxbOp067ProjectCashSellableQuantityRequestV1T request =
        new SxbOp067ProjectCashSellableQuantityRequestV1T();
    request.setInstrumentId(instrumentId);
    request.setPositions(lots);
    TypedProjectionV1 projection = nativeCall.apply(request);
    if (projection == null || projection.result == null) {
      throw new IllegalStateException("cash sellable quantity result is null");
    }
    SxbOp067ProjectCashSellableQuantityResultV1T result = projection.result;
    if (projection.status == LiveStatus.EMPTY) {
      if (result.getHasSellableLongUnits()) {
        throw new IllegalStateException("cash sellable quantity empty payload is inconsistent");
      }
      return OptionalLong.empty();
    }
    if (projection.status != LiveStatus.AVAILABLE
        || !result.getHasSellableLongUnits()
        || result.getSellableLongUnits() <= 0L) {
      throw new IllegalStateException("cash sellable quantity available payload is inconsistent");
    }
    return OptionalLong.of(result.getSellableLongUnits());
  }

  private static TypedProjectionV1 invokeTyped(
      SxbOp067ProjectCashSellableQuantityRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_CASH_SELLABLE_QUANTITY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "cash-sellable-quantity:"
                + Objects.toString(request.getInstrumentId(), "")
                + ":"
                + request.getPositions().length);
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.AVAILABLE, LiveStatus.EMPTY);
    return new TypedProjectionV1(
        response.getStatus(), GeneratedLiveOperationBindingsV1.requireResultOp067(response));
  }

  static final class TypedProjectionV1 {
    private final int status;
    private final SxbOp067ProjectCashSellableQuantityResultV1T result;

    TypedProjectionV1(int status, SxbOp067ProjectCashSellableQuantityResultV1T result) {
      this.status = status;
      this.result = result;
    }
  }
}
