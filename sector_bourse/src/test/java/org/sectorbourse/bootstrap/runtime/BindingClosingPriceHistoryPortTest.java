/*
 * 测试职责：验证核心终止端口在认证源未绑定或绑定后不会回退当前价格。
 * 边界：只使用内存值对象和显式屏障，不访问游戏、存档、Rust DLL 或 UI。
 */

package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceSnapshotV1;

class BindingClosingPriceHistoryPortTest {
  private static final String HASH = repeat('a');

  @Test
  void unboundHistoryIsExplicitlyEmptyAndNeverSynthesized() {
    MutationBarrierV1 barrier = new TestBarrier();
    BindingClosingPriceHistoryPort port = new BindingClosingPriceHistoryPort(barrier);

    CommittedClosingPriceHistoryV1 history = port.history("equity:a", 10L, 1);

    assertEquals(CommittedClosingPriceHistoryStatusV1.PARTIAL, history.status());
    assertTrue(history.samples().isEmpty());
    assertSame(barrier, port.mutationBarrier());
  }

  @Test
  void boundAuthoritativeHistoryIsReturnedUnchangedInsideTheRuntimeBarrier() {
    TestBarrier barrier = new TestBarrier();
    BindingClosingPriceHistoryPort port = new BindingClosingPriceHistoryPort(barrier);
    CommittedClosingPriceHistoryV1 authoritative =
        new CommittedClosingPriceHistoryV1(
            "equity:a",
            10L,
            CommittedClosingPriceHistoryStatusV1.COMPLETE,
            Arrays.asList(
                new CommittedClosingPriceSnapshotV1(
                    "official-close-10",
                    "equity:a",
                    10L,
                    Price.ofRaw(100_000L),
                    9L,
                    9L,
                    HASH,
                    true)));
    port.bind(new FixedHistoryPort(authoritative, barrier));

    CommittedClosingPriceHistoryV1 history = port.history("equity:a", 10L, 1);

    assertSame(authoritative, history);
    assertEquals(2, barrier.acquireCount.get());
    assertEquals(2, barrier.closeCount.get());
  }

  @Test
  void rejectsAuthoritativeHistoryFromAnotherRuntimeBarrier() {
    TestBarrier barrier = new TestBarrier();
    TestBarrier foreignBarrier = new TestBarrier();
    BindingClosingPriceHistoryPort port = new BindingClosingPriceHistoryPort(barrier);
    CommittedClosingPriceHistoryV1 authoritative =
        new CommittedClosingPriceHistoryV1(
            "equity:a", 10L, CommittedClosingPriceHistoryStatusV1.COMPLETE, Arrays.asList());

    assertThrows(
        IllegalArgumentException.class,
        () -> port.bind(new FixedHistoryPort(authoritative, foreignBarrier)));
    assertEquals(0, barrier.acquireCount.get());
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private static final class FixedHistoryPort implements CommittedClosingPriceHistoryPort {
    private final CommittedClosingPriceHistoryV1 authoritative;
    private final MutationBarrierV1 barrier;

    private FixedHistoryPort(
        CommittedClosingPriceHistoryV1 authoritative, MutationBarrierV1 barrier) {
      this.authoritative = authoritative;
      this.barrier = barrier;
    }

    @Override
    public CommittedClosingPriceHistoryV1 history(
        String instrumentId, long throughGameDay, int targetWindowDays) {
      assertEquals("equity:a", instrumentId);
      assertEquals(10L, throughGameDay);
      assertEquals(1, targetWindowDays);
      return authoritative;
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class TestBarrier implements MutationBarrierV1 {
    private final AtomicInteger acquireCount = new AtomicInteger();
    private final AtomicInteger closeCount = new AtomicInteger();
    private volatile boolean held;

    @Override
    public Lease acquire() {
      acquireCount.incrementAndGet();
      held = true;
      return new Lease() {
        private boolean closed;

        @Override
        public void close() {
          if (!closed) {
            closed = true;
            held = false;
            closeCount.incrementAndGet();
          }
        }
      };
    }

    @Override
    public boolean isHeldByCurrentThread() {
      return held;
    }
  }
}
