/*
 * 测试专用投影端口 oracle：为规划器测试提供独立预期结果。
 * 边界：只存在于测试源码集，生产接线必须使用 Rust ABI102 适配器。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityCanonicalHash;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1.ProjectionPortV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;
import org.sectorbourse.modules.equity.NpcEquityInstrumentFactory;

/** 测试专用经济公司投影 oracle。 */
final class TestEconomyCompanyProjectionPortV1 implements ProjectionPortV1 {
  static final TestEconomyCompanyProjectionPortV1 INSTANCE =
      new TestEconomyCompanyProjectionPortV1();

  private TestEconomyCompanyProjectionPortV1() {}

  @Override
  public EconomyCompanyProjectionPolicyV1 canonicalPolicy(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      boolean allowPlayerOwned,
      boolean allowNonFunctional,
      boolean allowBuilding,
      boolean allowUpgrading) {
    return new EconomyCompanyProjectionPolicyV1(
        policyVersion,
        eligibleRoles,
        eligibleKinds,
        allowPlayerOwned,
        allowNonFunctional,
        allowBuilding,
        allowUpgrading,
        EquityCanonicalHash.projectionPolicy(
            policyVersion.trim(),
            eligibleRoles,
            eligibleKinds,
            allowPlayerOwned,
            allowNonFunctional,
            allowBuilding,
            allowUpgrading));
  }

  @Override
  public EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationBatchV1 classifications,
      EconomyCompanyProjectionPolicyV1 policy,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay) {
    return new EconomyCompanyProjectionService(companyCatalog)
        .project(classifications, policy, listingGameDay);
  }

  @Override
  public List<EconomyCompanyProjectionV1> selectUniqueCatalogCompanies(
      List<EconomyCompanyProjectionV1> projections, CompanyCatalogV1 companyCatalog) {
    if (companyCatalog.entries().isEmpty()) {
      return projections;
    }
    TreeMap<String, EconomyCompanyProjectionV1> selected =
        new TreeMap<String, EconomyCompanyProjectionV1>();
    for (EconomyCompanyProjectionV1 projection : projections) {
      Optional<CompanyIdentityV1> portable =
          CompanyCatalogAliasV1.portableIdentity(projection.company(), companyCatalog);
      if (!portable.isPresent()) {
        continue;
      }
      String key = "catalog:" + portable.get().companyId();
      EconomyCompanyProjectionV1 current = selected.get(key);
      if (current == null || betterCatalogCandidate(projection, current)) {
        selected.put(key, projection);
      }
    }
    return new ArrayList<EconomyCompanyProjectionV1>(selected.values());
  }

  @Override
  public EquityInstrumentLinkV1 createInstrumentLink(
      CompanyIdentityV1 company,
      CompanyCatalogV1 companyCatalog,
      long listingGameDay,
      long lotSizeUnits) {
    CompanyIdentityV1 effective =
        CompanyCatalogAliasV1.portableIdentity(company, companyCatalog).orElse(company);
    return new NpcEquityInstrumentFactory(lotSizeUnits).create(effective, listingGameDay);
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
}
