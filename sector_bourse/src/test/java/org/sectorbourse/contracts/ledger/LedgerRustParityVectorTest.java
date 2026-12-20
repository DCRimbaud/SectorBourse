/*
 * 测试职责：用共享 Rust fixture 验证账本快照的规范哈希与二进制边界编码。
 * 边界：只构造不可变合约值并读取测试 fixture，不访问游戏或正式存档。
 */
package org.sectorbourse.contracts.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.RuntimeLedgerSnapshotCodec;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;

class LedgerRustParityVectorTest {
  @Test
  void sharedOpeningBalanceFixtureMatchesSnapshotHashAndCodec() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/ledger/opening-balance-v1.properties");
    LedgerTransaction transaction = openingTransaction(fixture);
    RuntimeLedgerSnapshotV1 snapshot =
        new RuntimeLedgerSnapshotV1(
            Collections.singletonMap(
                fixture.getProperty("accountId"), Collections.singletonList(transaction)));

    assertEquals(fixture.getProperty("expectedSnapshotHash"), snapshot.stateHash());
    String canonicalJson = loadTextFixture("rust/fixtures/ledger/opening-balance-snapshot-v1.json");
    assertEquals(canonicalJson, RuntimeLedgerSnapshotCodec.encode(snapshot));
    assertEquals(snapshot, RuntimeLedgerSnapshotCodec.decode(canonicalJson));
  }

  @Test
  void sharedRichSnapshotFixtureMatchesCodecAndPreservesEscapes() throws IOException {
    String terminationHash = repeat('a');
    LedgerTransaction transaction =
        new LedgerTransaction(
            "tx-rich-1",
            "account-rich",
            "key-rich-1",
            7L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            "event-\"slash\\1",
            "sector_bourse.termination-batch/" + terminationHash + "/v1",
            terminationHash,
            1,
            Arrays.asList(
                new LedgerPosting(
                    AccountCode.EXTERNAL_FLEET,
                    Money.zero(),
                    Money.ofMinorUnits(12_345L),
                    null,
                    0L,
                    terminationHash,
                    1,
                    null),
                new LedgerPosting(
                    AccountCode.CASH_FREE,
                    Money.ofMinorUnits(12_345L),
                    Money.zero(),
                    "equity:test",
                    5L,
                    terminationHash,
                    1,
                    "memo-\"slash\\1")));
    RuntimeLedgerSnapshotV1 snapshot =
        new RuntimeLedgerSnapshotV1(
            Collections.singletonMap("account-rich", Collections.singletonList(transaction)));
    String canonicalJson = loadTextFixture("rust/fixtures/ledger/rich-snapshot-v1.json");

    assertEquals(canonicalJson, RuntimeLedgerSnapshotCodec.encode(snapshot));
    RuntimeLedgerSnapshotV1 decoded = RuntimeLedgerSnapshotCodec.decode(canonicalJson);
    assertEquals(snapshot, decoded);
    assertEquals(
        "event-\"slash\\1",
        decoded.transactionsByAccount().get("account-rich").get(0).sourceEventId().get());
    assertEquals(
        "memo-\"slash\\1",
        decoded
            .transactionsByAccount()
            .get("account-rich")
            .get(0)
            .postings()
            .get(1)
            .memoKey()
            .get());
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static LedgerTransaction openingTransaction(Properties fixture) {
    long debitMinor = Long.parseLong(fixture.getProperty("cashDebitMinor"));
    long creditMinor = Long.parseLong(fixture.getProperty("externalCreditMinor"));
    return new LedgerTransaction(
        fixture.getProperty("transactionId"),
        fixture.getProperty("accountId"),
        fixture.getProperty("idempotencyKey"),
        Long.parseLong(fixture.getProperty("tick")),
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        null,
        Arrays.asList(
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofMinorUnits(creditMinor)),
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofMinorUnits(debitMinor))));
  }

  private static String loadTextFixture(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8)
        .replaceFirst("(?:\\r?\\n)+\\z", "");
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
