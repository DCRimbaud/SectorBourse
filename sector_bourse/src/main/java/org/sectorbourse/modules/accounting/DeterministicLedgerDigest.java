/*
 * 职责：用于不可变账本快照的规范 SHA-256 编码器。
 * 边界：账本、余额和预占状态必须通过显式端口提交；失败不得留下半更新，集合访问保持不可变。
 */
package org.sectorbourse.modules.accounting;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;

/** 用于不可变账本快照的规范 SHA-256 编码器。 */
final class DeterministicLedgerDigest {
  /** 规范帐户快照编码版本。 */
  static final int ENCODING_VERSION = 2;

  /** 比较器与快照构造共享以避免插入顺序依赖性。 */
  static final Comparator<LedgerTransaction> TRANSACTION_ORDER =
      new Comparator<LedgerTransaction>() {
        @Override
        public int compare(LedgerTransaction left, LedgerTransaction right) {
          int accountComparison = left.accountId().compareTo(right.accountId());
          if (accountComparison != 0) {
            return accountComparison;
          }
          int tickComparison = Long.compare(left.tick(), right.tick());
          return tickComparison != 0
              ? tickComparison
              : left.transactionId().compareTo(right.transactionId());
        }
      };

  /** ASCII 用于最终输出的十六进制数字。 */
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  /** 创建一个无状态摘要助手。 */
  private DeterministicLedgerDigest() {}

  static String hash(String accountId, List<LedgerTransaction> source) {
    List<LedgerTransaction> transactions = new ArrayList<LedgerTransaction>(source);
    Collections.sort(transactions, TRANSACTION_ORDER);
    MessageDigest digest = sha256();
    writeString(digest, "sector_bourse.ledger.account-snapshot");
    writeInt(digest, ENCODING_VERSION);
    writeString(digest, accountId);
    writeInt(digest, transactions.size());
    for (LedgerTransaction transaction : transactions) {
      writeString(digest, transaction.accountId());
      writeString(digest, transaction.transactionId());
      writeString(digest, transaction.idempotencyKey());
      writeLong(digest, transaction.tick());
      writeString(digest, transaction.kind().name());
      writeString(digest, transaction.status().name());
      writeOptionalString(digest, transaction.sourceEventId().orElse(null));
      writeOptionalString(digest, transaction.sourceBusinessKey().orElse(null));
      writeOptionalString(digest, transaction.terminationBatchIdentityHash().orElse(null));
      writeInt(
          digest,
          transaction.settlementCashflowVersion().isPresent()
              ? transaction.settlementCashflowVersion().getAsInt()
              : 0);
      writeInt(digest, transaction.postings().size());
      for (LedgerPosting posting : transaction.postings()) {
        writeString(digest, posting.accountCode().name());
        writeLong(digest, posting.debit().minorUnits());
        writeLong(digest, posting.credit().minorUnits());
        writeOptionalString(digest, posting.instrumentId().orElse(null));
        writeLong(digest, posting.quantity().isPresent() ? posting.quantity().getAsLong() : 0L);
        writeOptionalString(digest, posting.terminationBatchIdentityHash().orElse(null));
        writeInt(
            digest,
            posting.settlementCashflowVersion().isPresent()
                ? posting.settlementCashflowVersion().getAsInt()
                : 0);
        writeOptionalString(digest, posting.memoKey().orElse(null));
      }
    }
    return toHex(digest.digest());
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("Required SHA-256 algorithm is unavailable", exception);
    }
  }

  private static void writeInt(MessageDigest digest, int value) {
    digest.update((byte) (value >>> 24));
    digest.update((byte) (value >>> 16));
    digest.update((byte) (value >>> 8));
    digest.update((byte) value);
  }

  private static void writeLong(MessageDigest digest, long value) {
    writeInt(digest, (int) (value >>> 32));
    writeInt(digest, (int) value);
  }

  private static void writeOptionalString(MessageDigest digest, String value) {
    if (value == null) {
      writeInt(digest, -1);
      return;
    }
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    writeInt(digest, bytes.length);
    digest.update(bytes);
  }

  private static void writeString(MessageDigest digest, String value) {
    writeOptionalString(digest, value);
  }

  private static String toHex(byte[] bytes) {
    char[] output = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
