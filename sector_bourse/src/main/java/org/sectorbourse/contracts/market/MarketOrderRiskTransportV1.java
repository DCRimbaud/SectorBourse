/*
 * 职责：保存市场、订单与风险契约 ABI154 的无状态 native 传输，并统一校验响应封装。
 * 边界：只构造 kind 请求、转发生成 DTO 与稳定错误映射，不计算哈希、公式或业务状态。
 * 失败语义：未绑定传输立即 fail closed；INVALID_INPUT 映射为 IllegalArgumentException。
 */
package org.sectorbourse.contracts.market;

import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 市场、订单与风险单源投影的无状态原生端口。 */
public final class MarketOrderRiskTransportV1 {
  /** ABI154 请求调用函数。 */
  @FunctionalInterface
  public interface Call {
    ResponseEnvelopeV1T invoke(SxbOp154ProjectMarketOrderRiskRequestV1T request);
  }

  private static volatile Call nativeCall;

  private MarketOrderRiskTransportV1() {}

  /** 绑定生产 native 传输。 */
  public static void bind(Call call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  /** 构造指定协议投影种类的 ABI154 空请求。 */
  public static SxbOp154ProjectMarketOrderRiskRequestV1T request(String kind) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        new SxbOp154ProjectMarketOrderRiskRequestV1T();
    request.setSchemaVersion(1L);
    request.setKind(Objects.requireNonNull(kind, "kind"));
    request.setBps(0L);
    return request;
  }

  /** 构造携带单个 long 标量的 ABI154 请求。 */
  public static SxbOp154ProjectMarketOrderRiskRequestV1T request(String kind, long value) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request = request(kind);
    request.setBps(value);
    return request;
  }

  /** 调用 ABI154 并映射统一响应状态。 */
  public static SxbOp154ProjectMarketOrderRiskResultV1T project(
      SxbOp154ProjectMarketOrderRiskRequestV1T request) {
    Call call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("market-order-risk native transport is not bound");
    }
    ResponseEnvelopeV1T response = call.invoke(Objects.requireNonNull(request, "request"));
    if (response == null) {
      throw new IllegalStateException("market-order-risk response is missing");
    }
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      throw new IllegalArgumentException(
          diagnostic == null || diagnostic.trim().isEmpty()
              ? "SXB-MARKET-ORDER-RISK-INPUT"
              : diagnostic);
    }
    if (status != LiveStatus.PROJECTED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException(
          "market-order-risk returned unexpected status "
              + LiveStatus.name(status)
              + ": "
              + Objects.toString(response.getDiagnosticCode(), ""));
    }
    return GeneratedLiveOperationBindingsV1.requireResultOp154(response);
  }
}
