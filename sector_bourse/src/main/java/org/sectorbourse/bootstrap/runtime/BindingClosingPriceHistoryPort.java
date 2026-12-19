/*
 * 职责：为终止服务提供可延迟绑定到 Rust 权威认证收盘历史的只读端口。
 * 输入/输出：输入为同一 runtime 屏障内的标的、截止日和窗口；输出为已提交认证历史，
 *   或在权威源尚未绑定/不可用时返回显式 PARTIAL 空历史。
 * 不变量：默认实现不得从 clean mark、最后 tick、图表或当前报价合成收盘价。
 * 线程/生命周期：绑定与读取只在战役主线程发生；读取持有 runtime mutation barrier，
 *   防止 Java 组合状态与认证源在单次操作中跨代。
 * 失败语义：未绑定时 fail closed；代理异常原样向上抛出，调用方必须进入延迟/诊断路径。
 */

package org.sectorbourse.bootstrap.runtime;

import java.util.Collections;
import java.util.Objects;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;

/** 把核心 runtime 屏障与组合根绑定的认证收盘源连接起来。 */
public final class BindingClosingPriceHistoryPort implements CommittedClosingPriceHistoryPort {
  private final MutationBarrierV1 mutationBarrier;
  private volatile CommittedClosingPriceHistoryPort delegate;

  /**
   * 创建尚未绑定权威源的 fail-closed 端口。
   *
   * @param mutationBarrier 当前核心 runtime 的精确变更屏障
   */
  public BindingClosingPriceHistoryPort(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /**
   * 绑定组合根创建的唯一认证历史源。
   *
   * @param source Rust 权威收盘历史只读适配器
   */
  public void bind(CommittedClosingPriceHistoryPort source) {
    CommittedClosingPriceHistoryPort checked = Objects.requireNonNull(source, "source");
    if (checked.mutationBarrier() != mutationBarrier) {
      throw new IllegalArgumentException(
          "closing price history source must share the core runtime mutation barrier");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      delegate = checked;
    } finally {
      lease.close();
    }
  }

  @Override
  public CommittedClosingPriceHistoryV1 history(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    if (targetWindowDays < 1) {
      throw new IllegalArgumentException("targetWindowDays must be positive");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CommittedClosingPriceHistoryPort source = delegate;
      if (source == null) {
        return new CommittedClosingPriceHistoryV1(
            instrumentId,
            throughGameDay,
            CommittedClosingPriceHistoryStatusV1.PARTIAL,
            Collections.emptyList());
      }
      return source.history(instrumentId, throughGameDay, targetWindowDays);
    } finally {
      lease.close();
    }
  }

  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }
}
