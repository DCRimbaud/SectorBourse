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
    Objects.requireNonNull(context, "context");
    if (text == null || text.isEmpty() || bounds == null || !bounds.isPositive()) {
      return;
    }
    // 语言切换时整段文本和命中词都必须先取后端最终显示文本，再查找和着色。
    String source = context.displayText(text);
    String resolvedHighlight = highlightText == null ? "" : context.displayText(highlightText);
    int surface = context.theme().colors().surface();
    if (highlightText == null
        || resolvedHighlight.isEmpty()
        || (highlightColorArgb >>> 24) == 0
        || source.indexOf(resolvedHighlight) < 0) {
      context.drawText(source, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    draw(
        context,
        source,
        bounds,
        font,
        baseColorArgb,
        opacity,
        alignment,
        java.util.Collections.singletonList(
            new UiTextHighlightV1(
                resolvedHighlight,
                context.theme().colors().readableText(highlightColorArgb, surface))));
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
    String source = context.displayText(text);
    int surface = context.theme().colors().surface();
    List<UiTextHighlightV1> resolved = resolveHighlights(context, highlights);
    if (resolved.isEmpty()) {
      context.drawText(source, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    boolean hasMatch = false;
    for (UiTextHighlightV1 highlight : resolved) {
      if (highlight != null && source.indexOf(highlight.text()) >= 0) {
        hasMatch = true;
        break;
      }
    }
    if (!hasMatch) {
      context.drawText(source, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    float measured = context.textWidth(source, font);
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
    while (cursor < source.length()) {
      int matchIndex = -1;
      UiTextHighlightV1 match = null;
      for (UiTextHighlightV1 highlight : resolved) {
        if (highlight == null) {
          continue;
        }
        int index = source.indexOf(highlight.text(), cursor);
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
        drawSegment(
            context, source, cursor, source.length(), x, bounds, font, baseColorArgb, opacity);
        break;
      }
      if (matchIndex > cursor) {
        x =
            drawSegment(
                context, source, cursor, matchIndex, x, bounds, font, baseColorArgb, opacity);
      }
      int end = matchIndex + match.text().length();
      int highlightColor = context.theme().colors().readableText(match.colorArgb(), surface);
      x = drawSegment(context, source, matchIndex, end, x, bounds, font, highlightColor, opacity);
      cursor = end;
    }
  }

  private static List<UiTextHighlightV1> resolveHighlights(
      UiRenderContext context, List<UiTextHighlightV1> highlights) {
    if (highlights == null || highlights.isEmpty()) {
      return java.util.Collections.emptyList();
    }
    java.util.ArrayList<UiTextHighlightV1> resolved = null;
    for (int index = 0; index < highlights.size(); index++) {
      UiTextHighlightV1 highlight = highlights.get(index);
      if (highlight == null) {
        continue;
      }
      String translated = context.displayText(highlight.text());
      if (translated.equals(highlight.text())) {
        if (resolved != null) {
          resolved.add(highlight);
        }
        continue;
      }
      if (resolved == null) {
        resolved = new java.util.ArrayList<UiTextHighlightV1>(highlights.size());
        for (int prior = 0; prior < index; prior++) {
          resolved.add(highlights.get(prior));
        }
      }
      resolved.add(new UiTextHighlightV1(translated, highlight.colorArgb()));
    }
    return resolved == null ? highlights : resolved;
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
