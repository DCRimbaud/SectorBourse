/*
 * 职责：验证 ABI105 严格请求编码、冻结摘要解析、闭合失败与 ABI 编号。
 * 边界：使用注入原生调用与纯值 JSON，不加载 DLL、不启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationEvaluationV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationEvidenceRequestV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationRequestV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

class StarsectorEquityValuationPortV1Test {
  private static final String PROJECTION_HASH =
      "1ce8f7b7b3d036a53f56e8675d87cf6a66bac6c24115c2026d3f6473f97b08f6";
  private static final String LIFECYCLE_HASH =
      "535e691ac645669b00b89d01cff0f7ce424e428f3bc9bd5ab4912f0deb55509b";
  private static final String INPUT_HASH =
      "a072803ed892d391c7ae9db026b2184714c91a0ad22489f79c7ca641b3fd9db1";
  private static final String CANDIDATE_HASH =
      "92c37f019816b6c6076c8a590f2bb86320411d1a3594a340ea8548890d8255a9";
  private static final String POLICY_HASH =
      "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1";
  private static final String MISSING_VALUATION_HASH =
      "cb76683d1159c7c47a364b51815968f0a7e400607232cb815ca7c7fa020b734f";

  @Test
  void exposesAbi105AndParsesFrozenCandidateSummary() {
    assertEquals(105, SectorBourseNativeBridge.LIVE_OPERATION_EVALUATE_EQUITY_VALUATION);

    EquityValuationEvaluationV1 result =
        StarsectorEquityValuationPortV1.parseEvaluationResponse(evaluationResponse());

    assertEquals(INPUT_HASH, result.inputHash());
    assertEquals(PROJECTION_HASH, result.projectionHash());
    assertEquals(LIFECYCLE_HASH, result.lifecycleStateHash());
    assertEquals(POLICY_HASH, result.policyHash());
    assertEquals("MARK_ONLY", result.status());
    assertEquals("MEDIUM", result.quality());
    assertEquals(CANDIDATE_HASH, result.candidateHash());
    assertTrue(result.markPriceAvailable());
  }

  @Test
  void encodesRawRequestAndReturnsRustEvidenceHashOpaquely() {
    EconomyCompanyProjectionV1 projection = projection();
    EquityValuationRequestV1 request =
        new EquityValuationRequestV1(
            projection,
            Collections.emptyList(),
            NpcEquityBootstrapPlanner.bootstrapLifecyclePolicy(),
            12L,
            10_000_000L,
            OptionalLong.empty(),
            OptionalLong.empty(),
            null);

    String encoded = StarsectorEquityValuationPortV1.evaluateRequest(request);

    assertTrue(encoded.contains("\"operation\":\"EVALUATE\""));
    assertTrue(encoded.contains("\"policy\":null"));
    assertTrue(encoded.contains("\"projectionHash\":\"" + PROJECTION_HASH + "\""));
    assertTrue(encoded.contains("\"lifecyclePolicy\":{\"schemaVersion\":1"));
    assertTrue(encoded.contains("\"relativeContext\":null"));

    EquityValuationEvaluationV1 candidate =
        new EquityValuationEvaluationV1(
            "ef91f735e3e0b6b5ba2831609c6f404268157968f060d308744747a10da72936",
            "072793b9eb4b24d463d12bd4de0418bd5b8a7b62738239e4333bdc333dc00733",
            "c7c5cbe27f08e30be6df77dff67931199f66cd656773f1be2cd49ac221487089",
            POLICY_HASH,
            "INSUFFICIENT_DATA",
            "INSUFFICIENT",
            "b07f76e978a5cef25551b80b5a5482bb1e759a70730861baa9fbef5747535b32",
            false);
    EquityValuationEvidenceRequestV1 evidence =
        new EquityValuationEvidenceRequestV1(
            candidate,
            10_000L,
            OptionalLong.empty(),
            POLICY_HASH,
            false,
            false,
            Optional.<String>empty(),
            OptionalLong.empty(),
            false,
            null);

    String evidenceRequest = StarsectorEquityValuationPortV1.evidenceRequest(evidence);
    assertTrue(evidenceRequest.contains("\"operation\":\"HASH_BOOTSTRAP_EVIDENCE\""));
    assertTrue(evidenceRequest.contains("\"marketCapCredits\":null"));
    assertTrue(evidenceRequest.contains("\"candidateQuality\":\"INSUFFICIENT\""));
    assertTrue(evidenceRequest.contains("\"disruption\":null"));
    assertEquals(
        MISSING_VALUATION_HASH,
        StarsectorEquityValuationPortV1.parseEvidenceHashResponse(evidenceHashResponse()));
  }

  @Test
  void rejectsUnknownFieldsAndInconsistentPayloads() {
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorEquityValuationPortV1.parseEvaluationResponse(
                evaluationResponse().replace("\"diagnosticCode\":null", "\"extra\":true")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorEquityValuationPortV1.parseEvaluationResponse(
                evaluationResponse().replace("MARK_ONLY", "UNKNOWN")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorEquityValuationPortV1.parseEvidenceHashResponse(
                evidenceHashResponse().replace(MISSING_VALUATION_HASH, "bad")));
  }

  @Test
  void failsClosedWhenNativeCallErrors() {
    StarsectorEquityValuationPortV1 port =
        new StarsectorEquityValuationPortV1(
            request -> {
              throw new LinkageError("missing");
            });
    EconomyCompanyProjectionV1 projection = projection();
    EquityValuationRequestV1 request =
        new EquityValuationRequestV1(
            projection,
            Collections.emptyList(),
            NpcEquityBootstrapPlanner.bootstrapLifecyclePolicy(),
            12L,
            10_000_000L,
            OptionalLong.empty(),
            OptionalLong.empty(),
            null);

    assertThrows(IllegalStateException.class, () -> port.evaluate(request));
  }

  private static String evaluationResponse() {
    return "{\"schemaVersion\":1,\"status\":\"EVALUATED\",\"candidate\":{"
        + "\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
        + "\"companyId\":\"5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f\","
        + "\"generation\":0,"
        + "\"instrumentId\":\"eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410\","
        + "\"inputHash\":\""
        + INPUT_HASH
        + "\",\"projectionHash\":\""
        + PROJECTION_HASH
        + "\",\"lifecycleStateHash\":\""
        + LIFECYCLE_HASH
        + "\",\"policyHash\":\""
        + POLICY_HASH
        + "\",\"status\":\"MARK_ONLY\",\"quality\":\"MEDIUM\",\"confidencePpm\":600000,"
        + "\"fairValueRange\":{\"lowRaw\":100000,\"baseRaw\":200000,\"highRaw\":300000},"
        + "\"markPriceRaw\":200000,"
        + "\"components\":[{\"kind\":\"REVENUE\",\"configuredWeightPpm\":250000,"
        + "\"normalizedWeightPpm\":1000000,\"appliedMultiplePpm\":1500000,"
        + "\"valueRange\":{\"lowRaw\":100000,\"baseRaw\":200000,\"highRaw\":300000},"
        + "\"componentHash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}],"
        + "\"reasonCodes\":[\"REVENUE_AVAILABLE\"],\"candidateHash\":\""
        + CANDIDATE_HASH
        + "\"},\"diagnosticCode\":null}";
  }

  private static String evidenceHashResponse() {
    return "{\"schemaVersion\":1,\"status\":\"HASHED\",\"valuationEvidenceHash\":\""
        + MISSING_VALUATION_HASH
        + "\",\"diagnosticCode\":null}";
  }

  private static EconomyCompanyProjectionV1 projection() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "hegemony",
            "heavy-industry",
            Optional.of("heavy-industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(3_600_000_000L),
            OptionalLong.of(1_200_000_000L),
            OptionalLong.of(0L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList(),
            OptionalLong.empty(),
            OptionalLong.empty());
    EconomySectorClassificationV1 classified =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("manufacturing", EconomySectorRoleV1.MANUFACTURING),
            "rule-manufacturing",
            Collections.singletonList("rule-manufacturing"),
            EconomyAggregationKeyV1.forFactionSector("hegemony", "manufacturing"));
    return new EconomyCompanyProjectionService()
        .project(new EconomySectorClassificationBatchV1(Collections.singletonList(classified)), 12L)
        .companies()
        .get(0);
  }
}
