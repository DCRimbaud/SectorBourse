// 单笔已提交成交的不可变参与者归因记录，仅作说明用途，不拥有可变执行状态。
// 记录成交前后的 tick/日消耗、永久冲击与库存压力，以及快照、日状态、影响状态的 before/after 哈希和账本事务标识。
// tick 与 dayId 必须非负，fillQuantity 必须为正，标识最长 128 字符，哈希须为小写 SHA-256。
// equals/hashCode 覆盖全部归因字段，保证记录可精确比对。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的归因记录，解释一笔已提交的成交。
 *
 * <p>该记录引用规范的预算、压力、快照、日状态、影响状态和 账本事实。它仅作说明用途，从不拥有可变的执行状态。
 */
public final class FillParticipantImpactRecordV1 {
  private final String participantImpactRecordId;
  private final String fillId;
  private final GenerationId generationId;
  private final String instrumentId;
  private final long tick;
  private final long dayId;
  private final String participantLiquidityInputHash;
  private final String marketBaseSnapshotHash;
  private final Quantity fillQuantity;
  private final Price fillPrice;
  private final Quantity tickConsumedBefore;
  private final Quantity tickConsumedAfter;
  private final Quantity dayConsumedBefore;
  private final Quantity dayConsumedAfter;
  private final RateBps permanentImpactBefore;
  private final RateBps permanentImpactAfter;
  private final RateBps inventoryPressureBefore;
  private final RateBps inventoryPressureAfter;
  private final String snapshotBeforeHash;
  private final String snapshotAfterHash;
  private final String dayStateBeforeHash;
  private final String dayStateAfterHash;
  private final String impactStateBeforeHash;
  private final String impactStateAfterHash;
  private final String ledgerTransactionId;

  /**
   * 创建一条完全隔离的归因记录。
   *
   * @param participantImpactRecordId 稳定的记录标识
   * @param fillId 成交标识
   * @param generationId 保存代次
   * @param instrumentId 标的标识
   * @param tick 执行 tick
   * @param dayId 日标识
   * @param participantLiquidityInputHash 参与者输入哈希
   * @param marketBaseSnapshotHash 市场基础哈希
   * @param fillQuantity 正的成交数量
   * @param fillPrice 成交价格
   * @param tickConsumedBefore 成交前的 tick 消耗
   * @param tickConsumedAfter 成交后的 tick 消耗
   * @param dayConsumedBefore 成交前的日消耗
   * @param dayConsumedAfter 成交后的日消耗
   * @param permanentImpactBefore 成交前的永久影响
   * @param permanentImpactAfter 成交后的永久影响
   * @param inventoryPressureBefore 成交前的库存压力
   * @param inventoryPressureAfter 成交后的库存压力
   * @param snapshotBeforeHash 前一个快照哈希
   * @param snapshotAfterHash 下一个快照哈希
   * @param dayStateBeforeHash 前一个日状态哈希
   * @param dayStateAfterHash 下一个日状态哈希
   * @param impactStateBeforeHash 前一个影响状态哈希
   * @param impactStateAfterHash 下一个影响状态哈希
   * @param ledgerTransactionId 已提交的账本事务标识
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、哈希或数值字段无效
   */
  public FillParticipantImpactRecordV1(
      String participantImpactRecordId,
      String fillId,
      GenerationId generationId,
      String instrumentId,
      long tick,
      long dayId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      Quantity fillQuantity,
      Price fillPrice,
      Quantity tickConsumedBefore,
      Quantity tickConsumedAfter,
      Quantity dayConsumedBefore,
      Quantity dayConsumedAfter,
      RateBps permanentImpactBefore,
      RateBps permanentImpactAfter,
      RateBps inventoryPressureBefore,
      RateBps inventoryPressureAfter,
      String snapshotBeforeHash,
      String snapshotAfterHash,
      String dayStateBeforeHash,
      String dayStateAfterHash,
      String impactStateBeforeHash,
      String impactStateAfterHash,
      String ledgerTransactionId) {
    if (tick < 0L || dayId < 0L) {
      throw new IllegalArgumentException("tick and dayId must be non-negative");
    }
    this.participantImpactRecordId =
        FillContractText.requireIdentifier(
            participantImpactRecordId, "participantImpactRecordId", 128);
    this.fillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.instrumentId = FillContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.tick = tick;
    this.dayId = dayId;
    this.participantLiquidityInputHash =
        FillContractText.requireSha256(
            participantLiquidityInputHash, "participantLiquidityInputHash");
    this.marketBaseSnapshotHash =
        FillContractText.requireSha256(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.fillQuantity = Objects.requireNonNull(fillQuantity, "fillQuantity");
    if (fillQuantity.units() <= 0L) {
      throw new IllegalArgumentException("fillQuantity must be positive");
    }
    this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
    this.tickConsumedBefore = Objects.requireNonNull(tickConsumedBefore, "tickConsumedBefore");
    this.tickConsumedAfter = Objects.requireNonNull(tickConsumedAfter, "tickConsumedAfter");
    this.dayConsumedBefore = Objects.requireNonNull(dayConsumedBefore, "dayConsumedBefore");
    this.dayConsumedAfter = Objects.requireNonNull(dayConsumedAfter, "dayConsumedAfter");
    this.permanentImpactBefore =
        Objects.requireNonNull(permanentImpactBefore, "permanentImpactBefore");
    this.permanentImpactAfter =
        Objects.requireNonNull(permanentImpactAfter, "permanentImpactAfter");
    this.inventoryPressureBefore =
        Objects.requireNonNull(inventoryPressureBefore, "inventoryPressureBefore");
    this.inventoryPressureAfter =
        Objects.requireNonNull(inventoryPressureAfter, "inventoryPressureAfter");
    this.snapshotBeforeHash =
        FillContractText.requireSha256(snapshotBeforeHash, "snapshotBeforeHash");
    this.snapshotAfterHash = FillContractText.requireSha256(snapshotAfterHash, "snapshotAfterHash");
    this.dayStateBeforeHash =
        FillContractText.requireSha256(dayStateBeforeHash, "dayStateBeforeHash");
    this.dayStateAfterHash = FillContractText.requireSha256(dayStateAfterHash, "dayStateAfterHash");
    this.impactStateBeforeHash =
        FillContractText.requireSha256(impactStateBeforeHash, "impactStateBeforeHash");
    this.impactStateAfterHash =
        FillContractText.requireSha256(impactStateAfterHash, "impactStateAfterHash");
    this.ledgerTransactionId =
        FillContractText.requireIdentifier(ledgerTransactionId, "ledgerTransactionId", 128);
  }

  /**
   * 返回稳定的记录标识。
   *
   * @return 稳定的记录标识
   */
  public String participantImpactRecordId() {
    return participantImpactRecordId;
  }

  /**
   * 返回成交标识。
   *
   * @return 成交标识
   */
  public String fillId() {
    return fillId;
  }

  /**
   * 返回保存代次。
   *
   * @return 保存代次
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回标的标识。
   *
   * @return 标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回执行 tick。
   *
   * @return 执行 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回日标识。
   *
   * @return 日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回参与者输入哈希。
   *
   * @return 参与者输入哈希
   */
  public String participantLiquidityInputHash() {
    return participantLiquidityInputHash;
  }

  /**
   * 返回市场基础哈希。
   *
   * @return 市场基础哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回成交数量。
   *
   * @return 成交数量
   */
  public Quantity fillQuantity() {
    return fillQuantity;
  }

  /**
   * 返回成交价格。
   *
   * @return 成交价格
   */
  public Price fillPrice() {
    return fillPrice;
  }

  /**
   * 返回成交前的 tick 消耗。
   *
   * @return 成交前的 tick 消耗
   */
  public Quantity tickConsumedBefore() {
    return tickConsumedBefore;
  }

  /**
   * 返回成交后的 tick 消耗。
   *
   * @return 成交后的 tick 消耗
   */
  public Quantity tickConsumedAfter() {
    return tickConsumedAfter;
  }

  /**
   * 返回成交前的日消耗。
   *
   * @return 成交前的日消耗
   */
  public Quantity dayConsumedBefore() {
    return dayConsumedBefore;
  }

  /**
   * 返回成交后的日消耗。
   *
   * @return 成交后的日消耗
   */
  public Quantity dayConsumedAfter() {
    return dayConsumedAfter;
  }

  /**
   * 返回成交前的永久影响。
   *
   * @return 成交前的永久影响
   */
  public RateBps permanentImpactBefore() {
    return permanentImpactBefore;
  }

  /**
   * 返回成交后的永久影响。
   *
   * @return 成交后的永久影响
   */
  public RateBps permanentImpactAfter() {
    return permanentImpactAfter;
  }

  /**
   * 返回成交前的库存压力。
   *
   * @return 成交前的库存压力
   */
  public RateBps inventoryPressureBefore() {
    return inventoryPressureBefore;
  }

  /**
   * 返回成交后的库存压力。
   *
   * @return 成交后的库存压力
   */
  public RateBps inventoryPressureAfter() {
    return inventoryPressureAfter;
  }

  /**
   * 返回前一个快照哈希。
   *
   * @return 前一个快照哈希
   */
  public String snapshotBeforeHash() {
    return snapshotBeforeHash;
  }

  /**
   * 返回下一个快照哈希。
   *
   * @return 下一个快照哈希
   */
  public String snapshotAfterHash() {
    return snapshotAfterHash;
  }

  /**
   * 返回前一个日状态哈希。
   *
   * @return 前一个日状态哈希
   */
  public String dayStateBeforeHash() {
    return dayStateBeforeHash;
  }

  /**
   * 返回下一个日状态哈希。
   *
   * @return 下一个日状态哈希
   */
  public String dayStateAfterHash() {
    return dayStateAfterHash;
  }

  /**
   * 返回前一个影响状态哈希。
   *
   * @return 前一个影响状态哈希
   */
  public String impactStateBeforeHash() {
    return impactStateBeforeHash;
  }

  /**
   * 返回下一个影响状态哈希。
   *
   * @return 下一个影响状态哈希
   */
  public String impactStateAfterHash() {
    return impactStateAfterHash;
  }

  /**
   * 返回账本事务标识。
   *
   * @return 账本事务标识
   */
  public String ledgerTransactionId() {
    return ledgerTransactionId;
  }

  /**
   * 比较每一个不可变的归因字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillParticipantImpactRecordV1)) {
      return false;
    }
    FillParticipantImpactRecordV1 that = (FillParticipantImpactRecordV1) other;
    return tick == that.tick
        && dayId == that.dayId
        && participantImpactRecordId.equals(that.participantImpactRecordId)
        && fillId.equals(that.fillId)
        && generationId.equals(that.generationId)
        && instrumentId.equals(that.instrumentId)
        && participantLiquidityInputHash.equals(that.participantLiquidityInputHash)
        && marketBaseSnapshotHash.equals(that.marketBaseSnapshotHash)
        && fillQuantity.equals(that.fillQuantity)
        && fillPrice.equals(that.fillPrice)
        && tickConsumedBefore.equals(that.tickConsumedBefore)
        && tickConsumedAfter.equals(that.tickConsumedAfter)
        && dayConsumedBefore.equals(that.dayConsumedBefore)
        && dayConsumedAfter.equals(that.dayConsumedAfter)
        && permanentImpactBefore.equals(that.permanentImpactBefore)
        && permanentImpactAfter.equals(that.permanentImpactAfter)
        && inventoryPressureBefore.equals(that.inventoryPressureBefore)
        && inventoryPressureAfter.equals(that.inventoryPressureAfter)
        && snapshotBeforeHash.equals(that.snapshotBeforeHash)
        && snapshotAfterHash.equals(that.snapshotAfterHash)
        && dayStateBeforeHash.equals(that.dayStateBeforeHash)
        && dayStateAfterHash.equals(that.dayStateAfterHash)
        && impactStateBeforeHash.equals(that.impactStateBeforeHash)
        && impactStateAfterHash.equals(that.impactStateAfterHash)
        && ledgerTransactionId.equals(that.ledgerTransactionId);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        participantImpactRecordId,
        fillId,
        generationId,
        instrumentId,
        tick,
        dayId,
        participantLiquidityInputHash,
        marketBaseSnapshotHash,
        fillQuantity,
        fillPrice,
        tickConsumedBefore,
        tickConsumedAfter,
        dayConsumedBefore,
        dayConsumedAfter,
        permanentImpactBefore,
        permanentImpactAfter,
        inventoryPressureBefore,
        inventoryPressureAfter,
        snapshotBeforeHash,
        snapshotAfterHash,
        dayStateBeforeHash,
        dayStateAfterHash,
        impactStateBeforeHash,
        impactStateAfterHash,
        ledgerTransactionId);
  }
}
