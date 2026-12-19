/*
 * 职责：锁定 live 只读账户、订单和风险响应字段集合的精确内容与不可变性。
 * 输入输出：无外部输入；断言 schema 集合顺序、完整字段和修改失败。
 * 边界：只验证字段名契约，不替代真实 JSON 解析、ABI 或游戏生命周期测试。
 * 失败语义：任何字段漂移、遗漏或可修改集合都必须让测试失败。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class LiveRuntimeReadSchemaV1Test {
  @Test
  void locksReadViewAndAccountFields() {
    assertEquals(
        Arrays.asList(
            "accountId",
            "instrumentId",
            "orderId",
            "cash",
            "positions",
            "orders",
            "recentFills",
            "realizedPnl"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.READ_VIEW_RESULT_FIELDS));
    assertEquals(
        Arrays.asList(
            "accountId",
            "cash",
            "positions",
            "openReservations",
            "recentFills",
            "recentLedgerEvents",
            "realizedPnl",
            "unrealizedPnlSummary",
            "lifecycleTerminalStatuses",
            "evidence"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.ACCOUNT_SNAPSHOT_RESULT_FIELDS));
    assertEquals(
        Arrays.asList(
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
            "settled"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.LIFECYCLE_TERMINAL_STATUS_FIELDS));
    assertEquals(
        Arrays.asList(
            "positions",
            "totalUnrealizedPnlMinorUnits",
            "totalCostBasisMinorUnits",
            "direction",
            "complete",
            "returnPercentText"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.UNREALIZED_PNL_SUMMARY_FIELDS));
    assertEquals(
        Arrays.asList("instrumentId", "financial", "valuationGap", "signalBalance"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.COMPANY_VALUATION_RESULT_FIELDS));
    assertEquals(
        Arrays.asList(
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
            "scaledRestartCostMinorUnits"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.COMPANY_FINANCIAL_PROJECTION_FIELDS));
    assertEquals(
        Arrays.asList(
            "knownSumMinorUnits", "sourceCount", "presentSourceCount", "completeSumMinorUnits"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.COMPANY_FINANCIAL_METRIC_FIELDS));
    assertEquals(
        Arrays.asList(
            "available",
            "fundamentalReferencePriceRaw",
            "valuationGapPpm",
            "oneDayConvergenceMovePpm",
            "unavailableReason"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.COMPANY_VALUATION_GAP_FIELDS));
    assertEquals(
        Arrays.asList(
            "bullishWeightRaw",
            "bearishWeightRaw",
            "bullishSignalCount",
            "bearishSignalCount",
            "neutralSignalCount",
            "activeSignalCount",
            "valuationAvailable",
            "valuationContributionRaw"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.COMPANY_SIGNAL_BALANCE_FIELDS));
    assertEquals(
        Arrays.asList(
            "instrumentId",
            "signedUnits",
            "signedCostMinorUnits",
            "lastMarkRaw",
            "marketValueMinorUnits",
            "unrealizedPnlMinorUnits",
            "complete"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.UNREALIZED_PNL_POSITION_FIELDS));
    assertEquals(
        Arrays.asList("order", "reservation", "events"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.ORDER_SNAPSHOT_ITEM_FIELDS));
  }

  @Test
  void locksRiskAndCircuitBreakerFields() {
    assertEquals(
        Arrays.asList(
            "evaluationStatus",
            "riskStatus",
            "reasonCode",
            "riskPolicyId",
            "riskPolicyHash",
            "snapshot",
            "circuitBreakers"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.RISK_RESULT_FIELDS));
    assertEquals(
        Arrays.asList(
            "evaluationStatus",
            "riskStatus",
            "reasonCode",
            "riskPolicyId",
            "riskPolicyHash",
            "snapshot",
            "riskAccountProjection",
            "circuitBreakers"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.RISK_RESULT_WITH_PROJECTION_FIELDS));
    assertEquals(
        Arrays.asList("riskPositionOrder", "borrow", "activeRiskOrderCount"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.RISK_ACCOUNT_PROJECTION_FIELDS));
    assertEquals(
        Arrays.asList(
            "pools",
            "contracts",
            "recalledContractCount",
            "buyInRequiredContractCount",
            "borrowDataUnavailable"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.BORROW_RISK_VIEW_FIELDS));
    assertEquals(
        Arrays.asList(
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
            "markEvidenceHash"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.RISK_POSITION_FIELDS));
    assertEquals(
        Arrays.asList(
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
            "positions"),
        new ArrayList<String>(LiveRuntimeReadSchemaV1.RISK_SNAPSHOT_FIELDS));
    assertEquals(
        "currentMode",
        LiveRuntimeReadSchemaV1.RISK_CIRCUIT_BREAKER_FIELDS
            .toArray(new String[LiveRuntimeReadSchemaV1.RISK_CIRCUIT_BREAKER_FIELDS.size()])[
            LiveRuntimeReadSchemaV1.RISK_CIRCUIT_BREAKER_FIELDS.size() - 1]);
  }

  @Test
  void rejectsSchemaMutation() {
    assertThrows(
        UnsupportedOperationException.class,
        () -> LiveRuntimeReadSchemaV1.CASH_VIEW_FIELDS.add("unexpected"));
  }
}
