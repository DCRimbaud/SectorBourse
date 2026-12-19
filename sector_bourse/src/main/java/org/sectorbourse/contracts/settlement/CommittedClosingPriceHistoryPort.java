// 已提交官方收盘价历史的只读端口，按工具与截止比赛日读取结构化历史。
// 边界：只返回已持久化的日终收盘价，禁止用最后 tick、可执行报价或未发布候选价替代。

package org.sectorbourse.contracts.settlement;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 已提交官方收盘价历史的只读数据源。
 *
 * <p>实现必须只返回已持久化的日终收盘价。不得用以下内容替代： 最后处理的 tick、可执行报价、干净估值（clean mark）或未发布的市场候选价。
 */
public interface CommittedClosingPriceHistoryPort extends MutationBarrierAwareV1 {
  /**
   * 读取已提交的官方收盘价，截止到某个包含在内的比赛日。
   *
   * @param instrumentId 稳定的股票工具标识
   * @param throughGameDay 包含在内的非负历史截止日
   * @param targetWindowDays 要返回的最新观测记录的正数最大条数
   * @return 结构化的已提交历史，绝不返回伪造的占位数据
   */
  CommittedClosingPriceHistoryV1 history(
      String instrumentId, long throughGameDay, int targetWindowDays);
}
