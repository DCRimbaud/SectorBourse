/*
 * 测试职责：验证 journal v2 对旧公司键到 portable 目录编号绑定的 canonical 往返和冲突拒绝。
 * 边界：只使用空期初/钱包 journal 夹具，不写存档或读取游戏目录。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;

class CompanyCatalogBindingJournalCodecTest {
  private static final String PORTABLE_A =
      "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String PORTABLE_B =
      "company.v1.bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

  @Test
  void journalV2RoundTripsStableBindingsAndKeepsLegacyV1Readable() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    CompanyCatalogBindingJournalSnapshotV1 bindings =
        new CompanyCatalogBindingJournalSnapshotV1(
            Arrays.asList(
                new CompanyCatalogBindingV1("legacy-z", PORTABLE_B),
                new CompanyCatalogBindingV1("legacy-a", PORTABLE_A)));
    SectorBourseJournalSnapshotV1 v2 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(), legacy.walletJournal(), bindings);

    String encoded = SectorBourseJournalCodec.encode(v2);
    SectorBourseJournalSnapshotV1 decoded = SectorBourseJournalCodec.decode(encoded);

    assertTrue(encoded.startsWith("{\"schema\":\"sector_bourse.journal.v2\""));
    assertEquals(v2.snapshotHash(), decoded.snapshotHash());
    assertEquals(2, decoded.companyCatalogBindings().bindings().size());
    assertEquals("legacy-a", decoded.companyCatalogBindings().bindings().get(0).legacyCompanyId());
    assertEquals(encoded, SectorBourseJournalCodec.encode(decoded));
  }

  @Test
  void conflictingLegacyBindingsAndTamperedCanonicalTextFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CompanyCatalogBindingJournalSnapshotV1(
                Arrays.asList(
                    new CompanyCatalogBindingV1("legacy-a", PORTABLE_A),
                    new CompanyCatalogBindingV1("legacy-a", PORTABLE_B))));

    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    SectorBourseJournalSnapshotV1 v2 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            legacy.walletJournal(),
            new CompanyCatalogBindingJournalSnapshotV1(
                Arrays.asList(new CompanyCatalogBindingV1("legacy-a", PORTABLE_A))));
    String encoded = SectorBourseJournalCodec.encode(v2);
    assertFalse(encoded.contains("legacy-b"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SectorBourseJournalCodec.decode(encoded.replace(PORTABLE_A, PORTABLE_B)));
  }
}
