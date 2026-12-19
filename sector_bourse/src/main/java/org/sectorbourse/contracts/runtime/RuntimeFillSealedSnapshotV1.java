/*
 * 职责：把完整 fill 历史分区为初始状态、近期完整窗口、完整记录、旧前缀封条与有界展示价格历史。
 * 边界：不启用生产窗口本身；提供确定性增量重压缩、可扩展前缀链与旧 schema 只读兼容。
 * 失败语义：窗口/政策不一致、归档重叠、滚动链断裂、展示历史乱序/越界或摘要非法时拒绝。
 */
package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;

/** 以固定近期窗口、旧前缀封条和展示价格历史保存 fill 分区。 */
public final class RuntimeFillSealedSnapshotV1 {
  /** 当前分区合同版本，增加有界展示价格历史与增量前缀链。 */
  public static final int SCHEMA_VERSION = 2;

  /** 旧分区合同版本，只读兼容且不携带移除前缀中的历史展示样本。 */
  public static final int LEGACY_SCHEMA_VERSION = 1;

  /** 单 lane 最多保留的展示价格样本数。 */
  public static final int MAX_DISPLAY_HISTORY_SAMPLES = 5_000;

  private static final String STATE_HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_FILL_SEALED_SNAPSHOT_V1";
  private static final String REMOVED_PREFIX_DIGEST_DOMAIN_V1 =
      "SECTOR_BOURSE_RUNTIME_FILL_REMOVED_PREFIX_V1";
  private static final String REMOVED_PREFIX_CHAIN_DOMAIN_V2 =
      "SECTOR_BOURSE_RUNTIME_FILL_REMOVED_PREFIX_CHAIN_V2";

  private final int schemaVersion;
  private final FillStagedCommitMarketStateV1 initialMarketState;
  private final Optional<FillStagedCommitMarketStateV1> retainedWindowBase;
  private final List<FillStagedCommitMarketStateV1> retainedTailStates;
  private final RuntimeFillSnapshotV1 retainedSnapshot;
  private final RuntimeFillHistoryArchiveV1 archivedRecords;
  private final String removedPrefixDigest;
  private final List<CommittedPriceSampleV1> displayHistory;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final String stateHash;

  private RuntimeFillSealedSnapshotV1(
      int schemaVersion,
      FillStagedCommitMarketStateV1 initialMarketState,
      Optional<FillStagedCommitMarketStateV1> retainedWindowBase,
      List<FillStagedCommitMarketStateV1> retainedTailStates,
      List<FillStagedCommitRecordV1> retainedRecords,
      RuntimeFillHistoryArchiveV1 archivedRecords,
      String removedPrefixDigest,
      List<CommittedPriceSampleV1> displayHistory,
      FillImpactTransitionPolicyV1 impactTransitionPolicy) {
    if (schemaVersion != LEGACY_SCHEMA_VERSION && schemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException("fill sealed snapshot schema_version mismatch");
    }
    this.schemaVersion = schemaVersion;
    this.initialMarketState = Objects.requireNonNull(initialMarketState, "initialMarketState");
    this.retainedWindowBase = Objects.requireNonNull(retainedWindowBase, "retainedWindowBase");
    this.retainedTailStates = copyStates(retainedTailStates);
    this.archivedRecords = Objects.requireNonNull(archivedRecords, "archivedRecords");
    this.removedPrefixDigest =
        RuntimeSnapshotText.requireSha256(removedPrefixDigest, "removedPrefixDigest");
    this.impactTransitionPolicy =
        Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
    List<FillStagedCommitMarketStateV1> effectiveHistory =
        new ArrayList<FillStagedCommitMarketStateV1>(1 + this.retainedTailStates.size());
    FillStagedCommitMarketStateV1 base = this.retainedWindowBase.orElse(this.initialMarketState);
    if (this.retainedWindowBase.isPresent()
        && this.retainedWindowBase.get().equals(this.initialMarketState)) {
      throw new IllegalArgumentException(
          "retained window base must differ from the initial market state");
    }
    effectiveHistory.add(base);
    effectiveHistory.addAll(this.retainedTailStates);
    this.retainedSnapshot =
        new RuntimeFillSnapshotV1(effectiveHistory, retainedRecords, this.impactTransitionPolicy);
    validateIdentities(base);
    String emptyDigest = emptyRemovedPrefixDigest(schemaVersion);
    if (!this.retainedWindowBase.isPresent()) {
      if (!this.archivedRecords.isEmpty() || !this.removedPrefixDigest.equals(emptyDigest)) {
        throw new IllegalArgumentException(
            "uncompacted fill snapshot cannot carry archived records or a removed prefix digest");
      }
    } else if (this.removedPrefixDigest.equals(emptyDigest)) {
      throw new IllegalArgumentException(
          "compacted fill snapshot must commit a non-empty removed prefix");
    }
    this.displayHistory =
        normalizeDisplayHistory(displayHistory, this.retainedSnapshot.marketHistory());
    this.stateHash = computeStateHash(this);
  }

  /**
   * 从完整快照按固定近期状态预算建立分区，并保存有界展示价格历史。
   *
   * @param snapshot 完整已提交 fill 快照
   * @param retainedMarketStateCount 保留的近期完整市场状态数，至少为一
   * @return 不修改输入的分区
   */
  public static RuntimeFillSealedSnapshotV1 fromFull(
      RuntimeFillSnapshotV1 snapshot, int retainedMarketStateCount) {
    Objects.requireNonNull(snapshot, "snapshot");
    if (retainedMarketStateCount < 1) {
      throw new IllegalArgumentException("retainedMarketStateCount must be positive");
    }
    List<FillStagedCommitMarketStateV1> history = snapshot.marketHistory();
    int historySize = history.size();
    List<CommittedPriceSampleV1> displayHistory = displaySamples(history);
    if (historySize <= retainedMarketStateCount) {
      return new RuntimeFillSealedSnapshotV1(
          SCHEMA_VERSION,
          history.get(0),
          Optional.<FillStagedCommitMarketStateV1>empty(),
          history.subList(1, historySize),
          snapshot.records(),
          RuntimeFillHistoryArchiveV1.empty(),
          emptyRemovedPrefixDigest(SCHEMA_VERSION),
          displayHistory,
          snapshot.impactTransitionPolicy());
    }
    int cut = historySize - retainedMarketStateCount;
    Map<FillStagedCommitMarketStateV1, Integer> indexes =
        new HashMap<FillStagedCommitMarketStateV1, Integer>();
    for (int index = 0; index < historySize; index++) {
      indexes.put(history.get(index), Integer.valueOf(index));
    }
    List<FillStagedCommitRecordV1> retainedRecords =
        new ArrayList<FillStagedCommitRecordV1>(snapshot.records().size());
    List<FillStagedCommitRecordV1> archivedRecords =
        new ArrayList<FillStagedCommitRecordV1>(snapshot.records().size());
    for (FillStagedCommitRecordV1 record : snapshot.records()) {
      Integer beforeIndex = indexes.get(record.beforeMarketState());
      if (beforeIndex == null) {
        throw new IllegalArgumentException(
            "fill record before-state is outside the full market history");
      }
      if (beforeIndex.intValue() < cut) {
        archivedRecords.add(record);
      } else {
        retainedRecords.add(record);
      }
    }
    RuntimeFillHistoryArchiveV1 archive = RuntimeFillHistoryArchiveV1.fromRecords(archivedRecords);
    String removedDigest =
        appendRemovedPrefix(
            emptyRemovedPrefixDigest(SCHEMA_VERSION), history.subList(0, cut), archivedRecords);
    return new RuntimeFillSealedSnapshotV1(
        SCHEMA_VERSION,
        history.get(0),
        Optional.of(history.get(cut)),
        history.subList(cut + 1, historySize),
        retainedRecords,
        archive,
        removedDigest,
        displayHistory,
        snapshot.impactTransitionPolicy());
  }

  /** 从已校验持久化字段恢复旧 v1 或当前 v2 分区。 */
  public static RuntimeFillSealedSnapshotV1 restore(
      int schemaVersion,
      FillStagedCommitMarketStateV1 initialMarketState,
      Optional<FillStagedCommitMarketStateV1> retainedWindowBase,
      List<FillStagedCommitMarketStateV1> retainedTailStates,
      List<FillStagedCommitRecordV1> retainedRecords,
      RuntimeFillHistoryArchiveV1 archivedRecords,
      String removedPrefixDigest,
      FillImpactTransitionPolicyV1 impactTransitionPolicy) {
    return new RuntimeFillSealedSnapshotV1(
        schemaVersion,
        initialMarketState,
        retainedWindowBase,
        retainedTailStates,
        retainedRecords,
        archivedRecords,
        removedPrefixDigest,
        Collections.<CommittedPriceSampleV1>emptyList(),
        impactTransitionPolicy);
  }

  /** 恢复当前 v2 分区并保留其完整有界展示价格历史。 */
  public static RuntimeFillSealedSnapshotV1 restore(
      int schemaVersion,
      FillStagedCommitMarketStateV1 initialMarketState,
      Optional<FillStagedCommitMarketStateV1> retainedWindowBase,
      List<FillStagedCommitMarketStateV1> retainedTailStates,
      List<FillStagedCommitRecordV1> retainedRecords,
      RuntimeFillHistoryArchiveV1 archivedRecords,
      String removedPrefixDigest,
      List<CommittedPriceSampleV1> displayHistory,
      FillImpactTransitionPolicyV1 impactTransitionPolicy) {
    return new RuntimeFillSealedSnapshotV1(
        schemaVersion,
        initialMarketState,
        retainedWindowBase,
        retainedTailStates,
        retainedRecords,
        archivedRecords,
        removedPrefixDigest,
        displayHistory,
        impactTransitionPolicy);
  }

  /**
   * 将当前近期完整窗口折叠到指定预算，增量扩展归档与展示历史。
   *
   * <p>语义前缀承诺按状态追加，不依赖已移除完整状态仍然存在；旧 v1 分区升级为 v2 时以旧摘要为链起点， 之后可继续滚动压缩。展示价格历史独立保留，不受近期窗口裁剪影响。
   */
  public RuntimeFillSealedSnapshotV1 recompact(int retainedMarketStateCount) {
    if (retainedMarketStateCount < 1) {
      throw new IllegalArgumentException("retainedMarketStateCount must be positive");
    }
    List<FillStagedCommitMarketStateV1> history = retainedHistory();
    List<CommittedPriceSampleV1> normalizedDisplay =
        normalizeDisplayHistory(displayHistory, history);
    if (history.size() <= retainedMarketStateCount) {
      if (schemaVersion == SCHEMA_VERSION) {
        return this;
      }
      String upgradedDigest =
          retainedWindowBase.isPresent()
              ? removedPrefixDigest
              : emptyRemovedPrefixDigest(SCHEMA_VERSION);
      return new RuntimeFillSealedSnapshotV1(
          SCHEMA_VERSION,
          initialMarketState,
          retainedWindowBase,
          retainedTailStates,
          retainedSnapshot.records(),
          archivedRecords,
          upgradedDigest,
          normalizedDisplay,
          impactTransitionPolicy);
    }
    int cut = history.size() - retainedMarketStateCount;
    List<FillStagedCommitMarketStateV1> removedStates =
        new ArrayList<FillStagedCommitMarketStateV1>(history.subList(0, cut));
    Set<FillStagedCommitMarketStateV1> removedSet =
        new HashSet<FillStagedCommitMarketStateV1>(removedStates);
    List<FillStagedCommitRecordV1> newlyArchived = new ArrayList<FillStagedCommitRecordV1>();
    List<FillStagedCommitRecordV1> remainingRecords = new ArrayList<FillStagedCommitRecordV1>();
    for (FillStagedCommitRecordV1 record : retainedSnapshot.records()) {
      if (removedSet.contains(record.beforeMarketState())) {
        newlyArchived.add(record);
      } else {
        remainingRecords.add(record);
      }
    }
    RuntimeFillHistoryArchiveV1 nextArchive =
        archivedRecords.merge(RuntimeFillHistoryArchiveV1.fromRecords(newlyArchived));
    String previousDigest =
        schemaVersion == LEGACY_SCHEMA_VERSION && !retainedWindowBase.isPresent()
            ? emptyRemovedPrefixDigest(SCHEMA_VERSION)
            : removedPrefixDigest;
    String nextDigest = appendRemovedPrefix(previousDigest, removedStates, newlyArchived);
    return new RuntimeFillSealedSnapshotV1(
        SCHEMA_VERSION,
        initialMarketState,
        Optional.of(history.get(cut)),
        history.subList(cut + 1, history.size()),
        remainingRecords,
        nextArchive,
        nextDigest,
        normalizedDisplay,
        impactTransitionPolicy);
  }

  /** 返回分区合同版本。 */
  public int schemaVersion() {
    return schemaVersion;
  }

  /** 返回原始初始市场状态。 */
  public FillStagedCommitMarketStateV1 initialMarketState() {
    return initialMarketState;
  }

  /** 返回近期窗口边界；未裁剪时为空。 */
  public Optional<FillStagedCommitMarketStateV1> retainedWindowBase() {
    return retainedWindowBase;
  }

  /** 返回近期完整窗口边界后的状态。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The retained tail list and every market state are immutable.")
  public List<FillStagedCommitMarketStateV1> retainedTailStates() {
    return retainedTailStates;
  }

  /** 返回近期完整快照。 */
  public RuntimeFillSnapshotV1 retainedSnapshot() {
    return retainedSnapshot;
  }

  /** 返回近期完整市场状态窗口。 */
  public List<FillStagedCommitMarketStateV1> retainedHistory() {
    return retainedSnapshot.marketHistory();
  }

  /** 返回窗口内完整成交记录。 */
  public List<FillStagedCommitRecordV1> retainedRecords() {
    return retainedSnapshot.records();
  }

  /** 返回旧前缀封条归档。 */
  public RuntimeFillHistoryArchiveV1 archivedRecords() {
    return archivedRecords;
  }

  /** 返回已移除前缀承诺或可扩展链摘要。 */
  public String removedPrefixDigest() {
    return removedPrefixDigest;
  }

  /** 返回独立于近期完整窗口的有界展示价格历史。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The display history list and every sample are immutable.")
  public List<CommittedPriceSampleV1> displayHistory() {
    return displayHistory;
  }

  /** 返回共享成交影响策略。 */
  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  /** 判断是否已经裁剪近期完整窗口。 */
  public boolean isCompacted() {
    return retainedWindowBase.isPresent();
  }

  /** 返回当前已提交市场状态。 */
  public FillStagedCommitMarketStateV1 currentMarketState() {
    List<FillStagedCommitMarketStateV1> history = retainedSnapshot.marketHistory();
    return history.get(history.size() - 1);
  }

  /** 返回分区规范摘要。 */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeFillSealedSnapshotV1)) {
      return false;
    }
    RuntimeFillSealedSnapshotV1 that = (RuntimeFillSealedSnapshotV1) other;
    return schemaVersion == that.schemaVersion
        && initialMarketState.equals(that.initialMarketState)
        && retainedWindowBase.equals(that.retainedWindowBase)
        && retainedTailStates.equals(that.retainedTailStates)
        && retainedSnapshot.equals(that.retainedSnapshot)
        && archivedRecords.equals(that.archivedRecords)
        && removedPrefixDigest.equals(that.removedPrefixDigest)
        && displayHistory.equals(that.displayHistory)
        && impactTransitionPolicy.equals(that.impactTransitionPolicy)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        initialMarketState,
        retainedWindowBase,
        retainedTailStates,
        retainedSnapshot,
        archivedRecords,
        removedPrefixDigest,
        displayHistory,
        impactTransitionPolicy,
        stateHash);
  }

  private void validateIdentities(FillStagedCommitMarketStateV1 base) {
    String generationId = initialMarketState.snapshot().generationId();
    String instrumentId = initialMarketState.snapshot().instrumentId();
    if (!generationId.equals(base.snapshot().generationId())
        || !instrumentId.equals(base.snapshot().instrumentId())) {
      throw new IllegalArgumentException(
          "retained window base differs from the initial fill identity");
    }
    for (RuntimeFillRecordSealV1 seal : archivedRecords.seals()) {
      if (!generationId.equals(seal.generationId())
          || !instrumentId.equals(seal.instrumentId())
          || !impactTransitionPolicy.policyHash().equals(seal.impactTransitionPolicyHash())) {
        throw new IllegalArgumentException(
            "archived fill seal differs from the sealed snapshot identity or policy");
      }
    }
    for (FillStagedCommitRecordV1 record : retainedSnapshot.records()) {
      if (archivedRecords
              .findByJournalKey(record.journalEntry().journalIdempotencyKey())
              .isPresent()
          || archivedRecords.findByFillId(record.fillId()).isPresent()
          || archivedRecords
              .findByLedgerTransactionId(record.ledgerTransaction().transactionId())
              .isPresent()) {
        throw new IllegalArgumentException(
            "retained fill record overlaps the archived record seals");
      }
    }
  }

  private static List<CommittedPriceSampleV1> normalizeDisplayHistory(
      List<CommittedPriceSampleV1> provided, List<FillStagedCommitMarketStateV1> retainedHistory) {
    Objects.requireNonNull(provided, "displayHistory");
    if (provided.size() > MAX_DISPLAY_HISTORY_SAMPLES) {
      throw new IllegalArgumentException("display price history exceeds the bounded sample limit");
    }
    List<CommittedPriceSampleV1> retainedSamples = displaySamples(retainedHistory);
    List<CommittedPriceSampleV1> source =
        provided.isEmpty() ? retainedSamples : copySamples(provided);
    CommittedPriceSampleV1 previous = null;
    for (CommittedPriceSampleV1 sample : source) {
      if (previous != null && previous.compareTo(sample) > 0) {
        throw new IllegalArgumentException("display price history must be ordered by day and tick");
      }
      previous = sample;
    }
    if (source.size() < retainedSamples.size()) {
      throw new IllegalArgumentException(
          "display price history does not cover the retained market state sequence");
    }
    int sourceOffset = source.size() - retainedSamples.size();
    for (int index = 0; index < retainedSamples.size(); index++) {
      if (!source.get(sourceOffset + index).equals(retainedSamples.get(index))) {
        throw new IllegalArgumentException(
            "display price history does not close over the retained market state sequence");
      }
    }
    return Collections.unmodifiableList(source);
  }

  private static List<CommittedPriceSampleV1> displaySamples(
      List<FillStagedCommitMarketStateV1> history) {
    int from = Math.max(0, history.size() - MAX_DISPLAY_HISTORY_SAMPLES);
    List<CommittedPriceSampleV1> result =
        new ArrayList<CommittedPriceSampleV1>(history.size() - from);
    for (int index = from; index < history.size(); index++) {
      result.add(CommittedPriceSampleV1.fromMarketState(history.get(index)));
    }
    return result;
  }

  private static List<CommittedPriceSampleV1> copySamples(List<CommittedPriceSampleV1> source) {
    List<CommittedPriceSampleV1> copied = new ArrayList<CommittedPriceSampleV1>(source.size());
    for (CommittedPriceSampleV1 sample : source) {
      copied.add(Objects.requireNonNull(sample, "displayPriceSample"));
    }
    return copied;
  }

  private static String appendRemovedPrefix(
      String previousDigest,
      List<FillStagedCommitMarketStateV1> removedStates,
      List<FillStagedCommitRecordV1> removedRecords) {
    Objects.requireNonNull(previousDigest, "previousDigest");
    Objects.requireNonNull(removedStates, "removedStates");
    Objects.requireNonNull(removedRecords, "removedRecords");
    if (removedRecords.isEmpty() && removedStates.isEmpty()) {
      return previousDigest;
    }
    Map<FillStagedCommitMarketStateV1, List<FillStagedCommitRecordV1>> byState =
        new HashMap<FillStagedCommitMarketStateV1, List<FillStagedCommitRecordV1>>();
    Set<FillStagedCommitMarketStateV1> allowed =
        new HashSet<FillStagedCommitMarketStateV1>(removedStates);
    for (FillStagedCommitRecordV1 record : removedRecords) {
      Objects.requireNonNull(record, "removedRecord");
      if (!allowed.contains(record.beforeMarketState())) {
        throw new IllegalArgumentException(
            "archived record before-state is outside the removed prefix");
      }
      List<FillStagedCommitRecordV1> records = byState.get(record.beforeMarketState());
      if (records == null) {
        records = new ArrayList<FillStagedCommitRecordV1>();
        byState.put(record.beforeMarketState(), records);
      }
      records.add(record);
    }
    String digest = previousDigest;
    int consumedRecords = 0;
    for (FillStagedCommitMarketStateV1 state : removedStates) {
      List<FillStagedCommitRecordV1> stateRecords = byState.get(state);
      List<String> fields = new ArrayList<String>();
      fields.add(digest);
      fields.add("state");
      RuntimeFillSnapshotV1.appendMarketState(fields, state);
      fields.add(Integer.toString(stateRecords == null ? 0 : stateRecords.size()));
      if (stateRecords != null) {
        for (FillStagedCommitRecordV1 record : stateRecords) {
          RuntimeFillSnapshotV1.appendRecord(fields, record);
        }
        consumedRecords = Math.addExact(consumedRecords, stateRecords.size());
      }
      digest =
          RuntimeSnapshotDigest.sha256(
              REMOVED_PREFIX_CHAIN_DOMAIN_V2, fields.toArray(new String[fields.size()]));
    }
    if (consumedRecords != removedRecords.size()) {
      throw new IllegalArgumentException("removed prefix contains duplicate or unknown state");
    }
    return digest;
  }

  private static String emptyRemovedPrefixDigest(int schemaVersion) {
    if (schemaVersion == LEGACY_SCHEMA_VERSION) {
      return RuntimeSnapshotDigest.sha256(
          REMOVED_PREFIX_DIGEST_DOMAIN_V1, Integer.toString(LEGACY_SCHEMA_VERSION), "0", "0");
    }
    return RuntimeSnapshotDigest.sha256(
        REMOVED_PREFIX_CHAIN_DOMAIN_V2, Integer.toString(SCHEMA_VERSION), "empty");
  }

  private static String computeStateHash(RuntimeFillSealedSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(snapshot.schemaVersion));
    RuntimeFillSnapshotV1.appendPolicy(fields, snapshot.impactTransitionPolicy);
    fields.add("initial");
    RuntimeFillSnapshotV1.appendMarketState(fields, snapshot.initialMarketState);
    if (snapshot.retainedWindowBase.isPresent()) {
      fields.add("base-present");
      RuntimeFillSnapshotV1.appendMarketState(fields, snapshot.retainedWindowBase.get());
    } else {
      fields.add("base-absent");
    }
    fields.add(Integer.toString(snapshot.retainedTailStates.size()));
    for (FillStagedCommitMarketStateV1 state : snapshot.retainedTailStates) {
      RuntimeFillSnapshotV1.appendMarketState(fields, state);
    }
    fields.add(Integer.toString(snapshot.retainedSnapshot.records().size()));
    for (FillStagedCommitRecordV1 record : snapshot.retainedSnapshot.records()) {
      RuntimeFillSnapshotV1.appendRecord(fields, record);
    }
    fields.add(snapshot.archivedRecords.stateHash());
    fields.add(snapshot.removedPrefixDigest);
    if (snapshot.schemaVersion == SCHEMA_VERSION) {
      fields.add(Integer.toString(snapshot.displayHistory.size()));
      for (CommittedPriceSampleV1 sample : snapshot.displayHistory) {
        fields.add(Long.toString(sample.dayId()));
        fields.add(Long.toString(sample.tick()));
        fields.add(Long.toString(sample.price().raw()));
        fields.add(Long.toString(sample.marketActivityVolumeUnits()));
      }
    }
    return RuntimeSnapshotDigest.sha256(
        STATE_HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static List<FillStagedCommitMarketStateV1> copyStates(
      List<FillStagedCommitMarketStateV1> source) {
    Objects.requireNonNull(source, "retainedTailStates");
    List<FillStagedCommitMarketStateV1> copied =
        new ArrayList<FillStagedCommitMarketStateV1>(source.size());
    for (FillStagedCommitMarketStateV1 state : source) {
      copied.add(Objects.requireNonNull(state, "retainedTailState"));
    }
    return Collections.unmodifiableList(copied);
  }
}
