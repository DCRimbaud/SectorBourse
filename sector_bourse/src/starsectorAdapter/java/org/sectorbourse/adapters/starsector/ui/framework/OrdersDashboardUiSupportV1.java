/*
 * 职责：集中订单页切角装甲面板的单孔与双孔裁空规则，保证卡片、内嵌舷窗和整页背板使用同一轮廓。
 * 边界：只接收当前渲染上下文与矩形几何，不读取订单或会话，不分配业务对象。
 * 失败语义：非法矩形或越界开口自动退化为完整切角面板，不向调用方抛绘制异常。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 订单仪表盘共享的无业务状态切角开孔绘制辅助。 */
final class OrdersDashboardUiSupportV1 {
  private OrdersDashboardUiSupportV1() {}

  /**
   * 绘制只包含单个真实舷窗开口的切角装甲面板。
   *
   * <p>面板外轮廓使用与二级卡片一致的切角几何；内孔沿舷窗外框的真实圆角挖空，而不是裁掉一个更大的 矩形。这里以开口圆角加外框最外描边半径构造内孔，既给金属框留足可见安全带，也让孔外四角继续
   * 保持装甲底色，不会因为外层改方而切掉金属框圆角。
   */
  static void paintPanelWithArmorHole(
      UiRenderContext context,
      UiRect bounds,
      float armorRadius,
      int fill,
      float opacity,
      int border,
      float borderAlpha,
      UiRect openingHole) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    float clearance = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET + 0.5f;
    UiRect cutout = expand(openingHole, clearance);
    if (cutout == null
        || cutout.x() < bounds.x()
        || cutout.y() < bounds.y()
        || cutout.right() > bounds.right()
        || cutout.bottom() > bounds.bottom()) {
      // 空间极窄时退回完整切角板，宁可暂时不展示装饰开口，也不把透明区域延伸到面板边界外。
      UiRoundedGlassPaintV1.fillArmor(context, bounds, fill, opacity, armorRadius);
    } else {
      float cutoutRadius =
          TradingWorkstationPortholeV1.openingRadius(openingHole.width(), openingHole.height())
              + clearance;
      UiRoundedGlassPaintV1.fillArmorWithRoundedHole(
          context, bounds, fill, opacity, armorRadius, cutout, cutoutRadius);
    }
    if (borderAlpha > 0f) {
      UiRoundedGlassPaintV1.outlineArmor(context, bounds, border, borderAlpha, 1f, armorRadius);
    }
  }

  /**
   * 按切角外轮廓减去至多两个矩形舷窗安全带绘制整页背板。
   *
   * <p>订单页两个开口分别位于列表与分批执行面板，背板必须同时避开两者。矩形安全孔直接交给共享切角 扣孔原语处理，底板其余部分保持单一连续装甲面；所有坐标先夹紧到面板内，越界开口会被忽略，避免
   * 透明区域穿出外轮廓。
   */
  static void paintPanelWithHoles(
      UiRenderContext context,
      UiRect bounds,
      float armorRadius,
      int fill,
      float opacity,
      int border,
      float borderAlpha,
      UiRect firstHole,
      UiRect secondHole) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    UiRect one = validHole(firstHole, bounds);
    UiRect two = validHole(secondHole, bounds);
    UiRoundedGlassPaintV1.fillArmorWithRectHoles(
        context, bounds, fill, opacity, armorRadius, one, two);
    if (borderAlpha > 0f) {
      UiRoundedGlassPaintV1.outlineArmor(context, bounds, border, borderAlpha, 1f, armorRadius);
    }
  }

  private static UiRect validHole(UiRect hole, UiRect bounds) {
    if (hole == null || !hole.isPositive() || !bounds.isPositive()) {
      return null;
    }
    return UiRect.of(
        Math.max(bounds.x() + 1f, hole.x()),
        Math.max(bounds.y() + 1f, hole.y()),
        Math.max(
            0f, Math.min(bounds.right() - 1f, hole.right()) - Math.max(bounds.x() + 1f, hole.x())),
        Math.max(
            0f,
            Math.min(bounds.bottom() - 1f, hole.bottom()) - Math.max(bounds.y() + 1f, hole.y())));
  }

  private static UiRect expand(UiRect rect, float amount) {
    if (rect == null || !rect.isPositive() || !(amount >= 0f)) {
      return null;
    }
    return UiRect.of(
        rect.x() - amount,
        rect.y() - amount,
        rect.width() + amount * 2f,
        rect.height() + amount * 2f);
  }
}
