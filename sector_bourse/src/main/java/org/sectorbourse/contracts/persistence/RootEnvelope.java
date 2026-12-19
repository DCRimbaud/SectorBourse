// 规范 sector_bourse.root 信封的唯一不可变表示，承载根/状态模式版本、单调提交序列与根提交标识。
// 构造时强制校验：版本须在支持区间内、schema 2 必须含开局基准、序列非负、最低读取器版本不得超出范围。
// 不变量：非终态根必须有活跃 generation，终态根不得保留活跃或前代 generation，且前代编号必须严格小于活跃代。
// 刻意排除字符串 generation 字段、扁平化 manifest、提交状态别名与第二个活跃指针；withRootCommitId 提供重绑定副本。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;
import java.util.Optional;

/**
 * 不可变的规范 {@code sector_bourse.root} 信封。
 *
 * <p>此类是根模式、提交序列、内嵌的活跃与 前一个 manifest、恢复引用、扩展封印以及终态的唯一表示。它刻意 不包含字符串 generation 字段、扁平化
 * manifest、提交状态别名或第二个活跃 指针。
 */
public final class RootEnvelope {
  /** 当前规范根模式版本。 */
  public static final int ROOT_SCHEMA_VERSION = 2;

  /** 接受用于只读迁移和升级的最旧根模式版本。 */
  public static final int MINIMUM_READER_ROOT_SCHEMA_VERSION = 1;

  /** 当前业务状态模式版本。 */
  public static final int STATE_SCHEMA_VERSION = 5;

  /** 规范信封结构版本。 */
  private final int rootSchemaVersion;

  /** 业务状态模式版本。 */
  private final int stateSchemaVersion;

  /** 最低读取器信封版本。 */
  private final int minimumReaderRootSchemaVersion;

  /** 最低读取器业务状态版本。 */
  private final int minimumReaderStateSchemaVersion;

  /** 单调递增的根提交序列。 */
  private final long rootCommitSequence;

  /** 规范提交标识。 */
  private final RootCommitId rootCommitId;

  /** 根元数据和扩展封印。 */
  private final RootMetadata metadata;

  /** 活跃 generation，仅终态根时缺失。 */
  private final GenerationManifest activeGeneration;

  /** 为只读回滚保留的前一个 generation。 */
  private final GenerationManifest previousGeneration;

  /** 可选的精确恢复引用。 */
  private final RecoveryRef recoveryRef;

  /** 可选的终态墓碑。 */
  private final TerminalState terminal;

  /**
   * 创建一个经过校验的规范根信封。
   *
   * @param rootSchemaVersion 当前信封模式版本
   * @param stateSchemaVersion 当前状态模式版本
   * @param minimumReaderRootSchemaVersion 最低支持的信封版本
   * @param minimumReaderStateSchemaVersion 最低支持的状态版本
   * @param rootCommitSequence 非负单调提交序列
   * @param rootCommitId 规范根提交标识
   * @param metadata 根元数据和封印
   * @param activeGeneration 活跃 manifest，仅终态根时缺失
   * @param previousGeneration 可选的前一个 manifest
   * @param recoveryRef 可选的恢复引用
   * @param terminal 可选的终态墓碑
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、序列、generation 顺序、恢复或 终态不一致
   */
  public RootEnvelope(
      int rootSchemaVersion,
      int stateSchemaVersion,
      int minimumReaderRootSchemaVersion,
      int minimumReaderStateSchemaVersion,
      long rootCommitSequence,
      RootCommitId rootCommitId,
      RootMetadata metadata,
      GenerationManifest activeGeneration,
      GenerationManifest previousGeneration,
      RecoveryRef recoveryRef,
      TerminalState terminal) {
    if (rootSchemaVersion < MINIMUM_READER_ROOT_SCHEMA_VERSION
        || rootSchemaVersion > ROOT_SCHEMA_VERSION
        || stateSchemaVersion != STATE_SCHEMA_VERSION) {
      throw new IllegalArgumentException("root and state schema versions must be current");
    }
    if (rootSchemaVersion >= 2 && !metadata.openingBasisId().isPresent()) {
      throw new IllegalArgumentException("root schema 2 requires an opening basis identity");
    }
    if (minimumReaderRootSchemaVersion < 1
        || minimumReaderRootSchemaVersion > rootSchemaVersion
        || minimumReaderStateSchemaVersion < 1
        || minimumReaderStateSchemaVersion > stateSchemaVersion) {
      throw new IllegalArgumentException("minimum reader versions are outside supported range");
    }
    if (rootCommitSequence < 0L) {
      throw new IllegalArgumentException("rootCommitSequence must be non-negative");
    }
    this.rootSchemaVersion = rootSchemaVersion;
    this.stateSchemaVersion = stateSchemaVersion;
    this.minimumReaderRootSchemaVersion = minimumReaderRootSchemaVersion;
    this.minimumReaderStateSchemaVersion = minimumReaderStateSchemaVersion;
    this.rootCommitSequence = rootCommitSequence;
    this.rootCommitId = Objects.requireNonNull(rootCommitId, "rootCommitId");
    this.metadata = Objects.requireNonNull(metadata, "metadata");
    this.activeGeneration = activeGeneration;
    this.previousGeneration = previousGeneration;
    this.recoveryRef = recoveryRef;
    this.terminal = terminal;

    if (terminal == null && activeGeneration == null) {
      throw new IllegalArgumentException("non-terminal root requires activeGeneration");
    }
    if (terminal != null && (activeGeneration != null || previousGeneration != null)) {
      throw new IllegalArgumentException(
          "terminal root cannot retain active or previous generations");
    }
    if (activeGeneration != null
        && previousGeneration != null
        && activeGeneration.generationId().compareTo(previousGeneration.generationId()) <= 0) {
      throw new IllegalArgumentException("previous generation must precede active");
    }
  }

  /**
   * 返回信封模式版本。
   *
   * @return 当前根信封版本
   */
  public int rootSchemaVersion() {
    return rootSchemaVersion;
  }

  /**
   * 返回状态模式版本。
   *
   * @return 当前状态版本
   */
  public int stateSchemaVersion() {
    return stateSchemaVersion;
  }

  /**
   * 返回最低支持的读取器信封版本。
   *
   * @return 最低根版本
   */
  public int minimumReaderRootSchemaVersion() {
    return minimumReaderRootSchemaVersion;
  }

  /**
   * 返回最低支持的读取器状态版本。
   *
   * @return 最低状态版本
   */
  public int minimumReaderStateSchemaVersion() {
    return minimumReaderStateSchemaVersion;
  }

  /**
   * 返回单调递增的根提交序列。
   *
   * @return 非负序列
   */
  public long rootCommitSequence() {
    return rootCommitSequence;
  }

  /**
   * 返回规范根提交标识。
   *
   * @return 根提交 id
   */
  public RootCommitId rootCommitId() {
    return rootCommitId;
  }

  /**
   * 返回根元数据和封印。
   *
   * @return 不可变元数据
   */
  public RootMetadata metadata() {
    return metadata;
  }

  /**
   * 返回可选的活跃 generation。
   *
   * @return 非终态时的活跃 manifest
   */
  public Optional<GenerationManifest> activeGeneration() {
    return Optional.ofNullable(activeGeneration);
  }

  /**
   * 返回可选的前一个 generation。
   *
   * @return 保留时的前一个 manifest
   */
  public Optional<GenerationManifest> previousGeneration() {
    return Optional.ofNullable(previousGeneration);
  }

  /**
   * 返回可选的恢复引用。
   *
   * @return 需要时的恢复引用
   */
  public Optional<RecoveryRef> recoveryRef() {
    return Optional.ofNullable(recoveryRef);
  }

  /**
   * 返回可选的终态墓碑。
   *
   * @return 已停用时的终态
   */
  public Optional<TerminalState> terminal() {
    return Optional.ofNullable(terminal);
  }

  /**
   * 返回带有新根提交标识的副本。
   *
   * @param newRootCommitId 规范根提交标识
   * @return 不可变的重绑定根
   * @throws NullPointerException 如果 {@code newRootCommitId} 为 {@code null}
   */
  public RootEnvelope withRootCommitId(RootCommitId newRootCommitId) {
    RootCommitId rebound = Objects.requireNonNull(newRootCommitId, "newRootCommitId");
    return new RootEnvelope(
        rootSchemaVersion,
        stateSchemaVersion,
        minimumReaderRootSchemaVersion,
        minimumReaderStateSchemaVersion,
        rootCommitSequence,
        rebound,
        metadata,
        activeGeneration,
        previousGeneration,
        recoveryRef,
        terminal);
  }

  /**
   * 比较所有根字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RootEnvelope)) {
      return false;
    }
    RootEnvelope that = (RootEnvelope) other;
    return rootSchemaVersion == that.rootSchemaVersion
        && stateSchemaVersion == that.stateSchemaVersion
        && minimumReaderRootSchemaVersion == that.minimumReaderRootSchemaVersion
        && minimumReaderStateSchemaVersion == that.minimumReaderStateSchemaVersion
        && rootCommitSequence == that.rootCommitSequence
        && rootCommitId.equals(that.rootCommitId)
        && metadata.equals(that.metadata)
        && Objects.equals(activeGeneration, that.activeGeneration)
        && Objects.equals(previousGeneration, that.previousGeneration)
        && Objects.equals(recoveryRef, that.recoveryRef)
        && Objects.equals(terminal, that.terminal);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        rootSchemaVersion,
        stateSchemaVersion,
        minimumReaderRootSchemaVersion,
        minimumReaderStateSchemaVersion,
        rootCommitSequence,
        rootCommitId,
        metadata,
        activeGeneration,
        previousGeneration,
        recoveryRef,
        terminal);
  }
}
