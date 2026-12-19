/*
 * 测试职责：验证公司资讯流 DTO 的零/单/多行分页和越界页码夹紧。
 * 边界：直接构造只读行 DTO，不调用原生桥或生产算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompanyNewsFeedV1Test {
  @Test
  void pagesHundredsOfRowsAndClampsOutOfRangeRequests() {
    CompanyNewsFeedV1.FeedV1 feed = feed(105);

    CompanyNewsFeedV1.PageV1 first = feed.page(0, 10);
    CompanyNewsFeedV1.PageV1 last = feed.page(99, 10);

    assertEquals(105, first.totalRows());
    assertEquals(11, first.pageCount());
    assertEquals(10, first.rows().size());
    assertTrue(first.hasNext());
    assertEquals(10, last.pageIndex());
    assertEquals(5, last.rows().size());
    assertTrue(last.hasPrevious());
    assertFalse(last.hasNext());
  }

  @Test
  void pagesZeroOneFiveAndHundredRows() {
    for (int totalRows : Arrays.asList(0, 1, 5, 100)) {
      CompanyNewsFeedV1.FeedV1 feed = feed(totalRows);
      CompanyNewsFeedV1.PageV1 first = feed.page(0, 10);
      int expectedPages = Math.max(1, (totalRows + 9) / 10);

      assertEquals(totalRows, first.totalRows());
      assertEquals(expectedPages, first.pageCount());
      assertEquals(Math.min(totalRows, 10), first.rows().size());
      CompanyNewsFeedV1.PageV1 last = feed.page(Integer.MAX_VALUE, 10);
      assertEquals(expectedPages - 1, last.pageIndex());
      assertEquals(totalRows == 0 ? 0 : (totalRows - 1) % 10 + 1, last.rows().size());
      assertFalse(last.hasNext());
    }
  }

  private static CompanyNewsFeedV1.FeedV1 feed(int totalRows) {
    List<CompanyNewsFeedV1.RowV1> rows = new ArrayList<CompanyNewsFeedV1.RowV1>(totalRows);
    for (int index = 0; index < totalRows; index++) {
      rows.add(
          new CompanyNewsFeedV1.RowV1(
              CompanyNewsFeedV1.RowV1.KindV1.CURRENT_CONDITION,
              40L,
              "event-" + index,
              "Market A",
              Optional.empty(),
              Optional.empty()));
    }
    return new CompanyNewsFeedV1.FeedV1(rows, 40L);
  }
}
