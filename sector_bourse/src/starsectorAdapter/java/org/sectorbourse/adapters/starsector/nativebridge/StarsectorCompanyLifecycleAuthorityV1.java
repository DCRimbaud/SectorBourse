/*
 * 职责：把公司生命周期值型命令与 typed wire 快照映射到 live handle 传输，并严格校验返回结果。
 * 边界：不推导公司身份、政策或结算规则；不解析规范快照 JSON，只映射 Rust 已校验的 DTO 字段。
 * 失败语义：响应状态、typed 快照、顶层 state hash、事件闭包或候选身份任一不一致立即失败。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyDailyObservationContextV1;
import org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationStatusV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSettlementPort;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import sxb.protocol.SxbCompanyLifecycleCompanyCatalogEntryRequestV1T;

/** 公司生命周期端口在 live handle 上的强类型适配器。 */
public final class StarsectorCompanyLifecycleAuthorityV1
    implements CompanyLifecycleAuthorityPortV1 {
  private final LiveRuntimeDomainAdapterV1 client;

  StarsectorCompanyLifecycleAuthorityV1(LiveRuntimeDomainAdapterV1 client) {
    this.client = Objects.requireNonNull(client, "client");
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 observe(
      CompanyCatalogV1 catalog, CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy) {
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("OBSERVE");
    request.setCatalogEntries(encodeCatalogEntries(catalog));
    request.setBatch(CompanyLifecycleWireCodecV1.encodeObservationBatchRequest(batch));
    request.setPolicy(CompanyLifecycleWireCodecV1.encodePolicy(policy));
    CommandSnapshot parsed = execute(request);
    return parseMutationResult(parsed.clientResult, parsed.snapshot);
  }

  /** {@inheritDoc} */
  @Override
  public void installSnapshot(CompanyLifecycleSnapshotV1 snapshot, CompanyCatalogV1 catalog) {
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("INSTALL_SNAPSHOT");
    request.setCatalogEntries(encodeCatalogEntries(catalog));
    request.setSnapshot(CompanyLifecycleWireCodecV1.encodeSnapshot(snapshot));
    CommandSnapshot parsed = execute(request);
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
    Optional<LiveRuntimeDomainAdapterV1.CompanyLifecycleSnapshotResultV1> result =
        client.readCompanyLifecycleSnapshotTyped(client.observation().sequence());
    if (!result.isPresent()) {
      return Optional.empty();
    }
    return Optional.of(result.get().snapshot());
  }

  @Override
  public CompanyDailyObservationContextV1 readDailyObservationContext() {
    return client.readCompanyDailyObservationContextTyped(client.observation().sequence());
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 markSettled(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("MARK_SETTLED");
    request.setCompanyId(companyId);
    request.setHasGameDay(true);
    request.setGameDay(gameDay);
    request.setSourceObservationHash(sourceObservationHash);
    request.setIdempotencyKey(idempotencyKey);
    request.setPolicy(CompanyLifecycleWireCodecV1.encodePolicy(policy));
    CommandSnapshot parsed = execute(request);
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
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("RESOLVE_OWNERSHIP");
    request.setCompanyId(companyId);
    request.setHasGameDay(true);
    request.setGameDay(gameDay);
    request.setSourceObservationHash(sourceObservationHash);
    request.setIdempotencyKey(idempotencyKey);
    request.setPolicy(CompanyLifecycleWireCodecV1.encodePolicy(policy));
    CommandSnapshot parsed = execute(request);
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
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("PREPARE_SETTLED");
    request.setCompanyId(companyId);
    request.setExpectedStateHash(expectedStateHash);
    request.setSettlementId(settlementId);
    request.setSettlementEvidenceHash(settlementEvidenceHash);
    request.setHasGameDay(true);
    request.setGameDay(gameDay);
    CommandSnapshot parsed = execute(request);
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
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("PUBLISH_PREPARED");
    request.setHasCandidateId(true);
    request.setCandidateId(checked.candidateId);
    CommandSnapshot parsed = execute(request);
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
    sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request =
        new sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T();
    request.setKind("ROLLBACK_PREPARED");
    request.setHasCandidateId(true);
    request.setCandidateId(checked.candidateId);
    CommandSnapshot parsed = execute(request);
    if (!parsed.clientResult.status().equals("ROLLED_BACK")
        && !parsed.clientResult.status().equals("UNCHANGED")) {
      throw new IllegalStateException("company settlement rollback returned unexpected status");
    }
  }

  private CommandSnapshot execute(sxb.protocol.SxbOp100CompanyLifecycleCommandRequestV1T request) {
    LiveRuntimeDomainAdapterV1.CompanyLifecycleCommandResultV1 result =
        client.invokeCompanyLifecycleCommand(request);
    CompanyLifecycleSnapshotV1 snapshot = result.snapshot();
    return new CommandSnapshot(result, snapshot);
  }

  static SxbCompanyLifecycleCompanyCatalogEntryRequestV1T[] encodeCatalogEntries(
      CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    List<CompanyCatalogEntryV1> entries = catalog.entries();
    SxbCompanyLifecycleCompanyCatalogEntryRequestV1T[] encoded =
        new SxbCompanyLifecycleCompanyCatalogEntryRequestV1T[entries.size()];
    for (int index = 0; index < encoded.length; index++) {
      CompanyCatalogEntryV1 entry = Objects.requireNonNull(entries.get(index), "catalog entry");
      SxbCompanyLifecycleCompanyCatalogEntryRequestV1T target =
          new SxbCompanyLifecycleCompanyCatalogEntryRequestV1T();
      target.setCompanyId(entry.companyId());
      target.setProfileId(entry.profileId());
      target.setSourceModId(entry.sourceModId());
      target.setFactionId(entry.factionId());
      target.setCategoryId(entry.categoryId());
      target.setChineseName(entry.chineseName());
      target.setEnglishName(entry.englishName());
      target.setTicker(entry.ticker());
      target.setCatalogSource(entry.catalogSource());
      target.setRuntimeState(entry.runtimeState());
      if (entry.displayNameOverride().isPresent()) {
        target.setDisplayNameOverride(entry.displayNameOverride().get());
      }
      encoded[index] = target;
    }
    return encoded;
  }

  private static CompanyLifecycleMutationResultV1 parseMutationResult(
      LiveRuntimeDomainAdapterV1.CompanyLifecycleCommandResultV1 result,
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
    private final LiveRuntimeDomainAdapterV1.CompanyLifecycleCommandResultV1 clientResult;
    private final CompanyLifecycleSnapshotV1 snapshot;

    private CommandSnapshot(
        LiveRuntimeDomainAdapterV1.CompanyLifecycleCommandResultV1 clientResult,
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
