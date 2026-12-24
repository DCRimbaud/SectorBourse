/*
 * 职责：定义生成 typed 操作的薄调用函数，供生产传输和同包/适配器契约测试注入。
 * 边界：只接生成的请求对象，不暴露 JSON、字符串键或手写 schema。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import sxb.protocol.ResponseEnvelopeV1T;

/** 无状态 typed 操作的调用端口。 */
@FunctionalInterface
public interface LiveRuntimeTypedCallV1 {
  /** 执行一个生成 typed 操作并返回已校验的响应封装。 */
  ResponseEnvelopeV1T invoke(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey);

  /** 返回生产 JNI typed 帧调用。 */
  static LiveRuntimeTypedCallV1 nativeCall() {
    return LiveRuntimeTypedInvocationV1::invoke;
  }
}
