/*
 * 测试职责：比对 Java 公司身份与 observation 和共享 Rust fixture。
 * 边界：只读丢弃式 fixture，不启动 runtime、不接触游戏存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;

/** 公司身份与 observation 的冻结夹具检查。 */
class CompanyIdentityRustParityTest {
  @Test
  void identityAndObservationMatchSharedRustFixture() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/company/company-identity-v1.properties");
    CompanyIdentityV1 consortium =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "core",
            Optional.<String>empty(),
            3L,
            "company.hegemony.core");
    CompanyIdentityV1 independent =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "core",
            Optional.of("market-a"),
            4L,
            "company.hegemony.market-a");
    CompanyIdentityV1 catalogBacked =
        CompanyIdentityV1.fromCatalog(
            new CompanyCatalogOriginV1(
                "vanilla", "hegemony", "industry", "company.hegemony.aurelian_industrial_group"),
            "heavy_industry",
            5L,
            "company.hegemony.industry");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-a",
            "sxb-market-a",
            repeat("a"),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "core",
            true,
            RatePpm.ofUnitInterval(750_000L),
            1_000L,
            2_000L,
            true,
            true,
            7L,
            true);

    assertEquals(fixture.getProperty("ConsortiumCompanyId"), consortium.companyId());
    assertEquals(fixture.getProperty("IndependentCompanyId"), independent.companyId());
    assertEquals(fixture.getProperty("CatalogPortableCompanyId"), catalogBacked.companyId());
    assertEquals(
        Boolean.parseBoolean(fixture.getProperty("ObservationEligible")),
        observation.eligibleForDefaultNpcAggregation());
  }

  @Test
  void lifecycleStateAndEventMatchSharedRustHashes() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/company/company-identity-v1.properties");
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "core",
            Optional.<String>empty(),
            3L,
            "company.hegemony.core");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-a",
            "sxb-market-a",
            repeat("a"),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "core",
            true,
            RatePpm.ofUnitInterval(750_000L),
            1_000L,
            2_000L,
            true,
            true,
            7L,
            true);
    CompanyLifecycleStateV1 state =
        new CompanyLifecycleStateV1(
            identity,
            MarketExistence.PRESENT,
            ObservationQuality.VALID,
            HistoryMaturity.PARTIAL_HISTORY,
            OwnershipReview.NONE,
            InstrumentLifecycle.ACTIVE,
            false,
            1L,
            1,
            1,
            0,
            0,
            0,
            0,
            7L,
            Optional.of(repeat("a")),
            repeat("b"),
            repeat("c"),
            RatePpm.ofUnitInterval(750_000L),
            1_000L,
            2_000L,
            Collections.singletonList("market-a"),
            Collections.singletonList(observation),
            Collections.<String>emptySet(),
            Collections.<CompanyLifecycleBlockerV1>emptySet(),
            repeat("d"));
    CompanyLifecycleEventV1 event =
        new CompanyLifecycleEventV1(
            "company-event-a",
            "company-event-key-a",
            identity.companyId(),
            Optional.<CompanyLifecycleStateV1>empty(),
            state,
            7L,
            repeat("e"),
            CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED,
            repeat("d"));
    CompanyObservationBatchV1 batch =
        new CompanyObservationBatchV1(
            "scan-a",
            "company-batch-a",
            1L,
            7L,
            CompanyScanStatus.COMPLETE,
            true,
            false,
            1L,
            repeat("e"),
            Collections.singletonList(observation),
            Collections.<String>emptySet());
    CompanyLifecycleBatchRecordV1 batchRecord =
        new CompanyLifecycleBatchRecordV1(batch, repeat("d"), Collections.singletonList(event));
    CompanyLifecycleSnapshotV1 snapshot =
        new CompanyLifecycleSnapshotV1(
            Collections.singletonList(state),
            Collections.singletonList(event),
            Collections.singletonList(batchRecord),
            1L);

    assertEquals(fixture.getProperty("StateHash"), state.stateHash());
    assertEquals(fixture.getProperty("EventHash"), event.eventHash());
    assertEquals(fixture.getProperty("BatchHash"), batchRecord.batchHash());
    assertEquals(fixture.getProperty("BatchRecordHash"), batchRecord.recordHash());
    assertEquals(fixture.getProperty("SnapshotHash"), snapshot.stateHash());
    String source = loadText("rust/fixtures/company/company-lifecycle-snapshot-v1.json");
    assertEquals(source, CompanyLifecycleSnapshotCodec.encode(snapshot));
    assertEquals(snapshot.stateHash(), CompanyLifecycleSnapshotCodec.decode(source).stateHash());
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static String loadText(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
  }

  private static String repeat(String value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
