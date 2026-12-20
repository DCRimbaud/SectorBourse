/*
 * 职责：把停产现金流暴露与差分重估请求转发给无状态 Rust ABI106，并严格解析闭合结果。
 * 边界：只映射不可变字段、枚举与协议形状；不计算期限损失、覆盖汇总、差分或重估金额。
 * 失败语义：畸形协议、未知字段、非法枚举或 Rust 拒绝全部 fail closed，不回退到 Java 算法。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1.IndustryDisruptionValuationPortV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1.ReasonV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1.FacilityDeltaV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;

/** 停产现金流暴露与差分重估的 Starsector Rust ABI106 端口。 */
public final class StarsectorIndustryDisruptionValuationPortV1
    implements IndustryDisruptionValuationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields(
          "schemaVersion", "status", "projection", "revaluation", "projections", "diagnosticCode");
  private static final Set<String> PROJECTION_FIELDS =
      fields(
          "policyVersion",
          "facilities",
          "knownCurrentRemainingLossMinorUnits",
          "knownOneDayIncomeLossMinorUnits",
          "knownSixtyDayIncomeLossMinorUnits",
          "knownOneHundredTwentyDayIncomeLossMinorUnits",
          "knownPermanentDamageMinorUnits",
          "knownRestartCostMinorUnits",
          "knownTotalExposureMinorUnits",
          "completeFacilityCount",
          "allCurrentRemainingLossKnown",
          "allScenariosKnown",
          "allPermanentDamageKnown",
          "allRestartCostKnown",
          "fullyComplete");
  private static final Set<String> FACILITY_VALUATION_FIELDS =
      fields(
          "facilityId",
          "monthlyIncomeMinorUnits",
          "effectiveRemainingDisruptedDaysMilli",
          "currentRemainingLostIncomeMinorUnits",
          "oneDayIncomeLossMinorUnits",
          "sixtyDayIncomeLossMinorUnits",
          "oneHundredTwentyDayIncomeLossMinorUnits",
          "permanentDamageMinorUnits",
          "restartCostMinorUnits",
          "reasons");
  private static final Set<String> REVALUATION_FIELDS =
      fields(
          "elapsedDays",
          "facilities",
          "matchedFacilityCount",
          "addedFacilityCount",
          "removedFacilityCount",
          "completeFacilityCount",
          "knownExpectedRemainingLossMinorUnits",
          "knownRemainingLossDeltaMinorUnits",
          "knownPermanentDamageDeltaMinorUnits",
          "knownRestartCostDeltaMinorUnits",
          "knownTotalDeltaMinorUnits",
          "fullyComplete",
          "duplicateStable");
  private static final Set<String> FACILITY_DELTA_FIELDS =
      fields(
          "facilityId",
          "kind",
          "expectedRemainingDisruptedDaysMilli",
          "remainingDisruptedDaysDeltaMilli",
          "expectedRemainingLossMinorUnits",
          "remainingLossDeltaMinorUnits",
          "permanentDamageDeltaMinorUnits",
          "restartCostDeltaMinorUnits",
          "totalDeltaMinorUnits",
          "incomeBasisChanged",
          "duplicateStable",
          "reasons");
  private static final Set<String> COMPANY_PROJECTION_FIELDS = fields("instrumentId", "projection");
  private static final Set<String> DELTA_KINDS = fields("MATCHED", "ADDED", "REMOVED");
  private static final Set<String> DELTA_REASONS =
      fields(
          "PREVIOUS_INCOME_MISSING",
          "CURRENT_INCOME_MISSING",
          "PREVIOUS_DURATION_MISSING",
          "CURRENT_DURATION_MISSING",
          "PREVIOUS_PERMANENT_DAMAGE_MISSING",
          "CURRENT_PERMANENT_DAMAGE_MISSING",
          "PREVIOUS_RESTART_COST_MISSING",
          "CURRENT_RESTART_COST_MISSING",
          "INCOME_BASIS_CHANGED",
          "REMOVED_FACILITY");

  /** 生产单例。 */
  public static final StarsectorIndustryDisruptionValuationPortV1 INSTANCE =
      new StarsectorIndustryDisruptionValuationPortV1(
          SectorBourseNativeBridge::evaluateIndustryDisruptionValuation);

  private final UnaryOperator<String> nativeCall;

  /** 使用显式原生调用函数创建端口，供离线协议测试使用。 */
  StarsectorIndustryDisruptionValuationPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public IndustryDisruptionProjectionV1 project(
      List<IndustryDisruptionFacilityEvidenceV1> evidence) {
    return projectFromObservationsInternal(projectRequest(evidence), this.nativeCall);
  }

  @Override
  public IndustryDisruptionProjectionV1 projectFromObservations(
      List<EconomyIndustryObservationV1> observations) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PROJECT_FROM_OBSERVATIONS");
    root.put("observations", observationsMap(observations));
    return projectFromObservationsInternal(request(root), this.nativeCall);
  }

  @Override
  public IndustryDisruptionProjectionV1 projectForCompany(
      EconomyCompanyProjectionV1 projection, EconomySectorClassificationBatchV1 classifications) {
    Objects.requireNonNull(projection, "projection");
    Objects.requireNonNull(classifications, "classifications");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PROJECT_FOR_COMPANY");
    root.put("sourceClassificationHashes", projection.sourceClassificationHashes());
    root.put("classifications", classificationsMap(classifications));
    return projectFromObservationsInternal(request(root), this.nativeCall);
  }

  @Override
  public Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
      EconomyCompanyProjectionBatchV1 projections,
      EconomySectorClassificationBatchV1 classifications) {
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(classifications, "classifications");
    List<Map<String, Object>> encodedProjections =
        new ArrayList<Map<String, Object>>(projections.companies().size());
    for (EconomyCompanyProjectionV1 projection : projections.companies()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("instrumentId", projection.instrument().instrumentSpec().instrumentId());
      item.put("sourceClassificationHashes", projection.sourceClassificationHashes());
      encodedProjections.add(item);
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PROJECT_FOR_COMPANIES");
    root.put("projections", encodedProjections);
    root.put("classifications", classificationsMap(classifications));
    return parseCompaniesResponse(invoke(this.nativeCall, request(root)));
  }

  @Override
  public IndustryDisruptionRevaluationV1 revalue(
      IndustryDisruptionProjectionV1 previous,
      IndustryDisruptionProjectionV1 current,
      long elapsedDays) {
    Objects.requireNonNull(previous, "previous");
    Objects.requireNonNull(current, "current");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "REVALUE");
    root.put("previous", projectionInputMap(previous));
    root.put("current", projectionInputMap(current));
    root.put("elapsedDays", Long.valueOf(elapsedDays));
    return parseRevaluationResponse(invoke(this.nativeCall, request(root)));
  }

  private static IndustryDisruptionProjectionV1 projectFromObservationsInternal(
      String request, UnaryOperator<String> nativeCall) {
    return parseProjectionResponse(invoke(nativeCall, request));
  }

  static String projectRequest(List<IndustryDisruptionFacilityEvidenceV1> evidence) {
    Objects.requireNonNull(evidence, "evidence");
    List<Map<String, Object>> encodedEvidence = new ArrayList<Map<String, Object>>(evidence.size());
    for (IndustryDisruptionFacilityEvidenceV1 facility : evidence) {
      Objects.requireNonNull(facility, "facility");
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("facilityId", facility.facilityId());
      item.put("monthlyIncomeMinorUnits", nullableLong(facility.monthlyIncomeMinorUnits()));
      item.put("remainingDisruptedDaysMilli", nullableLong(facility.remainingDisruptedDaysMilli()));
      item.put("permanentDamageMinorUnits", nullableLong(facility.permanentDamageMinorUnits()));
      item.put("restartCostMinorUnits", nullableLong(facility.restartCostMinorUnits()));
      item.put("functional", Boolean.valueOf(facility.functional()));
      item.put("disrupted", Boolean.valueOf(facility.disrupted()));
      encodedEvidence.add(item);
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PROJECT");
    root.put("evidence", encodedEvidence);
    return request(root);
  }

  static IndustryDisruptionProjectionV1 parseProjectionResponse(String response) {
    Map<String, Object> root = parseEnvelope(response);
    rejectInvalid(root);
    if (!"PROJECTED".equals(root.get("status"))
        || root.get("diagnosticCode") != null
        || root.get("revaluation") != null
        || root.get("projections") != null) {
      throw new IllegalStateException("industry disruption projection payload is not closed");
    }
    return parseProjection(requiredMap(root, "projection"));
  }

  static IndustryDisruptionRevaluationV1 parseRevaluationResponse(String response) {
    Map<String, Object> root = parseEnvelope(response);
    rejectInvalid(root);
    if (!"REVALUED".equals(root.get("status"))
        || root.get("diagnosticCode") != null
        || root.get("projection") != null
        || root.get("projections") != null) {
      throw new IllegalStateException("industry disruption revaluation payload is not closed");
    }
    return parseRevaluation(requiredMap(root, "revaluation"));
  }

  static Map<String, IndustryDisruptionProjectionV1> parseCompaniesResponse(String response) {
    Map<String, Object> root = parseEnvelope(response);
    rejectInvalid(root);
    if (!"PROJECTED".equals(root.get("status"))
        || root.get("diagnosticCode") != null
        || root.get("projection") != null
        || root.get("revaluation") != null) {
      throw new IllegalStateException("industry disruption company payload is not closed");
    }
    List<?> values = requiredList(root, "projections");
    TreeMap<String, IndustryDisruptionProjectionV1> result =
        new TreeMap<String, IndustryDisruptionProjectionV1>();
    String previousInstrument = null;
    for (Object raw : values) {
      if (!(raw instanceof Map)) {
        throw new IllegalStateException("industry disruption company entry is not an object");
      }
      Map<?, ?> map = (Map<?, ?>) raw;
      requireKeys(map, COMPANY_PROJECTION_FIELDS, "company projection");
      String instrumentId = requireText(map.get("instrumentId"), "instrumentId");
      if (previousInstrument != null && previousInstrument.compareTo(instrumentId) >= 0) {
        throw new IllegalStateException(
            "industry disruption company projections are not strictly sorted");
      }
      previousInstrument = instrumentId;
      Object projectionValue = map.get("projection");
      if (!(projectionValue instanceof Map)) {
        throw new IllegalStateException("industry disruption company projection is not an object");
      }
      result.put(instrumentId, parseProjection(castMap(projectionValue, "company projection")));
    }
    return Collections.unmodifiableMap(result);
  }

  private static Map<String, Object> parseEnvelope(String response) {
    if (response == null) {
      throw new IllegalStateException("industry disruption response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("industry disruption response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("industry disruption response fields are not canonical");
    }
    if (requiredLong(root, "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("industry disruption response schema is unsupported");
    }
    return root;
  }

  private static void rejectInvalid(Map<String, Object> root) {
    if (!"INVALID_INPUT".equals(root.get("status"))) {
      return;
    }
    Object diagnostic = root.get("diagnosticCode");
    if (!(diagnostic instanceof String)
        || ((String) diagnostic).isEmpty()
        || root.get("projection") != null
        || root.get("revaluation") != null
        || root.get("projections") != null) {
      throw new IllegalStateException("industry disruption failure payload is inconsistent");
    }
    throw new IllegalArgumentException((String) diagnostic);
  }

  private static IndustryDisruptionProjectionV1 parseProjection(Map<String, Object> root) {
    requireKeys(root, PROJECTION_FIELDS, "projection");
    String policyVersion = requireText(root.get("policyVersion"), "policyVersion");
    List<?> facilityValues = requiredList(root, "facilities");
    List<FacilityValuationV1> facilities =
        new ArrayList<FacilityValuationV1>(facilityValues.size());
    for (Object value : facilityValues) {
      if (!(value instanceof Map)) {
        throw new IllegalStateException("industry disruption facility is not an object");
      }
      facilities.add(parseFacility(castMap(value, "facility")));
    }
    return new IndustryDisruptionProjectionV1(
        policyVersion,
        facilities,
        nullableLong(root, "knownCurrentRemainingLossMinorUnits"),
        nullableLong(root, "knownOneDayIncomeLossMinorUnits"),
        nullableLong(root, "knownSixtyDayIncomeLossMinorUnits"),
        nullableLong(root, "knownOneHundredTwentyDayIncomeLossMinorUnits"),
        nullableLong(root, "knownPermanentDamageMinorUnits"),
        nullableLong(root, "knownRestartCostMinorUnits"),
        nullableLong(root, "knownTotalExposureMinorUnits"),
        requiredInt(root, "completeFacilityCount"),
        requiredBoolean(root, "allCurrentRemainingLossKnown"),
        requiredBoolean(root, "allScenariosKnown"),
        requiredBoolean(root, "allPermanentDamageKnown"),
        requiredBoolean(root, "allRestartCostKnown"),
        requiredBoolean(root, "fullyComplete"));
  }

  private static FacilityValuationV1 parseFacility(Map<String, Object> root) {
    requireKeys(root, FACILITY_VALUATION_FIELDS, "facility valuation");
    List<?> rawReasons = requiredList(root, "reasons");
    EnumSet<ReasonV1> reasons = EnumSet.noneOf(ReasonV1.class);
    for (Object rawReason : rawReasons) {
      if (!(rawReason instanceof String)) {
        throw new IllegalStateException("industry disruption reason is not a string");
      }
      try {
        if (!reasons.add(ReasonV1.valueOf((String) rawReason))) {
          throw new IllegalStateException("industry disruption reason is duplicated");
        }
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("industry disruption reason is unknown", failure);
      }
    }
    return new FacilityValuationV1(
        requireText(root.get("facilityId"), "facilityId"),
        nullableLong(root, "monthlyIncomeMinorUnits"),
        nullableLong(root, "effectiveRemainingDisruptedDaysMilli"),
        nullableLong(root, "currentRemainingLostIncomeMinorUnits"),
        nullableLong(root, "oneDayIncomeLossMinorUnits"),
        nullableLong(root, "sixtyDayIncomeLossMinorUnits"),
        nullableLong(root, "oneHundredTwentyDayIncomeLossMinorUnits"),
        nullableLong(root, "permanentDamageMinorUnits"),
        nullableLong(root, "restartCostMinorUnits"),
        reasons);
  }

  private static IndustryDisruptionRevaluationV1 parseRevaluation(Map<String, Object> root) {
    requireKeys(root, REVALUATION_FIELDS, "revaluation");
    List<?> deltaValues = requiredList(root, "facilities");
    List<FacilityDeltaV1> facilities = new ArrayList<FacilityDeltaV1>(deltaValues.size());
    for (Object value : deltaValues) {
      if (!(value instanceof Map)) {
        throw new IllegalStateException("industry disruption delta is not an object");
      }
      facilities.add(parseDelta(castMap(value, "delta")));
    }
    return new IndustryDisruptionRevaluationV1(
        requiredLong(root, "elapsedDays"),
        facilities,
        requiredInt(root, "matchedFacilityCount"),
        requiredInt(root, "addedFacilityCount"),
        requiredInt(root, "removedFacilityCount"),
        requiredInt(root, "completeFacilityCount"),
        nullableLong(root, "knownExpectedRemainingLossMinorUnits"),
        nullableLong(root, "knownRemainingLossDeltaMinorUnits"),
        nullableLong(root, "knownPermanentDamageDeltaMinorUnits"),
        nullableLong(root, "knownRestartCostDeltaMinorUnits"),
        nullableLong(root, "knownTotalDeltaMinorUnits"),
        requiredBoolean(root, "fullyComplete"),
        requiredBoolean(root, "duplicateStable"));
  }

  private static FacilityDeltaV1 parseDelta(Map<String, Object> root) {
    requireKeys(root, FACILITY_DELTA_FIELDS, "facility delta");
    Object kindValue = root.get("kind");
    if (!(kindValue instanceof String) || !DELTA_KINDS.contains(kindValue)) {
      throw new IllegalStateException("industry disruption delta kind is unknown");
    }
    FacilityDeltaV1.KindV1 kind = FacilityDeltaV1.KindV1.valueOf((String) kindValue);
    List<?> rawReasons = requiredList(root, "reasons");
    EnumSet<FacilityDeltaV1.ReasonV1> reasons = EnumSet.noneOf(FacilityDeltaV1.ReasonV1.class);
    for (Object rawReason : rawReasons) {
      if (!(rawReason instanceof String) || !DELTA_REASONS.contains(rawReason)) {
        throw new IllegalStateException("industry disruption delta reason is unknown");
      }
      FacilityDeltaV1.ReasonV1 reason = FacilityDeltaV1.ReasonV1.valueOf((String) rawReason);
      if (!reasons.add(reason)) {
        throw new IllegalStateException("industry disruption delta reason is duplicated");
      }
    }
    return new FacilityDeltaV1(
        requireText(root.get("facilityId"), "facilityId"),
        kind,
        nullableLong(root, "expectedRemainingDisruptedDaysMilli"),
        nullableLong(root, "remainingDisruptedDaysDeltaMilli"),
        nullableLong(root, "expectedRemainingLossMinorUnits"),
        nullableLong(root, "remainingLossDeltaMinorUnits"),
        nullableLong(root, "permanentDamageDeltaMinorUnits"),
        nullableLong(root, "restartCostDeltaMinorUnits"),
        nullableLong(root, "totalDeltaMinorUnits"),
        requiredBoolean(root, "incomeBasisChanged"),
        requiredBoolean(root, "duplicateStable"),
        reasons);
  }

  private static Map<String, Object> projectionInputMap(IndustryDisruptionProjectionV1 projection) {
    Map<String, Object> input = new LinkedHashMap<String, Object>();
    input.put("policyVersion", projection.policyVersion());
    List<Map<String, Object>> facilities =
        new ArrayList<Map<String, Object>>(projection.facilities().size());
    for (FacilityValuationV1 facility : projection.facilities()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("facilityId", facility.facilityId());
      item.put("monthlyIncomeMinorUnits", nullableLong(facility.monthlyIncomeMinorUnits()));
      item.put(
          "effectiveRemainingDisruptedDaysMilli",
          nullableLong(facility.effectiveRemainingDisruptedDaysMilli()));
      item.put(
          "currentRemainingLostIncomeMinorUnits",
          nullableLong(facility.currentRemainingLostIncomeMinorUnits()));
      item.put("oneDayIncomeLossMinorUnits", nullableLong(facility.oneDayIncomeLossMinorUnits()));
      item.put(
          "sixtyDayIncomeLossMinorUnits", nullableLong(facility.sixtyDayIncomeLossMinorUnits()));
      item.put(
          "oneHundredTwentyDayIncomeLossMinorUnits",
          nullableLong(facility.oneHundredTwentyDayIncomeLossMinorUnits()));
      item.put("permanentDamageMinorUnits", nullableLong(facility.permanentDamageMinorUnits()));
      item.put("restartCostMinorUnits", nullableLong(facility.restartCostMinorUnits()));
      List<String> reasons = new ArrayList<String>(facility.reasons().size());
      for (ReasonV1 reason : facility.reasons()) {
        reasons.add(reason.name());
      }
      item.put("reasons", reasons);
      facilities.add(item);
    }
    input.put("facilities", facilities);
    return input;
  }

  private static List<Map<String, Object>> classificationsMap(
      EconomySectorClassificationBatchV1 classifications) {
    List<Map<String, Object>> encoded =
        new ArrayList<Map<String, Object>>(classifications.results().size());
    for (EconomySectorClassificationV1 result : classifications.results()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("classificationHash", result.classificationHash());
      item.put("observation", observationMap(result.observation()));
      encoded.add(item);
    }
    return encoded;
  }

  private static List<Map<String, Object>> observationsMap(
      List<EconomyIndustryObservationV1> observations) {
    Objects.requireNonNull(observations, "observations");
    List<Map<String, Object>> encoded = new ArrayList<Map<String, Object>>(observations.size());
    for (EconomyIndustryObservationV1 observation : observations) {
      encoded.add(observationMap(Objects.requireNonNull(observation, "observation")));
    }
    return encoded;
  }

  private static Map<String, Object> observationMap(EconomyIndustryObservationV1 observation) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("marketId", observation.marketId());
    item.put("industryId", observation.industryId());
    item.put("monthlyIncomeMinorUnits", nullableLong(observation.incomeMinorUnits()));
    item.put("remainingDisruptedDaysMilli", nullableLong(observation.disruptedDaysMilli()));
    item.put("permanentDamageMinorUnits", nullableLong(observation.permanentDamageMinorUnits()));
    item.put("restartCostMinorUnits", nullableLong(observation.restartCostMinorUnits()));
    item.put("functional", Boolean.valueOf(observation.operationalEvidence().functional()));
    item.put("disrupted", Boolean.valueOf(observation.operationalEvidence().disrupted()));
    return item;
  }

  private static String request(Map<String, Object> root) {
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static String invoke(UnaryOperator<String> call, String request) {
    try {
      return call.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("industry disruption native call failed", failure);
    }
  }

  private static Object nullableLong(OptionalLong value) {
    OptionalLong checked = Objects.requireNonNull(value, "optionalLong");
    return checked.isPresent() ? Long.valueOf(checked.getAsLong()) : null;
  }

  private static void requireKeys(Map<?, ?> root, Set<String> expected, String label) {
    if (!root.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static Map<String, Object> requiredMap(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Map)) {
      throw new IllegalStateException("industry disruption field is not an object: " + field);
    }
    return castMap(value, field);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value, String label) {
    for (Object key : ((Map<?, ?>) value).keySet()) {
      if (!(key instanceof String)) {
        throw new IllegalStateException(label + " contains a non-string key");
      }
    }
    return (Map<String, Object>) value;
  }

  private static List<?> requiredList(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof List)) {
      throw new IllegalStateException("industry disruption field is not a list: " + field);
    }
    return (List<?>) value;
  }

  private static long requiredLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("industry disruption field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }

  private static int requiredInt(Map<String, Object> root, String field) {
    long value = requiredLong(root, field);
    if (value < 0L || value > Integer.MAX_VALUE) {
      throw new IllegalStateException("industry disruption field is outside int range: " + field);
    }
    return (int) value;
  }

  private static boolean requiredBoolean(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("industry disruption field is not a boolean: " + field);
    }
    return ((Boolean) value).booleanValue();
  }

  private static String requireText(Object value, String field) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException(field + " must be a non-empty string");
    }
    return (String) value;
  }

  private static OptionalLong nullableLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (value == null) {
      return OptionalLong.empty();
    }
    if (!(value instanceof Long)) {
      throw new IllegalStateException(field + " must be a long or null");
    }
    return OptionalLong.of(((Long) value).longValue());
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
