/*
 * 文件职责：保存钱包观察 ABI152 的进程级无状态 native 传输函数引用。
 * 边界与不变量：只持有一个生成请求 DTO 调用函数，不保存 authority、句柄或业务缓存。
 * 失败语义：未绑定时立即 fail closed；绑定空函数抛出 NullPointerException。
 */
package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationRequestV1T;

/** 钱包 binary32 转换与观察哈希的无状态原生传输端口。 */
public final class WalletObservationTransportV1 {
  /** ABI152 请求调用函数。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp152ProjectWalletObservationRequestV1T request);
  }

  private static volatile Call nativeCall;

  private WalletObservationTransportV1() {}

  /** 绑定生产 native 传输。 */
  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static ResponseEnvelopeV1T invoke(SxbOp152ProjectWalletObservationRequestV1T request) {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("wallet observation native transport is not bound");
    }
    return call.invoke(Objects.requireNonNull(request, "request"));
  }
}
