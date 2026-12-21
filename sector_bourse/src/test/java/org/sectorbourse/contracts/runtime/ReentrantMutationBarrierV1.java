// 变更屏障的公平可重入实现，用公平 ReentrantLock 保护订单所有者的临界区。
// acquire 返回单次使用的租约，close 恰好释放一个可重入持有；重复 close 抛出 IllegalStateException。
// isHeldByCurrentThread 直接委托底层锁，用于断言当前线程已持锁。

package org.sectorbourse.contracts.runtime;

import java.util.concurrent.locks.ReentrantLock;

/** {@link MutationBarrierV1} 的公平可重入实现。 */
public final class ReentrantMutationBarrierV1 implements MutationBarrierV1 {
  private final ReentrantLock lock = new ReentrantLock(true);

  /** 创建一个独立的屏障。 */
  public ReentrantMutationBarrierV1() {}

  /** {@inheritDoc} */
  @Override
  public Lease acquire() {
    lock.lock();
    return new LeaseImpl();
  }

  /** {@inheritDoc} */
  @Override
  public boolean isHeldByCurrentThread() {
    return lock.isHeldByCurrentThread();
  }

  /** 单次使用的租约，恰好释放一个可重入持有。 */
  private final class LeaseImpl implements Lease {
    private boolean released;

    /** {@inheritDoc} */
    @Override
    public void close() {
      if (released) {
        throw new IllegalStateException("mutation barrier lease already released");
      }
      released = true;
      lock.unlock();
    }
  }
}
