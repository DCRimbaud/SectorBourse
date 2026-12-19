// 指数策略：冻结权重上限、成分资格、再平衡规则和策略哈希。
// 输入身份、阈值和算法版本必须闭包；策略变化必须生成新指数证据。
package org.sectorbourse.contracts.index;

import java.util.Objects;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.market.RatePpm;

/** MVP PXCI 综合指数的版本化策略。 */
public final class IndexPolicyV1 {
  /** 稳定的 MVP 综合指数标识。 */
  public static final String PXCI_INDEX_ID = "PXCI";

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String indexId;
  private final IndexLevel baseLevel;
  private final Divisor baseDivisor;
  private final ObservationQuality minimumQuality;
  private final HistoryMaturity minimumHistoryMaturity;
  private final int recoveryConsecutiveValidScans;
  private final RatePpm minimumMarkCoverage;
  private final String policyHash;

  /**
   * 创建一个版本化的指数策略。
   *
   * @param schemaVersion 正数的 schema 版本
   * @param canonicalEncodingVersion 正数的规范编码版本
   * @param indexId 稳定的指数标识，通常为 {@link #PXCI_INDEX_ID}
   * @param baseLevel 正数的基准点位
   * @param baseDivisor 正数的初始除数
   * @param minimumQuality 最低可接受的公司观测质量
   * @param minimumHistoryMaturity 最低可接受的公司历史成熟度
   * @param recoveryConsecutiveValidScans 正数的恢复窗口
   * @throws IllegalArgumentException 如果版本、阈值或指数标识无效
   */
  public IndexPolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String indexId,
      IndexLevel baseLevel,
      Divisor baseDivisor,
      ObservationQuality minimumQuality,
      HistoryMaturity minimumHistoryMaturity,
      int recoveryConsecutiveValidScans) {
    this(
        schemaVersion,
        canonicalEncodingVersion,
        indexId,
        baseLevel,
        baseDivisor,
        minimumQuality,
        minimumHistoryMaturity,
        recoveryConsecutiveValidScans,
        RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR / 2L));
  }

  /**
   * 创建一个带显式标记覆盖下限的版本化指数策略。
   *
   * @param schemaVersion 正数的 schema 版本
   * @param canonicalEncodingVersion 正数的规范编码版本
   * @param indexId 稳定的指数标识，通常为 {@link #PXCI_INDEX_ID}
   * @param baseLevel 正数的基准点位
   * @param baseDivisor 正数的初始除数
   * @param minimumQuality 最低可接受的公司观测质量
   * @param minimumHistoryMaturity 最低可接受的公司历史成熟度
   * @param recoveryConsecutiveValidScans 正数的恢复窗口
   * @param minimumMarkCoverage 单位区间内的最低已覆盖合格标记比例
   * @throws IllegalArgumentException 如果版本、阈值或指数标识无效
   */
  public IndexPolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String indexId,
      IndexLevel baseLevel,
      Divisor baseDivisor,
      ObservationQuality minimumQuality,
      HistoryMaturity minimumHistoryMaturity,
      int recoveryConsecutiveValidScans,
      RatePpm minimumMarkCoverage) {
    if (schemaVersion <= 0 || canonicalEncodingVersion <= 0) {
      throw new IllegalArgumentException("index policy versions must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.indexId = IndexContractText.requireIdentifier(indexId, "indexId", 32);
    if (!PXCI_INDEX_ID.equals(this.indexId)) {
      throw new IllegalArgumentException("MVP supports only the PXCI index");
    }
    this.baseLevel = Objects.requireNonNull(baseLevel, "baseLevel");
    this.baseDivisor = Objects.requireNonNull(baseDivisor, "baseDivisor");
    this.minimumQuality = Objects.requireNonNull(minimumQuality, "minimumQuality");
    this.minimumHistoryMaturity =
        Objects.requireNonNull(minimumHistoryMaturity, "minimumHistoryMaturity");
    if (recoveryConsecutiveValidScans <= 0) {
      throw new IllegalArgumentException("recovery window must be positive");
    }
    this.recoveryConsecutiveValidScans = recoveryConsecutiveValidScans;
    this.minimumMarkCoverage = Objects.requireNonNull(minimumMarkCoverage, "minimumMarkCoverage");
    if (this.minimumMarkCoverage.ppm() < 0L
        || this.minimumMarkCoverage.ppm() > RatePpm.RATIO_DENOMINATOR) {
      throw new IllegalArgumentException("minimum mark coverage must be a unit-interval rate");
    }
    this.policyHash = IndexHashV1.recomputePolicyHash(this);
  }

  /**
   * 返回正数的 schema 版本。
   *
   * @return 正数的 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 正数的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定的指数标识。
   *
   * @return PXCI 指数标识
   */
  public String indexId() {
    return indexId;
  }

  /**
   * 返回基准指数点位。
   *
   * @return 正数的基准点位
   */
  public IndexLevel baseLevel() {
    return baseLevel;
  }

  /**
   * 返回初始除数。
   *
   * @return 正数的基准除数
   */
  public Divisor baseDivisor() {
    return baseDivisor;
  }

  /**
   * 返回最低可接受的公司质量。
   *
   * @return 最低观测质量
   */
  public ObservationQuality minimumQuality() {
    return minimumQuality;
  }

  /**
   * 返回最低可接受的历史成熟度。
   *
   * @return 最低历史成熟度
   */
  public HistoryMaturity minimumHistoryMaturity() {
    return minimumHistoryMaturity;
  }

  /**
   * 返回恢复所需的连续有效扫描次数。
   *
   * @return 正数的恢复窗口
   */
  public int recoveryConsecutiveValidScans() {
    return recoveryConsecutiveValidScans;
  }

  /**
   * 返回其他方面合格成分的最低已覆盖比例。
   *
   * @return 单位区间内的最低标记覆盖率
   */
  public RatePpm minimumMarkCoverage() {
    return minimumMarkCoverage;
  }

  /**
   * 返回规范策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof IndexPolicyV1
            && policyHash.equals(((IndexPolicyV1) other).policyHash));
  }

  @Override
  public int hashCode() {
    return policyHash.hashCode();
  }
}
