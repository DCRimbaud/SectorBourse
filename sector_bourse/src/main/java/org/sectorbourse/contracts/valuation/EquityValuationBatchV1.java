// 股权估值批次：按稳定身份组合多个估值候选和批次哈希。
// 重复标的、重复身份或规范排序破坏必须拒绝；批次不持有未提交输入。
package org.sectorbourse.contracts.valuation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 在单一策略下确定性生成的一批基础估值候选。 */
public final class EquityValuationBatchV1 {
  private static final Comparator<EquityValuationCandidateV1> CANDIDATE_ORDER =
      Comparator.comparing(EquityValuationCandidateV1::instrumentId)
          .thenComparing(EquityValuationCandidateV1::companyId)
          .thenComparingLong(EquityValuationCandidateV1::generation);

  private final String policyHash;
  private final List<EquityValuationCandidateV1> candidates;
  private final String batchHash;

  /**
   * 创建一个确定性的候选批次。
   *
   * @param policyHash 由每个候选共享的精确策略哈希
   * @param candidates 估值候选
   * @throws IllegalArgumentException 如果策略不一致或存在重复的金融工具
   */
  public EquityValuationBatchV1(String policyHash, List<EquityValuationCandidateV1> candidates) {
    this.policyHash = ValuationContractText.requireSha256(policyHash, "policyHash");
    this.candidates = sortedCandidates(candidates, this.policyHash);
    this.batchHash = ValuationCanonicalHash.batch(this);
  }

  /**
   * 返回该批次共享的策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回按金融工具标识排序的候选。
   *
   * @return 不可变的候选列表
   */
  public List<EquityValuationCandidateV1> candidates() {
    return Collections.unmodifiableList(new ArrayList<EquityValuationCandidateV1>(candidates));
  }

  /**
   * 返回候选数量。
   *
   * @return 非负数量
   */
  public int size() {
    return candidates.size();
  }

  /**
   * 返回规范化的批次哈希。
   *
   * @return 小写 SHA-256 批次哈希
   */
  public String batchHash() {
    return batchHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EquityValuationBatchV1)) {
      return false;
    }
    return batchHash.equals(((EquityValuationBatchV1) other).batchHash);
  }

  @Override
  public int hashCode() {
    return batchHash.hashCode();
  }

  private static List<EquityValuationCandidateV1> sortedCandidates(
      List<EquityValuationCandidateV1> values, String policyHash) {
    Objects.requireNonNull(values, "candidates");
    List<EquityValuationCandidateV1> copied =
        new ArrayList<EquityValuationCandidateV1>(values.size());
    Set<String> instruments = new HashSet<String>();
    for (EquityValuationCandidateV1 value : values) {
      EquityValuationCandidateV1 checked = Objects.requireNonNull(value, "candidate");
      if (!policyHash.equals(checked.policyHash())) {
        throw new IllegalArgumentException("batch candidates must share one policy");
      }
      if (!instruments.add(checked.instrumentId())) {
        throw new IllegalArgumentException("batch contains duplicate instrument identity");
      }
      copied.add(checked);
    }
    Collections.sort(copied, CANDIDATE_ORDER);
    return Collections.unmodifiableList(copied);
  }
}
