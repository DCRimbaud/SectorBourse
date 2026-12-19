/*
 * 文件职责：为单个市场 lane 组装内存 fill 候选、提交和已提交读模型。
 * 关键输入输出：订单驱动的 FillStagedCommitContext 输入；已提交 fill record/result 和只读快照输出。
 * 不变量：候选在最终发布前保持私有；恢复只安装已通过市场、journal、归因和 ledger 闭包校验的状态。
 * 失败边界：发布失败由协调器回滚；本层不提供 Save 或进程终止恢复。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.application.execution.fill.FillStagedCommitCoordinator;
import org.sectorbourse.application.execution.fill.FillStagedCommitRecordFactoryV1;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchiveMatchV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchivePortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitClosureValidatorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeFillHistoryArchiveV1;
import org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;

/**
 * 受支持内存 fill runtime 的公开组装与提交 façade。
 *
 * <p>底层 market、attribution 和 journal 适配器是包内组装细节。调用方只能通过本 façade 提交 context 并检查已提交读视图，无法直接接触候选生命周期。本
 * façade 仅存在于进程内，不提供 Save 或进程终止恢复。
 */
public final class InMemoryFillStagedCommitRuntime implements FillStagedCommitExecutionPortV1 {
  private final LedgerAtomicStagingPort ledger;
  private final InMemoryFillStagedMarketState market;
  private final InMemoryFillStagedAttribution attribution;
  private final InMemoryFillStagedJournal journal;
  private final FillStagedCommitCoordinator coordinator;
  private final MutationBarrierV1 mutationBarrier;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition;
  private FillStagedCommitMarketStateV1 originalInitialMarketState;
  private RuntimeFillHistoryArchiveV1 archivedRecords;
  private String removedPrefixDigest;
  private List<CommittedPriceSampleV1> displayHistory = Collections.emptyList();

  /**
   * 使用显式共享的聚合屏障创建一个 runtime。
   *
   * @param ledger 外部 bootstrap 配置的分阶段 ledger 端口
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部 runtime 参与者共享的屏障
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 屏障不是 ledger 的精确屏障实例时抛出
   */
  public InMemoryFillStagedCommitRuntime(
      LedgerAtomicStagingPort ledger,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier) {
    this(ledger, initialState, mutationBarrier, null, null, null);
  }

  /**
   * 创建带可选测试故障注入的 runtime。
   *
   * @param ledger 外部 bootstrap 配置的分阶段 ledger 端口
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部 runtime 参与者共享的屏障
   * @param faultInjector 聚焦失败测试使用的可选故障注入器
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 屏障不是 ledger 的精确屏障实例时抛出
   */
  public InMemoryFillStagedCommitRuntime(
      LedgerAtomicStagingPort ledger,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier,
      org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1 faultInjector) {
    this(ledger, initialState, mutationBarrier, faultInjector, null, null);
  }

  /**
   * 使用已提交 impact 策略和可选测试故障注入创建 runtime。
   *
   * @param ledger 分阶段 atomic ledger 端口
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部 runtime 参与者共享的屏障
   * @param faultInjector 可选测试故障注入器
   * @param impactTransitionPolicy 用于构造 Stage 3 成交的已提交 impact 策略
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   */
  public InMemoryFillStagedCommitRuntime(
      LedgerAtomicStagingPort ledger,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier,
      org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1 faultInjector,
      FillImpactTransitionPolicyV1 impactTransitionPolicy) {
    this(ledger, initialState, mutationBarrier, faultInjector, impactTransitionPolicy, null);
  }

  /**
   * 使用已提交 lot 证据创建支持 Stage 3 的 runtime。
   *
   * @param ledger 分阶段 atomic ledger 端口
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部 runtime 参与者共享的屏障
   * @param faultInjector 可选测试故障注入器
   * @param impactTransitionPolicy 用于构造 Stage 3 成交的已提交 impact 策略
   * @param positionLots 用于校验 Stage 3 证据的已提交 lot owner
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   */
  public InMemoryFillStagedCommitRuntime(
      LedgerAtomicStagingPort ledger,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier,
      org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1 faultInjector,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      PositionLotStorePort positionLots) {
    this(
        ledger,
        initialState,
        mutationBarrier,
        faultInjector,
        impactTransitionPolicy,
        positionLots,
        null);
  }

  /**
   * 使用共享生命周期 authority 创建支持 Stage 3 的 runtime。
   *
   * @param ledger 分阶段 atomic ledger 端口
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部 runtime 参与者共享的屏障
   * @param faultInjector 可选测试故障注入器
   * @param impactTransitionPolicy 用于构造 Stage 3 成交的已提交 impact 策略
   * @param positionLots 用于校验 Stage 3 证据的已提交 lot owner
   * @param stage3Authority 与现金订单生命周期共享的 bootstrap authority
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   */
  public InMemoryFillStagedCommitRuntime(
      LedgerAtomicStagingPort ledger,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier,
      org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1 faultInjector,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority) {
    this(
        ledger,
        initialState,
        mutationBarrier,
        faultInjector,
        impactTransitionPolicy,
        positionLots,
        stage3Authority,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 使用共享生命周期 authority 和显式市场价格转移端口创建 runtime。
   *
   * @param ledger 分阶段 atomic ledger 端口
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部 runtime 参与者共享的屏障
   * @param faultInjector 可选测试故障注入器
   * @param impactTransitionPolicy 用于构造 Stage 3 成交的已提交 impact 策略
   * @param positionLots 用于校验 Stage 3 证据的已提交 lot owner
   * @param stage3Authority 与现金订单生命周期共享的 bootstrap authority
   * @param priceTransition Rust 单源市场价格转移端口
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   */
  public InMemoryFillStagedCommitRuntime(
      LedgerAtomicStagingPort ledger,
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier,
      org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1 faultInjector,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.impactTransitionPolicy = impactTransitionPolicy;
    this.priceTransition = Objects.requireNonNull(priceTransition, "priceTransition");
    this.originalInitialMarketState = Objects.requireNonNull(initialState, "initialState");
    this.archivedRecords = RuntimeFillHistoryArchiveV1.empty();
    this.market =
        new InMemoryFillStagedMarketState(
            this.originalInitialMarketState, mutationBarrier, this.priceTransition);
    this.attribution = new InMemoryFillStagedAttribution(mutationBarrier);
    this.journal = new InMemoryFillStagedJournal(mutationBarrier);
    this.coordinator =
        new FillStagedCommitCoordinator(
            ledger,
            market,
            attribution,
            journal,
            positionLots,
            stage3Authority,
            faultInjector,
            archivePort(),
            mutationBarrier);
  }

  /** 创建读取当前运行时归档字段的只读查询端口。 */
  private FillStagedCommitArchivePortV1 archivePort() {
    return new FillStagedCommitArchivePortV1() {
      @Override
      public MutationBarrierV1 mutationBarrier() {
        return mutationBarrier;
      }

      @Override
      public boolean hasAnyIdentity(
          String journalIdempotencyKey, String fillId, String ledgerTransactionId) {
        return archivedRecords.hasAnyIdentity(journalIdempotencyKey, fillId, ledgerTransactionId);
      }

      @Override
      public FillStagedCommitArchiveMatchV1 classify(FillStagedCommitRecordV1 candidate) {
        return archivedRecords.classify(candidate);
      }
    };
  }

  /**
   * 通过协调器执行一次 staged fill commit。
   *
   * @param context 不可变成交上下文
   * @return committed、replay、recovery-required 或 rejected 结果
   */
  public FillStagedCommitResultV1 commit(FillStagedCommitContextV1 context) {
    return coordinator.commit(context);
  }

  /** 执行一次 fenced fill commit。 */
  @Override
  public FillStagedCommitResultV1 commit(
      FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant) {
    return coordinator.commit(context, participant);
  }

  /** 消耗 Stage 3 permit 并执行提交。 */
  @Override
  public FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 permit) {
    return coordinator.commitStage3(permit);
  }

  /**
   * 返回当前已提交市场状态组合。
   *
   * @return 可选当前组合状态
   */
  public Optional<FillStagedCommitMarketStateV1> currentMarketState() {
    return market.current();
  }

  /**
   * 将 fill 已关闭的 tick 推进到下一个尚未处理的可执行 tick。
   *
   * @return 已推进或已处于当前 tick 的状态；日终时为空
   * @throws IllegalStateException 生成的市场状态未通过哈希或跨字段校验时抛出
   */
  public Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick() {
    Optional<FillStagedCommitMarketStateV1> advanced = market.advanceSnapshotToNextTick();
    if (advanced.isPresent()) {
      validateMarketState(advanced.get());
    }
    return advanced;
  }

  /**
   * 在不改变最后可执行报价的前提下关闭当前 lane。
   *
   * @return 闭市状态；已闭市时为空
   */
  Optional<FillStagedCommitMarketStateV1> closeDay() {
    Optional<FillStagedCommitMarketStateV1> closed = market.closeDay();
    if (closed.isPresent()) {
      validateMarketState(closed.get());
    }
    return closed;
  }

  /** 为 portfolio 协调器回滚一次仅涉及市场的已提交 tick 推进。 */
  void rollbackAdvance(FillStagedCommitMarketStateV1 advanced) {
    market.rollbackAdvance(advanced);
  }

  /** 为 portfolio 协调器回滚一次已提交闭市状态。 */
  void rollbackDayClose(FillStagedCommitMarketStateV1 closed) {
    market.rollbackDayClose(closed);
  }

  /** 为 portfolio 协调器回滚一次已提交次日开盘状态。 */
  void rollbackNextDay(FillStagedCommitMarketStateV1 opened) {
    market.rollbackNextDay(opened);
  }

  /** 为 portfolio 协调器追加一个已验证次日开盘状态。 */
  void appendNextDayState(
      FillStagedCommitMarketStateV1 expectedCurrent, FillStagedCommitMarketStateV1 nextDay) {
    market.appendNextDayState(expectedCurrent, nextDay);
  }

  /**
   * 捕获完整已提交市场历史与 journal 记录集合。
   *
   * @return 不可变直接 fill-owner 快照
   * @throws IllegalStateException 策略不可用或组件仍持有已准备候选时抛出
   */
  public RuntimeFillSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (impactTransitionPolicy == null) {
        throw new IllegalStateException("fill runtime impact policy is unavailable");
      }
      List<FillStagedCommitMarketStateV1> history = market.captureHistory();
      if (!archivedRecords.isEmpty() || !originalInitialMarketState.equals(history.get(0))) {
        throw new IllegalStateException(
            "sealed fill runtime has an archived prefix; captureSealedSnapshot is required");
      }
      for (FillStagedCommitMarketStateV1 state : history) {
        validateMarketState(state);
      }
      return new RuntimeFillSnapshotV1(history, journal.captureRecords(), impactTransitionPolicy);
    } finally {
      lease.close();
    }
  }

  /**
   * 捕获不丢弃已归档前缀的 sealed 分区；新 runtime 返回未裁剪分区。
   *
   * @return 与当前 runtime 证据一致的不可变有界分区
   */
  public RuntimeFillSealedSnapshotV1 captureSealedSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (impactTransitionPolicy == null) {
        throw new IllegalStateException("fill runtime impact policy is unavailable");
      }
      List<FillStagedCommitMarketStateV1> history = market.captureHistory();
      for (FillStagedCommitMarketStateV1 state : history) {
        validateMarketState(state);
      }
      List<FillStagedCommitRecordV1> records = journal.captureRecords();
      List<CommittedPriceSampleV1> effectiveDisplay = mergeDisplayHistory(displayHistory, history);
      if (removedPrefixDigest == null) {
        RuntimeFillSnapshotV1 full =
            new RuntimeFillSnapshotV1(history, records, impactTransitionPolicy);
        return RuntimeFillSealedSnapshotV1.fromFull(full, history.size());
      }
      Optional<FillStagedCommitMarketStateV1> windowBase =
          history.get(0).equals(originalInitialMarketState)
              ? Optional.<FillStagedCommitMarketStateV1>empty()
              : Optional.of(history.get(0));
      return RuntimeFillSealedSnapshotV1.restore(
          RuntimeFillSealedSnapshotV1.SCHEMA_VERSION,
          originalInitialMarketState,
          windowBase,
          new ArrayList<FillStagedCommitMarketStateV1>(history.subList(1, history.size())),
          records,
          archivedRecords,
          removedPrefixDigest,
          effectiveDisplay,
          impactTransitionPolicy);
    } finally {
      lease.close();
    }
  }

  /** 只捕获当前 lane 最近有界市场状态，不构造成交 journal 或完整根快照。 */
  public List<FillStagedCommitMarketStateV1> captureRecentMarketHistory(int maximum) {
    return market.captureHistory(maximum);
  }

  /**
   * 返回包含已归档前缀尾部与当前近期状态的有界展示价格历史。
   *
   * <p>展示样本只用于图表和收益投影，不参与成交或持仓闭包；合并后按时间非递减，同一 tick 的多个 committed 状态保持原顺序。
   */
  public List<CommittedPriceSampleV1> captureDisplayHistory(int maximum) {
    if (maximum < 1 || maximum > RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES) {
      throw new IllegalArgumentException("maximum display history budget is invalid");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      List<CommittedPriceSampleV1> merged =
          mergeDisplayHistory(displayHistory, market.captureHistory());
      int from = Math.max(0, merged.size() - maximum);
      return Collections.unmodifiableList(
          new ArrayList<CommittedPriceSampleV1>(merged.subList(from, merged.size())));
    } finally {
      lease.close();
    }
  }

  /** 返回底层共享变更屏障。 */
  @Override
  public Optional<FillImpactTransitionPolicyV1> impactTransitionPolicy() {
    return Optional.ofNullable(impactTransitionPolicy);
  }

  /** 返回本成交 runtime 注入的 Rust 确定性市场转移端口。 */
  @Override
  public FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
    return priceTransition;
  }

  /**
   * 查找一条已提交归因记录。
   *
   * @param recordId 稳定归因身份
   * @return 可选已提交记录
   */
  public Optional<FillParticipantImpactRecordV1> findAttribution(String recordId) {
    return attribution.find(recordId);
  }

  /**
   * 按 key 查找一条已提交 journal entry。
   *
   * @param journalIdempotencyKey 稳定 journal key
   * @return 可选已提交 journal entry
   */
  public Optional<FillJournalEntryV1> findJournalEntry(String journalIdempotencyKey) {
    return journal.findByKey(journalIdempotencyKey);
  }

  /**
   * 按 journal key 查找一条已提交成交记录。
   *
   * @param journalIdempotencyKey 稳定 journal key
   * @return 可选已提交成交记录
   */
  public Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
    return journal.findRecord(journalIdempotencyKey);
  }

  /**
   * 按 fill 身份查找一条已提交成交记录。
   *
   * @param fillId 稳定 fill 身份
   * @return 可选已提交记录
   */
  public Optional<FillStagedCommitRecordV1> findRecordByFillId(String fillId) {
    Optional<FillJournalEntryV1> entry = journal.findByFillId(fillId);
    return entry.isPresent()
        ? journal.findRecord(entry.get().journalIdempotencyKey())
        : Optional.<FillStagedCommitRecordV1>empty();
  }

  /** 按账户捕获有界已提交记录，不构造完整 market/fill 父快照。 */
  public List<FillStagedCommitRecordV1> captureRecordsForAccount(String accountId, int maximum) {
    return journal.captureRecordsForAccount(accountId, maximum);
  }

  /** 返回当前运行时携带的旧前缀封条归档。 */
  public RuntimeFillHistoryArchiveV1 archivedRecords() {
    return archivedRecords;
  }

  /** 按 journal 幂等键查询归档封条。 */
  public Optional<RuntimeFillRecordSealV1> findArchivedRecord(String journalKey) {
    return archivedRecords.findByJournalKey(journalKey);
  }

  /** 按 fill 身份查询归档封条。 */
  public Optional<RuntimeFillRecordSealV1> findArchivedRecordByFillId(String fillId) {
    return archivedRecords.findByFillId(fillId);
  }

  /**
   * 按 owner 与身份查找一条已提交 ledger transaction。
   *
   * @param accountId 稳定账户身份
   * @param transactionId 稳定 transaction 身份
   * @return 可选已提交 ledger transaction
   */
  public Optional<LedgerTransaction> findCommittedTransaction(
      String accountId, String transactionId) {
    return ledger.findCommittedTransaction(accountId, transactionId);
  }

  /** 判断指定 account 的 ledger 写入是否可用。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /**
   * 从一份不可变直接快照恢复完整 fill runtime。
   *
   * <p>只有市场历史、记录闭包、ledger transaction、journal 索引和归因索引全部通过校验后， runtime 才返回给调用方。调用方必须提供将持有恢复 runtime
   * 的同一 ledger owner 与屏障。
   *
   * @param ledger 外层 runtime 持有的分阶段 ledger 端口
   * @param snapshot 不可变 fill-owner 快照
   * @param mutationBarrier 精确共享聚合屏障
   * @param positionLots 可选 Stage 3 持仓 owner
   * @param stage3Authority 可选共享 Stage 3 authority
   * @return 完整恢复的 runtime
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 快照闭包或 ledger 证据失败时抛出
   */
  public static InMemoryFillStagedCommitRuntime restoreSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority) {
    return restoreSnapshot(
        ledger,
        snapshot,
        mutationBarrier,
        positionLots,
        stage3Authority,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 从一份不可变直接快照恢复完整 fill runtime，并注入市场价格转移端口。
   *
   * @param ledger 外层 runtime 持有的分阶段 ledger 端口
   * @param snapshot 不可变 fill-owner 快照
   * @param mutationBarrier 精确共享聚合屏障
   * @param positionLots 可选 Stage 3 持仓 owner
   * @param stage3Authority 可选共享 Stage 3 authority
   * @param priceTransition Rust 单源市场价格转移端口
   * @return 完整恢复的 runtime
   */
  public static InMemoryFillStagedCommitRuntime restoreSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    Objects.requireNonNull(snapshot, "snapshot");
    if (snapshot.marketHistory().isEmpty()) {
      throw new IllegalArgumentException("fill snapshot has no market history");
    }
    for (FillStagedCommitMarketStateV1 state : snapshot.marketHistory()) {
      validateMarketState(state);
    }
    InMemoryFillStagedCommitRuntime runtime =
        new InMemoryFillStagedCommitRuntime(
            ledger,
            snapshot.marketHistory().get(0),
            mutationBarrier,
            null,
            snapshot.impactTransitionPolicy(),
            positionLots,
            stage3Authority,
            priceTransition);
    runtime.restoreSnapshotState(snapshot);
    return runtime;
  }

  /**
   * 从 sealed 分区恢复近期完整 runtime，并保留旧前缀归档与原始初始状态。
   *
   * <p>恢复后普通 {@link #captureSnapshot()} 在有归档前缀时拒绝输出，必须使用 {@link #captureSealedSnapshot()} 保持证据完整。
   */
  public static InMemoryFillStagedCommitRuntime restoreSealedSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillSealedSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority) {
    return restoreSealedSnapshot(
        ledger,
        snapshot,
        mutationBarrier,
        positionLots,
        stage3Authority,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 从 sealed 分区恢复近期完整 runtime，并保留旧前缀归档与市场价格转移端口。
   *
   * @param ledger 外层 runtime 持有的分阶段 ledger 端口
   * @param snapshot 不可变 sealed fill-owner 快照
   * @param mutationBarrier 精确共享聚合屏障
   * @param positionLots 可选 Stage 3 持仓 owner
   * @param stage3Authority 可选共享 Stage 3 authority
   * @param priceTransition Rust 单源市场价格转移端口
   * @return 完整恢复的 runtime
   */
  public static InMemoryFillStagedCommitRuntime restoreSealedSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillSealedSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    Objects.requireNonNull(snapshot, "snapshot");
    validateMarketState(snapshot.initialMarketState());
    for (FillStagedCommitMarketStateV1 state : snapshot.retainedHistory()) {
      validateMarketState(state);
    }
    InMemoryFillStagedCommitRuntime runtime =
        restoreSnapshot(
            ledger,
            snapshot.retainedSnapshot(),
            mutationBarrier,
            positionLots,
            stage3Authority,
            priceTransition);
    runtime.originalInitialMarketState = snapshot.initialMarketState();
    runtime.archivedRecords = snapshot.archivedRecords();
    runtime.removedPrefixDigest = snapshot.removedPrefixDigest();
    runtime.displayHistory = snapshot.displayHistory();
    return runtime;
  }

  /** runtime 构造完成后安装一份已完整重绑定的快照。 */
  private void restoreSnapshotState(RuntimeFillSnapshotV1 snapshot) {
    List<FillStagedCommitRecordV1> rebound = new ArrayList<FillStagedCommitRecordV1>();
    for (FillStagedCommitRecordV1 record : snapshot.records()) {
      FillStagedCommitMarketStateV1 before =
          matchingState(snapshot.marketHistory(), record.beforeMarketState());
      FillStagedCommitMarketStateV1 after =
          matchingState(snapshot.marketHistory(), record.afterMarketState());
      if (before == null || after == null) {
        throw new IllegalArgumentException("fill record references missing market history");
      }
      FillStagedCommitRecordV1 restored =
          FillStagedCommitRecordFactoryV1.restore(
              record.fillId(),
              record.accountId(),
              record.generationId(),
              before,
              after,
              record.intent(),
              record.proposal(),
              record.remainderInstruction().orElse(null),
              record.ledgerTransaction(),
              record.fee(),
              record.ledgerStagingTokenId(),
              record.attributionRecord(),
              record.journalEntry(),
              snapshot.impactTransitionPolicy(),
              record.stage3Evidence().orElse(null));
      FillStagedCommitClosureValidatorV1.validateRecordImpactTransition(restored, priceTransition);
      Optional<LedgerTransaction> ledgerTransaction =
          ledger.findCommittedTransaction(
              record.accountId(), record.ledgerTransaction().transactionId());
      if (!ledgerTransaction.isPresent()
          || !ledgerTransaction.get().equals(record.ledgerTransaction())) {
        throw new IllegalArgumentException("fill record ledger transaction is not committed");
      }
      rebound.add(restored);
    }
    market.restoreHistory(snapshot.marketHistory());
    journal.restoreRecords(rebound);
    attribution.restoreFromRecords(rebound);
    displayHistory = displaySamples(snapshot.marketHistory());
    RuntimeFillSnapshotV1 reconstructed = captureSnapshot();
    if (!snapshot.equals(reconstructed)) {
      throw new IllegalArgumentException("restored fill snapshot does not match");
    }
  }

  /** 在捕获的市场历史中查找一个相等状态。 */
  private static FillStagedCommitMarketStateV1 matchingState(
      List<FillStagedCommitMarketStateV1> history, FillStagedCommitMarketStateV1 target) {
    for (FillStagedCommitMarketStateV1 state : history) {
      if (state.equals(target)) {
        return state;
      }
    }
    return null;
  }

  private static List<CommittedPriceSampleV1> displaySamples(
      List<FillStagedCommitMarketStateV1> history) {
    int from =
        Math.max(0, history.size() - RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES);
    List<CommittedPriceSampleV1> samples =
        new ArrayList<CommittedPriceSampleV1>(history.size() - from);
    for (int index = from; index < history.size(); index++) {
      samples.add(CommittedPriceSampleV1.fromMarketState(history.get(index)));
    }
    return Collections.unmodifiableList(samples);
  }

  private static List<CommittedPriceSampleV1> mergeDisplayHistory(
      List<CommittedPriceSampleV1> persisted, List<FillStagedCommitMarketStateV1> retainedHistory) {
    return mergeDisplaySamples(persisted, displaySamples(retainedHistory));
  }

  /**
   * 合并旧展示样本与当前保留状态生成的展示样本。
   *
   * <p>两者必须共享至少一个连续后缀/前缀重叠；若当前窗口已经达到上限且整体晚于旧窗口，则旧窗口已被完整覆盖并安全淘汰。
   */
  static List<CommittedPriceSampleV1> mergeDisplaySamples(
      List<CommittedPriceSampleV1> persisted, List<CommittedPriceSampleV1> current) {
    Objects.requireNonNull(persisted, "persisted");
    Objects.requireNonNull(current, "current");
    if (current.isEmpty()
        || current.size() > RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES) {
      throw new IllegalArgumentException("current display history is invalid");
    }
    if (persisted.isEmpty()) {
      return current;
    }
    if (persisted.size() > RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES) {
      throw new IllegalArgumentException(
          "persisted display history exceeds the bounded sample limit");
    }
    int maximumOverlap = Math.min(persisted.size(), current.size());
    int overlap = 0;
    for (int candidate = maximumOverlap; candidate >= 1; candidate--) {
      boolean matches = true;
      int persistedStart = persisted.size() - candidate;
      for (int offset = 0; offset < candidate; offset++) {
        if (!persisted.get(persistedStart + offset).equals(current.get(offset))) {
          matches = false;
          break;
        }
      }
      if (matches) {
        overlap = candidate;
        break;
      }
    }
    if (overlap == 0) {
      if (current.size() == RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES
          && persisted.get(persisted.size() - 1).compareTo(current.get(0)) < 0) {
        return current;
      }
      throw new IllegalStateException(
          "display price history does not overlap the retained market state sequence");
    }
    List<CommittedPriceSampleV1> merged =
        new ArrayList<CommittedPriceSampleV1>(persisted.size() + current.size() - overlap);
    merged.addAll(persisted);
    merged.addAll(current.subList(overlap, current.size()));
    int from = Math.max(0, merged.size() - RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES);
    return Collections.unmodifiableList(
        new ArrayList<CommittedPriceSampleV1>(merged.subList(from, merged.size())));
  }

  /** 校验全部已提交市场哈希与跨对象投影。 */
  private static void validateMarketState(FillStagedCommitMarketStateV1 market) {
    requireHash(MarketObjectHashVerifier.verifyLiquiditySnapshot(market.snapshot()));
    requireHash(MarketObjectHashVerifier.verifyLiquidityDayState(market.dayState()));
    requireHash(MarketObjectHashVerifier.verifyImpactState(market.impactState()));
    if (!market.snapshot().instrumentId().equals(market.dayState().instrumentId())
        || !market.snapshot().instrumentId().equals(market.impactState().instrumentId())
        || market.snapshot().dayId() != market.dayState().dayId()
        || !market.snapshot().generationId().equals(market.dayState().generationId())
        || market.snapshot().tick() < 0L
        || market.snapshot().tick() >= market.dayState().ticksPerDay()
        || market.snapshot().tick() > market.dayState().tickCursor()
        || !market
            .snapshot()
            .tickBudget()
            .equals(market.dayState().tickBudget().get((int) market.snapshot().tick()))
        || !market.snapshot().dailyPlayerConsumed().equals(market.dayState().dailyPlayerConsumed())
        || !market.snapshot().impactStateHash().equals(market.impactState().impactStateHash())
        || market.snapshot().impactStateVersion() != market.impactState().stateVersion()
        || market.executablePrice().compareTo(market.snapshot().bid()) < 0
        || market.executablePrice().compareTo(market.snapshot().ask()) > 0) {
      throw new IllegalArgumentException("fill market state is inconsistent");
    }
  }

  /** 要求一次市场对象校验成功。 */
  private static void requireHash(
      MarketObjectHashVerifier.MarketObjectHashVerificationResultV1 result) {
    if (result.status() != MarketObjectHashVerifier.OfflineMarketVerificationStatusV1.MATCH) {
      throw new IllegalArgumentException("fill market object hash mismatch");
    }
  }

  /** 仅用于进程内聚焦测试设置的市场状态替换。 */
  void replaceMarketStateForTest(FillStagedCommitMarketStateV1 state) {
    market.replaceForTest(state);
  }
}
