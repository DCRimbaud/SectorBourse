/*
 * 职责：玩家钱包出现后，以有限次数重试新战役运行时 bootstrap。
 * 边界：脚本只在战役主线程按帧推进，不进入存档、不创建后台线程，也不直接修改钱包、账本或订单。
 * 生命周期：绑定创建时的战役会话；会话失效后迟到帧在读取回调或写诊断前立即返回。
 * 已知坑：新档预演阶段玩家钱包和临时舰队已经存在，但 GameState 仍是 TITLE；钱包就绪不能单独证明可以 bootstrap，
 * 否则会在错误日期建立 authority，并让后续 50 天预演产生大量逐日追账。宿主门禁关闭时不得消耗重试额度。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;

/**
 * 玩家钱包出现后，对全新运行时引导执行的有界瞬时重试。
 *
 * <p>脚本由战役主线程每帧推进，按固定真实时间间隔调用幂等回调；成功、异常或达到 {@link #MAX_ATTEMPTS}
 * 后立即结束。它不进入存档、不创建后台线程，也不直接修改钱包、账本、订单或运行时。
 */
public final class StarsectorBootstrapRetryScript implements EveryFrameScript {
  /** 两次引导尝试之间的最小真实秒数。 */
  public static final float POLL_INTERVAL_SECONDS = 0.25f;

  /** 真实单调时钟重试间隔，避免时间倍速把一次延迟耗尽成多次重试。 */
  private static final long POLL_INTERVAL_NANOS = (long) (POLL_INTERVAL_SECONDS * 1_000_000_000f);

  /** 瞬时重试放弃前的最大尝试次数。 */
  public static final int MAX_ATTEMPTS = 120;

  private static final Logger LOG = Global.getLogger(StarsectorBootstrapRetryScript.class);

  private final BooleanSupplier bootstrapAttempt;
  private final LongSupplier nanoClock;
  private final BooleanSupplier active;
  private final BooleanSupplier eligible;
  private long lastAttemptNanos;
  private int attempts;
  private boolean done;

  /** 创建有界的新运行时引导重试；回调必须在游戏主线程返回运行时就绪状态。 */
  public StarsectorBootstrapRetryScript(BooleanSupplier bootstrapAttempt) {
    this(bootstrapAttempt, System::nanoTime, () -> true);
  }

  StarsectorBootstrapRetryScript(BooleanSupplier bootstrapAttempt, LongSupplier nanoClock) {
    this(bootstrapAttempt, nanoClock, () -> true);
  }

  /** 创建只服务一个 Campaign 会话的延迟引导脚本；会话失效后迟到帧立即无操作。 */
  StarsectorBootstrapRetryScript(
      BooleanSupplier bootstrapAttempt, LongSupplier nanoClock, BooleanSupplier active) {
    this(bootstrapAttempt, nanoClock, active, () -> true);
  }

  /**
   * 创建同时受宿主可玩状态门禁约束的延迟引导脚本。
   *
   * <p>{@code eligible} 为 false 时直接返回，既不调用 bootstrap 回调，也不递增 attempt 或触发耗尽； 这保证新档在 TITLE
   * 预演、超长读档或过渡帧期间不会被有限的 120 次额度错误判死。
   */
  StarsectorBootstrapRetryScript(
      BooleanSupplier bootstrapAttempt,
      LongSupplier nanoClock,
      BooleanSupplier active,
      BooleanSupplier eligible) {
    this.bootstrapAttempt = Objects.requireNonNull(bootstrapAttempt, "bootstrapAttempt");
    this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    this.active = Objects.requireNonNull(active, "active");
    this.eligible = Objects.requireNonNull(eligible, "eligible");
    this.lastAttemptNanos = nanoClock.getAsLong();
  }

  @Override
  public boolean isDone() {
    return done;
  }

  @Override
  public boolean runWhilePaused() {
    return false;
  }

  @Override
  public void advance(float amount) {
    if (done || !active.getAsBoolean()) {
      return;
    }
    if (!eligible.getAsBoolean()) {
      return;
    }
    long now = nanoClock.getAsLong();
    if (now - lastAttemptNanos < POLL_INTERVAL_NANOS) {
      return;
    }
    lastAttemptNanos = now;
    attempts++;
    SectorBourseDiagnosticLog.developer(
        LOG, "SXB-DEV-BOOTSTRAP", "attempt=" + attempts + "/" + MAX_ATTEMPTS);
    try {
      if (bootstrapAttempt.getAsBoolean()) {
        done = true;
        LOG.info("[SXB][SAVE] Deferred fresh runtime bootstrap completed.");
        return;
      }
    } catch (RuntimeException | LinkageError failure) {
      done = true;
      SectorBourseDiagnosticLog.warn(
          LOG, "SXB-BOOTSTRAP-RETRY", "deferred fresh runtime bootstrap", failure);
      return;
    }
    if (attempts >= MAX_ATTEMPTS) {
      done = true;
      LOG.warn(
          "[SXB][SAVE] Deferred fresh runtime bootstrap exhausted " + MAX_ATTEMPTS + " attempts.");
    }
  }
}
