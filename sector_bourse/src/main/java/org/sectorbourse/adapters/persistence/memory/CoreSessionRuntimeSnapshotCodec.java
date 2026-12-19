/*
 * 文件职责：编解码完整跨 owner 核心会话快照，并验证根身份、策略、子 owner 和哈希闭包。
 * 关键契约：固定 schema/版本/字段顺序，拒绝重复、未知、缺失字段与非 canonical 文本。
 * 输入输出：不可变 CoreSessionRuntimeSnapshotV1 与 exact canonical JSON 文本双向转换。
 * 失败语义：任一跨 owner 引用、市场 lane 或摘要不一致时 fail closed，不返回部分快照。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;

/** 完整跨 owner 会话快照的严格 canonical JSON codec。 */
public final class CoreSessionRuntimeSnapshotCodec {
  private static final int SNAPSHOT_SCHEMA_VERSION = 4;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final int MINIMUM_READER_SNAPSHOT_VERSION = 1;
  private static final int MAX_CANONICAL_CHARS = 136 * 1024 * 1024 + 64 * 1024;

  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "snapshot_schema_version",
          "canonical_encoding_version",
          "minimum_reader_snapshot_version",
          "runtime_identity",
          "initial_market_state_hash",
          "impact_transition_policy",
          "reservation_policy",
          "ledger",
          "positions",
          "orders",
          "fills",
          "company_lifecycle",
          "termination_events",
          "termination_store",
          "snapshot_hash");
  private static final Set<String> IDENTITY_KEYS =
      CanonicalSnapshotJson.keys(
          "runtime_id", "generation_id", "component_ids", "composition_hash");
  private static final Set<String> IMPACT_POLICY_KEYS =
      CanonicalSnapshotJson.keys(
          "pressure_retention_ppm",
          "pressure_per_turnover_bps",
          "player_pressure_cap_bps",
          "regime_pressure_target_bps",
          "math_algorithm_version",
          "policy_hash");
  private static final Set<String> RESERVATION_POLICY_KEYS =
      CanonicalSnapshotJson.keys(
          "policy_id",
          "price_buffer_bps",
          "impact_buffer_bps",
          "fee_rate_bps",
          "minimum_fee_minor_units",
          "policy_hash");

  private CoreSessionRuntimeSnapshotCodec() {}

  /**
   * 编码一个完整会话快照。
   *
   * @param snapshot 不可变跨 owner 快照
   * @return canonical JSON 文本
   * @throws IllegalArgumentException 快照包含多个市场 lane 时抛出
   */
  public static String encode(CoreSessionRuntimeSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    if (snapshot.fillPortfolio().instrumentIds().size() != 1) {
      throw new IllegalArgumentException(
          "multi-market snapshots require the StateStore portfolio codec");
    }
    StringBuilder result = new StringBuilder(16384);
    result.append('{');
    CanonicalSnapshotJson.appendInt(
        result, "snapshot_schema_version", SNAPSHOT_SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendInt(
        result, "minimum_reader_snapshot_version", MINIMUM_READER_SNAPSHOT_VERSION, false);
    CanonicalSnapshotJson.appendKey(result, "runtime_identity", false);
    appendIdentity(result, snapshot);
    CanonicalSnapshotJson.appendString(
        result, "initial_market_state_hash", initialMarketStateHash(snapshot), false);
    CanonicalSnapshotJson.appendKey(result, "impact_transition_policy", false);
    appendImpactPolicy(result, snapshot.impactTransitionPolicy());
    CanonicalSnapshotJson.appendKey(result, "reservation_policy", false);
    appendReservationPolicy(result, snapshot.reservationPolicy());
    CanonicalSnapshotJson.appendKey(result, "ledger", false);
    result.append(RuntimeLedgerSnapshotCodec.encode(snapshot.ledger()));
    CanonicalSnapshotJson.appendKey(result, "positions", false);
    result.append(RuntimePositionSnapshotCodec.encode(snapshot.positions()));
    CanonicalSnapshotJson.appendKey(result, "orders", false);
    result.append(RuntimeOrderSnapshotCodec.encode(snapshot.orders()));
    CanonicalSnapshotJson.appendKey(result, "fills", false);
    result.append(RuntimeFillSnapshotCodec.encode(snapshot.fills()));
    CanonicalSnapshotJson.appendString(
        result,
        "company_lifecycle",
        CompanyLifecycleSnapshotCodec.encode(snapshot.companyLifecycle()),
        false);
    CanonicalSnapshotJson.appendString(
        result,
        "termination_events",
        TerminationEventSnapshotCodec.encode(snapshot.terminationEvents()),
        false);
    CanonicalSnapshotJson.appendString(
        result,
        "termination_store",
        TerminationStoreSnapshotCodec.encode(snapshot.terminationStore()),
        false);
    CanonicalSnapshotJson.appendString(result, "snapshot_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一个 canonical 会话快照。
   *
   * @param source 精确 canonical JSON 文本
   * @return 不可变跨 owner 快照
   * @throws IllegalArgumentException key、版本、子快照、哈希或跨 owner 引用不一致时抛出
   */
  public static CoreSessionRuntimeSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "core session snapshot");
    requireVersion(root, "snapshot_schema_version", SNAPSHOT_SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    requireVersion(root, "minimum_reader_snapshot_version", MINIMUM_READER_SNAPSHOT_VERSION);

    Map<String, Object> identity =
        CanonicalSnapshotJson.requireObject(root.get("runtime_identity"), "runtime_identity");
    CanonicalSnapshotJson.requireExactKeys(identity, IDENTITY_KEYS, "runtime identity");
    String runtimeId =
        CanonicalSnapshotJson.requireString(identity.get("runtime_id"), "runtime_id");
    GenerationId generationId =
        new GenerationId(
            CanonicalSnapshotJson.requireString(identity.get("generation_id"), "generation_id"));
    List<String> componentIds =
        decodeComponentIds(
            CanonicalSnapshotJson.requireArray(identity.get("component_ids"), "component_ids"));

    FillImpactTransitionPolicyV1 impactPolicy =
        decodeImpactPolicy(root.get("impact_transition_policy"));
    OrderReservationPolicyV1 reservationPolicy =
        decodeReservationPolicy(root.get("reservation_policy"));
    RuntimeLedgerSnapshotV1 ledger =
        RuntimeLedgerSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("ledger"), "ledger"));
    RuntimePositionSnapshotV1 positions =
        RuntimePositionSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("positions"), "positions"));
    RuntimeCashOrderSnapshotV1 orders =
        RuntimeOrderSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("orders"), "orders"));
    RuntimeFillSnapshotV1 fills =
        RuntimeFillSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("fills"), "fills"));
    RuntimeFillPortfolioSnapshotV1 fillPortfolio = singletonPortfolio(fills);
    org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1 companyLifecycle =
        CompanyLifecycleSnapshotCodec.decode(
            CanonicalSnapshotJson.requireString(
                root.get("company_lifecycle"), "company_lifecycle"));
    org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 terminationEvents =
        TerminationEventSnapshotCodec.decode(
            CanonicalSnapshotJson.requireString(
                root.get("termination_events"), "termination_events"));
    org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1 terminationStore =
        TerminationStoreSnapshotCodec.decode(
            CanonicalSnapshotJson.requireString(
                root.get("termination_store"), "termination_store"));

    CoreSessionRuntimeSnapshotV1 decoded =
        new CoreSessionRuntimeSnapshotV1(
            runtimeId,
            generationId,
            componentIds,
            CanonicalSnapshotJson.requireString(
                identity.get("composition_hash"), "composition_hash"),
            impactPolicy,
            reservationPolicy,
            ledger,
            positions,
            orders,
            fillPortfolio,
            companyLifecycle,
            terminationEvents,
            terminationStore);
    if (!initialMarketStateHash(decoded)
        .equals(
            CanonicalSnapshotJson.requireString(
                root.get("initial_market_state_hash"), "initial_market_state_hash"))) {
      throw new IllegalArgumentException("initial market state hash mismatch");
    }
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("snapshot_hash"), "snapshot_hash"))) {
      throw new IllegalArgumentException("core session snapshot hash mismatch");
    }
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("core session snapshot is not canonical");
    }
    return decoded;
  }

  private static RuntimeFillPortfolioSnapshotV1 singletonPortfolio(RuntimeFillSnapshotV1 fills) {
    String instrumentId = fills.marketHistory().get(0).snapshot().instrumentId();
    return new RuntimeFillPortfolioSnapshotV1(
        instrumentId, Collections.singletonMap(instrumentId, fills));
  }

  private static void appendIdentity(StringBuilder result, CoreSessionRuntimeSnapshotV1 snapshot) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "runtime_id", snapshot.runtimeId(), true);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", snapshot.generationId().value(), false);
    CanonicalSnapshotJson.appendKey(result, "component_ids", false);
    result.append('[');
    boolean first = true;
    for (String componentId : snapshot.componentIds()) {
      if (!first) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(result, componentId);
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(
        result, "composition_hash", snapshot.compositionHash(), false);
    result.append('}');
  }

  private static List<String> decodeComponentIds(List<Object> source) {
    List<String> result = new ArrayList<String>(source.size());
    Set<String> seen = new TreeSet<String>();
    for (Object value : source) {
      String componentId = CanonicalSnapshotJson.requireString(value, "component identity");
      if (!seen.add(componentId)) {
        throw new IllegalArgumentException("duplicate component identity");
      }
      result.add(componentId);
    }
    return result;
  }

  private static void appendImpactPolicy(
      StringBuilder result, FillImpactTransitionPolicyV1 policy) {
    result.append('{');
    CanonicalSnapshotJson.appendLong(
        result, "pressure_retention_ppm", policy.pressureRetentionPpm().ppm(), true);
    CanonicalSnapshotJson.appendLong(
        result, "pressure_per_turnover_bps", policy.pressurePerTurnoverBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "player_pressure_cap_bps", policy.playerPressureCapBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "regime_pressure_target_bps", policy.regimePressureTargetBps().minorUnits(), false);
    CanonicalSnapshotJson.appendString(
        result, "math_algorithm_version", policy.mathAlgorithmVersion(), false);
    CanonicalSnapshotJson.appendString(result, "policy_hash", policy.policyHash(), false);
    result.append('}');
  }

  private static FillImpactTransitionPolicyV1 decodeImpactPolicy(Object value) {
    Map<String, Object> policy =
        CanonicalSnapshotJson.requireObject(value, "impact_transition_policy");
    CanonicalSnapshotJson.requireExactKeys(policy, IMPACT_POLICY_KEYS, "impact transition policy");
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(
            CanonicalSnapshotJson.requireLong(
                policy.get("pressure_retention_ppm"), "pressure_retention_ppm")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("pressure_per_turnover_bps"), "pressure_per_turnover_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("player_pressure_cap_bps"), "player_pressure_cap_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("regime_pressure_target_bps"), "regime_pressure_target_bps")),
        CanonicalSnapshotJson.requireString(
            policy.get("math_algorithm_version"), "math_algorithm_version"));
  }

  private static void appendReservationPolicy(
      StringBuilder result, OrderReservationPolicyV1 policy) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "policy_id", policy.policyId(), true);
    CanonicalSnapshotJson.appendLong(
        result, "price_buffer_bps", policy.priceBufferBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "impact_buffer_bps", policy.impactBufferBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "fee_rate_bps", policy.feeRateBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "minimum_fee_minor_units", policy.minimumFee().minorUnits(), false);
    CanonicalSnapshotJson.appendString(result, "policy_hash", policy.policyHash(), false);
    result.append('}');
  }

  private static OrderReservationPolicyV1 decodeReservationPolicy(Object value) {
    Map<String, Object> policy = CanonicalSnapshotJson.requireObject(value, "reservation_policy");
    CanonicalSnapshotJson.requireExactKeys(policy, RESERVATION_POLICY_KEYS, "reservation policy");
    return new OrderReservationPolicyV1(
        CanonicalSnapshotJson.requireString(policy.get("policy_id"), "policy_id"),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(policy.get("price_buffer_bps"), "price_buffer_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("impact_buffer_bps"), "impact_buffer_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(policy.get("fee_rate_bps"), "fee_rate_bps")),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("minimum_fee_minor_units"), "minimum_fee_minor_units")));
  }

  private static String initialMarketStateHash(CoreSessionRuntimeSnapshotV1 snapshot) {
    return snapshot.fills().marketHistory().get(0).snapshot().snapshotHash();
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("core session snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("core session snapshot exceeds the character limit");
    }
  }
}
