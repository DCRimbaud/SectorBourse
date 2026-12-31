/*
 * 职责：保存一次文本测量产生的不可变行、实际行高、行距、总高度和截断状态。
 * 边界：不持有文本度量上下文、UI 节点或业务值；绘制端必须消费本对象给出的行高与步进，禁止重新读取样式名义行高。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** retained 文本的不可变排版结果。 */
public final class UiTextLayoutV1 {
  private static final UiTextLayoutV1 EMPTY =
      new UiTextLayoutV1(Collections.<String>emptyList(), 0f, 0, 0, 0, false);

  private final List<String> lines;
  private final float width;
  private final int height;
  private final int lineHeight;
  private final int lineGap;
  private final boolean truncated;

  private UiTextLayoutV1(
      List<String> lines, float width, int height, int lineHeight, int lineGap, boolean truncated) {
    this.lines = Collections.unmodifiableList(new ArrayList<String>(lines));
    this.width = Math.max(0f, width);
    this.height = Math.max(0, height);
    this.lineHeight = Math.max(0, lineHeight);
    this.lineGap = Math.max(0, lineGap);
    this.truncated = truncated;
  }

  public static UiTextLayoutV1 empty() {
    return EMPTY;
  }

  /**
   * 创建一次测量结果；仅供同一包内排版器调用。
   *
   * <p>总高度在这里根据已解析的实际行高统一计算，避免各组件各自用名义行高重复推导后出现 单行裁切和多行重叠。
   */
  static UiTextLayoutV1 of(
      List<String> lines, float width, int lineHeight, int lineGap, boolean truncated) {
    int checkedLineHeight = Math.max(0, lineHeight);
    int checkedLineGap = Math.max(0, lineGap);
    int lineCount = lines == null ? 0 : lines.size();
    long computedHeight =
        (long) lineCount * checkedLineHeight + (long) Math.max(0, lineCount - 1) * checkedLineGap;
    int height = computedHeight >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) computedHeight;
    return new UiTextLayoutV1(
        lines == null ? Collections.<String>emptyList() : lines,
        width,
        height,
        checkedLineHeight,
        checkedLineGap,
        truncated);
  }

  public List<String> lines() {
    return lines;
  }

  public float width() {
    return width;
  }

  public int height() {
    return height;
  }

  /** 返回已经包含宿主真实字形带在内的单行绘制高度。 */
  public int lineHeight() {
    return lineHeight;
  }

  /** 返回相邻文本行起点之间的步进；空布局为 0。 */
  public int lineStep() {
    return lineHeight <= 0 ? 0 : lineHeight + lineGap;
  }

  public boolean truncated() {
    return truncated;
  }
}
