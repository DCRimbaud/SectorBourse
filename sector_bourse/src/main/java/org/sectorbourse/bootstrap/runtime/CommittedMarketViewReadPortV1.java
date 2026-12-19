/*
 * 职责：暴露一次屏障租约内捕获的轻量市场 UI 视图。
 * 边界：不返回账户、成交 journal、风险或全市场逐 tick 样本。
 */
package org.sectorbourse.bootstrap.runtime;

/** 终端市场视图的只读端口。 */
public interface CommittedMarketViewReadPortV1 {
  /**
   * 读取当前市场、前一价和有界 clean-mark 历史。
   *
   * @param maximumCleanMarks 每个市场最多返回的 clean-mark 点数
   * @return 轻量不可变市场视图
   */
  CommittedMarketViewSnapshotV1 readCommittedMarketView(int maximumCleanMarks);
}
