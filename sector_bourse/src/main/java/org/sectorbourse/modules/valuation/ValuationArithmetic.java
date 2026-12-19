/*
 * 职责：用于定点评估的包私有检查宽整数算法。
 * 边界：保持契约内依赖、确定性输出和不可变边界，不访问 UI、游戏 API 或外部持久化。
 */
package org.sectorbourse.modules.valuation;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.valuation.FairValueRangeV1;
import org.sectorbourse.contracts.valuation.ValuationMethodKindV1;

/** 用于定点评估的包私有检查宽整数算法。 */
final class ValuationArithmetic {
  private static final BigInteger DENOMINATOR = BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR);
  private static final BigInteger TWO = BigInteger.valueOf(2L);

  private ValuationArithmetic() {}

  static OptionalLong checkedDifference(long left, long right) {
    try {
      return OptionalLong.of(Math.subtractExact(left, right));
    } catch (ArithmeticException exception) {
      return OptionalLong.empty();
    }
  }

  /**
   * 按已提供来源覆盖率估计完整聚合值。
   *
   * <p>部分覆盖不能被当作零，也不能把已知总和冒充完整总和。若有 4 个来源、其中 3 个提供合计 300，则覆盖率估算为 400；调用方仍必须保留 PARTIAL_COVERAGE
   * 原因并降低置信度。
   */
  static OptionalLong coverageAdjustedSum(EconomyMetricAggregateV1 metric) {
    if (metric.sourceCount() <= 0 || metric.presentSourceCount() <= 0) {
      return OptionalLong.empty();
    }
    if (metric.complete()) {
      return OptionalLong.of(metric.knownSumMinorUnits());
    }
    BigInteger numerator =
        BigInteger.valueOf(metric.knownSumMinorUnits())
            .multiply(BigInteger.valueOf(metric.sourceCount()));
    BigInteger denominator = BigInteger.valueOf(metric.presentSourceCount());
    BigInteger[] quotientAndRemainder = numerator.divideAndRemainder(denominator);
    BigInteger rounded = quotientAndRemainder[0];
    if (quotientAndRemainder[1].abs().multiply(TWO).compareTo(denominator) >= 0) {
      rounded = rounded.add(BigInteger.valueOf(numerator.signum()));
    }
    try {
      return OptionalLong.of(rounded.longValueExact());
    } catch (ArithmeticException overflow) {
      return OptionalLong.empty();
    }
  }

  static Optional<ComponentValue> capitalize(
      long amountMinorUnits,
      int annualizationPeriods,
      RatePpm multiple,
      RatePpm rangeHalfWidth,
      long sharesOutstanding,
      Price tickSize,
      ValuationMethodKindV1 kind,
      RatePpm configuredWeight) {
    if (amountMinorUnits <= 0L || annualizationPeriods <= 0 || sharesOutstanding <= 0L) {
      return Optional.empty();
    }
    BigInteger centralNumerator =
        BigInteger.valueOf(amountMinorUnits)
            .multiply(BigInteger.valueOf(annualizationPeriods))
            .multiply(BigInteger.valueOf(multiple.ppm()));
    BigInteger centralDenominator = DENOMINATOR.multiply(BigInteger.valueOf(sharesOutstanding));
    Optional<Price> base = toPrice(centralNumerator, centralDenominator, tickSize);
    Optional<Price> low =
        toPrice(
            centralNumerator.multiply(
                BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR - rangeHalfWidth.ppm())),
            centralDenominator.multiply(DENOMINATOR),
            tickSize);
    Optional<Price> high =
        toPrice(
            centralNumerator.multiply(
                BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR + rangeHalfWidth.ppm())),
            centralDenominator.multiply(DENOMINATOR),
            tickSize);
    if (!base.isPresent() || !low.isPresent() || !high.isPresent()) {
      return Optional.empty();
    }
    Price checkedLow = Price.ofRaw(Math.min(low.get().raw(), base.get().raw()));
    Price checkedBase =
        Price.ofRaw(Math.max(checkedLow.raw(), Math.min(base.get().raw(), high.get().raw())));
    Price checkedHigh = Price.ofRaw(Math.max(checkedBase.raw(), high.get().raw()));
    return Optional.of(
        new ComponentValue(
            kind,
            configuredWeight,
            multiple,
            new FairValueRangeV1(checkedLow, checkedBase, checkedHigh)));
  }

  static long[] normalizeWeights(List<ComponentValue> components) {
    long total = 0L;
    for (ComponentValue component : components) {
      total += component.configuredWeight().ppm();
    }
    if (total <= 0L) {
      throw new IllegalArgumentException("included valuation weights must be positive");
    }
    long[] normalized = new long[components.size()];
    long allocated = 0L;
    for (int index = 0; index < components.size(); index++) {
      if (index == components.size() - 1) {
        normalized[index] = RatePpm.RATIO_DENOMINATOR - allocated;
      } else {
        long weight = components.get(index).configuredWeight().ppm();
        normalized[index] =
            BigInteger.valueOf(weight)
                .multiply(DENOMINATOR)
                .divide(BigInteger.valueOf(total))
                .longValueExact();
        allocated += normalized[index];
      }
    }
    return normalized;
  }

  static Optional<FairValueRangeV1> weightedRange(
      List<ComponentValue> components, long[] normalizedWeights, Price tickSize) {
    if (components.isEmpty() || components.size() != normalizedWeights.length) {
      return Optional.empty();
    }
    BigInteger low = BigInteger.ZERO;
    BigInteger base = BigInteger.ZERO;
    BigInteger high = BigInteger.ZERO;
    for (int index = 0; index < components.size(); index++) {
      FairValueRangeV1 range = components.get(index).valueRange();
      BigInteger weight = BigInteger.valueOf(normalizedWeights[index]);
      low = low.add(BigInteger.valueOf(range.low().raw()).multiply(weight));
      base = base.add(BigInteger.valueOf(range.base().raw()).multiply(weight));
      high = high.add(BigInteger.valueOf(range.high().raw()).multiply(weight));
    }
    Optional<Price> checkedLow = toPrice(low, DENOMINATOR, tickSize);
    Optional<Price> checkedBase = toPrice(base, DENOMINATOR, tickSize);
    Optional<Price> checkedHigh = toPrice(high, DENOMINATOR, tickSize);
    if (!checkedLow.isPresent() || !checkedBase.isPresent() || !checkedHigh.isPresent()) {
      return Optional.empty();
    }
    Price lowPrice = Price.ofRaw(Math.min(checkedLow.get().raw(), checkedBase.get().raw()));
    Price basePrice =
        Price.ofRaw(
            Math.max(lowPrice.raw(), Math.min(checkedBase.get().raw(), checkedHigh.get().raw())));
    Price highPrice = Price.ofRaw(Math.max(basePrice.raw(), checkedHigh.get().raw()));
    return Optional.of(new FairValueRangeV1(lowPrice, basePrice, highPrice));
  }

  static long scaledConfidence(RatePpm base, long availableWeight, long totalWeight) {
    if (base.ppm() <= 0L || availableWeight <= 0L || totalWeight <= 0L) {
      return 0L;
    }
    BigInteger numerator =
        BigInteger.valueOf(base.ppm()).multiply(BigInteger.valueOf(availableWeight));
    return numerator.divide(BigInteger.valueOf(totalWeight)).longValueExact();
  }

  static long subtractPenalties(long confidence, long... penalties) {
    long remaining = confidence;
    for (long penalty : penalties) {
      remaining = Math.max(0L, remaining - penalty);
    }
    return Math.min(RatePpm.UNIT_INTERVAL_MAX_PPM, remaining);
  }

  private static Optional<Price> toPrice(
      BigInteger numerator, BigInteger denominator, Price tickSize) {
    if (numerator.signum() < 0 || denominator.signum() <= 0) {
      return Optional.empty();
    }
    BigInteger[] quotientAndRemainder = numerator.divideAndRemainder(denominator);
    BigInteger raw = quotientAndRemainder[0];
    if (quotientAndRemainder[1].multiply(TWO).compareTo(denominator) >= 0) {
      raw = raw.add(BigInteger.ONE);
    }
    long tick = tickSize.raw();
    BigInteger[] ticks = raw.divideAndRemainder(BigInteger.valueOf(tick));
    BigInteger quantizedTicks = ticks[0];
    if (ticks[1].multiply(TWO).compareTo(BigInteger.valueOf(tick)) >= 0) {
      quantizedTicks = quantizedTicks.add(BigInteger.ONE);
    }
    if (quantizedTicks.signum() <= 0) {
      quantizedTicks = BigInteger.ONE;
    }
    BigInteger maximumTicks = BigInteger.valueOf(Price.MAX_RAW).divide(BigInteger.valueOf(tick));
    if (quantizedTicks.compareTo(maximumTicks) > 0) {
      return Optional.empty();
    }
    return Optional.of(
        Price.ofRaw(quantizedTicks.multiply(BigInteger.valueOf(tick)).longValueExact()));
  }

  /** 在分配归一化权重之前包含一个组件。 */
  static final class ComponentValue {
    private final ValuationMethodKindV1 kind;
    private final RatePpm configuredWeight;
    private final RatePpm appliedMultiple;
    private final FairValueRangeV1 valueRange;

    private ComponentValue(
        ValuationMethodKindV1 kind,
        RatePpm configuredWeight,
        RatePpm appliedMultiple,
        FairValueRangeV1 valueRange) {
      this.kind = kind;
      this.configuredWeight = configuredWeight;
      this.appliedMultiple = appliedMultiple;
      this.valueRange = valueRange;
    }

    ValuationMethodKindV1 kind() {
      return kind;
    }

    RatePpm configuredWeight() {
      return configuredWeight;
    }

    RatePpm appliedMultiple() {
      return appliedMultiple;
    }

    FairValueRangeV1 valueRange() {
      return valueRange;
    }
  }
}
