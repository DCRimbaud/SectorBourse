/*
 * 职责：把公司目录联合迁移候选与历史新闻档案作为一个新代次提交到 canonical StateStore。
 * 边界：不修改旧根或旧代次；Java 六域完整编码，公司生命周期迁移与 HISTORY 重键经显式 Rust 值型端口。
 * 失败语义：端口缺失、读档、预览、候选闭包、journal 重写或 StateStore 保存任一失败都不得发布半成品。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.persistence.memory.CompanyCatalogRustHistoryRekeyCodecV1;
import org.sectorbourse.adapters.persistence.memory.CompanyCatalogRustHistoryRekeyCodecV1.DecodedResponseV1;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper.DecodedRuntimeParts;
import org.sectorbourse.adapters.persistence.memory.RustLiveHistoryPartCodec;
import org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec;
import org.sectorbourse.application.company.CompanyCatalogIdentityMigrationServiceV1;
import org.sectorbourse.application.company.CompanyCatalogIdentityMigrationServiceV1.MigrationResultV1;
import org.sectorbourse.application.company.CompanyCatalogLifecycleMigrationV1;
import org.sectorbourse.application.company.CompanyNewsArchiveDerivationV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustHistoryRekeyRequestV1;
import org.sectorbourse.contracts.company.CompanyCatalogRustRekeyMappingV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;

/** 公司目录身份联合迁移的 StateStore 发布事务。 */
public final class CompanyCatalogIdentityMigrationTransactionV1 {
  private static final String MIGRATION_SESSION_NONCE = "sxb-company-catalog-migration";

  private CompanyCatalogIdentityMigrationTransactionV1() {}

  /**
   * 从当前加载视图预览仍需执行的目录迁移，不写 StateStore。
   *
   * @param loaded 当前加载视图
   * @param catalog 本次启动使用的公司目录
   * @return 存在至少一个可映射旧公司或目录缺项旧公司时返回完整预览
   */
  public static Optional<CompanyCatalogMigrationPlanV1> previewPending(
      LoadOutcome loaded, CompanyCatalogV1 catalog) {
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(catalog, "catalog");
    if (!loaded.root().isPresent() || loaded.selectedPartTexts().isEmpty()) {
      return Optional.empty();
    }
    Map<GenerationDomain, String> parts = loaded.selectedPartTexts();
    int marketVersion = CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(parts);
    CompanyLifecycleSnapshotV1 lifecycle =
        marketVersion == 5
            ? CoreSessionRuntimeStateStoreMapper.decodeSealedWithHistory(parts)
                .snapshot()
                .companyLifecycle()
            : CoreSessionRuntimeStateStoreMapper.decodeWithHistory(parts)
                .snapshot()
                .companyLifecycle();
    List<CompanyIdentityV1> identities =
        new ArrayList<CompanyIdentityV1>(lifecycle.states().size());
    for (org.sectorbourse.contracts.company.CompanyLifecycleStateV1 state : lifecycle.states()) {
      identities.add(state.identity());
    }
    CompanyCatalogMigrationPlanV1 plan = CompanyCatalogMigrationPlanV1.preview(identities, catalog);
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      if (item.status() == CompanyCatalogMigrationPlanV1.Status.MAPPED
          || item.status() == CompanyCatalogMigrationPlanV1.Status.CATALOG_ENTRY_MISSING) {
        return Optional.of(plan);
      }
    }
    return Optional.empty();
  }

  /** 使用当前 active root 元数据提交一个新代次。 */
  public static ResultV1 apply(
      StateStore stateStore,
      CompanyCatalogMigrationPlanV1 plan,
      String attemptId,
      CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort,
      CompanyCatalogIdentityMigrationServiceV1.PortV1 runtimeCompositionPort) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(lifecycleMigrationPort, "lifecycleMigrationPort");
    Objects.requireNonNull(runtimeCompositionPort, "runtimeCompositionPort");
    LoadOutcome loaded = resolvePendingIfNeeded(stateStore, stateStore.load());
    if (!loaded.root().isPresent()) {
      throw new IllegalStateException("company migration requires an active root");
    }
    return applyFromLoaded(
        stateStore,
        loaded,
        plan,
        attemptId,
        loaded.root().get().metadata(),
        null,
        lifecycleMigrationPort,
        runtimeCompositionPort);
  }

  /** 使用调用方显式根元数据提交一个新代次。 */
  public static ResultV1 apply(
      StateStore stateStore,
      CompanyCatalogMigrationPlanV1 plan,
      String attemptId,
      RootMetadata metadata,
      CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort,
      CompanyCatalogIdentityMigrationServiceV1.PortV1 runtimeCompositionPort) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(metadata, "metadata");
    Objects.requireNonNull(lifecycleMigrationPort, "lifecycleMigrationPort");
    Objects.requireNonNull(runtimeCompositionPort, "runtimeCompositionPort");
    return applyFromLoaded(
        stateStore,
        resolvePendingIfNeeded(stateStore, stateStore.load()),
        plan,
        attemptId,
        metadata,
        null,
        lifecycleMigrationPort,
        runtimeCompositionPort);
  }

  /** 使用注入的 Rust HISTORY 重键端口和生命周期迁移端口提交一个新代次。 */
  public static ResultV1 applyWithRustRekey(
      StateStore stateStore,
      CompanyCatalogMigrationPlanV1 plan,
      String attemptId,
      CompanyCatalogRustHistoryRekeyPortV1 rustRekeyPort,
      CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort,
      CompanyCatalogIdentityMigrationServiceV1.PortV1 runtimeCompositionPort) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(rustRekeyPort, "rustRekeyPort");
    Objects.requireNonNull(lifecycleMigrationPort, "lifecycleMigrationPort");
    Objects.requireNonNull(runtimeCompositionPort, "runtimeCompositionPort");
    LoadOutcome loaded = resolvePendingIfNeeded(stateStore, stateStore.load());
    if (!loaded.root().isPresent()) {
      throw new IllegalStateException("company migration requires an active root");
    }
    return applyFromLoaded(
        stateStore,
        loaded,
        plan,
        attemptId,
        loaded.root().get().metadata(),
        rustRekeyPort,
        lifecycleMigrationPort,
        runtimeCompositionPort);
  }

  /** 使用显式根元数据、Rust HISTORY 重键端口和生命周期迁移端口提交一个新代次。 */
  public static ResultV1 applyWithRustRekey(
      StateStore stateStore,
      CompanyCatalogMigrationPlanV1 plan,
      String attemptId,
      RootMetadata metadata,
      CompanyCatalogRustHistoryRekeyPortV1 rustRekeyPort,
      CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort,
      CompanyCatalogIdentityMigrationServiceV1.PortV1 runtimeCompositionPort) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(metadata, "metadata");
    Objects.requireNonNull(rustRekeyPort, "rustRekeyPort");
    Objects.requireNonNull(lifecycleMigrationPort, "lifecycleMigrationPort");
    Objects.requireNonNull(runtimeCompositionPort, "runtimeCompositionPort");
    return applyFromLoaded(
        stateStore,
        resolvePendingIfNeeded(stateStore, stateStore.load()),
        plan,
        attemptId,
        metadata,
        rustRekeyPort,
        lifecycleMigrationPort,
        runtimeCompositionPort);
  }

  private static ResultV1 applyFromLoaded(
      StateStore stateStore,
      LoadOutcome loaded,
      CompanyCatalogMigrationPlanV1 plan,
      String attemptId,
      RootMetadata metadata,
      CompanyCatalogRustHistoryRekeyPortV1 rustRekeyPort,
      CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort,
      CompanyCatalogIdentityMigrationServiceV1.PortV1 runtimeCompositionPort) {
    Objects.requireNonNull(plan, "plan");
    Objects.requireNonNull(attemptId, "attemptId");
    Objects.requireNonNull(metadata, "metadata");
    Objects.requireNonNull(lifecycleMigrationPort, "lifecycleMigrationPort");
    Objects.requireNonNull(runtimeCompositionPort, "runtimeCompositionPort");
    if (!loaded.writeAllowed() || loaded.selectedPartTexts().isEmpty()) {
      throw new IllegalStateException(
          "company migration requires a writable complete generation: "
              + loaded.diagnosticCode().orElse(loaded.status().name()));
    }
    Map<GenerationDomain, String> sourceParts = loaded.selectedPartTexts();
    long sourceChars = 0L;
    for (String part : sourceParts.values()) {
      sourceChars = Math.addExact(sourceChars, part.length());
    }
    if (sourceChars
        > org.sectorbourse.contracts.persistence.PersistenceBudgetStatusV1
            .DEFAULT_MAX_TOTAL_JAVA_CHARS) {
      throw new IllegalStateException(
          "company migration source exceeds the canonical save character budget");
    }
    int sourceMarketVersion = CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(sourceParts);
    if (sourceMarketVersion == 5) {
      throw new IllegalStateException(
          "sealed MARKET v5 already uses bounded production history and must not be re-keyed "
              + "without archive provenance");
    }
    if (sourceMarketVersion < 1 || sourceMarketVersion > 4) {
      throw new IllegalArgumentException(
          "unsupported source MARKET encoding version for company migration: "
              + sourceMarketVersion);
    }
    DecodedRuntimeParts decoded = CoreSessionRuntimeStateStoreMapper.decodeWithHistory(sourceParts);
    MigrationResultV1 migration =
        CompanyCatalogIdentityMigrationServiceV1.migrate(
            decoded.snapshot(), plan, lifecycleMigrationPort, runtimeCompositionPort);
    SectorBourseJournalSnapshotV1 currentJournal =
        SectorBourseJournalCodec.decode(sourceParts.get(GenerationDomain.JOURNAL));
    CompanyNewsArchiveSnapshotV1 migratedArchive =
        migrateArchive(
            currentJournal.companyNewsArchive(),
            migration.companyIdsByLegacyId(),
            migration.eventHashesByLegacyHash());
    CompanyNewsArchiveSnapshotV1 mergedArchive =
        CompanyNewsArchiveDerivationV1.merge(
            migratedArchive, CompanyNewsArchiveDerivationV1.derive(migration.candidate()));
    CompanyCatalogBindingJournalSnapshotV1 mergedBindings =
        mergeBindings(currentJournal.companyCatalogBindings(), plan);
    SectorBourseJournalSnapshotV1 migratedJournal =
        new SectorBourseJournalSnapshotV1(
            currentJournal.openingBalance(),
            currentJournal.walletJournal(),
            mergedBindings,
            mergedArchive,
            currentJournal.industryDisruptionLedger(),
            currentJournal.campaignStartConfiguration().orElse(null));
    String journalText = SectorBourseJournalCodec.encode(migratedJournal);
    CoreSessionRuntimeSealedSnapshotV1 sealedCandidate =
        CoreSessionRuntimeSealedSnapshotV1.fromFull(
            migration.candidate(),
            CoreSessionRuntimePersistenceCoordinator.PRODUCTION_RETAINED_STATES_PER_LANE);
    MigratedRustHistoryV1 rustHistory =
        migrateRustHistory(decoded, migration.rustRekeyMapping(), rustRekeyPort);
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encodeSealed(
            sealedCandidate,
            journalText,
            rustHistory.liveRuntimeJson,
            rustHistory.productCatalogJson,
            rustHistory.productQuoteJson,
            rustHistory.fundBookJson,
            rustHistory.fundRuntimeJson,
            rustHistory.dividendRuntimeJson);
    CoreSessionRuntimeStateStoreMapper.DecodedStoredRuntimeParts readback =
        CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(parts);
    if (!readback.snapshot().equals(sealedCandidate)) {
      throw new IllegalStateException(
          "company migration sealed candidate does not close after encoding");
    }
    SaveAttemptResult saveResult =
        publish(stateStore, loaded, new SaveRequest(attemptId, parts, null, metadata));
    return new ResultV1(saveResult, migration, migratedJournal);
  }

  private static SaveAttemptResult publish(
      StateStore stateStore, LoadOutcome loaded, SaveRequest request) {
    if (!(stateStore instanceof SaveAttemptStateStore)) {
      return stateStore.save(request);
    }
    SaveAttemptStateStore attemptStore = (SaveAttemptStateStore) stateStore;
    SaveAttemptRecoveryRecordV1 previous = loaded.saveAttemptRecoveryRecord().orElse(null);
    long ordinal = previous == null ? 1L : Math.addExact(previous.ordinal(), 1L);
    SaveAttemptResult result =
        attemptStore.saveWithAttempt(request, MIGRATION_SESSION_NONCE, ordinal);
    if (result.confirmed()) {
      CoreSessionRuntimeSaveBridge.completeConfirmedInternalAttempt(attemptStore, result);
    }
    return result;
  }

  private static LoadOutcome resolvePendingIfNeeded(StateStore stateStore, LoadOutcome loaded) {
    return stateStore instanceof SaveAttemptStateStore
        ? CoreSessionRuntimeSaveBridge.resolvePendingAttempt(
            (SaveAttemptStateStore) stateStore, loaded)
        : loaded;
  }

  private static CompanyCatalogBindingJournalSnapshotV1 mergeBindings(
      CompanyCatalogBindingJournalSnapshotV1 current, CompanyCatalogMigrationPlanV1 plan) {
    List<CompanyCatalogBindingV1> bindings =
        new ArrayList<CompanyCatalogBindingV1>(current.bindings());
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      if (item.alias().isPresent()) {
        bindings.add(
            new CompanyCatalogBindingV1(
                item.legacyCompanyId(), item.alias().get().portableCompanyId()));
      }
    }
    return new CompanyCatalogBindingJournalSnapshotV1(bindings);
  }

  private static MigratedRustHistoryV1 migrateRustHistory(
      DecodedRuntimeParts source,
      CompanyCatalogRustRekeyMappingV1 mapping,
      CompanyCatalogRustHistoryRekeyPortV1 rustRekeyPort) {
    boolean anyRustPayload =
        source.rustLiveSnapshotText() != null
            || source.rustProductCatalogText() != null
            || source.rustProductQuoteText() != null
            || source.rustFundBookText() != null
            || source.rustFundRuntimeText() != null
            || source.rustDividendRuntimeText() != null;
    if (!anyRustPayload) {
      return MigratedRustHistoryV1.EMPTY;
    }
    if (source.rustLiveSnapshotText() == null) {
      throw new IllegalStateException(
          "Rust product, fund, or dividend payload requires a live snapshot");
    }
    if (rustRekeyPort == null) {
      throw new IllegalStateException(
          "native Rust live HISTORY migration is required before publishing catalog migration");
    }
    String requestJson =
        CompanyCatalogRustHistoryRekeyCodecV1.encodeRequest(
            new CompanyCatalogRustHistoryRekeyRequestV1(
                source.rustLiveSnapshotText(),
                source.rustProductCatalogText(),
                source.rustProductQuoteText(),
                source.rustFundBookText(),
                source.rustFundRuntimeText(),
                source.rustDividendRuntimeText(),
                mapping));
    String responseJson =
        Objects.requireNonNull(
            rustRekeyPort.rekeyCompanyCatalogHistory(requestJson), "rust rekey response");
    DecodedResponseV1 response = CompanyCatalogRustHistoryRekeyCodecV1.decodeResponse(responseJson);
    int expectedVersion = rustHistoryVersion(source);
    if (response.historyEncodingVersion() != expectedVersion) {
      throw new IllegalStateException(
          "Rust HISTORY company rekey changed encoding version from "
              + expectedVersion
              + " to "
              + response.historyEncodingVersion());
    }
    requirePresence(
        response.productCatalogJson().isPresent(),
        source.rustProductCatalogText() != null,
        "product catalog");
    requirePresence(
        response.productQuoteJson().isPresent(),
        source.rustProductQuoteText() != null,
        "product quotes");
    requirePresence(
        response.fundRuntimeJson().isPresent(),
        source.rustFundRuntimeText() != null,
        "fund runtime");
    requirePresence(
        response.fundBookJson().isPresent(),
        source.rustFundBookText() != null || source.rustFundRuntimeText() != null,
        "fund book");
    requirePresence(
        response.dividendRuntimeJson().isPresent(),
        source.rustDividendRuntimeText() != null,
        "dividend runtime");

    String fundBookForCodec =
        source.rustFundRuntimeText() == null ? response.fundBookJson().orElse(null) : null;
    String historyPart =
        RustLiveHistoryPartCodec.encode(
            response.liveRuntimeJson(),
            response.productCatalogJson().orElse(null),
            response.productQuoteJson().orElse(null),
            fundBookForCodec,
            response.fundRuntimeJson().orElse(null),
            response.dividendRuntimeJson().orElse(null));
    RustLiveHistoryPartCodec.Decoded decodedPart = RustLiveHistoryPartCodec.decode(historyPart);
    if (!Objects.equals(decodedPart.snapshotText(), response.liveRuntimeJson())
        || !Objects.equals(
            decodedPart.productCatalogText(), response.productCatalogJson().orElse(null))
        || !Objects.equals(decodedPart.productQuoteText(), response.productQuoteJson().orElse(null))
        || !Objects.equals(decodedPart.fundBookText(), fundBookForCodec)
        || !Objects.equals(decodedPart.fundRuntimeText(), response.fundRuntimeJson().orElse(null))
        || !Objects.equals(
            decodedPart.dividendRuntimeText(), response.dividendRuntimeJson().orElse(null))) {
      throw new IllegalStateException(
          "Rust HISTORY company rekey response does not close through Java HISTORY codec");
    }
    return new MigratedRustHistoryV1(
        response.liveRuntimeJson(),
        response.productCatalogJson().orElse(null),
        response.productQuoteJson().orElse(null),
        fundBookForCodec,
        response.fundRuntimeJson().orElse(null),
        response.dividendRuntimeJson().orElse(null));
  }

  private static int rustHistoryVersion(DecodedRuntimeParts source) {
    if (source.rustDividendRuntimeText() != null) {
      return 6;
    }
    if (source.rustFundRuntimeText() != null) {
      return 5;
    }
    if (source.rustFundBookText() != null) {
      return 4;
    }
    if (source.rustProductQuoteText() != null) {
      return 3;
    }
    if (source.rustProductCatalogText() != null) {
      return 2;
    }
    return 1;
  }

  private static void requirePresence(boolean actual, boolean expected, String field) {
    if (actual != expected) {
      throw new IllegalStateException("Rust HISTORY company rekey changed " + field + " presence");
    }
  }

  private static final class MigratedRustHistoryV1 {
    private static final MigratedRustHistoryV1 EMPTY =
        new MigratedRustHistoryV1(null, null, null, null, null, null);

    private final String liveRuntimeJson;
    private final String productCatalogJson;
    private final String productQuoteJson;
    private final String fundBookJson;
    private final String fundRuntimeJson;
    private final String dividendRuntimeJson;

    private MigratedRustHistoryV1(
        String liveRuntimeJson,
        String productCatalogJson,
        String productQuoteJson,
        String fundBookJson,
        String fundRuntimeJson,
        String dividendRuntimeJson) {
      this.liveRuntimeJson = liveRuntimeJson;
      this.productCatalogJson = productCatalogJson;
      this.productQuoteJson = productQuoteJson;
      this.fundBookJson = fundBookJson;
      this.fundRuntimeJson = fundRuntimeJson;
      this.dividendRuntimeJson = dividendRuntimeJson;
    }
  }

  private static CompanyNewsArchiveSnapshotV1 migrateArchive(
      CompanyNewsArchiveSnapshotV1 source,
      Map<String, String> companyIdsByLegacyId,
      Map<String, String> eventHashesByLegacyHash) {
    List<CompanyNewsArchiveEntryV1> entries =
        new ArrayList<CompanyNewsArchiveEntryV1>(source.entryCount());
    for (CompanyNewsArchiveEntryV1 entry : source.entries()) {
      String migratedCompanyId =
          companyIdsByLegacyId.getOrDefault(entry.companyId(), entry.companyId());
      String migratedSourceHash =
          entry.kind() == CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT
              ? eventHashesByLegacyHash.getOrDefault(entry.sourceHash(), entry.sourceHash())
              : entry.sourceHash();
      if (migratedCompanyId.equals(entry.companyId())
          && migratedSourceHash.equals(entry.sourceHash())) {
        entries.add(entry);
      } else {
        entries.add(
            CompanyNewsArchiveEntryV1.restore(
                migratedCompanyId,
                entry.marketId(),
                entry.gameDay(),
                entry.tick(),
                entry.kind(),
                entry.sourceId(),
                migratedSourceHash,
                entry.signalKind(),
                entry.effectivePressureDeltaBps(),
                entry.lifecycleReason()));
      }
    }
    return new CompanyNewsArchiveSnapshotV1(entries);
  }

  /** 一次联合迁移保存尝试的不可变结果。 */
  public static final class ResultV1 {
    private final SaveAttemptResult saveResult;
    private final MigrationResultV1 migration;
    private final SectorBourseJournalSnapshotV1 journal;

    private ResultV1(
        SaveAttemptResult saveResult,
        MigrationResultV1 migration,
        SectorBourseJournalSnapshotV1 journal) {
      this.saveResult = saveResult;
      this.migration = migration;
      this.journal = journal;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "SaveAttemptResult is immutable and intentionally returned as the commit receipt.")
    public SaveAttemptResult saveResult() {
      return saveResult;
    }

    public MigrationResultV1 migration() {
      return migration;
    }

    public SectorBourseJournalSnapshotV1 journal() {
      return journal;
    }
  }
}
