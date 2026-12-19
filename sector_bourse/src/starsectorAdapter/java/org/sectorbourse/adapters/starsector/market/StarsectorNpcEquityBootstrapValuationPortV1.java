/*
 * 职责：把 NPC bootstrap 政策读取和单公司估值请求转发给无状态 Rust ABI。
 * 边界：只序列化原始经营/停产字段并严格解析结果，不计算市值、参考价、扣减或政策哈希。
 * 失败语义：Rust 语义拒绝抛出 IllegalArgumentException；畸形协议抛出 IllegalStateException。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.market.Price;

/** NPC bootstrap 估值的 Starsector Rust 端口。 */
public final class StarsectorNpcEquityBootstrapValuationPortV1
    implements NpcEquityBootstrapValuationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> POLICY_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "policyVersion",
          "minimumMarketCapCredits",
          "maximumMarketCapCredits",
          "policyHash",
          "diagnosticCode");
  private static final Set<String> EVALUATION_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "policyVersion",
          "policyHash",
          "marketCapCredits",
          "adjustedMarketCapCredits",
          "repricingPolicyVersion",
          "repricingDeductionCredits",
          "repricingApplied",
          "repricingFlooredAtMinimum",
          "fundamentalReferencePriceRaw",
          "diagnosticCode");

  private final PolicyV1 policy;
  private final UnaryOperator<String> evaluateCall;

  /** 使用 Rust 默认政策范围创建估值端口。 */
  public StarsectorNpcEquityBootstrapValuationPortV1() {
    this(
        SectorBourseNativeBridge::readNpcEquityBootstrapValuationPolicy,
        SectorBourseNativeBridge::evaluateNpcEquityBootstrapValuation);
  }

  /**
   * 创建使用生产 JNI 边界的估值端口。
   *
   * @param minimumMarketCapCredits 正模型市值下限
   * @param maximumMarketCapCredits 不低于下限的模型市值上限
   */
  public StarsectorNpcEquityBootstrapValuationPortV1(
      long minimumMarketCapCredits, long maximumMarketCapCredits) {
    this(
        minimumMarketCapCredits,
        maximumMarketCapCredits,
        SectorBourseNativeBridge::readNpcEquityBootstrapValuationPolicy,
        SectorBourseNativeBridge::evaluateNpcEquityBootstrapValuation);
  }

  /** 使用显式原生调用函数创建端口，供离线协议测试。 */
  StarsectorNpcEquityBootstrapValuationPortV1(
      long minimumMarketCapCredits,
      long maximumMarketCapCredits,
      UnaryOperator<String> policyCall,
      UnaryOperator<String> evaluateCall) {
    Objects.requireNonNull(policyCall, "policyCall");
    this.evaluateCall = Objects.requireNonNull(evaluateCall, "evaluateCall");
    String request =
        "{\"minimumMarketCapCredits\":"
            + minimumMarketCapCredits
            + ",\"maximumMarketCapCredits\":"
            + maximumMarketCapCredits
            + "}";
    this.policy = parsePolicy(invoke(policyCall, request));
  }

  private StarsectorNpcEquityBootstrapValuationPortV1(
      UnaryOperator<String> policyCall, UnaryOperator<String> evaluateCall) {
    Objects.requireNonNull(policyCall, "policyCall");
    this.evaluateCall = Objects.requireNonNull(evaluateCall, "evaluateCall");
    this.policy = parsePolicy(invoke(policyCall, "{}"));
  }

  @Override
  public PolicyV1 policy() {
    return policy;
  }

  @Override
  public EvaluationV1 evaluate(
      EconomyCompanyProjectionV1 projection,
      IndustryDisruptionProjectionV1 disruption,
      long sharesOutstandingUnits,
      boolean candidateMarkAvailable) {
    Objects.requireNonNull(projection, "projection");
    Long exposure =
        disruption != null && disruption.knownTotalExposureMinorUnits().isPresent()
            ? Long.valueOf(disruption.knownTotalExposureMinorUnits().getAsLong())
            : null;
    String request =
        evaluationRequest(
            policy,
            projection.role().name(),
            projection.income(),
            projection.upkeep(),
            candidateMarkAvailable,
            sharesOutstandingUnits,
            projection.instrument().instrumentSpec().tickSize().raw(),
            disruption != null && disruption.fullyComplete(),
            exposure);
    return parseEvaluation(invoke(evaluateCall, request), policy);
  }

  static String evaluationRequest(
      PolicyV1 policy,
      String role,
      EconomyMetricAggregateV1 income,
      EconomyMetricAggregateV1 upkeep,
      boolean candidateMarkAvailable,
      long sharesOutstandingUnits,
      long tickSizeRaw,
      boolean disruptionComplete,
      Long totalExposureMinorUnits) {
    Objects.requireNonNull(policy, "policy");
    requireText(role, "role");
    Objects.requireNonNull(income, "income");
    Objects.requireNonNull(upkeep, "upkeep");
    StringBuilder request =
        new StringBuilder(384)
            .append("{\"minimumMarketCapCredits\":")
            .append(policy.minimumMarketCapCredits())
            .append(",\"maximumMarketCapCredits\":")
            .append(policy.maximumMarketCapCredits())
            .append(",\"role\":\"")
            .append(role)
            .append("\",\"income\":");
    appendMetric(request, income);
    request.append(",\"upkeep\":");
    appendMetric(request, upkeep);
    request
        .append(",\"candidateMarkAvailable\":")
        .append(candidateMarkAvailable)
        .append(",\"sharesOutstandingUnits\":")
        .append(sharesOutstandingUnits)
        .append(",\"tickSizeRaw\":")
        .append(tickSizeRaw)
        .append(",\"disruption\":{\"fullyComplete\":")
        .append(disruptionComplete);
    request.append(",\"knownTotalExposureMinorUnits\":");
    if (totalExposureMinorUnits != null) {
      request.append(totalExposureMinorUnits.longValue());
    } else {
      request.append("null");
    }
    request.append("}}");
    return request.toString();
  }

  private static void appendMetric(StringBuilder request, EconomyMetricAggregateV1 metric) {
    request
        .append("{\"knownSumMinorUnits\":")
        .append(metric.knownSumMinorUnits())
        .append(",\"sourceCount\":")
        .append(metric.sourceCount())
        .append(",\"presentSourceCount\":")
        .append(metric.presentSourceCount())
        .append('}');
  }

  private static String invoke(UnaryOperator<String> call, String request) {
    try {
      return call.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("NPC bootstrap valuation native call failed", failure);
    }
  }

  static PolicyV1 parsePolicy(String response) {
    Map<String, Object> root = strictObject(response, POLICY_FIELDS, "bootstrap policy");
    requireSchema(root);
    String status = requiredText(root, "status");
    String diagnostic = nullableText(root, "diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"POLICY_AVAILABLE".equals(status) || diagnostic != null) {
      throw new IllegalStateException("NPC bootstrap policy status is invalid");
    }
    try {
      return new PolicyV1(
          requiredText(root, "policyVersion"),
          requiredLong(root, "minimumMarketCapCredits"),
          requiredLong(root, "maximumMarketCapCredits"),
          requiredText(root, "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("NPC bootstrap policy payload is invalid", failure);
    }
  }

  static EvaluationV1 parseEvaluation(String response, PolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    Map<String, Object> root = strictObject(response, EVALUATION_FIELDS, "bootstrap evaluation");
    requireSchema(root);
    String status = requiredText(root, "status");
    String diagnostic = nullableText(root, "diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"EVALUATED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("NPC bootstrap evaluation status is invalid");
    }
    String version = requiredText(root, "policyVersion");
    String hash = requiredText(root, "policyHash");
    if (!version.equals(policy.policyVersion()) || !hash.equals(policy.policyHash())) {
      throw new IllegalStateException("NPC bootstrap evaluation policy identity differs");
    }
    OptionalLong marketCap = optionalLong(root, "marketCapCredits");
    OptionalLong adjusted = optionalLong(root, "adjustedMarketCapCredits");
    String repricingPolicy = nullableText(root, "repricingPolicyVersion");
    Optional<String> repricingPolicyVersion =
        repricingPolicy == null ? Optional.<String>empty() : Optional.of(repricingPolicy);
    OptionalLong deduction = optionalLong(root, "repricingDeductionCredits");
    boolean applied = requiredBoolean(root, "repricingApplied");
    boolean floored = requiredBoolean(root, "repricingFlooredAtMinimum");
    Long referenceRaw = nullableLong(root, "fundamentalReferencePriceRaw");
    Optional<Price> reference =
        referenceRaw == null
            ? Optional.<Price>empty()
            : Optional.of(Price.ofRaw(referenceRaw.longValue()));
    try {
      return new EvaluationV1(
          version,
          hash,
          marketCap,
          adjusted,
          repricingPolicyVersion,
          deduction,
          applied,
          floored,
          reference);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("NPC bootstrap evaluation payload is invalid", failure);
    }
  }

  private static Map<String, Object> strictObject(
      String response, Set<String> fields, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " response is not strict JSON", failure);
    }
    if (!root.keySet().equals(fields)) {
      throw new IllegalStateException(label + " response fields are not canonical");
    }
    return root;
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("NPC bootstrap response schema is unsupported");
    }
  }

  private static String requiredText(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(field + " must be a non-empty string");
    }
    return (String) value;
  }

  private static String requireText(String value, String field) {
    if (Objects.requireNonNull(value, field).trim().isEmpty()) {
      throw new IllegalArgumentException(field + " must not be blank");
    }
    return value;
  }

  private static String nullableText(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(field + " must be a non-empty string or null");
    }
    return (String) value;
  }

  private static long requiredLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException(field + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static Long nullableLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof Long)) {
      throw new IllegalStateException(field + " must be an integer or null");
    }
    return (Long) value;
  }

  private static OptionalLong optionalLong(Map<String, Object> root, String field) {
    Long value = nullableLong(root, field);
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }

  private static boolean requiredBoolean(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException(field + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static String requireDiagnostic(String diagnostic) {
    if (diagnostic == null) {
      throw new IllegalStateException("INVALID_INPUT requires diagnosticCode");
    }
    return diagnostic;
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
