/*
 * 测试职责：为离线 JVM 测试提供 ABI155 的 generation 标识投影替身。
 * 边界：仅位于 test 源集，不进入生产 JAR；其他 ABI155 投影未实现时显式失败。
 */
package org.sectorbourse.contracts.company;

import java.util.Locale;
import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractGenerationIdRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** ABI155 离线测试路由器，当前只覆盖 runtime/结算测试所需的 generation 标识。 */
final class CompanyEconomyEquityContractTestTransportV1 {
  private static final long MAX_VALUE = 9_999_999_999L;
  private static final String INPUT_DIAGNOSTIC = "SXB-COMPANY-ECONOMY-EQUITY-CLOSURE-INPUT";

  private CompanyEconomyEquityContractTestTransportV1() {}

  /** 幂等绑定进程级 ABI155 测试路由。 */
  static synchronized void bindDefault() {
    CompanyEconomyEquityContractProtocolV1.bind(CompanyEconomyEquityContractTestTransportV1::route);
  }

  private static ResponseEnvelopeV1T route(
      SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request) {
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L) {
      return invalid(INPUT_DIAGNOSTIC);
    }
    if (!"GENERATION_ID".equals(request.getKind()) || request.getGenerationId() == null) {
      throw new UnsupportedOperationException(
          "ABI155 test responder missing for kind " + request.getKind());
    }
    try {
      SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T result =
          evaluateGeneration(request.getGenerationId());
      SxbOp155ProjectCompanyEconomyEquityContractsResultV1T body =
          new SxbOp155ProjectCompanyEconomyEquityContractsResultV1T();
      body.setGenerationId(result);
      return GeneratedLiveOperationBindingsV1.response(
          LiveOperation.PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS, LiveStatus.PROJECTED, null, body);
    } catch (RuntimeException failure) {
      return invalid(INPUT_DIAGNOSTIC);
    }
  }

  private static SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T evaluateGeneration(
      SxbCompanyEconomyEquityClosureContractGenerationIdRequestV1T request) {
    String operation = Objects.requireNonNull(request.getOperation(), "operation");
    SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T result =
        new SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T();
    switch (operation) {
      case "PARSE":
        long parsed = parse(request.getValue());
        result.setValue(request.getValue());
        result.setNumericValue(parsed);
        result.setComparison(0);
        return result;
      case "FORMAT":
        long formatted = nativeValue(request.getNumericValue());
        result.setValue(format(formatted));
        result.setNumericValue(formatted);
        result.setComparison(0);
        return result;
      case "NEXT":
        long current = parse(request.getValue());
        if (current >= MAX_VALUE) {
          throw new IllegalArgumentException("terminal generation");
        }
        long next = current + 1L;
        result.setValue(format(next));
        result.setNumericValue(next);
        result.setComparison(0);
        return result;
      case "COMPARE":
        long left = parse(request.getValue());
        long right = parse(request.getOtherValue());
        result.setValue(request.getValue());
        result.setNumericValue(left);
        result.setComparison(Long.compare(left, right));
        return result;
      default:
        throw new IllegalArgumentException("unknown generation operation");
    }
  }

  private static long parse(String value) {
    if (value == null || value.length() != 10) {
      throw new IllegalArgumentException("generation width");
    }
    for (int index = 0; index < value.length(); index++) {
      char digit = value.charAt(index);
      if (digit < '0' || digit > '9') {
        throw new IllegalArgumentException("generation digit");
      }
    }
    return nativeValue(Long.parseLong(value));
  }

  private static long nativeValue(long value) {
    if (value < 0L || value > MAX_VALUE) {
      throw new IllegalArgumentException("generation range");
    }
    return value;
  }

  private static String format(long value) {
    return String.format(Locale.ROOT, "%010d", value);
  }

  private static ResponseEnvelopeV1T invalid(String diagnosticCode) {
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T body =
        new SxbOp155ProjectCompanyEconomyEquityContractsResultV1T();
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS,
            LiveStatus.INVALID_INPUT,
            null,
            body);
    response.setDiagnosticCode(diagnosticCode);
    return response;
  }
}
