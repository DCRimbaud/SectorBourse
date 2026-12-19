// 验证共享变更屏障的可重入租约语义与跨线程互斥。
// 不变量：同线程可重入获取且内层释放不丢失外层持有；其他线程在持有者释放前不得进入临界区。
// 失败时检查租约关闭的计数逻辑与获取路径是否引入了提前放行或丢失所有权的问题。

package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** 针对共享变更屏障的重入与跨线程互斥测试。 */
class MutationBarrierV1Test {
  @Test
  void leaseIsReentrantAndReportsCurrentThreadOwnership() throws Exception {
    MutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    assertFalse(barrier.isHeldByCurrentThread());

    MutationBarrierV1.Lease outer = barrier.acquire();
    try {
      assertTrue(barrier.isHeldByCurrentThread());
      MutationBarrierV1.Lease inner = barrier.acquire();
      try {
        assertTrue(barrier.isHeldByCurrentThread());
      } finally {
        inner.close();
      }
      assertTrue(barrier.isHeldByCurrentThread());
    } finally {
      outer.close();
    }
    assertFalse(barrier.isHeldByCurrentThread());
  }

  @Test
  void acquireSerializesDifferentThreads() throws Exception {
    MutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    CountDownLatch holderReady = new CountDownLatch(1);
    CountDownLatch releaseHolder = new CountDownLatch(1);
    AtomicBoolean secondEntered = new AtomicBoolean();
    Thread holder =
        new Thread(
            () -> {
              MutationBarrierV1.Lease lease = barrier.acquire();
              try {
                holderReady.countDown();
                releaseHolder.await();
              } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
              } finally {
                lease.close();
              }
            });
    holder.start();
    assertTrue(holderReady.await(5L, TimeUnit.SECONDS));
    Thread contender =
        new Thread(
            () -> {
              MutationBarrierV1.Lease lease = barrier.acquire();
              try {
                secondEntered.set(true);
              } finally {
                lease.close();
              }
            });
    contender.start();
    Thread.sleep(100L);
    assertFalse(secondEntered.get());
    releaseHolder.countDown();
    contender.join(5000L);
    holder.join(5000L);
    assertTrue(secondEntered.get());
  }
}
