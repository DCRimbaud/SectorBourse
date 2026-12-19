// 综合日志规范哈希：按固定字段顺序绑定子日志身份、状态、金额和证据。
// 该算法是持久化兼容边界；改动字段顺序或编码必须提升编码版本。
// 最近修改：2026-12-12。
package org.sectorbourse.contracts.journal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 组合保存日志的包私有规范哈希。 */
final class SectorBourseJournalCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private SectorBourseJournalCanonicalHash() {}

  static String snapshot(SectorBourseJournalSnapshotV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_SECTOR_BOURSE_JOURNAL_V1");
    update(digest, value.openingBalance().snapshotHash());
    if (!value.walletJournal().intents().isEmpty()) {
      update(digest, "WALLET_JOURNAL");
      update(digest, value.walletJournal().snapshotHash());
    }
    java.util.List<org.sectorbourse.contracts.company.CompanyCatalogBindingV1> bindings =
        value.companyCatalogBindings().bindings();
    if (!bindings.isEmpty()) {
      update(digest, "COMPANY_CATALOG_BINDINGS");
      update(digest, Integer.toString(bindings.size()));
      for (org.sectorbourse.contracts.company.CompanyCatalogBindingV1 binding : bindings) {
        update(digest, binding.legacyCompanyId());
        update(digest, binding.portableCompanyId());
      }
    }
    if (!value.companyNewsArchive().isEmpty()) {
      update(digest, "COMPANY_NEWS_ARCHIVE");
      update(digest, value.companyNewsArchive().stateHash());
    }
    if (!value.industryDisruptionLedger().isEmpty()) {
      update(digest, "INDUSTRY_DISRUPTION_LEDGER");
      update(digest, value.industryDisruptionLedger().stateHash());
    }
    if (value.campaignStartConfiguration().isPresent()) {
      update(digest, "CAMPAIGN_START_CONFIGURATION");
      update(digest, value.campaignStartConfiguration().get().configurationHash());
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
