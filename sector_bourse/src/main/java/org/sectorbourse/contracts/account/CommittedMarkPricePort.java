// 已提交清洁标价来源：为账户估值提供当前标的的已提交报价。
// 实现必须持有共享聚合屏障；不可用、过期或未来报价不得回退为其他价格。
package org.sectorbourse.contracts.account;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 为账户估值提供已提交清洁标价的只读来源。 */
public interface CommittedMarkPricePort extends MutationBarrierAwareV1 {
  /**
   * 返回该来源是否拥有该品种的已提交市场运行时。
   *
   * @param instrumentId 稳定的可见 ASCII 品种标识
   * @return 当可以请求已提交标记时为 {@code true}
   */
  boolean supportsInstrument(String instrumentId);

  /**
   * 返回一个品种当前的已提交干净标记。
   *
   * @param instrumentId 稳定的可见 ASCII 品种标识
   * @return 已提交报价，当没有可用的当前已提交状态时为空
   */
  Optional<MarkPriceQuoteV1> mark(String instrumentId);

  /**
   * 返回所有来源品种共用的已提交市场时钟和证据。
   *
   * @return 共用的已提交时钟，当任一来源缺少已提交状态时为空
   */
  Optional<CommittedMarketClockV1> clock();
}
