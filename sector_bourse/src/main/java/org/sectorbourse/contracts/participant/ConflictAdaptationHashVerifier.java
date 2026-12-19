/*
 * 文件职责：复算冲突适应策略和状态规范哈希，供恢复与测试验证。
 * 边界：只读取不可变值，不访问游戏或运行时。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;

/** 冲突适应契约的哈希复算器。 */
public final class ConflictAdaptationHashVerifier {
  private ConflictAdaptationHashVerifier() {}

  public static String recomputePolicyHash(ConflictAdaptationPolicyV1 value) {
    return CanonicalParticipantHash.conflictPolicy(Objects.requireNonNull(value, "value"));
  }

  public static String recomputeStateHash(ConflictAdaptationStateV1 value) {
    return CanonicalParticipantHash.conflictState(Objects.requireNonNull(value, "value"));
  }
}
