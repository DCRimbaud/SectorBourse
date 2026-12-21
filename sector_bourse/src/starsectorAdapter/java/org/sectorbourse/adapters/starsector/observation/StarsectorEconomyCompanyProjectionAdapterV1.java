/*
 * 职责：把政策、分类批次、目录和公司身份编码为 ABI102 请求，并严格还原 Rust 闭合 DTO。
 * 边界：只序列化、协议校验和 DTO 映射；不执行分组、资格、聚合、目录映射、优选或哈希计算。
 * 失败语义：Rust 拒绝、未知字段、类型错误、顺序不闭合或字段冲突时 fail closed。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyExclusionReasonV1;
import org.sectorbourse.contracts.equity.EconomyCompanyExclusionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionSourceV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.SettlementMode;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;

/** 经济公司投影与公司工具链接的 Starsector Rust ABI102 适配器。 */
public final class StarsectorEconomyCompanyProjectionAdapterV1 implements ProjectionPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final String OVERFLOW_DIAGNOSTIC = "SXB-EQUITY-PROJECTION-OVERFLOW";

  private static final Set<String> RESPONSE_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "diagnosticCode",
          "policy",
          "batch",
          "instrumentLink",
          "selectedIndices");
  private static final Set<String> POLICY_FIELDS =
      fields(
          "policyVersion",
          "eligibleRoles",
          "eligibleKinds",
          "allowPlayerOwned",
          "allowNonFunctional",
          "allowBuilding",
          "allowUpgrading",
          "policyHash");
  private static final Set<String> BATCH_FIELDS =
      fields(
          "inputClassificationHash",
          "inputClassificationCount",
          "policy",
          "companies",
          "exclusions",
          "projectionBatchHash");
  private static final Set<String> PROJECTION_FIELDS =
      fields(
          "company",
          "instrument",
          "aggregationKey",
          "role",
          "income",
          "upkeep",
          "disruption",
          "sources",
          "projectionHash");
  private static final Set<String> COMPANY_FIELDS =
      fields(
          "companyId",
          "aggregationKind",
          "factionId",
          "normalizedSector",
          "independentMarketId",
          "generation",
          "displayNameKey",
          "catalogOrigin");
  private static final Set<String> CATALOG_ORIGIN_FIELDS =
      fields("sourceModId", "factionId", "categoryId", "profileId");
  private static final Set<String> INSTRUMENT_FIELDS =
      fields("instrumentSpec", "listingGameDay", "linkHash");
  private static final Set<String> LINK_FIELDS =
      fields("company", "instrumentSpec", "listingGameDay", "linkHash");
  private static final Set<String> INSTRUMENT_SPEC_FIELDS =
      fields(
          "schemaVersion",
          "canonicalEncodingVersion",
          "instrumentId",
          "kind",
          "code",
          "lotSizeUnits",
          "tickSize",
          "expiryDay",
          "settlementMode",
          "marginPolicyId",
          "liquidityPolicyId",
          "displayNameKey",
          "status",
          "terminationPolicyId",
          "instrumentSpecHash");
  private static final Set<String> AGGREGATION_KEY_FIELDS =
      fields("kind", "factionId", "normalizedFactionId", "aggregationIdentity", "keyHash");
  private static final Set<String> METRIC_FIELDS =
      fields("knownSumMinorUnits", "sourceCount", "presentSourceCount", "aggregateHash");
  private static final Set<String> SOURCE_FIELDS =
      fields(
          "marketId",
          "classificationHash",
          "kind",
          "playerOwned",
          "functional",
          "disrupted",
          "building",
          "upgrading");
  private static final Set<String> EXCLUSION_FIELDS =
      fields(
          "reason",
          "marketId",
          "industryId",
          "classificationHash",
          "aggregationKeyHash",
          "exclusionHash");

  /** 生产单例。 */
  public static final StarsectorEconomyCompanyProjectionAdapterV1 INSTANCE =
      new StarsectorEconomyCompanyProjectionAdapterV1(
          SectorBourseNativeBridge::projectEconomyCompany);

  private final UnaryOperator<String> nativeCall;

  StarsectorEconomyCompanyProjectionAdapterV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public EconomyCompanyProjectionPolicyV1 canonicalPolicy(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      boolean allowPlayerOwned,
      boolean allowNonFunctional,
      boolean allowBuilding,
      boolean allowUpgrading) {
    Objects.requireNonNull(policyVersion, "policyVersion");
    Objects.requireNonNull(eligibleRoles, "eligibleRoles");
    Objects.requireNonNull(eligibleKinds, "eligibleKinds");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "POLICY");
    root.put(
        "policy",
        policyMap(
            policyVersion,
            eligibleRoles,
            eligibleKinds,
            allowPlayerOwned,
            allowNonFunctional,
            allowBuilding,
            allowUpgrading));
    PolicyResponse response = parsePolicyResponse(invoke(LiveRuntimeJsonWriteV1.write(root)));
    EconomyCompanyProjectionPolicyV1 policy = response.policy;
    if (!policy.policyVersion().equals(policyVersion.trim())
        || !policy.eligibleRoles().equals(eligibleRoles)
        || !policy.eligibleKinds().equals(eligibleKinds)
        || policy.allowPlayerOwned() != allowPlayerOwned
        || policy.allowNonFunctional() != allowNonFunctional
        || policy.allowBuilding() != allowBuilding
        || policy.allowUpgrading() != allowUpgrading) {
      throw new IllegalStateException("economy project policy response disagrees with request");
    }
    return policy;
  }

  /** {@inheritDoc} */
  @Override
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay) {
    Objects.requireNonNull(classifications, "classifications");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "PROJECT");
    root.put("classifications", classificationBatchMap(classifications));
    root.put("policy", policyMap(policy));
    root.put("catalog", catalogMap(companyCatalog));
    root.put("listingGameDay", Long.valueOf(listingGameDay));
    root.put("lotSizeUnits", Long.valueOf(1L));
    Map<String, Object> response = parseRoot(invoke(LiveRuntimeJsonWriteV1.write(root)));
    BatchResponse batchResponse = parseBatchResponse(response);
    if (batchResponse.batch == null) {
      throw new IllegalStateException("economy projection batch payload is missing");
    }
    String inputHash =
        requireText(batchResponse.batch.get("inputClassificationHash"), "inputClassificationHash");
    if (!inputHash.equals(classifications.classificationHash())) {
      throw new IllegalStateException("economy projection input classification hash differs");
    }
    int inputCount =
        requireInt(batchResponse.batch.get("inputClassificationCount"), "inputClassificationCount");
    if (inputCount != classifications.results().size()) {
      throw new IllegalStateException("economy projection input classification count differs");
    }
    List<EconomyCompanyProjectionV1> companies =
        parseProjections(batchResponse.batch.get("companies"));
    List<EconomyCompanyExclusionV1> exclusions =
        parseExclusions(batchResponse.batch.get("exclusions"));
    EconomyCompanyProjectionPolicyV1 responsePolicy =
        parsePolicy(batchResponse.batch.get("policy"));
    if (!samePolicy(policy, responsePolicy)) {
      throw new IllegalStateException("economy projection response policy disagrees with request");
    }
    String batchHash =
        requireText(batchResponse.batch.get("projectionBatchHash"), "projectionBatchHash");
    try {
      return new EconomyCompanyProjectionBatchV1(
          classifications, responsePolicy, companies, exclusions, batchHash);
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException("economy projection batch violates Java contract", failure);
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<EconomyCompanyProjectionV1> selectUniqueCatalogCompanies(
      List<EconomyCompanyProjectionV1> projections, CompanyCatalogV1 companyCatalog) {
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    List<Map<String, Object>> encoded = new ArrayList<Map<String, Object>>(projections.size());
    for (EconomyCompanyProjectionV1 projection : projections) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("company", companyMap(Objects.requireNonNull(projection, "projection").company()));
      item.put("incomeKnownSumMinorUnits", Long.valueOf(projection.income().knownSumMinorUnits()));
      item.put("projectionHash", projection.projectionHash());
      encoded.add(item);
    }
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "SELECT_CATALOG");
    root.put("projections", encoded);
    root.put("catalog", catalogMap(companyCatalog));
    Map<String, Object> response = parseRoot(invoke(LiveRuntimeJsonWriteV1.write(root)));
    ChildPayloads payloads = childPayloads(response, "SELECTED");
    if (payloads.selectedIndices == null) {
      throw new IllegalStateException("economy catalog selection indices are missing");
    }
    if (!(payloads.selectedIndices instanceof List)) {
      throw new IllegalStateException("economy catalog selection indices are invalid");
    }
    Set<Integer> seen = new LinkedHashSet<Integer>();
    List<EconomyCompanyProjectionV1> selected =
        new ArrayList<EconomyCompanyProjectionV1>(((List<?>) payloads.selectedIndices).size());
    for (Object value : (List<?>) payloads.selectedIndices) {
      long parsed = requireLong(value, "selectedIndex");
      if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
        throw new IllegalStateException("economy catalog selection index is out of range");
      }
      int index = (int) parsed;
      if (index < 0 || index >= projections.size() || !seen.add(Integer.valueOf(index))) {
        throw new IllegalStateException("economy catalog selection index is out of range");
      }
      selected.add(projections.get(index));
    }
    return Collections.unmodifiableList(selected);
  }

  /** {@inheritDoc} */
  @Override
  public EquityInstrumentLinkV1 createInstrumentLink(
      CompanyIdentityV1 company,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      long lotSizeUnits) {
    Objects.requireNonNull(company, "company");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", "LINK");
    root.put("company", companyMap(company));
    root.put("catalog", catalogMap(companyCatalog));
    root.put("listingGameDay", Long.valueOf(listingGameDay));
    root.put("lotSizeUnits", Long.valueOf(lotSizeUnits));
    Map<String, Object> response = parseRoot(invoke(LiveRuntimeJsonWriteV1.write(root)));
    ChildPayloads payloads = childPayloads(response, "LINKED");
    if (payloads.instrumentLink == null) {
      throw new IllegalStateException("economy instrument link payload is missing");
    }
    return parseInstrumentLink(payloads.instrumentLink);
  }

  private String invoke(String request) {
    try {
      return nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("economy company projection native call failed", failure);
    }
  }

  static Map<String, Object> policyMap(EconomyCompanyProjectionPolicyV1 policy) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("policyVersion", policy.policyVersion());
    map.put("eligibleRoles", enumNames(policy.eligibleRoles()));
    map.put("eligibleKinds", enumNames(policy.eligibleKinds()));
    map.put("allowPlayerOwned", Boolean.valueOf(policy.allowPlayerOwned()));
    map.put("allowNonFunctional", Boolean.valueOf(policy.allowNonFunctional()));
    map.put("allowBuilding", Boolean.valueOf(policy.allowBuilding()));
    map.put("allowUpgrading", Boolean.valueOf(policy.allowUpgrading()));
    return map;
  }

  private static Map<String, Object> policyMap(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      boolean allowPlayerOwned,
      boolean allowNonFunctional,
      boolean allowBuilding,
      boolean allowUpgrading) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("policyVersion", policyVersion);
    map.put("eligibleRoles", enumNames(eligibleRoles));
    map.put("eligibleKinds", enumNames(eligibleKinds));
    map.put("allowPlayerOwned", Boolean.valueOf(allowPlayerOwned));
    map.put("allowNonFunctional", Boolean.valueOf(allowNonFunctional));
    map.put("allowBuilding", Boolean.valueOf(allowBuilding));
    map.put("allowUpgrading", Boolean.valueOf(allowUpgrading));
    return map;
  }

  static Map<String, Object> classificationBatchMap(EconomySectorClassificationBatchV1 batch) {
    List<Map<String, Object>> results = new ArrayList<Map<String, Object>>(batch.results().size());
    for (EconomySectorClassificationV1 result : batch.results()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("classificationHash", result.classificationHash());
      item.put("status", result.status().name());
      item.put("role", result.role().name());
      item.put("aggregationKey", aggregationKeyMap(result.aggregationKey()));
      item.put("observation", observationMap(result.observation()));
      results.add(item);
    }
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("classificationHash", batch.classificationHash());
    map.put("results", results);
    return map;
  }

  private static Map<String, Object> aggregationKeyMap(EconomyAggregationKeyV1 key) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("kind", key.kind().name());
    map.put("factionId", key.factionId());
    map.put("normalizedFactionId", key.normalizedFactionId());
    map.put("aggregationIdentity", key.aggregationIdentity());
    map.put("keyHash", key.keyHash());
    return map;
  }

  private static Map<String, Object> observationMap(EconomyIndustryObservationV1 observation) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("marketId", observation.marketId());
    map.put("factionId", observation.factionId());
    map.put("normalizedFactionId", observation.normalizedFactionId());
    map.put("industryId", observation.industryId());
    map.put("normalizedIndustryId", observation.normalizedIndustryId());
    map.put("sourceQuantity", optionalLong(observation.sourceQuantity()));
    map.put("kind", observation.kind().name());
    map.put("playerOwned", Boolean.valueOf(observation.operationalEvidence().playerOwned()));
    map.put("functional", Boolean.valueOf(observation.operationalEvidence().functional()));
    map.put("disrupted", Boolean.valueOf(observation.operationalEvidence().disrupted()));
    map.put("building", Boolean.valueOf(observation.operationalEvidence().building()));
    map.put("upgrading", Boolean.valueOf(observation.operationalEvidence().upgrading()));
    map.put("incomeMinorUnits", optionalLong(observation.incomeMinorUnits()));
    map.put("upkeepMinorUnits", optionalLong(observation.upkeepMinorUnits()));
    map.put("disruptedDaysMilli", optionalLong(observation.disruptedDaysMilli()));
    map.put("permanentDamageMinorUnits", optionalLong(observation.permanentDamageMinorUnits()));
    map.put("restartCostMinorUnits", optionalLong(observation.restartCostMinorUnits()));
    map.put("observationHash", observation.observationHash());
    return map;
  }

  static List<Map<String, Object>> catalogMap(CompanyCatalogV1 catalog) {
    List<Map<String, Object>> entries =
        new ArrayList<Map<String, Object>>(catalog.entries().size());
    for (CompanyCatalogEntryV1 entry : catalog.entries()) {
      Map<String, Object> map = new LinkedHashMap<String, Object>();
      map.put("companyId", entry.companyId());
      map.put("profileId", entry.profileId());
      map.put("sourceModId", entry.sourceModId());
      map.put("factionId", entry.factionId());
      map.put("categoryId", entry.categoryId());
      map.put("chineseName", entry.chineseName());
      map.put("englishName", entry.englishName());
      map.put("ticker", entry.ticker());
      map.put("catalogSource", entry.catalogSource());
      map.put("runtimeState", entry.runtimeState());
      map.put("displayNameOverride", entry.displayNameOverride().orElse(null));
      entries.add(map);
    }
    return entries;
  }

  private static Map<String, Object> companyMap(CompanyIdentityV1 company) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("companyId", company.companyId());
    map.put("aggregationKind", company.aggregationKind().name());
    map.put("factionId", company.factionId());
    map.put("normalizedSector", company.normalizedSector());
    map.put("independentMarketId", company.independentMarketId().orElse(null));
    map.put("generation", Long.valueOf(company.generation()));
    map.put("displayNameKey", company.displayNameKey());
    Map<String, Object> origin = null;
    if (company.catalogOrigin().isPresent()) {
      CompanyCatalogOriginV1 value = company.catalogOrigin().get();
      origin = new LinkedHashMap<String, Object>();
      origin.put("sourceModId", value.sourceModId());
      origin.put("factionId", value.factionId());
      origin.put("categoryId", value.categoryId());
      origin.put("profileId", value.profileId());
    }
    map.put("catalogOrigin", origin);
    return map;
  }

  private static List<String> enumNames(Set<? extends Enum<?>> values) {
    List<String> names = new ArrayList<String>(values.size());
    for (Enum<?> value : values) {
      names.add(value.name());
    }
    return names;
  }

  private static Long optionalLong(OptionalLong value) {
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static Map<String, Object> parseRoot(String response) {
    if (response == null) {
      throw new IllegalStateException("economy company projection response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "economy company projection response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException(
          "economy company projection response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("economy company projection schema is unsupported");
    }
    return root;
  }

  private static ChildPayloads childPayloads(Map<String, Object> root, String expectedStatus) {
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object policy = root.get("policy");
    Object batch = root.get("batch");
    Object instrumentLink = root.get("instrumentLink");
    Object selectedIndices = root.get("selectedIndices");
    if ("INVALID_INPUT".equals(status)) {
      if (policy != null
          || batch != null
          || instrumentLink != null
          || selectedIndices != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("economy company projection failure payload is not closed");
      }
      String code = (String) diagnostic;
      if (OVERFLOW_DIAGNOSTIC.equals(code)) {
        throw new ArithmeticException(code);
      }
      if ("SXB-EQUITY-PROJECTION-INPUT".equals(code)) {
        throw new IllegalArgumentException(code);
      }
      throw new IllegalStateException(code);
    }
    if (!expectedStatus.equals(status) || diagnostic != null) {
      throw new IllegalStateException("economy company projection success status is invalid");
    }
    return new ChildPayloads(policy, batch, instrumentLink, selectedIndices);
  }

  private static PolicyResponse parsePolicyResponse(String response) {
    Map<String, Object> root = parseRoot(response);
    ChildPayloads payloads = childPayloads(root, "POLICY_READY");
    if (payloads.policy == null
        || payloads.batch != null
        || payloads.instrumentLink != null
        || payloads.selectedIndices != null) {
      throw new IllegalStateException("economy policy response payload is not closed");
    }
    return new PolicyResponse(parsePolicy(payloads.policy));
  }

  private static BatchResponse parseBatchResponse(Map<String, Object> root) {
    ChildPayloads payloads = childPayloads(root, "PROJECTED");
    if (payloads.batch == null
        || payloads.policy != null
        || payloads.instrumentLink != null
        || payloads.selectedIndices != null
        || !(payloads.batch instanceof Map)) {
      throw new IllegalStateException("economy projection batch payload is not closed");
    }
    Map<?, ?> batch = (Map<?, ?>) payloads.batch;
    if (!batch.keySet().equals(BATCH_FIELDS)) {
      throw new IllegalStateException("economy projection batch fields are not canonical");
    }
    return new BatchResponse(batch);
  }

  private static EconomyCompanyProjectionPolicyV1 parsePolicy(Object value) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("economy projection policy is not an object");
    }
    Map<?, ?> map = (Map<?, ?>) value;
    if (!map.keySet().equals(POLICY_FIELDS)) {
      throw new IllegalStateException("economy projection policy fields are not canonical");
    }
    Set<EconomySectorRoleV1> roles =
        enumSet(map.get("eligibleRoles"), EconomySectorRoleV1.class, "eligibleRoles");
    Set<EconomyIndustryKindV1> kinds =
        enumSet(map.get("eligibleKinds"), EconomyIndustryKindV1.class, "eligibleKinds");
    try {
      return new EconomyCompanyProjectionPolicyV1(
          requireText(map.get("policyVersion"), "policyVersion"),
          roles,
          kinds,
          requireBoolean(map.get("allowPlayerOwned"), "allowPlayerOwned"),
          requireBoolean(map.get("allowNonFunctional"), "allowNonFunctional"),
          requireBoolean(map.get("allowBuilding"), "allowBuilding"),
          requireBoolean(map.get("allowUpgrading"), "allowUpgrading"),
          requireText(map.get("policyHash"), "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy projection policy violates Java contract", failure);
    }
  }

  private static List<EconomyCompanyProjectionV1> parseProjections(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("economy projection companies is not an array");
    }
    List<?> raw = (List<?>) value;
    List<EconomyCompanyProjectionV1> companies =
        new ArrayList<EconomyCompanyProjectionV1>(raw.size());
    String previousId = null;
    long previousGeneration = Long.MIN_VALUE;
    for (Object item : raw) {
      EconomyCompanyProjectionV1 projection = parseProjection(item);
      String companyId = projection.company().companyId();
      if (previousId != null
          && (previousId.compareTo(companyId) > 0
              || previousId.equals(companyId)
                  && previousGeneration > projection.company().generation())) {
        throw new IllegalStateException("economy projection companies are not canonical order");
      }
      companies.add(projection);
      previousId = companyId;
      previousGeneration = projection.company().generation();
    }
    return companies;
  }

  private static EconomyCompanyProjectionV1 parseProjection(Object value) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("economy projection entry is invalid");
    }
    Map<?, ?> map = (Map<?, ?>) value;
    if (!map.keySet().equals(PROJECTION_FIELDS)) {
      throw new IllegalStateException("economy projection entry fields are not canonical");
    }
    try {
      CompanyIdentityV1 company = parseCompany(map.get("company"));
      EquityInstrumentLinkV1 instrument = parseProjectionInstrument(map.get("instrument"), company);
      EconomyAggregationKeyV1 aggregationKey =
          EconomyAggregationKeyV1.fromCanonicalFields(
              parseAggregationKind(map.get("aggregationKey")),
              requireText(requireMap(map.get("aggregationKey")).get("factionId"), "factionId"),
              requireText(
                  requireMap(map.get("aggregationKey")).get("normalizedFactionId"),
                  "normalizedFactionId"),
              requireText(
                  requireMap(map.get("aggregationKey")).get("aggregationIdentity"),
                  "aggregationIdentity"),
              requireText(requireMap(map.get("aggregationKey")).get("keyHash"), "keyHash"));
      EconomySectorRoleV1 role = EconomySectorRoleV1.valueOf(requireText(map.get("role"), "role"));
      EconomyMetricAggregateV1 income = parseMetric(map.get("income"));
      EconomyMetricAggregateV1 upkeep = parseMetric(map.get("upkeep"));
      EconomyMetricAggregateV1 disruption = parseMetric(map.get("disruption"));
      List<EconomyCompanyProjectionSourceV1> sources = parseSources(map.get("sources"));
      return new EconomyCompanyProjectionV1(
          company,
          instrument,
          aggregationKey,
          role,
          income,
          upkeep,
          disruption,
          sources,
          requireText(map.get("projectionHash"), "projectionHash"));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException("economy projection entry violates Java contract", failure);
    }
  }

  private static EquityInstrumentLinkV1 parseProjectionInstrument(
      Object value, CompanyIdentityV1 company) {
    Map<?, ?> map = requireMap(value);
    if (!map.keySet().equals(INSTRUMENT_FIELDS)) {
      throw new IllegalStateException("economy projection instrument fields are not canonical");
    }
    return new EquityInstrumentLinkV1(
        company,
        parseInstrumentSpec(map.get("instrumentSpec")),
        requireLong(map.get("listingGameDay"), "listingGameDay"),
        requireText(map.get("linkHash"), "linkHash"));
  }

  static EquityInstrumentLinkV1 parseInstrumentLink(Object value) {
    Map<?, ?> map = requireMap(value);
    if (!map.keySet().equals(LINK_FIELDS)) {
      throw new IllegalStateException("economy instrument link fields are not canonical");
    }
    try {
      return new EquityInstrumentLinkV1(
          parseCompany(map.get("company")),
          parseInstrumentSpec(map.get("instrumentSpec")),
          requireLong(map.get("listingGameDay"), "listingGameDay"),
          requireText(map.get("linkHash"), "linkHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy instrument link violates Java contract", failure);
    }
  }

  private static InstrumentSpec parseInstrumentSpec(Object value) {
    Map<?, ?> map = requireMap(value);
    if (!map.keySet().equals(INSTRUMENT_SPEC_FIELDS)) {
      throw new IllegalStateException("economy instrument spec fields are not canonical");
    }
    try {
      OptionalLong expiry = optionalLong(map.get("expiryDay"));
      Optional<String> termination = optionalString(map.get("terminationPolicyId"));
      return InstrumentSpec.fromCanonicalFields(
          requireInt(map.get("schemaVersion"), "schemaVersion"),
          requireInt(map.get("canonicalEncodingVersion"), "canonicalEncodingVersion"),
          requireText(map.get("instrumentId"), "instrumentId"),
          InstrumentKind.valueOf(requireText(map.get("kind"), "kind")),
          requireText(map.get("code"), "code"),
          Quantity.ofUnits(requireLong(map.get("lotSizeUnits"), "lotSizeUnits")),
          Price.ofRaw(requireLong(map.get("tickSize"), "tickSize")),
          expiry,
          SettlementMode.valueOf(requireText(map.get("settlementMode"), "settlementMode")),
          requireText(map.get("marginPolicyId"), "marginPolicyId"),
          requireText(map.get("liquidityPolicyId"), "liquidityPolicyId"),
          requireText(map.get("displayNameKey"), "displayNameKey"),
          InstrumentStatus.valueOf(requireText(map.get("status"), "status")),
          termination,
          requireText(map.get("instrumentSpecHash"), "instrumentSpecHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy instrument spec violates Java contract", failure);
    }
  }

  private static List<EconomyCompanyProjectionSourceV1> parseSources(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("economy projection sources is not an array");
    }
    List<EconomyCompanyProjectionSourceV1> sources =
        new ArrayList<EconomyCompanyProjectionSourceV1>(((List<?>) value).size());
    String previousMarket = null;
    String previousHash = null;
    for (Object item : (List<?>) value) {
      Map<?, ?> map = requireMap(item);
      if (!map.keySet().equals(SOURCE_FIELDS)) {
        throw new IllegalStateException("economy projection source fields are not canonical");
      }
      String market = requireText(map.get("marketId"), "marketId");
      String hash = requireText(map.get("classificationHash"), "classificationHash");
      if (previousMarket != null
          && (previousMarket.compareTo(market) > 0
              || previousMarket.equals(market) && previousHash.compareTo(hash) > 0)) {
        throw new IllegalStateException("economy projection sources are not canonical order");
      }
      sources.add(
          new EconomyCompanyProjectionSourceV1(
              market,
              hash,
              parseIndustryKind(requireText(map.get("kind"), "kind")),
              new EconomyIndustryOperationalEvidenceV1(
                  requireBoolean(map.get("playerOwned"), "playerOwned"),
                  requireBoolean(map.get("functional"), "functional"),
                  requireBoolean(map.get("disrupted"), "disrupted"),
                  requireBoolean(map.get("building"), "building"),
                  requireBoolean(map.get("upgrading"), "upgrading"))));
      previousMarket = market;
      previousHash = hash;
    }
    return sources;
  }

  private static EconomyMetricAggregateV1 parseMetric(Object value) {
    Map<?, ?> map = requireMap(value);
    if (!map.keySet().equals(METRIC_FIELDS)) {
      throw new IllegalStateException("economy metric fields are not canonical");
    }
    try {
      return new EconomyMetricAggregateV1(
          requireLong(map.get("knownSumMinorUnits"), "knownSumMinorUnits"),
          requireInt(map.get("sourceCount"), "sourceCount"),
          requireInt(map.get("presentSourceCount"), "presentSourceCount"),
          requireText(map.get("aggregateHash"), "aggregateHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy metric violates Java contract", failure);
    }
  }

  private static List<EconomyCompanyExclusionV1> parseExclusions(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("economy projection exclusions is not an array");
    }
    List<EconomyCompanyExclusionV1> exclusions =
        new ArrayList<EconomyCompanyExclusionV1>(((List<?>) value).size());
    String previousMarket = null;
    String previousIndustry = null;
    String previousReason = null;
    for (Object item : (List<?>) value) {
      Map<?, ?> map = requireMap(item);
      if (!map.keySet().equals(EXCLUSION_FIELDS)) {
        throw new IllegalStateException("economy exclusion fields are not canonical");
      }
      String reason = requireText(map.get("reason"), "reason");
      String market = requireText(map.get("marketId"), "marketId");
      String industry = requireText(map.get("industryId"), "industryId");
      if (previousMarket != null
          && (previousMarket.compareTo(market) > 0
              || previousMarket.equals(market) && previousIndustry.compareTo(industry) > 0
              || previousMarket.equals(market)
                  && previousIndustry.equals(industry)
                  && previousReason.compareTo(reason) > 0)) {
        throw new IllegalStateException("economy exclusions are not canonical order");
      }
      try {
        exclusions.add(
            new EconomyCompanyExclusionV1(
                EconomyCompanyExclusionReasonV1.valueOf(reason),
                market,
                industry,
                requireText(map.get("classificationHash"), "classificationHash"),
                requireText(map.get("aggregationKeyHash"), "aggregationKeyHash"),
                requireText(map.get("exclusionHash"), "exclusionHash")));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("economy exclusion violates Java contract", failure);
      }
      previousMarket = market;
      previousIndustry = industry;
      previousReason = reason;
    }
    return exclusions;
  }

  private static CompanyIdentityV1 parseCompany(Object value) {
    Map<?, ?> map = requireMap(value);
    if (!map.keySet().equals(COMPANY_FIELDS)) {
      throw new IllegalStateException("economy company fields are not canonical");
    }
    try {
      CompanyAggregationKindV1 kind =
          CompanyAggregationKindV1.valueOf(
              requireText(map.get("aggregationKind"), "aggregationKind"));
      Optional<CompanyCatalogOriginV1> origin;
      Object originValue = map.get("catalogOrigin");
      if (originValue == null) {
        origin = Optional.empty();
      } else {
        Map<?, ?> originMap = requireMap(originValue);
        if (!originMap.keySet().equals(CATALOG_ORIGIN_FIELDS)) {
          throw new IllegalStateException(
              "economy company catalog origin fields are not canonical");
        }
        origin =
            Optional.of(
                new CompanyCatalogOriginV1(
                    requireText(originMap.get("sourceModId"), "sourceModId"),
                    requireText(originMap.get("factionId"), "factionId"),
                    requireText(originMap.get("categoryId"), "categoryId"),
                    requireText(originMap.get("profileId"), "profileId")));
      }
      return CompanyIdentityV1.fromCanonicalFields(
          requireText(map.get("companyId"), "companyId"),
          kind,
          requireText(map.get("factionId"), "factionId"),
          requireText(map.get("normalizedSector"), "normalizedSector"),
          optionalString(map.get("independentMarketId")),
          requireLong(map.get("generation"), "generation"),
          requireText(map.get("displayNameKey"), "displayNameKey"),
          origin);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy company violates Java contract", failure);
    }
  }

  private static EconomyAggregationKindV1 parseAggregationKind(Object value) {
    Map<?, ?> map = requireMap(value);
    if (!map.keySet().equals(AGGREGATION_KEY_FIELDS)) {
      throw new IllegalStateException("economy aggregation key fields are not canonical");
    }
    String kind = requireText(map.get("kind"), "aggregationKind");
    if ("FACTION_SECTOR".equals(kind)) {
      return EconomyAggregationKindV1.FACTION_SECTOR;
    }
    if ("FACTION_UNCLASSIFIED_INDUSTRY".equals(kind)) {
      return EconomyAggregationKindV1.FACTION_UNCLASSIFIED_INDUSTRY;
    }
    throw new IllegalStateException("economy aggregation kind is unknown");
  }

  private static EconomyIndustryKindV1 parseIndustryKind(String value) {
    if ("INDUSTRY".equals(value)) {
      return EconomyIndustryKindV1.INDUSTRY;
    }
    if ("STRUCTURE".equals(value)) {
      return EconomyIndustryKindV1.STRUCTURE;
    }
    if ("OTHER".equals(value)) {
      return EconomyIndustryKindV1.OTHER;
    }
    if ("UNKNOWN".equals(value)) {
      return EconomyIndustryKindV1.UNKNOWN;
    }
    throw new IllegalStateException("economy industry kind is unknown");
  }

  private static <E extends Enum<E>> Set<E> enumSet(Object value, Class<E> type, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("economy projection " + label + " is not an array");
    }
    Set<E> values = EnumSet.noneOf(type);
    for (Object item : (List<?>) value) {
      E parsed;
      try {
        parsed = Enum.valueOf(type, requireText(item, label));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("economy projection enum is unknown", failure);
      }
      if (!values.add(parsed)) {
        throw new IllegalStateException("economy projection enum set contains duplicates");
      }
    }
    return Collections.unmodifiableSet(values);
  }

  private static boolean samePolicy(
      EconomyCompanyProjectionPolicyV1 left, EconomyCompanyProjectionPolicyV1 right) {
    return left.policyVersion().equals(right.policyVersion())
        && left.eligibleRoles().equals(right.eligibleRoles())
        && left.eligibleKinds().equals(right.eligibleKinds())
        && left.allowPlayerOwned() == right.allowPlayerOwned()
        && left.allowNonFunctional() == right.allowNonFunctional()
        && left.allowBuilding() == right.allowBuilding()
        && left.allowUpgrading() == right.allowUpgrading()
        && left.policyHash().equals(right.policyHash());
  }

  private static Map<?, ?> requireMap(Object value) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("economy projection payload is not an object");
    }
    return (Map<?, ?>) value;
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("economy projection " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("economy projection " + label + " is not an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException("economy projection " + label + " is out of range");
    }
    return (int) parsed;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("economy projection " + label + " is not a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static Optional<String> optionalString(Object value) {
    return value == null
        ? Optional.<String>empty()
        : Optional.of(requireText(value, "optional text"));
  }

  private static OptionalLong optionalLong(Object value) {
    return value == null
        ? OptionalLong.empty()
        : OptionalLong.of(requireLong(value, "optional integer"));
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }

  private static final class PolicyResponse {
    private final EconomyCompanyProjectionPolicyV1 policy;

    private PolicyResponse(EconomyCompanyProjectionPolicyV1 policy) {
      this.policy = policy;
    }
  }

  private static final class BatchResponse {
    private final Map<?, ?> batch;

    private BatchResponse(Map<?, ?> batch) {
      this.batch = batch;
    }
  }

  private static final class ChildPayloads {
    private final Object policy;
    private final Object batch;
    private final Object instrumentLink;
    private final Object selectedIndices;

    private ChildPayloads(
        Object policy, Object batch, Object instrumentLink, Object selectedIndices) {
      this.policy = policy;
      this.batch = batch;
      this.instrumentLink = instrumentLink;
      this.selectedIndices = selectedIndices;
    }
  }
}
