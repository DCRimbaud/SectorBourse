/*
 * 职责：定义游戏适配器读取结构化永久损伤和重启成本的只读扩展点。
 * 边界：实现方只能读取公开 API 或自身拥有的结构数据，不修改工业、市场或存档。
 * 失败语义：无法证明的字段返回 OptionalLong.empty()，禁止填零或从文本猜测。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.econ.Industry;

/** Starsector 工业停产结构化成本证据提供者。 */
@FunctionalInterface
public interface StarsectorIndustryDisruptionEvidenceProviderV1 {
  /**
   * 读取一个工业实例的显式成本证据。
   *
   * @param industry 当前战役主线程上的工业实例
   * @return 不可变证据；无法证明时返回全空证据
   */
  StarsectorIndustryDisruptionEvidenceV1 read(Industry industry);
}
