/*
 * 职责：编解码完整 fill-runtime 快照，包括市场历史、记录闭包、journal 与归因索引。
 * 边界：严格校验 canonical 字段顺序和哈希闭包；不执行成交，也不修复损坏快照。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.application.execution.fill.FillStagedCommitRecordFactoryV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderRiskPriority;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderSortKeyV1;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextCodecV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;

/** 完整 fill-runtime 快照的严格 canonical JSON codec。 */
public final class RuntimeFillSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION_V1 = 1;
  private static final int CANONICAL_ENCODING_VERSION_V2 = 2;
  private static final int CANONICAL_ENCODING_VERSION_V4 = 4;
  private static final int MAX_CANONICAL_CHARS = 64 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "initial_market_state_hash",
          "impact_policy",
          "market_history",
          "journal_records",
          "state_hash");
  private static final Set<String> POLICY_KEYS =
      CanonicalSnapshotJson.keys(
          "pressure_retention_ppm",
          "pressure_per_turnover_bps",
          "player_pressure_cap_bps",
          "regime_pressure_target_bps",
          "math_algorithm_version",
          "policy_hash");
  private static final Set<String> MARKET_KEYS =
      CanonicalSnapshotJson.keys(
          "snapshot",
          "day_state",
          "impact_state",
          "instrument_status",
          "availability",
          "executable_price_raw");
  private static final Set<String> MARKET_PARTICIPANT_KEYS =
      CanonicalSnapshotJson.keys(
          "snapshot",
          "day_state",
          "impact_state",
          "instrument_status",
          "availability",
          "executable_price_raw",
          "participant_context_payload");
  private static final Set<String> SNAPSHOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "instrument_id",
          "tick",
          "day_id",
          "generation_id",
          "clean_mark_raw",
          "bid_raw",
          "ask_raw",
          "spread_bps",
          "effective_spread_bps",
          "lot_size_units",
          "base_volume_at_open_units",
          "tick_budget_units",
          "daily_player_budget_units",
          "daily_player_consumed_units",
          "permanent_impact_bps",
          "temporary_impact_cap_bps",
          "permanent_impact_cap_bps",
          "inventory_pressure_bps",
          "inventory_pressure_cap_bps",
          "impact_state_version",
          "impact_state_hash",
          "liquidity_policy_version",
          "liquidity_policy_hash",
          "market_base_snapshot_hash",
          "participant_open_input_id",
          "participant_open_input_hash",
          "participant_liquidity_input_id",
          "participant_liquidity_input_hash",
          "state_version");
  private static final Set<String> DAY_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "instrument_id",
          "day_id",
          "generation_id",
          "liquidity_policy_version",
          "liquidity_policy_hash",
          "participant_open_input_id",
          "participant_open_input_hash",
          "base_volume_at_open_units",
          "ticks_per_day",
          "tick_allocation_policy_version",
          "tick_allocation_policy_hash",
          "tick_cumulative_budget_units",
          "tick_budget_units",
          "tick_allocation_curve_hash",
          "effective_player_participation_ppm",
          "daily_player_budget_units",
          "daily_player_consumed_units",
          "tick_consumed_units",
          "tick_cursor",
          "last_committed_fill_seq",
          "state_version");
  private static final Set<String> IMPACT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "instrument_id",
          "permanent_impact_bps",
          "permanent_impact_cap_bps",
          "inventory_pressure_bps",
          "inventory_pressure_cap_bps",
          "last_pressure_input_hash",
          "last_pressure_fill_id",
          "last_decay_tick",
          "last_fill_seq",
          "math_algorithm_version",
          "state_version");
  private static final Set<String> RECORD_KEYS =
      CanonicalSnapshotJson.keys(
          "fill_id",
          "account_id",
          "generation_id",
          "before_market_index",
          "after_market_index",
          "intent",
          "proposal",
          "remainder_instruction",
          "transaction",
          "fee_minor_units",
          "ledger_staging_token_id",
          "attribution",
          "journal",
          "impact_policy",
          "stage3_evidence");
  private static final Set<String> RECORD_KEYS_V2 =
      CanonicalSnapshotJson.keys(
          "fill_id",
          "account_id",
          "generation_id",
          "before_market_index",
          "after_market_index",
          "intent",
          "proposal",
          "remainder_instruction",
          "transaction_account_id",
          "transaction_id",
          "transaction_hash",
          "fee_minor_units",
          "ledger_staging_token_id",
          "attribution",
          "journal",
          "impact_policy",
          "stage3_evidence");
  private static final Set<String> INTENT_KEYS =
      CanonicalSnapshotJson.keys(
          "intent_id",
          "client_request_id",
          "generation_id",
          "instrument_id",
          "side",
          "quantity_units",
          "order_type",
          "fill_policy",
          "limit_price_raw",
          "trigger_price_raw",
          "protection_bps",
          "sort_risk_priority",
          "sort_price_priority_raw",
          "sort_created_moment",
          "sort_sequence_no",
          "sort_order_id");
  private static final Set<String> ATTRIBUTION_KEYS =
      CanonicalSnapshotJson.keys(
          "participant_impact_record_id",
          "fill_id",
          "generation_id",
          "instrument_id",
          "tick",
          "day_id",
          "participant_liquidity_input_hash",
          "market_base_snapshot_hash",
          "fill_quantity_units",
          "fill_price_raw",
          "tick_consumed_before_units",
          "tick_consumed_after_units",
          "day_consumed_before_units",
          "day_consumed_after_units",
          "permanent_impact_before_bps",
          "permanent_impact_after_bps",
          "inventory_pressure_before_bps",
          "inventory_pressure_after_bps",
          "snapshot_before_hash",
          "snapshot_after_hash",
          "day_state_before_hash",
          "day_state_after_hash",
          "impact_state_before_hash",
          "impact_state_after_hash",
          "ledger_transaction_id");
  private static final Set<String> JOURNAL_KEYS =
      CanonicalSnapshotJson.keys(
          "journal_idempotency_key",
          "fill_id",
          "generation_id",
          "participant_liquidity_input_hash",
          "market_base_snapshot_hash",
          "ledger_transaction_id",
          "expected_ledger_version",
          "participant_impact_record_id",
          "proposal_id",
          "remainder_instruction_id",
          "fill_quantity_units",
          "fill_price_raw",
          "snapshot_before_hash",
          "snapshot_after_hash",
          "day_state_before_hash",
          "day_state_after_hash",
          "impact_state_before_hash",
          "impact_state_after_hash",
          "impact_transition_policy_hash",
          "stage3_evidence_hash");
  private static final Set<String> STAGE3_KEYS =
      CanonicalSnapshotJson.keys(
          "account_id",
          "committed_lot_version",
          "committed_lot_payload_hash",
          "committed_lots",
          "consumed_lots",
          "carrying_amount_minor_units",
          "instrument_id");
  private static final Set<String> LOT_KEYS =
      CanonicalSnapshotJson.keys(
          "lot_id",
          "instrument_id",
          "signed_quantity",
          "opened_tick",
          "cost_per_unit_minor_units",
          "source_fill_id");

  private RuntimeFillSnapshotCodec() {}

  /**
   * 编码一份完整 fill 快照。
   *
   * @param snapshot 不可变 fill 快照
   * @return canonical JSON 文本
   */
  public static String encode(RuntimeFillSnapshotV1 snapshot) {
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V1, null);
  }

  /** 编码只引用同代账本事务的 v2 fill 快照，供 StateStore 跨域 part 使用。 */
  static String encodeReferenced(
      RuntimeFillSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V2, transactionIndex);
  }

  /** 编码只引用同代账本事务、并把市场历史写成首状态加路径补丁的 v4 fill 快照。 */
  static String encodeDeltaReferenced(
      RuntimeFillSnapshotV1 snapshot,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(transactionIndex, "transactionIndex");
    return encode(snapshot, CANONICAL_ENCODING_VERSION_V4, transactionIndex);
  }

  private static String encode(
      RuntimeFillSnapshotV1 snapshot,
      int canonicalEncodingVersion,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    Objects.requireNonNull(snapshot, "snapshot");
    boolean referencedTransactions =
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2
            || canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4;
    if (referencedTransactions && transactionIndex == null) {
      throw new IllegalArgumentException(
          "referenced fill snapshot requires a ledger transaction index");
    }
    StringBuilder result = new StringBuilder(4096);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", canonicalEncodingVersion, false);
    CanonicalSnapshotJson.appendString(
        result, "initial_market_state_hash", initialMarketStateHash(snapshot), false);
    CanonicalSnapshotJson.appendKey(result, "impact_policy", false);
    appendPolicy(result, snapshot.impactTransitionPolicy());
    appendMarkets(
        result,
        snapshot.marketHistory(),
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4);
    appendRecords(
        result,
        snapshot.records(),
        snapshot.marketHistory(),
        transactionIndex,
        referencedTransactions);
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical fill 快照。
   *
   * @param source 精确 canonical JSON 文本
   * @return 不可变 fill 快照
   * @throws IllegalArgumentException 文档非 canonical 或不一致时抛出
   */
  public static RuntimeFillSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimeFillSnapshotV1 decoded = decodeObject(root, null);
    if (!encode(decoded, CANONICAL_ENCODING_VERSION_V1, null).equals(source)) {
      throw new IllegalArgumentException("fill snapshot is not canonical");
    }
    return decoded;
  }

  /** 解码一个已解析子对象，用于 root snapshot 组合。 */
  static RuntimeFillSnapshotV1 decodeObject(Map<String, Object> root) {
    return decodeObject(root, null);
  }

  /** 解码 fill 子快照；v2/v4 事务引用必须由调用方提供同代账本索引。 */
  static RuntimeFillSnapshotV1 decodeObject(
      Map<String, Object> root, RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "fill snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    int canonicalEncodingVersion =
        CanonicalSnapshotJson.requireInt(
            root.get("canonical_encoding_version"), "canonical_encoding_version");
    if (canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V1
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V2
        && canonicalEncodingVersion != CANONICAL_ENCODING_VERSION_V4) {
      throw new IllegalArgumentException("canonical_encoding_version mismatch");
    }
    boolean referencedTransactions =
        canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V2
            || canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4;
    if (referencedTransactions && transactionIndex == null) {
      throw new IllegalArgumentException(
          "referenced fill snapshot requires a ledger transaction index");
    }
    FillImpactTransitionPolicyV1 policy = decodePolicy(root.get("impact_policy"));
    List<FillStagedCommitMarketStateV1> history =
        decodeMarkets(
            root.get("market_history"), canonicalEncodingVersion == CANONICAL_ENCODING_VERSION_V4);
    List<FillStagedCommitRecordV1> records =
        decodeRecords(
            root.get("journal_records"), history, policy, transactionIndex, referencedTransactions);
    RuntimeFillSnapshotV1 decoded = new RuntimeFillSnapshotV1(history, records, policy);
    if (!initialMarketStateHash(decoded)
        .equals(
            CanonicalSnapshotJson.requireString(
                root.get("initial_market_state_hash"), "initial_market_state_hash"))) {
      throw new IllegalArgumentException("initial market state hash mismatch");
    }
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("fill snapshot hash mismatch");
    }
    return decoded;
  }

  private static void appendPolicy(StringBuilder result, FillImpactTransitionPolicyV1 policy) {
    result.append('{');
    CanonicalSnapshotJson.appendLong(
        result, "pressure_retention_ppm", policy.pressureRetentionPpm().ppm(), true);
    CanonicalSnapshotJson.appendLong(
        result, "pressure_per_turnover_bps", policy.pressurePerTurnoverBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "player_pressure_cap_bps", policy.playerPressureCapBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "regime_pressure_target_bps", policy.regimePressureTargetBps().minorUnits(), false);
    CanonicalSnapshotJson.appendString(
        result, "math_algorithm_version", policy.mathAlgorithmVersion(), false);
    CanonicalSnapshotJson.appendString(result, "policy_hash", policy.policyHash(), false);
    result.append('}');
  }

  private static FillImpactTransitionPolicyV1 decodePolicy(Object value) {
    Map<String, Object> policy = CanonicalSnapshotJson.requireObject(value, "impact policy");
    CanonicalSnapshotJson.requireExactKeys(policy, POLICY_KEYS, "impact policy");
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(
            CanonicalSnapshotJson.requireLong(
                policy.get("pressure_retention_ppm"), "pressure_retention_ppm")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("pressure_per_turnover_bps"), "pressure_per_turnover_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("player_pressure_cap_bps"), "player_pressure_cap_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                policy.get("regime_pressure_target_bps"), "regime_pressure_target_bps")),
        CanonicalSnapshotJson.requireString(
            policy.get("math_algorithm_version"), "math_algorithm_version"));
  }

  private static void appendMarkets(
      StringBuilder result, List<FillStagedCommitMarketStateV1> history, boolean deltaHistory) {
    CanonicalSnapshotJson.appendKey(result, "market_history", false);
    if (deltaHistory) {
      RuntimeFillMarketDeltaV1.appendHistory(result, history);
      return;
    }
    result.append('[');
    boolean first = true;
    for (FillStagedCommitMarketStateV1 market : history) {
      if (!first) {
        result.append(',');
      }
      appendMarket(result, market);
      first = false;
    }
    result.append(']');
  }

  private static void appendMarket(StringBuilder result, FillStagedCommitMarketStateV1 market) {
    result.append('{');
    CanonicalSnapshotJson.appendKey(result, "snapshot", true);
    appendLiquiditySnapshot(result, market.snapshot());
    CanonicalSnapshotJson.appendKey(result, "day_state", false);
    appendLiquidityDayState(result, market.dayState());
    CanonicalSnapshotJson.appendKey(result, "impact_state", false);
    appendImpactState(result, market.impactState());
    CanonicalSnapshotJson.appendString(
        result, "instrument_status", market.instrumentStatus().name(), false);
    CanonicalSnapshotJson.appendString(result, "availability", market.availability().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "executable_price_raw", market.executablePrice().raw(), false);
    if (market.participantContext().isPresent()) {
      CanonicalSnapshotJson.appendString(
          result,
          "participant_context_payload",
          ParticipantMarketContextCodecV1.encode(market.participantContext().get()),
          false);
    }
    result.append('}');
  }

  private static List<FillStagedCommitMarketStateV1> decodeMarkets(
      Object value, boolean deltaHistory) {
    if (deltaHistory) {
      return RuntimeFillMarketDeltaV1.decodeHistory(value);
    }
    List<FillStagedCommitMarketStateV1> result = new ArrayList<FillStagedCommitMarketStateV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "market_history")) {
      result.add(decodeMarket(encoded));
    }
    return result;
  }

  private static FillStagedCommitMarketStateV1 decodeMarket(Object value) {
    Map<String, Object> market = CanonicalSnapshotJson.requireObject(value, "market state");
    CanonicalSnapshotJson.requireExactKeys(
        market,
        market.containsKey("participant_context_payload") ? MARKET_PARTICIPANT_KEYS : MARKET_KEYS,
        "market state");
    String participantPayload =
        CanonicalSnapshotJson.optionalString(
            market.get("participant_context_payload"), "participant_context_payload");
    return new FillStagedCommitMarketStateV1(
        decodeLiquiditySnapshot(market.get("snapshot")),
        decodeLiquidityDayState(market.get("day_state")),
        decodeImpactState(market.get("impact_state")),
        org.sectorbourse.contracts.market.InstrumentStatus.valueOf(
            CanonicalSnapshotJson.requireString(
                market.get("instrument_status"), "instrument_status")),
        org.sectorbourse.contracts.market.InstrumentAvailability.valueOf(
            CanonicalSnapshotJson.requireString(market.get("availability"), "availability")),
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(
                market.get("executable_price_raw"), "executable_price_raw")),
        participantPayload == null
            ? Optional.<ParticipantMarketContextV1>empty()
            : Optional.of(ParticipantMarketContextCodecV1.decode(participantPayload)));
  }

  static Map<String, Object> encodeMarketStateObject(FillStagedCommitMarketStateV1 market) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("snapshot", encodeLiquiditySnapshotObject(market.snapshot()));
    result.put("day_state", encodeLiquidityDayStateObject(market.dayState()));
    result.put("impact_state", encodeImpactStateObject(market.impactState()));
    result.put("instrument_status", market.instrumentStatus().name());
    result.put("availability", market.availability().name());
    result.put("executable_price_raw", Long.valueOf(market.executablePrice().raw()));
    if (market.participantContext().isPresent()) {
      result.put(
          "participant_context_payload",
          ParticipantMarketContextCodecV1.encode(market.participantContext().get()));
    }
    return result;
  }

  static void appendMarketState(StringBuilder result, FillStagedCommitMarketStateV1 market) {
    appendMarket(result, market);
  }

  static FillStagedCommitMarketStateV1 decodeMarketStateObject(Object value) {
    return decodeMarket(value);
  }

  private static Map<String, Object> encodeLiquiditySnapshotObject(LiquiditySnapshot snapshot) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schema_version", Long.valueOf(snapshot.schemaVersion()));
    result.put("canonical_encoding_version", Long.valueOf(snapshot.canonicalEncodingVersion()));
    result.put("instrument_id", snapshot.instrumentId());
    result.put("tick", Long.valueOf(snapshot.tick()));
    result.put("day_id", Long.valueOf(snapshot.dayId()));
    result.put("generation_id", snapshot.generationId());
    result.put("clean_mark_raw", Long.valueOf(snapshot.cleanMark().raw()));
    result.put("bid_raw", Long.valueOf(snapshot.bid().raw()));
    result.put("ask_raw", Long.valueOf(snapshot.ask().raw()));
    result.put("spread_bps", Long.valueOf(snapshot.spreadBps().minorUnits()));
    result.put("effective_spread_bps", Long.valueOf(snapshot.effectiveSpreadBps().minorUnits()));
    result.put("lot_size_units", Long.valueOf(snapshot.lotSizeUnits().units()));
    result.put("base_volume_at_open_units", Long.valueOf(snapshot.baseVolumeAtOpen().units()));
    result.put("tick_budget_units", Long.valueOf(snapshot.tickBudget().units()));
    result.put("daily_player_budget_units", Long.valueOf(snapshot.dailyPlayerBudget().units()));
    result.put("daily_player_consumed_units", Long.valueOf(snapshot.dailyPlayerConsumed().units()));
    result.put("permanent_impact_bps", Long.valueOf(snapshot.permanentImpact().minorUnits()));
    result.put(
        "temporary_impact_cap_bps", Long.valueOf(snapshot.temporaryImpactCapBps().minorUnits()));
    result.put(
        "permanent_impact_cap_bps", Long.valueOf(snapshot.permanentImpactCapBps().minorUnits()));
    result.put(
        "inventory_pressure_bps", Long.valueOf(snapshot.inventoryPressureBps().minorUnits()));
    result.put(
        "inventory_pressure_cap_bps",
        Long.valueOf(snapshot.inventoryPressureCapBps().minorUnits()));
    result.put("impact_state_version", Long.valueOf(snapshot.impactStateVersion()));
    result.put("impact_state_hash", snapshot.impactStateHash());
    result.put("liquidity_policy_version", Long.valueOf(snapshot.liquidityPolicyVersion()));
    result.put("liquidity_policy_hash", snapshot.liquidityPolicyHash());
    result.put("market_base_snapshot_hash", snapshot.marketBaseSnapshotHash());
    result.put("participant_open_input_id", snapshot.participantOpenInputId());
    result.put("participant_open_input_hash", snapshot.participantOpenInputHash());
    result.put("participant_liquidity_input_id", snapshot.participantLiquidityInputId());
    result.put("participant_liquidity_input_hash", snapshot.participantLiquidityInputHash());
    result.put("state_version", Long.valueOf(snapshot.stateVersion()));
    return result;
  }

  private static Map<String, Object> encodeLiquidityDayStateObject(LiquidityDayState state) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schema_version", Long.valueOf(state.schemaVersion()));
    result.put("canonical_encoding_version", Long.valueOf(state.canonicalEncodingVersion()));
    result.put("instrument_id", state.instrumentId());
    result.put("day_id", Long.valueOf(state.dayId()));
    result.put("generation_id", state.generationId());
    result.put("liquidity_policy_version", Long.valueOf(state.liquidityPolicyVersion()));
    result.put("liquidity_policy_hash", state.liquidityPolicyHash());
    result.put("participant_open_input_id", state.participantOpenInputId());
    result.put("participant_open_input_hash", state.participantOpenInputHash());
    result.put("base_volume_at_open_units", Long.valueOf(state.baseVolumeAtOpen().units()));
    result.put("ticks_per_day", Long.valueOf(state.ticksPerDay()));
    result.put("tick_allocation_policy_version", Long.valueOf(state.tickAllocationPolicyVersion()));
    result.put("tick_allocation_policy_hash", state.tickAllocationPolicyHash());
    result.put("tick_cumulative_budget_units", quantityUnits(state.tickCumulativeBudget()));
    result.put("tick_budget_units", quantityUnits(state.tickBudget()));
    result.put("tick_allocation_curve_hash", state.tickAllocationCurveHash());
    result.put(
        "effective_player_participation_ppm",
        Long.valueOf(state.effectivePlayerParticipationPpm().ppm()));
    result.put("daily_player_budget_units", Long.valueOf(state.dailyPlayerBudget().units()));
    result.put("daily_player_consumed_units", Long.valueOf(state.dailyPlayerConsumed().units()));
    result.put("tick_consumed_units", quantityUnits(state.tickConsumed()));
    result.put("tick_cursor", Long.valueOf(state.tickCursor()));
    result.put("last_committed_fill_seq", Long.valueOf(state.lastCommittedFillSeq()));
    result.put("state_version", Long.valueOf(state.stateVersion()));
    return result;
  }

  private static Map<String, Object> encodeImpactStateObject(ImpactState state) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schema_version", Long.valueOf(state.schemaVersion()));
    result.put("canonical_encoding_version", Long.valueOf(state.canonicalEncodingVersion()));
    result.put("instrument_id", state.instrumentId());
    result.put("permanent_impact_bps", Long.valueOf(state.permanentImpact().minorUnits()));
    result.put(
        "permanent_impact_cap_bps", Long.valueOf(state.permanentImpactCapBps().minorUnits()));
    result.put("inventory_pressure_bps", Long.valueOf(state.inventoryPressureBps().minorUnits()));
    result.put(
        "inventory_pressure_cap_bps", Long.valueOf(state.inventoryPressureCapBps().minorUnits()));
    result.put("last_pressure_input_hash", state.lastPressureInputHash().orElse(null));
    result.put("last_pressure_fill_id", state.lastPressureFillId().orElse(null));
    result.put("last_decay_tick", Long.valueOf(state.lastDecayTick()));
    result.put("last_fill_seq", Long.valueOf(state.lastFillSeq()));
    result.put("math_algorithm_version", state.mathAlgorithmVersion());
    result.put("state_version", Long.valueOf(state.stateVersion()));
    return result;
  }

  private static List<Object> quantityUnits(List<Quantity> values) {
    List<Object> result = new ArrayList<Object>(values.size());
    for (Quantity value : values) {
      result.add(Long.valueOf(value.units()));
    }
    return result;
  }

  private static void appendLiquiditySnapshot(StringBuilder result, LiquiditySnapshot snapshot) {
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", snapshot.schemaVersion(), true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", snapshot.canonicalEncodingVersion(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", snapshot.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", snapshot.tick(), false);
    CanonicalSnapshotJson.appendLong(result, "day_id", snapshot.dayId(), false);
    CanonicalSnapshotJson.appendString(result, "generation_id", snapshot.generationId(), false);
    CanonicalSnapshotJson.appendLong(result, "clean_mark_raw", snapshot.cleanMark().raw(), false);
    CanonicalSnapshotJson.appendLong(result, "bid_raw", snapshot.bid().raw(), false);
    CanonicalSnapshotJson.appendLong(result, "ask_raw", snapshot.ask().raw(), false);
    CanonicalSnapshotJson.appendLong(
        result, "spread_bps", snapshot.spreadBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "effective_spread_bps", snapshot.effectiveSpreadBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "lot_size_units", snapshot.lotSizeUnits().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "base_volume_at_open_units", snapshot.baseVolumeAtOpen().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "tick_budget_units", snapshot.tickBudget().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "daily_player_budget_units", snapshot.dailyPlayerBudget().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "daily_player_consumed_units", snapshot.dailyPlayerConsumed().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "permanent_impact_bps", snapshot.permanentImpact().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "temporary_impact_cap_bps", snapshot.temporaryImpactCapBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "permanent_impact_cap_bps", snapshot.permanentImpactCapBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "inventory_pressure_bps", snapshot.inventoryPressureBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "inventory_pressure_cap_bps",
        snapshot.inventoryPressureCapBps().minorUnits(),
        false);
    CanonicalSnapshotJson.appendLong(
        result, "impact_state_version", snapshot.impactStateVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_state_hash", snapshot.impactStateHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "liquidity_policy_version", snapshot.liquidityPolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "liquidity_policy_hash", snapshot.liquidityPolicyHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_base_snapshot_hash", snapshot.marketBaseSnapshotHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_open_input_id", snapshot.participantOpenInputId(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_open_input_hash", snapshot.participantOpenInputHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_liquidity_input_id", snapshot.participantLiquidityInputId(), false);
    CanonicalSnapshotJson.appendString(
        result,
        "participant_liquidity_input_hash",
        snapshot.participantLiquidityInputHash(),
        false);
    CanonicalSnapshotJson.appendLong(result, "state_version", snapshot.stateVersion(), false);
    result.append('}');
  }

  private static LiquiditySnapshot decodeLiquiditySnapshot(Object value) {
    Map<String, Object> item = CanonicalSnapshotJson.requireObject(value, "liquidity snapshot");
    CanonicalSnapshotJson.requireExactKeys(item, SNAPSHOT_KEYS, "liquidity snapshot");
    return LiquiditySnapshot.create(
        CanonicalSnapshotJson.requireInt(item.get("schema_version"), "schema_version"),
        CanonicalSnapshotJson.requireInt(
            item.get("canonical_encoding_version"), "canonical_encoding_version"),
        CanonicalSnapshotJson.requireString(item.get("instrument_id"), "instrument_id"),
        CanonicalSnapshotJson.requireLong(item.get("tick"), "tick"),
        CanonicalSnapshotJson.requireLong(item.get("day_id"), "day_id"),
        CanonicalSnapshotJson.requireString(item.get("generation_id"), "generation_id"),
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(item.get("clean_mark_raw"), "clean_mark_raw")),
        Price.ofRaw(CanonicalSnapshotJson.requireLong(item.get("bid_raw"), "bid_raw")),
        Price.ofRaw(CanonicalSnapshotJson.requireLong(item.get("ask_raw"), "ask_raw")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(item.get("spread_bps"), "spread_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("effective_spread_bps"), "effective_spread_bps")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(item.get("lot_size_units"), "lot_size_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("base_volume_at_open_units"), "base_volume_at_open_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(item.get("tick_budget_units"), "tick_budget_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("daily_player_budget_units"), "daily_player_budget_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("daily_player_consumed_units"), "daily_player_consumed_units")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("permanent_impact_bps"), "permanent_impact_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("temporary_impact_cap_bps"), "temporary_impact_cap_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("permanent_impact_cap_bps"), "permanent_impact_cap_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("inventory_pressure_bps"), "inventory_pressure_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("inventory_pressure_cap_bps"), "inventory_pressure_cap_bps")),
        CanonicalSnapshotJson.requireLong(item.get("impact_state_version"), "impact_state_version"),
        CanonicalSnapshotJson.requireString(item.get("impact_state_hash"), "impact_state_hash"),
        CanonicalSnapshotJson.requireLong(
            item.get("liquidity_policy_version"), "liquidity_policy_version"),
        CanonicalSnapshotJson.requireString(
            item.get("liquidity_policy_hash"), "liquidity_policy_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("market_base_snapshot_hash"), "market_base_snapshot_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_open_input_id"), "participant_open_input_id"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_open_input_hash"), "participant_open_input_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_liquidity_input_id"), "participant_liquidity_input_id"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_liquidity_input_hash"), "participant_liquidity_input_hash"),
        CanonicalSnapshotJson.requireLong(item.get("state_version"), "state_version"));
  }

  private static void appendLiquidityDayState(StringBuilder result, LiquidityDayState state) {
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", state.schemaVersion(), true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", state.canonicalEncodingVersion(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", state.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(result, "day_id", state.dayId(), false);
    CanonicalSnapshotJson.appendString(result, "generation_id", state.generationId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "liquidity_policy_version", state.liquidityPolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "liquidity_policy_hash", state.liquidityPolicyHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_open_input_id", state.participantOpenInputId(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_open_input_hash", state.participantOpenInputHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "base_volume_at_open_units", state.baseVolumeAtOpen().units(), false);
    CanonicalSnapshotJson.appendInt(result, "ticks_per_day", state.ticksPerDay(), false);
    CanonicalSnapshotJson.appendLong(
        result, "tick_allocation_policy_version", state.tickAllocationPolicyVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "tick_allocation_policy_hash", state.tickAllocationPolicyHash(), false);
    appendQuantityList(result, "tick_cumulative_budget_units", state.tickCumulativeBudget());
    appendQuantityList(result, "tick_budget_units", state.tickBudget());
    CanonicalSnapshotJson.appendString(
        result, "tick_allocation_curve_hash", state.tickAllocationCurveHash(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "effective_player_participation_ppm",
        state.effectivePlayerParticipationPpm().ppm(),
        false);
    CanonicalSnapshotJson.appendLong(
        result, "daily_player_budget_units", state.dailyPlayerBudget().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "daily_player_consumed_units", state.dailyPlayerConsumed().units(), false);
    appendQuantityList(result, "tick_consumed_units", state.tickConsumed());
    CanonicalSnapshotJson.appendLong(result, "tick_cursor", state.tickCursor(), false);
    CanonicalSnapshotJson.appendLong(
        result, "last_committed_fill_seq", state.lastCommittedFillSeq(), false);
    CanonicalSnapshotJson.appendLong(result, "state_version", state.stateVersion(), false);
    result.append('}');
  }

  private static LiquidityDayState decodeLiquidityDayState(Object value) {
    Map<String, Object> item = CanonicalSnapshotJson.requireObject(value, "liquidity day state");
    CanonicalSnapshotJson.requireExactKeys(item, DAY_KEYS, "liquidity day state");
    return LiquidityDayState.create(
        CanonicalSnapshotJson.requireInt(item.get("schema_version"), "schema_version"),
        CanonicalSnapshotJson.requireInt(
            item.get("canonical_encoding_version"), "canonical_encoding_version"),
        CanonicalSnapshotJson.requireString(item.get("instrument_id"), "instrument_id"),
        CanonicalSnapshotJson.requireLong(item.get("day_id"), "day_id"),
        CanonicalSnapshotJson.requireString(item.get("generation_id"), "generation_id"),
        CanonicalSnapshotJson.requireLong(
            item.get("liquidity_policy_version"), "liquidity_policy_version"),
        CanonicalSnapshotJson.requireString(
            item.get("liquidity_policy_hash"), "liquidity_policy_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_open_input_id"), "participant_open_input_id"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_open_input_hash"), "participant_open_input_hash"),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("base_volume_at_open_units"), "base_volume_at_open_units")),
        CanonicalSnapshotJson.requireInt(item.get("ticks_per_day"), "ticks_per_day"),
        CanonicalSnapshotJson.requireLong(
            item.get("tick_allocation_policy_version"), "tick_allocation_policy_version"),
        CanonicalSnapshotJson.requireString(
            item.get("tick_allocation_policy_hash"), "tick_allocation_policy_hash"),
        decodeQuantityList(
            item.get("tick_cumulative_budget_units"), "tick_cumulative_budget_units"),
        decodeQuantityList(item.get("tick_budget_units"), "tick_budget_units"),
        CanonicalSnapshotJson.requireString(
            item.get("tick_allocation_curve_hash"), "tick_allocation_curve_hash"),
        RatePpm.ofUnitInterval(
            CanonicalSnapshotJson.requireLong(
                item.get("effective_player_participation_ppm"),
                "effective_player_participation_ppm")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("daily_player_budget_units"), "daily_player_budget_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("daily_player_consumed_units"), "daily_player_consumed_units")),
        decodeQuantityList(item.get("tick_consumed_units"), "tick_consumed_units"),
        CanonicalSnapshotJson.requireLong(item.get("tick_cursor"), "tick_cursor"),
        CanonicalSnapshotJson.requireLong(
            item.get("last_committed_fill_seq"), "last_committed_fill_seq"),
        CanonicalSnapshotJson.requireLong(item.get("state_version"), "state_version"));
  }

  private static void appendImpactState(StringBuilder result, ImpactState state) {
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", state.schemaVersion(), true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", state.canonicalEncodingVersion(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", state.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "permanent_impact_bps", state.permanentImpact().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "permanent_impact_cap_bps", state.permanentImpactCapBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "inventory_pressure_bps", state.inventoryPressureBps().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "inventory_pressure_cap_bps", state.inventoryPressureCapBps().minorUnits(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "last_pressure_input_hash", state.lastPressureInputHash().orElse(null), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "last_pressure_fill_id", state.lastPressureFillId().orElse(null), false);
    CanonicalSnapshotJson.appendLong(result, "last_decay_tick", state.lastDecayTick(), false);
    CanonicalSnapshotJson.appendLong(result, "last_fill_seq", state.lastFillSeq(), false);
    CanonicalSnapshotJson.appendString(
        result, "math_algorithm_version", state.mathAlgorithmVersion(), false);
    CanonicalSnapshotJson.appendLong(result, "state_version", state.stateVersion(), false);
    result.append('}');
  }

  private static ImpactState decodeImpactState(Object value) {
    Map<String, Object> item = CanonicalSnapshotJson.requireObject(value, "impact state");
    CanonicalSnapshotJson.requireExactKeys(item, IMPACT_KEYS, "impact state");
    String inputHash =
        CanonicalSnapshotJson.optionalString(
            item.get("last_pressure_input_hash"), "last_pressure_input_hash");
    String fillId =
        CanonicalSnapshotJson.optionalString(
            item.get("last_pressure_fill_id"), "last_pressure_fill_id");
    return ImpactState.create(
        CanonicalSnapshotJson.requireInt(item.get("schema_version"), "schema_version"),
        CanonicalSnapshotJson.requireInt(
            item.get("canonical_encoding_version"), "canonical_encoding_version"),
        CanonicalSnapshotJson.requireString(item.get("instrument_id"), "instrument_id"),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("permanent_impact_bps"), "permanent_impact_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("permanent_impact_cap_bps"), "permanent_impact_cap_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("inventory_pressure_bps"), "inventory_pressure_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("inventory_pressure_cap_bps"), "inventory_pressure_cap_bps")),
        Optional.ofNullable(inputHash),
        Optional.ofNullable(fillId),
        CanonicalSnapshotJson.requireLong(item.get("last_decay_tick"), "last_decay_tick"),
        CanonicalSnapshotJson.requireLong(item.get("last_fill_seq"), "last_fill_seq"),
        CanonicalSnapshotJson.requireString(
            item.get("math_algorithm_version"), "math_algorithm_version"),
        CanonicalSnapshotJson.requireLong(item.get("state_version"), "state_version"));
  }

  private static void appendQuantityList(StringBuilder result, String key, List<Quantity> values) {
    CanonicalSnapshotJson.appendKey(result, key, false);
    result.append('[');
    boolean first = true;
    for (Quantity value : values) {
      if (!first) {
        result.append(',');
      }
      result.append(value.units());
      first = false;
    }
    result.append(']');
  }

  private static List<Quantity> decodeQuantityList(Object value, String key) {
    List<Quantity> result = new ArrayList<Quantity>();
    for (Object item : CanonicalSnapshotJson.requireArray(value, key)) {
      result.add(Quantity.ofUnits(CanonicalSnapshotJson.requireLong(item, key)));
    }
    return result;
  }

  private static void appendRecords(
      StringBuilder result,
      List<FillStagedCommitRecordV1> records,
      List<FillStagedCommitMarketStateV1> history,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex,
      boolean referencedTransactions) {
    CanonicalSnapshotJson.appendKey(result, "journal_records", false);
    result.append('[');
    boolean first = true;
    for (FillStagedCommitRecordV1 record : records) {
      if (!first) {
        result.append(',');
      }
      appendRecord(result, record, history, transactionIndex, referencedTransactions);
      first = false;
    }
    result.append(']');
  }

  private static void appendRecord(
      StringBuilder result,
      FillStagedCommitRecordV1 record,
      List<FillStagedCommitMarketStateV1> history,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex,
      boolean referencedTransactions) {
    int before = indexOf(history, record.beforeMarketState());
    int after = indexOf(history, record.afterMarketState());
    if (before < 0 || after < 0) {
      throw new IllegalArgumentException("record market state is not in history");
    }
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "fill_id", record.fillId(), true);
    CanonicalSnapshotJson.appendString(result, "account_id", record.accountId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", record.generationId().value(), false);
    CanonicalSnapshotJson.appendInt(result, "before_market_index", before, false);
    CanonicalSnapshotJson.appendInt(result, "after_market_index", after, false);
    CanonicalSnapshotJson.appendKey(result, "intent", false);
    appendIntent(result, record.intent());
    CanonicalSnapshotJson.appendKey(result, "proposal", false);
    RuntimeOrderSnapshotCodec.appendProposal(result, record.proposal());
    CanonicalSnapshotJson.appendKey(result, "remainder_instruction", false);
    if (record.remainderInstruction().isPresent()) {
      RuntimeOrderSnapshotCodec.appendRemainder(result, record.remainderInstruction().get());
    } else {
      result.append("null");
    }
    if (referencedTransactions) {
      RuntimeLedgerSnapshotCodec.appendTransactionReference(
          result, transactionIndex, record.ledgerTransaction());
    } else {
      CanonicalSnapshotJson.appendKey(result, "transaction", false);
      RuntimeLedgerSnapshotCodec.appendTransaction(result, record.ledgerTransaction());
    }
    CanonicalSnapshotJson.appendLong(result, "fee_minor_units", record.fee().minorUnits(), false);
    CanonicalSnapshotJson.appendString(
        result, "ledger_staging_token_id", record.ledgerStagingTokenId(), false);
    CanonicalSnapshotJson.appendKey(result, "attribution", false);
    appendAttribution(result, record.attributionRecord());
    CanonicalSnapshotJson.appendKey(result, "journal", false);
    appendJournal(result, record.journalEntry());
    CanonicalSnapshotJson.appendKey(result, "impact_policy", false);
    appendPolicy(result, record.impactTransitionPolicy());
    CanonicalSnapshotJson.appendKey(result, "stage3_evidence", false);
    if (record.stage3Evidence().isPresent()) {
      appendStage3(result, record.stage3Evidence().get());
    } else {
      result.append("null");
    }
    result.append('}');
  }

  private static List<FillStagedCommitRecordV1> decodeRecords(
      Object value,
      List<FillStagedCommitMarketStateV1> history,
      FillImpactTransitionPolicyV1 rootPolicy,
      RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex,
      boolean referencedTransactions) {
    List<FillStagedCommitRecordV1> result = new ArrayList<FillStagedCommitRecordV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, "records")) {
      Map<String, Object> record = CanonicalSnapshotJson.requireObject(encoded, "fill record");
      CanonicalSnapshotJson.requireExactKeys(
          record, referencedTransactions ? RECORD_KEYS_V2 : RECORD_KEYS, "fill record");
      int before =
          CanonicalSnapshotJson.requireInt(
              record.get("before_market_index"), "before_market_index");
      int after =
          CanonicalSnapshotJson.requireInt(record.get("after_market_index"), "after_market_index");
      if (before < 0
          || after < 0
          || before >= history.size()
          || after >= history.size()
          || before >= after) {
        throw new IllegalArgumentException("invalid record market index");
      }
      FillImpactTransitionPolicyV1 policy = decodePolicy(record.get("impact_policy"));
      if (!rootPolicy.equals(policy)) {
        throw new IllegalArgumentException("record policy differs from root policy");
      }
      Object remainderValue = record.get("remainder_instruction");
      RemainderInstructionV1 remainder =
          remainderValue == null ? null : RuntimeOrderSnapshotCodec.decodeRemainder(remainderValue);
      Object stageValue = record.get("stage3_evidence");
      FillStagedCommitStage3EvidenceV1 stage3 =
          stageValue == null ? null : decodeStage3(stageValue);
      org.sectorbourse.contracts.ledger.LedgerTransaction transaction =
          referencedTransactions
              ? RuntimeLedgerSnapshotCodec.resolveTransactionReference(
                  transactionIndex,
                  CanonicalSnapshotJson.requireString(
                      record.get("transaction_account_id"), "transaction_account_id"),
                  CanonicalSnapshotJson.requireString(
                      record.get("transaction_id"), "transaction_id"),
                  CanonicalSnapshotJson.requireString(
                      record.get("transaction_hash"), "transaction_hash"))
              : RuntimeLedgerSnapshotCodec.decodeTransaction(record.get("transaction"));
      result.add(
          FillStagedCommitRecordFactoryV1.restore(
              CanonicalSnapshotJson.requireString(record.get("fill_id"), "fill_id"),
              CanonicalSnapshotJson.requireString(record.get("account_id"), "account_id"),
              new GenerationId(
                  CanonicalSnapshotJson.requireString(
                      record.get("generation_id"), "generation_id")),
              history.get(before),
              history.get(after),
              decodeIntent(record.get("intent")),
              RuntimeOrderSnapshotCodec.decodeProposal(record.get("proposal")),
              remainder,
              transaction,
              Money.ofMinorUnits(
                  CanonicalSnapshotJson.requireLong(
                      record.get("fee_minor_units"), "fee_minor_units")),
              CanonicalSnapshotJson.requireString(
                  record.get("ledger_staging_token_id"), "ledger_staging_token_id"),
              decodeAttribution(record.get("attribution")),
              decodeJournal(record.get("journal")),
              policy,
              stage3));
    }
    return result;
  }

  private static ExecutionIntentV1 decodeIntent(Object value) {
    Map<String, Object> intent = CanonicalSnapshotJson.requireObject(value, "intent");
    CanonicalSnapshotJson.requireExactKeys(intent, INTENT_KEYS, "intent");
    return new ExecutionIntentV1(
        CanonicalSnapshotJson.requireString(intent.get("intent_id"), "intent_id"),
        CanonicalSnapshotJson.requireString(intent.get("client_request_id"), "client_request_id"),
        new GenerationId(
            CanonicalSnapshotJson.requireString(intent.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireString(intent.get("instrument_id"), "instrument_id"),
        OrderSide.valueOf(CanonicalSnapshotJson.requireString(intent.get("side"), "side")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(intent.get("quantity_units"), "quantity_units")),
        OrderType.valueOf(
            CanonicalSnapshotJson.requireString(intent.get("order_type"), "order_type")),
        OrderFillPolicy.valueOf(
            CanonicalSnapshotJson.requireString(intent.get("fill_policy"), "fill_policy")),
        optionalPrice(intent.get("limit_price_raw"), "limit_price_raw"),
        optionalPrice(intent.get("trigger_price_raw"), "trigger_price_raw"),
        optionalRate(intent.get("protection_bps"), "protection_bps"),
        new OrderSortKeyV1(
            OrderRiskPriority.valueOf(
                CanonicalSnapshotJson.requireString(
                    intent.get("sort_risk_priority"), "sort_risk_priority")),
            Price.ofRaw(
                CanonicalSnapshotJson.requireLong(
                    intent.get("sort_price_priority_raw"), "sort_price_priority_raw")),
            CanonicalSnapshotJson.requireLong(
                intent.get("sort_created_moment"), "sort_created_moment"),
            CanonicalSnapshotJson.requireLong(intent.get("sort_sequence_no"), "sort_sequence_no"),
            CanonicalSnapshotJson.requireString(intent.get("sort_order_id"), "sort_order_id")));
  }

  private static void appendAttribution(
      StringBuilder result, FillParticipantImpactRecordV1 record) {
    result.append('{');
    CanonicalSnapshotJson.appendString(
        result, "participant_impact_record_id", record.participantImpactRecordId(), true);
    CanonicalSnapshotJson.appendString(result, "fill_id", record.fillId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", record.generationId().value(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", record.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", record.tick(), false);
    CanonicalSnapshotJson.appendLong(result, "day_id", record.dayId(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_liquidity_input_hash", record.participantLiquidityInputHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_base_snapshot_hash", record.marketBaseSnapshotHash(), false);
    CanonicalSnapshotJson.appendLong(
        result, "fill_quantity_units", record.fillQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(result, "fill_price_raw", record.fillPrice().raw(), false);
    CanonicalSnapshotJson.appendLong(
        result, "tick_consumed_before_units", record.tickConsumedBefore().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "tick_consumed_after_units", record.tickConsumedAfter().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "day_consumed_before_units", record.dayConsumedBefore().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "day_consumed_after_units", record.dayConsumedAfter().units(), false);
    CanonicalSnapshotJson.appendLong(
        result, "permanent_impact_before_bps", record.permanentImpactBefore().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "permanent_impact_after_bps", record.permanentImpactAfter().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "inventory_pressure_before_bps",
        record.inventoryPressureBefore().minorUnits(),
        false);
    CanonicalSnapshotJson.appendLong(
        result,
        "inventory_pressure_after_bps",
        record.inventoryPressureAfter().minorUnits(),
        false);
    CanonicalSnapshotJson.appendString(
        result, "snapshot_before_hash", record.snapshotBeforeHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "snapshot_after_hash", record.snapshotAfterHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "day_state_before_hash", record.dayStateBeforeHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "day_state_after_hash", record.dayStateAfterHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_state_before_hash", record.impactStateBeforeHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_state_after_hash", record.impactStateAfterHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "ledger_transaction_id", record.ledgerTransactionId(), false);
    result.append('}');
  }

  private static FillParticipantImpactRecordV1 decodeAttribution(Object value) {
    Map<String, Object> item = CanonicalSnapshotJson.requireObject(value, "attribution");
    CanonicalSnapshotJson.requireExactKeys(item, ATTRIBUTION_KEYS, "attribution");
    return new FillParticipantImpactRecordV1(
        CanonicalSnapshotJson.requireString(
            item.get("participant_impact_record_id"), "participant_impact_record_id"),
        CanonicalSnapshotJson.requireString(item.get("fill_id"), "fill_id"),
        new GenerationId(
            CanonicalSnapshotJson.requireString(item.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireString(item.get("instrument_id"), "instrument_id"),
        CanonicalSnapshotJson.requireLong(item.get("tick"), "tick"),
        CanonicalSnapshotJson.requireLong(item.get("day_id"), "day_id"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_liquidity_input_hash"), "participant_liquidity_input_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("market_base_snapshot_hash"), "market_base_snapshot_hash"),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("fill_quantity_units"), "fill_quantity_units")),
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(item.get("fill_price_raw"), "fill_price_raw")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("tick_consumed_before_units"), "tick_consumed_before_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("tick_consumed_after_units"), "tick_consumed_after_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("day_consumed_before_units"), "day_consumed_before_units")),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("day_consumed_after_units"), "day_consumed_after_units")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("permanent_impact_before_bps"), "permanent_impact_before_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("permanent_impact_after_bps"), "permanent_impact_after_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("inventory_pressure_before_bps"), "inventory_pressure_before_bps")),
        RateBps.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("inventory_pressure_after_bps"), "inventory_pressure_after_bps")),
        CanonicalSnapshotJson.requireString(
            item.get("snapshot_before_hash"), "snapshot_before_hash"),
        CanonicalSnapshotJson.requireString(item.get("snapshot_after_hash"), "snapshot_after_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("day_state_before_hash"), "day_state_before_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("day_state_after_hash"), "day_state_after_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("impact_state_before_hash"), "impact_state_before_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("impact_state_after_hash"), "impact_state_after_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("ledger_transaction_id"), "ledger_transaction_id"));
  }

  private static void appendJournal(StringBuilder result, FillJournalEntryV1 journal) {
    result.append('{');
    CanonicalSnapshotJson.appendString(
        result, "journal_idempotency_key", journal.journalIdempotencyKey(), true);
    CanonicalSnapshotJson.appendString(result, "fill_id", journal.fillId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", journal.generationId().value(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_liquidity_input_hash", journal.participantLiquidityInputHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_base_snapshot_hash", journal.marketBaseSnapshotHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "ledger_transaction_id", journal.ledgerTransactionId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "expected_ledger_version", journal.expectedLedgerVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "participant_impact_record_id", journal.participantImpactRecordId(), false);
    CanonicalSnapshotJson.appendString(result, "proposal_id", journal.proposalId(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "remainder_instruction_id", journal.remainderInstructionId().orElse(null), false);
    CanonicalSnapshotJson.appendLong(
        result, "fill_quantity_units", journal.fillQuantity().units(), false);
    CanonicalSnapshotJson.appendLong(result, "fill_price_raw", journal.fillPrice().raw(), false);
    CanonicalSnapshotJson.appendString(
        result, "snapshot_before_hash", journal.snapshotBeforeHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "snapshot_after_hash", journal.snapshotAfterHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "day_state_before_hash", journal.dayStateBeforeHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "day_state_after_hash", journal.dayStateAfterHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_state_before_hash", journal.impactStateBeforeHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_state_after_hash", journal.impactStateAfterHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "impact_transition_policy_hash", journal.impactTransitionPolicyHash(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "stage3_evidence_hash", journal.stage3EvidenceHash().orElse(null), false);
    result.append('}');
  }

  private static FillJournalEntryV1 decodeJournal(Object value) {
    Map<String, Object> item = CanonicalSnapshotJson.requireObject(value, "journal");
    CanonicalSnapshotJson.requireExactKeys(item, JOURNAL_KEYS, "journal");
    return new FillJournalEntryV1(
        CanonicalSnapshotJson.requireString(
            item.get("journal_idempotency_key"), "journal_idempotency_key"),
        CanonicalSnapshotJson.requireString(item.get("fill_id"), "fill_id"),
        new GenerationId(
            CanonicalSnapshotJson.requireString(item.get("generation_id"), "generation_id")),
        CanonicalSnapshotJson.requireString(
            item.get("participant_liquidity_input_hash"), "participant_liquidity_input_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("market_base_snapshot_hash"), "market_base_snapshot_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("ledger_transaction_id"), "ledger_transaction_id"),
        CanonicalSnapshotJson.requireLong(
            item.get("expected_ledger_version"), "expected_ledger_version"),
        CanonicalSnapshotJson.requireString(
            item.get("participant_impact_record_id"), "participant_impact_record_id"),
        CanonicalSnapshotJson.requireString(item.get("proposal_id"), "proposal_id"),
        CanonicalSnapshotJson.optionalString(
            item.get("remainder_instruction_id"), "remainder_instruction_id"),
        Quantity.ofUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("fill_quantity_units"), "fill_quantity_units")),
        Price.ofRaw(
            CanonicalSnapshotJson.requireLong(item.get("fill_price_raw"), "fill_price_raw")),
        CanonicalSnapshotJson.requireString(
            item.get("snapshot_before_hash"), "snapshot_before_hash"),
        CanonicalSnapshotJson.requireString(item.get("snapshot_after_hash"), "snapshot_after_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("day_state_before_hash"), "day_state_before_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("day_state_after_hash"), "day_state_after_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("impact_state_before_hash"), "impact_state_before_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("impact_state_after_hash"), "impact_state_after_hash"),
        CanonicalSnapshotJson.requireString(
            item.get("impact_transition_policy_hash"), "impact_transition_policy_hash"),
        CanonicalSnapshotJson.optionalString(
            item.get("stage3_evidence_hash"), "stage3_evidence_hash"));
  }

  private static void appendStage3(
      StringBuilder result, FillStagedCommitStage3EvidenceV1 evidence) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", evidence.accountId(), true);
    CanonicalSnapshotJson.appendLong(
        result, "committed_lot_version", evidence.committedLotVersion(), false);
    CanonicalSnapshotJson.appendString(
        result, "committed_lot_payload_hash", evidence.committedLotPayloadHash(), false);
    appendLotList(result, "committed_lots", evidence.committedLots());
    appendLotList(result, "consumed_lots", evidence.consumedLots());
    CanonicalSnapshotJson.appendLong(
        result, "carrying_amount_minor_units", evidence.carryingAmount().minorUnits(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", evidence.instrumentId(), false);
    result.append('}');
  }

  private static FillStagedCommitStage3EvidenceV1 decodeStage3(Object value) {
    Map<String, Object> item = CanonicalSnapshotJson.requireObject(value, "stage 3 evidence");
    CanonicalSnapshotJson.requireExactKeys(item, STAGE3_KEYS, "stage 3 evidence");
    return new FillStagedCommitStage3EvidenceV1(
        CanonicalSnapshotJson.requireString(item.get("account_id"), "account_id"),
        CanonicalSnapshotJson.requireLong(
            item.get("committed_lot_version"), "committed_lot_version"),
        CanonicalSnapshotJson.requireString(
            item.get("committed_lot_payload_hash"), "committed_lot_payload_hash"),
        decodeLotList(item.get("committed_lots"), "committed_lots"),
        decodeLotList(item.get("consumed_lots"), "consumed_lots"),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                item.get("carrying_amount_minor_units"), "carrying_amount_minor_units")),
        CanonicalSnapshotJson.requireString(item.get("instrument_id"), "instrument_id"));
  }

  private static void appendLotList(StringBuilder result, String key, List<PositionLotV1> lots) {
    CanonicalSnapshotJson.appendKey(result, key, false);
    result.append('[');
    boolean first = true;
    for (PositionLotV1 lot : lots) {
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

  private static List<PositionLotV1> decodeLotList(Object value, String key) {
    List<PositionLotV1> result = new ArrayList<PositionLotV1>();
    for (Object encoded : CanonicalSnapshotJson.requireArray(value, key)) {
      Map<String, Object> lot = CanonicalSnapshotJson.requireObject(encoded, key);
      CanonicalSnapshotJson.requireExactKeys(lot, LOT_KEYS, key);
      result.add(
          new PositionLotV1(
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

  private static int indexOf(
      List<FillStagedCommitMarketStateV1> history, FillStagedCommitMarketStateV1 target) {
    for (int index = 0; index < history.size(); index++) {
      if (history.get(index).equals(target)) {
        return index;
      }
    }
    return -1;
  }

  private static void appendIntent(StringBuilder result, ExecutionIntentV1 intent) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "intent_id", intent.intentId(), true);
    CanonicalSnapshotJson.appendString(
        result, "client_request_id", intent.clientRequestId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", intent.generationId().value(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", intent.instrumentId(), false);
    CanonicalSnapshotJson.appendString(result, "side", intent.side().name(), false);
    CanonicalSnapshotJson.appendLong(result, "quantity_units", intent.quantity().units(), false);
    CanonicalSnapshotJson.appendString(result, "order_type", intent.orderType().name(), false);
    CanonicalSnapshotJson.appendString(result, "fill_policy", intent.fillPolicy().name(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "limit_price_raw",
        intent.limitPrice().isPresent() ? Long.valueOf(intent.limitPrice().get().raw()) : null,
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "trigger_price_raw",
        intent.triggerPrice().isPresent() ? Long.valueOf(intent.triggerPrice().get().raw()) : null,
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "protection_bps",
        intent.protectionBps().isPresent()
            ? Long.valueOf(intent.protectionBps().get().minorUnits())
            : null,
        false);
    CanonicalSnapshotJson.appendString(
        result, "sort_risk_priority", intent.sortKey().riskPriority().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "sort_price_priority_raw", intent.sortKey().pricePriority().raw(), false);
    CanonicalSnapshotJson.appendLong(
        result, "sort_created_moment", intent.sortKey().createdMoment(), false);
    CanonicalSnapshotJson.appendLong(
        result, "sort_sequence_no", intent.sortKey().sequenceNo(), false);
    CanonicalSnapshotJson.appendString(result, "sort_order_id", intent.sortKey().orderId(), false);
    result.append('}');
  }

  private static Price optionalPrice(Object value, String label) {
    Long raw = CanonicalSnapshotJson.optionalLong(value, label);
    return raw == null ? null : Price.ofRaw(raw.longValue());
  }

  private static RateBps optionalRate(Object value, String label) {
    Long raw = CanonicalSnapshotJson.optionalLong(value, label);
    return raw == null ? null : RateBps.ofMinorUnits(raw.longValue());
  }

  private static void checkSize(StringBuilder result) {
    if (result.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("fill snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("fill snapshot exceeds the character limit");
    }
  }

  private static String initialMarketStateHash(RuntimeFillSnapshotV1 snapshot) {
    return snapshot.marketHistory().get(0).snapshot().snapshotHash();
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }
}
