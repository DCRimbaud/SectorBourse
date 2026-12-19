/*
 * 测试职责：验证停产基线快照的规范排序、哈希、空状态与输入拒绝。
 * 边界：纯内存合同测试，不读取游戏或持久化存储。
 */
package org.sectorbourse.contracts.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class IndustryDisruptionLedgerSnapshotV1Test {
  @Test
  void emptyLedgerHasNoBaselineAndHashChangesWithEvidenceOrDay() {
    IndustryDisruptionLedgerSnapshotV1 empty = IndustryDisruptionLedgerSnapshotV1.empty();
    IndustryDisruptionFacilityEvidenceV1 facility =
        evidence("market-a:industry-a", 30_000L, 60_000L);
    IndustryDisruptionLedgerSnapshotV1 first =
        new IndustryDisruptionLedgerSnapshotV1(1L, Collections.singletonList(facility));
    IndustryDisruptionLedgerSnapshotV1 nextDay =
        new IndustryDisruptionLedgerSnapshotV1(2L, Collections.singletonList(facility));

    assertTrue(empty.isEmpty());
    assertEquals(-1L, empty.lastGameDay());
    assertFalse(first.isEmpty());
    assertNotEquals(empty.stateHash(), first.stateHash());
    assertNotEquals(first.observationHash(), nextDay.observationHash());
    assertNotEquals(first.stateHash(), nextDay.stateHash());
  }

  @Test
  void sortsByFacilityAndRejectsDuplicateOrInvalidInput() {
    IndustryDisruptionFacilityEvidenceV1 first = evidence("market-a:industry-a", 10L, 1_000L);
    IndustryDisruptionFacilityEvidenceV1 second = evidence("market-b:industry-b", 20L, 2_000L);
    IndustryDisruptionLedgerSnapshotV1 forward =
        new IndustryDisruptionLedgerSnapshotV1(1L, Arrays.asList(first, second));
    IndustryDisruptionLedgerSnapshotV1 reverse =
        new IndustryDisruptionLedgerSnapshotV1(1L, Arrays.asList(second, first));

    assertEquals(forward, reverse);
    assertEquals("market-a:industry-a", forward.facilities().get(0).facilityId());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndustryDisruptionLedgerSnapshotV1(
                1L, Arrays.asList(first, evidence("market-a:industry-a", 10L, 1_000L))));
    assertThrows(
        IllegalArgumentException.class,
        () -> new IndustryDisruptionLedgerSnapshotV1(-1L, Collections.singletonList(first)));
  }

  private static IndustryDisruptionFacilityEvidenceV1 evidence(
      String facilityId, long income, long remainingDaysMilli) {
    return IndustryDisruptionFacilityEvidenceV1.of(
        facilityId,
        OptionalLong.of(income),
        OptionalLong.of(remainingDaysMilli),
        OptionalLong.of(0L),
        OptionalLong.of(0L),
        false,
        true);
  }
}
