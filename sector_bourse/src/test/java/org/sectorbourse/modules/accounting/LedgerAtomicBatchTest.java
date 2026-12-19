/*
 * 职责：针对内存账本的原子批处理、回滚和屏障干预测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitStatusV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 针对内存账本的原子批处理、回滚和屏障干预测试。 */
class LedgerAtomicBatchTest {
  /** 夹具一代。 */
  private static final GenerationId GENERATION = new GenerationId("0000000001");

  @Test
  void callbackFailureRestoresTheLedgerAndIdempotentRollbackRuns() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("atomic-callback-fail", 1L, Money.ofCredits(10L));
    AtomicBoolean rolledBack = new AtomicBoolean();

    LedgerAtomicCommitResultV1 result =
        ledger.executeAtomicBatch(
            requests(transaction),
            GENERATION,
            new TestPublication(
                () -> {
                  throw new IllegalStateException("fail after ledger tentative publication");
                },
                () -> rolledBack.set(true)));

    assertEquals(LedgerAtomicCommitStatusV1.REJECTED, result.status());
    assertTrue(rolledBack.get());
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void rollbackFailureReturnsRecoveryEvidence() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("atomic-rollback-fail", 1L, Money.ofCredits(10L));
    AtomicBoolean ownerChanged = new AtomicBoolean();

    LedgerAtomicCommitResultV1 result =
        ledger.executeAtomicBatch(
            requests(transaction),
            GENERATION,
            new TestPublication(
                () -> {
                  ownerChanged.set(true);
                  throw new IllegalStateException("publication interrupted");
                },
                () -> {
                  throw new IllegalStateException("cleanup interrupted");
                }));

    assertEquals(LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED, result.status());
    assertTrue(ownerChanged.get());
    assertTrue(result.recoveryEvidence().isPresent());
    assertTrue(result.recoveryEvidence().get().contains("publication=rollback-failed"));
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void nestedLedgerMutationsAreStructuredRejectionsAndOuterPublicationFails() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("atomic-intervene", 1L, Money.ofCredits(10L));
    LedgerTransaction intervening =
        LedgerTestFixtures.cashFunding("atomic-intervening", 1L, Money.ofCredits(1L));
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerCommitResult> nestedCommit =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerCommitResult>();
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult> nestedPrepare =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult>();
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult> nestedCommitStaged =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult>();
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult> nestedDiscard =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult>();
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult> nestedTentative =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult>();
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult> nestedFinalize =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult>();
    AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult> nestedRollback =
        new AtomicReference<org.sectorbourse.contracts.ledger.LedgerStagingResult>();
    AtomicReference<LedgerAtomicCommitResultV1> nestedAtomic =
        new AtomicReference<LedgerAtomicCommitResultV1>();

    LedgerAtomicCommitResultV1 result =
        ledger.executeAtomicBatch(
            requests(transaction),
            GENERATION,
            new TestPublication(
                () -> {
                  nestedCommit.set(ledger.commit(intervening));
                  nestedPrepare.set(
                      ledger.prepareStaged(
                          intervening, GENERATION, GENERATION, LedgerPartitionVersion.ZERO));
                  nestedCommitStaged.set(
                      ledger.commitStaged(
                          new org.sectorbourse.contracts.ledger.LedgerStagingToken("nested"),
                          GENERATION));
                  nestedDiscard.set(
                      ledger.discardStaged(
                          new org.sectorbourse.contracts.ledger.LedgerStagingToken("nested")));
                  nestedTentative.set(
                      ledger.commitStagedTentative(
                          new org.sectorbourse.contracts.ledger.LedgerStagingToken("nested"),
                          GENERATION));
                  nestedFinalize.set(
                      ledger.finalizeStagedTentative(
                          new org.sectorbourse.contracts.ledger.LedgerStagingToken("nested")));
                  nestedRollback.set(
                      ledger.rollbackStagedTentative(
                          new org.sectorbourse.contracts.ledger.LedgerStagingToken("nested")));
                  nestedAtomic.set(
                      ledger.executeAtomicBatch(
                          requests(intervening),
                          GENERATION,
                          new TestPublication(
                              LedgerAtomicBatchTest::noOp, LedgerAtomicBatchTest::noOp)));
                },
                LedgerAtomicBatchTest::noOp));

    assertEquals(LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED, result.status());
    assertTrue(result.recoveryEvidence().orElse("").contains("nested-ledger-operation"));
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedCommit.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedPrepare.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedCommitStaged.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedDiscard.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedTentative.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedFinalize.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedRollback.get().error().get().code());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        nestedAtomic.get().error().get().code());
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, intervening.transactionId())
            .isPresent());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void nestedCommitThenCallbackFailureLeavesNoTransactionVisible() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("atomic-reentrant-throw", 1L, Money.ofCredits(10L));
    LedgerTransaction nested =
        LedgerTestFixtures.cashFunding("atomic-reentrant-nested", 1L, Money.ofCredits(1L));

    LedgerAtomicCommitResultV1 result =
        ledger.executeAtomicBatch(
            requests(transaction),
            GENERATION,
            new TestPublication(
                () -> {
                  ledger.commit(nested);
                  throw new IllegalStateException("after nested commit");
                },
                LedgerAtomicBatchTest::noOp));

    assertEquals(LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED, result.status());
    assertTrue(result.recoveryEvidence().orElse("").contains("nested-ledger-operation"));
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, nested.transactionId())
            .isPresent());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void aSecondThreadCannotCommitBetweenAtomicBatchPublicationAndFinalization() throws Exception {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("atomic-hold", 1L, Money.ofCredits(10L));
    LedgerTransaction second =
        LedgerTestFixtures.cashFunding("atomic-second", 1L, Money.ofCredits(1L));
    CountDownLatch callbackEntered = new CountDownLatch(1);
    CountDownLatch releaseCallback = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<LedgerAtomicCommitResultV1> atomic =
          executor.submit(
              () ->
                  ledger.executeAtomicBatch(
                      requests(transaction),
                      GENERATION,
                      new TestPublication(
                          () -> {
                            callbackEntered.countDown();
                            await(releaseCallback);
                          },
                          LedgerAtomicBatchTest::noOp)));
      assertTrue(callbackEntered.await(5L, TimeUnit.SECONDS));
      Future<?> blocked =
          executor.submit(
              () -> {
                ledger.commit(second);
                return null;
              });
      Thread.sleep(50L);
      assertFalse(blocked.isDone());
      releaseCallback.countDown();
      assertEquals(LedgerAtomicCommitStatusV1.COMMITTED, atomic.get(5L, TimeUnit.SECONDS).status());
      blocked.get(5L, TimeUnit.SECONDS);
      assertEquals(2, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void repeatedRollbackOfTheSameTentativeCandidateIsIdempotent() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("rollback-idempotent", 1L, Money.ofCredits(10L));
    org.sectorbourse.contracts.ledger.LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    org.sectorbourse.contracts.ledger.LedgerStagingToken token = prepared.token().get();
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerStagingStatus.COMMITTED,
        ledger.commitStagedTentative(token, GENERATION).status());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerStagingStatus.DISCARDED,
        ledger.rollbackStagedTentative(token).status());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerStagingStatus.DISCARDED,
        ledger.rollbackStagedTentative(token).status());
    assertEquals(
        org.sectorbourse.contracts.ledger.LedgerErrorCode.STAGING_DISCARDED,
        ledger.commitStagedTentative(token, GENERATION).error().get().code());
  }

  private static java.util.List<LedgerAtomicTransactionRequestV1> requests(
      LedgerTransaction transaction) {
    return Arrays.asList(
        new LedgerAtomicTransactionRequestV1(transaction, GENERATION, LedgerPartitionVersion.ZERO));
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(5L, TimeUnit.SECONDS)) {
        throw new IllegalStateException("timed out");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(exception);
    }
  }

  /** 成功回调测试的无操作回滚操作。 */
  private static void noOp() {
    return;
  }

  /** 命名发布回调使测试 lambda 远离匿名内部类。 */
  private static final class TestPublication implements LedgerAtomicPublicationV1 {
    /** 回调发布动作。 */
    private final Runnable publishAction;

    /** 回调回滚动作。 */
    private final Runnable rollbackAction;

    /** 创建一个测试回调。 */
    private TestPublication(Runnable publishAction, Runnable rollbackAction) {
      this.publishAction = publishAction;
      this.rollbackAction = rollbackAction;
    }

    /** {@inheritDoc} */
    @Override
    public void publish() {
      publishAction.run();
    }

    /** {@inheritDoc} */
    @Override
    public void rollback() {
      rollbackAction.run();
    }
  }
}
