/*
 * 测试职责：验证公司投影到 ABI24 指数替换 JSON 的规范字段、排序和等权闭包。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;

class StarsectorCompanyProductIndexAdapterV1Test {
  @Test
  void emptyCompanyProjectionEmitsCanonicalEmptyIndexArray() {
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(
            org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT,
            (companies, policy) -> {
              assertEquals(Collections.emptyList(), companies);
              assertEquals(
                  org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT, policy);
              return "{\"indices\":[]}";
            });

    assertEquals("{\"indices\":[]}", adapter.replacementBody(Collections.emptyList()));
  }

  @Test
  void singleEligibleCompanyProducesCanonicalCompositeComponent() {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "REFINING",
            Optional.of("jangala"),
            0L,
            "company.jangala");
    String instrumentId =
        org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1.forCompany(identity);
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "jangala",
            "jangala:1",
            sha('a'),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "REFINING",
            true,
            RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR),
            100L,
            100L,
            true,
            true,
            0L,
            false);
    CompanyLifecycleStateV1 state =
        new CompanyLifecycleStateV1(
            identity,
            MarketExistence.PRESENT,
            ObservationQuality.VALID,
            HistoryMaturity.COLD_START,
            OwnershipReview.NONE,
            InstrumentLifecycle.ACTIVE,
            true,
            1L,
            1,
            1,
            0,
            0,
            1,
            0,
            1L,
            Optional.of(sha('b')),
            sha('c'),
            sha('d'),
            RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR),
            100L,
            100L,
            Collections.singletonList("jangala"),
            Collections.singletonList(observation),
            Collections.<String>emptySet(),
            Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
            sha('e'));

    String expected =
        "{\"indices\":[{\"indexId\":\"sxb-composite\","
            + "\"displayNameKey\":\"sxb.index.composite\",\"kind\":\"COMPOSITE\","
            + "\"components\":[{\"instrumentId\":\""
            + instrumentId
            + "\",\"weightPpm\":1000000}]}]}";
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(
            org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT,
            (companies, policy) -> {
              assertEquals(Collections.singletonList(state), companies);
              assertEquals(
                  org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT, policy);
              return expected;
            });
    assertEquals(expected, adapter.replacementBody(Collections.singletonList(state)));
  }

  private static String sha(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
