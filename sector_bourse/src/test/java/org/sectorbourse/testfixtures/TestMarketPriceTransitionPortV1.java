/*
 * 职责：为纯 Java 运行时与快照测试提供独立市场 tick 价格转移 oracle。
 * 边界：只存在于测试源码，不进入生产 JAR，也不读取游戏、原生库或存档。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.testfixtures;

import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;

/** 测试专用的确定性价格与双边报价独立实现。 */
public final class TestMarketPriceTransitionPortV1
    implements FillStagedMarketStatePort.PriceTransitionPortV1 {
  /** 无状态测试单例。 */
  public static final TestMarketPriceTransitionPortV1 INSTANCE =
      new TestMarketPriceTransitionPortV1();

  private TestMarketPriceTransitionPortV1() {}

  @Override
  public FillStagedMarketStatePort.PriceTransitionV1 transition(
      String instrumentId,
      String generationId,
      long dayId,
      long nextTick,
      long currentCleanMarkRaw,
      long tickBudgetUnits,
      long spreadBps,
      long effectiveSpreadBps) {
    long signal = stableSignal(instrumentId, generationId, dayId, nextTick);
    long movementBps = 1L + ((signal >>> 32) & 0x7fffffffL) % 7L;
    movementBps += Math.min(4L, Math.max(0L, tickBudgetUnits / 1_000L));
    movementBps = Math.min(12L, movementBps);
    long delta = Math.max(1L, scaledByBasisPoints(currentCleanMarkRaw, movementBps));
    boolean upward = (signal & 1L) == 0L;
    if (currentCleanMarkRaw == 1L) {
      upward = true;
    } else if (currentCleanMarkRaw == 1_000_000_000_000L) {
      upward = false;
    }
    long nextRaw =
        upward
            ? Math.min(1_000_000_000_000L, currentCleanMarkRaw + delta)
            : Math.max(1L, currentCleanMarkRaw - delta);
    if (nextRaw == currentCleanMarkRaw && currentCleanMarkRaw < 1_000_000_000_000L) {
      nextRaw = currentCleanMarkRaw + 1L;
    }
    long halfSpread = halfSpreadRaw(nextRaw, Math.max(spreadBps, effectiveSpreadBps));
    long bidRaw = Math.max(1L, nextRaw - halfSpread);
    long askRaw = Math.min(1_000_000_000_000L, Math.max(bidRaw, nextRaw + halfSpread));
    return new FillStagedMarketStatePort.PriceTransitionV1(nextRaw, bidRaw, askRaw);
  }

  private static long halfSpreadRaw(long markRaw, long spreadBps) {
    long boundedSpreadBps = Math.min(Math.max(0L, spreadBps), 20_000L);
    long whole = Math.multiplyExact(markRaw / 20_000L, boundedSpreadBps);
    long remainder = markRaw % 20_000L;
    long partial =
        Math.addExact(Math.multiplyExact(remainder, boundedSpreadBps), 19_999L) / 20_000L;
    return Math.max(1L, Math.addExact(whole, partial));
  }

  private static long scaledByBasisPoints(long raw, long basisPoints) {
    long whole = Math.multiplyExact(raw / 10_000L, basisPoints);
    long remainder = raw % 10_000L;
    long partial = (Math.multiplyExact(remainder, basisPoints) + 9_999L) / 10_000L;
    return Math.addExact(whole, partial);
  }

  private static long stableSignal(
      String instrumentId, String generationId, long dayId, long tick) {
    long hash = 0xcbf29ce484222325L;
    hash = mixStableSignal(hash, instrumentId);
    hash = mixStableSignal(hash, generationId);
    hash = mixStableSignal(hash, Long.toString(dayId));
    hash = mixStableSignal(hash, Long.toString(tick));
    hash ^= dayId + 0x9e3779b97f4a7c15L;
    hash *= 0x100000001b3L;
    hash ^= tick + 0x9e3779b97f4a7c15L;
    return mix64(hash);
  }

  private static long mixStableSignal(long seed, String value) {
    long hash = seed;
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      hash ^= character & 0xffL;
      hash *= 0x100000001b3L;
      hash ^= (character >>> 8) & 0xffL;
      hash *= 0x100000001b3L;
    }
    return hash;
  }

  private static long mix64(long value) {
    long mixed = value;
    mixed = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L;
    mixed = (mixed ^ (mixed >>> 27)) * 0x94d049bb133111ebL;
    return mixed ^ (mixed >>> 31);
  }
}
