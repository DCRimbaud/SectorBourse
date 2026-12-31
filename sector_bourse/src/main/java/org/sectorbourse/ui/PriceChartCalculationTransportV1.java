/*
 * 文件职责：保存图表纯计算 ABI135 的进程级 typed 原生调用函数引用。
 * 边界与不变量：只持有一个无状态函数引用，不保存 authority、句柄、游戏对象或缓存。
 * 失败语义：未绑定时立即失败；绑定空函数抛出 NullPointerException。
 * 线程与生命周期：绑定与读取线程安全；进程退出前保持同一调用函数。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;

/** 图表纯计算的无状态原生传输端口。 */
public final class PriceChartCalculationTransportV1 {
  /** 执行 ABI135 图表纯计算请求的原生调用。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp135CalculatePriceChartRequestV1T request);
  }

  private static volatile Call nativeCall;

  private PriceChartCalculationTransportV1() {}

  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static Call requiredCall() {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("price chart calculation native transport is not bound");
    }
    return call;
  }
}
