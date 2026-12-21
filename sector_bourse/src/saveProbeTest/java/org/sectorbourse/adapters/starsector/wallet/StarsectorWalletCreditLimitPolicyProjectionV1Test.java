/*
 * 测试职责：验证钱包额度 ABI127/128 请求、严格投影、默认值透传和 fail-closed。
 * 边界：使用纯 JSON 与假原生响应，不读取 LunaLib、游戏钱包或存档。
 */
package org.sectorbourse.adapters.starsector.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;

class StarsectorWalletCreditLimitPolicyProjectionV1Test {
  @Test
  void resolvesRawConfigurationAndProjectsFrozenPolicy() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorWalletCreditLimitPolicyProjectionV1 projection =
        new StarsectorWalletCreditLimitPolicyProjectionV1(
            request -> {
              captured.set(request);
              return resolvedResponse(false, 21_474_836_470_000L);
            },
            request -> {
              throw new AssertionError("unexpected evaluate call");
            });
    WalletCreditLimitPolicyV1 policy =
        projection.resolve(
            "{\"wallet\":{\""
                + StarsectorWalletCreditLimitSettings.EXTEND_CREDIT_LIMIT_KEY
                + "\":false}}");

    Map<String, Object> request = StrictJson.parseObject(captured.get());
    assertEquals(Boolean.FALSE, request.get("configuredExtended"));
    assertEquals("wallet-credit-limit-v1", policy.policyVersion());
    assertFalse(policy.isExtended());
    assertEquals(21_474_836_470_000L, policy.maximumBalanceMinorUnits());
    assertEquals(Money.ofMinorUnits(21_474_836_470_000L), policy.maximumBalance());
  }

  @Test
  void forwardsMissingOrNonBooleanSettingAsNullForRustDefault() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorWalletCreditLimitPolicyProjectionV1 projection =
        new StarsectorWalletCreditLimitPolicyProjectionV1(
            request -> {
              captured.set(request);
              return resolvedResponse(true, 9_223_372_036_854_770_000L);
            },
            request -> {
              throw new AssertionError("unexpected evaluate call");
            });

    WalletCreditLimitPolicyV1 policy =
        projection.resolve(
            "{\""
                + StarsectorWalletCreditLimitSettings.EXTEND_CREDIT_LIMIT_KEY
                + "\":\"not-a-boolean\"}");

    Map<String, Object> request = StrictJson.parseObject(captured.get());
    assertTrue(request.containsKey("configuredExtended"));
    assertNull(request.get("configuredExtended"));
    assertTrue(policy.isExtended());
    assertEquals(9_223_372_036_854_770_000L, policy.maximumBalanceMinorUnits());
  }

  @Test
  void evaluatesBalanceThroughRustAndRequiresMatchingPolicyVersion() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorWalletCreditLimitPolicyProjectionV1 projection =
        new StarsectorWalletCreditLimitPolicyProjectionV1(
            request -> {
              throw new AssertionError("unexpected resolve call");
            },
            request -> {
              captured.set(request);
              return evaluatedResponse("wallet-credit-limit-v1", true);
            });
    WalletCreditLimitPolicyV1 policy =
        new WalletCreditLimitPolicyV1("wallet-credit-limit-v1", true, 9_223_372_036_854_770_000L);

    assertTrue(projection.allows(policy, Money.ofMinorUnits(21_474_836_470_000L)));
    Map<String, Object> request = StrictJson.parseObject(captured.get());
    assertEquals("wallet-credit-limit-v1", request.get("policyVersion"));
    assertEquals(Boolean.TRUE, request.get("extended"));
    assertEquals(Long.valueOf(21_474_836_470_000L), request.get("balanceMinorUnits"));
  }

  @Test
  void rejectsMalformedInconsistentAndUnknownResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseResolveResponse(
                invalidResolveResponse("SXB-WALLET-CREDIT-LIMIT-REQUEST")));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorWalletCreditLimitPolicyProjectionV1.parseResolveResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseResolveResponse(
                resolvedResponse(false, 1L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseEvaluateResponse(
                invalidEvaluateResponse("SXB-WALLET-CREDIT-LIMIT-POLICY"),
                "wallet-credit-limit-v1"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseEvaluateResponse(
                evaluatedResponse("wallet-credit-limit-v2", true), "wallet-credit-limit-v1"));
  }

  private static String resolvedResponse(boolean extended, long maximumBalanceMinorUnits) {
    return "{\"schemaVersion\":1,\"status\":\"RESOLVED\","
        + "\"policyVersion\":\"wallet-credit-limit-v1\","
        + "\"extended\":"
        + extended
        + ",\"maximumBalanceMinorUnits\":"
        + maximumBalanceMinorUnits
        + ",\"diagnosticCode\":null}";
  }

  private static String invalidResolveResponse(String diagnosticCode) {
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
        + "\"policyVersion\":null,\"extended\":null,"
        + "\"maximumBalanceMinorUnits\":null,\"diagnosticCode\":"
        + "\""
        + diagnosticCode
        + "\""
        + "}";
  }

  private static String evaluatedResponse(String policyVersion, boolean allowed) {
    return "{\"schemaVersion\":1,\"status\":\"EVALUATED\",\"policyVersion\":"
        + "\""
        + policyVersion
        + "\""
        + ",\"allowed\":"
        + allowed
        + ",\"diagnosticCode\":null}";
  }

  private static String invalidEvaluateResponse(String diagnosticCode) {
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
        + "\"policyVersion\":null,\"allowed\":null,\"diagnosticCode\":"
        + "\""
        + diagnosticCode
        + "\""
        + "}";
  }
}
