/*
 * 测试职责：验证 journal v4 停产基线的 canonical 往返、旧版兼容和篡改拒绝。
 * 边界：只编码内存快照，不写 StateStore 或读取游戏。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

class IndustryDisruptionJournalCodecTest {
  @Test
  void v4RoundTripsDisruptionLedgerAndPreservesCanonicalEncoding() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    IndustryDisruptionLedgerSnapshotV1 ledger =
        new IndustryDisruptionLedgerSnapshotV1(
            12L,
            Arrays.asList(
                evidence("market-b:industry-b", OptionalLong.empty(), OptionalLong.of(5_000L)),
                evidence(
                    "market-a:industry-a", OptionalLong.of(30_000L), OptionalLong.of(60_000L))));
    SectorBourseJournalSnapshotV1 v4 =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            legacy.walletJournal(),
            new CompanyCatalogBindingJournalSnapshotV1(),
            new CompanyNewsArchiveSnapshotV1(),
            ledger);

    String encoded = SectorBourseJournalCodec.encode(v4);
    SectorBourseJournalSnapshotV1 decoded = SectorBourseJournalCodec.decode(encoded);

    assertTrue(encoded.startsWith("{\"schema\":\"sector_bourse.journal.v4\""));
    assertEquals(v4, decoded);
    assertEquals(ledger, decoded.industryDisruptionLedger());
    assertEquals(encoded, SectorBourseJournalCodec.encode(decoded));
  }

  @Test
  void tamperedLedgerDayFacilityOrHashFailsCanonicalDecode() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    IndustryDisruptionLedgerSnapshotV1 ledger =
        new IndustryDisruptionLedgerSnapshotV1(
            12L,
            Collections.singletonList(
                evidence(
                    "market-a:industry-a", OptionalLong.of(30_000L), OptionalLong.of(60_000L))));
    String encoded =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                legacy.openingBalance(),
                legacy.walletJournal(),
                new CompanyCatalogBindingJournalSnapshotV1(),
                new CompanyNewsArchiveSnapshotV1(),
                ledger));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            SectorBourseJournalCodec.decode(
                encoded.replace("\"last_game_day\":12", "\"last_game_day\":13")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SectorBourseJournalCodec.decode(
                encoded.replace("market-a:industry-a", "market-a:industry-b")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SectorBourseJournalCodec.decode(
                encoded.replace(
                    "\"state_hash\":\"" + ledger.stateHash(),
                    "\"state_hash\":\"" + repeat('0', 64))));
  }

  @Test
  void v4RoundTripsWithWalletAndCatalogBindings() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    WalletSagaCommand command =
        WalletSagaCommand.deposit("wallet-v4", "player", Money.ofCredits(20L), 1L);
    WalletIntent intent =
        WalletIntent.prepared(
            command,
            Money.ofCredits(20L),
            new WalletSnapshot("player", Money.ofCredits(100L)),
            Money.zero());
    CompanyCatalogBindingJournalSnapshotV1 bindings =
        new CompanyCatalogBindingJournalSnapshotV1(
            Collections.singletonList(
                new CompanyCatalogBindingV1(
                    "legacy-company",
                    "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")));
    IndustryDisruptionLedgerSnapshotV1 ledger =
        new IndustryDisruptionLedgerSnapshotV1(
            7L,
            Collections.singletonList(
                evidence(
                    "market-a:industry-a", OptionalLong.of(30_000L), OptionalLong.of(60_000L))));
    SectorBourseJournalSnapshotV1 snapshot =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            new WalletSagaJournalSnapshotV1(Collections.singletonList(intent)),
            bindings,
            new CompanyNewsArchiveSnapshotV1(),
            ledger);

    String encoded = SectorBourseJournalCodec.encode(snapshot);
    SectorBourseJournalSnapshotV1 decoded = SectorBourseJournalCodec.decode(encoded);

    assertTrue(encoded.startsWith("{\"schema\":\"sector_bourse.journal.v4\""));
    assertEquals(snapshot, decoded);
    assertEquals(1, decoded.walletJournal().intents().size());
    assertEquals(1, decoded.companyCatalogBindings().bindings().size());
    assertEquals(ledger, decoded.industryDisruptionLedger());
  }

  private static IndustryDisruptionFacilityEvidenceV1 evidence(
      String facilityId, OptionalLong income, OptionalLong remainingDaysMilli) {
    return IndustryDisruptionFacilityEvidenceV1.of(
        facilityId,
        income,
        remainingDaysMilli,
        OptionalLong.of(0L),
        OptionalLong.of(0L),
        false,
        true);
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
