/*
 * 测试职责：验证延迟引导重试由真实单调时钟节流，不受游戏时间倍速影响。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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

  @Test
  void hostGateDoesNotConsumeBootstrapAttemptsDuringNewGamePrePlay() {
    AtomicInteger attempts = new AtomicInteger();
    long[] now = {0L};
    boolean[] eligible = {false};
    StarsectorBootstrapRetryScript script =
        new StarsectorBootstrapRetryScript(
            () -> {
              attempts.incrementAndGet();
              return false;
            },
            () -> now[0],
            () -> true,
            () -> eligible[0]);
    long interval = (long) (StarsectorBootstrapRetryScript.POLL_INTERVAL_SECONDS * 1_000_000_000f);

    // 模拟长达 240 个重试周期的 TITLE 预演；门禁关闭既不能调用回调，也不能耗尽有限额度。
    for (int index = 0; index < StarsectorBootstrapRetryScript.MAX_ATTEMPTS * 2; index++) {
      now[0] += interval;
      script.advance(2.5f);
    }
    assertFalse(script.isDone());
    assertEquals(0, attempts.get());

    eligible[0] = true;
    script.advance(0.1f);
    assertEquals(1, attempts.get());
  }
}
