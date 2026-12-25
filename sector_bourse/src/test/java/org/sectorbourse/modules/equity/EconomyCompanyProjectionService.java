/*
 * 测试专用独立 oracle：仅用于校验冻结向量、输入顺序无关和资格聚合契约。
 * 边界：位于测试源码集，不进入生产 JAR；生产投影必须委托 Rust ABI102 owner。
 */
package org.sectorbourse.modules.equity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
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
import org.sectorbourse.contracts.equity.EquityCanonicalHash;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;

/** 测试专用经济公司投影 oracle。 */
public final class EconomyCompanyProjectionService {
  private static final int DISPLAY_HASH_LENGTH = 24;

  private final NpcEquityInstrumentFactory instrumentFactory;
  private final CompanyCatalogV1 companyCatalog;

  /** 创建测试 oracle。 */
  public EconomyCompanyProjectionService() {
    this(new NpcEquityInstrumentFactory(), CompanyCatalogV1.empty());
  }

  /** 创建使用显式测试工厂的 oracle。 */
  public EconomyCompanyProjectionService(NpcEquityInstrumentFactory instrumentFactory) {
    this(instrumentFactory, CompanyCatalogV1.empty());
  }

  /** 创建使用目录的测试 oracle。 */
  public EconomyCompanyProjectionService(CompanyCatalogV1 companyCatalog) {
    this(new NpcEquityInstrumentFactory(), companyCatalog);
  }

  /** 创建使用显式测试工厂和目录的 oracle。 */
  public EconomyCompanyProjectionService(
      NpcEquityInstrumentFactory instrumentFactory, CompanyCatalogV1 companyCatalog) {
    this.instrumentFactory = Objects.requireNonNull(instrumentFactory, "instrumentFactory");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
  }

  /** 使用默认政策投影分类批次。 */
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications, long listingGameDay) {
    return project(
        classifications, EconomyCompanyProjectionPolicyV1.defaultPolicy(), listingGameDay);
  }

  /** 使用显式政策投影分类批次。 */
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      long listingGameDay) {
    Objects.requireNonNull(classifications, "classifications");
    Objects.requireNonNull(policy, "policy");
    if (listingGameDay < 0L) {
      throw new IllegalArgumentException("listingGameDay must be non-negative");
    }

    List<EconomyCompanyProjectionV1> projections = new ArrayList<EconomyCompanyProjectionV1>();
    List<EconomyCompanyExclusionV1> exclusions = new ArrayList<EconomyCompanyExclusionV1>();
    for (Group group : groups(classifications).values()) {
      projectGroup(group, policy, listingGameDay, projections, exclusions);
    }
    if (!companyCatalog.entries().isEmpty()) {
      return catalogize(classifications, policy, projections, exclusions);
    }
    return batch(classifications, policy, projections, exclusions);
  }

  private EconomyCompanyProjectionBatchV1 catalogize(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> legacyProjections,
      List<EconomyCompanyExclusionV1> baseExclusions) {
    Map<String, EconomySectorClassificationV1> classificationsByHash =
        new HashMap<String, EconomySectorClassificationV1>();
    for (EconomySectorClassificationV1 result : classifications.results()) {
      classificationsByHash.put(result.classificationHash(), result);
    }
    Map<String, List<EconomyCompanyProjectionV1>> candidatesByPortableId =
        new TreeMap<String, List<EconomyCompanyProjectionV1>>();
    List<EconomyCompanyExclusionV1> exclusions =
        new ArrayList<EconomyCompanyExclusionV1>(baseExclusions);
    for (EconomyCompanyProjectionV1 projection : legacyProjections) {
      Optional<String> portableId =
          CompanyCatalogAliasV1.portableCompanyId(projection.company(), companyCatalog);
      if (!portableId.isPresent()) {
        addSourceExclusions(
            exclusions,
            projection,
            classificationsByHash,
            EconomyCompanyExclusionReasonV1.CATALOG_ENTRY_MISSING);
        continue;
      }
      List<EconomyCompanyProjectionV1> candidates = candidatesByPortableId.get(portableId.get());
      if (candidates == null) {
        candidates = new ArrayList<EconomyCompanyProjectionV1>();
        candidatesByPortableId.put(portableId.get(), candidates);
      }
      candidates.add(projection);
    }

    List<EconomyCompanyProjectionV1> catalogCompanies =
        new ArrayList<EconomyCompanyProjectionV1>(candidatesByPortableId.size());
    for (Map.Entry<String, List<EconomyCompanyProjectionV1>> entry :
        candidatesByPortableId.entrySet()) {
      EconomyCompanyProjectionV1 selected = entry.getValue().get(0);
      for (int index = 1; index < entry.getValue().size(); index++) {
        EconomyCompanyProjectionV1 candidate = entry.getValue().get(index);
        if (betterCatalogCandidate(candidate, selected)) {
          selected = candidate;
        }
      }
      for (EconomyCompanyProjectionV1 candidate : entry.getValue()) {
        if (candidate != selected) {
          addSourceExclusions(
              exclusions,
              candidate,
              classificationsByHash,
              EconomyCompanyExclusionReasonV1.DUPLICATE_CATALOG_COMPANY);
        }
      }
      CompanyIdentityV1 portableCompany =
          CompanyCatalogAliasV1.portableIdentity(selected.company(), companyCatalog)
              .orElseThrow(
                  () ->
                      new IllegalStateException(
                          "selected catalog projection lost its directory identity"));
      long lotSize = selected.instrument().instrumentSpec().lotSizeUnits().units();
      EquityInstrumentLinkV1 instrument =
          new NpcEquityInstrumentFactory(lotSize)
              .create(portableCompany, selected.instrument().listingGameDay());
      catalogCompanies.add(
          projection(
              portableCompany,
              instrument,
              selected.aggregationKey(),
              selected.role(),
              selected.income(),
              selected.upkeep(),
              selected.disruption(),
              selected.sources()));
    }
    return batch(classifications, policy, catalogCompanies, exclusions);
  }

  private static boolean betterCatalogCandidate(
      EconomyCompanyProjectionV1 candidate, EconomyCompanyProjectionV1 current) {
    long candidateIncome = Math.max(0L, candidate.income().knownSumMinorUnits());
    long currentIncome = Math.max(0L, current.income().knownSumMinorUnits());
    if (candidateIncome != currentIncome) {
      return candidateIncome > currentIncome;
    }
    int companyOrder = candidate.company().companyId().compareTo(current.company().companyId());
    if (companyOrder != 0) {
      return companyOrder < 0;
    }
    return candidate.projectionHash().compareTo(current.projectionHash()) < 0;
  }

  private static void addSourceExclusions(
      List<EconomyCompanyExclusionV1> exclusions,
      EconomyCompanyProjectionV1 projection,
      Map<String, EconomySectorClassificationV1> classificationsByHash,
      EconomyCompanyExclusionReasonV1 reason) {
    for (EconomyCompanyProjectionSourceV1 source : projection.sources()) {
      EconomySectorClassificationV1 classification =
          classificationsByHash.get(source.classificationHash());
      if (classification == null) {
        throw new IllegalArgumentException(
            "projected company source has no matching classification: "
                + source.classificationHash());
      }
      exclusions.add(
          exclusion(
              reason,
              classification.observation().marketId(),
              classification.observation().industryId(),
              classification.classificationHash(),
              classification.aggregationKey().keyHash()));
    }
  }

  private void projectGroup(
      Group group,
      EconomyCompanyProjectionPolicyV1 policy,
      long listingGameDay,
      List<EconomyCompanyProjectionV1> projections,
      List<EconomyCompanyExclusionV1> exclusions) {
    Set<EconomySectorRoleV1> allRoles = EnumSet.noneOf(EconomySectorRoleV1.class);
    for (EconomySectorClassificationV1 result : group.results) {
      if (result.status() == EconomyClassificationStatusV1.CLASSIFIED) {
        allRoles.add(result.role());
      }
    }
    if (allRoles.size() > 1) {
      excludeInconsistentRoles(group, policy, exclusions);
      return;
    }

    List<EconomySectorClassificationV1> eligible = new ArrayList<EconomySectorClassificationV1>();
    for (EconomySectorClassificationV1 result : group.results) {
      EconomyCompanyExclusionReasonV1 reason = exclusionReason(result, policy);
      if (reason == null) {
        eligible.add(result);
      } else {
        exclusions.add(exclusion(result, reason));
      }
    }
    if (eligible.isEmpty()) {
      return;
    }

    Set<EconomySectorRoleV1> roles = EnumSet.noneOf(EconomySectorRoleV1.class);
    for (EconomySectorClassificationV1 result : eligible) {
      roles.add(result.role());
    }
    if (roles.size() != 1) {
      excludeInconsistentRoles(group, policy, exclusions);
      return;
    }

    EconomySectorRoleV1 role = roles.iterator().next();
    MetricAccumulator income = new MetricAccumulator();
    MetricAccumulator upkeep = new MetricAccumulator();
    MetricAccumulator disruption = new MetricAccumulator();
    List<EconomyCompanyProjectionSourceV1> sources =
        new ArrayList<EconomyCompanyProjectionSourceV1>();
    for (EconomySectorClassificationV1 result : eligible) {
      income.add(result.observation().incomeMinorUnits(), group.key);
      upkeep.add(result.observation().upkeepMinorUnits(), group.key);
      disruption.add(result.observation().disruptedDaysMilli(), group.key);
      sources.add(
          new EconomyCompanyProjectionSourceV1(
              result.observation().marketId(),
              result.classificationHash(),
              result.observation().kind(),
              result.observation().operationalEvidence()));
    }

    CompanyIdentityV1 company = company(group.key);
    EquityInstrumentLinkV1 instrument = instrumentFactory.create(company, listingGameDay);
    projections.add(
        projection(
            company,
            instrument,
            group.key,
            role,
            income.finish(),
            upkeep.finish(),
            disruption.finish(),
            sources));
  }

  private static void excludeInconsistentRoles(
      Group group,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyExclusionV1> exclusions) {
    for (EconomySectorClassificationV1 result : group.results) {
      EconomyCompanyExclusionReasonV1 reason =
          result.status() == EconomyClassificationStatusV1.CLASSIFIED
              ? EconomyCompanyExclusionReasonV1.INCONSISTENT_SECTOR_ROLE
              : exclusionReason(result, policy);
      exclusions.add(exclusion(result, reason));
    }
  }

  private static EconomyCompanyExclusionReasonV1 exclusionReason(
      EconomySectorClassificationV1 result, EconomyCompanyProjectionPolicyV1 policy) {
    if (result.status() == EconomyClassificationStatusV1.UNCLASSIFIED) {
      return EconomyCompanyExclusionReasonV1.UNCLASSIFIED;
    }
    if (result.status() == EconomyClassificationStatusV1.CONFLICT) {
      return EconomyCompanyExclusionReasonV1.CLASSIFICATION_CONFLICT;
    }
    if (!policy.eligibleRoles().contains(result.role())) {
      return EconomyCompanyExclusionReasonV1.ROLE_NOT_ADMISSIBLE;
    }
    if (!policy.eligibleKinds().contains(result.observation().kind())) {
      return EconomyCompanyExclusionReasonV1.NON_OPERATING_INDUSTRY_KIND;
    }
    if (!policy.allowPlayerOwned() && result.observation().operationalEvidence().playerOwned()) {
      return EconomyCompanyExclusionReasonV1.PLAYER_OWNED;
    }
    if (!policy.allowNonFunctional() && !result.observation().operationalEvidence().functional()) {
      return EconomyCompanyExclusionReasonV1.NON_FUNCTIONAL;
    }
    if (!policy.allowBuilding() && result.observation().operationalEvidence().building()) {
      return EconomyCompanyExclusionReasonV1.UNDER_CONSTRUCTION;
    }
    if (!policy.allowUpgrading() && result.observation().operationalEvidence().upgrading()) {
      return EconomyCompanyExclusionReasonV1.UPGRADING;
    }
    return null;
  }

  private static EconomyCompanyExclusionV1 exclusion(
      EconomySectorClassificationV1 result, EconomyCompanyExclusionReasonV1 reason) {
    return exclusion(
        reason,
        result.observation().marketId(),
        result.observation().industryId(),
        result.classificationHash(),
        result.aggregationKey().keyHash());
  }

  private static EconomyCompanyExclusionV1 exclusion(
      EconomyCompanyExclusionReasonV1 reason,
      String marketId,
      String industryId,
      String classificationHash,
      String aggregationKeyHash) {
    return new EconomyCompanyExclusionV1(
        reason,
        marketId,
        industryId,
        classificationHash,
        aggregationKeyHash,
        EquityCanonicalHash.exclusion(
            reason, marketId.trim(), industryId.trim(), classificationHash, aggregationKeyHash));
  }

  private static EconomyCompanyProjectionV1 projection(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      EconomyMetricAggregateV1 income,
      EconomyMetricAggregateV1 upkeep,
      EconomyMetricAggregateV1 disruption,
      List<EconomyCompanyProjectionSourceV1> rawSources) {
    List<EconomyCompanyProjectionSourceV1> sources =
        new ArrayList<EconomyCompanyProjectionSourceV1>(rawSources);
    Collections.sort(
        sources,
        Comparator.comparing(EconomyCompanyProjectionSourceV1::marketId)
            .thenComparing(EconomyCompanyProjectionSourceV1::classificationHash));
    String projectionHash =
        EquityCanonicalHash.projection(
            company, instrument, aggregationKey, role, income, upkeep, disruption, sources);
    java.util.TreeSet<String> marketIds = new java.util.TreeSet<String>();
    java.util.TreeSet<String> sourceHashes = new java.util.TreeSet<String>();
    for (EconomyCompanyProjectionSourceV1 source : sources) {
      marketIds.add(source.marketId());
      sourceHashes.add(source.classificationHash());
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
        new ArrayList<String>(marketIds),
        new ArrayList<String>(sourceHashes),
        projectionHash);
  }

  private static EconomyCompanyProjectionBatchV1 batch(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> rawCompanies,
      List<EconomyCompanyExclusionV1> rawExclusions) {
    List<EconomyCompanyProjectionV1> companies =
        new ArrayList<EconomyCompanyProjectionV1>(rawCompanies);
    Collections.sort(
        companies,
        Comparator.comparing((EconomyCompanyProjectionV1 value) -> value.company().companyId())
            .thenComparingLong(value -> value.company().generation()));
    List<EconomyCompanyExclusionV1> exclusions =
        new ArrayList<EconomyCompanyExclusionV1>(rawExclusions);
    Collections.sort(
        exclusions,
        Comparator.comparing(EconomyCompanyExclusionV1::marketId)
            .thenComparing(EconomyCompanyExclusionV1::industryId)
            .thenComparing(value -> value.reason().name()));
    String batchHash =
        EquityCanonicalHash.projectionBatch(
            classifications.classificationHash(),
            classifications.results().size(),
            policy,
            companies,
            exclusions);
    return new EconomyCompanyProjectionBatchV1(
        classifications, policy, companies, exclusions, batchHash);
  }

  private static CompanyIdentityV1 company(EconomyAggregationKeyV1 key) {
    return new CompanyIdentityV1(
        CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
        key.normalizedFactionId(),
        key.aggregationIdentity(),
        Optional.<String>empty(),
        0L,
        "sxb.company.equity.c" + key.keyHash().substring(0, DISPLAY_HASH_LENGTH));
  }

  private static Map<String, Group> groups(EconomySectorClassificationBatchV1 classifications) {
    Map<String, Group> unsorted = new HashMap<String, Group>();
    for (EconomySectorClassificationV1 result : classifications.results()) {
      String keyHash = result.aggregationKey().keyHash();
      Group group = unsorted.get(keyHash);
      if (group == null) {
        group = new Group(result.aggregationKey());
        unsorted.put(keyHash, group);
      } else if (!group.key.equals(result.aggregationKey())) {
        throw new IllegalArgumentException("aggregation-key SHA-256 collision");
      }
      group.results.add(result);
    }
    Map<String, Group> sorted = new TreeMap<String, Group>();
    sorted.putAll(unsorted);
    return sorted;
  }

  private static final class Group {
    private final EconomyAggregationKeyV1 key;
    private final List<EconomySectorClassificationV1> results =
        new ArrayList<EconomySectorClassificationV1>();

    private Group(EconomyAggregationKeyV1 key) {
      this.key = key;
    }
  }

  private static final class MetricAccumulator {
    private long sumMinorUnits;
    private int sourceCount;
    private int presentSourceCount;

    private void add(OptionalLong value, EconomyAggregationKeyV1 key) {
      sourceCount++;
      if (!value.isPresent()) {
        return;
      }
      try {
        sumMinorUnits = Math.addExact(sumMinorUnits, value.getAsLong());
      } catch (ArithmeticException overflow) {
        throw new ArithmeticException("economic metric overflow for aggregation " + key.keyHash());
      }
      presentSourceCount++;
    }

    private EconomyMetricAggregateV1 finish() {
      return new EconomyMetricAggregateV1(
          sumMinorUnits,
          sourceCount,
          presentSourceCount,
          EquityCanonicalHash.metricAggregate(sumMinorUnits, sourceCount, presentSourceCount),
          presentSourceCount == sourceCount);
    }
  }
}
