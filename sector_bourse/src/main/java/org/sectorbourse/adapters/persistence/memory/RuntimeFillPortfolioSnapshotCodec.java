/*
 * 职责：编解码按工具排序的多 lane fill portfolio，支持完整历史 v1-v4 与有界分区 v5 载体。
 * 边界：固定 schema、lane 集合和版本；任一子快照、紧凑载荷或哈希不一致时不得返回部分 portfolio。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;

/** 确定性多工具 fill portfolio 的严格 canonical JSON 与紧凑载荷 codec。 */
public final class RuntimeFillPortfolioSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION_V1 = 1;
  private static final int CANONICAL_ENCODING_VERSION_V2 = 2;
  private static final int CANONICAL_ENCODING_VERSION_V3 = 3;
  private static final int CANONICAL_ENCODING_VERSION_V4 = 4;
  private static final int CANONICAL_ENCODING_VERSION_V5 = 5;
  private static final int MAX_CANONICAL_CHARS = 128 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "primary_instrument_id",
          "markets",
          "portfolio_hash");
  private static final Set<String> MARKET_KEYS =
      CanonicalSnapshotJson.keys("instrument_id", "fills");
  private static final Set<String> SEALED_MARKET_KEYS =
      CanonicalSnapshotJson.keys("instrument_id", "sealed_fills");
  private static final Set<String> COMPRESSED_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "payload_codec",
          "expanded_java_chars",
          "payload_java_chars",
          "expanded_sha256",
          "payload_sha256",
          "portfolio_hash",
          "payload");

  private RuntimeFillPortfolioSnapshotCodec() {}

  /**
   * 编码一份完整多工具 fill portfolio。
   *
   * @param snapshot 不可变 portfolio 快照
   * @return canonical JSON 文本
   */
  public static String encode(RuntimeFillPortfolioSnapshotV1 snapshot) {
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V1, null);
  }

  /** 编码只引用同代账本事务的 v2 多市场 portfolio。 */
  static String encodeReferenced(
      RuntimeFillPortfolioSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V2, transactionIndex);
  }

  /** 编码事务引用且市场历史采用差值载体的 v4 多市场 portfolio。 */
  static String encodeDeltaReferenced(
      RuntimeFillPortfolioSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V4, transactionIndex);
  }

  /**
   * 编码引用式 portfolio；完整 v2 canonical 文本经确定性 Deflate 后显著更小时使用 v3 封装。
   *
   * <p>v3 不截断市场状态或事务证据，只把 canonical JSON 换成带长度和 SHA-256 校验的紧凑载荷。
   */
  static String encodeCompactReferenced(
      RuntimeFillPortfolioSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    String expanded = encodeReferenced(snapshot, transactionIndex);
    String payload = PersistentTextCompressionV1.encodeIfBeneficial(expanded);
    if (!payload.startsWith(PersistentTextCompressionV1.PREFIX)) {
      return expanded;
    }
    String compact =
        encodeCompressedEnvelope(
            snapshot.stateHash(), expanded, payload, CANONICAL_ENCODING_VERSION_V3);
    return compact.length() + 16 < expanded.length() ? compact : expanded;
  }

  /** 编码 v4 差值历史 portfolio；仅在完整压缩封装更小时使用紧凑载荷。 */
  static String encodeCompactDeltaReferenced(
      RuntimeFillPortfolioSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    String expanded = encodeDeltaReferenced(snapshot, transactionIndex);
    String payload = PersistentTextCompressionV1.encodeIfBeneficial(expanded);
    if (!payload.startsWith(PersistentTextCompressionV1.PREFIX)) {
      return expanded;
    }
    String compact =
        encodeCompressedEnvelope(
            snapshot.stateHash(), expanded, payload, CANONICAL_ENCODING_VERSION_V4);
    return compact.length() + 16 < expanded.length() ? compact : expanded;
  }

  /** 编码各 lane 使用有界分区 v2 事务引用载体的 portfolio v5 明文。 */
  static String encodeSealedReferenced(
      RuntimeFillSealedPortfolioSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    StringBuilder result = new StringBuilder(16384);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION_V5, false);
    CanonicalSnapshotJson.appendString(
        result, "primary_instrument_id", snapshot.primaryInstrumentId(), false);
    CanonicalSnapshotJson.appendKey(result, "markets", false);
    result.append('[');
    boolean first = true;
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : snapshot.markets().entrySet()) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "instrument_id", entry.getKey(), true);
      CanonicalSnapshotJson.appendKey(result, "sealed_fills", false);
      result.append(
          RuntimeFillSealedSnapshotCodecV1.encodeReferenced(entry.getValue(), transactionIndex));
      result.append('}');
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "portfolio_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /** 编码 v5 有界组合；仅在完整压缩封装更小时使用紧凑载荷。 */
  static String encodeCompactSealedReferenced(
      RuntimeFillSealedPortfolioSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    String expanded = encodeSealedReferenced(snapshot, transactionIndex);
    String payload = PersistentTextCompressionV1.encodeIfBeneficial(expanded);
    if (!payload.startsWith(PersistentTextCompressionV1.PREFIX)) {
      return expanded;
    }
    String compact =
        encodeCompressedEnvelope(
            snapshot.stateHash(), expanded, payload, CANONICAL_ENCODING_VERSION_V5);
    return compact.length() + 16 < expanded.length() ? compact : expanded;
  }

  private static String encode(
      RuntimeFillPortfolioSnapshotV1 snapshot,
      int canonicalEncodingVersion,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    boolean referencedTransactions =
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2
            || canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4;
    if (referencedTransactions && transactionIndex == null) {
      throw new IllegalArgumentException(
          "referenced fill portfolio snapshot requires a ledger transaction index");
    }
    StringBuilder result = new StringBuilder(32768);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", canonicalEncodingVersion, false);
    CanonicalSnapshotJson.appendString(
        result, "primary_instrument_id", snapshot.primaryInstrumentId(), false);
    CanonicalSnapshotJson.appendKey(result, "markets", false);
    result.append('[');
    boolean first = true;
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : snapshot.markets().entrySet()) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "instrument_id", entry.getKey(), true);
      CanonicalSnapshotJson.appendKey(result, "fills", false);
      if (canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4) {
        result.append(
            RuntimeFillSnapshotCodec.encodeDeltaReferenced(entry.getValue(), transactionIndex));
      } else if (canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2) {
        result.append(
            RuntimeFillSnapshotCodec.encodeReferenced(entry.getValue(), transactionIndex));
      } else {
        result.append(RuntimeFillSnapshotCodec.encode(entry.getValue()));
      }
      result.append('}');
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "portfolio_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical 多工具 fill portfolio。
   *
   * @param source 精确 canonical JSON 文本
   * @return 不可变已验证 portfolio 快照
   * @throws IllegalArgumentException 版本、key、lane、快照或哈希非法时抛出
   */
  public static RuntimeFillPortfolioSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    RuntimeFillPortfolioSnapshotV1 decoded = decodeObject(StrictJson.parseObject(source), null);
    if (!encode(decoded, CANONICAL_ENCODING_VERSION_V1, null).equals(source)) {
      throw new IllegalArgumentException("fill portfolio snapshot is not canonical");
    }
    return decoded;
  }

  /** 使用同代账本事务索引解码多市场 portfolio；同时兼容 v1 自包含文本。 */
  static RuntimeFillPortfolioSnapshotV1 decodeWithLedger(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    RuntimeFillPortfolioSnapshotV1 decoded = decodeObject(root, transactionIndex);
    if (!encode(decoded, canonicalEncodingVersion, transactionIndex).equals(source)) {
      throw new IllegalArgumentException("fill portfolio snapshot is not canonical");
    }
    return decoded;
  }

  /** 解码 v3/v4 紧凑 portfolio；v1/v2/v4 明文仍转交对应版本解码器。 */
  static RuntimeFillPortfolioSnapshotV1 decodeCompactWithLedger(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    boolean compactV4Envelope =
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4 && root.containsKey("payload");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V3 && !compactV4Envelope) {
      return decodeWithLedger(source, transactionIndex);
    }
    int expectedExpandedVersion =
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V3
            ? CANONICAL_ENCODING_VERSION_V2
            : CANONICAL_ENCODING_VERSION_V4;
    DecodedEnvelope envelope =
        decodeCompressedEnvelope(root, canonicalEncodingVersion, expectedExpandedVersion);
    RuntimeFillPortfolioSnapshotV1 decoded = decodeWithLedger(envelope.expanded, transactionIndex);
    if (!decoded
        .stateHash()
        .equals(
            CanonicalSnapshotJson.requireString(root.get("portfolio_hash"), "portfolio_hash"))) {
      throw new IllegalArgumentException("compact fill portfolio hash mismatch");
    }
    if (!encodeCompressedEnvelope(
            decoded.stateHash(), envelope.expanded, envelope.payload, canonicalEncodingVersion)
        .equals(source)) {
      throw new IllegalArgumentException("compact fill portfolio is not canonical");
    }
    return decoded;
  }

  /** 解码 v5 有界 portfolio 的展开或压缩载体。 */
  static RuntimeFillSealedPortfolioSnapshotV1 decodeSealedCompactWithLedger(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V5) {
      throw new IllegalArgumentException("sealed fill portfolio requires v5");
    }
    if (!root.containsKey("payload")) {
      return decodeSealedWithLedger(source, transactionIndex);
    }
    DecodedEnvelope envelope =
        decodeCompressedEnvelope(
            root, CANONICAL_ENCODING_VERSION_V5, CANONICAL_ENCODING_VERSION_V5);
    RuntimeFillSealedPortfolioSnapshotV1 decoded =
        decodeSealedWithLedger(envelope.expanded, transactionIndex);
    if (!decoded
        .stateHash()
        .equals(
            CanonicalSnapshotJson.requireString(root.get("portfolio_hash"), "portfolio_hash"))) {
      throw new IllegalArgumentException("compact sealed fill portfolio hash mismatch");
    }
    if (!encodeCompressedEnvelope(
            decoded.stateHash(), envelope.expanded, envelope.payload, CANONICAL_ENCODING_VERSION_V5)
        .equals(source)) {
      throw new IllegalArgumentException("compact sealed fill portfolio is not canonical");
    }
    return decoded;
  }

  private static RuntimeFillSealedPortfolioSnapshotV1 decodeSealedWithLedger(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    checkSize(source);
    RuntimeFillSealedPortfolioSnapshotV1 decoded =
        decodeSealedObject(StrictJson.parseObject(source), transactionIndex);
    if (!encodeSealedReferenced(decoded, transactionIndex).equals(source)) {
      throw new IllegalArgumentException("sealed fill portfolio snapshot is not canonical");
    }
    return decoded;
  }

  private static DecodedEnvelope decodeCompressedEnvelope(
      Map<String, Object> root, int canonicalEncodingVersion, int expectedExpandedVersion) {
    CanonicalSnapshotJson.requireExactKeys(root, COMPRESSED_KEYS, "compact fill portfolio");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    if (CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version")
        != canonicalEncodingVersion) {
      throw new IllegalArgumentException("compact fill portfolio version mismatch");
    }
    String payload = CanonicalSnapshotJson.requireString(root.get("payload"), "payload");
    if (!PersistentTextCompressionV1.isCompressed(payload)) {
      throw new IllegalArgumentException("compact fill portfolio payload is not compressed");
    }
    String payloadCodec =
        CanonicalSnapshotJson.requireString(root.get("payload_codec"), "payload_codec");
    if (!payloadCodec.equals(PersistentTextCompressionV1.codecId(payload))) {
      throw new IllegalArgumentException("compact fill portfolio payload codec mismatch");
    }
    long payloadChars =
        CanonicalSnapshotJson.requireLong(root.get("payload_java_chars"), "payload_java_chars");
    long expandedChars =
        CanonicalSnapshotJson.requireLong(root.get("expanded_java_chars"), "expanded_java_chars");
    if (payloadChars <= 0L || expandedChars <= 0L) {
      throw new IllegalArgumentException("compact fill portfolio lengths must be positive");
    }
    if (payloadChars != payload.length()) {
      throw new IllegalArgumentException("compact fill portfolio payload length mismatch");
    }
    if (!CanonicalPersistenceCodec.hashText(payload)
        .equals(
            CanonicalSnapshotJson.requireString(root.get("payload_sha256"), "payload_sha256"))) {
      throw new IllegalArgumentException("compact fill portfolio payload hash mismatch");
    }
    String expanded = PersistentTextCompressionV1.decode(payload);
    if (expandedChars != expanded.length()) {
      throw new IllegalArgumentException("compact fill portfolio expanded length mismatch");
    }
    if (!CanonicalPersistenceCodec.hashText(expanded)
        .equals(
            CanonicalSnapshotJson.requireString(root.get("expanded_sha256"), "expanded_sha256"))) {
      throw new IllegalArgumentException("compact fill portfolio expanded hash mismatch");
    }
    Map<String, Object> expandedRoot = StrictJson.parseObject(expanded);
    if (CanonicalSnapshotJson.requireInt(
                expandedRoot.get("canonical_encoding_version"), "canonical_encoding_version")
            != expectedExpandedVersion
        || !expandedRoot.containsKey("markets")) {
      throw new IllegalArgumentException("compact fill portfolio expanded version is invalid");
    }
    return new DecodedEnvelope(expanded, payload);
  }

  private static String encodeCompressedEnvelope(
      String portfolioHash, String expanded, String payload, int canonicalEncodingVersion) {
    StringBuilder result = new StringBuilder(payload.length() + 512);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", canonicalEncodingVersion, false);
    CanonicalSnapshotJson.appendString(
        result, "payload_codec", PersistentTextCompressionV1.codecId(payload), false);
    CanonicalSnapshotJson.appendLong(result, "expanded_java_chars", expanded.length(), false);
    CanonicalSnapshotJson.appendLong(result, "payload_java_chars", payload.length(), false);
    CanonicalSnapshotJson.appendString(
        result, "expanded_sha256", CanonicalPersistenceCodec.hashText(expanded), false);
    CanonicalSnapshotJson.appendString(
        result, "payload_sha256", CanonicalPersistenceCodec.hashText(payload), false);
    CanonicalSnapshotJson.appendString(result, "portfolio_hash", portfolioHash, false);
    CanonicalSnapshotJson.appendString(result, "payload", payload, false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  private static RuntimeFillSealedPortfolioSnapshotV1 decodeSealedObject(
      Map<String, Object> root, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "sealed fill portfolio snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    if (CanonicalSnapshotJson.requireInt(
                root.get("canonical_encoding_version"), "canonical_encoding_version")
            != CANONICAL_ENCODING_VERSION_V5
        || transactionIndex == null) {
      throw new IllegalArgumentException(
          "sealed fill portfolio snapshot requires v5 data and a ledger transaction index");
    }
    String primaryInstrumentId =
        CanonicalSnapshotJson.requireString(
            root.get("primary_instrument_id"), "primary_instrument_id");
    List<Object> markets = CanonicalSnapshotJson.requireArray(root.get("markets"), "markets");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    TreeMap<String, RuntimeFillSealedSnapshotV1> fillsByInstrument =
        new TreeMap<String, RuntimeFillSealedSnapshotV1>();
    for (Object value : markets) {
      Map<String, Object> market =
          CanonicalSnapshotJson.requireObject(value, "sealed fill portfolio market");
      CanonicalSnapshotJson.requireExactKeys(
          market, SEALED_MARKET_KEYS, "sealed fill portfolio market");
      String instrumentId =
          CanonicalSnapshotJson.requireString(market.get("instrument_id"), "instrument_id");
      RuntimeFillSealedSnapshotV1 fills =
          RuntimeFillSealedSnapshotCodecV1.decodeObject(
              CanonicalSnapshotJson.requireObject(market.get("sealed_fills"), "sealed_fills"),
              transactionIndex);
      if (fillsByInstrument.put(instrumentId, fills) != null) {
        throw new IllegalArgumentException("sealed fill portfolio contains a duplicate instrument");
      }
    }
    RuntimeFillSealedPortfolioSnapshotV1 decoded =
        new RuntimeFillSealedPortfolioSnapshotV1(primaryInstrumentId, fillsByInstrument);
    if (!decoded
        .stateHash()
        .equals(
            CanonicalSnapshotJson.requireString(root.get("portfolio_hash"), "portfolio_hash"))) {
      throw new IllegalArgumentException("sealed fill portfolio hash mismatch");
    }
    return decoded;
  }

  static RuntimeFillPortfolioSnapshotV1 decodeObject(Map<String, Object> root) {
    return decodeObject(root, null);
  }

  static RuntimeFillPortfolioSnapshotV1 decodeObject(
      Map<String, Object> root, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "fill portfolio snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V1
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V2
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V4) {
      throw new IllegalArgumentException("canonical_encoding_version mismatch");
    }
    if ((canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2
            || canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4)
        && transactionIndex == null) {
      throw new IllegalArgumentException(
          "referenced fill portfolio snapshot requires a ledger transaction index");
    }
    String primaryInstrumentId =
        CanonicalSnapshotJson.requireString(
            root.get("primary_instrument_id"), "primary_instrument_id");
    List<Object> markets = CanonicalSnapshotJson.requireArray(root.get("markets"), "markets");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    TreeMap<String, RuntimeFillSnapshotV1> fillsByInstrument =
        new TreeMap<String, RuntimeFillSnapshotV1>();
    for (Object value : markets) {
      Map<String, Object> market =
          CanonicalSnapshotJson.requireObject(value, "fill portfolio market");
      CanonicalSnapshotJson.requireExactKeys(market, MARKET_KEYS, "fill portfolio market");
      String instrumentId =
          CanonicalSnapshotJson.requireString(market.get("instrument_id"), "instrument_id");
      RuntimeFillSnapshotV1 fills =
          RuntimeFillSnapshotCodec.decodeObject(
              CanonicalSnapshotJson.requireObject(market.get("fills"), "fills"), transactionIndex);
      if (fillsByInstrument.put(instrumentId, fills) != null) {
        throw new IllegalArgumentException("fill portfolio contains a duplicate instrument");
      }
    }
    RuntimeFillPortfolioSnapshotV1 decoded =
        new RuntimeFillPortfolioSnapshotV1(primaryInstrumentId, fillsByInstrument);
    if (!decoded
        .stateHash()
        .equals(
            CanonicalSnapshotJson.requireString(root.get("portfolio_hash"), "portfolio_hash"))) {
      throw new IllegalArgumentException("fill portfolio hash mismatch");
    }
    return decoded;
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    if (CanonicalSnapshotJson.requireInt(root.get(key), key) != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("fill portfolio snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("fill portfolio snapshot exceeds the character limit");
    }
  }

  private static final class DecodedEnvelope {
    private final String expanded;
    private final String payload;

    private DecodedEnvelope(String expanded, String payload) {
      this.expanded = expanded;
      this.payload = payload;
    }
  }
}
