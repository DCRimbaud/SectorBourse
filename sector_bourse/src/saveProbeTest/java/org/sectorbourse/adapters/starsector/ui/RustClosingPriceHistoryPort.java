/*
 * 职责：把活动 Rust authority 的 ABI33 官方收盘认证历史映射为终止服务只读端口。
 * 输入/输出：输入为标的、截止游戏日和目标窗口；输出为已认证快照、明确缺口状态或空历史。
 * 不变量：只读取 Rust 认证记录；不得回退 clean mark、最后 tick、商品日线或当前报价。
 * 失败语义：没有 Rust 会话时返回 PARTIAL 空历史；ABI 格式/围栏错误向上抛出并阻断结算。
 * 线程/生命周期：读取发生在战役主线程；适配器不持有 native handle，只借用当前会话。
 */

package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceSnapshotV1;

/** 从当前 Rust live authority 读取认证官方收盘历史。 */
public final class RustClosingPriceHistoryPort implements CommittedClosingPriceHistoryPort {
  private final TradingSessionProvider sessionProvider;
  private final MutationBarrierV1 mutationBarrier;

  /**
   * 创建只读适配器。
   *
   * @param sessionProvider 当前交易会话来源
   * @param mutationBarrier 核心 runtime 变更屏障
   */
  public RustClosingPriceHistoryPort(
      TradingSessionProvider sessionProvider, MutationBarrierV1 mutationBarrier) {
    this.sessionProvider = Objects.requireNonNull(sessionProvider, "sessionProvider");
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  @Override
  public CommittedClosingPriceHistoryV1 history(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    if (targetWindowDays < 1) {
      throw new IllegalArgumentException("targetWindowDays must be positive");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      OptionalSession source = activeRustSession();
      if (!source.present) {
        return new CommittedClosingPriceHistoryV1(
            instrumentId,
            throughGameDay,
            CommittedClosingPriceHistoryStatusV1.PARTIAL,
            java.util.Collections.<CommittedClosingPriceSnapshotV1>emptyList());
      }
      LiveRuntimeDomainAdapterV1.OfficialCloseHistoryViewV1 view =
          source.session.officialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
      List<CommittedClosingPriceSnapshotV1> samples = new ArrayList<>(view.snapshots().size());
      for (LiveRuntimeDomainAdapterV1.OfficialCloseSnapshotViewV1 snapshot : view.snapshots()) {
        samples.add(
            new CommittedClosingPriceSnapshotV1(
                snapshot.snapshotId(),
                view.instrumentId(),
                snapshot.gameDay(),
                snapshot.officialClose(),
                snapshot.capturedTick(),
                snapshot.sourceStateVersion(),
                snapshot.sourceHash(),
                true));
      }
      return new CommittedClosingPriceHistoryV1(
          instrumentId, throughGameDay, status(samples, targetWindowDays), samples);
    } finally {
      lease.close();
    }
  }

  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private OptionalSession activeRustSession() {
    java.util.Optional<? extends TradingRuntimeSessionV1> value = sessionProvider.read();
    if (!value.isPresent() || !(value.get() instanceof RustTradingRuntimeSessionV1)) {
      return OptionalSession.EMPTY;
    }
    RustTradingRuntimeSessionV1 session = (RustTradingRuntimeSessionV1) value.get();
    if (!(session.cashSession() instanceof RustAuthoritativeCashSessionV1)) {
      return OptionalSession.EMPTY;
    }
    return new OptionalSession(true, (RustAuthoritativeCashSessionV1) session.cashSession());
  }

  private static CommittedClosingPriceHistoryStatusV1 status(
      List<CommittedClosingPriceSnapshotV1> samples, int targetWindowDays) {
    // 新鲜度由终止策略按当前游戏日判断。
    // 本适配器不得把已认证但过期的窗口改标为缺口，也不得合成更新的样本。
    for (int index = 1; index < samples.size(); index++) {
      long previous = samples.get(index - 1).gameDay();
      long current = samples.get(index).gameDay();
      if (current <= previous || current - previous != 1L) {
        return CommittedClosingPriceHistoryStatusV1.GAPPED;
      }
    }
    if (samples.size() < targetWindowDays) {
      return CommittedClosingPriceHistoryStatusV1.PARTIAL;
    }
    return CommittedClosingPriceHistoryStatusV1.COMPLETE;
  }

  private static final class OptionalSession {
    private static final OptionalSession EMPTY = new OptionalSession(false, null);

    private final boolean present;
    private final RustAuthoritativeCashSessionV1 session;

    private OptionalSession(boolean present, RustAuthoritativeCashSessionV1 session) {
      this.present = present;
      this.session = session;
    }
  }
}
