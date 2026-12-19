// 单条已提交离线市场命令的不可变回执，构造时派生规范回执哈希 receiptHash。
// 有意排除已提交根哈希、候选哈希、条目哈希与重放状态，避免循环引用或混入外层状态。
// 不变量：首条命令 previousRootSequence 为 -1 且 previousRootHash 为空，
// committedRootSequence 与 committedDayId 非负，eventTick 仅非开日命令存在且非负。
// equals/hashCode 按哈希值逐字段比较，跨对象一致性由后续 DAG 校验器验证。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 针对单条已提交离线市场命令的不可变回执核心。
 *
 * <p>该回执有意排除已提交的根哈希、候选哈希、条目哈希以及 重放状态。这些值会引入循环，或将外层调用状态混入持久化的 命令证据。与条目的跨对象相等性由后续的 DAG 校验器验证。
 */
public final class OfflineMarketCommandReceiptV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final NonGenesisHashRefV1 commitId;
  private final OfflineMarketCommandKindV1 commandKind;
  private final NonGenesisHashRefV1 requestKeyHash;
  private final NonGenesisHashRefV1 payloadHash;
  private final NonGenesisHashRefV1 headerHash;
  private final long previousRootSequence;
  private final Optional<HashRefV1> previousRootHash;
  private final long committedRootSequence;
  private final long committedDayId;
  private final OfflineMarketPhaseV1 committedPhase;
  private final OptionalLong eventTick;
  private final NonGenesisHashRefV1 receiptHash;

  private OfflineMarketCommandReceiptV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 commitId,
      OfflineMarketCommandKindV1 commandKind,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 headerHash,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash,
      long committedRootSequence,
      long committedDayId,
      OfflineMarketPhaseV1 committedPhase,
      OptionalLong eventTick) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(committedRootSequence, "committedRootSequence");
    OfflineContractValidation.requireNonNegative(committedDayId, "committedDayId");
    OfflineContractValidation.requirePreviousRootReference(
        previousRootSequence, previousRootHash, "previousRootSequence");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.commitId = Objects.requireNonNull(commitId, "commitId");
    this.commandKind = Objects.requireNonNull(commandKind, "commandKind");
    this.requestKeyHash = Objects.requireNonNull(requestKeyHash, "requestKeyHash");
    this.payloadHash = Objects.requireNonNull(payloadHash, "payloadHash");
    this.headerHash = Objects.requireNonNull(headerHash, "headerHash");
    this.previousRootSequence = previousRootSequence;
    this.previousRootHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            previousRootHash, "previousRootHash");
    this.committedRootSequence = committedRootSequence;
    this.committedDayId = committedDayId;
    this.committedPhase = Objects.requireNonNull(committedPhase, "committedPhase");
    this.eventTick =
        OfflineContractValidation.requireOptionalLongNonNegative(eventTick, "eventTick");
    this.receiptHash = OfflineCanonicalHash.commandReceipt(this);
  }

  /**
   * 创建经过校验的不可变命令回执并派生其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param commitId 非创世确定性命令标识
   * @param commandKind 已接受的离线命令种类
   * @param requestKeyHash 非创世请求键承诺
   * @param payloadHash 非创世命令载荷承诺
   * @param headerHash 非创世提交头哈希
   * @param previousRootSequence 前一根序列，首条命令为 {@code -1}
   * @param previousRootHash 可选的非创世前一根哈希
   * @param committedRootSequence 非负的已提交根序列
   * @param committedDayId 非负的已提交市场日标识符
   * @param committedPhase 由已提交根持久化的阶段
   * @param eventTick 可选的非负事件 tick
   * @return 带有派生规范哈希的不可变命令回执
   * @throws NullPointerException 如果必需引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、序列、日、tick 或哈希无效
   */
  public static OfflineMarketCommandReceiptV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 commitId,
      OfflineMarketCommandKindV1 commandKind,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 headerHash,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash,
      long committedRootSequence,
      long committedDayId,
      OfflineMarketPhaseV1 committedPhase,
      OptionalLong eventTick) {
    return new OfflineMarketCommandReceiptV1(
        schemaVersion,
        canonicalEncodingVersion,
        commitId,
        commandKind,
        requestKeyHash,
        payloadHash,
        headerHash,
        previousRootSequence,
        previousRootHash,
        committedRootSequence,
        committedDayId,
        committedPhase,
        eventTick);
  }

  /**
   * 返回模式版本。
   *
   * @return 当前市场模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 当前规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回确定性命令标识。
   *
   * @return 非创世提交标识符
   */
  public NonGenesisHashRefV1 commitId() {
    return commitId;
  }

  /**
   * 返回命令种类。
   *
   * @return 已接受的离线命令种类
   */
  public OfflineMarketCommandKindV1 commandKind() {
    return commandKind;
  }

  /**
   * 返回请求键承诺。
   *
   * @return 非创世请求键哈希
   */
  public NonGenesisHashRefV1 requestKeyHash() {
    return requestKeyHash;
  }

  /**
   * 返回命令载荷承诺。
   *
   * @return 非创世载荷哈希
   */
  public NonGenesisHashRefV1 payloadHash() {
    return payloadHash;
  }

  /**
   * 返回提案头承诺。
   *
   * @return 非创世头哈希
   */
  public NonGenesisHashRefV1 headerHash() {
    return headerHash;
  }

  /**
   * 返回前一根序列。
   *
   * @return 首条命令为 {@code -1}，否则为非负序列
   */
  public long previousRootSequence() {
    return previousRootSequence;
  }

  /**
   * 返回可选的前一根哈希。
   *
   * @return 首条命令为空，否则为非创世哈希
   */
  public Optional<HashRefV1> previousRootHash() {
    return previousRootHash;
  }

  /**
   * 返回已提交根序列。
   *
   * @return 非负的已提交序列
   */
  public long committedRootSequence() {
    return committedRootSequence;
  }

  /**
   * 返回已提交市场日标识符。
   *
   * @return 非负的已提交日 ID
   */
  public long committedDayId() {
    return committedDayId;
  }

  /**
   * 返回已提交阶段。
   *
   * @return 由已提交根持久化的阶段
   */
  public OfflineMarketPhaseV1 committedPhase() {
    return committedPhase;
  }

  /**
   * 返回可选的事件 tick。
   *
   * @return 日开盘为空，否则为非负 tick
   */
  public OptionalLong eventTick() {
    return eventTick;
  }

  /**
   * 返回派生的规范回执哈希。
   *
   * @return 非创世规范回执哈希
   */
  public NonGenesisHashRefV1 receiptHash() {
    return receiptHash;
  }

  /**
   * 比较每个规范回执字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketCommandReceiptV1)) {
      return false;
    }
    OfflineMarketCommandReceiptV1 that = (OfflineMarketCommandReceiptV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && previousRootSequence == that.previousRootSequence
        && committedRootSequence == that.committedRootSequence
        && committedDayId == that.committedDayId
        && commitId.value().equals(that.commitId.value())
        && commandKind == that.commandKind
        && requestKeyHash.value().equals(that.requestKeyHash.value())
        && payloadHash.value().equals(that.payloadHash.value())
        && headerHash.value().equals(that.headerHash.value())
        && optionalHashEquals(previousRootHash, that.previousRootHash)
        && committedPhase == that.committedPhase
        && eventTick.equals(that.eventTick)
        && receiptHash.value().equals(that.receiptHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        commitId.value(),
        commandKind,
        requestKeyHash.value(),
        payloadHash.value(),
        headerHash.value(),
        previousRootSequence,
        optionalHashValue(previousRootHash),
        committedRootSequence,
        committedDayId,
        committedPhase,
        eventTick,
        receiptHash.value());
  }

  private static boolean optionalHashEquals(Optional<HashRefV1> first, Optional<HashRefV1> second) {
    if (first.isPresent() != second.isPresent()) {
      return false;
    }
    return !first.isPresent() || first.get().value().equals(second.get().value());
  }

  private static String optionalHashValue(Optional<HashRefV1> value) {
    return value.isPresent() ? value.get().value() : "";
  }
}
