/*
 * 职责：为不持有 live handle 的无状态生产操作提供 typed 小帧/分片调用入口。
 * 边界：只转发生成的请求 DTO 并校验统一响应封装，不解释业务字段或回退到 JSON。
 * 失败语义：握手、传输、上下文、错误契约或响应校验失败均抛出稳定异常。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import sxb.protocol.ResponseEnvelopeV1T;

/** 无状态 typed 协议调用的薄公共入口。 */
public final class LiveRuntimeTypedInvocationV1 {
  private LiveRuntimeTypedInvocationV1() {}

  /** 通过生产 JNI typed 帧传输调用 handle 0 操作。 */
  public static ResponseEnvelopeV1T invoke(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    return invoke(operation, typedBody, origin, logicalKey, 0L);
  }

  /** 通过生产 JNI typed 帧传输调用 handle 0 操作并绑定诊断会话句柄。 */
  public static ResponseEnvelopeV1T invoke(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey,
      long diagnosticSessionHandleId) {
    Objects.requireNonNull(origin, "origin");
    return LiveRuntimeTypedClientV1.invokeStateless(
        operation, typedBody, origin, logicalKey, diagnosticSessionHandleId);
  }

  /** 通过生产 JNI typed 帧传输调用显式原生 handle 上的操作。 */
  public static ResponseEnvelopeV1T invokeWithHandle(
      long handleId,
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    Objects.requireNonNull(origin, "origin");
    return LiveRuntimeTypedClientV1.invokeStatelessWithHandle(
        handleId, operation, typedBody, origin, logicalKey, 0L);
  }
}
