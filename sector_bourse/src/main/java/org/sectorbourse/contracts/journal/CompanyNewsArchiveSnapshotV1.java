/*
 * 职责：保存按公司、日期和来源哈希稳定排序的完整历史新闻档案，并提供显式分页。
 * 边界：只持有不可变结构化事实，不读 UI/本地化/游戏 API；不把分页索引写成业务身份。
 * 失败语义：重复 entryId、非法页大小拒绝；越界页码夹紧到有效范围而不溢出。
 */
package org.sectorbourse.contracts.journal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 随保存代际持久化的完整公司历史新闻档案。 */
public final class CompanyNewsArchiveSnapshotV1 {
  private static final Comparator<CompanyNewsArchiveEntryV1> ORDER =
      new Comparator<CompanyNewsArchiveEntryV1>() {
        @Override
        public int compare(CompanyNewsArchiveEntryV1 left, CompanyNewsArchiveEntryV1 right) {
          int byCompany = left.companyId().compareTo(right.companyId());
          if (byCompany != 0) {
            return byCompany;
          }
          int byDay = Long.compare(right.gameDay(), left.gameDay());
          if (byDay != 0) {
            return byDay;
          }
          int byTick = Long.compare(right.tick(), left.tick());
          if (byTick != 0) {
            return byTick;
          }
          int byKind = Integer.compare(left.kind().ordinal(), right.kind().ordinal());
          if (byKind != 0) {
            return byKind;
          }
          int byHash = left.sourceHash().compareTo(right.sourceHash());
          return byHash != 0 ? byHash : left.sourceId().compareTo(right.sourceId());
        }
      };

  private final List<CompanyNewsArchiveEntryV1> entries;
  private final Map<String, List<CompanyNewsArchiveEntryV1>> entriesByCompany;
  private final String stateHash;

  /** 创建空档案。 */
  public CompanyNewsArchiveSnapshotV1() {
    this(Collections.<CompanyNewsArchiveEntryV1>emptyList());
  }

  /** 创建经过排序、去重与哈希闭合校验的档案。 */
  public CompanyNewsArchiveSnapshotV1(List<CompanyNewsArchiveEntryV1> entries) {
    Objects.requireNonNull(entries, "entries");
    List<CompanyNewsArchiveEntryV1> copied =
        new ArrayList<CompanyNewsArchiveEntryV1>(entries.size());
    for (CompanyNewsArchiveEntryV1 entry : entries) {
      copied.add(Objects.requireNonNull(entry, "entry"));
    }
    Collections.sort(copied, ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).entryId().equals(copied.get(index).entryId())) {
        throw new IllegalArgumentException("archive contains duplicate entry identity");
      }
    }
    this.entries = Collections.unmodifiableList(copied);
    TreeMap<String, List<CompanyNewsArchiveEntryV1>> byCompany =
        new TreeMap<String, List<CompanyNewsArchiveEntryV1>>();
    for (CompanyNewsArchiveEntryV1 entry : copied) {
      List<CompanyNewsArchiveEntryV1> companyEntries = byCompany.get(entry.companyId());
      if (companyEntries == null) {
        companyEntries = new ArrayList<CompanyNewsArchiveEntryV1>();
        byCompany.put(entry.companyId(), companyEntries);
      }
      companyEntries.add(entry);
    }
    TreeMap<String, List<CompanyNewsArchiveEntryV1>> immutable =
        new TreeMap<String, List<CompanyNewsArchiveEntryV1>>();
    for (Map.Entry<String, List<CompanyNewsArchiveEntryV1>> item : byCompany.entrySet()) {
      immutable.put(item.getKey(), Collections.unmodifiableList(new ArrayList<>(item.getValue())));
    }
    this.entriesByCompany = Collections.unmodifiableMap(immutable);
    this.stateHash = CompanyNewsArchiveCanonicalHash.snapshot(this);
  }

  public boolean isEmpty() {
    return entries.isEmpty();
  }

  public int entryCount() {
    return entries.size();
  }

  public List<CompanyNewsArchiveEntryV1> entries() {
    return Collections.unmodifiableList(new ArrayList<CompanyNewsArchiveEntryV1>(entries));
  }

  public List<CompanyNewsArchiveEntryV1> entriesForCompany(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    List<CompanyNewsArchiveEntryV1> values = entriesByCompany.get(companyId);
    return values == null
        ? Collections.<CompanyNewsArchiveEntryV1>emptyList()
        : Collections.unmodifiableList(new ArrayList<CompanyNewsArchiveEntryV1>(values));
  }

  /** 返回指定公司的新到旧分页；页码越界时夹紧。 */
  public PageV1 page(String companyId, int requestedPage, int pageSize) {
    Objects.requireNonNull(companyId, "companyId");
    if (pageSize <= 0) {
      throw new IllegalArgumentException("pageSize must be positive");
    }
    List<CompanyNewsArchiveEntryV1> companyEntries = entriesForCompany(companyId);
    long pageCountLong =
        companyEntries.isEmpty()
            ? 1L
            : ((long) companyEntries.size() + (long) pageSize - 1L) / (long) pageSize;
    int pageCount = pageCountLong >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) pageCountLong;
    int pageIndex = Math.max(0, Math.min(requestedPage, pageCount - 1));
    int start = pageIndex * pageSize;
    int end = Math.min(companyEntries.size(), start + pageSize);
    List<CompanyNewsArchiveEntryV1> rows =
        start >= companyEntries.size()
            ? Collections.<CompanyNewsArchiveEntryV1>emptyList()
            : new ArrayList<CompanyNewsArchiveEntryV1>(companyEntries.subList(start, end));
    return new PageV1(rows, pageIndex, pageCount, companyEntries.size());
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof CompanyNewsArchiveSnapshotV1
            && stateHash.equals(((CompanyNewsArchiveSnapshotV1) other).stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }

  /** 单个公司的一页历史新闻。 */
  public static final class PageV1 {
    private final List<CompanyNewsArchiveEntryV1> rows;
    private final int pageIndex;
    private final int pageCount;
    private final int totalRows;

    private PageV1(
        List<CompanyNewsArchiveEntryV1> rows, int pageIndex, int pageCount, int totalRows) {
      this.rows = Collections.unmodifiableList(new ArrayList<CompanyNewsArchiveEntryV1>(rows));
      this.pageIndex = pageIndex;
      this.pageCount = pageCount;
      this.totalRows = totalRows;
    }

    public List<CompanyNewsArchiveEntryV1> rows() {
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
}
