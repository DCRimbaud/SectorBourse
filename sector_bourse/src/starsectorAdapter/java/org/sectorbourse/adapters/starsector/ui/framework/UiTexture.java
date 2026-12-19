/*
 * 职责：表达纹理资源、适配方式、染色、透明度和可选九宫格切片。
 * 边界：只保存资源键和视觉参数，不加载文件或持有游戏 SpriteAPI。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.Optional;

/** 可被任意绘制后端解释的纹理描述。 */
public final class UiTexture {
  /** 纹理适配到目标矩形的方式。 */
  public enum FitMode {
    /** 拉伸铺满目标区域。 */
    STRETCH,
    /** 保持宽高比，在目标区域内完整显示。 */
    FIT
  }

  private final String resourceKey;
  private final int tintArgb;
  private final float opacity;
  private final FitMode fitMode;
  private final UiBlendMode blendMode;
  private final Optional<UiInsets> ninePatch;

  private UiTexture(
      String resourceKey,
      int tintArgb,
      float opacity,
      FitMode fitMode,
      UiBlendMode blendMode,
      Optional<UiInsets> ninePatch) {
    this.resourceKey = requireResourceKey(resourceKey);
    this.tintArgb = tintArgb;
    this.opacity = requireOpacity(opacity);
    this.fitMode = Objects.requireNonNull(fitMode, "fitMode");
    this.blendMode = Objects.requireNonNull(blendMode, "blendMode");
    this.ninePatch = Objects.requireNonNull(ninePatch, "ninePatch");
  }

  /** 创建拉伸纹理。 */
  public static UiTexture stretch(String resourceKey) {
    return new UiTexture(
        resourceKey, 0xffffffff, 1f, FitMode.STRETCH, UiBlendMode.NORMAL, Optional.empty());
  }

  /** 创建保持宽高比纹理。 */
  public static UiTexture fit(String resourceKey) {
    return new UiTexture(
        resourceKey, 0xffffffff, 1f, FitMode.FIT, UiBlendMode.NORMAL, Optional.empty());
  }

  /** 返回替换透明度后的副本。 */
  public UiTexture opacity(float value) {
    return new UiTexture(resourceKey, tintArgb, value, fitMode, blendMode, ninePatch);
  }

  /** 返回替换染色后的副本；alpha 为 0 表示不染色。 */
  public UiTexture tint(int argb) {
    return new UiTexture(resourceKey, argb, opacity, fitMode, blendMode, ninePatch);
  }

  /** 转换为九宫格纹理。 */
  public UiTexture ninePatch(UiInsets slices) {
    return new UiTexture(resourceKey, tintArgb, opacity, fitMode, blendMode, Optional.of(slices));
  }

  public String resourceKey() {
    return resourceKey;
  }

  public int tintArgb() {
    return tintArgb;
  }

  public float opacity() {
    return opacity;
  }

  public FitMode fitMode() {
    return fitMode;
  }

  /** 返回替换混合模式后的副本。 */
  public UiTexture blend(UiBlendMode value) {
    return new UiTexture(
        resourceKey,
        tintArgb,
        opacity,
        fitMode,
        Objects.requireNonNull(value, "blendMode"),
        ninePatch);
  }

  public UiBlendMode blendMode() {
    return blendMode;
  }

  public Optional<UiInsets> ninePatchSlices() {
    return ninePatch;
  }

  /** 提交纹理到绘制上下文。 */
  public void paint(UiRenderContext context, UiRect bounds) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(bounds, "bounds");
    if (!bounds.isPositive()) {
      return;
    }
    if (ninePatch.isPresent()) {
      context.drawNinePatch(resourceKey, bounds, ninePatch.get(), tintArgb, opacity, blendMode);
    } else {
      context.drawSprite(resourceKey, bounds, tintArgb, opacity, fitMode, blendMode);
    }
  }

  private static String requireResourceKey(String value) {
    String checked = Objects.requireNonNull(value, "resourceKey").trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException("resourceKey must not be blank");
    }
    return checked;
  }

  private static float requireOpacity(float value) {
    if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f || value > 1f) {
      throw new IllegalArgumentException("opacity must be in [0, 1]");
    }
    return value;
  }
}
