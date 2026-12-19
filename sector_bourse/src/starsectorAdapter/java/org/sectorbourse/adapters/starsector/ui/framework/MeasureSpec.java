/*
 * 职责：表达父级对单轴的 EXACTLY、AT_MOST 或 UNSPECIFIED 约束。
 * 边界：只负责约束值与解析，不读取 viewport、主题或节点内容。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 一次测量中父级对单个轴施加的不可变约束。 */
public final class MeasureSpec {
  /** 测量模式。 */
  public enum Mode {
    /** 测量结果必须等于给定尺寸。 */
    EXACTLY,
    /** 测量结果不得超过给定尺寸。 */
    AT_MOST,
    /** 子节点可按内容自然尺寸测量。 */
    UNSPECIFIED
  }

  private final Mode mode;
  private final int size;

  private MeasureSpec(Mode mode, int size) {
    this.mode = Objects.requireNonNull(mode, "mode");
    if (size < 0) {
      throw new IllegalArgumentException("measure size must be non-negative");
    }
    if (mode == Mode.UNSPECIFIED && size != 0) {
      throw new IllegalArgumentException("unspecified measure size must be zero");
    }
    this.size = size;
  }

  /** 创建精确尺寸约束。 */
  public static MeasureSpec exactly(int size) {
    return new MeasureSpec(Mode.EXACTLY, size);
  }

  /** 创建尺寸上限约束。 */
  public static MeasureSpec atMost(int size) {
    return new MeasureSpec(Mode.AT_MOST, size);
  }

  /** 创建不受限的测量约束。 */
  public static MeasureSpec unspecified() {
    return new MeasureSpec(Mode.UNSPECIFIED, 0);
  }

  /** 返回测量模式。 */
  public Mode mode() {
    return mode;
  }

  /** 返回约束尺寸；不受限模式固定为零。 */
  public int size() {
    return size;
  }

  /** 将期望尺寸解析为符合当前约束的最终尺寸。 */
  public int resolveSize(int desiredSize) {
    int desired = Math.max(0, desiredSize);
    switch (mode) {
      case EXACTLY:
        return size;
      case AT_MOST:
        return Math.min(desired, size);
      case UNSPECIFIED:
        return desired;
      default:
        throw new AssertionError("unreachable measure mode: " + mode);
    }
  }

  /** 在保持测量模式不变的前提下替换约束尺寸。 */
  public MeasureSpec withSize(int nextSize) {
    if (mode == Mode.UNSPECIFIED) {
      return unspecified();
    }
    return new MeasureSpec(mode, nextSize);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MeasureSpec)) {
      return false;
    }
    MeasureSpec that = (MeasureSpec) other;
    return size == that.size && mode == that.mode;
  }

  @Override
  public int hashCode() {
    return 31 * mode.hashCode() + size;
  }

  @Override
  public String toString() {
    return mode + "(" + size + ")";
  }
}
