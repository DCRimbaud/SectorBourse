/*
 * 职责：为价格右轴生成 1/2/5 系列的整档刻度及价格归一化位置。
 * 输入/输出：可见价格上下界输出正整数 raw step 和落在范围内的稳定刻度。
 * 不变量：刻度均为 step 的整数倍；纵轴位置单调；不使用浮点决定 tick raw。
 * 边界：只计算坐标刻度，不格式化价格/百分比，不读取业务状态。
 * 失败语义：非正或倒置范围立即拒绝；刻度过多时提高 step 或明确返回空。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 固定点价格轴的整档刻度模型。 */
public final class PriceChartAxisScaleV1 {
  public static final int DEFAULT_MAX_TICKS = 7;

  private PriceChartAxisScaleV1() {}

  /** 返回不小于跨度的最小整档步长。 */
  public static long niceStep(long minimumRaw, long maximumRaw, int maximumTicks) {
    requireRange(minimumRaw, maximumRaw, maximumTicks);
    long best = 1L;
    long fallback = 1L;
    List<Long> candidates = candidateSteps();
    for (long candidate : candidates) {
      long count = tickCount(minimumRaw, maximumRaw, candidate);
      if (count >= 1L) {
        fallback = candidate;
      }
      if (count >= 2L && count <= maximumTicks) {
        return candidate;
      }
      best = candidate;
    }
    return best <= maximumRaw ? best : fallback;
  }

  /** 生成落在 [minimumRaw, maximumRaw] 内的整档价格刻度。 */
  public static List<TickV1> ticks(long minimumRaw, long maximumRaw, int maximumTicks) {
    requireRange(minimumRaw, maximumRaw, maximumTicks);
    long step = niceStep(minimumRaw, maximumRaw, maximumTicks);
    long firstMultiple = minimumRaw / step + (minimumRaw % step == 0L ? 0L : 1L);
    long lastMultiple = maximumRaw / step;
    if (lastMultiple < firstMultiple) {
      return Collections.emptyList();
    }
    long count = lastMultiple - firstMultiple + 1L;
    if (count > 32L) {
      return Collections.emptyList();
    }
    List<TickV1> result = new ArrayList<TickV1>((int) count);
    double span = Math.max(1d, maximumRaw - (double) minimumRaw);
    for (long multiple = firstMultiple; multiple <= lastMultiple; multiple++) {
      if (multiple > Long.MAX_VALUE / step) {
        break;
      }
      long raw = multiple * step;
      double ratio = (raw - (double) minimumRaw) / span;
      result.add(new TickV1(raw, (float) Math.max(0d, Math.min(1d, ratio))));
    }
    return Collections.unmodifiableList(result);
  }

  private static List<Long> candidateSteps() {
    List<Long> result = new ArrayList<Long>(64);
    long power = 1L;
    while (power <= Long.MAX_VALUE / 5L) {
      for (long factor : new long[] {1L, 2L, 5L}) {
        long candidate = power * factor;
        if (candidate > 0L) {
          result.add(candidate);
        }
      }
      if (power > Long.MAX_VALUE / 10L) {
        break;
      }
      power *= 10L;
    }
    return result;
  }

  private static long tickCount(long minimumRaw, long maximumRaw, long step) {
    long first = minimumRaw / step + (minimumRaw % step == 0L ? 0L : 1L);
    long last = maximumRaw / step;
    return last < first ? 0L : last - first + 1L;
  }

  private static void requireRange(long minimumRaw, long maximumRaw, int maximumTicks) {
    if (minimumRaw <= 0L || maximumRaw <= minimumRaw) {
      throw new IllegalArgumentException("price range must be positive and increasing");
    }
    if (maximumTicks <= 0) {
      throw new IllegalArgumentException("maximumTicks must be positive");
    }
  }

  /** 一条整档价格刻度。 */
  public static final class TickV1 {
    private final long priceRaw;
    private final float ratio;

    private TickV1(long priceRaw, float ratio) {
      this.priceRaw = priceRaw;
      this.ratio = ratio;
    }

    public long priceRaw() {
      return priceRaw;
    }

    public float ratio() {
      return ratio;
    }
  }
}
