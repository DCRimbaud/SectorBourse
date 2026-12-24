/*
 * 职责：收集 PAINT/MEASURE/LAYOUT/TREE 失效，并在帧边界裁剪、合并和排空脏区。
 * 输入/输出：节点局部矩形和根视口输出不可变 Frame 与合并后的脏区列表。
 * 不变量：更强失效类别向较弱类别传播；TREE 抑制局部脏区；无重叠正面积区域才保留。
 * 线程/生命周期：队列由根节点持有，方法同步；渲染宿主负责按帧调用 flush。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 单棵 retained UI 树共享的帧边界失效队列。 */
public final class UiInvalidation {
  /** 从局部重绘到整树重建的失效级别。 */
  public enum Kind {
    /** 只重绘脏区。 */
    PAINT,
    /** 重新测量受影响区域。 */
    MEASURE,
    /** 在测量后重新布局。 */
    LAYOUT,
    /** 重建 retained tree 结构。 */
    TREE
  }

  private final List<UiRect> dirtyRegions = new ArrayList<UiRect>();
  private boolean paintDirty;
  private boolean measureDirty;
  private boolean layoutDirty;
  private boolean treeDirty;
  private long sequence;

  /** 添加脏区，并把重复工作合并到更强一级的失效类别。 */
  public synchronized void invalidate(Kind kind, UiRect region) {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(region, "region");
    sequence++;
    if (treeDirty) {
      return;
    }
    switch (kind) {
      case TREE:
        treeDirty = true;
        layoutDirty = true;
        measureDirty = true;
        paintDirty = true;
        dirtyRegions.clear();
        return;
      case LAYOUT:
        layoutDirty = true;
        measureDirty = true;
        paintDirty = true;
        break;
      case MEASURE:
        measureDirty = true;
        paintDirty = true;
        break;
      case PAINT:
        paintDirty = true;
        break;
      default:
        throw new AssertionError("unsupported invalidation kind: " + kind);
    }
    dirtyRegions.add(region);
  }

  /** 判断当前是否还有待处理失效。 */
  public synchronized boolean isEmpty() {
    return !paintDirty && !measureDirty && !layoutDirty && !treeDirty;
  }

  /** 单调递增的失效序号，用于区分真实 ViewModel 内容刷新与仅重绘同一旧帧。 */
  public synchronized long sequence() {
    return sequence;
  }

  /** 原子排空一帧失效，裁剪并合并重叠脏区。 */
  public synchronized Frame flush(UiRect clip) {
    List<UiRect> merged = mergeAndClip(dirtyRegions, clip);
    Frame frame = new Frame(treeDirty, layoutDirty, measureDirty, paintDirty, merged);
    dirtyRegions.clear();
    paintDirty = false;
    measureDirty = false;
    layoutDirty = false;
    treeDirty = false;
    return frame;
  }

  private static List<UiRect> mergeAndClip(List<UiRect> regions, UiRect clip) {
    List<UiRect> merged = new ArrayList<UiRect>();
    for (UiRect region : regions) {
      UiRect clipped = region.intersection(clip);
      if (!clipped.isPositive()) {
        continue;
      }
      mergeInto(merged, clipped);
    }
    return Collections.unmodifiableList(merged);
  }

  private static void mergeInto(List<UiRect> merged, UiRect candidate) {
    UiRect current = candidate;
    boolean changed;
    do {
      changed = false;
      for (int index = merged.size() - 1; index >= 0; index--) {
        UiRect existing = merged.get(index);
        if (current.touchesOrIntersects(existing)) {
          current = current.union(existing);
          merged.remove(index);
          changed = true;
        }
      }
    } while (changed);
    merged.add(current);
  }

  /** 导出给渲染宿主的不可变帧工作集。 */
  public static final class Frame {
    private final boolean tree;
    private final boolean layout;
    private final boolean measure;
    private final boolean paint;
    private final List<UiRect> dirtyRegions;

    private Frame(
        boolean tree, boolean layout, boolean measure, boolean paint, List<UiRect> dirtyRegions) {
      this.tree = tree;
      this.layout = layout;
      this.measure = measure;
      this.paint = paint;
      this.dirtyRegions = dirtyRegions;
    }

    public boolean tree() {
      return tree;
    }

    public boolean layout() {
      return layout;
    }

    public boolean measure() {
      return measure;
    }

    public boolean paint() {
      return paint;
    }

    public List<UiRect> dirtyRegions() {
      return Collections.unmodifiableList(dirtyRegions);
    }
  }
}
