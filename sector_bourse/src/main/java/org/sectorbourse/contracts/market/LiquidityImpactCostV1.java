/*
 * 职责：计算订单相对每日流动性池的累计冲击和本次成交平均冲击。
 * 边界：只处理数量、当前压力、方向和正价格；不读写订单、账户或市场运行状态。
 * 不变量：累计冲击使用自然饱和曲线，单日流动性耗尽时约为振幅的二分之一。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.contracts.market;

import java.math.BigInteger;
import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderSide;

/** 大额订单会自然恶化成交价、小额订单接近即时价格的成本模型。 */
public final class LiquidityImpactCostV1 {
  /** 模型身份。 */
  public static final String MODEL_ID = "liquidity-impact-v2";

  /** 累计冲击曲线的自然振幅，单位基点。 */
  public static final RateBps CURVE_AMPLITUDE = RateBps.ofBps(800L);

  private static final BigInteger PPM_DENOMINATOR = BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR);
  private static final BigInteger BPS_DENOMINATOR = BigInteger.valueOf(RateBps.RATIO_DENOMINATOR);

  private LiquidityImpactCostV1() {}

  /** 返回包含本次成交后的累计带符号库存压力。 */
  public static RateBps pressureAfterFill(
      RateBps currentPressureBps, long quantityUnits, long baseVolumeUnits, OrderSide side) {
    return pressureAfterFill(
        currentPressureBps, quantityUnits, baseVolumeUnits, side, CURVE_AMPLITUDE);
  }

  /** 使用市场快照携带的冲击振幅计算本次成交后的累计库存压力。 */
  public static RateBps pressureAfterFill(
      RateBps currentPressureBps,
      long quantityUnits,
      long baseVolumeUnits,
      OrderSide side,
      RateBps amplitudeBps) {
    Objects.requireNonNull(currentPressureBps, "currentPressureBps");
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(amplitudeBps, "amplitudeBps");
    if (quantityUnits <= 0L || baseVolumeUnits <= 0L) {
      throw new IllegalArgumentException("quantity and base volume must be positive");
    }
    long amplitude = amplitudeBps.minorUnits();
    if (amplitude <= 0L) {
      return currentPressureBps;
    }
    long boundedPressure =
        Math.max(-amplitude + 1L, Math.min(amplitude - 1L, currentPressureBps.minorUnits()));
    long denominator = amplitude - Math.abs(boundedPressure);
    long currentRatioPpm =
        BigInteger.valueOf(boundedPressure)
            .multiply(PPM_DENOMINATOR)
            .divide(BigInteger.valueOf(denominator))
            .longValueExact();
    long fillRatioPpm =
        BigInteger.valueOf(quantityUnits)
                .multiply(PPM_DENOMINATOR)
                .divide(BigInteger.valueOf(baseVolumeUnits))
                .longValueExact()
            * (side == OrderSide.BUY ? 1L : -1L);
    long nextRatioPpm = Math.addExact(currentRatioPpm, fillRatioPpm);
    BigInteger ratioDenominator = PPM_DENOMINATOR.add(BigInteger.valueOf(Math.abs(nextRatioPpm)));
    BigInteger numerator =
        BigInteger.valueOf(amplitude).multiply(BigInteger.valueOf(Math.abs(nextRatioPpm)));
    BigInteger pressure = numerator.add(ratioDenominator.shiftRight(1)).divide(ratioDenominator);
    long magnitude = pressure.min(BigInteger.valueOf(amplitude)).longValueExact();
    return RateBps.ofMinorUnits(nextRatioPpm < 0L ? -magnitude : magnitude);
  }

  /** 返回一次成交从当前压力移动到下一压力的平均执行冲击。 */
  public static RateBps averageExecutionImpact(
      RateBps currentPressureBps, RateBps nextPressureBps) {
    Objects.requireNonNull(currentPressureBps, "currentPressureBps");
    Objects.requireNonNull(nextPressureBps, "nextPressureBps");
    long average =
        (Math.abs(currentPressureBps.minorUnits()) + Math.abs(nextPressureBps.minorUnits()) + 1L)
            / 2L;
    return RateBps.ofMinorUnits(average);
  }

  /** 把执行冲击应用到买价或卖价。 */
  public static Price impactedPrice(Price basePrice, OrderSide side, RateBps impactBps) {
    Objects.requireNonNull(basePrice, "basePrice");
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(impactBps, "impactBps");
    if (basePrice.raw() <= 0L || impactBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("price must be positive and impact non-negative");
    }
    BigInteger delta =
        BigInteger.valueOf(basePrice.raw())
            .multiply(BigInteger.valueOf(impactBps.minorUnits()))
            .divide(BPS_DENOMINATOR);
    if (delta.signum() == 0 && impactBps.minorUnits() != 0L) {
      delta = BigInteger.ONE;
    }
    BigInteger moved =
        side == OrderSide.BUY
            ? BigInteger.valueOf(basePrice.raw()).add(delta)
            : BigInteger.valueOf(basePrice.raw()).subtract(delta);
    return Price.ofRaw(
        moved.max(BigInteger.ONE).min(BigInteger.valueOf(Price.MAX_RAW)).longValueExact());
  }
}
