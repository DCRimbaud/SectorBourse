/*
 * 职责：冻结玩家可调的产品指数功能开关与软预算，不参与产品规范哈希。
 * 边界：策略只影响下一次定义生成；关闭类别不会删除已有历史、结算或账本记录。
 */
package org.sectorbourse.modules.index;

/** 不可变产品指数定义生成策略。 */
public final class ProductIndexDefinitionPolicyV1 {
  /** 默认策略。 */
  public static final ProductIndexDefinitionPolicyV1 DEFAULT =
      new ProductIndexDefinitionPolicyV1(true, true, true, 2, 12, 8);

  private final boolean compositeEnabled;
  private final boolean industryEnabled;
  private final boolean factionReadOnlyEnabled;
  private final int minimumGroupComponents;
  private final int maximumIndustryIndices;
  private final int maximumFactionIndices;

  /**
   * 创建产品指数生成策略。
   *
   * @param compositeEnabled 是否生成全市场综合指数
   * @param industryEnabled 是否生成行业指数
   * @param factionReadOnlyEnabled 是否生成势力只读指数
   * @param minimumGroupComponents 行业或势力指数的最少公司数
   * @param maximumIndustryIndices 行业指数数量软预算
   * @param maximumFactionIndices 势力只读指数数量软预算
   * @throws IllegalArgumentException 数量范围无效时抛出
   */
  public ProductIndexDefinitionPolicyV1(
      boolean compositeEnabled,
      boolean industryEnabled,
      boolean factionReadOnlyEnabled,
      int minimumGroupComponents,
      int maximumIndustryIndices,
      int maximumFactionIndices) {
    if (minimumGroupComponents < 1 || minimumGroupComponents > 32) {
      throw new IllegalArgumentException("minimumGroupComponents must be within 1..32");
    }
    if (maximumIndustryIndices < 0 || maximumIndustryIndices > 32) {
      throw new IllegalArgumentException("maximumIndustryIndices must be within 0..32");
    }
    if (maximumFactionIndices < 0 || maximumFactionIndices > 32) {
      throw new IllegalArgumentException("maximumFactionIndices must be within 0..32");
    }
    this.compositeEnabled = compositeEnabled;
    this.industryEnabled = industryEnabled;
    this.factionReadOnlyEnabled = factionReadOnlyEnabled;
    this.minimumGroupComponents = minimumGroupComponents;
    this.maximumIndustryIndices = maximumIndustryIndices;
    this.maximumFactionIndices = maximumFactionIndices;
  }

  /** 返回是否生成综合指数。 */
  public boolean compositeEnabled() {
    return compositeEnabled;
  }

  /** 返回是否生成行业指数。 */
  public boolean industryEnabled() {
    return industryEnabled;
  }

  /** 返回是否生成势力只读指数。 */
  public boolean factionReadOnlyEnabled() {
    return factionReadOnlyEnabled;
  }

  /** 返回行业或势力指数的最少公司数。 */
  public int minimumGroupComponents() {
    return minimumGroupComponents;
  }

  /** 返回行业指数数量软预算。 */
  public int maximumIndustryIndices() {
    return maximumIndustryIndices;
  }

  /** 返回势力只读指数数量软预算。 */
  public int maximumFactionIndices() {
    return maximumFactionIndices;
  }
}
