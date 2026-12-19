/*
 * 职责：拥有订单、预占、事件、提交/成交幂等索引、观察去重和版本计数的不可变状态。
 * 不变量：订单版本、事件序列、预占引用、成交凭证和账户/全局高水位必须连续闭合。
 * 失败语义：准备更新失败不得推进任何计数或发布部分 state copy。
 * 最近修改：2026-12-08 04:07:21 +08:00
 */

package org.sectorbourse.modules.order;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderObservationKeyV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1.OrderEventBucketV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderFillEvidenceV1;
import org.sectorbourse.contracts.runtime.RuntimeOrderSubmissionEvidenceV1;

/** 包私有的不可变订单状态所有者只能在聚合屏障下访问。 */
final class InMemoryCashOrderStore {
  /** 稳定的阶次比较器。 */
  private static final Comparator<OrderV2> ORDER_COMPARATOR = OrderComparator.INSTANCE;

  /** 当前提交的状态参考。 */
  private State current = State.empty();

  /** 返回当前的不可变状态快照。 */
  State snapshot() {
    return current;
  }

  /** 发布一个完全构造的不可变状态引用。 */
  void publish(State state) {
    current = state;
  }

  /** 捕获完整的不可变的提交所有者状态。 */
  RuntimeCashOrderSnapshotV1 captureSnapshot() {
    State state = current;
    List<OrderEventBucketV1> eventBuckets = new ArrayList<OrderEventBucketV1>(state.events.size());
    for (Map.Entry<String, List<OrderEventV1>> entry : state.events.entrySet()) {
      int separator = entry.getKey().indexOf('\u0000');
      if (separator <= 0 || separator == entry.getKey().length() - 1) {
        throw new IllegalStateException("invalid committed event key");
      }
      eventBuckets.add(
          new OrderEventBucketV1(
              entry.getKey().substring(0, separator),
              entry.getKey().substring(separator + 1),
              entry.getValue()));
    }
    List<RuntimeOrderSubmissionEvidenceV1> submissions =
        new ArrayList<RuntimeOrderSubmissionEvidenceV1>(state.submissions.size());
    for (StoredSubmission stored : state.submissions.values()) {
      submissions.add(
          new RuntimeOrderSubmissionEvidenceV1(stored.command, stored.accountId, stored.orderId));
    }
    List<RuntimeOrderFillEvidenceV1> fills =
        new ArrayList<RuntimeOrderFillEvidenceV1>(state.fills.size());
    for (StoredFill stored : state.fills.values()) {
      fills.add(
          new RuntimeOrderFillEvidenceV1(
              stored.command,
              stored.tickCommand,
              stored.transaction,
              stored.resultingOrderVersion,
              stored.resultingOrderStatus,
              stored.resultingLotVersion,
              stored.resultingLots));
    }
    return new RuntimeCashOrderSnapshotV1(
        new ArrayList<OrderV2>(state.orders.values()),
        new ArrayList<ReservationV1>(state.reservations.values()),
        eventBuckets,
        submissions,
        fills,
        state.observationKeys,
        state.nextOrderNumbers,
        state.nextSequences,
        state.nextGlobalSequence);
  }

  /** 将一个经过充分验证的快照安装到空所有者中。 */
  void restoreSnapshot(RuntimeCashOrderSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    if (!isEmpty()) {
      throw new IllegalStateException("cash-order owner is not empty");
    }
    State candidate = buildCandidate(snapshot);
    validateCandidate(snapshot, candidate);
    current = candidate;
  }

  /** 构建一个候选状态而不发布任何参考。 */
  private static State buildCandidate(RuntimeCashOrderSnapshotV1 snapshot) {
    Map<String, OrderV2> orders = new TreeMap<String, OrderV2>();
    for (OrderV2 order : snapshot.orders()) {
      putUnique(orders, orderKey(order.accountId(), order.orderId()), order, "duplicate order");
    }
    Map<String, ReservationV1> reservations = new TreeMap<String, ReservationV1>();
    for (ReservationV1 reservation : snapshot.reservations()) {
      putUnique(reservations, reservation.reservationId(), reservation, "duplicate reservation");
    }
    Map<String, List<OrderEventV1>> events = new TreeMap<String, List<OrderEventV1>>();
    for (OrderEventBucketV1 bucket : snapshot.eventBuckets()) {
      putUnique(
          events,
          orderKey(bucket.accountId(), bucket.orderId()),
          bucket.events(),
          "duplicate event bucket");
    }
    Map<String, StoredSubmission> submissions = new TreeMap<String, StoredSubmission>();
    for (RuntimeOrderSubmissionEvidenceV1 evidence : snapshot.submissions()) {
      putUnique(
          submissions,
          evidence.accountId() + "\u0000" + evidence.command().idempotencyKey(),
          new StoredSubmission(evidence.command(), evidence.accountId(), evidence.orderId()),
          "duplicate submission evidence");
    }
    Map<String, StoredFill> fills = new TreeMap<String, StoredFill>();
    for (RuntimeOrderFillEvidenceV1 evidence : snapshot.fills()) {
      putUnique(
          fills,
          evidence.command().accountId()
              + "\u0000"
              + evidence.command().transactionIdempotencyKey(),
          new StoredFill(
              evidence.command(),
              evidence.tickCommand().orElse(null),
              evidence.transaction(),
              evidence.resultingOrderVersion(),
              evidence.resultingOrderStatus(),
              evidence.resultingLotVersion(),
              evidence.resultingLots()),
          "duplicate fill evidence");
    }
    return new State(
        orders,
        reservations,
        events,
        submissions,
        fills,
        snapshot.observationKeys(),
        snapshot.nextOrderNumbers(),
        snapshot.nextSequences(),
        snapshot.nextGlobalSequence());
  }

  /** 在发布之前验证每个跨所有者订单不变式。 */
  private static void validateCandidate(RuntimeCashOrderSnapshotV1 original, State candidate) {
    validateOrders(candidate);
    validateCounters(candidate);
    validateFills(candidate);
    validateObservationKeys(candidate);
    InMemoryCashOrderStore roundTripStore = new InMemoryCashOrderStore();
    roundTripStore.current = candidate;
    if (!roundTripStore.captureSnapshot().equals(original)) {
      throw new IllegalArgumentException("snapshot did not round-trip exactly");
    }
  }

  /** 要求在插入之前不存在一个地图键。 */
  private static <T> void putUnique(Map<String, T> values, String key, T value, String failure) {
    if (values.put(key, value) != null) {
      throw new IllegalArgumentException(failure);
    }
  }

  /** 验证订单、预订、活动和提交关闭。 */
  private static void validateOrders(State state) {
    Map<String, ReservationV1> reservationByOrder = new TreeMap<String, ReservationV1>();
    for (ReservationV1 reservation : state.reservations.values()) {
      if (reservationByOrder.put(reservation.orderId(), reservation) != null) {
        throw new IllegalArgumentException("multiple reservations reference one order");
      }
    }
    Map<String, StoredSubmission> submissionByOrder = new TreeMap<String, StoredSubmission>();
    for (StoredSubmission submission : state.submissions.values()) {
      if (submissionByOrder.put(submission.orderId(), submission) != null) {
        throw new IllegalArgumentException("multiple submissions reference one order");
      }
    }
    if (reservationByOrder.size() != state.orders.size()
        || submissionByOrder.size() != state.orders.size()
        || state.events.size() != state.orders.size()) {
      throw new IllegalArgumentException("order owner index cardinality mismatch");
    }
    GenerationId generation = null;
    for (OrderV2 order : state.orders.values()) {
      if (generation == null) {
        generation = order.generationId();
      } else if (!generation.equals(order.generationId())) {
        throw new IllegalArgumentException("order generations differ");
      }
      if (order.sequenceNo() < 1L || order.globalSequenceNo() < 1L) {
        throw new IllegalArgumentException("order high-water identity is invalid");
      }
      ReservationV1 reservation = reservationByOrder.get(order.orderId());
      validateOrderReservation(order, reservation);
      StoredSubmission submission = submissionByOrder.get(order.orderId());
      validateSubmission(order, submission);
      List<OrderEventV1> events = state.events(order.accountId(), order.orderId());
      validateOrderEvents(order, reservation, events);
    }
  }

  /** 验证一个订单/预订状态矩阵和准确身份。 */
  private static void validateOrderReservation(OrderV2 order, ReservationV1 reservation) {
    if (reservation == null
        || !order.reservationId().isPresent()
        || !order.reservationId().get().equals(reservation.reservationId())) {
      throw new IllegalArgumentException("order reservation reference is missing");
    }
    if (!order.accountId().equals(reservation.accountId())
        || !order.orderId().equals(reservation.orderId())
        || !order.instrumentId().equals(reservation.instrumentId())
        || !order.generationId().equals(reservation.generationId())
        || order.createdMoment() != reservation.createdMoment()
        || !order.requestedQuantity().equals(reservation.reservedQuantity())) {
      throw new IllegalArgumentException("order reservation identity mismatch");
    }
    boolean sideKindMatches =
        order.side() == org.sectorbourse.contracts.execution.OrderSide.BUY
            ? reservation.kind() == ReservationKind.OPEN_CASH_BUY
                || reservation.kind() == ReservationKind.OPEN_MARGIN_LONG
                || reservation.kind() == ReservationKind.CLOSE_SHORT
            : reservation.kind() == ReservationKind.CLOSE_LONG
                || reservation.kind() == ReservationKind.OPEN_SHORT;
    if (!sideKindMatches) {
      throw new IllegalArgumentException("order reservation kind mismatch");
    }
    ReservationState expectedState =
        order.status().isTerminal()
            ? order.status() == OrderStatus.COMPLETED
                ? ReservationState.CONSUMED
                : ReservationState.RELEASED
            : ReservationState.HELD;
    long expectedVersion = order.status().isTerminal() ? 2L : 1L;
    if (reservation.state() != expectedState
        || reservation.reservationVersion() != expectedVersion) {
      throw new IllegalArgumentException("order reservation state matrix mismatch");
    }
  }

  /** 验证一个订单的准确提交重播数据。 */
  private static void validateSubmission(OrderV2 order, StoredSubmission submission) {
    if (submission == null
        || !order.accountId().equals(submission.accountId())
        || !order.orderId().equals(submission.orderId())) {
      throw new IllegalArgumentException("order submission evidence is missing");
    }
    OrderSubmissionCommandV1 command = submission.command;
    if (!order.accountId().equals(command.accountId())
        || !order.instrumentId().equals(command.instrumentId())
        || order.orderType() != command.orderType()
        || order.side() != command.side()
        || !order.requestedQuantity().equals(command.requestedQuantity())
        || !Objects.equals(order.limitPrice().orElse(null), command.limitPrice().orElse(null))
        || !Objects.equals(order.triggerPrice().orElse(null), command.triggerPrice().orElse(null))
        || !Objects.equals(order.protectionBps().orElse(null), command.protectionBps().orElse(null))
        || order.timeInForce() != command.timeInForce()
        || !order.generationId().equals(command.generationId())
        || !order.idempotencyKey().equals(command.idempotencyKey())
        || order.createdMoment() != command.createdMoment()
        || (command.globalSequenceNo() != 0L
            && order.globalSequenceNo() != command.globalSequenceNo())) {
      throw new IllegalArgumentException("submission command differs from its order");
    }
  }

  /** 验证仅附加事件链和精确的终端投影。 */
  private static void validateOrderEvents(
      OrderV2 order, ReservationV1 reservation, List<OrderEventV1> events) {
    if (events.size() != order.version()) {
      throw new IllegalArgumentException("order event count differs from order version");
    }
    OrderStatus previous = null;
    long previousTick = -1L;
    long reservationDelta = 0L;
    for (int index = 0; index < events.size(); index++) {
      OrderEventV1 event = events.get(index);
      long expectedSequence = index + 1L;
      if (!order.orderId().equals(event.orderId())
          || event.eventSequence() != expectedSequence
          || !event.eventId().equals(order.orderId() + "-event-" + expectedSequence)) {
        throw new IllegalArgumentException("order event identity or sequence mismatch");
      }
      if (index == 0) {
        OrderStatus expectedInitial =
            order.orderType() == org.sectorbourse.contracts.execution.OrderType.BASIC_STOP
                ? OrderStatus.PENDING_TRIGGER
                : OrderStatus.ACTIVE;
        if (event.fromStatus().isPresent()
            || event.toStatus() != expectedInitial
            || event.tick() != order.createdMoment()) {
          throw new IllegalArgumentException("order initial event mismatch");
        }
      } else if (!event.fromStatus().isPresent()
          || event.fromStatus().get() != previous
          || !isAllowedEventTransition(previous, event.toStatus())) {
        throw new IllegalArgumentException("order event status chain mismatch");
      }
      if (event.tick() < previousTick) {
        throw new IllegalArgumentException("order event ticks are not monotonic");
      }
      previousTick = event.tick();
      reservationDelta = Math.addExact(reservationDelta, event.reservationDelta().minorUnits());
      previous = event.toStatus();
    }
    OrderEventV1 last = events.get(events.size() - 1);
    if (previous != order.status()
        || !Objects.equals(last.reasonCode().orElse(null), order.reasonCode().orElse(null))) {
      throw new IllegalArgumentException("order terminal event does not reach current state");
    }
    long expectedDelta =
        order.status().isTerminal() ? 0L : reservation.totalCashReservation().minorUnits();
    if (reservationDelta != expectedDelta) {
      throw new IllegalArgumentException("order event reservation delta does not balance");
    }
  }

  /** 返回一个事件链转换是否是持久状态矩阵的一部分。 */
  private static boolean isAllowedEventTransition(OrderStatus from, OrderStatus to) {
    if (from == to) {
      return true;
    }
    switch (from) {
      case PENDING_TRIGGER:
        return to == OrderStatus.ACTIVE
            || to == OrderStatus.PENDING_PROTECTION
            || to == OrderStatus.SUSPENDED
            || to == OrderStatus.CANCELLED
            || to == OrderStatus.EXPIRED
            || to == OrderStatus.REJECTED;
      case ACTIVE:
        return to == OrderStatus.PARTIALLY_FILLED
            || to == OrderStatus.PENDING_PROTECTION
            || to == OrderStatus.SUSPENDED
            || to == OrderStatus.COMPLETED
            || to == OrderStatus.CANCELLED
            || to == OrderStatus.PARTIALLY_FILLED_CANCELLED
            || to == OrderStatus.EXPIRED;
      case PARTIALLY_FILLED:
        return to == OrderStatus.ACTIVE
            || to == OrderStatus.PENDING_PROTECTION
            || to == OrderStatus.SUSPENDED
            || to == OrderStatus.COMPLETED
            || to == OrderStatus.CANCELLED
            || to == OrderStatus.PARTIALLY_FILLED_CANCELLED
            || to == OrderStatus.EXPIRED;
      case PENDING_PROTECTION:
        return to == OrderStatus.ACTIVE
            || to == OrderStatus.PENDING_TRIGGER
            || to == OrderStatus.SUSPENDED
            || to == OrderStatus.COMPLETED
            || to == OrderStatus.CANCELLED
            || to == OrderStatus.PARTIALLY_FILLED_CANCELLED
            || to == OrderStatus.EXPIRED;
      case SUSPENDED:
        return to == OrderStatus.ACTIVE
            || to == OrderStatus.PENDING_TRIGGER
            || to == OrderStatus.PENDING_PROTECTION
            || to == OrderStatus.CANCELLED
            || to == OrderStatus.EXPIRED
            || to == OrderStatus.REJECTED;
      default:
        return false;
    }
  }

  /** 验证每个帐户和全局计数器的高水位线。 */
  private static void validateCounters(State state) {
    Map<String, Long> orderNumbers = new TreeMap<String, Long>();
    Map<String, Long> sequences = new TreeMap<String, Long>();
    long maxGlobalSequence = 0L;
    for (OrderV2 order : state.orders.values()) {
      long orderNumber = orderNumber(order);
      orderNumbers.put(
          order.accountId(),
          Long.valueOf(
              Math.max(orderNumbers.getOrDefault(order.accountId(), 0L).longValue(), orderNumber)));
      sequences.put(
          order.accountId(),
          Long.valueOf(
              Math.max(
                  sequences.getOrDefault(order.accountId(), 0L).longValue(), order.sequenceNo())));
      maxGlobalSequence = Math.max(maxGlobalSequence, order.globalSequenceNo());
    }
    if (!state.nextOrderNumbers.keySet().equals(orderNumbers.keySet())
        || !state.nextSequences.keySet().equals(sequences.keySet())) {
      throw new IllegalArgumentException("counter account set differs from committed orders");
    }
    for (Map.Entry<String, Long> entry : orderNumbers.entrySet()) {
      long expectedOrder = Math.addExact(entry.getValue().longValue(), 1L);
      long expectedSequence = Math.addExact(sequences.get(entry.getKey()).longValue(), 1L);
      if (state.nextOrderNumbers.get(entry.getKey()).longValue() != expectedOrder
          || state.nextSequences.get(entry.getKey()).longValue() != expectedSequence) {
        throw new IllegalArgumentException("per-account counter high-water mismatch");
      }
    }
    if (state.nextGlobalSequence < Math.addExact(maxGlobalSequence, 1L)) {
      throw new IllegalArgumentException("global sequence high-water mismatch");
    }
    for (StoredFill fill : state.fills.values()) {
      if (fill.command().globalSequenceNo() != 0L
          && fill.command().globalSequenceNo() >= state.nextGlobalSequence) {
        throw new IllegalArgumentException("fill sequence exceeds committed high-water");
      }
      if (fill.tickCommand() != null
          && fill.tickCommand().globalSequenceNo() != 0L
          && fill.tickCommand().globalSequenceNo() >= state.nextGlobalSequence) {
        throw new IllegalArgumentException("tick sequence exceeds committed high-water");
      }
    }
  }

  /** 解析规范订单号后缀。 */
  private static long orderNumber(OrderV2 order) {
    String prefix = "ord-" + order.accountId() + "-";
    if (!order.orderId().startsWith(prefix)) {
      throw new IllegalArgumentException("order identity is not canonical");
    }
    String suffix = order.orderId().substring(prefix.length());
    if (suffix.isEmpty()) {
      throw new IllegalArgumentException("order number is missing");
    }
    long value;
    try {
      value = Long.parseLong(suffix);
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("order number is invalid", exception);
    }
    if (value < 1L || Long.toString(value).length() != suffix.length()) {
      throw new IllegalArgumentException("order number is not canonical");
    }
    return value;
  }

  /** 验证填充证据及其确切的订单/交易预测。 */
  private static void validateFills(State state) {
    Set<String> fillIds = new TreeSet<String>();
    Set<String> transactionIds = new TreeSet<String>();
    Map<String, StoredFill> fillsById = new TreeMap<String, StoredFill>();
    Map<String, StoredFill> fillsByOrder = new TreeMap<String, StoredFill>();
    for (StoredFill fill : state.fills.values()) {
      CashFillExecutionCommandV1 command = fill.command();
      if (!fillIds.add(command.fillId()) || !transactionIds.add(command.transactionId())) {
        throw new IllegalArgumentException("fill or transaction identity is duplicated");
      }
      fillsById.put(command.fillId(), fill);
      if (fillsByOrder.put(command.orderId(), fill) != null) {
        throw new IllegalArgumentException("multiple fills reference one order");
      }
      OrderV2 order = state.order(command.accountId(), command.orderId());
      if (order == null
          || !order.generationId().equals(command.generationId())
          || order.version() != fill.resultingOrderVersion()
          || order.status() != fill.resultingOrderStatus()
          || !fill.resultingOrderStatus().isTerminal()
          || fill.resultingLotVersion() <= 0L
          || command.expectedOrderVersion() >= fill.resultingOrderVersion()) {
        throw new IllegalArgumentException("fill order evidence is inconsistent");
      }
      if (!order.orderId().equals(command.proposal().intentId())
          || !order.generationId().equals(command.proposal().generationId())
          || command.proposal().tick() != command.transactionTick()
          || !command.executionSnapshotHash().equals(command.proposal().marketBaseSnapshotHash())) {
        throw new IllegalArgumentException("fill proposal identity is inconsistent");
      }
      ReservationV1 reservation = state.reservation(order.reservationId().get());
      if (!command.riskPolicyId().equals(reservation.riskPolicyId())
          || !command.riskPolicyHash().equals(reservation.riskPolicyHash())) {
        throw new IllegalArgumentException("fill policy evidence differs from reservation");
      }
      validateRemainder(order, command);
      validateFillTransaction(command, fill.transaction());
      validateFillEvent(state, order, reservation, fill);
      validateFillLots(order, command, fill.resultingLots());
      if (fill.tickCommand() != null) {
        validateTickCommand(command, fill.tickCommand());
      }
    }
    validateFillEventCoverage(state, fillsById);
  }

  /** 要求每个填充事件都有一个证据记录，并且每个记录都有一个事件。 */
  private static void validateFillEventCoverage(State state, Map<String, StoredFill> fillsById) {
    Set<String> referencedFillIds = new TreeSet<String>();
    for (OrderV2 order : state.orders.values()) {
      boolean sawFillEvent = false;
      for (OrderEventV1 event : state.events(order.accountId(), order.orderId())) {
        if (!event.tradeId().isPresent()) {
          continue;
        }
        sawFillEvent = true;
        String fillId = event.tradeId().get();
        StoredFill fill = fillsById.get(fillId);
        if (fill == null
            || !order.accountId().equals(fill.command().accountId())
            || !order.orderId().equals(fill.command().orderId())
            || !referencedFillIds.add(fillId)) {
          throw new IllegalArgumentException("fill event coverage is inconsistent");
        }
      }
      boolean fillRequired =
          order.status() == OrderStatus.COMPLETED
              || order.status() == OrderStatus.PARTIALLY_FILLED_CANCELLED
              || order.remainingQuantity().units() < order.requestedQuantity().units();
      if (fillRequired && !sawFillEvent) {
        throw new IllegalArgumentException("terminal fill has no fill event or evidence");
      }
    }
    if (!referencedFillIds.equals(fillsById.keySet())) {
      throw new IllegalArgumentException("fill evidence is missing or orphaned");
    }
  }

  /** 根据最终订单结果验证一项计划余数。 */
  private static void validateRemainder(OrderV2 order, CashFillExecutionCommandV1 command) {
    long executable = command.proposal().executableQuantity().units();
    long requested = order.requestedQuantity().units();
    if (executable > requested) {
      throw new IllegalArgumentException("fill exceeds requested quantity");
    }
    long expectedRemaining = requested - executable;
    if (order.remainingQuantity().units() != expectedRemaining) {
      throw new IllegalArgumentException("fill remaining quantity is inconsistent");
    }
    boolean full = executable == requested;
    if (full) {
      if (order.status() != OrderStatus.COMPLETED
          || !order.reasonCode().isPresent()
          || order.reasonCode().get() != OrderReasonCode.COMPLETED
          || command.remainderInstruction().isPresent()
          || command.proposal().remainderInstructionId().isPresent()
          || order.remainingQuantity().units() != 0L) {
        throw new IllegalArgumentException("full fill completion matrix is inconsistent");
      }
      return;
    }
    OrderStatus expectedStatus =
        command.expireRemainder() ? OrderStatus.EXPIRED : OrderStatus.PARTIALLY_FILLED_CANCELLED;
    OrderReasonCode expectedReason =
        command.expireRemainder() ? OrderReasonCode.DAY_EXPIRED : OrderReasonCode.PARTIAL_CANCEL;
    if (order.status() != expectedStatus
        || !order.reasonCode().isPresent()
        || order.reasonCode().get() != expectedReason) {
      throw new IllegalArgumentException("partial fill terminal matrix is inconsistent");
    }
    if (!command.remainderInstruction().isPresent()
        || !command.proposal().remainderInstructionId().isPresent()
        || !command.remainderInstruction().get().intentId().equals(order.orderId())
        || command.remainderInstruction().get().remainingQuantity().units() != expectedRemaining
        || !command
            .proposal()
            .remainderInstructionId()
            .get()
            .equals(command.remainderInstruction().get().remainderInstructionId())) {
      throw new IllegalArgumentException("partial fill remainder evidence is missing");
    }
    org.sectorbourse.contracts.execution.RemainderAction expectedAction =
        command.expireRemainder()
            ? org.sectorbourse.contracts.execution.RemainderAction.EXPIRE
            : org.sectorbourse.contracts.execution.RemainderAction.CANCEL_REMAINDER;
    if (command.remainderInstruction().get().action() != expectedAction) {
      throw new IllegalArgumentException("partial fill remainder action is inconsistent");
    }
  }

  /** 验证结算交易围栏，无需更换账本关闭。 */
  private static void validateFillTransaction(
      CashFillExecutionCommandV1 command, LedgerTransaction transaction) {
    if (!command.accountId().equals(transaction.accountId())
        || !command.transactionId().equals(transaction.transactionId())
        || !command.transactionIdempotencyKey().equals(transaction.idempotencyKey())
        || command.transactionTick() != transaction.tick()
        || transaction.kind()
            != org.sectorbourse.contracts.ledger.LedgerTransactionKind.TRADE_SETTLEMENT
        || transaction.status() != org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED
        || !transaction.sourceEventId().isPresent()
        || !command.fillId().equals(transaction.sourceEventId().get())
        || !transaction.sourceBusinessKey().isPresent()
        || !transaction
            .sourceBusinessKey()
            .get()
            .equals("sector_bourse.fill/" + command.fillId())) {
      throw new IllegalArgumentException("fill settlement transaction fence is inconsistent");
    }
  }

  /** 验证一次填充发出的确切终止事件。 */
  private static void validateFillEvent(
      State state, OrderV2 order, ReservationV1 reservation, StoredFill fill) {
    List<OrderEventV1> events = state.events(order.accountId(), order.orderId());
    int eventIndex = Math.toIntExact(fill.resultingOrderVersion() - 1L);
    if (eventIndex < 0 || eventIndex >= events.size()) {
      throw new IllegalArgumentException("fill event index is outside order history");
    }
    OrderEventV1 event = events.get(eventIndex);
    long expectedDelta =
        order.side() == org.sectorbourse.contracts.execution.OrderSide.BUY
            ? reservation.totalCashReservation().negated().minorUnits()
            : 0L;
    if (event.toStatus() != fill.resultingOrderStatus()
        || event.tradeId().isPresent() == false
        || !fill.command().fillId().equals(event.tradeId().get())
        || !fill.command().fillId().equals(event.attemptId().orElse(null))
        || !fill.command().fillId().equals(event.correlationId())
        || event.tick() != fill.command().transactionTick()
        || !fill.command().executionSnapshotHash().equals(event.snapshotHash().orElse(null))
        || event.reservationDelta().minorUnits() != expectedDelta) {
      throw new IllegalArgumentException("fill terminal event evidence is inconsistent");
    }
  }

  /** 验证准确的填充后批次预测。 */
  private static void validateFillLots(
      OrderV2 order, CashFillExecutionCommandV1 command, List<PositionLotV1> lots) {
    PositionLotV1 appended = null;
    for (PositionLotV1 lot : lots) {
      if (command.fillId().equals(lot.sourceFillId())) {
        if (appended != null) {
          throw new IllegalArgumentException("fill produced duplicate source lots");
        }
        appended = lot;
      }
    }
    if (order.side() == org.sectorbourse.contracts.execution.OrderSide.BUY) {
      if (appended == null
          || !order.instrumentId().equals(appended.instrumentId())
          || appended.signedQuantity() != command.proposal().executableQuantity().units()
          || appended.costPerUnit().minorUnits() != command.proposal().fillPrice().raw()) {
        throw new IllegalArgumentException("buy fill lot evidence is inconsistent");
      }
    } else if (appended != null) {
      throw new IllegalArgumentException("sell fill unexpectedly created a lot");
    }
  }

  /** 根据保留的填充命令验证可选的公共刻度证据。 */
  private static void validateTickCommand(
      CashFillExecutionCommandV1 command, CashTradingTickCommandV1 tickCommand) {
    if (!command.accountId().equals(tickCommand.accountId())
        || !command.orderId().equals(tickCommand.orderId())
        || command.expectedOrderVersion() != tickCommand.expectedOrderVersion()
        || !command.generationId().equals(tickCommand.generationId())
        || command.expectedLedgerVersion() != tickCommand.expectedLedgerVersion()
        || command.transactionTick() != tickCommand.tick()
        || !command.transactionId().equals(tickCommand.transactionId())
        || !command.transactionIdempotencyKey().equals(tickCommand.transactionIdempotencyKey())
        || !command.fillId().equals(tickCommand.fillId())
        || command.globalSequenceNo() != tickCommand.globalSequenceNo()
        || !command.executionSnapshotHash().equals(tickCommand.marketBaseSnapshotHash())
        || !command
            .proposal()
            .participantLiquidityInputHash()
            .equals(tickCommand.participantLiquidityInputHash())) {
      throw new IllegalArgumentException("public tick evidence differs from fill command");
    }
  }

  /** 验证观察密钥及其确切的订单/帐户绑定。 */
  private static void validateObservationKeys(State state) {
    for (String key : state.observationKeys) {
      OrderObservationKeyV1 parsed = OrderObservationKeyV1.parse(key);
      if (state.order(parsed.accountId(), parsed.orderId()) == null) {
        throw new IllegalArgumentException("observation key references a missing order");
      }
    }
  }

  /** 返回是否不存在已提交的订单状态。 */
  boolean isEmpty() {
    State state = current;
    return state.orders.isEmpty()
        && state.reservations.isEmpty()
        && state.events.isEmpty()
        && state.submissions.isEmpty()
        && state.fills.isEmpty()
        && state.observationKeys.isEmpty()
        && state.nextOrderNumbers.isEmpty()
        && state.nextSequences.isEmpty()
        && state.nextGlobalSequence == 1L;
  }

  /** 返回一份已提交的订单。 */
  OrderV2 order(String accountId, String orderId) {
    return current.order(accountId, orderId);
  }

  /** 返回一项已提交的预订。 */
  ReservationV1 reservation(String reservationId) {
    return current.reservation(reservationId);
  }

  /** 返回防御性不可变事件列表。 */
  List<OrderEventV1> events(String accountId, String orderId) {
    return current.events(accountId, orderId);
  }

  /** 返回存储的提交条目。 */
  StoredSubmission submission(String accountId, String idempotencyKey) {
    return current.submission(accountId, idempotencyKey);
  }

  /** 按帐户和幂等性密钥返回已提交的填充命令。 */
  StoredFill fill(String accountId, String idempotencyKey) {
    return current.fill(accountId, idempotencyKey);
  }

  /** 统计一个账户的非终端订单。 */
  int activeOrderCount(String accountId) {
    return current.activeOrderCount(accountId);
  }

  /** 按稳定账户顺序列出非终端订单。 */
  List<OrderV2> activeOrders(String accountId) {
    return current.activeOrders(accountId);
  }

  /** 列出一种工具的非终端订单。 */
  List<OrderV2> activeOrdersForInstrument(String instrumentId) {
    return current.activeOrdersForInstrument(instrumentId);
  }

  /** 返回一个复合订单键。 */
  static String orderKey(String accountId, String orderId) {
    return accountId + "\u0000" + orderId;
  }

  /** 不可变的完整订单所有者状态。 */
  static final class State {
    /** 已承诺订单。 */
    private final Map<String, OrderV2> orders;

    /** 已承诺预订。 */
    private final Map<String, ReservationV1> reservations;

    /** 仅附加事件历史记录。 */
    private final Map<String, List<OrderEventV1>> events;

    /** 提交幂等性指数。 */
    private final Map<String, StoredSubmission> submissions;

    /** 提交的填充命令索引。 */
    private final Map<String, StoredFill> fills;

    /** 观察尝试重复数据删除的密钥。 */
    private final Set<String> observationKeys;

    /** 每个帐户的下一个订单号。 */
    private final Map<String, Long> nextOrderNumbers;

    /** 接下来的每个帐户命令序列。 */
    private final Map<String, Long> nextSequences;

    /** 下一个进程-全局序列。 */
    private final long nextGlobalSequence;

    /** 创建一个完整的不可变状态。 */
    private State(
        Map<String, OrderV2> orders,
        Map<String, ReservationV1> reservations,
        Map<String, List<OrderEventV1>> events,
        Map<String, StoredSubmission> submissions,
        Map<String, StoredFill> fills,
        Set<String> observationKeys,
        Map<String, Long> nextOrderNumbers,
        Map<String, Long> nextSequences,
        long nextGlobalSequence) {
      this.orders = Collections.unmodifiableMap(new TreeMap<String, OrderV2>(orders));
      this.reservations =
          Collections.unmodifiableMap(new TreeMap<String, ReservationV1>(reservations));
      Map<String, List<OrderEventV1>> copiedEvents = new TreeMap<String, List<OrderEventV1>>();
      for (Map.Entry<String, List<OrderEventV1>> entry : events.entrySet()) {
        copiedEvents.put(
            entry.getKey(),
            Collections.unmodifiableList(new ArrayList<OrderEventV1>(entry.getValue())));
      }
      this.events = Collections.unmodifiableMap(copiedEvents);
      this.submissions =
          Collections.unmodifiableMap(new TreeMap<String, StoredSubmission>(submissions));
      this.fills = Collections.unmodifiableMap(new TreeMap<String, StoredFill>(fills));
      this.observationKeys = Collections.unmodifiableSet(new TreeSet<String>(observationKeys));
      this.nextOrderNumbers =
          Collections.unmodifiableMap(new TreeMap<String, Long>(nextOrderNumbers));
      this.nextSequences = Collections.unmodifiableMap(new TreeMap<String, Long>(nextSequences));
      this.nextGlobalSequence = nextGlobalSequence;
    }

    /** 创建一个空状态。 */
    private static State empty() {
      return new State(
          Collections.<String, OrderV2>emptyMap(),
          Collections.<String, ReservationV1>emptyMap(),
          Collections.<String, List<OrderEventV1>>emptyMap(),
          Collections.<String, StoredSubmission>emptyMap(),
          Collections.<String, StoredFill>emptyMap(),
          Collections.<String>emptySet(),
          Collections.<String, Long>emptyMap(),
          Collections.<String, Long>emptyMap(),
          1L);
    }

    /** 返回一张订单。 */
    OrderV2 order(String accountId, String orderId) {
      return orders.get(orderKey(accountId, orderId));
    }

    /** 返回一项预订。 */
    ReservationV1 reservation(String reservationId) {
      return reservations.get(reservationId);
    }

    /** 返回不可变的事件历史记录。 */
    List<OrderEventV1> events(String accountId, String orderId) {
      List<OrderEventV1> history = events.get(orderKey(accountId, orderId));
      return history == null ? Collections.<OrderEventV1>emptyList() : history;
    }

    /** 返回一个提交索引条目。 */
    StoredSubmission submission(String accountId, String idempotencyKey) {
      return submissions.get(accountId + "\u0000" + idempotencyKey);
    }

    /** 返回一个填充索引条目。 */
    StoredFill fill(String accountId, String idempotencyKey) {
      return fills.get(accountId + "\u0000" + idempotencyKey);
    }

    /** 统计非终端帐户订单。 */
    int activeOrderCount(String accountId) {
      int count = 0;
      String prefix = accountId + "\u0000";
      for (Map.Entry<String, OrderV2> entry : orders.entrySet()) {
        if (entry.getKey().startsWith(prefix) && !entry.getValue().status().isTerminal()) {
          count++;
        }
      }
      return count;
    }

    /** 列出非终端帐户订单。 */
    List<OrderV2> activeOrders(String accountId) {
      List<OrderV2> active = new ArrayList<OrderV2>();
      String prefix = accountId + "\u0000";
      for (Map.Entry<String, OrderV2> entry : orders.entrySet()) {
        if (entry.getKey().startsWith(prefix) && !entry.getValue().status().isTerminal()) {
          active.add(entry.getValue());
        }
      }
      Collections.sort(active, ORDER_COMPARATOR);
      return Collections.unmodifiableList(active);
    }

    /** 列出非终端仪器订单。 */
    List<OrderV2> activeOrdersForInstrument(String instrumentId) {
      List<OrderV2> result = new ArrayList<OrderV2>();
      for (OrderV2 order : orders.values()) {
        if (!order.status().isTerminal() && instrumentId.equals(order.instrumentId())) {
          result.add(order);
        }
      }
      Collections.sort(result, ORDER_COMPARATOR);
      return Collections.unmodifiableList(result);
    }

    /** 计数持有的销售预订。 */
    long reservedSellQuantity(String accountId, String instrumentId) {
      long total = 0L;
      for (ReservationV1 reservation : reservations.values()) {
        if (reservation.accountId().equals(accountId)
            && reservation.instrumentId().equals(instrumentId)
            && reservation.kind() == org.sectorbourse.contracts.order.ReservationKind.CLOSE_LONG
            && reservation.state() == org.sectorbourse.contracts.order.ReservationState.HELD) {
          total = Math.addExact(total, reservation.reservedQuantity().units());
        }
      }
      return total;
    }

    /** 返回下一个订单号而不前进。 */
    long peekOrderNumber(String accountId) {
      return current(nextOrderNumbers.get(accountId));
    }

    /** 返回下一个帐户序列而不前进。 */
    long peekSequence(String accountId) {
      return current(nextSequences.get(accountId));
    }

    /** 返回下一个全局序列而不前进。 */
    long peekGlobalSequence() {
      return nextGlobalSequence;
    }

    /** 一次订单返回一份副本。 */
    State withOrder(OrderV2 order) {
      Map<String, OrderV2> next = new TreeMap<String, OrderV2>(orders);
      next.put(orderKey(order.accountId(), order.orderId()), order);
      return copy(
          next,
          reservations,
          events,
          submissions,
          fills,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回一份带有预订的副本。 */
    State withReservation(ReservationV1 reservation) {
      Map<String, ReservationV1> next = new TreeMap<String, ReservationV1>(reservations);
      next.put(reservation.reservationId(), reservation);
      return copy(
          orders,
          next,
          events,
          submissions,
          fills,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回带有可选预订更新的副本。 */
    State withReservationIfPresent(ReservationV1 reservation) {
      return reservation == null ? this : withReservation(reservation);
    }

    /** 返回带有一个附加事件的副本。 */
    State withEvent(String accountId, OrderEventV1 event) {
      Map<String, List<OrderEventV1>> next = new TreeMap<String, List<OrderEventV1>>(events);
      String key = orderKey(accountId, event.orderId());
      List<OrderEventV1> history = new ArrayList<OrderEventV1>(events(accountId, event.orderId()));
      history.add(event);
      next.put(key, history);
      return copy(
          orders,
          reservations,
          next,
          submissions,
          fills,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回带有一个提交索引条目的副本。 */
    State withSubmission(OrderSubmissionCommandV1 command, OrderV2 order) {
      Map<String, StoredSubmission> next = new TreeMap<String, StoredSubmission>(submissions);
      next.put(
          command.accountId() + "\u0000" + command.idempotencyKey(),
          new StoredSubmission(command, order.accountId(), order.orderId()));
      return copy(
          orders,
          reservations,
          events,
          next,
          fills,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回带有一个提交的填充命令的副本。 */
    State withFill(StoredFill evidence) {
      Map<String, StoredFill> next = new TreeMap<String, StoredFill>(fills);
      next.put(
          evidence.command().accountId()
              + "\u0000"
              + evidence.command().transactionIdempotencyKey(),
          evidence);
      return copy(
          orders,
          reservations,
          events,
          submissions,
          next,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回带有一个观察重复数据删除键的副本。 */
    State withObservationKey(String key) {
      Set<String> next = new TreeSet<String>(observationKeys);
      next.add(key);
      return copy(
          orders,
          reservations,
          events,
          submissions,
          fills,
          next,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回观察键是否已提交。 */
    boolean hasObservationKey(String key) {
      return observationKeys.contains(key);
    }

    /** 返回带有一组分配的提交计数器的副本。 */
    State withAllocatedSubmissionCounters(
        String accountId, long nextOrderNumber, long nextAccountSequence, long nextGlobal) {
      Map<String, Long> nextOrders = new TreeMap<String, Long>(nextOrderNumbers);
      Map<String, Long> nextSeqs = new TreeMap<String, Long>(nextSequences);
      nextOrders.put(accountId, Long.valueOf(nextOrderNumber));
      nextSeqs.put(accountId, Long.valueOf(nextAccountSequence));
      return copy(
          orders,
          reservations,
          events,
          submissions,
          fills,
          observationKeys,
          nextOrders,
          nextSeqs,
          nextGlobal);
    }

    /** 返回带有统一命令序列一次的副本。 */
    State withAdvancedGlobalSequence(long nextGlobal) {
      return copy(
          orders,
          reservations,
          events,
          submissions,
          fills,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobal);
    }

    /** 创建一个复制状态。 */
    private static State copy(
        Map<String, OrderV2> orders,
        Map<String, ReservationV1> reservations,
        Map<String, List<OrderEventV1>> events,
        Map<String, StoredSubmission> submissions,
        Map<String, StoredFill> fills,
        Set<String> observationKeys,
        Map<String, Long> nextOrderNumbers,
        Map<String, Long> nextSequences,
        long nextGlobalSequence) {
      return new State(
          orders,
          reservations,
          events,
          submissions,
          fills,
          observationKeys,
          nextOrderNumbers,
          nextSequences,
          nextGlobalSequence);
    }

    /** 返回一个当前计数器。 */
    private static long current(Long value) {
      return value == null ? 1L : value.longValue();
    }
  }

  /** 一种不可变的提交幂等性条目。 */
  static final class StoredSubmission {
    /** 充分的客户意图。 */
    private final OrderSubmissionCommandV1 command;

    /** 现有订单帐户。 */
    private final String accountId;

    /** 现有订单标识。 */
    private final String orderId;

    /** 创建一个提交条目。 */
    private StoredSubmission(OrderSubmissionCommandV1 command, String accountId, String orderId) {
      this.command = command;
      this.accountId = accountId;
      this.orderId = orderId;
    }

    /** 比较客户意图。 */
    boolean matches(OrderSubmissionCommandV1 candidate) {
      return command.equals(candidate);
    }

    /** 返回现有订单帐户。 */
    String accountId() {
      return accountId;
    }

    /** 返回现有订单标识。 */
    String orderId() {
      return orderId;
    }
  }

  /** 保留一份不可变的提交填充证明，用于确定性重播验证。 */
  static final class StoredFill {
    /** 确切接受的填充命令。 */
    private final CashFillExecutionCommandV1 command;

    /** 当应用程序提供时，产生此填充的确切公共刻度请求。 */
    private final CashTradingTickCommandV1 tickCommand;

    /** 准确承诺的结算交易。 */
    private final LedgerTransaction transaction;

    /** 结果订单版本。 */
    private final long resultingOrderVersion;

    /** 结果订单状态。 */
    private final OrderStatus resultingOrderStatus;

    /** 批量生产的存储版本由填充。 */
    private final long resultingLotVersion;

    /** 准确的填充后批次清单。 */
    private final List<PositionLotV1> resultingLots;

    /** 创建一份完整的填充校样。 */
    StoredFill(
        CashFillExecutionCommandV1 command,
        CashTradingTickCommandV1 tickCommand,
        LedgerTransaction transaction,
        long resultingOrderVersion,
        OrderStatus resultingOrderStatus,
        long resultingLotVersion,
        List<PositionLotV1> resultingLots) {
      this.command = command;
      this.tickCommand = tickCommand;
      this.transaction = transaction;
      this.resultingOrderVersion = resultingOrderVersion;
      this.resultingOrderStatus = resultingOrderStatus;
      this.resultingLotVersion = resultingLotVersion;
      this.resultingLots =
          Collections.unmodifiableList(new ArrayList<PositionLotV1>(resultingLots));
    }

    /** 返回确切接受的命令。 */
    CashFillExecutionCommandV1 command() {
      return command;
    }

    /** 返回确切的保留公共刻度请求（如果存在）。 */
    CashTradingTickCommandV1 tickCommand() {
      return tickCommand;
    }

    /** 返回一个候选命令是否是准确的原始有效负载。 */
    boolean matches(CashFillExecutionCommandV1 candidate) {
      return command.equals(candidate);
    }

    /** 返回准确的结算交易。 */
    LedgerTransaction transaction() {
      return transaction;
    }

    /** 返回生成的订单版本。 */
    long resultingOrderVersion() {
      return resultingOrderVersion;
    }

    /** 返回结果订单状态。 */
    OrderStatus resultingOrderStatus() {
      return resultingOrderStatus;
    }

    /** 返回由填充生成的批次存储版本。 */
    long resultingLotVersion() {
      return resultingLotVersion;
    }

    /** 返回精确的不可变后填充批次。 */
    List<PositionLotV1> resultingLots() {
      return resultingLots;
    }
  }

  /** 可串行化的枚举确定性顺序比较器。 */
  private enum OrderComparator implements Comparator<OrderV2> {
    /** 共享比较器实例。 */
    INSTANCE;

    /** {@inheritDoc} */
    @Override
    public int compare(OrderV2 left, OrderV2 right) {
      int comparison = Long.compare(left.sequenceNo(), right.sequenceNo());
      return comparison != 0 ? comparison : left.orderId().compareTo(right.orderId());
    }
  }
}
