/*
 * 职责：编解码有界 fill 分区；schema 2 带展示价格历史，schema 1 保持旧格式只读兼容。
 * 边界：v1 使用自包含事务，v2 引用同代账本事务；不触发裁剪或恢复 runtime。
 * 失败语义：版本、字段顺序、嵌套闭包、归档摘要、账本索引、展示历史或状态哈希不一致均拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.RuntimeFillHistoryArchiveV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;

/** 有界 fill 分区的严格 canonical JSON codec。 */
public final class RuntimeFillSealedSnapshotCodecV1 {
  /** 当前分区文档 schema。 */
  public static final int SCHEMA_VERSION = RuntimeFillSealedSnapshotV1.SCHEMA_VERSION;

  private static final int LEGACY_SCHEMA_VERSION =
      RuntimeFillSealedSnapshotV1.LEGACY_SCHEMA_VERSION;
  private static final int CANONICAL_ENCODING_VERSION_V1 = 1;
  private static final int CANONICAL_ENCODING_VERSION_V2 = 2;
  private static final int MAX_CANONICAL_CHARS = 128 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS_LEGACY =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "initial_market_state",
          "retained_snapshot",
          "archived_records",
          "removed_prefix_digest",
          "state_hash");
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "initial_market_state",
          "retained_snapshot",
          "archived_records",
          "display_history",
          "removed_prefix_digest",
          "state_hash");
  private static final Set<String> SAMPLE_KEYS =
      CanonicalSnapshotJson.keys("day_id", "tick", "price_raw", "activity_volume_units");

  private RuntimeFillSealedSnapshotCodecV1() {}

  /** 编码自包含 LedgerTransaction 的 v1 分区。 */
  public static String encode(RuntimeFillSealedSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V1, null);
  }

  /** 编码保留记录只引用同代账本事务的 v2 分区。 */
  static String encodeReferenced(
      RuntimeFillSealedSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V2, transactionIndex);
  }

  private static String encode(
      RuntimeFillSealedSnapshotV1 snapshot,
      int canonicalEncodingVersion,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    boolean referenced = canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2;
    if (referenced && transactionIndex == null) {
      throw new IllegalArgumentException(
          "referenced sealed fill snapshot requires a ledger transaction index");
    }
    StringBuilder result = new StringBuilder(8192);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", snapshot.schemaVersion(), true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", canonicalEncodingVersion, false);
    CanonicalSnapshotJson.appendKey(result, "initial_market_state", false);
    RuntimeFillSnapshotCodec.appendMarketState(result, snapshot.initialMarketState());
    CanonicalSnapshotJson.appendKey(result, "retained_snapshot", false);
    result.append(
        referenced
            ? RuntimeFillSnapshotCodec.encodeReferenced(
                snapshot.retainedSnapshot(), transactionIndex)
            : RuntimeFillSnapshotCodec.encode(snapshot.retainedSnapshot()));
    CanonicalSnapshotJson.appendKey(result, "archived_records", false);
    result.append(RuntimeFillHistoryArchiveCodecV1.encode(snapshot.archivedRecords()));
    if (snapshot.schemaVersion() == SCHEMA_VERSION) {
      CanonicalSnapshotJson.appendKey(result, "display_history", false);
      appendDisplayHistory(result, snapshot.displayHistory());
    }
    CanonicalSnapshotJson.appendString(
        result, "removed_prefix_digest", snapshot.removedPrefixDigest(), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /** 解码自包含事务分区。 */
  public static RuntimeFillSealedSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimeFillSealedSnapshotV1 decoded = decodeObject(root, null);
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("sealed fill snapshot is not canonical");
    }
    return decoded;
  }

  /** 使用同代账本事务索引解码引用式分区。 */
  static RuntimeFillSealedSnapshotV1 decodeReferenced(
      String source, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimeFillSealedSnapshotV1 decoded = decodeObject(root, transactionIndex);
    if (!encode(decoded, CANONICAL_ENCODING_VERSION_V2, transactionIndex).equals(source)) {
      throw new IllegalArgumentException("referenced sealed fill snapshot is not canonical");
    }
    return decoded;
  }

  static RuntimeFillSealedSnapshotV1 decodeObject(
      Map<String, Object> root, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(root, "root");
    int schemaVersion =
        CanonicalSnapshotJson.requireInt(root.get("schema_version"), "schema_version");
    if (schemaVersion != LEGACY_SCHEMA_VERSION && schemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException("fill sealed snapshot schema_version mismatch");
    }
    CanonicalSnapshotJson.requireExactKeys(
        root,
        schemaVersion == LEGACY_SCHEMA_VERSION ? ROOT_KEYS_LEGACY : ROOT_KEYS,
        "sealed fill snapshot");
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V1
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V2) {
      throw new IllegalArgumentException("canonical_encoding_version mismatch");
    }
    if (canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2 && transactionIndex == null) {
      throw new IllegalArgumentException(
          "referenced sealed fill snapshot requires a ledger transaction index");
    }
    FillStagedCommitMarketStateV1 initialMarketState =
        RuntimeFillSnapshotCodec.decodeMarketStateObject(root.get("initial_market_state"));
    RuntimeFillSnapshotV1 retainedSnapshot =
        RuntimeFillSnapshotCodec.decodeObject(
            CanonicalSnapshotJson.requireObject(root.get("retained_snapshot"), "retained_snapshot"),
            transactionIndex);
    RuntimeFillHistoryArchiveV1 archivedRecords =
        RuntimeFillHistoryArchiveCodecV1.decodeObject(root.get("archived_records"));
    List<CommittedPriceSampleV1> displayHistory =
        schemaVersion == LEGACY_SCHEMA_VERSION
            ? new ArrayList<CommittedPriceSampleV1>()
            : decodeDisplayHistory(root.get("display_history"));
    String removedPrefixDigest =
        CanonicalSnapshotJson.requireString(
            root.get("removed_prefix_digest"), "removed_prefix_digest");
    List<FillStagedCommitMarketStateV1> history = retainedSnapshot.marketHistory();
    Optional<FillStagedCommitMarketStateV1> windowBase =
        history.get(0).equals(initialMarketState)
            ? Optional.<FillStagedCommitMarketStateV1>empty()
            : Optional.of(history.get(0));
    List<FillStagedCommitMarketStateV1> tail =
        new ArrayList<FillStagedCommitMarketStateV1>(history.subList(1, history.size()));
    RuntimeFillSealedSnapshotV1 decoded =
        RuntimeFillSealedSnapshotV1.restore(
            schemaVersion,
            initialMarketState,
            windowBase,
            tail,
            retainedSnapshot.records(),
            archivedRecords,
            removedPrefixDigest,
            displayHistory,
            retainedSnapshot.impactTransitionPolicy());
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("sealed fill snapshot state hash mismatch");
    }
    return decoded;
  }

  private static void appendDisplayHistory(
      StringBuilder result, List<CommittedPriceSampleV1> displayHistory) {
    result.append('[');
    boolean first = true;
    for (CommittedPriceSampleV1 sample : displayHistory) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendLong(result, "day_id", sample.dayId(), true);
      CanonicalSnapshotJson.appendLong(result, "tick", sample.tick(), false);
      CanonicalSnapshotJson.appendLong(result, "price_raw", sample.price().raw(), false);
      CanonicalSnapshotJson.appendLong(
          result, "activity_volume_units", sample.marketActivityVolumeUnits(), false);
      result.append('}');
      first = false;
    }
    result.append(']');
  }

  private static List<CommittedPriceSampleV1> decodeDisplayHistory(Object value) {
    List<Object> source = CanonicalSnapshotJson.requireArray(value, "display_history");
    if (source.size() > RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES) {
      throw new IllegalArgumentException("display_history exceeds the bounded sample limit");
    }
    List<CommittedPriceSampleV1> result = new ArrayList<CommittedPriceSampleV1>(source.size());
    for (Object item : source) {
      Map<String, Object> object =
          CanonicalSnapshotJson.requireObject(item, "display price sample");
      CanonicalSnapshotJson.requireExactKeys(object, SAMPLE_KEYS, "display price sample");
      long dayId = CanonicalSnapshotJson.requireLong(object.get("day_id"), "day_id");
      long tick = CanonicalSnapshotJson.requireLong(object.get("tick"), "tick");
      long priceRaw = CanonicalSnapshotJson.requireLong(object.get("price_raw"), "price_raw");
      long activity =
          CanonicalSnapshotJson.requireLong(
              object.get("activity_volume_units"), "activity_volume_units");
      result.add(new CommittedPriceSampleV1(dayId, tick, Price.ofRaw(priceRaw), activity));
    }
    return result;
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("sealed fill snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("sealed fill snapshot exceeds the character limit");
    }
  }
}
