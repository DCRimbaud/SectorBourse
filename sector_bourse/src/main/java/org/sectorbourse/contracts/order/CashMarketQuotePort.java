// 读取端口：按品种 id 与非负 tick 读取一条已提交的现货市场报价。
// 返回不可变的 CashMarketQuoteV1；报价由应用边界提供，客户端命令不得自行选择。

package org.sectorbourse.contracts.order;

/** 读取端口，用于读取一条已提交的现货市场报价。 */
public interface CashMarketQuotePort {
  /**
   * 返回一个品种当前已提交的报价。
   *
   * @param instrumentId 稳定的品种标识
   * @param tick 请求的非负 tick
   * @return 不可变的报价
   */
  CashMarketQuoteV1 quote(String instrumentId, long tick);
}
