/*
 * 职责：保存一次文本测量产生的不可变行、宽度、高度和截断状态。
 * 边界：不持有文本度量上下文、UI 节点或业务值；调用方可直接绘制同一行列表。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** retained 文本的不可变排版结果。 */
public final class UiTextLayoutV1 {
  private static final UiTextLayoutV1 EMPTY =
      new UiTextLayoutV1(Collections.<String>emptyList(), 0f, 0, false);

  private final List<String> lines;
  private final float width;
  private final int height;
  private final boolean truncated;

  private UiTextLayoutV1(List<String> lines, float width, int height, boolean truncated) {
    this.lines = Collections.unmodifiableList(new ArrayList<String>(lines));
    this.width = Math.max(0f, width);
    this.height = Math.max(0, height);
    this.truncated = truncated;
  }

  public static UiTextLayoutV1 empty() {
    return EMPTY;
  }

  /** 创建一次测量结果；仅供同一包内排版器调用。 */
  static UiTextLayoutV1 of(List<String> lines, float width, int height, boolean truncated) {
    return new UiTextLayoutV1(lines, width, height, truncated);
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

  public boolean truncated() {
    return truncated;
  }
}
