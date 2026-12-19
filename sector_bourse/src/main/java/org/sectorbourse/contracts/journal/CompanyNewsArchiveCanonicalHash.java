/*
 * 职责：按固定字段顺序计算公司历史新闻档案的 canonical SHA-256。
 * 边界：编码顺序属于持久化兼容边界，撤回或增字段必须提升 journal schema。
 */
package org.sectorbourse.contracts.journal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 公司历史新闻档案的包私有规范哈希。 */
final class CompanyNewsArchiveCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private CompanyNewsArchiveCanonicalHash() {}

  static String snapshot(CompanyNewsArchiveSnapshotV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_COMPANY_NEWS_ARCHIVE_V1");
    update(digest, Integer.toString(value.entryCount()));
    for (CompanyNewsArchiveEntryV1 entry : value.entries()) {
      update(digest, entry.companyId());
      update(digest, entry.marketId().isPresent() ? entry.marketId().get() : "");
      update(digest, Long.toString(entry.gameDay()));
      update(digest, Long.toString(entry.tick()));
      update(digest, entry.kind().name());
      update(digest, entry.sourceId());
      update(digest, entry.sourceHash());
      update(digest, entry.signalKind().isPresent() ? entry.signalKind().get().name() : "");
      update(
          digest,
          entry.effectivePressureDeltaBps().isPresent()
              ? Long.toString(entry.effectivePressureDeltaBps().getAsLong())
              : "");
      update(
          digest, entry.lifecycleReason().isPresent() ? entry.lifecycleReason().get().name() : "");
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
