// 定义组与（AND-of-groups）规则条件：每个非空组必须命中，组内取值之间为 OR 语义。
// 商品维度的组可由观测行业上任意一个商品条目满足，行业维度只看行业自身字段。
// 构造时对全部集合做规范化去重，避免区域设置差异。
// 规则匹配由 Rust 分类 owner 执行；本类只携带不可变条件数据，hasAnyCriteria 用于区分显式空规则。

package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 不可变的组与（AND-of-groups）规则条件。
 *
 * <p>每个非空组都必须匹配。同一组内的值使用 OR 语义。行业和 商品组可由所观察行业上不同的商品条目满足。
 */
public final class EconomyRuleCriteriaV1 {
  private final List<String> industryIds;
  private final List<String> industryTags;
  private final List<String> industryCategories;
  private final List<String> commodityIds;
  private final List<String> commodityTags;
  private final List<String> commodityCategories;

  /**
   * 创建规范化后的不可变条件。
   *
   * @param industryIds 接受的规范化行业标识符
   * @param industryTags 接受的规范化行业标签
   * @param industryCategories 接受的规范化行业类别
   * @param commodityIds 接受的规范化商品标识符
   * @param commodityTags 接受的规范化商品标签
   * @param commodityCategories 接受的规范化商品类别
   * @throws NullPointerException 如果集合为 {@code null}
   */
  public EconomyRuleCriteriaV1(
      Collection<String> industryIds,
      Collection<String> industryTags,
      Collection<String> industryCategories,
      Collection<String> commodityIds,
      Collection<String> commodityTags,
      Collection<String> commodityCategories) {
    this.industryIds = EconomyContractText.normalizedTokens(industryIds, "industryIds");
    this.industryTags = EconomyContractText.normalizedTokens(industryTags, "industryTags");
    this.industryCategories =
        EconomyContractText.normalizedTokens(industryCategories, "industryCategories");
    this.commodityIds = EconomyContractText.normalizedTokens(commodityIds, "commodityIds");
    this.commodityTags = EconomyContractText.normalizedTokens(commodityTags, "commodityTags");
    this.commodityCategories =
        EconomyContractText.normalizedTokens(commodityCategories, "commodityCategories");
  }

  /**
   * 创建不含任何谓词的条件。
   *
   * @return 空条件
   */
  public static EconomyRuleCriteriaV1 empty() {
    return new EconomyRuleCriteriaV1(
        java.util.Collections.<String>emptyList(),
        java.util.Collections.<String>emptyList(),
        java.util.Collections.<String>emptyList(),
        java.util.Collections.<String>emptyList(),
        java.util.Collections.<String>emptyList(),
        java.util.Collections.<String>emptyList());
  }

  /**
   * 以稳定顺序返回接受的行业标识符。
   *
   * @return 不可变的规范化标识符
   */
  public List<String> industryIds() {
    return Collections.unmodifiableList(new ArrayList<String>(industryIds));
  }

  /**
   * 以稳定顺序返回接受的行业标签。
   *
   * @return 不可变的规范化标签
   */
  public List<String> industryTags() {
    return Collections.unmodifiableList(new ArrayList<String>(industryTags));
  }

  /**
   * 以稳定顺序返回接受的行业类别。
   *
   * @return 不可变的规范化类别
   */
  public List<String> industryCategories() {
    return Collections.unmodifiableList(new ArrayList<String>(industryCategories));
  }

  /**
   * 以稳定顺序返回接受的商品标识符。
   *
   * @return 不可变的规范化标识符
   */
  public List<String> commodityIds() {
    return Collections.unmodifiableList(new ArrayList<String>(commodityIds));
  }

  /**
   * 以稳定顺序返回接受的商品标签。
   *
   * @return 不可变的规范化标签
   */
  public List<String> commodityTags() {
    return Collections.unmodifiableList(new ArrayList<String>(commodityTags));
  }

  /**
   * 以稳定顺序返回接受的商品类别。
   *
   * @return 不可变的规范化类别
   */
  public List<String> commodityCategories() {
    return Collections.unmodifiableList(new ArrayList<String>(commodityCategories));
  }

  /**
   * 测试是否至少有一个谓词组包含值。
   *
   * @return 当此条件可以匹配时为 {@code true}
   */
  public boolean hasAnyCriteria() {
    return !industryIds.isEmpty()
        || !industryTags.isEmpty()
        || !industryCategories.isEmpty()
        || !commodityIds.isEmpty()
        || !commodityTags.isEmpty()
        || !commodityCategories.isEmpty();
  }
}
