/*
 * 文件职责：复算参与者市场上下文规范哈希，供快照恢复和测试验证。
 * 边界：只读取不可变值，不访问游戏、状态存储或市场预算。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;

/** 参与者市场上下文哈希复算器。 */
public final class ParticipantMarketContextHashVerifier {
  private ParticipantMarketContextHashVerifier() {}

  public static String recompute(ParticipantMarketContextV1 value) {
    return CanonicalParticipantHash.marketContext(Objects.requireNonNull(value, "value"));
  }
}
