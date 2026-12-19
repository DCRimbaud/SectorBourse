/*
 * 测试职责：验证现金买入预占高于未缓冲名义金额，并且各组成部分可加总。
 * 边界：纯值测试，不依赖账户、游戏或 UI。
 */
package org.sectorbourse.contracts.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;

class CashBuyReservationEstimatorV1Test {
  @Test
  void totalIncludesPriceFeeAndImpactBuffers() {
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            "estimator-test",
            RateBps.ofBps(50L),
            RateBps.ofBps(100L),
            RateBps.ofBps(10L),
            Money.ofCredits(1L));

    CashBuyReservationEstimatorV1.EstimateV1 estimate =
        CashBuyReservationEstimatorV1.estimate(
            Price.ofRaw(100_000L), Quantity.ofUnits(100L), 10_000L, RateBps.ofBps(20L), policy);

    assertEquals(
        estimate.total().minorUnits(),
        estimate.principal().plus(estimate.fee()).plus(estimate.impact()).minorUnits());
    assertTrue(estimate.total().compareTo(estimate.principal()) > 0);
    assertTrue(estimate.fee().isPositive());
    assertTrue(estimate.impact().isPositive());
  }

  @Test
  void zeroQuantityFailsClosed() {
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            "estimator-zero",
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            Money.zero());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CashBuyReservationEstimatorV1.estimate(
                Price.ofRaw(100_000L),
                Quantity.ofUnits(0L),
                1_000L,
                RateBps.ofMinorUnits(0L),
                policy));
  }
}
