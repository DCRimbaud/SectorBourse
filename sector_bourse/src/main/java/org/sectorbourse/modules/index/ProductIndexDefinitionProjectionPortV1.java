/*
 * 职责：声明公司生命周期状态到 ABI24 指数定义替换体的只读投影端口。
 * 边界：不包含合格性筛选、分组、排序、权重或命名算法；实现必须委托 Rust owner。
 * 失败语义：端口未绑定或 Rust 拒绝时必须 fail closed，不回退 Java 规划逻辑。
 */
package org.sectorbourse.modules.index;

import java.util.List;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T;

/** 产品指数定义规划的窄只读端口。 */
@FunctionalInterface
public interface ProductIndexDefinitionProjectionPortV1 {
  /**
   * 生成可直接提交给 ABI24 的指数定义替换体。
   *
   * @param companies 已提交公司生命周期状态
   * @param policy 玩家可调软预算策略
   * @return 由 Rust 生成的 typed 指数定义替换体
   */
  SxbProductIndexDefinitionPlannerReplacementBodyV1T replacementBody(
      List<CompanyLifecycleStateV1> companies, ProductIndexDefinitionPolicyV1 policy);
}
