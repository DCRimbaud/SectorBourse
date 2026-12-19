/*
 * 职责：把冲突适应策略、状态和公开信号编码为 ABI96，并严格重建 Rust 返回的下一日状态。
 * 边界：只做原始字段序列化、协议闭合校验和 DTO 映射；不计算战争风险、适应、疲劳或损伤来源哈希。
 * 失败语义：Rust 拒绝、容量耗尽、溢出、未知字段或类型错误均 fail closed，不回退 Java 公式。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationEnginePortV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 冲突适应状态机的 Starsector Rust ABI96 端口。 */
public final class StarsectorConflictAdaptationEngineV1 implements ConflictAdaptationEnginePortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "state")));
  private static final Set<String> STATE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "instrumentId",
                  "dayId",
                  "stateVersion",
                  "policyHash",
                  "warIntensityPpm",
                  "expectedWarRiskBps",
                  "warAdaptationPpm",
                  "warFatiguePpm",
                  "materialDamageSurpriseBps",
                  "appliedDamageSourceHashes")));

  /** 生产单例。 */
  public static final StarsectorConflictAdaptationEngineV1 INSTANCE =
      new StarsectorConflictAdaptationEngineV1(SectorBourseNativeBridge::projectConflictAdaptation);

  private final UnaryOperator<String> nativeCall;

  StarsectorConflictAdaptationEngineV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public ConflictAdaptationStateV1 initialize(
      ConflictAdaptationPolicyV1 policy,
      String instrumentId,
      long dayId,
      List<PublicMarketSignalV1> signals) {
    return invoke(initializeRequestJson(policy, instrumentId, dayId, signals));
  }

  /** {@inheritDoc} */
  @Override
  public ConflictAdaptationStateV1 advance(
      ConflictAdaptationStateV1 previous,
      ConflictAdaptationPolicyV1 policy,
      long dayId,
      List<PublicMarketSignalV1> signals) {
    return invoke(advanceRequestJson(previous, policy, dayId, signals));
  }

  static String initializeRequestJson(
      ConflictAdaptationPolicyV1 policy,
      String instrumentId,
      long dayId,
      List<PublicMarketSignalV1> signals) {
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(signals, "signals");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "INITIALIZE");
    root.put("policy", encodePolicy(policy));
    root.put("instrumentId", instrumentId);
    root.put("dayId", Long.valueOf(dayId));
    root.put("signals", encodeSignals(signals));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String advanceRequestJson(
      ConflictAdaptationStateV1 previous,
      ConflictAdaptationPolicyV1 policy,
      long dayId,
      List<PublicMarketSignalV1> signals) {
    Objects.requireNonNull(previous, "previous");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(signals, "signals");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "ADVANCE");
    root.put("previous", encodeState(previous));
    root.put("policy", encodePolicy(policy));
    root.put("dayId", Long.valueOf(dayId));
    root.put("signals", encodeSignals(signals));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static ConflictAdaptationStateV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("conflict adaptation response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("conflict adaptation response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("conflict adaptation response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("conflict adaptation schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object stateValue = root.get("state");
    if ("INVALID_INPUT".equals(status)) {
      if (stateValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("conflict adaptation failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (code.endsWith("-CAPACITY")) {
        throw new IllegalStateException(code);
      }
      if (code.endsWith("-OVERFLOW")) {
        throw new ArithmeticException(code);
      }
      throw new IllegalArgumentException(code);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(stateValue instanceof Map)) {
      throw new IllegalStateException("conflict adaptation success payload is invalid");
    }
    return parseState((Map<?, ?>) stateValue);
  }

  private ConflictAdaptationStateV1 invoke(String request) {
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("conflict adaptation native call failed", failure);
    }
    return parseResponse(response);
  }

  private static ConflictAdaptationStateV1 parseState(Map<?, ?> state) {
    if (!state.keySet().equals(STATE_FIELDS)) {
      throw new IllegalStateException("conflict adaptation state fields are not canonical");
    }
    Object hashesValue = state.get("appliedDamageSourceHashes");
    if (!(hashesValue instanceof List)) {
      throw new IllegalStateException("conflict adaptation source hashes are invalid");
    }
    List<String> hashes = new ArrayList<String>();
    for (Object value : (List<?>) hashesValue) {
      hashes.add(requireText(value, "damageSourceHash"));
    }
    try {
      return ConflictAdaptationStateV1.create(
          MarketSchemaVersions.SCHEMA_VERSION,
          MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
          requireText(state.get("instrumentId"), "instrumentId"),
          requireLong(state.get("dayId"), "dayId"),
          requireLong(state.get("stateVersion"), "stateVersion"),
          requireText(state.get("policyHash"), "policyHash"),
          RatePpm.ofUnitInterval(requireLong(state.get("warIntensityPpm"), "warIntensityPpm")),
          RateBps.ofMinorUnits(requireLong(state.get("expectedWarRiskBps"), "expectedWarRiskBps")),
          RatePpm.ofUnitInterval(requireLong(state.get("warAdaptationPpm"), "warAdaptationPpm")),
          RatePpm.ofUnitInterval(requireLong(state.get("warFatiguePpm"), "warFatiguePpm")),
          RateBps.ofMinorUnits(
              requireLong(state.get("materialDamageSurpriseBps"), "materialDamageSurpriseBps")),
          hashes);
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException("conflict adaptation state violates Java contract", failure);
    }
  }

  private static Map<String, Object> encodePolicy(ConflictAdaptationPolicyV1 policy) {
    Map<String, Object> values = new LinkedHashMap<String, Object>();
    values.put("policyHash", policy.policyHash());
    values.put(
        "backgroundRiskWeightBps", Long.valueOf(policy.backgroundRiskWeightBps().minorUnits()));
    values.put(
        "materialDamageWeightBps", Long.valueOf(policy.materialDamageWeightBps().minorUnits()));
    values.put("adaptationGainPpm", Long.valueOf(policy.adaptationGainPpm().ppm()));
    values.put("adaptationDecayPpm", Long.valueOf(policy.adaptationDecayPpm().ppm()));
    values.put("fatigueGainPpm", Long.valueOf(policy.fatigueGainPpm().ppm()));
    values.put("fatigueDecayPpm", Long.valueOf(policy.fatigueDecayPpm().ppm()));
    values.put(
        "maximumExpectedWarRiskBps", Long.valueOf(policy.maximumExpectedWarRiskBps().minorUnits()));
    values.put("maximumAppliedDamageSources", Long.valueOf(policy.maximumAppliedDamageSources()));
    return values;
  }

  private static Map<String, Object> encodeState(ConflictAdaptationStateV1 state) {
    Map<String, Object> values = new LinkedHashMap<String, Object>();
    values.put("instrumentId", state.instrumentId());
    values.put("dayId", Long.valueOf(state.dayId()));
    values.put("stateVersion", Long.valueOf(state.stateVersion()));
    values.put("policyHash", state.policyHash());
    values.put("warIntensityPpm", Long.valueOf(state.warIntensityPpm().ppm()));
    values.put("expectedWarRiskBps", Long.valueOf(state.expectedWarRiskBps().minorUnits()));
    values.put("warAdaptationPpm", Long.valueOf(state.warAdaptationPpm().ppm()));
    values.put("warFatiguePpm", Long.valueOf(state.warFatiguePpm().ppm()));
    values.put(
        "materialDamageSurpriseBps", Long.valueOf(state.materialDamageSurpriseBps().minorUnits()));
    values.put(
        "appliedDamageSourceHashes", new ArrayList<String>(state.appliedDamageSourceHashes()));
    return values;
  }

  private static List<Object> encodeSignals(List<PublicMarketSignalV1> signals) {
    List<Object> values = new ArrayList<Object>(signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      Objects.requireNonNull(signal, "signal");
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put(
          "recovery", Boolean.valueOf(signal.kind() == PublicMarketSignalKindV1.MARKET_RECOVERY));
      encoded.put("sourceId", signal.sourceId());
      encoded.put("sourceDay", Long.valueOf(signal.sourceDay()));
      encoded.put("expiresAfterDays", Long.valueOf(signal.expiresAfterDays()));
      encoded.put("pressureDeltaBps", Long.valueOf(signal.pressureDeltaBps().minorUnits()));
      encoded.put("sourceWeightPpm", Long.valueOf(signal.sourceWeightPpm().ppm()));
      encoded.put("capacityLossPpm", optionalPpm(signal.capacityLossPpm()));
      encoded.put("outputLossPpm", optionalPpm(signal.outputLossPpm()));
      encoded.put("routeDisruptionPpm", optionalPpm(signal.routeDisruptionPpm()));
      encoded.put("marketAccessLossPpm", optionalPpm(signal.marketAccessLossPpm()));
      encoded.put("expectedDamageBps", optionalBps(signal.expectedDamageBps()));
      encoded.put("warIntensityPpm", optionalPpm(signal.warIntensityPpm()));
      values.add(encoded);
    }
    return values;
  }

  private static Long optionalPpm(Optional<RatePpm> value) {
    return value.isPresent() ? Long.valueOf(value.get().ppm()) : null;
  }

  private static Long optionalBps(Optional<RateBps> value) {
    return value.isPresent() ? Long.valueOf(value.get().minorUnits()) : null;
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("conflict adaptation " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("conflict adaptation " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }
}
