/*
 * 职责：把公司投影、完整批次和 fallback 身份编码为 ABI91 请求，并严格还原 Rust 观察 DTO。
 * 边界：只做原始字段序列化、协议白名单校验和契约对象重建；不分组市场、不计算经济流/哈希/删除证据。
 * 失败语义：Rust 拒绝、未知字段、类型错误或契约不闭合时 fail closed，不回退 Java 观察算法。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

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
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionSourceV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1;

/** 经济公司生命周期观察工厂的 Starsector Rust ABI91 端口。 */
public final class StarsectorCompanyObservationFactoryV1
    implements EconomyCompanyObservationFactoryPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      unmodifiableSet("schemaVersion", "status", "diagnosticCode", "observations", "batch");
  private static final Set<String> OBSERVATION_FIELDS =
      unmodifiableSet(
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
  private static final Set<String> BATCH_FIELDS =
      unmodifiableSet(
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
  private static final Set<String> OWNERSHIPS = unmodifiableSet("NPC", "PLAYER", "UNKNOWN");
  private static final Set<String> VISIBILITIES =
      unmodifiableSet("VISIBLE", "HIDDEN", "TEMPORARY", "STORY");

  /** 生产单例。 */
  public static final StarsectorCompanyObservationFactoryV1 INSTANCE =
      new StarsectorCompanyObservationFactoryV1(
          SectorBourseNativeBridge::evaluateCompanyObservationFactory);

  private final UnaryOperator<String> nativeCall;

  StarsectorCompanyObservationFactoryV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyMarketObservationV1> observations(EconomyCompanyProjectionV1 projection) {
    return parseObservationsResponse(invoke(observationsRequest(projection)));
  }

  /** {@inheritDoc} */
  @Override
  public CompanyObservationBatchV1 create(
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay,
      long captureSequence,
      boolean baselineReady,
      Set<String> expectedMarketIds) {
    return parseBatchResponse(
        invoke(
            batchRequest(projections, gameDay, captureSequence, baselineReady, expectedMarketIds)));
  }

  /** {@inheritDoc} */
  @Override
  public CompanyObservationBatchV1 createFallback(
      CompanyIdentityV1 company,
      String marketId,
      String sourceEvidenceHash,
      boolean playerOwned,
      long gameDay,
      boolean baselineReady) {
    return parseBatchResponse(
        invoke(
            fallbackRequest(
                company, marketId, sourceEvidenceHash, playerOwned, gameDay, baselineReady)));
  }

  static String observationsRequest(EconomyCompanyProjectionV1 projection) {
    Objects.requireNonNull(projection, "projection");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PROJECT");
    root.put("projection", projectionMap(projection));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String batchRequest(
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay,
      long captureSequence,
      boolean baselineReady,
      Set<String> expectedMarketIds) {
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(expectedMarketIds, "expectedMarketIds");
    List<Map<String, Object>> encodedProjections =
        new ArrayList<Map<String, Object>>(projections.companies().size());
    for (EconomyCompanyProjectionV1 projection : projections.companies()) {
      encodedProjections.add(projectionMap(projection));
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "CREATE_BATCH");
    root.put("projectionBatchHash", projections.projectionBatchHash());
    root.put("gameDay", Long.valueOf(gameDay));
    root.put("captureSequence", Long.valueOf(captureSequence));
    root.put("baselineReady", Boolean.valueOf(baselineReady));
    root.put("expectedMarketIds", new ArrayList<String>(expectedMarketIds));
    root.put("projections", encodedProjections);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String fallbackRequest(
      CompanyIdentityV1 company,
      String marketId,
      String sourceEvidenceHash,
      boolean playerOwned,
      long gameDay,
      boolean baselineReady) {
    Objects.requireNonNull(company, "company");
    Objects.requireNonNull(marketId, "marketId");
    Objects.requireNonNull(sourceEvidenceHash, "sourceEvidenceHash");
    Map<String, Object> identity = new LinkedHashMap<String, Object>();
    identity.put("aggregationKind", company.aggregationKind().name());
    identity.put("factionId", company.factionId());
    identity.put("normalizedSector", company.normalizedSector());
    identity.put("independentMarketId", company.independentMarketId().orElse(null));
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "CREATE_FALLBACK");
    root.put("company", identity);
    root.put("marketId", marketId);
    root.put("sourceEvidenceHash", sourceEvidenceHash);
    root.put("playerOwned", Boolean.valueOf(playerOwned));
    root.put("gameDay", Long.valueOf(gameDay));
    root.put("baselineReady", Boolean.valueOf(baselineReady));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static List<CompanyMarketObservationV1> parseObservationsResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object observations = root.get("observations");
    Object batch = root.get("batch");
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic, observations, batch));
    }
    if (!"PROJECTED".equals(status)
        || diagnostic != null
        || !(observations instanceof List)
        || batch != null) {
      throw new IllegalStateException("company observation projection payload is invalid");
    }
    return parseObservations((List<?>) observations);
  }

  static CompanyObservationBatchV1 parseBatchResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object observations = root.get("observations");
    Object batch = root.get("batch");
    if ("INVALID_INPUT".equals(status)) {
      throw new IllegalArgumentException(requireDiagnostic(diagnostic, observations, batch));
    }
    if (!"CREATED".equals(status)
        || diagnostic != null
        || observations != null
        || !(batch instanceof Map)) {
      throw new IllegalStateException("company observation batch payload is invalid");
    }
    return parseBatch((Map<?, ?>) batch);
  }

  private String invoke(String request) {
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company observation native call failed", failure);
    }
    return response;
  }

  private static Map<String, Object> projectionMap(EconomyCompanyProjectionV1 projection) {
    Objects.requireNonNull(projection, "projection");
    List<Map<String, Object>> sources =
        new ArrayList<Map<String, Object>>(projection.sources().size());
    for (EconomyCompanyProjectionSourceV1 source : projection.sources()) {
      Map<String, Object> encoded = new LinkedHashMap<String, Object>();
      encoded.put("marketId", source.marketId());
      encoded.put("classificationHash", source.classificationHash());
      encoded.put("kind", source.kind().name());
      encoded.put("playerOwned", Boolean.valueOf(source.operationalEvidence().playerOwned()));
      encoded.put("functional", Boolean.valueOf(source.operationalEvidence().functional()));
      encoded.put("disrupted", Boolean.valueOf(source.operationalEvidence().disrupted()));
      sources.add(encoded);
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("factionId", projection.company().factionId());
    result.put("normalizedSector", projection.company().normalizedSector());
    result.put("incomeKnownSumMinorUnits", Long.valueOf(projection.income().knownSumMinorUnits()));
    result.put("sources", sources);
    return result;
  }

  private static Map<String, Object> parseRoot(String response) {
    if (response == null) {
      throw new IllegalStateException("company observation response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("company observation response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("company observation response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("company observation schema is unsupported");
    }
    return root;
  }

  private static String requireDiagnostic(Object diagnostic, Object observations, Object batch) {
    if (observations != null
        || batch != null
        || !(diagnostic instanceof String)
        || ((String) diagnostic).trim().isEmpty()) {
      throw new IllegalStateException("company observation failure payload is not closed");
    }
    return (String) diagnostic;
  }

  private static List<CompanyMarketObservationV1> parseObservations(List<?> values) {
    List<CompanyMarketObservationV1> observations =
        new ArrayList<CompanyMarketObservationV1>(values.size());
    for (Object value : values) {
      observations.add(parseObservation(value));
    }
    return Collections.unmodifiableList(observations);
  }

  private static CompanyMarketObservationV1 parseObservation(Object value) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("company market observation entry is invalid");
    }
    Map<?, ?> observation = (Map<?, ?>) value;
    if (!observation.keySet().equals(OBSERVATION_FIELDS)) {
      throw new IllegalStateException("company market observation fields are not canonical");
    }
    Object ownerValue = observation.get("ownerFactionId");
    Optional<String> ownerFactionId =
        ownerValue == null
            ? Optional.<String>empty()
            : Optional.of(requireText(ownerValue, "ownerFactionId"));
    try {
      return new CompanyMarketObservationV1(
          requireText(observation.get("marketId"), "marketId"),
          requireText(observation.get("marketInstanceId"), "marketInstanceId"),
          requireText(observation.get("marketFingerprintHash"), "marketFingerprintHash"),
          ownerFactionId,
          parseOwnership(requireText(observation.get("ownership"), "ownership")),
          parseVisibility(requireText(observation.get("visibility"), "visibility")),
          requireText(observation.get("normalizedSector"), "normalizedSector"),
          requireBoolean(observation.get("sectorClassified"), "sectorClassified"),
          RatePpm.ofUnitInterval(requireLong(observation.get("coveragePpm"), "coveragePpm")),
          requireLong(observation.get("economicFlowProxy"), "economicFlowProxy"),
          requireLong(observation.get("assetProxy"), "assetProxy"),
          requireBoolean(observation.get("readable"), "readable"),
          requireBoolean(observation.get("activeEconomy"), "activeEconomy"),
          requireLong(observation.get("marketGeneration"), "marketGeneration"),
          requireBoolean(observation.get("replacementEvidence"), "replacementEvidence"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("company market observation violates Java contract", failure);
    }
  }

  private static CompanyObservationBatchV1 parseBatch(Map<?, ?> batch) {
    if (!batch.keySet().equals(BATCH_FIELDS)) {
      throw new IllegalStateException("company observation batch fields are not canonical");
    }
    Object deletionValues = batch.get("deletionEvidenceMarketIds");
    if (!(deletionValues instanceof List)) {
      throw new IllegalStateException("company observation deletion evidence is invalid");
    }
    Set<String> deletionIds = new TreeSet<String>();
    for (Object value : (List<?>) deletionValues) {
      deletionIds.add(requireText(value, "deletionMarketId"));
    }
    Object observationValues = batch.get("observations");
    if (!(observationValues instanceof List)) {
      throw new IllegalStateException("company observation batch observations are invalid");
    }
    List<CompanyMarketObservationV1> observations = parseObservations((List<?>) observationValues);
    try {
      return new CompanyObservationBatchV1(
          requireText(batch.get("scanId"), "scanId"),
          requireText(batch.get("idempotencyKey"), "idempotencyKey"),
          requireLong(batch.get("captureSequence"), "captureSequence"),
          requireLong(batch.get("gameDay"), "gameDay"),
          parseScanStatus(requireText(batch.get("scanStatus"), "scanStatus")),
          requireBoolean(batch.get("adapterEnabled"), "adapterEnabled"),
          requireBoolean(batch.get("baselineReady"), "baselineReady"),
          requireLong(batch.get("environmentGeneration"), "environmentGeneration"),
          requireText(batch.get("sourceObservationHash"), "sourceObservationHash"),
          observations,
          deletionIds);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("company observation batch violates Java contract", failure);
    }
  }

  private static CompanyMarketOwnership parseOwnership(String value) {
    if (!OWNERSHIPS.contains(value)) {
      throw new IllegalStateException("company observation ownership is unknown");
    }
    return CompanyMarketOwnership.valueOf(value);
  }

  private static CompanyMarketVisibility parseVisibility(String value) {
    if (!VISIBILITIES.contains(value)) {
      throw new IllegalStateException("company observation visibility is unknown");
    }
    return CompanyMarketVisibility.valueOf(value);
  }

  private static CompanyScanStatus parseScanStatus(String value) {
    if ("COMPLETE".equals(value)) {
      return CompanyScanStatus.COMPLETE;
    }
    if ("PARTIAL".equals(value)) {
      return CompanyScanStatus.PARTIAL;
    }
    if ("ABORTED".equals(value)) {
      return CompanyScanStatus.ABORTED;
    }
    throw new IllegalStateException("company observation scan status is unknown");
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("company observation " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("company observation " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("company observation " + label + " is invalid");
    }
    return ((Boolean) value).booleanValue();
  }

  private static Set<String> unmodifiableSet(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
