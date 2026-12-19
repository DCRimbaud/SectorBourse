/*
 * 职责：编解码完整 NPC 终止存储快照。
 * 边界：终止事件、价格记录和执行状态必须同代闭合；不符合 canonical 或哈希冲突时 fail closed。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementModeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;

/** 完整 NPC 终止存储快照的严格 canonical codec。 */
final class TerminationStoreSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final int MAX_CANONICAL_CHARS = 64 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "quotes",
          "price_records",
          "plans",
          "queues",
          "batches",
          "cashflows",
          "settlement_entries",
          "state_hash");
  private static final Set<String> QUOTE_KEYS =
      CanonicalSnapshotJson.keys(
          "quote_id",
          "idempotency_key",
          "plan_id",
          "plan_hash",
          "account_id",
          "instrument_id",
          "termination_event_id",
          "termination_event_hash",
          "termination_price_record_id",
          "record_series_id",
          "record_version",
          "record_hash",
          "game_day",
          "collection_end_game_day",
          "sample_window_hash",
          "record_state_generation",
          "settlement_game_day",
          "state_generation",
          "market_evidence_hash",
          "notional_budget_minor_units",
          "remaining_daily_notional_minor_units",
          "fee_policy_hash",
          "fee_policy_version",
          "settlement_fee_rate_ppm",
          "fixed_fee_minor_units",
          "explicit_haircut_minor_units",
          "settlement_mode",
          "budget_policy_version",
          "budget_policy_hash",
          "liquidity_policy_version",
          "liquidity_policy_hash",
          "expires_at_tick",
          "status",
          "reason_code",
          "quote_hash");
  private static final Set<String> PRICE_RECORD_KEYS =
      CanonicalSnapshotJson.keys(
          "record_series_id",
          "record_version",
          "record_id",
          "idempotency_key",
          "instrument_id",
          "termination_event_id",
          "termination_kind",
          "value_kind",
          "game_day",
          "collection_end_game_day",
          "target_window_days",
          "minimum_certified_days",
          "max_latest_snapshot_age_days",
          "max_deferred_collection_days",
          "price_quantum_raw",
          "policy_id",
          "policy_version",
          "policy_hash",
          "algorithm_version",
          "median_rule",
          "samples",
          "sample_window_hash",
          "certified_median_raw",
          "reference_basis",
          "state_generation",
          "status",
          "reason_code",
          "supersedes_record_id",
          "created_tick",
          "certified_tick",
          "record_hash");
  private static final Set<String> SAMPLE_KEYS =
      CanonicalSnapshotJson.keys(
          "snapshot_id",
          "game_day",
          "raw_value",
          "adjusted_value",
          "effective_weight_ppm",
          "source_hash",
          "certification_status");
  private static final Set<String> PLAN_KEYS =
      CanonicalSnapshotJson.keys(
          "plan_id",
          "idempotency_key",
          "plan_policy_version",
          "termination_price_record_id",
          "fee_policy_id",
          "fee_policy_version",
          "fee_policy_hash",
          "settlement_fee_rate_ppm",
          "fixed_fee_minor_units",
          "explicit_haircut_minor_units",
          "settlement_budget_policy_id",
          "settlement_queue_policy_version",
          "settlement_budget_policy_hash",
          "issued_tick",
          "state_generation",
          "plan_hash");
  private static final Set<String> QUEUE_KEYS =
      CanonicalSnapshotJson.keys(
          "queue_id",
          "plan_id",
          "account_id",
          "price_record_id",
          "last_quote_state_generation",
          "last_committed_state_generation",
          "pre_settlement_remaining_units",
          "settled_quantity_units",
          "remaining_quantity_units",
          "next_batch_sequence",
          "last_committed_batch_sequence",
          "last_quote_id",
          "status",
          "queue_hash");
  private static final Set<String> BATCH_KEYS =
      CanonicalSnapshotJson.keys(
          "batch_id",
          "plan_id",
          "quote_id",
          "quote_hash",
          "account_id",
          "batch_sequence",
          "settlement_game_day",
          "state_generation",
          "market_evidence_hash",
          "termination_batch_identity_hash",
          "batch_quantity_units",
          "batch_notional_minor_units",
          "reference_price_raw",
          "cashflow_version",
          "cashflow_payload_hash",
          "settlement_cashflow_id",
          "ledger_transaction_id",
          "idempotency_key",
          "status",
          "batch_hash");
  private static final Set<String> CASHFLOW_KEYS =
      CanonicalSnapshotJson.keys(
          "cashflow_id",
          "idempotency_key",
          "plan_id",
          "quote_id",
          "account_id",
          "termination_price_record_id",
          "plan_hash",
          "quote_hash",
          "termination_batch_identity_hash",
          "batch_sequence",
          "cashflow_version",
          "settlement_game_day",
          "state_generation",
          "settled_quantity_units",
          "reference_price_raw",
          "gross_notional_minor_units",
          "explicit_haircut_minor_units",
          "gross_cashflow_minor_units",
          "carrying_amount_minor_units",
          "termination_fee_minor_units",
          "cash_decrease_minor_units",
          "debt_increase_minor_units",
          "before_position_version",
          "before_position_hash",
          "after_position_version",
          "after_position_hash",
          "ledger_transaction",
          "cashflow_payload_hash");
  private static final Set<String> SETTLEMENT_ENTRY_KEYS =
      CanonicalSnapshotJson.keys("command", "result");
  private static final Set<String> COMMAND_KEYS =
      CanonicalSnapshotJson.keys(
          "idempotency_key",
          "account_id",
          "company_id",
          "instrument_id",
          "plan_id",
          "quote_id",
          "quote_hash",
          "expected_company_state_hash",
          "expected_market_evidence_hash",
          "expected_generation_id",
          "settlement_game_day",
          "state_generation",
          "command_hash");
  private static final Set<String> RESULT_KEYS =
      CanonicalSnapshotJson.keys(
          "status", "batch_id", "cashflow_id", "queue_id", "reason_code", "recovery_evidence");

  private TerminationStoreSnapshotCodec() {}

  static String encode(TerminationStoreSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(32768);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    appendChildArray(result, "quotes", encodeQuotes(snapshot.quotes()));
    appendChildArray(result, "price_records", encodePriceRecords(snapshot.priceRecords()));
    appendChildArray(result, "plans", encodePlans(snapshot.plans()));
    appendChildArray(result, "queues", encodeQueues(snapshot.queues()));
    appendChildArray(result, "batches", encodeBatches(snapshot.batches()));
    appendChildArray(result, "cashflows", encodeCashflows(snapshot.cashflows()));
    appendChildArray(
        result, "settlement_entries", encodeSettlementEntries(snapshot.settlementEntries()));
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  static TerminationStoreSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "termination store snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);

    List<TerminationLiquidityQuoteV1> quotes =
        decodeQuotes(decodeChildArray(root.get("quotes"), "quotes"));
    Map<String, TerminationLiquidityQuoteV1> quoteById = indexQuotes(quotes);
    List<TerminationPriceRecordV1> records =
        decodePriceRecords(decodeChildArray(root.get("price_records"), "price_records"));
    Map<String, TerminationPriceRecordV1> recordById = indexRecords(records);
    List<TerminationExecutionPlanV1> plans =
        decodePlans(decodeChildArray(root.get("plans"), "plans"), recordById);
    Map<String, TerminationExecutionPlanV1> planById = indexPlans(plans);
    validateQuoteReferences(quotes, planById, recordById);
    List<TerminationExecutionQueueV1> queues =
        decodeQueues(decodeChildArray(root.get("queues"), "queues"), planById, recordById);
    Map<String, TerminationExecutionQueueV1> queueById = indexQueues(queues);
    List<TerminationExecutionBatchV1> batches =
        decodeBatches(decodeChildArray(root.get("batches"), "batches"), planById, quoteById);
    Map<String, TerminationExecutionBatchV1> batchById = indexBatches(batches);
    List<SettlementCashflowV1> cashflows =
        decodeCashflows(
            decodeChildArray(root.get("cashflows"), "cashflows"), planById, recordById, quoteById);
    Map<String, SettlementCashflowV1> cashflowById = indexCashflows(cashflows);
    List<TerminationStoreSnapshotV1.SettlementEntryV1> entries =
        decodeSettlementEntries(
            decodeChildArray(root.get("settlement_entries"), "settlement_entries"),
            planById,
            queueById,
            batchById,
            cashflowById,
            quoteById);
    TerminationStoreSnapshotV1 decoded =
        new TerminationStoreSnapshotV1(records, plans, entries, queues, batches, cashflows, quotes);
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("termination store snapshot hash mismatch");
    }
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("termination store snapshot is not canonical");
    }
    return decoded;
  }

  private static void appendChildArray(StringBuilder result, String key, List<String> children) {
    CanonicalSnapshotJson.appendKey(result, key, false);
    result.append('[');
    boolean first = true;
    for (String child : children) {
      if (!first) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(result, child);
      first = false;
    }
    result.append(']');
  }

  private static void appendRawChildArray(StringBuilder result, String key, List<String> children) {
    CanonicalSnapshotJson.appendKey(result, key, false);
    result.append('[');
    boolean first = true;
    for (String child : children) {
      if (!first) {
        result.append(',');
      }
      result.append(child);
      first = false;
    }
    result.append(']');
  }

  private static List<String> decodeChildArray(Object value, String label) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, label);
    List<String> result = new ArrayList<String>(values.size());
    for (Object child : values) {
      result.add(CanonicalSnapshotJson.requireString(child, label + " entry"));
    }
    return result;
  }

  private static List<String> encodeQuotes(List<TerminationLiquidityQuoteV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationLiquidityQuoteV1 value : values) {
      result.add(encodeQuote(value));
    }
    return result;
  }

  private static List<String> encodePriceRecords(List<TerminationPriceRecordV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationPriceRecordV1 value : values) {
      result.add(encodePriceRecord(value));
    }
    return result;
  }

  private static List<String> encodePlans(List<TerminationExecutionPlanV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationExecutionPlanV1 value : values) {
      result.add(encodePlan(value));
    }
    return result;
  }

  private static List<String> encodeQueues(List<TerminationExecutionQueueV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationExecutionQueueV1 value : values) {
      result.add(encodeQueue(value));
    }
    return result;
  }

  private static List<String> encodeBatches(List<TerminationExecutionBatchV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationExecutionBatchV1 value : values) {
      result.add(encodeBatch(value));
    }
    return result;
  }

  private static List<String> encodeCashflows(List<SettlementCashflowV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (SettlementCashflowV1 value : values) {
      result.add(encodeCashflow(value));
    }
    return result;
  }

  private static List<String> encodeSettlementEntries(
      List<TerminationStoreSnapshotV1.SettlementEntryV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationStoreSnapshotV1.SettlementEntryV1 value : values) {
      result.add(encodeSettlementEntry(value));
    }
    return result;
  }

  private static String encodeQuote(TerminationLiquidityQuoteV1 value) {
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "quote_id", value.quoteId(), true);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", value.idempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "plan_id", value.planId(), false);
    CanonicalSnapshotJson.appendString(result, "plan_hash", value.planHash(), false);
    CanonicalSnapshotJson.appendString(result, "account_id", value.accountId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", value.instrumentId(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_event_id", value.terminationEventId(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_event_hash", value.terminationEventHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_price_record_id", value.terminationPriceRecordId(), false);
    CanonicalSnapshotJson.appendString(result, "record_series_id", value.recordSeriesId(), false);
    CanonicalSnapshotJson.appendInt(result, "record_version", value.recordVersion(), false);
    CanonicalSnapshotJson.appendString(result, "record_hash", value.recordHash(), false);
    CanonicalSnapshotJson.appendLong(result, "game_day", value.gameDay(), false);
    CanonicalSnapshotJson.appendLong(
        result, "collection_end_game_day", value.collectionEndGameDay(), false);
    CanonicalSnapshotJson.appendString(
        result, "sample_window_hash", value.sampleWindowHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "record_state_generation", value.recordStateGeneration(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settlement_game_day", value.settlementGameDay(), false);
    CanonicalSnapshotJson.appendLong(result, "state_generation", value.stateGeneration(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_evidence_hash", value.marketEvidenceHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "notional_budget_minor_units", value.notionalBudget().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "remaining_daily_notional_minor_units",
        value.remainingDailyNotional().minorUnits(),
        false);
    CanonicalSnapshotJson.appendString(result, "fee_policy_hash", value.feePolicyHash(), false);
    CanonicalSnapshotJson.appendInt(result, "fee_policy_version", value.feePolicyVersion(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settlement_fee_rate_ppm", value.settlementFeeRate().ppm(), false);
    CanonicalSnapshotJson.appendLong(
        result, "fixed_fee_minor_units", value.fixedFee().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "explicit_haircut_minor_units",
        value.explicitTerminationHaircut().minorUnits(),
        false);
    CanonicalSnapshotJson.appendString(
        result, "settlement_mode", value.settlementMode().name(), false);
    CanonicalSnapshotJson.appendInt(
        result, "budget_policy_version", value.budgetPolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "budget_policy_hash", value.budgetPolicyHash(), false);
    CanonicalSnapshotJson.appendInt(
        result, "liquidity_policy_version", value.liquidityPolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "liquidity_policy_hash", value.liquidityPolicyHash(), false);
    CanonicalSnapshotJson.appendLong(result, "expires_at_tick", value.expiresAtTick(), false);
    CanonicalSnapshotJson.appendString(result, "status", value.status().name(), false);
    CanonicalSnapshotJson.appendString(result, "reason_code", value.reasonCode(), false);
    CanonicalSnapshotJson.appendString(result, "quote_hash", value.quoteHash(), false);
    result.append('}');
    return result.toString();
  }

  private static String encodePriceRecord(TerminationPriceRecordV1 value) {
    StringBuilder result = new StringBuilder(8192);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "record_series_id", value.recordSeriesId(), true);
    CanonicalSnapshotJson.appendInt(result, "record_version", value.recordVersion(), false);
    CanonicalSnapshotJson.appendString(result, "record_id", value.recordId(), false);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", value.idempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", value.instrumentId(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_event_id", value.terminationEventId(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_kind", value.terminationKind().name(), false);
    CanonicalSnapshotJson.appendString(result, "value_kind", value.valueKind().name(), false);
    CanonicalSnapshotJson.appendLong(result, "game_day", value.gameDay(), false);
    CanonicalSnapshotJson.appendLong(
        result, "collection_end_game_day", value.collectionEndGameDay(), false);
    CanonicalSnapshotJson.appendInt(result, "target_window_days", value.targetWindowDays(), false);
    CanonicalSnapshotJson.appendInt(
        result, "minimum_certified_days", value.minimumCertifiedDays(), false);
    CanonicalSnapshotJson.appendInt(
        result, "max_latest_snapshot_age_days", value.maxLatestSnapshotAgeDays(), false);
    CanonicalSnapshotJson.appendInt(
        result, "max_deferred_collection_days", value.maxDeferredCollectionDays(), false);
    CanonicalSnapshotJson.appendLong(
        result, "price_quantum_raw", value.priceQuantum().raw(), false);
    CanonicalSnapshotJson.appendString(result, "policy_id", value.policyId(), false);
    CanonicalSnapshotJson.appendInt(result, "policy_version", value.policyVersion(), false);
    CanonicalSnapshotJson.appendString(result, "policy_hash", value.policyHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "algorithm_version", value.algorithmVersion(), false);
    CanonicalSnapshotJson.appendString(result, "median_rule", value.medianRule().name(), false);
    appendRawChildArray(result, "samples", encodeSamples(value.selectedSamples()));
    CanonicalSnapshotJson.appendString(
        result, "sample_window_hash", value.sampleWindowHash(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "certified_median_raw",
        value.certifiedMedian().isPresent()
            ? Long.valueOf(value.certifiedMedian().get().raw())
            : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "reference_basis",
        value.referenceBasis().isPresent() ? value.referenceBasis().get().name() : null,
        false);
    CanonicalSnapshotJson.appendLong(result, "state_generation", value.stateGeneration(), false);
    CanonicalSnapshotJson.appendString(result, "status", value.status().name(), false);
    CanonicalSnapshotJson.appendString(result, "reason_code", value.reasonCode().name(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "supersedes_record_id",
        value.supersedesRecordId().isPresent() ? value.supersedesRecordId().get() : null,
        false);
    CanonicalSnapshotJson.appendLong(result, "created_tick", value.createdTick(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "certified_tick",
        value.certifiedTick().isPresent() ? Long.valueOf(value.certifiedTick().getAsLong()) : null,
        false);
    CanonicalSnapshotJson.appendString(result, "record_hash", value.recordHash(), false);
    result.append('}');
    return result.toString();
  }

  private static List<String> encodeSamples(List<TerminationPriceSampleV1> values) {
    List<String> result = new ArrayList<String>(values.size());
    for (TerminationPriceSampleV1 value : values) {
      StringBuilder child = new StringBuilder(1024);
      child.append('{');
      CanonicalSnapshotJson.appendString(child, "snapshot_id", value.snapshotId(), true);
      CanonicalSnapshotJson.appendLong(child, "game_day", value.gameDay(), false);
      CanonicalSnapshotJson.appendLong(child, "raw_value", value.rawValue().raw(), false);
      CanonicalSnapshotJson.appendLong(child, "adjusted_value", value.adjustedValue().raw(), false);
      CanonicalSnapshotJson.appendLong(
          child, "effective_weight_ppm", value.effectiveWeight().ppm(), false);
      CanonicalSnapshotJson.appendString(child, "source_hash", value.sourceHash(), false);
      CanonicalSnapshotJson.appendString(
          child, "certification_status", value.certificationStatus().name(), false);
      child.append('}');
      result.add(child.toString());
    }
    return result;
  }

  private static String encodePlan(TerminationExecutionPlanV1 value) {
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "plan_id", value.planId(), true);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", value.idempotencyKey(), false);
    CanonicalSnapshotJson.appendInt(
        result, "plan_policy_version", value.planPolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_price_record_id", value.terminationPriceRecordId(), false);
    CanonicalSnapshotJson.appendString(result, "fee_policy_id", value.feePolicyId(), false);
    CanonicalSnapshotJson.appendInt(result, "fee_policy_version", value.feePolicyVersion(), false);
    CanonicalSnapshotJson.appendString(result, "fee_policy_hash", value.feePolicyHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settlement_fee_rate_ppm", value.settlementFeeRate().ppm(), false);
    CanonicalSnapshotJson.appendLong(
        result, "fixed_fee_minor_units", value.fixedFee().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "explicit_haircut_minor_units",
        value.explicitTerminationHaircut().minorUnits(),
        false);
    CanonicalSnapshotJson.appendString(
        result, "settlement_budget_policy_id", value.settlementBudgetPolicyId(), false);
    CanonicalSnapshotJson.appendInt(
        result, "settlement_queue_policy_version", value.settlementQueuePolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "settlement_budget_policy_hash", value.settlementBudgetPolicyHash(), false);
    CanonicalSnapshotJson.appendLong(result, "issued_tick", value.issuedTick(), false);
    CanonicalSnapshotJson.appendLong(result, "state_generation", value.stateGeneration(), false);
    CanonicalSnapshotJson.appendString(result, "plan_hash", value.planHash(), false);
    result.append('}');
    return result.toString();
  }

  private static String encodeQueue(TerminationExecutionQueueV1 value) {
    StringBuilder result = new StringBuilder(2560);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "queue_id", value.queueId(), true);
    CanonicalSnapshotJson.appendString(result, "plan_id", value.plan().planId(), false);
    CanonicalSnapshotJson.appendString(result, "account_id", value.accountId(), false);
    CanonicalSnapshotJson.appendString(result, "price_record_id", value.priceRecordId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "last_quote_state_generation", value.lastQuoteStateGeneration(), false);
    CanonicalSnapshotJson.appendLong(
        result, "last_committed_state_generation", value.lastCommittedStateGeneration(), false);
    CanonicalSnapshotJson.appendLong(
        result, "pre_settlement_remaining_units", value.preSettlementRemaining().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settled_quantity_units", value.settledQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "remaining_quantity_units", value.remainingQuantity().units(), false);
    CanonicalSnapshotJson.appendInt(
        result, "next_batch_sequence", value.nextBatchSequence(), false);
    CanonicalSnapshotJson.appendInt(
        result, "last_committed_batch_sequence", value.lastCommittedBatchSequence(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "last_quote_id",
        value.lastQuoteId().isPresent() ? value.lastQuoteId().get() : null,
        false);
    CanonicalSnapshotJson.appendString(result, "status", value.status().name(), false);
    CanonicalSnapshotJson.appendString(result, "queue_hash", value.queueHash(), false);
    result.append('}');
    return result.toString();
  }

  private static String encodeBatch(TerminationExecutionBatchV1 value) {
    StringBuilder result = new StringBuilder(3072);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "batch_id", value.batchId(), true);
    CanonicalSnapshotJson.appendString(result, "plan_id", value.plan().planId(), false);
    CanonicalSnapshotJson.appendString(result, "quote_id", value.quoteId(), false);
    CanonicalSnapshotJson.appendString(result, "quote_hash", value.quoteHash(), false);
    CanonicalSnapshotJson.appendString(result, "account_id", value.accountId(), false);
    CanonicalSnapshotJson.appendInt(result, "batch_sequence", value.batchSequence(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settlement_game_day", value.settlementGameDay(), false);
    CanonicalSnapshotJson.appendLong(result, "state_generation", value.stateGeneration(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_evidence_hash", value.marketEvidenceHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_batch_identity_hash", value.terminationBatchIdentityHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "batch_quantity_units", value.batchQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "batch_notional_minor_units", value.batchNotional().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "reference_price_raw", value.referencePrice().raw(), false);
    CanonicalSnapshotJson.appendInt(result, "cashflow_version", value.cashflowVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "cashflow_payload_hash", value.cashflowPayloadHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "settlement_cashflow_id", value.settlementCashflowId(), false);
    CanonicalSnapshotJson.appendString(
        result, "ledger_transaction_id", value.ledgerTransactionId(), false);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", value.idempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "status", value.status().name(), false);
    CanonicalSnapshotJson.appendString(result, "batch_hash", value.batchHash(), false);
    result.append('}');
    return result.toString();
  }

  private static String encodeCashflow(SettlementCashflowV1 value) {
    StringBuilder result = new StringBuilder(5120);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "cashflow_id", value.cashflowId(), true);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", value.idempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "plan_id", value.planId(), false);
    CanonicalSnapshotJson.appendString(result, "quote_id", value.quoteId(), false);
    CanonicalSnapshotJson.appendString(result, "account_id", value.accountId(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_price_record_id", value.terminationPriceRecordId(), false);
    CanonicalSnapshotJson.appendString(result, "plan_hash", value.planHash(), false);
    CanonicalSnapshotJson.appendString(result, "quote_hash", value.quoteHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "termination_batch_identity_hash", value.terminationBatchIdentityHash(), false);
    CanonicalSnapshotJson.appendInt(result, "batch_sequence", value.batchSequence(), false);
    CanonicalSnapshotJson.appendInt(result, "cashflow_version", value.cashflowVersion(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settlement_game_day", value.settlementGameDay(), false);
    CanonicalSnapshotJson.appendLong(result, "state_generation", value.stateGeneration(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settled_quantity_units", value.settledQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "reference_price_raw", value.referencePrice().raw(), false);
    appendMoney(result, "gross_notional_minor_units", value.grossNotional(), false);
    appendMoney(result, "explicit_haircut_minor_units", value.explicitHaircut(), false);
    appendMoney(result, "gross_cashflow_minor_units", value.grossCashflow(), false);
    appendMoney(result, "carrying_amount_minor_units", value.carryingAmount(), false);
    appendMoney(result, "termination_fee_minor_units", value.terminationFee(), false);
    appendMoney(result, "cash_decrease_minor_units", value.cashDecrease(), false);
    appendMoney(result, "debt_increase_minor_units", value.debtIncrease(), false);
    CanonicalSnapshotJson.appendLong(
        result, "before_position_version", value.beforePositionVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "before_position_hash", value.beforePositionHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "after_position_version", value.afterPositionVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "after_position_hash", value.afterPositionHash(), false);
    CanonicalSnapshotJson.appendKey(result, "ledger_transaction", false);
    StringBuilder transaction = new StringBuilder(2048);
    RuntimeLedgerSnapshotCodec.appendTransaction(transaction, value.ledgerTransaction());
    CanonicalSnapshotJson.appendStringValue(result, transaction.toString());
    CanonicalSnapshotJson.appendString(
        result, "cashflow_payload_hash", value.cashflowPayloadHash(), false);
    result.append('}');
    return result.toString();
  }

  private static void appendMoney(StringBuilder result, String key, Money value, boolean first) {
    CanonicalSnapshotJson.appendLong(result, key, value.minorUnits(), first);
  }

  private static String encodeSettlementEntry(TerminationStoreSnapshotV1.SettlementEntryV1 value) {
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "command", encodeCommand(value.command()), true);
    CanonicalSnapshotJson.appendString(result, "result", encodeResult(value.result()), false);
    result.append('}');
    return result.toString();
  }

  private static String encodeCommand(TerminationSettlementCommandV1 value) {
    StringBuilder result = new StringBuilder(2048);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "idempotency_key", value.idempotencyKey(), true);
    CanonicalSnapshotJson.appendString(result, "account_id", value.accountId(), false);
    CanonicalSnapshotJson.appendString(result, "company_id", value.companyId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", value.instrumentId(), false);
    CanonicalSnapshotJson.appendString(result, "plan_id", value.planId(), false);
    CanonicalSnapshotJson.appendString(result, "quote_id", value.quoteId(), false);
    CanonicalSnapshotJson.appendString(result, "quote_hash", value.quoteHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "expected_company_state_hash", value.expectedCompanyStateHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "expected_market_evidence_hash", value.expectedMarketEvidenceHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "expected_generation_id", value.expectedGenerationId().value(), false);
    CanonicalSnapshotJson.appendLong(
        result, "settlement_game_day", value.settlementGameDay(), false);
    CanonicalSnapshotJson.appendLong(result, "state_generation", value.stateGeneration(), false);
    CanonicalSnapshotJson.appendString(result, "command_hash", value.commandHash(), false);
    result.append('}');
    return result.toString();
  }

  private static String encodeResult(TerminationSettlementResultV1 value) {
    StringBuilder result = new StringBuilder(2048);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "status", value.status().name(), true);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "batch_id",
        value.batch().isPresent() ? value.batch().get().batchId() : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "cashflow_id",
        value.cashflow().isPresent() ? value.cashflow().get().cashflowId() : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "queue_id",
        value.queue().isPresent() ? value.queue().get().queueId() : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "reason_code",
        value.reasonCode().isPresent() ? value.reasonCode().get().name() : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "recovery_evidence",
        value.recoveryEvidence().isPresent() ? value.recoveryEvidence().get() : null,
        false);
    result.append('}');
    return result.toString();
  }

  private static List<TerminationLiquidityQuoteV1> decodeQuotes(List<String> values) {
    List<TerminationLiquidityQuoteV1> result =
        new ArrayList<TerminationLiquidityQuoteV1>(values.size());
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(object, QUOTE_KEYS, "termination liquidity quote");
      TerminationLiquidityQuoteV1 quote =
          new TerminationLiquidityQuoteV1(
              CanonicalSnapshotJson.requireString(object.get("quote_id"), "quote_id"),
              CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
              CanonicalSnapshotJson.requireString(object.get("plan_id"), "plan_id"),
              CanonicalSnapshotJson.requireString(object.get("plan_hash"), "plan_hash"),
              CanonicalSnapshotJson.requireString(object.get("account_id"), "account_id"),
              CanonicalSnapshotJson.requireString(object.get("instrument_id"), "instrument_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("termination_event_id"), "termination_event_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("termination_event_hash"), "termination_event_hash"),
              CanonicalSnapshotJson.requireString(
                  object.get("termination_price_record_id"), "termination_price_record_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("record_series_id"), "record_series_id"),
              CanonicalSnapshotJson.requireInt(object.get("record_version"), "record_version"),
              CanonicalSnapshotJson.requireString(object.get("record_hash"), "record_hash"),
              CanonicalSnapshotJson.requireLong(object.get("game_day"), "game_day"),
              CanonicalSnapshotJson.requireLong(
                  object.get("collection_end_game_day"), "collection_end_game_day"),
              CanonicalSnapshotJson.requireString(
                  object.get("sample_window_hash"), "sample_window_hash"),
              CanonicalSnapshotJson.requireLong(
                  object.get("record_state_generation"), "record_state_generation"),
              CanonicalSnapshotJson.requireLong(
                  object.get("settlement_game_day"), "settlement_game_day"),
              CanonicalSnapshotJson.requireLong(object.get("state_generation"), "state_generation"),
              CanonicalSnapshotJson.requireString(
                  object.get("market_evidence_hash"), "market_evidence_hash"),
              money(object.get("notional_budget_minor_units"), "notional_budget_minor_units"),
              money(
                  object.get("remaining_daily_notional_minor_units"),
                  "remaining_daily_notional_minor_units"),
              CanonicalSnapshotJson.requireString(object.get("fee_policy_hash"), "fee_policy_hash"),
              CanonicalSnapshotJson.requireInt(
                  object.get("fee_policy_version"), "fee_policy_version"),
              RatePpm.ofUnitInterval(
                  CanonicalSnapshotJson.requireLong(
                      object.get("settlement_fee_rate_ppm"), "settlement_fee_rate_ppm")),
              money(object.get("fixed_fee_minor_units"), "fixed_fee_minor_units"),
              RateBps.ofMinorUnits(
                  CanonicalSnapshotJson.requireLong(
                      object.get("explicit_haircut_minor_units"), "explicit_haircut_minor_units")),
              enumValue(
                  TerminationSettlementModeV1.class,
                  object.get("settlement_mode"),
                  "settlement_mode"),
              CanonicalSnapshotJson.requireInt(
                  object.get("budget_policy_version"), "budget_policy_version"),
              CanonicalSnapshotJson.requireString(
                  object.get("budget_policy_hash"), "budget_policy_hash"),
              CanonicalSnapshotJson.requireInt(
                  object.get("liquidity_policy_version"), "liquidity_policy_version"),
              CanonicalSnapshotJson.requireString(
                  object.get("liquidity_policy_hash"), "liquidity_policy_hash"),
              CanonicalSnapshotJson.requireLong(object.get("expires_at_tick"), "expires_at_tick"),
              enumValue(
                  TerminationLiquidityQuoteStatusV1.class, object.get("status"), "quote status"),
              CanonicalSnapshotJson.requireString(object.get("reason_code"), "reason_code"));
      if (!quote
          .quoteHash()
          .equals(CanonicalSnapshotJson.requireString(object.get("quote_hash"), "quote_hash"))) {
        throw new IllegalArgumentException("termination quote hash mismatch");
      }
      result.add(quote);
    }
    return result;
  }

  private static Map<String, TerminationLiquidityQuoteV1> indexQuotes(
      List<TerminationLiquidityQuoteV1> values) {
    Map<String, TerminationLiquidityQuoteV1> result =
        new TreeMap<String, TerminationLiquidityQuoteV1>();
    for (TerminationLiquidityQuoteV1 value : values) {
      if (result.put(value.quoteId(), value) != null) {
        throw new IllegalArgumentException("duplicate termination quote");
      }
    }
    return result;
  }

  private static List<TerminationPriceRecordV1> decodePriceRecords(List<String> values) {
    List<TerminationPriceRecordV1> result = new ArrayList<TerminationPriceRecordV1>(values.size());
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(object, PRICE_RECORD_KEYS, "termination price record");
      List<TerminationPriceSampleV1> samples =
          decodeSamples(CanonicalSnapshotJson.requireArray(object.get("samples"), "samples"));
      Long certifiedMedianRaw =
          CanonicalSnapshotJson.optionalLong(
              object.get("certified_median_raw"), "certified_median_raw");
      String referenceBasis =
          CanonicalSnapshotJson.optionalString(object.get("reference_basis"), "reference_basis");
      Long certifiedTick =
          CanonicalSnapshotJson.optionalLong(object.get("certified_tick"), "certified_tick");
      String supersedes =
          CanonicalSnapshotJson.optionalString(
              object.get("supersedes_record_id"), "supersedes_record_id");
      TerminationPriceRecordV1 record =
          new TerminationPriceRecordV1(
              CanonicalSnapshotJson.requireString(
                  object.get("record_series_id"), "record_series_id"),
              CanonicalSnapshotJson.requireInt(object.get("record_version"), "record_version"),
              CanonicalSnapshotJson.requireString(object.get("record_id"), "record_id"),
              CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
              CanonicalSnapshotJson.requireString(object.get("instrument_id"), "instrument_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("termination_event_id"), "termination_event_id"),
              enumValue(
                  TerminationKindV1.class, object.get("termination_kind"), "termination_kind"),
              enumValue(TerminationValueKindV1.class, object.get("value_kind"), "value_kind"),
              CanonicalSnapshotJson.requireLong(object.get("game_day"), "game_day"),
              CanonicalSnapshotJson.requireLong(
                  object.get("collection_end_game_day"), "collection_end_game_day"),
              CanonicalSnapshotJson.requireInt(
                  object.get("target_window_days"), "target_window_days"),
              CanonicalSnapshotJson.requireInt(
                  object.get("minimum_certified_days"), "minimum_certified_days"),
              CanonicalSnapshotJson.requireInt(
                  object.get("max_latest_snapshot_age_days"), "max_latest_snapshot_age_days"),
              CanonicalSnapshotJson.requireInt(
                  object.get("max_deferred_collection_days"), "max_deferred_collection_days"),
              price(object.get("price_quantum_raw"), "price_quantum_raw"),
              CanonicalSnapshotJson.requireString(object.get("policy_id"), "policy_id"),
              CanonicalSnapshotJson.requireInt(object.get("policy_version"), "policy_version"),
              CanonicalSnapshotJson.requireString(object.get("policy_hash"), "policy_hash"),
              CanonicalSnapshotJson.requireString(
                  object.get("algorithm_version"), "algorithm_version"),
              enumValue(TerminationMedianRuleV1.class, object.get("median_rule"), "median_rule"),
              samples,
              CanonicalSnapshotJson.requireString(
                  object.get("sample_window_hash"), "sample_window_hash"),
              certifiedMedianRaw == null ? null : Price.ofRaw(certifiedMedianRaw.longValue()),
              referenceBasis == null ? null : TerminationReferenceBasisV1.valueOf(referenceBasis),
              CanonicalSnapshotJson.requireLong(object.get("state_generation"), "state_generation"),
              enumValue(TerminationPriceStatusV1.class, object.get("status"), "price status"),
              enumValue(
                  TerminationPriceReasonCodeV1.class,
                  object.get("reason_code"),
                  "price reason_code"),
              supersedes,
              CanonicalSnapshotJson.requireLong(object.get("created_tick"), "created_tick"),
              certifiedTick == null ? -1L : certifiedTick.longValue());
      if (!record
          .recordHash()
          .equals(CanonicalSnapshotJson.requireString(object.get("record_hash"), "record_hash"))) {
        throw new IllegalArgumentException("termination price record hash mismatch");
      }
      result.add(record);
    }
    return result;
  }

  private static List<TerminationPriceSampleV1> decodeSamples(List<Object> values) {
    List<TerminationPriceSampleV1> result = new ArrayList<TerminationPriceSampleV1>(values.size());
    for (Object value : values) {
      Map<String, Object> object = CanonicalSnapshotJson.requireObject(value, "price sample");
      CanonicalSnapshotJson.requireExactKeys(object, SAMPLE_KEYS, "termination price sample");
      result.add(
          new TerminationPriceSampleV1(
              CanonicalSnapshotJson.requireString(object.get("snapshot_id"), "snapshot_id"),
              CanonicalSnapshotJson.requireLong(object.get("game_day"), "game_day"),
              price(object.get("raw_value"), "raw_value"),
              price(object.get("adjusted_value"), "adjusted_value"),
              RatePpm.ofUnitInterval(
                  CanonicalSnapshotJson.requireLong(
                      object.get("effective_weight_ppm"), "effective_weight_ppm")),
              CanonicalSnapshotJson.requireString(object.get("source_hash"), "source_hash"),
              enumValue(
                  TerminationPriceSampleStatusV1.class,
                  object.get("certification_status"),
                  "certification_status")));
    }
    return result;
  }

  private static Map<String, TerminationPriceRecordV1> indexRecords(
      List<TerminationPriceRecordV1> values) {
    Map<String, TerminationPriceRecordV1> result = new TreeMap<String, TerminationPriceRecordV1>();
    for (TerminationPriceRecordV1 value : values) {
      if (result.put(value.recordId(), value) != null) {
        throw new IllegalArgumentException("duplicate termination price record");
      }
    }
    return result;
  }

  private static List<TerminationExecutionPlanV1> decodePlans(
      List<String> values, Map<String, TerminationPriceRecordV1> records) {
    List<TerminationExecutionPlanV1> result =
        new ArrayList<TerminationExecutionPlanV1>(values.size());
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(object, PLAN_KEYS, "termination execution plan");
      String recordId =
          CanonicalSnapshotJson.requireString(
              object.get("termination_price_record_id"), "termination_price_record_id");
      TerminationPriceRecordV1 record = required(records, recordId, "termination price record");
      TerminationFeePolicyV1 feePolicy =
          new TerminationFeePolicyV1(
              CanonicalSnapshotJson.requireString(object.get("fee_policy_id"), "fee_policy_id"),
              CanonicalSnapshotJson.requireInt(
                  object.get("fee_policy_version"), "fee_policy_version"),
              RatePpm.ofUnitInterval(
                  CanonicalSnapshotJson.requireLong(
                      object.get("settlement_fee_rate_ppm"), "settlement_fee_rate_ppm")),
              money(object.get("fixed_fee_minor_units"), "fixed_fee_minor_units"),
              RateBps.ofMinorUnits(
                  CanonicalSnapshotJson.requireLong(
                      object.get("explicit_haircut_minor_units"), "explicit_haircut_minor_units")));
      if (!feePolicy
          .feePolicyHash()
          .equals(
              CanonicalSnapshotJson.requireString(
                  object.get("fee_policy_hash"), "fee_policy_hash"))) {
        throw new IllegalArgumentException("termination fee policy hash mismatch");
      }
      TerminationExecutionPlanV1 plan =
          new TerminationExecutionPlanV1(
              CanonicalSnapshotJson.requireString(object.get("plan_id"), "plan_id"),
              CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
              CanonicalSnapshotJson.requireInt(
                  object.get("plan_policy_version"), "plan_policy_version"),
              record,
              feePolicy,
              CanonicalSnapshotJson.requireString(
                  object.get("settlement_budget_policy_id"), "settlement_budget_policy_id"),
              CanonicalSnapshotJson.requireInt(
                  object.get("settlement_queue_policy_version"), "settlement_queue_policy_version"),
              CanonicalSnapshotJson.requireString(
                  object.get("settlement_budget_policy_hash"), "settlement_budget_policy_hash"),
              CanonicalSnapshotJson.requireLong(object.get("issued_tick"), "issued_tick"),
              CanonicalSnapshotJson.requireLong(
                  object.get("state_generation"), "state_generation"));
      if (!plan.planHash()
          .equals(CanonicalSnapshotJson.requireString(object.get("plan_hash"), "plan_hash"))) {
        throw new IllegalArgumentException("termination plan hash mismatch");
      }
      result.add(plan);
    }
    return result;
  }

  private static Map<String, TerminationExecutionPlanV1> indexPlans(
      List<TerminationExecutionPlanV1> values) {
    Map<String, TerminationExecutionPlanV1> result =
        new TreeMap<String, TerminationExecutionPlanV1>();
    for (TerminationExecutionPlanV1 value : values) {
      if (result.put(value.planId(), value) != null) {
        throw new IllegalArgumentException("duplicate termination plan");
      }
    }
    return result;
  }

  private static void validateQuoteReferences(
      List<TerminationLiquidityQuoteV1> quotes,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationPriceRecordV1> records) {
    Set<String> identities = new java.util.TreeSet<String>();
    for (TerminationLiquidityQuoteV1 quote : quotes) {
      TerminationExecutionPlanV1 plan = required(plans, quote.planId(), "termination plan");
      TerminationPriceRecordV1 record =
          required(records, quote.terminationPriceRecordId(), "termination price record");
      String identity =
          quote.planId()
              + "\u0000"
              + quote.planHash()
              + "\u0000"
              + quote.accountId()
              + "\u0000"
              + quote.settlementGameDay()
              + "\u0000"
              + quote.stateGeneration();
      if (!identities.add(identity)
          || !quote.planHash().equals(plan.planHash())
          || !quote.instrumentId().equals(plan.instrumentId())
          || !quote.terminationEventId().equals(plan.terminationEventId())
          || !quote.terminationPriceRecordId().equals(plan.terminationPriceRecordId())
          || !quote.recordSeriesId().equals(record.recordSeriesId())
          || quote.recordVersion() != record.recordVersion()
          || !quote.recordHash().equals(record.recordHash())
          || !quote.terminationEventId().equals(record.terminationEventId())
          || !quote.instrumentId().equals(record.instrumentId())
          || quote.gameDay() != record.gameDay()
          || quote.collectionEndGameDay() != record.collectionEndGameDay()
          || !quote.sampleWindowHash().equals(record.sampleWindowHash())
          || quote.recordStateGeneration() != record.stateGeneration()
          || !quote.feePolicyHash().equals(plan.feePolicyHash())
          || quote.feePolicyVersion() != plan.feePolicyVersion()
          || quote.settlementFeeRate().ppm() != plan.settlementFeeRate().ppm()
          || !quote.fixedFee().equals(plan.fixedFee())
          || quote.explicitTerminationHaircut().minorUnits()
              != plan.explicitTerminationHaircut().minorUnits()
          || quote.settlementMode() != plan.settlementMode()
          || quote.budgetPolicyVersion() != plan.settlementQueuePolicyVersion()
          || !quote.budgetPolicyHash().equals(plan.settlementBudgetPolicyHash())) {
        throw new IllegalArgumentException("termination quote references do not close");
      }
    }
  }

  private static List<TerminationExecutionQueueV1> decodeQueues(
      List<String> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationPriceRecordV1> records) {
    List<TerminationExecutionQueueV1> result =
        new ArrayList<TerminationExecutionQueueV1>(values.size());
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(object, QUEUE_KEYS, "termination execution queue");
      TerminationExecutionPlanV1 plan =
          required(
              plans,
              CanonicalSnapshotJson.requireString(object.get("plan_id"), "plan_id"),
              "termination plan");
      TerminationPriceRecordV1 record =
          required(
              records,
              CanonicalSnapshotJson.requireString(object.get("price_record_id"), "price_record_id"),
              "termination price record");
      String lastQuoteId =
          CanonicalSnapshotJson.optionalString(object.get("last_quote_id"), "last_quote_id");
      TerminationExecutionQueueV1 queue =
          new TerminationExecutionQueueV1(
              CanonicalSnapshotJson.requireString(object.get("queue_id"), "queue_id"),
              plan.reference(),
              CanonicalSnapshotJson.requireString(object.get("account_id"), "account_id"),
              record,
              CanonicalSnapshotJson.requireLong(
                  object.get("last_quote_state_generation"), "last_quote_state_generation"),
              CanonicalSnapshotJson.requireLong(
                  object.get("last_committed_state_generation"), "last_committed_state_generation"),
              quantity(
                  object.get("pre_settlement_remaining_units"), "pre_settlement_remaining_units"),
              quantity(object.get("settled_quantity_units"), "settled_quantity_units"),
              quantity(object.get("remaining_quantity_units"), "remaining_quantity_units"),
              CanonicalSnapshotJson.requireInt(
                  object.get("next_batch_sequence"), "next_batch_sequence"),
              CanonicalSnapshotJson.requireInt(
                  object.get("last_committed_batch_sequence"), "last_committed_batch_sequence"),
              lastQuoteId,
              enumValue(
                  org.sectorbourse.contracts.settlement.TerminationQueueStatusV1.class,
                  object.get("status"),
                  "queue status"));
      if (!queue
          .queueHash()
          .equals(CanonicalSnapshotJson.requireString(object.get("queue_hash"), "queue_hash"))) {
        throw new IllegalArgumentException("termination queue hash mismatch");
      }
      result.add(queue);
    }
    return result;
  }

  private static Map<String, TerminationExecutionQueueV1> indexQueues(
      List<TerminationExecutionQueueV1> values) {
    Map<String, TerminationExecutionQueueV1> result =
        new TreeMap<String, TerminationExecutionQueueV1>();
    for (TerminationExecutionQueueV1 value : values) {
      if (result.put(value.queueId(), value) != null) {
        throw new IllegalArgumentException("duplicate termination queue");
      }
    }
    return result;
  }

  private static List<TerminationExecutionBatchV1> decodeBatches(
      List<String> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationLiquidityQuoteV1> quotes) {
    List<TerminationExecutionBatchV1> result =
        new ArrayList<TerminationExecutionBatchV1>(values.size());
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(object, BATCH_KEYS, "termination execution batch");
      TerminationExecutionPlanV1 plan =
          required(
              plans,
              CanonicalSnapshotJson.requireString(object.get("plan_id"), "plan_id"),
              "termination plan");
      TerminationLiquidityQuoteV1 quote =
          required(
              quotes,
              CanonicalSnapshotJson.requireString(object.get("quote_id"), "quote_id"),
              "termination quote");
      TerminationExecutionBatchV1 batch =
          new TerminationExecutionBatchV1(
              CanonicalSnapshotJson.requireString(object.get("batch_id"), "batch_id"),
              plan.reference(),
              quote,
              CanonicalSnapshotJson.requireString(object.get("account_id"), "account_id"),
              CanonicalSnapshotJson.requireInt(object.get("batch_sequence"), "batch_sequence"),
              CanonicalSnapshotJson.requireLong(
                  object.get("settlement_game_day"), "settlement_game_day"),
              CanonicalSnapshotJson.requireLong(object.get("state_generation"), "state_generation"),
              CanonicalSnapshotJson.requireString(
                  object.get("market_evidence_hash"), "market_evidence_hash"),
              CanonicalSnapshotJson.requireString(
                  object.get("termination_batch_identity_hash"), "termination_batch_identity_hash"),
              quantity(object.get("batch_quantity_units"), "batch_quantity_units"),
              money(object.get("batch_notional_minor_units"), "batch_notional_minor_units"),
              price(object.get("reference_price_raw"), "reference_price_raw"),
              CanonicalSnapshotJson.requireInt(object.get("cashflow_version"), "cashflow_version"),
              CanonicalSnapshotJson.requireString(
                  object.get("cashflow_payload_hash"), "cashflow_payload_hash"),
              CanonicalSnapshotJson.requireString(
                  object.get("settlement_cashflow_id"), "settlement_cashflow_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("ledger_transaction_id"), "ledger_transaction_id"),
              CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
              enumValue(
                  org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1.class,
                  object.get("status"),
                  "batch status"));
      if (!batch
          .batchHash()
          .equals(CanonicalSnapshotJson.requireString(object.get("batch_hash"), "batch_hash"))) {
        throw new IllegalArgumentException("termination batch hash mismatch");
      }
      result.add(batch);
    }
    return result;
  }

  private static Map<String, TerminationExecutionBatchV1> indexBatches(
      List<TerminationExecutionBatchV1> values) {
    Map<String, TerminationExecutionBatchV1> result =
        new TreeMap<String, TerminationExecutionBatchV1>();
    for (TerminationExecutionBatchV1 value : values) {
      if (result.put(value.batchId(), value) != null) {
        throw new IllegalArgumentException("duplicate termination batch");
      }
    }
    return result;
  }

  private static List<SettlementCashflowV1> decodeCashflows(
      List<String> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationPriceRecordV1> records,
      Map<String, TerminationLiquidityQuoteV1> quotes) {
    List<SettlementCashflowV1> result = new ArrayList<SettlementCashflowV1>(values.size());
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(
          object, CASHFLOW_KEYS, "termination settlement cashflow");
      TerminationExecutionPlanV1 plan =
          required(
              plans,
              CanonicalSnapshotJson.requireString(object.get("plan_id"), "plan_id"),
              "termination plan");
      TerminationPriceRecordV1 record =
          required(
              records,
              CanonicalSnapshotJson.requireString(
                  object.get("termination_price_record_id"), "termination_price_record_id"),
              "termination price record");
      TerminationLiquidityQuoteV1 quote =
          required(
              quotes,
              CanonicalSnapshotJson.requireString(object.get("quote_id"), "quote_id"),
              "termination quote");
      Object transactionObject =
          CanonicalSnapshotJson.requireObject(
              StrictJson.parseObject(
                  CanonicalSnapshotJson.requireString(
                      object.get("ledger_transaction"), "ledger_transaction")),
              "ledger_transaction");
      LedgerTransaction transaction =
          RuntimeLedgerSnapshotCodec.decodeTransaction(transactionObject);
      SettlementCashflowV1 cashflow =
          new SettlementCashflowV1(
              CanonicalSnapshotJson.requireString(object.get("cashflow_id"), "cashflow_id"),
              CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
              CanonicalSnapshotJson.requireString(
                  object.get("termination_batch_identity_hash"), "termination_batch_identity_hash"),
              plan.reference(),
              record,
              quote,
              CanonicalSnapshotJson.requireString(object.get("account_id"), "account_id"),
              CanonicalSnapshotJson.requireInt(object.get("batch_sequence"), "batch_sequence"),
              CanonicalSnapshotJson.requireInt(object.get("cashflow_version"), "cashflow_version"),
              CanonicalSnapshotJson.requireLong(
                  object.get("settlement_game_day"), "settlement_game_day"),
              CanonicalSnapshotJson.requireLong(object.get("state_generation"), "state_generation"),
              quantity(object.get("settled_quantity_units"), "settled_quantity_units"),
              price(object.get("reference_price_raw"), "reference_price_raw"),
              money(object.get("gross_notional_minor_units"), "gross_notional_minor_units"),
              money(object.get("explicit_haircut_minor_units"), "explicit_haircut_minor_units"),
              money(object.get("gross_cashflow_minor_units"), "gross_cashflow_minor_units"),
              money(object.get("carrying_amount_minor_units"), "carrying_amount_minor_units"),
              money(object.get("termination_fee_minor_units"), "termination_fee_minor_units"),
              money(object.get("cash_decrease_minor_units"), "cash_decrease_minor_units"),
              money(object.get("debt_increase_minor_units"), "debt_increase_minor_units"),
              CanonicalSnapshotJson.requireLong(
                  object.get("before_position_version"), "before_position_version"),
              CanonicalSnapshotJson.requireString(
                  object.get("before_position_hash"), "before_position_hash"),
              CanonicalSnapshotJson.requireLong(
                  object.get("after_position_version"), "after_position_version"),
              CanonicalSnapshotJson.requireString(
                  object.get("after_position_hash"), "after_position_hash"),
              transaction);
      if (!cashflow
          .cashflowPayloadHash()
          .equals(
              CanonicalSnapshotJson.requireString(
                  object.get("cashflow_payload_hash"), "cashflow_payload_hash"))) {
        throw new IllegalArgumentException("termination cashflow hash mismatch");
      }
      result.add(cashflow);
    }
    return result;
  }

  private static Map<String, SettlementCashflowV1> indexCashflows(
      List<SettlementCashflowV1> values) {
    Map<String, SettlementCashflowV1> result = new TreeMap<String, SettlementCashflowV1>();
    for (SettlementCashflowV1 value : values) {
      if (result.put(value.cashflowId(), value) != null) {
        throw new IllegalArgumentException("duplicate termination cashflow");
      }
    }
    return result;
  }

  private static List<TerminationStoreSnapshotV1.SettlementEntryV1> decodeSettlementEntries(
      List<String> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationExecutionQueueV1> queues,
      Map<String, TerminationExecutionBatchV1> batches,
      Map<String, SettlementCashflowV1> cashflows,
      Map<String, TerminationLiquidityQuoteV1> quotes) {
    List<TerminationStoreSnapshotV1.SettlementEntryV1> result =
        new ArrayList<TerminationStoreSnapshotV1.SettlementEntryV1>(values.size());
    Set<String> idempotencyKeys = new java.util.TreeSet<String>();
    for (String value : values) {
      Map<String, Object> object = StrictJson.parseObject(value);
      CanonicalSnapshotJson.requireExactKeys(
          object, SETTLEMENT_ENTRY_KEYS, "termination settlement entry");
      TerminationSettlementCommandV1 command =
          decodeCommand(CanonicalSnapshotJson.requireString(object.get("command"), "command"));
      if (!plans.containsKey(command.planId())) {
        throw new IllegalArgumentException("settlement command plan is unavailable");
      }
      if (!idempotencyKeys.add(command.idempotencyKey())) {
        throw new IllegalArgumentException("duplicate settlement idempotency key");
      }
      TerminationLiquidityQuoteV1 quote = required(quotes, command.quoteId(), "termination quote");
      if (!command.quoteHash().equals(quote.quoteHash())
          || !command.planId().equals(quote.planId())
          || !command.accountId().equals(quote.accountId())
          || !command.instrumentId().equals(quote.instrumentId())
          || !command.expectedMarketEvidenceHash().equals(quote.marketEvidenceHash())
          || command.settlementGameDay() != quote.settlementGameDay()
          || command.stateGeneration() != quote.stateGeneration()) {
        throw new IllegalArgumentException("settlement command quote fence does not close");
      }
      String resultText = CanonicalSnapshotJson.requireString(object.get("result"), "result");
      Map<String, Object> resultObject = StrictJson.parseObject(resultText);
      TerminationSettlementResultV1 settlement =
          decodeResult(resultObject, queues, batches, cashflows);
      validateSettlementEntry(command, settlement);
      result.add(new TerminationStoreSnapshotV1.SettlementEntryV1(command, settlement));
    }
    return result;
  }

  private static void validateSettlementEntry(
      TerminationSettlementCommandV1 command, TerminationSettlementResultV1 settlement) {
    if (!settlement.batch().isPresent()) {
      return;
    }
    TerminationExecutionBatchV1 batch = settlement.batch().get();
    SettlementCashflowV1 cashflow = settlement.cashflow().get();
    TerminationExecutionQueueV1 queue = settlement.queue().get();
    if (!command.accountId().equals(batch.accountId())
        || !command.planId().equals(batch.plan().planId())
        || !command.quoteId().equals(batch.quoteId())
        || !command.quoteHash().equals(batch.quoteHash())
        || !command.expectedMarketEvidenceHash().equals(batch.marketEvidenceHash())
        || command.settlementGameDay() != batch.settlementGameDay()
        || command.stateGeneration() != batch.stateGeneration()
        || !command.accountId().equals(cashflow.accountId())
        || !command.planId().equals(cashflow.planId())
        || !command.quoteId().equals(cashflow.quoteId())
        || !command.quoteHash().equals(cashflow.quoteHash())
        || command.settlementGameDay() != cashflow.settlementGameDay()
        || command.stateGeneration() != cashflow.stateGeneration()
        || !command.accountId().equals(queue.accountId())
        || !command.planId().equals(queue.plan().planId())
        || !batch.settlementCashflowId().equals(cashflow.cashflowId())
        || batch.batchSequence() != cashflow.batchSequence()
        || batch.cashflowVersion() != cashflow.cashflowVersion()
        || !batch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
        || !batch.terminationBatchIdentityHash().equals(cashflow.terminationBatchIdentityHash())
        || !batch.ledgerTransactionId().equals(cashflow.ledgerTransactionId())
        || !batch.batchQuantity().equals(cashflow.settledQuantity())
        || !batch.batchNotional().equals(cashflow.grossNotional())
        || !batch.referencePrice().equals(cashflow.referencePrice())
        || !queue.lastQuoteId().isPresent()
        || !command.quoteId().equals(queue.lastQuoteId().get())) {
      throw new IllegalArgumentException("settlement entry references do not close");
    }
  }

  private static TerminationSettlementCommandV1 decodeCommand(String source) {
    Map<String, Object> object = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(object, COMMAND_KEYS, "termination settlement command");
    TerminationSettlementCommandV1 command =
        new TerminationSettlementCommandV1(
            CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
            CanonicalSnapshotJson.requireString(object.get("account_id"), "account_id"),
            CanonicalSnapshotJson.requireString(object.get("company_id"), "company_id"),
            CanonicalSnapshotJson.requireString(object.get("instrument_id"), "instrument_id"),
            CanonicalSnapshotJson.requireString(object.get("plan_id"), "plan_id"),
            CanonicalSnapshotJson.requireString(object.get("quote_id"), "quote_id"),
            CanonicalSnapshotJson.requireString(object.get("quote_hash"), "quote_hash"),
            CanonicalSnapshotJson.requireString(
                object.get("expected_company_state_hash"), "expected_company_state_hash"),
            CanonicalSnapshotJson.requireString(
                object.get("expected_market_evidence_hash"), "expected_market_evidence_hash"),
            new org.sectorbourse.contracts.persistence.GenerationId(
                CanonicalSnapshotJson.requireString(
                    object.get("expected_generation_id"), "expected_generation_id")),
            CanonicalSnapshotJson.requireLong(
                object.get("settlement_game_day"), "settlement_game_day"),
            CanonicalSnapshotJson.requireLong(object.get("state_generation"), "state_generation"));
    if (!command
        .commandHash()
        .equals(CanonicalSnapshotJson.requireString(object.get("command_hash"), "command_hash"))) {
      throw new IllegalArgumentException("termination settlement command hash mismatch");
    }
    return command;
  }

  private static TerminationSettlementResultV1 decodeResult(
      Map<String, Object> object,
      Map<String, TerminationExecutionQueueV1> queues,
      Map<String, TerminationExecutionBatchV1> batches,
      Map<String, SettlementCashflowV1> cashflows) {
    CanonicalSnapshotJson.requireExactKeys(object, RESULT_KEYS, "termination settlement result");
    TerminationSettlementStatusV1 status =
        enumValue(TerminationSettlementStatusV1.class, object.get("status"), "settlement status");
    if (status == TerminationSettlementStatusV1.APPLIED
        || status == TerminationSettlementStatusV1.REPLAYED) {
      String batchId = CanonicalSnapshotJson.requireString(object.get("batch_id"), "batch_id");
      String cashflowId =
          CanonicalSnapshotJson.requireString(object.get("cashflow_id"), "cashflow_id");
      String queueId = CanonicalSnapshotJson.requireString(object.get("queue_id"), "queue_id");
      TerminationExecutionBatchV1 batch = required(batches, batchId, "termination batch");
      SettlementCashflowV1 cashflow = required(cashflows, cashflowId, "settlement cashflow");
      TerminationExecutionQueueV1 queue = required(queues, queueId, "termination queue");
      return status == TerminationSettlementStatusV1.APPLIED
          ? TerminationSettlementResultV1.applied(batch, cashflow, queue)
          : TerminationSettlementResultV1.replayed(batch, cashflow, queue);
    }
    String reasonText =
        CanonicalSnapshotJson.optionalString(object.get("reason_code"), "reason_code");
    if (reasonText == null) {
      throw new IllegalArgumentException("settlement failure reason is missing");
    }
    TerminationSettlementReasonCodeV1 reason =
        TerminationSettlementReasonCodeV1.valueOf(reasonText);
    if (status == TerminationSettlementStatusV1.DEFERRED) {
      return TerminationSettlementResultV1.deferred(reason);
    }
    if (status == TerminationSettlementStatusV1.REJECTED) {
      return TerminationSettlementResultV1.rejected(reason);
    }
    if (status == TerminationSettlementStatusV1.CONFLICT) {
      return TerminationSettlementResultV1.conflict();
    }
    String evidence =
        CanonicalSnapshotJson.requireString(object.get("recovery_evidence"), "recovery_evidence");
    return TerminationSettlementResultV1.recoveryRequired(evidence);
  }

  private static Money money(Object value, String label) {
    return Money.ofMinorUnits(CanonicalSnapshotJson.requireLong(value, label));
  }

  private static Price price(Object value, String label) {
    return Price.ofRaw(CanonicalSnapshotJson.requireLong(value, label));
  }

  private static Quantity quantity(Object value, String label) {
    return Quantity.ofUnits(CanonicalSnapshotJson.requireLong(value, label));
  }

  private static <T> T required(Map<String, T> values, String key, String label) {
    T value = values.get(key);
    if (value == null) {
      throw new IllegalArgumentException(label + " is unavailable: " + key);
    }
    return value;
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, Object value, String label) {
    String text = CanonicalSnapshotJson.requireString(value, label);
    try {
      return Enum.valueOf(type, text);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " has an unknown enum value", exception);
    }
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    if (CanonicalSnapshotJson.requireInt(root.get(key), key) != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("termination store snapshot exceeds character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("termination store snapshot exceeds character limit");
    }
  }
}
