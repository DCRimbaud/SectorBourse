/*
 * 职责：从已提交 fill portfolio 快照提供只读 clean mark、时钟和工具集合。
 * 边界：只接受已提交市场状态，不接受候选、UI 值或可执行订单价格。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.sectorbourse.contracts.account.CommittedMarkPricePort;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.MarkPriceQuoteV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 基于当前已提交市场状态的核心会话 clean-mark 投影。
 *
 * <p>该端口只读取当前状态，不复制完整成交父历史或 journal；每个报价仍校验市场对象哈希， 避免把候选、UI 值或损坏状态当作 clean mark。
 */
public final class RuntimeCommittedMarkPricePort implements CommittedMarkPricePort {
  private final MutationBarrierV1 mutationBarrier;
  private final Supplier<Map<String, FillStagedCommitMarketStateV1>> currentMarketsSupplier;

  /**
   * 创建只读 mark-price 端口。
   *
   * @param mutationBarrier 精确 runtime 变更屏障
   * @param currentMarketsSupplier 只含当前已提交市场状态的来源
   */
  public RuntimeCommittedMarkPricePort(
      MutationBarrierV1 mutationBarrier,
      Supplier<Map<String, FillStagedCommitMarketStateV1>> currentMarketsSupplier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.currentMarketsSupplier =
        Objects.requireNonNull(currentMarketsSupplier, "currentMarketsSupplier");
  }

  /** 返回指定工具当前已提交 clean mark。 */
  @Override
  public Optional<MarkPriceQuoteV1> mark(String instrumentId) {
    String checkedInstrument = requireInstrumentId(instrumentId);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 state = currentMarketsSupplier.get().get(checkedInstrument);
      if (state == null) {
        return Optional.empty();
      }
      return Optional.of(quote(checkedInstrument, state));
    } finally {
      lease.close();
    }
  }

  /** 返回当前已提交市场时钟。 */
  @Override
  public boolean supportsInstrument(String instrumentId) {
    String checkedInstrument = requireInstrumentId(instrumentId);
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return currentMarketsSupplier.get().containsKey(checkedInstrument);
    } finally {
      lease.close();
    }
  }

  /** 返回全部已配置工具。 */
  @Override
  public Optional<CommittedMarketClockV1> clock() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      List<MarkPriceQuoteV1> quotes = new ArrayList<MarkPriceQuoteV1>();
      for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
          currentMarketsSupplier.get().entrySet()) {
        quotes.add(quote(entry.getKey(), entry.getValue()));
      }
      return quotes.isEmpty()
          ? Optional.<CommittedMarketClockV1>empty()
          : Optional.of(new CommittedMarketClockV1(quotes));
    } finally {
      lease.close();
    }
  }

  /** 返回 runtime 共享变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  private static String requireInstrumentId(String value) {
    Objects.requireNonNull(value, "instrumentId");
    String normalized = value.trim();
    if (normalized.isEmpty() || normalized.length() > 128) {
      throw new IllegalArgumentException("instrumentId must be a visible non-empty identifier");
    }
    return normalized;
  }

  private static MarkPriceQuoteV1 quote(String instrumentId, FillStagedCommitMarketStateV1 state) {
    validateCommittedState(instrumentId, state);
    return new MarkPriceQuoteV1(
        state.snapshot().schemaVersion(),
        state.snapshot().canonicalEncodingVersion(),
        state.snapshot().instrumentId(),
        state.snapshot().cleanMark(),
        state.snapshot().tick(),
        state.snapshot().dayId(),
        state.snapshot().stateVersion(),
        state.snapshot().snapshotHash(),
        state.dayState().liquidityDayStateHash(),
        state.impactState().impactStateHash());
  }

  /** 要求当前状态的对象哈希和跨字段身份一致。 */
  private static void validateCommittedState(
      String instrumentId, FillStagedCommitMarketStateV1 state) {
    requireHash(MarketObjectHashVerifier.verifyLiquiditySnapshot(state.snapshot()));
    requireHash(MarketObjectHashVerifier.verifyLiquidityDayState(state.dayState()));
    requireHash(MarketObjectHashVerifier.verifyImpactState(state.impactState()));
    if (!instrumentId.equals(state.snapshot().instrumentId())
        || !instrumentId.equals(state.dayState().instrumentId())
        || !instrumentId.equals(state.impactState().instrumentId())
        || state.snapshot().dayId() != state.dayState().dayId()
        || !state.snapshot().generationId().equals(state.dayState().generationId())
        || !state.snapshot().impactStateHash().equals(state.impactState().impactStateHash())
        || state.snapshot().impactStateVersion() != state.impactState().stateVersion()) {
      throw new IllegalStateException("committed mark state is inconsistent");
    }
  }

  /** 要求一次对象本地哈希匹配。 */
  private static void requireHash(
      MarketObjectHashVerifier.MarketObjectHashVerificationResultV1 result) {
    if (result.status() != OfflineMarketVerificationStatusV1.MATCH) {
      throw new IllegalStateException("committed mark object hash mismatch");
    }
  }
}
