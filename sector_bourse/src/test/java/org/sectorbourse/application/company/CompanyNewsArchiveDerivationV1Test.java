/*
 * 职责：验证历史新闻档案合并对既有持久化条目和新派生条目的幂等/冲突语义。
 * 边界：使用显式不可变条目夹具，不构造游戏 runtime。
 */
package org.sectorbourse.application.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;

class CompanyNewsArchiveDerivationV1Test {
  private static final String HASH_A =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String HASH_B =
      "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";

  @Test
  void mergeKeepsExistingHistoryAddsNewEntriesAndDeduplicatesEqualIdentity() {
    CompanyNewsArchiveEntryV1 first = signal(1L);
    CompanyNewsArchiveEntryV1 second = signal(2L);
    CompanyNewsArchiveSnapshotV1 existing =
        new CompanyNewsArchiveSnapshotV1(Collections.singletonList(first));
    CompanyNewsArchiveSnapshotV1 derived =
        new CompanyNewsArchiveSnapshotV1(Arrays.asList(first, second));

    CompanyNewsArchiveSnapshotV1 merged = CompanyNewsArchiveDerivationV1.merge(existing, derived);

    assertEquals(2, merged.entryCount());
    assertTrue(merged.entries().contains(first));
    assertTrue(merged.entries().contains(second));
    assertEquals(merged, CompanyNewsArchiveDerivationV1.merge(merged, derived));
  }

  @Test
  void mergeRejectsSameIdentityWithDifferentPayload() {
    CompanyNewsArchiveEntryV1 first = signal(1L);
    CompanyNewsArchiveEntryV1 conflict =
        CompanyNewsArchiveEntryV1.restore(
            "company-a",
            Optional.of("market-a"),
            2L,
            0L,
            CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL,
            "source-a",
            HASH_A,
            Optional.of(PublicMarketSignalKindV1.COMMODITY_DEFICIT),
            OptionalLong.of(-100L),
            Optional.<CompanyLifecycleReasonCodeV1>empty());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyNewsArchiveDerivationV1.merge(
                new CompanyNewsArchiveSnapshotV1(Collections.singletonList(first)),
                new CompanyNewsArchiveSnapshotV1(Collections.singletonList(conflict))));
  }

  private static CompanyNewsArchiveEntryV1 signal(long day) {
    boolean first = day == 1L;
    return CompanyNewsArchiveEntryV1.restore(
        "company-a",
        Optional.of("market-a"),
        day,
        0L,
        CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL,
        first ? "source-a" : "source-b",
        first ? HASH_A : HASH_B,
        Optional.of(PublicMarketSignalKindV1.COMMODITY_DEFICIT),
        OptionalLong.of(-100L),
        Optional.<CompanyLifecycleReasonCodeV1>empty());
  }
}
