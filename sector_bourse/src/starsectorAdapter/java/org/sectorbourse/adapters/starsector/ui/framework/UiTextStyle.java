/*
 * 职责：保存 retained 文本的字体键、最小行槽高度、换行、行数上限、省略和水平对齐。
 * 边界：不保存颜色、坐标、业务内容或宿主字体对象；颜色由 Text/Button 单独持有。
 * 失败语义：空字体键、非正行高或行数、负间距立即拒绝。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 可同时供游戏 GL 后端和 Java2D 示意图后端解释的不可变文本规格。 */
public final class UiTextStyle {
  private final String fontKey;
  private final int lineHeight;
  private final UiTextAlignment alignment;
  private final boolean wrap;
  private final int maxLines;
  private final boolean ellipsize;
  private final int lineGap;

  private UiTextStyle(
      String fontKey,
      int lineHeight,
      UiTextAlignment alignment,
      boolean wrap,
      int maxLines,
      boolean ellipsize,
      int lineGap) {
    String checkedFont = Objects.requireNonNull(fontKey, "fontKey").trim();
    if (checkedFont.isEmpty()) {
      throw new IllegalArgumentException("fontKey must not be blank");
    }
    if (lineHeight <= 0 || maxLines <= 0 || lineGap < 0) {
      throw new IllegalArgumentException(
          "lineHeight/maxLines must be positive and lineGap non-negative");
    }
    this.fontKey = checkedFont;
    this.lineHeight = lineHeight;
    this.alignment = Objects.requireNonNull(alignment, "alignment");
    this.wrap = wrap;
    this.maxLines = maxLines;
    this.ellipsize = ellipsize;
    this.lineGap = lineGap;
  }

  /** 创建单行左对齐且不换行的文本样式。 */
  public static UiTextStyle singleLine(String fontKey, int lineHeight) {
    return new UiTextStyle(fontKey, lineHeight, UiTextAlignment.LEFT, false, 1, true, 0);
  }

  public UiTextStyle alignment(UiTextAlignment value) {
    return new UiTextStyle(fontKey, lineHeight, value, wrap, maxLines, ellipsize, lineGap);
  }

  public UiTextStyle wrap(boolean value, int maximumLines) {
    return new UiTextStyle(fontKey, lineHeight, alignment, value, maximumLines, ellipsize, lineGap);
  }

  public UiTextStyle ellipsize(boolean value) {
    return new UiTextStyle(fontKey, lineHeight, alignment, wrap, maxLines, value, lineGap);
  }

  public UiTextStyle lineGap(int value) {
    return new UiTextStyle(fontKey, lineHeight, alignment, wrap, maxLines, ellipsize, value);
  }

  public String fontKey() {
    return fontKey;
  }

  /**
   * 返回调用方要求的最小行槽高度。
   *
   * <p>它是最小值而非最终绘制高度：实际排版结果必须同时容纳宿主字体的视觉字形带，避免 12px 样式强行压住 18px 中文字形而削掉上下边缘。
   */
  public int lineHeight() {
    return lineHeight;
  }

  public UiTextAlignment alignment() {
    return alignment;
  }

  public boolean wraps() {
    return wrap;
  }

  public int maxLines() {
    return maxLines;
  }

  public boolean ellipsizes() {
    return ellipsize;
  }

  public int lineGapValue() {
    return lineGap;
  }
}
