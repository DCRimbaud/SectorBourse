/*
 * 职责：端到端证明，一次第 3 阶段填充会在一个原子回调中发布每个所有者。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitRuntimeTestSupport;
import org.sectorbourse.application.trading.CashTradingApplicationService;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.RemainderAction;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultPointV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.modules.accounting.LedgerSnapshot;
import org.sectorbourse.modules.execution.ExecutionProjectionPlanner;

/** 端到端证明，一次第 3 阶段填充会在一个原子回调中发布每个所有者。 */
class CashFillStagedCommitIntegrationTest {
  @Test
  void fullBuyPublishesMarketImpactAttributionJournalLedgerOrderAndLotTogether() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "stage3b-buy", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "stage3b-buy");

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.UPDATED, result.status());
    assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
    assertEquals(ReservationState.CONSUMED, result.orderView().get().reservation().get().state());
    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId(tick.fillId()).orElseThrow(AssertionError::new);
    assertEquals(record.afterMarketState(), fixture.fillRuntime.currentMarketState().orElse(null));
    assertEquals(10L, record.afterMarketState().snapshot().dailyPlayerConsumed().units());
    assertEquals(10L, record.afterMarketState().dayState().tickConsumed().get(2).units());
    assertEquals(1L, record.afterMarketState().impactState().lastFillSeq());
    assertEquals(
        record,
        fixture.fillRuntime.findRecord(record.journalEntry().journalIdempotencyKey()).orElse(null));
    assertEquals(
        record.attributionRecord(),
        fixture
            .fillRuntime
            .findAttribution(record.attributionRecord().participantImpactRecordId())
            .orElse(null));
    assertEquals(
        record.ledgerTransaction(),
        fixture
            .fillRuntime
            .findCommittedTransaction(
                record.accountId(), record.ledgerTransaction().transactionId())
            .orElse(null));
    assertEquals(
        10L,
        fixture
            .accountReadModel
            .positions(CashOrderTestFixture.ACCOUNT_ID)
            .get(0)
            .signedQuantity());
  }

  @Test
  void samePublicTickReplaysBeforeOrderVersionAndTerminalGatesWithoutPublishingAgain() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "stage3b-replay-first", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "replay-first");

    OrderResultV1 first = fixture.application.processTick(tick);
    int ledgerTransactions =
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount();
    List<PositionLotV1> lots = fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID);
    FillStagedCommitMarketStateV1 market = fixture.fillRuntime.currentMarketState().get();
    OrderResultV1 replay = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.UPDATED, first.status());
    assertEquals(OrderCommandStatusV1.REPLAYED, replay.status());
    assertEquals(OrderStatus.COMPLETED, replay.orderView().get().order().status());
    assertEquals(
        ledgerTransactions,
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(lots, fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID));
    assertEquals(market, fixture.fillRuntime.currentMarketState().get());
    assertEquals(
        tick.fillId(), fixture.fillRuntime.findRecordByFillId(tick.fillId()).get().fillId());
  }

  @Test
  void replayOfCommittedAFlowsThroughMarketAncestryAfterCommittedB() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 orderA =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "stage3b-ancestor-a", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tickA =
        fixture.tick(orderA, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "ancestor-a");
    assertEquals(OrderCommandStatusV1.UPDATED, fixture.application.processTick(tickA).status());

    OrderV2 orderB =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 5L, "stage3b-ancestor-b", 2L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tickB =
        fixture.tick(orderB, 3L, ExecutionDayTickFenceV1.WITHIN_DAY, 5L, 5L, 1L, "ancestor-b");
    assertEquals(OrderCommandStatusV1.UPDATED, fixture.application.processTick(tickB).status());
    int ledgerTransactions =
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount();

    OrderResultV1 replayA = fixture.application.processTick(tickA);

    assertEquals(OrderCommandStatusV1.REPLAYED, replayA.status());
    assertEquals(
        ledgerTransactions,
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(
        fixture.fillRuntime.currentMarketState().get(),
        fixture.fillRuntime.findRecordByFillId(tickB.fillId()).get().afterMarketState());
  }

  @Test
  void replayOfCommittedAFlowsThroughMarketAncestryAfterTickAdvanceWithoutFill() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "stage3b-ancestor-advance", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "advance");
    assertEquals(OrderCommandStatusV1.UPDATED, fixture.application.processTick(tick).status());
    int ledgerTransactions =
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount();

    fixture.prepareMarketTick(3L);
    OrderResultV1 replay = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.REPLAYED, replay.status());
    assertEquals(
        ledgerTransactions,
        fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(3L, fixture.fillRuntime.currentMarketState().get().snapshot().tick());
  }

  @Test
  void sameTickAndBaseHashCannotHideDivergentQuotePrice() {
    CashOrderTestFixture fixture = marketFillFixture("quote-price");
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "quote-price-order", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "quote-price");
    FillStagedCommitMarketStateV1 state = fixture.fillRuntime.currentMarketState().get();
    fixture.quotes.setSnapshotPreimage(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        200000L,
        200000L,
        0L,
        0L,
        state.snapshot().stateVersion(),
        state.snapshot().snapshotHash());

    assertQuoteRejectedWithoutFill(fixture, order, tick);
  }

  @Test
  void sameTickAndBaseHashCannotHideDivergentQuoteSpread() {
    CashOrderTestFixture fixture = marketFillFixture("quote-spread");
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "quote-spread-order", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "quote-spread");
    FillStagedCommitMarketStateV1 state = fixture.fillRuntime.currentMarketState().get();
    fixture.quotes.setSnapshotPreimage(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        100000L,
        100000L,
        1L,
        0L,
        state.snapshot().stateVersion(),
        state.snapshot().snapshotHash());

    assertQuoteRejectedWithoutFill(fixture, order, tick);
  }

  @Test
  void sameTickAndBaseHashCannotHideDivergentMarketStatus() {
    CashOrderTestFixture fixture = marketFillFixture("quote-status");
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "quote-status-order", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "quote-status");
    FillStagedCommitMarketStateV1 state = fixture.fillRuntime.currentMarketState().get();
    InMemoryFillStagedCommitRuntimeTestSupport.replaceMarketState(
        fixture.fillRuntime,
        new FillStagedCommitMarketStateV1(
            state.snapshot(),
            state.dayState(),
            state.impactState(),
            org.sectorbourse.contracts.market.InstrumentStatus.SUSPENDED,
            org.sectorbourse.contracts.market.InstrumentAvailability.HALTED));

    assertQuoteRejectedWithoutFill(fixture, order, tick);
  }

  @Test
  void sameTickAndBaseHashCannotHideDivergentMarketAvailability() {
    CashOrderTestFixture fixture = marketFillFixture("quote-availability");
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "quote-availability-order", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "quote-availability");
    FillStagedCommitMarketStateV1 state = fixture.fillRuntime.currentMarketState().get();
    InMemoryFillStagedCommitRuntimeTestSupport.replaceMarketState(
        fixture.fillRuntime,
        new FillStagedCommitMarketStateV1(
            state.snapshot(),
            state.dayState(),
            state.impactState(),
            org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
            org.sectorbourse.contracts.market.InstrumentAvailability.HALTED));

    assertQuoteRejectedWithoutFill(fixture, order, tick);
  }

  private static CashOrderTestFixture marketFillFixture(String suffix) {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    return fixture;
  }

  private static void assertQuoteRejectedWithoutFill(
      CashOrderTestFixture fixture, OrderV2 order, CashTradingTickCommandV1 tick) {
    int transactions = fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount();
    String ledgerHash = fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID);
    OrderReadViewV1 before = fixture.orders.read(order.accountId(), order.orderId()).get();
    FillStagedCommitMarketStateV1 market = fixture.fillRuntime.currentMarketState().get();

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.REJECTED, result.status());
    assertEquals(
        transactions, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID));
    assertEquals(before.order(), fixture.order(order.orderId()));
    assertEquals(
        before.reservation(),
        fixture.orders.read(order.accountId(), order.orderId()).get().reservation());
    assertEquals(market, fixture.fillRuntime.currentMarketState().get());
    assertFalse(fixture.fillRuntime.findRecordByFillId(tick.fillId()).isPresent());
  }

  @Test
  void partialFillAndRemainderCancelConsumeTheSamePublishedBudget() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 100L, "stage3b-partial", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 40L, 100L, 1L, "stage3b-partial");

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderStatus.PARTIALLY_FILLED_CANCELLED, result.orderView().get().order().status());
    assertEquals(60L, result.orderView().get().order().remainingQuantity().units());
    assertEquals(ReservationState.RELEASED, result.orderView().get().reservation().get().state());
    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId(tick.fillId()).orElseThrow(AssertionError::new);
    assertEquals(40L, record.attributionRecord().tickConsumedAfter().units());
    assertEquals(40L, record.attributionRecord().dayConsumedAfter().units());
    assertTrue(record.remainderInstruction().isPresent());
    assertEquals(RemainderAction.CANCEL_REMAINDER, record.remainderInstruction().get().action());
    assertEquals(
        40L,
        fixture.fillRuntime.currentMarketState().get().snapshot().dailyPlayerConsumed().units());
    assertEquals(
        40L,
        fixture
            .accountReadModel
            .positions(CashOrderTestFixture.ACCOUNT_ID)
            .get(0)
            .signedQuantity());
  }

  @Test
  void fullSellPublishesFifoRealizedPnlLedgerAndRemainingLotsTogether() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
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
    fixture.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        300000L,
        300000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 8L, "stage3b-sell", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 8L, 8L, 1L, "stage3b-sell");

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.UPDATED, result.status());
    assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId(tick.fillId()).orElseThrow(AssertionError::new);
    assertEquals(
        record.ledgerTransaction(),
        fixture
            .ledger
            .findByTransactionId(CashOrderTestFixture.ACCOUNT_ID, tick.transactionId())
            .orElse(null));
    assertEquals(
        Money.ofCredits(10240L),
        fixture
            .ledger
            .accountProjection(CashOrderTestFixture.ACCOUNT_ID)
            .balanceOf(AccountCode.CASH_FREE)
            .netDebit());
    assertEquals(
        Money.ofCredits(40L),
        fixture
            .ledger
            .accountProjection(CashOrderTestFixture.ACCOUNT_ID)
            .balanceOf(AccountCode.LONG_POSITION)
            .netDebit());
    assertEquals(
        Money.ofCredits(130L).negated(),
        fixture
            .ledger
            .accountProjection(CashOrderTestFixture.ACCOUNT_ID)
            .balanceOf(AccountCode.REALIZED_PNL)
            .netDebit());
    List<PositionLotV1> remaining =
        fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID);
    assertEquals(1, remaining.size());
    assertEquals("lot-2", remaining.get(0).lotId());
    assertEquals(2L, remaining.get(0).signedQuantity());
    assertEquals(record.afterMarketState(), fixture.fillRuntime.currentMarketState().orElse(null));
    assertEquals(ReservationState.CONSUMED, result.orderView().get().reservation().get().state());
  }

  @Test
  void stage3SellEvidenceUsesTheSameFifoOrderAsCommittedLotConsumption() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLots(
        Arrays.asList(
            new PositionLotV1(
                "lot-later",
                CashOrderTestFixture.INSTRUMENT_ID,
                5L,
                2L,
                Money.ofCredits(20L),
                "seed-later"),
            new PositionLotV1(
                "lot-earlier",
                CashOrderTestFixture.INSTRUMENT_ID,
                5L,
                1L,
                Money.ofCredits(10L),
                "seed-earlier")));
    fixture.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        300000L,
        300000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 8L, "fifo-order", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 8L, 8L, 1L, "fifo");

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.UPDATED, result.status());
    assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
    List<PositionLotV1> remaining =
        fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID);
    assertEquals(1, remaining.size());
    assertEquals("lot-later", remaining.get(0).lotId());
    assertEquals(2L, remaining.get(0).signedQuantity());
  }

  @Test
  void publicRuntimeRejectsForgedStage3SellEvidenceWithoutLedgerPublication() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    fixture.seedLot("forged-sell-lot", 10L, 100000L);
    fixture.quotes.set(
        org.sectorbourse.contracts.market.InstrumentStatus.ACTIVE,
        org.sectorbourse.contracts.market.InstrumentAvailability.TRADABLE,
        300000L,
        300000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.SELL, 5L, "forged-sell", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 5L, 5L, 1L, "forged-sell");
    OrderResultV1 committed = fixture.application.processTick(tick);
    assertEquals(OrderCommandStatusV1.UPDATED, committed.status());
    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId(tick.fillId()).orElseThrow(AssertionError::new);
    int transactions = fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount();
    OrderReadViewV1 beforeOrder = fixture.orders.read(order.accountId(), order.orderId()).get();
    List<PositionLotV1> beforeLots = fixture.accountReadModel.positions(order.accountId());
    FillStagedCommitMarketStateV1 beforeMarket = fixture.fillRuntime.currentMarketState().get();
    FillStagedCommitParticipantV1 participant = new TestParticipant(fixture.barrier);

    FillStagedCommitContextV1 wrongCarrying =
        contextWithLedger(record, forgedSellTransaction(record, false));
    FillStagedCommitContextV1 wrongInstrument =
        contextWithLedger(record, forgedSellTransaction(record, true));
    FillStagedCommitContextV1 missingEvidence =
        contextWithLedger(record, stageTwoSellTransaction(record));

    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        fixture.fillRuntime.commit(wrongCarrying).status());
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        fixture.fillRuntime.commit(wrongInstrument).status());
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        fixture.fillRuntime.commit(recordContext(record)).status());
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        fixture.fillRuntime.commit(missingEvidence).status());
    FillStagedCommitStage3PermitV1 forgedPermit =
        new org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1()
            .issuePermit(recordContext(record), participant, record.stage3Evidence().get());
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        fixture.fillRuntime.commitStage3(forgedPermit).status());
    FillStagedCommitStage3PermitV1 oneShotPermit =
        fixture.stage3Authority.issuePermit(
            recordContext(record), participant, record.stage3Evidence().get());
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        fixture.fillRuntime.commitStage3(oneShotPermit).status());
    FillStagedCommitResultV1 secondUse = fixture.fillRuntime.commitStage3(oneShotPermit);
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1.REJECTED,
        secondUse.status());
    assertEquals(
        org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1.INVALID_CONTEXT,
        secondUse.reasonCode().get());
    assertEquals(
        transactions, fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(beforeOrder.order(), fixture.order(order.orderId()));
    assertEquals(
        beforeOrder.reservation(),
        fixture.orders.read(order.accountId(), order.orderId()).get().reservation());
    assertEquals(
        beforeOrder.events(),
        fixture.orders.read(order.accountId(), order.orderId()).get().events());
    assertEquals(beforeLots, fixture.accountReadModel.positions(order.accountId()));
    assertEquals(beforeMarket, fixture.fillRuntime.currentMarketState().get());
  }

  /** 从已提交的记录创建上下文，同时仅替换其候选账本。 */
  private static FillStagedCommitContextV1 contextWithLedger(
      FillStagedCommitRecordV1 record,
      org.sectorbourse.contracts.ledger.LedgerTransaction transaction) {
    org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1 before =
        new org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            record.attributionRecord().tickConsumedBefore(),
            record.attributionRecord().dayConsumedBefore(),
            record.beforeMarketState().impactState().lastFillSeq());
    org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1 after =
        new org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            record.attributionRecord().tickConsumedAfter(),
            record.attributionRecord().dayConsumedAfter(),
            record.afterMarketState().impactState().lastFillSeq());
    return new FillStagedCommitContextV1(
        record.fillId(),
        record.accountId(),
        record.generationId(),
        record.journalEntry().participantLiquidityInputHash(),
        record.journalEntry().marketBaseSnapshotHash(),
        before,
        after,
        record.beforeMarketState(),
        record.afterMarketState().impactState(),
        record.impactTransitionPolicy(),
        record.proposal().executableQuantity(),
        record.proposal().fillPrice(),
        record.fee(),
        record.intent(),
        record.proposal(),
        record.remainderInstruction().orElse(null),
        transaction,
        org.sectorbourse.contracts.ledger.LedgerPartitionVersion.of(
            record.journalEntry().expectedLedgerVersion()),
        record.attributionRecord().participantImpactRecordId(),
        record.journalEntry().journalIdempotencyKey());
  }

  /** 创建平衡但经济的伪造卖出交易。 */
  private static org.sectorbourse.contracts.ledger.LedgerTransaction forgedSellTransaction(
      FillStagedCommitRecordV1 record, boolean wrongInstrument) {
    org.sectorbourse.contracts.ledger.Money notional =
        org.sectorbourse.contracts.market.CashMath.priceTimesQuantity(
            record.proposal().fillPrice(), record.proposal().executableQuantity());
    org.sectorbourse.contracts.ledger.Money fee = record.fee();
    org.sectorbourse.contracts.ledger.Money wrongCarrying =
        org.sectorbourse.contracts.ledger.Money.ofMinorUnits(1L);
    java.util.List<org.sectorbourse.contracts.ledger.LedgerPosting> postings =
        new java.util.ArrayList<org.sectorbourse.contracts.ledger.LedgerPosting>();
    if (notional.minus(fee).isPositive()) {
      postings.add(
          org.sectorbourse.contracts.ledger.LedgerPosting.debit(
              org.sectorbourse.contracts.ledger.AccountCode.CASH_FREE, notional.minus(fee)));
    } else if (notional.minus(fee).isNegative()) {
      postings.add(
          org.sectorbourse.contracts.ledger.LedgerPosting.credit(
              org.sectorbourse.contracts.ledger.AccountCode.CASH_FREE,
              notional.minus(fee).negated()));
    }
    if (fee.isPositive()) {
      postings.add(
          org.sectorbourse.contracts.ledger.LedgerPosting.debit(
              org.sectorbourse.contracts.ledger.AccountCode.FEE_EXPENSE, fee));
    }
    postings.add(
        new org.sectorbourse.contracts.ledger.LedgerPosting(
            org.sectorbourse.contracts.ledger.AccountCode.LONG_POSITION,
            org.sectorbourse.contracts.ledger.Money.zero(),
            wrongCarrying,
            wrongInstrument ? "wrong-instrument" : record.intent().instrumentId(),
            record.proposal().executableQuantity().units(),
            null,
            0,
            "trade.position"));
    if (notional.compareTo(wrongCarrying) > 0) {
      postings.add(
          org.sectorbourse.contracts.ledger.LedgerPosting.credit(
              org.sectorbourse.contracts.ledger.AccountCode.REALIZED_PNL,
              notional.minus(wrongCarrying)));
    }
    return new org.sectorbourse.contracts.ledger.LedgerTransaction(
        record.ledgerTransaction().transactionId(),
        record.accountId(),
        record.ledgerTransaction().idempotencyKey(),
        record.ledgerTransaction().tick(),
        record.ledgerTransaction().kind(),
        record.ledgerTransaction().status(),
        record.ledgerTransaction().sourceEventId().orElse(null),
        record.ledgerTransaction().sourceBusinessKey().orElse(null),
        postings);
  }

  /** 创建精确的第二阶段式销售结算，无需批次证据。 */
  private static org.sectorbourse.contracts.ledger.LedgerTransaction stageTwoSellTransaction(
      FillStagedCommitRecordV1 record) {
    org.sectorbourse.contracts.ledger.Money notional =
        org.sectorbourse.contracts.market.CashMath.priceTimesQuantity(
            record.proposal().fillPrice(), record.proposal().executableQuantity());
    return new org.sectorbourse.contracts.ledger.LedgerTransaction(
        record.ledgerTransaction().transactionId(),
        record.accountId(),
        record.ledgerTransaction().idempotencyKey(),
        record.ledgerTransaction().tick(),
        record.ledgerTransaction().kind(),
        record.ledgerTransaction().status(),
        record.ledgerTransaction().sourceEventId().orElse(null),
        record.ledgerTransaction().sourceBusinessKey().orElse(null),
        java.util.Arrays.asList(
            org.sectorbourse.contracts.ledger.LedgerPosting.debit(
                org.sectorbourse.contracts.ledger.AccountCode.CASH_FREE, notional),
            org.sectorbourse.contracts.ledger.LedgerPosting.credit(
                org.sectorbourse.contracts.ledger.AccountCode.LONG_POSITION, notional)));
  }

  /** 返回由已提交记录表示的确切上下文。 */
  private static FillStagedCommitContextV1 recordContext(FillStagedCommitRecordV1 record) {
    return contextWithLedger(record, record.ledgerTransaction());
  }

  /** 用于探索公共第三阶段准备工作的最小障碍参与者。 */
  private static final class TestParticipant implements FillStagedCommitParticipantV1 {
    private final org.sectorbourse.contracts.runtime.MutationBarrierV1 barrier;

    private TestParticipant(org.sectorbourse.contracts.runtime.MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    @Override
    public void publish() {}

    @Override
    public void rollback() {}

    @Override
    public boolean matchesCommittedEvidence(FillStagedCommitContextV1 context) {
      return false;
    }

    @Override
    public java.util.Optional<String> recoveryEvidence() {
      return java.util.Optional.empty();
    }

    @Override
    public org.sectorbourse.contracts.runtime.MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  @Test
  void zeroBudgetAndExhaustedDayBudgetPublishNoFillState() {
    assertNoFillForBudgets(0L, 100L);
    assertNoFillForBudgets(100L, 0L);
  }

  @Test
  void everyFinalPublicationBoundaryFailureLeavesOneUnchangedComposite() {
    for (FillStagedCommitFaultPointV1 point :
        new FillStagedCommitFaultPointV1[] {
          FillStagedCommitFaultPointV1.AFTER_MARKET_PUBLISH,
          FillStagedCommitFaultPointV1.AFTER_ATTRIBUTION_PUBLISH,
          FillStagedCommitFaultPointV1.AFTER_JOURNAL_PUBLISH,
          FillStagedCommitFaultPointV1.AFTER_ADDITIONAL_OWNER_PUBLISH,
          FillStagedCommitFaultPointV1.BEFORE_FINAL_PUBLISH
        }) {
      CashOrderTestFixture fixture =
          new CashOrderTestFixture(CashOrderTestFixture.defaultPolicy(), new FillFaultAt(point));
      assertFillFaultLeavesNoVisibleChange(
          fixture, "fill-stage3b-" + point.name().toLowerCase(Locale.ROOT));
    }

    for (CashOrderPublicationFaultPointV1 point :
        new CashOrderPublicationFaultPointV1[] {
          CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT,
          CashOrderPublicationFaultPointV1.AFTER_LOTS_PUBLISH,
          CashOrderPublicationFaultPointV1.AFTER_ORDER_PUBLISH,
          CashOrderPublicationFaultPointV1.BEFORE_FINALIZE
        }) {
      CashOrderTestFixture fixture = new CashOrderTestFixture();
      OrderFaultAt injector = new OrderFaultAt(point);
      CashOrderLifecycleService orders =
          new CashOrderLifecycleService(
              fixture.barrier,
              fixture.staging,
              fixture.accountReadModel,
              fixture.lotStore,
              fixture.fillRuntime,
              fixture.stage3Authority,
              CashOrderTestFixture.GENERATION_ID,
              CashOrderTestFixture.defaultPolicy(),
              injector);
      CashTradingApplicationService application =
          new CashTradingApplicationService(
              fixture.barrier, orders, fixture.quotes, new ExecutionProjectionPlanner());
      assertFillFaultLeavesNoVisibleChange(
          fixture,
          application,
          orders,
          "order-stage3b-" + point.name().toLowerCase(Locale.ROOT),
          injector::arm);
    }
  }

  @Test
  void staleCommittedMarketSnapshotRejectsBeforeAnyFillOwnerPublishes() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "stage3b-stale", 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "stage3b-stale");
    FillStagedCommitMarketStateV1 expected = fixture.fillRuntime.currentMarketState().get();
    fixture.prepareMarketTick(3L);

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderCommandStatusV1.REJECTED, result.status());
    assertFalse(fixture.fillRuntime.findRecordByFillId(tick.fillId()).isPresent());
    assertEquals(OrderStatus.ACTIVE, fixture.order(order.orderId()).status());
    assertEquals(
        ReservationState.HELD,
        fixture.orders.read(order.accountId(), order.orderId()).get().reservation().get().state());
    assertFalse(expected.equals(fixture.fillRuntime.currentMarketState().get()));
    assertTrue(fixture.accountReadModel.positions(order.accountId()).isEmpty());
  }

  private static void assertNoFillForBudgets(long tickBudget, long dayBudget) {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderV2 order =
        fixture
            .application
            .submit(
                fixture.marketCommand(
                    OrderSide.BUY, 10L, "stall-" + tickBudget + "-" + dayBudget, 1L))
            .orderView()
            .get()
            .order();
    CashTradingTickCommandV1 tick =
        fixture.tick(
            order,
            2L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            tickBudget,
            dayBudget,
            1L,
            "stall-" + tickBudget + "-" + dayBudget);
    FillStagedCommitMarketStateV1 before = fixture.fillRuntime.currentMarketState().get();

    OrderResultV1 result = fixture.application.processTick(tick);

    assertEquals(OrderStatus.ACTIVE, result.orderView().get().order().status());
    assertEquals(ReservationState.HELD, result.orderView().get().reservation().get().state());
    assertFalse(fixture.fillRuntime.findRecordByFillId(tick.fillId()).isPresent());
    assertEquals(before, fixture.fillRuntime.currentMarketState().get());
  }

  private static void assertFillFaultLeavesNoVisibleChange(
      CashOrderTestFixture fixture, String suffix) {
    assertFillFaultLeavesNoVisibleChange(fixture, fixture.application, fixture.orders, suffix);
  }

  private static void assertFillFaultLeavesNoVisibleChange(
      CashOrderTestFixture fixture,
      CashTradingApplicationService application,
      CashOrderLifecycleService orders,
      String suffix) {
    assertFillFaultLeavesNoVisibleChange(
        fixture,
        application,
        orders,
        suffix,
        CashFillStagedCommitIntegrationTest::noFaultInjection);
  }

  /** 使用没有空 lambda 块的默认无故障路径。 */
  private static void noFaultInjection() {}

  private static void assertFillFaultLeavesNoVisibleChange(
      CashOrderTestFixture fixture,
      CashTradingApplicationService application,
      CashOrderLifecycleService orders,
      String suffix,
      Runnable armFaults) {
    fixture.seedCash(10000L);
    OrderV2 order =
        application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, suffix, 1L))
            .orderView()
            .get()
            .order();
    armFaults.run();
    CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, suffix);
    LedgerSnapshot ledger = fixture.ledger.snapshot(order.accountId());
    String ledgerHash = fixture.ledger.ledgerHash(order.accountId());
    OrderReadViewV1 orderView = orders.read(order.accountId(), order.orderId()).get();
    List<PositionLotV1> lots = fixture.accountReadModel.positions(order.accountId());
    FillStagedCommitMarketStateV1 market = fixture.fillRuntime.currentMarketState().get();

    OrderResultV1 result = application.processTick(tick);

    assertEquals(OrderCommandStatusV1.REJECTED, result.status());
    assertFalse(result.recoveryEvidence().isPresent());
    LedgerSnapshot currentLedger = fixture.ledger.snapshot(order.accountId());
    assertEquals(ledger.accountId(), currentLedger.accountId());
    assertEquals(ledger.transactions(), currentLedger.transactions());
    assertEquals(
        ledger.accountProjection().balances(), currentLedger.accountProjection().balances());
    assertEquals(
        ledger.accountProjection().cashSubaccountTotal(),
        currentLedger.accountProjection().cashSubaccountTotal());
    assertEquals(ledgerHash, fixture.ledger.ledgerHash(order.accountId()));
    OrderReadViewV1 after = orders.read(order.accountId(), order.orderId()).get();
    assertEquals(orderView.order(), after.order());
    assertEquals(orderView.reservation(), after.reservation());
    assertEquals(orderView.events(), after.events());
    assertEquals(lots, fixture.accountReadModel.positions(order.accountId()));
    assertEquals(market, fixture.fillRuntime.currentMarketState().get());
    assertFalse(fixture.fillRuntime.findRecordByFillId(tick.fillId()).isPresent());
  }

  /** 在选定的填充发布点抛出一次。 */
  private static final class FillFaultAt implements FillStagedCommitFaultInjectorV1 {
    private final FillStagedCommitFaultPointV1 target;

    private FillFaultAt(FillStagedCommitFaultPointV1 target) {
      this.target = target;
    }

    /** {@inheritDoc} */
    @Override
    public void check(FillStagedCommitFaultPointV1 point) {
      if (point == target) {
        throw new IllegalStateException("injected " + point);
      }
    }
  }

  /** 在选定的现金订单发布点抛出一次。 */
  private static final class OrderFaultAt implements CashOrderPublicationFaultInjectorV1 {
    private final CashOrderPublicationFaultPointV1 target;
    private boolean armed;

    private OrderFaultAt(CashOrderPublicationFaultPointV1 target) {
      this.target = target;
    }

    /** 在订单提交发布其初始预订后启用注入。 */
    void arm() {
      armed = true;
    }

    /** {@inheritDoc} */
    @Override
    public void check(CashOrderPublicationFaultPointV1 point) {
      if (armed && point == target) {
        throw new IllegalStateException("injected " + point);
      }
    }
  }
}
