/*
 * 测试职责：为离线 JVM 测试提供 ABI155 的 generation 标识与公司目录投影替身。
 * 边界：仅位于 test 源集，不进入生产 JAR；只模拟测试依赖的唯一键校验与字段传递，
 * 其他 ABI155 投影未实现时显式失败，相关业务校验仍以 Rust ABI155 为权威。
 */
package org.sectorbourse.contracts.company;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.market.MarketOrderRiskTransportV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractGenerationIdRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** ABI155 离线测试路由器，覆盖 runtime/结算测试所需的 generation 标识与公司目录。 */
final class CompanyEconomyEquityContractTestTransportV1 {
  private static final long MAX_VALUE = 9_999_999_999L;
  private static final String INPUT_DIAGNOSTIC = "SXB-COMPANY-ECONOMY-EQUITY-CLOSURE-INPUT";

  private CompanyEconomyEquityContractTestTransportV1() {}

  /** 幂等绑定进程级 ABI155 测试路由。 */
  static synchronized void bindDefault() {
    String nativeLibrary = System.getProperty("sxb.testNativeLibrary", "").trim();
    if (!nativeLibrary.isEmpty()) {
      bindNativeProjectionBridge();
      return;
    }
    CompanyEconomyEquityContractProtocolV1.bind(CompanyEconomyEquityContractTestTransportV1::route);
  }

  /**
   * 在 Gradle 测试 JVM 中把 ABI154/155 请求转发给 release Rust DLL。
   *
   * <p>这里使用反射隔离测试桥类，使 uiFrameworkTest/saveProbeTest 无需携带同名测试实现， 同时让普通 JVM 测试直接验证真实 Rust 投影，而不是在
   * Java 测试里复制哈希与校验算法。
   */
  private static void bindNativeProjectionBridge() {
    final Method invokeStateless;
    try {
      Class<?> bridge =
          Class.forName(
              "org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge");
      invokeStateless = bridge.getMethod("invokeStateless", Integer.TYPE, Object.class);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("test native ABI bridge is unavailable", failure);
    }
    CompanyEconomyEquityContractProtocolV1.bind(
        request ->
            invokeNative(
                invokeStateless, LiveOperation.PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS, request));
    MarketOrderRiskTransportV1.bind(
        request -> invokeNative(invokeStateless, LiveOperation.PROJECT_MARKET_ORDER_RISK, request));
  }

  private static ResponseEnvelopeV1T invokeNative(
      Method invokeStateless, int operation, Object body) {
    try {
      return (ResponseEnvelopeV1T) invokeStateless.invoke(null, operation, body);
    } catch (InvocationTargetException failure) {
      Throwable cause = failure.getCause();
      if (cause instanceof RuntimeException) {
        throw (RuntimeException) cause;
      }
      if (cause instanceof Error) {
        throw (Error) cause;
      }
      throw new IllegalStateException("test native ABI projection failed", cause);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("test native ABI projection invocation failed", failure);
    }
  }

  private static ResponseEnvelopeV1T route(
      SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request) {
    Objects.requireNonNull(request, "request");
    if (request.getSchemaVersion() != 1L) {
      return invalid(INPUT_DIAGNOSTIC);
    }
    if ("COMPANY_CATALOG".equals(request.getKind())) {
      return projectCompanyCatalog(request);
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

  /**
   * 为离线 JVM 测试执行 ABI155 {@code COMPANY_CATALOG} 的薄投影替身。
   *
   * <p>数据流与边界：生产代码仍负责组装请求和消费结果；这里只验证目录唯一索引所需的 {@code companyId} 与规范化 {@code factionId|categoryId}
   * 不重复，然后把请求字段逐项复制 回响应 DTO。测试替身不自行增删 display override，也不推导业务身份或哈希，因此能够真实 暴露宿主层“把显示覆盖误写入 canonical
   * 目录”的接线错误。
   */
  private static ResponseEnvelopeV1T projectCompanyCatalog(
      SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request) {
    SxbCompanyEconomyEquityClosureContractCompanyCatalogRequestV1T payload =
        Objects.requireNonNull(request.getCompanyCatalog(), "companyCatalog");
    SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] source =
        Objects.requireNonNull(payload.getEntries(), "catalog entries");
    SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] projected =
        new SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[source.length];
    Set<String> companyIds = new HashSet<String>();
    Set<String> factionCategories = new HashSet<String>();
    for (int index = 0; index < source.length; index++) {
      SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T entry =
          Objects.requireNonNull(source[index], "catalog entry");
      // 与 Rust ABI155 的索引闭包保持一致：companyId 必须全局唯一，faction/category 必须先
      // trim 再按 Locale.ROOT 小写归并；重复键直接返回 INVALID_INPUT 而不是静默覆盖。
      String companyId = Objects.requireNonNull(entry.getCompanyId(), "companyId");
      String factionId = Objects.requireNonNull(entry.getFactionId(), "factionId");
      String categoryId = Objects.requireNonNull(entry.getCategoryId(), "categoryId");
      if (!companyIds.add(companyId)) {
        throw new IllegalArgumentException("duplicate companyId: " + companyId);
      }
      String categoryKey =
          factionId.trim().toLowerCase(Locale.ROOT)
              + "|"
              + categoryId.trim().toLowerCase(Locale.ROOT);
      if (!factionCategories.add(categoryKey)) {
        throw new IllegalArgumentException("duplicate faction/category: " + categoryKey);
      }
      projected[index] = copyCatalogEntry(entry);
    }
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T body =
        new SxbOp155ProjectCompanyEconomyEquityContractsResultV1T();
    body.setCatalogEntries(projected);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS, LiveStatus.PROJECTED, null, body);
  }

  /** 逐字段复制目录条目，保持测试投影不参与任何业务字段改写。 */
  private static SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T copyCatalogEntry(
      SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T source) {
    SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T copy =
        new SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T();
    copy.setCompanyId(source.getCompanyId());
    copy.setProfileId(source.getProfileId());
    copy.setSourceModId(source.getSourceModId());
    copy.setFactionId(source.getFactionId());
    copy.setCategoryId(source.getCategoryId());
    copy.setChineseName(source.getChineseName());
    copy.setEnglishName(source.getEnglishName());
    copy.setTicker(source.getTicker());
    copy.setCatalogSource(source.getCatalogSource());
    copy.setRuntimeState(source.getRuntimeState());
    copy.setDisplayNameOverride(source.getDisplayNameOverride());
    return copy;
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
