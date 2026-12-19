/*
 * 职责：把旧 v1-v4 完整 MARKET 经严格预览和 sealed 跨 owner 复核后发布为新代次。
 * 边界：只替换 MARKET 域，保留其余五域精确文本；实际加载路径按需调用，不修改已恢复的活动运行时。
 * 失败语义：非可写完整代次、源已 sealed、目标闭包、未决边车或 StateStore 发布失败时不得发布半成品。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper.DecodedRuntimeParts;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper.DecodedSealedRuntimeParts;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSealedMigrationV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;

/** 完整 MARKET 到 sealed v5 的显式 StateStore 原子发布事务。 */
public final class MarketSealedMigrationTransactionV1 {
  /** 仅切 schema、尚不裁剪时的无损保留预算。 */
  public static final int NO_CLIPPING_RETAINED_STATES_PER_LANE = Integer.MAX_VALUE;

  private static final String MIGRATION_SESSION_NONCE = "sxb-market-migration";

  private MarketSealedMigrationTransactionV1() {}

  /**
   * 使用当前活动根元数据提交一个新的 sealed MARKET 代次。
   *
   * @param stateStore canonical 状态存储
   * @param retainedStatesPerLane 每个 lane 保留的近期完整市场状态数
   * @param attemptId 唯一 visible-ASCII 保存尝试标识
   * @return 包含预览、保存结果和源/目标运行时摘要的不可变结果
   */
  public static ResultV1 apply(StateStore stateStore, int retainedStatesPerLane, String attemptId) {
    Objects.requireNonNull(stateStore, "stateStore");
    LoadOutcome loaded = resolvePendingIfNeeded(stateStore, stateStore.load());
    RootEnvelope root =
        loaded
            .root()
            .orElseThrow(
                () -> new IllegalStateException("sealed MARKET migration requires an active root"));
    return applyFromLoaded(stateStore, loaded, retainedStatesPerLane, attemptId, root.metadata());
  }

  /**
   * 使用调用方显式根元数据提交一个新的 sealed MARKET 代次。
   *
   * @param stateStore canonical 状态存储
   * @param retainedStatesPerLane 每个 lane 保留的近期完整市场状态数
   * @param attemptId 唯一 visible-ASCII 保存尝试标识
   * @param metadata 新代次根元数据
   * @return 包含预览、保存结果和源/目标运行时摘要的不可变结果
   */
  public static ResultV1 apply(
      StateStore stateStore, int retainedStatesPerLane, String attemptId, RootMetadata metadata) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(metadata, "metadata");
    return applyFromLoaded(
        stateStore,
        resolvePendingIfNeeded(stateStore, stateStore.load()),
        retainedStatesPerLane,
        attemptId,
        metadata);
  }

  /**
   * 在实际旧档加载路径中按需发布 sealed v5；已是 v5 或尚无完整代次时保持只读幂等。
   *
   * <p>若存在 save-attempt 边车，先经共享桥结算；v1-v4 源只在一个 root-last 新代中迁移， 成功后重新加载并核验写门恢复。未决或不可写状态不得伪造迁移结果。
   */
  public static UpgradeResultV1 upgradeIfNeeded(
      StateStore stateStore, LoadOutcome loaded, int retainedStatesPerLane, String attemptId) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(attemptId, "attemptId");
    LoadOutcome effective = resolvePendingIfNeeded(stateStore, loaded);
    if (effective.selectedPartTexts().isEmpty()) {
      return new UpgradeResultV1(effective, false, -1, -1, null);
    }
    int sourceVersion =
        CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(effective.selectedPartTexts());
    if (sourceVersion == 5) {
      return new UpgradeResultV1(effective, false, 5, 5, null);
    }
    if (sourceVersion < 1 || sourceVersion > 4) {
      throw new IllegalArgumentException(
          "unsupported source MARKET canonical encoding version: " + sourceVersion);
    }
    if (!effective.writeAllowed()) {
      throw new IllegalStateException(
          "legacy MARKET upgrade requires a writable complete generation: "
              + effective.diagnosticCode().orElse(effective.status().name()));
    }
    RootEnvelope root =
        effective
            .root()
            .orElseThrow(
                () -> new IllegalStateException("legacy MARKET upgrade requires an active root"));
    ResultV1 migration =
        applyFromLoaded(stateStore, effective, retainedStatesPerLane, attemptId, root.metadata());
    LoadOutcome settled = resolvePendingIfNeeded(stateStore, stateStore.load());
    if (!settled.writeAllowed()) {
      throw new IllegalStateException(
          "migrated MARKET generation did not restore the write gate: "
              + settled.diagnosticCode().orElse(settled.status().name()));
    }
    return new UpgradeResultV1(settled, true, sourceVersion, 5, migration);
  }

  private static ResultV1 applyFromLoaded(
      StateStore stateStore,
      LoadOutcome loaded,
      int retainedStatesPerLane,
      String attemptId,
      RootMetadata metadata) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(loaded, "loaded");
    Objects.requireNonNull(attemptId, "attemptId");
    Objects.requireNonNull(metadata, "metadata");
    if (retainedStatesPerLane < 1) {
      throw new IllegalArgumentException("retainedStatesPerLane must be positive");
    }
    if (!loaded.writeAllowed() || loaded.selectedPartTexts().isEmpty()) {
      throw new IllegalStateException(
          "sealed MARKET migration requires a writable complete generation: "
              + loaded.diagnosticCode().orElse(loaded.status().name()));
    }
    Map<GenerationDomain, String> sourceParts = loaded.selectedPartTexts();
    String sourceMarket = sourceParts.get(GenerationDomain.MARKET);
    if (sourceMarket == null) {
      throw new IllegalArgumentException("source generation is missing MARKET");
    }
    int sourceVersion = CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(sourceParts);
    if (sourceVersion == 5) {
      throw new IllegalArgumentException("source MARKET is already sealed v5");
    }
    if (sourceVersion < 1 || sourceVersion > 4) {
      throw new IllegalArgumentException(
          "unsupported source MARKET canonical encoding version: " + sourceVersion);
    }

    DecodedRuntimeParts full = CoreSessionRuntimeStateStoreMapper.decodeWithHistory(sourceParts);
    RuntimeFillPortfolioSealedMigrationV1 preview =
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(
            sourceMarket, full.snapshot().ledger(), retainedStatesPerLane);
    EnumMap<GenerationDomain, String> candidateParts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    candidateParts.putAll(sourceParts);
    candidateParts.put(GenerationDomain.MARKET, preview.targetMarketText());
    DecodedSealedRuntimeParts sealed =
        CoreSessionRuntimeStateStoreMapper.decodeSealedWithHistory(candidateParts);
    requireEquivalentOwners(full.snapshot(), sealed.snapshot(), preview);
    requireEquivalentRustHistory(full, sealed);

    SaveAttemptResult saveResult =
        publish(stateStore, loaded, new SaveRequest(attemptId, candidateParts, null, metadata));
    return new ResultV1(
        saveResult, preview, full.snapshot().stateHash(), sealed.snapshot().stateHash());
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

  private static void requireEquivalentOwners(
      CoreSessionRuntimeSnapshotV1 source,
      CoreSessionRuntimeSealedSnapshotV1 target,
      RuntimeFillPortfolioSealedMigrationV1 preview) {
    if (!preview.targetStateHash().equals(target.fillPortfolio().stateHash())
        || !source.runtimeId().equals(target.runtimeId())
        || !source.generationId().equals(target.generationId())
        || !source.componentIds().equals(target.componentIds())
        || !source.compositionHash().equals(target.compositionHash())
        || !source.impactTransitionPolicy().equals(target.impactTransitionPolicy())
        || !source.reservationPolicy().equals(target.reservationPolicy())
        || !source.ledger().equals(target.ledger())
        || !source.positions().equals(target.positions())
        || !source.orders().equals(target.orders())
        || !source.companyLifecycle().equals(target.companyLifecycle())
        || !source.terminationEvents().equals(target.terminationEvents())
        || !source.terminationStore().equals(target.terminationStore())) {
      throw new IllegalStateException(
          "sealed MARKET migration changed state outside the target fill portfolio");
    }
  }

  private static void requireEquivalentRustHistory(
      DecodedRuntimeParts source, DecodedSealedRuntimeParts target) {
    if (!Objects.equals(source.rustLiveSnapshotText(), target.rustLiveSnapshotText())
        || !Objects.equals(source.rustProductCatalogText(), target.rustProductCatalogText())
        || !Objects.equals(source.rustProductQuoteText(), target.rustProductQuoteText())
        || !Objects.equals(source.rustFundBookText(), target.rustFundBookText())
        || !Objects.equals(source.rustFundRuntimeText(), target.rustFundRuntimeText())
        || !Objects.equals(source.rustDividendRuntimeText(), target.rustDividendRuntimeText())) {
      throw new IllegalStateException("sealed MARKET migration changed Rust HISTORY state");
    }
  }

  /** 一次显式 sealed MARKET 迁移尝试的不可变结果。 */
  public static final class ResultV1 {
    private final SaveAttemptResult saveResult;
    private final RuntimeFillPortfolioSealedMigrationV1 preview;
    private final String sourceRuntimeStateHash;
    private final String targetRuntimeStateHash;

    private ResultV1(
        SaveAttemptResult saveResult,
        RuntimeFillPortfolioSealedMigrationV1 preview,
        String sourceRuntimeStateHash,
        String targetRuntimeStateHash) {
      this.saveResult = Objects.requireNonNull(saveResult, "saveResult");
      this.preview = Objects.requireNonNull(preview, "preview");
      this.sourceRuntimeStateHash =
          Objects.requireNonNull(sourceRuntimeStateHash, "sourceRuntimeStateHash");
      this.targetRuntimeStateHash =
          Objects.requireNonNull(targetRuntimeStateHash, "targetRuntimeStateHash");
    }

    /** 返回 StateStore root-last 保存结果。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "SaveAttemptResult is immutable and returned as the commit receipt.")
    public SaveAttemptResult saveResult() {
      return saveResult;
    }

    /** 返回经过源/目标回读核验的迁移预览。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "RuntimeFillPortfolioSealedMigrationV1 is immutable.")
    public RuntimeFillPortfolioSealedMigrationV1 preview() {
      return preview;
    }

    /** 返回迁移前完整运行时状态摘要。 */
    public String sourceRuntimeStateHash() {
      return sourceRuntimeStateHash;
    }

    /** 返回迁移后 sealed 运行时状态摘要。 */
    public String targetRuntimeStateHash() {
      return targetRuntimeStateHash;
    }
  }

  /** 实际加载路径按需迁移的结果，保留未迁移时的有效加载视图。 */
  public static final class UpgradeResultV1 {
    private final LoadOutcome loadOutcome;
    private final boolean migrated;
    private final int sourceMarketEncodingVersion;
    private final int targetMarketEncodingVersion;
    private final ResultV1 migration;

    private UpgradeResultV1(
        LoadOutcome loadOutcome,
        boolean migrated,
        int sourceMarketEncodingVersion,
        int targetMarketEncodingVersion,
        ResultV1 migration) {
      this.loadOutcome = Objects.requireNonNull(loadOutcome, "loadOutcome");
      this.migrated = migrated;
      this.sourceMarketEncodingVersion = sourceMarketEncodingVersion;
      this.targetMarketEncodingVersion = targetMarketEncodingVersion;
      this.migration = migration;
    }

    /** 返回迁移后或无需迁移时经边车结算的加载视图。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "LoadOutcome is immutable and carries exact selected part texts.")
    public LoadOutcome loadOutcome() {
      return loadOutcome;
    }

    /** 本次调用是否实际发布了新代次。 */
    public boolean migrated() {
      return migrated;
    }

    /** 返回源 MARKET 版本；没有已选代次时为 {@code -1}。 */
    public int sourceMarketEncodingVersion() {
      return sourceMarketEncodingVersion;
    }

    /** 返回结果 MARKET 版本；没有已选代次时为 {@code -1}。 */
    public int targetMarketEncodingVersion() {
      return targetMarketEncodingVersion;
    }

    /** 返回实际迁移事务结果；未发布新代时为空。 */
    public Optional<ResultV1> migration() {
      return Optional.ofNullable(migration);
    }
  }
}
