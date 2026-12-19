// 指数更新命令：携带预期版本、成分变更、除数与策略证据。
// 版本、代际和输入身份必须在应用前闭合；重放只能返回首次结果。
package org.sectorbourse.contracts.index;

import java.util.Objects;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;

/** 用于单次指数更新的不可变输入命令。 */
public final class IndexUpdateCommandV1 {
  private final String idempotencyKey;
  private final String indexId;
  private final long gameDay;
  private final CommittedMarketClockV1 marketClock;
  private final String policyHash;
  private final boolean rebalance;
  private final String commandHash;

  /**
   * 创建一个不可变的指数更新命令。
   *
   * @param idempotencyKey 稳定的命令幂等键
   * @param indexId 稳定的指数标识
   * @param gameDay 命令游戏日
   * @param marketClock 已提交的公共市场时钟
   * @param policyHash 精确的指数策略哈希
   * @param rebalance 此命令是否显式重新平衡成分集合
   * @throws IllegalArgumentException 如果标识、日期或哈希无效
   */
  public IndexUpdateCommandV1(
      String idempotencyKey,
      String indexId,
      long gameDay,
      CommittedMarketClockV1 marketClock,
      String policyHash,
      boolean rebalance) {
    this.idempotencyKey =
        IndexContractText.requireIdentifier(idempotencyKey, "idempotencyKey", 160);
    this.indexId = IndexContractText.requireIdentifier(indexId, "indexId", 32);
    if (gameDay < 0L) {
      throw new IllegalArgumentException("command gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.marketClock = Objects.requireNonNull(marketClock, "marketClock");
    this.policyHash = IndexContractText.requireSha256(policyHash, "policyHash");
    this.rebalance = rebalance;
    this.commandHash = IndexHashV1.recomputeCommandHash(this);
  }

  /**
   * 返回稳定的命令幂等键。
   *
   * @return 命令幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回稳定的指数标识。
   *
   * @return 指数标识
   */
  public String indexId() {
    return indexId;
  }

  /**
   * 返回命令游戏日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回已提交的公共市场时钟。
   *
   * @return 已提交的市场时钟
   */
  public CommittedMarketClockV1 marketClock() {
    return marketClock;
  }

  /**
   * 返回精确的指数策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回该命令是否显式请求重新平衡。
   *
   * @return 显式重新平衡标志
   */
  public boolean rebalance() {
    return rebalance;
  }

  /**
   * 返回规范化的命令哈希。
   *
   * @return 小写 SHA-256 命令哈希
   */
  public String commandHash() {
    return commandHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IndexUpdateCommandV1)) {
      return false;
    }
    IndexUpdateCommandV1 that = (IndexUpdateCommandV1) other;
    return gameDay == that.gameDay
        && rebalance == that.rebalance
        && idempotencyKey.equals(that.idempotencyKey)
        && indexId.equals(that.indexId)
        && marketClock.equals(that.marketClock)
        && policyHash.equals(that.policyHash)
        && commandHash.equals(that.commandHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(idempotencyKey, indexId, gameDay, marketClock, policyHash, rebalance);
  }
}
