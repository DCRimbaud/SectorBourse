// 进程本地可重入变更屏障，串行化同一聚合多所有者的逻辑变更租约。
// acquire() 返回必须由获取线程关闭的可重入租约，持有者可重入而不死锁；isHeldByCurrentThread() 判定当前线程持有状态。
// 仅提供进程内线程间串行化，不保证持久化事务或进程被杀后的一致性。

package org.sectorbourse.contracts.runtime;

/**
 * 针对逻辑多所有者变更的可重入进程本地屏障。
 *
 * <p>参与同一聚合的所有读取者和写入者必须共享同一个屏障 实例。该屏障在线程间串行化租约，并允许当前租约持有者 重入而不发生死锁。它不提供持久化事务或进程被杀的保证。
 */
public interface MutationBarrierV1 {
  /**
   * 获取一个可重入租约。
   *
   * @return 租约，必须由获取它的线程关闭
   */
  Lease acquire();

  /**
   * 测试当前线程是否持有至少一个租约。
   *
   * @return 当前线程持有该屏障时为 {@code true}
   */
  boolean isHeldByCurrentThread();

  /** 由 {@link MutationBarrierV1#acquire()} 返回的可重入租约。 */
  interface Lease extends AutoCloseable {
    /** 释放一个租约层级。 */
    @Override
    void close();
  }
}
