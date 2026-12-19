/*
 * 职责：分阶段账本的候选隐形、屏蔽、重放、丢弃和并发测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitStatus;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStagingResult;
import org.sectorbourse.contracts.ledger.LedgerStagingStatus;
import org.sectorbourse.contracts.ledger.LedgerStagingToken;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 分阶段账本的候选隐形、屏蔽、重放、丢弃和并发测试。 */
class InMemoryLedgerStagingTest {
  /** 当前夹具保存生成。 */
  private static final GenerationId GENERATION = new GenerationId("0000000001");

  @Test
  void prepareBuildsPrivateCandidateWithoutChangingAnyPublicLedgerRead() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("staged", 1L, Money.ofCredits(25L));
    LedgerSnapshot before = ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID);
    AccountProjection projectionBefore = ledger.accountProjection(LedgerTestFixtures.ACCOUNT_ID);
    String hashBefore = ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID);

    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);

    assertEquals(LedgerStagingStatus.PREPARED, prepared.status());
    assertTrue(prepared.token().isPresent());
    assertEquals(1L, prepared.version().get().value());
    LedgerSnapshot after = ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID);
    assertEquals(before.transactionCount(), after.transactionCount());
    assertEquals(before.transactions(), after.transactions());
    assertEquals(projectionBefore.balances(), after.accountProjection().balances());
    assertEquals(hashBefore, ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID));
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    assertFalse(
        ledger
            .findByIdempotencyKey(LedgerTestFixtures.ACCOUNT_ID, transaction.idempotencyKey())
            .isPresent());
    assertEquals(
        LedgerPartitionVersion.ZERO, staging.currentVersion(LedgerTestFixtures.ACCOUNT_ID));
  }

  @Test
  void committedTransactionQueryReturnsOnlyTheExactOwnerAndIdentity() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("query-committed", 1L, Money.ofCredits(10L));
    LedgerStagingToken token =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO).token().get();

    assertFalse(
        staging
            .findCommittedTransaction(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    assertEquals(LedgerStagingStatus.COMMITTED, staging.commit(token).status());
    assertEquals(
        transaction,
        staging
            .findCommittedTransaction(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .get());
    assertFalse(
        staging.findCommittedTransaction("other-account", transaction.transactionId()).isPresent());
  }

  @Test
  void sameStagedPayloadReturnsTheSameTokenAndPreparedResult() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("same-payload", 1L, Money.ofCredits(10L));

    LedgerStagingResult first =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    LedgerStagingResult second =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);

    assertSame(first, second);
    assertEquals(first.token().get(), second.token().get());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void sameValueForgedTokenCannotCommitOrDiscardThePreparedCapability() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("token-commit", 1L, Money.ofCredits(10L));
    LedgerStagingToken token =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO).token().get();
    LedgerStagingToken forged = new LedgerStagingToken(token.value());

    LedgerStagingResult forgedCommit = staging.commit(forged);
    LedgerStagingResult forgedDiscard = staging.discard(forged);
    assertEquals(LedgerErrorCode.UNKNOWN_STAGING_TOKEN, forgedCommit.error().get().code());
    assertEquals(LedgerErrorCode.UNKNOWN_STAGING_TOKEN, forgedDiscard.error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());

    assertEquals(LedgerStagingStatus.COMMITTED, staging.commit(token).status());
    assertEquals(LedgerStagingStatus.REJECTED, staging.commit(forged).status());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void legitimateTokenStillDiscardsAfterSameValueForgeryIsRejected() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("token-discard", 1L, Money.ofCredits(10L));
    LedgerStagingToken token =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO).token().get();
    LedgerStagingToken forged = new LedgerStagingToken(token.value());

    assertEquals(
        LedgerErrorCode.UNKNOWN_STAGING_TOKEN, staging.discard(forged).error().get().code());
    assertEquals(LedgerStagingStatus.DISCARDED, staging.discard(token).status());
    assertEquals(LedgerErrorCode.STAGING_DISCARDED, staging.commit(token).error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void stagingRequiresTheExactLedgerBarrierAndCannotMixIndependentLedgers() {
    InMemoryLedgerService first =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerService second =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    MutationBarrierV1 unrelated = new ReentrantMutationBarrierV1();

    assertThrows(
        IllegalArgumentException.class,
        () -> new InMemoryLedgerStaging(first, GENERATION, unrelated));
    assertThrows(
        IllegalArgumentException.class,
        () -> new InMemoryLedgerStaging(first, GENERATION, second.mutationBarrier()));

    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(first, GENERATION, first.mutationBarrier());
    assertSame(first.mutationBarrier(), staging.mutationBarrier());
  }

  @Test
  void stagedTransactionIdentityCannotBeReusedByAnotherPayloadOrAccount() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction original =
        LedgerTestFixtures.cashFunding("owned-id", 1L, Money.ofCredits(10L));
    staging.prepare(original, GENERATION, LedgerPartitionVersion.ZERO);

    LedgerTransaction transactionConflict =
        LedgerTestFixtures.transactionForAccount(
            LedgerTestFixtures.ACCOUNT_ID,
            original.transactionId(),
            "different-idem",
            2L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));
    LedgerStagingResult conflict =
        staging.prepare(transactionConflict, GENERATION, LedgerPartitionVersion.ZERO);
    assertEquals(LedgerStagingStatus.REJECTED, conflict.status());
    assertEquals(LedgerErrorCode.TRANSACTION_ID_CONFLICT, conflict.error().get().code());

    LedgerTransaction accountConflict =
        LedgerTestFixtures.transactionForAccount(
            "other-account",
            original.transactionId(),
            "other-idem",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));
    LedgerStagingResult crossAccount =
        staging.prepare(accountConflict, GENERATION, LedgerPartitionVersion.ZERO);
    assertEquals(LedgerErrorCode.TRANSACTION_ID_CONFLICT, crossAccount.error().get().code());
  }

  @Test
  void stagedIdempotencyIdentityCannotBeReusedByAnotherTransaction() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction original = LedgerTestFixtures.cashFunding("first", 1L, Money.ofCredits(10L));
    staging.prepare(original, GENERATION, LedgerPartitionVersion.ZERO);
    LedgerTransaction conflict =
        LedgerTestFixtures.transaction(
            "second",
            original.idempotencyKey(),
            2L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));

    LedgerStagingResult result = staging.prepare(conflict, GENERATION, LedgerPartitionVersion.ZERO);

    assertEquals(LedgerStagingStatus.REJECTED, result.status());
    assertEquals(LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT, result.error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void directCommitCannotBypassAStagedGlobalIdentityReservation() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("reserved", 1L, Money.ofCredits(10L));
    staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);

    assertEquals(
        LedgerErrorCode.TRANSACTION_ID_CONFLICT, ledger.commit(transaction).error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void samePayloadPrepareWithStaleVersionAfterDirectCommitIsRejectedAndDiscarded() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("same-stale-version", 2L, Money.ofCredits(20L));
    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    ledger.commit(LedgerTestFixtures.cashFunding("intervening", 1L, Money.ofCredits(1L)));

    LedgerStagingResult stale =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);

    assertEquals(LedgerErrorCode.STAGING_VERSION_MISMATCH, stale.error().get().code());
    assertEquals(
        LedgerErrorCode.STAGING_DISCARDED,
        staging.commit(prepared.token().get()).error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void samePayloadPrepareWithNullVersionAfterDirectCommitIsRejectedAndDiscarded() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("same-null-version", 2L, Money.ofCredits(20L));
    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    ledger.commit(LedgerTestFixtures.cashFunding("intervening-null", 1L, Money.ofCredits(1L)));

    LedgerStagingResult stale = staging.prepare(transaction, GENERATION, null);

    assertEquals(LedgerErrorCode.STAGING_VERSION_MISMATCH, stale.error().get().code());
    assertEquals(
        LedgerErrorCode.STAGING_DISCARDED,
        staging.commit(prepared.token().get()).error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void samePayloadPrepareRejectsStoredCandidateVersionThatIsBehindCurrentLedger() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("stored-stale-version", 2L, Money.ofCredits(20L));
    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    ledger.commit(LedgerTestFixtures.cashFunding("stored-stale-advance", 1L, Money.ofCredits(1L)));

    LedgerStagingResult stale =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.of(1L));

    assertEquals(LedgerErrorCode.STAGING_STALE, stale.error().get().code());
    assertEquals(
        LedgerErrorCode.STAGING_DISCARDED,
        staging.commit(prepared.token().get()).error().get().code());
  }

  @Test
  void directCommitPreservesNonMonotonicTickBeforeStagedIdentityConflict() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    ledger.commit(LedgerTestFixtures.cashFunding("latest-tick", 10L, Money.ofCredits(100L)));
    LedgerTransaction reserved =
        LedgerTestFixtures.cashFunding("reserved-tick", 20L, Money.ofCredits(20L));
    staging.prepare(reserved, GENERATION, LedgerPartitionVersion.of(1L));
    LedgerTransaction staleTick =
        LedgerTestFixtures.transactionForAccount(
            LedgerTestFixtures.ACCOUNT_ID,
            reserved.transactionId(),
            "different-idem",
            5L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(1L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L)));

    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, ledger.commit(staleTick).error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void directCommitPreservesNegativeCashBeforeStagedIdentityConflict() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction reserved =
        LedgerTestFixtures.cashFunding("reserved-cash", 1L, Money.ofCredits(20L));
    staging.prepare(reserved, GENERATION, LedgerPartitionVersion.ZERO);
    LedgerTransaction negativeCash =
        LedgerTestFixtures.transactionForAccount(
            LedgerTestFixtures.ACCOUNT_ID,
            reserved.transactionId(),
            "different-idem",
            1L,
            LedgerTransactionKind.WITHDRAWAL,
            LedgerPosting.debit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L)),
            LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(1L)));

    assertEquals(
        LedgerErrorCode.NEGATIVE_CASH_SUBACCOUNT, ledger.commit(negativeCash).error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void prepareRejectsStaleGenerationAndVersionBeforePublishing() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("fenced", 1L, Money.ofCredits(10L));

    LedgerStagingResult generationMismatch =
        staging.prepare(transaction, new GenerationId("0000000002"), LedgerPartitionVersion.ZERO);
    assertEquals(
        LedgerErrorCode.STAGING_GENERATION_MISMATCH, generationMismatch.error().get().code());
    LedgerStagingResult versionMismatch =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.of(1L));
    assertEquals(LedgerErrorCode.STAGING_VERSION_MISMATCH, versionMismatch.error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void commitRepublishesOnlyOnceAndReturnsTheOriginalResult() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("commit-once", 1L, Money.ofCredits(30L));
    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);

    LedgerStagingResult first = staging.commit(prepared.token().get());
    LedgerStagingResult second = staging.commit(prepared.token().get());

    assertEquals(LedgerStagingStatus.COMMITTED, first.status());
    assertSame(first, second);
    assertEquals(LedgerCommitStatus.COMMITTED, first.commitResult().get().status());
    assertEquals(
        LedgerPartitionVersion.of(1L), staging.currentVersion(LedgerTestFixtures.ACCOUNT_ID));
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    assertSame(
        transaction,
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .get());
  }

  @Test
  void prepareAfterCommitReturnsReplayAndStagingDiscardAfterCommitIsNoOp() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("committed-replay", 1L, Money.ofCredits(30L));
    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    LedgerStagingResult committed = staging.commit(prepared.token().get());

    LedgerStagingResult replay =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.of(1L));
    LedgerStagingResult discardAfterCommit = staging.discard(prepared.token().get());

    assertEquals(LedgerStagingStatus.REPLAYED, replay.status());
    assertFalse(replay.token().isPresent());
    assertEquals(LedgerCommitStatus.IDEMPOTENT_REPLAY, replay.commitResult().get().status());
    assertSame(committed, discardAfterCommit);
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void discardIsIdempotentAndCommitAfterDiscardIsRejected() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("discarded", 1L, Money.ofCredits(10L));
    LedgerStagingResult prepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    LedgerStagingToken token = prepared.token().get();

    LedgerStagingResult firstDiscard = staging.discard(token);
    LedgerStagingResult secondDiscard = staging.discard(token);
    LedgerStagingResult commit = staging.commit(token);

    assertSame(firstDiscard, secondDiscard);
    assertEquals(LedgerStagingStatus.DISCARDED, firstDiscard.status());
    assertEquals(LedgerErrorCode.STAGING_DISCARDED, commit.error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    LedgerStagingResult reprepared =
        staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
    assertEquals(LedgerStagingStatus.PREPARED, reprepared.status());
    assertFalse(reprepared.token().get().equals(token));
  }

  @Test
  void unknownTokenCommitAndDiscardAreStableRejections() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerStagingToken unknown = new LedgerStagingToken("unknown-token");

    assertEquals(
        LedgerErrorCode.UNKNOWN_STAGING_TOKEN, staging.commit(unknown).error().get().code());
    assertEquals(
        LedgerErrorCode.UNKNOWN_STAGING_TOKEN, staging.discard(unknown).error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void commitRechecksLiveGenerationAndVersionFences() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    AtomicReference<GenerationId> generation = new AtomicReference<GenerationId>(GENERATION);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, generation::get, ledger.mutationBarrier());
    LedgerTransaction generationFenced =
        LedgerTestFixtures.cashFunding("generation-fenced", 1L, Money.ofCredits(10L));
    LedgerStagingResult generationPrepared =
        staging.prepare(generationFenced, GENERATION, LedgerPartitionVersion.ZERO);
    generation.set(new GenerationId("0000000002"));

    LedgerStagingResult generationResult = staging.commit(generationPrepared.token().get());
    assertEquals(
        LedgerErrorCode.STAGING_GENERATION_MISMATCH, generationResult.error().get().code());

    generation.set(new GenerationId("0000000003"));
    InMemoryLedgerStaging currentStaging =
        new InMemoryLedgerStaging(ledger, generation.get(), ledger.mutationBarrier());
    LedgerTransaction versionFenced =
        LedgerTestFixtures.cashFunding("version-fenced", 2L, Money.ofCredits(10L));
    LedgerStagingResult versionPrepared =
        currentStaging.prepare(versionFenced, generation.get(), LedgerPartitionVersion.ZERO);
    ledger.commit(LedgerTestFixtures.cashFunding("intervening", 1L, Money.ofCredits(1L)));

    LedgerStagingResult versionResult = currentStaging.commit(versionPrepared.token().get());
    assertEquals(LedgerErrorCode.STAGING_VERSION_MISMATCH, versionResult.error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void concurrentPrepareReturnsOneTokenAndConcurrentCommitPublishesOnce() throws Exception {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("concurrent", 1L, Money.ofCredits(40L));
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      PreparedPair pair = prepareConcurrently(executor, staging, transaction);
      assertEquals(pair.left.token().get(), pair.right.token().get());

      LedgerStagingResult first =
          executor.submit(() -> staging.commit(pair.left.token().get())).get(5L, TimeUnit.SECONDS);
      LedgerStagingResult second =
          executor.submit(() -> staging.commit(pair.right.token().get())).get(5L, TimeUnit.SECONDS);

      assertSame(first, second);
      assertEquals(LedgerStagingStatus.COMMITTED, first.status());
      assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void stagingResultFactoriesRejectImpossibleStatusPayloads() {
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("result-contract", 1L, Money.ofCredits(1L));
    LedgerStagingToken token = new LedgerStagingToken("token");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            LedgerStagingResult.committed(
                token,
                org.sectorbourse.contracts.ledger.LedgerCommitResult.replayed(transaction),
                LedgerPartitionVersion.ZERO));
    assertThrows(NullPointerException.class, () -> LedgerStagingResult.prepared(token, null));
  }

  @Test
  void terminalCommitDiscardAndStalePathsReleasePreparedCandidateReferences() throws Exception {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GENERATION, ledger.mutationBarrier());
    LedgerStagingResult committed =
        staging.prepare(
            LedgerTestFixtures.cashFunding("compact-commit", 1L, Money.ofCredits(10L)),
            GENERATION,
            LedgerPartitionVersion.ZERO);
    staging.commit(committed.token().get());
    assertCandidateCompacted(ledger, committed.token().get());

    LedgerStagingResult discarded =
        staging.prepare(
            LedgerTestFixtures.cashFunding("compact-discard", 2L, Money.ofCredits(10L)),
            GENERATION,
            LedgerPartitionVersion.of(1L));
    staging.discard(discarded.token().get());
    assertCandidateCompacted(ledger, discarded.token().get());

    LedgerTransaction staleTransaction =
        LedgerTestFixtures.cashFunding("compact-stale", 3L, Money.ofCredits(10L));
    LedgerStagingResult staleCandidate =
        staging.prepare(staleTransaction, GENERATION, LedgerPartitionVersion.of(1L));
    ledger.commit(LedgerTestFixtures.cashFunding("compact-advance", 2L, Money.ofCredits(1L)));
    staging.prepare(staleTransaction, GENERATION, LedgerPartitionVersion.of(1L));
    assertCandidateCompacted(ledger, staleCandidate.token().get());
  }

  /** 从同一起始障碍进行两次准备。 */
  private static PreparedPair prepareConcurrently(
      ExecutorService executor, InMemoryLedgerStaging staging, LedgerTransaction transaction)
      throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    Future<LedgerStagingResult> left =
        executor.submit(
            () -> {
              ready.countDown();
              start.await();
              return staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
            });
    Future<LedgerStagingResult> right =
        executor.submit(
            () -> {
              ready.countDown();
              start.await();
              return staging.prepare(transaction, GENERATION, LedgerPartitionVersion.ZERO);
            });
    assertTrue(ready.await(5L, TimeUnit.SECONDS));
    start.countDown();
    return new PreparedPair(left.get(5L, TimeUnit.SECONDS), right.get(5L, TimeUnit.SECONDS));
  }

  /** 验证终端暂存逻辑删除不再引用准备好的索引。 */
  private static void assertCandidateCompacted(
      InMemoryLedgerService ledger, LedgerStagingToken token) throws Exception {
    Field stagingField = InMemoryLedgerService.class.getDeclaredField("stagingByToken");
    stagingField.setAccessible(true);
    Map<?, ?> candidates = (Map<?, ?>) stagingField.get(ledger);
    Object candidate = candidates.get(token.value());
    for (String fieldName :
        new String[] {
          "transaction", "expectedGeneration", "expectedVersion", "candidate", "preparedResult"
        }) {
      Field field = candidate.getClass().getDeclaredField(fieldName);
      field.setAccessible(true);
      assertNull(field.get(candidate), fieldName);
    }
  }

  /** 并发调用者返回两个准备好的结果。 */
  private static final class PreparedPair {
    /** 第一个准备好的结果。 */
    private final LedgerStagingResult left;

    /** 第二个准备的结果。 */
    private final LedgerStagingResult right;

    /** 存储两个结果而不声明执行顺序。 */
    private PreparedPair(LedgerStagingResult left, LedgerStagingResult right) {
      this.left = left;
      this.right = right;
    }
  }
}
