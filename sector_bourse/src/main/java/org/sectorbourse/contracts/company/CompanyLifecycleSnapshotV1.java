// 公司生命周期快照：组合公司身份、当前状态、追加事件和观察批次幂等记录。
// 构造时校验公司标识唯一、事件闭包、批次引用和环境代际；快照哈希绑定完整有序证据。
// 权威映射：toAbiWireFields/fromAbiWireFields 与 fromAuthoritativeFields 保留 Rust wire 的顺序和全部显式哈希，
// 不解析规范 JSON、不重排、不重算或重复业务校验。
// 最近修改：2026-12-21。
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.contracts.market.RatePpm;

/** 完整 NPC 公司生命周期内核的不可变规范快照。 */
public final class CompanyLifecycleSnapshotV1 {
  private static final Set<String> ABI_WIRE_KEYS =
      keys(
          "schemaVersion",
          "canonicalEncodingVersion",
          "environmentGeneration",
          "states",
          "events",
          "batches",
          "stateHash");
  private static final Set<String> ABI_STATE_KEYS =
      keys(
          "identity",
          "marketExistence",
          "observationQuality",
          "historyMaturity",
          "ownershipReview",
          "instrumentLifecycle",
          "listed",
          "lifecycleVersion",
          "validObservationWindows",
          "consecutiveCompletePresentScans",
          "consecutiveCompleteMissingScans",
          "consecutiveRebirthScans",
          "consecutiveOwnershipStableScans",
          "consecutiveBelowDelistScans",
          "lastValidObservationGameDay",
          "lastSourceObservationHash",
          "marketFingerprintSetHash",
          "ownershipEvidenceHash",
          "coveragePpm",
          "economicFlowProxy",
          "assetProxy",
          "coveredMarketIds",
          "marketObservations",
          "missingMarketIds",
          "blockers",
          "policyHash",
          "stateHash");
  private static final Set<String> ABI_IDENTITY_KEYS =
      keys(
          "companyId",
          "aggregationKind",
          "factionId",
          "normalizedSector",
          "independentMarketId",
          "generation",
          "displayNameKey",
          "catalogOrigin");
  private static final Set<String> ABI_CATALOG_ORIGIN_KEYS =
      keys("sourceModId", "categoryId", "profileId");
  private static final Set<String> ABI_OBSERVATION_KEYS =
      keys(
          "marketId",
          "marketInstanceId",
          "marketFingerprintHash",
          "ownerFactionId",
          "ownership",
          "visibility",
          "normalizedSector",
          "sectorClassified",
          "coveragePpm",
          "economicFlowProxy",
          "assetProxy",
          "readable",
          "activeEconomy",
          "marketGeneration",
          "replacementEvidence");
  private static final Set<String> ABI_EVENT_KEYS =
      keys(
          "eventId",
          "idempotencyKey",
          "companyId",
          "beforeState",
          "afterState",
          "gameDay",
          "sourceObservationHash",
          "reasonCode",
          "policyHash",
          "eventHash");
  private static final Set<String> ABI_BATCH_RECORD_KEYS =
      keys("batch", "policyHash", "eventIds", "batchHash", "recordHash");
  private static final Set<String> ABI_BATCH_KEYS =
      keys(
          "scanId",
          "idempotencyKey",
          "captureSequence",
          "gameDay",
          "scanStatus",
          "adapterEnabled",
          "baselineReady",
          "environmentGeneration",
          "sourceObservationHash",
          "observations",
          "deletionEvidenceMarketIds");

  private static final Comparator<CompanyLifecycleStateV1> STATE_ORDER =
      new Comparator<CompanyLifecycleStateV1>() {
        @Override
        public int compare(CompanyLifecycleStateV1 left, CompanyLifecycleStateV1 right) {
          return left.identity().companyId().compareTo(right.identity().companyId());
        }
      };
  private static final Comparator<CompanyLifecycleBatchRecordV1> BATCH_ORDER =
      new Comparator<CompanyLifecycleBatchRecordV1>() {
        @Override
        public int compare(
            CompanyLifecycleBatchRecordV1 left, CompanyLifecycleBatchRecordV1 right) {
          return left.batch().idempotencyKey().compareTo(right.batch().idempotencyKey());
        }
      };

  private final List<CompanyLifecycleStateV1> states;
  private final List<CompanyLifecycleEventV1> events;
  private final List<CompanyLifecycleBatchRecordV1> batches;
  private final long environmentGeneration;
  private final String stateHash;

  /**
   * 创建一个不可变的生命周期快照。
   *
   * @param states 已提交的公司状态
   * @param events 按提交顺序排列的只追加生命周期事件
   * @param batches 已提交的观察批次幂等记录
   * @param environmentGeneration 最后一个环境代数，或 {@code -1}
   * @throws NullPointerException 如果必需的集合或元素为 {@code null}
   * @throws IllegalArgumentException 如果标识、事件闭合或环境代数校验失败
   */
  public CompanyLifecycleSnapshotV1(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration) {
    Objects.requireNonNull(states, "states");
    Objects.requireNonNull(events, "events");
    Objects.requireNonNull(batches, "batches");
    if (environmentGeneration < -1L) {
      throw new IllegalArgumentException("environmentGeneration must be at least -1");
    }
    List<CompanyLifecycleStateV1> copiedStates =
        new ArrayList<CompanyLifecycleStateV1>(states.size());
    Set<String> companyIds = new TreeSet<String>();
    for (CompanyLifecycleStateV1 state : states) {
      CompanyLifecycleStateV1 checked = Objects.requireNonNull(state, "state");
      if (!companyIds.add(checked.identity().companyId())) {
        throw new IllegalArgumentException("snapshot contains duplicate company states");
      }
      copiedStates.add(checked);
    }
    Collections.sort(copiedStates, STATE_ORDER);
    List<CompanyLifecycleEventV1> copiedEvents =
        new ArrayList<CompanyLifecycleEventV1>(events.size());
    Set<String> eventIds = new TreeSet<String>();
    for (CompanyLifecycleEventV1 event : events) {
      CompanyLifecycleEventV1 checked = Objects.requireNonNull(event, "event");
      if (!eventIds.add(checked.eventId()) || !companyIds.contains(checked.companyId())) {
        throw new IllegalArgumentException("snapshot lifecycle event closure is invalid");
      }
      copiedEvents.add(checked);
    }
    List<CompanyLifecycleBatchRecordV1> copiedBatches =
        new ArrayList<CompanyLifecycleBatchRecordV1>(batches.size());
    Set<String> batchKeys = new TreeSet<String>();
    for (CompanyLifecycleBatchRecordV1 batch : batches) {
      CompanyLifecycleBatchRecordV1 checked = Objects.requireNonNull(batch, "batchRecord");
      if (!batchKeys.add(checked.batch().idempotencyKey())) {
        throw new IllegalArgumentException("snapshot contains duplicate observation batches");
      }
      for (CompanyLifecycleEventV1 event : checked.events()) {
        if (!eventIds.contains(event.eventId())) {
          throw new IllegalArgumentException("batch event is missing from snapshot events");
        }
      }
      copiedBatches.add(checked);
    }
    Collections.sort(copiedBatches, BATCH_ORDER);
    this.states = Collections.unmodifiableList(copiedStates);
    this.events = Collections.unmodifiableList(copiedEvents);
    this.batches = Collections.unmodifiableList(copiedBatches);
    this.environmentGeneration = environmentGeneration;
    this.stateHash =
        CompanyCanonicalHash.lifecycleSnapshotHash(
            this.states, this.events, this.batches, environmentGeneration);
  }

  private CompanyLifecycleSnapshotV1(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration,
      String stateHash) {
    this.states = Collections.unmodifiableList(new ArrayList<CompanyLifecycleStateV1>(states));
    this.events = Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
    this.batches =
        Collections.unmodifiableList(new ArrayList<CompanyLifecycleBatchRecordV1>(batches));
    this.environmentGeneration = environmentGeneration;
    this.stateHash = stateHash;
  }

  /**
   * 按 Rust 权威 wire 原样重建生命周期快照。
   *
   * <p>本工厂保留 states、events、batches 的 wire 顺序和显式 stateHash，不排序、不重算哈希、不重复闭包校验。
   */
  public static CompanyLifecycleSnapshotV1 fromAuthoritativeFields(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration,
      String stateHash) {
    return new CompanyLifecycleSnapshotV1(
        states, events, batches, environmentGeneration, stateHash);
  }

  /**
   * 把当前快照映射为 ABI 使用的 camelCase typed 字段对象。
   *
   * <p>本方法只复制字段与原始顺序，不重排、不计算哈希，也不执行业务闭包校验。
   *
   * @return 可由 JSON writer 编码为 ABI 请求字段的 typed 对象
   */
  public Map<String, Object> toAbiWireFields() {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schemaVersion", Integer.valueOf(1));
    result.put("canonicalEncodingVersion", Integer.valueOf(1));
    result.put("environmentGeneration", Long.valueOf(environmentGeneration));
    List<Object> states = new ArrayList<Object>();
    for (CompanyLifecycleStateV1 state : this.states) {
      states.add(toAbiStateWire(state));
    }
    result.put("states", states);
    List<Object> events = new ArrayList<Object>();
    for (CompanyLifecycleEventV1 event : this.events) {
      events.add(toAbiEventWire(event));
    }
    result.put("events", events);
    List<Object> batches = new ArrayList<Object>();
    for (CompanyLifecycleBatchRecordV1 batch : this.batches) {
      batches.add(toAbiBatchRecordWire(batch));
    }
    result.put("batches", batches);
    result.put("stateHash", stateHash);
    return result;
  }

  /**
   * 把 Rust 已验证的 camelCase typed 字段对象映射为不可变快照。
   *
   * <p>本方法只检查字段集合、类型和枚举名，原样保留状态、事件、批次、观测及全部哈希， 不解析规范 JSON、不重排集合、不重算哈希、不重复业务闭包校验。
   *
   * @param raw typed wire 对象
   * @param label 失败诊断标签
   * @return 保留 Rust 哈希与顺序的不可变快照
   */
  public static CompanyLifecycleSnapshotV1 fromAbiWireFields(Object raw, String label) {
    Map<String, Object> value = wireObject(raw, label);
    requireExactKeys(value, ABI_WIRE_KEYS, label);
    long schemaVersion = requiredLong(value, "schemaVersion", label);
    long canonicalEncodingVersion = requiredLong(value, "canonicalEncodingVersion", label);
    if (schemaVersion != 1L || canonicalEncodingVersion != 1L) {
      throw new IllegalArgumentException(label + " schema version is unsupported");
    }
    List<CompanyLifecycleStateV1> states = new ArrayList<CompanyLifecycleStateV1>();
    for (Map<String, Object> state : requiredObjectList(value, "states", label + " states")) {
      states.add(fromAbiStateWire(state, label + " state"));
    }
    List<CompanyLifecycleEventV1> events = new ArrayList<CompanyLifecycleEventV1>();
    Map<String, CompanyLifecycleEventV1> eventsById =
        new LinkedHashMap<String, CompanyLifecycleEventV1>();
    for (Map<String, Object> event : requiredObjectList(value, "events", label + " events")) {
      CompanyLifecycleEventV1 parsed = fromAbiEventWire(event, label + " event");
      events.add(parsed);
      eventsById.put(parsed.eventId(), parsed);
    }
    List<CompanyLifecycleBatchRecordV1> batches = new ArrayList<CompanyLifecycleBatchRecordV1>();
    for (Map<String, Object> batch : requiredObjectList(value, "batches", label + " batches")) {
      batches.add(fromAbiBatchRecordWire(batch, eventsById, label + " batch"));
    }
    long environmentGeneration = requiredLong(value, "environmentGeneration", label);
    String stateHash = requiredText(value, "stateHash", label);
    return fromAuthoritativeFields(states, events, batches, environmentGeneration, stateHash);
  }

  private static Map<String, Object> toAbiStateWire(CompanyLifecycleStateV1 state) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("identity", toAbiIdentityWire(state.identity()));
    result.put("marketExistence", state.marketExistence().name());
    result.put("observationQuality", state.observationQuality().name());
    result.put("historyMaturity", state.historyMaturity().name());
    result.put("ownershipReview", state.ownershipReview().name());
    result.put("instrumentLifecycle", state.instrumentLifecycle().name());
    result.put("listed", Boolean.valueOf(state.listed()));
    result.put("lifecycleVersion", Long.valueOf(state.lifecycleVersion()));
    result.put("validObservationWindows", Integer.valueOf(state.validObservationWindows()));
    result.put(
        "consecutiveCompletePresentScans",
        Integer.valueOf(state.consecutiveCompletePresentScans()));
    result.put(
        "consecutiveCompleteMissingScans",
        Integer.valueOf(state.consecutiveCompleteMissingScans()));
    result.put("consecutiveRebirthScans", Integer.valueOf(state.consecutiveRebirthScans()));
    result.put(
        "consecutiveOwnershipStableScans",
        Integer.valueOf(state.consecutiveOwnershipStableScans()));
    result.put("consecutiveBelowDelistScans", Integer.valueOf(state.consecutiveBelowDelistScans()));
    result.put("lastValidObservationGameDay", Long.valueOf(state.lastValidObservationGameDay()));
    result.put(
        "lastSourceObservationHash",
        state.lastSourceObservationHash().isPresent()
            ? state.lastSourceObservationHash().get()
            : null);
    result.put("marketFingerprintSetHash", state.marketFingerprintSetHash());
    result.put("ownershipEvidenceHash", state.ownershipEvidenceHash());
    result.put("coveragePpm", Long.valueOf(state.coverage().ppm()));
    result.put("economicFlowProxy", Long.valueOf(state.economicFlowProxy()));
    result.put("assetProxy", Long.valueOf(state.assetProxy()));
    result.put("coveredMarketIds", new ArrayList<String>(state.coveredMarketIds()));
    List<Object> observations = new ArrayList<Object>();
    for (CompanyMarketObservationV1 observation : state.marketObservations()) {
      observations.add(toAbiObservationWire(observation));
    }
    result.put("marketObservations", observations);
    result.put("missingMarketIds", new ArrayList<String>(state.missingMarketIds()));
    List<String> blockers = new ArrayList<String>();
    for (CompanyLifecycleBlockerV1 blocker : state.blockers()) {
      blockers.add(blocker.name());
    }
    result.put("blockers", blockers);
    result.put("policyHash", state.policyHash());
    result.put("stateHash", state.stateHash());
    return result;
  }

  private static Map<String, Object> toAbiIdentityWire(CompanyIdentityV1 identity) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("companyId", identity.companyId());
    result.put("aggregationKind", identity.aggregationKind().name());
    result.put("factionId", identity.factionId());
    result.put("normalizedSector", identity.normalizedSector());
    result.put(
        "independentMarketId",
        identity.independentMarketId().isPresent() ? identity.independentMarketId().get() : null);
    result.put("generation", Long.valueOf(identity.generation()));
    result.put("displayNameKey", identity.displayNameKey());
    if (identity.catalogOrigin().isPresent()) {
      CompanyCatalogOriginV1 origin = identity.catalogOrigin().get();
      Map<String, Object> wireOrigin = new LinkedHashMap<String, Object>();
      wireOrigin.put("sourceModId", origin.sourceModId());
      wireOrigin.put("categoryId", origin.categoryId());
      wireOrigin.put("profileId", origin.profileId());
      result.put("catalogOrigin", wireOrigin);
    } else {
      result.put("catalogOrigin", null);
    }
    return result;
  }

  private static Map<String, Object> toAbiObservationWire(CompanyMarketObservationV1 observation) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("marketId", observation.marketId());
    result.put("marketInstanceId", observation.marketInstanceId());
    result.put("marketFingerprintHash", observation.marketFingerprintHash());
    result.put(
        "ownerFactionId",
        observation.ownerFactionId().isPresent() ? observation.ownerFactionId().get() : null);
    result.put("ownership", observation.ownership().name());
    result.put("visibility", observation.visibility().name());
    result.put("normalizedSector", observation.normalizedSector());
    result.put("sectorClassified", Boolean.valueOf(observation.sectorClassified()));
    result.put("coveragePpm", Long.valueOf(observation.coverage().ppm()));
    result.put("economicFlowProxy", Long.valueOf(observation.economicFlowProxy()));
    result.put("assetProxy", Long.valueOf(observation.assetProxy()));
    result.put("readable", Boolean.valueOf(observation.readable()));
    result.put("activeEconomy", Boolean.valueOf(observation.activeEconomy()));
    result.put("marketGeneration", Long.valueOf(observation.marketGeneration()));
    result.put("replacementEvidence", Boolean.valueOf(observation.replacementEvidence()));
    return result;
  }

  private static Map<String, Object> toAbiEventWire(CompanyLifecycleEventV1 event) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("eventId", event.eventId());
    result.put("idempotencyKey", event.idempotencyKey());
    result.put("companyId", event.companyId());
    result.put(
        "beforeState",
        event.beforeState().isPresent() ? toAbiStateWire(event.beforeState().get()) : null);
    result.put("afterState", toAbiStateWire(event.afterState()));
    result.put("gameDay", Long.valueOf(event.gameDay()));
    result.put("sourceObservationHash", event.sourceObservationHash());
    result.put("reasonCode", event.reasonCode().name());
    result.put("policyHash", event.policyHash());
    result.put("eventHash", event.eventHash());
    return result;
  }

  private static Map<String, Object> toAbiBatchWire(CompanyObservationBatchV1 batch) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("scanId", batch.scanId());
    result.put("idempotencyKey", batch.idempotencyKey());
    result.put("captureSequence", Long.valueOf(batch.captureSequence()));
    result.put("gameDay", Long.valueOf(batch.gameDay()));
    result.put("scanStatus", batch.scanStatus().name());
    result.put("adapterEnabled", Boolean.valueOf(batch.adapterEnabled()));
    result.put("baselineReady", Boolean.valueOf(batch.baselineReady()));
    result.put("environmentGeneration", Long.valueOf(batch.environmentGeneration()));
    result.put("sourceObservationHash", batch.sourceObservationHash());
    List<Object> observations = new ArrayList<Object>();
    for (CompanyMarketObservationV1 observation : batch.sourceObservationsForPersistence()) {
      observations.add(toAbiObservationWire(observation));
    }
    result.put("observations", observations);
    result.put(
        "deletionEvidenceMarketIds", new ArrayList<String>(batch.deletionEvidenceMarketIds()));
    return result;
  }

  private static Map<String, Object> toAbiBatchRecordWire(CompanyLifecycleBatchRecordV1 record) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("batch", toAbiBatchWire(record.batch()));
    result.put("policyHash", record.policyHash());
    List<String> eventIds = new ArrayList<String>();
    for (CompanyLifecycleEventV1 event : record.events()) {
      eventIds.add(event.eventId());
    }
    result.put("eventIds", eventIds);
    result.put("batchHash", record.batchHash());
    result.put("recordHash", record.recordHash());
    return result;
  }

  private static CompanyLifecycleStateV1 fromAbiStateWire(Map<String, Object> value, String label) {
    requireExactKeys(value, ABI_STATE_KEYS, label);
    Optional<String> lastSourceObservationHash =
        Optional.ofNullable(nullableText(value, "lastSourceObservationHash", label));
    List<String> coveredMarketIds = requiredStringList(value, "coveredMarketIds", label);
    List<CompanyMarketObservationV1> observations = new ArrayList<CompanyMarketObservationV1>();
    for (Map<String, Object> observation :
        requiredObjectList(value, "marketObservations", label + " marketObservations")) {
      observations.add(fromAbiObservationWire(observation, label + " observation"));
    }
    Set<String> missingMarketIds = new LinkedHashSet<String>();
    missingMarketIds.addAll(requiredStringList(value, "missingMarketIds", label));
    Set<CompanyLifecycleBlockerV1> blockers = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    for (String blocker : requiredStringList(value, "blockers", label)) {
      blockers.add(enumValue(CompanyLifecycleBlockerV1.class, blocker, label + " blocker"));
    }
    return CompanyLifecycleStateV1.fromAuthoritativeFields(
        fromAbiIdentityWire(
            requiredObject(value, "identity", label + " identity"), label + " identity"),
        enumValue(
            MarketExistence.class,
            requiredText(value, "marketExistence", label),
            label + " marketExistence"),
        enumValue(
            ObservationQuality.class,
            requiredText(value, "observationQuality", label),
            label + " observationQuality"),
        enumValue(
            HistoryMaturity.class,
            requiredText(value, "historyMaturity", label),
            label + " historyMaturity"),
        enumValue(
            OwnershipReview.class,
            requiredText(value, "ownershipReview", label),
            label + " ownershipReview"),
        enumValue(
            InstrumentLifecycle.class,
            requiredText(value, "instrumentLifecycle", label),
            label + " instrumentLifecycle"),
        requiredBoolean(value, "listed", label),
        requiredLong(value, "lifecycleVersion", label),
        Math.toIntExact(requiredLong(value, "validObservationWindows", label)),
        Math.toIntExact(requiredLong(value, "consecutiveCompletePresentScans", label)),
        Math.toIntExact(requiredLong(value, "consecutiveCompleteMissingScans", label)),
        Math.toIntExact(requiredLong(value, "consecutiveRebirthScans", label)),
        Math.toIntExact(requiredLong(value, "consecutiveOwnershipStableScans", label)),
        Math.toIntExact(requiredLong(value, "consecutiveBelowDelistScans", label)),
        requiredLong(value, "lastValidObservationGameDay", label),
        lastSourceObservationHash,
        requiredText(value, "marketFingerprintSetHash", label),
        requiredText(value, "ownershipEvidenceHash", label),
        RatePpm.fromAuthoritativePpm(requiredLong(value, "coveragePpm", label)),
        requiredLong(value, "economicFlowProxy", label),
        requiredLong(value, "assetProxy", label),
        coveredMarketIds,
        observations,
        missingMarketIds,
        blockers,
        requiredText(value, "policyHash", label),
        requiredText(value, "stateHash", label));
  }

  private static CompanyIdentityV1 fromAbiIdentityWire(Map<String, Object> value, String label) {
    requireExactKeys(value, ABI_IDENTITY_KEYS, label);
    Optional<CompanyCatalogOriginV1> catalogOrigin = Optional.empty();
    Map<String, Object> rawOrigin =
        nullableObject(value, "catalogOrigin", label + " catalogOrigin");
    if (rawOrigin != null) {
      requireExactKeys(rawOrigin, ABI_CATALOG_ORIGIN_KEYS, label + " catalogOrigin");
      catalogOrigin =
          Optional.of(
              CompanyCatalogOriginV1.fromAuthoritativeFields(
                  requiredText(rawOrigin, "sourceModId", label + " catalogOrigin"),
                  requiredText(value, "factionId", label),
                  requiredText(rawOrigin, "categoryId", label + " catalogOrigin"),
                  requiredText(rawOrigin, "profileId", label + " catalogOrigin")));
    }
    return CompanyIdentityV1.fromAuthoritativeFields(
        requiredText(value, "companyId", label),
        enumValue(
            CompanyAggregationKindV1.class,
            requiredText(value, "aggregationKind", label),
            label + " aggregationKind"),
        requiredText(value, "factionId", label),
        requiredText(value, "normalizedSector", label),
        Optional.ofNullable(nullableText(value, "independentMarketId", label)),
        requiredLong(value, "generation", label),
        requiredText(value, "displayNameKey", label),
        catalogOrigin);
  }

  private static CompanyMarketObservationV1 fromAbiObservationWire(
      Map<String, Object> value, String label) {
    requireExactKeys(value, ABI_OBSERVATION_KEYS, label);
    return CompanyMarketObservationV1.fromAuthoritativeFields(
        requiredText(value, "marketId", label),
        requiredText(value, "marketInstanceId", label),
        requiredText(value, "marketFingerprintHash", label),
        Optional.ofNullable(nullableText(value, "ownerFactionId", label)),
        enumValue(
            CompanyMarketOwnership.class,
            requiredText(value, "ownership", label),
            label + " ownership"),
        enumValue(
            CompanyMarketVisibility.class,
            requiredText(value, "visibility", label),
            label + " visibility"),
        requiredText(value, "normalizedSector", label),
        requiredBoolean(value, "sectorClassified", label),
        RatePpm.fromAuthoritativePpm(requiredLong(value, "coveragePpm", label)),
        requiredLong(value, "economicFlowProxy", label),
        requiredLong(value, "assetProxy", label),
        requiredBoolean(value, "readable", label),
        requiredBoolean(value, "activeEconomy", label),
        requiredLong(value, "marketGeneration", label),
        requiredBoolean(value, "replacementEvidence", label));
  }

  private static CompanyLifecycleEventV1 fromAbiEventWire(Map<String, Object> value, String label) {
    requireExactKeys(value, ABI_EVENT_KEYS, label);
    Map<String, Object> rawBefore = nullableObject(value, "beforeState", label + " beforeState");
    Optional<CompanyLifecycleStateV1> beforeState =
        rawBefore == null
            ? Optional.empty()
            : Optional.of(fromAbiStateWire(rawBefore, label + " beforeState"));
    CompanyLifecycleStateV1 afterState =
        fromAbiStateWire(
            requiredObject(value, "afterState", label + " afterState"), label + " afterState");
    return CompanyLifecycleEventV1.fromAuthoritativeFields(
        requiredText(value, "eventId", label),
        requiredText(value, "idempotencyKey", label),
        requiredText(value, "companyId", label),
        beforeState,
        afterState,
        requiredLong(value, "gameDay", label),
        requiredText(value, "sourceObservationHash", label),
        enumValue(
            CompanyLifecycleReasonCodeV1.class,
            requiredText(value, "reasonCode", label),
            label + " reasonCode"),
        requiredText(value, "policyHash", label),
        requiredText(value, "eventHash", label));
  }

  private static CompanyObservationBatchV1 fromAbiBatchWire(
      Map<String, Object> value, String label) {
    requireExactKeys(value, ABI_BATCH_KEYS, label);
    List<CompanyMarketObservationV1> observations = new ArrayList<CompanyMarketObservationV1>();
    for (Map<String, Object> observation :
        requiredObjectList(value, "observations", label + " observations")) {
      observations.add(fromAbiObservationWire(observation, label + " observation"));
    }
    Set<String> deletionEvidenceMarketIds = new LinkedHashSet<String>();
    deletionEvidenceMarketIds.addAll(requiredStringList(value, "deletionEvidenceMarketIds", label));
    return CompanyObservationBatchV1.fromAuthoritativeFields(
        requiredText(value, "scanId", label),
        requiredText(value, "idempotencyKey", label),
        requiredLong(value, "captureSequence", label),
        requiredLong(value, "gameDay", label),
        enumValue(
            CompanyScanStatus.class,
            requiredText(value, "scanStatus", label),
            label + " scanStatus"),
        requiredBoolean(value, "adapterEnabled", label),
        requiredBoolean(value, "baselineReady", label),
        requiredLong(value, "environmentGeneration", label),
        requiredText(value, "sourceObservationHash", label),
        observations,
        deletionEvidenceMarketIds);
  }

  private static CompanyLifecycleBatchRecordV1 fromAbiBatchRecordWire(
      Map<String, Object> value, Map<String, CompanyLifecycleEventV1> eventsById, String label) {
    requireExactKeys(value, ABI_BATCH_RECORD_KEYS, label);
    CompanyObservationBatchV1 batch =
        fromAbiBatchWire(requiredObject(value, "batch", label + " batch"), label + " batch");
    List<CompanyLifecycleEventV1> events = new ArrayList<CompanyLifecycleEventV1>();
    for (String eventId : requiredStringList(value, "eventIds", label)) {
      CompanyLifecycleEventV1 event = eventsById.get(eventId);
      if (event == null) {
        throw new IllegalArgumentException(
            label + " references an event absent from snapshot.events");
      }
      events.add(event);
    }
    return CompanyLifecycleBatchRecordV1.fromAuthoritativeFields(
        batch,
        requiredText(value, "batchHash", label),
        requiredText(value, "policyHash", label),
        events,
        requiredText(value, "recordHash", label));
  }

  private static Set<String> keys(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }

  private static Map<String, Object> wireObject(Object raw, String label) {
    if (!(raw instanceof Map)) {
      throw new IllegalArgumentException(label + " must be a typed wire object");
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalArgumentException(label + " field names must be strings");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static void requireExactKeys(
      Map<String, Object> value, Set<String> expected, String label) {
    if (!value.keySet().equals(expected)) {
      Set<String> missing = new LinkedHashSet<String>(expected);
      missing.removeAll(value.keySet());
      Set<String> unknown = new LinkedHashSet<String>(value.keySet());
      unknown.removeAll(expected);
      throw new IllegalArgumentException(
          label + " fields differ; missing=" + missing + " unknown=" + unknown);
    }
  }

  private static Map<String, Object> requiredObject(
      Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof Map)) {
      throw new IllegalArgumentException(label + " must be an object");
    }
    return wireObject(raw, label);
  }

  private static Map<String, Object> nullableObject(
      Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof Map)) {
      throw new IllegalArgumentException(label + " must be an object or null");
    }
    return wireObject(raw, label);
  }

  private static List<Map<String, Object>> requiredObjectList(
      Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof List)) {
      throw new IllegalArgumentException(label + " must be an array");
    }
    List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
    int index = 0;
    for (Object item : (List<?>) raw) {
      result.add(wireObject(item, label + "[" + index + "]"));
      index++;
    }
    return result;
  }

  private static List<String> requiredStringList(
      Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof List)) {
      throw new IllegalArgumentException(label + " " + field + " must be an array");
    }
    List<String> result = new ArrayList<String>();
    for (Object item : (List<?>) raw) {
      if (!(item instanceof String)) {
        throw new IllegalArgumentException(label + " " + field + " must contain strings");
      }
      result.add((String) item);
    }
    return result;
  }

  private static String requiredText(Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof String) || ((String) raw).isEmpty()) {
      throw new IllegalArgumentException(label + " " + field + " must be a non-empty string");
    }
    return (String) raw;
  }

  private static String nullableText(Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof String)) {
      throw new IllegalArgumentException(label + " " + field + " must be a string or null");
    }
    return (String) raw;
  }

  private static long requiredLong(Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (raw instanceof Long || raw instanceof Integer) {
      return ((Number) raw).longValue();
    }
    throw new IllegalArgumentException(label + " " + field + " must be an integer");
  }

  private static boolean requiredBoolean(Map<String, Object> value, String field, String label) {
    Object raw = value.get(field);
    if (!(raw instanceof Boolean)) {
      throw new IllegalArgumentException(label + " " + field + " must be a boolean");
    }
    return ((Boolean) raw).booleanValue();
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, String value, String label) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " has an unknown enum value", exception);
    }
  }

  /**
   * 为全新的生命周期所有者返回空快照。
   *
   * @return 空的规范快照
   */
  public static CompanyLifecycleSnapshotV1 empty() {
    return new CompanyLifecycleSnapshotV1(
        Collections.<CompanyLifecycleStateV1>emptyList(),
        Collections.<CompanyLifecycleEventV1>emptyList(),
        Collections.<CompanyLifecycleBatchRecordV1>emptyList(),
        -1L);
  }

  /**
   * 返回按公司标识排序的状态。
   *
   * @return 按公司标识排序的不可变状态
   */
  public List<CompanyLifecycleStateV1> states() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleStateV1>(states));
  }

  /**
   * 返回按提交顺序排列的只追加事件。
   *
   * @return 按提交顺序排列的不可变事件
   */
  public List<CompanyLifecycleEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
  }

  /**
   * 返回按幂等键排序的观察批次记录。
   *
   * @return 按幂等键排序的不可变批次记录
   */
  public List<CompanyLifecycleBatchRecordV1> batches() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleBatchRecordV1>(batches));
  }

  /**
   * 返回最后一个环境代数，或 {@code -1}。
   *
   * @return 最后提交的环境代数，或 {@code -1}
   */
  public long environmentGeneration() {
    return environmentGeneration;
  }

  /**
   * 返回规范快照哈希。
   *
   * @return 小写 SHA-256 快照哈希
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyLifecycleSnapshotV1)) {
      return false;
    }
    CompanyLifecycleSnapshotV1 that = (CompanyLifecycleSnapshotV1) other;
    return environmentGeneration == that.environmentGeneration
        && states.equals(that.states)
        && events.equals(that.events)
        && batches.equals(that.batches)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }
}
