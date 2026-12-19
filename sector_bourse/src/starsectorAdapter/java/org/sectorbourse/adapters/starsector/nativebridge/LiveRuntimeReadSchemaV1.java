/*
 * 职责：保存 ABI40 live 只读账户、订单和风险响应的精确字段集合。
 * 输入输出：供 LiveRuntimeClientV1 对原生 JSON 对象执行 key 全集校验，不承载字段值或业务状态。
 * 边界：只描述 wire schema；不解析数值、不执行 sequence fence，也不构造领域 DTO。
 * 失败语义：集合不可修改，未知、缺失或重复字段仍由客户端解析器 fail closed。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** live 只读响应的固定字段契约。 */
final class LiveRuntimeReadSchemaV1 {
  static final Set<String> READ_VIEW_RESULT_FIELDS =
      keys(
          "accountId",
          "instrumentId",
          "orderId",
          "cash",
          "positions",
          "orders",
          "recentFills",
          "realizedPnl");

  static final Set<String> CASH_VIEW_FIELDS =
      keys(
          "freeMinorUnits", "reservedMinorUnits", "totalMinorUnits", "ledgerVersion", "ledgerHash");

  static final Set<String> READ_POSITION_FIELDS =
      keys("instrumentId", "quantityUnits", "costMinorUnits", "lotCount");

  static final Set<String> ORDERS_VIEW_FIELDS = keys("active", "terminal");

  static final Set<String> ORDER_SUMMARY_FIELDS =
      keys(
          "orderId",
          "instrumentId",
          "side",
          "orderType",
          "status",
          "requestedQuantityUnits",
          "remainingQuantityUnits",
          "limitPriceRaw",
          "timeInForce",
          "version",
          "globalSequenceNo",
          "reasonCode");

  static final Set<String> FILL_SUMMARY_FIELDS =
      keys(
          "fillId",
          "orderId",
          "instrumentId",
          "side",
          "gameDay",
          "transactionTick",
          "quantityUnits",
          "fillPriceRaw",
          "feeMinorUnits",
          "realizedPnlMinorUnits",
          "positionEffect");

  static final Set<String> REALIZED_PNL_FIELDS =
      keys("available", "valueMinorUnits", "source", "unavailableReason");

  static final Set<String> COMPANY_VALUATION_RESULT_FIELDS =
      keys("instrumentId", "financial", "valuationGap", "signalBalance");

  static final Set<String> COMPANY_FINANCIAL_PROJECTION_FIELDS =
      keys(
          "income",
          "upkeep",
          "operatingResultMinorUnits",
          "marketCapMinorUnits",
          "assetBaseMinorUnits",
          "sharesOutstandingUnits",
          "marketCapScaled",
          "scaledCurrentRemainingLossMinorUnits",
          "scaledOneDayIncomeLossMinorUnits",
          "scaledSixtyDayIncomeLossMinorUnits",
          "scaledOneHundredTwentyDayIncomeLossMinorUnits",
          "scaledPermanentDamageMinorUnits",
          "scaledRestartCostMinorUnits");

  static final Set<String> COMPANY_FINANCIAL_METRIC_FIELDS =
      keys("knownSumMinorUnits", "sourceCount", "presentSourceCount", "completeSumMinorUnits");

  static final Set<String> COMPANY_VALUATION_GAP_FIELDS =
      keys(
          "available",
          "fundamentalReferencePriceRaw",
          "valuationGapPpm",
          "oneDayConvergenceMovePpm",
          "unavailableReason");

  static final Set<String> COMPANY_SIGNAL_BALANCE_FIELDS =
      keys(
          "bullishWeightRaw",
          "bearishWeightRaw",
          "bullishSignalCount",
          "bearishSignalCount",
          "neutralSignalCount",
          "activeSignalCount",
          "valuationAvailable",
          "valuationContributionRaw");

  static final Set<String> ACCOUNT_SNAPSHOT_RESULT_FIELDS =
      keys(
          "accountId",
          "cash",
          "positions",
          "openReservations",
          "recentFills",
          "recentLedgerEvents",
          "realizedPnl",
          "unrealizedPnlSummary",
          "lifecycleTerminalStatuses",
          "evidence");

  static final Set<String> LIFECYCLE_TERMINAL_STATUS_FIELDS =
      keys(
          "instrumentId",
          "instrumentStatus",
          "availability",
          "positionUnits",
          "activeOrderCount",
          "normallyTradable",
          "terminationPending",
          "hasResidualPosition",
          "blockedByActiveOrders",
          "cashSettlementReady",
          "noResidualPosition",
          "settled");

  static final Set<String> UNREALIZED_PNL_SUMMARY_FIELDS =
      keys(
          "positions",
          "totalUnrealizedPnlMinorUnits",
          "totalCostBasisMinorUnits",
          "direction",
          "complete",
          "returnPercentText");

  static final Set<String> UNREALIZED_PNL_POSITION_FIELDS =
      keys(
          "instrumentId",
          "signedUnits",
          "signedCostMinorUnits",
          "lastMarkRaw",
          "marketValueMinorUnits",
          "unrealizedPnlMinorUnits",
          "complete");

  static final Set<String> CASH_BUCKETS_FIELDS =
      keys(
          "freeMinorUnits",
          "reservedOrderMinorUnits",
          "restrictedShortMinorUnits",
          "settlementHoldbackMinorUnits",
          "payableReserveMinorUnits",
          "totalMinorUnits",
          "ledgerVersion",
          "ledgerHash");

  static final Set<String> ACCOUNT_POSITION_FIELDS =
      keys("instrumentId", "quantityUnits", "costMinorUnits", "lots");

  static final Set<String> ACCOUNT_LOT_FIELDS =
      keys(
          "lotId",
          "instrumentId",
          "signedQuantityUnits",
          "openedTick",
          "costPerUnitMinorUnits",
          "sourceFillId");

  static final Set<String> ACCOUNT_LEDGER_EVENT_FIELDS =
      keys(
          "eventId",
          "kind",
          "gameDay",
          "transactionTick",
          "instrumentId",
          "quantityUnits",
          "cashMinorDelta",
          "cashFreeMinorDelta",
          "marginLoanMinorDelta",
          "debtMinorDelta",
          "realizedPnlMinorDelta",
          "dividendIncomeMinorDelta",
          "expenseMinorDelta");

  static final Set<String> ACCOUNT_EVIDENCE_FIELDS = keys("source", "snapshotStateHash");

  static final Set<String> ORDER_SNAPSHOT_RESULT_FIELDS =
      keys("accountId", "instrumentId", "orderId", "scope", "orders");

  static final Set<String> ORDER_SNAPSHOT_ITEM_FIELDS = keys("order", "reservation", "events");

  static final Set<String> RISK_RESULT_FIELDS =
      keys(
          "evaluationStatus",
          "riskStatus",
          "reasonCode",
          "riskPolicyId",
          "riskPolicyHash",
          "snapshot",
          "circuitBreakers");

  static final Set<String> RISK_RESULT_WITH_PROJECTION_FIELDS =
      keys(
          "evaluationStatus",
          "riskStatus",
          "reasonCode",
          "riskPolicyId",
          "riskPolicyHash",
          "snapshot",
          "riskAccountProjection",
          "circuitBreakers");

  static final Set<String> RISK_ACCOUNT_PROJECTION_FIELDS =
      keys("riskPositionOrder", "borrow", "activeRiskOrderCount");

  static final Set<String> BORROW_RISK_VIEW_FIELDS =
      keys(
          "pools",
          "contracts",
          "recalledContractCount",
          "buyInRequiredContractCount",
          "borrowDataUnavailable");

  static final Set<String> RISK_CIRCUIT_BREAKER_FIELDS =
      keys(
          "instrumentId",
          "evaluationDay",
          "evaluationTick",
          "stateSchemaVersion",
          "policyId",
          "policySchemaVersion",
          "abnormalTickMoveBpsRaw",
          "volatilityMultiple",
          "volatilityLookbackTicks",
          "pauseTicks",
          "dailyLimitMoveBpsRaw",
          "multiDayLimitMoveBpsRaw",
          "cooldownDays",
          "lastTick",
          "lastDay",
          "lastAcceptedTick",
          "lastAcceptedRiskPriceRaw",
          "lastAcceptedBidRaw",
          "lastAcceptedAskRaw",
          "lastObservedPriceRaw",
          "currentDayReferencePriceRaw",
          "recentMoveSampleCount",
          "recentNormalVolatilityBpsRaw",
          "latestRecentMoveBpsRaw",
          "pausedUntilTick",
          "dailyLimitDay",
          "cooldownUntilDay",
          "currentlyPaused",
          "currentlyDailyLimited",
          "currentlyInCooldown",
          "currentMode");

  static final Set<String> RISK_SNAPSHOT_FIELDS =
      keys(
          "cashMinorUnits",
          "cashFreeMinorUnits",
          "cashReservedOrderMinorUnits",
          "cashRestrictedShortMinorUnits",
          "cashSettlementHoldbackMinorUnits",
          "cashPayableReserveMinorUnits",
          "loanMinorUnits",
          "debtMinorUnits",
          "payableMinorUnits",
          "longRiskValueMinorUnits",
          "shortRiskValueMinorUnits",
          "grossExposureMinorUnits",
          "netExposureMinorUnits",
          "marginEquityMinorUnits",
          "initialMarginMinorUnits",
          "maintenanceMarginMinorUnits",
          "warningMarginMinorUnits",
          "liquidationMarginMinorUnits",
          "explicitMarginAmounts",
          "reservedMarginCapacityMinorUnits",
          "availableMarginMinorUnits",
          "riskBufferMinorUnits",
          "marginRatioPpm",
          "canOpenRisk",
          "requiresLiquidation",
          "positions");

  static final Set<String> RISK_POSITION_FIELDS =
      keys(
          "instrumentId",
          "signedUnits",
          "isLong",
          "riskNotionalMinorUnits",
          "initialMarginMinorUnits",
          "maintenanceMarginMinorUnits",
          "warningMarginMinorUnits",
          "liquidationMarginMinorUnits",
          "markPriceRaw",
          "markTick",
          "markEvidenceHash");

  private LiveRuntimeReadSchemaV1() {}

  private static Set<String> keys(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values.clone())));
  }
}
