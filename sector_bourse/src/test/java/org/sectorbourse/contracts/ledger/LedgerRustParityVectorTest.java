// 用共享 Rust fixture 验证账本投影、快照编解码与暂存提交协议的跨语言一致性。
// 保护不变量：期初余额借贷方向与金额、账本哈希、快照哈希及规范化 JSON 编码与 Rust 完全一致。
// 保护不变量：暂存协议满足 prepare-commit-幂等重放语义，原子批次要么全部提交要么全部不提交。
// 保护不变量：快照编解码保留引号与反斜杠转义，恢复快照后状态可复现。
// 失败诊断方向：不匹配说明 Java 或 Rust 侧的哈希、编码或暂存状态机发生漂移。

package org.sectorbourse.contracts.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.RuntimeLedgerSnapshotCodec;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.modules.accounting.AccountBalance;
import org.sectorbourse.modules.accounting.AccountProjection;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

class LedgerRustParityVectorTest {
  @Test
  void sharedOpeningBalanceFixtureMatchesJavaLedgerProjection() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/ledger/opening-balance-v1.properties");
    LedgerTransaction transaction = openingTransaction(fixture);

    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(transaction);
    AccountProjection projection = ledger.accountProjection(fixture.getProperty("accountId"));
    AccountBalance cash = projection.balanceOf(AccountCode.CASH_FREE);
    AccountBalance external = projection.balanceOf(AccountCode.EXTERNAL_FLEET);

    assertEquals(
        Long.parseLong(fixture.getProperty("expectedCashFreeDebitMinor")),
        cash.debit().minorUnits());
    assertEquals(
        Long.parseLong(fixture.getProperty("expectedCashFreeCreditMinor")),
        cash.credit().minorUnits());
    assertEquals(
        Long.parseLong(fixture.getProperty("expectedExternalDebitMinor")),
        external.debit().minorUnits());
    assertEquals(
        Long.parseLong(fixture.getProperty("expectedExternalCreditMinor")),
        external.credit().minorUnits());
    assertEquals(
        fixture.getProperty("expectedLedgerHash"),
        ledger.ledgerHash(fixture.getProperty("accountId")));
    RuntimeLedgerSnapshotV1 snapshot = ledger.captureSnapshot();
    assertEquals(fixture.getProperty("expectedSnapshotHash"), snapshot.stateHash());
    String canonicalJson = loadTextFixture("rust/fixtures/ledger/opening-balance-snapshot-v1.json");
    assertEquals(canonicalJson, RuntimeLedgerSnapshotCodec.encode(snapshot));
    assertEquals(snapshot, RuntimeLedgerSnapshotCodec.decode(canonicalJson));
    assertEquals(
        snapshot,
        InMemoryLedgerService.restoreSnapshot(
                new ReentrantMutationBarrierV1(), snapshot, TestLedgerSnapshotDigestPortV1.INSTANCE)
            .captureSnapshot());
  }

  @Test
  void sharedStagingFixtureMatchesRustPrepareCommitAndReplayContract() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/ledger/opening-balance-v1.properties");
    LedgerTransaction transaction = openingTransaction(fixture);
    GenerationId generation = new GenerationId(fixture.getProperty("generation"));
    LedgerPartitionVersion expectedVersion =
        LedgerPartitionVersion.of(Long.parseLong(fixture.getProperty("expectedStagedVersion")));
    MutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging = new InMemoryLedgerStaging(ledger, generation, barrier);

    LedgerStagingResult prepared =
        staging.prepare(transaction, generation, LedgerPartitionVersion.ZERO);
    assertEquals(LedgerStagingStatus.PREPARED, prepared.status());
    assertEquals(expectedVersion, prepared.version().get());
    assertEquals(LedgerPartitionVersion.ZERO, staging.currentVersion(transaction.accountId()));
    assertFalse(
        staging
            .findCommittedTransaction(transaction.accountId(), transaction.transactionId())
            .isPresent());

    LedgerStagingResult committed = staging.commit(prepared.token().get());
    assertEquals(LedgerStagingStatus.COMMITTED, committed.status());
    assertEquals(expectedVersion, committed.version().get());
    assertEquals(expectedVersion, staging.currentVersion(transaction.accountId()));
    assertEquals(
        transaction,
        staging
            .findCommittedTransaction(transaction.accountId(), transaction.transactionId())
            .get());

    LedgerStagingResult replay = staging.prepare(transaction, generation, expectedVersion);
    assertEquals(LedgerStagingStatus.REPLAYED, replay.status());
    assertFalse(replay.token().isPresent());
    assertEquals(LedgerCommitStatus.IDEMPOTENT_REPLAY, replay.commitResult().get().status());
  }

  @Test
  void sharedAtomicBatchFixtureMatchesRustCommitContract() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/ledger/staging-atomic-batch-v1.properties");
    GenerationId generation = new GenerationId(fixture.getProperty("generation"));
    LedgerTransaction first =
        openingTransaction(
            fixture,
            "firstAccountId",
            "firstTransactionId",
            "firstIdempotencyKey",
            "firstTick",
            "firstAmountMinor");
    LedgerTransaction second =
        openingTransaction(
            fixture,
            "secondAccountId",
            "secondTransactionId",
            "secondIdempotencyKey",
            "secondTick",
            "secondAmountMinor");
    ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging = new InMemoryLedgerStaging(ledger, generation, barrier);

    LedgerAtomicCommitResultV1 result =
        staging.executeAtomically(
            Arrays.asList(
                new LedgerAtomicTransactionRequestV1(
                    first, generation, LedgerPartitionVersion.ZERO),
                new LedgerAtomicTransactionRequestV1(
                    second, generation, LedgerPartitionVersion.ZERO)),
            new NoOpPublication());

    assertEquals(LedgerAtomicCommitStatusV1.COMMITTED, result.status());
    assertEquals(LedgerPartitionVersion.of(1L), staging.currentVersion(first.accountId()));
    assertEquals(LedgerPartitionVersion.of(1L), staging.currentVersion(second.accountId()));
    assertEquals(
        first, staging.findCommittedTransaction(first.accountId(), first.transactionId()).get());
    assertEquals(
        second, staging.findCommittedTransaction(second.accountId(), second.transactionId()).get());
  }

  @Test
  void sharedRichSnapshotFixtureMatchesJavaCodecAndPreservesEscapes() throws IOException {
    String terminationHash = repeat('a', 64);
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
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(transaction);
    RuntimeLedgerSnapshotV1 snapshot = ledger.captureSnapshot();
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

  private static LedgerTransaction openingTransaction(
      Properties fixture,
      String accountKey,
      String transactionKey,
      String idempotencyKey,
      String tickKey,
      String amountKey) {
    long amount = Long.parseLong(fixture.getProperty(amountKey));
    return new LedgerTransaction(
        fixture.getProperty(transactionKey),
        fixture.getProperty(accountKey),
        fixture.getProperty(idempotencyKey),
        Long.parseLong(fixture.getProperty(tickKey)),
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        null,
        Arrays.asList(
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofMinorUnits(amount)),
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofMinorUnits(amount))));
  }

  private static String loadTextFixture(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8)
        .replaceFirst("(?:\\r?\\n)+\\z", "");
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }

  /** 仅账本共享原子夹具的发布存根。 */
  private static final class NoOpPublication implements LedgerAtomicPublicationV1 {
    @Override
    public void publish() {
      return;
    }

    @Override
    public void rollback() {
      return;
    }
  }
}
