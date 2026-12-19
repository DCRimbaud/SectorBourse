/*
 * 职责：保存公司页搜索框的焦点、查询文本和 48 个 Unicode code point 上限。
 * 边界：只处理输入状态，不读取游戏 API、不绘制组件，也不执行公司与市场筛选。
 * 失败语义：控制字符和非法 code point 被拒绝；达到上限时只停止追加，不破坏既有查询。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 公司搜索框与筛选页面共享的可测试输入状态。 */
public final class CompanySearchStateV1 {
  public static final int MAXIMUM_CODE_POINTS = 48;

  private String query;
  private boolean focused;

  /** 创建空闲的空查询。 */
  public CompanySearchStateV1() {
    query = "";
    focused = false;
  }

  public boolean focus() {
    if (focused) {
      return false;
    }
    focused = true;
    return true;
  }

  public boolean blur() {
    if (!focused) {
      return false;
    }
    focused = false;
    return true;
  }

  public boolean focused() {
    return focused;
  }

  public String query() {
    return query;
  }

  public boolean setQuery(String value) {
    String checked = Objects.requireNonNull(value, "value").trim();
    for (int offset = 0; offset < checked.length(); ) {
      int codePoint = checked.codePointAt(offset);
      if (codePoint < ' ' || Character.isISOControl(codePoint)) {
        throw new IllegalArgumentException("query must not contain control characters");
      }
      offset += Character.charCount(codePoint);
    }
    if (checked.codePointCount(0, checked.length()) > MAXIMUM_CODE_POINTS) {
      throw new IllegalArgumentException("query exceeds the code point limit");
    }
    if (query.equals(checked)) {
      return false;
    }
    query = checked;
    return true;
  }

  public boolean clear() {
    return setQuery("");
  }

  public boolean append(int codePoint) {
    if (!focused
        || !Character.isValidCodePoint(codePoint)
        || codePoint < ' '
        || Character.isISOControl(codePoint)
        || query.codePointCount(0, query.length()) >= MAXIMUM_CODE_POINTS) {
      return false;
    }
    query += new String(Character.toChars(codePoint));
    return true;
  }

  public boolean backspace() {
    if (!focused || query.isEmpty()) {
      return false;
    }
    int end = query.offsetByCodePoints(query.length(), -1);
    query = query.substring(0, end);
    return true;
  }
}
