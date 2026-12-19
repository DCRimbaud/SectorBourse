/*
 * 职责：编解码语义 session-runtime restore journal 和命令证据。
 * 边界：解码只重建证据与身份哈希，不执行命令；非 canonical、超限或哈希篡改均拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalEntryKindV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalEntryV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalV1;

/**
 * 单份语义 session-runtime restore journal 的严格 canonical codec。
 *
 * <p>codec 拒绝重复或未知 key、非 canonical 字段顺序、不支持的空白、非法哈希、不安全标识和 哈希篡改。解码只重建命令证据与最终身份哈希，不执行命令，也不修改
 * runtime。
 */
public final class SessionRuntimeRestoreJournalCodec {
  private static final String SCHEMA = "sector_bourse.session_runtime_restore_journal.v1";

  private static final Set<String> ROOT_KEYS =
      keys(
          "schema",
          "runtime_id",
          "generation_id",
          "composition_hash",
          "terminal_identities",
          "entries",
          "journal_hash");
  private static final Set<String> IDENTITY_KEYS = keys("account_id", "identity_hash");
  private static final Set<String> SUBMIT_KEYS =
      keys(
          "kind",
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "generation_id",
          "idempotency_key",
          "created_moment",
          "global_sequence_no");
  private static final Set<String> SUBMIT_LEVERAGE_KEYS =
      keys(
          "kind",
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "generation_id",
          "idempotency_key",
          "created_moment",
          "global_sequence_no",
          "margin_leverage_half_units");
  private static final Set<String> SUBMIT_FILL_POLICY_KEYS =
      keys(
          "kind",
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "quantity_units",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "time_in_force",
          "generation_id",
          "idempotency_key",
          "created_moment",
          "global_sequence_no",
          "fill_policy");
  private static final Set<String> SUBMIT_LEVERAGE_FILL_POLICY_KEYS =
      keys(
          "kind",
          "account_id",
          "instrument_id",
          "order_type",
          "side",
          "quantity_units",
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
  private static final Set<String> CANCEL_KEYS =
      keys(
          "kind",
          "account_id",
          "order_id",
          "expected_version",
          "target_status",
          "reason_code",
          "tick",
          "generation_id",
          "idempotency_key",
          "global_sequence_no");
  private static final Set<String> PROCESS_KEYS =
      keys(
          "kind",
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
  private static final Set<String> MARKET_ADVANCE_ALL_KEYS = keys("kind", "target_tick", "scope");
  private static final Set<String> MARKET_ADVANCE_INSTRUMENT_KEYS =
      keys("kind", "target_tick", "scope", "instrument_id");
  private static final Set<String> LEGACY_MARKET_ADVANCE_KEYS = keys("kind", "target_tick");
  private static final Set<String> CLOSE_MARKET_DAY_KEYS = keys("kind", "target_day");
  private static final Set<String> OPEN_MARKET_DAY_KEYS = keys("kind", "target_day", "bundle_hash");

  /** 禁止实例化。 */
  private SessionRuntimeRestoreJournalCodec() {}

  /**
   * 将不可变 restore journal 编码为精确 canonical JSON。
   *
   * @param journal 不可变 restore 证据
   * @return 精确 canonical JSON 文本
   * @throws NullPointerException {@code journal} 为 {@code null} 时抛出
   * @throws IllegalArgumentException canonical 文本超过共享字符上限时抛出
   */
  public static String encode(SessionRuntimeRestoreJournalV1 journal) {
    Objects.requireNonNull(journal, "journal");
    StringBuilder result = new StringBuilder(512);
    result.append('{');
    appendNamedString(result, "schema", SCHEMA, true);
    appendNamedString(result, "runtime_id", journal.runtimeId(), false);
    appendNamedString(result, "generation_id", journal.generationId().value(), false);
    appendNamedString(result, "composition_hash", journal.compositionHash(), false);
    result.append(",\"terminal_identities\":[");
    boolean firstIdentity = true;
    for (Map.Entry<String, String> identity : journal.accountIdentityHashes().entrySet()) {
      if (!firstIdentity) {
        result.append(',');
      }
      appendIdentity(result, identity.getKey(), identity.getValue());
      firstIdentity = false;
    }
    result.append("],\"entries\":[");
    boolean firstEntry = true;
    for (SessionRuntimeRestoreJournalEntryV1 entry : journal.entries()) {
      if (!firstEntry) {
        result.append(',');
      }
      appendEntry(result, entry);
      firstEntry = false;
    }
    result.append(']');
    appendNamedString(result, "journal_hash", journal.journalHash(), false);
    result.append('}');
    if (result.length() > SessionRuntimeRestoreJournalV1.MAX_CANONICAL_JAVA_CHARS) {
      throw new IllegalArgumentException("session-runtime journal exceeds the character limit");
    }
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical restore journal。
   *
   * @param source 精确已持久化 JSON 文本
   * @return 不可变已验证 restore 证据
   * @throws NullPointerException {@code source} 为 {@code null} 时抛出
   * @throws IllegalArgumentException 文档非 canonical、超出上限或证据不一致时抛出
   */
  public static SessionRuntimeRestoreJournalV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    if (source.length() > SessionRuntimeRestoreJournalV1.MAX_CANONICAL_JAVA_CHARS) {
      throw new IllegalArgumentException("session-runtime journal exceeds the character limit");
    }
    Map<String, Object> root = StrictJson.parseObject(source);
    requireExactKeys(root, ROOT_KEYS, "session-runtime journal");
    if (!SCHEMA.equals(requireString(root.get("schema"), "schema"))) {
      throw new IllegalArgumentException("session-runtime journal schema mismatch");
    }
    String runtimeId = requireString(root.get("runtime_id"), "runtime_id");
    GenerationId generationId =
        new GenerationId(requireString(root.get("generation_id"), "generation_id"));
    String compositionHash = requireString(root.get("composition_hash"), "composition_hash");
    List<Object> encodedIdentities = StrictJson.asArray(root.get("terminal_identities"));
    if (encodedIdentities.size() > SessionRuntimeRestoreJournalV1.MAX_ACCOUNT_IDENTITIES) {
      throw new IllegalArgumentException("session-runtime journal has too many accounts");
    }
    Map<String, String> identities = new LinkedHashMap<String, String>();
    for (Object encodedIdentity : encodedIdentities) {
      Map<String, Object> object = StrictJson.asObject(encodedIdentity);
      requireExactKeys(object, IDENTITY_KEYS, "terminal identity");
      String accountId = requireString(object.get("account_id"), "account_id");
      String identityHash = requireString(object.get("identity_hash"), "identity_hash");
      if (identities.put(accountId, identityHash) != null) {
        throw new IllegalArgumentException("duplicate terminal account identity");
      }
    }
    List<Object> encodedEntries = StrictJson.asArray(root.get("entries"));
    if (encodedEntries.size() > SessionRuntimeRestoreJournalV1.MAX_ENTRIES) {
      throw new IllegalArgumentException("session-runtime journal has too many entries");
    }
    List<SessionRuntimeRestoreJournalEntryV1> entries =
        new ArrayList<SessionRuntimeRestoreJournalEntryV1>(encodedEntries.size());
    for (Object encodedEntry : encodedEntries) {
      entries.add(decodeEntry(StrictJson.asObject(encodedEntry)));
    }
    String storedJournalHash = requireString(root.get("journal_hash"), "journal_hash");
    SessionRuntimeRestoreJournalV1 journal =
        new SessionRuntimeRestoreJournalV1(
            runtimeId, generationId, compositionHash, entries, identities);
    if (!storedJournalHash.equals(journal.journalHash())) {
      throw new IllegalArgumentException("session-runtime journal hash mismatch");
    }
    if (!encode(journal).equals(source)) {
      throw new IllegalArgumentException("session-runtime journal is not canonical");
    }
    return journal;
  }

  private static void appendIdentity(StringBuilder result, String accountId, String identityHash) {
    result.append('{');
    appendNamedString(result, "account_id", accountId, true);
    appendNamedString(result, "identity_hash", identityHash, false);
    result.append('}');
  }

  private static void appendEntry(StringBuilder result, SessionRuntimeRestoreJournalEntryV1 entry) {
    switch (entry.kind()) {
      case SUBMIT:
        appendSubmission(result, entry.submissionCommand().get());
        return;
      case CANCEL:
        appendCancellation(result, entry.cancellationCommand().get());
        return;
      case PROCESS_TICK:
        appendProcessing(result, entry.processingCommand().get());
        return;
      case ADVANCE_MARKET_TICK:
        appendMarketAdvance(result, entry);
        return;
      case CLOSE_MARKET_DAY:
        appendMarketDayClose(result, entry);
        return;
      case OPEN_MARKET_DAY:
        appendMarketDayOpen(result, entry);
        return;
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  private static void appendSubmission(StringBuilder result, OrderSubmissionCommandV1 command) {
    result.append('{');
    appendNamedString(result, "kind", SessionRuntimeRestoreJournalEntryKindV1.SUBMIT.name(), true);
    appendNamedString(result, "account_id", command.accountId(), false);
    appendNamedString(result, "instrument_id", command.instrumentId(), false);
    appendNamedString(result, "order_type", command.orderType().name(), false);
    appendNamedString(result, "side", command.side().name(), false);
    appendNamedLong(result, "quantity_units", command.requestedQuantity().units(), false);
    appendNamedOptionalLong(
        result,
        "limit_price_raw",
        command.limitPrice().isPresent() ? command.limitPrice().get().raw() : null,
        false);
    appendNamedOptionalLong(
        result,
        "trigger_price_raw",
        command.triggerPrice().isPresent() ? command.triggerPrice().get().raw() : null,
        false);
    appendNamedOptionalLong(
        result,
        "protection_bps",
        command.protectionBps().isPresent() ? command.protectionBps().get().minorUnits() : null,
        false);
    appendNamedString(result, "time_in_force", command.timeInForce().name(), false);
    appendNamedString(result, "generation_id", command.generationId().value(), false);
    appendNamedString(result, "idempotency_key", command.idempotencyKey(), false);
    appendNamedLong(result, "created_moment", command.createdMoment(), false);
    appendNamedLong(result, "global_sequence_no", command.globalSequenceNo(), false);
    if (!command.marginLeverage().equals(MarginLeverageV1.defaults())) {
      appendNamedLong(
          result, "margin_leverage_half_units", command.marginLeverage().halfUnits(), false);
    }
    if (command.fillPolicy() != OrderFillPolicy.PARTIAL_CANCEL) {
      appendNamedString(result, "fill_policy", command.fillPolicy().name(), false);
    }
    result.append('}');
  }

  private static void appendCancellation(StringBuilder result, OrderCancelCommandV1 command) {
    result.append('{');
    appendNamedString(result, "kind", SessionRuntimeRestoreJournalEntryKindV1.CANCEL.name(), true);
    appendNamedString(result, "account_id", command.accountId(), false);
    appendNamedString(result, "order_id", command.orderId(), false);
    appendNamedLong(result, "expected_version", command.expectedVersion(), false);
    appendNamedString(result, "target_status", command.targetStatus().name(), false);
    appendNamedString(result, "reason_code", command.reasonCode().name(), false);
    appendNamedLong(result, "tick", command.tick(), false);
    appendNamedString(result, "generation_id", command.generationId().value(), false);
    appendNamedString(result, "idempotency_key", command.idempotencyKey(), false);
    appendNamedLong(result, "global_sequence_no", command.globalSequenceNo(), false);
    result.append('}');
  }

  private static void appendProcessing(StringBuilder result, CashTradingTickCommandV1 command) {
    result.append('{');
    appendNamedString(
        result, "kind", SessionRuntimeRestoreJournalEntryKindV1.PROCESS_TICK.name(), true);
    appendNamedString(result, "account_id", command.accountId(), false);
    appendNamedString(result, "order_id", command.orderId(), false);
    appendNamedLong(result, "expected_order_version", command.expectedOrderVersion(), false);
    appendNamedString(result, "generation_id", command.generationId().value(), false);
    appendNamedLong(result, "expected_ledger_version", command.expectedLedgerVersion(), false);
    appendNamedLong(result, "day_id", command.dayId(), false);
    appendNamedLong(result, "tick", command.tick(), false);
    appendNamedString(result, "day_tick_fence", command.dayTickFence().name(), false);
    appendNamedLong(result, "tick_budget_units", command.tickBudgetRemaining().units(), false);
    appendNamedLong(result, "day_budget_units", command.dayBudgetRemaining().units(), false);
    appendNamedLong(result, "lot_size_units", command.lotSize().units(), false);
    appendNamedString(
        result, "participant_liquidity_input_hash", command.participantLiquidityInputHash(), false);
    appendNamedString(result, "market_base_snapshot_hash", command.marketBaseSnapshotHash(), false);
    appendNamedString(result, "transaction_id", command.transactionId(), false);
    appendNamedString(
        result, "transaction_idempotency_key", command.transactionIdempotencyKey(), false);
    appendNamedString(result, "fill_id", command.fillId(), false);
    appendNamedLong(result, "global_sequence_no", command.globalSequenceNo(), false);
    result.append('}');
  }

  private static void appendMarketAdvance(
      StringBuilder result, SessionRuntimeRestoreJournalEntryV1 entry) {
    result.append('{');
    appendNamedString(
        result, "kind", SessionRuntimeRestoreJournalEntryKindV1.ADVANCE_MARKET_TICK.name(), true);
    appendNamedLong(result, "target_tick", entry.marketAdvanceTick().getAsLong(), false);
    if (entry.marketAdvanceAll()) {
      appendNamedString(result, "scope", "ALL", false);
    } else if (entry.marketAdvanceInstrumentId().isPresent()) {
      appendNamedString(result, "scope", "INSTRUMENT", false);
      appendNamedString(result, "instrument_id", entry.marketAdvanceInstrumentId().get(), false);
    }
    result.append('}');
  }

  private static void appendMarketDayOpen(
      StringBuilder result, SessionRuntimeRestoreJournalEntryV1 entry) {
    result.append('{');
    appendNamedString(
        result, "kind", SessionRuntimeRestoreJournalEntryKindV1.OPEN_MARKET_DAY.name(), true);
    appendNamedLong(result, "target_day", entry.marketDayId().getAsLong(), false);
    appendNamedString(result, "bundle_hash", entry.marketDayOpenBundleHash().get(), false);
    result.append('}');
  }

  private static void appendMarketDayClose(
      StringBuilder result, SessionRuntimeRestoreJournalEntryV1 entry) {
    result.append('{');
    appendNamedString(
        result, "kind", SessionRuntimeRestoreJournalEntryKindV1.CLOSE_MARKET_DAY.name(), true);
    appendNamedLong(result, "target_day", entry.marketDayId().getAsLong(), false);
    result.append('}');
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeEntry(Map<String, Object> object) {
    SessionRuntimeRestoreJournalEntryKindV1 kind =
        enumValue(
            SessionRuntimeRestoreJournalEntryKindV1.class, object.get("kind"), "journal kind");
    switch (kind) {
      case SUBMIT:
        return decodeSubmission(object);
      case CANCEL:
        return decodeCancellation(object);
      case PROCESS_TICK:
        return decodeProcessing(object);
      case ADVANCE_MARKET_TICK:
        return decodeMarketAdvance(object);
      case CLOSE_MARKET_DAY:
        return decodeMarketDayClose(object);
      case OPEN_MARKET_DAY:
        return decodeMarketDayOpen(object);
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeSubmission(Map<String, Object> object) {
    boolean hasLeverage = object.containsKey("margin_leverage_half_units");
    boolean hasFillPolicy = object.containsKey("fill_policy");
    requireExactKeys(
        object,
        hasLeverage
            ? hasFillPolicy ? SUBMIT_LEVERAGE_FILL_POLICY_KEYS : SUBMIT_LEVERAGE_KEYS
            : hasFillPolicy ? SUBMIT_FILL_POLICY_KEYS : SUBMIT_KEYS,
        "submission entry");
    MarginLeverageV1 leverage =
        hasLeverage
            ? MarginLeverageV1.ofHalfUnits(
                Math.toIntExact(
                    requireLong(
                        object.get("margin_leverage_half_units"), "margin_leverage_half_units")))
            : MarginLeverageV1.defaults();
    OrderSubmissionCommandV1 command =
        new OrderSubmissionCommandV1(
            requireString(object.get("account_id"), "account_id"),
            requireString(object.get("instrument_id"), "instrument_id"),
            enumValue(OrderType.class, object.get("order_type"), "order_type"),
            enumValue(OrderSide.class, object.get("side"), "side"),
            Quantity.ofUnits(requireLong(object.get("quantity_units"), "quantity_units")),
            optionalPrice(object.get("limit_price_raw"), "limit_price_raw"),
            optionalPrice(object.get("trigger_price_raw"), "trigger_price_raw"),
            optionalRate(object.get("protection_bps"), "protection_bps"),
            enumValue(TimeInForce.class, object.get("time_in_force"), "time_in_force"),
            new GenerationId(requireString(object.get("generation_id"), "generation_id")),
            requireString(object.get("idempotency_key"), "idempotency_key"),
            requireLong(object.get("created_moment"), "created_moment"),
            requireLong(object.get("global_sequence_no"), "global_sequence_no"),
            null,
            leverage,
            hasFillPolicy
                ? enumValue(OrderFillPolicy.class, object.get("fill_policy"), "fill_policy")
                : OrderFillPolicy.PARTIAL_CANCEL);
    return SessionRuntimeRestoreJournalEntryV1.submission(command);
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeCancellation(
      Map<String, Object> object) {
    requireExactKeys(object, CANCEL_KEYS, "cancellation entry");
    OrderCancelCommandV1 command =
        new OrderCancelCommandV1(
            requireString(object.get("account_id"), "account_id"),
            requireString(object.get("order_id"), "order_id"),
            requireLong(object.get("expected_version"), "expected_version"),
            enumValue(OrderStatus.class, object.get("target_status"), "target_status"),
            enumValue(OrderReasonCode.class, object.get("reason_code"), "reason_code"),
            requireLong(object.get("tick"), "tick"),
            new GenerationId(requireString(object.get("generation_id"), "generation_id")),
            requireString(object.get("idempotency_key"), "idempotency_key"),
            requireLong(object.get("global_sequence_no"), "global_sequence_no"));
    return SessionRuntimeRestoreJournalEntryV1.cancellation(command);
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeProcessing(Map<String, Object> object) {
    requireExactKeys(object, PROCESS_KEYS, "processing entry");
    CashTradingTickCommandV1 command =
        new CashTradingTickCommandV1(
            requireString(object.get("account_id"), "account_id"),
            requireString(object.get("order_id"), "order_id"),
            requireLong(object.get("expected_order_version"), "expected_order_version"),
            new GenerationId(requireString(object.get("generation_id"), "generation_id")),
            requireLong(object.get("expected_ledger_version"), "expected_ledger_version"),
            requireLong(object.get("day_id"), "day_id"),
            requireLong(object.get("tick"), "tick"),
            enumValue(
                ExecutionDayTickFenceV1.class, object.get("day_tick_fence"), "day_tick_fence"),
            Quantity.ofUnits(requireLong(object.get("tick_budget_units"), "tick_budget_units")),
            Quantity.ofUnits(requireLong(object.get("day_budget_units"), "day_budget_units")),
            Quantity.ofUnits(requireLong(object.get("lot_size_units"), "lot_size_units")),
            requireString(
                object.get("participant_liquidity_input_hash"), "participant_liquidity_input_hash"),
            requireString(object.get("market_base_snapshot_hash"), "market_base_snapshot_hash"),
            requireString(object.get("transaction_id"), "transaction_id"),
            requireString(object.get("transaction_idempotency_key"), "transaction_idempotency_key"),
            requireString(object.get("fill_id"), "fill_id"),
            requireLong(object.get("global_sequence_no"), "global_sequence_no"));
    return SessionRuntimeRestoreJournalEntryV1.processing(command);
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeMarketAdvance(
      Map<String, Object> object) {
    if (object.keySet().equals(LEGACY_MARKET_ADVANCE_KEYS)) {
      return SessionRuntimeRestoreJournalEntryV1.marketAdvance(
          requireLong(object.get("target_tick"), "target_tick"));
    }
    String scope = requireString(object.get("scope"), "scope");
    long targetTick = requireLong(object.get("target_tick"), "target_tick");
    if ("ALL".equals(scope)) {
      requireExactKeys(object, MARKET_ADVANCE_ALL_KEYS, "all-market advance entry");
      return SessionRuntimeRestoreJournalEntryV1.allMarketsAdvance(targetTick);
    }
    if ("INSTRUMENT".equals(scope)) {
      requireExactKeys(object, MARKET_ADVANCE_INSTRUMENT_KEYS, "instrument market advance entry");
      return SessionRuntimeRestoreJournalEntryV1.marketAdvance(
          requireString(object.get("instrument_id"), "instrument_id"), targetTick);
    }
    throw new IllegalArgumentException("unknown market advance scope");
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeMarketDayOpen(
      Map<String, Object> object) {
    requireExactKeys(object, OPEN_MARKET_DAY_KEYS, "market-day open entry");
    return SessionRuntimeRestoreJournalEntryV1.marketDayOpen(
        requireLong(object.get("target_day"), "target_day"),
        requireString(object.get("bundle_hash"), "bundle_hash"));
  }

  private static SessionRuntimeRestoreJournalEntryV1 decodeMarketDayClose(
      Map<String, Object> object) {
    requireExactKeys(object, CLOSE_MARKET_DAY_KEYS, "market-day close entry");
    return SessionRuntimeRestoreJournalEntryV1.marketDayClose(
        requireLong(object.get("target_day"), "target_day"));
  }

  private static Price optionalPrice(Object value, String label) {
    return value == null ? null : Price.ofRaw(requireLong(value, label));
  }

  private static RateBps optionalRate(Object value, String label) {
    return value == null ? null : RateBps.ofMinorUnits(requireLong(value, label));
  }

  private static <T extends Enum<T>> T enumValue(Class<T> type, Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    try {
      return Enum.valueOf(type, (String) value);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " is invalid", exception);
    }
  }

  private static String requireString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static void requireExactKeys(
      Map<String, Object> object, Set<String> expected, String label) {
    if (!object.keySet().equals(expected)) {
      throw new IllegalArgumentException(label + " schema mismatch");
    }
  }

  private static Set<String> keys(String... values) {
    Set<String> result = new HashSet<String>();
    Collections.addAll(result, values);
    return Collections.unmodifiableSet(result);
  }

  private static void appendNamedString(
      StringBuilder result, String key, String value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    appendString(result, value);
  }

  private static void appendNamedLong(StringBuilder result, String key, long value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':').append(value);
  }

  private static void appendNamedOptionalLong(
      StringBuilder result, String key, Long value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    result.append(value == null ? "null" : value.toString());
  }

  private static void appendString(StringBuilder result, String value) {
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character > 0x7e || character == '"' || character == '\\') {
        throw new IllegalArgumentException(
            "session-runtime journal strings must be quote-free visible ASCII");
      }
      result.append(character);
    }
    result.append('"');
  }
}
