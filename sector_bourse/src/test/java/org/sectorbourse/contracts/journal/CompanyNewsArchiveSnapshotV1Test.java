/*
 * 测试职责：冻结 ABI153 排序、空分页和状态哈希在 Java 薄 DTO 上的线协议映射。
 * 边界：固定响应由测试显式提供，不在 Java 侧重实现排序、分页或 SHA-256。
 */
package org.sectorbourse.contracts.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import sxb.protocol.SxbCompanyNewsArchiveEntryResponseV1T;
import sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveResultV1T;

class CompanyNewsArchiveSnapshotV1Test {
  private static final String EMPTY_HASH =
      "277d340c333298b6b14b70e41abbcf732e0c5092c558b271b6d612546a029037";
  private static final String SORTED_HASH =
      "74fc7bf4cba8396229c36aa5a95a2352277c161386fb5f59f0360d3851708cb4";

  static {
    CompanyNewsArchiveTestSupportV1.bind();
  }

  @BeforeEach
  void clearResponder() {
    CompanyNewsArchiveTestSupportV1.respondWith(
        request -> {
          throw new IllegalStateException("unexpected ABI153 request: " + request.getKind());
        });
  }

  @Test
  void mapsSortedRustArchiveAndFrozenStateHash() {
    CompanyNewsArchiveTestSupportV1.respondWith(
        request -> {
          assertEquals("PROJECT_ARCHIVE", request.getKind());
          assertEquals(4, request.getEntries().length);
          return CompanyNewsArchiveTestSupportV1.projected(
              result(
                  new SxbCompanyNewsArchiveEntryResponseV1T[] {
                    signalEntry("company-a", 11L, 0L, 1, -99L),
                    signalEntry("company-a", 10L, 1L, 3, -97L),
                    lifecycleEntry("company-a", 10L, 4),
                    signalEntry("company-b", 20L, 0L, 2, -98L)
                  },
                  new SxbCompanyNewsArchiveEntryResponseV1T[0],
                  SORTED_HASH,
                  0,
                  0,
                  0,
                  4));
        });

    CompanyNewsArchiveSnapshotV1 archive =
        new CompanyNewsArchiveSnapshotV1(
            Arrays.asList(
                mapped(hostSignal("company-a", 10L, 1L, 3, -97L)),
                mapped(hostLifecycle("company-a", 10L, 4)),
                mapped(hostSignal("company-b", 20L, 0L, 2, -98L)),
                mapped(hostSignal("company-a", 11L, 0L, 1, -99L))));
    List<CompanyNewsArchiveEntryV1> entries = archive.entries();

    assertEquals(4, archive.entryCount());
    assertEquals(SORTED_HASH, archive.stateHash());
    assertEquals(11L, entries.get(0).gameDay());
    assertEquals("company-a", entries.get(0).companyId());
    assertEquals(10L, entries.get(1).gameDay());
    assertEquals(CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL, entries.get(1).kind());
    assertEquals(CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT, entries.get(2).kind());
    assertEquals("company-b", entries.get(3).companyId());
    assertEquals("company-a:PUBLIC_SIGNAL:" + hash(2), entries.get(0).entryId());
  }

  @Test
  void mapsSingleEntryProjectionWithRustComputedEntryId() {
    CompanyNewsArchiveTestSupportV1.respondWith(
        request -> {
          assertEquals("PROJECT_ENTRY", request.getKind());
          assertEquals(1, request.getEntries().length);
          return CompanyNewsArchiveTestSupportV1.projected(
              result(
                  new SxbCompanyNewsArchiveEntryResponseV1T[] {
                    signalEntry("company-a", 7L, 0L, 1, -99L)
                  },
                  new SxbCompanyNewsArchiveEntryResponseV1T[0],
                  EMPTY_HASH,
                  0,
                  0,
                  0,
                  1));
        });

    CompanyNewsArchiveEntryV1 entry =
        CompanyNewsArchiveEntryV1.restore(
            "company-a",
            Optional.of("market-a"),
            7L,
            0L,
            CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL,
            "signal-1",
            hash(2),
            Optional.of(PublicMarketSignalKindV1.COMMODITY_DEFICIT),
            OptionalLong.of(-99L),
            Optional.empty());

    assertEquals("company-a:PUBLIC_SIGNAL:" + hash(2), entry.entryId());
    assertEquals(OptionalLong.of(-99L), entry.effectivePressureDeltaBps());
  }

  @Test
  void mapsEmptyArchiveHashAndClampedEmptyPageFromRust() {
    CompanyNewsArchiveTestSupportV1.respondWith(
        request -> {
          if ("PROJECT_ARCHIVE".equals(request.getKind())) {
            assertEquals(0, request.getEntries().length);
            return CompanyNewsArchiveTestSupportV1.projected(
                result(
                    new SxbCompanyNewsArchiveEntryResponseV1T[0],
                    new SxbCompanyNewsArchiveEntryResponseV1T[0],
                    EMPTY_HASH,
                    0,
                    0,
                    0,
                    0));
          }
          assertEquals("PROJECT_PAGE", request.getKind());
          assertEquals("company-a", request.getCompanyId());
          assertEquals(99, request.getRequestedPage());
          assertEquals(10, request.getPageSize());
          return CompanyNewsArchiveTestSupportV1.projected(
              result(
                  new SxbCompanyNewsArchiveEntryResponseV1T[0],
                  new SxbCompanyNewsArchiveEntryResponseV1T[0],
                  EMPTY_HASH,
                  0,
                  1,
                  0,
                  0));
        });

    CompanyNewsArchiveSnapshotV1 archive = new CompanyNewsArchiveSnapshotV1();
    assertEquals(EMPTY_HASH, archive.stateHash());
    CompanyNewsArchiveSnapshotV1.PageV1 page = archive.page("company-a", 99, 10);
    assertTrue(page.rows().isEmpty());
    assertEquals(0, page.pageIndex());
    assertEquals(1, page.pageCount());
    assertEquals(0, page.totalRows());
    assertFalse(page.hasPrevious());
    assertFalse(page.hasNext());
  }

  @Test
  void mapsRustDuplicateAndInvalidPageRejectionsClosed() {
    CompanyNewsArchiveSnapshotV1 archive =
        CompanyNewsArchiveSnapshotV1.fromHostSnapshot(
            Collections.<CompanyNewsArchiveEntryV1>emptyList(), EMPTY_HASH);
    CompanyNewsArchiveTestSupportV1.respondWith(
        request -> CompanyNewsArchiveTestSupportV1.invalid("SXB-COMPANY-NEWS-ARCHIVE-DUPLICATE"));
    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new CompanyNewsArchiveSnapshotV1(
                    Arrays.asList(
                        mapped(hostSignal("company-a", 12L, 0L, 1, -99L)),
                        mapped(hostSignal("company-a", 12L, 0L, 1, -99L)))));
    assertEquals("SXB-COMPANY-NEWS-ARCHIVE-DUPLICATE", duplicate.getMessage());

    CompanyNewsArchiveTestSupportV1.respondWith(
        request -> CompanyNewsArchiveTestSupportV1.invalid("SXB-COMPANY-NEWS-ARCHIVE-PAGE"));
    IllegalArgumentException invalidPage =
        assertThrows(IllegalArgumentException.class, () -> archive.page("company-a", 0, 0));
    assertEquals("SXB-COMPANY-NEWS-ARCHIVE-PAGE", invalidPage.getMessage());
  }

  private static SxbOp153ProjectCompanyNewsArchiveResultV1T result(
      SxbCompanyNewsArchiveEntryResponseV1T[] entries,
      SxbCompanyNewsArchiveEntryResponseV1T[] rows,
      String stateHash,
      int pageIndex,
      int pageCount,
      int totalRows,
      int entryCount) {
    SxbOp153ProjectCompanyNewsArchiveResultV1T result =
        new SxbOp153ProjectCompanyNewsArchiveResultV1T();
    result.setStateHash(stateHash);
    result.setEntryCount(entryCount);
    result.setEntries(entries);
    result.setRows(rows);
    result.setPageIndex(pageIndex);
    result.setPageCount(pageCount);
    result.setTotalRows(totalRows);
    return result;
  }

  private static SxbHostSnapshotHostCompanyNewsEntryViewV1T hostSignal(
      String companyId, long day, long tick, int index, long pressure) {
    SxbHostSnapshotHostCompanyNewsEntryViewV1T value =
        new SxbHostSnapshotHostCompanyNewsEntryViewV1T();
    value.setEntryId(companyId + ":PUBLIC_SIGNAL:" + hash(index + 1));
    value.setCompanyId(companyId);
    value.setMarketId("market-a");
    value.setGameDay(day);
    value.setTick(tick);
    value.setKind("PUBLIC_SIGNAL");
    value.setSourceId("signal-" + index);
    value.setSourceHash(hash(index + 1));
    value.setSignalKind("COMMODITY_DEFICIT");
    value.setHasEffectivePressureDeltaBps(true);
    value.setEffectivePressureDeltaBps(pressure);
    value.setLifecycleReason("");
    return value;
  }

  private static CompanyNewsArchiveEntryV1 mapped(
      SxbHostSnapshotHostCompanyNewsEntryViewV1T value) {
    return CompanyNewsArchiveEntryV1.fromHostSnapshotEntry(value);
  }

  private static SxbHostSnapshotHostCompanyNewsEntryViewV1T hostLifecycle(
      String companyId, long day, int index) {
    SxbHostSnapshotHostCompanyNewsEntryViewV1T value =
        new SxbHostSnapshotHostCompanyNewsEntryViewV1T();
    value.setEntryId(companyId + ":LIFECYCLE_EVENT:" + hash(index + 5000));
    value.setCompanyId(companyId);
    value.setMarketId("");
    value.setGameDay(day);
    value.setTick(0L);
    value.setKind("LIFECYCLE_EVENT");
    value.setSourceId("event-" + index);
    value.setSourceHash(hash(index + 5000));
    value.setSignalKind("");
    value.setHasEffectivePressureDeltaBps(false);
    value.setEffectivePressureDeltaBps(0L);
    value.setLifecycleReason(CompanyLifecycleReasonCodeV1.COMPANY_LISTED.name());
    return value;
  }

  private static SxbCompanyNewsArchiveEntryResponseV1T signalEntry(
      String companyId, long day, long tick, int index, long pressure) {
    SxbCompanyNewsArchiveEntryResponseV1T value = new SxbCompanyNewsArchiveEntryResponseV1T();
    value.setEntryId(companyId + ":PUBLIC_SIGNAL:" + hash(index + 1));
    value.setCompanyId(companyId);
    value.setMarketId("market-a");
    value.setGameDay(day);
    value.setTick(tick);
    value.setKind("PUBLIC_SIGNAL");
    value.setSourceId("signal-" + index);
    value.setSourceHash(hash(index + 1));
    value.setSignalKind(PublicMarketSignalKindV1.COMMODITY_DEFICIT.name());
    value.setHasEffectivePressureDeltaBps(true);
    value.setEffectivePressureDeltaBps(pressure);
    value.setLifecycleReason("");
    return value;
  }

  private static SxbCompanyNewsArchiveEntryResponseV1T lifecycleEntry(
      String companyId, long day, int index) {
    SxbCompanyNewsArchiveEntryResponseV1T value = new SxbCompanyNewsArchiveEntryResponseV1T();
    value.setEntryId(companyId + ":LIFECYCLE_EVENT:" + hash(index + 5000));
    value.setCompanyId(companyId);
    value.setMarketId("");
    value.setGameDay(day);
    value.setTick(0L);
    value.setKind("LIFECYCLE_EVENT");
    value.setSourceId("event-" + index);
    value.setSourceHash(hash(index + 5000));
    value.setSignalKind("");
    value.setHasEffectivePressureDeltaBps(false);
    value.setEffectivePressureDeltaBps(0L);
    value.setLifecycleReason(CompanyLifecycleReasonCodeV1.COMPANY_LISTED.name());
    return value;
  }

  private static String hash(int value) {
    return String.format(java.util.Locale.ROOT, "%064x", Integer.valueOf(value));
  }
}
