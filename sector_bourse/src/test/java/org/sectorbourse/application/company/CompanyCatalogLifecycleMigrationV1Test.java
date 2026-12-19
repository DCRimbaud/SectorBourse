/*
 * 测试职责：验证 ABI110 严格 DTO 编码/响应解析、端口单次转发与 fail-closed 边界。
 * 边界：只使用不可变 DTO 和伪造原生调用，不加载 DLL、不读写存档。
 */
package org.sectorbourse.application.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CompanyCatalogRustHistoryRekeyCodecV1;
import org.sectorbourse.adapters.persistence.memory.CompanyLifecycleSnapshotCodec;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;

class CompanyCatalogLifecycleMigrationV1Test {
  @Test
  void encodesStrictRequestAndNativePortInvokesOnceWithoutFallback() {
    CompanyLifecycleSnapshotV1 source = snapshot();
    CompanyCatalogMigrationPlanV1 plan = plan(source);
    String encoded =
        CompanyCatalogRustHistoryRekeyCodecV1.encodeLifecycleMigrationRequest(source, plan);

    Map<String, Object> root = StrictJson.parseObject(encoded);
    assertEquals(Long.valueOf(1L), root.get("schemaVersion"));
    assertEquals(CompanyLifecycleSnapshotCodec.encode(source), root.get("snapshotJson"));
    Map<String, Object> planObject = object(root.get("plan"));
    Map<String, Object> item = object(array(planObject.get("items")).get(0));
    assertEquals(plan.items().get(0).legacyCompanyId(), item.get("legacyCompanyId"));
    assertEquals("MAPPED", item.get("status"));
    Map<String, Object> alias = object(item.get("alias"));
    assertEquals(
        plan.items().get(0).alias().get().portableCompanyId(), alias.get("portableCompanyId"));
    assertEquals(plan.items().get(0).targetInstrumentId(), item.get("targetInstrumentId"));

    AtomicReference<String> captured = new AtomicReference<String>();
    AtomicInteger calls = new AtomicInteger();
    CompanyCatalogLifecycleMigrationV1.PortV1 port =
        CompanyCatalogRustHistoryRekeyCodecV1.lifecycleMigrationPort(
            request -> {
              calls.incrementAndGet();
              captured.set(request);
              return successResponse(
                  source,
                  source.stateHash(),
                  identityStateMapJson(source),
                  identityCompanyMapJson(source),
                  identityEventMapJson(source));
            });
    CompanyCatalogLifecycleMigrationV1.ResultV1 result = port.migrate(source, plan);
    assertEquals(1, calls.get());
    assertEquals(encoded, captured.get());
    assertEquals(source, result.snapshot());
    String stateHash = source.states().get(0).stateHash();
    assertEquals(stateHash, result.stateHashesByLegacyHash().get(stateHash));

    AtomicInteger failingCalls = new AtomicInteger();
    CompanyCatalogLifecycleMigrationV1.PortV1 failingPort =
        CompanyCatalogRustHistoryRekeyCodecV1.lifecycleMigrationPort(
            request -> {
              failingCalls.incrementAndGet();
              throw new IllegalStateException("native lifecycle port unavailable");
            });
    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> failingPort.migrate(source, plan));
    assertEquals("native lifecycle port unavailable", failure.getMessage());
    assertEquals(1, failingCalls.get());
  }

  @Test
  void decodesSuccessStrictlyAndPreservesNativeInvalidInputDiagnostic() {
    CompanyLifecycleSnapshotV1 source = snapshot();
    String success =
        successResponse(
            source,
            source.stateHash(),
            identityStateMapJson(source),
            identityCompanyMapJson(source),
            identityEventMapJson(source));
    CompanyCatalogLifecycleMigrationV1.ResultV1 decoded =
        CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(success);
    assertEquals(source, decoded.snapshot());
    String stateHash = source.states().get(0).stateHash();
    assertEquals(stateHash, decoded.stateHashesByLegacyHash().get(stateHash));
    assertEquals(0, decoded.changedCompanies());
    assertEquals(0, decoded.changedStates());

    String unknown = success.substring(0, success.length() - 1) + ",\"unexpected\":true}";
    assertThrows(
        IllegalStateException.class,
        () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(unknown));

    String mismatchedHash =
        successResponse(
            source,
            repeat('f'),
            identityStateMapJson(source),
            identityCompanyMapJson(source),
            identityEventMapJson(source));
    assertThrows(
        IllegalStateException.class,
        () ->
            CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(mismatchedHash));

    String unclosed =
        successResponse(
            source,
            source.stateHash(),
            "{}",
            identityCompanyMapJson(source),
            identityEventMapJson(source));
    assertThrows(
        IllegalStateException.class,
        () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(unclosed));

    String error =
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"snapshotJson\":null,"
            + "\"snapshotStateHash\":null,\"stateHashesByLegacyHash\":null,"
            + "\"companyIdsByLegacyId\":null,\"eventHashesByLegacyHash\":null,"
            + "\"changedCompanies\":null,\"changedStates\":null,"
            + "\"diagnosticCode\":\"SXB-COMPANY-MIGRATION-PLAN\"}";
    IllegalArgumentException rejected =
        assertThrows(
            IllegalArgumentException.class,
            () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(error));
    assertTrue(rejected.getMessage().contains("SXB-COMPANY-MIGRATION-PLAN"));
  }

  @Test
  void rejectsNoncanonicalOrNonClosingResponseMaps() {
    CompanyLifecycleSnapshotV1 source = snapshot();
    String chain =
        successResponse(
            source,
            source.stateHash(),
            "{\""
                + repeat('a')
                + "\":\""
                + repeat('b')
                + "\",\""
                + repeat('b')
                + "\":\""
                + repeat('c')
                + "\"}",
            identityCompanyMapJson(source),
            identityEventMapJson(source));
    assertThrows(
        IllegalStateException.class,
        () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(chain));

    String unsorted =
        successResponse(
            source,
            source.stateHash(),
            "{\""
                + repeat('f')
                + "\":\""
                + repeat('f')
                + "\",\""
                + repeat('a')
                + "\":\""
                + repeat('a')
                + "\"}",
            identityCompanyMapJson(source),
            identityEventMapJson(source));
    assertThrows(
        IllegalStateException.class,
        () -> CompanyCatalogRustHistoryRekeyCodecV1.decodeLifecycleMigrationResponse(unsorted));
  }

  private static String successResponse(
      CompanyLifecycleSnapshotV1 snapshot,
      String snapshotStateHash,
      String stateHashesJson,
      String companyIdsJson,
      String eventHashesJson) {
    return "{\"schemaVersion\":1,\"status\":\"MIGRATED\",\"snapshotJson\":"
        + quote(CompanyLifecycleSnapshotCodec.encode(snapshot))
        + ",\"snapshotStateHash\":\""
        + snapshotStateHash
        + "\",\"stateHashesByLegacyHash\":"
        + stateHashesJson
        + ",\"companyIdsByLegacyId\":"
        + companyIdsJson
        + ",\"eventHashesByLegacyHash\":"
        + eventHashesJson
        + ",\"changedCompanies\":0,\"changedStates\":0,\"diagnosticCode\":null}";
  }

  private static String identityStateMapJson(CompanyLifecycleSnapshotV1 snapshot) {
    String stateHash = snapshot.states().get(0).stateHash();
    return "{\"" + stateHash + "\":\"" + stateHash + "\"}";
  }

  private static String identityCompanyMapJson(CompanyLifecycleSnapshotV1 snapshot) {
    String companyId = snapshot.states().get(0).identity().companyId();
    return "{\"" + companyId + "\":\"" + companyId + "\"}";
  }

  private static String identityEventMapJson(CompanyLifecycleSnapshotV1 snapshot) {
    String eventHash = snapshot.events().get(0).eventHash();
    return "{\"" + eventHash + "\":\"" + eventHash + "\"}";
  }

  private static CompanyCatalogMigrationPlanV1 plan(CompanyLifecycleSnapshotV1 snapshot) {
    String portable =
        CompanyPortableIdV1.derive(
            "vanilla", "hegemony", "industry", "company.hegemony.test_profile");
    CompanyCatalogV1 catalog =
        CompanyCatalogV1.of(
            Collections.singletonList(
                new CompanyCatalogEntryV1(
                    portable,
                    "company.hegemony.test_profile",
                    "vanilla",
                    "hegemony",
                    "industry",
                    "霸业主实集团",
                    "Hegemony Test Group",
                    "HGT",
                    "PUBLIC",
                    "PUBLIC")));
    return CompanyCatalogMigrationPlanV1.preview(
        Collections.singletonList(snapshot.states().get(0).identity()), catalog);
  }

  private static CompanyLifecycleSnapshotV1 snapshot() {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            2L,
            "company.hegemony.heavy_industry");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-a",
            "sxb-market-a",
            repeat('a'),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "heavy_industry",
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
            Optional.of(repeat('a')),
            repeat('b'),
            repeat('c'),
            RatePpm.ofUnitInterval(750_000L),
            1_000L,
            2_000L,
            Collections.singletonList("market-a"),
            Collections.singletonList(observation),
            Collections.<String>emptySet(),
            Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
            repeat('d'));
    CompanyLifecycleEventV1 event =
        new CompanyLifecycleEventV1(
            "company-event-a",
            "company-event-key-a",
            identity.companyId(),
            Optional.<CompanyLifecycleStateV1>empty(),
            state,
            7L,
            repeat('e'),
            CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED,
            repeat('d'));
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
            repeat('e'),
            Collections.singletonList(observation),
            Collections.<String>emptySet());
    CompanyLifecycleBatchRecordV1 record =
        new CompanyLifecycleBatchRecordV1(batch, repeat('d'), Collections.singletonList(event));
    return new CompanyLifecycleSnapshotV1(
        Collections.singletonList(state),
        Collections.singletonList(event),
        Collections.singletonList(record),
        1L);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static java.util.List<Object> array(Object value) {
    return (java.util.List<Object>) value;
  }

  private static String quote(String value) {
    StringBuilder result = new StringBuilder(value.length() + 16);
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character == '"' || character == '\\') {
        result.append('\\').append(character);
      } else if (character == '\n') {
        result.append("\\n");
      } else if (character == '\r') {
        result.append("\\r");
      } else if (character == '\t') {
        result.append("\\t");
      } else {
        result.append(character);
      }
    }
    result.append('"');
    return result.toString();
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
