/*
 * 职责：把封闭股票风险快照转发给无状态 Rust ABI66 typed 操作。
 * 边界：只映射已提交快照字段、校验生成结果和映射 Optional<Price>，不计算阈值交点。
 * 失败语义：缺失可用标记、原生失败或畸形响应直接拒绝，禁止在本地估算。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp066EstimateStockLiquidationPriceRequestV1T;
import sxb.protocol.SxbOp066EstimateStockLiquidationPriceResultV1T;
import sxb.protocol.SxbStockLiquidationPricePositionRequestV1T;

/** 股票强平价格估计的 Starsector Rust 端口。 */
final class StarsectorStockRiskLiquidationPriceProjectionV1 {
  static final StarsectorStockRiskLiquidationPriceProjectionV1 INSTANCE =
      new StarsectorStockRiskLiquidationPriceProjectionV1(
          StarsectorStockRiskLiquidationPriceProjectionV1::invokeTyped);

  private final Function<SxbOp066EstimateStockLiquidationPriceRequestV1T, TypedProjectionV1>
      nativeCall;

  StarsectorStockRiskLiquidationPriceProjectionV1(
      Function<SxbOp066EstimateStockLiquidationPriceRequestV1T, TypedProjectionV1> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  Optional<Price> estimate(StockRiskSnapshotV1 snapshot, String instrumentId) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(instrumentId, "instrumentId");
    SxbStockLiquidationPricePositionRequestV1T[] positions =
        new SxbStockLiquidationPricePositionRequestV1T[snapshot.positions().size()];
    for (int index = 0; index < snapshot.positions().size(); index++) {
      StockRiskPositionValuationV1 position = snapshot.positions().get(index);
      Price markPrice =
          position
              .mark()
              .riskExitPrice()
              .orElseThrow(() -> new IllegalArgumentException("available mark lacks price"));
      SxbStockLiquidationPricePositionRequestV1T target =
          new SxbStockLiquidationPricePositionRequestV1T();
      target.setInstrumentId(position.instrumentId());
      target.setIsLong(position.isLong());
      target.setMarkPriceRaw(markPrice.raw());
      target.setRiskNotionalMinorUnits(position.riskNotional().minorUnits());
      target.setLiquidationMarginMinorUnits(position.liquidationMargin().minorUnits());
      positions[index] = target;
    }
    SxbOp066EstimateStockLiquidationPriceRequestV1T request =
        new SxbOp066EstimateStockLiquidationPriceRequestV1T();
    request.setInstrumentId(instrumentId);
    request.setMarginEquityMinorUnits(snapshot.marginEquity().minorUnits());
    request.setLiquidationMarginMinorUnits(snapshot.liquidationMargin().minorUnits());
    request.setRequiresLiquidation(snapshot.requiresLiquidation());
    request.setPositions(positions);
    TypedProjectionV1 projection = nativeCall.apply(request);
    if (projection == null || projection.result == null) {
      throw new IllegalStateException("liquidation price result is null");
    }
    SxbOp066EstimateStockLiquidationPriceResultV1T result = projection.result;
    if (projection.status == LiveStatus.UNAVAILABLE) {
      if (result.getHasEstimatedLiquidationPriceRaw()) {
        throw new IllegalStateException("liquidation price unavailable payload is inconsistent");
      }
      return Optional.empty();
    }
    if (projection.status != LiveStatus.ESTIMATED
        || !result.getHasEstimatedLiquidationPriceRaw()
        || result.getEstimatedLiquidationPriceRaw() <= 0L) {
      throw new IllegalStateException("liquidation price estimated payload is inconsistent");
    }
    try {
      return Optional.of(Price.ofRaw(result.getEstimatedLiquidationPriceRaw()));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("liquidation price response is outside price range", failure);
    }
  }

  private static TypedProjectionV1 invokeTyped(
      SxbOp066EstimateStockLiquidationPriceRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.ESTIMATE_STOCK_LIQUIDATION_PRICE,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "stock-liquidation-price:"
                + request.getInstrumentId()
                + ":"
                + request.getPositions().length);
    LiveRuntimeTypedOperationV1.requireStatus(
        response, LiveStatus.ESTIMATED, LiveStatus.UNAVAILABLE);
    return new TypedProjectionV1(
        response.getStatus(), GeneratedLiveOperationBindingsV1.requireResultOp066(response));
  }

  static final class TypedProjectionV1 {
    private final int status;
    private final SxbOp066EstimateStockLiquidationPriceResultV1T result;

    TypedProjectionV1(int status, SxbOp066EstimateStockLiquidationPriceResultV1T result) {
      this.status = status;
      this.result = result;
    }
  }
}
