/*
 * 职责：在内存中执行账本提交、原子 staging、账户分区、幂等索引和快照读取。
 * 事务：posting 平衡检查、版本/fence 校验与发布必须原子；失败不得暴露部分交易或部分余额。
 * 并发：写入口持有显式 monitor/owner 约束，读快照和交易列表必须不可变。
 * 最近修改：2026-12-20。
 */

package org.sectorbourse.modules.accounting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerError;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStagingResult;
import org.sectorbourse.contracts.ledger.LedgerStagingToken;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;

/**
 * 低耦合内存复式账本，用于确定性离线重放。
 *
 * <p>该服务拥有全局事务身份和幂等性索引以及事务 每个拥有帐户的分区。每个突变和读取都会获得所有者屏障并遵循 验证、冲突检查、构建候选帐户预测，然后发布索引。失败
 * 因此，验证或冲突不会留下部分写入。服务没有市场， 顺序、持久性、UI、适配器、静态全局、反射或第三方运行时依赖项。
 */
public final class InMemoryLedgerService {
  /** 直接提交、分阶段发布和每个账本读取的共享屏障。 */
  private final MutationBarrierV1 mutationBarrier;

  /** 规范交易排序与快照摘要的唯一显式端口。 */
  private final LedgerSnapshot.PortV1 digestPort;

  /** 全局交易ID索引；键被排序以避免哈希映射迭代依赖。 */
  private NavigableMap<String, LedgerTransaction> byTransactionId =
      new TreeMap<String, LedgerTransaction>();

  /** 全局幂等键索引；键的排序与交易身份无关。 */
  private NavigableMap<String, LedgerTransaction> byIdempotencyKey =
      new TreeMap<String, LedgerTransaction>();

  /** 用于刻度检查、预测和快照的每账户交易分区。 */
  private Map<String, NavigableMap<String, LedgerTransaction>> byAccountId =
      new TreeMap<String, NavigableMap<String, LedgerTransaction>>();

  /** 通过不透明的代币私人上演候选人。 */
  private final NavigableMap<String, StagingCandidate> stagingByToken =
      new TreeMap<String, StagingCandidate>();

  /** 全球分阶段交易身份保留。 */
  private final NavigableMap<String, StagingCandidate> stagingByTransactionId =
      new TreeMap<String, StagingCandidate>();

  /** 全局分阶段幂等性密钥保留。 */
  private final NavigableMap<String, StagingCandidate> stagingByIdempotencyKey =
      new TreeMap<String, StagingCandidate>();

  /** 下一个确定性不透明暂存令牌。 */
  private long nextStagingToken = 1L;

  /** 用于一个正在进行的原子发布回调的线程本地保护。 */
  private final ThreadLocal<AtomicContext> atomicContext = new ThreadLocal<AtomicContext>();

  /** 创建一个具有独立屏障的空确定性账本。 */
  public InMemoryLedgerService() {
    this(new ReentrantMutationBarrierV1());
  }

  /**
   * 使用显式摘要端口和独立屏障创建空账本。
   *
   * @param digestPort 规范交易排序与快照摘要端口
   */
  public InMemoryLedgerService(LedgerSnapshot.PortV1 digestPort) {
    this(new ReentrantMutationBarrierV1(), digestPort);
  }

  /**
   * 使用一个调用者拥有的聚合屏障创建一个空的确定性分类账。
   *
   * @param mutationBarrier 屏障由每个账本参与者和读者共享
   * @throws NullPointerException 如果 {@code mutationBarrier} 是 {@code null}
   */
  public InMemoryLedgerService(MutationBarrierV1 mutationBarrier) {
    this(mutationBarrier, LedgerSnapshot.PortV1.unbound());
  }

  /**
   * 使用共享屏障和显式摘要端口创建空账本。
   *
   * @param mutationBarrier 屏障由每个账本参与者和读者共享
   * @param digestPort 规范交易排序与快照摘要端口
   */
  public InMemoryLedgerService(
      MutationBarrierV1 mutationBarrier, LedgerSnapshot.PortV1 digestPort) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.digestPort = Objects.requireNonNull(digestPort, "digestPort");
  }

  /**
   * 验证并自动追加一项已提交的事务。
   *
   * <p>精确重播会返回原始交易。将任一身份重复用于不同的用途 在帐户预测或索引更改之前，有效负载内容会被拒绝。
   *
   * @param transaction 候选人提交的交易
   * @return 不可变的提交、重播或拒绝结果
   */
  public LedgerCommitResult commit(LedgerTransaction transaction) {
    if (atomicContext.get() != null) {
      return LedgerCommitResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      LedgerError validationError = validate(transaction);
      if (validationError != null) {
        return LedgerCommitResult.rejected(validationError);
      }

      LedgerTransaction existingById = byTransactionId.get(transaction.transactionId());
      if (existingById != null) {
        if (existingById.equals(transaction)) {
          return LedgerCommitResult.replayed(existingById);
        }
        return reject(
            LedgerErrorCode.TRANSACTION_ID_CONFLICT,
            "Transaction id already has a different payload");
      }

      LedgerTransaction existingByKey = byIdempotencyKey.get(transaction.idempotencyKey());
      if (existingByKey != null) {
        return reject(
            LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
            "Idempotency key already has a different payload");
      }

      CandidateBuild candidateBuild = buildCandidate(transaction);
      if (candidateBuild.error != null) {
        return LedgerCommitResult.rejected(candidateBuild.error);
      }
      if (activeReservation(stagingByTransactionId.get(transaction.transactionId())) != null) {
        return reject(
            LedgerErrorCode.TRANSACTION_ID_CONFLICT,
            "Transaction id is reserved by a staged ledger candidate");
      }
      if (activeReservation(stagingByIdempotencyKey.get(transaction.idempotencyKey())) != null) {
        return reject(
            LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
            "Idempotency key is reserved by a staged ledger candidate");
      }
      publish(candidateBuild.candidate);
      return LedgerCommitResult.committed(transaction);
    } finally {
      lease.close();
    }
  }

  /**
   * 将一批账本和回调拥有的所有者引用发布为一项受屏障保护的 聚合。
   *
   * <p>账本候选仅在本次调用中可见，并在屏障之前恢复 每次失败时释放。回调无法将暂定发布与 最终确定。
   *
   * @param requests 非空防护交易批次
   * @param currentGeneration 当前持久保存生成
   * @param publication 预构建的非账本发布回调
   * @return 已提交、重播、拒绝或需要恢复的结果
   */
  LedgerAtomicCommitResultV1 executeAtomicBatch(
      List<LedgerAtomicTransactionRequestV1> requests,
      GenerationId currentGeneration,
      LedgerAtomicPublicationV1 publication) {
    if (atomicContext.get() != null) {
      return LedgerAtomicCommitResultV1.rejected(nestedMutationError());
    }
    Objects.requireNonNull(requests, "requests");
    Objects.requireNonNull(currentGeneration, "currentGeneration");
    Objects.requireNonNull(publication, "publication");
    if (requests.isEmpty()) {
      throw new IllegalArgumentException("requests must not be empty");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    AtomicContext context = new AtomicContext();
    atomicContext.set(context);
    try {
      LedgerError requestError = validateAtomicRequests(requests, currentGeneration);
      if (requestError != null) {
        return LedgerAtomicCommitResultV1.rejected(requestError);
      }
      boolean allCommitted = true;
      for (LedgerAtomicTransactionRequestV1 request : requests) {
        Objects.requireNonNull(request, "request");
        LedgerTransaction existing = byTransactionId.get(request.transaction().transactionId());
        if (existing == null) {
          allCommitted = false;
          continue;
        }
        if (!existing.equals(request.transaction())) {
          return LedgerAtomicCommitResultV1.rejected(
              LedgerError.of(
                  LedgerErrorCode.TRANSACTION_ID_CONFLICT,
                  "Atomic transaction id already has a different payload"));
        }
        LedgerTransaction existingKey =
            byIdempotencyKey.get(request.transaction().idempotencyKey());
        if (!request.transaction().equals(existingKey)) {
          return LedgerAtomicCommitResultV1.rejected(
              LedgerError.of(
                  LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
                  "Atomic idempotency key already has a different payload"));
        }
      }
      if (allCommitted) {
        return LedgerAtomicCommitResultV1.replayed();
      }

      BatchBuild build = buildAtomicBatch(requests);
      if (build.error != null) {
        return LedgerAtomicCommitResultV1.rejected(build.error);
      }
      BatchCandidate candidate = build.candidate;
      boolean tentativePublished = true;
      try {
        byTransactionId = candidate.nextById;
        byIdempotencyKey = candidate.nextByKey;
        byAccountId = candidate.nextByAccount;
        publication.publish();
        if (context.nestedAttempted
            || !matchesBatchState(candidate)
            || !atomicVersionsMatch(requests, candidate.nextByAccount)) {
          boolean restored = restoreBatch(candidate);
          tentativePublished = false;
          return rollbackAtomicFailure(
              publication,
              context.nestedAttempted
                  ? LedgerError.of(
                      LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
                      "Atomic callback attempted a nested ledger mutation")
                  : LedgerError.of(
                      LedgerErrorCode.STAGING_STALE,
                      "Atomic ledger indexes changed during publication"),
              context.nestedAttempted
                  ? (restored
                      ? "nested-ledger-operation"
                      : "nested-ledger-operation,ledger=rollback-failed")
                  : "ledger=intervening-change");
        }
        tentativePublished = false;
        return LedgerAtomicCommitResultV1.committed();
      } catch (RuntimeException exception) {
        if (tentativePublished) {
          boolean ledgerRestored = restoreBatch(candidate);
          return rollbackAtomicFailure(
              publication,
              context.nestedAttempted
                  ? LedgerError.of(
                      LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
                      "Atomic callback attempted a nested ledger mutation")
                  : LedgerError.of(
                      LedgerErrorCode.ATOMIC_PUBLICATION_REJECTED,
                      exception.getMessage() == null
                          ? exception.getClass().getName()
                          : exception.getMessage()),
              context.nestedAttempted
                  ? (ledgerRestored
                      ? "nested-ledger-operation"
                      : "nested-ledger-operation,ledger=rollback-failed")
                  : (ledgerRestored ? null : "ledger=rollback-failed"));
        }
        return LedgerAtomicCommitResultV1.recoveryRequired(
            LedgerError.of(
                LedgerErrorCode.ATOMIC_RECOVERY_REQUIRED,
                "Atomic publication threw after its visibility fence changed"),
            "ledger=uncertain");
      }
    } finally {
      atomicContext.remove();
      lease.close();
    }
  }

  /**
   * 在持有账本监视器的同时验证并准备一个私人阶段的候选人。
   *
   * @param transaction 候选人提交的交易
   * @param expectedGenerationId 预期保存生成
   * @param currentGenerationId 当前保存生成
   * @param expectedLedgerVersion 预期的帐户分区版本
   * @return 已准备、重播或拒绝的暂存结果
   */
  LedgerStagingResult prepareStaged(
      LedgerTransaction transaction,
      GenerationId expectedGenerationId,
      GenerationId currentGenerationId,
      LedgerPartitionVersion expectedLedgerVersion) {
    if (atomicContext.get() != null) {
      return LedgerStagingResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      LedgerError validationError = validate(transaction);
      if (validationError != null) {
        return LedgerStagingResult.rejected(validationError);
      }
      if (expectedGenerationId == null || !expectedGenerationId.equals(currentGenerationId)) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_GENERATION_MISMATCH,
                "Staging generation does not match the current ledger generation"));
      }

      LedgerTransaction existingById = byTransactionId.get(transaction.transactionId());
      if (existingById != null) {
        if (existingById.equals(transaction)) {
          return LedgerStagingResult.replayed(
              LedgerCommitResult.replayed(existingById),
              currentVersionLocked(transaction.accountId()));
        }
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.TRANSACTION_ID_CONFLICT,
                "Transaction id already has a different payload"));
      }

      LedgerTransaction existingByKey = byIdempotencyKey.get(transaction.idempotencyKey());
      if (existingByKey != null) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
                "Idempotency key already has a different transaction identity"));
      }

      StagingCandidate byTransactionId =
          activeReservation(stagingByTransactionId.get(transaction.transactionId()));
      StagingCandidate byIdempotencyKey =
          activeReservation(stagingByIdempotencyKey.get(transaction.idempotencyKey()));
      LedgerPartitionVersion currentVersion = currentVersionLocked(transaction.accountId());
      if (byTransactionId != null
          && byTransactionId == byIdempotencyKey
          && byTransactionId.transaction.equals(transaction)) {
        if (expectedLedgerVersion == null || !expectedLedgerVersion.equals(currentVersion)) {
          return rejectAndDiscard(
              byTransactionId,
              LedgerErrorCode.STAGING_VERSION_MISMATCH,
              "Caller staging version is stale for the existing candidate");
        }
        if (!byTransactionId.expectedVersion.equals(currentVersion)) {
          return rejectAndDiscard(
              byTransactionId,
              LedgerErrorCode.STAGING_STALE,
              "Existing staged candidate version is stale");
        }
        return byTransactionId.preparedResult;
      }
      if (byTransactionId != null) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.TRANSACTION_ID_CONFLICT,
                "Transaction id is reserved by a different staged payload"));
      }
      if (byIdempotencyKey != null) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
                "Idempotency key is reserved by a different staged payload"));
      }

      if (expectedLedgerVersion == null) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_VERSION_MISMATCH, "Staging ledger version is required"));
      }
      if (!expectedLedgerVersion.equals(currentVersion)) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_VERSION_MISMATCH,
                "Staging ledger version does not match the account partition"));
      }

      CandidateBuild candidateBuild = buildCandidate(transaction);
      if (candidateBuild.error != null) {
        return LedgerStagingResult.rejected(candidateBuild.error);
      }

      LedgerStagingToken token = nextStagingTokenLocked();
      LedgerPartitionVersion resultingVersion = currentVersion.next();
      LedgerStagingResult preparedResult = LedgerStagingResult.prepared(token, resultingVersion);
      LedgerStagingResult committedResult =
          LedgerStagingResult.committed(
              token, LedgerCommitResult.committed(transaction), resultingVersion);
      StagingCandidate candidate =
          new StagingCandidate(
              token,
              transaction,
              expectedGenerationId,
              expectedLedgerVersion,
              candidateBuild.candidate,
              preparedResult,
              committedResult,
              LedgerStagingResult.discarded(token));
      stagingByToken.put(token.value(), candidate);
      stagingByTransactionId.put(transaction.transactionId(), candidate);
      stagingByIdempotencyKey.put(transaction.idempotencyKey(), candidate);
      return preparedResult;
    } finally {
      lease.close();
    }
  }

  /**
   * 在与直接提交相同的账本监视器下发布准备好的候选者。
   *
   * @param token 不透明候选令牌
   * @param currentGenerationId 当前保存生成
   * @return 已提交、先前提交、丢弃或拒绝的结果
   */
  LedgerStagingResult commitStaged(LedgerStagingToken token, GenerationId currentGenerationId) {
    if (atomicContext.get() != null) {
      return LedgerStagingResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (token == null) {
        return LedgerStagingResult.rejected(LedgerError.of(LedgerErrorCode.NULL_STAGING_TOKEN));
      }
      StagingCandidate candidate = stagingByToken.get(token.value());
      if (candidate == null || candidate.token != token) {
        return LedgerStagingResult.rejected(LedgerError.of(LedgerErrorCode.UNKNOWN_STAGING_TOKEN));
      }
      if (candidate.state == StagingState.COMMITTED) {
        return candidate.committedResult;
      }
      if (candidate.state == StagingState.DISCARDED) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_DISCARDED, "Staged ledger candidate was discarded"));
      }
      if (!candidate.expectedGeneration.equals(currentGenerationId)) {
        return rejectAndDiscard(
            candidate,
            LedgerErrorCode.STAGING_GENERATION_MISMATCH,
            "Staged ledger candidate generation is stale");
      }
      if (!candidate.expectedVersion.equals(
          currentVersionLocked(candidate.transaction.accountId()))) {
        return rejectAndDiscard(
            candidate,
            LedgerErrorCode.STAGING_VERSION_MISMATCH,
            "Staged ledger candidate version is stale");
      }
      if (!matchesBaseState(candidate.candidate)) {
        return rejectAndDiscard(
            candidate, LedgerErrorCode.STAGING_STALE, "Staged ledger candidate indexes are stale");
      }
      if (activeReservation(stagingByTransactionId.get(candidate.transaction.transactionId()))
              != candidate
          || activeReservation(stagingByIdempotencyKey.get(candidate.transaction.idempotencyKey()))
              != candidate) {
        return rejectAndDiscard(
            candidate,
            LedgerErrorCode.STAGING_STALE,
            "Staged ledger candidate no longer owns its identity reservation");
      }

      // 最终发布：比较一次，然后仅分配预先构造的不可变引用。
      publish(candidate.candidate);
      candidate.markCommitted();
      return candidate.committedResult;
    } finally {
      lease.close();
    }
  }

  /** 在总障碍保持不变的情况下发布暂定候选者。 */
  LedgerStagingResult commitStagedTentative(
      LedgerStagingToken token, GenerationId currentGenerationId) {
    if (atomicContext.get() != null) {
      return LedgerStagingResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      StagingCandidate candidate = tentativeCandidate(token);
      if (candidate.state == StagingState.TENTATIVE) {
        return candidate.committedResult;
      }
      if (candidate.state == StagingState.COMMITTED) {
        return candidate.committedResult;
      }
      if (candidate.state == StagingState.DISCARDED) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_DISCARDED, "Staged ledger candidate was discarded"));
      }
      LedgerStagingResult validation = validateStagedPublication(candidate, currentGenerationId);
      if (validation != null) {
        return validation;
      }
      publish(candidate.candidate);
      candidate.markTentative();
      return candidate.committedResult;
    } finally {
      lease.close();
    }
  }

  /** 在不改变公共账本价值的情况下完成一份暂定的分阶段出版物。 */
  LedgerStagingResult finalizeStagedTentative(LedgerStagingToken token) {
    if (atomicContext.get() != null) {
      return LedgerStagingResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      StagingCandidate candidate = tentativeCandidate(token);
      if (candidate.state == StagingState.COMMITTED) {
        return candidate.committedResult;
      }
      if (candidate.state != StagingState.TENTATIVE) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_STALE, "Staged candidate is not tentatively published"));
      }
      candidate.markCommitted();
      return candidate.committedResult;
    } finally {
      lease.close();
    }
  }

  /** 回滚聚合屏障下的一项暂定发布的出版物。 */
  LedgerStagingResult rollbackStagedTentative(LedgerStagingToken token) {
    if (atomicContext.get() != null) {
      return LedgerStagingResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      StagingCandidate candidate = tentativeCandidate(token);
      if (candidate.state == StagingState.DISCARDED) {
        return candidate.discardedResult;
      }
      if (candidate.state == StagingState.COMMITTED) {
        return candidate.committedResult;
      }
      if (candidate.state != StagingState.TENTATIVE) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_STALE, "Staged candidate is not tentatively published"));
      }
      Candidate prepared = candidate.candidate;
      if (byTransactionId != prepared.nextById
          || byIdempotencyKey != prepared.nextByKey
          || byAccountId != prepared.nextByAccount) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_STALE,
                "Tentative ledger publication is no longer the current state"));
      }
      byTransactionId = prepared.baseById;
      byIdempotencyKey = prepared.baseByKey;
      byAccountId = prepared.baseByAccount;
      candidate.markDiscarded();
      return candidate.discardedResult;
    } finally {
      lease.close();
    }
  }

  /**
   * 丢弃暂存的候选者而不更改已提交的账本索引。
   *
   * @param token 不透明候选令牌
   * @return 幂等丢弃、事先提交或拒绝
   */
  LedgerStagingResult discardStaged(LedgerStagingToken token) {
    if (atomicContext.get() != null) {
      return LedgerStagingResult.rejected(nestedMutationError());
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (token == null) {
        return LedgerStagingResult.rejected(LedgerError.of(LedgerErrorCode.NULL_STAGING_TOKEN));
      }
      StagingCandidate candidate = stagingByToken.get(token.value());
      if (candidate == null || candidate.token != token) {
        return LedgerStagingResult.rejected(LedgerError.of(LedgerErrorCode.UNKNOWN_STAGING_TOKEN));
      }
      if (candidate.state == StagingState.COMMITTED) {
        return candidate.committedResult;
      }
      if (candidate.state == StagingState.TENTATIVE) {
        return LedgerStagingResult.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_STALE,
                "Tentatively published candidate must be rolled back or finalized"));
      }
      if (candidate.state == StagingState.PREPARED) {
        candidate.markDiscarded();
      }
      return candidate.discardedResult;
    } finally {
      lease.close();
    }
  }

  /**
   * 返回一个帐户分区的已提交事务计数。
   *
   * @param accountId 稳定账户身份
   * @return 当前提交的分区版本
   */
  LedgerPartitionVersion currentVersion(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(accountId, "accountId");
      return currentVersionLocked(accountId);
    } finally {
      lease.close();
    }
  }

  /**
   * 通过稳定的交易身份查找已提交的交易。
   *
   * @param accountId 拥有账户身份
   * @param transactionId 稳定的交易身份
   * @return 存在时不可变的事务
   * @throws NullPointerException 如果参数是 {@code null}
   */
  public Optional<LedgerTransaction> findByTransactionId(String accountId, String transactionId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(accountId, "accountId");
      Objects.requireNonNull(transactionId, "transactionId");
      NavigableMap<String, LedgerTransaction> accountTransactions = byAccountId.get(accountId);
      return accountTransactions == null
          ? Optional.<LedgerTransaction>empty()
          : Optional.ofNullable(accountTransactions.get(transactionId));
    } finally {
      lease.close();
    }
  }

  /**
   * 查找分阶段账本重播证明的已提交交易。
   *
   * @param accountId 稳定的拥有账户身份
   * @param transactionId 稳定的交易身份
   * @return 确切提交的事务（如果存在）
   * @throws NullPointerException 如果参数是 {@code null}
   */
  public Optional<LedgerTransaction> findCommittedTransaction(
      String accountId, String transactionId) {
    return findByTransactionId(accountId, transactionId);
  }

  /**
   * 通过命令幂等性键查找已提交的事务。
   *
   * @param accountId 拥有账户身份
   * @param idempotencyKey 稳定命令幂等性密钥
   * @return 存在时不可变的事务
   * @throws NullPointerException 如果参数是 {@code null}
   */
  public Optional<LedgerTransaction> findByIdempotencyKey(String accountId, String idempotencyKey) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(accountId, "accountId");
      Objects.requireNonNull(idempotencyKey, "idempotencyKey");
      LedgerTransaction transaction = byIdempotencyKey.get(idempotencyKey);
      return transaction != null && accountId.equals(transaction.accountId())
          ? Optional.of(transaction)
          : Optional.<LedgerTransaction>empty();
    } finally {
      lease.close();
    }
  }

  /**
   * 返回具有规范排序和账本哈希的完整不可变快照。
   *
   * @param accountId 拥有账户身份
   * @return 不可变帐户分区快照
   * @throws NullPointerException 如果 {@code accountId} 是 {@code null}
   */
  public LedgerSnapshot snapshot(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(accountId, "accountId");
      NavigableMap<String, LedgerTransaction> accountTransactions = accountTransactions(accountId);
      List<LedgerTransaction> transactions =
          new ArrayList<LedgerTransaction>(accountTransactions.values());
      return new LedgerSnapshot(accountId, transactions, digestPort);
    } finally {
      lease.close();
    }
  }

  /**
   * 捕获一次屏障读取下的每个已提交的帐户分区。
   *
   * @return 不可变的全账本快照
   */
  public RuntimeLedgerSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Map<String, List<LedgerTransaction>> accounts =
          new TreeMap<String, List<LedgerTransaction>>();
      for (String accountId : byAccountId.keySet()) {
        accounts.put(accountId, snapshot(accountId).transactions());
      }
      return new RuntimeLedgerSnapshotV1(accounts);
    } finally {
      lease.close();
    }
  }

  /**
   * 将一个经过验证的已提交账本快照安装到一项新服务中。
   *
   * <p>仅重建已提交的索引和投影。暂存候选者、令牌和原子 回调上下文永远不会恢复。
   *
   * @param mutationBarrier 已恢复服务的共享聚合屏障
   * @param snapshot 不可变的全账本快照
   * @return 恢复账本服务
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果排序、身份、投影或哈希验证失败
   */
  public static InMemoryLedgerService restoreSnapshot(
      MutationBarrierV1 mutationBarrier, RuntimeLedgerSnapshotV1 snapshot) {
    return restoreSnapshot(mutationBarrier, snapshot, LedgerSnapshot.PortV1.unbound());
  }

  /**
   * 使用显式摘要端口恢复并校验已提交账本快照。
   *
   * @param mutationBarrier 已恢复服务的共享聚合屏障
   * @param snapshot 不可变的全账本快照
   * @param digestPort 规范交易排序与快照摘要端口
   * @return 恢复账本服务
   */
  public static InMemoryLedgerService restoreSnapshot(
      MutationBarrierV1 mutationBarrier,
      RuntimeLedgerSnapshotV1 snapshot,
      LedgerSnapshot.PortV1 digestPort) {
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    Objects.requireNonNull(snapshot, "snapshot");
    InMemoryLedgerService restored = new InMemoryLedgerService(mutationBarrier, digestPort);
    NavigableMap<String, LedgerTransaction> restoredById = new TreeMap<String, LedgerTransaction>();
    NavigableMap<String, LedgerTransaction> restoredByKey =
        new TreeMap<String, LedgerTransaction>();
    Map<String, NavigableMap<String, LedgerTransaction>> restoredByAccount =
        new TreeMap<String, NavigableMap<String, LedgerTransaction>>();
    for (Map.Entry<String, List<LedgerTransaction>> account :
        snapshot.transactionsByAccount().entrySet()) {
      List<LedgerTransaction> transactions = account.getValue();
      if (transactions.isEmpty()) {
        throw new IllegalArgumentException("ledger snapshot contains an empty account partition");
      }
      for (LedgerTransaction transaction : transactions) {
        if (!account.getKey().equals(transaction.accountId())) {
          throw new IllegalArgumentException("ledger snapshot account mismatch");
        }
      }
      LedgerSnapshot.DigestResultV1 digest =
          LedgerSnapshot.requireDigest(account.getKey(), transactions, restored.digestPort);
      if (!digest.inputStrictlyOrdered() || !digest.preservesInputOrder()) {
        throw new IllegalArgumentException("ledger snapshot transaction order is invalid");
      }
      for (LedgerTransaction transaction : transactions) {
        LedgerError validation = validate(transaction);
        if (validation != null) {
          throw new IllegalArgumentException(
              "ledger snapshot transaction is invalid: " + validation.code().name());
        }
        if (restoredById.put(transaction.transactionId(), transaction) != null
            || restoredByKey.put(transaction.idempotencyKey(), transaction) != null) {
          throw new IllegalArgumentException("ledger snapshot contains duplicate global identity");
        }
        NavigableMap<String, LedgerTransaction> accountTransactions =
            restoredByAccount.get(account.getKey());
        if (accountTransactions == null) {
          accountTransactions = new TreeMap<String, LedgerTransaction>();
          restoredByAccount.put(account.getKey(), accountTransactions);
        }
        accountTransactions.put(transaction.transactionId(), transaction);
      }
      AccountProjection projection = AccountProjection.fromTransactions(transactions);
      if (projection.firstNegativeCashSubaccount().isPresent()
          || projection.cashSubaccountTotal().isNegative()) {
        throw new IllegalArgumentException("ledger snapshot final cash projection is negative");
      }
    }
    restored.byTransactionId = restoredById;
    restored.byIdempotencyKey = restoredByKey;
    restored.byAccountId = restoredByAccount;
    RuntimeLedgerSnapshotV1 reconstructed = restored.captureSnapshot();
    if (!snapshot.equals(reconstructed)) {
      throw new IllegalArgumentException("restored ledger snapshot does not match");
    }
    return restored;
  }

  /**
   * 返回当前只读帐户投影。
   *
   * @param accountId 拥有账户身份
   * @return 不可变的帐户分区投影
   * @throws NullPointerException 如果 {@code accountId} 是 {@code null}
   */
  public AccountProjection accountProjection(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return snapshot(accountId).accountProjection();
    } finally {
      lease.close();
    }
  }

  /**
   * 返回当前确定性账本哈希值。
   *
   * @param accountId 拥有账户身份
   * @return 小写 SHA-256 帐户分区摘要
   * @throws NullPointerException 如果 {@code accountId} 是 {@code null}
   */
  public String ledgerHash(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return snapshot(accountId).ledgerHash();
    } finally {
      lease.close();
    }
  }

  MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private NavigableMap<String, LedgerTransaction> accountTransactions(String accountId) {
    NavigableMap<String, LedgerTransaction> transactions = byAccountId.get(accountId);
    return transactions == null ? new TreeMap<String, LedgerTransaction>() : transactions;
  }

  private LedgerPartitionVersion currentVersionLocked(String accountId) {
    return LedgerPartitionVersion.of(accountTransactions(accountId).size());
  }

  private LedgerStagingToken nextStagingTokenLocked() {
    if (nextStagingToken == Long.MAX_VALUE) {
      throw new IllegalStateException("staging token sequence exhausted");
    }
    LedgerStagingToken token = new LedgerStagingToken("stg-" + Long.toHexString(nextStagingToken));
    nextStagingToken++;
    return token;
  }

  /** 仅当其候选者仍符合提交资格时才返回保留。 */
  private static StagingCandidate activeReservation(StagingCandidate candidate) {
    return candidate != null && candidate.state == StagingState.PREPARED ? candidate : null;
  }

  /** 解析一个确切的暂定能力令牌。 */
  private StagingCandidate tentativeCandidate(LedgerStagingToken token) {
    if (token == null) {
      throw new IllegalArgumentException("staging token is required");
    }
    StagingCandidate candidate = stagingByToken.get(token.value());
    if (candidate == null || candidate.token != token) {
      throw new IllegalArgumentException("staging token is unknown");
    }
    return candidate;
  }

  /** 在暂定发布之前验证一名候选人。 */
  private LedgerStagingResult validateStagedPublication(
      StagingCandidate candidate, GenerationId currentGenerationId) {
    if (!candidate.expectedGeneration.equals(currentGenerationId)) {
      return rejectAndDiscard(
          candidate,
          LedgerErrorCode.STAGING_GENERATION_MISMATCH,
          "Staged ledger candidate generation is stale");
    }
    if (!candidate.expectedVersion.equals(
        currentVersionLocked(candidate.transaction.accountId()))) {
      return rejectAndDiscard(
          candidate,
          LedgerErrorCode.STAGING_VERSION_MISMATCH,
          "Staged ledger candidate version is stale");
    }
    if (!matchesBaseState(candidate.candidate)) {
      return rejectAndDiscard(
          candidate, LedgerErrorCode.STAGING_STALE, "Staged ledger candidate indexes are stale");
    }
    if (activeReservation(stagingByTransactionId.get(candidate.transaction.transactionId()))
            != candidate
        || activeReservation(stagingByIdempotencyKey.get(candidate.transaction.idempotencyKey()))
            != candidate) {
      return rejectAndDiscard(
          candidate,
          LedgerErrorCode.STAGING_STALE,
          "Staged ledger candidate no longer owns its identity reservation");
    }
    return null;
  }

  /** 压缩一名受围观的候选人并创建一个结构化的拒绝。 */
  private static LedgerStagingResult rejectAndDiscard(
      StagingCandidate candidate, LedgerErrorCode code, String diagnostic) {
    candidate.markDiscarded();
    return LedgerStagingResult.rejected(LedgerError.of(code, diagnostic));
  }

  private CandidateBuild buildCandidate(LedgerTransaction transaction) {
    return buildCandidate(transaction, byTransactionId, byIdempotencyKey, byAccountId);
  }

  /** 针对显式不可变索引库构建一个事务候选者。 */
  private CandidateBuild buildCandidate(
      LedgerTransaction transaction,
      NavigableMap<String, LedgerTransaction> baseById,
      NavigableMap<String, LedgerTransaction> baseByKey,
      Map<String, NavigableMap<String, LedgerTransaction>> baseByAccount) {
    NavigableMap<String, LedgerTransaction> accountTransactions =
        baseByAccount.get(transaction.accountId());
    if (accountTransactions == null) {
      accountTransactions = new TreeMap<String, LedgerTransaction>();
    }
    if (!accountTransactions.isEmpty() && transaction.tick() < maxTick(accountTransactions)) {
      return CandidateBuild.rejected(
          LedgerError.of(
              LedgerErrorCode.NON_MONOTONIC_TICK,
              "Transaction tick precedes the latest committed tick for account "
                  + transaction.accountId()));
    }

    try {
      List<LedgerTransaction> candidateTransactions =
          new ArrayList<LedgerTransaction>(accountTransactions.values());
      candidateTransactions.add(transaction);
      LedgerSnapshot.DigestResultV1 candidateDigest =
          LedgerSnapshot.requireDigest(transaction.accountId(), candidateTransactions, digestPort);
      List<LedgerTransaction> orderedCandidateTransactions =
          LedgerSnapshot.orderedTransactions(candidateTransactions, candidateDigest);
      AccountProjection candidateProjection =
          AccountProjection.fromTransactions(orderedCandidateTransactions);
      Money candidateCashTotal = candidateProjection.cashSubaccountTotal();
      Optional<AccountCode> negativeCash = candidateProjection.firstNegativeCashSubaccount();
      if (negativeCash.isPresent()) {
        return CandidateBuild.rejected(
            LedgerError.of(
                LedgerErrorCode.NEGATIVE_CASH_SUBACCOUNT,
                "Commit would make cash subaccount negative: " + negativeCash.get().name()));
      }
      if (candidateCashTotal.isNegative()) {
        return CandidateBuild.rejected(
            LedgerError.of(
                LedgerErrorCode.NEGATIVE_CASH_SUBACCOUNT,
                "Commit would make aggregate cash total negative"));
      }

      NavigableMap<String, LedgerTransaction> nextById =
          new TreeMap<String, LedgerTransaction>(baseById);
      NavigableMap<String, LedgerTransaction> nextByKey =
          new TreeMap<String, LedgerTransaction>(baseByKey);
      Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount =
          new TreeMap<String, NavigableMap<String, LedgerTransaction>>(baseByAccount);
      NavigableMap<String, LedgerTransaction> nextAccountTransactions =
          new TreeMap<String, LedgerTransaction>(accountTransactions);
      nextAccountTransactions.put(transaction.transactionId(), transaction);
      nextByAccount.put(transaction.accountId(), nextAccountTransactions);
      nextById.put(transaction.transactionId(), transaction);
      nextByKey.put(transaction.idempotencyKey(), transaction);
      return CandidateBuild.prepared(
          new Candidate(
              nextById,
              nextByKey,
              nextByAccount,
              baseById,
              baseByKey,
              baseByAccount,
              candidateProjection));
    } catch (ArithmeticException exception) {
      return CandidateBuild.rejected(
          LedgerError.of(LedgerErrorCode.ACCOUNTING_OVERFLOW, exception.getMessage()));
    }
  }

  /** 验证请求身份、生成、版本和活动暂存预留。 */
  private LedgerError validateAtomicRequests(
      List<LedgerAtomicTransactionRequestV1> requests, GenerationId currentGeneration) {
    for (LedgerAtomicTransactionRequestV1 request : requests) {
      if (request == null) {
        return LedgerError.of(LedgerErrorCode.NULL_TRANSACTION, "Atomic request must not be null");
      }
      LedgerTransaction transaction = request.transaction();
      LedgerError validation = validate(transaction);
      if (validation != null) {
        return validation;
      }
      if (!request.expectedGenerationId().equals(currentGeneration)) {
        return LedgerError.of(
            LedgerErrorCode.STAGING_GENERATION_MISMATCH,
            "Atomic request generation does not match the current ledger generation");
      }
      if (!request.expectedLedgerVersion().equals(currentVersionLocked(transaction.accountId()))) {
        return LedgerError.of(
            LedgerErrorCode.STAGING_VERSION_MISMATCH,
            "Atomic request version does not match the account partition");
      }
      if (activeReservation(stagingByTransactionId.get(transaction.transactionId())) != null
          || activeReservation(stagingByIdempotencyKey.get(transaction.idempotencyKey())) != null) {
        return LedgerError.of(
            LedgerErrorCode.STAGING_STALE,
            "Atomic request identity is reserved by a staged candidate");
      }
    }
    return null;
  }

  /** 根据一个共享的、未发布的批次基础构建所有候选交易。 */
  private BatchBuild buildAtomicBatch(List<LedgerAtomicTransactionRequestV1> requests) {
    NavigableMap<String, LedgerTransaction> nextById =
        new TreeMap<String, LedgerTransaction>(byTransactionId);
    NavigableMap<String, LedgerTransaction> nextByKey =
        new TreeMap<String, LedgerTransaction>(byIdempotencyKey);
    Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount =
        new TreeMap<String, NavigableMap<String, LedgerTransaction>>(byAccountId);
    Map<String, Long> logicalVersions = new TreeMap<String, Long>();
    for (LedgerAtomicTransactionRequestV1 request : requests) {
      LedgerTransaction transaction = request.transaction();
      long expectedVersion = request.expectedLedgerVersion().value();
      Long priorVersion = logicalVersions.get(transaction.accountId());
      long currentVersion =
          priorVersion == null
              ? transactionIds(nextByAccount.get(transaction.accountId()))
              : priorVersion.longValue();
      if (expectedVersion != currentVersion) {
        return BatchBuild.rejected(
            LedgerError.of(
                LedgerErrorCode.STAGING_VERSION_MISMATCH,
                "Atomic batch account version is not contiguous"));
      }
      LedgerTransaction existingById = nextById.get(transaction.transactionId());
      if (existingById != null) {
        return BatchBuild.rejected(
            LedgerError.of(
                LedgerErrorCode.TRANSACTION_ID_CONFLICT,
                "Atomic batch reuses a transaction identity"));
      }
      LedgerTransaction existingByKey = nextByKey.get(transaction.idempotencyKey());
      if (existingByKey != null) {
        return BatchBuild.rejected(
            LedgerError.of(
                LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
                "Atomic batch reuses an idempotency key"));
      }
      CandidateBuild candidateBuild =
          buildCandidate(transaction, nextById, nextByKey, nextByAccount);
      if (candidateBuild.error != null) {
        return BatchBuild.rejected(candidateBuild.error);
      }
      nextById = candidateBuild.candidate.nextById;
      nextByKey = candidateBuild.candidate.nextByKey;
      nextByAccount = candidateBuild.candidate.nextByAccount;
      logicalVersions.put(transaction.accountId(), Long.valueOf(currentVersion + 1L));
    }
    return BatchBuild.prepared(
        new BatchCandidate(
            nextById, nextByKey, nextByAccount, byTransactionId, byIdempotencyKey, byAccountId));
  }

  /** 从显式索引映射中返回一个帐户交易计数。 */
  private static int transactionIds(NavigableMap<String, LedgerTransaction> accountTransactions) {
    return accountTransactions == null ? 0 : accountTransactions.size();
  }

  /** 测试每个批次索引是否仍指向私有暂定状态。 */
  private boolean matchesBatchState(BatchCandidate candidate) {
    return byTransactionId == candidate.nextById
        && byIdempotencyKey == candidate.nextByKey
        && byAccountId == candidate.nextByAccount;
  }

  /** 验证最终批次是否包含预期版本的每个请求的事务。 */
  private static boolean atomicVersionsMatch(
      List<LedgerAtomicTransactionRequestV1> requests,
      Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount) {
    for (LedgerAtomicTransactionRequestV1 request : requests) {
      NavigableMap<String, LedgerTransaction> account =
          nextByAccount.get(request.transaction().accountId());
      LedgerTransaction transaction =
          account == null ? null : account.get(request.transaction().transactionId());
      if (!request.transaction().equals(transaction)) {
        return false;
      }
    }
    return true;
  }

  /** 如果暂定批次仍然是最新的，则恢复所有分类帐索引。 */
  private boolean restoreBatch(BatchCandidate candidate) {
    if (byTransactionId == candidate.baseById
        && byIdempotencyKey == candidate.baseByKey
        && byAccountId == candidate.baseByAccount) {
      return true;
    }
    if (byTransactionId != candidate.nextById
        || byIdempotencyKey != candidate.nextByKey
        || byAccountId != candidate.nextByAccount) {
      return false;
    }
    byTransactionId = candidate.baseById;
    byIdempotencyKey = candidate.baseByKey;
    byAccountId = candidate.baseByAccount;
    return true;
  }

  /** 始终尝试回调回滚并在失败时返回保守的恢复证据。 */
  private static LedgerAtomicCommitResultV1 rollbackAtomicFailure(
      LedgerAtomicPublicationV1 publication, LedgerError error, String ledgerEvidence) {
    String evidence = ledgerEvidence;
    try {
      publication.rollback();
    } catch (RuntimeException exception) {
      evidence =
          evidence == null
              ? "publication=rollback-failed"
              : evidence + ",publication=rollback-failed";
    }
    return evidence == null
        ? LedgerAtomicCommitResultV1.rejected(error)
        : LedgerAtomicCommitResultV1.recoveryRequired(
            LedgerError.of(LedgerErrorCode.ATOMIC_RECOVERY_REQUIRED, error.toString()), evidence);
  }

  private void publish(Candidate candidate) {
    byTransactionId = candidate.nextById;
    byIdempotencyKey = candidate.nextByKey;
    byAccountId = candidate.nextByAccount;
  }

  /** 测试候选人准备的每个索引参考是否仍然是最新的。 */
  private boolean matchesBaseState(Candidate candidate) {
    return candidate.projection != null
        && candidate.baseById == byTransactionId
        && candidate.baseByKey == byIdempotencyKey
        && candidate.baseByAccount == byAccountId;
  }

  private static long maxTick(NavigableMap<String, LedgerTransaction> accountTransactions) {
    long maximum = Long.MIN_VALUE;
    for (LedgerTransaction transaction : accountTransactions.values()) {
      maximum = Math.max(maximum, transaction.tick());
    }
    return maximum;
  }

  private static LedgerError validate(LedgerTransaction transaction) {
    if (transaction == null) {
      return LedgerError.of(LedgerErrorCode.NULL_TRANSACTION);
    }
    if (transaction.status() != LedgerStatus.COMMITTED) {
      return LedgerError.of(
          LedgerErrorCode.INVALID_TRANSACTION_STATUS,
          "Only COMMITTED transactions can enter the Stage 1A ledger");
    }
    if (transaction.postings().size() < 2) {
      return LedgerError.of(LedgerErrorCode.INVALID_POSTING, "At least two postings are required");
    }

    Money debitTotal = Money.zero();
    Money creditTotal = Money.zero();
    for (int index = 0; index < transaction.postings().size(); index++) {
      LedgerPosting posting = transaction.postings().get(index);
      if (posting.accountCode().isControlAccount()) {
        return LedgerError.of(
            LedgerErrorCode.CASH_CONTROL_POSTING_FORBIDDEN,
            "CASH_CONTROL cannot be posted directly");
      }
      if (posting.debit().isNegative() || posting.credit().isNegative()) {
        return LedgerError.of(
            LedgerErrorCode.INVALID_POSTING, "Posting amount must be non-negative");
      }
      if (posting.debit().isPositive() == posting.credit().isPositive()) {
        return LedgerError.of(
            LedgerErrorCode.INVALID_POSTING, "Exactly one posting side must be strictly positive");
      }
      if (index > 0 && transaction.postings().get(index - 1).equals(posting)) {
        return LedgerError.of(
            LedgerErrorCode.DUPLICATE_POSTING, "Duplicate posting is not allowed");
      }
      debitTotal = debitTotal.plus(posting.debit());
      creditTotal = creditTotal.plus(posting.credit());
    }
    if (!debitTotal.equals(creditTotal)) {
      return LedgerError.of(
          LedgerErrorCode.UNBALANCED_TRANSACTION, "Debit and credit totals differ");
    }
    LedgerError fenceError = validateTerminationFence(transaction);
    if (fenceError != null) {
      return fenceError;
    }
    return null;
  }

  /** 标记并构建嵌套账本突变的结构化拒绝。 */
  private LedgerError nestedMutationError() {
    AtomicContext context = atomicContext.get();
    if (context != null) {
      context.nestedAttempted = true;
    }
    return LedgerError.of(
        LedgerErrorCode.ATOMIC_REENTRANT_OPERATION,
        "Nested ledger mutation is forbidden inside an atomic publication callback");
  }

  private static LedgerError validateTerminationFence(LedgerTransaction transaction) {
    boolean hasHash = transaction.terminationBatchIdentityHash().isPresent();
    boolean hasVersion = transaction.settlementCashflowVersion().isPresent();
    if (hasHash != hasVersion) {
      return LedgerError.of(
          LedgerErrorCode.INVALID_AUDIT_FENCE,
          "Transaction termination hash and version must be paired");
    }
    if (transaction.kind() == LedgerTransactionKind.TERMINATION_SETTLEMENT
        && (!hasHash || !hasVersion)) {
      return LedgerError.of(
          LedgerErrorCode.INVALID_AUDIT_FENCE,
          "TERMINATION_SETTLEMENT requires a complete termination audit fence");
    }
    for (LedgerPosting posting : transaction.postings()) {
      boolean postingHasHash = posting.terminationBatchIdentityHash().isPresent();
      boolean postingHasVersion = posting.settlementCashflowVersion().isPresent();
      if (postingHasHash != postingHasVersion || postingHasHash != hasHash) {
        return LedgerError.of(
            LedgerErrorCode.INVALID_AUDIT_FENCE,
            "Every posting must repeat the transaction audit fence");
      }
      if (hasHash
          && (!transaction
                  .terminationBatchIdentityHash()
                  .get()
                  .equals(posting.terminationBatchIdentityHash().get())
              || transaction.settlementCashflowVersion().getAsInt()
                  != posting.settlementCashflowVersion().getAsInt())) {
        return LedgerError.of(
            LedgerErrorCode.INVALID_AUDIT_FENCE,
            "Posting audit fence differs from its transaction");
      }
    }
    if (hasHash) {
      String expectedSource =
          "sector_bourse.termination-batch/"
              + transaction.terminationBatchIdentityHash().get()
              + "/v"
              + transaction.settlementCashflowVersion().getAsInt();
      if (!transaction.sourceBusinessKey().isPresent()
          || !expectedSource.equals(transaction.sourceBusinessKey().get())) {
        return LedgerError.of(
            LedgerErrorCode.INVALID_AUDIT_FENCE, "Termination sourceBusinessKey is not canonical");
      }
    }
    return null;
  }

  private static LedgerCommitResult reject(LedgerErrorCode code, String diagnostic) {
    return LedgerCommitResult.rejected(LedgerError.of(code, diagnostic));
  }

  /** 为一笔账本交易准备下一个索引和预测。 */
  private static final class Candidate {
    /** 新的全球交易指数。 */
    private final NavigableMap<String, LedgerTransaction> nextById;

    /** 新的全球幂等指数。 */
    private final NavigableMap<String, LedgerTransaction> nextByKey;

    /** 新帐户分区。 */
    private final Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount;

    /** 用于检测干预发布的基本全局事务索引。 */
    private final NavigableMap<String, LedgerTransaction> baseById;

    /** 用于检测干预发布的基本全局幂等性索引。 */
    private final NavigableMap<String, LedgerTransaction> baseByKey;

    /** 用于检测干预发布的基本帐户分区。 */
    private final Map<String, NavigableMap<String, LedgerTransaction>> baseByAccount;

    /** 完全验证的账户预测保留在私人候选人内部。 */
    private final AccountProjection projection;

    /** 创建一个完整的私人候选人。 */
    private Candidate(
        NavigableMap<String, LedgerTransaction> nextById,
        NavigableMap<String, LedgerTransaction> nextByKey,
        Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount,
        NavigableMap<String, LedgerTransaction> baseById,
        NavigableMap<String, LedgerTransaction> baseByKey,
        Map<String, NavigableMap<String, LedgerTransaction>> baseByAccount,
        AccountProjection projection) {
      this.nextById = nextById;
      this.nextByKey = nextByKey;
      this.nextByAccount = nextByAccount;
      this.baseById = baseById;
      this.baseByKey = baseByKey;
      this.baseByAccount = baseByAccount;
      this.projection = projection;
    }
  }

  /** 一批原子账本的最终索引和准确的基础引用。 */
  private static final class BatchCandidate {
    /** 最终全球交易指数。 */
    private final NavigableMap<String, LedgerTransaction> nextById;

    /** 最终的全局幂等性指数。 */
    private final NavigableMap<String, LedgerTransaction> nextByKey;

    /** 最终帐户分区。 */
    private final Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount;

    /** 精确的先前全球交易索引。 */
    private final NavigableMap<String, LedgerTransaction> baseById;

    /** 精确的先验全局幂等性指数。 */
    private final NavigableMap<String, LedgerTransaction> baseByKey;

    /** 精确的先前帐户分区。 */
    private final Map<String, NavigableMap<String, LedgerTransaction>> baseByAccount;

    /** 创建一个完整的批次候选。 */
    private BatchCandidate(
        NavigableMap<String, LedgerTransaction> nextById,
        NavigableMap<String, LedgerTransaction> nextByKey,
        Map<String, NavigableMap<String, LedgerTransaction>> nextByAccount,
        NavigableMap<String, LedgerTransaction> baseById,
        NavigableMap<String, LedgerTransaction> baseByKey,
        Map<String, NavigableMap<String, LedgerTransaction>> baseByAccount) {
      this.nextById = nextById;
      this.nextByKey = nextByKey;
      this.nextByAccount = nextByAccount;
      this.baseById = baseById;
      this.baseByKey = baseByKey;
      this.baseByAccount = baseByAccount;
    }
  }

  /** 一个正在进行的原子发布回调的每线程状态。 */
  private static final class AtomicContext {
    /** 回调是否尝试任何嵌套账本变更。 */
    private boolean nestedAttempted;
  }

  /** 原子批量构建成功或结构化拒绝。 */
  private static final class BatchBuild {
    /** 成功后准备批次。 */
    private final BatchCandidate candidate;

    /** 不成功就是结构性失败。 */
    private final LedgerError error;

    /** 创建一个独特的批量构建结果。 */
    private BatchBuild(BatchCandidate candidate, LedgerError error) {
      this.candidate = candidate;
      this.error = error;
    }

    /** 创建成功的批次。 */
    private static BatchBuild prepared(BatchCandidate candidate) {
      return new BatchBuild(candidate, null);
    }

    /** 创建拒绝的批次。 */
    private static BatchBuild rejected(LedgerError error) {
      return new BatchBuild(null, error);
    }
  }

  /** 候选构建成功或结构化拒绝。 */
  private static final class CandidateBuild {
    /** 成功后准备候选人。 */
    private final Candidate candidate;

    /** 不成功就是结构性失败。 */
    private final LedgerError error;

    /** 创建一个独特的候选构建结果。 */
    private CandidateBuild(Candidate candidate, LedgerError error) {
      this.candidate = candidate;
      this.error = error;
    }

    /** 创建成功的构建结果。 */
    private static CandidateBuild prepared(Candidate candidate) {
      return new CandidateBuild(candidate, null);
    }

    /** 创建被拒绝的构建结果。 */
    private static CandidateBuild rejected(LedgerError error) {
      return new CandidateBuild(null, error);
    }
  }

  /** 私人阶段的候选人生命周期。 */
  private enum StagingState {
    /** 候选人有资格获得一次最终提交或放弃。 */
    PREPARED,

    /** 候选者在聚合屏障后面发布，并且可能被回滚或最终确定。 */
    TENTATIVE,

    /** 候选结果已发布，并保留其原始结果。 */
    COMMITTED,

    /** 候选人在发布前被丢弃或被屏蔽。 */
    DISCARDED
  }

  /** 候选人加上令牌保留的所有预先构建的公共结果。 */
  private static final class StagingCandidate {
    /** 提交和丢弃接受的精确不透明功能对象。 */
    private final LedgerStagingToken token;

    /** 不可变的交易有效负载。 */
    private LedgerTransaction transaction;

    /** 预计节省一代。 */
    private GenerationId expectedGeneration;

    /** 预期的帐户分区版本。 */
    private LedgerPartitionVersion expectedVersion;

    /** 准备好账本索引。 */
    private Candidate candidate;

    /** 可重复使用的准备结果。 */
    private LedgerStagingResult preparedResult;

    /** 可重用的提交结果。 */
    private LedgerStagingResult committedResult;

    /** 可重复使用的丢弃结果。 */
    private LedgerStagingResult discardedResult;

    /** 当前的私人候选人生命周期。 */
    private StagingState state;

    /** 创建一名准备好的自修候选人。 */
    private StagingCandidate(
        LedgerStagingToken token,
        LedgerTransaction transaction,
        GenerationId expectedGeneration,
        LedgerPartitionVersion expectedVersion,
        Candidate candidate,
        LedgerStagingResult preparedResult,
        LedgerStagingResult committedResult,
        LedgerStagingResult discardedResult) {
      this.token = token;
      this.transaction = transaction;
      this.expectedGeneration = expectedGeneration;
      this.expectedVersion = expectedVersion;
      this.candidate = candidate;
      this.preparedResult = preparedResult;
      this.committedResult = committedResult;
      this.discardedResult = discardedResult;
      this.state = StagingState.PREPARED;
    }

    /** 发布大量准备参考，同时保留原始提交的结果。 */
    private void markCommitted() {
      if (state != StagingState.PREPARED && state != StagingState.TENTATIVE) {
        throw new IllegalStateException("staged candidate is already terminal");
      }
      state = StagingState.COMMITTED;
      clearPreparation();
      discardedResult = null;
    }

    /** 将候选标记为暂时发布，同时保留回滚索引。 */
    private void markTentative() {
      requirePrepared();
      state = StagingState.TENTATIVE;
      preparedResult = null;
    }

    /** 释放大量准备参考，同时保留丢弃的逻辑删除结果。 */
    private void markDiscarded() {
      if (state != StagingState.PREPARED && state != StagingState.TENTATIVE) {
        throw new IllegalStateException("staged candidate is already terminal");
      }
      state = StagingState.DISCARDED;
      clearPreparation();
      committedResult = null;
    }

    /** 在终端转换后清除每个仅候选引用。 */
    private void clearPreparation() {
      transaction = null;
      expectedGeneration = null;
      expectedVersion = null;
      candidate = null;
      preparedResult = null;
    }

    /** 要求候选人仅被终止一次。 */
    private void requirePrepared() {
      if (state != StagingState.PREPARED) {
        throw new IllegalStateException("staged candidate is already terminal");
      }
    }
  }
}
