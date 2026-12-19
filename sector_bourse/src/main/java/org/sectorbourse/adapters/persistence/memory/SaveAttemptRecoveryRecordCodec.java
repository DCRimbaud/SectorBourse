/*
 * 职责：编解码独立 save-attempt recovery envelope，恢复候选代、写模式和裁决状态。
 * 边界：固定 schema-v1 顺序；重复/缺失/未知字段、范围错误或任一哈希不一致均 fail closed。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.save.SaveAdjudicationDecisionV1;
import org.sectorbourse.contracts.save.SaveAttemptBasisV1;
import org.sectorbourse.contracts.save.SaveAttemptPhaseV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.RecordState;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.StorageProgress;
import org.sectorbourse.contracts.save.SaveAttemptV1;
import org.sectorbourse.contracts.save.SaveCallbackEvidenceV1;
import org.sectorbourse.contracts.save.SaveCallbackOutcomeV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceKindV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceV1;

/**
 * 独立 save-attempt recovery envelope 的严格 canonical JSON codec。
 *
 * <p>编码使用固定 schema-v1 字段顺序。解码拒绝重复、缺失和未知 key；通过值对象校验器重建完整 attempt 快照；恢复全部 envelope state、candidate
 * generation、write mode 和 outer adjudication 字段；校验嵌套证据哈希、attempt hash、record hash 与字节精确 canonical
 * 源文本。不使用 Java serialization。
 */
public final class SaveAttemptRecoveryRecordCodec {
  private static final int MAX_SOURCE_JAVA_CHARS = 16384;
  private static final int MAX_SOURCE_UTF8_BYTES = 65536;
  private static final int MAX_NESTING_DEPTH = 4;

  private static final Set<String> ROOT_KEYS =
      keys(
          "schema_version",
          "record_version",
          "record_state",
          "storage_progress",
          "session_nonce",
          "ordinal",
          "attempt_id",
          "lineage_id",
          "opening_basis_id",
          "old_root_commit_id",
          "candidate_root_commit_id",
          "phase",
          "callback",
          "diagnostic_code",
          "candidate_generation_id",
          "candidate_manifest_sha256",
          "write_mode",
          "disk_evidence",
          "decision",
          "attempt_hash",
          "record_hash");
  private static final Set<String> CALLBACK_KEYS = keys("outcome", "detail_code", "evidence_hash");
  private static final Set<String> DISK_KEYS =
      keys(
          "attempt_id",
          "kind",
          "observed_root_commit_id",
          "opening_basis_id",
          "evidence_code",
          "evidence_hash");

  /** 禁止实例化。 */
  private SaveAttemptRecoveryRecordCodec() {}

  /**
   * 将已验证 recovery envelope 编码为精确 canonical JSON。
   *
   * @param record 不可变 recovery envelope
   * @return canonical schema-v1 JSON 文本
   * @throws NullPointerException {@code record} 为 {@code null} 时抛出
   */
  public static String encode(SaveAttemptRecoveryRecordV1 record) {
    Objects.requireNonNull(record, "record");
    StringBuilder result = new StringBuilder(1536);
    result.append('{');
    appendNamedLong(result, "schema_version", record.schemaVersion(), true);
    appendNamedLong(result, "record_version", record.recordVersion(), false);
    appendNamedString(result, "record_state", record.recordState().name(), false);
    appendNamedString(result, "storage_progress", record.storageProgress().name(), false);
    appendNamedString(result, "session_nonce", record.sessionNonce(), false);
    appendNamedLong(result, "ordinal", record.ordinal(), false);
    appendNamedString(result, "attempt_id", record.attemptId(), false);
    appendNamedString(result, "lineage_id", record.lineageId(), false);
    appendNamedString(result, "opening_basis_id", record.openingBasisId(), false);
    appendNamedString(
        result,
        "old_root_commit_id",
        record.oldRootCommitId().isPresent() ? record.oldRootCommitId().get().value() : null,
        false);
    appendNamedString(
        result, "candidate_root_commit_id", record.candidateRootCommitId().value(), false);
    appendNamedString(result, "phase", record.phase().name(), false);
    result.append(",\"callback\":");
    appendCallback(result, record.callbackEvidence());
    appendNamedString(
        result,
        "diagnostic_code",
        record.diagnosticCode().isPresent() ? record.diagnosticCode().get() : null,
        false);
    appendNamedString(
        result, "candidate_generation_id", record.candidateGenerationId().value(), false);
    appendNamedString(result, "candidate_manifest_sha256", record.candidateManifestSha256(), false);
    appendNamedString(result, "write_mode", record.writeMode().name(), false);
    result.append(",\"disk_evidence\":");
    if (record.diskEvidence().isPresent()) {
      appendDiskEvidence(result, record.diskEvidence().get());
    } else {
      result.append("null");
    }
    appendNamedString(
        result,
        "decision",
        record.decision().isPresent() ? record.decision().get().name() : null,
        false);
    appendNamedString(result, "attempt_hash", record.attemptHash(), false);
    appendNamedString(result, "record_hash", record.recordHash(), false);
    result.append('}');
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical schema-v1 recovery envelope。
   *
   * @param source 精确已持久化 JSON 文本
   * @return 已验证 recovery envelope
   * @throws NullPointerException {@code source} 为 {@code null} 时抛出
   * @throws IllegalArgumentException key、schema、状态、身份、证据或哈希非法时抛出
   */
  public static SaveAttemptRecoveryRecordV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    validateSourceBounds(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    requireExactKeys(root, ROOT_KEYS);
    int schemaVersion = requireInt(root.get("schema_version"), "schema_version");
    if (schemaVersion != SaveAttemptRecoveryRecordV1.SCHEMA_VERSION) {
      throw new IllegalArgumentException("unsupported recovery-record schema version");
    }
    int recordVersion = requireInt(root.get("record_version"), "record_version");
    RecordState recordState =
        enumValue(RecordState.class, root.get("record_state"), "record_state");
    StorageProgress storageProgress =
        enumValue(StorageProgress.class, root.get("storage_progress"), "storage_progress");
    String sessionNonce = requireString(root.get("session_nonce"), "session_nonce");
    long ordinal = requireLong(root.get("ordinal"), "ordinal");
    String storedAttemptId = requireString(root.get("attempt_id"), "attempt_id");
    SaveAttemptBasisV1 basis =
        new SaveAttemptBasisV1(
            requireString(root.get("lineage_id"), "lineage_id"),
            requireString(root.get("opening_basis_id"), "opening_basis_id"),
            decodeNullableRoot(root.get("old_root_commit_id"), "old_root_commit_id"),
            RootCommitId.parse(
                requireString(root.get("candidate_root_commit_id"), "candidate_root_commit_id")));
    SaveAttemptPhaseV1 phase = enumValue(SaveAttemptPhaseV1.class, root.get("phase"), "phase");
    SaveCallbackEvidenceV1 callback =
        decodeCallback(requireObject(root.get("callback"), "callback"));
    String diagnosticCode = decodeNullableString(root.get("diagnostic_code"), "diagnostic_code");
    GenerationId candidateGenerationId =
        new GenerationId(
            requireString(root.get("candidate_generation_id"), "candidate_generation_id"));
    String candidateManifestSha256 =
        requirePrefixedSha256(root.get("candidate_manifest_sha256"), "candidate_manifest_sha256");
    SaveWriteModeV1 writeMode =
        enumValue(SaveWriteModeV1.class, root.get("write_mode"), "write_mode");
    SaveDiskEvidenceV1 diskEvidence =
        decodeNullableDiskEvidence(root.get("disk_evidence"), "disk_evidence");
    SaveAdjudicationDecisionV1 decision = decodeNullableDecision(root.get("decision"), "decision");
    String storedAttemptHash = requireSha256(root.get("attempt_hash"), "attempt_hash");
    String storedRecordHash = requireSha256(root.get("record_hash"), "record_hash");

    boolean snapshotConsumesOuterData =
        phase == SaveAttemptPhaseV1.ADJUDICATED || phase == SaveAttemptPhaseV1.RECOVERY_REQUIRED;
    SaveAttemptV1 attempt =
        new SaveAttemptV1(
            sessionNonce,
            ordinal,
            basis,
            phase,
            callback,
            snapshotConsumesOuterData ? diskEvidence : null,
            snapshotConsumesOuterData ? decision : null,
            diagnosticCode);
    SaveAttemptRecoveryRecordV1 record =
        new SaveAttemptRecoveryRecordV1(
            schemaVersion,
            recordVersion,
            recordState,
            storageProgress,
            attempt,
            candidateGenerationId,
            candidateManifestSha256,
            writeMode,
            diskEvidence,
            decision);
    if (!storedAttemptId.equals(record.attemptId())) {
      throw new IllegalArgumentException("attempt_id does not match session and ordinal");
    }
    if (!storedAttemptHash.equals(record.attemptHash())) {
      throw new IllegalArgumentException("attempt_hash does not match canonical attempt snapshot");
    }
    if (!storedRecordHash.equals(record.recordHash())) {
      throw new IllegalArgumentException("record_hash does not match canonical envelope payload");
    }
    if (!encode(record).equals(source)) {
      throw new IllegalArgumentException("recovery record is not canonical JSON");
    }
    return record;
  }

  private static void validateSourceBounds(String source) {
    if (source.length() > MAX_SOURCE_JAVA_CHARS) {
      throw new IllegalArgumentException("recovery record exceeds maximum Java character length");
    }
    int depth = 0;
    boolean inString = false;
    boolean escaped = false;
    for (int index = 0; index < source.length(); index++) {
      char character = source.charAt(index);
      if (character == '\uFEFF') {
        throw new IllegalArgumentException("recovery record must not contain a byte-order mark");
      }
      if (Character.isHighSurrogate(character)) {
        if (index + 1 >= source.length() || !Character.isLowSurrogate(source.charAt(index + 1))) {
          throw new IllegalArgumentException("recovery record contains an isolated high surrogate");
        }
        index++;
        continue;
      }
      if (Character.isLowSurrogate(character)) {
        throw new IllegalArgumentException("recovery record contains an isolated low surrogate");
      }
      if (inString) {
        if (escaped) {
          escaped = false;
        } else if (character == '\\') {
          escaped = true;
        } else if (character == '"') {
          inString = false;
        }
        continue;
      }
      if (character == '"') {
        inString = true;
      } else if (character == '{' || character == '[') {
        depth++;
        if (depth > MAX_NESTING_DEPTH) {
          throw new IllegalArgumentException("recovery record exceeds maximum nesting depth");
        }
      } else if (character == '}' || character == ']') {
        depth--;
        if (depth < 0) {
          throw new IllegalArgumentException("recovery record has unbalanced JSON nesting");
        }
      }
    }
    if (source.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_UTF8_BYTES) {
      throw new IllegalArgumentException("recovery record exceeds maximum UTF-8 byte length");
    }
  }

  private static void appendCallback(
      StringBuilder result, SaveCallbackEvidenceV1 callbackEvidence) {
    result.append('{');
    appendNamedString(result, "outcome", callbackEvidence.outcome().name(), true);
    appendNamedString(
        result,
        "detail_code",
        callbackEvidence.detailCode().isPresent() ? callbackEvidence.detailCode().get() : null,
        false);
    appendNamedString(result, "evidence_hash", callbackEvidence.evidenceHash(), false);
    result.append('}');
  }

  private static void appendDiskEvidence(StringBuilder result, SaveDiskEvidenceV1 diskEvidence) {
    result.append('{');
    appendNamedString(result, "attempt_id", diskEvidence.attemptId(), true);
    appendNamedString(result, "kind", diskEvidence.kind().name(), false);
    appendNamedString(
        result,
        "observed_root_commit_id",
        diskEvidence.observedRootCommitId().isPresent()
            ? diskEvidence.observedRootCommitId().get().value()
            : null,
        false);
    appendNamedString(
        result,
        "opening_basis_id",
        diskEvidence.openingBasisId().isPresent() ? diskEvidence.openingBasisId().get() : null,
        false);
    appendNamedString(
        result,
        "evidence_code",
        diskEvidence.evidenceCode().isPresent() ? diskEvidence.evidenceCode().get() : null,
        false);
    appendNamedString(result, "evidence_hash", diskEvidence.evidenceHash(), false);
    result.append('}');
  }

  private static SaveCallbackEvidenceV1 decodeCallback(Map<String, Object> object) {
    requireExactKeys(object, CALLBACK_KEYS);
    SaveCallbackOutcomeV1 outcome =
        enumValue(SaveCallbackOutcomeV1.class, object.get("outcome"), "callback outcome");
    String detailCode = decodeNullableString(object.get("detail_code"), "detail_code");
    SaveCallbackEvidenceV1 evidence = new SaveCallbackEvidenceV1(outcome, detailCode);
    if (!requireSha256(object.get("evidence_hash"), "callback evidence_hash")
        .equals(evidence.evidenceHash())) {
      throw new IllegalArgumentException("callback evidence_hash mismatch");
    }
    return evidence;
  }

  private static SaveDiskEvidenceV1 decodeNullableDiskEvidence(Object value, String label) {
    if (value == null) {
      return null;
    }
    Map<String, Object> object = requireObject(value, label);
    requireExactKeys(object, DISK_KEYS);
    SaveDiskEvidenceV1 evidence =
        new SaveDiskEvidenceV1(
            requireString(object.get("attempt_id"), "disk attempt_id"),
            enumValue(SaveDiskEvidenceKindV1.class, object.get("kind"), "disk kind"),
            decodeNullableRoot(object.get("observed_root_commit_id"), "observed_root_commit_id"),
            decodeNullableString(object.get("opening_basis_id"), "disk opening_basis_id"),
            decodeNullableString(object.get("evidence_code"), "evidence_code"));
    if (!requireSha256(object.get("evidence_hash"), "disk evidence_hash")
        .equals(evidence.evidenceHash())) {
      throw new IllegalArgumentException("disk evidence_hash mismatch");
    }
    return evidence;
  }

  private static SaveAdjudicationDecisionV1 decodeNullableDecision(Object value, String label) {
    if (value == null) {
      return null;
    }
    return enumValue(SaveAdjudicationDecisionV1.class, value, label);
  }

  private static RootCommitId decodeNullableRoot(Object value, String label) {
    if (value == null) {
      return null;
    }
    return RootCommitId.parse(requireString(value, label));
  }

  private static String decodeNullableString(Object value, String label) {
    if (value == null) {
      return null;
    }
    return requireString(value, label);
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

  private static String requireSha256(Object value, String label) {
    String hash = requireString(value, label);
    if (hash.length() != 64) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hexadecimal digits");
    }
    for (int index = 0; index < hash.length(); index++) {
      char character = hash.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(
            label + " must contain 64 lower-case hexadecimal digits");
      }
    }
    return hash;
  }

  private static String requirePrefixedSha256(Object value, String label) {
    String hash = requireString(value, label);
    String prefix = "sha256:";
    if (!hash.startsWith(prefix) || hash.length() != prefix.length() + 64) {
      throw new IllegalArgumentException(label + " must use sha256: followed by 64 hex digits");
    }
    for (int index = prefix.length(); index < hash.length(); index++) {
      char character = hash.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(label + " must use lower-case SHA-256 hex digits");
      }
    }
    return hash;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long numeric = requireLong(value, label);
    if (numeric < Integer.MIN_VALUE || numeric > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(label + " is outside int range");
    }
    return (int) numeric;
  }

  private static Map<String, Object> requireObject(Object value, String label) {
    if (value == null) {
      throw new IllegalArgumentException(label + " must be an object");
    }
    return StrictJson.asObject(value);
  }

  private static void requireExactKeys(Map<String, Object> object, Set<String> expected) {
    if (!object.keySet().equals(expected)) {
      throw new IllegalArgumentException("recovery-record schema mismatch");
    }
  }

  private static Set<String> keys(String... values) {
    return Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(values)));
  }

  private static void appendNamedString(
      StringBuilder result, String key, String value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    if (value == null) {
      result.append("null");
    } else {
      appendString(result, value);
    }
  }

  private static void appendNamedLong(StringBuilder result, String key, long value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':').append(value);
  }

  private static void appendString(StringBuilder result, String value) {
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          result.append("\\\"");
          break;
        case '\\':
          result.append("\\\\");
          break;
        case '\b':
          result.append("\\b");
          break;
        case '\f':
          result.append("\\f");
          break;
        case '\n':
          result.append("\\n");
          break;
        case '\r':
          result.append("\\r");
          break;
        case '\t':
          result.append("\\t");
          break;
        default:
          if (character < 0x20) {
            result.append("\\u");
            String hex = Integer.toHexString(character);
            for (int pad = hex.length(); pad < 4; pad++) {
              result.append('0');
            }
            result.append(hex);
          } else {
            result.append(character);
          }
          break;
      }
    }
    result.append('"');
  }
}
