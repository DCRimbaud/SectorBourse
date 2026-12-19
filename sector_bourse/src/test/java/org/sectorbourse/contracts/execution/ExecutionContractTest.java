// 锁定第二阶段执行投影契约：封闭枚举集合、排序键字段与负数拒绝、意图价格字段组合约束。
// 保护不变量：proposal 数量必须为正、哈希必须为严格小写十六进制、影响投影不得为负。
// 保护不变量：remainder 数量为正，plan result 的 proposal/remainder/原因码三者必须载荷一致。
// 失败诊断方向：任何断言失败说明执行契约的验证边界被放宽或枚举被私自扩展。

package org.sectorbourse.contracts.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/** Stage 2 执行投影契约的边界与封闭枚举测试。 */
class ExecutionContractTest {
  /** fixture 契约所使用的生成代。 */
  private static final GenerationId GENERATION = new GenerationId("0000000001");

  /** 小写 fixture 哈希。 */
  private static final String HASH_A = hash('a');

  /** 不同的小写 fixture 哈希。 */
  private static final String HASH_B = hash('b');

  @Test
  void enumsExposeOnlyTheMvpExecutableCapabilities() {
    assertIterableEquals(
        Arrays.asList(OrderSide.BUY, OrderSide.SELL), Arrays.asList(OrderSide.values()));
    assertIterableEquals(
        Arrays.asList(OrderType.MARKET, OrderType.LIMIT, OrderType.BASIC_STOP),
        Arrays.asList(OrderType.values()));
    assertIterableEquals(
        Arrays.asList(
            OrderFillPolicy.PARTIAL_CANCEL, OrderFillPolicy.REMAINING_ACTIVE, OrderFillPolicy.DAY),
        Arrays.asList(OrderFillPolicy.values()));
    assertIterableEquals(
        Arrays.asList(
            OrderRiskPriority.RISK_REDUCTION,
            OrderRiskPriority.TERMINATION_ELIGIBLE,
            OrderRiskPriority.NORMAL),
        Arrays.asList(OrderRiskPriority.values()));
    assertIterableEquals(
        Arrays.asList(
            RemainderAction.CANCEL_REMAINDER,
            RemainderAction.REMAIN_ACTIVE,
            RemainderAction.EXPIRE,
            RemainderAction.WAIT),
        Arrays.asList(RemainderAction.values()));
    assertIterableEquals(
        Arrays.asList(
            ExecutionDayTickFenceV1.WITHIN_DAY, ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY),
        Arrays.asList(ExecutionDayTickFenceV1.values()));
    assertIterableEquals(
        Arrays.asList(
            ExecutionProjectionReasonCode.FILLED,
            ExecutionProjectionReasonCode.LIQUIDITY_STALL,
            ExecutionProjectionReasonCode.PENDING_TRIGGER,
            ExecutionProjectionReasonCode.PENDING_PROTECTION,
            ExecutionProjectionReasonCode.REMAINDER_ACTIVE,
            ExecutionProjectionReasonCode.REMAINDER_CANCELLED,
            ExecutionProjectionReasonCode.DAY_EXPIRED),
        Arrays.asList(ExecutionProjectionReasonCode.values()));
  }

  @Test
  void orderSortKeyValidatesAndExposesCanonicalFields() {
    OrderSortKeyV1 sortKey =
        new OrderSortKeyV1(OrderRiskPriority.NORMAL, Price.ofRaw(10000L), 3L, 4L, "order-1");

    assertEquals(OrderRiskPriority.NORMAL, sortKey.riskPriority());
    assertEquals(Price.ofRaw(10000L), sortKey.pricePriority());
    assertEquals(3L, sortKey.createdMoment());
    assertEquals(4L, sortKey.sequenceNo());
    assertEquals("order-1", sortKey.orderId());
    assertThrows(
        IllegalArgumentException.class,
        () -> new OrderSortKeyV1(OrderRiskPriority.NORMAL, Price.ofRaw(1L), -1L, 0L, "order"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new OrderSortKeyV1(OrderRiskPriority.NORMAL, Price.ofRaw(1L), 0L, -1L, "order"));
  }

  @Test
  void intentRequiresPositiveQuantityAndExactMvpPriceFieldCombinations() {
    assertThrows(
        IllegalArgumentException.class,
        () -> intent("zero", OrderType.MARKET, Quantity.ofUnits(0L), null, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            intent(
                "market-limit",
                OrderType.MARKET,
                Quantity.ofUnits(1L),
                Price.ofRaw(100L),
                null,
                null));
    assertThrows(
        IllegalArgumentException.class,
        () -> intent("limit-empty", OrderType.LIMIT, Quantity.ofUnits(1L), null, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            intent(
                "stop-incomplete",
                OrderType.BASIC_STOP,
                Quantity.ofUnits(1L),
                null,
                Price.ofRaw(100L),
                null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            intent(
                "stop-negative-protection",
                OrderType.BASIC_STOP,
                Quantity.ofUnits(1L),
                null,
                Price.ofRaw(100L),
                RateBps.ofMinorUnits(-1L)));
  }

  @Test
  void proposalRequiresPositiveQuantityAndStrictHashes() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FillProposalV1(
                "proposal",
                "intent",
                GENERATION,
                1L,
                Quantity.ofUnits(0L),
                Price.ofRaw(100L),
                Price.ofRaw(101L),
                RateBps.ofMinorUnits(0L),
                RateBps.ofMinorUnits(0L),
                RateBps.ofMinorUnits(0L),
                null,
                HASH_A,
                HASH_B));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FillProposalV1(
                "proposal",
                "intent",
                GENERATION,
                1L,
                Quantity.ofUnits(1L),
                Price.ofRaw(100L),
                Price.ofRaw(101L),
                RateBps.ofMinorUnits(0L),
                RateBps.ofMinorUnits(0L),
                RateBps.ofMinorUnits(0L),
                null,
                "not-a-hash",
                HASH_B));
  }

  @Test
  void proposalRejectsEveryNegativeImpactProjection() {
    assertThrows(IllegalArgumentException.class, () -> proposalWithImpacts(-1L, 0L, 0L));
    assertThrows(IllegalArgumentException.class, () -> proposalWithImpacts(0L, -1L, 0L));
    assertThrows(IllegalArgumentException.class, () -> proposalWithImpacts(0L, 0L, -1L));
  }

  @Test
  void remainderRequiresPositiveQuantityAndPlanResultRequiresConsistentPayload() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RemainderInstructionV1(
                "remainder",
                "intent",
                Quantity.ofUnits(0L),
                RemainderAction.WAIT,
                ExecutionProjectionReasonCode.LIQUIDITY_STALL));

    assertThrows(
        IllegalArgumentException.class,
        () -> new ExecutionPlanResultV1(null, null, ExecutionProjectionReasonCode.LIQUIDITY_STALL));

    FillProposalV1 proposal = proposal("remainder-a");
    RemainderInstructionV1 mismatch =
        new RemainderInstructionV1(
            "remainder-b",
            "intent",
            Quantity.ofUnits(2L),
            RemainderAction.CANCEL_REMAINDER,
            ExecutionProjectionReasonCode.REMAINDER_CANCELLED);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ExecutionPlanResultV1(
                proposal, mismatch, ExecutionProjectionReasonCode.REMAINDER_CANCELLED));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ExecutionPlanResultV1(
                proposal, null, ExecutionProjectionReasonCode.LIQUIDITY_STALL));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ExecutionPlanResultV1(
                proposal("remainder-a"), null, ExecutionProjectionReasonCode.FILLED));

    RemainderInstructionV1 activeWithoutProposal =
        new RemainderInstructionV1(
            "remainder-active",
            "intent",
            Quantity.ofUnits(2L),
            RemainderAction.REMAIN_ACTIVE,
            ExecutionProjectionReasonCode.REMAINDER_ACTIVE);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ExecutionPlanResultV1(
                null, activeWithoutProposal, ExecutionProjectionReasonCode.REMAINDER_ACTIVE));
    RemainderInstructionV1 cancelWithoutProposal =
        new RemainderInstructionV1(
            "remainder-cancel",
            "intent",
            Quantity.ofUnits(2L),
            RemainderAction.CANCEL_REMAINDER,
            ExecutionProjectionReasonCode.REMAINDER_CANCELLED);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ExecutionPlanResultV1(
                null, cancelWithoutProposal, ExecutionProjectionReasonCode.REMAINDER_CANCELLED));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RemainderInstructionV1(
                "remainder-invalid",
                "intent",
                Quantity.ofUnits(2L),
                RemainderAction.WAIT,
                ExecutionProjectionReasonCode.REMAINDER_ACTIVE));
  }

  @Test
  void proposalRemainderReferenceIsOptionalAndImmutableViewPreservesPresence() {
    FillProposalV1 withoutRemainder = proposal(null);
    FillProposalV1 withRemainder = proposal("remainder-a");

    assertFalse(withoutRemainder.remainderInstructionId().isPresent());
    assertTrue(withRemainder.remainderInstructionId().isPresent());
    assertEquals("remainder-a", withRemainder.remainderInstructionId().get());
  }

  /** 创建一个已验证的 intent，可带可选的价格约束。 */
  private static ExecutionIntentV1 intent(
      String id,
      OrderType type,
      Quantity quantity,
      Price limit,
      Price trigger,
      RateBps protection) {
    return new ExecutionIntentV1(
        id,
        "client-" + id,
        GENERATION,
        "instrument",
        OrderSide.BUY,
        quantity,
        type,
        OrderFillPolicy.REMAINING_ACTIVE,
        limit,
        trigger,
        protection,
        new OrderSortKeyV1(OrderRiskPriority.NORMAL, Price.ofRaw(100L), 1L, 1L, id));
  }

  /** 创建一个 proposal，可带可选的 remainder 引用。 */
  private static FillProposalV1 proposal(String remainderId) {
    return proposalWithImpacts(0L, 0L, 0L, remainderId);
  }

  /** 创建一个带显式 impact 投影的 proposal。 */
  private static FillProposalV1 proposalWithImpacts(
      long temporaryImpact, long requestedPermanentImpact, long realizedPermanentImpact) {
    return proposalWithImpacts(
        temporaryImpact, requestedPermanentImpact, realizedPermanentImpact, null);
  }

  /** 创建一个带显式 impact 投影和 remainder 引用的 proposal。 */
  private static FillProposalV1 proposalWithImpacts(
      long temporaryImpact,
      long requestedPermanentImpact,
      long realizedPermanentImpact,
      String remainderId) {
    return new FillProposalV1(
        "proposal",
        "intent",
        GENERATION,
        1L,
        Quantity.ofUnits(3L),
        Price.ofRaw(100L),
        Price.ofRaw(101L),
        RateBps.ofMinorUnits(temporaryImpact),
        RateBps.ofMinorUnits(requestedPermanentImpact),
        RateBps.ofMinorUnits(realizedPermanentImpact),
        remainderId,
        HASH_A,
        HASH_B);
  }

  /** 创建一个重复的小写 SHA-256 fixture。 */
  private static String hash(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
