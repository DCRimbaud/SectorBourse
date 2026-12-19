/*
 * 职责：验证 READ_RISK 熔断证据的严格字段、observation fence 和失败关闭语义。
 * 边界：使用内存 Transport 替身，不加载 native DLL，不启动游戏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;

class LiveRuntimeClientRiskEvidenceTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String INITIALIZED =
      envelope("INITIALIZED", null, null, 1L, 0L, 1L, 5L, HASH, "null");
  private static final String CLOSED = envelope("CLOSED", null, null, 1L, 0L, 1L, 5L, HASH, "null");

  @Test
  void parsesRequiredCircuitBreakerEvidenceFromReadRisk() throws IOException {
    LiveRuntimeClientV1 client = client(resource("/fixtures/live-risk-read-with-breakers-v1.json"));
    try {
      LiveRuntimeClientV1.RiskReadResultV1 result =
          client.readRisk("acct", "stock-risk-retail-2x-v1", 0L);

      List<CircuitBreakerEvidenceV1> evidence = result.circuitBreakers();
      assertEquals(1, evidence.size());
      assertEquals("equity:test", evidence.get(0).instrumentId());
      assertEquals(CircuitBreakerModeV1.NORMAL, evidence.get(0).currentMode());
      assertEquals(1L, evidence.get(0).evaluationDay());
      assertEquals(5L, evidence.get(0).evaluationTick());
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsOldResponseWithoutCircuitBreakerField() {
    String resultWithoutEvidence = availableResultWithoutEvidence();
    LiveRuntimeClientV1 client = client(riskResponse(resultWithoutEvidence));
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () -> client.readRisk("acct", "stock-risk-retail-2x-v1", 0L));
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsInconsistentModeFlagsAndWrongObservationTime() {
    String inconsistent =
        breaker(
            "equity:test",
            1L,
            5L,
            "5",
            "4",
            "100000",
            "99000",
            "101000",
            "100500",
            "100000",
            "1",
            "2000000",
            "2000000",
            "9",
            "null",
            "null",
            "true",
            "false",
            "false",
            "NORMAL");
    assertRejected(inconsistent);

    String wrongTick =
        breaker(
            "equity:test",
            1L,
            4L,
            "5",
            "4",
            "100000",
            "99000",
            "101000",
            "100500",
            "100000",
            "1",
            "2000000",
            "2000000",
            "null",
            "null",
            "null",
            "false",
            "false",
            "false",
            "NORMAL");
    assertRejected(wrongTick);
  }

  @Test
  void rejectsMissingOrUnexpectedCircuitBreakerField() {
    String normal = normalBreaker();
    assertRejected(
        normal.replace(
            "\"currentMode\":\"NORMAL\"",
            "\"currentMode\":\"NORMAL\",\"evidenceHash\":\"" + HASH + "\""));
    assertRejected(normal.replace(",\"currentMode\":\"NORMAL\"", ""));
  }

  @Test
  void parsesRequestedRiskAccountProjectionAndRejectsSnapshotMismatch() {
    AtomicReference<String> lastRequest = new AtomicReference<String>("");
    LiveRuntimeClientV1 client =
        projectionClient(riskResponse(projectedUnavailableResult("[]")), lastRequest);
    try {
      LiveRuntimeClientV1.RiskReadResultV1 result =
          client.readRiskWithAccountProjection("acct", "stock-risk-retail-2x-v1", "equity:aaa");

      assertTrue(lastRequest.get().contains("\"includeRiskAccountProjection\":true"));
      assertTrue(lastRequest.get().contains("\"borrowInstrumentId\":\"equity:aaa\""));
      LiveRuntimeClientV1.RiskAccountProjectionRawV1 projection = result.riskAccountProjection();
      assertNotNull(projection);
      assertTrue(projection.riskPositionOrder().isEmpty());
      assertTrue(projection.borrowPools().isEmpty());
      assertTrue(projection.borrowContracts().isEmpty());
      assertEquals(2L, projection.activeRiskOrderCount());
      assertEquals(0L, projection.recalledContractCount());
      assertEquals(0L, projection.buyInRequiredContractCount());
    } finally {
      client.close();
    }

    LiveRuntimeClientV1 mismatch =
        projectionClient(
            riskResponse(projectedUnavailableResult("[\"equity:aaa\"]")),
            new AtomicReference<String>(""));
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () ->
              mismatch.readRiskWithAccountProjection(
                  "acct", "stock-risk-retail-2x-v1", "equity:aaa"));
    } finally {
      mismatch.close();
    }
  }

  private static void assertRejected(String breaker) {
    LiveRuntimeClientV1 client = client(riskResponse(availableResult("[" + breaker + "]")));
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () -> client.readRisk("acct", "stock-risk-retail-2x-v1", 0L));
    } finally {
      client.close();
    }
  }

  private static LiveRuntimeClientV1 client(String riskResponse) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientRiskEvidenceTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return INITIALIZED;
                  }
                  if ("readRisk".equals(name)) {
                    return riskResponse;
                  }
                  if ("close".equals(name)) {
                    return CLOSED;
                  }
                  if ("toString".equals(name)) {
                    return "RiskEvidenceTransport";
                  }
                  if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == arguments[0]);
                  }
                  throw new UnsupportedOperationException(name);
                });
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static LiveRuntimeClientV1 projectionClient(
      String riskResponse, AtomicReference<String> lastRequest) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientRiskEvidenceTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return INITIALIZED;
                  }
                  if ("readRisk".equals(name)) {
                    lastRequest.set((String) arguments[1]);
                    return riskResponse;
                  }
                  if ("close".equals(name)) {
                    return CLOSED;
                  }
                  if ("toString".equals(name)) {
                    return "RiskProjectionTransport";
                  }
                  if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == arguments[0]);
                  }
                  throw new UnsupportedOperationException(name);
                });
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static String riskResponse(String result) {
    return envelope("RISK_UNAVAILABLE", null, null, 1L, 0L, 1L, 5L, HASH, result);
  }

  private static String availableResult(String breakers) {
    return "{"
        + "\"evaluationStatus\":\"UNAVAILABLE\","
        + "\"riskStatus\":null,"
        + "\"reasonCode\":\"MISSING_MARK\","
        + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
        + "\"riskPolicyHash\":\""
        + HASH
        + "\","
        + "\"snapshot\":null,"
        + "\"circuitBreakers\":"
        + breakers
        + "}";
  }

  private static String projectedUnavailableResult(String positionOrder) {
    return "{"
        + "\"evaluationStatus\":\"UNAVAILABLE\","
        + "\"riskStatus\":null,"
        + "\"reasonCode\":\"MISSING_MARK\","
        + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
        + "\"riskPolicyHash\":\""
        + HASH
        + "\","
        + "\"snapshot\":null,"
        + "\"riskAccountProjection\":{"
        + "\"riskPositionOrder\":"
        + positionOrder
        + ","
        + "\"borrow\":{"
        + "\"pools\":[],\"contracts\":[],"
        + "\"recalledContractCount\":0,"
        + "\"buyInRequiredContractCount\":0,"
        + "\"borrowDataUnavailable\":false"
        + "},"
        + "\"activeRiskOrderCount\":2"
        + "},"
        + "\"circuitBreakers\":[]"
        + "}";
  }

  private static String availableResultWithoutEvidence() {
    return "{"
        + "\"evaluationStatus\":\"UNAVAILABLE\","
        + "\"riskStatus\":null,"
        + "\"reasonCode\":\"MISSING_MARK\","
        + "\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
        + "\"riskPolicyHash\":\""
        + HASH
        + "\","
        + "\"snapshot\":null"
        + "}";
  }

  private static String normalBreaker() {
    return breaker(
        "equity:test",
        1L,
        5L,
        "5",
        "4",
        "100000",
        "99000",
        "101000",
        "100500",
        "100000",
        "1",
        "2000000",
        "2000000",
        "null",
        "null",
        "null",
        "false",
        "false",
        "false",
        "NORMAL");
  }

  private static String breaker(
      String instrumentId,
      long evaluationDay,
      long evaluationTick,
      String lastTick,
      String lastAcceptedTick,
      String acceptedRiskPrice,
      String acceptedBid,
      String acceptedAsk,
      String observedPrice,
      String currentDayReference,
      String sampleCount,
      String normalVolatility,
      String latestMove,
      String pausedUntilTick,
      String dailyLimitDay,
      String cooldownUntilDay,
      String currentlyPaused,
      String currentlyDailyLimited,
      String currentlyInCooldown,
      String mode) {
    return "{"
        + "\"instrumentId\":\""
        + instrumentId
        + "\","
        + "\"evaluationDay\":"
        + evaluationDay
        + ","
        + "\"evaluationTick\":"
        + evaluationTick
        + ","
        + "\"stateSchemaVersion\":1,"
        + "\"policyId\":\""
        + CircuitBreakerEvidenceV1.RETAIL_POLICY_ID
        + "\","
        + "\"policySchemaVersion\":1,"
        + "\"abnormalTickMoveBpsRaw\":6000000,"
        + "\"volatilityMultiple\":3,"
        + "\"volatilityLookbackTicks\":20,"
        + "\"pauseTicks\":3,"
        + "\"dailyLimitMoveBpsRaw\":12000000,"
        + "\"multiDayLimitMoveBpsRaw\":25000000,"
        + "\"cooldownDays\":3,"
        + "\"lastTick\":"
        + lastTick
        + ","
        + "\"lastDay\":1,"
        + "\"lastAcceptedTick\":"
        + lastAcceptedTick
        + ","
        + "\"lastAcceptedRiskPriceRaw\":"
        + acceptedRiskPrice
        + ","
        + "\"lastAcceptedBidRaw\":"
        + acceptedBid
        + ","
        + "\"lastAcceptedAskRaw\":"
        + acceptedAsk
        + ","
        + "\"lastObservedPriceRaw\":"
        + observedPrice
        + ","
        + "\"currentDayReferencePriceRaw\":"
        + currentDayReference
        + ","
        + "\"recentMoveSampleCount\":"
        + sampleCount
        + ","
        + "\"recentNormalVolatilityBpsRaw\":"
        + normalVolatility
        + ","
        + "\"latestRecentMoveBpsRaw\":"
        + latestMove
        + ","
        + "\"pausedUntilTick\":"
        + pausedUntilTick
        + ","
        + "\"dailyLimitDay\":"
        + dailyLimitDay
        + ","
        + "\"cooldownUntilDay\":"
        + cooldownUntilDay
        + ","
        + "\"currentlyPaused\":"
        + currentlyPaused
        + ","
        + "\"currentlyDailyLimited\":"
        + currentlyDailyLimited
        + ","
        + "\"currentlyInCooldown\":"
        + currentlyInCooldown
        + ","
        + "\"currentMode\":\""
        + mode
        + "\"}";
  }

  private static String envelope(
      String status,
      String diagnosticCode,
      String diagnostic,
      Long handleId,
      long sequence,
      long dayId,
      long tick,
      String stateHash,
      String result) {
    return "{"
        + "\"status\":\""
        + status
        + "\","
        + "\"diagnosticCode\":"
        + jsonString(diagnosticCode)
        + ","
        + "\"diagnostic\":"
        + jsonString(diagnostic)
        + ","
        + "\"handleId\":"
        + handleId
        + ","
        + "\"sequence\":"
        + sequence
        + ","
        + "\"generation\":\"0000000001\","
        + "\"dayId\":"
        + dayId
        + ","
        + "\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + tick
        + ","
        + "\"stateHash\":\""
        + stateHash
        + "\","
        + "\"result\":"
        + result
        + ","
        + "\"snapshotJson\":null"
        + "}";
  }

  private static String jsonString(String value) {
    return value == null ? "null" : "\"" + value + "\"";
  }

  private static String resource(String path) throws IOException {
    try (InputStream input = LiveRuntimeClientRiskEvidenceTest.class.getResourceAsStream(path)) {
      if (input == null) {
        throw new IOException("test resource is missing: " + path);
      }
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
