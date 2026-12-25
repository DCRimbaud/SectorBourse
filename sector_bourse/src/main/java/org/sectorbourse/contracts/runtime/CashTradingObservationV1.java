// 不可变的权威观测字段 DTO，绑定代际、命令序列、游戏日、市场 tick、全局账本 tick 与状态哈希。
// 非负计数与 64 位小写十六进制状态哈希由 Rust 权威投影校验；本类仅做不可变字段映射。

package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 不可变的代际/序列/游戏日/市场tick/状态哈希观测。 */
public final class CashTradingObservationV1 {
  private final GenerationId generationId;
  private final long sequence;
  private final long dayId;
  private final long tick;
  private final long ledgerTick;
  private final String stateHash;

  /**
   * 保存一份权威观测字段副本。
   *
   * @param generationId 持久化代际
   * @param sequence 非负命令序列
   * @param dayId 非负游戏日
   * @param tick 非负市场tick
   * @param stateHash 小写 SHA-256 状态哈希
   * @throws NullPointerException 如果代际或哈希为 {@code null}
   */
  public CashTradingObservationV1(
      GenerationId generationId, long sequence, long dayId, long tick, String stateHash) {
    this(generationId, sequence, dayId, tick, tick, stateHash);
  }

  /**
   * 保存包含运行时会话全局账本 tick 的权威观测字段副本。
   *
   * @param generationId 持久化代际
   * @param sequence 非负命令序列
   * @param dayId 非负游戏日
   * @param tick 非负日内市场 tick
   * @param ledgerTick 非负全局单调账本 tick
   * @param stateHash 小写 SHA-256 状态哈希
   */
  public CashTradingObservationV1(
      GenerationId generationId,
      long sequence,
      long dayId,
      long tick,
      long ledgerTick,
      String stateHash) {
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.sequence = sequence;
    this.dayId = dayId;
    this.tick = tick;
    this.ledgerTick = ledgerTick;
    this.stateHash = Objects.requireNonNull(stateHash, "stateHash");
  }

  /**
   * 返回持久化代际。
   *
   * @return 持久化代际
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回权威命令序列。
   *
   * @return 非负命令序列
   */
  public long sequence() {
    return sequence;
  }

  /**
   * 返回当前游戏日。
   *
   * @return 非负游戏日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回当前市场tick。
   *
   * @return 非负市场tick
   */
  public long tick() {
    return tick;
  }

  /** 返回运行时会话内全局单调的账本 tick。 */
  public long ledgerTick() {
    return ledgerTick;
  }

  /**
   * 返回规范状态哈希。
   *
   * @return 小写 SHA-256 状态哈希
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CashTradingObservationV1)) {
      return false;
    }
    CashTradingObservationV1 that = (CashTradingObservationV1) other;
    return sequence == that.sequence
        && dayId == that.dayId
        && tick == that.tick
        && ledgerTick == that.ledgerTick
        && generationId.equals(that.generationId)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(generationId, sequence, dayId, tick, ledgerTick, stateHash);
  }
}
