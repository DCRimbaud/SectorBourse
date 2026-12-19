// 单次离线市场命令尝试的不可变外层结果，不持久化、不参与规范哈希。
// 不变量：REJECTED 时回执为空且必须给出 reasonCode；COMMITTED/REPLAYED 时
// 必须携带同类型回执与根观测，且回执 committedRootSequence 不得新于 observedRootSequence。
// 根观测三元组（序号、哈希、阶段）存在性必须一致，空仓库时序号为 -1。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 一次离线市场命令尝试的不可变外层结果。
 *
 * <p>结果包含命令状态、可选回执、拒绝原因，以及协调器在命令解决后观察到的根。 该值不持久化，也不参与任何规范对象哈希。已提交或已重放结果必须包含根观测、
 * 同命令类型的回执，且回执序号不得新于观察到的根。
 */
public final class OfflineMarketCommandResultV1 {
  private final OfflineMarketCommandStatusV1 status;
  private final OfflineMarketCommandKindV1 commandKind;
  private final Optional<OfflineMarketCommandReceiptV1> receipt;
  private final long observedRootSequence;
  private final Optional<NonGenesisHashRefV1> observedRootHash;
  private final Optional<OfflineMarketPhaseV1> observedRootPhase;
  private final Optional<OfflineMarketReasonCodeV1> reasonCode;

  /**
   * 创建一个经过验证的不可变命令结果。
   *
   * @param status 外层命令状态
   * @param commandKind 已处理的命令类型
   * @param receipt 提交或重放时的原始回执
   * @param observedRootSequence 权威根序号，空仓库时为 {@code -1}
   * @param observedRootHash 权威根哈希
   * @param observedRootPhase 权威根阶段
   * @param reasonCode 稳定拒绝原因
   * @throws NullPointerException 当参数或已存在的可选值为 {@code null} 时
   * @throws IllegalArgumentException 当状态、回执、原因、命令类型、序号或根观测字段冲突时
   */
  public OfflineMarketCommandResultV1(
      OfflineMarketCommandStatusV1 status,
      OfflineMarketCommandKindV1 commandKind,
      Optional<OfflineMarketCommandReceiptV1> receipt,
      long observedRootSequence,
      Optional<NonGenesisHashRefV1> observedRootHash,
      Optional<OfflineMarketPhaseV1> observedRootPhase,
      Optional<OfflineMarketReasonCodeV1> reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.commandKind = Objects.requireNonNull(commandKind, "commandKind");
    this.receipt = Objects.requireNonNull(receipt, "receipt");
    this.observedRootSequence = observedRootSequence;
    this.observedRootHash = Objects.requireNonNull(observedRootHash, "observedRootHash");
    this.observedRootPhase = Objects.requireNonNull(observedRootPhase, "observedRootPhase");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    requirePresentOptionalValue(receipt, "receipt");
    requirePresentOptionalValue(observedRootHash, "observedRootHash");
    requirePresentOptionalValue(observedRootPhase, "observedRootPhase");
    requirePresentOptionalValue(reasonCode, "reasonCode");
    validateObservedRoot();
    validateStatus();
  }

  /**
   * 返回外层命令状态。
   *
   * @return 命令状态
   */
  public OfflineMarketCommandStatusV1 status() {
    return status;
  }

  /**
   * 返回已处理的命令类型。
   *
   * @return 命令类型
   */
  public OfflineMarketCommandKindV1 commandKind() {
    return commandKind;
  }

  /**
   * 返回提交或重放时的原始回执。
   *
   * @return 提交或重放时存在回执，否则为空
   */
  public Optional<OfflineMarketCommandReceiptV1> receipt() {
    return receipt;
  }

  /**
   * 返回协调器观察到的权威根序号。
   *
   * @return 非负序号；空仓库时为 {@code -1}
   */
  public long observedRootSequence() {
    return observedRootSequence;
  }

  /**
   * 返回协调器观察到的权威根哈希。
   *
   * @return 存在根时为非创世根哈希，否则为空
   */
  public Optional<NonGenesisHashRefV1> observedRootHash() {
    return observedRootHash;
  }

  /**
   * 返回协调器观察到的权威根阶段。
   *
   * @return 存在根时为根阶段，否则为空
   */
  public Optional<OfflineMarketPhaseV1> observedRootPhase() {
    return observedRootPhase;
  }

  /**
   * 返回稳定拒绝原因。
   *
   * @return 仅拒绝命令存在原因
   */
  public Optional<OfflineMarketReasonCodeV1> reasonCode() {
    return reasonCode;
  }

  private void validateObservedRoot() {
    if (observedRootSequence < -1L) {
      throw new IllegalArgumentException("observedRootSequence must be at least -1");
    }
    boolean rootPresent = observedRootSequence >= 0L;
    if (rootPresent != observedRootHash.isPresent()
        || rootPresent != observedRootPhase.isPresent()) {
      throw new IllegalArgumentException(
          "observed root sequence, hash, and phase presence must agree");
    }
  }

  private void validateStatus() {
    if (status == OfflineMarketCommandStatusV1.REJECTED) {
      if (receipt.isPresent() || !reasonCode.isPresent()) {
        throw new IllegalArgumentException(
            "rejected command requires an empty receipt and present reasonCode");
      }
      return;
    }
    if (!receipt.isPresent() || reasonCode.isPresent()) {
      throw new IllegalArgumentException(
          "committed or replayed command requires a receipt and empty reasonCode");
    }
    OfflineMarketCommandReceiptV1 committedReceipt = receipt.get();
    if (commandKind != committedReceipt.commandKind()) {
      throw new IllegalArgumentException("commandKind must equal receipt.commandKind");
    }
    if (observedRootSequence < 0L) {
      throw new IllegalArgumentException("committed or replayed command requires an observed root");
    }
    if (committedReceipt.committedRootSequence() > observedRootSequence) {
      throw new IllegalArgumentException(
          "receipt committed root sequence must not exceed observed root sequence");
    }
  }

  private static void requirePresentOptionalValue(Optional<?> value, String label) {
    if (value.isPresent()) {
      Objects.requireNonNull(value.get(), label + " value");
    }
  }
}
