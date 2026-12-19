// 钱包 Saga 意图：绑定命令、前后钱包快照、账本身份、状态和恢复诊断。
// 状态转换必须满足前置条件并保持金额与账户一致；恢复要求状态不得被当作普通失败。
package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 针对单个可恢复外部钱包 Saga 的不可变持久化意图。
 *
 * <p>该意图在钱包副作用发生前冻结原始请求、预期的钱包边界、确定性事务 标识以及补偿标识。它绝不包含第二个 账户余额或可变的日志游标。
 */
public final class WalletIntent {
  /** 稳定的钱包 Saga 标识。 */
  private final String walletIntentId;

  /** 稳定的外部钱包账户标识。 */
  private final String accountId;

  /** 可选的显式还款命令标识。 */
  private final String repaymentIntentId;

  /** 原始的显式钱包扣款请求。 */
  private final Money requestedWalletDebit;

  /** 冻结的负数精确钱包变动。 */
  private final Money expectedWalletDelta;

  /** 冻结的正数预期存款金额。 */
  private final Money expectedDeposit;

  /** 持久化的正数已观察钱包扣款，在持久化观察之前不存在。 */
  private final Money observedDelta;

  /** 稳定的钱包幂等标识。 */
  private final String actionId;

  /** 稳定的独立存款账务事务标识。 */
  private final String depositTransactionId;

  /** 稳定的债务还款账务事务标识。 */
  private final String repaymentTransactionId;

  /** 稳定的贷款还款账务事务标识。 */
  private final String loanRepaymentTransactionId;

  /** 在钱包调用之前预留的稳定补偿标识。 */
  private final String compensationId;

  /** 冻结的应用前钱包快照。 */
  private final WalletSnapshot preWalletSnapshot;

  /** 冻结的预期应用后钱包快照。 */
  private final WalletSnapshot postWalletSnapshot;

  /** 冻结的非负账务刻度。 */
  private final long ledgerTick;

  /** 显式的存款或还款模式。 */
  private final WalletSagaMode mode;

  /** 在自愿还款之前预留的未注资强制金额。 */
  private final Money unfundedMandatoryObligation;

  /** 当前的持久化生命周期状态。 */
  private final SagaState state;

  /** 仅在恢复中保留的可选确定性账务拒绝。 */
  private final LedgerErrorCode ledgerRejectionCode;

  /** 仅在恢复中保留的稳定恢复诊断信息。 */
  private final String recoveryDiagnosticCode;

  /** 创建一个经过完整校验的不可变意图。 */
  private WalletIntent(
      String walletIntentId,
      String accountId,
      String repaymentIntentId,
      Money requestedWalletDebit,
      Money expectedWalletDelta,
      Money expectedDeposit,
      Money observedDelta,
      String actionId,
      String depositTransactionId,
      String repaymentTransactionId,
      String loanRepaymentTransactionId,
      String compensationId,
      WalletSnapshot preWalletSnapshot,
      WalletSnapshot postWalletSnapshot,
      long ledgerTick,
      WalletSagaMode mode,
      Money unfundedMandatoryObligation,
      SagaState state,
      LedgerErrorCode ledgerRejectionCode,
      String recoveryDiagnosticCode) {
    this.walletIntentId =
        WalletContractText.requireIdentifier(walletIntentId, "walletIntentId", 64);
    this.accountId = WalletContractText.requireIdentifier(accountId, "accountId", 64);
    this.repaymentIntentId =
        WalletContractText.optionalIdentifier(repaymentIntentId, "repaymentIntentId", 64);
    this.mode = Objects.requireNonNull(mode, "mode");
    this.requestedWalletDebit =
        Objects.requireNonNull(requestedWalletDebit, "requestedWalletDebit");
    this.expectedWalletDelta = Objects.requireNonNull(expectedWalletDelta, "expectedWalletDelta");
    this.expectedDeposit = Objects.requireNonNull(expectedDeposit, "expectedDeposit");
    this.observedDelta = observedDelta;
    this.actionId = WalletContractText.requireIdentifier(actionId, "actionId", 96);
    this.depositTransactionId =
        WalletContractText.requireIdentifier(depositTransactionId, "depositTransactionId", 96);
    this.repaymentTransactionId =
        WalletContractText.requireIdentifier(repaymentTransactionId, "repaymentTransactionId", 96);
    this.loanRepaymentTransactionId =
        WalletContractText.requireIdentifier(
            loanRepaymentTransactionId, "loanRepaymentTransactionId", 96);
    this.compensationId =
        WalletContractText.requireIdentifier(compensationId, "compensationId", 96);
    this.preWalletSnapshot = Objects.requireNonNull(preWalletSnapshot, "preWalletSnapshot");
    this.postWalletSnapshot = Objects.requireNonNull(postWalletSnapshot, "postWalletSnapshot");
    if (!this.accountId.equals(preWalletSnapshot.accountId())
        || !this.accountId.equals(postWalletSnapshot.accountId())) {
      throw new IllegalArgumentException("Wallet snapshots must belong to the intent account");
    }
    if (!requestedWalletDebit.isPositive()) {
      throw new IllegalArgumentException("requestedWalletDebit must be strictly positive");
    }
    if (!expectedDeposit.isPositive()) {
      throw new IllegalArgumentException("Expected wallet transfer must be positive");
    }
    if (mode == WalletSagaMode.WITHDRAW) {
      if (!expectedWalletDelta.isPositive()
          || !expectedWalletDelta.equals(expectedDeposit)
          || !preWalletSnapshot
              .balance()
              .plus(expectedDeposit)
              .equals(postWalletSnapshot.balance())) {
        throw new IllegalArgumentException(
            "Withdrawal delta and expected-post snapshot must increase the external wallet");
      }
    } else {
      if (!expectedWalletDelta.isNegative()
          || !expectedWalletDelta.negated().equals(expectedDeposit)
          || !preWalletSnapshot
              .balance()
              .minus(expectedDeposit)
              .equals(postWalletSnapshot.balance())) {
        throw new IllegalArgumentException(
            "Deposit or repayment delta and expected-post snapshot must debit the external wallet");
      }
    }
    if (observedDelta != null && !observedDelta.equals(expectedDeposit)) {
      throw new IllegalArgumentException("Observed delta must exactly match expected deposit");
    }
    if (ledgerTick < 0L) {
      throw new IllegalArgumentException("ledgerTick must be non-negative");
    }
    this.ledgerTick = ledgerTick;
    this.unfundedMandatoryObligation =
        Objects.requireNonNull(unfundedMandatoryObligation, "unfundedMandatoryObligation");
    if (unfundedMandatoryObligation.isNegative()) {
      throw new IllegalArgumentException("unfundedMandatoryObligation must be non-negative");
    }
    this.state = Objects.requireNonNull(state, "state");
    this.ledgerRejectionCode = ledgerRejectionCode;
    this.recoveryDiagnosticCode =
        WalletContractText.optionalIdentifier(recoveryDiagnosticCode, "recoveryDiagnosticCode", 96);
    if (mode == WalletSagaMode.REPAY_LIABILITIES && this.repaymentIntentId == null) {
      throw new IllegalArgumentException("Repayment intent requires repaymentIntentId");
    }
    validateStateEvidence();
  }

  /**
   * 在任何外部钱包调用之前创建 PREPARED 状态的意图。
   *
   * @param command 调用方的逻辑命令
   * @param expectedTransfer 在冻结预检之后选定的精确正数钱包变动
   * @param preWalletSnapshot 当前的精确钱包快照
   * @param unfundedMandatoryObligation 冻结的未覆盖强制金额
   * @return 带有确定性事务标识的不可变 PREPARED 意图
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果预期的钱包边界无效
   */
  public static WalletIntent prepared(
      WalletSagaCommand command,
      Money expectedTransfer,
      WalletSnapshot preWalletSnapshot,
      Money unfundedMandatoryObligation) {
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(expectedTransfer, "expectedTransfer");
    Objects.requireNonNull(preWalletSnapshot, "preWalletSnapshot");
    Objects.requireNonNull(unfundedMandatoryObligation, "unfundedMandatoryObligation");
    if (!command.accountId().equals(preWalletSnapshot.accountId())) {
      throw new IllegalArgumentException("Command account and wallet snapshot must match");
    }
    if (!expectedTransfer.isPositive()
        || expectedTransfer.compareTo(command.requestedWalletDebit()) > 0) {
      throw new IllegalArgumentException(
          "Expected transfer must be positive and not exceed request");
    }
    String walletIntentId = command.walletIntentId();
    boolean withdrawal = command.mode() == WalletSagaMode.WITHDRAW;
    Money expectedWalletDelta = withdrawal ? expectedTransfer : expectedTransfer.negated();
    WalletSnapshot postWalletSnapshot =
        preWalletSnapshot.withBalance(
            withdrawal
                ? preWalletSnapshot.balance().plus(expectedTransfer)
                : preWalletSnapshot.balance().minus(expectedTransfer));
    return new WalletIntent(
        walletIntentId,
        command.accountId(),
        command.repaymentIntentId().orElse(null),
        command.requestedWalletDebit(),
        expectedWalletDelta,
        expectedTransfer,
        null,
        "sxb-wallet-" + walletIntentId,
        (withdrawal ? "sxb-withdraw-" : "sxb-deposit-") + walletIntentId,
        "sxb-debt-" + walletIntentId,
        "sxb-loan-" + walletIntentId,
        "sxb-comp-" + walletIntentId,
        preWalletSnapshot,
        postWalletSnapshot,
        command.ledgerTick(),
        command.mode(),
        unfundedMandatoryObligation,
        SagaState.PREPARED,
        null,
        null);
  }

  /**
   * 返回稳定的钱包 Saga 标识。
   *
   * @return 可见 ASCII 钱包意图标识
   */
  public String walletIntentId() {
    return walletIntentId;
  }

  /**
   * 返回稳定的外部钱包账户标识。
   *
   * @return 可见 ASCII 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回可选的显式还款命令标识。
   *
   * @return 可选的可见 ASCII 还款标识
   */
  public Optional<String> repaymentIntentId() {
    return Optional.ofNullable(repaymentIntentId);
  }

  /**
   * 返回原始的显式钱包扣款请求。
   *
   * @return 严格为正的请求金额
   */
  public Money requestedWalletDebit() {
    return requestedWalletDebit;
  }

  /**
   * 返回冻结的带符号外部钱包变动。
   *
   * @return 取款时为正数，存款和还款时为严格负数
   */
  public Money expectedWalletDelta() {
    return expectedWalletDelta;
  }

  /**
   * 返回冻结的正数存款金额。
   *
   * @return 严格为正的预期存款
   */
  public Money expectedDeposit() {
    return expectedDeposit;
  }

  /**
   * 返回与钱包方向无关的冻结正数转账金额。
   *
   * @return 严格为正的预期转账
   */
  public Money expectedTransfer() {
    return expectedDeposit;
  }

  /**
   * 返回持久化的已观察钱包扣款。
   *
   * @return 可选的严格为正的已观察增量
   */
  public Optional<Money> observedDelta() {
    return Optional.ofNullable(observedDelta);
  }

  /**
   * 返回冻结的正数已观察转账金额。
   *
   * @return 可选的严格为正的已观察转账
   */
  public Optional<Money> observedTransfer() {
    return Optional.ofNullable(observedDelta);
  }

  /**
   * 返回稳定的钱包幂等标识。
   *
   * @return 可见 ASCII 动作标识
   */
  public String actionId() {
    return actionId;
  }

  /**
   * 返回稳定的独立存款事务标识。
   *
   * @return 可见 ASCII 事务标识
   */
  public String depositTransactionId() {
    return depositTransactionId;
  }

  /**
   * 返回稳定的债务还款事务标识。
   *
   * @return 可见 ASCII 事务标识
   */
  public String repaymentTransactionId() {
    return repaymentTransactionId;
  }

  /**
   * 返回稳定的贷款还款事务标识。
   *
   * @return 可见 ASCII 事务标识
   */
  public String loanRepaymentTransactionId() {
    return loanRepaymentTransactionId;
  }

  /**
   * 返回预留的补偿标识。
   *
   * @return 可见 ASCII 补偿标识
   */
  public String compensationId() {
    return compensationId;
  }

  /**
   * 返回冻结的应用前钱包快照。
   *
   * @return 不可变的应用前快照
   */
  public WalletSnapshot preWalletSnapshot() {
    return preWalletSnapshot;
  }

  /**
   * 返回冻结的预期应用后钱包快照。
   *
   * @return 不可变的预期应用后快照
   */
  public WalletSnapshot postWalletSnapshot() {
    return postWalletSnapshot;
  }

  /**
   * 返回冻结的账务刻度。
   *
   * @return 非负账务刻度
   */
  public long ledgerTick() {
    return ledgerTick;
  }

  /**
   * 返回显式的 Saga 模式。
   *
   * @return 存款或还款模式
   */
  public WalletSagaMode mode() {
    return mode;
  }

  /**
   * 返回冻结的未覆盖强制义务。
   *
   * @return 非负强制金额
   */
  public Money unfundedMandatoryObligation() {
    return unfundedMandatoryObligation;
  }

  /**
   * 返回当前的持久化 Saga 状态。
   *
   * @return 不可变生命周期状态
   */
  public SagaState state() {
    return state;
  }

  /**
   * 返回由恢复锁保留的确定性账务拒绝。
   *
   * @return 可选的原始账务错误码
   */
  public Optional<LedgerErrorCode> ledgerRejectionCode() {
    return Optional.ofNullable(ledgerRejectionCode);
  }

  /**
   * 返回由恢复锁保留的稳定恢复诊断信息。
   *
   * @return 可选的可见 ASCII 恢复诊断信息
   */
  public Optional<String> recoveryDiagnosticCode() {
    return Optional.ofNullable(recoveryDiagnosticCode);
  }

  /** 比较每一个冻结的请求、边界、证据和生命周期字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof WalletIntent)) {
      return false;
    }
    WalletIntent that = (WalletIntent) other;
    return ledgerTick == that.ledgerTick
        && walletIntentId.equals(that.walletIntentId)
        && accountId.equals(that.accountId)
        && Objects.equals(repaymentIntentId, that.repaymentIntentId)
        && requestedWalletDebit.equals(that.requestedWalletDebit)
        && expectedWalletDelta.equals(that.expectedWalletDelta)
        && expectedDeposit.equals(that.expectedDeposit)
        && Objects.equals(observedDelta, that.observedDelta)
        && actionId.equals(that.actionId)
        && depositTransactionId.equals(that.depositTransactionId)
        && repaymentTransactionId.equals(that.repaymentTransactionId)
        && loanRepaymentTransactionId.equals(that.loanRepaymentTransactionId)
        && compensationId.equals(that.compensationId)
        && preWalletSnapshot.equals(that.preWalletSnapshot)
        && postWalletSnapshot.equals(that.postWalletSnapshot)
        && mode == that.mode
        && unfundedMandatoryObligation.equals(that.unfundedMandatoryObligation)
        && state == that.state
        && ledgerRejectionCode == that.ledgerRejectionCode
        && Objects.equals(recoveryDiagnosticCode, that.recoveryDiagnosticCode);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        walletIntentId,
        accountId,
        repaymentIntentId,
        requestedWalletDebit,
        expectedWalletDelta,
        expectedDeposit,
        observedDelta,
        actionId,
        depositTransactionId,
        repaymentTransactionId,
        loanRepaymentTransactionId,
        compensationId,
        preWalletSnapshot,
        postWalletSnapshot,
        ledgerTick,
        mode,
        unfundedMandatoryObligation,
        state,
        ledgerRejectionCode,
        recoveryDiagnosticCode);
  }

  /**
   * 记录精确的持久化钱包观察结果并推进到 {@link SagaState#WALLET_APPLIED}。
   *
   * @param durableObservedDelta 精确的正数已观察钱包扣款
   * @return 更新后的不可变意图
   * @throws IllegalStateException 如果该意图当前不是 PREPARED 状态
   * @throws IllegalArgumentException 如果已观察证据与冻结的预期不一致
   */
  public WalletIntent withObservedDelta(Money durableObservedDelta) {
    if (state != SagaState.PREPARED && state != SagaState.WITHDRAWAL_DEBITED) {
      throw new IllegalStateException(
          "Only PREPARED or WITHDRAWAL_DEBITED intents may accept observed evidence");
    }
    return copy(
        Objects.requireNonNull(durableObservedDelta, "durableObservedDelta"),
        SagaState.WALLET_APPLIED,
        null,
        null);
  }

  /**
   * 在不改变冻结证据的情况下将该意图推进到某个生命周期状态。
   *
   * @param nextState 下一个持久化状态
   * @return 更新后的不可变意图
   * @throws NullPointerException 如果 {@code nextState} 为 {@code null}
   * @throws IllegalStateException 如果请求的状态转换跳过了必需的证据
   */
  public WalletIntent withState(SagaState nextState) {
    Objects.requireNonNull(nextState, "nextState");
    if (nextState == SagaState.RECOVERY_REQUIRED) {
      return withRecoveryRequired("wallet-state-recovery-required");
    }
    if (!isAllowedTransition(state, nextState, mode)) {
      throw new IllegalStateException(
          "Wallet intent cannot transition from " + state + " to " + nextState);
    }
    return copy(observedDelta, nextState, null, null);
  }

  /**
   * 以稳定诊断信息且无账务拒绝证据的方式将该意图锁定进入恢复状态。
   *
   * @param diagnosticCode 稳定的机器可读恢复原因
   * @return 更新后的不可变恢复意图
   * @throws IllegalArgumentException 如果诊断信息为空白
   * @throws IllegalStateException 如果当前状态无法进入恢复
   */
  public WalletIntent withRecoveryRequired(String diagnosticCode) {
    if (!isAllowedTransition(state, SagaState.RECOVERY_REQUIRED, mode)) {
      throw new IllegalStateException(
          "Wallet intent cannot transition from " + state + " to " + SagaState.RECOVERY_REQUIRED);
    }
    return copy(observedDelta, SagaState.RECOVERY_REQUIRED, null, diagnosticCode);
  }

  /**
   * 在保留确定性账务拒绝的同时将该意图锁定进入恢复状态。
   *
   * @param rejectionCode 原始主账务拒绝码
   * @param diagnosticCode 稳定的机器可读恢复原因
   * @return 更新后的不可变恢复意图
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalStateException 如果当前状态无法进入恢复
   */
  public WalletIntent withLedgerRejection(LedgerErrorCode rejectionCode, String diagnosticCode) {
    Objects.requireNonNull(rejectionCode, "rejectionCode");
    if (observedDelta == null && mode != WalletSagaMode.WITHDRAW) {
      throw new IllegalStateException(
          "Pre-observation ledger rejection is only valid for a withdrawal");
    }
    if (!isAllowedTransition(state, SagaState.RECOVERY_REQUIRED, mode)) {
      throw new IllegalStateException(
          "Wallet intent cannot transition from " + state + " to " + SagaState.RECOVERY_REQUIRED);
    }
    return copy(observedDelta, SagaState.RECOVERY_REQUIRED, rejectionCode, diagnosticCode);
  }

  private WalletIntent copy(
      Money nextObservedDelta,
      SagaState nextState,
      LedgerErrorCode nextLedgerRejectionCode,
      String nextRecoveryDiagnosticCode) {
    return new WalletIntent(
        walletIntentId,
        accountId,
        repaymentIntentId,
        requestedWalletDebit,
        expectedWalletDelta,
        expectedDeposit,
        nextObservedDelta,
        actionId,
        depositTransactionId,
        repaymentTransactionId,
        loanRepaymentTransactionId,
        compensationId,
        preWalletSnapshot,
        postWalletSnapshot,
        ledgerTick,
        mode,
        unfundedMandatoryObligation,
        nextState,
        nextLedgerRejectionCode,
        nextRecoveryDiagnosticCode);
  }

  private void validateStateEvidence() {
    boolean preApplied =
        state == SagaState.PREPARED
            || state == SagaState.WITHDRAWAL_DEBITED
            || state == SagaState.FAILED_NO_SIDE_EFFECT;
    if (preApplied && observedDelta != null) {
      throw new IllegalArgumentException("Pre-application states cannot contain observed evidence");
    }
    boolean afterObservation =
        state == SagaState.WALLET_APPLIED
            || state == SagaState.DEPOSIT_COMMITTED
            || state == SagaState.WITHDRAWAL_COMMITTED
            || state == SagaState.REPAYMENT_COMMITTED
            || state == SagaState.COMPLETED
            || state == SagaState.PARTIALLY_APPLIED;
    if (afterObservation && observedDelta == null) {
      throw new IllegalArgumentException("Post-application states require observed evidence");
    }
    if (state == SagaState.RECOVERY_REQUIRED) {
      if (recoveryDiagnosticCode == null) {
        throw new IllegalArgumentException("Recovery states require a diagnostic code");
      }
    } else if (ledgerRejectionCode != null || recoveryDiagnosticCode != null) {
      throw new IllegalArgumentException("Recovery evidence is only valid in RECOVERY_REQUIRED");
    }
  }

  private static boolean isAllowedTransition(
      SagaState source, SagaState target, WalletSagaMode mode) {
    switch (source) {
      case PREPARED:
        return target == SagaState.FAILED_NO_SIDE_EFFECT
            || target == SagaState.RECOVERY_REQUIRED
            || (mode == WalletSagaMode.WITHDRAW && target == SagaState.WITHDRAWAL_DEBITED);
      case WITHDRAWAL_DEBITED:
        return target == SagaState.RECOVERY_REQUIRED;
      case WALLET_APPLIED:
        return target == SagaState.DEPOSIT_COMMITTED
            || target == SagaState.WITHDRAWAL_COMMITTED
            || target == SagaState.RECOVERY_REQUIRED;
      case DEPOSIT_COMMITTED:
        if (target == SagaState.RECOVERY_REQUIRED) {
          return true;
        }
        if (mode == WalletSagaMode.DEPOSIT) {
          return target == SagaState.COMPLETED || target == SagaState.PARTIALLY_APPLIED;
        }
        return target == SagaState.REPAYMENT_COMMITTED;
      case WITHDRAWAL_COMMITTED:
      case REPAYMENT_COMMITTED:
        return target == SagaState.COMPLETED
            || target == SagaState.PARTIALLY_APPLIED
            || target == SagaState.RECOVERY_REQUIRED;
      case COMPLETED:
      case PARTIALLY_APPLIED:
      case FAILED_NO_SIDE_EFFECT:
      case RECOVERY_REQUIRED:
        return false;
      default:
        return false;
    }
  }
}
