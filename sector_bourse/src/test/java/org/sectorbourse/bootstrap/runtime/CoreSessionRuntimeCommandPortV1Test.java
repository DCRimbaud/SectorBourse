/*
 * 测试职责：验证生产 runtime 的统一现金交易命令端口。
 * 边界：命令失败不得发布部分状态，preview/submit/cancel 必须委托同一应用边界。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingKernelCommandPortV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护生产 runtime 的统一现金交易命令边界。 */
class CoreSessionRuntimeCommandPortV1Test {
  private static final String ACCOUNT_ID = "acct-beta";
  private static final String INSTRUMENT_ID = "equity:bbb";
  private static final GenerationId GENERATION = GenerationId.of(1L);

  @Test
  void portDelegatesToExistingAuthorityAndPreservesJournalAndReplaySemantics() {
    try (CoreSessionRuntime runtime = newRuntime()) {
      CashTradingKernelCommandPortV1 port = runtime;
      assertSame(runtime, port);
      assertEquals(0, journalSize(runtime), "fresh runtime journal");

      OrderSubmissionCommandV1 marketBuy =
          submission(OrderType.MARKET, null, "command-port-market-buy", Quantity.ofUnits(1L));
      OrderPreviewV1 preview = port.preview(marketBuy);
      assertTrue(preview.available());
      assertTrue(preview.reservation().isPresent());
      assertEquals(0, journalSize(runtime), "preview must not mutate the journal");

      OrderResultV1 bought = port.submit(marketBuy);
      assertEquals(OrderCommandStatusV1.ACCEPTED, bought.status());
      OrderReadViewV1 boughtView = bought.orderView().get();
      assertEquals("ord-acct-beta-1", boughtView.order().orderId());
      assertEquals(1, journalSize(runtime), "accepted submit journal");

      OrderResultV1 replayed = port.submit(marketBuy);
      assertEquals(OrderCommandStatusV1.REPLAYED, replayed.status());
      assertEquals(1, journalSize(runtime), "replay must not extend the journal");

      OrderSubmissionCommandV1 limitBuy =
          submission(
              OrderType.LIMIT,
              Price.ofRaw(205_000L),
              "command-port-limit-buy",
              Quantity.ofUnits(1L));
      OrderResultV1 limitAccepted = port.submit(limitBuy);
      assertEquals(OrderCommandStatusV1.ACCEPTED, limitAccepted.status());
      assertEquals("ord-acct-beta-2", limitAccepted.orderView().get().order().orderId());
      assertEquals(2, journalSize(runtime), "second accepted submit journal");

      OrderCancelCommandV1 cancel =
          new OrderCancelCommandV1(
              ACCOUNT_ID,
              boughtView.order().orderId(),
              boughtView.order().version(),
              OrderStatus.CANCELLED,
              OrderReasonCode.USER_CANCELLED,
              0L,
              GENERATION,
              "command-port-cancel",
              0L);
      OrderResultV1 cancelled = port.cancel(cancel);
      assertEquals(OrderCommandStatusV1.CANCELLED, cancelled.status());
      assertEquals(OrderReasonCode.USER_CANCELLED, cancelled.reasonCode().orElse(null));
      assertEquals(
          ReservationState.RELEASED, cancelled.orderView().get().reservation().get().state());
      assertEquals(3, journalSize(runtime), "cancel journal");

      OrderSubmissionCommandV1 insufficientCash =
          submission(
              OrderType.MARKET, null, "command-port-insufficient-cash", Quantity.ofUnits(1_000L));
      OrderPreviewV1 rejectedPreview = port.preview(insufficientCash);
      assertFalse(rejectedPreview.available());
      assertEquals(OrderReasonCode.INSUFFICIENT_CASH, rejectedPreview.reasonCode().orElse(null));
      assertEquals(3, journalSize(runtime), "rejected preview must not mutate the journal");

      OrderResultV1 rejected = port.submit(insufficientCash);
      assertEquals(OrderCommandStatusV1.REJECTED, rejected.status());
      assertEquals(OrderReasonCode.INSUFFICIENT_CASH, rejected.reasonCode().orElse(null));
      assertFalse(rejected.orderView().isPresent());
      assertEquals(3, journalSize(runtime), "rejected submit must not mutate the journal");
    }
  }

  private static int journalSize(CoreSessionRuntime runtime) {
    SessionRuntimeRestoreJournalV1 journal = runtime.captureRestoreJournal();
    return journal.entries().size();
  }

  private static CoreSessionRuntime newRuntime() {
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "command-port-runtime",
            GENERATION,
            INSTRUMENT_ID,
            1L,
            2,
            Price.ofRaw(200_000L),
            Price.ofRaw(199_000L),
            Price.ofRaw(201_000L),
            200L,
            100L,
            200L,
            impactPolicy(),
            reservationPolicy(),
            Arrays.asList(openingTransaction()));
    return CoreSessionRuntimeBootstrapFactory.create(
        spec,
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static OrderSubmissionCommandV1 submission(
      OrderType orderType, Price limitPrice, String idempotencyKey, Quantity quantity) {
    return new OrderSubmissionCommandV1(
        ACCOUNT_ID,
        INSTRUMENT_ID,
        orderType,
        OrderSide.BUY,
        quantity,
        limitPrice,
        null,
        null,
        TimeInForce.GTC,
        GENERATION,
        idempotencyKey,
        0L,
        0L);
  }

  private static LedgerTransaction openingTransaction() {
    Money amount = Money.ofCredits(500L);
    return new LedgerTransaction(
        "command-port-opening",
        ACCOUNT_ID,
        "command-port-opening-idem",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "command-port/opening",
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "cash-standard",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }
}
