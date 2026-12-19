// 单个离线市场对象哈希校验结果的不可变载体，记录比较状态、对象种类、存储哈希与重算哈希。
// 边界：仅报告对象本地的哈希比较结果，不断言子对象存在性、父子哈希一致性或候选 DAG 有效性。
// 失败条件：任一字段为 null 时构造抛出 NullPointerException。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;

/**
 * 对单个离线市场对象存储的规范哈希进行校验后的不可变结果。
 *
 * <p>该结果仅报告对象本地的校验情况。它不断言被引用的子 对象是否存在、父子哈希是否一致，或完整候选 DAG 是否有效。
 */
public final class OfflineMarketObjectHashVerificationResultV1 {
  private final OfflineMarketVerificationStatusV1 status;
  private final OfflineMarketObjectKindV1 objectKind;
  private final NonGenesisHashRefV1 storedHash;
  private final NonGenesisHashRefV1 recomputedHash;

  OfflineMarketObjectHashVerificationResultV1(
      OfflineMarketVerificationStatusV1 status,
      OfflineMarketObjectKindV1 objectKind,
      NonGenesisHashRefV1 storedHash,
      NonGenesisHashRefV1 recomputedHash) {
    this.status = Objects.requireNonNull(status, "status");
    this.objectKind = Objects.requireNonNull(objectKind, "objectKind");
    this.storedHash = Objects.requireNonNull(storedHash, "storedHash");
    this.recomputedHash = Objects.requireNonNull(recomputedHash, "recomputedHash");
  }

  /**
   * 返回对象本地的哈希比较状态。
   *
   * @return 当存储的哈希与重新计算的哈希相等时为 {@code MATCH}，否则为 {@code MISMATCH}
   */
  public OfflineMarketVerificationStatusV1 status() {
    return status;
  }

  /**
   * 返回已校验的离线对象种类。
   *
   * @return 稳定的离线对象种类
   */
  public OfflineMarketObjectKindV1 objectKind() {
    return objectKind;
  }

  /**
   * 返回被校验对象存储的规范哈希。
   *
   * @return 非创世存储哈希
   */
  public NonGenesisHashRefV1 storedHash() {
    return storedHash;
  }

  /**
   * 返回从被校验对象重新计算得到的规范哈希。
   *
   * @return 非创世重算哈希
   */
  public NonGenesisHashRefV1 recomputedHash() {
    return recomputedHash;
  }
}
