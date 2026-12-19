// 参与者合约哈希校验工具：对状态、策略、事件、覆盖、观测、日条目与日请求重算本地规范化哈希。
// 不变量：重算结果与对象内嵌哈希一致即视为对象未被篡改；输入为 null 时抛出 NullPointerException。
// 失败语义：重算值与存储值不符表明序列化或编码被破坏，调用方应据此拒绝对象而非静默接受。

package org.sectorbourse.contracts.participant;

import java.util.Objects;

/** 针对参与者合约的强类型对象本地规范化哈希重算。 */
public final class ParticipantObjectHashVerifier {

  /** 防止实例化。 */
  private ParticipantObjectHashVerifier() {}

  /**
   * 重算一个参与者状态哈希。
   *
   * @param value 待哈希的状态
   * @return 小写 SHA-256 值
   */
  public static String recomputeStateHash(ParticipantFlowStateV1 value) {
    return CanonicalParticipantHash.state(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算一个参与者策略哈希。
   *
   * @param value 待哈希的策略
   * @return 小写 SHA-256 值
   */
  public static String recomputePolicyHash(ParticipantFlowPolicyV1 value) {
    return CanonicalParticipantHash.policy(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算一个参与者事件哈希。
   *
   * @param value 待哈希的事件输入
   * @return 小写 SHA-256 值
   */
  public static String recomputeEventHash(ParticipantEventInputV1 value) {
    return CanonicalParticipantHash.event(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算一个参与者覆盖哈希。
   *
   * @param value 待哈希的覆盖
   * @return 小写 SHA-256 值
   */
  public static String recomputeCoverageHash(ParticipantCoverageV1 value) {
    return CanonicalParticipantHash.coverage(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算一个参与者观测哈希。
   *
   * @param value 待哈希的观测
   * @return 小写 SHA-256 值
   */
  public static String recomputeObservationHash(ParticipantTickObservationV1 value) {
    return CanonicalParticipantHash.observation(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算一个日累计条目哈希。
   *
   * @param value 待哈希的条目
   * @return 小写 SHA-256 值
   */
  public static String recomputeDayEntryHash(ParticipantDayAccumulationEntryV1 value) {
    return CanonicalParticipantHash.dayEntry(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算一个日累计请求哈希。
   *
   * @param value 待哈希的请求
   * @return 小写 SHA-256 值
   */
  public static String recomputeDayRequestHash(ParticipantDayAccumulationRequestV1 value) {
    return CanonicalParticipantHash.dayRequest(Objects.requireNonNull(value, "value"));
  }
}
