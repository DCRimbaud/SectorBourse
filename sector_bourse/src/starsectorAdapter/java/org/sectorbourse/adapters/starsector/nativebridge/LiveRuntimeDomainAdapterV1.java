/*
 * 文件职责：把生成 typed FlatBuffers 请求/结果映射到既有宿主领域 DTO 的薄适配器。
 * 边界：所有 wire 编解码、字段校验、业务规则与持久化均在 Rust；本类不解析 JSON 或动态字段树。
 * 线程/生命周期：owner-thread handle 由 LiveRuntimeTypedClientV1 持有，失败关闭且不发布半响应；
 * 市场日切可通过唯一 pending worker 租约临时移交，期间任一主线程入口先阻塞收敛再继续。
 * 已知坑：worker 一旦在 JNI 内失去返回，不能靠主线程无限等待或强杀线程恢复；后台租约必须在 2 秒后
 * 输出相关线程栈，并由上层 5 秒失败关闭隔离 handle，避免再次把整个游戏主线程永久挂住。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainTypedMappingV1.*;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.log4j.Logger;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyDailyObservationContextV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.MarketDayOpenCarryV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.MarginCapacityEntryV1;
import org.sectorbourse.contracts.risk.StockBorrowContractViewV1;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;

/**
 * 面向一个 live cash-stock handle 的 owner 线程 typed 领域适配器。
 *
 * <p>本类保留既有公开嵌套 DTO、owner-thread handle 与薄命令编排；订单、风险、市场商品、公司行动和 只读 ViewModel 映射分别委托给同包内聚适配器。
 */
public final class LiveRuntimeDomainAdapterV1
    implements CashTradingKernelCommandPortV1, AutoCloseable {
  public static final String FORMAT_DIAGNOSTIC = "SXB-JAVA-LIVE-FORMAT";

  /** 响应包语义错误的稳定诊断。 */
  public static final String ENVELOPE_DIAGNOSTIC = "SXB-JAVA-LIVE-ENVELOPE";

  /** 状态 fence 错误的稳定诊断。 */
  public static final String STATE_FENCE_DIAGNOSTIC = "SXB-JAVA-LIVE-STATE-FENCE";

  /** 非 owner 线程调用的稳定诊断。 */
  public static final String THREAD_DIAGNOSTIC = "SXB-JAVA-LIVE-THREAD";

  /** handle 已关闭的稳定诊断。 */
  public static final String CLOSED_DIAGNOSTIC = "SXB-JAVA-LIVE-CLOSED";

  /** direct-buffer 传输错误的稳定诊断。 */
  public static final String TRANSPORT_DIAGNOSTIC = "SXB-JAVA-LIVE-TRANSPORT";

  /** 原生结果无法映射到既有领域 DTO 的稳定诊断。 */
  public static final String DOMAIN_MAPPING_DIAGNOSTIC = "SXB-JAVA-LIVE-DOMAIN-MAPPING";

  /** 唯一单 key committed snapshot 的持久化 key。 */
  public static final String SINGLE_KEY_SNAPSHOT_KEY = "sector_bourse.save";

  /** 单 key committed snapshot 稳定文本的版本前缀。 */
  public static final String SINGLE_KEY_SNAPSHOT_PREFIX = "SXB1:";

  static final int MAX_OFFICIAL_CLOSE_TICKS_PER_DAY = 4_096;
  static final String OFFICIAL_CLOSE_POLICY_ID = "sxb-official-close-tick-median-v1";
  static final long OFFICIAL_CLOSE_POLICY_VERSION = 1L;

  static final int COMMODITY_ABI_SCHEMA_VERSION = 1;

  private static final Logger LOG = Logger.getLogger(LiveRuntimeDomainAdapterV1.class);
  private static final long WORKER_HANG_WARN_DELAY_SECONDS = 2L;
  private static final long WORKER_HANG_WARN_INTERVAL_SECONDS = 3L;
  private static final int MAX_WORKER_HANG_DUMPS = 3;
  private static final long OWNER_WAIT_TIMEOUT_NANOS = 5_000_000_000L;
  private static final ScheduledExecutorService WORKER_HANG_WATCHDOG =
      Executors.newSingleThreadScheduledExecutor(
          runnable -> {
            Thread thread = new Thread(runnable, "SXB-Market-Hang-Watchdog");
            thread.setDaemon(true);
            return thread;
          });

  final long handleId;
  final Thread ownerThread;
  final LiveRuntimeTypedClientV1 typedCore;
  ObservationV1 observation;
  volatile boolean closed;

  /** 同一时刻至多一个受控 worker 租约；普通主线程入口必须先把它收敛回 owner 状态。 */
  private AsyncMarketAdvanceStateV1 pendingAsyncAdvance;

  /** worker 超时后永久隔离 adapter；不得继续读取或关闭仍由卡死线程持有的原生 handle。 */
  private boolean quarantinedAfterWorkerTimeout;

  private final LiveRuntimeDomainOrdersV1 ordersDomain;
  private final LiveRuntimeDomainRiskV1 riskDomain;
  private final LiveRuntimeDomainMarketV1 marketDomain;
  private final LiveRuntimeDomainCorporateV1 corporateDomain;
  private final LiveRuntimeDomainReadV1 readDomain;

  private LiveRuntimeDomainAdapterV1(LiveRuntimeTypedClientV1 typedCore) {
    if (typedCore.handleId() <= 0L) {
      throw new IllegalArgumentException("handleId must be positive");
    }
    this.typedCore = Objects.requireNonNull(typedCore, "typedCore");
    this.handleId = typedCore.handleId();
    this.ownerThread = Thread.currentThread();
    this.observation = Objects.requireNonNull(typedCore.observation(), "observation");
    this.ordersDomain = new LiveRuntimeDomainOrdersV1(this);
    this.riskDomain = new LiveRuntimeDomainRiskV1(this);
    this.marketDomain = new LiveRuntimeDomainMarketV1(this);
    this.corporateDomain = new LiveRuntimeDomainCorporateV1(this);
    this.readDomain = new LiveRuntimeDomainReadV1(this);
  }

  static LiveRuntimeDomainAdapterV1 fromTypedCore(LiveRuntimeTypedClientV1 typedCore) {
    return new LiveRuntimeDomainAdapterV1(typedCore);
  }

  /**
   * worker 在临时持有同一 handle 租约期间执行的受控动作。
   *
   * @param <T> 动作返回并交给主线程归并回调的结果类型
   */
  @FunctionalInterface
  public interface WorkerActionV1<T> {
    T executeOnWorker(LiveRuntimeDomainAdapterV1 shadow);
  }

  /**
   * 一次市场日切 worker 的一次性租约句柄。
   *
   * <p>主线程签发后，worker 才能认领同 handle 影子并执行动作；动作完成前，主线程对原 adapter 的任何入口都会在 pending
   * 栅栏等待归并。该对象不可复用，也不得传给第二个 worker。
   *
   * @param <T> worker 动作与主线程归并回调共享的结果类型
   */
  public static final class AsyncMarketAdvanceLeaseV1<T> {
    private final AsyncMarketAdvanceStateV1 state;

    private AsyncMarketAdvanceLeaseV1(AsyncMarketAdvanceStateV1 state) {
      this.state = Objects.requireNonNull(state, "state");
    }

    /**
     * 在 worker 线程认领租约、执行动作并在 finally 归还线程所有权。
     *
     * <p>动作失败只记录在租约状态中，由主线程 poll/drain 统一重抛并进入 authority 的失败策略； worker 不直接触碰 authority
     * 或发布基金、商品、训练等主线程后置动作。
     */
    @SuppressWarnings("unchecked")
    public T executeOnWorker(WorkerActionV1<T> action) {
      Objects.requireNonNull(action, "action");
      LiveRuntimeDomainAdapterV1 owner = state.owner;
      if (!state.started.compareAndSet(false, true)) {
        throw new IllegalStateException("market advance worker lease was already started");
      }
      Throwable failure = null;
      Object result = null;
      boolean claimed = false;
      state.workerThread = Thread.currentThread();
      AtomicReference<ScheduledFuture<?>> watchdogRef = new AtomicReference<ScheduledFuture<?>>();
      ScheduledFuture<?> watchdog =
          WORKER_HANG_WATCHDOG.scheduleAtFixedRate(
              () -> {
                if (!reportStalledWorker(state)) {
                  ScheduledFuture<?> current = watchdogRef.get();
                  if (current != null) {
                    current.cancel(false);
                  }
                }
              },
              WORKER_HANG_WARN_DELAY_SECONDS,
              WORKER_HANG_WARN_INTERVAL_SECONDS,
              TimeUnit.SECONDS);
      watchdogRef.set(watchdog);
      try {
        owner.typedCore.claimWorkerLeaseOnWorkerThread(state.leaseToken);
        claimed = true;
        LiveRuntimeDomainAdapterV1 shadow =
            fromTypedCore(LiveRuntimeTypedClientV1.shadowForWorker(owner.typedCore));
        state.shadow = shadow;
        result = action.executeOnWorker(shadow);
      } catch (Throwable workerFailure) {
        failure = workerFailure;
      } finally {
        if (claimed) {
          try {
            owner.typedCore.releaseWorkerLeaseOnWorkerThread(state.leaseToken);
          } catch (Throwable releaseFailure) {
            if (failure == null) {
              failure = releaseFailure;
            } else {
              failure.addSuppressed(releaseFailure);
            }
          }
        }
        watchdog.cancel(false);
      }
      state.failure = failure;
      state.result = failure == null ? result : null;
      state.done.countDown();
      return failure == null ? (T) result : null;
    }

    /**
     * 在 worker 尚未认领前由 owner 撤销租约。
     *
     * <p>仅用于 executor 拒绝提交等启动失败；worker 已启动后必须等待它自行归还，不能并发撤销。
     */
    public void abortUnstartedOnOwnerThread() {
      LiveRuntimeDomainAdapterV1 owner = state.owner;
      owner.requireOwnerThreadOnly();
      if (owner.pendingAsyncAdvance != state) {
        throw stateFenceFailure("market advance lease is no longer current");
      }
      if (state.started.get()) {
        throw new IllegalStateException("market advance worker lease already started");
      }
      try {
        owner.typedCore.cancelUnclaimedWorkerLeaseOnOwnerThread(state.leaseToken);
      } finally {
        owner.pendingAsyncAdvance = null;
        state.merged = true;
        state.resultClaimed = true;
        state.done.countDown();
      }
    }
  }

  /** 签发唯一 pending 市场日切 worker 租约；调用后必须提交给 executor 或显式撤销。 */
  <T> AsyncMarketAdvanceLeaseV1<T> beginAsyncMarketAdvanceSession() {
    return beginAsyncMarketAdvanceSession(result -> {});
  }

  /**
   * 签发唯一 pending 市场日切 worker 租约，并注册归并完成回调。
   *
   * <p>回调在 owner 主线程、影子 observation 已原子发布且 pending 栅栏释放后执行一次；
   * 任何底层会话入口触发等待归并时都会先完成该回调，再继续原请求，防止外部越过基金/商品后置步骤。
   */
  @SuppressWarnings("unchecked")
  <T> AsyncMarketAdvanceLeaseV1<T> beginAsyncMarketAdvanceSession(
      Consumer<T> onMergedOnOwnerThread) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(onMergedOnOwnerThread, "onMergedOnOwnerThread");
    if (pendingAsyncAdvance != null) {
      throw new IllegalStateException("a market advance worker lease is already pending");
    }
    long leaseToken = typedCore.beginWorkerLeaseOnOwnerThread();
    AsyncMarketAdvanceStateV1 state = new AsyncMarketAdvanceStateV1(this, leaseToken, observation);
    state.onMergedOnOwnerThread = result -> onMergedOnOwnerThread.accept((T) result);
    pendingAsyncAdvance = state;
    return new AsyncMarketAdvanceLeaseV1<T>(state);
  }

  /**
   * 主线程非阻塞领取已完成的 worker 结果；未完成时不读取或修改任何 handle 状态。
   *
   * <p>这使战役时钟在后台计算期间只轮询自己的任务，绝不因检查 observation 而意外阻塞主线程。
   */
  @SuppressWarnings("unchecked")
  <T> Optional<T> pollAsyncMarketAdvanceOnOwnerThread(AsyncMarketAdvanceLeaseV1<T> lease) {
    requireOwnerThreadOnly();
    Objects.requireNonNull(lease, "lease");
    AsyncMarketAdvanceStateV1 state = lease.state;
    if (state.owner != this || pendingAsyncAdvance != state) {
      throw stateFenceFailure("market advance lease is not current");
    }
    if (state.done.getCount() != 0L) {
      return Optional.empty();
    }
    Object result = finishPendingAsyncAdvanceOnOwnerThread(state, true);
    return Optional.of((T) result);
  }

  /** 主线程阻塞等待 pending 任务完成并把影子 observation 原子归并回原客户端。 */
  private void drainPendingAsyncAdvanceOnOwnerThread() {
    AsyncMarketAdvanceStateV1 state = pendingAsyncAdvance;
    if (state == null) {
      return;
    }
    finishPendingAsyncAdvanceOnOwnerThread(state, false);
  }

  private Object finishPendingAsyncAdvanceOnOwnerThread(
      AsyncMarketAdvanceStateV1 state, boolean claimResult) {
    requireOwnerThreadOnly();
    if (!awaitUninterruptibly(state.done, OWNER_WAIT_TIMEOUT_NANOS)) {
      quarantinedAfterWorkerTimeout = true;
      pendingAsyncAdvance = null;
      LOG.warn(
          "[SXB][HANG] Owner stopped waiting for market advance worker after "
              + (OWNER_WAIT_TIMEOUT_NANOS / 1_000_000_000L)
              + "s; handle="
              + handleId
              + " is quarantined fail-closed.");
      throw workerTimeoutFailure();
    }
    Throwable failure = state.failure;
    try {
      if (failure != null) {
        pendingAsyncAdvance = null;
        state.resultClaimed = true;
        rethrowWorkerFailure(failure);
      }
      if (!state.merged) {
        if (!observation.equals(state.startObservation)) {
          throw stateFenceFailure(
              "market advance owner observation changed while its worker lease was pending");
        }
        LiveRuntimeDomainAdapterV1 shadow = state.shadow;
        if (shadow == null) {
          throw stateFenceFailure("market advance worker completed without a shadow adapter");
        }
        if (shadow.observation != shadow.typedCore.observation()) {
          throw stateFenceFailure(
              "market advance worker skipped validated domain observation publication");
        }
        typedCore.adoptShadowOnOwnerThread(shadow.typedCore);
        observation = Objects.requireNonNull(shadow.observation, "worker observation");
        state.merged = true;
      }
      pendingAsyncAdvance = null;
      if (state.resultClaimed) {
        throw stateFenceFailure("market advance worker result was already consumed");
      }
      state.resultClaimed = true;
      state.onMergedOnOwnerThread.accept(state.result);
      return claimResult ? state.result : null;
    } finally {
      if (failure != null || pendingAsyncAdvance == state) {
        pendingAsyncAdvance = null;
      }
    }
  }

  static boolean awaitUninterruptibly(CountDownLatch latch, long timeoutNanos) {
    boolean interrupted = false;
    long deadline = System.nanoTime() + timeoutNanos;
    try {
      while (true) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L) {
          return false;
        }
        try {
          if (latch.await(remaining, TimeUnit.NANOSECONDS)) {
            return true;
          }
        } catch (InterruptedException interruptedFailure) {
          interrupted = true;
        }
      }
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private LiveRuntimeClientException workerTimeoutFailure() {
    return new LiveRuntimeClientException(
        "SXB-LIVE-HANDLE-TIMEOUT",
        "",
        "market advance worker exceeded owner wait deadline; handle is quarantined",
        observation,
        null,
        LiveRuntimeErrorContractV1.hostLifecycleFailure(),
        null);
  }

  /**
   * 在后台租约超过 2 秒仍未完成时输出相关线程栈，最多三次。
   *
   * <p>看门狗只观察状态和线程栈，不回收租约、不触碰 handle，也不阻塞 worker；真正超时隔离由 authority 的 5 秒 owner
   * 闸门完成。这样既能保留原生调用现场的排障证据，也不会让诊断逻辑 自身参与原生锁顺序。
   */
  private static boolean reportStalledWorker(AsyncMarketAdvanceStateV1 state) {
    if (state.done.getCount() == 0L) {
      return false;
    }
    int dump = state.watchdogDumps.incrementAndGet();
    if (dump > MAX_WORKER_HANG_DUMPS) {
      return false;
    }
    LOG.warn(
        "[SXB][HANG] Market advance worker still pending after at least "
            + WORKER_HANG_WARN_DELAY_SECONDS
            + "s; dump="
            + dump
            + "/"
            + MAX_WORKER_HANG_DUMPS
            + " handle="
            + state.owner.handleId
            + "\n"
            + formatRelevantThreads(state));
    return dump < MAX_WORKER_HANG_DUMPS;
  }

  private static String formatRelevantThreads(AsyncMarketAdvanceStateV1 state) {
    StringBuilder output = new StringBuilder(8192);
    Thread worker = state.workerThread;
    Thread owner = state.owner.ownerThread;
    appendThreadStack(output, "worker", worker);
    appendThreadStack(output, "owner", owner);
    for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
      Thread thread = entry.getKey();
      if (thread == worker || thread == owner || thread == Thread.currentThread()) {
        continue;
      }
      if (stackTouchesSectorBourse(entry.getValue())) {
        appendThreadStack(output, "related", thread);
      }
    }
    return output.toString();
  }

  private static boolean stackTouchesSectorBourse(StackTraceElement[] stack) {
    for (StackTraceElement frame : stack) {
      if (frame.getClassName().startsWith("org.sectorbourse.")) {
        return true;
      }
    }
    return false;
  }

  private static void appendThreadStack(StringBuilder output, String role, Thread thread) {
    if (thread == null) {
      output.append('[').append(role).append("] <unavailable>\n");
      return;
    }
    output
        .append('[')
        .append(role)
        .append("] \"")
        .append(thread.getName())
        .append("\" state=")
        .append(thread.getState())
        .append('\n');
    for (StackTraceElement frame : thread.getStackTrace()) {
      output.append("    at ").append(frame).append('\n');
    }
  }

  private static void rethrowWorkerFailure(Throwable failure) {
    if (failure instanceof RuntimeException) {
      throw (RuntimeException) failure;
    }
    if (failure instanceof Error) {
      throw (Error) failure;
    }
    throw new IllegalStateException("market advance worker failed", failure);
  }

  private static final class AsyncMarketAdvanceStateV1 {
    final LiveRuntimeDomainAdapterV1 owner;
    final long leaseToken;
    final ObservationV1 startObservation;
    final CountDownLatch done = new CountDownLatch(1);
    final AtomicBoolean started = new AtomicBoolean();
    final AtomicInteger watchdogDumps = new AtomicInteger();
    volatile Thread workerThread;
    volatile LiveRuntimeDomainAdapterV1 shadow;
    volatile Object result;
    volatile Throwable failure;
    Consumer<Object> onMergedOnOwnerThread = ignored -> {};
    boolean merged;
    boolean resultClaimed;

    AsyncMarketAdvanceStateV1(
        LiveRuntimeDomainAdapterV1 owner, long leaseToken, ObservationV1 startObservation) {
      this.owner = owner;
      this.leaseToken = leaseToken;
      this.startObservation = startObservation;
    }
  }

  /** 使用生成 typed bootstrap DTO 创建生产客户端。 */
  public static LiveRuntimeDomainAdapterV1 bootstrapHostRuntimeClient(
      sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T request, long diagnosticSessionHandleId) {
    return new LiveRuntimeDomainAdapterV1(
        LiveRuntimeTypedClientV1.bootstrap(request, diagnosticSessionHandleId));
  }

  /** 使用生成 typed restore DTO 恢复生产客户端。 */
  public static LiveRuntimeDomainAdapterV1 restoreCommittedSnapshot(
      sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T request,
      long diagnosticSessionHandleId) {
    return new LiveRuntimeDomainAdapterV1(
        LiveRuntimeTypedClientV1.restore(request, diagnosticSessionHandleId));
  }

  sxb.protocol.ResponseEnvelopeV1T invokeTyped(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey) {
    requireOwnerThread();
    requireOpen();
    return typedCore.invokeRaw(operation, typedBody, origin, logicalKey);
  }

  /**
   * 返回正的原生 handle 身份。
   *
   * @return 正的原生 handle 身份
   */
  public long handleId() {
    return handleId;
  }

  /**
   * 返回最近一次完整验证的权威 observation。
   *
   * @return 权威 observation
   */
  public ObservationV1 observation() {
    requireOwnerThread();
    return observation;
  }

  /** 通过 ABI162 读取当前 committed 公司目录；只读且不推进 sequence。 */
  public CompanyCatalogV1 readCommittedCompanyCatalog() {
    return corporateDomain.readCommittedCompanyCatalog();
  }

  /** 通过 ABI162 原子追加缺失公司目录；Rust 拒绝重复/冲突时不发布半状态。 */
  public CompanyCatalogV1 appendCommittedCompanyCatalog(List<CompanyCatalogEntryV1> additions) {
    return corporateDomain.appendCommittedCompanyCatalog(additions);
  }

  /** 在 owner 线程上调用生成 typed ABI125 钱包短事务。 */
  sxb.protocol.ResponseEnvelopeV1T invokeWalletShortTransaction(
      sxb.protocol.SxbOp125WalletShortTransactionRequestV1T request, String stableLogicalKey) {
    requireOwnerThread();
    requireOpen();
    return invokeTyped(
        sxb.protocol.LiveOperation.WALLET_SHORT_TRANSACTION,
        Objects.requireNonNull(request, "request"),
        LiveRuntimeOperationContextV1.Origin.WALLET,
        Objects.requireNonNull(stableLogicalKey, "stableLogicalKey"));
  }

  /** 从已由 typed 核心校验的响应中取出下一个 observation。 */
  ObservationV1 typedWalletObservation(sxb.protocol.ResponseEnvelopeV1T response, String label) {
    if (response == null || response.getObservation() == null) {
      throw envelopeFailure(label + " response observation is missing");
    }
    return typedCore.observation();
  }

  /**
   * 在接受钱包响应后同步 observation；只有 APPLIED 允许 sequence 前进。
   *
   * @param next Rust 响应 observation
   * @param appliedMutation 是否为已提交的 APPLIED 响应
   */
  void acceptWalletShortTransactionObservation(ObservationV1 next, boolean appliedMutation) {
    requireOwnerThread();
    requireOpen();
    requireMutationObservation(next, appliedMutation, false);
    observation = next;
  }

  /**
   * 返回该 Java 包装器是否已完成关闭。
   *
   * @return 成功关闭后为 {@code true}
   */
  public boolean isClosed() {
    return closed || (typedCore != null && typedCore.isClosed());
  }

  void requireCommodityMarketReference(CommodityMarketReferenceV1 market) {
    requireOwnerThread();
    requireOpen();
    CommodityMarketReferenceV1 reference = Objects.requireNonNull(market, "market");
    if (!observation.equals(reference.observation())) {
      throw stateFenceFailure("commodity market reference is stale");
    }
  }

  void requireTypedReadObservation(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, String label) {
    if (response.getObservation() == null) {
      throw envelopeFailure(label + " response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireSameTypedObservation(before, next, label);
    observation = next;
  }

  /**
   * 接受公司目录追加事务的 observation：目录本身有独立内容摘要，追加成功只要求 sequence 精确 +1， 不要求运行时/公司日 stateHash 变化；无新增时仍要求完整
   * observation 不变。
   */
  ObservationV1 acceptCompanyCatalogSyncObservation(
      sxb.protocol.ResponseEnvelopeV1T response, ObservationV1 before, boolean applied) {
    if (response == null || response.getObservation() == null) {
      throw envelopeFailure("company catalog sync response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    if (applied) {
      if (before.sequence == Long.MAX_VALUE || next.sequence != before.sequence + 1L) {
        throw stateFenceFailure("company catalog append sequence is inconsistent");
      }
    } else {
      requireSameTypedObservation(before, next, "company catalog read");
    }
    if (!before.generation.equals(next.generation)
        || before.dayId != next.dayId
        || before.tick != next.tick
        || before.ledgerTick != next.ledgerTick) {
      throw stateFenceFailure("company catalog sync changed the runtime clock");
    }
    if (!applied && !before.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure("company catalog read changed state hash");
    }
    observation = next;
    return next;
  }

  ObservationV1 typedMutationObservation(
      sxb.protocol.ResponseEnvelopeV1T response,
      ObservationV1 before,
      boolean applied,
      boolean allowClockAdvance,
      String label) {
    if (response.getObservation() == null) {
      throw envelopeFailure(label + " response observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireMutationObservationBetween(before, next, applied, allowClockAdvance);
    return next;
  }

  ProductCatalogMutationResultV1 typedCatalogMutation(
      sxb.protocol.ResponseEnvelopeV1T response,
      sxb.protocol.SxbProductCatalogMutationResultV1T payload,
      ObservationV1 before,
      long expectedSequence,
      int appliedStatus,
      int unchangedStatus) {
    if (payload == null) {
      throw envelopeFailure("product catalog mutation payload is missing");
    }
    int status = response.getStatus();
    boolean changed;
    if (status == appliedStatus) {
      changed = true;
    } else if (status == unchangedStatus) {
      changed = false;
    } else {
      throw envelopeFailure("product catalog mutation returned an unsupported status");
    }
    if (payload.getChanged() != changed) {
      throw envelopeFailure("product catalog mutation changed flag differs from status");
    }
    if (response.getObservation() == null) {
      throw envelopeFailure("product catalog mutation observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new ProductCatalogMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        requireTypedSha256(payload.getCatalogStateHash(), "catalogStateHash"));
  }

  ProductQuoteMutationResultV1 typedQuoteMutation(
      sxb.protocol.ResponseEnvelopeV1T response,
      sxb.protocol.SxbProductQuoteMutationResultV1T payload,
      ObservationV1 before,
      long expectedSequence,
      int appliedStatus,
      int unchangedStatus) {
    if (payload == null) {
      throw envelopeFailure("product quote mutation payload is missing");
    }
    int status = response.getStatus();
    boolean changed;
    if (status == appliedStatus) {
      changed = true;
    } else if (status == unchangedStatus) {
      changed = false;
    } else {
      throw envelopeFailure("product quote mutation returned an unsupported status");
    }
    if (payload.getChanged() != changed) {
      throw envelopeFailure("product quote mutation changed flag differs from status");
    }
    int changedCount = Math.toIntExact(payload.getChangedCount());
    int matchedCount = Math.toIntExact(payload.getMatchedCount());
    if (response.getObservation() == null) {
      throw envelopeFailure("product quote mutation observation is missing");
    }
    ObservationV1 next = typedCore.observation();
    requireCatalogMutationObservation(before, next, changed, expectedSequence);
    observation = next;
    return new ProductQuoteMutationResultV1(
        changed ? MutationStatusV1.APPLIED : MutationStatusV1.UNCHANGED,
        next,
        requireTypedSha256(payload.getQuoteStateHash(), "quoteStateHash"),
        changedCount,
        matchedCount,
        typedCommodityQuotes(payload.getQuotes(), "product quote mutation"));
  }

  /** 在 owner 线程上只关闭一次原生 handle；重复调用保持幂等。 */
  @Override
  public void close() {
    requireOwnerThreadOnly();
    if (quarantinedAfterWorkerTimeout) {
      closed = true;
      LOG.warn("[SXB][HANG] Skipping native close for quarantined live handle " + handleId + ".");
      return;
    }
    Throwable pendingFailure = null;
    if (pendingAsyncAdvance != null) {
      try {
        drainPendingAsyncAdvanceOnOwnerThread();
      } catch (Throwable failure) {
        pendingFailure = failure;
      }
    }
    Throwable closeFailure = null;
    try {
      typedCore.close();
      observation = typedCore.observation();
      closed = true;
    } catch (Throwable failure) {
      closeFailure = failure;
    }
    if (pendingFailure != null && closeFailure != null) {
      pendingFailure.addSuppressed(closeFailure);
    }
    Throwable primary = pendingFailure != null ? pendingFailure : closeFailure;
    if (primary != null) {
      rethrowWorkerFailure(primary);
    }
    return;
  }

  void applyTypedOrderCommandObservation(
      sxb.protocol.ResponseEnvelopeV1T response,
      OrderCommandResultV1 result,
      OrderOperation operation,
      OrderSubmissionCommandV1 submission,
      OrderCancelCommandV1 cancellation,
      ObservationV1 before,
      ObservationV1 next) {
    int status = response.getStatus();
    if (status != sxb.protocol.LiveStatus.APPLIED
        && status != sxb.protocol.LiveStatus.REPLAYED
        && status != sxb.protocol.LiveStatus.REJECTED) {
      throw envelopeFailure(operation.label + " returned an unsupported order status");
    }
    if (status == sxb.protocol.LiveStatus.REJECTED) {
      if (result.commandStatus != OrderCommandStatusV1.REJECTED
          && result.commandStatus != OrderCommandStatusV1.RECOVERY_REQUIRED) {
        throw envelopeFailure("rejected envelope requires a failed order result");
      }
      requireSameTypedObservation(before, next, "order rejection");
    } else {
      if (status == sxb.protocol.LiveStatus.REPLAYED
          && result.commandStatus != OrderCommandStatusV1.REPLAYED) {
        throw envelopeFailure("replayed envelope requires a replayed order result");
      }
      if (status == sxb.protocol.LiveStatus.APPLIED) {
        boolean valid =
            operation == OrderOperation.SUBMIT
                ? result.commandStatus == OrderCommandStatusV1.ACCEPTED
                    || result.commandStatus == OrderCommandStatusV1.UPDATED
                : result.commandStatus == OrderCommandStatusV1.CANCELLED
                    || result.commandStatus == OrderCommandStatusV1.EXPIRED
                    || result.commandStatus == OrderCommandStatusV1.UPDATED;
        if (!valid) {
          throw envelopeFailure(operation.label + " result status is invalid");
        }
      }
      if (result.readView != null) {
        if (operation == OrderOperation.SUBMIT) {
          requireSubmittedOrder(result.readView.order(), submission);
        } else {
          requireCancelledOrder(result.readView.order(), cancellation);
        }
      }
      requireMutationObservationBetween(
          before, next, status == sxb.protocol.LiveStatus.APPLIED, false);
    }
    observation = next;
  }

  void requireMutationObservation(ObservationV1 next, boolean applied, boolean allowClockAdvance) {
    requireMutationObservationBetween(observation, next, applied, allowClockAdvance);
  }

  void requireCatalogMutationObservation(
      ObservationV1 next, boolean changed, long expectedSequence) {
    requireHandleAndObservation(next);
    boolean sequenceAdvanced = next.sequence > observation.sequence;
    if (changed) {
      if (observation.sequence == Long.MAX_VALUE) {
        throw stateFenceFailure("sequence exhausted");
      }
      if (expectedSequence != observation.sequence || next.sequence != observation.sequence + 1L) {
        throw stateFenceFailure("product catalog mutation sequence is inconsistent");
      }
    } else if (next.sequence > observation.sequence) {
      if (observation.sequence == Long.MAX_VALUE
          || next.sequence != observation.sequence + 1L
          || expectedSequence == Long.MAX_VALUE
          || expectedSequence + 1L != next.sequence) {
        throw stateFenceFailure("product catalog replay sequence is inconsistent");
      }
    } else if (next.sequence < observation.sequence) {
      throw stateFenceFailure("product catalog replay sequence is inconsistent");
    } else if (expectedSequence != observation.sequence
        && (expectedSequence == Long.MAX_VALUE || expectedSequence + 1L != observation.sequence)) {
      throw stateFenceFailure("product catalog replay fence is stale");
    }
    if (!observation.generation.equals(next.generation)
        || observation.dayId != next.dayId
        || observation.tick != next.tick
        || observation.ledgerTick != next.ledgerTick) {
      throw stateFenceFailure("product catalog mutation changed the runtime clock");
    }
    if (changed || sequenceAdvanced) {
      if (observation.stateHash.equals(next.stateHash)) {
        throw stateFenceFailure("product catalog mutation advanced without changing state hash");
      }
    } else if (!observation.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure(
          "product catalog mutation changed state hash without sequence progress");
    }
  }

  static void requireCatalogMutationObservation(
      ObservationV1 before, ObservationV1 next, boolean changed, long expectedSequence) {
    if (before == null || next == null) {
      throw stateFenceFailure("dividend mutation observation is missing");
    }
    boolean sequenceAdvanced = next.sequence > before.sequence;
    if (changed) {
      if (before.sequence == Long.MAX_VALUE
          || expectedSequence != before.sequence
          || next.sequence != before.sequence + 1L) {
        throw stateFenceFailure("dividend mutation sequence is inconsistent");
      }
    } else if (next.sequence > before.sequence) {
      if (before.sequence == Long.MAX_VALUE
          || next.sequence != before.sequence + 1L
          || expectedSequence == Long.MAX_VALUE
          || expectedSequence + 1L != next.sequence) {
        throw stateFenceFailure("dividend replay sequence is inconsistent");
      }
    } else if (next.sequence < before.sequence) {
      throw stateFenceFailure("dividend replay sequence is inconsistent");
    } else if (expectedSequence != before.sequence
        && (expectedSequence == Long.MAX_VALUE || expectedSequence + 1L != before.sequence)) {
      throw stateFenceFailure("dividend replay fence is stale");
    }
    if (!before.generation.equals(next.generation)
        || before.dayId != next.dayId
        || before.tick != next.tick
        || before.ledgerTick != next.ledgerTick) {
      throw stateFenceFailure("dividend mutation changed the runtime clock");
    }
    if (changed || sequenceAdvanced) {
      if (before.stateHash.equals(next.stateHash)) {
        throw stateFenceFailure("dividend mutation advanced without changing state hash");
      }
    } else if (!before.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure("dividend mutation changed state hash without sequence progress");
    }
  }

  void requireTerminationObservation(ObservationV1 next, boolean applied, long expectedSequence) {
    if (applied) {
      if (expectedSequence != observation.sequence) {
        throw stateFenceFailure("applied termination used a stale sequence fence");
      }
      requireMutationObservation(next, true, false);
      return;
    }
    requireHandleAndObservation(next);
    if (!observation.generation.equals(next.generation)
        || expectedSequence > observation.sequence
        || next.sequence < observation.sequence) {
      throw stateFenceFailure("termination replay observation is inconsistent");
    }
    if (next.sequence == observation.sequence
        && (!observation.stateHash.equals(next.stateHash)
            || observation.dayId != next.dayId
            || observation.tick != next.tick)) {
      throw stateFenceFailure("termination replay changed state without sequence progress");
    }
  }

  long currentSequence() {
    requireOwnerThread();
    requireOpen();
    return observation.sequence;
  }

  void requireOwnerThread() {
    requireOwnerThreadOnly();
    if (quarantinedAfterWorkerTimeout) {
      throw workerTimeoutFailure();
    }
    drainPendingAsyncAdvanceOnOwnerThread();
  }

  private void requireOwnerThreadOnly() {
    if (Thread.currentThread() != ownerThread) {
      throw new LiveRuntimeClientException(
          THREAD_DIAGNOSTIC,
          "",
          "live-runtime client used off its owner thread",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  void requireOpen() {
    requireOwnerThread();
    if (closed) {
      throw new LiveRuntimeClientException(
          CLOSED_DIAGNOSTIC,
          "",
          "live-runtime client is closed",
          null,
          null,
          LiveRuntimeErrorContractV1.hostLifecycleFailure());
    }
  }

  /**
   * 以显式不可变上下文执行一次 live 请求；该上下文只消费一次。
   *
   * <p>调用方应从失败异常取得 operationContext，并用 {@link LiveRuntimeOperationContextV1#retry()} 为原样重试递增
   * attempt。
   */
  public <T> T withOperationContext(
      LiveRuntimeOperationContextV1 context, java.util.function.Supplier<T> action) {
    requireOwnerThread();
    requireOpen();
    Objects.requireNonNull(action, "action");
    return typedCore.withOperationContext(context, action);
  }

  void resynchronizeCommodityMutation(RuntimeException failure) {
    try {
      resynchronizeObservationAfterUncertainMutation();
    } catch (RuntimeException resyncFailure) {
      failure.addSuppressed(resyncFailure);
    }
  }

  /** 将本地 observation 收敛到 typed 核心已经验证的响应状态，只允许同一状态哈希内前进一步。 */
  void resynchronizeObservationAfterUncertainMutation() {
    ObservationV1 next = typedCore.observation();
    long maximumSequence =
        observation.sequence == Long.MAX_VALUE ? Long.MAX_VALUE : observation.sequence + 1L;
    if (!observation.generation.equals(next.generation)
        || observation.dayId != next.dayId
        || observation.tick != next.tick
        || !observation.stateHash.equals(next.stateHash)
        || next.sequence < observation.sequence
        || next.sequence > maximumSequence) {
      throw stateFenceFailure("observation resync changed runtime state");
    }
    observation = next;
  }

  static OrderReasonCode parseOrderReasonOrRecovery(String value) {
    return LiveRuntimeDomainTypedMappingV1.parseOrderReasonOrRecovery(value);
  }

  @Override
  public OrderPreviewV1 preview(OrderSubmissionCommandV1 command) {
    return ordersDomain.preview(command);
  }

  /**
   * 在不修改状态的前提下预检一个 fenced 提交。
   *
   * @param command 已验证订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配预检
   */
  public OrderPreviewResultV1 preview(OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.preview(command, expectedSequence);
  }

  /**
   * 在当前权威 sequence 下预检一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @return 强类型领域预览
   */
  public OrderPreviewV1 previewMarginLong(OrderSubmissionCommandV1 command) {
    return ordersDomain.previewMarginLong(command);
  }

  /**
   * 在显式 sequence fence 下预检一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配预检
   */
  public OrderPreviewResultV1 previewMarginLong(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.previewMarginLong(command, expectedSequence);
  }

  /** 在当前权威 sequence 下预览一笔股票空头买入回补。 */
  public OrderPreviewResultV1 previewCloseShort(OrderSubmissionCommandV1 command) {
    return ordersDomain.previewCloseShort(command);
  }

  /** 在显式 sequence fence 下预览一笔股票空头买入回补。 */
  public OrderPreviewResultV1 previewCloseShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.previewCloseShort(command, expectedSequence);
  }

  /** 在当前权威 sequence 下预览一笔股票空头开仓。 */
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    return ordersDomain.previewOpenShort(command);
  }

  /** 在显式 sequence fence 下预览一笔股票空头开仓。 */
  public StockShortPreviewV1 previewOpenShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.previewOpenShort(command, expectedSequence);
  }

  /** 在当前权威 sequence 下提交一笔股票空头开仓委托。 */
  public OrderResultV1 submitOpenShort(OrderSubmissionCommandV1 command) {
    return ordersDomain.submitOpenShort(command);
  }

  /** 在显式 sequence fence 下提交一笔股票空头开仓委托。 */
  public OrderCommandResultV1 submitOpenShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.submitOpenShort(command, expectedSequence);
  }

  @Override
  public OrderResultV1 submit(OrderSubmissionCommandV1 command) {
    return ordersDomain.submit(command);
  }

  /**
   * 提交一个 fenced 订单。
   *
   * @param command 已验证订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  public OrderCommandResultV1 submit(OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.submit(command, expectedSequence);
  }

  /**
   * 在当前权威 sequence 下提交一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @return 强类型领域结果
   */
  public OrderResultV1 submitMarginLong(OrderSubmissionCommandV1 command) {
    return ordersDomain.submitMarginLong(command);
  }

  /**
   * 在显式 sequence fence 下提交一笔保证金多头订单。
   *
   * @param command 已验证的买入订单意图
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  public OrderCommandResultV1 submitMarginLong(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.submitMarginLong(command, expectedSequence);
  }

  /** 在当前权威 sequence 下提交一笔股票空头买入回补。 */
  public OrderResultV1 submitCloseShort(OrderSubmissionCommandV1 command) {
    return ordersDomain.submitCloseShort(command);
  }

  /** 在显式 sequence fence 下提交一笔股票空头买入回补。 */
  public OrderCommandResultV1 submitCloseShort(
      OrderSubmissionCommandV1 command, long expectedSequence) {
    return ordersDomain.submitCloseShort(command, expectedSequence);
  }

  @Override
  public OrderResultV1 cancel(OrderCancelCommandV1 command) {
    return ordersDomain.cancel(command);
  }

  /**
   * 撤销或过期一个 fenced 订单。
   *
   * @param command 已验证终止命令
   * @param expectedSequence 显式权威 sequence fence
   * @return 完整强类型适配结果
   */
  public OrderCommandResultV1 cancel(OrderCancelCommandV1 command, long expectedSequence) {
    return ordersDomain.cancel(command, expectedSequence);
  }

  /** 在当前权威 sequence 下召回借券合同。 */
  public BorrowRecallResultV1 recallBorrow(
      String accountId, String borrowId, long recallTick, long buyInWindowTicks) {
    return riskDomain.recallBorrow(accountId, borrowId, recallTick, buyInWindowTicks);
  }

  /** 在显式 sequence fence 下召回借券合同。 */
  public BorrowRecallResultV1 recallBorrow(
      String accountId,
      String borrowId,
      long recallTick,
      long buyInWindowTicks,
      long expectedSequence) {
    return riskDomain.recallBorrow(
        accountId, borrowId, recallTick, buyInWindowTicks, expectedSequence);
  }

  /** 在当前权威 sequence 下执行强制买券。 */
  public BuyInResultV1 executeBuyIn(
      String accountId, String borrowId, String evidenceHash, long executionTick) {
    return riskDomain.executeBuyIn(accountId, borrowId, evidenceHash, executionTick);
  }

  /** 在显式 sequence fence 下执行强制买券。 */
  public BuyInResultV1 executeBuyIn(
      String accountId,
      String borrowId,
      String evidenceHash,
      long executionTick,
      long expectedSequence) {
    return riskDomain.executeBuyIn(
        accountId, borrowId, evidenceHash, executionTick, expectedSequence);
  }

  /** 在当前权威 sequence 下为一个活动借券合同计提当前游戏日费用。 */
  public BorrowFeeAccrualResultV1 accrueBorrowFee(String accountId, String borrowId, long gameDay) {
    return riskDomain.accrueBorrowFee(accountId, borrowId, gameDay);
  }

  /** 在显式 sequence fence 下为一个活动借券合同计提当前游戏日费用。 */
  public BorrowFeeAccrualResultV1 accrueBorrowFee(
      String accountId, String borrowId, long gameDay, long expectedSequence) {
    return riskDomain.accrueBorrowFee(accountId, borrowId, gameDay, expectedSequence);
  }

  /** 在当前权威 sequence 下使用自由现金偿还无担保债务。 */
  public DebtRepaymentResultV1 repayDebt(String accountId, Money amount, String idempotencyKey) {
    return riskDomain.repayDebt(accountId, amount, idempotencyKey);
  }

  /** 在显式 sequence fence 下使用自由现金偿还无担保债务。 */
  public DebtRepaymentResultV1 repayDebt(
      String accountId, Money amount, String idempotencyKey, long expectedSequence) {
    return riskDomain.repayDebt(accountId, amount, idempotencyKey, expectedSequence);
  }

  /**
   * 在当前 observation 下读取一个股票风险投影。
   *
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @return 不可变强类型风险投影
   */
  public RiskReadResultV1 readRisk(String accountId, String riskPolicyId) {
    return riskDomain.readRisk(accountId, riskPolicyId);
  }

  /**
   * 在当前 generation 和显式 sequence 下读取一个股票风险投影。
   *
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @param expectedSequence 显式 sequence fence
   * @return 不可变强类型风险投影
   */
  public RiskReadResultV1 readRisk(String accountId, String riskPolicyId, long expectedSequence) {
    return riskDomain.readRisk(accountId, riskPolicyId, expectedSequence);
  }

  /** 在当前 observation 下读取风险结果和 Rust 风险账户投影。 */
  public RiskReadResultV1 readRiskWithAccountProjection(
      String accountId, String riskPolicyId, String borrowInstrumentId) {
    return riskDomain.readRiskWithAccountProjection(accountId, riskPolicyId, borrowInstrumentId);
  }

  /**
   * 读取一个股票风险投影，不修改 handle，也不缓存新的 observation。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @param riskPolicyId 风险策略身份
   * @return 不可变强类型风险投影
   */
  public RiskReadResultV1 readRisk(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String riskPolicyId) {
    return riskDomain.readRisk(expectedGeneration, expectedSequence, accountId, riskPolicyId);
  }

  /**
   * 读取当前 observation 下的股票借券池。
   *
   * @param accountId 可选账户过滤，空值表示全部合同
   * @param instrumentId 可选标的过滤，空值表示全部池
   * @return 不可变借券池和合同视图
   */
  public List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId) {
    return riskDomain.readBorrowPools(accountId, instrumentId);
  }

  /**
   * 在显式 sequence 下读取股票借券池。
   *
   * @param accountId 可选账户过滤
   * @param instrumentId 可选标的过滤
   * @param expectedSequence 显式 sequence fence
   * @return 不可变借券池和合同视图
   */
  public List<StockBorrowPoolViewV1> readBorrowPools(
      String accountId, String instrumentId, long expectedSequence) {
    return riskDomain.readBorrowPools(accountId, instrumentId, expectedSequence);
  }

  /**
   * 读取股票借券池，不推进 sequence，也不缓存新的 observation。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 可选账户过滤
   * @param instrumentId 可选标的过滤
   * @return 不可变借券池和合同视图
   */
  public List<StockBorrowPoolViewV1> readBorrowPools(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId) {
    return riskDomain.readBorrowPools(
        expectedGeneration, expectedSequence, accountId, instrumentId);
  }

  /**
   * 在显式 sequence fence 下安装或替换 canonical 产品目录。
   *
   * @param catalogSnapshot Rust 版本化二进制产品目录快照
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已安装或未变化的强类型结果
   */
  public ProductCatalogMutationResultV1 installProductCatalog(
      byte[] catalogSnapshot, long expectedSequence) {
    return marketDomain.installProductCatalog(catalogSnapshot, expectedSequence);
  }

  /** 以生成 typed ABI031 请求提交主线程产品目录观察。 */
  public ProductCatalogMutationResultV1 observeProductCatalog(
      sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T request, long expectedSequence) {
    return marketDomain.observeProductCatalog(request, expectedSequence);
  }

  /** 以生成 typed ABI032 请求替换产品目录全部指数定义。 */
  public ProductCatalogMutationResultV1 replaceProductIndices(
      sxb.protocol.SxbOp032ReplaceProductIndicesRequestV1T request, long expectedSequence) {
    return marketDomain.replaceProductIndices(request, expectedSequence);
  }

  /**
   * 读取当前商品主力合约派生视图，不推进 sequence。
   *
   * @param policy 强类型商品合约周期策略
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 产品目录存在时的强类型当前合约视图
   */
  public Optional<CurrentCommodityContractsViewV1> readCurrentCommodityContracts(
      sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T policy, long expectedSequence) {
    return marketDomain.readCurrentCommodityContracts(policy, expectedSequence);
  }

  /**
   * 读取同一 handle 上当前已提交 product catalog 与 commodity quotes，形成后续商品命令的
   * generation/sequence/day/tick/state-hash 引用。该引用不包含快照正文，不推进 sequence。
   *
   * @return 当前商品市场证据引用
   */
  public CommodityMarketReferenceV1 commodityMarketReference() {
    return marketDomain.commodityMarketReference();
  }

  /** 预览商品 LONG 开仓，不修改 book、账本或 sequence。 */
  public CommodityTradePreviewV1 previewCommodityOpen(
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    return marketDomain.previewCommodityOpen(
        accountId, sourceModId, commodityId, quantityUnits, market);
  }

  /** 预览商品 LONG FIFO 平仓，不修改 book、账本或 sequence。 */
  public CommodityTradePreviewV1 previewCommodityClose(
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    return marketDomain.previewCommodityClose(
        accountId, contractInstrumentId, quantityUnits, market);
  }

  /** 提交商品 LONG 全额现金开仓。 */
  public CommodityTradeResultV1 openCommodityPosition(
      String requestId,
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    return marketDomain.openCommodityPosition(
        requestId, accountId, sourceModId, commodityId, quantityUnits, market);
  }

  /** 提交商品 LONG FIFO 平仓。 */
  public CommodityTradeResultV1 closeCommodityPosition(
      String requestId,
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    return marketDomain.closeCommodityPosition(
        requestId, accountId, contractInstrumentId, quantityUnits, market);
  }

  /** 使用 handle 当前认证报价标记一组已持有商品合约。 */
  public CommodityMarkResultV1 markCommodityContracts(
      List<String> contractInstrumentIds, CommodityMarketReferenceV1 market) {
    return marketDomain.markCommodityContracts(contractInstrumentIds, market);
  }

  /** 使用 handle 当前认证最终报价结算一个到期商品合约的全部账户。 */
  public CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    return marketDomain.settleCommodityExpiry(requestId, contractInstrumentId, market);
  }

  /** 读取商品持仓、到期记录和公开 mark；不推进 sequence。 */
  public CommodityBookViewV1 readCommodityBook(
      String accountId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    return marketDomain.readCommodityBook(accountId, contractInstrumentId, market);
  }

  /** 以生成 typed ABI034 请求提交主线程商品公开报价观测。 */
  public ProductQuoteMutationResultV1 observeProductQuotes(
      sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T request, long expectedSequence) {
    return marketDomain.observeProductQuotes(request, expectedSequence);
  }

  /** 从版本化二进制快照安装商品报价，catalog 哈希保持显式绑定。 */
  public ProductQuoteMutationResultV1 installProductQuotes(
      byte[] quoteSnapshot, String catalogStateHash, long expectedSequence) {
    return marketDomain.installProductQuotes(quoteSnapshot, catalogStateHash, expectedSequence);
  }

  /**
   * 读取全部商品最新报价，不推进 sequence。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型视图
   */
  public Optional<ProductQuotesViewV1> readProductQuotes(long expectedSequence) {
    return marketDomain.readProductQuotes(expectedSequence);
  }

  /**
   * 读取单个商品最新报价和指定数量的日线尾部。
   *
   * @param sourceModId 商品来源 Mod
   * @param commodityId 来源内商品 ID
   * @param historyDays 返回的最近日线数量，范围 0 到 8192
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型视图
   */
  public Optional<ProductQuotesViewV1> readProductQuotes(
      String sourceModId, String commodityId, int historyDays, long expectedSequence) {
    return marketDomain.readProductQuotes(sourceModId, commodityId, historyDays, expectedSequence);
  }

  /**
   * 读取完整 canonical 商品报价快照，供 HISTORY owner 保存。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型快照
   */
  public Optional<ProductQuoteSnapshotViewV1> readProductQuoteSnapshot(long expectedSequence) {
    return marketDomain.readProductQuoteSnapshot(expectedSequence);
  }

  /**
   * 使用当前已提交股票报价计算产品目录中的全部指数水平。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 指数水平视图；缺少成分时单项返回 UNAVAILABLE
   */
  public Optional<ProductIndexLevelsViewV1> readProductIndexLevels(long expectedSequence) {
    return marketDomain.readProductIndexLevels(expectedSequence);
  }

  /**
   * 读取指定标的最近一段已认证官方日收盘。
   *
   * @param instrumentId 稳定标的身份
   * @param throughGameDay 包含在内的截止游戏日
   * @param targetWindowDays 任意正整数窗口大小
   * @return 严格排序的认证历史
   */
  public OfficialCloseHistoryViewV1 readOfficialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    return marketDomain.readOfficialCloseHistory(instrumentId, throughGameDay, targetWindowDays);
  }

  /**
   * 读取各工具当前日消耗，不构造或解析 canonical snapshot。
   *
   * @return 工具身份到已提交日消耗单位的不可变映射
   */
  public Map<String, Long> dayConsumedByInstrument() {
    return marketDomain.dayConsumedByInstrument();
  }

  /**
   * 查询指定账户是否已提交某笔账本交易，不读取完整 canonical snapshot。
   *
   * @param accountId 账户身份
   * @param transactionId 账本交易身份
   * @return 已提交时为 {@code true}
   */
  public boolean hasCommittedTransaction(String accountId, String transactionId) {
    return marketDomain.hasCommittedTransaction(accountId, transactionId);
  }

  /**
   * 在当前 generation 和显式 sequence fence 下读取产品目录。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 目录存在时的强类型视图；不存在时为空
   */
  public Optional<ProductCatalogViewV1> readProductCatalog(long expectedSequence) {
    return marketDomain.readProductCatalog(expectedSequence);
  }

  /**
   * 在显式 generation/sequence fence 下读取产品目录。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @return 目录存在时的强类型视图；不存在时为空
   */
  public Optional<ProductCatalogViewV1> readProductCatalog(
      GenerationId expectedGeneration, long expectedSequence) {
    return marketDomain.readProductCatalog(expectedGeneration, expectedSequence);
  }

  /**
   * 执行一条严格 canonical 的基金领域命令。
   *
   * @param request 不包含 generation/sequence 的强类型基金命令
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金命令结果
   */
  public FundCommandResultV1 executeFundCommand(
      sxb.protocol.SxbOp039FundCommandRequestV1T request, long expectedSequence) {
    return corporateDomain.executeFundCommand(request, expectedSequence);
  }

  /**
   * 安装一个经过 Rust 校验的 canonical 基金 runtime 快照。
   *
   * @param runtimeSnapshot 版本化二进制基金 runtime 快照
   * @return runtime 安装结果
   */
  public FundCommandResultV1 installFundRuntimeSnapshot(byte[] runtimeSnapshot) {
    return corporateDomain.installFundRuntimeSnapshot(runtimeSnapshot);
  }

  /**
   * 用固定双产品定义和当前服务时钟初始化基金 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceTick 初始服务 tick
   * @param serviceDay 初始服务日
   * @param indexId 综合指数身份
   * @param moneyMarketPolicyId 货币基金估值策略身份
   * @return runtime 初始化结果
   */
  public FundCommandResultV1 initializeStage5FundRuntime(
      String runtimeId,
      long serviceTick,
      long serviceDay,
      String indexId,
      String moneyMarketPolicyId) {
    return corporateDomain.initializeStage5FundRuntime(
        runtimeId, serviceTick, serviceDay, indexId, moneyMarketPolicyId);
  }

  /**
   * 推进基金服务时钟并处理到期确认和结算准备。
   *
   * @param serviceTick 新服务 tick
   * @param serviceDay 新服务日
   * @return 服务推进结果
   */
  public FundCommandResultV1 advanceFundServiceClock(long serviceTick, long serviceDay) {
    return corporateDomain.advanceFundServiceClock(serviceTick, serviceDay);
  }

  /**
   * 发布认证的综合指数收盘 NAV。
   *
   * @param fundId 基金身份
   * @param cutoffTick NAV 截止 tick
   * @param publishedTick NAV 发布 tick
   * @param navRaw 官方 NAV 原始定点值
   * @param sourceIndexId 指数身份
   * @param certifiedSnapshotId 认证快照身份
   * @param sourceVersion 来源版本
   * @return NAV 发布结果
   */
  public FundCommandResultV1 publishCompositeIndexFundNav(
      String fundId,
      long cutoffTick,
      long publishedTick,
      long navRaw,
      String sourceIndexId,
      String certifiedSnapshotId,
      String sourceVersion) {
    return corporateDomain.publishCompositeIndexFundNav(
        fundId,
        cutoffTick,
        publishedTick,
        navRaw,
        sourceIndexId,
        certifiedSnapshotId,
        sourceVersion);
  }

  /**
   * 发布认证的货币基金估值 NAV。
   *
   * @param fundId 基金身份
   * @param cutoffTick NAV 截止 tick
   * @param publishedTick NAV 发布 tick
   * @param navRaw 官方 NAV 原始定点值
   * @param sourcePolicyId 估值策略身份
   * @param valuationId 认证估值身份
   * @param sourceVersion 来源版本
   * @return NAV 发布结果
   */
  public FundCommandResultV1 publishMoneyMarketFundNav(
      String fundId,
      long cutoffTick,
      long publishedTick,
      long navRaw,
      String sourcePolicyId,
      String valuationId,
      String sourceVersion) {
    return corporateDomain.publishMoneyMarketFundNav(
        fundId, cutoffTick, publishedTick, navRaw, sourcePolicyId, valuationId, sourceVersion);
  }

  /**
   * 提交基金申购订单。
   *
   * @param accountId 账户身份
   * @param fundId 基金身份
   * @param clientRequestId 稳定客户端请求身份
   * @param amountMinorUnits 申购金额 minor units
   * @return 订单提交结果
   */
  public FundCommandResultV1 submitFundSubscription(
      String accountId, String fundId, String clientRequestId, long amountMinorUnits) {
    return corporateDomain.submitFundSubscription(
        accountId, fundId, clientRequestId, amountMinorUnits);
  }

  /**
   * 提交基金赎回订单。
   *
   * @param accountId 账户身份
   * @param fundId 基金身份
   * @param clientRequestId 稳定客户端请求身份
   * @param units 赎回份额
   * @return 订单提交结果
   */
  public FundCommandResultV1 submitFundRedemption(
      String accountId, String fundId, String clientRequestId, long units) {
    return corporateDomain.submitFundRedemption(accountId, fundId, clientRequestId, units);
  }

  /**
   * 取消尚未进入禁止取消状态的基金订单。
   *
   * @param orderId 订单身份
   * @param reasonCode 稳定原因码
   * @return 取消结果
   */
  public FundCommandResultV1 cancelFundOrder(String orderId, String reasonCode) {
    return corporateDomain.cancelFundOrder(orderId, reasonCode);
  }

  /**
   * 在不移动服务时钟的前提下处理已到期确认窗口。
   *
   * @param fundId 基金身份
   * @param cutoffTick 当前窗口截止 tick
   * @return 窗口确认结果
   */
  public FundCommandResultV1 confirmFundWindow(String fundId, long cutoffTick) {
    return corporateDomain.confirmFundWindow(fundId, cutoffTick);
  }

  /**
   * 准备基金订单的结算 intent；本方法不修改账本或钱包。
   *
   * @param orderId 已确认订单身份
   * @return 结算 intent
   */
  public FundCommandResultV1 prepareFundSettlement(String orderId) {
    return corporateDomain.prepareFundSettlement(orderId);
  }

  /**
   * 在外部账本已提交后回报基金结算完成。
   *
   * @param orderId 基金订单身份
   * @param ledgerTransactionId 已提交账本交易身份
   * @return 结算完成结果
   */
  public FundCommandResultV1 markFundOrderSettled(String orderId, String ledgerTransactionId) {
    return corporateDomain.markFundOrderSettled(orderId, ledgerTransactionId);
  }

  /**
   * 开始基金终止等待流程。
   *
   * @param fundId 基金身份
   * @param terminationId 终止流程身份
   * @return 终止开始结果
   */
  public FundCommandResultV1 beginFundTermination(String fundId, String terminationId) {
    return corporateDomain.beginFundTermination(fundId, terminationId);
  }

  /**
   * 使用已验证最终 NAV 完成基金终止。
   *
   * @param fundId 基金身份
   * @param terminationId 终止流程身份
   * @param finalNavSnapshotId 最终 NAV 快照身份
   * @return 终止完成结果
   */
  public FundCommandResultV1 completeFundTermination(
      String fundId, String terminationId, String finalNavSnapshotId) {
    return corporateDomain.completeFundTermination(fundId, terminationId, finalNavSnapshotId);
  }

  /**
   * 读取 canonical 基金 runtime 快照。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 基金 runtime 快照；尚未安装时为空
   */
  public Optional<FundSnapshotViewV1> readFundSnapshot(long expectedSequence) {
    return corporateDomain.readFundSnapshot(expectedSequence);
  }

  /**
   * 读取基金定义、订单和生命周期视图。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @param orderId 可选订单过滤
   * @return 基金视图；尚未注册基金时为空
   */
  public Optional<FundViewV1> readFundView(long expectedSequence, String orderId) {
    return corporateDomain.readFundView(expectedSequence, orderId);
  }

  /**
   * 安装经过 Rust 校验的 canonical 分红 runtime 快照。
   *
   * @param runtimeSnapshot 版本化二进制分红 runtime 快照
   * @return runtime 安装结果
   */
  public DividendRuntimeMutationV1 installDividendRuntimeSnapshot(byte[] runtimeSnapshot) {
    return corporateDomain.installDividendRuntimeSnapshot(runtimeSnapshot);
  }

  /**
   * 初始化一个空分红 runtime。
   *
   * @param runtimeId 稳定 runtime 身份
   * @param serviceDay 可选初始服务日
   * @return runtime 初始化结果
   */
  public DividendRuntimeMutationV1 initializeDividendRuntime(String runtimeId, Long serviceDay) {
    return corporateDomain.initializeDividendRuntime(runtimeId, serviceDay);
  }

  /**
   * 注册一份现金分红公告。
   *
   * @return 公告注册结果
   */
  public DividendActionMutationV1 registerDividendAction(
      String actionId,
      String companyId,
      String instrumentId,
      long announceDay,
      long recordDay,
      long exDay,
      long payDay,
      long amountPerShareMinorUnits) {
    return corporateDomain.registerDividendAction(
        actionId,
        companyId,
        instrumentId,
        announceDay,
        recordDay,
        exDay,
        payDay,
        amountPerShareMinorUnits);
  }

  /**
   * 在记录日前取消分红公告。
   *
   * @param actionId 公告身份
   * @return 公告取消结果
   */
  public DividendActionMutationV1 cancelDividendAction(String actionId) {
    return corporateDomain.cancelDividendAction(actionId);
  }

  /**
   * 推进分红服务日。
   *
   * @param serviceDay 新服务日
   * @return 服务日推进结果
   */
  public DividendAdvanceResultV1 advanceDividendServiceDay(long serviceDay) {
    return corporateDomain.advanceDividendServiceDay(serviceDay);
  }

  /**
   * 在记录日冻结持仓并生成 claim。
   *
   * @param actionId 公告身份
   * @param recordDay 精确记录日
   * @param positions 不可变记录日持仓
   * @return 冻结结果
   */
  public DividendFreezeResultV1 freezeDividendRecordDay(
      String actionId, long recordDay, DividendPositionSnapshotV1 positions) {
    return corporateDomain.freezeDividendRecordDay(actionId, recordDay, positions);
  }

  /**
   * 请 Rust 判定当前游戏日回调是否关闭月度周期，并在关闭时登记原版月报的唯一入账域。
   *
   * @param gameDay 非负宿主观察日
   * @param monthBoundaryObserved 本次刷新是否首次观察到宿主周期或月份切换
   * @param accountId 月报所属账户
   * @param signedUnitsByInstrument 按标的净持仓
   * @param cleanMarksByInstrument 按标的已提交洁净价
   * @return Rust 已计算的周期与投影
   */
  public MonthlyReportDividendClaimV1 claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    return corporateDomain.claimMonthlyReportDividendIncome(
        gameDay, monthBoundaryObserved, accountId, signedUnitsByInstrument, cleanMarksByInstrument);
  }

  /** 只读投影月报自动股息，不登记 claim、不写月报。 */
  public MonthlyReportDividendClaimV1 previewMonthlyReportDividendIncome(
      long gameDay,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    return corporateDomain.previewMonthlyReportDividendIncome(
        gameDay, accountId, signedUnitsByInstrument, cleanMarksByInstrument);
  }

  /**
   * 读取当前公告的支付批次；不提交账本。
   *
   * @param actionId 公告身份
   * @return 支付批次结果
   */
  public DividendPaymentBatchV1 prepareDividendPaymentBatch(String actionId) {
    return corporateDomain.prepareDividendPaymentBatch(actionId);
  }

  /**
   * 结算一个 claim。请求只携带 claimId，金额由 Rust 当前 payment item 决定。
   *
   * @param claimId claim 身份
   * @return 账本结算结果
   */
  public DividendPaymentSettlementV1 settleDividendPayment(String claimId) {
    return corporateDomain.settleDividendPayment(claimId);
  }

  /**
   * 读取 canonical 分红 runtime 快照。
   *
   * @param expectedSequence 最后观察到的 sequence
   * @return 尚未安装 runtime 时为空
   */
  public Optional<DividendSnapshotViewV1> readDividendSnapshot(long expectedSequence) {
    return corporateDomain.readDividendSnapshot(expectedSequence);
  }

  /**
   * 读取公告、claim、支付回执和当前 payment item。
   *
   * @param expectedSequence 最后观察到的 sequence
   * @param activeScenario 可选的 UI 场景名称
   * @return 尚未安装 runtime 时为空
   */
  public Optional<DividendViewV1> readDividendView(long expectedSequence, String activeScenario) {
    return corporateDomain.readDividendView(expectedSequence, activeScenario);
  }

  /** 以生成 typed ABI100 请求执行公司生命周期命令并校验完整快照结果。 */
  public CompanyLifecycleCommandResultV1 invokeCompanyLifecycleCommand(
      sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request) {
    return corporateDomain.invokeCompanyLifecycleCommand(request);
  }

  /** 以生成 typed ABI101 请求读取公司生命周期快照。 */
  public Optional<CompanyLifecycleSnapshotResultV1> readCompanyLifecycleSnapshotTyped(
      long expectedSequence) {
    return corporateDomain.readCompanyLifecycleSnapshotTyped(expectedSequence);
  }

  /** 以生成 typed ABI159 读取公司日观察所需的最小状态与停产账本。 */
  public CompanyDailyObservationContextV1 readCompanyDailyObservationContextTyped(
      long expectedSequence) {
    return corporateDomain.readCompanyDailyObservationContextTyped(expectedSequence);
  }

  /** 以生成 typed ABI161 按需读取公司历史新闻档案。 */
  public Optional<CompanyNewsArchiveSnapshotV1> readCompanyNewsArchiveTyped(long expectedSequence) {
    return corporateDomain.readCompanyNewsArchiveTyped(expectedSequence);
  }

  /**
   * 对当前账户和标的执行一次全量 NPC 现金终止结算。
   *
   * <p>公司生命周期与终止计划仍由调用方在提交前完成校验；该命令负责 Rust 权威账户侧的最后一道
   * generation、day、tick、活动订单、持仓、费用、现金和账本闭包检查。相同终止命令与相同经济条款 会返回账本重放回执，不同条款复用同一幂等键会被拒绝。
   *
   * @param command 已冻结的终止结算命令
   * @param auditBatchIdentityHash Java termination-batch 合约派生的审计身份
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   * @return 已应用或重放的强类型结算回执；ledgerTransaction 为 Rust typed 对象，金额为 minor units、数量为 units
   */
  public TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut) {
    return corporateDomain.settleTermination(
        command, auditBatchIdentityHash, referencePrice, feeRate, fixedFee, explicitHaircut);
  }

  /**
   * 使用显式 sequence fence 执行终止结算。
   *
   * <p>首次执行仍要求 sequence 精确匹配。若同一账本交易已经提交，传入较旧的 sequence 只允许精确 重放并把客户端 observation
   * 受控追赶到原生当前值，不会再次修改账本或持仓。
   *
   * @param command 已冻结的终止结算命令
   * @param auditBatchIdentityHash Java termination-batch 合约派生的审计身份
   * @param referencePrice 已认证终止参考价
   * @param feeRate 比例终止费用率
   * @param fixedFee 固定终止费用
   * @param explicitHaircut 显式终止折价
   * @param expectedSequence 显式 sequence fence
   * @return 已应用或重放的强类型结算回执
   */
  public TerminationSettlementReceiptV1 settleTermination(
      TerminationSettlementCommandV1 command,
      String auditBatchIdentityHash,
      Price referencePrice,
      RatePpm feeRate,
      Money fixedFee,
      RateBps explicitHaircut,
      long expectedSequence) {
    return corporateDomain.settleTermination(
        command,
        auditBatchIdentityHash,
        referencePrice,
        feeRate,
        fixedFee,
        explicitHaircut,
        expectedSequence);
  }

  /**
   * 按幂等键读取持久化终止回执，不推进 handle sequence。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByIdempotencyKey(
      String accountId, String idempotencyKey) {
    return corporateDomain.terminationReceiptByIdempotencyKey(accountId, idempotencyKey);
  }

  /**
   * 使用显式 sequence fence 按幂等键读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param idempotencyKey 原终止命令幂等键
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByIdempotencyKey(
      String accountId, String idempotencyKey, long expectedSequence) {
    return corporateDomain.terminationReceiptByIdempotencyKey(
        accountId, idempotencyKey, expectedSequence);
  }

  /**
   * 按交易身份读取持久化终止回执，不推进 handle sequence。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByTransactionId(
      String accountId, String transactionId) {
    return corporateDomain.terminationReceiptByTransactionId(accountId, transactionId);
  }

  /**
   * 使用显式 sequence fence 按交易身份读取持久化终止回执。
   *
   * @param accountId 所属账户
   * @param transactionId 终止账本交易身份
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 回执视图；不存在时为空
   */
  public Optional<TerminationReceiptViewV1> terminationReceiptByTransactionId(
      String accountId, String transactionId, long expectedSequence) {
    return corporateDomain.terminationReceiptByTransactionId(
        accountId, transactionId, expectedSequence);
  }

  /** 将生成 typed ABI132 公开事件事实写入 Rust committed 状态。 */
  public PublicEventRecordResultV1 recordPublicEvent(
      sxb.protocol.SxbOp132RecordPublicEventRequestV1T request) {
    return corporateDomain.recordPublicEvent(request);
  }

  /**
   * 只读查询当前日与前一游戏日仍可参与市场信号的公开事件事实。
   *
   * @param currentDay 非负当前游戏日
   * @return 已校验的事件窗口；调用前后 observation 必须逐字段一致
   */
  public PublicEventsReadResultV1 readPendingPublicEvents(long currentDay) {
    return corporateDomain.readPendingPublicEvents(currentDay);
  }

  /** 读取生成 typed ABI133 请求对应的公开事件窗口。 */
  public PublicEventsReadResultV1 readPendingPublicEvents(
      sxb.protocol.SxbOp133ReadPendingPublicEventsRequestV1T request) {
    return corporateDomain.readPendingPublicEvents(request);
  }

  /**
   * 以单条 ABI123 命令执行 NPC 终止并映射回既有结算结果 DTO。
   *
   * @param accountId 玩家账户身份
   * @param instrumentId 已退市待结算股票身份
   * @param idempotencyKey 稳定 UI 幂等键
   * @return 已应用、重放、延迟、拒绝、冲突或需要恢复的结算结果
   */
  public TerminationSettlementResultV1 executeNpcTermination(
      String accountId, String instrumentId, String idempotencyKey) {
    return corporateDomain.executeNpcTermination(accountId, instrumentId, idempotencyKey);
  }

  /**
   * 在当前 observation 下读取一个账户视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @return 不可变强类型账户视图
   */
  public ReadViewResultV1 readView(String accountId, String instrumentId, String orderId) {
    return readDomain.readView(accountId, instrumentId, orderId);
  }

  /**
   * 在当前 generation 和显式 sequence 下读取一个账户视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @param expectedSequence 显式 sequence fence
   * @return 不可变强类型账户视图
   */
  public ReadViewResultV1 readView(
      String accountId, String instrumentId, String orderId, long expectedSequence) {
    return readDomain.readView(accountId, instrumentId, orderId, expectedSequence);
  }

  /**
   * 读取一个账户视图，不修改 handle，也不缓存新的 observation。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @return 不可变强类型账户视图
   */
  public ReadViewResultV1 readView(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId,
      String orderId) {
    return readDomain.readView(
        expectedGeneration, expectedSequence, accountId, instrumentId, orderId);
  }

  /** 在当前 observation 下读取 Rust 公司财务投影与估值缺口。 */
  public CompanyValuationReadViewV1 readCompanyValuation(CompanyValuationQueryV1 query) {
    return readDomain.readCompanyValuation(query);
  }

  /** 在显式 generation/sequence 栅栏下读取公司财务投影与估值缺口，不推进 handle。 */
  public CompanyValuationReadViewV1 readCompanyValuation(
      GenerationId expectedGeneration, long expectedSequence, CompanyValuationQueryV1 query) {
    return readDomain.readCompanyValuation(expectedGeneration, expectedSequence, query);
  }

  /**
   * 在当前 observation 下读取一个完整账户快照。
   *
   * @param accountId 账户身份
   * @return 带 canonical 证据的完整账户视图
   */
  public CashTradingAccountReadViewV1 accountSnapshot(String accountId) {
    return readDomain.accountSnapshot(accountId);
  }

  /** 在当前 observation 下读取账户快照并附带 Rust 生命周期终止就绪投影。 */
  public CashTradingAccountReadViewV1 accountSnapshot(
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    return readDomain.accountSnapshot(accountId, lifecycleMarkets);
  }

  /**
   * 读取一个完整账户快照，不修改 handle。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @return 带 canonical 证据的完整账户视图
   */
  public CashTradingAccountReadViewV1 accountSnapshot(
      GenerationId expectedGeneration, long expectedSequence, String accountId) {
    return readDomain.accountSnapshot(expectedGeneration, expectedSequence, accountId);
  }

  /** 在显式 generation/sequence 栅栏下读取账户快照和生命周期终止就绪投影。 */
  public CashTradingAccountReadViewV1 accountSnapshot(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lifecycleMarkets) {
    return readDomain.accountSnapshot(
        expectedGeneration, expectedSequence, accountId, lifecycleMarkets);
  }

  /**
   * 在当前 observation 下读取完整订单视图。
   *
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @param scope ALL、ACTIVE 或 TERMINAL
   * @return 带预占与事件历史的完整订单视图
   */
  public CashTradingOrderReadViewV1 orderSnapshot(
      String accountId, String instrumentId, String orderId, CashTradingOrderScopeV1 scope) {
    return readDomain.orderSnapshot(accountId, instrumentId, orderId, scope);
  }

  /**
   * 读取完整订单视图，不修改 handle。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @param accountId 账户身份
   * @param instrumentId 可选工具过滤条件
   * @param orderId 可选订单过滤条件
   * @param scope ALL、ACTIVE 或 TERMINAL
   * @return 带预占与事件历史的完整订单视图
   */
  public CashTradingOrderReadViewV1 orderSnapshot(
      GenerationId expectedGeneration,
      long expectedSequence,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 scope) {
    return readDomain.orderSnapshot(
        expectedGeneration, expectedSequence, accountId, instrumentId, orderId, scope);
  }

  /**
   * 在单一 committed 市场 owner 上以生成 typed ABI117 DTO 原子推进会话。
   *
   * @param request 生成 typed 市场推进请求
   * @return 已校验的 APPLIED、REPLAYED 或 REJECTED 推进结果
   */
  public AdvanceMarketSessionResultV1 advanceMarketSession(
      sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T request) {
    return readDomain.advanceMarketSession(request);
  }

  /**
   * 在同一 committed observation 下读取闭合宿主运行时快照。
   *
   * @param accountId 目标账户身份
   * @param riskPolicyId 风险策略身份
   * @return 只读市场、账户、订单、风险与公司投影
   */
  public HostRuntimeSnapshotResultV1 readHostRuntimeSnapshot(
      String accountId, String riskPolicyId) {
    return readDomain.readHostRuntimeSnapshot(accountId, riskPolicyId);
  }

  /** 读取下一市场日原始开盘观察所需的最小 lane carry 投影。 */
  public Map<String, MarketDayOpenCarryV1> readMarketDayOpenCarry() {
    return readDomain.readMarketDayOpenCarry();
  }

  /**
   * 以 typed ABI122 读取当前 committed 宿主快照中的战役开局配置二进制快照。
   *
   * @param accountId 目标账户身份
   * @param riskPolicyId 风险策略身份
   * @return Rust 生成的版本化二进制配置快照
   */
  public byte[] readCampaignStartConfigurationSnapshot(String accountId, String riskPolicyId) {
    return readDomain.readCampaignStartConfigurationSnapshot(accountId, riskPolicyId);
  }

  /**
   * 分页读取 Rust 已提交价格历史。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 单页样本数
   * @param beforeDayId 可选排他游标市场日
   * @param beforeTick 可选排他游标 tick
   * @return 单页价格样本
   */
  public HostRuntimePriceHistoryResultV1 readHostRuntimePriceHistory(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    return readHostRuntimePriceHistory(
        instrumentId, maximumSamples, beforeDayId, beforeTick, false);
  }

  /**
   * 分页读取 Rust 已提交价格历史，可选择日样本或日内细步轨迹。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 单页样本数
   * @param beforeDayId 可选排他游标市场日
   * @param beforeTick 可选排他游标 tick/路径步
   * @param includeIntraday true 读取日内轨迹，false 读取日历史
   * @return 单页价格样本
   */
  public HostRuntimePriceHistoryResultV1 readHostRuntimePriceHistory(
      String instrumentId,
      int maximumSamples,
      Long beforeDayId,
      Long beforeTick,
      boolean includeIntraday) {
    return readDomain.readHostRuntimePriceHistory(
        instrumentId, maximumSamples, beforeDayId, beforeTick, includeIntraday);
  }

  /**
   * 读取最新一页 Rust 已提交价格历史。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 单页样本数
   * @return 最新价格样本
   */
  public List<CommittedPriceSampleV1> readHostRuntimePriceHistory(
      String instrumentId, int maximumSamples) {
    return readDomain.readHostRuntimePriceHistory(instrumentId, maximumSamples);
  }

  /**
   * 导出完整 committed 状态的单个 sector_bourse.save 不透明快照文本。
   *
   * <p>该操作只读，不推进本地 observation；只有完整元数据和当前 observation 一致时才返回。
   *
   * @return 单 key 快照文本及其已校验元数据
   */
  public CommittedSnapshotExportResultV1 exportCommittedSnapshot() {
    return readDomain.exportCommittedSnapshot();
  }

  enum OrderOperation {
    SUBMIT("submit"),
    CANCEL("cancel");

    final String label;

    OrderOperation(String label) {
      this.label = label;
    }
  }

  /** 订单票据使用的现金或保证金多头融资口径。 */
  enum OrderFinancing {
    CASH,
    MARGIN_LONG,
    CLOSE_SHORT
  }

  /** 一个已完整校验的不可变 observation。 */
  public static final class ObservationV1 {
    final long sequence;
    final GenerationId generation;
    final long dayId;
    final long tick;
    final long ledgerTick;
    final String stateHash;
    final LiveRuntimeOperationContextV1 operationContext;

    ObservationV1(
        long sequence,
        GenerationId generation,
        long dayId,
        long tick,
        long ledgerTick,
        String stateHash) {
      this(sequence, generation, dayId, tick, ledgerTick, stateHash, null);
    }

    ObservationV1(
        long sequence,
        GenerationId generation,
        long dayId,
        long tick,
        long ledgerTick,
        String stateHash,
        LiveRuntimeOperationContextV1 operationContext) {
      if (sequence < 0L || dayId < 0L || tick < 0L || ledgerTick < 0L) {
        throw new IllegalArgumentException("observation counters must be non-negative");
      }
      this.sequence = sequence;
      this.generation = Objects.requireNonNull(generation, "generation");
      this.dayId = dayId;
      this.tick = tick;
      this.ledgerTick = ledgerTick;
      if (!isLowerHex64(stateHash)) {
        throw new IllegalArgumentException("stateHash must be 64 lowercase hexadecimal digits");
      }
      this.stateHash = stateHash;
      this.operationContext = operationContext;
    }

    /** 返回 handle 当前权威 sequence。 范围：大于等于 0。 fence 不一致时客户端不得把响应 observation 写回本地状态。 */
    public long sequence() {
      return sequence;
    }

    /**
     * 返回 observation 绑定的存档 generation。 不变量：必须与 handle 当前 generation fence 一致。 跨代响应一律 fail closed。
     */
    public GenerationId generation() {
      return generation;
    }

    /** 返回 observation 中的游戏日。 范围：大于等于 0。 用途：对齐市场 tick 和持久化 generation 内时间。 */
    public long dayId() {
      return dayId;
    }

    /** 返回 observation 中的游戏 tick。 范围：大于等于 0。 只读查询不得推进该值。 */
    public long tick() {
      return tick;
    }

    /** 返回运行时会话内全局单调的账本 tick。 */
    public long ledgerTick() {
      return ledgerTick;
    }

    /**
     * 返回 observation 的 canonical state hash。 格式：64 位小写十六进制。 不变量：同一 sequence/generation 的只读结果必须保持相同。
     */
    public String stateHash() {
      return stateHash;
    }

    /** 返回产生该 observation 的请求级操作上下文；旧兼容响应为空。 */
    public Optional<LiveRuntimeOperationContextV1> operationContext() {
      return Optional.ofNullable(operationContext);
    }

    /** 返回请求 operationId；旧兼容响应为空。 */
    public Optional<String> operationId() {
      return operationContext == null
          ? Optional.<String>empty()
          : Optional.of(operationContext.operationId());
    }

    /** 返回单次 attemptId；旧兼容响应为空。 */
    public Optional<String> attemptId() {
      return operationContext == null
          ? Optional.<String>empty()
          : Optional.of(operationContext.attemptId());
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof ObservationV1)) {
        return false;
      }
      ObservationV1 that = (ObservationV1) other;
      return sequence == that.sequence
          && dayId == that.dayId
          && tick == that.tick
          && ledgerTick == that.ledgerTick
          && generation.equals(that.generation)
          && stateHash.equals(that.stateHash);
    }

    @Override
    public int hashCode() {
      return Objects.hash(sequence, generation, dayId, tick, ledgerTick, stateHash);
    }
  }

  /** 带精确计划预占的完整强类型预检结果。 */
  public static final class OrderPreviewResultV1 {
    final ObservationV1 observation;
    final String orderId;
    final String accountId;
    final String instrumentId;
    final OrderSide side;
    final OrderType orderType;
    final Quantity requestedQuantity;
    final Price limitPrice;
    final Price referencePrice;
    final Price expectedFillPrice;
    final Price bidPrice;
    final Price askPrice;
    final long estimatedImpactBpsMinorUnits;
    final Price worstFillPrice;
    final long estimatedNotionalMinorUnits;
    final long estimatedFeeMinorUnits;
    final long reservedCashMinorUnits;
    final boolean limitSatisfied;
    final ReservationV1 reservation;
    final MarginLongPreviewV1 marginLong;

    OrderPreviewResultV1(
        ObservationV1 observation,
        String orderId,
        String accountId,
        String instrumentId,
        OrderSide side,
        OrderType orderType,
        Quantity requestedQuantity,
        Price limitPrice,
        Price referencePrice,
        Price expectedFillPrice,
        Price bidPrice,
        Price askPrice,
        long estimatedImpactBpsMinorUnits,
        Price worstFillPrice,
        long estimatedNotionalMinorUnits,
        long estimatedFeeMinorUnits,
        long reservedCashMinorUnits,
        boolean limitSatisfied,
        ReservationV1 reservation,
        MarginLongPreviewV1 marginLong) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.orderId = requireText(orderId, "orderId");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.orderType = Objects.requireNonNull(orderType, "orderType");
      this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
      this.limitPrice = limitPrice;
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.expectedFillPrice = Objects.requireNonNull(expectedFillPrice, "expectedFillPrice");
      this.bidPrice = Objects.requireNonNull(bidPrice, "bidPrice");
      this.askPrice = Objects.requireNonNull(askPrice, "askPrice");
      this.estimatedImpactBpsMinorUnits = estimatedImpactBpsMinorUnits;
      this.worstFillPrice = Objects.requireNonNull(worstFillPrice, "worstFillPrice");
      if (estimatedNotionalMinorUnits < 0L
          || estimatedFeeMinorUnits < 0L
          || reservedCashMinorUnits < 0L
          || estimatedImpactBpsMinorUnits < 0L) {
        throw new IllegalArgumentException("preview money fields must be non-negative");
      }
      if ((orderType == OrderType.LIMIT) != (limitPrice != null)) {
        throw new IllegalArgumentException("preview limit presence does not match order type");
      }
      this.estimatedNotionalMinorUnits = estimatedNotionalMinorUnits;
      this.estimatedFeeMinorUnits = estimatedFeeMinorUnits;
      this.reservedCashMinorUnits = reservedCashMinorUnits;
      this.limitSatisfied = limitSatisfied;
      this.reservation = Objects.requireNonNull(reservation, "reservation");
      this.marginLong = marginLong;
    }

    /**
     * 返回该预检结果绑定的权威 observation。 不变量：preview 不改变 sequence 或 state hash。 后续提交必须显式携带对应 sequence fence。
     */
    /**
     * 返回 snapshot 对应的权威 observation。 只读快照不得推进 generation、sequence 或 state hash。 不变量：snapshot
     * 文本必须与同一 observation 闭包。
     */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 native 生成的确定性订单身份。 不变量：相同命令和 fence 必须得到同一身份。 用途：preview 与 submit 关联，不表示订单已提交。 */
    public String orderId() {
      return orderId;
    }

    /** 返回订单所属账户。 最大长度由账户领域契约约束。 不变量：必须与请求 accountId 完全一致。 */
    public String accountId() {
      return accountId;
    }

    /** 返回订单工具标识。 不变量：必须与请求工具完全一致。 用途：阻断跨市场 reservation 或订单映射。 */
    /** 返回风险估值工具。 不变量：必须与账户已提交持仓工具一致。 不得把其他工具 exposure 聚合进来。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回订单方向。 不变量：必须与提交命令 side 一致。 不得由结果字段自行推导或覆盖。 */
    public OrderSide side() {
      return side;
    }

    /** 返回订单类型。 不变量：market/limit/basic-stop 语义必须与命令一致。 limitPrice 存在性还必须与类型闭合。 */
    public OrderType orderType() {
      return orderType;
    }

    /** 返回请求数量。 单位：Quantity units，范围为严格正数。 不变量：不得把 remaining 或 fill 数量映射回该字段。 */
    public Quantity requestedQuantity() {
      return requestedQuantity;
    }

    /** 返回可选限定价格。 单位：Price raw。 仅 LIMIT 订单非空；其他类型出现价格时构造失败。 */
    public Price limitPrice() {
      return limitPrice;
    }

    /** 返回预占使用的参考价。 单位：Price raw，范围严格为正。 不变量：由 Rust preview 返回，不由 UI 另行估算。 */
    public Price referencePrice() {
      return referencePrice;
    }

    /** 返回预计成交价格。 单位：Price raw，范围严格为正。 用途：reservation 计算证据，不保证最终成交价。 */
    public Price expectedFillPrice() {
      return expectedFillPrice;
    }

    /** 返回当前买价。 */
    public Price bidPrice() {
      return bidPrice;
    }

    /** 返回当前卖价。 */
    public Price askPrice() {
      return askPrice;
    }

    /** 返回预计成交冲击基点原始值。 */
    public long estimatedImpactBpsMinorUnits() {
      return estimatedImpactBpsMinorUnits;
    }

    /** 返回显式滑点预算对应的最差可接受成交价。 */
    public Price worstFillPrice() {
      return worstFillPrice;
    }

    /** 返回预计 notional。 单位：ledger minor units，范围为大于等于 0。 Java 映射不得做浮点换算或静默截断。 */
    public long estimatedNotionalMinorUnits() {
      return estimatedNotionalMinorUnits;
    }

    /** 返回预计费用。 单位：ledger minor units，范围为大于等于 0。 不变量：与同一 preview reservation 保持闭合。 */
    public long estimatedFeeMinorUnits() {
      return estimatedFeeMinorUnits;
    }

    /** 返回计划预占现金。 单位：ledger minor units，范围为大于等于 0。 preview 不扣减账户现金，只返回计划证据。 */
    public long reservedCashMinorUnits() {
      return reservedCashMinorUnits;
    }

    /** 返回当前报价是否满足限价。 不变量：仅对 limit 语义有意义；false 不得被映射为已成交。 用途：终端预检提示，不形成第二订单状态。 */
    public boolean limitSatisfied() {
      return limitSatisfied;
    }

    /** 返回完整计划预占。 不变量：reservation 身份、账户、工具和金额必须与 preview 字段闭合。 该对象只读，不发布到 StateStore。 */
    public ReservationV1 reservation() {
      return reservation;
    }

    /** 返回可选保证金多头经济预览。 */
    public Optional<MarginLongPreviewV1> marginLong() {
      return Optional.ofNullable(marginLong);
    }

    /** 以 Optional 暴露可选限价。 null 表示非 limit 订单没有限价。 不变量：不得把缺失字段转换为 0 价格。 */
    public Optional<Price> limitPriceOptional() {
      return Optional.ofNullable(limitPrice);
    }

    /** 将完整原生预检结果映射为现有 Java 领域预检，不生成替代状态。 */
    public OrderPreviewV1 toDomainPreviewOrThrow() {
      return new OrderPreviewV1(
          true,
          reservation,
          null,
          marginLong,
          bidPrice,
          askPrice,
          estimatedImpactBpsMinorUnits,
          worstFillPrice);
    }
  }

  /** 完整的强类型订单命令结果。 */
  public static final class OrderCommandResultV1 {
    final ObservationV1 observation;
    final OrderCommandStatusV1 commandStatus;
    final OrderReasonCode reasonCode;
    final OrderReadViewV1 readView;
    final String recoveryEvidence;

    OrderCommandResultV1(
        ObservationV1 observation,
        OrderCommandStatusV1 commandStatus,
        OrderReasonCode reasonCode,
        OrderReadViewV1 readView,
        String recoveryEvidence) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.commandStatus = Objects.requireNonNull(commandStatus, "commandStatus");
      if (commandStatus == OrderCommandStatusV1.REJECTED
          || commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
        if (readView != null || reasonCode == null) {
          throw new IllegalArgumentException("failed result requires only a reason");
        }
      } else if (readView == null) {
        throw new IllegalArgumentException("successful result requires a full order read view");
      }
      if (commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
        if (recoveryEvidence != null && recoveryEvidence.trim().isEmpty()) {
          throw new IllegalArgumentException("recovery evidence must be non-blank");
        }
      } else if (recoveryEvidence != null) {
        throw new IllegalArgumentException("recovery evidence is only valid for recovery");
      }
      this.reasonCode = reasonCode;
      this.readView = readView;
      this.recoveryEvidence = recoveryEvidence;
    }

    /** 返回订单命令结果绑定的 observation。 失败响应不得推进本地 observation。 不变量：命令结果与 sequence/generation fence 一致。 */
    public ObservationV1 observation() {
      return observation;
    }

    /**
     * 返回订单命令的稳定状态。 映射：accepted/replayed/updated/cancelled/expired/rejected/recovery-required。
     * 未识别状态必须在解析阶段 fail closed。
     */
    public OrderCommandStatusV1 commandStatus() {
      return commandStatus;
    }

    /** 返回可选原因码。 成功路径允许 null；拒绝或恢复路径必须由有效原因描述。 不得用 diagnostic 字符串替代稳定 reason code。 */
    public OrderReasonCode reasonCode() {
      return reasonCode;
    }

    /** 返回完整已提交订单读视图。 成功状态必须非空；拒绝或 recovery-required 必须为空。 order、reservation 和 event 身份必须互相闭合。 */
    public OrderReadViewV1 readView() {
      return readView;
    }

    /** 返回 recovery-required 的稳定恢复证据。 非 recovery 状态必须为 null。 不变量：结果不能声称恢复却不提供任何证据。 */
    public String recoveryEvidence() {
      return recoveryEvidence;
    }

    /** 以 Optional 暴露可选原因码。 empty 表示成功且不需要拒绝原因。 不得把空字符串当作有效原因。 */
    public Optional<OrderReasonCode> reasonCodeOptional() {
      return Optional.ofNullable(reasonCode);
    }

    /** 以 Optional 暴露成功订单读视图。 empty 只允许拒绝或 recovery-required 结果。 调用方必须保留状态与视图存在性的闭合检查。 */
    public Optional<OrderReadViewV1> readViewOptional() {
      return Optional.ofNullable(readView);
    }

    /** 以 Optional 暴露 recovery 证据。 empty 不允许出现在 recovery-required 成功映射路径。 用途：避免用空证据伪造可恢复状态。 */
    public Optional<String> recoveryEvidenceOptional() {
      return Optional.ofNullable(recoveryEvidence);
    }

    /**
     * 将完整原生载荷映射为现有领域结果。
     *
     * @return 无损领域结果
     * @throws LiveRuntimeClientException recovery 缺少稳定证据时抛出
     */
    public OrderResultV1 toDomainResultOrThrow() {
      if (commandStatus == OrderCommandStatusV1.REJECTED) {
        return OrderResultV1.rejected(reasonCode);
      }
      if (commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
        if (recoveryEvidence == null) {
          throw new LiveRuntimeClientException(
              DOMAIN_MAPPING_DIAGNOSTIC,
              "",
              "recovery-required result omits recovery evidence",
              observation,
              null,
              LiveRuntimeErrorContractV1.hostDomainMappingFailure());
        }
        return OrderResultV1.recoveryRequired(reasonCode, recoveryEvidence);
      }
      return new OrderResultV1(commandStatus, readView, reasonCode);
    }
  }

  /** 非订单修改的 applied、unchanged 或 replayed 状态。 */
  public enum MutationStatusV1 {
    APPLIED,
    UNCHANGED,
    REPLAYED
  }

  /** 借券召回结果。 */
  public static final class BorrowRecallResultV1 {
    final ObservationV1 observation;
    final MutationStatusV1 status;
    final long recallTick;
    final long buyInDeadlineTick;

    BorrowRecallResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        long recallTick,
        long buyInDeadlineTick) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      if (status == MutationStatusV1.UNCHANGED
          || recallTick < 0L
          || buyInDeadlineTick < recallTick) {
        throw new IllegalArgumentException("borrow recall result is invalid");
      }
      this.recallTick = recallTick;
      this.buyInDeadlineTick = buyInDeadlineTick;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回召回 tick。 */
    public long recallTick() {
      return recallTick;
    }

    /** 返回强制买券截止 tick。 */
    public long buyInDeadlineTick() {
      return buyInDeadlineTick;
    }
  }

  /** 强制买券结果。 */
  public static final class BuyInResultV1 {
    final ObservationV1 observation;
    final String transactionId;

    BuyInResultV1(ObservationV1 observation, String transactionId) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = requireText(transactionId, "transactionId");
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回强制买券账本交易身份。 */
    public String transactionId() {
      return transactionId;
    }
  }

  /** 借券费日计提结果。 */
  public static final class BorrowFeeAccrualResultV1 {
    final ObservationV1 observation;
    final MutationStatusV1 status;
    final String accountId;
    final String borrowId;
    final long gameDay;
    final long quantityUnits;
    final long riskMarkRaw;
    final long dailyFeeRateBps;
    final long feeMinorUnits;
    final long totalAccruedFeeMinorUnits;

    BorrowFeeAccrualResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        String accountId,
        String borrowId,
        long gameDay,
        long quantityUnits,
        long riskMarkRaw,
        long dailyFeeRateBps,
        long feeMinorUnits,
        long totalAccruedFeeMinorUnits) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.accountId = requireText(accountId, "accountId");
      this.borrowId = requireText(borrowId, "borrowId");
      if (status == MutationStatusV1.UNCHANGED
          || gameDay < 0L
          || quantityUnits <= 0L
          || riskMarkRaw <= 0L
          || dailyFeeRateBps < 0L
          || feeMinorUnits < 0L
          || totalAccruedFeeMinorUnits < feeMinorUnits) {
        throw new IllegalArgumentException("borrow fee accrual result is invalid");
      }
      this.gameDay = gameDay;
      this.quantityUnits = quantityUnits;
      this.riskMarkRaw = riskMarkRaw;
      this.dailyFeeRateBps = dailyFeeRateBps;
      this.feeMinorUnits = feeMinorUnits;
      this.totalAccruedFeeMinorUnits = totalAccruedFeeMinorUnits;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回账户身份。 */
    public String accountId() {
      return accountId;
    }

    /** 返回借券合同身份。 */
    public String borrowId() {
      return borrowId;
    }

    /** 返回计提游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回计提数量。 */
    public long quantityUnits() {
      return quantityUnits;
    }

    /** 返回风险标记价 raw。 */
    public long riskMarkRaw() {
      return riskMarkRaw;
    }

    /** 返回合同日费率 bps。 */
    public long dailyFeeRateBps() {
      return dailyFeeRateBps;
    }

    /** 返回本日费用 minor units。 */
    public long feeMinorUnits() {
      return feeMinorUnits;
    }

    /** 返回合同累计未结算费用 minor units。 */
    public long totalAccruedFeeMinorUnits() {
      return totalAccruedFeeMinorUnits;
    }
  }

  /** 无担保债务偿还结果。 */
  public static final class DebtRepaymentResultV1 {
    final ObservationV1 observation;
    final MutationStatusV1 status;
    final String transactionId;
    final Money amount;
    final Money outstandingDebt;
    final Money cashFree;

    DebtRepaymentResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        String transactionId,
        Money amount,
        Money outstandingDebt,
        Money cashFree) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.transactionId = requireText(transactionId, "transactionId");
      this.amount = Objects.requireNonNull(amount, "amount");
      this.outstandingDebt = Objects.requireNonNull(outstandingDebt, "outstandingDebt");
      this.cashFree = Objects.requireNonNull(cashFree, "cashFree");
      if (status == MutationStatusV1.UNCHANGED
          || amount.isNegative()
          || amount.isZero()
          || outstandingDebt.isNegative()
          || cashFree.isNegative()) {
        throw new IllegalArgumentException("debt repayment result is invalid");
      }
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回账本交易身份。 */
    public String transactionId() {
      return transactionId;
    }

    /** 返回本次偿还金额。 */
    public Money amount() {
      return amount;
    }

    /** 返回剩余债务。 */
    public Money outstandingDebt() {
      return outstandingDebt;
    }

    /** 返回偿还后的自由现金。 */
    public Money cashFree() {
      return cashFree;
    }
  }

  /** 分红公告状态。 */
  public enum DividendActionStatusV1 {
    ANNOUNCED,
    RECORDED,
    PAYABLE,
    PAID,
    CANCELLED
  }

  /** 分红权益方向。 */
  public enum DividendDirectionV1 {
    RECEIVABLE,
    PAYABLE
  }

  /** 分红支付回执状态。 */
  public enum DividendPaymentStatusV1 {
    FAILED,
    PARTIALLY_PAID,
    PAID
  }

  /** 分红 runtime 操作结果类别。 */
  public enum DividendOutcomeV1 {
    APPLIED,
    REPLAYED
  }

  /** 分红支付对应的外部账本结果。 */
  public enum DividendLedgerStatusV1 {
    COMMITTED,
    REPLAYED
  }

  /** 记录日按 instrument/account 分组的不可变有符号持仓。 */
  public static final class DividendPositionSnapshotV1 {
    final Map<String, Map<String, Long>> positions;

    /**
     * 创建记录日持仓快照。
     *
     * @param positions instrumentId 到 accountId 到 signedUnits 的映射
     */
    public DividendPositionSnapshotV1(Map<String, Map<String, Long>> positions) {
      Objects.requireNonNull(positions, "positions");
      TreeMap<String, Map<String, Long>> copied = new TreeMap<String, Map<String, Long>>();
      for (Map.Entry<String, Map<String, Long>> instrument : positions.entrySet()) {
        String instrumentId =
            requireVisibleIdentifierValue(
                instrument.getKey(), "instrumentId", 128, "dividend positions");
        Objects.requireNonNull(instrument.getValue(), "dividend account positions");
        TreeMap<String, Long> accounts = new TreeMap<String, Long>();
        for (Map.Entry<String, Long> account : instrument.getValue().entrySet()) {
          String accountId =
              requireVisibleIdentifierValue(
                  account.getKey(), "accountId", 160, "dividend positions");
          if (accounts.put(accountId, Objects.requireNonNull(account.getValue(), "signedUnits"))
              != null) {
            throw new IllegalArgumentException("dividend account position is duplicated");
          }
        }
        copied.put(instrumentId, Collections.unmodifiableMap(accounts));
      }
      this.positions = Collections.unmodifiableMap(copied);
    }

    /** 返回不可变的记录日持仓映射。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The nested maps are copied and wrapped with Collections.unmodifiableMap.")
    public Map<String, Map<String, Long>> positions() {
      return positions;
    }
  }

  /** 分红 runtime 安装或初始化结果。 */
  public static final class DividendRuntimeMutationV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String runtimeStateHash;
    final OptionalLong serviceDay;

    DividendRuntimeMutationV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回独立 runtime 状态哈希，不用于玩家展示。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回可选服务日。 */
    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 分红公告注册或取消结果。 */
  public static final class DividendActionMutationV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String actionId;
    final DividendActionStatusV1 actionStatus;
    final DividendOutcomeV1 outcome;
    final String runtimeStateHash;
    final OptionalLong serviceDay;

    DividendActionMutationV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String actionId,
        DividendActionStatusV1 actionStatus,
        DividendOutcomeV1 outcome,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.actionId = requireText(actionId, "actionId");
      this.actionStatus = Objects.requireNonNull(actionStatus, "actionStatus");
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回公告身份；仅用于内部状态关联。 */
    public String actionId() {
      return actionId;
    }

    /** 返回公告状态。 */
    public DividendActionStatusV1 actionStatus() {
      return actionStatus;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public DividendOutcomeV1 outcome() {
      return outcome;
    }

    /** 返回独立 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回可选服务日。 */
    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 分红服务日推进结果。 */
  public static final class DividendAdvanceResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final long previousDay;
    final long currentDay;
    final List<String> newlyPayableActionIds;
    final String runtimeStateHash;
    final OptionalLong serviceDay;

    DividendAdvanceResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        long previousDay,
        long currentDay,
        List<String> newlyPayableActionIds,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.previousDay = previousDay;
      this.currentDay = currentDay;
      this.newlyPayableActionIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(newlyPayableActionIds, "newlyPayableActionIds")));
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public MutationStatusV1 status() {
      return status;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public long previousDay() {
      return previousDay;
    }

    public long currentDay() {
      return currentDay;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<String> newlyPayableActionIds() {
      return newlyPayableActionIds;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 记录日冻结结果。 */
  public static final class DividendFreezeResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final List<String> claimIds;
    final DividendOutcomeV1 outcome;
    final String runtimeStateHash;
    final OptionalLong serviceDay;

    DividendFreezeResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        List<String> claimIds,
        DividendOutcomeV1 outcome,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.claimIds =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(claimIds, "claimIds")));
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public MutationStatusV1 status() {
      return status;
    }

    public ObservationV1 observation() {
      return observation;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<String> claimIds() {
      return claimIds;
    }

    public DividendOutcomeV1 outcome() {
      return outcome;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** canonical 分红 runtime 快照。 */
  public static final class DividendSnapshotViewV1 {
    final ObservationV1 observation;
    final byte[] runtimeSnapshot;
    final String runtimeStateHash;
    final OptionalLong serviceDay;
    final long runtimeSchemaVersion;

    DividendSnapshotViewV1(
        ObservationV1 observation,
        byte[] runtimeSnapshot,
        String runtimeStateHash,
        OptionalLong serviceDay,
        long runtimeSchemaVersion) {
      this.observation = Objects.requireNonNull(observation, "observation");
      Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
      if (runtimeSnapshot.length == 0) {
        throw new IllegalArgumentException("runtimeSnapshot must not be empty");
      }
      this.runtimeSnapshot = runtimeSnapshot.clone();
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
      if (runtimeSchemaVersion != 2L) {
        throw new IllegalArgumentException("dividend runtime schema is unsupported");
      }
      this.runtimeSchemaVersion = runtimeSchemaVersion;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public byte[] runtimeSnapshot() {
      return runtimeSnapshot.clone();
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }

    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }
  }

  /** 分红公告只读视图。 */
  public static final class DividendActionViewV1 {
    final String actionId;
    final String companyId;
    final String instrumentId;
    final long announceDay;
    final long recordDay;
    final long exDay;
    final long payDay;
    final long amountPerShareMinorUnits;
    final DividendActionStatusV1 status;

    DividendActionViewV1(
        String actionId,
        String companyId,
        String instrumentId,
        long announceDay,
        long recordDay,
        long exDay,
        long payDay,
        long amountPerShareMinorUnits,
        DividendActionStatusV1 status) {
      this.actionId = requireText(actionId, "actionId");
      this.companyId = requireText(companyId, "companyId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.announceDay = announceDay;
      this.recordDay = recordDay;
      this.exDay = exDay;
      this.payDay = payDay;
      this.amountPerShareMinorUnits = amountPerShareMinorUnits;
      this.status = Objects.requireNonNull(status, "status");
    }

    public String actionId() {
      return actionId;
    }

    public String companyId() {
      return companyId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long announceDay() {
      return announceDay;
    }

    public long recordDay() {
      return recordDay;
    }

    public long exDay() {
      return exDay;
    }

    public long payDay() {
      return payDay;
    }

    public long amountPerShareMinorUnits() {
      return amountPerShareMinorUnits;
    }

    public DividendActionStatusV1 status() {
      return status;
    }
  }

  /** 分红 claim 只读视图。 */
  public static final class DividendClaimViewV1 {
    final String claimId;
    final String actionId;
    final String accountId;
    final String instrumentId;
    final long quantityUnits;
    final DividendDirectionV1 direction;
    final long amountMinorUnits;
    final long recordDay;

    DividendClaimViewV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        long quantityUnits,
        DividendDirectionV1 direction,
        long amountMinorUnits,
        long recordDay) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.quantityUnits = quantityUnits;
      this.direction = Objects.requireNonNull(direction, "direction");
      this.amountMinorUnits = amountMinorUnits;
      this.recordDay = recordDay;
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public String accountId() {
      return accountId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long quantityUnits() {
      return quantityUnits;
    }

    public DividendDirectionV1 direction() {
      return direction;
    }

    public long amountMinorUnits() {
      return amountMinorUnits;
    }

    public long recordDay() {
      return recordDay;
    }
  }

  /** 分红支付回执只读视图。 */
  public static final class DividendPaymentReceiptViewV1 {
    final String claimId;
    final String actionId;
    final String ledgerTransactionId;
    final DividendPaymentStatusV1 status;
    final long previousCumulativePaidMinorUnits;
    final long paymentAmountMinorUnits;
    final long cumulativePaidMinorUnits;
    final long remainingAmountMinorUnits;
    final long observedDay;

    DividendPaymentReceiptViewV1(
        String claimId,
        String actionId,
        String ledgerTransactionId,
        DividendPaymentStatusV1 status,
        long previousCumulativePaidMinorUnits,
        long paymentAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits,
        long observedDay) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.ledgerTransactionId = ledgerTransactionId;
      this.status = Objects.requireNonNull(status, "status");
      this.previousCumulativePaidMinorUnits = previousCumulativePaidMinorUnits;
      this.paymentAmountMinorUnits = paymentAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
      this.observedDay = observedDay;
    }

    void requireClosedFor(DividendClaimViewV1 claim) {
      long reconstructedClaimAmount;
      try {
        reconstructedClaimAmount =
            Math.addExact(cumulativePaidMinorUnits, remainingAmountMinorUnits);
      } catch (ArithmeticException overflow) {
        throw formatFailure("dividend payment receipt amount overflows Java long");
      }
      if (previousCumulativePaidMinorUnits > cumulativePaidMinorUnits
          || reconstructedClaimAmount != claim.amountMinorUnits()
          || paymentAmountMinorUnits
              != cumulativePaidMinorUnits - previousCumulativePaidMinorUnits) {
        throw formatFailure("dividend payment receipt arithmetic is inconsistent");
      }
      switch (status) {
        case FAILED:
          if (paymentAmountMinorUnits != 0L
              || cumulativePaidMinorUnits != previousCumulativePaidMinorUnits) {
            throw formatFailure("failed dividend receipt reports a payment");
          }
          break;
        case PARTIALLY_PAID:
          if (paymentAmountMinorUnits <= 0L || remainingAmountMinorUnits <= 0L) {
            throw formatFailure("partial dividend receipt is not partial");
          }
          break;
        case PAID:
          if (paymentAmountMinorUnits <= 0L || remainingAmountMinorUnits != 0L) {
            throw formatFailure("paid dividend receipt does not close");
          }
          break;
        default:
          throw new AssertionError("unreachable dividend payment status");
      }
      if ((status == DividendPaymentStatusV1.PARTIALLY_PAID
              || status == DividendPaymentStatusV1.PAID)
          && ledgerTransactionId == null) {
        throw formatFailure("settled dividend receipt has no ledger transaction");
      }
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public Optional<String> ledgerTransactionId() {
      return Optional.ofNullable(ledgerTransactionId);
    }

    public DividendPaymentStatusV1 status() {
      return status;
    }

    public long previousCumulativePaidMinorUnits() {
      return previousCumulativePaidMinorUnits;
    }

    public long paymentAmountMinorUnits() {
      return paymentAmountMinorUnits;
    }

    public long cumulativePaidMinorUnits() {
      return cumulativePaidMinorUnits;
    }

    public long remainingAmountMinorUnits() {
      return remainingAmountMinorUnits;
    }

    public long observedDay() {
      return observedDay;
    }
  }

  /** 当前支付批次中的单项。 */
  public static final class DividendPaymentItemViewV1 {
    final String claimId;
    final String actionId;
    final String accountId;
    final String instrumentId;
    final DividendDirectionV1 direction;
    final long claimAmountMinorUnits;
    final long cumulativePaidMinorUnits;
    final long remainingAmountMinorUnits;

    DividendPaymentItemViewV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        DividendDirectionV1 direction,
        long claimAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.direction = Objects.requireNonNull(direction, "direction");
      this.claimAmountMinorUnits = claimAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
    }

    void requireClosedFor(DividendClaimViewV1 claim, DividendPaymentReceiptViewV1 receipt) {
      long receiptCumulative = receipt == null ? 0L : receipt.cumulativePaidMinorUnits();
      long reconstructedClaimAmount;
      try {
        reconstructedClaimAmount =
            Math.addExact(cumulativePaidMinorUnits, remainingAmountMinorUnits);
      } catch (ArithmeticException overflow) {
        throw formatFailure("dividend payment item amount overflows Java long");
      }
      if (!claim.actionId().equals(actionId)
          || !claim.accountId().equals(accountId)
          || !claim.instrumentId().equals(instrumentId)
          || claim.direction() != direction
          || claim.amountMinorUnits() != claimAmountMinorUnits
          || cumulativePaidMinorUnits != receiptCumulative
          || reconstructedClaimAmount != claimAmountMinorUnits) {
        throw formatFailure("dividend payment item does not close with its claim and receipt");
      }
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public String accountId() {
      return accountId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public DividendDirectionV1 direction() {
      return direction;
    }

    public long claimAmountMinorUnits() {
      return claimAmountMinorUnits;
    }

    public long cumulativePaidMinorUnits() {
      return cumulativePaidMinorUnits;
    }

    public long remainingAmountMinorUnits() {
      return remainingAmountMinorUnits;
    }
  }

  /** 当前分红支付批次。 */
  public static final class DividendPaymentBatchV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String batchId;
    final String actionId;
    final List<DividendPaymentItemViewV1> items;
    final String runtimeStateHash;
    final OptionalLong serviceDay;

    DividendPaymentBatchV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String batchId,
        String actionId,
        List<DividendPaymentItemViewV1> items,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.batchId = requireText(batchId, "batchId");
      this.actionId = requireText(actionId, "actionId");
      this.items =
          Collections.unmodifiableList(
              new ArrayList<DividendPaymentItemViewV1>(Objects.requireNonNull(items, "items")));
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public MutationStatusV1 status() {
      return status;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String batchId() {
      return batchId;
    }

    public String actionId() {
      return actionId;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentItemViewV1> items() {
      return items;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 分红支付账本结算结果。 */
  public static final class DividendPaymentSettlementV1 {
    final ObservationV1 observation;
    final DividendLedgerStatusV1 ledgerStatus;
    final String claimId;
    final long paymentAmountMinorUnits;
    final String runtimeStateHash;
    final OptionalLong serviceDay;

    DividendPaymentSettlementV1(
        ObservationV1 observation,
        DividendLedgerStatusV1 ledgerStatus,
        String claimId,
        long paymentAmountMinorUnits,
        String runtimeStateHash,
        OptionalLong serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.ledgerStatus = Objects.requireNonNull(ledgerStatus, "ledgerStatus");
      this.claimId = requireText(claimId, "claimId");
      this.paymentAmountMinorUnits = paymentAmountMinorUnits;
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = Objects.requireNonNull(serviceDay, "serviceDay");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public DividendLedgerStatusV1 ledgerStatus() {
      return ledgerStatus;
    }

    public String claimId() {
      return claimId;
    }

    public long paymentAmountMinorUnits() {
      return paymentAmountMinorUnits;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public OptionalLong serviceDay() {
      return serviceDay;
    }
  }

  /** 公告、claim、支付回执和 current payment item 的只读视图。 */
  public static final class DividendViewV1 {
    final ObservationV1 observation;
    final String runtimeStateHash;
    final long serviceDay;
    final String activeScenario;
    final List<DividendActionViewV1> actions;
    final List<DividendClaimViewV1> claims;
    final List<DividendPaymentReceiptViewV1> paymentReceipts;
    final List<DividendPaymentItemViewV1> paymentItems;

    DividendViewV1(
        ObservationV1 observation,
        String runtimeStateHash,
        long serviceDay,
        String activeScenario,
        List<DividendActionViewV1> actions,
        List<DividendClaimViewV1> claims,
        List<DividendPaymentReceiptViewV1> paymentReceipts,
        List<DividendPaymentItemViewV1> paymentItems) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.serviceDay = serviceDay;
      this.activeScenario = activeScenario;
      this.actions =
          Collections.unmodifiableList(
              new ArrayList<DividendActionViewV1>(Objects.requireNonNull(actions, "actions")));
      this.claims =
          Collections.unmodifiableList(
              new ArrayList<DividendClaimViewV1>(Objects.requireNonNull(claims, "claims")));
      this.paymentReceipts =
          Collections.unmodifiableList(
              new ArrayList<DividendPaymentReceiptViewV1>(
                  Objects.requireNonNull(paymentReceipts, "paymentReceipts")));
      this.paymentItems =
          Collections.unmodifiableList(
              new ArrayList<DividendPaymentItemViewV1>(
                  Objects.requireNonNull(paymentItems, "paymentItems")));
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    public long serviceDay() {
      return serviceDay;
    }

    public Optional<String> activeScenario() {
      return Optional.ofNullable(activeScenario);
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendActionViewV1> actions() {
      return actions;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendClaimViewV1> claims() {
      return claims;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentReceiptViewV1> paymentReceipts() {
      return paymentReceipts;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentItemViewV1> paymentItems() {
      return paymentItems;
    }
  }

  /** 基金命令执行结果。 */
  public static final class FundCommandResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String bookStateHash;
    final String runtimeStateHash;
    final long runtimeSchemaVersion;
    final long serviceTick;
    final long serviceDay;

    FundCommandResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String bookStateHash,
        String runtimeStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeStateHash = runtimeStateHash;
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回基金书状态哈希。 */
    public String bookStateHash() {
      return bookStateHash;
    }

    /** 返回 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回 runtime schema。 */
    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }

    /** 返回基金服务 tick。 */
    public long serviceTick() {
      return serviceTick;
    }

    /** 返回基金服务日。 */
    public long serviceDay() {
      return serviceDay;
    }
  }

  /** canonical 基金 runtime 快照。 */
  public static final class FundSnapshotViewV1 {
    final ObservationV1 observation;
    final byte[] runtimeSnapshot;
    final String runtimeStateHash;
    final String bookStateHash;
    final long runtimeSchemaVersion;
    final long serviceTick;
    final long serviceDay;

    FundSnapshotViewV1(
        ObservationV1 observation,
        byte[] runtimeSnapshot,
        String runtimeStateHash,
        String bookStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      Objects.requireNonNull(runtimeSnapshot, "runtimeSnapshot");
      if (runtimeSnapshot.length == 0) {
        throw new IllegalArgumentException("runtimeSnapshot must not be empty");
      }
      this.runtimeSnapshot = runtimeSnapshot.clone();
      this.runtimeStateHash = requireSha256Text(runtimeStateHash, "runtimeStateHash");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    /** 返回读取时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 Rust 版本化二进制基金 runtime 快照。 */
    public byte[] runtimeSnapshot() {
      return runtimeSnapshot.clone();
    }

    /** 返回基金 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回基金书状态哈希。 */
    public String bookStateHash() {
      return bookStateHash;
    }

    /** 返回 runtime schema。 */
    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }

    /** 返回 runtime 服务 tick。 */
    public long serviceTick() {
      return serviceTick;
    }

    /** 返回 runtime 服务日。 */
    public long serviceDay() {
      return serviceDay;
    }
  }

  /** 基金定义、订单和生命周期只读视图。 */
  public static final class FundViewV1 {
    final ObservationV1 observation;
    final String bookStateHash;
    final String runtimeStateHash;
    final long runtimeSchemaVersion;
    final long serviceTick;
    final long serviceDay;

    FundViewV1(
        ObservationV1 observation,
        String bookStateHash,
        String runtimeStateHash,
        long runtimeSchemaVersion,
        long serviceTick,
        long serviceDay) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.bookStateHash = requireSha256Text(bookStateHash, "bookStateHash");
      this.runtimeStateHash = runtimeStateHash;
      this.runtimeSchemaVersion = runtimeSchemaVersion;
      this.serviceTick = serviceTick;
      this.serviceDay = serviceDay;
    }

    /** 返回读取时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回基金书状态哈希。 */
    public String bookStateHash() {
      return bookStateHash;
    }

    /** 返回 runtime 状态哈希。 */
    public String runtimeStateHash() {
      return runtimeStateHash;
    }

    /** 返回 runtime schema。 */
    public long runtimeSchemaVersion() {
      return runtimeSchemaVersion;
    }

    /** 返回基金服务 tick。 */
    public long serviceTick() {
      return serviceTick;
    }

    /** 返回基金服务日。 */
    public long serviceDay() {
      return serviceDay;
    }
  }

  /** 商品报价安装或观测结果。 */
  public static final class ProductQuoteMutationResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String quoteStateHash;
    final int changedCount;
    final int matchedCount;
    final List<CommodityQuoteViewV1> quotes;

    ProductQuoteMutationResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String quoteStateHash,
        int changedCount,
        int matchedCount,
        List<CommodityQuoteViewV1> quotes) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
      if (changedCount < 0 || matchedCount < 0 || changedCount > matchedCount) {
        throw new IllegalArgumentException("product quote mutation counts are invalid");
      }
      this.changedCount = changedCount;
      this.matchedCount = matchedCount;
      this.quotes =
          Collections.unmodifiableList(
              new ArrayList<CommodityQuoteViewV1>(Objects.requireNonNull(quotes, "quotes")));
      if (this.quotes.size() != matchedCount) {
        throw new IllegalArgumentException("product quote mutation list count differs");
      }
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回权威 handle observation；运行时状态哈希保持不变。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回商品报价状态独立哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }

    /** 返回实际推进报价状态的商品数量。 */
    public int changedCount() {
      return changedCount;
    }

    /** 返回本批匹配的商品数量。 */
    public int matchedCount() {
      return matchedCount;
    }

    /** 返回本批聚合后的最新商品报价。 */
    public List<CommodityQuoteViewV1> quotes() {
      return quotes;
    }

    /** 返回是否实际推进报价状态。 */
    public boolean changed() {
      return status == MutationStatusV1.APPLIED;
    }
  }

  /** 商品最新报价和有界日线视图。 */
  public static final class ProductQuotesViewV1 {
    final ObservationV1 observation;
    final String quoteStateHash;
    final List<CommodityQuoteViewV1> quotes;
    final List<CommodityDailyBarViewV1> history;

    ProductQuotesViewV1(
        ObservationV1 observation,
        String quoteStateHash,
        List<CommodityQuoteViewV1> quotes,
        List<CommodityDailyBarViewV1> history) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
      this.quotes =
          Collections.unmodifiableList(
              new ArrayList<CommodityQuoteViewV1>(Objects.requireNonNull(quotes, "quotes")));
      this.history =
          Collections.unmodifiableList(
              new ArrayList<CommodityDailyBarViewV1>(Objects.requireNonNull(history, "history")));
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回报价状态哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }

    /** 返回最新商品报价。 */
    public List<CommodityQuoteViewV1> quotes() {
      return quotes;
    }

    /** 返回请求商品的最近日线，未请求历史时为空。 */
    public List<CommodityDailyBarViewV1> history() {
      return history;
    }
  }

  /** 完整 canonical 商品报价快照视图。 */
  public static final class ProductQuoteSnapshotViewV1 {
    final ObservationV1 observation;
    final byte[] quoteSnapshot;
    final String quoteStateHash;

    ProductQuoteSnapshotViewV1(
        ObservationV1 observation, byte[] quoteSnapshot, String quoteStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.quoteSnapshot = Objects.requireNonNull(quoteSnapshot, "quoteSnapshot").clone();
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 Rust 生成的版本化二进制商品报价快照。 */
    public byte[] quoteSnapshot() {
      return quoteSnapshot.clone();
    }

    /** 返回报价状态独立哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }
  }

  /** 产品目录指数水平只读视图。 */
  public static final class ProductIndexLevelsViewV1 {
    final ObservationV1 observation;
    final String catalogStateHash;
    final long gameDay;
    final List<ProductIndexLevelViewV1> indices;

    ProductIndexLevelsViewV1(
        ObservationV1 observation,
        String catalogStateHash,
        long gameDay,
        List<ProductIndexLevelViewV1> indices) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("gameDay must be non-negative");
      }
      this.gameDay = gameDay;
      this.indices =
          Collections.unmodifiableList(
              new ArrayList<ProductIndexLevelViewV1>(Objects.requireNonNull(indices, "indices")));
    }

    /** 返回读取时绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回产品目录哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回指数水平计算游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回按指数身份排序的指数水平。 */
    public List<ProductIndexLevelViewV1> indices() {
      return indices;
    }
  }

  /** 单个指数水平或明确的成分缺失结果。 */
  public static final class ProductIndexLevelViewV1 {
    final String indexId;
    final String kind;
    final String definitionHash;
    final String status;
    final Long levelRaw;
    final List<String> missingComponentIds;

    ProductIndexLevelViewV1(
        String indexId,
        String kind,
        String definitionHash,
        String status,
        Long levelRaw,
        List<String> missingComponentIds) {
      this.indexId = requireText(indexId, "indexId");
      this.kind = requireText(kind, "kind");
      this.definitionHash = requireSha256Text(definitionHash, "definitionHash");
      this.status = requireText(status, "status");
      this.levelRaw = levelRaw;
      this.missingComponentIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(missingComponentIds, "missingComponentIds")));
    }

    /** 返回指数身份。 */
    public String indexId() {
      return indexId;
    }

    /** 返回指数类别。 */
    public String kind() {
      return kind;
    }

    /** 返回定义哈希。 */
    public String definitionHash() {
      return definitionHash;
    }

    /** 返回 AVAILABLE 或 UNAVAILABLE。 */
    public String status() {
      return status;
    }

    /** 返回可选指数水平原始价格。 */
    public Long levelRaw() {
      return levelRaw;
    }

    /** 返回缺失成分身份。 */
    public List<String> missingComponentIds() {
      return missingComponentIds;
    }
  }

  /** 官方日收盘认证的只读历史视图。 */
  public static final class OfficialCloseHistoryViewV1 {
    final ObservationV1 observation;
    final String instrumentId;
    final long throughGameDay;
    final int targetWindowDays;
    final List<OfficialCloseSnapshotViewV1> snapshots;

    OfficialCloseHistoryViewV1(
        ObservationV1 observation,
        String instrumentId,
        long throughGameDay,
        int targetWindowDays,
        List<OfficialCloseSnapshotViewV1> snapshots) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      if (throughGameDay < 0L || targetWindowDays < 1) {
        throw new IllegalArgumentException("official close history window is invalid");
      }
      this.throughGameDay = throughGameDay;
      this.targetWindowDays = targetWindowDays;
      if (snapshots.size() > targetWindowDays) {
        throw new IllegalArgumentException("official close history exceeds its requested window");
      }
      this.snapshots =
          Collections.unmodifiableList(
              new ArrayList<OfficialCloseSnapshotViewV1>(
                  Objects.requireNonNull(snapshots, "snapshots")));
    }

    /** 返回读取时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回标的身份。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回截止游戏日。 */
    public long throughGameDay() {
      return throughGameDay;
    }

    /** 返回请求窗口大小。 */
    public int targetWindowDays() {
      return targetWindowDays;
    }

    /** 返回按游戏日升序的认证快照。 */
    public List<OfficialCloseSnapshotViewV1> snapshots() {
      return snapshots;
    }
  }

  /** 单个官方日收盘认证快照。 */
  public static final class OfficialCloseSnapshotViewV1 {
    final String snapshotId;
    final long gameDay;
    final Price officialClose;
    final int observationCount;
    final long capturedTick;
    final long sourceStateVersion;
    final String sourceHash;

    OfficialCloseSnapshotViewV1(
        String snapshotId,
        long gameDay,
        Price officialClose,
        int observationCount,
        long capturedTick,
        long sourceStateVersion,
        String sourceHash) {
      this.snapshotId =
          requireVisibleIdentifierValue(snapshotId, "snapshotId", 160, "official close snapshot");
      if (gameDay < 0L
          || observationCount <= 0
          || observationCount > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY
          || capturedTick < 0L
          || capturedTick != (long) observationCount - 1L
          || sourceStateVersion < 0L) {
        throw new IllegalArgumentException("official close snapshot counters are invalid");
      }
      this.gameDay = gameDay;
      this.officialClose = Objects.requireNonNull(officialClose, "officialClose");
      this.observationCount = observationCount;
      this.capturedTick = capturedTick;
      this.sourceStateVersion = sourceStateVersion;
      this.sourceHash = requireSha256Text(sourceHash, "sourceHash");
    }

    /** 返回稳定快照身份。 */
    public String snapshotId() {
      return snapshotId;
    }

    /** 返回游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回认证收盘价。 */
    public Price officialClose() {
      return officialClose;
    }

    /** 返回入选 tick 数。 */
    public int observationCount() {
      return observationCount;
    }

    /** 返回最后入选 tick。 */
    public long capturedTick() {
      return capturedTick;
    }

    /** 返回来源报价状态版本。 */
    public long sourceStateVersion() {
      return sourceStateVersion;
    }

    /** 返回来源证据哈希。 */
    public String sourceHash() {
      return sourceHash;
    }
  }

  /** 单个商品最新聚合报价。 */
  public static final class CommodityQuoteViewV1 {
    final String sourceModId;
    final String commodityId;
    final long gameDay;
    final long tick;
    final Long bidRaw;
    final Long askRaw;
    final long midRaw;
    final long supplyUnits;
    final long demandUnits;
    final int marketCount;
    final String sourceHash;

    CommodityQuoteViewV1(
        String sourceModId,
        String commodityId,
        long gameDay,
        long tick,
        Long bidRaw,
        Long askRaw,
        long midRaw,
        long supplyUnits,
        long demandUnits,
        int marketCount,
        String sourceHash) {
      this.sourceModId = requireText(sourceModId, "sourceModId");
      this.commodityId = requireText(commodityId, "commodityId");
      if (gameDay < 0L
          || tick < 0L
          || midRaw <= 0L
          || supplyUnits < 0L
          || demandUnits < 0L
          || marketCount <= 0) {
        throw new IllegalArgumentException("commodity quote view contains invalid values");
      }
      this.gameDay = gameDay;
      this.tick = tick;
      this.bidRaw = bidRaw;
      this.askRaw = askRaw;
      this.midRaw = midRaw;
      this.supplyUnits = supplyUnits;
      this.demandUnits = demandUnits;
      this.marketCount = marketCount;
      this.sourceHash = requireSha256Text(sourceHash, "sourceHash");
    }

    /** 返回来源 Mod。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品 ID。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回观测游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回观测 tick。 */
    public long tick() {
      return tick;
    }

    /** 返回可选 bid 原始价格。 */
    public Long bidRaw() {
      return bidRaw;
    }

    /** 返回可选 ask 原始价格。 */
    public Long askRaw() {
      return askRaw;
    }

    /** 返回 mid 原始价格。 */
    public long midRaw() {
      return midRaw;
    }

    /** 返回聚合供给单位。 */
    public long supplyUnits() {
      return supplyUnits;
    }

    /** 返回聚合需求单位。 */
    public long demandUnits() {
      return demandUnits;
    }

    /** 返回参与市场数量。 */
    public int marketCount() {
      return marketCount;
    }

    /** 返回逐市场来源摘要。 */
    public String sourceHash() {
      return sourceHash;
    }
  }

  /** 商品真实报价观测派生的单日日线。 */
  public static final class CommodityDailyBarViewV1 {
    final long gameDay;
    final long openRaw;
    final long highRaw;
    final long lowRaw;
    final long closeRaw;
    final long firstTick;
    final long lastTick;
    final int observationCount;

    CommodityDailyBarViewV1(
        long gameDay,
        long openRaw,
        long highRaw,
        long lowRaw,
        long closeRaw,
        long firstTick,
        long lastTick,
        int observationCount) {
      if (gameDay < 0L
          || openRaw <= 0L
          || highRaw <= 0L
          || lowRaw <= 0L
          || closeRaw <= 0L
          || firstTick < 0L
          || lastTick < firstTick
          || observationCount <= 0) {
        throw new IllegalArgumentException("commodity daily bar contains invalid values");
      }
      this.gameDay = gameDay;
      this.openRaw = openRaw;
      this.highRaw = highRaw;
      this.lowRaw = lowRaw;
      this.closeRaw = closeRaw;
      this.firstTick = firstTick;
      this.lastTick = lastTick;
      this.observationCount = observationCount;
    }

    /** 返回游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回开盘 mid 原始价格。 */
    public long openRaw() {
      return openRaw;
    }

    /** 返回最高 mid 原始价格。 */
    public long highRaw() {
      return highRaw;
    }

    /** 返回最低 mid 原始价格。 */
    public long lowRaw() {
      return lowRaw;
    }

    /** 返回收盘 mid 原始价格。 */
    public long closeRaw() {
      return closeRaw;
    }

    /** 返回当日首个报价 tick。 */
    public long firstTick() {
      return firstTick;
    }

    /** 返回当日最后报价 tick。 */
    public long lastTick() {
      return lastTick;
    }

    /** 返回当日真实报价更新次数。 */
    public int observationCount() {
      return observationCount;
    }
  }

  /** 产品目录安装结果。 */
  public static final class ProductCatalogMutationResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String catalogStateHash;

    ProductCatalogMutationResultV1(
        MutationStatusV1 status, ObservationV1 observation, String catalogStateHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      if (status == MutationStatusV1.REPLAYED) {
        throw new IllegalArgumentException("product catalog install cannot be replayed");
      }
    }

    /** 返回 APPLIED 或 UNCHANGED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回安装后的权威 handle observation；运行时状态哈希保持不变。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回独立于运行时状态的产品目录哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回本次安装是否实际替换了目录。 */
    public boolean changed() {
      return status == MutationStatusV1.APPLIED;
    }
  }

  /** 只读产品目录视图。 */
  public static final class ProductCatalogViewV1 {
    final ObservationV1 observation;
    final byte[] catalogSnapshot;
    final String catalogStateHash;

    ProductCatalogViewV1(
        ObservationV1 observation, byte[] catalogSnapshot, String catalogStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogSnapshot = Objects.requireNonNull(catalogSnapshot, "catalogSnapshot").clone();
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
    }

    /** 返回读取时绑定的权威 handle observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 Rust 生成的版本化二进制产品目录快照。 */
    public byte[] catalogSnapshot() {
      return catalogSnapshot.clone();
    }

    /** 返回独立产品目录状态哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }
  }

  /** 当前商品主力合约只读视图。 */
  public static final class CurrentCommodityContractsViewV1 {
    final ObservationV1 observation;
    final String catalogStateHash;
    final List<CommodityContractViewV1> contracts;

    CurrentCommodityContractsViewV1(
        ObservationV1 observation,
        String catalogStateHash,
        List<CommodityContractViewV1> contracts) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      this.contracts =
          Collections.unmodifiableList(
              new ArrayList<CommodityContractViewV1>(
                  Objects.requireNonNull(contracts, "contracts")));
    }

    /** 返回读取时绑定的权威 handle observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回当前产品目录状态哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回按商品身份排序的当前主力合约。 */
    public List<CommodityContractViewV1> contracts() {
      return contracts;
    }
  }

  /** 单个当前商品主力合约的只读投影。 */
  public static final class CommodityContractViewV1 {
    final String sourceModId;
    final String commodityId;
    final String seriesId;
    final String contractInstrumentId;
    final long lastTradeGameDay;
    final long expiryGameDay;
    final Quantity multiplierUnits;
    final String marginPolicyId;

    CommodityContractViewV1(
        String sourceModId,
        String commodityId,
        String seriesId,
        String contractInstrumentId,
        long lastTradeGameDay,
        long expiryGameDay,
        Quantity multiplierUnits,
        String marginPolicyId) {
      this.sourceModId = requireText(sourceModId, "sourceModId");
      this.commodityId = requireText(commodityId, "commodityId");
      this.seriesId = requireText(seriesId, "seriesId");
      this.contractInstrumentId = requireText(contractInstrumentId, "contractInstrumentId");
      if (lastTradeGameDay < 0L
          || expiryGameDay <= lastTradeGameDay
          || multiplierUnits.units() <= 0L) {
        throw new IllegalArgumentException("commodity contract dates or multiplier are invalid");
      }
      this.lastTradeGameDay = lastTradeGameDay;
      this.expiryGameDay = expiryGameDay;
      this.multiplierUnits = Objects.requireNonNull(multiplierUnits, "multiplierUnits");
      this.marginPolicyId = requireText(marginPolicyId, "marginPolicyId");
    }

    /** 返回来源 Mod 身份。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品身份。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回合约系列身份。 */
    public String seriesId() {
      return seriesId;
    }

    /** 返回运行时合约工具身份。 */
    public String contractInstrumentId() {
      return contractInstrumentId;
    }

    /** 返回最后交易日。 */
    public long lastTradeGameDay() {
      return lastTradeGameDay;
    }

    /** 返回到期游戏日。 */
    public long expiryGameDay() {
      return expiryGameDay;
    }

    /** 返回每张合约数量乘数。 */
    public Quantity multiplierUnits() {
      return multiplierUnits;
    }

    /** 返回保证金策略身份。 */
    public String marginPolicyId() {
      return marginPolicyId;
    }
  }

  /** 商品命令所绑定的同代 catalog/quote 状态引用；只供 authority 构造请求。 */
  public static final class CommodityMarketReferenceV1 {
    final ObservationV1 observation;
    final String catalogStateHash;
    final String quoteStateHash;

    CommodityMarketReferenceV1(
        ObservationV1 observation, String catalogStateHash, String quoteStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.catalogStateHash = requireSha256Text(catalogStateHash, "catalogStateHash");
      this.quoteStateHash = requireSha256Text(quoteStateHash, "quoteStateHash");
    }

    /** 返回该引用绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 catalog 审计哈希。 */
    public String catalogStateHash() {
      return catalogStateHash;
    }

    /** 返回 quote 审计哈希。 */
    public String quoteStateHash() {
      return quoteStateHash;
    }
  }

  /** 商品现金流的显示类型。 */
  public enum CommodityCashflowKindV1 {
    OPEN,
    CLOSE
  }

  /** 商品仓位方向；新开仓只允许 LONG，SHORT 仅用于读取旧 book。 */
  public enum CommodityPositionSideV1 {
    LONG,
    SHORT
  }

  /** 商品 ABI 响应中的公开合约投影，不包含 policy/source hash。 */
  public static final class CommodityCashContractViewV1 {
    final String sourceModId;
    final String commodityId;
    final String contractInstrumentId;
    final long lastTradeGameDay;
    final long expiryGameDay;
    final Quantity multiplierUnits;

    CommodityCashContractViewV1(
        String sourceModId,
        String commodityId,
        String contractInstrumentId,
        long lastTradeGameDay,
        long expiryGameDay,
        Quantity multiplierUnits) {
      this.sourceModId =
          requireVisibleIdentifierValue(sourceModId, "sourceModId", 128, "commodity cash contract");
      this.commodityId =
          requireVisibleIdentifierValue(commodityId, "commodityId", 160, "commodity cash contract");
      this.contractInstrumentId =
          requireVisibleIdentifierValue(
              contractInstrumentId, "contractInstrumentId", 160, "commodity cash contract");
      this.lastTradeGameDay = lastTradeGameDay;
      this.expiryGameDay = expiryGameDay;
      if (lastTradeGameDay < 0L
          || expiryGameDay <= lastTradeGameDay
          || multiplierUnits.units() <= 0L) {
        throw new IllegalArgumentException("commodity cash contract values are invalid");
      }
      this.multiplierUnits = Objects.requireNonNull(multiplierUnits, "multiplierUnits");
    }

    /** 返回商品来源 Mod。 */
    public String sourceModId() {
      return sourceModId;
    }

    /** 返回来源内商品 ID。 */
    public String commodityId() {
      return commodityId;
    }

    /** 返回冻结合约工具身份。 */
    public String contractInstrumentId() {
      return contractInstrumentId;
    }

    /** 返回最后交易日。 */
    public long lastTradeGameDay() {
      return lastTradeGameDay;
    }

    /** 返回到期游戏日。 */
    public long expiryGameDay() {
      return expiryGameDay;
    }

    /** 返回数量乘数。 */
    public Quantity multiplierUnits() {
      return multiplierUnits;
    }
  }

  /** 商品预览的只读经济结果。 */
  public static final class CommodityTradePreviewV1 {
    final ObservationV1 observation;
    final CommodityCashflowKindV1 kind;
    final String accountId;
    final CommodityCashContractViewV1 contract;
    final Quantity quantity;
    final Price price;
    final Money notional;
    final Money fee;
    final Money marginDelta;
    final Money realizedPnl;
    final Money cashDelta;
    final Money availableCash;
    final Money requiredCash;
    final boolean sufficientCash;

    CommodityTradePreviewV1(
        ObservationV1 observation,
        CommodityCashflowKindV1 kind,
        String accountId,
        CommodityCashContractViewV1 contract,
        Quantity quantity,
        Price price,
        Money notional,
        Money fee,
        Money marginDelta,
        Money realizedPnl,
        Money cashDelta,
        Money availableCash,
        Money requiredCash,
        boolean sufficientCash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.kind = Objects.requireNonNull(kind, "kind");
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.price = Objects.requireNonNull(price, "price");
      this.notional = Objects.requireNonNull(notional, "notional");
      this.fee = Objects.requireNonNull(fee, "fee");
      this.marginDelta = Objects.requireNonNull(marginDelta, "marginDelta");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.cashDelta = Objects.requireNonNull(cashDelta, "cashDelta");
      this.availableCash = Objects.requireNonNull(availableCash, "availableCash");
      this.requiredCash = Objects.requireNonNull(requiredCash, "requiredCash");
      this.sufficientCash = sufficientCash;
    }

    /** 返回预览时绑定的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 OPEN 或 CLOSE。 */
    public CommodityCashflowKindV1 kind() {
      return kind;
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回冻结合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回预计价格。 */
    public Price price() {
      return price;
    }

    /** 返回名义价值。 */
    public Money notional() {
      return notional;
    }

    /** 返回费用。 */
    public Money fee() {
      return fee;
    }

    /** 返回保证金变化。 */
    public Money marginDelta() {
      return marginDelta;
    }

    /** 返回预计已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回现金流。 */
    public Money cashDelta() {
      return cashDelta;
    }

    /** 返回可用现金。 */
    public Money availableCash() {
      return availableCash;
    }

    /** 返回所需现金。 */
    public Money requiredCash() {
      return requiredCash;
    }

    /** 返回现金是否充足。 */
    public boolean sufficientCash() {
      return sufficientCash;
    }
  }

  /** 商品开仓或平仓的已提交结果。 */
  public static final class CommodityTradeResultV1 {
    final ObservationV1 observation;
    final MutationStatusV1 status;
    final CommodityCashflowKindV1 kind;
    final String accountId;
    final CommodityCashContractViewV1 contract;
    final Quantity quantity;
    final Price price;
    final Money notional;
    final Money fee;
    final Money marginDelta;
    final Money realizedPnl;
    final Money cashDelta;

    CommodityTradeResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        CommodityCashflowKindV1 kind,
        String accountId,
        CommodityCashContractViewV1 contract,
        Quantity quantity,
        Price price,
        Money notional,
        Money fee,
        Money marginDelta,
        Money realizedPnl,
        Money cashDelta) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.kind = Objects.requireNonNull(kind, "kind");
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.price = Objects.requireNonNull(price, "price");
      this.notional = Objects.requireNonNull(notional, "notional");
      this.fee = Objects.requireNonNull(fee, "fee");
      this.marginDelta = Objects.requireNonNull(marginDelta, "marginDelta");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.cashDelta = Objects.requireNonNull(cashDelta, "cashDelta");
    }

    /** 返回提交时绑定 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回 OPEN 或 CLOSE。 */
    public CommodityCashflowKindV1 kind() {
      return kind;
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回冻结合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回成交价格。 */
    public Price price() {
      return price;
    }

    /** 返回名义价值。 */
    public Money notional() {
      return notional;
    }

    /** 返回费用。 */
    public Money fee() {
      return fee;
    }

    /** 返回保证金变化。 */
    public Money marginDelta() {
      return marginDelta;
    }

    /** 返回已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回现金流。 */
    public Money cashDelta() {
      return cashDelta;
    }
  }

  /** 商品多合约记价结果。 */
  public static final class CommodityMarkResultV1 {
    final ObservationV1 observation;
    final MutationStatusV1 status;
    final List<String> contractInstrumentIds;

    CommodityMarkResultV1(
        ObservationV1 observation, MutationStatusV1 status, List<String> contractInstrumentIds) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.contractInstrumentIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(contractInstrumentIds, "contractInstrumentIds")));
    }

    /** 返回结果 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回已标记合约。 */
    public List<String> contractInstrumentIds() {
      return contractInstrumentIds;
    }
  }

  /** 商品到期多账户原子结算结果。 */
  public static final class CommodityExpiryResultV1 {
    final ObservationV1 observation;
    final MutationStatusV1 status;
    final List<CommodityExpirySettlementV1> settlements;

    CommodityExpiryResultV1(
        ObservationV1 observation,
        MutationStatusV1 status,
        List<CommodityExpirySettlementV1> settlements) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.settlements =
          Collections.unmodifiableList(
              new ArrayList<CommodityExpirySettlementV1>(
                  Objects.requireNonNull(settlements, "settlements")));
    }

    /** 返回结果 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回按账户排序的结算记录。 */
    public List<CommodityExpirySettlementV1> settlements() {
      return settlements;
    }
  }

  /** 单个商品到期最终 mark。 */
  public static final class CommodityFinalMarkV1 {
    final long gameDay;
    final Price price;
    final long certifiedAtTick;

    CommodityFinalMarkV1(long gameDay, Price price, long certifiedAtTick) {
      if (gameDay < 0L || certifiedAtTick < 0L) {
        throw new IllegalArgumentException("commodity final mark time is invalid");
      }
      this.gameDay = gameDay;
      this.price = Objects.requireNonNull(price, "price");
      this.certifiedAtTick = certifiedAtTick;
    }

    /** 返回 mark 游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回最终价格。 */
    public Price price() {
      return price;
    }

    /** 返回认证 tick。 */
    public long certifiedAtTick() {
      return certifiedAtTick;
    }
  }

  /** 一个账户的商品到期现金结算。 */
  public static final class CommodityExpirySettlementV1 {
    final String accountId;
    final CommodityCashContractViewV1 contract;
    final long gameDay;
    final Quantity longQuantity;
    final Quantity shortQuantity;
    final Money cashDelta;
    final Money marginRelease;
    final Money realizedPnl;
    final CommodityFinalMarkV1 finalMark;

    CommodityExpirySettlementV1(
        String accountId,
        CommodityCashContractViewV1 contract,
        long gameDay,
        Quantity longQuantity,
        Quantity shortQuantity,
        Money cashDelta,
        Money marginRelease,
        Money realizedPnl,
        CommodityFinalMarkV1 finalMark) {
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      if (gameDay < 0L || marginRelease.isNegative()) {
        throw new IllegalArgumentException("commodity expiry settlement values are invalid");
      }
      this.gameDay = gameDay;
      this.longQuantity = Objects.requireNonNull(longQuantity, "longQuantity");
      this.shortQuantity = Objects.requireNonNull(shortQuantity, "shortQuantity");
      if (longQuantity.units() == 0L && shortQuantity.units() == 0L) {
        throw new IllegalArgumentException("commodity expiry settlement has no quantity");
      }
      this.cashDelta = Objects.requireNonNull(cashDelta, "cashDelta");
      this.marginRelease = Objects.requireNonNull(marginRelease, "marginRelease");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.finalMark = Objects.requireNonNull(finalMark, "finalMark");
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回冻结合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回结算日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回结算多头数量。 */
    public Quantity longQuantity() {
      return longQuantity;
    }

    /** 返回结算空头数量。 */
    public Quantity shortQuantity() {
      return shortQuantity;
    }

    /** 返回现金变化。 */
    public Money cashDelta() {
      return cashDelta;
    }

    /** 返回释放保证金。 */
    public Money marginRelease() {
      return marginRelease;
    }

    /** 返回已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回最终 mark。 */
    public CommodityFinalMarkV1 finalMark() {
      return finalMark;
    }
  }

  /** 商品持仓的最近一次 mark。 */
  public static final class CommodityBookPositionMarkV1 {
    final long gameDay;
    final Price price;
    final Money unrealizedPnl;

    CommodityBookPositionMarkV1(long gameDay, Price price, Money unrealizedPnl) {
      if (gameDay < 0L) {
        throw new IllegalArgumentException("commodity position mark day is invalid");
      }
      this.gameDay = gameDay;
      this.price = Objects.requireNonNull(price, "price");
      this.unrealizedPnl = Objects.requireNonNull(unrealizedPnl, "unrealizedPnl");
    }

    /** 返回 mark 日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回 mark 价格。 */
    public Price price() {
      return price;
    }

    /** 返回浮动盈亏。 */
    public Money unrealizedPnl() {
      return unrealizedPnl;
    }
  }

  /** 商品 book 中的公开持仓投影。 */
  public static final class CommodityBookPositionV1 {
    final String accountId;
    final CommodityCashContractViewV1 contract;
    final CommodityPositionSideV1 side;
    final Quantity quantity;
    final Price entryPrice;
    final long openedGameDay;
    final Money initialMargin;
    final Money maintenanceMargin;
    final CommodityBookPositionMarkV1 lastMark;

    CommodityBookPositionV1(
        String accountId,
        CommodityCashContractViewV1 contract,
        CommodityPositionSideV1 side,
        Quantity quantity,
        Price entryPrice,
        long openedGameDay,
        Money initialMargin,
        Money maintenanceMargin,
        CommodityBookPositionMarkV1 lastMark) {
      this.accountId = requireText(accountId, "accountId");
      this.contract = Objects.requireNonNull(contract, "contract");
      this.side = Objects.requireNonNull(side, "side");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.entryPrice = Objects.requireNonNull(entryPrice, "entryPrice");
      if (openedGameDay < 0L
          || initialMargin.isNegative()
          || maintenanceMargin.isNegative()
          || maintenanceMargin.compareTo(initialMargin) > 0) {
        throw new IllegalArgumentException("commodity book position values are invalid");
      }
      this.openedGameDay = openedGameDay;
      this.initialMargin = initialMargin;
      this.maintenanceMargin = maintenanceMargin;
      this.lastMark = lastMark;
    }

    /** 返回账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回合约。 */
    public CommodityCashContractViewV1 contract() {
      return contract;
    }

    /** 返回方向。 */
    public CommodityPositionSideV1 side() {
      return side;
    }

    /** 返回剩余数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回开仓价格。 */
    public Price entryPrice() {
      return entryPrice;
    }

    /** 返回开仓日。 */
    public long openedGameDay() {
      return openedGameDay;
    }

    /** 返回初始保证金。 */
    public Money initialMargin() {
      return initialMargin;
    }

    /** 返回维持保证金。 */
    public Money maintenanceMargin() {
      return maintenanceMargin;
    }

    /** 返回最近 mark。 */
    public Optional<CommodityBookPositionMarkV1> lastMark() {
      return Optional.ofNullable(lastMark);
    }
  }

  /** 商品 book 中的公开 mark 投影。 */
  public static final class CommodityBookMarkV1 {
    final String contractInstrumentId;
    final long gameDay;
    final Price price;

    CommodityBookMarkV1(String contractInstrumentId, long gameDay, Price price) {
      this.contractInstrumentId =
          requireVisibleIdentifierValue(
              contractInstrumentId, "contractInstrumentId", 160, "commodity book mark");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("commodity book mark day is invalid");
      }
      this.gameDay = gameDay;
      this.price = Objects.requireNonNull(price, "price");
    }

    /** 返回合约身份。 */
    public String contractInstrumentId() {
      return contractInstrumentId;
    }

    /** 返回 mark 日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回 mark 价格。 */
    public Price price() {
      return price;
    }
  }

  /** 商品 book 的只读公开视图，不包含内部 intent/command/policy/source hash。 */
  public static final class CommodityBookViewV1 {
    final ObservationV1 observation;
    final List<CommodityBookPositionV1> positions;
    final List<CommodityExpirySettlementV1> expiries;
    final List<CommodityBookMarkV1> marks;

    CommodityBookViewV1(
        ObservationV1 observation,
        List<CommodityBookPositionV1> positions,
        List<CommodityExpirySettlementV1> expiries,
        List<CommodityBookMarkV1> marks) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.positions =
          Collections.unmodifiableList(
              new ArrayList<CommodityBookPositionV1>(
                  Objects.requireNonNull(positions, "positions")));
      this.expiries =
          Collections.unmodifiableList(
              new ArrayList<CommodityExpirySettlementV1>(
                  Objects.requireNonNull(expiries, "expiries")));
      this.marks =
          Collections.unmodifiableList(
              new ArrayList<CommodityBookMarkV1>(Objects.requireNonNull(marks, "marks")));
    }

    /** 返回读取时绑定 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回公开持仓。 */
    public List<CommodityBookPositionV1> positions() {
      return positions;
    }

    /** 返回到期记录。 */
    public List<CommodityExpirySettlementV1> expiries() {
      return expiries;
    }

    /** 返回公开 mark。 */
    public List<CommodityBookMarkV1> marks() {
      return marks;
    }
  }

  /** 保证金容量命令的稳定结果状态。 */
  public enum MarginCapacityMutationStatusV1 {
    RESERVED,
    RELEASED,
    CONSUMED,
    REPLAYED
  }

  /** 强类型影子保证金容量修改结果。 */
  public static final class MarginCapacityMutationResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String accountId;
    final MarginCapacityMutationStatusV1 resultStatus;
    final MarginCapacityEntryV1 entry;
    final Money totalHeld;
    final String journalStateHash;

    MarginCapacityMutationResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String accountId,
        MarginCapacityMutationStatusV1 resultStatus,
        MarginCapacityEntryV1 entry,
        Money totalHeld,
        String journalStateHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.accountId = requireText(accountId, "accountId");
      this.resultStatus = Objects.requireNonNull(resultStatus, "resultStatus");
      this.entry = Objects.requireNonNull(entry, "entry");
      this.totalHeld = Objects.requireNonNull(totalHeld, "totalHeld");
      if (totalHeld.isNegative()) {
        throw new IllegalArgumentException("totalHeld must be non-negative");
      }
      if (!isLowerHex64(journalStateHash)) {
        throw new IllegalArgumentException("journalStateHash must be lower-case SHA-256");
      }
      if ((status == MutationStatusV1.REPLAYED)
          != (resultStatus == MarginCapacityMutationStatusV1.REPLAYED)) {
        throw new IllegalArgumentException("margin capacity status and replay state disagree");
      }
      this.journalStateHash = journalStateHash;
    }

    /** 返回 envelope mutation 状态。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回命令绑定的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回容量 registry 所属账户。 */
    public String accountId() {
      return accountId;
    }

    /** 返回 RESERVED、RELEASED、CONSUMED 或 REPLAYED。 */
    public MarginCapacityMutationStatusV1 resultStatus() {
      return resultStatus;
    }

    /** 返回命令对应的不可变容量条目。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "MarginCapacityEntryV1 is deeply immutable; sharing avoids a per-read copy.")
    public MarginCapacityEntryV1 entry() {
      return entry;
    }

    /** 返回命令完成后该账户的 held 总容量。 */
    public Money totalHeld() {
      return totalHeld;
    }

    /** 返回命令完成后的 journal 规范哈希。 */
    public String journalStateHash() {
      return journalStateHash;
    }
  }

  /** 一笔外部钱包账本交易的强类型提交结果。 */
  public static final class LedgerCommitResultV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String transactionId;
    final boolean replayed;
    final long cashMinorUnits;

    LedgerCommitResultV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String transactionId,
        boolean replayed,
        long cashMinorUnits) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = requireText(transactionId, "transactionId");
      this.replayed = replayed;
      this.cashMinorUnits = cashMinorUnits;
      if ((status == MutationStatusV1.REPLAYED) != replayed
          || status == MutationStatusV1.UNCHANGED) {
        throw new IllegalArgumentException("ledger commit status and replay flag disagree");
      }
    }

    /** 返回提交状态。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回提交后的 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回已提交或重放的交易身份。 */
    public String transactionId() {
      return transactionId;
    }

    /** 返回是否发生精确幂等重放。 */
    public boolean replayed() {
      return replayed;
    }

    /** 返回提交后 CASH_FREE 的 minor units。 */
    public long cashMinorUnits() {
      return cashMinorUnits;
    }
  }

  /** 不依赖原命令内存的持久化终止回执只读视图；账本交易为 Rust ABI 输出的 typed 值。 */
  public static final class TerminationReceiptViewV1 {
    final ObservationV1 observation;
    final String transactionId;
    final String auditBatchIdentityHash;
    final LedgerTransaction ledgerTransaction;
    final long settledQuantity;
    final Price referencePrice;
    final Money grossNotional;
    final Money explicitHaircut;
    final Money grossCashflow;
    final Money carryingAmount;
    final Money terminationFee;
    final Money netCashflow;
    final Money cashIncrease;
    final Money cashDecrease;
    final Money debtIncrease;
    final Money realizedPnl;
    final long beforePositionVersion;
    final String beforePositionHash;
    final long afterPositionVersion;
    final String afterPositionHash;

    TerminationReceiptViewV1(
        ObservationV1 observation,
        String transactionId,
        String auditBatchIdentityHash,
        LedgerTransaction ledgerTransaction,
        long settledQuantity,
        Price referencePrice,
        Money grossNotional,
        Money explicitHaircut,
        Money grossCashflow,
        Money carryingAmount,
        Money terminationFee,
        Money netCashflow,
        Money cashIncrease,
        Money cashDecrease,
        Money debtIncrease,
        Money realizedPnl,
        long beforePositionVersion,
        String beforePositionHash,
        long afterPositionVersion,
        String afterPositionHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = Objects.requireNonNull(transactionId, "transactionId");
      this.auditBatchIdentityHash =
          Objects.requireNonNull(auditBatchIdentityHash, "auditBatchIdentityHash");
      this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
      this.settledQuantity = settledQuantity;
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.grossNotional = Objects.requireNonNull(grossNotional, "grossNotional");
      this.explicitHaircut = Objects.requireNonNull(explicitHaircut, "explicitHaircut");
      this.grossCashflow = Objects.requireNonNull(grossCashflow, "grossCashflow");
      this.carryingAmount = Objects.requireNonNull(carryingAmount, "carryingAmount");
      this.terminationFee = Objects.requireNonNull(terminationFee, "terminationFee");
      this.netCashflow = Objects.requireNonNull(netCashflow, "netCashflow");
      this.cashIncrease = Objects.requireNonNull(cashIncrease, "cashIncrease");
      this.cashDecrease = Objects.requireNonNull(cashDecrease, "cashDecrease");
      this.debtIncrease = Objects.requireNonNull(debtIncrease, "debtIncrease");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.beforePositionVersion = beforePositionVersion;
      this.beforePositionHash = Objects.requireNonNull(beforePositionHash, "beforePositionHash");
      this.afterPositionVersion = afterPositionVersion;
      this.afterPositionHash = Objects.requireNonNull(afterPositionHash, "afterPositionHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String transactionId() {
      return transactionId;
    }

    public String auditBatchIdentityHash() {
      return auditBatchIdentityHash;
    }

    /** 返回 Rust 权威交易的不可变副本，金额保持 minor units、数量保持 units。 */
    public LedgerTransaction ledgerTransaction() {
      return ledgerTransaction.copy();
    }

    public long settledQuantity() {
      return settledQuantity;
    }

    public Price referencePrice() {
      return referencePrice;
    }

    public Money grossNotional() {
      return grossNotional;
    }

    public Money explicitHaircut() {
      return explicitHaircut;
    }

    public Money grossCashflow() {
      return grossCashflow;
    }

    public Money carryingAmount() {
      return carryingAmount;
    }

    public Money terminationFee() {
      return terminationFee;
    }

    public Money netCashflow() {
      return netCashflow;
    }

    public Money cashIncrease() {
      return cashIncrease;
    }

    public Money cashDecrease() {
      return cashDecrease;
    }

    public Money debtIncrease() {
      return debtIncrease;
    }

    public Money realizedPnl() {
      return realizedPnl;
    }

    public long beforePositionVersion() {
      return beforePositionVersion;
    }

    public String beforePositionHash() {
      return beforePositionHash;
    }

    public long afterPositionVersion() {
      return afterPositionVersion;
    }

    public String afterPositionHash() {
      return afterPositionHash;
    }
  }

  /** 一笔 NPC 现金终止结算的强类型回执；账本交易直接来自 Rust typed 投影。 */
  public static final class TerminationSettlementReceiptV1 {
    final MutationStatusV1 status;
    final ObservationV1 observation;
    final String transactionId;
    final LedgerTransaction ledgerTransaction;
    final boolean replayed;
    final long settledQuantity;
    final Price referencePrice;
    final Money grossNotional;
    final Money explicitHaircut;
    final Money grossCashflow;
    final Money carryingAmount;
    final Money terminationFee;
    final Money netCashflow;
    final Money cashIncrease;
    final Money cashDecrease;
    final Money debtIncrease;
    final Money realizedPnl;
    final Long beforePositionVersion;
    final String beforePositionHash;
    final Long afterPositionVersion;
    final String afterPositionHash;

    TerminationSettlementReceiptV1(
        MutationStatusV1 status,
        ObservationV1 observation,
        String transactionId,
        LedgerTransaction ledgerTransaction,
        boolean replayed,
        long settledQuantity,
        Price referencePrice,
        Money grossNotional,
        Money explicitHaircut,
        Money grossCashflow,
        Money carryingAmount,
        Money terminationFee,
        Money netCashflow,
        Money cashIncrease,
        Money cashDecrease,
        Money debtIncrease,
        Money realizedPnl,
        Long beforePositionVersion,
        String beforePositionHash,
        Long afterPositionVersion,
        String afterPositionHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.observation = Objects.requireNonNull(observation, "observation");
      this.transactionId = requireText(transactionId, "transactionId");
      this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
      this.replayed = replayed;
      boolean beforePresent = beforePositionVersion != null;
      boolean afterPresent = afterPositionVersion != null;
      if (settledQuantity <= 0L
          || (status == MutationStatusV1.REPLAYED) != replayed
          || status == MutationStatusV1.UNCHANGED
          || ((beforePositionVersion == null) != (beforePositionHash == null))
          || ((afterPositionVersion == null) != (afterPositionHash == null))
          || beforePresent != afterPresent
          || (afterPositionVersion != null && afterPositionVersion.longValue() <= 0L)
          || (status == MutationStatusV1.APPLIED
              && (beforePositionVersion == null || afterPositionVersion == null))) {
        throw new IllegalArgumentException("termination receipt state is inconsistent");
      }
      this.settledQuantity = settledQuantity;
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.grossNotional = Objects.requireNonNull(grossNotional, "grossNotional");
      this.explicitHaircut = Objects.requireNonNull(explicitHaircut, "explicitHaircut");
      this.grossCashflow = Objects.requireNonNull(grossCashflow, "grossCashflow");
      this.carryingAmount = Objects.requireNonNull(carryingAmount, "carryingAmount");
      this.terminationFee = Objects.requireNonNull(terminationFee, "terminationFee");
      this.netCashflow = Objects.requireNonNull(netCashflow, "netCashflow");
      this.cashIncrease = Objects.requireNonNull(cashIncrease, "cashIncrease");
      this.cashDecrease = Objects.requireNonNull(cashDecrease, "cashDecrease");
      this.debtIncrease = Objects.requireNonNull(debtIncrease, "debtIncrease");
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
      this.beforePositionVersion = beforePositionVersion;
      this.beforePositionHash = beforePositionHash;
      this.afterPositionVersion = afterPositionVersion;
      this.afterPositionHash = afterPositionHash;
    }

    /** 返回 APPLIED 或 REPLAYED。 */
    public MutationStatusV1 status() {
      return status;
    }

    /** 返回结算后的权威 observation。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回终止账本交易身份。 */
    public String transactionId() {
      return transactionId;
    }

    /** 返回 Rust 终止账本交易的不可变值副本。 */
    public LedgerTransaction ledgerTransaction() {
      return ledgerTransaction.copy();
    }

    /** 判断本次调用是否精确重放既有账本交易。 */
    public boolean replayed() {
      return replayed;
    }

    /** 返回已结算多头数量。 */
    public long settledQuantity() {
      return settledQuantity;
    }

    /** 返回已认证终止参考价。 */
    public Price referencePrice() {
      return referencePrice;
    }

    /** 返回终止前名义金额。 */
    public Money grossNotional() {
      return grossNotional;
    }

    /** 返回显式终止折价。 */
    public Money explicitHaircut() {
      return explicitHaircut;
    }

    /** 返回扣除显式折价后的金额。 */
    public Money grossCashflow() {
      return grossCashflow;
    }

    /** 返回已结算持仓成本。 */
    public Money carryingAmount() {
      return carryingAmount;
    }

    /** 返回终止费用。 */
    public Money terminationFee() {
      return terminationFee;
    }

    /** 返回有符号净现金流。 */
    public Money netCashflow() {
      return netCashflow;
    }

    /** 返回自由现金增加额。 */
    public Money cashIncrease() {
      return cashIncrease;
    }

    /** 返回自由现金扣除额。 */
    public Money cashDecrease() {
      return cashDecrease;
    }

    /** 返回转为债务的金额。 */
    public Money debtIncrease() {
      return debtIncrease;
    }

    /** 返回相对持仓成本的已实现盈亏。 */
    public Money realizedPnl() {
      return realizedPnl;
    }

    /** 返回结算前持仓版本；重放无法恢复临时证据时为空。 */
    public Optional<Long> beforePositionVersion() {
      return Optional.ofNullable(beforePositionVersion);
    }

    /** 返回结算前持仓哈希；重放无法恢复临时证据时为空。 */
    public Optional<String> beforePositionHash() {
      return Optional.ofNullable(beforePositionHash);
    }

    /** 返回结算后持仓版本；账本重放无法恢复临时证据时为空。 */
    public Optional<Long> afterPositionVersion() {
      return Optional.ofNullable(afterPositionVersion);
    }

    /** 返回结算后持仓哈希；账本重放无法恢复临时证据时为空。 */
    public Optional<String> afterPositionHash() {
      return Optional.ofNullable(afterPositionHash);
    }
  }

  /** ABI132 公开事件事实写入结果。 */
  public static final class PublicEventRecordResultV1 {
    final ObservationV1 observation;
    final String outcome;
    final String sourceHash;
    final long eventCount;
    final String publicEventsStateHash;

    PublicEventRecordResultV1(
        ObservationV1 observation,
        String outcome,
        String sourceHash,
        long eventCount,
        String publicEventsStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.outcome = requireText(outcome, "outcome");
      this.sourceHash = requireText(sourceHash, "sourceHash");
      if (eventCount < 0L || eventCount > 4_294_967_295L) {
        throw new IllegalArgumentException("eventCount exceeds the unsigned 32-bit range");
      }
      this.eventCount = eventCount;
      this.publicEventsStateHash = requireText(publicEventsStateHash, "publicEventsStateHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String outcome() {
      return outcome;
    }

    public String sourceHash() {
      return sourceHash;
    }

    public long eventCount() {
      return eventCount;
    }

    public String publicEventsStateHash() {
      return publicEventsStateHash;
    }
  }

  /** ABI133 当前与前一游戏日公开事件窗口。 */
  public static final class PublicEventsReadResultV1 {
    final ObservationV1 observation;
    final long currentDay;
    final List<PublicEventFactV1> events;
    final long eventCount;
    final String publicEventsStateHash;

    PublicEventsReadResultV1(
        ObservationV1 observation,
        long currentDay,
        List<PublicEventFactV1> events,
        long eventCount,
        String publicEventsStateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      if (currentDay < 0L || eventCount < 0L || eventCount > 4_294_967_295L) {
        throw new IllegalArgumentException("public event window counters are invalid");
      }
      this.currentDay = currentDay;
      this.events =
          Collections.unmodifiableList(
              new ArrayList<PublicEventFactV1>(Objects.requireNonNull(events, "events")));
      this.eventCount = eventCount;
      this.publicEventsStateHash = requireText(publicEventsStateHash, "publicEventsStateHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public long currentDay() {
      return currentDay;
    }

    public List<PublicEventFactV1> events() {
      return events;
    }

    public long eventCount() {
      return eventCount;
    }

    public String publicEventsStateHash() {
      return publicEventsStateHash;
    }
  }

  /** 已从 Rust committed 状态还原的一条公开事件事实。 */
  public static final class PublicEventFactV1 {
    final String sourceHash;
    final long gameDay;
    final String eventType;
    final String eventId;
    final String stage;
    final String marketId;
    final String factionId;
    final List<String> relatedCommodityIds;
    final List<PublicPriceUpdateFactV1> priceUpdates;

    PublicEventFactV1(
        String sourceHash,
        long gameDay,
        String eventType,
        String eventId,
        String stage,
        String marketId,
        String factionId,
        List<String> relatedCommodityIds,
        List<PublicPriceUpdateFactV1> priceUpdates) {
      this.sourceHash = requireText(sourceHash, "sourceHash");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("gameDay must be non-negative");
      }
      this.gameDay = gameDay;
      this.eventType = requireText(eventType, "eventType");
      this.eventId = requireText(eventId, "eventId");
      this.stage = Objects.requireNonNull(stage, "stage");
      this.marketId = Objects.requireNonNull(marketId, "marketId");
      this.factionId = Objects.requireNonNull(factionId, "factionId");
      this.relatedCommodityIds =
          Collections.unmodifiableList(
              new ArrayList<String>(
                  Objects.requireNonNull(relatedCommodityIds, "relatedCommodityIds")));
      this.priceUpdates =
          Collections.unmodifiableList(
              new ArrayList<PublicPriceUpdateFactV1>(
                  Objects.requireNonNull(priceUpdates, "priceUpdates")));
    }

    public String sourceHash() {
      return sourceHash;
    }

    public long gameDay() {
      return gameDay;
    }

    public String eventType() {
      return eventType;
    }

    public String eventId() {
      return eventId;
    }

    public String stage() {
      return stage;
    }

    public String marketId() {
      return marketId;
    }

    public String factionId() {
      return factionId;
    }

    public List<String> relatedCommodityIds() {
      return relatedCommodityIds;
    }

    public List<PublicPriceUpdateFactV1> priceUpdates() {
      return priceUpdates;
    }
  }

  /** 公开事件中持久化的单条价格更新事实。 */
  public static final class PublicPriceUpdateFactV1 {
    final String sourceHash;
    final String marketId;
    final String commodityId;
    final String state;
    final OptionalLong supplyPriceRaw;
    final OptionalLong demandPriceRaw;
    final OptionalLong demandRaw;
    final OptionalLong availableRaw;
    final long timestamp;

    PublicPriceUpdateFactV1(
        String sourceHash,
        String marketId,
        String commodityId,
        String state,
        OptionalLong supplyPriceRaw,
        OptionalLong demandPriceRaw,
        OptionalLong demandRaw,
        OptionalLong availableRaw,
        long timestamp) {
      this.sourceHash = requireText(sourceHash, "sourceHash");
      this.marketId = requireText(marketId, "marketId");
      this.commodityId = requireText(commodityId, "commodityId");
      this.state = requireText(state, "state");
      this.supplyPriceRaw = Objects.requireNonNull(supplyPriceRaw, "supplyPriceRaw");
      this.demandPriceRaw = Objects.requireNonNull(demandPriceRaw, "demandPriceRaw");
      this.demandRaw = Objects.requireNonNull(demandRaw, "demandRaw");
      this.availableRaw = Objects.requireNonNull(availableRaw, "availableRaw");
      if (timestamp < 0L) {
        throw new IllegalArgumentException("timestamp must be non-negative");
      }
      this.timestamp = timestamp;
    }

    public String sourceHash() {
      return sourceHash;
    }

    public String marketId() {
      return marketId;
    }

    public String commodityId() {
      return commodityId;
    }

    public String state() {
      return state;
    }

    public OptionalLong supplyPriceRaw() {
      return supplyPriceRaw;
    }

    public OptionalLong demandPriceRaw() {
      return demandPriceRaw;
    }

    public OptionalLong demandRaw() {
      return demandRaw;
    }

    public OptionalLong availableRaw() {
      return availableRaw;
    }

    public long timestamp() {
      return timestamp;
    }
  }

  /** ABI117 市场会话原子推进结果。 */
  public static final class AdvanceMarketSessionResultV1 {
    /** 推进结果状态。 */
    public enum StatusV1 {
      APPLIED,
      REPLAYED,
      REJECTED
    }

    /** 推进前后的市场游标。 */
    public static final class PositionV1 {
      final long dayId;
      final long localTick;
      final long ledgerTick;
      final boolean closed;

      PositionV1(long dayId, long localTick, long ledgerTick, boolean closed) {
        if (dayId < 0L || localTick < 0L || ledgerTick < 0L) {
          throw new IllegalArgumentException("market position counters must be non-negative");
        }
        this.dayId = dayId;
        this.localTick = localTick;
        this.ledgerTick = ledgerTick;
        this.closed = closed;
      }

      public long dayId() {
        return dayId;
      }

      public long localTick() {
        return localTick;
      }

      public long ledgerTick() {
        return ledgerTick;
      }

      public boolean closed() {
        return closed;
      }
    }

    /** 单个已执行市场 tick 的成交与过期回执。 */
    public static final class TickV1 {
      final long dayId;
      final long localTick;
      final long ledgerTick;
      final List<String> fillIds;
      final List<String> expiredOrderIds;

      TickV1(
          long dayId,
          long localTick,
          long ledgerTick,
          List<String> fillIds,
          List<String> expiredOrderIds) {
        this.dayId = dayId;
        this.localTick = localTick;
        this.ledgerTick = ledgerTick;
        this.fillIds =
            Collections.unmodifiableList(
                new ArrayList<String>(Objects.requireNonNull(fillIds, "fillIds")));
        this.expiredOrderIds =
            Collections.unmodifiableList(
                new ArrayList<String>(Objects.requireNonNull(expiredOrderIds, "expiredOrderIds")));
      }

      public long dayId() {
        return dayId;
      }

      public long localTick() {
        return localTick;
      }

      public long ledgerTick() {
        return ledgerTick;
      }

      public List<String> fillIds() {
        return fillIds;
      }

      public List<String> expiredOrderIds() {
        return expiredOrderIds;
      }
    }

    final ObservationV1 observation;
    final StatusV1 status;
    final String requestId;
    final PositionV1 from;
    final PositionV1 to;
    final List<TickV1> ticks;
    final List<Long> closedDays;
    final Long fundServiceAfterTick;
    final Long fundServiceAfterDay;
    final Long dividendServiceAfterDay;
    final String rejectionReasonCode;
    final String rejectionDiagnosticCode;
    final String rejectionDiagnostic;

    AdvanceMarketSessionResultV1(
        ObservationV1 observation,
        StatusV1 status,
        String requestId,
        PositionV1 from,
        PositionV1 to,
        List<TickV1> ticks,
        List<Long> closedDays,
        Long fundServiceAfterTick,
        Long fundServiceAfterDay,
        Long dividendServiceAfterDay,
        String rejectionReasonCode,
        String rejectionDiagnosticCode,
        String rejectionDiagnostic) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = Objects.requireNonNull(status, "status");
      this.requestId = requireText(requestId, "requestId");
      this.from = from;
      this.to = to;
      this.ticks =
          Collections.unmodifiableList(
              new ArrayList<TickV1>(Objects.requireNonNull(ticks, "ticks")));
      this.closedDays =
          Collections.unmodifiableList(
              new ArrayList<Long>(Objects.requireNonNull(closedDays, "closedDays")));
      this.fundServiceAfterTick = fundServiceAfterTick;
      this.fundServiceAfterDay = fundServiceAfterDay;
      this.dividendServiceAfterDay = dividendServiceAfterDay;
      this.rejectionReasonCode = rejectionReasonCode;
      this.rejectionDiagnosticCode = rejectionDiagnosticCode;
      this.rejectionDiagnostic = rejectionDiagnostic;
    }

    static AdvanceMarketSessionResultV1 rejected(
        ObservationV1 observation,
        String requestId,
        String reasonCode,
        String diagnosticCode,
        String diagnostic) {
      return new AdvanceMarketSessionResultV1(
          observation,
          StatusV1.REJECTED,
          requestId,
          null,
          null,
          Collections.<TickV1>emptyList(),
          Collections.<Long>emptyList(),
          null,
          null,
          null,
          reasonCode,
          diagnosticCode,
          diagnostic);
    }

    public ObservationV1 observation() {
      return observation;
    }

    public StatusV1 status() {
      return status;
    }

    public boolean applied() {
      return status == StatusV1.APPLIED;
    }

    public boolean replayed() {
      return status == StatusV1.REPLAYED;
    }

    public boolean rejected() {
      return status == StatusV1.REJECTED;
    }

    public String requestId() {
      return requestId;
    }

    public PositionV1 from() {
      return from;
    }

    public PositionV1 to() {
      return to;
    }

    public List<TickV1> ticks() {
      return ticks;
    }

    public List<Long> closedDays() {
      return closedDays;
    }

    public OptionalLong fundServiceAfterTick() {
      return fundServiceAfterTick == null
          ? OptionalLong.empty()
          : OptionalLong.of(fundServiceAfterTick.longValue());
    }

    public OptionalLong fundServiceAfterDay() {
      return fundServiceAfterDay == null
          ? OptionalLong.empty()
          : OptionalLong.of(fundServiceAfterDay.longValue());
    }

    public OptionalLong dividendServiceAfterDay() {
      return dividendServiceAfterDay == null
          ? OptionalLong.empty()
          : OptionalLong.of(dividendServiceAfterDay.longValue());
    }

    public Optional<String> rejectionReasonCode() {
      return Optional.ofNullable(rejectionReasonCode);
    }

    public Optional<String> rejectionDiagnosticCode() {
      return Optional.ofNullable(rejectionDiagnosticCode);
    }

    public Optional<String> rejectionDiagnostic() {
      return Optional.ofNullable(rejectionDiagnostic);
    }
  }

  /** ABI118 终止工作流的信封级变更状态。 */
  public static final class HostRuntimeSnapshotResultV1 {
    final ObservationV1 observation;
    final String revisionKey;
    final byte[] campaignStartConfigurationSnapshot;
    final String marketStateHash;
    final Map<String, FillStagedCommitMarketStateV1> markets;
    final FillStagedCommitMarketStateV1 primary;
    final Map<String, Price> previousCleanMarks;
    final Map<String, List<Price>> recentCleanMarks;
    final CashTradingAccountReadViewV1 account;
    final CashTradingOrderReadViewV1 orders;
    final RiskReadResultV1 risk;
    final long positionValueMinorUnits;
    final long availableToWithdrawMinorUnits;
    final List<CompanyLifecycleStateV1> companyStates;
    final Map<String, CompanyLifecycleStateV1> companiesByInstrument;
    final Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive;
    final Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger;

    HostRuntimeSnapshotResultV1(
        ObservationV1 observation,
        String revisionKey,
        byte[] campaignStartConfigurationSnapshot,
        String marketStateHash,
        Map<String, FillStagedCommitMarketStateV1> markets,
        FillStagedCommitMarketStateV1 primary,
        Map<String, Price> previousCleanMarks,
        Map<String, List<Price>> recentCleanMarks,
        CashTradingAccountReadViewV1 account,
        CashTradingOrderReadViewV1 orders,
        RiskReadResultV1 risk,
        long positionValueMinorUnits,
        long availableToWithdrawMinorUnits,
        List<CompanyLifecycleStateV1> companyStates,
        Map<String, CompanyLifecycleStateV1> companiesByInstrument,
        Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive,
        Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.revisionKey = requireText(revisionKey, "revisionKey");
      this.campaignStartConfigurationSnapshot =
          campaignStartConfigurationSnapshot == null
              ? null
              : campaignStartConfigurationSnapshot.clone();
      this.marketStateHash = requireSha256Text(marketStateHash, "marketStateHash");
      this.markets =
          Collections.unmodifiableMap(
              new TreeMap<String, FillStagedCommitMarketStateV1>(
                  Objects.requireNonNull(markets, "markets")));
      this.primary = Objects.requireNonNull(primary, "primary");
      this.previousCleanMarks =
          Collections.unmodifiableMap(
              new TreeMap<String, Price>(
                  Objects.requireNonNull(previousCleanMarks, "previousCleanMarks")));
      this.recentCleanMarks =
          Collections.unmodifiableMap(
              new TreeMap<String, List<Price>>(
                  Objects.requireNonNull(recentCleanMarks, "recentCleanMarks")));
      this.account = Objects.requireNonNull(account, "account");
      this.orders = Objects.requireNonNull(orders, "orders");
      this.risk = Objects.requireNonNull(risk, "risk");
      this.positionValueMinorUnits = positionValueMinorUnits;
      this.availableToWithdrawMinorUnits = availableToWithdrawMinorUnits;
      this.companyStates =
          Collections.unmodifiableList(
              new ArrayList<CompanyLifecycleStateV1>(
                  Objects.requireNonNull(companyStates, "companyStates")));
      this.companiesByInstrument =
          Collections.unmodifiableMap(
              new TreeMap<String, CompanyLifecycleStateV1>(
                  Objects.requireNonNull(companiesByInstrument, "companiesByInstrument")));
      this.companyNewsArchive = Objects.requireNonNull(companyNewsArchive, "companyNewsArchive");
      this.industryDisruptionLedger =
          Objects.requireNonNull(industryDisruptionLedger, "industryDisruptionLedger");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String revisionKey() {
      return revisionKey;
    }

    public Optional<byte[]> campaignStartConfigurationSnapshot() {
      return campaignStartConfigurationSnapshot == null
          ? Optional.empty()
          : Optional.of(campaignStartConfigurationSnapshot.clone());
    }

    public String marketStateHash() {
      return marketStateHash;
    }

    public Map<String, FillStagedCommitMarketStateV1> markets() {
      return markets;
    }

    public FillStagedCommitMarketStateV1 primary() {
      return primary;
    }

    public Map<String, Price> previousCleanMarks() {
      return previousCleanMarks;
    }

    public Map<String, List<Price>> recentCleanMarks() {
      return recentCleanMarks;
    }

    public CashTradingAccountReadViewV1 account() {
      return account;
    }

    public CashTradingOrderReadViewV1 orders() {
      return orders;
    }

    public RiskReadResultV1 risk() {
      return risk;
    }

    public long positionValueMinorUnits() {
      return positionValueMinorUnits;
    }

    public long availableToWithdrawMinorUnits() {
      return availableToWithdrawMinorUnits;
    }

    public List<CompanyLifecycleStateV1> companyStates() {
      return companyStates;
    }

    public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
      return Optional.ofNullable(companiesByInstrument.get(instrumentId));
    }

    public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
      return companyNewsArchive;
    }

    public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
      return industryDisruptionLedger;
    }
  }

  /** ABI124 单页价格历史结果。 */
  public static final class HostRuntimePriceHistoryResultV1 {
    final ObservationV1 observation;
    final List<CommittedPriceSampleV1> samples;

    HostRuntimePriceHistoryResultV1(
        ObservationV1 observation, List<CommittedPriceSampleV1> samples) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.samples =
          Collections.unmodifiableList(
              new ArrayList<CommittedPriceSampleV1>(Objects.requireNonNull(samples, "samples")));
    }

    public ObservationV1 observation() {
      return observation;
    }

    public List<CommittedPriceSampleV1> samples() {
      return samples;
    }
  }

  static final class HostMarketLaneV1 {
    final String instrumentId;
    final FillStagedCommitMarketStateV1 state;

    HostMarketLaneV1(String instrumentId, FillStagedCommitMarketStateV1 state) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.state = Objects.requireNonNull(state, "state");
    }

    String instrumentId() {
      return instrumentId;
    }

    FillStagedCommitMarketStateV1 state() {
      return state;
    }
  }

  static final class ParsedCompanyProjection {
    final List<CompanyLifecycleStateV1> states;
    final Map<String, CompanyLifecycleStateV1> byInstrument;
    final Optional<CompanyNewsArchiveSnapshotV1> newsArchive;
    final Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger;

    ParsedCompanyProjection(
        List<CompanyLifecycleStateV1> states,
        Map<String, CompanyLifecycleStateV1> byInstrument,
        Optional<CompanyNewsArchiveSnapshotV1> newsArchive,
        Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger) {
      this.states = states;
      this.byInstrument = byInstrument;
      this.newsArchive = newsArchive;
      this.industryLedger = industryLedger;
    }

    List<CompanyLifecycleStateV1> states() {
      return states;
    }

    Map<String, CompanyLifecycleStateV1> byInstrument() {
      return byInstrument;
    }

    Optional<CompanyNewsArchiveSnapshotV1> newsArchive() {
      return newsArchive;
    }

    Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger() {
      return industryLedger;
    }
  }

  static final class ParsedCompanyState {
    final String instrumentId;
    final CompanyLifecycleStateV1 state;

    ParsedCompanyState(String instrumentId, CompanyLifecycleStateV1 state) {
      this.instrumentId = instrumentId;
      this.state = state;
    }

    String instrumentId() {
      return instrumentId;
    }

    CompanyLifecycleStateV1 state() {
      return state;
    }
  }

  /** 公司生命周期命令结果；快照字段由生成 typed 表直接映射，不保留动态 JSON。 */
  public static final class CompanyLifecycleCommandResultV1 {
    final ObservationV1 observation;
    final String status;
    final String reasonCode;
    final List<String> eventKeys;
    final CompanyLifecycleSnapshotV1 snapshot;
    final String snapshotStateHash;
    final Long candidateId;

    CompanyLifecycleCommandResultV1(
        ObservationV1 observation,
        String status,
        String reasonCode,
        List<String> eventKeys,
        CompanyLifecycleSnapshotV1 snapshot,
        String snapshotStateHash,
        Long candidateId) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.status = requireText(status, "status");
      this.reasonCode = reasonCode;
      this.eventKeys = Collections.unmodifiableList(new ArrayList<String>(eventKeys));
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.snapshotStateHash = requireText(snapshotStateHash, "snapshotStateHash");
      this.candidateId = candidateId;
    }

    public ObservationV1 observation() {
      return observation;
    }

    public String status() {
      return status;
    }

    public String reasonCode() {
      return reasonCode;
    }

    public List<String> eventKeys() {
      return Collections.unmodifiableList(new ArrayList<String>(eventKeys));
    }

    /** 返回 Rust 已校验并已核对顶层 stateHash 的不可变快照。 */
    public CompanyLifecycleSnapshotV1 snapshot() {
      return snapshot;
    }

    public String snapshotStateHash() {
      return snapshotStateHash;
    }

    public Long candidateId() {
      return candidateId;
    }
  }

  /** 公司生命周期 typed 快照读取结果；snapshot 与 stateHash 来自同一 Rust 响应。 */
  public static final class CompanyLifecycleSnapshotResultV1 {
    final ObservationV1 observation;
    final CompanyLifecycleSnapshotV1 snapshot;
    final String stateHash;

    CompanyLifecycleSnapshotResultV1(
        ObservationV1 observation, CompanyLifecycleSnapshotV1 snapshot, String stateHash) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.stateHash = requireText(stateHash, "stateHash");
    }

    public ObservationV1 observation() {
      return observation;
    }

    /** 返回保留 Rust 内部哈希与顺序的不可变快照。 */
    public CompanyLifecycleSnapshotV1 snapshot() {
      return snapshot;
    }

    public String stateHash() {
      return stateHash;
    }
  }

  /** ABI120 单 key committed snapshot 导出结果。 */
  public static final class CommittedSnapshotExportResultV1 {
    final ObservationV1 observation;
    final byte[] snapshotEnvelope;
    final CommittedSnapshotMetadataV1 metadata;

    CommittedSnapshotExportResultV1(
        ObservationV1 observation, byte[] snapshotEnvelope, CommittedSnapshotMetadataV1 metadata) {
      this.observation = Objects.requireNonNull(observation, "observation");
      Objects.requireNonNull(snapshotEnvelope, "snapshotEnvelope");
      if (snapshotEnvelope.length == 0) {
        throw new IllegalArgumentException("snapshotEnvelope must not be empty");
      }
      this.snapshotEnvelope = snapshotEnvelope.clone();
      this.metadata = Objects.requireNonNull(metadata, "metadata");
    }

    public ObservationV1 observation() {
      return observation;
    }

    public byte[] snapshotEnvelope() {
      return snapshotEnvelope.clone();
    }

    public String snapshotKey() {
      return metadata.snapshotKey;
    }

    public String buildId() {
      return metadata.buildId;
    }

    public int stateSchemaVersion() {
      return metadata.stateSchemaVersion;
    }

    public int envelopeSchemaVersion() {
      return metadata.envelopeSchemaVersion;
    }

    public String committedStateHash() {
      return metadata.committedStateHash;
    }

    public long sequence() {
      return metadata.sequence;
    }

    public long stateLen() {
      return metadata.stateLen;
    }

    public long compressedLen() {
      return metadata.compressedLen;
    }

    public long envelopeLen() {
      return metadata.envelopeLen;
    }

    public String stateSha256() {
      return metadata.stateSha256;
    }

    public String compressedSha256() {
      return metadata.compressedSha256;
    }
  }

  static final class CommittedSnapshotMetadataV1 {
    final String snapshotKey;
    final String buildId;
    final int stateSchemaVersion;
    final int envelopeSchemaVersion;
    final String committedStateHash;
    final long sequence;
    final long stateLen;
    final long compressedLen;
    final long envelopeLen;
    final String stateSha256;
    final String compressedSha256;

    CommittedSnapshotMetadataV1(
        String snapshotKey,
        String buildId,
        int stateSchemaVersion,
        int envelopeSchemaVersion,
        String committedStateHash,
        long sequence,
        long stateLen,
        long compressedLen,
        long envelopeLen,
        String stateSha256,
        String compressedSha256) {
      this.snapshotKey = snapshotKey;
      this.buildId = buildId;
      this.stateSchemaVersion = stateSchemaVersion;
      this.envelopeSchemaVersion = envelopeSchemaVersion;
      this.committedStateHash = committedStateHash;
      this.sequence = sequence;
      this.stateLen = stateLen;
      this.compressedLen = compressedLen;
      this.envelopeLen = envelopeLen;
      this.stateSha256 = stateSha256;
      this.compressedSha256 = compressedSha256;
    }
  }

  /** 单个账户的不可变现金投影。 */
  public static final class CashViewV1 {
    final long freeMinorUnits;
    final long reservedMinorUnits;
    final long totalMinorUnits;
    final long ledgerVersion;
    final String ledgerHash;

    CashViewV1(
        long freeMinorUnits,
        long reservedMinorUnits,
        long totalMinorUnits,
        long ledgerVersion,
        String ledgerHash) {
      this.freeMinorUnits = freeMinorUnits;
      this.reservedMinorUnits = reservedMinorUnits;
      this.totalMinorUnits = totalMinorUnits;
      this.ledgerVersion = ledgerVersion;
      this.ledgerHash = requireText(ledgerHash, "ledgerHash");
    }

    /** 返回账户可用现金。 单位：ledger minor units。 只读 projection 不得据此修改账户状态。 */
    public long freeMinorUnits() {
      return freeMinorUnits;
    }

    /** 返回订单预占现金。 单位：ledger minor units。 不变量：与账户已提交 reservation 汇总一致。 */
    public long reservedMinorUnits() {
      return reservedMinorUnits;
    }

    /** 返回含预占的账户现金总额。 单位：ledger minor units。 供只读展示，不替代 ledger 余额哈希。 */
    public long totalMinorUnits() {
      return totalMinorUnits;
    }

    /** 返回已提交账本分区版本。 */
    public long ledgerVersion() {
      return ledgerVersion;
    }

    /** 返回已提交账本分区 SHA-256。 */
    public String ledgerHash() {
      return ledgerHash;
    }
  }

  /** 不可变聚合持仓视图。 */
  public static final class PositionViewV1 {
    final String instrumentId;
    final Quantity quantity;
    final long costMinorUnits;
    final long lotCount;

    PositionViewV1(String instrumentId, Quantity quantity, long costMinorUnits, long lotCount) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.costMinorUnits = costMinorUnits;
      this.lotCount = lotCount;
    }

    /** 返回聚合持仓工具。 不变量：必须与账户和 market filter 一致。 不得把其他工具 lot 聚合进来。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回已聚合持仓数量。 单位：Quantity units。 不变量：由同账户全部已提交 lot 汇总。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回持仓 carrying cost。 单位：ledger minor units。 只读摘要不得替代逐 lot 成本证据。 */
    public long costMinorUnits() {
      return costMinorUnits;
    }

    /** 返回参与聚合的 lot 数。 范围：严格为正。 不变量：不能为零，也不能在无 lot 时伪造聚合持仓。 */
    public long lotCount() {
      return lotCount;
    }
  }

  /** 不可变窄订单摘要。 */
  public static final class OrderSummaryV1 {
    final String orderId;
    final String instrumentId;
    final OrderSide side;
    final OrderType orderType;
    final OrderStatus status;
    final Quantity requestedQuantity;
    final Quantity remainingQuantity;
    final Price limitPrice;
    final org.sectorbourse.contracts.order.TimeInForce timeInForce;
    final long version;
    final long globalSequenceNo;
    final OrderReasonCode reasonCode;

    OrderSummaryV1(
        String orderId,
        String instrumentId,
        OrderSide side,
        OrderType orderType,
        OrderStatus status,
        Quantity requestedQuantity,
        Quantity remainingQuantity,
        Price limitPrice,
        org.sectorbourse.contracts.order.TimeInForce timeInForce,
        long version,
        long globalSequenceNo,
        OrderReasonCode reasonCode) {
      this.orderId = requireText(orderId, "orderId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.orderType = Objects.requireNonNull(orderType, "orderType");
      this.status = Objects.requireNonNull(status, "status");
      this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
      this.remainingQuantity = Objects.requireNonNull(remainingQuantity, "remainingQuantity");
      this.limitPrice = limitPrice;
      this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");
      this.version = version;
      this.globalSequenceNo = globalSequenceNo;
      this.reasonCode = reasonCode;
    }

    /** 返回订单标识。 不变量：在账户范围内稳定且与 read view 一致。 不得以 reservation id 代替。 */
    public String orderId() {
      return orderId;
    }

    /** 返回订单工具。 不变量：与订单所属市场和 read filter 一致。 跨工具引用必须视为 envelope 失败。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回订单方向。 映射来源只允许权威 enum。 不得由正负数量反推。 */
    public OrderSide side() {
      return side;
    }

    /** 返回订单类型。 不变量：limitPrice 存在性与类型闭合。 未知枚举必须 fail closed。 */
    public OrderType orderType() {
      return orderType;
    }

    /** 返回订单生命周期状态。 不变量：active/terminal 分类与 OrdersView 集合一致。 未知状态不得降级为 active。 */
    public OrderStatus status() {
      return status;
    }

    /** 返回原始请求数量。 单位：Quantity units，范围严格为正。 不变量：不得改变为剩余数量。 */
    public Quantity requestedQuantity() {
      return requestedQuantity;
    }

    /** 返回订单剩余数量。 单位：Quantity units，范围大于等于 0。 不变量：不得大于 requestedQuantity。 */
    public Quantity remainingQuantity() {
      return remainingQuantity;
    }

    /** 返回可选限价。 单位：Price raw。 非 limit 订单必须为 null；不得用 0 表示缺失。 */
    public Price limitPrice() {
      return limitPrice;
    }

    /** 返回订单有效期。 映射：DAY、GTC 等权威枚举。 未知 TIF 必须拒绝，不得默认为 GTC。 */
    public org.sectorbourse.contracts.order.TimeInForce timeInForce() {
      return timeInForce;
    }

    /** 返回订单乐观并发版本。 范围：严格为正。 不变量：更新/撤销必须匹配对应版本 fence。 */
    public long version() {
      return version;
    }

    /** 返回订单全局命令 sequence。 范围：大于等于 0。 用途：稳定排序与诊断，不等同于 handle sequence。 */
    public long globalSequenceNo() {
      return globalSequenceNo;
    }

    /** 返回可选终止原因。 活动订单通常为 null；终止订单必须携带一致原因。 不得把自由文本 diagnostic 映射为 reason enum。 */
    public OrderReasonCode reasonCode() {
      return reasonCode;
    }
  }

  /** 不可变活动订单与终止订单摘要。 */
  public static final class OrdersViewV1 {
    final List<OrderSummaryV1> active;
    final List<OrderSummaryV1> terminal;

    OrdersViewV1(List<OrderSummaryV1> active, List<OrderSummaryV1> terminal) {
      this.active =
          Collections.unmodifiableList(
              new ArrayList<OrderSummaryV1>(Objects.requireNonNull(active, "active")));
      this.terminal =
          Collections.unmodifiableList(
              new ArrayList<OrderSummaryV1>(Objects.requireNonNull(terminal, "terminal")));
    }

    /** 返回活动订单列表。 不变量：列表不可变且每项状态非 terminal。 不得包含其他账户或市场过滤外订单。 */
    public List<OrderSummaryV1> active() {
      return active;
    }

    /** 返回终止订单列表。 不变量：列表不可变且每项状态为 terminal。 同一身份不得同时出现在 active 与 terminal。 */
    public List<OrderSummaryV1> terminal() {
      return terminal;
    }
  }

  /** 不可变近期成交摘要。 */
  public static final class FillSummaryV1 {
    final String fillId;
    final String orderId;
    final String instrumentId;
    final OrderSide side;
    final long gameDay;
    final long transactionTick;
    final Quantity quantity;
    final Price fillPrice;
    final Long feeMinorUnits;
    final Long realizedPnlMinorUnits;
    final FillPositionEffectV1 positionEffect;

    FillSummaryV1(
        String fillId,
        String orderId,
        String instrumentId,
        OrderSide side,
        long gameDay,
        long transactionTick,
        Quantity quantity,
        Price fillPrice,
        Long feeMinorUnits,
        Long realizedPnlMinorUnits,
        FillPositionEffectV1 positionEffect) {
      this.fillId = requireText(fillId, "fillId");
      this.orderId = requireText(orderId, "orderId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.gameDay = gameDay;
      this.transactionTick = transactionTick;
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
      this.feeMinorUnits = feeMinorUnits;
      this.realizedPnlMinorUnits = realizedPnlMinorUnits;
      this.positionEffect = Objects.requireNonNull(positionEffect, "positionEffect");
    }

    /** 返回成交标识。 不变量：在账户和 generation 内唯一。 不得使用 journal key 冒充 fill id。 */
    public String fillId() {
      return fillId;
    }

    /** 返回成交对应订单。 不变量：订单必须属于同一账户和市场。 不得引用已不可见的其他工具订单。 */
    public String orderId() {
      return orderId;
    }

    /** 返回成交工具。 不变量：与订单和账户持仓工具一致。 只读摘要不得改变持仓归属。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回成交方向。 映射：BUY 或 SELL。 不变量：必须与来源订单方向语义一致。 */
    public OrderSide side() {
      return side;
    }

    /** 返回成交发生的游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /** 返回成交发生的市场 tick。 范围：大于等于 0。 用途：成交时间排序，不得推进当前 tick。 */
    public long transactionTick() {
      return transactionTick;
    }

    /** 返回成交数量。 单位：Quantity units，范围严格为正。 不变量：不得超过来源订单的剩余数量。 */
    public Quantity quantity() {
      return quantity;
    }

    /** 返回成交价格。 单位：Price raw，范围严格为正。 不变量：必须来自已提交成交证据，不是 UI 报价。 */
    public Price fillPrice() {
      return fillPrice;
    }

    /** 返回可选费用。 */
    public OptionalLong feeMinorUnits() {
      return feeMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(feeMinorUnits.longValue());
    }

    /** 返回可选已实现盈亏。 */
    public OptionalLong realizedPnlMinorUnits() {
      return realizedPnlMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(realizedPnlMinorUnits.longValue());
    }

    /** 返回显式开平仓效果。 */
    public FillPositionEffectV1 positionEffect() {
      return positionEffect;
    }
  }

  /** 不可变已实现 PnL 投影。 */
  public static final class RealizedPnlViewV1 {
    final boolean available;
    final Long valueMinorUnits;
    final String source;
    final String unavailableReason;

    RealizedPnlViewV1(
        boolean available, Long valueMinorUnits, String source, String unavailableReason) {
      this.available = available;
      this.valueMinorUnits = valueMinorUnits;
      this.source = requireText(source, "source");
      this.unavailableReason = unavailableReason;
    }

    /** 返回已实现 PnL 是否可用。 false 时 value 必须为 null 并提供 unavailable reason。 不得把缺失账本数据当作零 PnL。 */
    public boolean available() {
      return available;
    }

    /** 返回可选已实现 PnL。 单位：ledger minor units，允许正负。 不变量：available=false 时必须为 null。 */
    public Long valueMinorUnits() {
      return valueMinorUnits;
    }

    /** 返回 PnL 来源身份。 不变量：非空并指向产生该值的已提交账本/结算证据。 不得用调用方标签替代来源。 */
    public String source() {
      return source;
    }

    /** 返回可选不可用原因。 available=false 时必须非空；可用时为 null。 不得把部分聚合结果伪装为零 PnL。 */
    public String unavailableReason() {
      return unavailableReason;
    }
  }

  /** 完整且不可变的只读账户视图。 */
  public static final class ReadViewResultV1 {
    final ObservationV1 observation;
    final String accountId;
    final String instrumentId;
    final String orderId;
    final CashViewV1 cash;
    final List<PositionViewV1> positions;
    final OrdersViewV1 orders;
    final List<FillSummaryV1> recentFills;
    final RealizedPnlViewV1 realizedPnl;

    ReadViewResultV1(
        ObservationV1 observation,
        String accountId,
        String instrumentId,
        String orderId,
        CashViewV1 cash,
        List<PositionViewV1> positions,
        OrdersViewV1 orders,
        List<FillSummaryV1> recentFills,
        RealizedPnlViewV1 realizedPnl) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.accountId = requireText(accountId, "accountId");
      this.instrumentId = instrumentId;
      this.orderId = orderId;
      this.cash = Objects.requireNonNull(cash, "cash");
      this.positions =
          Collections.unmodifiableList(
              new ArrayList<PositionViewV1>(Objects.requireNonNull(positions, "positions")));
      this.orders = Objects.requireNonNull(orders, "orders");
      this.recentFills =
          Collections.unmodifiableList(
              new ArrayList<FillSummaryV1>(Objects.requireNonNull(recentFills, "recentFills")));
      this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
    }

    /** 返回只读账户视图绑定的 observation。 不变量：与 handle 缓存 observation 完全相同。 读取不得推进 sequence 或 state hash。 */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回账户标识。 不变量：与 readView 请求完全一致。 空响应或跨账户数据必须拒绝。 */
    public String accountId() {
      return accountId;
    }

    /** 返回可选工具过滤条件。 null 表示查询跨工具视图。 非空时必须与返回 positions/orders/fills 的工具一致。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回可选订单过滤条件。 null 表示未按订单过滤。 非空时不得返回其他订单数据。 */
    public String orderId() {
      return orderId;
    }

    /** 返回账户现金只读投影。 不变量：free、reserved、total 关系由解析器校验。 不得据此直接修改 ledger。 */
    public CashViewV1 cash() {
      return cash;
    }

    /** 返回不可变聚合持仓列表。 不变量：工具唯一且与 filter 一致。 空列表表示无持仓，不得伪造零数量 position。 */
    public List<PositionViewV1> positions() {
      return positions;
    }

    /** 返回活动与终止订单摘要。 不变量：active/terminal 互斥且身份不重复。 视图仅供只读展示。 */
    public OrdersViewV1 orders() {
      return orders;
    }

    /** 返回不可变近期成交列表。 不变量：账户和 generation 与 read view 一致。 不得缓存为新的 mutating observation。 */
    public List<FillSummaryV1> recentFills() {
      return recentFills;
    }

    /** 返回已实现 PnL 只读投影。 不变量：可用性和缺失原因必须闭合。 无账本证据时不得生成第二计算路径。 */
    public RealizedPnlViewV1 realizedPnl() {
      return realizedPnl;
    }
  }

  /** 股票风险评估是否可用。 */
  public enum RiskEvaluationStatusV1 {
    AVAILABLE,
    UNAVAILABLE
  }

  /** 稳定的股票风险状态。 */
  public enum RiskStatusV1 {
    NO_EXPOSURE,
    HEALTHY,
    WARNING,
    MARGIN_CALL,
    LIQUIDATION_REQUIRED
  }

  /** 股票风险评估不可用的稳定原因。 */
  public enum RiskReasonCodeV1 {
    MISSING_MARK,
    STALE_MARK,
    INCONSISTENT_MARK,
    OVERFLOW
  }

  /** 单个工具的不可变风险估值。 */
  public static final class RiskPositionViewV1 {
    final String instrumentId;
    final long signedUnits;
    final boolean isLong;
    final long riskNotionalMinorUnits;
    final long initialMarginMinorUnits;
    final long maintenanceMarginMinorUnits;
    final long warningMarginMinorUnits;
    final long liquidationMarginMinorUnits;
    final Price markPrice;
    final Long markTick;
    final String markEvidenceHash;

    RiskPositionViewV1(
        String instrumentId,
        long signedUnits,
        boolean isLong,
        long riskNotionalMinorUnits,
        long initialMarginMinorUnits,
        long maintenanceMarginMinorUnits,
        long warningMarginMinorUnits,
        long liquidationMarginMinorUnits,
        Price markPrice,
        Long markTick,
        String markEvidenceHash) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.signedUnits = signedUnits;
      this.isLong = isLong;
      this.riskNotionalMinorUnits = riskNotionalMinorUnits;
      this.initialMarginMinorUnits = initialMarginMinorUnits;
      this.maintenanceMarginMinorUnits = maintenanceMarginMinorUnits;
      this.warningMarginMinorUnits = warningMarginMinorUnits;
      this.liquidationMarginMinorUnits = liquidationMarginMinorUnits;
      this.markPrice = markPrice;
      this.markTick = markTick;
      this.markEvidenceHash = markEvidenceHash;
    }

    public String instrumentId() {
      return instrumentId;
    }

    /** 返回带符号持仓单位数。 单位：Quantity units，范围非零。 正数表示多头，负数表示空头。 */
    public long signedUnits() {
      return signedUnits;
    }

    /** 返回持仓是否按多头处理。 不变量：必须与 signedUnits 符号一致。 零数量无效，不得同时视为 long 和 short。 */
    public boolean isLong() {
      return isLong;
    }

    /** 返回风险名义金额。单位：账本最小单位（ledger minor units）。范围与计算策略由 Rust 风险 owner 决定并校验。 */
    public long riskNotionalMinorUnits() {
      return riskNotionalMinorUnits;
    }

    /** 返回初始保证金。单位：账本最小单位（ledger minor units）。不变量：与同一风险策略和标记证据闭合。 */
    public long initialMarginMinorUnits() {
      return initialMarginMinorUnits;
    }

    /** 返回维持保证金。 单位：ledger minor units。 不变量：不得高于对应初始保证金，除非策略明确允许。 */
    public long maintenanceMarginMinorUnits() {
      return maintenanceMarginMinorUnits;
    }

    /** 返回持仓预警保证金。单位：ledger minor units。 */
    public long warningMarginMinorUnits() {
      return warningMarginMinorUnits;
    }

    /** 返回持仓强平保证金。单位：ledger minor units。 */
    public long liquidationMarginMinorUnits() {
      return liquidationMarginMinorUnits;
    }

    /** 返回可选 mark price。 单位：Price raw。 缺失表示没有可认证 mark，不得用 0 或 UI 报价替代。 */
    public Price markPrice() {
      return markPrice;
    }

    /** 返回可选 mark tick。 范围：大于等于 0。 不变量：与 mark price 和 evidence hash 同时存在或同时缺失。 */
    public Long markTick() {
      return markTick;
    }

    /** 返回可选 mark evidence hash。 格式：64 位小写 SHA-256。 缺失时风险结果必须显式 unavailable，不得伪造证据。 */
    public String markEvidenceHash() {
      return markEvidenceHash;
    }
  }

  /** 不可变股票风险快照。 */
  public static final class RiskSnapshotV1 {
    final long cashMinorUnits;
    final long cashFreeMinorUnits;
    final long cashReservedOrderMinorUnits;
    final long cashRestrictedShortMinorUnits;
    final long cashSettlementHoldbackMinorUnits;
    final long cashPayableReserveMinorUnits;
    final long loanMinorUnits;
    final long debtMinorUnits;
    final long payableMinorUnits;
    final long longRiskValueMinorUnits;
    final long shortRiskValueMinorUnits;
    final long grossExposureMinorUnits;
    final long netExposureMinorUnits;
    final long marginEquityMinorUnits;
    final long initialMarginMinorUnits;
    final long maintenanceMarginMinorUnits;
    final long warningMarginMinorUnits;
    final long liquidationMarginMinorUnits;
    final boolean explicitMarginAmounts;
    final long reservedMarginCapacityMinorUnits;
    final long availableMarginMinorUnits;
    final long riskBufferMinorUnits;
    final Long marginRatioPpm;
    final boolean canOpenRisk;
    final boolean requiresLiquidation;
    final List<RiskPositionViewV1> positions;

    RiskSnapshotV1(
        long cashMinorUnits,
        long cashFreeMinorUnits,
        long cashReservedOrderMinorUnits,
        long cashRestrictedShortMinorUnits,
        long cashSettlementHoldbackMinorUnits,
        long cashPayableReserveMinorUnits,
        long loanMinorUnits,
        long debtMinorUnits,
        long payableMinorUnits,
        long longRiskValueMinorUnits,
        long shortRiskValueMinorUnits,
        long grossExposureMinorUnits,
        long netExposureMinorUnits,
        long marginEquityMinorUnits,
        long initialMarginMinorUnits,
        long maintenanceMarginMinorUnits,
        long warningMarginMinorUnits,
        long liquidationMarginMinorUnits,
        boolean explicitMarginAmounts,
        long reservedMarginCapacityMinorUnits,
        long availableMarginMinorUnits,
        long riskBufferMinorUnits,
        Long marginRatioPpm,
        boolean canOpenRisk,
        boolean requiresLiquidation,
        List<RiskPositionViewV1> positions) {
      this.cashMinorUnits = cashMinorUnits;
      this.cashFreeMinorUnits = cashFreeMinorUnits;
      this.cashReservedOrderMinorUnits = cashReservedOrderMinorUnits;
      this.cashRestrictedShortMinorUnits = cashRestrictedShortMinorUnits;
      this.cashSettlementHoldbackMinorUnits = cashSettlementHoldbackMinorUnits;
      this.cashPayableReserveMinorUnits = cashPayableReserveMinorUnits;
      this.loanMinorUnits = loanMinorUnits;
      this.debtMinorUnits = debtMinorUnits;
      this.payableMinorUnits = payableMinorUnits;
      this.longRiskValueMinorUnits = longRiskValueMinorUnits;
      this.shortRiskValueMinorUnits = shortRiskValueMinorUnits;
      this.grossExposureMinorUnits = grossExposureMinorUnits;
      this.netExposureMinorUnits = netExposureMinorUnits;
      this.marginEquityMinorUnits = marginEquityMinorUnits;
      this.initialMarginMinorUnits = initialMarginMinorUnits;
      this.maintenanceMarginMinorUnits = maintenanceMarginMinorUnits;
      this.warningMarginMinorUnits = warningMarginMinorUnits;
      this.liquidationMarginMinorUnits = liquidationMarginMinorUnits;
      this.explicitMarginAmounts = explicitMarginAmounts;
      this.reservedMarginCapacityMinorUnits = reservedMarginCapacityMinorUnits;
      this.availableMarginMinorUnits = availableMarginMinorUnits;
      this.riskBufferMinorUnits = riskBufferMinorUnits;
      this.marginRatioPpm = marginRatioPpm;
      this.canOpenRisk = canOpenRisk;
      this.requiresLiquidation = requiresLiquidation;
      this.positions =
          Collections.unmodifiableList(
              new ArrayList<RiskPositionViewV1>(Objects.requireNonNull(positions, "positions")));
    }

    /** 返回账户现金总额。 单位：ledger minor units。 不变量：与风险快照其他 cash bucket 使用同一提交点。 */
    public long cashMinorUnits() {
      return cashMinorUnits;
    }

    /** 返回账户可用现金。 单位：ledger minor units。 不得把预占、冻结或 holdback 计为 free。 */
    public long cashFreeMinorUnits() {
      return cashFreeMinorUnits;
    }

    /** 返回订单预占现金。 单位：ledger minor units。 不变量：与活动 reservation 汇总闭合。 */
    public long cashReservedOrderMinorUnits() {
      return cashReservedOrderMinorUnits;
    }

    /** 返回空头限制现金。 单位：ledger minor units。 该 bucket 不得回算为 available margin。 */
    public long cashRestrictedShortMinorUnits() {
      return cashRestrictedShortMinorUnits;
    }

    /** 返回结算 holdback。 单位：ledger minor units。 不变量：与待结算交易证据一致。 */
    public long cashSettlementHoldbackMinorUnits() {
      return cashSettlementHoldbackMinorUnits;
    }

    /** 返回应付预留。 单位：ledger minor units。 不得与 payable 总量或 debt 重复计数。 */
    public long cashPayableReserveMinorUnits() {
      return cashPayableReserveMinorUnits;
    }

    /** 返回贷款金额。 单位：ledger minor units。 不变量：与账户账本负债证据闭合并保持符号语义。 */
    public long loanMinorUnits() {
      return loanMinorUnits;
    }

    /** 返回债务金额。 单位：ledger minor units。 不得把 loan 与 debt 混为同一字段。 */
    public long debtMinorUnits() {
      return debtMinorUnits;
    }

    /** 返回应付金额。 单位：ledger minor units。 不变量：与 payable reserve 的来源和结算状态一致。 */
    public long payableMinorUnits() {
      return payableMinorUnits;
    }

    /** 返回多头风险价值。 单位：ledger minor units。 不变量：由全部 long position mark 汇总。 */
    public long longRiskValueMinorUnits() {
      return longRiskValueMinorUnits;
    }

    /** 返回空头风险价值。 单位：ledger minor units。 不变量：由全部 short position mark 汇总。 */
    public long shortRiskValueMinorUnits() {
      return shortRiskValueMinorUnits;
    }

    /** 返回总敞口。单位：账本最小单位（ledger minor units）。不变量：与多头和空头风险价值的绝对口径一致。 */
    public long grossExposureMinorUnits() {
      return grossExposureMinorUnits;
    }

    /** 返回净 exposure。 单位：ledger minor units，允许正负。 不变量：等于多空风险价值按符号合并。 */
    public long netExposureMinorUnits() {
      return netExposureMinorUnits;
    }

    /** 返回 margin equity。 单位：ledger minor units。 不变量：与 cash、PnL 和负债风险口径闭合。 */
    public long marginEquityMinorUnits() {
      return marginEquityMinorUnits;
    }

    /** 返回账户初始保证金总额。 单位：ledger minor units。 必须与 risk positions 明细一致。 */
    public long initialMarginMinorUnits() {
      return initialMarginMinorUnits;
    }

    /** 返回账户维持保证金总额。 单位：ledger minor units。 必须与 risk positions 明细一致。 */
    public long maintenanceMarginMinorUnits() {
      return maintenanceMarginMinorUnits;
    }

    /** 返回预警保证金合计。 */
    public long warningMarginMinorUnits() {
      return warningMarginMinorUnits;
    }

    /** 返回强平保证金合计。 */
    public long liquidationMarginMinorUnits() {
      return liquidationMarginMinorUnits;
    }

    /** 返回是否按显式保证金金额判定风险状态。 */
    public boolean explicitMarginAmounts() {
      return explicitMarginAmounts;
    }

    /** 返回预留保证金容量。 单位：ledger minor units。 不得重复计入 available margin。 */
    public long reservedMarginCapacityMinorUnits() {
      return reservedMarginCapacityMinorUnits;
    }

    /** 返回可用保证金。 单位：ledger minor units。 不变量：不得低于策略定义的下限，否则触发风险状态。 */
    public long availableMarginMinorUnits() {
      return availableMarginMinorUnits;
    }

    /** 返回风险缓冲。 单位：ledger minor units。 用途：判断 warning/margin-call/liquidation 分级。 */
    public long riskBufferMinorUnits() {
      return riskBufferMinorUnits;
    }

    /** 返回可选保证金率。 单位：ppm。 null 表示不可计算，不得用 0 表示缺失。 */
    public Long marginRatioPpm() {
      return marginRatioPpm;
    }

    /** 返回策略是否允许新开风险。 不变量：为 false 时不得接受新订单风险。 用途：终端只读风险门禁。 */
    public boolean canOpenRisk() {
      return canOpenRisk;
    }

    /** 返回是否要求强制清算。 不变量：为 true 时订单命令和 UI 都不得把风险视为可用。 不表示清算已执行。 */
    public boolean requiresLiquidation() {
      return requiresLiquidation;
    }

    /** 返回不可变风险持仓明细。 不变量：工具唯一且与账户持仓和风险聚合一致。 列表不得在解析后继续变化。 */
    public List<RiskPositionViewV1> positions() {
      return positions;
    }
  }

  /** 由 Rust READ_RISK 返回的账户风险投影原始字段。 */
  public static final class RiskAccountProjectionRawV1 {
    final List<String> riskPositionOrder;
    final List<StockBorrowPoolViewV1> borrowPools;
    final List<StockBorrowContractViewV1> borrowContracts;
    final boolean borrowDataUnavailable;
    final long activeRiskOrderCount;
    final long recalledContractCount;
    final long buyInRequiredContractCount;

    RiskAccountProjectionRawV1(
        List<String> riskPositionOrder,
        List<StockBorrowPoolViewV1> borrowPools,
        List<StockBorrowContractViewV1> borrowContracts,
        boolean borrowDataUnavailable,
        long activeRiskOrderCount,
        long recalledContractCount,
        long buyInRequiredContractCount) {
      this.riskPositionOrder =
          Collections.unmodifiableList(new ArrayList<String>(riskPositionOrder));
      this.borrowPools =
          Collections.unmodifiableList(new ArrayList<StockBorrowPoolViewV1>(borrowPools));
      this.borrowContracts =
          Collections.unmodifiableList(new ArrayList<StockBorrowContractViewV1>(borrowContracts));
      this.borrowDataUnavailable = borrowDataUnavailable;
      this.activeRiskOrderCount = activeRiskOrderCount;
      this.recalledContractCount = recalledContractCount;
      this.buyInRequiredContractCount = buyInRequiredContractCount;
    }

    public List<String> riskPositionOrder() {
      return riskPositionOrder;
    }

    public List<StockBorrowPoolViewV1> borrowPools() {
      return borrowPools;
    }

    public List<StockBorrowContractViewV1> borrowContracts() {
      return borrowContracts;
    }

    public boolean borrowDataUnavailable() {
      return borrowDataUnavailable;
    }

    public long activeRiskOrderCount() {
      return activeRiskOrderCount;
    }

    public long recalledContractCount() {
      return recalledContractCount;
    }

    public long buyInRequiredContractCount() {
      return buyInRequiredContractCount;
    }
  }

  /** 完整且不可变的风险读取结果。 */
  public static final class RiskReadResultV1 {
    final ObservationV1 observation;
    final RiskEvaluationStatusV1 evaluationStatus;
    final RiskStatusV1 riskStatus;
    final RiskReasonCodeV1 reasonCode;
    final String riskPolicyId;
    final String riskPolicyHash;
    final RiskSnapshotV1 snapshot;
    final RiskAccountProjectionRawV1 riskAccountProjection;
    final List<CircuitBreakerEvidenceV1> circuitBreakers;

    RiskReadResultV1(
        ObservationV1 observation,
        RiskEvaluationStatusV1 evaluationStatus,
        RiskStatusV1 riskStatus,
        RiskReasonCodeV1 reasonCode,
        String riskPolicyId,
        String riskPolicyHash,
        RiskSnapshotV1 snapshot,
        RiskAccountProjectionRawV1 riskAccountProjection,
        List<CircuitBreakerEvidenceV1> circuitBreakers) {
      this.observation = Objects.requireNonNull(observation, "observation");
      this.evaluationStatus = Objects.requireNonNull(evaluationStatus, "evaluationStatus");
      this.riskStatus = riskStatus;
      this.reasonCode = reasonCode;
      this.riskPolicyId = requireText(riskPolicyId, "riskPolicyId");
      requireLowerHex64(riskPolicyHash, "riskPolicyHash");
      this.riskPolicyHash = riskPolicyHash;
      this.snapshot = snapshot;
      this.riskAccountProjection = riskAccountProjection;
      Objects.requireNonNull(circuitBreakers, "circuitBreakers");
      this.circuitBreakers =
          Collections.unmodifiableList(new ArrayList<CircuitBreakerEvidenceV1>(circuitBreakers));
    }

    /**
     * 返回只读风险结果绑定的 observation。 不变量：与 handle 缓存完全一致，读取不得推进状态。 错误 generation/sequence 必须 fail closed。
     */
    public ObservationV1 observation() {
      return observation;
    }

    /** 返回风险评估可用性。 AVAILABLE 必须携带完整 snapshot；UNAVAILABLE 必须携带原因。 不得返回部分风险字段并宣称 available。 */
    public RiskEvaluationStatusV1 evaluationStatus() {
      return evaluationStatus;
    }

    /** 返回可选风险等级。 不变量：available 时非空，unavailable 时为空。 等级映射必须来自稳定 enum。 */
    public RiskStatusV1 riskStatus() {
      return riskStatus;
    }

    /** 返回可选风险不可用原因。 与 evaluationStatus 和 riskStatus 闭合。 未知原因码必须拒绝，不得归入默认状态。 */
    public RiskReasonCodeV1 reasonCode() {
      return reasonCode;
    }

    /** 返回风险策略标识。 不变量：必须与 readRisk 请求完全一致。 策略不一致时不得返回快照。 */
    public String riskPolicyId() {
      return riskPolicyId;
    }

    /**
     * 返回冻结风险策略全部阈值字段的规范哈希。
     *
     * @return 64 位小写 SHA-256
     */
    public String riskPolicyHash() {
      return riskPolicyHash;
    }

    /** 返回可选完整风险快照。 available 时非空；unavailable 时为空。 不变量：snapshot 与 observation、账户和策略同属一个 fence。 */
    public RiskSnapshotV1 snapshot() {
      return snapshot;
    }

    /** 返回请求显式要求时由 Rust 计算的账户风险投影。 */
    public RiskAccountProjectionRawV1 riskAccountProjection() {
      return riskAccountProjection;
    }

    /** 返回按交易标的排序且与 READ_RISK observation 同属一个 fence 的熔断证据。 */
    public List<CircuitBreakerEvidenceV1> circuitBreakers() {
      return circuitBreakers;
    }
  }

  static boolean isLowerHex64(String value) {
    if (value == null || value.length() != 64) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (!((current >= '0' && current <= '9') || (current >= 'a' && current <= 'f'))) {
        return false;
      }
    }
    return true;
  }

  static void requireLowerHex64(String value, String label) {
    if (!isLowerHex64(value)) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hexadecimal digits");
    }
  }
}
