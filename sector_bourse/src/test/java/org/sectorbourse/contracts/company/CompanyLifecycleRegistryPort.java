// 公司生命周期注册表端口：向估值、退市和结算提供已提交公司状态。
// 读取必须绑定共享聚合屏障；查询不得返回未发布候选或伪造缺失公司。
package org.sectorbourse.contracts.company;

import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 只读已提交注册表，用于 NPC 公司生命周期状态与事件。 */
public interface CompanyLifecycleRegistryPort extends MutationBarrierAwareV1 {
  /**
   * 按规范标识查找一条已提交的公司。
   *
   * @param companyId 规范公司标识
   * @return 可选的已提交状态
   */
  Optional<CompanyLifecycleStateV1> find(String companyId);

  /**
   * 返回所有已提交的公司状态，按公司标识排序。
   *
   * @return 不可变状态列表
   */
  List<CompanyLifecycleStateV1> all();

  /**
   * 返回属于某个派系的公司。
   *
   * @param factionId 稳定的派系标识
   * @return 不可变状态列表
   */
  List<CompanyLifecycleStateV1> byFaction(String factionId);

  /**
   * 返回属于某个规范化行业的公司。
   *
   * @param normalizedSector 规范化行业标识
   * @return 不可变状态列表
   */
  List<CompanyLifecycleStateV1> bySector(String normalizedSector);

  /**
   * 返回覆盖某个市场标识的公司。
   *
   * @param marketId 稳定的市场标识
   * @return 不可变状态列表
   */
  List<CompanyLifecycleStateV1> byMarket(String marketId);

  /**
   * 返回某个公司的只追加事件。
   *
   * @param companyId 规范公司标识
   * @return 按提交顺序排列的不可变事件列表
   */
  List<CompanyLifecycleEventV1> events(String companyId);
}
