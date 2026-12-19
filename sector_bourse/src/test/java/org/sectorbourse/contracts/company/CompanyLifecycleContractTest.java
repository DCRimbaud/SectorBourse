// 锁定公司生命周期契约：政策哈希必须对阈值变化敏感且对相同配置稳定。
// 公司标识忽略展示键但保留聚合身份，世代变更不改变 companyId。
// 覆盖率阈值必须落在单位区间内且满足上市≥停牌≥退牌的偏序，等值边界合法。
// 失败诊断方向：哈希漂移或阈值校验放宽时立即报错，防止政策证据被静默篡改。

package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对不可变公司标识与政策证据的契约测试。 */
class CompanyLifecycleContractTest {
  @Test
  void policyHashIsStableAndBindsThresholdChanges() {
    CompanyLifecyclePolicyV1 first = policy("p1", 2, 10);
    CompanyLifecyclePolicyV1 same = policy("p1", 2, 10);
    CompanyLifecyclePolicyV1 changed = policy("p1", 3, 10);

    assertEquals(first.policyHash(), same.policyHash());
    assertNotEquals(first.policyHash(), changed.policyHash());
  }

  @Test
  void companyIdIgnoresDisplayKeyButKeepsAggregationIdentity() {
    CompanyIdentityV1 consortium =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-a",
            "sector-a",
            Optional.<String>empty(),
            0L,
            "company.consortium.faction-a.sector-a");
    CompanyIdentityV1 sameBusiness =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-a",
            "sector-a",
            Optional.<String>empty(),
            0L,
            "company.alias.faction-a.sector-a");
    CompanyIdentityV1 independent =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "faction-a",
            "sector-a",
            Optional.of("market-a"),
            0L,
            "company.independent.market-a.sector-a");

    assertEquals(consortium.companyId(), sameBusiness.companyId());
    assertNotEquals(consortium.companyId(), independent.companyId());
    assertEquals(consortium.companyId(), consortium.withGeneration(1L).companyId());
    assertEquals(1L, consortium.withGeneration(1L).generation());
  }

  @Test
  void policyRejectsCoverageThresholdsOutsideUnitInterval() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            policyWithCoverage(
                RatePpm.ofPpm(-1L),
                RatePpm.ofUnitInterval(500000L),
                RatePpm.ofUnitInterval(400000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            policyWithCoverage(
                RatePpm.ofPpm(1000001L),
                RatePpm.ofUnitInterval(500000L),
                RatePpm.ofUnitInterval(400000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            policyWithCoverage(
                RatePpm.ofUnitInterval(900000L),
                RatePpm.ofUnitInterval(500000L),
                RatePpm.ofUnitInterval(400000L),
                RatePpm.ofPpm(-1L)));
  }

  @Test
  void policyRejectsInvertedCoverageThresholdsAndAllowsEqualBoundary() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            policyWithCoverage(
                RatePpm.ofUnitInterval(500000L),
                RatePpm.ofUnitInterval(600000L),
                RatePpm.ofUnitInterval(400000L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            policyWithCoverage(
                RatePpm.ofUnitInterval(900000L),
                RatePpm.ofUnitInterval(500000L),
                RatePpm.ofUnitInterval(600000L)));
    CompanyLifecyclePolicyV1 equal =
        policyWithCoverage(
            RatePpm.ofUnitInterval(500000L),
            RatePpm.ofUnitInterval(500000L),
            RatePpm.ofUnitInterval(500000L));
    assertEquals(500000L, equal.companyListingMinSectorCoverage().ppm());
  }

  private static CompanyLifecyclePolicyV1 policy(String version, int listingScans, int staleDays) {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        version,
        listingScans,
        100L,
        100L,
        RatePpm.ofUnitInterval(900000L),
        false,
        1,
        RatePpm.ofUnitInterval(900000L),
        100L,
        100L,
        2,
        2,
        2,
        1,
        2,
        staleDays,
        RatePpm.ofUnitInterval(500000L),
        RatePpm.ofUnitInterval(400000L),
        2);
  }

  private static CompanyLifecyclePolicyV1 policyWithCoverage(
      RatePpm listing, RatePpm suspension, RatePpm delist) {
    return policyWithCoverage(listing, suspension, delist, RatePpm.ofUnitInterval(900000L));
  }

  private static CompanyLifecyclePolicyV1 policyWithCoverage(
      RatePpm listing, RatePpm suspension, RatePpm delist, RatePpm splitCoverage) {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        "coverage",
        2,
        100L,
        100L,
        listing,
        false,
        1,
        splitCoverage,
        100L,
        100L,
        2,
        2,
        2,
        1,
        2,
        10,
        suspension,
        delist,
        2);
  }
}
