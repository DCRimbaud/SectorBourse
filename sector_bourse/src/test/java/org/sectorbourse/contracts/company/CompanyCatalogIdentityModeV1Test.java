/*
 * 测试职责：验证新档、旧档与混合股票 lane 的目录身份模式判定。
 * 失败不变量：混合 legacy/portable 股票集合必须拒绝继续开日。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.market.RatePpm;

class CompanyCatalogIdentityModeV1Test {
  @Test
  void emptyAndPortableSnapshotsEnableCatalogContinuationWhileLegacyLocksIt() {
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.test.legacy");
    CompanyIdentityV1 portable =
        CompanyIdentityV1.fromCatalog(
            new CompanyCatalogOriginV1(
                "vanilla", "hegemony", "industry", "company.hegemony.industry_group"),
            "heavy_industry",
            0L,
            "sxb.company.test.portable");

    assertTrue(
        CompanyCatalogIdentityModeV1.catalogContinuationEnabled(
            Collections.<CompanyLifecycleStateV1>emptyList()));
    assertFalse(
        CompanyCatalogIdentityModeV1.catalogContinuationEnabled(
            Collections.singletonList(state(legacy))));
    assertTrue(
        CompanyCatalogIdentityModeV1.catalogContinuationEnabled(
            Collections.singletonList(state(portable))));
  }

  @Test
  void marketSetDetectsCatalogAndRejectsMixedCompanyInstruments() {
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.test.legacy");
    CompanyIdentityV1 portable =
        CompanyIdentityV1.fromCatalog(
            new CompanyCatalogOriginV1(
                "vanilla", "hegemony", "industry", "company.hegemony.industry_group"),
            "heavy_industry",
            0L,
            "sxb.company.test.portable");
    String legacyInstrument = EquityInstrumentIdentityV1.forCompany(legacy);
    String portableInstrument = EquityInstrumentIdentityV1.forCompany(portable);

    assertFalse(
        CompanyCatalogIdentityModeV1.catalogMarketSet(Collections.singletonList(legacyInstrument)));
    assertTrue(
        CompanyCatalogIdentityModeV1.catalogMarketSet(
            Collections.singletonList(portableInstrument)));
    assertFalse(
        CompanyCatalogIdentityModeV1.catalogMarketSet(Collections.singletonList("commodity.fuel")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyCatalogIdentityModeV1.catalogMarketSet(
                Arrays.asList(legacyInstrument, portableInstrument)));
  }

  private static CompanyLifecycleStateV1 state(CompanyIdentityV1 identity) {
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-a",
            "instance-a",
            repeat('a'),
            Optional.of(identity.factionId()),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            identity.normalizedSector(),
            true,
            RatePpm.ofUnitInterval(1_000_000L),
            100L,
            200L,
            true,
            true,
            1L,
            false);
    return new CompanyLifecycleStateV1(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.MATURE,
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
        Optional.of(repeat('b')),
        CompanyLifecycleHashV1.fingerprintSetHash(Collections.singletonList(observation)),
        CompanyLifecycleHashV1.ownershipEvidenceHash(Collections.singletonList(observation)),
        RatePpm.ofUnitInterval(1_000_000L),
        100L,
        200L,
        Collections.singletonList("market-a"),
        Collections.singletonList(observation),
        Collections.<String>emptySet(),
        Collections.<CompanyLifecycleBlockerV1>emptySet(),
        repeat('c'));
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
