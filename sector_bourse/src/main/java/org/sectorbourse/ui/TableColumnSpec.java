/*
 * 职责：固定表格列的宽度范围、对齐、文本预算和溢出策略。
 * 边界：列规格不含行数据、排序结果或渲染坐标；Presenter 负责实际文本格式化。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.regex.Pattern;

/** 单个表格列的稳定宽度、对齐、文本预算和溢出契约。 */
public final class TableColumnSpec {
  private static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9_]+$");

  /** 用于强制易扫描对齐方式的语义值类型。 */
  public enum ValueType {
    /** 稳定资产或订单代码。 */
    CODE,
    /** 自由文本。 */
    TEXT,
    /** 已格式化价格。 */
    PRICE,
    /** 已格式化数量。 */
    QUANTITY,
    /** 已格式化现金金额。 */
    MONEY,
    /** 已格式化百分比。 */
    PERCENT,
    /** 游戏日值。 */
    GAME_DAY,
    /** 本地化状态标签。 */
    STATUS,
    /** 本地化动作标签。 */
    ACTION
  }

  /** 水平单元格对齐。 */
  public enum Alignment {
    /** 左对齐。 */
    LEFT,
    /** 右对齐。 */
    RIGHT,
    /** 居中对齐。 */
    CENTER
  }

  /** 文本超过列预算时的显式行为。 */
  public enum OverflowPolicy {
    /** 在行内换行。 */
    WRAP,
    /** 视觉截断，并通过 tooltip 展示完整值。 */
    ELLIPSIS_WITH_TOOLTIP,
    /** 保留完整值并允许横向滚动。 */
    HORIZONTAL_SCROLL
  }

  private final String tableId;
  private final String columnId;
  private final String headerKey;
  private final ValueType valueType;
  private final Alignment alignment;
  private final OverflowPolicy overflowPolicy;
  private final int minWidth;
  private final int preferredWidth;
  private final int maxWidth;
  private final int maxTextLength;

  /** 创建列规格；宽度顺序、对齐规则和文本预算必须一致。 */
  public TableColumnSpec(
      String tableId,
      String columnId,
      String headerKey,
      ValueType valueType,
      Alignment alignment,
      OverflowPolicy overflowPolicy,
      int minWidth,
      int preferredWidth,
      int maxWidth,
      int maxTextLength) {
    requireId(tableId, "tableId");
    requireId(columnId, "columnId");
    this.tableId = tableId;
    this.columnId = columnId;
    this.headerKey = UiResourceKey.require(headerKey);
    this.valueType = Objects.requireNonNull(valueType, "valueType");
    this.alignment = Objects.requireNonNull(alignment, "alignment");
    this.overflowPolicy = Objects.requireNonNull(overflowPolicy, "overflowPolicy");
    if (minWidth < UiLayoutSpec.MIN_COLUMN_WIDTH
        || maxWidth > UiLayoutSpec.MAX_COLUMN_WIDTH
        || preferredWidth < minWidth
        || preferredWidth > maxWidth) {
      throw new IllegalArgumentException("column widths must be ordered and bounded");
    }
    if (maxTextLength <= 0) {
      throw new IllegalArgumentException("maxTextLength must be positive");
    }
    if (isNumeric(valueType) && alignment != Alignment.RIGHT) {
      throw new IllegalArgumentException("numeric columns must be right aligned");
    }
    if ((valueType == ValueType.CODE || valueType == ValueType.TEXT)
        && alignment != Alignment.LEFT) {
      throw new IllegalArgumentException("code and text columns must be left aligned");
    }
    if ((valueType == ValueType.STATUS || valueType == ValueType.ACTION)
        && alignment != Alignment.CENTER) {
      throw new IllegalArgumentException("status and action columns must be centered");
    }
    this.minWidth = minWidth;
    this.preferredWidth = preferredWidth;
    this.maxWidth = maxWidth;
    this.maxTextLength = maxTextLength;
  }

  private static void requireId(String id, String name) {
    Objects.requireNonNull(id, name);
    if (!ID_PATTERN.matcher(id).matches()) {
      throw new IllegalArgumentException("invalid " + name + ": " + id);
    }
  }

  private static boolean isNumeric(ValueType type) {
    return type == ValueType.PRICE
        || type == ValueType.QUANTITY
        || type == ValueType.MONEY
        || type == ValueType.PERCENT
        || type == ValueType.GAME_DAY;
  }

  /** 判断候选文本是否落在 Unicode code point 预算内。 */
  public boolean fitsText(String text) {
    Objects.requireNonNull(text, "text");
    return text.codePointCount(0, text.length()) <= maxTextLength;
  }

  public String tableId() {
    return tableId;
  }

  public String columnId() {
    return columnId;
  }

  public String headerKey() {
    return headerKey;
  }

  public ValueType valueType() {
    return valueType;
  }

  public Alignment alignment() {
    return alignment;
  }

  public OverflowPolicy overflowPolicy() {
    return overflowPolicy;
  }

  public int minWidth() {
    return minWidth;
  }

  public int preferredWidth() {
    return preferredWidth;
  }

  public int maxWidth() {
    return maxWidth;
  }

  public int maxTextLength() {
    return maxTextLength;
  }
}
