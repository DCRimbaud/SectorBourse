/*
 * 职责：仅从 Stage 1 generation part 文本重建已完成存款的钱包、日志和账本测试状态。
 * 边界：不是生产存档协议；缺失、越界、跨账户或非 COMPLETED 证据 fail closed，不覆盖恢复中状态。
 */
package org.sectorbourse.integration;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaMode;
import org.sectorbourse.contracts.wallet.WalletSnapshot;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.LedgerSnapshot;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletPort;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletSagaJournal;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/**
 * 仅用于 Stage 1 集成夹具的已完成存款冷启动解码器。
 *
 * <p>只以加载后的 generation part 文本为输入，通过公共契约重建持久钱包意图、确定性的钱包余额和账本源； 对缺失、越界或不属于已完成存款范围的证据 fail
 * closed。这里不是生产存档协议，也不覆盖还款、部分完成、 失败或恢复中状态。
 */
final class Stage1ColdStartCodec {
  /** 阻止实例化无状态测试解码器。 */
  private Stage1ColdStartCodec() {}

  /**
   * 仅从加载后的 part 文本重建全新的 Stage 1 钱包、日志和账本实例。
   *
   * @param parts 已加载的 generation part 文本
   * @return 完全由 {@code parts} 推导出的冷启动状态
   * @throws NullPointerException {@code parts} 为 {@code null}
   * @throws IllegalArgumentException 必需证据缺失、互相矛盾或超出已完成存款夹具范围
   */
  static LoadedState decode(Map<GenerationDomain, String> parts) {
    Objects.requireNonNull(parts, "parts");
    Map<String, String> accounts =
        Stage1PersistenceSnapshot.decodeRequired(parts, GenerationDomain.ACCOUNTS);
    Map<String, String> history =
        Stage1PersistenceSnapshot.decodeRequired(parts, GenerationDomain.HISTORY);

    String accountId = required(history, "intentAccountId");
    requireEqual(accounts, "accountId", accountId, "ledger-intent-account-mismatch");
    requireEqual(
        history, "mode", WalletSagaMode.DEPOSIT.name(), "unsupported-cold-start-wallet-mode");
    requireEqual(
        history, "walletState", SagaState.COMPLETED.name(), "unsupported-cold-start-wallet-state");
    requireEqual(history, "repaymentIntentId", "none", "unexpected-repayment-intent-id");

    Money requestedWalletDebit =
        Money.ofMinorUnits(requiredLong(history, "requestedWalletDebitMinorUnits"));
    Money expectedDeposit = Money.ofMinorUnits(requiredLong(history, "expectedDepositMinorUnits"));
    Money preWalletBalance =
        Money.ofMinorUnits(requiredLong(history, "preWalletBalanceMinorUnits"));
    Money postWalletBalance =
        Money.ofMinorUnits(requiredLong(history, "postWalletBalanceMinorUnits"));
    Money unfundedMandatoryObligation =
        Money.ofMinorUnits(requiredLong(history, "unfundedMandatoryObligationMinorUnits"));
    long ledgerTick = requiredLong(history, "ledgerTick");

    WalletSagaCommand command =
        WalletSagaCommand.deposit(
            required(history, "walletIntentId"), accountId, requestedWalletDebit, ledgerTick);
    WalletIntent intent =
        WalletIntent.prepared(
                command,
                expectedDeposit,
                new WalletSnapshot(accountId, preWalletBalance),
                unfundedMandatoryObligation)
            .withObservedDelta(expectedDeposit)
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.COMPLETED);

    requireReconstructedIntent(history, intent);
    if (!intent.postWalletSnapshot().balance().equals(postWalletBalance)) {
      throw new IllegalArgumentException("wallet-post-balance-mismatch");
    }

    InMemoryWalletSagaJournal reconstructedJournal = new InMemoryWalletSagaJournal();
    reconstructedJournal.save(intent);
    InMemoryWalletPort reconstructedWallet =
        new InMemoryWalletPort(Collections.singletonMap(accountId, postWalletBalance));
    InMemoryLedgerService reconstructedLedger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerCommitResult replay = reconstructedLedger.commit(depositTransaction(intent));
    if (!replay.accepted()) {
      throw new IllegalArgumentException("ledger-cold-start-replay-rejected");
    }

    LedgerSnapshot ledgerSnapshot = reconstructedLedger.snapshot(accountId);
    requireEqual(
        accounts, "ledgerHash", ledgerSnapshot.ledgerHash(), "ledger-cold-start-hash-mismatch");
    requireEqual(
        accounts,
        "transactionCount",
        Integer.toString(ledgerSnapshot.transactionCount()),
        "ledger-cold-start-count-mismatch");
    requireEqual(
        accounts,
        "latestTick",
        ledgerSnapshot.lastTick().isPresent()
            ? Long.toString(ledgerSnapshot.lastTick().getAsLong())
            : "none",
        "ledger-cold-start-tick-mismatch");
    return new LoadedState(reconstructedWallet, reconstructedJournal, reconstructedLedger, intent);
  }

  /** 从解码后的意图重建确定性的 Stage 1 存款交易。 */
  private static LedgerTransaction depositTransaction(WalletIntent intent) {
    return new LedgerTransaction(
        intent.depositTransactionId(),
        intent.accountId(),
        "wallet-deposit/" + intent.walletIntentId(),
        intent.ledgerTick(),
        LedgerTransactionKind.DEPOSIT,
        LedgerStatus.COMMITTED,
        intent.actionId(),
        null,
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, intent.expectedDeposit()),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, intent.expectedDeposit())));
  }

  /** 校验测试快照保留的每个确定性意图身份和观察金额。 */
  private static void requireReconstructedIntent(
      Map<String, String> journal, WalletIntent reconstructed) {
    requireEqual(
        journal,
        "walletIntentId",
        reconstructed.walletIntentId(),
        "wallet-intent-id-cold-start-mismatch");
    requireEqual(
        journal, "actionId", reconstructed.actionId(), "wallet-action-id-cold-start-mismatch");
    requireEqual(
        journal,
        "depositTransactionId",
        reconstructed.depositTransactionId(),
        "wallet-deposit-id-cold-start-mismatch");
    requireEqual(
        journal,
        "debtTransactionId",
        reconstructed.repaymentTransactionId(),
        "wallet-debt-id-cold-start-mismatch");
    requireEqual(
        journal,
        "loanTransactionId",
        reconstructed.loanRepaymentTransactionId(),
        "wallet-loan-id-cold-start-mismatch");
    requireEqual(
        journal,
        "compensationId",
        reconstructed.compensationId(),
        "wallet-compensation-id-cold-start-mismatch");
    if (!reconstructed.observedDelta().isPresent()
        || !reconstructed
            .observedDelta()
            .get()
            .equals(Money.ofMinorUnits(requiredLong(journal, "observedDepositMinorUnits")))) {
      throw new IllegalArgumentException("wallet-observed-deposit-cold-start-mismatch");
    }
  }

  /** 读取必需字符串字段；缺失时以稳定错误码失败。 */
  private static String required(Map<String, String> fields, String key) {
    String value = fields.get(key);
    if (value == null) {
      throw new IllegalArgumentException("missing-stage1-cold-start-field-" + key);
    }
    return value;
  }

  /** 解析一个必需十进制 long 字段；格式错误时以稳定错误码失败。 */
  private static long requiredLong(Map<String, String> fields, String key) {
    try {
      return Long.parseLong(required(fields, key));
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("invalid-stage1-cold-start-long-" + key, exception);
    }
  }

  /** 要求一个已解码字段等于期望值，否则抛出指定错误码。 */
  private static void requireEqual(
      Map<String, String> fields, String key, String expected, String errorCode) {
    if (!expected.equals(required(fields, key))) {
      throw new IllegalArgumentException(errorCode);
    }
  }

  /** 仅由持久化测试文本重建的一组全新冷启动对象。 */
  static final class LoadedState {
    /** 重建的外部钱包。 */
    private final InMemoryWalletPort wallet;

    /** 重建的持久钱包日志。 */
    private final InMemoryWalletSagaJournal journal;

    /** 重建的主账本。 */
    private final InMemoryLedgerService ledger;

    /** 重建的已完成钱包意图。 */
    private final WalletIntent intent;

    /** 为重建出的可变服务创建一个不可变持有者。 */
    private LoadedState(
        InMemoryWalletPort wallet,
        InMemoryWalletSagaJournal journal,
        InMemoryLedgerService ledger,
        WalletIntent intent) {
      this.wallet = wallet;
      this.journal = journal;
      this.ledger = ledger;
      this.intent = intent;
    }

    /** 返回重建的钱包夹具。 */
    InMemoryWalletPort wallet() {
      return wallet;
    }

    /** 返回重建的钱包日志夹具。 */
    InMemoryWalletSagaJournal journal() {
      return journal;
    }

    /** 返回重建的账本夹具。 */
    InMemoryLedgerService ledger() {
      return ledger;
    }

    /** 返回重建的已完成意图。 */
    WalletIntent intent() {
      return intent;
    }
  }
}
