/*
 * 职责：为共享 barrier 的调用方暂存账本交易，并在 prepare/publish 阶段保持 owner 引用闭合。
 * 不变量：同一 staging 只能发布一次；过期 generation/version 或失败发布不得污染已提交账本。
 */

package org.sectorbourse.modules.accounting;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerStagingPort;
import org.sectorbourse.contracts.ledger.LedgerStagingResult;
import org.sectorbourse.contracts.ledger.LedgerStagingToken;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 窄分阶段账本端口的内存中实现。
 *
 * <p>适配器与直接账本提交共享 {@link InMemoryLedgerService} 监视器。它 因此会看到相同的代围栏、帐户分区版本、全局身份，以及
 * 候选索引，无需引入第二个分类账或持久性依赖。准备好了 交易和预测在最终提交发布之前保持私密。来电者不得 持久化令牌；它们是进程本地协调器功能。
 */
public final class InMemoryLedgerStaging implements LedgerStagingPort, LedgerAtomicStagingPort {
  /** 账本服务仍然是承诺账本状态的唯一所有者。 */
  private final InMemoryLedgerService ledger;

  /** 当前保存生成栅栏的只读源。 */
  private final Supplier<GenerationId> generationSupplier;

  /** 分阶段发布和读取需要精确的账本所有者屏障。 */
  private final MutationBarrierV1 mutationBarrier;

  /**
   * 针对一个固定的保存生成创建暂存。
   *
   * @param ledger 拥有提交状态的账本服务
   * @param generationId 当前十位保存生成
   * @param mutationBarrier 精确屏障由 {@code ledger} 拥有
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果屏障是不同的实例
   */
  public InMemoryLedgerStaging(
      InMemoryLedgerService ledger, GenerationId generationId, MutationBarrierV1 mutationBarrier) {
    this(
        ledger,
        fixedGeneration(Objects.requireNonNull(generationId, "generationId")),
        mutationBarrier);
  }

  /**
   * 针对实时生成源创建舞台。
   *
   * <p>在持有账本监视器时读取供应商。它必须返回相同的不可变的 当前保护所属账本且不得改变账本状态的生成对象。
   *
   * @param ledger 拥有提交状态的账本服务
   * @param generationSupplier 当前一代供应商
   * @param mutationBarrier 精确屏障由 {@code ledger} 拥有
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果屏障是不同的实例
   */
  public InMemoryLedgerStaging(
      InMemoryLedgerService ledger,
      Supplier<GenerationId> generationSupplier,
      MutationBarrierV1 mutationBarrier) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.generationSupplier = Objects.requireNonNull(generationSupplier, "generationSupplier");
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    if (ledger.mutationBarrier() != mutationBarrier) {
      throw new IllegalArgumentException("mutationBarrier must be the exact ledger owner barrier");
    }
  }

  /** {@inheritDoc} */
  @Override
  public LedgerStagingResult prepare(
      LedgerTransaction transaction,
      GenerationId expectedGenerationId,
      LedgerPartitionVersion expectedLedgerVersion) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      GenerationId currentGeneration = currentGeneration();
      return ledger.prepareStaged(
          transaction, expectedGenerationId, currentGeneration, expectedLedgerVersion);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public LedgerStagingResult commit(LedgerStagingToken token) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return ledger.commitStaged(token, currentGeneration());
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public LedgerAtomicCommitResultV1 executeAtomically(
      List<LedgerAtomicTransactionRequestV1> requests, LedgerAtomicPublicationV1 publication) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return ledger.executeAtomicBatch(requests, currentGeneration(), publication);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public LedgerStagingResult discard(LedgerStagingToken token) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return ledger.discardStaged(token);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public LedgerPartitionVersion currentVersion(String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return ledger.currentVersion(accountId);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<LedgerTransaction> findCommittedTransaction(
      String accountId, String transactionId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return ledger.findByTransactionId(accountId, transactionId);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /**
   * 用于封装内引导程序的封装专用固定生成布线工厂。
   *
   * @param ledger 账本所有者
   * @param generationId 当前一代
   * @param mutationBarrier 精确的账本所有者屏障
   * @return 经过验证的分段适配器
   */
  static InMemoryLedgerStaging wireFixedGeneration(
      InMemoryLedgerService ledger, GenerationId generationId, MutationBarrierV1 mutationBarrier) {
    return new InMemoryLedgerStaging(ledger, generationId, mutationBarrier);
  }

  /**
   * 用于封装内引导程序的封装专用实时生成布线工厂。
   *
   * @param ledger 账本所有者
   * @param generationSupplier 当前一代供应商
   * @param mutationBarrier 精确的账本所有者屏障
   * @return 经过验证的分段适配器
   */
  static InMemoryLedgerStaging wireLiveGeneration(
      InMemoryLedgerService ledger,
      Supplier<GenerationId> generationSupplier,
      MutationBarrierV1 mutationBarrier) {
    return new InMemoryLedgerStaging(ledger, generationSupplier, mutationBarrier);
  }

  /** 在持有账本监视器的同时读取并验证当前生成。 */
  private GenerationId currentGeneration() {
    GenerationId generation = generationSupplier.get();
    if (generation == null) {
      throw new IllegalStateException("generation supplier returned null");
    }
    return generation;
  }

  /** 创建一个始终返回所提供的一代的供应商。 */
  private static Supplier<GenerationId> fixedGeneration(GenerationId generationId) {
    return new Supplier<GenerationId>() {
      /** {@inheritDoc} */
      @Override
      public GenerationId get() {
        return generationId;
      }
    };
  }
}
