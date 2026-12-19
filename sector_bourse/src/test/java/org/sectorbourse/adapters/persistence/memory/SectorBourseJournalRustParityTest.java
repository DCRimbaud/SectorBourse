/*
 * 测试职责：校验组合 generation journal 的跨语言规范 fixture。
 * 边界：只读文本，不写 generation，也不改变 wallet/opening journal 状态。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;

/** 组合 generation-journal 载荷的冻结夹具检查。 */
class SectorBourseJournalRustParityTest {
  @Test
  void populatedJournalMatchesSharedRustHashesAndCanonicalJson() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/journal/sector-bourse-journal-v1.properties");
    String source = loadText("rust/fixtures/journal/sector-bourse-journal-v1.json");
    SectorBourseJournalSnapshotV1 snapshot = SectorBourseJournalCodec.decode(source);

    assertEquals(fixture.getProperty("CombinedSnapshotHash"), snapshot.snapshotHash());
    assertEquals(
        fixture.getProperty("OpeningSnapshotHash"), snapshot.openingBalance().snapshotHash());
    assertEquals(
        fixture.getProperty("WalletSnapshotHash"), snapshot.walletJournal().snapshotHash());
    assertEquals(
        Integer.parseInt(fixture.getProperty("WalletIntentCount")),
        snapshot.walletJournal().intents().size());
    assertEquals(source, SectorBourseJournalCodec.encode(snapshot));
  }

  @Test
  void emptyWalletJournalOmitsWalletFieldAndMatchesSharedHash() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/journal/sector-bourse-journal-v1.properties");
    String source = loadText("rust/fixtures/journal/sector-bourse-journal-empty-wallet-v1.json");
    SectorBourseJournalSnapshotV1 snapshot = SectorBourseJournalCodec.decode(source);

    assertEquals(fixture.getProperty("EmptyCombinedSnapshotHash"), snapshot.snapshotHash());
    assertFalse(source.contains("\"wallet_journal\""));
    assertEquals(0, snapshot.walletJournal().intents().size());
    assertEquals(source, SectorBourseJournalCodec.encode(snapshot));
  }

  @Test
  void catalogBindingJournalV2MatchesSharedRustHashesAndCanonicalJson() throws IOException {
    Properties fixture =
        loadFixture("rust/fixtures/journal/sector-bourse-journal-v2-bindings.properties");
    String source = loadText("rust/fixtures/journal/sector-bourse-journal-v2-bindings.json");
    SectorBourseJournalSnapshotV1 snapshot = SectorBourseJournalCodec.decode(source);

    assertEquals(fixture.getProperty("CombinedSnapshotHash"), snapshot.snapshotHash());
    assertEquals(
        fixture.getProperty("OpeningSnapshotHash"), snapshot.openingBalance().snapshotHash());
    assertEquals(
        Integer.parseInt(fixture.getProperty("BindingCount")),
        snapshot.companyCatalogBindings().bindings().size());
    assertEquals(
        "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        snapshot.companyCatalogBindings().bindings().get(0).portableCompanyId());
    assertEquals(source, SectorBourseJournalCodec.encode(snapshot));
  }

  @Test
  void rejectsNestedAndOuterFixtureTampering() throws IOException {
    String source = loadText("rust/fixtures/journal/sector-bourse-journal-v1.json");
    String nested =
        source.replace(
            "\"expected_deposit_minor_units\":200000", "\"expected_deposit_minor_units\":200001");
    assertThrows(IllegalArgumentException.class, () -> SectorBourseJournalCodec.decode(nested));

    String outer =
        source.replaceFirst(
            "\"snapshot_hash\":\"[0-9a-f]{64}\"", "\"snapshot_hash\":\"" + repeat("0", 64) + "\"");
    assertThrows(IllegalArgumentException.class, () -> SectorBourseJournalCodec.decode(outer));
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static String loadText(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8)
        .replaceFirst("\\s+$", "");
  }

  private static String repeat(String value, int count) {
    StringBuilder result = new StringBuilder(value.length() * count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
