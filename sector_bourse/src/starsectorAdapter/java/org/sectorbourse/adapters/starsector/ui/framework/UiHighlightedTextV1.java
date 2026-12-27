/*
 * 职责：按精确子串拆分已拟合的单行文本，仅对命中片段使用独立 ARGB 颜色。
 * 边界：不换行、不省略、不测量业务值；调用方负责先完成拟合与裁剪。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.List;
import java.util.Objects;

/** 单行文本分段着色绘制工具。 */
final class UiHighlightedTextV1 {
  private UiHighlightedTextV1() {}

  static void draw(
      UiRenderContext context,
      String text,
      UiRect bounds,
      String font,
      int baseColorArgb,
      float opacity,
      UiTextAlignment alignment,
      String highlightText,
      int highlightColorArgb) {
    if (text == null || text.isEmpty() || bounds == null || !bounds.isPositive()) {
      return;
    }
    if (highlightText == null
        || highlightText.isEmpty()
        || (highlightColorArgb >>> 24) == 0
        || text.indexOf(highlightText) < 0) {
      context.drawText(text, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    draw(
        context,
        text,
        bounds,
        font,
        baseColorArgb,
        opacity,
        alignment,
        java.util.Collections.singletonList(
            new UiTextHighlightV1(highlightText, highlightColorArgb)));
  }

  static void draw(
      UiRenderContext context,
      String text,
      UiRect bounds,
      String font,
      int baseColorArgb,
      float opacity,
      UiTextAlignment alignment,
      List<UiTextHighlightV1> highlights) {
    Objects.requireNonNull(context, "context");
    if (text == null || text.isEmpty() || bounds == null || !bounds.isPositive()) {
      return;
    }
    if (highlights == null || highlights.isEmpty()) {
      context.drawText(text, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    boolean hasMatch = false;
    for (UiTextHighlightV1 highlight : highlights) {
      if (highlight != null && text.indexOf(highlight.text()) >= 0) {
        hasMatch = true;
        break;
      }
    }
    if (!hasMatch) {
      context.drawText(text, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    float measured = context.textWidth(text, font);
    float totalWidth = Float.isFinite(measured) && measured > 0f ? measured : 0f;
    float x;
    if (alignment == UiTextAlignment.RIGHT) {
      x = bounds.right() - totalWidth;
    } else if (alignment == UiTextAlignment.CENTER) {
      x = bounds.x() + (bounds.width() - totalWidth) * 0.5f;
    } else {
      x = bounds.x();
    }
    int cursor = 0;
    while (cursor < text.length()) {
      int matchIndex = -1;
      UiTextHighlightV1 match = null;
      for (UiTextHighlightV1 highlight : highlights) {
        if (highlight == null) {
          continue;
        }
        int index = text.indexOf(highlight.text(), cursor);
        if (index < 0) {
          continue;
        }
        if (match == null
            || index < matchIndex
            || (index == matchIndex && highlight.text().length() > match.text().length())) {
          matchIndex = index;
          match = highlight;
        }
      }
      if (match == null) {
        x =
            drawSegment(
                context, text, cursor, text.length(), x, bounds, font, baseColorArgb, opacity);
        break;
      }
      if (matchIndex > cursor) {
        x = drawSegment(context, text, cursor, matchIndex, x, bounds, font, baseColorArgb, opacity);
      }
      int end = matchIndex + match.text().length();
      x = drawSegment(context, text, matchIndex, end, x, bounds, font, match.colorArgb(), opacity);
      cursor = end;
    }
  }

  private static float drawSegment(
      UiRenderContext context,
      String text,
      int start,
      int end,
      float x,
      UiRect bounds,
      String font,
      int colorArgb,
      float opacity) {
    if (end <= start) {
      return x;
    }
    String segment = text.substring(start, end);
    float width = context.textWidth(segment, font);
    float safeWidth = Float.isFinite(width) && width > 0f ? width : 0f;
    if (safeWidth > 0f) {
      context.drawText(
          segment,
          UiRect.of(x, bounds.y(), Math.max(1f, safeWidth), bounds.height()),
          font,
          colorArgb,
          opacity,
          UiTextAlignment.LEFT);
    }
    return x + safeWidth;
  }
}
