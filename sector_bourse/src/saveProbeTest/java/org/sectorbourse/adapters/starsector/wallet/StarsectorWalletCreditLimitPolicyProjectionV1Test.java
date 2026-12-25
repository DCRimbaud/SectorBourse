/*
 * 测试职责：验证钱包额度 ABI127/128 typed 请求、策略投影和 fail-closed。
 * 边界：使用纯配置与假 typed 响应，不读取 LunaLib、游戏钱包或存档。
 */
package org.sectorbourse.adapters.starsector.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp127ResolveWalletCreditLimitResultV1T;
import sxb.protocol.SxbOp128EvaluateWalletCreditLimitResultV1T;
import sxb.protocol.SxbOp157NormalizeMergedSettingsJsonResultV1T;
import sxb.protocol.SxbWalletCreditLimitPolicyEvaluateRequestV1T;
import sxb.protocol.SxbWalletCreditLimitPolicyResolveRequestV1T;

class StarsectorWalletCreditLimitPolicyProjectionV1Test {
  @Test
  void resolvesRawConfigurationThroughGeneratedTypedRequest() {
    AtomicReference<SxbWalletCreditLimitPolicyResolveRequestV1T> captured =
        new AtomicReference<SxbWalletCreditLimitPolicyResolveRequestV1T>();
    StarsectorWalletCreditLimitPolicyProjectionV1 projection =
        new StarsectorWalletCreditLimitPolicyProjectionV1(
            request -> {
              captured.set(request);
              return resolvedResponse(false, 21_474_836_470_000L);
            },
            request -> {
              throw new AssertionError("unexpected evaluate call");
            },
            normalizer(true, false));
    WalletCreditLimitPolicyV1 policy =
        projection.resolve(
            "{\"wallet\":{\""
                + StarsectorWalletCreditLimitSettings.EXTEND_CREDIT_LIMIT_KEY
                + "\":false}}");

    assertTrue(captured.get().getHasConfiguredExtended());
    assertFalse(captured.get().getConfiguredExtended());
    assertEquals("wallet-credit-limit-v1", policy.policyVersion());
    assertFalse(policy.isExtended());
    assertEquals(21_474_836_470_000L, policy.maximumBalanceMinorUnits());
    assertEquals(Money.ofMinorUnits(21_474_836_470_000L), policy.maximumBalance());
  }

  @Test
  void forwardsMissingOrNonBooleanSettingAsAbsentForRustDefault() {
    AtomicReference<SxbWalletCreditLimitPolicyResolveRequestV1T> captured =
        new AtomicReference<SxbWalletCreditLimitPolicyResolveRequestV1T>();
    StarsectorWalletCreditLimitPolicyProjectionV1 projection =
        new StarsectorWalletCreditLimitPolicyProjectionV1(
            request -> {
              captured.set(request);
              return resolvedResponse(true, 9_223_372_036_854_770_000L);
            },
            request -> {
              throw new AssertionError("unexpected evaluate call");
            },
            normalizer(false, false));

    WalletCreditLimitPolicyV1 policy =
        projection.resolve(
            "{\""
                + StarsectorWalletCreditLimitSettings.EXTEND_CREDIT_LIMIT_KEY
                + "\":\"not-a-boolean\"}");

    assertFalse(captured.get().getHasConfiguredExtended());
    assertTrue(policy.isExtended());
    assertEquals(9_223_372_036_854_770_000L, policy.maximumBalanceMinorUnits());
  }

  @Test
  void evaluatesBalanceThroughGeneratedTypedRequest() {
    AtomicReference<SxbWalletCreditLimitPolicyEvaluateRequestV1T> captured =
        new AtomicReference<SxbWalletCreditLimitPolicyEvaluateRequestV1T>();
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
    assertEquals("wallet-credit-limit-v1", captured.get().getPolicyVersion());
    assertTrue(captured.get().getExtended());
    assertEquals(21_474_836_470_000L, captured.get().getBalanceMinorUnits());
  }

  @Test
  void rejectsInvalidAndInconsistentTypedResponses() {
    ResponseEnvelopeV1T invalidResolve =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.RESOLVE_WALLET_CREDIT_LIMIT,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp127ResolveWalletCreditLimitResultV1T());
    invalidResolve.setDiagnosticCode("SXB-WALLET-CREDIT-LIMIT-REQUEST");
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorWalletCreditLimitPolicyProjectionV1.parseResolveResponse(invalidResolve));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseResolveResponse(
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.RESOLVE_WALLET_CREDIT_LIMIT,
                    LiveStatus.RESOLVED,
                    null,
                    new SxbOp127ResolveWalletCreditLimitResultV1T())));

    ResponseEnvelopeV1T invalidEvaluate =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.EVALUATE_WALLET_CREDIT_LIMIT,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp128EvaluateWalletCreditLimitResultV1T());
    invalidEvaluate.setDiagnosticCode("SXB-WALLET-CREDIT-LIMIT-POLICY");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseEvaluateResponse(
                invalidEvaluate, "wallet-credit-limit-v1"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorWalletCreditLimitPolicyProjectionV1.parseEvaluateResponse(
                evaluatedResponse("wallet-credit-limit-v2", true), "wallet-credit-limit-v1"));
  }

  private static ResponseEnvelopeV1T resolvedResponse(
      boolean extended, long maximumBalanceMinorUnits) {
    SxbOp127ResolveWalletCreditLimitResultV1T result =
        new SxbOp127ResolveWalletCreditLimitResultV1T();
    result.setPolicyVersion("wallet-credit-limit-v1");
    result.setHasExtended(true);
    result.setExtended(extended);
    result.setHasMaximumBalanceMinorUnits(true);
    result.setMaximumBalanceMinorUnits(maximumBalanceMinorUnits);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.RESOLVE_WALLET_CREDIT_LIMIT, LiveStatus.RESOLVED, null, result);
  }

  private static ResponseEnvelopeV1T evaluatedResponse(String policyVersion, boolean allowed) {
    SxbOp128EvaluateWalletCreditLimitResultV1T result =
        new SxbOp128EvaluateWalletCreditLimitResultV1T();
    result.setPolicyVersion(policyVersion);
    result.setHasAllowed(true);
    result.setAllowed(allowed);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.EVALUATE_WALLET_CREDIT_LIMIT, LiveStatus.EVALUATED, null, result);
  }

  private static LunaSettingsBridge.MergedSettingsNormalizerV1 normalizer(
      boolean present, boolean value) {
    SxbOp157NormalizeMergedSettingsJsonResultV1T result =
        new SxbOp157NormalizeMergedSettingsJsonResultV1T();
    result.setSchemaVersion(1L);
    result.setStatus("NORMALIZED");
    result.setSettings(new sxb.protocol.SxbMergedPlayerSettingsInputV1T());
    result.setHasWalletExtendCreditLimit(present);
    result.setWalletExtendCreditLimit(value);
    return mergedSettings -> result;
  }
}
