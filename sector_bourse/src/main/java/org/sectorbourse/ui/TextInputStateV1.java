/*
 * 职责：保存单行文本输入、Unicode 光标、选区和可配置字符约束。
 * 输入输出：初始文本和编辑动作输入；规范化文本、光标与选中范围输出。
 * 不变量：光标和锚点始终位于 Unicode code point 边界，文本不超过固定上限。
 * 边界：不读取游戏 API、不处理输入事件，也不解释价格、数量或账户金额。
 * 失败语义：非法模式、超限初始值和负光标直接拒绝；编辑达到上限时保持已有文本。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 自绘单行输入框共用的可测试编辑状态。 */
public final class TextInputStateV1 {
  /** 输入内容允许的字符类别。 */
  public enum ModeV1 {
    /** 除控制字符外的普通单行文本。 */
    TEXT,
    /** 只允许十进制数字。 */
    POSITIVE_INTEGER,
    /** 只允许十进制数字和一个小数点。 */
    POSITIVE_DECIMAL
  }

  private final int maximumCodePoints;
  private final ModeV1 mode;
  private StringBuilder text;
  private int cursor;
  private int selectionAnchor;
  private boolean focused;

  /** 创建保持焦点的空输入状态。 */
  public TextInputStateV1(int maximumCodePoints, ModeV1 mode) {
    this("", maximumCodePoints, mode);
  }

  /** 创建工作区已经聚焦且光标位于文本末尾的输入状态。 */
  public TextInputStateV1(String initialText, int maximumCodePoints, ModeV1 mode) {
    if (maximumCodePoints <= 0) {
      throw new IllegalArgumentException("maximumCodePoints must be positive");
    }
    this.maximumCodePoints = maximumCodePoints;
    this.mode = Objects.requireNonNull(mode, "mode");
    String normalized = normalize(Objects.requireNonNull(initialText, "initialText"));
    text = new StringBuilder(normalized);
    cursor = normalized.codePointCount(0, normalized.length());
    selectionAnchor = cursor;
    focused = true;
  }

  public String text() {
    return text.toString();
  }

  public int cursorCodePointIndex() {
    return cursor;
  }

  public int codePointCount() {
    return text.codePointCount(0, text.length());
  }

  public boolean focused() {
    return focused;
  }

  public boolean focusAtEnd() {
    boolean changed = !focused || hasSelection() || cursor != codePointCount();
    focused = true;
    cursor = codePointCount();
    selectionAnchor = cursor;
    return changed;
  }

  public boolean blur() {
    if (!focused) {
      return false;
    }
    focused = false;
    return true;
  }

  public boolean hasSelection() {
    return cursor != selectionAnchor;
  }

  public int selectionStart() {
    return Math.min(cursor, selectionAnchor);
  }

  public int selectionEnd() {
    return Math.max(cursor, selectionAnchor);
  }

  public String selectedText() {
    if (!hasSelection()) {
      return "";
    }
    int start = offsetAt(selectionStart());
    int end = offsetAt(selectionEnd());
    return text.substring(start, end);
  }

  public boolean selectAll() {
    if (!focused || text.length() == 0) {
      return false;
    }
    selectionAnchor = 0;
    cursor = codePointCount();
    return true;
  }

  public boolean clearSelection() {
    if (!hasSelection()) {
      return false;
    }
    selectionAnchor = cursor;
    return true;
  }

  public boolean setCursor(int codePointIndex, boolean extendSelection) {
    if (!focused || codePointIndex < 0 || codePointIndex > codePointCount()) {
      return false;
    }
    int previousCursor = cursor;
    int previousAnchor = selectionAnchor;
    cursor = codePointIndex;
    if (!extendSelection) {
      selectionAnchor = cursor;
    }
    return cursor != previousCursor || selectionAnchor != previousAnchor;
  }

  public boolean moveCursor(int deltaCodePoints, boolean extendSelection) {
    if (!focused || deltaCodePoints == 0) {
      return false;
    }
    long next = (long) cursor + deltaCodePoints;
    int bounded = (int) Math.max(0L, Math.min(codePointCount(), next));
    return setCursor(bounded, extendSelection);
  }

  public boolean moveCursorHome(boolean extendSelection) {
    return setCursor(0, extendSelection);
  }

  public boolean moveCursorEnd(boolean extendSelection) {
    return setCursor(codePointCount(), extendSelection);
  }

  public boolean insertText(String value) {
    if (!focused || value == null || value.isEmpty()) {
      return false;
    }
    String before = text.toString();
    int previousCursor = cursor;
    int previousAnchor = selectionAnchor;
    replaceSelection(value);
    return !before.equals(text.toString())
        || cursor != previousCursor
        || selectionAnchor != previousAnchor;
  }

  public boolean replaceSelection(String value) {
    if (!focused) {
      return false;
    }
    int startOffset = offsetAt(selectionStart());
    int endOffset = offsetAt(selectionEnd());
    String prefix = text.substring(0, startOffset);
    String suffix = text.substring(endOffset);
    String inserted = normalizeInsertion(value, prefix + suffix);
    String candidate = prefix + inserted + suffix;
    int candidateCount = candidate.codePointCount(0, candidate.length());
    int boundedCount = Math.min(candidateCount, maximumCodePoints);
    if (candidateCount > maximumCodePoints) {
      int end = candidate.offsetByCodePoints(0, boundedCount);
      candidate = candidate.substring(0, end);
    }
    text = new StringBuilder(candidate);
    int prefixCount = prefix.codePointCount(0, prefix.length());
    int insertedCount = inserted.codePointCount(0, inserted.length());
    cursor = Math.min(boundedCount, prefixCount + insertedCount);
    selectionAnchor = cursor;
    return true;
  }

  public boolean backspace() {
    if (!focused) {
      return false;
    }
    if (hasSelection()) {
      return replaceSelection("");
    }
    if (cursor <= 0) {
      return false;
    }
    int start = offsetAt(cursor - 1);
    int end = offsetAt(cursor);
    text.delete(start, end);
    cursor--;
    selectionAnchor = cursor;
    return true;
  }

  public boolean delete() {
    if (!focused) {
      return false;
    }
    if (hasSelection()) {
      return replaceSelection("");
    }
    if (cursor >= codePointCount()) {
      return false;
    }
    int start = offsetAt(cursor);
    int end = offsetAt(cursor + 1);
    text.delete(start, end);
    selectionAnchor = cursor;
    return true;
  }

  /** 供 Clear 按钮清空文本并保留焦点。 */
  public boolean clear() {
    if (!focused || text.length() == 0) {
      return false;
    }
    text = new StringBuilder();
    cursor = 0;
    selectionAnchor = 0;
    return true;
  }

  /**
   * 把任意来源的文本规范化为当前模式可接受的内容。
   *
   * <p>粘贴内容中的换行、制表符、重复小数点和其他非法字符会被跳过，而不是让整次粘贴失败。
   */
  private String normalize(String raw) {
    StringBuilder result = new StringBuilder();
    boolean decimalPresent = false;
    for (int offset = 0;
        offset < raw.length() && result.codePointCount(0, result.length()) < maximumCodePoints; ) {
      int codePoint = raw.codePointAt(offset);
      offset += Character.charCount(codePoint);
      if (!allowed(codePoint)) {
        continue;
      }
      if (mode == ModeV1.POSITIVE_DECIMAL && codePoint == '.') {
        if (decimalPresent) {
          continue;
        }
        decimalPresent = true;
      }
      result.appendCodePoint(codePoint);
    }
    return result.toString();
  }

  private String normalizeInsertion(String raw, String existing) {
    String source = raw == null ? "" : raw;
    StringBuilder result = new StringBuilder();
    boolean decimalPresent = mode == ModeV1.POSITIVE_DECIMAL && existing.indexOf('.') >= 0;
    int available = Math.max(0, maximumCodePoints - existing.codePointCount(0, existing.length()));
    for (int offset = 0; offset < source.length() && result.length() < available; ) {
      int codePoint = source.codePointAt(offset);
      offset += Character.charCount(codePoint);
      if (!allowed(codePoint)) {
        continue;
      }
      if (mode == ModeV1.POSITIVE_DECIMAL && codePoint == '.') {
        if (decimalPresent) {
          continue;
        }
        decimalPresent = true;
      }
      if (result.codePointCount(0, result.length()) >= available) {
        break;
      }
      result.appendCodePoint(codePoint);
    }
    return result.toString();
  }

  private boolean allowed(int codePoint) {
    if (!Character.isValidCodePoint(codePoint)
        || codePoint < ' '
        || Character.isISOControl(codePoint)) {
      return false;
    }
    switch (mode) {
      case TEXT:
        return true;
      case POSITIVE_INTEGER:
        return codePoint >= '0' && codePoint <= '9';
      case POSITIVE_DECIMAL:
        return (codePoint >= '0' && codePoint <= '9') || codePoint == '.';
      default:
        throw new AssertionError("unreachable text input mode");
    }
  }

  private int offsetAt(int codePointIndex) {
    if (codePointIndex <= 0) {
      return 0;
    }
    if (codePointIndex >= codePointCount()) {
      return text.length();
    }
    return text.offsetByCodePoints(0, codePointIndex);
  }
}
