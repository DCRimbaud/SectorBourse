// 行业分类批次：把一组原始行业观察与分类结果按稳定身份组合。
// 重复分类和重复聚合键必须 fail closed；批次哈希绑定完整有序记录。
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;

/** 针对任意观测集的不可变确定性分类结果。 */
public final class EconomySectorClassificationBatchV1 {
  private static final Comparator<EconomySectorClassificationV1> RESULT_ORDER =
      new Comparator<EconomySectorClassificationV1>() {
        @Override
        public int compare(
            EconomySectorClassificationV1 left, EconomySectorClassificationV1 right) {
          EconomyIndustryObservationV1 leftObservation = left.observation();
          EconomyIndustryObservationV1 rightObservation = right.observation();
          int comparison = leftObservation.marketId().compareTo(rightObservation.marketId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = leftObservation.factionId().compareTo(rightObservation.factionId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = leftObservation.industryId().compareTo(rightObservation.industryId());
          if (comparison != 0) {
            return comparison;
          }
          comparison =
              compareOptionalLong(
                  leftObservation.sourceQuantity(), rightObservation.sourceQuantity());
          if (comparison != 0) {
            return comparison;
          }
          return leftObservation.observationHash().compareTo(rightObservation.observationHash());
        }
      };

  private final List<EconomySectorClassificationV1> results;
  private final String observationSetHash;
  private final String classificationHash;

  /**
   * 创建一个稳定批次，并对结果排序，与调用方顺序无关。
   *
   * @param results 要复制并排序的分类结果
   * @throws NullPointerException 如果集合或任何结果为 {@code null}
   */
  public EconomySectorClassificationBatchV1(List<EconomySectorClassificationV1> results) {
    Objects.requireNonNull(results, "results");
    List<EconomySectorClassificationV1> copied =
        new ArrayList<EconomySectorClassificationV1>(results.size());
    for (EconomySectorClassificationV1 result : results) {
      copied.add(Objects.requireNonNull(result, "result"));
    }
    ensureUniqueSourceIdentity(copied);
    Collections.sort(copied, RESULT_ORDER);
    this.results = Collections.unmodifiableList(copied);
    List<EconomyIndustryObservationV1> observations =
        new ArrayList<EconomyIndustryObservationV1>(copied.size());
    for (EconomySectorClassificationV1 result : copied) {
      observations.add(result.observation());
    }
    this.observationSetHash = EconomyCanonicalHash.observationSet(observations);
    this.classificationHash = EconomyCanonicalHash.classificationBatch(this);
  }

  /**
   * 按确定性的市场、阵营、行业和证据顺序返回结果。
   *
   * @return 不可变的已排序分类结果
   */
  public List<EconomySectorClassificationV1> results() {
    return results;
  }

  /**
   * 返回所有保留的原始观测的规范哈希。
   *
   * @return 小写 SHA-256 观测集哈希
   */
  public String observationSetHash() {
    return observationSetHash;
  }

  /**
   * 返回观测、规则证据、状态和聚合键的规范哈希。
   *
   * @return 小写 SHA-256 分类批次哈希
   */
  public String classificationHash() {
    return classificationHash;
  }

  /**
   * 统计成功的语义分类数量。
   *
   * @return 已分类计数
   */
  public int classifiedCount() {
    return count(EconomyClassificationStatusV1.CLASSIFIED);
  }

  /**
   * 统计没有匹配规则的观测数量。
   *
   * @return 未分类计数
   */
  public int unclassifiedCount() {
    return count(EconomyClassificationStatusV1.UNCLASSIFIED);
  }

  /**
   * 统计保守冲突结果的数量。
   *
   * @return 冲突计数
   */
  public int conflictCount() {
    return count(EconomyClassificationStatusV1.CONFLICT);
  }

  private int count(EconomyClassificationStatusV1 status) {
    int count = 0;
    for (EconomySectorClassificationV1 result : results) {
      if (result.status() == status) {
        count++;
      }
    }
    return count;
  }

  private static void ensureUniqueSourceIdentity(List<EconomySectorClassificationV1> results) {
    Set<String> sourceIdentities = new HashSet<String>();
    for (EconomySectorClassificationV1 result : results) {
      EconomyIndustryObservationV1 observation = result.observation();
      String identity =
          observation.marketId()
              + '\u0000'
              + observation.normalizedFactionId()
              + '\u0000'
              + observation.normalizedIndustryId();
      if (!sourceIdentities.add(identity)) {
        throw new IllegalArgumentException(
            "classification batch contains duplicate industry source identity");
      }
    }
  }

  private static int compareOptionalLong(OptionalLong left, OptionalLong right) {
    if (!left.isPresent()) {
      return right.isPresent() ? -1 : 0;
    }
    if (!right.isPresent()) {
      return 1;
    }
    return Long.compare(left.getAsLong(), right.getAsLong());
  }
}
