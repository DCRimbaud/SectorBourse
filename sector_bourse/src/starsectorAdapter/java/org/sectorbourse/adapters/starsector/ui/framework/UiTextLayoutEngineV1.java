/*
 * 职责：按不可变文本规格、可用宽度和宿主文本宽度完成显式换行、自动换行和行数省略。
 * 输入/输出：原文与度量上下文输出同一组待绘制行；不以固定字符数猜测像素宽度。
 * 不变量：不在 UTF-16 代理对中间切断；行宽不超过可用宽度，单字符过宽时仍保留该字符。
 * 边界：只排版文本，不创建 Label/Tooltip、不读取业务状态、不执行本地化。
 * 失败语义：度量为非有限或负值时回退到 FALLBACK；空文本产生空布局。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 后端无关的 retained 文本换行器。 */
public final class UiTextLayoutEngineV1 {
  private static final String ELLIPSIS = "...";

  private UiTextLayoutEngineV1() {}

  /** 对文本执行换行和最大行数处理。 */
  public static UiTextLayoutV1 layout(
      String text, UiTextStyle style, int availableWidth, UiTextMeasureContext context) {
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(style, "style");
    UiTextMeasureContext measuredContext =
        context == null ? UiTextMeasureContext.FALLBACK : context;
    int resolvedLineHeight = lineHeight(style, measuredContext);
    String displayText = measuredContext.displayText(text);
    int widthLimit = Math.max(1, availableWidth);
    List<String> lines = new ArrayList<String>();
    boolean truncated = false;
    String[] paragraphs = displayText.split("\\n", -1);
    for (String paragraph : paragraphs) {
      if (!style.wraps()) {
        String line = paragraph;
        if (width(measuredContext, line, style.fontKey()) > widthLimit && style.ellipsizes()) {
          line = ellipsized(measuredContext, line, style.fontKey(), widthLimit);
          truncated = true;
        }
        if (!line.isEmpty() || paragraphs.length == 1) {
          lines.add(line);
        }
      } else {
        List<String> wrapped =
            wrapParagraph(measuredContext, paragraph, style.fontKey(), widthLimit);
        lines.addAll(wrapped);
      }
      if (lines.size() >= style.maxLines()) {
        break;
      }
    }
    if (lines.size() > style.maxLines()) {
      lines = new ArrayList<String>(lines.subList(0, style.maxLines()));
      truncated = true;
    }
    if (lines.isEmpty()) {
      lines.add("");
    }
    boolean overflow =
        style.wraps()
            && totalLineCount(displayText, measuredContext, style.fontKey(), widthLimit)
                > style.maxLines();
    if (overflow) {
      truncated = true;
      int last = style.maxLines() - 1;
      if (style.ellipsizes() && last >= 0) {
        lines = new ArrayList<String>(lines.subList(0, Math.min(lines.size(), style.maxLines())));
        lines.set(last, ellipsized(measuredContext, lines.get(last), style.fontKey(), widthLimit));
      }
    }
    float widest = 0f;
    for (String line : lines) {
      widest = Math.max(widest, width(measuredContext, line, style.fontKey()));
    }
    return UiTextLayoutV1.of(lines, widest, resolvedLineHeight, style.lineGapValue(), truncated);
  }

  /**
   * 解析样式与当前字体共同决定的最小安全行高。
   *
   * <p>样式行高只表达设计上的最小槽位，宿主中文字形可能更高；两者取最大值可保证测量、 裁剪和实际绘制使用同一高度。字体度量异常时仍保留样式声明值，避免坏后端把整页布局压成 0。
   */
  public static int lineHeight(UiTextStyle style, UiTextMeasureContext context) {
    UiTextStyle checkedStyle = Objects.requireNonNull(style, "style");
    UiTextMeasureContext measuredContext =
        context == null ? UiTextMeasureContext.FALLBACK : context;
    int measured = 0;
    try {
      measured = measuredContext.lineHeight(checkedStyle.fontKey());
    } catch (RuntimeException ignored) {
      measured = 0;
    }
    return Math.max(checkedStyle.lineHeight(), Math.max(0, measured));
  }

  /** 返回指定文本在宽度内是否会超过样式行数。 */
  public static boolean exceedsLineBudget(
      String text, UiTextStyle style, int availableWidth, UiTextMeasureContext context) {
    UiTextMeasureContext measuredContext =
        context == null ? UiTextMeasureContext.FALLBACK : context;
    String displayText = measuredContext.displayText(text);
    if (!style.wraps()) {
      return width(measuredContext, displayText, style.fontKey()) > Math.max(1, availableWidth);
    }
    return totalLineCount(
            displayText, measuredContext, style.fontKey(), Math.max(1, availableWidth))
        > style.maxLines();
  }

  private static int totalLineCount(
      String text, UiTextMeasureContext context, String fontKey, int availableWidth) {
    int count = 0;
    String[] paragraphs = text.split("\\n", -1);
    for (String paragraph : paragraphs) {
      count += Math.max(1, wrapParagraph(context, paragraph, fontKey, availableWidth).size());
    }
    return count;
  }

  private static List<String> wrapParagraph(
      UiTextMeasureContext context, String paragraph, String fontKey, int widthLimit) {
    List<String> result = new ArrayList<String>();
    String remaining = stripLeadingWhitespace(paragraph);
    if (remaining.isEmpty()) {
      result.add("");
      return result;
    }
    while (!remaining.isEmpty()) {
      if (width(context, remaining, fontKey) <= widthLimit) {
        result.add(stripTrailingWhitespace(remaining));
        break;
      }
      int fitting = maxFittingCodePointPrefix(context, remaining, fontKey, widthLimit);
      if (fitting <= 0) {
        fitting = codePointBoundaryAfter(remaining, 0);
      }
      int boundary = preferredBreakBoundary(remaining, fitting);
      String line = stripTrailingWhitespace(remaining.substring(0, boundary));
      if (line.isEmpty()) {
        boundary = Math.max(1, fitting);
        line = remaining.substring(0, boundary);
      }
      result.add(line);
      remaining = stripLeadingWhitespace(remaining.substring(boundary));
    }
    return result;
  }

  private static int maxFittingCodePointPrefix(
      UiTextMeasureContext context, String text, String fontKey, int widthLimit) {
    int low = 0;
    int high = text.codePointCount(0, text.length());
    while (low < high) {
      int middle = (low + high + 1) >>> 1;
      int offset = text.offsetByCodePoints(0, middle);
      if (width(context, text.substring(0, offset), fontKey) <= widthLimit) {
        low = middle;
      } else {
        high = middle - 1;
      }
    }
    return low <= 0 ? 0 : text.offsetByCodePoints(0, low);
  }

  private static int preferredBreakBoundary(String text, int fittingOffset) {
    int searched = 0;
    int cursor = fittingOffset;
    while (cursor > 0 && searched < 48) {
      int previous = text.offsetByCodePoints(cursor, -1);
      char value = text.charAt(previous);
      if (Character.isWhitespace(value) || value == '-' || value == '/' || value == ':') {
        int boundary = previous + 1;
        while (boundary < text.length() && Character.isWhitespace(text.charAt(boundary))) {
          boundary++;
        }
        return boundary;
      }
      cursor = previous;
      searched++;
    }
    return fittingOffset;
  }

  private static int codePointBoundaryAfter(String text, int codePointIndex) {
    return text.offsetByCodePoints(0, Math.min(1, text.codePointCount(0, text.length())));
  }

  private static String ellipsized(
      UiTextMeasureContext context, String text, String fontKey, int widthLimit) {
    if (width(context, ELLIPSIS, fontKey) > widthLimit) {
      return "";
    }
    int low = 0;
    int high = text.codePointCount(0, text.length());
    while (low < high) {
      int middle = (low + high + 1) >>> 1;
      int offset = text.offsetByCodePoints(0, middle);
      String candidate = stripTrailingWhitespace(text.substring(0, offset)) + ELLIPSIS;
      if (width(context, candidate, fontKey) <= widthLimit) {
        low = middle;
      } else {
        high = middle - 1;
      }
    }
    int offset = text.offsetByCodePoints(0, low);
    return stripTrailingWhitespace(text.substring(0, offset)) + ELLIPSIS;
  }

  private static float width(UiTextMeasureContext context, String text, String fontKey) {
    float measured;
    try {
      measured = context.textWidth(text, fontKey);
    } catch (RuntimeException failure) {
      measured = Float.NaN;
    }
    if (!Float.isFinite(measured) || measured < 0f) {
      return Math.max(0, text.codePointCount(0, text.length())) * 7f;
    }
    return measured;
  }

  private static String stripLeadingWhitespace(String value) {
    int index = 0;
    while (index < value.length() && Character.isWhitespace(value.charAt(index))) {
      index++;
    }
    return value.substring(index);
  }

  private static String stripTrailingWhitespace(String value) {
    int index = value.length();
    while (index > 0 && Character.isWhitespace(value.charAt(index - 1))) {
      index--;
    }
    return value.substring(0, index);
  }
}
