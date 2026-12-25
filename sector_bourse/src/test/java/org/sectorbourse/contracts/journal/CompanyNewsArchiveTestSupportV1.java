/*
 * 测试职责：绑定 ABI153 冻结响应替身，供 Java DTO 映射与协议状态测试使用。
 * 边界：只转发测试显式提供的固定响应，不实现排序、去重、分页或哈希计算。
 */
package org.sectorbourse.contracts.journal;

import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveResultV1T;

/** ABI153 公司历史新闻档案的冻结测试传输。 */
final class CompanyNewsArchiveTestSupportV1 {
  private static volatile CompanyNewsArchiveTransportV1.Call responder;

  private CompanyNewsArchiveTestSupportV1() {}

  static void bind() {
    CompanyNewsArchiveTransportV1.bind(
        request -> {
          CompanyNewsArchiveTransportV1.Call current = responder;
          if (current == null) {
            throw new IllegalStateException("company news archive test responder is not set");
          }
          return current.invoke(request);
        });
  }

  static void respondWith(CompanyNewsArchiveTransportV1.Call call) {
    responder = Objects.requireNonNull(call, "call");
  }

  static ResponseEnvelopeV1T projected(SxbOp153ProjectCompanyNewsArchiveResultV1T result) {
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_COMPANY_NEWS_ARCHIVE,
        LiveStatus.PROJECTED,
        null,
        Objects.requireNonNull(result, "result"));
  }

  static ResponseEnvelopeV1T invalid(String diagnosticCode) {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_COMPANY_NEWS_ARCHIVE,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp153ProjectCompanyNewsArchiveResultV1T());
    response.setDiagnosticCode(Objects.requireNonNull(diagnosticCode, "diagnosticCode"));
    return response;
  }
}
