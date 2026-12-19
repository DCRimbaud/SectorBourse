// 相对估值证据集：可选的行业与宽基指数滚动市盈率及其支持样本数。
// 不变量：倍数存在时必须为正且样本数为正；倍数缺失时样本数必须为零，缺失样本绝不折算为零倍数。
// 构造时通过 ValuationCanonicalHash 计算规范化 SHA-256 哈希，作为候选哈希的相对证据指纹。

package org.sectorbourse.contracts.valuation;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 用于相对市值化的可选行业与宽基指数滚动市盈率观测值。
 *
 * <p>每个存在的样本都要求为正的支持计数。缺失的样本保持为空，并且 永远不会被转换为零倍数。
 */
public final class RelativeValuationInputV1 {
  private final Optional<RatePpm> sectorTrailingPe;
  private final int sectorSampleCount;
  private final Optional<RatePpm> indexTrailingPe;
  private final int indexSampleCount;
  private final String relativeInputHash;

  /**
   * 创建一个相对估值证据集。
   *
   * @param sectorTrailingPe 可选的正数行业滚动市盈率倍数
   * @param sectorSampleCount 行业成分股数量，仅当倍数缺失时为零
   * @param indexTrailingPe 可选的正数宽基指数滚动市盈率倍数
   * @param indexSampleCount 宽基指数成分股数量，仅当倍数缺失时为零
   */
  public RelativeValuationInputV1(
      Optional<RatePpm> sectorTrailingPe,
      int sectorSampleCount,
      Optional<RatePpm> indexTrailingPe,
      int indexSampleCount) {
    this.sectorTrailingPe = Objects.requireNonNull(sectorTrailingPe, "sectorTrailingPe");
    this.sectorSampleCount = sectorSampleCount;
    this.indexTrailingPe = Objects.requireNonNull(indexTrailingPe, "indexTrailingPe");
    this.indexSampleCount = indexSampleCount;
    validateEvidence(sectorTrailingPe, sectorSampleCount, "sectorTrailingPe");
    validateEvidence(indexTrailingPe, indexSampleCount, "indexTrailingPe");
    this.relativeInputHash = ValuationCanonicalHash.relativeInput(this);
  }

  /**
   * 返回可选的行业滚动市盈率倍数。
   *
   * @return 可选的正数倍数
   */
  public Optional<RatePpm> sectorTrailingPe() {
    return sectorTrailingPe;
  }

  /**
   * 返回支持该倍数的行业成分股数量。
   *
   * @return 非负支持计数
   */
  public int sectorSampleCount() {
    return sectorSampleCount;
  }

  /**
   * 返回可选的宽基指数滚动市盈率倍数。
   *
   * @return 可选的正数倍数
   */
  public Optional<RatePpm> indexTrailingPe() {
    return indexTrailingPe;
  }

  /**
   * 返回支持该倍数的宽基指数成分股数量。
   *
   * @return 非负支持计数
   */
  public int indexSampleCount() {
    return indexSampleCount;
  }

  /**
   * 返回规范化的相对证据哈希值。
   *
   * @return 小写 SHA-256 哈希
   */
  public String relativeInputHash() {
    return relativeInputHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RelativeValuationInputV1)) {
      return false;
    }
    RelativeValuationInputV1 that = (RelativeValuationInputV1) other;
    return sectorSampleCount == that.sectorSampleCount
        && indexSampleCount == that.indexSampleCount
        && sectorTrailingPe.equals(that.sectorTrailingPe)
        && indexTrailingPe.equals(that.indexTrailingPe);
  }

  @Override
  public int hashCode() {
    return Objects.hash(sectorTrailingPe, sectorSampleCount, indexTrailingPe, indexSampleCount);
  }

  private static void validateEvidence(Optional<RatePpm> multiple, int sampleCount, String field) {
    if (multiple.isPresent()) {
      if (multiple.get().ppm() <= 0L) {
        throw new IllegalArgumentException(field + " must be a positive multiple");
      }
      if (sampleCount <= 0) {
        throw new IllegalArgumentException(field + " requires a positive sample count");
      }
    } else if (sampleCount != 0) {
      throw new IllegalArgumentException(field + " sample count must be zero when absent");
    }
  }
}
