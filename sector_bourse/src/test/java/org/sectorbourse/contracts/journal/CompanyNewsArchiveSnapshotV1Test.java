/*
 * 职责：验证公司历史新闻档案的稳定排序、来源去重和显式分页边界。
 * 边界：只构造不可变合同夹具，不读取游戏或 UI。
 */
package org.sectorbourse.contracts.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;

class CompanyNewsArchiveSnapshotV1Test {
  @Test
  void sortsNewestFirstByCompanyDayTickKindAndSourceHash() {
    List<CompanyNewsArchiveEntryV1> entries = new ArrayList<CompanyNewsArchiveEntryV1>();
    entries.add(signal("company-a", 10L, 1L, 3));
    entries.add(lifecycle("company-a", 10L, 4));
    entries.add(signal("company-b", 20L, 0L, 2));
    entries.add(signal("company-a", 11L, 0L, 1));

    CompanyNewsArchiveSnapshotV1 archive = new CompanyNewsArchiveSnapshotV1(entries);
    List<CompanyNewsArchiveEntryV1> companyA = archive.entriesForCompany("company-a");

    assertEquals(3, companyA.size());
    assertEquals(11L, companyA.get(0).gameDay());
    assertEquals(10L, companyA.get(1).gameDay());
    assertEquals(CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL, companyA.get(1).kind());
    assertEquals(CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT, companyA.get(2).kind());
    assertEquals(1, archive.entriesForCompany("company-b").size());
    assertTrue(archive.entriesForCompany("company-missing").isEmpty());
  }

  @Test
  void duplicateEntryIdentityWithConflictingPayloadFailsClosed() {
    List<CompanyNewsArchiveEntryV1> entries = new ArrayList<CompanyNewsArchiveEntryV1>();
    entries.add(signal("company-a", 5L, 0L, 1));
    entries.add(signal("company-a", 5L, 1L, 1));

    assertThrows(IllegalArgumentException.class, () -> new CompanyNewsArchiveSnapshotV1(entries));
  }

  @Test
  void pagesClampIndexAndExposeTotalAndNeighborsAcrossZeroToOneHundredToThousandRows() {
    assertEmptyPage(new CompanyNewsArchiveSnapshotV1().page("company-a", 99, 10));
    assertPageRanges(1);
    assertPageRanges(5);
    assertPageRanges(100);
    assertPageRanges(1000);
  }

  @Test
  void expiredSignalsRemainInHistoryAndPageSizeMustBePositive() {
    CompanyNewsArchiveSnapshotV1 archive =
        new CompanyNewsArchiveSnapshotV1(
            java.util.Arrays.asList(
                lifecycle("company-a", 5L, 0),
                signal("company-a", 2L, 0L, 9999),
                signal("company-a", 900L, 0L, 9998)));

    CompanyNewsArchiveSnapshotV1.PageV1 page = archive.page("company-a", 0, 10);

    assertEquals(3, page.totalRows());
    assertEquals(900L, page.rows().get(0).gameDay());
    assertEquals(5L, page.rows().get(1).gameDay());
    assertEquals(2L, page.rows().get(2).gameDay());
    assertThrows(IllegalArgumentException.class, () -> archive.page("company-a", 0, 0));
    assertThrows(IllegalArgumentException.class, () -> archive.page("company-a", 0, -1));
  }

  private static void assertPageRanges(int totalRows) {
    List<CompanyNewsArchiveEntryV1> entries = new ArrayList<CompanyNewsArchiveEntryV1>();
    for (int index = 0; index < totalRows; index++) {
      entries.add(signal("company-a", index, 0L, index));
    }
    CompanyNewsArchiveSnapshotV1 archive = new CompanyNewsArchiveSnapshotV1(entries);
    int pageSize = totalRows == 1000 ? 100 : Math.max(1, totalRows);
    int expectedPages = Math.max(1, (totalRows + pageSize - 1) / pageSize);
    CompanyNewsArchiveSnapshotV1.PageV1 first = archive.page("company-a", 0, pageSize);
    CompanyNewsArchiveSnapshotV1.PageV1 clamped =
        archive.page("company-a", Integer.MAX_VALUE, pageSize);

    assertEquals(totalRows, first.totalRows());
    assertEquals(expectedPages, first.pageCount());
    assertEquals(0, first.pageIndex());
    assertEquals(Math.min(totalRows, pageSize), first.rows().size());
    if (totalRows > 0) {
      assertEquals(totalRows - 1L, first.rows().get(0).gameDay());
    }
    assertEquals(expectedPages - 1, clamped.pageIndex());
    assertTrue(clamped.hasNext() == false);
    assertEquals(expectedPages > 1, clamped.hasPrevious());
  }

  private static void assertEmptyPage(CompanyNewsArchiveSnapshotV1.PageV1 page) {
    assertTrue(page.rows().isEmpty());
    assertEquals(0, page.pageIndex());
    assertEquals(1, page.pageCount());
    assertEquals(0, page.totalRows());
    assertFalse(page.hasPrevious());
    assertFalse(page.hasNext());
  }

  private static CompanyNewsArchiveEntryV1 signal(
      String companyId, long day, long tick, int index) {
    return CompanyNewsArchiveEntryV1.restore(
        companyId,
        Optional.of("market-a"),
        day,
        tick,
        CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL,
        "signal-" + index,
        hash(index + 1),
        Optional.of(PublicMarketSignalKindV1.COMMODITY_DEFICIT),
        OptionalLong.of(-100L + index),
        Optional.<CompanyLifecycleReasonCodeV1>empty());
  }

  private static CompanyNewsArchiveEntryV1 lifecycle(String companyId, long day, int index) {
    return CompanyNewsArchiveEntryV1.restore(
        companyId,
        Optional.<String>empty(),
        day,
        0L,
        CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT,
        "event-" + index,
        hash(index + 5000),
        Optional.<PublicMarketSignalKindV1>empty(),
        OptionalLong.empty(),
        Optional.of(CompanyLifecycleReasonCodeV1.COMPANY_LISTED));
  }

  private static String hash(int value) {
    return String.format(java.util.Locale.ROOT, "%064x", Integer.valueOf(value));
  }
}
