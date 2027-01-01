/*
 * 测试职责：锁定异步市场追赶的目标计算，确保日内 tick 与跨日边界和旧同步路径语义一致。
 * 边界：纯值测试，不读取 handle、游戏时钟或存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RustTradingAuthorityAsyncTargetTest {
  @Test
  void boundedCatchUpConsumesRemainingTicksBeforeCrossingDay() {
    RustTradingAuthorityV1.AdvanceTargetV1 partialDay =
        RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 0, 12L, 0, 2, 12);
    assertEquals(10L, partialDay.dayId);
    assertEquals(2, partialDay.tick);
    assertFalse(partialDay.dayBoundary);

    RustTradingAuthorityV1.AdvanceTargetV1 nextDay =
        RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 10, 12L, 0, 2, 12);
    assertEquals(11L, nextDay.dayId);
    assertEquals(0, nextDay.tick);
    assertTrue(nextDay.dayBoundary);
  }

  @Test
  void sameDayTargetNeverPassesRequestedTickAndAlignedPositionIsNoOp() {
    RustTradingAuthorityV1.AdvanceTargetV1 limited =
        RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 1, 10L, 8, 3, 12);
    assertEquals(10L, limited.dayId);
    assertEquals(4, limited.tick);
    assertFalse(limited.dayBoundary);

    assertNull(RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 4, 10L, 4, 3, 12));
    assertNull(RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 4, 10L, 2, 3, 12));
  }

  @Test
  void staleCampaignDayAndInvalidBoundsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 0, 9L, 0, 1, 12));
    assertThrows(
        IllegalArgumentException.class,
        () -> RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 12, 11L, 0, 1, 12));
    assertThrows(
        IllegalArgumentException.class,
        () -> RustTradingAuthorityV1.resolveAsyncAdvanceTarget(10L, 0, 11L, 0, 0, 12));
  }
}
