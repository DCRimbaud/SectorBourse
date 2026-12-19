// 用 Rust 侧共享夹具驱动订单、预留、提交命令与运行时快照的跨语言一致性校验。
// 不变量：策略哈希、快照状态哈希、JSON 编码结果必须与夹具期望值逐字节相等，编解码往返必须还原原快照。
// 夹具缺失或哈希不匹配即失败，失败时优先核对 rust/fixtures/order 下的属性与 JSON 是否与 Rust 实现同步。

package org.sectorbourse.contracts.order;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.RuntimeOrderSnapshotCodec;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1.OrderEventBucketV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderFillEvidenceV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderSubmissionEvidenceV1;

class OrderRustParityVectorTest {
  @Test
  void sharedPolicyOrderAndReservationMatchRustValues() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/order/order-v1.properties");
    GenerationId generation = new GenerationId(fixture.getProperty("generation"));
    OrderReservationPolicyV1 policy =
        new OrderReservationPolicyV1(
            fixture.getProperty("policyId"),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("priceBufferBpsMinor"))),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("impactBufferBpsMinor"))),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("feeRateBpsMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("minimumFeeMinor"))));
    assertEquals(fixture.getProperty("expectedPolicyHash"), policy.policyHash());
    OrderReservationPolicyV1 nonZeroPolicy =
        new OrderReservationPolicyV1(
            fixture.getProperty("policyId"),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("nonZeroPriceBufferBpsMinor"))),
            RateBps.ofMinorUnits(
                Long.parseLong(fixture.getProperty("nonZeroImpactBufferBpsMinor"))),
            RateBps.ofMinorUnits(Long.parseLong(fixture.getProperty("nonZeroFeeRateBpsMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("nonZeroMinimumFeeMinor"))));
    assertEquals(fixture.getProperty("expectedNonZeroPolicyHash"), nonZeroPolicy.policyHash());

    OrderV2 order =
        new OrderV2(
            fixture.getProperty("accountId"),
            generation,
            fixture.getProperty("orderId"),
            fixture.getProperty("instrumentId"),
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("remainingQuantity"))),
            null,
            null,
            null,
            TimeInForce.DAY,
            OrderStatus.ACTIVE,
            fixture.getProperty("reservationId"),
            OrderFillPolicy.PARTIAL_CANCEL,
            Long.parseLong(fixture.getProperty("version")),
            fixture.getProperty("idempotencyKey"),
            Long.parseLong(fixture.getProperty("createdMoment")),
            Long.parseLong(fixture.getProperty("sequenceNo")),
            Long.parseLong(fixture.getProperty("globalSequenceNo")),
            OrderReasonCode.ACCEPTED);
    OrderV2 observed = order.observe(OrderReasonCode.LIQUIDITY_STALL);
    OrderV2 partial =
        observed.transition(
            Quantity.ofUnits(1L),
            OrderStatus.PARTIALLY_FILLED,
            order.reservationId().orElse(null),
            OrderReasonCode.ACCEPTED);
    OrderV2 completed =
        partial.transition(
            Quantity.ofUnits(0L), OrderStatus.COMPLETED, null, OrderReasonCode.COMPLETED);
    assertEquals(order.version() + 3L, completed.version());

    ReservationV1 reservation =
        new ReservationV1(
            fixture.getProperty("reservationId"),
            fixture.getProperty("accountId"),
            generation,
            fixture.getProperty("orderId"),
            fixture.getProperty("instrumentId"),
            ReservationKind.OPEN_CASH_BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("reservationQuantity"))),
            Price.ofRaw(Long.parseLong(fixture.getProperty("referencePriceRaw"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("marginMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("feeBufferMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("impactBufferMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("cashBufferMinor"))),
            policy.policyId(),
            policy.policyHash(),
            Long.parseLong(fixture.getProperty("version")),
            Long.parseLong(fixture.getProperty("createdMoment")),
            ReservationState.HELD);
    assertEquals(
        Long.parseLong(fixture.getProperty("expectedReservationTotalMinor")),
        reservation.totalCashReservation().minorUnits());
    assertEquals(2L, reservation.withState(ReservationState.RELEASED).reservationVersion());

    OrderSubmissionCommandV1 command =
        new OrderSubmissionCommandV1(
            fixture.getProperty("accountId"),
            fixture.getProperty("instrumentId"),
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
            null,
            null,
            null,
            TimeInForce.DAY,
            generation,
            fixture.getProperty("idempotencyKey"),
            Long.parseLong(fixture.getProperty("createdMoment")),
            Long.parseLong(fixture.getProperty("globalSequenceNo")));
    OrderEventV1 event =
        new OrderEventV1(
            fixture.getProperty("eventId"),
            fixture.getProperty("orderId"),
            Long.parseLong(fixture.getProperty("eventSequence")),
            null,
            OrderStatus.ACTIVE,
            Long.parseLong(fixture.getProperty("createdMoment")),
            fixture.getProperty("attemptId"),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("reservationDeltaMinor"))),
            null,
            OrderReasonCode.ACCEPTED,
            fixture.getProperty("correlationId"),
            fixture.getProperty("snapshotHash"));
    RuntimeCashOrderSnapshotV1 snapshot =
        new RuntimeCashOrderSnapshotV1(
            Collections.singletonList(order),
            Collections.singletonList(reservation),
            Collections.singletonList(
                new OrderEventBucketV1(
                    fixture.getProperty("accountId"),
                    fixture.getProperty("orderId"),
                    Collections.singletonList(event))),
            Collections.singletonList(
                new RuntimeOrderSubmissionEvidenceV1(
                    command, fixture.getProperty("accountId"), fixture.getProperty("orderId"))),
            Collections.emptyList(),
            new TreeSet<String>(Collections.singletonList(fixture.getProperty("observationKey"))),
            new TreeMap<String, Long>(
                Collections.singletonMap(
                    fixture.getProperty("accountId"),
                    Long.valueOf(Long.parseLong(fixture.getProperty("nextCounter"))))),
            new TreeMap<String, Long>(
                Collections.singletonMap(
                    fixture.getProperty("accountId"),
                    Long.valueOf(Long.parseLong(fixture.getProperty("nextCounter"))))),
            Long.parseLong(fixture.getProperty("nextGlobalSequence")));
    assertEquals(fixture.getProperty("expectedSnapshotHash"), snapshot.stateHash());
    String snapshotJson = loadTextFixture("rust/fixtures/order/order-snapshot-v1.json");
    assertEquals(snapshotJson, RuntimeOrderSnapshotCodec.encode(snapshot));
    assertEquals(snapshot, RuntimeOrderSnapshotCodec.decode(snapshotJson));
    RuntimeCashOrderSnapshotV1 filled = filledSnapshot(fixture, generation, policy);
    assertEquals(fixture.getProperty("expectedFillSnapshotHash"), filled.stateHash());
    String filledSnapshotJson = loadTextFixture("rust/fixtures/order/order-fill-snapshot-v1.json");
    assertEquals(filledSnapshotJson, RuntimeOrderSnapshotCodec.encode(filled));
    assertEquals(filled, RuntimeOrderSnapshotCodec.decode(filledSnapshotJson));
  }

  private static RuntimeCashOrderSnapshotV1 filledSnapshot(
      Properties fixture, GenerationId generation, OrderReservationPolicyV1 policy) {
    String account = fixture.getProperty("accountId");
    String orderId = fixture.getProperty("orderId");
    String instrument = fixture.getProperty("instrumentId");
    String participantHash = repeat('b');
    String marketHash = repeat('c');
    String executionHash = repeat('d');
    OrderV2 completedOrder =
        new OrderV2(
            account,
            generation,
            orderId,
            instrument,
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
            Quantity.ofUnits(0L),
            null,
            null,
            null,
            TimeInForce.DAY,
            OrderStatus.COMPLETED,
            fixture.getProperty("reservationId"),
            OrderFillPolicy.PARTIAL_CANCEL,
            2L,
            fixture.getProperty("idempotencyKey"),
            Long.parseLong(fixture.getProperty("createdMoment")),
            Long.parseLong(fixture.getProperty("sequenceNo")),
            Long.parseLong(fixture.getProperty("globalSequenceNo")),
            OrderReasonCode.COMPLETED);
    ReservationV1 consumedReservation =
        new ReservationV1(
            fixture.getProperty("reservationId"),
            account,
            generation,
            orderId,
            instrument,
            ReservationKind.OPEN_CASH_BUY,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("reservationQuantity"))),
            Price.ofRaw(Long.parseLong(fixture.getProperty("referencePriceRaw"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("marginMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("feeBufferMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("impactBufferMinor"))),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("cashBufferMinor"))),
            policy.policyId(),
            policy.policyHash(),
            2L,
            Long.parseLong(fixture.getProperty("createdMoment")),
            ReservationState.CONSUMED);
    OrderEventV1 accepted =
        new OrderEventV1(
            fixture.getProperty("eventId"),
            orderId,
            1L,
            null,
            OrderStatus.ACTIVE,
            Long.parseLong(fixture.getProperty("createdMoment")),
            fixture.getProperty("attemptId"),
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("reservationDeltaMinor"))),
            null,
            OrderReasonCode.ACCEPTED,
            fixture.getProperty("correlationId"),
            fixture.getProperty("snapshotHash"));
    OrderEventV1 completed =
        new OrderEventV1(
            "event-2",
            orderId,
            2L,
            OrderStatus.ACTIVE,
            OrderStatus.COMPLETED,
            2L,
            "attempt-2",
            Money.zero(),
            "fill-1",
            OrderReasonCode.COMPLETED,
            fixture.getProperty("correlationId"),
            executionHash);
    FillProposalV1 proposal =
        new FillProposalV1(
            "proposal-1",
            "intent-1",
            generation,
            2L,
            Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
            Price.ofRaw(Long.parseLong(fixture.getProperty("referencePriceRaw"))),
            Price.ofRaw(Long.parseLong(fixture.getProperty("referencePriceRaw"))),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            null,
            participantHash,
            marketHash);
    CashFillExecutionCommandV1 fillCommand =
        new CashFillExecutionCommandV1(
            account,
            orderId,
            1L,
            generation,
            0L,
            proposal,
            2L,
            "tx-fill-1",
            "idem-tx-fill-1",
            "fill-1",
            policy.policyId(),
            policy.policyHash(),
            executionHash,
            false,
            null,
            2L);
    CashTradingTickCommandV1 tickCommand =
        new CashTradingTickCommandV1(
            account,
            orderId,
            1L,
            generation,
            0L,
            1L,
            2L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(10L),
            Quantity.ofUnits(10L),
            Quantity.ofUnits(1L),
            participantHash,
            marketHash,
            "tx-fill-1",
            "idem-tx-fill-1",
            "fill-1",
            2L);
    LedgerTransaction transaction =
        new LedgerTransaction(
            "tx-fill-1",
            account,
            "idem-tx-fill-1",
            2L,
            LedgerTransactionKind.TRADE_SETTLEMENT,
            LedgerStatus.COMMITTED,
            "event-2",
            "cash-order/fill-1",
            Arrays.asList(
                LedgerPosting.debit(
                    AccountCode.CASH_FREE,
                    Money.ofMinorUnits(Long.parseLong(fixture.getProperty("marginMinor")))),
                LedgerPosting.credit(
                    AccountCode.EXTERNAL_FLEET,
                    Money.ofMinorUnits(Long.parseLong(fixture.getProperty("marginMinor"))))));
    PositionLotV1 lot =
        new PositionLotV1(
            "lot-1",
            instrument,
            Long.parseLong(fixture.getProperty("reservationQuantity")),
            2L,
            Money.ofMinorUnits(Long.parseLong(fixture.getProperty("referencePriceRaw"))),
            "fill-1");
    RuntimeOrderFillEvidenceV1 fill =
        new RuntimeOrderFillEvidenceV1(
            fillCommand,
            tickCommand,
            transaction,
            2L,
            OrderStatus.COMPLETED,
            1L,
            Collections.singletonList(lot));
    return new RuntimeCashOrderSnapshotV1(
        Collections.singletonList(completedOrder),
        Collections.singletonList(consumedReservation),
        Collections.singletonList(
            new OrderEventBucketV1(account, orderId, Arrays.asList(accepted, completed))),
        Collections.singletonList(
            new RuntimeOrderSubmissionEvidenceV1(
                new OrderSubmissionCommandV1(
                    account,
                    instrument,
                    OrderType.MARKET,
                    OrderSide.BUY,
                    Quantity.ofUnits(Long.parseLong(fixture.getProperty("requestedQuantity"))),
                    null,
                    null,
                    null,
                    TimeInForce.DAY,
                    generation,
                    fixture.getProperty("idempotencyKey"),
                    Long.parseLong(fixture.getProperty("createdMoment")),
                    Long.parseLong(fixture.getProperty("globalSequenceNo"))),
                account,
                orderId)),
        Collections.singletonList(fill),
        new TreeSet<String>(Collections.singletonList(fixture.getProperty("observationKey"))),
        new TreeMap<String, Long>(
            Collections.singletonMap(
                account, Long.valueOf(Long.parseLong(fixture.getProperty("nextCounter"))))),
        new TreeMap<String, Long>(
            Collections.singletonMap(
                account, Long.valueOf(Long.parseLong(fixture.getProperty("nextCounter"))))),
        Long.parseLong(fixture.getProperty("nextGlobalSequence")));
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static String loadTextFixture(String path) throws IOException {
    return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8)
        .replaceFirst("(?:\\r?\\n)+\\z", "");
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
