/*
 * 职责：把市场开日和离线重放的基本面锚收敛请求转发给无状态 Rust ABI58。
 * 边界：只构造生成 typed 请求并映射具名结果，不计算收敛公式或解释字符串键。
 * 失败语义：输入或原生语义拒绝抛出 IllegalArgumentException；畸形协议拒绝为
 * IllegalStateException，禁止回退到 Java 算法。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.FundamentalPriceAnchorPortV1;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp058ConvergeFundamentalPriceRequestV1T;
import sxb.protocol.SxbOp058ConvergeFundamentalPriceResultV1T;

/** Starsector 宿主的基本面价格锚 Rust 端口。 */
public final class StarsectorFundamentalPriceAnchorPortV1 implements FundamentalPriceAnchorPortV1 {
  private final Function<SxbOp058ConvergeFundamentalPriceRequestV1T, ResponseEnvelopeV1T>
      nativeCall;

  /** 创建使用生产 typed JNI 边界的基本面锚端口。 */
  public StarsectorFundamentalPriceAnchorPortV1() {
    this(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                LiveOperation.CONVERGE_FUNDAMENTAL_PRICE,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "fundamental-anchor:"
                    + request.getObservedPriceRaw()
                    + ":"
                    + request.getFundamentalPriceRaw()
                    + ":"
                    + (request.getHasConvergencePpm()
                        ? Long.toString(request.getConvergencePpm())
                        : "default")));
  }

  /**
   * 使用显式 typed 原生调用函数创建端口，供不加载 DLL 的协议测试使用。
   *
   * @param nativeCall 接收生成 ABI58 请求并返回生成响应信封
   */
  StarsectorFundamentalPriceAnchorPortV1(
      Function<SxbOp058ConvergeFundamentalPriceRequestV1T, ResponseEnvelopeV1T> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public Price convergeTowardAnchor(Price observedPrice, Price fundamentalPrice) {
    return invoke(observedPrice, fundamentalPrice, null);
  }

  @Override
  public Price converge(Price observedPrice, Price fundamentalPrice, long convergencePpm) {
    return invoke(observedPrice, fundamentalPrice, Long.valueOf(convergencePpm));
  }

  private Price invoke(Price observedPrice, Price fundamentalPrice, Long convergencePpm) {
    Objects.requireNonNull(observedPrice, "observedPrice");
    Objects.requireNonNull(fundamentalPrice, "fundamentalPrice");
    SxbOp058ConvergeFundamentalPriceRequestV1T request =
        new SxbOp058ConvergeFundamentalPriceRequestV1T();
    request.setObservedPriceRaw(observedPrice.raw());
    request.setFundamentalPriceRaw(fundamentalPrice.raw());
    if (convergencePpm != null) {
      request.setHasConvergencePpm(true);
      request.setConvergencePpm(convergencePpm.longValue());
    }
    ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(nativeCall.apply(request), "fundamental anchor response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("fundamental anchor native call failed", failure);
    }
    return mapResponse(response, convergencePpm);
  }

  static Price mapResponse(ResponseEnvelopeV1T response, Long expectedConvergencePpm) {
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.CONVERGED);
    SxbOp058ConvergeFundamentalPriceResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp058(response);
    if (!result.getHasPriceRaw() || !result.getHasAppliedConvergencePpm()) {
      throw new IllegalStateException("fundamental anchor success payload is inconsistent");
    }
    long convergence = result.getAppliedConvergencePpm();
    if (convergence <= 0L
        || convergence > 1_000_000L
        || (expectedConvergencePpm != null && convergence != expectedConvergencePpm.longValue())) {
      throw new IllegalStateException("fundamental anchor applied convergence is invalid");
    }
    try {
      return Price.ofRaw(result.getPriceRaw());
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("fundamental anchor returned invalid price", failure);
    }
  }
}
