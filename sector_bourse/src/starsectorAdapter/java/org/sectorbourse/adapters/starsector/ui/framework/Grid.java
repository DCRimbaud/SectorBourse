/*
 * 职责：按固定或加权行列轨道布置有容量上限的子节点。
 * 输入/输出：轨道约束、父级尺寸和 row-major 子节点输出单元格 bounds。
 * 不变量：轨道与 gap 不越父内容区；子节点超过容量时拒绝构造或追加。
 * 边界：只处理布局，不承载表格数据、业务选择或交易状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 按行优先顺序布局的约束网格。 */
public final class Grid extends UiContainer {
  private final List<GridTrack> columns;
  private final List<GridTrack> rows;
  private final int capacity;

  /** 使用等权行列创建网格。 */
  public Grid(int columnCount, int rowCount, UiNode... children) {
    this(UiStyle.of(), equalTracks(columnCount), equalTracks(rowCount), children);
  }

  /** 使用显式行列轨道创建网格；轨道为空或子节点超过容量时拒绝构造。 */
  public Grid(UiStyle style, List<GridTrack> columns, List<GridTrack> rows, UiNode... children) {
    super(style);
    this.columns = checkedTracks(columns, "columns");
    this.rows = checkedTracks(rows, "rows");
    long requestedCapacity = (long) this.columns.size() * (long) this.rows.size();
    capacity = requestedCapacity >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) requestedCapacity;
    if (Objects.requireNonNull(children, "children").length > capacity) {
      throw new IllegalArgumentException("Grid child count exceeds track capacity");
    }
    for (UiNode child : children) {
      addChild(child);
    }
  }

  /** 返回不可变列轨道。 */
  public List<GridTrack> columns() {
    return Collections.unmodifiableList(columns);
  }

  /** 返回不可变行轨道。 */
  public List<GridTrack> rows() {
    return Collections.unmodifiableList(rows);
  }

  /** 返回当前行列轨道可容纳的最大子节点数。 */
  public int capacity() {
    return capacity;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int padding = style().padding();
    int desiredWidth =
        UiBoxes.safeAdd(desiredTrackSize(columns), UiBoxes.safeAdd(padding, padding));
    int desiredHeight = UiBoxes.safeAdd(desiredTrackSize(rows), UiBoxes.safeAdd(padding, padding));
    MeasureResult resolved =
        UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
    int innerWidth = innerAxis(resolved.width(), padding);
    int innerHeight = innerAxis(resolved.height(), padding);
    List<Integer> columnSizes = resolveTracks(columns, innerWidth, style().gap()).sizes();
    List<Integer> rowSizes = resolveTracks(rows, innerHeight, style().gap()).sizes();
    List<UiNode> children = children();
    for (int index = 0; index < children.size(); index++) {
      int column = index % columns.size();
      int row = index / columns.size();
      children
          .get(index)
          .measure(
              MeasureSpec.exactly(columnSizes.get(column).intValue()),
              MeasureSpec.exactly(rowSizes.get(row).intValue()),
              context);
    }
    return resolved;
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    TrackAllocation columnAllocation = resolveTracks(columns, content.width(), style().gap());
    TrackAllocation rowAllocation = resolveTracks(rows, content.height(), style().gap());
    GridAllocation allocation =
        new GridAllocation(
            columnAllocation.sizes(),
            rowAllocation.sizes(),
            columnAllocation.gap(),
            rowAllocation.gap());
    List<UiNode> children = children();
    int y = content.y();
    for (int row = 0; row < rows.size(); row++) {
      int x = content.x();
      for (int column = 0; column < columns.size(); column++) {
        int index = row * columns.size() + column;
        if (index < children.size()) {
          UiNode child = children.get(index);
          int width = allocation.columnSizes.get(column).intValue();
          int height = allocation.rowSizes.get(row).intValue();
          child.measure(MeasureSpec.exactly(width), MeasureSpec.exactly(height), context);
          UiLayoutPass.layoutChild(child, UiRect.of(x, y, width, height), context);
        }
        x += allocation.columnSizes.get(column).intValue() + allocation.columnGap;
      }
      y += allocation.rowSizes.get(row).intValue() + allocation.rowGap;
    }
  }

  @Override
  protected void validateChildAddition(int currentSize, UiNode child) {
    Objects.requireNonNull(child, "child");
    if (currentSize >= capacity) {
      throw new IllegalStateException("Grid child count exceeds track capacity");
    }
  }

  private static TrackAllocation resolveTracks(
      List<GridTrack> tracks, int available, int requestedGap) {
    List<Integer> bases = new ArrayList<Integer>(tracks.size());
    List<Integer> minimums = new ArrayList<Integer>(tracks.size());
    List<Integer> maximums = new ArrayList<Integer>(tracks.size());
    List<Float> weights = new ArrayList<Float>(tracks.size());
    List<Boolean> shrinkable = new ArrayList<Boolean>(tracks.size());
    for (GridTrack track : tracks) {
      int minimum = track.hasFixed() ? track.fixed() : Math.max(0, track.minimum());
      bases.add(Integer.valueOf(minimum));
      minimums.add(Integer.valueOf(minimum));
      maximums.add(Integer.valueOf(track.maximum()));
      weights.add(Float.valueOf(track.weight()));
      shrinkable.add(Boolean.valueOf(!track.hasFixed()));
    }
    LayoutSizing.Allocation allocation =
        LayoutSizing.allocate(
            available, requestedGap, bases, minimums, maximums, weights, shrinkable);
    return new TrackAllocation(allocation.sizes(), allocation.gap());
  }

  private int desiredTrackSize(List<GridTrack> tracks) {
    long total = 0L;
    for (GridTrack track : tracks) {
      int size = track.hasFixed() ? track.fixed() : Math.max(0, track.minimum());
      total += size;
    }
    total += tracks.size() <= 1 ? 0L : (long) style().gap() * (tracks.size() - 1);
    return total >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
  }

  private static int innerAxis(int outer, int padding) {
    int inset = Math.min(Math.max(0, padding), Math.max(0, outer) / 2);
    return Math.max(0, outer - inset * 2);
  }

  private static List<GridTrack> equalTracks(int count) {
    if (count <= 0) {
      throw new IllegalArgumentException("track count must be positive");
    }
    List<GridTrack> result = new ArrayList<GridTrack>(count);
    for (int index = 0; index < count; index++) {
      result.add(GridTrack.weight(1f));
    }
    return result;
  }

  private static List<GridTrack> checkedTracks(List<GridTrack> tracks, String label) {
    if (tracks == null || tracks.isEmpty()) {
      throw new IllegalArgumentException("Grid requires at least one " + label + " track");
    }
    List<GridTrack> copied = new ArrayList<GridTrack>(tracks.size());
    for (GridTrack track : tracks) {
      copied.add(Objects.requireNonNull(track, label + " track"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static final class GridAllocation {
    private final List<Integer> columnSizes;
    private final List<Integer> rowSizes;
    private final int columnGap;
    private final int rowGap;

    private GridAllocation(
        List<Integer> columnSizes, List<Integer> rowSizes, int columnGap, int rowGap) {
      this.columnSizes = columnSizes;
      this.rowSizes = rowSizes;
      this.columnGap = columnGap;
      this.rowGap = rowGap;
    }
  }

  private static final class TrackAllocation {
    private final List<Integer> sizes;
    private final int gap;

    private TrackAllocation(List<Integer> sizes, int gap) {
      this.sizes = sizes;
      this.gap = gap;
    }

    private List<Integer> sizes() {
      return sizes;
    }

    private int gap() {
      return gap;
    }
  }
}
