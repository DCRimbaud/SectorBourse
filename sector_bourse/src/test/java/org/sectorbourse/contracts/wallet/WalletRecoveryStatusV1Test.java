// 验证未入账存款投影为可恢复状态，期望转账金额与请求金额一致且允许自动恢复。
// 锁定观测失败时故障关闭语义：恢复被阻断并携带诊断码，绝不自动放行。
// 验证终态意图不能被投影为待恢复工作，构造时必须以非法参数异常拒绝。
// 区分快照的空工作集与证据不可读两种情形，后者必须禁止正常钱包操作。

package org.sectorbourse.contracts.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;

/** 只读钱包恢复投影测试。 */
class WalletRecoveryStatusV1Test {
  @Test
  void notAppliedDepositProjectsRecoverableStatus() {
    WalletIntent intent = preparedDeposit();

    WalletRecoveryStatusV1 status =
        WalletRecoveryStatusV1.from(intent, RecoveryDecision.NOT_APPLIED);

    assertEquals(intent.walletIntentId(), status.walletIntentId());
    assertEquals(WalletSagaMode.DEPOSIT, status.mode());
    assertEquals(SagaState.PREPARED, status.state());
    assertEquals(Money.ofCredits(20L), status.requestedAmount());
    assertEquals(Money.ofCredits(20L), status.expectedTransfer());
    assertFalse(status.observedTransfer().isPresent());
    assertEquals(RecoveryDecision.NOT_APPLIED, status.recoveryDecision());
    assertTrue(status.automaticRecoveryAllowed());
  }

  @Test
  void blockedObservationFailsClosed() {
    WalletIntent intent = preparedDeposit();

    WalletRecoveryStatusV1 status =
        WalletRecoveryStatusV1.observationFailed(intent, "wallet-recovery-observation-failed");

    assertEquals(RecoveryDecision.RECOVERY_BLOCKED, status.recoveryDecision());
    assertEquals("wallet-recovery-observation-failed", status.diagnosticCode().get());
    assertFalse(status.automaticRecoveryAllowed());
  }

  @Test
  void closedIntentCannotBeProjectedAsRecoveryWork() {
    WalletIntent prepared = preparedDeposit();
    WalletIntent completed =
        prepared.withObservedDelta(Money.ofCredits(20L)).withState(SagaState.DEPOSIT_COMMITTED);
    WalletIntent terminal = completed.withState(SagaState.COMPLETED);

    assertThrows(
        IllegalArgumentException.class,
        () -> WalletRecoveryStatusV1.from(terminal, RecoveryDecision.ALREADY_FINALIZED));
  }

  @Test
  void snapshotDistinguishesNoWorkFromUnreadableEvidence() {
    WalletRecoverySnapshotV1 empty =
        WalletRecoverySnapshotV1.available(
            java.util.Collections.<WalletRecoveryStatusV1>emptyList());
    WalletRecoverySnapshotV1 unavailable =
        WalletRecoverySnapshotV1.unavailable("wallet-journal-unavailable");

    assertTrue(empty.available());
    assertTrue(empty.statuses().isEmpty());
    assertTrue(empty.normalWalletOperationsAllowed());
    assertFalse(unavailable.available());
    assertFalse(unavailable.normalWalletOperationsAllowed());
    assertEquals("wallet-journal-unavailable", unavailable.diagnosticCode().get());
  }

  private static WalletIntent preparedDeposit() {
    WalletSagaCommand command =
        WalletSagaCommand.deposit("wallet-recovery-status", "player", Money.ofCredits(20L), 1L);
    return WalletIntent.prepared(
        command,
        Money.ofCredits(20L),
        new WalletSnapshot("player", Money.ofCredits(100L)),
        Money.zero());
  }
}
