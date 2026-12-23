/*
 * 职责：把已提交库存压力转发给无状态 Rust ABI69，并消费生成的 typed 投影结果。
 * 边界：只映射原始压力、校验生成结果和返回数值，不执行基点除法或符号截断。
 * 失败语义：畸形协议 fail-closed，禁止在本地重新计算冲击投影。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.ImpactState;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp069ProjectPlayerMarketImpactRequestV1T;
import sxb.protocol.SxbOp069ProjectPlayerMarketImpactResultV1T;

/** 玩家库存压力开盘变化投影的 Starsector Rust 端口。 */
public final class StarsectorPlayerMarketImpactProjectionV1 {
  /** 生产原生化实例。 */
  public static final StarsectorPlayerMarketImpactProjectionV1 INSTANCE =
      new StarsectorPlayerMarketImpactProjectionV1(
          StarsectorPlayerMarketImpactProjectionV1::invokeTyped);

  private final Function<
          SxbOp069ProjectPlayerMarketImpactRequestV1T, SxbOp069ProjectPlayerMarketImpactResultV1T>
      nativeCall;

  StarsectorPlayerMarketImpactProjectionV1(
      Function<
              SxbOp069ProjectPlayerMarketImpactRequestV1T,
              SxbOp069ProjectPlayerMarketImpactResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** 返回向零截断后的有符号整基点开盘变化。 */
  public long openPriceMoveBps(ImpactState impactState) {
    return project(impactState).openPriceMoveBps;
  }

  /** 返回不丢失亚基点精度的规范原始冲击单位。 */
  public long openPriceMoveRawBps(ImpactState impactState) {
    return project(impactState).openPriceMoveRawBps;
  }

  private View project(ImpactState impactState) {
    Objects.requireNonNull(impactState, "impactState");
    SxbOp069ProjectPlayerMarketImpactRequestV1T request =
        new SxbOp069ProjectPlayerMarketImpactRequestV1T();
    request.setInventoryPressureBpsMinorUnits(impactState.inventoryPressureBps().minorUnits());
    SxbOp069ProjectPlayerMarketImpactResultV1T result = nativeCall.apply(request);
    if (result == null || !result.getHasOpenPriceMoveRawBps() || !result.getHasOpenPriceMoveBps()) {
      throw new IllegalStateException("market impact projected payload is incomplete");
    }
    return new View(result.getOpenPriceMoveRawBps(), result.getOpenPriceMoveBps());
  }

  private static SxbOp069ProjectPlayerMarketImpactResultV1T invokeTyped(
      SxbOp069ProjectPlayerMarketImpactRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_PLAYER_MARKET_IMPACT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "player-market-impact:" + request.getInventoryPressureBpsMinorUnits());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp069(response);
  }

  static final class View {
    private final long openPriceMoveRawBps;
    private final long openPriceMoveBps;

    private View(long openPriceMoveRawBps, long openPriceMoveBps) {
      this.openPriceMoveRawBps = openPriceMoveRawBps;
      this.openPriceMoveBps = openPriceMoveBps;
    }

    long openPriceMoveRawBps() {
      return openPriceMoveRawBps;
    }

    long openPriceMoveBps() {
      return openPriceMoveBps;
    }
  }
}
