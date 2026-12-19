/*
 * 职责：用于执行计划的确定性排序、数量、保护和剩余测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.ExecutionPlanResultV1;
import org.sectorbourse.contracts.execution.ExecutionProjectionReasonCode;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderRiskPriority;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderSortKeyV1;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.RemainderAction;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 用于执行计划的确定性排序、数量、保护和剩余测试。 */
class ExecutionProjectionPlannerTest {
  /** 夹具一代。 */
  private static final GenerationId GENERATION = new GenerationId("0000000001");

  /** 参与者输入哈希固定装置。 */
  private static final String PARTICIPANT_HASH = hash('a');

  /** 市场基础哈希夹具。 */
  private static final String BASE_HASH = hash('b');

  /** 正在测试的无状态规划器。 */
  private final ExecutionProjectionPlanner planner = new ExecutionProjectionPlanner();

  @Test
  void sortUsesRiskPriceCreationSequenceAndOrderIdDeterministically() {
    ExecutionIntentV1 risk =
        intent(
            "risk",
            OrderRiskPriority.RISK_REDUCTION,
            OrderSide.BUY,
            Price.ofRaw(300L),
            0L,
            1L,
            "risk");
    ExecutionIntentV1 cheap =
        intent(
            "cheap", OrderRiskPriority.NORMAL, OrderSide.BUY, Price.ofRaw(100L), 4L, 1L, "cheap");
    ExecutionIntentV1 earlier =
        intent(
            "earlier",
            OrderRiskPriority.NORMAL,
            OrderSide.BUY,
            Price.ofRaw(200L),
            0L,
            2L,
            "earlier");
    ExecutionIntentV1 lowerSequence =
        intent(
            "sequence",
            OrderRiskPriority.NORMAL,
            OrderSide.BUY,
            Price.ofRaw(200L),
            1L,
            1L,
            "sequence");
    ExecutionIntentV1 orderIdTieBreak =
        intent(
            "order-id",
            OrderRiskPriority.NORMAL,
            OrderSide.BUY,
            Price.ofRaw(200L),
            2L,
            1L,
            "z-order");
    List<ExecutionIntentV1> shuffled =
        new ArrayList<ExecutionIntentV1>(
            Arrays.asList(orderIdTieBreak, cheap, lowerSequence, risk, earlier));

    List<ExecutionIntentV1> ordered = planner.sort(shuffled);

    assertEquals(Arrays.asList("risk", "cheap", "earlier", "sequence", "order-id"), ids(ordered));
    assertEquals(Arrays.asList("order-id", "cheap", "sequence", "risk", "earlier"), ids(shuffled));
  }

  @Test
  void sortRejectsSameRiskPriceCreatedAndSequenceEvenWhenOrderIdsDiffer() {
    ExecutionIntentV1 first =
        intent(
            "first", OrderRiskPriority.NORMAL, OrderSide.BUY, Price.ofRaw(100L), 1L, 1L, "a-order");
    ExecutionIntentV1 second =
        intent(
            "second",
            OrderRiskPriority.NORMAL,
            OrderSide.BUY,
            Price.ofRaw(100L),
            1L,
            1L,
            "z-order");

    assertThrows(IllegalArgumentException.class, () -> planner.sort(Arrays.asList(first, second)));
    assertTrue(planner.orderComparator().compare(first, second) < 0);
  }

  @Test
  void sortRejectsMixedSidesAndSortForSideKeepsExplicitDirection() {
    ExecutionIntentV1 buy =
        intent("buy", OrderRiskPriority.NORMAL, OrderSide.BUY, Price.ofRaw(100L), 1L, 1L, "buy");
    ExecutionIntentV1 sell =
        intent("sell", OrderRiskPriority.NORMAL, OrderSide.SELL, Price.ofRaw(100L), 1L, 2L, "sell");

    assertThrows(IllegalArgumentException.class, () -> planner.sort(Arrays.asList(buy, sell)));
    assertEquals(Arrays.asList("buy"), ids(planner.sortForSide(Arrays.asList(buy), OrderSide.BUY)));
    assertThrows(
        IllegalArgumentException.class,
        () -> planner.sortForSide(Arrays.asList(buy), OrderSide.SELL));
  }

  @Test
  void buyPricesAscendAndSellPricesDescendWithinTheSameRiskClass() {
    ExecutionIntentV1 buyHigh =
        intent(
            "buy-high",
            OrderRiskPriority.NORMAL,
            OrderSide.BUY,
            Price.ofRaw(200L),
            1L,
            1L,
            "buy-high");
    ExecutionIntentV1 buyLow =
        intent(
            "buy-low",
            OrderRiskPriority.NORMAL,
            OrderSide.BUY,
            Price.ofRaw(100L),
            1L,
            2L,
            "buy-low");
    ExecutionIntentV1 sellLow =
        intent(
            "sell-low",
            OrderRiskPriority.NORMAL,
            OrderSide.SELL,
            Price.ofRaw(100L),
            1L,
            1L,
            "sell-low");
    ExecutionIntentV1 sellHigh =
        intent(
            "sell-high",
            OrderRiskPriority.NORMAL,
            OrderSide.SELL,
            Price.ofRaw(200L),
            1L,
            2L,
            "sell-high");

    assertEquals(
        Arrays.asList("buy-low", "buy-high"),
        ids(planner.sortForSide(Arrays.asList(buyHigh, buyLow), OrderSide.BUY)));
    assertEquals(
        Arrays.asList("sell-high", "sell-low"),
        ids(planner.sortForSide(Arrays.asList(sellLow, sellHigh), OrderSide.SELL)));
  }

  @Test
  void fullFillProducesOneProposalWithNoRemainder() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("full", Quantity.ofUnits(20L), OrderFillPolicy.REMAINING_ACTIVE),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(ExecutionProjectionReasonCode.FILLED, result.reasonCode());
    assertEquals(Quantity.ofUnits(20L), result.proposal().get().executableQuantity());
    assertEquals(Price.ofRaw(10100L), result.proposal().get().fillPrice());
    assertFalse(result.remainderInstruction().isPresent());
    assertFalse(result.proposal().get().remainderInstructionId().isPresent());
  }

  @Test
  void buyRoundsDownToBoardLotButSellMayExitAnyWholeShareQuantity() {
    ExecutionPlanResultV1 buy =
        planner.plan(
            market("buy-odd", Quantity.ofUnits(25L), OrderFillPolicy.REMAINING_ACTIVE),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(25L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10000L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 sell =
        planner.plan(
            limit("sell-odd", OrderSide.SELL, Price.ofRaw(10000L), Quantity.ofUnits(25L)),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(25L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10000L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(Quantity.ofUnits(20L), buy.proposal().get().executableQuantity());
    assertEquals(Quantity.ofUnits(5L), buy.remainderInstruction().get().remainingQuantity());
    assertEquals(ExecutionProjectionReasonCode.FILLED, sell.reasonCode());
    assertEquals(Quantity.ofUnits(25L), sell.proposal().get().executableQuantity());
    assertFalse(sell.remainderInstruction().isPresent());
  }

  @Test
  void partialFillCancelsExplicitPartialCancelRemainder() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("partial-cancel", Quantity.ofUnits(25L), OrderFillPolicy.PARTIAL_CANCEL),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(20L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(ExecutionProjectionReasonCode.REMAINDER_CANCELLED, result.reasonCode());
    assertEquals(Quantity.ofUnits(20L), result.proposal().get().executableQuantity());
    assertEquals(RemainderAction.CANCEL_REMAINDER, result.remainderInstruction().get().action());
    assertEquals(Quantity.ofUnits(5L), result.remainderInstruction().get().remainingQuantity());
    assertEquals(
        result.proposal().get().remainderInstructionId().get(),
        result.remainderInstruction().get().remainderInstructionId());
  }

  @Test
  void dayRemainderStaysActiveUntilTheExplicitFinalDayTick() {
    ExecutionPlanResultV1 active =
        planner.plan(
            market("active", Quantity.ofUnits(25L), OrderFillPolicy.REMAINING_ACTIVE),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(20L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 dayWithin =
        planner.plan(
            market("day", Quantity.ofUnits(25L), OrderFillPolicy.DAY),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(20L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 dayFinal =
        planner.plan(
            market("day", Quantity.ofUnits(25L), OrderFillPolicy.DAY),
            11L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(20L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(RemainderAction.REMAIN_ACTIVE, active.remainderInstruction().get().action());
    assertEquals(ExecutionProjectionReasonCode.REMAINDER_ACTIVE, active.reasonCode());
    assertEquals(RemainderAction.REMAIN_ACTIVE, dayWithin.remainderInstruction().get().action());
    assertEquals(ExecutionProjectionReasonCode.REMAINDER_ACTIVE, dayWithin.reasonCode());
    assertEquals(RemainderAction.EXPIRE, dayFinal.remainderInstruction().get().action());
    assertEquals(ExecutionProjectionReasonCode.DAY_EXPIRED, dayFinal.reasonCode());
  }

  @Test
  void finalDayZeroTickBudgetExpiresDayOrder() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("final-no-tick", Quantity.ofUnits(20L), OrderFillPolicy.DAY),
            11L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(0L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertFinalDayExpiry(result, Quantity.ofUnits(20L));
  }

  @Test
  void finalDayZeroDayBudgetExpiresDayOrder() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("final-no-day", Quantity.ofUnits(20L), OrderFillPolicy.DAY),
            11L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(0L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertFinalDayExpiry(result, Quantity.ofUnits(20L));
  }

  @Test
  void finalDayBelowLotBudgetExpiresDayOrder() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("final-below-lot", Quantity.ofUnits(20L), OrderFillPolicy.DAY),
            11L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(9L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertFinalDayExpiry(result, Quantity.ofUnits(20L));
  }

  @Test
  void finalDayUntriggeredBasicStopExpiresDayOrder() {
    ExecutionIntentV1 stop =
        basicStop(
            "final-stop-untriggered",
            OrderSide.BUY,
            Price.ofRaw(10000L),
            RateBps.ofMinorUnits(1_000_000L),
            OrderFillPolicy.DAY);
    ExecutionPlanResultV1 result =
        planner.plan(
            stop,
            11L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(9900L),
            Price.ofRaw(9999L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertFinalDayExpiry(result, Quantity.ofUnits(10L));
  }

  @Test
  void finalDayProtectionBreachExpiresDayOrder() {
    ExecutionIntentV1 stop =
        basicStop(
            "final-stop-protection",
            OrderSide.BUY,
            Price.ofRaw(10000L),
            RateBps.ofMinorUnits(1_000_000L),
            OrderFillPolicy.DAY);
    ExecutionPlanResultV1 result =
        planner.plan(
            stop,
            11L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10100L),
            Price.ofRaw(10101L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertFinalDayExpiry(result, Quantity.ofUnits(10L));
  }

  @Test
  void zeroTickOrLotBudgetReturnsLiquidityStallWithoutProposal() {
    ExecutionPlanResultV1 noTick =
        planner.plan(
            market("no-tick", Quantity.ofUnits(20L), OrderFillPolicy.REMAINING_ACTIVE),
            5L,
            ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY,
            Quantity.ofUnits(0L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 belowLot =
        planner.plan(
            market("below-lot", Quantity.ofUnits(20L), OrderFillPolicy.DAY),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(9L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(ExecutionProjectionReasonCode.LIQUIDITY_STALL, noTick.reasonCode());
    assertFalse(noTick.proposal().isPresent());
    assertEquals(RemainderAction.WAIT, noTick.remainderInstruction().get().action());
    assertEquals(ExecutionProjectionReasonCode.LIQUIDITY_STALL, belowLot.reasonCode());
    assertEquals(RemainderAction.WAIT, belowLot.remainderInstruction().get().action());
    assertEquals(Quantity.ofUnits(20L), belowLot.remainderInstruction().get().remainingQuantity());
  }

  @Test
  void zeroDayBudgetReturnsLiquidityStallWithoutProposal() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("no-day", Quantity.ofUnits(20L), OrderFillPolicy.REMAINING_ACTIVE),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(0L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(ExecutionProjectionReasonCode.LIQUIDITY_STALL, result.reasonCode());
    assertFalse(result.proposal().isPresent());
    assertEquals(RemainderAction.WAIT, result.remainderInstruction().get().action());
    assertEquals(Quantity.ofUnits(20L), result.remainderInstruction().get().remainingQuantity());
  }

  @Test
  void minimumOfIntentTickDayAndLotBoundsExecutableQuantity() {
    ExecutionPlanResultV1 result =
        planner.plan(
            market("bounded", Quantity.ofUnits(95L), OrderFillPolicy.REMAINING_ACTIVE),
            5L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(55L),
            Quantity.ofUnits(40L),
            Quantity.ofUnits(10L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(Quantity.ofUnits(40L), result.proposal().get().executableQuantity());
    assertEquals(Quantity.ofUnits(55L), result.remainderInstruction().get().remainingQuantity());
  }

  @Test
  void buyAndSellLimitPricesNeverPenetrateProtection() {
    ExecutionIntentV1 buy =
        limit("buy-limit", OrderSide.BUY, Price.ofRaw(10000L), Quantity.ofUnits(10L));
    ExecutionIntentV1 sell =
        limit("sell-limit", OrderSide.SELL, Price.ofRaw(10000L), Quantity.ofUnits(10L));

    ExecutionPlanResultV1 buyBlocked =
        planner.plan(
            buy,
            1L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10000L),
            Price.ofRaw(10001L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 sellBlocked =
        planner.plan(
            sell,
            1L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10000L),
            Price.ofRaw(9999L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 buyAllowed =
        planner.plan(
            buy,
            1L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10000L),
            Price.ofRaw(10000L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(ExecutionProjectionReasonCode.PENDING_PROTECTION, buyBlocked.reasonCode());
    assertFalse(buyBlocked.proposal().isPresent());
    assertEquals(ExecutionProjectionReasonCode.PENDING_PROTECTION, sellBlocked.reasonCode());
    assertEquals(ExecutionProjectionReasonCode.FILLED, buyAllowed.reasonCode());
  }

  @Test
  void basicStopRequiresTriggerThenProtectionAndNeverExecutesUntriggered() {
    ExecutionIntentV1 stop =
        basicStop("stop", OrderSide.BUY, Price.ofRaw(10000L), RateBps.ofMinorUnits(1_000_000L));

    ExecutionPlanResultV1 untriggered =
        planner.plan(
            stop,
            1L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(9900L),
            Price.ofRaw(9999L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 protectionBreached =
        planner.plan(
            stop,
            1L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10100L),
            Price.ofRaw(10101L),
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 triggered =
        planner.plan(
            stop,
            1L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10100L),
            Price.ofRaw(10100L),
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(ExecutionProjectionReasonCode.PENDING_TRIGGER, untriggered.reasonCode());
    assertEquals(RemainderAction.WAIT, untriggered.remainderInstruction().get().action());
    assertEquals(ExecutionProjectionReasonCode.PENDING_PROTECTION, protectionBreached.reasonCode());
    assertEquals(ExecutionProjectionReasonCode.FILLED, triggered.reasonCode());
  }

  @Test
  void explicitImpactFieldsAreCopiedIntoTheProposalWithoutStateMutation() {
    RateBps temporary = RateBps.ofMinorUnits(5000L);
    RateBps requested = RateBps.ofMinorUnits(10000L);
    RateBps realized = RateBps.ofMinorUnits(7500L);
    ExecutionIntentV1 intent =
        market("impacts", Quantity.ofUnits(10L), OrderFillPolicy.REMAINING_ACTIVE);

    ExecutionPlanResultV1 first =
        planner.plan(
            intent,
            7L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            temporary,
            requested,
            realized,
            PARTICIPANT_HASH,
            BASE_HASH);
    ExecutionPlanResultV1 second =
        planner.plan(
            intent,
            7L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            Price.ofRaw(10000L),
            Price.ofRaw(10100L),
            temporary,
            requested,
            realized,
            PARTICIPANT_HASH,
            BASE_HASH);

    assertEquals(temporary, first.proposal().get().temporaryImpactBps());
    assertEquals(requested, first.proposal().get().requestedPermanentImpactBps());
    assertEquals(realized, first.proposal().get().realizedPermanentImpactBps());
    assertEquals(first, second);
  }

  @Test
  void currentTickBeforeCreationAndNonPositiveLotAreRejected() {
    ExecutionIntentV1 intent =
        market("validation", Quantity.ofUnits(10L), OrderFillPolicy.REMAINING_ACTIVE);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            planner.plan(
                intent,
                0L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                Quantity.ofUnits(100L),
                Quantity.ofUnits(100L),
                Quantity.ofUnits(1L),
                Price.ofRaw(1L),
                Price.ofRaw(1L),
                PARTICIPANT_HASH,
                BASE_HASH));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            planner.plan(
                intent,
                1L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                Quantity.ofUnits(100L),
                Quantity.ofUnits(100L),
                Quantity.ofUnits(0L),
                Price.ofRaw(1L),
                Price.ofRaw(1L),
                PARTICIPANT_HASH,
                BASE_HASH));
  }

  /** 通过明确的填充政策创建市场意图。 */
  private static ExecutionIntentV1 market(
      String id, Quantity quantity, OrderFillPolicy fillPolicy) {
    return new ExecutionIntentV1(
        id,
        "client-" + id,
        GENERATION,
        "instrument",
        OrderSide.BUY,
        quantity,
        OrderType.MARKET,
        fillPolicy,
        null,
        null,
        null,
        sortKey(id, OrderRiskPriority.NORMAL, Price.ofRaw(10000L), 1L, 1L));
  }

  /** 创建具有任意比较字段的可执行意图。 */
  private static ExecutionIntentV1 intent(
      String id,
      OrderRiskPriority riskPriority,
      OrderSide side,
      Price price,
      long createdMoment,
      long sequenceNo,
      String orderId) {
    return new ExecutionIntentV1(
        id,
        "client-" + id,
        GENERATION,
        "instrument",
        side,
        Quantity.ofUnits(10L),
        OrderType.MARKET,
        OrderFillPolicy.REMAINING_ACTIVE,
        null,
        null,
        null,
        sortKey(orderId, riskPriority, price, createdMoment, sequenceNo));
  }

  /** 创建一个完整的排序键。 */
  private static OrderSortKeyV1 sortKey(
      String orderId,
      OrderRiskPriority riskPriority,
      Price price,
      long createdMoment,
      long sequenceNo) {
    return new OrderSortKeyV1(riskPriority, price, createdMoment, sequenceNo, orderId);
  }

  /** 创建一个限制意图。 */
  private static ExecutionIntentV1 limit(
      String id, OrderSide side, Price limit, Quantity quantity) {
    return new ExecutionIntentV1(
        id,
        "client-" + id,
        GENERATION,
        "instrument",
        side,
        quantity,
        OrderType.LIMIT,
        OrderFillPolicy.REMAINING_ACTIVE,
        limit,
        null,
        null,
        sortKey(id, OrderRiskPriority.NORMAL, limit, 1L, 1L));
  }

  /** 创建一个基本停止意图。 */
  private static ExecutionIntentV1 basicStop(
      String id, OrderSide side, Price trigger, RateBps protection) {
    return basicStop(id, side, trigger, protection, OrderFillPolicy.REMAINING_ACTIVE);
  }

  /** 使用明确的填充策略创建一个基本停止意图。 */
  private static ExecutionIntentV1 basicStop(
      String id, OrderSide side, Price trigger, RateBps protection, OrderFillPolicy fillPolicy) {
    return new ExecutionIntentV1(
        id,
        "client-" + id,
        GENERATION,
        "instrument",
        side,
        Quantity.ofUnits(10L),
        OrderType.BASIC_STOP,
        fillPolicy,
        null,
        trigger,
        protection,
        sortKey(id, OrderRiskPriority.NORMAL, trigger, 1L, 1L));
  }

  /** 需要一个零填充结果才能使用最后一天的到期终止状态。 */
  private static void assertFinalDayExpiry(
      ExecutionPlanResultV1 result, Quantity remainingQuantity) {
    assertEquals(ExecutionProjectionReasonCode.DAY_EXPIRED, result.reasonCode());
    assertFalse(result.proposal().isPresent());
    assertEquals(RemainderAction.EXPIRE, result.remainderInstruction().get().action());
    assertEquals(
        ExecutionProjectionReasonCode.DAY_EXPIRED,
        result.remainderInstruction().get().reasonCode());
    assertEquals(remainingQuantity, result.remainderInstruction().get().remainingQuantity());
  }

  /** 按列表顺序提取意图 ID。 */
  private static List<String> ids(List<ExecutionIntentV1> intents) {
    List<String> result = new ArrayList<String>(intents.size());
    for (ExecutionIntentV1 intent : intents) {
      result.add(intent.intentId());
    }
    return result;
  }

  /** 创建重复的小写 SHA-256 夹具。 */
  private static String hash(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
