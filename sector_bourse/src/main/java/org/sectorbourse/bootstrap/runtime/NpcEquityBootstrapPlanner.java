/*
 * 职责：把已分类真实经济公司确定性规划为 NPC 股票 bootstrap 选择。
 * 边界：基本面和 fallback 价格必须显式区分证据来源；无合资格公司或非法价格时拒绝生成。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyPortV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;

/** 将真实经济公司确定性规划为可交易 NPC 股票的全新 bootstrap 规划器。 */
public final class NpcEquityBootstrapPlanner {
  /** 股票 bootstrap 使用的确定性初始股数；后续增发/回购迁移必须显式提升版本。 */
  public static final long BOOTSTRAP_SHARES_OUTSTANDING_UNITS = 10_000_000L;

  private static final CompanyLifecyclePolicyV1 BOOTSTRAP_LIFECYCLE_POLICY =
      new CompanyLifecyclePolicyV1(
          1,
          1,
          "equity-bootstrap-v1",
          1,
          0L,
          0L,
          RatePpm.ofUnitInterval(1_000_000L),
          false,
          2,
          RatePpm.ofUnitInterval(1_000_000L),
          0L,
          0L,
          2,
          1,
          2,
          1,
          2,
          365,
          RatePpm.ofUnitInterval(500_000L),
          RatePpm.ofUnitInterval(200_000L),
          2);

  private final EquityValuationPortV1 equityValuationPort;
  private final ProjectionPortV1 projectionPort;
  private final long lotSizeUnits;
  private final NpcEquityBootstrapValuationPortV1 valuationPort;
  private final CompanyCatalogV1 companyCatalog;
  private final MarketLiquidityPolicyPortV1 liquidityPolicyPort;
  private final EconomyCompanyObservationFactoryPortV1 observationFactoryPort;

  /** 使用显式估值端口和 Rust bootstrap 估值端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort, NpcEquityBootstrapValuationPortV1 valuationPort) {
    this(
        equityValuationPort,
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值端口、Rust bootstrap 估值端口和流动性端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort) {
    this(
        equityValuationPort,
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        liquidityPolicyPort,
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值、流动性、生命周期观察和 Rust bootstrap 估值端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this(
        equityValuationPort,
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        liquidityPolicyPort,
        observationFactoryPort);
  }

  /** 使用显式估值、投影、目录和 Rust bootstrap 估值端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog) {
    this(
        equityValuationPort,
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值、投影、目录、流动性和 Rust bootstrap 估值端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort) {
    this(
        equityValuationPort,
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        liquidityPolicyPort,
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值、投影、目录、流动性与生命周期观察端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this(
        equityValuationPort,
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        liquidityPolicyPort,
        observationFactoryPort);
  }

  /** 使用全部显式依赖创建 NPC 股票 bootstrap 规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationPortV1 equityValuationPort,
      ProjectionPortV1 projectionPort,
      long lotSizeUnits,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this.equityValuationPort = Objects.requireNonNull(equityValuationPort, "equityValuationPort");
    this.projectionPort = Objects.requireNonNull(projectionPort, "projectionPort");
    if (lotSizeUnits <= 0L) {
      throw new IllegalArgumentException("lotSizeUnits must be positive");
    }
    this.lotSizeUnits = lotSizeUnits;
    this.valuationPort = Objects.requireNonNull(valuationPort, "valuationPort");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
    this.liquidityPolicyPort = Objects.requireNonNull(liquidityPolicyPort, "liquidityPolicyPort");
    this.observationFactoryPort =
        Objects.requireNonNull(observationFactoryPort, "observationFactoryPort");
  }

  /** 基本面股权估值与 bootstrap 证据摘要的窄 Rust 端口。 */
  public interface EquityValuationPortV1 {
    /**
     * 评估单个公司的完整股权估值输入。
     *
     * @param request 原始估值输入
     * @return 只读估值摘要与 Rust 产出的规范哈希
     */
    EquityValuationEvaluationV1 evaluate(EquityValuationRequestV1 request);

    /**
     * 计算 bootstrap 计划使用的 V1 估值证据哈希。
     *
     * @param request 候选、参考价、bootstrap 估值与停产证据
     * @return 小写 SHA-256 估值证据哈希
     */
    String valuationEvidenceHash(EquityValuationEvidenceRequestV1 request);
  }

  /** 单家公司股权估值的不可变输入。 */
  public static final class EquityValuationRequestV1 {
    private final EconomyCompanyProjectionV1 projection;
    private final List<CompanyMarketObservationV1> observations;
    private final CompanyLifecyclePolicyV1 lifecyclePolicy;
    private final long listingGameDay;
    private final long sharesOutstandingUnits;
    private final OptionalLong totalAssetsMinorUnits;
    private final OptionalLong totalLiabilitiesMinorUnits;
    private final Optional<RelativeEvidenceV1> relativeContext;

    /** 创建经结构校验的估值请求。 */
    public EquityValuationRequestV1(
        EconomyCompanyProjectionV1 projection,
        List<CompanyMarketObservationV1> observations,
        CompanyLifecyclePolicyV1 lifecyclePolicy,
        long listingGameDay,
        long sharesOutstandingUnits,
        OptionalLong totalAssetsMinorUnits,
        OptionalLong totalLiabilitiesMinorUnits,
        RelativeEvidenceV1 relativeContext) {
      this.projection = Objects.requireNonNull(projection, "projection");
      Objects.requireNonNull(observations, "observations");
      List<CompanyMarketObservationV1> copied =
          new ArrayList<CompanyMarketObservationV1>(observations.size());
      for (CompanyMarketObservationV1 observation : observations) {
        copied.add(Objects.requireNonNull(observation, "observation"));
      }
      this.observations = Collections.unmodifiableList(copied);
      this.lifecyclePolicy = Objects.requireNonNull(lifecyclePolicy, "lifecyclePolicy");
      if (listingGameDay < 0L) {
        throw new IllegalArgumentException("listingGameDay must be non-negative");
      }
      if (sharesOutstandingUnits <= 0L) {
        throw new IllegalArgumentException("sharesOutstandingUnits must be positive");
      }
      this.listingGameDay = listingGameDay;
      this.sharesOutstandingUnits = sharesOutstandingUnits;
      this.totalAssetsMinorUnits =
          Objects.requireNonNull(totalAssetsMinorUnits, "totalAssetsMinorUnits");
      this.totalLiabilitiesMinorUnits =
          Objects.requireNonNull(totalLiabilitiesMinorUnits, "totalLiabilitiesMinorUnits");
      this.relativeContext = Optional.ofNullable(relativeContext);
    }

    /** 返回公司投影。 */
    public EconomyCompanyProjectionV1 projection() {
      return projection;
    }

    /** 返回来自 Rust 观察工厂的不可变市场观察。 */
    public List<CompanyMarketObservationV1> observations() {
      return observations;
    }

    /** 返回 bootstrap 生命周期策略配置。 */
    public CompanyLifecyclePolicyV1 lifecyclePolicy() {
      return lifecyclePolicy;
    }

    /** 返回上市游戏日。 */
    public long listingGameDay() {
      return listingGameDay;
    }

    /** 返回流通股本。 */
    public long sharesOutstandingUnits() {
      return sharesOutstandingUnits;
    }

    /** 返回可选总资产。 */
    public OptionalLong totalAssetsMinorUnits() {
      return totalAssetsMinorUnits;
    }

    /** 返回可选总负债。 */
    public OptionalLong totalLiabilitiesMinorUnits() {
      return totalLiabilitiesMinorUnits;
    }

    /** 返回可选相对估值证据。 */
    public Optional<RelativeEvidenceV1> relativeContext() {
      return relativeContext;
    }
  }

  /** 相对估值原始证据，不计算规范哈希。 */
  public static final class RelativeEvidenceV1 {
    private final OptionalLong sectorTrailingPePpm;
    private final int sectorSampleCount;
    private final OptionalLong indexTrailingPePpm;
    private final int indexSampleCount;

    /** 创建相对估值原始输入。 */
    public RelativeEvidenceV1(
        OptionalLong sectorTrailingPePpm,
        int sectorSampleCount,
        OptionalLong indexTrailingPePpm,
        int indexSampleCount) {
      this.sectorTrailingPePpm = Objects.requireNonNull(sectorTrailingPePpm, "sectorTrailingPePpm");
      this.indexTrailingPePpm = Objects.requireNonNull(indexTrailingPePpm, "indexTrailingPePpm");
      this.sectorSampleCount = sectorSampleCount;
      this.indexSampleCount = indexSampleCount;
    }

    /** 返回可选行业滚动市盈率 ppm。 */
    public OptionalLong sectorTrailingPePpm() {
      return sectorTrailingPePpm;
    }

    /** 返回行业样本数。 */
    public int sectorSampleCount() {
      return sectorSampleCount;
    }

    /** 返回可选宽基指数滚动市盈率 ppm。 */
    public OptionalLong indexTrailingPePpm() {
      return indexTrailingPePpm;
    }

    /** 返回宽基指数样本数。 */
    public int indexSampleCount() {
      return indexSampleCount;
    }
  }

  /** 单家公司股权估值结果的不可变摘要。 */
  public static final class EquityValuationEvaluationV1 {
    private static final java.util.Set<String> STATUSES =
        Collections.unmodifiableSet(
            new java.util.HashSet<String>(
                java.util.Arrays.asList("QUOTE_CANDIDATE", "MARK_ONLY", "INSUFFICIENT_DATA")));
    private static final java.util.Set<String> QUALITIES =
        Collections.unmodifiableSet(
            new java.util.HashSet<String>(
                java.util.Arrays.asList("HIGH", "MEDIUM", "LOW", "INSUFFICIENT")));

    private final String inputHash;
    private final String projectionHash;
    private final String lifecycleStateHash;
    private final String policyHash;
    private final String status;
    private final String quality;
    private final String candidateHash;
    private final boolean markPriceAvailable;

    /** 创建经协议字段校验的估值摘要。 */
    public EquityValuationEvaluationV1(
        String inputHash,
        String projectionHash,
        String lifecycleStateHash,
        String policyHash,
        String status,
        String quality,
        String candidateHash,
        boolean markPriceAvailable) {
      this.inputHash = requireSha256(inputHash, "inputHash");
      this.projectionHash = requireSha256(projectionHash, "projectionHash");
      this.lifecycleStateHash = requireSha256(lifecycleStateHash, "lifecycleStateHash");
      this.policyHash = requireSha256(policyHash, "policyHash");
      this.status = requireMember(status, STATUSES, "status");
      this.quality = requireMember(quality, QUALITIES, "quality");
      this.candidateHash = requireSha256(candidateHash, "candidateHash");
      this.markPriceAvailable = markPriceAvailable;
    }

    /** 返回输入哈希。 */
    public String inputHash() {
      return inputHash;
    }

    /** 返回源投影哈希。 */
    public String projectionHash() {
      return projectionHash;
    }

    /** 返回派生生命周期状态哈希。 */
    public String lifecycleStateHash() {
      return lifecycleStateHash;
    }

    /** 返回估值策略哈希。 */
    public String policyHash() {
      return policyHash;
    }

    /** 返回候选状态名称。 */
    public String status() {
      return status;
    }

    /** 返回候选质量名称。 */
    public String quality() {
      return quality;
    }

    /** 返回候选规范哈希。 */
    public String candidateHash() {
      return candidateHash;
    }

    /** 返回候选是否包含可用标价。 */
    public boolean markPriceAvailable() {
      return markPriceAvailable;
    }
  }

  /** bootstrap 估值证据哈希的不可变输入。 */
  public static final class EquityValuationEvidenceRequestV1 {
    private final EquityValuationEvaluationV1 candidate;
    private final long referencePriceRaw;
    private final OptionalLong marketCapCredits;
    private final String bootstrapPolicyHash;
    private final boolean fundamentalPriceAvailable;
    private final boolean repricingApplied;
    private final Optional<String> repricingPolicyVersion;
    private final OptionalLong repricingDeductionCredits;
    private final boolean repricingFlooredAtMinimum;
    private final Optional<IndustryDisruptionProjectionV1> disruption;

    /** 创建经结构校验的证据哈希请求。 */
    public EquityValuationEvidenceRequestV1(
        EquityValuationEvaluationV1 candidate,
        long referencePriceRaw,
        OptionalLong marketCapCredits,
        String bootstrapPolicyHash,
        boolean fundamentalPriceAvailable,
        boolean repricingApplied,
        Optional<String> repricingPolicyVersion,
        OptionalLong repricingDeductionCredits,
        boolean repricingFlooredAtMinimum,
        IndustryDisruptionProjectionV1 disruption) {
      this.candidate = Objects.requireNonNull(candidate, "candidate");
      if (referencePriceRaw <= 0L) {
        throw new IllegalArgumentException("referencePriceRaw must be positive");
      }
      this.referencePriceRaw = referencePriceRaw;
      this.marketCapCredits = Objects.requireNonNull(marketCapCredits, "marketCapCredits");
      this.bootstrapPolicyHash = requireSha256(bootstrapPolicyHash, "bootstrapPolicyHash");
      this.fundamentalPriceAvailable = fundamentalPriceAvailable;
      this.repricingApplied = repricingApplied;
      this.repricingPolicyVersion =
          Objects.requireNonNull(repricingPolicyVersion, "repricingPolicyVersion");
      this.repricingDeductionCredits =
          Objects.requireNonNull(repricingDeductionCredits, "repricingDeductionCredits");
      this.repricingFlooredAtMinimum = repricingFlooredAtMinimum;
      this.disruption = Optional.ofNullable(disruption);
    }

    /** 返回估值候选摘要。 */
    public EquityValuationEvaluationV1 candidate() {
      return candidate;
    }

    /** 返回最终参考价 raw。 */
    public long referencePriceRaw() {
      return referencePriceRaw;
    }

    /** 返回可选 bootstrap 模型市值。 */
    public OptionalLong marketCapCredits() {
      return marketCapCredits;
    }

    /** 返回 bootstrap 估值政策哈希。 */
    public String bootstrapPolicyHash() {
      return bootstrapPolicyHash;
    }

    /** 返回参考价是否来自基本面估值。 */
    public boolean fundamentalPriceAvailable() {
      return fundamentalPriceAvailable;
    }

    /** 返回是否应用停产重定价。 */
    public boolean repricingApplied() {
      return repricingApplied;
    }

    /** 返回可选停产重定价政策版本。 */
    public Optional<String> repricingPolicyVersion() {
      return repricingPolicyVersion;
    }

    /** 返回可选停产重定价扣减。 */
    public OptionalLong repricingDeductionCredits() {
      return repricingDeductionCredits;
    }

    /** 返回停产重定价是否触底。 */
    public boolean repricingFlooredAtMinimum() {
      return repricingFlooredAtMinimum;
    }

    /** 返回可选停产证据投影。 */
    public Optional<IndustryDisruptionProjectionV1> disruption() {
      return disruption;
    }
  }

  /**
   * 返回 NPC 股票 bootstrap 使用的不可变生命周期策略。
   *
   * @return bootstrap 生命周期策略
   */
  public static CompanyLifecyclePolicyV1 bootstrapLifecyclePolicy() {
    return BOOTSTRAP_LIFECYCLE_POLICY;
  }

  /**
   * 按确定性工具顺序规划全部合资格 NPC 股票。
   *
   * <p>即使公司为本次预览 bootstrap 上市，生命周期状态仍诚实保持 cold-start。因此基本面价格在 maturity gate 失败时仅为 mark；只有不存在可用估值
   * mark 时才使用 fallback price。
   *
   * @param projections 已分类真实经济公司投影
   * @param listingGameDay 非负上市游戏日
   * @param fallbackPrice 估值无可用 mark 时使用的正参考价
   * @param sharesOutstandingUnits 正 bootstrap 股数
   * @return 不可变确定性 bootstrap 计划
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 日期、价格或股数非法时抛出
   */
  public NpcEquityBootstrapPlanV1 plan(
      EconomyCompanyProjectionBatchV1 projections,
      long listingGameDay,
      Price fallbackPrice,
      long sharesOutstandingUnits) {
    return plan(
        projections,
        Collections.<String, IndustryDisruptionProjectionV1>emptyMap(),
        listingGameDay,
        fallbackPrice,
        sharesOutstandingUnits);
  }

  /**
   * 按确定性工具顺序规划全部合资格 NPC 股票，并把完整停产暴露应用到基础市值锚。
   *
   * @param projections 已分类真实经济公司投影
   * @param disruptionsByInstrument 按 instrument 身份索引的停产暴露；缺失表示证据不可用
   * @param listingGameDay 非负上市游戏日
   * @param fallbackPrice 估值不可用时使用的正参考价
   * @param sharesOutstandingUnits 正 bootstrap 股数
   * @return 不可变确定性 bootstrap 计划
   */
  public NpcEquityBootstrapPlanV1 plan(
      EconomyCompanyProjectionBatchV1 projections,
      Map<String, IndustryDisruptionProjectionV1> disruptionsByInstrument,
      long listingGameDay,
      Price fallbackPrice,
      long sharesOutstandingUnits) {
    Objects.requireNonNull(projections, "projections");
    TreeMap<String, IndustryDisruptionProjectionV1> disruptions =
        new TreeMap<String, IndustryDisruptionProjectionV1>();
    for (Map.Entry<String, IndustryDisruptionProjectionV1> entry :
        Objects.requireNonNull(disruptionsByInstrument, "disruptionsByInstrument").entrySet()) {
      disruptions.put(
          Objects.requireNonNull(entry.getKey(), "disruption instrumentId"),
          Objects.requireNonNull(entry.getValue(), "disruption projection"));
    }
    Objects.requireNonNull(fallbackPrice, "fallbackPrice");
    if (listingGameDay < 0L) {
      throw new IllegalArgumentException("listingGameDay must be non-negative");
    }
    if (sharesOutstandingUnits <= 0L) {
      throw new IllegalArgumentException("sharesOutstandingUnits must be positive");
    }
    List<NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>();
    List<EconomyCompanyProjectionV1> uniqueProjections =
        companyCatalog.entries().isEmpty()
            ? projections.companies()
            : projectionPort.selectUniqueCatalogCompanies(projections.companies(), companyCatalog);
    for (EconomyCompanyProjectionV1 projection : uniqueProjections) {
      List<CompanyMarketObservationV1> observations =
          observationFactoryPort.observations(projection);
      EquityValuationRequestV1 valuationRequest =
          new EquityValuationRequestV1(
              projection,
              observations,
              BOOTSTRAP_LIFECYCLE_POLICY,
              listingGameDay,
              sharesOutstandingUnits,
              OptionalLong.empty(),
              OptionalLong.empty(),
              null);
      EquityValuationEvaluationV1 candidate = equityValuationPort.evaluate(valuationRequest);
      IndustryDisruptionProjectionV1 disruption =
          disruptions.get(projection.instrument().instrumentSpec().instrumentId());
      NpcEquityBootstrapValuationPortV1.EvaluationV1 valuation =
          valuationPort.evaluate(
              projection, disruption, sharesOutstandingUnits, candidate.markPriceAvailable());
      OptionalLong marketCapCredits = valuation.marketCapCredits();
      Optional<Price> fundamentalPrice = valuation.fundamentalReferencePrice();
      boolean fundamentalPriceAvailable = fundamentalPrice.isPresent();
      Price referencePrice = fundamentalPrice.isPresent() ? fundamentalPrice.get() : fallbackPrice;
      MarketLiquidityPolicyV1 liquidityPolicy =
          marketCapCredits.isPresent()
              ? liquidityPolicyPort.forCompany(projection, marketCapCredits.getAsLong())
              : MarketLiquidityPolicyV1.defaults();
      String valuationHash =
          equityValuationPort.valuationEvidenceHash(
              new EquityValuationEvidenceRequestV1(
                  candidate,
                  referencePrice.raw(),
                  marketCapCredits,
                  valuation.policyHash(),
                  fundamentalPriceAvailable,
                  valuation.repricingApplied(),
                  valuation.repricingPolicyVersion(),
                  valuation.repricingDeductionCredits(),
                  valuation.repricingFlooredAtMinimum(),
                  disruption));
      selections.add(
          new NpcEquityBootstrapPlanV1.SelectionV1(
              projection.instrument(),
              referencePrice,
              sharesOutstandingUnits,
              liquidityPolicy,
              fundamentalPriceAvailable,
              candidate.lifecycleStateHash(),
              valuationHash));
    }
    return new NpcEquityBootstrapPlanV1(selections);
  }

  /**
   * 为公开 NPC 市场公司创建显式非基本面 fallback 计划。
   *
   * <p>仅在分类无法产出合资格公司时使用该路径。selection 始终标记为非基本面，避免诊断把 fallback 展示为已验证公允价值价格。
   *
   * @param company 确定性独立聚合的市场公司
   * @param listingGameDay 非负上市游戏日
   * @param fallbackPrice 正 fallback 参考价
   * @param sharesOutstandingUnits 正 bootstrap 股数
   * @param sourceEvidenceHash canonical 公共游戏市场证据哈希
   * @return 确定性单选 fallback 计划
   * @throws IllegalArgumentException 日期、股数或来源哈希非法时抛出
   */
  public NpcEquityBootstrapPlanV1 fallback(
      CompanyIdentityV1 company,
      long listingGameDay,
      Price fallbackPrice,
      long sharesOutstandingUnits,
      String sourceEvidenceHash) {
    Objects.requireNonNull(company, "company");
    Objects.requireNonNull(fallbackPrice, "fallbackPrice");
    String requiredSourceHash = requireSha256(sourceEvidenceHash, "sourceEvidenceHash");
    if (listingGameDay < 0L || sharesOutstandingUnits <= 0L) {
      throw new IllegalArgumentException("fallback day and share count are invalid");
    }
    EquityInstrumentLinkV1 instrument =
        projectionPort.createInstrumentLink(company, companyCatalog, listingGameDay, lotSizeUnits);
    CompanyIdentityV1 effectiveCompany = instrument.company();
    String companyEvidenceHash =
        SessionRuntimeDigest.sha256(
            "SECTOR_BOURSE_NPC_EQUITY_FALLBACK_COMPANY_EVIDENCE_V1",
            effectiveCompany.companyId(),
            requiredSourceHash,
            Long.toString(listingGameDay));
    String valuationEvidenceHash =
        SessionRuntimeDigest.sha256(
            "SECTOR_BOURSE_NPC_EQUITY_FALLBACK_VALUATION_EVIDENCE_V1",
            effectiveCompany.companyId(),
            Long.toString(fallbackPrice.raw()),
            Long.toString(sharesOutstandingUnits),
            requiredSourceHash);
    return new NpcEquityBootstrapPlanV1(
        Collections.singletonList(
            new NpcEquityBootstrapPlanV1.SelectionV1(
                instrument,
                fallbackPrice,
                sharesOutstandingUnits,
                MarketLiquidityPolicyV1.defaults(),
                false,
                companyEvidenceHash,
                valuationEvidenceHash)));
  }

  private static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must be a SHA-256 value");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
      }
    }
    return value;
  }

  private static String requireMember(String value, java.util.Set<String> allowed, String label) {
    Objects.requireNonNull(value, label);
    if (!allowed.contains(value)) {
      throw new IllegalArgumentException(label + " is not a supported value");
    }
    return value;
  }
}
