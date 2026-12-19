/*
 * 测试职责：桥接包内 fill 适配器与包外故障测试。
 * 边界：仅测试源集编译；生产调用方必须使用公开 runtime façade。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillStagedAttributionPort;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedJournalPort;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/**
 * 仅测试使用的桥，用于驱动包内内存 fill 适配器。
 *
 * <p>本源码只编译进测试源集；生产调用方必须改用 {@link InMemoryFillStagedCommitRuntime}。
 */
public final class InMemoryFillStagedCommitTestSupport {
  /** 基于给定 owner 的 staged ledger 端口。 */
  public final InMemoryLedgerStaging ledgerPort;

  /** 被测市场状态端口。 */
  public final FillStagedMarketStatePort market;

  /** 被测归因端口。 */
  public final FillStagedAttributionPort attribution;

  /** 被测 journal 端口。 */
  public final FillStagedJournalPort journal;

  private final InMemoryFillStagedAttribution attributionImpl;
  private final InMemoryFillStagedJournal journalImpl;

  /**
   * 为测试创建包内适配器。
   *
   * @param ledger ledger owner 端口
   * @param generationId 当前存档 generation
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 精确共享屏障
   */
  public InMemoryFillStagedCommitTestSupport(
      InMemoryLedgerService ledger,
      GenerationId generationId,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier) {
    Objects.requireNonNull(ledger, "ledger");
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.ledgerPort = new InMemoryLedgerStaging(ledger, generationId, mutationBarrier);
    this.market =
        new InMemoryFillStagedMarketState(
            initialState, mutationBarrier, TestMarketPriceTransitionPortV1.INSTANCE);
    this.attributionImpl = new InMemoryFillStagedAttribution(mutationBarrier);
    this.attribution = attributionImpl;
    this.journalImpl = new InMemoryFillStagedJournal(mutationBarrier);
    this.journal = journalImpl;
  }

  /**
   * 捕获完整归因索引。
   *
   * @return 不可变快照
   */
  public InMemoryFillStagedAdapterSnapshot.AttributionState attributionState() {
    return InMemoryFillStagedAdapterSnapshot.attribution(attributionImpl);
  }

  /**
   * 捕获全部 journal 索引。
   *
   * @return 不可变快照
   */
  public InMemoryFillStagedAdapterSnapshot.JournalState journalState() {
    return InMemoryFillStagedAdapterSnapshot.journal(journalImpl);
  }
}
