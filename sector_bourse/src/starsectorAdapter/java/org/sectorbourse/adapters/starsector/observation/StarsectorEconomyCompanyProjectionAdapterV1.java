/*
 * 职责：把政策、分类批次、目录和公司身份映射为生成 ABI102 typed DTO，并还原 Rust 闭合 DTO。
 * 边界：只做字段映射；不执行分组、资格、聚合、目录映射、优选或哈希计算。
 * 失败语义：Rust 拒绝、顺序不闭合或字段冲突时 fail closed。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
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
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEconomyCompanyProjectionAggregationKeyRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionAggregationKeyViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionBatchViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionCatalogOriginRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionCatalogOriginViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionClassificationBatchRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionClassificationRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionCompanyIdentityRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionCompanyViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionExclusionViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionInstrumentLinkViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionInstrumentSpecViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionMetricViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionMobileIncomeAdjustmentRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionObservationRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionPolicyRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionPolicyViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionProjectionInstrumentViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionProjectionRequestV1KindV1;
import sxb.protocol.SxbEconomyCompanyProjectionProjectionViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionSelectionRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionSourceViewV1T;
import sxb.protocol.SxbOp102ProjectEconomyCompanyRequestV1T;
import sxb.protocol.SxbOp102ProjectEconomyCompanyResultV1T;

/** 经济公司投影与公司工具链接的 Starsector Rust ABI102 适配器。 */
public final class StarsectorEconomyCompanyProjectionAdapterV1 {
  private static final String OVERFLOW_DIAGNOSTIC = "SXB-EQUITY-PROJECTION-OVERFLOW";

  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp102ProjectEconomyCompanyRequestV1T request);
  }

  /** 生产单例。 */
  public static final StarsectorEconomyCompanyProjectionAdapterV1 INSTANCE =
      new StarsectorEconomyCompanyProjectionAdapterV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_ECONOMY_COMPANY,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "economy-company:" + request.getTag()));

  private final Delivery delivery;

  StarsectorEconomyCompanyProjectionAdapterV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  /** 通过 Rust 规范化公司投影策略。 */
  public EconomyCompanyProjectionPolicyV1 canonicalPolicy(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      boolean allowPlayerOwned,
      boolean allowNonFunctional,
      boolean allowBuilding,
      boolean allowUpgrading) {
    SxbOp102ProjectEconomyCompanyRequestV1T request = new SxbOp102ProjectEconomyCompanyRequestV1T();
    request.setTag(SxbEconomyCompanyProjectionProjectionRequestV1KindV1.Policy);
    request.setPolicy(
        encodePolicy(
            policyVersion,
            eligibleRoles,
            eligibleKinds,
            allowPlayerOwned,
            allowNonFunctional,
            allowBuilding,
            allowUpgrading));
    ResponseEnvelopeV1T response = invoke(request);
    requireExpectedStatus(response, LiveStatus.POLICY_READY);
    SxbOp102ProjectEconomyCompanyResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp102(response);
    requireClosedChildren(result, true, false, false, false);
    EconomyCompanyProjectionPolicyV1 policy = decodePolicy(result.getPolicy());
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

  /** 通过 Rust 投影分类批次。 */
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay) {
    return project(
        classifications,
        policy,
        companyCatalog,
        listingGameDay,
        Collections.<String, Long>emptyMap(),
        Collections.<String>emptyList());
  }

  /** 通过 Rust 投影分类批次，并叠加已提交移动经营收入增量。 */
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      Map<String, Long> mobileIncomeAdjustments) {
    return project(
        classifications,
        policy,
        companyCatalog,
        listingGameDay,
        mobileIncomeAdjustments,
        Collections.<String>emptyList());
  }

  /** 通过 Rust 投影固定市场批次，并把指定移动市场从固定覆盖中排除后叠加已提交移动经营收入。 */
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      Map<String, Long> mobileIncomeAdjustments,
      Collection<String> mobileMarketIds) {
    Objects.requireNonNull(classifications, "classifications");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(mobileIncomeAdjustments, "mobileIncomeAdjustments");
    Objects.requireNonNull(mobileMarketIds, "mobileMarketIds");
    SxbOp102ProjectEconomyCompanyRequestV1T request = new SxbOp102ProjectEconomyCompanyRequestV1T();
    request.setTag(SxbEconomyCompanyProjectionProjectionRequestV1KindV1.Project);
    request.setClassifications(encodeClassificationBatch(classifications));
    request.setPolicy(encodePolicy(policy));
    request.setCatalog(encodeCatalog(companyCatalog));
    request.setListingGameDay(listingGameDay);
    request.setLotSizeUnits(1L);
    request.setMobileIncomeAdjustments(encodeMobileIncomeAdjustments(mobileIncomeAdjustments));
    request.setMobileMarketIds(encodeMobileMarketIds(mobileMarketIds));
    ResponseEnvelopeV1T response = invoke(request);
    requireExpectedStatus(response, LiveStatus.PROJECTED);
    SxbOp102ProjectEconomyCompanyResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp102(response);
    requireClosedChildren(result, false, true, false, false);
    return decodeBatch(result.getBatch(), classifications, policy, !mobileMarketIds.isEmpty());
  }

  /** 把公司身份到收入增量的映射编码为确定性 Rust 协议数组。 */
  public static SxbEconomyCompanyProjectionMobileIncomeAdjustmentRequestV1T[]
      encodeMobileIncomeAdjustments(Map<String, Long> adjustments) {
    Objects.requireNonNull(adjustments, "adjustments");
    TreeMap<String, Long> ordered = new TreeMap<String, Long>();
    for (Map.Entry<String, Long> entry : adjustments.entrySet()) {
      String companyId = Objects.requireNonNull(entry.getKey(), "companyId").trim();
      Long value = Objects.requireNonNull(entry.getValue(), "extraIncomeMinorUnits");
      if (companyId.isEmpty() || value.longValue() < 0L || ordered.put(companyId, value) != null) {
        throw new IllegalArgumentException("mobile income adjustment is invalid");
      }
    }
    SxbEconomyCompanyProjectionMobileIncomeAdjustmentRequestV1T[] encoded =
        new SxbEconomyCompanyProjectionMobileIncomeAdjustmentRequestV1T[ordered.size()];
    int index = 0;
    for (Map.Entry<String, Long> entry : ordered.entrySet()) {
      SxbEconomyCompanyProjectionMobileIncomeAdjustmentRequestV1T item =
          new SxbEconomyCompanyProjectionMobileIncomeAdjustmentRequestV1T();
      item.setCompanyId(entry.getKey());
      item.setExtraIncomeMinorUnits(entry.getValue());
      encoded[index++] = item;
    }
    return encoded;
  }

  /** 把移动市场标识编码为按字典序排列且无重复的 Rust 协议数组。 */
  public static String[] encodeMobileMarketIds(Collection<String> mobileMarketIds) {
    Objects.requireNonNull(mobileMarketIds, "mobileMarketIds");
    java.util.TreeSet<String> ordered = new java.util.TreeSet<String>();
    for (String value : mobileMarketIds) {
      String checked = Objects.requireNonNull(value, "mobileMarketId").trim();
      if (checked.isEmpty() || !ordered.add(checked)) {
        throw new IllegalArgumentException("mobile market id is invalid or duplicated");
      }
    }
    return ordered.toArray(new String[0]);
  }

  /** 从 Rust committed 生命周期状态原样提取已上市公司的移动经营收入增量。 */
  public static Map<String, Long> committedMobileIncomeAdjustments(
      Iterable<CompanyLifecycleStateV1> states) {
    Objects.requireNonNull(states, "states");
    TreeMap<String, Long> ordered = new TreeMap<String, Long>();
    Set<String> seenCompanyIds = new LinkedHashSet<String>();
    for (CompanyLifecycleStateV1 state : states) {
      CompanyLifecycleStateV1 checked = Objects.requireNonNull(state, "companyState");
      String companyId = checked.identity().companyId();
      if (!seenCompanyIds.add(companyId)) {
        throw new IllegalArgumentException("duplicate committed company state " + companyId);
      }
      long adjustment = checked.mobileEconomicFlowProxy();
      if (adjustment < 0L) {
        throw new IllegalArgumentException("mobile income adjustment must be non-negative");
      }
      if (checked.listed() && adjustment > 0L) {
        ordered.put(companyId, Long.valueOf(adjustment));
      }
    }
    return Collections.unmodifiableMap(ordered);
  }

  /** 解码并闭合校验公司投影批次；ABI102 与 ABI126 的复用结果共用此入口。 */
  static EconomyCompanyProjectionBatchV1 decodeBatch(
      SxbEconomyCompanyProjectionBatchViewV1T batch,
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy) {
    return decodeBatch(batch, classifications, policy, false);
  }

  /** 解码公司投影批次；移动市场被 Rust 从固定分类中排除后，响应携带筛选后的分类哈希和数量， 此处核对数量不超过输入且仅在没有筛选时要求原哈希逐字相等。 */
  static EconomyCompanyProjectionBatchV1 decodeBatch(
      SxbEconomyCompanyProjectionBatchViewV1T batch,
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      boolean mobileMarketsMayBeExcluded) {
    Objects.requireNonNull(classifications, "classifications");
    Objects.requireNonNull(policy, "policy");
    if (batch == null) {
      throw new IllegalStateException("economy projection batch is missing");
    }
    String inputHash = requireText(batch.getInputClassificationHash(), "inputClassificationHash");
    int inputCount = checkedInt(batch.getInputClassificationCount(), "inputClassificationCount");
    boolean unchangedInput =
        inputCount == classifications.results().size()
            && inputHash.equals(classifications.classificationHash());
    if (!mobileMarketsMayBeExcluded && !unchangedInput) {
      throw new IllegalStateException("economy projection input classification hash differs");
    }
    if (inputCount < 0 || inputCount > classifications.results().size()) {
      throw new IllegalStateException("economy projection input classification count differs");
    }
    if (mobileMarketsMayBeExcluded
        && inputCount == classifications.results().size()
        && !unchangedInput) {
      throw new IllegalStateException("economy projection unfiltered input hash differs");
    }
    EconomyCompanyProjectionPolicyV1 responsePolicy = decodePolicy(batch.getPolicy());
    if (!samePolicy(policy, responsePolicy)) {
      throw new IllegalStateException("economy projection response policy disagrees with request");
    }
    List<EconomyCompanyProjectionV1> companies = decodeProjections(batch.getCompanies());
    List<EconomyCompanyExclusionV1> exclusions = decodeExclusions(batch.getExclusions());
    String batchHash = requireText(batch.getProjectionBatchHash(), "projectionBatchHash");
    return EconomyCompanyProjectionBatchV1.fromAuthoritativeFields(
        inputHash, inputCount, responsePolicy, companies, exclusions, batchHash);
  }

  /** 通过 Rust 按目录优选唯一公司投影。 */
  public List<EconomyCompanyProjectionV1> selectUniqueCatalogCompanies(
      List<EconomyCompanyProjectionV1> projections, CompanyCatalogV1 companyCatalog) {
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    SxbOp102ProjectEconomyCompanyRequestV1T request = new SxbOp102ProjectEconomyCompanyRequestV1T();
    request.setTag(SxbEconomyCompanyProjectionProjectionRequestV1KindV1.SelectCatalog);
    SxbEconomyCompanyProjectionSelectionRequestV1T[] encoded =
        new SxbEconomyCompanyProjectionSelectionRequestV1T[projections.size()];
    for (int index = 0; index < encoded.length; index++) {
      EconomyCompanyProjectionV1 projection =
          Objects.requireNonNull(projections.get(index), "projection");
      SxbEconomyCompanyProjectionSelectionRequestV1T item =
          new SxbEconomyCompanyProjectionSelectionRequestV1T();
      item.setCompany(encodeCompany(projection.company()));
      item.setIncomeKnownSumMinorUnits(projection.income().knownSumMinorUnits());
      item.setProjectionHash(projection.projectionHash());
      encoded[index] = item;
    }
    request.setProjections(encoded);
    request.setCatalog(encodeCatalog(companyCatalog));
    ResponseEnvelopeV1T response = invoke(request);
    requireExpectedStatus(response, LiveStatus.SELECTED);
    SxbOp102ProjectEconomyCompanyResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp102(response);
    requireClosedChildren(result, false, false, false, true);
    long[] indices = result.getSelectedIndices();
    if (indices == null) {
      throw new IllegalStateException("economy catalog selection indices are missing");
    }
    Set<Integer> seen = new LinkedHashSet<Integer>();
    List<EconomyCompanyProjectionV1> selected =
        new ArrayList<EconomyCompanyProjectionV1>(indices.length);
    for (long raw : indices) {
      if (raw < 0L || raw >= projections.size()) {
        throw new IllegalStateException("economy catalog selection index is out of range");
      }
      int index = (int) raw;
      if (!seen.add(Integer.valueOf(index))) {
        throw new IllegalStateException("economy catalog selection contains a duplicate index");
      }
      selected.add(projections.get(index));
    }
    return Collections.unmodifiableList(selected);
  }

  /** 通过 Rust 构造公司工具链接。 */
  public EquityInstrumentLinkV1 createInstrumentLink(
      CompanyIdentityV1 company,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      long lotSizeUnits) {
    Objects.requireNonNull(company, "company");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    SxbOp102ProjectEconomyCompanyRequestV1T request = new SxbOp102ProjectEconomyCompanyRequestV1T();
    request.setTag(SxbEconomyCompanyProjectionProjectionRequestV1KindV1.Link);
    request.setCompany(encodeCompany(company));
    request.setCatalog(encodeCatalog(companyCatalog));
    request.setListingGameDay(listingGameDay);
    request.setLotSizeUnits(lotSizeUnits);
    ResponseEnvelopeV1T response = invoke(request);
    requireExpectedStatus(response, LiveStatus.LINKED);
    SxbOp102ProjectEconomyCompanyResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp102(response);
    requireClosedChildren(result, false, false, true, false);
    return decodeInstrumentLink(result.getInstrumentLink());
  }

  private ResponseEnvelopeV1T invoke(SxbOp102ProjectEconomyCompanyRequestV1T request) {
    try {
      return Objects.requireNonNull(
          delivery.invoke(request), "economy company projection response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("economy company projection native call failed", failure);
    }
  }

  private static void requireExpectedStatus(ResponseEnvelopeV1T response, int expectedStatus) {
    int status = Objects.requireNonNull(response, "response").getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String code = diagnosticCode(response);
      if (OVERFLOW_DIAGNOSTIC.equals(code)) {
        throw new ArithmeticException(code);
      }
      if ("SXB-EQUITY-PROJECTION-INPUT".equals(code)) {
        throw new IllegalArgumentException(code);
      }
      throw new IllegalStateException(code);
    }
    if (status != expectedStatus || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("economy company projection success status is invalid");
    }
  }

  private static void requireClosedChildren(
      SxbOp102ProjectEconomyCompanyResultV1T result,
      boolean policy,
      boolean batch,
      boolean link,
      boolean selected) {
    long[] selectedIndices = result.getSelectedIndices();
    // FlatBuffers Java unpack 会把缺席的可选向量展开成空数组；只有非空元素才能判定为
    // SELECTED 载荷，SELECTED 允许合法空结果但仍必须保留向量字段。
    boolean hasSelectedVector = selectedIndices != null;
    boolean hasSelectedEntries = hasSelectedVector && selectedIndices.length > 0;
    if ((result.getPolicy() != null) != policy
        || (result.getBatch() != null) != batch
        || (result.getInstrumentLink() != null) != link
        || (selected ? !hasSelectedVector : hasSelectedEntries)) {
      throw new IllegalStateException("economy company projection response payload is not closed");
    }
  }

  static SxbEconomyCompanyProjectionPolicyRequestV1T encodePolicy(
      EconomyCompanyProjectionPolicyV1 policy) {
    return StableEconomyWireCacheV1.projectionPolicy(policy);
  }

  /** 直接编码不可变投影策略，仅供稳定 wire 缓存未命中时调用。 */
  static SxbEconomyCompanyProjectionPolicyRequestV1T encodePolicyDirect(
      EconomyCompanyProjectionPolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    return encodePolicy(
        policy.policyVersion(),
        policy.eligibleRoles(),
        policy.eligibleKinds(),
        policy.allowPlayerOwned(),
        policy.allowNonFunctional(),
        policy.allowBuilding(),
        policy.allowUpgrading());
  }

  private static SxbEconomyCompanyProjectionPolicyRequestV1T encodePolicy(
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
    SxbEconomyCompanyProjectionPolicyRequestV1T target =
        new SxbEconomyCompanyProjectionPolicyRequestV1T();
    target.setPolicyVersion(policyVersion.trim());
    target.setEligibleRoles(enumNames(eligibleRoles));
    target.setEligibleKinds(enumNames(eligibleKinds));
    target.setAllowPlayerOwned(allowPlayerOwned);
    target.setAllowNonFunctional(allowNonFunctional);
    target.setAllowBuilding(allowBuilding);
    target.setAllowUpgrading(allowUpgrading);
    return target;
  }

  static SxbEconomyCompanyProjectionClassificationBatchRequestV1T encodeClassificationBatch(
      EconomySectorClassificationBatchV1 batch) {
    Objects.requireNonNull(batch, "classification batch");
    SxbEconomyCompanyProjectionClassificationBatchRequestV1T target =
        new SxbEconomyCompanyProjectionClassificationBatchRequestV1T();
    target.setClassificationHash(batch.classificationHash());
    List<EconomySectorClassificationV1> results = batch.results();
    SxbEconomyCompanyProjectionClassificationRequestV1T[] encoded =
        new SxbEconomyCompanyProjectionClassificationRequestV1T[results.size()];
    for (int index = 0; index < encoded.length; index++) {
      EconomySectorClassificationV1 result =
          Objects.requireNonNull(results.get(index), "classification");
      SxbEconomyCompanyProjectionClassificationRequestV1T item =
          new SxbEconomyCompanyProjectionClassificationRequestV1T();
      item.setClassificationHash(result.classificationHash());
      item.setStatus(result.status().name());
      item.setRole(result.role().name());
      item.setAggregationKey(encodeAggregationKey(result.aggregationKey()));
      item.setObservation(encodeObservation(result.observation()));
      encoded[index] = item;
    }
    target.setResults(encoded);
    return target;
  }

  private static SxbEconomyCompanyProjectionAggregationKeyRequestV1T encodeAggregationKey(
      EconomyAggregationKeyV1 key) {
    SxbEconomyCompanyProjectionAggregationKeyRequestV1T target =
        new SxbEconomyCompanyProjectionAggregationKeyRequestV1T();
    target.setKind(key.kind().name());
    target.setFactionId(key.factionId());
    target.setNormalizedFactionId(key.normalizedFactionId());
    target.setAggregationIdentity(key.aggregationIdentity());
    target.setKeyHash(key.keyHash());
    return target;
  }

  private static SxbEconomyCompanyProjectionObservationRequestV1T encodeObservation(
      EconomyIndustryObservationV1 observation) {
    Objects.requireNonNull(observation, "observation");
    SxbEconomyCompanyProjectionObservationRequestV1T target =
        new SxbEconomyCompanyProjectionObservationRequestV1T();
    target.setMarketId(observation.marketId());
    target.setFactionId(observation.factionId());
    target.setNormalizedFactionId(observation.normalizedFactionId());
    target.setIndustryId(observation.industryId());
    target.setNormalizedIndustryId(observation.normalizedIndustryId());
    setOptional(
        target::setHasSourceQuantity, observation.sourceQuantity(), target::setSourceQuantity);
    target.setKind(observation.kind().name());
    EconomyIndustryOperationalEvidenceV1 operational = observation.operationalEvidence();
    target.setPlayerOwned(operational.playerOwned());
    target.setFunctional(operational.functional());
    target.setDisrupted(operational.disrupted());
    target.setBuilding(operational.building());
    target.setUpgrading(operational.upgrading());
    boolean hasCommodityAnchor = false;
    for (EconomyCommodityObservationV1 commodity : observation.commodities()) {
      if (commodity.categories().contains("commodity_anchor")) {
        hasCommodityAnchor = true;
        break;
      }
    }
    target.setHasCommodityAnchor(hasCommodityAnchor);
    setOptional(
        target::setHasIncomeMinorUnits,
        observation.incomeMinorUnits(),
        target::setIncomeMinorUnits);
    setOptional(
        target::setHasUpkeepMinorUnits,
        observation.upkeepMinorUnits(),
        target::setUpkeepMinorUnits);
    setOptional(
        target::setHasDisruptedDaysMilli,
        observation.disruptedDaysMilli(),
        target::setDisruptedDaysMilli);
    setOptional(
        target::setHasPermanentDamageMinorUnits,
        observation.permanentDamageMinorUnits(),
        target::setPermanentDamageMinorUnits);
    setOptional(
        target::setHasRestartCostMinorUnits,
        observation.restartCostMinorUnits(),
        target::setRestartCostMinorUnits);
    target.setObservationHash(observation.observationHash());
    return target;
  }

  static SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] encodeCatalog(
      CompanyCatalogV1 catalog) {
    return StableEconomyWireCacheV1.projectionCatalog(catalog);
  }

  /**
   * 直接编码公司目录，仅供稳定 wire 缓存未命中时调用。
   *
   * <p>这里返回的数组会被缓存为只读请求输入；调用方不得在后续发送前原地修改任何元素。
   */
  static SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] encodeCatalogDirect(
      CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    List<CompanyCatalogEntryV1> entries = catalog.entries();
    SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] encoded =
        new SxbEconomyCompanyProjectionCatalogEntryRequestV1T[entries.size()];
    for (int index = 0; index < encoded.length; index++) {
      CompanyCatalogEntryV1 entry = Objects.requireNonNull(entries.get(index), "catalog entry");
      SxbEconomyCompanyProjectionCatalogEntryRequestV1T item =
          new SxbEconomyCompanyProjectionCatalogEntryRequestV1T();
      item.setCompanyId(entry.companyId());
      item.setProfileId(entry.profileId());
      item.setSourceModId(entry.sourceModId());
      item.setFactionId(entry.factionId());
      item.setCategoryId(entry.categoryId());
      item.setChineseName(entry.chineseName());
      item.setEnglishName(entry.englishName());
      item.setTicker(entry.ticker());
      item.setCatalogSource(entry.catalogSource());
      item.setRuntimeState(entry.runtimeState());
      item.setDisplayNameOverride(entry.displayNameOverride().orElse(null));
      encoded[index] = item;
    }
    return encoded;
  }

  static SxbEconomyCompanyProjectionCompanyIdentityRequestV1T encodeCompany(
      CompanyIdentityV1 company) {
    Objects.requireNonNull(company, "company");
    SxbEconomyCompanyProjectionCompanyIdentityRequestV1T target =
        new SxbEconomyCompanyProjectionCompanyIdentityRequestV1T();
    target.setCompanyId(company.companyId());
    target.setAggregationKind(company.aggregationKind().name());
    target.setFactionId(company.factionId());
    target.setNormalizedSector(company.normalizedSector());
    target.setIndependentMarketId(company.independentMarketId().orElse(null));
    target.setGeneration(company.generation());
    target.setDisplayNameKey(company.displayNameKey());
    CompanyCatalogOriginV1 origin = company.catalogOrigin().orElse(null);
    if (origin != null) {
      SxbEconomyCompanyProjectionCatalogOriginRequestV1T encoded =
          new SxbEconomyCompanyProjectionCatalogOriginRequestV1T();
      encoded.setSourceModId(origin.sourceModId());
      encoded.setFactionId(origin.factionId());
      encoded.setCategoryId(origin.categoryId());
      encoded.setProfileId(origin.profileId());
      target.setCatalogOrigin(encoded);
    }
    return target;
  }

  static EconomyCompanyProjectionPolicyV1 decodePolicy(
      SxbEconomyCompanyProjectionPolicyViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("economy projection policy is missing");
    }
    Set<EconomySectorRoleV1> roles =
        enumSet(view.getEligibleRoles(), EconomySectorRoleV1.class, "eligibleRoles");
    Set<EconomyIndustryKindV1> kinds =
        enumSet(view.getEligibleKinds(), EconomyIndustryKindV1.class, "eligibleKinds");
    try {
      return new EconomyCompanyProjectionPolicyV1(
          requireText(view.getPolicyVersion(), "policyVersion"),
          roles,
          kinds,
          view.getAllowPlayerOwned(),
          view.getAllowNonFunctional(),
          view.getAllowBuilding(),
          view.getAllowUpgrading(),
          requireText(view.getPolicyHash(), "policyHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy projection policy violates Java contract", failure);
    }
  }

  static EquityInstrumentLinkV1 decodeInstrumentLink(
      SxbEconomyCompanyProjectionInstrumentLinkViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("economy instrument link payload is missing");
    }
    try {
      return new EquityInstrumentLinkV1(
          decodeCompany(view.getCompany()),
          decodeInstrumentSpec(view.getInstrumentSpec()),
          view.getListingGameDay(),
          requireText(view.getLinkHash(), "linkHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy instrument link violates Java contract", failure);
    }
  }

  private static EquityInstrumentLinkV1 decodeProjectionInstrument(
      SxbEconomyCompanyProjectionProjectionInstrumentViewV1T view, CompanyIdentityV1 company) {
    if (view == null) {
      throw new IllegalStateException("economy projection instrument is missing");
    }
    try {
      return new EquityInstrumentLinkV1(
          company,
          decodeInstrumentSpec(view.getInstrumentSpec()),
          view.getListingGameDay(),
          requireText(view.getLinkHash(), "linkHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "economy projection instrument violates Java contract", failure);
    }
  }

  private static InstrumentSpec decodeInstrumentSpec(
      SxbEconomyCompanyProjectionInstrumentSpecViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("economy instrument spec is missing");
    }
    try {
      OptionalLong expiry =
          view.getHasExpiryDay() ? OptionalLong.of(view.getExpiryDay()) : OptionalLong.empty();
      Optional<String> termination =
          Optional.ofNullable(view.getTerminationPolicyId())
              .map(value -> requireText(value, "terminationPolicyId"));
      return InstrumentSpec.fromCanonicalFields(
          checkedInt(view.getSchemaVersion(), "schemaVersion"),
          checkedInt(view.getCanonicalEncodingVersion(), "canonicalEncodingVersion"),
          requireText(view.getInstrumentId(), "instrumentId"),
          InstrumentKind.valueOf(requireText(view.getKind(), "kind")),
          requireText(view.getCode(), "code"),
          Quantity.ofUnits(view.getLotSizeUnits()),
          Price.ofRaw(view.getTickSize()),
          expiry,
          SettlementMode.valueOf(requireText(view.getSettlementMode(), "settlementMode")),
          requireText(view.getMarginPolicyId(), "marginPolicyId"),
          requireText(view.getLiquidityPolicyId(), "liquidityPolicyId"),
          requireText(view.getDisplayNameKey(), "displayNameKey"),
          InstrumentStatus.valueOf(requireText(view.getStatus(), "status")),
          termination,
          requireText(view.getInstrumentSpecHash(), "instrumentSpecHash"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy instrument spec violates Java contract", failure);
    }
  }

  static CompanyIdentityV1 decodeCompany(SxbEconomyCompanyProjectionCompanyViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("economy company is missing");
    }
    try {
      SxbEconomyCompanyProjectionCatalogOriginViewV1T originView = view.getCatalogOrigin();
      Optional<CompanyCatalogOriginV1> origin =
          originView == null
              ? Optional.<CompanyCatalogOriginV1>empty()
              : Optional.of(
                  new CompanyCatalogOriginV1(
                      requireText(originView.getSourceModId(), "sourceModId"),
                      requireText(originView.getFactionId(), "factionId"),
                      requireText(originView.getCategoryId(), "categoryId"),
                      requireText(originView.getProfileId(), "profileId")));
      return CompanyIdentityV1.fromCanonicalFields(
          requireText(view.getCompanyId(), "companyId"),
          CompanyAggregationKindV1.valueOf(
              requireText(view.getAggregationKind(), "aggregationKind")),
          requireText(view.getFactionId(), "factionId"),
          requireText(view.getNormalizedSector(), "normalizedSector"),
          Optional.ofNullable(view.getIndependentMarketId())
              .map(value -> requireText(value, "independentMarketId")),
          view.getGeneration(),
          requireText(view.getDisplayNameKey(), "displayNameKey"),
          origin);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy company violates Java contract", failure);
    }
  }

  private static List<EconomyCompanyProjectionV1> decodeProjections(
      SxbEconomyCompanyProjectionProjectionViewV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("economy projection companies is missing");
    }
    List<EconomyCompanyProjectionV1> companies =
        new ArrayList<EconomyCompanyProjectionV1>(values.length);
    String previousId = null;
    long previousGeneration = Long.MIN_VALUE;
    for (SxbEconomyCompanyProjectionProjectionViewV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("economy projection entry is missing");
      }
      EconomyCompanyProjectionV1 projection = decodeProjection(value);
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

  private static EconomyCompanyProjectionV1 decodeProjection(
      SxbEconomyCompanyProjectionProjectionViewV1T view) {
    try {
      CompanyIdentityV1 company = decodeCompany(view.getCompany());
      EquityInstrumentLinkV1 instrument = decodeProjectionInstrument(view.getInstrument(), company);
      SxbEconomyCompanyProjectionAggregationKeyViewV1T key = view.getAggregationKey();
      if (key == null) {
        throw new IllegalStateException("economy aggregation key is missing");
      }
      EconomyAggregationKeyV1 aggregationKey =
          EconomyAggregationKeyV1.fromCanonicalFields(
              EconomyAggregationKindV1.valueOf(requireText(key.getKind(), "aggregationKind")),
              requireText(key.getFactionId(), "factionId"),
              requireText(key.getNormalizedFactionId(), "normalizedFactionId"),
              requireText(key.getAggregationIdentity(), "aggregationIdentity"),
              requireText(key.getKeyHash(), "keyHash"));
      EconomySectorRoleV1 role = EconomySectorRoleV1.valueOf(requireText(view.getRole(), "role"));
      EconomyMetricAggregateV1 income = decodeMetric(view.getIncome());
      EconomyMetricAggregateV1 upkeep = decodeMetric(view.getUpkeep());
      EconomyMetricAggregateV1 disruption = decodeMetric(view.getDisruption());
      List<EconomyCompanyProjectionSourceV1> sources = decodeSources(view.getSources());
      String[] marketIds = view.getMarketIds();
      String[] sourceHashes = view.getSourceClassificationHashes();
      if (marketIds == null || sourceHashes == null) {
        throw new IllegalStateException("economy projection derived lists are missing");
      }
      return EconomyCompanyProjectionV1.fromAuthoritativeFields(
          company,
          instrument,
          aggregationKey,
          role,
          income,
          upkeep,
          disruption,
          sources,
          java.util.Arrays.asList(marketIds),
          java.util.Arrays.asList(sourceHashes),
          requireText(view.getProjectionHash(), "projectionHash"));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException("economy projection entry violates Java contract", failure);
    }
  }

  private static List<EconomyCompanyProjectionSourceV1> decodeSources(
      SxbEconomyCompanyProjectionSourceViewV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("economy projection sources is missing");
    }
    List<EconomyCompanyProjectionSourceV1> sources =
        new ArrayList<EconomyCompanyProjectionSourceV1>(values.length);
    String previousMarket = null;
    String previousHash = null;
    for (SxbEconomyCompanyProjectionSourceViewV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("economy projection source is missing");
      }
      String market = requireText(value.getMarketId(), "marketId");
      String hash = requireText(value.getClassificationHash(), "classificationHash");
      if (previousMarket != null
          && (previousMarket.compareTo(market) > 0
              || previousMarket.equals(market) && previousHash.compareTo(hash) > 0)) {
        throw new IllegalStateException("economy projection sources are not canonical order");
      }
      sources.add(
          new EconomyCompanyProjectionSourceV1(
              market,
              hash,
              EconomyIndustryKindV1.valueOf(requireText(value.getKind(), "kind")),
              new EconomyIndustryOperationalEvidenceV1(
                  value.getPlayerOwned(),
                  value.getFunctional(),
                  value.getDisrupted(),
                  value.getBuilding(),
                  value.getUpgrading())));
      previousMarket = market;
      previousHash = hash;
    }
    return sources;
  }

  private static EconomyMetricAggregateV1 decodeMetric(
      SxbEconomyCompanyProjectionMetricViewV1T view) {
    if (view == null) {
      throw new IllegalStateException("economy metric is missing");
    }
    try {
      return new EconomyMetricAggregateV1(
          view.getKnownSumMinorUnits(),
          checkedInt(view.getSourceCount(), "sourceCount"),
          checkedInt(view.getPresentSourceCount(), "presentSourceCount"),
          requireText(view.getAggregateHash(), "aggregateHash"),
          view.getComplete());
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy metric violates Java contract", failure);
    }
  }

  private static List<EconomyCompanyExclusionV1> decodeExclusions(
      SxbEconomyCompanyProjectionExclusionViewV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("economy projection exclusions is missing");
    }
    List<EconomyCompanyExclusionV1> exclusions =
        new ArrayList<EconomyCompanyExclusionV1>(values.length);
    String previousMarket = null;
    String previousIndustry = null;
    String previousReason = null;
    for (SxbEconomyCompanyProjectionExclusionViewV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("economy exclusion is missing");
      }
      String reason = requireText(value.getReason(), "reason");
      String market = requireText(value.getMarketId(), "marketId");
      String industry = requireText(value.getIndustryId(), "industryId");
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
                requireText(value.getClassificationHash(), "classificationHash"),
                requireText(value.getAggregationKeyHash(), "aggregationKeyHash"),
                requireText(value.getExclusionHash(), "exclusionHash")));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("economy exclusion violates Java contract", failure);
      }
      previousMarket = market;
      previousIndustry = industry;
      previousReason = reason;
    }
    return exclusions;
  }

  private static <E extends Enum<E>> Set<E> enumSet(String[] values, Class<E> type, String label) {
    if (values == null) {
      throw new IllegalStateException("economy projection " + label + " is missing");
    }
    Set<E> result = EnumSet.noneOf(type);
    for (String value : values) {
      E parsed;
      try {
        parsed = Enum.valueOf(type, requireText(value, label));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("economy projection enum is unknown", failure);
      }
      if (!result.add(parsed)) {
        throw new IllegalStateException("economy projection enum set contains duplicates");
      }
    }
    return Collections.unmodifiableSet(result);
  }

  private static String[] enumNames(Set<? extends Enum<?>> values) {
    String[] result = new String[values.size()];
    int index = 0;
    for (Enum<?> value : values) {
      result[index++] = value.name();
    }
    return result;
  }

  private static void setOptional(
      java.util.function.Consumer<Boolean> setHas,
      OptionalLong value,
      java.util.function.LongConsumer setValue) {
    setHas.accept(Boolean.valueOf(value.isPresent()));
    if (value.isPresent()) {
      setValue.accept(value.getAsLong());
    }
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

  private static int checkedInt(long value, String label) {
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw new IllegalStateException("economy projection " + label + " is out of range");
    }
    return (int) value;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("economy projection " + label + " is invalid");
    }
    return value;
  }

  private static String diagnosticCode(ResponseEnvelopeV1T response) {
    String code = response.getDiagnosticCode();
    if (code == null || code.trim().isEmpty()) {
      code = response.getDiagnostic();
    }
    return code == null || code.trim().isEmpty() ? "SXB-EQUITY-PROJECTION" : code;
  }
}
