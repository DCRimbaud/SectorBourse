/*
 * 职责：声明单行文本中需要独立着色的精确子串及 ARGB 颜色。
 * 边界：只携带呈现数据，不解释公司、势力或业务身份。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 单行文本的精确子串高亮规格。 */
public final class UiTextHighlightV1 {
  private final String text;
  private final int colorArgb;

  /** 创建非空子串高亮；透明哨兵值由调用方避免传入。 */
  public UiTextHighlightV1(String text, int colorArgb) {
    String checked = Objects.requireNonNull(text, "text");
    if (checked.isEmpty()) {
      throw new IllegalArgumentException("highlight text must not be empty");
    }
    if ((colorArgb >>> 24) == 0) {
      throw new IllegalArgumentException("highlight color must be visible");
    }
    this.text = checked;
    this.colorArgb = colorArgb;
  }

  public String text() {
    return text;
  }

  public int colorArgb() {
    return colorArgb;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof UiTextHighlightV1)) {
      return false;
    }
    UiTextHighlightV1 checked = (UiTextHighlightV1) other;
    return colorArgb == checked.colorArgb && text.equals(checked.text);
  }

  @Override
  public int hashCode() {
    return Objects.hash(text, Integer.valueOf(colorArgb));
  }
}
