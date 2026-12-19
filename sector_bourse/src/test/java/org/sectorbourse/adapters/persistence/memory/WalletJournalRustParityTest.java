/*
 * 测试职责：校验 wallet journal 的跨语言共享 fixture 与哈希。
 * 边界：只读测试数据，不触发钱包业务或 runtime 写入。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/** 在不产生 runtime 副作用的前提下验证 wallet-journal 冻结兼容夹具。 */
class WalletJournalRustParityTest {
  private static final String ACCOUNT_ID = "player";

  @Test
  void walletJournalMatchesSharedRustFixture() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/journal/wallet-journal-v1.properties");
    WalletSagaJournalSnapshotV1 snapshot = fixtureSnapshot();

    assertEquals(fixture.getProperty("SnapshotDomainHash"), snapshot.snapshotHash());
    assertEquals(Integer.parseInt(fixture.getProperty("IntentCount")), snapshot.intents().size());
    assertEquals(fixture.getProperty("FirstIntentId"), snapshot.intents().get(0).walletIntentId());
    assertEquals(
        loadText("rust/fixtures/journal/wallet-journal-v1.json"),
        WalletIntentJournalCodec.encode(snapshot));
  }

  private static WalletSagaJournalSnapshotV1 fixtureSnapshot() {
    WalletIntent prepared = prepared("wallet-b", 20L, 1L);
    WalletIntent applied = prepared("wallet-c", 20L, 1L).withObservedDelta(Money.ofCredits(20L));
    WalletIntent depositCommitted =
        prepared("wallet-d", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED);
    WalletIntent completed =
        prepared("wallet-i", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.COMPLETED);
    WalletIntent partial =
        prepared("wallet-j", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.PARTIALLY_APPLIED);
    WalletIntent failed = prepared("wallet-e", 20L, 1L).withState(SagaState.FAILED_NO_SIDE_EFFECT);
    WalletIntent recoveryBeforeApply =
        prepared("wallet-f", 20L, 1L).withRecoveryRequired("wallet-snapshot-mismatch");
    WalletIntent recoveryAfterApply =
        prepared("wallet-g", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withRecoveryRequired("wallet-snapshot-mismatch");
    WalletIntent recoveryWithLedgerRejection =
        prepared("wallet-h", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withLedgerRejection(LedgerErrorCode.NON_MONOTONIC_TICK, "wallet-ledger-rejected");

    WalletIntent repaymentCommitted =
        prepared(
                WalletSagaCommand.repayLiabilities(
                    "wallet-a", ACCOUNT_ID, "repayment-wallet-a", Money.ofCredits(20L), 2L))
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.REPAYMENT_COMMITTED);
    WalletIntent withdrawalCommitted =
        prepared(WalletSagaCommand.withdraw("wallet-k", ACCOUNT_ID, Money.ofCredits(20L), 2L))
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.WITHDRAWAL_COMMITTED);
    WalletIntent withdrawalDebited =
        prepared(WalletSagaCommand.withdraw("wallet-l", ACCOUNT_ID, Money.ofCredits(20L), 2L))
            .withState(SagaState.WITHDRAWAL_DEBITED);

    return new WalletSagaJournalSnapshotV1(
        Arrays.asList(
            prepared,
            applied,
            depositCommitted,
            completed,
            partial,
            failed,
            recoveryBeforeApply,
            recoveryAfterApply,
            recoveryWithLedgerRejection,
            repaymentCommitted,
            withdrawalCommitted,
            withdrawalDebited,
            prepared(WalletSagaCommand.withdraw("wallet-m", ACCOUNT_ID, Money.ofCredits(20L), 2L))
                .withObservedDelta(Money.ofCredits(20L))
                .withState(SagaState.WITHDRAWAL_COMMITTED)
                .withState(SagaState.COMPLETED),
            prepared(WalletSagaCommand.withdraw("wallet-n", ACCOUNT_ID, Money.ofCredits(20L), 2L))
                .withObservedDelta(Money.ofCredits(20L))
                .withState(SagaState.WITHDRAWAL_COMMITTED)
                .withState(SagaState.PARTIALLY_APPLIED)));
  }

  private static WalletIntent prepared(String intentId, long amount, long tick) {
    WalletSagaCommand command =
        WalletSagaCommand.deposit(intentId, ACCOUNT_ID, Money.ofCredits(amount), tick);
    return prepared(command);
  }

  private static WalletIntent prepared(WalletSagaCommand command) {
    return WalletIntent.prepared(
        command,
        Money.ofCredits(20L),
        new WalletSnapshot(ACCOUNT_ID, Money.ofCredits(100L)),
        Money.zero());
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
}
