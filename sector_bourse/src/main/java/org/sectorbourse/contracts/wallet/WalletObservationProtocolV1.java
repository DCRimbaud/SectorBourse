/*
 * 职责：构造 ABI152 typed 请求并校验统一响应封装，供钱包转换与观察 DTO 薄映射复用。
 * 边界：只处理协议字段存在性与稳定错误映射，不计算公式、哈希或业务分类。
 */
package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationRequestV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationResultV1T;

/** ABI152 钱包观察投影的包内协议适配。 */
final class WalletObservationProtocolV1 {
  private WalletObservationProtocolV1() {}

  static SxbOp152ProjectWalletObservationRequestV1T request(String kind) {
    SxbOp152ProjectWalletObservationRequestV1T request =
        new SxbOp152ProjectWalletObservationRequestV1T();
    request.setSchemaVersion(1L);
    request.setKind(Objects.requireNonNull(kind, "kind"));
    request.setGameDate("");
    request.setUnavailableIssue("");
    return request;
  }

  static SxbOp152ProjectWalletObservationResultV1T invoke(
      SxbOp152ProjectWalletObservationRequestV1T request) {
    ResponseEnvelopeV1T response = WalletObservationTransportV1.invoke(request);
    if (response == null) {
      throw new IllegalStateException("wallet observation response is missing");
    }
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      throw new IllegalArgumentException(
          diagnostic == null || diagnostic.trim().isEmpty()
              ? "SXB-WALLET-OBSERVATION-INPUT"
              : diagnostic);
    }
    if (status != LiveStatus.PROJECTED) {
      throw new IllegalStateException(
          "wallet observation returned unexpected status "
              + LiveStatus.name(status)
              + ": "
              + Objects.toString(response.getDiagnosticCode(), ""));
    }
    return GeneratedLiveOperationBindingsV1.requireResultOp152(response);
  }
}
