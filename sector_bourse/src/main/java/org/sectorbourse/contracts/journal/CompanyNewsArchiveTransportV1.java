/*
 * 职责：保存公司历史新闻档案 ABI153 的进程级无状态 native 传输函数引用。
 * 边界：只持有一个生成请求 DTO 调用函数，不保存 authority、句柄、档案缓存或业务状态。
 * 失败语义：未绑定时立即 fail closed；绑定空函数抛出 NullPointerException。
 */
package org.sectorbourse.contracts.journal;

import java.util.Objects;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveRequestV1T;

/** 公司历史新闻档案排序、分页与规范哈希的无状态原生传输端口。 */
public final class CompanyNewsArchiveTransportV1 {
  /** ABI153 请求调用函数。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp153ProjectCompanyNewsArchiveRequestV1T request);
  }

  private static volatile Call nativeCall;

  private CompanyNewsArchiveTransportV1() {}

  /** 绑定生产 native 传输。 */
  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static ResponseEnvelopeV1T invoke(SxbOp153ProjectCompanyNewsArchiveRequestV1T request) {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("company news archive native transport is not bound");
    }
    return call.invoke(Objects.requireNonNull(request, "request"));
  }
}
