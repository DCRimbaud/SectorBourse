/*
 * 职责：把终止事件与执行状态封装在同一个 CORPORATE generation part 中。
 * 边界：两部分必须同代且哈希闭合，不允许压缩成两个独立发布单元。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;

/** 将终止事件与执行状态保持原子的严格 canonical 包装。 */
final class TerminationCorporatePartCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final int MAX_CANONICAL_CHARS = 96 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "termination_events",
          "termination_store",
          "state_hash");

  private TerminationCorporatePartCodec() {}

  static String encode(TerminationEventSnapshotV1 events, TerminationStoreSnapshotV1 store) {
    Objects.requireNonNull(events, "events");
    Objects.requireNonNull(store, "store");
    StringBuilder result = new StringBuilder(32768);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendString(
        result, "termination_events", TerminationEventSnapshotCodec.encode(events), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_store", TerminationStoreSnapshotCodec.encode(store), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", computeHash(events, store), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  static Snapshot decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    if (!root.containsKey("termination_events")) {
      return new Snapshot(TerminationEventSnapshotCodec.decode(source), emptyStore());
    }
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "termination corporate part");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    TerminationEventSnapshotV1 events =
        TerminationEventSnapshotCodec.decode(
            CanonicalSnapshotJson.requireString(
                root.get("termination_events"), "termination_events"));
    TerminationStoreSnapshotV1 store =
        TerminationStoreSnapshotCodec.decode(
            CanonicalSnapshotJson.requireString(
                root.get("termination_store"), "termination_store"));
    String expectedHash = computeHash(events, store);
    if (!expectedHash.equals(
        CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("termination corporate part hash mismatch");
    }
    String canonical = encode(events, store);
    if (!canonical.equals(source)) {
      throw new IllegalArgumentException("termination corporate part is not canonical");
    }
    return new Snapshot(events, store);
  }

  private static TerminationStoreSnapshotV1 emptyStore() {
    return TerminationStoreSnapshotV1.empty();
  }

  private static String computeHash(
      TerminationEventSnapshotV1 events, TerminationStoreSnapshotV1 store) {
    return SettlementHashV1.derivedId(
        "termination-corporate-part-v1", events.stateHash() + "|" + store.stateHash());
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    if (CanonicalSnapshotJson.requireInt(root.get(key), key) != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("termination corporate part exceeds character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("termination corporate part exceeds character limit");
    }
  }

  /** 从单个 corporate generation part 解码的事件与执行状态。 */
  static final class Snapshot {
    private final TerminationEventSnapshotV1 events;
    private final TerminationStoreSnapshotV1 store;

    Snapshot(TerminationEventSnapshotV1 events, TerminationStoreSnapshotV1 store) {
      this.events = Objects.requireNonNull(events, "events");
      this.store = Objects.requireNonNull(store, "store");
    }

    TerminationEventSnapshotV1 events() {
      return events;
    }

    TerminationStoreSnapshotV1 store() {
      return store;
    }
  }
}
