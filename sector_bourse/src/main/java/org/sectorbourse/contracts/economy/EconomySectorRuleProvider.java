// 行业规则提供端口：向分类器提供带优先级、匹配条件和稳定键的规则。
// 实现必须返回确定性集合；缺失或冲突规则不得被静默降级为零值分类。
package org.sectorbourse.contracts.economy;

import java.util.List;

/** 显式可选的声明式经济部门规则提供者。 */
public interface EconomySectorRuleProvider {
  /**
   * 返回一个稳定的提供者标识符，仅用于确定性的规则排序和证据。
   *
   * @return 稳定的提供者标识符
   */
  String providerId();

  /**
   * 返回由该提供者拥有的规则。
   *
   * @return 不可变的或防御性复制的规则列表
   */
  List<EconomySectorRuleV1> rules();
}
