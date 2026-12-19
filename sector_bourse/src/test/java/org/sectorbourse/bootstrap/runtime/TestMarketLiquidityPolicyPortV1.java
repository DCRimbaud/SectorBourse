/*
 * 职责：为纯 Java bootstrap 组合测试提供最小独立流动性策略 oracle。
 * 边界：只存在于 src/test，不进入生产 JAR；不包含完整中断压力模型，绝不作为生产回退路径。
 */
package org.sectorbourse.bootstrap.runtime;

import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyPortV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.RatePpm;

/** 仅测试源码使用的流动性策略夹具。 */
final class TestMarketLiquidityPolicyPortV1 implements MarketLiquidityPolicyPortV1 {
  private static final long MINIMUM_CAP = 6_300_000_000L;
  private static final long MAXIMUM_CAP = 20_000_000_000L;

  static final TestMarketLiquidityPolicyPortV1 INSTANCE = new TestMarketLiquidityPolicyPortV1();

  private TestMarketLiquidityPolicyPortV1() {}

  @Override
  public MarketLiquidityPolicyV1 forCompany(
      EconomyCompanyProjectionV1 projection, long marketCapCredits) {
    if (marketCapCredits <= 0L || projection.marketIds().isEmpty()) {
      throw new IllegalArgumentException("invalid liquidity test input");
    }
    long capped = Math.max(MINIMUM_CAP, Math.min(MAXIMUM_CAP, marketCapCredits));
    long sizePpm = Math.floorDiv((capped - MINIMUM_CAP) * 1_000_000L, MAXIMUM_CAP - MINIMUM_CAP);
    long baseSpread = 60L - (52L * sizePpm) / 1_000_000L;
    int markets = projection.marketIds().size();
    long coverage = markets <= 1 ? 10L : markets == 2 ? 5L : 0L;
    long totalSpread = Math.max(4L, Math.min(200L, baseSpread + coverage));
    return new MarketLiquidityPolicyV1(
        RatePpm.ofUnitInterval(10_000L),
        RatePpm.ofUnitInterval(totalSpread * 100L),
        MarketLiquidityPolicyV1.DEFAULT_MAXIMUM_DAILY_VOLUME_UNITS);
  }
}
