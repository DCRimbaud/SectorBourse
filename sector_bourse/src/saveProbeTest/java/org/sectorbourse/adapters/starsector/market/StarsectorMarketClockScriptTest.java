/*
 * 测试职责：验证 Rust 市场时钟桥按真实单调时间节流轮询。
 * 边界：纯边界测试，不读取游戏时钟、不启动 Campaign、不修改运行时。
 */

package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StarsectorMarketClockScriptTest {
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
