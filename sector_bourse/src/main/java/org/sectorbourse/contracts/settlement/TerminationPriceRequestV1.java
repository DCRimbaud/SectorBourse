// 不可变终止参考价评估请求，携带终止事件、工具、定价截止日与最终收集日。
// 构造时校验标识长度、非负日/代次/tick，并要求收集日不早于截止日。
// 全字段参与 equals/hashCode，作为追加价格记录的幂等输入。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;

/** 不可变请求，用于评估并追加终止参考价记录。 */
public final class TerminationPriceRequestV1 {
  private final String terminationEventId;
  private final String instrumentId;
  private final long gameDay;
  private final long collectionEndGameDay;
  private final long recordStateGeneration;
  private final long createdTick;

  /**
   * 创建一个完全标识的终止价格请求。
   *
   * @param terminationEventId 稳定的终止事件标识
   * @param instrumentId 绑定的股票工具标识
   * @param gameDay 非负的定价截止日
   * @param collectionEndGameDay 非负的最终收集日
   * @param recordStateGeneration 非负的历史源代次
   * @param createdTick 非负的创建 tick
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某日或代次为负，或收集日早于 截止日
   */
  public TerminationPriceRequestV1(
      String terminationEventId,
      String instrumentId,
      long gameDay,
      long collectionEndGameDay,
      long recordStateGeneration,
      long createdTick) {
    this.terminationEventId =
        SettlementText.requireIdentifier(terminationEventId, "terminationEventId", 160);
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (gameDay < 0L
        || collectionEndGameDay < gameDay
        || recordStateGeneration < 0L
        || createdTick < 0L) {
      throw new IllegalArgumentException("termination-price request time or generation is invalid");
    }
    this.gameDay = gameDay;
    this.collectionEndGameDay = collectionEndGameDay;
    this.recordStateGeneration = recordStateGeneration;
    this.createdTick = createdTick;
  }

  /**
   * 返回终止事件标识。
   *
   * @return 可见 ASCII 的事件 id
   */
  public String terminationEventId() {
    return terminationEventId;
  }

  /**
   * 返回绑定的股票工具标识。
   *
   * @return 可见 ASCII 的工具 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回定价截止日。
   *
   * @return 非负的游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回最终收集日。
   *
   * @return 非负且不早于截止日的游戏日
   */
  public long collectionEndGameDay() {
    return collectionEndGameDay;
  }

  /**
   * 返回历史源代次。
   *
   * @return 非负的代次
   */
  public long recordStateGeneration() {
    return recordStateGeneration;
  }

  /**
   * 返回请求创建 tick。
   *
   * @return 非负的 tick
   */
  public long createdTick() {
    return createdTick;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TerminationPriceRequestV1)) {
      return false;
    }
    TerminationPriceRequestV1 that = (TerminationPriceRequestV1) other;
    return gameDay == that.gameDay
        && collectionEndGameDay == that.collectionEndGameDay
        && recordStateGeneration == that.recordStateGeneration
        && createdTick == that.createdTick
        && terminationEventId.equals(that.terminationEventId)
        && instrumentId.equals(that.instrumentId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        terminationEventId,
        instrumentId,
        gameDay,
        collectionEndGameDay,
        recordStateGeneration,
        createdTick);
  }
}
