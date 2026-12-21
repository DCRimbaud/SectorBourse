/*
 * 文件职责：保存图表纯计算 ABI135 的进程级原生调用函数引用。
 * 边界与不变量：只持有一个无状态函数引用，不保存 authority、句柄、游戏对象、缓存或业务结果；
 * 调用按 volatile 读取，绑定由原生桥加载路径完成，不形成 src/main 对适配器包的物理依赖。
 * 失败语义：未绑定时立即失败；绑定空函数或传入空请求都抛出 NullPointerException。
 * 线程与生命周期：绑定与读取线程安全；进程退出前保持同一调用函数，不跨战役保存业务状态。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.function.UnaryOperator;

/** 图表纯计算的无状态原生传输端口。 */
public final class PriceChartCalculationTransportV1 {
  private static volatile UnaryOperator<String> nativeCall;

  private PriceChartCalculationTransportV1() {}

  /**
   * 绑定实际执行 ABI135 的原生调用函数。
   *
   * @param call 接受严格 JSON 请求并返回严格 JSON 响应的无状态函数
   * @throws NullPointerException {@code call} 为 {@code null} 时抛出
   */
  public static void bind(UnaryOperator<String> call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static UnaryOperator<String> requiredCall() {
    UnaryOperator<String> call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("price chart calculation native transport is not bound");
    }
    return call;
  }
}
