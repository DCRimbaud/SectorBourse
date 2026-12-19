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
import org.sectorbourse.contracts.company.CompanyLifecycleHashV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyPortV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.valuation.EquityValuationCandidateV1;
import org.sectorbourse.contracts.valuation.EquityValuationInputV1;
import org.sectorbourse.contracts.valuation.RelativeValuationInputV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;
import org.sectorbourse.modules.valuation.EquityValuationService;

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

  private final EquityValuationService valuationService;
  private final ProjectionPortV1 projectionPort;
  private final long lotSizeUnits;
  private final NpcEquityBootstrapValuationPortV1 valuationPort;
  private final CompanyCatalogV1 companyCatalog;
  private final MarketLiquidityPolicyPortV1 liquidityPolicyPort;
  private final EconomyCompanyObservationFactoryPortV1 observationFactoryPort;

  /** 使用显式 Rust 估值端口和默认其余依赖创建规划器。 */
  public NpcEquityBootstrapPlanner(NpcEquityBootstrapValuationPortV1 valuationPort) {
    this(
        new EquityValuationService(),
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式 Rust 估值端口和流动性端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      NpcEquityBootstrapValuationPortV1 valuationPort,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort) {
    this(
        new EquityValuationService(),
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        liquidityPolicyPort,
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式 Rust 估值、流动性与生命周期观察端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      NpcEquityBootstrapValuationPortV1 valuationPort,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this(
        new EquityValuationService(),
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        liquidityPolicyPort,
        observationFactoryPort);
  }

  /**
   * 使用显式估值服务和 Rust 估值端口创建规划器。
   *
   * @param valuationService 确定性基本面估值服务
   * @param valuationPort Rust bootstrap 估值端口
   */
  public NpcEquityBootstrapPlanner(
      EquityValuationService valuationService, NpcEquityBootstrapValuationPortV1 valuationPort) {
    this(
        valuationService,
        ProjectionPortV1.unbound(),
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值服务、投影端口和 Rust 估值端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationService valuationService,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort) {
    this(
        valuationService,
        projectionPort,
        1L,
        valuationPort,
        CompanyCatalogV1.empty(),
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用投影端口、Rust 估值端口和目录去重策略创建规划器。 */
  public NpcEquityBootstrapPlanner(
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog) {
    this(
        new EquityValuationService(),
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用投影端口、Rust 估值端口、目录去重策略和流动性端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort) {
    this(
        new EquityValuationService(),
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        liquidityPolicyPort,
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值、投影端口、Rust 估值端口和公司目录创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationService valuationService,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog) {
    this(
        valuationService,
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        MarketLiquidityPolicyPortV1.unbound(),
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式估值、投影端口、Rust 估值端口、公司目录和流动性端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationService valuationService,
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort) {
    this(
        valuationService,
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        liquidityPolicyPort,
        EconomyCompanyObservationFactoryPortV1.unbound());
  }

  /** 使用显式投影端口、估值端口、目录、流动性与生命周期观察端口创建规划器。 */
  public NpcEquityBootstrapPlanner(
      ProjectionPortV1 projectionPort,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this(
        new EquityValuationService(),
        projectionPort,
        1L,
        valuationPort,
        companyCatalog,
        liquidityPolicyPort,
        observationFactoryPort);
  }

  /** 使用全部显式依赖创建 NPC 股票 bootstrap 规划器。 */
  public NpcEquityBootstrapPlanner(
      EquityValuationService valuationService,
      ProjectionPortV1 projectionPort,
      long lotSizeUnits,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this.valuationService = Objects.requireNonNull(valuationService, "valuationService");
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

  /** 使用投影端口、board lot 和全部运行依赖创建规划器。 */
  public NpcEquityBootstrapPlanner(
      ProjectionPortV1 projectionPort,
      long lotSizeUnits,
      NpcEquityBootstrapValuationPortV1 valuationPort,
      CompanyCatalogV1 companyCatalog,
      MarketLiquidityPolicyPortV1 liquidityPolicyPort,
      EconomyCompanyObservationFactoryPortV1 observationFactoryPort) {
    this(
        new EquityValuationService(),
        projectionPort,
        lotSizeUnits,
        valuationPort,
        companyCatalog,
        liquidityPolicyPort,
        observationFactoryPort);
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
      CompanyLifecycleStateV1 lifecycle =
          bootstrapLifecycle(projection, listingGameDay, BOOTSTRAP_LIFECYCLE_POLICY);
      EquityValuationInputV1 valuationInput =
          new EquityValuationInputV1(
              projection,
              lifecycle,
              sharesOutstandingUnits,
              OptionalLong.empty(),
              OptionalLong.empty(),
              Optional.<RelativeValuationInputV1>empty());
      EquityValuationCandidateV1 candidate = valuationService.evaluate(valuationInput);
      IndustryDisruptionProjectionV1 disruption =
          disruptions.get(projection.instrument().instrumentSpec().instrumentId());
      NpcEquityBootstrapValuationPortV1.EvaluationV1 valuation =
          valuationPort.evaluate(
              projection, disruption, sharesOutstandingUnits, candidate.markPrice().isPresent());
      OptionalLong marketCapCredits = valuation.marketCapCredits();
      Optional<Price> fundamentalPrice = valuation.fundamentalReferencePrice();
      boolean fundamentalPriceAvailable = fundamentalPrice.isPresent();
      Price referencePrice = fundamentalPrice.isPresent() ? fundamentalPrice.get() : fallbackPrice;
      MarketLiquidityPolicyV1 liquidityPolicy =
          marketCapCredits.isPresent()
              ? liquidityPolicyPort.forCompany(projection, marketCapCredits.getAsLong())
              : MarketLiquidityPolicyV1.defaults();
      List<String> valuationFields = new ArrayList<String>();
      valuationFields.add(projection.projectionHash());
      valuationFields.add(lifecycle.stateHash());
      valuationFields.add(valuationInput.inputHash());
      valuationFields.add(candidate.status().name());
      valuationFields.add(candidate.quality().name());
      valuationFields.add(Long.toString(referencePrice.raw()));
      valuationFields.add(
          Long.toString(marketCapCredits.isPresent() ? marketCapCredits.getAsLong() : 0L));
      valuationFields.add(valuation.policyHash());
      valuationFields.add(Boolean.toString(fundamentalPriceAvailable));
      if (valuation.repricingApplied()) {
        valuationFields.add(valuation.repricingPolicyVersion().orElseThrow(AssertionError::new));
        valuationFields.add(Long.toString(valuation.repricingDeductionCredits().getAsLong()));
        valuationFields.add(Boolean.toString(valuation.repricingFlooredAtMinimum()));
        valuationFields.add(disruptionEvidenceHash(disruption));
      }
      String valuationHash =
          SessionRuntimeDigest.sha256(
              "SECTOR_BOURSE_NPC_EQUITY_VALUATION_EVIDENCE_V1",
              valuationFields.toArray(new String[valuationFields.size()]));
      selections.add(
          new NpcEquityBootstrapPlanV1.SelectionV1(
              projection.instrument(),
              referencePrice,
              sharesOutstandingUnits,
              liquidityPolicy,
              fundamentalPriceAvailable,
              lifecycle.stateHash(),
              valuationHash));
    }
    return new NpcEquityBootstrapPlanV1(selections);
  }

  private static String disruptionEvidenceHash(IndustryDisruptionProjectionV1 projection) {
    List<String> fields = new ArrayList<String>();
    fields.add(projection.policyVersion());
    fields.add(Integer.toString(projection.facilityCount()));
    for (IndustryDisruptionProjectionV1.FacilityValuationV1 facility : projection.facilities()) {
      fields.add(facility.facilityId());
      fields.add(optionalLongText(facility.monthlyIncomeMinorUnits()));
      fields.add(optionalLongText(facility.effectiveRemainingDisruptedDaysMilli()));
      fields.add(optionalLongText(facility.currentRemainingLostIncomeMinorUnits()));
      fields.add(optionalLongText(facility.sixtyDayIncomeLossMinorUnits()));
      fields.add(optionalLongText(facility.oneHundredTwentyDayIncomeLossMinorUnits()));
      fields.add(optionalLongText(facility.permanentDamageMinorUnits()));
      fields.add(optionalLongText(facility.restartCostMinorUnits()));
      fields.add(Integer.toString(facility.reasons().size()));
    }
    return SessionRuntimeDigest.sha256(
        "SECTOR_BOURSE_INDUSTRY_DISRUPTION_EVIDENCE_V1", fields.toArray(new String[fields.size()]));
  }

  private static String optionalLongText(OptionalLong value) {
    return value.isPresent() ? Long.toString(value.getAsLong()) : "none";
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

  private CompanyLifecycleStateV1 bootstrapLifecycle(
      EconomyCompanyProjectionV1 projection, long listingGameDay, CompanyLifecyclePolicyV1 policy) {
    List<CompanyMarketObservationV1> observations = observationFactoryPort.observations(projection);
    List<String> marketIds = new ArrayList<String>(observations.size());
    for (CompanyMarketObservationV1 observation : observations) {
      marketIds.add(observation.marketId());
    }
    long economicFlowProxy = nonNegative(projection.income().knownSumMinorUnits());
    long assetProxy =
        saturatingMultiply(nonNegative(projection.upkeep().knownSumMinorUnits()), 12L);
    return new CompanyLifecycleStateV1(
        projection.company(),
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.COLD_START,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        true,
        1L,
        1,
        1,
        0,
        0,
        1,
        0,
        listingGameDay,
        Optional.of(projection.projectionHash()),
        CompanyLifecycleHashV1.fingerprintSetHash(observations),
        CompanyLifecycleHashV1.ownershipEvidenceHash(observations),
        RatePpm.ofUnitInterval(1_000_000L),
        economicFlowProxy,
        assetProxy,
        marketIds,
        observations,
        Collections.<String>emptySet(),
        Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
        policy.policyHash());
  }

  private static long nonNegative(long value) {
    return Math.max(0L, value);
  }

  private static long saturatingMultiply(long value, long multiplier) {
    try {
      return Math.multiplyExact(value, multiplier);
    } catch (ArithmeticException overflow) {
      return Long.MAX_VALUE;
    }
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
}
