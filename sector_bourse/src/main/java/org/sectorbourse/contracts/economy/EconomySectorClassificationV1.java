// 行业分类结果：保留原始观察，并给出分类、未分类或冲突状态。
// 成功结果绑定胜出部门、最高优先级规则和候选规则；分类哈希覆盖状态、证据与默认聚合键。
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 对单条原始行业观察结果的不可变语义分类。 */
public final class EconomySectorClassificationV1 {
  private final EconomyIndustryObservationV1 observation;
  private final EconomyClassificationStatusV1 status;
  private final Optional<EconomySectorDefinitionV1> sector;
  private final Optional<String> selectedRuleKey;
  private final List<String> candidateRuleKeys;
  private final EconomyAggregationKeyV1 aggregationKey;
  private final String classificationHash;

  /**
   * 创建一个成功的分类。
   *
   * @param observation 保留的原始观察结果
   * @param sector 胜出的语义行业
   * @param selectedRuleKey 所选规则的确定性证据键
   * @param candidateRuleKeys 具有相同胜出定义的所有最高优先级规则
   * @param aggregationKey 调用方拥有的默认聚合键
   * @return 不可变的已分类结果
   * @throws IllegalArgumentException 如果证据不一致
   */
  public static EconomySectorClassificationV1 classified(
      EconomyIndustryObservationV1 observation,
      EconomySectorDefinitionV1 sector,
      String selectedRuleKey,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    return new EconomySectorClassificationV1(
        observation,
        EconomyClassificationStatusV1.CLASSIFIED,
        Optional.of(Objects.requireNonNull(sector, "sector")),
        Optional.of(Objects.requireNonNull(selectedRuleKey, "selectedRuleKey")),
        candidateRuleKeys,
        aggregationKey);
  }

  /**
   * 为未匹配任何规则的观察结果创建结果。
   *
   * @param observation 保留的原始观察结果
   * @param aggregationKey 保守的未分类聚合键
   * @return 不可变的未分类结果
   */
  public static EconomySectorClassificationV1 unclassified(
      EconomyIndustryObservationV1 observation, EconomyAggregationKeyV1 aggregationKey) {
    return new EconomySectorClassificationV1(
        observation,
        EconomyClassificationStatusV1.UNCLASSIFIED,
        Optional.<EconomySectorDefinitionV1>empty(),
        Optional.<String>empty(),
        java.util.Collections.<String>emptyList(),
        aggregationKey);
  }

  /**
   * 为冲突的最高优先级规则创建保守结果。
   *
   * @param observation 保留的原始观察结果
   * @param candidateRuleKeys 冲突的最高优先级规则键
   * @param aggregationKey 保守的未分类聚合键
   * @return 具有未分类语义的不可变冲突结果
   */
  public static EconomySectorClassificationV1 conflict(
      EconomyIndustryObservationV1 observation,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    return new EconomySectorClassificationV1(
        observation,
        EconomyClassificationStatusV1.CONFLICT,
        Optional.<EconomySectorDefinitionV1>empty(),
        Optional.<String>empty(),
        candidateRuleKeys,
        aggregationKey);
  }

  private EconomySectorClassificationV1(
      EconomyIndustryObservationV1 observation,
      EconomyClassificationStatusV1 status,
      Optional<EconomySectorDefinitionV1> sector,
      Optional<String> selectedRuleKey,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    this.observation = Objects.requireNonNull(observation, "observation");
    this.status = Objects.requireNonNull(status, "status");
    this.sector = Objects.requireNonNull(sector, "sector");
    this.selectedRuleKey = Objects.requireNonNull(selectedRuleKey, "selectedRuleKey");
    this.candidateRuleKeys =
        EconomyContractText.stableTokens(candidateRuleKeys, "candidateRuleKeys");
    this.aggregationKey = Objects.requireNonNull(aggregationKey, "aggregationKey");
    validateState();
    this.classificationHash = EconomyCanonicalHash.classification(this);
  }

  /**
   * 返回完整的保留原始观察结果。
   *
   * @return 不可变的原始观察结果
   */
  public EconomyIndustryObservationV1 observation() {
    return observation;
  }

  /**
   * 返回稳定的分类状态。
   *
   * @return 分类状态
   */
  public EconomyClassificationStatusV1 status() {
    return status;
  }

  /**
   * 返回已分类时的胜出语义行业。
   *
   * @return 可选的语义行业
   */
  public Optional<EconomySectorDefinitionV1> sector() {
    return sector;
  }

  /**
   * 返回已分类时所选规则的证据键。
   *
   * @return 可选的提供方与规则键
   */
  public Optional<String> selectedRuleKey() {
    return selectedRuleKey;
  }

  /**
   * 按稳定顺序返回最高优先级的匹配规则键。
   *
   * @return 不可变的候选规则键
   */
  public List<String> candidateRuleKeys() {
    return Collections.unmodifiableList(new ArrayList<String>(candidateRuleKeys));
  }

  /**
   * 返回分类器发出的默认聚合键。
   *
   * @return 不可变的聚合键
   */
  public EconomyAggregationKeyV1 aggregationKey() {
    return aggregationKey;
  }

  /**
   * 返回已分类的角色，当没有语义 定义胜出时返回 {@link EconomySectorRoleV1#UNCLASSIFIED}。
   *
   * @return 生效的语义角色
   */
  public EconomySectorRoleV1 role() {
    return sector.isPresent() ? sector.get().role() : EconomySectorRoleV1.UNCLASSIFIED;
  }

  /**
   * 返回已分类时规范化的胜出行业标识符。
   *
   * @return 可选的规范化行业标识符
   */
  public Optional<String> sectorId() {
    return sector.isPresent() ? Optional.of(sector.get().sectorId()) : Optional.<String>empty();
  }

  /**
   * 返回完整分类结果的规范哈希。
   *
   * @return 小写 SHA-256 分类哈希
   */
  public String classificationHash() {
    return classificationHash;
  }

  private void validateState() {
    if (!aggregationKey.normalizedFactionId().equals(observation.normalizedFactionId())) {
      throw new IllegalArgumentException(
          "aggregation key faction must match the observation faction");
    }
    if (status == EconomyClassificationStatusV1.CLASSIFIED) {
      if (!sector.isPresent() || !selectedRuleKey.isPresent()) {
        throw new IllegalArgumentException("classified result requires a sector and selected rule");
      }
      if (!candidateRuleKeys.contains(selectedRuleKey.get())) {
        throw new IllegalArgumentException("selected rule must be one of the candidate rules");
      }
      if (aggregationKey.kind() != EconomyAggregationKindV1.FACTION_SECTOR
          || !aggregationKey.aggregationIdentity().equals(sector.get().sectorId())) {
        throw new IllegalArgumentException(
            "classified aggregation key must match the semantic sector");
      }
      return;
    }
    if (sector.isPresent() || selectedRuleKey.isPresent()) {
      throw new IllegalArgumentException(
          "unclassified and conflict results cannot select a semantic sector");
    }
    if (aggregationKey.kind() != EconomyAggregationKindV1.FACTION_UNCLASSIFIED_INDUSTRY
        || !aggregationKey.aggregationIdentity().equals(observation.normalizedIndustryId())) {
      throw new IllegalArgumentException(
          "unclassified aggregation key must retain the original industry identity");
    }
    if (status == EconomyClassificationStatusV1.UNCLASSIFIED && !candidateRuleKeys.isEmpty()) {
      throw new IllegalArgumentException("unclassified result cannot contain candidate rules");
    }
    if (status == EconomyClassificationStatusV1.CONFLICT && candidateRuleKeys.isEmpty()) {
      throw new IllegalArgumentException("conflict result requires candidate rules");
    }
  }
}
