// 离线市场状态机的不可变已发布根，存储下一条命令所需的全部不可变子对象。
// 构造时仅本地校验版本、根序列、前序引用（序列 0 时前序必须为 -1 且无哈希）、tick 边界（0 到 96）和幂等索引形状；跨对象 DAG 关系仍由外部检查。
// rootHash 在构造时由 OfflineCanonicalHash.root 派生，equals/hashCode 与其保持一致。
// generationId 必须为精确十位数，lastProcessedTick 在首个 tick 之前为空。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 离线市场状态机的不可变已发布根。
 *
 * <p>根存储下一条命令所需的每个不可变子对象。构造时仅校验 根本地序列、前序引用、索引形状和 tick 边界。跨对象的 生成、日、回执、索引条目和命令链关系仍属于 DAG 检查。
 */
public final class OfflineMarketRootV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long rootSequence;
  private final long previousRootSequence;
  private final Optional<HashRefV1> previousRootHash;
  private final OfflineMarketPhaseV1 phase;
  private final String generationId;
  private final long currentDayId;
  private final long nextTick;
  private final OptionalLong lastProcessedTick;
  private final OfflineMarketOpenContextV1 currentOpenContext;
  private final MarketBaseSnapshot currentBaseSnapshot;
  private final Optional<LiquiditySnapshot> currentLiquiditySnapshot;
  private final ImpactState currentImpactState;
  private final LiquidityDayState currentLiquidityDayState;
  private final Optional<OfflineMarketDaySummaryV1> lastClosedDaySummary;
  private final OfflineMarketIdempotencyIndexV1 idempotencyIndex;
  private final NonGenesisHashRefV1 rootHash;

  private OfflineMarketRootV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long rootSequence,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash,
      OfflineMarketPhaseV1 phase,
      String generationId,
      long currentDayId,
      long nextTick,
      OptionalLong lastProcessedTick,
      OfflineMarketOpenContextV1 currentOpenContext,
      MarketBaseSnapshot currentBaseSnapshot,
      Optional<LiquiditySnapshot> currentLiquiditySnapshot,
      ImpactState currentImpactState,
      LiquidityDayState currentLiquidityDayState,
      Optional<OfflineMarketDaySummaryV1> lastClosedDaySummary,
      OfflineMarketIdempotencyIndexV1 idempotencyIndex) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(rootSequence, "rootSequence");
    OfflineContractValidation.requireNonNegative(currentDayId, "currentDayId");
    OfflineContractValidation.requireNonNegative(nextTick, "nextTick");
    if (nextTick > OfflineTickPolicyV1.MAX_TICKS_PER_DAY) {
      throw new IllegalArgumentException("nextTick must not exceed 96");
    }
    validatePreviousRoot(rootSequence, previousRootSequence, previousRootHash);

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.rootSequence = rootSequence;
    this.previousRootSequence = previousRootSequence;
    this.previousRootHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            previousRootHash, "previousRootHash");
    this.phase = Objects.requireNonNull(phase, "phase");
    this.generationId = OfflineContractValidation.requireGenerationId(generationId, "generationId");
    this.currentDayId = currentDayId;
    this.nextTick = nextTick;
    this.lastProcessedTick =
        OfflineContractValidation.requireOptionalLongNonNegative(
            lastProcessedTick, "lastProcessedTick");
    this.currentOpenContext = Objects.requireNonNull(currentOpenContext, "currentOpenContext");
    this.currentBaseSnapshot = Objects.requireNonNull(currentBaseSnapshot, "currentBaseSnapshot");
    this.currentLiquiditySnapshot =
        Objects.requireNonNull(currentLiquiditySnapshot, "currentLiquiditySnapshot");
    if (currentLiquiditySnapshot.isPresent()) {
      Objects.requireNonNull(currentLiquiditySnapshot.get(), "currentLiquiditySnapshot value");
    }
    this.currentImpactState = Objects.requireNonNull(currentImpactState, "currentImpactState");
    this.currentLiquidityDayState =
        Objects.requireNonNull(currentLiquidityDayState, "currentLiquidityDayState");
    if (currentLiquidityDayState.ticksPerDay() > OfflineTickPolicyV1.MAX_TICKS_PER_DAY) {
      throw new IllegalArgumentException("currentLiquidityDayState.ticksPerDay must not exceed 96");
    }
    this.lastClosedDaySummary =
        Objects.requireNonNull(lastClosedDaySummary, "lastClosedDaySummary");
    if (lastClosedDaySummary.isPresent()) {
      Objects.requireNonNull(lastClosedDaySummary.get(), "lastClosedDaySummary value");
    }
    this.idempotencyIndex = Objects.requireNonNull(idempotencyIndex, "idempotencyIndex");
    validateIndexShape(rootSequence, idempotencyIndex);
    this.rootHash = OfflineCanonicalHash.root(this);
  }

  /**
   * 创建经过校验的不可变已发布根并派生其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param rootSequence 非负根序列
   * @param previousRootSequence 前序根序列，首个根为 {@code -1}
   * @param previousRootHash 可选的非创世前序根哈希
   * @param phase 持久化的离线市场阶段
   * @param generationId 精确十位数的生成标识符
   * @param currentDayId 非负当前市场日标识符
   * @param nextTick 非负的下一 tick，从 0 到 96
   * @param lastProcessedTick 可选的非负最后已处理 tick
   * @param currentOpenContext 为当日保留的不可变开盘上下文
   * @param currentBaseSnapshot 不可变当前市场基础快照
   * @param currentLiquiditySnapshot 可选的不可变当前流动性快照
   * @param currentImpactState 不可变当前冲击状态
   * @param currentLiquidityDayState 不可变当前流动性日状态
   * @param lastClosedDaySummary 可选的不可变最近已收盘日摘要
   * @param idempotencyIndex 不可变的与根对齐的幂等索引
   * @return 带有派生规范哈希的不可变已发布根
   * @throws NullPointerException 如果必需引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、序列、边界或索引形状无效
   */
  public static OfflineMarketRootV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long rootSequence,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash,
      OfflineMarketPhaseV1 phase,
      String generationId,
      long currentDayId,
      long nextTick,
      OptionalLong lastProcessedTick,
      OfflineMarketOpenContextV1 currentOpenContext,
      MarketBaseSnapshot currentBaseSnapshot,
      Optional<LiquiditySnapshot> currentLiquiditySnapshot,
      ImpactState currentImpactState,
      LiquidityDayState currentLiquidityDayState,
      Optional<OfflineMarketDaySummaryV1> lastClosedDaySummary,
      OfflineMarketIdempotencyIndexV1 idempotencyIndex) {
    return new OfflineMarketRootV1(
        schemaVersion,
        canonicalEncodingVersion,
        rootSequence,
        previousRootSequence,
        previousRootHash,
        phase,
        generationId,
        currentDayId,
        nextTick,
        lastProcessedTick,
        currentOpenContext,
        currentBaseSnapshot,
        currentLiquiditySnapshot,
        currentImpactState,
        currentLiquidityDayState,
        lastClosedDaySummary,
        idempotencyIndex);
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
   * 返回根序列。
   *
   * @return 非负根序列
   */
  public long rootSequence() {
    return rootSequence;
  }

  /**
   * 返回前序根序列。
   *
   * @return 首个根为 {@code -1}，否则为紧邻的前序序列
   */
  public long previousRootSequence() {
    return previousRootSequence;
  }

  /**
   * 返回可选的前序根哈希。
   *
   * @return 首个根为空，否则为非创世哈希
   */
  public Optional<HashRefV1> previousRootHash() {
    return previousRootHash;
  }

  /**
   * 返回持久化的离线市场阶段。
   *
   * @return 当前持久化阶段
   */
  public OfflineMarketPhaseV1 phase() {
    return phase;
  }

  /**
   * 返回生成标识符。
   *
   * @return 精确十位数的生成 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回当前市场日标识符。
   *
   * @return 非负当前日 ID
   */
  public long currentDayId() {
    return currentDayId;
  }

  /**
   * 返回下一 tick 游标。
   *
   * @return 非负的下一 tick，从 0 到 96
   */
  public long nextTick() {
    return nextTick;
  }

  /**
   * 返回可选的最后已处理 tick。
   *
   * @return 首个 tick 之前为空，否则为最后已处理 tick
   */
  public OptionalLong lastProcessedTick() {
    return lastProcessedTick;
  }

  /**
   * 返回为当前日保留的开盘上下文。
   *
   * @return 不可变开盘上下文
   */
  public OfflineMarketOpenContextV1 currentOpenContext() {
    return currentOpenContext;
  }

  /**
   * 返回当前市场基础快照。
   *
   * @return 不可变当前基础快照
   */
  public MarketBaseSnapshot currentBaseSnapshot() {
    return currentBaseSnapshot;
  }

  /**
   * 返回可选的当前流动性快照。
   *
   * @return 可选的不可变当前流动性快照
   */
  public Optional<LiquiditySnapshot> currentLiquiditySnapshot() {
    return currentLiquiditySnapshot;
  }

  /**
   * 返回当前冲击状态。
   *
   * @return 不可变当前冲击状态
   */
  public ImpactState currentImpactState() {
    return currentImpactState;
  }

  /**
   * 返回当前流动性日状态。
   *
   * @return 不可变当前流动性日状态
   */
  public LiquidityDayState currentLiquidityDayState() {
    return currentLiquidityDayState;
  }

  /**
   * 返回可选的最近已收盘日摘要。
   *
   * @return 可选的不可变最近已收盘摘要
   */
  public Optional<OfflineMarketDaySummaryV1> lastClosedDaySummary() {
    return lastClosedDaySummary;
  }

  /**
   * 返回与根对齐的幂等索引。
   *
   * @return 不可变幂等索引
   */
  public OfflineMarketIdempotencyIndexV1 idempotencyIndex() {
    return idempotencyIndex;
  }

  /**
   * 返回派生的规范根哈希。
   *
   * @return 非创世规范根哈希
   */
  public NonGenesisHashRefV1 rootHash() {
    return rootHash;
  }

  /**
   * 比较每个规范根字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketRootV1)) {
      return false;
    }
    OfflineMarketRootV1 that = (OfflineMarketRootV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && rootSequence == that.rootSequence
        && previousRootSequence == that.previousRootSequence
        && currentDayId == that.currentDayId
        && nextTick == that.nextTick
        && optionalHashEquals(previousRootHash, that.previousRootHash)
        && phase == that.phase
        && generationId.equals(that.generationId)
        && lastProcessedTick.equals(that.lastProcessedTick)
        && currentOpenContext.equals(that.currentOpenContext)
        && currentBaseSnapshot.equals(that.currentBaseSnapshot)
        && currentLiquiditySnapshot.equals(that.currentLiquiditySnapshot)
        && currentImpactState.equals(that.currentImpactState)
        && currentLiquidityDayState.equals(that.currentLiquidityDayState)
        && lastClosedDaySummary.equals(that.lastClosedDaySummary)
        && idempotencyIndex.equals(that.idempotencyIndex)
        && rootHash.value().equals(that.rootHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        rootSequence,
        previousRootSequence,
        optionalHashValue(previousRootHash),
        phase,
        generationId,
        currentDayId,
        nextTick,
        lastProcessedTick,
        currentOpenContext,
        currentBaseSnapshot,
        currentLiquiditySnapshot,
        currentImpactState,
        currentLiquidityDayState,
        lastClosedDaySummary,
        idempotencyIndex,
        rootHash.value());
  }

  private static void validatePreviousRoot(
      long rootSequence, long previousRootSequence, Optional<HashRefV1> previousRootHash) {
    OfflineContractValidation.requirePreviousRootReference(
        previousRootSequence, previousRootHash, "previousRootSequence");
    if (rootSequence == 0L) {
      if (previousRootSequence != -1L || previousRootHash.isPresent()) {
        throw new IllegalArgumentException(
            "root sequence zero requires previous sequence -1 and an empty previous hash");
      }
      return;
    }
    if (previousRootSequence != rootSequence - 1L) {
      throw new IllegalArgumentException("previousRootSequence must be exactly rootSequence - 1");
    }
  }

  private static void validateIndexShape(
      long rootSequence, OfflineMarketIdempotencyIndexV1 idempotencyIndex) {
    int entryCount = idempotencyIndex.entries().size();
    if (entryCount != rootSequence + 1L) {
      throw new IllegalArgumentException(
          "idempotencyIndex entries size must equal rootSequence + 1");
    }
    if (!idempotencyIndex.lastEntrySequence().isPresent()
        || idempotencyIndex.lastEntrySequence().getAsLong() != rootSequence) {
      throw new IllegalArgumentException(
          "idempotencyIndex lastEntrySequence must equal rootSequence");
    }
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
