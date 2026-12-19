/*
 * 职责：编解码已提交 NPC 终止事件集合。
 * 边界：固定 schema 和事件顺序，拒绝重复身份、非法价格证据及摘要篡改。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;

/** 已提交终止事件的严格 canonical codec。 */
final class TerminationEventSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final int MAX_CANONICAL_CHARS = 16 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version", "canonical_encoding_version", "events", "state_hash");
  private static final Set<String> EVENT_KEYS =
      CanonicalSnapshotJson.keys(
          "event_id",
          "idempotency_key",
          "company_id",
          "instrument_id",
          "kind",
          "game_day",
          "company_state_hash",
          "source_evidence_hash",
          "fee_policy_hash",
          "termination_fee_minor_units",
          "event_hash");

  private TerminationEventSnapshotCodec() {}

  static String encode(TerminationEventSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendKey(result, "events", false);
    result.append('[');
    boolean first = true;
    for (CompanyTerminationEventV1 event : snapshot.events()) {
      if (!first) {
        result.append(',');
      }
      appendEvent(result, event);
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  static TerminationEventSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "termination event snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    List<Object> values = CanonicalSnapshotJson.requireArray(root.get("events"), "events");
    List<CompanyTerminationEventV1> events =
        new ArrayList<CompanyTerminationEventV1>(values.size());
    for (Object value : values) {
      events.add(decodeEvent(value));
    }
    TerminationEventSnapshotV1 decoded = new TerminationEventSnapshotV1(events);
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("termination event snapshot hash mismatch");
    }
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("termination event snapshot is not canonical");
    }
    return decoded;
  }

  private static void appendEvent(StringBuilder result, CompanyTerminationEventV1 event) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "event_id", event.eventId(), true);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", event.idempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "company_id", event.companyId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", event.instrumentId(), false);
    CanonicalSnapshotJson.appendString(result, "kind", event.kind().name(), false);
    CanonicalSnapshotJson.appendLong(result, "game_day", event.gameDay(), false);
    CanonicalSnapshotJson.appendString(
        result, "company_state_hash", event.companyStateHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "source_evidence_hash", event.sourceEvidenceHash(), false);
    CanonicalSnapshotJson.appendString(result, "fee_policy_hash", event.feePolicyHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "termination_fee_minor_units", event.terminationFee().minorUnits(), false);
    CanonicalSnapshotJson.appendString(result, "event_hash", event.eventHash(), false);
    result.append('}');
  }

  private static CompanyTerminationEventV1 decodeEvent(Object value) {
    Map<String, Object> object = CanonicalSnapshotJson.requireObject(value, "termination event");
    CanonicalSnapshotJson.requireExactKeys(object, EVENT_KEYS, "termination event");
    CompanyTerminationEventV1 event =
        new CompanyTerminationEventV1(
            CanonicalSnapshotJson.requireString(object.get("event_id"), "event_id"),
            CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
            CanonicalSnapshotJson.requireString(object.get("company_id"), "company_id"),
            CanonicalSnapshotJson.requireString(object.get("instrument_id"), "instrument_id"),
            enumValue(TerminationKindV1.class, object.get("kind"), "kind"),
            CanonicalSnapshotJson.requireLong(object.get("game_day"), "game_day"),
            CanonicalSnapshotJson.requireString(
                object.get("company_state_hash"), "company_state_hash"),
            CanonicalSnapshotJson.requireString(
                object.get("source_evidence_hash"), "source_evidence_hash"),
            CanonicalSnapshotJson.requireString(object.get("fee_policy_hash"), "fee_policy_hash"),
            Money.ofMinorUnits(
                CanonicalSnapshotJson.requireLong(
                    object.get("termination_fee_minor_units"), "termination_fee_minor_units")),
            CanonicalSnapshotJson.requireString(object.get("event_hash"), "event_hash"));
    if (!SettlementHashV1.recomputeEventHash(event).equals(event.eventHash())) {
      throw new IllegalArgumentException("termination event hash mismatch");
    }
    return event;
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, Object value, String label) {
    String text = CanonicalSnapshotJson.requireString(value, label);
    try {
      return Enum.valueOf(type, text);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " has an unknown enum value", exception);
    }
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    if (CanonicalSnapshotJson.requireInt(root.get(key), key) != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("termination event snapshot exceeds character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("termination event snapshot exceeds character limit");
    }
  }
}
