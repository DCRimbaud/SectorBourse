/*
 * 职责：节流读取战役时钟，并用“主线程分帧采集 + 单 worker 租约提交 + 主线程后置发布”
 * 把 Rust committed 市场 owner 推进到目标位置；无法捕获感知时保留原同步有界追赶路径。
 * 线程：状态机与所有游戏对象访问只在战役主线程；worker 仅处理不可变值快照和受控 live 租约。
 * 失败语义：推进或公司观察失败时不发布半成品 observation；由 authority 失败锁与外层诊断关闭交易入口。
 * 生命周期：绑定创建时的战役会话；关闭时丢弃未启动采集、等待已启动 worker 闭合并关闭单线程 executor。
 * 已知坑：约 50–75ms 宿主扫描、ABI126/139/138 与 ABI117 提交若同帧串行会造成可见尖峰；
 * 只能拆分调度并保持同一事务边界，不能放宽 Rust owner 线程校验，否则会破坏失败关闭与并发不变量。
 * 已知坑：新档会在 GameState.TITLE 下先执行约 50 天的 isInNewGameAdvance 预演，之后才进入
 * onGameLoad(true)；若加载期跟着预演时钟启动单日 worker，预演速度远高于提交速度，会表现为生涯加载卡死。
 * 因此本脚本把宿主可玩门禁作为最高优先级前置条件，门禁关闭时不读取时钟、不启动新任务也不消耗 authority。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorCompanyLifecycleObserver;
import org.sectorbourse.contracts.company.CompanyDailyObservationContextV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;

/** Starsector 战役时钟到 Rust committed 市场 owner 的有界异步追赶桥。 */
public final class StarsectorMarketClockScript implements EveryFrameScript, AutoCloseable {
  /** 两次空闲时钟轮询之间的最小真实秒数。 */
  public static final float POLL_INTERVAL_SECONDS = 0.1f;

  static final long POLL_INTERVAL_NANOS = 100_000_000L;
  static final long CATCH_UP_RETRY_NANOS = 16_000_000L;

  /** 单个渲染帧最多用于主线程读取市场的预算；预算只在市场边界检查，单市场读取不可拆分。 */
  static final long CAPTURE_FRAME_BUDGET_NANOS = 5_000_000L;

  private static final Logger LOG = Global.getLogger(StarsectorMarketClockScript.class);

  private enum Phase {
    IDLE,
    CAPTURING,
    CAPTURE_FINALIZING,
    WORKING
  }

  private final Supplier<Optional<RustTradingAuthorityV1>> authorityProvider;
  private final int maximumCatchUpTicksPerFrame;
  private final BiFunction<
          Long,
          CompanyDailyObservationContextV1,
          sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
      companyDaySource;
  private final StarsectorCompanyLifecycleObserver capturedCompanyDaySource;
  private final Runnable afterAdvance;
  private final BooleanSupplier active;
  private final BooleanSupplier hostReady;

  private long lastPollNanos;
  private long lastObservedCampaignDay = Long.MIN_VALUE;
  private int lastObservedCampaignTick = Integer.MIN_VALUE;
  private boolean catchUpPending;
  private boolean failureLogged;
  private boolean hostGateLogged;

  private Phase phase = Phase.IDLE;
  private RustTradingAuthorityV1 activeAuthority;
  private RustTradingAuthorityV1.MarketAdvanceTaskV1 activeTask;
  private int activeTicksPerDay = 1;
  private long activeStartedNanos;
  private long activeBeforeDay;
  private long activeBeforeTick;
  private long captureCampaignDay;
  private int captureCampaignTick;
  private ExecutorService workerExecutor;

  /** 创建仅走同步路径的 Rust 市场时钟桥。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              Long,
              CompanyDailyObservationContextV1,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource) {
    this(
        authorityProvider,
        maximumCatchUpTicksPerFrame,
        companyDaySource,
        null,
        () -> {},
        () -> true);
  }

  /** 创建可同步推进并在实际推进后通知非市场服务的时钟桥。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              Long,
              CompanyDailyObservationContextV1,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource,
      Runnable afterAdvance) {
    this(
        authorityProvider,
        maximumCatchUpTicksPerFrame,
        companyDaySource,
        null,
        afterAdvance,
        () -> true);
  }

  /** 创建只属于一个战役会话的同步时钟桥；会话失效后迟到回调立即无操作。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              Long,
              CompanyDailyObservationContextV1,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource,
      Runnable afterAdvance,
      BooleanSupplier active) {
    this(
        authorityProvider,
        maximumCatchUpTicksPerFrame,
        companyDaySource,
        null,
        afterAdvance,
        active);
  }

  /**
   * 创建生产异步时钟桥。
   *
   * <p>{@code capturedCompanyDaySource} 为空时严格回退同步路径；生产组合根必须传入与日开来源 共享同一 frozen catalog
   * 语义的公司观察器，worker 才能在没有 game API 的情况下装配 ABI138。
   */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              Long,
              CompanyDailyObservationContextV1,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource,
      StarsectorCompanyLifecycleObserver capturedCompanyDaySource,
      Runnable afterAdvance,
      BooleanSupplier active) {
    this(
        authorityProvider,
        maximumCatchUpTicksPerFrame,
        companyDaySource,
        capturedCompanyDaySource,
        afterAdvance,
        active,
        () -> true);
  }

  /**
   * 创建带宿主可玩门禁的异步时钟桥。
   *
   * <p>{@code hostReady} 必须只在当前 sector 已离开新档预演并进入稳定 CAMPAIGN 状态时返回 true。 门禁关闭期间保留已启动 worker
   * 的结果，但主线程不读取 Campaign 时钟、不推进 authority，也不新建日切任务； 这样新档预演或读档过渡不会把加载期跳日误当成需要逐日提交的真实市场时间。
   */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              Long,
              CompanyDailyObservationContextV1,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource,
      StarsectorCompanyLifecycleObserver capturedCompanyDaySource,
      Runnable afterAdvance,
      BooleanSupplier active,
      BooleanSupplier hostReady) {
    this.authorityProvider = Objects.requireNonNull(authorityProvider, "authorityProvider");
    this.companyDaySource = Objects.requireNonNull(companyDaySource, "companyDaySource");
    this.capturedCompanyDaySource = capturedCompanyDaySource;
    this.afterAdvance = Objects.requireNonNull(afterAdvance, "afterAdvance");
    this.active = Objects.requireNonNull(active, "active");
    this.hostReady = Objects.requireNonNull(hostReady, "hostReady");
    if (maximumCatchUpTicksPerFrame < 1 || maximumCatchUpTicksPerFrame > 32) {
      throw new IllegalArgumentException("maximumCatchUpTicksPerFrame must be between 1 and 32");
    }
    this.maximumCatchUpTicksPerFrame = maximumCatchUpTicksPerFrame;
    this.lastPollNanos = System.nanoTime();
  }

  @Override
  public boolean isDone() {
    return false;
  }

  @Override
  public boolean runWhilePaused() {
    return false;
  }

  @Override
  public void advance(float amount) {
    if (!active.getAsBoolean()) {
      abandonPreparedCapture();
      return;
    }
    if (!hostReady.getAsBoolean()) {
      pauseForHostGate();
      return;
    }
    if (hostGateLogged) {
      hostGateLogged = false;
      SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-CLOCK-GATE", "ctx=open");
    }
    if (!(amount > 0f) || Float.isInfinite(amount)) {
      return;
    }
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
    if (phase == Phase.CAPTURING || phase == Phase.CAPTURE_FINALIZING || phase == Phase.WORKING) {
      long campaignDay =
          clock == null ? lastObservedCampaignDay : StarsectorCampaignTime.gameDay(clock);
      int campaignTick =
          clock == null
              ? lastObservedCampaignTick
              : StarsectorCampaignTime.tickForCalendar(clock, activeTicksPerDay);
      lastObservedCampaignDay = campaignDay;
      lastObservedCampaignTick = campaignTick;
      try {
        driveAsyncAttempt(clock, campaignDay, campaignTick);
        failureLogged = false;
      } catch (RuntimeException | LinkageError failure) {
        handleActiveFailure(failure);
      }
      return;
    }

    long observedCampaignDay =
        clock == null ? lastObservedCampaignDay : StarsectorCampaignTime.gameDay(clock);
    Optional<RustTradingAuthorityV1> optional = authorityProvider.get();
    int ticksPerDay;
    if (optional.isPresent()) {
      try {
        ticksPerDay = optional.get().ticksPerDay();
      } catch (RuntimeException | LinkageError failure) {
        logClockFailure(failure);
        return;
      }
    } else {
      ticksPerDay = 1;
    }
    int observedCampaignTick =
        clock == null
            ? lastObservedCampaignTick
            : StarsectorCampaignTime.tickForCalendar(clock, ticksPerDay);
    boolean changed =
        observedCampaignDay != lastObservedCampaignDay
            || observedCampaignTick != lastObservedCampaignTick;
    lastObservedCampaignDay = observedCampaignDay;
    lastObservedCampaignTick = observedCampaignTick;
    long now = System.nanoTime();
    if (!pollDue(changed || catchUpPending, catchUpPending, now, lastPollNanos)) {
      return;
    }
    lastPollNanos = now;
    try {
      if (capturedCompanyDaySource != null) {
        beginAsyncAttempt(
            optional, clock, observedCampaignDay, observedCampaignTick, ticksPerDay, now);
      } else {
        pollRustAuthoritySync(optional, clock, observedCampaignDay, observedCampaignTick);
      }
      failureLogged = false;
    } catch (RuntimeException | LinkageError failure) {
      if (phase != Phase.IDLE) {
        handleActiveFailure(failure);
      } else {
        logClockFailure(failure);
      }
    }
  }

  /**
   * 在标题/新档预演/加载过渡期间冻结市场时钟桥。
   *
   * <p>尚未交给 worker 的采集必须在 owner 线程取消，否则宿主进入 CAMPAIGN 后可能提交旧预演日； 已交给 worker
   * 的任务则保持租约并等待恢复轮询，不在这里强杀，避免破坏 worker 收尾和 handle 所有权。
   */
  private void pauseForHostGate() {
    abandonPreparedCapture();
    catchUpPending = false;
    lastObservedCampaignDay = Long.MIN_VALUE;
    lastObservedCampaignTick = Integer.MIN_VALUE;
    if (!hostGateLogged) {
      hostGateLogged = true;
      SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-CLOCK-GATE", "ctx=blocked");
    }
  }

  private void beginAsyncAttempt(
      Optional<RustTradingAuthorityV1> optional,
      CampaignClockAPI clock,
      long campaignDay,
      int campaignTick,
      int ticksPerDay,
      long now) {
    catchUpPending = false;
    if (!optional.isPresent() || clock == null) {
      return;
    }
    RustTradingAuthorityV1 authority = optional.get();
    CashTradingObservationV1 before = authority.observation();
    if (before.dayId() > campaignDay) {
      return;
    }
    RustTradingAuthorityV1.MarketAdvanceTaskV1 task =
        authority.beginAsyncMarketAdvanceToward(
            campaignDay,
            campaignTick,
            maximumCatchUpTicksPerFrame,
            capturedCompanyDaySource,
            () -> {
              if (active.getAsBoolean()) {
                afterAdvance.run();
              }
            });
    if (task == null) {
      return;
    }
    activeAuthority = authority;
    activeTask = task;
    activeTicksPerDay = ticksPerDay;
    activeStartedNanos = now;
    activeBeforeDay = before.dayId();
    activeBeforeTick = before.tick();
    if (task.dayBoundary()) {
      phase = Phase.CAPTURING;
      captureCampaignDay = campaignDay;
      captureCampaignTick = campaignTick;
      driveAsyncAttempt(clock, campaignDay, campaignTick);
    } else {
      phase = Phase.WORKING;
      if (!task.startWorkerOnMain(workerExecutor())) {
        resetActivePhase();
        catchUpPending = true;
        return;
      }
      driveAsyncAttempt(clock, campaignDay, campaignTick);
    }
  }

  private void driveAsyncAttempt(CampaignClockAPI clock, long campaignDay, int campaignTick) {
    if (phase == Phase.CAPTURING || phase == Phase.CAPTURE_FINALIZING) {
      if (campaignDay != captureCampaignDay || campaignTick != captureCampaignTick) {
        activeTask.cancelBeforeWorkerStartOnOwnerThread();
        resetActivePhase();
        catchUpPending = true;
        return;
      }
      if (phase == Phase.CAPTURING) {
        boolean captureDone = activeTask.stepMainCaptureOnMain(CAPTURE_FRAME_BUDGET_NANOS);
        if (captureDone) {
          // 结算采集器可能包含排序与势力扫描；先让出本帧，下一帧再冻结公司/事件元数据。
          phase = Phase.CAPTURE_FINALIZING;
        }
        return;
      }
      activeTask.finishMainCaptureOnMain();
      if (!activeTask.startWorkerOnMain(workerExecutor())) {
        resetActivePhase();
        catchUpPending = true;
        return;
      }
      phase = Phase.WORKING;
    }
    if (phase != Phase.WORKING) {
      return;
    }
    Optional<RustTradingAuthorityV1.WorkerOutcome> polled = activeTask.pollOnMain();
    if (!polled.isPresent()) {
      return;
    }
    RustTradingAuthorityV1 authority = activeAuthority;
    RustTradingAuthorityV1.WorkerOutcome outcome = polled.get();
    long elapsedUs = Math.max(0L, (System.nanoTime() - activeStartedNanos) / 1_000L);
    long beforeDay = activeBeforeDay;
    long beforeTick = activeBeforeTick;
    resetActivePhase();
    CashTradingObservationV1 after = authority.observation();
    catchUpPending = needsAdvance(after, campaignDay, campaignTick);
    SectorBourseDiagnosticLog.developer(
        LOG,
        "SXB-DEV-DAY-SLOW",
        "ctx=clockAsync beforeDay="
            + beforeDay
            + " beforeTick="
            + beforeTick
            + " afterDay="
            + after.dayId()
            + " afterTick="
            + after.tick()
            + " campaignDay="
            + campaignDay
            + " campaignTick="
            + campaignTick
            + " elapsedUs="
            + elapsedUs
            + " applied="
            + outcome.result().applied()
            + " catchUpPending="
            + catchUpPending);
  }

  private void handleActiveFailure(Throwable failure) {
    Phase failedPhase = phase;
    if (failedPhase == Phase.CAPTURING || failedPhase == Phase.CAPTURE_FINALIZING) {
      if (activeTask != null) {
        try {
          activeTask.cancelBeforeWorkerStartOnOwnerThread();
        } catch (RuntimeException cancelFailure) {
          failure.addSuppressed(cancelFailure);
        }
      }
      catchUpPending = true;
    } else if (failedPhase == Phase.WORKING) {
      catchUpPending = RustTradingAuthorityV1.isRetryableMarketAdvanceFailure(failure);
    }
    resetActivePhase();
    logClockFailure(failure);
  }

  private void resetActivePhase() {
    phase = Phase.IDLE;
    activeAuthority = null;
    activeTask = null;
    activeTicksPerDay = 1;
  }

  private void abandonPreparedCapture() {
    if (phase != Phase.CAPTURING && phase != Phase.CAPTURE_FINALIZING) {
      return;
    }
    if (activeTask != null) {
      try {
        activeTask.cancelBeforeWorkerStartOnOwnerThread();
      } catch (RuntimeException failure) {
        logClockFailure(failure);
      }
    }
    phase = Phase.IDLE;
    activeAuthority = null;
    activeTask = null;
    activeTicksPerDay = 1;
  }

  static boolean needsAdvance(
      CashTradingObservationV1 observation, long campaignDay, int campaignTick) {
    return observation.dayId() < campaignDay
        || (observation.dayId() == campaignDay && observation.tick() < campaignTick);
  }

  private ExecutorService workerExecutor() {
    if (workerExecutor == null) {
      workerExecutor =
          Executors.newSingleThreadExecutor(
              runnable -> {
                Thread thread = new Thread(runnable, "SXB-Market-Advance-Worker");
                thread.setDaemon(true);
                return thread;
              });
    }
    return workerExecutor;
  }

  @Override
  public void close() {
    try {
      if (phase == Phase.CAPTURING || phase == Phase.CAPTURE_FINALIZING) {
        abandonPreparedCapture();
      } else if (phase == Phase.WORKING && activeTask != null) {
        activeTask.closeOnOwnerThread();
      }
    } finally {
      resetActivePhase();
      ExecutorService executor = workerExecutor;
      workerExecutor = null;
      if (executor != null) {
        executor.shutdownNow();
      }
    }
  }

  private void logClockFailure(Throwable failure) {
    SectorBourseDiagnosticLog.developerWithReason(
        LOG, "SXB-DEV-CLOCK-FAIL", "poll Rust market clock", failure);
    if (!failureLogged) {
      LOG.warn("[SXB][CLOCK] Rust market clock advancement failed closed.", failure);
      failureLogged = true;
    }
  }

  private void pollRustAuthoritySync(
      Optional<RustTradingAuthorityV1> optional,
      CampaignClockAPI clock,
      long campaignDay,
      int campaignTick) {
    catchUpPending = false;
    if (!optional.isPresent() || clock == null) {
      return;
    }
    RustTradingAuthorityV1 authority = optional.get();
    CashTradingObservationV1 before = authority.observation();
    if (before.dayId() > campaignDay) {
      return;
    }
    long startedNanos = System.nanoTime();
    boolean advanced;
    if (before.dayId() < campaignDay) {
      advanced =
          authority.advanceToCampaignDay(
              campaignDay, maximumCatchUpTicksPerFrame, companyDaySource::apply);
    } else {
      advanced =
          authority.advanceMarketClockTo(
              campaignDay, campaignTick, maximumCatchUpTicksPerFrame, companyDaySource::apply);
    }
    CashTradingObservationV1 after = authority.observation();
    catchUpPending = needsAdvance(after, campaignDay, campaignTick);
    if (advanced) {
      afterAdvance.run();
    }
    long elapsedUs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000L);
    if (after.dayId() != before.dayId() || elapsedUs >= 20_000L) {
      SectorBourseDiagnosticLog.developer(
          LOG,
          "SXB-DEV-DAY-SLOW",
          "ctx=clock beforeDay="
              + before.dayId()
              + " beforeTick="
              + before.tick()
              + " afterDay="
              + after.dayId()
              + " afterTick="
              + after.tick()
              + " campaignDay="
              + campaignDay
              + " campaignTick="
              + campaignTick
              + " elapsedUs="
              + elapsedUs
              + " advanced="
              + advanced
              + " catchUpPending="
              + catchUpPending);
    }
  }

  static boolean pollDue(
      boolean observedClockChanged, boolean catchUpPending, long nowNanos, long lastPollNanos) {
    if (observedClockChanged) {
      return true;
    }
    long interval = catchUpPending ? CATCH_UP_RETRY_NANOS : POLL_INTERVAL_NANOS;
    return nowNanos - lastPollNanos >= interval;
  }
}
