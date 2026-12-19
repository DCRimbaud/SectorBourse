/*
 * 职责：从已提交收盘价计算 MACD 与 KDJ。
 * 边界：纯整数计算；窗口不足时输出空值，不补零、不生成未来数据。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/** 图表 MACD/KDJ 的确定性整数计算。 */
public final class PriceChartTechnicalIndicatorsV1 {
  private PriceChartTechnicalIndicatorsV1() {}

  /**
   * 计算标准 12/26/9 MACD。
   *
   * @param closes 从旧到新的正收盘价 raw
   * @return 与输入等长的 DIF/DEA/HIST 序列
   */
  public static MacdSeries macd(List<Long> closes) {
    List<Long> values = validate(closes);
    List<Long> ema12 = ema(values, 12);
    List<Long> ema26 = ema(values, 26);
    List<Long> dif = new ArrayList<Long>(values.size());
    for (int index = 0; index < values.size(); index++) {
      dif.add(ema12.get(index) - ema26.get(index));
    }
    List<Long> dea = ema(dif, 9);
    List<OptionalLong> difResult = new ArrayList<OptionalLong>(values.size());
    List<OptionalLong> deaResult = new ArrayList<OptionalLong>(values.size());
    List<OptionalLong> histogramResult = new ArrayList<OptionalLong>(values.size());
    for (int index = 0; index < values.size(); index++) {
      if (index < 25) {
        difResult.add(OptionalLong.empty());
        deaResult.add(OptionalLong.empty());
        histogramResult.add(OptionalLong.empty());
      } else {
        long checkedDif = dif.get(index);
        long checkedDea = dea.get(index);
        difResult.add(OptionalLong.of(checkedDif));
        deaResult.add(OptionalLong.of(checkedDea));
        histogramResult.add(OptionalLong.of(Math.multiplyExact(2L, checkedDif - checkedDea)));
      }
    }
    return new MacdSeries(difResult, deaResult, histogramResult);
  }

  /**
   * 计算标准 9,3,3 KDJ，K/D 使用 10000 表示 100。
   *
   * @param closes 从旧到新的正收盘价 raw
   * @return 与输入等长的 K/D/J 序列
   */
  public static KdjSeries kdj(List<Long> closes) {
    List<Long> values = validate(closes);
    List<OptionalLong> kValues = new ArrayList<OptionalLong>(values.size());
    List<OptionalLong> dValues = new ArrayList<OptionalLong>(values.size());
    List<OptionalLong> jValues = new ArrayList<OptionalLong>(values.size());
    long previousK = 5_000L;
    long previousD = 5_000L;
    for (int index = 0; index < values.size(); index++) {
      if (index < 8) {
        kValues.add(OptionalLong.empty());
        dValues.add(OptionalLong.empty());
        jValues.add(OptionalLong.empty());
        continue;
      }
      long highest = values.get(index);
      long lowest = values.get(index);
      for (int window = index - 8; window <= index; window++) {
        highest = Math.max(highest, values.get(window));
        lowest = Math.min(lowest, values.get(window));
      }
      long spread = highest - lowest;
      long rsv =
          spread == 0L ? 5_000L : ((values.get(index) - lowest) * 10_000L + spread / 2L) / spread;
      long k = (previousK * 2L + rsv) / 3L;
      long d = (previousD * 2L + k) / 3L;
      long j = 3L * k - 2L * d;
      kValues.add(OptionalLong.of(k));
      dValues.add(OptionalLong.of(d));
      jValues.add(OptionalLong.of(j));
      previousK = k;
      previousD = d;
    }
    return new KdjSeries(kValues, dValues, jValues);
  }

  private static List<Long> validate(List<Long> closes) {
    Objects.requireNonNull(closes, "closes");
    List<Long> copied = new ArrayList<Long>(closes.size());
    for (Long close : closes) {
      long value = Objects.requireNonNull(close, "close");
      if (value <= 0L) {
        throw new IllegalArgumentException("closes must be positive");
      }
      copied.add(value);
    }
    return copied;
  }

  private static List<Long> ema(List<Long> values, int period) {
    if (values.isEmpty()) {
      return Collections.emptyList();
    }
    List<Long> result = new ArrayList<Long>(values.size());
    long current = values.get(0);
    result.add(current);
    for (int index = 1; index < values.size(); index++) {
      current = (values.get(index) * 2L + current * (period - 1L)) / (period + 1L);
      result.add(current);
    }
    return result;
  }

  /** MACD 三线序列。 */
  public static final class MacdSeries {
    private final List<OptionalLong> dif;
    private final List<OptionalLong> dea;
    private final List<OptionalLong> histogram;

    private MacdSeries(
        List<OptionalLong> dif, List<OptionalLong> dea, List<OptionalLong> histogram) {
      this.dif = Collections.unmodifiableList(new ArrayList<OptionalLong>(dif));
      this.dea = Collections.unmodifiableList(new ArrayList<OptionalLong>(dea));
      this.histogram = Collections.unmodifiableList(new ArrayList<OptionalLong>(histogram));
    }

    /** 返回 DIF。 */
    public List<OptionalLong> dif() {
      return dif;
    }

    /** 返回 DEA。 */
    public List<OptionalLong> dea() {
      return dea;
    }

    /** 返回双倍柱值。 */
    public List<OptionalLong> histogram() {
      return histogram;
    }

    /** 裁出渲染窗口；指标数值仍保留完整历史计算上下文。 */
    MacdSeries slice(int fromInclusive, int toExclusive) {
      return new MacdSeries(
          dif.subList(fromInclusive, toExclusive),
          dea.subList(fromInclusive, toExclusive),
          histogram.subList(fromInclusive, toExclusive));
    }
  }

  /** KDJ 三线序列。 */
  public static final class KdjSeries {
    private final List<OptionalLong> k;
    private final List<OptionalLong> d;
    private final List<OptionalLong> j;

    private KdjSeries(List<OptionalLong> k, List<OptionalLong> d, List<OptionalLong> j) {
      this.k = Collections.unmodifiableList(new ArrayList<OptionalLong>(k));
      this.d = Collections.unmodifiableList(new ArrayList<OptionalLong>(d));
      this.j = Collections.unmodifiableList(new ArrayList<OptionalLong>(j));
    }

    /** 返回 K。 */
    public List<OptionalLong> k() {
      return k;
    }

    /** 返回 D。 */
    public List<OptionalLong> d() {
      return d;
    }

    /** 返回 J。 */
    public List<OptionalLong> j() {
      return j;
    }

    /** 裁出渲染窗口；指标数值仍保留完整历史计算上下文。 */
    KdjSeries slice(int fromInclusive, int toExclusive) {
      return new KdjSeries(
          k.subList(fromInclusive, toExclusive),
          d.subList(fromInclusive, toExclusive),
          j.subList(fromInclusive, toExclusive));
    }
  }
}
