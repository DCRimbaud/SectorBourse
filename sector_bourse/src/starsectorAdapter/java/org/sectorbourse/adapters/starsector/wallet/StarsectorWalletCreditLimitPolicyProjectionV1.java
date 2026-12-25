/*
 * 职责：把钱包额度配置与余额映射为无状态 Rust ABI127/128 typed 请求，并还原策略/准入结果。
 * 边界：只读取配置布尔值、复制生成字段并构造 DTO，不选择默认策略或计算额度公式。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 额度公式。
 */
package org.sectorbourse.adapters.starsector.wallet;

import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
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

/** 钱包信用额度策略的 Starsector Rust 端口。 */
public final class StarsectorWalletCreditLimitPolicyProjectionV1 {
  static final String POLICY_VERSION = "wallet-credit-limit-v1";

  @FunctionalInterface
  interface ResolveDelivery {
    ResponseEnvelopeV1T invoke(SxbWalletCreditLimitPolicyResolveRequestV1T request);
  }

  @FunctionalInterface
  interface EvaluateDelivery {
    ResponseEnvelopeV1T invoke(SxbWalletCreditLimitPolicyEvaluateRequestV1T request);
  }

  public static final StarsectorWalletCreditLimitPolicyProjectionV1 INSTANCE =
      new StarsectorWalletCreditLimitPolicyProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.RESOLVE_WALLET_CREDIT_LIMIT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "wallet-credit-limit-resolve"),
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.EVALUATE_WALLET_CREDIT_LIMIT,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "wallet-credit-limit-evaluate:" + request.getBalanceMinorUnits()),
          LunaSettingsBridge::normalizeMergedSettingsJson);

  private final ResolveDelivery resolveDelivery;
  private final EvaluateDelivery evaluateDelivery;
  private final LunaSettingsBridge.MergedSettingsNormalizerV1 normalizer;

  /** 使用显式 typed 调用端口创建投影器，供生产桥接和离线协议测试复用。 */
  public StarsectorWalletCreditLimitPolicyProjectionV1(
      ResolveDelivery resolveDelivery, EvaluateDelivery evaluateDelivery) {
    this(resolveDelivery, evaluateDelivery, LunaSettingsBridge::normalizeMergedSettingsJson);
  }

  /** 使用显式 typed 调用与合并设置规范化端口创建投影器。 */
  public StarsectorWalletCreditLimitPolicyProjectionV1(
      ResolveDelivery resolveDelivery,
      EvaluateDelivery evaluateDelivery,
      LunaSettingsBridge.MergedSettingsNormalizerV1 normalizer) {
    this.resolveDelivery = Objects.requireNonNull(resolveDelivery, "resolveDelivery");
    this.evaluateDelivery = Objects.requireNonNull(evaluateDelivery, "evaluateDelivery");
    this.normalizer = Objects.requireNonNull(normalizer, "normalizer");
  }

  /** 从合并模组设置文本读取配置布尔值并调用 Rust 冻结钱包额度策略。 */
  public WalletCreditLimitPolicyV1 resolve(String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    SxbOp157NormalizeMergedSettingsJsonResultV1T normalized;
    try {
      normalized =
          Objects.requireNonNull(normalizer.normalize(mergedSettingsJson), "normalized settings");
    } catch (RuntimeException failure) {
      throw new IllegalStateException("wallet credit limit settings are not strict JSON", failure);
    }
    SxbWalletCreditLimitPolicyResolveRequestV1T request =
        new SxbWalletCreditLimitPolicyResolveRequestV1T();
    request.setHasConfiguredExtended(normalized.getHasWalletExtendCreditLimit());
    if (normalized.getHasWalletExtendCreditLimit()) {
      request.setConfiguredExtended(normalized.getWalletExtendCreditLimit());
    }
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              resolveDelivery.invoke(request), "wallet credit limit resolve response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("wallet credit limit resolve native call failed", failure);
    }
    return parseResolveResponse(response);
  }

  /** 把冻结策略与余额交给 Rust 判定是否允许进入钱包边界。 */
  public boolean allows(WalletCreditLimitPolicyV1 policy, Money balance) {
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(balance, "balance");
    if (!POLICY_VERSION.equals(policy.policyVersion())) {
      throw new IllegalArgumentException("wallet credit limit policy version is unsupported");
    }
    SxbWalletCreditLimitPolicyEvaluateRequestV1T request =
        new SxbWalletCreditLimitPolicyEvaluateRequestV1T();
    request.setPolicyVersion(POLICY_VERSION);
    request.setExtended(policy.isExtended());
    request.setBalanceMinorUnits(balance.minorUnits());
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              evaluateDelivery.invoke(request), "wallet credit limit evaluate response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("wallet credit limit evaluate native call failed", failure);
    }
    return parseEvaluateResponse(response, policy.policyVersion());
  }

  static WalletCreditLimitPolicyV1 parseResolveResponse(ResponseEnvelopeV1T response) {
    Objects.requireNonNull(response, "wallet credit limit resolve response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      throw new IllegalArgumentException(diagnostic(response));
    }
    if (response.getStatus() != LiveStatus.RESOLVED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("wallet credit limit resolve payload is inconsistent");
    }
    SxbOp127ResolveWalletCreditLimitResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp127(response);
    if (!result.getHasExtended()
        || !result.getHasMaximumBalanceMinorUnits()
        || !POLICY_VERSION.equals(result.getPolicyVersion())
        || result.getMaximumBalanceMinorUnits() <= 0L
        || result.getMaximumBalanceMinorUnits() % Money.MONEY_SCALE != 0L) {
      throw new IllegalStateException("wallet credit limit resolve payload is inconsistent");
    }
    return new WalletCreditLimitPolicyV1(
        result.getPolicyVersion(), result.getExtended(), result.getMaximumBalanceMinorUnits());
  }

  static boolean parseEvaluateResponse(ResponseEnvelopeV1T response, String expectedPolicyVersion) {
    Objects.requireNonNull(response, "wallet credit limit evaluate response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      throw new IllegalArgumentException(diagnostic(response));
    }
    if (response.getStatus() != LiveStatus.EVALUATED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("wallet credit limit evaluate payload is inconsistent");
    }
    SxbOp128EvaluateWalletCreditLimitResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp128(response);
    if (!result.getHasAllowed()
        || !Objects.equals(expectedPolicyVersion, result.getPolicyVersion())) {
      throw new IllegalStateException("wallet credit limit evaluate payload is inconsistent");
    }
    return result.getAllowed();
  }

  private static String diagnostic(ResponseEnvelopeV1T response) {
    String diagnostic = response.getDiagnosticCode();
    if (diagnostic == null || diagnostic.isEmpty()) {
      diagnostic = response.getDiagnostic();
    }
    if (diagnostic == null || diagnostic.isEmpty()) {
      throw new IllegalStateException("wallet credit limit failure payload is inconsistent");
    }
    return diagnostic;
  }
}
