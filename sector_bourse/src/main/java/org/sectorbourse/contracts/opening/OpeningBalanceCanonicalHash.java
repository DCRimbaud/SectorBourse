// 期初余额认领的包私有规范 SHA-256 编码器，产出认领键、载荷哈希、认领哈希、冻结证据哈希、意图哈希与日志快照哈希。
// 编码契约：每段输入前缀带版本化域分隔标签，并以 4 字节大端长度前缀写入 UTF-8 字节，防止拼接歧义。
// 哈希输出为小写十六进制字符串；可选字段以显式哨兵（如 no-ledger、no-claim）编码，保证同构输入哈希稳定。
// 哈希值一旦写入持久化记录即视为 ABI，字段顺序与标签变更属于破坏性变更；SHA-256 不可用时抛出 IllegalStateException。

package org.sectorbourse.contracts.opening;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;

/** 包私有的规范 SHA-256 编码器，用于期初余额认领。 */
final class OpeningBalanceCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  /** 阻止实例化。 */
  private OpeningBalanceCanonicalHash() {}

  static String claimKey(String lineageId, String openingBasisId, String accountId) {
    MessageDigest digest = digest();
    update(digest, "SXB_OPENING_BALANCE_CLAIM_KEY_V1");
    update(digest, lineageId);
    update(digest, openingBasisId);
    update(digest, accountId);
    return finish(digest);
  }

  static String payloadHash(OpeningBalanceClaimRequestV1 request) {
    MessageDigest digest = digest();
    update(digest, "SXB_OPENING_BALANCE_PAYLOAD_V1");
    update(digest, request.lineageId());
    update(digest, request.openingBasisId());
    update(digest, request.accountId());
    update(digest, Long.toString(request.amount().minorUnits()));
    update(digest, request.sourceKind());
    update(digest, request.sourceVersion());
    update(digest, request.sourceEvidenceHash());
    update(digest, request.policyVersion());
    update(digest, Long.toString(request.gameDay()));
    return finish(digest);
  }

  static String claim(OpeningBalanceClaimV1 claim) {
    MessageDigest digest = digest();
    update(digest, "SXB_OPENING_BALANCE_CLAIM_V1");
    update(digest, claim.request().claimKey());
    update(digest, claim.request().payloadHash());
    update(digest, claim.status().name());
    Optional<String> transactionId = claim.ledgerTransactionId();
    if (transactionId.isPresent()) {
      update(digest, "ledger");
      update(digest, transactionId.get());
    } else {
      update(digest, "no-ledger");
    }
    return finish(digest);
  }

  static String frozenEvidence(OpeningBalanceClaimRequestV1 request) {
    MessageDigest digest = digest();
    update(digest, "SXB_OPENING_BALANCE_FROZEN_EVIDENCE_V1");
    update(digest, request.claimKey());
    update(digest, request.payloadHash());
    update(digest, request.transactionId());
    update(digest, request.idempotencyKey());
    update(digest, request.sourceBusinessKey());
    return finish(digest);
  }

  static String intent(OpeningBalanceIntentV1 intent) {
    MessageDigest digest = digest();
    update(digest, "SXB_OPENING_BALANCE_INTENT_V1");
    update(digest, intent.intentId());
    update(digest, intent.frozenEvidenceHash());
    update(digest, intent.status().name());
    Optional<OpeningBalanceClaimV1> claim = intent.claim();
    if (claim.isPresent()) {
      update(digest, claim.get().claimHash());
    } else {
      update(digest, "no-claim");
    }
    return finish(digest);
  }

  static String journalSnapshot(OpeningBalanceIntentJournalSnapshotV1 snapshot) {
    MessageDigest digest = digest();
    update(digest, "SXB_OPENING_BALANCE_INTENT_JOURNAL_V1");
    update(digest, snapshot.openingBasisId());
    update(digest, Integer.toString(snapshot.intents().size()));
    for (OpeningBalanceIntentV1 intent : snapshot.intents()) {
      update(digest, intent.intentHash());
    }
    return finish(digest);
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
