// 已提交现金订单所有者的不可变完整快照，含订单、预留、事件桶、提交与成交证据、观察去重键及各账户计数器。
// 构造时对全部列表按账户/订单/幂等键规范排序并深拷贝为不可变集合，计数器必须为正、全局序列必须非负。
// stateHash 在构造时用固定域字符串对全部持久化字段计算 SHA-256，作为快照一致性的规范摘要。
// 发布候选对所有者保持私有，恢复时以该快照重建订单所有者状态。

package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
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
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationV1;

/**
 * 不可变的完整已提交现金订单所有者快照。
 *
 * <p>该快照包含每个已提交订单索引、预留、事件历史、提交 证据、成交证据、观察键以及序列高水位标记。发布候选 仍对所有者保持私有。
 */
public final class RuntimeCashOrderSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_CASH_ORDER_SNAPSHOT_V1";

  private final List<OrderV2> orders;
  private final List<ReservationV1> reservations;
  private final List<OrderEventBucketV1> eventBuckets;
  private final List<RuntimeOrderSubmissionEvidenceV1> submissions;
  private final List<RuntimeOrderFillEvidenceV1> fills;
  private final Set<String> observationKeys;
  private final Map<String, Long> nextOrderNumbers;
  private final Map<String, Long> nextSequences;
  private final long nextGlobalSequence;
  private final String stateHash;

  /**
   * 创建一个完整的不可变订单所有者快照。
   *
   * @param orders 所有已提交订单
   * @param reservations 所有已提交预留
   * @param eventBuckets 只追加事件历史
   * @param submissions 提交幂等性证据
   * @param fills 已提交成交证据
   * @param observationKeys 观察去重键
   * @param nextOrderNumbers 每个账户的下一个订单号
   * @param nextSequences 每个账户的下一个命令序列
   * @param nextGlobalSequence 下一个全局命令序列
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果标识符、计数器或排序输入无效
   */
  public RuntimeCashOrderSnapshotV1(
      List<OrderV2> orders,
      List<ReservationV1> reservations,
      List<OrderEventBucketV1> eventBuckets,
      List<RuntimeOrderSubmissionEvidenceV1> submissions,
      List<RuntimeOrderFillEvidenceV1> fills,
      Set<String> observationKeys,
      Map<String, Long> nextOrderNumbers,
      Map<String, Long> nextSequences,
      long nextGlobalSequence) {
    this.orders = sortedOrders(orders);
    this.reservations = sortedReservations(reservations);
    this.eventBuckets = sortedEventBuckets(eventBuckets);
    this.submissions = sortedSubmissions(submissions);
    this.fills = sortedFills(fills);
    this.observationKeys =
        Collections.unmodifiableSet(
            new TreeSet<String>(Objects.requireNonNull(observationKeys, "observationKeys")));
    this.nextOrderNumbers = copyCounters(nextOrderNumbers, "nextOrderNumbers");
    this.nextSequences = copyCounters(nextSequences, "nextSequences");
    if (nextGlobalSequence < 0L) {
      throw new IllegalArgumentException("nextGlobalSequence must be non-negative");
    }
    this.nextGlobalSequence = nextGlobalSequence;
    this.stateHash = computeHash(this);
  }

  /**
   * 按规范的账户/订单顺序返回所有已提交订单。
   *
   * @return 不可变订单列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and OrderV2 is deeply immutable.")
  public List<OrderV2> orders() {
    return orders;
  }

  /**
   * 按规范的标识顺序返回所有已提交预留。
   *
   * @return 不可变预留列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and ReservationV1 is deeply immutable.")
  public List<ReservationV1> reservations() {
    return reservations;
  }

  /**
   * 按规范的账户/订单顺序返回所有只追加事件历史。
   *
   * @return 不可变事件桶列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list and nested event values are immutable.")
  public List<OrderEventBucketV1> eventBuckets() {
    return eventBuckets;
  }

  /**
   * 按规范的账户/键顺序返回所有提交证据。
   *
   * @return 不可变提交证据列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list and nested submission values are immutable.")
  public List<RuntimeOrderSubmissionEvidenceV1> submissions() {
    return submissions;
  }

  /**
   * 按规范的账户/键顺序返回所有成交证据。
   *
   * @return 不可变成交证据列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list and nested fill evidence are immutable.")
  public List<RuntimeOrderFillEvidenceV1> fills() {
    return fills;
  }

  /**
   * 返回所有已提交的观察去重键。
   *
   * @return 不可变有序键集合
   */
  public Set<String> observationKeys() {
    return observationKeys;
  }

  /**
   * 返回所有每个账户的下一个订单号。
   *
   * @return 不可变有序计数器映射
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The map is unmodifiable and values are immutable wrappers.")
  public Map<String, Long> nextOrderNumbers() {
    return nextOrderNumbers;
  }

  /**
   * 返回所有每个账户的下一个命令序列。
   *
   * @return 不可变有序计数器映射
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The map is unmodifiable and values are immutable wrappers.")
  public Map<String, Long> nextSequences() {
    return nextSequences;
  }

  /**
   * 返回下一个进程全局命令序列。
   *
   * @return 非负序列
   */
  public long nextGlobalSequence() {
    return nextGlobalSequence;
  }

  /**
   * 返回对所有持久化字段的规范摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeCashOrderSnapshotV1)) {
      return false;
    }
    RuntimeCashOrderSnapshotV1 that = (RuntimeCashOrderSnapshotV1) other;
    return nextGlobalSequence == that.nextGlobalSequence
        && orders.equals(that.orders)
        && reservations.equals(that.reservations)
        && eventBuckets.equals(that.eventBuckets)
        && submissions.equals(that.submissions)
        && fills.equals(that.fills)
        && observationKeys.equals(that.observationKeys)
        && nextOrderNumbers.equals(that.nextOrderNumbers)
        && nextSequences.equals(that.nextSequences)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        orders,
        reservations,
        eventBuckets,
        submissions,
        fills,
        observationKeys,
        nextOrderNumbers,
        nextSequences,
        nextGlobalSequence,
        stateHash);
  }

  private static List<OrderV2> sortedOrders(List<OrderV2> values) {
    Objects.requireNonNull(values, "orders");
    List<OrderV2> copied = new ArrayList<OrderV2>(values);
    for (OrderV2 order : copied) {
      Objects.requireNonNull(order, "order");
    }
    Collections.sort(
        copied,
        new Comparator<OrderV2>() {
          @Override
          public int compare(OrderV2 first, OrderV2 second) {
            int byAccount = first.accountId().compareTo(second.accountId());
            return byAccount != 0 ? byAccount : first.orderId().compareTo(second.orderId());
          }
        });
    return Collections.unmodifiableList(copied);
  }

  private static List<ReservationV1> sortedReservations(List<ReservationV1> values) {
    Objects.requireNonNull(values, "reservations");
    List<ReservationV1> copied = new ArrayList<ReservationV1>(values);
    for (ReservationV1 reservation : copied) {
      Objects.requireNonNull(reservation, "reservation");
    }
    Collections.sort(
        copied,
        new Comparator<ReservationV1>() {
          @Override
          public int compare(ReservationV1 first, ReservationV1 second) {
            return first.reservationId().compareTo(second.reservationId());
          }
        });
    return Collections.unmodifiableList(copied);
  }

  private static List<OrderEventBucketV1> sortedEventBuckets(List<OrderEventBucketV1> values) {
    Objects.requireNonNull(values, "eventBuckets");
    List<OrderEventBucketV1> copied = new ArrayList<OrderEventBucketV1>(values);
    for (OrderEventBucketV1 bucket : copied) {
      Objects.requireNonNull(bucket, "eventBucket");
    }
    Collections.sort(
        copied,
        new Comparator<OrderEventBucketV1>() {
          @Override
          public int compare(OrderEventBucketV1 first, OrderEventBucketV1 second) {
            int byAccount = first.accountId().compareTo(second.accountId());
            return byAccount != 0 ? byAccount : first.orderId().compareTo(second.orderId());
          }
        });
    return Collections.unmodifiableList(copied);
  }

  private static List<RuntimeOrderSubmissionEvidenceV1> sortedSubmissions(
      List<RuntimeOrderSubmissionEvidenceV1> values) {
    Objects.requireNonNull(values, "submissions");
    List<RuntimeOrderSubmissionEvidenceV1> copied =
        new ArrayList<RuntimeOrderSubmissionEvidenceV1>(values);
    for (RuntimeOrderSubmissionEvidenceV1 evidence : copied) {
      Objects.requireNonNull(evidence, "submissionEvidence");
    }
    Collections.sort(
        copied,
        new Comparator<RuntimeOrderSubmissionEvidenceV1>() {
          @Override
          public int compare(
              RuntimeOrderSubmissionEvidenceV1 first, RuntimeOrderSubmissionEvidenceV1 second) {
            int byAccount = first.accountId().compareTo(second.accountId());
            return byAccount != 0
                ? byAccount
                : first.command().idempotencyKey().compareTo(second.command().idempotencyKey());
          }
        });
    return Collections.unmodifiableList(copied);
  }

  private static List<RuntimeOrderFillEvidenceV1> sortedFills(
      List<RuntimeOrderFillEvidenceV1> values) {
    Objects.requireNonNull(values, "fills");
    List<RuntimeOrderFillEvidenceV1> copied = new ArrayList<RuntimeOrderFillEvidenceV1>(values);
    for (RuntimeOrderFillEvidenceV1 evidence : copied) {
      Objects.requireNonNull(evidence, "fillEvidence");
    }
    Collections.sort(
        copied,
        new Comparator<RuntimeOrderFillEvidenceV1>() {
          @Override
          public int compare(RuntimeOrderFillEvidenceV1 first, RuntimeOrderFillEvidenceV1 second) {
            int byAccount = first.command().accountId().compareTo(second.command().accountId());
            return byAccount != 0
                ? byAccount
                : first
                    .command()
                    .transactionIdempotencyKey()
                    .compareTo(second.command().transactionIdempotencyKey());
          }
        });
    return Collections.unmodifiableList(copied);
  }

  private static Map<String, Long> copyCounters(Map<String, Long> values, String label) {
    Objects.requireNonNull(values, label);
    Map<String, Long> copied = new TreeMap<String, Long>();
    for (Map.Entry<String, Long> entry : values.entrySet()) {
      String accountId = RuntimeSnapshotText.requireIdentifier(entry.getKey(), "accountId", 64);
      if (entry.getValue() == null || entry.getValue().longValue() < 1L) {
        throw new IllegalArgumentException(label + " contains an invalid counter");
      }
      copied.put(accountId, entry.getValue());
    }
    return Collections.unmodifiableMap(copied);
  }

  private static String computeHash(RuntimeCashOrderSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    boolean hasLeverage =
        snapshot.reservations.stream().anyMatch(value -> !usesLegacyDefaultLeverage(value));
    fields.add(Integer.toString(snapshot.orders.size()));
    for (OrderV2 order : snapshot.orders) {
      appendOrder(fields, order);
    }
    fields.add(Integer.toString(snapshot.reservations.size()));
    for (ReservationV1 reservation : snapshot.reservations) {
      appendReservation(fields, reservation, hasLeverage);
    }
    fields.add(Integer.toString(snapshot.eventBuckets.size()));
    for (OrderEventBucketV1 bucket : snapshot.eventBuckets) {
      fields.add(bucket.accountId());
      fields.add(bucket.orderId());
      fields.add(Integer.toString(bucket.events().size()));
      for (OrderEventV1 event : bucket.events()) {
        appendEvent(fields, event);
      }
    }
    fields.add(Integer.toString(snapshot.submissions.size()));
    for (RuntimeOrderSubmissionEvidenceV1 evidence : snapshot.submissions) {
      fields.add(evidence.accountId());
      fields.add(evidence.orderId());
      appendSubmissionCommand(fields, evidence.command(), hasLeverage);
    }
    fields.add(Integer.toString(snapshot.fills.size()));
    for (RuntimeOrderFillEvidenceV1 evidence : snapshot.fills) {
      appendFillCommand(fields, evidence.command());
      if (evidence.tickCommand().isPresent()) {
        fields.add("1");
        appendTickCommand(fields, evidence.tickCommand().get());
      } else {
        fields.add("0");
      }
      appendLedgerTransaction(fields, evidence.transaction());
      fields.add(Long.toString(evidence.resultingOrderVersion()));
      fields.add(evidence.resultingOrderStatus().name());
      fields.add(Long.toString(evidence.resultingLotVersion()));
      fields.add(Integer.toString(evidence.resultingLots().size()));
      for (PositionLotV1 lot : evidence.resultingLots()) {
        appendPositionLot(fields, lot);
      }
    }
    fields.add(Integer.toString(snapshot.observationKeys.size()));
    fields.addAll(snapshot.observationKeys);
    appendCounters(fields, snapshot.nextOrderNumbers);
    appendCounters(fields, snapshot.nextSequences);
    fields.add(Long.toString(snapshot.nextGlobalSequence));
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static void appendOrder(List<String> fields, OrderV2 order) {
    fields.add(order.accountId());
    fields.add(order.generationId().value());
    fields.add(order.orderId());
    fields.add(order.instrumentId());
    fields.add(order.orderType().name());
    fields.add(order.side().name());
    fields.add(Long.toString(order.requestedQuantity().units()));
    fields.add(Long.toString(order.remainingQuantity().units()));
    appendOptionalLong(
        fields,
        order.limitPrice().isPresent() ? Long.valueOf(order.limitPrice().get().raw()) : null);
    appendOptionalLong(
        fields,
        order.triggerPrice().isPresent() ? Long.valueOf(order.triggerPrice().get().raw()) : null);
    appendOptionalLong(
        fields,
        order.protectionBps().isPresent()
            ? Long.valueOf(order.protectionBps().get().minorUnits())
            : null);
    fields.add(order.timeInForce().name());
    fields.add(order.status().name());
    appendOptionalString(fields, order.reservationId().orElse(null));
    fields.add(order.fillPolicy().name());
    fields.add(Long.toString(order.version()));
    fields.add(order.idempotencyKey());
    fields.add(Long.toString(order.createdMoment()));
    fields.add(Long.toString(order.sequenceNo()));
    fields.add(Long.toString(order.globalSequenceNo()));
    appendOptionalEnum(fields, order.reasonCode().orElse(null));
  }

  private static void appendReservation(
      List<String> fields, ReservationV1 reservation, boolean hasLeverage) {
    fields.add(reservation.reservationId());
    fields.add(reservation.accountId());
    fields.add(reservation.generationId().value());
    fields.add(reservation.orderId());
    fields.add(reservation.instrumentId());
    fields.add(reservation.kind().name());
    fields.add(Long.toString(reservation.reservedQuantity().units()));
    fields.add(Long.toString(reservation.referencePrice().raw()));
    fields.add(Long.toString(reservation.marginAmount().minorUnits()));
    fields.add(Long.toString(reservation.feeBuffer().minorUnits()));
    fields.add(Long.toString(reservation.impactBuffer().minorUnits()));
    fields.add(Long.toString(reservation.cashBuffer().minorUnits()));
    if (hasLeverage) {
      fields.add(Integer.toString(reservation.marginLeverage().halfUnits()));
    }
    fields.add(reservation.riskPolicyId());
    fields.add(reservation.riskPolicyHash());
    fields.add(Long.toString(reservation.reservationVersion()));
    fields.add(Long.toString(reservation.createdMoment()));
    fields.add(reservation.state().name());
  }

  private static void appendEvent(List<String> fields, OrderEventV1 event) {
    fields.add(event.eventId());
    fields.add(event.orderId());
    fields.add(Long.toString(event.eventSequence()));
    appendOptionalEnum(fields, event.fromStatus().orElse(null));
    fields.add(event.toStatus().name());
    fields.add(Long.toString(event.tick()));
    appendOptionalString(fields, event.attemptId().orElse(null));
    fields.add(Long.toString(event.reservationDelta().minorUnits()));
    appendOptionalString(fields, event.tradeId().orElse(null));
    appendOptionalEnum(fields, event.reasonCode().orElse(null));
    fields.add(event.correlationId());
    appendOptionalString(fields, event.snapshotHash().orElse(null));
  }

  private static void appendSubmissionCommand(
      List<String> fields, OrderSubmissionCommandV1 command, boolean hasLeverage) {
    fields.add(command.accountId());
    fields.add(command.instrumentId());
    fields.add(command.orderType().name());
    fields.add(command.side().name());
    fields.add(Long.toString(command.requestedQuantity().units()));
    appendOptionalLong(
        fields,
        command.limitPrice().isPresent() ? Long.valueOf(command.limitPrice().get().raw()) : null);
    appendOptionalLong(
        fields,
        command.triggerPrice().isPresent()
            ? Long.valueOf(command.triggerPrice().get().raw())
            : null);
    appendOptionalLong(
        fields,
        command.protectionBps().isPresent()
            ? Long.valueOf(command.protectionBps().get().minorUnits())
            : null);
    fields.add(command.timeInForce().name());
    fields.add(command.generationId().value());
    fields.add(command.idempotencyKey());
    fields.add(Long.toString(command.createdMoment()));
    fields.add(Long.toString(command.globalSequenceNo()));
    if (hasLeverage) {
      fields.add(Integer.toString(command.marginLeverage().halfUnits()));
    }
  }

  private static boolean usesLegacyDefaultLeverage(ReservationV1 reservation) {
    MarginLeverageV1 expected =
        reservation.kind() == org.sectorbourse.contracts.order.ReservationKind.OPEN_MARGIN_LONG
                || reservation.kind() == org.sectorbourse.contracts.order.ReservationKind.OPEN_SHORT
            ? MarginLeverageV1.defaults()
            : MarginLeverageV1.cash();
    return reservation.marginLeverage().equals(expected);
  }

  private static void appendFillCommand(List<String> fields, CashFillExecutionCommandV1 command) {
    fields.add(command.accountId());
    fields.add(command.orderId());
    fields.add(Long.toString(command.expectedOrderVersion()));
    fields.add(command.generationId().value());
    fields.add(Long.toString(command.expectedLedgerVersion()));
    appendFillProposal(fields, command.proposal());
    fields.add(Long.toString(command.transactionTick()));
    fields.add(command.transactionId());
    fields.add(command.transactionIdempotencyKey());
    fields.add(command.fillId());
    fields.add(command.riskPolicyId());
    fields.add(command.riskPolicyHash());
    fields.add(command.executionSnapshotHash());
    fields.add(command.expireRemainder() ? "1" : "0");
    if (command.remainderInstruction().isPresent()) {
      fields.add("1");
      appendRemainderInstruction(fields, command.remainderInstruction().get());
    } else {
      fields.add("0");
    }
    fields.add(Long.toString(command.globalSequenceNo()));
  }

  private static void appendFillProposal(List<String> fields, FillProposalV1 proposal) {
    fields.add(proposal.proposalId());
    fields.add(proposal.intentId());
    fields.add(proposal.generationId().value());
    fields.add(Long.toString(proposal.tick()));
    fields.add(Long.toString(proposal.executableQuantity().units()));
    fields.add(Long.toString(proposal.referencePrice().raw()));
    fields.add(Long.toString(proposal.fillPrice().raw()));
    fields.add(Long.toString(proposal.temporaryImpactBps().minorUnits()));
    fields.add(Long.toString(proposal.requestedPermanentImpactBps().minorUnits()));
    fields.add(Long.toString(proposal.realizedPermanentImpactBps().minorUnits()));
    appendOptionalString(fields, proposal.remainderInstructionId().orElse(null));
    fields.add(proposal.participantLiquidityInputHash());
    fields.add(proposal.marketBaseSnapshotHash());
  }

  private static void appendRemainderInstruction(
      List<String> fields, RemainderInstructionV1 instruction) {
    fields.add(instruction.remainderInstructionId());
    fields.add(instruction.intentId());
    fields.add(Long.toString(instruction.remainingQuantity().units()));
    fields.add(instruction.action().name());
    fields.add(instruction.reasonCode().name());
  }

  private static void appendTickCommand(List<String> fields, CashTradingTickCommandV1 command) {
    fields.add(command.accountId());
    fields.add(command.orderId());
    fields.add(Long.toString(command.expectedOrderVersion()));
    fields.add(command.generationId().value());
    fields.add(Long.toString(command.expectedLedgerVersion()));
    fields.add(Long.toString(command.dayId()));
    fields.add(Long.toString(command.tick()));
    fields.add(command.dayTickFence().name());
    fields.add(Long.toString(command.tickBudgetRemaining().units()));
    fields.add(Long.toString(command.dayBudgetRemaining().units()));
    fields.add(Long.toString(command.lotSize().units()));
    fields.add(command.participantLiquidityInputHash());
    fields.add(command.marketBaseSnapshotHash());
    fields.add(command.transactionId());
    fields.add(command.transactionIdempotencyKey());
    fields.add(command.fillId());
    fields.add(Long.toString(command.globalSequenceNo()));
  }

  private static void appendLedgerTransaction(List<String> fields, LedgerTransaction transaction) {
    fields.add(transaction.transactionId());
    fields.add(transaction.accountId());
    fields.add(transaction.idempotencyKey());
    fields.add(Long.toString(transaction.tick()));
    fields.add(transaction.kind().name());
    fields.add(transaction.status().name());
    appendOptionalString(fields, transaction.sourceEventId().orElse(null));
    appendOptionalString(fields, transaction.sourceBusinessKey().orElse(null));
    appendOptionalString(fields, transaction.terminationBatchIdentityHash().orElse(null));
    appendOptionalInteger(
        fields,
        transaction.settlementCashflowVersion().isPresent()
            ? Integer.valueOf(transaction.settlementCashflowVersion().getAsInt())
            : null);
    fields.add(Integer.toString(transaction.postings().size()));
    for (LedgerPosting posting : transaction.postings()) {
      appendLedgerPosting(fields, posting);
    }
  }

  private static void appendLedgerPosting(List<String> fields, LedgerPosting posting) {
    fields.add(posting.accountCode().name());
    fields.add(Long.toString(posting.debit().minorUnits()));
    fields.add(Long.toString(posting.credit().minorUnits()));
    appendOptionalString(fields, posting.instrumentId().orElse(null));
    appendOptionalLong(
        fields,
        posting.quantity().isPresent() ? Long.valueOf(posting.quantity().getAsLong()) : null);
    appendOptionalString(fields, posting.terminationBatchIdentityHash().orElse(null));
    appendOptionalInteger(
        fields,
        posting.settlementCashflowVersion().isPresent()
            ? Integer.valueOf(posting.settlementCashflowVersion().getAsInt())
            : null);
    appendOptionalString(fields, posting.memoKey().orElse(null));
  }

  private static void appendPositionLot(List<String> fields, PositionLotV1 lot) {
    fields.add(lot.lotId());
    fields.add(lot.instrumentId());
    fields.add(Long.toString(lot.signedQuantity()));
    fields.add(Long.toString(lot.openedTick()));
    fields.add(Long.toString(lot.costPerUnit().minorUnits()));
    fields.add(lot.sourceFillId());
  }

  private static void appendOptionalString(List<String> fields, String value) {
    fields.add(value == null ? "0" : "1");
    if (value != null) {
      fields.add(value);
    }
  }

  private static void appendOptionalLong(List<String> fields, Long value) {
    fields.add(value == null ? "0" : "1");
    if (value != null) {
      fields.add(Long.toString(value.longValue()));
    }
  }

  private static void appendOptionalInteger(List<String> fields, Integer value) {
    fields.add(value == null ? "0" : "1");
    if (value != null) {
      fields.add(Integer.toString(value.intValue()));
    }
  }

  private static void appendOptionalEnum(List<String> fields, Enum<?> value) {
    fields.add(value == null ? "0" : "1");
    if (value != null) {
      fields.add(value.name());
    }
  }

  private static void appendCounters(List<String> fields, Map<String, Long> counters) {
    fields.add(Integer.toString(counters.size()));
    for (Map.Entry<String, Long> entry : counters.entrySet()) {
      fields.add(entry.getKey());
      fields.add(Long.toString(entry.getValue().longValue()));
    }
  }

  /** 针对单个账户订单的不可变只追加事件历史。 */
  public static final class OrderEventBucketV1 {
    private final String accountId;
    private final String orderId;
    private final List<OrderEventV1> events;

    /**
     * 创建一个不可变事件桶。
     *
     * @param accountId 所属账户标识
     * @param orderId 所属订单标识
     * @param events 只追加事件历史
     * @throws NullPointerException 如果必需参数或事件为 {@code null}
     * @throws IllegalArgumentException 如果桶标识无效或不匹配
     */
    public OrderEventBucketV1(String accountId, String orderId, List<OrderEventV1> events) {
      this.accountId = RuntimeSnapshotText.requireIdentifier(accountId, "accountId", 64);
      this.orderId = RuntimeSnapshotText.requireIdentifier(orderId, "orderId", 128);
      Objects.requireNonNull(events, "events");
      this.events = Collections.unmodifiableList(new ArrayList<OrderEventV1>(events));
      for (OrderEventV1 event : this.events) {
        Objects.requireNonNull(event, "event");
        if (!orderId.equals(event.orderId())) {
          throw new IllegalArgumentException("event bucket order identity mismatch");
        }
      }
    }

    /**
     * 返回所属账户标识。
     *
     * @return 可见 ASCII 账户标识
     */
    public String accountId() {
      return accountId;
    }

    /**
     * 返回所属订单标识。
     *
     * @return 可见 ASCII 订单标识
     */
    public String orderId() {
      return orderId;
    }

    /**
     * 返回不可变的只追加事件历史。
     *
     * @return 不可变事件列表
     */
    public List<OrderEventV1> events() {
      return events;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof OrderEventBucketV1)) {
        return false;
      }
      OrderEventBucketV1 that = (OrderEventBucketV1) other;
      return accountId.equals(that.accountId)
          && orderId.equals(that.orderId)
          && events.equals(that.events);
    }

    @Override
    public int hashCode() {
      return Objects.hash(accountId, orderId, events);
    }
  }
}
