/*
 * 职责：把 core runtime 与公司目录迁移的组合身份请求转发给 Rust ABI113，并严格解析闭合结果。
 * 边界：只序列化不可变输入、调用原生端口和复制返回值，不实现组件命名、单/多 lane 公式或哈希回退。
 * 失败语义：畸形协议、字段集合不符、非法组件闭包或 Rust 拒绝全部 fail closed。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.application.company.CompanyCatalogIdentityMigrationServiceV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeCompositionIdentityV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeComponentV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;

/** runtime 组件身份与组合摘要的 Starsector Rust 适配器。 */
public final class StarsectorRuntimeCompositionIdentityPortV1
    implements CoreSessionRuntimeCompositionIdentityV1.PortV1,
        CompanyCatalogIdentityMigrationServiceV1.PortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      fields("schemaVersion", "status", "components", "compositionHash", "diagnosticCode");
  private static final Set<String> COMPONENT_FIELDS = fields("componentName", "componentId");

  /** 生产原生化实例。 */
  public static final StarsectorRuntimeCompositionIdentityPortV1 INSTANCE =
      new StarsectorRuntimeCompositionIdentityPortV1(
          SectorBourseNativeBridge::deriveRuntimeCompositionIdentity);

  private final UnaryOperator<String> nativeCall;

  /**
   * 使用显式原生调用函数创建端口，供不加载 DLL 的 ABI113 协议测试使用。
   *
   * @param nativeCall 只接收严格请求 JSON 的无状态原生调用
   */
  StarsectorRuntimeCompositionIdentityPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1 deriveRuntimeIdentity(
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration) {
    String request =
        deriveRequest(
            runtimeId, generationId, markets, impactPolicy, reservationPolicy, configuration);
    return parseDerivedResponse(invoke(nativeCall, request));
  }

  @Override
  public String recoverPortfolioCompositionHash(
      String runtimeId,
      GenerationId generationId,
      RuntimeFillPortfolioSnapshotV1 portfolio,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<String> componentIds) {
    String request =
        recoveredPortfolioRequest(
            runtimeId, generationId, portfolio, impactPolicy, reservationPolicy, componentIds);
    return parseRecoveredResponse(invoke(nativeCall, request));
  }

  static String deriveRequest(
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration) {
    Objects.requireNonNull(markets, "markets");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "DERIVE_IDENTITY");
    root.put("runtimeId", Objects.requireNonNull(runtimeId, "runtimeId"));
    root.put("generationId", Objects.requireNonNull(generationId, "generationId").value());
    root.put("markets", marketStatesMap(markets));
    root.put("participantContextHashes", participantContextHashes(markets));
    root.put("impactPolicy", impactPolicyMap(Objects.requireNonNull(impactPolicy, "impactPolicy")));
    root.put(
        "reservationPolicy",
        reservationPolicyMap(Objects.requireNonNull(reservationPolicy, "reservationPolicy")));
    root.put(
        "configuration", configurationMap(Objects.requireNonNull(configuration, "configuration")));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String recoveredPortfolioRequest(
      String runtimeId,
      GenerationId generationId,
      RuntimeFillPortfolioSnapshotV1 portfolio,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<String> componentIds) {
    Objects.requireNonNull(portfolio, "portfolio");
    Objects.requireNonNull(componentIds, "componentIds");
    TreeMap<String, FillStagedCommitMarketStateV1> initialMarkets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1> entry :
        portfolio.markets().entrySet()) {
      if (entry.getValue().marketHistory().isEmpty()) {
        throw new IllegalArgumentException("fill portfolio lane has no initial market state");
      }
      initialMarkets.put(entry.getKey(), entry.getValue().marketHistory().get(0));
    }
    List<String> copiedComponents = new ArrayList<String>(componentIds.size());
    for (String componentId : componentIds) {
      copiedComponents.add(Objects.requireNonNull(componentId, "componentId"));
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "RECOVERED_PORTFOLIO");
    root.put("runtimeId", Objects.requireNonNull(runtimeId, "runtimeId"));
    root.put("generationId", Objects.requireNonNull(generationId, "generationId").value());
    root.put("primaryInstrumentId", portfolio.primaryInstrumentId());
    root.put("initialMarkets", marketStatesMap(initialMarkets));
    root.put("participantContextHashes", participantContextHashes(initialMarkets));
    root.put("impactPolicy", impactPolicyMap(Objects.requireNonNull(impactPolicy, "impactPolicy")));
    root.put(
        "reservationPolicy",
        reservationPolicyMap(Objects.requireNonNull(reservationPolicy, "reservationPolicy")));
    root.put("componentIds", copiedComponents);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1 parseDerivedResponse(
      String response) {
    Map<String, Object> root = envelope(response, "runtime composition identity");
    String status = status(root, "runtime composition identity");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      throw rejection(root, diagnostic, "runtime composition identity");
    }
    if (!"DERIVED".equals(status)
        || diagnostic != null
        || root.get("compositionHash") == null
        || !(root.get("components") instanceof List<?>)) {
      throw new IllegalStateException("runtime composition identity payload is inconsistent");
    }
    List<?> rawComponents = (List<?>) root.get("components");
    if (rawComponents.size() != SessionRuntimeComponentV1.values().length) {
      throw new IllegalStateException(
          "runtime composition identity returned a different component count");
    }
    List<CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1> components =
        new ArrayList<CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1>(
            rawComponents.size());
    for (Object rawComponent : rawComponents) {
      Map<String, Object> component = object(rawComponent, "runtime composition identity");
      if (!component.keySet().equals(COMPONENT_FIELDS)) {
        throw new IllegalStateException(
            "runtime composition identity component fields are not canonical");
      }
      String componentName = requiredString(component, "componentName");
      final SessionRuntimeComponentV1 parsedComponent;
      try {
        parsedComponent = SessionRuntimeComponentV1.valueOf(componentName);
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException(
            "runtime composition identity returned an unknown component", failure);
      }
      components.add(
          new CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1(
              parsedComponent, requiredString(component, "componentId")));
    }
    return new CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1(
        components, requiredSha256(root, "compositionHash"));
  }

  static String parseRecoveredResponse(String response) {
    Map<String, Object> root = envelope(response, "recovered runtime composition");
    String status = status(root, "recovered runtime composition");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      throw rejection(root, diagnostic, "recovered runtime composition");
    }
    if (!"RECOVERED".equals(status)
        || diagnostic != null
        || root.get("components") != null
        || root.get("compositionHash") == null) {
      throw new IllegalStateException("recovered runtime composition payload is inconsistent");
    }
    return requiredSha256(root, "compositionHash");
  }

  private static Map<String, Object> marketStatesMap(
      Map<String, FillStagedCommitMarketStateV1> markets) {
    TreeMap<String, FillStagedCommitMarketStateV1> sorted =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "instrumentId");
      FillStagedCommitMarketStateV1 state = Objects.requireNonNull(entry.getValue(), "marketState");
      if (!instrumentId.equals(state.snapshot().instrumentId())) {
        throw new IllegalArgumentException("market lane key differs from state instrument");
      }
      sorted.put(instrumentId, state);
    }
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : sorted.entrySet()) {
      out.put(
          entry.getKey(), StarsectorMarketPriceTransitionPortV1.marketStateMap(entry.getValue()));
    }
    return out;
  }

  private static Map<String, Object> participantContextHashes(
      Map<String, FillStagedCommitMarketStateV1> markets) {
    TreeMap<String, FillStagedCommitMarketStateV1> sorted =
        new TreeMap<String, FillStagedCommitMarketStateV1>(markets);
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : sorted.entrySet()) {
      if (entry.getValue().participantContext().isPresent()) {
        out.put(entry.getKey(), entry.getValue().participantContext().get().contextHash());
      }
    }
    return out;
  }

  private static Map<String, Object> impactPolicyMap(FillImpactTransitionPolicyV1 policy) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("pressureRetentionPpm", Long.valueOf(policy.pressureRetentionPpm().ppm()));
    out.put("pressurePerTurnoverBps", Long.valueOf(policy.pressurePerTurnoverBps().minorUnits()));
    out.put("playerPressureCapBps", Long.valueOf(policy.playerPressureCapBps().minorUnits()));
    out.put("regimePressureTargetBps", Long.valueOf(policy.regimePressureTargetBps().minorUnits()));
    out.put("mathAlgorithmVersion", policy.mathAlgorithmVersion());
    out.put("policyHash", policy.policyHash());
    return out;
  }

  private static Map<String, Object> reservationPolicyMap(OrderReservationPolicyV1 policy) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("policyId", policy.policyId());
    out.put("priceBufferBps", Long.valueOf(policy.priceBufferBps().minorUnits()));
    out.put("impactBufferBps", Long.valueOf(policy.impactBufferBps().minorUnits()));
    out.put("feeRateBps", Long.valueOf(policy.feeRateBps().minorUnits()));
    out.put("minimumFeeMinorUnits", Long.valueOf(policy.minimumFee().minorUnits()));
    out.put("policyHash", policy.policyHash());
    return out;
  }

  private static Map<String, Object> configurationMap(MarketRuntimeConfigurationV1 configuration) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("primaryInstrumentId", configuration.primaryInstrumentId());
    out.put("multiInstrumentEnabled", Boolean.valueOf(configuration.multiInstrumentEnabled()));
    out.put("maximumInstrumentCount", Long.valueOf(configuration.maximumInstrumentCount()));
    out.put(
        "synchronizedClockRequired", Boolean.valueOf(configuration.synchronizedClockRequired()));
    out.put(
        "dynamicInstrumentRegistrationEnabled",
        Boolean.valueOf(configuration.dynamicInstrumentRegistrationEnabled()));
    out.put("configurationHash", configuration.configurationHash());
    return out;
  }

  private static Map<String, Object> envelope(String response, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException(label + " response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException(label + " response schema is unsupported");
    }
    return root;
  }

  private static String status(Map<String, Object> root, String label) {
    Object status = root.get("status");
    if (!(status instanceof String) || ((String) status).isEmpty()) {
      throw new IllegalStateException(label + " response status is invalid");
    }
    return (String) status;
  }

  private static IllegalArgumentException rejection(
      Map<String, Object> root, Object diagnostic, String label) {
    if (!(diagnostic instanceof String)
        || ((String) diagnostic).isEmpty()
        || root.get("components") != null
        || root.get("compositionHash") != null) {
      throw new IllegalStateException(label + " failure payload is inconsistent");
    }
    return new IllegalArgumentException("native Rust " + label + " rejected: " + diagnostic);
  }

  private static Map<String, Object> object(Object value, String label) {
    if (!(value instanceof Map<?, ?>)) {
      throw new IllegalStateException(label + " component is not an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result = (Map<String, Object>) value;
    return result;
  }

  private static String requiredString(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(
          "runtime composition identity field is not a non-empty string: " + field);
    }
    return (String) value;
  }

  private static String requiredSha256(Map<String, Object> root, String field) {
    String value = requiredString(root, field);
    if (value.length() != 64) {
      throw new IllegalStateException(
          "runtime composition identity field is not a SHA-256: " + field);
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalStateException(
            "runtime composition identity field is not a SHA-256: " + field);
      }
    }
    return value;
  }

  private static String invoke(UnaryOperator<String> call, String request) {
    try {
      return Objects.requireNonNull(
          call.apply(request), "runtime composition identity native response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("runtime composition identity native call failed", failure);
    }
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
