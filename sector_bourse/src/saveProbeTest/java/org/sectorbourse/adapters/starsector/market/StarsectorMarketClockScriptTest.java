/*
 * 测试职责：验证市场日只在最后一个可执行 tick 或已闭市游标上允许收盘。
 * 边界：纯边界测试，不读取游戏时钟、不启动 Campaign、不修改运行时。
 * 最近修改：2026-12-10。
 */

package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StarsectorMarketClockScriptTest {
  @Test
  void allowsCloseOnlyAtLastExecutableTickOrClosedCursor() {
    assertFalse(StarsectorMarketClockScript.mayCloseDay(0L, 16L));
    assertFalse(StarsectorMarketClockScript.mayCloseDay(8L, 16L));
    assertFalse(StarsectorMarketClockScript.mayCloseDay(14L, 16L));
    assertTrue(StarsectorMarketClockScript.mayCloseDay(15L, 16L));
    assertTrue(StarsectorMarketClockScript.mayCloseDay(16L, 16L));
    assertFalse(StarsectorMarketClockScript.mayCloseDay(17L, 16L));
  }

  @Test
  void invalidDayLengthCannotClose() {
    assertFalse(StarsectorMarketClockScript.mayCloseDay(0L, 0L));
    assertFalse(StarsectorMarketClockScript.mayCloseDay(-1L, 16L));
  }

  @Test
  void pollingUsesRealMonotonicIntervalsRatherThanAccumulatedFrameAmount() {
    assertTrue(StarsectorMarketClockScript.pollDue(true, false, 0L, 0L));
    assertFalse(
        StarsectorMarketClockScript.pollDue(
            false, false, StarsectorMarketClockScript.POLL_INTERVAL_NANOS - 1L, 0L));
    assertTrue(
        StarsectorMarketClockScript.pollDue(
            false, false, StarsectorMarketClockScript.POLL_INTERVAL_NANOS, 0L));
    assertFalse(
        StarsectorMarketClockScript.pollDue(
            false, true, StarsectorMarketClockScript.CATCH_UP_RETRY_NANOS - 1L, 0L));
    assertTrue(
        StarsectorMarketClockScript.pollDue(
            false, true, StarsectorMarketClockScript.CATCH_UP_RETRY_NANOS, 0L));
  }
}
