/*
 * 职责：把市场开日参考价与基点价差转发给无状态 Rust ABI104，并映射生成 typed bid/ask。
 * 边界：只构造数值请求、校验具名结果并映射正价格，不计算半价差或报价公式。
 * 失败语义：畸形协议、非法价格或 Rust 拒绝全部 fail closed，禁止回退到 Java 公式。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp104CalculateMarketDayOpenQuoteRequestV1T;
import sxb.protocol.SxbOp104CalculateMarketDayOpenQuoteResultV1T;

/** 市场开日双边报价的 Starsector Rust 端口。 */
public final class StarsectorMarketDayOpenQuotePortV1 {
  /** 生产原生化实例。 */
  public static final StarsectorMarketDayOpenQuotePortV1 INSTANCE =
      new StarsectorMarketDayOpenQuotePortV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.CALCULATE_MARKET_DAY_OPEN_QUOTE,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "market-day-open-quote:"
                      + request.getReferencePriceRaw()
                      + ":"
                      + request.getSpreadBps()));

  private final Function<SxbOp104CalculateMarketDayOpenQuoteRequestV1T, ResponseEnvelopeV1T>
      nativeCall;

  /**
   * 使用显式 typed 原生调用函数创建端口，供不加载 DLL 的协议测试使用。
   *
   * @param nativeCall 接收生成 ABI104 请求并返回生成响应信封
   */
  StarsectorMarketDayOpenQuotePortV1(
      Function<SxbOp104CalculateMarketDayOpenQuoteRequestV1T, ResponseEnvelopeV1T> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /**
   * 计算给定参考价和基点价差的双边报价。
   *
   * @param referencePrice 规范正参考价
   * @param spreadBps 市场价差基点
   * @return bid/ask 规范正价格
   */
  public Quote quote(Price referencePrice, long spreadBps) {
    Objects.requireNonNull(referencePrice, "referencePrice");
    SxbOp104CalculateMarketDayOpenQuoteRequestV1T request =
        new SxbOp104CalculateMarketDayOpenQuoteRequestV1T();
    request.setReferencePriceRaw(referencePrice.raw());
    request.setSpreadBps(spreadBps);
    ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(nativeCall.apply(request), "market day-open quote response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market day-open quote native call failed", failure);
    }
    return mapResponse(response);
  }

  static Quote mapResponse(ResponseEnvelopeV1T response) {
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.CALCULATED);
    SxbOp104CalculateMarketDayOpenQuoteResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp104(response);
    if (!result.getHasBidPriceRaw() || !result.getHasAskPriceRaw()) {
      throw new IllegalStateException("market day-open quote success payload is inconsistent");
    }
    try {
      Price bid = Price.ofRaw(result.getBidPriceRaw());
      Price ask = Price.ofRaw(result.getAskPriceRaw());
      if (bid.compareTo(ask) > 0) {
        throw new IllegalStateException("market day-open quote returned bid above ask");
      }
      return new Quote(bid, ask);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("market day-open quote returned invalid prices", failure);
    }
  }

  /** 市场开日双边报价的只读视图。 */
  public static final class Quote {
    private final Price bid;
    private final Price ask;

    private Quote(Price bid, Price ask) {
      this.bid = bid;
      this.ask = ask;
    }

    /** 返回 bid 价格。 */
    public Price bid() {
      return bid;
    }

    /** 返回 ask 价格。 */
    public Price ask() {
      return ask;
    }
  }
}
