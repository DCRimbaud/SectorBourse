/*
 * 职责：节流读取战役时钟，并把 Rust committed 市场 owner 在有界步骤内推进到目标位置。
 * 线程：只在战役主线程执行。
 * 失败语义：推进或公司观察失败时不更新本地时钟，由外层记录并关闭交易入口。
 * 生命周期：绑定创建时的战役会话；会话失效后迟到帧不读取游戏时钟或 Rust authority。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;

/** Starsector 战役时钟到 Rust committed 市场 owner 的有界追赶桥。 */
public final class StarsectorMarketClockScript implements EveryFrameScript {
  /** 两次时钟轮询之间的最小真实秒数。 */
  public static final float POLL_INTERVAL_SECONDS = 0.1f;

  static final long POLL_INTERVAL_NANOS = 100_000_000L;
  static final long CATCH_UP_RETRY_NANOS = 16_000_000L;
  private static final Logger LOG = Global.getLogger(StarsectorMarketClockScript.class);

  private final Supplier<Optional<RustTradingAuthorityV1>> authorityProvider;
  private final int maximumCatchUpTicksPerFrame;
  private final BiFunction<
          RustTradingAuthorityV1, Long, sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
      companyDaySource;
  private final Runnable afterAdvance;
  private final BooleanSupplier active;
  private long lastPollNanos;
  private long lastObservedCampaignDay = Long.MIN_VALUE;
  private int lastObservedCampaignTick = Integer.MIN_VALUE;
  private boolean catchUpPending;
  private boolean failureLogged;

  /** 创建 Rust 市场时钟桥。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              RustTradingAuthorityV1,
              Long,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource) {
    this(authorityProvider, maximumCatchUpTicksPerFrame, companyDaySource, () -> {}, () -> true);
  }

  /** 创建 Rust 市场时钟桥，并在实际推进后通知非市场服务刷新。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              RustTradingAuthorityV1,
              Long,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource,
      Runnable afterAdvance) {
    this(
        authorityProvider, maximumCatchUpTicksPerFrame, companyDaySource, afterAdvance, () -> true);
  }

  /** 创建只属于一个战役会话的时钟桥；会话失效后迟到回调立即无操作。 */
  public StarsectorMarketClockScript(
      Supplier<Optional<RustTradingAuthorityV1>> authorityProvider,
      int maximumCatchUpTicksPerFrame,
      BiFunction<
              RustTradingAuthorityV1,
              Long,
              sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T>
          companyDaySource,
      Runnable afterAdvance,
      BooleanSupplier active) {
    this.authorityProvider = Objects.requireNonNull(authorityProvider, "authorityProvider");
    this.companyDaySource = Objects.requireNonNull(companyDaySource, "companyDaySource");
    this.afterAdvance = Objects.requireNonNull(afterAdvance, "afterAdvance");
    this.active = Objects.requireNonNull(active, "active");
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
      return;
    }
    if (!(amount > 0f) || Float.isInfinite(amount)) {
      return;
    }
    CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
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
      pollRustAuthority(optional, clock, observedCampaignDay, observedCampaignTick);
      failureLogged = false;
    } catch (RuntimeException | LinkageError failure) {
      logClockFailure(failure);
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

  private void pollRustAuthority(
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
              campaignDay,
              maximumCatchUpTicksPerFrame,
              closedDay -> companyDaySource.apply(authority, Long.valueOf(closedDay)));
    } else {
      advanced =
          authority.advanceMarketClockTo(
              campaignDay,
              campaignTick,
              maximumCatchUpTicksPerFrame,
              closedDay -> companyDaySource.apply(authority, Long.valueOf(closedDay)));
    }
    CashTradingObservationV1 after = authority.observation();
    catchUpPending =
        after.dayId() < campaignDay
            || (after.dayId() == campaignDay && after.tick() < campaignTick);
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
