/*
 * 测试职责：验证有界市场时钟追赶可跨多个游戏日推进，并保持真实关闭日观察和开盘失败边界。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StarsectorMarketClockCatchUpV1Test {
  @Test
  void catchesUpMultipleSingleTickDaysInOneBoundedCall() {
    FakeOperations operations = new FakeOperations(10L, 0L, 1L);
    List<Long> closedDays = new ArrayList<Long>();

    int steps =
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 13L, 3, closedDays::add);

    assertEquals(3, steps);
    assertEquals(13L, operations.dayId);
    assertEquals(0L, operations.tick);
    assertEquals(3, operations.closeCalls);
    assertEquals(3, operations.openCalls);
    assertEquals(3, operations.expireCalls);
    assertEquals(java.util.Arrays.asList(10L, 11L, 12L), closedDays);
  }

  @Test
  void boundedCatchUpStopsAtTheOperationBudgetAndResumesNextCall() {
    FakeOperations operations = new FakeOperations(10L, 0L, 1L);
    List<Long> closedDays = new ArrayList<Long>();

    assertEquals(
        2,
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 16L, 2, closedDays::add));
    assertEquals(12L, operations.dayId);
    assertEquals(java.util.Arrays.asList(10L, 11L), closedDays);

    assertEquals(
        3,
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 16L, 3, closedDays::add));
    assertEquals(15L, operations.dayId);
    assertEquals(java.util.Arrays.asList(10L, 11L, 12L, 13L, 14L), closedDays);
  }

  @Test
  void completesRemainingIntradayTicksBeforeClosingTheActualDay() {
    FakeOperations operations = new FakeOperations(20L, 1L, 4L);
    List<Long> closedDays = new ArrayList<Long>();

    int steps =
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 21L, 8, closedDays::add);

    assertEquals(3, steps);
    assertEquals(21L, operations.dayId);
    assertEquals(0L, operations.tick);
    assertEquals(2, operations.tickCalls);
    assertEquals(1, operations.closeCalls);
    assertEquals(java.util.Arrays.asList(20L), closedDays);
  }

  @Test
  void stopsClosedWithoutSkippingWhenNextDayBundleIsUnavailable() {
    FakeOperations operations = new FakeOperations(30L, 0L, 1L);
    operations.openAllowed = false;
    List<Long> closedDays = new ArrayList<Long>();

    int steps =
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 33L, 4, closedDays::add);

    assertEquals(0, steps);
    assertEquals(30L, operations.dayId);
    assertEquals(1L, operations.tick);
    assertEquals(1, operations.closeCalls);
    assertEquals(1, operations.openCalls);
    assertEquals(java.util.Arrays.asList(30L), closedDays);

    assertEquals(
        0,
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 33L, 4, closedDays::add));
    assertEquals(30L, operations.dayId);
    assertEquals(1, operations.closeCalls);
    assertEquals(2, operations.openCalls);
    assertEquals(java.util.Arrays.asList(30L, 30L), closedDays);
  }

  @Test
  void resumesFromAnAlreadyClosedCursorWithoutTryingToCloseAgain() {
    FakeOperations operations = new FakeOperations(30L, 1L, 1L);
    operations.closed = true;
    List<Long> closedDays = new ArrayList<Long>();

    int steps =
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 31L, 2, closedDays::add);

    assertEquals(1, steps);
    assertEquals(31L, operations.dayId);
    assertEquals(0L, operations.tick);
    assertEquals(0, operations.closeCalls);
    assertEquals(1, operations.expireCalls);
    assertEquals(1, operations.openCalls);
    assertEquals(java.util.Arrays.asList(30L), closedDays);
  }

  @Test
  void failedCloseDoesNotExpireOrdersOrAdvanceTheObserver() {
    FakeOperations operations = new FakeOperations(40L, 0L, 1L);
    operations.closeAllowed = false;
    List<Long> closedDays = new ArrayList<Long>();

    int steps =
        StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 41L, 2, closedDays::add);

    assertEquals(0, steps);
    assertEquals(40L, operations.dayId);
    assertEquals(0L, operations.tick);
    assertEquals(0, operations.closeCalls);
    assertEquals(0, operations.expireCalls);
    assertEquals(0, operations.openCalls);
    assertEquals(0, closedDays.size());
  }

  @Test
  void intradayAdvanceNeverCrossesExpectedDayOrBudget() {
    FakeOperations operations = new FakeOperations(40L, 0L, 8L);

    assertEquals(2, StarsectorMarketClockCatchUpV1.advanceWithinDay(operations, 40L, 6, 2));
    assertEquals(40L, operations.dayId);
    assertEquals(2L, operations.tick);

    assertEquals(0, StarsectorMarketClockCatchUpV1.advanceWithinDay(operations, 39L, 6, 8));
    assertEquals(2L, operations.tick);
  }

  @Test
  void rejectsInvalidBounds() {
    FakeOperations operations = new FakeOperations(0L, 0L, 1L);
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, -1L, 1, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorMarketClockCatchUpV1.advanceToCampaignDay(operations, 1L, 0, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorMarketClockCatchUpV1.advanceWithinDay(operations, 0L, 0, 33));
  }

  private static final class FakeOperations implements StarsectorMarketClockCatchUpV1.OperationsV1 {
    private long dayId;
    private long tick;
    private final long ticksPerDay;
    private boolean closed;
    private boolean closeAllowed = true;
    private boolean openAllowed = true;
    private int tickCalls;
    private int closeCalls;
    private int expireCalls;
    private int openCalls;

    private FakeOperations(long dayId, long tick, long ticksPerDay) {
      this.dayId = dayId;
      this.tick = tick;
      this.ticksPerDay = ticksPerDay;
    }

    @Override
    public Optional<? extends StarsectorMarketClockCatchUpV1.CursorV1> current() {
      return Optional.of(
          new StarsectorMarketClockCatchUpV1.CursorV1() {
            @Override
            public long dayId() {
              return FakeOperations.this.dayId;
            }

            @Override
            public long tick() {
              return FakeOperations.this.tick;
            }

            @Override
            public long ticksPerDay() {
              return FakeOperations.this.ticksPerDay;
            }
          });
    }

    @Override
    public boolean advanceToNextExecutionTick() {
      if (closed || tick >= ticksPerDay - 1L) {
        return false;
      }
      tickCalls++;
      tick++;
      return true;
    }

    @Override
    public boolean closeTradingDay() {
      if (!closeAllowed || closed || tick != ticksPerDay - 1L) {
        return false;
      }
      closeCalls++;
      tick = ticksPerDay;
      closed = true;
      return true;
    }

    @Override
    public int expireDayOrdersAtDayEnd() {
      expireCalls++;
      return 0;
    }

    @Override
    public Optional<? extends StarsectorMarketClockCatchUpV1.CursorV1> openNextTradingDay() {
      openCalls++;
      if (!closed || !openAllowed) {
        return Optional.empty();
      }
      dayId++;
      tick = 0L;
      closed = false;
      return current();
    }
  }
}
