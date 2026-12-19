// Stage 2B 完全哈希离线市场候选根的单根仓库端口，暴露唯一权威根与原子发布操作。
// load 返回当前根或尚未发布时为空；publish 针对冻结的期望根围栏发布候选，拒绝时返回 REJECTED 加稳定原因且无回执，重放返回原始回执且不推进根。
// 实现者必须保证发布同步契约下 load 能观察到成功的 publish；从不创建合成创世根，publish 结果不含观察到的根。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Optional;

/**
 * 用于完全哈希的 Stage 2B 离线市场候选者的单根仓库端口。
 *
 * <p>该端口暴露一个权威根和一个原子发布操作。它从不创建 合成的创世根，也不从 {@link #publish} 报告观察到的根。实现者必须 在其发布同步契约下使 {@link #load()}
 * 观察到成功的 {@link #publish}。
 */
public interface OfflineMarketRootRepositoryPort {
  /**
   * 加载当前已发布的唯一根。
   *
   * @return 当前不可变根，或在尚未发布任何根时为空
   */
  Optional<OfflineMarketRootV1> load();

  /**
   * 尝试针对其冻结的期望根围栏发布一个完全哈希的候选者。
   *
   * <p>预期的业务拒绝返回 {@code REJECTED}，并附带稳定的原因且不返回回执。 成功的重放返回原始回执，且不推进根。
   *
   * @param request 不可变的发布请求
   * @return 不含观察到的根的不可变发布结果
   */
  OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request);
}
