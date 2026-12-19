/*
 * 职责：完成不可变钱包意图的源到目标转换测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.REPAYMENT_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.WALLET_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaMode;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/** 完成不可变钱包意图的源到目标转换测试。 */
class WalletIntentStateTransitionTest {
  @ParameterizedTest(name = "{0}: {1} -> {2}")
  @MethodSource("transitionCases")
  void stateMatrixRejectsIllegalSkipsAndTerminalRollbacks(
      WalletSagaMode mode, SagaState source, SagaState target, boolean allowed) {
    WalletIntent intent = sourceForMode(source, mode);

    if (allowed) {
      WalletIntent transitioned =
          target == SagaState.RECOVERY_REQUIRED
              ? intent.withRecoveryRequired("matrix-test")
              : intent.withState(target);
      assertEquals(target, transitioned.state());
    } else {
      assertThrows(
          IllegalStateException.class,
          () -> {
            WalletIntent transitioned;
            if (target == SagaState.RECOVERY_REQUIRED) {
              transitioned = intent.withRecoveryRequired("matrix-test");
            } else {
              transitioned = intent.withState(target);
            }
            throw new AssertionError("Unexpected transition result state: " + transitioned.state());
          });
    }
  }

  @Test
  void ledgerRejectionEvidenceCannotEnterAnAlreadyTerminalIntent() {
    WalletIntent applied = sourceForMode(SagaState.WALLET_APPLIED, WalletSagaMode.DEPOSIT);
    WalletIntent recovery =
        applied.withLedgerRejection(LedgerErrorCode.NON_MONOTONIC_TICK, "wallet-ledger-rejected");

    assertEquals(SagaState.RECOVERY_REQUIRED, recovery.state());
    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, recovery.ledgerRejectionCode().get());
    assertEquals("wallet-ledger-rejected", recovery.recoveryDiagnosticCode().get());
    assertThrows(
        IllegalStateException.class,
        () -> {
          WalletIntent transitioned =
              recovery.withLedgerRejection(LedgerErrorCode.NON_MONOTONIC_TICK, "second-recovery");
          throw new AssertionError("Unexpected recovery state: " + transitioned.state());
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          WalletIntent transitioned =
              sourceForMode(SagaState.PREPARED, WalletSagaMode.DEPOSIT)
                  .withLedgerRejection(LedgerErrorCode.NON_MONOTONIC_TICK, "unobserved");
          throw new AssertionError("Unexpected recovery state: " + transitioned.state());
        });
  }

  private static Stream<Arguments> transitionCases() {
    Stream.Builder<Arguments> cases = Stream.builder();
    for (WalletSagaMode mode : WalletSagaMode.values()) {
      for (SagaState source : SagaState.values()) {
        if (!isValidSource(mode, source)) {
          continue;
        }
        for (SagaState target : SagaState.values()) {
          cases.add(Arguments.of(mode, source, target, isAllowed(source, target, mode)));
        }
      }
    }
    return cases.build();
  }

  private static boolean isAllowed(SagaState source, SagaState target, WalletSagaMode mode) {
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
        return mode == WalletSagaMode.DEPOSIT
            ? target == SagaState.COMPLETED || target == SagaState.PARTIALLY_APPLIED
            : target == SagaState.REPAYMENT_COMMITTED;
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
        throw new IllegalArgumentException("Unhandled source state: " + source);
    }
  }

  private static WalletIntent sourceForMode(SagaState state, WalletSagaMode mode) {
    WalletIntent prepared = prepared(mode);
    switch (state) {
      case PREPARED:
        return prepared;
      case WITHDRAWAL_DEBITED:
        return prepared.withState(SagaState.WITHDRAWAL_DEBITED);
      case WALLET_APPLIED:
        return prepared.withObservedDelta(credits(20L));
      case DEPOSIT_COMMITTED:
        return depositCommitted(prepared);
      case WITHDRAWAL_COMMITTED:
        return withdrawalCommitted(prepared);
      case REPAYMENT_COMMITTED:
        return repaymentCommitted(prepared);
      case COMPLETED:
        return committedForMode(prepared, mode).withState(SagaState.COMPLETED);
      case PARTIALLY_APPLIED:
        return committedForMode(prepared, mode).withState(SagaState.PARTIALLY_APPLIED);
      case FAILED_NO_SIDE_EFFECT:
        return prepared.withState(SagaState.FAILED_NO_SIDE_EFFECT);
      case RECOVERY_REQUIRED:
        return prepared.withRecoveryRequired("matrix-fixture");
      default:
        throw new IllegalArgumentException("Unhandled state: " + state);
    }
  }

  private static WalletIntent depositCommitted(WalletIntent prepared) {
    return prepared.withObservedDelta(credits(20L)).withState(SagaState.DEPOSIT_COMMITTED);
  }

  private static WalletIntent withdrawalCommitted(WalletIntent prepared) {
    return prepared.withObservedDelta(credits(20L)).withState(SagaState.WITHDRAWAL_COMMITTED);
  }

  private static WalletIntent repaymentCommitted(WalletIntent prepared) {
    return depositCommitted(prepared).withState(SagaState.REPAYMENT_COMMITTED);
  }

  private static WalletIntent committedForMode(WalletIntent prepared, WalletSagaMode mode) {
    if (mode == WalletSagaMode.DEPOSIT) {
      return depositCommitted(prepared);
    }
    if (mode == WalletSagaMode.WITHDRAW) {
      return withdrawalCommitted(prepared);
    }
    return repaymentCommitted(prepared);
  }

  private static WalletIntent prepared(WalletSagaMode mode) {
    WalletSnapshot snapshot = new WalletSnapshot(ACCOUNT_ID, credits(100L));
    WalletSagaCommand command;
    if (mode == WalletSagaMode.DEPOSIT) {
      command = WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    } else if (mode == WalletSagaMode.WITHDRAW) {
      command = WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    } else {
      command =
          WalletSagaCommand.repayLiabilities(
              WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(20L), 1L);
    }
    return WalletIntent.prepared(command, credits(20L), snapshot, Money.zero());
  }

  private static boolean isValidSource(WalletSagaMode mode, SagaState source) {
    if (mode == WalletSagaMode.WITHDRAW) {
      return source != SagaState.DEPOSIT_COMMITTED && source != SagaState.REPAYMENT_COMMITTED;
    }
    if (mode == WalletSagaMode.DEPOSIT) {
      return source != SagaState.REPAYMENT_COMMITTED
          && source != SagaState.WITHDRAWAL_COMMITTED
          && source != SagaState.WITHDRAWAL_DEBITED;
    }
    return source != SagaState.WITHDRAWAL_COMMITTED && source != SagaState.WITHDRAWAL_DEBITED;
  }
}
