// 指数哈希校验器：从读模型和成分证据重算规范哈希。
// 校验失败表示证据被篡改或不完整，调用方不得继续发布指数点位。
package org.sectorbourse.contracts.index;

import java.util.List;
import java.util.Objects;

/** 针对索引合约哈希的类型化二次校验器。 */
public final class IndexHashVerifierV1 {
  private IndexHashVerifierV1() {}

  /**
   * 将策略存储的哈希与其完整负载进行校验。
   *
   * @param policy 索引策略
   * @return 当存储的哈希匹配时为 {@code true}
   */
  public static boolean policyMatches(IndexPolicyV1 policy) {
    return Objects.requireNonNull(policy, "policy")
        .policyHash()
        .equals(IndexHashV1.recomputePolicyHash(policy));
  }

  /**
   * 校验成分快照存储的哈希。
   *
   * @param snapshot 来源快照
   * @return 当存储的哈希匹配时为 {@code true}
   */
  public static boolean snapshotMatches(IndexConstituentSnapshotV1 snapshot) {
    return Objects.requireNonNull(snapshot, "snapshot")
        .snapshotHash()
        .equals(IndexHashV1.recomputeSnapshotHash(snapshot));
  }

  /**
   * 校验命令存储的哈希。
   *
   * @param command 更新命令
   * @return 当存储的哈希匹配时为 {@code true}
   */
  public static boolean commandMatches(IndexUpdateCommandV1 command) {
    return Objects.requireNonNull(command, "command")
        .commandHash()
        .equals(IndexHashV1.recomputeCommandHash(command));
  }

  /**
   * 校验已发布的成分集合哈希。
   *
   * @param constituents 已发布的成分
   * @param expectedHash 预期哈希
   * @return 当哈希匹配时为 {@code true}
   */
  public static boolean constituentSetMatches(
      List<IndexConstituentV1> constituents, String expectedHash) {
    Objects.requireNonNull(constituents, "constituents");
    return Objects.requireNonNull(expectedHash, "expectedHash")
        .equals(IndexHashV1.recomputeConstituentSetHash(constituents));
  }

  /**
   * 将规范的可选标的全集哈希与其来源输入进行校验。
   *
   * @param constituents 完整的可选来源标的全集
   * @param expectedHash 预期的可选标的全集哈希
   * @return 当哈希匹配时为 {@code true}
   */
  public static boolean eligibleUniverseMatches(
      List<IndexConstituentInputV1> constituents, String expectedHash) {
    Objects.requireNonNull(constituents, "constituents");
    return Objects.requireNonNull(expectedHash, "expectedHash")
        .equals(IndexHashV1.recomputeEligibleUniverseHash(constituents));
  }

  /**
   * 校验读模型哈希。
   *
   * @param readModel 读模型
   * @return 当存储的哈希匹配时为 {@code true}
   */
  public static boolean readModelMatches(IndexReadModelV1 readModel) {
    return Objects.requireNonNull(readModel, "readModel")
        .readModelHash()
        .equals(IndexHashV1.recomputeReadModelHash(readModel));
  }

  /**
   * 校验只追加事件哈希。
   *
   * @param event 要校验的只追加事件
   * @return 当存储的哈希匹配时为 {@code true}
   */
  public static boolean eventMatches(IndexEventV1 event) {
    return Objects.requireNonNull(event, "event")
        .eventHash()
        .equals(IndexHashV1.recomputeEventHash(event));
  }
}
