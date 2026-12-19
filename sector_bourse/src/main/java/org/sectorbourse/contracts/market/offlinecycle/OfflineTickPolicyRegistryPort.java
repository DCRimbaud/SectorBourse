// 离线市场日开盘时解析不可变 tick 策略的端口接口。
// 输入为稳定策略 ID、非负版本号与非创世测试数据来源哈希，输出 OfflineTickPolicyLookupResultV1。
// 实现方需保证结果不可变且失败时返回稳定原因码而非抛异常。

package org.sectorbourse.contracts.market.offlinecycle;

import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/** 解析一个离线市场交易日开盘时使用的不可变 tick 策略。 */
public interface OfflineTickPolicyRegistryPort {
  /**
   * 为非生产环境的测试数据来源解析一个所请求的策略。
   *
   * @param policyId 通用且稳定的策略标识符
   * @param policyVersion 所请求的非负策略版本
   * @param fixtureProvenanceHash 非创世测试数据来源哈希
   * @return 不可变的策略查找结果
   */
  OfflineTickPolicyLookupResultV1 resolve(
      String policyId, long policyVersion, NonGenesisHashRefV1 fixtureProvenanceHash);
}
