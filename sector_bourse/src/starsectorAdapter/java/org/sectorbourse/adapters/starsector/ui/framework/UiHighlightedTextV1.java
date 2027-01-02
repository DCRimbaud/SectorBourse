/*
 * 职责：按精确子串拆分已拟合的单行文本，仅对命中片段使用独立 ARGB 颜色，并在不同色相接处保留光学间隔。
 * 输入/输出：最终显示文本、字体、基础色与高亮表输出若干连续色段；另提供换行布局所需的间距预算。
 * 不变量：所有片段按原文字符顺序首尾拼接，不增删文本；只有相邻非空白字符发生颜色切换时才占用间隔。
 * 边界：不换行、不省略、不测量业务值；调用方负责先完成拟合，并把 {@link #horizontalGapBudget} 从可用宽度中预留。
 * 失败语义：无命中、透明色或非法边界直接退回整行单色绘制，不能因装饰性间隔丢失正文。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 单行文本分段着色绘制工具。 */
final class UiHighlightedTextV1 {
  // 中文字形几乎填满字框，两个颜色段直接相邻会被实机缩放误读成笔画叠压。
  // 只在不同颜色相接且两侧都不是空白字符时插入 1 个逻辑像素，保留原文和换行语义。
  private static final float COLOR_RUN_GAP = 1f;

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
    // 单条高亮也走同一套色段拼接逻辑，避免简写入口漏掉边界间隔和对比度修正。
    drawResolved(
        context,
        source,
        bounds,
        font,
        baseColorArgb,
        opacity,
        alignment,
        Collections.singletonList(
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
    drawResolved(
        context,
        context.displayText(text),
        bounds,
        font,
        baseColorArgb,
        opacity,
        alignment,
        resolveHighlights(context, highlights));
  }

  /**
   * 计算排版时必须为色段边界预留的最大水平宽度。
   *
   * <p>绘制阶段会在非空白的换色边界插入 1px 光学间隔；若换行仍按原始字形宽度铺到满宽，末尾字符会被父级裁剪。 因而 Text
   * 在测量与布局时先从可用宽度扣除该预算，绘制时最多消耗同等宽度，保证最终右边缘仍落在安全区。
   */
  static int horizontalGapBudget(
      UiTextMeasureContext context, String text, List<UiTextHighlightV1> highlights) {
    if (context == null
        || text == null
        || text.isEmpty()
        || highlights == null
        || highlights.isEmpty()) {
      return 0;
    }
    String source = context.displayText(text);
    // 预算只关心“基础段/高亮段”的边界，不依赖实际主题色；用 0 作为不会与不透明高亮色相等的
    // 哨兵，既避免为每种主题重新扫描，也能在测色前保持同一最大间距。
    List<TextRun> runs = buildRuns(source, 0, resolveHighlights(context, highlights));
    float width = gapWidth(source, runs);
    if (!Float.isFinite(width) || width <= 0f) {
      return 0;
    }
    return Math.max(0, (int) Math.ceil(width));
  }

  private static void drawResolved(
      UiRenderContext context,
      String source,
      UiRect bounds,
      String font,
      int baseColorArgb,
      float opacity,
      UiTextAlignment alignment,
      List<UiTextHighlightV1> highlights) {
    if (source == null || source.isEmpty() || bounds == null || !bounds.isPositive()) {
      return;
    }
    List<TextRun> runs = buildRuns(source, baseColorArgb, highlights);
    if (runs.size() == 1 && !runs.get(0).highlighted) {
      context.drawText(source, bounds, font, baseColorArgb, opacity, alignment);
      return;
    }
    int surface = context.theme().colors().surface();
    float measured = context.textWidth(source, font);
    float totalWidth =
        (Float.isFinite(measured) && measured > 0f ? measured : 0f) + gapWidth(source, runs);
    float x;
    if (alignment == UiTextAlignment.RIGHT) {
      x = bounds.right() - totalWidth;
    } else if (alignment == UiTextAlignment.CENTER) {
      x = bounds.x() + (bounds.width() - totalWidth) * 0.5f;
    } else {
      x = bounds.x();
    }
    for (int index = 0; index < runs.size(); index++) {
      TextRun run = runs.get(index);
      // 间隔属于前一段右边界与后一段左边界之间，不写进原字符串，避免改变复制、查找或本地化文本。
      if (index > 0 && needsVisualGap(source, runs.get(index - 1).end, run.start)) {
        x += COLOR_RUN_GAP;
      }
      int color =
          run.highlighted
              ? context.theme().colors().readableText(run.colorArgb, surface)
              : run.colorArgb;
      x = drawSegment(context, source, run.start, run.end, x, bounds, font, color, opacity);
    }
  }

  private static List<TextRun> buildRuns(
      String source, int baseColorArgb, List<UiTextHighlightV1> highlights) {
    if (source == null || source.isEmpty()) {
      return Collections.emptyList();
    }
    ArrayList<TextRun> runs = new ArrayList<TextRun>();
    int cursor = 0;
    while (cursor < source.length()) {
      int matchIndex = -1;
      UiTextHighlightV1 match = null;
      if (highlights != null) {
        for (UiTextHighlightV1 highlight : highlights) {
          if (highlight == null || highlight.text().isEmpty()) {
            continue;
          }
          int index = source.indexOf(highlight.text(), cursor);
          if (index < 0) {
            continue;
          }
          // 与旧行为保持一致：先取最靠左的命中，同一位置优先最长子串，避免短词抢走长公司名。
          if (match == null
              || index < matchIndex
              || (index == matchIndex && highlight.text().length() > match.text().length())) {
            matchIndex = index;
            match = highlight;
          }
        }
      }
      if (match == null) {
        appendRun(runs, cursor, source.length(), baseColorArgb, false);
        break;
      }
      if (matchIndex > cursor) {
        appendRun(runs, cursor, matchIndex, baseColorArgb, false);
      }
      int end = matchIndex + match.text().length();
      appendRun(runs, matchIndex, end, match.colorArgb(), true);
      cursor = end;
    }
    return runs;
  }

  private static void appendRun(
      List<TextRun> runs, int start, int end, int colorArgb, boolean highlighted) {
    if (end <= start) {
      return;
    }
    if (!runs.isEmpty()) {
      TextRun previous = runs.get(runs.size() - 1);
      if (previous.end == start && previous.colorArgb == colorArgb) {
        // 相邻同色片段合并后不产生无意义间隔；尤其是本地化后基础色与高亮色相同时可直接整行绘制。
        runs.set(
            runs.size() - 1,
            new TextRun(previous.start, end, colorArgb, previous.highlighted && highlighted));
        return;
      }
    }
    runs.add(new TextRun(start, end, colorArgb, highlighted));
  }

  private static float gapWidth(String source, List<TextRun> runs) {
    int gaps = 0;
    for (int index = 1; index < runs.size(); index++) {
      if (needsVisualGap(source, runs.get(index - 1).end, runs.get(index).start)) {
        gaps++;
      }
    }
    return gaps * COLOR_RUN_GAP;
  }

  private static boolean needsVisualGap(String source, int previousEnd, int nextStart) {
    if (previousEnd != nextStart || nextStart <= 0 || nextStart >= source.length()) {
      return false;
    }
    int before = source.codePointBefore(nextStart);
    int after = source.codePointAt(nextStart);
    return !isVisualWhitespace(before) && !isVisualWhitespace(after);
  }

  private static boolean isVisualWhitespace(int codePoint) {
    return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
  }

  private static List<UiTextHighlightV1> resolveHighlights(
      UiTextMeasureContext context, List<UiTextHighlightV1> highlights) {
    if (highlights == null || highlights.isEmpty()) {
      return Collections.emptyList();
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

  private static final class TextRun {
    private final int start;
    private final int end;
    private final int colorArgb;
    private final boolean highlighted;

    private TextRun(int start, int end, int colorArgb, boolean highlighted) {
      this.start = start;
      this.end = end;
      this.colorArgb = colorArgb;
      this.highlighted = highlighted;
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
