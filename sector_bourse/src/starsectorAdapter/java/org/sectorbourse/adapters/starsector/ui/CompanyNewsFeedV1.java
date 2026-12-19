/*
 * 职责：承载 Rust ABI79 已筛选、去重、排序和合并历史的公司资讯流及只读分页 DTO。
 * 边界：投影入口只委托 Rust，Java 仅保留视口分页索引和行对象容器。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 公司页真实公开资讯的只读流与分页 DTO。 */
public final class CompanyNewsFeedV1 {
  private CompanyNewsFeedV1() {}

  /** 合并当前条件与活跃公开信号。 */
  public static FeedV1 project(
      List<GameMarketObservation> markets, List<PublicMarketSignalV1> signals, long gameDay) {
    return StarsectorCompanyNewsProjectionV1.INSTANCE.project(
        Objects.requireNonNull(markets, "markets"),
        Objects.requireNonNull(signals, "signals"),
        gameDay);
  }

  /** 合并实时条件/活跃信号与已持久化完整历史档案。 */
  public static FeedV1 projectWithHistory(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      CompanyNewsArchiveSnapshotV1 archive,
      String companyId) {
    return StarsectorCompanyNewsProjectionV1.INSTANCE.projectWithHistory(
        Objects.requireNonNull(markets, "markets"),
        Objects.requireNonNull(signals, "signals"),
        gameDay,
        Objects.requireNonNull(archive, "archive"),
        Objects.requireNonNull(companyId, "companyId"));
  }

  /** 一页真实资讯及导航状态。 */
  public static final class PageV1 {
    private final List<RowV1> rows;
    private final int pageIndex;
    private final int pageCount;
    private final int totalRows;

    private PageV1(List<RowV1> rows, int pageIndex, int pageCount, int totalRows) {
      this.rows = Collections.unmodifiableList(new ArrayList<RowV1>(rows));
      this.pageIndex = pageIndex;
      this.pageCount = pageCount;
      this.totalRows = totalRows;
    }

    public List<RowV1> rows() {
      return rows;
    }

    public int pageIndex() {
      return pageIndex;
    }

    public int pageCount() {
      return pageCount;
    }

    public int totalRows() {
      return totalRows;
    }

    public boolean hasPrevious() {
      return pageIndex > 0;
    }

    public boolean hasNext() {
      return pageIndex + 1 < pageCount;
    }
  }

  /** 不可变资讯流。 */
  public static final class FeedV1 {
    private final List<RowV1> rows;
    private final long gameDay;

    FeedV1(List<RowV1> rows, long gameDay) {
      this.rows = Collections.unmodifiableList(new ArrayList<RowV1>(rows));
      this.gameDay = gameDay;
    }

    public List<RowV1> rows() {
      return rows;
    }

    public long gameDay() {
      return gameDay;
    }

    /** 返回夹紧到有效范围的只读页面。 */
    public PageV1 page(int requestedPage, int pageSize) {
      if (pageSize <= 0) {
        throw new IllegalArgumentException("pageSize must be positive");
      }
      long pageCountLong =
          rows.isEmpty() ? 1L : ((long) rows.size() + (long) pageSize - 1L) / (long) pageSize;
      int pageCount = pageCountLong >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) pageCountLong;
      int pageIndex = Math.max(0, Math.min(requestedPage, pageCount - 1));
      int start = pageIndex * pageSize;
      int end = Math.min(rows.size(), start + pageSize);
      List<RowV1> pageRows =
          start >= rows.size()
              ? Collections.<RowV1>emptyList()
              : new ArrayList<RowV1>(rows.subList(start, end));
      return new PageV1(pageRows, pageIndex, pageCount, rows.size());
    }
  }

  /** 一条当前条件或公开信号资讯。 */
  public static final class RowV1 {
    /** 行来源类型，决定压力列语言。 */
    public enum KindV1 {
      CURRENT_CONDITION,
      PUBLIC_SIGNAL,
      ARCHIVED_SIGNAL,
      LIFECYCLE_EVENT
    }

    private final KindV1 kind;
    private final long day;
    private final String eventText;
    private final String marketName;
    private final Optional<PublicMarketSignalV1> signal;
    private final Optional<CompanyNewsArchiveEntryV1> archiveEntry;

    RowV1(
        KindV1 kind,
        long day,
        String eventText,
        String marketName,
        Optional<PublicMarketSignalV1> signal,
        Optional<CompanyNewsArchiveEntryV1> archiveEntry) {
      this.kind = Objects.requireNonNull(kind, "kind");
      this.day = day;
      this.eventText = Objects.requireNonNull(eventText, "eventText");
      this.marketName = Objects.requireNonNull(marketName, "marketName");
      this.signal = Objects.requireNonNull(signal, "signal");
      this.archiveEntry = Objects.requireNonNull(archiveEntry, "archiveEntry");
    }

    public KindV1 kind() {
      return kind;
    }

    public long day() {
      return day;
    }

    public String eventText() {
      return eventText;
    }

    public String marketName() {
      return marketName;
    }

    public Optional<PublicMarketSignalV1> signal() {
      return signal;
    }

    public Optional<CompanyNewsArchiveEntryV1> archiveEntry() {
      return archiveEntry;
    }
  }
}
