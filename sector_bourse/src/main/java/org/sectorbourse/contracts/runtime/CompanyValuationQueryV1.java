/*
 * 职责：承载 Rust 公司财务投影与估值只读查询的全部原始输入，不计算财务、参考价或缺口。
 * 边界：只复制经营、停产、冻结股本和当前价字段并做范围校验，不读取游戏或持久化状态。
 * 失败语义：空身份、非正股本/价格、无序市值范围或无效覆盖计数均拒绝构造。
 */
package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 一次公司财务投影与估值读取的原始输入。 */
public final class CompanyValuationQueryV1 {
  /** 带覆盖计数的单个经济指标输入。 */
  public static final class MetricV1 {
    private final long knownSumMinorUnits;
    private final int sourceCount;
    private final int presentSourceCount;

    /**
     * 创建经范围校验的指标输入。
     *
     * @param knownSumMinorUnits 已知来源的规范合计
     * @param sourceCount 来源总数
     * @param presentSourceCount 实际提供指标值的来源数
     */
    public MetricV1(long knownSumMinorUnits, int sourceCount, int presentSourceCount) {
      if (sourceCount < 0 || presentSourceCount < 0 || presentSourceCount > sourceCount) {
        throw new IllegalArgumentException("metric source counts are invalid");
      }
      this.knownSumMinorUnits = knownSumMinorUnits;
      this.sourceCount = sourceCount;
      this.presentSourceCount = presentSourceCount;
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
  }

  /** 单个公开信号的原始压力与来源权重输入。 */
  public static final class SignalV1 {
    private final String sourceId;
    private final long sourceDay;
    private final int expiresAfterDays;
    private final long pressureDeltaBpsRaw;
    private final long sourceWeightPpm;

    /** 创建经公开信号范围校验的原始输入。 */
    public SignalV1(
        String sourceId,
        long sourceDay,
        int expiresAfterDays,
        long pressureDeltaBpsRaw,
        long sourceWeightPpm) {
      this.sourceId = requireText(sourceId, "sourceId");
      if (sourceDay < 0L) {
        throw new IllegalArgumentException("sourceDay must be non-negative");
      }
      if (expiresAfterDays < 0 || expiresAfterDays > 30) {
        throw new IllegalArgumentException("expiresAfterDays must be between zero and 30");
      }
      if (pressureDeltaBpsRaw < -100_000_000L || pressureDeltaBpsRaw > 100_000_000L) {
        throw new IllegalArgumentException("pressureDeltaBpsRaw is out of range");
      }
      if (sourceWeightPpm < 0L || sourceWeightPpm > 1_000_000L) {
        throw new IllegalArgumentException("sourceWeightPpm is out of range");
      }
      this.sourceDay = sourceDay;
      this.expiresAfterDays = expiresAfterDays;
      this.pressureDeltaBpsRaw = pressureDeltaBpsRaw;
      this.sourceWeightPpm = sourceWeightPpm;
    }

    /** 从公开信号复制原始压力、来源权重和有效期字段。 */
    public static SignalV1 from(PublicMarketSignalV1 signal) {
      Objects.requireNonNull(signal, "signal");
      return new SignalV1(
          signal.sourceId(),
          signal.sourceDay(),
          signal.expiresAfterDays(),
          signal.pressureDeltaBps().minorUnits(),
          signal.sourceWeightPpm().ppm());
    }

    public String sourceId() {
      return sourceId;
    }

    public long sourceDay() {
      return sourceDay;
    }

    public int expiresAfterDays() {
      return expiresAfterDays;
    }

    public long pressureDeltaBpsRaw() {
      return pressureDeltaBpsRaw;
    }

    public long sourceWeightPpm() {
      return sourceWeightPpm;
    }
  }

  /** 停产暴露原始投影的不可变拷贝。 */
  public static final class DisruptionV1 {
    private final boolean fullyComplete;
    private final Long knownTotalExposureMinorUnits;
    private final Long knownCurrentRemainingLossMinorUnits;
    private final Long knownOneDayIncomeLossMinorUnits;
    private final Long knownSixtyDayIncomeLossMinorUnits;
    private final Long knownOneHundredTwentyDayIncomeLossMinorUnits;
    private final Long knownPermanentDamageMinorUnits;
    private final Long knownRestartCostMinorUnits;

    private DisruptionV1(
        boolean fullyComplete,
        Long knownTotalExposureMinorUnits,
        Long knownCurrentRemainingLossMinorUnits,
        Long knownOneDayIncomeLossMinorUnits,
        Long knownSixtyDayIncomeLossMinorUnits,
        Long knownOneHundredTwentyDayIncomeLossMinorUnits,
        Long knownPermanentDamageMinorUnits,
        Long knownRestartCostMinorUnits) {
      requireOptionalNonNegative(knownTotalExposureMinorUnits, "knownTotalExposureMinorUnits");
      requireOptionalNonNegative(
          knownCurrentRemainingLossMinorUnits, "knownCurrentRemainingLossMinorUnits");
      requireOptionalNonNegative(
          knownOneDayIncomeLossMinorUnits, "knownOneDayIncomeLossMinorUnits");
      requireOptionalNonNegative(
          knownSixtyDayIncomeLossMinorUnits, "knownSixtyDayIncomeLossMinorUnits");
      requireOptionalNonNegative(
          knownOneHundredTwentyDayIncomeLossMinorUnits,
          "knownOneHundredTwentyDayIncomeLossMinorUnits");
      requireOptionalNonNegative(knownPermanentDamageMinorUnits, "knownPermanentDamageMinorUnits");
      requireOptionalNonNegative(knownRestartCostMinorUnits, "knownRestartCostMinorUnits");
      this.fullyComplete = fullyComplete;
      this.knownTotalExposureMinorUnits = knownTotalExposureMinorUnits;
      this.knownCurrentRemainingLossMinorUnits = knownCurrentRemainingLossMinorUnits;
      this.knownOneDayIncomeLossMinorUnits = knownOneDayIncomeLossMinorUnits;
      this.knownSixtyDayIncomeLossMinorUnits = knownSixtyDayIncomeLossMinorUnits;
      this.knownOneHundredTwentyDayIncomeLossMinorUnits =
          knownOneHundredTwentyDayIncomeLossMinorUnits;
      this.knownPermanentDamageMinorUnits = knownPermanentDamageMinorUnits;
      this.knownRestartCostMinorUnits = knownRestartCostMinorUnits;
    }

    /** 返回没有任何停产暴露的原始输入。 */
    public static DisruptionV1 empty() {
      return new DisruptionV1(false, null, null, null, null, null, null, null);
    }

    /** 从已提交停产投影复制全部原始字段。 */
    public static DisruptionV1 from(IndustryDisruptionProjectionV1 disruption) {
      Objects.requireNonNull(disruption, "disruption");
      return new DisruptionV1(
          disruption.fullyComplete(),
          nullable(disruption.knownTotalExposureMinorUnits()),
          nullable(disruption.knownCurrentRemainingLossMinorUnits()),
          nullable(disruption.knownOneDayIncomeLossMinorUnits()),
          nullable(disruption.knownSixtyDayIncomeLossMinorUnits()),
          nullable(disruption.knownOneHundredTwentyDayIncomeLossMinorUnits()),
          nullable(disruption.knownPermanentDamageMinorUnits()),
          nullable(disruption.knownRestartCostMinorUnits()));
    }

    public boolean fullyComplete() {
      return fullyComplete;
    }

    public OptionalLong knownTotalExposureMinorUnits() {
      return optional(knownTotalExposureMinorUnits);
    }

    public OptionalLong knownCurrentRemainingLossMinorUnits() {
      return optional(knownCurrentRemainingLossMinorUnits);
    }

    public OptionalLong knownOneDayIncomeLossMinorUnits() {
      return optional(knownOneDayIncomeLossMinorUnits);
    }

    public OptionalLong knownSixtyDayIncomeLossMinorUnits() {
      return optional(knownSixtyDayIncomeLossMinorUnits);
    }

    public OptionalLong knownOneHundredTwentyDayIncomeLossMinorUnits() {
      return optional(knownOneHundredTwentyDayIncomeLossMinorUnits);
    }

    public OptionalLong knownPermanentDamageMinorUnits() {
      return optional(knownPermanentDamageMinorUnits);
    }

    public OptionalLong knownRestartCostMinorUnits() {
      return optional(knownRestartCostMinorUnits);
    }
  }

  private final String instrumentId;
  private final EconomySectorRoleV1 role;
  private final MetricV1 income;
  private final MetricV1 upkeep;
  private final long sharesOutstandingUnits;
  private final long minimumMarketCapCredits;
  private final long maximumMarketCapCredits;
  private final Price tickSize;
  private final Price currentPrice;
  private final DisruptionV1 disruption;
  private final long gameDay;
  private final List<SignalV1> signals;

  /** 从既有公司经营投影和停产投影复制一次估值查询输入。 */
  public CompanyValuationQueryV1(
      EconomyCompanyProjectionV1 projection,
      IndustryDisruptionProjectionV1 disruption,
      long gameDay,
      List<PublicMarketSignalV1> signals,
      long sharesOutstandingUnits,
      long minimumMarketCapCredits,
      long maximumMarketCapCredits,
      Price tickSize,
      Price currentPrice) {
    this(
        projectionInstrumentId(projection),
        projectionRole(projection),
        projectionMetric(projection, true),
        projectionMetric(projection, false),
        gameDay,
        copySignals(signals),
        sharesOutstandingUnits,
        minimumMarketCapCredits,
        maximumMarketCapCredits,
        tickSize,
        currentPrice,
        DisruptionV1.from(disruption));
  }

  /** 使用显式原始字段创建估值查询输入。 */
  public CompanyValuationQueryV1(
      String instrumentId,
      EconomySectorRoleV1 role,
      MetricV1 income,
      MetricV1 upkeep,
      long gameDay,
      List<SignalV1> signals,
      long sharesOutstandingUnits,
      long minimumMarketCapCredits,
      long maximumMarketCapCredits,
      Price tickSize,
      Price currentPrice,
      DisruptionV1 disruption) {
    this.instrumentId = requireText(instrumentId, "instrumentId");
    this.role = Objects.requireNonNull(role, "role");
    this.income = Objects.requireNonNull(income, "income");
    this.upkeep = Objects.requireNonNull(upkeep, "upkeep");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.signals = copySignalValues(signals);
    if (sharesOutstandingUnits <= 0L) {
      throw new IllegalArgumentException("sharesOutstandingUnits must be positive");
    }
    if (minimumMarketCapCredits <= 0L || maximumMarketCapCredits < minimumMarketCapCredits) {
      throw new IllegalArgumentException("market-cap policy range is invalid");
    }
    this.sharesOutstandingUnits = sharesOutstandingUnits;
    this.minimumMarketCapCredits = minimumMarketCapCredits;
    this.maximumMarketCapCredits = maximumMarketCapCredits;
    this.tickSize = Objects.requireNonNull(tickSize, "tickSize");
    this.currentPrice = Objects.requireNonNull(currentPrice, "currentPrice");
    this.disruption = Objects.requireNonNull(disruption, "disruption");
  }

  public String instrumentId() {
    return instrumentId;
  }

  public EconomySectorRoleV1 role() {
    return role;
  }

  public MetricV1 income() {
    return income;
  }

  public MetricV1 upkeep() {
    return upkeep;
  }

  public long sharesOutstandingUnits() {
    return sharesOutstandingUnits;
  }

  public long minimumMarketCapCredits() {
    return minimumMarketCapCredits;
  }

  public long maximumMarketCapCredits() {
    return maximumMarketCapCredits;
  }

  public Price tickSize() {
    return tickSize;
  }

  public Price currentPrice() {
    return currentPrice;
  }

  public DisruptionV1 disruption() {
    return disruption;
  }

  public long gameDay() {
    return gameDay;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The list is copied and wrapped with Collections.unmodifiableList; SignalV1 is immutable.")
  public List<SignalV1> signals() {
    return signals;
  }

  private static MetricV1 copyMetric(EconomyMetricAggregateV1 metric) {
    Objects.requireNonNull(metric, "metric");
    return new MetricV1(
        metric.knownSumMinorUnits(), metric.sourceCount(), metric.presentSourceCount());
  }

  private static List<SignalV1> copySignals(List<PublicMarketSignalV1> signals) {
    Objects.requireNonNull(signals, "signals");
    List<SignalV1> copied = new ArrayList<SignalV1>(signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      copied.add(SignalV1.from(signal));
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<SignalV1> copySignalValues(List<SignalV1> signals) {
    Objects.requireNonNull(signals, "signals");
    List<SignalV1> copied = new ArrayList<SignalV1>(signals.size());
    for (SignalV1 signal : signals) {
      copied.add(Objects.requireNonNull(signal, "signal"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static String projectionInstrumentId(EconomyCompanyProjectionV1 projection) {
    Objects.requireNonNull(projection, "projection");
    return projection.instrument().instrumentSpec().instrumentId();
  }

  private static EconomySectorRoleV1 projectionRole(EconomyCompanyProjectionV1 projection) {
    Objects.requireNonNull(projection, "projection");
    return projection.role();
  }

  private static MetricV1 projectionMetric(EconomyCompanyProjectionV1 projection, boolean income) {
    Objects.requireNonNull(projection, "projection");
    return copyMetric(income ? projection.income() : projection.upkeep());
  }

  private static Long nullable(OptionalLong value) {
    Objects.requireNonNull(value, "value");
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static OptionalLong optional(Long value) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }

  private static void requireOptionalNonNegative(Long value, String field) {
    if (value != null && value.longValue() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
  }

  private static String requireText(String value, String field) {
    Objects.requireNonNull(value, field);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return value;
  }
}
