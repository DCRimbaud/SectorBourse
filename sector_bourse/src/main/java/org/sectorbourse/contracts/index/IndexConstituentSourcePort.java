// 窄数据源端口：按指数标识与游戏日加载已提交公司的成分快照，供指数发布流程消费。
// 失败语义：源不可用时返回空 Optional 而非抛异常；实现须遵守变更屏障契约以避免读取未提交状态。

package org.sectorbourse.contracts.index;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 窄数据源，将已提交的公司映射为指数标的输入。 */
public interface IndexConstituentSourcePort extends MutationBarrierAwareV1 {
  /**
   * 加载一个完整或不完整的源快照。
   *
   * @param indexId 稳定的指数标识
   * @param gameDay 非负的游戏日
   * @return 快照，当源不可用时为空
   */
  Optional<IndexConstituentSnapshotV1> load(String indexId, long gameDay);
}
