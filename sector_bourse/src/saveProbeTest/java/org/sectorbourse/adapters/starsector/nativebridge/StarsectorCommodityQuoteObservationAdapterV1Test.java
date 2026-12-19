/*
 * 测试职责：验证公共 EconomyAPI 商品价格到四位小数原始单位的确定性量化边界。
 * 边界：不加载游戏进程，不伪造市场对象；只覆盖适配器可独立验证的数值语义。
 * 最近修改：2026-12-08 22:20:00 +08:00。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StarsectorCommodityQuoteObservationAdapterV1Test {
  @Test
  void fixed4RoundsPositivePricesAndTreatsInvalidValuesAsMissing() {
    assertEquals(12345L, StarsectorCommodityQuoteObservationAdapterV1.fixed4(1.2345f));
    assertEquals(1L, StarsectorCommodityQuoteObservationAdapterV1.fixed4(0.00005f));
    assertEquals(0L, StarsectorCommodityQuoteObservationAdapterV1.fixed4(0.0f));
    assertEquals(0L, StarsectorCommodityQuoteObservationAdapterV1.fixed4(-1.0f));
    assertEquals(0L, StarsectorCommodityQuoteObservationAdapterV1.fixed4(Float.NaN));
    assertEquals(0L, StarsectorCommodityQuoteObservationAdapterV1.fixed4(Float.POSITIVE_INFINITY));
  }
}
