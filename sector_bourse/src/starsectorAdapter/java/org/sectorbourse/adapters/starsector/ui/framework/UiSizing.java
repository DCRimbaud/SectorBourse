/*
 * 职责：统一解析 fixed、min/max、aspectRatio 和 MeasureSpec 的最终尺寸。
 * 输入/输出：节点 style 与父级宽高约束输出非负 MeasureResult。
 * 不变量：EXACTLY 父级约束优先；宽高比只调整未被 fixed/exact 锁定的轴。
 * 边界：不读取配置、主题资源或游戏 API；所有尺寸均按逻辑单位计算。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 统一解析固定尺寸、最小/最大尺寸、宽高比和父级测量约束。 */
final class UiSizing {
  private UiSizing() {}

  static MeasureResult resolve(
      UiStyle style,
      MeasureSpec widthSpec,
      MeasureSpec heightSpec,
      int desiredWidth,
      int desiredHeight) {
    int width = style.hasFixedWidth() ? style.fixedWidth() : Math.max(0, desiredWidth);
    int height = style.hasFixedHeight() ? style.fixedHeight() : Math.max(0, desiredHeight);

    if (style.hasAspectRatio()) {
      float ratio = style.aspectRatioValue();
      boolean widthAuthoritative =
          style.hasFixedWidth() || widthSpec.mode() == MeasureSpec.Mode.EXACTLY;
      boolean heightAuthoritative =
          style.hasFixedHeight() || heightSpec.mode() == MeasureSpec.Mode.EXACTLY;
      if (widthAuthoritative) {
        width = authoritativeWidth(style, widthSpec, width);
        if (!heightAuthoritative) {
          height = ratioHeight(width, ratio);
        }
      } else if (heightAuthoritative) {
        height = authoritativeHeight(style, heightSpec, height);
        width = ratioWidth(height, ratio);
      } else if (width > 0) {
        height = ratioHeight(width, ratio);
      } else if (height > 0) {
        width = ratioWidth(height, ratio);
      }
    }

    int resolvedWidth = widthSpec.resolveSize(applyStyleBounds(style, width, true));
    int resolvedHeight = heightSpec.resolveSize(applyStyleBounds(style, height, false));

    if (style.hasAspectRatio()) {
      float ratio = style.aspectRatioValue();
      boolean widthPinned = style.hasFixedWidth() || widthSpec.mode() == MeasureSpec.Mode.EXACTLY;
      boolean heightPinned =
          style.hasFixedHeight() || heightSpec.mode() == MeasureSpec.Mode.EXACTLY;
      boolean heightPrimary =
          heightPinned || (!widthPinned && resolvedWidth <= 0 && resolvedHeight > 0);
      if (heightPrimary) {
        if (!widthPinned) {
          resolvedWidth = resolveAxis(style, widthSpec, ratioWidth(resolvedHeight, ratio), true);
        }
        if (!heightPinned) {
          resolvedHeight = resolveAxis(style, heightSpec, ratioHeight(resolvedWidth, ratio), false);
        }
      } else {
        if (!heightPinned) {
          resolvedHeight = resolveAxis(style, heightSpec, ratioHeight(resolvedWidth, ratio), false);
        }
        if (!widthPinned) {
          resolvedWidth = resolveAxis(style, widthSpec, ratioWidth(resolvedHeight, ratio), true);
        }
        if (!heightPinned) {
          resolvedHeight = resolveAxis(style, heightSpec, ratioHeight(resolvedWidth, ratio), false);
        }
      }
    }
    return MeasureResult.of(Math.max(0, resolvedWidth), Math.max(0, resolvedHeight));
  }

  static int applyStyleBounds(UiStyle style, int size, boolean widthAxis) {
    int result = Math.max(0, size);
    if (widthAxis && style.hasMinWidth()) {
      result = Math.max(result, style.minWidth());
    } else if (!widthAxis && style.hasMinHeight()) {
      result = Math.max(result, style.minHeight());
    }
    if (widthAxis && style.hasMaxWidth()) {
      result = Math.min(result, style.maxWidth());
    } else if (!widthAxis && style.hasMaxHeight()) {
      result = Math.min(result, style.maxHeight());
    }
    return Math.max(0, result);
  }

  static int clampToStyle(UiStyle style, int size, boolean widthAxis) {
    return applyStyleBounds(style, size, widthAxis);
  }

  private static int resolveAxis(
      UiStyle style, MeasureSpec spec, int desiredSize, boolean widthAxis) {
    return spec.resolveSize(applyStyleBounds(style, desiredSize, widthAxis));
  }

  private static int authoritativeWidth(UiStyle style, MeasureSpec spec, int candidate) {
    if (spec.mode() == MeasureSpec.Mode.EXACTLY) {
      return spec.size();
    }
    if (style.hasFixedWidth()) {
      return style.fixedWidth();
    }
    return spec.resolveSize(applyStyleBounds(style, candidate, true));
  }

  private static int authoritativeHeight(UiStyle style, MeasureSpec spec, int candidate) {
    if (spec.mode() == MeasureSpec.Mode.EXACTLY) {
      return spec.size();
    }
    if (style.hasFixedHeight()) {
      return style.fixedHeight();
    }
    return spec.resolveSize(applyStyleBounds(style, candidate, false));
  }

  private static int ratioHeight(int width, float ratio) {
    if (width <= 0) {
      return 0;
    }
    return roundedNonNegative((double) width / (double) ratio);
  }

  private static int ratioWidth(int height, float ratio) {
    if (height <= 0) {
      return 0;
    }
    return roundedNonNegative((double) height * (double) ratio);
  }

  private static int roundedNonNegative(double value) {
    if (value >= Integer.MAX_VALUE) {
      return Integer.MAX_VALUE;
    }
    return Math.max(0, (int) Math.round(value));
  }
}
