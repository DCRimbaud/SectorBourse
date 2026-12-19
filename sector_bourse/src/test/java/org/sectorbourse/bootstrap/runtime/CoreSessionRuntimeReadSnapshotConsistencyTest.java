/*
 * 职责：验证不可变运行读快照拒绝混合市场时钟、跨账户订单和负账本 tick。
 * 关键不变量：全字段 equals/hashCode 覆盖终态订单、熔断证据与绑定账本 tick。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

class CoreSessionRuntimeReadSnapshotConsistencyTest {
  private static final String ACCOUNT_ID = "acct";
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final String HASH = CommittedMarketTestFixtureV1.HASH;

  @Test
  void rejectsMarketLanesThatDoNotShareOneDay() {
    SessionRuntimeIdentityV1 identity = CommittedMarketTestFixtureV1.identity(GENERATION);
    Map<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    markets.put(
        "equity:a",
        CommittedMarketTestFixtureV1.marketState("equity:a", GENERATION, 1L, 0L, 100_000L));
    markets.put(
        "equity:b",
        CommittedMarketTestFixtureV1.marketState("equity:b", GENERATION, 2L, 0L, 100_000L));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CoreSessionRuntimeReadSnapshotV1(
                identity,
                account(ACCOUNT_ID),
                Collections.<PositionLotV1>emptyList(),
                Collections.<OrderReadViewV1>emptyList(),
                "equity:a",
                markets,
                Collections.<String, Price>emptyMap(),
                null));
  }

  @Test
  void rejectsOrderOwnedByAnotherAccountOrGeneration() {
    SessionRuntimeIdentityV1 identity = CommittedMarketTestFixtureV1.identity(GENERATION);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                identity,
                account(ACCOUNT_ID),
                Collections.singletonList(
                    orderView("other-account", GENERATION, "order-a", OrderStatus.ACTIVE))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshot(
                identity,
                account(ACCOUNT_ID),
                Collections.singletonList(
                    orderView(ACCOUNT_ID, GenerationId.of(2L), "order-a", OrderStatus.ACTIVE))));
  }

  @Test
  void equalityIncludesTerminalOrdersLedgerTickAndCircuitBreakerEvidence() {
    SessionRuntimeIdentityV1 identity = CommittedMarketTestFixtureV1.identity(GENERATION);
    CashAccountSnapshotV1 account = account(ACCOUNT_ID);
    CoreSessionRuntimeReadSnapshotV1 base =
        snapshotWithLedger(
            identity,
            account,
            Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
            Collections.<OrderReadViewV1>emptyList(),
            Collections.<CircuitBreakerEvidenceV1>emptyList(),
            OptionalLong.of(4L));
    CoreSessionRuntimeReadSnapshotV1 otherTick =
        snapshotWithLedger(
            identity,
            account,
            Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
            Collections.<OrderReadViewV1>emptyList(),
            Collections.<CircuitBreakerEvidenceV1>emptyList(),
            OptionalLong.of(5L));
    CoreSessionRuntimeReadSnapshotV1 withTerminal =
        snapshotWithLedger(
            identity,
            account,
            Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
            Collections.singletonList(
                orderView(ACCOUNT_ID, GENERATION, "terminal-a", OrderStatus.COMPLETED)),
            Collections.<CircuitBreakerEvidenceV1>emptyList(),
            OptionalLong.of(4L));

    assertNotEquals(base, otherTick);
    assertNotEquals(base, withTerminal);
    assertEquals(
        base,
        snapshotWithLedger(
            identity,
            account,
            Collections.emptyMap(),
            Collections.<OrderReadViewV1>emptyList(),
            Collections.<CircuitBreakerEvidenceV1>emptyList(),
            OptionalLong.of(4L)));

    FillStagedCommitMarketStateV1 market =
        CommittedMarketTestFixtureV1.marketState("equity:a", GENERATION, 1L, 0L, 100_000L);
    Map<String, FillStagedCommitMarketStateV1> markets =
        Collections.singletonMap("equity:a", market);
    CoreSessionRuntimeReadSnapshotV1 legacyWithoutEvidence =
        new CoreSessionRuntimeReadSnapshotV1(
            identity,
            account,
            Collections.<PositionLotV1>emptyList(),
            Collections.<OrderReadViewV1>emptyList(),
            "equity:a",
            markets,
            Collections.<String, Price>emptyMap(),
            null);
    CoreSessionRuntimeReadSnapshotV1 withEvidence =
        snapshotWithLedger(
            identity,
            account,
            markets,
            Collections.<OrderReadViewV1>emptyList(),
            Collections.singletonList(evidence("equity:a", 1L, 0L)),
            OptionalLong.empty());
    assertNotEquals(legacyWithoutEvidence, withEvidence);
  }

  @Test
  void rejectsNegativeBoundLedgerTick() {
    SessionRuntimeIdentityV1 identity = CommittedMarketTestFixtureV1.identity(GENERATION);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            snapshotWithLedger(
                identity,
                account(ACCOUNT_ID),
                Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
                Collections.<OrderReadViewV1>emptyList(),
                Collections.<CircuitBreakerEvidenceV1>emptyList(),
                OptionalLong.of(-1L)));
  }

  private static CoreSessionRuntimeReadSnapshotV1 snapshot(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<OrderReadViewV1> activeOrders) {
    return new CoreSessionRuntimeReadSnapshotV1(
        identity, account, Collections.<PositionLotV1>emptyList(), activeOrders, null);
  }

  private static CoreSessionRuntimeReadSnapshotV1 snapshotWithLedger(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      Map<String, FillStagedCommitMarketStateV1> markets,
      List<OrderReadViewV1> terminalOrders,
      List<CircuitBreakerEvidenceV1> evidence,
      OptionalLong ledgerTick) {
    String primary = markets.isEmpty() ? null : markets.keySet().iterator().next();
    return new CoreSessionRuntimeReadSnapshotV1(
        identity,
        account,
        Collections.<PositionLotV1>emptyList(),
        Collections.<OrderReadViewV1>emptyList(),
        Collections.<FillStagedCommitRecordV1>emptyList(),
        primary,
        markets,
        Collections.<String, Price>emptyMap(),
        null,
        Collections.<String, List<Price>>emptyMap(),
        Collections.<String, List<CommittedPriceSampleV1>>emptyMap(),
        Collections.<TradingFillViewV1>emptyList(),
        evidence,
        OptionalLong.empty(),
        Collections.<AccountLedgerEventV1>emptyList(),
        terminalOrders,
        ledgerTick);
  }

  private static CashAccountSnapshotV1 account(String accountId) {
    Money cash = Money.ofCredits(1_000L);
    return new CashAccountSnapshotV1(
        accountId,
        LedgerPartitionVersion.of(1L),
        HASH,
        cash,
        cash,
        Money.zero(),
        Money.zero(),
        cash);
  }

  private static OrderReadViewV1 orderView(
      String accountId, GenerationId generation, String orderId, OrderStatus status) {
    return new OrderReadViewV1(
        new OrderV2(
            accountId,
            generation,
            orderId,
            "equity:a",
            OrderType.LIMIT,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            status.isTerminal() ? Quantity.ofUnits(0L) : Quantity.ofUnits(3L),
            Price.ofRaw(100_000L),
            null,
            null,
            TimeInForce.GTC,
            status,
            "reservation-" + orderId,
            OrderFillPolicy.PARTIAL_CANCEL,
            2L,
            "idem-" + orderId,
            300L,
            1L,
            11L,
            OrderReasonCode.ACCEPTED),
        null,
        Collections.emptyList());
  }

  private static CircuitBreakerEvidenceV1 evidence(
      String instrumentId, long evaluationDay, long evaluationTick) {
    return new CircuitBreakerEvidenceV1(
        instrumentId,
        evaluationDay,
        evaluationTick,
        1,
        CircuitBreakerEvidenceV1.RETAIL_POLICY_ID,
        1,
        6_000_000L,
        3,
        20,
        3L,
        12_000_000L,
        25_000_000L,
        3L,
        0L,
        1L,
        0L,
        100_000L,
        99_000L,
        101_000L,
        100_000L,
        100_000L,
        0,
        0L,
        -1L,
        -1L,
        -1L,
        -1L,
        false,
        false,
        false,
        CircuitBreakerModeV1.NORMAL);
  }
}
