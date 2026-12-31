/*
 * 文件职责：保存参与者市场日初 bootstrap ABI137 的进程级原生调用入口。
 * 边界与不变量：只持有无状态请求/响应函数；服务本身不持有句柄、缓存、游戏对象或业务状态。
 * 失败语义：未绑定或绑定空值立即失败。
 * 线程与生命周期：绑定与读取线程安全，进程级共享当前无状态调用函数。
 */
package org.sectorbourse.modules.participant;

import java.util.Objects;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp137BootstrapParticipantMarketDayRequestV1T;

/** 参与者市场日初 bootstrap 的无状态原生传输端口。 */
public final class ParticipantMarketBootstrapTransportV1 {
  /** 执行 ABI137 参与者市场日初引导请求的原生调用。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp137BootstrapParticipantMarketDayRequestV1T request);
  }

  private static volatile Call nativeCall;

  private ParticipantMarketBootstrapTransportV1() {}

  /** 绑定实际执行 ABI137 的原生调用函数。 */
  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static Call requiredCall() {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("participant market bootstrap native transport is not bound");
    }
    return call;
  }

  /** 在调用现场解析当前进程绑定，供无参服务延迟到真实请求时失败关闭。 */
  static ResponseEnvelopeV1T invokeRequired(
      SxbOp137BootstrapParticipantMarketDayRequestV1T request) {
    return requiredCall().invoke(request);
  }
}
