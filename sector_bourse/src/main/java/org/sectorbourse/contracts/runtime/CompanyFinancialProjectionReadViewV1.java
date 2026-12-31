/*
 * 职责：承载 Rust 与 ABI156 投影的公司市值尺度财务、经营结果和停产暴露只读结果。
 * 边界：Java 仅保存不可变投影字段，不计算市值、缩放、覆盖率或经营结果，也不重复领域校验。
 * 失败语义：字段组合与覆盖计数由 Rust 投影校验；本类仅拒绝缺失的必需子对象。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/** Rust 已计算公司财务投影的不可变 Java 只读载体。 */
public final class CompanyFinancialProjectionReadViewV1 {
  /** 单个财务指标及其覆盖结果。 */
  public static final class MetricV1 {
    private final long knownSumMinorUnits;
    private final int sourceCount;
    private final int presentSourceCount;
    private final Long completeSumMinorUnits;

    /** 保存 Rust 已计算的单个财务指标及其覆盖结果。 */
    public MetricV1(
        long knownSumMinorUnits,
        int sourceCount,
        int presentSourceCount,
        Long completeSumMinorUnits) {
      this.knownSumMinorUnits = knownSumMinorUnits;
      this.sourceCount = sourceCount;
      this.presentSourceCount = presentSourceCount;
      this.completeSumMinorUnits = completeSumMinorUnits;
    }

    public long knownSumMinorUnits() {
      return knownSumMinorUnits;
    }

    public int sourceCount() {
      return sourceCount;
    }

    public int presentSourceCount() {
      return presentSourceCount;
    }

    public boolean complete() {
      return completeSumMinorUnits != null;
    }

    public OptionalLong completeSumMinorUnits() {
      return completeSumMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(completeSumMinorUnits.longValue());
    }
  }

  /** 单个已结算或当前季度的真实财务趋势柱。 */
  public static final class QuarterBarV1 {
    private final long quarterIndex;
    private final long asOfGameDay;
    private final long incomeCompleteSumMinorUnits;
    private final long upkeepCompleteSumMinorUnits;
    private final long operatingResultMinorUnits;

    /** 保存 Rust 投影的季度财务事实，不在 Java 侧补算或造柱。 */
    public QuarterBarV1(
        long quarterIndex,
        long asOfGameDay,
        long incomeCompleteSumMinorUnits,
        long upkeepCompleteSumMinorUnits,
        long operatingResultMinorUnits) {
      if (quarterIndex < 0L || asOfGameDay < 0L) {
        throw new IllegalArgumentException("quarter bar identity must be non-negative");
      }
      this.quarterIndex = quarterIndex;
      this.asOfGameDay = asOfGameDay;
      this.incomeCompleteSumMinorUnits = incomeCompleteSumMinorUnits;
      this.upkeepCompleteSumMinorUnits = upkeepCompleteSumMinorUnits;
      this.operatingResultMinorUnits = operatingResultMinorUnits;
    }

    public long quarterIndex() {
      return quarterIndex;
    }

    public long asOfGameDay() {
      return asOfGameDay;
    }

    public long incomeCompleteSumMinorUnits() {
      return incomeCompleteSumMinorUnits;
    }

    public long upkeepCompleteSumMinorUnits() {
      return upkeepCompleteSumMinorUnits;
    }

    public long operatingResultMinorUnits() {
      return operatingResultMinorUnits;
    }

    /** 返回游戏历法季度编号 1..4；第 4 季后自然回绕到下一周期的 Q1。 */
    public int calendarQuarterNumber() {
      return (int) Math.floorMod(quarterIndex, 4L) + 1;
    }

    /**
     * 返回该季度事实所属的游戏周期号。
     *
     * <p>季度索引按每个 360 日游戏周期固定分成四季，且构造期已经拒绝负索引，因此直接整除 4 即可得到周期号。展示层必须把周期号与季度号一起输出，避免跨年时出现两个无法区分的 Q1。
     */
    public long calendarCycleNumber() {
      return quarterIndex / 4L;
    }
  }

  private final MetricV1 income;
  private final MetricV1 upkeep;
  private final Long operatingResultMinorUnits;
  private final Long marketCapMinorUnits;
  private final Long assetBaseMinorUnits;
  private final Long sharesOutstandingUnits;
  private final boolean marketCapScaled;
  private final Long scaledCurrentRemainingLossMinorUnits;
  private final Long scaledOneDayIncomeLossMinorUnits;
  private final Long scaledSixtyDayIncomeLossMinorUnits;
  private final Long scaledOneHundredTwentyDayIncomeLossMinorUnits;
  private final Long scaledPermanentDamageMinorUnits;
  private final Long scaledRestartCostMinorUnits;
  private final List<QuarterBarV1> quarterlyBars;

  /** 保存 Rust 财务投影只读字段。 */
  public CompanyFinancialProjectionReadViewV1(
      MetricV1 income,
      MetricV1 upkeep,
      Long operatingResultMinorUnits,
      Long marketCapMinorUnits,
      Long assetBaseMinorUnits,
      Long sharesOutstandingUnits,
      boolean marketCapScaled,
      Long scaledCurrentRemainingLossMinorUnits,
      Long scaledOneDayIncomeLossMinorUnits,
      Long scaledSixtyDayIncomeLossMinorUnits,
      Long scaledOneHundredTwentyDayIncomeLossMinorUnits,
      Long scaledPermanentDamageMinorUnits,
      Long scaledRestartCostMinorUnits) {
    this(
        income,
        upkeep,
        operatingResultMinorUnits,
        marketCapMinorUnits,
        assetBaseMinorUnits,
        sharesOutstandingUnits,
        marketCapScaled,
        scaledCurrentRemainingLossMinorUnits,
        scaledOneDayIncomeLossMinorUnits,
        scaledSixtyDayIncomeLossMinorUnits,
        scaledOneHundredTwentyDayIncomeLossMinorUnits,
        scaledPermanentDamageMinorUnits,
        scaledRestartCostMinorUnits,
        Collections.<QuarterBarV1>emptyList());
  }

  /** 保存包含季度趋势柱的 Rust 财务投影只读字段。 */
  public CompanyFinancialProjectionReadViewV1(
      MetricV1 income,
      MetricV1 upkeep,
      Long operatingResultMinorUnits,
      Long marketCapMinorUnits,
      Long assetBaseMinorUnits,
      Long sharesOutstandingUnits,
      boolean marketCapScaled,
      Long scaledCurrentRemainingLossMinorUnits,
      Long scaledOneDayIncomeLossMinorUnits,
      Long scaledSixtyDayIncomeLossMinorUnits,
      Long scaledOneHundredTwentyDayIncomeLossMinorUnits,
      Long scaledPermanentDamageMinorUnits,
      Long scaledRestartCostMinorUnits,
      List<QuarterBarV1> quarterlyBars) {
    this.income = Objects.requireNonNull(income, "income");
    this.upkeep = Objects.requireNonNull(upkeep, "upkeep");
    this.operatingResultMinorUnits = operatingResultMinorUnits;
    this.marketCapMinorUnits = marketCapMinorUnits;
    this.assetBaseMinorUnits = assetBaseMinorUnits;
    this.sharesOutstandingUnits = sharesOutstandingUnits;
    this.marketCapScaled = marketCapScaled;
    this.scaledCurrentRemainingLossMinorUnits = scaledCurrentRemainingLossMinorUnits;
    this.scaledOneDayIncomeLossMinorUnits = scaledOneDayIncomeLossMinorUnits;
    this.scaledSixtyDayIncomeLossMinorUnits = scaledSixtyDayIncomeLossMinorUnits;
    this.scaledOneHundredTwentyDayIncomeLossMinorUnits =
        scaledOneHundredTwentyDayIncomeLossMinorUnits;
    this.scaledPermanentDamageMinorUnits = scaledPermanentDamageMinorUnits;
    this.scaledRestartCostMinorUnits = scaledRestartCostMinorUnits;
    this.quarterlyBars =
        Collections.unmodifiableList(
            new ArrayList<QuarterBarV1>(Objects.requireNonNull(quarterlyBars, "quarterlyBars")));
  }

  public MetricV1 income() {
    return income;
  }

  public MetricV1 upkeep() {
    return upkeep;
  }

  public OptionalLong operatingResultMinorUnits() {
    return optional(operatingResultMinorUnits);
  }

  public OptionalLong marketCapMinorUnits() {
    return optional(marketCapMinorUnits);
  }

  public OptionalLong assetBaseMinorUnits() {
    return optional(assetBaseMinorUnits);
  }

  public OptionalLong sharesOutstandingUnits() {
    return optional(sharesOutstandingUnits);
  }

  public boolean marketCapScaled() {
    return marketCapScaled;
  }

  public OptionalLong scaledCurrentRemainingLossMinorUnits() {
    return optional(scaledCurrentRemainingLossMinorUnits);
  }

  public OptionalLong scaledOneDayIncomeLossMinorUnits() {
    return optional(scaledOneDayIncomeLossMinorUnits);
  }

  public OptionalLong scaledSixtyDayIncomeLossMinorUnits() {
    return optional(scaledSixtyDayIncomeLossMinorUnits);
  }

  public OptionalLong scaledOneHundredTwentyDayIncomeLossMinorUnits() {
    return optional(scaledOneHundredTwentyDayIncomeLossMinorUnits);
  }

  public OptionalLong scaledPermanentDamageMinorUnits() {
    return optional(scaledPermanentDamageMinorUnits);
  }

  public OptionalLong scaledRestartCostMinorUnits() {
    return optional(scaledRestartCostMinorUnits);
  }

  /** 返回按季度升序排列的最多八条最近季度事实；界面绘图取最近四条，报告比较使用更早周期。 */
  public List<QuarterBarV1> quarterlyBars() {
    return quarterlyBars;
  }

  private static OptionalLong optional(Long value) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }
}
