// 保存尝试恢复信封：持有完整 SaveAttemptV1 快照及候选生成证据，外层证据与裁决可独立推进。
// 记录状态严格单向：ACTIVE→EVIDENCE_PERSISTED→SETTLING→TOMBSTONE；存储进度独立单向推进至 ROOT_VERIFIED 或 ROOT_UNKNOWN。
// 每次成功转换递增 recordVersion 并重算 recordHash；墓碑为终态，拒绝一切后续转换。
// 不变量：信封必须存于根文档未引用的独立键下，否则候选根依赖快照会形成哈希循环；冻结尝试的证据不得写入快照。
// 写入门：仅当墓碑且持有安全非恢复决定时 writesAllowed 为真，恢复记录永不释放写入。

package org.sectorbourse.contracts.save;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;

/**
 * 不可变的 schema-v1 信封，用于独立的保存尝试恢复。
 *
 * <p>该信封保留一份完整的 {@link SaveAttemptV1} 快照，以及存储状态机所需的候选生成 证据。外层 {@link SaveDiskEvidenceV1} 和 {@link
 * SaveAdjudicationDecisionV1} 字段可以独立于该快照推进。特别地， 为冻结尝试持久化的证据不会插入到快照中：这防止 未经裁决的磁盘观察结果成为冻结尝试身份的一部分。
 *
 * <p>记录状态转换是严格的：
 *
 * <pre>
 * 记录状态：ACTIVE --withEvidence--&gt; EVIDENCE_PERSISTED
 * 记录状态：EVIDENCE_PERSISTED --withDecision--&gt; SETTLING
 * 记录状态：SETTLING --markTombstone--&gt; TOMBSTONE
 * </pre>
 *
 * <p>存储进度转换是独立且严格的：
 *
 * <pre>
 * 存储进度：PREPARED -&gt; PARTS_STAGED -&gt; ROOT_WRITE_INTENT
 * 存储进度：ROOT_WRITE_INTENT -&gt; ROOT_WRITE_RETURNED | ROOT_UNKNOWN
 * 存储进度：ROOT_WRITE_RETURNED -&gt; ROOT_VERIFIED | ROOT_UNKNOWN
 * 存储进度：ROOT_UNKNOWN -&gt; ROOT_VERIFIED
 * </pre>
 *
 * <p>每次成功转换都会递增 {@code recordVersion} 并重新计算 {@code recordHash}。墓碑是终态，拒绝后续转换。持久化必须将此
 * 信封存储在根文档或恢复文档未引用的独立键下；否则 依赖候选根的尝试快照会创建哈希循环。
 */
public final class SaveAttemptRecoveryRecordV1 {
  /** 当前信封 schema 版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 信封生命周期状态。 */
  public enum RecordState {
    /** 活动尝试被保留，外层证据尚未持久化。 */
    ACTIVE,

    /** 外层磁盘证据已持久化，但尚未记录裁决决定。 */
    EVIDENCE_PERSISTED,

    /** 裁决决定已持久化，结算工作可以继续。 */
    SETTLING,

    /** 终态恢复证据；不允许进一步的信封转换。 */
    TOMBSTONE
  }

  /** 候选保存存储进度，独立于信封生命周期状态。 */
  public enum StorageProgress {
    /** 尝试记录在候选分片暂存之前已存在。 */
    PREPARED,

    /** 候选生成分片已暂存。 */
    PARTS_STAGED,

    /** 根写入意图已持久化，根写入可能已开始。 */
    ROOT_WRITE_INTENT,

    /** 根写入调用已返回，但根验证尚未完成。 */
    ROOT_WRITE_RETURNED,

    /** 回读已证明完整的候选根和清单。 */
    ROOT_VERIFIED,

    /** 根写入或回读无法分类，需要下次加载的证据。 */
    ROOT_UNKNOWN
  }

  private final int schemaVersion;
  private final int recordVersion;
  private final RecordState recordState;
  private final StorageProgress storageProgress;
  private final SaveAttemptV1 attemptSnapshot;
  private final GenerationId candidateGenerationId;
  private final String candidateManifestSha256;
  private final SaveWriteModeV1 writeMode;
  private final SaveDiskEvidenceV1 diskEvidence;
  private final SaveAdjudicationDecisionV1 decision;
  private final String attemptHash;
  private final String recordHash;

  /**
   * 创建一个经过验证的恢复信封。
   *
   * <p>仅当快照阶段需要裁决数据时，外层证据和决定才复制已结算的尝试快照。对于未结算的快照，它们保持为独立的信封 数据，并被 {@link #toAttempt()} 忽略。
   *
   * @param schemaVersion 精确的信封 schema 版本
   * @param recordVersion 严格单调递增的正数记录版本
   * @param recordState 当前生命周期状态
   * @param storageProgress 当前候选存储进度
   * @param attemptSnapshot 完整的不可变尝试快照
   * @param candidateGenerationId 候选定宽生成身份
   * @param candidateManifestSha256 带 {@code sha256:} 前缀的规范候选清单哈希
   * @param writeMode 普通保存或另存为模式
   * @param diskEvidence 可选的外层磁盘证据
   * @param decision 可选的外层裁决决定
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果 schema、状态、身份、证据或模式不一致
   */
  public SaveAttemptRecoveryRecordV1(
      int schemaVersion,
      int recordVersion,
      RecordState recordState,
      StorageProgress storageProgress,
      SaveAttemptV1 attemptSnapshot,
      GenerationId candidateGenerationId,
      String candidateManifestSha256,
      SaveWriteModeV1 writeMode,
      SaveDiskEvidenceV1 diskEvidence,
      SaveAdjudicationDecisionV1 decision) {
    if (schemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException("unsupported recovery-record schema version");
    }
    if (recordVersion < 1) {
      throw new IllegalArgumentException("recordVersion must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.recordVersion = recordVersion;
    this.recordState = Objects.requireNonNull(recordState, "recordState");
    this.storageProgress = Objects.requireNonNull(storageProgress, "storageProgress");
    this.attemptSnapshot = Objects.requireNonNull(attemptSnapshot, "attemptSnapshot");
    this.candidateGenerationId =
        Objects.requireNonNull(candidateGenerationId, "candidateGenerationId");
    this.candidateManifestSha256 =
        requireSha256(candidateManifestSha256, "candidateManifestSha256");
    this.writeMode = Objects.requireNonNull(writeMode, "writeMode");
    this.diskEvidence = diskEvidence;
    this.decision = decision;
    this.attemptHash = attemptSnapshot.attemptHash();
    validateEnvelope();
    this.recordHash = SaveCanonicalHash.saveAttemptRecoveryRecord(this);
  }

  /**
   * 在 {@link RecordState#ACTIVE} 和 {@link StorageProgress#PREPARED} 状态下创建 version-1 信封。
   *
   * <p>如果提供的快照已包含决定，则初始记录状态为 {@link RecordState#SETTLING}；如果它包含证据但没有决定，则初始状态为 {@link
   * RecordState#EVIDENCE_PERSISTED}。普通的活动/冻结尝试以 {@link RecordState#ACTIVE} 开始。
   *
   * @param attempt 不可变尝试快照
   * @param candidateGenerationId 候选定宽生成身份
   * @param candidateManifestSha256 带 {@code sha256:} 前缀的规范候选清单哈希
   * @param writeMode 普通保存或另存为模式
   * @return 记录版本为 1 的初始恢复信封
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果候选或写入模式证据不一致
   */
  public static SaveAttemptRecoveryRecordV1 from(
      SaveAttemptV1 attempt,
      GenerationId candidateGenerationId,
      String candidateManifestSha256,
      SaveWriteModeV1 writeMode) {
    Objects.requireNonNull(attempt, "attempt");
    SaveDiskEvidenceV1 evidence = attempt.diskEvidence().orElse(null);
    SaveAdjudicationDecisionV1 decision = attempt.decision().orElse(null);
    RecordState state;
    if (decision != null) {
      state = RecordState.SETTLING;
    } else if (evidence != null) {
      state = RecordState.EVIDENCE_PERSISTED;
    } else {
      state = RecordState.ACTIVE;
    }
    return new SaveAttemptRecoveryRecordV1(
        SCHEMA_VERSION,
        1,
        state,
        StorageProgress.PREPARED,
        attempt,
        candidateGenerationId,
        candidateManifestSha256,
        writeMode,
        evidence,
        decision);
  }

  /**
   * 返回显式的信封 schema 版本。
   *
   * @return schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回正的信封记录版本。
   *
   * @return 单调记录版本
   */
  public int recordVersion() {
    return recordVersion;
  }

  /**
   * 返回信封生命周期状态。
   *
   * @return 记录状态
   */
  public RecordState recordState() {
    return recordState;
  }

  /**
   * 返回独立的候选存储进度。
   *
   * @return 存储进度
   */
  public StorageProgress storageProgress() {
    return storageProgress;
  }

  /**
   * 返回完整的不可变尝试快照。
   *
   * <p>快照是重建的，而不是从内部存储返回，因此此信封 从不暴露存储的对象引用。此访问器仅用于信息目的，绝不能 用于释放业务写入锁；调用者必须使用 {@link
   * #writesAllowed()}。
   *
   * @return 重建的尝试快照
   */
  public SaveAttemptV1 attemptSnapshot() {
    return toAttempt();
  }

  /**
   * 返回候选生成身份。
   *
   * @return 定宽候选生成
   */
  public GenerationId candidateGenerationId() {
    return candidateGenerationId;
  }

  /**
   * 返回带前缀的候选清单哈希。
   *
   * @return 规范 {@code sha256:} 哈希
   */
  public String candidateManifestSha256() {
    return candidateManifestSha256;
  }

  /**
   * 返回保存分支转换模式。
   *
   * @return 普通或另存为模式
   */
  public SaveWriteModeV1 writeMode() {
    return writeMode;
  }

  /**
   * 返回尝试快照中的进程会话 nonce。
   *
   * @return 会话 nonce
   */
  public String sessionNonce() {
    return attemptSnapshot.sessionNonce();
  }

  /**
   * 返回快照中的尝试序号。
   *
   * @return 正的尝试序号
   */
  public long ordinal() {
    return attemptSnapshot.ordinal();
  }

  /**
   * 返回快照中的尝试身份。
   *
   * @return 确定性尝试身份
   */
  public String attemptId() {
    return attemptSnapshot.attemptId();
  }

  /**
   * 返回快照中的完整冻结基础。
   *
   * @return 尝试基础
   */
  public SaveAttemptBasisV1 basis() {
    return attemptSnapshot.basis();
  }

  /**
   * 返回快照的谱系身份。
   *
   * @return 谱系身份
   */
  public String lineageId() {
    return attemptSnapshot.lineageId();
  }

  /**
   * 返回快照的打开基础身份。
   *
   * @return 打开基础身份
   */
  public String openingBasisId() {
    return attemptSnapshot.openingBasisId();
  }

  /**
   * 返回快照中可选的旧根。
   *
   * @return 可选的旧根
   */
  public Optional<RootCommitId> oldRootCommitId() {
    return attemptSnapshot.oldRootCommitId();
  }

  /**
   * 返回快照中的候选根。
   *
   * @return 候选根
   */
  public RootCommitId candidateRootCommitId() {
    return attemptSnapshot.candidateRootCommitId();
  }

  /**
   * 返回快照中的生命周期阶段。
   *
   * @return 尝试阶段
   */
  public SaveAttemptPhaseV1 phase() {
    return attemptSnapshot.phase();
  }

  /**
   * 返回快照中的回调证据。
   *
   * @return 回调证据
   */
  public SaveCallbackEvidenceV1 callbackEvidence() {
    return attemptSnapshot.callbackEvidence();
  }

  /**
   * 返回可选的快照诊断代码。
   *
   * @return 可选的诊断代码
   */
  public Optional<String> diagnosticCode() {
    return attemptSnapshot.diagnosticCode();
  }

  /**
   * 返回可选的外层磁盘证据。
   *
   * @return 可选的证据信封
   */
  public Optional<SaveDiskEvidenceV1> diskEvidence() {
    return Optional.ofNullable(diskEvidence);
  }

  /**
   * 返回可选的外层裁决决定。
   *
   * @return 可选的决定
   */
  public Optional<SaveAdjudicationDecisionV1> decision() {
    return Optional.ofNullable(decision);
  }

  /**
   * 返回尝试快照哈希。
   *
   * @return 小写 SHA-256 尝试哈希
   */
  public String attemptHash() {
    return attemptHash;
  }

  /**
   * 返回完整的信封哈希。
   *
   * @return 小写 SHA-256 记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  /**
   * 返回此恢复信封的唯一业务写入门。
   *
   * <p>只有在安全决定已持久化且信封已成为终态 {@link RecordState#TOMBSTONE} 之后，写入才会释放。{@link RecordState#SETTLING}
   * 记录始终 返回 {@code false}，即使其决定是 adopt、replay 或 discard。需要恢复的 记录永远不能成为墓碑，因此永远不能释放写入。
   *
   * @return 仅当为具有安全非恢复决定的墓碑时返回 {@code true}
   */
  public boolean writesAllowed() {
    return recordState == RecordState.TOMBSTONE && isSafeDecision(decision);
  }

  /**
   * 在不更改尝试或裁决数据的情况下推进候选存储进度。
   *
   * @param nextProgress 精确的下一个进度值
   * @return 记录版本递增且哈希重新计算的新信封
   * @throws NullPointerException 如果 {@code nextProgress} 为 {@code null}
   * @throws IllegalStateException 如果记录是墓碑或转换不是前进的
   */
  public SaveAttemptRecoveryRecordV1 withStorageProgress(StorageProgress nextProgress) {
    Objects.requireNonNull(nextProgress, "nextProgress");
    if (recordState == RecordState.TOMBSTONE) {
      throw new IllegalStateException("tombstone record cannot change storage progress");
    }
    if (!isAllowedStorageTransition(storageProgress, nextProgress)) {
      throw new IllegalStateException(
          "storage progress cannot transition from " + storageProgress + " to " + nextProgress);
    }
    return copy(nextRecordVersion(), recordState, nextProgress, diskEvidence, decision);
  }

  /**
   * 持久化外层磁盘证据并将 {@link RecordState#ACTIVE} 推进到 {@link RecordState#EVIDENCE_PERSISTED}。
   *
   * <p>尝试快照和候选存储进度保持不变。结果记录哈希 覆盖该证据，但尝试哈希仍为冻结的快照哈希。
   *
   * @param evidence 此尝试的磁盘证据
   * @return 新的证据已持久化信封
   * @throws NullPointerException 如果 {@code evidence} 为 {@code null}
   * @throws IllegalStateException 如果记录不是活动的
   * @throws IllegalArgumentException 如果证据属于另一个尝试
   */
  public SaveAttemptRecoveryRecordV1 withEvidence(SaveDiskEvidenceV1 evidence) {
    Objects.requireNonNull(evidence, "evidence");
    if (recordState != RecordState.ACTIVE) {
      throw new IllegalStateException("evidence may only be persisted from ACTIVE");
    }
    if (!attemptId().equals(evidence.attemptId())) {
      throw new IllegalArgumentException("disk evidence belongs to another attempt");
    }
    return copy(
        nextRecordVersion(), RecordState.EVIDENCE_PERSISTED, storageProgress, evidence, null);
  }

  /**
   * 记录外层决定并将 {@link RecordState#EVIDENCE_PERSISTED} 推进到 {@link RecordState#SETTLING}。
   *
   * <p>adopt 决定需要完整匹配的候选证据。replay 和 discard 需要 完整匹配的旧根证据。recovery-required 接受任何保留的证据，因为
   * 不安全或混合的证据本身就是结算无法安全进行的原因。
   *
   * @param nextDecision 裁决决定
   * @return 新的结算中信封
   * @throws NullPointerException 如果 {@code nextDecision} 为 {@code null}
   * @throws IllegalStateException 如果记录不是证据已持久化状态
   * @throws IllegalArgumentException 如果决定与证据的组合无效
   */
  public SaveAttemptRecoveryRecordV1 withDecision(SaveAdjudicationDecisionV1 nextDecision) {
    Objects.requireNonNull(nextDecision, "nextDecision");
    if (recordState != RecordState.EVIDENCE_PERSISTED) {
      throw new IllegalStateException("a decision may only be recorded from EVIDENCE_PERSISTED");
    }
    return copy(
        nextRecordVersion(), RecordState.SETTLING, storageProgress, diskEvidence, nextDecision);
  }

  /**
   * 将结算中信封标记为终态墓碑。
   *
   * <p>所有证据仍保留用于审计和恢复。不接受后续的存储或记录状态 转换。
   *
   * @return 记录版本递增且哈希重新计算的墓碑信封
   * @throws IllegalStateException 如果记录不是结算中状态
   */
  public SaveAttemptRecoveryRecordV1 markTombstone() {
    if (recordState != RecordState.SETTLING) {
      throw new IllegalStateException("only a settling record may become a tombstone");
    }
    if (!isSafeDecision(decision)) {
      throw new IllegalStateException("recovery-required decision cannot become a tombstone");
    }
    return copy(
        nextRecordVersion(), RecordState.TOMBSTONE, storageProgress, diskEvidence, decision);
  }

  /**
   * 替换尝试快照，同时保留此信封的身份。
   *
   * <p>下一个快照必须标识同一尝试，并携带完全相同的 {@link SaveAttemptBasisV1}，包括候选根。记录状态、存储进度和外层
   * 裁决证据保持不变。即使提供的快照在值上相等，记录版本也会递增。
   *
   * @param nextSnapshot 下一个不可变尝试快照
   * @return 带有替换快照的新信封
   * @throws NullPointerException 如果 {@code nextSnapshot} 为 {@code null}
   * @throws IllegalStateException 如果此记录是墓碑
   * @throws IllegalArgumentException 如果尝试身份、基础或生命周期转换发生变化
   */
  public SaveAttemptRecoveryRecordV1 withAttemptSnapshot(SaveAttemptV1 nextSnapshot) {
    Objects.requireNonNull(nextSnapshot, "nextSnapshot");
    if (recordState == RecordState.TOMBSTONE) {
      throw new IllegalStateException("tombstone record cannot change its attempt snapshot");
    }
    if (!attemptId().equals(nextSnapshot.attemptId()) || !basis().equals(nextSnapshot.basis())) {
      throw new IllegalArgumentException("next snapshot changed attempt identity or basis");
    }
    if (!isAllowedAttemptSnapshotTransition(attemptSnapshot, nextSnapshot)) {
      throw new IllegalArgumentException(
          "next snapshot changed lifecycle phase without a valid transition");
    }
    return new SaveAttemptRecoveryRecordV1(
        schemaVersion,
        nextRecordVersion(),
        recordState,
        storageProgress,
        nextSnapshot,
        candidateGenerationId,
        candidateManifestSha256,
        writeMode,
        diskEvidence,
        decision);
  }

  /**
   * 在安全墓碑之后打开下一个尝试。
   *
   * <p>新快照必须是 {@link SaveAttemptPhaseV1#FROZEN} 且没有已报告的回调，具有 严格更大的序号，保留此活动的谱系和打开基础，并从
   * 已结算决定选择的根开始。候选生成也必须增加。新 信封以 {@link RecordState#ACTIVE} 和 {@link StorageProgress#PREPARED} 开始，清除
   * 外层证据和决定，并继续单调递增的记录版本。
   *
   * @param nextSnapshot 下一个尝试快照
   * @param newGeneration 下一个候选生成身份
   * @param newManifestSha256 下一个候选清单哈希
   * @param newWriteMode 下一个普通或另存为写入模式
   * @return 下一个尝试的活动信封
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalStateException 如果此记录不是墓碑
   * @throws IllegalArgumentException 如果序号、活动身份、起始根、初始 阶段、生成或清单无效
   */
  public SaveAttemptRecoveryRecordV1 beginNextAttempt(
      SaveAttemptV1 nextSnapshot,
      GenerationId newGeneration,
      String newManifestSha256,
      SaveWriteModeV1 newWriteMode) {
    Objects.requireNonNull(nextSnapshot, "nextSnapshot");
    Objects.requireNonNull(newGeneration, "newGeneration");
    Objects.requireNonNull(newManifestSha256, "newManifestSha256");
    Objects.requireNonNull(newWriteMode, "newWriteMode");
    if (recordState != RecordState.TOMBSTONE) {
      throw new IllegalStateException("next attempt requires a tombstone");
    }
    if (nextSnapshot.ordinal() <= ordinal()) {
      throw new IllegalArgumentException("next attempt ordinal must increase");
    }
    if (!lineageId().equals(nextSnapshot.lineageId())
        || !openingBasisId().equals(nextSnapshot.openingBasisId())) {
      throw new IllegalArgumentException("next attempt changed campaign lineage or opening basis");
    }
    if (nextSnapshot.phase() != SaveAttemptPhaseV1.FROZEN
        || nextSnapshot.callbackEvidence().outcome() != SaveCallbackOutcomeV1.NOT_REPORTED) {
      throw new IllegalArgumentException(
          "next attempt must start frozen without callback evidence");
    }
    if (newGeneration.compareTo(candidateGenerationId) <= 0) {
      throw new IllegalArgumentException("next attempt generation must increase");
    }
    RootCommitId expectedOldRoot = settledRootForNextAttempt();
    if (!nextSnapshot.oldRootCommitId().equals(Optional.of(expectedOldRoot))) {
      throw new IllegalArgumentException("next attempt does not start from the settled root");
    }
    return new SaveAttemptRecoveryRecordV1(
        schemaVersion,
        nextRecordVersion(),
        RecordState.ACTIVE,
        StorageProgress.PREPARED,
        nextSnapshot,
        newGeneration,
        newManifestSha256,
        newWriteMode,
        null,
        null);
  }

  /**
   * 针对一个具体的候选清单和活动根验证此信封。
   *
   * <p>这仅是语义门；它不读取存储也不修改信封。提供的 活动清单必须等于此信封保留的候选生成、尝试和清单哈希。提供的根必须是保留的候选根，携带该确切的活动 清单，并保留此尝试的谱系和打开基础。
   *
   * @param manifest 候选生成清单
   * @param root 候选活动根
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果任何候选身份不同
   */
  public void validateAgainstCandidate(GenerationManifest manifest, RootEnvelope root) {
    Objects.requireNonNull(manifest, "manifest");
    Objects.requireNonNull(root, "root");
    if (!candidateGenerationId.equals(manifest.generationId())) {
      throw new IllegalArgumentException("candidate generation mismatch");
    }
    if (!candidateManifestSha256.equals(manifest.manifestSha256())) {
      throw new IllegalArgumentException("candidate manifest hash mismatch");
    }
    if (!attemptId().equals(manifest.saveAttemptId())) {
      throw new IllegalArgumentException("candidate manifest belongs to another attempt");
    }
    if (!lineageId().equals(root.metadata().lineageId())) {
      throw new IllegalArgumentException("candidate root lineage mismatch");
    }
    if (!root.metadata().openingBasisId().isPresent()
        || !openingBasisId().equals(root.metadata().openingBasisId().get())) {
      throw new IllegalArgumentException("candidate root opening basis mismatch");
    }
    if (!candidateRootCommitId().equals(root.rootCommitId())) {
      throw new IllegalArgumentException("candidate root commit mismatch");
    }
    if (!root.activeGeneration().isPresent() || !manifest.equals(root.activeGeneration().get())) {
      throw new IllegalArgumentException("candidate root active manifest mismatch");
    }
  }

  /**
   * 重建不可变尝试快照。
   *
   * <p>仅当快照阶段本身为 {@link SaveAttemptPhaseV1#ADJUDICATED} 或 {@link
   * SaveAttemptPhaseV1#RECOVERY_REQUIRED} 时才提供外层证据和决定。对于 {@link SaveAttemptPhaseV1#FROZEN}
   * 及所有其他未结算阶段，它们会被忽略，因此仅信封 证据绝不会改变快照阶段或尝试哈希。
   *
   * <p>此方法仅用于信息目的，绝不能用于释放业务写入锁； 调用者必须使用 {@link #writesAllowed()}。
   *
   * @return 带有其保留尝试哈希的已验证尝试快照
   * @throws IllegalStateException 如果重建的尝试哈希不同
   */
  public SaveAttemptV1 toAttempt() {
    SaveDiskEvidenceV1 snapshotDisk = null;
    SaveAdjudicationDecisionV1 snapshotDecision = null;
    if (attemptSnapshot.phase() == SaveAttemptPhaseV1.ADJUDICATED
        || attemptSnapshot.phase() == SaveAttemptPhaseV1.RECOVERY_REQUIRED) {
      snapshotDisk = diskEvidence;
      snapshotDecision = decision;
    }
    SaveAttemptV1 reconstructed =
        new SaveAttemptV1(
            sessionNonce(),
            ordinal(),
            basis(),
            phase(),
            callbackEvidence(),
            snapshotDisk,
            snapshotDecision,
            diagnosticCode().orElse(null));
    if (!attemptHash.equals(reconstructed.attemptHash())) {
      throw new IllegalStateException("recovery record attempt hash mismatch");
    }
    return reconstructed;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SaveAttemptRecoveryRecordV1)) {
      return false;
    }
    SaveAttemptRecoveryRecordV1 that = (SaveAttemptRecoveryRecordV1) other;
    return schemaVersion == that.schemaVersion
        && recordVersion == that.recordVersion
        && recordState == that.recordState
        && storageProgress == that.storageProgress
        && attemptSnapshot.equals(that.attemptSnapshot)
        && candidateGenerationId.equals(that.candidateGenerationId)
        && candidateManifestSha256.equals(that.candidateManifestSha256)
        && writeMode == that.writeMode
        && Objects.equals(diskEvidence, that.diskEvidence)
        && decision == that.decision
        && attemptHash.equals(that.attemptHash)
        && recordHash.equals(that.recordHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        recordVersion,
        recordState,
        storageProgress,
        attemptSnapshot,
        candidateGenerationId,
        candidateManifestSha256,
        writeMode,
        diskEvidence,
        decision,
        attemptHash,
        recordHash);
  }

  private SaveAttemptRecoveryRecordV1 copy(
      int nextRecordVersion,
      RecordState nextRecordState,
      StorageProgress nextStorageProgress,
      SaveDiskEvidenceV1 nextDiskEvidence,
      SaveAdjudicationDecisionV1 nextDecision) {
    return new SaveAttemptRecoveryRecordV1(
        schemaVersion,
        nextRecordVersion,
        nextRecordState,
        nextStorageProgress,
        attemptSnapshot,
        candidateGenerationId,
        candidateManifestSha256,
        writeMode,
        nextDiskEvidence,
        nextDecision);
  }

  private int nextRecordVersion() {
    if (recordVersion == Integer.MAX_VALUE) {
      throw new IllegalStateException("record version exhausted");
    }
    return recordVersion + 1;
  }

  private void validateEnvelope() {
    if (candidateGenerationId.numericValue() < 1L) {
      throw new IllegalArgumentException("candidate generation must be at least one");
    }
    if (isAllZeroSha256(candidateManifestSha256)) {
      throw new IllegalArgumentException("candidate manifest hash cannot be all zero");
    }
    if (writeMode == SaveWriteModeV1.SAVE_AS && !attemptSnapshot.oldRootCommitId().isPresent()) {
      throw new IllegalArgumentException("Save As requires a prior root");
    }
    switch (recordState) {
      case ACTIVE:
        if (diskEvidence != null || decision != null) {
          throw new IllegalArgumentException("active record cannot contain outer settlement data");
        }
        break;
      case EVIDENCE_PERSISTED:
        if (diskEvidence == null || decision != null) {
          throw new IllegalArgumentException(
              "evidence-persisted record needs evidence and no decision");
        }
        break;
      case SETTLING:
        if (decision == null) {
          throw new IllegalArgumentException("settling record requires a decision");
        }
        break;
      case TOMBSTONE:
        if (!isSafeDecision(decision)) {
          throw new IllegalArgumentException("tombstone requires a safe non-recovery decision");
        }
        break;
      default:
        throw new IllegalArgumentException("unsupported recovery-record state");
    }
    if (diskEvidence != null && !attemptId().equals(diskEvidence.attemptId())) {
      throw new IllegalArgumentException("disk evidence belongs to another attempt");
    }
    if (decision != null) {
      validateDecisionEvidence(decision, diskEvidence, attemptSnapshot);
    }
    validateAttemptSnapshotCoupling();
  }

  private void validateAttemptSnapshotCoupling() {
    boolean snapshotRequiresOuterData =
        attemptSnapshot.phase() == SaveAttemptPhaseV1.ADJUDICATED
            || attemptSnapshot.phase() == SaveAttemptPhaseV1.RECOVERY_REQUIRED;
    if (!snapshotRequiresOuterData) {
      return;
    }
    if (!attemptSnapshot.diskEvidence().equals(Optional.ofNullable(diskEvidence))
        || !attemptSnapshot.decision().equals(Optional.ofNullable(decision))) {
      throw new IllegalArgumentException("outer data differs from settled attempt snapshot");
    }
    if (recordState != RecordState.SETTLING && recordState != RecordState.TOMBSTONE) {
      throw new IllegalArgumentException("settled attempt requires a settling or tombstone record");
    }
  }

  private static void validateDecisionEvidence(
      SaveAdjudicationDecisionV1 decision, SaveDiskEvidenceV1 evidence, SaveAttemptV1 attempt) {
    if (decision == SaveAdjudicationDecisionV1.RECOVERY_REQUIRED) {
      return;
    }
    if (evidence == null) {
      throw new IllegalArgumentException("safe decision requires disk evidence");
    }
    if (!evidence.openingBasisId().isPresent()
        || !evidence.openingBasisId().get().equals(attempt.openingBasisId())) {
      throw new IllegalArgumentException("safe decision evidence changed the opening basis");
    }
    if (decision == SaveAdjudicationDecisionV1.ADOPT) {
      if (evidence.kind() != SaveDiskEvidenceKindV1.CANDIDATE_COMPLETE
          || !evidence.observedRootCommitId().isPresent()
          || !evidence.observedRootCommitId().get().equals(attempt.candidateRootCommitId())) {
        throw new IllegalArgumentException("adopt requires complete candidate evidence");
      }
      return;
    }
    if (decision == SaveAdjudicationDecisionV1.REPLAY) {
      if (evidence.kind() != SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE
          && evidence.kind() != SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE) {
        throw new IllegalArgumentException("replay requires complete old-root evidence");
      }
      requireOldRootEvidence(evidence, attempt);
      if (attempt.callbackEvidence().outcome() != SaveCallbackOutcomeV1.SUCCEEDED) {
        throw new IllegalArgumentException("replay requires a succeeded callback");
      }
      return;
    }
    if (attempt.callbackEvidence().outcome() == SaveCallbackOutcomeV1.SUCCEEDED) {
      throw new IllegalArgumentException("discard requires an unsuccessful callback");
    }
    if (evidence.kind() != SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE
        && evidence.kind() != SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE) {
      throw new IllegalArgumentException("discard requires old-root evidence");
    }
    requireOldRootEvidence(evidence, attempt);
  }

  private static void requireOldRootEvidence(SaveDiskEvidenceV1 evidence, SaveAttemptV1 attempt) {
    boolean oldRootEvidence =
        evidence.kind() == SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE
            || evidence.kind() == SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE;
    if (!oldRootEvidence
        || !attempt.oldRootCommitId().isPresent()
        || !evidence.observedRootCommitId().isPresent()
        || !evidence.observedRootCommitId().get().equals(attempt.oldRootCommitId().get())) {
      throw new IllegalArgumentException("decision requires complete matching old-root evidence");
    }
  }

  private static boolean isSafeDecision(SaveAdjudicationDecisionV1 candidate) {
    return candidate != null && candidate != SaveAdjudicationDecisionV1.RECOVERY_REQUIRED;
  }

  private static boolean isAllowedStorageTransition(StorageProgress current, StorageProgress next) {
    switch (current) {
      case PREPARED:
        return next == StorageProgress.PARTS_STAGED;
      case PARTS_STAGED:
        return next == StorageProgress.ROOT_WRITE_INTENT;
      case ROOT_WRITE_INTENT:
        return next == StorageProgress.ROOT_WRITE_RETURNED || next == StorageProgress.ROOT_UNKNOWN;
      case ROOT_WRITE_RETURNED:
        return next == StorageProgress.ROOT_VERIFIED || next == StorageProgress.ROOT_UNKNOWN;
      case ROOT_UNKNOWN:
        return next == StorageProgress.ROOT_VERIFIED;
      case ROOT_VERIFIED:
        return false;
      default:
        return false;
    }
  }

  private static boolean isAllowedAttemptSnapshotTransition(
      SaveAttemptV1 current, SaveAttemptV1 next) {
    if (current.equals(next)) {
      return true;
    }
    switch (current.phase()) {
      case FROZEN:
        return next.phase() == SaveAttemptPhaseV1.CALLBACK_SUCCEEDED
            || next.phase() == SaveAttemptPhaseV1.CALLBACK_FAILED
            || next.phase() == SaveAttemptPhaseV1.UNKNOWN;
      case UNKNOWN:
        return next.phase() == SaveAttemptPhaseV1.CALLBACK_SUCCEEDED
            || next.phase() == SaveAttemptPhaseV1.CALLBACK_FAILED;
      case CALLBACK_SUCCEEDED:
        return next.phase() == SaveAttemptPhaseV1.CALLBACK_FAILED;
      case CALLBACK_FAILED:
      case ADJUDICATED:
      case RECOVERY_REQUIRED:
        return false;
      default:
        return false;
    }
  }

  private RootCommitId settledRootForNextAttempt() {
    SaveAdjudicationDecisionV1 settledDecision = decision;
    if (settledDecision == null
        || settledDecision == SaveAdjudicationDecisionV1.RECOVERY_REQUIRED) {
      throw new IllegalStateException("next attempt requires a safe settled decision");
    }
    if (settledDecision == SaveAdjudicationDecisionV1.ADOPT) {
      return candidateRootCommitId();
    }
    RootCommitId oldRoot = attemptSnapshot.oldRootCommitId().orElse(null);
    if (oldRoot == null) {
      throw new IllegalStateException("safe settlement has no old root");
    }
    return oldRoot;
  }

  private static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    String prefix = "sha256:";
    if (!value.startsWith(prefix) || value.length() != prefix.length() + 64) {
      throw new IllegalArgumentException(label + " must use sha256: followed by 64 hex digits");
    }
    for (int index = prefix.length(); index < value.length(); index++) {
      char character = value.charAt(index);
      boolean digit = character >= '0' && character <= '9';
      boolean lowerHex = character >= 'a' && character <= 'f';
      if (!digit && !lowerHex) {
        throw new IllegalArgumentException(label + " must use lower-case SHA-256 hex digits");
      }
    }
    return value;
  }

  private static boolean isAllZeroSha256(String value) {
    for (int index = "sha256:".length(); index < value.length(); index++) {
      if (value.charAt(index) != '0') {
        return false;
      }
    }
    return true;
  }
}
