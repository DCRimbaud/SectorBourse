/*
 * 职责：保存运行时、结算与账本契约 ABI156 的进程级无状态 native 传输函数引用。
 * 边界：只转发生成式请求 DTO，不保存 authority、句柄、缓存或领域状态。
 * 失败语义：未绑定时立即 fail closed；绑定空函数抛出 NullPointerException。
 */
package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp156ProjectContractClosureRequestV1T;

/** 契约校验与投影的无状态原生传输端口。 */
public final class ContractClosureTransportV1 {
  /** ABI156 请求调用函数。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp156ProjectContractClosureRequestV1T request);
  }

  private static volatile Call nativeCall;

  private ContractClosureTransportV1() {}

  /** 绑定生产 native 传输。 */
  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static ResponseEnvelopeV1T invoke(SxbOp156ProjectContractClosureRequestV1T request) {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("contract closure native transport is not bound");
    }
    return call.invoke(Objects.requireNonNull(request, "request"));
  }
}
