/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacityCanonicalHashV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacityCanonicalHashV1
 *
 * 职责：
 *   按 Rust sxb-canonical 的领域标签、文本长度、大端整数、nullable 标记和哈希引用字节，
 *   重算影子保证金容量 journal 的规范 SHA-256。
 *
 * 边界与不变量：
 *   字段顺序和领域标签必须与 Rust MarginCapacityJournalV1 完全一致；条目只按 reservationId
 *   排序后写入。任何辅助器变更都会使跨语言 fixture 和已持久化状态哈希失配。
 *
 * 已知风险：
 *   该实现是独立规范写入器，尚未抽成跨模块公共组件；只能由对应兼容测试防止漂移。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 影子保证金容量 journal 的跨语言共享规范哈希。 */
final class MarginCapacityCanonicalHashV1 {
  private static final String DOMAIN = "SXB_MARGIN_CAPACITY_JOURNAL_V1";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private MarginCapacityCanonicalHashV1() {}

  static String compute(
      String accountId,
      GenerationId generationId,
      String riskPolicyId,
      String riskPolicyHash,
      List<MarginCapacityEntryV1> entries,
      long totalHeldMinorUnits) {
    MessageDigest digest = sha256();
    writeText(digest, DOMAIN);
    writeUnsignedInt(digest, "schemaVersion", MarginCapacitySnapshotV1.SCHEMA_VERSION);
    writeUnsignedInt(
        digest, "canonicalEncodingVersion", MarginCapacitySnapshotV1.CANONICAL_ENCODING_VERSION);
    writeTextField(digest, "accountId", accountId);
    writeTextField(digest, "generationId", generationId.toString());
    writeTextField(digest, "riskPolicyId", riskPolicyId);
    writeText(digest, "riskPolicyHash");
    writeHashReference(digest, riskPolicyHash);
    writeSignedLong(digest, "totalHeldMinorUnits", totalHeldMinorUnits);
    writeUnsignedInt(digest, "entryCount", entries.size());
    for (MarginCapacityEntryV1 entry : entries) {
      writeTextField(digest, "reservationId", entry.reservationId());
      writeTextField(digest, "orderId", entry.orderId());
      writeTextField(digest, "instrumentId", entry.instrumentId());
      writeSignedLong(digest, "amountMinorUnits", entry.amount().minorUnits());
      writeSignedLong(digest, "accountLedgerVersion", entry.accountLedgerVersion());
      writeSignedLong(digest, "createdTick", entry.createdTick());
      writeTextField(digest, "status", entry.status().name());
      writeSignedLong(digest, "consumedAmountMinorUnits", entry.consumedAmount().minorUnits());
      writeSignedLong(digest, "releasedAmountMinorUnits", entry.releasedAmount().minorUnits());
      writeOptionalSignedLong(
          digest,
          "settlementTick",
          entry.settlementTick().isPresent() ? entry.settlementTick().getAsLong() : null);
      writeSignedLong(digest, "version", entry.version());
      writeTextField(digest, "reserveCommandId", entry.reserveCommandId());
      writeOptionalText(
          digest,
          "settleCommandId",
          entry.settleCommandId().isPresent() ? entry.settleCommandId().get() : null);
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

  private static void writeUnsignedInt(MessageDigest digest, String tag, int value) {
    writeText(digest, tag);
    writeInt(digest, value);
  }

  private static void writeTextField(MessageDigest digest, String tag, String value) {
    writeText(digest, tag);
    writeText(digest, value);
  }

  private static void writeSignedLong(MessageDigest digest, String tag, long value) {
    writeText(digest, tag);
    writeLong(digest, value);
  }

  private static void writeOptionalSignedLong(MessageDigest digest, String tag, Long value) {
    writeText(digest, tag);
    if (value == null) {
      digest.update((byte) 0);
    } else {
      digest.update((byte) 1);
      writeLong(digest, value.longValue());
    }
  }

  private static void writeOptionalText(MessageDigest digest, String tag, String value) {
    writeText(digest, tag);
    if (value == null) {
      digest.update((byte) 0);
    } else {
      digest.update((byte) 1);
      writeText(digest, value);
    }
  }

  private static void writeHashReference(MessageDigest digest, String value) {
    for (int index = 0; index < value.length(); index += 2) {
      int high = lowerHexNibble(value.charAt(index));
      int low = lowerHexNibble(value.charAt(index + 1));
      digest.update((byte) ((high << 4) | low));
    }
  }

  private static void writeText(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    writeInt(digest, bytes.length);
    digest.update(bytes);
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

  private static int lowerHexNibble(char value) {
    if (value >= '0' && value <= '9') {
      return value - '0';
    }
    if (value >= 'a' && value <= 'f') {
      return value - 'a' + 10;
    }
    throw new IllegalArgumentException("riskPolicyHash must be lower-case SHA-256");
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
