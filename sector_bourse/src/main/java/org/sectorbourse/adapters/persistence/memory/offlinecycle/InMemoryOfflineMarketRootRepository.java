/*
 * 文件职责：在固定发布 monitor 下保存并原子替换单个不可变 offline 市场 root。
 * 关键契约：候选完整哈希和身份预检在锁外完成，最终临界区只比较 expected root fence。
 * 输入输出：PublishRootRequestV1 输入；不可变发布结果与当前 Optional root 输出。
 * 失败语义：并发失败返回稳定 ROOT_SEQUENCE_CONFLICT，不保留历史 root 或 genesis root。
 * 边界：不访问游戏存档、文件系统、UI 或 offline market module。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory.offlinecycle;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommitHeaderV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDerivedHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootRepositoryPort;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;

/**
 * 单个不可变 Stage 2B 离线市场根的可丢弃内存仓库。
 *
 * <p>全部当前根读写使用同一个固定发布监视器。发布哈希与身份预检在监视器外执行；最终临界区只比较冻结的期望根
 * 围栏，然后返回预构造结果或赋值一个根引用。适配器不创建创世根、不保留根历史、不访问游戏存档，也不依赖离线市场模块。
 */
public final class InMemoryOfflineMarketRootRepository implements OfflineMarketRootRepositoryPort {
  private OfflineMarketRootV1 currentRoot;
  private final Object publicationMonitor = new Object();

  /** 创建公开 root 为 {@link Optional#empty()} 的空 repository。 */
  public InMemoryOfflineMarketRootRepository() {}

  /**
   * 使用一个由调用方验证的 root 初始化 repository。
   *
   * <p>构造器不合成 genesis 或 bootstrap root。给定 root 是唯一初始业务状态，并通过 {@link #load()} 可见。
   *
   * @param initialRoot 作为初始 current root 的既有不可变 root
   * @throws NullPointerException {@code initialRoot} 为 {@code null} 时抛出
   */
  public InMemoryOfflineMarketRootRepository(OfflineMarketRootV1 initialRoot) {
    synchronized (publicationMonitor) {
      currentRoot = Objects.requireNonNull(initialRoot, "initialRoot");
    }
  }

  /**
   * 在发布 monitor 内加载 current root。
   *
   * @return 当前 root；尚未发布 root 时为空
   */
  @Override
  public Optional<OfflineMarketRootV1> load() {
    synchronized (publicationMonitor) {
      return Optional.ofNullable(currentRoot);
    }
  }

  /**
   * 当不可变本地校验与身份 fence 均通过时发布一个完整哈希候选。
   *
   * <p>失败预检与分配安全在最终发布区之外完成。最终区只针对最新 current root 重查 expected root sequence 与哈希。竞争失败者返回 {@code
   * ROOT_SEQUENCE_CONFLICT}；后续 {@link #load()} 通过同一 monitor 观察到获胜 root。
   *
   * @param request 发布请求；为 {@code null} 时稳定返回 {@code INVALID_FIELD} 拒绝
   * @return 不含 observed root 的不可变发布结果
   */
  @Override
  public OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request) {
    if (request == null) {
      return rejected(OfflineMarketReasonCodeV1.INVALID_FIELD);
    }
    if (hashMismatch(OfflineMarketObjectHashVerifier.verifyRootPublishRequest(request).status())) {
      return rejected(OfflineMarketReasonCodeV1.PUBLISH_REQUEST_HASH_MISMATCH);
    }

    OfflineMarketCandidateV1 candidate = request.candidate();
    if (hashMismatch(OfflineMarketObjectHashVerifier.verifyCandidate(candidate).status())) {
      return rejected(OfflineMarketReasonCodeV1.HASH_MISMATCH);
    }
    OfflineMarketRootV1 candidateRoot = candidate.root();
    if (hashMismatch(OfflineMarketObjectHashVerifier.verifyRoot(candidateRoot).status())) {
      return rejected(OfflineMarketReasonCodeV1.HASH_MISMATCH);
    }
    if (!commitIdentityMatches(request, candidate)) {
      return rejected(OfflineMarketReasonCodeV1.PUBLISH_EXPECTATION_MISMATCH);
    }

    OfflineMarketRootV1 observedRoot = load().orElse(null);
    List<OfflineMarketIdempotencyEntryV1> observedEntries = entriesOf(observedRoot);
    OfflineMarketRootPublishResultV1 replayOrConflict =
        resolveReplayOrConflict(request, observedEntries);
    if (replayOrConflict != null) {
      return replayOrConflict;
    }

    OfflineMarketRootPublishResultV1 expectedRootRejection =
        expectedRootRejection(request, observedRoot);
    if (expectedRootRejection != null) {
      return expectedRootRejection;
    }
    if (observedEntries.size() >= OfflineMarketIdempotencyIndexV1.CAPACITY) {
      return rejected(OfflineMarketReasonCodeV1.IDEMPOTENCY_CAPACITY_EXHAUSTED);
    }
    if (!candidatePredecessorMatches(request, candidateRoot)) {
      return rejected(OfflineMarketReasonCodeV1.PUBLISH_EXPECTATION_MISMATCH);
    }

    OfflineMarketRootPublishResultV1 committed =
        new OfflineMarketRootPublishResultV1(
            OfflineMarketRootPublishStatusV1.COMMITTED,
            Optional.of(candidate.receipt()),
            Optional.<OfflineMarketReasonCodeV1>empty());
    OfflineMarketRootPublishResultV1 staleSequence =
        rejected(OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT);
    OfflineMarketRootPublishResultV1 rootHashRequired =
        rejected(OfflineMarketReasonCodeV1.ROOT_HASH_REQUIRED);
    OfflineMarketRootPublishResultV1 rootHashConflict =
        rejected(OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT);
    long expectedRootSequence = request.expectedRootSequence();
    Optional<HashRefV1> expectedRootHash = request.expectedRootHash();

    // 发布前冻结后续结果与比较所需的全部输入。
    synchronized (publicationMonitor) {
      OfflineMarketRootV1 current = currentRoot;
      if (current == null) {
        if (expectedRootSequence != -1L) {
          return staleSequence;
        }
        if (expectedRootHash.isPresent()) {
          return rootHashConflict;
        }
        currentRoot = candidateRoot;
        return committed;
      }
      if (current.rootSequence() != expectedRootSequence) {
        return staleSequence;
      }
      if (!expectedRootHash.isPresent()) {
        return rootHashRequired;
      }
      if (!expectedRootHash.get().value().equals(current.rootHash().value())) {
        return rootHashConflict;
      }
      currentRoot = candidateRoot;
      return committed;
    }
  }

  private static boolean hashMismatch(OfflineMarketVerificationStatusV1 status) {
    return status != OfflineMarketVerificationStatusV1.MATCH;
  }

  private static boolean commitIdentityMatches(
      OfflineMarketRootPublishRequestV1 request, OfflineMarketCandidateV1 candidate) {
    NonGenesisHashRefV1 expectedCommitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            request.schemaVersion(),
            request.canonicalEncodingVersion(),
            candidate.header().requestKeyHash(),
            candidate.header().payloadHash(),
            request.expectedRootSequence(),
            request.expectedRootHash());
    String commitId = expectedCommitId.value();
    return commitId.equals(request.commitId().value())
        && commitId.equals(candidate.header().commitId().value())
        && commitId.equals(candidate.receipt().commitId().value())
        && commitId.equals(candidate.entry().commitId().value());
  }

  private static List<OfflineMarketIdempotencyEntryV1> entriesOf(OfflineMarketRootV1 observedRoot) {
    return observedRoot == null
        ? Collections.<OfflineMarketIdempotencyEntryV1>emptyList()
        : observedRoot.idempotencyIndex().entries();
  }

  private static OfflineMarketRootPublishResultV1 resolveReplayOrConflict(
      OfflineMarketRootPublishRequestV1 request, List<OfflineMarketIdempotencyEntryV1> entries) {
    OfflineMarketCandidateV1 candidate = request.candidate();
    OfflineMarketIdempotencyEntryV1 candidateEntry = candidate.entry();
    if (candidateEntry.businessInputKeyHash().isPresent()) {
      for (OfflineMarketIdempotencyEntryV1 existing : entries) {
        if (sameBusinessKey(existing, candidateEntry)) {
          if (sameBusinessInput(existing, candidateEntry)) {
            return replayed(existing.receipt());
          }
          return rejected(OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT);
        }
      }
    }

    OfflineMarketCommitHeaderV1 candidateHeader = candidate.header();
    for (OfflineMarketIdempotencyEntryV1 existing : entries) {
      if (existing.requestKeyHash().value().equals(candidateHeader.requestKeyHash().value())) {
        if (existing.payloadHash().value().equals(candidateHeader.payloadHash().value())) {
          return replayed(existing.receipt());
        }
        return rejected(OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT);
      }
    }

    for (OfflineMarketIdempotencyEntryV1 existing : entries) {
      if (existing.commitId().value().equals(request.commitId().value())) {
        if (existing.headerHash().value().equals(candidateHeader.headerHash().value())
            && existing.receipt().equals(candidate.receipt())
            && existing.equals(candidateEntry)) {
          return replayed(existing.receipt());
        }
        return rejected(OfflineMarketReasonCodeV1.COMMIT_ID_CONFLICT);
      }
    }
    return null;
  }

  private static boolean sameBusinessKey(
      OfflineMarketIdempotencyEntryV1 existing, OfflineMarketIdempotencyEntryV1 candidate) {
    return existing.businessInputKeyHash().isPresent()
        && existing
            .businessInputKeyHash()
            .get()
            .value()
            .equals(candidate.businessInputKeyHash().get().value());
  }

  private static boolean sameBusinessInput(
      OfflineMarketIdempotencyEntryV1 existing, OfflineMarketIdempotencyEntryV1 candidate) {
    return existing.businessInputHash().isPresent()
        && existing
            .businessInputHash()
            .get()
            .value()
            .equals(candidate.businessInputHash().get().value());
  }

  private static OfflineMarketRootPublishResultV1 expectedRootRejection(
      OfflineMarketRootPublishRequestV1 request, OfflineMarketRootV1 observedRoot) {
    if (observedRoot == null) {
      return request.expectedRootSequence() == -1L
          ? null
          : rejected(OfflineMarketReasonCodeV1.EXPECTED_ROOT_SEQUENCE_CONFLICT);
    }
    if (request.expectedRootSequence() != observedRoot.rootSequence()) {
      return rejected(OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT);
    }
    if (!request.expectedRootHash().isPresent()) {
      return rejected(OfflineMarketReasonCodeV1.ROOT_HASH_REQUIRED);
    }
    if (!request.expectedRootHash().get().value().equals(observedRoot.rootHash().value())) {
      return rejected(OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT);
    }
    return null;
  }

  private static boolean candidatePredecessorMatches(
      OfflineMarketRootPublishRequestV1 request, OfflineMarketRootV1 candidateRoot) {
    if (candidateRoot.previousRootSequence() != request.expectedRootSequence()) {
      return false;
    }
    if (request.expectedRootHash().isPresent() != candidateRoot.previousRootHash().isPresent()) {
      return false;
    }
    return !request.expectedRootHash().isPresent()
        || request
            .expectedRootHash()
            .get()
            .value()
            .equals(candidateRoot.previousRootHash().get().value());
  }

  private static OfflineMarketRootPublishResultV1 replayed(
      org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1 receipt) {
    return new OfflineMarketRootPublishResultV1(
        OfflineMarketRootPublishStatusV1.REPLAYED,
        Optional.of(receipt),
        Optional.<OfflineMarketReasonCodeV1>empty());
  }

  private static OfflineMarketRootPublishResultV1 rejected(OfflineMarketReasonCodeV1 reasonCode) {
    return new OfflineMarketRootPublishResultV1(
        OfflineMarketRootPublishStatusV1.REJECTED,
        Optional
            .<org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1>empty(),
        Optional.of(reasonCode));
  }
}
