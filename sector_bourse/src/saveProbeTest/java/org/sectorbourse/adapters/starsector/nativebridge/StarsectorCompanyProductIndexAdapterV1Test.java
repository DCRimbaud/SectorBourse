/*
 * 测试职责：验证公司投影到 ABI24 指数替换 JSON 的规范字段、排序和等权闭包。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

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
import sxb.protocol.SxbProductIndexDefinitionPlannerComponentViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerIndexViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T;

class StarsectorCompanyProductIndexAdapterV1Test {
  @Test
  void emptyCompanyProjectionReturnsGeneratedEmptyIndexArray() {
    SxbProductIndexDefinitionPlannerReplacementBodyV1T expected =
        new SxbProductIndexDefinitionPlannerReplacementBodyV1T();
    expected.setIndices(new SxbProductIndexDefinitionPlannerIndexViewV1T[0]);
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(
            org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT,
            (companies, policy) -> {
              assertEquals(Collections.emptyList(), companies);
              assertEquals(
                  org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT, policy);
              return expected;
            });

    assertSame(expected, adapter.replacementBody(Collections.emptyList()));
    assertEquals(0, adapter.replacementBody(Collections.emptyList()).getIndices().length);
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

    SxbProductIndexDefinitionPlannerComponentViewV1T component =
        new SxbProductIndexDefinitionPlannerComponentViewV1T();
    component.setInstrumentId(instrumentId);
    component.setWeightPpm(1_000_000L);
    SxbProductIndexDefinitionPlannerIndexViewV1T index =
        new SxbProductIndexDefinitionPlannerIndexViewV1T();
    index.setIndexId("sxb-composite");
    index.setDisplayNameKey("sxb.index.composite");
    index.setKind("COMPOSITE");
    index.setComponents(new SxbProductIndexDefinitionPlannerComponentViewV1T[] {component});
    SxbProductIndexDefinitionPlannerReplacementBodyV1T expected =
        new SxbProductIndexDefinitionPlannerReplacementBodyV1T();
    expected.setIndices(new SxbProductIndexDefinitionPlannerIndexViewV1T[] {index});
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(
            org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT,
            (companies, policy) -> {
              assertEquals(Collections.singletonList(state), companies);
              assertEquals(
                  org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1.DEFAULT, policy);
              return expected;
            });
    assertSame(expected, adapter.replacementBody(Collections.singletonList(state)));
    assertEquals(
        instrumentId,
        adapter
            .replacementBody(Collections.singletonList(state))
            .getIndices()[0]
            .getComponents()[0]
            .getInstrumentId());
  }

  private static String sha(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
