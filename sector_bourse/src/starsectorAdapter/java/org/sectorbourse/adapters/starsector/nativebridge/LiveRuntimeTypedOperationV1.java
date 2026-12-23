/*
 * 职责：统一校验无状态生成 typed 操作的信封状态，并把输入校验失败映射为调用方契约异常。
 * 边界：只读取生成 ResponseEnvelopeV1T 的状态与诊断码，不解析业务字段或字符串键。
 * 失败语义：INVALID_INPUT 抛出 IllegalArgumentException；其余非预期状态一律 fail-closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;

/** 无状态 typed 操作的状态边界。 */
public final class LiveRuntimeTypedOperationV1 {
  private LiveRuntimeTypedOperationV1() {}

  /** 要求响应处于给定成功状态之一；错误状态保留 Rust 诊断码。 */
  public static ResponseEnvelopeV1T requireStatus(
      ResponseEnvelopeV1T response, int... expectedStatuses) {
    Objects.requireNonNull(response, "response");
    Objects.requireNonNull(expectedStatuses, "expectedStatuses");
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      throw new IllegalArgumentException(diagnosticCode(response, "SXB-TYPED-INVALID-INPUT"));
    }
    for (int expected : expectedStatuses) {
      if (status == expected) {
        return response;
      }
    }
    throw new IllegalStateException(
        "typed operation returned unexpected status "
            + statusName(status)
            + ": "
            + diagnosticCode(response, "no diagnostic"));
  }

  private static String diagnosticCode(ResponseEnvelopeV1T response, String fallback) {
    String code = response.getDiagnosticCode();
    if (code == null || code.isEmpty()) {
      String diagnostic = response.getDiagnostic();
      return diagnostic == null || diagnostic.isEmpty() ? fallback : diagnostic;
    }
    return code;
  }

  private static String statusName(int status) {
    return status >= 0 && status < LiveStatus.names.length
        ? LiveStatus.names[status]
        : "UNKNOWN(" + status + ")";
  }
}
