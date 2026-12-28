/*
 * 职责：在公司生命周期领域 DTO 与生成 FlatBuffers typed DTO 之间逐字段转换。
 * 边界：只复制具名字段、枚举与显式哈希；不解释字符串键树、不读取 JSON、不重算业务哈希。
 * 失败语义：缺少必需表/数组、未知枚举或版本不支持时立即抛出，不返回部分快照。
 * 线程与生命周期：静态无状态函数，输入输出均由调用方持有。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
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
import sxb.protocol.SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T;
import sxb.protocol.SxbCompanyLifecycleCompanyMarketObservationRequestV1T;
import sxb.protocol.SxbCompanyLifecycleCompanyObservationBatchRequestV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyCatalogOriginWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyIdentityWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyLifecycleSnapshotWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyMarketObservationWireV1T;
import sxb.protocol.SxbCompanyLifecycleWireCompanyObservationBatchWireV1T;
import sxb.protocol.SxbEnumCoreCompanyAggregationKindV1;
import sxb.protocol.SxbEnumCoreCompanyLifecycleBlockerV1;
import sxb.protocol.SxbEnumCoreCompanyLifecycleReasonCodeV1;
import sxb.protocol.SxbEnumCoreCompanyMarketOwnershipV1;
import sxb.protocol.SxbEnumCoreCompanyMarketVisibilityV1;
import sxb.protocol.SxbEnumCoreCompanyScanStatusV1;
import sxb.protocol.SxbEnumCoreHistoryMaturityV1;
import sxb.protocol.SxbEnumCoreInstrumentLifecycleV1;
import sxb.protocol.SxbEnumCoreMarketExistenceV1;
import sxb.protocol.SxbEnumCoreObservationQualityV1;
import sxb.protocol.SxbEnumCoreOwnershipReviewV1;

/** 公司生命周期 typed 协议的显式字段映射器。 */
final class CompanyLifecycleWireCodecV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final long CANONICAL_ENCODING_VERSION = 1L;

  private CompanyLifecycleWireCodecV1() {}

  static SxbCompanyLifecycleCompanyObservationBatchRequestV1T encodeObservationBatchRequest(
      CompanyObservationBatchV1 batch) {
    Objects.requireNonNull(batch, "batch");
    SxbCompanyLifecycleCompanyObservationBatchRequestV1T output =
        new SxbCompanyLifecycleCompanyObservationBatchRequestV1T();
    output.setScanId(batch.scanId());
    output.setIdempotencyKey(batch.idempotencyKey());
    output.setCaptureSequence(batch.captureSequence());
    output.setGameDay(batch.gameDay());
    output.setScanStatus(scanStatusCode(batch.scanStatus()));
    output.setAdapterEnabled(batch.adapterEnabled());
    output.setBaselineReady(batch.baselineReady());
    output.setEnvironmentGeneration(batch.environmentGeneration());
    output.setSourceObservationHash(batch.sourceObservationHash());
    List<CompanyMarketObservationV1> observations = batch.observations();
    SxbCompanyLifecycleCompanyMarketObservationRequestV1T[] encoded =
        new SxbCompanyLifecycleCompanyMarketObservationRequestV1T[observations.size()];
    for (int index = 0; index < observations.size(); index++) {
      encoded[index] = encodeObservationRequest(observations.get(index));
    }
    output.setObservations(encoded);
    output.setDeletionEvidenceMarketIds(batch.deletionEvidenceMarketIds().toArray(new String[0]));
    return output;
  }

  static SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T encodePolicy(
      CompanyLifecyclePolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T output =
        new SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T();
    output.setSchemaVersion(policy.schemaVersion());
    output.setCanonicalEncodingVersion(policy.canonicalEncodingVersion());
    output.setPolicyVersion(policy.policyVersion());
    output.setCompanyListingMinCompleteScans(policy.companyListingMinCompleteScans());
    output.setCompanyListingMinEconomicFlowProxy(policy.companyListingMinEconomicFlowProxy());
    output.setCompanyListingMinAssetProxy(policy.companyListingMinAssetProxy());
    output.setCompanyListingMinSectorCoveragePpm(policy.companyListingMinSectorCoverage().ppm());
    output.setIndependentMarketSplitEnabled(policy.independentMarketSplitEnabled());
    output.setIndependentMarketSplitMinMarketCount(policy.independentMarketSplitMinMarketCount());
    output.setIndependentMarketSplitMinCoveragePpm(
        policy.independentMarketSplitMinCoverage().ppm());
    output.setIndependentMarketSplitMinEconomicFlowProxy(
        policy.independentMarketSplitMinEconomicFlowProxy());
    output.setIndependentMarketSplitMinAssetProxy(policy.independentMarketSplitMinAssetProxy());
    output.setTombstoneConsecutiveCompleteMissingScans(
        policy.tombstoneConsecutiveCompleteMissingScans());
    output.setOwnershipResolutionStableScans(policy.ownershipResolutionStableScans());
    output.setRebirthConsecutiveCompleteScans(policy.rebirthConsecutiveCompleteScans());
    output.setPartialHistoryMinValidScans(policy.partialHistoryMinValidScans());
    output.setMatureHistoryMinValidScans(policy.matureHistoryMinValidScans());
    output.setStaleAfterGameDays(policy.staleAfterGameDays());
    output.setSuspensionCoverageThresholdPpm(policy.suspensionCoverageThreshold().ppm());
    output.setDelistReviewCoverageThresholdPpm(policy.delistReviewCoverageThreshold().ppm());
    output.setDelistReviewConsecutiveCompleteScans(policy.delistReviewConsecutiveCompleteScans());
    return output;
  }

  static SxbCompanyLifecycleWireCompanyLifecycleSnapshotWireV1T encodeSnapshot(
      CompanyLifecycleSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    SxbCompanyLifecycleWireCompanyLifecycleSnapshotWireV1T output =
        new SxbCompanyLifecycleWireCompanyLifecycleSnapshotWireV1T();
    output.setSchemaVersion(SCHEMA_VERSION);
    output.setCanonicalEncodingVersion(CANONICAL_ENCODING_VERSION);
    output.setEnvironmentGeneration(snapshot.environmentGeneration());
    List<CompanyLifecycleStateV1> states = snapshot.states();
    SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T[] encodedStates =
        new SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T[states.size()];
    for (int index = 0; index < states.size(); index++) {
      encodedStates[index] = encodeState(states.get(index));
    }
    output.setStates(encodedStates);
    List<CompanyLifecycleEventV1> events = snapshot.events();
    SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T[] encodedEvents =
        new SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T[events.size()];
    for (int index = 0; index < events.size(); index++) {
      encodedEvents[index] = encodeEvent(events.get(index));
    }
    output.setEvents(encodedEvents);
    List<CompanyLifecycleBatchRecordV1> batches = snapshot.batches();
    SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T[] encodedBatches =
        new SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T[batches.size()];
    for (int index = 0; index < batches.size(); index++) {
      encodedBatches[index] = encodeBatchRecord(batches.get(index));
    }
    output.setBatches(encodedBatches);
    output.setStateHash(snapshot.stateHash());
    return output;
  }

  static CompanyLifecycleSnapshotV1 decodeSnapshot(
      SxbCompanyLifecycleWireCompanyLifecycleSnapshotWireV1T source, String label) {
    if (source == null) {
      throw failure(label + " snapshot is missing");
    }
    if (source.getSchemaVersion() != SCHEMA_VERSION
        || source.getCanonicalEncodingVersion() != CANONICAL_ENCODING_VERSION) {
      throw failure(label + " snapshot version is unsupported");
    }
    SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T[] sourceStates = source.getStates();
    SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T[] sourceEvents = source.getEvents();
    SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T[] sourceBatches = source.getBatches();
    if (sourceStates == null || sourceEvents == null || sourceBatches == null) {
      throw failure(label + " snapshot arrays are missing");
    }
    List<CompanyLifecycleStateV1> states =
        new ArrayList<CompanyLifecycleStateV1>(sourceStates.length);
    for (SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T state : sourceStates) {
      states.add(decodeState(state, label + " state"));
    }
    List<CompanyLifecycleEventV1> events =
        new ArrayList<CompanyLifecycleEventV1>(sourceEvents.length);
    Map<String, CompanyLifecycleEventV1> eventsById =
        new LinkedHashMap<String, CompanyLifecycleEventV1>();
    for (SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T event : sourceEvents) {
      CompanyLifecycleEventV1 decoded = decodeEvent(event, label + " event");
      if (eventsById.put(decoded.eventId(), decoded) != null) {
        throw failure(label + " snapshot contains duplicate event ids");
      }
      events.add(decoded);
    }
    List<CompanyLifecycleBatchRecordV1> batches =
        new ArrayList<CompanyLifecycleBatchRecordV1>(sourceBatches.length);
    for (SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T batch : sourceBatches) {
      batches.add(decodeBatchRecord(batch, eventsById, label + " batch"));
    }
    long environmentGeneration = source.getEnvironmentGeneration();
    if (environmentGeneration < -1L) {
      throw failure(label + " snapshot environmentGeneration is invalid");
    }
    return CompanyLifecycleSnapshotV1.fromAuthoritativeFields(
        states,
        events,
        batches,
        environmentGeneration,
        requiredText(source.getStateHash(), label + " snapshot stateHash"));
  }

  private static SxbCompanyLifecycleWireCompanyIdentityWireV1T encodeIdentity(
      CompanyIdentityV1 identity) {
    SxbCompanyLifecycleWireCompanyIdentityWireV1T output =
        new SxbCompanyLifecycleWireCompanyIdentityWireV1T();
    output.setCompanyId(identity.companyId());
    output.setAggregationKind(aggregationCode(identity.aggregationKind()));
    output.setFactionId(identity.factionId());
    output.setNormalizedSector(identity.normalizedSector());
    output.setIndependentMarketId(identity.independentMarketId().orElse(null));
    output.setGeneration(identity.generation());
    output.setDisplayNameKey(identity.displayNameKey());
    output.setCatalogOrigin(
        identity.catalogOrigin().isPresent()
            ? encodeCatalogOrigin(identity.catalogOrigin().get())
            : null);
    return output;
  }

  private static SxbCompanyLifecycleWireCompanyCatalogOriginWireV1T encodeCatalogOrigin(
      CompanyCatalogOriginV1 origin) {
    SxbCompanyLifecycleWireCompanyCatalogOriginWireV1T output =
        new SxbCompanyLifecycleWireCompanyCatalogOriginWireV1T();
    output.setSourceModId(origin.sourceModId());
    output.setCategoryId(origin.categoryId());
    output.setProfileId(origin.profileId());
    return output;
  }

  private static SxbCompanyLifecycleWireCompanyMarketObservationWireV1T encodeObservationSnapshot(
      CompanyMarketObservationV1 observation) {
    SxbCompanyLifecycleWireCompanyMarketObservationWireV1T output =
        new SxbCompanyLifecycleWireCompanyMarketObservationWireV1T();
    output.setMarketId(observation.marketId());
    output.setMarketInstanceId(observation.marketInstanceId());
    output.setMarketFingerprintHash(observation.marketFingerprintHash());
    output.setOwnerFactionId(observation.ownerFactionId().orElse(null));
    output.setOwnership(ownershipCode(observation.ownership()));
    output.setVisibility(visibilityCode(observation.visibility()));
    output.setNormalizedSector(observation.normalizedSector());
    output.setSectorClassified(observation.sectorClassified());
    output.setCoveragePpm(observation.coverage().ppm());
    output.setEconomicFlowProxy(observation.economicFlowProxy());
    output.setAssetProxy(observation.assetProxy());
    output.setReadable(observation.readable());
    output.setActiveEconomy(observation.activeEconomy());
    output.setMarketGeneration(observation.marketGeneration());
    output.setReplacementEvidence(observation.replacementEvidence());
    return output;
  }

  private static SxbCompanyLifecycleCompanyMarketObservationRequestV1T encodeObservationRequest(
      CompanyMarketObservationV1 observation) {
    Objects.requireNonNull(observation, "observation");
    SxbCompanyLifecycleCompanyMarketObservationRequestV1T output =
        new SxbCompanyLifecycleCompanyMarketObservationRequestV1T();
    output.setMarketId(observation.marketId());
    output.setMarketInstanceId(observation.marketInstanceId());
    output.setMarketFingerprintHash(observation.marketFingerprintHash());
    output.setOwnerFactionId(observation.ownerFactionId().orElse(null));
    output.setOwnership(ownershipCode(observation.ownership()));
    output.setVisibility(visibilityCode(observation.visibility()));
    output.setNormalizedSector(observation.normalizedSector());
    output.setSectorClassified(observation.sectorClassified());
    output.setCoveragePpm(observation.coverage().ppm());
    output.setEconomicFlowProxy(observation.economicFlowProxy());
    output.setAssetProxy(observation.assetProxy());
    output.setReadable(observation.readable());
    output.setActiveEconomy(observation.activeEconomy());
    output.setMarketGeneration(observation.marketGeneration());
    output.setReplacementEvidence(observation.replacementEvidence());
    return output;
  }

  private static SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T encodeState(
      CompanyLifecycleStateV1 state) {
    SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T output =
        new SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T();
    output.setIdentity(encodeIdentity(state.identity()));
    output.setMarketExistence(marketExistenceCode(state.marketExistence()));
    output.setObservationQuality(observationQualityCode(state.observationQuality()));
    output.setHistoryMaturity(historyMaturityCode(state.historyMaturity()));
    output.setOwnershipReview(ownershipReviewCode(state.ownershipReview()));
    output.setInstrumentLifecycle(instrumentLifecycleCode(state.instrumentLifecycle()));
    output.setListed(state.listed());
    output.setLifecycleVersion(state.lifecycleVersion());
    output.setValidObservationWindows(state.validObservationWindows());
    output.setConsecutiveCompletePresentScans(state.consecutiveCompletePresentScans());
    output.setConsecutiveCompleteMissingScans(state.consecutiveCompleteMissingScans());
    output.setConsecutiveRebirthScans(state.consecutiveRebirthScans());
    output.setConsecutiveOwnershipStableScans(state.consecutiveOwnershipStableScans());
    output.setConsecutiveBelowDelistScans(state.consecutiveBelowDelistScans());
    output.setLastValidObservationGameDay(state.lastValidObservationGameDay());
    output.setLastSourceObservationHash(state.lastSourceObservationHash().orElse(null));
    output.setMarketFingerprintSetHash(state.marketFingerprintSetHash());
    output.setOwnershipEvidenceHash(state.ownershipEvidenceHash());
    output.setCoveragePpm(state.coverage().ppm());
    output.setEconomicFlowProxy(state.economicFlowProxy());
    output.setAssetProxy(state.assetProxy());
    output.setMobileEconomicFlowProxy(state.mobileEconomicFlowProxy());
    output.setMobileAssetProxy(state.mobileAssetProxy());
    output.setCoveredMarketIds(state.coveredMarketIds().toArray(new String[0]));
    List<CompanyMarketObservationV1> observations = state.marketObservations();
    SxbCompanyLifecycleWireCompanyMarketObservationWireV1T[] encodedObservations =
        new SxbCompanyLifecycleWireCompanyMarketObservationWireV1T[observations.size()];
    for (int index = 0; index < observations.size(); index++) {
      encodedObservations[index] = encodeObservationSnapshot(observations.get(index));
    }
    output.setMarketObservations(encodedObservations);
    output.setMissingMarketIds(state.missingMarketIds().toArray(new String[0]));
    Set<CompanyLifecycleBlockerV1> blockers = state.blockers();
    int[] encodedBlockers = new int[blockers.size()];
    int blockerIndex = 0;
    for (CompanyLifecycleBlockerV1 blocker : blockers) {
      encodedBlockers[blockerIndex++] = blockerCode(blocker);
    }
    output.setBlockers(encodedBlockers);
    output.setPolicyHash(state.policyHash());
    output.setStateHash(state.stateHash());
    return output;
  }

  private static SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T encodeEvent(
      CompanyLifecycleEventV1 event) {
    SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T output =
        new SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T();
    output.setEventId(event.eventId());
    output.setIdempotencyKey(event.idempotencyKey());
    output.setCompanyId(event.companyId());
    output.setBeforeState(
        event.beforeState().isPresent() ? encodeState(event.beforeState().get()) : null);
    output.setAfterState(encodeState(event.afterState()));
    output.setGameDay(event.gameDay());
    output.setSourceObservationHash(event.sourceObservationHash());
    output.setReasonCode(reasonCode(event.reasonCode()));
    output.setPolicyHash(event.policyHash());
    output.setEventHash(event.eventHash());
    return output;
  }

  private static SxbCompanyLifecycleWireCompanyObservationBatchWireV1T encodeBatchSnapshot(
      CompanyObservationBatchV1 batch) {
    SxbCompanyLifecycleWireCompanyObservationBatchWireV1T output =
        new SxbCompanyLifecycleWireCompanyObservationBatchWireV1T();
    output.setScanId(batch.scanId());
    output.setIdempotencyKey(batch.idempotencyKey());
    output.setCaptureSequence(batch.captureSequence());
    output.setGameDay(batch.gameDay());
    output.setScanStatus(scanStatusCode(batch.scanStatus()));
    output.setAdapterEnabled(batch.adapterEnabled());
    output.setBaselineReady(batch.baselineReady());
    output.setEnvironmentGeneration(batch.environmentGeneration());
    output.setSourceObservationHash(batch.sourceObservationHash());
    List<CompanyMarketObservationV1> observations = batch.sourceObservationsForPersistence();
    SxbCompanyLifecycleWireCompanyMarketObservationWireV1T[] encoded =
        new SxbCompanyLifecycleWireCompanyMarketObservationWireV1T[observations.size()];
    for (int index = 0; index < observations.size(); index++) {
      encoded[index] = encodeObservationSnapshot(observations.get(index));
    }
    output.setObservations(encoded);
    output.setDeletionEvidenceMarketIds(batch.deletionEvidenceMarketIds().toArray(new String[0]));
    return output;
  }

  private static SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T encodeBatchRecord(
      CompanyLifecycleBatchRecordV1 record) {
    SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T output =
        new SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T();
    output.setBatch(encodeBatchSnapshot(record.batch()));
    output.setPolicyHash(record.policyHash());
    List<CompanyLifecycleEventV1> events = record.events();
    String[] eventIds = new String[events.size()];
    for (int index = 0; index < events.size(); index++) {
      eventIds[index] = events.get(index).eventId();
    }
    output.setEventIds(eventIds);
    output.setBatchHash(record.batchHash());
    output.setRecordHash(record.recordHash());
    return output;
  }

  private static CompanyIdentityV1 decodeIdentity(
      SxbCompanyLifecycleWireCompanyIdentityWireV1T source, String label) {
    if (source == null) {
      throw failure(label + " identity is missing");
    }
    Optional<CompanyCatalogOriginV1> origin = Optional.empty();
    SxbCompanyLifecycleWireCompanyCatalogOriginWireV1T wireOrigin = source.getCatalogOrigin();
    if (wireOrigin != null) {
      origin =
          Optional.of(
              CompanyCatalogOriginV1.fromAuthoritativeFields(
                  requiredText(wireOrigin.getSourceModId(), label + " catalog sourceModId"),
                  requiredText(source.getFactionId(), label + " factionId"),
                  requiredText(wireOrigin.getCategoryId(), label + " catalog categoryId"),
                  requiredText(wireOrigin.getProfileId(), label + " catalog profileId")));
    }
    return CompanyIdentityV1.fromAuthoritativeFields(
        requiredText(source.getCompanyId(), label + " companyId"),
        aggregation(source.getAggregationKind(), label + " aggregationKind"),
        requiredText(source.getFactionId(), label + " factionId"),
        requiredText(source.getNormalizedSector(), label + " normalizedSector"),
        Optional.ofNullable(
            nullableText(source.getIndependentMarketId(), label + " independentMarketId")),
        source.getGeneration(),
        requiredText(source.getDisplayNameKey(), label + " displayNameKey"),
        origin);
  }

  private static CompanyMarketObservationV1 decodeObservation(
      SxbCompanyLifecycleWireCompanyMarketObservationWireV1T source, String label) {
    if (source == null) {
      throw failure(label + " market observation is missing");
    }
    return CompanyMarketObservationV1.fromAuthoritativeFields(
        requiredText(source.getMarketId(), label + " marketId"),
        requiredText(source.getMarketInstanceId(), label + " marketInstanceId"),
        requiredText(source.getMarketFingerprintHash(), label + " marketFingerprintHash"),
        Optional.ofNullable(nullableText(source.getOwnerFactionId(), label + " ownerFactionId")),
        ownership(source.getOwnership(), label + " ownership"),
        visibility(source.getVisibility(), label + " visibility"),
        requiredText(source.getNormalizedSector(), label + " normalizedSector"),
        source.getSectorClassified(),
        RatePpm.fromAuthoritativePpm(source.getCoveragePpm()),
        source.getEconomicFlowProxy(),
        source.getAssetProxy(),
        source.getReadable(),
        source.getActiveEconomy(),
        source.getMarketGeneration(),
        source.getReplacementEvidence());
  }

  static CompanyLifecycleStateV1 decodeState(
      SxbCompanyLifecycleWireCompanyLifecycleStateWireV1T source, String label) {
    if (source == null) {
      throw failure(label + " is missing");
    }
    SxbCompanyLifecycleWireCompanyMarketObservationWireV1T[] sourceObservations =
        source.getMarketObservations();
    String[] sourceCovered = source.getCoveredMarketIds();
    String[] sourceMissing = source.getMissingMarketIds();
    int[] sourceBlockers = source.getBlockers();
    if (sourceObservations == null
        || sourceCovered == null
        || sourceMissing == null
        || sourceBlockers == null) {
      throw failure(label + " arrays are missing");
    }
    List<String> covered = new ArrayList<String>(sourceCovered.length);
    for (String value : sourceCovered) {
      covered.add(requiredText(value, label + " coveredMarketId"));
    }
    List<CompanyMarketObservationV1> observations =
        new ArrayList<CompanyMarketObservationV1>(sourceObservations.length);
    for (SxbCompanyLifecycleWireCompanyMarketObservationWireV1T observation : sourceObservations) {
      observations.add(decodeObservation(observation, label + " market observation"));
    }
    Set<String> missing = new LinkedHashSet<String>();
    for (String value : sourceMissing) {
      missing.add(requiredText(value, label + " missingMarketId"));
    }
    Set<CompanyLifecycleBlockerV1> blockers = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    for (int code : sourceBlockers) {
      blockers.add(blocker(code, label + " blocker"));
    }
    return CompanyLifecycleStateV1.fromAuthoritativeFieldsWithMobile(
        decodeIdentity(source.getIdentity(), label + " identity"),
        marketExistence(source.getMarketExistence(), label + " marketExistence"),
        observationQuality(source.getObservationQuality(), label + " observationQuality"),
        historyMaturity(source.getHistoryMaturity(), label + " historyMaturity"),
        ownershipReview(source.getOwnershipReview(), label + " ownershipReview"),
        instrumentLifecycle(source.getInstrumentLifecycle(), label + " instrumentLifecycle"),
        source.getListed(),
        source.getLifecycleVersion(),
        Math.toIntExact(source.getValidObservationWindows()),
        Math.toIntExact(source.getConsecutiveCompletePresentScans()),
        Math.toIntExact(source.getConsecutiveCompleteMissingScans()),
        Math.toIntExact(source.getConsecutiveRebirthScans()),
        Math.toIntExact(source.getConsecutiveOwnershipStableScans()),
        Math.toIntExact(source.getConsecutiveBelowDelistScans()),
        source.getLastValidObservationGameDay(),
        Optional.ofNullable(
            nullableText(
                source.getLastSourceObservationHash(), label + " lastSourceObservationHash")),
        requiredText(source.getMarketFingerprintSetHash(), label + " marketFingerprintSetHash"),
        requiredText(source.getOwnershipEvidenceHash(), label + " ownershipEvidenceHash"),
        RatePpm.fromAuthoritativePpm(source.getCoveragePpm()),
        source.getEconomicFlowProxy(),
        source.getAssetProxy(),
        source.getMobileEconomicFlowProxy(),
        source.getMobileAssetProxy(),
        covered,
        observations,
        missing,
        blockers,
        requiredText(source.getPolicyHash(), label + " policyHash"),
        requiredText(source.getStateHash(), label + " stateHash"));
  }

  private static CompanyLifecycleEventV1 decodeEvent(
      SxbCompanyLifecycleWireCompanyLifecycleEventWireV1T source, String label) {
    if (source == null) {
      throw failure(label + " is missing");
    }
    Optional<CompanyLifecycleStateV1> beforeState =
        source.getBeforeState() == null
            ? Optional.<CompanyLifecycleStateV1>empty()
            : Optional.of(decodeState(source.getBeforeState(), label + " beforeState"));
    if (source.getAfterState() == null) {
      throw failure(label + " afterState is missing");
    }
    return CompanyLifecycleEventV1.fromAuthoritativeFields(
        requiredText(source.getEventId(), label + " eventId"),
        requiredText(source.getIdempotencyKey(), label + " idempotencyKey"),
        requiredText(source.getCompanyId(), label + " companyId"),
        beforeState,
        decodeState(source.getAfterState(), label + " afterState"),
        source.getGameDay(),
        requiredText(source.getSourceObservationHash(), label + " sourceObservationHash"),
        reasonCode(source.getReasonCode(), label + " reasonCode"),
        requiredText(source.getPolicyHash(), label + " policyHash"),
        requiredText(source.getEventHash(), label + " eventHash"));
  }

  private static CompanyObservationBatchV1 decodeBatch(
      SxbCompanyLifecycleWireCompanyObservationBatchWireV1T source, String label) {
    if (source == null) {
      throw failure(label + " is missing");
    }
    SxbCompanyLifecycleWireCompanyMarketObservationWireV1T[] sourceObservations =
        source.getObservations();
    String[] sourceDeletionEvidence = source.getDeletionEvidenceMarketIds();
    if (sourceObservations == null || sourceDeletionEvidence == null) {
      throw failure(label + " arrays are missing");
    }
    List<CompanyMarketObservationV1> observations =
        new ArrayList<CompanyMarketObservationV1>(sourceObservations.length);
    for (SxbCompanyLifecycleWireCompanyMarketObservationWireV1T observation : sourceObservations) {
      observations.add(decodeObservation(observation, label + " observation"));
    }
    Set<String> deletionEvidence = new LinkedHashSet<String>();
    for (String value : sourceDeletionEvidence) {
      deletionEvidence.add(requiredText(value, label + " deletionEvidenceMarketId"));
    }
    return CompanyObservationBatchV1.fromAuthoritativeFields(
        requiredText(source.getScanId(), label + " scanId"),
        requiredText(source.getIdempotencyKey(), label + " idempotencyKey"),
        source.getCaptureSequence(),
        source.getGameDay(),
        scanStatus(source.getScanStatus(), label + " scanStatus"),
        source.getAdapterEnabled(),
        source.getBaselineReady(),
        source.getEnvironmentGeneration(),
        requiredText(source.getSourceObservationHash(), label + " sourceObservationHash"),
        observations,
        deletionEvidence);
  }

  private static CompanyLifecycleBatchRecordV1 decodeBatchRecord(
      SxbCompanyLifecycleWireCompanyLifecycleBatchRecordWireV1T source,
      Map<String, CompanyLifecycleEventV1> eventsById,
      String label) {
    if (source == null) {
      throw failure(label + " is missing");
    }
    String[] eventIds = source.getEventIds();
    if (eventIds == null) {
      throw failure(label + " eventIds are missing");
    }
    List<CompanyLifecycleEventV1> events = new ArrayList<CompanyLifecycleEventV1>(eventIds.length);
    for (String eventId : eventIds) {
      CompanyLifecycleEventV1 event = eventsById.get(requiredText(eventId, label + " eventId"));
      if (event == null) {
        throw failure(label + " references a missing event");
      }
      events.add(event);
    }
    return CompanyLifecycleBatchRecordV1.fromAuthoritativeFields(
        decodeBatch(source.getBatch(), label + " batch"),
        requiredText(source.getBatchHash(), label + " batchHash"),
        requiredText(source.getPolicyHash(), label + " policyHash"),
        events,
        requiredText(source.getRecordHash(), label + " recordHash"));
  }

  private static int aggregationCode(CompanyAggregationKindV1 value) {
    switch (value) {
      case FACTION_SECTOR_CONSORTIUM:
        return SxbEnumCoreCompanyAggregationKindV1.FactionSectorConsortium;
      case INDEPENDENT_MARKET_COMPANY:
        return SxbEnumCoreCompanyAggregationKindV1.IndependentMarketCompany;
      case CATALOG_PORTABLE_COMPANY:
        return SxbEnumCoreCompanyAggregationKindV1.CatalogPortableCompany;
      default:
        throw failure("unsupported company aggregation kind");
    }
  }

  private static int marketExistenceCode(MarketExistence value) {
    switch (value) {
      case PRESENT:
        return SxbEnumCoreMarketExistenceV1.Present;
      case MISSING_CANDIDATE:
        return SxbEnumCoreMarketExistenceV1.MissingCandidate;
      case TOMBSTONE_CONFIRMED:
        return SxbEnumCoreMarketExistenceV1.TombstoneConfirmed;
      case REBIRTH_CANDIDATE:
        return SxbEnumCoreMarketExistenceV1.RebirthCandidate;
      case REPLACED:
        return SxbEnumCoreMarketExistenceV1.Replaced;
      default:
        throw failure("unsupported market existence");
    }
  }

  private static int observationQualityCode(ObservationQuality value) {
    switch (value) {
      case VALID:
        return SxbEnumCoreObservationQualityV1.Valid;
      case DEGRADED:
        return SxbEnumCoreObservationQualityV1.Degraded;
      case STALE:
        return SxbEnumCoreObservationQualityV1.Stale;
      case INVALID:
        return SxbEnumCoreObservationQualityV1.Invalid;
      default:
        throw failure("unsupported observation quality");
    }
  }

  private static int historyMaturityCode(HistoryMaturity value) {
    switch (value) {
      case COLD_START:
        return SxbEnumCoreHistoryMaturityV1.ColdStart;
      case PARTIAL_HISTORY:
        return SxbEnumCoreHistoryMaturityV1.PartialHistory;
      case MATURE:
        return SxbEnumCoreHistoryMaturityV1.Mature;
      default:
        throw failure("unsupported history maturity");
    }
  }

  private static int ownershipReviewCode(OwnershipReview value) {
    switch (value) {
      case NONE:
        return SxbEnumCoreOwnershipReviewV1.None;
      case REVIEW:
        return SxbEnumCoreOwnershipReviewV1.Review;
      case RESOLVED:
        return SxbEnumCoreOwnershipReviewV1.Resolved;
      default:
        throw failure("unsupported ownership review");
    }
  }

  private static int instrumentLifecycleCode(InstrumentLifecycle value) {
    switch (value) {
      case ACTIVE:
        return SxbEnumCoreInstrumentLifecycleV1.Active;
      case SUSPENDED:
        return SxbEnumCoreInstrumentLifecycleV1.Suspended;
      case DELIST_PENDING:
        return SxbEnumCoreInstrumentLifecycleV1.DelistPending;
      case SETTLED:
        return SxbEnumCoreInstrumentLifecycleV1.Settled;
      default:
        throw failure("unsupported instrument lifecycle");
    }
  }

  private static int ownershipCode(CompanyMarketOwnership value) {
    switch (value) {
      case NPC:
        return SxbEnumCoreCompanyMarketOwnershipV1.Npc;
      case PLAYER:
        return SxbEnumCoreCompanyMarketOwnershipV1.Player;
      case UNKNOWN:
        return SxbEnumCoreCompanyMarketOwnershipV1.Unknown;
      default:
        throw failure("unsupported company market ownership");
    }
  }

  private static int visibilityCode(CompanyMarketVisibility value) {
    switch (value) {
      case VISIBLE:
        return SxbEnumCoreCompanyMarketVisibilityV1.Visible;
      case HIDDEN:
        return SxbEnumCoreCompanyMarketVisibilityV1.Hidden;
      case TEMPORARY:
        return SxbEnumCoreCompanyMarketVisibilityV1.Temporary;
      case STORY:
        return SxbEnumCoreCompanyMarketVisibilityV1.Story;
      default:
        throw failure("unsupported company market visibility");
    }
  }

  private static int scanStatusCode(CompanyScanStatus value) {
    switch (value) {
      case COMPLETE:
        return SxbEnumCoreCompanyScanStatusV1.Complete;
      case PARTIAL:
        return SxbEnumCoreCompanyScanStatusV1.Partial;
      case ABORTED:
        return SxbEnumCoreCompanyScanStatusV1.Aborted;
      default:
        throw failure("unsupported company scan status");
    }
  }

  private static int blockerCode(CompanyLifecycleBlockerV1 value) {
    switch (value) {
      case PLAYER_OWNED_MARKET:
        return SxbEnumCoreCompanyLifecycleBlockerV1.PlayerOwnedMarket;
      case NON_PUBLIC_MARKET:
        return SxbEnumCoreCompanyLifecycleBlockerV1.NonPublicMarket;
      case UNCLASSIFIED_INDUSTRY:
        return SxbEnumCoreCompanyLifecycleBlockerV1.UnclassifiedIndustry;
      case INSUFFICIENT_COMPLETE_WINDOW:
        return SxbEnumCoreCompanyLifecycleBlockerV1.InsufficientCompleteWindow;
      case INSUFFICIENT_ECONOMIC_FLOW:
        return SxbEnumCoreCompanyLifecycleBlockerV1.InsufficientEconomicFlow;
      case INSUFFICIENT_ASSET_PROXY:
        return SxbEnumCoreCompanyLifecycleBlockerV1.InsufficientAssetProxy;
      case INSUFFICIENT_SECTOR_COVERAGE:
        return SxbEnumCoreCompanyLifecycleBlockerV1.InsufficientSectorCoverage;
      case QUALITY_NOT_VALID:
        return SxbEnumCoreCompanyLifecycleBlockerV1.QualityNotValid;
      case HISTORY_NOT_MATURE:
        return SxbEnumCoreCompanyLifecycleBlockerV1.HistoryNotMature;
      case OWNERSHIP_REVIEW:
        return SxbEnumCoreCompanyLifecycleBlockerV1.OwnershipReview;
      case MARKET_MISSING:
        return SxbEnumCoreCompanyLifecycleBlockerV1.MarketMissing;
      case INSTRUMENT_SUSPENDED:
        return SxbEnumCoreCompanyLifecycleBlockerV1.InstrumentSuspended;
      case DELIST_PENDING:
        return SxbEnumCoreCompanyLifecycleBlockerV1.DelistPending;
      case SETTLED:
        return SxbEnumCoreCompanyLifecycleBlockerV1.Settled;
      default:
        throw failure("unsupported company lifecycle blocker");
    }
  }

  private static int reasonCode(CompanyLifecycleReasonCodeV1 value) {
    switch (value) {
      case COMPANY_REGISTERED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.CompanyRegistered;
      case COMPANY_LISTED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.CompanyListed;
      case OBSERVATION_UPDATED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.ObservationUpdated;
      case QUALITY_DEGRADED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.QualityDegraded;
      case HISTORY_ADVANCED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.HistoryAdvanced;
      case OWNERSHIP_REVIEW_STARTED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.OwnershipReviewStarted;
      case OWNERSHIP_REVIEW_RESOLVED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.OwnershipReviewResolved;
      case MARKET_MISSING_CANDIDATE:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.MarketMissingCandidate;
      case MARKET_TOMBSTONE_CONFIRMED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.MarketTombstoneConfirmed;
      case MARKET_REBIRTH_CANDIDATE:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.MarketRebirthCandidate;
      case MARKET_REBIRTH_CONFIRMED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.MarketRebirthConfirmed;
      case MARKET_REPLACED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.MarketReplaced;
      case ENVIRONMENT_RESET:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.EnvironmentReset;
      case INSTRUMENT_SUSPENDED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.InstrumentSuspended;
      case DELIST_REVIEW_STARTED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.DelistReviewStarted;
      case INSTRUMENT_SETTLED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.InstrumentSettled;
      case POLICY_CHANGED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.PolicyChanged;
      case SETTLED_MARKET_IGNORED:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.SettledMarketIgnored;
      case IDEMPOTENCY_CONFLICT:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.IdempotencyConflict;
      case INVALID_OBSERVATION:
        return SxbEnumCoreCompanyLifecycleReasonCodeV1.InvalidObservation;
      default:
        throw failure("unsupported company lifecycle reason code");
    }
  }

  private static CompanyAggregationKindV1 aggregation(int code, String label) {
    return fromCode(
        CompanyAggregationKindV1.class, SxbEnumCoreCompanyAggregationKindV1.names, code, label);
  }

  private static MarketExistence marketExistence(int code, String label) {
    return fromCode(MarketExistence.class, SxbEnumCoreMarketExistenceV1.names, code, label);
  }

  private static ObservationQuality observationQuality(int code, String label) {
    return fromCode(ObservationQuality.class, SxbEnumCoreObservationQualityV1.names, code, label);
  }

  private static HistoryMaturity historyMaturity(int code, String label) {
    return fromCode(HistoryMaturity.class, SxbEnumCoreHistoryMaturityV1.names, code, label);
  }

  private static OwnershipReview ownershipReview(int code, String label) {
    return fromCode(OwnershipReview.class, SxbEnumCoreOwnershipReviewV1.names, code, label);
  }

  private static InstrumentLifecycle instrumentLifecycle(int code, String label) {
    return fromCode(InstrumentLifecycle.class, SxbEnumCoreInstrumentLifecycleV1.names, code, label);
  }

  private static CompanyMarketOwnership ownership(int code, String label) {
    return fromCode(
        CompanyMarketOwnership.class, SxbEnumCoreCompanyMarketOwnershipV1.names, code, label);
  }

  private static CompanyMarketVisibility visibility(int code, String label) {
    return fromCode(
        CompanyMarketVisibility.class, SxbEnumCoreCompanyMarketVisibilityV1.names, code, label);
  }

  private static CompanyScanStatus scanStatus(int code, String label) {
    return fromCode(CompanyScanStatus.class, SxbEnumCoreCompanyScanStatusV1.names, code, label);
  }

  private static CompanyLifecycleBlockerV1 blocker(int code, String label) {
    return fromCode(
        CompanyLifecycleBlockerV1.class, SxbEnumCoreCompanyLifecycleBlockerV1.names, code, label);
  }

  private static CompanyLifecycleReasonCodeV1 reasonCode(int code, String label) {
    return fromCode(
        CompanyLifecycleReasonCodeV1.class,
        SxbEnumCoreCompanyLifecycleReasonCodeV1.names,
        code,
        label);
  }

  private static <E extends Enum<E>> E fromCode(
      Class<E> type, String[] names, int code, String label) {
    if (names == null || code < 0 || code >= names.length) {
      throw failure(label + " enum code is unsupported: " + code);
    }
    String generated = names[code];
    StringBuilder javaName = new StringBuilder(generated.length() + 4);
    for (int index = 0; index < generated.length(); index++) {
      char current = generated.charAt(index);
      if (index > 0 && Character.isUpperCase(current)) {
        javaName.append('_');
      }
      javaName.append(Character.toUpperCase(current));
    }
    try {
      return Enum.valueOf(type, javaName.toString());
    } catch (IllegalArgumentException failure) {
      throw failure(label + " enum name is unsupported: " + generated, failure);
    }
  }

  private static String requiredText(String value, String label) {
    if (value == null || value.isEmpty()) {
      throw failure(label + " is missing");
    }
    return value;
  }

  private static String nullableText(String value, String label) {
    if (value != null && value.isEmpty()) {
      throw failure(label + " is empty");
    }
    return value;
  }

  private static IllegalArgumentException failure(String message) {
    return new IllegalArgumentException(message);
  }

  private static IllegalArgumentException failure(String message, Throwable cause) {
    return new IllegalArgumentException(message, cause);
  }
}
