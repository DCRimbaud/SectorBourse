/*
 * 测试职责：验证 Java live 客户端严格解析 Rust 公司财务投影和可选估值缺口。
 * 边界：使用注入传输和值型 JSON，不加载 DLL、不读写游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;

class LiveRuntimeClientV1ValuationTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String FINANCIAL =
      "{\"income\":{\"knownSumMinorUnits\":7125000000000,"
          + "\"sourceCount\":1,\"presentSourceCount\":1,"
          + "\"completeSumMinorUnits\":7125000000000},"
          + "\"upkeep\":{\"knownSumMinorUnits\":0,\"sourceCount\":1,"
          + "\"presentSourceCount\":1,\"completeSumMinorUnits\":0},"
          + "\"operatingResultMinorUnits\":7125000000000,"
          + "\"marketCapMinorUnits\":190000000000000,"
          + "\"assetBaseMinorUnits\":114000000000000,"
          + "\"sharesOutstandingUnits\":10000000,"
          + "\"marketCapScaled\":true,"
          + "\"scaledCurrentRemainingLossMinorUnits\":null,"
          + "\"scaledOneDayIncomeLossMinorUnits\":null,"
          + "\"scaledSixtyDayIncomeLossMinorUnits\":null,"
          + "\"scaledOneHundredTwentyDayIncomeLossMinorUnits\":null,"
          + "\"scaledPermanentDamageMinorUnits\":null,"
          + "\"scaledRestartCostMinorUnits\":null}";
  private static final String GAP_AVAILABLE =
      "{\"available\":true,\"fundamentalReferencePriceRaw\":20000000,"
          + "\"valuationGapPpm\":52632,\"oneDayConvergenceMovePpm\":2632,"
          + "\"unavailableReason\":null}";
  private static final String GAP_UNAVAILABLE =
      "{\"available\":false,\"fundamentalReferencePriceRaw\":null,"
          + "\"valuationGapPpm\":null,\"oneDayConvergenceMovePpm\":null,"
          + "\"unavailableReason\":\"INSUFFICIENT_OPERATING_EVIDENCE\"}";
  private static final String SIGNAL_AVAILABLE =
      "{\"bullishWeightRaw\":263200,\"bearishWeightRaw\":0,"
          + "\"bullishSignalCount\":0,\"bearishSignalCount\":0,"
          + "\"neutralSignalCount\":0,\"activeSignalCount\":0,"
          + "\"valuationAvailable\":true,\"valuationContributionRaw\":263200}";
  private static final String SIGNAL_UNAVAILABLE =
      "{\"bullishWeightRaw\":0,\"bearishWeightRaw\":0,"
          + "\"bullishSignalCount\":0,\"bearishSignalCount\":0,"
          + "\"neutralSignalCount\":0,\"activeSignalCount\":0,"
          + "\"valuationAvailable\":false,\"valuationContributionRaw\":0}";

  @Test
  void parsesFinancialAndAvailableGapWithoutAdvancingObservation() {
    ValuationTransport transport =
        new ValuationTransport(
            valuationResponse("equity:aaa", FINANCIAL, GAP_AVAILABLE, SIGNAL_AVAILABLE));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    CompanyValuationReadViewV1 result = client.readCompanyValuation(query("equity:aaa"));

    assertEquals(190_000_000_000_000L, result.financial().marketCapMinorUnits().getAsLong());
    assertEquals(114_000_000_000_000L, result.financial().assetBaseMinorUnits().getAsLong());
    assertTrue(result.financial().marketCapScaled());
    assertEquals(
        7_125_000_000_000L, result.financial().income().completeSumMinorUnits().getAsLong());
    assertTrue(result.valuationGap().isPresent());
    assertEquals(20_000_000L, result.valuationGap().get().fundamentalReferencePrice().raw());
    assertEquals(52_632L, result.valuationGap().get().valuationGapPpm());
    assertEquals(2_632L, result.valuationGap().get().oneDayConvergenceMovePpm());
    assertEquals(263_200L, result.signalBalance().bullishWeightRaw());
    assertEquals(0L, result.signalBalance().bearishWeightRaw());
    assertTrue(result.signalBalance().valuationAvailable());
    assertEquals(0L, client.observation().sequence());
    assertTrue(transport.lastRequest.contains("\"expectedSequence\":0"));
    assertTrue(transport.lastRequest.contains("\"disruption\":{"));
    assertTrue(transport.lastRequest.contains("\"gameDay\":1"));
    assertTrue(transport.lastRequest.contains("\"signals\":[]"));
    assertTrue(transport.lastRequest.contains("\"currentPriceRaw\":19000000"));
  }

  @Test
  void parsesFinancialProjectionWhenGapIsSemanticallyUnavailable() {
    ValuationTransport transport =
        new ValuationTransport(
            valuationResponse("equity:aaa", FINANCIAL, GAP_UNAVAILABLE, SIGNAL_UNAVAILABLE));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);

    CompanyValuationReadViewV1 result = client.readCompanyValuation(query("equity:aaa"));

    assertFalse(result.valuationGap().isPresent());
    assertFalse(result.signalBalance().valuationAvailable());
    assertEquals(0L, result.signalBalance().valuationContributionRaw());
    assertTrue(result.financial().marketCapScaled());
    assertEquals(0L, client.observation().sequence());
  }

  @Test
  void rejectsMismatchedInstrumentAndInconsistentNestedPayloads() {
    LiveRuntimeClientV1 mismatched =
        LiveRuntimeClientV1.initialize(
            initializedResponse(),
            new ValuationTransport(
                valuationResponse("equity:other", FINANCIAL, GAP_AVAILABLE, SIGNAL_AVAILABLE)));
    assertThrows(
        LiveRuntimeClientException.class,
        () -> mismatched.readCompanyValuation(query("equity:aaa")));

    LiveRuntimeClientV1 partialGap =
        LiveRuntimeClientV1.initialize(
            initializedResponse(),
            new ValuationTransport(
                valuationResponse(
                    "equity:aaa",
                    FINANCIAL,
                    GAP_UNAVAILABLE.replace(
                        "\"fundamentalReferencePriceRaw\":null",
                        "\"fundamentalReferencePriceRaw\":20000000"),
                    SIGNAL_UNAVAILABLE)));
    assertThrows(
        LiveRuntimeClientException.class,
        () -> partialGap.readCompanyValuation(query("equity:aaa")));

    String brokenFinancial =
        FINANCIAL.replace(
            "\"completeSumMinorUnits\":7125000000000", "\"completeSumMinorUnits\":null");
    LiveRuntimeClientV1 broken =
        LiveRuntimeClientV1.initialize(
            initializedResponse(),
            new ValuationTransport(
                valuationResponse("equity:aaa", brokenFinancial, GAP_AVAILABLE, SIGNAL_AVAILABLE)));
    assertThrows(
        LiveRuntimeClientException.class, () -> broken.readCompanyValuation(query("equity:aaa")));
  }

  private static CompanyValuationQueryV1 query(String instrumentId) {
    return new CompanyValuationQueryV1(
        instrumentId,
        EconomySectorRoleV1.UNCLASSIFIED,
        new CompanyValuationQueryV1.MetricV1(50_000_000_000L, 1, 1),
        new CompanyValuationQueryV1.MetricV1(0L, 1, 1),
        1L,
        Collections.emptyList(),
        10_000_000L,
        6_300_000_000L,
        20_000_000_000L,
        Price.ofRaw(100L),
        Price.ofRaw(19_000_000L),
        CompanyValuationQueryV1.DisruptionV1.empty());
  }

  private static String initializedResponse() {
    return "{\"status\":\"INITIALIZED\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":null,\"snapshotJson\":null}";
  }

  private static String valuationResponse(
      String instrumentId, String financial, String valuationGap, String signalBalance) {
    return "{\"status\":\"COMPANY_VALUATION\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":{\"instrumentId\":\""
        + instrumentId
        + "\",\"financial\":"
        + financial
        + ",\"valuationGap\":"
        + valuationGap
        + ",\"signalBalance\":"
        + signalBalance
        + "},\"snapshotJson\":null}";
  }

  private static final class ValuationTransport implements LiveRuntimeClientV1.Transport {
    private final String response;
    private String lastRequest = "";

    private ValuationTransport(String response) {
      this.response = response;
    }

    @Override
    public String initialize(String requestJson) {
      return initializedResponse();
    }

    @Override
    public String restore(String requestJson) {
      throw new UnsupportedOperationException("restore is not used");
    }

    @Override
    public String preview(long handleId, String requestJson) {
      throw new UnsupportedOperationException("preview is not used");
    }

    @Override
    public String submit(long handleId, String requestJson) {
      throw new UnsupportedOperationException("submit is not used");
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      throw new UnsupportedOperationException("cancel is not used");
    }

    @Override
    public String setQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException("quotes are not used");
    }

    @Override
    public String advanceTick(long handleId, String requestJson) {
      throw new UnsupportedOperationException("tick is not used");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      throw new UnsupportedOperationException("readView is not used");
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      throw new UnsupportedOperationException("readRisk is not used");
    }

    @Override
    public String readCompanyValuation(long handleId, String requestJson) {
      lastRequest = requestJson;
      return response;
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("accountSnapshot is not used");
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("orderSnapshot is not used");
    }

    @Override
    public String snapshot(long handleId) {
      throw new UnsupportedOperationException("snapshot is not used");
    }

    @Override
    public String close(long handleId) {
      throw new UnsupportedOperationException("close is not used");
    }
  }
}
