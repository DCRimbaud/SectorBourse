/*
 * 职责：承载 Rust ABI122/153 已排序、去重、分页并计算 stateHash 的公司历史新闻档案 DTO。
 * 边界：Java 只保存不可变映射结果与转交协议请求，不排序、不分组、不夹紧页码、不计算哈希。
 */
package org.sectorbourse.contracts.journal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbCompanyNewsArchiveEntryResponseV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveRequestV1T;
import sxb.protocol.SxbOp153ProjectCompanyNewsArchiveResultV1T;

/** 随保存代际持久化或由 Rust committed 视图派生的完整公司历史新闻档案。 */
public final class CompanyNewsArchiveSnapshotV1 {
  private final List<CompanyNewsArchiveEntryV1> entries;
  private final String stateHash;

  /** 创建 UI 失败回退使用的空 DTO；规范空哈希仍按需由 Rust 返回。 */
  public CompanyNewsArchiveSnapshotV1() {
    this.entries = Collections.emptyList();
    this.stateHash = null;
  }

  /** 交给 ABI153 校验、排序、去重并计算规范 `stateHash` 后映射不可变 DTO。 */
  public CompanyNewsArchiveSnapshotV1(List<CompanyNewsArchiveEntryV1> entries) {
    this(
        project(
            CompanyNewsArchiveProtocolV1.archiveRequest(
                CompanyNewsArchiveProtocolV1.PROJECT_ARCHIVE, entries)));
  }

  private static SxbOp153ProjectCompanyNewsArchiveResultV1T project(
      SxbOp153ProjectCompanyNewsArchiveRequestV1T request) {
    return CompanyNewsArchiveProtocolV1.invoke(request);
  }

  private CompanyNewsArchiveSnapshotV1(SxbOp153ProjectCompanyNewsArchiveResultV1T result) {
    this(mappedEntries(result.getEntries()), result.getStateHash());
  }

  private CompanyNewsArchiveSnapshotV1(List<CompanyNewsArchiveEntryV1> entries, String stateHash) {
    this.entries =
        Collections.unmodifiableList(
            new ArrayList<CompanyNewsArchiveEntryV1>(Objects.requireNonNull(entries, "entries")));
    this.stateHash = Objects.requireNonNull(stateHash, "stateHash");
  }

  /** 映射 ABI122 host snapshot 已规范化的条目和状态哈希。 */
  public static CompanyNewsArchiveSnapshotV1 fromHostSnapshot(
      List<CompanyNewsArchiveEntryV1> entries, String stateHash) {
    return new CompanyNewsArchiveSnapshotV1(entries, stateHash);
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

  /** 通过 ABI153 按公司筛选 Rust 已规范化条目。 */
  public List<CompanyNewsArchiveEntryV1> entriesForCompany(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    SxbOp153ProjectCompanyNewsArchiveRequestV1T request =
        CompanyNewsArchiveProtocolV1.archiveRequest(
            CompanyNewsArchiveProtocolV1.PROJECT_COMPANY_ENTRIES, entries);
    request.setCompanyId(companyId);
    SxbOp153ProjectCompanyNewsArchiveResultV1T result =
        CompanyNewsArchiveProtocolV1.invoke(request);
    return Collections.unmodifiableList(mappedEntries(result.getRows()));
  }

  /** 返回 Rust 按公司新到旧计算并夹紧后的只读分页。 */
  public PageV1 page(String companyId, int requestedPage, int pageSize) {
    Objects.requireNonNull(companyId, "companyId");
    SxbOp153ProjectCompanyNewsArchiveRequestV1T request =
        CompanyNewsArchiveProtocolV1.archiveRequest(
            CompanyNewsArchiveProtocolV1.PROJECT_PAGE, entries);
    request.setCompanyId(companyId);
    request.setRequestedPage(requestedPage);
    request.setPageSize(pageSize);
    SxbOp153ProjectCompanyNewsArchiveResultV1T result =
        CompanyNewsArchiveProtocolV1.invoke(request);
    return PageV1.fromProjected(result);
  }

  public String stateHash() {
    if (stateHash != null) {
      return stateHash;
    }
    SxbOp153ProjectCompanyNewsArchiveRequestV1T request =
        CompanyNewsArchiveProtocolV1.archiveRequest(
            CompanyNewsArchiveProtocolV1.PROJECT_ARCHIVE, entries);
    String projected = CompanyNewsArchiveProtocolV1.invoke(request).getStateHash();
    return Objects.requireNonNull(projected, "stateHash");
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof CompanyNewsArchiveSnapshotV1
            && stateHash().equals(((CompanyNewsArchiveSnapshotV1) other).stateHash());
  }

  @Override
  public int hashCode() {
    return stateHash().hashCode();
  }

  private static List<CompanyNewsArchiveEntryV1> mappedEntries(
      SxbCompanyNewsArchiveEntryResponseV1T[] source) {
    if (source == null) {
      throw new IllegalStateException("company news archive entries are missing");
    }
    List<CompanyNewsArchiveEntryV1> output =
        new ArrayList<CompanyNewsArchiveEntryV1>(source.length);
    for (SxbCompanyNewsArchiveEntryResponseV1T value : source) {
      if (value == null) {
        throw new IllegalStateException("company news archive entry is missing");
      }
      output.add(CompanyNewsArchiveEntryV1.fromWire(value));
    }
    return output;
  }

  /** 单个公司的一页历史新闻。 */
  public static final class PageV1 {
    private final List<CompanyNewsArchiveEntryV1> rows;
    private final int pageIndex;
    private final int pageCount;
    private final int totalRows;

    private PageV1(
        List<CompanyNewsArchiveEntryV1> rows, int pageIndex, int pageCount, int totalRows) {
      this.rows =
          Collections.unmodifiableList(
              new ArrayList<CompanyNewsArchiveEntryV1>(Objects.requireNonNull(rows, "rows")));
      this.pageIndex = pageIndex;
      this.pageCount = pageCount;
      this.totalRows = totalRows;
    }

    private static PageV1 fromProjected(SxbOp153ProjectCompanyNewsArchiveResultV1T result) {
      Objects.requireNonNull(result, "result");
      return new PageV1(
          mappedEntries(result.getRows()),
          result.getPageIndex(),
          result.getPageCount(),
          result.getTotalRows());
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
