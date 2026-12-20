/*
 * 职责：把 Rust committed market owner 的 canonical JSON 严格解码为 Java 只读市场状态。
 * 边界：只构造值对象，不推导报价、不补齐缺失字段，也不把解码结果写回 Java 市场运行时。
 * 失败语义：未知字段、非法枚举、哈希不一致或领域构造失败全部抛出异常。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

final class RustMarketStateDecoderV1 {
  private RustMarketStateDecoderV1() {}

  static DecodedMarketStateV1 decode(
      String marketStateJson, String expectedGeneration, long expectedLedgerTick) {
    Map<String, Object> document = strictObject(marketStateJson, "market state document");
    requireExactKeys(
        document,
        "codecVersion",
        "clockJson",
        "impactPolicyJson",
        "ledgerTick",
        "receipts",
        "officialCloseHistoryJson",
        "stateHash");
    requireLong(document, "codecVersion", 1L);
    long ledgerTick = nonNegativeLong(document, "ledgerTick");
    if (ledgerTick != expectedLedgerTick) {
      throw failure("market state ledgerTick differs from observation");
    }
    canonicalObjectText(document, "clockJson");
    canonicalObjectText(document, "impactPolicyJson");
    canonicalObjectText(document, "officialCloseHistoryJson");
    string(document, "stateHash");
    if (!(document.get("receipts") instanceof List)) {
      throw failure("market state receipts must be an array");
    }

    Map<String, Object> clock = strictObject(string(document, "clockJson"), "market clock");
    requireExactKeys(
        clock,
        "codecVersion",
        "schemaVersion",
        "canonicalEncodingVersion",
        "generationId",
        "dayId",
        "localTick",
        "ticksPerDay",
        "phase",
        "lanes",
        "stateHash");
    requireLong(clock, "codecVersion", 1L);
    requireLong(clock, "schemaVersion", 1L);
    requireLong(clock, "canonicalEncodingVersion", 1L);
    String generation = string(clock, "generationId");
    if (!expectedGeneration.equals(generation)) {
      throw failure("market clock generation differs from observation");
    }
    long dayId = nonNegativeLong(clock, "dayId");
    long localTick = nonNegativeLong(clock, "localTick");
    long ticksPerDay = positiveLong(clock, "ticksPerDay");
    String phase = string(clock, "phase");
    if (!("OPEN".equals(phase) || "CLOSED".equals(phase))) {
      throw failure("market clock phase is invalid");
    }
    Object rawLanes = clock.get("lanes");
    if (!(rawLanes instanceof List)) {
      throw failure("market clock lanes must be an array");
    }
    TreeMap<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Object rawLane : (List<?>) rawLanes) {
      Map<String, Object> lane = strictObject(rawLane, "market clock lane");
      requireExactKeys(
          lane,
          "instrumentStatus",
          "availability",
          "executablePriceRaw",
          "snapshot",
          "dayState",
          "impactState");
      LiquiditySnapshot snapshot = decodeSnapshot(strictObject(lane.get("snapshot"), "snapshot"));
      LiquidityDayState dayState = decodeDayState(strictObject(lane.get("dayState"), "dayState"));
      ImpactState impactState =
          decodeImpactState(strictObject(lane.get("impactState"), "impactState"));
      if (!generation.equals(snapshot.generationId())
          || snapshot.dayId() != dayId
          || snapshot.tick() != localTick) {
        throw failure("market lane snapshot differs from the clock fence");
      }
      InstrumentStatus status = enumValue(InstrumentStatus.class, string(lane, "instrumentStatus"));
      InstrumentAvailability availability =
          enumValue(InstrumentAvailability.class, string(lane, "availability"));
      Price executable = Price.ofRaw(positiveLong(lane, "executablePriceRaw"));
      FillStagedCommitMarketStateV1 state =
          new FillStagedCommitMarketStateV1(
              snapshot, dayState, impactState, status, availability, executable, Optional.empty());
      if (markets.put(snapshot.instrumentId(), state) != null) {
        throw failure("market clock contains duplicate lanes");
      }
    }
    if (markets.isEmpty()) {
      throw failure("market clock lanes must not be empty");
    }
    return new DecodedMarketStateV1(
        dayId, localTick, ticksPerDay, "CLOSED".equals(phase), ledgerTick, markets);
  }

  private static LiquiditySnapshot decodeSnapshot(Map<String, Object> value) {
    requireExactKeys(
        value,
        "schemaVersion",
        "canonicalEncodingVersion",
        "instrumentId",
        "tick",
        "dayId",
        "generationId",
        "cleanMarkRaw",
        "bidRaw",
        "askRaw",
        "spreadBps",
        "effectiveSpreadBps",
        "lotSizeUnits",
        "baseVolumeAtOpenUnits",
        "tickBudgetUnits",
        "dailyPlayerBudgetUnits",
        "dailyPlayerConsumedUnits",
        "permanentImpact",
        "temporaryImpactCapBps",
        "permanentImpactCapBps",
        "inventoryPressureBps",
        "inventoryPressureCapBps",
        "impactStateVersion",
        "impactStateHash",
        "liquidityPolicyVersion",
        "liquidityPolicyHash",
        "marketBaseSnapshotHash",
        "participantOpenInputId",
        "participantOpenInputHash",
        "participantLiquidityInputId",
        "participantLiquidityInputHash",
        "stateVersion",
        "snapshotHash");
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            (int) positiveLong(value, "schemaVersion"),
            (int) positiveLong(value, "canonicalEncodingVersion"),
            string(value, "instrumentId"),
            nonNegativeLong(value, "tick"),
            nonNegativeLong(value, "dayId"),
            string(value, "generationId"),
            Price.ofRaw(positiveLong(value, "cleanMarkRaw")),
            Price.ofRaw(positiveLong(value, "bidRaw")),
            Price.ofRaw(positiveLong(value, "askRaw")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "spreadBps")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "effectiveSpreadBps")),
            Quantity.ofUnits(positiveLong(value, "lotSizeUnits")),
            Quantity.ofUnits(nonNegativeLong(value, "baseVolumeAtOpenUnits")),
            Quantity.ofUnits(nonNegativeLong(value, "tickBudgetUnits")),
            Quantity.ofUnits(nonNegativeLong(value, "dailyPlayerBudgetUnits")),
            Quantity.ofUnits(nonNegativeLong(value, "dailyPlayerConsumedUnits")),
            RateBps.ofMinorUnits(requireLongValue(value, "permanentImpact")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "temporaryImpactCapBps")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "permanentImpactCapBps")),
            RateBps.ofMinorUnits(requireLongValue(value, "inventoryPressureBps")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "inventoryPressureCapBps")),
            nonNegativeLong(value, "impactStateVersion"),
            string(value, "impactStateHash"),
            nonNegativeLong(value, "liquidityPolicyVersion"),
            string(value, "liquidityPolicyHash"),
            string(value, "marketBaseSnapshotHash"),
            string(value, "participantOpenInputId"),
            string(value, "participantOpenInputHash"),
            string(value, "participantLiquidityInputId"),
            string(value, "participantLiquidityInputHash"),
            nonNegativeLong(value, "stateVersion"));
    if (!snapshot.snapshotHash().equals(string(value, "snapshotHash"))) {
      throw failure("market snapshot hash does not re-derive");
    }
    return snapshot;
  }

  private static LiquidityDayState decodeDayState(Map<String, Object> value) {
    requireExactKeys(
        value,
        "schemaVersion",
        "canonicalEncodingVersion",
        "instrumentId",
        "dayId",
        "generationId",
        "liquidityPolicyVersion",
        "liquidityPolicyHash",
        "participantOpenInputId",
        "participantOpenInputHash",
        "baseVolumeAtOpenUnits",
        "ticksPerDay",
        "tickAllocationPolicyVersion",
        "tickAllocationPolicyHash",
        "tickCumulativeBudgetUnits",
        "tickBudgetUnits",
        "tickAllocationCurveHash",
        "effectivePlayerParticipationPpm",
        "dailyPlayerBudgetUnits",
        "dailyPlayerConsumedUnits",
        "tickConsumedUnits",
        "tickCursor",
        "lastCommittedFillSeq",
        "stateVersion",
        "liquidityDayStateHash");
    LiquidityDayState state =
        LiquidityDayState.create(
            (int) positiveLong(value, "schemaVersion"),
            (int) positiveLong(value, "canonicalEncodingVersion"),
            string(value, "instrumentId"),
            nonNegativeLong(value, "dayId"),
            string(value, "generationId"),
            nonNegativeLong(value, "liquidityPolicyVersion"),
            string(value, "liquidityPolicyHash"),
            string(value, "participantOpenInputId"),
            string(value, "participantOpenInputHash"),
            Quantity.ofUnits(nonNegativeLong(value, "baseVolumeAtOpenUnits")),
            (int) positiveLong(value, "ticksPerDay"),
            nonNegativeLong(value, "tickAllocationPolicyVersion"),
            string(value, "tickAllocationPolicyHash"),
            quantities(value, "tickCumulativeBudgetUnits"),
            quantities(value, "tickBudgetUnits"),
            string(value, "tickAllocationCurveHash"),
            RatePpm.ofUnitInterval(nonNegativeLong(value, "effectivePlayerParticipationPpm")),
            Quantity.ofUnits(nonNegativeLong(value, "dailyPlayerBudgetUnits")),
            Quantity.ofUnits(nonNegativeLong(value, "dailyPlayerConsumedUnits")),
            quantities(value, "tickConsumedUnits"),
            nonNegativeLong(value, "tickCursor"),
            nonNegativeLong(value, "lastCommittedFillSeq"),
            nonNegativeLong(value, "stateVersion"));
    if (!state.liquidityDayStateHash().equals(string(value, "liquidityDayStateHash"))) {
      throw failure("liquidity day state hash does not re-derive");
    }
    return state;
  }

  private static ImpactState decodeImpactState(Map<String, Object> value) {
    requireExactKeys(
        value,
        "schemaVersion",
        "canonicalEncodingVersion",
        "instrumentId",
        "permanentImpact",
        "permanentImpactCapBps",
        "inventoryPressureBps",
        "inventoryPressureCapBps",
        "lastPressureInputHash",
        "lastPressureFillId",
        "lastDecayTick",
        "lastFillSeq",
        "mathAlgorithmVersion",
        "stateVersion",
        "impactStateHash");
    ImpactState state =
        ImpactState.create(
            (int) positiveLong(value, "schemaVersion"),
            (int) positiveLong(value, "canonicalEncodingVersion"),
            string(value, "instrumentId"),
            RateBps.ofMinorUnits(requireLongValue(value, "permanentImpact")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "permanentImpactCapBps")),
            RateBps.ofMinorUnits(requireLongValue(value, "inventoryPressureBps")),
            RateBps.ofMinorUnits(nonNegativeLong(value, "inventoryPressureCapBps")),
            optionalString(value, "lastPressureInputHash"),
            optionalString(value, "lastPressureFillId"),
            nonNegativeLong(value, "lastDecayTick"),
            nonNegativeLong(value, "lastFillSeq"),
            string(value, "mathAlgorithmVersion"),
            nonNegativeLong(value, "stateVersion"));
    if (!state.impactStateHash().equals(string(value, "impactStateHash"))) {
      throw failure("impact state hash does not re-derive");
    }
    return state;
  }

  private static List<Quantity> quantities(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (!(raw instanceof List)) {
      throw failure(field + " must be an array");
    }
    List<Quantity> result = new ArrayList<Quantity>(((List<?>) raw).size());
    for (Object item : (List<?>) raw) {
      if (!(item instanceof Long)) {
        throw failure(field + " must contain integers");
      }
      result.add(Quantity.ofUnits(((Long) item).longValue()));
    }
    return result;
  }

  private static Map<String, Object> strictObject(String source, String label) {
    return strictObject(StrictJson.parse(source), label);
  }

  private static Map<String, Object> strictObject(Object value, String label) {
    if (!(value instanceof Map)) {
      throw failure(label + " must be an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result = (Map<String, Object>) value;
    return result;
  }

  private static void canonicalObjectText(Map<String, Object> value, String field) {
    Map<String, Object> parsed = strictObject(string(value, field), field);
    if (parsed.isEmpty()) {
      throw failure(field + " must not be an empty object");
    }
  }

  private static void requireExactKeys(Map<String, Object> value, String... keys) {
    if (value.size() != keys.length) {
      throw failure("object fields are not exact");
    }
    for (String key : keys) {
      if (!value.containsKey(key)) {
        throw failure("object is missing field " + key);
      }
    }
  }

  private static String string(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (!(raw instanceof String) || ((String) raw).isEmpty()) {
      throw failure(field + " must be a non-empty string");
    }
    return (String) raw;
  }

  private static Optional<String> optionalString(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (raw == null) {
      return Optional.empty();
    }
    if (!(raw instanceof String) || ((String) raw).isEmpty()) {
      throw failure(field + " must be null or a non-empty string");
    }
    return Optional.of((String) raw);
  }

  private static long requireLong(Map<String, Object> value, String field, long expected) {
    long actual = requireLongValue(value, field);
    if (actual != expected) {
      throw failure(field + " has unsupported value");
    }
    return actual;
  }

  private static long requireLongValue(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (!(raw instanceof Long)) {
      throw failure(field + " must be an integer");
    }
    return ((Long) raw).longValue();
  }

  private static long nonNegativeLong(Map<String, Object> value, String field) {
    long actual = requireLongValue(value, field);
    if (actual < 0L) {
      throw failure(field + " must be non-negative");
    }
    return actual;
  }

  private static long positiveLong(Map<String, Object> value, String field) {
    long actual = requireLongValue(value, field);
    if (actual <= 0L) {
      throw failure(field + " must be positive");
    }
    return actual;
  }

  private static <T extends Enum<T>> T enumValue(Class<T> type, String value) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException failure) {
      throw RustMarketStateDecoderV1.failure("unknown " + type.getSimpleName() + " " + value);
    }
  }

  private static IllegalStateException failure(String message) {
    return new IllegalStateException(message);
  }

  static final class DecodedMarketStateV1 {
    final long dayId;
    final long localTick;
    final long ticksPerDay;
    final boolean closed;
    final long ledgerTick;
    final Map<String, FillStagedCommitMarketStateV1> markets;

    private DecodedMarketStateV1(
        long dayId,
        long localTick,
        long ticksPerDay,
        boolean closed,
        long ledgerTick,
        Map<String, FillStagedCommitMarketStateV1> markets) {
      this.dayId = dayId;
      this.localTick = localTick;
      this.ticksPerDay = ticksPerDay;
      this.closed = closed;
      this.ledgerTick = ledgerTick;
      this.markets =
          Collections.unmodifiableMap(
              new LinkedHashMap<String, FillStagedCommitMarketStateV1>(
                  Objects.requireNonNull(markets, "markets")));
    }
  }
}
