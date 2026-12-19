/*
 * 职责：为离线重放单测提供独立于生产路径的确定性价格锚 oracle。
 * 边界：仅位于测试源码集；生产路径必须注入 Rust ABI 端口。
 */
package org.sectorbourse.modules.market.replay;

import java.math.BigInteger;
import java.util.Objects;
import org.sectorbourse.contracts.market.FundamentalPriceAnchorPortV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;

/** 离线重放测试使用的独立价格锚公式。 */
final class TestFundamentalPriceAnchorOracleV1 implements FundamentalPriceAnchorPortV1 {
  private static final long DEFAULT_CONVERGENCE_PPM = 50_000L;

  static final TestFundamentalPriceAnchorOracleV1 INSTANCE =
      new TestFundamentalPriceAnchorOracleV1();

  private TestFundamentalPriceAnchorOracleV1() {}

  @Override
  public Price convergeTowardAnchor(Price observedPrice, Price fundamentalPrice) {
    return converge(observedPrice, fundamentalPrice, DEFAULT_CONVERGENCE_PPM);
  }

  @Override
  public Price converge(Price observedPrice, Price fundamentalPrice, long convergencePpm) {
    Objects.requireNonNull(observedPrice, "observedPrice");
    Objects.requireNonNull(fundamentalPrice, "fundamentalPrice");
    if (convergencePpm <= 0L || convergencePpm > RatePpm.RATIO_DENOMINATOR) {
      throw new IllegalArgumentException("convergencePpm must be in (0, 1000000]");
    }
    long difference = Math.subtractExact(fundamentalPrice.raw(), observedPrice.raw());
    long delta =
        BigInteger.valueOf(difference)
            .multiply(BigInteger.valueOf(convergencePpm))
            .divide(BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR))
            .longValueExact();
    if (delta == 0L && difference != 0L) {
      delta = difference > 0L ? 1L : -1L;
    }
    long moved = Math.addExact(observedPrice.raw(), delta);
    return Price.ofRaw(Math.max(1L, Math.min(Price.MAX_RAW, moved)));
  }
}
