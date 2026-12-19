/*
 * 职责：编解码现金订单 owner 的完整 runtime 快照。
 * 边界：订单、预占和事件必须同代闭合；未知字段、非法枚举和哈希不一致均 fail closed。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.ExecutionProjectionReasonCode;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.RemainderAction;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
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

/** 完整现金订单 owner 快照的严格 canonical JSON codec。 */
public final class RuntimeOrderSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION_V1 = 1;
  private static final int CANONICAL_ENCODING_VERSION_V2 = 2;
  private static final int CANONICAL_ENCODING_VERSION_V4 = 4;
  private static final int CANONICAL_ENCODING_VERSION_V5 = 5;
  private static final int CANONICAL_ENCODING_VERSION_V6 = 6;
  private static final int MAX_CANONICAL_CHARS = 48 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "orders",
          "reservations",
          "events",
          "submissions",
          "fills",
          "observation_keys",
          "next_order_numbers",
          "next_sequences",
          "next_global_sequence",
          "state_hash");
  private static final Set<String> ORDER_KEYS =
      CanonicalSnapshotJson.keys(
          "account_id",
          "generation_id",
          "order_id",
          "instrument_id",
          "order_type",
          "side",
          "requested_quantity_units",
          "remaining_quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "status",
          "reservation_id",
          "fill_policy",
          "version",
          "idempotency_key",
          "created_moment",
          "sequence_no",
          "global_sequence_no",
          "reason_code");
  private static final Set<String> RESERVATION_KEYS =
      CanonicalSnapshotJson.keys(
          "reservation_id",
          "account_id",
          "generation_id",
          "order_id",
          "instrument_id",
          "kind",
          "reserved_quantity_units",
          "reference_price_raw",
          "margin_amount_minor_units",
          "fee_buffer_minor_units",
          "impact_buffer_minor_units",
          "cash_buffer_minor_units",
          "risk_policy_id",
          "risk_policy_hash",
          "reservation_version",
          "created_moment",
          "state");
  private static final Set<String> RESERVATION_KEYS_V4 =
      CanonicalSnapshotJson.keys(
          "reservation_id",
          "account_id",
          "generation_id",
          "order_id",
          "instrument_id",
          "kind",
          "reserved_quantity_units",
          "reference_price_raw",
          "margin_amount_minor_units",
          "fee_buffer_minor_units",
          "impact_buffer_minor_units",
          "cash_buffer_minor_units",
          "margin_leverage_half_units",
          "risk_policy_id",
          "risk_policy_hash",
          "reservation_version",
          "created_moment",
          "state");
  private static final Set<String> EVENT_BUCKET_KEYS =
      CanonicalSnapshotJson.keys("account_id", "order_id", "events");
  private static final Set<String> EVENT_KEYS =
      CanonicalSnapshotJson.keys(
          "event_id",
          "order_id",
          "event_sequence",
          "from_status",
          "to_status",
          "tick",
          "attempt_id",
          "reservation_delta_minor_units",
          "trade_id",
          "reason_code",
          "correlation_id",
          "snapshot_hash");
  private static final Set<String> SUBMISSION_KEYS =
      CanonicalSnapshotJson.keys("account_id", "order_id", "command");
  private static final Set<String> SUBMISSION_COMMAND_KEYS =
      CanonicalSnapshotJson.keys(
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "requested_quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "generation_id",
          "idempotency_key",
          "created_moment",
          "global_sequence_no");
  private static final Set<String> SUBMISSION_COMMAND_KEYS_V4 =
      CanonicalSnapshotJson.keys(
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "requested_quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "generation_id",
          "idempotency_key",
          "created_moment",
          "global_sequence_no",
          "margin_leverage_half_units");
  private static final Set<String> SUBMISSION_COMMAND_KEYS_V6 =
      CanonicalSnapshotJson.keys(
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "requested_quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "generation_id",
          "idempotency_key",
          "created_moment",
          "global_sequence_no",
          "margin_leverage_half_units",
          "fill_policy");
  private static final Set<String> FILL_EVIDENCE_KEYS =
      CanonicalSnapshotJson.keys(
          "command",
          "tick_command",
          "transaction",
          "resulting_order_version",
          "resulting_order_status",
          "resulting_lot_version",
          "resulting_lots");
  private static final Set<String> FILL_EVIDENCE_KEYS_V5 =
      CanonicalSnapshotJson.keys(
          "command",
          "tick_command",
          "transaction_account_id",
          "transaction_id",
          "transaction_hash",
          "resulting_order_version",
          "resulting_order_status",
          "resulting_lot_version",
          "resulting_lots");
  private static final Set<String> FILL_COMMAND_KEYS =
      CanonicalSnapshotJson.keys(
          "account_id",
          "order_id",
          "expected_order_version",
          "generation_id",
          "expected_ledger_version",
          "proposal",
          "transaction_tick",
          "transaction_id",
          "transaction_idempotency_key",
          "fill_id",
          "risk_policy_id",
          "risk_policy_hash",
          "execution_snapshot_hash",
          "expire_remainder",
          "remainder_instruction",
          "global_sequence_no");
  private static final Set<String> PROPOSAL_KEYS =
      CanonicalSnapshotJson.keys(
          "proposal_id",
          "intent_id",
          "generation_id",
          "tick",
          "executable_quantity_units",
          "reference_price_raw",
          "fill_price_raw",
          "temporary_impact_bps",
          "requested_permanent_impact_bps",
          "realized_permanent_impact_bps",
          "remainder_instruction_id",
          "participant_liquidity_input_hash",
          "market_base_snapshot_hash");
  private static final Set<String> REMAINDER_KEYS =
      CanonicalSnapshotJson.keys(
          "remainder_instruction_id",
          "intent_id",
          "remaining_quantity_units",
          "action",
          "reason_code");
  private static final Set<String> TICK_COMMAND_KEYS =
      CanonicalSnapshotJson.keys(
          "account_id",
          "order_id",
          "expected_order_version",
          "generation_id",
          "expected_ledger_version",
          "day_id",
          "tick",
          "day_tick_fence",
          "tick_budget_units",
          "day_budget_units",
          "lot_size_units",
          "participant_liquidity_input_hash",
          "market_base_snapshot_hash",
          "transaction_id",
          "transaction_idempotency_key",
          "fill_id",
          "global_sequence_no");
  private static final Set<String> LOT_KEYS =
      CanonicalSnapshotJson.keys(
          "lot_id",
          "instrument_id",
          "signed_quantity",
          "opened_tick",
          "cost_per_unit_minor_units",
          "source_fill_id");
  private static final Set<String> COUNTER_KEYS = CanonicalSnapshotJson.keys("account_id", "value");

  private RuntimeOrderSnapshotCodec() {}

  /**
   * 编码一份完整现金订单快照。
   *
   * @param snapshot 不可变现金订单快照
   * @return canonical JSON 文本
   */
  public static String encode(RuntimeCashOrderSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    int canonicalVersion = canonicalEncodingVersion(snapshot);
    return encode(snapshot, canonicalVersion, null);
  }

  /** 编码只引用同代账本事务的 v5 订单证据，供 StateStore 跨域 part 使用。 */
  static String encodeReferenced(
      RuntimeCashOrderSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    return encode(snapshot, referencedCanonicalEncodingVersion(snapshot), transactionIndex);
  }

  private static String encode(
      RuntimeCashOrderSnapshotV1 snapshot,
      int canonicalVersion,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    boolean hasLeverage = canonicalVersion >= CANONICAL_ENCODING_VERSION_V4;
    boolean referencedTransactions = canonicalVersion >= CANONICAL_ENCODING_VERSION_V5;
    boolean hasFillPolicy = canonicalVersion >= CANONICAL_ENCODING_VERSION_V6;
    if (referencedTransactions && transactionIndex == null) {
      throw new IllegalArgumentException("v5 order snapshot requires a ledger transaction index");
    }
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(result, "canonical_encoding_version", canonicalVersion, false);
    appendArray(result, "orders", snapshot.orders());
    appendReservations(result, snapshot.reservations(), hasLeverage);
    appendEventBuckets(result, snapshot.eventBuckets());
    appendSubmissions(result, snapshot.submissions(), hasLeverage, hasFillPolicy);
    appendFills(result, snapshot.fills(), transactionIndex, referencedTransactions);
    CanonicalSnapshotJson.appendKey(result, "observation_keys", false);
    result.append('[');
    boolean first = true;
    for (String key : snapshot.observationKeys()) {
      if (!first) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(result, key);
      first = false;
    }
    result.append(']');
    appendCounters(result, "next_order_numbers", snapshot.nextOrderNumbers());
    appendCounters(result, "next_sequences", snapshot.nextSequences());
    CanonicalSnapshotJson.appendLong(
        result, "next_global_sequence", snapshot.nextGlobalSequence(), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical 现金订单快照。
   *
   * @param source 精确 canonical JSON 文本
   * @return 不可变现金订单快照
   * @throws IllegalArgumentException 文档非 canonical 或不一致时抛出
   */
  public static RuntimeCashOrderSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimeCashOrderSnapshotV1 decoded = decodeObject(root, null);
    int canonicalVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (!encode(decoded, canonicalVersion, null).equals(source)) {
      throw new IllegalArgumentException("order snapshot is not canonical");
    }
    return decoded;
  }

  /** 解码一个已解析子对象，用于 root snapshot 组合。 */
  static RuntimeCashOrderSnapshotV1 decodeObject(Map<String, Object> root) {
    return decodeObject(root, null);
  }

  /** 解码订单子对象；v5 引用必须由调用方提供同代账本索引。 */
  static RuntimeCashOrderSnapshotV1 decodeObject(
      Map<String, Object> root, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "order snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V1
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V2
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V4
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V5
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V6) {
      throw new IllegalArgumentException("canonical_encoding_version mismatch");
    }
    boolean hasLeverage = canonicalEncodingVersion >= CANONICAL_ENCODING_VERSION_V4;
    boolean referencedTransactions = canonicalEncodingVersion >= CANONICAL_ENCODING_VERSION_V5;
    boolean hasFillPolicy = canonicalEncodingVersion >= CANONICAL_ENCODING_VERSION_V6;
    if (referencedTransactions && transactionIndex == null) {
      throw new IllegalArgumentException("v5 order snapshot requires a ledger transaction index");
    }
    List<OrderV2> orders = decodeOrders(root.get("orders"));
    List<ReservationV1> reservations = decodeReservations(root.get("reservations"), hasLeverage);
    boolean hasMarginOpen = false;
    for (ReservationV1 reservation : reservations) {
      hasMarginOpen |=
          reservation.kind() == ReservationKind.OPEN_MARGIN_LONG
              || reservation.kind() == ReservationKind.OPEN_SHORT;
    }
    if (canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V1 && hasMarginOpen) {
      throw new IllegalArgumentException(
          "canonical_encoding_version and reservation kinds disagree");
    }
    List<OrderEventBucketV1> eventBuckets = decodeEventBuckets(root.get("events"));
    List<RuntimeOrderSubmissionEvidenceV1> submissions =
        decodeSubmissions(root.get("submissions"), hasLeverage, hasFillPolicy);
    List<RuntimeOrderFillEvidenceV1> fills =
        decodeFills(root.get("fills"), transactionIndex, referencedTransactions);
    Set<String> observationKeys = new TreeSet<String>();
    for (Object value :
        CanonicalSnapshotJson.requireArray(root.get("observation_keys"), "observation_keys")) {
      if (!observationKeys.add(CanonicalSnapshotJson.requireString(value, "observation key"))) {
        throw new IllegalArgumentException("duplicate observation key");
      }
    }
    Map<String, Long> nextOrderNumbers =
        decodeCounters(root.get("next_order_numbers"), "next_order_numbers");
    Map<String, Long> nextSequences = decodeCounters(root.get("next_sequences"), "next_sequences");
    RuntimeCashOrderSnapshotV1 decoded =
        new RuntimeCashOrderSnapshotV1(
            orders,
            reservations,
            eventBuckets,
            submissions,
            fills,
            observationKeys,
            nextOrderNumbers,
            nextSequences,
            CanonicalSnapshotJson.requireLong(
                root.get("next_global_sequence"), "next_global_sequence"));
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("order snapshot hash mismatch");
    }
    return decoded;
  }

  private static int canonicalEncodingVersion(RuntimeCashOrderSnapshotV1 snapshot) {
    if (requiresFillPolicyVersion(snapshot)) {
      return CANONICAL_ENCODING_VERSION_V6;
    }
    for (ReservationV1 reservation : snapshot.reservations()) {
      if (!usesLegacyDefaultLeverage(reservation)) {
        return CANONICAL_ENCODING_VERSION_V4;
      }
    }
    for (ReservationV1 reservation : snapshot.reservations()) {
      if (reservation.kind() == ReservationKind.OPEN_MARGIN_LONG
          || reservation.kind() == ReservationKind.OPEN_SHORT) {
        return CANONICAL_ENCODING_VERSION_V2;
      }
    }
    return CANONICAL_ENCODING_VERSION_V1;
  }

  private static int referencedCanonicalEncodingVersion(RuntimeCashOrderSnapshotV1 snapshot) {
    return requiresFillPolicyVersion(snapshot)
        ? CANONICAL_ENCODING_VERSION_V6
        : CANONICAL_ENCODING_VERSION_V5;
  }

  private static boolean requiresFillPolicyVersion(RuntimeCashOrderSnapshotV1 snapshot) {
    for (RuntimeOrderSubmissionEvidenceV1 evidence : snapshot.submissions()) {
      if (evidence.command().fillPolicy() != OrderFillPolicy.PARTIAL_CANCEL) {
        return true;
      }
    }
    return false;
  }

  private static boolean usesLegacyDefaultLeverage(ReservationV1 reservation) {
    MarginLeverageV1 expected =
        reservation.kind() == ReservationKind.OPEN_MARGIN_LONG
                || reservation.kind() == ReservationKind.OPEN_SHORT
            ? MarginLeverageV1.defaults()
            : MarginLeverageV1.cash();
    return reservation.marginLeverage().equals(expected);
  }

  private static void appendArray(StringBuilder result, String name, List<?> values) {
    CanonicalSnapshotJson.appendKey(result, name, false);
    result.append('[');
    boolean first = true;
    for (Object value : values) {
      if (!first) {
        result.append(',');
      }
      if (value instanceof OrderV2) {
        appendOrder(result, (OrderV2) value);
      } else if (value instanceof ReservationV1) {
        appendReservation(result, (ReservationV1) value, false);
      }
      first = false;
    }
    result.append(']');
  }

  private static void appendReservations(
      StringBuilder result, List<ReservationV1> values, boolean hasLeverage) {
    CanonicalSnapshotJson.appendKey(result, "reservations", false);
    result.append('[');
    boolean first = true;
    for (ReservationV1 value : values) {
      if (!first) {
        result.append(',');
      }
      appendReservation(result, value, hasLeverage);
      first = false;
    }
    result.append(']');
  }

  private static void appendOrder(StringBuilder result, OrderV2 order) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", order.accountId(), true);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", order.generationId().value(), false);
    CanonicalSnapshotJson.appendString(result, "order_id", order.orderId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", order.instrumentId(), false);
    CanonicalSnapshotJson.appendString(result, "order_type", order.orderType().name(), false);
    CanonicalSnapshotJson.appendString(result, "side", order.side().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "requested_quantity_units", order.requestedQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "remaining_quantity_units", order.remainingQuantity().units(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "limit_price_raw",
        order.limitPrice().isPresent() ? Long.valueOf(order.limitPrice().get().raw()) : null,
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "trigger_price_raw",
        order.triggerPrice().isPresent() ? Long.valueOf(order.triggerPrice().get().raw()) : null,
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "protection_bps",
        order.protectionBps().isPresent()
            ? Long.valueOf(order.protectionBps().get().minorUnits())
            : null,
        false);
    CanonicalSnapshotJson.appendString(result, "time_in_force", order.timeInForce().name(), false);
    CanonicalSnapshotJson.appendString(result, "status", order.status().name(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "reservation_id", order.reservationId().orElse(null), false);
    CanonicalSnapshotJson.appendString(result, "fill_policy", order.fillPolicy().name(), false);
    CanonicalSnapshotJson.appendLong(result, "version", order.version(), false);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", order.idempotencyKey(), false);
    CanonicalSnapshotJson.appendLong(result, "created_moment", order.createdMoment(), false);
    CanonicalSnapshotJson.appendLong(result, "sequence_no", order.sequenceNo(), false);
    CanonicalSnapshotJson.appendLong(result, "global_sequence_no", order.globalSequenceNo(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "reason_code", optionalName(order.reasonCode().orElse(null)), false);
    result.append('}');
  }

  private static void appendReservation(
      StringBuilder result, ReservationV1 reservation, boolean hasLeverage) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "reservation_id", reservation.reservationId(), true);
    CanonicalSnapshotJson.appendString(result, "account_id", reservation.accountId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", reservation.generationId().value(), false);
    CanonicalSnapshotJson.appendString(result, "order_id", reservation.orderId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", reservation.instrumentId(), false);
    CanonicalSnapshotJson.appendString(result, "kind", reservation.kind().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "reserved_quantity_units", reservation.reservedQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "reference_price_raw", reservation.referencePrice().raw(), false);
    CanonicalSnapshotJson.appendLong(
        result, "margin_amount_minor_units", reservation.marginAmount().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "fee_buffer_minor_units", reservation.feeBuffer().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "impact_buffer_minor_units", reservation.impactBuffer().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "cash_buffer_minor_units", reservation.cashBuffer().minorUnits(), false);
    if (hasLeverage) {
      CanonicalSnapshotJson.appendInt(
          result, "margin_leverage_half_units", reservation.marginLeverage().halfUnits(), false);
    }
    CanonicalSnapshotJson.appendString(result, "risk_policy_id", reservation.riskPolicyId(), false);
    CanonicalSnapshotJson.appendString(
        result, "risk_policy_hash", reservation.riskPolicyHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "reservation_version", reservation.reservationVersion(), false);
    CanonicalSnapshotJson.appendLong(result, "created_moment", reservation.createdMoment(), false);
    CanonicalSnapshotJson.appendString(result, "state", reservation.state().name(), false);
    result.append('}');
  }

  private static void appendEventBuckets(StringBuilder result, List<OrderEventBucketV1> buckets) {
    CanonicalSnapshotJson.appendKey(result, "events", false);
    result.append('[');
    boolean firstBucket = true;
    for (OrderEventBucketV1 bucket : buckets) {
      if (!firstBucket) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "account_id", bucket.accountId(), true);
      CanonicalSnapshotJson.appendString(result, "order_id", bucket.orderId(), false);
      CanonicalSnapshotJson.appendKey(result, "events", false);
      result.append('[');
      boolean firstEvent = true;
      for (OrderEventV1 event : bucket.events()) {
        if (!firstEvent) {
          result.append(',');
        }
        appendEvent(result, event);
        firstEvent = false;
      }
      result.append("]}");
      firstBucket = false;
    }
    result.append(']');
  }

  private static void appendEvent(StringBuilder result, OrderEventV1 event) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "event_id", event.eventId(), true);
    CanonicalSnapshotJson.appendString(result, "order_id", event.orderId(), false);
    CanonicalSnapshotJson.appendLong(result, "event_sequence", event.eventSequence(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "from_status", optionalName(event.fromStatus().orElse(null)), false);
    CanonicalSnapshotJson.appendString(result, "to_status", event.toStatus().name(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", event.tick(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "attempt_id", event.attemptId().orElse(null), false);
    CanonicalSnapshotJson.appendLong(
        result, "reservation_delta_minor_units", event.reservationDelta().minorUnits(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "trade_id", event.tradeId().orElse(null), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "reason_code", optionalName(event.reasonCode().orElse(null)), false);
    CanonicalSnapshotJson.appendString(result, "correlation_id", event.correlationId(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "snapshot_hash", event.snapshotHash().orElse(null), false);
    result.append('}');
  }

  private static void appendSubmissions(
      StringBuilder result,
      List<RuntimeOrderSubmissionEvidenceV1> submissions,
      boolean hasLeverage,
      boolean hasFillPolicy) {
    CanonicalSnapshotJson.appendKey(result, "submissions", false);
    result.append('[');
    boolean first = true;
    for (RuntimeOrderSubmissionEvidenceV1 evidence : submissions) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "account_id", evidence.accountId(), true);
      CanonicalSnapshotJson.appendString(result, "order_id", evidence.orderId(), false);
      CanonicalSnapshotJson.appendKey(result, "command", false);
      appendSubmissionCommand(result, evidence.command(), hasLeverage, hasFillPolicy);
      result.append('}');
      first = false;
    }
    result.append(']');
  }

  private static void appendSubmissionCommand(
      StringBuilder result,
      OrderSubmissionCommandV1 command,
      boolean hasLeverage,
      boolean hasFillPolicy) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", command.accountId(), true);
    CanonicalSnapshotJson.appendString(result, "instrument_id", command.instrumentId(), false);
    CanonicalSnapshotJson.appendString(result, "order_type", command.orderType().name(), false);
    CanonicalSnapshotJson.appendString(result, "side", command.side().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "requested_quantity_units", command.requestedQuantity().units(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "limit_price_raw",
        command.limitPrice().isPresent() ? Long.valueOf(command.limitPrice().get().raw()) : null,
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "trigger_price_raw",
        command.triggerPrice().isPresent()
            ? Long.valueOf(command.triggerPrice().get().raw())
            : null,
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "protection_bps",
        command.protectionBps().isPresent()
            ? Long.valueOf(command.protectionBps().get().minorUnits())
            : null,
        false);
    CanonicalSnapshotJson.appendString(
        result, "time_in_force", command.timeInForce().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", command.generationId().value(), false);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", command.idempotencyKey(), false);
    CanonicalSnapshotJson.appendLong(result, "created_moment", command.createdMoment(), false);
    CanonicalSnapshotJson.appendLong(
        result, "global_sequence_no", command.globalSequenceNo(), false);
    if (hasLeverage) {
      CanonicalSnapshotJson.appendInt(
          result, "margin_leverage_half_units", command.marginLeverage().halfUnits(), false);
    }
    if (hasFillPolicy) {
      CanonicalSnapshotJson.appendString(result, "fill_policy", command.fillPolicy().name(), false);
    }
    result.append('}');
  }

  private static void appendFills(
      StringBuilder result,
      List<RuntimeOrderFillEvidenceV1> fills,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex,
      boolean referencedTransactions) {
    CanonicalSnapshotJson.appendKey(result, "fills", false);
    result.append('[');
    boolean first = true;
    for (RuntimeOrderFillEvidenceV1 evidence : fills) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendKey(result, "command", true);
      appendFillCommand(result, evidence.command());
      CanonicalSnapshotJson.appendKey(result, "tick_command", false);
      if (evidence.tickCommand().isPresent()) {
        appendTickCommand(result, evidence.tickCommand().get());
      } else {
        result.append("null");
      }
      if (referencedTransactions) {
        RuntimeLedgerSnapshotCodec.appendTransactionReference(
            result, transactionIndex, evidence.transaction());
      } else {
        CanonicalSnapshotJson.appendKey(result, "transaction", false);
        RuntimeLedgerSnapshotCodec.appendTransaction(result, evidence.transaction());
      }
      CanonicalSnapshotJson.appendLong(
          result, "resulting_order_version", evidence.resultingOrderVersion(), false);
      CanonicalSnapshotJson.appendString(
          result, "resulting_order_status", evidence.resultingOrderStatus().name(), false);
      CanonicalSnapshotJson.appendLong(
          result, "resulting_lot_version", evidence.resultingLotVersion(), false);
      appendLots(result, "resulting_lots", evidence.resultingLots());
      result.append('}');
      first = false;
    }
    result.append(']');
  }

  private static void appendFillCommand(StringBuilder result, CashFillExecutionCommandV1 command) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", command.accountId(), true);
    CanonicalSnapshotJson.appendString(result, "order_id", command.orderId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "expected_order_version", command.expectedOrderVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", command.generationId().value(), false);
    CanonicalSnapshotJson.appendLong(
        result, "expected_ledger_version", command.expectedLedgerVersion(), false);
    CanonicalSnapshotJson.appendKey(result, "proposal", false);
    appendProposal(result, command.proposal());
    CanonicalSnapshotJson.appendLong(result, "transaction_tick", command.transactionTick(), false);
    CanonicalSnapshotJson.appendString(result, "transaction_id", command.transactionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "transaction_idempotency_key", command.transactionIdempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "fill_id", command.fillId(), false);
    CanonicalSnapshotJson.appendString(result, "risk_policy_id", command.riskPolicyId(), false);
    CanonicalSnapshotJson.appendString(result, "risk_policy_hash", command.riskPolicyHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "execution_snapshot_hash", command.executionSnapshotHash(), false);
    CanonicalSnapshotJson.appendBoolean(
        result, "expire_remainder", command.expireRemainder(), false);
    CanonicalSnapshotJson.appendKey(result, "remainder_instruction", false);
    if (command.remainderInstruction().isPresent()) {
      appendRemainder(result, command.remainderInstruction().get());
    } else {
      result.append("null");
    }
    CanonicalSnapshotJson.appendLong(
        result, "global_sequence_no", command.globalSequenceNo(), false);
    result.append('}');
  }

  static void appendProposal(StringBuilder result, FillProposalV1 proposal) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "proposal_id", proposal.proposalId(), true);
    CanonicalSnapshotJson.appendString(result, "intent_id", proposal.intentId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", proposal.generationId().value(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", proposal.tick(), false);
    CanonicalSnapshotJson.appendLong(
        result, "executable_quantity_units", proposal.executableQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "reference_price_raw", proposal.referencePrice().raw(), false);
    CanonicalSnapshotJson.appendLong(result, "fill_price_raw", proposal.fillPrice().raw(), false);
    CanonicalSnapshotJson.appendLong(
        result, "temporary_impact_bps", proposal.temporaryImpactBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "requested_permanent_impact_bps",
        proposal.requestedPermanentImpactBps().minorUnits(),
        false);
    CanonicalSnapshotJson.appendLong(
        result,
        "realized_permanent_impact_bps",
        proposal.realizedPermanentImpactBps().minorUnits(),
        false);
    CanonicalSnapshotJson.appendNullableString(
        result, "remainder_instruction_id", proposal.remainderInstructionId().orElse(null), false);
    CanonicalSnapshotJson.appendString(
        result,
        "participant_liquidity_input_hash",
        proposal.participantLiquidityInputHash(),
        false);
    CanonicalSnapshotJson.appendString(
        result, "market_base_snapshot_hash", proposal.marketBaseSnapshotHash(), false);
    result.append('}');
  }

  static void appendRemainder(StringBuilder result, RemainderInstructionV1 remainder) {
    result.append('{');
    CanonicalSnapshotJson.appendString(
        result, "remainder_instruction_id", remainder.remainderInstructionId(), true);
    CanonicalSnapshotJson.appendString(result, "intent_id", remainder.intentId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "remaining_quantity_units", remainder.remainingQuantity().units(), false);
    CanonicalSnapshotJson.appendString(result, "action", remainder.action().name(), false);
    CanonicalSnapshotJson.appendString(result, "reason_code", remainder.reasonCode().name(), false);
    result.append('}');
  }

  static void appendTickCommand(StringBuilder result, CashTradingTickCommandV1 command) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", command.accountId(), true);
    CanonicalSnapshotJson.appendString(result, "order_id", command.orderId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "expected_order_version", command.expectedOrderVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", command.generationId().value(), false);
    CanonicalSnapshotJson.appendLong(
        result, "expected_ledger_version", command.expectedLedgerVersion(), false);
    CanonicalSnapshotJson.appendLong(result, "day_id", command.dayId(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", command.tick(), false);
    CanonicalSnapshotJson.appendString(
        result, "day_tick_fence", command.dayTickFence().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "tick_budget_units", command.tickBudgetRemaining().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "day_budget_units", command.dayBudgetRemaining().units(), false);
    CanonicalSnapshotJson.appendLong(result, "lot_size_units", command.lotSize().units(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_liquidity_input_hash", command.participantLiquidityInputHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_base_snapshot_hash", command.marketBaseSnapshotHash(), false);
    CanonicalSnapshotJson.appendString(result, "transaction_id", command.transactionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "transaction_idempotency_key", command.transactionIdempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "fill_id", command.fillId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "global_sequence_no", command.globalSequenceNo(), false);
    result.append('}');
  }

  static void appendLots(
      StringBuilder result,
      String key,
      List<org.sectorbourse.contracts.account.PositionLotV1> lots) {
    CanonicalSnapshotJson.appendKey(result, key, false);
    result.append('[');
    boolean first = true;
    for (org.sectorbourse.contracts.account.PositionLotV1 lot : lots) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "lot_id", lot.lotId(), true);
      CanonicalSnapshotJson.appendString(result, "instrument_id", lot.instrumentId(), false);
      CanonicalSnapshotJson.appendLong(result, "signed_quantity", lot.signedQuantity(), false);
      CanonicalSnapshotJson.appendLong(result, "opened_tick", lot.openedTick(), false);
      CanonicalSnapshotJson.appendLong(
          result, "cost_per_unit_minor_units", lot.costPerUnit().minorUnits(), false);
      CanonicalSnapshotJson.appendString(result, "source_fill_id", lot.sourceFillId(), false);
      result.append('}');
      first = false;
    }
    result.append(']');
  }

  private static void appendCounters(StringBuilder result, String key, Map<String, Long> counters) {
    CanonicalSnapshotJson.appendKey(result, key, false);
    result.append('[');
    boolean first = true;
    for (Map.Entry<String, Long> entry : counters.entrySet()) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "account_id", entry.getKey(), true);
      CanonicalSnapshotJson.appendLong(result, "value", entry.getValue().longValue(), false);
      result.append('}');
      first = false;
    }
    result.append(']');
  }

  private static List<OrderV2> decodeOrders(Object value) {
    List<OrderV2> result = new ArrayList<OrderV2>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "orders")) {
      Map<String, Object> order = CanonicalSnapshotJson.requireObject(encoded, "order");
      CanonicalSnapshotJson.requireExactKeys(order, ORDER_KEYS, "order");
      result.add(
          new OrderV2(
              CanonicalSnapshotJson.requireString(order.get("account_id"), "account_id"),
              new GenerationId(
                  CanonicalSnapshotJson.requireString(order.get("generation_id"), "generation_id")),
              CanonicalSnapshotJson.requireString(order.get("order_id"), "order_id"),
              CanonicalSnapshotJson.requireString(order.get("instrument_id"), "instrument_id"),
              OrderType.valueOf(
                  CanonicalSnapshotJson.requireString(order.get("order_type"), "order_type")),
              OrderSide.valueOf(CanonicalSnapshotJson.requireString(order.get("side"), "side")),
              Quantity.ofUnits(
                  CanonicalSnapshotJson.requireLong(
                      order.get("requested_quantity_units"), "requested_quantity_units")),
              Quantity.ofUnits(
                  CanonicalSnapshotJson.requireLong(
                      order.get("remaining_quantity_units"), "remaining_quantity_units")),
              optionalPrice(order.get("limit_price_raw"), "limit_price_raw"),
              optionalPrice(order.get("trigger_price_raw"), "trigger_price_raw"),
              optionalRate(order.get("protection_bps"), "protection_bps"),
              TimeInForce.valueOf(
                  CanonicalSnapshotJson.requireString(order.get("time_in_force"), "time_in_force")),
              OrderStatus.valueOf(
                  CanonicalSnapshotJson.requireString(order.get("status"), "status")),
              CanonicalSnapshotJson.optionalString(order.get("reservation_id"), "reservation_id"),
              OrderFillPolicy.valueOf(
                  CanonicalSnapshotJson.requireString(order.get("fill_policy"), "fill_policy")),
              CanonicalSnapshotJson.requireLong(order.get("version"), "version"),
              CanonicalSnapshotJson.requireString(order.get("idempotency_key"), "idempotency_key"),
              CanonicalSnapshotJson.requireLong(order.get("created_moment"), "created_moment"),
              CanonicalSnapshotJson.requireLong(order.get("sequence_no"), "sequence_no"),
              CanonicalSnapshotJson.requireLong(
                  order.get("global_sequence_no"), "global_sequence_no"),
              optionalEnum(order.get("reason_code"), OrderReasonCode.class, "reason_code")));
    }
    return result;
  }

  private static List<ReservationV1> decodeReservations(Object value, boolean hasLeverage) {
    List<ReservationV1> result = new ArrayList<ReservationV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "reservations")) {
      Map<String, Object> item = CanonicalSnapshotJson.requireObject(encoded, "reservation");
      CanonicalSnapshotJson.requireExactKeys(
          item, hasLeverage ? RESERVATION_KEYS_V4 : RESERVATION_KEYS, "reservation");
      MarginLeverageV1 leverage =
          hasLeverage
              ? MarginLeverageV1.ofHalfUnits(
                  Math.toIntExact(
                      CanonicalSnapshotJson.requireLong(
                          item.get("margin_leverage_half_units"), "margin_leverage_half_units")))
              : null;
      result.add(createReservation(item, leverage));
    }
    return result;
  }

  private static ReservationV1 createReservation(
      Map<String, Object> item, MarginLeverageV1 leverage) {
    String reservationId =
        CanonicalSnapshotJson.requireString(item.get("reservation_id"), "reservation_id");
    String accountId = CanonicalSnapshotJson.requireString(item.get("account_id"), "account_id");
    GenerationId generationId =
        new GenerationId(
            CanonicalSnapshotJson.requireString(item.get("generation_id"), "generation_id"));
    String orderId = CanonicalSnapshotJson.requireString(item.get("order_id"), "order_id");
    String instrumentId =
        CanonicalSnapshotJson.requireString(item.get("instrument_id"), "instrument_id");
    ReservationKind kind =
        ReservationKind.valueOf(CanonicalSnapshotJson.requireString(item.get("kind"), "kind"));
    Quantity quantity =
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("reserved_quantity_units"), "reserved_quantity_units"));
    Price referencePrice =
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(
                item.get("reference_price_raw"), "reference_price_raw"));
    Money marginAmount =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("margin_amount_minor_units"), "margin_amount_minor_units"));
    Money feeBuffer =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("fee_buffer_minor_units"), "fee_buffer_minor_units"));
    Money impactBuffer =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("impact_buffer_minor_units"), "impact_buffer_minor_units"));
    Money cashBuffer =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("cash_buffer_minor_units"), "cash_buffer_minor_units"));
    String riskPolicyId =
        CanonicalSnapshotJson.requireString(item.get("risk_policy_id"), "risk_policy_id");
    String riskPolicyHash =
        CanonicalSnapshotJson.requireString(item.get("risk_policy_hash"), "risk_policy_hash");
    long reservationVersion =
        CanonicalSnapshotJson.requireLong(item.get("reservation_version"), "reservation_version");
    long createdMoment =
        CanonicalSnapshotJson.requireLong(item.get("created_moment"), "created_moment");
    ReservationState state =
        ReservationState.valueOf(CanonicalSnapshotJson.requireString(item.get("state"), "state"));
    return leverage == null
        ? new ReservationV1(
            reservationId,
            accountId,
            generationId,
            orderId,
            instrumentId,
            kind,
            quantity,
            referencePrice,
            marginAmount,
            feeBuffer,
            impactBuffer,
            cashBuffer,
            riskPolicyId,
            riskPolicyHash,
            reservationVersion,
            createdMoment,
            state)
        : new ReservationV1(
            reservationId,
            accountId,
            generationId,
            orderId,
            instrumentId,
            kind,
            quantity,
            referencePrice,
            marginAmount,
            feeBuffer,
            impactBuffer,
            cashBuffer,
            leverage,
            riskPolicyId,
            riskPolicyHash,
            reservationVersion,
            createdMoment,
            state);
  }

  private static List<OrderEventBucketV1> decodeEventBuckets(Object value) {
    List<OrderEventBucketV1> result = new ArrayList<OrderEventBucketV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "events")) {
      Map<String, Object> bucket = CanonicalSnapshotJson.requireObject(encoded, "event bucket");
      CanonicalSnapshotJson.requireExactKeys(bucket, EVENT_BUCKET_KEYS, "event bucket");
      List<OrderEventV1> events = new ArrayList<OrderEventV1>();
      for (Object eventValue : CanonicalSnapshotJson.requireArray(bucket.get("events"), "events")) {
        Map<String, Object> event = CanonicalSnapshotJson.requireObject(eventValue, "event");
        CanonicalSnapshotJson.requireExactKeys(event, EVENT_KEYS, "event");
        events.add(
            new OrderEventV1(
                CanonicalSnapshotJson.requireString(event.get("event_id"), "event_id"),
                CanonicalSnapshotJson.requireString(event.get("order_id"), "order_id"),
                CanonicalSnapshotJson.requireLong(event.get("event_sequence"), "event_sequence"),
                optionalEnum(event.get("from_status"), OrderStatus.class, "from_status"),
                OrderStatus.valueOf(
                    CanonicalSnapshotJson.requireString(event.get("to_status"), "to_status")),
                CanonicalSnapshotJson.requireLong(event.get("tick"), "tick"),
                CanonicalSnapshotJson.optionalString(event.get("attempt_id"), "attempt_id"),
                Money.ofMinorUnits(
                    CanonicalSnapshotJson.requireLong(
                        event.get("reservation_delta_minor_units"),
                        "reservation_delta_minor_units")),
                CanonicalSnapshotJson.optionalString(event.get("trade_id"), "trade_id"),
                optionalEnum(event.get("reason_code"), OrderReasonCode.class, "reason_code"),
                CanonicalSnapshotJson.requireString(event.get("correlation_id"), "correlation_id"),
                CanonicalSnapshotJson.optionalString(event.get("snapshot_hash"), "snapshot_hash")));
      }
      result.add(
          new OrderEventBucketV1(
              CanonicalSnapshotJson.requireString(bucket.get("account_id"), "account_id"),
              CanonicalSnapshotJson.requireString(bucket.get("order_id"), "order_id"),
              events));
    }
    return result;
  }

  private static List<RuntimeOrderSubmissionEvidenceV1> decodeSubmissions(
      Object value, boolean hasLeverage, boolean hasFillPolicy) {
    List<RuntimeOrderSubmissionEvidenceV1> result =
        new ArrayList<RuntimeOrderSubmissionEvidenceV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "submissions")) {
      Map<String, Object> evidence = CanonicalSnapshotJson.requireObject(encoded, "submission");
      CanonicalSnapshotJson.requireExactKeys(evidence, SUBMISSION_KEYS, "submission");
      OrderSubmissionCommandV1 command =
          decodeSubmissionCommand(evidence.get("command"), hasLeverage, hasFillPolicy);
      result.add(
          new RuntimeOrderSubmissionEvidenceV1(
              command,
              CanonicalSnapshotJson.requireString(evidence.get("account_id"), "account_id"),
              CanonicalSnapshotJson.requireString(evidence.get("order_id"), "order_id")));
    }
    return result;
  }

  private static OrderSubmissionCommandV1 decodeSubmissionCommand(
      Object value, boolean hasLeverage, boolean hasFillPolicy) {
    Map<String, Object> command = CanonicalSnapshotJson.requireObject(value, "submission command");
    CanonicalSnapshotJson.requireExactKeys(
        command,
        hasFillPolicy
            ? SUBMISSION_COMMAND_KEYS_V6
            : hasLeverage ? SUBMISSION_COMMAND_KEYS_V4 : SUBMISSION_COMMAND_KEYS,
        "submission command");
    MarginLeverageV1 leverage =
        hasLeverage
            ? MarginLeverageV1.ofHalfUnits(
                Math.toIntExact(
                    CanonicalSnapshotJson.requireLong(
                        command.get("margin_leverage_half_units"), "margin_leverage_half_units")))
            : MarginLeverageV1.defaults();
    return new OrderSubmissionCommandV1(
        CanonicalSnapshotJson.requireString(command.get("account_id"), "account_id"),
        CanonicalSnapshotJson.requireString(command.get("instrument_id"), "instrument_id"),
        OrderType.valueOf(
            CanonicalSnapshotJson.requireString(command.get("order_type"), "order_type")),
        OrderSide.valueOf(CanonicalSnapshotJson.requireString(command.get("side"), "side")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                command.get("requested_quantity_units"), "requested_quantity_units")),
        optionalPrice(command.get("limit_price_raw"), "limit_price_raw"),
        optionalPrice(command.get("trigger_price_raw"), "trigger_price_raw"),
        optionalRate(command.get("protection_bps"), "protection_bps"),
        TimeInForce.valueOf(
            CanonicalSnapshotJson.requireString(command.get("time_in_force"), "time_in_force")),
        new GenerationId(
            CanonicalSnapshotJson.requireString(command.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireString(command.get("idempotency_key"), "idempotency_key"),
        CanonicalSnapshotJson.requireLong(command.get("created_moment"), "created_moment"),
        CanonicalSnapshotJson.requireLong(command.get("global_sequence_no"), "global_sequence_no"),
        null,
        leverage,
        hasFillPolicy
            ? OrderFillPolicy.valueOf(
                CanonicalSnapshotJson.requireString(command.get("fill_policy"), "fill_policy"))
            : OrderFillPolicy.PARTIAL_CANCEL);
  }

  private static List<RuntimeOrderFillEvidenceV1> decodeFills(
      Object value,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex,
      boolean referencedTransactions) {
    List<RuntimeOrderFillEvidenceV1> result = new ArrayList<RuntimeOrderFillEvidenceV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "fills")) {
      Map<String, Object> evidence = CanonicalSnapshotJson.requireObject(encoded, "fill");
      CanonicalSnapshotJson.requireExactKeys(
          evidence, referencedTransactions ? FILL_EVIDENCE_KEYS_V5 : FILL_EVIDENCE_KEYS, "fill");
      CashFillExecutionCommandV1 command = decodeFillCommand(evidence.get("command"));
      Object tickValue = evidence.get("tick_command");
      CashTradingTickCommandV1 tick = tickValue == null ? null : decodeTickCommand(tickValue);
      LedgerTransaction transaction =
          referencedTransactions
              ? RuntimeLedgerSnapshotCodec.resolveTransactionReference(
                  transactionIndex,
                  CanonicalSnapshotJson.requireString(
                      evidence.get("transaction_account_id"), "transaction_account_id"),
                  CanonicalSnapshotJson.requireString(
                      evidence.get("transaction_id"), "transaction_id"),
                  CanonicalSnapshotJson.requireString(
                      evidence.get("transaction_hash"), "transaction_hash"))
              : RuntimeLedgerSnapshotCodec.decodeTransaction(evidence.get("transaction"));
      result.add(
          new RuntimeOrderFillEvidenceV1(
              command,
              tick,
              transaction,
              CanonicalSnapshotJson.requireLong(
                  evidence.get("resulting_order_version"), "resulting_order_version"),
              OrderStatus.valueOf(
                  CanonicalSnapshotJson.requireString(
                      evidence.get("resulting_order_status"), "resulting_order_status")),
              CanonicalSnapshotJson.requireLong(
                  evidence.get("resulting_lot_version"), "resulting_lot_version"),
              decodeLots(evidence.get("resulting_lots"))));
    }
    return result;
  }

  private static CashFillExecutionCommandV1 decodeFillCommand(Object value) {
    Map<String, Object> command = CanonicalSnapshotJson.requireObject(value, "fill command");
    CanonicalSnapshotJson.requireExactKeys(command, FILL_COMMAND_KEYS, "fill command");
    Object remainderValue = command.get("remainder_instruction");
    RemainderInstructionV1 remainder =
        remainderValue == null ? null : decodeRemainder(remainderValue);
    return new CashFillExecutionCommandV1(
        CanonicalSnapshotJson.requireString(command.get("account_id"), "account_id"),
        CanonicalSnapshotJson.requireString(command.get("order_id"), "order_id"),
        CanonicalSnapshotJson.requireLong(
            command.get("expected_order_version"), "expected_order_version"),
        new GenerationId(
            CanonicalSnapshotJson.requireString(command.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireLong(
            command.get("expected_ledger_version"), "expected_ledger_version"),
        decodeProposal(command.get("proposal")),
        CanonicalSnapshotJson.requireLong(command.get("transaction_tick"), "transaction_tick"),
        CanonicalSnapshotJson.requireString(command.get("transaction_id"), "transaction_id"),
        CanonicalSnapshotJson.requireString(
            command.get("transaction_idempotency_key"), "transaction_idempotency_key"),
        CanonicalSnapshotJson.requireString(command.get("fill_id"), "fill_id"),
        CanonicalSnapshotJson.requireString(command.get("risk_policy_id"), "risk_policy_id"),
        CanonicalSnapshotJson.requireString(command.get("risk_policy_hash"), "risk_policy_hash"),
        CanonicalSnapshotJson.requireString(
            command.get("execution_snapshot_hash"), "execution_snapshot_hash"),
        CanonicalSnapshotJson.requireBoolean(command.get("expire_remainder"), "expire_remainder"),
        remainder,
        CanonicalSnapshotJson.requireLong(command.get("global_sequence_no"), "global_sequence_no"));
  }

  static FillProposalV1 decodeProposal(Object value) {
    Map<String, Object> proposal = CanonicalSnapshotJson.requireObject(value, "proposal");
    CanonicalSnapshotJson.requireExactKeys(proposal, PROPOSAL_KEYS, "proposal");
    return new FillProposalV1(
        CanonicalSnapshotJson.requireString(proposal.get("proposal_id"), "proposal_id"),
        CanonicalSnapshotJson.requireString(proposal.get("intent_id"), "intent_id"),
        new GenerationId(
            CanonicalSnapshotJson.requireString(proposal.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireLong(proposal.get("tick"), "tick"),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                proposal.get("executable_quantity_units"), "executable_quantity_units")),
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(
                proposal.get("reference_price_raw"), "reference_price_raw")),
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(proposal.get("fill_price_raw"), "fill_price_raw")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                proposal.get("temporary_impact_bps"), "temporary_impact_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                proposal.get("requested_permanent_impact_bps"), "requested_permanent_impact_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                proposal.get("realized_permanent_impact_bps"), "realized_permanent_impact_bps")),
        CanonicalSnapshotJson.optionalString(
            proposal.get("remainder_instruction_id"), "remainder_instruction_id"),
        CanonicalSnapshotJson.requireString(
            proposal.get("participant_liquidity_input_hash"), "participant_liquidity_input_hash"),
        CanonicalSnapshotJson.requireString(
            proposal.get("market_base_snapshot_hash"), "market_base_snapshot_hash"));
  }

  static RemainderInstructionV1 decodeRemainder(Object value) {
    Map<String, Object> remainder =
        CanonicalSnapshotJson.requireObject(value, "remainder instruction");
    CanonicalSnapshotJson.requireExactKeys(remainder, REMAINDER_KEYS, "remainder instruction");
    return new RemainderInstructionV1(
        CanonicalSnapshotJson.requireString(
            remainder.get("remainder_instruction_id"), "remainder_instruction_id"),
        CanonicalSnapshotJson.requireString(remainder.get("intent_id"), "intent_id"),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                remainder.get("remaining_quantity_units"), "remaining_quantity_units")),
        RemainderAction.valueOf(
            CanonicalSnapshotJson.requireString(remainder.get("action"), "action")),
        ExecutionProjectionReasonCode.valueOf(
            CanonicalSnapshotJson.requireString(remainder.get("reason_code"), "reason_code")));
  }

  static CashTradingTickCommandV1 decodeTickCommand(Object value) {
    Map<String, Object> command = CanonicalSnapshotJson.requireObject(value, "tick command");
    CanonicalSnapshotJson.requireExactKeys(command, TICK_COMMAND_KEYS, "tick command");
    return new CashTradingTickCommandV1(
        CanonicalSnapshotJson.requireString(command.get("account_id"), "account_id"),
        CanonicalSnapshotJson.requireString(command.get("order_id"), "order_id"),
        CanonicalSnapshotJson.requireLong(
            command.get("expected_order_version"), "expected_order_version"),
        new GenerationId(
            CanonicalSnapshotJson.requireString(command.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireLong(
            command.get("expected_ledger_version"), "expected_ledger_version"),
        CanonicalSnapshotJson.requireLong(command.get("day_id"), "day_id"),
        CanonicalSnapshotJson.requireLong(command.get("tick"), "tick"),
        ExecutionDayTickFenceV1.valueOf(
            CanonicalSnapshotJson.requireString(command.get("day_tick_fence"), "day_tick_fence")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                command.get("tick_budget_units"), "tick_budget_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(command.get("day_budget_units"), "day_budget_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(command.get("lot_size_units"), "lot_size_units")),
        CanonicalSnapshotJson.requireString(
            command.get("participant_liquidity_input_hash"), "participant_liquidity_input_hash"),
        CanonicalSnapshotJson.requireString(
            command.get("market_base_snapshot_hash"), "market_base_snapshot_hash"),
        CanonicalSnapshotJson.requireString(command.get("transaction_id"), "transaction_id"),
        CanonicalSnapshotJson.requireString(
            command.get("transaction_idempotency_key"), "transaction_idempotency_key"),
        CanonicalSnapshotJson.requireString(command.get("fill_id"), "fill_id"),
        CanonicalSnapshotJson.requireLong(command.get("global_sequence_no"), "global_sequence_no"));
  }

  static List<org.sectorbourse.contracts.account.PositionLotV1> decodeLots(Object value) {
    List<org.sectorbourse.contracts.account.PositionLotV1> result =
        new ArrayList<org.sectorbourse.contracts.account.PositionLotV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "lots")) {
      Map<String, Object> lot = CanonicalSnapshotJson.requireObject(encoded, "lot");
      CanonicalSnapshotJson.requireExactKeys(lot, LOT_KEYS, "lot");
      result.add(
          new org.sectorbourse.contracts.account.PositionLotV1(
              CanonicalSnapshotJson.requireString(lot.get("lot_id"), "lot_id"),
              CanonicalSnapshotJson.requireString(lot.get("instrument_id"), "instrument_id"),
              CanonicalSnapshotJson.requireLong(lot.get("signed_quantity"), "signed_quantity"),
              CanonicalSnapshotJson.requireLong(lot.get("opened_tick"), "opened_tick"),
              Money.ofMinorUnits(
                  CanonicalSnapshotJson.requireLong(
                      lot.get("cost_per_unit_minor_units"), "cost_per_unit_minor_units")),
              CanonicalSnapshotJson.requireString(lot.get("source_fill_id"), "source_fill_id")));
    }
    return result;
  }

  private static Map<String, Long> decodeCounters(Object value, String name) {
    Map<String, Long> result = new TreeMap<String, Long>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, name)) {
      Map<String, Object> counter = CanonicalSnapshotJson.requireObject(encoded, name + " entry");
      CanonicalSnapshotJson.requireExactKeys(counter, COUNTER_KEYS, name + " entry");
      String accountId =
          CanonicalSnapshotJson.requireString(counter.get("account_id"), "account_id");
      if (result.put(
              accountId,
              Long.valueOf(CanonicalSnapshotJson.requireLong(counter.get("value"), "value")))
          != null) {
        throw new IllegalArgumentException("duplicate counter account");
      }
    }
    return result;
  }

  private static Price optionalPrice(Object value, String name) {
    Long raw = CanonicalSnapshotJson.optionalLong(value, name);
    return raw == null ? null : Price.ofRaw(raw.longValue());
  }

  private static RateBps optionalRate(Object value, String name) {
    Long raw = CanonicalSnapshotJson.optionalLong(value, name);
    return raw == null ? null : RateBps.ofMinorUnits(raw.longValue());
  }

  private static <E extends Enum<E>> E optionalEnum(Object value, Class<E> type, String name) {
    String text = CanonicalSnapshotJson.optionalString(value, name);
    return text == null ? null : Enum.valueOf(type, text);
  }

  private static String optionalName(Enum<?> value) {
    return value == null ? null : value.name();
  }

  private static void checkSize(StringBuilder result) {
    if (result.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("order snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("order snapshot exceeds the character limit");
    }
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }
}
