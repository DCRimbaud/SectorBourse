/*
 * 测试职责：在真实 JVM + Rust DLL 上验证一次性市场日切 worker 租约的认领、原生调用与 owner 归还。
 * 边界：只执行只读 market-day carry 读取，不推进 tick/day、不写存档、不启动游戏。
 * 失败语义：任一租约、原生调用、归并或归还后主线程读取失败都抛出，由性能探针非零退出。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import java.util.Optional;

/** 真实 JNI live handle worker 租约探针。 */
public final class LiveHandleLeaseProbeV1 {
  private LiveHandleLeaseProbeV1() {}

  /** 对已创建的 owner 线程 adapter 执行一次完整租约往返并验证归并后 owner 可继续使用。 */
  public static void verify(LiveRuntimeDomainAdapterV1 client) throws Exception {
    Objects.requireNonNull(client, "client");
    LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<Integer> lease =
        client.beginAsyncMarketAdvanceSession();
    Thread worker =
        new Thread(
            () ->
                lease.executeOnWorker(
                    shadow -> {
                      shadow.readMarketDayOpenCarry();
                      return Integer.valueOf(1);
                    }),
            "sxb-native-lease-probe");
    worker.start();
    worker.join(5_000L);
    if (worker.isAlive()) {
      throw new IllegalStateException("native worker lease probe did not finish");
    }
    Optional<Integer> result = client.pollAsyncMarketAdvanceOnOwnerThread(lease);
    if (!result.isPresent() || result.get().intValue() != 1) {
      throw new IllegalStateException("native worker lease did not publish its result");
    }
    // 归还后立刻由原 owner 执行同一原生读取；若 Rust Registry 未恢复 owner，这里会失败。
    client.readMarketDayOpenCarry();
  }
}
