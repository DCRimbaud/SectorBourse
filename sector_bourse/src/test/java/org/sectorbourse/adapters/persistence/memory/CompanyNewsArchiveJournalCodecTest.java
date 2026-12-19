/*
 * 职责：验证 journal v3 对公司历史新闻档案的 canonical 往返、旧版兼容和篡改拒绝。
 * 边界：只编码内存快照，不写 StateStore 或读取游戏。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;

class CompanyNewsArchiveJournalCodecTest {
  private static final String PORTABLE_A =
      "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String HASH_A =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String HASH_B =
      "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";

  @Test
  void v3RoundTripsArchiveWithBindingsAndKeepsCanonicalOrder() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    CompanyCatalogBindingJournalSnapshotV1 bindings =
        new CompanyCatalogBindingJournalSnapshotV1(
            Collections.singletonList(new CompanyCatalogBindingV1("legacy-a", PORTABLE_A)));
    CompanyNewsArchiveSnapshotV1 archive =
        new CompanyNewsArchiveSnapshotV1(
            Arrays.asList(lifecycle("company-a", 9L), signal("company-a", 8L, 0L)));
    SectorBourseJournalSnapshotV1 v3 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(), legacy.walletJournal(), bindings, archive);

    String encoded = SectorBourseJournalCodec.encode(v3);
    SectorBourseJournalSnapshotV1 decoded = SectorBourseJournalCodec.decode(encoded);

    assertTrue(encoded.startsWith("{\"schema\":\"sector_bourse.journal.v3\""));
    assertEquals(v3.snapshotHash(), decoded.snapshotHash());
    assertEquals(archive, decoded.companyNewsArchive());
    assertEquals(2, decoded.companyNewsArchive().entryCount());
    assertEquals(1, decoded.companyCatalogBindings().bindings().size());
    assertEquals(encoded, SectorBourseJournalCodec.encode(decoded));
  }

  @Test
  void v3ArchiveWithoutBindingsRoundTripsAndV2StaysReadable() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    SectorBourseJournalSnapshotV1 v3 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            legacy.walletJournal(),
            new CompanyCatalogBindingJournalSnapshotV1(),
            new CompanyNewsArchiveSnapshotV1(
                Collections.singletonList(signal("company-a", 8L, 0L))));

    String encoded = SectorBourseJournalCodec.encode(v3);
    SectorBourseJournalSnapshotV1 decoded = SectorBourseJournalCodec.decode(encoded);

    assertTrue(encoded.startsWith("{\"schema\":\"sector_bourse.journal.v3\""));
    assertEquals(v3, decoded);
    assertFalse(decoded.companyNewsArchive().isEmpty());

    SectorBourseJournalSnapshotV1 v2 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            legacy.walletJournal(),
            new CompanyCatalogBindingJournalSnapshotV1(
                Collections.singletonList(new CompanyCatalogBindingV1("legacy-a", PORTABLE_A))));
    String v2Text = SectorBourseJournalCodec.encode(v2);
    assertTrue(v2Text.startsWith("{\"schema\":\"sector_bourse.journal.v2\""));
    assertEquals(v2, SectorBourseJournalCodec.decode(v2Text));
  }

  @Test
  void tamperedArchiveEntryOrHashFailsCanonicalDecode() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    SectorBourseJournalSnapshotV1 v3 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            legacy.walletJournal(),
            new CompanyCatalogBindingJournalSnapshotV1(),
            new CompanyNewsArchiveSnapshotV1(
                Collections.singletonList(signal("company-a", 8L, 0L))));
    String encoded = SectorBourseJournalCodec.encode(v3);

    assertThrows(
        IllegalArgumentException.class,
        () -> SectorBourseJournalCodec.decode(encoded.replace(HASH_A, HASH_B)));
    assertThrows(
        IllegalArgumentException.class,
        () -> SectorBourseJournalCodec.decode(encoded.replace("\"game_day\":8", "\"game_day\":9")));
    assertThrows(
        IllegalArgumentException.class,
        () -> SectorBourseJournalCodec.decode(encoded.replace("company-a", "company-b")));
  }

  private static CompanyNewsArchiveEntryV1 signal(String companyId, long day, long tick) {
    return CompanyNewsArchiveEntryV1.restore(
        companyId,
        Optional.of("market-a"),
        day,
        tick,
        CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL,
        "source-a",
        HASH_A,
        Optional.of(PublicMarketSignalKindV1.COMMODITY_DEFICIT),
        OptionalLong.of(-250L),
        Optional.<CompanyLifecycleReasonCodeV1>empty());
  }

  private static CompanyNewsArchiveEntryV1 lifecycle(String companyId, long day) {
    return CompanyNewsArchiveEntryV1.restore(
        companyId,
        Optional.<String>empty(),
        day,
        0L,
        CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT,
        "event-a",
        HASH_B,
        Optional.<PublicMarketSignalKindV1>empty(),
        OptionalLong.empty(),
        Optional.of(CompanyLifecycleReasonCodeV1.COMPANY_LISTED));
  }
}
