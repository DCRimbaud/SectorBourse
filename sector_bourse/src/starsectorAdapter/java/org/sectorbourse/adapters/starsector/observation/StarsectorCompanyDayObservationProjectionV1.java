/*
 * 职责：把原始经济观察、已分类批次、公司覆盖与目录政策编码为 ABI138 请求，并严格校验 Rust 返回的观察对象。
 * 边界：只做宿主字段序列化、协议白名单校验和原样 JSON 回传；覆盖集合、目录模式、投影、策略、停产门控
 * 与证据装配全部由 Rust 持有。
 * 失败语义：未知/重复/缺失字段、类型错误、哈希或协议闭合失败均 fail closed。
 * 最近修改：2026-12-23。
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
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;

/** 公司日观察装配的 Starsector Rust ABI138 端口。 */
final class StarsectorCompanyDayObservationProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final String SHUTDOWN_EVIDENCE = "shutdownEvidence";
  private static final Set<String> RESPONSE_FIELDS =
      fields(
          "schemaVersion", "status", "diagnosticCode", "classification", "companyDayObservation");
  private static final Set<String> OBSERVATION_FIELDS =
      fields("gameDay", "catalogJson", "batch", "policy");
  private static final Set<String> OBSERVATION_WITH_EVIDENCE_FIELDS =
      fields("gameDay", "catalogJson", "batch", "policy", SHUTDOWN_EVIDENCE);
  private static final Set<String> CATALOG_FIELDS = fields("entries");
  private static final Set<String> CATALOG_ENTRY_FIELDS =
      fields(
          "companyId",
          "profileId",
          "sourceModId",
          "factionId",
          "categoryId",
          "chineseName",
          "englishName",
          "ticker",
          "catalogSource",
          "runtimeState");
  private static final Set<String> CATALOG_ENTRY_WITH_OVERRIDE_FIELDS =
      fields(
          "companyId",
          "profileId",
          "sourceModId",
          "factionId",
          "categoryId",
          "chineseName",
          "englishName",
          "ticker",
          "catalogSource",
          "runtimeState",
          "displayNameOverride");
  private static final Set<String> BATCH_FIELDS =
      fields(
          "scanId",
          "idempotencyKey",
          "captureSequence",
          "gameDay",
          "scanStatus",
          "adapterEnabled",
          "baselineReady",
          "environmentGeneration",
          "sourceObservationHash",
          "observations",
          "deletionEvidenceMarketIds");
  private static final Set<String> MARKET_OBSERVATION_FIELDS =
      fields(
          "marketId",
          "marketInstanceId",
          "marketFingerprintHash",
          "ownership",
          "visibility",
          "normalizedSector",
          "sectorClassified",
          "coveragePpm",
          "economicFlowProxy",
          "assetProxy",
          "readable",
          "activeEconomy",
          "marketGeneration",
          "replacementEvidence");
  private static final Set<String> MARKET_OBSERVATION_WITH_OWNER_FIELDS =
      fields(
          "marketId",
          "marketInstanceId",
          "marketFingerprintHash",
          "ownerFactionId",
          "ownership",
          "visibility",
          "normalizedSector",
          "sectorClassified",
          "coveragePpm",
          "economicFlowProxy",
          "assetProxy",
          "readable",
          "activeEconomy",
          "marketGeneration",
          "replacementEvidence");
  private static final Set<String> POLICY_FIELDS =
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
          "delistReviewConsecutiveCompleteScans");
  private static final Set<String> SHUTDOWN_EVIDENCE_FIELDS =
      fields(
          "facilityId",
          "monthlyIncomeMinorUnits",
          "remainingDisruptedDaysMilli",
          "permanentDamageMinorUnits",
          "restartCostMinorUnits",
          "functional",
          "disrupted");

  static final StarsectorCompanyDayObservationProjectionV1 INSTANCE =
      new StarsectorCompanyDayObservationProjectionV1(
          SectorBourseNativeBridge::assembleEconomyObservation);

  private final UnaryOperator<String> nativeCall;

  static final class BootstrapFallbackV1 {
    private final CompanyIdentityV1 company;
    private final String marketId;
    private final String sourceEvidenceHash;
    private final boolean playerOwned;

    BootstrapFallbackV1(
        CompanyIdentityV1 company,
        String marketId,
        String sourceEvidenceHash,
        boolean playerOwned) {
      this.company = Objects.requireNonNull(company, "company");
      this.marketId = Objects.requireNonNull(marketId, "marketId");
      this.sourceEvidenceHash = Objects.requireNonNull(sourceEvidenceHash, "sourceEvidenceHash");
      this.playerOwned = playerOwned;
    }
  }

  StarsectorCompanyDayObservationProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  String project(
      StarsectorEconomyObserver.CaptureV1 capture,
      List<CompanyLifecycleStateV1> companyStates,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long gameDay,
      Optional<IndustryDisruptionLedgerSnapshotV1> ledger) {
    Objects.requireNonNull(capture, "capture");
    Objects.requireNonNull(companyStates, "companyStates");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(ledger, "ledger");

    Map<String, Object> observation = observationRequest(capture);

    List<Map<String, Object>> states = new ArrayList<Map<String, Object>>(companyStates.size());
    for (CompanyLifecycleStateV1 state : companyStates) {
      CompanyLifecycleStateV1 checked = Objects.requireNonNull(state, "companyState");
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put("aggregationKind", checked.identity().aggregationKind().name());
      encoded.put(
          "independentMarketId",
          checked.identity().independentMarketId().isPresent()
              ? checked.identity().independentMarketId().get()
              : null);
      encoded.put("coveredMarketIds", new ArrayList<String>(checked.coveredMarketIds()));
      encoded.put("missingMarketIds", new ArrayList<String>(checked.missingMarketIds()));
      states.add(encoded);
    }

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("operation", "ASSEMBLE_COMPANY_DAY_OBSERVATION");
    request.put("gameDay", Long.valueOf(gameDay));
    request.put("observation", observation);
    request.put("companyStates", states);
    request.put("catalog", StarsectorEconomyCompanyProjectionAdapterV1.catalogMap(companyCatalog));
    request.put(
        "projectionPolicy",
        StarsectorEconomyCompanyProjectionAdapterV1.policyMap(projectionPolicy));
    request.put(
        "shutdownLedgerLastGameDay",
        ledger.isPresent() ? Long.valueOf(ledger.get().lastGameDay()) : null);

    String response = invoke(LiveRuntimeJsonWriteV1.write(request));
    return parseResponse(response, gameDay);
  }

  String assembleInitialization(
      GameEconomySnapshot economy,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long gameDay,
      Optional<BootstrapFallbackV1> bootstrapFallback) {
    Objects.requireNonNull(economy, "economy");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(bootstrapFallback, "bootstrapFallback");
    Map<String, Object> observation = new LinkedHashMap<String, Object>();
    observation.put("visibleMarketCount", Integer.valueOf(economy.visibleMarketCount()));
    observation.put("failedMarketCount", Integer.valueOf(economy.failedMarketCount()));
    observation.put("failedIndustryCount", Integer.valueOf(economy.failedIndustryCount()));
    observation.put("failedCommodityCount", Integer.valueOf(economy.failedCommodityCount()));

    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("operation", "ASSEMBLE_COMPANY_DAY_INITIALIZATION");
    request.put("gameDay", Long.valueOf(gameDay));
    request.put("observation", observation);
    request.put(
        "classification",
        StarsectorEconomyCompanyProjectionAdapterV1.classificationBatchMap(
            economy.classification()));
    request.put("catalog", StarsectorEconomyCompanyProjectionAdapterV1.catalogMap(companyCatalog));
    request.put(
        "projectionPolicy",
        StarsectorEconomyCompanyProjectionAdapterV1.policyMap(projectionPolicy));
    Map<String, Object> fallbackMap = null;
    if (bootstrapFallback.isPresent()) {
      BootstrapFallbackV1 fallback = bootstrapFallback.get();
      Map<String, Object> company = new LinkedHashMap<String, Object>();
      company.put("aggregationKind", fallback.company.aggregationKind().name());
      company.put("factionId", fallback.company.factionId());
      company.put("normalizedSector", fallback.company.normalizedSector());
      company.put("independentMarketId", fallback.company.independentMarketId().orElse(null));
      fallbackMap = new LinkedHashMap<String, Object>();
      fallbackMap.put("company", company);
      fallbackMap.put("marketId", fallback.marketId);
      fallbackMap.put("sourceEvidenceHash", fallback.sourceEvidenceHash);
      fallbackMap.put("playerOwned", Boolean.valueOf(fallback.playerOwned));
    }
    request.put("bootstrapFallback", fallbackMap);
    return parseInitializationResponse(invoke(LiveRuntimeJsonWriteV1.write(request)), gameDay);
  }

  private static Map<String, Object> observationRequest(
      StarsectorEconomyObserver.CaptureV1 capture) {
    Map<String, Object> observation = new LinkedHashMap<String, Object>();
    observation.put("visibleMarketCount", Integer.valueOf(capture.visibleMarketCount()));
    observation.put("failedMarketCount", Integer.valueOf(capture.failedMarketCount()));
    observation.put("failedIndustryCount", Integer.valueOf(capture.failedIndustryCount()));
    observation.put("failedCommodityCount", Integer.valueOf(capture.failedCommodityCount()));
    observation.put("markets", StarsectorEconomyClassifierAdapter.marketsMap(capture.markets()));
    return observation;
  }

  private String invoke(String request) {
    try {
      return nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company day observation native call failed", failure);
    }
  }

  static String parseResponse(String response, long expectedGameDay) {
    Map<String, Object> root = parseObject(response, "company day observation response");
    requireFields(root, RESPONSE_FIELDS, "company day observation response");
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object classification = root.get("classification");
    Object observationValue = root.get("companyDayObservation");
    if ("INVALID_INPUT".equals(status)) {
      if (classification != null
          || observationValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("company day failure payload is not closed");
      }
      throw failureForDiagnostic((String) diagnostic);
    }
    if (!"ASSEMBLED".equals(status)
        || diagnostic != null
        || classification != null
        || !(observationValue instanceof Map)) {
      throw new IllegalStateException("company day assembly payload is invalid");
    }
    Map<?, ?> observation = (Map<?, ?>) observationValue;
    validateObservation(observation, expectedGameDay, false);
    return LiveRuntimeJsonWriteV1.write(observation);
  }

  static String parseInitializationResponse(String response, long expectedGameDay) {
    Map<String, Object> root = parseObject(response, "company day initialization response");
    requireFields(root, RESPONSE_FIELDS, "company day initialization response");
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object classificationValue = root.get("classification");
    Object observationValue = root.get("companyDayObservation");
    if ("INVALID_INPUT".equals(status)) {
      if (classificationValue != null
          || observationValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("company day initialization failure payload is not closed");
      }
      throw failureForDiagnostic((String) diagnostic);
    }
    if (!"INITIALIZED".equals(status)
        || diagnostic != null
        || classificationValue != null
        || !(observationValue instanceof Map)) {
      throw new IllegalStateException("company day initialization payload is invalid");
    }
    Map<?, ?> observation = (Map<?, ?>) observationValue;
    validateObservation(observation, expectedGameDay, true);
    return LiveRuntimeJsonWriteV1.write(observation);
  }

  private static void validateObservation(
      Map<?, ?> observation, long expectedGameDay, boolean requireShutdownEvidence) {
    Set<?> fields = observation.keySet();
    if (!fields.equals(OBSERVATION_WITH_EVIDENCE_FIELDS)
        && (requireShutdownEvidence || !fields.equals(OBSERVATION_FIELDS))) {
      throw new IllegalStateException("company day observation fields are not canonical");
    }
    long gameDay = requireLong(observation.get("gameDay"), "gameDay");
    if (gameDay != expectedGameDay || gameDay < 0L) {
      throw new IllegalStateException("company day observation gameDay differs from request");
    }
    validateCatalogJson(requireText(observation.get("catalogJson"), "catalogJson"));
    validateBatch(requireMap(observation.get("batch"), "batch"));
    validatePolicy(requireMap(observation.get("policy"), "policy"));
    if (observation.containsKey(SHUTDOWN_EVIDENCE)) {
      validateShutdownEvidence(observation.get(SHUTDOWN_EVIDENCE));
    }
  }

  private static void validateCatalogJson(String catalogJson) {
    Map<String, Object> catalog = parseObject(catalogJson, "company catalog JSON");
    requireFields(catalog, CATALOG_FIELDS, "company catalog JSON");
    List<?> entries = requireList(catalog.get("entries"), "catalog entries");
    for (Object value : entries) {
      Map<?, ?> entry = requireMap(value, "catalog entry");
      Set<?> fields = entry.keySet();
      if (!fields.equals(CATALOG_ENTRY_FIELDS)
          && !fields.equals(CATALOG_ENTRY_WITH_OVERRIDE_FIELDS)) {
        throw new IllegalStateException("company catalog entry fields are not canonical");
      }
      for (String field :
          Arrays.asList(
              "companyId",
              "profileId",
              "sourceModId",
              "factionId",
              "categoryId",
              "chineseName",
              "englishName",
              "ticker",
              "catalogSource",
              "runtimeState")) {
        requireText(entry.get(field), "catalog entry " + field);
      }
      if (entry.containsKey("displayNameOverride")) {
        requireText(entry.get("displayNameOverride"), "displayNameOverride");
      }
    }
  }

  private static void validateBatch(Map<?, ?> batch) {
    requireFields(batch, BATCH_FIELDS, "company observation batch");
    requireText(batch.get("scanId"), "scanId");
    requireText(batch.get("idempotencyKey"), "idempotencyKey");
    requireNonNegativeLong(batch.get("captureSequence"), "captureSequence");
    requireNonNegativeLong(batch.get("gameDay"), "batch gameDay");
    String scanStatus = requireText(batch.get("scanStatus"), "scanStatus");
    if (!"COMPLETE".equals(scanStatus)
        && !"PARTIAL".equals(scanStatus)
        && !"ABORTED".equals(scanStatus)) {
      throw new IllegalStateException("company observation scanStatus is unknown");
    }
    requireBoolean(batch.get("adapterEnabled"), "adapterEnabled");
    requireBoolean(batch.get("baselineReady"), "baselineReady");
    requireNonNegativeLong(batch.get("environmentGeneration"), "environmentGeneration");
    requireText(batch.get("sourceObservationHash"), "sourceObservationHash");
    List<?> observations = requireList(batch.get("observations"), "observations");
    for (Object value : observations) {
      validateMarketObservation(requireMap(value, "market observation"));
    }
    List<?> deletionIds =
        requireList(batch.get("deletionEvidenceMarketIds"), "deletionEvidenceMarketIds");
    for (Object value : deletionIds) {
      requireText(value, "deletionEvidenceMarketId");
    }
  }

  private static void validateMarketObservation(Map<?, ?> observation) {
    Set<?> fields = observation.keySet();
    if (!fields.equals(MARKET_OBSERVATION_FIELDS)
        && !fields.equals(MARKET_OBSERVATION_WITH_OWNER_FIELDS)) {
      throw new IllegalStateException("company market observation fields are not canonical");
    }
    requireText(observation.get("marketId"), "marketId");
    requireText(observation.get("marketInstanceId"), "marketInstanceId");
    requireText(observation.get("marketFingerprintHash"), "marketFingerprintHash");
    if (observation.containsKey("ownerFactionId")) {
      requireText(observation.get("ownerFactionId"), "ownerFactionId");
    }
    String ownership = requireText(observation.get("ownership"), "ownership");
    if (!"NPC".equals(ownership) && !"PLAYER".equals(ownership) && !"UNKNOWN".equals(ownership)) {
      throw new IllegalStateException("company market ownership is unknown");
    }
    String visibility = requireText(observation.get("visibility"), "visibility");
    if (!"VISIBLE".equals(visibility)
        && !"HIDDEN".equals(visibility)
        && !"TEMPORARY".equals(visibility)
        && !"STORY".equals(visibility)) {
      throw new IllegalStateException("company market visibility is unknown");
    }
    requireText(observation.get("normalizedSector"), "normalizedSector");
    requireBoolean(observation.get("sectorClassified"), "sectorClassified");
    requireNonNegativeLong(observation.get("coveragePpm"), "coveragePpm");
    requireNonNegativeLong(observation.get("economicFlowProxy"), "economicFlowProxy");
    requireNonNegativeLong(observation.get("assetProxy"), "assetProxy");
    requireBoolean(observation.get("readable"), "readable");
    requireBoolean(observation.get("activeEconomy"), "activeEconomy");
    requireNonNegativeLong(observation.get("marketGeneration"), "marketGeneration");
    requireBoolean(observation.get("replacementEvidence"), "replacementEvidence");
  }

  private static void validatePolicy(Map<?, ?> policy) {
    requireFields(policy, POLICY_FIELDS, "company lifecycle policy");
    requireNonNegativeLong(policy.get("schemaVersion"), "schemaVersion");
    requireNonNegativeLong(policy.get("canonicalEncodingVersion"), "canonicalEncodingVersion");
    requireText(policy.get("policyVersion"), "policyVersion");
    for (String field :
        Arrays.asList(
            "companyListingMinCompleteScans",
            "companyListingMinEconomicFlowProxy",
            "companyListingMinAssetProxy",
            "companyListingMinSectorCoveragePpm",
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
            "delistReviewConsecutiveCompleteScans")) {
      requireNonNegativeLong(policy.get(field), field);
    }
    requireBoolean(policy.get("independentMarketSplitEnabled"), "independentMarketSplitEnabled");
  }

  private static void validateShutdownEvidence(Object value) {
    List<?> items = requireList(value, SHUTDOWN_EVIDENCE);
    for (Object raw : items) {
      Map<?, ?> item = requireMap(raw, "shutdown evidence");
      requireFields(item, SHUTDOWN_EVIDENCE_FIELDS, "shutdown evidence");
      requireText(item.get("facilityId"), "facilityId");
      requireNullableLong(item.get("monthlyIncomeMinorUnits"), "monthlyIncomeMinorUnits");
      requireNullableLong(item.get("remainingDisruptedDaysMilli"), "remainingDisruptedDaysMilli");
      requireNullableLong(item.get("permanentDamageMinorUnits"), "permanentDamageMinorUnits");
      requireNullableLong(item.get("restartCostMinorUnits"), "restartCostMinorUnits");
      requireBoolean(item.get("functional"), "functional");
      requireBoolean(item.get("disrupted"), "disrupted");
    }
  }

  private static Map<String, Object> parseObject(String source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(source);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("company day observation schema is unsupported");
    }
  }

  private static void requireFields(Map<?, ?> object, Set<String> fields, String label) {
    if (!object.keySet().equals(fields)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static Map<?, ?> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("company day observation " + label + " is not an object");
    }
    return (Map<?, ?>) value;
  }

  private static List<?> requireList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("company day observation " + label + " is not an array");
    }
    return (List<?>) value;
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("company day observation " + label + " is invalid");
    }
    return (String) value;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("company day observation " + label + " is not a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("company day observation " + label + " is not an integer");
    }
    return ((Long) value).longValue();
  }

  private static long requireNonNegativeLong(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < 0L) {
      throw new IllegalStateException("company day observation " + label + " is negative");
    }
    return parsed;
  }

  private static void requireNullableLong(Object value, String label) {
    if (value == null) {
      return;
    }
    requireNonNegativeLong(value, label);
  }

  private static RuntimeException failureForDiagnostic(String diagnostic) {
    if (diagnostic.endsWith("-OVERFLOW")) {
      return new ArithmeticException(diagnostic);
    }
    return new IllegalArgumentException(diagnostic);
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
