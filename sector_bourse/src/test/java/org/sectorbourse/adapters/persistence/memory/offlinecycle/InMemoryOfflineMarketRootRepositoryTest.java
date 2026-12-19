/*
 * 测试职责：验证单 offline root 的发布、replay、fence、容量和并发补偿。
 * 边界：只使用丢弃式内存图；不生成 genesis/history，也不访问游戏存档。
 */
package org.sectorbourse.adapters.persistence.memory.offlinecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;

/** root repository 的发布、replay、fencing、容量与并发可执行测试。 */
class InMemoryOfflineMarketRootRepositoryTest {
  @Test
  void emptyRepositoryLoadsWithoutAGenesisRoot() {
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();

    assertFalse(repository.load().isPresent());
  }

  @Test
  void firstPublishCommitsAndLoadObservesTheSameRoot() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();

    OfflineMarketRootPublishResultV1 result = repository.publish(fixtures.base().request());

    assertCommitted(result, fixtures.base().receipt());
    assertSame(fixtures.base().root(), repository.load().get());
  }

  @Test
  void sameRequestReplaysTheOriginalReceiptWithoutAdvancingTheRoot() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();
    repository.publish(fixtures.base().request());

    OfflineMarketRootPublishResultV1 replay = repository.publish(fixtures.base().request());

    assertReplayed(replay, fixtures.base().receipt());
    assertSame(fixtures.base().root(), repository.load().get());
  }

  @Test
  void businessConflictTakesPriorityOverOtherIdentityMismatches() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = committedRepository(fixtures);
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidateForRoot(
            fixtures.base().root(),
            hash('3'),
            hash('4'),
            fixtures.base().entry().businessInputKeyHash().get(),
            hash('4'));

    OfflineMarketRootPublishResultV1 result =
        repository.publish(fixtures.request(candidate.candidate, 0L, currentRootHash(fixtures)));

    assertRejected(result, OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT);
    assertSame(fixtures.base().root(), repository.load().get());
  }

  @Test
  void requestKeyConflictIsResolvedBeforeCommitIdentityAndExpectedRoot() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = committedRepository(fixtures);
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidateForRoot(
            fixtures.base().root(),
            fixtures.base().entry().requestKeyHash(),
            hash('6'),
            hash('7'),
            hash('6'));

    OfflineMarketRootPublishResultV1 result =
        repository.publish(fixtures.request(candidate.candidate, 0L, currentRootHash(fixtures)));

    assertRejected(result, OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT);
    assertSame(fixtures.base().root(), repository.load().get());
  }

  @Test
  void nonDerivedCommitIdIsRejectedBeforeIdentityResolution() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = committedRepository(fixtures);
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidateWithCommitId(hash('8'), hash('9'), hash('a'), hash('b'), hash('a'));

    OfflineMarketRootPublishResultV1 result =
        repository.publish(fixtures.request(candidate.candidate, -1L, Optional.<HashRefV1>empty()));

    assertRejected(result, OfflineMarketReasonCodeV1.PUBLISH_EXPECTATION_MISMATCH);
    assertSame(fixtures.base().root(), repository.load().get());
  }

  @Test
  void staleSequenceAndHashUseDistinctFencingRejections() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = committedRepository(fixtures);
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidate(hash('c'), hash('d'), hash('e'), hash('d'));

    OfflineMarketRootPublishResultV1 staleSequence =
        repository.publish(fixtures.request(candidate.candidate, -1L, Optional.<HashRefV1>empty()));
    HashRefV1 wrongRootHash = new HashRefV1(hash('f').value());
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph wrongHashCandidate =
        fixtures.candidateForCommitFence(
            0L, Optional.of(wrongRootHash), hash('1'), hash('2'), hash('3'), hash('2'));
    OfflineMarketRootPublishResultV1 staleHash =
        repository.publish(
            fixtures.request(wrongHashCandidate.candidate, 0L, Optional.of(wrongRootHash)));

    assertRejected(staleSequence, OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT);
    assertRejected(staleHash, OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT);
    assertSame(fixtures.base().root(), repository.load().get());
  }

  @Test
  void firstPublishRejectsANonEmptySequenceFence() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();
    HashRefV1 wrongRootHash = new HashRefV1(hash('1').value());
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidateForCommitFence(
            0L, Optional.of(wrongRootHash), hash('2'), hash('3'), hash('4'), hash('3'));
    OfflineMarketRootPublishRequestV1 wrongFirstFence =
        fixtures.request(candidate.candidate, 0L, Optional.of(wrongRootHash));

    OfflineMarketRootPublishResultV1 result = repository.publish(wrongFirstFence);

    assertRejected(result, OfflineMarketReasonCodeV1.EXPECTED_ROOT_SEQUENCE_CONFLICT);
    assertFalse(repository.load().isPresent());
  }

  @Test
  void capacityPriorityRejectsObjectLocalCandidateWithoutClaimingFullDagValidity() {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    OfflineMarketRootV1 fullRoot = fixtures.fullCapacityRoot();
    InMemoryOfflineMarketRootRepository repository =
        new InMemoryOfflineMarketRootRepository(fullRoot);
    Optional<HashRefV1> fullRootHash = Optional.of(new HashRefV1(fullRoot.rootHash().value()));
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidateForCommitFence(
            fullRoot.rootSequence(), fullRootHash, hash('2'), hash('3'), hash('4'), hash('3'));

    // 对象本地哈希均通过，但该合成候选故意不构成 root1 DAG。
    OfflineMarketRootPublishResultV1 result =
        repository.publish(
            fixtures.request(candidate.candidate, fullRoot.rootSequence(), fullRootHash));

    assertRejected(result, OfflineMarketReasonCodeV1.IDEMPOTENCY_CAPACITY_EXHAUSTED);
    assertSame(fullRoot, repository.load().get());
  }

  @Test
  void concurrentFirstPublishHasOneWinnerAndOneStaleLoser() throws Exception {
    final OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    final InMemoryOfflineMarketRootRepository repository =
        new InMemoryOfflineMarketRootRepository();
    final OfflineMarketRootRepositoryTestFixtures.CandidateGraph first =
        fixtures.candidate(hash('3'), hash('4'), hash('5'), hash('4'));
    final OfflineMarketRootRepositoryTestFixtures.CandidateGraph second =
        fixtures.candidate(hash('7'), hash('8'), hash('9'), hash('8'));
    final OfflineMarketRootPublishRequestV1 firstRequest =
        fixtures.request(first.candidate, -1L, Optional.<HashRefV1>empty());
    final OfflineMarketRootPublishRequestV1 secondRequest =
        fixtures.request(second.candidate, -1L, Optional.<HashRefV1>empty());

    assertConcurrentPublication(repository, first.root, second.root, firstRequest, secondRequest);
  }

  @Test
  void concurrentPublishFromNonEmptyRootHasOneWinnerAndOneStaleLoser() throws Exception {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = committedRepository(fixtures);
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph first =
        fixtures.candidateForRoot(
            fixtures.base().root(), hash('2'), hash('3'), hash('4'), hash('3'));
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph second =
        fixtures.candidateForRoot(
            fixtures.base().root(), hash('5'), hash('6'), hash('7'), hash('6'));
    Optional<HashRefV1> rootZeroHash = currentRootHash(fixtures);
    OfflineMarketRootPublishRequestV1 firstRequest =
        fixtures.request(first.candidate, 0L, rootZeroHash);
    OfflineMarketRootPublishRequestV1 secondRequest =
        fixtures.request(second.candidate, 0L, rootZeroHash);

    assertConcurrentPublication(repository, first.root, second.root, firstRequest, secondRequest);
  }

  private static void assertConcurrentPublication(
      InMemoryOfflineMarketRootRepository repository,
      OfflineMarketRootV1 firstRoot,
      OfflineMarketRootV1 secondRoot,
      OfflineMarketRootPublishRequestV1 firstRequest,
      OfflineMarketRootPublishRequestV1 secondRequest)
      throws Exception {
    final CountDownLatch ready = new CountDownLatch(2);
    final CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<PublishedAttempt> firstFuture =
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                return publishAndLoad(repository, firstRequest);
              });
      Future<PublishedAttempt> secondFuture =
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                return publishAndLoad(repository, secondRequest);
              });
      assertTrue(ready.await(5L, TimeUnit.SECONDS));
      start.countDown();
      PublishedAttempt firstAttempt = firstFuture.get(10L, TimeUnit.SECONDS);
      PublishedAttempt secondAttempt = secondFuture.get(10L, TimeUnit.SECONDS);
      List<PublishedAttempt> attempts = Arrays.asList(firstAttempt, secondAttempt);

      int committedCount = 0;
      int staleCount = 0;
      OfflineMarketRootV1 committedRoot = null;
      for (int index = 0; index < attempts.size(); index++) {
        PublishedAttempt attempt = attempts.get(index);
        OfflineMarketRootPublishResultV1 result = attempt.result;
        if (result.status() == OfflineMarketRootPublishStatusV1.COMMITTED) {
          committedCount++;
          committedRoot = index == 0 ? firstRoot : secondRoot;
        }
      }
      for (PublishedAttempt attempt : attempts) {
        OfflineMarketRootPublishResultV1 result = attempt.result;
        if (result.status() == OfflineMarketRootPublishStatusV1.REJECTED) {
          assertEquals(OfflineMarketRootPublishStatusV1.REJECTED, result.status());
          assertEquals(OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT, result.reasonCode().get());
          assertFalse(result.receipt().isPresent());
          staleCount++;
        }
        assertSame(committedRoot, attempt.observedRoot);
      }
      assertEquals(1, committedCount);
      assertEquals(1, staleCount);
      assertSame(committedRoot, repository.load().get());
    } finally {
      executor.shutdownNow();
    }
  }

  private static PublishedAttempt publishAndLoad(
      InMemoryOfflineMarketRootRepository repository, OfflineMarketRootPublishRequestV1 request) {
    OfflineMarketRootPublishResultV1 result = repository.publish(request);
    return new PublishedAttempt(result, repository.load().get());
  }

  @Test
  void nullRequestReturnsAStableRejection() {
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();

    OfflineMarketRootPublishResultV1 result = repository.publish(null);

    assertRejected(result, OfflineMarketReasonCodeV1.INVALID_FIELD);
    assertFalse(repository.load().isPresent());
  }

  @Test
  void requestHashTamperingFailsBeforeCandidateInspection() throws Exception {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();
    replaceField(fixtures.base().request(), "requestHash", hash('f'));

    OfflineMarketRootPublishResultV1 result = repository.publish(fixtures.base().request());

    assertRejected(result, OfflineMarketReasonCodeV1.PUBLISH_REQUEST_HASH_MISMATCH);
    assertFalse(repository.load().isPresent());
  }

  @Test
  void candidateHashTamperingIsRejectedBeforePublication() throws Exception {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidate(hash('3'), hash('4'), hash('5'), hash('4'));
    replaceField(candidate.candidate, "candidateHash", hash('f'));
    OfflineMarketRootPublishRequestV1 request =
        fixtures.request(candidate.candidate, -1L, Optional.<HashRefV1>empty());

    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyRootPublishRequest(request).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MISMATCH,
        OfflineMarketObjectHashVerifier.verifyCandidate(candidate.candidate).status());

    OfflineMarketRootPublishResultV1 result = repository.publish(request);

    assertRejected(result, OfflineMarketReasonCodeV1.HASH_MISMATCH);
    assertFalse(repository.load().isPresent());
  }

  @Test
  void rootHashTamperingIsRejectedAfterRequestAndCandidateLocalHashesPass() throws Exception {
    OfflineMarketRootRepositoryTestFixtures fixtures =
        OfflineMarketRootRepositoryTestFixtures.openDayOne();
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();
    OfflineMarketRootRepositoryTestFixtures.CandidateGraph candidate =
        fixtures.candidate(hash('3'), hash('4'), hash('5'), hash('4'));
    replaceField(candidate.root, "rootHash", hash('f'));
    org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1 tamperedCandidate =
        fixtures.candidateWithRoot(candidate, candidate.root);
    OfflineMarketRootPublishRequestV1 request =
        fixtures.request(tamperedCandidate, -1L, Optional.<HashRefV1>empty());

    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyRootPublishRequest(request).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyCandidate(tamperedCandidate).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MISMATCH,
        OfflineMarketObjectHashVerifier.verifyRoot(candidate.root).status());

    OfflineMarketRootPublishResultV1 result = repository.publish(request);

    assertRejected(result, OfflineMarketReasonCodeV1.HASH_MISMATCH);
    assertFalse(repository.load().isPresent());
  }

  @Test
  void resultHasExactlyStatusReceiptAndReasonFields() {
    Set<String> fieldNames = new HashSet<String>();
    for (Field field : OfflineMarketRootPublishResultV1.class.getDeclaredFields()) {
      fieldNames.add(field.getName());
    }

    assertEquals(new HashSet<String>(Arrays.asList("status", "receipt", "reasonCode")), fieldNames);
    assertFalse(fieldNames.contains("observedRootSequence"));
    assertFalse(fieldNames.contains("observedRootHash"));
    assertFalse(fieldNames.contains("observedRootPhase"));
  }

  @Test
  void resultConstructorEnforcesStatusReceiptAndReasonCombinations() {
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketRootRepositoryTestFixtures.openDayOne().base().receipt();
    Optional<OfflineMarketCommandReceiptV1> presentReceipt = Optional.of(receipt);
    Optional<OfflineMarketCommandReceiptV1> emptyReceipt = Optional.empty();
    Optional<OfflineMarketReasonCodeV1> presentReason =
        Optional.of(OfflineMarketReasonCodeV1.INVALID_FIELD);
    Optional<OfflineMarketReasonCodeV1> emptyReason = Optional.empty();

    assertEquals(
        OfflineMarketRootPublishStatusV1.COMMITTED,
        new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.COMMITTED, presentReceipt, emptyReason)
            .status());
    assertEquals(
        OfflineMarketRootPublishStatusV1.REPLAYED,
        new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.REPLAYED, presentReceipt, emptyReason)
            .status());
    assertEquals(
        OfflineMarketRootPublishStatusV1.REJECTED,
        new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.REJECTED, emptyReceipt, presentReason)
            .status());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.COMMITTED, emptyReceipt, emptyReason));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.COMMITTED, presentReceipt, presentReason));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.REPLAYED, emptyReceipt, emptyReason));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.REPLAYED, presentReceipt, presentReason));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.REJECTED, presentReceipt, presentReason));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OfflineMarketRootPublishResultV1(
                OfflineMarketRootPublishStatusV1.REJECTED, emptyReceipt, emptyReason));
  }

  private static InMemoryOfflineMarketRootRepository committedRepository(
      OfflineMarketRootRepositoryTestFixtures fixtures) {
    InMemoryOfflineMarketRootRepository repository = new InMemoryOfflineMarketRootRepository();
    assertCommitted(repository.publish(fixtures.base().request()), fixtures.base().receipt());
    return repository;
  }

  private static Optional<HashRefV1> currentRootHash(
      OfflineMarketRootRepositoryTestFixtures fixtures) {
    return Optional.of(new HashRefV1(fixtures.base().root().rootHash().value()));
  }

  private static void assertCommitted(
      OfflineMarketRootPublishResultV1 result,
      org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1 receipt) {
    assertEquals(OfflineMarketRootPublishStatusV1.COMMITTED, result.status());
    assertSame(receipt, result.receipt().get());
    assertFalse(result.reasonCode().isPresent());
  }

  private static void assertReplayed(
      OfflineMarketRootPublishResultV1 result,
      org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1 receipt) {
    assertEquals(OfflineMarketRootPublishStatusV1.REPLAYED, result.status());
    assertSame(receipt, result.receipt().get());
    assertFalse(result.reasonCode().isPresent());
  }

  private static void assertRejected(
      OfflineMarketRootPublishResultV1 result, OfflineMarketReasonCodeV1 expectedReason) {
    assertEquals(OfflineMarketRootPublishStatusV1.REJECTED, result.status());
    assertFalse(result.receipt().isPresent());
    assertEquals(expectedReason, result.reasonCode().get());
  }

  private static void replaceField(Object target, String fieldName, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  private static NonGenesisHashRefV1 hash(char seed) {
    return OfflineMarketRootRepositoryTestFixtures.hash(seed);
  }

  private static final class PublishedAttempt {
    private final OfflineMarketRootPublishResultV1 result;
    private final OfflineMarketRootV1 observedRoot;

    private PublishedAttempt(
        OfflineMarketRootPublishResultV1 result, OfflineMarketRootV1 observedRoot) {
      this.result = result;
      this.observedRoot = observedRoot;
    }
  }
}
