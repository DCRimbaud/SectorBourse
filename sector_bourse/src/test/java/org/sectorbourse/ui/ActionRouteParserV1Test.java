/*
 * 测试职责：验证动作路由后缀解析对合法整数、缺段、非法字符、符号和溢出的边界行为。
 * 失败诊断：若断言失败，检查 ActionRouteParserV1 是否开始接受宿主事件循环无法安全处理的异常路由。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class ActionRouteParserV1Test {
  private static final String PREFIX = "sxb.exit.plan.ratio.";

  @Test
  void parsesUnsignedSuffixAndRejectsMalformedRoutesWithoutThrowing() {
    assertEquals(5_000, ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX + "5000", PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX, PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX + "1.5", PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX + "-500", PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX + "+500", PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX + " 500", PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(PREFIX + "999999999999", PREFIX));
    assertNull(
        ActionRouteParserV1.parseUnsignedIntSuffix("sxb.exit.plan.percent.preset.50", PREFIX));
    assertNull(ActionRouteParserV1.parseUnsignedIntSuffix(null, PREFIX));
  }
}
