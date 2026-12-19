/*
 * 职责：编解码嵌入 save generation 的期初余额意图 journal。
 * 边界：拒绝未知/重复/乱序字段和证据哈希不一致；不创建 ledger transaction，也不读取钱包。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimRequestV1;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimStatusV1;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentStatusV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentV1;

/**
 * 嵌入 save generation 的期初余额意图 journal canonical JSON codec。
 *
 * <p>codec 刻意严格：拒绝未知或重复 key、非 canonical 顺序、格式错误哈希，以及重建证据与已存 哈希不一致的情况。它绝不创建 ledger
 * transaction，也不读取钱包。
 */
public final class OpeningBalanceIntentJournalCodec {
  private static final String SCHEMA = "sector_bourse.opening_intent_journal.v1";

  private static final Set<String> ROOT_KEYS =
      keys("schema", "opening_basis_id", "snapshot_hash", "intents");
  private static final Set<String> INTENT_KEYS =
      keys("intent_id", "frozen_evidence_hash", "intent_hash", "status", "request", "claim");
  private static final Set<String> REQUEST_KEYS =
      keys(
          "lineage_id",
          "opening_basis_id",
          "account_id",
          "amount_minor_units",
          "source_kind",
          "source_version",
          "source_evidence_hash",
          "policy_version",
          "game_day");
  private static final Set<String> CLAIM_KEYS = keys("status", "ledger_transaction_id");

  /** 禁止实例化。 */
  private OpeningBalanceIntentJournalCodec() {}

  /**
   * 编码一份已验证快照，不读取活动钱包或 ledger。
   *
   * @param snapshot 期初 journal 快照
   * @return 精确 canonical JSON 文本
   */
  public static String encode(OpeningBalanceIntentJournalSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(256);
    result.append('{');
    appendNamedString(result, "schema", SCHEMA, true);
    appendNamedString(result, "opening_basis_id", snapshot.openingBasisId(), false);
    appendNamedString(result, "snapshot_hash", snapshot.snapshotHash(), false);
    result.append(",\"intents\":[");
    boolean first = true;
    for (OpeningBalanceIntentV1 intent : snapshot.intents()) {
      if (!first) {
        result.append(',');
      }
      appendIntent(result, intent);
      first = false;
    }
    result.append("]}");
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical journal 快照。
   *
   * @param source 精确已持久化 JSON 文本
   * @return 已验证快照
   * @throws IllegalArgumentException 源文本非 canonical 或证据不一致时抛出
   */
  public static OpeningBalanceIntentJournalSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    Map<String, Object> root = StrictJson.parseObject(source);
    requireExactKeys(root, ROOT_KEYS);
    if (!SCHEMA.equals(requireString(root.get("schema"), "schema"))) {
      throw new IllegalArgumentException("opening journal schema mismatch");
    }
    String openingBasisId = requireString(root.get("opening_basis_id"), "opening_basis_id");
    String storedSnapshotHash = requireString(root.get("snapshot_hash"), "snapshot_hash");
    List<Object> encodedIntents = StrictJson.asArray(root.get("intents"));
    List<OpeningBalanceIntentV1> intents =
        new ArrayList<OpeningBalanceIntentV1>(encodedIntents.size());
    for (Object encoded : encodedIntents) {
      intents.add(decodeIntent(StrictJson.asObject(encoded)));
    }
    OpeningBalanceIntentJournalSnapshotV1 snapshot =
        new OpeningBalanceIntentJournalSnapshotV1(openingBasisId, intents);
    if (!storedSnapshotHash.equals(snapshot.snapshotHash())) {
      throw new IllegalArgumentException("opening journal snapshot hash mismatch");
    }
    if (!encode(snapshot).equals(source)) {
      throw new IllegalArgumentException("opening journal is not canonical");
    }
    return snapshot;
  }

  private static void appendIntent(StringBuilder result, OpeningBalanceIntentV1 intent) {
    result.append('{');
    appendNamedString(result, "intent_id", intent.intentId(), true);
    appendNamedString(result, "frozen_evidence_hash", intent.frozenEvidenceHash(), false);
    appendNamedString(result, "intent_hash", intent.intentHash(), false);
    appendNamedString(result, "status", intent.status().name(), false);
    result.append(",\"request\":");
    appendRequest(result, intent.request());
    result.append(",\"claim\":");
    if (intent.claim().isPresent()) {
      appendClaim(result, intent.claim().get());
    } else {
      result.append("null");
    }
    result.append('}');
  }

  private static void appendRequest(StringBuilder result, OpeningBalanceClaimRequestV1 request) {
    result.append('{');
    appendNamedString(result, "lineage_id", request.lineageId(), true);
    appendNamedString(result, "opening_basis_id", request.openingBasisId(), false);
    appendNamedString(result, "account_id", request.accountId(), false);
    result.append(",\"amount_minor_units\":").append(request.amount().minorUnits());
    appendNamedString(result, "source_kind", request.sourceKind(), false);
    appendNamedString(result, "source_version", request.sourceVersion(), false);
    appendNamedString(result, "source_evidence_hash", request.sourceEvidenceHash(), false);
    appendNamedString(result, "policy_version", request.policyVersion(), false);
    result.append(",\"game_day\":").append(request.gameDay());
    result.append('}');
  }

  private static void appendClaim(StringBuilder result, OpeningBalanceClaimV1 claim) {
    result.append('{');
    appendNamedString(result, "status", claim.status().name(), true);
    result.append(",\"ledger_transaction_id\":");
    if (claim.ledgerTransactionId().isPresent()) {
      appendString(result, claim.ledgerTransactionId().get());
    } else {
      result.append("null");
    }
    result.append('}');
  }

  private static OpeningBalanceIntentV1 decodeIntent(Map<String, Object> object) {
    requireExactKeys(object, INTENT_KEYS);
    String storedIntentId = requireString(object.get("intent_id"), "intent_id");
    String storedFrozenHash =
        requireString(object.get("frozen_evidence_hash"), "frozen_evidence_hash");
    String storedIntentHash = requireString(object.get("intent_hash"), "intent_hash");
    OpeningBalanceIntentStatusV1 status =
        enumValue(OpeningBalanceIntentStatusV1.class, object.get("status"), "intent status");
    OpeningBalanceClaimRequestV1 request =
        decodeRequest(StrictJson.asObject(object.get("request")));
    OpeningBalanceIntentV1 base = OpeningBalanceIntentV1.prepared(request);
    OpeningBalanceIntentV1 reconstructed;
    if (status == OpeningBalanceIntentStatusV1.APPLIED) {
      reconstructed = base.applied(decodeClaim(StrictJson.asObject(object.get("claim")), request));
    } else if (status == OpeningBalanceIntentStatusV1.ABANDONED) {
      reconstructed = base.abandoned();
    } else {
      reconstructed = base;
    }
    if (!storedIntentId.equals(reconstructed.intentId())
        || !storedFrozenHash.equals(reconstructed.frozenEvidenceHash())
        || !storedIntentHash.equals(reconstructed.intentHash())) {
      throw new IllegalArgumentException("opening intent evidence mismatch");
    }
    return reconstructed;
  }

  private static OpeningBalanceClaimRequestV1 decodeRequest(Map<String, Object> object) {
    requireExactKeys(object, REQUEST_KEYS);
    return new OpeningBalanceClaimRequestV1(
        requireString(object.get("lineage_id"), "lineage_id"),
        requireString(object.get("opening_basis_id"), "opening_basis_id"),
        requireString(object.get("account_id"), "account_id"),
        Money.ofMinorUnits(requireLong(object.get("amount_minor_units"), "amount_minor_units")),
        requireString(object.get("source_kind"), "source_kind"),
        requireString(object.get("source_version"), "source_version"),
        requireString(object.get("source_evidence_hash"), "source_evidence_hash"),
        requireString(object.get("policy_version"), "policy_version"),
        requireLong(object.get("game_day"), "game_day"));
  }

  private static OpeningBalanceClaimV1 decodeClaim(
      Map<String, Object> object, OpeningBalanceClaimRequestV1 request) {
    requireExactKeys(object, CLAIM_KEYS);
    OpeningBalanceClaimStatusV1 status =
        enumValue(OpeningBalanceClaimStatusV1.class, object.get("status"), "claim status");
    Optional<String> storedLedgerId = optionalString(object.get("ledger_transaction_id"));
    OpeningBalanceClaimV1 claim;
    if (status == OpeningBalanceClaimStatusV1.POSTED) {
      claim = OpeningBalanceClaimV1.posted(request);
    } else if (status == OpeningBalanceClaimStatusV1.POSTED_ZERO) {
      claim = OpeningBalanceClaimV1.postedZero(request);
    } else {
      throw new IllegalArgumentException("unsupported opening claim status");
    }
    if (!storedLedgerId.equals(claim.ledgerTransactionId())) {
      throw new IllegalArgumentException("opening claim ledger identity mismatch");
    }
    return claim;
  }

  private static Optional<String> optionalString(Object value) {
    if (value == null) {
      return Optional.empty();
    }
    return Optional.of(requireString(value, "optional string"));
  }

  private static <T extends Enum<T>> T enumValue(Class<T> type, Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    try {
      return Enum.valueOf(type, (String) value);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " is invalid", exception);
    }
  }

  private static String requireString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static void requireExactKeys(Map<String, Object> object, Set<String> expected) {
    if (!object.keySet().equals(expected)) {
      throw new IllegalArgumentException("opening journal schema mismatch");
    }
  }

  private static Set<String> keys(String... values) {
    Set<String> result = new HashSet<String>();
    Collections.addAll(result, values);
    return Collections.unmodifiableSet(result);
  }

  private static void appendNamedString(
      StringBuilder result, String key, String value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    appendString(result, value);
  }

  private static void appendString(StringBuilder result, String value) {
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character > 0x7e || character == '"' || character == '\\') {
        throw new IllegalArgumentException(
            "opening journal strings must be quote-free visible ASCII");
      }
      result.append(character);
    }
    result.append('"');
  }
}
