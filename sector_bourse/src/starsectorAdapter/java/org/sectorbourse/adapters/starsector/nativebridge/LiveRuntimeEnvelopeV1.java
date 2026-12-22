/*
 * 职责：保存 nativebridge 已按 wire schema 校验的响应状态、诊断、handle、observation 和载荷。
 * 输入输出：LiveRuntimeClientV1 解析原生 JSON 后构造；后续解析器只读取本对象。
 * 边界：不解析 JSON、不做 sequence fence、不读取业务状态，也不改变 result 的共享值树。
 * 失败语义：字段合法性由构造前解析器负责；本类只承载已验证值，不自行降级。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Map;

/** Live runtime 的不可重解释 wire envelope。 */
final class LiveRuntimeEnvelopeV1 {
  /** 原生响应包中允许的解析状态。 */
  enum StatusV1 {
    INITIALIZED,
    RESTORED,
    PREVIEWED,
    APPLIED,
    REPLAYED,
    DEFERRED,
    REJECTED,
    UNCHANGED,
    SNAPSHOT,
    COMMITTED_SNAPSHOT,
    PUBLIC_EVENT_RECORDED,
    PUBLIC_EVENT_OBSERVED,
    PUBLIC_EVENTS_READ,
    CLOSED,
    READ_VIEW,
    ACCOUNT_SNAPSHOT,
    ORDER_SNAPSHOT,
    RISK_AVAILABLE,
    RISK_UNAVAILABLE,
    COMPANY_VALUATION,
    BORROW_POOLS,
    PRODUCT_CATALOG_INSTALLED,
    PRODUCT_CATALOG_UPDATED,
    PRODUCT_INDICES_REPLACED,
    PRODUCT_CONTRACTS,
    PRODUCT_QUOTES_UPDATED,
    PRODUCT_QUOTES,
    PRODUCT_QUOTES_INSTALLED,
    PRODUCT_QUOTE_SNAPSHOT,
    NO_PRODUCT_QUOTES,
    PRODUCT_INDEX_LEVELS,
    DAY_CONSUMED,
    TRANSACTION_STATUS,
    FUND_RUNTIME_INSTALLED,
    FUND_RUNTIME_INITIALIZED,
    FUND_COMMAND_APPLIED,
    FUND_RUNTIME_SNAPSHOT,
    FUND_VIEW,
    NO_FUND_RUNTIME,
    DIVIDEND_RUNTIME_INSTALLED,
    DIVIDEND_RUNTIME_INITIALIZED,
    DIVIDEND_COMMAND_APPLIED,
    DIVIDEND_PAYMENT_SETTLED,
    DIVIDEND_RUNTIME_SNAPSHOT,
    DIVIDEND_VIEW,
    NO_DIVIDEND_RUNTIME,
    COMPANY_LIFECYCLE_RESULT,
    COMPANY_LIFECYCLE_SNAPSHOT,
    COMMODITY_ORDER_PREVIEWED,
    COMMODITY_POSITION_OPENED,
    COMMODITY_POSITION_CLOSED,
    COMMODITY_CONTRACTS_MARKED,
    COMMODITY_EXPIRY_SETTLED,
    COMMODITY_BOOK,
    OFFICIAL_CLOSE_HISTORY,
    PRODUCT_CATALOG,
    NO_PRODUCT_CATALOG,
    SHORT_PREVIEWED,
    TERMINATION_RECEIPT,
    TERMINATION_STATE,
    HOST_RUNTIME_SNAPSHOT,
    HOST_RUNTIME_PRICE_HISTORY,
    CONFLICT,
    RECOVERY_REQUIRED,
    NOT_FOUND,
    ERROR
  }

  final StatusV1 status;
  final String diagnosticCode;
  final String diagnostic;
  final Long handleId;
  final LiveRuntimeClientV1.ObservationV1 observation;
  final Map<String, Object> result;
  final String snapshotJson;
  final LiveRuntimeErrorContractV1 errorContract;
  final LiveRuntimeOperationContextV1 operationContext;

  LiveRuntimeEnvelopeV1(
      StatusV1 status,
      String diagnosticCode,
      String diagnostic,
      Long handleId,
      LiveRuntimeClientV1.ObservationV1 observation,
      Map<String, Object> result,
      String snapshotJson,
      LiveRuntimeErrorContractV1 errorContract,
      LiveRuntimeOperationContextV1 operationContext) {
    this.status = status;
    this.diagnosticCode = diagnosticCode;
    this.diagnostic = diagnostic;
    this.handleId = handleId;
    this.observation = observation;
    this.result = result;
    this.snapshotJson = snapshotJson;
    this.errorContract = errorContract;
    this.operationContext = operationContext;
  }
}
