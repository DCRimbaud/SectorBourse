/*
 * 职责：完整的订单所有者快照和恢复测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.RuntimeOrderSnapshotCodec;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderObservationCommandV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1.OrderEventBucketV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderFillEvidenceV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderSubmissionEvidenceV1;

/** 完整的订单所有者快照和恢复测试。 */
class CashOrderSnapshotTest {
  @Test
  void marginLongSnapshotMatchesRustFixtureAndRejectsVersionMismatch() throws Exception {
    String fixture =
        new String(
                Files.readAllBytes(
                    Paths.get("rust", "fixtures", "order", "margin-order-snapshot-v2.json")),
                StandardCharsets.UTF_8)
            .trim();
    RuntimeCashOrderSnapshotV1 snapshot = RuntimeOrderSnapshotCodec.decode(fixture);
    assertEquals(ReservationKind.OPEN_MARGIN_LONG, snapshot.reservations().get(0).kind());
    assertEquals(fixture, RuntimeOrderSnapshotCodec.encode(snapshot));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeOrderSnapshotCodec.decode(
                fixture.replace(
                    "\"canonical_encoding_version\":2", "\"canonical_encoding_version\":1")));

    String legacyKind =
        fixture
            .replace("\"kind\":\"OPEN_MARGIN_LONG\"", "\"kind\":\"OPEN_CASH_BUY\"")
            .replace(
                "\"state_hash\":\"7c42fdc31eb2c622eeedb2c791c148122df5105e83d9d77e87cc37a736f945f2\"",
                "\"state_hash\":\"0000000000000000000000000000000000000000000000000000000000000000\"");
    assertThrows(
        IllegalArgumentException.class, () -> RuntimeOrderSnapshotCodec.decode(legacyKind));
  }

  @Test
  void marginLongReservationUsesCashBuffersAndSnapshotVersionTwo() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-margin-long", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    ReservationV1 cash = original.reservations().get(0);
    ReservationV1 margin =
        new ReservationV1(
            cash.reservationId(),
            cash.accountId(),
            cash.generationId(),
            cash.orderId(),
            cash.instrumentId(),
            ReservationKind.OPEN_MARGIN_LONG,
            cash.reservedQuantity(),
            cash.referencePrice(),
            cash.marginAmount(),
            cash.feeBuffer(),
            cash.impactBuffer(),
            cash.cashBuffer(),
            cash.riskPolicyId(),
            cash.riskPolicyHash(),
            cash.reservationVersion(),
            cash.createdMoment(),
            ReservationState.HELD);
    assertEquals(cash.marginAmount(), margin.marginCapacityAmount());
    assertEquals(
        cash.feeBuffer().plus(cash.impactBuffer()).plus(cash.cashBuffer()),
        margin.totalCashReservation());
    RuntimeCashOrderSnapshotV1 snapshot =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            Collections.singletonList(margin),
            original.eventBuckets(),
            original.submissions(),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());
    String encoded = RuntimeOrderSnapshotCodec.encode(snapshot);
    assertEquals(snapshot, RuntimeOrderSnapshotCodec.decode(encoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeOrderSnapshotCodec.decode(
                encoded.replace(
                    "\"canonical_encoding_version\":2", "\"canonical_encoding_version\":1")));
  }

  @Test
  void customMarginLeverageUsesSnapshotVersionFourAndRoundTrips() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-leverage", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    ReservationV1 cash = original.reservations().get(0);
    MarginLeverageV1 leverage = MarginLeverageV1.ofHalfUnits(10);
    ReservationV1 margin =
        new ReservationV1(
            cash.reservationId(),
            cash.accountId(),
            cash.generationId(),
            cash.orderId(),
            cash.instrumentId(),
            ReservationKind.OPEN_MARGIN_LONG,
            cash.reservedQuantity(),
            cash.referencePrice(),
            cash.marginAmount(),
            cash.feeBuffer(),
            cash.impactBuffer(),
            cash.cashBuffer(),
            leverage,
            cash.riskPolicyId(),
            cash.riskPolicyHash(),
            cash.reservationVersion(),
            cash.createdMoment(),
            ReservationState.HELD);
    RuntimeCashOrderSnapshotV1 snapshot =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            Collections.singletonList(margin),
            original.eventBuckets(),
            original.submissions(),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());
    String encoded = RuntimeOrderSnapshotCodec.encode(snapshot);
    assertEquals(true, encoded.contains("\"canonical_encoding_version\":4"));
    assertEquals(true, encoded.contains("\"margin_leverage_half_units\":10"));
    RuntimeCashOrderSnapshotV1 decoded = RuntimeOrderSnapshotCodec.decode(encoded);
    assertEquals(snapshot, decoded);
    assertEquals(leverage, decoded.reservations().get(0).marginLeverage());
  }

  @Test
  void fullOrderSnapshotRestoresActiveTerminalAndCounterState() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    OrderV2 active =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 10L, "snapshot-active", 0L)));
    OrderV2 terminal =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 5L, "snapshot-terminal", 0L)));
    OrderResultV1 cancelled =
        source.application.cancel(
            source.cancel(
                terminal,
                OrderStatus.CANCELLED,
                OrderReasonCode.USER_CANCELLED,
                1L,
                "snapshot-cancel"));
    assertEquals(OrderCommandStatusV1.CANCELLED, cancelled.status());

    RuntimeCashOrderSnapshotV1 snapshot = source.orders.captureSnapshot();
    CashOrderTestFixture restored = new CashOrderTestFixture();
    restored.orders.restoreSnapshot(snapshot);

    assertEquals(snapshot, restored.orders.captureSnapshot());
    assertEquals(
        active.orderId(),
        restored
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, active.orderId())
            .get()
            .order()
            .orderId());
    assertEquals(
        OrderStatus.CANCELLED,
        restored
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, terminal.orderId())
            .get()
            .order()
            .status());
    assertEquals(
        snapshot.nextGlobalSequence(), restored.orders.captureSnapshot().nextGlobalSequence());
  }

  @Test
  void observationKeySurvivesCanonicalSnapshotRoundTrip() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(1_000L);
    OrderV2 order =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 1L, "snapshot-observation", 0L)));
    OrderResultV1 observed =
        source.orders.observe(
            new OrderObservationCommandV1(
                order.accountId(),
                order.orderId(),
                order.version(),
                order.generationId(),
                OrderStatus.ACTIVE,
                OrderReasonCode.LIQUIDITY_STALL,
                1L,
                "attempt%|1",
                CashOrderTestFixture.repeat('b')));
    assertEquals(OrderCommandStatusV1.UPDATED, observed.status());

    RuntimeCashOrderSnapshotV1 snapshot = source.orders.captureSnapshot();
    RuntimeCashOrderSnapshotV1 decoded =
        RuntimeOrderSnapshotCodec.decode(RuntimeOrderSnapshotCodec.encode(snapshot));
    assertEquals(snapshot, decoded);

    CashOrderTestFixture restored = new CashOrderTestFixture();
    restored.orders.restoreSnapshot(decoded);
    assertEquals(decoded, restored.orders.captureSnapshot());
  }

  @Test
  void fullOrderSnapshotRestoreRejectsDuplicateOrders() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(1_000L);
    OrderV2 order =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 1L, "snapshot-duplicate", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    List<OrderV2> duplicateOrders = new ArrayList<OrderV2>(original.orders());
    duplicateOrders.add(order);
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            duplicateOrders,
            original.reservations(),
            original.eventBuckets(),
            original.submissions(),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void fullOrderSnapshotRestoresCommittedFillEvidence() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    OrderV2 order =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 10L, "snapshot-fill", 0L)));
    OrderResultV1 fill =
        source.application.processTick(
            source.tick(
                order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "snapshot-fill"));
    assertEquals(OrderCommandStatusV1.UPDATED, fill.status());
    RuntimeCashOrderSnapshotV1 snapshot = source.orders.captureSnapshot();
    assertEquals(1, snapshot.fills().size());

    CashOrderTestFixture restored = new CashOrderTestFixture();
    restored.orders.restoreSnapshot(snapshot);

    assertEquals(snapshot, restored.orders.captureSnapshot());
  }

  @Test
  void restoreRejectsEventHistoryTamper() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(1_000L);
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-event-tamper", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    OrderEventBucketV1 bucket = original.eventBuckets().get(0);
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            original.reservations(),
            Collections.singletonList(
                new OrderEventBucketV1(
                    bucket.accountId(), bucket.orderId(), Collections.emptyList())),
            original.submissions(),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void restoreRejectsReservationStateMismatch() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(1_000L);
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-reservation-tamper", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    ReservationV1 reservation = original.reservations().get(0);
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            Collections.singletonList(reservation.withState(ReservationState.RELEASED)),
            original.eventBuckets(),
            original.submissions(),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void restoreRejectsCounterHighWaterTamper() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(1_000L);
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-counter-one", 0L)));
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-counter-two", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    Map<String, Long> counters = new TreeMap<String, Long>(original.nextSequences());
    counters.put(CashOrderTestFixture.ACCOUNT_ID, Long.valueOf(1L));
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            original.reservations(),
            original.eventBuckets(),
            original.submissions(),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            counters,
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void restoreRejectsFillTransactionTamper() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    OrderV2 order =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 10L, "snapshot-fill-tamper", 0L)));
    source.application.processTick(
        source.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "snapshot-fill-tamper"));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    RuntimeOrderFillEvidenceV1 fill = original.fills().get(0);
    LedgerTransaction changedTransaction =
        new LedgerTransaction(
            fill.transaction().transactionId(),
            "acct-other",
            fill.transaction().idempotencyKey(),
            fill.transaction().tick(),
            fill.transaction().kind(),
            fill.transaction().status(),
            fill.transaction().sourceEventId().orElse(null),
            fill.transaction().sourceBusinessKey().orElse(null),
            fill.transaction().postings());
    RuntimeOrderFillEvidenceV1 tamperedFill =
        new RuntimeOrderFillEvidenceV1(
            fill.command(),
            fill.tickCommand().orElse(null),
            changedTransaction,
            fill.resultingOrderVersion(),
            fill.resultingOrderStatus(),
            fill.resultingLotVersion(),
            fill.resultingLots());
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            original.reservations(),
            original.eventBuckets(),
            original.submissions(),
            Collections.singletonList(tamperedFill),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void restoreRejectsMissingFillEvidenceForTerminalFillEvent() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    OrderV2 order =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 10L, "snapshot-fill-missing", 0L)));
    source.application.processTick(
        source.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "snapshot-fill-missing"));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            original.reservations(),
            original.eventBuckets(),
            original.submissions(),
            Collections.emptyList(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void restoreRejectsCompletedFillWithTradeIdAndEvidenceRemovedTogether() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(10_000L);
    OrderV2 order =
        accepted(
            source.application.submit(
                source.marketCommand(OrderSide.BUY, 10L, "snapshot-fill-erased", 0L)));
    source.application.processTick(
        source.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "snapshot-fill-erased"));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    OrderEventBucketV1 bucket = original.eventBuckets().get(0);
    List<OrderEventV1> events = new ArrayList<OrderEventV1>(bucket.events());
    int finalIndex = events.size() - 1;
    OrderEventV1 finalEvent = events.get(finalIndex);
    events.set(
        finalIndex,
        new OrderEventV1(
            finalEvent.eventId(),
            finalEvent.orderId(),
            finalEvent.eventSequence(),
            finalEvent.fromStatus().orElse(null),
            finalEvent.toStatus(),
            finalEvent.tick(),
            finalEvent.attemptId().orElse(null),
            finalEvent.reservationDelta(),
            null,
            finalEvent.reasonCode().orElse(null),
            finalEvent.correlationId(),
            finalEvent.snapshotHash().orElse(null)));
    RuntimeCashOrderSnapshotV1 tampered =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            original.reservations(),
            Collections.singletonList(
                new OrderEventBucketV1(bucket.accountId(), bucket.orderId(), events)),
            original.submissions(),
            Collections.emptyList(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    CashOrderTestFixture target = new CashOrderTestFixture();
    assertThrows(IllegalArgumentException.class, () -> target.orders.restoreSnapshot(tampered));
  }

  @Test
  void stateHashCoversFullSubmissionEvidence() {
    CashOrderTestFixture source = new CashOrderTestFixture();
    source.seedCash(1_000L);
    accepted(
        source.application.submit(
            source.marketCommand(OrderSide.BUY, 1L, "snapshot-hash-submission", 0L)));
    RuntimeCashOrderSnapshotV1 original = source.orders.captureSnapshot();
    RuntimeOrderSubmissionEvidenceV1 evidence = original.submissions().get(0);
    OrderSubmissionCommandV1 command = evidence.command();
    OrderSubmissionCommandV1 changedCommand =
        new OrderSubmissionCommandV1(
            command.accountId(),
            command.instrumentId(),
            command.orderType(),
            command.side(),
            Quantity.ofUnits(command.requestedQuantity().units() + 1L),
            command.limitPrice().orElse(null),
            command.triggerPrice().orElse(null),
            command.protectionBps().orElse(null),
            command.timeInForce(),
            command.generationId(),
            command.idempotencyKey(),
            command.createdMoment(),
            command.globalSequenceNo());
    RuntimeCashOrderSnapshotV1 changed =
        new RuntimeCashOrderSnapshotV1(
            original.orders(),
            original.reservations(),
            original.eventBuckets(),
            Collections.singletonList(
                new RuntimeOrderSubmissionEvidenceV1(
                    changedCommand, evidence.accountId(), evidence.orderId())),
            original.fills(),
            original.observationKeys(),
            original.nextOrderNumbers(),
            original.nextSequences(),
            original.nextGlobalSequence());

    assertNotEquals(original.stateHash(), changed.stateHash());
  }

  @Test
  void stateHashDistinguishesAbsentOptionalFromLiteralN() {
    OrderV2 absent = syntheticOrder(null);
    OrderV2 literalN = syntheticOrder("N");
    RuntimeCashOrderSnapshotV1 absentSnapshot = syntheticSnapshot(absent);
    RuntimeCashOrderSnapshotV1 literalNSnapshot = syntheticSnapshot(literalN);

    assertNotEquals(absentSnapshot.stateHash(), literalNSnapshot.stateHash());
  }

  private static RuntimeCashOrderSnapshotV1 syntheticSnapshot(OrderV2 order) {
    return new RuntimeCashOrderSnapshotV1(
        Collections.singletonList(order),
        Collections.emptyList(),
        Collections.emptyList(),
        Collections.emptyList(),
        Collections.emptyList(),
        Collections.emptySet(),
        Collections.singletonMap(
            CashOrderTestFixture.ACCOUNT_ID, Long.valueOf(order.sequenceNo() + 1L)),
        Collections.singletonMap(
            CashOrderTestFixture.ACCOUNT_ID, Long.valueOf(order.sequenceNo() + 1L)),
        order.globalSequenceNo() + 1L);
  }

  private static OrderV2 syntheticOrder(String reservationId) {
    return new OrderV2(
        CashOrderTestFixture.ACCOUNT_ID,
        new GenerationId("0000000001"),
        "ord-" + CashOrderTestFixture.ACCOUNT_ID + "-1",
        CashOrderTestFixture.INSTRUMENT_ID,
        OrderType.MARKET,
        OrderSide.BUY,
        Quantity.ofUnits(1L),
        Quantity.ofUnits(1L),
        null,
        null,
        null,
        TimeInForce.GTC,
        OrderStatus.ACTIVE,
        reservationId,
        OrderFillPolicy.PARTIAL_CANCEL,
        1L,
        "hash-key",
        0L,
        1L,
        1L,
        OrderReasonCode.ACCEPTED);
  }

  private static OrderV2 accepted(OrderResultV1 result) {
    assertEquals(OrderCommandStatusV1.ACCEPTED, result.status());
    return result.orderView().get().order();
  }
}
