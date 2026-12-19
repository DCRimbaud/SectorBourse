/*
 * 职责：编排存款、取款和还款钱包 saga，协调持久 intent、外部钱包动作、账本提交与补偿。
 * 事务：PREPARED 意图先持久化，外部动作按 action identity 幂等，账本提交和补偿按 saga 状态推进。
 * 失败恢复：未知钱包结果标记 recovery，不得自动重试或把确定性拒绝伪装成成功。
 */

package org.sectorbourse.modules.accounting.wallet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.MandatoryObligationsPort;
import org.sectorbourse.contracts.wallet.RecoveryDecision;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletLedgerPort;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletPort;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournal;
import org.sectorbourse.contracts.wallet.WalletSagaMode;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSagaResult;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/**
 * 单写入器离线编排，用于可恢复的钱包转移和还款传奇。
 *
 * <p>该服务在接触钱包之前冻结 PREPARED 证据，保留所观察到的确切信息 delta，然后提交独立的 {@code DEPOSIT}、{@code WITHDRAWAL}、{@code
 * DEBT_REPAYMENT} 和 {@code LOAN_REPAYMENT} 事务。 PREPARED 后的每次重试都会重用 原始钱包操作和账本身份，因此重新加载不能两次移动资金。来电者必须
 * 序列化同一日志的命令；没有引入线程池或静态协调 在这里。
 */
public final class WalletSagaService {
  /** 狭窄的外部钱包端口。 */
  private final WalletPort walletPort;

  /** 持久的追加替换意图日志。 */
  private final WalletSagaJournal journal;

  /** 单一主账本适配器。 */
  private final WalletLedgerPort ledgerPort;

  /** 用于自愿还款优先级检查的只读强制义务来源。 */
  private final MandatoryObligationsPort obligationsPort;

  /** 该服务实例拥有的帐户。 */
  private final String supportedAccountId;

  /**
   * 从显式端口创建钱包传奇服务。
   *
   * @param walletPort 外部钱包观察及幂等移动端口
   * @param journal 耐用的钱包式日记本
   * @param ledgerPort 主账本适配器
   * @param obligationsPort 只读强制义务源 此服务可能处理的 @param supportedAccountId 帐户
   * @throws NullPointerException 如果任何端口是 {@code null}
   * @throws IllegalArgumentException 如果账户身份为空
   */
  public WalletSagaService(
      WalletPort walletPort,
      WalletSagaJournal journal,
      WalletLedgerPort ledgerPort,
      MandatoryObligationsPort obligationsPort,
      String supportedAccountId) {
    this.walletPort = Objects.requireNonNull(walletPort, "walletPort");
    this.journal = Objects.requireNonNull(journal, "journal");
    this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
    this.obligationsPort = Objects.requireNonNull(obligationsPort, "obligationsPort");
    this.supportedAccountId = Objects.requireNonNull(supportedAccountId, "supportedAccountId");
    if (supportedAccountId.isEmpty()) {
      throw new IllegalArgumentException("supportedAccountId must not be empty");
    }
  }

  /**
   * 执行新的钱包传奇或在注入失败后恢复相同的逻辑命令。
   *
   * <p>在钱包调用之前观察到缺失意图并 PREPARED。现有意图 恢复相同的业务身份，无需重新冻结预检证据。重用身份 对于不同的账户、金额、方式或还款身份会被拒绝。
   *
   * @param command 显式存款或还款命令
   * @return 不可变的结果和最新的意图证据
   * @throws NullPointerException 如果 {@code command} 是 {@code null}
   */
  public synchronized WalletSagaResult execute(WalletSagaCommand command) {
    Objects.requireNonNull(command, "command");
    if (!supportedAccountId.equals(command.accountId())) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.ACCOUNT_MISMATCH, "wallet-account-mismatch");
    }
    final Optional<WalletIntent> existing;
    try {
      existing = journal.find(command.walletIntentId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.JOURNAL_FAILURE, "wallet-journal-load-failed");
    }
    if (existing.isPresent()) {
      WalletIntent intent = existing.get();
      if (!command.matches(intent)) {
        return WalletSagaResult.withIntent(WalletSagaOutcome.INTENT_CONFLICT, intent);
      }
      return advance(intent);
    }
    return prepareAndExecute(command);
  }

  /**
   * 根据其状态对持久意图进行分类，并在必要时冻结钱包快照。
   *
   * <p>此方法从不应用钱包移动。它返回 {@link RecoveryDecision#NOT_APPLIED} 对于未更改的钱包，{@link
   * RecoveryDecision#FINALIZE_WITHOUT_WALLET_CALL} 表示确切的 预期后期价值，{@link
   * RecoveryDecision#PENDING_LEDGER_CONTINUATION} 表示耐用 中间状态，以及 {@link
   * RecoveryDecision#RECOVERY_BLOCKED} 用于不安全观察或 恢复锁。
   *
   * @param walletIntentId 稳定钱包传奇身份
   * @return 确定性恢复分类，包括 {@link RecoveryDecision#PENDING_WALLET_CONTINUATION} 当提款借记是持久的但 外部钱包尚未入账
   * @throws WalletSagaPortException 如果日记或钱包无法可靠读取
   * @throws NullPointerException 如果 {@code walletIntentId} 是 {@code null}
   */
  public synchronized RecoveryDecision recoveryDecision(String walletIntentId)
      throws WalletSagaPortException {
    Objects.requireNonNull(walletIntentId, "walletIntentId");
    Optional<WalletIntent> stored = journal.find(walletIntentId);
    if (!stored.isPresent()) {
      return RecoveryDecision.RECOVERY_BLOCKED;
    }
    WalletIntent intent = stored.get();
    if (!supportedAccountId.equals(intent.accountId())) {
      throw new WalletSagaPortException("Stored wallet intent belongs to a different account");
    }
    if (intent.state() == SagaState.RECOVERY_REQUIRED) {
      return RecoveryDecision.RECOVERY_BLOCKED;
    }
    if (intent.state() == SagaState.WITHDRAWAL_DEBITED) {
      if (!ledgerPort.hasCommittedTransaction(intent.accountId(), intent.depositTransactionId())) {
        return RecoveryDecision.RECOVERY_BLOCKED;
      }
      WalletSnapshot current = walletPort.observe(intent.accountId());
      if (current.equals(intent.preWalletSnapshot())) {
        return RecoveryDecision.PENDING_WALLET_CONTINUATION;
      }
      if (current.equals(intent.postWalletSnapshot())) {
        return RecoveryDecision.FINALIZE_WITHOUT_WALLET_CALL;
      }
      return RecoveryDecision.RECOVERY_BLOCKED;
    }
    if (intent.state() == SagaState.WALLET_APPLIED
        || intent.state() == SagaState.DEPOSIT_COMMITTED
        || intent.state() == SagaState.WITHDRAWAL_COMMITTED
        || intent.state() == SagaState.REPAYMENT_COMMITTED) {
      return RecoveryDecision.PENDING_LEDGER_CONTINUATION;
    }
    if (intent.state() != SagaState.PREPARED) {
      return RecoveryDecision.ALREADY_FINALIZED;
    }
    boolean withdrawalLedgerApplied =
        intent.mode() == WalletSagaMode.WITHDRAW
            && ledgerPort.hasCommittedTransaction(
                intent.accountId(), intent.depositTransactionId());
    WalletSnapshot current = walletPort.observe(intent.accountId());
    if (current.equals(intent.preWalletSnapshot())) {
      return withdrawalLedgerApplied
          ? RecoveryDecision.PENDING_WALLET_CONTINUATION
          : RecoveryDecision.NOT_APPLIED;
    }
    if (current.equals(intent.postWalletSnapshot())) {
      return intent.mode() != WalletSagaMode.WITHDRAW || withdrawalLedgerApplied
          ? RecoveryDecision.FINALIZE_WITHOUT_WALLET_CALL
          : RecoveryDecision.RECOVERY_BLOCKED;
    }
    return RecoveryDecision.RECOVERY_BLOCKED;
  }

  /**
   * 使用新的只读恢复分类返回每个帐户阻止钱包意图。
   *
   * <p>该方法从不调用钱包或账本突变路径。一个人的观察失败 意图被投影为恢复阻止状态，而不是中止整个列表。
   *
   * @return 持久钱包意图顺序中的不可变恢复状态
   * @throws WalletSagaPortException 如果日志本身无法枚举
   */
  public synchronized List<WalletRecoveryStatusV1> recoveryStatuses()
      throws WalletSagaPortException {
    return readRecoveryStatuses();
  }

  /**
   * 读取 UI 的一份失败关闭的钱包恢复快照和诊断。
   *
   * @return 可读状态或显式不可用结果
   */
  public synchronized WalletRecoverySnapshotV1 recoverySnapshot() {
    try {
      return WalletRecoverySnapshotV1.available(readRecoveryStatuses());
    } catch (WalletSagaPortException exception) {
      return WalletRecoverySnapshotV1.unavailable("wallet-journal-unavailable");
    }
  }

  private List<WalletRecoveryStatusV1> readRecoveryStatuses() throws WalletSagaPortException {
    List<WalletRecoveryStatusV1> result = new ArrayList<WalletRecoveryStatusV1>();
    List<WalletIntent> blocking = new ArrayList<WalletIntent>();
    for (WalletIntent intent : journal.findAll()) {
      if (intent != null && intent.state().blocksAccount()) {
        blocking.add(intent);
      }
    }
    if (blocking.size() > 1) {
      for (WalletIntent intent : blocking) {
        result.add(
            WalletRecoveryStatusV1.observationFailed(intent, "wallet-multiple-pending-sagas"));
      }
      return Collections.unmodifiableList(result);
    }
    for (WalletIntent intent : blocking) {
      try {
        result.add(WalletRecoveryStatusV1.from(intent, recoveryDecision(intent.walletIntentId())));
      } catch (WalletSagaPortException exception) {
        result.add(
            WalletRecoveryStatusV1.observationFailed(intent, "wallet-recovery-observation-failed"));
      }
    }
    return Collections.unmodifiableList(result);
  }

  /**
   * 使用其原始幂等性身份恢复一个持久钱包意图。
   *
   * <p>返回受恢复阻止的意图，而不调用外部或账本突变。
   *
   * @param walletIntentId 稳定钱包有意恢复
   * @return 继续、重播或恢复阻止的结果
   * @throws NullPointerException 如果 {@code walletIntentId} 是 {@code null}
   */
  public synchronized WalletSagaResult recover(String walletIntentId) {
    Objects.requireNonNull(walletIntentId, "walletIntentId");
    final Optional<WalletIntent> stored;
    try {
      stored = journal.find(walletIntentId);
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.JOURNAL_FAILURE, "wallet-journal-load-failed");
    }
    if (!stored.isPresent()) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.INTENT_CONFLICT, "wallet-intent-not-found");
    }
    WalletIntent intent = stored.get();
    if (!supportedAccountId.equals(intent.accountId())) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.ACCOUNT_MISMATCH, "wallet-account-mismatch");
    }
    final int blockingCount;
    try {
      blockingCount = countBlockingIntents(intent.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.JOURNAL_FAILURE, "wallet-journal-account-lock-failed");
    }
    if (blockingCount > 1) {
      return WalletSagaResult.recovery(
          WalletSagaOutcome.RECOVERY_REQUIRED,
          intent,
          RecoveryDecision.RECOVERY_BLOCKED,
          "wallet-multiple-pending-sagas");
    }
    final RecoveryDecision decision;
    try {
      decision = recoveryDecision(walletIntentId);
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.recovery(
          WalletSagaOutcome.RECOVERY_REQUIRED,
          intent,
          RecoveryDecision.RECOVERY_BLOCKED,
          "wallet-recovery-observation-failed");
    }
    if (decision == RecoveryDecision.RECOVERY_BLOCKED
        || decision == RecoveryDecision.ALREADY_FINALIZED) {
      return WalletSagaResult.recovery(
          WalletSagaOutcome.RECOVERY_REQUIRED,
          intent,
          decision,
          intent.recoveryDiagnosticCode().orElse("wallet-recovery-not-automatic"));
    }
    return execute(commandFor(intent));
  }

  private int countBlockingIntents(String accountId) throws WalletSagaPortException {
    int count = 0;
    for (WalletIntent intent : journal.findAll()) {
      if (intent != null
          && accountId.equals(intent.accountId())
          && intent.state().blocksAccount()) {
        count++;
      }
    }
    return count;
  }

  private static WalletSagaCommand commandFor(WalletIntent intent) {
    switch (intent.mode()) {
      case DEPOSIT:
        return WalletSagaCommand.deposit(
            intent.walletIntentId(),
            intent.accountId(),
            intent.requestedWalletDebit(),
            intent.ledgerTick());
      case WITHDRAW:
        return WalletSagaCommand.withdraw(
            intent.walletIntentId(),
            intent.accountId(),
            intent.requestedWalletDebit(),
            intent.ledgerTick());
      case REPAY_LIABILITIES:
        return WalletSagaCommand.repayLiabilities(
            intent.walletIntentId(),
            intent.accountId(),
            intent
                .repaymentIntentId()
                .orElseThrow(
                    () ->
                        new IllegalArgumentException(
                            "repayment intent requires durable repayment identity")),
            intent.requestedWalletDebit(),
            intent.ledgerTick());
      default:
        throw new AssertionError("unreachable wallet saga mode");
    }
  }

  private WalletSagaResult prepareAndExecute(WalletSagaCommand command) {
    // 日志扫描是帐户级别的写锁，必须先于可以创建的每个步骤
    // 新的钱包副作用或分类账交易。
    final WalletIntent pendingForAccount;
    try {
      pendingForAccount = findPendingIntent(command.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.JOURNAL_FAILURE, "wallet-journal-account-lock-failed");
    }
    if (pendingForAccount != null) {
      if (pendingForAccount.walletIntentId().equals(command.walletIntentId())) {
        if (!command.matches(pendingForAccount)) {
          return WalletSagaResult.withIntent(WalletSagaOutcome.INTENT_CONFLICT, pendingForAccount);
        }
        return advance(pendingForAccount);
      }
      return WalletSagaResult.withIntent(WalletSagaOutcome.ACCOUNT_SAGA_PENDING, pendingForAccount);
    }

    final WalletSnapshot preSnapshot;
    try {
      preSnapshot = walletPort.observe(command.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.OBSERVATION_FAILED, "wallet-pre-observe-failed");
    }

    final Money plannedTransfer;
    final Money mandatoryObligation;
    try {
      Money cashFree = ledgerPort.netDebit(command.accountId(), AccountCode.CASH_FREE);
      if (cashFree.isNegative()) {
        return WalletSagaResult.withoutIntent(
            WalletSagaOutcome.OBSERVATION_FAILED, "wallet-negative-cash-free");
      }
      Money requested = command.requestedWalletDebit();
      final Money planned;
      if (command.mode() == WalletSagaMode.WITHDRAW) {
        mandatoryObligation = obligationsPort.unfundedMandatoryObligation(command.accountId());
        if (mandatoryObligation.isNegative()) {
          return WalletSagaResult.withoutIntent(
              WalletSagaOutcome.OBSERVATION_FAILED, "wallet-negative-mandatory-obligation");
        }
        Money withdrawableCash =
            cashFree.compareTo(mandatoryObligation) > 0
                ? cashFree.minus(mandatoryObligation)
                : Money.zero();
        planned = minimum(requested, withdrawableCash);
        if (planned.isZero()) {
          return WalletSagaResult.withoutIntent(
              WalletSagaOutcome.INSUFFICIENT_WITHDRAWABLE_CASH, "wallet-zero-withdrawable-cash");
        }
      } else if (command.mode() == WalletSagaMode.DEPOSIT) {
        Money walletAvailable = preSnapshot.balance();
        planned = minimum(requested, walletAvailable);
        mandatoryObligation = Money.zero();
      } else {
        Money walletAvailable = preSnapshot.balance();
        Money initiallyPlanned = minimum(requested, walletAvailable);
        Money debt = liabilityAmount(command.accountId(), AccountCode.DEBT);
        Money loan = liabilityAmount(command.accountId(), AccountCode.MARGIN_LOAN);
        if (debt.isZero() && loan.isZero()) {
          return WalletSagaResult.withoutIntent(
              WalletSagaOutcome.NOTHING_TO_REPAY, "wallet-no-liabilities");
        }
        mandatoryObligation = obligationsPort.unfundedMandatoryObligation(command.accountId());
        if (mandatoryObligation.isNegative()) {
          return WalletSagaResult.withoutIntent(
              WalletSagaOutcome.OBSERVATION_FAILED, "wallet-negative-mandatory-obligation");
        }
        Money projectedCash = cashFree.plus(initiallyPlanned);
        if (mandatoryObligation.compareTo(projectedCash) >= 0) {
          return WalletSagaResult.withoutIntent(
              WalletSagaOutcome.DEFERRED_BY_PRIORITY_OBLIGATION, "wallet-priority-obligation");
        }
        planned = minimum(initiallyPlanned, projectedCash.minus(mandatoryObligation));
      }
      if (planned.isZero()) {
        return WalletSagaResult.withoutIntent(
            WalletSagaOutcome.FAILED_NO_SIDE_EFFECT, "wallet-zero-available-debit");
      }
      plannedTransfer = planned;
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.OBSERVATION_FAILED, "wallet-preflight-read-failed");
    } catch (ArithmeticException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.OBSERVATION_FAILED, "wallet-preflight-overflow");
    }

    WalletIntent prepared =
        WalletIntent.prepared(command, plannedTransfer, preSnapshot, mandatoryObligation);
    try {
      journal.save(prepared, WalletPersistenceScopeV1.JOURNAL_ONLY);
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withoutIntent(
          WalletSagaOutcome.PREPARED_SAVE_FAILED, "wallet-prepared-save-failed");
    }
    return advance(prepared);
  }

  private WalletSagaResult advance(WalletIntent intent) {
    switch (intent.state()) {
      case PREPARED:
        return intent.mode() == WalletSagaMode.WITHDRAW
            ? debitWithdrawal(intent)
            : applyPrepared(intent);
      case WITHDRAWAL_DEBITED:
        return applyPrepared(intent);
      case WALLET_APPLIED:
        return commitAppliedMovement(intent);
      case DEPOSIT_COMMITTED:
        return finishAfterDeposit(intent);
      case WITHDRAWAL_COMMITTED:
        return finalizeIntent(intent);
      case REPAYMENT_COMMITTED:
        return finalizeIntent(intent);
      case COMPLETED:
        return WalletSagaResult.withIntent(WalletSagaOutcome.COMPLETED, intent);
      case PARTIALLY_APPLIED:
        return WalletSagaResult.withIntent(WalletSagaOutcome.PARTIALLY_APPLIED, intent);
      case FAILED_NO_SIDE_EFFECT:
        return WalletSagaResult.withIntent(WalletSagaOutcome.FAILED_NO_SIDE_EFFECT, intent);
      case RECOVERY_REQUIRED:
        return recoveryResult(intent, "wallet-recovery-locked");
      default:
        throw new IllegalStateException("Unhandled wallet saga state: " + intent.state());
    }
  }

  private WalletSagaResult applyPrepared(WalletIntent intent) {
    final WalletSnapshot current;
    try {
      current = walletPort.observe(intent.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.OBSERVATION_FAILED, intent);
    }

    if (current.equals(intent.preWalletSnapshot())) {
      try {
        walletPort.applyExact(intent.accountId(), intent.expectedWalletDelta(), intent.actionId());
      } catch (WalletSagaPortException exception) {
        return classifyWalletFailure(intent);
      }
    } else if (!current.equals(intent.postWalletSnapshot())) {
      return markRecoveryRequired(intent, "wallet-snapshot-mismatch");
    }

    final WalletSnapshot afterApply;
    try {
      afterApply = walletPort.observe(intent.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.OBSERVATION_FAILED, intent);
    }
    if (!afterApply.equals(intent.postWalletSnapshot())) {
      return markRecoveryRequired(intent, "wallet-post-snapshot-mismatch");
    }

    WalletIntent observed = intent.withObservedDelta(intent.expectedTransfer());
    return commitAppliedMovement(observed);
  }

  private WalletSagaResult debitWithdrawal(WalletIntent intent) {
    // 提款先借记内部现金，然后记入外部钱包。崩溃可能会暂时
    // 去除可支出的外汇现金，但绝不能同时留下现金和外部信贷
    // 住。
    LedgerSubmission submission =
        submitLedger(WalletSagaTransactions.withdrawal(intent, intent.expectedTransfer()));
    if (!submission.accepted()) {
      return handleLedgerFailure(intent, submission);
    }
    WalletIntent debited = intent.withState(SagaState.WITHDRAWAL_DEBITED);
    return applyPrepared(debited);
  }

  private WalletSagaResult classifyWalletFailure(WalletIntent intent) {
    final WalletSnapshot afterFailure;
    try {
      afterFailure = walletPort.observe(intent.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.WALLET_CALL_FAILED, intent);
    }
    if (afterFailure.equals(intent.preWalletSnapshot())) {
      if (intent.state() == SagaState.WITHDRAWAL_DEBITED) {
        return WalletSagaResult.withIntent(WalletSagaOutcome.WALLET_CALL_FAILED, intent);
      }
      WalletIntent failed = intent.withState(SagaState.FAILED_NO_SIDE_EFFECT);
      try {
        journal.save(failed, WalletPersistenceScopeV1.JOURNAL_ONLY);
      } catch (WalletSagaPortException exception) {
        return WalletSagaResult.withIntent(WalletSagaOutcome.FAILED_NO_SIDE_EFFECT, failed);
      }
      return WalletSagaResult.withIntent(WalletSagaOutcome.FAILED_NO_SIDE_EFFECT, failed);
    }
    if (afterFailure.equals(intent.postWalletSnapshot())) {
      return WalletSagaResult.recovery(
          WalletSagaOutcome.WALLET_CALL_FAILED,
          intent,
          RecoveryDecision.FINALIZE_WITHOUT_WALLET_CALL,
          "wallet-call-uncertain");
    }
    return markRecoveryRequired(intent, "wallet-call-snapshot-unknown");
  }

  private WalletSagaResult commitAppliedMovement(WalletIntent intent) {
    final WalletSnapshot current;
    try {
      current = walletPort.observe(intent.accountId());
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.OBSERVATION_FAILED, intent);
    }
    if (!current.equals(intent.postWalletSnapshot())) {
      return markRecoveryRequired(intent, "wallet-applied-snapshot-mismatch");
    }
    boolean withdrawal = intent.mode() == WalletSagaMode.WITHDRAW;
    if (!withdrawal) {
      LedgerSubmission submission =
          submitLedger(WalletSagaTransactions.deposit(intent, intent.expectedTransfer()));
      if (!submission.accepted()) {
        return handleLedgerFailure(intent, submission);
      }
    }
    WalletIntent committed =
        intent.withState(withdrawal ? SagaState.WITHDRAWAL_COMMITTED : SagaState.DEPOSIT_COMMITTED);
    return withdrawal ? finalizeIntent(committed) : finishAfterDeposit(committed);
  }

  private WalletSagaResult finishAfterDeposit(WalletIntent intent) {
    if (intent.mode() == WalletSagaMode.DEPOSIT) {
      return finalizeIntent(intent);
    }

    final Money cashFree;
    final Money debt;
    final Money loan;
    try {
      cashFree = ledgerPort.netDebit(intent.accountId(), AccountCode.CASH_FREE);
      debt = liabilityAmount(intent.accountId(), AccountCode.DEBT);
      loan = liabilityAmount(intent.accountId(), AccountCode.MARGIN_LOAN);
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.OBSERVATION_FAILED, intent);
    }
    if (cashFree.isNegative()) {
      return markRecoveryRequired(intent, "wallet-negative-post-deposit-cash");
    }

    final Money capacity;
    try {
      Money voluntaryCash =
          cashFree.compareTo(intent.unfundedMandatoryObligation()) > 0
              ? cashFree.minus(intent.unfundedMandatoryObligation())
              : Money.zero();
      capacity = minimum(intent.expectedTransfer(), voluntaryCash);
    } catch (ArithmeticException exception) {
      return markRecoveryRequired(intent, "wallet-repayment-capacity-overflow");
    }

    Money debtPaid = minimum(capacity, debt);
    if (debtPaid.isPositive()) {
      LedgerSubmission debtSubmission =
          submitLedger(WalletSagaTransactions.debtRepayment(intent, debtPaid));
      if (!debtSubmission.accepted()) {
        return handleLedgerFailure(intent, debtSubmission);
      }
    }
    Money remainingCapacity = capacity.minus(debtPaid);
    Money loanPaid = debtPaid.equals(debt) ? minimum(remainingCapacity, loan) : Money.zero();
    if (loanPaid.isPositive()) {
      LedgerSubmission loanSubmission =
          submitLedger(WalletSagaTransactions.loanRepayment(intent, loanPaid));
      if (!loanSubmission.accepted()) {
        return handleLedgerFailure(intent, loanSubmission);
      }
    }

    WalletIntent repaid = intent.withState(SagaState.REPAYMENT_COMMITTED);
    return finalizeIntent(repaid);
  }

  private WalletSagaResult finalizeIntent(WalletIntent intent) {
    SagaState finalState;
    WalletSagaOutcome outcome;
    if (intent.expectedTransfer().compareTo(intent.requestedWalletDebit()) < 0) {
      finalState = SagaState.PARTIALLY_APPLIED;
      outcome = WalletSagaOutcome.PARTIALLY_APPLIED;
    } else {
      finalState = SagaState.COMPLETED;
      outcome = WalletSagaOutcome.COMPLETED;
    }
    WalletIntent finalized = intent.withState(finalState);
    try {
      journal.saveTerminalRecoverable(finalized);
    } catch (WalletSagaPortException exception) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, intent);
    }
    return WalletSagaResult.withIntent(outcome, finalized);
  }

  private WalletSagaResult markRecoveryRequired(WalletIntent intent, String diagnosticCode) {
    WalletIntent recovery = intent.withRecoveryRequired(diagnosticCode);
    try {
      journal.save(recovery, WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
    } catch (WalletSagaPortException exception) {
      return recoveryResult(recovery, "wallet-recovery-save-failed", diagnosticCode);
    }
    return recoveryResult(recovery, diagnosticCode);
  }

  private WalletSagaResult handleLedgerFailure(WalletIntent intent, LedgerSubmission submission) {
    if (submission.rejected()) {
      return markLedgerRejected(intent, submission.errorCode());
    }
    return WalletSagaResult.withIntent(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, intent);
  }

  private WalletSagaResult markLedgerRejected(
      WalletIntent intent, LedgerErrorCode ledgerErrorCode) {
    // 确定性账本拒绝不能成为成功的重试，因此将账户锁定到
    // 返回原始错误代码之前恢复。
    WalletIntent recovery =
        ledgerErrorCode == null
            ? intent.withRecoveryRequired("wallet-ledger-rejected")
            : intent.withLedgerRejection(ledgerErrorCode, "wallet-ledger-rejected");
    try {
      journal.save(recovery, WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
    } catch (WalletSagaPortException exception) {
      if (ledgerErrorCode != null) {
        return WalletSagaResult.recoveryWithLedgerError(
            recovery, ledgerErrorCode, "wallet-ledger-rejected-save-failed");
      }
      return recoveryResult(recovery, "wallet-ledger-rejected-save-failed");
    }
    if (ledgerErrorCode == null) {
      return WalletSagaResult.withIntent(WalletSagaOutcome.LEDGER_REJECTED, recovery);
    }
    return WalletSagaResult.ledgerRejected(recovery, ledgerErrorCode);
  }

  private static WalletSagaResult recoveryResult(WalletIntent intent, String diagnosticCode) {
    String persistedDiagnostic =
        intent.recoveryDiagnosticCode().isPresent()
            ? intent.recoveryDiagnosticCode().get()
            : diagnosticCode;
    return recoveryResult(intent, persistedDiagnostic, null);
  }

  private static WalletSagaResult recoveryResult(
      WalletIntent intent, String diagnosticCode, String recoveryReasonCode) {
    if (intent.ledgerRejectionCode().isPresent()) {
      return WalletSagaResult.recoveryWithLedgerError(
          intent, intent.ledgerRejectionCode().get(), diagnosticCode);
    }
    if (recoveryReasonCode != null) {
      return WalletSagaResult.recoveryWithReason(
          WalletSagaOutcome.RECOVERY_REQUIRED,
          intent,
          RecoveryDecision.RECOVERY_BLOCKED,
          diagnosticCode,
          recoveryReasonCode);
    }
    return WalletSagaResult.recovery(
        WalletSagaOutcome.RECOVERY_REQUIRED,
        intent,
        RecoveryDecision.RECOVERY_BLOCKED,
        diagnosticCode);
  }

  private Money liabilityAmount(String accountId, AccountCode accountCode)
      throws WalletSagaPortException {
    try {
      Money liability = ledgerPort.netDebit(accountId, accountCode).negated();
      if (liability.isNegative()) {
        throw new WalletSagaPortException("Liability account has a debit-normal balance");
      }
      return liability;
    } catch (ArithmeticException exception) {
      throw new WalletSagaPortException("Liability balance overflow", exception);
    }
  }

  private WalletIntent findPendingIntent(String accountId) throws WalletSagaPortException {
    for (WalletIntent intent : journal.findAll()) {
      if (intent != null
          && accountId.equals(intent.accountId())
          && intent.state().blocksAccount()) {
        return intent;
      }
    }
    return null;
  }

  private LedgerSubmission submitLedger(LedgerTransaction transaction) {
    final LedgerCommitResult result;
    try {
      result = ledgerPort.commit(transaction);
    } catch (WalletSagaPortException exception) {
      return LedgerSubmission.retryable();
    }
    if (result == null) {
      return LedgerSubmission.retryable();
    }
    if (result.accepted()) {
      return LedgerSubmission.acceptedSubmission();
    }
    LedgerErrorCode errorCode = result.error().isPresent() ? result.error().get().code() : null;
    return LedgerSubmission.rejectedSubmission(errorCode);
  }

  private static Money minimum(Money left, Money right) {
    return left.compareTo(right) <= 0 ? left : right;
  }

  /** 分类账本提交保留确定性拒绝证据。 */
  private static final class LedgerSubmission {
    /** 已接受的提交或重播结果。 */
    private static final LedgerSubmission ACCEPTED = new LedgerSubmission(true, false, null);

    /** 适配器故障或丢失可以安全地使用相同身份重试的结果。 */
    private static final LedgerSubmission RETRYABLE = new LedgerSubmission(false, false, null);

    /** 主账本是否接受交易或重放。 */
    private final boolean accepted;

    /** 主账本是否返回确定性拒绝。 */
    private final boolean rejected;

    /** 可选的原始确定性拒绝代码。 */
    private final LedgerErrorCode errorCode;

    /** 创建不可变的提交证据。 */
    private LedgerSubmission(boolean accepted, boolean rejected, LedgerErrorCode errorCode) {
      this.accepted = accepted;
      this.rejected = rejected;
      this.errorCode = errorCode;
    }

    private static LedgerSubmission acceptedSubmission() {
      return ACCEPTED;
    }

    private static LedgerSubmission retryable() {
      return RETRYABLE;
    }

    private static LedgerSubmission rejectedSubmission(LedgerErrorCode errorCode) {
      return new LedgerSubmission(false, true, errorCode);
    }

    private boolean accepted() {
      return accepted;
    }

    private boolean rejected() {
      return rejected;
    }

    private LedgerErrorCode errorCode() {
      return errorCode;
    }
  }
}
