// 单个账户冻结钱包 saga 的不可变只读恢复投影，由持久化意图加只读分类构造。
// 不变量：仅接受阻断账户的意图；RECOVERY_REQUIRED 状态必须分类为 RECOVERY_BLOCKED。
// automaticRecoveryAllowed 仅在非冻结、非已终结且 saga 未到终态时为真，供恢复编排判定是否自动续跑。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.Money;

/** 单个账户冻结钱包 saga 的不可变只读投影。 */
public final class WalletRecoveryStatusV1 {
  /** 用作恢复命令键的稳定钱包意图标识。 */
  private final String walletIntentId;

  /** 存款、取款或负债偿还方向。 */
  private final WalletSagaMode mode;

  /** 当前持久化 saga 状态。 */
  private final SagaState state;

  /** 原始请求的整笔贷记金额。 */
  private final Money requestedAmount;

  /** 预检选定的冻结正数钱包变动。 */
  private final Money expectedTransfer;

  /** 可选的冻结已观测钱包变动。 */
  private final Money observedTransfer;

  /** 基于钱包和账本证据的只读分类。 */
  private final RecoveryDecision recoveryDecision;

  /** 可选的稳定诊断代码。 */
  private final String diagnosticCode;

  /** 可选的原始确定性账本拒绝。 */
  private final LedgerErrorCode ledgerRejectionCode;

  private WalletRecoveryStatusV1(
      WalletIntent intent, RecoveryDecision recoveryDecision, String diagnosticCode) {
    WalletIntent checked = Objects.requireNonNull(intent, "intent");
    this.walletIntentId = checked.walletIntentId();
    this.mode = checked.mode();
    this.state = checked.state();
    this.requestedAmount = checked.requestedWalletDebit();
    this.expectedTransfer = checked.expectedTransfer();
    this.observedTransfer = checked.observedTransfer().orElse(null);
    this.recoveryDecision = Objects.requireNonNull(recoveryDecision, "recoveryDecision");
    this.diagnosticCode =
        WalletContractText.optionalIdentifier(diagnosticCode, "diagnosticCode", 96);
    this.ledgerRejectionCode = checked.ledgerRejectionCode().orElse(null);
  }

  /**
   * 由一个持久化意图和一个已完成的只读分类创建一个状态。
   *
   * @param intent 账户冻结持久化意图
   * @param recoveryDecision 非空的恢复分类
   * @return 不可变的恢复状态
   * @throws IllegalArgumentException 如果该意图已关闭，或该分类为 与持久化状态不一致
   */
  public static WalletRecoveryStatusV1 from(
      WalletIntent intent, RecoveryDecision recoveryDecision) {
    Objects.requireNonNull(intent, "intent");
    Objects.requireNonNull(recoveryDecision, "recoveryDecision");
    if (!intent.state().blocksAccount()) {
      throw new IllegalArgumentException(
          "wallet recovery status requires an account-blocking intent");
    }
    if (intent.state() == SagaState.RECOVERY_REQUIRED
        && recoveryDecision != RecoveryDecision.RECOVERY_BLOCKED) {
      throw new IllegalArgumentException("recovery-locked state must classify as blocked");
    }
    return new WalletRecoveryStatusV1(
        intent, recoveryDecision, intent.recoveryDiagnosticCode().orElse(null));
  }

  /**
   * 当恢复证据无法可靠读取时创建冻结状态。
   *
   * @param intent 账户冻结持久化意图
   * @param diagnosticCode 稳定的观测失败诊断
   * @return 不可变的冻结恢复状态
   * @throws IllegalArgumentException 如果该意图已关闭
   */
  public static WalletRecoveryStatusV1 observationFailed(
      WalletIntent intent, String diagnosticCode) {
    WalletIntent checked = Objects.requireNonNull(intent, "intent");
    if (!checked.state().blocksAccount()) {
      throw new IllegalArgumentException(
          "wallet recovery status requires an account-blocking intent");
    }
    return new WalletRecoveryStatusV1(checked, RecoveryDecision.RECOVERY_BLOCKED, diagnosticCode);
  }

  /**
   * 返回稳定的钱包意图标识。
   *
   * @return 持久化钱包意图标识
   */
  public String walletIntentId() {
    return walletIntentId;
  }

  /**
   * 返回钱包方向。
   *
   * @return 存款、取款或偿还模式
   */
  public WalletSagaMode mode() {
    return mode;
  }

  /**
   * 返回持久化 saga 状态。
   *
   * @return 当前钱包生命周期状态
   */
  public SagaState state() {
    return state;
  }

  /**
   * 返回原始请求金额。
   *
   * @return 请求的整笔贷记金额
   */
  public Money requestedAmount() {
    return requestedAmount;
  }

  /**
   * 返回冻结的预期转账。
   *
   * @return 正数预期钱包变动
   */
  public Money expectedTransfer() {
    return expectedTransfer;
  }

  /**
   * 返回可选的已观测转账。
   *
   * @return 持久化时的已观测正数钱包变动
   */
  public Optional<Money> observedTransfer() {
    return Optional.ofNullable(observedTransfer);
  }

  /**
   * 返回只读恢复分类。
   *
   * @return 由钱包和账本证据推导出的恢复决策
   */
  public RecoveryDecision recoveryDecision() {
    return recoveryDecision;
  }

  /**
   * 返回可选的稳定诊断。
   *
   * @return 保留时的稳定诊断
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 返回可选的确定性账本拒绝。
   *
   * @return 恢复锁保留时的原始账本错误
   */
  public Optional<LedgerErrorCode> ledgerRejectionCode() {
    return Optional.ofNullable(ledgerRejectionCode);
  }

  /**
   * 测试完全相同的钱包意图是否可以自动恢复执行。
   *
   * @return 仅对未完成且未冻结的恢复决策返回 {@code true}
   */
  public boolean automaticRecoveryAllowed() {
    return recoveryDecision != RecoveryDecision.RECOVERY_BLOCKED
        && recoveryDecision != RecoveryDecision.ALREADY_FINALIZED
        && !state.isTerminal();
  }
}
