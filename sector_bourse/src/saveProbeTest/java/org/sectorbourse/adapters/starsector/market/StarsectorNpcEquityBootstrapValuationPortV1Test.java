/*
 * 职责：验证 NPC bootstrap 估值端口的政策解析、请求字段和结果闭合校验。
 * 边界：使用内存协议夹具，不加载 DLL、启动游戏或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.equity.EquityCanonicalHash;

class StarsectorNpcEquityBootstrapValuationPortV1Test {
  private static final String HASH =
      "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1";

  @Test
  void parsesPolicyAndBuildsCanonicalEvaluationRequest() {
    NpcEquityBootstrapValuationPortV1.PolicyV1 policy =
        StarsectorNpcEquityBootstrapValuationPortV1.parsePolicy(policyResponse());
    assertEquals("npc-equity-market-cap-anchor-v4", policy.policyVersion());
    assertEquals(6_300_000_000L, policy.minimumMarketCapCredits());
    assertEquals(20_000_000_000L, policy.maximumMarketCapCredits());
    assertEquals(HASH, policy.policyHash());

    String request =
        StarsectorNpcEquityBootstrapValuationPortV1.evaluationRequest(
            policy,
            "MANUFACTURING",
            new EconomyMetricAggregateV1(
                3_600_000_000L, 1, 1, EquityCanonicalHash.metricAggregate(3_600_000_000L, 1, 1)),
            new EconomyMetricAggregateV1(
                1_200_000_000L, 1, 1, EquityCanonicalHash.metricAggregate(1_200_000_000L, 1, 1)),
            true,
            10_000_000L,
            100L,
            true,
            60_000L);
    assertTrue(request.contains("\"role\":\"MANUFACTURING\""));
    assertTrue(request.contains("\"candidateMarkAvailable\":true"));
    assertTrue(request.contains("\"knownTotalExposureMinorUnits\":60000"));
    assertEquals(
        59, SectorBourseNativeBridge.LIVE_OPERATION_READ_NPC_EQUITY_BOOTSTRAP_VALUATION_POLICY);
    assertEquals(
        60, SectorBourseNativeBridge.LIVE_OPERATION_EVALUATE_NPC_EQUITY_BOOTSTRAP_VALUATION);
  }

  @Test
  void parsesClosedEvaluationAndRejectsPolicyMismatch() {
    NpcEquityBootstrapValuationPortV1.PolicyV1 policy =
        StarsectorNpcEquityBootstrapValuationPortV1.parsePolicy(policyResponse());
    NpcEquityBootstrapValuationPortV1.EvaluationV1 result =
        StarsectorNpcEquityBootstrapValuationPortV1.parseEvaluation(
            evaluationResponse(HASH), policy);
    assertTrue(result.marketCapCredits().isPresent());
    assertTrue(result.repricingApplied());
    assertEquals("industry-disruption-repricing-v1", result.repricingPolicyVersion().orElseThrow());
    assertTrue(result.fundamentalReferencePrice().isPresent());

    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapValuationPortV1.parseEvaluation(
                evaluationResponse(repeat('0', 64)), policy));
  }

  @Test
  void rejectsMalformedAndSemanticFailurePayloads() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorNpcEquityBootstrapValuationPortV1.parsePolicy(
                policyResponse()
                    .replace("POLICY_AVAILABLE", "INVALID_INPUT")
                    .replace("null}", "\"SXB-BOOTSTRAP-POLICY-RANGE\"}")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapValuationPortV1.parseEvaluation(
                evaluationResponse(HASH)
                    .replace("\"repricingApplied\":true", "\"repricingApplied\":false"),
                StarsectorNpcEquityBootstrapValuationPortV1.parsePolicy(policyResponse())));
  }

  private static String policyResponse() {
    return "{\"schemaVersion\":1,\"status\":\"POLICY_AVAILABLE\","
        + "\"policyVersion\":\"npc-equity-market-cap-anchor-v4\","
        + "\"minimumMarketCapCredits\":6300000000,"
        + "\"maximumMarketCapCredits\":20000000000,"
        + "\"policyHash\":\""
        + HASH
        + "\",\"diagnosticCode\":null}";
  }

  private static String evaluationResponse(String policyHash) {
    return "{\"schemaVersion\":1,\"status\":\"EVALUATED\","
        + "\"policyVersion\":\"npc-equity-market-cap-anchor-v4\","
        + "\"policyHash\":\""
        + policyHash
        + "\",\"marketCapCredits\":10000000000,"
        + "\"adjustedMarketCapCredits\":9999999994,"
        + "\"repricingPolicyVersion\":\"industry-disruption-repricing-v1\","
        + "\"repricingDeductionCredits\":6,\"repricingApplied\":true,"
        + "\"repricingFlooredAtMinimum\":false,"
        + "\"fundamentalReferencePriceRaw\":1000000,"
        + "\"diagnosticCode\":null}";
  }

  private static String repeat(char value, int count) {
    char[] result = new char[count];
    java.util.Arrays.fill(result, value);
    return new String(result);
  }
}
