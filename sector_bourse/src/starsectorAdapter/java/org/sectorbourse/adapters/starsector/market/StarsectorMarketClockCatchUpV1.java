/*
 * 职责：以有界循环推进 Java 市场运行时的日内 tick 与跨日切换，供战役脚本和终端 UI 共用。
 * 输入/输出：只通过显式运行时操作端口读取 cursor 并提交 tick、收盘、日终订单过期和次日开盘。
 * 边界：不读取游戏时钟或经济 API；每次调用最多消耗 maximumSteps 个操作，不跳过中间交易日。
 * 失败语义：任一操作未提交即停止；调用方保留已经提交的进度，并在后续帧继续追赶或报告失败。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** Starsector 战役时钟到 Java 市场运行时的共享有界追赶状态机。 */
public final class StarsectorMarketClockCatchUpV1 {
  /** 运行时可观察的日/tick 游标。 */
  public interface CursorV1 {
    /** 返回当前市场日。 */
    long dayId();

    /** 返回当前日内 tick。 */
    long tick();

    /** 返回当前市场日配置的 tick 总数。 */
    long ticksPerDay();
  }

  /** 时钟追赶所需的窄运行时操作面。 */
  public interface OperationsV1 {
    /** 读取当前已提交运行时游标。 */
    Optional<? extends CursorV1> current();

    /** 提交一个日内执行 tick。 */
    boolean advanceToNextExecutionTick();

    /** 收盘当前市场日。 */
    boolean closeTradingDay();

    /** 让旧市场日未终态的 DAY 订单过期。 */
    int expireDayOrdersAtDayEnd();

    /** 提交下一市场日开盘。 */
    Optional<? extends CursorV1> openNextTradingDay();
  }

  /** 市场日实际关闭后的回调；closedDay 是被关闭的旧日，不是当前战役目标日。 */
  @FunctionalInterface
  public interface ClosedDayObserverV1 {
    /** 在当前已关闭日上执行一次观察。 */
    void afterDayClosed(long closedDay);
  }

  private StarsectorMarketClockCatchUpV1() {}

  /**
   * 从当前游标开始，最多消耗 maximumSteps 个操作，把市场日推进到 targetDay。
   *
   * <p>每日先补齐最后一个可执行 tick，再依次收盘、过期 DAY 订单、观察实际关闭日、开盘下一日。 因而单次调用可以处理月末日期跳变或游戏倍速造成的多日差距，同时保持每步都有界。
   */
  public static int advanceToCampaignDay(
      OperationsV1 operations,
      long targetDay,
      int maximumSteps,
      ClosedDayObserverV1 closedDayObserver) {
    Objects.requireNonNull(operations, "operations");
    if (targetDay < 0L) {
      throw new IllegalArgumentException("targetDay must be non-negative");
    }
    return advanceToCampaignDayInternal(
        operations,
        targetDay,
        maximumStepCount(maximumSteps),
        closedDayObserver == null
            ? StarsectorMarketClockCatchUpV1::ignoreClosedDay
            : closedDayObserver);
  }

  /**
   * 在当前市场日内最多推进 maximumSteps 个 tick。
   *
   * @return 本次实际提交的 tick 数
   */
  public static int advanceWithinDay(
      OperationsV1 operations, long expectedDay, int targetTick, int maximumSteps) {
    Objects.requireNonNull(operations, "operations");
    if (expectedDay < 0L) {
      throw new IllegalArgumentException("expectedDay must be non-negative");
    }
    if (targetTick < 0) {
      throw new IllegalArgumentException("targetTick must be non-negative");
    }
    int steps = 0;
    int maximum = maximumStepCount(maximumSteps);
    Optional<? extends CursorV1> optional = operations.current();
    if (!optional.isPresent()) {
      return 0;
    }
    CursorV1 cursor = Objects.requireNonNull(optional.get(), "cursor");
    if (cursor.dayId() != expectedDay || validTicksPerDay(cursor) == 0L) {
      return 0;
    }
    long boundedTarget = Math.min(targetTick, cursor.ticksPerDay() - 1L);
    while (cursor.tick() < boundedTarget && steps < maximum) {
      if (!operations.advanceToNextExecutionTick()) {
        break;
      }
      steps++;
      optional = operations.current();
      if (!optional.isPresent()) {
        break;
      }
      cursor = Objects.requireNonNull(optional.get(), "cursor");
      if (cursor.dayId() != expectedDay) {
        break;
      }
    }
    return steps;
  }

  /** 用 CoreSessionRuntime 和 Rust 同步回调构造生产操作面。 */
  public static OperationsV1 forRuntime(
      CoreSessionRuntime runtime, MarketClockMutationHookV1 mutationHook) {
    Objects.requireNonNull(runtime, "runtime");
    Objects.requireNonNull(mutationHook, "mutationHook");
    return new OperationsV1() {
      @Override
      public Optional<? extends CursorV1> current() {
        return runtime.currentMarketState().map(StarsectorMarketClockCatchUpV1::cursor);
      }

      @Override
      public boolean advanceToNextExecutionTick() {
        boolean advanced = runtime.advanceToNextExecutionTick();
        if (advanced) {
          mutationHook.afterJavaMarketAdvanced(runtime);
        }
        return advanced;
      }

      @Override
      public boolean closeTradingDay() {
        return runtime.closeTradingDay();
      }

      @Override
      public int expireDayOrdersAtDayEnd() {
        return runtime.expireDayOrdersAtDayEnd();
      }

      @Override
      public Optional<? extends CursorV1> openNextTradingDay() {
        Optional<?> opened = runtime.openNextTradingDay();
        if (!opened.isPresent()) {
          return Optional.empty();
        }
        mutationHook.afterJavaMarketAdvanced(runtime);
        return current();
      }
    };
  }

  private static int advanceToCampaignDayInternal(
      OperationsV1 operations,
      long targetDay,
      int maximumSteps,
      ClosedDayObserverV1 closedDayObserver) {
    int steps = 0;
    Optional<? extends CursorV1> optional = operations.current();
    if (!optional.isPresent()) {
      return 0;
    }
    CursorV1 cursor = Objects.requireNonNull(optional.get(), "cursor");
    while (steps < maximumSteps && cursor.dayId() < targetDay) {
      long ticksPerDay = validTicksPerDay(cursor);
      if (ticksPerDay == 0L) {
        return steps;
      }
      long currentDay = cursor.dayId();
      long lastExecutableTick = ticksPerDay - 1L;
      while (cursor.tick() < lastExecutableTick && steps < maximumSteps) {
        if (!operations.advanceToNextExecutionTick()) {
          return steps;
        }
        steps++;
        optional = operations.current();
        if (!optional.isPresent()) {
          return steps;
        }
        cursor = Objects.requireNonNull(optional.get(), "cursor");
        if (cursor.dayId() != currentDay) {
          return steps;
        }
      }
      if (steps >= maximumSteps || cursor.tick() < lastExecutableTick) {
        return steps;
      }
      if (cursor.tick() > ticksPerDay) {
        throw new IllegalStateException("market tick cursor exceeds day end");
      }
      long closedDay = currentDay;
      if (cursor.tick() < ticksPerDay) {
        boolean closed = operations.closeTradingDay();
        if (!closed) {
          return steps;
        }
      }
      operations.expireDayOrdersAtDayEnd();
      closedDayObserver.afterDayClosed(closedDay);
      optional = operations.openNextTradingDay();
      if (!optional.isPresent()) {
        return steps;
      }
      steps++;
      cursor = Objects.requireNonNull(optional.get(), "cursor");
      if (cursor.dayId() != Math.addExact(closedDay, 1L)) {
        throw new IllegalStateException("next market day does not follow the closed day");
      }
    }
    return steps;
  }

  private static int maximumStepCount(int maximumSteps) {
    if (maximumSteps < 1 || maximumSteps > 32) {
      throw new IllegalArgumentException("maximumSteps must be between 1 and 32");
    }
    return maximumSteps;
  }

  private static void ignoreClosedDay(long closedDay) {
    if (closedDay < 0L) {
      throw new IllegalArgumentException("closedDay must be non-negative");
    }
  }

  private static long validTicksPerDay(CursorV1 cursor) {
    return cursor.ticksPerDay() > 0L ? cursor.ticksPerDay() : 0L;
  }

  private static CursorV1 cursor(FillStagedCommitMarketStateV1 state) {
    FillStagedCommitMarketStateV1 checked = Objects.requireNonNull(state, "state");
    return new CursorV1() {
      @Override
      public long dayId() {
        return checked.snapshot().dayId();
      }

      @Override
      public long tick() {
        return checked.snapshot().tick();
      }

      @Override
      public long ticksPerDay() {
        return checked.dayState().ticksPerDay();
      }
    };
  }
}
