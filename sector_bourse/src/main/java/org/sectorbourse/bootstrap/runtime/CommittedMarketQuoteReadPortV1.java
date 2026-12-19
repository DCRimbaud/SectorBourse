/*
 * 职责：暴露一次屏障租约内捕获的最小已提交市场报价状态。
 * 边界：不包含账户、订单、成交历史、风险或存档证据。
 * 不变量：实现返回的全部 lane 必须共享同一 generation/day/tick。
 */
package org.sectorbourse.bootstrap.runtime;

/** 高频市场同步和 UI 修订检测使用的最小市场读取端口。 */
public interface CommittedMarketQuoteReadPortV1 {
  /**
   * 返回全部已提交市场 lane 的不可变快照。
   *
   * @return 最小市场报价快照
   */
  CommittedMarketQuoteSnapshotV1 readCommittedMarketQuotes();
}
