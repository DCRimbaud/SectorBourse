/*
 * 文件职责：保存图表投影 ABI136 的进程级原生调用函数引用。
 * 边界与不变量：只持有一个无状态函数引用，不保存 authority、句柄、游戏对象、缓存或业务结果；
 * 主源码集不依赖适配器包，由原生桥加载路径完成绑定。
 * 失败语义：未绑定时立即失败；绑定空函数抛出 NullPointerException。
 * 线程与生命周期：绑定与读取线程安全；进程退出前保持同一调用函数。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.function.UnaryOperator;

/** 图表投影的无状态原生传输端口。 */
public final class PriceChartProjectionTransportV1 {
  private static volatile UnaryOperator<String> nativeCall;

  private PriceChartProjectionTransportV1() {}

  /**
   * 绑定实际执行 ABI136 的原生调用函数。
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
      throw new IllegalStateException("price chart projection native transport is not bound");
    }
    return call;
  }
}
