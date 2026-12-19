/*
 * 职责：节流读取战役时钟，把当前已提交市场状态映射并推进到目标 tick。
 * 线程：只在战役主线程执行；未绑定或已关闭的运行时不会收到时钟写入。
 * 失败语义：单帧追赶有上限，运行时/公司生命周期回调异常时停止本帧并只记录一次失败，不回退旧 tick。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/**
 * 当前 Starsector 战役日的有界主线程时钟游标。
 *
 * <p>{@link #advance(float)} 只应在战役主线程推进：它节流读取游戏时钟，把已提交市场状态追赶映射到 tick， 并按当前日和 generation
 * 应用公司生命周期观察。单帧追赶有硬上限；运行时缺失、关闭或回调抛出 {@link RuntimeException}/{@link LinkageError}
 * 时停止本帧推进并仅记录一次失败，不回退到旧 tick 写入。
 */
public final class StarsectorMarketClockScript implements EveryFrameScript {
  /** 两次读取战役时间戳之间的最小真实秒数。 */
  public static final float POLL_INTERVAL_SECONDS = 0.1f;

  /** 两次无时钟变化轮询之间的最小真实纳秒数，避免倍速推进放大内部轮询频率。 */
  static final long POLL_INTERVAL_NANOS = 100_000_000L;

  /** 有进展但尚未追平时，相邻真实帧批次的近似最小间隔。 */
  static final long CATCH_UP_RETRY_NANOS = 16_000_000L;

  private static final Logger LOG = Global.getLogger(StarsectorMarketClockScript.class);

  private final Supplier<Optional<CoreSessionRuntime>> runtimeProvider;
  private final BiFunction<CoreSessionRuntime, Long, CompanyLifecycleMutationResultV1>
      companyLifecycleObserver;
  private final MarketClockMutationHookV1 mutationHook;
  private final int maximumCatchUpTicksPerFrame;
  private long lastPollNanos;
  private long lastObservedCampaignDay = Long.MIN_VALUE;
  private int lastObservedCampaignTick = Integer.MIN_VALUE;
  private int observedTicksPerDay = 1;
  private boolean catchUpPending;
  private boolean dayMismatchLogged;
  private boolean failureLogged;
  private long lastLoggedDay = Long.MIN_VALUE;
  private long lastLoggedTick = Long.MIN_VALUE;

  /** 创建战役时钟桥；每帧追赶上限必须位于 {@code [1, 32]}。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<CoreSessionRuntime>> runtimeProvider, int maximumCatchUpTicksPerFrame) {
    this(runtimeProvider, maximumCatchUpTicksPerFrame, null, MarketClockMutationHookV1.noop());
  }

  /** 创建带每日公司生命周期观察回调的战役时钟桥；每帧追赶上限必须位于 {@code [1, 32]}。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<CoreSessionRuntime>> runtimeProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<CoreSessionRuntime, Long, CompanyLifecycleMutationResultV1>
          companyLifecycleObserver) {
    this(
        runtimeProvider,
        maximumCatchUpTicksPerFrame,
        companyLifecycleObserver,
        MarketClockMutationHookV1.noop());
  }

  /** 创建带 Rust 时钟同步回调的战役时钟桥。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<CoreSessionRuntime>> runtimeProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<CoreSessionRuntime, Long, CompanyLifecycleMutationResultV1>
          companyLifecycleObserver,
      MarketClockMutationHookV1 mutationHook) {
    this.runtimeProvider = Objects.requireNonNull(runtimeProvider, "runtimeProvider");
    this.companyLifecycleObserver = companyLifecycleObserver;
    this.mutationHook = Objects.requireNonNull(mutationHook, "mutationHook");
    if (maximumCatchUpTicksPerFrame < 1 || maximumCatchUpTicksPerFrame > 32) {
      throw new IllegalArgumentException("maximumCatchUpTicksPerFrame must be between 1 and 32");
    }
    this.maximumCatchUpTicksPerFrame = maximumCatchUpTicksPerFrame;
    this.lastPollNanos = System.nanoTime();
  }

  /** {@inheritDoc} */
  @Override
  public boolean isDone() {
    return false;
  }

  /** {@inheritDoc} */
  @Override
  public boolean runWhilePaused() {
    return false;
  }

  /** {@inheritDoc} */
  @Override
  public void advance(float amount) {
    if (!(amount > 0f) || Float.isInfinite(amount)) {
      return;
    }
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
    long observedCampaignDay =
        clock == null ? lastObservedCampaignDay : StarsectorCampaignTime.gameDay(clock);
    int observedCampaignTick =
        clock == null
            ? lastObservedCampaignTick
            : StarsectorCampaignTime.tickForCalendar(clock, observedTicksPerDay);
    boolean campaignDayChanged =
        observedCampaignDay != Long.MIN_VALUE && observedCampaignDay != lastObservedCampaignDay;
    boolean campaignTickChanged =
        observedCampaignTick != Integer.MIN_VALUE
            && observedCampaignTick != lastObservedCampaignTick;
    lastObservedCampaignDay = observedCampaignDay;
    lastObservedCampaignTick = observedCampaignTick;
    long nowNanos = System.nanoTime();
    if (!pollDue(
        campaignDayChanged || campaignTickChanged, catchUpPending, nowNanos, lastPollNanos)) {
      return;
    }
    lastPollNanos = nowNanos;
    try {
      SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-CLOCK", "poll runtime clock");
      pollAndAdvance();
      failureLogged = false;
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.developerWithReason(
          LOG, "SXB-DEV-CLOCK-FAIL", "poll runtime clock", failure);
      if (!failureLogged) {
        LOG.warn("[SXB][CLOCK] Market clock advancement failed closed.", failure);
        failureLogged = true;
      }
    }
  }

  /** 游戏时钟变化立即检查；否则按真实单调时间节流，不累计外部倍速重复调用的帧时间。 */
  static boolean pollDue(
      boolean observedClockChanged, boolean catchUpPending, long nowNanos, long lastPollNanos) {
    if (observedClockChanged) {
      return true;
    }
    long interval = catchUpPending ? CATCH_UP_RETRY_NANOS : POLL_INTERVAL_NANOS;
    return nowNanos - lastPollNanos >= interval;
  }

  private void pollAndAdvance() {
    catchUpPending = false;
    Optional<CoreSessionRuntime> runtimeOptional = runtimeProvider.get();
    if (!runtimeOptional.isPresent() || runtimeOptional.get().isClosed()) {
      return;
    }
    CoreSessionRuntime runtime = runtimeOptional.get();
    Optional<FillStagedCommitMarketStateV1> currentOptional = runtime.currentMarketState();
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
    if (!currentOptional.isPresent() || clock == null) {
      return;
    }
    FillStagedCommitMarketStateV1 current = currentOptional.get();
    observedTicksPerDay = current.dayState().ticksPerDay();
    logProgress(current);
    long gameDay = StarsectorCampaignTime.gameDay(clock);
    SectorBourseDiagnosticLog.developer(
        LOG,
        "SXB-DEV-CLOCK-STATE",
        "current day="
            + current.snapshot().dayId()
            + " tick="
            + current.snapshot().tick()
            + " campaignDay="
            + gameDay);
    if (current.snapshot().dayId() > gameDay) {
      if (!dayMismatchLogged) {
        LOG.warn(
            "[SXB][CLOCK] Runtime day "
                + current.snapshot().dayId()
                + " is ahead of campaign day "
                + gameDay
                + "; refusing to rewind.");
        dayMismatchLogged = true;
      }
      return;
    }
    if (current.snapshot().dayId() < gameDay) {
      int steps =
          StarsectorMarketClockCatchUpV1.advanceToCampaignDay(
              StarsectorMarketClockCatchUpV1.forRuntime(runtime, mutationHook),
              gameDay,
              maximumCatchUpTicksPerFrame,
              closedDay -> observeCompanyLifecycle(runtime, closedDay));
      Optional<FillStagedCommitMarketStateV1> progressed = runtime.currentMarketState();
      if (!progressed.isPresent()) {
        return;
      }
      current = progressed.get();
      logProgress(current);
      if (current.snapshot().dayId() == gameDay) {
        dayMismatchLogged = false;
        return;
      }
      if (current.snapshot().tick() >= current.dayState().ticksPerDay()) {
        catchUpPending = false;
        if (dayMismatchLogged) {
          return;
        }
        LOG.info(
            "[SXB][CLOCK] Runtime day "
                + current.snapshot().dayId()
                + " does not match campaign day "
                + gameDay
                + "; waiting for a validated day-open bundle.");
        dayMismatchLogged = true;
        return;
      }
      catchUpPending = steps > 0;
      logWaitingForDayClose(current);
      return;
    }
    dayMismatchLogged = false;
    int targetTick =
        StarsectorCampaignTime.tickForCalendar(clock, current.dayState().ticksPerDay());
    int steps =
        StarsectorMarketClockCatchUpV1.advanceWithinDay(
            StarsectorMarketClockCatchUpV1.forRuntime(runtime, mutationHook),
            gameDay,
            targetTick,
            maximumCatchUpTicksPerFrame);
    Optional<FillStagedCommitMarketStateV1> after = runtime.currentMarketState();
    if (after.isPresent()) {
      logProgress(after.get());
      catchUpPending =
          steps > 0
              && after.get().snapshot().dayId() == gameDay
              && after.get().snapshot().tick() < targetTick;
    }
  }

  /** 单帧追赶上限到达时只等待下一帧，禁止在最后 tick 之前调用日收盘。 */
  private void logWaitingForDayClose(FillStagedCommitMarketStateV1 current) {
    if (dayMismatchLogged) {
      return;
    }
    LOG.info(
        "[SXB][CLOCK] Runtime day "
            + current.snapshot().dayId()
            + " reached tick "
            + current.snapshot().tick()
            + "/"
            + (current.dayState().ticksPerDay() - 1L)
            + "; bounded catch-up continues before day close.");
    dayMismatchLogged = true;
  }

  private void logProgress(FillStagedCommitMarketStateV1 state) {
    if (state.snapshot().dayId() == lastLoggedDay && state.snapshot().tick() == lastLoggedTick) {
      return;
    }
    lastLoggedDay = state.snapshot().dayId();
    lastLoggedTick = state.snapshot().tick();
    LOG.debug(
        "[SXB][CLOCK] Market progress day="
            + state.snapshot().dayId()
            + " tick="
            + state.snapshot().tick()
            + "/"
            + (state.dayState().ticksPerDay() - 1L)
            + ".");
  }

  /** 只有最后一个可执行 tick 或已闭市游标才允许进入日收盘。 */
  static boolean mayCloseDay(long tick, long ticksPerDay) {
    if (ticksPerDay <= 0L) {
      return false;
    }
    return tick == ticksPerDay - 1L || tick == ticksPerDay;
  }

  private void observeCompanyLifecycle(CoreSessionRuntime runtime, long gameDay) {
    if (companyLifecycleObserver == null) {
      return;
    }
    CompanyLifecycleMutationResultV1 result = companyLifecycleObserver.apply(runtime, gameDay);
    if (result == null
        || (result.status() != CompanyLifecycleMutationStatusV1.APPLIED
            && result.status() != CompanyLifecycleMutationStatusV1.REPLAYED)) {
      throw new IllegalStateException(
          "company lifecycle observation was not accepted: "
              + (result == null ? "null" : result.status()));
    }
  }
}
