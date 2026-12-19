// 钱包 Saga 执行或恢复尝试的不可变结果，携带稳定结果分类、意图、恢复决策与机器可读诊断码。
// 不变量：诊断码为不超过 96 字符的可见 ASCII；面向用户文本由展示层解析，不得持久化于本结果。
// 工厂方法区分有意图、无意图、恢复、账本拒绝与恢复锁定保留账本错误码等场景；
// successful() 仅对 COMPLETED 与 PARTIALLY_APPLIED 返回真，作为终态判定契约。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;

/**
 * 一次钱包 saga 执行或恢复尝试的不可变结果。
 *
 * <p>稳定的执行结果与诊断码可安全用于测试和诊断。面向用户的文本必须 由展示层资源解析，而不是持久化在此结果中。
 */
public final class WalletSagaResult {
  /** 稳定的执行分类。 */
  private final WalletSagaOutcome outcome;

  /** 存在时的最新持久化或已尝试的意图。 */
  private final WalletIntent intent;

  /** 可选的加载时恢复分类。 */
  private final RecoveryDecision recoveryDecision;

  /** 可选的稳定机器可读诊断码。 */
  private final String diagnosticCode;

  /** 可选的确定性主账本拒绝码。 */
  private final LedgerErrorCode ledgerErrorCode;

  /** 当其他诊断为主诊断时保留的可选原始恢复触发原因。 */
  private final String recoveryReasonCode;

  /** 为已知意图创建结果。 */
  private WalletSagaResult(
      WalletSagaOutcome outcome,
      WalletIntent intent,
      RecoveryDecision recoveryDecision,
      String diagnosticCode,
      LedgerErrorCode ledgerErrorCode,
      String recoveryReasonCode) {
    this.outcome = Objects.requireNonNull(outcome, "outcome");
    this.intent = intent;
    this.recoveryDecision = recoveryDecision;
    this.diagnosticCode =
        WalletContractText.optionalIdentifier(diagnosticCode, "diagnosticCode", 96);
    this.ledgerErrorCode = ledgerErrorCode;
    this.recoveryReasonCode =
        WalletContractText.optionalIdentifier(recoveryReasonCode, "recoveryReasonCode", 96);
  }

  /**
   * 创建携带当前意图的结果。
   *
   * @param outcome 稳定的执行分类
   * @param intent 当前意图
   * @return 不可变结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public static WalletSagaResult withIntent(WalletSagaOutcome outcome, WalletIntent intent) {
    return new WalletSagaResult(
        outcome, Objects.requireNonNull(intent, "intent"), null, null, null, null);
  }

  /**
   * 在任何持久化意图存在之前创建错误结果。
   *
   * @param outcome 稳定的执行分类
   * @param diagnosticCode 稳定的机器可读诊断码
   * @return 不含意图的不可变结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public static WalletSagaResult withoutIntent(WalletSagaOutcome outcome, String diagnosticCode) {
    return new WalletSagaResult(
        outcome, null, null, Objects.requireNonNull(diagnosticCode, "diagnosticCode"), null, null);
  }

  /**
   * 创建携带当前意图的恢复分类结果。
   *
   * @param outcome 稳定的执行分类
   * @param intent 当前意图
   * @param recoveryDecision 确定性快照分类
   * @param diagnosticCode 稳定的机器可读诊断码
   * @return 不可变恢复结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public static WalletSagaResult recovery(
      WalletSagaOutcome outcome,
      WalletIntent intent,
      RecoveryDecision recoveryDecision,
      String diagnosticCode) {
    return new WalletSagaResult(
        outcome,
        Objects.requireNonNull(intent, "intent"),
        Objects.requireNonNull(recoveryDecision, "recoveryDecision"),
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
        null,
        null);
  }

  /**
   * 创建具有独立主诊断和触发诊断的恢复分类结果。
   *
   * @param outcome 稳定的执行分类
   * @param intent 当前意图
   * @param recoveryDecision 确定性快照分类
   * @param diagnosticCode 主稳定机器可读诊断
   * @param recoveryReasonCode 原始稳定恢复触发原因
   * @return 携带两个诊断的不可变恢复结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public static WalletSagaResult recoveryWithReason(
      WalletSagaOutcome outcome,
      WalletIntent intent,
      RecoveryDecision recoveryDecision,
      String diagnosticCode,
      String recoveryReasonCode) {
    return new WalletSagaResult(
        outcome,
        Objects.requireNonNull(intent, "intent"),
        Objects.requireNonNull(recoveryDecision, "recoveryDecision"),
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
        null,
        Objects.requireNonNull(recoveryReasonCode, "recoveryReasonCode"));
  }

  /**
   * 创建携带原始账本错误码的确定性账本拒绝结果。
   *
   * @param intent 恢复锁定的意图
   * @param ledgerErrorCode 原始确定性主账本错误
   * @return 不可变拒绝结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public static WalletSagaResult ledgerRejected(
      WalletIntent intent, LedgerErrorCode ledgerErrorCode) {
    return new WalletSagaResult(
        WalletSagaOutcome.LEDGER_REJECTED,
        Objects.requireNonNull(intent, "intent"),
        null,
        null,
        Objects.requireNonNull(ledgerErrorCode, "ledgerErrorCode"),
        null);
  }

  /**
   * 当已观察到拒绝但其锁定状态未能 持久化时，创建恢复锁定结果。
   *
   * @param intent 恢复锁定的已尝试意图
   * @param ledgerErrorCode 原始确定性主账本错误
   * @param diagnosticCode 稳定的恢复诊断码
   * @return 保留账本错误的不可变恢复结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public static WalletSagaResult recoveryWithLedgerError(
      WalletIntent intent, LedgerErrorCode ledgerErrorCode, String diagnosticCode) {
    return new WalletSagaResult(
        WalletSagaOutcome.RECOVERY_REQUIRED,
        Objects.requireNonNull(intent, "intent"),
        RecoveryDecision.RECOVERY_BLOCKED,
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
        Objects.requireNonNull(ledgerErrorCode, "ledgerErrorCode"),
        null);
  }

  /**
   * 返回稳定的执行分类。
   *
   * @return 执行结果
   */
  public WalletSagaOutcome outcome() {
    return outcome;
  }

  /**
   * 返回可用时的最新持久化或已尝试的意图。
   *
   * @return 可选意图
   */
  public Optional<WalletIntent> intent() {
    return Optional.ofNullable(intent);
  }

  /**
   * 返回可选的恢复分类。
   *
   * @return 可选恢复决策
   */
  public Optional<RecoveryDecision> recoveryDecision() {
    return Optional.ofNullable(recoveryDecision);
  }

  /**
   * 返回可选的稳定诊断码。
   *
   * @return 可选的可见 ASCII 诊断码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 返回可选的确定性主账本拒绝码。
   *
   * @return 当账本拒绝某事务时的原始账本错误码
   */
  public Optional<LedgerErrorCode> ledgerErrorCode() {
    return Optional.ofNullable(ledgerErrorCode);
  }

  /**
   * 当报告了不同的主诊断时返回原始恢复触发原因。
   *
   * @return 可选的稳定恢复原因码
   */
  public Optional<String> recoveryReasonCode() {
    return Optional.ofNullable(recoveryReasonCode);
  }

  /**
   * 测试本次尝试是否达到成功的终态。
   *
   * @return 对已完成或明确部分应用返回 {@code true}
   */
  public boolean successful() {
    return outcome == WalletSagaOutcome.COMPLETED || outcome == WalletSagaOutcome.PARTIALLY_APPLIED;
  }
}
