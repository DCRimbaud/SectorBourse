/*
 * 测试职责：验证 journal v5 开局配置的 canonical 往返、可选子载荷和哈希篡改拒绝。
 * 边界：只构造内存快照，不读取游戏设置、不发布 StateStore 代次。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.TestNpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/** journal v5 开局配置载体的严格 codec 回归。 */
class CampaignStartConfigurationJournalCodecTest {
  @Test
  void v5RoundTripsConfigurationAloneAndWithExistingOptionalJournalParts() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    CampaignStartConfigurationV1 configuration = configuration();
    SectorBourseJournalSnapshotV1 minimal =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            legacy.walletJournal(),
            new CompanyCatalogBindingJournalSnapshotV1(),
            new CompanyNewsArchiveSnapshotV1(),
            org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1.empty(),
            configuration);

    String minimalText = SectorBourseJournalCodec.encode(minimal);
    SectorBourseJournalSnapshotV1 decodedMinimal = SectorBourseJournalCodec.decode(minimalText);

    assertTrue(minimalText.startsWith("{\"schema\":\"sector_bourse.journal.v5\""));
    assertTrue(minimalText.contains("\"campaign_start_configuration\""));
    assertFalse(minimalText.contains("\"wallet_journal\""));
    assertFalse(minimalText.contains("\"company_catalog_bindings\""));
    assertEquals(configuration, decodedMinimal.campaignStartConfiguration().get());
    assertEquals(minimalText, SectorBourseJournalCodec.encode(decodedMinimal));

    WalletIntent intent =
        WalletIntent.prepared(
            WalletSagaCommand.deposit("wallet-v5", "player", Money.ofCredits(20L), 1L),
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
                IndustryDisruptionFacilityEvidenceV1.of(
                    "market-a:industry-a",
                    OptionalLong.of(30_000L),
                    OptionalLong.of(60_000L),
                    OptionalLong.of(0L),
                    OptionalLong.of(0L),
                    false,
                    true)));
    SectorBourseJournalSnapshotV1 full =
        new SectorBourseJournalSnapshotV1(
            legacy.openingBalance(),
            new WalletSagaJournalSnapshotV1(Collections.singletonList(intent)),
            bindings,
            new CompanyNewsArchiveSnapshotV1(),
            ledger,
            configuration);
    String fullText = SectorBourseJournalCodec.encode(full);
    SectorBourseJournalSnapshotV1 decodedFull = SectorBourseJournalCodec.decode(fullText);

    assertTrue(fullText.startsWith("{\"schema\":\"sector_bourse.journal.v5\""));
    assertTrue(fullText.contains("\"wallet_journal\""));
    assertTrue(fullText.contains("\"company_catalog_bindings\""));
    assertTrue(fullText.contains("\"industry_disruption_ledger\""));
    assertEquals(full, decodedFull);
    assertEquals(configuration, decodedFull.campaignStartConfiguration().get());
  }

  @Test
  void tamperedFrozenConfigurationOrSnapshotHashFailsClosed() {
    SectorBourseJournalSnapshotV1 legacy =
        SectorBourseJournalCodec.decode(StateStoreTestFixtures.emptyJournalText());
    CampaignStartConfigurationV1 configuration = configuration();
    String encoded =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                legacy.openingBalance(),
                legacy.walletJournal(),
                new CompanyCatalogBindingJournalSnapshotV1(),
                new CompanyNewsArchiveSnapshotV1(),
                org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1.empty(),
                configuration));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            SectorBourseJournalCodec.decode(
                encoded.replace("\"ticks_per_day\":1", "\"ticks_per_day\":2")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SectorBourseJournalCodec.decode(
                encoded.replace(
                    "\"configuration_hash\":\"" + configuration.configurationHash(),
                    "\"configuration_hash\":\"" + repeat('0', 64))));
  }

  private static CampaignStartConfigurationV1 configuration() {
    TestNpcEquityBootstrapValuationPortV1 valuation = new TestNpcEquityBootstrapValuationPortV1();
    return new CampaignStartConfigurationV1(
        1,
        100L,
        10_000_000L,
        Price.ofRaw(1_000_000L),
        true,
        100,
        EconomyCompanyProjectionPolicyV1.defaultPolicy(),
        valuation.policy().policyVersion(),
        valuation.policy().minimumMarketCapCredits(),
        valuation.policy().maximumMarketCapCredits(),
        valuation.policy().policyHash());
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
