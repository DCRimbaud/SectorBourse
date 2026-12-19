/*
 * 职责：提供根布局、普通子布局和白名单绝对浮层的包内 bounds 写入入口。
 * 边界：普通组件不能直接调用，浮层仍裁剪到根视口。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 只允许布局宿主和容器调用的包内边界写入入口。 */
final class UiLayoutPass {
  private UiLayoutPass() {}

  static void layoutRoot(UiNode root, UiRect viewport) {
    layoutRoot(root, viewport, UiTextMeasureContext.FALLBACK);
  }

  static void layoutRoot(UiNode root, UiRect viewport, UiTextMeasureContext context) {
    root.assignBounds(viewport, context);
  }

  static void layoutChild(UiNode child, UiRect bounds) {
    layoutChild(child, bounds, UiTextMeasureContext.FALLBACK);
  }

  static void layoutChild(UiNode child, UiRect bounds, UiTextMeasureContext context) {
    child.assignBounds(bounds, context);
  }

  static void layoutAbsoluteOverlay(UiNode overlay, UiRect viewport, UiRect requestedBounds) {
    overlay.assignBounds(requestedBounds.intersection(viewport));
  }

  static void layoutAbsoluteOverlay(
      UiNode overlay, UiRect viewport, UiRect requestedBounds, UiTextMeasureContext context) {
    overlay.assignBounds(
        requestedBounds.intersection(viewport),
        context == null ? UiTextMeasureContext.FALLBACK : context);
  }
}
