/*
 * 测试职责：验证公司生命周期 camelCase typed wire 保留持久化顺序、显式哈希和规范访问语义。
 * 边界：只使用内存值对象与共享映射器，不加载 DLL、不访问游戏或正式存档。
 * 失败语义：字段集合漂移、错误版本、排序语义回归或 legacy 顺序丢失都必须失败。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.company.InMemoryCompanyLifecycleService;

/** 公司生命周期 typed wire 契约与旧顺序兼容性测试。 */
class CompanyLifecycleTypedWireContractTest {
  @Test
  void preservesBatchEventAndSnapshotEventOrderThroughTypedWire() {
    InMemoryCompanyLifecycleService service =
        new InMemoryCompanyLifecycleService(new ReentrantMutationBarrierV1());
    CompanyObservationBatchV1 batch =
        new CompanyObservationBatchV1(
            "scan-event-order",
            "batch-event-order",
            1L,
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            false,
            1L,
            source('7'),
            Arrays.asList(
                observation("market-a", "instance-a", "sector-a", '1'),
                observation("market-b", "instance-b", "sector-b", '2')),
            Collections.<String>emptySet());
    service.observe(batch, policy());
    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();
    CompanyLifecycleBatchRecordV1 original = snapshot.batches().get(0);
    assertEquals(2, original.events().size());

    List<CompanyLifecycleEventV1> reversed =
        new ArrayList<CompanyLifecycleEventV1>(original.events());
    Collections.reverse(reversed);
    List<CompanyLifecycleEventV1> reversedSnapshotEvents =
        new ArrayList<CompanyLifecycleEventV1>(snapshot.events());
    Collections.reverse(reversedSnapshotEvents);
    assertEquals(reversed, reversedSnapshotEvents);

    CompanyLifecycleBatchRecordV1 reorderedRecord =
        new CompanyLifecycleBatchRecordV1(original.batch(), original.policyHash(), reversed);
    assertNotEquals(original.recordHash(), reorderedRecord.recordHash());
    CompanyLifecycleSnapshotV1 reorderedSnapshot =
        new CompanyLifecycleSnapshotV1(
            snapshot.states(),
            reversedSnapshotEvents,
            Collections.singletonList(reorderedRecord),
            snapshot.environmentGeneration());

    Map<String, Object> wire = reorderedSnapshot.toAbiWireFields();
    assertEquals(eventIds(reorderedSnapshot), wireEventIds(wire));
    assertEquals(eventIds(reorderedRecord.events()), wireBatchEventIds(wire));

    CompanyLifecycleSnapshotV1 decoded =
        CompanyLifecycleSnapshotV1.fromAbiWireFields(wire, "reordered lifecycle wire");
    assertEquals(reorderedSnapshot, decoded);
    assertEquals(reorderedSnapshot.stateHash(), decoded.stateHash());
    assertEquals(eventIds(reorderedRecord.events()), eventIds(decoded.batches().get(0).events()));
    assertEquals(wire, decoded.toAbiWireFields());
  }

  @Test
  void preservesLegacyObservationOrderForPersistenceAndCanonicalAccess() {
    InMemoryCompanyLifecycleService service =
        new InMemoryCompanyLifecycleService(new ReentrantMutationBarrierV1());
    CompanyObservationBatchV1 batch =
        new CompanyObservationBatchV1(
            "scan-legacy-observation-order",
            "batch-legacy-observation-order",
            1L,
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            false,
            1L,
            source('6'),
            Arrays.asList(
                observation("market-b", "instance-b", "sector-b", '2'),
                observation("market-a", "instance-a", "sector-a", '1')),
            Collections.<String>emptySet(),
            true);
    service.observe(batch, policy());
    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();
    CompanyLifecycleBatchRecordV1 record = snapshot.batches().get(0);
    assertEquals(
        Arrays.asList("market-b", "market-a"),
        marketIds(record.batch().sourceObservationsForPersistence()));
    assertEquals(Arrays.asList("market-a", "market-b"), marketIds(record.batch().observations()));

    Map<String, Object> wire = snapshot.toAbiWireFields();
    assertEquals(Arrays.asList("market-b", "market-a"), wireObservationMarketIds(wire));

    CompanyLifecycleSnapshotV1 decoded =
        CompanyLifecycleSnapshotV1.fromAbiWireFields(wire, "legacy observation wire");
    CompanyObservationBatchV1 decodedBatch = decoded.batches().get(0).batch();
    assertEquals(snapshot, decoded);
    assertEquals(Arrays.asList("market-a", "market-b"), marketIds(decodedBatch.observations()));
    assertEquals(
        Arrays.asList("market-b", "market-a"),
        marketIds(decodedBatch.sourceObservationsForPersistence()));
    assertEquals(wire, decoded.toAbiWireFields());
  }

  @Test
  void sortsBlockersByPersistedNameAndPreservesWireShape() {
    Set<CompanyLifecycleBlockerV1> input = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    input.add(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET);
    input.add(CompanyLifecycleBlockerV1.DELIST_PENDING);
    CompanyLifecycleStateV1 state = blockedState(input);
    assertEquals(
        Arrays.asList(
            CompanyLifecycleBlockerV1.DELIST_PENDING,
            CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET),
        new ArrayList<CompanyLifecycleBlockerV1>(state.blockers()));

    CompanyLifecycleSnapshotV1 snapshot =
        new CompanyLifecycleSnapshotV1(
            Collections.singletonList(state),
            Collections.<CompanyLifecycleEventV1>emptyList(),
            Collections.<CompanyLifecycleBatchRecordV1>emptyList(),
            1L);
    Map<String, Object> wire = snapshot.toAbiWireFields();
    assertEquals(Arrays.asList("DELIST_PENDING", "PLAYER_OWNED_MARKET"), wireBlockerNames(wire));

    CompanyLifecycleSnapshotV1 decoded =
        CompanyLifecycleSnapshotV1.fromAbiWireFields(wire, "blocker order wire");
    assertEquals(snapshot, decoded);
    assertEquals(
        Arrays.asList(
            CompanyLifecycleBlockerV1.DELIST_PENDING,
            CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET),
        new ArrayList<CompanyLifecycleBlockerV1>(decoded.states().get(0).blockers()));
  }

  @Test
  void rejectsUnknownMissingAndWrongVersionWireFields() {
    Map<String, Object> base = CompanyLifecycleSnapshotV1.empty().toAbiWireFields();

    Map<String, Object> unknown = new LinkedHashMap<String, Object>(base);
    unknown.put("unexpected", Boolean.TRUE);
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyLifecycleSnapshotV1.fromAbiWireFields(unknown, "unknown field wire"));

    Map<String, Object> missing = new LinkedHashMap<String, Object>(base);
    missing.remove("events");
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyLifecycleSnapshotV1.fromAbiWireFields(missing, "missing field wire"));

    Map<String, Object> wrongVersion = new LinkedHashMap<String, Object>(base);
    wrongVersion.put("schemaVersion", Long.valueOf(2L));
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyLifecycleSnapshotV1.fromAbiWireFields(wrongVersion, "wrong version wire"));

    Map<String, Object> malformedState = new LinkedHashMap<String, Object>(base);
    malformedState.put("states", Collections.singletonList(new LinkedHashMap<String, Object>()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyLifecycleSnapshotV1.fromAbiWireFields(
                malformedState, "malformed nested state wire"));
  }

  private static CompanyLifecycleStateV1 blockedState(Set<CompanyLifecycleBlockerV1> blockers) {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-a",
            "sector-a",
            Optional.<String>empty(),
            0L,
            "company.wire.faction-a.sector-a");
    CompanyMarketObservationV1 observation = observation("market-a", "instance-a", "sector-a", 'a');
    return new CompanyLifecycleStateV1(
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
        Optional.of(source('a')),
        source('b'),
        source('c'),
        RatePpm.ofUnitInterval(1_000_000L),
        100L,
        200L,
        Collections.singletonList("market-a"),
        Collections.singletonList(observation),
        Collections.<String>emptySet(),
        blockers,
        source('d'));
  }

  private static CompanyLifecyclePolicyV1 policy() {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        "typed-wire-test",
        1,
        0L,
        0L,
        RatePpm.ofUnitInterval(1_000_000L),
        false,
        2,
        RatePpm.ofUnitInterval(1_000_000L),
        0L,
        0L,
        2,
        1,
        2,
        1,
        2,
        365,
        RatePpm.ofUnitInterval(500_000L),
        RatePpm.ofUnitInterval(200_000L),
        2);
  }

  private static CompanyMarketObservationV1 observation(
      String marketId, String marketInstanceId, String sector, char fingerprintCharacter) {
    return new CompanyMarketObservationV1(
        marketId,
        marketInstanceId,
        source(fingerprintCharacter),
        Optional.of("faction-a"),
        CompanyMarketOwnership.NPC,
        CompanyMarketVisibility.VISIBLE,
        sector,
        true,
        RatePpm.ofUnitInterval(1_000_000L),
        100L,
        200L,
        true,
        true,
        1L,
        false);
  }

  private static String source(char character) {
    char[] characters = new char[64];
    Arrays.fill(characters, character);
    return new String(characters);
  }

  private static List<String> eventIds(CompanyLifecycleSnapshotV1 snapshot) {
    return eventIds(snapshot.events());
  }

  private static List<String> eventIds(List<CompanyLifecycleEventV1> events) {
    List<String> result = new ArrayList<String>(events.size());
    for (CompanyLifecycleEventV1 event : events) {
      result.add(event.eventId());
    }
    return result;
  }

  private static List<String> marketIds(List<CompanyMarketObservationV1> observations) {
    List<String> result = new ArrayList<String>(observations.size());
    for (CompanyMarketObservationV1 observation : observations) {
      result.add(observation.marketId());
    }
    return result;
  }

  private static List<String> wireEventIds(Map<String, Object> wire) {
    List<String> result = new ArrayList<String>();
    for (Object item : array(wire.get("events"))) {
      result.add((String) object(item).get("eventId"));
    }
    return result;
  }

  private static List<String> wireBatchEventIds(Map<String, Object> wire) {
    List<String> result = new ArrayList<String>();
    Map<String, Object> record = object(array(wire.get("batches")).get(0));
    for (Object item : array(record.get("eventIds"))) {
      result.add((String) item);
    }
    return result;
  }

  private static List<String> wireObservationMarketIds(Map<String, Object> wire) {
    List<String> result = new ArrayList<String>();
    Map<String, Object> record = object(array(wire.get("batches")).get(0));
    Map<String, Object> batch = object(record.get("batch"));
    for (Object item : array(batch.get("observations"))) {
      result.add((String) object(item).get("marketId"));
    }
    return result;
  }

  private static List<String> wireBlockerNames(Map<String, Object> wire) {
    List<String> result = new ArrayList<String>();
    Map<String, Object> state = object(array(wire.get("states")).get(0));
    for (Object item : array(state.get("blockers"))) {
      result.add((String) item);
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> array(Object value) {
    return (List<Object>) value;
  }
}
