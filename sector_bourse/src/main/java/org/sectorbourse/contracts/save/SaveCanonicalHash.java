// 包私有工具类，为保存契约的各类证据与尝试记录计算规范 SHA-256 哈希。
// 每个字段以长度前缀方式写入摘要，Optional 用 present/absent 标记，保证编码无歧义。
// 若运行环境缺少 SHA-256 算法则抛出 IllegalStateException，属于不可恢复失败。

package org.sectorbourse.contracts.save;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.RootCommitId;

/** 包私有的规范 SHA-256 编码器，用于保存尝试契约。 */
final class SaveCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  /** 阻止实例化。 */
  private SaveCanonicalHash() {}

  static String callbackEvidence(SaveCallbackEvidenceV1 evidence) {
    MessageDigest digest = digest();
    update(digest, "SXB_SAVE_CALLBACK_EVIDENCE_V1");
    update(digest, evidence.outcome().name());
    updateOptional(digest, evidence.detailCode());
    return finish(digest);
  }

  static String diskEvidence(SaveDiskEvidenceV1 evidence) {
    MessageDigest digest = digest();
    update(digest, "SXB_SAVE_DISK_EVIDENCE_V1");
    update(digest, evidence.attemptId());
    update(digest, evidence.kind().name());
    updateOptionalRoot(digest, evidence.observedRootCommitId());
    updateOptional(digest, evidence.openingBasisId());
    updateOptional(digest, evidence.evidenceCode());
    return finish(digest);
  }

  static String attempt(SaveAttemptV1 attempt) {
    MessageDigest digest = digest();
    update(digest, "SXB_SAVE_ATTEMPT_V1");
    update(digest, attempt.sessionNonce());
    update(digest, Long.toString(attempt.ordinal()));
    update(digest, attempt.lineageId());
    update(digest, attempt.openingBasisId());
    updateOptionalRoot(digest, attempt.oldRootCommitId());
    update(digest, attempt.candidateRootCommitId().value());
    update(digest, attempt.phase().name());
    update(digest, attempt.callbackEvidence().evidenceHash());
    Optional<SaveDiskEvidenceV1> disk = attempt.diskEvidence();
    if (disk.isPresent()) {
      update(digest, "disk");
      update(digest, disk.get().evidenceHash());
    } else {
      update(digest, "no-disk");
    }
    Optional<SaveAdjudicationDecisionV1> decision = attempt.decision();
    update(digest, decision.isPresent() ? decision.get().name() : "no-decision");
    updateOptional(digest, attempt.diagnosticCode());
    return finish(digest);
  }

  static String saveAttemptRecoveryRecord(SaveAttemptRecoveryRecordV1 record) {
    MessageDigest digest = digest();
    update(digest, "SXB_SAVE_ATTEMPT_RECOVERY_RECORD_V1");
    update(digest, Integer.toString(record.schemaVersion()));
    update(digest, Integer.toString(record.recordVersion()));
    update(digest, record.recordState().name());
    update(digest, record.storageProgress().name());
    SaveAttemptV1 attempt = record.attemptSnapshot();
    update(digest, attempt.sessionNonce());
    update(digest, Long.toString(attempt.ordinal()));
    update(digest, attempt.attemptId());
    update(digest, attempt.lineageId());
    update(digest, attempt.openingBasisId());
    updateOptionalRoot(digest, attempt.oldRootCommitId());
    update(digest, attempt.candidateRootCommitId().value());
    update(digest, attempt.phase().name());
    update(digest, attempt.callbackEvidence().outcome().name());
    updateOptional(digest, attempt.callbackEvidence().detailCode());
    update(digest, attempt.callbackEvidence().evidenceHash());
    updateOptional(digest, attempt.diagnosticCode());
    update(digest, record.candidateGenerationId().value());
    update(digest, record.candidateManifestSha256());
    update(digest, record.writeMode().name());
    Optional<SaveDiskEvidenceV1> diskEvidence = record.diskEvidence();
    if (diskEvidence.isPresent()) {
      SaveDiskEvidenceV1 evidence = diskEvidence.get();
      update(digest, "disk");
      update(digest, evidence.attemptId());
      update(digest, evidence.kind().name());
      updateOptionalRoot(digest, evidence.observedRootCommitId());
      updateOptional(digest, evidence.openingBasisId());
      updateOptional(digest, evidence.evidenceCode());
      update(digest, evidence.evidenceHash());
    } else {
      update(digest, "no-disk");
    }
    Optional<SaveAdjudicationDecisionV1> decision = record.decision();
    update(digest, decision.isPresent() ? decision.get().name() : "no-decision");
    update(digest, attempt.attemptHash());
    return finish(digest);
  }

  static String result(SaveAttemptResultV1 result) {
    MessageDigest digest = digest();
    update(digest, "SXB_SAVE_ATTEMPT_RESULT_V1");
    update(digest, result.status().name());
    Optional<SaveAttemptV1> attempt = result.attempt();
    update(digest, attempt.isPresent() ? attempt.get().attemptHash() : "no-attempt");
    Optional<SaveAdjudicationDecisionV1> decision = result.decision();
    update(digest, decision.isPresent() ? decision.get().name() : "no-decision");
    update(digest, Boolean.toString(result.writesAllowed()));
    updateOptional(digest, result.diagnosticCode());
    return finish(digest);
  }

  private static void updateOptional(MessageDigest digest, Optional<String> value) {
    if (value.isPresent()) {
      update(digest, "present");
      update(digest, value.get());
    } else {
      update(digest, "absent");
    }
  }

  private static void updateOptionalRoot(MessageDigest digest, Optional<RootCommitId> value) {
    if (value.isPresent()) {
      update(digest, "present");
      update(digest, value.get().value());
    } else {
      update(digest, "absent");
    }
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
