/*
 * 职责：集中订单页切角装甲面板的单孔与双孔裁空规则，保证卡片、内嵌舷窗和整页背板使用同一轮廓。
 * 边界：只接收当前渲染上下文与矩形几何，不读取订单或会话，不分配业务对象。
 * 失败语义：非法矩形或越界开口自动退化为完整切角面板，不向调用方抛绘制异常。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 订单仪表盘共享的无业务状态切角开孔绘制辅助。 */
final class OrdersDashboardUiSupportV1 {
  private OrdersDashboardUiSupportV1() {}

  /**
   * 绘制只包含单个真实舷窗开口的切角装甲面板。
   *
   * <p>面板外轮廓使用与二级卡片一致的切角几何；内孔沿舷窗外框的真实圆角挖空，而不是裁掉一个更大的矩形。
   * 这里以开口圆角加外框最外装甲环带宽度构造内孔，既给金属框留足可见安全带，也让孔外四角继续保持装甲底色， 不会因为外层改方而切掉金属框圆角。
   */
  static void paintPanelWithArmorHole(
      UiRenderContext context,
      UiRect bounds,
      float armorRadius,
      int fill,
      float opacity,
      UiRect openingHole) {
    // 所有页面共用同一舷窗外框安全距离与三层扣孔公式，避免订单页和账户页各算一套边界后
    // 再次出现“挖了孔但被面板盖住”或孔边露出不透明底色的分裂行为。
    UiRoundedGlassPaintV1.fillPanelWithPortholeOpening(
        context, bounds, armorRadius, fill, opacity, openingHole);
  }

  /**
   * 按切角外轮廓减去至多两个矩形舷窗安全带绘制整页背板。
   *
   * <p>订单页两个开口分别位于列表与分批执行面板，背板必须同时避开两者。矩形安全孔直接交给共享切角扣孔原语处理，
   * 三层实心环带都按各自缩进量扩大开口，底板其余部分保持连续装甲面；所有坐标先夹紧到面板内，越界开口会被忽略， 避免透明区域穿出外轮廓。
   */
  static void paintPanelWithHoles(
      UiRenderContext context,
      UiRect bounds,
      float armorRadius,
      int fill,
      float opacity,
      UiRect firstHole,
      UiRect secondHole) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    UiRect one = validHole(firstHole, bounds);
    UiRect two = validHole(secondHole, bounds);
    // 整页背板的两个透明安全带仍在三层装甲中都扣除，避免旧版单层底板和新倒角叠出穿帮亮边。
    UiRoundedGlassPaintV1.fillPanelWithRectHoles(
        context, bounds, fill, opacity, armorRadius, one, two);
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
}
