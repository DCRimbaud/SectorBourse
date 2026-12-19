// 不可变声明式分类规则：将经济证据谓词集合映射到唯一语义行业目标。
// 不变量：ruleId 为非空稳定标识符，priority 非负，criteria 至少含一个谓词，target 不得为未分类。
// ruleHash 在构造时由规范序列化计算，equals/hashCode 仅依赖该哈希，保证跨进程行为一致。
// 失败语义：参数为 null 抛 NullPointerException，标识符或优先级非法、条件为空抛 IllegalArgumentException。

package org.sectorbourse.contracts.economy;

import java.util.Objects;

/** 不可变的声明式规则，将原始经济证据映射到一个语义行业。 */
public final class EconomySectorRuleV1 {
  private final String ruleId;
  private final int priority;
  private final EconomyRuleCriteriaV1 criteria;
  private final EconomySectorDefinitionV1 target;
  private final String ruleHash;

  /**
   * 创建一个声明式分类规则。
   *
   * @param ruleId 在其提供者内唯一的稳定规则标识符
   * @param priority 非负优先级；在确定性平局裁决后，较大值胜出
   * @param criteria 必须全部匹配的谓词
   * @param target 非未分类的语义投影
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果规则标识符或优先级无效，或条件 不包含任何谓词
   */
  public EconomySectorRuleV1(
      String ruleId,
      int priority,
      EconomyRuleCriteriaV1 criteria,
      EconomySectorDefinitionV1 target) {
    this.ruleId = EconomyContractText.requireIdentifier(ruleId, "ruleId");
    if (priority < 0) {
      throw new IllegalArgumentException("priority must be non-negative");
    }
    this.priority = priority;
    this.criteria = Objects.requireNonNull(criteria, "criteria");
    if (!criteria.hasAnyCriteria()) {
      throw new IllegalArgumentException("classification rule must contain criteria");
    }
    this.target = Objects.requireNonNull(target, "target");
    this.ruleHash = EconomyCanonicalHash.sectorRule(this);
  }

  /**
   * 返回稳定的规则标识符。
   *
   * @return 稳定的规则标识符
   */
  public String ruleId() {
    return ruleId;
  }

  /**
   * 返回非负的规则优先级。
   *
   * @return 规则优先级
   */
  public int priority() {
    return priority;
  }

  /**
   * 返回不可变的规则条件。
   *
   * @return 规则条件
   */
  public EconomyRuleCriteriaV1 criteria() {
    return criteria;
  }

  /**
   * 返回非未分类的目标定义。
   *
   * @return 语义目标
   */
  public EconomySectorDefinitionV1 target() {
    return target;
  }

  /**
   * 返回绑定规则行为的规范哈希。
   *
   * @return 小写 SHA-256 规则哈希
   */
  public String ruleHash() {
    return ruleHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomySectorRuleV1)) {
      return false;
    }
    EconomySectorRuleV1 that = (EconomySectorRuleV1) other;
    return ruleHash.equals(that.ruleHash);
  }

  @Override
  public int hashCode() {
    return ruleHash.hashCode();
  }
}
