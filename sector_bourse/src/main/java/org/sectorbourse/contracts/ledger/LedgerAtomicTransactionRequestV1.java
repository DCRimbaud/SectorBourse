// 原子账本批次中单笔事务的不可变请求，携带完整事务、期望的持久化代次与账户分区版本。
// 期望值在共享聚合屏障持有期间再次检查以实现围栏；transaction() 返回防御性副本，
// 请求仅存在于进程内，绝不作为持久化令牌。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 原子账本批次中单笔事务的不可变预校验请求。
 *
 * <p>在共享聚合屏障保持持有期间，再次检查期望的代次与账户分区版本。 请求是进程本地的，绝不是持久化令牌。
 */
public final class LedgerAtomicTransactionRequestV1 {
  /** 完整构建的已提交事务。 */
  private final LedgerTransaction transaction;

  /** 期望的持久化保存代次。 */
  private final GenerationId expectedGenerationId;

  /** 期望的账户分区版本。 */
  private final LedgerPartitionVersion expectedLedgerVersion;

  /**
   * 创建一个带围栏的账本批次请求。
   *
   * @param transaction 完整构建的已提交事务
   * @param expectedGenerationId 期望的持久化保存代次
   * @param expectedLedgerVersion 期望的账户分区版本
   * @throws NullPointerException 如果某个参数为 {@code null}
   */
  public LedgerAtomicTransactionRequestV1(
      LedgerTransaction transaction,
      GenerationId expectedGenerationId,
      LedgerPartitionVersion expectedLedgerVersion) {
    this.transaction = Objects.requireNonNull(transaction, "transaction");
    this.expectedGenerationId =
        Objects.requireNonNull(expectedGenerationId, "expectedGenerationId");
    this.expectedLedgerVersion =
        Objects.requireNonNull(expectedLedgerVersion, "expectedLedgerVersion");
  }

  /**
   * 返回完整构建的事务。
   *
   * @return 不可变事务
   */
  public LedgerTransaction transaction() {
    return transaction.copy();
  }

  /**
   * 返回期望的保存代次。
   *
   * @return 代次围栏
   */
  public GenerationId expectedGenerationId() {
    return expectedGenerationId;
  }

  /**
   * 返回期望的账户分区版本。
   *
   * @return 账本版本围栏
   */
  public LedgerPartitionVersion expectedLedgerVersion() {
    return expectedLedgerVersion;
  }
}
