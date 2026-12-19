/*
 * 文件职责：编解码完整 NPC 公司生命周期快照，并验证 schema、容量、字段顺序和记录哈希。
 * 关键契约：当前 canonical 编码保留事件追加顺序；legacy 兼容只读重建历史排序。
 * 失败语义：重复/未知/缺失键、非 canonical 空白、非法枚举或哈希篡改均 fail closed。
 * 已知风险：legacy observation 顺序仅为旧 batch-hash 校验和精确重编码保留，新批次继续 canonical。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;

/** 完整 NPC 公司生命周期快照的严格 canonical JSON codec。 */
public final class CompanyLifecycleSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final int MAX_CANONICAL_CHARS = 96 * 1024 * 1024;

  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "environment_generation",
          "states",
          "events",
          "batches",
          "state_hash");
  private static final Set<String> STATE_KEYS =
      CanonicalSnapshotJson.keys(
          "identity",
          "market_existence",
          "observation_quality",
          "history_maturity",
          "ownership_review",
          "instrument_lifecycle",
          "listed",
          "lifecycle_version",
          "valid_observation_windows",
          "consecutive_complete_present_scans",
          "consecutive_complete_missing_scans",
          "consecutive_rebirth_scans",
          "consecutive_ownership_stable_scans",
          "consecutive_below_delist_scans",
          "last_valid_observation_game_day",
          "last_source_observation_hash",
          "market_fingerprint_set_hash",
          "ownership_evidence_hash",
          "coverage_ppm",
          "economic_flow_proxy",
          "asset_proxy",
          "covered_market_ids",
          "market_observations",
          "missing_market_ids",
          "blockers",
          "policy_hash",
          "state_hash");
  private static final Set<String> IDENTITY_KEYS =
      CanonicalSnapshotJson.keys(
          "company_id",
          "aggregation_kind",
          "faction_id",
          "normalized_sector",
          "independent_market_id",
          "generation",
          "display_name_key");
  private static final Set<String> CATALOG_IDENTITY_KEYS =
      CanonicalSnapshotJson.keys(
          "company_id",
          "aggregation_kind",
          "faction_id",
          "normalized_sector",
          "independent_market_id",
          "generation",
          "display_name_key",
          "catalog_origin");
  private static final Set<String> CATALOG_ORIGIN_KEYS =
      CanonicalSnapshotJson.keys("source_mod_id", "category_id", "profile_id");
  private static final Set<String> OBSERVATION_KEYS =
      CanonicalSnapshotJson.keys(
          "market_id",
          "market_instance_id",
          "market_fingerprint_hash",
          "owner_faction_id",
          "ownership",
          "visibility",
          "normalized_sector",
          "sector_classified",
          "coverage_ppm",
          "economic_flow_proxy",
          "asset_proxy",
          "readable",
          "active_economy",
          "market_generation",
          "replacement_evidence");
  private static final Set<String> EVENT_KEYS =
      CanonicalSnapshotJson.keys(
          "event_id",
          "idempotency_key",
          "company_id",
          "before_state",
          "after_state",
          "game_day",
          "source_observation_hash",
          "reason_code",
          "policy_hash",
          "event_hash");
  private static final Set<String> BATCH_RECORD_KEYS =
      CanonicalSnapshotJson.keys("batch", "policy_hash", "event_ids", "batch_hash", "record_hash");
  private static final Set<String> BATCH_KEYS =
      CanonicalSnapshotJson.keys(
          "scan_id",
          "idempotency_key",
          "capture_sequence",
          "game_day",
          "scan_status",
          "adapter_enabled",
          "baseline_ready",
          "environment_generation",
          "source_observation_hash",
          "observations",
          "deletion_evidence_market_ids");

  private CompanyLifecycleSnapshotCodec() {}

  public static String encode(CompanyLifecycleSnapshotV1 snapshot) {
    return encode(snapshot, false);
  }

  private static String encodeLegacySortedEventIds(CompanyLifecycleSnapshotV1 snapshot) {
    return encode(snapshot, true);
  }

  private static String encode(
      CompanyLifecycleSnapshotV1 snapshot, boolean legacySortBatchEventIds) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(16384);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendLong(
        result, "environment_generation", snapshot.environmentGeneration(), false);
    CanonicalSnapshotJson.appendKey(result, "states", false);
    appendStates(result, snapshot.states());
    CanonicalSnapshotJson.appendKey(result, "events", false);
    appendEvents(result, snapshot.events());
    CanonicalSnapshotJson.appendKey(result, "batches", false);
    appendBatchRecords(result, snapshot.batches(), legacySortBatchEventIds);
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  public static CompanyLifecycleSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "company lifecycle snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    List<CompanyLifecycleStateV1> states = decodeStates(root.get("states"));
    List<CompanyLifecycleEventV1> events = decodeEvents(root.get("events"));
    List<CompanyLifecycleBatchRecordV1> batches = decodeBatchRecords(root.get("batches"), events);
    CompanyLifecycleSnapshotV1 decoded =
        new CompanyLifecycleSnapshotV1(
            states,
            events,
            batches,
            CanonicalSnapshotJson.requireLong(
                root.get("environment_generation"), "environment_generation"));
    if (!decoded
        .stateHash()
        .equals(CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("company lifecycle snapshot hash mismatch");
    }
    if (!encode(decoded).equals(source) && !encodeLegacySortedEventIds(decoded).equals(source)) {
      throw new IllegalArgumentException("company lifecycle snapshot is not canonical");
    }
    return decoded;
  }

  private static void appendStates(StringBuilder result, List<CompanyLifecycleStateV1> states) {
    result.append('[');
    boolean first = true;
    for (CompanyLifecycleStateV1 state : states) {
      if (!first) {
        result.append(',');
      }
      appendState(result, state);
      first = false;
    }
    result.append(']');
  }

  private static void appendState(StringBuilder result, CompanyLifecycleStateV1 state) {
    result.append('{');
    CanonicalSnapshotJson.appendKey(result, "identity", true);
    appendIdentity(result, state.identity());
    CanonicalSnapshotJson.appendString(
        result, "market_existence", state.marketExistence().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "observation_quality", state.observationQuality().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "history_maturity", state.historyMaturity().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "ownership_review", state.ownershipReview().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "instrument_lifecycle", state.instrumentLifecycle().name(), false);
    CanonicalSnapshotJson.appendBoolean(result, "listed", state.listed(), false);
    CanonicalSnapshotJson.appendLong(result, "lifecycle_version", state.lifecycleVersion(), false);
    CanonicalSnapshotJson.appendInt(
        result, "valid_observation_windows", state.validObservationWindows(), false);
    CanonicalSnapshotJson.appendInt(
        result,
        "consecutive_complete_present_scans",
        state.consecutiveCompletePresentScans(),
        false);
    CanonicalSnapshotJson.appendInt(
        result,
        "consecutive_complete_missing_scans",
        state.consecutiveCompleteMissingScans(),
        false);
    CanonicalSnapshotJson.appendInt(
        result, "consecutive_rebirth_scans", state.consecutiveRebirthScans(), false);
    CanonicalSnapshotJson.appendInt(
        result,
        "consecutive_ownership_stable_scans",
        state.consecutiveOwnershipStableScans(),
        false);
    CanonicalSnapshotJson.appendInt(
        result, "consecutive_below_delist_scans", state.consecutiveBelowDelistScans(), false);
    CanonicalSnapshotJson.appendLong(
        result, "last_valid_observation_game_day", state.lastValidObservationGameDay(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "last_source_observation_hash",
        state.lastSourceObservationHash().isPresent()
            ? state.lastSourceObservationHash().get()
            : null,
        false);
    CanonicalSnapshotJson.appendString(
        result, "market_fingerprint_set_hash", state.marketFingerprintSetHash(), false);
    CanonicalSnapshotJson.appendString(
        result, "ownership_evidence_hash", state.ownershipEvidenceHash(), false);
    CanonicalSnapshotJson.appendLong(result, "coverage_ppm", state.coverage().ppm(), false);
    CanonicalSnapshotJson.appendLong(
        result, "economic_flow_proxy", state.economicFlowProxy(), false);
    CanonicalSnapshotJson.appendLong(result, "asset_proxy", state.assetProxy(), false);
    CanonicalSnapshotJson.appendKey(result, "covered_market_ids", false);
    appendStrings(result, state.coveredMarketIds());
    CanonicalSnapshotJson.appendKey(result, "market_observations", false);
    appendObservations(result, state.marketObservations());
    CanonicalSnapshotJson.appendKey(result, "missing_market_ids", false);
    appendStrings(result, new ArrayList<String>(state.missingMarketIds()));
    CanonicalSnapshotJson.appendKey(result, "blockers", false);
    appendEnums(result, state.blockers());
    CanonicalSnapshotJson.appendString(result, "policy_hash", state.policyHash(), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", state.stateHash(), false);
    result.append('}');
  }

  private static void appendIdentity(StringBuilder result, CompanyIdentityV1 identity) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "company_id", identity.companyId(), true);
    CanonicalSnapshotJson.appendString(
        result, "aggregation_kind", identity.aggregationKind().name(), false);
    CanonicalSnapshotJson.appendString(result, "faction_id", identity.factionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "normalized_sector", identity.normalizedSector(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "independent_market_id",
        identity.independentMarketId().isPresent() ? identity.independentMarketId().get() : null,
        false);
    CanonicalSnapshotJson.appendLong(result, "generation", identity.generation(), false);
    CanonicalSnapshotJson.appendString(
        result, "display_name_key", identity.displayNameKey(), false);
    if (identity.catalogOrigin().isPresent()) {
      CompanyCatalogOriginV1 origin = identity.catalogOrigin().get();
      CanonicalSnapshotJson.appendKey(result, "catalog_origin", false);
      result.append('{');
      CanonicalSnapshotJson.appendString(result, "source_mod_id", origin.sourceModId(), true);
      CanonicalSnapshotJson.appendString(result, "category_id", origin.categoryId(), false);
      CanonicalSnapshotJson.appendString(result, "profile_id", origin.profileId(), false);
      result.append('}');
    }
    result.append('}');
  }

  private static void appendObservations(
      StringBuilder result, List<CompanyMarketObservationV1> observations) {
    result.append('[');
    boolean first = true;
    for (CompanyMarketObservationV1 observation : observations) {
      if (!first) {
        result.append(',');
      }
      appendObservation(result, observation);
      first = false;
    }
    result.append(']');
  }

  private static void appendObservation(
      StringBuilder result, CompanyMarketObservationV1 observation) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "market_id", observation.marketId(), true);
    CanonicalSnapshotJson.appendString(
        result, "market_instance_id", observation.marketInstanceId(), false);
    CanonicalSnapshotJson.appendString(
        result, "market_fingerprint_hash", observation.marketFingerprintHash(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "owner_faction_id",
        observation.ownerFactionId().isPresent() ? observation.ownerFactionId().get() : null,
        false);
    CanonicalSnapshotJson.appendString(result, "ownership", observation.ownership().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "visibility", observation.visibility().name(), false);
    CanonicalSnapshotJson.appendString(
        result, "normalized_sector", observation.normalizedSector(), false);
    CanonicalSnapshotJson.appendBoolean(
        result, "sector_classified", observation.sectorClassified(), false);
    CanonicalSnapshotJson.appendLong(result, "coverage_ppm", observation.coverage().ppm(), false);
    CanonicalSnapshotJson.appendLong(
        result, "economic_flow_proxy", observation.economicFlowProxy(), false);
    CanonicalSnapshotJson.appendLong(result, "asset_proxy", observation.assetProxy(), false);
    CanonicalSnapshotJson.appendBoolean(result, "readable", observation.readable(), false);
    CanonicalSnapshotJson.appendBoolean(
        result, "active_economy", observation.activeEconomy(), false);
    CanonicalSnapshotJson.appendLong(
        result, "market_generation", observation.marketGeneration(), false);
    CanonicalSnapshotJson.appendBoolean(
        result, "replacement_evidence", observation.replacementEvidence(), false);
    result.append('}');
  }

  private static void appendEvents(StringBuilder result, List<CompanyLifecycleEventV1> events) {
    result.append('[');
    boolean first = true;
    for (CompanyLifecycleEventV1 event : events) {
      if (!first) {
        result.append(',');
      }
      appendEvent(result, event);
      first = false;
    }
    result.append(']');
  }

  private static void appendEvent(StringBuilder result, CompanyLifecycleEventV1 event) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "event_id", event.eventId(), true);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", event.idempotencyKey(), false);
    CanonicalSnapshotJson.appendString(result, "company_id", event.companyId(), false);
    CanonicalSnapshotJson.appendKey(result, "before_state", false);
    if (event.beforeState().isPresent()) {
      appendState(result, event.beforeState().get());
    } else {
      result.append("null");
    }
    CanonicalSnapshotJson.appendKey(result, "after_state", false);
    appendState(result, event.afterState());
    CanonicalSnapshotJson.appendLong(result, "game_day", event.gameDay(), false);
    CanonicalSnapshotJson.appendString(
        result, "source_observation_hash", event.sourceObservationHash(), false);
    CanonicalSnapshotJson.appendString(result, "reason_code", event.reasonCode().name(), false);
    CanonicalSnapshotJson.appendString(result, "policy_hash", event.policyHash(), false);
    CanonicalSnapshotJson.appendString(result, "event_hash", event.eventHash(), false);
    result.append('}');
  }

  private static void appendBatchRecords(
      StringBuilder result,
      List<CompanyLifecycleBatchRecordV1> records,
      boolean legacySortBatchEventIds) {
    result.append('[');
    boolean first = true;
    for (CompanyLifecycleBatchRecordV1 record : records) {
      if (!first) {
        result.append(',');
      }
      appendBatchRecord(result, record, legacySortBatchEventIds);
      first = false;
    }
    result.append(']');
  }

  private static void appendBatchRecord(
      StringBuilder result, CompanyLifecycleBatchRecordV1 record, boolean legacySortBatchEventIds) {
    result.append('{');
    CanonicalSnapshotJson.appendKey(result, "batch", true);
    appendBatch(result, record.batch());
    CanonicalSnapshotJson.appendString(result, "policy_hash", record.policyHash(), false);
    CanonicalSnapshotJson.appendKey(result, "event_ids", false);
    List<String> eventIds = new ArrayList<String>(record.events().size());
    for (CompanyLifecycleEventV1 event : record.events()) {
      eventIds.add(event.eventId());
    }
    if (legacySortBatchEventIds) {
      // 只读兼容在保留事件顺序之前写出的 canonical 文件。
      appendStrings(result, eventIds);
    } else {
      // 记录哈希依赖事件追加顺序。与集合语义的 String 字段不同，当前 canonical 编码绝不能对该
      // 列表排序。
      appendStringsInOrder(result, eventIds);
    }
    CanonicalSnapshotJson.appendString(result, "batch_hash", record.batchHash(), false);
    CanonicalSnapshotJson.appendString(result, "record_hash", record.recordHash(), false);
    result.append('}');
  }

  private static void appendBatch(StringBuilder result, CompanyObservationBatchV1 batch) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "scan_id", batch.scanId(), true);
    CanonicalSnapshotJson.appendString(result, "idempotency_key", batch.idempotencyKey(), false);
    CanonicalSnapshotJson.appendLong(result, "capture_sequence", batch.captureSequence(), false);
    CanonicalSnapshotJson.appendLong(result, "game_day", batch.gameDay(), false);
    CanonicalSnapshotJson.appendString(result, "scan_status", batch.scanStatus().name(), false);
    CanonicalSnapshotJson.appendBoolean(result, "adapter_enabled", batch.adapterEnabled(), false);
    CanonicalSnapshotJson.appendBoolean(result, "baseline_ready", batch.baselineReady(), false);
    CanonicalSnapshotJson.appendLong(
        result, "environment_generation", batch.environmentGeneration(), false);
    CanonicalSnapshotJson.appendString(
        result, "source_observation_hash", batch.sourceObservationHash(), false);
    CanonicalSnapshotJson.appendKey(result, "observations", false);
    appendObservations(result, batch.sourceObservationsForPersistence());
    CanonicalSnapshotJson.appendKey(result, "deletion_evidence_market_ids", false);
    appendStrings(result, new ArrayList<String>(batch.deletionEvidenceMarketIds()));
    result.append('}');
  }

  private static List<CompanyLifecycleStateV1> decodeStates(Object value) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, "states");
    List<CompanyLifecycleStateV1> result = new ArrayList<CompanyLifecycleStateV1>(values.size());
    for (Object item : values) {
      result.add(decodeState(item));
    }
    return result;
  }

  private static CompanyLifecycleStateV1 decodeState(Object value) {
    Map<String, Object> object = CanonicalSnapshotJson.requireObject(value, "company state");
    CanonicalSnapshotJson.requireExactKeys(object, STATE_KEYS, "company state");
    CompanyIdentityV1 identity = decodeIdentity(object.get("identity"));
    String encodedStateHash =
        CanonicalSnapshotJson.requireString(object.get("state_hash"), "state_hash");
    CompanyLifecycleStateV1 state =
        new CompanyLifecycleStateV1(
            identity,
            enumValue(MarketExistence.class, object.get("market_existence"), "market_existence"),
            enumValue(
                ObservationQuality.class, object.get("observation_quality"), "observation_quality"),
            enumValue(HistoryMaturity.class, object.get("history_maturity"), "history_maturity"),
            enumValue(OwnershipReview.class, object.get("ownership_review"), "ownership_review"),
            enumValue(
                InstrumentLifecycle.class,
                object.get("instrument_lifecycle"),
                "instrument_lifecycle"),
            CanonicalSnapshotJson.requireBoolean(object.get("listed"), "listed"),
            CanonicalSnapshotJson.requireLong(object.get("lifecycle_version"), "lifecycle_version"),
            CanonicalSnapshotJson.requireInt(
                object.get("valid_observation_windows"), "valid_observation_windows"),
            CanonicalSnapshotJson.requireInt(
                object.get("consecutive_complete_present_scans"),
                "consecutive_complete_present_scans"),
            CanonicalSnapshotJson.requireInt(
                object.get("consecutive_complete_missing_scans"),
                "consecutive_complete_missing_scans"),
            CanonicalSnapshotJson.requireInt(
                object.get("consecutive_rebirth_scans"), "consecutive_rebirth_scans"),
            CanonicalSnapshotJson.requireInt(
                object.get("consecutive_ownership_stable_scans"),
                "consecutive_ownership_stable_scans"),
            CanonicalSnapshotJson.requireInt(
                object.get("consecutive_below_delist_scans"), "consecutive_below_delist_scans"),
            CanonicalSnapshotJson.requireLong(
                object.get("last_valid_observation_game_day"), "last_valid_observation_game_day"),
            optionalString(
                object.get("last_source_observation_hash"), "last_source_observation_hash"),
            CanonicalSnapshotJson.requireString(
                object.get("market_fingerprint_set_hash"), "market_fingerprint_set_hash"),
            CanonicalSnapshotJson.requireString(
                object.get("ownership_evidence_hash"), "ownership_evidence_hash"),
            RatePpm.ofUnitInterval(
                CanonicalSnapshotJson.requireLong(object.get("coverage_ppm"), "coverage_ppm")),
            CanonicalSnapshotJson.requireLong(
                object.get("economic_flow_proxy"), "economic_flow_proxy"),
            CanonicalSnapshotJson.requireLong(object.get("asset_proxy"), "asset_proxy"),
            decodeStrings(object.get("covered_market_ids"), "covered_market_ids"),
            decodeObservations(object.get("market_observations")),
            new TreeSet<String>(
                decodeStrings(object.get("missing_market_ids"), "missing_market_ids")),
            decodeBlockers(object.get("blockers")),
            CanonicalSnapshotJson.requireString(object.get("policy_hash"), "policy_hash"));
    if (!encodedStateHash.equals(state.stateHash())) {
      throw new IllegalArgumentException("company state hash mismatch");
    }
    return state;
  }

  private static CompanyIdentityV1 decodeIdentity(Object value) {
    Map<String, Object> object = CanonicalSnapshotJson.requireObject(value, "company identity");
    boolean catalogBacked = object.containsKey("catalog_origin");
    CanonicalSnapshotJson.requireExactKeys(
        object, catalogBacked ? CATALOG_IDENTITY_KEYS : IDENTITY_KEYS, "company identity");
    CompanyAggregationKindV1 aggregationKind =
        enumValue(
            CompanyAggregationKindV1.class, object.get("aggregation_kind"), "aggregation_kind");
    String factionId = CanonicalSnapshotJson.requireString(object.get("faction_id"), "faction_id");
    String normalizedSector =
        CanonicalSnapshotJson.requireString(object.get("normalized_sector"), "normalized_sector");
    long generation = CanonicalSnapshotJson.requireLong(object.get("generation"), "generation");
    String displayNameKey =
        CanonicalSnapshotJson.requireString(object.get("display_name_key"), "display_name_key");
    CompanyIdentityV1 identity;
    if (catalogBacked) {
      if (aggregationKind != CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY) {
        throw new IllegalArgumentException("catalog origin requires catalog portable company");
      }
      Map<String, Object> originObject =
          CanonicalSnapshotJson.requireObject(object.get("catalog_origin"), "catalog origin");
      CanonicalSnapshotJson.requireExactKeys(originObject, CATALOG_ORIGIN_KEYS, "catalog origin");
      CompanyCatalogOriginV1 origin =
          new CompanyCatalogOriginV1(
              CanonicalSnapshotJson.requireString(
                  originObject.get("source_mod_id"), "source_mod_id"),
              factionId,
              CanonicalSnapshotJson.requireString(originObject.get("category_id"), "category_id"),
              CanonicalSnapshotJson.requireString(originObject.get("profile_id"), "profile_id"));
      identity =
          CompanyIdentityV1.fromCatalog(origin, normalizedSector, generation, displayNameKey);
    } else {
      identity =
          new CompanyIdentityV1(
              aggregationKind,
              factionId,
              normalizedSector,
              optionalString(object.get("independent_market_id"), "independent_market_id"),
              generation,
              displayNameKey);
    }
    if (!identity
        .companyId()
        .equals(CanonicalSnapshotJson.requireString(object.get("company_id"), "company_id"))) {
      throw new IllegalArgumentException("company identity hash mismatch");
    }
    return identity;
  }

  private static List<CompanyMarketObservationV1> decodeObservations(Object value) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, "market_observations");
    List<CompanyMarketObservationV1> result =
        new ArrayList<CompanyMarketObservationV1>(values.size());
    for (Object item : values) {
      Map<String, Object> object = CanonicalSnapshotJson.requireObject(item, "market observation");
      CanonicalSnapshotJson.requireExactKeys(object, OBSERVATION_KEYS, "market observation");
      result.add(
          new CompanyMarketObservationV1(
              CanonicalSnapshotJson.requireString(object.get("market_id"), "market_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("market_instance_id"), "market_instance_id"),
              CanonicalSnapshotJson.requireString(
                  object.get("market_fingerprint_hash"), "market_fingerprint_hash"),
              optionalString(object.get("owner_faction_id"), "owner_faction_id"),
              enumValue(CompanyMarketOwnership.class, object.get("ownership"), "ownership"),
              enumValue(CompanyMarketVisibility.class, object.get("visibility"), "visibility"),
              CanonicalSnapshotJson.requireString(
                  object.get("normalized_sector"), "normalized_sector"),
              CanonicalSnapshotJson.requireBoolean(
                  object.get("sector_classified"), "sector_classified"),
              RatePpm.ofUnitInterval(
                  CanonicalSnapshotJson.requireLong(object.get("coverage_ppm"), "coverage_ppm")),
              CanonicalSnapshotJson.requireLong(
                  object.get("economic_flow_proxy"), "economic_flow_proxy"),
              CanonicalSnapshotJson.requireLong(object.get("asset_proxy"), "asset_proxy"),
              CanonicalSnapshotJson.requireBoolean(object.get("readable"), "readable"),
              CanonicalSnapshotJson.requireBoolean(object.get("active_economy"), "active_economy"),
              CanonicalSnapshotJson.requireLong(
                  object.get("market_generation"), "market_generation"),
              CanonicalSnapshotJson.requireBoolean(
                  object.get("replacement_evidence"), "replacement_evidence")));
    }
    return result;
  }

  private static List<CompanyLifecycleEventV1> decodeEvents(Object value) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, "events");
    List<CompanyLifecycleEventV1> result = new ArrayList<CompanyLifecycleEventV1>(values.size());
    for (Object item : values) {
      result.add(decodeEvent(item));
    }
    return result;
  }

  private static CompanyLifecycleEventV1 decodeEvent(Object value) {
    Map<String, Object> object = CanonicalSnapshotJson.requireObject(value, "lifecycle event");
    CanonicalSnapshotJson.requireExactKeys(object, EVENT_KEYS, "lifecycle event");
    Optional<CompanyLifecycleStateV1> before =
        object.get("before_state") == null
            ? Optional.<CompanyLifecycleStateV1>empty()
            : Optional.of(decodeState(object.get("before_state")));
    CompanyLifecycleEventV1 event =
        new CompanyLifecycleEventV1(
            CanonicalSnapshotJson.requireString(object.get("event_id"), "event_id"),
            CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
            CanonicalSnapshotJson.requireString(object.get("company_id"), "company_id"),
            before,
            decodeState(object.get("after_state")),
            CanonicalSnapshotJson.requireLong(object.get("game_day"), "game_day"),
            CanonicalSnapshotJson.requireString(
                object.get("source_observation_hash"), "source_observation_hash"),
            enumValue(CompanyLifecycleReasonCodeV1.class, object.get("reason_code"), "reason_code"),
            CanonicalSnapshotJson.requireString(object.get("policy_hash"), "policy_hash"));
    if (!event
        .eventHash()
        .equals(CanonicalSnapshotJson.requireString(object.get("event_hash"), "event_hash"))) {
      throw new IllegalArgumentException("company lifecycle event hash mismatch");
    }
    return event;
  }

  private static List<CompanyLifecycleBatchRecordV1> decodeBatchRecords(
      Object value, List<CompanyLifecycleEventV1> events) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, "batches");
    List<CompanyLifecycleBatchRecordV1> result =
        new ArrayList<CompanyLifecycleBatchRecordV1>(values.size());
    for (Object item : values) {
      Map<String, Object> object = CanonicalSnapshotJson.requireObject(item, "batch record");
      CanonicalSnapshotJson.requireExactKeys(object, BATCH_RECORD_KEYS, "batch record");
      CompanyObservationBatchV1 batch = decodeBatch(object.get("batch"));
      List<CompanyLifecycleEventV1> batchEvents =
          resolveEvents(decodeStrings(object.get("event_ids"), "event_ids"), events);
      CompanyLifecycleBatchRecordV1 record =
          new CompanyLifecycleBatchRecordV1(
              batch,
              CanonicalSnapshotJson.requireString(object.get("policy_hash"), "policy_hash"),
              batchEvents);
      String expectedBatchHash =
          CanonicalSnapshotJson.requireString(object.get("batch_hash"), "batch_hash");
      String expectedRecordHash =
          CanonicalSnapshotJson.requireString(object.get("record_hash"), "record_hash");
      if (!record.batchHash().equals(expectedBatchHash)) {
        throw new IllegalArgumentException(
            "company lifecycle batch hash mismatch for " + batch.scanId());
      }
      if (!record.recordHash().equals(expectedRecordHash)) {
        // Legacy canonical 编码对 event_ids 排序，但 recordHash 使用追加顺序。必须从快照不可变
        // commit-order 事件列表重建唯一允许的 legacy 顺序，再要求已存 record hash 验证重建结果。
        List<CompanyLifecycleEventV1> commitOrderEvents =
            resolveEventsInCommitOrder(decodeStrings(object.get("event_ids"), "event_ids"), events);
        record =
            new CompanyLifecycleBatchRecordV1(
                batch,
                CanonicalSnapshotJson.requireString(object.get("policy_hash"), "policy_hash"),
                commitOrderEvents);
      }
      if (!record.recordHash().equals(expectedRecordHash)) {
        throw new IllegalArgumentException(
            "company lifecycle record hash mismatch for " + batch.scanId());
      }
      result.add(record);
    }
    return result;
  }

  private static CompanyObservationBatchV1 decodeBatch(Object value) {
    Map<String, Object> object = CanonicalSnapshotJson.requireObject(value, "observation batch");
    CanonicalSnapshotJson.requireExactKeys(object, BATCH_KEYS, "observation batch");
    return new CompanyObservationBatchV1(
        CanonicalSnapshotJson.requireString(object.get("scan_id"), "scan_id"),
        CanonicalSnapshotJson.requireString(object.get("idempotency_key"), "idempotency_key"),
        CanonicalSnapshotJson.requireLong(object.get("capture_sequence"), "capture_sequence"),
        CanonicalSnapshotJson.requireLong(object.get("game_day"), "game_day"),
        enumValue(CompanyScanStatus.class, object.get("scan_status"), "scan_status"),
        CanonicalSnapshotJson.requireBoolean(object.get("adapter_enabled"), "adapter_enabled"),
        CanonicalSnapshotJson.requireBoolean(object.get("baseline_ready"), "baseline_ready"),
        CanonicalSnapshotJson.requireLong(
            object.get("environment_generation"), "environment_generation"),
        CanonicalSnapshotJson.requireString(
            object.get("source_observation_hash"), "source_observation_hash"),
        decodeObservations(object.get("observations")),
        new TreeSet<String>(
            decodeStrings(
                object.get("deletion_evidence_market_ids"), "deletion_evidence_market_ids")),
        // SXB-RISK: 序列化 observation 顺序仅为 legacy batch-hash 校验和精确重编码保留；
        // 新 runtime batch 继续存储 canonical 顺序。
        true);
  }

  private static List<CompanyLifecycleEventV1> resolveEvents(
      List<String> eventIds, List<CompanyLifecycleEventV1> events) {
    Map<String, CompanyLifecycleEventV1> byId =
        new java.util.TreeMap<String, CompanyLifecycleEventV1>();
    for (CompanyLifecycleEventV1 event : events) {
      byId.put(event.eventId(), event);
    }
    List<CompanyLifecycleEventV1> result = new ArrayList<CompanyLifecycleEventV1>(eventIds.size());
    Set<String> seen = new TreeSet<String>();
    for (String eventId : eventIds) {
      if (!seen.add(eventId) || !byId.containsKey(eventId)) {
        throw new IllegalArgumentException("batch event identity is missing or duplicated");
      }
      result.add(byId.get(eventId));
    }
    return result;
  }

  private static List<CompanyLifecycleEventV1> resolveEventsInCommitOrder(
      List<String> eventIds, List<CompanyLifecycleEventV1> events) {
    Set<String> expected = new TreeSet<String>();
    for (String eventId : eventIds) {
      if (!expected.add(eventId)) {
        throw new IllegalArgumentException("batch event identity is duplicated");
      }
    }
    List<CompanyLifecycleEventV1> result = new ArrayList<CompanyLifecycleEventV1>();
    for (CompanyLifecycleEventV1 event : events) {
      if (expected.remove(event.eventId())) {
        result.add(event);
      }
    }
    if (!expected.isEmpty()) {
      throw new IllegalArgumentException("batch event identity is missing");
    }
    return result;
  }

  private static List<String> decodeStrings(Object value, String label) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, label);
    List<String> result = new ArrayList<String>(values.size());
    for (Object item : values) {
      result.add(CanonicalSnapshotJson.requireString(item, label + " entry"));
    }
    return result;
  }

  private static Set<CompanyLifecycleBlockerV1> decodeBlockers(Object value) {
    List<Object> values = CanonicalSnapshotJson.requireArray(value, "blockers");
    Set<CompanyLifecycleBlockerV1> result = new TreeSet<CompanyLifecycleBlockerV1>();
    for (Object item : values) {
      if (!result.add(enumValue(CompanyLifecycleBlockerV1.class, item, "lifecycle blocker"))) {
        throw new IllegalArgumentException("duplicate lifecycle blocker");
      }
    }
    return result;
  }

  private static Optional<String> optionalString(Object value, String label) {
    String decoded = CanonicalSnapshotJson.optionalString(value, label);
    return decoded == null ? Optional.<String>empty() : Optional.of(decoded);
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, Object value, String label) {
    String text = CanonicalSnapshotJson.requireString(value, label);
    try {
      return Enum.valueOf(type, text);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " has an unknown enum value", exception);
    }
  }

  private static void appendStrings(StringBuilder result, List<String> values) {
    List<String> ordered = new ArrayList<String>(values);
    Collections.sort(ordered);
    appendStringsInOrder(result, ordered);
  }

  private static void appendStringsInOrder(StringBuilder result, List<String> ordered) {
    result.append('[');
    boolean first = true;
    for (String value : ordered) {
      if (!first) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(result, value);
      first = false;
    }
    result.append(']');
  }

  private static void appendEnums(StringBuilder result, Set<CompanyLifecycleBlockerV1> values) {
    List<String> names = new ArrayList<String>(values.size());
    for (CompanyLifecycleBlockerV1 value : values) {
      names.add(value.name());
    }
    appendStrings(result, names);
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("company lifecycle snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("company lifecycle snapshot exceeds the character limit");
    }
  }
}
