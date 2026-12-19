/*
 * 测试职责：验证公司生命周期快照 canonical 往返、legacy 顺序和篡改拒绝。
 * 边界：只使用内存文本和不可变 fixture，不执行生命周期写入。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.company.InMemoryCompanyLifecycleService;

/** 公司生命周期快照的 canonical 往返与篡改测试。 */
class CompanyLifecycleSnapshotCodecTest {
  @Test
  void roundTripsCommittedCompanyStateEventAndBatch() {
    InMemoryCompanyLifecycleService service =
        new InMemoryCompanyLifecycleService(new ReentrantMutationBarrierV1());
    CompanyLifecyclePolicyV1 policy = policy();
    CompanyObservationBatchV1 batch =
        new CompanyObservationBatchV1(
            "scan-a",
            "batch-a",
            1L,
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            false,
            1L,
            source('a'),
            Collections.singletonList(observation()),
            Collections.<String>emptySet());
    service.observe(batch, policy);
    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();

    String encoded = CompanyLifecycleSnapshotCodec.encode(snapshot);
    CompanyLifecycleSnapshotV1 decoded = CompanyLifecycleSnapshotCodec.decode(encoded);

    assertEquals(snapshot, decoded);
    assertEquals(encoded, CompanyLifecycleSnapshotCodec.encode(decoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyLifecycleSnapshotCodec.decode(
                encoded.replace("\"schema_version\":1", "\"schema_version\":2")));
  }

  @Test
  void roundTripsEmptySnapshot() {
    CompanyLifecycleSnapshotV1 empty = CompanyLifecycleSnapshotV1.empty();
    assertEquals(
        empty, CompanyLifecycleSnapshotCodec.decode(CompanyLifecycleSnapshotCodec.encode(empty)));
  }

  @Test
  void roundTripsMultipleCompaniesSharingOneMarket() {
    InMemoryCompanyLifecycleService service =
        new InMemoryCompanyLifecycleService(new ReentrantMutationBarrierV1());
    CompanyObservationBatchV1 batch =
        new CompanyObservationBatchV1(
            "scan-shared-market",
            "batch-shared-market",
            1L,
            3L,
            CompanyScanStatus.COMPLETE,
            true,
            false,
            1L,
            source('e'),
            java.util.Arrays.asList(
                observation("market-a", "instance-a", "sector-a", 'f'),
                observation("market-a", "instance-b", "sector-b", '9')),
            Collections.<String>emptySet());
    service.observe(batch, policy());
    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();

    CompanyLifecycleSnapshotV1 decoded =
        CompanyLifecycleSnapshotCodec.decode(CompanyLifecycleSnapshotCodec.encode(snapshot));

    assertEquals(snapshot, decoded);
  }

  @Test
  void preservesBatchEventOrderWhenItDiffersFromLexicographicIds() {
    CompanyLifecycleSnapshotV1 reorderedSnapshot = reorderedBatchSnapshot();

    String encoded = CompanyLifecycleSnapshotCodec.encode(reorderedSnapshot);
    CompanyLifecycleSnapshotV1 decoded = CompanyLifecycleSnapshotCodec.decode(encoded);

    assertEquals(reorderedSnapshot, decoded);
    assertEquals(encoded, CompanyLifecycleSnapshotCodec.encode(decoded));
  }

  @Test
  void decodesLegacySortedEventIdsByUsingCommittedEventOrder() {
    CompanyLifecycleSnapshotV1 reorderedSnapshot = reorderedBatchSnapshot();
    String canonical = CompanyLifecycleSnapshotCodec.encode(reorderedSnapshot);
    String legacySorted = sortFirstEventIds(canonical);
    assertNotEquals(canonical, legacySorted);

    CompanyLifecycleSnapshotV1 decoded = CompanyLifecycleSnapshotCodec.decode(legacySorted);

    assertEquals(reorderedSnapshot, decoded);
    assertEquals(canonical, CompanyLifecycleSnapshotCodec.encode(decoded));
  }

  @Test
  void preservesLegacyObservationOrderForRewriting() {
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
            java.util.Arrays.asList(
                observation("market-b", "instance-b", "sector-b", '2'),
                observation("market-a", "instance-a", "sector-a", '1')),
            Collections.<String>emptySet(),
            true);
    service.observe(batch, policy());
    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();

    String encoded = CompanyLifecycleSnapshotCodec.encode(snapshot);
    assertTrue(
        encoded.indexOf("\"market_id\":\"market-b\"")
            < encoded.indexOf("\"market_id\":\"market-a\""));

    CompanyLifecycleSnapshotV1 decoded = CompanyLifecycleSnapshotCodec.decode(encoded);
    assertEquals(snapshot, decoded);
    assertEquals(encoded, CompanyLifecycleSnapshotCodec.encode(decoded));
  }

  private static CompanyLifecycleSnapshotV1 reorderedBatchSnapshot() {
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
            java.util.Arrays.asList(
                observation("market-a", "instance-a", "sector-a", '1'),
                observation("market-b", "instance-b", "sector-b", '2')),
            Collections.<String>emptySet());
    service.observe(batch, policy());
    CompanyLifecycleSnapshotV1 snapshot = service.captureSnapshot();
    CompanyLifecycleBatchRecordV1 original = snapshot.batches().get(0);
    assertEquals(original.events(), snapshot.events());
    List<CompanyLifecycleEventV1> reversed =
        new ArrayList<CompanyLifecycleEventV1>(original.events());
    Collections.reverse(reversed);
    CompanyLifecycleBatchRecordV1 reordered =
        new CompanyLifecycleBatchRecordV1(original.batch(), original.policyHash(), reversed);
    assertNotEquals(original.recordHash(), reordered.recordHash());
    List<CompanyLifecycleEventV1> reorderedSnapshotEvents =
        new ArrayList<CompanyLifecycleEventV1>(snapshot.events());
    Collections.reverse(reorderedSnapshotEvents);
    assertEquals(reversed, reorderedSnapshotEvents);
    assertEquals(
        reordered.recordHash(),
        new CompanyLifecycleBatchRecordV1(
                original.batch(), original.policyHash(), reorderedSnapshotEvents)
            .recordHash());
    CompanyLifecycleSnapshotV1 reorderedSnapshot =
        new CompanyLifecycleSnapshotV1(
            snapshot.states(),
            reorderedSnapshotEvents,
            Collections.singletonList(reordered),
            snapshot.environmentGeneration());
    return reorderedSnapshot;
  }

  private static String sortFirstEventIds(String encoded) {
    String marker = "\"event_ids\":[";
    int key = encoded.indexOf(marker);
    int start = key + marker.length();
    int end = encoded.indexOf(']', start);
    String values = encoded.substring(start, end);
    List<String> eventIds = new ArrayList<String>();
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("\"([0-9a-f]{64})\"").matcher(values);
    while (matcher.find()) {
      eventIds.add(matcher.group(1));
    }
    Collections.sort(eventIds);
    StringBuilder sorted = new StringBuilder();
    for (int index = 0; index < eventIds.size(); index++) {
      if (index > 0) {
        sorted.append(',');
      }
      sorted.append('"').append(eventIds.get(index)).append('"');
    }
    return encoded.substring(0, start) + sorted + encoded.substring(end);
  }

  private static CompanyLifecyclePolicyV1 policy() {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        "snapshot-test",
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

  private static CompanyMarketObservationV1 observation() {
    return observation("market-a", "instance-a", "sector-a", 'b');
  }

  private static CompanyMarketObservationV1 observation(
      String marketId, String marketInstanceId, String sector, char fingerprintCharacter) {
    return new CompanyMarketObservationV1(
        marketId,
        marketInstanceId,
        source(fingerprintCharacter),
        java.util.Optional.of("faction-a"),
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
    return String.join("", Collections.nCopies(64, String.valueOf(character)));
  }
}
