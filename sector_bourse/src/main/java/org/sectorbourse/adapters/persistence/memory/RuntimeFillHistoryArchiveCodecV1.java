/*
 * 职责：编解码已提交 fill 旧前缀的紧凑封条归档，并校验版本、排序、身份和归档摘要。
 * 边界：只处理封条，不保存旧完整市场状态或记录，也不触发裁剪与运行恢复。
 * 失败语义：非规范文本、重复或乱序封条、未知/缺失字段、非法摘要与非 canonical 回编码均拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.runtime.RuntimeFillHistoryArchiveV1;
import org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1;

/** fill 历史封条归档的严格 canonical JSON codec。 */
public final class RuntimeFillHistoryArchiveCodecV1 {
  /** 归档文档 schema。 */
  public static final int SCHEMA_VERSION = 1;

  /** 归档 canonical 编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  private static final int MAX_CANONICAL_CHARS = 64 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version", "canonical_encoding_version", "archived_records", "state_hash");
  private static final Set<String> SEAL_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "fill_id",
          "account_id",
          "generation_id",
          "journal_idempotency_key",
          "ledger_transaction_id",
          "ledger_staging_token_id",
          "instrument_id",
          "day_id",
          "tick",
          "impact_transition_policy_hash",
          "record_digest",
          "before_market_state_digest",
          "after_market_state_digest");

  private RuntimeFillHistoryArchiveCodecV1() {}

  /** 编码一份归档为精确 canonical JSON 文本。 */
  public static String encode(RuntimeFillHistoryArchiveV1 archive) {
    Objects.requireNonNull(archive, "archive");
    StringBuilder result = new StringBuilder(512 + archive.size() * 512);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendKey(result, "archived_records", false);
    result.append('[');
    boolean first = true;
    for (RuntimeFillRecordSealV1 seal : archive.seals()) {
      if (!first) {
        result.append(',');
      }
      appendSeal(result, seal);
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "state_hash", archive.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /** 解码并严格校验一份 canonical 归档文本。 */
  public static RuntimeFillHistoryArchiveV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimeFillHistoryArchiveV1 archive = decodeObject(root);
    if (!encode(archive).equals(source)) {
      throw new IllegalArgumentException("fill history archive is not canonical");
    }
    return archive;
  }

  static RuntimeFillHistoryArchiveV1 decodeObject(Object value) {
    Map<String, Object> root = CanonicalSnapshotJson.requireObject(value, "fill history archive");
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "fill history archive");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    List<Object> encodedSeals =
        CanonicalSnapshotJson.requireArray(root.get("archived_records"), "archived_records");
    List<RuntimeFillRecordSealV1> seals =
        new ArrayList<RuntimeFillRecordSealV1>(encodedSeals.size());
    for (Object encoded : encodedSeals) {
      seals.add(decodeSeal(encoded));
    }
    RuntimeFillHistoryArchiveV1 archive = RuntimeFillHistoryArchiveV1.of(seals);
    if (!archive
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("fill history archive state hash mismatch");
    }
    return archive;
  }

  private static void appendSeal(StringBuilder result, RuntimeFillRecordSealV1 seal) {
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", seal.schemaVersion(), true);
    CanonicalSnapshotJson.appendString(result, "fill_id", seal.fillId(), false);
    CanonicalSnapshotJson.appendString(result, "account_id", seal.accountId(), false);
    CanonicalSnapshotJson.appendString(result, "generation_id", seal.generationId(), false);
    CanonicalSnapshotJson.appendString(
        result, "journal_idempotency_key", seal.journalIdempotencyKey(), false);
    CanonicalSnapshotJson.appendString(
        result, "ledger_transaction_id", seal.ledgerTransactionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "ledger_staging_token_id", seal.ledgerStagingTokenId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", seal.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(result, "day_id", seal.dayId(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", seal.tick(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_transition_policy_hash", seal.impactTransitionPolicyHash(), false);
    CanonicalSnapshotJson.appendString(result, "record_digest", seal.recordDigest(), false);
    CanonicalSnapshotJson.appendString(
        result, "before_market_state_digest", seal.beforeMarketStateDigest(), false);
    CanonicalSnapshotJson.appendString(
        result, "after_market_state_digest", seal.afterMarketStateDigest(), false);
    result.append('}');
  }

  private static RuntimeFillRecordSealV1 decodeSeal(Object value) {
    Map<String, Object> seal =
        CanonicalSnapshotJson.requireObject(value, "archived fill record seal");
    CanonicalSnapshotJson.requireExactKeys(seal, SEAL_KEYS, "archived fill record seal");
    return RuntimeFillRecordSealV1.restore(
        CanonicalSnapshotJson.requireInt(seal.get("schema_version"), "schema_version"),
        CanonicalSnapshotJson.requireString(seal.get("fill_id"), "fill_id"),
        CanonicalSnapshotJson.requireString(seal.get("account_id"), "account_id"),
        CanonicalSnapshotJson.requireString(seal.get("generation_id"), "generation_id"),
        CanonicalSnapshotJson.requireString(
            seal.get("journal_idempotency_key"), "journal_idempotency_key"),
        CanonicalSnapshotJson.requireString(
            seal.get("ledger_transaction_id"), "ledger_transaction_id"),
        CanonicalSnapshotJson.requireString(
            seal.get("ledger_staging_token_id"), "ledger_staging_token_id"),
        CanonicalSnapshotJson.requireString(seal.get("instrument_id"), "instrument_id"),
        CanonicalSnapshotJson.requireLong(seal.get("day_id"), "day_id"),
        CanonicalSnapshotJson.requireLong(seal.get("tick"), "tick"),
        CanonicalSnapshotJson.requireString(
            seal.get("impact_transition_policy_hash"), "impact_transition_policy_hash"),
        CanonicalSnapshotJson.requireString(seal.get("record_digest"), "record_digest"),
        CanonicalSnapshotJson.requireString(
            seal.get("before_market_state_digest"), "before_market_state_digest"),
        CanonicalSnapshotJson.requireString(
            seal.get("after_market_state_digest"), "after_market_state_digest"));
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    if (CanonicalSnapshotJson.requireInt(root.get(key), key) != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("fill history archive exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("fill history archive exceeds the character limit");
    }
  }
}
