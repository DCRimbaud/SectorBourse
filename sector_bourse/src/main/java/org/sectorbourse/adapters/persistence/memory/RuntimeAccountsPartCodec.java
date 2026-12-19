/*
 * 职责：编解码 ACCOUNTS generation-domain 中的 runtime 账户、持仓、订单和账本，并支持紧凑 v3 封装。
 * 边界：固定 schema 与 canonical 顺序；跨字段身份、版本、载荷或哈希不一致时 fail closed。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeAccountsPersistenceSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;

/** ACCOUNTS generation-domain runtime part 的严格 canonical codec。 */
final class RuntimeAccountsPartCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION_V1 = 1;
  private static final int CANONICAL_ENCODING_VERSION_V2 = 2;
  private static final int CANONICAL_ENCODING_VERSION_V3 = 3;
  private static final String HASH_DOMAIN = "SXB_RUNTIME_ACCOUNTS_PART_V1";
  private static final int MAX_CANONICAL_CHARS = 64 * 1024 * 1024;

  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "runtime_identity",
          "reservation_policy",
          "positions",
          "orders",
          "ledger",
          "state_hash");
  private static final Set<String> IDENTITY_KEYS =
      CanonicalSnapshotJson.keys(
          "runtime_id", "generation_id", "component_ids", "composition_hash");
  private static final Set<String> RESERVATION_POLICY_KEYS =
      CanonicalSnapshotJson.keys(
          "policy_id",
          "price_buffer_bps",
          "impact_buffer_bps",
          "fee_rate_bps",
          "minimum_fee_minor_units",
          "policy_hash");
  private static final Set<String> COMPACT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "payload_codec",
          "expanded_java_chars",
          "payload_java_chars",
          "expanded_sha256",
          "payload_sha256",
          "state_hash",
          "payload");

  private RuntimeAccountsPartCodec() {}

  static String encode(CoreSessionRuntimeSnapshotV1 snapshot) {
    return encode(snapshot, RuntimeLedgerSnapshotCodec.indexTransactions(snapshot.ledger()));
  }

  /** 使用单次构建的同代账本索引编码 ACCOUNTS，避免重复计算事务哈希。 */
  static String encode(
      CoreSessionRuntimeSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    return encodeVersion(
        snapshot.runtimeId(),
        snapshot.generationId(),
        snapshot.componentIds(),
        snapshot.compositionHash(),
        snapshot.reservationPolicy(),
        snapshot.positions(),
        snapshot.orders(),
        snapshot.ledger(),
        CANONICAL_ENCODING_VERSION_V2,
        transactionIndex);
  }

  /** 编码 ACCOUNTS；完整 v2 canonical 文本压缩显著更小时使用 v3 封装。 */
  static String encodeCompact(
      CoreSessionRuntimeSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    return compact(snapshot, encode(snapshot, transactionIndex));
  }

  /** 生成 v1 自包含 ACCOUNTS 文本，仅供旧档兼容测试和迁移诊断使用。 */
  static String encodeSelfContainedForCompatibility(CoreSessionRuntimeSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    return encodeVersion(
        snapshot.runtimeId(),
        snapshot.generationId(),
        snapshot.componentIds(),
        snapshot.compositionHash(),
        snapshot.reservationPolicy(),
        snapshot.positions(),
        snapshot.orders(),
        snapshot.ledger(),
        CANONICAL_ENCODING_VERSION_V1,
        null);
  }

  /** 从钱包 checkpoint 使用的轻量账户快照编码 ACCOUNTS 域。 */
  static String encode(RuntimeAccountsPersistenceSnapshotV1 snapshot) {
    return encode(snapshot, RuntimeLedgerSnapshotCodec.indexTransactions(snapshot.ledger()));
  }

  /** 使用单次构建的同代账本索引编码钱包 checkpoint。 */
  static String encode(
      RuntimeAccountsPersistenceSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    return encodeVersion(
        snapshot.runtimeId(),
        snapshot.generationId(),
        snapshot.componentIds(),
        snapshot.compositionHash(),
        snapshot.reservationPolicy(),
        snapshot.positions(),
        snapshot.orders(),
        snapshot.ledger(),
        CANONICAL_ENCODING_VERSION_V2,
        transactionIndex);
  }

  /** 编码钱包 checkpoint 的 ACCOUNTS；完整 v2 canonical 文本压缩后显著更小时使用 v3。 */
  static String encodeCompact(
      RuntimeAccountsPersistenceSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    return compact(snapshot, encode(snapshot, transactionIndex));
  }

  private static String compact(Object source, String expanded) {
    Objects.requireNonNull(source, "source");
    String payload = PersistentTextCompressionV1.encodeIfBeneficial(expanded);
    if (!payload.startsWith(PersistentTextCompressionV1.PREFIX)) {
      return expanded;
    }
    String stateHash =
        source instanceof CoreSessionRuntimeSnapshotV1
            ? accountStateHash((CoreSessionRuntimeSnapshotV1) source)
            : accountStateHash((RuntimeAccountsPersistenceSnapshotV1) source);
    String result = encodeCompactEnvelope(expanded, payload, stateHash);
    return result.length() + 16 < expanded.length() ? result : expanded;
  }

  private static String encodeCompactEnvelope(String expanded, String payload, String stateHash) {
    StringBuilder result = new StringBuilder(payload.length() + 512);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION_V3, false);
    CanonicalSnapshotJson.appendString(
        result, "payload_codec", PersistentTextCompressionV1.codecId(payload), false);
    CanonicalSnapshotJson.appendLong(result, "expanded_java_chars", expanded.length(), false);
    CanonicalSnapshotJson.appendLong(result, "payload_java_chars", payload.length(), false);
    CanonicalSnapshotJson.appendString(
        result, "expanded_sha256", CanonicalPersistenceCodec.hashText(expanded), false);
    CanonicalSnapshotJson.appendString(
        result, "payload_sha256", CanonicalPersistenceCodec.hashText(payload), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", stateHash, false);
    CanonicalSnapshotJson.appendString(result, "payload", payload, false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  private static String encode(DecodedAccountsPart decoded) {
    return encodeVersion(
        decoded.runtimeId(),
        decoded.generationId(),
        decoded.componentIds(),
        decoded.compositionHash(),
        decoded.reservationPolicy(),
        decoded.positions(),
        decoded.orders(),
        decoded.ledger(),
        decoded.canonicalEncodingVersion,
        RuntimeLedgerSnapshotCodec.indexTransactions(decoded.ledger()));
  }

  private static String encodeVersion(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeLedgerSnapshotV1 ledger,
      int canonicalEncodingVersion,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    boolean referencedTransactions = canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2;
    if (referencedTransactions && transactionIndex == null) {
      throw new IllegalArgumentException("v2 accounts part requires a ledger transaction index");
    }
    StringBuilder result = new StringBuilder(8192);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", canonicalEncodingVersion, false);
    CanonicalSnapshotJson.appendKey(result, "runtime_identity", false);
    appendIdentity(result, runtimeId, generationId, componentIds, compositionHash);
    CanonicalSnapshotJson.appendKey(result, "reservation_policy", false);
    appendReservationPolicy(result, reservationPolicy);
    CanonicalSnapshotJson.appendKey(result, "positions", false);
    result.append(RuntimePositionSnapshotCodec.encode(positions));
    CanonicalSnapshotJson.appendKey(result, "orders", false);
    result.append(
        referencedTransactions
            ? RuntimeOrderSnapshotCodec.encodeReferenced(orders, transactionIndex)
            : RuntimeOrderSnapshotCodec.encode(orders));
    CanonicalSnapshotJson.appendKey(result, "ledger", false);
    result.append(RuntimeLedgerSnapshotCodec.encode(ledger));
    CanonicalSnapshotJson.appendString(
        result,
        "state_hash",
        computeHash(
            runtimeId,
            generationId,
            componentIds,
            compositionHash,
            reservationPolicy,
            positions,
            orders,
            ledger),
        false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  static DecodedAccountsPart decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V3) {
      return decodeCompact(source, root);
    }
    DecodedAccountsPart decoded = decodeObject(root);
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("accounts runtime part is not canonical");
    }
    return decoded;
  }

  private static DecodedAccountsPart decodeCompact(String source, Map<String, Object> root) {
    CanonicalSnapshotJson.requireExactKeys(root, COMPACT_KEYS, "compact accounts part");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    String payload = CanonicalSnapshotJson.requireString(root.get("payload"), "payload");
    if (!PersistentTextCompressionV1.isCompressed(payload)) {
      throw new IllegalArgumentException("compact accounts payload is not compressed");
    }
    String payloadCodec =
        CanonicalSnapshotJson.requireString(root.get("payload_codec"), "payload_codec");
    if (!payloadCodec.equals(PersistentTextCompressionV1.codecId(payload))) {
      throw new IllegalArgumentException("compact accounts payload codec mismatch");
    }
    long payloadChars =
        CanonicalSnapshotJson.requireLong(root.get("payload_java_chars"), "payload_java_chars");
    long expandedChars =
        CanonicalSnapshotJson.requireLong(root.get("expanded_java_chars"), "expanded_java_chars");
    if (payloadChars <= 0L || expandedChars <= 0L) {
      throw new IllegalArgumentException("compact accounts lengths must be positive");
    }
    if (payloadChars != payload.length()) {
      throw new IllegalArgumentException("compact accounts payload length mismatch");
    }
    if (!CanonicalPersistenceCodec.hashText(payload)
        .equals(
            CanonicalSnapshotJson.requireString(root.get("payload_sha256"), "payload_sha256"))) {
      throw new IllegalArgumentException("compact accounts payload hash mismatch");
    }
    String expanded = PersistentTextCompressionV1.decode(payload);
    if (expandedChars != expanded.length()) {
      throw new IllegalArgumentException("compact accounts expanded length mismatch");
    }
    if (!CanonicalPersistenceCodec.hashText(expanded)
        .equals(
            CanonicalSnapshotJson.requireString(root.get("expanded_sha256"), "expanded_sha256"))) {
      throw new IllegalArgumentException("compact accounts expanded hash mismatch");
    }
    Map<String, Object> expandedRoot = StrictJson.parseObject(expanded);
    if (CanonicalSnapshotJson.requireInt(
                expandedRoot.get("canonical_encoding_version"), "canonical_encoding_version")
            != CANONICAL_ENCODING_VERSION_V2
        || !expandedRoot.containsKey("ledger")) {
      throw new IllegalArgumentException("compact accounts must contain v2 ledger data");
    }
    DecodedAccountsPart decoded = decode(expanded);
    if (!computeHash(decoded)
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("compact accounts state hash mismatch");
    }
    if (!encodeCompactEnvelope(expanded, payload, computeHash(decoded)).equals(source)) {
      throw new IllegalArgumentException("compact accounts part is not canonical");
    }
    return decoded;
  }

  static DecodedAccountsPart decodeObject(Map<String, Object> root) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "accounts runtime part");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V1
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V2) {
      throw new IllegalArgumentException("canonical_encoding_version mismatch");
    }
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
    String compositionHash =
        CanonicalSnapshotJson.requireString(identity.get("composition_hash"), "composition_hash");
    OrderReservationPolicyV1 reservationPolicy =
        decodeReservationPolicy(root.get("reservation_policy"));
    RuntimePositionSnapshotV1 positions =
        RuntimePositionSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("positions"), "positions"));
    RuntimeLedgerSnapshotV1 ledger =
        RuntimeLedgerSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("ledger"), "ledger"));
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2
            ? RuntimeLedgerSnapshotCodec.indexTransactions(ledger)
            : null;
    RuntimeCashOrderSnapshotV1 orders =
        RuntimeOrderSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("orders"), "orders"), transactionIndex);
    DecodedAccountsPart decoded =
        new DecodedAccountsPart(
            canonicalEncodingVersion,
            runtimeId,
            generationId,
            componentIds,
            compositionHash,
            reservationPolicy,
            positions,
            orders,
            ledger);
    if (!computeHash(decoded)
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("accounts runtime part hash mismatch");
    }
    return decoded;
  }

  private static void appendIdentity(
      StringBuilder result,
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "runtime_id", runtimeId, true);
    CanonicalSnapshotJson.appendString(result, "generation_id", generationId.value(), false);
    CanonicalSnapshotJson.appendKey(result, "component_ids", false);
    result.append('[');
    boolean first = true;
    for (String componentId : componentIds) {
      if (!first) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(result, componentId);
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "composition_hash", compositionHash, false);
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

  private static String computeHash(DecodedAccountsPart part) {
    return computeHash(
        part.runtimeId,
        part.generationId,
        part.componentIds,
        part.compositionHash,
        part.reservationPolicy,
        part.positions,
        part.orders,
        part.ledger);
  }

  private static String accountStateHash(CoreSessionRuntimeSnapshotV1 snapshot) {
    return computeHash(
        snapshot.runtimeId(),
        snapshot.generationId(),
        snapshot.componentIds(),
        snapshot.compositionHash(),
        snapshot.reservationPolicy(),
        snapshot.positions(),
        snapshot.orders(),
        snapshot.ledger());
  }

  private static String accountStateHash(RuntimeAccountsPersistenceSnapshotV1 snapshot) {
    return computeHash(
        snapshot.runtimeId(),
        snapshot.generationId(),
        snapshot.componentIds(),
        snapshot.compositionHash(),
        snapshot.reservationPolicy(),
        snapshot.positions(),
        snapshot.orders(),
        snapshot.ledger());
  }

  private static String computeHash(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeLedgerSnapshotV1 ledger) {
    StringBuilder fields = new StringBuilder();
    appendHashField(fields, HASH_DOMAIN);
    appendHashField(fields, runtimeId);
    appendHashField(fields, generationId.value());
    appendHashField(fields, Integer.toString(componentIds.size()));
    for (String componentId : componentIds) {
      appendHashField(fields, componentId);
    }
    appendHashField(fields, compositionHash);
    appendHashField(fields, reservationPolicy.policyHash());
    appendHashField(fields, positions.stateHash());
    appendHashField(fields, orders.stateHash());
    appendHashField(fields, ledger.stateHash());
    return CanonicalPersistenceCodec.hashText(fields.toString());
  }

  private static void appendHashField(StringBuilder result, String value) {
    result.append(value.length()).append(':').append(value).append('|');
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("accounts runtime part exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("accounts runtime part exceeds the character limit");
    }
  }

  /** 供跨域 mapper 使用的已解码 ACCOUNTS 域状态。 */
  static final class DecodedAccountsPart {
    private final int canonicalEncodingVersion;
    private final String runtimeId;
    private final GenerationId generationId;
    private final List<String> componentIds;
    private final String compositionHash;
    private final OrderReservationPolicyV1 reservationPolicy;
    private final RuntimePositionSnapshotV1 positions;
    private final RuntimeCashOrderSnapshotV1 orders;
    private final RuntimeLedgerSnapshotV1 ledger;

    private DecodedAccountsPart(
        int canonicalEncodingVersion,
        String runtimeId,
        GenerationId generationId,
        List<String> componentIds,
        String compositionHash,
        OrderReservationPolicyV1 reservationPolicy,
        RuntimePositionSnapshotV1 positions,
        RuntimeCashOrderSnapshotV1 orders,
        RuntimeLedgerSnapshotV1 ledger) {
      this.canonicalEncodingVersion = canonicalEncodingVersion;
      this.runtimeId = runtimeId;
      this.generationId = generationId;
      this.componentIds = componentIds;
      this.compositionHash = compositionHash;
      this.reservationPolicy = reservationPolicy;
      this.positions = positions;
      this.orders = orders;
      this.ledger = ledger;
    }

    int canonicalEncodingVersion() {
      return canonicalEncodingVersion;
    }

    String runtimeId() {
      return runtimeId;
    }

    GenerationId generationId() {
      return generationId;
    }

    List<String> componentIds() {
      return componentIds;
    }

    String compositionHash() {
      return compositionHash;
    }

    OrderReservationPolicyV1 reservationPolicy() {
      return reservationPolicy;
    }

    RuntimePositionSnapshotV1 positions() {
      return positions;
    }

    RuntimeCashOrderSnapshotV1 orders() {
      return orders;
    }

    RuntimeLedgerSnapshotV1 ledger() {
      return ledger;
    }
  }
}
