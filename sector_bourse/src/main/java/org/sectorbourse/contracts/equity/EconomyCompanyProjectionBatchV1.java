/*
 * 职责：承载 Rust ABI102/ABI155 已排序、覆盖闭合并计算 projectionBatchHash 的批次 DTO。
 * 边界：排序、身份唯一性、分类覆盖与哈希校验均由 Rust 单源完成。
 */
package org.sectorbourse.contracts.equity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;

/** 从已分类经济证据到 NPC 股票的确定性投影批次。 */
public final class EconomyCompanyProjectionBatchV1 {
  private final String inputClassificationHash;
  private final int inputClassificationCount;
  private final EconomyCompanyProjectionPolicyV1 policy;
  private final List<EconomyCompanyProjectionV1> companies;
  private final List<EconomyCompanyExclusionV1> exclusions;
  private final String projectionBatchHash;

  /** 兼容构造：只复制调用方已由 Rust 排序的结果并读取输入投影摘要。 */
  public EconomyCompanyProjectionBatchV1(
      EconomySectorClassificationBatchV1 input,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> companies,
      List<EconomyCompanyExclusionV1> exclusions,
      String projectionBatchHash) {
    this(
        Objects.requireNonNull(input, "input").classificationHash(),
        input.results().size(),
        policy,
        companies,
        exclusions,
        projectionBatchHash);
  }

  private EconomyCompanyProjectionBatchV1(
      String inputClassificationHash,
      int inputClassificationCount,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> companies,
      List<EconomyCompanyExclusionV1> exclusions,
      String projectionBatchHash) {
    this.inputClassificationHash =
        Objects.requireNonNull(inputClassificationHash, "inputClassificationHash");
    this.inputClassificationCount = inputClassificationCount;
    this.policy = Objects.requireNonNull(policy, "policy");
    this.companies =
        Collections.unmodifiableList(
            new ArrayList<EconomyCompanyProjectionV1>(
                Objects.requireNonNull(companies, "companies")));
    this.exclusions =
        Collections.unmodifiableList(
            new ArrayList<EconomyCompanyExclusionV1>(
                Objects.requireNonNull(exclusions, "exclusions")));
    this.projectionBatchHash = Objects.requireNonNull(projectionBatchHash, "projectionBatchHash");
  }

  /** 原样映射 Rust 已完成排序与覆盖校验的批次字段。 */
  public static EconomyCompanyProjectionBatchV1 fromAuthoritativeFields(
      String inputClassificationHash,
      int inputClassificationCount,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> companies,
      List<EconomyCompanyExclusionV1> exclusions,
      String projectionBatchHash) {
    return new EconomyCompanyProjectionBatchV1(
        inputClassificationHash,
        inputClassificationCount,
        policy,
        companies,
        exclusions,
        projectionBatchHash);
  }

  public String inputClassificationHash() {
    return inputClassificationHash;
  }

  public int inputClassificationCount() {
    return inputClassificationCount;
  }

  public EconomyCompanyProjectionPolicyV1 policy() {
    return policy;
  }

  public List<EconomyCompanyProjectionV1> companies() {
    return Collections.unmodifiableList(new ArrayList<EconomyCompanyProjectionV1>(companies));
  }

  public List<EconomyCompanyExclusionV1> exclusions() {
    return Collections.unmodifiableList(new ArrayList<EconomyCompanyExclusionV1>(exclusions));
  }

  public int companyCount() {
    return companies.size();
  }

  public int exclusionCount() {
    return exclusions.size();
  }

  public String projectionBatchHash() {
    return projectionBatchHash;
  }
}
