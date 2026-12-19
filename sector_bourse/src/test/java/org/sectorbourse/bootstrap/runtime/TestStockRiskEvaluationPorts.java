/*
 * 职责：为纯 Java runtime 组合测试提供独立股票风险 oracle，使组合测试仍能验证风险读模型闭合。
 * 边界：只存在于 src/test，不进入生产 JAR；生产计算 owner 是 Rust ABI87，本类绝不作为运行时回退。
 * 失败语义：缺失或不可交易市场返回显式 MISSING_MARK，精确算术溢出返回显式 OVERFLOW。
 */
package org.sectorbourse.bootstrap.runtime;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.risk.StockRiskMarkV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;

/** 仅测试源码使用的独立股票风险 oracle。 */
final class TestStockRiskEvaluationPorts {
  private static final BigInteger RATE_DENOMINATOR = BigInteger.valueOf(1_000_000L);

  private TestStockRiskEvaluationPorts() {}

  /** 返回按已提交持仓与市场事实闭合计算的测试端口。 */
  static SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 closedOracle() {
    return TestStockRiskEvaluationPorts::evaluate;
  }

  private static StockRiskResultV1 evaluate(
      CashAccountSnapshotV1 account,
      List<org.sectorbourse.contracts.account.PositionLotV1> lots,
      Map<String, FillStagedCommitMarketStateV1> markets,
      StockRiskPolicyV1 policy) {
    try {
      TreeMap<String, Long> quantities = new TreeMap<String, Long>();
      for (org.sectorbourse.contracts.account.PositionLotV1 lot : lots) {
        long previous =
            quantities.containsKey(lot.instrumentId()) ? quantities.get(lot.instrumentId()) : 0L;
        quantities.put(lot.instrumentId(), Math.addExact(previous, lot.signedQuantity()));
      }
      Money longValue = Money.zero();
      Money shortValue = Money.zero();
      Money initialMargin = Money.zero();
      Money maintenanceMargin = Money.zero();
      Money warningMargin = Money.zero();
      Money liquidationMargin = Money.zero();
      List<StockRiskPositionValuationV1> positions =
          new ArrayList<StockRiskPositionValuationV1>(quantities.size());
      long asOfTick = 0L;
      for (Map.Entry<String, Long> entry : quantities.entrySet()) {
        FillStagedCommitMarketStateV1 market = markets.get(entry.getKey());
        if (market == null
            || market.instrumentStatus() != InstrumentStatus.ACTIVE
            || market.availability() != InstrumentAvailability.TRADABLE) {
          return StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK);
        }
        asOfTick = Math.max(asOfTick, market.snapshot().tick());
        long units = entry.getValue().longValue();
        Money notional =
            Money.ofMinorUnits(Math.multiplyExact(market.snapshot().bid().raw(), Math.abs(units)));
        Money initial = applyRate(notional, policy.initialMarginRate());
        Money maintenance = applyRate(notional, policy.maintenanceMarginRate());
        Money warning = applyRate(notional, policy.warningMarginRate());
        Money liquidation = applyRate(notional, policy.liquidationMarginRate());
        positions.add(
            new StockRiskPositionValuationV1(
                entry.getKey(),
                units,
                StockRiskMarkV1.available(
                    market.snapshot().bid(),
                    market.snapshot().tick(),
                    market.snapshot().snapshotHash()),
                notional,
                initial,
                maintenance,
                warning,
                liquidation));
        if (units > 0L) {
          longValue = longValue.plus(notional);
        } else {
          shortValue = shortValue.plus(notional);
        }
        initialMargin = initialMargin.plus(initial);
        maintenanceMargin = maintenanceMargin.plus(maintenance);
        warningMargin = warningMargin.plus(warning);
        liquidationMargin = liquidationMargin.plus(liquidation);
      }
      Money cash = account.cashFree().plus(account.orderReserved());
      Money gross = longValue.plus(shortValue);
      Money net = longValue.minus(shortValue);
      Money equity = cash.plus(longValue).minus(shortValue);
      Money available = equity.minus(initialMargin).minus(account.orderReserved());
      Money riskBuffer = equity.minus(maintenanceMargin);
      OptionalLong ratio = marginRatio(equity, gross);
      StockRiskStatusV1 status = status(equity, gross, ratio, policy);
      return StockRiskResultV1.available(
          new StockRiskSnapshotV1(
              account.accountId(),
              policy,
              asOfTick,
              cash,
              account.cashFree(),
              account.orderReserved(),
              Money.zero(),
              Money.zero(),
              Money.zero(),
              Money.zero(),
              Money.zero(),
              Money.zero(),
              longValue,
              shortValue,
              gross,
              net,
              equity,
              initialMargin,
              maintenanceMargin,
              warningMargin,
              liquidationMargin,
              false,
              Money.zero(),
              available,
              riskBuffer,
              ratio,
              status,
              positions));
    } catch (ArithmeticException overflow) {
      return StockRiskResultV1.unavailable(StockRiskReasonCodeV1.OVERFLOW);
    }
  }

  private static Money applyRate(Money amount, RatePpm rate) {
    BigInteger[] division =
        BigInteger.valueOf(amount.minorUnits())
            .multiply(BigInteger.valueOf(rate.ppm()))
            .divideAndRemainder(RATE_DENOMINATOR);
    BigInteger units = division[0];
    if (division[1].signum() > 0) {
      units = units.add(BigInteger.ONE);
    }
    return Money.ofMinorUnits(units.longValueExact());
  }

  private static OptionalLong marginRatio(Money equity, Money gross) {
    if (gross.isZero()) {
      return OptionalLong.empty();
    }
    BigInteger ratio =
        BigInteger.valueOf(equity.minorUnits())
            .multiply(RATE_DENOMINATOR)
            .divide(BigInteger.valueOf(gross.minorUnits()));
    return OptionalLong.of(ratio.longValueExact());
  }

  private static StockRiskStatusV1 status(
      Money equity, Money gross, OptionalLong ratio, StockRiskPolicyV1 policy) {
    if (gross.isZero()) {
      return StockRiskStatusV1.NO_EXPOSURE;
    }
    if (!equity.isPositive()) {
      return StockRiskStatusV1.LIQUIDATION_REQUIRED;
    }
    long value = ratio.getAsLong();
    if (value > policy.warningMarginRate().ppm()) {
      return StockRiskStatusV1.HEALTHY;
    }
    if (value > policy.maintenanceMarginRate().ppm()) {
      return StockRiskStatusV1.WARNING;
    }
    if (value > policy.liquidationMarginRate().ppm()) {
      return StockRiskStatusV1.MARGIN_CALL;
    }
    return StockRiskStatusV1.LIQUIDATION_REQUIRED;
  }
}
