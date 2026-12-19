/*
 * 职责：计算一组按钮的并集边界，并绘制统一的浅灰凹槽轨道。
 * 边界：只读取已布局子节点的 bounds，不修改布局、命中区或业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.List;
import java.util.Objects;

/** 共享分段按钮组的凹槽轨道。 */
final class UiButtonGroupTrackV1 {
  private UiButtonGroupTrackV1() {}

  static void paint(UiRenderContext context, List<? extends UiNode> nodes, float padding) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(nodes, "nodes");
    UiRect union = union(nodes, padding);
    if (!union.isPositive()) {
      return;
    }
    UiRoundedGlassPaintV1.groove(
        context, union, Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context)));
  }

  static UiRect union(List<? extends UiNode> nodes, float padding) {
    Objects.requireNonNull(nodes, "nodes");
    float left = Float.POSITIVE_INFINITY;
    float top = Float.POSITIVE_INFINITY;
    float right = Float.NEGATIVE_INFINITY;
    float bottom = Float.NEGATIVE_INFINITY;
    for (UiNode node : nodes) {
      if (node == null) {
        continue;
      }
      UiRect bounds = node.bounds();
      if (!bounds.isPositive()) {
        continue;
      }
      left = Math.min(left, bounds.x());
      top = Math.min(top, bounds.y());
      right = Math.max(right, bounds.right());
      bottom = Math.max(bottom, bounds.bottom());
    }
    if (!Float.isFinite(left)) {
      return UiRect.EMPTY;
    }
    float pad = Float.isFinite(padding) ? Math.max(0f, padding) : 0f;
    return UiRect.of(
        left - pad,
        top - pad,
        Math.max(1f, right - left + pad * 2f),
        Math.max(1f, bottom - top + pad * 2f));
  }
}
