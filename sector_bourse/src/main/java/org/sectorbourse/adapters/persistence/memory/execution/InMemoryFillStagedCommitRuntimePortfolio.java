/*
 * 文件职责：在共享金融聚合和一个变更屏障下管理多个工具 fill lane。
 * 关键契约：多 lane tick 推进、闭市和次日开盘必须 all-or-none，失败按逆字典序补偿。
 * 输入输出：确定性市场配置与已提交 lane 状态输入；有序、不可变 portfolio 读快照输出。
 * 失败边界：lane 时钟分歧、身份冲突或补偿失败时 fail closed，不暴露部分 lane 集合。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.application.execution.fill.RoutedFillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.account.PositionLotStorePort;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeFillHistoryArchiveV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;

/** 由一个共享金融聚合支撑的内存多工具 fill runtime。 */
public final class InMemoryFillStagedCommitRuntimePortfolio
    implements FillStagedCommitExecutionPortV1 {
  private final MarketRuntimeConfigurationV1 configuration;
  private final LedgerAtomicStagingPort ledger;
  private final Map<String, InMemoryFillStagedCommitRuntime> lanes;
  private final List<String> instrumentIds;
  private final RoutedFillStagedCommitExecutionPortV1 router;
  private final FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition;

  /**
   * 在一个共享聚合屏障下创建多个全新 fill lane。
   *
   * @param ledger 共享 staged ledger
   * @param initialMarkets 按工具索引且 key 唯一的初始市场
   * @param mutationBarrier 共享聚合屏障
   * @param faultInjector 应用于每条 lane 的可选测试故障注入器
   * @param impactTransitionPolicy 共享 impact 策略
   * @param positionLots 共享已提交持仓 owner
   * @param stage3Authority 共享 Stage 3 permit authority
   * @param configuration 玩家可见市场运行时配置
   * @throws NullPointerException 必填参数或元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 配置与市场 lane 约束不一致时抛出
   */
  public InMemoryFillStagedCommitRuntimePortfolio(
      LedgerAtomicStagingPort ledger,
      Map<String, FillStagedCommitMarketStateV1> initialMarkets,
      MutationBarrierV1 mutationBarrier,
      FillStagedCommitFaultInjectorV1 faultInjector,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MarketRuntimeConfigurationV1 configuration) {
    this(
        ledger,
        initialMarkets,
        mutationBarrier,
        faultInjector,
        impactTransitionPolicy,
        positionLots,
        stage3Authority,
        configuration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 在一个共享聚合屏障下创建多个全新 fill lane，并注入市场价格转移端口。
   *
   * @param ledger 共享 staged ledger
   * @param initialMarkets 按工具索引且 key 唯一的初始市场
   * @param mutationBarrier 共享聚合屏障
   * @param faultInjector 应用于每条 lane 的可选测试故障注入器
   * @param impactTransitionPolicy 共享 impact 策略
   * @param positionLots 共享已提交持仓 owner
   * @param stage3Authority 共享 Stage 3 permit authority
   * @param configuration 玩家可见市场运行时配置
   * @param priceTransition Rust 单源市场价格转移端口
   * @throws NullPointerException 必填参数或元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 配置与市场 lane 约束不一致时抛出
   */
  public InMemoryFillStagedCommitRuntimePortfolio(
      LedgerAtomicStagingPort ledger,
      Map<String, FillStagedCommitMarketStateV1> initialMarkets,
      MutationBarrierV1 mutationBarrier,
      FillStagedCommitFaultInjectorV1 faultInjector,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MarketRuntimeConfigurationV1 configuration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.priceTransition = Objects.requireNonNull(priceTransition, "priceTransition");
    Map<String, FillStagedCommitMarketStateV1> checked = copyAndValidateMarkets(initialMarkets);
    if (!configuration.multiInstrumentEnabled() && checked.size() != 1) {
      throw new IllegalArgumentException(
          "multiInstrumentEnabled=false requires exactly one initial market");
    }
    if (checked.size() > configuration.maximumInstrumentCount()) {
      throw new IllegalArgumentException("initial market count exceeds maximumInstrumentCount");
    }
    TreeMap<String, InMemoryFillStagedCommitRuntime> created =
        new TreeMap<String, InMemoryFillStagedCommitRuntime>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : checked.entrySet()) {
      created.put(
          entry.getKey(),
          new InMemoryFillStagedCommitRuntime(
              ledger,
              entry.getValue(),
              mutationBarrier,
              faultInjector,
              impactTransitionPolicy,
              positionLots,
              stage3Authority,
              priceTransition));
    }
    this.lanes = Collections.unmodifiableMap(created);
    this.instrumentIds = Collections.unmodifiableList(new ArrayList<String>(created.keySet()));
    this.router =
        new RoutedFillStagedCommitExecutionPortV1(configuration.primaryInstrumentId(), this.lanes);
  }

  /**
   * 从一份不可变 portfolio 快照恢复全部 fill lane。
   *
   * @param ledger 共享 staged ledger
   * @param snapshot 完整 fill portfolio
   * @param mutationBarrier 共享聚合屏障
   * @param positionLots 共享已提交持仓 owner
   * @param stage3Authority 共享 Stage 3 permit authority
   * @param configuration 玩家可见市场运行时配置
   * @return 完整恢复的 portfolio
   * @throws IllegalArgumentException 配置或 lane 快照不一致时抛出
   */
  public static InMemoryFillStagedCommitRuntimePortfolio restoreSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillPortfolioSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MarketRuntimeConfigurationV1 configuration) {
    return restoreSnapshot(
        ledger,
        snapshot,
        mutationBarrier,
        positionLots,
        stage3Authority,
        configuration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /**
   * 从一份不可变 portfolio 快照恢复全部 fill lane，并注入市场价格转移端口。
   *
   * @param ledger 共享 staged ledger
   * @param snapshot 完整 fill portfolio
   * @param mutationBarrier 共享聚合屏障
   * @param positionLots 共享已提交持仓 owner
   * @param stage3Authority 共享 Stage 3 permit authority
   * @param configuration 玩家可见市场运行时配置
   * @param priceTransition Rust 单源市场价格转移端口
   * @return 完整恢复的 portfolio
   */
  public static InMemoryFillStagedCommitRuntimePortfolio restoreSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillPortfolioSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MarketRuntimeConfigurationV1 configuration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    Objects.requireNonNull(ledger, "ledger");
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    Objects.requireNonNull(positionLots, "positionLots");
    Objects.requireNonNull(stage3Authority, "stage3Authority");
    Objects.requireNonNull(configuration, "configuration");
    Objects.requireNonNull(priceTransition, "priceTransition");
    if (!configuration.primaryInstrumentId().equals(snapshot.primaryInstrumentId())) {
      throw new IllegalArgumentException("portfolio primary differs from market configuration");
    }
    if (!configuration.multiInstrumentEnabled() && snapshot.instrumentIds().size() != 1) {
      throw new IllegalArgumentException(
          "multiInstrumentEnabled=false cannot restore multiple markets");
    }
    if (snapshot.instrumentIds().size() > configuration.maximumInstrumentCount()) {
      throw new IllegalArgumentException("portfolio market count exceeds maximumInstrumentCount");
    }
    TreeMap<String, InMemoryFillStagedCommitRuntime> restored =
        new TreeMap<String, InMemoryFillStagedCommitRuntime>();
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : snapshot.markets().entrySet()) {
      restored.put(
          entry.getKey(),
          InMemoryFillStagedCommitRuntime.restoreSnapshot(
              ledger,
              entry.getValue(),
              mutationBarrier,
              positionLots,
              stage3Authority,
              priceTransition));
    }
    return new InMemoryFillStagedCommitRuntimePortfolio(
        ledger, restored, configuration, priceTransition);
  }

  /** 从 sealed portfolio 恢复各 lane 近期窗口并保留旧前缀归档。 */
  public static InMemoryFillStagedCommitRuntimePortfolio restoreSealedSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillSealedPortfolioSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MarketRuntimeConfigurationV1 configuration) {
    return restoreSealedSnapshot(
        ledger,
        snapshot,
        mutationBarrier,
        positionLots,
        stage3Authority,
        configuration,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound());
  }

  /** 从 sealed portfolio 恢复各 lane 近期窗口并注入市场价格转移端口。 */
  public static InMemoryFillStagedCommitRuntimePortfolio restoreSealedSnapshot(
      LedgerAtomicStagingPort ledger,
      RuntimeFillSealedPortfolioSnapshotV1 snapshot,
      MutationBarrierV1 mutationBarrier,
      PositionLotStorePort positionLots,
      FillStagedCommitStage3AuthorityV1 stage3Authority,
      MarketRuntimeConfigurationV1 configuration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    Objects.requireNonNull(ledger, "ledger");
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    Objects.requireNonNull(positionLots, "positionLots");
    Objects.requireNonNull(stage3Authority, "stage3Authority");
    Objects.requireNonNull(configuration, "configuration");
    Objects.requireNonNull(priceTransition, "priceTransition");
    if (!configuration.primaryInstrumentId().equals(snapshot.primaryInstrumentId())) {
      throw new IllegalArgumentException(
          "sealed portfolio primary differs from market configuration");
    }
    if (!configuration.multiInstrumentEnabled() && snapshot.instrumentIds().size() != 1) {
      throw new IllegalArgumentException(
          "multiInstrumentEnabled=false cannot restore multiple sealed markets");
    }
    if (snapshot.instrumentIds().size() > configuration.maximumInstrumentCount()) {
      throw new IllegalArgumentException(
          "sealed portfolio market count exceeds maximumInstrumentCount");
    }
    TreeMap<String, InMemoryFillStagedCommitRuntime> restored =
        new TreeMap<String, InMemoryFillStagedCommitRuntime>();
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : snapshot.markets().entrySet()) {
      restored.put(
          entry.getKey(),
          InMemoryFillStagedCommitRuntime.restoreSealedSnapshot(
              ledger,
              entry.getValue(),
              mutationBarrier,
              positionLots,
              stage3Authority,
              priceTransition));
    }
    return new InMemoryFillStagedCommitRuntimePortfolio(
        ledger, restored, configuration, priceTransition);
  }

  private InMemoryFillStagedCommitRuntimePortfolio(
      LedgerAtomicStagingPort ledger,
      Map<String, InMemoryFillStagedCommitRuntime> restoredLanes,
      MarketRuntimeConfigurationV1 configuration,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.priceTransition = Objects.requireNonNull(priceTransition, "priceTransition");
    this.lanes =
        Collections.unmodifiableMap(
            new TreeMap<String, InMemoryFillStagedCommitRuntime>(
                Objects.requireNonNull(restoredLanes, "restoredLanes")));
    this.instrumentIds = Collections.unmodifiableList(new ArrayList<String>(lanes.keySet()));
    this.router =
        new RoutedFillStagedCommitExecutionPortV1(configuration.primaryInstrumentId(), this.lanes);
  }

  /** 将订单路由到对应市场 lane 的协调器。 */
  @Override
  public FillStagedCommitResultV1 commit(
      FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant) {
    return router.commit(context, participant);
  }

  /** 将 Stage 3 permit 路由到对应市场 lane。 */
  @Override
  public FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 permit) {
    return router.commitStage3(permit);
  }

  /** 返回配置的主工具当前已提交市场状态。 */
  @Override
  public Optional<FillStagedCommitMarketStateV1> currentMarketState() {
    return router.currentMarketState();
  }

  /** 返回指定工具的当前已提交市场状态。 */
  @Override
  public Optional<FillStagedCommitMarketStateV1> currentMarketState(String instrumentId) {
    return router.currentMarketState(instrumentId);
  }

  /** 返回共享 impact 转移策略。 */
  @Override
  public Optional<FillImpactTransitionPolicyV1> impactTransitionPolicy() {
    return router.impactTransitionPolicy();
  }

  /** 返回全部 lane 共享的 Rust 确定性市场转移端口。 */
  @Override
  public FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
    return priceTransition;
  }

  /** 按 journal 幂等 key 查找已提交记录。 */
  @Override
  public Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
    return router.findRecord(journalIdempotencyKey);
  }

  /** 返回全部 lane 共享的变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return router.mutationBarrier();
  }

  /**
   * 将全部 lane 捕获为一份不可变 portfolio。
   *
   * @return 完整 portfolio 快照
   */
  public RuntimeFillPortfolioSnapshotV1 captureSnapshot() {
    TreeMap<String, RuntimeFillSnapshotV1> snapshots = new TreeMap<String, RuntimeFillSnapshotV1>();
    for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
      snapshots.put(entry.getKey(), entry.getValue().captureSnapshot());
    }
    return new RuntimeFillPortfolioSnapshotV1(configuration.primaryInstrumentId(), snapshots);
  }

  /** 捕获包含旧前缀归档的多 lane sealed portfolio。 */
  public RuntimeFillSealedPortfolioSnapshotV1 captureSealedSnapshot() {
    TreeMap<String, RuntimeFillSealedSnapshotV1> snapshots =
        new TreeMap<String, RuntimeFillSealedSnapshotV1>();
    for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
      snapshots.put(entry.getKey(), entry.getValue().captureSealedSnapshot());
    }
    return new RuntimeFillSealedPortfolioSnapshotV1(configuration.primaryInstrumentId(), snapshots);
  }

  /** 返回指定 lane 的旧前缀封条归档；不存在时回退为空归档。 */
  public RuntimeFillHistoryArchiveV1 archivedRecords(String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    InMemoryFillStagedCommitRuntime lane = lanes.get(instrumentId);
    if (lane == null) {
      throw new IllegalArgumentException("unknown market lane: " + instrumentId);
    }
    return lane.archivedRecords();
  }

  /**
   * 只读取各 lane 当前已提交市场状态，不复制父历史或 journal 记录。
   *
   * <p>调用方仍必须通过 {@link MutationBarrierV1} 或在同一 owner 线程内使用返回映射；映射按工具 字典序创建并不可变，不能用于保存或恢复，只服务
   * clean-mark 等当前报价读取。
   */
  public Map<String, FillStagedCommitMarketStateV1> captureCurrentMarkets() {
    MutationBarrierV1.Lease lease = router.mutationBarrier().acquire();
    try {
      TreeMap<String, FillStagedCommitMarketStateV1> current =
          new TreeMap<String, FillStagedCommitMarketStateV1>();
      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 state =
            entry
                .getValue()
                .currentMarketState()
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "current committed market is unavailable: " + entry.getKey()));
        current.put(entry.getKey(), state);
      }
      return Collections.unmodifiableMap(current);
    } finally {
      lease.close();
    }
  }

  /**
   * 按账户捕获跨 lane 的已提交成交记录窗口，不复制完整 portfolio 父历史。
   *
   * @param accountId 稳定账户身份
   * @param maximum 最多返回的记录数
   * @return 按 journal key 排序的不可变记录
   */
  public List<FillStagedCommitRecordV1> captureRecordsForAccount(String accountId, int maximum) {
    if (maximum < 1) {
      throw new IllegalArgumentException("maximum must be positive");
    }
    MutationBarrierV1.Lease lease = router.mutationBarrier().acquire();
    try {
      List<FillStagedCommitRecordV1> records = new ArrayList<FillStagedCommitRecordV1>();
      for (InMemoryFillStagedCommitRuntime lane : lanes.values()) {
        records.addAll(lane.captureRecordsForAccount(accountId, maximum));
      }
      records.sort(
          (left, right) ->
              left.journalEntry()
                  .journalIdempotencyKey()
                  .compareTo(right.journalEntry().journalIdempotencyKey()));
      if (records.size() > maximum) {
        records =
            new ArrayList<FillStagedCommitRecordV1>(
                records.subList(records.size() - maximum, records.size()));
      }
      return Collections.unmodifiableList(records);
    } finally {
      lease.close();
    }
  }

  /** 只捕获指定 lane 最近有界市场状态，不构造完整 fill portfolio。 */
  public List<FillStagedCommitMarketStateV1> captureRecentMarketHistory(
      String instrumentId, int maximum) {
    String requiredInstrument = Objects.requireNonNull(instrumentId, "instrumentId");
    if (maximum < 1) {
      throw new IllegalArgumentException("maximum must be positive");
    }
    InMemoryFillStagedCommitRuntime lane = lanes.get(requiredInstrument);
    if (lane == null) {
      throw new IllegalArgumentException("unknown market lane: " + requiredInstrument);
    }
    return lane.captureRecentMarketHistory(maximum);
  }

  /** 返回指定 lane 独立于近期完整窗口的有界展示价格历史。 */
  public List<CommittedPriceSampleV1> captureDisplayHistory(String instrumentId, int maximum) {
    String requiredInstrument = Objects.requireNonNull(instrumentId, "instrumentId");
    InMemoryFillStagedCommitRuntime lane = lanes.get(requiredInstrument);
    if (lane == null) {
      throw new IllegalArgumentException("unknown market lane: " + requiredInstrument);
    }
    return lane.captureDisplayHistory(maximum);
  }

  /**
   * 将唯一配置的 lane 推进到下一个可执行 tick。
   *
   * @return 已推进或已处于当前 tick 的状态；日终时为空
   * @throws UnsupportedOperationException 配置多个 lane 时抛出
   */
  public Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick() {
    if (lanes.size() != 1) {
      throw new UnsupportedOperationException(
          "atomic multi-lane tick advancement is not implemented");
    }
    return lanes.values().iterator().next().advanceSnapshotToNextTick();
  }

  /**
   * 处理指定 lane 的订单时，推进该显式选择的 lane。
   *
   * <p>这是逐订单对齐路径；整个市场时钟推进必须使用 {@link #advanceAllSnapshotsToNextTick()}。
   *
   * @param instrumentId 精确 lane 身份
   * @return 已推进或已处于当前 tick 的状态；该 lane 日终时为空
   * @throws NullPointerException {@code instrumentId} 为 {@code null} 时抛出
   */
  public Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick(String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    InMemoryFillStagedCommitRuntime lane = lanes.get(instrumentId);
    return lane == null
        ? Optional.<FillStagedCommitMarketStateV1>empty()
        : lane.advanceSnapshotToNextTick();
  }

  /**
   * 将全部同步 lane 作为一个 all-or-none 转移推进到下一可执行 tick。
   *
   * <p>整个操作在 portfolio 共享变更屏障内运行。先校验每条 lane 位于同一当前 tick，再发布 全部下一状态；任一 lane 无法推进或发布失败时，在返回或抛出前回滚已发布
   * lane。该方法不写入 语义 restore journal，该 schema 扩展仍属于独立持久化问题。
   *
   * @return 按工具索引的不可变推进状态；全部 lane 日终时为空
   * @throws IllegalStateException lane 时钟分歧或回滚无法完成时抛出
   */
  public Optional<Map<String, FillStagedCommitMarketStateV1>> advanceAllSnapshotsToNextTick() {
    MutationBarrierV1.Lease lease = router.mutationBarrier().acquire();
    TreeMap<String, FillStagedCommitMarketStateV1> beforeStates =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    TreeMap<String, FillStagedCommitMarketStateV1> nextStates =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    TreeMap<String, FillStagedCommitMarketStateV1> published =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    try {
      FillStagedCommitMarketStateV1 baseline = null;
      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 current =
            entry
                .getValue()
                .currentMarketState()
                .orElseThrow(
                    () -> new IllegalStateException("committed market state is unavailable"));
        if (baseline == null) {
          baseline = current;
        } else {
          if (!baseline.snapshot().generationId().equals(current.snapshot().generationId())
              || baseline.snapshot().dayId() != current.snapshot().dayId()
              || baseline.snapshot().tick() != current.snapshot().tick()
              || baseline.dayState().ticksPerDay() != current.dayState().ticksPerDay()) {
            throw new IllegalStateException("multi-lane market clocks diverged");
          }
        }
        beforeStates.put(entry.getKey(), current);
      }

      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 before = beforeStates.get(entry.getKey());
        Optional<FillStagedCommitMarketStateV1> next = entry.getValue().advanceSnapshotToNextTick();
        if (!next.isPresent()) {
          rollbackPublished(published, lanes);
          return Optional.empty();
        }
        nextStates.put(entry.getKey(), next.get());
        if (!next.get().equals(before)) {
          published.put(entry.getKey(), next.get());
        }
      }
      return Optional.of(Collections.unmodifiableMap(nextStates));
    } catch (RuntimeException | Error failure) {
      rollbackPublished(published, lanes);
      throw failure;
    } finally {
      lease.close();
    }
  }

  /**
   * 将全部同步 lane 在当前最后可执行 tick 上作为一个原子转移闭市。
   *
   * <p>价格、消耗、impact 和工具状态保持不变，仅推进日游标和状态版本。因此 campaign day 在没有最终成交时结束，也可安全使用该方法。
   *
   * @return 按工具索引的不可变闭市状态；全部 lane 已闭市时为空
   * @throws IllegalStateException lane 分歧或未位于最后可执行 tick 时抛出
   */
  public Optional<Map<String, FillStagedCommitMarketStateV1>> closeAllSnapshotsToDayEnd() {
    MutationBarrierV1.Lease lease = router.mutationBarrier().acquire();
    TreeMap<String, FillStagedCommitMarketStateV1> closed =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    try {
      FillStagedCommitMarketStateV1 baseline = null;
      boolean alreadyClosed = false;
      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 current =
            entry
                .getValue()
                .currentMarketState()
                .orElseThrow(
                    () -> new IllegalStateException("committed market state is unavailable"));
        if (baseline == null) {
          baseline = current;
        } else if (!baseline.snapshot().generationId().equals(current.snapshot().generationId())
            || baseline.snapshot().dayId() != current.snapshot().dayId()
            || baseline.snapshot().tick() != current.snapshot().tick()
            || baseline.dayState().ticksPerDay() != current.dayState().ticksPerDay()
            || baseline.dayState().tickCursor() != current.dayState().tickCursor()) {
          throw new IllegalStateException("portfolio lanes are not synchronized for day close");
        }
        if (current.dayState().tickCursor() == current.dayState().ticksPerDay()) {
          alreadyClosed = true;
        }
      }
      if (alreadyClosed) {
        return Optional.empty();
      }

      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 next =
            entry
                .getValue()
                .closeDay()
                .orElseThrow(
                    () -> new IllegalStateException("market lane did not publish a day close"));
        closed.put(entry.getKey(), next);
      }
      return Optional.of(Collections.unmodifiableMap(closed));
    } catch (RuntimeException | Error failure) {
      rollbackDayClose(closed, lanes, failure);
      throw failure;
    } finally {
      lease.close();
    }
  }

  /**
   * 追加一份由外部完整校验的次日开盘 bundle。
   *
   * <p>bundle 必须精确包含当前 lane 集合、相同 generation 和 {@code currentDay + 1}；每条 lane 必须位于 tick 0
   * 且游标为空。本方法不创建价格或流动性值，发布在共享屏障内保持 all-or-none。
   *
   * @param bundle 已完成校验的次日开盘 bundle
   * @return 按工具索引的不可变已发布开盘状态
   * @throws IllegalArgumentException bundle 与当前 portfolio 不匹配时抛出
   * @throws IllegalStateException 任一 lane 无法追加时抛出
   */
  public Map<String, FillStagedCommitMarketStateV1> applyNextDayOpen(MarketDayOpenBundleV1 bundle) {
    Objects.requireNonNull(bundle, "bundle");
    MutationBarrierV1.Lease lease = router.mutationBarrier().acquire();
    TreeMap<String, FillStagedCommitMarketStateV1> beforeStates =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    TreeMap<String, FillStagedCommitMarketStateV1> published =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    try {
      if (!instrumentIds.equals(bundle.instrumentIds())) {
        throw new IllegalArgumentException("day-open bundle lane set differs from portfolio");
      }
      FillStagedCommitMarketStateV1 baseline = null;
      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 current =
            entry
                .getValue()
                .currentMarketState()
                .orElseThrow(
                    () -> new IllegalStateException("committed market state is unavailable"));
        if (baseline == null) {
          baseline = current;
        } else if (!baseline.snapshot().generationId().equals(current.snapshot().generationId())
            || baseline.snapshot().dayId() != current.snapshot().dayId()
            || baseline.dayState().ticksPerDay() != current.dayState().ticksPerDay()) {
          throw new IllegalStateException("portfolio lanes are not on one market day");
        }
        if (current.dayState().tickCursor() != current.dayState().ticksPerDay()
            || current.snapshot().tick() != current.dayState().ticksPerDay() - 1L) {
          throw new IllegalStateException("portfolio lanes are not at a complete day end");
        }
        beforeStates.put(entry.getKey(), current);
      }
      long expectedDay = Math.addExact(baseline.snapshot().dayId(), 1L);
      if (bundle.dayId() != expectedDay) {
        throw new IllegalArgumentException("day-open bundle is not the next market day");
      }
      for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : bundle.markets().entrySet()) {
        FillStagedCommitMarketStateV1 before = beforeStates.get(entry.getKey());
        FillStagedCommitMarketStateV1 next = entry.getValue();
        if (before == null
            || !before.snapshot().generationId().equals(next.snapshot().generationId())
            || !before.snapshot().instrumentId().equals(next.snapshot().instrumentId())
            || before.dayState().ticksPerDay() != next.dayState().ticksPerDay()) {
          throw new IllegalArgumentException("day-open bundle lane identity differs from runtime");
        }
      }
      for (Map.Entry<String, InMemoryFillStagedCommitRuntime> entry : lanes.entrySet()) {
        FillStagedCommitMarketStateV1 before = beforeStates.get(entry.getKey());
        FillStagedCommitMarketStateV1 next = bundle.markets().get(entry.getKey());
        entry.getValue().appendNextDayState(before, next);
        published.put(entry.getKey(), next);
      }
      return Collections.unmodifiableMap(published);
    } catch (RuntimeException | Error failure) {
      try {
        rollbackAppendedNextDay(published, lanes);
      } catch (RuntimeException rollbackFailure) {
        rollbackFailure.addSuppressed(failure);
        throw rollbackFailure;
      }
      throw failure;
    } finally {
      lease.close();
    }
  }

  /** 按逆字典序回滚已发布 lane；补偿失败时 fail closed。 */
  private static void rollbackPublished(
      TreeMap<String, FillStagedCommitMarketStateV1> published,
      Map<String, InMemoryFillStagedCommitRuntime> lanes) {
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
        published.descendingMap().entrySet()) {
      try {
        lanes.get(entry.getKey()).rollbackAdvance(entry.getValue());
      } catch (RuntimeException rollbackFailure) {
        throw new IllegalStateException(
            "multi-lane tick rollback failed for " + entry.getKey(), rollbackFailure);
      }
    }
  }

  /** 按逆字典序回滚已发布的日开盘 lane。 */
  private static void rollbackAppendedNextDay(
      TreeMap<String, FillStagedCommitMarketStateV1> published,
      Map<String, InMemoryFillStagedCommitRuntime> lanes) {
    RuntimeException compensationFailure = null;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
        published.descendingMap().entrySet()) {
      try {
        lanes.get(entry.getKey()).rollbackNextDay(entry.getValue());
      } catch (RuntimeException rollbackFailure) {
        if (compensationFailure == null) {
          compensationFailure =
              new IllegalStateException(
                  "next-day opening rollback failed for " + entry.getKey(), rollbackFailure);
        } else {
          compensationFailure.addSuppressed(rollbackFailure);
        }
      }
    }
    if (compensationFailure != null) {
      throw compensationFailure;
    }
  }

  /** 回滚已发布日闭市状态，并保留原始失败。 */
  private static void rollbackDayClose(
      TreeMap<String, FillStagedCommitMarketStateV1> closed,
      Map<String, InMemoryFillStagedCommitRuntime> lanes,
      Throwable originalFailure) {
    RuntimeException compensationFailure = null;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
        closed.descendingMap().entrySet()) {
      try {
        lanes.get(entry.getKey()).rollbackDayClose(entry.getValue());
      } catch (RuntimeException rollbackFailure) {
        if (compensationFailure == null) {
          compensationFailure =
              new IllegalStateException(
                  "day-close rollback failed for " + entry.getKey(), rollbackFailure);
        } else {
          compensationFailure.addSuppressed(rollbackFailure);
        }
      }
    }
    if (compensationFailure != null) {
      compensationFailure.addSuppressed(originalFailure);
      throw compensationFailure;
    }
  }

  /**
   * 跨全部 lane 按 fill 身份查找唯一成交记录。
   *
   * @param fillId 稳定 fill 身份
   * @return 唯一记录；不存在时为空
   * @throws IllegalStateException 多个 lane 拥有同一 fill 身份时抛出
   */
  public Optional<FillStagedCommitRecordV1> findRecordByFillId(String fillId) {
    Objects.requireNonNull(fillId, "fillId");
    FillStagedCommitRecordV1 found = null;
    for (InMemoryFillStagedCommitRuntime lane : lanes.values()) {
      Optional<FillStagedCommitRecordV1> candidate = lane.findRecordByFillId(fillId);
      if (candidate.isPresent()) {
        if (found != null) {
          throw new IllegalStateException("fill identity exists in more than one market lane");
        }
        found = candidate.get();
      }
    }
    return Optional.ofNullable(found);
  }

  /**
   * 跨全部 lane 查找唯一归因记录。
   *
   * @param recordId 稳定归因身份
   * @return 唯一记录；不存在时为空
   * @throws IllegalStateException 多个 lane 拥有同一归因身份时抛出
   */
  public Optional<FillParticipantImpactRecordV1> findAttribution(String recordId) {
    Objects.requireNonNull(recordId, "recordId");
    FillParticipantImpactRecordV1 found = null;
    for (InMemoryFillStagedCommitRuntime lane : lanes.values()) {
      Optional<FillParticipantImpactRecordV1> candidate = lane.findAttribution(recordId);
      if (candidate.isPresent()) {
        if (found != null) {
          throw new IllegalStateException("attribution identity exists in more than one lane");
        }
        found = candidate.get();
      }
    }
    return Optional.ofNullable(found);
  }

  /**
   * 通过共享 ledger 查找一条已提交 transaction。
   *
   * @param accountId 稳定账户身份
   * @param transactionId 稳定 transaction 身份
   * @return 已提交 transaction；不存在时为空
   */
  public Optional<LedgerTransaction> findCommittedTransaction(
      String accountId, String transactionId) {
    return ledger.findCommittedTransaction(accountId, transactionId);
  }

  /**
   * 按字典序返回配置的工具身份。
   *
   * @return 不可变工具身份列表
   */
  public List<String> instrumentIds() {
    return instrumentIds;
  }

  /**
   * 返回显式主工具身份。
   *
   * @return 主工具身份
   */
  public String primaryInstrumentId() {
    return configuration.primaryInstrumentId();
  }

  /**
   * 返回精确的玩家可见市场配置。
   *
   * @return 不可变市场配置
   */
  public MarketRuntimeConfigurationV1 configuration() {
    return configuration;
  }

  private static Map<String, FillStagedCommitMarketStateV1> copyAndValidateMarkets(
      Map<String, FillStagedCommitMarketStateV1> values) {
    Objects.requireNonNull(values, "initialMarkets");
    if (values.isEmpty()) {
      throw new IllegalArgumentException("initialMarkets must not be empty");
    }
    TreeMap<String, FillStagedCommitMarketStateV1> copied =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    String generationId = null;
    long dayId = -1L;
    long tick = -1L;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : values.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "instrumentId");
      FillStagedCommitMarketStateV1 market =
          Objects.requireNonNull(entry.getValue(), "initialMarket");
      if (!instrumentId.equals(market.snapshot().instrumentId())) {
        throw new IllegalArgumentException("market map key differs from state instrument");
      }
      if (generationId == null) {
        generationId = market.snapshot().generationId();
        dayId = market.snapshot().dayId();
        tick = market.snapshot().tick();
      } else if (!generationId.equals(market.snapshot().generationId())
          || dayId != market.snapshot().dayId()
          || tick != market.snapshot().tick()) {
        throw new IllegalArgumentException("initial market lanes must share one clock");
      }
      copied.put(instrumentId, market);
    }
    return copied;
  }
}
