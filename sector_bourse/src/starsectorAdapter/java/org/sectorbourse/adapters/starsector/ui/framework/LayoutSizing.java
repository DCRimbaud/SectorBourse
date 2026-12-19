/*
 * 职责：为一维布局和 Grid 轨道分配有限尺寸与 gap，并提供显式溢出策略。
 * 输入/输出：基础尺寸、最小/最大边界、权重和可用空间输出最终尺寸列表与 gap。
 * 不变量：输出总和不超过可用空间；固定项不可满足时按稳定顺序收缩。
 * 边界：纯值计算，不持有节点、不写 bounds，也不读取游戏或持久化状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 带显式溢出策略的确定性一维空间分配。 */
final class LayoutSizing {
  private LayoutSizing() {}

  static Allocation allocate(
      int available,
      int requestedGap,
      List<Integer> baseSizes,
      List<Integer> minimumSizes,
      List<Integer> maximumSizes,
      List<Float> weights,
      List<Boolean> canShrinkToMinimum) {
    int count = baseSizes.size();
    requireSameSize(count, minimumSizes, "minimumSizes");
    requireSameSize(count, maximumSizes, "maximumSizes");
    requireSameSize(count, weights, "weights");
    requireSameSize(count, canShrinkToMinimum, "canShrinkToMinimum");

    List<Integer> sizes = new ArrayList<Integer>(count);
    for (int index = 0; index < count; index++) {
      int minimum = Math.max(0, minimumSizes.get(index).intValue());
      int maximum = maximumSizes.get(index).intValue();
      int value = Math.max(minimum, baseSizes.get(index).intValue());
      if (maximum >= 0) {
        value = Math.min(value, maximum);
      }
      sizes.add(Integer.valueOf(Math.max(0, value)));
    }

    int gap = Math.max(0, requestedGap);
    int target = Math.max(0, available);
    distributeRemaining(sizes, maximumSizes, weights, target, gap);
    shrinkToMinimum(sizes, minimumSizes, canShrinkToMinimum, target, gap);
    if (total(sizes, gap) > target) {
      gap = shrinkGapToFit(sizes, target, gap);
    }
    if (total(sizes, gap) > target) {
      shrinkAllFromEnd(sizes, target, gap);
    }
    return new Allocation(Collections.unmodifiableList(sizes), gap);
  }

  private static void distributeRemaining(
      List<Integer> sizes, List<Integer> maximumSizes, List<Float> weights, int target, int gap) {
    long availableLong = Math.max(0L, (long) target - gapTotal(gap, sizes.size()));
    int availableForSizes = (int) Math.min(Integer.MAX_VALUE, availableLong);
    long used = sum(sizes);
    long remainingLong = (long) availableForSizes - used;
    if (remainingLong <= 0L) {
      return;
    }
    int remaining = (int) Math.min(Integer.MAX_VALUE, remainingLong);
    double totalWeight = 0d;
    for (Float weight : weights) {
      totalWeight += Math.max(0f, weight.floatValue());
    }
    if (totalWeight <= 0d) {
      return;
    }

    int distributed = 0;
    for (int index = 0; index < sizes.size(); index++) {
      float weight = Math.max(0f, weights.get(index).floatValue());
      if (weight <= 0f) {
        continue;
      }
      int share = (int) Math.floor((double) remaining * (double) weight / totalWeight);
      int value = sizes.get(index).intValue() + share;
      int maximum = maximumSizes.get(index).intValue();
      if (maximum >= 0) {
        value = Math.min(value, maximum);
      }
      value = Math.max(sizes.get(index).intValue(), value);
      distributed += value - sizes.get(index).intValue();
      sizes.set(index, Integer.valueOf(value));
    }

    int leftover = remaining - distributed;
    while (leftover > 0) {
      boolean changed = false;
      for (int index = 0; index < sizes.size() && leftover > 0; index++) {
        if (weights.get(index).floatValue() <= 0f) {
          continue;
        }
        int maximum = maximumSizes.get(index).intValue();
        int value = sizes.get(index).intValue();
        if (maximum >= 0 && value >= maximum) {
          continue;
        }
        sizes.set(index, Integer.valueOf(value + 1));
        leftover--;
        changed = true;
      }
      if (!changed) {
        break;
      }
    }
  }

  private static void shrinkToMinimum(
      List<Integer> sizes,
      List<Integer> minimumSizes,
      List<Boolean> canShrinkToMinimum,
      int target,
      int gap) {
    int overflow = overflow(sizes, target, gap);
    for (int index = sizes.size() - 1; index >= 0 && overflow > 0; index--) {
      if (!canShrinkToMinimum.get(index).booleanValue()) {
        continue;
      }
      int value = sizes.get(index).intValue();
      int minimum = Math.max(0, minimumSizes.get(index).intValue());
      int reduction = Math.min(value - minimum, overflow);
      if (reduction > 0) {
        sizes.set(index, Integer.valueOf(value - reduction));
        overflow -= reduction;
      }
    }
  }

  private static int shrinkGapToFit(List<Integer> sizes, int target, int gap) {
    int availableForSizes = Math.max(0, target - (int) sum(sizes));
    int count = sizes.size();
    if (count <= 1) {
      return 0;
    }
    return Math.min(gap, availableForSizes / (count - 1));
  }

  private static void shrinkAllFromEnd(List<Integer> sizes, int target, int gap) {
    int overflow = overflow(sizes, target, gap);
    for (int index = sizes.size() - 1; index >= 0 && overflow > 0; index--) {
      int value = sizes.get(index).intValue();
      int reduction = Math.min(value, overflow);
      sizes.set(index, Integer.valueOf(value - reduction));
      overflow -= reduction;
    }
  }

  private static int overflow(List<Integer> sizes, int target, int gap) {
    long total = sum(sizes) + gapTotal(gap, sizes.size());
    return total > target ? (int) Math.min(Integer.MAX_VALUE, total - target) : 0;
  }

  private static long total(List<Integer> sizes, int gap) {
    return sum(sizes) + gapTotal(gap, sizes.size());
  }

  private static long sum(List<Integer> values) {
    long result = 0L;
    for (Integer value : values) {
      result += Math.max(0, value.intValue());
      if (result >= Integer.MAX_VALUE) {
        return Integer.MAX_VALUE;
      }
    }
    return result;
  }

  private static long gapTotal(int gap, int count) {
    if (count <= 1) {
      return 0L;
    }
    return Math.min(Integer.MAX_VALUE, (long) Math.max(0, gap) * (count - 1));
  }

  private static void requireSameSize(int expected, List<?> values, String label) {
    if (values == null || values.size() != expected) {
      throw new IllegalArgumentException(label + " size must equal baseSizes size");
    }
  }

  static final class Allocation {
    private final List<Integer> sizes;
    private final int gap;

    private Allocation(List<Integer> sizes, int gap) {
      this.sizes = sizes;
      this.gap = gap;
    }

    List<Integer> sizes() {
      return sizes;
    }

    int gap() {
      return gap;
    }
  }
}
