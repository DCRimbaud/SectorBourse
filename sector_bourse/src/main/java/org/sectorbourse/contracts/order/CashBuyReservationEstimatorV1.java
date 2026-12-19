/*
 * 职责：按订单预占策略估算现金买入的本金、费用、冲击和总现金需求。
 * 边界：只接受正价格与数量，不读取账户、订单、UI 或游戏对象；卖出和保证金订单不得调用。
 * 失败语义：算术溢出或非法输入直接抛出异常，调用方必须显示真实不可用状态。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.LiquidityImpactCostV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;

/** 现金买入的确定性保守预占估算。 */
public final class CashBuyReservationEstimatorV1 {
  private CashBuyReservationEstimatorV1() {}

  /**
   * 估算一笔现金买入会冻结的完整现金。
   *
   * @param basePrice 已包含限价保守抬升的可执行价格
   * @param quantity 请求数量
   * @param baseVolumeAtOpen 开盘真实基础活动量
   * @param inventoryPressureBps 当前库存压力
   * @param policy 订单预占策略
   * @return 不可变预占明细
   */
  public static EstimateV1 estimate(
      Price basePrice,
      Quantity quantity,
      long baseVolumeAtOpen,
      RateBps inventoryPressureBps,
      OrderReservationPolicyV1 policy) {
    return estimate(
        basePrice,
        quantity,
        baseVolumeAtOpen,
        inventoryPressureBps,
        policy,
        LiquidityImpactCostV1.CURVE_AMPLITUDE);
  }

  /** 使用报价快照携带的冲击振幅估算现金买入预占。 */
  public static EstimateV1 estimate(
      Price basePrice,
      Quantity quantity,
      long baseVolumeAtOpen,
      RateBps inventoryPressureBps,
      OrderReservationPolicyV1 policy,
      RateBps impactAmplitudeBps) {
    Objects.requireNonNull(basePrice, "basePrice");
    Objects.requireNonNull(quantity, "quantity");
    Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(impactAmplitudeBps, "impactAmplitudeBps");
    if (quantity.units() <= 0L || baseVolumeAtOpen < 0L) {
      throw new IllegalArgumentException("cash buy estimate requires positive quantity");
    }
    Money rawPrincipal = CashMath.priceTimesQuantity(basePrice, quantity);
    Money principal =
        rawPrincipal.plus(
            CashMath.applyRateBps(
                rawPrincipal, policy.priceBufferBps(), CashMath.RoundingMode.CEILING));
    Money fee = policy.feeFor(principal);
    RateBps impactBps =
        baseVolumeAtOpen <= 0L
            ? RateBps.ofMinorUnits(0L)
            : LiquidityImpactCostV1.averageExecutionImpact(
                inventoryPressureBps,
                LiquidityImpactCostV1.pressureAfterFill(
                    inventoryPressureBps,
                    quantity.units(),
                    baseVolumeAtOpen,
                    OrderSide.BUY,
                    impactAmplitudeBps));
    Money impact = CashMath.applyRateBps(principal, impactBps, CashMath.RoundingMode.CEILING);
    return new EstimateV1(principal, fee, impact, principal.plus(fee).plus(impact));
  }

  /** 一笔现金买入的预占明细。 */
  public static final class EstimateV1 {
    private final Money principal;
    private final Money fee;
    private final Money impact;
    private final Money total;

    private EstimateV1(Money principal, Money fee, Money impact, Money total) {
      this.principal = principal;
      this.fee = fee;
      this.impact = impact;
      this.total = total;
    }

    public Money principal() {
      return principal;
    }

    public Money fee() {
      return fee;
    }

    public Money impact() {
      return impact;
    }

    public Money total() {
      return total;
    }
  }
}
