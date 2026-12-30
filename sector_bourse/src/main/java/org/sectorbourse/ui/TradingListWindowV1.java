/*
 * 职责：把固定视口高度转换为列表行容量，并对零基页码执行有界切片。
 * 边界：只处理内存中的只读列表和正有限布局参数，不读取业务状态，不修改原集合。
 * 失败语义：非法高度、行高或页码抛出参数异常；空集合始终返回空页。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 原生终端表格和行情分页共享的确定性窗口计算。 */
public final class TradingListWindowV1 {
  private TradingListWindowV1() {}

  /** 在预留标题、表头和按钮后，计算当前高度实际能容纳的行数。 */
  public static int rowCapacity(
      float viewportHeight, float fixedHeight, float rowHeight, int maximumRows) {
    if (!Float.isFinite(viewportHeight)
        || !Float.isFinite(fixedHeight)
        || !Float.isFinite(rowHeight)
        || rowHeight <= 0f
        || maximumRows <= 0) {
      throw new IllegalArgumentException("list window dimensions must be finite and positive");
    }
    int capacity =
        (int) Math.floor((Math.max(0f, viewportHeight) - Math.max(0f, fixedHeight)) / rowHeight);
    return Math.max(0, Math.min(maximumRows, capacity));
  }

  /** 返回至少一页的总页数；空列表保留一个可显示空状态页。 */
  public static int pageCount(int itemCount, int rowsPerPage) {
    if (itemCount < 0 || rowsPerPage <= 0) {
      throw new IllegalArgumentException("itemCount and rowsPerPage must describe a page");
    }
    return Math.max(1, (itemCount + rowsPerPage - 1) / rowsPerPage);
  }

  /** 返回指定零基页的只读副本；页码越界时夹到有效范围。 */
  public static <T> List<T> page(List<T> values, int zeroBasedPage, int rowsPerPage) {
    if (values == null || values.isEmpty()) {
      return Collections.emptyList();
    }
    if (zeroBasedPage < 0 || rowsPerPage <= 0) {
      throw new IllegalArgumentException("page index and size must be valid");
    }
    int pages = pageCount(values.size(), rowsPerPage);
    int page = Math.min(zeroBasedPage, pages - 1);
    int start = page * rowsPerPage;
    int end = Math.min(values.size(), start + rowsPerPage);
    return Collections.unmodifiableList(new ArrayList<T>(values.subList(start, end)));
  }

  /** 返回从指定零基首行开始的可见窗口；首行越界时夹到最后一个有效窗口。 */
  public static <T> List<T> window(List<T> values, int firstRow, int maximumRows) {
    if (values == null || values.isEmpty()) {
      return Collections.emptyList();
    }
    if (firstRow < 0 || maximumRows <= 0) {
      throw new IllegalArgumentException("window start and size must be valid");
    }
    int start = Math.min(firstRow, Math.max(0, values.size() - maximumRows));
    int end = Math.min(values.size(), start + maximumRows);
    return Collections.unmodifiableList(new ArrayList<T>(values.subList(start, end)));
  }

  /** 返回最新的有限数量元素，并反转为基础列表的最近优先顺序。 */
  public static <T> List<T> latestFirst(List<T> values, int maximumRows) {
    if (values == null || values.isEmpty() || maximumRows <= 0) {
      return Collections.emptyList();
    }
    int start = Math.max(0, values.size() - maximumRows);
    List<T> recent = new ArrayList<T>(values.subList(start, values.size()));
    Collections.reverse(recent);
    return Collections.unmodifiableList(recent);
  }
}
