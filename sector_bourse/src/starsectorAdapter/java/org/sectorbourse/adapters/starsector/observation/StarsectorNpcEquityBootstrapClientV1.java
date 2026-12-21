/*
 * 职责：把原始分类/目录/公开市场事实编码为无状态 ABI126 请求，并严格解析 Rust bootstrap 结果及 host 市场顺序。
 * 边界：只做字段序列化、协议白名单校验和 DTO 映射；不排序、不去重、不推导 fallback、不计算任何价格或证据哈希。
 * 失败语义：Rust 语义拒绝抛出 IllegalArgumentException；畸形响应、未知字段、类型错误或策略不闭合抛出 IllegalStateException。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapLifecyclePolicyV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapPlanV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;

/** ABI126 的 NPC 股票 bootstrap 单源客户端。 */
public final class StarsectorNpcEquityBootstrapClientV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "diagnosticCode",
          "lifecyclePolicy",
          "valuationPolicy",
          "fallbackSource",
          "bootstrapMarkets",
          "plan");
  private static final Set<String> LIFECYCLE_POLICY_FIELDS =
      fields(
          "schemaVersion",
          "canonicalEncodingVersion",
          "policyVersion",
          "companyListingMinCompleteScans",
          "companyListingMinEconomicFlowProxy",
          "companyListingMinAssetProxy",
          "companyListingMinSectorCoveragePpm",
          "independentMarketSplitEnabled",
          "independentMarketSplitMinMarketCount",
          "independentMarketSplitMinCoveragePpm",
          "independentMarketSplitMinEconomicFlowProxy",
          "independentMarketSplitMinAssetProxy",
          "tombstoneConsecutiveCompleteMissingScans",
          "ownershipResolutionStableScans",
          "rebirthConsecutiveCompleteScans",
          "partialHistoryMinValidScans",
          "matureHistoryMinValidScans",
          "staleAfterGameDays",
          "suspensionCoverageThresholdPpm",
          "delistReviewCoverageThresholdPpm",
          "delistReviewConsecutiveCompleteScans",
          "policyHash");
  private static final Set<String> VALUATION_POLICY_FIELDS =
      fields("policyVersion", "minimumMarketCapCredits", "maximumMarketCapCredits", "policyHash");
  private static final Set<String> FALLBACK_SOURCE_FIELDS =
      fields("marketId", "sourceEvidenceHash", "playerOwned");
  private static final Set<String> PLAN_FIELDS = fields("selections", "planHash");
  private static final Set<String> SELECTION_FIELDS =
      fields(
          "instrument",
          "referencePriceRaw",
          "sharesOutstandingUnits",
          "liquidityPolicy",
          "fundamentalPriceAvailable",
          "companyEvidenceHash",
          "valuationEvidenceHash",
          "selectionHash");
  private static final Set<String> LIQUIDITY_POLICY_FIELDS =
      fields("dailyLiquidityRatePpm", "totalSpreadRatePpm", "maximumDailyVolumeUnits");

  /** 生产单例。 */
  public static final StarsectorNpcEquityBootstrapClientV1 INSTANCE =
      new StarsectorNpcEquityBootstrapClientV1(SectorBourseNativeBridge::planNpcEquityBootstrap);

  private final UnaryOperator<String> nativeCall;

  /** 使用显式原生调用创建客户端，供离线协议测试注入假响应。 */
  StarsectorNpcEquityBootstrapClientV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** 规划全部合资格 NPC 股票，并返回估值政策与生命周期策略元数据。 */
  public PlanResultV1 plan(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      NpcEquityBootstrapValuationPolicyV1 valuationPolicy,
      Price fallbackPrice,
      CampaignStartConfigurationV1 campaignStartConfiguration) {
    Objects.requireNonNull(classifications, "classifications");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(valuationPolicy, "valuationPolicy");
    Objects.requireNonNull(fallbackPrice, "fallbackPrice");
    Objects.requireNonNull(campaignStartConfiguration, "campaignStartConfiguration");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PLAN");
    root.put(
        "classifications",
        StarsectorEconomyCompanyProjectionAdapterV1.classificationBatchMap(classifications));
    root.put("policy", StarsectorEconomyCompanyProjectionAdapterV1.policyMap(projectionPolicy));
    root.put("catalog", StarsectorEconomyCompanyProjectionAdapterV1.catalogMap(companyCatalog));
    root.put("listingGameDay", Long.valueOf(listingGameDay));
    root.put("minimumMarketCapCredits", Long.valueOf(valuationPolicy.minimumMarketCapCredits()));
    root.put("maximumMarketCapCredits", Long.valueOf(valuationPolicy.maximumMarketCapCredits()));
    root.put("fallbackPriceRaw", Long.valueOf(fallbackPrice.raw()));
    root.put(
        "sharesOutstandingUnits",
        Long.valueOf(campaignStartConfiguration.bootstrapSharesOutstandingUnits()));
    root.put(
        "multiInstrumentEnabled",
        Boolean.valueOf(campaignStartConfiguration.multiInstrumentEnabled()));
    root.put(
        "maximumInstrumentCount",
        Integer.valueOf(campaignStartConfiguration.maximumInstrumentCount()));
    root.put("lotSizeUnits", Long.valueOf(campaignStartConfiguration.boardLotSize()));
    return parsePlanResponse(invoke(LiveRuntimeJsonWriteV1.write(root)));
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
    List<Map<String, Object>> markets =
        new ArrayList<Map<String, Object>>(economy.markets().size());
    for (GameMarketObservation market : economy.markets()) {
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put("marketId", market.marketId());
      encoded.put("factionId", market.factionId());
      encoded.put("sourceEvidenceHash", market.sourceHash());
      encoded.put("playerOwned", Boolean.valueOf(market.playerOwned()));
      List<String> observedIndustryIds = new ArrayList<String>(market.industries().size());
      for (GameIndustryObservation industry : market.industries()) {
        observedIndustryIds.add(industry.id());
      }
      encoded.put("observedIndustryIds", observedIndustryIds);
      encoded.put("declaredIndustryIds", new ArrayList<String>(market.industryIds()));
      markets.add(encoded);
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "FALLBACK");
    root.put("catalog", StarsectorEconomyCompanyProjectionAdapterV1.catalogMap(companyCatalog));
    root.put("markets", markets);
    root.put("listingGameDay", Long.valueOf(listingGameDay));
    root.put("fallbackPriceRaw", Long.valueOf(fallbackPrice.raw()));
    root.put("sharesOutstandingUnits", Long.valueOf(sharesOutstandingUnits));
    root.put("lotSizeUnits", Long.valueOf(lotSizeUnits));
    return parseFallbackResponse(invoke(LiveRuntimeJsonWriteV1.write(root)));
  }

  /** 读取 Rust 计算的估值政策版本、范围和哈希。 */
  public NpcEquityBootstrapValuationPolicyV1 valuationPolicy(
      long minimumMarketCapCredits, long maximumMarketCapCredits) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "VALUATION_POLICY");
    root.put("minimumMarketCapCredits", Long.valueOf(minimumMarketCapCredits));
    root.put("maximumMarketCapCredits", Long.valueOf(maximumMarketCapCredits));
    return parseValuationPolicyResponse(invoke(LiveRuntimeJsonWriteV1.write(root)));
  }

  /** 读取 Rust 冻结的 bootstrap 公司生命周期策略。 */
  public NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy() {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "LIFECYCLE_POLICY");
    return parseLifecyclePolicyResponse(invoke(LiveRuntimeJsonWriteV1.write(root)));
  }

  static PlanResultV1 parsePlanResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    String status = requireText(root.get("status"), "status");
    String diagnostic = nullableDiagnostic(root.get("diagnosticCode"));
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"PLANNED".equals(status)
        || diagnostic != null
        || !(root.get("lifecyclePolicy") instanceof Map)
        || !(root.get("valuationPolicy") instanceof Map)
        || !(root.get("bootstrapMarkets") instanceof List)
        || !(root.get("plan") instanceof Map)
        || root.get("fallbackSource") != null) {
      throw new IllegalStateException("NPC bootstrap plan response payload is not closed");
    }
    return new PlanResultV1(
        parsePlan(castMap(root.get("plan"), "plan")),
        parseSelections(root.get("bootstrapMarkets"), "bootstrapMarkets"),
        parseValuationPolicy(castMap(root.get("valuationPolicy"), "valuationPolicy")),
        parseLifecyclePolicy(castMap(root.get("lifecyclePolicy"), "lifecyclePolicy")));
  }

  static FallbackResultV1 parseFallbackResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    String status = requireText(root.get("status"), "status");
    String diagnostic = nullableDiagnostic(root.get("diagnosticCode"));
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"FALLBACK_PLANNED".equals(status)
        || diagnostic != null
        || !(root.get("lifecyclePolicy") instanceof Map)
        || !(root.get("fallbackSource") instanceof Map)
        || !(root.get("bootstrapMarkets") instanceof List)
        || !(root.get("plan") instanceof Map)
        || root.get("valuationPolicy") != null) {
      throw new IllegalStateException("NPC bootstrap fallback response payload is not closed");
    }
    return new FallbackResultV1(
        parsePlan(castMap(root.get("plan"), "plan")),
        parseSelections(root.get("bootstrapMarkets"), "bootstrapMarkets"),
        parseFallbackSource(castMap(root.get("fallbackSource"), "fallbackSource")),
        parseLifecyclePolicy(castMap(root.get("lifecyclePolicy"), "lifecyclePolicy")));
  }

  static NpcEquityBootstrapValuationPolicyV1 parseValuationPolicyResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    String status = requireText(root.get("status"), "status");
    String diagnostic = nullableDiagnostic(root.get("diagnosticCode"));
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"VALUATION_POLICY_READY".equals(status)
        || diagnostic != null
        || !(root.get("valuationPolicy") instanceof Map)
        || root.get("lifecyclePolicy") != null
        || root.get("fallbackSource") != null
        || root.get("bootstrapMarkets") != null
        || root.get("plan") != null) {
      throw new IllegalStateException("NPC bootstrap valuation policy payload is not closed");
    }
    return parseValuationPolicy(castMap(root.get("valuationPolicy"), "valuationPolicy"));
  }

  static NpcEquityBootstrapLifecyclePolicyV1 parseLifecyclePolicyResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    String status = requireText(root.get("status"), "status");
    String diagnostic = nullableDiagnostic(root.get("diagnosticCode"));
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"LIFECYCLE_POLICY_READY".equals(status)
        || diagnostic != null
        || !(root.get("lifecyclePolicy") instanceof Map)
        || root.get("valuationPolicy") != null
        || root.get("fallbackSource") != null
        || root.get("bootstrapMarkets") != null
        || root.get("plan") != null) {
      throw new IllegalStateException("NPC bootstrap lifecycle policy payload is not closed");
    }
    return parseLifecyclePolicy(castMap(root.get("lifecyclePolicy"), "lifecyclePolicy"));
  }

  private String invoke(String request) {
    try {
      return nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("NPC bootstrap native call failed", failure);
    }
  }

  private static Map<String, Object> parseRoot(String response) {
    if (response == null) {
      throw new IllegalStateException("NPC bootstrap response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("NPC bootstrap response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("NPC bootstrap response fields are not canonical");
    }
    if (requiredLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("NPC bootstrap schema is unsupported");
    }
    return root;
  }

  private static NpcEquityBootstrapPlanV1 parsePlan(Map<String, Object> plan) {
    requireExactFields(plan, PLAN_FIELDS, "plan");
    List<NpcEquityBootstrapPlanV1.SelectionV1> selections =
        parseSelections(plan.get("selections"), "selections");
    try {
      return new NpcEquityBootstrapPlanV1(
          selections, requireText(plan.get("planHash"), "planHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("NPC bootstrap plan violates DTO contract", failure);
    }
  }

  private static List<NpcEquityBootstrapPlanV1.SelectionV1> parseSelections(
      Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("NPC bootstrap " + label + " must be an array");
    }
    List<NpcEquityBootstrapPlanV1.SelectionV1> selections =
        new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>();
    for (Object item : (List<?>) value) {
      selections.add(parseSelection(castMap(item, label + " entry")));
    }
    return selections;
  }

  private static NpcEquityBootstrapPlanV1.SelectionV1 parseSelection(
      Map<String, Object> selection) {
    requireExactFields(selection, SELECTION_FIELDS, "selection");
    Map<String, Object> liquidity = castMap(selection.get("liquidityPolicy"), "liquidityPolicy");
    requireExactFields(liquidity, LIQUIDITY_POLICY_FIELDS, "liquidityPolicy");
    try {
      EquityInstrumentLinkV1 instrument =
          StarsectorEconomyCompanyProjectionAdapterV1.parseInstrumentLink(
              selection.get("instrument"));
      MarketLiquidityPolicyV1 policy =
          new MarketLiquidityPolicyV1(
              RatePpm.ofUnitInterval(
                  requiredLong(liquidity.get("dailyLiquidityRatePpm"), "dailyLiquidityRatePpm")),
              RatePpm.ofUnitInterval(
                  requiredLong(liquidity.get("totalSpreadRatePpm"), "totalSpreadRatePpm")),
              requiredLong(liquidity.get("maximumDailyVolumeUnits"), "maximumDailyVolumeUnits"));
      return new NpcEquityBootstrapPlanV1.SelectionV1(
          instrument,
          Price.ofRaw(requiredLong(selection.get("referencePriceRaw"), "referencePriceRaw")),
          requiredLong(selection.get("sharesOutstandingUnits"), "sharesOutstandingUnits"),
          policy,
          requiredBoolean(selection.get("fundamentalPriceAvailable"), "fundamentalPriceAvailable"),
          requireText(selection.get("companyEvidenceHash"), "companyEvidenceHash"),
          requireText(selection.get("valuationEvidenceHash"), "valuationEvidenceHash"),
          requireText(selection.get("selectionHash"), "selectionHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("NPC bootstrap selection violates DTO contract", failure);
    }
  }

  private static NpcEquityBootstrapValuationPolicyV1 parseValuationPolicy(
      Map<String, Object> policy) {
    requireExactFields(policy, VALUATION_POLICY_FIELDS, "valuationPolicy");
    try {
      return new NpcEquityBootstrapValuationPolicyV1(
          requireText(policy.get("policyVersion"), "policyVersion"),
          requiredLong(policy.get("minimumMarketCapCredits"), "minimumMarketCapCredits"),
          requiredLong(policy.get("maximumMarketCapCredits"), "maximumMarketCapCredits"),
          requireText(policy.get("policyHash"), "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "NPC bootstrap valuation policy violates DTO contract", failure);
    }
  }

  private static NpcEquityBootstrapLifecyclePolicyV1 parseLifecyclePolicy(
      Map<String, Object> policy) {
    requireExactFields(policy, LIFECYCLE_POLICY_FIELDS, "lifecyclePolicy");
    try {
      return new NpcEquityBootstrapLifecyclePolicyV1(
          requiredInt(policy.get("schemaVersion"), "schemaVersion"),
          requiredInt(policy.get("canonicalEncodingVersion"), "canonicalEncodingVersion"),
          requireText(policy.get("policyVersion"), "policyVersion"),
          requiredInt(
              policy.get("companyListingMinCompleteScans"), "companyListingMinCompleteScans"),
          requiredLong(
              policy.get("companyListingMinEconomicFlowProxy"),
              "companyListingMinEconomicFlowProxy"),
          requiredLong(policy.get("companyListingMinAssetProxy"), "companyListingMinAssetProxy"),
          requiredLong(
              policy.get("companyListingMinSectorCoveragePpm"),
              "companyListingMinSectorCoveragePpm"),
          requiredBoolean(
              policy.get("independentMarketSplitEnabled"), "independentMarketSplitEnabled"),
          requiredInt(
              policy.get("independentMarketSplitMinMarketCount"),
              "independentMarketSplitMinMarketCount"),
          requiredLong(
              policy.get("independentMarketSplitMinCoveragePpm"),
              "independentMarketSplitMinCoveragePpm"),
          requiredLong(
              policy.get("independentMarketSplitMinEconomicFlowProxy"),
              "independentMarketSplitMinEconomicFlowProxy"),
          requiredLong(
              policy.get("independentMarketSplitMinAssetProxy"),
              "independentMarketSplitMinAssetProxy"),
          requiredInt(
              policy.get("tombstoneConsecutiveCompleteMissingScans"),
              "tombstoneConsecutiveCompleteMissingScans"),
          requiredInt(
              policy.get("ownershipResolutionStableScans"), "ownershipResolutionStableScans"),
          requiredInt(
              policy.get("rebirthConsecutiveCompleteScans"), "rebirthConsecutiveCompleteScans"),
          requiredInt(policy.get("partialHistoryMinValidScans"), "partialHistoryMinValidScans"),
          requiredInt(policy.get("matureHistoryMinValidScans"), "matureHistoryMinValidScans"),
          requiredInt(policy.get("staleAfterGameDays"), "staleAfterGameDays"),
          requiredLong(
              policy.get("suspensionCoverageThresholdPpm"), "suspensionCoverageThresholdPpm"),
          requiredLong(
              policy.get("delistReviewCoverageThresholdPpm"), "delistReviewCoverageThresholdPpm"),
          requiredInt(
              policy.get("delistReviewConsecutiveCompleteScans"),
              "delistReviewConsecutiveCompleteScans"),
          requireText(policy.get("policyHash"), "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "NPC bootstrap lifecycle policy violates DTO contract", failure);
    }
  }

  private static FallbackSourceV1 parseFallbackSource(Map<String, Object> source) {
    requireExactFields(source, FALLBACK_SOURCE_FIELDS, "fallbackSource");
    try {
      return new FallbackSourceV1(
          requireText(source.get("marketId"), "marketId"),
          requireText(source.get("sourceEvidenceHash"), "sourceEvidenceHash"),
          requiredBoolean(source.get("playerOwned"), "playerOwned"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "NPC bootstrap fallback source violates DTO contract", failure);
    }
  }

  private static Map<String, Object> castMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " must be an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) value;
    return map;
  }

  private static void requireExactFields(
      Map<String, Object> value, Set<String> expected, String label) {
    if (!value.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(label + " must be a non-empty string");
    }
    return (String) value;
  }

  private static long requiredLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requiredInt(Object value, String label) {
    long parsed = requiredLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside int range");
    }
    return (int) parsed;
  }

  private static boolean requiredBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static String nullableDiagnostic(Object value) {
    if (value == null) {
      return null;
    }
    return requireText(value, "diagnosticCode");
  }

  private static String requireDiagnostic(String diagnostic) {
    if (diagnostic == null) {
      throw new IllegalStateException("INVALID_INPUT requires diagnosticCode");
    }
    return diagnostic;
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }

  /** 成功计划响应。 */
  public static final class PlanResultV1 {
    private final NpcEquityBootstrapPlanV1 plan;
    private final List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets;
    private final NpcEquityBootstrapValuationPolicyV1 valuationPolicy;
    private final NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy;

    PlanResultV1(
        NpcEquityBootstrapPlanV1 plan,
        List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets,
        NpcEquityBootstrapValuationPolicyV1 valuationPolicy,
        NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy) {
      this.plan = Objects.requireNonNull(plan, "plan");
      this.bootstrapMarkets =
          Collections.unmodifiableList(
              new ArrayList<NpcEquityBootstrapPlanV1.SelectionV1>(
                  Objects.requireNonNull(bootstrapMarkets, "bootstrapMarkets")));
      this.valuationPolicy = Objects.requireNonNull(valuationPolicy, "valuationPolicy");
      this.lifecyclePolicy = Objects.requireNonNull(lifecyclePolicy, "lifecyclePolicy");
    }

    public NpcEquityBootstrapPlanV1 plan() {
      return plan;
    }

    /** 返回 Rust 按冻结范围截取、按工具身份排序并使用 host 每手股数的市场列表。 */
    public List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets() {
      return bootstrapMarkets;
    }

    public NpcEquityBootstrapValuationPolicyV1 valuationPolicy() {
      return valuationPolicy;
    }

    public NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy() {
      return lifecyclePolicy;
    }
  }

  /** 成功 fallback 响应。 */
  public static final class FallbackResultV1 {
    private final NpcEquityBootstrapPlanV1 plan;
    private final List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets;
    private final FallbackSourceV1 source;
    private final NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy;

    FallbackResultV1(
        NpcEquityBootstrapPlanV1 plan,
        List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets,
        FallbackSourceV1 source,
        NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy) {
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

    /** 返回 Rust 生成的单一 host 市场视图。 */
    public List<NpcEquityBootstrapPlanV1.SelectionV1> bootstrapMarkets() {
      return bootstrapMarkets;
    }

    public FallbackSourceV1 source() {
      return source;
    }

    public NpcEquityBootstrapLifecyclePolicyV1 lifecyclePolicy() {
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
