/*
 * 职责：把分类/目录/公开市场事实映射为生成 ABI126 typed 请求，并还原 Rust bootstrap 结果。
 * 边界：只做字段复制与 DTO 映射；不排序、不去重、不推导 fallback、不计算价格或证据哈希。
 * 失败语义：Rust 语义拒绝抛出 IllegalArgumentException；畸形响应或策略不闭合抛出 IllegalStateException。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapPlanV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanFallbackMarketRequestV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanFallbackSourceViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanLiquidityPolicyViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanPlanViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanRequestV1KindV1;
import sxb.protocol.SxbNpcEquityBootstrapPlanSelectionViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp126PlanNpcEquityBootstrapRequestV1T;
import sxb.protocol.SxbOp126PlanNpcEquityBootstrapResultV1T;

/** ABI126 的 NPC 股票 bootstrap 单源客户端。 */
public final class StarsectorNpcEquityBootstrapClientV1 {
  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp126PlanNpcEquityBootstrapRequestV1T request);
  }

  /** 生产单例。 */
  public static final StarsectorNpcEquityBootstrapClientV1 INSTANCE =
      new StarsectorNpcEquityBootstrapClientV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "npc-equity-bootstrap:" + request.getTag()));

  private final Delivery delivery;

  /** 使用显式 typed 调用创建客户端，供离线协议测试注入假响应。 */
  StarsectorNpcEquityBootstrapClientV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  /** 规划全部合资格 NPC 股票，并返回估值政策与生命周期策略元数据。 */
  public PlanResultV1 plan(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy,
      Price fallbackPrice,
      CampaignStartConfigurationV1 campaignStartConfiguration) {
    return plan(
        classifications,
        projectionPolicy,
        companyCatalog,
        listingGameDay,
        valuationPolicy,
        fallbackPrice,
        campaignStartConfiguration,
        Collections.<String, Long>emptyMap(),
        Collections.<String>emptyList());
  }

  /** 规划全部合资格标的，并把已提交的移动经营收入增量交给 Rust 叠加。 */
  public PlanResultV1 plan(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy,
      Price fallbackPrice,
      CampaignStartConfigurationV1 campaignStartConfiguration,
      Map<String, Long> mobileIncomeAdjustments) {
    return plan(
        classifications,
        projectionPolicy,
        companyCatalog,
        listingGameDay,
        valuationPolicy,
        fallbackPrice,
        campaignStartConfiguration,
        mobileIncomeAdjustments,
        Collections.<String>emptyList());
  }

  /** 规划全部合资格标的，并把移动市场隔离和已提交移动经营收入增量交给 Rust。 */
  public PlanResultV1 plan(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy,
      Price fallbackPrice,
      CampaignStartConfigurationV1 campaignStartConfiguration,
      Map<String, Long> mobileIncomeAdjustments,
      Collection<String> mobileMarketIds) {
    Objects.requireNonNull(classifications, "classifications");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(valuationPolicy, "valuationPolicy");
    Objects.requireNonNull(fallbackPrice, "fallbackPrice");
    Objects.requireNonNull(campaignStartConfiguration, "campaignStartConfiguration");
    Objects.requireNonNull(mobileIncomeAdjustments, "mobileIncomeAdjustments");
    Objects.requireNonNull(mobileMarketIds, "mobileMarketIds");
    SxbOp126PlanNpcEquityBootstrapRequestV1T request =
        new SxbOp126PlanNpcEquityBootstrapRequestV1T();
    request.setTag(SxbNpcEquityBootstrapPlanRequestV1KindV1.Plan);
    request.setClassifications(
        StarsectorEconomyCompanyProjectionAdapterV1.encodeClassificationBatch(classifications));
    request.setPolicy(StarsectorEconomyCompanyProjectionAdapterV1.encodePolicy(projectionPolicy));
    request.setCatalog(StarsectorEconomyCompanyProjectionAdapterV1.encodeCatalog(companyCatalog));
    request.setListingGameDay(listingGameDay);
    request.setMinimumMarketCapCredits(valuationPolicy.getMinimumMarketCapCredits());
    request.setMaximumMarketCapCredits(valuationPolicy.getMaximumMarketCapCredits());
    request.setFallbackPriceRaw(fallbackPrice.raw());
    request.setSharesOutstandingUnits(campaignStartConfiguration.bootstrapSharesOutstandingUnits());
    request.setMultiInstrumentEnabled(campaignStartConfiguration.multiInstrumentEnabled());
    request.setMaximumInstrumentCount(campaignStartConfiguration.maximumInstrumentCount());
    request.setLotSizeUnits(campaignStartConfiguration.boardLotSize());
    request.setMobileIncomeAdjustments(
        StarsectorEconomyCompanyProjectionAdapterV1.encodeMobileIncomeAdjustments(
            mobileIncomeAdjustments));
    request.setMobileMarketIds(
        StarsectorEconomyCompanyProjectionAdapterV1.encodeMobileMarketIds(mobileMarketIds));
    return decodePlanResponse(
        invoke(request), classifications, projectionPolicy, !mobileMarketIds.isEmpty());
  }

  /** 从公开经济市场原始观察选择确定性非基本面 fallback。 */
  public FallbackResultV1 fallback(
      GameEconomySnapshot economy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      Price fallbackPrice,
      long sharesOutstandingUnits,
      long lotSizeUnits) {
    Objects.requireNonNull(economy, "economy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(fallbackPrice, "fallbackPrice");
    SxbOp126PlanNpcEquityBootstrapRequestV1T request =
        new SxbOp126PlanNpcEquityBootstrapRequestV1T();
    request.setTag(SxbNpcEquityBootstrapPlanRequestV1KindV1.Fallback);
    request.setCatalog(StarsectorEconomyCompanyProjectionAdapterV1.encodeCatalog(companyCatalog));
    List<GameMarketObservation> markets = economy.markets();
    SxbNpcEquityBootstrapPlanFallbackMarketRequestV1T[] encoded =
        new SxbNpcEquityBootstrapPlanFallbackMarketRequestV1T[markets.size()];
    for (int index = 0; index < encoded.length; index++) {
      GameMarketObservation market = Objects.requireNonNull(markets.get(index), "market");
      SxbNpcEquityBootstrapPlanFallbackMarketRequestV1T item =
          new SxbNpcEquityBootstrapPlanFallbackMarketRequestV1T();
      item.setMarketId(market.marketId());
      item.setFactionId(market.factionId());
      item.setSourceEvidenceHash(market.sourceHash());
      item.setPlayerOwned(market.playerOwned());
      List<GameIndustryObservation> industries = market.industries();
      String[] observed = new String[industries.size()];
      for (int industryIndex = 0; industryIndex < observed.length; industryIndex++) {
        observed[industryIndex] =
            Objects.requireNonNull(industries.get(industryIndex), "industry").id();
      }
      item.setObservedIndustryIds(observed);
      item.setDeclaredIndustryIds(market.industryIds().toArray(new String[0]));
      encoded[index] = item;
    }
    request.setMarkets(encoded);
    request.setListingGameDay(listingGameDay);
    request.setFallbackPriceRaw(fallbackPrice.raw());
    request.setSharesOutstandingUnits(sharesOutstandingUnits);
    request.setLotSizeUnits(lotSizeUnits);
    request.setMobileMarketIds(
        StarsectorEconomyCompanyProjectionAdapterV1.encodeMobileMarketIds(
            economy.mobileMarketIds()));
    return decodeFallbackResponse(invoke(request));
  }

  /** 读取 Rust 计算的估值政策版本、范围和哈希。 */
  public SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy(
      long minimumMarketCapCredits, long maximumMarketCapCredits) {
    SxbOp126PlanNpcEquityBootstrapRequestV1T request =
        new SxbOp126PlanNpcEquityBootstrapRequestV1T();
    request.setTag(SxbNpcEquityBootstrapPlanRequestV1KindV1.ValuationPolicy);
    request.setMinimumMarketCapCredits(minimumMarketCapCredits);
    request.setMaximumMarketCapCredits(maximumMarketCapCredits);
    return decodeValuationPolicyResponse(invoke(request));
  }

  /** 读取 Rust 冻结的 bootstrap 公司生命周期策略。 */
  public SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy() {
    SxbOp126PlanNpcEquityBootstrapRequestV1T request =
        new SxbOp126PlanNpcEquityBootstrapRequestV1T();
    request.setTag(SxbNpcEquityBootstrapPlanRequestV1KindV1.LifecyclePolicy);
    return decodeLifecyclePolicyResponse(invoke(request));
  }

  static PlanResultV1 decodePlanResponse(
      ResponseEnvelopeV1T response,
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 projectionPolicy) {
    return decodePlanResponse(response, classifications, projectionPolicy, false);
  }

  static PlanResultV1 decodePlanResponse(
      ResponseEnvelopeV1T response,
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      boolean mobileMarketsExcluded) {
    requireStatus(response, LiveStatus.PLANNED);
    SxbOp126PlanNpcEquityBootstrapResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp126(response);
    if (result.getLifecyclePolicy() == null
        || result.getValuationPolicy() == null
        || result.getFallbackSource() != null
        || result.getBootstrapMarkets() == null
        || result.getPlan() == null
        || result.getProjectionBatch() == null) {
      throw new IllegalStateException("NPC bootstrap plan response payload is not closed");
    }
    return new PlanResultV1(
        decodePlan(result.getPlan()),
        decodeSelections(result.getBootstrapMarkets()),
        decodeValuationPolicy(result.getValuationPolicy()),
        decodeLifecyclePolicy(result.getLifecyclePolicy()),
        StarsectorEconomyCompanyProjectionAdapterV1.decodeBatch(
            result.getProjectionBatch(), classifications, projectionPolicy, mobileMarketsExcluded));
  }

  static FallbackResultV1 decodeFallbackResponse(ResponseEnvelopeV1T response) {
    requireStatus(response, LiveStatus.FALLBACK_PLANNED);
    SxbOp126PlanNpcEquityBootstrapResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp126(response);
    if (result.getLifecyclePolicy() == null
        || result.getValuationPolicy() != null
        || result.getFallbackSource() == null
        || result.getBootstrapMarkets() == null
        || result.getPlan() == null
        || result.getProjectionBatch() != null) {
      throw new IllegalStateException("NPC bootstrap fallback response payload is not closed");
    }
    return new FallbackResultV1(
        decodePlan(result.getPlan()),
        decodeSelections(result.getBootstrapMarkets()),
        decodeFallbackSource(result.getFallbackSource()),
        decodeLifecyclePolicy(result.getLifecyclePolicy()));
  }

  static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T decodeValuationPolicyResponse(
      ResponseEnvelopeV1T response) {
    requireStatus(response, LiveStatus.VALUATION_POLICY_READY);
    SxbOp126PlanNpcEquityBootstrapResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp126(response);
    if (result.getLifecyclePolicy() != null
        || result.getValuationPolicy() == null
        || result.getFallbackSource() != null
        || hasVectorEntries(result.getBootstrapMarkets())
        || result.getPlan() != null
        || result.getProjectionBatch() != null) {
      throw new IllegalStateException("NPC bootstrap valuation policy payload is not closed");
    }
    return decodeValuationPolicy(result.getValuationPolicy());
  }

  static SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T decodeLifecyclePolicyResponse(
      ResponseEnvelopeV1T response) {
    requireStatus(response, LiveStatus.LIFECYCLE_POLICY_READY);
    SxbOp126PlanNpcEquityBootstrapResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp126(response);
    if (result.getLifecyclePolicy() == null
        || result.getValuationPolicy() != null
        || result.getFallbackSource() != null
        || hasVectorEntries(result.getBootstrapMarkets())
        || result.getPlan() != null
        || result.getProjectionBatch() != null) {
      throw new IllegalStateException("NPC bootstrap lifecycle policy payload is not closed");
    }
    return decodeLifecyclePolicy(result.getLifecyclePolicy());
  }

  private ResponseEnvelopeV1T invoke(SxbOp126PlanNpcEquityBootstrapRequestV1T request) {
    try {
      return Objects.requireNonNull(delivery.invoke(request), "NPC bootstrap response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("NPC bootstrap native call failed", failure);
    }
  }

  private static void requireStatus(ResponseEnvelopeV1T response, int expectedStatus) {
    Objects.requireNonNull(response, "NPC bootstrap response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("INVALID_INPUT requires diagnosticCode");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != expectedStatus || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("NPC bootstrap response status is invalid");
    }
  }

  private static NpcEquityBootstrapPlanV1 decodePlan(SxbNpcEquityBootstrapPlanPlanViewV1T view) {
    try {
      return new NpcEquityBootstrapPlanV1(
          decodeSelections(view.getSelections()), requireText(view.getPlanHash(), "planHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("NPC bootstrap plan violates DTO contract", failure);
    }
  }

  private static boolean hasVectorEntries(Object[] values) {
    return values != null && values.length > 0;
  }

  private static List<NpcEquityBootstrapPlanV1.SelectionV1> decodeSelections(
      SxbNpcEquityBootstrapPlanSelectionViewV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("NPC bootstrap selections are missing");
    }
    List<NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>(values.length);
    for (SxbNpcEquityBootstrapPlanSelectionViewV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("NPC bootstrap selection is missing");
      }
      selections.add(decodeSelection(value));
    }
    return selections;
  }

  private static NpcEquityBootstrapPlanV1.SelectionV1 decodeSelection(
      SxbNpcEquityBootstrapPlanSelectionViewV1T view) {
    if (view.getInstrument() == null || view.getLiquidityPolicy() == null) {
      throw new IllegalStateException("NPC bootstrap selection payload is not closed");
    }
    try {
      EquityInstrumentLinkV1 instrument =
          StarsectorEconomyCompanyProjectionAdapterV1.decodeInstrumentLink(view.getInstrument());
      SxbNpcEquityBootstrapPlanLiquidityPolicyViewV1T liquidity = view.getLiquidityPolicy();
      MarketLiquidityPolicyV1 policy =
          new MarketLiquidityPolicyV1(
              RatePpm.ofUnitInterval(liquidity.getDailyLiquidityRatePpm()),
              RatePpm.ofUnitInterval(liquidity.getTotalSpreadRatePpm()),
              liquidity.getMaximumDailyVolumeUnits());
      return new NpcEquityBootstrapPlanV1.SelectionV1(
          instrument,
          Price.ofRaw(view.getReferencePriceRaw()),
          view.getSharesOutstandingUnits(),
          policy,
          view.getFundamentalPriceAvailable(),
          requireText(view.getCompanyEvidenceHash(), "companyEvidenceHash"),
          requireText(view.getValuationEvidenceHash(), "valuationEvidenceHash"),
          requireText(view.getSelectionHash(), "selectionHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("NPC bootstrap selection violates DTO contract", failure);
    }
  }

  private static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T decodeValuationPolicy(
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("NPC bootstrap valuation policy is missing");
    }
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T output =
        new SxbNpcEquityBootstrapPlanValuationPolicyViewV1T();
    output.setPolicyVersion(requireText(view.getPolicyVersion(), "policyVersion"));
    output.setMinimumMarketCapCredits(view.getMinimumMarketCapCredits());
    output.setMaximumMarketCapCredits(view.getMaximumMarketCapCredits());
    output.setPolicyHash(requireHash(view.getPolicyHash(), "policyHash"));
    return output;
  }

  private static SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T decodeLifecyclePolicy(
      SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("NPC bootstrap lifecycle policy is missing");
    }
    SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T output =
        new SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T();
    output.setSchemaVersion(checkedInt(view.getSchemaVersion(), "schemaVersion"));
    output.setCanonicalEncodingVersion(
        checkedInt(view.getCanonicalEncodingVersion(), "canonicalEncodingVersion"));
    output.setPolicyVersion(requireText(view.getPolicyVersion(), "policyVersion"));
    output.setCompanyListingMinCompleteScans(
        checkedInt(view.getCompanyListingMinCompleteScans(), "companyListingMinCompleteScans"));
    output.setCompanyListingMinEconomicFlowProxy(view.getCompanyListingMinEconomicFlowProxy());
    output.setCompanyListingMinAssetProxy(view.getCompanyListingMinAssetProxy());
    output.setCompanyListingMinSectorCoveragePpm(view.getCompanyListingMinSectorCoveragePpm());
    output.setIndependentMarketSplitEnabled(view.getIndependentMarketSplitEnabled());
    output.setIndependentMarketSplitMinMarketCount(
        checkedInt(
            view.getIndependentMarketSplitMinMarketCount(),
            "independentMarketSplitMinMarketCount"));
    output.setIndependentMarketSplitMinCoveragePpm(view.getIndependentMarketSplitMinCoveragePpm());
    output.setIndependentMarketSplitMinEconomicFlowProxy(
        view.getIndependentMarketSplitMinEconomicFlowProxy());
    output.setIndependentMarketSplitMinAssetProxy(view.getIndependentMarketSplitMinAssetProxy());
    output.setTombstoneConsecutiveCompleteMissingScans(
        checkedInt(
            view.getTombstoneConsecutiveCompleteMissingScans(),
            "tombstoneConsecutiveCompleteMissingScans"));
    output.setOwnershipResolutionStableScans(
        checkedInt(view.getOwnershipResolutionStableScans(), "ownershipResolutionStableScans"));
    output.setRebirthConsecutiveCompleteScans(
        checkedInt(view.getRebirthConsecutiveCompleteScans(), "rebirthConsecutiveCompleteScans"));
    output.setPartialHistoryMinValidScans(
        checkedInt(view.getPartialHistoryMinValidScans(), "partialHistoryMinValidScans"));
    output.setMatureHistoryMinValidScans(
        checkedInt(view.getMatureHistoryMinValidScans(), "matureHistoryMinValidScans"));
    output.setStaleAfterGameDays(checkedInt(view.getStaleAfterGameDays(), "staleAfterGameDays"));
    output.setSuspensionCoverageThresholdPpm(view.getSuspensionCoverageThresholdPpm());
    output.setDelistReviewCoverageThresholdPpm(view.getDelistReviewCoverageThresholdPpm());
    output.setDelistReviewConsecutiveCompleteScans(
        checkedInt(
            view.getDelistReviewConsecutiveCompleteScans(),
            "delistReviewConsecutiveCompleteScans"));
    output.setPolicyHash(requireHash(view.getPolicyHash(), "policyHash"));
    return output;
  }

  private static FallbackSourceV1 decodeFallbackSource(
      SxbNpcEquityBootstrapPlanFallbackSourceViewV1T view) {
    return new FallbackSourceV1(
        requireText(view.getMarketId(), "marketId"),
        requireText(view.getSourceEvidenceHash(), "sourceEvidenceHash"),
        view.getPlayerOwned());
  }

  private static int checkedInt(long value, String label) {
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside int range");
    }
    return (int) value;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException(label + " must be a non-empty string");
    }
    return value;
  }

  private static String requireHash(String value, String label) {
    String text = requireText(value, label);
    if (!text.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 hash");
    }
    return text;
  }

  /** 成功计划响应。 */
  public static final class PlanResultV1 {
    private final NpcEquityBootstrapPlanV1 plan;
    private final List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets;
    private final SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy;
    private final SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy;
    private final EconomyCompanyProjectionBatchV1 projectionBatch;

    PlanResultV1(
        NpcEquityBootstrapPlanV1 plan,
        List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets,
        SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy,
        SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy,
        EconomyCompanyProjectionBatchV1 projectionBatch) {
      this.plan = Objects.requireNonNull(plan, "plan");
      this.bootstrapMarkets =
          Collections.unmodifiableList(
              new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>(
                  Objects.requireNonNull(bootstrapMarkets, "bootstrapMarkets")));
      this.valuationPolicy = Objects.requireNonNull(valuationPolicy, "valuationPolicy");
      this.lifecyclePolicy = Objects.requireNonNull(lifecyclePolicy, "lifecyclePolicy");
      this.projectionBatch = Objects.requireNonNull(projectionBatch, "projectionBatch");
    }

    public NpcEquityBootstrapPlanV1 plan() {
      return plan;
    }

    public List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets() {
      return bootstrapMarkets;
    }

    public SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy() {
      return valuationPolicy;
    }

    public SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy() {
      return lifecyclePolicy;
    }

    public EconomyCompanyProjectionBatchV1 projectionBatch() {
      return projectionBatch;
    }
  }

  /** 成功 fallback 响应。 */
  public static final class FallbackResultV1 {
    private final NpcEquityBootstrapPlanV1 plan;
    private final List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets;
    private final FallbackSourceV1 source;
    private final SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy;

    FallbackResultV1(
        NpcEquityBootstrapPlanV1 plan,
        List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets,
        FallbackSourceV1 source,
        SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy) {
      this.plan = Objects.requireNonNull(plan, "plan");
      this.bootstrapMarkets =
          Collections.unmodifiableList(
              new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>(
                  Objects.requireNonNull(bootstrapMarkets, "bootstrapMarkets")));
      this.source = Objects.requireNonNull(source, "source");
      this.lifecyclePolicy = Objects.requireNonNull(lifecyclePolicy, "lifecyclePolicy");
    }

    public NpcEquityBootstrapPlanV1 plan() {
      return plan;
    }

    public List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets() {
      return bootstrapMarkets;
    }

    public FallbackSourceV1 source() {
      return source;
    }

    public SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy() {
      return lifecyclePolicy;
    }
  }

  /** Rust 已选中的公开市场 fallback 来源。 */
  public static final class FallbackSourceV1 {
    private final String marketId;
    private final String sourceEvidenceHash;
    private final boolean playerOwned;

    FallbackSourceV1(String marketId, String sourceEvidenceHash, boolean playerOwned) {
      this.marketId = requireText(marketId, "marketId");
      this.sourceEvidenceHash = requireText(sourceEvidenceHash, "sourceEvidenceHash");
      this.playerOwned = playerOwned;
    }

    public String marketId() {
      return marketId;
    }

    public String sourceEvidenceHash() {
      return sourceEvidenceHash;
    }

    public boolean playerOwned() {
      return playerOwned;
    }
  }
}
