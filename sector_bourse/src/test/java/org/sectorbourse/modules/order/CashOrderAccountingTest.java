/*
 * 职责：精确的现金、账面价值、已实现-PnL、费用和批次保存测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.modules.accounting.AccountProjection;

/** 精确的现金、账面价值、已实现-PnL、费用和批次保存测试。 */
class CashOrderAccountingTest {
  @Test
  void profitablePartialFifoSellUsesCarryingValueAndCreditsRealizedPnl() {
    OrderReservationPolicyV1 policy = policy(RateBps.ofMinorUnits(1000000L), Money.zero());
    CashOrderTestFixture fixture = sellFixture(policy);
    fixture.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        300000L,
        300000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 8L, "sell-profit", 1L))
            .orderView()
            .get()
            .order();

    org.sectorbourse.contracts.order.OrderResultV1 result =
        fixture.application.processTick(
            fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 8L, 8L, 1L, "sell-profit"));

    assertEquals(OrderCommandStatusV1.UPDATED, result.status());
    assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
    AccountProjection projection =
        fixture.ledger.accountProjection(CashOrderTestFixture.ACCOUNT_ID);
    assertEquals(
        Money.ofCredits(10000L)
            .plus(Money.ofCredits(240L))
            .minus(Money.ofCredits(2L).plus(Money.ofMinorUnits(4000L))),
        projection.balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(Money.ofCredits(40L), projection.balanceOf(AccountCode.LONG_POSITION).netDebit());
    assertEquals(
        Money.ofCredits(130L).negated(), projection.balanceOf(AccountCode.REALIZED_PNL).netDebit());
    assertEquals(
        Money.ofCredits(2L).plus(Money.ofMinorUnits(4000L)),
        projection.balanceOf(AccountCode.FEE_EXPENSE).netDebit());
    List<PositionLotV1> remaining =
        fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID);
    assertEquals(1, remaining.size());
    assertEquals("lot-2", remaining.get(0).lotId());
    assertEquals(2L, remaining.get(0).signedQuantity());
    assertEquals(Money.ofCredits(20L), remaining.get(0).costPerUnit());
    LedgerTransaction transaction =
        fixture.ledger.findByTransactionId(CashOrderTestFixture.ACCOUNT_ID, "tx-sell-profit").get();
    assertEquals("sector_bourse.fill/fill-sell-profit", transaction.sourceBusinessKey().get());
    assertEquals(
        policy.policyHash(),
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
            .get()
            .reservation()
            .get()
            .riskPolicyHash());
  }

  @Test
  void losingPartialFifoSellDebitsRealizedPnlAndStillConservesCash() {
    OrderReservationPolicyV1 policy = policy(RateBps.ofMinorUnits(1000000L), Money.zero());
    CashOrderTestFixture fixture = sellFixture(policy);
    fixture.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        50000L,
        50000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 8L, "sell-loss", 1L))
            .orderView()
            .get()
            .order();

    fixture.application.processTick(
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 8L, 8L, 1L, "sell-loss"));

    AccountProjection projection =
        fixture.ledger.accountProjection(CashOrderTestFixture.ACCOUNT_ID);
    assertEquals(
        Money.ofMinorUnits(100396000L), projection.balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(Money.ofCredits(40L), projection.balanceOf(AccountCode.LONG_POSITION).netDebit());
    assertEquals(Money.ofCredits(70L), projection.balanceOf(AccountCode.REALIZED_PNL).netDebit());
    assertEquals(
        Money.ofMinorUnits(4000L), projection.balanceOf(AccountCode.FEE_EXPENSE).netDebit());
    assertEquals(
        2L,
        fixture
            .accountReadModel
            .positions(CashOrderTestFixture.ACCOUNT_ID)
            .get(0)
            .signedQuantity());
  }

  @Test
  void buyUsesMinimumFeeAndSellUsesCeilingRoundedProportionalFee() {
    CashOrderTestFixture minimum =
        new CashOrderTestFixture(policy(RateBps.ofMinorUnits(0L), Money.ofCredits(1L)));
    minimum.seedCash(100L);
    minimum.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        10000L,
        10000L);
    OrderV2 buy =
        minimum
            .application
            .submit(minimum.marketCommand(OrderSide.BUY, 1L, "min-fee-buy", 1L))
            .orderView()
            .get()
            .order();
    minimum.application.processTick(
        minimum.tick(buy, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 1L, 1L, 1L, "min-fee-buy"));
    assertEquals(
        Money.ofCredits(1L),
        minimum
            .ledger
            .accountProjection(CashOrderTestFixture.ACCOUNT_ID)
            .balanceOf(AccountCode.FEE_EXPENSE)
            .netDebit());

    CashOrderTestFixture proportional =
        new CashOrderTestFixture(policy(RateBps.ofMinorUnits(10000L), Money.zero()));
    proportional.seedCash(100L);
    proportional.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        10001L,
        10001L);
    OrderV2 ceilBuy =
        proportional
            .application
            .submit(proportional.marketCommand(OrderSide.BUY, 1L, "ceil-fee-buy", 1L))
            .orderView()
            .get()
            .order();
    proportional.application.processTick(
        proportional.tick(
            ceilBuy, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 1L, 1L, 1L, "ceil-fee-buy"));
    assertEquals(
        Money.ofMinorUnits(2L),
        proportional
            .ledger
            .accountProjection(CashOrderTestFixture.ACCOUNT_ID)
            .balanceOf(AccountCode.FEE_EXPENSE)
            .netDebit());
  }

  @Test
  void zeroFeePolicyRemainsZeroAndNegativeNotionalCannotBypassFee() {
    OrderReservationPolicyV1 policy = CashOrderTestFixture.defaultPolicy();
    assertEquals(Money.zero(), policy.feeFor(Money.ofCredits(100L)));
    assertThrows(IllegalArgumentException.class, () -> policy.feeFor(Money.ofMinorUnits(-1L)));
  }

  private static CashOrderTestFixture sellFixture(OrderReservationPolicyV1 policy) {
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy);
    fixture.seedCash(10000L);
    fixture.seedLots(
        Arrays.asList(
            new PositionLotV1(
                "lot-1",
                CashOrderTestFixture.INSTRUMENT_ID,
                5L,
                1L,
                Money.ofCredits(10L),
                "seed-1"),
            new PositionLotV1(
                "lot-2",
                CashOrderTestFixture.INSTRUMENT_ID,
                5L,
                2L,
                Money.ofCredits(20L),
                "seed-2")));
    return fixture;
  }

  private static OrderReservationPolicyV1 policy(RateBps feeRate, Money minimumFee) {
    return new OrderReservationPolicyV1(
        "fee-policy-v1", RateBps.ofMinorUnits(0L), RateBps.ofMinorUnits(0L), feeRate, minimumFee);
  }
}
