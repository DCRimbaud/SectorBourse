/*
 * 测试职责：为不加载原生 DLL 的 Java 回归提供独立的账本排序与 SHA-256 摘要 oracle。
 * 边界：只存在于测试源码，不进入生产 JAR；不读取游戏、原生库或存档。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.testfixtures;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.modules.accounting.LedgerSnapshot;

/** 测试专用的规范交易排序与账户分区摘要 oracle。 */
public final class TestLedgerSnapshotDigestPortV1 implements LedgerSnapshot.PortV1 {
  /** 无状态测试单例。 */
  public static final TestLedgerSnapshotDigestPortV1 INSTANCE =
      new TestLedgerSnapshotDigestPortV1();

  private static final int ENCODING_VERSION = 2;
  private static final char[] HEX = "0123456789abcdef".toCharArray();
  private static final Comparator<LedgerTransaction> TRANSACTION_ORDER =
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

  private TestLedgerSnapshotDigestPortV1() {}

  @Override
  public LedgerSnapshot.DigestResultV1 digest(String accountId, List<LedgerTransaction> source) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(source, "source");
    List<Integer> orderedIndices = new ArrayList<Integer>(source.size());
    for (int index = 0; index < source.size(); index++) {
      LedgerTransaction transaction = Objects.requireNonNull(source.get(index), "transaction");
      if (!accountId.equals(transaction.accountId())) {
        throw new IllegalArgumentException(
            "ledger digest transaction account does not match accountId");
      }
      orderedIndices.add(Integer.valueOf(index));
    }
    boolean inputStrictlyOrdered = true;
    for (int index = 1; index < source.size(); index++) {
      if (TRANSACTION_ORDER.compare(source.get(index - 1), source.get(index)) >= 0) {
        inputStrictlyOrdered = false;
        break;
      }
    }
    Collections.sort(
        orderedIndices,
        new Comparator<Integer>() {
          @Override
          public int compare(Integer left, Integer right) {
            return TRANSACTION_ORDER.compare(
                source.get(left.intValue()), source.get(right.intValue()));
          }
        });

    MessageDigest digest = sha256();
    writeString(digest, "sector_bourse.ledger.account-snapshot");
    writeInt(digest, ENCODING_VERSION);
    writeString(digest, accountId);
    writeInt(digest, source.size());
    for (Integer index : orderedIndices) {
      LedgerTransaction transaction = source.get(index.intValue());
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
    return new LedgerSnapshot.DigestResultV1(
        source.size(), orderedIndices, toHex(digest.digest()), inputStrictlyOrdered);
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
