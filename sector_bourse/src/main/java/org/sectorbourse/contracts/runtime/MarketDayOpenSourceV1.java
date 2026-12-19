// 次日开盘包来源端口：由当前已提交市场日生成完整且已验证的 MarketDayOpenBundleV1。
// openNextDay 接收当前日 id 与字典序通道列表，无法完整生成次日时抛出 RuntimeException。
// 默认重载方法从已提交市场状态映射提取品种键排序后委托单通道版本；能保留或暂停消失品种的来源应重写以当前状态为证据。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** 已验证的完整下一市场日开盘包的显式来源。 */
public interface MarketDayOpenSourceV1 {
  /**
   * 为确切的当前通道集合开启下一天。
   *
   * @param currentDayId 当前已提交的市场日
   * @param currentInstrumentIds 按字典序排列的当前通道标识
   * @return 完整且已验证的次日包
   * @throws RuntimeException 如果无法完整生成次日
   */
  MarketDayOpenBundleV1 openNextDay(long currentDayId, List<String> currentInstrumentIds);

  /**
   * 使用完整的市场状态证据开启下一天。
   *
   * <p>默认实现保持与仅通道来源的兼容性。能够保留或 暂停消失的品种的来源应重写此方法，并将当前状态用作 证据，而不是凭空生成新报价。
   *
   * @param currentDayId 当前已提交的市场日
   * @param currentMarkets 以品种标识为键的已提交市场状态
   * @return 完整且已验证的次日包
   */
  default MarketDayOpenBundleV1 openNextDay(
      long currentDayId, Map<String, FillStagedCommitMarketStateV1> currentMarkets) {
    List<String> instrumentIds = new ArrayList<String>(currentMarkets.keySet());
    Collections.sort(instrumentIds);
    return openNextDay(currentDayId, instrumentIds);
  }
}
