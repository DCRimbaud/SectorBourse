/*
 * 测试职责：验证跨日稳定 wire 缓存只按不可变契约对象身份命中，并在新对象出现时立即重编。
 * 边界：不访问游戏对象、原生库或存档，只检查 DTO 身份与失效语义。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import sxb.protocol.SxbEconomyCompanyProjectionCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionPolicyRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyPolicyRequestV1T;

class StableEconomyWireCacheV1Test {
  @Test
  void reusesCatalogDtoOnlyForSameImmutableCatalogIdentity() {
    CompanyCatalogV1 firstCatalog = CompanyCatalogV1.empty();
    CompanyCatalogV1 secondCatalog = CompanyCatalogV1.empty();

    SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] firstProjection =
        StarsectorEconomyCompanyProjectionAdapterV1.encodeCatalog(firstCatalog);
    assertSame(
        firstProjection, StarsectorEconomyCompanyProjectionAdapterV1.encodeCatalog(firstCatalog));
    assertNotSame(
        firstProjection, StarsectorEconomyCompanyProjectionAdapterV1.encodeCatalog(secondCatalog));

    SxbEconomyObservationAssemblyCatalogEntryRequestV1T[] firstObservation =
        StarsectorEconomyTypedWireV1.toObservationCatalog(firstCatalog);
    assertSame(firstObservation, StarsectorEconomyTypedWireV1.toObservationCatalog(firstCatalog));
    assertNotSame(
        firstObservation, StarsectorEconomyTypedWireV1.toObservationCatalog(secondCatalog));
  }

  @Test
  void reusesPolicyDtoOnlyForSameImmutablePolicyIdentity() {
    EconomyCompanyProjectionPolicyV1 firstPolicy = policy("policy-a", repeat('a'));
    EconomyCompanyProjectionPolicyV1 secondPolicy = policy("policy-b", repeat('b'));

    SxbEconomyCompanyProjectionPolicyRequestV1T firstProjection =
        StarsectorEconomyCompanyProjectionAdapterV1.encodePolicy(firstPolicy);
    assertSame(
        firstProjection, StarsectorEconomyCompanyProjectionAdapterV1.encodePolicy(firstPolicy));
    assertNotSame(
        firstProjection, StarsectorEconomyCompanyProjectionAdapterV1.encodePolicy(secondPolicy));

    SxbEconomyObservationAssemblyPolicyRequestV1T firstObservation =
        StarsectorEconomyTypedWireV1.toObservationPolicy(firstPolicy);
    assertSame(firstObservation, StarsectorEconomyTypedWireV1.toObservationPolicy(firstPolicy));
    assertNotSame(firstObservation, StarsectorEconomyTypedWireV1.toObservationPolicy(secondPolicy));
  }

  private static EconomyCompanyProjectionPolicyV1 policy(String version, String hash) {
    return new EconomyCompanyProjectionPolicyV1(
        version,
        Collections.<org.sectorbourse.contracts.economy.EconomySectorRoleV1>emptySet(),
        Collections.<org.sectorbourse.contracts.economy.EconomyIndustryKindV1>emptySet(),
        false,
        false,
        false,
        false,
        hash);
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
