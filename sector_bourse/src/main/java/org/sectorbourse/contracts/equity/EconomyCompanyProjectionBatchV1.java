// 经济公司投影批次：组合来源观察、投影候选、排除项和策略证据。
// 批次输入必须已按公司身份与排除顺序规范化；构造器只校验排序、覆盖和哈希闭合。
package org.sectorbourse.contracts.equity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;

/** 从已分类的经济证据到 NPC 股票的确定性、完全可核算的投影。 */
public final class EconomyCompanyProjectionBatchV1 {
  private static final Comparator<EconomyCompanyProjectionV1> COMPANY_ORDER =
      Comparator.comparing((EconomyCompanyProjectionV1 value) -> value.company().companyId())
          .thenComparingLong(value -> value.company().generation());
  private static final Comparator<EconomyCompanyExclusionV1> EXCLUSION_ORDER =
      Comparator.comparing(EconomyCompanyExclusionV1::marketId)
          .thenComparing(EconomyCompanyExclusionV1::industryId)
          .thenComparing(value -> value.reason().name());

  private final String inputClassificationHash;
  private final int inputClassificationCount;
  private final EconomyCompanyProjectionPolicyV1 policy;
  private final List<EconomyCompanyProjectionV1> companies;
  private final List<EconomyCompanyExclusionV1> exclusions;
  private final String projectionBatchHash;

  /**
   * 创建一个确定性、完全可核算的投影批次。
   *
   * @param input 完整的源分类批次
   * @param policy 投影资格策略
   * @param companies 符合条件的公司投影
   * @param exclusions 显式排除项
   * @throws IllegalArgumentException 如果哈希、数量或源覆盖范围无效
   */
  public EconomyCompanyProjectionBatchV1(
      EconomySectorClassificationBatchV1 input,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> companies,
      List<EconomyCompanyExclusionV1> exclusions,
      String projectionBatchHash) {
    Objects.requireNonNull(input, "input");
    this.inputClassificationHash = input.classificationHash();
    this.inputClassificationCount = input.results().size();
    this.policy = Objects.requireNonNull(policy, "policy");
    this.companies = sortedCompanies(companies);
    this.exclusions = sortedExclusions(exclusions);
    validateIdentity();
    validateCoverage(input);
    this.projectionBatchHash = requireSha256(projectionBatchHash, "projectionBatchHash");
  }

  /**
   * 返回源分类批次哈希。
   *
   * @return 小写 SHA-256 分类批次哈希
   */
  public String inputClassificationHash() {
    return inputClassificationHash;
  }

  /**
   * 返回源分类的数量。
   *
   * @return 源分类数量
   */
  public int inputClassificationCount() {
    return inputClassificationCount;
  }

  /**
   * 返回已应用的投影策略。
   *
   * @return 投影策略
   */
  public EconomyCompanyProjectionPolicyV1 policy() {
    return policy;
  }

  /**
   * 按公司 ID 顺序返回公司投影。
   *
   * @return 不可变的公司投影
   */
  public List<EconomyCompanyProjectionV1> companies() {
    return Collections.unmodifiableList(new ArrayList<EconomyCompanyProjectionV1>(companies));
  }

  /**
   * 按确定性顺序返回被排除的源分类。
   *
   * @return 不可变的排除记录
   */
  public List<EconomyCompanyExclusionV1> exclusions() {
    return Collections.unmodifiableList(new ArrayList<EconomyCompanyExclusionV1>(exclusions));
  }

  /**
   * 返回已投影的公司数量。
   *
   * @return 公司数量
   */
  public int companyCount() {
    return companies.size();
  }

  /**
   * 返回被排除的源数量。
   *
   * @return 排除数量
   */
  public int exclusionCount() {
    return exclusions.size();
  }

  /**
   * 返回规范化的投影批次哈希。
   *
   * @return 小写 SHA-256 批次哈希
   */
  public String projectionBatchHash() {
    return projectionBatchHash;
  }

  private void validateIdentity() {
    Set<String> companyGenerations = new HashSet<String>();
    for (EconomyCompanyProjectionV1 company : companies) {
      String identity = company.company().companyId() + ":" + company.company().generation();
      if (!companyGenerations.add(identity)) {
        throw new IllegalArgumentException("projection batch contains duplicate company identity");
      }
    }
  }

  private void validateCoverage(EconomySectorClassificationBatchV1 input) {
    List<String> expected = new ArrayList<String>(inputClassificationCount);
    for (EconomySectorClassificationV1 classification : input.results()) {
      expected.add(classification.classificationHash());
    }
    List<String> accounted = new ArrayList<String>(inputClassificationCount);
    for (EconomyCompanyExclusionV1 exclusion : exclusions) {
      accounted.add(exclusion.classificationHash());
    }
    for (EconomyCompanyProjectionV1 company : companies) {
      accounted.addAll(company.sourceClassificationHashes());
    }
    Collections.sort(expected);
    Collections.sort(accounted);
    if (!expected.equals(accounted)) {
      throw new IllegalArgumentException(
          "every input classification must be projected or explicitly excluded");
    }
  }

  private static List<EconomyCompanyProjectionV1> sortedCompanies(
      List<EconomyCompanyProjectionV1> values) {
    Objects.requireNonNull(values, "companies");
    List<EconomyCompanyProjectionV1> copied =
        new ArrayList<EconomyCompanyProjectionV1>(values.size());
    for (EconomyCompanyProjectionV1 value : values) {
      copied.add(Objects.requireNonNull(value, "company"));
    }
    requireSorted(copied, COMPANY_ORDER, "projection companies");
    return Collections.unmodifiableList(copied);
  }

  private static List<EconomyCompanyExclusionV1> sortedExclusions(
      List<EconomyCompanyExclusionV1> values) {
    Objects.requireNonNull(values, "exclusions");
    List<EconomyCompanyExclusionV1> copied =
        new ArrayList<EconomyCompanyExclusionV1>(values.size());
    for (EconomyCompanyExclusionV1 value : values) {
      copied.add(Objects.requireNonNull(value, "exclusion"));
    }
    requireSorted(copied, EXCLUSION_ORDER, "projection exclusions");
    return Collections.unmodifiableList(copied);
  }

  private static <T> void requireSorted(List<T> values, Comparator<? super T> order, String label) {
    for (int index = 1; index < values.size(); index++) {
      if (order.compare(values.get(index - 1), values.get(index)) > 0) {
        throw new IllegalArgumentException(label + " must already be canonically sorted");
      }
    }
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
