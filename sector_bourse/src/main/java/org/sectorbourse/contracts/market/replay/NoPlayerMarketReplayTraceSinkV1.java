/*
 * 职责：接收无人市场回放的可选只读训练特征，不参与价格或状态提交。
 * 边界：实现方不得修改回放状态；异常会中止当前离线回放，正式运行时未安装 sink。
 */
package org.sectorbourse.contracts.market.replay;

/** 无人市场回放训练特征的可选接收端口。 */
public interface NoPlayerMarketReplayTraceSinkV1 {
  /** 无训练接收端口时使用的共享空实现。 */
  NoPlayerMarketReplayTraceSinkV1 NONE =
      new NoPlayerMarketReplayTraceSinkV1() {
        @Override
        public void accept(NoPlayerMarketReplayTraceRowV1 row) {
          if (row == null) {
            throw new NullPointerException("row");
          }
        }
      };

  /** 接收一个已完成的品种日特征。 */
  void accept(NoPlayerMarketReplayTraceRowV1 row);

  /** 返回不执行任何操作的实现。 */
  static NoPlayerMarketReplayTraceSinkV1 none() {
    return NONE;
  }
}
