/*
 * 职责：实现只绘制纹理的叶子节点。
 * 边界：测量只依赖 style；绘制只提交 UiTexture，不加载文件或读取业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 用于图标、品牌纹样、边框和装饰贴图的纹理叶子节点。 */
public final class UiImage extends UiNode {
  private final UiTexture texture;

  /** 创建固定尺寸纹理节点。 */
  public UiImage(int width, int height, UiTexture texture) {
    this(UiStyle.fixed(width, height), texture);
  }

  /** 使用显式布局样式创建纹理节点。 */
  public UiImage(UiStyle style, UiTexture texture) {
    super(style);
    this.texture = Objects.requireNonNull(texture, "texture");
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    int desiredWidth = style().hasFixedWidth() ? style().fixedWidth() : 0;
    int desiredHeight = style().hasFixedHeight() ? style().fixedHeight() : 0;
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  public void paint(UiRenderContext context) {
    texture.paint(context, bounds());
  }
}
