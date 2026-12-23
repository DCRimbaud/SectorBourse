/*
 * 职责：把行情观察周期枚举名转发给无状态 Rust ABI142 typed 操作。
 * 边界：只映射枚举名、校验生成结果和映射整数，不执行周/月/季/半年/年窗口或预算公式。
 * 失败语义：畸形协议或未知周期 fail-closed，禁止回退到 Java 预算计算。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp142ProjectMarketPerformancePeriodProfileRequestV1T;
import sxb.protocol.SxbOp142ProjectMarketPerformancePeriodProfileResultV1T;

/** 行情周期历史样本预算的 Starsector Rust 端口。 */
final class StarsectorMarketPerformancePeriodProjectionV1 {
  static final StarsectorMarketPerformancePeriodProjectionV1 INSTANCE =
      new StarsectorMarketPerformancePeriodProjectionV1(
          StarsectorMarketPerformancePeriodProjectionV1::invokeTyped);

  private final Function<
          SxbOp142ProjectMarketPerformancePeriodProfileRequestV1T,
          SxbOp142ProjectMarketPerformancePeriodProfileResultV1T>
      nativeCall;

  StarsectorMarketPerformancePeriodProjectionV1(
      Function<
              SxbOp142ProjectMarketPerformancePeriodProfileRequestV1T,
              SxbOp142ProjectMarketPerformancePeriodProfileResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ProfileV1 profile(MarketPerformancePeriodV1 period) {
    Objects.requireNonNull(period, "period");
    SxbOp142ProjectMarketPerformancePeriodProfileRequestV1T request =
        new SxbOp142ProjectMarketPerformancePeriodProfileRequestV1T();
    request.setPeriod(period.name());
    SxbOp142ProjectMarketPerformancePeriodProfileResultV1T result = nativeCall.apply(request);
    if (result == null
        || !result.getHasLookbackDays()
        || !result.getHasHistorySampleLimit()
        || result.getLookbackDays() <= 0L
        || result.getLookbackDays() > Integer.MAX_VALUE
        || result.getHistorySampleLimit() <= 0L
        || result.getHistorySampleLimit() > Integer.MAX_VALUE
        || result.getLookbackDays() >= result.getHistorySampleLimit()) {
      throw new IllegalStateException("market period projected payload is inconsistent");
    }
    return new ProfileV1(
        Math.toIntExact(result.getLookbackDays()), Math.toIntExact(result.getHistorySampleLimit()));
  }

  private static SxbOp142ProjectMarketPerformancePeriodProfileResultV1T invokeTyped(
      SxbOp142ProjectMarketPerformancePeriodProfileRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "market-performance-period:" + request.getPeriod());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp142(response);
  }

  /** Rust 投影出的周期回看天数与历史样本预算。 */
  static final class ProfileV1 {
    private final int lookbackDays;
    private final int historySampleLimit;

    private ProfileV1(int lookbackDays, int historySampleLimit) {
      if (lookbackDays <= 0 || historySampleLimit <= lookbackDays) {
        throw new IllegalArgumentException("market period profile must preserve window ordering");
      }
      this.lookbackDays = lookbackDays;
      this.historySampleLimit = historySampleLimit;
    }

    int lookbackDays() {
      return lookbackDays;
    }

    int historySampleLimit() {
      return historySampleLimit;
    }
  }
}
