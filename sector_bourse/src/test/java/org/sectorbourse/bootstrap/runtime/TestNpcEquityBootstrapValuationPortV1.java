/*
 * 职责：为 Java 规划器与配置测试提供独立于生产路径的确定性估值 oracle。
 * 边界：只位于测试源码集；生产实现必须通过 Starsector 适配器调用 Rust ABI59/60。
 */
package org.sectorbourse.bootstrap.runtime;

import java.math.BigInteger;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;

/** 仅测试使用的旧政策奇偶 oracle。 */
public final class TestNpcEquityBootstrapValuationPortV1
    implements NpcEquityBootstrapValuationPortV1 {
  public static final String POLICY_VERSION = "npc-equity-market-cap-anchor-v4";
  public static final long DEFAULT_MINIMUM_MARKET_CAP_CREDITS = 6_300_000_000L;
  public static final long DEFAULT_MAXIMUM_MARKET_CAP_CREDITS = 20_000_000_000L;
  private static final String REPRICING_POLICY_VERSION = "industry-disruption-repricing-v1";
  private static final long CURVE_SCALE_CREDITS = 3_600_000L;
  private static final long MONTHS_PER_YEAR = 12L;
  private static final long SURPLUS_EMPHASIS = 2L;
  private static final long MINIMUM_COVERAGE_FACTOR_PPM = 850_000L;
  private static final long COVERAGE_FACTOR_RANGE_PPM = 150_000L;

  private final PolicyV1 policy;

  /** 创建默认范围 oracle。 */
  public TestNpcEquityBootstrapValuationPortV1() {
    this(DEFAULT_MINIMUM_MARKET_CAP_CREDITS, DEFAULT_MAXIMUM_MARKET_CAP_CREDITS);
  }

  /** 使用显式范围创建 oracle。 */
  public TestNpcEquityBootstrapValuationPortV1(long minimum, long maximum) {
    if (minimum <= 0L || maximum < minimum) {
      throw new IllegalArgumentException("market-cap range must be positive and ordered");
    }
    String evidence =
        "PRODUCTIVE=900000|PROCESSING=1000000|MANUFACTURING=1100000|LOGISTICS=1050000"
            + "|SERVICES=950000|DEFENSE=1200000|GOVERNANCE=850000|SOCIAL=800000"
            + "|CAPITAL_PROJECT=1300000|RESEARCH=1250000|FINANCE=1150000"
            + "|UNCLASSIFIED=1000000";
    String hash =
        SessionRuntimeDigest.sha256(
            "SECTOR_BOURSE_NPC_EQUITY_BOOTSTRAP_VALUATION_POLICY_V1",
            POLICY_VERSION,
            Long.toString(minimum),
            Long.toString(maximum),
            Long.toString(CURVE_SCALE_CREDITS),
            evidence);
    this.policy = new PolicyV1(POLICY_VERSION, minimum, maximum, hash);
  }

  @Override
  public PolicyV1 policy() {
    return policy;
  }

  @Override
  public EvaluationV1 evaluate(
      EconomyCompanyProjectionV1 projection,
      IndustryDisruptionProjectionV1 disruption,
      long sharesOutstandingUnits,
      boolean candidateMarkAvailable) {
    Objects.requireNonNull(projection, "projection");
    OptionalLong marketCap = marketCapCredits(projection);
    if (!marketCap.isPresent()) {
      return new EvaluationV1(
          policy.policyVersion(),
          policy.policyHash(),
          OptionalLong.empty(),
          OptionalLong.empty(),
          Optional.empty(),
          OptionalLong.empty(),
          false,
          false,
          Optional.empty());
    }
    Repricing repricing = reprice(marketCap.getAsLong(), disruption);
    Optional<Price> reference =
        candidateMarkAvailable
            ? referencePrice(
                repricing.adjusted,
                sharesOutstandingUnits,
                projection.instrument().instrumentSpec().tickSize())
            : Optional.empty();
    return new EvaluationV1(
        policy.policyVersion(),
        policy.policyHash(),
        marketCap,
        OptionalLong.of(repricing.adjusted),
        repricing.applied ? Optional.of(REPRICING_POLICY_VERSION) : Optional.empty(),
        repricing.deduction,
        repricing.applied,
        repricing.floored,
        reference);
  }

  private OptionalLong marketCapCredits(EconomyCompanyProjectionV1 projection) {
    OptionalLong annualRevenue = annualized(projection.income());
    if (!annualRevenue.isPresent() || annualRevenue.getAsLong() <= 0L) {
      return OptionalLong.empty();
    }
    long economicMass = annualRevenue.getAsLong();
    OptionalLong annualSurplus =
        annualizedPositiveDifference(projection.income(), projection.upkeep());
    if (annualSurplus.isPresent() && annualSurplus.getAsLong() > 0L) {
      economicMass =
          saturatingAdd(
              economicMass, saturatingMultiply(annualSurplus.getAsLong(), SURPLUS_EMPHASIS));
    }
    long roleMultiplier = roleMultiplier(projection.role());
    BigInteger adjustedMinor =
        BigInteger.valueOf(economicMass)
            .multiply(BigInteger.valueOf(roleMultiplier))
            .divide(BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR));
    long wholeCredits = ceilingDivide(adjustedMinor, BigInteger.valueOf(Price.SCALE));
    if (wholeCredits <= 0L) {
      return OptionalLong.empty();
    }
    double curve =
        StrictMath.sqrt((double) wholeCredits)
            * (double) CURVE_SCALE_CREDITS
            * coverageFactor(projection.income(), projection.upkeep());
    long modeled = saturatedDoubleToLong(curve);
    long bounded =
        Math.max(
            policy.minimumMarketCapCredits(),
            Math.min(
                policy.maximumMarketCapCredits(),
                saturatingAdd(policy.minimumMarketCapCredits(), modeled)));
    return OptionalLong.of(bounded);
  }

  private Optional<Price> referencePrice(long marketCap, long shares, Price tickSize) {
    if (marketCap <= 0L || shares <= 0L) {
      throw new IllegalArgumentException("market cap and shares must be positive");
    }
    BigInteger numerator = BigInteger.valueOf(marketCap).multiply(BigInteger.valueOf(Price.SCALE));
    long raw = roundedDivide(numerator, BigInteger.valueOf(shares));
    long tick = tickSize.raw();
    long quantized = roundedDivide(BigInteger.valueOf(raw), BigInteger.valueOf(tick)) * tick;
    return quantized <= 0L || quantized > Price.MAX_RAW
        ? Optional.empty()
        : Optional.of(Price.ofRaw(quantized));
  }

  private static Repricing reprice(long baseMarketCap, IndustryDisruptionProjectionV1 disruption) {
    if (baseMarketCap <= 0L) {
      throw new IllegalArgumentException("baseMarketCapCredits must be positive");
    }
    if (disruption == null
        || !disruption.fullyComplete()
        || !disruption.knownTotalExposureMinorUnits().isPresent()
        || disruption.knownTotalExposureMinorUnits().getAsLong() <= 0L) {
      return new Repricing(baseMarketCap, OptionalLong.empty(), false, false);
    }
    BigInteger whole =
        BigInteger.valueOf(disruption.knownTotalExposureMinorUnits().getAsLong())
            .add(BigInteger.valueOf(Price.SCALE - 1L))
            .divide(BigInteger.valueOf(Price.SCALE));
    long maximumDeduction = baseMarketCap - 1L;
    boolean floored = whole.compareTo(BigInteger.valueOf(maximumDeduction)) > 0;
    long deduction = floored ? maximumDeduction : whole.longValueExact();
    return new Repricing(baseMarketCap - deduction, OptionalLong.of(deduction), true, floored);
  }

  private static long roleMultiplier(EconomySectorRoleV1 role) {
    switch (role) {
      case PRODUCTIVE:
        return 900_000L;
      case PROCESSING:
        return 1_000_000L;
      case MANUFACTURING:
        return 1_100_000L;
      case LOGISTICS:
        return 1_050_000L;
      case SERVICES:
        return 950_000L;
      case DEFENSE:
        return 1_200_000L;
      case GOVERNANCE:
        return 850_000L;
      case SOCIAL:
        return 800_000L;
      case CAPITAL_PROJECT:
        return 1_300_000L;
      case RESEARCH:
        return 1_250_000L;
      case FINANCE:
        return 1_150_000L;
      case UNCLASSIFIED:
        return 1_000_000L;
      default:
        throw new IllegalArgumentException("unsupported role");
    }
  }

  private static OptionalLong annualized(EconomyMetricAggregateV1 metric) {
    OptionalLong adjusted = coverageAdjusted(metric);
    if (!adjusted.isPresent()) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(saturatingMultiply(adjusted.getAsLong(), MONTHS_PER_YEAR));
  }

  private static OptionalLong annualizedPositiveDifference(
      EconomyMetricAggregateV1 income, EconomyMetricAggregateV1 upkeep) {
    OptionalLong adjustedIncome = coverageAdjusted(income);
    OptionalLong adjustedUpkeep = coverageAdjusted(upkeep);
    if (!adjustedIncome.isPresent() || !adjustedUpkeep.isPresent()) {
      return OptionalLong.empty();
    }
    long monthly = Math.max(0L, adjustedIncome.getAsLong() - adjustedUpkeep.getAsLong());
    return OptionalLong.of(saturatingMultiply(monthly, MONTHS_PER_YEAR));
  }

  private static OptionalLong coverageAdjusted(EconomyMetricAggregateV1 metric) {
    if (metric.sourceCount() <= 0 || metric.presentSourceCount() <= 0) {
      return OptionalLong.empty();
    }
    if (metric.knownSumMinorUnits() <= 0L) {
      return OptionalLong.of(0L);
    }
    BigInteger numerator =
        BigInteger.valueOf(metric.knownSumMinorUnits())
            .multiply(BigInteger.valueOf(metric.sourceCount()));
    return OptionalLong.of(
        roundedDivide(numerator, BigInteger.valueOf(metric.presentSourceCount())));
  }

  private static double coverageFactor(
      EconomyMetricAggregateV1 income, EconomyMetricAggregateV1 upkeep) {
    long incomeCoverage = coveragePpm(income);
    long coverage =
        upkeep.presentSourceCount() > 0
            ? Math.min(incomeCoverage, coveragePpm(upkeep))
            : incomeCoverage;
    return (double)
            (MINIMUM_COVERAGE_FACTOR_PPM
                + (COVERAGE_FACTOR_RANGE_PPM * coverage) / RatePpm.RATIO_DENOMINATOR)
        / (double) RatePpm.RATIO_DENOMINATOR;
  }

  private static long coveragePpm(EconomyMetricAggregateV1 metric) {
    if (metric.sourceCount() <= 0L) {
      return 0L;
    }
    return Math.min(
        RatePpm.RATIO_DENOMINATOR,
        (metric.presentSourceCount() * RatePpm.RATIO_DENOMINATOR) / metric.sourceCount());
  }

  private static long ceilingDivide(BigInteger numerator, BigInteger denominator) {
    BigInteger[] values = numerator.divideAndRemainder(denominator);
    return saturatedLong(values[1].signum() == 0 ? values[0] : values[0].add(BigInteger.ONE));
  }

  private static long roundedDivide(BigInteger numerator, BigInteger denominator) {
    BigInteger[] values = numerator.divideAndRemainder(denominator);
    BigInteger quotient = values[0];
    if (values[1].multiply(BigInteger.valueOf(2L)).compareTo(denominator) >= 0) {
      quotient = quotient.add(BigInteger.ONE);
    }
    return saturatedLong(quotient);
  }

  private static long saturatedLong(BigInteger value) {
    return value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0
        ? Long.MAX_VALUE
        : value.longValueExact();
  }

  private static long saturatingAdd(long left, long right) {
    try {
      return Math.addExact(left, right);
    } catch (ArithmeticException failure) {
      return Long.MAX_VALUE;
    }
  }

  private static long saturatingMultiply(long value, long multiplier) {
    try {
      return Math.multiplyExact(value, multiplier);
    } catch (ArithmeticException failure) {
      return Long.MAX_VALUE;
    }
  }

  private static long saturatedDoubleToLong(double value) {
    if (!Double.isFinite(value) || value >= (double) Long.MAX_VALUE) {
      return Long.MAX_VALUE;
    }
    return Math.max(0L, Math.round(value));
  }

  private static final class Repricing {
    private final long adjusted;
    private final OptionalLong deduction;
    private final boolean applied;
    private final boolean floored;

    private Repricing(long adjusted, OptionalLong deduction, boolean applied, boolean floored) {
      this.adjusted = adjusted;
      this.deduction = deduction;
      this.applied = applied;
      this.floored = floored;
    }
  }
}
