// 单个离线市场命令的不可变提交头部，提交命令标识、请求键与载荷哈希。
// 携带前根围栏（previousRootSequence/Hash，首个候选为 -1 且哈希为空）与候选根序列、阶段。
// 记录全部输出子哈希（开盘上下文、基础快照、可选流动性快照、冲击状态、流动性日状态、可选日汇总）。
// 构造时校验版本、非负 dayId/tick/序列及可选哈希的创世约束，并派生规范 headerHash。
// 不引用根、回执、条目等对象，跨对象相等性校验由 DAG 验证器完成，执行图保持无环。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 单个离线市场命令的不可变提案指纹。
 *
 * <p>头部提交到命令标识、根防回绕（fencing）以及输出子哈希。它不 引用根、回执、条目、索引或候选，因此执行图保持无环。 头部与这些对象之间的跨对象相等性校验属于 DAG 验证器。
 */
public final class OfflineMarketCommitHeaderV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final NonGenesisHashRefV1 commitId;
  private final OfflineMarketCommandKindV1 commandKind;
  private final NonGenesisHashRefV1 requestKeyHash;
  private final NonGenesisHashRefV1 payloadHash;
  private final String inputGenerationId;
  private final long dayId;
  private final OptionalLong eventTick;
  private final long previousRootSequence;
  private final Optional<HashRefV1> previousRootHash;
  private final long candidateRootSequence;
  private final OfflineMarketPhaseV1 candidatePhase;
  private final NonGenesisHashRefV1 outputOpenContextHash;
  private final NonGenesisHashRefV1 outputBaseSnapshotHash;
  private final Optional<HashRefV1> outputLiquiditySnapshotHash;
  private final NonGenesisHashRefV1 outputImpactStateHash;
  private final NonGenesisHashRefV1 outputLiquidityDayStateHash;
  private final Optional<HashRefV1> outputDaySummaryHash;
  private final NonGenesisHashRefV1 headerHash;

  private OfflineMarketCommitHeaderV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 commitId,
      OfflineMarketCommandKindV1 commandKind,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      String inputGenerationId,
      long dayId,
      OptionalLong eventTick,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash,
      long candidateRootSequence,
      OfflineMarketPhaseV1 candidatePhase,
      NonGenesisHashRefV1 outputOpenContextHash,
      NonGenesisHashRefV1 outputBaseSnapshotHash,
      Optional<HashRefV1> outputLiquiditySnapshotHash,
      NonGenesisHashRefV1 outputImpactStateHash,
      NonGenesisHashRefV1 outputLiquidityDayStateHash,
      Optional<HashRefV1> outputDaySummaryHash) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(candidateRootSequence, "candidateRootSequence");
    OfflineContractValidation.requirePreviousRootReference(
        previousRootSequence, previousRootHash, "previousRootSequence");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.commitId = Objects.requireNonNull(commitId, "commitId");
    this.commandKind = Objects.requireNonNull(commandKind, "commandKind");
    this.requestKeyHash = Objects.requireNonNull(requestKeyHash, "requestKeyHash");
    this.payloadHash = Objects.requireNonNull(payloadHash, "payloadHash");
    this.inputGenerationId =
        OfflineContractValidation.requireGenerationId(inputGenerationId, "inputGenerationId");
    this.dayId = dayId;
    this.eventTick =
        OfflineContractValidation.requireOptionalLongNonNegative(eventTick, "eventTick");
    this.previousRootSequence = previousRootSequence;
    this.previousRootHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            previousRootHash, "previousRootHash");
    this.candidateRootSequence = candidateRootSequence;
    this.candidatePhase = Objects.requireNonNull(candidatePhase, "candidatePhase");
    this.outputOpenContextHash =
        Objects.requireNonNull(outputOpenContextHash, "outputOpenContextHash");
    this.outputBaseSnapshotHash =
        Objects.requireNonNull(outputBaseSnapshotHash, "outputBaseSnapshotHash");
    this.outputLiquiditySnapshotHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            outputLiquiditySnapshotHash, "outputLiquiditySnapshotHash");
    this.outputImpactStateHash =
        Objects.requireNonNull(outputImpactStateHash, "outputImpactStateHash");
    this.outputLiquidityDayStateHash =
        Objects.requireNonNull(outputLiquidityDayStateHash, "outputLiquidityDayStateHash");
    this.outputDaySummaryHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            outputDaySummaryHash, "outputDaySummaryHash");
    this.headerHash = OfflineCanonicalHash.commitHeader(this);
  }

  /**
   * 创建经过校验的不可变提交头部并派生其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param commitId 非创世的确定性命令标识
   * @param commandKind 已接受的离线命令种类
   * @param requestKeyHash 非创世的请求键承诺
   * @param payloadHash 非创世的命令载荷承诺
   * @param inputGenerationId 精确的十位输入生成标识符
   * @param dayId 非负的市场日标识符
   * @param eventTick 可选的非负事件 tick
   * @param previousRootSequence 前一根序列，首个候选为 {@code -1}
   * @param previousRootHash 可选的非创世前一根哈希
   * @param candidateRootSequence 非负的候选根序列
   * @param candidatePhase 候选产生的持久化阶段
   * @param outputOpenContextHash 非创世的输出开盘上下文哈希
   * @param outputBaseSnapshotHash 非创世的输出基础快照哈希
   * @param outputLiquiditySnapshotHash 可选的非创世输出流动性快照哈希
   * @param outputImpactStateHash 非创世的输出冲击状态哈希
   * @param outputLiquidityDayStateHash 非创世的输出流动性日状态哈希
   * @param outputDaySummaryHash 可选的非创世输出日汇总哈希
   * @return 带有派生规范哈希的不可变提交头部
   * @throws NullPointerException 当必需引用或可选容器为 {@code null} 时
   * @throws IllegalArgumentException 当版本、标识符、序列、tick 或哈希无效时
   */
  public static OfflineMarketCommitHeaderV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 commitId,
      OfflineMarketCommandKindV1 commandKind,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      String inputGenerationId,
      long dayId,
      OptionalLong eventTick,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash,
      long candidateRootSequence,
      OfflineMarketPhaseV1 candidatePhase,
      NonGenesisHashRefV1 outputOpenContextHash,
      NonGenesisHashRefV1 outputBaseSnapshotHash,
      Optional<HashRefV1> outputLiquiditySnapshotHash,
      NonGenesisHashRefV1 outputImpactStateHash,
      NonGenesisHashRefV1 outputLiquidityDayStateHash,
      Optional<HashRefV1> outputDaySummaryHash) {
    return new OfflineMarketCommitHeaderV1(
        schemaVersion,
        canonicalEncodingVersion,
        commitId,
        commandKind,
        requestKeyHash,
        payloadHash,
        inputGenerationId,
        dayId,
        eventTick,
        previousRootSequence,
        previousRootHash,
        candidateRootSequence,
        candidatePhase,
        outputOpenContextHash,
        outputBaseSnapshotHash,
        outputLiquiditySnapshotHash,
        outputImpactStateHash,
        outputLiquidityDayStateHash,
        outputDaySummaryHash);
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
   * 返回输入生成标识符。
   *
   * @return 精确的十位生成 ID
   */
  public String inputGenerationId() {
    return inputGenerationId;
  }

  /**
   * 返回市场日标识符。
   *
   * @return 非负日 ID
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回可选的事件 tick。
   *
   * @return 日开盘时为空，否则为非负 tick
   */
  public OptionalLong eventTick() {
    return eventTick;
  }

  /**
   * 返回前一根序列。
   *
   * @return 首个候选为 {@code -1}，否则为非负序列
   */
  public long previousRootSequence() {
    return previousRootSequence;
  }

  /**
   * 返回可选的前一根哈希。
   *
   * @return 首个候选时为空，否则为非创世哈希
   */
  public Optional<HashRefV1> previousRootHash() {
    return previousRootHash;
  }

  /**
   * 返回候选根序列。
   *
   * @return 非负候选序列
   */
  public long candidateRootSequence() {
    return candidateRootSequence;
  }

  /**
   * 返回候选阶段。
   *
   * @return 持久化的候选阶段
   */
  public OfflineMarketPhaseV1 candidatePhase() {
    return candidatePhase;
  }

  /**
   * 返回输出开盘上下文哈希。
   *
   * @return 非创世开盘上下文哈希
   */
  public NonGenesisHashRefV1 outputOpenContextHash() {
    return outputOpenContextHash;
  }

  /**
   * 返回输出基础快照哈希。
   *
   * @return 非创世基础快照哈希
   */
  public NonGenesisHashRefV1 outputBaseSnapshotHash() {
    return outputBaseSnapshotHash;
  }

  /**
   * 返回可选的输出流动性快照哈希。
   *
   * @return 可选的非创世流动性快照哈希
   */
  public Optional<HashRefV1> outputLiquiditySnapshotHash() {
    return outputLiquiditySnapshotHash;
  }

  /**
   * 返回输出冲击状态哈希。
   *
   * @return 非创世冲击状态哈希
   */
  public NonGenesisHashRefV1 outputImpactStateHash() {
    return outputImpactStateHash;
  }

  /**
   * 返回输出流动性日状态哈希。
   *
   * @return 非创世流动性日状态哈希
   */
  public NonGenesisHashRefV1 outputLiquidityDayStateHash() {
    return outputLiquidityDayStateHash;
  }

  /**
   * 返回可选的输出日汇总哈希。
   *
   * @return 可选的非创世日汇总哈希
   */
  public Optional<HashRefV1> outputDaySummaryHash() {
    return outputDaySummaryHash;
  }

  /**
   * 返回派生的规范头部哈希。
   *
   * @return 非创世规范头部哈希
   */
  public NonGenesisHashRefV1 headerHash() {
    return headerHash;
  }

  /**
   * 比较所有规范头部字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketCommitHeaderV1)) {
      return false;
    }
    OfflineMarketCommitHeaderV1 that = (OfflineMarketCommitHeaderV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && previousRootSequence == that.previousRootSequence
        && candidateRootSequence == that.candidateRootSequence
        && commitId.value().equals(that.commitId.value())
        && commandKind == that.commandKind
        && requestKeyHash.value().equals(that.requestKeyHash.value())
        && payloadHash.value().equals(that.payloadHash.value())
        && inputGenerationId.equals(that.inputGenerationId)
        && eventTick.equals(that.eventTick)
        && optionalHashEquals(previousRootHash, that.previousRootHash)
        && candidatePhase == that.candidatePhase
        && outputOpenContextHash.value().equals(that.outputOpenContextHash.value())
        && outputBaseSnapshotHash.value().equals(that.outputBaseSnapshotHash.value())
        && optionalHashEquals(outputLiquiditySnapshotHash, that.outputLiquiditySnapshotHash)
        && outputImpactStateHash.value().equals(that.outputImpactStateHash.value())
        && outputLiquidityDayStateHash.value().equals(that.outputLiquidityDayStateHash.value())
        && optionalHashEquals(outputDaySummaryHash, that.outputDaySummaryHash)
        && headerHash.value().equals(that.headerHash.value());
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
        inputGenerationId,
        dayId,
        eventTick,
        previousRootSequence,
        optionalHashValue(previousRootHash),
        candidateRootSequence,
        candidatePhase,
        outputOpenContextHash.value(),
        outputBaseSnapshotHash.value(),
        optionalHashValue(outputLiquiditySnapshotHash),
        outputImpactStateHash.value(),
        outputLiquidityDayStateHash.value(),
        optionalHashValue(outputDaySummaryHash),
        headerHash.value());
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
