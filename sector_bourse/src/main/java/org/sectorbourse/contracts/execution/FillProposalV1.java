// 纯执行规划器生成的不可变建议子成交，记录执行数量、参考价与成交价、临时/请求/已实现永久影响投影及两个 SHA-256 输入哈希。
// 不变量：tick 非负、executableQuantity 严格为正、三个影响投影非负、标识为可见 ASCII（上限 128）、哈希为小写 SHA-256。
// 非全额子成交携带匹配的剩余指令 id，全额子成交该字段为 null；不拥有任何可变影响或流动性状态。

package org.sectorbourse.contracts.execution;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 由纯执行规划器生成的不可变建议子成交。
 *
 * <p>该建议记录执行数量和价格，以及由调用方提供的 影响字段。它从不拥有可变的影响或流动性状态。非全额子成交引用匹配的 剩余指令；全额子成交没有剩余引用。
 */
public final class FillProposalV1 {
  /** 稳定的建议标识。 */
  private final String proposalId;

  /** 父执行意图标识。 */
  private final String intentId;

  /** 保存代数围栏。 */
  private final GenerationId generationId;

  /** 执行 tick。 */
  private final long tick;

  /** 严格为正的可执行数量。 */
  private final Quantity executableQuantity;

  /** 执行计算所使用的参考价格。 */
  private final Price referencePrice;

  /** 应用适用保护后的建议成交价格。 */
  private final Price fillPrice;

  /** 投影到该建议上的临时影响。 */
  private final RateBps temporaryImpactBps;

  /** 投影到该建议上的请求永久影响变化。 */
  private final RateBps requestedPermanentImpactBps;

  /** 饱和后的已实现永久影响变化。 */
  private final RateBps realizedPermanentImpactBps;

  /** 可选的匹配剩余指令。 */
  private final String remainderInstructionId;

  /** 参与者流动性输入哈希。 */
  private final String participantLiquidityInputHash;

  /** 市场基础快照哈希。 */
  private final String marketBaseSnapshotHash;

  /**
   * 创建一个不可变的成交建议。
   *
   * @param proposalId 稳定的可见 ASCII 建议标识
   * @param intentId 父意图标识
   * @param generationId 十位数字的保存代数
   * @param tick 非负执行 tick
   * @param executableQuantity 严格为正的可执行数量
   * @param referencePrice 参考价格
   * @param fillPrice 建议成交价格
   * @param temporaryImpactBps 临时影响
   * @param requestedPermanentImpactBps 请求的永久影响
   * @param realizedPermanentImpactBps 已实现的永久影响
   * @param remainderInstructionId 可选的匹配剩余指令 id
   * @param participantLiquidityInputHash 小写 SHA-256 参与者输入哈希
   * @param marketBaseSnapshotHash 小写 SHA-256 市场基础哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、tick、标识或哈希无效
   */
  public FillProposalV1(
      String proposalId,
      String intentId,
      GenerationId generationId,
      long tick,
      Quantity executableQuantity,
      Price referencePrice,
      Price fillPrice,
      RateBps temporaryImpactBps,
      RateBps requestedPermanentImpactBps,
      RateBps realizedPermanentImpactBps,
      String remainderInstructionId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash) {
    this.proposalId = ExecutionContractText.requireIdentifier(proposalId, "proposalId", 128);
    this.intentId = ExecutionContractText.requireIdentifier(intentId, "intentId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    this.tick = tick;
    this.executableQuantity = Objects.requireNonNull(executableQuantity, "executableQuantity");
    if (executableQuantity.units() <= 0L) {
      throw new IllegalArgumentException("executableQuantity must be strictly positive");
    }
    this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
    this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
    this.temporaryImpactBps = Objects.requireNonNull(temporaryImpactBps, "temporaryImpactBps");
    this.requestedPermanentImpactBps =
        Objects.requireNonNull(requestedPermanentImpactBps, "requestedPermanentImpactBps");
    this.realizedPermanentImpactBps =
        Objects.requireNonNull(realizedPermanentImpactBps, "realizedPermanentImpactBps");
    if (temporaryImpactBps.minorUnits() < 0L
        || requestedPermanentImpactBps.minorUnits() < 0L
        || realizedPermanentImpactBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("fill impact projections must be non-negative");
    }
    this.remainderInstructionId =
        remainderInstructionId == null
            ? null
            : ExecutionContractText.requireIdentifier(
                remainderInstructionId, "remainderInstructionId", 128);
    this.participantLiquidityInputHash =
        ExecutionContractText.requireSha256(
            participantLiquidityInputHash, "participantLiquidityInputHash");
    this.marketBaseSnapshotHash =
        ExecutionContractText.requireSha256(marketBaseSnapshotHash, "marketBaseSnapshotHash");
  }

  /**
   * 返回稳定的建议标识。
   *
   * @return 可见 ASCII 建议 id
   */
  public String proposalId() {
    return proposalId;
  }

  /**
   * 返回父意图标识。
   *
   * @return 可见 ASCII 意图 id
   */
  public String intentId() {
    return intentId;
  }

  /**
   * 返回保存代数围栏。
   *
   * @return 十位数字的代数
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回执行 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回可执行数量。
   *
   * @return 严格为正的数量
   */
  public Quantity executableQuantity() {
    return executableQuantity;
  }

  /**
   * 返回参考价格。
   *
   * @return 正的参考价格
   */
  public Price referencePrice() {
    return referencePrice;
  }

  /**
   * 返回建议成交价格。
   *
   * @return 正的成交价格
   */
  public Price fillPrice() {
    return fillPrice;
  }

  /**
   * 返回临时影响投影。
   *
   * @return 临时影响
   */
  public RateBps temporaryImpactBps() {
    return temporaryImpactBps;
  }

  /**
   * 返回请求的永久影响投影。
   *
   * @return 请求的永久影响
   */
  public RateBps requestedPermanentImpactBps() {
    return requestedPermanentImpactBps;
  }

  /**
   * 返回已实现的永久影响投影。
   *
   * @return 已实现的永久影响
   */
  public RateBps realizedPermanentImpactBps() {
    return realizedPermanentImpactBps;
  }

  /**
   * 返回可选的匹配剩余指令标识。
   *
   * @return 可选的可见 ASCII 剩余指令 id
   */
  public Optional<String> remainderInstructionId() {
    return Optional.ofNullable(remainderInstructionId);
  }

  /**
   * 返回参与者流动性输入哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String participantLiquidityInputHash() {
    return participantLiquidityInputHash;
  }

  /**
   * 返回市场基础快照哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 比较每一个建议字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillProposalV1)) {
      return false;
    }
    FillProposalV1 that = (FillProposalV1) other;
    return tick == that.tick
        && proposalId.equals(that.proposalId)
        && intentId.equals(that.intentId)
        && generationId.equals(that.generationId)
        && executableQuantity.equals(that.executableQuantity)
        && referencePrice.equals(that.referencePrice)
        && fillPrice.equals(that.fillPrice)
        && temporaryImpactBps.equals(that.temporaryImpactBps)
        && requestedPermanentImpactBps.equals(that.requestedPermanentImpactBps)
        && realizedPermanentImpactBps.equals(that.realizedPermanentImpactBps)
        && Objects.equals(remainderInstructionId, that.remainderInstructionId)
        && participantLiquidityInputHash.equals(that.participantLiquidityInputHash)
        && marketBaseSnapshotHash.equals(that.marketBaseSnapshotHash);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        proposalId,
        intentId,
        generationId,
        tick,
        executableQuantity,
        referencePrice,
        fillPrice,
        temporaryImpactBps,
        requestedPermanentImpactBps,
        realizedPermanentImpactBps,
        remainderInstructionId,
        participantLiquidityInputHash,
        marketBaseSnapshotHash);
  }
}
