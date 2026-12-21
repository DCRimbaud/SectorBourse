/*
 * 职责：把钱包额度配置与余额转发给无状态 Rust ABI127/128，并严格投影策略和准入结果。
 * 边界：只提取原始 JSON 值、校验协议字段和构造 DTO，不选择默认策略、上限或余额公式。
 * 失败语义：Rust 拒绝或响应畸形时 fail-closed，禁止回退到 Java 额度公式。
 */
package org.sectorbourse.adapters.starsector.wallet;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;

/** 钱包信用额度策略的 Starsector Rust 端口。 */
public final class StarsectorWalletCreditLimitPolicyProjectionV1 {
  static final String POLICY_VERSION = "wallet-credit-limit-v1";
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESOLVE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "policyVersion",
                  "extended",
                  "maximumBalanceMinorUnits",
                  "diagnosticCode")));
  private static final Set<String> EVALUATE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion", "status", "policyVersion", "allowed", "diagnosticCode")));

  public static final StarsectorWalletCreditLimitPolicyProjectionV1 INSTANCE =
      new StarsectorWalletCreditLimitPolicyProjectionV1(
          SectorBourseNativeBridge::resolveWalletCreditLimitPolicy,
          SectorBourseNativeBridge::evaluateWalletCreditLimitPolicy);

  private final UnaryOperator<String> resolveCall;
  private final UnaryOperator<String> evaluateCall;

  /** 使用显式原生调用端口创建投影器，供生产桥接和离线协议测试复用。 */
  public StarsectorWalletCreditLimitPolicyProjectionV1(
      UnaryOperator<String> resolveCall, UnaryOperator<String> evaluateCall) {
    this.resolveCall = Objects.requireNonNull(resolveCall, "resolveCall");
    this.evaluateCall = Objects.requireNonNull(evaluateCall, "evaluateCall");
  }

  /** 从合并模组设置文本解析 Rust 冻结的钱包额度策略。 */
  public WalletCreditLimitPolicyV1 resolve(String mergedSettingsJson) {
    Objects.requireNonNull(mergedSettingsJson, "mergedSettingsJson");
    Map<String, Object> merged;
    try {
      merged = StrictJson.parseObject(mergedSettingsJson);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("wallet credit limit settings are not strict JSON", failure);
    }
    Object wallet = merged.get("wallet");
    Map<?, ?> source = wallet instanceof Map ? (Map<?, ?>) wallet : merged;
    Object configured = source.get(StarsectorWalletCreditLimitSettings.EXTEND_CREDIT_LIMIT_KEY);
    JSONObject request = new JSONObject();
    putJson(
        request,
        "configuredExtended",
        configured instanceof Boolean ? configured : JSONObject.NULL);
    return parseResolveResponse(call(resolveCall, request.toString(), "resolve"));
  }

  /** 把冻结策略与余额交给 Rust 判定是否允许进入钱包边界。 */
  public boolean allows(WalletCreditLimitPolicyV1 policy, Money balance) {
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(balance, "balance");
    if (!POLICY_VERSION.equals(policy.policyVersion())) {
      throw new IllegalArgumentException("wallet credit limit policy version is unsupported");
    }
    JSONObject request = new JSONObject();
    putJson(request, "policyVersion", POLICY_VERSION);
    putJson(request, "extended", policy.isExtended());
    putJson(request, "balanceMinorUnits", balance.minorUnits());
    return parseEvaluateResponse(
        call(evaluateCall, request.toString(), "evaluate"), policy.policyVersion());
  }

  private static void putJson(JSONObject object, String key, Object value) {
    try {
      object.put(key, value);
    } catch (JSONException failure) {
      throw new IllegalStateException("wallet credit limit request could not be encoded", failure);
    }
  }

  private static String call(
      UnaryOperator<String> nativeCall, String requestJson, String operation) {
    try {
      return nativeCall.apply(requestJson);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException(
          "wallet credit limit " + operation + " native call failed", failure);
    }
  }

  static WalletCreditLimitPolicyV1 parseResolveResponse(String response) {
    Map<String, Object> root = parseRoot(response, "resolve");
    requireExactFields(root, RESOLVE_FIELDS, "resolve");
    Object status = root.get("status");
    Object policyVersion = root.get("policyVersion");
    Object extended = root.get("extended");
    Object maximumBalance = root.get("maximumBalanceMinorUnits");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || policyVersion != null
          || extended != null
          || maximumBalance != null) {
        throw new IllegalStateException("wallet credit limit failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"RESOLVED".equals(status)
        || diagnostic != null
        || !POLICY_VERSION.equals(policyVersion)
        || !(extended instanceof Boolean)
        || !(maximumBalance instanceof Long)
        || ((Long) maximumBalance).longValue() <= 0L
        || ((Long) maximumBalance).longValue() % Money.MONEY_SCALE != 0L) {
      throw new IllegalStateException("wallet credit limit resolve payload is inconsistent");
    }
    return new WalletCreditLimitPolicyV1(
        (String) policyVersion,
        ((Boolean) extended).booleanValue(),
        ((Long) maximumBalance).longValue());
  }

  static boolean parseEvaluateResponse(String response, String expectedPolicyVersion) {
    Map<String, Object> root = parseRoot(response, "evaluate");
    requireExactFields(root, EVALUATE_FIELDS, "evaluate");
    Object status = root.get("status");
    Object policyVersion = root.get("policyVersion");
    Object allowed = root.get("allowed");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || policyVersion != null
          || allowed != null) {
        throw new IllegalStateException("wallet credit limit failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"EVALUATED".equals(status)
        || diagnostic != null
        || !Objects.equals(expectedPolicyVersion, policyVersion)
        || !(allowed instanceof Boolean)) {
      throw new IllegalStateException("wallet credit limit evaluate payload is inconsistent");
    }
    return ((Boolean) allowed).booleanValue();
  }

  private static Map<String, Object> parseRoot(String response, String operation) {
    if (response == null) {
      throw new IllegalStateException("wallet credit limit " + operation + " response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "wallet credit limit " + operation + " response is not strict JSON", failure);
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("wallet credit limit schema is unsupported");
    }
    return root;
  }

  private static void requireExactFields(
      Map<String, Object> root, Set<String> expected, String operation) {
    if (!root.keySet().equals(expected)) {
      throw new IllegalStateException(
          "wallet credit limit " + operation + " response fields are not canonical");
    }
  }
}
