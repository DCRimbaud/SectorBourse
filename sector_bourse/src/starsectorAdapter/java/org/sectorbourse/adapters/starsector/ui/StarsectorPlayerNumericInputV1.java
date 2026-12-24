/*
 * 职责：把玩家数值文本转发给无状态 Rust ABI71 typed 操作，并消费整数或规范定点结果。
 * 边界：只分类输入、映射文本和结果，不用 Java 正则或 BigDecimal 做数值解析。
 * 失败语义：Rust 拒绝或畸形协议均以 IllegalArgumentException/IllegalStateException fail-closed。
 */
package org.sectorbourse.adapters.starsector.ui;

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
import sxb.protocol.SxbOp071ParsePlayerNumericInputRequestV1T;
import sxb.protocol.SxbOp071ParsePlayerNumericInputResultV1T;

/** 玩家数值输入解析的 Starsector Rust 端口。 */
final class StarsectorPlayerNumericInputV1 {
  static final StarsectorPlayerNumericInputV1 INSTANCE =
      new StarsectorPlayerNumericInputV1(StarsectorPlayerNumericInputV1::invokeTyped);

  private final Function<
          SxbOp071ParsePlayerNumericInputRequestV1T, SxbOp071ParsePlayerNumericInputResultV1T>
      nativeCall;

  StarsectorPlayerNumericInputV1(
      Function<SxbOp071ParsePlayerNumericInputRequestV1T, SxbOp071ParsePlayerNumericInputResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  long parseCredits(String text) {
    return parse("CREDITS", Objects.requireNonNull(text, "credits"));
  }

  long parseQuantity(String text) {
    return parse("QUANTITY", Objects.requireNonNull(text, "order quantity"));
  }

  Price parsePrice(String text) {
    long raw = parse("PRICE", Objects.requireNonNull(text, "price"));
    try {
      return Price.ofRaw(raw);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("numeric price response is outside price range", failure);
    }
  }

  int parsePercentBps(String text) {
    long bps = parse("PERCENT_BPS", Objects.requireNonNull(text, "percent"));
    try {
      return Math.toIntExact(bps);
    } catch (ArithmeticException failure) {
      throw new IllegalStateException("numeric percent response exceeds int range", failure);
    }
  }

  private long parse(String kind, String text) {
    SxbOp071ParsePlayerNumericInputRequestV1T request =
        new SxbOp071ParsePlayerNumericInputRequestV1T();
    request.setKind(kind);
    request.setText(text);
    SxbOp071ParsePlayerNumericInputResultV1T result = nativeCall.apply(request);
    if (result == null || !result.getHasLongValue()) {
      throw new IllegalStateException("numeric input parsed payload is inconsistent");
    }
    return result.getLongValue();
  }

  private static SxbOp071ParsePlayerNumericInputResultV1T invokeTyped(
      SxbOp071ParsePlayerNumericInputRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PARSE_PLAYER_NUMERIC_INPUT,
            request,
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "parse-player-numeric:" + request.getKind() + ":" + request.getText());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PARSED);
    return GeneratedLiveOperationBindingsV1.requireResultOp071(response);
  }
}
