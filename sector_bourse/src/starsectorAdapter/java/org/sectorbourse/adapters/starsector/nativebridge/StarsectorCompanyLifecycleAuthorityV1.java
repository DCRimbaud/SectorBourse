/*
 * 职责：把公司生命周期值型命令与 typed wire 快照映射到 live handle 传输，并严格校验返回结果。
 * 边界：不推导公司身份、政策或结算规则；不解析规范快照 JSON，只映射 Rust 已校验的 DTO 字段。
 * 失败语义：响应状态、typed 快照、顶层 state hash、事件闭包或候选身份任一不一致立即失败。
 * 最近修改：2026-12-21。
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
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSettlementPort;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapLifecyclePolicyV1;

/** 公司生命周期端口在 live handle 上的强类型适配器。 */
public final class StarsectorCompanyLifecycleAuthorityV1
    implements CompanyLifecycleAuthorityPortV1 {
  private final LiveRuntimeClientV1 client;

  StarsectorCompanyLifecycleAuthorityV1(LiveRuntimeClientV1 client) {
    this.client = Objects.requireNonNull(client, "client");
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 observe(
      CompanyCatalogV1 catalog, CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy) {
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("catalogJson", catalogJson(catalog));
    fields.put("batch", encodeBatch(batch));
    fields.put("policy", encodePolicy(policy));
    CommandSnapshot parsed = execute("OBSERVE", fields);
    return parseMutationResult(parsed.clientResult, parsed.snapshot);
  }

  /** {@inheritDoc} */
  @Override
  public void installSnapshot(CompanyLifecycleSnapshotV1 snapshot, CompanyCatalogV1 catalog) {
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("snapshot", LiveRuntimeClientV1.companyLifecycleSnapshotWireV1(snapshot));
    fields.put("catalogJson", catalogJson(catalog));
    CommandSnapshot parsed = execute("INSTALL_SNAPSHOT", fields);
    if (!(parsed.clientResult.status().equals("APPLIED")
            || parsed.clientResult.status().equals("UNCHANGED"))
        || !parsed.snapshot.equals(snapshot)) {
      throw new IllegalStateException(
          "company lifecycle snapshot install was not round-trip exact");
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<CompanyLifecycleSnapshotV1> readSnapshot() {
    Optional<LiveRuntimeClientV1.CompanyLifecycleSnapshotResultV1> result =
        client.readCompanyLifecycleSnapshot(client.observation().sequence());
    if (!result.isPresent()) {
      return Optional.empty();
    }
    return Optional.of(result.get().snapshot());
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 markSettled(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("companyId", companyId);
    fields.put("gameDay", Long.valueOf(gameDay));
    fields.put("sourceObservationHash", sourceObservationHash);
    fields.put("idempotencyKey", idempotencyKey);
    fields.put("policy", encodePolicy(policy));
    CommandSnapshot parsed = execute("MARK_SETTLED", fields);
    return parseMutationResult(parsed.clientResult, parsed.snapshot);
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 resolveOwnership(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("companyId", companyId);
    fields.put("gameDay", Long.valueOf(gameDay));
    fields.put("sourceObservationHash", sourceObservationHash);
    fields.put("idempotencyKey", idempotencyKey);
    fields.put("policy", encodePolicy(policy));
    CommandSnapshot parsed = execute("RESOLVE_OWNERSHIP", fields);
    return parseMutationResult(parsed.clientResult, parsed.snapshot);
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleSettlementPort.CompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay) {
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("companyId", companyId);
    fields.put("expectedStateHash", expectedStateHash);
    fields.put("settlementId", settlementId);
    fields.put("settlementEvidenceHash", settlementEvidenceHash);
    fields.put("gameDay", Long.valueOf(gameDay));
    CommandSnapshot parsed = execute("PREPARE_SETTLED", fields);
    if (!parsed.clientResult.status().equals("PREPARED")
        || parsed.clientResult.candidateId() == null) {
      throw new IllegalStateException("company settlement preparation returned no candidate");
    }
    return new Candidate(this, parsed.clientResult.candidateId().longValue());
  }

  /** {@inheritDoc} */
  @Override
  public void publishPrepared(CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate) {
    Candidate checked = requireCandidate(candidate);
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("candidateId", Long.valueOf(checked.candidateId));
    CommandSnapshot parsed = execute("PUBLISH_PREPARED", fields);
    if (!parsed.clientResult.status().equals("PUBLISHED")
        && !parsed.clientResult.status().equals("UNCHANGED")) {
      throw new IllegalStateException("company settlement publish returned unexpected status");
    }
  }

  /** {@inheritDoc} */
  @Override
  public void rollbackPrepared(
      CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate) {
    Candidate checked = requireCandidate(candidate);
    Map<String, Object> fields = new LinkedHashMap<String, Object>();
    fields.put("candidateId", Long.valueOf(checked.candidateId));
    CommandSnapshot parsed = execute("ROLLBACK_PREPARED", fields);
    if (!parsed.clientResult.status().equals("ROLLED_BACK")
        && !parsed.clientResult.status().equals("UNCHANGED")) {
      throw new IllegalStateException("company settlement rollback returned unexpected status");
    }
  }

  private CommandSnapshot execute(String kind, Map<String, Object> fields) {
    LiveRuntimeClientV1.CompanyLifecycleCommandResultV1 result =
        client.companyLifecycleCommand(kind, fields);
    CompanyLifecycleSnapshotV1 snapshot = result.snapshot();
    return new CommandSnapshot(result, snapshot);
  }

  private static CompanyLifecycleMutationResultV1 parseMutationResult(
      LiveRuntimeClientV1.CompanyLifecycleCommandResultV1 result,
      CompanyLifecycleSnapshotV1 snapshot) {
    CompanyLifecycleMutationStatusV1 status =
        CompanyLifecycleMutationStatusV1.valueOf(result.status());
    List<CompanyLifecycleEventV1> events = eventsByKey(snapshot, result.eventKeys());
    if (status == CompanyLifecycleMutationStatusV1.APPLIED) {
      return CompanyLifecycleMutationResultV1.applied(events);
    }
    if (status == CompanyLifecycleMutationStatusV1.REPLAYED) {
      return CompanyLifecycleMutationResultV1.replayed(events);
    }
    if (status == CompanyLifecycleMutationStatusV1.CONFLICT) {
      if (result.reasonCode() == null
          || !CompanyLifecycleReasonCodeV1.IDEMPOTENCY_CONFLICT
              .name()
              .equals(result.reasonCode())) {
        throw new IllegalStateException("company lifecycle conflict reason is inconsistent");
      }
      return CompanyLifecycleMutationResultV1.conflict();
    }
    if (status == CompanyLifecycleMutationStatusV1.REJECTED && result.reasonCode() != null) {
      return CompanyLifecycleMutationResultV1.rejected(
          CompanyLifecycleReasonCodeV1.valueOf(result.reasonCode()));
    }
    throw new IllegalStateException("company lifecycle mutation status is unsupported");
  }

  private static List<CompanyLifecycleEventV1> eventsByKey(
      CompanyLifecycleSnapshotV1 snapshot, List<String> keys) {
    Map<String, CompanyLifecycleEventV1> byKey = new TreeMap<String, CompanyLifecycleEventV1>();
    for (CompanyLifecycleEventV1 event : snapshot.events()) {
      if (byKey.put(event.idempotencyKey(), event) != null) {
        throw new IllegalStateException("company lifecycle snapshot has duplicate event key");
      }
    }
    List<CompanyLifecycleEventV1> result = new ArrayList<CompanyLifecycleEventV1>(keys.size());
    for (String key : keys) {
      CompanyLifecycleEventV1 event = byKey.get(key);
      if (event == null) {
        throw new IllegalStateException("company lifecycle result references a missing event");
      }
      result.add(event);
    }
    return Collections.unmodifiableList(result);
  }

  /** 编码公司目录为跨边界规范对象文本。 */
  public static String encodeCatalog(CompanyCatalogV1 catalog) {
    return catalogJson(catalog);
  }

  private static String catalogJson(CompanyCatalogV1 catalog) {
    List<Object> entries = new ArrayList<Object>();
    for (CompanyCatalogEntryV1 entry : Objects.requireNonNull(catalog, "catalog").entries()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("companyId", entry.companyId());
      item.put("profileId", entry.profileId());
      item.put("sourceModId", entry.sourceModId());
      item.put("factionId", entry.factionId());
      item.put("categoryId", entry.categoryId());
      item.put("chineseName", entry.chineseName());
      item.put("englishName", entry.englishName());
      item.put("ticker", entry.ticker());
      item.put("catalogSource", entry.catalogSource());
      item.put("runtimeState", entry.runtimeState());
      if (entry.displayNameOverride().isPresent()) {
        item.put("displayNameOverride", entry.displayNameOverride().get());
      }
      entries.add(item);
    }
    Map<String, Object> document = new LinkedHashMap<String, Object>();
    document.put("entries", entries);
    return LiveRuntimeJsonWriteV1.write(document);
  }

  /** 编码公司观察批次为 ABI117 同构对象。 */
  public static Map<String, Object> encodeBatch(CompanyObservationBatchV1 batch) {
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
    for (CompanyMarketObservationV1 item : batch.observations()) {
      observations.add(observationJson(item));
    }
    result.put("observations", observations);
    result.put(
        "deletionEvidenceMarketIds", new ArrayList<String>(batch.deletionEvidenceMarketIds()));
    return result;
  }

  private static Map<String, Object> observationJson(CompanyMarketObservationV1 item) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("marketId", item.marketId());
    result.put("marketInstanceId", item.marketInstanceId());
    result.put("marketFingerprintHash", item.marketFingerprintHash());
    if (item.ownerFactionId().isPresent()) {
      result.put("ownerFactionId", item.ownerFactionId().get());
    }
    result.put("ownership", item.ownership().name());
    result.put("visibility", item.visibility().name());
    result.put("normalizedSector", item.normalizedSector());
    result.put("sectorClassified", Boolean.valueOf(item.sectorClassified()));
    result.put("coveragePpm", Long.valueOf(item.coverage().ppm()));
    result.put("economicFlowProxy", Long.valueOf(item.economicFlowProxy()));
    result.put("assetProxy", Long.valueOf(item.assetProxy()));
    result.put("readable", Boolean.valueOf(item.readable()));
    result.put("activeEconomy", Boolean.valueOf(item.activeEconomy()));
    result.put("marketGeneration", Long.valueOf(item.marketGeneration()));
    result.put("replacementEvidence", Boolean.valueOf(item.replacementEvidence()));
    return result;
  }

  /** 编码公司生命周期策略为 ABI117 同构对象。 */
  public static Map<String, Object> encodePolicy(CompanyLifecyclePolicyV1 policy) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schemaVersion", Integer.valueOf(policy.schemaVersion()));
    result.put("canonicalEncodingVersion", Integer.valueOf(policy.canonicalEncodingVersion()));
    result.put("policyVersion", policy.policyVersion());
    result.put(
        "companyListingMinCompleteScans", Integer.valueOf(policy.companyListingMinCompleteScans()));
    result.put(
        "companyListingMinEconomicFlowProxy",
        Long.valueOf(policy.companyListingMinEconomicFlowProxy()));
    result.put("companyListingMinAssetProxy", Long.valueOf(policy.companyListingMinAssetProxy()));
    result.put(
        "companyListingMinSectorCoveragePpm",
        Long.valueOf(policy.companyListingMinSectorCoverage().ppm()));
    result.put(
        "independentMarketSplitEnabled", Boolean.valueOf(policy.independentMarketSplitEnabled()));
    result.put(
        "independentMarketSplitMinMarketCount",
        Integer.valueOf(policy.independentMarketSplitMinMarketCount()));
    result.put(
        "independentMarketSplitMinCoveragePpm",
        Long.valueOf(policy.independentMarketSplitMinCoverage().ppm()));
    result.put(
        "independentMarketSplitMinEconomicFlowProxy",
        Long.valueOf(policy.independentMarketSplitMinEconomicFlowProxy()));
    result.put(
        "independentMarketSplitMinAssetProxy",
        Long.valueOf(policy.independentMarketSplitMinAssetProxy()));
    result.put(
        "tombstoneConsecutiveCompleteMissingScans",
        Integer.valueOf(policy.tombstoneConsecutiveCompleteMissingScans()));
    result.put(
        "ownershipResolutionStableScans", Integer.valueOf(policy.ownershipResolutionStableScans()));
    result.put(
        "rebirthConsecutiveCompleteScans",
        Integer.valueOf(policy.rebirthConsecutiveCompleteScans()));
    result.put(
        "partialHistoryMinValidScans", Integer.valueOf(policy.partialHistoryMinValidScans()));
    result.put("matureHistoryMinValidScans", Integer.valueOf(policy.matureHistoryMinValidScans()));
    result.put("staleAfterGameDays", Integer.valueOf(policy.staleAfterGameDays()));
    result.put(
        "suspensionCoverageThresholdPpm", Long.valueOf(policy.suspensionCoverageThreshold().ppm()));
    result.put(
        "delistReviewCoverageThresholdPpm",
        Long.valueOf(policy.delistReviewCoverageThreshold().ppm()));
    result.put(
        "delistReviewConsecutiveCompleteScans",
        Integer.valueOf(policy.delistReviewConsecutiveCompleteScans()));
    return result;
  }

  /** 编码 Rust 产出的 bootstrap 生命周期策略，不重算其规范哈希。 */
  public static Map<String, Object> encodePolicy(NpcEquityBootstrapLifecyclePolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schemaVersion", Integer.valueOf(policy.schemaVersion()));
    result.put("canonicalEncodingVersion", Integer.valueOf(policy.canonicalEncodingVersion()));
    result.put("policyVersion", policy.policyVersion());
    result.put(
        "companyListingMinCompleteScans", Integer.valueOf(policy.companyListingMinCompleteScans()));
    result.put(
        "companyListingMinEconomicFlowProxy",
        Long.valueOf(policy.companyListingMinEconomicFlowProxy()));
    result.put("companyListingMinAssetProxy", Long.valueOf(policy.companyListingMinAssetProxy()));
    result.put(
        "companyListingMinSectorCoveragePpm",
        Long.valueOf(policy.companyListingMinSectorCoveragePpm()));
    result.put(
        "independentMarketSplitEnabled", Boolean.valueOf(policy.independentMarketSplitEnabled()));
    result.put(
        "independentMarketSplitMinMarketCount",
        Integer.valueOf(policy.independentMarketSplitMinMarketCount()));
    result.put(
        "independentMarketSplitMinCoveragePpm",
        Long.valueOf(policy.independentMarketSplitMinCoveragePpm()));
    result.put(
        "independentMarketSplitMinEconomicFlowProxy",
        Long.valueOf(policy.independentMarketSplitMinEconomicFlowProxy()));
    result.put(
        "independentMarketSplitMinAssetProxy",
        Long.valueOf(policy.independentMarketSplitMinAssetProxy()));
    result.put(
        "tombstoneConsecutiveCompleteMissingScans",
        Integer.valueOf(policy.tombstoneConsecutiveCompleteMissingScans()));
    result.put(
        "ownershipResolutionStableScans", Integer.valueOf(policy.ownershipResolutionStableScans()));
    result.put(
        "rebirthConsecutiveCompleteScans",
        Integer.valueOf(policy.rebirthConsecutiveCompleteScans()));
    result.put(
        "partialHistoryMinValidScans", Integer.valueOf(policy.partialHistoryMinValidScans()));
    result.put("matureHistoryMinValidScans", Integer.valueOf(policy.matureHistoryMinValidScans()));
    result.put("staleAfterGameDays", Integer.valueOf(policy.staleAfterGameDays()));
    result.put(
        "suspensionCoverageThresholdPpm", Long.valueOf(policy.suspensionCoverageThresholdPpm()));
    result.put(
        "delistReviewCoverageThresholdPpm",
        Long.valueOf(policy.delistReviewCoverageThresholdPpm()));
    result.put(
        "delistReviewConsecutiveCompleteScans",
        Integer.valueOf(policy.delistReviewConsecutiveCompleteScans()));
    return result;
  }

  private Candidate requireCandidate(
      CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate) {
    if (!(candidate instanceof Candidate)) {
      throw new IllegalArgumentException("unknown company settlement candidate capability");
    }
    Candidate checked = (Candidate) candidate;
    if (checked.owner != this) {
      throw new IllegalArgumentException("company settlement candidate belongs to another owner");
    }
    return checked;
  }

  private static final class CommandSnapshot {
    private final LiveRuntimeClientV1.CompanyLifecycleCommandResultV1 clientResult;
    private final CompanyLifecycleSnapshotV1 snapshot;

    private CommandSnapshot(
        LiveRuntimeClientV1.CompanyLifecycleCommandResultV1 clientResult,
        CompanyLifecycleSnapshotV1 snapshot) {
      this.clientResult = clientResult;
      this.snapshot = snapshot;
    }
  }

  private static final class Candidate
      implements CompanyLifecycleSettlementPort.CompanySettlementCandidate {
    private final StarsectorCompanyLifecycleAuthorityV1 owner;
    private final long candidateId;

    private Candidate(StarsectorCompanyLifecycleAuthorityV1 owner, long candidateId) {
      this.owner = owner;
      this.candidateId = candidateId;
    }
  }
}
