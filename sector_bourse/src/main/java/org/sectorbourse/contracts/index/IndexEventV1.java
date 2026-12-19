// 仅追加的指数生命周期事件：携带前后读模型、事件时间、原因码、策略哈希与确定性事件哈希。
// 不变量：事件标识与前后状态的指数标识一致，后状态时间不晚于事件时间且策略哈希闭合，
// 前状态若存在须同策略且时间不晚于事件；降级事件可保留较旧的冻结后状态。
// 失败语义：证据未闭合覆盖状态时构造抛出 IllegalArgumentException；事件哈希在构造时重算，
// 相等性仅由事件哈希决定，保证同内容事件幂等可去重。

package org.sectorbourse.contracts.index;

import java.util.Objects;
import java.util.Optional;

/**
 * 不可变的仅追加索引生命周期事件。
 *
 * <p>事件日标识所尝试的更新。降级事件可能保留一个较旧的冻结 后状态，其日和 tick 不晚于观察到的事件时间。
 */
public final class IndexEventV1 {
  private final String eventId;
  private final String idempotencyKey;
  private final String indexId;
  private final Optional<IndexReadModelV1> beforeState;
  private final IndexReadModelV1 afterState;
  private final long gameDay;
  private final long marketTick;
  private final IndexReasonCodeV1 reasonCode;
  private final String policyHash;
  private final String eventHash;

  /**
   * 创建一个仅追加的索引事件。
   *
   * @param eventId 确定性事件标识
   * @param idempotencyKey 命令幂等键
   * @param indexId 稳定索引标识
   * @param beforeState 可选的前一状态
   * @param afterState 事件之后发布的状态
   * @param gameDay 事件游戏日
   * @param marketTick 事件市场 tick
   * @param reasonCode 稳定事件原因
   * @param policyHash 精确索引策略哈希
   * @throws IllegalArgumentException 如果事件证据未闭合覆盖其状态
   */
  public IndexEventV1(
      String eventId,
      String idempotencyKey,
      String indexId,
      Optional<IndexReadModelV1> beforeState,
      IndexReadModelV1 afterState,
      long gameDay,
      long marketTick,
      IndexReasonCodeV1 reasonCode,
      String policyHash) {
    this.eventId = IndexContractText.requireIdentifier(eventId, "eventId", 160);
    this.idempotencyKey =
        IndexContractText.requireIdentifier(idempotencyKey, "idempotencyKey", 160);
    this.indexId = IndexContractText.requireIdentifier(indexId, "indexId", 32);
    this.beforeState = Objects.requireNonNull(beforeState, "beforeState");
    this.afterState = Objects.requireNonNull(afterState, "afterState");
    if (!indexId.equals(afterState.indexId())
        || (beforeState.isPresent() && !indexId.equals(beforeState.get().indexId()))) {
      throw new IllegalArgumentException("index event identity does not close");
    }
    if (gameDay < 0L || marketTick < 0L) {
      throw new IllegalArgumentException("index event time must be non-negative");
    }
    this.gameDay = gameDay;
    this.marketTick = marketTick;
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    this.policyHash = IndexContractText.requireSha256(policyHash, "policyHash");
    if (afterState.gameDay() > gameDay
        || (afterState.gameDay() == gameDay && afterState.marketTick() > marketTick)
        || !afterState.policyHash().equals(this.policyHash)) {
      throw new IllegalArgumentException("index event does not close over its after-state");
    }
    if (beforeState.isPresent()
        && (!beforeState.get().policyHash().equals(this.policyHash)
            || beforeState.get().gameDay() > gameDay
            || (beforeState.get().gameDay() == gameDay
                && beforeState.get().marketTick() > marketTick))) {
      throw new IllegalArgumentException("index event before-state evidence does not close");
    }
    this.eventHash = IndexHashV1.recomputeEventHash(this);
  }

  /**
   * 返回确定性事件标识。
   *
   * @return 事件标识
   */
  public String eventId() {
    return eventId;
  }

  /**
   * 返回命令幂等键。
   *
   * @return 命令幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回稳定索引标识。
   *
   * @return 索引标识
   */
  public String indexId() {
    return indexId;
  }

  /**
   * 返回可选的前一状态。
   *
   * @return 前一状态（如果存在）
   */
  public Optional<IndexReadModelV1> beforeState() {
    return beforeState;
  }

  /**
   * 返回此事件之后的状态。
   *
   * @return 后状态
   */
  public IndexReadModelV1 afterState() {
    return afterState;
  }

  /**
   * 返回事件游戏日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回事件市场 tick。
   *
   * @return 非负市场 tick
   */
  public long marketTick() {
    return marketTick;
  }

  /**
   * 返回稳定事件原因。
   *
   * @return 事件原因
   */
  public IndexReasonCodeV1 reasonCode() {
    return reasonCode;
  }

  /**
   * 返回精确策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回规范事件哈希。
   *
   * @return 小写 SHA-256 事件哈希
   */
  public String eventHash() {
    return eventHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IndexEventV1)) {
      return false;
    }
    return eventHash.equals(((IndexEventV1) other).eventHash);
  }

  @Override
  public int hashCode() {
    return eventHash.hashCode();
  }
}
