/*
 * 测试职责：覆盖显式 Stage 4 core session runtime 的命令、市场时钟、结算和恢复边界。
 * 关键覆盖：生产 seed transaction、final-tick fence、多 owner 提交、快照与失败注入。
 * 失败不变量：runtime 不得伪造第二报价、跨 tick 定价或发布部分 owner 状态。
 * 边界：全部为进程内丢弃式夹具，不依赖 Starsector UI 或真实存档。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.SessionRuntimeRestoreJournalCodec;
import org.sectorbourse.contracts.account.CashAccountReadModelPort;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultPointV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.CashMarketQuoteV1;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalEntryKindV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 显式 Stage 4 核心会话 runtime 组合根的端到端测试。 */
class CoreSessionRuntimeTest {
  /** 全部 runtime 测试共用的稳定账户。 */
  private static final String ACCOUNT_ID = "acct-runtime";

  /** 全部 runtime 测试共用的稳定工具。 */
  private static final String INSTRUMENT_ID = "equity:runtime";

  /** 全部 runtime 测试共用的稳定 generation。 */
  private static final GenerationId GENERATION = GenerationId.of(1L);

  /** 稳定游戏日身份。 */
  private static final long DAY_ID = 1L;

  /** 紧凑已提交市场夹具使用的 tick 数。 */
  private static final int TICKS_PER_DAY = 8;

  @Test
  void oneRuntimeCommitsFillAndReadsLedgerLotsOrdersAndIdentityTogether() {
    CoreSessionRuntime runtime = newRuntime("runtime-fill", null);
    try {
      FillStagedCommitMarketStateV1 initialMarket = runtime.currentMarketState().get();
      OrderV2 submitted = submitBuy(runtime, "runtime-fill-order");
      CashTradingTickCommandV1 fill = fillCommand(runtime, submitted, "runtime-fill");
      SessionRuntimeSnapshotIdentityV1 beforeFill = runtime.snapshotIdentity(ACCOUNT_ID);

      OrderResultV1 result = runtime.processTick(fill);

      assertEquals(OrderCommandStatusV1.UPDATED, result.status());
      assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
      CashAccountSnapshotV1 account = runtime.accountReads().snapshot(ACCOUNT_ID);
      assertEquals(Money.ofCredits(9_900L), account.cashFree());
      assertEquals(Money.zero(), account.orderReserved());
      assertEquals(Money.ofCredits(100L), account.positionValue());
      assertEquals(0L, account.ledgerVersion().value() - 3L);
      OrderReadViewV1 order = runtime.orderReads().read(ACCOUNT_ID, submitted.orderId()).get();
      assertEquals(OrderStatus.COMPLETED, order.order().status());
      assertTrue(runtime.findFillRecordByFillId(fill.fillId()).isPresent());
      assertEquals(fill.fillId(), runtime.findFillRecordByFillId(fill.fillId()).get().fillId());
      List<PositionLotV1> lots = runtime.accountReads().positions(ACCOUNT_ID);
      assertEquals(1, lots.size());
      assertEquals(10L, lots.get(0).signedQuantity());

      SessionRuntimeSnapshotIdentityV1 identity = runtime.snapshotIdentity(ACCOUNT_ID);
      assertNotEquals(beforeFill.identityHash(), identity.identityHash());
      assertEquals(identity, runtime.snapshotIdentity(ACCOUNT_ID));
      assertEquals(3L, identity.ledgerVersion());
      assertEquals(1L, identity.positionVersion());
      assertEquals(initialMarket.snapshot().instrumentId(), identity.instrumentId());
      assertEquals(initialMarket.snapshot().dayId(), identity.marketDayId());
      assertEquals(64, identity.identityHash().length());
      assertEquals(runtime.mutationBarrier(), runtime.accountReads().mutationBarrier());
      assertEquals(runtime.mutationBarrier(), runtime.orderReads().mutationBarrier());
      assertEquals(runtime.mutationBarrier(), runtime.quoteReads().mutationBarrier());

      CashMarketQuoteV1 quote = runtime.quoteReads().quote(INSTRUMENT_ID, 0L);
      FillStagedCommitMarketStateV1 currentMarket = runtime.currentMarketState().get();
      assertEquals(currentMarket.snapshot().snapshotHash(), quote.snapshotHash().get());
      assertEquals(currentMarket.executablePrice(), quote.executablePrice());
      assertNull(runtime.quoteReads().quote(INSTRUMENT_ID, 1L));
      assertNull(runtime.quoteReads().quote("equity:unknown", 0L));
    } finally {
      runtime.close();
    }
  }

  @Test
  void buyUsesBoardLotWhileSellAllowsPartialWholeShareExit() {
    CoreSessionRuntime runtime =
        runtimeBuilderWithTicksAndLot("runtime-board-lot", TICKS_PER_DAY, 100L).build();
    try {
      OrderSubmissionCommandV1 invalidBuy =
          marketCommand(runtime, OrderSide.BUY, 1L, "board-lot-buy-one");
      assertFalse(runtime.preview(invalidBuy).available());
      assertEquals(OrderCommandStatusV1.REJECTED, runtime.submit(invalidBuy).status());

      OrderSubmissionCommandV1 boardLotBuy =
          marketCommand(runtime, OrderSide.BUY, 100L, "board-lot-buy-hundred");
      assertTrue(runtime.preview(boardLotBuy).available());
      OrderResultV1 buyResult = runtime.submit(boardLotBuy);
      assertEquals(OrderCommandStatusV1.ACCEPTED, buyResult.status());
      OrderV2 buy = buyResult.orderView().get().order();
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          runtime.executeCurrentTick(ACCOUNT_ID, buy.orderId(), "board-lot-buy-fill").status());
      assertEquals(100L, runtime.accountReads().positions(ACCOUNT_ID).get(0).signedQuantity());

      OrderSubmissionCommandV1 partialSell =
          marketCommand(runtime, OrderSide.SELL, 1L, "board-lot-sell-one");
      assertTrue(runtime.preview(partialSell).available());
      OrderResultV1 sellResult = runtime.submit(partialSell);
      assertEquals(OrderCommandStatusV1.ACCEPTED, sellResult.status());
      OrderV2 sell = sellResult.orderView().get().order();
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          runtime.executeCurrentTick(ACCOUNT_ID, sell.orderId(), "board-lot-sell-fill").status());
      assertEquals(99L, runtime.accountReads().positions(ACCOUNT_ID).get(0).signedQuantity());
    } finally {
      runtime.close();
    }
  }

  @Test
  void subCreditPartialSellUsesCashToCoverMinimumFeeAboveNotional() {
    CoreSessionRuntime runtime =
        runtimeBuilderWithTicksLotAndMark("runtime-sub-credit-sell", TICKS_PER_DAY, 100L, 5_000L)
            .withReservationPolicy(minimumFeeReservationPolicy())
            .build();
    try {
      OrderSubmissionCommandV1 boardLotBuy =
          marketCommand(runtime, OrderSide.BUY, 100L, "sub-credit-buy");
      OrderResultV1 submittedBuy = runtime.submit(boardLotBuy);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submittedBuy.status());
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          runtime
              .executeCurrentTick(
                  ACCOUNT_ID,
                  submittedBuy.orderView().get().order().orderId(),
                  "sub-credit-buy-fill")
              .status());

      OrderSubmissionCommandV1 oneShareSell =
          marketCommand(runtime, OrderSide.SELL, 1L, "sub-credit-sell");
      assertTrue(runtime.preview(oneShareSell).available());
      OrderResultV1 submittedSell = runtime.submit(oneShareSell);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submittedSell.status());
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          runtime
              .executeCurrentTick(
                  ACCOUNT_ID,
                  submittedSell.orderView().get().order().orderId(),
                  "sub-credit-sell-fill")
              .status());
      assertEquals(99L, runtime.accountReads().positions(ACCOUNT_ID).get(0).signedQuantity());
    } finally {
      runtime.close();
    }
  }

  @Test
  void executeCurrentTickBuildsCommittedFillFromCurrentBudgetsAndHashes() {
    CoreSessionRuntime runtime = newRuntime("runtime-ui-execute", null);
    try {
      OrderV2 submitted = submitBuy(runtime, "runtime-ui-order");

      // 本测试保护 UI 快捷路径契约：由 runtime 而非 dialog 从已提交状态推导 final-tick fence、
      // 流动性预算、generation、ledger version 与关联 fill ID，再进入正常 staged-commit 路径。
      OrderResultV1 result =
          runtime.executeCurrentTick(ACCOUNT_ID, submitted.orderId(), "ui-execution-1");

      assertEquals(OrderCommandStatusV1.UPDATED, result.status());
      assertEquals(OrderStatus.COMPLETED, result.orderView().get().order().status());
      assertTrue(runtime.findFillRecordByFillId("fill-ui-execution-1").isPresent());
      assertEquals(1, runtime.accountReads().positions(ACCOUNT_ID).size());

      CoreSessionRuntimeSnapshotV1 committed = runtime.captureStateSnapshot();
      OrderResultV1 replayed =
          runtime.executeCurrentTick(ACCOUNT_ID, submitted.orderId(), "ui-execution-1");
      assertEquals(OrderCommandStatusV1.REPLAYED, replayed.status());
      assertEquals(committed, runtime.captureStateSnapshot());

      OrderResultV1 terminal =
          runtime.executeCurrentTick(ACCOUNT_ID, submitted.orderId(), "ui-execution-new");
      assertEquals(OrderCommandStatusV1.REJECTED, terminal.status());
      assertEquals(OrderReasonCode.TERMINAL_ORDER, terminal.reasonCode().orElse(null));
      assertEquals(committed, runtime.captureStateSnapshot());
    } finally {
      runtime.close();
    }
  }

  @Test
  void marketBuyAndSellSurviveDirectSnapshotWithoutDoubleSettlement() {
    CoreSessionRuntime source = newRuntime("runtime-buy-sell-restore", null);
    CoreSessionRuntimeSnapshotV1 snapshot;
    SessionRuntimeRestoreJournalV1 journal;
    Money cashAfterSell;
    try {
      OrderV2 buy = submitMarketOrder(source, OrderSide.BUY, 10L, "buy-sell-restore-buy");
      OrderResultV1 buyResult =
          source.executeCurrentTick(ACCOUNT_ID, buy.orderId(), "buy-sell-restore-buy-fill");
      assertEquals(OrderCommandStatusV1.UPDATED, buyResult.status());
      assertEquals(OrderStatus.COMPLETED, buyResult.orderView().get().order().status());
      FillStagedCommitMarketStateV1 afterBuy = source.currentMarketState().get();
      assertEquals(0L, afterBuy.snapshot().tick());
      assertEquals(1L, afterBuy.dayState().tickCursor());
      assertEquals(10L, afterBuy.dayState().dailyPlayerConsumed().units());
      assertEquals(10L, afterBuy.snapshot().dailyPlayerConsumed().units());
      assertEquals(afterBuy.dayState().tickBudget().get(0), afterBuy.snapshot().tickBudget());
      assertEquals(1L, afterBuy.dayState().lastCommittedFillSeq());
      assertEquals(1L, afterBuy.impactState().lastFillSeq());

      // 卖出只能使用新提交 tick 的报价。本测试保护终端使用的同一时钟契约，禁止在 tick 0 伪造
      // 第二份报价。
      OrderV2 sell = submitMarketOrder(source, OrderSide.SELL, 10L, "buy-sell-restore-sell");
      OrderResultV1 sellResult =
          source.executeCurrentTick(ACCOUNT_ID, sell.orderId(), "buy-sell-restore-sell-fill");
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          sellResult.status(),
          sellResult.reasonCode().map(Enum::name).orElse("no-reason"));
      assertEquals(OrderStatus.COMPLETED, sellResult.orderView().get().order().status());
      assertEquals(1L, source.currentMarketState().get().snapshot().tick());
      assertEquals(2L, source.currentMarketState().get().dayState().tickCursor());

      CashAccountSnapshotV1 account = source.accountReads().snapshot(ACCOUNT_ID);
      assertEquals(Money.zero(), account.orderReserved());
      assertTrue(source.orderReads().activeOrders(ACCOUNT_ID).isEmpty());
      assertEquals(2, source.captureStateSnapshot().fills().records().size());
      cashAfterSell = account.cashFree();
      snapshot = source.captureStateSnapshot();
      journal = source.captureRestoreJournal();
      assertEquals(5, journal.entries().size());
    } finally {
      source.close();
    }

    CoreSessionRuntime restored =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(snapshot)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(snapshot, restored.captureStateSnapshot());
      assertEquals(cashAfterSell, restored.accountReads().snapshot(ACCOUNT_ID).cashFree());
      assertTrue(restored.orderReads().activeOrders(ACCOUNT_ID).isEmpty());
      assertTrue(restored.findFillRecordByFillId("fill-buy-sell-restore-buy-fill").isPresent());
      assertTrue(restored.findFillRecordByFillId("fill-buy-sell-restore-sell-fill").isPresent());
    } finally {
      restored.close();
    }

    SessionRuntimeRestoreJournalV1 decoded =
        SessionRuntimeRestoreJournalCodec.decode(SessionRuntimeRestoreJournalCodec.encode(journal));
    CoreSessionRuntime semanticRestore =
        runtimeBuilder("runtime-buy-sell-restore", null).withRestoreJournal(decoded).build();
    try {
      assertEquals(snapshot, semanticRestore.captureStateSnapshot());
      assertEquals(cashAfterSell, semanticRestore.accountReads().snapshot(ACCOUNT_ID).cashFree());
    } finally {
      semanticRestore.close();
    }
  }

  @Test
  void dayOrderExpiresCleanlyAfterTheLastAvailableTick() {
    CoreSessionRuntime runtime = runtimeBuilderWithTicks("runtime-day-expiry", 1).build();
    try {
      OrderV2 first =
          submitMarketOrder(runtime, OrderSide.BUY, 1L, TimeInForce.DAY, "day-expiry-first");
      OrderResultV1 firstResult =
          runtime.executeCurrentTick(ACCOUNT_ID, first.orderId(), "day-expiry-first-fill");
      assertEquals(OrderCommandStatusV1.UPDATED, firstResult.status());

      OrderV2 second =
          submitMarketOrder(runtime, OrderSide.BUY, 1L, TimeInForce.DAY, "day-expiry-second");
      OrderResultV1 expired =
          runtime.executeCurrentTick(ACCOUNT_ID, second.orderId(), "day-expiry-second-attempt");

      assertEquals(OrderCommandStatusV1.EXPIRED, expired.status());
      assertEquals(OrderStatus.EXPIRED, expired.orderView().get().order().status());
      assertTrue(runtime.orderReads().activeOrders(ACCOUNT_ID).isEmpty());
      assertEquals(Money.zero(), runtime.accountReads().snapshot(ACCOUNT_ID).orderReserved());
    } finally {
      runtime.close();
    }
  }

  @Test
  void dayOrderAtLastLiquidityTickNeverReturnsInvalidCommand() {
    CoreSessionRuntime runtime = runtimeBuilderWithTicks("runtime-final-liquidity-day", 12).build();
    try {
      for (int tick = 1; tick < 12; tick++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      OrderV2 order =
          submitMarketOrder(runtime, OrderSide.BUY, 1L, TimeInForce.DAY, "final-liquidity-day");
      OrderResultV1 result =
          runtime.executeCurrentTick(ACCOUNT_ID, order.orderId(), "final-liquidity-day-execute");

      assertNotEquals(OrderCommandStatusV1.REJECTED, result.status());
      assertTrue(
          result.status() == OrderCommandStatusV1.UPDATED
              || result.status() == OrderCommandStatusV1.EXPIRED
              || result.status() == OrderCommandStatusV1.REPLAYED);
    } finally {
      runtime.close();
    }
  }

  @Test
  void subCreditPriceWithProductionFeeStillExecutesAtFinalTick() {
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId("runtime-sub-credit-final-tick")
            .withGenerationId(GENERATION)
            .withInitialMarketState(marketState(12, 899L))
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(
                new OrderReservationPolicyV1(
                    "runtime-reservation-production-fee-v1",
                    RateBps.ofMinorUnits(1L),
                    RateBps.ofMinorUnits(1L),
                    RateBps.ofMinorUnits(1L),
                    Money.ofCredits(1L)))
            .withOpeningTransactions(
                Arrays.asList(openingTransaction("runtime-sub-credit-final-tick")))
            .build();
    try {
      for (int tick = 1; tick < 12; tick++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      OrderV2 order =
          submitMarketOrder(runtime, OrderSide.BUY, 1L, TimeInForce.DAY, "sub-credit-final-tick");
      OrderResultV1 result =
          runtime.executeCurrentTick(ACCOUNT_ID, order.orderId(), "sub-credit-final-tick-execute");

      assertNotEquals(OrderCommandStatusV1.REJECTED, result.status());
      assertEquals(1, runtime.accountReads().positions(ACCOUNT_ID).size());
    } finally {
      runtime.close();
    }
  }

  @Test
  void closesTheLastCommittedTickAndRestoresTheDayEndSnapshot() {
    CoreSessionRuntime runtime = runtimeBuilderWithTicks("runtime-day-close", 8).build();
    CoreSessionRuntimeSnapshotV1 snapshot;
    SessionRuntimeRestoreJournalV1 journal;
    FillStagedCommitMarketStateV1 beforeClose;
    try {
      for (int tick = 1; tick < TICKS_PER_DAY; tick++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      beforeClose = runtime.currentMarketState().get();
      assertEquals(TICKS_PER_DAY - 1L, beforeClose.snapshot().tick());

      assertTrue(runtime.closeTradingDay());
      FillStagedCommitMarketStateV1 afterClose = runtime.currentMarketState().get();
      assertEquals(beforeClose.snapshot().tick(), afterClose.snapshot().tick());
      assertEquals(beforeClose.snapshot().bid(), afterClose.snapshot().bid());
      assertEquals(beforeClose.snapshot().ask(), afterClose.snapshot().ask());
      assertEquals(TICKS_PER_DAY, afterClose.dayState().tickCursor());
      assertFalse(runtime.closeTradingDay());

      snapshot = runtime.captureStateSnapshot();
      journal = runtime.captureRestoreJournal();
      assertEquals(
          SessionRuntimeRestoreJournalEntryKindV1.CLOSE_MARKET_DAY,
          journal.entries().get(journal.entries().size() - 1).kind());
      assertEquals(
          journal,
          SessionRuntimeRestoreJournalCodec.decode(
              SessionRuntimeRestoreJournalCodec.encode(journal)));
    } finally {
      runtime.close();
    }

    CoreSessionRuntime direct =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(snapshot)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(snapshot, direct.captureStateSnapshot());
      assertEquals(TICKS_PER_DAY, direct.currentMarketState().get().dayState().tickCursor());
    } finally {
      direct.close();
    }

    CoreSessionRuntime semantic =
        runtimeBuilderWithTicks("runtime-day-close", 8).withRestoreJournal(journal).build();
    try {
      assertEquals(snapshot, semantic.captureStateSnapshot());
    } finally {
      semantic.close();
    }
  }

  @Test
  void coherentReadSnapshotCapturesAccountPositionsOrdersAndMarketTogether() {
    CoreSessionRuntime runtime = newRuntime("runtime-read-snapshot", null);
    try {
      OrderV2 submitted = submitBuy(runtime, "read-snapshot-order");
      CoreSessionRuntimeReadSnapshotV1 pending = runtime.readSnapshot(ACCOUNT_ID);

      assertEquals(runtime.identity(), pending.identity());
      assertEquals(ACCOUNT_ID, pending.account().accountId());
      assertTrue(pending.positions().isEmpty());
      assertEquals(1, pending.activeOrders().size());
      assertEquals(submitted.orderId(), pending.activeOrders().get(0).order().orderId());
      assertTrue(pending.fills().isEmpty());
      assertTrue(pending.marketState().isPresent());
      assertEquals(runtime.currentMarketState().get(), pending.marketState().get());

      OrderResultV1 result =
          runtime.processTick(fillCommand(runtime, submitted, "read-snapshot-fill"));
      assertEquals(OrderCommandStatusV1.UPDATED, result.status());
      CoreSessionRuntimeReadSnapshotV1 filled = runtime.readSnapshot(ACCOUNT_ID);
      assertEquals(1, filled.positions().size());
      assertTrue(filled.activeOrders().isEmpty());
      assertEquals(1, filled.fills().size());
      assertEquals("fill-read-snapshot-fill", filled.fills().get(0).fillId());
      assertThrows(UnsupportedOperationException.class, () -> pending.positions().clear());
      assertThrows(UnsupportedOperationException.class, () -> pending.activeOrders().clear());
      assertThrows(UnsupportedOperationException.class, () -> pending.fills().clear());
    } finally {
      runtime.close();
    }
  }

  @Test
  void playerRiskPolicyDrivesCommittedRiskReadSnapshot() {
    StockRiskPolicyV1 policy =
        new StockRiskPolicyV1(
            "runtime-player-risk-v1",
            RatePpm.ofUnitInterval(500_000L),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(350_000L),
            RatePpm.ofUnitInterval(230_000L),
            RatePpm.ofUnitInterval(400_000L),
            2L);
    CoreSessionRuntime runtime =
        runtimeBuilder("runtime-player-risk", null).withRiskPolicy(policy).build();
    try {
      OrderV2 submitted = submitBuy(runtime, "player-risk-order");
      OrderResultV1 result =
          runtime.processTick(fillCommand(runtime, submitted, "player-risk-fill"));
      assertEquals(OrderCommandStatusV1.UPDATED, result.status());

      assertEquals(
          policy, runtime.readSnapshot(ACCOUNT_ID).riskResult().get().snapshot().get().policy());
    } finally {
      runtime.close();
    }
  }

  @Test
  void separateBuildsShareNoStateBarrierOrComponentIdentity() {
    CoreSessionRuntime first = newRuntime("runtime-a", null);
    CoreSessionRuntime second = newRuntime("runtime-b", null);
    try {
      submitBuy(first, "runtime-isolation-order");

      assertEquals(1, first.orderReads().activeOrders(ACCOUNT_ID).size());
      assertTrue(second.orderReads().activeOrders(ACCOUNT_ID).isEmpty());
      assertEquals(1L, second.accountReads().snapshot(ACCOUNT_ID).ledgerVersion().value());
      assertNotSame(first.mutationBarrier(), second.mutationBarrier());
      assertNotSame(
          first.identity().componentId(SessionRuntimeComponentV1.LEDGER),
          second.identity().componentId(SessionRuntimeComponentV1.LEDGER));
      assertFalse(first.identity().equals(second.identity()));
    } finally {
      first.close();
      second.close();
    }
  }

  @Test
  void finalPublicationFaultsLeaveTheWholeRuntimeUnchanged() {
    for (FillStagedCommitFaultPointV1 point :
        new FillStagedCommitFaultPointV1[] {
          FillStagedCommitFaultPointV1.AFTER_MARKET_PUBLISH,
          FillStagedCommitFaultPointV1.AFTER_ATTRIBUTION_PUBLISH,
          FillStagedCommitFaultPointV1.AFTER_JOURNAL_PUBLISH,
          FillStagedCommitFaultPointV1.AFTER_ADDITIONAL_OWNER_PUBLISH,
          FillStagedCommitFaultPointV1.BEFORE_FINAL_PUBLISH
        }) {
      CoreSessionRuntime runtime = newRuntime("runtime-fault-" + point.name(), new FaultAt(point));
      try {
        OrderV2 submitted = submitBuy(runtime, "fault-order-" + point.name());
        CashTradingTickCommandV1 fill =
            fillCommand(runtime, submitted, "fault-fill-" + point.name());
        SessionRuntimeSnapshotIdentityV1 before = runtime.snapshotIdentity(ACCOUNT_ID);
        OrderReadViewV1 orderBefore =
            runtime.orderReads().read(ACCOUNT_ID, submitted.orderId()).get();
        FillStagedCommitMarketStateV1 marketBefore = runtime.currentMarketState().get();

        OrderResultV1 result = runtime.processTick(fill);

        assertEquals(OrderCommandStatusV1.REJECTED, result.status());
        assertFalse(result.recoveryEvidence().isPresent());
        assertEquals(before, runtime.snapshotIdentity(ACCOUNT_ID));
        OrderReadViewV1 orderAfter =
            runtime.orderReads().read(ACCOUNT_ID, submitted.orderId()).get();
        assertEquals(orderBefore.order(), orderAfter.order());
        assertEquals(orderBefore.reservation(), orderAfter.reservation());
        assertEquals(orderBefore.events(), orderAfter.events());
        assertTrue(runtime.accountReads().positions(ACCOUNT_ID).isEmpty());
        assertEquals(marketBefore, runtime.currentMarketState().get());
        assertFalse(runtime.findFillRecordByFillId(fill.fillId()).isPresent());
      } finally {
        runtime.close();
      }
    }
  }

  @Test
  void builderIsSingleUseAndClosedRuntimeGuardsRetainedReadPorts() {
    CoreSessionRuntime.Builder builder = runtimeBuilder("runtime-lifecycle", null);
    CoreSessionRuntime runtime = builder.build();
    CashAccountReadModelPort retainedAccounts = runtime.accountReads();
    SessionRuntimeOrderReadPortV1 retainedOrders = runtime.orderReads();
    SessionRuntimeQuotePortV1 retainedQuotes = runtime.quoteReads();

    assertThrows(IllegalStateException.class, builder::build);
    runtime.close();
    runtime.close();

    assertTrue(runtime.isClosed());
    assertThrows(IllegalStateException.class, () -> retainedAccounts.snapshot(ACCOUNT_ID));
    assertThrows(
        IllegalStateException.class, () -> retainedOrders.read(ACCOUNT_ID, "missing-order"));
    assertThrows(IllegalStateException.class, () -> retainedQuotes.quote(INSTRUMENT_ID, 0L));
  }

  @Test
  void restoreJournalReplaysCommittedFillAndSupportsFurtherMutation() {
    CoreSessionRuntime source = newRuntime("runtime-restore", null);
    SessionRuntimeSnapshotIdentityV1 expectedIdentity;
    SessionRuntimeRestoreJournalV1 journal;
    try {
      OrderV2 submitted = submitBuy(source, "restore-order");
      OrderResultV1 fill = source.processTick(fillCommand(source, submitted, "restore-fill"));
      assertEquals(OrderCommandStatusV1.UPDATED, fill.status());
      expectedIdentity = source.snapshotIdentity(ACCOUNT_ID);
      journal = source.captureRestoreJournal();
      assertEquals(2, journal.entries().size());
    } finally {
      source.close();
    }

    SessionRuntimeRestoreJournalV1 decoded =
        SessionRuntimeRestoreJournalCodec.decode(SessionRuntimeRestoreJournalCodec.encode(journal));
    CoreSessionRuntime restored =
        runtimeBuilder("runtime-restore", null).withRestoreJournal(decoded).build();
    try {
      assertEquals(expectedIdentity, restored.snapshotIdentity(ACCOUNT_ID));
      assertEquals(1, restored.accountReads().positions(ACCOUNT_ID).size());
      assertTrue(restored.findFillRecordByFillId("fill-restore-fill").isPresent());
      assertEquals(decoded, restored.captureRestoreJournal());

      submitBuy(restored, "restore-next-order");
      assertEquals(3, restored.captureRestoreJournal().entries().size());
    } finally {
      restored.close();
    }
  }

  @Test
  void directStateSnapshotRestoresCrossOwnerStateAndSupportsFurtherMutation() {
    CoreSessionRuntime source = newRuntime("runtime-direct-snapshot", null);
    CoreSessionRuntimeSnapshotV1 snapshot;
    try {
      OrderV2 submitted = submitBuy(source, "direct-snapshot-order");
      OrderResultV1 fill =
          source.processTick(fillCommand(source, submitted, "direct-snapshot-fill"));
      assertEquals(OrderCommandStatusV1.UPDATED, fill.status());
      snapshot = source.captureStateSnapshot();
      assertEquals(snapshot, source.captureStateSnapshot());
    } finally {
      source.close();
    }

    CoreSessionRuntime restored =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(snapshot)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(snapshot, restored.captureStateSnapshot());
      assertEquals(snapshot.stateHash(), restored.captureStateSnapshot().stateHash());
      assertEquals(1, restored.accountReads().positions(ACCOUNT_ID).size());
      assertTrue(restored.findFillRecordByFillId("fill-direct-snapshot-fill").isPresent());
      submitBuy(restored, "direct-snapshot-next-order");
      assertEquals(1, restored.orderReads().activeOrders(ACCOUNT_ID).size());
    } finally {
      restored.close();
    }
  }

  @Test
  void coreSnapshotRejectsHeldBuyReservationWithoutReservationLedgerTransaction() {
    CoreSessionRuntime runtime = newRuntime("runtime-reservation-closure", null);
    try {
      submitBuy(runtime, "reservation-closure-order");
      CoreSessionRuntimeSnapshotV1 snapshot = runtime.captureStateSnapshot();
      RuntimeLedgerSnapshotV1 emptyLedger = new RuntimeLedgerSnapshotV1(Collections.emptyMap());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              new CoreSessionRuntimeSnapshotV1(
                  snapshot.runtimeId(),
                  snapshot.generationId(),
                  snapshot.componentIds(),
                  snapshot.compositionHash(),
                  snapshot.impactTransitionPolicy(),
                  snapshot.reservationPolicy(),
                  emptyLedger,
                  snapshot.positions(),
                  snapshot.orders(),
                  snapshot.fills()));
    } finally {
      runtime.close();
    }
  }

  @Test
  void restoreJournalRejectsDifferentCompositionBeforeMutation() {
    CoreSessionRuntime source = newRuntime("runtime-source", null);
    SessionRuntimeRestoreJournalV1 journal;
    try {
      journal = source.captureRestoreJournal();
    } finally {
      source.close();
    }

    assertThrows(
        IllegalArgumentException.class,
        () -> runtimeBuilder("runtime-other", null).withRestoreJournal(journal).build());
  }

  @Test
  void restoreJournalExcludesRejectedAndReplayedCommands() {
    CoreSessionRuntime runtime = newRuntime("runtime-journal-filter", null);
    try {
      OrderSubmissionCommandV1 tooLarge =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(2_000L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "too-large",
              0L);
      assertEquals(OrderCommandStatusV1.REJECTED, runtime.submit(tooLarge).status());

      OrderSubmissionCommandV1 accepted =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(10L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "journal-once",
              0L);
      assertEquals(OrderCommandStatusV1.ACCEPTED, runtime.submit(accepted).status());
      assertEquals(OrderCommandStatusV1.REPLAYED, runtime.submit(accepted).status());
      assertEquals(1, runtime.captureRestoreJournal().entries().size());
    } finally {
      runtime.close();
    }
  }

  @Test
  void stalePreviewTickCanBeRequotedToTheCurrentCommittedTick() {
    CoreSessionRuntime runtime = newRuntime("runtime-requote-preview", null);
    try {
      long originalTick = runtime.currentMarketState().get().snapshot().tick();
      OrderSubmissionCommandV1 stale =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "requote-preview",
              originalTick);
      assertTrue(runtime.preview(stale).available());
      assertTrue(runtime.advanceToNextExecutionTick());

      OrderResultV1 staleResult = runtime.submit(stale);
      assertEquals(OrderCommandStatusV1.REJECTED, staleResult.status());
      assertEquals(
          OrderReasonCode.INVALID_COMMAND,
          staleResult.reasonCode().orElseThrow(AssertionError::new));

      long currentTick = runtime.currentMarketState().get().snapshot().tick();
      OrderSubmissionCommandV1 refreshed =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "requote-preview",
              currentTick);
      assertTrue(runtime.preview(refreshed).available());
      assertEquals(OrderCommandStatusV1.ACCEPTED, runtime.submit(refreshed).status());
    } finally {
      runtime.close();
    }
  }

  @Test
  void recoveryRequiredLatchBlocksCapturePreviewAndFurtherMutation() {
    CoreSessionRuntime runtime = newRuntime("runtime-recovery-lock", null);
    try {
      runtime.lockRestoreForTest("fill=uncertain");
      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(10L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "locked-after-recovery",
              0L);

      assertFalse(runtime.preview(command).available());
      assertEquals(
          org.sectorbourse.contracts.order.OrderReasonCode.RECOVERY_REQUIRED,
          runtime.preview(command).reasonCode().get());
      assertEquals(OrderCommandStatusV1.RECOVERY_REQUIRED, runtime.submit(command).status());
      assertThrows(IllegalStateException.class, runtime::captureRestoreJournal);
    } finally {
      runtime.close();
    }
  }

  @Test
  void nullCommandsRemainRejectedWithoutGrowingRestoreJournal() {
    CoreSessionRuntime runtime = newRuntime("runtime-null-command", null);
    try {
      assertEquals(OrderCommandStatusV1.REJECTED, runtime.submit(null).status());
      assertEquals(OrderCommandStatusV1.REJECTED, runtime.cancel(null).status());
      assertEquals(OrderCommandStatusV1.REJECTED, runtime.processTick(null).status());
      assertTrue(runtime.captureRestoreJournal().entries().isEmpty());
    } finally {
      runtime.close();
    }
  }

  @Test
  void repeatedCancellationWithNewKeyDoesNotDuplicateJournalEntry() {
    CoreSessionRuntime runtime = newRuntime("runtime-cancel-noop", null);
    try {
      OrderV2 order = submitBuy(runtime, "cancel-noop-submit");
      OrderCancelCommandV1 first =
          new OrderCancelCommandV1(
              ACCOUNT_ID,
              order.orderId(),
              order.version(),
              OrderStatus.CANCELLED,
              org.sectorbourse.contracts.order.OrderReasonCode.USER_CANCELLED,
              1L,
              GENERATION,
              "cancel-noop-first");
      OrderResultV1 firstResult = runtime.cancel(first);
      assertEquals(OrderCommandStatusV1.CANCELLED, firstResult.status());
      long cancelledVersion = firstResult.orderView().get().order().version();
      assertEquals(2, runtime.captureRestoreJournal().entries().size());

      OrderResultV1 duplicateSameCommand = runtime.cancel(first);
      assertEquals(OrderCommandStatusV1.CANCELLED, duplicateSameCommand.status());
      assertEquals(2, runtime.captureRestoreJournal().entries().size());

      OrderCancelCommandV1 repeated =
          new OrderCancelCommandV1(
              ACCOUNT_ID,
              order.orderId(),
              cancelledVersion,
              OrderStatus.CANCELLED,
              org.sectorbourse.contracts.order.OrderReasonCode.USER_CANCELLED,
              2L,
              GENERATION,
              "cancel-noop-second");
      OrderResultV1 repeatedResult = runtime.cancel(repeated);
      assertEquals(OrderCommandStatusV1.CANCELLED, repeatedResult.status());
      assertEquals(2, runtime.captureRestoreJournal().entries().size());
    } finally {
      runtime.close();
    }
  }

  /** 使用生产 seed transaction 构建独立 runtime。 */
  private static CoreSessionRuntime newRuntime(
      String runtimeId, FillStagedCommitFaultInjectorV1 fillFaultInjector) {
    return runtimeBuilder(runtimeId, fillFaultInjector).build();
  }

  /** 创建已配置的一次性 builder。 */
  private static CoreSessionRuntime.Builder runtimeBuilder(
      String runtimeId, FillStagedCommitFaultInjectorV1 fillFaultInjector) {
    return runtimeBuilderWithTicks(runtimeId, TICKS_PER_DAY, fillFaultInjector);
  }

  /** 使用显式单日 tick 数创建 runtime builder。 */
  private static CoreSessionRuntime.Builder runtimeBuilderWithTicks(
      String runtimeId, int ticksPerDay) {
    return runtimeBuilderWithTicks(runtimeId, ticksPerDay, null);
  }

  /** 使用显式 tick 数创建已配置一次性 builder。 */
  private static CoreSessionRuntime.Builder runtimeBuilderWithTicks(
      String runtimeId, int ticksPerDay, FillStagedCommitFaultInjectorV1 fillFaultInjector) {
    return runtimeBuilderWithTicksAndLot(runtimeId, ticksPerDay, 1L, fillFaultInjector);
  }

  /** 使用显式每手股数创建订单数量测试 runtime。 */
  private static CoreSessionRuntime.Builder runtimeBuilderWithTicksAndLot(
      String runtimeId, int ticksPerDay, long boardLotSize) {
    return runtimeBuilderWithTicksAndLot(runtimeId, ticksPerDay, boardLotSize, null);
  }

  private static CoreSessionRuntime.Builder runtimeBuilderWithTicksLotAndMark(
      String runtimeId, int ticksPerDay, long boardLotSize, long cleanMarkRaw) {
    return runtimeBuilder(
        runtimeId, ticksPerDay, marketState(ticksPerDay, cleanMarkRaw, boardLotSize));
  }

  /** 使用显式每手股数和可选故障注入器创建 runtime。 */
  private static CoreSessionRuntime.Builder runtimeBuilderWithTicksAndLot(
      String runtimeId,
      int ticksPerDay,
      long boardLotSize,
      FillStagedCommitFaultInjectorV1 fillFaultInjector) {
    CoreSessionRuntime.Builder builder =
        runtimeBuilder(runtimeId, ticksPerDay, marketState(ticksPerDay, 100_000L, boardLotSize));
    if (fillFaultInjector != null) {
      builder.withFillFaultInjectorForTest(fillFaultInjector);
    }
    return builder;
  }

  private static CoreSessionRuntime.Builder runtimeBuilder(
      String runtimeId, int ticksPerDay, FillStagedCommitMarketStateV1 marketState) {
    CoreSessionRuntime.Builder builder =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId(runtimeId)
            .withGenerationId(GENERATION)
            .withInitialMarketState(marketState)
            .withStockRiskEvaluationPort(TestStockRiskEvaluationPorts.closedOracle())
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(reservationPolicy())
            .withOpeningTransactions(Arrays.asList(openingTransaction(runtimeId)));
    return builder;
  }

  /** 提交一笔由期初 transaction 提供资金的 market 买入。 */
  private static OrderV2 submitBuy(CoreSessionRuntime runtime, String idempotencyKey) {
    return submitMarketOrder(runtime, OrderSide.BUY, 10L, idempotencyKey);
  }

  /** 在当前已提交 tick 提交一笔 market 订单。 */
  private static OrderV2 submitMarketOrder(
      CoreSessionRuntime runtime, OrderSide side, long quantity, String idempotencyKey) {
    return submitMarketOrder(runtime, side, quantity, TimeInForce.GTC, idempotencyKey);
  }

  /** 在当前 tick 提交带显式有效期的 market 订单。 */
  private static OrderV2 submitMarketOrder(
      CoreSessionRuntime runtime,
      OrderSide side,
      long quantity,
      TimeInForce timeInForce,
      String idempotencyKey) {
    OrderSubmissionCommandV1 command =
        marketCommand(runtime, side, quantity, timeInForce, idempotencyKey);
    OrderResultV1 result = runtime.submit(command);
    assertEquals(OrderCommandStatusV1.ACCEPTED, result.status());
    return result.orderView().get().order();
  }

  private static OrderSubmissionCommandV1 marketCommand(
      CoreSessionRuntime runtime, OrderSide side, long quantity, String idempotencyKey) {
    return marketCommand(runtime, side, quantity, TimeInForce.GTC, idempotencyKey);
  }

  private static OrderSubmissionCommandV1 marketCommand(
      CoreSessionRuntime runtime,
      OrderSide side,
      long quantity,
      TimeInForce timeInForce,
      String idempotencyKey) {
    long tick = runtime.currentMarketState().get().snapshot().tick();
    return new OrderSubmissionCommandV1(
        ACCOUNT_ID,
        INSTRUMENT_ID,
        OrderType.MARKET,
        side,
        Quantity.ofUnits(quantity),
        null,
        null,
        null,
        timeInForce,
        GENERATION,
        idempotencyKey,
        tick);
  }

  /** 基于当前已提交市场创建精确 tick 与 fill 身份。 */
  private static CashTradingTickCommandV1 fillCommand(
      CoreSessionRuntime runtime, OrderV2 order, String suffix) {
    FillStagedCommitMarketStateV1 market = runtime.currentMarketState().get();
    long expectedLedgerVersion =
        runtime.accountReads().snapshot(ACCOUNT_ID).ledgerVersion().value();
    return new CashTradingTickCommandV1(
        ACCOUNT_ID,
        order.orderId(),
        order.version(),
        GENERATION,
        expectedLedgerVersion,
        DAY_ID,
        0L,
        ExecutionDayTickFenceV1.WITHIN_DAY,
        Quantity.ofUnits(10L),
        Quantity.ofUnits(10L),
        Quantity.ofUnits(1L),
        market.snapshot().participantLiquidityInputHash(),
        market.snapshot().marketBaseSnapshotHash(),
        "tx-" + suffix,
        "tx-idem-" + suffix,
        "fill-" + suffix,
        0L);
  }

  /** 创建一条平衡期初余额 transaction。 */
  private static LedgerTransaction openingTransaction(String runtimeId) {
    Money amount = Money.ofCredits(10_000L);
    return new LedgerTransaction(
        "seed-" + runtimeId,
        ACCOUNT_ID,
        "seed-idem-" + runtimeId,
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "core-session-runtime/opening",
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }

  /** 创建 runtime 使用的受信任预占策略。 */
  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "runtime-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static OrderReservationPolicyV1 minimumFeeReservationPolicy() {
    return new OrderReservationPolicyV1(
        "runtime-minimum-fee-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.ofCredits(1L));
  }

  /** 创建 runtime 使用的已提交 impact 策略。 */
  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  /** 使用指定 clean mark 创建完整已提交市场状态。 */
  private static FillStagedCommitMarketStateV1 marketState(int ticksPerDay, long cleanMarkRaw) {
    return marketState(ticksPerDay, cleanMarkRaw, 1L);
  }

  /** 使用显式每手股数，便于测试 runtime 数量边界。 */
  private static FillStagedCommitMarketStateV1 marketState(
      int ticksPerDay, long cleanMarkRaw, long boardLotSize) {
    long dailyBudget = Math.multiplyExact((long) ticksPerDay, 100L);
    List<Quantity> cumulative = new ArrayList<Quantity>(ticksPerDay);
    List<Quantity> budgets = new ArrayList<Quantity>(ticksPerDay);
    List<Quantity> consumed = new ArrayList<Quantity>(ticksPerDay);
    for (int index = 0; index < ticksPerDay; index++) {
      budgets.add(Quantity.ofUnits(100L));
      cumulative.add(Quantity.ofUnits((long) (index + 1) * 100L));
      consumed.add(Quantity.ofUnits(0L));
    }
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            INSTRUMENT_ID,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            "market-math-v1",
            1L);
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            INSTRUMENT_ID,
            DAY_ID,
            GENERATION.value(),
            1L,
            repeat('c'),
            "open-input",
            repeat('f'),
            Quantity.ofUnits(dailyBudget),
            ticksPerDay,
            1L,
            repeat('d'),
            cumulative,
            budgets,
            repeat('e'),
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(dailyBudget),
            Quantity.ofUnits(0L),
            consumed,
            0L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            INSTRUMENT_ID,
            0L,
            DAY_ID,
            GENERATION.value(),
            Price.ofRaw(cleanMarkRaw),
            Price.ofRaw(Math.max(1L, cleanMarkRaw - 10L)),
            Price.ofRaw(Math.min(Price.MAX_RAW, cleanMarkRaw + 10L)),
            RateBps.ofMinorUnits(10L),
            RateBps.ofMinorUnits(10L),
            Quantity.ofUnits(boardLotSize),
            Quantity.ofUnits(dailyBudget),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(dailyBudget),
            Quantity.ofUnits(0L),
            impact.permanentImpact(),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            impact.inventoryPressureBps(),
            RateBps.ofMinorUnits(100L),
            impact.stateVersion(),
            impact.impactStateHash(),
            1L,
            repeat('c'),
            repeat('b'),
            "open-input",
            repeat('f'),
            "liquidity-input",
            repeat('a'),
            1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        Price.ofRaw(cleanMarkRaw));
  }

  /** 创建一个重复字符的小写 SHA-256 夹具哈希。 */
  private static String repeat(char character) {
    StringBuilder value = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      value.append(character);
    }
    return value.toString();
  }

  /** 在精确最终发布点抛异常。 */
  private static final class FaultAt implements FillStagedCommitFaultInjectorV1 {
    /** 目标故障点。 */
    private final FillStagedCommitFaultPointV1 target;

    /** 创建故障注入器。 */
    private FaultAt(FillStagedCommitFaultPointV1 target) {
      this.target = target;
    }

    /** 到达目标点时抛异常。 */
    @Override
    public void check(FillStagedCommitFaultPointV1 point) {
      if (point == target) {
        throw new IllegalStateException("injected " + point);
      }
    }
  }
}
