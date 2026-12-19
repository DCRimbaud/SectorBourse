/*
 * 职责：按固定迁移预览重写公司生命周期身份、状态、嵌入事件状态和批次记录引用。
 * 边界：只返回新的不可变生命周期快照与旧/新哈希索引，不修改旧快照或发布 runtime。
 * 失败语义：计划缺少/多出公司、目录类别不闭合或旧状态引用无法映射时拒绝。
 */
package org.sectorbourse.application.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyCategoryResolverV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;

/** 公司目录身份迁移的生命周期 owner 重写器。 */
final class CompanyCatalogLifecycleMigrationV1 {
  private CompanyCatalogLifecycleMigrationV1() {}

  static ResultV1 migrate(CompanyLifecycleSnapshotV1 source, CompanyCatalogMigrationPlanV1 plan) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(plan, "plan");
    if (plan.hasMissingCatalogEntry()) {
      throw new IllegalArgumentException("company migration plan contains a missing catalog entry");
    }
    Map<String, CompanyCatalogMigrationPlanV1.ItemV1> items = validateExactPlan(source, plan);
    Map<String, String> stateHashes = new TreeMap<String, String>();
    Map<String, CompanyLifecycleStateV1> statesByOldHash =
        new TreeMap<String, CompanyLifecycleStateV1>();
    Map<String, String> companyIds = new TreeMap<String, String>();
    List<CompanyLifecycleStateV1> states =
        new ArrayList<CompanyLifecycleStateV1>(source.states().size());
    int changedCompanies = 0;
    int changedStates = 0;
    for (CompanyLifecycleStateV1 state : source.states()) {
      CompanyCatalogMigrationPlanV1.ItemV1 item = items.get(state.identity().companyId());
      CompanyLifecycleStateV1 migrated = migrateState(state, item, stateHashes, statesByOldHash);
      states.add(migrated);
      boolean changed = migrated != state;
      changedStates += changed ? 1 : 0;
      String newCompanyId = migrated.identity().companyId();
      companyIds.put(state.identity().companyId(), newCompanyId);
      changedCompanies += newCompanyId.equals(state.identity().companyId()) ? 0 : 1;
    }
    List<CompanyLifecycleEventV1> events =
        new ArrayList<CompanyLifecycleEventV1>(source.events().size());
    Map<String, CompanyLifecycleEventV1> eventsById =
        new TreeMap<String, CompanyLifecycleEventV1>();
    Map<String, String> eventHashes = new TreeMap<String, String>();
    for (CompanyLifecycleEventV1 event : source.events()) {
      CompanyCatalogMigrationPlanV1.ItemV1 item = items.get(event.companyId());
      if (item == null) {
        throw new IllegalArgumentException(
            "lifecycle event company is missing from migration plan");
      }
      Optional<CompanyLifecycleStateV1> before =
          event.beforeState().isPresent()
              ? Optional.of(
                  migrateEmbeddedState(
                      event.beforeState().get(), item, stateHashes, statesByOldHash))
              : Optional.<CompanyLifecycleStateV1>empty();
      CompanyLifecycleStateV1 after =
          migrateEmbeddedState(event.afterState(), item, stateHashes, statesByOldHash);
      String migratedCompanyId = companyIds.get(event.companyId());
      if (migratedCompanyId == null) {
        throw new IllegalArgumentException("lifecycle event company has no migrated state");
      }
      CompanyLifecycleEventV1 migrated =
          new CompanyLifecycleEventV1(
              event.eventId(),
              event.idempotencyKey(),
              migratedCompanyId,
              before,
              after,
              event.gameDay(),
              event.sourceObservationHash(),
              event.reasonCode(),
              event.policyHash());
      events.add(migrated);
      eventHashes.put(event.eventHash(), migrated.eventHash());
      if (eventsById.put(migrated.eventId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated lifecycle event identity");
      }
    }
    List<CompanyLifecycleBatchRecordV1> batches =
        new ArrayList<CompanyLifecycleBatchRecordV1>(source.batches().size());
    for (CompanyLifecycleBatchRecordV1 record : source.batches()) {
      List<CompanyLifecycleEventV1> recordEvents =
          new ArrayList<CompanyLifecycleEventV1>(record.events().size());
      for (CompanyLifecycleEventV1 event : record.events()) {
        CompanyLifecycleEventV1 migrated = eventsById.get(event.eventId());
        if (migrated == null) {
          throw new IllegalArgumentException("lifecycle batch record references an unknown event");
        }
        recordEvents.add(migrated);
      }
      batches.add(
          new CompanyLifecycleBatchRecordV1(record.batch(), record.policyHash(), recordEvents));
    }
    CompanyLifecycleSnapshotV1 migratedSnapshot =
        new CompanyLifecycleSnapshotV1(states, events, batches, source.environmentGeneration());
    return new ResultV1(
        migratedSnapshot,
        Collections.unmodifiableMap(new TreeMap<String, String>(stateHashes)),
        Collections.unmodifiableMap(new TreeMap<String, String>(companyIds)),
        Collections.unmodifiableMap(new TreeMap<String, String>(eventHashes)),
        changedCompanies,
        changedStates);
  }

  private static Map<String, CompanyCatalogMigrationPlanV1.ItemV1> validateExactPlan(
      CompanyLifecycleSnapshotV1 source, CompanyCatalogMigrationPlanV1 plan) {
    Map<String, CompanyCatalogMigrationPlanV1.ItemV1> byCompany =
        new TreeMap<String, CompanyCatalogMigrationPlanV1.ItemV1>();
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      if (byCompany.put(item.legacyCompanyId(), item) != null) {
        throw new IllegalArgumentException("migration plan contains a duplicate company");
      }
    }
    if (byCompany.size() != source.states().size()) {
      throw new IllegalArgumentException("migration plan company set differs from snapshot");
    }
    for (CompanyLifecycleStateV1 state : source.states()) {
      CompanyCatalogMigrationPlanV1.ItemV1 item = byCompany.get(state.identity().companyId());
      if (item == null) {
        throw new IllegalArgumentException("migration plan is missing a snapshot company");
      }
      validateItem(state.identity(), item);
    }
    return byCompany;
  }

  private static void validateItem(
      CompanyIdentityV1 identity, CompanyCatalogMigrationPlanV1.ItemV1 item) {
    String legacyInstrument = EquityInstrumentIdentityV1.forCompany(identity);
    if (!legacyInstrument.equals(item.legacyInstrumentId())) {
      throw new IllegalArgumentException("migration plan legacy instrument does not match company");
    }
    if (item.status() == CompanyCatalogMigrationPlanV1.Status.MAPPED) {
      CompanyCatalogAliasV1 alias = item.alias().get();
      if (!identity.factionId().equalsIgnoreCase(alias.factionId())
          || !CompanyCategoryResolverV1.resolve(identity.normalizedSector())
              .equalsIgnoreCase(alias.categoryId())) {
        throw new IllegalArgumentException("migration plan catalog alias does not match company");
      }
      CompanyIdentityV1 migrated = migrateIdentity(identity, item);
      if (!migrated.companyId().equals(alias.portableCompanyId())
          || !EquityInstrumentIdentityV1.forCompany(migrated).equals(item.targetInstrumentId())) {
        throw new IllegalArgumentException("migration plan portable target does not close");
      }
    } else if (!item.legacyInstrumentId().equals(item.targetInstrumentId())) {
      throw new IllegalArgumentException("unchanged migration item cannot remap instrument");
    }
  }

  private static CompanyLifecycleStateV1 migrateEmbeddedState(
      CompanyLifecycleStateV1 state,
      CompanyCatalogMigrationPlanV1.ItemV1 item,
      Map<String, String> stateHashes,
      Map<String, CompanyLifecycleStateV1> statesByOldHash) {
    CompanyLifecycleStateV1 cached = statesByOldHash.get(state.stateHash());
    if (cached != null) {
      return cached;
    }
    CompanyLifecycleStateV1 migrated = migrateState(state, item, stateHashes, statesByOldHash);
    return migrated;
  }

  private static CompanyLifecycleStateV1 migrateState(
      CompanyLifecycleStateV1 state,
      CompanyCatalogMigrationPlanV1.ItemV1 item,
      Map<String, String> stateHashes,
      Map<String, CompanyLifecycleStateV1> statesByOldHash) {
    if (item == null) {
      throw new IllegalArgumentException("company state is missing from migration plan");
    }
    CompanyLifecycleStateV1 cached = statesByOldHash.get(state.stateHash());
    if (cached != null) {
      return cached;
    }
    CompanyIdentityV1 identity = migrateIdentity(state.identity(), item);
    CompanyLifecycleStateV1 migrated =
        identity == state.identity()
            ? state
            : new CompanyLifecycleStateV1(
                identity,
                state.marketExistence(),
                state.observationQuality(),
                state.historyMaturity(),
                state.ownershipReview(),
                state.instrumentLifecycle(),
                state.listed(),
                state.lifecycleVersion(),
                state.validObservationWindows(),
                state.consecutiveCompletePresentScans(),
                state.consecutiveCompleteMissingScans(),
                state.consecutiveRebirthScans(),
                state.consecutiveOwnershipStableScans(),
                state.consecutiveBelowDelistScans(),
                state.lastValidObservationGameDay(),
                state.lastSourceObservationHash(),
                state.marketFingerprintSetHash(),
                state.ownershipEvidenceHash(),
                state.coverage(),
                state.economicFlowProxy(),
                state.assetProxy(),
                state.coveredMarketIds(),
                state.marketObservations(),
                state.missingMarketIds(),
                state.blockers(),
                state.policyHash());
    statesByOldHash.put(state.stateHash(), migrated);
    stateHashes.put(state.stateHash(), migrated.stateHash());
    return migrated;
  }

  private static CompanyIdentityV1 migrateIdentity(
      CompanyIdentityV1 identity, CompanyCatalogMigrationPlanV1.ItemV1 item) {
    if (!item.alias().isPresent()) {
      return identity;
    }
    CompanyCatalogAliasV1 alias = item.alias().get();
    CompanyCatalogOriginV1 origin =
        new CompanyCatalogOriginV1(
            alias.sourceModId(), alias.factionId(), alias.categoryId(), alias.profileId());
    return CompanyIdentityV1.fromCatalog(
        origin, identity.normalizedSector(), identity.generation(), identity.displayNameKey());
  }

  /** 公司生命周期迁移后的新快照与跨 owner 重绑定索引。 */
  static final class ResultV1 {
    private final CompanyLifecycleSnapshotV1 snapshot;
    private final Map<String, String> stateHashesByLegacyHash;
    private final Map<String, String> companyIdsByLegacyId;
    private final Map<String, String> eventHashesByLegacyHash;
    private final int changedCompanies;
    private final int changedStates;

    private ResultV1(
        CompanyLifecycleSnapshotV1 snapshot,
        Map<String, String> stateHashesByLegacyHash,
        Map<String, String> companyIdsByLegacyId,
        Map<String, String> eventHashesByLegacyHash,
        int changedCompanies,
        int changedStates) {
      this.snapshot = snapshot;
      this.stateHashesByLegacyHash = stateHashesByLegacyHash;
      this.companyIdsByLegacyId = companyIdsByLegacyId;
      this.eventHashesByLegacyHash = eventHashesByLegacyHash;
      this.changedCompanies = changedCompanies;
      this.changedStates = changedStates;
    }

    CompanyLifecycleSnapshotV1 snapshot() {
      return snapshot;
    }

    Map<String, String> stateHashesByLegacyHash() {
      return stateHashesByLegacyHash;
    }

    Map<String, String> companyIdsByLegacyId() {
      return companyIdsByLegacyId;
    }

    Map<String, String> eventHashesByLegacyHash() {
      return eventHashesByLegacyHash;
    }

    int changedCompanies() {
      return changedCompanies;
    }

    int changedStates() {
      return changedStates;
    }
  }
}
