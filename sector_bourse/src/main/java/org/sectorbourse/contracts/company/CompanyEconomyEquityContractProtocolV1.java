/*
 * 职责：保存 ABI155 域契约收口投影的进程级无状态 native 传输并构造统一请求。
 * 边界：只转发生成型请求 DTO、校验状态并返回生成结果；不计算哈希、排序或业务校验。
 * 失败语义：未绑定立即失败；INVALID_INPUT 映射为 IllegalArgumentException，其余异常状态失败关闭。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 公司、经济、股权与持久化域契约的 ABI155 薄传输。 */
public final class CompanyEconomyEquityContractProtocolV1 {
  /** ABI155 请求调用函数。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request);
  }

  private static volatile Call nativeCall;

  private CompanyEconomyEquityContractProtocolV1() {}

  /** 绑定生产或测试 native 传输。 */
  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  /** 创建仅携带 schema 版本与契约种类的空请求。 */
  public static SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request(String kind) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        new SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T();
    request.setSchemaVersion(1L);
    request.setKind(Objects.requireNonNull(kind, "kind"));
    return request;
  }

  /** 调用 ABI155 并严格映射统一响应。 */
  public static SxbOp155ProjectCompanyEconomyEquityContractsResultV1T project(
      SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request) {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("company economy equity contract transport is not bound");
    }
    ResponseEnvelopeV1T response = call.invoke(Objects.requireNonNull(request, "request"));
    if (response == null) {
      throw new IllegalStateException("company economy equity contract response is missing");
    }
    int status = response.getStatus();
    String diagnostic = response.getDiagnosticCode();
    if (status == LiveStatus.INVALID_INPUT) {
      throw new IllegalArgumentException(
          diagnostic == null || diagnostic.trim().isEmpty()
              ? "SXB-COMPANY-ECONOMY-EQUITY-CLOSURE-INPUT"
              : diagnostic);
    }
    if (status != LiveStatus.PROJECTED || diagnostic != null) {
      throw new IllegalStateException(
          "company economy equity contract returned unexpected status "
              + LiveStatus.name(status)
              + ": "
              + Objects.toString(diagnostic, ""));
    }
    return GeneratedLiveOperationBindingsV1.requireResultOp155(response);
  }
}
