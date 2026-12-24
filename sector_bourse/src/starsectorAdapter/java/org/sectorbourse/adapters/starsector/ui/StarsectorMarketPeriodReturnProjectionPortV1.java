/*
 * 职责：把周期收益参考价查询转发给无状态 Rust ABI61 typed 操作。
 * 边界：只映射已提交样本和回看参数，不计算目标窗口、排序或历史回退。
 * 失败语义：Rust 语义拒绝抛出 IllegalArgumentException；畸形协议抛出 IllegalStateException。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.MarketPeriodReferencePricePortV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbMarketPeriodReturnSampleRequestV1T;
import sxb.protocol.SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T;
import sxb.protocol.SxbOp061ProjectMarketPeriodReturnReferenceResultV1T;

/** Starsector UI 的周期收益参考价 Rust 端口。 */
final class StarsectorMarketPeriodReturnProjectionPortV1
    implements MarketPeriodReferencePricePortV1 {
  private final Function<SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T, TypedProjectionV1>
      nativeCall;

  /** 创建使用生产 JNI 边界的端口。 */
  StarsectorMarketPeriodReturnProjectionPortV1() {
    this(StarsectorMarketPeriodReturnProjectionPortV1::invokeTyped);
  }

  /** 使用显式原生调用函数创建端口，供离线协议测试。 */
  StarsectorMarketPeriodReturnProjectionPortV1(
      Function<SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T, TypedProjectionV1>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public OptionalLong referencePriceRaw(
      List<CommittedPriceSampleV1> samples, long currentDayId, int lookbackDays) {
    SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T request =
        request(samples, currentDayId, lookbackDays);
    TypedProjectionV1 response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market period return native call failed", failure);
    }
    return validate(response);
  }

  static SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T request(
      List<CommittedPriceSampleV1> samples, long currentDayId, int lookbackDays) {
    Objects.requireNonNull(samples, "samples");
    SxbMarketPeriodReturnSampleRequestV1T[] values =
        new SxbMarketPeriodReturnSampleRequestV1T[samples.size()];
    for (int index = 0; index < samples.size(); index++) {
      CommittedPriceSampleV1 sample = Objects.requireNonNull(samples.get(index), "sample");
      SxbMarketPeriodReturnSampleRequestV1T target = new SxbMarketPeriodReturnSampleRequestV1T();
      target.setDayId(sample.dayId());
      target.setTick(sample.tick());
      target.setPriceRaw(sample.price().raw());
      values[index] = target;
    }
    SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T request =
        new SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T();
    request.setSamples(values);
    request.setCurrentDayId(currentDayId);
    request.setLookbackDays(lookbackDays);
    return request;
  }

  static OptionalLong validate(TypedProjectionV1 response) {
    if (response == null || response.result == null) {
      throw new IllegalStateException("market period return typed result is null");
    }
    SxbOp061ProjectMarketPeriodReturnReferenceResultV1T result = response.result;
    if (response.status != LiveStatus.AVAILABLE) {
      throw new IllegalStateException("market period return response status is unknown");
    }
    if (!result.getHasReferencePriceRaw()) {
      return OptionalLong.empty();
    }
    if (result.getReferencePriceRaw() <= 0L || result.getReferencePriceRaw() > Price.MAX_RAW) {
      throw new IllegalStateException("market period return price is out of range");
    }
    return OptionalLong.of(result.getReferencePriceRaw());
  }

  private static TypedProjectionV1 invokeTyped(
      SxbOp061ProjectMarketPeriodReturnReferenceRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_MARKET_PERIOD_RETURN_REFERENCE,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "market-period-return:"
                + request.getCurrentDayId()
                + ":"
                + request.getLookbackDays()
                + ":"
                + request.getSamples().length);
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.AVAILABLE);
    return new TypedProjectionV1(
        response.getStatus(), GeneratedLiveOperationBindingsV1.requireResultOp061(response));
  }

  static final class TypedProjectionV1 {
    private final int status;
    private final SxbOp061ProjectMarketPeriodReturnReferenceResultV1T result;

    TypedProjectionV1(int status, SxbOp061ProjectMarketPeriodReturnReferenceResultV1T result) {
      this.status = status;
      this.result = result;
    }
  }
}
