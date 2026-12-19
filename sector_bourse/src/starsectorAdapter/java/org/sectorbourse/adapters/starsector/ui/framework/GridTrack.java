/*
 * 职责：描述 Grid 固定/加权轨道的尺寸、权重和 min/max 边界。
 * 边界：轨道只参与测量分配，不直接写具体单元格坐标。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 不可变的 Grid 轨道约束。 */
public final class GridTrack {
  private final int fixed;
  private final float weight;
  private final int minimum;
  private final int maximum;

  private GridTrack(int fixed, float weight, int minimum, int maximum) {
    if (fixed < -1 || minimum < -1 || maximum < -1) {
      throw new IllegalArgumentException("Grid track dimensions are invalid");
    }
    if (weight < 0f || Float.isNaN(weight) || Float.isInfinite(weight)) {
      throw new IllegalArgumentException("Grid track weight is invalid");
    }
    if (minimum >= 0 && maximum >= 0 && minimum > maximum) {
      throw new IllegalArgumentException("Grid track minimum exceeds maximum");
    }
    if (fixed >= 0 && ((minimum >= 0 && fixed < minimum) || (maximum >= 0 && fixed > maximum))) {
      throw new IllegalArgumentException("Grid track fixed size conflicts with bounds");
    }
    this.fixed = fixed;
    this.weight = weight;
    this.minimum = minimum;
    this.maximum = maximum;
  }

  /** 创建固定尺寸轨道。 */
  public static GridTrack fixed(int size) {
    return new GridTrack(size, 0f, -1, -1);
  }

  /** 创建按权重分配剩余空间的轨道。 */
  public static GridTrack weight(float value) {
    return new GridTrack(-1, value, -1, -1);
  }

  /** 返回带最小尺寸的轨道副本。 */
  public GridTrack min(int value) {
    return new GridTrack(fixed, weight, value, maximum);
  }

  /** 返回带最大尺寸的轨道副本。 */
  public GridTrack max(int value) {
    return new GridTrack(fixed, weight, minimum, value);
  }

  /** 判断轨道是否为固定尺寸。 */
  public boolean hasFixed() {
    return fixed >= 0;
  }

  /** 返回固定尺寸；未设置时返回 {@code -1}。 */
  public int fixed() {
    return fixed;
  }

  /** 返回分配权重。 */
  public float weight() {
    return weight;
  }

  /** 返回最小尺寸；未设置时返回 {@code -1}。 */
  public int minimum() {
    return minimum;
  }

  /** 返回最大尺寸；未设置时返回 {@code -1}。 */
  public int maximum() {
    return maximum;
  }
}
