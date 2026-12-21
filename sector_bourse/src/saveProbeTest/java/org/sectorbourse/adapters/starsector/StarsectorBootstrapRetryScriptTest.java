/*
 * 测试职责：验证延迟引导重试由真实单调时钟节流，不受游戏时间倍速影响。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StarsectorBootstrapRetryScriptTest {
  @Test
  void gameTimeAmountDoesNotTriggerExtraRetryAttempts() {
    AtomicInteger attempts = new AtomicInteger();
    long[] now = {0L};
    StarsectorBootstrapRetryScript script =
        new StarsectorBootstrapRetryScript(
            () -> {
              attempts.incrementAndGet();
              return false;
            },
            () -> now[0]);

    script.advance(3600f);
    assertEquals(0, attempts.get());

    now[0] = (long) (StarsectorBootstrapRetryScript.POLL_INTERVAL_SECONDS * 1_000_000_000f);
    script.advance(0.0001f);
    assertEquals(1, attempts.get());

    script.advance(7200f);
    assertEquals(1, attempts.get());
  }

  @Test
  void inactiveCampaignRetryCallbackDoesNotInvokeBootstrapOrAdvanceAttempts() {
    AtomicInteger attempts = new AtomicInteger();
    long[] now = {0L};
    StarsectorBootstrapRetryScript script =
        new StarsectorBootstrapRetryScript(
            () -> {
              attempts.incrementAndGet();
              return false;
            },
            () -> now[0],
            () -> false);

    now[0] = (long) (StarsectorBootstrapRetryScript.POLL_INTERVAL_SECONDS * 1_000_000_000f) * 10L;
    script.advance(3600f);

    assertEquals(0, attempts.get());
  }
}
