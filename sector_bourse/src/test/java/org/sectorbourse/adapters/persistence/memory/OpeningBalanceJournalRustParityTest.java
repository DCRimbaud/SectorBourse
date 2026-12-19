/*
 * 测试职责：比对 Java 与 Rust 期初余额 journal fixture。
 * 边界：只读 canonical fixture，不触碰活动钱包、ledger 或真实存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimRequestV1;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentV1;

class OpeningBalanceJournalRustParityTest {
  @Test
  void journalMatchesSharedRustFixture() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/journal/opening-balance-journal-v1.properties");
    OpeningBalanceClaimRequestV1 positive = request("account-a", 100L);
    OpeningBalanceIntentV1 applied =
        OpeningBalanceIntentV1.prepared(positive).applied(OpeningBalanceClaimV1.posted(positive));
    OpeningBalanceClaimRequestV1 zero = request("account-b", 0L);
    OpeningBalanceIntentV1 abandoned = OpeningBalanceIntentV1.prepared(zero).abandoned();
    OpeningBalanceIntentJournalSnapshotV1 snapshot =
        new OpeningBalanceIntentJournalSnapshotV1("basis-a", Arrays.asList(abandoned, applied));

    assertEquals(fixture.getProperty("SnapshotHash"), snapshot.snapshotHash());
    assertEquals(fixture.getProperty("AppliedClaimKey"), positive.claimKey());
    assertEquals(fixture.getProperty("AppliedPayloadHash"), positive.payloadHash());
    assertEquals(fixture.getProperty("AppliedFrozenEvidenceHash"), applied.frozenEvidenceHash());
    assertEquals(fixture.getProperty("AppliedIntentHash"), applied.intentHash());
    assertEquals(
        fixture.getProperty("AppliedClaimHash"),
        applied.claim().orElseThrow(IllegalStateException::new).claimHash());
    assertEquals(fixture.getProperty("ZeroIntentHash"), abandoned.intentHash());
    assertEquals(
        loadText("rust/fixtures/journal/opening-balance-journal-v1.json"),
        OpeningBalanceIntentJournalCodec.encode(snapshot));
  }

  private static OpeningBalanceClaimRequestV1 request(String accountId, long amount) {
    return new OpeningBalanceClaimRequestV1(
        "lineage-a",
        "basis-a",
        accountId,
        Money.ofCredits(amount),
        "fleet-wallet",
        "v1",
        repeat("a", 64),
        "opening-policy-v1",
        10L);
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (java.io.InputStream input = Files.newInputStream(Paths.get(path))) {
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
