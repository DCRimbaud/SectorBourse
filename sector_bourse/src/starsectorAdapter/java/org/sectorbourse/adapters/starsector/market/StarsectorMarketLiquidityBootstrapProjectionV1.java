/*
 * 职责：把开盘流动性输入转发给无状态 Rust ABI70，并消费生成的 typed 预算与双边报价。
 * 边界：只映射原始字段、校验生成结果和映射 Price/Result，不执行定点乘除或价差计算。
 * 失败语义：畸形协议 fail-closed，禁止回退到 Java 流动性数学。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp070CalculateMarketLiquidityBootstrapRequestV1T;
import sxb.protocol.SxbOp070CalculateMarketLiquidityBootstrapResultV1T;

/** 开盘日流动性引导数学的 Starsector Rust 端口。 */
final class StarsectorMarketLiquidityBootstrapProjectionV1 {
  static final StarsectorMarketLiquidityBootstrapProjectionV1 INSTANCE =
      new StarsectorMarketLiquidityBootstrapProjectionV1(
          StarsectorMarketLiquidityBootstrapProjectionV1::invokeTyped);

  private final Function<
          SxbOp070CalculateMarketLiquidityBootstrapRequestV1T,
          SxbOp070CalculateMarketLiquidityBootstrapResultV1T>
      nativeCall;

  StarsectorMarketLiquidityBootstrapProjectionV1(
      Function<
              SxbOp070CalculateMarketLiquidityBootstrapRequestV1T,
              SxbOp070CalculateMarketLiquidityBootstrapResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ResultV1 calculate(
      long sharesOutstandingUnits,
      int ticksPerDay,
      Price referencePrice,
      MarketLiquidityPolicyV1 policy) {
    Objects.requireNonNull(referencePrice, "referencePrice");
    Objects.requireNonNull(policy, "policy");
    SxbOp070CalculateMarketLiquidityBootstrapRequestV1T request =
        new SxbOp070CalculateMarketLiquidityBootstrapRequestV1T();
    request.setSharesOutstandingUnits(sharesOutstandingUnits);
    request.setTicksPerDay(ticksPerDay);
    request.setReferencePriceRaw(referencePrice.raw());
    request.setDailyLiquidityRatePpm(policy.dailyLiquidityRate().ppm());
    request.setTotalSpreadRatePpm(policy.totalSpreadRate().ppm());
    request.setMaximumDailyVolumeUnits(policy.maximumDailyVolumeUnits());
    SxbOp070CalculateMarketLiquidityBootstrapResultV1T result = nativeCall.apply(request);
    if (result == null
        || !result.getHasBaseVolumeUnits()
        || !result.getHasTickBudgetUnits()
        || !result.getHasPlayerBudgetUnits()
        || !result.getHasBidPriceRaw()
        || !result.getHasAskPriceRaw()) {
      throw new IllegalStateException("liquidity bootstrap projected payload is incomplete");
    }
    try {
      return new ResultV1(
          result.getBaseVolumeUnits(),
          result.getTickBudgetUnits(),
          result.getPlayerBudgetUnits(),
          Price.ofRaw(result.getBidPriceRaw()),
          Price.ofRaw(result.getAskPriceRaw()));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("liquidity bootstrap returned invalid prices", failure);
    }
  }

  private static SxbOp070CalculateMarketLiquidityBootstrapResultV1T invokeTyped(
      SxbOp070CalculateMarketLiquidityBootstrapRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "market-liquidity-bootstrap:"
                + request.getSharesOutstandingUnits()
                + ":"
                + request.getTicksPerDay());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.CALCULATED);
    return GeneratedLiveOperationBindingsV1.requireResultOp070(response);
  }

  /** 开盘日流动性预算与双边报价的只读视图。 */
  static final class ResultV1 {
    private final long baseVolumeUnits;
    private final long tickBudgetUnits;
    private final long playerBudgetUnits;
    private final Price bid;
    private final Price ask;

    private ResultV1(
        long baseVolumeUnits, long tickBudgetUnits, long playerBudgetUnits, Price bid, Price ask) {
      this.baseVolumeUnits = baseVolumeUnits;
      this.tickBudgetUnits = tickBudgetUnits;
      this.playerBudgetUnits = playerBudgetUnits;
      this.bid = bid;
      this.ask = ask;
    }

    long baseVolumeUnits() {
      return baseVolumeUnits;
    }

    long tickBudgetUnits() {
      return tickBudgetUnits;
    }

    long playerBudgetUnits() {
      return playerBudgetUnits;
    }

    Price bid() {
      return bid;
    }

    Price ask() {
      return ask;
    }
  }
}
