/*
 * 职责：保存节点的不可变布局约束、填充、权重、宽高比和主题键。
 * 边界：style 不保存坐标；min/max、padding 和 weight 由布局引擎解析。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 单个 UI 节点使用的不可变布局约束与主题提示。 */
public final class UiStyle {
  private static final int UNSET = -1;

  /** 固定宽度；未设置时为 -1。 */
  private final int fixedWidth;

  /** 固定高度；未设置时为 -1。 */
  private final int fixedHeight;

  /** 测量阶段最小宽度。 */
  private final int minimumWidth;

  /** 测量阶段最大宽度。 */
  private final int maximumWidth;

  /** 测量阶段最小高度。 */
  private final int minimumHeight;

  /** 测量阶段最大高度。 */
  private final int maximumHeight;

  /** 父容器主轴剩余空间分配权重。 */
  private final float weight;

  /** 宽高比；未设置时为 -1。 */
  private final float aspectRatio;

  /** 交叉轴宽度填充开关。 */
  private final boolean fillWidth;

  /** 交叉轴高度填充开关。 */
  private final boolean fillHeight;

  /** 容器内容区统一内边距。 */
  private final int padding;

  /** 流式子节点间隔。 */
  private final int gap;

  /** 外置主题令牌键。 */
  private final String themeKey;

  private UiStyle(
      int fixedWidth,
      int fixedHeight,
      int minimumWidth,
      int maximumWidth,
      int minimumHeight,
      int maximumHeight,
      float weight,
      float aspectRatio,
      boolean fillWidth,
      boolean fillHeight,
      int padding,
      int gap,
      String themeKey) {
    requireDimension(fixedWidth, "fixedWidth");
    requireDimension(fixedHeight, "fixedHeight");
    requireOptionalDimension(minimumWidth, "minimumWidth");
    requireOptionalDimension(maximumWidth, "maximumWidth");
    requireOptionalDimension(minimumHeight, "minimumHeight");
    requireOptionalDimension(maximumHeight, "maximumHeight");
    if (weight < 0f || Float.isNaN(weight) || Float.isInfinite(weight)) {
      throw new IllegalArgumentException("weight must be finite and non-negative");
    }
    if (aspectRatio != UNSET
        && (aspectRatio <= 0f || Float.isNaN(aspectRatio) || Float.isInfinite(aspectRatio))) {
      throw new IllegalArgumentException("aspectRatio must be positive when present");
    }
    if (padding < 0 || gap < 0) {
      throw new IllegalArgumentException("padding and gap must be non-negative");
    }
    if (minimumWidth != UNSET && maximumWidth != UNSET && minimumWidth > maximumWidth) {
      throw new IllegalArgumentException("minimumWidth exceeds maximumWidth");
    }
    if (minimumHeight != UNSET && maximumHeight != UNSET && minimumHeight > maximumHeight) {
      throw new IllegalArgumentException("minimumHeight exceeds maximumHeight");
    }
    if (fixedWidth != UNSET
        && ((minimumWidth != UNSET && fixedWidth < minimumWidth)
            || (maximumWidth != UNSET && fixedWidth > maximumWidth))) {
      throw new IllegalArgumentException("fixedWidth conflicts with width constraints");
    }
    if (fixedHeight != UNSET
        && ((minimumHeight != UNSET && fixedHeight < minimumHeight)
            || (maximumHeight != UNSET && fixedHeight > maximumHeight))) {
      throw new IllegalArgumentException("fixedHeight conflicts with height constraints");
    }
    this.fixedWidth = fixedWidth;
    this.fixedHeight = fixedHeight;
    this.minimumWidth = minimumWidth;
    this.maximumWidth = maximumWidth;
    this.minimumHeight = minimumHeight;
    this.maximumHeight = maximumHeight;
    this.weight = weight;
    this.aspectRatio = aspectRatio;
    this.fillWidth = fillWidth;
    this.fillHeight = fillHeight;
    this.padding = padding;
    this.gap = gap;
    this.themeKey = Objects.requireNonNull(themeKey, "themeKey");
  }

  /** 创建无显式尺寸和权重约束的样式。 */
  public static UiStyle of() {
    return new UiStyle(
        UNSET, UNSET, UNSET, UNSET, UNSET, UNSET, 0f, UNSET, false, false, 0, 0, "default");
  }

  /** 创建固定宽高样式。 */
  public static UiStyle fixed(int width, int height) {
    return of().width(width).height(height);
  }

  /** 创建带剩余主轴权重的样式。 */
  public static UiStyle weight(float value) {
    return of().withWeight(value);
  }

  /** 返回替换固定宽度后的样式副本。 */
  public UiStyle width(int value) {
    return copy(
        value,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换固定高度后的样式副本。 */
  public UiStyle height(int value) {
    return copy(
        fixedWidth,
        value,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换最小宽度后的样式副本。 */
  public UiStyle minWidth(int value) {
    return copy(
        fixedWidth,
        fixedHeight,
        value,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换最大宽度后的样式副本。 */
  public UiStyle maxWidth(int value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        value,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换最小高度后的样式副本。 */
  public UiStyle minHeight(int value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        value,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换最大高度后的样式副本。 */
  public UiStyle maxHeight(int value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        value,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换主轴权重后的样式副本。 */
  public UiStyle withWeight(float value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        value,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换宽高比后的样式副本。 */
  public UiStyle aspectRatio(float value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        value,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回交叉轴宽度填充开关更新后的样式副本。 */
  public UiStyle fillWidth(boolean value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        value,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  /** 返回交叉轴高度填充开关更新后的样式副本。 */
  public UiStyle fillHeight(boolean value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        value,
        padding,
        gap,
        themeKey);
  }

  /** 返回替换统一内边距后的样式副本。 */
  public UiStyle padding(int value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        value,
        gap,
        themeKey);
  }

  /** 返回替换子节点间隔后的样式副本。 */
  public UiStyle gap(int value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        value,
        themeKey);
  }

  /** 返回替换主题资源键后的样式副本。 */
  public UiStyle themeKey(String value) {
    return copy(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        value);
  }

  public boolean hasFixedWidth() {
    return fixedWidth != UNSET;
  }

  public boolean hasFixedHeight() {
    return fixedHeight != UNSET;
  }

  public int fixedWidth() {
    return fixedWidth;
  }

  public int fixedHeight() {
    return fixedHeight;
  }

  public boolean hasMinWidth() {
    return minimumWidth != UNSET;
  }

  public int minWidth() {
    return minimumWidth;
  }

  public boolean hasMaxWidth() {
    return maximumWidth != UNSET;
  }

  public int maxWidth() {
    return maximumWidth;
  }

  public boolean hasMinHeight() {
    return minimumHeight != UNSET;
  }

  public int minHeight() {
    return minimumHeight;
  }

  public boolean hasMaxHeight() {
    return maximumHeight != UNSET;
  }

  public int maxHeight() {
    return maximumHeight;
  }

  public float weight() {
    return weight;
  }

  public boolean hasAspectRatio() {
    return aspectRatio != UNSET;
  }

  public float aspectRatioValue() {
    return aspectRatio;
  }

  public boolean fillWidth() {
    return fillWidth;
  }

  public boolean fillHeight() {
    return fillHeight;
  }

  public int padding() {
    return padding;
  }

  public int gap() {
    return gap;
  }

  public String themeKeyValue() {
    return themeKey;
  }

  /** 判断两个样式是否具有完全相同的布局属性；仅主题键不同不算布局变化。 */
  public boolean hasSameLayout(UiStyle other) {
    if (other == null) {
      return false;
    }
    return fixedWidth == other.fixedWidth
        && fixedHeight == other.fixedHeight
        && minimumWidth == other.minimumWidth
        && maximumWidth == other.maximumWidth
        && minimumHeight == other.minimumHeight
        && maximumHeight == other.maximumHeight
        && Float.compare(weight, other.weight) == 0
        && Float.compare(aspectRatio, other.aspectRatio) == 0
        && fillWidth == other.fillWidth
        && fillHeight == other.fillHeight
        && padding == other.padding
        && gap == other.gap;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof UiStyle)) {
      return false;
    }
    UiStyle that = (UiStyle) other;
    return hasSameLayout(that) && themeKey.equals(that.themeKey);
  }

  @Override
  public int hashCode() {
    int result = fixedWidth;
    result = 31 * result + fixedHeight;
    result = 31 * result + minimumWidth;
    result = 31 * result + maximumWidth;
    result = 31 * result + minimumHeight;
    result = 31 * result + maximumHeight;
    result = 31 * result + Float.floatToIntBits(weight);
    result = 31 * result + Float.floatToIntBits(aspectRatio);
    result = 31 * result + (fillWidth ? 1 : 0);
    result = 31 * result + (fillHeight ? 1 : 0);
    result = 31 * result + padding;
    result = 31 * result + gap;
    result = 31 * result + themeKey.hashCode();
    return result;
  }

  private static UiStyle copy(
      int fixedWidth,
      int fixedHeight,
      int minimumWidth,
      int maximumWidth,
      int minimumHeight,
      int maximumHeight,
      float weight,
      float aspectRatio,
      boolean fillWidth,
      boolean fillHeight,
      int padding,
      int gap,
      String themeKey) {
    return new UiStyle(
        fixedWidth,
        fixedHeight,
        minimumWidth,
        maximumWidth,
        minimumHeight,
        maximumHeight,
        weight,
        aspectRatio,
        fillWidth,
        fillHeight,
        padding,
        gap,
        themeKey);
  }

  private static void requireDimension(int value, String label) {
    if (value < UNSET) {
      throw new IllegalArgumentException(label + " is invalid");
    }
  }

  private static void requireOptionalDimension(int value, String label) {
    if (value < UNSET) {
      throw new IllegalArgumentException(label + " is invalid");
    }
  }
}
