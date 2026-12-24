/*
 * 职责：把已提交公司生命周期与策略委托给 Rust ABI90 端口并返回规范化指数替换体。
 * 边界：只持有策略和投影端口；不筛选公司、分组、排序、分配权重、命名或计算哈希。
 * 失败语义：端口未绑定、公司列表为空引用或协议异常时 fail closed，不提交部分定义。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionProjectionPortV1;
import sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T;

/** 公司生命周期到 canonical 产品指数定义替换请求的只读适配器。 */
public final class StarsectorCompanyProductIndexAdapterV1 {
  private final ProductIndexDefinitionPolicyV1 policy;
  private final ProductIndexDefinitionProjectionPortV1 projection;

  /** 使用默认综合、行业和势力只读软预算创建适配器。 */
  public StarsectorCompanyProductIndexAdapterV1() {
    this(ProductIndexDefinitionPolicyV1.DEFAULT);
  }

  /** 使用显式玩家指数策略创建适配器。 */
  public StarsectorCompanyProductIndexAdapterV1(ProductIndexDefinitionPolicyV1 policy) {
    this(policy, StarsectorProductIndexDefinitionProjectionV1.INSTANCE);
  }

  StarsectorCompanyProductIndexAdapterV1(
      ProductIndexDefinitionPolicyV1 policy, ProductIndexDefinitionProjectionPortV1 projection) {
    this.policy = Objects.requireNonNull(policy, "policy");
    this.projection = Objects.requireNonNull(projection, "projection");
  }

  /**
   * 生成严格指数定义替换请求体。
   *
   * @param companies 当前已提交公司生命周期状态
   * @return 可直接交给 {@link LiveRuntimeDomainAdapterV1} 的 typed 指数定义替换体
   */
  public SxbProductIndexDefinitionPlannerReplacementBodyV1T replacementBody(
      List<CompanyLifecycleStateV1> companies) {
    Objects.requireNonNull(companies, "companies");
    return projection.replacementBody(companies, policy);
  }
}
