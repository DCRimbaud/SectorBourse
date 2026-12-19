/*
 * 职责：验证 ABI87 股票风险端口的请求编码、完整快照还原、显式不可用和畸形响应拒绝。
 * 边界：只使用纯值、确定性市场夹具和假原生响应，不加载 native DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CommittedMarketTestFixtureV1;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;

class StarsectorCommittedStockRiskEvaluationPortV1Test {
  private static final String ACCOUNT = "account-a";
  private static final String INSTRUMENT = "equity:a";
  private static final String HASH = CommittedMarketTestFixtureV1.HASH;
  private static final StockRiskPolicyV1 POLICY = StockRiskPolicyV1.currentRetailDefault();

  @Test
  void serializesCommittedFactsAndRestoresClosedAvailableSnapshot() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCommittedStockRiskEvaluationPortV1 port =
        new StarsectorCommittedStockRiskEvaluationPortV1(
            request -> {
              captured.set(request);
              return availableResponse();
            });
    FillStagedCommitMarketStateV1 market = market();

    StockRiskResultV1 result =
        port.evaluate(
            account(),
            Collections.singletonList(lot()),
            Collections.singletonMap(INSTRUMENT, market),
            POLICY);

    assertTrue(captured.get().contains("\"accountId\":\"account-a\""));
    assertTrue(captured.get().contains("\"cashFreeMinorUnits\":1000000"));
    assertTrue(captured.get().contains("\"orderReservedMinorUnits\":0"));
    assertTrue(captured.get().contains("\"signedUnits\":2"));
    assertTrue(captured.get().contains("\"instrumentStatus\":\"ACTIVE\""));
    assertTrue(captured.get().contains("\"availability\":\"TRADABLE\""));
    assertTrue(captured.get().contains("\"bidRaw\":" + market.snapshot().bid().raw()));
    assertTrue(captured.get().contains("\"tick\":7"));
    assertTrue(captured.get().contains("\"policyId\":\"stock-risk-retail-2x-v1\""));
    assertTrue(result.snapshot().isPresent());
    assertEquals(StockRiskStatusV1.HEALTHY, result.snapshot().get().status());
    assertEquals(1, result.snapshot().get().positions().size());
    assertEquals(2L, result.snapshot().get().positions().get(0).signedUnits());
    assertEquals(
        market.snapshot().snapshotHash(),
        result.snapshot().get().positions().get(0).mark().evidenceHash().get());
    assertEquals(87, SectorBourseNativeBridge.LIVE_OPERATION_EVALUATE_COMMITTED_STOCK_RISK);
  }

  @Test
  void mapsUnavailableReasonWithoutFabricatingSnapshot() {
    StarsectorCommittedStockRiskEvaluationPortV1 port =
        new StarsectorCommittedStockRiskEvaluationPortV1(
            request -> unavailableResponse("MISSING_MARK"));

    StockRiskResultV1 result =
        port.evaluate(
            account(),
            Collections.singletonList(lot()),
            Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
            POLICY);

    assertEquals(StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK), result);
    assertFalse(result.snapshot().isPresent());
  }

  @Test
  void rejectsDiagnosticPayloadsAndNonCanonicalFields() {
    StarsectorCommittedStockRiskEvaluationPortV1 invalid =
        new StarsectorCommittedStockRiskEvaluationPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-STOCK-RISK-POLICY\",\"reasonCode\":null,"
                    + "\"accountId\":null,\"riskPolicyId\":null,\"riskPolicyHash\":null,"
                    + "\"snapshot\":null}");
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () -> invalid.evaluate(account(), Collections.singletonList(lot()), markets(), POLICY));
    assertEquals("SXB-STOCK-RISK-POLICY", diagnostic.getMessage());
    StarsectorCommittedStockRiskEvaluationPortV1 extra =
        new StarsectorCommittedStockRiskEvaluationPortV1(
            request ->
                unavailableResponse("MISSING_MARK")
                    .replace("\"snapshot\":null", "\"snapshot\":null,\"extra\":true"));
    assertThrows(
        IllegalStateException.class,
        () -> extra.evaluate(account(), Collections.singletonList(lot()), markets(), POLICY));
  }

  private static CashAccountSnapshotV1 account() {
    Money cash = Money.ofMinorUnits(1_000_000L);
    return new CashAccountSnapshotV1(
        ACCOUNT, LedgerPartitionVersion.of(1L), HASH, cash, cash, Money.zero(), Money.zero(), cash);
  }

  private static PositionLotV1 lot() {
    return new PositionLotV1("lot-a", INSTRUMENT, 2L, 0L, Money.ofMinorUnits(100_000L), "fill-a");
  }

  private static FillStagedCommitMarketStateV1 market() {
    return CommittedMarketTestFixtureV1.marketState(
        INSTRUMENT, GenerationId.of(1L), 1L, 7L, 100_000L);
  }

  private static Map<String, FillStagedCommitMarketStateV1> markets() {
    TreeMap<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    markets.put(INSTRUMENT, market());
    return markets;
  }

  private static String availableResponse() {
    FillStagedCommitMarketStateV1 market = market();
    return "{\"schemaVersion\":1,\"status\":\"AVAILABLE\",\"diagnosticCode\":null,"
        + "\"reasonCode\":null,\"accountId\":\"account-a\","
        + "\"riskPolicyId\":\""
        + POLICY.policyId()
        + "\",\"riskPolicyHash\":\""
        + POLICY.policyHash()
        + "\",\"snapshot\":{\"riskStatus\":\"HEALTHY\",\"asOfTick\":7,"
        + "\"cashMinorUnits\":1000000,\"cashFreeMinorUnits\":1000000,"
        + "\"cashReservedOrderMinorUnits\":0,\"cashRestrictedShortMinorUnits\":0,"
        + "\"cashSettlementHoldbackMinorUnits\":0,\"cashPayableReserveMinorUnits\":0,"
        + "\"loanMinorUnits\":0,\"debtMinorUnits\":0,\"payableMinorUnits\":0,"
        + "\"longRiskValueMinorUnits\":199980,\"shortRiskValueMinorUnits\":0,"
        + "\"grossExposureMinorUnits\":199980,\"netExposureMinorUnits\":199980,"
        + "\"marginEquityMinorUnits\":1199980,\"initialMarginMinorUnits\":99990,"
        + "\"maintenanceMarginMinorUnits\":59994,\"warningMarginMinorUnits\":69993,"
        + "\"liquidationMarginMinorUnits\":45996,\"explicitMarginAmounts\":false,"
        + "\"reservedMarginCapacityMinorUnits\":0,\"availableMarginMinorUnits\":1099990,"
        + "\"riskBufferMinorUnits\":1139986,\"marginRatioPpm\":6000500,"
        + "\"canOpenRisk\":true,\"requiresLiquidation\":false,\"positions\":[{"
        + "\"instrumentId\":\"equity:a\",\"signedUnits\":2,"
        + "\"riskNotionalMinorUnits\":199980,\"initialMarginMinorUnits\":99990,"
        + "\"maintenanceMarginMinorUnits\":59994,\"warningMarginMinorUnits\":69993,"
        + "\"liquidationMarginMinorUnits\":45996,\"markPriceRaw\":"
        + market.snapshot().bid().raw()
        + ",\"markTick\":7,\"markEvidenceHash\":\""
        + market.snapshot().snapshotHash()
        + "\"}]}}";
  }

  private static String unavailableResponse(String reason) {
    return "{\"schemaVersion\":1,\"status\":\"UNAVAILABLE\",\"diagnosticCode\":null,"
        + "\"reasonCode\":\""
        + reason
        + "\",\"accountId\":\"account-a\",\"riskPolicyId\":\""
        + POLICY.policyId()
        + "\",\"riskPolicyHash\":\""
        + POLICY.policyHash()
        + "\",\"snapshot\":null}";
  }
}
