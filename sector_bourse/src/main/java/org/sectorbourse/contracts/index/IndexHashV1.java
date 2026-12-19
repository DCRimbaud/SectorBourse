// 指数合约的公开类型化规范哈希门面，仅暴露按对象类型固定的语义哈希入口。
// 不变量：所有哈希均为小写 SHA-256，字段顺序由规范编码固定，调用方无法以任意顺序或自定义编码参与哈希。
// 输入为不可变的策略、快照、命令、成分集、读模型与事件；空引用立即抛出 NullPointerException，不产生部分哈希。
// 合格标的池哈希刻意排除报价覆盖、日期与标记证据，仅绑定公司身份、工具身份与自由流通股数，公司身份重复时抛出 IllegalArgumentException。
// 事件身份与日志键由固定域分隔符派生，同一幂等键与命令哈希必须得到相同结果，禁止跨域复用。

package org.sectorbourse.contracts.index;

import java.util.List;
import java.util.Objects;

/**
 * 面向指数合约的公开类型化规范哈希 API。
 *
 * <p>该 API 刻意只暴露语义哈希操作。它不暴露通用的 字符串编码器或可变哈希状态，因此调用方无法静默地以不同字段顺序进行哈希。
 */
public final class IndexHashV1 {
  private IndexHashV1() {}

  /**
   * 从完整的策略负载重新计算策略哈希。
   *
   * @param policy 指数策略
   * @return 小写 SHA-256 策略哈希
   */
  public static String recomputePolicyHash(IndexPolicyV1 policy) {
    return IndexCanonicalHash.policyHash(Objects.requireNonNull(policy, "policy"));
  }

  /**
   * 重新计算成分快照哈希。
   *
   * @param snapshot 规范化后的源快照
   * @return 小写 SHA-256 快照哈希
   */
  public static String recomputeSnapshotHash(IndexConstituentSnapshotV1 snapshot) {
    return IndexCanonicalHash.snapshotHash(Objects.requireNonNull(snapshot, "snapshot"));
  }

  /**
   * 重新计算更新命令哈希。
   *
   * @param command 更新命令
   * @return 小写 SHA-256 命令哈希
   */
  public static String recomputeCommandHash(IndexUpdateCommandV1 command) {
    return IndexCanonicalHash.commandHash(Objects.requireNonNull(command, "command"));
  }

  /**
   * 重新计算有序成分集哈希。
   *
   * @param constituents 有序的已发布成分
   * @return 小写 SHA-256 成分集哈希
   */
  public static String recomputeConstituentSetHash(List<IndexConstituentV1> constituents) {
    return IndexCanonicalHash.constituentSetHash(
        Objects.requireNonNull(constituents, "constituents"));
  }

  /**
   * 重新计算规范的合格标的池哈希。
   *
   * <p>该哈希绑定合格公司身份、映射后的工具身份和自由流通股数。 它刻意排除报价覆盖、日期、源扫描和标记证据，因此临时的 覆盖变化仍可与结构性的标的池或自由流通股调整区分开来。
   *
   * @param constituents 任意顺序的完全合格源成分
   * @return 小写 SHA-256 合格标的池哈希
   * @throws IllegalArgumentException 如果公司身份重复
   */
  public static String recomputeEligibleUniverseHash(List<IndexConstituentInputV1> constituents) {
    return IndexCanonicalHash.eligibleUniverseHash(
        Objects.requireNonNull(constituents, "constituents"));
  }

  /**
   * 重新计算完整的读模型哈希。
   *
   * @param readModel 指数读模型
   * @return 小写 SHA-256 读模型哈希
   */
  public static String recomputeReadModelHash(IndexReadModelV1 readModel) {
    return IndexCanonicalHash.readModelHash(Objects.requireNonNull(readModel, "readModel"));
  }

  /**
   * 重新计算只追加事件哈希。
   *
   * @param event 指数事件
   * @return 小写 SHA-256 事件哈希
   */
  public static String recomputeEventHash(IndexEventV1 event) {
    return IndexCanonicalHash.eventHash(Objects.requireNonNull(event, "event"));
  }

  /**
   * 从命令键和命令哈希派生确定性的事件身份。
   *
   * @param idempotencyKey 命令幂等键
   * @param commandHash 规范命令哈希
   * @return 小写 SHA-256 事件身份
   */
  public static String eventId(String idempotencyKey, String commandHash) {
    return IndexCanonicalHash.derivedKey(
        "INDEX_EVENT_ID_V1",
        Objects.requireNonNull(idempotencyKey, "idempotencyKey"),
        Objects.requireNonNull(commandHash, "commandHash"));
  }

  /**
   * 为单个指数命令派生确定性的日志键。
   *
   * @param indexId 稳定的指数身份
   * @param idempotencyKey 命令幂等键
   * @return 小写 SHA-256 日志键
   */
  public static String eventKey(String indexId, String idempotencyKey) {
    return IndexCanonicalHash.derivedKey(
        "INDEX_EVENT_KEY_V1",
        Objects.requireNonNull(indexId, "indexId"),
        Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
  }
}
