// 股权估值策略：冻结方法、折现率、质量门槛、权重规则和策略哈希。
// 所有输入字段必须满足跨字段约束；策略变更新哈希，旧候选不得静默沿用。
package org.sectorbourse.contracts.valuation;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 带版本、可组合的基本面股权估值策略。
 *
 * <p>默认策略结合经营现金流资本化、营收资本化以及 折现净资产下限。每种方法均可省略，可用权重会被重新归一化， 而不会给缺失证据赋零值。
 */
public final class EquityValuationPolicyV1 {
  /** 当前估值模式版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 当前规范编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  private final String policyVersion;
  private final Optional<EarningsPolicy> earnings;
  private final Optional<RevenuePolicy> revenue;
  private final Optional<BookValuePolicy> bookValue;
  private final RelativePolicy relative;
  private final LifecycleGate lifecycle;
  private final ConfidencePolicy confidence;
  private final int totalConfiguredWeightPpm;
  private final String policyHash;

  /**
   * 创建一个显式的可组合估值策略。
   *
   * @param policyVersion 稳定策略版本
   * @param earnings 可选的经营现金流资本化组件
   * @param revenue 可选的营收资本化组件
   * @param bookValue 可选的净资产组件
   * @param relative 受控的行业与宽基指数相对调整
   * @param lifecycle 报价资格生命周期门控
   * @param confidence 置信度评分与质量阈值
   * @throws IllegalArgumentException 如果没有组件存在或权重超过一
   */
  public EquityValuationPolicyV1(
      String policyVersion,
      Optional<EarningsPolicy> earnings,
      Optional<RevenuePolicy> revenue,
      Optional<BookValuePolicy> bookValue,
      RelativePolicy relative,
      LifecycleGate lifecycle,
      ConfidencePolicy confidence) {
    this.policyVersion = ValuationContractText.requireText(policyVersion, "policyVersion", 96);
    this.earnings = Objects.requireNonNull(earnings, "earnings");
    this.revenue = Objects.requireNonNull(revenue, "revenue");
    this.bookValue = Objects.requireNonNull(bookValue, "bookValue");
    this.relative = Objects.requireNonNull(relative, "relative");
    this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    this.confidence = Objects.requireNonNull(confidence, "confidence");
    int totalWeight = 0;
    if (earnings.isPresent()) {
      totalWeight += earnings.get().weight().ppm();
    }
    if (revenue.isPresent()) {
      totalWeight += revenue.get().weight().ppm();
    }
    if (bookValue.isPresent()) {
      totalWeight += bookValue.get().weight().ppm();
    }
    if (totalWeight <= 0 || totalWeight > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException("valuation component weights must sum within one");
    }
    this.totalConfiguredWeightPpm = totalWeight;
    this.policyHash = ValuationCanonicalHash.policy(this);
  }

  /**
   * 返回项目默认策略，针对流动性风险资本市场调优，同时保留 保守的覆盖范围和生命周期门控以保障游戏安全。
   *
   * @return 不可变默认策略
   */
  public static EquityValuationPolicyV1 defaultPolicy() {
    EarningsPolicy earnings =
        new EarningsPolicy(
            RatePpm.ofPpm(18_000_000L),
            RatePpm.ofPpm(8_000_000L),
            RatePpm.ofPpm(40_000_000L),
            RatePpm.ofUnitInterval(200_000L),
            RatePpm.ofUnitInterval(600_000L),
            12);
    RevenuePolicy revenue =
        new RevenuePolicy(
            RatePpm.ofPpm(1_500_000L),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(250_000L));
    BookValuePolicy bookValue =
        new BookValuePolicy(
            RatePpm.ofPpm(800_000L),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(150_000L));
    return new EquityValuationPolicyV1(
        "equity-fundamental-v1",
        Optional.of(earnings),
        Optional.of(revenue),
        Optional.of(bookValue),
        new RelativePolicy(
            RatePpm.ofUnitInterval(200_000L), RatePpm.ofUnitInterval(100_000L), 5, 10),
        LifecycleGate.strict(),
        ConfidencePolicy.standard());
  }

  /**
   * 返回稳定策略版本。
   *
   * @return 非空策略版本
   */
  public String policyVersion() {
    return policyVersion;
  }

  /**
   * 返回可选的经营现金流组件策略。
   *
   * @return 可选的盈利策略
   */
  public Optional<EarningsPolicy> earnings() {
    return earnings;
  }

  /**
   * 返回可选的营收组件策略。
   *
   * @return 可选的营收策略
   */
  public Optional<RevenuePolicy> revenue() {
    return revenue;
  }

  /**
   * 返回可选的净资产组件策略。
   *
   * @return 可选的账面价值策略
   */
  public Optional<BookValuePolicy> bookValue() {
    return bookValue;
  }

  /**
   * 返回相对估值策略。
   *
   * @return 相对策略
   */
  public RelativePolicy relative() {
    return relative;
  }

  /**
   * 返回生命周期报价门控。
   *
   * @return 生命周期门控
   */
  public LifecycleGate lifecycle() {
    return lifecycle;
  }

  /**
   * 返回置信度评分策略。
   *
   * @return 置信度策略
   */
  public ConfidencePolicy confidence() {
    return confidence;
  }

  /**
   * 返回已配置组件权重之和。
   *
   * @return 以百万分之几表示的已配置权重
   */
  public int totalConfiguredWeightPpm() {
    return totalConfiguredWeightPpm;
  }

  /**
   * 返回派生的完整策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EquityValuationPolicyV1)) {
      return false;
    }
    EquityValuationPolicyV1 that = (EquityValuationPolicyV1) other;
    return policyVersion.equals(that.policyVersion)
        && earnings.equals(that.earnings)
        && revenue.equals(that.revenue)
        && bookValue.equals(that.bookValue)
        && relative.equals(that.relative)
        && lifecycle.equals(that.lifecycle)
        && confidence.equals(that.confidence);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        policyVersion, earnings, revenue, bookValue, relative, lifecycle, confidence);
  }

  /** 经营现金流资本化组件策略。 */
  public static final class EarningsPolicy {
    private final RatePpm baseMultiple;
    private final RatePpm minimumMultiple;
    private final RatePpm maximumMultiple;
    private final RatePpm rangeHalfWidth;
    private final RatePpm weight;
    private final int annualizationMonths;

    /**
     * 创建一个盈利资本化策略。
     *
     * @param baseMultiple 默认年度现金流倍数
     * @param minimumMultiple 相对调整后倍数的最小值
     * @param maximumMultiple 相对调整后倍数的最大值
     * @param rangeHalfWidth 围绕调整后倍数的对称区间宽度
     * @param weight 可用方法归一化之前的方法权重
     * @param annualizationMonths 一个年化窗口中的月度期数
     * @throws IllegalArgumentException 如果倍数、权重或年化期数无效
     */
    public EarningsPolicy(
        RatePpm baseMultiple,
        RatePpm minimumMultiple,
        RatePpm maximumMultiple,
        RatePpm rangeHalfWidth,
        RatePpm weight,
        int annualizationMonths) {
      this.baseMultiple = Objects.requireNonNull(baseMultiple, "baseMultiple");
      this.minimumMultiple = Objects.requireNonNull(minimumMultiple, "minimumMultiple");
      this.maximumMultiple = Objects.requireNonNull(maximumMultiple, "maximumMultiple");
      this.rangeHalfWidth = Objects.requireNonNull(rangeHalfWidth, "rangeHalfWidth");
      this.weight = Objects.requireNonNull(weight, "weight");
      requireUnitInterval(rangeHalfWidth, "rangeHalfWidth");
      requireUnitInterval(weight, "weight");
      if (baseMultiple.ppm() <= 0L
          || minimumMultiple.ppm() <= 0L
          || maximumMultiple.ppm() < minimumMultiple.ppm()
          || baseMultiple.ppm() < minimumMultiple.ppm()
          || baseMultiple.ppm() > maximumMultiple.ppm()) {
        throw new IllegalArgumentException("earnings multiple range is invalid");
      }
      if (weight.ppm() <= 0L) {
        throw new IllegalArgumentException("earnings weight must be positive");
      }
      if (annualizationMonths < 1 || annualizationMonths > 120) {
        throw new IllegalArgumentException("annualizationMonths must be in [1, 120]");
      }
      this.annualizationMonths = annualizationMonths;
    }

    /**
     * 返回默认的价现比倍数。
     *
     * @return 正的基础倍数
     */
    public RatePpm baseMultiple() {
      return baseMultiple;
    }

    /**
     * 返回允许的相对调整后倍数最小值。
     *
     * @return 正的最小倍数
     */
    public RatePpm minimumMultiple() {
      return minimumMultiple;
    }

    /**
     * 返回允许的相对调整后倍数最大值。
     *
     * @return 正的最大倍数
     */
    public RatePpm maximumMultiple() {
      return maximumMultiple;
    }

    /**
     * 返回对称的公允价值区间宽度。
     *
     * @return 单位区间宽度
     */
    public RatePpm rangeHalfWidth() {
      return rangeHalfWidth;
    }

    /**
     * 返回已配置的方法权重。
     *
     * @return 正权重
     */
    public RatePpm weight() {
      return weight;
    }

    /**
     * 返回用于年化的月度期数。
     *
     * @return 正的年化月数
     */
    public int annualizationMonths() {
      return annualizationMonths;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof EarningsPolicy)) {
        return false;
      }
      EarningsPolicy that = (EarningsPolicy) other;
      return annualizationMonths == that.annualizationMonths
          && baseMultiple.equals(that.baseMultiple)
          && minimumMultiple.equals(that.minimumMultiple)
          && maximumMultiple.equals(that.maximumMultiple)
          && rangeHalfWidth.equals(that.rangeHalfWidth)
          && weight.equals(that.weight);
    }

    @Override
    public int hashCode() {
      return Objects.hash(
          baseMultiple,
          minimumMultiple,
          maximumMultiple,
          rangeHalfWidth,
          weight,
          annualizationMonths);
    }
  }

  /** 营收资本化组件策略。 */
  public static final class RevenuePolicy {
    private final RatePpm baseMultiple;
    private final RatePpm rangeHalfWidth;
    private final RatePpm weight;

    /**
     * 创建一个营收资本化策略。
     *
     * @param baseMultiple 默认年度营收倍数
     * @param rangeHalfWidth 围绕倍数的对称区间宽度
     * @param weight 可用方法归一化之前的方法权重
     * @throws IllegalArgumentException 如果倍数或权重不为正
     */
    public RevenuePolicy(RatePpm baseMultiple, RatePpm rangeHalfWidth, RatePpm weight) {
      this.baseMultiple = Objects.requireNonNull(baseMultiple, "baseMultiple");
      this.rangeHalfWidth = Objects.requireNonNull(rangeHalfWidth, "rangeHalfWidth");
      this.weight = Objects.requireNonNull(weight, "weight");
      requireUnitInterval(rangeHalfWidth, "rangeHalfWidth");
      requireUnitInterval(weight, "weight");
      if (baseMultiple.ppm() <= 0L) {
        throw new IllegalArgumentException("revenue multiple must be positive");
      }
      if (weight.ppm() <= 0L) {
        throw new IllegalArgumentException("revenue weight must be positive");
      }
    }

    /**
     * 返回年度营收倍数。
     *
     * @return 正的基础倍数
     */
    public RatePpm baseMultiple() {
      return baseMultiple;
    }

    /**
     * 返回对称的公允价值区间宽度。
     *
     * @return 单位区间宽度
     */
    public RatePpm rangeHalfWidth() {
      return rangeHalfWidth;
    }

    /**
     * 返回已配置的方法权重。
     *
     * @return 正权重
     */
    public RatePpm weight() {
      return weight;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof RevenuePolicy)) {
        return false;
      }
      RevenuePolicy that = (RevenuePolicy) other;
      return baseMultiple.equals(that.baseMultiple)
          && rangeHalfWidth.equals(that.rangeHalfWidth)
          && weight.equals(that.weight);
    }

    @Override
    public int hashCode() {
      return Objects.hash(baseMultiple, rangeHalfWidth, weight);
    }
  }

  /** 净资产支撑组件策略。 */
  public static final class BookValuePolicy {
    private final RatePpm baseMultiple;
    private final RatePpm rangeHalfWidth;
    private final RatePpm weight;

    /**
     * 创建一个净资产策略。
     *
     * @param baseMultiple 净资产折价或溢价倍数
     * @param rangeHalfWidth 围绕倍数的对称区间宽度
     * @param weight 可用方法归一化之前的方法权重
     * @throws IllegalArgumentException 如果倍数或权重不为正
     */
    public BookValuePolicy(RatePpm baseMultiple, RatePpm rangeHalfWidth, RatePpm weight) {
      this.baseMultiple = Objects.requireNonNull(baseMultiple, "baseMultiple");
      this.rangeHalfWidth = Objects.requireNonNull(rangeHalfWidth, "rangeHalfWidth");
      this.weight = Objects.requireNonNull(weight, "weight");
      requireUnitInterval(rangeHalfWidth, "rangeHalfWidth");
      requireUnitInterval(weight, "weight");
      if (baseMultiple.ppm() <= 0L) {
        throw new IllegalArgumentException("book-value multiple must be positive");
      }
      if (weight.ppm() <= 0L) {
        throw new IllegalArgumentException("book-value weight must be positive");
      }
    }

    /**
     * 返回净资产倍数。
     *
     * @return 正的基础倍数
     */
    public RatePpm baseMultiple() {
      return baseMultiple;
    }

    /**
     * 返回对称的公允价值区间宽度。
     *
     * @return 单位区间宽度
     */
    public RatePpm rangeHalfWidth() {
      return rangeHalfWidth;
    }

    /**
     * 返回已配置的方法权重。
     *
     * @return 正权重
     */
    public RatePpm weight() {
      return weight;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof BookValuePolicy)) {
        return false;
      }
      BookValuePolicy that = (BookValuePolicy) other;
      return baseMultiple.equals(that.baseMultiple)
          && rangeHalfWidth.equals(that.rangeHalfWidth)
          && weight.equals(that.weight);
    }

    @Override
    public int hashCode() {
      return Objects.hash(baseMultiple, rangeHalfWidth, weight);
    }
  }

  /** 受控的行业与宽基指数相对市盈率调整。 */
  public static final class RelativePolicy {
    private final RatePpm sectorWeight;
    private final RatePpm indexWeight;
    private final int minimumSectorSamples;
    private final int minimumIndexSamples;

    /**
     * 创建一个相对估值策略。
     *
     * @param sectorWeight 分配给有效行业市盈率样本的权重
     * @param indexWeight 分配给有效宽基指数市盈率样本的权重
     * @param minimumSectorSamples 最小行业支持样本数
     * @param minimumIndexSamples 最小宽基指数支持样本数
     * @throws IllegalArgumentException 如果权重超过一或样本阈值不为正
     */
    public RelativePolicy(
        RatePpm sectorWeight,
        RatePpm indexWeight,
        int minimumSectorSamples,
        int minimumIndexSamples) {
      this.sectorWeight = Objects.requireNonNull(sectorWeight, "sectorWeight");
      this.indexWeight = Objects.requireNonNull(indexWeight, "indexWeight");
      requireUnitInterval(sectorWeight, "sectorWeight");
      requireUnitInterval(indexWeight, "indexWeight");
      if (sectorWeight.ppm() + indexWeight.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
        throw new IllegalArgumentException("relative weights must sum to at most one");
      }
      if (minimumSectorSamples < 1 || minimumIndexSamples < 1) {
        throw new IllegalArgumentException("relative sample thresholds must be positive");
      }
      this.minimumSectorSamples = minimumSectorSamples;
      this.minimumIndexSamples = minimumIndexSamples;
    }

    /**
     * 返回行业混合权重。
     *
     * @return 单位区间内的行业权重
     */
    public RatePpm sectorWeight() {
      return sectorWeight;
    }

    /**
     * 返回宽基指数混合权重。
     *
     * @return 单位区间内的指数权重
     */
    public RatePpm indexWeight() {
      return indexWeight;
    }

    /**
     * 返回最小行业支持样本数。
     *
     * @return 正的最小样本数
     */
    public int minimumSectorSamples() {
      return minimumSectorSamples;
    }

    /**
     * 返回最小宽基指数支持样本数。
     *
     * @return 正的最小样本数
     */
    public int minimumIndexSamples() {
      return minimumIndexSamples;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof RelativePolicy)) {
        return false;
      }
      RelativePolicy that = (RelativePolicy) other;
      return minimumSectorSamples == that.minimumSectorSamples
          && minimumIndexSamples == that.minimumIndexSamples
          && sectorWeight.equals(that.sectorWeight)
          && indexWeight.equals(that.indexWeight);
    }

    @Override
    public int hashCode() {
      return Objects.hash(sectorWeight, indexWeight, minimumSectorSamples, minimumIndexSamples);
    }
  }

  /** 生成报价候选之前所需的生命周期与新鲜度条件。 */
  public static final class LifecycleGate {
    private final boolean requireListed;
    private final boolean requireActiveInstrument;
    private final boolean requirePresentMarket;
    private final boolean requireValidObservation;
    private final boolean requireMatureHistory;
    private final boolean rejectOwnershipReview;
    private final boolean requireNoBlockers;

    /**
     * 创建一个显式的生命周期报价门控。
     *
     * @param requireListed 公司是否必须已上市
     * @param requireActiveInstrument 生命周期工具是否必须处于活跃状态
     * @param requirePresentMarket 所有覆盖市场是否必须存在
     * @param requireValidObservation 最新观测质量是否必须有效
     * @param requireMatureHistory 历史成熟度是否必须成熟
     * @param rejectOwnershipReview 未决股权审查是否阻止报价
     * @param requireNoBlockers 生命周期阻塞项是否阻止报价
     */
    public LifecycleGate(
        boolean requireListed,
        boolean requireActiveInstrument,
        boolean requirePresentMarket,
        boolean requireValidObservation,
        boolean requireMatureHistory,
        boolean rejectOwnershipReview,
        boolean requireNoBlockers) {
      this.requireListed = requireListed;
      this.requireActiveInstrument = requireActiveInstrument;
      this.requirePresentMarket = requirePresentMarket;
      this.requireValidObservation = requireValidObservation;
      this.requireMatureHistory = requireMatureHistory;
      this.rejectOwnershipReview = rejectOwnershipReview;
      this.requireNoBlockers = requireNoBlockers;
    }

    /**
     * 返回保守的生产门控。
     *
     * @return 严格且全部启用的生命周期门控
     */
    public static LifecycleGate strict() {
      return new LifecycleGate(true, true, true, true, true, true, true);
    }

    /**
     * 返回是否要求上市。
     *
     * @return 上市要求
     */
    public boolean requireListed() {
      return requireListed;
    }

    /**
     * 返回是否要求活跃的生命周期工具。
     *
     * @return 活跃工具要求
     */
    public boolean requireActiveInstrument() {
      return requireActiveInstrument;
    }

    /**
     * 返回是否要求所有覆盖市场存在。
     *
     * @return 市场存在要求
     */
    public boolean requirePresentMarket() {
      return requirePresentMarket;
    }

    /**
     * 返回是否要求有效观测质量。
     *
     * @return 观测质量要求
     */
    public boolean requireValidObservation() {
      return requireValidObservation;
    }

    /**
     * 返回是否要求成熟历史。
     *
     * @return 历史成熟度要求
     */
    public boolean requireMatureHistory() {
      return requireMatureHistory;
    }

    /**
     * 返回未决股权审查是否阻止报价。
     *
     * @return 股权审查拒绝标志
     */
    public boolean rejectOwnershipReview() {
      return rejectOwnershipReview;
    }

    /**
     * 返回活跃的生命周期阻塞项是否阻止报价。
     *
     * @return 阻塞项拒绝标志
     */
    public boolean requireNoBlockers() {
      return requireNoBlockers;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof LifecycleGate)) {
        return false;
      }
      LifecycleGate that = (LifecycleGate) other;
      return requireListed == that.requireListed
          && requireActiveInstrument == that.requireActiveInstrument
          && requirePresentMarket == that.requirePresentMarket
          && requireValidObservation == that.requireValidObservation
          && requireMatureHistory == that.requireMatureHistory
          && rejectOwnershipReview == that.rejectOwnershipReview
          && requireNoBlockers == that.requireNoBlockers;
    }

    @Override
    public int hashCode() {
      return Objects.hash(
          requireListed,
          requireActiveInstrument,
          requirePresentMarket,
          requireValidObservation,
          requireMatureHistory,
          rejectOwnershipReview,
          requireNoBlockers);
    }
  }

  /** 置信度评分与结果质量阈值。 */
  public static final class ConfidencePolicy {
    private final RatePpm baseConfidence;
    private final RatePpm degradedDataPenalty;
    private final RatePpm lifecyclePenalty;
    private final RatePpm disruptionPenalty;
    private final RatePpm minimumQuoteConfidence;
    private final RatePpm highQualityThreshold;
    private final RatePpm mediumQualityThreshold;

    /**
     * 创建一个置信度与质量策略。
     *
     * @param baseConfidence 应用不可用方法与证据惩罚之前的置信度
     * @param degradedDataPenalty 部分或降级财务证据的惩罚
     * @param lifecyclePenalty 正常报价生命周期门控失败时的惩罚
     * @param disruptionPenalty 颠覆证据为正时的惩罚
     * @param minimumQuoteConfidence 报价候选就绪所需的最小置信度
     * @param highQualityThreshold 高质量所需的最小置信度
     * @param mediumQualityThreshold 中等质量所需的最小置信度
     * @throws IllegalArgumentException 如果置信度阈值未按顺序排列
     */
    public ConfidencePolicy(
        RatePpm baseConfidence,
        RatePpm degradedDataPenalty,
        RatePpm lifecyclePenalty,
        RatePpm disruptionPenalty,
        RatePpm minimumQuoteConfidence,
        RatePpm highQualityThreshold,
        RatePpm mediumQualityThreshold) {
      this.baseConfidence = Objects.requireNonNull(baseConfidence, "baseConfidence");
      this.degradedDataPenalty = Objects.requireNonNull(degradedDataPenalty, "degradedDataPenalty");
      this.lifecyclePenalty = Objects.requireNonNull(lifecyclePenalty, "lifecyclePenalty");
      this.disruptionPenalty = Objects.requireNonNull(disruptionPenalty, "disruptionPenalty");
      this.minimumQuoteConfidence =
          Objects.requireNonNull(minimumQuoteConfidence, "minimumQuoteConfidence");
      this.highQualityThreshold =
          Objects.requireNonNull(highQualityThreshold, "highQualityThreshold");
      this.mediumQualityThreshold =
          Objects.requireNonNull(mediumQualityThreshold, "mediumQualityThreshold");
      requireUnitInterval(baseConfidence, "baseConfidence");
      requireUnitInterval(degradedDataPenalty, "degradedDataPenalty");
      requireUnitInterval(lifecyclePenalty, "lifecyclePenalty");
      requireUnitInterval(disruptionPenalty, "disruptionPenalty");
      requireUnitInterval(minimumQuoteConfidence, "minimumQuoteConfidence");
      requireUnitInterval(highQualityThreshold, "highQualityThreshold");
      requireUnitInterval(mediumQualityThreshold, "mediumQualityThreshold");
      if (mediumQualityThreshold.ppm() > highQualityThreshold.ppm()) {
        throw new IllegalArgumentException("medium quality threshold exceeds high threshold");
      }
      if (minimumQuoteConfidence.ppm() > highQualityThreshold.ppm()) {
        throw new IllegalArgumentException("quote threshold must not exceed high threshold");
      }
    }

    /**
     * 返回标准风险资本置信度策略。
     *
     * @return 不可变标准策略
     */
    public static ConfidencePolicy standard() {
      return new ConfidencePolicy(
          RatePpm.ofUnitInterval(900_000L),
          RatePpm.ofUnitInterval(100_000L),
          RatePpm.ofUnitInterval(150_000L),
          RatePpm.ofUnitInterval(50_000L),
          RatePpm.ofUnitInterval(250_000L),
          RatePpm.ofUnitInterval(700_000L),
          RatePpm.ofUnitInterval(400_000L));
    }

    /**
     * 返回应用不可用方法与证据惩罚之前的置信度。
     *
     * @return 基础置信度
     */
    public RatePpm baseConfidence() {
      return baseConfidence;
    }

    /**
     * 返回降级数据惩罚。
     *
     * @return 置信度惩罚
     */
    public RatePpm degradedDataPenalty() {
      return degradedDataPenalty;
    }

    /**
     * 返回生命周期门控惩罚。
     *
     * @return 置信度惩罚
     */
    public RatePpm lifecyclePenalty() {
      return lifecyclePenalty;
    }

    /**
     * 返回颠覆惩罚。
     *
     * @return 置信度惩罚
     */
    public RatePpm disruptionPenalty() {
      return disruptionPenalty;
    }

    /**
     * 返回最小报价候选置信度。
     *
     * @return 报价置信度阈值
     */
    public RatePpm minimumQuoteConfidence() {
      return minimumQuoteConfidence;
    }

    /**
     * 返回高质量置信度阈值。
     *
     * @return 高质量阈值
     */
    public RatePpm highQualityThreshold() {
      return highQualityThreshold;
    }

    /**
     * 返回中等质量置信度阈值。
     *
     * @return 中等质量阈值
     */
    public RatePpm mediumQualityThreshold() {
      return mediumQualityThreshold;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof ConfidencePolicy)) {
        return false;
      }
      ConfidencePolicy that = (ConfidencePolicy) other;
      return baseConfidence.equals(that.baseConfidence)
          && degradedDataPenalty.equals(that.degradedDataPenalty)
          && lifecyclePenalty.equals(that.lifecyclePenalty)
          && disruptionPenalty.equals(that.disruptionPenalty)
          && minimumQuoteConfidence.equals(that.minimumQuoteConfidence)
          && highQualityThreshold.equals(that.highQualityThreshold)
          && mediumQualityThreshold.equals(that.mediumQualityThreshold);
    }

    @Override
    public int hashCode() {
      return Objects.hash(
          baseConfidence,
          degradedDataPenalty,
          lifecyclePenalty,
          disruptionPenalty,
          minimumQuoteConfidence,
          highQualityThreshold,
          mediumQualityThreshold);
    }
  }

  private static void requireUnitInterval(RatePpm value, String field) {
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(field + " must be a unit-interval rate");
    }
  }
}
