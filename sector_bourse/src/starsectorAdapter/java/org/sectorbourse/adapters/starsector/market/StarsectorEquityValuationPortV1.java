/*
 * 职责：把股权估值与 bootstrap 证据哈希请求转发给无状态 Rust ABI105，并严格解析闭合结果。
 * 边界：只序列化原始事实、校验协议字段和映射摘要，不计算估值、相对混合、生命周期、置信度或哈希。
 * 失败语义：畸形协议、非法枚举、哈希或价格闭合失败全部 fail closed，不回退到 Java 算法。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationEvaluationV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationEvidenceRequestV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationRequestV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.RelativeEvidenceV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;

/** 基本面股权估值与 bootstrap 证据摘要的 Starsector Rust ABI105 端口。 */
public final class StarsectorEquityValuationPortV1
    implements NpcEquityBootstrapPlanner.EquityValuationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> EVALUATE_RESPONSE_FIELDS =
      fields("schemaVersion", "status", "candidate", "diagnosticCode");
  private static final Set<String> CANDIDATE_FIELDS =
      fields(
          "schemaVersion",
          "canonicalEncodingVersion",
          "companyId",
          "generation",
          "instrumentId",
          "inputHash",
          "projectionHash",
          "lifecycleStateHash",
          "policyHash",
          "status",
          "quality",
          "confidencePpm",
          "fairValueRange",
          "markPriceRaw",
          "components",
          "reasonCodes",
          "candidateHash");
  private static final Set<String> RANGE_FIELDS = fields("lowRaw", "baseRaw", "highRaw");
  private static final Set<String> COMPONENT_FIELDS =
      fields(
          "kind",
          "configuredWeightPpm",
          "normalizedWeightPpm",
          "appliedMultiplePpm",
          "valueRange",
          "componentHash");
  private static final Set<String> HASH_RESPONSE_FIELDS =
      fields("schemaVersion", "status", "valuationEvidenceHash", "diagnosticCode");
  private static final Set<String> CANDIDATE_STATUSES =
      fields("QUOTE_CANDIDATE", "MARK_ONLY", "INSUFFICIENT_DATA");
  private static final Set<String> QUALITIES = fields("HIGH", "MEDIUM", "LOW", "INSUFFICIENT");
  private static final Set<String> METHOD_KINDS =
      fields("OPERATING_CASH_FLOW", "REVENUE", "BOOK_VALUE");
  private static final Set<String> REASON_CODES =
      fields(
          "OPERATING_CASH_FLOW_AVAILABLE",
          "INCOME_COVERAGE_PARTIAL",
          "UPKEEP_COVERAGE_PARTIAL",
          "OPERATING_CASH_FLOW_NON_POSITIVE",
          "REVENUE_AVAILABLE",
          "REVENUE_UNAVAILABLE",
          "REVENUE_NON_POSITIVE",
          "BOOK_VALUE_AVAILABLE",
          "BALANCE_SHEET_UNAVAILABLE",
          "BOOK_VALUE_NON_POSITIVE",
          "RELATIVE_SECTOR_APPLIED",
          "RELATIVE_INDEX_APPLIED",
          "RELATIVE_SAMPLE_INSUFFICIENT",
          "RELATIVE_MULTIPLE_CLAMPED",
          "LIFECYCLE_NOT_LISTED",
          "LIFECYCLE_INSTRUMENT_NOT_ACTIVE",
          "INSTRUMENT_SPEC_NOT_ACTIVE",
          "LIFECYCLE_MARKET_NOT_PRESENT",
          "LIFECYCLE_OBSERVATION_NOT_VALID",
          "LIFECYCLE_HISTORY_NOT_MATURE",
          "LIFECYCLE_OWNERSHIP_REVIEW",
          "LIFECYCLE_BLOCKERS_PRESENT",
          "DISRUPTION_PRESENT",
          "DISRUPTION_COVERAGE_PARTIAL",
          "FIXED_POINT_OVERFLOW",
          "PRICE_OUT_OF_RANGE",
          "NO_USABLE_VALUATION_METHOD");

  /** 生产单例。 */
  public static final StarsectorEquityValuationPortV1 INSTANCE =
      new StarsectorEquityValuationPortV1(SectorBourseNativeBridge::evaluateEquityValuation);

  private final UnaryOperator<String> nativeCall;

  /** 使用显式原生调用函数创建端口，供离线协议测试使用。 */
  StarsectorEquityValuationPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public EquityValuationEvaluationV1 evaluate(EquityValuationRequestV1 request) {
    String response = invoke(nativeCall, evaluateRequest(request));
    return parseEvaluationResponse(response);
  }

  @Override
  public String valuationEvidenceHash(EquityValuationEvidenceRequestV1 request) {
    String response = invoke(nativeCall, evidenceRequest(request));
    return parseEvidenceHashResponse(response);
  }

  static String evaluateRequest(EquityValuationRequestV1 request) {
    Objects.requireNonNull(request, "request");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "EVALUATE");
    root.put("policy", null);
    root.put("input", inputMap(request));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String evidenceRequest(EquityValuationEvidenceRequestV1 request) {
    Objects.requireNonNull(request, "request");
    EquityValuationEvaluationV1 candidate = request.candidate();
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "HASH_BOOTSTRAP_EVIDENCE");
    root.put("projectionHash", candidate.projectionHash());
    root.put("lifecycleStateHash", candidate.lifecycleStateHash());
    root.put("inputHash", candidate.inputHash());
    root.put("candidateStatus", candidate.status());
    root.put("candidateQuality", candidate.quality());
    root.put("candidateHash", candidate.candidateHash());
    root.put("referencePriceRaw", Long.valueOf(request.referencePriceRaw()));
    root.put("marketCapCredits", nullableLong(request.marketCapCredits()));
    root.put("bootstrapPolicyHash", request.bootstrapPolicyHash());
    root.put("fundamentalPriceAvailable", Boolean.valueOf(request.fundamentalPriceAvailable()));
    Map<String, Object> repricing = new LinkedHashMap<String, Object>();
    repricing.put("applied", Boolean.valueOf(request.repricingApplied()));
    repricing.put(
        "policyVersion",
        request.repricingPolicyVersion().isPresent()
            ? request.repricingPolicyVersion().get()
            : null);
    repricing.put("deductionCredits", nullableLong(request.repricingDeductionCredits()));
    repricing.put("flooredAtMinimum", Boolean.valueOf(request.repricingFlooredAtMinimum()));
    root.put("repricing", repricing);
    root.put(
        "disruption",
        request.disruption().isPresent() ? disruptionMap(request.disruption().get()) : null);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static EquityValuationEvaluationV1 parseEvaluationResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("equity valuation response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("equity valuation response is not strict JSON", failure);
    }
    if (!root.keySet().equals(EVALUATE_RESPONSE_FIELDS)) {
      throw new IllegalStateException("equity valuation response fields are not canonical");
    }
    requireSchema(root);
    Object status = root.get("status");
    Object candidateValue = root.get("candidate");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (candidateValue != null) {
        throw new IllegalStateException("equity valuation failure payload is not closed");
      }
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"EVALUATED".equals(status) || diagnostic != null || !(candidateValue instanceof Map)) {
      throw new IllegalStateException("equity valuation success payload is not closed");
    }
    return parseCandidate((Map<?, ?>) candidateValue);
  }

  static String parseEvidenceHashResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("equity valuation evidence response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "equity valuation evidence response is not strict JSON", failure);
    }
    if (!root.keySet().equals(HASH_RESPONSE_FIELDS)) {
      throw new IllegalStateException(
          "equity valuation evidence response fields are not canonical");
    }
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object hash = root.get("valuationEvidenceHash");
    if ("INVALID_INPUT".equals(status)) {
      if (hash != null) {
        throw new IllegalStateException("equity valuation evidence failure payload is not closed");
      }
      throw new IllegalArgumentException(requireDiagnostic(diagnostic));
    }
    if (!"HASHED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("equity valuation evidence success payload is not closed");
    }
    return requireSha256(hash, "valuationEvidenceHash");
  }

  private static Map<String, Object> inputMap(EquityValuationRequestV1 request) {
    Map<String, Object> input = new LinkedHashMap<String, Object>();
    input.put("projection", projectionMap(request.projection()));
    List<Map<String, Object>> observations =
        new ArrayList<Map<String, Object>>(request.observations().size());
    for (CompanyMarketObservationV1 observation : request.observations()) {
      observations.add(observationMap(observation));
    }
    input.put("observations", observations);
    input.put("lifecyclePolicy", lifecyclePolicyMap(request.lifecyclePolicy()));
    input.put("listingGameDay", Long.valueOf(request.listingGameDay()));
    input.put("sharesOutstandingUnits", Long.valueOf(request.sharesOutstandingUnits()));
    input.put("totalAssetsMinorUnits", nullableLong(request.totalAssetsMinorUnits()));
    input.put("totalLiabilitiesMinorUnits", nullableLong(request.totalLiabilitiesMinorUnits()));
    input.put(
        "relativeContext",
        request.relativeContext().isPresent()
            ? relativeContextMap(request.relativeContext().get())
            : null);
    return input;
  }

  private static Map<String, Object> projectionMap(EconomyCompanyProjectionV1 projection) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("company", companyMap(projection.company()));
    encoded.put("projectionHash", projection.projectionHash());
    Map<String, Object> instrument = new LinkedHashMap<String, Object>();
    instrument.put("instrumentId", projection.instrument().instrumentSpec().instrumentId());
    instrument.put("kind", projection.instrument().instrumentSpec().kind().name());
    instrument.put("status", projection.instrument().instrumentSpec().status().name());
    instrument.put(
        "tickSizeRaw", Long.valueOf(projection.instrument().instrumentSpec().tickSize().raw()));
    encoded.put("instrument", instrument);
    encoded.put("income", metricMap(projection.income()));
    encoded.put("upkeep", metricMap(projection.upkeep()));
    encoded.put("disruption", metricMap(projection.disruption()));
    return encoded;
  }

  private static Map<String, Object> companyMap(CompanyIdentityV1 company) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("companyId", company.companyId());
    encoded.put("aggregationKind", company.aggregationKind().name());
    encoded.put("factionId", company.factionId());
    encoded.put("normalizedSector", company.normalizedSector());
    encoded.put(
        "independentMarketId",
        company.independentMarketId().isPresent() ? company.independentMarketId().get() : null);
    encoded.put("generation", Long.valueOf(company.generation()));
    encoded.put("displayNameKey", company.displayNameKey());
    Map<String, Object> origin = null;
    if (company.catalogOrigin().isPresent()) {
      CompanyCatalogOriginV1 value = company.catalogOrigin().get();
      origin = new LinkedHashMap<String, Object>();
      origin.put("sourceModId", value.sourceModId());
      origin.put("factionId", value.factionId());
      origin.put("categoryId", value.categoryId());
      origin.put("profileId", value.profileId());
    }
    encoded.put("catalogOrigin", origin);
    return encoded;
  }

  private static Map<String, Object> metricMap(EconomyMetricAggregateV1 metric) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("knownSumMinorUnits", Long.valueOf(metric.knownSumMinorUnits()));
    encoded.put("sourceCount", Integer.valueOf(metric.sourceCount()));
    encoded.put("presentSourceCount", Integer.valueOf(metric.presentSourceCount()));
    return encoded;
  }

  private static Map<String, Object> observationMap(CompanyMarketObservationV1 observation) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("marketId", observation.marketId());
    encoded.put("marketInstanceId", observation.marketInstanceId());
    encoded.put("marketFingerprintHash", observation.marketFingerprintHash());
    encoded.put(
        "ownerFactionId",
        observation.ownerFactionId().isPresent() ? observation.ownerFactionId().get() : null);
    encoded.put("ownership", observation.ownership().name());
    encoded.put("visibility", observation.visibility().name());
    encoded.put("normalizedSector", observation.normalizedSector());
    encoded.put("sectorClassified", Boolean.valueOf(observation.sectorClassified()));
    encoded.put("coveragePpm", Long.valueOf(observation.coverage().ppm()));
    encoded.put("economicFlowProxy", Long.valueOf(observation.economicFlowProxy()));
    encoded.put("assetProxy", Long.valueOf(observation.assetProxy()));
    encoded.put("readable", Boolean.valueOf(observation.readable()));
    encoded.put("activeEconomy", Boolean.valueOf(observation.activeEconomy()));
    encoded.put("marketGeneration", Long.valueOf(observation.marketGeneration()));
    encoded.put("replacementEvidence", Boolean.valueOf(observation.replacementEvidence()));
    return encoded;
  }

  private static Map<String, Object> lifecyclePolicyMap(CompanyLifecyclePolicyV1 policy) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("schemaVersion", Integer.valueOf(policy.schemaVersion()));
    encoded.put("canonicalEncodingVersion", Integer.valueOf(policy.canonicalEncodingVersion()));
    encoded.put("policyVersion", policy.policyVersion());
    encoded.put(
        "companyListingMinCompleteScans", Integer.valueOf(policy.companyListingMinCompleteScans()));
    encoded.put(
        "companyListingMinEconomicFlowProxy",
        Long.valueOf(policy.companyListingMinEconomicFlowProxy()));
    encoded.put("companyListingMinAssetProxy", Long.valueOf(policy.companyListingMinAssetProxy()));
    encoded.put(
        "companyListingMinSectorCoveragePpm",
        Long.valueOf(policy.companyListingMinSectorCoverage().ppm()));
    encoded.put(
        "independentMarketSplitEnabled", Boolean.valueOf(policy.independentMarketSplitEnabled()));
    encoded.put(
        "independentMarketSplitMinMarketCount",
        Integer.valueOf(policy.independentMarketSplitMinMarketCount()));
    encoded.put(
        "independentMarketSplitMinCoveragePpm",
        Long.valueOf(policy.independentMarketSplitMinCoverage().ppm()));
    encoded.put(
        "independentMarketSplitMinEconomicFlowProxy",
        Long.valueOf(policy.independentMarketSplitMinEconomicFlowProxy()));
    encoded.put(
        "independentMarketSplitMinAssetProxy",
        Long.valueOf(policy.independentMarketSplitMinAssetProxy()));
    encoded.put(
        "tombstoneConsecutiveCompleteMissingScans",
        Integer.valueOf(policy.tombstoneConsecutiveCompleteMissingScans()));
    encoded.put(
        "ownershipResolutionStableScans", Integer.valueOf(policy.ownershipResolutionStableScans()));
    encoded.put(
        "rebirthConsecutiveCompleteScans",
        Integer.valueOf(policy.rebirthConsecutiveCompleteScans()));
    encoded.put(
        "partialHistoryMinValidScans", Integer.valueOf(policy.partialHistoryMinValidScans()));
    encoded.put("matureHistoryMinValidScans", Integer.valueOf(policy.matureHistoryMinValidScans()));
    encoded.put("staleAfterGameDays", Integer.valueOf(policy.staleAfterGameDays()));
    encoded.put(
        "suspensionCoverageThresholdPpm", Long.valueOf(policy.suspensionCoverageThreshold().ppm()));
    encoded.put(
        "delistReviewCoverageThresholdPpm",
        Long.valueOf(policy.delistReviewCoverageThreshold().ppm()));
    encoded.put(
        "delistReviewConsecutiveCompleteScans",
        Integer.valueOf(policy.delistReviewConsecutiveCompleteScans()));
    return encoded;
  }

  private static Map<String, Object> relativeContextMap(RelativeEvidenceV1 relative) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("sectorTrailingPePpm", nullableLong(relative.sectorTrailingPePpm()));
    encoded.put("sectorSampleCount", Integer.valueOf(relative.sectorSampleCount()));
    encoded.put("indexTrailingPePpm", nullableLong(relative.indexTrailingPePpm()));
    encoded.put("indexSampleCount", Integer.valueOf(relative.indexSampleCount()));
    return encoded;
  }

  private static Map<String, Object> disruptionMap(IndustryDisruptionProjectionV1 projection) {
    Map<String, Object> encoded = new LinkedHashMap<String, Object>();
    encoded.put("policyVersion", projection.policyVersion());
    List<Map<String, Object>> facilities =
        new ArrayList<Map<String, Object>>(projection.facilities().size());
    for (IndustryDisruptionProjectionV1.FacilityValuationV1 facility : projection.facilities()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("facilityId", facility.facilityId());
      item.put("monthlyIncomeMinorUnits", nullableLong(facility.monthlyIncomeMinorUnits()));
      item.put(
          "effectiveRemainingDisruptedDaysMilli",
          nullableLong(facility.effectiveRemainingDisruptedDaysMilli()));
      item.put(
          "currentRemainingLostIncomeMinorUnits",
          nullableLong(facility.currentRemainingLostIncomeMinorUnits()));
      item.put(
          "sixtyDayIncomeLossMinorUnits", nullableLong(facility.sixtyDayIncomeLossMinorUnits()));
      item.put(
          "oneHundredTwentyDayIncomeLossMinorUnits",
          nullableLong(facility.oneHundredTwentyDayIncomeLossMinorUnits()));
      item.put("permanentDamageMinorUnits", nullableLong(facility.permanentDamageMinorUnits()));
      item.put("restartCostMinorUnits", nullableLong(facility.restartCostMinorUnits()));
      List<String> reasons = new ArrayList<String>(facility.reasons().size());
      for (IndustryDisruptionProjectionV1.FacilityValuationV1.ReasonV1 reason :
          facility.reasons()) {
        reasons.add(reason.name());
      }
      item.put("reasons", reasons);
      facilities.add(item);
    }
    encoded.put("facilities", facilities);
    return encoded;
  }

  private static EquityValuationEvaluationV1 parseCandidate(Map<?, ?> candidate) {
    if (!candidate.keySet().equals(CANDIDATE_FIELDS)) {
      throw new IllegalStateException("equity valuation candidate fields are not canonical");
    }
    requireLongValue(candidate, "schemaVersion", SCHEMA_VERSION);
    requireLongValue(candidate, "canonicalEncodingVersion", SCHEMA_VERSION);
    requireText(candidate, "companyId");
    long generation = requireLong(candidate, "generation");
    if (generation < 0L) {
      throw new IllegalStateException("equity valuation generation is negative");
    }
    requireText(candidate, "instrumentId");
    String inputHash = requireSha256(candidate.get("inputHash"), "inputHash");
    String projectionHash = requireSha256(candidate.get("projectionHash"), "projectionHash");
    String lifecycleStateHash =
        requireSha256(candidate.get("lifecycleStateHash"), "lifecycleStateHash");
    String policyHash = requireSha256(candidate.get("policyHash"), "policyHash");
    String status = requireEnum(candidate.get("status"), CANDIDATE_STATUSES, "candidate status");
    String quality = requireEnum(candidate.get("quality"), QUALITIES, "candidate quality");
    long confidence = requireLong(candidate, "confidencePpm");
    if (confidence < 0L || confidence > 1_000_000L) {
      throw new IllegalStateException("equity valuation confidence is outside unit interval");
    }
    Long markRaw = nullableLongValue(candidate.get("markPriceRaw"), "markPriceRaw");
    Object rangeValue = candidate.get("fairValueRange");
    Map<?, ?> range = null;
    if (rangeValue != null) {
      if (!(rangeValue instanceof Map)) {
        throw new IllegalStateException("equity valuation range is invalid");
      }
      range = (Map<?, ?>) rangeValue;
      parseRange(range, "fairValueRange");
    }
    Object componentsValue = candidate.get("components");
    if (!(componentsValue instanceof List)) {
      throw new IllegalStateException("equity valuation components are invalid");
    }
    List<?> components = (List<?>) componentsValue;
    for (Object component : components) {
      if (!(component instanceof Map)) {
        throw new IllegalStateException("equity valuation component is invalid");
      }
      parseComponent((Map<?, ?>) component);
    }
    Object reasonsValue = candidate.get("reasonCodes");
    if (!(reasonsValue instanceof List)) {
      throw new IllegalStateException("equity valuation reason codes are invalid");
    }
    List<?> reasons = (List<?>) reasonsValue;
    for (Object reason : reasons) {
      requireEnum(reason, REASON_CODES, "equity valuation reason code");
    }
    String candidateHash = requireSha256(candidate.get("candidateHash"), "candidateHash");
    if (markRaw == null) {
      if (range != null || !components.isEmpty()) {
        throw new IllegalStateException("unavailable valuation candidate contains value evidence");
      }
    } else {
      if (range == null || components.isEmpty()) {
        throw new IllegalStateException("priced valuation candidate is incomplete");
      }
      long low = requireLong(range, "lowRaw");
      long high = requireLong(range, "highRaw");
      if (markRaw.longValue() < low || markRaw.longValue() > high) {
        throw new IllegalStateException("valuation mark is outside fair-value range");
      }
    }
    return new EquityValuationEvaluationV1(
        inputHash,
        projectionHash,
        lifecycleStateHash,
        policyHash,
        status,
        quality,
        candidateHash,
        markRaw != null);
  }

  private static Map<String, Object> parseRange(Map<?, ?> range, String field) {
    if (!range.keySet().equals(RANGE_FIELDS)) {
      throw new IllegalStateException("equity valuation " + field + " fields are not canonical");
    }
    long low = requireLong(range, "lowRaw");
    long base = requireLong(range, "baseRaw");
    long high = requireLong(range, "highRaw");
    if (low <= 0L || low > base || base > high) {
      throw new IllegalStateException("equity valuation " + field + " is not ordered positive");
    }
    Map<String, Object> checked = new LinkedHashMap<String, Object>();
    checked.put("lowRaw", Long.valueOf(low));
    checked.put("baseRaw", Long.valueOf(base));
    checked.put("highRaw", Long.valueOf(high));
    return checked;
  }

  private static void parseComponent(Map<?, ?> component) {
    if (!component.keySet().equals(COMPONENT_FIELDS)) {
      throw new IllegalStateException("equity valuation component fields are not canonical");
    }
    requireEnum(component.get("kind"), METHOD_KINDS, "valuation method kind");
    if (requireLong(component, "configuredWeightPpm") <= 0L
        || requireLong(component, "normalizedWeightPpm") <= 0L
        || requireLong(component, "appliedMultiplePpm") <= 0L) {
      throw new IllegalStateException("equity valuation component weights or multiple are invalid");
    }
    Object rangeValue = component.get("valueRange");
    if (!(rangeValue instanceof Map)) {
      throw new IllegalStateException("equity valuation component range is invalid");
    }
    parseRange((Map<?, ?>) rangeValue, "component.valueRange");
    requireSha256(component.get("componentHash"), "componentHash");
  }

  private static void requireSchema(Map<String, Object> root) {
    requireLongValue(root, "schemaVersion", SCHEMA_VERSION);
  }

  private static String requireDiagnostic(Object diagnostic) {
    if (!(diagnostic instanceof String) || ((String) diagnostic).trim().isEmpty()) {
      throw new IllegalStateException("INVALID_INPUT requires diagnosticCode");
    }
    return (String) diagnostic;
  }

  private static String requireText(Map<?, ?> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException(field + " must be a non-empty string");
    }
    return (String) value;
  }

  private static String requireEnum(Object value, Set<String> allowed, String label) {
    if (!(value instanceof String) || !allowed.contains(value)) {
      throw new IllegalStateException(label + " is unknown");
    }
    return (String) value;
  }

  private static String requireSha256(Object value, String field) {
    if (!(value instanceof String) || !((String) value).matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(field + " must be a lower-case SHA-256");
    }
    return (String) value;
  }

  private static long requireLong(Map<?, ?> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException(field + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static void requireLongValue(Map<?, ?> root, String field, long expected) {
    if (requireLong(root, field) != expected) {
      throw new IllegalStateException(field + " is unsupported");
    }
  }

  private static Long nullableLongValue(Object value, String field) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof Long)) {
      throw new IllegalStateException(field + " must be an integer or null");
    }
    return (Long) value;
  }

  private static Long nullableLong(OptionalLong value) {
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static String invoke(UnaryOperator<String> call, String request) {
    try {
      return call.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("equity valuation native call failed", failure);
    }
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
