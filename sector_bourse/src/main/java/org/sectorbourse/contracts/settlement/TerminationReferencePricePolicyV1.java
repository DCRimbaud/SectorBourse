// NPC 股票退市终止参考价的不可变版本化策略，固定样本窗口、新鲜度与延迟收集上限、中位数规则和价格量子。
// MVP 仅支持 STOCK_DELIST + OFFICIAL_CLOSE 组合，其他终止类型或值类型在构造时直接拒绝。
// 构造时校验各数量范围（minimumCertifiedDays 不超过 targetWindowDays 等），并即时计算规范策略哈希。
// equals/hashCode 仅基于 policyHash，哈希覆盖所有影响样本选择与认证值的字段。
// 提供 stockDefaultV1 工厂：十天认证官方收盘价、AVERAGE_CENTER 中位数、DEFER 回退。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/**
 * NPC 股票终止参考价的不可变版本化策略。
 *
 * <p>该策略固定了认证样本窗口、新鲜度与延迟收集上限、中位数 规则以及价格量子。MVP 仅支持普通 NPC 股票退市的已提交官方日终收盘价。规范策略哈希覆盖所有可能影响所选 样本或认证值的字段。
 */
public final class TerminationReferencePricePolicyV1 {
  /** 当前策略模式版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 当前规范编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String policyId;
  private final int policyVersion;
  private final TerminationKindV1 terminationKind;
  private final TerminationValueKindV1 valueKind;
  private final int targetWindowDays;
  private final int minimumCertifiedDays;
  private final int maxLatestSnapshotAgeDays;
  private final int maxDeferredCollectionDays;
  private final TerminationMedianRuleV1 medianRule;
  private final Price priceQuantum;
  private final TerminationPriceFallbackV1 fallback;
  private final String algorithmVersion;
  private final String policyHash;

  /**
   * 创建一个经过完整验证的终止参考价策略。
   *
   * @param policyId 稳定的策略标识
   * @param policyVersion 正的策略版本
   * @param terminationKind 受支持的终止类型
   * @param valueKind 受支持的参考值类型
   * @param targetWindowDays 正的目标样本数
   * @param minimumCertifiedDays 不大于目标值的正最小样本数
   * @param maxLatestSnapshotAgeDays 非负的新鲜度上限
   * @param maxDeferredCollectionDays 非负的截止后收集上限
   * @param medianRule 确定性的中位数规则
   * @param priceQuantum 正的量化单位
   * @param fallback 延迟样本行为
   * @param algorithmVersion 稳定的算法版本标识符
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、范围或受支持的 MVP 组合无效
   */
  public TerminationReferencePricePolicyV1(
      String policyId,
      int policyVersion,
      TerminationKindV1 terminationKind,
      TerminationValueKindV1 valueKind,
      int targetWindowDays,
      int minimumCertifiedDays,
      int maxLatestSnapshotAgeDays,
      int maxDeferredCollectionDays,
      TerminationMedianRuleV1 medianRule,
      Price priceQuantum,
      TerminationPriceFallbackV1 fallback,
      String algorithmVersion) {
    this.schemaVersion = SCHEMA_VERSION;
    this.canonicalEncodingVersion = CANONICAL_ENCODING_VERSION;
    this.policyId = SettlementText.requireIdentifier(policyId, "policyId", 128);
    if (policyVersion <= 0) {
      throw new IllegalArgumentException("policyVersion must be positive");
    }
    this.policyVersion = policyVersion;
    this.terminationKind = Objects.requireNonNull(terminationKind, "terminationKind");
    this.valueKind = Objects.requireNonNull(valueKind, "valueKind");
    if (terminationKind != TerminationKindV1.STOCK_DELIST
        || valueKind != TerminationValueKindV1.OFFICIAL_CLOSE) {
      throw new IllegalArgumentException("MVP termination pricing supports stock official closes");
    }
    if (targetWindowDays <= 0
        || minimumCertifiedDays <= 0
        || minimumCertifiedDays > targetWindowDays
        || maxLatestSnapshotAgeDays < 0
        || maxDeferredCollectionDays < 0) {
      throw new IllegalArgumentException("termination pricing counts are outside their ranges");
    }
    this.targetWindowDays = targetWindowDays;
    this.minimumCertifiedDays = minimumCertifiedDays;
    this.maxLatestSnapshotAgeDays = maxLatestSnapshotAgeDays;
    this.maxDeferredCollectionDays = maxDeferredCollectionDays;
    this.medianRule = Objects.requireNonNull(medianRule, "medianRule");
    this.priceQuantum = Objects.requireNonNull(priceQuantum, "priceQuantum");
    this.fallback = Objects.requireNonNull(fallback, "fallback");
    this.algorithmVersion =
        SettlementText.requireIdentifier(algorithmVersion, "algorithmVersion", 64);
    this.policyHash = SettlementHashV1.recomputeTerminationPricePolicyHash(this);
  }

  /**
   * 创建默认的十天股票策略。
   *
   * @param policyId 稳定的策略标识
   * @param policyVersion 正的策略版本
   * @param priceQuantum 正的量化单位
   * @return 使用十个认证官方收盘价的默认股票策略
   */
  public static TerminationReferencePricePolicyV1 stockDefaultV1(
      String policyId, int policyVersion, Price priceQuantum) {
    return new TerminationReferencePricePolicyV1(
        policyId,
        policyVersion,
        TerminationKindV1.STOCK_DELIST,
        TerminationValueKindV1.OFFICIAL_CLOSE,
        10,
        10,
        3,
        10,
        TerminationMedianRuleV1.AVERAGE_CENTER,
        priceQuantum,
        TerminationPriceFallbackV1.DEFER,
        "official-close-median-v1");
  }

  /**
   * 返回策略模式版本。
   *
   * @return 正的模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 正的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定的策略标识。
   *
   * @return 可见 ASCII 策略 id
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回正的策略版本。
   *
   * @return 策略版本
   */
  public int policyVersion() {
    return policyVersion;
  }

  /**
   * 返回受支持的终止类型。
   *
   * @return 股票退市类型
   */
  public TerminationKindV1 terminationKind() {
    return terminationKind;
  }

  /**
   * 返回受支持的参考值类型。
   *
   * @return 官方收盘价值类型
   */
  public TerminationValueKindV1 valueKind() {
    return valueKind;
  }

  /**
   * 返回目标认证样本数。
   *
   * @return 正的目标数
   */
  public int targetWindowDays() {
    return targetWindowDays;
  }

  /**
   * 返回最小认证样本数。
   *
   * @return 正的最小数
   */
  public int minimumCertifiedDays() {
    return minimumCertifiedDays;
  }

  /**
   * 返回最新样本新鲜度上限。
   *
   * @return 非负的游戏日上限
   */
  public int maxLatestSnapshotAgeDays() {
    return maxLatestSnapshotAgeDays;
  }

  /**
   * 返回截止后收集上限。
   *
   * @return 非负的游戏日上限
   */
  public int maxDeferredCollectionDays() {
    return maxDeferredCollectionDays;
  }

  /**
   * 返回确定性的中位数规则。
   *
   * @return 中位数规则
   */
  public TerminationMedianRuleV1 medianRule() {
    return medianRule;
  }

  /**
   * 返回正的价格量子。
   *
   * @return 量化单位
   */
  public Price priceQuantum() {
    return priceQuantum;
  }

  /**
   * 返回延迟样本行为。
   *
   * @return 回退行为
   */
  public TerminationPriceFallbackV1 fallback() {
    return fallback;
  }

  /**
   * 返回稳定的算法版本。
   *
   * @return 算法版本标识符
   */
  public String algorithmVersion() {
    return algorithmVersion;
  }

  /**
   * 返回规范策略哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String policyHash() {
    return policyHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationReferencePricePolicyV1
            && policyHash.equals(((TerminationReferencePricePolicyV1) other).policyHash));
  }

  @Override
  public int hashCode() {
    return policyHash.hashCode();
  }
}
