// 离线市场协调器的确定性时钟读取端口，read() 每次返回一个不可变时钟读数。
// 实现方必须保证读数确定性且单调推进，不得引入真实系统时间。

package org.sectorbourse.contracts.market.offlinecycle;

/** 为离线市场协调器提供确定性的时钟读数。 */
public interface OfflineMarketClockPort {
  /**
   * 读取一次当前确定性市场时钟。
   *
   * @return 不可变的时钟读数
   */
  OfflineMarketClockReadingV1 read();
}
