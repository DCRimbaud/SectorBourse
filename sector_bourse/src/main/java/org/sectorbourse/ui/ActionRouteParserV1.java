/*
 * 职责：解析 retained 控件动作路由前缀后的无符号十进制整数。
 * 边界：只处理 UI 路由字符串，不读取业务状态、不执行动作，也不施加玩法范围上限。
 * 失败语义：缺少后缀、非 ASCII 数字或整数溢出统一返回 null，由调用方忽略该次路由。
 */
package org.sectorbourse.ui;

/** 供宿主适配器共享的严格动作后缀解析器。 */
public final class ActionRouteParserV1 {
  private ActionRouteParserV1() {}

  /**
   * 解析动作前缀后的无符号十进制整数。
   *
   * <p>动作 ID 只由本端控件构造，但旧树重建、测试注入或未来绑定错误仍可能传入缺段、非数字或溢出后缀。 返回 {@code null}
   * 让调用方在宿主事件循环内安静忽略无效路由；接受范围与业务语义仍由各调用方守卫和 Rust 权威校验负责，这里不发明玩法上限。
   */
  public static Integer parseUnsignedIntSuffix(String actionId, String prefix) {
    if (actionId == null || prefix == null || !actionId.startsWith(prefix)) {
      return null;
    }
    String suffix = actionId.substring(prefix.length());
    if (suffix.isEmpty()) {
      return null;
    }
    for (int index = 0; index < suffix.length(); index++) {
      char digit = suffix.charAt(index);
      if (digit < '0' || digit > '9') {
        return null;
      }
    }
    try {
      return Integer.valueOf(Integer.parseInt(suffix));
    } catch (NumberFormatException overflow) {
      return null;
    }
  }
}
