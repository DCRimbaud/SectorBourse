/*
 * 职责：为公司和行业热力图缓存同一游戏月内的树图面积权重。
 * 输入/输出：调用方提供权威游戏日与公司市值权重，输出该月首次观测后冻结的权重值。
 * 不变量：同公司同月重复读取返回首次缓存值；跨入新月份或回档到其他月份时清空并重新取样；
 *         缓存只影响 UI 矩形面积，不参与市值、收益、账本或训练业务计算。
 * 失败语义：负游戏日、空标识和非有限/非正权重立即拒绝，不写入半有效缓存。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 按固定 30 日游戏月冻结热力图权重。
 *
 * <p>市值会随行情变化，但每张树图只需稳定的相对面积；月内复用首笔权重可避免每个市场 tick 重新读取并重排所有公司/行业矩形。进入下一个月时整表清空，因此缓存大小只随当月出现的公司数增长，
 * 不随游戏总天数累积。
 */
public final class MarketHeatmapWeightProfileV1 {
  static final int DAYS_PER_GAME_MONTH = 30;

  private long monthKey = Long.MIN_VALUE;
  private final Map<String, Double> companyWeights = new LinkedHashMap<String, Double>();

  /**
   * 对齐到指定游戏日所属月份；月份变化时清空所有公司权重。
   *
   * <p>月份键使用绝对游戏日整除 30，避免依赖现实时区或月历对象。回档后日期倒退也会得到不同键， 从而丢弃未来月份缓存并重新取样，不能继续沿用错误月份的面积。
   */
  public void enterGameDay(long gameDay) {
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    long nextMonth = gameDay / DAYS_PER_GAME_MONTH;
    if (monthKey == nextMonth) {
      return;
    }
    monthKey = nextMonth;
    companyWeights.clear();
  }

  /** 清空月份与全部缓存；用于运行时会话切换，防止同一月份编号命中另一存档的旧权重。 */
  public void clear() {
    monthKey = Long.MIN_VALUE;
    companyWeights.clear();
  }

  /**
   * 返回公司在当前月份使用的热力图权重；首次出现时登记调用方给出的正权重。
   *
   * <p>调用方必须先执行 {@link #enterGameDay(long)}。缓存命中后即使传入新的市值也保持原值， 确保月内面积不变；若金额暂缺由调用方传 1
   * 作为稳定占位，月界后才有机会切换为真实市值。
   */
  public double companyWeight(String instrumentId, double observedWeight) {
    if (monthKey == Long.MIN_VALUE) {
      throw new IllegalStateException("heatmap weight month must be entered before lookup");
    }
    String checkedId = Objects.requireNonNull(instrumentId, "instrumentId").trim();
    if (checkedId.isEmpty()) {
      throw new IllegalArgumentException("instrumentId must not be empty");
    }
    if (!Double.isFinite(observedWeight) || observedWeight <= 0d) {
      throw new IllegalArgumentException("heatmap weight must be finite and positive");
    }
    Double cached = companyWeights.get(checkedId);
    if (cached != null) {
      return cached.doubleValue();
    }
    companyWeights.put(checkedId, Double.valueOf(observedWeight));
    return observedWeight;
  }
}
