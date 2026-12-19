/*
 * 职责：声明原始行业观察到确定性分类批次的只读端口。
 * 边界：不包含规则匹配、默认规则、优先级冲突判定或聚合键生成；实现必须委托 Rust owner。
 * 失败语义：规则冲突、I/O 或协议错误必须抛出稳定异常，不得回退本地 Java 分类算法。
 */
package org.sectorbourse.contracts.economy;

import java.util.List;

/** 经济行业分类的窄只读端口。 */
@FunctionalInterface
public interface EconomySectorClassificationPortV1 {
  /**
   * 对全部观察执行一次分类。
   *
   * @param observations 保持原始证据的行业观察
   * @param customProviders 调用方提供的显式规则提供者
   * @param includeVanillaDefaults 是否合并内置保守默认规则
   * @return 确定性分类批次
   */
  EconomySectorClassificationBatchV1 classify(
      List<EconomyIndustryObservationV1> observations,
      List<EconomySectorRuleProvider> customProviders,
      boolean includeVanillaDefaults);
}
